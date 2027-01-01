//! Phase 252: 메뉴가 하나도 없을 때도 실제 요리 목록으로 대신 만들기.
//!
//! Phase 251 은 모델이 낸 메뉴가 모두 실제로 없는 요리 이름에 걸렸을 때만 대신 만들었다. 이제는 다른 이유
//! (못 먹는 재료·조리 시간·냉장고 재료 전용 검증·빈 모델 출력, 워커의 메뉴 없음 응답)로 최종 메뉴가 0개가
//! 될 때도 같은 방법으로 만든다 — 모든 경로(stub·fast·워커 결과 재확인). 만들 수 있는 후보가 없으면 기존
//! 오류(`NO_MENU_FOUND`·`NO_FRIDGE_ONLY_MENU_FOUND`) 그대로다.
//!
//! 표는 `tests/fixtures/phase252_cases.json`(+ 냉장고·기대 메뉴는 `phase251_cases.json`)을 워커 테스트
//! (`legacy/fastapi-server/tests/test_phase252_worker.py`)와 같이 읽는다.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use serde_json::{Map, Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::{
    CATALOG_FALLBACK_MODEL_NAME, FRIDGE_ONLY_NO_MENU_CODE, HouseholdInfo, InventoryItem,
    InventoryRow, NO_MENU_FOUND_CODE, VerifyOptions, ensure_fridge_only_menus,
    generate_menu_recommendation, no_menu_found_error, sort_by_urgency, verify_and_match_output,
};
use fridge_server::ai::dish_catalog::{
    CATALOG_FALLBACK_NOTICE, CATALOG_PARTIAL_FILL_NOTICE, in_catalog, is_catalog_fallback_menu,
};
use fridge_server::ai::menu_history::{
    CATALOG_FALLBACK_REASON_ALL_UNREAL, CATALOG_FALLBACK_REASON_NO_MENU, MenuAlgorithmOptions,
    MenuHistory, UnrealStats, apply_menu_algorithm_traced, catalog_fallback_reason,
};
use fridge_server::ai::quota::{AiUsageContext, MemoryUsageStore, ReservationRegistry};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, MissingIngredient, RecommendedMenu,
};
use fridge_server::ai::trace::{RunTrace, TraceOutcome, validate_worker_trace};
use fridge_server::ai::worker::{PyWorkerApi, WorkerError, WorkerResult, WorkerSuccess};
use fridge_server::config::Settings;
use fridge_server::error::AppError;
use fridge_server::params;

fn fixture() -> Value {
    serde_json::from_str(include_str!("fixtures/phase252_cases.json")).unwrap()
}

fn p251() -> Value {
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
    let mut rows: Vec<InventoryRow> = p251()["inventories"][key]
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

fn fallback_case(name: &str) -> Value {
    p251()["fallback_cases"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["name"] == name)
        .unwrap_or_else(|| panic!("case {name}"))
        .clone()
}

fn opts(fallback: &Value) -> Opts {
    let o = &fallback["options"];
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

fn zero_cases() -> Vec<Value> {
    fixture()["zero_menu_cases"].as_array().unwrap().clone()
}

fn zero_case(name: &str) -> Value {
    zero_cases()
        .into_iter()
        .find(|c| c["name"] == name)
        .unwrap_or_else(|| panic!("case {name}"))
}

/// 표의 `model`(모델이 낸 메뉴)을 메뉴로.
fn model_menus(case: &Value) -> Vec<RecommendedMenu> {
    case["model"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| RecommendedMenu {
            cook_minutes: m["cook_minutes"].as_i64(),
            available_ingredients: strs(&m["owned"])
                .iter()
                .map(|n| AvailableIngredient::named(n))
                .collect(),
            missing_ingredients: strs(&m["missing"])
                .iter()
                .map(|n| MissingIngredient::named(n))
                .collect(),
            ..RecommendedMenu::new(m["title"].as_str().unwrap(), "요약")
        })
        .collect()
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

/// 신고 화면에서 모델이 지어낸 제목(실제로 없는 요리 이름에 걸린다).
fn invented() -> Vec<RecommendedMenu> {
    vec![
        named("샤인머스켓 미나리 오리엔탈 무침", &["샤인머스켓", "미나리"]),
        named(
            "샤인머스켓 베이컨대파 크림치즈 김말이",
            &["샤인머스켓", "베이컨", "대파", "크림치즈", "김"],
        ),
    ]
}

fn assert_menus_match(menus: &[RecommendedMenu], fallback: &Value, name: &str) {
    for menu in menus {
        let want = fallback["menus"]
            .as_array()
            .unwrap()
            .iter()
            .find(|m| m["title"] == menu.title.as_str())
            .unwrap_or_else(|| panic!("{name}: {}", menu.title));
        assert_eq!(&menu_json(menu), want, "{name}");
        assert_eq!(in_catalog(&menu.title), Some(menu.title.as_str()));
        assert!(is_catalog_fallback_menu(menu), "{name}");
    }
}

// ---------------------------------------------------------------------------
// A. 공유 표: 검증 → 정책 단계 (모든 경로가 거치는 `finish` 의 계산)
// ---------------------------------------------------------------------------

#[test]
fn strings_match_the_shared_fixture() {
    let s = &fixture()["strings"];
    assert_eq!(CATALOG_FALLBACK_REASON_ALL_UNREAL, s["reason_all_unreal"]);
    assert_eq!(CATALOG_FALLBACK_REASON_NO_MENU, s["reason_no_menu"]);
    assert_eq!(NO_MENU_FOUND_CODE, s["no_menu_code"]);
    assert_eq!(FRIDGE_ONLY_NO_MENU_CODE, s["fridge_only_code"]);
    let flagged = UnrealStats {
        dropped: 3,
        kept: 0,
    };
    assert_eq!(catalog_fallback_reason(&UnrealStats::default(), 0), None);
    assert_eq!(catalog_fallback_reason(&flagged, 0), None);
    assert_eq!(catalog_fallback_reason(&flagged, 2), Some("all_unreal"));
    assert_eq!(
        catalog_fallback_reason(&UnrealStats::default(), 2),
        Some("no_menu")
    );
}

#[test]
fn fixture_covers_every_zero_menu_reason() {
    let cases = zero_cases();
    let mut whys: Vec<&str> = cases.iter().map(|c| c["why"].as_str().unwrap()).collect();
    whys.sort();
    whys.dedup();
    assert_eq!(whys, ["avoid", "cook_time", "empty", "fridge_only"]);
    assert!(
        cases
            .iter()
            .filter(|c| !c["titles"].as_array().unwrap().is_empty())
            .count()
            >= 6
    );
    for c in &cases {
        let fallback = fallback_case(c["fallback_case"].as_str().unwrap());
        let mut titles: Vec<String> = fallback["menus"]
            .as_array()
            .unwrap()
            .iter()
            .map(|m| m["title"].as_str().unwrap().to_string())
            .collect();
        titles.sort();
        assert_eq!(strs(&c["titles"]), titles, "{}", c["name"]);
        assert_eq!(c["reason"].is_null(), titles.is_empty());
        assert_eq!(c["error_code"].is_null(), !titles.is_empty());
    }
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

#[tokio::test]
async fn zero_menu_outcomes_match_the_shared_fixture() {
    for c in zero_cases() {
        let name = c["name"].as_str().unwrap().to_string();
        let fallback = fallback_case(c["fallback_case"].as_str().unwrap());
        let o = opts(&fallback);
        let inv = inventory(fallback["inventory"].as_str().unwrap());
        let verified = verify(model_menus(&c), &inv, &o).await;
        let algo = MenuAlgorithmOptions {
            max_cook_minutes: o.max_cook_minutes,
            prioritize_expiring: o.prioritize_expiring,
            style_preference: None,
        };
        let (out, notices, unreal, built) =
            apply_menu_algorithm_traced(verified, &inv, &o.history, &o.avoid, &algo);
        assert_eq!(sorted_titles(&out.menus), strs(&c["titles"]), "{name}");
        assert_eq!(built, out.menus.len(), "{name}");
        // 실제로 없는 요리 이름에 걸린 메뉴는 없었다 — 사유는 `no_menu`
        assert_eq!(unreal, UnrealStats::default(), "{name}");
        assert_eq!(
            catalog_fallback_reason(&unreal, built),
            c["reason"].as_str(),
            "{name}"
        );
        let request = MenuRecommendationRequest {
            fridge_only: o.fridge_only,
            selected_item_ids: o.selected.clone(),
            ..Default::default()
        };
        let checked = ensure_fridge_only_menus(&out, &request);
        if out.menus.is_empty() {
            // 만들 수 있는 후보가 없다: 기존 오류 그대로(안내 문구도 없다)
            let err = checked.unwrap_err();
            assert_eq!(err.code, c["error_code"].as_str().unwrap(), "{name}");
            assert_eq!(err.status.as_u16(), 422, "{name}");
            assert_eq!(err.details["quota_consumed"], false, "{name}");
            assert!(!notices.iter().any(|n| n == CATALOG_FALLBACK_NOTICE));
            continue;
        }
        assert!(checked.is_ok(), "{name}");
        assert!(c["error_code"].is_null(), "{name}");
        assert_menus_match(&out.menus, &fallback, &name);
        // 안내 문구는 맨 앞에 한 번, 모델의 안내 글은 없다
        assert_eq!(notices[0], CATALOG_FALLBACK_NOTICE, "{name}");
        assert_eq!(
            notices
                .iter()
                .filter(|n| *n == CATALOG_FALLBACK_NOTICE)
                .count(),
            1
        );
        assert_eq!(out.fallback_notice, None, "{name}");
        assert_eq!(out.fridge_only, o.fridge_only, "{name}");
        // 다시 돌려도 같다(워커가 만든 결과를 이 서버가 다시 확인하는 길)
        let again = verify(out.menus.clone(), &inv, &o).await;
        let (out2, notices2, unreal2, built2) =
            apply_menu_algorithm_traced(again, &inv, &o.history, &o.avoid, &algo);
        assert_eq!(out2.menus, out.menus, "{name}");
        assert!(notices2.is_empty(), "{name}: {notices2:?}");
        assert_eq!((unreal2, built2), (UnrealStats::default(), 0), "{name}");
    }
}

#[tokio::test]
async fn dropped_menu_notices_follow_the_fallback_notice() {
    let c = zero_case("all_dropped_by_avoid");
    let fallback = fallback_case(c["fallback_case"].as_str().unwrap());
    let o = opts(&fallback);
    let inv = inventory("complaint");
    let verified = verify(model_menus(&c), &inv, &o).await;
    let (out, notices, _, _) = apply_menu_algorithm_traced(
        verified,
        &inv,
        &o.history,
        &o.avoid,
        &MenuAlgorithmOptions::default(),
    );
    assert_eq!(notices.len(), 2, "{notices:?}");
    assert_eq!(notices[0], CATALOG_FALLBACK_NOTICE);
    assert!(notices[1].contains("돼지고기"), "{notices:?}");
    for menu in &out.menus {
        assert!(
            !menu
                .available_ingredients
                .iter()
                .any(|a| a.name.contains("돼지고기"))
        );
    }

    let c = zero_case("all_dropped_by_cook_time");
    let fallback = fallback_case(c["fallback_case"].as_str().unwrap());
    let o = opts(&fallback);
    let verified = verify(model_menus(&c), &inv, &o).await;
    let algo = MenuAlgorithmOptions {
        max_cook_minutes: o.max_cook_minutes,
        prioritize_expiring: true,
        style_preference: None,
    };
    let (out, notices, _, built) =
        apply_menu_algorithm_traced(verified, &inv, &o.history, &o.avoid, &algo);
    assert_eq!(built, 2);
    assert_eq!(notices.len(), 2, "{notices:?}");
    assert_eq!(notices[0], CATALOG_FALLBACK_NOTICE);
    assert!(out.menus.iter().all(|m| m.cook_minutes.unwrap() <= 15));
}

#[tokio::test]
async fn one_usable_menu_means_no_fallback() {
    // 메뉴가 하나라도 남으면 대신 만들지 않는다
    let c = zero_case("all_dropped_by_avoid");
    let fallback = fallback_case(c["fallback_case"].as_str().unwrap());
    let o = opts(&fallback);
    let inv = inventory("complaint");
    let mut menus = model_menus(&c);
    menus.push(named("순두부찌개", &["순두부"]));
    let verified = verify(menus, &inv, &o).await;
    let (out, notices, unreal, built) = apply_menu_algorithm_traced(
        verified,
        &inv,
        &o.history,
        &o.avoid,
        &MenuAlgorithmOptions::default(),
    );
    // Phase 267: 쓸 메뉴가 하나 남았으면 모자란 자리 하나를 목록의 후보로 채운다(모두 바꾸지는 않는다)
    assert_eq!(out.menus.len(), 2);
    assert!(sorted_titles(&out.menus).contains(&"순두부찌개".to_string()));
    assert_eq!((unreal, built), (UnrealStats::default(), 1));
    assert!(!notices.iter().any(|n| n == CATALOG_FALLBACK_NOTICE));
    assert!(notices.iter().any(|n| n == CATALOG_PARTIAL_FILL_NOTICE));
}

// ---------------------------------------------------------------------------
// B. 실행 요약
// ---------------------------------------------------------------------------

fn built_trace(t: &RunTrace) -> Value {
    serde_json::from_str(&t.build(&TraceOutcome::default()).unwrap()).unwrap()
}

#[test]
fn trace_carries_the_fallback_count_and_reason() {
    let t = RunTrace::new();
    assert!(built_trace(&t).get("catalog_fallback").is_none());
    // 메뉴 0개 → 대신 만듦: 걸린 메뉴가 없으므로 `unreal_dish` 는 없다
    t.set_catalog_fallback(2, Some(CATALOG_FALLBACK_REASON_NO_MENU));
    let v = built_trace(&t);
    assert_eq!(
        v["catalog_fallback"],
        json!({"menus": 2, "reason": "no_menu"})
    );
    assert!(v.get("unreal_dish").is_none(), "{v}");
    // 모두 걸림 → 대신 만듦: 예전 키(`unreal_dish.catalog_fallback`)도 그대로 남는다
    t.set_unreal_dish(3, 0);
    t.set_catalog_fallback(2, Some(CATALOG_FALLBACK_REASON_ALL_UNREAL));
    let v = built_trace(&t);
    assert_eq!(
        v["unreal_dish"],
        json!({"dropped": 3, "kept": 0, "catalog_fallback": 2})
    );
    assert_eq!(
        v["catalog_fallback"],
        json!({"menus": 2, "reason": "all_unreal"})
    );
    // 만든 수가 0이면 사유도 남지 않는다
    t.set_catalog_fallback(0, Some(CATALOG_FALLBACK_REASON_NO_MENU));
    assert!(built_trace(&t).get("catalog_fallback").is_none());
    // 워커 → fast 대체는 대체된 실행의 값을 지운다
    t.set_catalog_fallback(1, Some(CATALOG_FALLBACK_REASON_NO_MENU));
    t.set_worker_fallback("WORKER_TIMEOUT", None);
    assert!(built_trace(&t).get("catalog_fallback").is_none());
}

#[test]
fn worker_trace_with_the_reason_code_is_accepted() {
    for reason in ["no_menu", "all_unreal"] {
        let trace = json!({
            "generations": 2,
            "menus": 2,
            "rejections": {"avoid_ingredient": 4},
            "dropped": {"avoid": 4, "cook_time": 0, "fridge_only": 0, "verification": 0},
            "fallback": {
                "regenerate_failed": false,
                "fallback_notice": false,
                "catalog_fallback": true,
                "catalog_fallback_reason": reason,
            },
            "catalog": {"candidates": 12, "in_catalog": 2, "off_catalog": 0},
        });
        assert_eq!(validate_worker_trace(&trace), Some(trace));
    }
    // 코드가 아닌 글(요리 이름·문장)이 섞이면 통째로 버린다
    let hostile = json!({"fallback": {"catalog_fallback_reason": "돼지고기김치찌개"}});
    assert_eq!(validate_worker_trace(&hostile), None);
    let sentence = json!({"fallback": {"catalog_fallback_reason": "no menu found"}});
    assert_eq!(validate_worker_trace(&sentence), None);
}

// ---------------------------------------------------------------------------
// C. 경로마다 끝에서 끝까지 (`generate_menu_recommendation`)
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
    p251()["inventories"][key]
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
    result: Result<(AgentOutput, String), AppError>,
    trace: Value,
    llm_calls: usize,
    worker_calls: usize,
}

impl Run {
    fn out(&self) -> &AgentOutput {
        &self.result.as_ref().unwrap().0
    }

    fn err(&self) -> &AppError {
        self.result.as_ref().unwrap_err()
    }
}

async fn run(
    pipeline: &str,
    inventory_key: &str,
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
    let result = generate_menu_recommendation(
        &svc,
        &household,
        &items(inventory_key),
        request,
        None,
        &mut ctx,
    )
    .await;
    let trace: Value =
        serde_json::from_str(&ctx.trace.build(&TraceOutcome::default()).unwrap()).unwrap();
    Run {
        result,
        trace,
        llm_calls: fakes.openai.calls().len(),
        worker_calls: worker.map_or(0, |w| *w.calls.lock().unwrap()),
    }
}

fn empty_model() -> AgentOutput {
    AgentOutput::with_menus("서울", vec![])
}

fn fridge_only_request() -> MenuRecommendationRequest {
    MenuRecommendationRequest {
        fridge_only: true,
        ..Default::default()
    }
}

fn assert_catalog_result(r: &Run, reason: &str) {
    let out = r.out();
    assert_eq!(sorted_titles(&out.menus), ["돼지고기김치찌개", "제육볶음"]);
    assert_menus_match(&out.menus, &fallback_case("complaint_normal"), reason);
    assert!(
        out.fallback_notice
            .as_deref()
            .unwrap()
            .starts_with(CATALOG_FALLBACK_NOTICE),
        "{:?}",
        out.fallback_notice
    );
    assert_eq!(
        r.trace["catalog_fallback"],
        json!({"menus": 2, "reason": reason})
    );
    assert_eq!(r.trace["catalog"]["in_catalog"], 2);
    assert_eq!(r.trace["catalog"]["off_catalog"], 0);
    // 저장 전 자체 검증(다시 읽기)을 통과한다
    assert!(AgentOutput::from_json_str(&out.to_json_string()).is_ok());
}

#[tokio::test]
async fn fast_path_with_no_model_menus_returns_catalog_dishes() {
    let r = run(
        "fast",
        "complaint",
        empty_model(),
        None,
        &MenuRecommendationRequest::default(),
    )
    .await;
    assert_catalog_result(&r, "no_menu");
    assert_eq!(
        r.out().fallback_notice.as_deref(),
        Some(CATALOG_FALLBACK_NOTICE)
    );
    // LLM 호출은 늘지 않는다(대신 만들기는 호출이 없다). 호출한 만큼의 사용량은 그대로 남는다
    assert_eq!(r.llm_calls, 1);
    assert_eq!(r.trace["llm_calls"], 1);
    assert_eq!(r.trace["pipeline"], "fast");
    assert_eq!(r.trace["menus_generated"], 0);
    assert!(r.trace.get("unreal_dish").is_none(), "{}", r.trace);
    assert!(r.trace.get("error_code").is_none());
}

#[tokio::test]
async fn fast_path_fridge_only_with_no_model_menus_returns_catalog_dishes() {
    let r = run(
        "fast",
        "complaint",
        empty_model(),
        None,
        &fridge_only_request(),
    )
    .await;
    assert_catalog_result(&r, "no_menu");
    let out = r.out();
    assert!(out.fridge_only);
    for menu in &out.menus {
        assert!(menu.missing_ingredients.is_empty() && menu.pantry_seasonings.is_empty());
        assert!(
            menu.available_ingredients
                .iter()
                .all(|a| a.matched_item_id.is_some())
        );
    }
}

#[tokio::test]
async fn fast_path_drops_by_avoid_and_cook_time_then_returns_catalog_dishes() {
    // 못 먹는 재료로 모두 빠짐
    let c = zero_case("all_dropped_by_avoid");
    let request = MenuRecommendationRequest {
        exclude_ingredients: vec!["돼지고기".into(), "매운것".into()],
        ..Default::default()
    };
    let r = run(
        "fast",
        "complaint",
        AgentOutput::with_menus("서울", model_menus(&c)),
        None,
        &request,
    )
    .await;
    let out = r.out();
    assert_eq!(sorted_titles(&out.menus), strs(&c["titles"]));
    assert_menus_match(
        &out.menus,
        &fallback_case(c["fallback_case"].as_str().unwrap()),
        "avoid",
    );
    let notice = out.fallback_notice.as_deref().unwrap();
    assert!(notice.starts_with(CATALOG_FALLBACK_NOTICE), "{notice}");
    assert!(notice.contains("돼지고기"), "{notice}");
    assert_eq!(
        r.trace["catalog_fallback"],
        json!({"menus": 2, "reason": "no_menu"})
    );
    assert_eq!(r.trace["menus_generated"], 2);

    // 조리 시간으로 모두 빠짐
    let c = zero_case("all_dropped_by_cook_time");
    let request = MenuRecommendationRequest {
        max_cook_minutes: Some(15),
        ..Default::default()
    };
    let r = run(
        "fast",
        "complaint",
        AgentOutput::with_menus("서울", model_menus(&c)),
        None,
        &request,
    )
    .await;
    assert_eq!(sorted_titles(&r.out().menus), strs(&c["titles"]));
    assert_eq!(r.trace["catalog_fallback"]["reason"], "no_menu");
    assert_eq!(r.trace["dropped"]["policy"], 2);

    // 냉장고 재료 전용 검증으로 모두 빠짐
    let c = zero_case("all_dropped_by_fridge_only_verification");
    let r = run(
        "fast",
        "complaint",
        AgentOutput::with_menus("서울", model_menus(&c)),
        None,
        &fridge_only_request(),
    )
    .await;
    assert_catalog_result(&r, "no_menu");
    assert_eq!(r.trace["dropped"]["verification"], 2);
}

#[tokio::test]
async fn no_candidate_keeps_the_original_errors() {
    // 그대로 먹는 재료뿐인 냉장고: 후보가 없다 → 기존 오류 그대로(코드·문구·details)
    let r = run(
        "fast",
        "as_is_only",
        empty_model(),
        None,
        &MenuRecommendationRequest::default(),
    )
    .await;
    let err = r.err();
    let want = no_menu_found_error();
    assert_eq!(err.code, NO_MENU_FOUND_CODE);
    assert_eq!(err.message, want.message);
    assert_eq!(err.status, want.status);
    assert_eq!(err.details, want.details);
    assert!(r.trace.get("catalog_fallback").is_none(), "{}", r.trace);
    assert_eq!(r.llm_calls, 1);

    let r = run(
        "fast",
        "as_is_only",
        empty_model(),
        None,
        &fridge_only_request(),
    )
    .await;
    let err = r.err();
    assert_eq!(err.code, FRIDGE_ONLY_NO_MENU_CODE);
    assert_eq!(err.status.as_u16(), 422);
    assert_eq!(
        Value::Object(err.details.clone()),
        json!({"fridge_only": true, "selected_item_ids": [], "quota_consumed": false})
    );

    // 사용자가 고른 재료(샤인머스켓 = 1)를 쓰는 후보가 없다 → 기존 오류 그대로
    let request = MenuRecommendationRequest {
        selected_item_ids: vec![1],
        ..Default::default()
    };
    let r = run("fast", "complaint", empty_model(), None, &request).await;
    assert_eq!(r.err().code, NO_MENU_FOUND_CODE);
    assert!(r.trace.get("catalog_fallback").is_none());
}

#[tokio::test]
async fn selected_item_is_used_by_the_no_menu_fallback() {
    let request = MenuRecommendationRequest {
        selected_item_ids: vec![2],
        ..Default::default()
    };
    let r = run("fast", "complaint", empty_model(), None, &request).await;
    let out = r.out();
    assert_eq!(sorted_titles(&out.menus), ["미나리무침"]);
    assert_eq!(out.menus[0].used_selected_items, ["미나리"]);
    assert_eq!(out.selected_item_ids, [2]);
    assert_eq!(
        r.trace["catalog_fallback"],
        json!({"menus": 1, "reason": "no_menu"})
    );
}

#[tokio::test]
async fn all_unreal_runs_report_their_reason() {
    let r = run(
        "fast",
        "complaint",
        AgentOutput::with_menus("서울", invented()),
        None,
        &MenuRecommendationRequest::default(),
    )
    .await;
    assert_catalog_result(&r, "all_unreal");
    assert_eq!(
        r.trace["unreal_dish"],
        json!({"dropped": 2, "kept": 0, "catalog_fallback": 2, "kinds": {"as_is": 2}})
    );
}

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
async fn worker_zero_menus_still_tries_the_fast_path_first() {
    // Phase 223: 일반 요청에서 워커가 메뉴 0개를 주면 fast 경로로 한 번 더 만든다. 거기서 메뉴가 나오면
    // 그것을 쓴다 — 실제 요리 목록은 마지막 수단이다
    let real = AgentOutput::with_menus("서울", vec![named("순두부찌개", &["순두부", "대파"])]);
    let reply = worker_reply(vec![], &[], json!({"generations": 2, "menus": 0}));
    let r = run(
        "deepagents",
        "complaint",
        real,
        Some(reply.clone()),
        &MenuRecommendationRequest::default(),
    )
    .await;
    assert_eq!((r.worker_calls, r.llm_calls), (1, 1));
    assert_eq!(sorted_titles(&r.out().menus), ["순두부찌개"]);
    assert_eq!(r.trace["worker_fallback"]["reason_code"], "WORKER_NO_MENUS");
    assert!(r.trace.get("catalog_fallback").is_none(), "{}", r.trace);

    // fast 경로도 메뉴를 내지 못하면 대신 만든다
    let r = run(
        "deepagents",
        "complaint",
        empty_model(),
        Some(reply),
        &MenuRecommendationRequest::default(),
    )
    .await;
    assert_eq!((r.worker_calls, r.llm_calls), (1, 1));
    assert_catalog_result(&r, "no_menu");
    assert_eq!(r.trace["pipeline"], "fast");
    assert_eq!(r.trace["worker_fallback"]["reason_code"], "WORKER_NO_MENUS");
}

#[tokio::test]
async fn worker_zero_menus_fridge_only_returns_catalog_dishes() {
    // 냉장고 재료 전용은 fast 로 넘기지 않는다 — 예전에는 여기서 422 였다
    let reply = worker_reply(vec![], &[], json!({"generations": 2, "menus": 0}));
    let r = run(
        "deepagents",
        "complaint",
        empty_model(),
        Some(reply.clone()),
        &fridge_only_request(),
    )
    .await;
    assert_eq!((r.worker_calls, r.llm_calls), (1, 0));
    assert_catalog_result(&r, "no_menu");
    assert_eq!(r.trace["pipeline"], "worker");
    assert_eq!(r.result.as_ref().unwrap().1, "gpt-worker");

    // 후보가 없으면 기존 422 그대로
    let r = run(
        "deepagents",
        "as_is_only",
        empty_model(),
        Some(reply),
        &fridge_only_request(),
    )
    .await;
    assert_eq!(r.err().code, FRIDGE_ONLY_NO_MENU_CODE);
    assert_eq!(r.llm_calls, 0);
}

fn worker_no_fridge_menu_error() -> WorkerResult {
    let mut details = Map::new();
    details.insert("fridge_only".into(), json!(true));
    details.insert("selected_item_ids".into(), json!([]));
    details.insert("quota_consumed".into(), json!(false));
    Err(WorkerError::Status {
        status: 422,
        code: Some(FRIDGE_ONLY_NO_MENU_CODE.into()),
        message: "워커: 냉장고 재료만으로는 만들 수 있는 요리를 찾지 못했어요.".into(),
        details,
        usage: vec![],
    })
}

#[tokio::test]
async fn worker_no_fridge_menu_error_returns_catalog_dishes_or_the_same_error() {
    // 워커가 메뉴 없음 오류(422)로 답해도 만들 수 있으면 대신 만든다(LLM 호출 없음)
    let r = run(
        "deepagents",
        "complaint",
        empty_model(),
        Some(worker_no_fridge_menu_error()),
        &fridge_only_request(),
    )
    .await;
    assert_eq!((r.worker_calls, r.llm_calls), (1, 0));
    assert_catalog_result(&r, "no_menu");
    assert!(r.out().fridge_only);
    assert_eq!(r.result.as_ref().unwrap().1, CATALOG_FALLBACK_MODEL_NAME);
    assert_eq!(r.trace["pipeline"], "worker");
    assert_eq!(r.trace["worker_fallback"], Value::Null);

    // 후보가 없으면 워커 오류를 그대로 돌려준다(코드·문구·details)
    let r = run(
        "deepagents",
        "as_is_only",
        empty_model(),
        Some(worker_no_fridge_menu_error()),
        &fridge_only_request(),
    )
    .await;
    let err = r.err();
    assert_eq!(err.code, FRIDGE_ONLY_NO_MENU_CODE);
    assert_eq!(
        err.message,
        "워커: 냉장고 재료만으로는 만들 수 있는 요리를 찾지 못했어요."
    );
    assert_eq!(err.status.as_u16(), 422);
    assert_eq!(
        Value::Object(err.details.clone()),
        json!({"fridge_only": true, "selected_item_ids": [], "quota_consumed": false})
    );
    assert_eq!(r.llm_calls, 0);
    assert!(r.trace.get("catalog_fallback").is_none());
}

#[tokio::test]
async fn other_worker_and_provider_errors_do_not_use_the_catalog() {
    // LLM 인증 오류: 메뉴 없음이 아니다 — 그대로 실패(대신 만들지 않는다)
    let auth = Err(WorkerError::Status {
        status: 502,
        code: Some("AI_AUTH_ERROR".into()),
        message: "인증 오류".into(),
        details: Map::new(),
        usage: vec![],
    });
    let r = run(
        "deepagents",
        "complaint",
        empty_model(),
        Some(auth),
        &MenuRecommendationRequest::default(),
    )
    .await;
    assert_eq!(r.err().code, "AI_AUTH_ERROR");
    assert!(r.trace.get("catalog_fallback").is_none());

    // AI 키가 없음: 그대로 `AI_NOT_CONFIGURED`
    let mut s = Settings::for_tests();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = String::new();
    s.gemini_api_key = String::new();
    let s = Arc::new(s);
    let fakes = Fakes::new(empty_model(), None);
    let svc = fakes.services(s.clone());
    let mut ctx = AiUsageContext::new(
        s,
        Arc::new(MemoryUsageStore::default()),
        Arc::new(ReservationRegistry::default()),
        None,
    );
    let err = generate_menu_recommendation(
        &svc,
        &HouseholdInfo::default(),
        &items("complaint"),
        &MenuRecommendationRequest::default(),
        None,
        &mut ctx,
    )
    .await
    .unwrap_err();
    assert_eq!(err.code, "AI_NOT_CONFIGURED");
}

#[tokio::test]
async fn worker_no_menu_fallback_output_survives_the_rust_recheck_unchanged() {
    // 워커가 같은 규칙으로 대신 만든 메뉴(공유 표와 같은 내용)를 돌려준다
    let fallback = fallback_case("complaint_normal");
    let built: Vec<RecommendedMenu> = fallback["menus"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| RecommendedMenu::from_value(m).unwrap())
        .collect();
    assert_eq!(built.len(), 2);
    let trace = json!({
        "generations": 2,
        "menus": 2,
        "rejections": {},
        "fallback": {
            "regenerate_failed": false,
            "fallback_notice": false,
            "catalog_fallback": true,
            "catalog_fallback_reason": "no_menu",
        },
        "catalog": {"candidates": 12, "in_catalog": 2, "off_catalog": 0},
    });
    let reply = worker_reply(built.clone(), &[CATALOG_FALLBACK_NOTICE], trace);
    for request in [MenuRecommendationRequest::default(), fridge_only_request()] {
        let r = run(
            "deepagents",
            "complaint",
            empty_model(),
            Some(reply.clone()),
            &request,
        )
        .await;
        assert_eq!((r.worker_calls, r.llm_calls), (1, 0));
        let out = r.out();
        // 다시 만들지도, 빼지도 않는다 — 내용이 그대로다
        assert_eq!(out.menus.len(), 2);
        for menu in &out.menus {
            let sent = built.iter().find(|m| m.title == menu.title).unwrap();
            assert_eq!(menu, sent);
        }
        // 워커의 안내가 한 번만 나간다
        assert_eq!(
            out.fallback_notice.as_deref(),
            Some(CATALOG_FALLBACK_NOTICE)
        );
        // 이 서버는 대신 만들지 않았다. 워커 요약의 표시는 그대로 남는다
        assert!(r.trace.get("catalog_fallback").is_none(), "{}", r.trace);
        assert!(r.trace.get("unreal_dish").is_none());
        assert_eq!(
            r.trace["worker"]["fallback"]["catalog_fallback_reason"],
            "no_menu"
        );
        assert_eq!(r.trace["catalog"]["in_catalog"], 2);
        assert_eq!(r.trace["dropped"]["policy"], 0);
    }
}

#[tokio::test]
async fn worker_menus_all_dropped_by_the_final_authority_are_replaced() {
    // 워커(예전 판)가 못 먹는 재료가 든 메뉴만 돌려줘도 이 서버가 빼고 대신 만든다
    let c = zero_case("all_dropped_by_avoid");
    let reply = worker_reply(model_menus(&c), &[], json!({"generations": 1, "menus": 2}));
    let request = MenuRecommendationRequest {
        exclude_ingredients: vec!["돼지고기".into(), "매운것".into()],
        ..Default::default()
    };
    let r = run(
        "deepagents",
        "complaint",
        empty_model(),
        Some(reply),
        &request,
    )
    .await;
    assert_eq!((r.worker_calls, r.llm_calls), (1, 0));
    assert_eq!(sorted_titles(&r.out().menus), strs(&c["titles"]));
    assert_eq!(
        r.trace["catalog_fallback"],
        json!({"menus": 2, "reason": "no_menu"})
    );
    assert_eq!(r.trace["pipeline"], "worker");
}

// ---------------------------------------------------------------------------
// D. API 끝에서 끝까지 (stub 경로 — 상태·일일 횟수·저장한 실행 요약)
// ---------------------------------------------------------------------------

fn stub_settings(s: &mut Settings) {
    s.ai_menu_mode = "stub".into();
    s.ai_menu_daily_limit_per_household = 10;
    s.rate_limit_enabled = false;
}

fn empty_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(region, vec![])
}

async fn stub_app() -> TestApp {
    let mut app = TestApp::with_settings(stub_settings).await;
    let generator: Arc<fridge_server::ai::agent::StubGenerator> = Arc::new(empty_stub);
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

async fn stored_row(app: &TestApp, id: i64) -> (String, Option<String>, Value) {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT status, error_code, trace_json FROM menu_recommendations WHERE id = $1",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let text: Option<String> = row.get("trace_json").unwrap();
    (
        row.get("status").unwrap(),
        row.get("error_code").unwrap(),
        serde_json::from_str(&text.expect("trace_json")).unwrap(),
    )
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
async fn api_returns_catalog_dishes_instead_of_no_menu_found() {
    let app = stub_app().await;
    let (token, hh) = seed(&app, &COMPLAINT_ITEMS).await;
    let mut seen: Vec<Vec<String>> = Vec::new();
    for body in [json!({}), json!({"fridge_only": true})] {
        let r = app.post(&menu_url(hh), Some(&token), body.clone()).await;
        assert_eq!(r.status, 201, "{}", r.text());
        let res = r.json();
        assert_eq!(res["status"], "SUCCEEDED");
        let titles = body_titles(&res);
        assert_eq!(titles.len(), 2);
        assert_eq!(res["fallback_notice"], CATALOG_FALLBACK_NOTICE);
        assert_eq!(
            res["fridge_only"],
            body["fridge_only"].as_bool().unwrap_or(false)
        );
        for menu in res["menus"].as_array().unwrap() {
            assert_eq!(menu["recipe_source"], "만개의레시피 검색");
            assert_eq!(menu["missing_ingredients"], json!([]));
            let title = menu["title"].as_str().unwrap();
            assert_eq!(in_catalog(title), Some(title));
        }
        let id = res["id"].as_i64().unwrap();
        let (status, error_code, t) = stored_row(&app, id).await;
        assert_eq!((status.as_str(), error_code), ("SUCCEEDED", None));
        assert_eq!(
            t["catalog_fallback"],
            json!({"menus": 2, "reason": "no_menu"})
        );
        assert!(t.get("unreal_dish").is_none(), "{t}");
        assert!(t.get("error_code").is_none());
        assert_eq!(t["menus_returned"], 2);
        assert_eq!(t["menus_generated"], 0);
        // 저장한 결과를 다시 읽어도 같다
        let again = app
            .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
            .await;
        assert_eq!(again.status, 200, "{}", again.text());
        assert_eq!(body_titles(&again.json()), titles);
        seen.push(titles);
    }
    // (이 테스트의 품목은 분류가 `MEAT` 라 고기·생선 분류 점수를 받지 않는다 — 공유 표의 냉장고와 다르다)
    // 보완: 통고기(`돼지고기`)로는 동그랑땡을 권하지 않는다
    assert_eq!(seen[0], ["돼지고기김치찌개", "두부김치"]);
    // 방금 추천한 요리는 다음 번에 다시 고르지 않는다(최근 추천 기록 — 같은 메뉴만 되풀이하지 않는다)
    assert!(seen[1].iter().all(|t| !seen[0].contains(t)), "{seen:?}");
    // 결과를 돌려준 추천은 다른 성공한 추천과 같이 오늘 횟수에 든다
    assert_eq!(status(&app, &token, hh).await["used_today"], 2);

    // 비동기 요청도 같다
    let r = app
        .post(
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            json!({}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let detail = wait_job(&app, &token, hh, r.json()["id"].as_i64().unwrap()).await;
    assert_eq!(detail["status"], "SUCCEEDED");
    assert_eq!(body_titles(&detail).len(), 2);
    assert_eq!(detail["fallback_notice"], CATALOG_FALLBACK_NOTICE);
    assert_eq!(status(&app, &token, hh).await["used_today"], 3);
}

#[tokio::test]
async fn api_keeps_the_original_errors_without_a_candidate() {
    let app = stub_app().await;
    let (token, hh) = seed(
        &app,
        &[("샤인머스켓", 0, "FRESH"), ("딸기 요거트", 1, "DAIRY")],
    )
    .await;
    for (body, code) in [
        (json!({}), "NO_MENU_FOUND"),
        (json!({"fridge_only": true}), "NO_FRIDGE_ONLY_MENU_FOUND"),
    ] {
        let r = app.post(&menu_url(hh), Some(&token), body).await;
        assert_eq!(r.status, 422, "{}", r.text());
        let err = &r.json()["error"];
        assert_eq!(err["code"], code);
        assert_eq!(err["details"]["quota_consumed"], false);
        let history = app.get(&menu_url(hh), Some(&token)).await.json();
        assert_eq!(history[0]["status"], "FAILED");
        assert_eq!(history[0]["error_code"], code);
        let (status, error_code, t) = stored_row(&app, history[0]["id"].as_i64().unwrap()).await;
        assert_eq!(status, "FAILED");
        assert_eq!(error_code.as_deref(), Some(code));
        assert_eq!(t["error_code"], code);
        assert!(t.get("catalog_fallback").is_none(), "{t}");
    }
    // 실패한 추천은 오늘 횟수를 쓰지 않는다
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);
}
