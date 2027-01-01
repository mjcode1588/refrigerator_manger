//! Phase 257 — 요청마다 만든 응답 형식(`catalog_title`)을 제공자가 거절할 때의 안전장치.
//!
//! - 끄는 스위치 `AI_CATALOG_CHOICE_ENABLED=false`: 그 칸도 프롬프트의 그 규칙 한 줄도 없다(Phase 256 과 같다).
//! - 그 형식으로 부른 호출이 HTTP 400·422 등(요청 자체를 거절)으로 실패하면 같은 모델을 고정 형식 + 그 규칙 줄을
//!   뺀 프롬프트로 한 번 다시 부른다. 그 요청의 남은 호출(다른 모델·수리)도 고정 형식이다.
//! - 다시 부른 호출이 받아들여지면 그 제공자를 30분 동안 기억해 다음 요청부터는 처음부터 고정 형식으로 간다.
//! - 시간 초과·5xx·429·인증 오류는 해당하지 않는다(기존 처리 그대로).
//! - 실행 요약 `catalog.schema_fallback`(true, 일어난 실행에만).
//!
//! 실제 제공자 호출은 없다(가짜 LLM). 워커 쪽 같은 검사는
//! `legacy/fastapi-server/tests/test_phase257_schema_fallback.py`.

mod ai_support;
mod common;

use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use async_trait::async_trait;
use serde_json::{Value, json};

use ai_support::*;
use fridge_server::ai::AiServices;
use fridge_server::ai::agent::*;
use fridge_server::ai::dish_catalog::{
    CATALOG_CHOICE_PROMPT_RULE, CATALOG_CHOICE_PROMPT_RULE_STRICT, CATALOG_TITLE_FIELD,
    DishCandidate, catalog_choice_titles,
};
use fridge_server::ai::llm::{
    CATALOG_SCHEMA_REJECT_WINDOW, CatalogSchemaGuard, GeminiApi, GeminiClient, GeminiOutcome,
    GeminiRequest, GeminiResult, HttpOpenAi, LlmError, OpenAiChat, OpenAiOutcome,
    SCHEMA_PROVIDER_GEMINI, SCHEMA_PROVIDER_OPENAI, SCHEMA_REJECTION_STATUSES, TokenUsage,
    gemini_response_schema_for, is_provider_call_timeout, openai_response_format_for,
    openai_status_error, schema_rejection_status, static_retry_confirms_schema_rejection,
};
use fridge_server::ai::quota::{AiUsageContext, MemoryUsageStore, ReservationRegistry};
use fridge_server::ai::schema::{
    AgentOutput, AvailableIngredient, MenuRecommendationRequest, RecommendedMenu,
};
use fridge_server::ai::trace::TraceOutcome;
use fridge_server::config::Settings;

// ---------------------------------------------------------------------------
// 가짜 LLM
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
struct Call {
    model: String,
    user: String,
    /// 요청마다 만든 형식(`catalog_title`)으로 불렀는지
    catalog: bool,
}

/// 요청마다 만든 형식으로 부르면 `on_catalog` 오류를 돌려주는 가짜 OpenAI. 상태 오류(4xx·5xx)에는 실제처럼
/// 사용량이 없다.
struct PickyOpenAi {
    /// 그 형식을 받아들였을 때의 답(`catalog_title` 있음)
    with_choice: AgentOutput,
    /// 고정 형식의 답
    plain: AgentOutput,
    on_catalog: Mutex<Option<LlmError>>,
    /// 고정 형식 호출의 대본(비면 `plain`)
    static_script: Mutex<VecDeque<Result<AgentOutput, LlmError>>>,
    calls: Mutex<Vec<Call>>,
}

impl PickyOpenAi {
    fn new(on_catalog: Option<LlmError>) -> Arc<Self> {
        Arc::new(PickyOpenAi {
            with_choice: AgentOutput::with_menus(
                "서울",
                vec![
                    picked(
                        "돼지고기김치찌개",
                        "돼지고기 두부 대파 스튜",
                        &[("돼지고기", 1), ("김치", 2)],
                    ),
                    picked("후보에 없음", "계란말이", &[("계란", 4)]),
                ],
            ),
            plain: AgentOutput::with_menus(
                "서울",
                vec![
                    owned("두부김치", &[("두부", 3), ("김치", 2)]),
                    owned("계란말이", &[("계란", 4)]),
                ],
            ),
            on_catalog: Mutex::new(on_catalog),
            static_script: Mutex::new(VecDeque::new()),
            calls: Mutex::new(vec![]),
        })
    }

    fn calls(&self) -> Vec<Call> {
        self.calls.lock().unwrap().clone()
    }

    fn push_static(&self, step: Result<AgentOutput, LlmError>) {
        self.static_script.lock().unwrap().push_back(step);
    }
}

const USAGE: TokenUsage = TokenUsage {
    input_tokens: 100,
    output_tokens: 10,
    total_tokens: 110,
    search_calls: 0,
};

#[async_trait]
impl OpenAiChat for PickyOpenAi {
    async fn invoke_structured(
        &self,
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
    ) -> OpenAiOutcome {
        self.invoke_structured_with(settings, model, system, user, None, None)
            .await
    }

    async fn invoke_structured_with(
        &self,
        _settings: &Settings,
        model: &str,
        _system: &str,
        user: &str,
        _deadline: Option<tokio::time::Instant>,
        response_format: Option<&Value>,
    ) -> OpenAiOutcome {
        let catalog = response_format.is_some();
        if let Some(f) = response_format {
            assert!(f.to_string().contains(CATALOG_TITLE_FIELD));
        }
        self.calls.lock().unwrap().push(Call {
            model: model.into(),
            user: user.into(),
            catalog,
        });
        let result = if catalog {
            match self.on_catalog.lock().unwrap().clone() {
                Some(e) => Err(e),
                None => Ok(self.with_choice.clone()),
            }
        } else {
            self.static_script
                .lock()
                .unwrap()
                .pop_front()
                .unwrap_or_else(|| Ok(self.plain.clone()))
        };
        // 응답(2xx)을 받은 호출만 사용량이 있다
        let usage = match &result {
            Ok(_) => Some(USAGE),
            Err(e) if e.structured_raw.is_some() => Some(USAGE),
            Err(_) => None,
        };
        OpenAiOutcome { usage, result }
    }
}

/// `responseSchema` 에 `catalog_title` 이 있으면 `on_catalog` 오류를 돌려주는 가짜 Gemini.
struct PickyGemini {
    on_catalog: Option<LlmError>,
    text: String,
    /// (프롬프트, 그 형식으로 불렀는지) — 합성 호출만
    calls: Mutex<Vec<(String, bool)>>,
}

#[async_trait]
impl GeminiApi for PickyGemini {
    async fn generate(&self, _settings: &Settings, req: GeminiRequest<'_>) -> GeminiOutcome {
        let ok = |text: String| {
            let r = GeminiResult {
                text,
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
        };
        let Some(schema) = req.response_schema else {
            return ok("검색 결과".into());
        };
        let catalog = schema.to_string().contains(CATALOG_TITLE_FIELD);
        self.calls
            .lock()
            .unwrap()
            .push((req.prompt.to_string(), catalog));
        match (&self.on_catalog, catalog) {
            (Some(e), true) => GeminiOutcome {
                usage: None,
                result: Err(e.clone()),
            },
            _ => ok(self.text.clone()),
        }
    }
}

// ---------------------------------------------------------------------------
// 도구
// ---------------------------------------------------------------------------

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

fn settings_with(openai: bool, gemini: bool, f: impl FnOnce(&mut Settings)) -> Arc<Settings> {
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
    // 대체 모델(`gpt-next`)이 무료 모델 목록 밖이어도 체인에 남게 한다
    s.ai_strict_free_tier_guard = false;
    s.ai_routing_strategy = "auto".into();
    s.gemini_daily_search_limit = 20;
    s.gemini_daily_request_limit = 1000;
    s.openai_bulk_model = "gpt-bulk".into();
    s.openai_premium_model = "gpt-premium".into();
    s.openai_fallback_models = "gpt-next".into();
    f(&mut s);
    Arc::new(s)
}

fn settings() -> Arc<Settings> {
    settings_with(true, false, |_| {})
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

/// 손으로 돌리는 시계.
#[derive(Clone)]
struct Clock {
    base: Instant,
    offset: Arc<Mutex<Duration>>,
}

impl Clock {
    fn new() -> Self {
        Clock {
            base: Instant::now(),
            offset: Arc::new(Mutex::new(Duration::ZERO)),
        }
    }

    fn advance(&self, d: Duration) {
        *self.offset.lock().unwrap() += d;
    }

    fn guard(&self) -> Arc<CatalogSchemaGuard> {
        let c = self.clone();
        Arc::new(CatalogSchemaGuard::with_clock(move || {
            c.base + *c.offset.lock().unwrap()
        }))
    }
}

fn services(s: &Arc<Settings>, openai: Arc<PickyOpenAi>) -> AiServices {
    Fakes::new(AgentOutput::default(), None)
        .services(s.clone())
        .with_openai(openai)
}

struct Done {
    result: Result<AgentOutput, String>,
    trace: Value,
    /// 사용량 기록 (모델, 단계)
    records: Vec<(String, String)>,
}

async fn run(svc: &AiServices, s: &Arc<Settings>) -> Done {
    run_with(svc, s, &MenuRecommendationRequest::default()).await
}

async fn run_with(
    svc: &AiServices,
    s: &Arc<Settings>,
    request: &MenuRecommendationRequest,
) -> Done {
    let mut ctx = new_ctx(s);
    let result =
        generate_menu_recommendation(svc, &household(), &fridge(), request, None, &mut ctx)
            .await
            .map(|(out, _)| out)
            .map_err(|e| e.code.to_string());
    let trace: Value =
        serde_json::from_str(&ctx.trace.build(&TraceOutcome::default()).unwrap()).unwrap();
    Done {
        result,
        trace,
        records: ctx
            .records
            .iter()
            .map(|r| (r.model_name.clone(), r.task_role.clone()))
            .collect(),
    }
}

/// 고르는 칸의 규칙 줄 수(Phase 267: 후보에서만 고르게 하는 요청의 규칙 줄도 같은 자리의 같은 줄이다).
fn rule_lines(prompt: &str) -> usize {
    prompt
        .lines()
        .filter(|l| *l == CATALOG_CHOICE_PROMPT_RULE || *l == CATALOG_CHOICE_PROMPT_RULE_STRICT)
        .count()
}

fn bad_request() -> LlmError {
    openai_status_error(
        400,
        r#"{"error":{"message":"Invalid schema for response_format 'MenuRecommendationAgentOutput'","type":"invalid_request_error","param":"response_format","code":null}}"#,
    )
}

fn titles(out: &AgentOutput) -> Vec<String> {
    out.menus.iter().map(|m| m.title.clone()).collect()
}

// ---------------------------------------------------------------------------
// 오류 분류
// ---------------------------------------------------------------------------

#[test]
fn only_request_rejections_count_as_schema_rejections() {
    // Phase 257: 요청 자체를 거절한 것으로 보는 상태는 400(OpenAI invalid_request_error·Gemini
    // INVALID_ARGUMENT)과 422 뿐이다
    assert_eq!(SCHEMA_REJECTION_STATUSES, [400, 422]);
    for status in [400u16, 422] {
        assert_eq!(
            schema_rejection_status(&openai_status_error(status, "{}")),
            Some(status)
        );
        assert_eq!(
            schema_rejection_status(&LlmError::gemini("Gemini HTTP", Some(status), false)),
            Some(status)
        );
    }
    // 그 밖의 4xx(없어진 모델 404 등)·인증·시간 초과·한도·5xx 는 아니다(기존 처리 그대로)
    for status in [
        401u16, 403, 404, 405, 408, 409, 410, 413, 429, 500, 502, 503, 529,
    ] {
        assert_eq!(
            schema_rejection_status(&openai_status_error(status, "{}")),
            None,
            "{status}"
        );
        assert_eq!(
            schema_rejection_status(&LlmError::gemini(
                "Gemini HTTP",
                Some(status),
                status == 429
            )),
            None,
            "{status}"
        );
    }
    // 네트워크 오류·마감으로 보내지 않음·2xx 뒤의 실패(형식 검증·거절·빈 본문)도 아니다
    for e in [
        LlmError::new("OpenAITimeoutError", "Request timed out."),
        LlmError::new("OpenAIConnectionError", "Connection error."),
        LlmError::deadline_skipped(false),
        LlmError::deadline_skipped(true),
        LlmError::gemini("Gemini network error (ReadTimeout)", None, false),
        LlmError::gemini("Gemini returned an empty candidate", Some(200), false),
        LlmError::structured("bad", "{}"),
        LlmError::new("OpenAIRefusalError", "no"),
    ] {
        assert_eq!(schema_rejection_status(&e), None, "{e}");
    }
    // 고정 형식으로 다시 부른 결과가 "형식이 문제였다"를 확인해 주는 경우
    assert!(static_retry_confirms_schema_rejection(&Ok::<(), LlmError>(
        ()
    )));
    assert!(static_retry_confirms_schema_rejection(&Err::<(), _>(
        LlmError::structured("bad", "{}")
    )));
    assert!(static_retry_confirms_schema_rejection(&Err::<(), _>(
        LlmError::gemini("Gemini returned an empty candidate", Some(200), false)
    )));
    for e in [
        bad_request(),
        openai_status_error(500, "{}"),
        openai_status_error(429, "{}"),
        LlmError::new("OpenAITimeoutError", "Request timed out."),
        LlmError::deadline_skipped(false),
    ] {
        assert!(!static_retry_confirms_schema_rejection(&Err::<(), _>(e)));
    }
}

#[test]
fn guard_remembers_a_provider_for_thirty_minutes() {
    assert_eq!(CATALOG_SCHEMA_REJECT_WINDOW, Duration::from_secs(1800));
    let clock = Clock::new();
    let guard = clock.guard();
    assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI));
    assert!(guard.note_rejected(SCHEMA_PROVIDER_OPENAI, 400));
    assert!(guard.suppressed(SCHEMA_PROVIDER_OPENAI));
    // 제공자마다 따로
    assert!(!guard.suppressed(SCHEMA_PROVIDER_GEMINI));
    // 기억하는 동안 다시 알려도 시각은 바뀌지 않는다(경고도 한 번)
    clock.advance(Duration::from_secs(20 * 60));
    assert!(!guard.note_rejected(SCHEMA_PROVIDER_OPENAI, 400));
    clock.advance(Duration::from_secs(10 * 60 - 1));
    assert!(guard.suppressed(SCHEMA_PROVIDER_OPENAI));
    clock.advance(Duration::from_secs(1));
    assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI));
    // 지난 뒤에는 다시 기억할 수 있다
    assert!(guard.note_rejected(SCHEMA_PROVIDER_OPENAI, 422));
    assert!(guard.suppressed(SCHEMA_PROVIDER_OPENAI));
}

// ---------------------------------------------------------------------------
// 프롬프트: 규칙 줄을 뺀 것은 Phase 256 프롬프트와 글자 하나까지 같다
// ---------------------------------------------------------------------------

fn strs(v: &Value) -> Vec<String> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|s| s.as_str().unwrap().to_string())
        .collect()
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

#[test]
fn stripping_the_rule_line_gives_the_phase256_prompt() {
    let p256: Value = serde_json::from_str(include_str!("fixtures/phase256_cases.json")).unwrap();
    let cases = p256["fast_prompts"].as_array().unwrap();
    assert!(cases.len() >= 30);
    let mut stripped = 0;
    for src in cases {
        let name = src["name"].as_str().unwrap();
        let v = &src["request"];
        let req = MenuRecommendationRequest {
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
        };
        let selected = src["selected"].as_array().unwrap().clone();
        let other = src["other"].as_array().unwrap().clone();
        let cands = candidates(&src["candidates"]);
        let other_names = strs(&src["other_names"]);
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
        let phase256 = src["expected"].as_str().unwrap();
        // 끄는 스위치: 칸이 없는 프롬프트는 Phase 256 프롬프트 그대로
        assert_eq!(build(false), phase256, "{name}");
        let with_rule = build(true);
        if !catalog_choice_titles(&cands).is_empty() {
            stripped += 1;
            assert_eq!(rule_lines(&with_rule), 1, "{name}");
            assert!(matches!(
                strip_catalog_choice_rule(&with_rule),
                std::borrow::Cow::Owned(_)
            ));
        }
        assert_eq!(strip_catalog_choice_rule(&with_rule), phase256, "{name}");
        // 그 줄이 없는 프롬프트는 그대로(복사도 하지 않는다)
        assert!(matches!(
            strip_catalog_choice_rule(phase256),
            std::borrow::Cow::Borrowed(_)
        ));
    }
    assert!(stripped >= 11, "{stripped}");
    // 수리 프롬프트처럼 규칙 구역이 없는 글도 그대로
    let repair =
        "다음 출력은 지정된 JSON 스키마(MenuRecommendationAgentOutput) 검증에 실패했습니다.";
    assert_eq!(strip_catalog_choice_rule(repair), repair);
    // 사용자 자료에 같은 글이 섞여 있어도 규칙 구역(끝쪽)의 한 줄만 뺀다
    let tricky = format!(
        "메모\n{CATALOG_CHOICE_PROMPT_RULE}\n재고\n- 후보 규칙\n{CATALOG_CHOICE_PROMPT_RULE}\n- 마지막 줄"
    );
    assert_eq!(
        strip_catalog_choice_rule(&tricky),
        format!("메모\n{CATALOG_CHOICE_PROMPT_RULE}\n재고\n- 후보 규칙\n- 마지막 줄")
    );
}

// ---------------------------------------------------------------------------
// 끄는 스위치
// ---------------------------------------------------------------------------

#[tokio::test]
async fn kill_switch_off_sends_no_field_and_no_rule_line() {
    // 켠 실행(기본값)
    assert!(Settings::for_tests().ai_catalog_choice_enabled);
    let on = settings();
    let openai_on = PickyOpenAi::new(None);
    let done_on = run(&services(&on, openai_on.clone()), &on).await;
    let call_on = openai_on.calls();
    assert_eq!(call_on.len(), 1);
    assert!(call_on[0].catalog);
    assert_eq!(rule_lines(&call_on[0].user), 1);
    assert_eq!(done_on.trace["catalog"]["picked"], 1, "{}", done_on.trace);
    assert!(done_on.trace["catalog"].get("schema_fallback").is_none());

    // 끈 실행
    let off = settings_with(true, false, |s| s.ai_catalog_choice_enabled = false);
    let openai_off = PickyOpenAi::new(Some(bad_request()));
    let done_off = run(&services(&off, openai_off.clone()), &off).await;
    let call_off = openai_off.calls();
    assert_eq!(call_off.len(), 1, "다시 부르지 않는다");
    assert!(!call_off[0].catalog, "고정 형식");
    assert_eq!(rule_lines(&call_off[0].user), 0);
    assert!(!call_off[0].user.contains(CATALOG_TITLE_FIELD));
    // 켠 프롬프트에서 그 한 줄만 뺀 것과 같다
    assert_eq!(
        call_off[0].user,
        strip_catalog_choice_rule(&call_on[0].user)
    );
    let out = done_off.result.unwrap();
    assert_eq!(titles(&out), ["두부김치", "계란말이"]);
    // 실행 요약에 고르는 칸의 수치도, 거절 표시도 없다
    let catalog = &done_off.trace["catalog"];
    assert!(catalog.get("picked").is_none(), "{catalog}");
    assert!(catalog.get("not_in_list").is_none(), "{catalog}");
    assert!(catalog.get("schema_fallback").is_none(), "{catalog}");
    assert_eq!(done_off.records.len(), 1);
}

// ---------------------------------------------------------------------------
// 거절 → 고정 형식으로 한 번 다시
// ---------------------------------------------------------------------------

#[tokio::test]
async fn rejected_schema_retries_the_same_model_once_with_the_static_schema() {
    let s = settings();
    let clock = Clock::new();
    let guard = clock.guard();
    let openai = PickyOpenAi::new(Some(bad_request()));
    let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
    let done = run(&svc, &s).await;
    let calls = openai.calls();
    assert_eq!(calls.len(), 2, "{calls:?}");
    // 같은 모델, 처음은 그 형식 + 규칙 줄, 다시 부른 것은 고정 형식 + 규칙 줄 없음
    assert_eq!(calls[0].model, "gpt-bulk");
    assert_eq!(calls[1].model, "gpt-bulk");
    assert!(calls[0].catalog && !calls[1].catalog);
    assert_eq!(rule_lines(&calls[0].user), 1);
    assert_eq!(rule_lines(&calls[1].user), 0);
    assert_eq!(calls[1].user, strip_catalog_choice_rule(&calls[0].user));
    assert!(!calls[1].user.contains(CATALOG_TITLE_FIELD));

    // 끈 실행(Phase 256 동작)과 프롬프트·결과가 같다
    let off = settings_with(true, false, |s| s.ai_catalog_choice_enabled = false);
    let openai_off = PickyOpenAi::new(None);
    let done_off = run(&services(&off, openai_off.clone()), &off).await;
    assert_eq!(calls[1].user, openai_off.calls()[0].user);
    let out = done.result.unwrap();
    assert_eq!(
        out.to_json_string(),
        done_off.result.unwrap().to_json_string()
    );
    assert_eq!(titles(&out), ["두부김치", "계란말이"]);

    // 사용량: 실제로 답이 온 호출 한 번만(거절된 호출은 토큰을 쓰지 않았다)
    assert_eq!(
        done.records,
        [("gpt-bulk".to_string(), "SYNTHESIS".to_string())]
    );
    // 실행 요약: 표시만, 고르는 칸의 수치는 없다
    let catalog = &done.trace["catalog"];
    assert_eq!(catalog["schema_fallback"], true, "{catalog}");
    assert!(catalog.get("picked").is_none(), "{catalog}");
    assert_eq!(catalog["in_catalog"], 2, "{catalog}");
    assert!(!done.trace.to_string().contains("response_format"));
    // 그 제공자만 기억한다
    assert!(guard.suppressed(SCHEMA_PROVIDER_OPENAI));
    assert!(!guard.suppressed(SCHEMA_PROVIDER_GEMINI));
}

#[tokio::test]
async fn later_calls_in_the_request_use_the_static_schema() {
    // 다시 부른 호출이 형식 검증에 실패 → 수리 호출도 고정 형식이다
    let s = settings();
    let clock = Clock::new();
    let guard = clock.guard();
    let openai = PickyOpenAi::new(Some(bad_request()));
    openai.push_static(Err(LlmError::structured("bad", "{\"menus\": 1}")));
    let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
    let done = run(&svc, &s).await;
    let calls = openai.calls();
    assert_eq!(calls.len(), 3, "{calls:?}");
    assert_eq!(
        calls.iter().map(|c| c.catalog).collect::<Vec<_>>(),
        [true, false, false]
    );
    assert!(calls[2].user.starts_with("다음 출력은 지정된 JSON 스키마"));
    assert_eq!(titles(&done.result.unwrap()), ["두부김치", "계란말이"]);
    // 형식 검증 실패(2xx)는 요청이 받아들여진 것 → 기억한다
    assert!(guard.suppressed(SCHEMA_PROVIDER_OPENAI));
    // 사용량: 답이 온 두 호출(검증 실패한 합성 + 수리)
    assert_eq!(done.records.len(), 2, "{:?}", done.records);
    assert_eq!(done.trace["catalog"]["schema_fallback"], true);

    // 다시 부른 호출이 5xx → 다음 모델도 고정 형식. 형식 탓인지 확인되지 않았으므로 기억하지는 않는다
    let guard = clock.guard();
    let openai = PickyOpenAi::new(Some(bad_request()));
    openai.push_static(Err(openai_status_error(500, "{}")));
    let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
    let done = run(&svc, &s).await;
    let calls = openai.calls();
    assert_eq!(
        calls
            .iter()
            .map(|c| (c.model.as_str(), c.catalog))
            .collect::<Vec<_>>(),
        [("gpt-bulk", true), ("gpt-bulk", false), ("gpt-next", false)]
    );
    assert_eq!(rule_lines(&calls[2].user), 0);
    assert!(done.result.is_ok());
    assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI));
    assert_eq!(done.trace["catalog"]["schema_fallback"], true);
    assert_eq!(
        done.records,
        [("gpt-next".to_string(), "SYNTHESIS".to_string())]
    );
}

#[tokio::test]
async fn a_rejection_that_is_not_about_the_schema_does_not_open_the_window() {
    // 고정 형식도 같은 400(다른 요청 문제) → 형식 탓이 아니다: 기억하지 않고, 모델마다 한 번만 다시 부른다
    let s = settings();
    let clock = Clock::new();
    let guard = clock.guard();
    let other = openai_status_error(400, r#"{"error":{"message":"context too long"}}"#);
    let openai = PickyOpenAi::new(Some(other.clone()));
    openai.push_static(Err(other));
    let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
    let done = run(&svc, &s).await;
    let calls = openai.calls();
    assert_eq!(
        calls
            .iter()
            .map(|c| (c.model.as_str(), c.catalog))
            .collect::<Vec<_>>(),
        [("gpt-bulk", true), ("gpt-bulk", false), ("gpt-next", false)]
    );
    assert!(done.result.is_ok());
    assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI));
}

#[tokio::test]
async fn other_4xx_follow_the_existing_handling() {
    // Phase 257: 없어진 모델(404) 등 그 밖의 4xx 는 형식 거절이 아니다 — 고정 형식으로 다시 부르지 않고 전과
    // 같이 다음 모델로 넘어간다(그 형식 그대로)
    let s = settings();
    for status in [404u16, 409, 413] {
        let clock = Clock::new();
        let guard = clock.guard();
        let openai = PickyOpenAi::new(Some(openai_status_error(
            status,
            r#"{"error":{"message":"model not found"}}"#,
        )));
        let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
        let done = run(&svc, &s).await;
        let calls = openai.calls();
        assert!(calls.len() >= 2, "{status}: {calls:?}");
        assert!(calls.iter().all(|c| c.catalog), "{status}: {calls:?}");
        assert_eq!(calls[0].model, "gpt-bulk", "{status}");
        assert_eq!(calls[1].model, "gpt-next", "{status}");
        assert!(done.result.is_err(), "{status}");
        assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI), "{status}");
        assert!(
            !done.trace.to_string().contains("schema_fallback"),
            "{status}: {}",
            done.trace
        );
    }
}

#[test]
fn only_provider_call_timeouts_count_as_timeouts() {
    for e in [
        LlmError::new("OpenAITimeoutError", "Request timed out."),
        LlmError::gemini("Gemini network error (ReadTimeout)", None, false),
    ] {
        assert!(is_provider_call_timeout(&e), "{e}");
    }
    // 작업 전체 마감으로 보내지 않은 호출·연결 오류·HTTP 오류·형식 검증 실패는 아니다
    for e in [
        LlmError::deadline_skipped(false),
        LlmError::deadline_skipped(true),
        LlmError::new("OpenAIConnectionError", "Connection error."),
        LlmError::gemini("Gemini network error (ConnectError)", None, false),
        LlmError::gemini("Gemini network error (BodyReadError)", None, false),
        LlmError::gemini("Gemini HTTP 504", Some(504), false),
        openai_status_error(408, "{}"),
        openai_status_error(500, "{}"),
        bad_request(),
        LlmError::structured("bad", "{}"),
    ] {
        assert!(!is_provider_call_timeout(&e), "{e}");
    }
}

#[tokio::test]
async fn a_timeout_on_the_per_request_schema_uses_the_static_schema_for_the_rest() {
    // Phase 257: 그 형식으로 부른 호출이 시간 초과로 끝나면(처음 보는 형식은 제공자가 준비하는 데 오래 걸릴
    // 수 있다) 같은 모델을 바로 다시 부르지 않고, 다음 시도부터 고정 형식과 규칙 줄을 뺀 프롬프트를 쓴다.
    // 제공자를 기억하지는 않는다(30분 창 없음).
    let s = settings();
    let clock = Clock::new();
    let guard = clock.guard();
    let openai = PickyOpenAi::new(Some(LlmError::new(
        "OpenAITimeoutError",
        "Request timed out.",
    )));
    let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
    let done = run(&svc, &s).await;
    let calls = openai.calls();
    assert_eq!(
        calls
            .iter()
            .map(|c| (c.model.as_str(), c.catalog))
            .collect::<Vec<_>>(),
        [("gpt-bulk", true), ("gpt-next", false)]
    );
    assert_eq!(rule_lines(&calls[0].user), 1);
    assert_eq!(rule_lines(&calls[1].user), 0);
    assert_eq!(calls[1].user, strip_catalog_choice_rule(&calls[0].user));
    // 고정 형식의 답이므로 고르는 칸은 보지 않는다(Phase 256 과 같은 결과)
    let out = done.result.unwrap();
    assert_eq!(titles(&out), ["두부김치", "계란말이"]);
    assert_eq!(
        done.trace["catalog"]["schema_fallback"], true,
        "{}",
        done.trace
    );
    assert!(done.trace["catalog"].get("picked").is_none());
    assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI));

    // 다음 요청은 다시 그 형식으로 부른다(기억하지 않았다)
    let again = run(&svc, &s).await;
    let calls = openai.calls();
    assert_eq!(calls.len(), 4, "{calls:?}");
    assert!(calls[2].catalog && !calls[3].catalog);
    assert!(again.result.is_ok());
}

#[tokio::test]
async fn a_gemini_timeout_on_the_per_request_schema_marks_the_run() {
    let s = settings_with(false, true, |_| {});
    let clock = Clock::new();
    let guard = clock.guard();
    let gemini = Arc::new(PickyGemini {
        on_catalog: Some(LlmError::gemini(
            "Gemini network error (ReadTimeout)",
            None,
            false,
        )),
        text: gemini_text(false),
        calls: Mutex::new(vec![]),
    });
    let svc = Fakes::new(AgentOutput::default(), None)
        .services(s.clone())
        .with_gemini(gemini.clone())
        .with_catalog_schema_guard(guard.clone());
    let done = run_with(&svc, &s, &gemini_request()).await;
    let calls = gemini.calls.lock().unwrap().clone();
    // 바로 다시 부르지 않는다: 그 형식 호출은 한 번뿐이고, 그 뒤에 호출이 있었다면 모두 고정 형식이다
    assert!(calls[0].1, "{calls:?}");
    assert!(calls.iter().skip(1).all(|c| !c.1), "{calls:?}");
    assert_eq!(
        done.trace["catalog"]["schema_fallback"], true,
        "{}",
        done.trace
    );
    assert!(!guard.suppressed(SCHEMA_PROVIDER_GEMINI));
}

#[tokio::test]
async fn retry_that_cannot_be_sent_fails_as_before() {
    // 다시 부를 시간이 없으면(마감으로 보내지 않음) 전과 같이 남은 모델을 건너뛰고 실패한다
    let s = settings();
    let openai = PickyOpenAi::new(Some(bad_request()));
    openai.push_static(Err(LlmError::deadline_skipped(false)));
    let clock = Clock::new();
    let guard = clock.guard();
    let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
    let done = run(&svc, &s).await;
    let calls = openai.calls();
    assert_eq!(calls.len(), 2, "{calls:?}");
    assert!(done.result.is_err());
    assert!(done.records.is_empty(), "{:?}", done.records);
    assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI));
}

#[tokio::test]
async fn window_suppresses_the_schema_on_following_requests_and_expires() {
    let s = settings();
    let clock = Clock::new();
    let guard = clock.guard();
    let openai = PickyOpenAi::new(Some(bad_request()));
    let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
    // 요청 1: 거절 → 다시 부름
    let first = run(&svc, &s).await;
    assert_eq!(openai.calls().len(), 2);
    assert_eq!(first.trace["catalog"]["schema_fallback"], true);

    // 요청 2(29분 뒤): 처음부터 고정 형식 한 번 — 거절된 호출을 다시 보내지 않는다
    clock.advance(Duration::from_secs(29 * 60));
    let second = run(&svc, &s).await;
    let calls = openai.calls();
    assert_eq!(calls.len(), 3, "{calls:?}");
    assert!(!calls[2].catalog);
    assert_eq!(rule_lines(&calls[2].user), 0);
    assert_eq!(calls[2].user, calls[1].user);
    assert_eq!(
        second.result.unwrap().to_json_string(),
        first.result.unwrap().to_json_string()
    );
    // 이 요청에서는 거절이 일어나지 않았다
    assert!(second.trace["catalog"].get("schema_fallback").is_none());
    assert!(second.trace["catalog"].get("picked").is_none());
    assert_eq!(second.records.len(), 1);

    // 요청 3(31분 뒤): 다시 그 형식으로 부른다. 제공자가 이제 받아들이면 고르는 칸이 쓰인다
    clock.advance(Duration::from_secs(2 * 60));
    *openai.on_catalog.lock().unwrap() = None;
    let third = run(&svc, &s).await;
    let calls = openai.calls();
    assert_eq!(calls.len(), 4, "{calls:?}");
    assert!(calls[3].catalog);
    assert_eq!(rule_lines(&calls[3].user), 1);
    assert_eq!(third.trace["catalog"]["picked"], 1, "{}", third.trace);
    assert!(third.trace["catalog"].get("schema_fallback").is_none());
    let out = third.result.unwrap();
    assert!(titles(&out).contains(&"돼지고기김치찌개".to_string()));
}

#[tokio::test]
async fn rate_limits_server_errors_and_auth_errors_do_not_trigger_the_fallback() {
    let s = settings();
    for (name, error) in [
        ("429", openai_status_error(429, "{}")),
        ("500", openai_status_error(500, "{}")),
        ("503", openai_status_error(503, "{}")),
        (
            "connect",
            LlmError::new("OpenAIConnectionError", "Connection error."),
        ),
    ] {
        let clock = Clock::new();
        let guard = clock.guard();
        let openai = PickyOpenAi::new(Some(error));
        let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
        let done = run(&svc, &s).await;
        let calls = openai.calls();
        // 전과 같이 다음 모델로 넘어가고, 모두 그 형식 그대로다(고정 형식으로 다시 부르지 않는다)
        assert!(calls.len() >= 2, "{name}: {calls:?}");
        assert!(calls.iter().all(|c| c.catalog), "{name}: {calls:?}");
        assert_eq!(calls[0].model, "gpt-bulk", "{name}");
        assert_eq!(calls[1].model, "gpt-next", "{name}");
        assert!(calls.iter().all(|c| rule_lines(&c.user) == 1), "{name}");
        assert!(done.result.is_err(), "{name}");
        assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI), "{name}");
        assert!(
            !done.trace.to_string().contains("schema_fallback"),
            "{name}: {}",
            done.trace
        );
    }
    // 인증 오류는 전과 같이 바로 끝난다
    for status in [401u16, 403] {
        let clock = Clock::new();
        let guard = clock.guard();
        let openai = PickyOpenAi::new(Some(openai_status_error(
            status,
            r#"{"error":{"message":"Incorrect API key provided"}}"#,
        )));
        let svc = services(&s, openai.clone()).with_catalog_schema_guard(guard.clone());
        let done = run(&svc, &s).await;
        let calls = openai.calls();
        assert!(calls.iter().all(|c| c.catalog), "{status}: {calls:?}");
        assert!(done.result.is_err(), "{status}");
        assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI), "{status}");
        assert!(!done.trace.to_string().contains("schema_fallback"));
    }
}

// ---------------------------------------------------------------------------
// Gemini
// ---------------------------------------------------------------------------

fn gemini_text(with_choice: bool) -> String {
    let mut first = json!({
        "title": "돼지고기 두부 대파 스튜",
        "summary": "요약",
        "available_ingredients": [
            {"name": "돼지고기", "matched_item_id": 1},
            {"name": "김치", "matched_item_id": 2},
        ],
    });
    let mut second = json!({
        "title": "계란말이",
        "summary": "요약",
        "available_ingredients": [{"name": "계란", "matched_item_id": 4}],
    });
    if with_choice {
        first["catalog_title"] = json!("돼지고기김치찌개");
        second["catalog_title"] = json!("후보에 없음");
    }
    json!({"fallback_notice": null, "menus": [first, second]}).to_string()
}

fn gemini_request() -> MenuRecommendationRequest {
    MenuRecommendationRequest {
        provider_preference: Some("gemini_free".into()),
        ..Default::default()
    }
}

#[tokio::test]
async fn gemini_invalid_argument_retries_once_with_the_static_schema() {
    let s = settings_with(false, true, |_| {});
    let clock = Clock::new();
    let guard = clock.guard();
    let gemini = Arc::new(PickyGemini {
        on_catalog: Some(LlmError::gemini(
            "Gemini HTTP 400 (gemini-3.8-flash)",
            Some(400),
            false,
        )),
        text: gemini_text(false),
        calls: Mutex::new(vec![]),
    });
    let svc = Fakes::new(AgentOutput::default(), None)
        .services(s.clone())
        .with_gemini(gemini.clone())
        .with_catalog_schema_guard(guard.clone());
    let done = run_with(&svc, &s, &gemini_request()).await;
    let calls = gemini.calls.lock().unwrap().clone();
    assert_eq!(calls.len(), 2, "그 형식 한 번 + 고정 형식 한 번");
    assert!(calls[0].1 && !calls[1].1);
    assert_eq!(rule_lines(&calls[0].0), 1);
    assert_eq!(rule_lines(&calls[1].0), 0);
    assert_eq!(calls[1].0, strip_catalog_choice_rule(&calls[0].0));
    assert!(done.result.is_ok());
    assert_eq!(done.trace["catalog"]["schema_fallback"], true);
    assert!(done.trace["catalog"].get("picked").is_none());
    // 합성 사용량은 답이 온 호출 한 번
    let synth = done.records.iter().filter(|r| r.1 == "SYNTHESIS").count();
    assert_eq!(synth, 1, "{:?}", done.records);
    assert!(guard.suppressed(SCHEMA_PROVIDER_GEMINI));
    assert!(!guard.suppressed(SCHEMA_PROVIDER_OPENAI));

    // 다음 요청: 처음부터 고정 형식
    let again = run_with(&svc, &s, &gemini_request()).await;
    let calls = gemini.calls.lock().unwrap().clone();
    assert_eq!(calls.len(), 3);
    assert!(!calls[2].1);
    assert!(again.result.is_ok());
    assert!(again.trace["catalog"].get("schema_fallback").is_none());

    // 429·503·404 는 해당하지 않는다
    for status in [429u16, 503, 404] {
        let guard = clock.guard();
        let gemini = Arc::new(PickyGemini {
            on_catalog: Some(LlmError::gemini("Gemini HTTP", Some(status), status == 429)),
            text: gemini_text(false),
            calls: Mutex::new(vec![]),
        });
        let svc = Fakes::new(AgentOutput::default(), None)
            .services(s.clone())
            .with_gemini(gemini.clone())
            .with_catalog_schema_guard(guard.clone());
        let done = run_with(&svc, &s, &gemini_request()).await;
        let calls = gemini.calls.lock().unwrap().clone();
        assert!(calls.iter().all(|c| c.1), "{status}: {calls:?}");
        assert!(done.result.is_err(), "{status}");
        assert!(!guard.suppressed(SCHEMA_PROVIDER_GEMINI), "{status}");
    }
}

// ---------------------------------------------------------------------------
// 성공했지만 `catalog_title` 값이 이상한 답
// ---------------------------------------------------------------------------

#[tokio::test]
async fn a_successful_answer_with_a_malformed_choice_is_tolerated() {
    // 글이 아닌 값·빈 글·없는 칸: 전체 실패가 아니라 "고르지 않음"으로 본다
    for bad in [
        json!(5),
        json!(["돼지고기김치찌개"]),
        json!({"a": 1}),
        json!(""),
        json!(null),
        json!(true),
    ] {
        let v = json!({"menus": [{"catalog_title": bad, "title": "계란말이", "summary": "요약"}]});
        let parsed = AgentOutput::from_value(&v).unwrap_or_else(|_| panic!("{bad}"));
        assert_eq!(parsed.menus[0].catalog_title, None, "{bad}");
        assert_eq!(parsed.menus[0].title, "계란말이");
    }
    // 끝에서 끝까지: 수리 호출 없이 모델의 제목으로 간다
    let s = settings_with(false, true, |_| {});
    let text = json!({
        "fallback_notice": null,
        "menus": [{
            "catalog_title": 123,
            "title": "두부김치",
            "summary": "요약",
            "available_ingredients": [
                {"name": "두부", "matched_item_id": 3},
                {"name": "김치", "matched_item_id": 2},
            ],
        }, {
            "catalog_title": ["계란말이"],
            "title": "계란말이",
            "summary": "요약",
            "available_ingredients": [{"name": "계란", "matched_item_id": 4}],
        }],
    })
    .to_string();
    let gemini = Arc::new(PickyGemini {
        on_catalog: None,
        text,
        calls: Mutex::new(vec![]),
    });
    let clock = Clock::new();
    let guard = clock.guard();
    let svc = Fakes::new(AgentOutput::default(), None)
        .services(s.clone())
        .with_gemini(gemini.clone())
        .with_catalog_schema_guard(guard.clone());
    let done = run_with(&svc, &s, &gemini_request()).await;
    assert_eq!(gemini.calls.lock().unwrap().len(), 1, "다시 부르지 않는다");
    let out = done.result.unwrap();
    assert_eq!(titles(&out), ["두부김치", "계란말이"]);
    assert!(!out.to_json_string().contains(CATALOG_TITLE_FIELD));
    assert_eq!(done.trace["catalog"]["picked"], 0, "{}", done.trace);
    assert_eq!(done.trace["catalog"]["not_in_list"], 2, "{}", done.trace);
    assert!(done.trace["catalog"].get("schema_fallback").is_none());
    assert!(!guard.suppressed(SCHEMA_PROVIDER_GEMINI));
}

// ---------------------------------------------------------------------------
// 요청 본문: 요청마다 만든 형식과 고정 형식은 형식 칸만 다르다
// ---------------------------------------------------------------------------

#[test]
fn request_bodies_differ_only_in_the_schema() {
    let s = Settings::for_tests();
    let titles = ["두부김치", "계란말이", "김치찌개"];
    // OpenAI: `response_format` 만 다르다
    let format = openai_response_format_for(&titles);
    let mut with = HttpOpenAi::build_body_with(&s, "gpt-bulk", "시스템", "사용자", Some(&format));
    let mut fixed = HttpOpenAi::build_body(&s, "gpt-bulk", "시스템", "사용자");
    assert_eq!(with["response_format"], format);
    assert_eq!(with["response_format"]["json_schema"]["strict"], true);
    assert_eq!(with["response_format"]["type"], "json_schema");
    assert_ne!(with["response_format"], fixed["response_format"]);
    with.as_object_mut().unwrap().remove("response_format");
    fixed.as_object_mut().unwrap().remove("response_format");
    assert_eq!(with, fixed);

    // Gemini: `responseMimeType: application/json` + `responseSchema`, 형식만 다르다
    let client = GeminiClient::from_settings(&s, reqwest::Client::new());
    let schema = gemini_response_schema_for(&titles);
    let fixed_schema = gemini_response_schema_for(&[]);
    let body = |schema: &Value| {
        client.build_body(
            &GeminiRequest {
                prompt: "사용자",
                system_instruction: Some("시스템"),
                use_search: false,
                response_schema: Some(schema),
                deadline: None,
            },
            true,
        )
    };
    let mut with = body(&schema);
    let mut fixed = body(&fixed_schema);
    for b in [&with, &fixed] {
        assert_eq!(
            b["generationConfig"]["responseMimeType"],
            "application/json"
        );
        assert!(b.get("tools").is_none());
    }
    assert_eq!(with["generationConfig"]["responseSchema"], schema);
    assert_eq!(fixed["generationConfig"]["responseSchema"], fixed_schema);
    for b in [&mut with, &mut fixed] {
        b["generationConfig"]
            .as_object_mut()
            .unwrap()
            .remove("responseSchema");
    }
    assert_eq!(with, fixed);
}
