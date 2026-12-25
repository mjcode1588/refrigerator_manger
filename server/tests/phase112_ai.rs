//! Phase 112: AI 추천 견고성 — OpenAI 형식 오류 수리, 전체 마감 안의 재시도·대체, 저장 결과 재검증,
//! 사용량 없는 응답 집계, 모델 이름 길이, 워커 응답 상한.

mod ai_support;
mod common;

use std::sync::{Arc, Mutex};
use std::time::Duration;

use async_trait::async_trait;
use serde_json::{Value, json};
use tokio::time::Instant;

use ai_support::*;
use common::TestApp;
use fridge_server::ai::AiServices;
use fridge_server::ai::agent::*;
use fridge_server::ai::llm::{
    DEADLINE_RESERVE, GeminiClient, GeminiRequest, HttpOpenAi, LlmError, MIN_CALL_TIMEOUT,
    OpenAiChat, deadline_call_timeout, retry_fits,
};
use fridge_server::ai::quota::{
    AiUsageContext, BUCKET_GEMINI_FREE, BUCKET_OPENAI_BULK, BUCKET_OPENAI_PREMIUM,
    MemoryUsageStore, ReservationRegistry, TASK_TIMEOUT_ESTIMATE,
};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, MissingIngredient, PriceOption,
    RecommendedMenu,
};
use fridge_server::ai::worker::{
    HttpPyWorker, PyWorkerApi, WORKER_MAX_BODY_BYTES, WorkerResult, WorkerSuccess,
    cap_worker_output,
};
use fridge_server::config::Settings;

// ---------------------------------------------------------------------------
// helpers
// ---------------------------------------------------------------------------

fn openai_settings(server: &MockServer, f: impl FnOnce(&mut Settings)) -> Arc<Settings> {
    let mut s = Settings::for_tests();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = "sk-test".into();
    s.openai_base_url = format!("{}/v1", server.base);
    s.openai_fallback_models = String::new();
    s.gemini_api_key = String::new();
    s.daiso_mcp_enabled = false;
    s.ai_strict_free_tier_guard = true;
    f(&mut s);
    Arc::new(s)
}

fn fake_settings(f: impl FnOnce(&mut Settings)) -> Arc<Settings> {
    let mut s = Settings::for_tests();
    s.ai_menu_mode = "live".into();
    s.ai_menu_pipeline = "fast".into();
    s.openai_api_key = "sk-test".into();
    s.gemini_api_key = "gm-test".into();
    s.daiso_mcp_enabled = false;
    s.ai_strict_free_tier_guard = true;
    f(&mut s);
    Arc::new(s)
}

fn ctx_for(s: &Arc<Settings>) -> AiUsageContext {
    AiUsageContext::new(
        s.clone(),
        Arc::new(MemoryUsageStore::default()),
        Arc::new(ReservationRegistry::default()),
        None,
    )
}

fn completion(content: &str) -> Value {
    json!({
        "id": "chatcmpl-1",
        "choices": [{"index": 0, "message": {"role": "assistant", "content": content}, "finish_reason": "stop"}],
        "usage": {"prompt_tokens": 1000, "completion_tokens": 200, "total_tokens": 1200}
    })
}

fn good_output() -> AgentOutput {
    AgentOutput::with_menus(
        "서울",
        vec![RecommendedMenu {
            recipe_url: Some("https://www.10000recipe.com/recipe/1".into()),
            available_ingredients: vec![AvailableIngredient {
                matched_item_id: Some(102),
                ..AvailableIngredient::named("배추김치")
            }],
            ..RecommendedMenu::new("김치볶음밥", "간단한 한 끼")
        }],
    )
}

fn items() -> Vec<InventoryItem> {
    vec![InventoryItem {
        id: 102,
        name: "배추김치".into(),
        category: "FRESH".into(),
        quantity: 1.0,
        unit: "포기".into(),
        expiry_date: None,
        memo: None,
        ..Default::default()
    }]
}

fn household() -> HouseholdInfo {
    HouseholdInfo {
        region_name: Some("서울 마포구".into()),
        preferred_marts: None,
        ..Default::default()
    }
}

fn roles(ctx: &AiUsageContext) -> Vec<(String, String)> {
    ctx.records
        .iter()
        .map(|r| (r.provider.clone(), r.task_role.clone()))
        .collect()
}

// ---------------------------------------------------------------------------
// 1. OpenAI 형식 오류 수리 · 429 분류
// ---------------------------------------------------------------------------

/// 스키마 검증에 실패한 OpenAI 응답은 대체 모델을 돌지 않고 수리(REPAIR)를 정확히 한 번 부른다.
#[tokio::test]
async fn openai_validation_failure_triggers_exactly_one_repair_call() {
    let fixed = good_output().to_json_string();
    let server = MockServer::start(move |_r, n| {
        let content = if n == 1 {
            "{\"menus\": \"oops\"}".to_string()
        } else {
            fixed.clone()
        };
        Some((200, "application/json", completion(&content).to_string()))
    })
    .await;
    // 대체 모델이 있어도 형식 오류는 수리로 넘긴다(모델 체인을 돌지 않음).
    let s = openai_settings(&server, |s| s.openai_fallback_models = "gpt-6-luna".into());
    let svc = AiServices::new(s.clone(), local_http())
        .with_openai(Arc::new(HttpOpenAi { http: local_http() }));
    let mut ctx = ctx_for(&s);
    let mut stage = String::new();
    let (out, _model) =
        synthesize_with_routing(&svc, &mut ctx, "SYS", "USER", &mut stage, None, "생성 중")
            .await
            .map_err(|e| format!("{e:?}"))
            .unwrap();
    assert_eq!(out.menus[0].title, "김치볶음밥");

    let reqs = server.requests();
    assert_eq!(reqs.len(), 2, "합성 1회 + 수리 1회");
    let repair_user = reqs[1].json()["messages"][1]["content"]
        .as_str()
        .unwrap()
        .to_string();
    assert!(repair_user.contains("검증에 실패했습니다"), "{repair_user}");
    assert!(repair_user.contains("{\"menus\": \"oops\"}"));
    assert_eq!(
        roles(&ctx),
        vec![
            (BUCKET_OPENAI_BULK.to_string(), "SYNTHESIS".to_string()),
            // auto 전략의 REPAIR 는 premium → bulk 순
            (BUCKET_OPENAI_PREMIUM.to_string(), "REPAIR".to_string()),
        ]
    );
}

/// 본문이 JSON 이 아닌 경우도 원문을 담아 수리 대상으로 넘긴다(8000자까지).
#[tokio::test]
async fn openai_non_json_content_is_structured_error_with_truncated_raw() {
    let long = format!("not json {}", "가".repeat(9000));
    let body = completion(&long).to_string();
    let server =
        MockServer::start(move |_r, _n| Some((200, "application/json", body.clone()))).await;
    let s = openai_settings(&server, |_| {});
    let outcome = HttpOpenAi { http: local_http() }
        .invoke_structured(&s, "gpt-5.6-luna", "s", "u")
        .await;
    let err = outcome.result.unwrap_err();
    assert_eq!(err.type_name, "StructuredOutputError");
    assert_eq!(err.structured_raw.unwrap().chars().count(), 8000);
    assert!(outcome.usage.is_some());
}

#[test]
fn rate_limit_classification_uses_status_code_not_substring() {
    let s = Settings::for_tests();
    // 문구에 "429" 가 들어 있을 뿐인 오류는 속도 제한이 아니다.
    let e = LlmError::new("RuntimeError", "unexpected token count 4290 in output");
    assert_eq!(
        classify_ai_exception(&s, &e, "synthesis", 10).code,
        "AI_RECOMMENDATION_FAILED"
    );
    // 상태 코드 429 는 문구와 관계없이 속도 제한.
    let e = LlmError {
        status_code: Some(429),
        ..LlmError::new("APIStatusError", "Error code: 429 - slow down")
    };
    let app = classify_ai_exception(&s, &e, "synthesis", 10);
    assert_eq!(app.code, "AI_RATE_LIMITED");
    assert_eq!(app.status.as_u16(), 429);
    // 기존 문자열 규칙(ratelimit·quota)은 그대로.
    let e = LlmError::new("RuntimeError", "insufficient_quota");
    assert_eq!(
        classify_ai_exception(&s, &e, "synthesis", 10).code,
        "AI_RATE_LIMITED"
    );
}

// ---------------------------------------------------------------------------
// 2. 전체 마감 안의 재시도·대체
// ---------------------------------------------------------------------------

#[test]
fn deadline_call_timeout_caps_by_remaining_minus_reserve() {
    let now = Instant::now();
    let configured = Duration::from_secs(45);
    assert_eq!(
        deadline_call_timeout(configured, None, now),
        Some(configured)
    );
    // 넉넉하면 설정값
    let far = now + Duration::from_secs(240);
    assert_eq!(
        deadline_call_timeout(configured, Some(far), now),
        Some(configured)
    );
    // 남은 50초 - 예약 20초 = 30초
    let mid = now + Duration::from_secs(50);
    assert_eq!(
        deadline_call_timeout(configured, Some(mid), now),
        Some(Duration::from_secs(50) - DEADLINE_RESERVE)
    );
    // 남는 몫이 최소 호출 시간보다 짧으면 보내지 않음
    let near = now + DEADLINE_RESERVE + MIN_CALL_TIMEOUT - Duration::from_millis(1);
    assert_eq!(deadline_call_timeout(configured, Some(near), now), None);
    // 이미 지난 마감
    assert_eq!(
        deadline_call_timeout(configured, Some(now), now + Duration::from_secs(1)),
        None
    );
    // 재시도: 기다린 뒤에도 최소 호출 시간이 남아야 함
    assert!(retry_fits(Duration::from_secs(60), None, now));
    assert!(retry_fits(Duration::from_secs(1), Some(far), now));
    assert!(!retry_fits(
        Duration::from_secs(60),
        Some(now + Duration::from_secs(70)),
        now
    ));
}

/// 재시도 대기 뒤 남은 시간이 최소 호출 시간보다 짧으면 기다리지 않고 바로 실패한다.
/// (`Retry-After` 가 없으면 기본 0.5초 대기 — 마감을 예약분 + 최소 호출 시간 + 0.3초로 둔다.)
#[tokio::test]
async fn openai_retry_wait_beyond_deadline_is_skipped() {
    let server = MockServer::start(|_r, _n| {
        Some((
            429,
            "application/json",
            json!({"error": {"message": "slow down"}}).to_string(),
        ))
    })
    .await;
    let s = openai_settings(&server, |_| {});
    let started = std::time::Instant::now();
    let deadline =
        Instant::now() + DEADLINE_RESERVE + MIN_CALL_TIMEOUT + Duration::from_millis(300);
    let outcome = HttpOpenAi { http: local_http() }
        .invoke_structured_by(&s, "gpt-5.6-luna", "s", "u", Some(deadline))
        .await;
    let err = outcome.result.unwrap_err();
    assert_eq!(err.status_code, Some(429));
    assert!(!err.is_openai_insufficient_quota());
    assert_eq!(server.requests().len(), 1, "재시도 없음");
    assert!(started.elapsed() < Duration::from_secs(5));
}

/// 마감이 넉넉하면 재시도 동작(1회)은 그대로다.
#[tokio::test]
async fn openai_retry_still_happens_with_ample_deadline() {
    let content = good_output().to_json_string();
    let server = MockServer::start(move |_r, n| {
        if n == 1 {
            Some((500, "application/json", "{}".into()))
        } else {
            Some((200, "application/json", completion(&content).to_string()))
        }
    })
    .await;
    let s = openai_settings(&server, |_| {});
    let outcome = HttpOpenAi { http: local_http() }
        .invoke_structured_by(
            &s,
            "gpt-5.6-luna",
            "s",
            "u",
            Some(Instant::now() + Duration::from_secs(240)),
        )
        .await;
    assert!(outcome.result.is_ok());
    assert_eq!(server.requests().len(), 2);
}

/// 남은 시간이 예약분 + 최소 호출 시간보다 짧으면 요청을 보내지 않고 `AI_TIMEOUT` 으로 분류된다.
#[tokio::test]
async fn openai_call_is_skipped_when_deadline_is_too_close() {
    let server = MockServer::start(|_r, _n| Some((200, "application/json", "{}".into()))).await;
    let s = openai_settings(&server, |_| {});
    let outcome = HttpOpenAi { http: local_http() }
        .invoke_structured_by(
            &s,
            "gpt-5.6-luna",
            "s",
            "u",
            Some(Instant::now() + Duration::from_secs(10)),
        )
        .await;
    let err = outcome.result.unwrap_err();
    assert!(err.is_deadline_skipped());
    assert!(!err.may_have_consumed());
    assert!(server.requests().is_empty());
    assert_eq!(
        classify_ai_exception(&s, &err, "synthesis", 230_000).code,
        "AI_TIMEOUT"
    );

    // Gemini 도 같은 규칙
    let client = GeminiClient {
        api_key: "gm".into(),
        model: "gemini-3.8-flash".into(),
        fallback_models: vec!["gemini-3.5-flash-lite".into()],
        timeout_seconds: 30.0,
        thinking_budget: 0,
        max_output_tokens: 100,
        base_url: format!("{}/v1beta", server.base),
        http: local_http(),
    };
    let outcome = client
        .generate(GeminiRequest {
            prompt: "x",
            system_instruction: None,
            use_search: false,
            response_schema: None,
            deadline: Some(Instant::now() + Duration::from_secs(10)),
        })
        .await;
    let err = outcome.result.unwrap_err();
    assert!(err.is_gemini() && err.is_deadline_skipped());
    assert!(server.requests().is_empty());
}

/// `429 insufficient_quota` 는 재시도하지 않는다.
#[tokio::test]
async fn openai_insufficient_quota_is_not_retried() {
    let server = MockServer::start(|_r, _n| {
        Some((
            429,
            "application/json",
            json!({"error": {"message": "You exceeded your current quota", "type": "insufficient_quota", "code": "insufficient_quota"}})
                .to_string(),
        ))
    })
    .await;
    let s = openai_settings(&server, |_| {});
    let outcome = HttpOpenAi { http: local_http() }
        .invoke_structured(&s, "gpt-5.6-luna", "s", "u")
        .await;
    let err = outcome.result.unwrap_err();
    assert!(err.is_openai_insufficient_quota());
    assert!(err.is_quota_error());
    assert_eq!(server.requests().len(), 1);
}

fn insufficient_quota() -> LlmError {
    LlmError {
        status_code: Some(429),
        quota_exhausted: true,
        ..LlmError::new(
            "OpenAIRateLimitError",
            "Error code: 429 - You exceeded your current quota",
        )
    }
}

/// `insufficient_quota` 를 받으면 같은 공급자의 나머지 모델·버킷을 건너뛰고 Gemini 로 넘어간다.
#[tokio::test]
async fn insufficient_quota_skips_rest_of_openai_chain_and_uses_gemini() {
    // balanced_premium: SYNTHESIS = premium → bulk → gemini, bulk 체인에는 대체 모델도 있음
    let s = fake_settings(|s| s.openai_fallback_models = "gpt-6-luna".into());
    let fakes = Fakes::new(good_output(), Some((100, 10, 110)));
    fakes.openai.push(Err(insufficient_quota()));
    let svc = fakes.services(s.clone());
    let mut ctx = AiUsageContext::new(
        s.clone(),
        Arc::new(MemoryUsageStore::default()),
        Arc::new(ReservationRegistry::default()),
        Some("balanced_premium"),
    );
    let mut stage = String::new();
    let (_out, model) =
        synthesize_with_routing(&svc, &mut ctx, "SYS", "USER", &mut stage, None, "생성 중")
            .await
            .map_err(|e| format!("{e:?}"))
            .unwrap();
    assert_eq!(model, "gemini-3.8-flash");
    assert_eq!(fakes.openai.calls().len(), 1, "{:?}", fakes.openai.models());
    assert!(ctx.openai_insufficient_quota);
}

/// 작업 마감이 LLM 호출까지 전달된다.
#[tokio::test]
async fn job_deadline_reaches_llm_calls() {
    let s = fake_settings(|_| {});
    let fakes = Fakes::new(good_output(), Some((100, 10, 110)));
    let svc = fakes.services(s.clone());
    let mut ctx = ctx_for(&s);
    let deadline = Instant::now() + Duration::from_secs(200);
    ctx.deadline = Some(deadline);
    generate_menu_recommendation(
        &svc,
        &household(),
        &items(),
        &MenuRecommendationRequest::default(),
        None,
        &mut ctx,
    )
    .await
    .unwrap();
    let openai = fakes.openai.deadlines.lock().unwrap().clone();
    assert!(!openai.is_empty());
    assert!(openai.iter().all(|d| *d == Some(deadline)));
    let gemini = fakes.gemini.calls();
    assert!(!gemini.is_empty());
    assert!(gemini.iter().all(|c| c.deadline == Some(deadline)));
}

// ---------------------------------------------------------------------------
// 3. 저장 결과 재검증
// ---------------------------------------------------------------------------

#[test]
fn no_search_links_fit_url_limit() {
    let long_title = "아주긴메뉴이름".repeat(21); // 147자, 인코딩하면 1,300자 넘음
    let mut miss = MissingIngredient::named(&"재".repeat(150));
    miss.category = "ETC".into();
    let out = AgentOutput::with_menus(
        "서울",
        vec![RecommendedMenu {
            missing_ingredients: vec![miss],
            ..RecommendedMenu::new(&long_title, "요약")
        }],
    );
    let out = apply_no_search_links(out, true);
    let recipe = out.menus[0].recipe_url.clone().unwrap();
    assert!(recipe.len() <= MAX_RESULT_URL_CHARS, "{}", recipe.len());
    assert!(recipe.starts_with("https://www.10000recipe.com/recipe/list.html?q=%EC%95%84"));
    // 글자 중간에서 자르지 않음(디코딩 가능)
    let q = recipe.split_once("q=").unwrap().1;
    let decoded = urlencoding::decode(q).unwrap();
    assert!(long_title.starts_with(decoded.as_ref()));
    let shop = out.menus[0].missing_ingredients[0].online_shopping_options[0]
        .url
        .clone()
        .unwrap();
    assert!(shop.len() <= MAX_RESULT_URL_CHARS);
    // 짧은 검색어는 그대로
    assert_eq!(
        bounded_search_link("https://x.test/?q=", "두부"),
        "https://x.test/?q=%EB%91%90%EB%B6%80"
    );
    // 저장 전 재검증 통과
    assert!(validate_for_storage(&out, None).is_ok());
}

#[test]
fn resolved_region_is_truncated_to_120_chars() {
    let hh = HouseholdInfo {
        region_name: Some("가".repeat(100)),
        preferred_marts: None,
        ..Default::default()
    };
    let req = MenuRecommendationRequest {
        latitude: Some(37.4979),
        longitude: Some(127.0276),
        ..Default::default()
    };
    let region = resolve_region_label(&hh, &req);
    assert_eq!(region.chars().count(), RESOLVED_REGION_MAX_CHARS);
    // Phase 115: 메뉴 0개는 저장 전 검사에서 실패하므로 메뉴 하나로 지역 길이만 확인한다.
    let out = AgentOutput::with_menus(&region, vec![RecommendedMenu::new("김치찌개", "요약")]);
    assert!(validate_for_storage(&out, None).is_ok());
    // 짧은 이름은 그대로
    let hh = HouseholdInfo {
        region_name: Some("서울".into()),
        preferred_marts: None,
        ..Default::default()
    };
    assert_eq!(
        resolve_region_label(&hh, &req),
        "서울 (GPS 37.4979, 127.0276)"
    );
}

#[test]
fn price_totals_saturate_and_prices_are_capped() {
    let opt = |p: i64| PriceOption {
        channel: "NEARBY_MART".into(),
        store_name: "마트".into(),
        product_name: "상품".into(),
        price_krw: Some(p),
        price_display: "비쌈".into(),
        distance_or_delivery: None,
        url: None,
        note: None,
    };
    let missing: Vec<MissingIngredient> = (0..3)
        .map(|i| MissingIngredient {
            nearby_mart_options: vec![opt(i64::MAX)],
            online_shopping_options: vec![opt(i64::MAX - i)],
            ..MissingIngredient::named("두부")
        })
        .collect();
    let (out, nearby, online) = verify_price_options(&missing);
    assert_eq!(nearby, Some(3 * MAX_PRICE_KRW));
    assert_eq!(online, Some(3 * MAX_PRICE_KRW));
    assert_eq!(out[0].nearby_mart_options[0].price_krw, Some(MAX_PRICE_KRW));
}

#[test]
fn validate_for_storage_rejects_output_that_fails_its_own_validator() {
    let bad = AgentOutput::with_menus(
        "서울",
        // Phase 223: 긴 제목은 이제 잘려서 통과한다 → 여전히 실패하는 빈 제목으로 확인
        vec![RecommendedMenu::new("", "요약")],
    );
    let err = validate_for_storage(&bad, Some(1)).unwrap_err();
    assert_eq!(err.code, "AI_RECOMMENDATION_FAILED");
    assert_eq!(err.status.as_u16(), 502);
    assert_eq!(err.details["stage"], "validate_result");
    assert!(validate_for_storage(&good_output(), Some(1)).is_ok());
}

fn oversized_stub(
    _inv: &[InventoryRow],
    _req: &MenuRecommendationRequest,
    region: &str,
    _marts: Option<&str>,
) -> AgentOutput {
    AgentOutput::with_menus(
        region,
        // Phase 223: 긴 제목은 이제 잘려서 통과한다 → 여전히 실패하는 빈 제목으로 확인
        vec![RecommendedMenu::new("", "요약")],
    )
}

/// 다시 읽을 수 없는 결과는 저장하지 않고 FAILED 로 기록하며 일일 한도를 차감하지 않는다.
#[tokio::test]
async fn unreadable_result_is_recorded_as_failed_not_saved() {
    let mut app = TestApp::with_settings(|s| {
        s.ai_menu_mode = "stub".into();
        s.ai_menu_daily_limit_per_household = 1;
        s.rate_limit_enabled = false;
    })
    .await;
    reconfigure(
        &mut app,
        |_| {},
        |s| {
            Fakes::new(AgentOutput::default(), None)
                .services(s)
                .with_stub_generator(Arc::new(oversized_stub))
        },
    );
    let (_uid, token) = app.seed_user("재검증", None).await;
    let hh = app.seed_household(_uid, "재검증가구").await;
    add_item(&app, hh, _uid, "배추김치", 3, "FRESH").await;
    let r = app
        .post(&menu_url(hh), Some(&token), json!({"servings": 2}))
        .await;
    assert_eq!(r.status, 502, "{}", r.text());
    assert_eq!(r.json()["error"]["code"], "AI_RECOMMENDATION_FAILED");
    let history = app.get(&menu_url(hh), Some(&token)).await.json();
    assert_eq!(history[0]["status"], "FAILED");
    assert_eq!(history[0]["error_code"], "AI_RECOMMENDATION_FAILED");
    assert_eq!(status(&app, &token, hh).await["used_today"], 0);
}

// ---------------------------------------------------------------------------
// 4. 사용량 없는 응답 집계
// ---------------------------------------------------------------------------

#[tokio::test]
async fn openai_response_without_usage_records_reservation_estimate() {
    let s = fake_settings(|s| s.gemini_api_key = String::new());
    let fakes = Fakes::new(good_output(), None);
    let svc = fakes.services(s.clone());
    let mut ctx = ctx_for(&s);
    let mut stage = String::new();
    synthesize_with_routing(&svc, &mut ctx, "SYS", "USER", &mut stage, None, "생성 중")
        .await
        .map_err(|e| format!("{e:?}"))
        .unwrap();
    assert_eq!(
        roles(&ctx),
        vec![(
            BUCKET_OPENAI_BULK.to_string(),
            TASK_TIMEOUT_ESTIMATE.to_string()
        )]
    );
    assert_eq!(
        ctx.records[0].total_tokens,
        s.ai_menu_estimated_tokens_per_run
    );

    // 사용량이 있으면 실제 값만 기록
    let fakes = Fakes::new(good_output(), Some((100, 10, 110)));
    let svc = fakes.services(s.clone());
    let mut ctx = ctx_for(&s);
    synthesize_with_routing(&svc, &mut ctx, "SYS", "USER", &mut stage, None, "생성 중")
        .await
        .map_err(|e| format!("{e:?}"))
        .unwrap();
    assert_eq!(
        roles(&ctx),
        vec![(BUCKET_OPENAI_BULK.to_string(), "SYNTHESIS".to_string())]
    );
}

#[tokio::test]
async fn gemini_grounded_response_without_usage_records_estimate_with_search() {
    let s = fake_settings(|_| {});
    let fakes = Fakes::new(good_output(), Some((100, 10, 110)));
    *fakes.gemini.usage_missing.lock().unwrap() = true;
    let svc = fakes.services(s.clone());
    let mut ctx = ctx_for(&s);
    let text = grounded_research(&svc, &mut ctx, "RECIPE_RESEARCH", "김치 레시피")
        .await
        .unwrap();
    assert!(text.is_some());
    assert_eq!(ctx.records.len(), 1);
    assert_eq!(ctx.records[0].provider, BUCKET_GEMINI_FREE);
    assert_eq!(ctx.records[0].task_role, TASK_TIMEOUT_ESTIMATE);
    assert_eq!(ctx.records[0].search_calls, 1);
}

// ---------------------------------------------------------------------------
// 4·6. 워커: 사용량 없는 성공, 목록 상한, 본문 크기 상한
// ---------------------------------------------------------------------------

struct FakeWorker(Mutex<WorkerResult>);

#[async_trait]
impl PyWorkerApi for FakeWorker {
    async fn run_deepagents(&self, _settings: &Settings, _body: &Value) -> WorkerResult {
        self.0.lock().unwrap().clone()
    }
}

fn deep_settings() -> Arc<Settings> {
    fake_settings(|s| {
        s.ai_menu_pipeline = "deepagents".into();
        s.openai_fallback_models = String::new();
        s.py_ai_worker_url = "http://ai-worker.invalid:8100".into();
        s.py_ai_worker_token = "t".into();
    })
}

fn many_menus() -> AgentOutput {
    let menu = RecommendedMenu {
        available_ingredients: (0..30)
            .map(|i| AvailableIngredient::named(&format!("재료{i}")))
            .chain(std::iter::once(AvailableIngredient {
                matched_item_id: Some(102),
                ..AvailableIngredient::named("배추김치")
            }))
            .collect(),
        pantry_seasonings: (0..30).map(|i| format!("양념{i}")).collect(),
        missing_ingredients: (0..25)
            .map(|i| MissingIngredient::named(&format!("부족{i}")))
            .collect(),
        ..RecommendedMenu::new("워커 메뉴", "요약")
    };
    AgentOutput::with_menus("서울", vec![menu; 8])
}

#[tokio::test]
async fn worker_success_without_usage_records_estimate_and_caps_lists() {
    let s = deep_settings();
    let output: Value = serde_json::from_str(&many_menus().to_json_string()).unwrap();
    let worker = Arc::new(FakeWorker(Mutex::new(Ok(WorkerSuccess {
        output,
        synthesis_model: "m".repeat(80),
        usage: vec![],
        notices: vec![],
        route: None,
        trace: None,
    }))));
    let fakes = Fakes::new(good_output(), Some((100, 10, 110)));
    let svc = fakes.services(s.clone()).with_py_worker(worker);
    let mut ctx = ctx_for(&s);
    let (out, model) = generate_menu_recommendation(
        &svc,
        &household(),
        &items(),
        &MenuRecommendationRequest::default(),
        None,
        &mut ctx,
    )
    .await
    .unwrap();
    assert_eq!(model.len(), 80, "모델 이름 자르기는 저장 시점");
    assert_eq!(out.menus.len(), 5);
    let m = &out.menus[0];
    assert!(m.available_ingredients.len() <= 20);
    assert!(m.missing_ingredients.len() <= 20);
    assert!(m.pantry_seasonings.len() <= 20);
    assert_eq!(
        roles(&ctx),
        vec![(
            BUCKET_OPENAI_BULK.to_string(),
            TASK_TIMEOUT_ESTIMATE.to_string()
        )]
    );
    assert!(
        fakes.openai.calls().is_empty(),
        "워커 성공 → fast 폴백 없음"
    );
}

#[test]
fn cap_worker_output_limits_menus_and_lists() {
    let mut out = many_menus();
    for m in &mut out.menus {
        m.missing_ingredients[0].nearby_mart_options = vec![
            PriceOption {
                channel: "NEARBY_MART".into(),
                store_name: "마트".into(),
                product_name: "상품".into(),
                price_krw: Some(1),
                price_display: "1원".into(),
                distance_or_delivery: None,
                url: None,
                note: None,
            };
            25
        ];
        m.used_expiring_items = vec!["x".into(); 25];
    }
    cap_worker_output(&mut out);
    assert_eq!(out.menus.len(), 5);
    for m in &out.menus {
        assert_eq!(m.available_ingredients.len(), 20);
        assert_eq!(m.missing_ingredients.len(), 20);
        assert_eq!(m.pantry_seasonings.len(), 20);
        assert_eq!(m.used_expiring_items.len(), 20);
        assert_eq!(m.missing_ingredients[0].nearby_mart_options.len(), 20);
    }
}

#[tokio::test]
async fn worker_body_over_limit_is_invalid_and_may_have_consumed() {
    let big = format!(
        "{{\"output\": {{\"menus\": []}}, \"pad\": \"{}\"}}",
        "x".repeat(WORKER_MAX_BODY_BYTES)
    );
    let server =
        MockServer::start(move |_r, _n| Some((200, "application/json", big.clone()))).await;
    let mut s = (*deep_settings()).clone();
    s.py_ai_worker_url = server.base.clone();
    let err = HttpPyWorker { http: local_http() }
        .run_deepagents(&s, &json!({}))
        .await
        .unwrap_err();
    assert!(err.to_string().contains("exceeds"), "{err}");
    assert!(err.may_have_consumed());

    // 상한 안의 본문은 그대로 읽는다
    let small = json!({"output": {"menus": []}, "synthesis_model": "m", "usage": []}).to_string();
    let server =
        MockServer::start(move |_r, _n| Some((200, "application/json", small.clone()))).await;
    s.py_ai_worker_url = server.base.clone();
    let ok = HttpPyWorker { http: local_http() }
        .run_deepagents(&s, &json!({}))
        .await
        .unwrap();
    assert_eq!(ok.synthesis_model, "m");
}

// ---------------------------------------------------------------------------
// 5. 모델 이름 길이
// ---------------------------------------------------------------------------

#[tokio::test]
async fn long_model_name_is_truncated_to_64_chars() {
    let long = "m".repeat(70);
    let long2 = long.clone();
    let app = TestApp::with_settings(move |s| {
        s.ai_menu_mode = "stub".into();
        s.openai_model = long2.clone();
        s.openai_bulk_model = long2;
        s.rate_limit_enabled = false;
    })
    .await;
    let (uid, token) = app.seed_user("모델이름", None).await;
    let hh = app.seed_household(uid, "모델가구").await;
    add_item(&app, hh, uid, "배추김치", 3, "FRESH").await;

    // 비동기: RUNNING 행(설정 bulk 모델 이름)도 64자
    let r = app
        .post(
            &format!("{}?async_mode=true", menu_url(hh)),
            Some(&token),
            json!({"servings": 2}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["model_name"].as_str().unwrap().len(), 64);
    let detail = wait_job(&app, &token, hh, r.json()["id"].as_i64().unwrap()).await;
    assert_eq!(detail["status"], "SUCCEEDED", "{detail}");
    assert_eq!(detail["model_name"].as_str().unwrap(), &long[..64]);
    let n = count(
        &app,
        "SELECT COUNT(*) FROM menu_recommendations WHERE LENGTH(model_name) = 64",
    )
    .await;
    assert_eq!(n, 1);
}
