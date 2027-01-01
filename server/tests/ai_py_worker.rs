//! Phase 26: `deepagents` 파이프라인 Python AI 워커 위임 테스트.
//!
//! - 가짜 워커(`PyWorkerApi`) 주입: 성공 시 사용량 기록·model_name·검증, 실패 시 fast 폴백,
//!   인증 오류/NO_FRIDGE_ONLY_MENU_FOUND 비폴백, 요청 JSON 계약, URL 미설정 시 fast, `/status` 실효값.
//! - HTTP 구현(`HttpPyWorker`): 로컬 목 서버로 경로·`X-Worker-Token`·타임아웃·오류 본문 검증.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use async_trait::async_trait;
use serde_json::{Value, json};

use ai_support::*;
use common::TestApp;
use fridge_server::ai::agent::{
    DEEPAGENTS_PROGRESS, HouseholdInfo, InventoryItem, ProgressSink, generate_menu_recommendation,
};
use fridge_server::ai::quota::{
    AiUsageContext, BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK, MemoryUsageStore, ReservationRegistry,
    TASK_DECISION, TASK_TIMEOUT_ESTIMATE, UsageEntry,
};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, MissingIngredient, RecommendedMenu,
};
use fridge_server::ai::worker::{
    HttpPyWorker, PyWorkerApi, WorkerError, WorkerResult, WorkerSuccess, WorkerUsage,
};
use fridge_server::config::Settings;
use fridge_server::error::AppResult;
use fridge_server::time::{today_kst, utc_now};

const SYNTH_MODEL: &str = "gpt-5.6-luna-worker";

// ---------------------------------------------------------------------------
// Fakes / helpers
// ---------------------------------------------------------------------------

struct FakeWorker {
    calls: Mutex<Vec<Value>>,
    reply: Mutex<WorkerResult>,
}

impl FakeWorker {
    fn new(reply: WorkerResult) -> Arc<Self> {
        Arc::new(FakeWorker {
            calls: Mutex::new(vec![]),
            reply: Mutex::new(reply),
        })
    }
    fn calls(&self) -> Vec<Value> {
        self.calls.lock().unwrap().clone()
    }
}

#[async_trait]
impl PyWorkerApi for FakeWorker {
    async fn run_deepagents(&self, _settings: &Settings, body: &Value) -> WorkerResult {
        self.calls.lock().unwrap().push(body.clone());
        self.reply.lock().unwrap().clone()
    }
}

#[derive(Default)]
struct Stages(Mutex<Vec<String>>);

#[async_trait]
impl ProgressSink for Stages {
    async fn update(&self, stage: &str) {
        self.0.lock().unwrap().push(stage.into());
    }
}

fn deep_settings(f: impl FnOnce(&mut Settings)) -> Arc<Settings> {
    let mut s = Settings::for_tests();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "deepagents".into();
    s.openai_api_key = "sk-test-dummy".into();
    s.openai_fallback_models = String::new();
    s.ai_strict_free_tier_guard = true;
    s.ai_routing_strategy = "auto".into();
    s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
    s.py_ai_worker_token = "worker-secret".into();
    f(&mut s);
    Arc::new(s)
}

fn item(id: i64, name: &str, category: &str, unit: &str, days: Option<i64>) -> InventoryItem {
    InventoryItem {
        id,
        name: name.into(),
        category: category.into(),
        quantity: 1.0,
        unit: unit.into(),
        expiry_date: days.map(|d| today_kst() + chrono::Duration::days(d)),
        memo: None,
        ..Default::default()
    }
}

fn items() -> Vec<InventoryItem> {
    vec![
        item(101, "돼지고기 앞다리살", "MEAT_FISH", "팩", Some(1)),
        item(102, "배추김치", "FRESH", "포기", Some(7)),
    ]
}

// Phase 261: 가구 지역·단골 마트 칸이 없다(AI 경로가 읽지 않는다)
fn household() -> HouseholdInfo {
    HouseholdInfo::default()
}

fn avail(name: &str, id: Option<i64>) -> AvailableIngredient {
    AvailableIngredient {
        matched_item_id: id,
        ..AvailableIngredient::named(name)
    }
}

/// 워커가 돌려주는 (검증 전) 출력: id 미매칭 재료, 위험한 URL, 엉뚱한 지역.
fn worker_output() -> AgentOutput {
    AgentOutput::with_menus(
        "엉뚱한 지역",
        vec![RecommendedMenu {
            recipe_url: Some("javascript:alert(1)".into()),
            available_ingredients: vec![avail("배추김치", None), avail("돼지고기 앞다리살", None)],
            missing_ingredients: vec![MissingIngredient::named("두부")],
            ..RecommendedMenu::new("워커 김치찌개", "딥리서치 결과")
        }],
    )
}

fn fast_output() -> AgentOutput {
    AgentOutput::with_menus(
        "대한민국",
        vec![RecommendedMenu {
            available_ingredients: vec![avail("배추김치", Some(102))],
            ..RecommendedMenu::new("fast 김치볶음밥", "fast 결과")
        }],
    )
}

fn usage(provider: &str, model: &str, role: &str, total: i64, search: i64) -> WorkerUsage {
    WorkerUsage {
        provider: provider.into(),
        model_name: model.into(),
        task_role: role.into(),
        input_tokens: total - 10,
        output_tokens: 10,
        total_tokens: total,
        search_calls: search,
    }
}

fn success(output: Value, usage: Vec<WorkerUsage>, notices: Vec<&str>) -> WorkerResult {
    Ok(WorkerSuccess {
        output,
        synthesis_model: SYNTH_MODEL.into(),
        usage,
        notices: notices.into_iter().map(String::from).collect(),
        route: None,
        trace: None,
    })
}

fn status_err(
    status: u16,
    code: Option<&str>,
    details: Value,
    usage: Vec<WorkerUsage>,
) -> WorkerResult {
    Err(WorkerError::Status {
        status,
        code: code.map(String::from),
        message: "워커 오류".into(),
        details: details.as_object().cloned().unwrap_or_default(),
        usage,
    })
}

struct Run {
    result: AppResult<(AgentOutput, String)>,
    ctx: AiUsageContext,
    store: Arc<MemoryUsageStore>,
    fakes: Fakes,
    worker: Arc<FakeWorker>,
    stages: Vec<String>,
}

async fn run_with(
    settings: Arc<Settings>,
    reply: WorkerResult,
    request: MenuRecommendationRequest,
    seed: Vec<UsageEntry>,
) -> Run {
    run_with_household(settings, reply, request, seed, household()).await
}

async fn run_with_household(
    settings: Arc<Settings>,
    reply: WorkerResult,
    request: MenuRecommendationRequest,
    seed: Vec<UsageEntry>,
    household: HouseholdInfo,
) -> Run {
    let fakes = Fakes::new(fast_output(), Some((900, 100, 1000)));
    let worker = FakeWorker::new(reply);
    let svc = fakes
        .services(settings.clone())
        .with_py_worker(worker.clone());
    let store = Arc::new(MemoryUsageStore::new(seed));
    let mut ctx = AiUsageContext::new(
        settings.clone(),
        store.clone(),
        Arc::new(ReservationRegistry::default()),
        request.provider_preference.as_deref(),
    );
    ctx.household_id = Some(7);
    ctx.recommendation_id = Some(42);
    let stages = Stages::default();
    let result = generate_menu_recommendation(
        &svc,
        &household,
        &items(),
        &request,
        Some(&stages),
        &mut ctx,
    )
    .await;
    assert!(
        ctx.reservations.is_empty().await,
        "reservations must be released"
    );
    let stages = stages.0.lock().unwrap().clone();
    Run {
        result,
        ctx,
        store,
        fakes,
        worker,
        stages,
    }
}

async fn run(settings: Arc<Settings>, reply: WorkerResult) -> Run {
    run_with(
        settings,
        reply,
        MenuRecommendationRequest::default(),
        vec![],
    )
    .await
}

fn to_value(o: &AgentOutput) -> Value {
    serde_json::from_str(&o.to_json_string()).unwrap()
}

// ---------------------------------------------------------------------------
// 성공 경로
// ---------------------------------------------------------------------------

#[tokio::test]
async fn worker_success_records_usage_verifies_output_and_uses_synthesis_model() {
    let s = deep_settings(|_| {});
    let r = run(
        s.clone(),
        success(
            to_value(&worker_output()),
            vec![
                usage(BUCKET_OPENAI_BULK, "gpt-5.6-luna", "supervisor", 1500, 0),
                usage(
                    BUCKET_GEMINI_FREE,
                    "gemini-3.8-flash",
                    "RECIPE_RESEARCH",
                    600,
                    1,
                ),
            ],
            vec!["워커 안내 문구"],
        ),
    )
    .await;
    let (out, model) = r.result.unwrap();

    // model_name = 워커 synthesis_model, fast 파이프라인(OpenAI) 은 호출되지 않음
    assert_eq!(model, SYNTH_MODEL);
    assert_eq!(r.ctx.synthesis_model.as_deref(), Some(SYNTH_MODEL));
    assert!(r.fakes.openai.calls().is_empty());
    assert_eq!(r.worker.calls().len(), 1);
    assert_eq!(
        r.stages.first().map(String::as_str),
        Some(DEEPAGENTS_PROGRESS)
    );

    // Rust verify_and_match_output 수행: 재고 재매칭, 위험 URL 제거, 지역 덮어쓰기
    // Phase 261: 워커가 적어 온 지역 대신 고정 값
    assert_eq!(out.resolved_region, "대한민국");
    let menu = &out.menus[0];
    assert_eq!(menu.recipe_url, None);
    let ids: Vec<Option<i64>> = menu
        .available_ingredients
        .iter()
        .map(|a| a.matched_item_id)
        .collect();
    assert_eq!(ids, vec![Some(102), Some(101)]);
    assert_eq!(menu.available_ingredients[1].days_until_expiry, Some(1));
    // 워커 notices 병합
    assert_eq!(out.fallback_notice.as_deref(), Some("워커 안내 문구"));

    // 사용량 기록 (ai_usage_logs 경로)
    let rows = r.store.snapshot();
    assert_eq!(rows.len(), 2);
    assert_eq!(rows[0].provider, BUCKET_OPENAI_BULK);
    assert_eq!(rows[0].model_name, "gpt-5.6-luna");
    assert_eq!(rows[0].task_role, "SUPERVISOR");
    assert_eq!(
        (
            rows[0].input_tokens,
            rows[0].output_tokens,
            rows[0].total_tokens
        ),
        (1490, 10, 1500)
    );
    assert_eq!(rows[0].household_id, Some(7));
    assert_eq!(rows[0].recommendation_id, Some(42));
    assert_eq!(rows[1].provider, BUCKET_GEMINI_FREE);
    assert_eq!(rows[1].task_role, "RECIPE_RESEARCH");
    assert_eq!(rows[1].search_calls, 1);
    assert_eq!(r.ctx.records.len(), 2);
}

#[tokio::test]
async fn worker_request_body_matches_contract() {
    let s = deep_settings(|_| {});
    let mut stale = UsageEntry::new(BUCKET_OPENAI_BULK, "gpt-5.6-luna", "SYNTHESIS", 999_999);
    stale.created_at = utc_now() - chrono::Duration::days(3);
    let mut searched = UsageEntry::new(
        BUCKET_GEMINI_FREE,
        "gemini-3.8-flash",
        "RECIPE_RESEARCH",
        600,
    );
    searched.search_calls = 1;
    let seed = vec![
        UsageEntry::new(BUCKET_OPENAI_BULK, "gpt-5.6-luna", "SYNTHESIS", 1000),
        UsageEntry::new(BUCKET_OPENAI_BULK, "gpt-5.6-luna", "SYNTHESIS", 500),
        searched,
        stale,
    ];
    let request = MenuRecommendationRequest {
        servings: 3,
        selected_item_ids: vec![102],
        style_preference: Some("얼큰".into()),
        ..Default::default()
    };
    let r = run_with(
        s.clone(),
        success(to_value(&worker_output()), vec![], vec![]),
        request.clone(),
        seed,
    )
    .await;
    r.result.unwrap();
    let calls = r.worker.calls();
    assert_eq!(calls.len(), 1);
    let body = &calls[0];
    let keys: Vec<&str> = body
        .as_object()
        .unwrap()
        .keys()
        .map(String::as_str)
        .collect();
    assert_eq!(
        keys,
        vec![
            "inventory",
            "request",
            "resolved_region",
            "preferred_marts",
            "bucket",
            "provider_preference",
            "strict",
            "usage_totals",
            "household_id",
            "recommendation_id",
            "deadline_seconds",
            "recent_menus",
            "recently_cooked",
            "avoid_ingredients",
            "cooked_dish_types",
            "disliked_menus",
            "liked_dish_types"
        ]
    );
    assert_eq!(
        body["inventory"],
        json!([
            {"id": 101, "name": "돼지고기 앞다리살", "category": "MEAT_FISH", "quantity": 1.0,
             "unit": "팩", "days_until_expiry": 1, "memo": null,
             "urgency_score": 90, "opened": false, "storage_type": null},
            {"id": 102, "name": "배추김치", "category": "FRESH", "quantity": 1.0,
             "unit": "포기", "days_until_expiry": 7, "memo": null,
             "urgency_score": 35, "opened": false, "storage_type": null}
        ])
    );
    assert_eq!(body["request"], request.to_json());
    assert_eq!(body["request"]["servings"], 3);
    assert_eq!(body["request"]["selected_item_ids"], json!([102]));
    // Phase 261: 동네 기능을 없앴다 — 워커 요청에 지역·단골 마트를 싣지 않는다. 키는 예전 워커를 위해 남긴다
    // (예전 워커는 `resolved_region` 이 문자열이 아니면 422): 고정 값과 null.
    assert_eq!(body["resolved_region"], "대한민국");
    assert_eq!(body["preferred_marts"], Value::Null);
    assert_eq!(body["request"]["region_override"], Value::Null);
    assert_eq!(body["request"]["latitude"], Value::Null);
    assert_eq!(body["bucket"], "openai_bulk");
    assert_eq!(body["provider_preference"], "auto");
    assert_eq!(body["strict"], true);
    // 당일(쿼터 주기) 누적만, 예약분 제외
    assert_eq!(
        body["usage_totals"],
        json!({
            "openai_bulk":    {"tokens": 1500, "requests": 2, "searches": 0},
            "openai_premium": {"tokens": 0, "requests": 0, "searches": 0},
            "gemini_free":    {"tokens": 600, "requests": 1, "searches": 1}
        })
    );
    assert_eq!(body["household_id"], 7);
    assert_eq!(body["recommendation_id"], 42);
    // Phase 66: 워커 HTTP 제한 시간(기본 120초)보다 5초 짧은 마감
    assert_eq!(body["deadline_seconds"], 115);
    // Phase 146: 기록이 없으면 빈 목록
    assert_eq!(body["recent_menus"], json!([]));
    assert_eq!(body["recently_cooked"], json!([]));
    assert_eq!(body["avoid_ingredients"], json!([]));

    // null 허용 필드
    let r = run(s, success(to_value(&worker_output()), vec![], vec![])).await;
    r.result.unwrap();
    let body = &r.worker.calls()[0];
    assert_eq!(body["preferred_marts"], Value::Null);
    assert_eq!(body["request"]["style_preference"], Value::Null);
}

// ---------------------------------------------------------------------------
// 폴백 / 비폴백
// ---------------------------------------------------------------------------

#[tokio::test]
async fn worker_failures_fall_back_to_fast_pipeline() {
    let spent = vec![usage(
        BUCKET_OPENAI_BULK,
        "gpt-5.6-luna",
        "SUPERVISOR",
        777,
        0,
    )];
    let cases: Vec<(&str, WorkerResult, usize)> = vec![
        (
            "timeout",
            Err(WorkerError::Transport {
                message: "operation timed out".into(),
                timeout: true,
                sent: true,
            }),
            0,
        ),
        (
            "connect",
            Err(WorkerError::Transport {
                message: "connection refused".into(),
                timeout: false,
                sent: false,
            }),
            0,
        ),
        ("5xx-no-body", status_err(503, None, json!({}), vec![]), 0),
        (
            "5xx-with-usage",
            status_err(
                502,
                Some("AI_RECOMMENDATION_FAILED"),
                json!({"stage": "deep_research"}),
                spent.clone(),
            ),
            1,
        ),
        (
            "ai-not-configured",
            status_err(503, Some("AI_NOT_CONFIGURED"), json!({}), vec![]),
            0,
        ),
        (
            "worker-quota",
            status_err(
                429,
                Some("AI_FREE_QUOTA_EXHAUSTED"),
                json!({}),
                spent.clone(),
            ),
            1,
        ),
        (
            "worker-token-mismatch",
            status_err(401, Some("UNAUTHORIZED"), json!({}), vec![]),
            0,
        ),
        (
            "parse",
            Err(WorkerError::InvalidResponse {
                message: "invalid JSON".into(),
                usage: spent.clone(),
            }),
            1,
        ),
        (
            "invalid-output-schema",
            success(json!({"menus": "not-a-list"}), spent.clone(), vec![]),
            1,
        ),
    ];
    for (name, reply, worker_usage_rows) in cases {
        let s = deep_settings(|_| {});
        let r = run(s.clone(), reply).await;
        let (out, model) = r.result.unwrap_or_else(|e| panic!("{name}: {e:?}"));
        assert_eq!(model, s.openai_bulk_model, "{name}");
        assert_eq!(out.menus[0].title, "fast 김치볶음밥", "{name}");
        assert_eq!(r.worker.calls().len(), 1, "{name}");
        assert_eq!(r.fakes.openai.calls().len(), 1, "{name}");
        assert_eq!(r.stages[0], DEEPAGENTS_PROGRESS, "{name}");
        let rows = r.store.snapshot();
        let supervisor = rows.iter().filter(|e| e.task_role == "SUPERVISOR").count();
        assert_eq!(supervisor, worker_usage_rows, "{name}: worker usage rows");
        assert!(
            rows.iter().any(|e| e.task_role == "SYNTHESIS"),
            "{name}: fast synthesis usage recorded"
        );
    }
}

#[tokio::test]
async fn worker_transport_timeout_records_reservation_estimate() {
    // Phase 56: 시간 초과는 워커가 이미 토큰을 썼을 수 있으므로 예약 추정치로 기록하고 예약을 푼다
    let s = deep_settings(|_| {});
    let r = run(
        s.clone(),
        Err(WorkerError::Transport {
            message: "operation timed out".into(),
            timeout: true,
            sent: true,
        }),
    )
    .await;
    r.result.unwrap();
    let rows = r.store.snapshot();
    let est: Vec<_> = rows
        .iter()
        .filter(|e| e.task_role == TASK_TIMEOUT_ESTIMATE)
        .collect();
    assert_eq!(est.len(), 1);
    assert_eq!(est[0].total_tokens, s.ai_menu_estimated_tokens_per_run);
    assert_eq!(est[0].recommendation_id, Some(42));
    assert!(r.ctx.reservations.is_empty().await);

    // 연결 실패는 호출 자체가 없었으므로 추정치를 기록하지 않는다
    let r = run(
        s,
        Err(WorkerError::Transport {
            message: "connection refused".into(),
            timeout: false,
            sent: false,
        }),
    )
    .await;
    r.result.unwrap();
    assert!(
        !r.store
            .snapshot()
            .iter()
            .any(|e| e.task_role == TASK_TIMEOUT_ESTIMATE)
    );
    assert!(r.ctx.reservations.is_empty().await);
}

#[tokio::test]
async fn llm_auth_error_and_no_fridge_only_menu_do_not_fall_back() {
    // LLM 인증 오류: 그대로 실패, 이미 소비된 사용량은 기록
    let s = deep_settings(|_| {});
    let r = run(
        s.clone(),
        status_err(
            502,
            Some("AI_AUTH_ERROR"),
            json!({"stage": "deep_research", "usage": []}),
            vec![usage(
                BUCKET_OPENAI_BULK,
                "gpt-5.6-luna",
                "SUPERVISOR",
                120,
                0,
            )],
        ),
    )
    .await;
    let err = r.result.unwrap_err();
    assert_eq!(err.code, "AI_AUTH_ERROR");
    assert_eq!(err.status.as_u16(), 502);
    assert_eq!(err.details.get("stage"), Some(&json!("deep_research")));
    assert!(!err.details.contains_key("usage"));
    assert!(r.fakes.openai.calls().is_empty());
    assert_eq!(r.store.snapshot().len(), 1);

    // 워커가 NO_FRIDGE_ONLY_MENU_FOUND 를 보고
    let r = run(
        s.clone(),
        status_err(
            422,
            Some("NO_FRIDGE_ONLY_MENU_FOUND"),
            json!({"quota_consumed": false}),
            vec![],
        ),
    )
    .await;
    // Phase 252: fast 로 대체하지 않는 것은 그대로다(LLM 호출 없음). 다만 냉장고(돼지고기 + 김치)로 만들 수
    // 있는 실제 요리가 있으면 오류 대신 그 요리를 돌려준다. 만들 수 없으면 워커 오류 그대로
    // (`phase252_no_menu_fallback.rs`).
    let (out, model) = r.result.unwrap();
    assert!(!out.menus.is_empty());
    assert!(
        out.menus
            .iter()
            .all(fridge_server::ai::dish_catalog::is_catalog_fallback_menu)
    );
    assert_eq!(model, fridge_server::ai::agent::CATALOG_FALLBACK_MODEL_NAME);
    assert!(r.fakes.openai.calls().is_empty());

    // Rust 검증 후 냉장고 전용 메뉴가 없으면 fast 로 대체하지 않는다(폴백 없음).
    // Phase 252: 예전에는 여기서 422 였다 — 이제 만들 수 있는 실제 요리가 있으면 그것을 돌려준다
    let only_butter = AgentOutput::with_menus(
        "대한민국",
        vec![RecommendedMenu {
            available_ingredients: vec![avail("버터", None)],
            ..RecommendedMenu::new("버터 볶음", "버터 필요")
        }],
    );
    let r = run_with(
        s,
        success(to_value(&only_butter), vec![], vec![]),
        MenuRecommendationRequest {
            fridge_only: true,
            ..Default::default()
        },
        vec![],
    )
    .await;
    let (out, model) = r.result.unwrap();
    assert_eq!(model, SYNTH_MODEL);
    assert!(out.fridge_only);
    assert!(!out.menus.is_empty());
    assert!(
        out.menus
            .iter()
            .all(fridge_server::ai::dish_catalog::is_catalog_fallback_menu)
    );
    assert!(r.fakes.openai.calls().is_empty());
}

#[tokio::test]
async fn worker_url_unset_runs_fast_without_calling_worker() {
    let s = deep_settings(|s| s.py_ai_worker_url = "  ".into());
    let r = run(
        s.clone(),
        success(to_value(&worker_output()), vec![], vec![]),
    )
    .await;
    let (out, model) = r.result.unwrap();
    assert_eq!(model, s.openai_bulk_model);
    assert_eq!(out.menus[0].title, "fast 김치볶음밥");
    assert!(r.worker.calls().is_empty());
    assert!(!r.stages.iter().any(|st| st == DEEPAGENTS_PROGRESS));
    assert_eq!(r.fakes.openai.calls().len(), 1);
}

#[tokio::test]
async fn supervisor_quota_exhausted_or_no_openai_key_falls_back_without_worker_call() {
    // openai_bulk 소진(strict) → SUPERVISOR 예약 불가 → 레거시와 동일하게 fast 폴백 (Gemini SYNTHESIS)
    let s = deep_settings(|s| s.gemini_api_key = "gm-test".into());
    let seed = vec![UsageEntry::new(
        BUCKET_OPENAI_BULK,
        "gpt-5.6-luna",
        "SYNTHESIS",
        s.openai_bulk_daily_token_limit,
    )];
    let r = run_with(
        s.clone(),
        success(to_value(&worker_output()), vec![], vec![]),
        MenuRecommendationRequest::default(),
        seed,
    )
    .await;
    let (_, model) = r.result.unwrap();
    assert!(r.worker.calls().is_empty());
    assert_eq!(model, "gemini-3.8-flash");

    // OPENAI_API_KEY 미설정 → AI_NOT_CONFIGURED → fast 폴백 (Gemini 키가 있으면 fast 실행)
    let s = deep_settings(|s| {
        s.openai_api_key = String::new();
        s.gemini_api_key = "gm-test".into();
    });
    let r = run(s, success(to_value(&worker_output()), vec![], vec![])).await;
    let (_, model) = r.result.unwrap();
    assert!(r.worker.calls().is_empty());
    assert_eq!(model, "gemini-3.8-flash");

    // 두 키 모두 없으면 fast 가 AI_NOT_CONFIGURED 로 실패
    let s = deep_settings(|s| s.openai_api_key = String::new());
    let r = run(s, success(to_value(&worker_output()), vec![], vec![])).await;
    assert_eq!(r.result.unwrap_err().code, "AI_NOT_CONFIGURED");
    assert!(r.worker.calls().is_empty());
}

// ---------------------------------------------------------------------------
// API 통합: DB 사용량 기록 / `/status` 실효값
// ---------------------------------------------------------------------------

fn api_settings(s: &mut Settings) {
    s.rate_limit_enabled = false;
    s.ai_menu_daily_limit_per_household = 1;
    s.ai_strict_free_tier_guard = true;
    s.ai_routing_strategy = "auto".into();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "deepagents".into();
    s.openai_api_key = "sk-test".into();
    s.openai_fallback_models = String::new();
}

#[tokio::test]
async fn api_run_via_worker_logs_usage_and_returns_worker_model() {
    let mut app = TestApp::with_settings(|s| {
        api_settings(s);
        s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
        s.py_ai_worker_token = "worker-secret".into();
    })
    .await;
    let worker = FakeWorker::new(success(
        to_value(&worker_output()),
        vec![usage(
            BUCKET_OPENAI_BULK,
            "gpt-5.6-luna",
            "SUPERVISOR",
            4321,
            0,
        )],
        vec![],
    ));
    let w2 = worker.clone();
    reconfigure(
        &mut app,
        |_| {},
        move |s| {
            Fakes::new(fast_output(), Some((900, 100, 1000)))
                .services(s)
                .with_py_worker(w2)
        },
    );
    let (uid, token) = app.seed_user("워커", None).await;
    let hh = app.seed_household(uid, "워커집").await;
    add_item(&app, hh, uid, "배추김치", 7, "FRESH").await;

    assert_eq!(
        status(&app, &token, hh).await["pipeline_mode"],
        "deepagents"
    );

    let r = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    assert_eq!(body["model_name"], SYNTH_MODEL);
    assert_eq!(body["usage_summary"]["total_tokens"], 4321);
    let id = body["id"].as_i64().unwrap();
    assert_eq!(worker.calls().len(), 1);
    assert_eq!(worker.calls()[0]["household_id"], hh);
    assert_eq!(worker.calls()[0]["recommendation_id"], id);
    assert_eq!(
        count(
            &app,
            &format!(
                "SELECT COUNT(*) FROM ai_usage_logs WHERE household_id = {hh} \
                 AND recommendation_id = {id} AND task_role = 'SUPERVISOR' AND total_tokens = 4321"
            )
        )
        .await,
        1
    );
}

#[tokio::test]
async fn status_pipeline_mode_reports_effective_value() {
    let mut app = TestApp::with_settings(api_settings).await;
    let (uid, token) = app.seed_user("상태", None).await;
    let hh = app.seed_household(uid, "상태집").await;
    // 워커 미설정 deepagents → fast
    assert_eq!(status(&app, &token, hh).await["pipeline_mode"], "fast");

    reconfigure_plain(&mut app, |s| {
        s.py_ai_worker_url = "http://ai-worker:8100".into();
        s.py_ai_worker_token = "t".into();
    });
    assert_eq!(
        status(&app, &token, hh).await["pipeline_mode"],
        "deepagents"
    );

    reconfigure_plain(&mut app, |s| s.ai_menu_pipeline = "fast".into());
    assert_eq!(status(&app, &token, hh).await["pipeline_mode"], "fast");
}

// ---------------------------------------------------------------------------
// HttpPyWorker (로컬 목 서버)
// ---------------------------------------------------------------------------

fn http_settings(base: &str, timeout: u64) -> Settings {
    Settings {
        py_ai_worker_url: format!("{base}/"),
        py_ai_worker_token: "worker-secret".into(),
        py_ai_worker_timeout_seconds: timeout,
        ..Settings::for_tests()
    }
}

#[tokio::test]
async fn http_worker_sends_token_header_and_parses_success() {
    let reply = json!({
        "output": to_value(&worker_output()),
        "synthesis_model": SYNTH_MODEL,
        "usage": [{"provider": "openai_bulk", "model_name": "gpt-5.6-luna", "task_role": "supervisor",
                   "input_tokens": 10, "output_tokens": 5, "total_tokens": 15, "search_calls": 0}],
        "notices": ["n1"]
    });
    let server =
        MockServer::start(move |_r, _n| Some((200, "application/json", reply.to_string()))).await;
    let worker = HttpPyWorker { http: local_http() };
    let body = json!({"bucket": "openai_bulk", "household_id": 1});
    let ok = worker
        .run_deepagents(&http_settings(&server.base, 5), &body)
        .await
        .unwrap();
    assert_eq!(ok.synthesis_model, SYNTH_MODEL);
    assert_eq!(ok.notices, vec!["n1".to_string()]);
    assert_eq!(ok.usage[0].total_tokens, 15);
    assert_eq!(ok.usage[0].task_role, "supervisor");
    let req = &server.requests()[0];
    assert_eq!(req.method, "POST");
    assert_eq!(req.path, "/internal/v1/menu-agent/deepagents");
    assert_eq!(req.headers["x-worker-token"], "worker-secret");
    assert!(
        req.headers["content-type"]
            .to_str()
            .unwrap()
            .starts_with("application/json")
    );
    assert_eq!(req.json(), body);
}

#[tokio::test]
async fn http_worker_error_body_carries_code_and_usage() {
    let server = MockServer::start(|r, _n| {
        if r.headers.get("x-worker-token").and_then(|v| v.to_str().ok()) != Some("worker-secret") {
            return Some((401, "application/json", json!({"error": {"code": "UNAUTHORIZED", "message": "bad token", "details": {}}}).to_string()));
        }
        Some((
            502,
            "application/json",
            json!({"error": {"code": "AI_AUTH_ERROR", "message": "OpenAI 인증 실패", "details": {
                "stage": "deep_research",
                "usage": [{"provider": "openai_bulk", "model_name": "gpt-5.6-luna", "task_role": "SUPERVISOR",
                           "input_tokens": 1, "output_tokens": 2, "total_tokens": 3, "search_calls": 0}]
            }}})
            .to_string(),
        ))
    })
    .await;
    let worker = HttpPyWorker { http: local_http() };
    let err = worker
        .run_deepagents(&http_settings(&server.base, 5), &json!({}))
        .await
        .unwrap_err();
    match &err {
        WorkerError::Status {
            status,
            code,
            message,
            details,
            usage,
        } => {
            assert_eq!(*status, 502);
            assert_eq!(code.as_deref(), Some("AI_AUTH_ERROR"));
            assert_eq!(message, "OpenAI 인증 실패");
            assert_eq!(details.get("stage"), Some(&json!("deep_research")));
            assert_eq!(usage.len(), 1);
            assert_eq!(usage[0].total_tokens, 3);
        }
        other => panic!("unexpected {other:?}"),
    }

    // 토큰 불일치 → 401
    let mut s = http_settings(&server.base, 5);
    s.py_ai_worker_token = "wrong".into();
    let err = worker.run_deepagents(&s, &json!({})).await.unwrap_err();
    assert!(
        matches!(err, WorkerError::Status { status: 401, .. }),
        "{err:?}"
    );
}

#[tokio::test]
async fn http_worker_timeout_and_connection_failure_are_transport_errors() {
    // 응답하지 않는 목 서버 + 1초 타임아웃
    let server = MockServer::start(|_r, _n| None).await;
    let worker = HttpPyWorker { http: local_http() };
    let started = Instant::now();
    let err = worker
        .run_deepagents(&http_settings(&server.base, 1), &json!({}))
        .await
        .unwrap_err();
    assert!(started.elapsed() < Duration::from_secs(10));
    assert!(
        matches!(err, WorkerError::Transport { timeout: true, .. }),
        "{err:?}"
    );

    // 열려 있지 않은 포트
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    drop(listener);
    let err = worker
        .run_deepagents(&http_settings(&format!("http://{addr}"), 5), &json!({}))
        .await
        .unwrap_err();
    assert!(
        matches!(err, WorkerError::Transport { timeout: false, .. }),
        "{err:?}"
    );

    // 200 이지만 계약 위반 본문
    let bad = MockServer::start(|_r, _n| Some((200, "text/html", "<html>".into()))).await;
    let err = worker
        .run_deepagents(&http_settings(&bad.base, 5), &json!({}))
        .await
        .unwrap_err();
    assert!(
        matches!(err, WorkerError::InvalidResponse { .. }),
        "{err:?}"
    );
}

/// Phase 86: 요청을 보낸 뒤 연결이 끊기거나(워커 메모리 부족 종료 등) 사용량 없는 깨진 응답도 예약 추정치로
/// 기록한다. 워커 오류 원문(`hint`)·예외 타입은 사용자 오류 `details` 에 싣지 않는다.
#[tokio::test]
async fn worker_crash_records_estimate_and_hint_is_not_exposed() {
    let s = deep_settings(|_| {});
    for reply in [
        Err(WorkerError::Transport {
            message: "connection reset by peer".into(),
            timeout: false,
            sent: true,
        }),
        Err(WorkerError::InvalidResponse {
            message: "EOF while parsing".into(),
            usage: vec![],
        }),
    ] {
        let r = run(s.clone(), reply).await;
        r.result.unwrap();
        let est = r
            .store
            .snapshot()
            .into_iter()
            .filter(|e| e.task_role == TASK_TIMEOUT_ESTIMATE)
            .count();
        assert_eq!(est, 1);
        assert!(r.ctx.reservations.is_empty().await);
    }

    let err = WorkerError::Status {
        status: 401,
        code: Some("AI_AUTH_ERROR".into()),
        message: "AI 인증 오류".into(),
        details: serde_json::from_value(json!({
            "hint": "Incorrect API key provided: sk-proj-***xyz",
            "error_type": "AuthenticationError",
            "stage": "supervisor",
            "usage": []
        }))
        .unwrap(),
        usage: vec![],
    };
    match fridge_server::ai::agent::classify_worker_error(&err) {
        fridge_server::ai::agent::DeepAgentsFailure::Fatal(e) => {
            assert_eq!(e.code, "AI_AUTH_ERROR");
            assert!(e.details.get("hint").is_none(), "{:?}", e.details);
            assert!(e.details.get("error_type").is_none());
            assert!(e.details.get("usage").is_none());
            assert_eq!(e.details["stage"], "supervisor");
        }
        other => panic!("expected fatal, got {other:?}"),
    }
}

// ---------------------------------------------------------------------------
// Phase 119: AI 작업 요청 id·워커 대체 사유
// ---------------------------------------------------------------------------

/// 호출될 때의 요청 id(`REQUEST_ID` task-local)를 기록하는 가짜 워커.
struct RequestIdWorker {
    seen: Mutex<Vec<Option<String>>>,
}

#[async_trait]
impl PyWorkerApi for RequestIdWorker {
    async fn run_deepagents(&self, _settings: &Settings, _body: &Value) -> WorkerResult {
        self.seen
            .lock()
            .unwrap()
            .push(fridge_server::error::current_request_id());
        success(to_value(&worker_output()), vec![], vec![])
    }
}

/// Phase 119: 동기·비동기 AI 작업 모두 요청의 `X-Request-ID` 범위 안에서 돈다(`tokio::spawn` 너머).
#[tokio::test]
async fn ai_job_runs_inside_request_id_scope() {
    let mut app = TestApp::with_settings(|s| {
        api_settings(s);
        s.ai_menu_daily_limit_per_household = 5;
        s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
        s.py_ai_worker_token = "worker-secret".into();
    })
    .await;
    let worker = Arc::new(RequestIdWorker {
        seen: Mutex::new(vec![]),
    });
    let w2 = worker.clone();
    reconfigure(
        &mut app,
        |_| {},
        move |s| {
            Fakes::new(fast_output(), Some((900, 100, 1000)))
                .services(s)
                .with_py_worker(w2)
        },
    );
    let (uid, token) = app.seed_user("요청id", None).await;
    let hh = app.seed_household(uid, "요청id집").await;
    add_item(&app, hh, uid, "배추김치", 7, "FRESH").await;

    let r = app
        .request(
            axum::http::Method::POST,
            &menu_url(hh),
            Some(&token),
            Some(json!({"servings": 2})),
            &[("x-request-id", "req-p119-sync")],
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());

    let r = app
        .request(
            axum::http::Method::POST,
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            Some(json!({"servings": 2})),
            &[("x-request-id", "req-p119-async")],
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let deadline = Instant::now() + Duration::from_secs(10);
    while worker.seen.lock().unwrap().len() < 2 && Instant::now() < deadline {
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    assert_eq!(
        *worker.seen.lock().unwrap(),
        vec![
            Some("req-p119-sync".to_string()),
            Some("req-p119-async".to_string())
        ]
    );
}

/// Phase 119: HTTP 워커 호출은 요청 id 범위 안에서 `X-Request-ID`를 싣고, 범위 밖이면 싣지 않는다.
#[tokio::test]
async fn http_worker_forwards_request_id_header() {
    let reply = json!({
        "output": to_value(&worker_output()),
        "synthesis_model": SYNTH_MODEL,
        "usage": [],
        "notices": []
    });
    let server =
        MockServer::start(move |_r, _n| Some((200, "application/json", reply.to_string()))).await;
    let worker = HttpPyWorker { http: local_http() };
    let settings = http_settings(&server.base, 5);
    let body = json!({"bucket": "openai_bulk"});
    fridge_server::error::REQUEST_ID
        .scope(
            "req-p119-http".to_string(),
            worker.run_deepagents(&settings, &body),
        )
        .await
        .unwrap();
    worker.run_deepagents(&settings, &body).await.unwrap();
    let reqs = server.requests();
    assert_eq!(reqs[0].headers["x-request-id"], "req-p119-http");
    assert!(reqs[1].headers.get("x-request-id").is_none());
}

/// Phase 119: fast 대체 사유(로그 전용)에 워커가 보고한 단계·힌트를 가려서 붙인다.
#[test]
fn fallback_reason_includes_scrubbed_stage_and_hint() {
    let err = WorkerError::Status {
        status: 500,
        code: Some("AI_RECOMMENDATION_FAILED".into()),
        message: "worker failed".into(),
        details: serde_json::from_value(json!({
            "stage": "supervisor",
            "hint": "upstream said key=AIzaSyA1234567890abcdefghijk is invalid",
        }))
        .unwrap(),
        usage: vec![],
    };
    match fridge_server::ai::agent::classify_worker_error(&err) {
        fridge_server::ai::agent::DeepAgentsFailure::Fallback(reason) => {
            assert!(reason.contains("stage=supervisor"), "{reason}");
            assert!(reason.contains("hint=upstream said"), "{reason}");
            assert!(!reason.contains("AIzaSy"), "{reason}");
            assert!(reason.chars().count() <= 500);
        }
        other => panic!("expected fallback, got {other:?}"),
    }
}

/// Phase 146: 워커 요청에 최근 메뉴·요리 기록·못 먹는 재료(가구 저장 + 요청, 합친 전체)를 싣고, 워커가 보낸
/// `reason_line`·`expiring_used_count` 는 받아 두되 Rust 가 다시 계산한다.
#[tokio::test]
async fn worker_request_carries_history_and_rust_recomputes_reason_line() {
    let s = deep_settings(|_| {});
    let mut out = worker_output();
    out.menus[0].reason_line = Some("워커가 만든 이유".into());
    out.menus[0].expiring_used_count = Some(9);
    let mut shrimp = RecommendedMenu::new("새우볶음밥", "s");
    shrimp.missing_ingredients = vec![MissingIngredient::named("새우")];
    out.menus.push(shrimp);
    let mut hh = household();
    hh.history.recent_titles = vec!["김치찌개".into(), "계란말이".into()];
    hh.history.cooked_titles = vec!["된장국".into()];
    hh.history.avoid_ingredients = vec!["새우".into()];
    let request = MenuRecommendationRequest {
        exclude_ingredients: vec!["땅콩".into(), "새우".into()],
        ..Default::default()
    };
    let r = run_with_household(
        s,
        success(to_value(&out), vec![], vec![]),
        request.clone(),
        vec![],
        hh,
    )
    .await;
    let result = r.result.unwrap();
    let body = &r.worker.calls()[0];
    assert_eq!(body["recent_menus"], json!(["김치찌개", "계란말이"]));
    assert_eq!(body["recently_cooked"], json!(["된장국"]));
    assert_eq!(body["avoid_ingredients"], json!(["새우", "땅콩"]));
    // `request` 는 원래 요청 그대로
    assert_eq!(body["request"], request.to_json());
    let menus = &result.0.menus;
    assert_eq!(menus.len(), 1, "새우 메뉴는 Rust 가 다시 뺀다");
    let menu = &menus[0];
    // 앞다리살(D-1)을 썼으므로 서버 규칙으로 다시 계산
    assert_eq!(menu.expiring_used_count, Some(1));
    assert_eq!(
        menu.reason_line.as_deref(),
        Some("임박 재료 활용 · 돼지고기 앞다리살 D-1")
    );
}

// ---------------------------------------------------------------------------
// Phase 148: 워커 결정 노드 `route`·`DECISION` 사용량
// ---------------------------------------------------------------------------

fn success_with_route(output: Value, usage: Vec<WorkerUsage>, route: Value) -> WorkerResult {
    Ok(WorkerSuccess {
        route: fridge_server::ai::worker::parse_route(Some(&route)),
        ..success(output, usage, vec![]).unwrap()
    })
}

#[tokio::test]
async fn worker_route_and_decision_usage_are_recorded() {
    let s = deep_settings(|_| {});
    let r = run(
        s,
        success_with_route(
            to_value(&worker_output()),
            vec![
                usage(
                    BUCKET_GEMINI_FREE,
                    "gemini-3.5-flash-lite",
                    "decision",
                    45,
                    0,
                ),
                usage(BUCKET_OPENAI_BULK, "gpt-5.6-luna", "SYNTHESIS", 1000, 0),
                usage(
                    BUCKET_GEMINI_FREE,
                    "gemini-3.8-flash",
                    "PRICE_RESEARCH",
                    300,
                    1,
                ),
            ],
            json!({"tier": "standard", "reason": "레시피 검색 후 생성", "decided_by": "model",
                   "escalated_from": "lite", "price_lookup": "done"}),
        ),
    )
    .await;
    r.result.unwrap();
    let roles: Vec<(String, String)> = r
        .store
        .snapshot()
        .iter()
        .map(|e| (e.provider.clone(), e.task_role.clone()))
        .collect();
    assert_eq!(
        roles,
        vec![
            (BUCKET_GEMINI_FREE.to_string(), TASK_DECISION.to_string()),
            (BUCKET_OPENAI_BULK.to_string(), "SYNTHESIS".to_string()),
            (BUCKET_GEMINI_FREE.to_string(), "PRICE_RESEARCH".to_string()),
        ]
    );
    // Phase 263: 예전 워커가 보낸 가격 조사 상태(`price_lookup`)는 버린다. 예전 워커가 보고한 가격 검색 사용량
    // (`PRICE_RESEARCH`)은 실제로 쓴 한도이므로 그대로 기록한다.
    assert_eq!(
        r.ctx.worker_route,
        Some(
            json!({"tier": "standard", "reason": "레시피 검색 후 생성", "decided_by": "model",
                    "escalated_from": "lite"})
        )
    );
}

#[tokio::test]
async fn worker_without_route_or_fast_fallback_leaves_route_empty() {
    let s = deep_settings(|_| {});
    // 옛 워커(route 없음)
    let r = run(
        s.clone(),
        success(to_value(&worker_output()), vec![], vec![]),
    )
    .await;
    r.result.unwrap();
    assert_eq!(r.ctx.worker_route, None);
    // 워커 결과 검증 실패 → fast 폴백: 워커 route 는 남기지 않는다
    let r = run(
        s,
        success_with_route(
            json!({"menus": "not-a-list"}),
            vec![usage(
                BUCKET_OPENAI_BULK,
                "gpt-5.6-luna",
                "SYNTHESIS",
                10,
                0,
            )],
            json!({"tier": "lite", "reason": "간단히"}),
        ),
    )
    .await;
    r.result.unwrap();
    assert_eq!(r.ctx.worker_route, None);
    assert!(!r.fakes.openai.calls().is_empty());
}

#[tokio::test]
async fn api_stores_worker_route_and_reports_it_in_usage_summary() {
    let mut app = TestApp::with_settings(|s| {
        api_settings(s);
        s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
        s.py_ai_worker_token = "worker-secret".into();
    })
    .await;
    let worker = FakeWorker::new(success_with_route(
        to_value(&worker_output()),
        vec![
            usage(BUCKET_OPENAI_BULK, "gpt-5.6-luna", "DECISION", 58, 0),
            usage(BUCKET_OPENAI_BULK, "gpt-5.6-luna", "SYNTHESIS", 1200, 0),
        ],
        json!({"tier": "lite", "reason": "결정 모델이 고른 등급", "decided_by": "model",
               "price_lookup": "skipped"}),
    ));
    let w2 = worker.clone();
    reconfigure(
        &mut app,
        |_| {},
        move |s| {
            Fakes::new(fast_output(), Some((900, 100, 1000)))
                .services(s)
                .with_py_worker(w2)
        },
    );
    let (uid, token) = app.seed_user("등급", None).await;
    let hh = app.seed_household(uid, "등급집").await;
    add_item(&app, hh, uid, "배추김치", 7, "FRESH").await;

    let r = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let body = r.json();
    // Phase 263: 응답의 route 에 `price_lookup` 이 없다(예전 워커가 보내도)
    let expected =
        json!({"tier": "lite", "reason": "결정 모델이 고른 등급", "decided_by": "model"});
    assert_eq!(body["usage_summary"]["route"], expected);
    assert_eq!(body["usage_summary"]["total_tokens"], 1258);
    let roles: Vec<&str> = body["usage_summary"]["breakdown"]
        .as_array()
        .unwrap()
        .iter()
        .map(|b| b["task_role"].as_str().unwrap())
        .collect();
    assert_eq!(roles, vec!["DECISION", "SYNTHESIS"]);
    let id = body["id"].as_i64().unwrap();
    assert_eq!(
        count(
            &app,
            &format!(
                "SELECT COUNT(*) FROM ai_usage_logs WHERE recommendation_id = {id} \
                 AND task_role = 'DECISION' AND total_tokens = 58"
            )
        )
        .await,
        1
    );

    // 다시 읽어도(저장 결과 메타데이터) 같고, 사용량 화면 최근 실행에도 실린다
    let got = app
        .get(&format!("{}/{id}", menu_url(hh)), Some(&token))
        .await;
    assert_eq!(got.status, 200, "{}", got.text());
    assert_eq!(got.json()["usage_summary"]["route"], expected);
    assert_eq!(got.json()["menus"][0]["title"], "워커 김치찌개");
    let usage_page = app
        .get(&format!("{}/usage", menu_url(hh)), Some(&token))
        .await;
    assert_eq!(usage_page.status, 200, "{}", usage_page.text());
    assert_eq!(
        usage_page.json()["recent_runs"][0]["usage_summary"]["route"],
        expected
    );
}

#[tokio::test]
async fn fast_result_has_no_route_in_usage_summary() {
    let mut app = TestApp::with_settings(api_settings).await;
    reconfigure(
        &mut app,
        |_| {},
        |s| Fakes::new(fast_output(), Some((900, 100, 1000))).services(s),
    );
    let (uid, token) = app.seed_user("빠른", None).await;
    let hh = app.seed_household(uid, "빠른집").await;
    add_item(&app, hh, uid, "배추김치", 7, "FRESH").await;
    let r = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert!(r.json()["usage_summary"].get("route").is_none());
}

// Phase 223: 워커가 오류 없이 메뉴 0개를 돌려주면 일반 요청은 fast 로 대체, 냉장고 전용은 기존 422.
#[tokio::test]
async fn worker_zero_menus_falls_back_unless_fridge_only() {
    let spent = || {
        vec![usage(
            BUCKET_OPENAI_BULK,
            "gpt-5.6-luna",
            "SUPERVISOR",
            777,
            0,
        )]
    };
    let empty = to_value(&AgentOutput::with_menus("대한민국", vec![]));
    let s = deep_settings(|_| {});
    let r = run(
        s.clone(),
        success(empty.clone(), spent(), vec!["워커 안내"]),
    )
    .await;
    let (out, model) = r.result.unwrap();
    assert_eq!(model, s.openai_bulk_model);
    assert_eq!(out.menus[0].title, "fast 김치볶음밥");
    assert_eq!(r.worker.calls().len(), 1);
    assert_eq!(r.fakes.openai.calls().len(), 1);
    assert!(r.ctx.worker_route.is_none());
    let rows = r.store.snapshot();
    // 워커가 쓴 사용량도, fast 사용량도 기록된다
    let supervisor: Vec<_> = rows
        .iter()
        .filter(|e| e.task_role == "SUPERVISOR")
        .collect();
    assert_eq!(supervisor.len(), 1);
    assert_eq!(supervisor[0].total_tokens, 777);
    assert!(rows.iter().any(|e| e.task_role == "SYNTHESIS"));

    // 사용량 보고가 없는 0개 응답도 예약 추정치로 기록한 뒤 대체한다
    let r = run(s.clone(), success(empty.clone(), vec![], vec![])).await;
    assert_eq!(r.result.unwrap().0.menus[0].title, "fast 김치볶음밥");
    assert!(
        r.store
            .snapshot()
            .iter()
            .any(|e| e.task_role == TASK_TIMEOUT_ESTIMATE)
    );

    // 냉장고 전용: fast 로 대체하지 않는다(LLM 호출 없음, 사용량은 워커 것 하나).
    // Phase 252: 만들 수 있는 실제 요리가 있으면 기존 오류 대신 그 요리를 돌려준다
    let r = run_with(
        s,
        success(empty, spent(), vec![]),
        MenuRecommendationRequest {
            fridge_only: true,
            ..Default::default()
        },
        vec![],
    )
    .await;
    let (out, model) = r.result.unwrap();
    assert_eq!(model, SYNTH_MODEL);
    assert!(out.fridge_only);
    assert!(!out.menus.is_empty());
    assert!(
        out.menus
            .iter()
            .all(fridge_server::ai::dish_catalog::is_catalog_fallback_menu)
    );
    assert!(r.fakes.openai.calls().is_empty());
    assert_eq!(r.store.snapshot().len(), 1);
}

// Phase 230: 워커가 연결 없이 보유로 둔 재료(품목 번호 없음)를 Rust 재확인이 부족 재료·양념으로 다시
// 옮기지 않는다. 워커가 옮겨 둔 부족 재료(검색 링크 포함)와 https 로 바꾼 레시피 주소도 그대로다.
#[tokio::test]
async fn phase230_worker_unlinked_owned_entries_are_not_moved_again() {
    // Phase 263: 예전 워커는 부족 재료에 쇼핑 검색 링크·가격 후보를 실어 보낸다 — 서버는 읽지 않고 버린다
    let link = json!({
        "channel": "ONLINE_SHOPPING", "store_name": "네이버쇼핑", "product_name": "대파",
        "price_krw": null, "price_display": "검색 결과에서 확인", "distance_or_delivery": null,
        "url": "https://search.shopping.naver.com/search/all?query=%EB%8C%80%ED%8C%8C",
        "note": "실시간 검색 없이 제공된 검색 링크",
    });
    let worker = AgentOutput::with_menus(
        "대한민국",
        vec![RecommendedMenu {
            recipe_url: Some("https://www.10000recipe.com/recipe/1".into()),
            available_ingredients: vec![
                avail("배추김치", Some(102)),
                avail("무", None),
                avail("소금", None),
            ],
            missing_ingredients: vec![MissingIngredient::named("대파")],
            ..RecommendedMenu::new("워커 김치찌개", "딥리서치 결과")
        }],
    );
    let mut worker_json = to_value(&worker);
    let old_missing = &mut worker_json["menus"][0]["missing_ingredients"][0];
    old_missing["online_shopping_options"] = json!([link]);
    old_missing["nearby_mart_options"] = json!([
        {"channel": "NEARBY_MART", "store_name": "이마트 탄현점", "product_name": "흙대파",
         "price_krw": 2980, "price_display": "2,980원"}
    ]);
    worker_json["menus"][0]["estimated_missing_cost_nearby_krw"] = json!(2980);
    let r = run(deep_settings(|_| {}), success(worker_json, vec![], vec![])).await;
    let (out, _) = r.result.unwrap();
    assert!(r.fakes.openai.calls().is_empty());
    let menu = &out.menus[0];
    let owned: Vec<(&str, Option<i64>)> = menu
        .available_ingredients
        .iter()
        .map(|a| (a.name.as_str(), a.matched_item_id))
        .collect();
    assert_eq!(
        owned,
        [("배추김치", Some(102)), ("무", None), ("소금", None)]
    );
    assert!(menu.pantry_seasonings.is_empty());
    assert_eq!(menu.missing_ingredients.len(), 1);
    assert_eq!(menu.missing_ingredients[0].name, "대파");
    let stored = out.to_json_string();
    let stored_json: Value = serde_json::from_str(&stored).unwrap();
    let kept = &stored_json["menus"][0];
    assert_eq!(
        kept["missing_ingredients"][0]["online_shopping_options"],
        json!([])
    );
    assert_eq!(
        kept["missing_ingredients"][0]["nearby_mart_options"],
        json!([])
    );
    assert_eq!(kept["estimated_missing_cost_nearby_krw"], Value::Null);
    for gone in ["네이버쇼핑", "이마트", "탄현", "2980", "search.shopping"] {
        assert!(!stored.contains(gone), "{gone}: {stored}");
    }
    assert_eq!(
        menu.recipe_url.as_deref(),
        Some("https://www.10000recipe.com/recipe/1")
    );
}
