//! Phase 267: 실제 요리만 추천하기.
//!
//! 사용자가 신고한 지어낸 요리 이름이 여전히 새는 자리를 막는다.
//!
//! - 검증: 실제 요리 목록에 없는 제목은 더 엄격하게 본다 — 재료 두 개 + 요리 꼴(`ingredient_pair`), 목록의
//!   요리 앞에 그 요리에 넣지 않는 재료(`foreign_prefix`), 그대로 먹는 재료가 든 제목(`as_is`). 이름만 둔 실제
//!   요리(`known_dishes`: 마라탕·닭한마리)는 걸지 않는다.
//! - 채우기: 쓸 메뉴가 2개보다 적으면 지어낸 제목을 되살리기 전에 목록의 후보로 모자란 자리를 채운다
//!   (`partial_fill`).
//! - 순서: 목록 밖 요리는 목록의 요리 뒤다.
//! - 프롬프트: 조건이 없고 후보가 4개 이상이면 후보 밖에서 보충한다는 말을 모두 뺀다. 후보가 보이면 시스템
//!   프롬프트의 첫 지시가 "후보에서 고른다"이고, 후보 줄에 조리 시간·가진 부재료를 적고, 후보에 쓰이지 않는
//!   품목은 이름만 적는다.
//! - 후보: 점수·같은 점수의 순서·묶음 상한·같은 주재료 상한·제품·이미 만든 요리·자르는 말.
//! - 보완(병합 전 검토): 시스템 프롬프트의 "후보에 적힌 이름만"은 후보만 고르게 하는 요청일 때만, 스타일 글에
//!   맞는 후보 점수, 붙여 쓴 제목에서 재료 하나를 빼거나 옮긴 제목(`김치치즈전`·`달걀 토마토 볶음`), 실제 이름
//!   239개·지어낸 이름 표, 대표 가정식 점수·40분 이상 감점·고기 부위(`cut_need`)·고기·생선 요리 최소 수, 임박
//!   품목은 그대로 싣기, 제품이 아닌 품목·남은 요리, 안내 문구 한 번만, 실제 추천 경로(HTTP) 테스트.
//!
//! 표는 `tests/fixtures/phase267_cases.json` 하나를 워커 테스트
//! (`legacy/fastapi-server/tests/test_phase267_worker.py`)와 같이 읽는다. 값은 워커 구현으로 만들었다.

mod ai_support;
mod common;

use std::collections::{BTreeMap, HashMap};
use std::sync::Arc;

use serde_json::{Map, Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::{
    CANDIDATE_SYSTEM_LEAD, CANDIDATE_SYSTEM_LEAD_PREFER, CANDIDATE_TASK_SENTENCE,
    CANDIDATE_TASK_SENTENCE_STRICT, DATA_ONLY_GUARD, FastPromptInput, HouseholdInfo,
    INVENTORY_OTHER_NAMES_HEAD, INVENTORY_OTHER_NAMES_MAX, INVENTORY_OTHER_NAMES_MORE_HEAD,
    INVENTORY_OTHER_NAMES_MORE_TAIL, InventoryItem, InventoryRow, PROMPT_URGENT_EXTRA_ROWS,
    PromptRuleOptions, REAL_DISH_SYSTEM_RULE, RESEARCH_BLOCK_END, RESEARCH_BLOCK_START,
    VerifyOptions, candidates_shown, diet_prompt_inventory, extend_prompt_inventory,
    fast_system_prompt, fast_system_prompt_for, fast_user_prompt, generate_menu_recommendation,
    merge_notices, other_names_line, phase23_prompt_rules, sort_by_urgency,
    split_inventory_for_prompt_avoiding, strip_catalog_choice_rule, verify_and_match_output,
};
use fridge_server::ai::dish_catalog::{
    CANDIDATE_BLOCK_HEAD, CANDIDATE_BLOCK_HEAD_OWNED_ONLY, CANDIDATE_BLOCK_MAX_CHARS,
    CANDIDATE_MINUTES_UNIT, CANDIDATE_OPTIONAL_HEAD, CANDIDATE_PROMPT_RULE,
    CANDIDATE_PROMPT_RULE_STRICT, CANDIDATES_ONLY_MIN, CATALOG_CHOICE_PROMPT_RULE,
    CATALOG_CHOICE_PROMPT_RULE_STRICT, CATALOG_FALLBACK_NOTICE,
    CATALOG_FALLBACK_STAPLE_MAX_MINUTES, CATALOG_NOT_IN_LIST, CATALOG_PARTIAL_FILL_NOTICE,
    CATALOG_TITLE_DESCRIPTION_STRICT, CATALOG_TITLE_FIELD, CandidateOptions, DISH_CANDIDATE_LIMIT,
    DISH_POPULAR_TAG, DISH_PROTEIN_CATEGORY, DISH_PROTEIN_MIN, DISH_SAME_MAIN_MAX,
    DISH_SCORE_OPTIONAL_MAX, DISH_SCORE_POPULAR, DISH_SCORE_PROTEIN, DISH_SCORE_SIDE_PENALTY,
    DISH_SCORE_SLOW_PENALTY, DISH_SCORE_STYLE, DISH_SCORE_URGENT_MAIN, DISH_SIDE_MIN_OTHERS,
    DISH_SIDE_TAG, DISH_SLOW_MINUTES, DISH_STYLE_MAX_MATCHES, DISH_UNCAPPED_MIN,
    DISH_URGENT_MAIN_DAYS, DishCandidate, IN_CATALOG_MOVE_MIN_CHARS, candidate_part,
    candidates_block, candidates_only, catalog, catalog_choice_titles, catalog_fallback_menus,
    catalog_fallback_staple, catalog_fill_menus, dish_candidates, family_limit, in_catalog,
    ingredient_matches, is_catalog_fallback_menu, known_dish, made_dish_index, made_prefixed,
    off_catalog_reason, prepared_dish_index, prompt_candidate_titles, style_entries,
    style_match_count, vetoed,
};
use fridge_server::ai::ingredient_match::{
    INGREDIENT_PAIR_MIN, UNREAL_AS_IS, UNREAL_FOREIGN_PREFIX, UNREAL_INGREDIENT_LIST,
    UNREAL_INGREDIENT_PAIR, UNREAL_KINDS, UNREAL_RESTORABLE, is_eat_as_is, rules, title_allowed,
    title_has_as_is_token,
};
use fridge_server::ai::llm::{
    CatalogSchemas, gemini_response_schema_for, gemini_response_schema_for_strict,
    openai_response_format_for, openai_response_format_for_strict,
};
use fridge_server::ai::menu_history::{
    CATALOG_FALLBACK_REASON_PARTIAL_FILL, MenuAlgorithmOptions, MenuAlgorithmOutcome, MenuHistory,
    apply_menu_algorithm_detailed, catalog_fallback_reason, catalog_fill_reason, normalize_title,
    off_catalog_rank, titles_overlap, unreal_inventory_names, unreal_menu_reason,
};
use fridge_server::ai::quota::{AiUsageContext, MemoryUsageStore, ReservationRegistry};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, MissingIngredient, RecommendedMenu,
};
use fridge_server::ai::trace::TraceOutcome;
use fridge_server::config::Settings;

fn fixture() -> &'static Value {
    static FIXTURE: std::sync::LazyLock<Value> = std::sync::LazyLock::new(|| {
        serde_json::from_str(include_str!("fixtures/phase267_cases.json")).unwrap()
    });
    &FIXTURE
}

fn strs(v: &Value) -> Vec<String> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|s| s.as_str().unwrap().to_string())
        .collect()
}

fn ids(v: &Value) -> Vec<i64> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|s| s.as_i64().unwrap())
        .collect()
}

fn cases(section: &str) -> &'static Vec<Value> {
    fixture()[section].as_array().unwrap()
}

fn case(section: &str, name: &str) -> &'static Value {
    cases(section)
        .iter()
        .find(|c| c["name"] == name)
        .unwrap_or_else(|| panic!("{section}: {name}"))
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
    style_preference: Option<String>,
}

fn opts(o: &Value) -> Opts {
    Opts {
        selected: ids(&o["selected_ids"]),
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
        style_preference: o["style_preference"].as_str().map(String::from),
    }
}

fn candidates_for(inv: &[InventoryRow], o: &Opts) -> Vec<DishCandidate> {
    dish_candidates(
        inv,
        &CandidateOptions {
            selected_item_ids: &o.selected,
            fridge_only: o.fridge_only,
            max_cook_minutes: o.max_cook_minutes,
            avoid: &o.avoid,
            history: &o.history,
            prioritize_expiring: o.prioritize_expiring,
            style_preference: o.style_preference.as_deref(),
        },
    )
}

fn run_candidates(name: &str) -> Vec<DishCandidate> {
    let c = case("candidate_cases", name);
    candidates_for(
        &inventory(c["inventory"].as_str().unwrap()),
        &opts(&c["options"]),
    )
}

fn titles(cands: &[DishCandidate]) -> Vec<&str> {
    cands.iter().map(|c| c.title.as_str()).collect()
}

/// 표에 적힌 후보(dict) → 후보.
fn candidates(v: &Value) -> Vec<DishCandidate> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|c| DishCandidate {
            title: c["title"].as_str().unwrap().into(),
            dish_type: c["type"].as_str().unwrap().into(),
            minutes: c["minutes"].as_i64().unwrap(),
            main: strs(&c["main"]),
            optional: strs(&c["optional"]),
            owned_main: strs(&c["owned_main"]),
            owned_optional: strs(&c["owned_optional"]),
            missing: strs(&c["missing"]),
            uses_selected: c["uses_selected"].as_u64().unwrap() as usize,
            score: c["score"].as_i64().unwrap(),
        })
        .collect()
}

/// 모델이 낸 메뉴 하나(제목·보유 재료 이름·부족 재료 이름·조리 시간).
fn menu(
    title: &str,
    owned: &[String],
    missing: &[String],
    minutes: Option<i64>,
    inv: &[InventoryRow],
) -> RecommendedMenu {
    RecommendedMenu {
        cook_minutes: minutes,
        available_ingredients: owned
            .iter()
            .map(|n| AvailableIngredient {
                matched_item_id: inv.iter().find(|r| r.name == *n).map(|r| r.id),
                ..AvailableIngredient::named(n)
            })
            .collect(),
        missing_ingredients: missing
            .iter()
            .map(|n| MissingIngredient::named(n))
            .collect(),
        ..RecommendedMenu::new(title, "요약")
    }
}

fn menu_titles(menus: &[RecommendedMenu]) -> Vec<&str> {
    menus.iter().map(|m| m.title.as_str()).collect()
}

// ---------------------------------------------------------------------------
// 문장·상수 (워커와 글자 하나까지 같다)
// ---------------------------------------------------------------------------

#[test]
fn strings_match_the_shared_fixture() {
    let s = &fixture()["strings"];
    for (name, got) in [
        ("CANDIDATE_PROMPT_RULE_STRICT", CANDIDATE_PROMPT_RULE_STRICT),
        (
            "CATALOG_CHOICE_PROMPT_RULE_STRICT",
            CATALOG_CHOICE_PROMPT_RULE_STRICT,
        ),
        (
            "CATALOG_TITLE_DESCRIPTION_STRICT",
            CATALOG_TITLE_DESCRIPTION_STRICT,
        ),
        ("CATALOG_PARTIAL_FILL_NOTICE", CATALOG_PARTIAL_FILL_NOTICE),
        ("CANDIDATE_BLOCK_HEAD", CANDIDATE_BLOCK_HEAD),
        (
            "CANDIDATE_BLOCK_HEAD_OWNED_ONLY",
            CANDIDATE_BLOCK_HEAD_OWNED_ONLY,
        ),
        ("CANDIDATE_MINUTES_UNIT", CANDIDATE_MINUTES_UNIT),
        ("CANDIDATE_OPTIONAL_HEAD", CANDIDATE_OPTIONAL_HEAD),
        (
            "CANDIDATE_TASK_SENTENCE_STRICT",
            CANDIDATE_TASK_SENTENCE_STRICT,
        ),
        ("CANDIDATE_SYSTEM_LEAD", CANDIDATE_SYSTEM_LEAD),
        ("CANDIDATE_SYSTEM_LEAD_PREFER", CANDIDATE_SYSTEM_LEAD_PREFER),
        ("INVENTORY_OTHER_NAMES_HEAD", INVENTORY_OTHER_NAMES_HEAD),
        (
            "INVENTORY_OTHER_NAMES_MORE_HEAD",
            INVENTORY_OTHER_NAMES_MORE_HEAD,
        ),
        (
            "INVENTORY_OTHER_NAMES_MORE_TAIL",
            INVENTORY_OTHER_NAMES_MORE_TAIL,
        ),
        ("UNREAL_INGREDIENT_PAIR", UNREAL_INGREDIENT_PAIR),
        ("UNREAL_FOREIGN_PREFIX", UNREAL_FOREIGN_PREFIX),
        (
            "CATALOG_FALLBACK_REASON_PARTIAL_FILL",
            CATALOG_FALLBACK_REASON_PARTIAL_FILL,
        ),
        ("DISH_SIDE_TAG", DISH_SIDE_TAG),
        ("DISH_PROTEIN_CATEGORY", DISH_PROTEIN_CATEGORY),
        ("DATA_ONLY_GUARD", DATA_ONLY_GUARD),
    ] {
        assert_eq!(s[name], got, "{name}");
    }
    for (name, got) in [
        ("CANDIDATES_ONLY_MIN", CANDIDATES_ONLY_MIN as i64),
        (
            "INVENTORY_OTHER_NAMES_MAX",
            INVENTORY_OTHER_NAMES_MAX as i64,
        ),
        ("INGREDIENT_PAIR_MIN", INGREDIENT_PAIR_MIN as i64),
        ("DISH_SCORE_OPTIONAL_MAX", DISH_SCORE_OPTIONAL_MAX as i64),
        ("DISH_SCORE_PROTEIN", DISH_SCORE_PROTEIN),
        ("DISH_SCORE_URGENT_MAIN", DISH_SCORE_URGENT_MAIN),
        ("DISH_URGENT_MAIN_DAYS", DISH_URGENT_MAIN_DAYS),
        ("DISH_SCORE_SIDE_PENALTY", DISH_SCORE_SIDE_PENALTY),
        ("DISH_SIDE_MIN_OTHERS", DISH_SIDE_MIN_OTHERS as i64),
        ("DISH_UNCAPPED_MIN", DISH_UNCAPPED_MIN as i64),
        // 보완
        ("DISH_SCORE_POPULAR", DISH_SCORE_POPULAR),
        ("DISH_SLOW_MINUTES", DISH_SLOW_MINUTES),
        ("DISH_SCORE_SLOW_PENALTY", DISH_SCORE_SLOW_PENALTY),
        ("DISH_SCORE_STYLE", DISH_SCORE_STYLE),
        ("DISH_STYLE_MAX_MATCHES", DISH_STYLE_MAX_MATCHES as i64),
        ("DISH_PROTEIN_MIN", DISH_PROTEIN_MIN as i64),
        ("PROMPT_URGENT_EXTRA_ROWS", PROMPT_URGENT_EXTRA_ROWS as i64),
        (
            "CATALOG_FALLBACK_STAPLE_MAX_MINUTES",
            CATALOG_FALLBACK_STAPLE_MAX_MINUTES,
        ),
        (
            "IN_CATALOG_MOVE_MIN_CHARS",
            IN_CATALOG_MOVE_MIN_CHARS as i64,
        ),
    ] {
        assert_eq!(s[name], got, "{name}");
    }
    assert_eq!(strs(&s["UNREAL_KINDS"]), UNREAL_KINDS);
    assert_eq!(strs(&s["UNREAL_RESTORABLE"]), UNREAL_RESTORABLE);
    assert!(!UNREAL_RESTORABLE.contains(&UNREAL_AS_IS));
    // 보충 이야기가 없는 문장은 보충 이야기가 있는 문장의 앞부분이다(그 절만 뺐다)
    assert!(CANDIDATE_TASK_SENTENCE.starts_with(CANDIDATE_TASK_SENTENCE_STRICT));
    for text in [
        CANDIDATE_TASK_SENTENCE_STRICT,
        CANDIDATE_PROMPT_RULE_STRICT,
        CATALOG_CHOICE_PROMPT_RULE_STRICT,
        CATALOG_TITLE_DESCRIPTION_STRICT,
        CANDIDATE_SYSTEM_LEAD,
    ] {
        assert!(!text.contains("보충") && !text.contains(CATALOG_NOT_IN_LIST));
    }
    // 사유 코드: 쓸 메뉴가 남아 있어 모자란 자리만 채웠으면 `partial_fill`
    let none = Default::default();
    assert_eq!(catalog_fill_reason(&none, 1, true), Some("partial_fill"));
    assert_eq!(catalog_fill_reason(&none, 2, false), Some("no_menu"));
    assert_eq!(catalog_fill_reason(&none, 0, true), None);
    assert_eq!(catalog_fallback_reason(&none, 2), Some("no_menu"));
}

#[test]
fn system_prompts_match_the_shared_fixture() {
    let p = &fixture()["system_prompts"];
    let variants = [
        ("", false, false),
        ("_candidates", true, true),
        ("_candidates_prefer", true, false),
    ];
    assert_eq!(p.as_object().unwrap().len(), 6);
    for fridge_only in [false, true] {
        for (suffix, shown, only) in variants {
            let key = format!(
                "{}{suffix}",
                if fridge_only {
                    "fridge_only"
                } else {
                    "default"
                }
            );
            let text = fast_system_prompt_for(fridge_only, shown, only);
            assert_eq!(p[&key], text, "{key}");
            // 자료 속 지시 금지 문장이 마지막이고, 실제 요리 문장은 그 바로 앞이다
            assert!(
                text.ends_with(&format!("\n{REAL_DISH_SYSTEM_RULE}\n{DATA_ONLY_GUARD}")),
                "{key}"
            );
            assert_eq!(text.matches(DATA_ONLY_GUARD).count(), 1);
            // 보완: "후보에 적힌 이름만"은 후보만 고르게 하는 요청일 때만 — 보충을 허용하는 요청은 "후보를 먼저,
            // 조건에 맞지 않을 때만 사용자 글의 규칙대로 보충"이다
            assert_eq!(text.contains(CANDIDATE_SYSTEM_LEAD), shown && only, "{key}");
            assert_eq!(
                text.contains(CANDIDATE_SYSTEM_LEAD_PREFER),
                shown && !only,
                "{key}"
            );
            assert_eq!(text.contains("후보에 적힌 이름만"), shown && only, "{key}");
            assert_eq!(text.contains("보충"), shown && !only, "{key}");
            // 후보가 보일 때는 자유롭게 지어 추천하라는 첫 문장이 없다
            assert_eq!(
                text.contains("한국어 메뉴 2~3개를 추천하세요"),
                !shown,
                "{key}"
            );
        }
    }
    // 인자 없이 부르면 전과 같은 글이다(후보가 보이지 않으면 `candidates_only` 는 보지 않는다)
    assert_eq!(p["default"], fast_system_prompt(false));
    assert_eq!(p["fridge_only"], fast_system_prompt(true));
    assert_eq!(p["default"], fast_system_prompt_for(false, false, true));
    // 보충을 허용하는 글도 새 요리 이름을 지어내지 말라고 한다
    assert!(CANDIDATE_SYSTEM_LEAD_PREFER.contains("새 요리 이름을 지어내지 않습니다"));
    // 첫 지시만 다르다: 규칙 줄부터는 같은 글
    for base in ["default", "fridge_only"] {
        let tail = |suffix: &str| {
            p[format!("{base}{suffix}")]
                .as_str()
                .unwrap()
                .split_once("\n규칙:\n")
                .unwrap()
                .1
                .to_string()
        };
        assert_eq!(tail(""), tail("_candidates"));
        assert_eq!(tail(""), tail("_candidates_prefer"));
    }
}

// ---------------------------------------------------------------------------
// 목록·표 (10·11)
// ---------------------------------------------------------------------------

#[test]
fn catalog_additions_match_the_shared_fixture() {
    let cat = catalog();
    let facts = &fixture()["catalog"];
    assert_eq!(facts["dishes"], cat.dishes.len());
    assert!(cat.dishes.len() >= 440);
    assert_eq!(facts["known_dishes"], cat.known_dishes.len());
    assert!(cat.known_dishes.len() >= 100);
    assert_eq!(facts["family_max"], json!(cat.family_max));
    let has_tag =
        |d: &fridge_server::ai::dish_catalog::Dish, tag: &str| d.tags.iter().any(|t| t == tag);
    let sides: Vec<&str> = cat
        .dishes
        .iter()
        .filter(|d| has_tag(d, DISH_SIDE_TAG))
        .map(|d| d.title.as_str())
        .collect();
    assert_eq!(sides, strs(&facts["side_dishes"]));
    for title in [
        "파무침",
        "상추겉절이",
        "무생채",
        "콩나물무침",
        "시금치나물",
        "숙주나물",
    ] {
        assert!(sides.contains(&title), "{title}");
    }
    let cut_not: Vec<Value> = cat
        .dishes
        .iter()
        .filter(|d| !d.cut_not.is_empty())
        .map(|d| json!([d.title, d.cut_not]))
        .collect();
    assert_eq!(facts["cut_not"], json!(cut_not));
    let cut_prefer: Vec<Value> = cat
        .dishes
        .iter()
        .filter(|d| !d.cut_prefer.is_empty())
        .map(|d| json!([d.title, d.cut_prefer]))
        .collect();
    assert_eq!(facts["cut_prefer"], json!(cut_prefer));
    for (family, expected) in facts["families"].as_object().unwrap() {
        let got: Vec<&str> = cat
            .dishes
            .iter()
            .filter(|d| d.family.as_deref() == Some(family.as_str()))
            .map(|d| d.title.as_str())
            .collect();
        assert_eq!(got, strs(expected), "{family}");
    }
    assert_eq!(family_limit(Some("계란")), 3);
    assert_eq!(family_limit(Some("제육")), 1);
    assert_eq!(family_limit(None), 1);
    assert_eq!(family_limit(Some("없는 묶음")), 1);
    // 이름만 둔 실제 요리는 목록의 제목·다른 이름과 겹치지 않고, 서로도 겹치지 않는다
    let mut keys: Vec<&String> = cat.known_keys.iter().collect();
    keys.sort();
    keys.dedup();
    assert_eq!(keys.len(), cat.known_dishes.len());
    assert!(cat.known_keys.iter().all(|k| !cat.by_key.contains_key(k)));
    // 제품 표가 가리키는 요리는 모두 목록에 있고, 고기·생선 재료는 목록의 재료다
    assert!(cat.prepared.iter().all(|(_, i)| *i < cat.dishes.len()));
    assert!(cat.protein.iter().all(|p| cat.ingredients.contains(p)));
    // 반찬 태그: 무침·나물과(보완) 곁들이는 볶음·조림·구이·안주 — 끼니가 되는 종류(국물·밥·면)에는 없다
    assert!(
        cat.dishes
            .iter()
            .filter(|d| has_tag(d, DISH_SIDE_TAG))
            .all(|d| !["국물", "밥", "면"].contains(&d.dish_type.as_str()))
    );
    for title in ["오징어버터구이", "멸치볶음", "콘치즈", "연근조림"] {
        assert!(sides.contains(&title), "{title}");
    }
    // 보완: 대표 가정식·고기 부위·더 넣는 재료
    let popular: Vec<&str> = cat
        .dishes
        .iter()
        .filter(|d| has_tag(d, DISH_POPULAR_TAG))
        .map(|d| d.title.as_str())
        .collect();
    assert_eq!(popular, strs(&facts["popular"]));
    for title in [
        "김치찌개",
        "된장찌개",
        "제육볶음",
        "김치볶음밥",
        "계란말이",
        "카레라이스",
        "떡국",
        "잔치국수",
        "삼겹살구이",
        "불고기",
        "미역국",
        "순두부찌개",
        "떡볶이",
        "오므라이스",
        "비빔밥",
        "닭볶음탕",
        "부대찌개",
        "볶음밥",
    ] {
        assert!(popular.contains(&title), "{title}");
    }
    let cut_need: Vec<Value> = cat
        .dishes
        .iter()
        .filter(|d| !d.cut_need.is_empty())
        .map(|d| json!([d.title, d.cut_need]))
        .collect();
    assert_eq!(facts["cut_need"], json!(cut_need));
    let needs: Vec<&str> = cat
        .dishes
        .iter()
        .filter(|d| !d.cut_need.is_empty())
        .map(|d| d.title.as_str())
        .collect();
    assert_eq!(needs, ["떡갈비", "함박스테이크", "동그랑땡", "햄버거"]);
    let addins: Vec<Value> = cat
        .variant_addins
        .iter()
        .map(|(word, types)| {
            let mut types = types.clone();
            types.sort();
            json!([word, types])
        })
        .collect();
    assert_eq!(facts["variant_addins"], json!(addins));
    // 더 넣는 재료는 `기타` 종류(토스트·계란말이·떡볶이)에는 걸지 않는다 — 요리의 부재료로 적는다
    assert!(
        cat.variant_addins
            .iter()
            .all(|(_, types)| !types.iter().any(|t| t == "기타"))
    );
    assert_eq!(facts["variant_words"], cat.variant_words.len());
    assert_eq!(
        strs(&facts["variant_words_head"]),
        cat.variant_words[..12].to_vec()
    );
    let lengths: Vec<usize> = cat
        .variant_words
        .iter()
        .map(|w| w.chars().count())
        .collect();
    assert!(lengths.windows(2).all(|w| w[0] >= w[1]));
    for word in ["무", "김", "굴"] {
        assert!(cat.variant_words.iter().any(|w| w == word), "{word}");
    }
    assert!(!cat.variant_words.iter().any(|w| w == "묵"));
    assert_eq!(facts["style_keywords"], cat.style_keywords.len());
    assert!(cat.style_keywords.len() >= 20);
}

#[test]
fn eat_as_is_and_title_checks_match_the_shared_fixture() {
    for row in cases("eat_as_is") {
        let (name, category) = (row[0].as_str().unwrap(), row[1].as_str().unwrap());
        assert_eq!(is_eat_as_is(name, category), row[2], "{name}");
    }
    for row in cases("title_checks") {
        let title = row[0].as_str().unwrap();
        assert_eq!(title_has_as_is_token(title), row[1], "{title}");
        assert_eq!(title_allowed(title), row[2], "{title}");
        assert_eq!(known_dish(title), row[3], "{title}");
    }
    // `감자칩` 은 `감자`(그대로 먹는 재료가 아님)로 시작하지만 과자다
    assert!(is_eat_as_is("감자칩", "PROCESSED") && !is_eat_as_is("감자", "FRESH"));
    assert!(rules().eat_as_is.exact_names.iter().any(|n| n == "감자칩"));
}

#[test]
fn in_catalog_and_matches_follow_the_shared_fixture() {
    for row in cases("in_catalog") {
        let title = row[0].as_str().unwrap();
        assert_eq!(in_catalog(title), row[1].as_str(), "{title}");
    }
    for row in cases("ingredient_matches") {
        let (ingredient, item) = (row[0].as_str().unwrap(), row[1].as_str().unwrap());
        assert_eq!(
            ingredient_matches(ingredient, item),
            row[2],
            "{ingredient} <- {item}"
        );
    }
    let title_of = |index: Option<usize>| index.map(|i| catalog().dishes[i].title.as_str());
    for row in cases("prepared") {
        let item = row[0].as_str().unwrap();
        assert_eq!(
            title_of(prepared_dish_index(item)),
            row[1].as_str(),
            "{item}"
        );
        assert_eq!(title_of(made_dish_index(item)), row[2].as_str(), "{item}");
    }
    for row in cases("made_prefixed") {
        let item = row[0].as_str().unwrap();
        assert_eq!(made_prefixed(item), row[1], "{item}");
    }
}

/// 보완 2: 그 재료만 든 냉장고(고추장·된장·마요네즈·새우젓은 양념 분류, 나머지는 FRESH)로 제목을 본다.
fn probe_reason(c: &Value) -> Option<&'static str> {
    let owned = strs(&c["owned"]);
    let mut inv: Vec<InventoryRow> = owned
        .iter()
        .enumerate()
        .map(|(i, name)| InventoryRow {
            id: i as i64 + 1,
            name: name.clone(),
            category: if ["고추장", "된장", "마요네즈", "새우젓"].contains(&name.as_str())
            {
                "SAUCE".into()
            } else {
                "FRESH".into()
            },
            quantity: 1.0,
            unit: "개".into(),
            days_until_expiry: Some(10),
            memo: None,
            opened: false,
            storage_type: Some("FRIDGE".into()),
        })
        .collect();
    sort_by_urgency(&mut inv);
    let m = menu(
        c["title"].as_str().unwrap(),
        &owned,
        &strs(&c["missing"]),
        None,
        &inv,
    );
    unreal_menu_reason(&m, &inv, &[])
}

#[test]
fn real_dish_names_pass_and_invented_names_do_not() {
    let real = cases("real_names");
    assert_eq!(real.len(), 239);
    let mut rejected: Vec<&str> = Vec::new();
    for c in real {
        let title = c["title"].as_str().unwrap();
        assert_eq!(in_catalog(title), c["in_catalog"].as_str(), "{title}");
        assert_eq!(known_dish(title), c["known"], "{title}");
        let got = probe_reason(c);
        assert_eq!(got, c["reason"].as_str(), "{title}");
        if got.is_some() {
            rejected.push(title);
        }
    }
    // 걸리는 실제 이름은 5% 이하이고, 표에 적어 둔 것뿐이다
    assert_eq!(rejected, strs(&fixture()["real_names_rejected"]));
    assert_eq!(rejected, ["바나나우유 프렌치토스트"]);
    assert!(rejected.len() * 20 <= real.len());
    let invented = cases("invented_names");
    assert!(invented.len() >= 30);
    for c in invented {
        let title = c["title"].as_str().unwrap();
        let got = probe_reason(c);
        assert_eq!(got, c["reason"].as_str(), "{title}");
        assert!(got.is_some(), "{title}");
        assert!(in_catalog(title).is_none() && !known_dish(title), "{title}");
    }
    // 검토에서 이름을 든 것: 붙여 쓴 제목에서 재료 하나를 뺀다 / 자리를 옮긴다 / 다른 이름
    for (title, base) in [
        ("김치치즈전", "김치전"),
        ("고등어무조림", "고등어조림"),
        ("갈치무조림", "갈치조림"),
        ("묵은지닭볶음탕", "닭볶음탕"),
        ("참치계란말이", "계란말이"),
        ("치즈돈까스", "돈까스"),
        ("김치칼국수", "칼국수"),
        ("김치만두전골", "만두전골"),
        ("굴순두부찌개", "순두부찌개"),
        ("어묵무국", "어묵탕"),
        ("콩나물라면", "라면"),
        ("닭야채죽", "닭죽"),
        ("돈까스김밥", "김밥"),
        ("돼지고기장조림", "장조림"),
        ("두유콩국수", "콩국수"),
        ("달걀 토마토 볶음", "토마토달걀볶음"),
        ("대패삼겹숙주볶음", "삼겹살숙주볶음"),
        ("쭈삼", "쭈꾸미삼겹살"),
        ("황태콩나물국", "황태콩나물국"),
        ("감자계란국", "감자계란국"),
        ("소고기숙주볶음", "소고기숙주볶음"),
        ("소고기가지볶음", "소고기가지볶음"),
        ("오징어콩나물찜", "오징어콩나물찜"),
        ("크림떡볶이", "크림떡볶이"),
        ("로제떡볶이", "로제떡볶이"),
        ("애호박새우전", "애호박새우전"),
        ("차돌박이숙주찜", "차돌박이숙주찜"),
    ] {
        assert_eq!(in_catalog(title), Some(base), "{title}");
    }
    for title in [
        "김치치즈전",
        "참치두부전",
        "아보카도토스트",
        "아보카도명란비빔밥",
        "과일샌드위치",
        "딸기샌드위치",
        "요거트샐러드",
        "감자치즈고로케",
        "치킨퀘사디아",
        "두유크림파스타",
        "새우계란볶음",
        "두부계란찜",
    ] {
        assert!(known_dish(title) || in_catalog(title).is_some(), "{title}");
    }
    // 과일·요거트가 든 이름은 실제로 있는 요리(`title_allow`)만 통과한다
    assert!(title_allowed("과일샌드위치") && title_allowed("요거트샐러드"));
    assert!(!title_allowed("샤인머스켓 샐러드"));
}

#[test]
fn in_catalog_variant_rules() {
    // 더 넣는 재료는 요리 종류가 맞을 때만: 치즈 라면(면) ○, 치즈 미역국(국물) ✗, 크림은 면만
    assert_eq!(in_catalog("치즈라면"), Some("라면"));
    assert_eq!(in_catalog("치즈 미역국"), None);
    assert_eq!(in_catalog("크림 김치찌개"), None);
    assert_eq!(in_catalog("김치 크림치즈 토스트"), None);
    // 재료 하나만 뺀다: 둘을 빼야 목록의 요리가 되는 제목은 아니다
    assert_eq!(in_catalog("김치 치즈 전"), Some("김치전"));
    assert_eq!(in_catalog("순두부 김치 그라탕"), None);
    assert_eq!(in_catalog("느타리버섯 당근 양파 볶음"), None);
    // 한 글자 재료(무·김·굴)도 그 요리의 재료일 때만 뺀다
    assert_eq!(in_catalog("고등어무조림"), Some("고등어조림"));
    assert_eq!(in_catalog("참치 김 김치찌개"), None);
    // 자리만 다른 제목
    assert_eq!(in_catalog("달걀토마토볶음"), Some("토마토달걀볶음"));
    assert_eq!(in_catalog("계란 토마토 볶음"), Some("토마토달걀볶음"));
    assert_eq!(in_catalog("볶음 김치"), Some("김치볶음"));
    // 제외 낱말의 `=`: 같은 이름만 건다
    assert!(!ingredient_matches("중화면", "짜장면") && ingredient_matches("중화면", "짜장면사리"));
    assert!(vetoed("중화면", "냉동 짜장면", "짜장면"));
    assert!(!vetoed("중화면", "짜장면사리", "짜장면사리"));
}

#[test]
fn style_keywords_match_the_shared_fixture() {
    let cat = catalog();
    let dish = |title: &str| &cat.dishes[cat.by_key[&normalize_title(title)]];
    let heads = |text: Option<&str>| -> Vec<&str> {
        style_entries(text)
            .iter()
            .map(|e| e.words[0].as_str())
            .collect()
    };
    for row in cases("style_entries") {
        let text = row[0].as_str().unwrap();
        assert_eq!(heads(Some(text)), strs(&row[1]), "{text}");
    }
    for row in cases("style_dishes") {
        let (text, title) = (row[0].as_str().unwrap(), row[1].as_str().unwrap());
        assert_eq!(
            style_match_count(&style_entries(Some(text)), dish(title)) as u64,
            row[2].as_u64().unwrap(),
            "{text} / {title}"
        );
    }
    assert!(heads(None).is_empty() && heads(Some("")).is_empty());
    // 빼 달라는 글은 어느 줄도 켜지 않는다(점수를 더하지 않을 뿐, 글은 모델이 읽는다)
    assert!(heads(Some("매운 거 빼고")).is_empty() && heads(Some("파스타 말고")).is_empty());
    assert_eq!(heads(Some("안 매운 거")), ["안매운"]);
    let pasta = style_entries(Some("양식 파스타"));
    assert_eq!(style_match_count(&pasta, dish("크림파스타")), 2);
    assert_eq!(style_match_count(&pasta, dish("샌드위치")), 1);
    assert_eq!(style_match_count(&pasta, dish("김치찌개")), 0);
}

#[test]
fn style_boost_puts_matching_candidates_first_without_filtering() {
    let plain = run_candidates("pasta_no_style");
    let styled = run_candidates("pasta_style_western_pasta");
    let t = titles(&styled);
    // 스파게티면·토마토소스·베이컨·생크림이 있는 냉장고 + "양식 파스타": 파스타가 앞에 온다
    assert_eq!(t[0], "크림파스타");
    assert!(t[..3].contains(&"토마토파스타"), "{t:?}");
    assert_ne!(titles(&plain)[0], "크림파스타");
    // 거르지 않는다: 파스타가 아닌 후보도 남아 있다
    assert!(t.iter().any(|x| !x.contains("파스타")) && styled.len() == plain.len());
    let score = |cands: &[DishCandidate], title: &str| {
        cands.iter().find(|c| c.title == title).unwrap().score
    };
    assert_eq!(
        score(&styled, "크림파스타") - score(&plain, "크림파스타"),
        2 * DISH_SCORE_STYLE
    );
    assert_eq!(
        score(&styled, "돼지고기김치찌개"),
        score(&plain, "돼지고기김치찌개")
    );
    // 빼 달라는 글은 점수를 바꾸지 않는다
    assert_eq!(run_candidates("pasta_style_negated_is_ignored"), plain);
}

#[test]
fn candidate_ranking_review_requirements() {
    let cat = catalog();
    let dish = |title: &str| &cat.dishes[cat.by_key[&normalize_title(title)]];
    let popular = |title: &str| dish(title).tags.iter().any(|t| t == DISH_POPULAR_TAG);
    // 신고가 나온 냉장고: 제육볶음과 돼지고기김치찌개가 앞 여섯 안에 있다
    let owner = run_candidates("owner");
    let head = &titles(&owner)[..6];
    assert!(
        head.contains(&"제육볶음") && head.contains(&"돼지고기김치찌개"),
        "{head:?}"
    );
    // 품목이 많은 냉장고: 고기·생선 요리 3개 이상, 대표 가정식 4개 이상, 앞 다섯에 40분 이상 요리가 없다
    let big = run_candidates("big40");
    let protein = big
        .iter()
        .filter(|c| cat.protein.contains(&dish(&c.title).main[0]))
        .count();
    assert!(protein >= DISH_PROTEIN_MIN, "{:?}", titles(&big));
    assert!(big.iter().filter(|c| popular(&c.title)).count() >= 4);
    assert!(big[..5].iter().all(|c| c.minutes < DISH_SLOW_MINUTES));
    assert!(!titles(&big).contains(&"동그랑땡") && !titles(&big).contains(&"오징어버터구이"));
    // 대신 만드는 첫 메뉴는 금방 만드는 대표 가정식이다
    for (key, cands) in [("owner", &owner), ("big40", &big)] {
        let inv = inventory(key);
        let menus = catalog_fallback_menus(cands, &inv, &[], &[], &MenuHistory::default());
        let first = &menus[0];
        assert!(catalog_fallback_staple(first), "{key}: {}", first.title);
        assert!(first.cook_minutes.unwrap() <= 30, "{key}");
    }
    // 통고기로는 동그랑땡·떡갈비를 권하지 않고, 다짐육이면 권한다
    let whole = run_candidates("whole_cuts_are_not_minced");
    let whole = titles(&whole);
    assert!(whole.contains(&"제육볶음") && whole.contains(&"삼겹살구이"));
    for t in ["동그랑땡", "떡갈비", "함박스테이크", "햄버거"] {
        assert!(!whole.contains(&t), "{t}");
    }
    let minced = run_candidates("minced_pork_makes_meatballs");
    let minced = titles(&minced);
    assert!(minced.contains(&"동그랑땡"));
    for t in ["제육볶음", "수육", "돈까스"] {
        assert!(!minced.contains(&t), "{t}");
    }
    // 남은 요리는 날재료가 아니다: 남은 카레 ✗ 카레라이스, 짜장면 ✗ 짬뽕, 짜장볶음면 → 짜장라면
    let left = run_candidates("leftover_dishes_are_not_raw_ingredients");
    let left = titles(&left);
    for t in ["즉석카레덮밥", "짜장라면", "치킨마요덮밥"] {
        assert!(left.contains(&t), "{t}");
    }
    for t in ["카레라이스", "카레볶음밥", "짬뽕", "불고기", "볶음라면"] {
        assert!(!left.contains(&t), "{t}");
    }
    // 조리 시간을 40분 이상으로 직접 주면 40분 이상 요리의 감점(−4)이 없다
    let meat = inventory("meat");
    let with_max = |max: Option<i64>| {
        let mut o = opts(&case("candidate_cases", "meat")["options"]);
        o.max_cook_minutes = max;
        candidates_for(&meat, &o)
    };
    let score = |cands: &[DishCandidate], title: &str| {
        cands.iter().find(|c| c.title == title).map(|c| c.score)
    };
    let (free, asked, under) = (with_max(None), with_max(Some(60)), with_max(Some(39)));
    assert_eq!(
        score(&asked, "찜닭").unwrap() - score(&free, "찜닭").unwrap(),
        DISH_SCORE_SLOW_PENALTY
    );
    assert_eq!(score(&asked, "불고기"), score(&free, "불고기"));
    assert_eq!(score(&under, "찜닭"), None);
    assert_eq!(score(&under, "불고기"), score(&free, "불고기"));
    // 대신 만드는 메뉴로 먼저 고르는 요리: 대표 태그 + 30분 이하
    let quick = |title: &str| RecommendedMenu {
        cook_minutes: Some(dish(title).minutes),
        ..RecommendedMenu::new(title, "요약")
    };
    assert!(catalog_fallback_staple(&quick("김치찌개")));
    assert!(!catalog_fallback_staple(&quick("김밥"))); // 대표지만 40분
    assert!(!catalog_fallback_staple(&quick("돼지고기콩나물찜"))); // 대표가 아니다
    assert!(!catalog_fallback_staple(&RecommendedMenu::new(
        "마라탕",
        "요약"
    )));
}

// ---------------------------------------------------------------------------
// 후보 (8·9·10·11)
// ---------------------------------------------------------------------------

#[test]
fn candidates_match_the_shared_fixture() {
    let all = cases("candidate_cases");
    assert!(all.len() >= 35, "{}", all.len());
    let cat = catalog();
    let dish = |title: &str| &cat.dishes[cat.by_key[&normalize_title(title)]];
    for c in all {
        let name = c["name"].as_str().unwrap();
        let got = run_candidates(name);
        assert_eq!(serde_json::to_value(&got).unwrap(), c["expect"], "{name}");
        assert_eq!(
            candidates_block(&got),
            c["block"].as_str().unwrap(),
            "{name}"
        );
        let got_titles = titles(&got);
        for t in strs(&c["include"]) {
            assert!(got_titles.contains(&t.as_str()), "{name}: {t}");
        }
        for t in strs(&c["exclude"]) {
            assert!(!got_titles.contains(&t.as_str()), "{name}: {t}");
        }
        let mut families: BTreeMap<&str, usize> = BTreeMap::new();
        let mut main_rows: HashMap<&str, usize> = HashMap::new();
        for cand in &got {
            if let Some(f) = dish(&cand.title).family.as_deref() {
                *families.entry(f).or_insert(0) += 1;
            }
            *main_rows.entry(cand.owned_main[0].as_str()).or_insert(0) += 1;
            assert_eq!(cand.optional.len(), cand.owned_optional.len(), "{name}");
            assert_eq!(in_catalog(&cand.title), Some(cand.title.as_str()));
        }
        assert!(
            families.iter().all(|(f, n)| *n <= family_limit(Some(f))),
            "{name}: {families:?}"
        );
        // 같은 주재료 품목으로 시작하는 후보는 2개까지 — 그러면 6개가 안 될 때만 그 수까지 푼다
        if got.len() > DISH_UNCAPPED_MIN {
            assert!(
                main_rows.values().all(|n| *n <= DISH_SAME_MAIN_MAX),
                "{name}: {main_rows:?}"
            );
        }
    }
}

#[test]
fn candidate_rules_hold_on_the_fixture_cases() {
    let cat = catalog();
    let dish = |title: &str| &cat.dishes[cat.by_key[&normalize_title(title)]];
    let by_title = |cands: &[DishCandidate], title: &str| -> DishCandidate {
        cands
            .iter()
            .find(|c| c.title == title)
            .unwrap_or_else(|| panic!("{title}"))
            .clone()
    };
    // 계란·김치뿐인 냉장고: 계란 요리만 열 개가 아니라 6개, 계란 묶음은 3개까지
    let tiny = run_candidates("egg_kimchi");
    assert_eq!(tiny.len(), DISH_UNCAPPED_MIN);
    assert!(
        tiny.iter()
            .filter(|c| dish(&c.title).family.as_deref() == Some("계란"))
            .count()
            <= 3
    );
    assert!(titles(&tiny).contains(&"김치볶음밥") && titles(&tiny).contains(&"김치찌개"));
    // 자르는 말: 불고기는 불고기용으로(다짐육·국거리가 먼저 있어도), 소고기무국은 국거리로
    let beef = run_candidates("beef_cuts_bulgogi_uses_the_bulgogi_cut");
    assert_eq!(by_title(&beef, "불고기").owned_main, ["한우 불고기용"]);
    assert_eq!(by_title(&beef, "소고기무국").owned_main[0], "소고기 국거리");
    // 다짐육만 있으면 불고기·스테이크·샤브샤브·육전·규동은 후보가 아니다
    let ground = run_candidates("ground_beef_is_not_bulgogi");
    for t in ["불고기", "소고기스테이크", "샤브샤브", "육전", "규동"] {
        assert!(!titles(&ground).contains(&t), "{t}");
    }
    assert!(titles(&ground).contains(&"소고기볶음밥"));
    assert!(!titles(&run_candidates("smoked_salmon_is_not_grilled")).contains(&"연어구이"));
    // 제품: 그 품목 하나가 그 요리의 주재료다
    let ready = run_candidates("ready_made_products");
    assert_eq!(by_title(&ready, "불고기").owned_main, ["양념 불고기"]);
    assert!(by_title(&ready, "불고기").missing.is_empty());
    assert_eq!(by_title(&ready, "떡갈비").owned_main, ["떡갈비"]);
    assert_eq!(by_title(&ready, "닭갈비").owned_main, ["닭갈비 밀키트"]);
    assert_eq!(by_title(&ready, "부대찌개").owned_main, ["부대찌개 밀키트"]);
    assert_eq!(by_title(&ready, "치킨마요덮밥").owned_main[0], "남은 치킨");
    // 이미 만들어 둔 요리는 같은 요리를 또 권하지 않는다(재료가 있어도)
    let made = run_candidates("made_dishes_are_not_proposed_again");
    for t in ["계란말이", "된장찌개", "김치찌개"] {
        assert!(!titles(&made).contains(&t), "{t}");
    }
    assert!(!made.is_empty());
    // 반찬은 반찬이 아닌 후보가 5개 이상일 때 6점을 뺀다 — 앞쪽 셋은 반찬이 아니다
    let sides = run_candidates("side_dishes_lose_points");
    let is_side = |c: &DishCandidate| dish(&c.title).tags.iter().any(|t| t == DISH_SIDE_TAG);
    assert!(sides.iter().filter(|c| !is_side(c)).count() >= DISH_SIDE_MIN_OTHERS);
    assert!(sides[..3].iter().all(|c| !is_side(c)));
    // 오늘·내일까지인 주재료가 있으면 점수를 더한다(임박 재료 우선을 끄면 더하지 않는다)
    let on = run_candidates("urgent_main_bonus");
    let off = run_candidates("urgent_main_bonus_off");
    assert!(
        by_title(&on, "된장국").score - by_title(&off, "된장국").score >= DISH_SCORE_URGENT_MAIN
    );
    // 부재료(대파 D-1)만 임박한 요리는 임박 점수를 받지 않는다
    assert_eq!(
        by_title(&on, "계란국").score,
        by_title(&off, "계란국").score
    );
    // 55개 냉장고: 고기·생선이 첫 주재료인 후보가 3개 이상
    let big = run_candidates("big40");
    let protein = big
        .iter()
        .filter(|c| {
            let first = dish(&c.title)
                .main
                .iter()
                .find(|m| c.main.contains(m))
                .unwrap();
            cat.protein.contains(first)
        })
        .count();
    assert!(protein >= 3, "{protein}");
    // 같은 점수면 대표 가정식·짧은 제목이 먼저: 돼지고기김치찌개가 김치전골보다 앞(같은 묶음이라 하나만)
    let owner = run_candidates("owner");
    assert!(titles(&owner).contains(&"돼지고기김치찌개"));
    assert!(!titles(&owner).contains(&"김치전골"));
    assert_eq!(owner.len(), DISH_CANDIDATE_LIMIT);
}

// ---------------------------------------------------------------------------
// 목록 밖 제목 (2)
// ---------------------------------------------------------------------------

#[test]
fn off_catalog_titles_match_the_shared_fixture() {
    let all = cases("off_catalog");
    assert!(all.len() >= 55, "{}", all.len());
    let owner = inventory("owner");
    let mut seen: Vec<Option<&str>> = Vec::new();
    for c in all {
        let title = c["title"].as_str().unwrap();
        let m = menu(
            title,
            &strs(&c["owned"]),
            &strs(&c["missing"]),
            None,
            &owner,
        );
        assert_eq!(in_catalog(title), c["in_catalog"].as_str(), "{title}");
        assert_eq!(known_dish(title), c["known"], "{title}");
        let reason = unreal_menu_reason(&m, &owner, &ids(&c["selected_ids"]));
        assert_eq!(reason, c["reason"].as_str(), "{title}");
        if !seen.contains(&reason) {
            seen.push(reason);
        }
        // 목록의 요리는 새 사유에 걸리지 않는다
        if !c["in_catalog"].is_null() {
            assert!(reason.is_none() || reason == Some(UNREAL_AS_IS), "{title}");
        }
    }
    assert_eq!(seen.len(), 1 + UNREAL_KINDS.len());
}

#[test]
fn reported_and_surveyed_titles() {
    let owner = inventory("owner");
    let reason = |title: &str, selected: bool| -> Option<&'static str> {
        let c = cases("off_catalog")
            .iter()
            .find(|c| {
                c["title"] == title && !c["selected_ids"].as_array().unwrap().is_empty() == selected
            })
            .unwrap_or_else(|| panic!("{title}"));
        let m = menu(
            title,
            &strs(&c["owned"]),
            &strs(&c["missing"]),
            None,
            &owner,
        );
        unreal_menu_reason(&m, &owner, &ids(&c["selected_ids"]))
    };
    // 사용자가 신고한 6개는 모두 걸린다(Phase 249 에서는 마지막 하나가 통과했다)
    for (title, expected) in [
        ("샤인머스켓 미나리 오리엔탈 무침", UNREAL_AS_IS),
        ("샤인머스켓 베이컨대파 크림치즈 김말이", UNREAL_AS_IS),
        ("사골 토마토 느타리 채소전골", UNREAL_INGREDIENT_LIST),
        ("미나리 순두부 달걀찜", UNREAL_INGREDIENT_LIST),
        ("느타리버섯 당근 양파 굴소스볶음", UNREAL_INGREDIENT_LIST),
        ("순두부 느타리버섯 된장찌개", UNREAL_INGREDIENT_PAIR),
        // 조사에서 통과하던 두 재료짜리 제목
        ("미나리 순두부찜", UNREAL_INGREDIENT_PAIR),
        ("토마토 된장찌개", UNREAL_FOREIGN_PREFIX),
        ("크림치즈 김말이", UNREAL_INGREDIENT_PAIR),
        ("샤인머스켓 샐러드", UNREAL_AS_IS),
        ("김치 크림치즈 토스트", UNREAL_FOREIGN_PREFIX),
        ("미나리 베이컨 볶음", UNREAL_INGREDIENT_PAIR),
        ("미나리 페스토 파스타", UNREAL_INGREDIENT_PAIR),
        ("순두부 김치 그라탕", UNREAL_INGREDIENT_PAIR),
    ] {
        assert_eq!(reason(title, false), Some(expected), "{title}");
    }
    // 실제 요리: 이름만 둔 요리, 새로 넣은 요리, 가운데 낀 낱말
    for title in [
        "마라탕",
        "닭한마리",
        "미나리삼겹살",
        "돼지고기 콩나물찜",
        "참치 김치 두부 찌개",
        "차돌된장찌개",
        "명란파스타",
        "순두부 계란탕",
        "사골 순두부탕",
    ] {
        assert_eq!(reason(title, false), None, "{title}");
    }
    // 사용자가 그대로 먹는 재료를 직접 골랐으면 그 재료 때문에 걸지 않는다
    assert_eq!(reason("샤인머스켓 샐러드", true), None);
    // 재료가 아닌 낱말을 앞에 붙인 제목은 걸지 않는다
    assert_eq!(reason("우리집 된장찌개", false), None);
    assert_eq!(
        off_catalog_reason("우리집 된장찌개", &[], &["두부"], true),
        None
    );
    assert_eq!(off_catalog_reason("", &[], &[], true), None);
    // 양념 분류 품목은 세지 않는다
    let names = unreal_inventory_names(&owner);
    assert!(!names.contains(&"굴소스") && names.contains(&"미나리"));
}

// ---------------------------------------------------------------------------
// 채우기 (1)
// ---------------------------------------------------------------------------

#[test]
fn fill_menus_match_the_shared_fixture() {
    let all = cases("fill_cases");
    assert!(all.len() >= 12);
    for c in all {
        let name = c["name"].as_str().unwrap();
        let o = opts(&c["options"]);
        let inv = inventory(c["inventory"].as_str().unwrap());
        let kept: Vec<RecommendedMenu> = strs(&c["kept"])
            .iter()
            .map(|t| RecommendedMenu::new(t, "요약"))
            .collect();
        let limit = c["limit"].as_u64().unwrap() as usize;
        let menus = catalog_fill_menus(
            &candidates_for(&inv, &o),
            &inv,
            &o.selected,
            &o.avoid,
            &o.history,
            &kept,
            limit,
        );
        assert_eq!(menu_titles(&menus), strs(&c["titles"]), "{name}");
        let types: Vec<&str> = menus
            .iter()
            .map(|m| m.dish_type.as_deref().unwrap())
            .collect();
        assert_eq!(types, strs(&c["types"]), "{name}");
        assert!(menus.len() <= limit, "{name}");
        for m in &menus {
            assert!(is_catalog_fallback_menu(m), "{name}");
            // 남은 메뉴와 제목이 겹치지 않는다
            for k in &kept {
                assert!(
                    !titles_overlap(&normalize_title(&m.title), &normalize_title(&k.title)),
                    "{name}"
                );
            }
            if let Some(max) = o.max_cook_minutes {
                assert!(m.cook_minutes.unwrap() <= max, "{name}");
            }
            if !o.selected.is_empty() {
                assert!(!m.used_selected_items.is_empty(), "{name}");
            }
        }
    }
    let titles_of = |name: &str| strs(&case("fill_cases", name)["titles"]);
    // 남은 메뉴와 종류가 다른 후보를 먼저 찾는다
    assert_ne!(
        case("fill_cases", "owner_one_stew_kept")["types"][0],
        "국물"
    );
    // 같은 묶음(김치찌개)·겹치는 제목은 채우지 않는다
    assert!(
        titles_of("owner_kimchi_stew_kept_skips_its_family_and_overlaps")
            .iter()
            .all(|t| !t.contains("김치찌개"))
    );
    // 계란 묶음은 3개까지: 하나 남았으면 계란 요리로도 채우고, 셋이 남았으면 계란 요리는 더 넣지 않는다
    assert_eq!(
        titles_of("egg_kimchi_egg_family_counts_up_to_three"),
        ["계란찜"]
    );
    assert!(
        titles_of("egg_kimchi_three_egg_dishes_kept")
            .iter()
            .all(|t| !t.contains("계란"))
    );
}

async fn verify(menus: Vec<RecommendedMenu>, inv: &[InventoryRow], o: &Opts) -> AgentOutput {
    let settings = Settings::for_tests();
    let yt = FakeYoutube::default();
    verify_and_match_output(
        &settings,
        &AgentOutput::with_menus("서울", menus),
        inv,
        VerifyOptions {
            exclude_ingredients: &o.avoid,
            selected_item_ids: &o.selected,
            fridge_only: o.fridge_only,
            prioritize_expiring: o.prioritize_expiring,
            verify_youtube: false,
            youtube: &yt,
        },
    )
    .await
}

fn model_menus(c: &Value, inv: &[InventoryRow]) -> Vec<RecommendedMenu> {
    c["model"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| {
            menu(
                m["title"].as_str().unwrap(),
                &strs(&m["owned"]),
                &strs(&m["missing"]),
                m["cook_minutes"].as_i64(),
                inv,
            )
        })
        .collect()
}

async fn run_flow(c: &Value, partial_fill_enabled: bool) -> MenuAlgorithmOutcome {
    let o = opts(&c["options"]);
    let inv = inventory(c["inventory"].as_str().unwrap());
    let verified = verify(model_menus(c, &inv), &inv, &o).await;
    apply_menu_algorithm_detailed(
        verified,
        &inv,
        &o.history,
        &o.avoid,
        &MenuAlgorithmOptions {
            max_cook_minutes: o.max_cook_minutes,
            prioritize_expiring: o.prioritize_expiring,
            style_preference: None,
        },
        partial_fill_enabled,
    )
}

#[tokio::test]
async fn flow_outcomes_match_the_shared_fixture() {
    let all = cases("flow_cases");
    assert!(all.len() >= 15);
    for c in all {
        let name = c["name"].as_str().unwrap();
        let out = run_flow(c, true).await;
        let menus = &out.output.menus;
        assert_eq!(menu_titles(menus), strs(&c["titles"]), "{name}");
        let filled: Vec<&str> = menus
            .iter()
            .filter(|m| is_catalog_fallback_menu(m))
            .map(|m| m.title.as_str())
            .collect();
        assert_eq!(filled, strs(&c["filled"]), "{name}");
        assert_eq!(out.catalog_fallback, filled.len(), "{name}");
        assert_eq!(
            catalog_fill_reason(&out.unreal, out.catalog_fallback, out.partial_fill),
            c["reason"].as_str(),
            "{name}"
        );
        let kind = if out.notices.iter().any(|n| n == CATALOG_FALLBACK_NOTICE) {
            Some("full")
        } else if out.notices.iter().any(|n| n == CATALOG_PARTIAL_FILL_NOTICE) {
            Some("partial")
        } else {
            None
        };
        assert_eq!(kind, c["notice"].as_str(), "{name}");
        if kind.is_some() {
            // 안내 문구는 맨 앞에 한 번
            assert!(
                out.notices[0] == CATALOG_FALLBACK_NOTICE
                    || out.notices[0] == CATALOG_PARTIAL_FILL_NOTICE,
                "{name}"
            );
        }
        assert_eq!(out.partial_fill, kind == Some("partial"), "{name}");
        // 걸린 수(되살린 것 포함)·되살린 수·세부 사유별 수
        assert_eq!(
            (out.unreal.dropped + out.unreal.kept) as u64,
            c["flagged"].as_u64().unwrap(),
            "{name}"
        );
        assert_eq!(
            out.unreal.kept as u64,
            c["restored"].as_u64().unwrap(),
            "{name}"
        );
        let kinds: Map<String, Value> = UNREAL_KINDS
            .iter()
            .zip(out.unreal_kinds)
            .filter(|(_, n)| *n > 0)
            .map(|(k, n)| ((*k).to_string(), json!(n)))
            .collect();
        assert_eq!(Value::Object(kinds), c["kinds"], "{name}");
        // 채운 메뉴가 있으면 되살린 메뉴는 없다(지어낸 제목은 채울 후보가 없을 때만 되살린다)
        assert!(filled.is_empty() || out.unreal.kept == 0, "{name}");
        // 목록 밖 요리는 목록의 요리 뒤다(고른 재료 수가 같을 때)
        let ranks: Vec<(std::cmp::Reverse<usize>, u8)> = menus
            .iter()
            .map(|m| {
                (
                    std::cmp::Reverse(m.used_selected_items.len()),
                    off_catalog_rank(&m.title),
                )
            })
            .collect();
        let mut sorted = ranks.clone();
        sorted.sort();
        assert_eq!(ranks, sorted, "{name}");
        // 다시 돌려도 같다(워커가 만든 결과를 이 서버가 다시 확인하는 길): 더 채우지도 빼지도 않는다
        if menus.len() >= 2 {
            let o = opts(&c["options"]);
            let inv = inventory(c["inventory"].as_str().unwrap());
            let again = verify(menus.clone(), &inv, &o).await;
            let out2 = apply_menu_algorithm_detailed(
                again,
                &inv,
                &o.history,
                &o.avoid,
                &MenuAlgorithmOptions {
                    max_cook_minutes: o.max_cook_minutes,
                    prioritize_expiring: o.prioritize_expiring,
                    style_preference: None,
                },
                true,
            );
            assert_eq!(
                menu_titles(&out2.output.menus),
                strs(&c["titles"]),
                "{name}"
            );
            assert_eq!(out2.catalog_fallback, 0, "{name}");
            assert!(out2.notices.is_empty(), "{name}: {:?}", out2.notices);
        }
    }
}

#[tokio::test]
async fn partial_fill_switch_off_keeps_the_phase252_behaviour() {
    // 끄는 스위치(`AI_CATALOG_PARTIAL_FILL_ENABLED=false`): 쓸 메뉴가 하나 남았으면 채우지 않는다
    assert!(Settings::default().ai_catalog_partial_fill_enabled);
    let c = case("flow_cases", "one_real_and_one_pair");
    let off = run_flow(c, false).await;
    // 걸린 메뉴(재료 두 개)는 되살려 2개를 채운다(Phase 249 규칙)
    assert_eq!(off.catalog_fallback, 0);
    assert!(!off.partial_fill && off.notices.is_empty());
    let mut got = menu_titles(&off.output.menus);
    got.sort();
    assert_eq!(got, ["미나리 순두부찜", "순두부찌개"]);
    assert_eq!((off.unreal.dropped, off.unreal.kept), (0, 1));
    let one = run_flow(case("flow_cases", "one_real_menu_only"), false).await;
    assert_eq!(menu_titles(&one.output.menus), ["순두부찌개"]);
    // 쓸 메뉴가 하나도 없을 때 대신 만드는 동작(Phase 251·252)은 스위치와 무관하다
    for name in ["all_invented", "empty_model_output"] {
        let c = case("flow_cases", name);
        let out = run_flow(c, false).await;
        assert_eq!(menu_titles(&out.output.menus), strs(&c["titles"]), "{name}");
        assert_eq!(out.notices[0], CATALOG_FALLBACK_NOTICE, "{name}");
        assert!(!out.partial_fill);
    }
}

#[tokio::test]
async fn model_notice_is_kept_on_a_partial_fill_and_dropped_on_a_full_replacement() {
    for (name, kept) in [("one_real_and_one_pair", true), ("all_invented", false)] {
        let c = case("flow_cases", name);
        let o = opts(&c["options"]);
        let inv = inventory(c["inventory"].as_str().unwrap());
        let mut verified = verify(model_menus(c, &inv), &inv, &o).await;
        verified.fallback_notice = Some("모델이 쓴 안내".into());
        let out = apply_menu_algorithm_detailed(
            verified,
            &inv,
            &o.history,
            &o.avoid,
            &MenuAlgorithmOptions::default(),
            true,
        );
        assert_eq!(out.output.fallback_notice.is_some(), kept, "{name}");
    }
}

// ---------------------------------------------------------------------------
// 프롬프트 (4·5·6·7)
// ---------------------------------------------------------------------------

#[test]
fn prompt_rules_match_the_shared_fixture() {
    let all = cases("rules");
    assert_eq!(all.len(), 64);
    let guard = format!("- {DATA_ONLY_GUARD}");
    for c in all {
        let o = &c["options"];
        let b = |k: &str| o[k].as_bool().unwrap();
        let opts = PromptRuleOptions {
            fridge_only: b("fridge_only"),
            has_selected: b("has_selected"),
            web_search: b("web_search"),
            has_candidates: b("has_candidates"),
            has_as_is: b("has_as_is"),
            style_preference: o["style_preference"].as_str(),
            servings: o["servings"].as_i64(),
            context_rules: o["context_rules"].as_str().unwrap(),
            research_from_candidates: b("research_from_candidates"),
            max_cook_minutes: o["max_cook_minutes"].as_i64(),
            urgency_rule: b("urgency_rule"),
            search_tools: b("search_tools"),
            catalog_choice: b("catalog_choice"),
            candidates_only: b("candidates_only"),
        };
        let rules = phase23_prompt_rules(&opts);
        assert_eq!(rules, c["expected"].as_str().unwrap(), "{o}");
        let lines: Vec<&str> = rules.split('\n').collect();
        assert_eq!(lines.last(), Some(&guard.as_str()));
        assert_eq!(rules.matches(DATA_ONLY_GUARD).count(), 1);
        let strict = opts.has_candidates && opts.candidates_only;
        assert_eq!(lines.contains(&CANDIDATE_PROMPT_RULE_STRICT), strict);
        assert_eq!(
            lines.contains(&CANDIDATE_PROMPT_RULE),
            opts.has_candidates && !strict
        );
        assert_eq!(
            lines.contains(&CATALOG_CHOICE_PROMPT_RULE_STRICT),
            strict && opts.catalog_choice
        );
        if strict {
            assert!(!lines.contains(&CATALOG_CHOICE_PROMPT_RULE));
            assert!(!rules.contains("보충") && !rules.contains(CATALOG_NOT_IN_LIST));
        }
        if !opts.has_candidates {
            // 후보 구역이 없으면 그 표시는 아무것도 바꾸지 않는다
            assert_eq!(
                rules,
                phase23_prompt_rules(&PromptRuleOptions {
                    candidates_only: false,
                    ..opts
                })
            );
        }
    }
}

fn synthetic(n: usize) -> Vec<DishCandidate> {
    (0..n)
        .map(|i| DishCandidate {
            title: format!("요리{i}"),
            dish_type: "기타".into(),
            minutes: 10 + i as i64,
            main: vec!["두부".into()],
            optional: vec![],
            owned_main: vec!["두부".into()],
            owned_optional: vec![],
            missing: vec![],
            uses_selected: 0,
            score: 10,
        })
        .collect()
}

#[test]
fn candidates_only_matches_the_shared_fixture() {
    let mut yes = 0;
    for c in cases("candidates_only") {
        let got = candidates_only(
            &synthetic(c["candidates"].as_u64().unwrap() as usize),
            c["style_preference"].as_str(),
            c["has_avoid"].as_bool().unwrap(),
            c["max_cook_minutes"].as_i64(),
            c["has_selected"].as_bool().unwrap(),
        );
        assert_eq!(got, c["expected"], "{c}");
        yes += usize::from(got);
    }
    assert_eq!(yes, 3);
}

#[test]
fn candidate_lines_match_the_shared_fixture() {
    for c in cases("candidate_parts") {
        let cand = &candidates(&json!([c["candidate"]]))[0];
        assert_eq!(
            candidate_part(cand, c["with_optional"].as_bool().unwrap()),
            c["expected"].as_str().unwrap(),
            "{}",
            cand.title
        );
    }
    let soup = DishCandidate {
        title: "순두부찌개".into(),
        minutes: 20,
        main: vec!["순두부".into()],
        optional: vec!["계란".into(), "대파".into()],
        ..synthetic(1).remove(0)
    };
    assert_eq!(
        candidate_part(&soup, true),
        "순두부찌개[20분](순두부 | 부재료: 계란·대파)"
    );
    assert_eq!(candidate_part(&soup, false), "순두부찌개[20분](순두부)");
    // 가진 주재료가 밥뿐이면 가진 부재료의 첫 번째를 그 자리에 적는다(없으면 그대로)
    let rice = DishCandidate {
        title: "볶음밥".into(),
        minutes: 15,
        main: vec!["밥".into()],
        ..soup.clone()
    };
    assert_eq!(
        candidate_part(&rice, true),
        "볶음밥[15분](계란 | 부재료: 대파)"
    );
    let plain = DishCandidate {
        title: "흰죽".into(),
        optional: vec![],
        ..rice.clone()
    };
    assert_eq!(candidate_part(&plain, true), "흰죽[15분](밥)");
    for c in cases("blocks") {
        let name = c["name"].as_str().unwrap();
        let cands = candidates(&c["candidates"]);
        let block = candidates_block(&cands);
        assert_eq!(block, c["block"].as_str().unwrap(), "{name}");
        assert_eq!(prompt_candidate_titles(&cands), strs(&c["shown"]), "{name}");
        assert!(block.chars().count() <= CANDIDATE_BLOCK_MAX_CHARS, "{name}");
    }
    // 상한을 넘으면 부재료부터 뺀다(후보는 모두 남는다). 그래도 넘으면 뒤쪽 후보를 뺀다.
    let block = |name: &str| case("blocks", name)["block"].as_str().unwrap();
    assert!(block("twelve_with_optionals_fit").contains(CANDIDATE_OPTIONAL_HEAD));
    let dropped = case("blocks", "optionals_are_dropped_before_candidates");
    assert!(!block("optionals_are_dropped_before_candidates").contains(CANDIDATE_OPTIONAL_HEAD));
    assert_eq!(
        dropped["shown"].as_array().unwrap().len(),
        dropped["candidates"].as_array().unwrap().len()
    );
    let cut = case("blocks", "then_trailing_candidates_are_dropped");
    let shown = cut["shown"].as_array().unwrap().len();
    assert!(shown > 0 && shown < cut["candidates"].as_array().unwrap().len());
    assert_eq!(block("empty"), "");
}

#[test]
fn names_line_matches_the_shared_fixture() {
    for c in cases("names_lines") {
        assert_eq!(
            other_names_line(&strs(&c["names"])),
            c["expected"].as_str().unwrap()
        );
    }
    assert_eq!(other_names_line(&[]), "");
    let line = other_names_line(&["우유".into(), "따\"옴표".into(), "줄\n바꿈".into()]);
    // 한 줄이다: 이름은 JSON 배열로 적어 줄바꿈·따옴표가 줄을 끊지 못한다
    assert_eq!(line.matches('\n').count(), 1);
    assert!(line.starts_with(&format!("\n{INVENTORY_OTHER_NAMES_HEAD}[")));
    let many: Vec<String> = (0..47).map(|i| format!("재료{i}")).collect();
    let line = other_names_line(&many);
    assert!(line.ends_with("] 외 7개"), "{line}");
    assert!(line.contains("\"재료39\"") && !line.contains("\"재료40\""));
}

fn request(v: &Value) -> MenuRecommendationRequest {
    MenuRecommendationRequest {
        servings: v["servings"].as_i64().unwrap(),
        max_cook_minutes: v["max_cook_minutes"].as_i64(),
        style_preference: v["style_preference"].as_str().map(String::from),
        exclude_ingredients: strs(&v["exclude_ingredients"]),
        prioritize_expiring: v["prioritize_expiring"].as_bool().unwrap(),
        selected_item_ids: ids(&v["selected_item_ids"]),
        fridge_only: v["fridge_only"].as_bool().unwrap(),
        ..Default::default()
    }
}

#[test]
fn prompt_inventory_diet_matches_the_shared_fixture() {
    let all = cases("diet_cases");
    assert!(all.len() >= 15);
    let row_ids =
        |rows: &[Value]| -> Vec<i64> { rows.iter().map(|r| r["id"].as_i64().unwrap()).collect() };
    for c in all {
        let name = c["name"].as_str().unwrap();
        let req = request(&c["request"]);
        let inv = inventory(c["inventory"].as_str().unwrap());
        let avoid = strs(&c["avoid"]);
        // 빠른 추천과 같은 차례: 나누기 → 후보 → 더 싣기 → 줄이기
        let (selected, mut other) = split_inventory_for_prompt_avoiding(
            &inv,
            &req.selected_item_ids,
            c["max_items"].as_u64().unwrap() as usize,
            &avoid,
        );
        let history = MenuHistory::default();
        let cands = dish_candidates(
            &inv,
            &CandidateOptions {
                selected_item_ids: &req.selected_item_ids,
                fridge_only: req.fridge_only,
                max_cook_minutes: req.max_cook_minutes,
                avoid: &avoid,
                history: &history,
                prioritize_expiring: req.prioritize_expiring,
                style_preference: req.style_preference.as_deref(),
            },
        );
        assert_eq!(titles(&cands), strs(&c["candidates"]), "{name}");
        extend_prompt_inventory(&mut other, &inv, &req.selected_item_ids, &cands, &avoid);
        assert_eq!(row_ids(&other), ids(&c["extended_ids"]), "{name}");
        let extended = other.clone();
        let names = diet_prompt_inventory(&mut other, &inv, &req.selected_item_ids, &cands);
        assert_eq!(row_ids(&other), ids(&c["other_ids"]), "{name}");
        assert_eq!(names, strs(&c["other_names"]), "{name}");
        assert_eq!(
            row_ids(&selected),
            ids(&c["selected_ids_in_prompt"]),
            "{name}"
        );
        if !candidates_shown(&cands) {
            // 후보가 3개보다 적으면 줄이지 않는다
            assert_eq!(other, extended, "{name}");
            assert!(names.is_empty(), "{name}");
            continue;
        }
        // 그대로 먹는 재료는 싣지 않는다. 그대로 싣는 품목은 어느 후보의 주재료·부재료이거나, (보완) 임박 표시가
        // 붙은 품목이다 — 임박 품목은 후보가 쓰지 않아도 8개까지 그대로 싣는다(긴급한 것부터)
        assert!(other.iter().all(|r| r["as_is"] != true), "{name}");
        let used: Vec<&str> = cands
            .iter()
            .flat_map(|x| x.owned_main.iter().chain(&x.owned_optional))
            .map(String::as_str)
            .collect();
        let extra: Vec<&Value> = other
            .iter()
            .filter(|r| !used.contains(&r["name"].as_str().unwrap()))
            .collect();
        let extra_ids: Vec<i64> = extra.iter().map(|r| r["id"].as_i64().unwrap()).collect();
        assert_eq!(extra_ids, ids(&c["urgent_extra_ids"]), "{name}");
        assert!(extra.iter().all(|r| r["urgent"] == true), "{name}");
        assert!(extra.len() <= PROMPT_URGENT_EXTRA_ROWS, "{name}");
        if name == "urgent_many_keeps_eight_full_rows" {
            assert_eq!(extra.len(), PROMPT_URGENT_EXTRA_ROWS);
            assert!(names.len() >= 4);
        }
        assert!(names.iter().all(|n| !used.contains(&n.as_str())), "{name}");
        // 그대로 싣는 품목 + 이름만 적는 품목 + 뺀 그대로 먹는 재료 = 줄이기 전 재고
        let as_is = extended.iter().filter(|r| r["as_is"] == true).count();
        assert_eq!(other.len() + names.len() + as_is, extended.len(), "{name}");
    }
}

#[test]
fn fast_prompts_match_the_shared_fixture() {
    let all = cases("fast_prompts");
    assert!(all.len() >= 30);
    let guard = format!("- {DATA_ONLY_GUARD}");
    let mut strict_seen = 0;
    for c in all {
        let name = c["name"].as_str().unwrap();
        let req = request(&c["request"]);
        let selected = c["selected"].as_array().unwrap().clone();
        let other = c["other"].as_array().unwrap().clone();
        let cands = candidates(&c["candidates"]);
        let other_names = strs(&c["other_names"]);
        let build = |catalog_choice: bool| {
            fast_user_prompt(&FastPromptInput {
                request: &req,
                selected: &selected,
                other: &other,
                recipe_research: c["recipe_research"].as_str(),
                candidates: &cands,
                context_rules: c["context_rules"].as_str().unwrap(),
                research_from_candidates: c["research_from_candidates"].as_bool().unwrap(),
                catalog_choice,
                other_names: &other_names,
            })
        };
        let choice = !catalog_choice_titles(&cands).is_empty();
        assert_eq!(choice, c["catalog_choice"], "{name}");
        let prompt = build(choice);
        assert_eq!(prompt, c["expected"].as_str().unwrap(), "{name}");
        // 고정 형식으로 다시 부를 때: 규칙 줄 하나만 빠진 같은 글
        let without = build(false);
        assert_eq!(strip_catalog_choice_rule(&prompt), without, "{name}");
        assert_eq!(strip_catalog_choice_rule(&without), without, "{name}");
        // 보안: 금지 문장은 한 번만, 규칙의 마지막 줄. 웹검색 글은 표시 줄 안에만
        assert!(prompt.ends_with(&guard), "{name}");
        assert_eq!(prompt.matches(DATA_ONLY_GUARD).count(), 1, "{name}");
        let pairs = usize::from(!c["recipe_research"].is_null());
        assert_eq!(
            prompt.matches(RESEARCH_BLOCK_START).count(),
            pairs,
            "{name}"
        );
        assert_eq!(prompt.matches(RESEARCH_BLOCK_END).count(), pairs, "{name}");
        assert_eq!(prompt.matches("<<<").count(), pairs * 2, "{name}");
        assert_eq!(prompt.matches(">>>").count(), pairs * 2, "{name}");
        if pairs == 1 {
            let inside = prompt
                .split_once(RESEARCH_BLOCK_START)
                .unwrap()
                .1
                .split_once(RESEARCH_BLOCK_END)
                .unwrap()
                .0;
            assert_eq!(
                inside.trim(),
                c["recipe_research"].as_str().unwrap(),
                "{name}"
            );
        }
        let strict = candidates_only(
            &cands,
            req.style_preference.as_deref(),
            !req.exclude_ingredients.is_empty(),
            req.max_cook_minutes,
            !selected.is_empty(),
        );
        assert_eq!(strict, c["strict"], "{name}");
        let lines: Vec<&str> = prompt.split('\n').collect();
        if strict {
            strict_seen += 1;
            assert!(!prompt.contains("보충") && !prompt.contains(CATALOG_NOT_IN_LIST));
            assert!(lines.contains(&CANDIDATE_TASK_SENTENCE_STRICT), "{name}");
        } else if !candidates_block(&cands).is_empty() {
            assert!(lines.contains(&CANDIDATE_TASK_SENTENCE), "{name}");
            assert!(lines.contains(&CANDIDATE_PROMPT_RULE), "{name}");
        }
        let shown = candidates_shown(&cands);
        assert_eq!(shown, c["candidates_shown"], "{name}");
        let key = c["system"].as_str().unwrap();
        let system = fast_system_prompt_for(req.fridge_only, shown, strict);
        assert_eq!(fixture()["system_prompts"][key], system, "{name}");
        assert_eq!(
            key.ends_with("_candidates_prefer"),
            shown && !strict,
            "{name}"
        );
        // 보완 1: 사용자 글이 보충을 허용하면 시스템 글은 "후보에 적힌 이름만"이라고 하지 않는다
        assert!(
            !(prompt.contains("보충") && system.contains("후보에 적힌 이름만")),
            "{name}"
        );
        assert_eq!(system.contains("보충"), shown && !strict, "{name}");
        assert_eq!(
            prompt.contains(INVENTORY_OTHER_NAMES_HEAD),
            !other_names.is_empty(),
            "{name}"
        );
        assert!(
            prompt.chars().count() as u64 <= c["before_diet_chars"].as_u64().unwrap(),
            "{name}"
        );
        // 요청별 응답 형식: 후보만 고르게 하는 요청이면 `후보에 없음` 값이 없다
        if choice {
            let titles = catalog_choice_titles(&cands);
            let schemas = CatalogSchemas::for_titles_strict(&titles, strict).unwrap();
            let dumped = schemas.openai.to_string() + &schemas.gemini.to_string();
            assert_eq!(dumped.contains(CATALOG_NOT_IN_LIST), !strict, "{name}");
        }
    }
    assert!(strict_seen >= 8, "{strict_seen}");
    let expected = |name: &str| case("fast_prompts", name)["expected"].as_str().unwrap();
    // 신고가 나온 냉장고: 그대로 먹는 재료(샤인머스켓)는 프롬프트에 없고, 글자 수가 줄었다
    let normal = expected("owner_normal");
    assert!(!normal.contains("샤인머스켓") && !normal.contains("as_is"));
    let before = case("fast_prompts", "owner_normal")["before_diet_chars"]
        .as_u64()
        .unwrap();
    assert!((normal.chars().count() as u64) * 10 < before * 8);
    // 사용자가 고른 그대로 먹는 재료는 그대로 실린다
    assert!(expected("owner_selected_eat_as_is_item").contains("\"name\": \"샤인머스켓\""));
    // 조건(스타일·못 먹는 재료·조리 시간·고른 재료)이 있으면 전과 같이 보충을 허용한다
    for name in [
        "owner_style_keeps_the_supplement_rule",
        "owner_exclude_keeps_the_supplement_rule",
        "owner_saved_avoid_keeps_the_supplement_rule",
        "owner_cook_time_keeps_the_supplement_rule",
        "owner_selected_minari",
    ] {
        assert_eq!(case("fast_prompts", name)["strict"], false, "{name}");
        assert!(expected(name).contains("보충"), "{name}");
    }
}

#[test]
fn strict_schemas_match_the_shared_fixture() {
    for c in cases("schemas") {
        let name = c["name"].as_str().unwrap();
        let owned = strs(&c["titles"]);
        let titles: Vec<&str> = owned.iter().map(String::as_str).collect();
        let strict = c["strict"].as_bool().unwrap();
        let openai = openai_response_format_for_strict(&titles, strict);
        let gemini = gemini_response_schema_for_strict(&titles, strict);
        assert_eq!(openai, c["openai"], "{name}");
        assert_eq!(gemini, c["gemini"], "{name}");
        if titles.is_empty() {
            assert!(CatalogSchemas::for_titles_strict(&titles, strict).is_none());
            continue;
        }
        let choices = &openai["json_schema"]["schema"]["$defs"]["RecommendedMenu"]["properties"]
            [CATALOG_TITLE_FIELD]["enum"];
        let choices = strs(choices);
        assert_eq!(
            choices.iter().any(|t| t == CATALOG_NOT_IN_LIST),
            !strict,
            "{name}"
        );
        assert_eq!(&choices[..titles.len()], owned.as_slice(), "{name}");
        if !strict {
            // 표시가 없으면 전과 같은 형식이다
            assert_eq!(openai, openai_response_format_for(&titles), "{name}");
            assert_eq!(gemini, gemini_response_schema_for(&titles), "{name}");
        }
    }
}

// ---------------------------------------------------------------------------
// 전체 경로 (모델 응답 → 저장 전 결과)
// ---------------------------------------------------------------------------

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

struct Run {
    output: AgentOutput,
    trace: Value,
    calls: Vec<OpenAiCall>,
    /// 호출마다 받은 응답 형식(요청마다 만든 것이 없으면 `None`)
    formats: Vec<Option<Value>>,
}

async fn run_fast(model: AgentOutput, configure: impl FnOnce(&mut Settings)) -> Run {
    let mut s = Settings::for_tests();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = "sk-test".into();
    s.openai_fallback_models = String::new();
    s.gemini_api_key = String::new();
    configure(&mut s);
    let s = Arc::new(s);
    let fakes = Fakes::new(model, Some((100, 10, 110)));
    let svc = fakes.services(s.clone());
    let mut ctx = AiUsageContext::new(
        s.clone(),
        Arc::new(MemoryUsageStore::default()),
        Arc::new(ReservationRegistry::default()),
        None,
    );
    let (output, _model) = generate_menu_recommendation(
        &svc,
        &HouseholdInfo::default(),
        &items("owner"),
        &MenuRecommendationRequest::default(),
        None,
        &mut ctx,
    )
    .await
    .unwrap();
    let trace: Value =
        serde_json::from_str(&ctx.trace.build(&TraceOutcome::default()).unwrap()).unwrap();
    Run {
        output,
        trace,
        calls: fakes.openai.calls(),
        formats: fakes.openai.formats.lock().unwrap().clone(),
    }
}

fn model_output(name: &str) -> AgentOutput {
    let c = case("flow_cases", name);
    let inv = inventory("owner");
    AgentOutput::with_menus("서울", model_menus(c, &inv))
}

#[tokio::test]
async fn fast_path_fills_the_missing_slot_and_reports_it() {
    let c = case("flow_cases", "one_real_and_one_pair");
    let r = run_fast(model_output("one_real_and_one_pair"), |s| {
        s.ai_catalog_partial_fill_enabled = true;
    })
    .await;
    assert_eq!(menu_titles(&r.output.menus), strs(&c["titles"]));
    assert_eq!(r.calls.len(), 1, "LLM 호출은 한 번뿐이다");
    // 안내 문구가 나가고, 실행 요약에 사유·수·세부 사유가 남는다(이름은 없다)
    let notice = r.output.fallback_notice.as_deref().unwrap();
    assert!(notice.starts_with(CATALOG_PARTIAL_FILL_NOTICE), "{notice}");
    assert_eq!(
        r.trace["catalog_fallback"],
        json!({"menus": 1, "reason": "partial_fill"})
    );
    assert_eq!(
        r.trace["unreal_dish"],
        json!({"dropped": 1, "kept": 0, "catalog_fallback": 1, "kinds": {"ingredient_pair": 1}})
    );
    assert_eq!(r.trace["catalog"]["in_catalog"], 2);
    assert_eq!(r.trace["catalog"]["off_catalog"], 0);
    // 모델이 낸 2개 가운데 1개가 정책 단계에서 빠졌다(채운 메뉴로 상쇄하지 않는다)
    assert_eq!(r.trace["dropped"]["policy"], 1);
    let dumped = r.trace.to_string();
    for m in &r.output.menus {
        assert!(!dumped.contains(&m.title), "{}", m.title);
    }

    // 스위치를 끄면(테스트 기본값) 채우지 않고 걸린 메뉴를 되살린다
    let off = run_fast(model_output("one_real_and_one_pair"), |_| {}).await;
    assert!(off.trace.get("catalog_fallback").is_none());
    assert_eq!(off.output.menus.len(), 2);
    assert!(menu_titles(&off.output.menus).contains(&"미나리 순두부찜"));
}

#[tokio::test]
async fn fast_path_prompt_is_candidates_only_with_a_slim_inventory() {
    let r = run_fast(model_output("two_real_menus_are_left_alone"), |_| {}).await;
    let call = &r.calls[0];
    // 시스템 프롬프트: 첫 지시가 "후보에서 고른다", 금지 문장이 마지막
    assert_eq!(call.system, fast_system_prompt_for(false, true, true));
    assert!(call.system.contains(CANDIDATE_SYSTEM_LEAD));
    assert!(call.system.ends_with(DATA_ONLY_GUARD));
    // 사용자 프롬프트: 보충 이야기가 없고, 그대로 먹는 재료는 없고, 후보에 쓰이지 않는 품목은 이름만
    let lines: Vec<&str> = call.user.split('\n').collect();
    assert!(lines.contains(&CANDIDATE_TASK_SENTENCE_STRICT));
    assert!(lines.contains(&CANDIDATE_PROMPT_RULE_STRICT));
    assert!(lines.contains(&CATALOG_CHOICE_PROMPT_RULE_STRICT));
    assert!(!call.user.contains("보충") && !call.user.contains(CATALOG_NOT_IN_LIST));
    assert!(!call.user.contains("샤인머스켓") && !call.user.contains("as_is"));
    assert!(call.user.contains(INVENTORY_OTHER_NAMES_HEAD));
    assert!(call.user.ends_with(&format!("- {DATA_ONLY_GUARD}")));
    // 후보 줄: 조리 시간과 가진 부재료
    let block = lines
        .iter()
        .find(|l| l.starts_with("실제 요리 후보("))
        .unwrap();
    assert!(
        block.contains("[") && block.contains(CANDIDATE_OPTIONAL_HEAD),
        "{block}"
    );
    // 응답 형식의 `catalog_title` 에 `후보에 없음` 값이 없다
    let format = r.formats[0].as_ref().unwrap().to_string();
    assert!(format.contains(CATALOG_TITLE_FIELD) && !format.contains(CATALOG_NOT_IN_LIST));
    // 검증은 전체 재고로 한다: 이름만 적힌 품목도 품목 번호가 붙는다
    assert_eq!(menu_titles(&r.output.menus).len(), 2);
    assert!(
        r.output
            .menus
            .iter()
            .flat_map(|m| &m.available_ingredients)
            .all(|a| a.matched_item_id.is_some())
    );
    // 실행 요약의 실은 품목 수는 이름만 적은 품목까지 센 수다(그대로 먹는 재료 하나만 빠진다)
    assert_eq!(
        r.trace["inventory_sent"].as_u64().unwrap() as usize,
        fixture()["inventories"]["owner"].as_array().unwrap().len() - 1
    );
}

// ---------------------------------------------------------------------------
// 보완 8·9: 안내 문구는 한 번만, 실제 추천 경로(HTTP)
// ---------------------------------------------------------------------------

#[tokio::test]
async fn partial_fill_notice_appears_once() {
    let c = case("flow_cases", "one_real_and_one_pair");
    let inv = inventory(c["inventory"].as_str().unwrap());
    let run = |notice: Option<String>| {
        let inv = inv.clone();
        let o = opts(&c["options"]);
        async move {
            let mut verified = verify(model_menus(c, &inv), &inv, &o).await;
            verified.fallback_notice = notice;
            apply_menu_algorithm_detailed(
                verified,
                &inv,
                &o.history,
                &o.avoid,
                &MenuAlgorithmOptions::default(),
                true,
            )
        }
    };
    // 보통: 안내 문구 하나가 맨 앞에 실린다
    let plain = run(None).await;
    assert!(plain.partial_fill);
    assert_eq!(plain.notices, [CATALOG_PARTIAL_FILL_NOTICE]);
    // 워커가 이미 채우고 보낸 안내 문구 안에 같은 문장이 있으면 다시 싣지 않는다
    let worker_notice = format!("{CATALOG_PARTIAL_FILL_NOTICE} 다른 안내");
    let again = run(Some(worker_notice.clone())).await;
    assert!(again.partial_fill);
    assert!(again.notices.is_empty(), "{:?}", again.notices);
    let merged = merge_notices(again.output, &again.notices);
    assert_eq!(
        merged.fallback_notice.as_deref(),
        Some(worker_notice.as_str())
    );
    assert_eq!(
        merged
            .fallback_notice
            .as_deref()
            .unwrap()
            .matches(CATALOG_PARTIAL_FILL_NOTICE)
            .count(),
        1
    );
    // 합칠 때도 이미 실은 글 안에 든 문장은 한 번만
    let out = AgentOutput {
        fallback_notice: Some(worker_notice.clone()),
        ..AgentOutput::default()
    };
    let notice = CATALOG_PARTIAL_FILL_NOTICE.to_string();
    let merged = merge_notices(out, &[notice.clone(), "새 안내".into(), notice.clone()]);
    assert_eq!(
        merged.fallback_notice.as_deref(),
        Some(format!("{worker_notice} 새 안내").as_str())
    );
    let merged = merge_notices(AgentOutput::default(), &[notice.clone(), notice.clone()]);
    assert_eq!(merged.fallback_notice.as_deref(), Some(notice.as_str()));
    // 대신 골랐다는 안내는 여전히 맨 앞이다
    let merged = merge_notices(
        AgentOutput::default(),
        &["다른 안내".into(), CATALOG_FALLBACK_NOTICE.into()],
    );
    assert_eq!(
        merged.fallback_notice.as_deref(),
        Some(format!("{CATALOG_FALLBACK_NOTICE} 다른 안내").as_str())
    );
}

#[tokio::test]
async fn recommendation_route_fills_the_missing_slot_with_partial_fill_on() {
    // 실제 추천 경로(POST …/menu-recommendations): 모델이 목록의 요리 하나와 지어낸 제목 둘을 냈다
    let mut app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = false;
        s.ai_menu_mode = "live".into();
        s.ai_menu_pipeline = "fast".into();
        s.openai_api_key = "sk-test".into();
        s.openai_fallback_models = String::new();
        s.gemini_api_key = String::new();
        s.ai_catalog_partial_fill_enabled = true;
    })
    .await;
    let named = |title: &str, owned: &[&str]| RecommendedMenu {
        cook_minutes: Some(20),
        available_ingredients: owned
            .iter()
            .map(|n| AvailableIngredient::named(n))
            .collect(),
        ..RecommendedMenu::new(title, "요약")
    };
    let model = AgentOutput::with_menus(
        "서울",
        vec![
            named("순두부찌개", &["순두부", "달걀"]),
            named("미나리 순두부찜", &["미나리", "순두부"]),
            named("토마토 된장찌개", &["토마토", "두부"]),
        ],
    );
    let fakes = Arc::new(Fakes::new(model, Some((100, 10, 110))));
    let f2 = fakes.clone();
    reconfigure(&mut app, |_| {}, move |s| f2.services(s));
    let (uid, token) = app.seed_user("민수", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    for r in fixture()["inventories"]["owner"].as_array().unwrap() {
        add_item(
            &app,
            hh,
            uid,
            r["name"].as_str().unwrap(),
            r["days_until_expiry"].as_i64().unwrap(),
            r["category"].as_str().unwrap(),
        )
        .await;
    }
    let r = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    assert_eq!(fakes.openai.calls().len(), 1, "LLM 호출은 한 번뿐이다");
    let menus = body["menus"].as_array().unwrap();
    let got: Vec<&str> = menus.iter().map(|m| m["title"].as_str().unwrap()).collect();
    // 목록의 요리 하나 + 목록의 후보로 채운 실제 요리 하나 — 지어낸 제목은 없다
    assert_eq!(got.len(), 2, "{got:?}");
    assert!(got.contains(&"순두부찌개"), "{got:?}");
    assert!(!got.contains(&"미나리 순두부찜") && !got.contains(&"토마토 된장찌개"));
    let filled: Vec<&Value> = menus
        .iter()
        .filter(|m| m["title"] != "순두부찌개")
        .collect();
    assert_eq!(filled.len(), 1);
    let filled_title = filled[0]["title"].as_str().unwrap();
    assert_eq!(in_catalog(filled_title), Some(filled_title));
    assert_ne!(filled[0]["dish_type"], "국물"); // 남은 메뉴(찌개)와 종류가 다른 요리로 채운다
    assert_eq!(filled[0]["recipe_source"], "만개의레시피 검색");
    // 안내 문구는 한 번
    let notice = body["fallback_notice"].as_str().unwrap();
    assert_eq!(notice.matches(CATALOG_PARTIAL_FILL_NOTICE).count(), 1);
    assert!(notice.starts_with(CATALOG_PARTIAL_FILL_NOTICE), "{notice}");
    // 실행 요약: 걸린 수·세부 사유·채운 사유(제목은 없다)
    let id = body["id"].as_i64().unwrap();
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT trace_json FROM menu_recommendations WHERE id = $1",
            fridge_server::params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let text: Option<String> = row.get("trace_json").unwrap();
    let trace: Value = serde_json::from_str(&text.expect("trace_json")).unwrap();
    assert_eq!(
        trace["catalog_fallback"],
        json!({"menus": 1, "reason": "partial_fill"})
    );
    let unreal = &trace["unreal_dish"];
    assert_eq!(unreal["dropped"], 2, "{unreal}");
    assert_eq!(unreal["kept"], 0);
    assert_eq!(unreal["catalog_fallback"], 1);
    let kinds = unreal["kinds"].as_object().unwrap();
    assert_eq!(kinds.values().map(|v| v.as_u64().unwrap()).sum::<u64>(), 2);
    assert!(kinds.keys().all(|k| UNREAL_KINDS.contains(&k.as_str())));
    let dumped = trace.to_string();
    for t in ["미나리", "순두부", "토마토", filled_title] {
        assert!(!dumped.contains(t), "{t}");
    }
    // 저장된 결과를 다시 읽어도 같다
    let detail = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await
        .json();
    assert_eq!(detail["menus"], body["menus"]);
}
