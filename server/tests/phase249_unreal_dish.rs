//! Phase 249: 실제로 없는 요리 추천 막기 — 그대로 먹는 재료(과일·간식·음료) 분류, 제목 검사(C1 그대로 먹는
//! 재료 + 조리법, C2 재료 3개 이상 나열), 프롬프트 문장, 정책 단계(걸린 메뉴는 빼되 2개까지 채우고, 0개로 끝내지 않는다).
//! 표는 `tests/fixtures/phase249_cases.json` 하나를 워커 테스트
//! (`legacy/fastapi-server/tests/test_phase249_worker.py`)와 같이 읽는다. 한쪽만 고치면 그쪽 테스트가 깨진다.

mod ai_support;
mod common;

use std::sync::Arc;

use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::{
    AS_IS_LEGEND, AS_IS_PROMPT_RULE, DATA_ONLY_GUARD, InventoryRow, PromptRuleOptions,
    REAL_DISH_PROMPT_RULE, REAL_DISH_SYSTEM_RULE, RESEARCH_DISH_RULE, URGENCY_PROMPT_RULE,
    URGENCY_PROMPT_RULE_NO_CANDIDATES, compact_inventory_for_prompt, fast_system_prompt,
    generate_stub_output, inventory_prompt_block, phase23_prompt_rules, recipe_research_prompt,
    research_names, sort_by_urgency, split_inventory_for_prompt,
};
use fridge_server::ai::ingredient_match::{
    has_dish_word, is_eat_as_is, title_ingredient_count, title_tokens, unreal_title_reason,
};
use fridge_server::ai::menu_history::{
    MenuAlgorithmOptions, MenuHistory, UnrealStats, apply_menu_algorithm, build_reason_line,
    filter_unreal_menus, unreal_menu_reason,
};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::ai::trace::validate_worker_trace;
use fridge_server::config::Settings;
use fridge_server::params;

fn fixture() -> Value {
    serde_json::from_str(include_str!("fixtures/phase249_cases.json")).unwrap()
}

fn cases(key: &str, at_least: usize) -> Vec<Value> {
    let rows = fixture()[key].as_array().unwrap().clone();
    assert!(rows.len() >= at_least, "{key}: {}", rows.len());
    rows
}

fn strs(v: &Value) -> Vec<&str> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|s| s.as_str().unwrap())
        .collect()
}

fn row(id: i64, name: &str, category: &str, days: Option<i64>) -> InventoryRow {
    InventoryRow {
        id,
        name: name.into(),
        category: category.into(),
        quantity: 1.0,
        unit: "개".into(),
        days_until_expiry: days,
        ..Default::default()
    }
}

fn menu(title: &str, owned: &[(&str, Option<i64>)]) -> RecommendedMenu {
    RecommendedMenu {
        available_ingredients: owned
            .iter()
            .map(|(n, id)| AvailableIngredient {
                matched_item_id: *id,
                ..AvailableIngredient::named(n)
            })
            .collect(),
        ..RecommendedMenu::new(title, "요약")
    }
}

// ---------------------------------------------------------------------------
// 공유 표
// ---------------------------------------------------------------------------

#[test]
fn eat_as_is_matches_the_shared_fixture() {
    for c in cases("eat_as_is", 90) {
        let (name, category) = (c[0].as_str().unwrap(), c[1].as_str().unwrap());
        assert_eq!(
            is_eat_as_is(name, category),
            c[2].as_bool().unwrap(),
            "{name:?} {category:?}"
        );
    }
}

fn check_title_cases(key: &str, at_least: usize) {
    for c in cases(key, at_least) {
        let title = c["title"].as_str().unwrap();
        let got = unreal_title_reason(
            title,
            &strs(&c["ingredients"]),
            c["check_as_is"].as_bool().unwrap(),
        );
        assert_eq!(got, c["expect"].as_str(), "{title:?}");
    }
}

#[test]
fn complaint_titles_match_the_shared_fixture() {
    check_title_cases("complaints", 6);
    // 신고된 여섯 제목 가운데 다섯은 규칙으로 걸리고, 재료 두 개 + 된장찌개는 통과한다(프롬프트에 맡김)
    let rejected = cases("complaints", 6)
        .iter()
        .filter(|c| !c["expect"].is_null())
        .count();
    assert_eq!(rejected, 5);
}

#[test]
fn real_dishes_pass_the_shared_fixture() {
    check_title_cases("real_dishes", 50);
    for c in cases("real_dishes", 50) {
        assert!(c["expect"].is_null(), "{c}");
    }
}

#[test]
fn unreal_dishes_match_the_shared_fixture() {
    check_title_cases("unreal_dishes", 14);
}

#[test]
fn title_helpers_match_the_shared_fixture() {
    for c in cases("ingredient_count", 9) {
        let title = c[0].as_str().unwrap();
        assert_eq!(
            title_ingredient_count(title, &strs(&c[1])) as u64,
            c[2].as_u64().unwrap(),
            "{title:?}"
        );
    }
    for c in cases("title_tokens", 4) {
        let title = c[0].as_str().unwrap();
        assert_eq!(title_tokens(title), strs(&c[1]), "{title:?}");
    }
    for c in cases("dish_word", 12) {
        let title = c[0].as_str().unwrap();
        assert_eq!(
            has_dish_word(&title_tokens(title)),
            c[1].as_bool().unwrap(),
            "{title:?}"
        );
    }
}

#[test]
fn prompt_sentences_match_the_shared_fixture() {
    let p = &fixture()["prompts"];
    assert_eq!(URGENCY_PROMPT_RULE, p["URGENCY_PROMPT_RULE"]);
    assert_eq!(REAL_DISH_PROMPT_RULE, p["REAL_DISH_PROMPT_RULE"]);
    assert_eq!(AS_IS_PROMPT_RULE, p["AS_IS_PROMPT_RULE"]);
    assert_eq!(RESEARCH_DISH_RULE, p["RESEARCH_DISH_RULE"]);
    assert_eq!(REAL_DISH_SYSTEM_RULE, p["REAL_DISH_SYSTEM_RULE"]);
    assert_eq!(AS_IS_LEGEND, p["AS_IS_LEGEND"]);
    // Phase 256: 후보가 3개보다 적으면 전과 같은 질의(후보 이름 질의는 `phase256_cases.json`)
    assert_eq!(
        recipe_research_prompt("가, 나", true, &[]),
        p["recipe_research_prompt"].as_str().unwrap()
    );
}

// ---------------------------------------------------------------------------
// 프롬프트 (A) · 재고 다듬기 (B)
// ---------------------------------------------------------------------------

#[test]
fn prompt_rules_ask_for_real_dishes_and_make_expiring_optional() {
    for (fridge_only, has_selected, web) in [
        (false, false, false),
        (true, false, false),
        (false, true, true),
        (true, true, true),
    ] {
        // Phase 256: 후보가 없을 때의 규칙 — 실제 요리 규칙(맨 앞) → (검색 글이 있으면) 웹검색 요리 규칙 →
        // … → 임박·개봉 규칙(후보 없는 글) → as_is 규칙(그런 재료가 있을 때만). 줄 번호 대신 순서를 본다.
        for has_as_is in [false, true] {
            let rules = phase23_prompt_rules(&PromptRuleOptions {
                fridge_only,
                has_selected,
                web_search: web,
                has_as_is,
                ..Default::default()
            });
            let lines: Vec<&str> = rules.lines().collect();
            let at = |s: &str| lines.iter().position(|l| *l == s);
            assert_eq!(at(REAL_DISH_PROMPT_RULE), Some(0));
            assert_eq!(at(RESEARCH_DISH_RULE), web.then_some(1));
            let urgency = at(URGENCY_PROMPT_RULE_NO_CANDIDATES).expect("urgency rule");
            assert_eq!(at(URGENCY_PROMPT_RULE), None);
            assert_eq!(at(AS_IS_PROMPT_RULE), has_as_is.then_some(urgency + 1));
            // 자료 속 지시 금지 문장은 그대로 마지막 줄
            assert_eq!(*lines.last().unwrap(), format!("- {DATA_ONLY_GUARD}"));
            // 임박 재료를 무조건 쓰라는 옛 문장은 없다
            assert!(!rules.contains("재료를 우선 활용하는 메뉴를 앞에 두세요"));
        }
    }
    // Phase 256: 임박·개봉 표시는 참고용(의무 아님), 예시 낱말은 없다
    for rule in [URGENCY_PROMPT_RULE, URGENCY_PROMPT_RULE_NO_CANDIDATES] {
        assert!(rule.contains("참고용"));
        assert!(rule.ends_with("없으면 쓰지 않습니다. 쓰지 않아도 괜찮습니다."));
    }
    assert!(REAL_DISH_PROMPT_RULE.contains("레시피 사이트에 그 이름으로 올라 있는 흔한 가정식만"));
    assert!(REAL_DISH_PROMPT_RULE.contains("평범한 이름"));
    assert!(AS_IS_PROMPT_RULE.contains("요리 재료로 쓰지 않습니다"));
    for rule in [
        REAL_DISH_PROMPT_RULE,
        AS_IS_PROMPT_RULE,
        URGENCY_PROMPT_RULE,
        REAL_DISH_SYSTEM_RULE,
        AS_IS_LEGEND,
    ] {
        for word in [
            "샤인머스켓",
            "요거트",
            "주스",
            "과자",
            "계란말이",
            "제육볶음",
            "예시",
        ] {
            assert!(!rule.contains(word), "{rule}");
        }
    }
}

#[test]
fn system_prompts_carry_the_real_dish_rule_before_the_guard() {
    for fridge_only in [false, true] {
        let s = fast_system_prompt(fridge_only);
        assert!(
            s.ends_with(&format!("{REAL_DISH_SYSTEM_RULE}\n{DATA_ONLY_GUARD}")),
            "{s}"
        );
        assert!(s.contains("실제로 있는 흔한 가정식"));
        assert!(!s.contains("최대한 활용"), "{s}");
    }
}

/// 신고 화면과 같은 재고: 임박한 샤인머스켓·요거트·주스와 요리 재료.
fn complaint_inventory() -> Vec<InventoryRow> {
    vec![
        row(1, "샤인머스켓", "FRESH", Some(0)),
        row(2, "미나리", "FRESH", Some(1)),
        row(3, "딸기 요거트", "DAIRY", Some(1)),
        row(4, "순두부", "FRESH", Some(2)),
        row(5, "오렌지주스", "BEVERAGE", Some(2)),
        row(6, "느타리버섯", "FRESH", Some(5)),
        row(7, "우유", "BEVERAGE", Some(3)),
    ]
}

#[test]
fn prompt_inventory_moves_eat_as_is_items_last_without_the_urgent_mark() {
    let mut inv = complaint_inventory();
    sort_by_urgency(&mut inv);
    let (selected, other) = split_inventory_for_prompt(&inv, &[], 0);
    assert!(selected.is_empty());
    let names: Vec<&str> = other.iter().map(|r| r["name"].as_str().unwrap()).collect();
    assert_eq!(
        names,
        [
            "미나리",
            "순두부",
            "우유",
            "느타리버섯",
            "샤인머스켓",
            "딸기 요거트",
            "오렌지주스"
        ]
    );
    for r in &other {
        let as_is =
            ["샤인머스켓", "딸기 요거트", "오렌지주스"].contains(&r["name"].as_str().unwrap());
        assert_eq!(r.get("as_is").is_some(), as_is, "{r}");
        // 그대로 먹는 재료에는 urgent 를 싣지 않는다(임박 재료 우선 대상에서 뺀다)
        assert!(!(as_is && r.get("urgent").is_some()), "{r}");
    }
    assert_eq!(other[0]["urgent"], true);
    assert_eq!(other[2]["urgent"], true, "우유(D-3)는 요리 재료");

    // 품목 수 상한에 걸리면 그대로 먹는 재료가 먼저 잘린다
    let (_, cut) = split_inventory_for_prompt(&inv, &[], 4);
    assert!(cut.iter().all(|r| r.get("as_is").is_none()), "{cut:?}");

    // 사용자가 고른 품목은 표시하지 않고 urgent 를 그대로 싣는다
    let (selected, other) = split_inventory_for_prompt(&inv, &[1], 0);
    assert_eq!(selected[0]["name"], "샤인머스켓");
    assert!(selected[0].get("as_is").is_none());
    assert_eq!(selected[0]["urgent"], true);
    assert!(other.iter().all(|r| r["name"] != "샤인머스켓"));
    let flat = compact_inventory_for_prompt(&inv, 0, &[1]);
    assert_eq!(flat[0]["selected"], true);

    // 재료 줄 설명에 as_is 뜻이 있다
    let (selected, other) = split_inventory_for_prompt(&inv, &[], 0);
    assert!(inventory_prompt_block(&selected, &other, true).contains(AS_IS_LEGEND));
    let (selected, other) = split_inventory_for_prompt(&inv, &[2], 0);
    assert!(inventory_prompt_block(&selected, &other, true).contains(AS_IS_LEGEND));
    // Phase 256: 그런 재료가 프롬프트 재고에 없으면(상한에서 잘렸거나 없는 냉장고) 설명도 없다
    let (selected, other) = split_inventory_for_prompt(&inv, &[], 4);
    assert!(!inventory_prompt_block(&selected, &other, true).contains("as_is"));
}

#[test]
fn research_query_leaves_out_eat_as_is_items() {
    let inv = complaint_inventory();
    let (selected, other) = split_inventory_for_prompt(&inv, &[], 0);
    assert_eq!(
        research_names(&selected, &other),
        "미나리, 순두부, 느타리버섯, 우유"
    );
    // 고른 품목은 넣는다
    let (selected, other) = split_inventory_for_prompt(&inv, &[1], 0);
    assert_eq!(
        research_names(&selected, &other),
        "샤인머스켓, 미나리, 순두부, 느타리버섯, 우유"
    );
    // 그대로 먹는 재료뿐이면 빼지 않은 이름을 쓴다(질의가 `냉장고 재료()로…` 가 되지 않게)
    let fruit_only = vec![
        row(1, "샤인머스켓", "FRESH", Some(0)),
        row(5, "오렌지주스", "BEVERAGE", Some(2)),
    ];
    let (selected, other) = split_inventory_for_prompt(&fruit_only, &[], 0);
    assert_eq!(research_names(&selected, &other), "샤인머스켓, 오렌지주스");
    let q = recipe_research_prompt("미나리, 순두부", false, &[]);
    assert!(q.contains("실제로 흔히 해 먹는"));
    assert!(q.contains("재료를 모두 쓸 필요는 없고"));
    assert!(!q.contains("기본 양념 외"));
}

// ---------------------------------------------------------------------------
// 정책 단계 (C)
// ---------------------------------------------------------------------------

fn complaint_menus() -> Vec<RecommendedMenu> {
    vec![
        menu(
            "샤인머스켓 미나리 오리엔탈 무침",
            &[("샤인머스켓", Some(1)), ("미나리", Some(2))],
        ),
        menu(
            "미나리 순두부 달걀찜",
            &[("미나리", Some(2)), ("순두부", Some(4)), ("달걀", None)],
        ),
        menu(
            "순두부찌개",
            &[("순두부", Some(4)), ("느타리버섯", Some(6))],
        ),
    ]
}

fn titles_of(menus: &[RecommendedMenu]) -> Vec<&str> {
    menus.iter().map(|m| m.title.as_str()).collect()
}

#[test]
fn unreal_menus_are_dropped_when_a_real_one_remains() {
    let inv = complaint_inventory();
    // 실제 요리가 2개 이상 남으면 걸린 메뉴를 모두 뺀다
    let mut menus = complaint_menus();
    menus.push(menu("미나리무침", &[("미나리", Some(2))]));
    let (kept, stats) = filter_unreal_menus(menus, &inv, &[]);
    assert_eq!(titles_of(&kept), ["순두부찌개", "미나리무침"]);
    assert_eq!(
        stats,
        UnrealStats {
            dropped: 2,
            kept: 0
        }
    );

    // 걸린 메뉴가 없으면 그대로
    let real = vec![menu("순두부찌개", &[]), menu("미나리무침", &[])];
    let (kept, stats) = filter_unreal_menus(real, &inv, &[]);
    assert_eq!(kept.len(), 2);
    assert_eq!(stats, UnrealStats::default());
}

#[test]
fn too_few_real_menus_are_filled_up_with_ingredient_list_titles() {
    let inv = complaint_inventory();
    // 실제 요리가 1개뿐이면(3개 → 1개로 줄지 않게) 재료 나열 제목을 원래 순서대로 2개까지 다시 넣는다.
    // 그대로 먹는 재료 제목(as_is)은 다시 넣지 않는다. 다시 넣은 메뉴는 dropped 가 아니라 kept 에 센다.
    let (kept, stats) = filter_unreal_menus(complaint_menus(), &inv, &[]);
    assert_eq!(titles_of(&kept), ["미나리 순두부 달걀찜", "순두부찌개"]);
    assert_eq!(
        stats,
        UnrealStats {
            dropped: 1,
            kept: 1
        }
    );

    // 재료 나열 제목이 여럿이어도 2개까지만 채운다
    let listed = |title: &str| {
        menu(
            title,
            &[("미나리", Some(2)), ("순두부", Some(4)), ("달걀", None)],
        )
    };
    let menus = vec![
        listed("미나리 순두부 달걀찜"),
        listed("미나리 순두부 달걀 국"),
        menu("순두부찌개", &[("순두부", Some(4))]),
    ];
    let (kept, stats) = filter_unreal_menus(menus, &inv, &[]);
    assert_eq!(titles_of(&kept), ["미나리 순두부 달걀찜", "순두부찌개"]);
    assert_eq!(
        stats,
        UnrealStats {
            dropped: 1,
            kept: 1
        }
    );

    // 채울 재료 나열 제목이 없으면 1개로 둔다
    let menus = vec![
        menu("샤인머스켓 미나리 오리엔탈 무침", &[]),
        menu("순두부찌개", &[("순두부", Some(4))]),
    ];
    let (kept, stats) = filter_unreal_menus(menus, &inv, &[]);
    assert_eq!(titles_of(&kept), ["순두부찌개"]);
    assert_eq!(
        stats,
        UnrealStats {
            dropped: 1,
            kept: 0
        }
    );

    // 모두 걸렸으면 재료 나열 제목을 3개까지만 둔다(워커 한 번의 최대 5개가 모두 걸려도)
    let menus: Vec<RecommendedMenu> = ["찜", "국", "전", "조림", "볶음"]
        .iter()
        .map(|w| listed(&format!("미나리 순두부 달걀 {w}")))
        .collect();
    let (kept, stats) = filter_unreal_menus(menus, &inv, &[]);
    assert_eq!(
        titles_of(&kept),
        [
            "미나리 순두부 달걀 찜",
            "미나리 순두부 달걀 국",
            "미나리 순두부 달걀 전"
        ]
    );
    assert_eq!(
        stats,
        UnrealStats {
            dropped: 2,
            kept: 3
        }
    );
}

#[test]
fn all_unreal_menus_never_end_with_zero_menus() {
    let inv = complaint_inventory();
    // 모두 걸리면 재료 나열 제목(덜 심한 쪽)을 둔다. 제목은 바꾸지 않는다.
    let mut all = complaint_menus();
    all.pop();
    let (kept, stats) = filter_unreal_menus(all, &inv, &[]);
    assert_eq!(titles_of(&kept), ["미나리 순두부 달걀찜"]);
    assert_eq!(
        stats,
        UnrealStats {
            dropped: 1,
            kept: 1
        }
    );

    // 그대로 먹는 재료 제목뿐이면 첫 메뉴 하나만 둔다
    let as_is = vec![
        menu("샤인머스켓 미나리 오리엔탈 무침", &[]),
        menu("샤인머스켓 베이컨대파 크림치즈 김말이", &[]),
    ];
    let (kept, stats) = filter_unreal_menus(as_is, &inv, &[]);
    assert_eq!(titles_of(&kept), ["샤인머스켓 미나리 오리엔탈 무침"]);
    assert_eq!(
        stats,
        UnrealStats {
            dropped: 1,
            kept: 1
        }
    );

    // 정책 전체를 거쳐도 0개가 되지 않는다.
    // Phase 251: 실제 요리 목록에 만들 수 있는 후보가 있으면 걸린 메뉴 대신 그 후보로 메뉴를 만든다
    // (`phase251_catalog_fallback.rs`). 후보가 없는 냉장고(그대로 먹는 재료뿐)에서는 예전 그대로다.
    let no_candidates: Vec<InventoryRow> = inv.iter().filter(|r| r.eat_as_is()).cloned().collect();
    assert_eq!(no_candidates.len(), 3);
    let out = AgentOutput::with_menus("서울", vec![menu("샤인머스켓 미나리 오리엔탈 무침", &[])]);
    let (out, notices) = apply_menu_algorithm(
        out,
        &no_candidates,
        &MenuHistory::default(),
        &[],
        &MenuAlgorithmOptions::default(),
    );
    assert_eq!(titles_of(&out.menus), ["샤인머스켓 미나리 오리엔탈 무침"]);
    assert!(notices.is_empty(), "사용자에게 보이는 안내는 없다");

    // 후보가 있는 냉장고에서는 지어낸 메뉴가 남지 않고, 대신 골랐다는 안내가 나간다
    let out = AgentOutput::with_menus("서울", vec![menu("샤인머스켓 미나리 오리엔탈 무침", &[])]);
    let (out, notices) = apply_menu_algorithm(
        out,
        &inv,
        &MenuHistory::default(),
        &[],
        &MenuAlgorithmOptions::default(),
    );
    assert!(!out.menus.is_empty());
    assert!(
        out.menus
            .iter()
            .all(|m| fridge_server::ai::dish_catalog::in_catalog(&m.title).is_some())
    );
    assert_eq!(
        notices,
        [fridge_server::ai::dish_catalog::CATALOG_FALLBACK_NOTICE]
    );
}

#[test]
fn selected_eat_as_is_item_skips_the_title_check() {
    let inv = complaint_inventory();
    let m = menu(
        "샤인머스켓 미나리 오리엔탈 무침",
        &[("샤인머스켓", Some(1))],
    );
    assert_eq!(unreal_menu_reason(&m, &inv, &[]), Some("as_is"));
    assert_eq!(unreal_menu_reason(&m, &inv, &[1]), None);
    // 요리 재료를 골랐을 때는 그대로 검사한다
    assert_eq!(unreal_menu_reason(&m, &inv, &[2]), Some("as_is"));
}

#[test]
fn sauce_items_do_not_count_as_listed_ingredients() {
    let mut inv = complaint_inventory();
    inv.push(row(8, "쌈장", "SAUCE", None));
    inv.push(row(9, "애호박", "FRESH", Some(4)));
    // 쌈장(양념 분류)은 재료 나열로 세지 않는다 → 재료 두 개 + 요리 낱말
    // Phase 267: 목록에 없는 요리에 재료 두 개를 붙인 제목은 이제 `ingredient_pair` 로 걸린다(재료 나열은 아니다)
    let m = menu(
        "순두부 애호박 쌈장찌개",
        &[("순두부", Some(4)), ("애호박", Some(9)), ("쌈장", Some(8))],
    );
    assert_eq!(unreal_menu_reason(&m, &inv, &[]), Some("ingredient_pair"));
    // 같은 이름이 양념 분류가 아니면 세 번째 재료로 센다
    inv[7].category = "ETC".into();
    assert_eq!(unreal_menu_reason(&m, &inv, &[]), Some("ingredient_list"));
}

#[test]
fn eat_as_is_items_earn_no_expiring_credit() {
    let inv = complaint_inventory();
    // 임박한 샤인머스켓(D-0)만 쓴 메뉴: 임박 재료 활용 이유가 붙지 않는다
    let fruit = menu("과일샐러드", &[("샤인머스켓", Some(1))]);
    assert_eq!(
        build_reason_line(&fruit, &inv).as_deref(),
        Some("냉장고 재료만")
    );
    // 요리 재료(미나리 D-1)는 그대로 붙는다
    let namul = menu(
        "미나리무침",
        &[("미나리", Some(2)), ("샤인머스켓", Some(1))],
    );
    assert_eq!(
        build_reason_line(&namul, &inv).as_deref(),
        Some("임박 재료 활용 · 미나리 D-1 · 냉장고 재료만")
    );
}

#[test]
fn stub_titles_pass_the_filter() {
    let inv = complaint_inventory();
    for fridge_only in [false, true] {
        let req = MenuRecommendationRequest {
            fridge_only,
            ..Default::default()
        };
        let out = generate_stub_output(&inv, &req);
        for m in &out.menus {
            assert_eq!(unreal_menu_reason(m, &inv, &[]), None, "{}", m.title);
        }
    }
}

#[test]
fn worker_trace_with_the_new_code_is_accepted() {
    let trace = json!({
        "generations": 2,
        "menus": 1,
        "rejections": {"unreal_dish": 3, "avoid_ingredient": 1},
        "dropped": {"avoid": 1, "cook_time": 0, "fridge_only": 0, "verification": 0, "unreal": 3},
        "fallback": {"regenerate_failed": false, "fallback_notice": false, "unreal_kept": 1},
    });
    assert_eq!(validate_worker_trace(&trace), Some(trace));
}

// ---------------------------------------------------------------------------
// stub 경로 끝에서 끝까지 (모든 경로가 같은 `finish` 를 거친다)
// ---------------------------------------------------------------------------

fn stub_settings(s: &mut Settings) {
    s.ai_menu_mode = "stub".into();
    s.ai_menu_daily_limit_per_household = 10;
    s.rate_limit_enabled = false;
}

// Phase 261: 지역 이름·단골 마트 인자가 없다
type StubFn = fn(&[InventoryRow], &MenuRecommendationRequest) -> AgentOutput;

async fn stub_app(generator: StubFn) -> TestApp {
    let mut app = TestApp::with_settings(stub_settings).await;
    let generator: Arc<fridge_server::ai::agent::StubGenerator> = Arc::new(generator);
    reconfigure(
        &mut app,
        |_| {},
        move |s| {
            Fakes::new(AgentOutput::default(), None)
                .services(s)
                .with_stub_generator(generator)
        },
    );
    app
}

fn named(title: &str, owned: &[&str]) -> RecommendedMenu {
    let owned: Vec<(&str, Option<i64>)> = owned.iter().map(|n| (*n, None)).collect();
    menu(title, &owned)
}

fn complaint_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(
        region,
        vec![
            named("샤인머스켓 미나리 오리엔탈 무침", &["샤인머스켓", "미나리"]),
            named("미나리 순두부 달걀찜", &["미나리", "순두부", "계란"]),
            named("순두부찌개", &["순두부", "계란"]),
            named("미나리무침", &["미나리"]),
        ],
    )
}

/// Phase 251: 실제 요리 목록에 없는 재료(아스파라거스)로 지어낸 메뉴 — 대신 만들 후보가 없는 냉장고용.
fn no_candidate_unreal_stub(
    _inv: &[InventoryRow],
    _req: &MenuRecommendationRequest,
) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(
        region,
        vec![
            named(
                "샤인머스켓 아스파라거스 오리엔탈 무침",
                &["샤인머스켓", "아스파라거스"],
            ),
            named(
                "샤인머스켓 아스파라거스 크림치즈 김말이",
                &["샤인머스켓", "아스파라거스"],
            ),
        ],
    )
}

async fn seed(app: &TestApp) -> (String, i64) {
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    add_item(app, hh, uid, "샤인머스켓", 0, "FRESH").await;
    add_item(app, hh, uid, "미나리", 1, "FRESH").await;
    add_item(app, hh, uid, "순두부", 2, "FRESH").await;
    add_item(app, hh, uid, "계란", 9, "FRESH").await;
    (token, hh)
}

async fn stored_trace(app: &TestApp, id: i64) -> Value {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT trace_json FROM menu_recommendations WHERE id = $1",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let text: Option<String> = row.get("trace_json").unwrap();
    serde_json::from_str(&text.expect("trace_json")).unwrap()
}

fn body_titles(body: &Value) -> Vec<String> {
    body["menus"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["title"].as_str().unwrap().to_string())
        .collect()
}

#[tokio::test]
async fn recommendation_drops_unreal_dishes_and_records_the_count() {
    let app = stub_app(complaint_stub).await;
    let (token, hh) = seed(&app).await;
    let r = app
        .post(
            &menu_url(hh),
            Some(&token),
            json!({"prioritize_expiring": true}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    let mut titles = body_titles(&body);
    titles.sort();
    assert_eq!(titles, ["미나리무침", "순두부찌개"]);
    // 사용자에게 보이는 안내·표시는 없다
    assert_eq!(body["fallback_notice"], Value::Null);

    let t = stored_trace(&app, body["id"].as_i64().unwrap()).await;
    // Phase 267: 세부 사유별 수(`kinds`)가 함께 남는다
    assert_eq!(
        t["unreal_dish"],
        json!({"dropped": 2, "kept": 0, "kinds": {"as_is": 1, "ingredient_list": 1}})
    );
    assert_eq!(t["dropped"]["policy"], 2);
    assert_eq!(t["menus_returned"], 2);
}

#[tokio::test]
async fn recommendation_with_only_unreal_dishes_still_returns_one() {
    // Phase 251: 냉장고에 실제 요리 목록의 후보가 있으면 걸린 메뉴 대신 그 후보로 메뉴를 만든다
    // (`phase251_catalog_fallback.rs`). 여기서는 후보가 없는 냉장고의 Phase 249 동작을 본다 — 그대로 먹는 재료와,
    // 목록의 어느 요리에도 쓰지 않는 임박 조리 재료(아스파라거스)뿐이다.
    let app = stub_app(no_candidate_unreal_stub).await;
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    add_item(&app, hh, uid, "샤인머스켓", 0, "FRESH").await;
    add_item(&app, hh, uid, "아스파라거스", 1, "FRESH").await;
    add_item(&app, hh, uid, "딸기 요거트", 1, "DAIRY").await;
    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    // 제목은 바꾸지 않는다(대신 만들 후보가 없으므로 걸린 메뉴 가운데 첫 메뉴 하나)
    assert_eq!(
        body_titles(&body),
        ["샤인머스켓 아스파라거스 오리엔탈 무침"]
    );
    assert_eq!(body["fallback_notice"], Value::Null);
    // 그대로 먹는 재료(샤인머스켓 D-0)는 임박 재료 활용 이유로 내세우지 않는다
    let reason = body["menus"][0]["reason_line"].as_str().unwrap();
    assert!(!reason.contains("샤인머스켓"), "{reason}");
    assert!(reason.contains("아스파라거스 D-1"), "{reason}");

    let t = stored_trace(&app, body["id"].as_i64().unwrap()).await;
    assert_eq!(
        t["unreal_dish"],
        json!({"dropped": 1, "kept": 1, "kinds": {"as_is": 2}})
    );

    // 걸린 메뉴가 없는 실행에는 키가 생기지 않는다
    let app =
        stub_app(|_, _| AgentOutput::with_menus("서울", vec![named("순두부찌개", &["순두부"])]))
            .await;
    let (token, hh) = seed(&app).await;
    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let t = stored_trace(&app, r.json()["id"].as_i64().unwrap()).await;
    assert!(t.get("unreal_dish").is_none(), "{t}");
}
