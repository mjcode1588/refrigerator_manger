//! AI 메뉴 추천 테스트 공용 가짜 LLM / YouTube / daiso 및 DB 시드 헬퍼.
#![allow(dead_code)]

use std::collections::VecDeque;
use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use chrono::{DateTime, Duration, Utc};
use rust_decimal::Decimal;
use serde_json::{Value, json};

use fridge_server::ai::AiServices;
use fridge_server::ai::llm::{
    GeminiApi, GeminiOutcome, GeminiRequest, GeminiResult, LlmError, OpenAiChat, OpenAiOutcome,
    TokenUsage,
};
use fridge_server::ai::schema::AgentOutput;
use fridge_server::ai::tools::{DaisoApi, OembedResult, YoutubeApi};
use fridge_server::config::Settings;
use fridge_server::params;
use fridge_server::state::AppState;
use fridge_server::time::{today_kst, utc_now};

use crate::common::TestApp;

// ---------------------------------------------------------------------------
// Fake OpenAI
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
pub struct OpenAiCall {
    pub model: String,
    pub system: String,
    pub user: String,
}

pub struct FakeOpenAi {
    pub calls: Mutex<Vec<OpenAiCall>>,
    pub script: Mutex<VecDeque<Result<AgentOutput, LlmError>>>,
    pub output: Mutex<AgentOutput>,
    /// 각 호출마다 보고되는 사용량 (Python `on_message(AIMessage(usage_metadata=...))`)
    pub usage: Option<TokenUsage>,
    /// 항상 이 에러로 실패 (usage 보고 후)
    pub error: Option<LlmError>,
    /// Phase 56: 매 호출 응답 전 지연 (제한 시간 테스트)
    pub delay: Mutex<Option<std::time::Duration>>,
    /// Phase 56: 설정되면 매 호출이 허가(permit)를 하나 얻을 때까지 대기
    pub gate: Mutex<Option<Arc<tokio::sync::Semaphore>>>,
    /// Phase 112: 호출마다 받은 전체 마감
    pub deadlines: Mutex<Vec<Option<tokio::time::Instant>>>,
    /// Phase 112: `false` 면 실패한 호출은 사용량을 보고하지 않음 (기본 `true`)
    pub usage_on_error: Mutex<bool>,
    /// Phase 257: 호출마다 받은 응답 형식(요청마다 만든 것이 없으면 `None` = 고정 형식)
    pub formats: Mutex<Vec<Option<Value>>>,
}

impl FakeOpenAi {
    pub fn new(output: AgentOutput, usage: Option<(i64, i64, i64)>) -> Self {
        FakeOpenAi {
            calls: Mutex::new(vec![]),
            script: Mutex::new(VecDeque::new()),
            output: Mutex::new(output),
            usage: usage.map(|(i, o, t)| TokenUsage {
                input_tokens: i,
                output_tokens: o,
                total_tokens: t,
                search_calls: 0,
            }),
            error: None,
            delay: Mutex::new(None),
            gate: Mutex::new(None),
            deadlines: Mutex::new(vec![]),
            usage_on_error: Mutex::new(true),
            formats: Mutex::new(vec![]),
        }
    }

    pub fn calls(&self) -> Vec<OpenAiCall> {
        self.calls.lock().unwrap().clone()
    }

    pub fn models(&self) -> Vec<String> {
        self.calls().into_iter().map(|c| c.model).collect()
    }

    pub fn push(&self, step: Result<AgentOutput, LlmError>) {
        self.script.lock().unwrap().push_back(step);
    }

    pub fn set_output(&self, o: AgentOutput) {
        *self.output.lock().unwrap() = o;
    }
}

#[async_trait]
impl OpenAiChat for FakeOpenAi {
    async fn invoke_structured(
        &self,
        _settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
    ) -> OpenAiOutcome {
        self.calls.lock().unwrap().push(OpenAiCall {
            model: model.into(),
            system: system.into(),
            user: user.into(),
        });
        let gate = self.gate.lock().unwrap().clone();
        if let Some(g) = gate {
            g.acquire().await.unwrap().forget();
        }
        let delay = *self.delay.lock().unwrap();
        if let Some(d) = delay {
            tokio::time::sleep(d).await;
        }
        let step = self.script.lock().unwrap().pop_front();
        let result = match (step, &self.error) {
            (Some(s), _) => s,
            (None, Some(e)) => Err(e.clone()),
            (None, None) => Ok(self.output.lock().unwrap().clone()),
        };
        let usage = if result.is_err() && !*self.usage_on_error.lock().unwrap() {
            None
        } else {
            self.usage
        };
        OpenAiOutcome { usage, result }
    }

    async fn invoke_structured_by(
        &self,
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
        deadline: Option<tokio::time::Instant>,
    ) -> OpenAiOutcome {
        self.deadlines.lock().unwrap().push(deadline);
        self.invoke_structured(settings, model, system, user).await
    }

    // Phase 257: 받은 응답 형식을 적어 둔다
    async fn invoke_structured_with(
        &self,
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
        deadline: Option<tokio::time::Instant>,
        response_format: Option<&Value>,
    ) -> OpenAiOutcome {
        self.formats.lock().unwrap().push(response_format.cloned());
        self.invoke_structured_by(settings, model, system, user, deadline)
            .await
    }
}

// ---------------------------------------------------------------------------
// Fake Gemini
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
pub struct GeminiCall {
    pub prompt: String,
    pub search: bool,
    pub schema: bool,
    /// Phase 112: 받은 전체 마감
    pub deadline: Option<tokio::time::Instant>,
    /// Phase 257: 받은 응답 형식(`responseSchema`)
    pub schema_value: Option<Value>,
}

pub struct FakeGemini {
    pub calls: Mutex<Vec<GeminiCall>>,
    pub model: Mutex<String>,
    pub search_text: String,
    pub output: Mutex<AgentOutput>,
    pub synthesis_error: Mutex<Option<LlmError>>,
    pub usage: (i64, i64, i64),
    pub grounding_urls: Vec<String>,
    /// Phase 112: `true` 면 응답에 사용량(usageMetadata)이 없음
    pub usage_missing: Mutex<bool>,
}

impl FakeGemini {
    pub fn new(output: AgentOutput) -> Self {
        FakeGemini {
            calls: Mutex::new(vec![]),
            model: Mutex::new("gemini-3.8-flash".into()),
            search_text: "검색 결과: 김치찌개 황금레시피".into(),
            output: Mutex::new(output),
            synthesis_error: Mutex::new(None),
            usage: (500, 100, 600),
            grounding_urls: vec!["https://www.10000recipe.com/recipe/6873683".into()],
            usage_missing: Mutex::new(false),
        }
    }

    pub fn calls(&self) -> Vec<GeminiCall> {
        self.calls.lock().unwrap().clone()
    }
}

#[async_trait]
impl GeminiApi for FakeGemini {
    async fn generate(&self, _settings: &Settings, req: GeminiRequest<'_>) -> GeminiOutcome {
        self.calls.lock().unwrap().push(GeminiCall {
            prompt: req.prompt.into(),
            search: req.use_search,
            schema: req.response_schema.is_some(),
            deadline: req.deadline,
            schema_value: req.response_schema.cloned(),
        });
        let text = if req.response_schema.is_some() {
            if let Some(e) = self.synthesis_error.lock().unwrap().clone() {
                return GeminiOutcome {
                    usage: None,
                    result: Err(e),
                };
            }
            self.output.lock().unwrap().to_json_string()
        } else {
            self.search_text.clone()
        };
        let r = GeminiResult {
            text,
            model_name: self.model.lock().unwrap().clone(),
            input_tokens: self.usage.0,
            output_tokens: self.usage.1,
            total_tokens: self.usage.2,
            search_calls: if req.use_search { 1 } else { 0 },
            web_search_queries: vec![],
            grounding_urls: self.grounding_urls.clone(),
            has_usage: true,
        };
        let usage = if *self.usage_missing.lock().unwrap() {
            None
        } else {
            Some(r.clone())
        };
        GeminiOutcome {
            usage,
            result: Ok(r),
        }
    }
}

// ---------------------------------------------------------------------------
// Fake YouTube / daiso
// ---------------------------------------------------------------------------

pub type OembedFn = dyn Fn(&str) -> OembedResult + Send + Sync;
pub type SearchFn = dyn Fn(&str, &str) -> Option<(String, Option<String>)> + Send + Sync;

pub struct FakeYoutube {
    pub oembed_calls: Mutex<Vec<String>>,
    pub search_calls: Mutex<Vec<String>>,
    pub oembed_fn: Mutex<Arc<OembedFn>>,
    pub search_fn: Mutex<Arc<SearchFn>>,
}

impl Default for FakeYoutube {
    fn default() -> Self {
        // conftest `_block_youtube_network`: 기본 oEmbed 는 일시 장애(None)
        FakeYoutube {
            oembed_calls: Mutex::new(vec![]),
            search_calls: Mutex::new(vec![]),
            oembed_fn: Mutex::new(Arc::new(|_| (None, None))),
            search_fn: Mutex::new(Arc::new(|_, _| None)),
        }
    }
}

impl FakeYoutube {
    pub fn set_oembed(&self, f: impl Fn(&str) -> OembedResult + Send + Sync + 'static) {
        *self.oembed_fn.lock().unwrap() = Arc::new(f);
    }
    pub fn set_search(
        &self,
        f: impl Fn(&str, &str) -> Option<(String, Option<String>)> + Send + Sync + 'static,
    ) {
        *self.search_fn.lock().unwrap() = Arc::new(f);
    }
}

#[async_trait]
impl YoutubeApi for FakeYoutube {
    async fn oembed(&self, _settings: &Settings, video_id: &str) -> OembedResult {
        self.oembed_calls.lock().unwrap().push(video_id.into());
        let f = self.oembed_fn.lock().unwrap().clone();
        f(video_id)
    }

    async fn search(
        &self,
        _settings: &Settings,
        query: &str,
        api_key: &str,
    ) -> Option<(String, Option<String>)> {
        self.search_calls.lock().unwrap().push(query.into());
        let f = self.search_fn.lock().unwrap().clone();
        f(query, api_key)
    }
}

#[derive(Default)]
pub struct FakeDaiso {
    pub mart_calls: Mutex<Vec<String>>,
}

#[async_trait]
impl DaisoApi for FakeDaiso {
    async fn search_nearby_marts(&self, _settings: &Settings, region: &str) -> Value {
        self.mart_calls.lock().unwrap().push(region.into());
        json!({"ok": true, "fallback": false, "data": [{"name": "이마트 역삼점"}]})
    }

    async fn search_convenience_store_products(
        &self,
        _s: &Settings,
        _i: &str,
        _svc: &str,
    ) -> Value {
        json!({"ok": false, "fallback": true})
    }
}

// ---------------------------------------------------------------------------
// Fakes bundle
// ---------------------------------------------------------------------------

pub struct Fakes {
    pub openai: Arc<FakeOpenAi>,
    pub gemini: Arc<FakeGemini>,
    pub youtube: Arc<FakeYoutube>,
    pub daiso: Arc<FakeDaiso>,
}

impl Fakes {
    pub fn new(output: AgentOutput, openai_usage: Option<(i64, i64, i64)>) -> Self {
        Fakes {
            openai: Arc::new(FakeOpenAi::new(output.clone(), openai_usage)),
            gemini: Arc::new(FakeGemini::new(output)),
            youtube: Arc::new(FakeYoutube::default()),
            daiso: Arc::new(FakeDaiso::default()),
        }
    }

    pub fn services(&self, settings: Arc<Settings>) -> AiServices {
        AiServices::new(settings, reqwest::Client::new())
            .with_openai(self.openai.clone())
            .with_gemini(self.gemini.clone())
            .with_youtube(self.youtube.clone())
            .with_daiso(self.daiso.clone())
    }
}

/// 기존 DB 를 유지한 채 설정과 AI 서비스를 교체한다 (Python `monkeypatch.setattr(settings, ...)`).
pub fn reconfigure(
    app: &mut TestApp,
    f: impl FnOnce(&mut Settings),
    ai: impl FnOnce(Arc<Settings>) -> AiServices,
) {
    let mut settings = (*app.state.settings).clone();
    f(&mut settings);
    let settings = Arc::new(settings);
    let state = AppState {
        settings: settings.clone(),
        db: app.state.db.clone(),
        rate_limiter: app.state.rate_limiter.clone(),
        http: app.state.http.clone(),
        ai: Arc::new(ai(settings)),
        auth_hash_permits: app.state.auth_hash_permits.clone(),
        request_permits: app.state.request_permits.clone(),
        public_auth_permits: app.state.public_auth_permits.clone(),
        unknown_logins: app.state.unknown_logins.clone(),
        known_addresses: app.state.known_addresses.clone(),
        known_address_logins: app.state.known_address_logins.clone(),
        health_cache: app.state.health_cache.clone(),
    };
    app.router = fridge_server::build_app(state.clone());
    app.state = state;
}

/// 기본(네트워크 없는) 가짜 서비스로 교체.
pub fn reconfigure_plain(app: &mut TestApp, f: impl FnOnce(&mut Settings)) {
    reconfigure(app, f, |s| {
        Fakes::new(AgentOutput::default(), None).services(s)
    });
}

// ---------------------------------------------------------------------------
// DB helpers
// ---------------------------------------------------------------------------

pub async fn first_location(app: &TestApp, household_id: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .scalar_i64(
            "SELECT id FROM storage_locations WHERE household_id = $1 ORDER BY id LIMIT 1",
            params![household_id],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

/// `items` 행 직접 삽입 → id
#[allow(clippy::too_many_arguments)]
pub async fn insert_item(
    app: &TestApp,
    household_id: i64,
    user_id: i64,
    name: &str,
    category: &str,
    unit: &str,
    days: Option<i64>,
    status: &str,
) -> i64 {
    let loc = first_location(app, household_id).await;
    let now = utc_now();
    let expiry = days.map(|d| today_kst() + Duration::days(d));
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO items (household_id, location_id, name, category, quantity, initial_quantity, unit, expiry_date, \
             expiry_type, status, memo, created_by, updated_by, created_at, updated_at) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14, $15) RETURNING id",
            params![
                household_id,
                loc,
                name,
                category,
                Decimal::from(1),
                Decimal::from(1),
                unit,
                expiry,
                "USE_BY",
                status,
                None::<String>,
                user_id,
                user_id,
                now,
                now
            ],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

pub async fn add_item(
    app: &TestApp,
    hh: i64,
    uid: i64,
    name: &str,
    days: i64,
    category: &str,
) -> i64 {
    insert_item(app, hh, uid, name, category, "개", Some(days), "ACTIVE").await
}

pub async fn exec(app: &TestApp, sql: &str, params: Vec<fridge_server::db::Value>) {
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(sql, params).await.unwrap();
    tx.commit().await.unwrap();
}

pub async fn count(app: &TestApp, sql: &str) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let n = tx.scalar_i64(sql, params![]).await.unwrap();
    tx.commit().await.unwrap();
    n
}

#[allow(clippy::too_many_arguments)]
pub async fn seed_usage(
    app: &TestApp,
    provider: &str,
    total_tokens: i64,
    household_id: Option<i64>,
    model_name: &str,
    task_role: &str,
    search_calls: i64,
    created_at: Option<DateTime<Utc>>,
) {
    exec(
        app,
        "INSERT INTO ai_usage_logs (household_id, recommendation_id, provider, model_name, task_role, input_tokens, \
         output_tokens, total_tokens, search_calls, created_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10)",
        params![
            household_id,
            None::<i64>,
            provider,
            model_name,
            task_role,
            0i64,
            0i64,
            total_tokens,
            search_calls,
            created_at.unwrap_or_else(utc_now)
        ],
    )
    .await;
}

pub async fn seed_tokens(app: &TestApp, provider: &str, total_tokens: i64) {
    seed_usage(
        app,
        provider,
        total_tokens,
        None,
        "gpt-5.6-luna",
        "SYNTHESIS",
        0,
        None,
    )
    .await;
}

/// 비동기 작업 완료 대기 (Python TestClient 는 BackgroundTasks 를 응답 전에 실행한다).
pub async fn wait_job(app: &TestApp, token: &str, hh: i64, id: i64) -> Value {
    for _ in 0..200 {
        let r = app
            .get(
                &format!("/api/v1/households/{hh}/menu-recommendations/{id}"),
                Some(token),
            )
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
        let body = r.json();
        if body["status"] != "RUNNING" {
            return body;
        }
        tokio::time::sleep(std::time::Duration::from_millis(20)).await;
    }
    panic!("menu recommendation job {id} did not finish");
}

pub fn menu_url(hh: i64) -> String {
    format!("/api/v1/households/{hh}/menu-recommendations")
}

pub async fn status(app: &TestApp, token: &str, hh: i64) -> Value {
    let r = app
        .get(&format!("{}/status", menu_url(hh)), Some(token))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    r.json()
}

// ---------------------------------------------------------------------------
// Local HTTP mock server (httpx.MockTransport 대체)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
pub struct Recorded {
    pub method: String,
    pub path: String,
    pub query: String,
    pub headers: axum::http::HeaderMap,
    pub body: Vec<u8>,
}

impl Recorded {
    pub fn json(&self) -> Value {
        serde_json::from_slice(&self.body).unwrap()
    }

    pub fn query_param(&self, key: &str) -> Option<String> {
        self.query.split('&').find_map(|kv| {
            let (k, v) = kv.split_once('=')?;
            (k == key).then(|| {
                urlencoding::decode(&v.replace('+', " "))
                    .unwrap()
                    .into_owned()
            })
        })
    }
}

/// (status, content-type, body). `None` 이면 응답하지 않고 대기 (타임아웃 테스트).
pub type MockReply = Option<(u16, &'static str, String)>;
pub type Responder = dyn Fn(&Recorded, usize) -> MockReply + Send + Sync;

pub struct MockServer {
    pub base: String,
    pub requests: Arc<Mutex<Vec<Recorded>>>,
}

impl MockServer {
    pub async fn start(
        responder: impl Fn(&Recorded, usize) -> MockReply + Send + Sync + 'static,
    ) -> Self {
        use axum::body::{Body, to_bytes};
        use axum::extract::Request;
        use axum::response::Response;

        let requests: Arc<Mutex<Vec<Recorded>>> = Arc::new(Mutex::new(vec![]));
        let responder: Arc<Responder> = Arc::new(responder);
        let reqs = requests.clone();
        let app = axum::Router::new().fallback(move |req: Request| {
            let reqs = reqs.clone();
            let responder = responder.clone();
            async move {
                let (parts, body) = req.into_parts();
                let body = to_bytes(body, usize::MAX).await.unwrap().to_vec();
                let rec = Recorded {
                    method: parts.method.to_string(),
                    path: parts.uri.path().to_string(),
                    query: parts.uri.query().unwrap_or("").to_string(),
                    headers: parts.headers.clone(),
                    body,
                };
                let n = {
                    let mut g = reqs.lock().unwrap();
                    g.push(rec.clone());
                    g.len()
                };
                match responder(&rec, n) {
                    Some((status, ct, body)) => Response::builder()
                        .status(status)
                        .header("content-type", ct)
                        .body(Body::from(body))
                        .unwrap(),
                    None => {
                        tokio::time::sleep(std::time::Duration::from_secs(30)).await;
                        Response::new(Body::empty())
                    }
                }
            }
        });
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            axum::serve(listener, app).await.unwrap();
        });
        MockServer {
            base: format!("http://{addr}"),
            requests,
        }
    }

    pub fn requests(&self) -> Vec<Recorded> {
        self.requests.lock().unwrap().clone()
    }
}

/// 프록시 환경변수를 무시하는 로컬 테스트용 클라이언트.
pub fn local_http() -> reqwest::Client {
    reqwest::Client::builder()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .build()
        .unwrap()
}
