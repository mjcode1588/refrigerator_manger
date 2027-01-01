//! Phase 261 — 동네 기능을 없앴다: 지역·단골 마트는 어디에도 쓰이지 않고 밖으로 나가지 않는다.
//!
//! 가구에 지역(`households.region_name`)·단골 마트(`preferred_marts`)가 저장돼 있고, 예전 앱이 요청에
//! `region_override`·좌표를 실어 보내도:
//!
//! - 프롬프트·검색 질의·워커 요청·저장 결과·저장하는 요청 조건·API 응답·활동 기록·실행 요약 어디에도 지역
//!   이름·마트 이름·좌표가 없다
//! - 결과의 `resolved_region` 은 언제나 `대한민국`([`NEUTRAL_REGION`]) — 예전 앱이 화면 머리말에 그대로 쓰는
//!   필수 칸이라 없애거나 빈 글로 두지 않는다
//! - 예전에 저장된 결과(지역 이름·좌표가 든 것)를 읽어도 같은 고정 값만 돌려준다(저장된 행은 그대로 둔다)
//! - 가구 지역 설정 API 는 예전 앱을 위해 그대로 동작한다(저장만 하고 AI 경로는 읽지 않는다)
//!
//! Phase 257 의 좌표 검사(`phase257_region_privacy.rs`)와 Phase 259 의 거친 지역 이름 검사를 이어받아 넓힌
//! 것이다. 세 경로(stub·워커·fast) 모두 같다. 워커 쪽은 `legacy/fastapi-server/tests/test_phase261_no_region.py`.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use axum::http::Method;
use regex::Regex;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::generate_stub_output;
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, NEUTRAL_REGION, RecommendedMenu,
};
use fridge_server::ai::worker::{PyWorkerApi, WorkerResult, WorkerSuccess, WorkerUsage};
use fridge_server::config::Settings;
use fridge_server::params;

const LAT: f64 = 37.497_942;
const LNG: f64 = 127.027_621;
/// 가구 지역 칸에 집 주소를 통째로 적은 가구.
const REGION: &str = "경기도 고양시 일산서구 탄현동 123-4 201호";
const MARTS: &str = "킴스클럽 탄현점";
const OVERRIDE: &str = "부산 해운대구 우동";
const GPS_LABEL: &str = "서울 강남구 역삼동 (GPS 37.4979, 127.0276)";
/// 어디에도 나오면 안 되는 낱말(가구 지역·단골 마트·직접 적은 지역·모델이 적어 온 지역의 토막).
const LOCATION_WORDS: [&str; 12] = [
    "경기도",
    "고양시",
    "일산",
    "탄현",
    "123-4",
    "201호",
    "킴스클럽",
    "부산",
    "해운대",
    "우동",
    "강남",
    "역삼",
];

/// 글 어디에도 좌표·`GPS`·지역 이름·단골 마트 이름이 없어야 한다.
fn assert_no_location(what: &str, text: &str) {
    assert!(!text.to_lowercase().contains("gps"), "{what}: {text}");
    // 시각의 초(`12:00:37.49…`)와 헷갈리지 않게 앞 글자가 숫자·`:` 가 아닌 것만 본다
    let coordinate = Regex::new(r"(^|[^0-9:])(37\.49|127\.02)").unwrap();
    assert!(!coordinate.is_match(text), "{what}: {text}");
    for word in LOCATION_WORDS {
        assert!(!text.contains(word), "{what} 에 `{word}`: {text}");
    }
}

/// 밖으로 나가는 글(프롬프트·검색 질의)에는 지역을 가리키는 말 자체가 없다.
fn assert_no_region_wording(what: &str, text: &str) {
    assert_no_location(what, text);
    for word in ["기준 지역", "선호 마트", "주변", "동네", NEUTRAL_REGION] {
        assert!(!text.contains(word), "{what} 에 `{word}`: {text}");
    }
}

fn base(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 20;
    // 켜져 있어도 서버는 daiso-mcp 를 부르지 않는다(클라이언트가 없다)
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

/// 모델·예전 워커가 지역(좌표가 붙은 이름표)을 되돌려 쓴 결과.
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

/// 가구(지역·단골 마트 있음/없음) + 품목 → (token, hh)
async fn seed(app: &TestApp, with_region: bool) -> (String, i64) {
    let (uid, token) = app.seed_user("동네", None).await;
    let hh = app.seed_household(uid, "우리집").await;
    if with_region {
        exec(
            app,
            "UPDATE households SET region_name = $1, preferred_marts = $2 WHERE id = $3",
            params![REGION.to_string(), MARTS.to_string(), hh],
        )
        .await;
    }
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

/// 예전 앱이 보내는 요청(좌표 + 직접 적은 지역) 또는 새 앱의 요청.
fn request_body(old_app: bool) -> Value {
    let mut body = json!({"servings": 2});
    if old_app {
        body["latitude"] = json!(LAT);
        body["longitude"] = json!(LNG);
        body["region_override"] = json!(OVERRIDE);
    }
    body
}

/// 추천 한 번 → 응답·저장 결과·활동 기록·실행 요약·저장하는 요청 조건·목록 응답을 모두 확인하고 응답을 돌려준다.
async fn recommend_and_check(app: &TestApp, token: &str, hh: i64, old_app: bool) -> Value {
    let r = app
        .request(
            Method::POST,
            &menu_url(hh),
            Some(token),
            Some(request_body(old_app)),
            &[],
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let response = r.json();
    assert_eq!(response["resolved_region"], NEUTRAL_REGION);
    assert_eq!(response["status"], "SUCCEEDED", "{response}");
    assert_no_location("API response", &r.text());
    let id = response["id"].as_i64().unwrap();

    let saved = stored(app, id).await;
    let result: Value = serde_json::from_str(&saved.result_json).unwrap();
    assert_eq!(result["resolved_region"], NEUTRAL_REGION);
    assert_no_location("result_json", &saved.result_json);
    let activity: Value = serde_json::from_str(&saved.activity).unwrap();
    assert_eq!(activity["resolved_region"], NEUTRAL_REGION);
    assert_no_location("activity log", &saved.activity);
    let trace = saved.trace_json.expect("trace");
    // 실행 요약에는 지역 칸 자체가 없다(수치·코드만). 주변 마트 조회 단계도 없다.
    assert_no_location("trace", &trace);
    assert!(
        !trace.contains(NEUTRAL_REGION) && !trace.contains("prefetch_marts"),
        "{trace}"
    );
    // 저장하는 요청 조건: 좌표·직접 적은 지역은 키만 남고 값은 null
    assert_no_location("request_context_json", &saved.request_context_json);
    let context: Value = serde_json::from_str(&saved.request_context_json).unwrap();
    assert!(context["latitude"].is_null() && context["longitude"].is_null());
    assert!(context["region_override"].is_null());
    assert!(context.as_object().unwrap().contains_key("region_override"));
    assert_eq!(context["servings"], 2);

    // 목록·상세 응답도 같다
    for url in [menu_url(hh), format!("{}/{id}", menu_url(hh))] {
        let got = app.get(&url, Some(token)).await;
        assert_eq!(got.status, 200, "{url}");
        assert_no_location(&url, &got.text());
        assert!(
            got.text()
                .contains(&format!("\"resolved_region\":\"{NEUTRAL_REGION}\"")),
            "{url}"
        );
    }
    response
}

/// (가구에 지역·단골 마트가 있는지, 예전 앱 요청인지)
const CASES: [(bool, bool); 3] = [(true, true), (false, true), (true, false)];

// ---------------------------------------------------------------------------
// 요청·샘플 결과·검색 질의
// ---------------------------------------------------------------------------

#[test]
fn old_app_fields_are_accepted_and_dropped() {
    let plain = MenuRecommendationRequest::from_value(&json!({"servings": 2})).unwrap();
    for body in [
        request_body(true),
        json!({"servings": 2, "region_override": "가".repeat(5000)}),
        json!({"servings": 2, "region_override": 7}),
        json!({"servings": 2, "region_override": ["부산"]}),
        json!({"servings": 2, "region_override": "줄\n바꿈"}),
        json!({"servings": 2, "region_override": null}),
    ] {
        let parsed = MenuRecommendationRequest::from_value(&body).unwrap();
        assert_eq!(parsed, plain, "{body}");
        let dumped = parsed.to_json();
        assert!(dumped["region_override"].is_null());
        assert!(dumped["latitude"].is_null() && dumped["longitude"].is_null());
        // 디버그 출력(로그에 찍힐 수 있는 모양)에도 그 칸이 없다
        let debug = format!("{parsed:?}");
        assert!(
            !debug.contains("region") && !debug.contains("부산"),
            "{debug}"
        );
    }
}

#[test]
fn stub_output_names_no_place_and_no_store() {
    let out = generate_stub_output(&[], &MenuRecommendationRequest::default());
    assert_eq!(out.resolved_region, NEUTRAL_REGION);
    let dumped = out.to_json_string();
    assert_no_location("stub output", &dumped);
    for word in ["주변", "도보", "동네"] {
        assert!(!dumped.contains(word), "{word}: {dumped}");
    }
    // Phase 263: 가격 정보를 없앴다 — 샘플 결과에 매장 이름·가격 후보가 없고(빈 목록), 가격 검색 질의도 없다
    let v: Value = serde_json::from_str(&dumped).unwrap();
    let mut missing = 0;
    for m in v["menus"].as_array().unwrap() {
        assert!(m["estimated_missing_cost_nearby_krw"].is_null());
        assert!(m["estimated_missing_cost_online_krw"].is_null());
        for miss in m["missing_ingredients"].as_array().unwrap() {
            assert_eq!(miss["nearby_mart_options"], json!([]));
            assert_eq!(miss["online_shopping_options"], json!([]));
            missing += 1;
        }
    }
    assert!(missing > 0);
    for gone in [
        "이마트",
        "GS25",
        "쿠팡",
        "네이버쇼핑",
        "store_name",
        "price_krw",
    ] {
        assert!(!dumped.contains(gone), "{gone}: {dumped}");
    }
}

// ---------------------------------------------------------------------------
// 세 경로: 응답·저장 결과·활동 기록·실행 요약 + 밖으로 나가는 글
// ---------------------------------------------------------------------------

#[tokio::test]
async fn stub_path_stores_and_returns_no_region() {
    for (with_region, old_app) in CASES {
        let app = TestApp::with_settings(|s| {
            base(s);
            s.ai_menu_mode = "stub".into();
        })
        .await;
        let (token, hh) = seed(&app, with_region).await;
        recommend_and_check(&app, &token, hh, old_app).await;
    }
}

#[tokio::test]
async fn fast_path_sends_no_region_to_the_llm_or_the_search() {
    let mut seen: Option<(Vec<String>, Vec<String>)> = None;
    for (with_region, old_app) in CASES {
        let mut app = TestApp::with_settings(|s| {
            live(s);
            s.ai_menu_pipeline = "fast".into();
            s.gemini_api_key = "gm-test".into();
        })
        .await;
        let fakes = Fakes::new(echoing_output(), Some((900, 100, 1000)));
        let (openai, gemini) = (fakes.openai.clone(), fakes.gemini.clone());
        reconfigure(&mut app, |_| {}, move |s| fakes.services(s));
        let (token, hh) = seed(&app, with_region).await;
        recommend_and_check(&app, &token, hh, old_app).await;

        // 메뉴를 만드는 프롬프트: `요청 조건:` 으로 시작하고 지역·마트 줄이 없다
        let calls = openai.calls();
        assert!(!calls.is_empty());
        for call in &calls {
            assert_no_region_wording("system prompt", &call.system);
            assert_no_region_wording("user prompt", &call.user);
            assert!(call.user.starts_with("요청 조건: "), "{}", call.user);
        }
        // 검색 질의(Gemini): 지역이 없다. Phase 263: 가격 검색을 없애 검색은 레시피 검색 한 번뿐이다
        let searches = gemini.calls();
        assert_eq!(searches.len(), 1, "{searches:?}");
        for call in &searches {
            assert_no_region_wording("gemini prompt", &call.prompt);
            for gone in ["시세", "가격", "쿠팡", "마트"] {
                assert!(!call.prompt.contains(gone), "{gone}: {}", call.prompt);
            }
        }
        // 가구 지역·단골 마트·예전 앱 요청 여부와 상관없이 밖으로 나가는 글은 글자 하나까지 같다
        let now = (
            calls
                .iter()
                .map(|c| format!("{}\n---\n{}", c.system, c.user))
                .collect(),
            searches.iter().map(|c| c.prompt.clone()).collect(),
        );
        match &seen {
            None => seen = Some(now),
            Some(first) => assert_eq!(&now, first),
        }
    }
}

#[tokio::test]
async fn worker_path_sends_no_region_and_ignores_the_workers_region() {
    for (with_region, old_app) in CASES {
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
        let (token, hh) = seed(&app, with_region).await;
        // 워커가 지역(좌표가 붙은 이름표)을 되돌려 써도(예전 워커) 결과에는 고정 값만
        recommend_and_check(&app, &token, hh, old_app).await;
        // 워커 요청: 키는 예전 워커를 위해 남기고(예전 워커는 `resolved_region` 이 문자열이 아니면 422)
        // 값은 고정 값·null
        let calls = worker.calls.lock().unwrap().clone();
        assert_eq!(calls.len(), 1);
        assert_eq!(calls[0]["resolved_region"], NEUTRAL_REGION);
        assert!(calls[0]["preferred_marts"].is_null());
        assert!(calls[0]["request"]["region_override"].is_null());
        assert!(calls[0]["request"]["latitude"].is_null());
        assert!(calls[0]["request"]["longitude"].is_null());
        for key in ["resolved_region", "preferred_marts"] {
            assert!(calls[0].as_object().unwrap().contains_key(key), "{key}");
        }
        assert_no_location("worker request", &calls[0].to_string());
    }
}

// ---------------------------------------------------------------------------
// 전에 저장된 결과
// ---------------------------------------------------------------------------

#[tokio::test]
async fn rows_stored_before_the_change_are_read_without_any_region() {
    let app = TestApp::with_settings(|s| {
        base(s);
        s.ai_menu_mode = "stub".into();
    })
    .await;
    let (token, hh) = seed(&app, true).await;
    let response = recommend_and_check(&app, &token, hh, false).await;
    let id = response["id"].as_i64().unwrap();
    // 전 버전이 저장한 꼴로 바꾼다(지역 이름, 좌표가 붙은 이름표, 좌표만 있는 이름표)
    for old in [REGION, GPS_LABEL, "GPS (37.4979, 127.0276)"] {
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
            assert_no_location(&url, &got.text());
            assert!(
                got.text()
                    .contains(&format!("\"resolved_region\":\"{NEUTRAL_REGION}\"")),
                "{}",
                got.text()
            );
        }
        // 읽기만 한다 — 저장된 행은 그대로다(지우는 것은 `scrub-location-data --apply` 가 한다)
        let kept: Value = serde_json::from_str(&stored(&app, id).await.result_json).unwrap();
        assert_eq!(kept["resolved_region"], old);
    }
}

// ---------------------------------------------------------------------------
// 예전 앱의 가구 지역 설정 API
// ---------------------------------------------------------------------------

#[tokio::test]
async fn household_location_settings_from_old_apps_succeed_but_store_nothing() {
    // Phase 263: 저장된 동네·단골 마트를 지우기로 했다 — 예전 앱의 설정 저장은 성공(200, 가구 응답)하지만
    // 아무것도 저장하지 않고, 두 칸은 언제나 null 로 돌아간다.
    let app = TestApp::with_settings(|s| {
        base(s);
        s.ai_menu_mode = "stub".into();
    })
    .await;
    let (token, hh) = seed(&app, false).await;
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/location-settings"),
            Some(&token),
            json!({"region_name": REGION, "preferred_marts": MARTS}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["id"], hh);
    assert_eq!(r.json()["region_name"], Value::Null);
    assert_eq!(r.json()["preferred_marts"], Value::Null);
    let list = app.get("/api/v1/households", Some(&token)).await;
    assert_eq!(list.json()[0]["region_name"], Value::Null);
    assert_eq!(list.json()[0]["preferred_marts"], Value::Null);
    assert_no_location("PATCH response", &r.text());
    recommend_and_check(&app, &token, hh, true).await;
}
