//! Phase 257 — 후보 가운데 하나를 고르는 칸(`catalog_title`)과 모델에게 묻지 않는 칸.
//!
//! - A: 프롬프트에 보인 후보가 3개 이상이면 요청마다 만드는 응답 형식의 메뉴 맨 앞에 필수 칸
//!   `catalog_title`(enum: 보인 후보 제목 + `후보에 없음`)을 넣는다. 검증 전에 그 값을 제목에 반영하고 비운다.
//! - B: 서버가 덮어쓰는 칸(`used_expiring_items`, `resolved_region`, `fridge_only`, `selected_item_ids`,
//!   `selected_item_names`)은 응답 형식에서 뺀다. 값은 전과 같이 받고(옛 워커) 서버가 요청 값으로 확정한다.
//! - D: 실행 요약 `catalog.picked`·`catalog.not_in_list`(수만).
//!
//! 표는 `tests/fixtures/phase257_cases.json` 하나를 워커 테스트
//! (`legacy/fastapi-server/tests/test_phase257_worker.py`)와 같이 읽는다. 한쪽만 고치면 그쪽 테스트가 깨진다.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use serde_json::{Value, json};

use ai_support::*;
use fridge_server::ai::agent::*;
use fridge_server::ai::dish_catalog::{
    CANDIDATE_BLOCK_HEAD, CANDIDATE_PROMPT_RULE, CANDIDATE_PROMPT_RULE_STRICT, CATALOG_CHOICE_MIN,
    CATALOG_CHOICE_PROMPT_RULE, CATALOG_CHOICE_PROMPT_RULE_STRICT, CATALOG_NOT_IN_LIST,
    CATALOG_TITLE_DESCRIPTION, CATALOG_TITLE_FIELD, DISH_CANDIDATE_LIMIT, DishCandidate,
    apply_catalog_choice, candidates_only, catalog_choice_titles, in_catalog,
    prompt_candidate_titles,
};
use fridge_server::ai::llm::{
    CatalogSchemas, GEMINI_PROPERTY_ORDERING, GeminiApi, GeminiOutcome, GeminiRequest,
    GeminiResult, HttpOpenAi, LlmError, MENU_OUTPUT_GEMINI_SCHEMA, MENU_OUTPUT_PYDANTIC_SCHEMA,
    OPENAI_RESPONSE_FORMAT, gemini_response_schema_for, inject_catalog_title,
    openai_response_format_for,
};
use fridge_server::ai::quota::{AiUsageContext, MemoryUsageStore, ReservationRegistry};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::ai::trace::{TraceOutcome, validate_worker_trace};
use fridge_server::config::Settings;

fn fixture() -> Value {
    serde_json::from_str(include_str!("fixtures/phase257_cases.json")).unwrap()
}

fn phase256() -> Value {
    serde_json::from_str(include_str!("fixtures/phase256_cases.json")).unwrap()
}

fn strs(v: &Value) -> Vec<String> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|s| s.as_str().unwrap().to_string())
        .collect()
}

fn refs(v: &[String]) -> Vec<&str> {
    v.iter().map(String::as_str).collect()
}

fn candidates(v: &Value) -> Vec<DishCandidate> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|c| DishCandidate {
            title: c["title"].as_str().unwrap().into(),
            dish_type: c["type"].as_str().unwrap().into(),
            minutes: c["minutes"].as_i64().unwrap(),
            main: strs(&c["main"]),
            // Phase 267: 가진 부재료의 목록 이름(없는 표는 빈 목록)
            optional: c["optional"]
                .as_array()
                .map(|_| strs(&c["optional"]))
                .unwrap_or_default(),
            owned_main: strs(&c["owned_main"]),
            owned_optional: strs(&c["owned_optional"]),
            missing: strs(&c["missing"]),
            uses_selected: c["uses_selected"].as_u64().unwrap() as usize,
            score: c["score"].as_i64().unwrap(),
        })
        .collect()
}

/// `phase256_cases.json` 의 `fast_prompts` 한 건(같은 이름).
fn fast_case(name: &str) -> Value {
    phase256()["fast_prompts"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["name"] == name)
        .unwrap_or_else(|| panic!("fast prompt {name}"))
        .clone()
}

fn request(v: &Value) -> MenuRecommendationRequest {
    MenuRecommendationRequest {
        servings: v["servings"].as_i64().unwrap(),
        max_cook_minutes: v["max_cook_minutes"].as_i64(),
        style_preference: v["style_preference"].as_str().map(String::from),
        exclude_ingredients: strs(&v["exclude_ingredients"]),
        prioritize_expiring: v["prioritize_expiring"].as_bool().unwrap(),
        selected_item_ids: v["selected_item_ids"]
            .as_array()
            .unwrap()
            .iter()
            .map(|i| i.as_i64().unwrap())
            .collect(),
        fridge_only: v["fridge_only"].as_bool().unwrap(),
        ..Default::default()
    }
}

fn schema_case(name: &str) -> Value {
    fixture()["schemas"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["name"] == name)
        .unwrap_or_else(|| panic!("schema case {name}"))
        .clone()
}

/// 불만이 나온 냉장고(Phase 256 점검)의 후보 12개.
fn complaint_titles() -> Vec<String> {
    strs(&schema_case("complaint_fridge_12_candidates")["titles"])
}

// ---------------------------------------------------------------------------
// 문장·상수 (워커와 글자 하나까지 같다)
// ---------------------------------------------------------------------------

#[test]
fn constants_match_the_shared_fixture() {
    let c = &fixture()["constants"];
    assert_eq!(c["field"], CATALOG_TITLE_FIELD);
    assert_eq!(c["not_in_list"], CATALOG_NOT_IN_LIST);
    assert_eq!(c["choice_min"], CATALOG_CHOICE_MIN);
    assert_eq!(c["description"], CATALOG_TITLE_DESCRIPTION);
    assert_eq!(c["prompt_rule"], CATALOG_CHOICE_PROMPT_RULE);
    assert_eq!(
        CATALOG_CHOICE_PROMPT_RULE,
        "- 각 메뉴의 catalog_title에는 고른 후보의 이름을 그대로 넣고, 후보 밖에서 보충한 메뉴만 \"후보에 없음\"으로 둡니다."
    );
    // 검색 질의를 후보 이름으로 만드는 기준과 같은 수
    assert_eq!(CATALOG_CHOICE_MIN, RESEARCH_CANDIDATE_MIN);
}

// ---------------------------------------------------------------------------
// A. 후보 제목 — 프롬프트에 보인 것만, 3개 이상일 때만
// ---------------------------------------------------------------------------

#[test]
fn choice_titles_are_the_candidates_shown_in_the_prompt() {
    let cases = fixture()["choice_titles"].as_array().unwrap().clone();
    assert!(cases.len() >= 33, "{}", cases.len());
    let (mut with_field, mut truncated) = (0, 0);
    for c in &cases {
        let name = c["name"].as_str().unwrap();
        let cands = match c.get("candidates") {
            Some(list) => candidates(list),
            None => candidates(&fast_case(name)["candidates"]),
        };
        let shown = prompt_candidate_titles(&cands);
        let choice = catalog_choice_titles(&cands);
        assert_eq!(shown, refs(&strs(&c["shown"])), "{name}");
        assert_eq!(choice, refs(&strs(&c["choice"])), "{name}");
        // 보인 후보 = 후보 줄에 적힌 이름(순서 그대로)
        let block = fridge_server::ai::dish_catalog::candidates_block(&cands);
        let mut at = 0;
        for title in &shown {
            let found = block[at..]
                // Phase 267: 후보는 `제목[20분](…)` 꼴이다
                .find(&format!("{title}["))
                .unwrap_or_else(|| panic!("{name}: {title} not in {block}"));
            at += found;
        }
        if shown.len() < cands.len() {
            truncated += 1;
            // (`두부찌개` 는 `순두부찌개` 안에도 있으므로 조각의 머리로 찾는다)
            assert!(
                !block.contains(&format!(", {}[", cands[shown.len()].title)),
                "{name}"
            );
        }
        if shown.len() >= CATALOG_CHOICE_MIN {
            with_field += 1;
            assert_eq!(choice, shown, "{name}");
        } else {
            assert!(choice.is_empty(), "{name}");
        }
        // 실제 후보 고르기로 만든 경우(점검 냉장고)와 표에 직접 적은 후보는 모두 실제 요리 목록의 제목이다
        // (사용자 글·냉장고 품목 이름이 아니다). Phase 256 표의 나머지는 규칙 조합용으로 지은 이름이다.
        for title in &choice {
            if name.starts_with("audit_") || c.get("candidates").is_some() {
                assert!(in_catalog(title).is_some(), "{name}: {title}");
            }
            assert_ne!(*title, CATALOG_NOT_IN_LIST);
        }
    }
    assert!(with_field >= 11, "{with_field}");
    assert!(truncated >= 1, "후보 줄이 잘리는 경우가 표에 있어야 한다");
}

#[test]
fn prompt_rule_appears_only_with_the_field() {
    let cases = fixture()["fast_prompts"].as_array().unwrap().clone();
    assert!(cases.len() >= 30);
    let mut with_rule = 0;
    for c in &cases {
        let name = c["name"].as_str().unwrap();
        let src = fast_case(name);
        let req = request(&src["request"]);
        let selected = src["selected"].as_array().unwrap().clone();
        let other = src["other"].as_array().unwrap().clone();
        let cands = candidates(&src["candidates"]);
        let other_names = strs(&src["other_names"]);
        let choice = !catalog_choice_titles(&cands).is_empty();
        assert_eq!(choice, c["catalog_choice"].as_bool().unwrap(), "{name}");
        let build = |catalog_choice: bool| {
            fast_user_prompt(&FastPromptInput {
                request: &req,
                selected: &selected,
                other: &other,
                recipe_research: src["recipe_research"].as_str(),
                candidates: &cands,
                context_rules: src["context_rules"].as_str().unwrap(),
                research_from_candidates: src["research_from_candidates"].as_bool().unwrap(),
                catalog_choice,
                // Phase 267: 후보에 쓰이지 않아 이름만 적는 품목
                other_names: &other_names,
            })
        };
        let prompt = build(choice);
        assert_eq!(prompt, c["prompt"].as_str().unwrap(), "{name}");
        let lines: Vec<&str> = prompt.lines().collect();
        // Phase 267: 조건 없이 후보가 4개 이상이면 보충 이야기가 없는 규칙 줄을 쓴다(`후보에 없음` 이 없다)
        let strict = candidates_only(
            &cands,
            req.style_preference.as_deref(),
            !req.exclude_ingredients.is_empty(),
            req.max_cook_minutes,
            !selected.is_empty(),
        );
        let (rule, other_rule, candidate_rule) = if strict {
            (
                CATALOG_CHOICE_PROMPT_RULE_STRICT,
                CATALOG_CHOICE_PROMPT_RULE,
                CANDIDATE_PROMPT_RULE_STRICT,
            )
        } else {
            (
                CATALOG_CHOICE_PROMPT_RULE,
                CATALOG_CHOICE_PROMPT_RULE_STRICT,
                CANDIDATE_PROMPT_RULE,
            )
        };
        assert!(!lines.contains(&other_rule), "{name}");
        let count = lines.iter().filter(|l| **l == rule).count();
        if choice {
            with_rule += 1;
            assert_eq!(count, 1, "{name}");
            assert_eq!(prompt.contains(CATALOG_NOT_IN_LIST), !strict, "{name}");
            // 후보 규칙 바로 다음 줄
            let at = lines.iter().position(|l| *l == candidate_rule).unwrap();
            assert_eq!(lines[at + 1], rule, "{name}");
            // 자료 속 지시 금지 문장은 여전히 마지막 줄
            assert!(prompt.ends_with(&format!("- {DATA_ONLY_GUARD}")), "{name}");
            // 칸이 없는 프롬프트와는 그 한 줄만 다르다
            let without: Vec<String> = build(false).lines().map(String::from).collect();
            let mut expected = without.clone();
            expected.insert(at + 1, rule.into());
            assert_eq!(lines, refs(&expected), "{name}");
        } else {
            assert_eq!(count, 0, "{name}");
            assert!(!prompt.contains(CATALOG_TITLE_FIELD), "{name}");
            // 칸이 없으면 Phase 256 프롬프트 그대로
            assert_eq!(prompt, src["expected"].as_str().unwrap(), "{name}");
            // 후보 구역이 없으면 켜도 넣지 않는다(가리킬 후보가 없다)
            if cands.is_empty() {
                assert_eq!(build(true), prompt, "{name}");
            }
        }
    }
    assert!(with_rule >= 11, "{with_rule}");
}

#[test]
fn rules_without_candidates_never_carry_the_choice_line() {
    let rules = phase23_prompt_rules(&PromptRuleOptions {
        catalog_choice: true,
        ..Default::default()
    });
    assert!(!rules.contains(CATALOG_TITLE_FIELD), "{rules}");
    let rules = phase23_prompt_rules(&PromptRuleOptions {
        has_candidates: true,
        catalog_choice: true,
        ..Default::default()
    });
    assert_eq!(rules.lines().nth(1), Some(CATALOG_CHOICE_PROMPT_RULE));
}

// ---------------------------------------------------------------------------
// A. 요청마다 만드는 응답 형식
// ---------------------------------------------------------------------------

/// OpenAI strict 형식의 규칙: 모든 객체가 `additionalProperties: false` 이고 `required` 가 모든 칸을 든다.
fn assert_strict(node: &Value, path: &str, objects: &mut usize) {
    match node {
        Value::Object(map) => {
            if let Some(Value::Object(props)) = map.get("properties") {
                *objects += 1;
                assert_eq!(
                    map.get("additionalProperties"),
                    Some(&json!(false)),
                    "{path}"
                );
                let keys: Vec<&str> = props.keys().map(String::as_str).collect();
                let required: Vec<&str> = map["required"]
                    .as_array()
                    .unwrap_or_else(|| panic!("{path}: required"))
                    .iter()
                    .map(|k| k.as_str().unwrap())
                    .collect();
                assert_eq!(required, keys, "{path}: 모든 칸이 필수(칸 순서 그대로)");
            }
            for (k, v) in map {
                assert_strict(v, &format!("{path}/{k}"), objects);
            }
        }
        Value::Array(list) => {
            for (i, v) in list.iter().enumerate() {
                assert_strict(v, &format!("{path}/{i}"), objects);
            }
        }
        _ => {}
    }
}

fn keywords(node: &Value, out: &mut Vec<String>, under_properties: bool) {
    match node {
        Value::Object(map) => {
            for (k, v) in map {
                if !under_properties && !out.contains(k) {
                    out.push(k.clone());
                }
                // `properties`·`$defs` 바로 아래의 키는 칸 이름이다
                keywords(v, out, k == "properties" || k == "$defs");
            }
        }
        Value::Array(list) => list.iter().for_each(|v| keywords(v, out, false)),
        _ => {}
    }
}

#[test]
fn openai_schema_with_twelve_candidates_is_a_valid_strict_schema() {
    let case = schema_case("complaint_fridge_12_candidates");
    let titles = complaint_titles();
    assert_eq!(titles.len(), 12);
    assert_eq!(titles.len(), DISH_CANDIDATE_LIMIT);
    let format = openai_response_format_for(&refs(&titles));
    // 워커가 만든 것과 글자 하나까지 같다(키 순서 포함)
    assert_eq!(
        serde_json::to_string(&format).unwrap(),
        serde_json::to_string(&case["openai"]).unwrap()
    );
    assert_eq!(format["type"], "json_schema");
    assert_eq!(format["json_schema"]["strict"], true);
    assert_eq!(
        format["json_schema"]["name"],
        "MenuRecommendationAgentOutput"
    );
    let schema = &format["json_schema"]["schema"];
    let mut objects = 0;
    assert_strict(schema, "", &mut objects);
    // Phase 263: 가격 후보 객체가 형식에서 빠졌다
    assert_eq!(objects, 4, "최상위 + 메뉴 + 보유 재료 + 부족 재료");
    let menu = &schema["$defs"]["RecommendedMenu"];
    let props = menu["properties"].as_object().unwrap();
    // 맨 앞 칸, `title` 보다 먼저
    assert_eq!(
        props.keys().next().map(String::as_str),
        Some(CATALOG_TITLE_FIELD)
    );
    assert_eq!(props.keys().nth(1).map(String::as_str), Some("title"));
    assert_eq!(menu["required"][0], CATALOG_TITLE_FIELD);
    let field = &props[CATALOG_TITLE_FIELD];
    let mut expected = titles.clone();
    expected.push(CATALOG_NOT_IN_LIST.into());
    assert_eq!(strs(&field["enum"]), expected);
    assert_eq!(field["type"], "string");
    assert_eq!(field["description"], CATALOG_TITLE_DESCRIPTION);
    assert_eq!(
        field.as_object().unwrap().len(),
        4,
        "description·enum·title·type 뿐"
    );
    // 고정 형식이 이미 쓰는 키워드만 쓴다(strict 가 받지 않는 키워드를 새로 넣지 않는다)
    let (mut fixed, mut injected) = (Vec::new(), Vec::new());
    keywords(&OPENAI_RESPONSE_FORMAT, &mut fixed, false);
    keywords(&format, &mut injected, false);
    injected.sort();
    fixed.sort();
    assert_eq!(injected, fixed);
    // 고정 형식과는 그 칸 하나만 다르다
    let mut stripped = format.clone();
    let m = stripped
        .pointer_mut("/json_schema/schema/$defs/RecommendedMenu")
        .unwrap();
    m["properties"]
        .as_object_mut()
        .unwrap()
        .shift_remove(CATALOG_TITLE_FIELD);
    m["required"].as_array_mut().unwrap().remove(0);
    assert_eq!(
        serde_json::to_string(&stripped).unwrap(),
        serde_json::to_string(&*OPENAI_RESPONSE_FORMAT).unwrap()
    );
    // 요청 본문에 그대로 실린다
    let body = HttpOpenAi::build_body_with(
        &Settings::default(),
        "gpt-5.6-luna",
        "SYS",
        "USER",
        Some(&format),
    );
    assert_eq!(body["response_format"], format);
    let fixed_body = HttpOpenAi::build_body(&Settings::default(), "gpt-5.6-luna", "SYS", "USER");
    assert_eq!(fixed_body["response_format"], *OPENAI_RESPONSE_FORMAT);
}

#[test]
fn gemini_schema_with_twelve_candidates_carries_the_same_choice() {
    let case = schema_case("complaint_fridge_12_candidates");
    let titles = complaint_titles();
    let schema = gemini_response_schema_for(&refs(&titles));
    assert_eq!(
        serde_json::to_string(&schema).unwrap(),
        serde_json::to_string(&case["gemini"]).unwrap()
    );
    let menu = &schema["properties"]["menus"]["items"];
    let props = menu["properties"].as_object().unwrap();
    assert_eq!(
        props.keys().next().map(String::as_str),
        Some(CATALOG_TITLE_FIELD)
    );
    let mut expected = titles.clone();
    expected.push(CATALOG_NOT_IN_LIST.into());
    assert_eq!(
        props[CATALOG_TITLE_FIELD],
        json!({
            "description": CATALOG_TITLE_DESCRIPTION,
            "enum": expected,
            "type": "STRING",
        })
    );
    assert_eq!(
        strs(&menu["required"]),
        vec![CATALOG_TITLE_FIELD, "title", "summary"]
    );
    // Gemini 형식의 말만 쓴다
    let dumped = schema.to_string();
    for banned in [
        "$ref",
        "$defs",
        "additionalProperties",
        "\"title\":\"",
        "anyOf",
    ] {
        assert!(!dumped.contains(banned), "{banned}");
    }
    // Phase 257: 메뉴 하나의 칸 순서(`propertyOrdering`)를 적는다 — 고르는 칸이 맨 앞, 나머지는 고정 형식의
    // 순서 그대로. 요청별 형식의 메뉴에만 있다(고정 형식·다른 객체·OpenAI 형식에는 없다).
    let static_menu = &MENU_OUTPUT_GEMINI_SCHEMA["properties"]["menus"]["items"];
    let mut order = vec![CATALOG_TITLE_FIELD.to_string()];
    order.extend(
        static_menu["properties"]
            .as_object()
            .unwrap()
            .keys()
            .cloned(),
    );
    assert_eq!(strs(&menu[GEMINI_PROPERTY_ORDERING]), order);
    assert_eq!(order, props.keys().cloned().collect::<Vec<_>>());
    assert_eq!(dumped.matches(GEMINI_PROPERTY_ORDERING).count(), 1);
    assert!(
        !MENU_OUTPUT_GEMINI_SCHEMA
            .to_string()
            .contains(GEMINI_PROPERTY_ORDERING)
    );
    assert!(
        !gemini_response_schema_for(&[])
            .to_string()
            .contains(GEMINI_PROPERTY_ORDERING)
    );
    assert!(
        !openai_response_format_for(&refs(&titles))
            .to_string()
            .contains(GEMINI_PROPERTY_ORDERING)
    );
    // 고정 형식과는 그 칸(과 칸 순서) 하나만 다르다
    let mut stripped = schema.clone();
    let m = stripped.pointer_mut("/properties/menus/items").unwrap();
    m.as_object_mut()
        .unwrap()
        .shift_remove(GEMINI_PROPERTY_ORDERING);
    m["properties"]
        .as_object_mut()
        .unwrap()
        .shift_remove(CATALOG_TITLE_FIELD);
    m["required"].as_array_mut().unwrap().remove(0);
    assert_eq!(stripped, *MENU_OUTPUT_GEMINI_SCHEMA);
}

#[test]
fn schemas_match_the_fixture_for_three_and_for_no_candidates() {
    let three = schema_case("three_candidates");
    let titles = strs(&three["titles"]);
    assert_eq!(titles.len(), 3);
    assert_eq!(openai_response_format_for(&refs(&titles)), three["openai"]);
    assert_eq!(gemini_response_schema_for(&refs(&titles)), three["gemini"]);
    // 후보가 없으면(3개 미만) 형식은 고정 형식 그대로다
    let none = schema_case("no_field");
    assert!(none["titles"].as_array().unwrap().is_empty());
    assert_eq!(openai_response_format_for(&[]), *OPENAI_RESPONSE_FORMAT);
    assert_eq!(gemini_response_schema_for(&[]), *MENU_OUTPUT_GEMINI_SCHEMA);
    assert_eq!(none["openai"], *OPENAI_RESPONSE_FORMAT);
    assert_eq!(none["gemini"], *MENU_OUTPUT_GEMINI_SCHEMA);
    assert_eq!(
        serde_json::to_string(&none["openai"]).unwrap(),
        serde_json::to_string(&*OPENAI_RESPONSE_FORMAT).unwrap()
    );
    assert!(CatalogSchemas::for_titles(&[]).is_none());
    assert!(
        !OPENAI_RESPONSE_FORMAT
            .to_string()
            .contains(CATALOG_TITLE_FIELD)
    );
    assert!(
        !MENU_OUTPUT_GEMINI_SCHEMA
            .to_string()
            .contains(CATALOG_TITLE_FIELD)
    );
    // 후보 2개: 칸을 넣지 않는다
    let two: Vec<DishCandidate> =
        candidates(&fast_case("research_header_2_candidates_plain")["candidates"]);
    assert_eq!(prompt_candidate_titles(&two).len(), 2);
    assert!(CatalogSchemas::for_titles(&catalog_choice_titles(&two)).is_none());
    // 같은 칸을 두 번 넣어도 하나다
    let mut twice = MENU_OUTPUT_PYDANTIC_SCHEMA.clone();
    inject_catalog_title(&mut twice, &refs(&titles));
    let once = twice.clone();
    inject_catalog_title(&mut twice, &refs(&titles));
    assert_eq!(twice, once);
}

// ---------------------------------------------------------------------------
// B. 모델에게 묻지 않는 칸
// ---------------------------------------------------------------------------

#[test]
fn server_owned_fields_are_not_in_the_llm_schemas() {
    let removed = &fixture()["removed_from_llm_schema"];
    let (top, menu) = (strs(&removed["top"]), strs(&removed["menu"]));
    assert_eq!(top.len(), 4);
    assert_eq!(menu, vec!["used_expiring_items"]);
    let openai = &OPENAI_RESPONSE_FORMAT["json_schema"]["schema"];
    let pydantic = &*MENU_OUTPUT_PYDANTIC_SCHEMA;
    let gemini = &*MENU_OUTPUT_GEMINI_SCHEMA;
    for (label, text) in [
        ("openai", OPENAI_RESPONSE_FORMAT.to_string()),
        ("pydantic", pydantic.to_string()),
        ("gemini", gemini.to_string()),
    ] {
        for name in top.iter().chain(menu.iter()) {
            assert!(!text.contains(&format!("\"{name}\"")), "{label}: {name}");
        }
        // 서버가 계산해 붙이는 칸도 전과 같이 없다
        for name in ["expiring_used_count", "reason_line", "dish_type"] {
            assert!(!text.contains(name), "{label}: {name}");
        }
    }
    // 남은 최상위 칸
    for schema in [openai, pydantic, gemini] {
        let keys: Vec<&str> = schema["properties"]
            .as_object()
            .unwrap()
            .keys()
            .map(String::as_str)
            .collect();
        assert_eq!(keys, vec!["fallback_notice", "menus"]);
    }
    assert_eq!(openai["required"], json!(["fallback_notice", "menus"]));
    // 설명은 내부 문서가 아니라 한 줄
    let description = fixture()["schema_description"]
        .as_str()
        .unwrap()
        .to_string();
    assert!(!description.contains('\n') && description.chars().count() < 60);
    for schema in [openai, pydantic, gemini] {
        assert_eq!(schema["description"], description);
    }
    for word in ["Phase", "verify_and_match", "result_json", "DeepAgents"] {
        assert!(!OPENAI_RESPONSE_FORMAT.to_string().contains(word), "{word}");
        assert!(!gemini.to_string().contains(word), "{word}");
    }
    let mut objects = 0;
    assert_strict(openai, "", &mut objects);
    assert_eq!(objects, 4);
    // Phase 263: 가격 칸은 어느 형식에도 없다(모델에게 묻지 않는다)
    for gone in [
        "nearby_mart_options",
        "online_shopping_options",
        "estimated_missing_cost",
        "PriceOption",
        "price_krw",
    ] {
        for schema in [openai, pydantic, gemini] {
            assert!(!schema.to_string().contains(gone), "{gone}");
        }
    }
}

#[test]
fn parsing_still_accepts_the_removed_fields_and_never_stores_the_choice() {
    // 옛 워커·옛 기록·형식을 지키지 않은 모델이 보내도 읽는다
    let old = json!({
        "resolved_region": "부산",
        "fridge_only": true,
        "selected_item_ids": [3, 4],
        "selected_item_names": ["두부", "계란"],
        "fallback_notice": null,
        "menus": [{
            "catalog_title": " 두부김치 ",
            "title": "두부 김치",
            "summary": "요약",
            "used_expiring_items": ["두부"],
        }],
    });
    let parsed = AgentOutput::from_value(&old).unwrap();
    assert_eq!(parsed.resolved_region, "부산");
    assert!(parsed.fridge_only);
    assert_eq!(parsed.selected_item_ids, vec![3, 4]);
    assert_eq!(parsed.selected_item_names, vec!["두부", "계란"]);
    assert_eq!(parsed.menus[0].used_expiring_items, vec!["두부"]);
    assert_eq!(parsed.menus[0].catalog_title.as_deref(), Some("두부김치"));
    // 새 형식의 답(그 칸들이 없음)도 읽는다
    let new = json!({"fallback_notice": null, "menus": [{"title": "두부김치", "summary": "요약"}]});
    let parsed_new = AgentOutput::from_value(&new).unwrap();
    assert_eq!(parsed_new.resolved_region, "대한민국");
    assert_eq!(parsed_new.menus[0].catalog_title, None);
    // 이상한 값은 없는 것으로 본다(전체 실패 아님)
    for bad in [json!(7), json!(null), json!(""), json!("   "), json!(["a"])] {
        let v = json!({"menus": [{"title": "a", "summary": "b", "catalog_title": bad}]});
        assert_eq!(
            AgentOutput::from_value(&v).unwrap().menus[0].catalog_title,
            None
        );
    }
    // 저장·응답 JSON 에는 `catalog_title` 이 없다. 나머지 칸은 전과 같이 모두 있다
    let stored: Value = serde_json::from_str(&parsed.to_json_string()).unwrap();
    assert!(!parsed.to_json_string().contains(CATALOG_TITLE_FIELD));
    assert!(stored["menus"][0].get(CATALOG_TITLE_FIELD).is_none());
    for key in [
        "resolved_region",
        "fridge_only",
        "selected_item_ids",
        "selected_item_names",
        "fallback_notice",
        "menus",
    ] {
        assert!(stored.get(key).is_some(), "{key}");
    }
    assert_eq!(stored["menus"][0]["used_expiring_items"], json!(["두부"]));
    assert!(validate_for_storage(&parsed, None).is_ok());
}

fn row(id: i64, name: &str, days: i64) -> InventoryRow {
    InventoryRow {
        id,
        name: name.into(),
        category: "FRESH".into(),
        quantity: 1.0,
        unit: "개".into(),
        days_until_expiry: Some(days),
        memo: None,
        opened: false,
        storage_type: None,
    }
}

fn owned(title: &str, items: &[(&str, i64)]) -> RecommendedMenu {
    RecommendedMenu {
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

fn picked(catalog_title: &str, title: &str, items: &[(&str, i64)]) -> RecommendedMenu {
    RecommendedMenu {
        catalog_title: Some(catalog_title.into()),
        ..owned(title, items)
    }
}

#[tokio::test]
async fn verification_sets_every_removed_field_from_the_request() {
    let inv = vec![row(1, "두부", 1), row(2, "김치", 20), row(3, "계란", 9)];
    // 모델이 그 칸들을 틀리게 채워 보냈다(옛 형식·형식을 지키지 않은 답)
    let raw = AgentOutput {
        resolved_region: "모델이 쓴 지역".into(),
        fridge_only: true,
        selected_item_ids: vec![99, 2],
        selected_item_names: vec!["없는 재료".into()],
        fallback_notice: None,
        menus: vec![RecommendedMenu {
            used_expiring_items: vec!["김치".into(), "없는 재료".into()],
            ..owned("두부김치", &[("두부", 1), ("김치", 2)])
        }],
    };
    let youtube = FakeYoutube::default();
    let verify = |output: AgentOutput, fridge_only: bool, selected: Vec<i64>| {
        let inv = inv.clone();
        let youtube = &youtube;
        async move {
            verify_and_match_output(
                &Settings::for_tests(),
                &output,
                &inv,
                VerifyOptions {
                    selected_item_ids: &selected,
                    fridge_only,
                    prioritize_expiring: true,
                    verify_youtube: false,
                    youtube,
                    exclude_ingredients: &[],
                },
            )
            .await
        }
    };
    let out = verify(raw.clone(), false, vec![3, 1]).await;
    assert_eq!(out.resolved_region, "대한민국"); // Phase 261: 고정 값
    assert!(!out.fridge_only);
    assert_eq!(out.selected_item_ids, vec![3, 1]);
    assert_eq!(out.selected_item_names, vec!["계란", "두부"]);
    // 임박 재료는 실제로 맞춘 품목(D≤3)으로 다시 계산한다
    assert_eq!(out.menus[0].used_expiring_items, vec!["두부"]);
    assert_eq!(out.menus[0].expiring_used_count, Some(1));
    // 모델이 아무것도 보내지 않아도(새 형식) 결과는 같다
    let blank = AgentOutput {
        menus: vec![owned("두부김치", &[("두부", 1), ("김치", 2)])],
        ..Default::default()
    };
    assert_eq!(verify(blank, false, vec![3, 1]).await, out);
    // 다시 확인해도 같다(워커 결과를 서버가 다시 보는 것과 같은 일)
    assert_eq!(verify(out.clone(), false, vec![3, 1]).await, out);
    let fridge = verify(raw, true, vec![]).await;
    assert!(fridge.fridge_only);
    assert!(fridge.selected_item_ids.is_empty() && fridge.selected_item_names.is_empty());
}

// ---------------------------------------------------------------------------
// A. 고른 값을 제목에 반영
// ---------------------------------------------------------------------------

#[test]
fn apply_cases_match_the_shared_fixture() {
    let cases = fixture()["apply"].as_array().unwrap().clone();
    assert!(cases.len() >= 15);
    for c in &cases {
        let name = c["name"].as_str().unwrap();
        let titles = strs(&c["titles"]);
        // Phase 257: 후보(주재료)로 고른 값이 재료와 맞는지 본다
        let cands = candidates(&c["candidates"]);
        let menus: Vec<Value> = c["menus"]
            .as_array()
            .unwrap()
            .iter()
            .map(|m| {
                let mut m = m.clone();
                m["summary"] = json!("요약");
                m
            })
            .collect();
        let mut out = AgentOutput::from_value(&json!({"menus": menus})).unwrap();
        let (picked, not_in_list) = apply_catalog_choice(&mut out, &refs(&titles), &cands);
        let got: Vec<&str> = out.menus.iter().map(|m| m.title.as_str()).collect();
        assert_eq!(got, refs(&strs(&c["expected"]["titles"])), "{name}");
        assert_eq!(picked as u64, c["expected"]["picked"], "{name}");
        assert_eq!(not_in_list as u64, c["expected"]["not_in_list"], "{name}");
        assert!(
            out.menus.iter().all(|m| m.catalog_title.is_none()),
            "{name}"
        );
        // 한 번 더 해도 그대로다(값을 비웠으므로 제목은 바뀌지 않는다)
        let before = out.clone();
        apply_catalog_choice(&mut out, &refs(&titles), &cands);
        assert_eq!(out, before, "{name}");
    }
}

// ---------------------------------------------------------------------------
// 끝에서 끝까지 (가짜 LLM)
// ---------------------------------------------------------------------------

fn settings(openai: bool, gemini: bool) -> Arc<Settings> {
    let mut s = Settings::for_tests();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = if openai {
        "sk-test".into()
    } else {
        String::new()
    };
    s.gemini_api_key = if gemini {
        "gm-test".into()
    } else {
        String::new()
    };
    s.ai_strict_free_tier_guard = true;
    s.ai_routing_strategy = "auto".into();
    s.gemini_daily_search_limit = 20;
    s.gemini_daily_request_limit = 1000;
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

/// 후보가 3개 이상 나오는 냉장고.
fn fridge() -> Vec<InventoryItem> {
    vec![
        item(1, "돼지고기", 2),
        item(2, "김치", 20),
        item(3, "두부", 3),
        item(4, "계란", 9),
        item(5, "밥", 2),
        item(6, "대파", 5),
    ]
}

fn household() -> HouseholdInfo {
    HouseholdInfo::default()
}

fn new_ctx(s: &Arc<Settings>) -> AiUsageContext {
    AiUsageContext::new(
        s.clone(),
        Arc::new(MemoryUsageStore::default()),
        Arc::new(ReservationRegistry::default()),
        None,
    )
}

struct Run {
    out: AgentOutput,
    fakes: Fakes,
    trace: Value,
}

async fn run(items: &[InventoryItem], model_output: AgentOutput) -> Run {
    let s = settings(true, false);
    let fakes = Fakes::new(model_output, Some((100, 10, 110)));
    let svc = fakes.services(s.clone());
    let mut ctx = new_ctx(&s);
    let (out, _) = generate_menu_recommendation(
        &svc,
        &household(),
        items,
        &MenuRecommendationRequest::default(),
        None,
        &mut ctx,
    )
    .await
    .unwrap();
    let trace: Value =
        serde_json::from_str(&ctx.trace.build(&TraceOutcome::default()).unwrap()).unwrap();
    Run { out, fakes, trace }
}

/// 프롬프트의 후보 줄에 적힌 제목(순서 그대로).
fn listed_titles(prompt: &str) -> Vec<String> {
    let block = prompt
        .lines()
        .find(|l| l.starts_with(CANDIDATE_BLOCK_HEAD))
        .expect("후보 줄");
    block[CANDIDATE_BLOCK_HEAD.len()..]
        .split(", ")
        // Phase 267: 후보는 `제목[20분](…)` 꼴이다
        .map(|p| p.split(['[', '(']).next().unwrap().to_string())
        .collect()
}

#[tokio::test]
async fn invented_title_with_a_valid_choice_becomes_the_candidate() {
    // 모델이 제목은 지어 썼지만 고르는 칸에는 후보를 넣었다 → 제목은 후보 이름이다
    let output = AgentOutput::with_menus(
        "모델이 쓴 지역",
        vec![
            picked(
                "돼지고기김치찌개",
                "돼지고기 두부 대파 스튜",
                &[("돼지고기", 1), ("김치", 2)],
            ),
            picked("후보에 없음", "계란말이", &[("계란", 4)]),
        ],
    );
    let r = run(&fridge(), output).await;
    let call = r.fakes.openai.calls().last().cloned().unwrap();
    let listed = listed_titles(&call.user);
    assert!(listed.len() >= CATALOG_CHOICE_MIN, "{listed:?}");
    assert!(
        listed.contains(&"돼지고기김치찌개".to_string()),
        "{listed:?}"
    );
    // 보낸 응답 형식: 메뉴 맨 앞에 `catalog_title`, enum 은 프롬프트에 보인 후보 + `후보에 없음`
    let formats = r.fakes.openai.formats.lock().unwrap().clone();
    assert_eq!(formats.len(), 1);
    let format = formats[0].clone().expect("요청마다 만든 형식");
    // Phase 267: 조건이 없고 후보가 4개 이상인 요청이라 후보에서만 고르게 한다 — enum 에 `후보에 없음` 이 없다
    assert_eq!(
        format,
        fridge_server::ai::llm::openai_response_format_for_strict(&refs(&listed), true)
    );
    let field = &format["json_schema"]["schema"]["$defs"]["RecommendedMenu"]["properties"]
        [CATALOG_TITLE_FIELD];
    assert_eq!(strs(&field["enum"]), listed);
    assert!(listed.len() <= DISH_CANDIDATE_LIMIT);
    // 프롬프트에 그 칸의 규칙 한 줄
    assert_eq!(
        call.user
            .lines()
            .filter(|l| *l == CATALOG_CHOICE_PROMPT_RULE_STRICT)
            .count(),
        1
    );
    assert!(!call.user.contains(CATALOG_NOT_IN_LIST));
    // 결과: 지어낸 제목은 없고 후보 이름이다
    let titles: Vec<&str> = r.out.menus.iter().map(|m| m.title.as_str()).collect();
    assert!(titles.contains(&"돼지고기김치찌개"), "{titles:?}");
    assert!(titles.contains(&"계란말이"), "{titles:?}");
    assert!(!titles.iter().any(|t| t.contains("스튜")), "{titles:?}");
    // 저장·응답에는 그 칸이 없고, 지역은 고정 값이다(Phase 261)
    assert!(!r.out.to_json_string().contains(CATALOG_TITLE_FIELD));
    assert!(r.out.menus.iter().all(|m| m.catalog_title.is_none()));
    assert_eq!(r.out.resolved_region, "대한민국"); // Phase 261: 고정 값
    assert!(validate_for_storage(&r.out, None).is_ok());
    // 실행 요약: 수만
    assert_eq!(r.trace["catalog"]["picked"], 1, "{}", r.trace);
    assert_eq!(r.trace["catalog"]["not_in_list"], 1, "{}", r.trace);
    assert_eq!(r.trace["catalog"]["in_catalog"], 2, "{}", r.trace);
    assert!(!r.trace.to_string().contains("김치찌개"));
}

#[tokio::test]
async fn sentinel_with_an_invented_title_goes_through_the_unreal_filter_and_fallback() {
    // 모델이 모두 `후보에 없음`으로 두고 지어낸 제목을 썼다 → 전과 같이 걸러지고 실제 요리 목록으로 대신 채운다
    let output = AgentOutput::with_menus(
        "서울",
        vec![
            picked(
                "후보에 없음",
                "샤인머스켓 두부 오리엔탈 무침",
                &[("샤인머스켓", 7), ("두부", 3)],
            ),
            picked(
                "후보에 없음",
                "샤인머스켓 대파 크림치즈 김말이",
                &[("샤인머스켓", 7), ("대파", 6)],
            ),
        ],
    );
    // 그대로 먹는 재료(과일)에 조리법을 붙인 제목은 Phase 249 검사에 걸린다
    let mut items = fridge();
    items.push(item(7, "샤인머스켓", 1));
    let r = run(&items, output.clone()).await;
    assert!(!r.out.menus.is_empty());
    for menu in &r.out.menus {
        assert!(
            in_catalog(&menu.title).is_some(),
            "{} {}",
            menu.title,
            r.trace
        );
    }
    assert_eq!(r.trace["catalog"]["picked"], 0, "{}", r.trace);
    assert_eq!(r.trace["catalog"]["not_in_list"], 2, "{}", r.trace);
    assert_eq!(
        r.trace["catalog_fallback"]["reason"], "all_unreal",
        "{}",
        r.trace
    );
    // 고르는 칸이 없던 때(값을 보내지 않음)와 결과가 같다 — 뒤의 검사는 그대로다
    let mut plain = output;
    for menu in &mut plain.menus {
        menu.catalog_title = None;
    }
    let before = run(&items, plain).await;
    assert_eq!(r.out, before.out);
    assert_eq!(before.trace["catalog"]["not_in_list"], 2);
}

#[tokio::test]
async fn unknown_and_missing_choices_keep_the_model_title() {
    // 공급자가 enum 을 무시했다: 목록에 없는 값·없는 값은 `후보에 없음`처럼 다룬다
    let output = AgentOutput::with_menus(
        "서울",
        vec![
            picked("세상에 없는 요리", "계란말이", &[("계란", 4)]),
            owned("돼지고기 김치찌개", &[("돼지고기", 1), ("김치", 2)]),
        ],
    );
    let r = run(&fridge(), output).await;
    let titles: Vec<&str> = r.out.menus.iter().map(|m| m.title.as_str()).collect();
    assert!(titles.contains(&"계란말이"), "{titles:?}");
    // 제목 표기 맞춤(Phase 256)은 그 뒤에 전과 같이 돈다
    assert!(titles.contains(&"돼지고기김치찌개"), "{titles:?}");
    assert_eq!(r.trace["catalog"]["picked"], 0);
    assert_eq!(r.trace["catalog"]["not_in_list"], 2);
}

#[tokio::test]
async fn a_choice_whose_ingredients_do_not_fit_keeps_the_model_title() {
    // Phase 257: 재료는 다른 요리인데 칸만 후보로 고른 메뉴에는 후보 제목을 붙이지 않는다(후보 밖 메뉴로 센다)
    let output = AgentOutput::with_menus(
        "서울",
        vec![
            picked(
                "돼지고기김치찌개",
                "계란 두부 부침",
                &[("계란", 4), ("두부", 3)],
            ),
            picked("두부김치", "지어낸 이름", &[("두부", 3), ("김치", 2)]),
        ],
    );
    let r = run(&fridge(), output).await;
    let titles: Vec<&str> = r.out.menus.iter().map(|m| m.title.as_str()).collect();
    assert!(!titles.contains(&"돼지고기김치찌개"), "{titles:?}");
    assert!(titles.contains(&"두부김치"), "{titles:?}");
    assert_eq!(r.trace["catalog"]["picked"], 1, "{}", r.trace);
    assert_eq!(r.trace["catalog"]["not_in_list"], 1, "{}", r.trace);
}

#[tokio::test]
async fn duplicate_choice_keeps_the_first_menu() {
    let output = AgentOutput::with_menus(
        "서울",
        vec![
            picked(
                "돼지고기김치찌개",
                "첫 번째",
                &[("돼지고기", 1), ("김치", 2)],
            ),
            // Phase 257: 같은 후보를 또 고른 메뉴 — 제목이 그 후보와 겹치면 뺀다
            picked(
                "돼지고기김치찌개",
                "김치찌개",
                &[("돼지고기", 1), ("김치", 2), ("두부", 3)],
            ),
            picked("후보에 없음", "계란말이", &[("계란", 4)]),
        ],
    );
    let r = run(&fridge(), output).await;
    let titles: Vec<&str> = r.out.menus.iter().map(|m| m.title.as_str()).collect();
    assert_eq!(
        titles.iter().filter(|t| **t == "돼지고기김치찌개").count(),
        1,
        "{titles:?}"
    );
    assert_eq!(r.out.menus.len(), 2);
    let kimchi = r
        .out
        .menus
        .iter()
        .find(|m| m.title == "돼지고기김치찌개")
        .unwrap();
    assert_eq!(kimchi.available_ingredients.len(), 2, "처음 것이 남는다");
    assert_eq!(r.trace["catalog"]["picked"], 1);
    assert_eq!(r.trace["catalog"]["not_in_list"], 1);
    // 모델이 만든 수는 3, 빠진 하나는 검증으로 빠진 수에 들어간다
    assert_eq!(r.trace["menus_generated"], 3, "{}", r.trace);
    assert_eq!(r.trace["dropped"]["verification"], 1, "{}", r.trace);
}

#[tokio::test]
async fn fewer_than_three_candidates_use_the_fixed_schema_and_ignore_the_field() {
    // 그대로 먹는 재료뿐인 냉장고: 후보가 없다 → 형식도 프롬프트도 전과 같고, 모델이 그 칸을 보내도 쓰지 않는다
    let items = vec![item(1, "샤인머스켓", 0), item(2, "오렌지주스", 5)];
    let output = AgentOutput::with_menus(
        "서울",
        vec![picked(
            "돼지고기김치찌개",
            "과일 화채",
            &[("샤인머스켓", 1)],
        )],
    );
    let r = run(&items, output).await;
    let call = r.fakes.openai.calls().last().cloned().unwrap();
    assert!(!call.user.contains(CATALOG_TITLE_FIELD));
    assert_eq!(r.fakes.openai.formats.lock().unwrap().clone(), vec![None]);
    assert!(r.out.menus.iter().all(|m| m.title != "돼지고기김치찌개"));
    assert!(r.out.menus.iter().all(|m| m.catalog_title.is_none()));
    assert!(r.trace["catalog"].get("picked").is_none(), "{}", r.trace);
    assert!(r.trace["catalog"].get("not_in_list").is_none());
}

#[tokio::test]
async fn repair_call_uses_the_same_per_request_schema() {
    let s = settings(true, false);
    let good = AgentOutput::with_menus(
        "서울",
        vec![picked(
            "돼지고기김치찌개",
            "지어낸 이름",
            &[("돼지고기", 1), ("김치", 2)],
        )],
    );
    let fakes = Fakes::new(good, Some((100, 10, 110)));
    // 첫 호출은 형식 검증 실패 → 수리 호출 한 번
    fakes
        .openai
        .push(Err(LlmError::structured("bad", "{\"menus\": 1}")));
    let svc = fakes.services(s.clone());
    let mut ctx = new_ctx(&s);
    let (out, _) = generate_menu_recommendation(
        &svc,
        &household(),
        &fridge(),
        &MenuRecommendationRequest::default(),
        None,
        &mut ctx,
    )
    .await
    .unwrap();
    let formats = fakes.openai.formats.lock().unwrap().clone();
    assert_eq!(formats.len(), 2, "합성 + 수리");
    assert!(formats[0].is_some());
    assert_eq!(formats[0], formats[1]);
    let calls = fakes.openai.calls();
    assert!(calls[1].user.starts_with("다음 출력은 지정된 JSON 스키마"));
    assert_eq!(out.menus[0].title, "돼지고기김치찌개");
}

/// Gemini 합성 호출에 글(JSON)을 그대로 돌려주는 가짜 — `catalog_title` 을 실을 수 있다.
struct RawGemini {
    text: String,
    schemas: Mutex<Vec<Option<Value>>>,
}

#[async_trait]
impl GeminiApi for RawGemini {
    async fn generate(&self, _settings: &Settings, req: GeminiRequest<'_>) -> GeminiOutcome {
        self.schemas
            .lock()
            .unwrap()
            .push(req.response_schema.cloned());
        let r = GeminiResult {
            text: if req.response_schema.is_some() {
                self.text.clone()
            } else {
                "검색 결과".into()
            },
            model_name: "gemini-3.8-flash".into(),
            input_tokens: 10,
            output_tokens: 10,
            total_tokens: 20,
            search_calls: i64::from(req.use_search),
            has_usage: true,
            ..Default::default()
        };
        GeminiOutcome {
            usage: Some(r.clone()),
            result: Ok(r),
        }
    }
}

#[tokio::test]
async fn gemini_synthesis_gets_the_same_choice_and_the_title_follows_it() {
    let s = settings(false, true);
    let fakes = Fakes::new(AgentOutput::default(), None);
    let text = json!({
        "fallback_notice": null,
        "menus": [{
            "catalog_title": "돼지고기김치찌개",
            "title": "돼지고기 두부 대파 스튜",
            "summary": "요약",
            "available_ingredients": [
                {"name": "돼지고기", "matched_item_id": 1},
                {"name": "김치", "matched_item_id": 2},
            ],
        }, {
            "catalog_title": "후보에 없음",
            "title": "계란말이",
            "summary": "요약",
            "available_ingredients": [{"name": "계란", "matched_item_id": 4}],
        }],
    })
    .to_string();
    let gemini = Arc::new(RawGemini {
        text,
        schemas: Mutex::new(vec![]),
    });
    let svc = fakes.services(s.clone()).with_gemini(gemini.clone());
    let mut ctx = new_ctx(&s);
    let request = MenuRecommendationRequest {
        provider_preference: Some("gemini_free".into()),
        ..Default::default()
    };
    let (out, _) =
        generate_menu_recommendation(&svc, &household(), &fridge(), &request, None, &mut ctx)
            .await
            .unwrap();
    assert!(fakes.openai.calls().is_empty());
    let schemas: Vec<Value> = gemini
        .schemas
        .lock()
        .unwrap()
        .iter()
        .flatten()
        .cloned()
        .collect();
    assert_eq!(schemas.len(), 1, "합성 호출 한 번");
    let field = &schemas[0]["properties"]["menus"]["items"]["properties"][CATALOG_TITLE_FIELD];
    let choices = strs(&field["enum"]);
    assert!(choices.len() > CATALOG_CHOICE_MIN);
    // Phase 267: 후보에서만 고르게 하는 요청이라 `후보에 없음` 값이 없다
    assert!(!choices.iter().any(|t| t == CATALOG_NOT_IN_LIST));
    assert!(choices.contains(&"돼지고기김치찌개".to_string()));
    assert_eq!(
        schemas[0],
        fridge_server::ai::llm::gemini_response_schema_for_strict(&refs(&choices), true)
    );
    let titles: Vec<&str> = out.menus.iter().map(|m| m.title.as_str()).collect();
    assert!(titles.contains(&"돼지고기김치찌개"), "{titles:?}");
    assert!(titles.contains(&"계란말이"), "{titles:?}");
    assert!(!out.to_json_string().contains(CATALOG_TITLE_FIELD));
    assert_eq!(out.resolved_region, "대한민국"); // Phase 261: 고정 값
    let trace: Value =
        serde_json::from_str(&ctx.trace.build(&TraceOutcome::default()).unwrap()).unwrap();
    assert_eq!(trace["catalog"]["picked"], 1, "{trace}");
    assert_eq!(trace["catalog"]["not_in_list"], 1, "{trace}");
}

#[tokio::test]
async fn stub_mode_still_works_without_the_field() {
    let mut s = Settings::for_tests();
    s.ai_menu_mode = "stub".into();
    let s = Arc::new(s);
    let fakes = Fakes::new(AgentOutput::default(), None);
    let svc = fakes.services(s.clone());
    let mut ctx = new_ctx(&s);
    let (out, model) = generate_menu_recommendation(
        &svc,
        &household(),
        &fridge(),
        &MenuRecommendationRequest::default(),
        None,
        &mut ctx,
    )
    .await
    .unwrap();
    assert!(model.ends_with("-stub"), "{model}");
    assert!(!out.menus.is_empty());
    assert!(fakes.openai.calls().is_empty() && fakes.gemini.calls().is_empty());
    assert!(!out.to_json_string().contains(CATALOG_TITLE_FIELD));
    assert_eq!(out.resolved_region, "대한민국"); // Phase 261: 고정 값
    assert!(ctx.catalog_schemas.is_none());
}

// ---------------------------------------------------------------------------
// 워커 결과·실행 요약
// ---------------------------------------------------------------------------

#[test]
fn worker_output_and_trace_are_accepted_in_both_old_and_new_shapes() {
    // 새 워커: 제목은 이미 후보 이름이고 `catalog_title` 은 보내지 않는다. 옛 워커는 그 칸을 모른다.
    // 어느 쪽이든(심지어 그 칸이 실려 와도) 서버는 읽고, 저장에는 싣지 않는다.
    let from_worker = json!({
        "resolved_region": "대한민국",
        "fridge_only": false,
        "selected_item_ids": [],
        "selected_item_names": [],
        "fallback_notice": null,
        "menus": [{
            "title": "돼지고기김치찌개",
            "summary": "요약",
            "used_expiring_items": ["돼지고기"],
            "expiring_used_count": 1,
            "catalog_title": "된장찌개",
        }],
    });
    let mut parsed = AgentOutput::from_value(&from_worker).unwrap();
    assert!(!parsed.to_json_string().contains(CATALOG_TITLE_FIELD));
    // 워커 결과에는 고르는 칸을 적용하지 않는다(워커가 이미 했다) — 빈 목록으로 부르면 비우기만 한다
    assert_eq!(apply_catalog_choice(&mut parsed, &[], &[]), (0, 0));
    assert_eq!(parsed.menus[0].title, "돼지고기김치찌개");
    // 워커 실행 요약의 새 키(수만)는 통과한다
    let trace = json!({
        "nodes": [{"node": "generate", "ms": 12}],
        "catalog": {"candidates": 12, "in_catalog": 2, "off_catalog": 0, "picked": 2, "not_in_list": 1},
    });
    assert_eq!(validate_worker_trace(&trace), Some(trace.clone()));
    // 옛 워커의 요약(새 키 없음)도 그대로 통과한다
    let old = json!({"catalog": {"candidates": 12, "in_catalog": 2, "off_catalog": 0}});
    assert_eq!(validate_worker_trace(&old), Some(old.clone()));
    // 이름이 실리면(글) 통째로 버린다 — 수만 받는다
    let bad = json!({"catalog": {"picked": "돼지고기김치찌개"}});
    assert_eq!(validate_worker_trace(&bad), None);
}
