//! Phase 251: 후보 다듬기와, 지어낸 메뉴만 남았을 때 실제 요리 목록으로 대신 만들기.
//!
//! - 후보 점수: 긴 요리(수육·보쌈·갈비찜)가 20~30분 요리보다 앞에 오지 않는다. `not_match`·`alternatives`·
//!   `family`·`매운` 태그 손질, 못 먹는 재료의 `매콤`.
//! - `catalog_fallback_menus`: 모델이 낸 메뉴가 모두 실제로 없는 요리 이름에 걸리면, 걸린 메뉴를 두는 대신
//!   후보(주재료가 모두 냉장고에 있는 것)로 메뉴를 만든다 — 모든 경로(stub·fast·워커 결과 재확인).
//!
//! 표는 `tests/fixtures/phase251_cases.json` 하나를 워커 테스트
//! (`legacy/fastapi-server/tests/test_phase251_worker.py`)와 같이 읽는다. 한쪽만 고치면 그쪽 테스트가 깨진다.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::{
    HouseholdInfo, InventoryItem, InventoryRow, VerifyOptions, generate_menu_recommendation,
    merge_notices, sanitize_recipe_url, sort_by_urgency, verify_and_match_output,
};
use fridge_server::ai::dish_catalog::{
    CATALOG_FALLBACK_AMOUNT, CATALOG_FALLBACK_MAX_MENUS, CATALOG_FALLBACK_NOTICE,
    CATALOG_FALLBACK_RECIPE_SOURCE, CATALOG_FALLBACK_SUMMARY_HEAD, CATALOG_FALLBACK_SUMMARY_TAIL,
    CATALOG_PARTIAL_FILL_NOTICE, CandidateOptions, DISH_CANDIDATE_LIMIT, DISH_LONG_PENALTY_MAX,
    DISH_SPICY_TAG, DishCandidate, avoids_spicy, candidates_block, catalog,
    catalog_fallback_avoided, catalog_fallback_menu, catalog_fallback_menus,
    catalog_fallback_staple, dish_candidates, dish_minutes_penalty, in_catalog, ingredient_matches,
    is_catalog_fallback_menu,
};
use fridge_server::ai::ingredient_match::{avoid_hit, unreal_title_reason};
use fridge_server::ai::menu_history::{
    MenuAlgorithmOptions, MenuHistory, UnrealStats, apply_menu_algorithm,
    apply_menu_algorithm_traced, build_reason_line, cook_time_exceeds, unreal_check_names,
    unreal_menu_reason,
};
use fridge_server::ai::quota::{AiUsageContext, MemoryUsageStore, ReservationRegistry};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::ai::trace::{TraceOutcome, validate_worker_trace};
use fridge_server::ai::worker::{PyWorkerApi, WorkerResult, WorkerSuccess};
use fridge_server::config::Settings;
use fridge_server::params;

fn fixture() -> Value {
    serde_json::from_str(include_str!("fixtures/phase251_cases.json")).unwrap()
}

fn strs(v: &Value) -> Vec<String> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|s| s.as_str().unwrap().to_string())
        .collect()
}

/// 공유 표의 냉장고(긴급도순으로 정렬한다 — 워커는 `sort_by_urgency` 로 같은 순서를 만든다).
fn inventory(key: &str) -> Vec<InventoryRow> {
    let mut rows: Vec<InventoryRow> = fixture()["inventories"][key]
        .as_array()
        .unwrap_or_else(|| panic!("inventory {key}"))
        .iter()
        .map(|r| InventoryRow {
            id: r["id"].as_i64().unwrap(),
            name: r["name"].as_str().unwrap().into(),
            category: r["category"].as_str().unwrap().into(),
            quantity: 1.0,
            unit: "개".into(),
            days_until_expiry: r["days_until_expiry"].as_i64(),
            memo: None,
            opened: r["opened"].as_bool().unwrap(),
            storage_type: r["storage_type"].as_str().map(String::from),
        })
        .collect();
    sort_by_urgency(&mut rows);
    rows
}

struct Opts {
    selected: Vec<i64>,
    fridge_only: bool,
    max_cook_minutes: Option<i64>,
    avoid: Vec<String>,
    history: MenuHistory,
    prioritize_expiring: bool,
}

fn opts(case: &Value) -> Opts {
    let o = &case["options"];
    Opts {
        selected: o["selected_ids"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_i64().unwrap())
            .collect(),
        fridge_only: o["fridge_only"].as_bool().unwrap(),
        max_cook_minutes: o["max_cook_minutes"].as_i64(),
        avoid: strs(&o["avoid"]),
        history: MenuHistory {
            recent_titles: strs(&o["recent"]),
            cooked_titles: strs(&o["cooked"]),
            disliked_titles: strs(&o["disliked"]),
            ..Default::default()
        },
        prioritize_expiring: o["prioritize_expiring"].as_bool().unwrap(),
    }
}

fn candidates(case: &Value) -> Vec<DishCandidate> {
    let o = opts(case);
    dish_candidates(
        &inventory(case["inventory"].as_str().unwrap()),
        &CandidateOptions {
            selected_item_ids: &o.selected,
            fridge_only: o.fridge_only,
            max_cook_minutes: o.max_cook_minutes,
            avoid: &o.avoid,
            history: &o.history,
            prioritize_expiring: o.prioritize_expiring,
            style_preference: None,
        },
    )
}

fn fallback(case: &Value) -> Vec<RecommendedMenu> {
    let o = opts(case);
    catalog_fallback_menus(
        &candidates(case),
        &inventory(case["inventory"].as_str().unwrap()),
        &o.selected,
        &o.avoid,
        &o.history,
    )
}

fn cases(key: &str) -> Vec<Value> {
    fixture()[key].as_array().unwrap().clone()
}

fn fallback_case(name: &str) -> Value {
    cases("fallback_cases")
        .into_iter()
        .find(|c| c["name"] == name)
        .unwrap_or_else(|| panic!("case {name}"))
}

/// 워커(pydantic)는 없는 선택 값도 null 로 싣는다 — null 인 값은 빼고 비교한다.
fn strip_nulls(v: &Value) -> Value {
    match v {
        Value::Object(o) => Value::Object(
            o.iter()
                .filter(|(_, x)| !x.is_null())
                .map(|(k, x)| (k.clone(), strip_nulls(x)))
                .collect(),
        ),
        Value::Array(a) => Value::Array(a.iter().map(strip_nulls).collect()),
        other => other.clone(),
    }
}

fn menu_json(menu: &RecommendedMenu) -> Value {
    strip_nulls(&serde_json::to_value(menu).unwrap())
}

fn titles_of(menus: &[RecommendedMenu]) -> Vec<&str> {
    menus.iter().map(|m| m.title.as_str()).collect()
}

fn sorted_titles(menus: &[RecommendedMenu]) -> Vec<String> {
    let mut t: Vec<String> = menus.iter().map(|m| m.title.clone()).collect();
    t.sort();
    t
}

fn named(title: &str, owned: &[&str]) -> RecommendedMenu {
    RecommendedMenu {
        available_ingredients: owned
            .iter()
            .map(|n| AvailableIngredient::named(n))
            .collect(),
        ..RecommendedMenu::new(title, "요약")
    }
}

/// 신고 화면에서 모델이 지어낸 세 제목(모두 실제로 없는 요리 이름에 걸린다).
fn invented() -> Vec<RecommendedMenu> {
    vec![
        named("샤인머스켓 미나리 오리엔탈 무침", &["샤인머스켓", "미나리"]),
        named(
            "샤인머스켓 베이컨대파 크림치즈 김말이",
            &["샤인머스켓", "베이컨", "대파", "크림치즈", "김"],
        ),
        named(
            "사골 토마토 느타리 채소전골",
            &["사골곰탕", "토마토", "느타리버섯", "양파", "대파"],
        ),
    ]
}

const INVENTED_TITLES: [&str; 3] = [
    "샤인머스켓 미나리 오리엔탈 무침",
    "샤인머스켓 베이컨대파 크림치즈 김말이",
    "사골 토마토 느타리 채소전골",
];

// ---------------------------------------------------------------------------
// A. 후보 다듬기 (공유 표)
// ---------------------------------------------------------------------------

#[test]
fn strings_match_the_shared_fixture() {
    let s = &fixture()["strings"];
    assert_eq!(CATALOG_FALLBACK_NOTICE, s["notice"]);
    assert_eq!(CATALOG_FALLBACK_SUMMARY_HEAD, s["summary_head"]);
    assert_eq!(CATALOG_FALLBACK_SUMMARY_TAIL, s["summary_tail"]);
    assert_eq!(CATALOG_FALLBACK_RECIPE_SOURCE, s["recipe_source"]);
    assert_eq!(CATALOG_FALLBACK_AMOUNT, s["amount"]);
    assert_eq!(CATALOG_FALLBACK_MAX_MENUS as i64, s["max_menus"]);
    // 스키마 기본값과 같은 필요량
    assert_eq!(
        AvailableIngredient::named("x").required_amount,
        CATALOG_FALLBACK_AMOUNT
    );
}

#[test]
fn minutes_penalty_matches_the_shared_fixture() {
    let rows = cases("minutes_penalty");
    assert!(rows.len() >= 15);
    for row in &rows {
        let minutes = row[0].as_i64().unwrap();
        assert_eq!(dish_minutes_penalty(minutes), row[1], "{minutes}");
    }
    // 40분까지는 예전과 같고(20분마다 1점), 그 뒤로는 더 가파르다
    assert_eq!(
        [20, 30, 40].map(dish_minutes_penalty),
        [1, 1, 2],
        "short dishes keep the old penalty"
    );
    assert!(dish_minutes_penalty(70) - dish_minutes_penalty(25) >= 10);
}

#[test]
fn avoids_spicy_matches_the_shared_fixture() {
    let rows = cases("avoids_spicy");
    assert!(rows.len() >= 8);
    for row in &rows {
        assert_eq!(avoids_spicy(&strs(&row[0])), row[1], "{}", row[0]);
    }
    let on =
        |words: &[&str]| avoids_spicy(&words.iter().map(|w| w.to_string()).collect::<Vec<_>>());
    assert!(on(&["매콤한 음식"]));
    assert!(!on(&["매운탕"])); // 요리·재료 이름
    assert!(on(&["매운것"]) && on(&["안 매운 것"]) && on(&["맵지 않게"]));
}

#[test]
fn catalog_nits_match_the_shared_fixture() {
    let cat = catalog();
    let dish = |title: &str| {
        cat.dishes
            .iter()
            .find(|d| d.title == title)
            .unwrap_or_else(|| panic!("{title}"))
    };
    for row in cases("dishes") {
        let d = dish(row["title"].as_str().unwrap());
        assert_eq!(d.minutes, row["minutes"], "{}", d.title);
        assert_eq!(d.main, strs(&row["main"]), "{}", d.title);
        assert_eq!(d.tags, strs(&row["tags"]), "{}", d.title);
        assert_eq!(d.family.as_deref(), row["family"].as_str(), "{}", d.title);
    }
    let spicy = |t: &str| dish(t).tags.iter().any(|x| x == DISH_SPICY_TAG);
    assert!(spicy("황태구이") && spicy("도토리묵무침"));
    assert_eq!(dish("녹두전").minutes, 60);
    assert_eq!(dish("크림리조또").main, ["버섯", "우유", "밥"]);
    for t in ["라면", "계란라면", "김치라면", "떡라면"] {
        assert_eq!(dish(t).family.as_deref(), Some("라면"), "{t}");
    }
    for t in ["군만두", "찐만두", "물만두"] {
        assert_eq!(dish(t).family.as_deref(), Some("만두"), "{t}");
    }
    assert!(dish("비빔만두").family.is_none() && dish("만둣국").family.is_none());
}

#[test]
fn ingredient_matches_follow_the_shared_fixture() {
    let rows = cases("ingredient_matches");
    assert!(rows.len() >= 35);
    for row in &rows {
        let (ingredient, name) = (row[0].as_str().unwrap(), row[1].as_str().unwrap());
        assert_eq!(
            ingredient_matches(ingredient, name),
            row[2].as_bool().unwrap(),
            "{ingredient} / {name}"
        );
    }
    for name in ["돈등심", "돈안심", "돈까스", "돈가스"] {
        assert!(!ingredient_matches("소고기", name), "{name}");
    }
    for name in ["피넛버터", "아몬드버터", "버터와플"] {
        assert!(!ingredient_matches("버터", name), "{name}");
    }
    assert!(!ingredient_matches("감자", "돼지감자"));
    for name in [
        "안성탕면",
        "너구리",
        "진라면",
        "신라면",
        "삼양라면",
        "진라면 매운맛",
    ] {
        assert!(ingredient_matches("라면", name), "{name}");
    }
    // 컵라면은 봉지 라면 요리의 재료로 보지 않는다(기존 `컵` 제외 낱말과 같은 뜻)
    assert!(!ingredient_matches("라면", "육개장 사발면"));
    assert!(ingredient_matches("김치", "맛김치") && ingredient_matches("새우", "대하"));
    assert!(ingredient_matches("황태", "북어포") && ingredient_matches("황태", "먹태"));
    assert!(ingredient_matches("고등어", "고등어통조림"));
}

#[test]
fn candidates_match_the_shared_fixture() {
    let all = cases("candidate_cases");
    assert!(all.len() >= 10);
    for c in &all {
        let name = c["name"].as_str().unwrap();
        let got = candidates(c);
        assert_eq!(serde_json::to_value(&got).unwrap(), c["expect"], "{name}");
        assert_eq!(
            candidates_block(&got),
            c["block"].as_str().unwrap(),
            "{name}"
        );
        let titles: Vec<&str> = got.iter().map(|x| x.title.as_str()).collect();
        let pos = |t: &str| titles.iter().position(|x| *x == t);
        for want in strs(&c["include"]) {
            assert!(pos(&want).is_some(), "{name}: {want} 없음");
        }
        for bad in strs(&c["exclude"]) {
            assert!(pos(&bad).is_none(), "{name}: {bad} 있음");
        }
        for pair in c["order"].as_array().unwrap() {
            let (first, second) = (pair[0].as_str().unwrap(), pair[1].as_str().unwrap());
            let a = pos(first).unwrap_or_else(|| panic!("{name}: {first} 없음"));
            if let Some(b) = pos(second) {
                assert!(a < b, "{name}: {first} 가 {second} 보다 뒤");
            }
        }
        if let Some(group) = c.get("one_of") {
            let group = strs(group);
            let n = titles
                .iter()
                .filter(|t| group.iter().any(|g| g == *t))
                .count();
            assert_eq!(n, 1, "{name}");
        }
        if let Some(group) = c.get("any_of") {
            let group = strs(group);
            assert!(
                titles.iter().any(|t| group.iter().any(|g| g == *t)),
                "{name}"
            );
        }
    }
}

#[test]
fn long_dishes_no_longer_lead_the_candidates() {
    let all = cases("candidate_cases");
    let case = |name: &str| all.iter().find(|c| c["name"] == name).unwrap().clone();
    for name in [
        "long_dishes_go_after_quick_ones",
        "long_dishes_go_after_quick_ones_fridge_only",
    ] {
        let got = candidates(&case(name));
        let titles: Vec<&str> = got.iter().map(|x| x.title.as_str()).collect();
        // Phase 267: 첫 후보는 불고기(같은 점수면 짧은 제목)이고, 제육볶음·제육덮밥은 같은 묶음이라 하나만 남는다
        assert_eq!(titles[0], "불고기", "{name}");
        let long = titles
            .iter()
            .position(|t| *t == "수육" || *t == "보쌈")
            .unwrap_or_else(|| panic!("{name}: 수육·보쌈 없음"));
        let pork: Vec<&str> = titles
            .iter()
            .copied()
            .filter(|t| ["제육볶음", "제육덮밥", "돼지불고기"].contains(t))
            .collect();
        assert_eq!(pork.len(), 1, "{name}: {pork:?}");
        for quick in ["삼겹살구이", "불고기", pork[0]] {
            let at = titles.iter().position(|t| *t == quick).unwrap();
            assert!(at < long, "{name}: {quick}");
        }
    }
    let ribs = candidates(&case("grilled_ribs_before_braised_ribs"));
    let pos = |t: &str| ribs.iter().position(|c| c.title == t).unwrap();
    assert!(pos("LA갈비구이") < pos("갈비찜"));
}

#[test]
fn long_classics_stay_when_the_fridge_fully_supports_them() {
    // 더 빼는 점수에는 상한이 있다 — 재료가 다 있는 육개장(90분)은 후보에서 사라지지 않는다
    assert_eq!(DISH_LONG_PENALTY_MAX, 9);
    assert_eq!([70, 90, 100].map(dish_minutes_penalty), [12, 13, 15]);
    let all = cases("candidate_cases");
    for name in [
        "classic_fridge_keeps_a_long_classic",
        "classic_fridge_keeps_a_long_classic_fridge_only",
    ] {
        let case = all.iter().find(|c| c["name"] == name).unwrap();
        let got = candidates(case);
        assert_eq!(got.len(), DISH_CANDIDATE_LIMIT, "{name}");
        assert!(
            got.iter()
                .any(|c| c.title == "육개장" || c.title == "갈비찜"),
            "{name}"
        );
    }
}

#[test]
fn avoided_optional_row_is_not_listed_as_owned() {
    // 후보(프롬프트 참고용)는 남지만(모델이 조리법을 맞춘다), 못 먹는 부재료 품목은 가진 재료로 적지 않는다
    let all = cases("candidate_cases");
    let case = all
        .iter()
        .find(|c| c["name"] == "avoided_optional_is_not_listed_as_owned")
        .unwrap();
    let got = candidates(case);
    let gimbap = got.iter().find(|c| c.title == "김밥").expect("김밥 후보");
    assert!(
        !gimbap
            .owned_main
            .iter()
            .chain(&gimbap.owned_optional)
            .any(|n| n == "계란")
    );
    assert!(!gimbap.owned_optional.is_empty());
}

#[test]
fn in_catalog_variant_titles_match_the_shared_fixture() {
    let rows = cases("in_catalog");
    assert!(rows.len() >= 100);
    for row in &rows {
        let title = row[0].as_str().unwrap();
        assert_eq!(in_catalog(title), row[1].as_str(), "{title}");
    }
    // 같은 요리의 다른 종류에 쓰는 재료를 앞에 붙인 제목은 그 요리다
    assert_eq!(in_catalog("김치 참치 계란 볶음밥"), Some("볶음밥"));
    assert_eq!(in_catalog("바지락 애호박 두부 된장국"), Some("된장국"));
    assert_eq!(in_catalog("참치 계란 김밥"), Some("김밥"));
    // 신고 제목과 지어낸 제목은 여전히 목록의 요리가 아니다
    for title in [
        "샤인머스켓 미나리 오리엔탈 무침",
        "샤인머스켓 베이컨대파 크림치즈 김말이",
        "사골 토마토 느타리 채소전골",
        "사골 토마토 느타리 버섯전골",
        "미나리 순두부 달걀찜",
        "토마토 된장국",
        "치즈 미역국",
        "우유 김치찌개",
        "샤인머스켓 김치 참치 볶음밥",
        "김치 참치 계란 햄 볶음밥", // 앞에 붙은 낱말은 3개까지
    ] {
        assert!(rows.iter().any(|r| r[0] == title), "{title}");
        assert_eq!(in_catalog(title), None, "{title}");
    }
    assert!(rows.iter().filter(|r| r[1].is_null()).count() >= 75);
    // 재료 나열 검사 면제도 따라온다(그대로 먹는 재료 제목은 그대로 걸린다)
    let names = ["김치", "참치", "계란", "밥"];
    let listed = named("김치 참치 계란 볶음밥", &names);
    assert_eq!(
        unreal_title_reason(&listed.title, &names, true),
        Some("ingredient_list")
    );
    assert_eq!(unreal_menu_reason(&listed, &[], &[]), None);
    let fruit = named(
        "샤인머스켓 김치 참치 볶음밥",
        &["샤인머스켓", "김치", "참치", "밥"],
    );
    assert_eq!(unreal_menu_reason(&fruit, &[], &[]), Some("as_is"));
}

// ---------------------------------------------------------------------------
// B. 실제 요리 목록으로 대신 만들기 — 순수 함수 (공유 표)
// ---------------------------------------------------------------------------

#[test]
fn fallback_menus_match_the_shared_fixture() {
    let all = cases("fallback_cases");
    assert!(all.len() >= 12);
    for c in &all {
        let name = c["name"].as_str().unwrap();
        let got: Vec<Value> = fallback(c).iter().map(menu_json).collect();
        assert_eq!(Value::Array(got.clone()), c["menus"], "{name}");
        assert!(got.len() <= CATALOG_FALLBACK_MAX_MENUS, "{name}");
    }
}

#[test]
fn fallback_menus_hold_only_what_we_know() {
    let cat = catalog();
    let mut built_any = 0;
    for c in cases("fallback_cases") {
        let name = c["name"].as_str().unwrap().to_string();
        let o = opts(&c);
        let inv = inventory(c["inventory"].as_str().unwrap());
        let cands = candidates(&c);
        let menus = fallback(&c);
        built_any += menus.len();
        // 종류가 다른 후보가 있으면 서로 다른 종류를 고른다
        let mut types: Vec<&str> = cands.iter().map(|x| x.dish_type.as_str()).collect();
        types.sort_unstable();
        types.dedup();
        if menus.len() == 2 && types.len() > 1 {
            assert_ne!(menus[0].dish_type, menus[1].dish_type, "{name}");
        }
        for menu in &menus {
            let dish = cat.dishes.iter().find(|d| d.title == menu.title).unwrap();
            let cand = cands.iter().find(|x| x.title == menu.title).unwrap();
            // 목록의 값만: 제목·조리 시간·종류, 난이도는 스키마 기본값
            assert_eq!(menu.cook_minutes, Some(dish.minutes), "{name}");
            assert_eq!(menu.dish_type.as_deref(), Some(dish.dish_type.as_str()));
            assert_eq!(menu.difficulty, "보통");
            assert_eq!(
                menu.summary,
                format!(
                    "{CATALOG_FALLBACK_SUMMARY_HEAD}{}{CATALOG_FALLBACK_SUMMARY_TAIL}",
                    cand.main.join(", ")
                )
            );
            // 주재료가 모두 냉장고에 있는 후보만(있다고 치는 밥도 실제로 있어야 한다)
            assert!(
                cand.missing.is_empty() && cand.main.len() == dish.main.len(),
                "{name}"
            );
            // 재료는 모두 실제 냉장고 품목(이름·번호·보유량 그대로), 분량은 지어내지 않는다
            assert!(!menu.available_ingredients.is_empty(), "{name}");
            let mut ids: Vec<i64> = Vec::new();
            for a in &menu.available_ingredients {
                let id = a.matched_item_id.expect("matched_item_id");
                let row = inv.iter().find(|r| r.id == id).expect("fridge row");
                assert_eq!(a.name, row.name, "{name}");
                assert_eq!(a.required_amount, "적당량");
                assert_eq!(a.fridge_quantity, Some(row.quantity));
                assert_eq!(a.fridge_unit.as_deref(), Some(row.unit.as_str()));
                assert_eq!(a.days_until_expiry, row.days_until_expiry);
                assert_eq!(a.insufficient, None);
                // 그대로 먹는 재료는 사용자가 고른 것만
                assert!(!row.eat_as_is() || o.selected.contains(&id), "{name}");
                assert!(!ids.contains(&id), "{name}");
                ids.push(id);
            }
            let owned: Vec<&String> = cand.owned_main.iter().chain(&cand.owned_optional).collect();
            let listed: Vec<&String> = menu.available_ingredients.iter().map(|a| &a.name).collect();
            assert_eq!(listed, owned, "{name}");
            // 부족 재료·양념·가격·유튜브는 비운다
            assert!(menu.missing_ingredients.is_empty() && menu.pantry_seasonings.is_empty());
            let as_json = serde_json::to_value(menu).unwrap();
            assert!(as_json["estimated_missing_cost_nearby_krw"].is_null());
            assert!(as_json["estimated_missing_cost_online_krw"].is_null());
            assert!(menu.youtube_url.is_none() && menu.youtube_video_id.is_none());
            assert!(menu.youtube_title.is_none());
            // 레시피는 검색 링크(주소 검사를 그대로 통과한다)
            assert_eq!(menu.recipe_source, "만개의레시피 검색");
            let url = menu.recipe_url.as_deref().unwrap();
            assert!(url.starts_with("https://www.10000recipe.com/recipe/list.html?q="));
            assert_eq!(sanitize_recipe_url(Some(url)).as_deref(), Some(url));
            // 실제로 없는 요리 이름 검사를 통과하고, 목록의 요리다
            let names = unreal_check_names(menu, &inv);
            assert_eq!(
                unreal_title_reason(&menu.title, &names, true),
                None,
                "{name}"
            );
            assert_eq!(unreal_menu_reason(menu, &inv, &o.selected), None, "{name}");
            assert_eq!(in_catalog(&menu.title), Some(menu.title.as_str()));
            // 조건을 지킨다: 조리 시간·못 먹는 재료·고른 재료
            assert!(!cook_time_exceeds(menu.cook_minutes, o.max_cook_minutes));
            for ex in &o.avoid {
                assert!(
                    !menu
                        .available_ingredients
                        .iter()
                        .any(|a| avoid_hit(ex, &a.name)),
                    "{name}"
                );
            }
            if !o.selected.is_empty() {
                assert!(!menu.used_selected_items.is_empty(), "{name}");
            }
            // 스키마 검증(다시 읽어도 같다)
            let again = RecommendedMenu::from_value(&serde_json::to_value(menu).unwrap()).unwrap();
            assert_eq!(&again, menu, "{name}");
        }
    }
    assert!(built_any >= 15, "{built_any}");
}

async fn verify(
    menus: Vec<RecommendedMenu>,
    inv: &[InventoryRow],
    o: &Opts,
    fridge_only: bool,
) -> AgentOutput {
    let settings = Settings::for_tests();
    let yt = FakeYoutube::default();
    verify_and_match_output(
        &settings,
        &AgentOutput::with_menus("서울", menus),
        inv,
        VerifyOptions {
            exclude_ingredients: &o.avoid,
            selected_item_ids: &o.selected,
            fridge_only,
            prioritize_expiring: o.prioritize_expiring,
            verify_youtube: false,
            youtube: &yt,
        },
    )
    .await
}

#[tokio::test]
async fn fallback_menus_pass_the_verification_and_policy_steps_unchanged() {
    for c in cases("fallback_cases") {
        let name = c["name"].as_str().unwrap().to_string();
        let o = opts(&c);
        let inv = inventory(c["inventory"].as_str().unwrap());
        let menus = fallback(&c);
        if menus.is_empty() {
            continue;
        }
        for fridge_only in [o.fridge_only, true] {
            // 검증 단계: 모든 재료가 냉장고 품목과 맞고(냉장고 재료 전용에서도) 그대로 남는다
            let verified = verify(menus.clone(), &inv, &o, fridge_only).await;
            assert_eq!(
                sorted_titles(&verified.menus),
                sorted_titles(&menus),
                "{name}"
            );
            for again in &verified.menus {
                let menu = menus.iter().find(|m| m.title == again.title).unwrap();
                assert_eq!(again, menu, "{name}");
            }
            // 고른 재료를 다 쓰므로 "다른 재료를 함께 썼다"는 안내가 붙지 않는다
            assert_eq!(verified.fallback_notice, None, "{name}");
            // 정책 단계: 하나도 빠지지 않고, 다시 만들지도 않는다(이유 줄·종류도 그대로)
            let algo = MenuAlgorithmOptions {
                max_cook_minutes: o.max_cook_minutes,
                prioritize_expiring: o.prioritize_expiring,
                style_preference: None,
            };
            let (out, notices, unreal, rebuilt) =
                apply_menu_algorithm_traced(verified, &inv, &o.history, &o.avoid, &algo);
            assert!(notices.is_empty(), "{name}: {notices:?}");
            assert_eq!((unreal, rebuilt), (UnrealStats::default(), 0), "{name}");
            assert_eq!(sorted_titles(&out.menus), sorted_titles(&menus), "{name}");
            for again in &out.menus {
                let menu = menus.iter().find(|m| m.title == again.title).unwrap();
                assert_eq!(again, menu, "{name}");
            }
        }
    }
}

#[test]
fn fallback_needs_a_complete_candidate() {
    // 후보가 없으면 만들지 않는다
    assert!(fallback(&fallback_case("as_is_only_has_no_candidate")).is_empty());
    assert!(
        fallback(&fallback_case(
            "complaint_selected_eat_as_is_has_no_candidate"
        ))
        .is_empty()
    );
    // 후보는 있지만 밥이 냉장고에 없으면(일반 요청에서만 있다고 친다) 만들지 않는다
    let rice = fallback_case("only_incomplete_candidates_rice_is_not_in_the_fridge");
    assert!(!candidates(&rice).is_empty() && fallback(&rice).is_empty());
    // 계란 하나: 밥이 필요한 계란볶음밥·계란밥은 건너뛴다
    let egg = fallback(&fallback_case("one_egg_rice_is_not_assumed"));
    assert!(!egg.is_empty());
    assert!(
        !titles_of(&egg)
            .iter()
            .any(|t| *t == "계란볶음밥" || *t == "계란밥")
    );
    // 주재료가 모자란 후보(`missing`)는 쓰지 않는다
    let inv = inventory("complaint");
    let base = candidates(&fallback_case("complaint_normal"));
    let mut short = base[0].clone();
    short.missing = vec!["두부".into()];
    assert!(catalog_fallback_menu(&short, &inv, &[], &[]).is_none());
    // 목록에 없는 제목·없는 품목 이름은 만들지 않는다
    let mut unknown = base[0].clone();
    unknown.title = "없는 요리".into();
    assert!(catalog_fallback_menu(&unknown, &inv, &[], &[]).is_none());
    let mut gone = base[0].clone();
    gone.owned_main = vec!["없는 품목".into()];
    assert!(catalog_fallback_menu(&gone, &inv, &[], &[]).is_none());
    assert!(catalog_fallback_menu(&base[0], &inv, &[], &[]).is_some());
    // 같은 이름의 품목이 둘이면 후보를 고를 때 맞은 앞(임박) 품목을 쓴다
    let tofu = fallback(&fallback_case("same_name_rows_use_the_first_row"));
    let ids: Vec<Option<i64>> = tofu[0]
        .available_ingredients
        .iter()
        .filter(|a| a.name == "두부")
        .map(|a| a.matched_item_id)
        .collect();
    assert_eq!(ids, [Some(2)]);
}

#[test]
fn fallback_skips_dishes_with_an_avoided_optional_ingredient() {
    let cat = catalog();
    let dish = |t: &str| cat.dishes.iter().find(|d| d.title == t).unwrap();
    let gimbap = dish("김밥");
    assert!(gimbap.optional.iter().any(|o| o == "계란"));
    assert!(gimbap.optional.iter().any(|o| o == "햄"));
    // Phase 267 보완: 대신 만드는 메뉴는 금방 만드는 대표 가정식(30분 이하)을 먼저 고른다 — 김밥(40분)은 첫
    // 메뉴가 아니지만, 못 먹는 재료가 없으면 만들 수는 있다
    let plain = fallback_case("gimbap_without_avoid");
    let first = &fallback(&plain)[0];
    assert!(catalog_fallback_staple(first) && first.cook_minutes.unwrap() <= 30);
    let gimbap_cand = candidates(&plain)
        .into_iter()
        .find(|c| c.title == "김밥")
        .unwrap();
    let plain_inv = inventory(plain["inventory"].as_str().unwrap());
    assert!(catalog_fallback_menu(&gimbap_cand, &plain_inv, &[], &[]).is_some());
    for name in [
        "avoided_optional_egg_blocks_gimbap",
        "avoided_optional_egg_blocks_gimbap_even_with_egg_in_the_fridge",
        "avoided_pork_blocks_dishes_with_ham_optional", // 가공품: 돼지고기 → 햄
    ] {
        let case = fallback_case(name);
        // 후보(프롬프트 참고용)에는 남아 있지만 대신 만들지는 않는다
        assert!(
            candidates(&case).iter().any(|c| c.title == "김밥"),
            "{name}"
        );
        let menus = fallback(&case);
        assert!(!menus.is_empty(), "{name}");
        assert!(!titles_of(&menus).contains(&"김밥"), "{name}");
        for menu in &menus {
            let d = dish(&menu.title);
            for ex in &opts(&case).avoid {
                assert!(
                    !d.main.iter().chain(&d.optional).any(|n| avoid_hit(ex, n)),
                    "{name}: {}",
                    menu.title
                );
            }
        }
    }
    // 한 요리만 봐도 같다
    let s = |v: &[&str]| v.iter().map(|x| x.to_string()).collect::<Vec<String>>();
    assert!(catalog_fallback_avoided(gimbap, &s(&["계란"])));
    assert!(catalog_fallback_avoided(gimbap, &s(&["돼지고기"])));
    assert!(!catalog_fallback_avoided(gimbap, &s(&["새우"])));
    assert!(!catalog_fallback_avoided(gimbap, &[]));
    // 매운 음식을 피하면 `매운` 태그 요리는 만들지 않는다
    assert!(catalog_fallback_avoided(dish("김치찌개"), &s(&["매운것"])));
    for name in ["avoided_spicy_blocks_spicy_dishes", "avoided_spicy_ramen"] {
        let menus = fallback(&fallback_case(name));
        assert!(!menus.is_empty(), "{name}");
        for menu in &menus {
            assert!(
                !dish(&menu.title).tags.iter().any(|t| t == DISH_SPICY_TAG),
                "{name}: {}",
                menu.title
            );
        }
    }
}

#[test]
fn fallback_skips_disliked_and_recent_dishes() {
    assert_eq!(
        titles_of(&fallback(&fallback_case("pork_and_beef")))[0],
        // Phase 267: 후보 점수 변경
        "불고기"
    );
    // `별로예요`를 준 메뉴는 만들지 않는다 — 그것뿐이면 대신 만들지 않는다(Phase 249 대로)
    let menus = fallback(&fallback_case("disliked_dish_is_skipped"));
    assert!(!menus.is_empty() && !titles_of(&menus).contains(&"삼겹살구이"));
    assert!(fallback(&fallback_case("only_disliked_dish_means_no_fallback")).is_empty());
    // 최근 추천·요리한 메뉴는 새 메뉴가 있으면 쓰지 않고, 그것뿐이면 쓴다
    let fresh = fallback(&fallback_case(
        "recent_and_cooked_are_skipped_when_a_new_dish_remains",
    ));
    assert_eq!(fresh.len(), 2);
    assert!(
        !titles_of(&fresh)
            .iter()
            .any(|t| *t == "삼겹살구이" || *t == "제육볶음")
    );
    for name in [
        "only_recent_dish_is_still_used",
        "only_cooked_dish_is_still_used",
    ] {
        assert_eq!(
            titles_of(&fallback(&fallback_case(name))),
            ["알리오올리오"],
            "{name}"
        );
    }
}

#[test]
fn fallback_reason_line_never_says_fridge_only() {
    let mut built = 0;
    for case in cases("fallback_cases") {
        let name = case["name"].as_str().unwrap().to_string();
        let inv = inventory(case["inventory"].as_str().unwrap());
        for menu in fallback(&case) {
            built += 1;
            assert!(is_catalog_fallback_menu(&menu), "{name}");
            assert!(
                !menu
                    .reason_line
                    .as_deref()
                    .unwrap_or("")
                    .contains("냉장고 재료만"),
                "{name}"
            );
            // 정책 단계가 다시 계산해도 같다
            assert_eq!(build_reason_line(&menu, &inv), menu.reason_line, "{name}");
        }
    }
    assert!(built >= 30, "{built}");
    // 소고기 하나로 만든 불고기(30분): 내세울 이유가 없으면 이유 줄은 없다
    let beef = fallback(&fallback_case(
        "beef_only_reason_line_does_not_say_fridge_only",
    ));
    assert_eq!(beef[0].title, "불고기");
    assert_eq!(beef[0].reason_line, None);
    // 모델이 만든 같은 재료의 메뉴는 예전 그대로다
    let inv = inventory("beef_only");
    let mut plain = beef[0].clone();
    plain.summary = "요약".into();
    assert!(!is_catalog_fallback_menu(&plain));
    assert_eq!(
        build_reason_line(&plain, &inv).as_deref(),
        Some("냉장고 재료만")
    );
    // 정책 단계 전체를 거쳐도(이유 줄을 다시 만든다) 같다
    let (out, _, _, n) = apply_menu_algorithm_traced(
        AgentOutput::with_menus("서울", invented()),
        &inv,
        &MenuHistory::default(),
        &[],
        &MenuAlgorithmOptions::default(),
    );
    assert!(n >= 1 && out.menus[0].title == "불고기");
    assert!(out.menus.iter().all(|m| m.reason_line.is_none()));
}

#[test]
fn fallback_notice_goes_first_and_survives_truncation() {
    let long: Vec<String> = ["가", "나", "다"]
        .iter()
        .map(|c| format!("{}.", c.repeat(120)))
        .collect();
    let mut notices = long.clone();
    notices.push(CATALOG_FALLBACK_NOTICE.to_string());
    let out = AgentOutput::with_menus("서울", vec![named("김치찌개", &["김치"])]);
    let merged = merge_notices(out.clone(), &notices)
        .fallback_notice
        .unwrap();
    assert_eq!(merged.chars().count(), 300);
    assert!(merged.starts_with(&format!("{CATALOG_FALLBACK_NOTICE} {}", long[0])));
    // 모델의 안내 글이 있어도 맨 앞이다
    let noted = AgentOutput {
        fallback_notice: Some("라".repeat(200)),
        ..out.clone()
    };
    let merged = merge_notices(
        noted.clone(),
        &[long[0].clone(), CATALOG_FALLBACK_NOTICE.to_string()],
    )
    .fallback_notice
    .unwrap();
    assert!(merged.starts_with(CATALOG_FALLBACK_NOTICE));
    // 대신 고르지 않은 실행은 예전 순서 그대로
    let merged = merge_notices(noted, &["안내 하나.".to_string()])
        .fallback_notice
        .unwrap();
    assert_eq!(merged, format!("{} 안내 하나.", "라".repeat(200)));
}

#[test]
fn policy_fallback_respects_avoided_optional_and_disliked() {
    // 계란을 못 먹는 가구: 김밥(부재료 계란)은 대신 만들지 않는다
    let inv = inventory("gimbap");
    let run = |avoid: &[String], history: &MenuHistory, inv: &[InventoryRow], fridge_only: bool| {
        apply_menu_algorithm_traced(
            AgentOutput {
                fridge_only,
                ..AgentOutput::with_menus("서울", invented())
            },
            inv,
            history,
            avoid,
            &MenuAlgorithmOptions::default(),
        )
    };
    let (out, notices, _, built) = run(&[], &MenuHistory::default(), &inv, false);
    // Phase 267 보완: 금방 만드는 대표 가정식을 먼저 고른다 — 김밥(40분)은 만들 수 있지만 첫 두 메뉴는 아니다
    assert!(built >= 1 && out.menus.iter().all(catalog_fallback_staple));
    assert_eq!(notices[0], CATALOG_FALLBACK_NOTICE);
    let (out, _, _, built) = run(&["계란".to_string()], &MenuHistory::default(), &inv, false);
    assert!(built >= 1 && out.menus.len() == built);
    assert!(!titles_of(&out.menus).contains(&"김밥"));
    // `별로예요`를 준 메뉴뿐이면 대신 만들지 않고 Phase 249 대로 끝낸다
    let pasta = inventory("spaghetti_only");
    let disliked = MenuHistory {
        disliked_titles: vec!["알리오올리오".into()],
        ..Default::default()
    };
    let (out, notices, _, built) = run(&[], &disliked, &pasta, true);
    assert_eq!(built, 0);
    assert!(!titles_of(&out.menus).contains(&"알리오올리오"));
    assert!(!notices.iter().any(|n| n == CATALOG_FALLBACK_NOTICE));
    let (out, _, _, built) = run(&[], &MenuHistory::default(), &pasta, true);
    assert_eq!((built, titles_of(&out.menus)), (1, vec!["알리오올리오"]));
}

// ---------------------------------------------------------------------------
// B. 정책 단계(최종 권한자): 모두 걸렸을 때만 대신 만든다
// ---------------------------------------------------------------------------

fn policy(
    menus: Vec<RecommendedMenu>,
    inv: &[InventoryRow],
    selected: &[i64],
    fridge_only: bool,
) -> (AgentOutput, Vec<String>, UnrealStats, usize) {
    let out = AgentOutput {
        fridge_only,
        selected_item_ids: selected.to_vec(),
        fallback_notice: Some("샤인머스켓으로 색다른 요리를 골랐어요.".into()),
        ..AgentOutput::with_menus("서울", menus)
    };
    apply_menu_algorithm_traced(
        out,
        inv,
        &MenuHistory::default(),
        &[],
        &MenuAlgorithmOptions::default(),
    )
}

#[test]
fn all_flagged_menus_are_replaced_by_catalog_dishes() {
    let inv = inventory("complaint");
    let (out, notices, unreal, built) = policy(invented(), &inv, &[], false);
    assert_eq!(sorted_titles(&out.menus), ["돼지고기김치찌개", "제육볶음"]);
    // 지어낸 제목은 하나도 남지 않는다
    for t in INVENTED_TITLES {
        assert!(!titles_of(&out.menus).contains(&t), "{t}");
    }
    // 메뉴 내용은 순수 함수 결과(공유 표)와 같다 — 순서만 정렬 단계가 정한다
    let expected = fallback_case("complaint_normal");
    for menu in &out.menus {
        let want = expected["menus"]
            .as_array()
            .unwrap()
            .iter()
            .find(|m| m["title"] == menu.title.as_str())
            .unwrap();
        assert_eq!(&menu_json(menu), want);
    }
    // 안내 문구가 나가고, 모델이 쓴 안내 글(빠진 메뉴에 대한 글)은 지운다
    assert_eq!(notices, [CATALOG_FALLBACK_NOTICE]);
    assert_eq!(out.fallback_notice, None);
    // Phase 267: 세부 사유별 수(`kinds`)는 따로 본다
    assert_eq!((unreal.dropped, unreal.kept, built), (3, 0, 2));

    // 그대로 먹는 재료 제목뿐일 때도(예전에는 첫 메뉴 하나를 뒀다) 대신 만든다
    let as_is = invented()[..2].to_vec();
    let (out, notices, unreal, built) = policy(as_is, &inv, &[], false);
    assert_eq!(sorted_titles(&out.menus), ["돼지고기김치찌개", "제육볶음"]);
    assert_eq!(notices, [CATALOG_FALLBACK_NOTICE]);
    assert_eq!((unreal.dropped, unreal.kept, built), (2, 0, 2));

    // `apply_menu_algorithm`(실행 요약 없는 쪽)도 같은 결과
    let (plain, plain_notices) = apply_menu_algorithm(
        AgentOutput::with_menus("서울", invented()),
        &inv,
        &MenuHistory::default(),
        &[],
        &MenuAlgorithmOptions::default(),
    );
    assert_eq!(
        sorted_titles(&plain.menus),
        ["돼지고기김치찌개", "제육볶음"]
    );
    assert_eq!(plain_notices, [CATALOG_FALLBACK_NOTICE]);
}

#[test]
fn no_complete_candidate_keeps_the_phase249_outcome() {
    // 후보가 없는 냉장고(그대로 먹는 재료뿐): 걸린 메뉴 가운데 첫 메뉴 하나를 둔다
    let inv = inventory("as_is_only");
    let fruit = vec![named(
        "샤인머스켓 요거트 무침",
        &["샤인머스켓", "딸기 요거트"],
    )];
    let (out, notices, unreal, built) = policy(fruit, &inv, &[], false);
    assert_eq!(titles_of(&out.menus), ["샤인머스켓 요거트 무침"]);
    assert!(notices.is_empty());
    // Phase 267: 세부 사유별 수(`kinds`)는 따로 본다
    assert_eq!((unreal.dropped, unreal.kept, built), (0, 1, 0));
    // 모델이 쓴 안내 글은 그대로 둔다(메뉴가 그대로이므로)
    assert!(out.fallback_notice.is_some());

    // 후보는 있지만 주재료가 모두 있는 것이 없다(밥이 없음): 재료 나열 제목을 그대로 둔다
    let inv = inventory("curry_powder_only");
    let listed = vec![named(
        "카레 감자 당근 양파 볶음",
        &["카레가루", "감자", "당근", "양파"],
    )];
    let (out, notices, unreal, built) = policy(listed, &inv, &[], false);
    assert_eq!(titles_of(&out.menus), ["카레 감자 당근 양파 볶음"]);
    assert!(notices.is_empty());
    assert_eq!((unreal.dropped, unreal.kept, built), (0, 1, 0));
}

#[test]
fn one_unflagged_menu_gets_the_missing_slot_filled() {
    let inv = inventory("complaint");
    // Phase 267: 걸리지 않은 메뉴가 하나 남았으면 지어낸 제목을 되살리지 않고 목록의 후보로 모자란 자리
    // 하나를 채운다(Phase 249·250 은 재료 나열 제목을 되살렸다). 자세한 것은 `phase267_real_dishes.rs`.
    let mut menus = invented()[..2].to_vec();
    menus.push(named("미나리 순두부 달걀찜", &["미나리", "순두부", "달걀"]));
    menus.push(named("순두부찌개", &["순두부", "달걀"]));
    let (out, notices, unreal, built) = policy(menus, &inv, &[], false);
    assert_eq!(out.menus.len(), 2);
    assert!(titles_of(&out.menus).contains(&"순두부찌개"));
    assert!(!titles_of(&out.menus).contains(&"미나리 순두부 달걀찜"));
    assert!(out.menus.iter().all(|m| in_catalog(&m.title).is_some()));
    assert_eq!(notices, [CATALOG_PARTIAL_FILL_NOTICE]);
    assert_eq!((unreal.dropped, unreal.kept, built), (3, 0, 1));
    // 모델이 쓴 안내 글은 그대로 둔다(남은 메뉴에 대한 글이다)
    assert!(out.fallback_notice.is_some());

    // 걸린 메뉴가 없으면 아무 일도 없다
    let real = vec![
        named("순두부찌개", &["순두부"]),
        named("미나리무침", &["미나리"]),
    ];
    let (out, notices, unreal, built) = policy(real, &inv, &[], false);
    assert_eq!(out.menus.len(), 2);
    assert!(notices.is_empty());
    assert_eq!((unreal, built), (UnrealStats::default(), 0));

    // Phase 252: 메뉴가 하나도 없을 때(모델이 0개를 냈거나 다른 사유로 모두 빠짐)도 대신 만든다
    // (자세한 것은 `phase252_no_menu_fallback.rs`)
    let (out, notices, unreal, built) = policy(vec![], &inv, &[], false);
    assert_eq!(sorted_titles(&out.menus), ["돼지고기김치찌개", "제육볶음"]);
    assert_eq!(notices, [CATALOG_FALLBACK_NOTICE]);
    assert_eq!((unreal, built), (UnrealStats::default(), 2));
}

#[test]
fn fridge_only_and_selected_items_shape_the_fallback() {
    let inv = inventory("complaint");
    // 냉장고 재료 전용: 만든 메뉴는 냉장고 품목만 담는다
    let (out, notices, _, built) = policy(invented(), &inv, &[], true);
    assert_eq!((out.menus.len(), built), (2, 2));
    assert_eq!(notices, [CATALOG_FALLBACK_NOTICE]);
    for menu in &out.menus {
        assert!(menu.missing_ingredients.is_empty() && menu.pantry_seasonings.is_empty());
        assert!(!menu.available_ingredients.is_empty());
        for a in &menu.available_ingredients {
            assert!(inv.iter().any(|r| Some(r.id) == a.matched_item_id));
        }
    }
    // 메뉴 내용은 순수 함수 결과(공유 표)와 같다 — 순서만 정렬 단계(임박 재료 점수)가 정한다
    let by_title = |mut menus: Vec<Value>| {
        menus.sort_by_key(|m| m["title"].as_str().unwrap().to_string());
        menus
    };
    assert_eq!(
        by_title(out.menus.iter().map(menu_json).collect()),
        by_title(
            fallback_case("complaint_fridge_only")["menus"]
                .as_array()
                .unwrap()
                .clone()
        )
    );

    // 미나리(2)를 골랐다: 대신 만든 메뉴는 미나리를 쓴다
    let listed = vec![named("미나리 순두부 달걀찜", &["미나리", "순두부", "달걀"])];
    let (out, notices, _, built) = policy(listed.clone(), &inv, &[2], false);
    assert!(built >= 1 && out.menus.len() == built);
    assert_eq!(notices, [CATALOG_FALLBACK_NOTICE]);
    for menu in &out.menus {
        assert_eq!(menu.used_selected_items, ["미나리"]);
        assert!(
            menu.reason_line
                .as_deref()
                .unwrap()
                .contains("고른 재료 사용")
        );
    }

    // 샤인머스켓(1)을 골랐다: 그것을 쓰는 후보가 없으므로 Phase 249 그대로(걸린 메뉴를 둔다)
    let (out, notices, unreal, built) = policy(listed, &inv, &[1], false);
    assert_eq!(titles_of(&out.menus), ["미나리 순두부 달걀찜"]);
    assert!(notices.is_empty());
    assert_eq!((unreal.dropped, unreal.kept, built), (0, 1, 0));
}

#[test]
fn fallback_respects_cook_time_avoid_and_history() {
    let inv = inventory("complaint");
    let avoid = vec!["돼지고기".to_string(), "매운것".to_string()];
    let history = MenuHistory {
        recent_titles: vec!["된장국".into()],
        ..Default::default()
    };
    let (out, notices, _, built) = apply_menu_algorithm_traced(
        AgentOutput::with_menus("서울", invented()),
        &inv,
        &history,
        &avoid,
        &MenuAlgorithmOptions {
            max_cook_minutes: Some(15),
            prioritize_expiring: true,
            style_preference: None,
        },
    );
    assert!(built >= 1 && out.menus.len() == built);
    // 대신 골랐다는 안내가 맨 앞이고, 못 먹는 재료로 먼저 빠진 메뉴(베이컨)의 안내가 뒤따른다
    assert_eq!(notices.len(), 2, "{notices:?}");
    assert_eq!(notices[0], CATALOG_FALLBACK_NOTICE);
    let cat = catalog();
    for menu in &out.menus {
        let dish = cat.dishes.iter().find(|d| d.title == menu.title).unwrap();
        assert!(menu.cook_minutes.unwrap() <= 15, "{}", menu.title);
        assert!(
            !dish.tags.iter().any(|t| t == DISH_SPICY_TAG),
            "{}",
            menu.title
        );
        assert!(
            !menu
                .available_ingredients
                .iter()
                .any(|a| a.name.contains("돼지고기"))
        );
        // 최근에 추천한 메뉴는 뒤로 밀려 고르지 않는다
        assert_ne!(menu.title, "된장국");
    }
}

// ---------------------------------------------------------------------------
// B. 실행 요약
// ---------------------------------------------------------------------------

#[test]
fn worker_trace_with_the_fallback_marker_is_accepted() {
    let trace = json!({
        "generations": 2,
        "menus": 2,
        "rejections": {"unreal_dish": 6},
        "dropped": {"avoid": 0, "cook_time": 0, "fridge_only": 0, "verification": 0, "unreal": 6},
        "fallback": {"regenerate_failed": false, "fallback_notice": false, "catalog_fallback": true},
        "catalog": {"candidates": 12, "in_catalog": 2, "off_catalog": 0},
    });
    assert_eq!(validate_worker_trace(&trace), Some(trace));
    // 수치가 아닌 값(요리 이름)이 섞이면 통째로 버린다
    let hostile = json!({"fallback": {"catalog_fallback": "돼지고기김치찌개"}});
    assert_eq!(validate_worker_trace(&hostile), None);
}

// ---------------------------------------------------------------------------
// B. fast 경로 끝에서 끝까지
// ---------------------------------------------------------------------------

fn live_settings(pipeline: &str) -> Arc<Settings> {
    let mut s = Settings::for_tests();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = pipeline.into();
    s.openai_api_key = "sk-test".into();
    s.openai_fallback_models = String::new();
    s.gemini_api_key = String::new();
    if pipeline == "deepagents" {
        s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
        s.py_ai_worker_token = "worker-secret".into();
    }
    Arc::new(s)
}

/// 공유 표의 냉장고를 가구 재고로(남은 일수 → 유통기한).
fn items(key: &str) -> Vec<InventoryItem> {
    fixture()["inventories"][key]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| InventoryItem {
            id: r["id"].as_i64().unwrap(),
            name: r["name"].as_str().unwrap().into(),
            category: r["category"].as_str().unwrap().into(),
            quantity: 1.0,
            unit: "개".into(),
            expiry_date: r["days_until_expiry"]
                .as_i64()
                .map(|d| fridge_server::time::today_kst() + chrono::Duration::days(d)),
            ..Default::default()
        })
        .collect()
}

struct FakeWorker {
    calls: Mutex<usize>,
    reply: WorkerResult,
}

#[async_trait]
impl PyWorkerApi for FakeWorker {
    async fn run_deepagents(&self, _settings: &Settings, _body: &Value) -> WorkerResult {
        *self.calls.lock().unwrap() += 1;
        self.reply.clone()
    }
}

struct Run {
    out: AgentOutput,
    trace: Value,
    llm_calls: usize,
    worker_calls: usize,
}

async fn run(
    pipeline: &str,
    model_output: AgentOutput,
    worker: Option<WorkerResult>,
    request: &MenuRecommendationRequest,
) -> Run {
    let s = live_settings(pipeline);
    let fakes = Fakes::new(model_output, Some((100, 10, 110)));
    let worker = worker.map(|reply| {
        Arc::new(FakeWorker {
            calls: Mutex::new(0),
            reply,
        })
    });
    let mut svc = fakes.services(s.clone());
    if let Some(w) = &worker {
        svc = svc.with_py_worker(w.clone());
    }
    let mut ctx = AiUsageContext::new(
        s.clone(),
        Arc::new(MemoryUsageStore::default()),
        Arc::new(ReservationRegistry::default()),
        None,
    );
    let household = HouseholdInfo::default();
    let (out, _) = generate_menu_recommendation(
        &svc,
        &household,
        &items("complaint"),
        request,
        None,
        &mut ctx,
    )
    .await
    .unwrap();
    let trace: Value =
        serde_json::from_str(&ctx.trace.build(&TraceOutcome::default()).unwrap()).unwrap();
    Run {
        out,
        trace,
        llm_calls: fakes.openai.calls().len(),
        worker_calls: worker.map_or(0, |w| *w.calls.lock().unwrap()),
    }
}

fn assert_catalog_menus(out: &AgentOutput) {
    assert_eq!(sorted_titles(&out.menus), ["돼지고기김치찌개", "제육볶음"]);
    let expected = fallback_case("complaint_normal");
    for menu in &out.menus {
        let want = expected["menus"]
            .as_array()
            .unwrap()
            .iter()
            .find(|m| m["title"] == menu.title.as_str())
            .unwrap();
        assert_eq!(&menu_json(menu), want);
    }
    // 저장 전 자체 검증(다시 읽기)을 통과한다
    assert!(AgentOutput::from_json_str(&out.to_json_string()).is_ok());
}

#[tokio::test]
async fn fast_path_replaces_invented_menus_without_another_llm_call() {
    let model = AgentOutput::with_menus("서울", invented());
    let r = run("fast", model, None, &MenuRecommendationRequest::default()).await;
    assert_catalog_menus(&r.out);
    assert_eq!(
        r.out.fallback_notice.as_deref(),
        Some(CATALOG_FALLBACK_NOTICE)
    );
    assert_eq!(r.llm_calls, 1);
    assert_eq!(
        r.trace["unreal_dish"],
        // Phase 267: 세부 사유별 수(`kinds`)가 함께 남는다
        json!({"dropped": 3, "kept": 0, "catalog_fallback": 2, "kinds": {"as_is": 2, "ingredient_list": 1}})
    );
    assert_eq!(r.trace["catalog"]["in_catalog"], 2);
    assert_eq!(r.trace["catalog"]["off_catalog"], 0);
    // 수치만 담는다
    let dumped = r.trace.to_string();
    assert!(
        !["김치", "두부", "돼지고기", "샤인머스켓"]
            .iter()
            .any(|w| dumped.contains(w))
    );

    // 냉장고 재료 전용도 같다(기존 냉장고 재료 전용 검사를 그대로 통과한다)
    let model = AgentOutput::with_menus("서울", invented());
    let request = MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    };
    let r = run("fast", model, None, &request).await;
    assert!(r.out.fridge_only);
    assert_eq!(
        sorted_titles(&r.out.menus),
        ["돼지고기김치찌개", "제육볶음"]
    );
    assert_eq!(
        r.out.fallback_notice.as_deref(),
        Some(CATALOG_FALLBACK_NOTICE)
    );
    for menu in &r.out.menus {
        assert!(menu.missing_ingredients.is_empty() && menu.pantry_seasonings.is_empty());
        assert!(
            menu.available_ingredients
                .iter()
                .all(|a| a.matched_item_id.is_some())
        );
    }

    // 실제 요리가 하나라도 있으면 대신 만들지 않는다(안내도 실행 요약 표시도 없다)
    let mut menus = invented();
    menus.push(named("순두부찌개", &["순두부", "달걀"]));
    let model = AgentOutput::with_menus("서울", menus);
    let r = run("fast", model, None, &MenuRecommendationRequest::default()).await;
    assert!(titles_of(&r.out.menus).contains(&"순두부찌개"));
    assert_eq!(r.out.fallback_notice, None);
    assert!(r.trace["unreal_dish"].get("catalog_fallback").is_none());
}

// ---------------------------------------------------------------------------
// B. 워커 결과 재확인: 이미 대신 만든 메뉴는 다시 만들지도 빼지도 않는다
// ---------------------------------------------------------------------------

fn worker_reply(menus: Vec<RecommendedMenu>, notices: &[&str], trace: Value) -> WorkerResult {
    let output = AgentOutput::with_menus("대한민국", menus);
    Ok(WorkerSuccess {
        output: serde_json::from_str(&output.to_json_string()).unwrap(),
        synthesis_model: "gpt-worker".into(),
        usage: vec![],
        notices: notices.iter().map(|n| n.to_string()).collect(),
        route: None,
        trace: Some(trace),
    })
}

#[tokio::test]
async fn worker_fallback_menus_survive_the_rust_recheck_unchanged() {
    // 워커가 같은 규칙으로 대신 만든 메뉴(공유 표와 같은 내용)를 돌려준다
    let built = fallback(&fallback_case("complaint_normal"));
    assert_eq!(built.len(), 2);
    let trace = json!({
        "generations": 2,
        "menus": 2,
        "rejections": {"unreal_dish": 6},
        "fallback": {"regenerate_failed": false, "fallback_notice": false, "catalog_fallback": true},
    });
    let reply = worker_reply(built.clone(), &[CATALOG_FALLBACK_NOTICE], trace);
    let r = run(
        "deepagents",
        AgentOutput::default(),
        Some(reply),
        &MenuRecommendationRequest::default(),
    )
    .await;
    assert_eq!((r.worker_calls, r.llm_calls), (1, 0));
    // 다시 만들지도, 빼지도 않는다 — 내용이 그대로다
    assert_eq!(r.out.menus.len(), 2);
    for menu in &r.out.menus {
        let sent = built.iter().find(|m| m.title == menu.title).unwrap();
        assert_eq!(menu, sent);
    }
    // 워커의 안내가 한 번만 나간다
    assert_eq!(
        r.out.fallback_notice.as_deref(),
        Some(CATALOG_FALLBACK_NOTICE)
    );
    // 이 서버는 걸러 낸 것이 없다. 워커 요약의 표시는 그대로 남는다
    assert!(r.trace.get("unreal_dish").is_none(), "{}", r.trace);
    assert_eq!(r.trace["worker"]["fallback"]["catalog_fallback"], true);
    assert_eq!(r.trace["catalog"]["in_catalog"], 2);
}

#[tokio::test]
async fn worker_invented_menus_are_replaced_by_the_final_authority() {
    // 워커가(예전 판이거나 후보를 못 골라) 지어낸 메뉴만 돌려줘도 이 서버가 대신 만든다
    let reply = worker_reply(invented(), &[], json!({"generations": 2, "menus": 3}));
    let r = run(
        "deepagents",
        AgentOutput::default(),
        Some(reply),
        &MenuRecommendationRequest::default(),
    )
    .await;
    assert_eq!((r.worker_calls, r.llm_calls), (1, 0));
    assert_catalog_menus(&r.out);
    assert_eq!(
        r.out.fallback_notice.as_deref(),
        Some(CATALOG_FALLBACK_NOTICE)
    );
    assert_eq!(
        r.trace["unreal_dish"],
        // Phase 267: 세부 사유별 수(`kinds`)가 함께 남는다
        json!({"dropped": 3, "kept": 0, "catalog_fallback": 2, "kinds": {"as_is": 2, "ingredient_list": 1}})
    );
}

// ---------------------------------------------------------------------------
// B. API 끝에서 끝까지 (stub 경로 — 모든 경로가 같은 `finish` 를 거친다)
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

fn invented_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(region, invented())
}

async fn seed(app: &TestApp, names: &[(&str, i64, &str)]) -> (String, i64) {
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    for (name, days, category) in names {
        add_item(app, hh, uid, name, *days, category).await;
    }
    (token, hh)
}

const COMPLAINT_ITEMS: [(&str, i64, &str); 10] = [
    ("샤인머스켓", 0, "FRESH"),
    ("미나리", 1, "FRESH"),
    ("순두부", 2, "FRESH"),
    ("돼지고기", 2, "MEAT"),
    ("두부", 3, "FRESH"),
    ("토마토", 4, "FRESH"),
    ("느타리버섯", 5, "FRESH"),
    ("대파", 7, "FRESH"),
    ("양파", 20, "FRESH"),
    ("김치", 30, "FRESH"),
];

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
    let mut titles: Vec<String> = body["menus"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["title"].as_str().unwrap().to_string())
        .collect();
    titles.sort();
    titles
}

#[tokio::test]
async fn api_returns_catalog_dishes_instead_of_invented_ones() {
    let app = stub_app(invented_stub).await;
    let (token, hh) = seed(&app, &COMPLAINT_ITEMS).await;
    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    assert_eq!(body_titles(&body), ["돼지고기김치찌개", "두부김치"]);
    // 안내 문구는 기존 안내 칸(`fallback_notice`)으로 나간다
    assert_eq!(body["fallback_notice"], CATALOG_FALLBACK_NOTICE);
    for menu in body["menus"].as_array().unwrap() {
        assert_eq!(menu["recipe_source"], "만개의레시피 검색");
        assert!(
            menu["recipe_url"]
                .as_str()
                .unwrap()
                .starts_with("https://www.10000recipe.com/recipe/list.html?q=")
        );
        assert_eq!(menu["youtube_url"], Value::Null);
        assert_eq!(menu["missing_ingredients"], json!([]));
        assert_eq!(menu["pantry_seasonings"], json!([]));
        assert_eq!(menu["difficulty"], "보통");
        assert!(
            menu["summary"]
                .as_str()
                .unwrap()
                .starts_with(CATALOG_FALLBACK_SUMMARY_HEAD)
        );
        let owned = menu["available_ingredients"].as_array().unwrap();
        assert!(!owned.is_empty());
        for a in owned {
            // 분량은 지어내지 않는다 — 스키마 기본값 그대로, 실제 냉장고 품목과 연결
            assert_eq!(a["required_amount"], "적당량");
            assert!(a["matched_item_id"].is_i64());
            assert!(a.get("insufficient").is_none());
        }
        // 양념·부재료를 적지 않은 메뉴라 `냉장고 재료만`이라고 말하지 않는다(임박 재료 이유는 그대로)
        let reason = menu["reason_line"].as_str().unwrap();
        assert!(!reason.contains("냉장고 재료만"), "{reason}");
        assert!(reason.starts_with("임박 재료 활용"), "{reason}");
    }
    let id = body["id"].as_i64().unwrap();
    let t = stored_trace(&app, id).await;
    assert_eq!(
        t["unreal_dish"],
        // Phase 267: 세부 사유별 수(`kinds`)가 함께 남는다
        json!({"dropped": 3, "kept": 0, "catalog_fallback": 2, "kinds": {"as_is": 2, "ingredient_list": 1}})
    );
    assert_eq!(t["menus_returned"], 2);

    // 저장한 결과를 다시 읽어도 같다
    let again = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await;
    assert_eq!(again.status, 200, "{}", again.text());
    assert_eq!(body_titles(&again.json()), ["돼지고기김치찌개", "두부김치"]);
    assert_eq!(again.json()["fallback_notice"], CATALOG_FALLBACK_NOTICE);
}

#[tokio::test]
async fn api_keeps_the_phase249_outcome_without_a_complete_candidate() {
    // 그대로 먹는 재료뿐인 냉장고: 후보가 없어 걸린 메뉴 하나를 그대로 둔다(안내 없음)
    let app = stub_app(|_, _| {
        AgentOutput::with_menus(
            "서울",
            vec![named(
                "샤인머스켓 요거트 무침",
                &["샤인머스켓", "딸기 요거트"],
            )],
        )
    })
    .await;
    let (token, hh) = seed(
        &app,
        &[("샤인머스켓", 0, "FRESH"), ("딸기 요거트", 1, "DAIRY")],
    )
    .await;
    let r = app.post(&menu_url(hh), Some(&token), json!({})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    assert_eq!(body_titles(&body), ["샤인머스켓 요거트 무침"]);
    assert_eq!(body["fallback_notice"], Value::Null);
    let t = stored_trace(&app, body["id"].as_i64().unwrap()).await;
    assert_eq!(
        t["unreal_dish"],
        json!({"dropped": 0, "kept": 1, "kinds": {"as_is": 1}})
    );
}
