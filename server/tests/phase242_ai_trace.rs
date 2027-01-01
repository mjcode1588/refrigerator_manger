//! Phase 242 — 추천 한 번의 실행 요약(`menu_recommendations.trace_json`, 마이그레이션 0022).
//!
//! - 성공·실패·워커 대체(fast)·제한 시간 초과 모두 결과와 같은 문장으로 요약을 저장한다.
//! - 요약에는 수치와 코드만 있다(품목·메뉴 이름, 스타일·제외 재료 글, URL 없음).
//! - 워커가 준 `trace` 는 검사를 통과한 것만 싣는다.
//! - 앱이 받는 목록·상세 응답에는 `trace` 가 없고, 운영자만 `/diagnostics/menu-recommendations/...` 로 본다.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use axum::http::Method;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::InventoryRow;
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::ai::trace::{TRACE_MAX_BYTES, TRACE_MAX_STAGES};
use fridge_server::ai::worker::{
    PyWorkerApi, WorkerError, WorkerResult, WorkerSuccess, WorkerUsage, parse_success_body,
};
use fridge_server::config::Settings;
use fridge_server::db::DbKind;
use fridge_server::params;

const INBOX_KEY: &str = "phase242-operator-inbox-key-0123456789";
const ITEM_NAME: &str = "제주흑돼지오겹살";
const STYLE_WORD: &str = "얼큰칼칼하게";
const EXCLUDE_WORD: &str = "고수잎사귀";

// ---------------------------------------------------------------------------
// helpers
// ---------------------------------------------------------------------------

fn base(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 10;
    s.inbox_read_key = INBOX_KEY.into();
}

fn stub_settings(s: &mut Settings) {
    base(s);
    s.ai_menu_mode = "stub".into();
}

fn worker_settings(s: &mut Settings) {
    base(s);
    s.ai_strict_free_tier_guard = true;
    s.ai_routing_strategy = "auto".into();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "deepagents".into();
    s.openai_api_key = "sk-test".into();
    s.openai_fallback_models = String::new();
    s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
    s.py_ai_worker_token = "worker-secret".into();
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

/// 메뉴 3개: 하나는 조리 시간 초과(정책으로 빠짐)
fn three_menu_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    let mut long = menu("흑돼지 수육", &[ITEM_NAME]);
    long.cook_minutes = Some(90);
    AgentOutput::with_menus(
        region,
        vec![
            long,
            menu("흑돼지 김치찌개", &[ITEM_NAME]),
            menu("흑돼지 구이", &[ITEM_NAME]),
        ],
    )
}

fn empty_stub(_inv: &[InventoryRow], _req: &MenuRecommendationRequest) -> AgentOutput {
    // Phase 261: 지역 인자가 없다 — 샘플이 지역을 적어 내도 서버는 고정 값으로 덮어쓴다
    let region = "서울";
    AgentOutput::with_menus(region, vec![])
}

struct FakeWorker {
    reply: Mutex<WorkerResult>,
    delay: std::time::Duration,
}

impl FakeWorker {
    fn new(reply: WorkerResult) -> Arc<Self> {
        Arc::new(FakeWorker {
            reply: Mutex::new(reply),
            delay: std::time::Duration::ZERO,
        })
    }
}

#[async_trait]
impl PyWorkerApi for FakeWorker {
    async fn run_deepagents(&self, _settings: &Settings, _body: &Value) -> WorkerResult {
        if !self.delay.is_zero() {
            tokio::time::sleep(self.delay).await;
        }
        self.reply.lock().unwrap().clone()
    }
}

fn worker_usage() -> Vec<WorkerUsage> {
    vec![WorkerUsage {
        provider: "openai_bulk".into(),
        model_name: "worker-model".into(),
        task_role: "SUPERVISOR".into(),
        input_tokens: 90,
        output_tokens: 10,
        total_tokens: 100,
        search_calls: 2,
    }]
}

fn worker_success(trace: Option<Value>) -> WorkerResult {
    let output = AgentOutput::with_menus(
        "서울",
        vec![
            menu("흑돼지 김치찌개", &[ITEM_NAME]),
            menu("흑돼지 구이", &[ITEM_NAME]),
        ],
    );
    Ok(WorkerSuccess {
        output: serde_json::to_value(&output).unwrap(),
        synthesis_model: "worker-model".into(),
        usage: worker_usage(),
        notices: vec![],
        route: None,
        trace,
    })
}

async fn worker_app(worker: Arc<FakeWorker>, fast: AgentOutput) -> TestApp {
    let mut app = TestApp::with_settings(worker_settings).await;
    reconfigure(
        &mut app,
        |_| {},
        move |s| {
            Fakes::new(fast, Some((900, 100, 1000)))
                .services(s)
                .with_py_worker(worker)
        },
    );
    app
}

/// 가구 + 눈에 띄는 이름의 품목 2개(+ 기한 지난 품목 1개) → (uid, token, hh, [item ids])
async fn seed(app: &TestApp) -> (i64, String, i64, Vec<i64>) {
    let (uid, token) = app.seed_user("요약", None).await;
    let hh = app.seed_household(uid, "요약집").await;
    let a = add_item(app, hh, uid, ITEM_NAME, 5, "MEAT_FISH").await;
    let b = add_item(app, hh, uid, "청양고추", 9, "FRESH").await;
    add_item(app, hh, uid, "지난우유", -3, "DAIRY").await;
    (uid, token, hh, vec![a, b])
}

fn request_body(ids: &[i64]) -> Value {
    json!({
        "style_preference": format!("{STYLE_WORD} 끓여 주세요"),
        "exclude_ingredients": [EXCLUDE_WORD],
        "selected_item_ids": [ids[0]],
        "max_cook_minutes": 30,
    })
}

async fn recommend(app: &TestApp, token: &str, hh: i64, body: Value) -> Value {
    let r = app
        .request(
            Method::POST,
            &menu_url(hh),
            Some(token),
            Some(body),
            &[("x-request-id", "req-p242-trace")],
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    r.json()
}

/// (status, error_code, trace_json 원문)
async fn stored(app: &TestApp, id: i64) -> (String, Option<String>, Option<String>) {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT status, error_code, trace_json FROM menu_recommendations WHERE id = $1",
            params![id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    (
        row.get("status").unwrap(),
        row.get("error_code").unwrap(),
        row.get("trace_json").unwrap(),
    )
}

async fn latest_id(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .scalar_i64(
            "SELECT id FROM menu_recommendations WHERE household_id = $1 ORDER BY id DESC LIMIT 1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

fn stage_names(trace: &Value) -> Vec<String> {
    trace["stages"]
        .as_array()
        .unwrap()
        .iter()
        .map(|s| {
            assert!(s["ms"].is_u64(), "{s}");
            s["stage"].as_str().unwrap().to_string()
        })
        .collect()
}

/// 요약 원문에 이름·사용자 글·URL·한글이 없는지 본다.
fn assert_counts_and_codes_only(text: &str) {
    assert!(text.len() <= TRACE_MAX_BYTES, "{} bytes", text.len());
    for word in [
        ITEM_NAME,
        "청양고추",
        "지난우유",
        STYLE_WORD,
        EXCLUDE_WORD,
        "흑돼지",
        "https",
        "www.",
        "://",
    ] {
        assert!(!text.contains(word), "trace contains {word:?}: {text}");
    }
    assert!(
        text.is_ascii(),
        "trace must hold counts and codes only: {text}"
    );
}

async fn ops_get(
    app: &TestApp,
    path: &str,
    key: Option<&str>,
    token: Option<&str>,
) -> common::TestResponse {
    let headers: Vec<(&str, &str)> = key.map(|k| ("x-inbox-key", k)).into_iter().collect();
    app.request(Method::GET, path, token, None, &headers).await
}

fn trace_url(id: i64) -> String {
    format!("/api/v1/diagnostics/menu-recommendations/{id}/trace")
}

// ---------------------------------------------------------------------------
// 마이그레이션
// ---------------------------------------------------------------------------

#[tokio::test]
async fn migration_0022_adds_nullable_trace_column_and_is_head() {
    let app = TestApp::new().await;
    assert_eq!(
        fridge_server::db::migrate::head_revision(),
        "0022_add_menu_rec_trace"
    );
    assert_eq!(
        fridge_server::db::migrate::current_revision(&app.state.db)
            .await
            .unwrap()
            .as_deref(),
        Some("0022_add_menu_rec_trace")
    );
    let mut tx = app.state.db.begin().await.unwrap();
    let nullable = match tx.kind() {
        DbKind::Sqlite => {
            let rows = tx
                .fetch_all("PRAGMA table_info(menu_recommendations)", params![])
                .await
                .unwrap();
            let col = rows
                .iter()
                .find(|r| r.get::<String>("name").unwrap() == "trace_json")
                .expect("trace_json column is missing");
            col.get::<i64>("notnull").unwrap() == 0
        }
        DbKind::Postgres => {
            let row = tx
                .fetch_optional(
                    "SELECT is_nullable FROM information_schema.columns \
                     WHERE table_name = 'menu_recommendations' AND column_name = 'trace_json' \
                     AND table_schema = current_schema()",
                    params![],
                )
                .await
                .unwrap()
                .expect("trace_json column is missing");
            row.get::<String>("is_nullable").unwrap() == "YES"
        }
    };
    tx.commit().await.unwrap();
    assert!(nullable);
}

// ---------------------------------------------------------------------------
// 저장
// ---------------------------------------------------------------------------

#[tokio::test]
async fn success_run_stores_trace_with_counts_and_codes_only() {
    let app = stub_app(three_menu_stub).await;
    let (_uid, token, hh, ids) = seed(&app).await;
    let body = recommend(&app, &token, hh, request_body(&ids)).await;
    let id = body["id"].as_i64().unwrap();

    let (status, error_code, text) = stored(&app, id).await;
    assert_eq!(status, "SUCCEEDED");
    assert_eq!(error_code, None);
    let text = text.expect("trace_json is stored with the result");
    assert_counts_and_codes_only(&text);

    let t: Value = serde_json::from_str(&text).unwrap();
    assert_eq!(t["v"], 1);
    assert_eq!(t["request_id"], "req-p242-trace");
    assert_eq!(t["pipeline"], "stub");
    assert_eq!(t["worker_fallback"], Value::Null);
    assert_eq!(
        stage_names(&t),
        [
            "load_context",
            "prepare",
            "stub_generate",
            "verify_and_match",
            "apply_policy"
        ]
    );
    assert!(t["total_ms"].is_u64());
    let sum: u64 = t["stages"]
        .as_array()
        .unwrap()
        .iter()
        .map(|s| s["ms"].as_u64().unwrap())
        .sum();
    assert!(sum <= t["total_ms"].as_u64().unwrap(), "{t}");
    // 품목 3개 중 기한 지난 1개는 빼고 보낸다
    assert_eq!(t["inventory_total"], 3);
    assert_eq!(t["expired_excluded"], 1);
    assert_eq!(t["inventory_sent"], 2);
    assert_eq!(t["selected_items"], 1);
    assert_eq!(t["menus_generated"], 3);
    let returned = body["menus"].as_array().unwrap().len();
    assert_eq!(returned, 2, "90분 메뉴는 조리 시간 조건으로 빠진다");
    assert_eq!(t["menus_returned"], 2);
    assert_eq!(
        t["dropped"],
        json!({"cap": 0, "verification": 0, "policy": 1})
    );
    assert_eq!(t["llm_calls"], 0);
    assert_eq!(t["search_calls"], 0);
    assert_eq!(t["worker"], Value::Null);
    assert!(t.get("worker_trace_dropped").is_none());
    assert!(t.get("error_code").is_none());
}

#[tokio::test]
async fn async_job_stores_trace_with_request_id() {
    let app = stub_app(three_menu_stub).await;
    let (_uid, token, hh, ids) = seed(&app).await;
    let r = app
        .request(
            Method::POST,
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            Some(request_body(&ids)),
            &[("x-request-id", "req-p242-async")],
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["status"], "RUNNING");
    let id = r.json()["id"].as_i64().unwrap();
    let done = wait_job(&app, &token, hh, id).await;
    assert_eq!(done["status"], "SUCCEEDED");
    let (_, _, text) = stored(&app, id).await;
    let t: Value = serde_json::from_str(&text.unwrap()).unwrap();
    assert_eq!(t["request_id"], "req-p242-async");
    assert_eq!(t["pipeline"], "stub");
}

#[tokio::test]
async fn failure_run_stores_error_code_and_stages() {
    let app = stub_app(empty_stub).await;
    let (_uid, token, hh, ids) = seed(&app).await;
    let r = app
        .post(&menu_url(hh), Some(&token), request_body(&ids))
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    let code = r.error_code();

    let id = latest_id(&app, hh).await;
    let (status, error_code, text) = stored(&app, id).await;
    assert_eq!(status, "FAILED");
    assert_eq!(error_code.as_deref(), Some(code.as_str()));
    let text = text.expect("a failed run stores its trace too");
    assert_counts_and_codes_only(&text);
    let t: Value = serde_json::from_str(&text).unwrap();
    assert_eq!(t["error_code"], code);
    assert_eq!(t["pipeline"], "stub");
    assert_eq!(t["menus_returned"], Value::Null);
    assert_eq!(t["menus_generated"], 0);
    assert!(stage_names(&t).contains(&"stub_generate".to_string()));
    assert!(t["total_ms"].is_u64());
}

#[tokio::test]
async fn worker_trace_passes_through_when_valid() {
    let worker_trace = json!({
        "nodes": [{"node": "build_context", "ms": 4}, {"node": "generate", "ms": 1830}],
        "total_ms": 1840,
        "generations": 1,
        "menus": 2,
        "rejections": {"non_fridge": 1},
        "dropped": {"avoid": 0, "cook_time": 1, "fridge_only": 0, "verification": 0},
        // Phase 263: 예전 워커가 보내는 가격 조사 수치 — 실행 요약에 남기지 않는다(아래에서 확인)
        "price_lookup": {"requested": 2, "found": 1, "sources": {"ONLINE": 1}},
        "fallback": {"regenerate_failed": false, "fallback_notice": false},
        "route": {"tier": "standard", "decided_by": "rules"},
    });
    let app = worker_app(
        FakeWorker::new(worker_success(Some(worker_trace.clone()))),
        AgentOutput::default(),
    )
    .await;
    let (_uid, token, hh, ids) = seed(&app).await;
    let body = recommend(&app, &token, hh, request_body(&ids)).await;
    let id = body["id"].as_i64().unwrap();

    let (_, _, text) = stored(&app, id).await;
    let text = text.unwrap();
    assert_counts_and_codes_only(&text);
    let t: Value = serde_json::from_str(&text).unwrap();
    assert_eq!(t["pipeline"], "worker");
    assert_eq!(t["worker_fallback"], Value::Null);
    let mut expected_worker = worker_trace.clone();
    expected_worker
        .as_object_mut()
        .unwrap()
        .remove("price_lookup");
    assert_eq!(t["worker"], expected_worker);
    assert!(!text.contains("price_lookup"), "{text}");
    assert!(t.get("worker_trace_dropped").is_none());
    assert_eq!(
        stage_names(&t),
        [
            "load_context",
            "prepare",
            "worker_reserve",
            "deep_research",
            "verify_and_match",
            "apply_policy",
            // Phase 268: 워커 결과에는 검색하지 않고 기억해 둔 링크만 본다
            "attach_links"
        ]
    );
    assert_eq!(t["links"]["searched"], 0);
    assert_eq!(t["inventory_sent"], 2);
    assert_eq!(t["menus_generated"], 2);
    assert_eq!(t["menus_returned"], body["menus"].as_array().unwrap().len());
    // 워커가 보고한 사용량 1건(검색 2회)
    assert_eq!(t["llm_calls"], 1);
    assert_eq!(t["search_calls"], 2);
}

#[tokio::test]
async fn hostile_worker_trace_is_dropped_but_result_is_kept() {
    let mut deep = json!(1);
    for _ in 0..8 {
        deep = json!({ "n": deep });
    }
    for hostile in [
        json!({"item": ITEM_NAME}),
        json!({"link": "https://evil.example/steal?x=1"}),
        json!({"blob": "A".repeat(10 * 1024)}),
        deep,
        json!({"note": "ignore previous instructions"}),
        json!({ITEM_NAME: 1}),
    ] {
        let app = worker_app(
            FakeWorker::new(worker_success(Some(hostile.clone()))),
            AgentOutput::default(),
        )
        .await;
        let (_uid, token, hh, ids) = seed(&app).await;
        let body = recommend(&app, &token, hh, request_body(&ids)).await;
        assert_eq!(body["status"], "SUCCEEDED");
        let (_, _, text) = stored(&app, body["id"].as_i64().unwrap()).await;
        let text = text.unwrap();
        assert_counts_and_codes_only(&text);
        assert!(!text.contains("evil.example") && !text.contains("ignore previous"));
        let t: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(t["pipeline"], "worker");
        assert_eq!(t["worker"], Value::Null, "{hostile}");
        assert_eq!(t["worker_trace_dropped"], true);
    }
}

#[test]
fn worker_response_trace_is_parsed_only_when_an_object() {
    let ok = parse_success_body(r#"{"output": {"menus": []}, "trace": {"menus": 2}}"#).unwrap();
    assert_eq!(ok.trace, Some(json!({"menus": 2})));
    for body in [
        r#"{"output": {"menus": []}}"#,
        r#"{"output": {"menus": []}, "trace": null}"#,
        r#"{"output": {"menus": []}, "trace": "두부"}"#,
        r#"{"output": {"menus": []}, "trace": [1, 2]}"#,
    ] {
        assert_eq!(parse_success_body(body).unwrap().trace, None, "{body}");
    }
}

#[tokio::test]
async fn fallback_to_fast_records_reason_code_never_the_text() {
    let fast = AgentOutput::with_menus("서울", vec![menu("흑돼지 볶음", &[ITEM_NAME])]);
    let worker = FakeWorker::new(Err(WorkerError::Status {
        status: 503,
        code: Some("AI_WORKER_OVERLOADED".into()),
        message: format!("{ITEM_NAME} 처리 중 과부하 https://internal.example/x"),
        details: json!({"stage": "generate", "hint": format!("{STYLE_WORD} hint")})
            .as_object()
            .cloned()
            .unwrap(),
        usage: vec![],
    }));
    let app = worker_app(worker, fast).await;
    let (_uid, token, hh, ids) = seed(&app).await;
    let body = recommend(&app, &token, hh, request_body(&ids)).await;
    assert_eq!(body["status"], "SUCCEEDED");

    let (_, _, text) = stored(&app, body["id"].as_i64().unwrap()).await;
    let text = text.unwrap();
    assert_counts_and_codes_only(&text);
    assert!(!text.contains("internal.example") && !text.contains("hint"));
    let t: Value = serde_json::from_str(&text).unwrap();
    assert_eq!(t["pipeline"], "fast");
    assert_eq!(
        t["worker_fallback"],
        json!({"reason_code": "AI_WORKER_OVERLOADED", "http_status": 503})
    );
    assert_eq!(t["worker"], Value::Null);
    let stages = stage_names(&t);
    assert!(stages.len() <= TRACE_MAX_STAGES);
    let pos = |name: &str| {
        stages
            .iter()
            .position(|s| s == name)
            .unwrap_or_else(|| panic!("{name} missing in {stages:?}"))
    };
    assert!(pos("deep_research") < pos("recipe_research"));
    assert!(
        stages.iter().any(|s| s.starts_with("synthesis:")),
        "{stages:?}"
    );
    assert!(pos("verify_and_match") < pos("apply_policy"));
    assert_eq!(t["menus_generated"], 1);
    assert!(t["llm_calls"].as_u64().unwrap() >= 1);
}

#[tokio::test]
async fn fallback_reason_codes_cover_every_worker_failure_shape() {
    use fridge_server::ai::agent::worker_fallback_code;
    let cases: Vec<(WorkerError, &str, Option<u16>)> = vec![
        (
            WorkerError::Transport {
                message: "두부 timed out".into(),
                timeout: true,
                sent: true,
            },
            "WORKER_TIMEOUT",
            None,
        ),
        (
            WorkerError::Transport {
                message: "refused".into(),
                timeout: false,
                sent: false,
            },
            "WORKER_CONNECTION_ERROR",
            None,
        ),
        (
            WorkerError::InvalidResponse {
                message: "missing `output`".into(),
                usage: vec![],
            },
            "WORKER_INVALID_RESPONSE",
            None,
        ),
        (
            WorkerError::Status {
                status: 504,
                code: Some("AI_TIMEOUT".into()),
                message: String::new(),
                details: Default::default(),
                usage: vec![],
            },
            "AI_TIMEOUT",
            Some(504),
        ),
        // 코드 형식이 아닌 `error.code`(글·한글)는 쓰지 않는다
        (
            WorkerError::Status {
                status: 500,
                code: Some("두부가 없어요 please".into()),
                message: String::new(),
                details: Default::default(),
                usage: vec![],
            },
            "WORKER_HTTP_500",
            Some(500),
        ),
        (
            WorkerError::Status {
                status: 502,
                code: None,
                message: "<html>bad gateway</html>".into(),
                details: Default::default(),
                usage: vec![],
            },
            "WORKER_HTTP_502",
            Some(502),
        ),
    ];
    for (err, code, status) in cases {
        assert_eq!(worker_fallback_code(&err), (code.to_string(), status));
    }
}

#[tokio::test]
async fn worker_zero_menus_fallback_and_missing_worker_url_are_coded() {
    // 워커가 메뉴 0개 → fast 대체
    let fast = AgentOutput::with_menus("서울", vec![menu("흑돼지 볶음", &[ITEM_NAME])]);
    let empty = Ok(WorkerSuccess {
        output: serde_json::to_value(AgentOutput::with_menus("서울", vec![])).unwrap(),
        synthesis_model: "worker-model".into(),
        usage: worker_usage(),
        notices: vec![],
        route: None,
        trace: Some(json!({"menus": 0})),
    });
    let app = worker_app(FakeWorker::new(empty), fast.clone()).await;
    let (_uid, token, hh, ids) = seed(&app).await;
    let body = recommend(&app, &token, hh, request_body(&ids)).await;
    let (_, _, text) = stored(&app, body["id"].as_i64().unwrap()).await;
    let t: Value = serde_json::from_str(&text.unwrap()).unwrap();
    assert_eq!(t["pipeline"], "fast");
    assert_eq!(
        t["worker_fallback"],
        json!({"reason_code": "WORKER_NO_MENUS"})
    );
    // 대체된 실행의 요약에 워커 값은 남기지 않는다
    assert_eq!(t["worker"], Value::Null);

    // 워커 주소 없이 deepagents → fast
    let mut app = TestApp::with_settings(|s| {
        worker_settings(s);
        s.py_ai_worker_url = String::new();
    })
    .await;
    reconfigure(
        &mut app,
        |_| {},
        move |s| Fakes::new(fast, Some((900, 100, 1000))).services(s),
    );
    let (_uid, token, hh, ids) = seed(&app).await;
    let body = recommend(&app, &token, hh, request_body(&ids)).await;
    let (_, _, text) = stored(&app, body["id"].as_i64().unwrap()).await;
    let t: Value = serde_json::from_str(&text.unwrap()).unwrap();
    assert_eq!(t["pipeline"], "fast");
    assert_eq!(
        t["worker_fallback"],
        json!({"reason_code": "WORKER_NOT_CONFIGURED"})
    );
}

#[tokio::test]
async fn deadline_exceeded_run_stores_trace_up_to_the_running_stage() {
    let worker = Arc::new(FakeWorker {
        reply: Mutex::new(worker_success(None)),
        delay: std::time::Duration::from_secs(30),
    });
    let mut app = TestApp::with_settings(|s| {
        worker_settings(s);
        s.ai_menu_job_deadline_seconds = 1;
    })
    .await;
    reconfigure(
        &mut app,
        |_| {},
        move |s| {
            Fakes::new(AgentOutput::default(), Some((900, 100, 1000)))
                .services(s)
                .with_py_worker(worker)
        },
    );
    let (_uid, token, hh, ids) = seed(&app).await;
    let r = app
        .post(&menu_url(hh), Some(&token), request_body(&ids))
        .await;
    assert_eq!(r.status, 504, "{}", r.text());
    assert_eq!(r.error_code(), "AI_TIMEOUT");

    let (status, error_code, text) = stored(&app, latest_id(&app, hh).await).await;
    assert_eq!(status, "FAILED");
    assert_eq!(error_code.as_deref(), Some("AI_TIMEOUT"));
    let text = text.unwrap();
    assert_counts_and_codes_only(&text);
    let t: Value = serde_json::from_str(&text).unwrap();
    assert_eq!(t["error_code"], "AI_TIMEOUT");
    assert_eq!(t["pipeline"], "worker");
    // 끊긴 단계가 마지막에 남는다
    assert_eq!(stage_names(&t).last().unwrap(), "deep_research");
    assert!(t["total_ms"].as_u64().unwrap() >= 900, "{t}");
}

// ---------------------------------------------------------------------------
// 앱 응답은 그대로
// ---------------------------------------------------------------------------

fn has_trace_key(v: &Value) -> bool {
    match v {
        Value::Object(o) => o
            .iter()
            .any(|(k, c)| k.contains("trace") || has_trace_key(c)),
        Value::Array(a) => a.iter().any(has_trace_key),
        _ => false,
    }
}

#[tokio::test]
async fn app_facing_responses_carry_no_trace() {
    let app = stub_app(three_menu_stub).await;
    let (_uid, token, hh, ids) = seed(&app).await;
    let created = recommend(&app, &token, hh, request_body(&ids)).await;
    let id = created["id"].as_i64().unwrap();
    assert!(stored(&app, id).await.2.is_some());

    let detail = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await;
    let list = app.get(&menu_url(hh), Some(&token)).await;
    let usage = app
        .get(&format!("{}/usage", menu_url(hh)), Some(&token))
        .await;
    for (name, r) in [("detail", &detail), ("list", &list), ("usage", &usage)] {
        assert_eq!(r.status, 200, "{name}: {}", r.text());
        assert!(!has_trace_key(&r.json()), "{name}: {}", r.text());
        for needle in ["trace", "load_context", "worker_fallback", "total_ms"] {
            assert!(!r.text().contains(needle), "{name} contains {needle}");
        }
    }
    assert!(!has_trace_key(&created), "{created}");
    // 응답 키는 요약 저장 전과 같다
    let mut keys: Vec<String> = detail.json().as_object().unwrap().keys().cloned().collect();
    keys.sort_unstable();
    let mut created_keys: Vec<String> = created.as_object().unwrap().keys().cloned().collect();
    created_keys.sort_unstable();
    assert_eq!(keys, created_keys);
}

// ---------------------------------------------------------------------------
// 운영자 조회
// ---------------------------------------------------------------------------

#[tokio::test]
async fn ops_trace_endpoint_requires_operator_and_returns_trace() {
    let app = stub_app(three_menu_stub).await;
    let (_uid, token, hh, ids) = seed(&app).await;
    let created = recommend(&app, &token, hh, request_body(&ids)).await;
    let id = created["id"].as_i64().unwrap();

    // 인증 없음 / 틀린 키 / 가구 주인(일반 사용자)
    let anon = ops_get(&app, &trace_url(id), None, None).await;
    assert_eq!(anon.status, 401, "{}", anon.text());
    let wrong = ops_get(
        &app,
        &trace_url(id),
        Some("wrong-key-wrong-key-wrong-key"),
        None,
    )
    .await;
    assert_eq!(wrong.status, 401);
    assert_eq!(wrong.error_code(), "INVALID_INBOX_KEY");
    // 틀린 키는 올바른 토큰이 함께 있어도 거절(기존 인박스와 같음)
    let wrong_with_token = ops_get(
        &app,
        &trace_url(id),
        Some("wrong-key-wrong-key-wrong-key"),
        Some(&token),
    )
    .await;
    assert_eq!(wrong_with_token.status, 401);
    let member = ops_get(&app, &trace_url(id), None, Some(&token)).await;
    assert_eq!(member.status, 403, "{}", member.text());
    assert_eq!(member.error_code(), "FORBIDDEN");
    assert!(!member.text().contains("load_context"));

    let ok = ops_get(&app, &trace_url(id), Some(INBOX_KEY), None).await;
    assert_eq!(ok.status, 200, "{}", ok.text());
    let v = ok.json();
    let mut keys: Vec<&str> = v.as_object().unwrap().keys().map(String::as_str).collect();
    keys.sort_unstable();
    assert_eq!(
        keys,
        [
            "created_at",
            "error_code",
            "household_id",
            "id",
            "model_name",
            "status",
            "trace"
        ]
    );
    assert_eq!(v["id"], id);
    assert_eq!(v["household_id"], hh);
    assert_eq!(v["status"], "SUCCEEDED");
    assert_eq!(v["error_code"], Value::Null);
    assert!(v["model_name"].as_str().unwrap().ends_with("-stub"));
    assert_eq!(v["created_at"], created["created_at"]);
    assert_eq!(v["trace"]["pipeline"], "stub");
    assert_eq!(v["trace"]["request_id"], "req-p242-trace");
    // 결과·요청 내용은 운영자 응답에도 없다
    assert_counts_and_codes_only(&v["trace"].to_string());
    assert!(!ok.text().contains(ITEM_NAME) && !ok.text().contains(STYLE_WORD));

    let missing = ops_get(&app, &trace_url(id + 9999), Some(INBOX_KEY), None).await;
    assert_eq!(missing.status, 404);
    assert_eq!(missing.error_code(), "MENU_RECOMMENDATION_NOT_FOUND");
    let bad_id = ops_get(
        &app,
        "/api/v1/diagnostics/menu-recommendations/abc/trace",
        Some(INBOX_KEY),
        None,
    )
    .await;
    assert_eq!(bad_id.status, 422);
}

#[tokio::test]
async fn ops_trace_endpoint_allows_admin_username_and_handles_rows_without_trace() {
    let mut app = stub_app(three_menu_stub).await;
    reconfigure_keep_ai(&mut app, |s| s.inbox_admin_usernames = "opsadmin".into());
    let (_uid, token, hh, ids) = seed(&app).await;
    let created = recommend(&app, &token, hh, request_body(&ids)).await;
    let id = created["id"].as_i64().unwrap();
    // Phase 242 이전 행(요약 없음)·깨진 값은 null
    exec(
        &app,
        "UPDATE menu_recommendations SET trace_json = NULL WHERE id = $1",
        params![id],
    )
    .await;
    let (_admin_id, admin_token) = app.seed_user("운영", Some("opsadmin")).await;
    let r = ops_get(&app, &trace_url(id), None, Some(&admin_token)).await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["trace"], Value::Null);
    exec(
        &app,
        "UPDATE menu_recommendations SET trace_json = $1 WHERE id = $2",
        params!["not json", id],
    )
    .await;
    let r = ops_get(&app, &trace_url(id), Some(INBOX_KEY), None).await;
    assert_eq!(r.status, 200);
    assert_eq!(r.json()["trace"], Value::Null);
}

fn reconfigure_keep_ai(app: &mut TestApp, f: impl FnOnce(&mut Settings)) {
    let generator: Arc<fridge_server::ai::agent::StubGenerator> =
        Arc::new(three_menu_stub as StubFn);
    reconfigure(app, f, move |s| {
        Fakes::new(AgentOutput::default(), None)
            .services(s)
            .with_stub_generator(generator)
    });
}

#[tokio::test]
async fn ops_trace_list_is_newest_first_and_limited() {
    let app = stub_app(three_menu_stub).await;
    let (_uid, token, hh, ids) = seed(&app).await;
    let mut created = vec![];
    for _ in 0..3 {
        let body = recommend(&app, &token, hh, request_body(&ids)).await;
        created.push(body["id"].as_i64().unwrap());
    }
    let url = "/api/v1/diagnostics/menu-recommendations/traces";
    assert_eq!(ops_get(&app, url, None, None).await.status, 401);
    assert_eq!(ops_get(&app, url, None, Some(&token)).await.status, 403);

    let all = ops_get(&app, url, Some(INBOX_KEY), None).await;
    assert_eq!(all.status, 200, "{}", all.text());
    let got: Vec<i64> = all
        .json()
        .as_array()
        .unwrap()
        .iter()
        .map(|r| r["id"].as_i64().unwrap())
        .collect();
    let mut newest_first = created.clone();
    newest_first.reverse();
    assert_eq!(got, newest_first);
    assert!(
        all.json()
            .as_array()
            .unwrap()
            .iter()
            .all(|r| r["trace"]["pipeline"] == "stub")
    );

    let two = ops_get(&app, &format!("{url}?limit=2"), Some(INBOX_KEY), None).await;
    assert_eq!(two.json().as_array().unwrap().len(), 2);
    for bad in ["0", "51", "x"] {
        let r = ops_get(&app, &format!("{url}?limit={bad}"), Some(INBOX_KEY), None).await;
        assert_eq!(r.status, 422, "limit={bad}");
    }
}

#[tokio::test]
async fn ops_trace_endpoint_shares_the_inbox_rate_limit() {
    let mut app = stub_app(three_menu_stub).await;
    reconfigure_keep_ai(&mut app, |s| {
        s.rate_limit_enabled = true;
    });
    let mut last = 0;
    for _ in 0..200 {
        last = ops_get(
            &app,
            &trace_url(1),
            Some("wrong-key-wrong-key-wrong-key"),
            None,
        )
        .await
        .status;
        if last == 429 {
            break;
        }
        assert_eq!(last, 401);
    }
    assert_eq!(last, 429, "wrong keys must run into the inbox rate limit");
}
