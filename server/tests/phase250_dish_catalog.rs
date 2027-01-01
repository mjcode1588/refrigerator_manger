//! Phase 250: 실제 요리 목록(`dish_catalog.json`)에서 고르기 — 목록 검사, 후보 고르기(`dish_candidates`),
//! 목록의 요리인지(`in_catalog`), 프롬프트 후보 줄, 재료 나열 검사 면제, 정렬·실행 요약.
//! 표는 `tests/fixtures/phase250_cases.json` 하나를 워커 테스트
//! (`legacy/fastapi-server/tests/test_phase250_worker.py`)와 같이 읽는다. 한쪽만 고치면 그쪽 테스트가 깨진다.

mod ai_support;
mod common;

use std::collections::{BTreeMap, HashSet};
use std::sync::Arc;

use serde_json::{Value, json};

use ai_support::*;
use fridge_server::ai::agent::{
    CANDIDATE_TASK_SENTENCE, CANDIDATE_TASK_SENTENCE_STRICT, HouseholdInfo, InventoryItem,
    InventoryRow, PromptRuleOptions, compose_user_prompt, generate_menu_recommendation,
    generate_stub_output, match_pantry_staple, phase23_prompt_rules, sort_by_urgency,
};
use fridge_server::ai::dish_catalog::{
    CANDIDATE_BLOCK_HEAD, CANDIDATE_BLOCK_HEAD_OWNED_ONLY, CANDIDATE_BLOCK_MAX_CHARS,
    CANDIDATE_PROMPT_RULE, CANDIDATE_PROMPT_RULE_STRICT, CandidateOptions, DISH_CANDIDATE_LIMIT,
    DISH_CATALOG_JSON, DISH_SAME_TYPE_MAX, DISH_SPICY_TAG, DishCandidate, avoids_spicy,
    candidates_block, catalog, dish_candidates, in_catalog, ingredient_matches, ingredient_names,
};
use fridge_server::ai::ingredient_match::{
    classify_dish_type, is_eat_as_is, match_score, normalize, rules, unreal_title_reason,
};
use fridge_server::ai::menu_history::{
    MenuAlgorithmOptions, MenuHistory, apply_menu_algorithm, normalize_title, unreal_menu_reason,
};
use fridge_server::ai::quota::{AiUsageContext, MemoryUsageStore, ReservationRegistry};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::ai::trace::{TraceOutcome, validate_worker_trace};
use fridge_server::config::Settings;

fn fixture() -> Value {
    serde_json::from_str(include_str!("fixtures/phase250_cases.json")).unwrap()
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

fn run_case(case: &Value) -> Vec<DishCandidate> {
    let o = &case["options"];
    let selected: Vec<i64> = o["selected_ids"]
        .as_array()
        .unwrap()
        .iter()
        .map(|v| v.as_i64().unwrap())
        .collect();
    let avoid = strs(&o["avoid"]);
    let history = MenuHistory {
        recent_titles: strs(&o["recent"]),
        cooked_titles: strs(&o["cooked"]),
        disliked_titles: strs(&o["disliked"]),
        ..Default::default()
    };
    dish_candidates(
        &inventory(case["inventory"].as_str().unwrap()),
        &CandidateOptions {
            selected_item_ids: &selected,
            fridge_only: o["fridge_only"].as_bool().unwrap(),
            max_cook_minutes: o["max_cook_minutes"].as_i64(),
            avoid: &avoid,
            history: &history,
            prioritize_expiring: o["prioritize_expiring"].as_bool().unwrap(),
            style_preference: None,
        },
    )
}

fn case(name: &str) -> Value {
    fixture()["candidate_cases"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["name"] == name)
        .unwrap_or_else(|| panic!("case {name}"))
        .clone()
}

fn titles(cands: &[DishCandidate]) -> Vec<&str> {
    cands.iter().map(|c| c.title.as_str()).collect()
}

// ---------------------------------------------------------------------------
// 목록 검사
// ---------------------------------------------------------------------------

#[test]
fn catalog_entries_are_well_formed() {
    let cat = catalog();
    assert!(
        // Phase 267: 요리 60개를 더했다(381 → 441)
        (250..=500).contains(&cat.dishes.len()),
        "{}",
        cat.dishes.len()
    );
    let r = rules();
    let mut types: HashSet<&str> = r.dish_types.iter().map(|d| d.dish_type.as_str()).collect();
    types.insert(r.dish_type_other.as_str());
    let vocabulary: HashSet<&str> = cat.ingredients.iter().map(String::as_str).collect();
    assert_eq!(vocabulary.len(), cat.ingredients.len(), "재료 이름 중복");
    let mut keys: HashSet<String> = HashSet::new();
    let mut used: HashSet<&str> = HashSet::new();
    for d in &cat.dishes {
        let t = d.title.as_str();
        assert!(types.contains(d.dish_type.as_str()), "{t}: {}", d.dish_type);
        // 종류는 제목을 분류한 값과 같다(최종 메뉴의 dish_type 과 어긋나지 않게)
        assert_eq!(d.dish_type, classify_dish_type(t), "{t}");
        assert!((5..=180).contains(&d.minutes), "{t}: {}", d.minutes);
        assert!((1..=3).contains(&d.main.len()), "{t}");
        assert!(d.optional.len() <= 7, "{t}");
        assert_eq!(d.key, normalize_title(t));
        let all: Vec<&str> = d
            .main
            .iter()
            .chain(d.optional.iter())
            .map(String::as_str)
            .collect();
        let distinct: HashSet<&str> = all.iter().copied().collect();
        assert_eq!(distinct.len(), all.len(), "{t}: 재료 중복");
        for name in &all {
            assert!(vocabulary.contains(name), "{t}: 모르는 재료 {name}");
            used.insert(name);
        }
        for m in &d.main {
            assert_eq!(
                match_pantry_staple(Some(m)),
                None,
                "{t}: 주재료가 기본 양념 {m}"
            );
        }
        // 제목·다른 이름은 정규화 기준으로 겹치지 않고, 자기 재료로 Phase 249 제목 검사를 통과하며,
        // 목록의 요리로 인식된다
        for name in std::iter::once(&d.title).chain(d.aliases.iter()) {
            assert!(keys.insert(normalize_title(name)), "겹치는 이름 {name}");
            assert_eq!(unreal_title_reason(name, &all, true), None, "{name}");
            assert_eq!(in_catalog(name), Some(t), "{name}");
        }
    }
    // 재료 이름: 정규화해도 그대로이고(수식어·수량이 섞이지 않음), 자기 자신과 100점으로 맞고,
    // 그대로 먹는 재료가 아니며, 목록 어딘가에서 쓰인다
    for name in &cat.ingredients {
        assert_eq!(normalize(name).full, *name, "{name}");
        assert_eq!(match_score(name, name), Some(100), "{name}");
        assert!(!is_eat_as_is(name, "FRESH"), "{name}");
        assert!(used.contains(name.as_str()), "안 쓰는 재료 {name}");
    }
    for (name, alts) in &cat.alternatives {
        assert!(vocabulary.contains(name.as_str()), "{name}");
        for alt in alts {
            assert_eq!(normalize(alt).full, *alt, "{name}: {alt}");
            assert!(!is_eat_as_is(alt, "FRESH"), "{name}: {alt}");
        }
    }
    for staple in &cat.assumed_staples {
        assert!(vocabulary.contains(staple.as_str()), "{staple}");
    }
    // 제외 낱말: 목록의 재료에만 붙고, 그 재료 자신(과 다른 이름)을 막지 않는다
    assert!(cat.not_match.len() >= 10);
    for (name, words) in &cat.not_match {
        assert!(
            vocabulary.contains(name.as_str()) && !words.is_empty(),
            "{name}"
        );
        for own in ingredient_names(name) {
            assert!(ingredient_matches(name, own), "{name}: {own}");
        }
    }
    // 묶음: 둘 이상의 요리가 같은 이름을 쓴다(혼자면 뜻이 없다)
    let mut families: BTreeMap<&str, usize> = BTreeMap::new();
    for d in &cat.dishes {
        if let Some(f) = d.family.as_deref() {
            *families.entry(f).or_insert(0) += 1;
        }
    }
    assert!(
        !families.is_empty() && families.values().all(|n| *n >= 2),
        "{families:?}"
    );
    // 고구마맛탕은 국물이 아니다
    let matang = cat.dishes.iter().find(|d| d.title == "고구마맛탕").unwrap();
    assert_eq!(matang.dish_type, "기타");
    // 원문도 JSON 으로 읽힌다(처음 쓸 때 한 번만 읽는 값과 같은 파일)
    let raw: Value = serde_json::from_str(DISH_CATALOG_JSON).unwrap();
    assert_eq!(raw["dishes"].as_array().unwrap().len(), cat.dishes.len());
}

#[test]
fn ingredient_matches_follow_the_shared_fixture() {
    let fx = fixture();
    let rows = fx["ingredient_matches"].as_array().unwrap();
    assert!(rows.len() >= 100, "{}", rows.len());
    for r in rows {
        let (ingredient, name) = (r[0].as_str().unwrap(), r[1].as_str().unwrap());
        assert_eq!(
            ingredient_matches(ingredient, name),
            r[2].as_bool().unwrap(),
            "{ingredient} ↔ {name}"
        );
    }
    // 이름이 지목한 쌍: 갈비 제품은 소갈비가 아니고, LA갈비는 소갈비다
    for name in ["떡갈비", "닭갈비", "돼지갈비", "등갈비"] {
        assert!(!ingredient_matches("소갈비", name), "{name}");
        assert!(rows.iter().any(|r| r[0] == "소갈비" && r[1] == name));
    }
    assert!(ingredient_matches("소갈비", "LA갈비"));
}

#[test]
fn catalog_covers_common_fridge_ingredients() {
    // 흔한 냉장고 재료 하나만 있어도 냉장고 재료 전용 후보가 나온다
    for name in [
        "두부",
        "계란",
        "김치",
        "돼지고기",
        "소고기",
        "닭고기",
        "고등어",
        "오징어",
        "새우",
        "어묵",
        "스팸",
        "소시지",
        "참치캔",
        "감자",
        "고구마",
        "대파",
        "당근",
        "애호박",
        "가지",
        "느타리버섯",
        "팽이버섯",
        "표고버섯",
        "새송이버섯",
        "양송이버섯",
        "콩나물",
        "숙주",
        "시금치",
        "미나리",
        "부추",
        "깻잎",
        "상추",
        "양배추",
        "배추",
        "무",
        "오이",
        "토마토",
        "브로콜리",
        "순두부",
        "떡국떡",
        "냉동만두",
        "소면",
        "사골곰탕",
    ] {
        let rows = vec![InventoryRow {
            id: 1,
            name: name.into(),
            category: "FRESH".into(),
            ..Default::default()
        }];
        let got = dish_candidates(
            &rows,
            &CandidateOptions {
                selected_item_ids: &[],
                fridge_only: true,
                max_cook_minutes: None,
                avoid: &[],
                history: &MenuHistory::default(),
                prioritize_expiring: true,
                style_preference: None,
            },
        );
        assert!(!got.is_empty(), "{name}");
        assert!(got.iter().all(|c| c.missing.is_empty()), "{name}");
    }
}

// ---------------------------------------------------------------------------
// 후보 고르기 (공유 표)
// ---------------------------------------------------------------------------

#[test]
fn candidates_match_the_shared_fixture() {
    let fx = fixture();
    let cases = fx["candidate_cases"].as_array().unwrap();
    assert!(cases.len() >= 15, "{}", cases.len());
    let forbidden = strs(&fx["forbidden_in_titles"]);
    for c in cases {
        let name = c["name"].as_str().unwrap();
        let got = run_case(c);
        assert_eq!(serde_json::to_value(&got).unwrap(), c["expect"], "{name}");
        assert_eq!(
            candidates_block(&got),
            c["block"].as_str().unwrap(),
            "{name}"
        );
        assert!(got.len() <= DISH_CANDIDATE_LIMIT, "{name}");
        let got_titles = titles(&got);
        for want in strs(&c["include"]) {
            assert!(got_titles.contains(&want.as_str()), "{name}: {want} 없음");
        }
        let fridge_only = c["options"]["fridge_only"].as_bool().unwrap();
        let has_selected = !c["options"]["selected_ids"].as_array().unwrap().is_empty();
        let dish = |title: &str| catalog().dishes.iter().find(|d| d.title == title).unwrap();
        // 거의 같은 요리(묶음)는 하나만 — Phase 267: 묶음마다 `family_max` 개까지(계란 요리 3개)
        let mut families: BTreeMap<&str, usize> = BTreeMap::new();
        for f in got.iter().filter_map(|c| dish(&c.title).family.as_deref()) {
            *families.entry(f).or_insert(0) += 1;
        }
        assert!(
            families
                .iter()
                .all(|(f, n)| *n <= fridge_server::ai::dish_catalog::family_limit(Some(f))),
            "{name}: {families:?}"
        );
        for cand in &got {
            // 사용자가 품목을 골랐으면 그 품목을 쓰는 요리만
            if has_selected {
                assert!(cand.uses_selected > 0, "{name}: {}", cand.title);
            }
            // 주재료가 모자라도 그 요리를 정하는 첫 번째 주재료는 냉장고에 있다
            if !cand.missing.is_empty() {
                assert_eq!(
                    cand.main[0],
                    dish(&cand.title).main[0],
                    "{name}: {}",
                    cand.title
                );
            }
            // 그대로 먹는 재료(과일·요거트·주스)는 제목에도 재료에도 나오지 않는다
            for bad in &forbidden {
                assert!(!cand.title.contains(bad.as_str()), "{name}: {}", cand.title);
                if c["options"]["selected_ids"].as_array().unwrap().is_empty() {
                    assert!(
                        !cand
                            .owned_main
                            .iter()
                            .chain(cand.owned_optional.iter())
                            .any(|n| n.contains(bad.as_str())),
                        "{name}: {}",
                        cand.title
                    );
                }
            }
            assert!(!cand.owned_main.is_empty(), "{name}: {}", cand.title);
            assert!(
                cand.missing.len() <= usize::from(!fridge_only),
                "{name}: {}",
                cand.title
            );
            assert_eq!(in_catalog(&cand.title), Some(cand.title.as_str()));
        }
    }
}

#[test]
fn complaint_fridge_gets_real_dishes_only() {
    let fridge_only = run_case(&case("complaint_fridge_only"));
    let normal = run_case(&case("complaint_normal"));
    assert_eq!(fridge_only.len(), 12);
    assert_eq!(normal.len(), 12);
    // 냉장고 재료 전용: 밥이 냉장고에 없으면 밥 요리는 후보가 아니다. 일반 요청은 밥을 있는 것으로 본다.
    assert!(fridge_only.iter().all(|c| c.dish_type != "밥"));
    // Phase 267: 고기·생선이 첫 주재료인 요리에 점수를 더해 베이컨볶음밥 대신 계란볶음밥이 남는다
    assert!(titles(&normal).contains(&"계란볶음밥"));
    let with_rice = run_case(&case("complaint_fridge_only_with_rice"));
    assert!(titles(&with_rice).contains(&"계란볶음밥"));
    // 임박한 샤인머스켓(D-0)은 어느 후보의 점수에도 들어가지 않는다(같은 냉장고에서 빼도 결과가 같다)
    let mut rows = inventory("complaint");
    rows.retain(|r| r.name != "샤인머스켓");
    let opts = CandidateOptions {
        selected_item_ids: &[],
        fridge_only: true,
        max_cook_minutes: None,
        avoid: &[],
        history: &MenuHistory::default(),
        prioritize_expiring: true,
        style_preference: None,
    };
    assert_eq!(dish_candidates(&rows, &opts), fridge_only);
}

#[test]
fn candidate_rules_hold_on_the_fixture_cases() {
    // 고른 재료를 쓰는 요리만 후보다. 쓰는 요리가 없으면(그대로 먹는 재료) 후보가 없다.
    let selected = run_case(&case("selected_item_first"));
    assert!(selected.len() >= 2 && selected.iter().all(|c| c.uses_selected > 0));
    assert!(selected[0].owned_main.contains(&"미나리".to_string()));
    for name in [
        "selected_eat_as_is_item",
        "family_selected_apple_has_no_candidates",
    ] {
        assert!(run_case(&case(name)).is_empty(), "{name}");
    }
    // 조리 시간 조건
    assert!(
        run_case(&case("cook_time_limit_15"))
            .iter()
            .all(|c| c.minutes <= 15)
    );
    // 못 먹는 재료: 돼지고기(베이컨·햄 포함)·계란을 쓰는 후보가 없다
    for c in run_case(&case("excluded_pork_and_egg")) {
        let all: Vec<&String> = c.owned_main.iter().chain(c.owned_optional.iter()).collect();
        for bad in ["돼지고기", "베이컨", "달걀"] {
            assert!(!all.iter().any(|n| n.as_str() == bad), "{}: {bad}", c.title);
        }
        assert!(!c.title.contains("계란") && !c.title.contains("제육"));
    }
    // 최근 추천·요리·별로예요 메뉴는 12개 안에 들지 못한다(새 메뉴가 충분할 때)
    let repeats = run_case(&case("recent_cooked_disliked_go_last"));
    for t in ["돼지고기김치찌개", "두부김치", "순두부찌개"] {
        assert!(!titles(&repeats).contains(&t), "{t}");
    }
    // 종류 다양성: 한 종류가 상한을 넘지 않고, 같은 종류가 연달아 나오지 않는다(첫 바퀴에 다 찼을 때)
    for name in [
        "type_diversity",
        "type_diversity_fridge_only",
        "complaint_normal",
    ] {
        let got = run_case(&case(name));
        let mut counts: BTreeMap<&str, usize> = BTreeMap::new();
        for c in &got {
            *counts.entry(c.dish_type.as_str()).or_insert(0) += 1;
        }
        assert!(
            counts.values().all(|n| *n <= DISH_SAME_TYPE_MAX),
            "{name}: {counts:?}"
        );
        assert!(counts.len() >= 5, "{name}: {counts:?}");
        assert_ne!(got[0].dish_type, got[1].dish_type, "{name}");
    }
    // 주재료 하나가 모자란 요리는 일반 요청에서만, 다 있는 요리 뒤에 나온다
    let missing = run_case(&case("missing_one_main"));
    let first_missing = missing.iter().position(|c| !c.missing.is_empty()).unwrap();
    assert!(first_missing > 0);
    assert!(
        missing[first_missing..]
            .iter()
            .all(|c| c.missing.len() == 1)
    );
    assert_eq!(
        titles(&run_case(&case("missing_one_main_fridge_only"))),
        ["알리오올리오"]
    );
    // 주재료가 모자란 요리는 그 요리를 정하는 첫 번째 주재료가 있을 때만: 버터만 있다고 오징어버터구이를,
    // 우유·라면만 있다고 로제떡볶이·라볶이를 권하지 않는다
    assert!(run_case(&case("defining_main_butter_only")).is_empty());
    let got = run_case(&case("defining_main_milk_and_ramen"));
    for bad in ["로제떡볶이", "라볶이", "크림파스타"] {
        assert!(!titles(&got).contains(&bad), "{bad}");
    }
    // 갈비 제품(떡갈비)은 소갈비가 아니다. 등갈비·닭가슴살·건새우는 자기 요리가 나온다.
    // Phase 267: 떡갈비 제품은 떡갈비 요리의 주재료다(소갈비 요리는 여전히 나오지 않는다)
    assert_eq!(
        titles(&run_case(&case("galbi_product_is_not_beef_ribs"))),
        ["떡갈비"]
    );
    let ribs = run_case(&case("back_ribs_get_their_own_dishes"));
    assert_eq!(titles(&ribs)[..2], ["등갈비구이", "등갈비찜"]);
    assert!(!titles(&ribs).contains(&"제육볶음"));
    let breast = run_case(&case("chicken_breast_gets_its_own_dishes"));
    // Phase 267: 치킨까스(닭가슴살 + 빵가루)가 목록에 생겼다
    assert!(
        !breast.is_empty()
            && breast
                .iter()
                .all(|c| c.title.contains("닭가슴살") || c.title == "치킨까스")
    );
    let shrimp = run_case(&case("dried_shrimp_is_not_shrimp"));
    assert!(titles(&shrimp).contains(&"건새우볶음"));
    assert!(!titles(&shrimp).contains(&"새우볶음밥"));
    // 꼭 필요한 가루·마요네즈가 없으면 냉장고 재료 전용 후보가 아니다(일반 요청은 사야 하는 재료로 보여
    // 준다). 가루가 있으면 후보다.
    let poor = run_case(&case("essential_flour_missing_fridge_only"));
    for bad in ["김치전", "파전", "계란샐러드"] {
        assert!(!titles(&poor).contains(&bad), "{bad}");
    }
    let normal = run_case(&case("essential_flour_missing_normal"));
    let pajeon = normal.iter().find(|c| c.title == "파전").unwrap();
    assert_eq!(pajeon.missing, ["부침가루"]);
    let with_flour = run_case(&case("essential_flour_owned_fridge_only"));
    for want in ["김치전", "파전"] {
        assert!(titles(&with_flour).contains(&want), "{want}");
    }
    // 매운 음식을 못 먹으면 `매운` 태그 요리가 없다(못 먹는 재료 목록에서 온 말만 본다)
    let spicy: HashSet<&str> = catalog()
        .dishes
        .iter()
        .filter(|d| d.tags.iter().any(|t| t == DISH_SPICY_TAG))
        .map(|d| d.title.as_str())
        .collect();
    for want in [
        "김치찌개",
        "제육볶음",
        "떡볶이",
        "마파두부",
        "닭볶음탕",
        "비빔국수",
    ] {
        assert!(spicy.contains(want), "{want}");
    }
    let family = run_case(&case("family_normal"));
    assert!(family.iter().any(|c| spicy.contains(c.title.as_str())));
    for name in ["family_avoid_spicy", "family_avoid_spicy_phrase_and_egg"] {
        let got = run_case(&case(name));
        assert_eq!(got.len(), 12, "{name}");
        assert!(
            !got.iter().any(|c| spicy.contains(c.title.as_str())),
            "{name}"
        );
    }
    let words = |list: &[&str]| -> Vec<String> { list.iter().map(|s| s.to_string()).collect() };
    for list in [
        &["매운것"][..],
        &["매운 음식"],
        &["돼지고기", "매운거"],
        &["맵지 않게"],
    ] {
        assert!(avoids_spicy(&words(list)), "{list:?}");
    }
    assert!(!avoids_spicy(&[]));
    assert!(!avoids_spicy(&words(&["돼지고기", "계란", "고추"])));
    // 고기 냉장고: 불고기·삼겹살구이가 앞쪽(5개 안)에 온다
    for name in ["meat_fridge", "meat_fridge_only"] {
        let got = run_case(&case(name));
        for want in ["불고기", "삼겹살구이"] {
            assert!(titles(&got)[..5].contains(&want), "{name}: {want}");
        }
    }
    // 돼지고기 + 김치, 30분 이내: 김치찌개가 앞쪽
    // Phase 267: 첫 주재료가 고기인 요리에 점수를 더해 제육볶음이 맨 앞이고 김치찌개가 그다음이다
    let got = run_case(&case("pork_kimchi_within_30_minutes"));
    assert!(titles(&got)[..2].contains(&"돼지고기김치찌개"));
    // 같은 종류가 연달아 나오지 않는다(다른 종류가 남아 있는 동안)
    for name in ["complaint_normal", "family_normal", "meat_fridge"] {
        // Phase 267: 고기 냉장고는 후보가 8개로 줄었다(같은 주재료 상한) — 다른 종류가 남아 있는 앞쪽만 본다
        let got = run_case(&case(name));
        let head = if name == "meat_fridge" { 5 } else { 7 };
        assert!(
            got[..head]
                .windows(2)
                .all(|w| w[0].dish_type != w[1].dish_type),
            "{name}"
        );
    }
    // 빈 냉장고·그대로 먹는 재료만 있는 냉장고: 후보 없음 → 프롬프트에 아무것도 붙지 않는다
    for name in [
        "empty_fridge_has_no_candidates",
        "as_is_only_has_no_candidates",
    ] {
        let got = run_case(&case(name));
        assert!(got.is_empty(), "{name}");
        assert_eq!(candidates_block(&got), "");
    }
}

// ---------------------------------------------------------------------------
// 목록의 요리인지 · 재료 나열 검사 면제
// ---------------------------------------------------------------------------

#[test]
fn in_catalog_matches_the_shared_fixture() {
    let fx = fixture();
    let rows = fx["in_catalog"].as_array().unwrap();
    assert!(rows.len() >= 40, "{}", rows.len());
    for r in rows {
        let title = r[0].as_str().unwrap();
        assert_eq!(in_catalog(title), r[1].as_str(), "{title:?}");
    }
}

fn named(title: &str, owned: &[String]) -> RecommendedMenu {
    RecommendedMenu {
        available_ingredients: owned
            .iter()
            .map(|n| AvailableIngredient::named(n))
            .collect(),
        ..RecommendedMenu::new(title, "요약")
    }
}

#[test]
fn catalog_dishes_are_not_flagged_as_ingredient_lists() {
    let fx = fixture();
    let rows = fx["waiver"].as_array().unwrap();
    assert!(rows.len() >= 12, "{}", rows.len());
    let mut waived = 0;
    for r in rows {
        let title = r["title"].as_str().unwrap();
        let ings = strs(&r["ingredients"]);
        let refs: Vec<&str> = ings.iter().map(String::as_str).collect();
        // Phase 249 의 제목 검사는 그대로다
        assert_eq!(
            unreal_title_reason(title, &refs, true),
            r["phase249"].as_str(),
            "{title}"
        );
        // 메뉴 단계: 목록의 요리는 재료 나열 검사를 받지 않는다. 그대로 먹는 재료(as_is)는 그대로 건다.
        let got = unreal_menu_reason(&named(title, &ings), &[], &[]);
        assert_eq!(got, r["phase250"].as_str(), "{title}");
        assert_eq!(
            in_catalog(title).is_some(),
            r["in_catalog"].as_bool().unwrap(),
            "{title}"
        );
        if r["phase249"] == "ingredient_list" && r["phase250"].is_null() {
            waived += 1;
        }
    }
    assert!(waived >= 4, "{waived}");
}

#[test]
fn phase249_fixture_titles_that_are_now_unflagged() {
    // Phase 249 표에서 재료 나열로 걸리던 제목 가운데 목록의 요리라서 이제 걸리지 않는 것은 하나뿐이다.
    // 신고된 제목(complaints)은 하나도 풀리지 않는다.
    let fx: Value = serde_json::from_str(include_str!("fixtures/phase249_cases.json")).unwrap();
    let mut now_unflagged: Vec<String> = Vec::new();
    for key in ["complaints", "unreal_dishes"] {
        for c in fx[key].as_array().unwrap() {
            let title = c["title"].as_str().unwrap();
            if c["expect"].is_null() {
                continue;
            }
            let got = unreal_menu_reason(&named(title, &strs(&c["ingredients"])), &[], &[]);
            if got.is_none() {
                assert_ne!(key, "complaints", "{title}");
                now_unflagged.push(title.to_string());
            } else {
                assert_eq!(got, c["expect"].as_str(), "{title}");
            }
        }
    }
    // Phase 267: 가운데 낀 재료 낱말 하나를 빼면 목록의 요리인 제목(`콩나물 김치 두부 국` → 김치콩나물국)
    assert_eq!(
        now_unflagged,
        ["베이컨 대파 계란 볶음밥", "콩나물 김치 두부 국"]
    );
    for c in fx["complaints"].as_array().unwrap() {
        assert_eq!(in_catalog(c["title"].as_str().unwrap()), None);
    }
}

// ---------------------------------------------------------------------------
// 프롬프트
// ---------------------------------------------------------------------------

#[test]
fn prompt_strings_match_the_shared_fixture() {
    let p = &fixture()["prompts"];
    assert_eq!(CANDIDATE_PROMPT_RULE, p["rule"].as_str().unwrap());
    assert_eq!(CANDIDATE_BLOCK_HEAD, p["block_head"].as_str().unwrap());
    assert_eq!(
        CANDIDATE_BLOCK_MAX_CHARS as u64,
        p["block_max_chars"].as_u64().unwrap()
    );
    assert_eq!(
        DISH_CANDIDATE_LIMIT as u64,
        p["candidate_limit"].as_u64().unwrap()
    );
    // 후보 줄은 900자를 넘지 않고, 규칙까지 합쳐 프롬프트가 1,000자 넘게 늘지 않는다
    // Phase 256: 후보 줄과 규칙은 따로 들어간다(후보 구역은 재고 뒤, 규칙은 규칙 줄) — 글자 수 합만 본다
    for c in fixture()["candidate_cases"].as_array().unwrap() {
        let got = run_case(c);
        let block = candidates_block(&got);
        if got.is_empty() {
            assert_eq!(block, "");
            continue;
        }
        assert!(block.chars().count() <= CANDIDATE_BLOCK_MAX_CHARS);
        // Phase 256: 사야 하는 재료가 있는 후보가 없으면 '+' 설명이 없는 머리말
        assert!(
            block.starts_with(CANDIDATE_BLOCK_HEAD)
                || block.starts_with(CANDIDATE_BLOCK_HEAD_OWNED_ONLY)
        );
        assert_eq!(
            block.starts_with(CANDIDATE_BLOCK_HEAD),
            got.iter().any(|c| !c.missing.is_empty()),
            "{block}"
        );
        let total = block.chars().count() + CANDIDATE_PROMPT_RULE.chars().count() + 1;
        assert!(total < 1000, "{total}");
        // 냉장고 품목 이름(사용자 글)은 넣지 않는다 — 목록의 재료 이름만
        for word in ["500g", "오뚜기", "비비고", "동원", "국거리", "15구"] {
            assert!(!block.contains(word), "{block}");
        }
    }
}

#[test]
fn candidate_block_drops_trailing_candidates_past_the_size_bound() {
    let one = DishCandidate {
        title: "가".repeat(60),
        dish_type: "기타".into(),
        minutes: 10,
        main: vec!["두부".into()],
        optional: vec![],
        owned_main: vec!["두부".into()],
        owned_optional: vec![],
        missing: vec!["김치".into()],
        uses_selected: 0,
        score: 1,
    };
    let many = vec![one.clone(); 40];
    let block = candidates_block(&many);
    assert!(block.chars().count() <= CANDIDATE_BLOCK_MAX_CHARS);
    // Phase 267: 제목 뒤에 `[조리 시간]`
    let part = format!("{}[10분](두부 +김치)", one.title);
    let kept = block.matches(part.as_str()).count();
    assert!((1..40).contains(&kept), "{kept}");
    assert!(block.ends_with(&part));
}

#[test]
fn candidates_are_their_own_block_and_the_guard_stays_the_last_rule_line() {
    // Phase 256: 후보는 규칙 줄 사이가 아니라 재고 뒤·할 일 문장 앞의 독립 구역이다. 규칙 글은
    // "후보에서 고른다" 한 줄로 시작하고, 자료 속 지시 금지 문장은 계속 규칙의 마지막 줄이다.
    let guard = format!("- {}", fridge_server::ai::agent::DATA_ONLY_GUARD);
    let cand = vec![DishCandidate {
        title: "계란말이".into(),
        dish_type: "기타".into(),
        minutes: 15,
        main: vec!["계란".into()],
        optional: vec![],
        owned_main: vec!["달걀".into()],
        owned_optional: vec![],
        missing: vec![],
        uses_selected: 0,
        score: 18,
    }];
    // Phase 267: 제목 뒤에 `[조리 시간]`
    let block = format!("{CANDIDATE_BLOCK_HEAD_OWNED_ONLY}계란말이[15분](계란)");
    assert_eq!(candidates_block(&cand), block);
    assert_eq!(candidates_block(&[]), "");
    let rules = phase23_prompt_rules(&PromptRuleOptions {
        has_candidates: true,
        ..Default::default()
    });
    assert!(rules.starts_with(&format!("{CANDIDATE_PROMPT_RULE}\n")));
    assert!(rules.ends_with(&guard));
    assert!(!rules.contains(CANDIDATE_BLOCK_HEAD));
    let prompt = compose_user_prompt(
        "재고\n\n",
        "",
        &block,
        CANDIDATE_TASK_SENTENCE,
        &rules,
        None,
    );
    assert_eq!(
        prompt,
        format!("재고\n\n{block}\n\n{CANDIDATE_TASK_SENTENCE}\n{rules}")
    );
    // 후보가 없으면 후보 구역도 없다
    assert_eq!(
        compose_user_prompt("재고\n\n", "", "", "할 일", "- 규칙", None),
        "재고\n\n할 일\n- 규칙"
    );
}

// ---------------------------------------------------------------------------
// fast 경로 끝에서 끝까지: 프롬프트·정렬·실행 요약
// ---------------------------------------------------------------------------

/// Phase 267: `partial_fill` = 쓸 메뉴가 하나 남았을 때 목록의 후보로 채울지(운영 기본값은 켜짐).
fn fast_settings_with(partial_fill: bool) -> Arc<Settings> {
    let mut s = Settings::for_tests();
    s.ai_catalog_partial_fill_enabled = partial_fill;
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = "sk-test".into();
    s.gemini_api_key = String::new();
    Arc::new(s)
}

fn item(id: i64, name: &str, days: i64) -> InventoryItem {
    InventoryItem {
        id,
        name: name.into(),
        category: "FRESH".into(),
        quantity: 1.0,
        unit: "개".into(),
        expiry_date: Some(fridge_server::time::today_kst() + chrono::Duration::days(days)),
        ..Default::default()
    }
}

fn owned(title: &str, items: &[(&str, i64)]) -> RecommendedMenu {
    RecommendedMenu {
        recipe_url: Some("https://www.10000recipe.com/recipe/1".into()),
        available_ingredients: items
            .iter()
            .map(|(n, id)| AvailableIngredient {
                matched_item_id: Some(*id),
                ..AvailableIngredient::named(n)
            })
            .collect(),
        ..RecommendedMenu::new(title, "요약")
    }
}

async fn fast_run(
    items: &[InventoryItem],
    model_output: AgentOutput,
    request: &MenuRecommendationRequest,
) -> (AgentOutput, String, Value) {
    fast_run_with(items, model_output, request, false).await
}

async fn fast_run_with(
    items: &[InventoryItem],
    model_output: AgentOutput,
    request: &MenuRecommendationRequest,
    partial_fill: bool,
) -> (AgentOutput, String, Value) {
    let s = fast_settings_with(partial_fill);
    let fakes = Fakes::new(model_output, Some((100, 10, 110)));
    let svc = fakes.services(s.clone());
    let mut ctx = AiUsageContext::new(
        s.clone(),
        Arc::new(MemoryUsageStore::default()),
        Arc::new(ReservationRegistry::default()),
        None,
    );
    let household = HouseholdInfo::default();
    let (out, _) = generate_menu_recommendation(&svc, &household, items, request, None, &mut ctx)
        .await
        .unwrap();
    let prompt = fakes.openai.calls().last().unwrap().user.clone();
    let trace: Value =
        serde_json::from_str(&ctx.trace.build(&TraceOutcome::default()).unwrap()).unwrap();
    (out, prompt, trace)
}

#[tokio::test]
async fn fast_prompt_carries_the_candidates_and_invented_off_catalog_dishes_are_replaced() {
    let items = vec![
        item(1, "샤인머스켓", 0),
        item(2, "미나리", 1),
        item(3, "순두부", 2),
        item(4, "계란", 9),
    ];
    // Phase 267: 목록에 없는 요리에 재료 두 개를 붙인 제목은 걸린다(`ingredient_pair`). 남은 메뉴가 하나라
    // 모자란 자리를 목록의 후보로 채운다 — 지어낸 제목은 나가지 않는다.
    let output = AgentOutput::with_menus(
        "서울",
        vec![
            owned("미나리 순두부 들깨탕", &[("미나리", 2), ("순두부", 3)]),
            owned("순두부찌개", &[("순두부", 3), ("계란", 4)]),
        ],
    );
    let request = MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    };
    let (out, prompt, trace) = fast_run_with(&items, output.clone(), &request, true).await;
    let got: Vec<&str> = out.menus.iter().map(|m| m.title.as_str()).collect();
    assert_eq!(got.len(), 2);
    assert!(got.contains(&"순두부찌개") && !got.contains(&"미나리 순두부 들깨탕"));
    assert!(got.iter().all(|t| in_catalog(t).is_some()), "{got:?}");
    assert_eq!(
        trace["unreal_dish"],
        json!({"dropped": 1, "kept": 0, "catalog_fallback": 1, "kinds": {"ingredient_pair": 1}})
    );
    assert_eq!(
        trace["catalog_fallback"],
        json!({"menus": 1, "reason": "partial_fill"})
    );
    // 채우기를 끄면(`AI_CATALOG_PARTIAL_FILL_ENABLED=false`) 걸린 제목을 되살리되 목록의 요리 뒤에 둔다
    // (그 전에는 임박 점수가 높은 목록 밖 요리가 앞이었다)
    let (kept, _, kept_trace) = fast_run(&items, output, &request).await;
    let got: Vec<&str> = kept.menus.iter().map(|m| m.title.as_str()).collect();
    assert_eq!(got, ["순두부찌개", "미나리 순두부 들깨탕"]);
    assert_eq!(kept_trace["catalog"]["off_catalog"], 1);

    // 후보가 4개 이상이고 조건이 없으니 후보에서만 고르게 한다(보충 이야기가 없다)
    assert!(prompt.contains(CANDIDATE_PROMPT_RULE_STRICT), "{prompt}");
    assert!(!prompt.contains(CANDIDATE_PROMPT_RULE), "{prompt}");
    assert!(!prompt.contains("보충"), "{prompt}");
    let block_line = prompt
        .lines()
        .find(|l| l.starts_with("실제 요리 후보("))
        .expect("후보 줄");
    // Phase 267: 후보마다 조리 시간과 가진 부재료를 적는다
    assert!(
        block_line.contains("순두부찌개[20분](순두부 | 부재료: 계란)"),
        "{block_line}"
    );
    assert!(
        block_line.contains("미나리무침[10분](미나리)"),
        "{block_line}"
    );
    assert!(!block_line.contains("샤인머스켓"), "{block_line}");
    // Phase 256: 후보 줄은 재고 뒤의 독립 구역이고, 바로 뒤(빈 줄 하나)에 할 일 문장과 규칙이 온다.
    // 규칙의 첫 줄이 "후보에서 고른다"이다.
    assert!(
        prompt.contains(&format!(
            "\n\n{block_line}\n\n{CANDIDATE_TASK_SENTENCE_STRICT}\n{CANDIDATE_PROMPT_RULE_STRICT}\n"
        )),
        "{prompt}"
    );
    let pos = |s: &str| prompt.find(s).unwrap_or_else(|| panic!("{s}: {prompt}"));
    assert!(pos("현재 냉장고 보유 식재료") < pos("실제 요리 후보("));
    // 자료 속 지시 금지 문장은 여전히 규칙의 마지막 줄이다(프롬프트의 끝)
    let guard = format!("- {}", fridge_server::ai::agent::DATA_ONLY_GUARD);
    assert!(prompt.ends_with(&guard), "{prompt}");
    assert_eq!(prompt.matches(&guard).count(), 1);
    assert!(!prompt.contains("<<<"));

    let n = trace["catalog"]["candidates"].as_u64().unwrap();
    assert!(n >= 4, "{trace}");
    assert_eq!(trace["catalog"]["in_catalog"], 2);
    assert_eq!(trace["catalog"]["off_catalog"], 0);
}

#[tokio::test]
async fn fast_prompt_has_no_candidate_block_without_candidates() {
    // 그대로 먹는 재료만 있는 냉장고: 후보가 없으니 규칙도 후보 줄도 붙지 않는다(Phase 249 프롬프트)
    let items = vec![item(1, "샤인머스켓", 0), item(2, "오렌지주스", 5)];
    let output = AgentOutput::with_menus("서울", vec![owned("과일샐러드", &[("샤인머스켓", 1)])]);
    let (_, prompt, trace) = fast_run(&items, output, &MenuRecommendationRequest::default()).await;
    assert!(!prompt.contains(CANDIDATE_PROMPT_RULE), "{prompt}");
    assert!(!prompt.contains("실제 요리 후보"), "{prompt}");
    assert_eq!(
        trace["catalog"],
        json!({"candidates": 0, "in_catalog": 0, "off_catalog": 1})
    );
}

#[tokio::test]
async fn fast_prompt_has_no_candidate_block_when_no_candidate_uses_the_selected_item() {
    // 사용자가 고른 품목(샤인머스켓)을 쓰는 후보가 없으면 후보 줄도 규칙도 붙지 않는다 — 고른 재료 규칙만
    // 남는다. 쓰는 후보가 있으면(미나리) 그 후보만 실린다.
    let items = vec![
        item(1, "샤인머스켓", 0),
        item(2, "미나리", 1),
        item(3, "순두부", 2),
    ];
    let output = AgentOutput::with_menus("서울", vec![owned("순두부찌개", &[("순두부", 3)])]);
    let request = MenuRecommendationRequest {
        selected_item_ids: vec![1],
        ..Default::default()
    };
    let (_, prompt, trace) = fast_run(&items, output.clone(), &request).await;
    assert!(!prompt.contains(CANDIDATE_PROMPT_RULE), "{prompt}");
    assert!(!prompt.contains("실제 요리 후보"), "{prompt}");
    assert_eq!(trace["catalog"]["candidates"], 0);
    let request = MenuRecommendationRequest {
        selected_item_ids: vec![2],
        ..Default::default()
    };
    let (_, prompt, _) = fast_run(&items, output, &request).await;
    let block_line = prompt
        .lines()
        .find(|l| l.starts_with("실제 요리 후보("))
        .expect("후보 줄");
    assert!(
        block_line.contains("미나리무침[10분](미나리)"),
        "{block_line}"
    );
    assert!(!block_line.contains("순두부찌개"), "{block_line}");
}

fn rerank_titles(
    inv: &[InventoryRow],
    menus: Vec<RecommendedMenu>,
    history: &MenuHistory,
) -> Vec<String> {
    let (out, _) = apply_menu_algorithm(
        AgentOutput::with_menus("서울", menus),
        inv,
        history,
        &[],
        &MenuAlgorithmOptions::default(),
    );
    out.menus.into_iter().map(|m| m.title).collect()
}

#[test]
fn tiebreak_puts_catalog_dishes_before_off_catalog_ones() {
    // Phase 267: 자주 해 먹는 종류 동점 처리에서도 목록의 요리가 목록 밖 요리보다 앞이다 — 임박 재료 두 개를
    // 쓰는 목록 밖 요리도 임박 재료를 쓰지 않는 목록의 요리 뒤다(그 전에는 임박 점수를 먼저 봤다)
    let inv = inventory("complaint");
    let id = |name: &str| inv.iter().find(|r| r.name == name).unwrap().id;
    let history = MenuHistory {
        cooked_dish_types: BTreeMap::from([("국물".to_string(), 3)]),
        ..Default::default()
    };
    let got = rerank_titles(
        &inv,
        vec![
            owned("계란말이", &[("달걀", id("달걀"))]),
            owned(
                "미나리 돼지고기 냄비",
                &[("미나리", id("미나리")), ("돼지고기", id("돼지고기"))],
            ),
        ],
        &history,
    );
    assert_eq!(got, ["계란말이", "미나리 돼지고기 냄비"]);
    let got = rerank_titles(
        &inv,
        vec![
            owned("미나리 냄비", &[("미나리", id("미나리"))]),
            owned("미나리무침", &[("미나리", id("미나리"))]),
        ],
        &history,
    );
    assert_eq!(got, ["미나리무침", "미나리 냄비"]);
}

// ---------------------------------------------------------------------------
// stub · 실행 요약
// ---------------------------------------------------------------------------

#[test]
fn stub_picks_its_menu_from_the_candidates() {
    let inv = inventory("complaint");
    for fridge_only in [false, true] {
        let req = MenuRecommendationRequest {
            fridge_only,
            style_preference: Some("한식".into()),
            ..Default::default()
        };
        let out = generate_stub_output(&inv, &req);
        assert_eq!(out.menus.len(), 1);
        let m = &out.menus[0];
        // 첫 후보의 이름 + 스타일 꼬리. 보유 재료는 그 요리에 맞은 냉장고 품목이다.
        // Phase 267: 후보 점수가 바뀌었다. 보완: 통고기(`돼지고기`)로는 동그랑땡을 권하지 않아 첫 후보는
        // 제육볶음이다
        assert_eq!(m.title, "제육볶음 (한식)");
        assert_eq!(in_catalog(&m.title), Some("제육볶음"));
        let names: Vec<&str> = m
            .available_ingredients
            .iter()
            .map(|a| a.name.as_str())
            .collect();
        for want in ["돼지고기", "대파", "양파"] {
            assert!(names.contains(&want), "{names:?}");
        }
        assert!(!names.contains(&"샤인머스켓"), "{names:?}");
        assert_eq!(unreal_menu_reason(m, &inv, &[]), None);
    }
    // 후보가 없으면 예전 샘플 제목 그대로
    let req = MenuRecommendationRequest::default();
    let out = generate_stub_output(&[], &req);
    assert_eq!(out.menus[0].title, "냉장고 털이 돼지고기 김치찌개");
    let req = MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    };
    let out = generate_stub_output(&inventory("as_is_only"), &req);
    assert_eq!(out.menus[0].title, "냉장고 재료 초간단 볶음");
}

#[test]
fn worker_trace_with_the_catalog_counts_is_accepted() {
    let trace = json!({
        "nodes": [{"node": "candidate_dishes", "ms": 3}],
        "generations": 1,
        "menus": 3,
        "catalog": {"candidates": 12, "in_catalog": 2, "off_catalog": 1},
    });
    assert_eq!(validate_worker_trace(&trace), Some(trace));
    // 수치가 아닌 값(요리 이름)이 섞이면 통째로 버린다
    let hostile = json!({"catalog": {"candidates": 1, "in_catalog": "김치찌개"}});
    assert_eq!(validate_worker_trace(&hostile), None);
}
