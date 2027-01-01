//! Phase 257 — 추천 결과의 지역 이름(`resolved_region`)에 좌표를 싣지 않는다.
//!
//! 앱이 좌표(`latitude`·`longitude`)를 보내면 지역 이름표는 `서울 강남구 (GPS 37.4979, 127.0276)` 꼴이 된다
//! (`resolve_region_label`). 결과는 가구 구성원 모두가 보므로, 저장하는 결과·API 응답·활동 기록·실행 요약·
//! 워커 요청·프롬프트에는 좌표를 뺀 이름만 쓴다(`result_region_label` = `privacy_safe_region`).
//!
//! - 가구 지역 + 좌표 → 가구 지역 이름 그대로
//! - 좌표만 → `대한민국`
//! - 가구 지역만 → 가구 지역 이름 그대로
//!
//! 세 경로(stub·워커·fast) 모두 같다. 전에 저장된 결과(좌표가 붙은 이름표)는 읽을 때 좌표를 뺀다.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use axum::http::Method;
use regex::Regex;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::{
    HouseholdInfo, generate_stub_output, privacy_safe_region, resolve_region_label,
    result_region_label,
};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::ai::worker::{PyWorkerApi, WorkerResult, WorkerSuccess, WorkerUsage};
use fridge_server::config::Settings;
use fridge_server::params;

const LAT: f64 = 37.497_942;
const LNG: f64 = 127.027_621;
const REGION: &str = "서울 강남구 역삼동";
const GPS_LABEL: &str = "서울 강남구 역삼동 (GPS 37.4979, 127.0276)";

/// 글 어디에도 좌표·`GPS` 가 없어야 한다(응답·저장 결과·활동 기록·실행 요약·워커 요청·프롬프트).
fn assert_no_coordinates(what: &str, text: &str) {
    assert!(!text.to_lowercase().contains("gps"), "{what}: {text}");
    // 시각의 초(`12:00:37.49…`)와 헷갈리지 않게 앞 글자가 숫자·`:` 가 아닌 것만 본다
    let coordinate = Regex::new(r"(^|[^0-9:])(37\.49|127\.02)").unwrap();
    assert!(!coordinate.is_match(text), "{what}: {text}");
}

/// 지역 이름·매장 이름에는 소수점 숫자(좌표 꼴)가 없어야 한다.
fn assert_plain_name(what: &str, name: &str) {
    let coordinate = Regex::new(r"-?\d{1,3}\.\d+").unwrap();
    assert!(!coordinate.is_match(name), "{what}: {name}");
    assert!(!name.to_lowercase().contains("gps"), "{what}: {name}");
}

fn base(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 20;
    s.daiso_mcp_enabled = false;
}

fn live(s: &mut Settings) {
    base(s);
    s.ai_menu_mode = "live".into();
    s.ai_strict_free_tier_guard = true;
    s.ai_routing_strategy = "auto".into();
    s.openai_api_key = "sk-test".into();
    s.openai_fallback_models = String::new();
}

fn menu(title: &str, owned: &[&str]) -> RecommendedMenu {
    RecommendedMenu {
        cook_minutes: Some(20),
        available_ingredients: owned
            .iter()
            .map(|n| AvailableIngredient {
                required_amount: "1개".into(),
                ..AvailableIngredient::named(n)
            })
            .collect(),
        ..RecommendedMenu::new(title, "요약")
    }
}

/// 모델·예전 워커가 좌표가 붙은 이름표를 되돌려 쓴 결과.
fn echoing_output() -> AgentOutput {
    AgentOutput::with_menus(
        GPS_LABEL,
        vec![
            menu("돼지고기김치찌개", &["돼지고기", "김치"]),
            menu("두부김치", &["두부", "김치"]),
        ],
    )
}

struct FakeWorker {
    calls: Mutex<Vec<Value>>,
}

#[async_trait]
impl PyWorkerApi for FakeWorker {
    async fn run_deepagents(&self, _settings: &Settings, body: &Value) -> WorkerResult {
        self.calls.lock().unwrap().push(body.clone());
        Ok(WorkerSuccess {
            output: serde_json::to_value(echoing_output()).unwrap(),
            synthesis_model: "worker-model".into(),
            usage: vec![WorkerUsage {
                provider: "openai_bulk".into(),
                model_name: "worker-model".into(),
                task_role: "SUPERVISOR".into(),
                input_tokens: 90,
                output_tokens: 10,
                total_tokens: 100,
                search_calls: 0,
            }],
            notices: vec![],
            route: None,
            trace: None,
        })
    }
}

/// 가구(지역 있음/없음) + 품목 → (token, hh)
async fn seed(app: &TestApp, region: Option<&str>) -> (String, i64) {
    let (uid, token) = app.seed_user("좌표", None).await;
    let hh = app.seed_household(uid, "좌표집").await;
    exec(
        app,
        "UPDATE households SET region_name = $1 WHERE id = $2",
        params![region.map(String::from), hh],
    )
    .await;
    for (name, days, category) in [
        ("돼지고기", 2, "MEAT_FISH"),
        ("김치", 20, "FRESH"),
        ("두부", 3, "FRESH"),
        ("계란", 9, "DAIRY"),
    ] {
        add_item(app, hh, uid, name, days, category).await;
    }
    (token, hh)
}

struct Stored {
    result_json: String,
    trace_json: Option<String>,
    activity: String,
    request_context_json: String,
}

async fn stored(app: &TestApp, id: i64) -> Stored {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT result_json, trace_json, request_context_json FROM menu_recommendations WHERE id = $1",
            params![id],
        )
        .await
        .unwrap();
    let log = tx
        .fetch_one(
            "SELECT detail_json FROM activity_logs WHERE entity_type = 'MENU_RECOMMENDATION' AND entity_id = $1",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    Stored {
        result_json: row.get("result_json").unwrap(),
        trace_json: row.get("trace_json").unwrap(),
        activity: log.get("detail_json").unwrap(),
        request_context_json: row.get("request_context_json").unwrap(),
    }
}

/// 추천 한 번 → 응답·저장 결과·활동 기록·실행 요약·목록 응답을 모두 확인하고 응답을 돌려준다.
async fn recommend_and_check(
    app: &TestApp,
    token: &str,
    hh: i64,
    with_coordinates: bool,
    expected_region: &str,
) -> Value {
    let mut body = json!({"servings": 2});
    if with_coordinates {
        body["latitude"] = json!(LAT);
        body["longitude"] = json!(LNG);
    }
    let r = app
        .request(Method::POST, &menu_url(hh), Some(token), Some(body), &[])
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let response = r.json();
    assert_eq!(response["resolved_region"], expected_region);
    assert_eq!(response["status"], "SUCCEEDED", "{response}");
    assert_no_coordinates("API response", &r.text());
    let id = response["id"].as_i64().unwrap();

    let saved = stored(app, id).await;
    let result: Value = serde_json::from_str(&saved.result_json).unwrap();
    assert_eq!(result["resolved_region"], expected_region);
    assert_no_coordinates("result_json", &saved.result_json);
    let activity: Value = serde_json::from_str(&saved.activity).unwrap();
    assert_eq!(activity["resolved_region"], expected_region);
    assert_no_coordinates("activity log", &saved.activity);
    let trace = saved.trace_json.expect("trace");
    assert_no_coordinates("trace", &trace);
    // 실행 요약에는 지역 이름도 없다(수치·코드만)
    assert!(
        !trace.contains("강남") && !trace.contains("대한민국"),
        "{trace}"
    );
    // Phase 258: 요청 조건(`request_context_json`)에도 좌표를 저장하지 않는다(키는 그대로, 값은 null)
    assert_no_coordinates("request_context_json", &saved.request_context_json);
    let context: Value = serde_json::from_str(&saved.request_context_json).unwrap();
    assert!(context["latitude"].is_null() && context["longitude"].is_null());
    assert_eq!(context["servings"], 2);

    // 목록·상세 응답도 같다
    for url in [menu_url(hh), format!("{}/{id}", menu_url(hh))] {
        let got = app.get(&url, Some(token)).await;
        assert_eq!(got.status, 200, "{url}");
        assert_no_coordinates(&url, &got.text());
        assert!(got.text().contains(expected_region), "{url}");
    }
    // 지역·매장 이름에는 좌표 꼴 숫자가 없다
    assert_plain_name(
        "resolved_region",
        response["resolved_region"].as_str().unwrap(),
    );
    for m in response["menus"].as_array().unwrap() {
        for miss in m["missing_ingredients"].as_array().unwrap() {
            for key in ["nearby_mart_options", "online_shopping_options"] {
                for option in miss[key].as_array().unwrap() {
                    assert_plain_name("store_name", option["store_name"].as_str().unwrap());
                }
            }
        }
    }
    response
}

/// (가구 지역, 좌표를 보내는지, 기대하는 지역 이름)
const CASES: [(Option<&str>, bool, &str); 3] = [
    (Some(REGION), true, REGION),
    (None, true, "대한민국"),
    (Some(REGION), false, REGION),
];

// ---------------------------------------------------------------------------
// 이름표
// ---------------------------------------------------------------------------

#[test]
fn result_label_never_carries_coordinates() {
    // Phase 259: 요청에 좌표 칸이 없다(예전 앱이 보내도 읽지 않는다) — 이름표는 처음부터 지역 이름뿐이다
    let request = MenuRecommendationRequest::default;
    let household = |region: Option<&str>| HouseholdInfo {
        region_name: region.map(String::from),
        ..Default::default()
    };
    assert_eq!(
        resolve_region_label(&household(Some(REGION)), &request()),
        REGION
    );
    assert_eq!(
        resolve_region_label(&household(None), &request()),
        "대한민국"
    );
    for (region, _, expected) in CASES {
        let label = result_region_label(&household(region), &request());
        assert_eq!(label, expected);
        assert_plain_name("label", &label);
    }
    // 직접 적은 지역(`region_override`)은 그대로 — 좌표 꼴로 적었으면 그것은 뺀다
    let typed = |text: &str| MenuRecommendationRequest {
        region_override: Some(text.into()),
        ..Default::default()
    };
    assert_eq!(
        result_region_label(&household(Some(REGION)), &typed("부산 해운대구")),
        "부산 해운대구"
    );
    assert_eq!(
        result_region_label(&household(None), &typed(GPS_LABEL)),
        REGION
    );
    // 예전 이름표(한도 120자로 잘려 좌표가 중간에 끊긴 것 포함)는 계속 알아본다
    let long = "가".repeat(100);
    let cut: String = format!("{long} (GPS 37.4979, 127.0276)")
        .chars()
        .take(120)
        .collect();
    assert_eq!(privacy_safe_region(&cut), long);
    assert_eq!(privacy_safe_region(GPS_LABEL), REGION);
    assert_eq!(privacy_safe_region("GPS (37.4979, 127.0276)"), "대한민국");

    // 샘플(stub) 결과: 좌표가 붙은 이름표를 받아도 지역·매장 이름에 싣지 않는다
    let out = generate_stub_output(&[], &request(), GPS_LABEL, Some("이마트"));
    assert_eq!(out.resolved_region, REGION);
    let dumped = out.to_json_string();
    assert_no_coordinates("stub output", &dumped);
    assert!(dumped.contains("이마트 (서울 강남구 역삼동)"), "{dumped}");
}

// ---------------------------------------------------------------------------
// 세 경로: 응답·저장 결과·활동 기록·실행 요약
// ---------------------------------------------------------------------------

#[tokio::test]
async fn stub_path_stores_and_returns_no_coordinates() {
    for (region, coords, expected) in CASES {
        let app = TestApp::with_settings(|s| {
            base(s);
            s.ai_menu_mode = "stub".into();
        })
        .await;
        let (token, hh) = seed(&app, region).await;
        let response = recommend_and_check(&app, &token, hh, coords, expected).await;
        // 샘플 결과의 매장 이름에는 지역 이름이 들어간다 — 좌표 없이
        let text = response.to_string();
        assert!(text.contains(&format!("({expected})")), "{text}");
    }
}

#[tokio::test]
async fn fast_path_stores_and_returns_no_coordinates() {
    for (region, coords, expected) in CASES {
        let mut app = TestApp::with_settings(|s| {
            live(s);
            s.ai_menu_pipeline = "fast".into();
        })
        .await;
        let fakes = Fakes::new(echoing_output(), Some((900, 100, 1000)));
        let openai = fakes.openai.clone();
        reconfigure(&mut app, |_| {}, move |s| fakes.services(s));
        let (token, hh) = seed(&app, region).await;
        recommend_and_check(&app, &token, hh, coords, expected).await;
        // 프롬프트에도 좌표가 없다(지역 이름만)
        let calls = openai.calls();
        assert!(!calls.is_empty());
        for call in &calls {
            assert_no_coordinates("system prompt", &call.system);
            assert_no_coordinates("user prompt", &call.user);
            assert!(
                call.user.contains(&format!("기준 지역: {expected}")),
                "{}",
                call.user
            );
        }
    }
}

#[tokio::test]
async fn worker_path_stores_returns_and_sends_no_coordinates() {
    for (region, coords, expected) in CASES {
        let mut app = TestApp::with_settings(|s| {
            live(s);
            s.ai_menu_pipeline = "deepagents".into();
            s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
            s.py_ai_worker_token = "worker-secret".into();
        })
        .await;
        let worker = Arc::new(FakeWorker {
            calls: Mutex::new(vec![]),
        });
        let for_app = worker.clone();
        reconfigure(
            &mut app,
            |_| {},
            move |s| {
                Fakes::new(AgentOutput::default(), Some((900, 100, 1000)))
                    .services(s)
                    .with_py_worker(for_app)
            },
        );
        let (token, hh) = seed(&app, region).await;
        // 워커가 좌표가 붙은 이름표를 되돌려 써도(예전 워커) 결과에는 좌표가 없다
        recommend_and_check(&app, &token, hh, coords, expected).await;
        // 워커 요청에도 좌표가 없다: 지역은 이름만, 요청 조건의 좌표 값은 비운다
        let calls = worker.calls.lock().unwrap().clone();
        assert_eq!(calls.len(), 1);
        assert_eq!(calls[0]["resolved_region"], expected);
        assert!(calls[0]["request"]["latitude"].is_null());
        assert!(calls[0]["request"]["longitude"].is_null());
        assert_no_coordinates("worker request", &calls[0].to_string());
    }
}

// ---------------------------------------------------------------------------
// 전에 저장된 결과
// ---------------------------------------------------------------------------

#[tokio::test]
async fn rows_stored_before_the_fix_are_read_without_coordinates() {
    let app = TestApp::with_settings(|s| {
        base(s);
        s.ai_menu_mode = "stub".into();
    })
    .await;
    let (token, hh) = seed(&app, Some(REGION)).await;
    let response = recommend_and_check(&app, &token, hh, false, REGION).await;
    let id = response["id"].as_i64().unwrap();
    // 전 버전이 저장한 꼴로 바꾼다(좌표가 붙은 이름표, 좌표만 있는 이름표)
    for (old, expected) in [(GPS_LABEL, REGION), ("GPS (37.4979, 127.0276)", "대한민국")] {
        let saved = stored(&app, id).await;
        let mut result: Value = serde_json::from_str(&saved.result_json).unwrap();
        result["resolved_region"] = json!(old);
        exec(
            &app,
            "UPDATE menu_recommendations SET result_json = $1 WHERE id = $2",
            params![result.to_string(), id],
        )
        .await;
        for url in [menu_url(hh), format!("{}/{id}", menu_url(hh))] {
            let got = app.get(&url, Some(&token)).await;
            assert_eq!(got.status, 200);
            assert_no_coordinates(&url, &got.text());
            assert!(
                got.text()
                    .contains(&format!("\"resolved_region\":\"{expected}\"")),
                "{}",
                got.text()
            );
        }
    }
}
