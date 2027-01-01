//! LLM 호출 경계 (테스트에서 가짜 구현을 주입할 수 있는 trait 객체).
//!
//! - OpenAI: Python 은 langchain-openai `ChatOpenAI(...).with_structured_output(..., include_raw=True)`
//!   를 쓴다. 이는 **Chat Completions API** (`POST {base}/chat/completions`) 에
//!   `response_format={"type":"json_schema","json_schema":{...,"strict":true}}`,
//!   `max_completion_tokens`, `stream:false` 를 보내고, SDK `max_retries=1`
//!   (408/409/429/5xx/타임아웃/연결 오류 1회 재시도) 동작을 한다. web_search 도구는 쓰지 않는다.
//! - Gemini: `app/services/gemini_client.py` 의 httpx REST 클라이언트와 동일.

use std::sync::LazyLock;
use std::time::Duration;

use async_trait::async_trait;
use serde_json::{Map, Value, json};
use tokio::time::Instant;

use crate::ai::dish_catalog::{
    CATALOG_NOT_IN_LIST, CATALOG_TITLE_DESCRIPTION, CATALOG_TITLE_DESCRIPTION_STRICT,
    CATALOG_TITLE_FIELD,
};
use crate::ai::schema::{AgentOutput, truncate_chars};
use crate::config::Settings;

/// Python 예외에 대응하는 LLM 호출 오류. `type_name` 은 Python 예외 클래스명과 같게 맞춘다
/// (오류 분류가 `"{type} {message}".lower()` 문자열 검사로 이뤄지기 때문).
#[derive(Debug, Clone, PartialEq)]
pub struct LlmError {
    pub type_name: String,
    pub message: String,
    pub status_code: Option<u16>,
    /// GeminiError.quota_exhausted. Phase 112: OpenAI `429` 본문에 `insufficient_quota` 가 있을 때도 `true`.
    pub quota_exhausted: bool,
    /// StructuredOutputError(raw_text) — 스키마 검증 실패 → REPAIR 1회
    pub structured_raw: Option<String>,
}

impl LlmError {
    pub fn new(type_name: &str, message: impl Into<String>) -> Self {
        LlmError {
            type_name: type_name.into(),
            message: message.into(),
            status_code: None,
            quota_exhausted: false,
            structured_raw: None,
        }
    }

    pub fn gemini(
        message: impl Into<String>,
        status_code: Option<u16>,
        quota_exhausted: bool,
    ) -> Self {
        LlmError {
            status_code,
            quota_exhausted,
            ..LlmError::new("GeminiError", message)
        }
    }

    pub fn structured(message: impl Into<String>, raw_text: impl Into<String>) -> Self {
        LlmError {
            structured_raw: Some(raw_text.into()),
            ..LlmError::new("StructuredOutputError", message)
        }
    }

    pub fn is_gemini(&self) -> bool {
        self.type_name == "GeminiError"
    }

    /// Phase 112: 전체 마감이 가까워 호출을 보내지 않고 건너뜀. 요청을 보내지 않았으므로 사용량도 없다.
    /// 문구에 `timeout` 을 넣어 `classify_ai_exception` 이 `AI_TIMEOUT` 으로 분류하게 한다.
    pub fn deadline_skipped(gemini: bool) -> Self {
        let message = "call skipped: overall AI deadline nearly reached (timeout)";
        if gemini {
            LlmError::gemini(format!("Gemini {message}"), None, false)
        } else {
            LlmError::new(DEADLINE_SKIPPED_TYPE, message)
        }
    }

    pub fn is_deadline_skipped(&self) -> bool {
        self.type_name == DEADLINE_SKIPPED_TYPE
            || (self.is_gemini() && self.message.contains("overall AI deadline nearly reached"))
    }

    /// Phase 112: OpenAI `429 insufficient_quota` (크레딧 소진). 재시도해도 같으므로 같은 공급자의
    /// 나머지 모델·버킷을 건너뛴다.
    pub fn is_openai_insufficient_quota(&self) -> bool {
        !self.is_gemini() && self.status_code == Some(429) && self.quota_exhausted
    }

    /// Phase 112: 2xx 응답을 받은 뒤의 실패(형식 오류·거절·빈 본문). 제공자가 토큰을 썼을 수 있다.
    pub fn after_response(&self) -> bool {
        self.status_code.is_some_and(|s| (200..300).contains(&s))
    }

    pub fn lower(&self) -> String {
        format!("{} {}", self.type_name, self.message).to_lowercase()
    }

    /// Phase 85: 요청을 보낸 뒤 시간 초과·응답 본문 읽기 실패로 끝나 사용량을 받지 못한 경우.
    /// 제공자는 이미 토큰을 썼을 수 있으므로 호출한 쪽이 예약 추정치로 기록한다.
    pub fn may_have_consumed(&self) -> bool {
        match self.type_name.as_str() {
            "OpenAITimeoutError" => true,
            // Phase 183: 본문이 상한을 넘어 버린 응답도 토큰은 이미 쓰였다
            "OpenAIConnectionError" => self.message == RESPONSE_TOO_LARGE,
            "GeminiError" => {
                self.message.contains("(ReadTimeout)") || self.message.contains("(BodyReadError)")
            }
            _ => false,
        }
    }

    /// `_is_auth_error`
    pub fn is_auth_error(&self) -> bool {
        let l = self.lower();
        l.contains("authentication") || l.contains("api key") || l.contains("unauthorized")
    }

    /// `_is_quota_error`
    pub fn is_quota_error(&self) -> bool {
        if self.is_gemini() || self.quota_exhausted {
            return self.quota_exhausted;
        }
        let l = self.lower();
        l.contains("ratelimit") || l.contains("insufficient_quota") || l.contains("quota")
    }
}

impl std::fmt::Display for LlmError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.type_name, self.message)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct TokenUsage {
    pub input_tokens: i64,
    pub output_tokens: i64,
    pub total_tokens: i64,
    pub search_calls: i64,
}

/// 한 번의 OpenAI 구조화 호출 결과. `usage` 는 파싱 실패여도 응답이 왔으면 채워진다
/// (Python `on_message(raw_message)`).
pub struct OpenAiOutcome {
    pub usage: Option<TokenUsage>,
    pub result: Result<AgentOutput, LlmError>,
}

#[async_trait]
pub trait OpenAiChat: Send + Sync {
    /// `_invoke_structured_model(model_name, system_prompt, user_prompt, on_message=...)`
    async fn invoke_structured(
        &self,
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
    ) -> OpenAiOutcome;

    /// Phase 112: 전체 마감(`deadline`)을 넘지 않도록 호출 제한 시간·재시도 대기를 줄인다.
    /// 기본 구현은 마감을 무시한다(테스트용 가짜 구현).
    async fn invoke_structured_by(
        &self,
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
        deadline: Option<Instant>,
    ) -> OpenAiOutcome {
        let _ = deadline;
        self.invoke_structured(settings, model, system, user).await
    }

    /// Phase 257: 요청마다 만든 응답 형식(`response_format` — [`openai_response_format_for`])으로 호출한다.
    /// `None` 이면 고정 형식([`OPENAI_RESPONSE_FORMAT`]). 기본 구현은 형식을 무시한다(테스트용 가짜 구현).
    async fn invoke_structured_with(
        &self,
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
        deadline: Option<Instant>,
        response_format: Option<&Value>,
    ) -> OpenAiOutcome {
        let _ = response_format;
        self.invoke_structured_by(settings, model, system, user, deadline)
            .await
    }
}

// ---------------------------------------------------------------------------
// Phase 112: 전체 마감
// ---------------------------------------------------------------------------

/// Phase 183: LLM 응답 본문 상한. 메뉴 추천 JSON 은 수십 KB 이고, 검색 근거가 붙어도 수백 KB 를 넘지 않는다.
pub const LLM_MAX_BODY_BYTES: usize = 4 * 1024 * 1024;
const RESPONSE_TOO_LARGE: &str = "Response body too large.";

pub const DEADLINE_SKIPPED_TYPE: &str = "AIDeadlineSkipped";
/// 호출마다 남겨 두는 시간. 다음 버킷(Gemini 등)과 결과 저장이 돌 수 있게 한다.
pub const DEADLINE_RESERVE: Duration = Duration::from_secs(20);
/// 이보다 짧은 호출은 보내지 않는다(응답을 받을 가망이 거의 없음).
pub const MIN_CALL_TIMEOUT: Duration = Duration::from_secs(5);

/// 호출 1회의 제한 시간: `min(configured, 남은 시간 - DEADLINE_RESERVE)`.
/// 마감이 없으면 `configured`, 남는 몫이 [`MIN_CALL_TIMEOUT`]보다 짧으면 `None`(보내지 않음).
pub fn deadline_call_timeout(
    configured: Duration,
    deadline: Option<Instant>,
    now: Instant,
) -> Option<Duration> {
    let Some(deadline) = deadline else {
        return Some(configured);
    };
    let budget = deadline
        .saturating_duration_since(now)
        .saturating_sub(DEADLINE_RESERVE);
    (budget >= MIN_CALL_TIMEOUT).then(|| configured.min(budget))
}

/// `wait` 만큼 기다린 뒤에도 호출 1회를 보낼 시간이 남는지.
pub fn retry_fits(wait: Duration, deadline: Option<Instant>, now: Instant) -> bool {
    deadline_call_timeout(MIN_CALL_TIMEOUT, deadline, now + wait).is_some()
}

// ---------------------------------------------------------------------------
// OpenAI (Chat Completions + json_schema structured output)
// ---------------------------------------------------------------------------

pub static OPENAI_RESPONSE_FORMAT: LazyLock<Value> = LazyLock::new(|| {
    serde_json::from_str(include_str!("schemas/openai_response_format.json"))
        .expect("openai response format")
});

/// Phase 257 (워커 `dish_catalog.inject_catalog_title`): JSON 스키마(`$defs.RecommendedMenu` 가 있는 Pydantic
/// 스키마 또는 OpenAI strict 스키마)의 메뉴 맨 앞에 필수 칸 `catalog_title`(enum: 후보 제목 + `후보에 없음`)을
/// 넣는다. 다른 키(`additionalProperties` 등)는 건드리지 않는다 — strict 형식의 규칙(모든 칸 필수,
/// `additionalProperties: false`)이 그대로 지켜진다. `titles` 가 비었거나 메뉴 정의가 없으면 아무것도 하지 않는다.
pub fn inject_catalog_title(schema: &mut Value, titles: &[&str]) {
    inject_catalog_title_strict(schema, titles, false);
}

/// Phase 267 (워커 `inject_catalog_title` 의 `strict`): [`inject_catalog_title`] 와 같되, `strict`(후보만 고르게
/// 하는 요청 — [`crate::ai::dish_catalog::candidates_only`])면 `후보에 없음` 값과 그 설명이 없다.
pub fn inject_catalog_title_strict(schema: &mut Value, titles: &[&str], strict: bool) {
    if titles.is_empty() {
        return;
    }
    let Some(menu) = schema
        .pointer_mut("/$defs/RecommendedMenu")
        .and_then(Value::as_object_mut)
    else {
        return;
    };
    let mut choices: Vec<&str> = titles.to_vec();
    if !strict {
        choices.push(CATALOG_NOT_IN_LIST);
    }
    let mut properties = Map::new();
    properties.insert(
        CATALOG_TITLE_FIELD.into(),
        json!({
            "description": if strict {
                CATALOG_TITLE_DESCRIPTION_STRICT
            } else {
                CATALOG_TITLE_DESCRIPTION
            },
            "enum": choices,
            "title": "Catalog Title",
            "type": "string",
        }),
    );
    if let Some(Value::Object(old)) = menu.get("properties") {
        for (k, v) in old {
            if k != CATALOG_TITLE_FIELD {
                properties.insert(k.clone(), v.clone());
            }
        }
    }
    menu.insert("properties".into(), Value::Object(properties));
    let mut required = vec![json!(CATALOG_TITLE_FIELD)];
    if let Some(Value::Array(old)) = menu.get("required") {
        required.extend(
            old.iter()
                .filter(|k| k.as_str() != Some(CATALOG_TITLE_FIELD))
                .cloned(),
        );
    }
    menu.insert("required".into(), Value::Array(required));
}

/// Phase 257 (워커 `menu_agent.openai_response_format_for`): 이 요청의 OpenAI 응답 형식. 후보 제목이 있으면
/// 메뉴 맨 앞에 `catalog_title` 을 넣고, 없으면 고정 형식 그대로다.
pub fn openai_response_format_for(titles: &[&str]) -> Value {
    openai_response_format_for_strict(titles, false)
}

/// Phase 267: [`openai_response_format_for`] + `strict`(그 칸에 `후보에 없음` 값을 넣지 않는다).
pub fn openai_response_format_for_strict(titles: &[&str], strict: bool) -> Value {
    let mut format = OPENAI_RESPONSE_FORMAT.clone();
    if let Some(schema) = format.pointer_mut("/json_schema/schema") {
        inject_catalog_title_strict(schema, titles, strict);
    }
    format
}

pub struct HttpOpenAi {
    pub http: reqwest::Client,
}

pub fn openai_status_error(status: u16, body: &str) -> LlmError {
    let type_name = match status {
        400 => "OpenAIInvalidRequestError",
        401 => "OpenAIAuthenticationError",
        403 => "OpenAIPermissionDeniedError",
        404 => "OpenAIModelNotFoundError",
        409 => "ConflictError",
        422 => "UnprocessableEntityError",
        429 => "OpenAIRateLimitError",
        s if s >= 500 => "OpenAIAPIError",
        _ => "APIStatusError",
    };
    let parsed: Option<Value> = serde_json::from_str(body).ok();
    let msg = parsed
        .as_ref()
        .and_then(|v| v.get("error"))
        .and_then(|e| e.get("message"))
        .and_then(|m| m.as_str())
        .map(String::from)
        .or_else(|| parsed.as_ref().map(|v| v.to_string()))
        .unwrap_or_else(|| body.to_string());
    // Phase 119: JSON이 아닌 본문(프록시 HTML 등)이나 통째 직렬화한 본문이 그대로 오류 메시지·로그에 실리지
    // 않도록 500자로 자른다.
    let msg = if msg.chars().count() > OPENAI_ERROR_MESSAGE_MAX_CHARS {
        format!(
            "{}...",
            truncate_chars(&msg, OPENAI_ERROR_MESSAGE_MAX_CHARS - 3)
        )
    } else {
        msg
    };
    LlmError {
        status_code: Some(status),
        // Phase 112: 크레딧 소진은 재시도·같은 공급자 대체로 풀리지 않는다.
        quota_exhausted: status == 429 && body.contains("insufficient_quota"),
        ..LlmError::new(type_name, format!("Error code: {status} - {msg}"))
    }
}

/// Phase 119: `openai_status_error` 메시지 상한(문자).
pub const OPENAI_ERROR_MESSAGE_MAX_CHARS: usize = 500;

fn is_retryable_status(s: u16) -> bool {
    s == 408 || s == 409 || s == 429 || s >= 500
}

impl HttpOpenAi {
    pub fn build_body(settings: &Settings, model: &str, system: &str, user: &str) -> Value {
        Self::build_body_with(settings, model, system, user, None)
    }

    /// Phase 257: `response_format` 이 있으면 고정 형식 대신 그 형식(요청마다 만든 것)을 싣는다.
    pub fn build_body_with(
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
        response_format: Option<&Value>,
    ) -> Value {
        json!({
            "model": model,
            "stream": false,
            "messages": [
                {"content": system, "role": "system"},
                {"content": user, "role": "user"},
            ],
            "max_completion_tokens": settings.ai_max_output_tokens_per_call,
            "response_format": response_format.unwrap_or(&OPENAI_RESPONSE_FORMAT),
        })
    }

    async fn send_once(
        &self,
        settings: &Settings,
        body: &Value,
        timeout: Duration,
    ) -> Result<(u16, Option<u64>, String), LlmError> {
        let url = format!(
            "{}/chat/completions",
            settings.openai_base_url.trim_end_matches('/')
        );
        let resp = self
            .http
            .post(url)
            .bearer_auth(settings.openai_api_key.trim())
            .json(body)
            .timeout(timeout)
            .send()
            .await
            .map_err(|e| {
                if e.is_timeout() {
                    LlmError::new("OpenAITimeoutError", "Request timed out.")
                } else {
                    LlmError::new("OpenAIConnectionError", "Connection error.")
                }
            })?;
        let status = resp.status().as_u16();
        let retry_after = resp
            .headers()
            .get("retry-after")
            .and_then(|v| v.to_str().ok())
            .and_then(|v| v.trim().parse::<u64>().ok());
        // Phase 183: 응답 본문은 LLM_MAX_BODY_BYTES 까지만 읽는다 (256MB 컨테이너에서 메모리 폭주 방지)
        let text = super::worker::read_body_limited(resp, LLM_MAX_BODY_BYTES)
            .await
            .map_err(|e| {
                if e.is_timeout() {
                    LlmError::new("OpenAITimeoutError", "Request timed out.")
                } else {
                    LlmError::new("OpenAIConnectionError", "Connection error.")
                }
            })?
            .ok_or_else(|| LlmError::new("OpenAIConnectionError", RESPONSE_TOO_LARGE))?;
        Ok((status, retry_after, text))
    }
}

/// 2xx 응답 본문 해석. 실패 오류에는 `status_code = 200` 을 붙여 응답을 받은 뒤의 실패임을 표시한다
/// (Phase 112: 사용량이 없으면 호출한 쪽이 예약 추정치로 기록).
pub fn parse_openai_completion(text: &str) -> OpenAiOutcome {
    let mut outcome = parse_openai_completion_inner(text);
    if let Err(e) = &mut outcome.result {
        e.status_code = Some(200);
    }
    outcome
}

fn parse_openai_completion_inner(text: &str) -> OpenAiOutcome {
    let payload: Value = match serde_json::from_str(text) {
        Ok(v) => v,
        Err(e) => {
            return OpenAiOutcome {
                usage: None,
                result: Err(LlmError::new("JSONDecodeError", e.to_string())),
            };
        }
    };
    let usage = payload.get("usage").filter(|u| u.is_object()).map(|u| {
        let g = |k: &str| u.get(k).and_then(|v| v.as_i64()).unwrap_or(0);
        TokenUsage {
            input_tokens: g("prompt_tokens"),
            output_tokens: g("completion_tokens"),
            total_tokens: g("total_tokens"),
            search_calls: 0,
        }
    });
    let message = payload.pointer("/choices/0/message");
    let content = message
        .and_then(|m| m.get("content"))
        .and_then(|c| c.as_str());
    // Phase 112: 본문이 있으면 Python `StructuredOutputError(raw_text[:8000])` 처럼 수리(REPAIR) 대상으로 넘긴다.
    let result = match content {
        Some(c) => match serde_json::from_str::<Value>(c) {
            Ok(v) => AgentOutput::from_value(&v).map_err(|e| {
                LlmError::structured(
                    format!(
                        "Structured output parsing failed: 1 validation error for MenuRecommendationAgentOutput\n{e}"
                    ),
                    truncate_chars(c, 8000),
                )
            }),
            Err(e) => Err(LlmError::structured(
                format!("Structured output parsing failed: Invalid JSON: {e}"),
                truncate_chars(c, 8000),
            )),
        },
        None => {
            let refusal = message
                .and_then(|m| m.get("refusal"))
                .and_then(|r| r.as_str());
            match refusal {
                Some(r) => Err(LlmError::new("OpenAIRefusalError", r.to_string())),
                None => Err(LlmError::new(
                    "ValueError",
                    "Structured output response has no content",
                )),
            }
        }
    };
    OpenAiOutcome { usage, result }
}

#[async_trait]
impl OpenAiChat for HttpOpenAi {
    async fn invoke_structured(
        &self,
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
    ) -> OpenAiOutcome {
        self.invoke_structured_by(settings, model, system, user, None)
            .await
    }

    async fn invoke_structured_by(
        &self,
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
        deadline: Option<Instant>,
    ) -> OpenAiOutcome {
        self.invoke_structured_with(settings, model, system, user, deadline, None)
            .await
    }

    async fn invoke_structured_with(
        &self,
        settings: &Settings,
        model: &str,
        system: &str,
        user: &str,
        deadline: Option<Instant>,
        response_format: Option<&Value>,
    ) -> OpenAiOutcome {
        let fail = |e: LlmError| OpenAiOutcome {
            usage: None,
            result: Err(e),
        };
        let configured = Duration::from_secs(settings.ai_menu_timeout_seconds.clamp(15, 45));
        // Phase 257: 요청마다 만든 응답 형식이 있으면 그것으로 보낸다
        let body = Self::build_body_with(settings, model, system, user, response_format);
        let mut attempt = 0;
        loop {
            attempt += 1;
            let last = attempt > 1; // max_retries=1
            // Phase 112: 남은 시간으로 제한 시간을 줄이고, 모자라면 보내지 않는다.
            let Some(timeout) = deadline_call_timeout(configured, deadline, Instant::now()) else {
                return fail(LlmError::deadline_skipped(false));
            };
            match self.send_once(settings, &body, timeout).await {
                Ok((200..=299, _, text)) => return parse_openai_completion(&text),
                Ok((status, retry_after, text)) => {
                    let err = openai_status_error(status, &text);
                    if !last && is_retryable_status(status) && !err.is_openai_insufficient_quota() {
                        let wait = retry_after
                            .filter(|s| *s > 0 && *s <= 60)
                            .map(Duration::from_secs)
                            .unwrap_or(Duration::from_millis(500));
                        // Phase 112: 기다린 뒤 호출할 시간이 없으면 재시도하지 않는다.
                        if retry_fits(wait, deadline, Instant::now()) {
                            tokio::time::sleep(wait).await;
                            continue;
                        }
                    }
                    return fail(err);
                }
                Err(e) => {
                    let wait = Duration::from_millis(500);
                    if !last && retry_fits(wait, deadline, Instant::now()) {
                        tokio::time::sleep(wait).await;
                        continue;
                    }
                    return fail(e);
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Gemini
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Default)]
pub struct GeminiResult {
    pub text: String,
    pub model_name: String,
    pub input_tokens: i64,
    pub output_tokens: i64,
    pub total_tokens: i64,
    pub search_calls: i64,
    pub web_search_queries: Vec<String>,
    pub grounding_urls: Vec<String>,
    pub has_usage: bool,
}

pub fn strip_code_fence(text: &str) -> String {
    let mut cleaned = text.trim().to_string();
    if cleaned.starts_with("```") {
        cleaned = match cleaned.split_once('\n') {
            Some((_, rest)) => rest.to_string(),
            None => String::new(),
        };
        if let Some(stripped) = cleaned.trim_end().strip_suffix("```") {
            cleaned = stripped.to_string();
        }
    }
    cleaned.trim().to_string()
}

impl GeminiResult {
    pub fn parse_json(&self) -> Result<Value, String> {
        serde_json::from_str(&strip_code_fence(&self.text)).map_err(|e| e.to_string())
    }
}

pub struct GeminiRequest<'a> {
    pub prompt: &'a str,
    pub system_instruction: Option<&'a str>,
    pub use_search: bool,
    pub response_schema: Option<&'a Value>,
    /// Phase 112: 전체 마감. 시도마다 남은 시간으로 제한 시간을 줄이고, 모자라면 보내지 않는다.
    pub deadline: Option<Instant>,
}

/// `generate()` 결과. `usage` 는 usageMetadata 가 있는 응답마다 `on_usage` 로 보고되던 값
/// (빈 응답으로 실패해도 채워진다).
pub struct GeminiOutcome {
    pub usage: Option<GeminiResult>,
    pub result: Result<GeminiResult, LlmError>,
}

#[async_trait]
pub trait GeminiApi: Send + Sync {
    async fn generate(&self, settings: &Settings, req: GeminiRequest<'_>) -> GeminiOutcome;
}

const SCHEMA_KEYS: [&str; 12] = [
    "type",
    "format",
    "description",
    "nullable",
    "enum",
    "items",
    "properties",
    "required",
    "minItems",
    "maxItems",
    "minimum",
    "maximum",
];

/// Pydantic JSON 스키마 → Gemini OpenAPI-subset `responseSchema`.
pub fn to_gemini_schema(raw: &Value) -> Value {
    let empty = Map::new();
    let defs = raw
        .get("$defs")
        .and_then(|d| d.as_object())
        .unwrap_or(&empty);

    fn convert(node: &Value, defs: &Map<String, Value>) -> Value {
        let Some(obj) = node.as_object() else {
            return node.clone();
        };
        if let Some(r) = obj.get("$ref").and_then(|r| r.as_str()) {
            let name = r.rsplit('/').next().unwrap_or(r);
            return convert(defs.get(name).unwrap_or(&json!({})), defs);
        }
        if let Some(any) = obj.get("anyOf").and_then(|a| a.as_array()) {
            let options: Vec<&Value> = any
                .iter()
                .filter(|o| o.get("type") != Some(&json!("null")))
                .collect();
            let nullable = options.len() != any.len();
            let mut base = match options.first() {
                Some(o) => convert(o, defs),
                None => json!({"type": "STRING"}),
            };
            if let Some(m) = base.as_object_mut() {
                if nullable {
                    m.insert("nullable".into(), json!(true));
                }
                if let Some(d) = obj.get("description") {
                    m.insert("description".into(), d.clone());
                }
            }
            return base;
        }
        let mut out = Map::new();
        for (k, v) in obj {
            if !SCHEMA_KEYS.contains(&k.as_str()) {
                continue;
            }
            match k.as_str() {
                "type" => {
                    let s = v
                        .as_str()
                        .map(String::from)
                        .unwrap_or_else(|| v.to_string());
                    out.insert(k.clone(), json!(s.to_uppercase()));
                }
                "properties" => {
                    let props: Map<String, Value> = v
                        .as_object()
                        .map(|m| {
                            m.iter()
                                .map(|(n, s)| (n.clone(), convert(s, defs)))
                                .collect()
                        })
                        .unwrap_or_default();
                    out.insert(k.clone(), Value::Object(props));
                }
                "items" => {
                    out.insert(k.clone(), convert(v, defs));
                }
                _ => {
                    out.insert(k.clone(), v.clone());
                }
            }
        }
        if out.contains_key("properties") && !out.contains_key("type") {
            out.insert("type".into(), json!("OBJECT"));
        }
        Value::Object(out)
    }
    convert(raw, defs)
}

pub static MENU_OUTPUT_PYDANTIC_SCHEMA: LazyLock<Value> = LazyLock::new(|| {
    serde_json::from_str(include_str!("schemas/menu_output_pydantic.json"))
        .expect("pydantic schema")
});

/// `to_gemini_schema(MenuRecommendationAgentOutput)`
pub static MENU_OUTPUT_GEMINI_SCHEMA: LazyLock<Value> =
    LazyLock::new(|| to_gemini_schema(&MENU_OUTPUT_PYDANTIC_SCHEMA));

/// Phase 257 (워커 `menu_agent.gemini_response_schema_for`): 이 요청의 Gemini `responseSchema`. 후보 제목이
/// 있으면 Pydantic 스키마의 메뉴 맨 앞에 `catalog_title` 을 넣은 뒤 같은 변환([`to_gemini_schema`])을 거친다
/// (`enum`·`description`·`required` 는 변환에서 남고 `title` 은 빠진다). 없으면 고정 형식 그대로다.
pub fn gemini_response_schema_for(titles: &[&str]) -> Value {
    gemini_response_schema_for_strict(titles, false)
}

/// Phase 267: [`gemini_response_schema_for`] + `strict`(그 칸에 `후보에 없음` 값을 넣지 않는다).
pub fn gemini_response_schema_for_strict(titles: &[&str], strict: bool) -> Value {
    if titles.is_empty() {
        return MENU_OUTPUT_GEMINI_SCHEMA.clone();
    }
    let mut raw = MENU_OUTPUT_PYDANTIC_SCHEMA.clone();
    inject_catalog_title_strict(&mut raw, titles, strict);
    let mut schema = to_gemini_schema(&raw);
    // Phase 257: 메뉴 하나의 칸 순서를 적는다(`propertyOrdering` — Gemini REST `Schema` 의 문서에 있는 칸).
    // 예전 모델은 칸을 글자 순서로 내기도 해서, 적지 않으면 `catalog_title`(고르기)이 제목·재료보다 뒤에
    // 나올 수 있다. 요청별 형식에만 넣는다(고정 형식은 그대로). 제공자가 이 칸을 거절하면(HTTP 400)
    // 고정 형식으로 다시 부르는 안전망이 받는다.
    if let Some(menu) = schema
        .pointer_mut("/properties/menus/items")
        .and_then(Value::as_object_mut)
    {
        let order: Vec<Value> = menu
            .get("properties")
            .and_then(Value::as_object)
            .map(|p| p.keys().map(|k| json!(k)).collect())
            .unwrap_or_default();
        menu.insert(GEMINI_PROPERTY_ORDERING.into(), Value::Array(order));
    }
    schema
}

/// Phase 257: Gemini `Schema.propertyOrdering`(응답에서 칸이 나오는 순서).
pub const GEMINI_PROPERTY_ORDERING: &str = "propertyOrdering";

/// Phase 257: 한 요청의 응답 형식 묶음(합성·수리 호출이 같은 것을 쓴다).
#[derive(Debug, Clone, PartialEq)]
pub struct CatalogSchemas {
    pub openai: Value,
    pub gemini: Value,
}

impl CatalogSchemas {
    /// 후보 제목이 비면 `None`(고정 형식을 쓴다).
    pub fn for_titles(titles: &[&str]) -> Option<Self> {
        Self::for_titles_strict(titles, false)
    }

    /// Phase 267: [`Self::for_titles`] + `strict`(후보만 고르게 하는 요청 — 그 칸에 `후보에 없음` 값이 없다).
    pub fn for_titles_strict(titles: &[&str], strict: bool) -> Option<Self> {
        (!titles.is_empty()).then(|| CatalogSchemas {
            openai: openai_response_format_for_strict(titles, strict),
            gemini: gemini_response_schema_for_strict(titles, strict),
        })
    }
}

/// Phase 257: 요청마다 만든 응답 형식(`catalog_title`)을 제공자가 거절했을 때 기억하는 시간. 이 시간 동안 그
/// 제공자에는 고정 형식만 보낸다.
pub const CATALOG_SCHEMA_REJECT_WINDOW: Duration = Duration::from_secs(30 * 60);
/// Phase 257: [`CatalogSchemaGuard`] 의 제공자 이름.
pub const SCHEMA_PROVIDER_OPENAI: &str = "openai";
pub const SCHEMA_PROVIDER_GEMINI: &str = "gemini";

/// Phase 257: 제공자가 **요청 자체를** 거절한 오류면 그 HTTP 상태(형식 문제일 수 있는 것) — `400`(OpenAI
/// `invalid_request_error`, Gemini `INVALID_ARGUMENT`)과 `422` 뿐이다. 그 밖의 4xx(`404` 없어진 모델·`409`·
/// `413` 등)·인증(`401`·`403`)·시간 초과(`408`)·한도(`429`)·5xx·네트워크 오류·마감으로 보내지 않은 호출·2xx
/// 뒤의 실패는 해당하지 않는다(기존 처리 그대로).
pub fn schema_rejection_status(e: &LlmError) -> Option<u16> {
    e.status_code
        .filter(|s| SCHEMA_REJECTION_STATUSES.contains(s))
}

/// Phase 257: 응답 형식 거절로 보는 HTTP 상태(워커 `menu_agent.SCHEMA_REJECTION_STATUSES` 와 같은 값).
pub const SCHEMA_REJECTION_STATUSES: [u16; 2] = [400, 422];

/// Phase 257 (워커 `menu_agent.is_provider_call_timeout`): 제공자 호출 하나가 제한 시간 안에 끝나지 않은
/// 오류인지 — OpenAI 요청 시간 초과, Gemini 읽기 시간 초과. 작업 전체 마감이 가까워 보내지 않은 호출
/// ([`LlmError::is_deadline_skipped`])·연결 오류·HTTP 오류는 아니다. 요청마다 만든 응답 형식은 제공자가 처음
/// 보는 형식이라 준비(문법 컴파일)가 느릴 수 있으므로, 그 형식으로 부른 호출이 시간 초과로 끝나면 이 요청의
/// 남은 호출은 고정 형식을 쓴다.
pub fn is_provider_call_timeout(e: &LlmError) -> bool {
    if e.is_deadline_skipped() {
        return false;
    }
    match e.type_name.as_str() {
        "OpenAITimeoutError" => true,
        "GeminiError" => e.message.contains("(ReadTimeout)"),
        _ => false,
    }
}

/// Phase 257: 고정 형식으로 다시 부른 결과가 "형식이 문제였다"를 확인해 주는지 — 성공했거나 2xx 응답을 받은
/// 뒤의 실패(형식 검증 실패·거절·빈 본문)면 요청은 받아들여진 것이다. 같은 4xx·시간 초과·5xx 면 알 수 없다.
pub fn static_retry_confirms_schema_rejection<T>(result: &Result<T, LlmError>) -> bool {
    match result {
        Ok(_) => true,
        Err(e) => e.after_response() || e.structured_raw.is_some(),
    }
}

type GuardClock = Box<dyn Fn() -> std::time::Instant + Send + Sync>;

/// Phase 257: 요청마다 만든 응답 형식을 거절한 제공자를 프로세스 안에서 기억한다([`crate::ai::AiServices`] 에
/// 하나 — 요청 사이에 공유). 거절이 확인되면 [`CATALOG_SCHEMA_REJECT_WINDOW`] 동안 그 제공자에는 고정 형식만
/// 보낸다. 시각만 담는다(사용자 글·형식 내용 없음). 시계는 테스트에서 바꿀 수 있다.
pub struct CatalogSchemaGuard {
    clock: GuardClock,
    rejected_at: std::sync::Mutex<std::collections::HashMap<String, std::time::Instant>>,
}

impl Default for CatalogSchemaGuard {
    fn default() -> Self {
        Self::with_clock(std::time::Instant::now)
    }
}

impl CatalogSchemaGuard {
    pub fn with_clock(clock: impl Fn() -> std::time::Instant + Send + Sync + 'static) -> Self {
        CatalogSchemaGuard {
            clock: Box::new(clock),
            rejected_at: std::sync::Mutex::new(std::collections::HashMap::new()),
        }
    }

    /// 이 제공자에 지금은 고정 형식만 보내야 하는지(거절을 기억한 시간 안).
    pub fn suppressed(&self, provider: &str) -> bool {
        let now = (self.clock)();
        let mut map = self.rejected_at.lock().unwrap_or_else(|e| e.into_inner());
        match map.get(provider) {
            Some(at) if now.saturating_duration_since(*at) < CATALOG_SCHEMA_REJECT_WINDOW => true,
            Some(_) => {
                map.remove(provider);
                false
            }
            None => false,
        }
    }

    /// 거절을 기억한다. 새로 기억하기 시작했으면 `true`(이미 기억하는 중이면 시각을 바꾸지 않고 `false`).
    /// 시작할 때 경고 한 줄을 남긴다(제공자·HTTP 상태만).
    pub fn note_rejected(&self, provider: &str, status: u16) -> bool {
        if self.suppressed(provider) {
            return false;
        }
        let now = (self.clock)();
        self.rejected_at
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(provider.to_string(), now);
        tracing::warn!(
            "catalog_title response schema rejected by {provider} (HTTP {status}); using the static schema for this provider for {} minutes",
            CATALOG_SCHEMA_REJECT_WINDOW.as_secs() / 60
        );
        true
    }
}

fn extract_text(payload: &Value) -> String {
    let mut texts: Vec<String> = Vec::new();
    for cand in payload
        .get("candidates")
        .and_then(|c| c.as_array())
        .into_iter()
        .flatten()
    {
        let parts = cand.pointer("/content/parts").and_then(|p| p.as_array());
        for part in parts.into_iter().flatten() {
            if let Some(t) = part.get("text").and_then(|t| t.as_str()) {
                let thought = part.get("thought").is_some_and(|v| match v {
                    Value::Bool(b) => *b,
                    Value::Null => false,
                    Value::String(s) => !s.is_empty(),
                    Value::Number(n) => n.as_f64() != Some(0.0),
                    _ => true,
                });
                if thought {
                    continue;
                }
                texts.push(t.to_string());
            }
        }
        if !texts.is_empty() {
            break;
        }
    }
    texts.concat()
}

fn extract_grounding(payload: &Value) -> (Vec<String>, Vec<String>) {
    // Phase 268: 출처 제목(`web.title`)은 읽지 않는다 — 페이지가 정하는 글이라 링크를 받아들이는 호스트를
    // 정하는 데 쓸 수 없다([`crate::ai::links::trusted_hosts`] 는 출처 주소의 호스트만 본다).
    let mut queries: Vec<String> = Vec::new();
    let mut urls: Vec<String> = Vec::new();
    for cand in payload
        .get("candidates")
        .and_then(|c| c.as_array())
        .into_iter()
        .flatten()
    {
        let Some(meta) = cand.get("groundingMetadata") else {
            continue;
        };
        for q in meta
            .get("webSearchQueries")
            .and_then(|q| q.as_array())
            .into_iter()
            .flatten()
        {
            if let Some(q) = q.as_str()
                && !queries.iter().any(|x| x == q)
            {
                queries.push(q.into());
            }
        }
        for chunk in meta
            .get("groundingChunks")
            .and_then(|q| q.as_array())
            .into_iter()
            .flatten()
        {
            if let Some(u) = chunk.pointer("/web/uri").and_then(|u| u.as_str())
                && !urls.iter().any(|x| x == u)
            {
                urls.push(u.into());
            }
        }
    }
    (queries, urls)
}

fn py_int(v: Option<&Value>) -> i64 {
    match v {
        Some(Value::Number(n)) => n
            .as_i64()
            .or_else(|| n.as_f64().map(|f| f.trunc() as i64))
            .unwrap_or(0)
            .max(0),
        Some(Value::Bool(b)) => *b as i64,
        Some(Value::String(s)) => s.trim().parse::<i64>().unwrap_or(0).max(0),
        _ => 0,
    }
}

const FALLBACK_STATUS_CODES: [u16; 3] = [404, 429, 503];

/// `GeminiClient` (설정값을 덮어쓸 수 있는 REST 클라이언트).
#[derive(Clone)]
pub struct GeminiClient {
    pub api_key: String,
    pub model: String,
    pub fallback_models: Vec<String>,
    pub timeout_seconds: f64,
    pub thinking_budget: i64,
    pub max_output_tokens: i64,
    pub base_url: String,
    pub http: reqwest::Client,
}

impl GeminiClient {
    pub fn from_settings(settings: &Settings, http: reqwest::Client) -> Self {
        GeminiClient {
            api_key: settings.gemini_api_key.trim().to_string(),
            model: settings.gemini_model.trim().to_string(),
            fallback_models: settings.gemini_fallback_models_list(),
            timeout_seconds: settings.gemini_timeout_seconds,
            thinking_budget: settings.gemini_thinking_budget,
            max_output_tokens: settings.ai_max_output_tokens_per_call,
            base_url: settings.gemini_base_url.trim_end_matches('/').to_string(),
            http,
        }
    }

    pub fn configured(&self) -> bool {
        !self.api_key.is_empty()
    }

    pub fn model_chain(&self) -> Vec<String> {
        let mut chain: Vec<String> = Vec::new();
        for name in std::iter::once(&self.model).chain(self.fallback_models.iter()) {
            let c = name.trim();
            if !c.is_empty() && !chain.iter().any(|x| x == c) {
                chain.push(c.to_string());
            }
        }
        chain
    }

    pub fn build_body(&self, req: &GeminiRequest<'_>, include_thinking: bool) -> Value {
        let mut gc = Map::new();
        gc.insert("maxOutputTokens".into(), json!(self.max_output_tokens));
        if include_thinking {
            gc.insert(
                "thinkingConfig".into(),
                json!({"thinkingBudget": self.thinking_budget}),
            );
        }
        if !req.use_search
            && let Some(schema) = req.response_schema
        {
            gc.insert("responseMimeType".into(), json!("application/json"));
            gc.insert("responseSchema".into(), schema.clone());
        }
        let mut body = Map::new();
        body.insert(
            "contents".into(),
            json!([{"role": "user", "parts": [{"text": req.prompt}]}]),
        );
        body.insert("generationConfig".into(), Value::Object(gc));
        if let Some(si) = req.system_instruction.filter(|s| !s.is_empty()) {
            body.insert("systemInstruction".into(), json!({"parts": [{"text": si}]}));
        }
        if req.use_search {
            body.insert("tools".into(), json!([{"google_search": {}}]));
        }
        Value::Object(body)
    }

    pub async fn generate(&self, req: GeminiRequest<'_>) -> GeminiOutcome {
        let fail = |e: LlmError| GeminiOutcome {
            usage: None,
            result: Err(e),
        };
        if !self.configured() {
            return fail(LlmError::gemini(
                "GEMINI_API_KEY is not configured",
                None,
                false,
            ));
        }
        if req.use_search && req.response_schema.is_some() {
            return fail(LlmError::new(
                "ValueError",
                "Google Search grounding and responseSchema cannot be combined",
            ));
        }
        let mut last_error: Option<LlmError> = None;
        let configured = Duration::from_secs_f64(self.timeout_seconds.max(0.001));
        'models: for model_name in self.model_chain() {
            let mut include_thinking = true;
            for _attempt in 0..2 {
                let Some(timeout) = deadline_call_timeout(configured, req.deadline, Instant::now())
                else {
                    // 앞 모델의 실제 오류(429 등)가 있으면 그것을 돌려준다(쿼터 판정 유지).
                    last_error =
                        Some(last_error.unwrap_or_else(|| LlmError::deadline_skipped(true)));
                    break 'models;
                };
                let body = self.build_body(&req, include_thinking);
                let url = format!("{}/models/{}:generateContent", self.base_url, model_name);
                let resp = self
                    .http
                    .post(url)
                    .header("x-goog-api-key", &self.api_key)
                    .json(&body)
                    .timeout(timeout)
                    .send()
                    .await;
                let resp = match resp {
                    Ok(r) => r,
                    Err(e) => {
                        let kind = if e.is_timeout() {
                            "ReadTimeout"
                        } else if e.is_connect() {
                            "ConnectError"
                        } else {
                            "HTTPError"
                        };
                        last_error = Some(LlmError::gemini(
                            format!("Gemini network error ({kind})"),
                            None,
                            false,
                        ));
                        break;
                    }
                };
                let status = resp.status().as_u16();
                if status == 200 {
                    // Phase 85: 본문 읽기 실패를 "JSON 아님"(사용량 0)으로 보지 않고 네트워크 오류로 돌려,
                    // 호출한 쪽이 예약 추정치를 기록하게 한다.
                    // Phase 183: 본문은 LLM_MAX_BODY_BYTES 까지만 읽고, 넘으면 본문 읽기 실패와 같이 처리한다
                    let read = super::worker::read_body_limited(resp, LLM_MAX_BODY_BYTES).await;
                    let text = match read {
                        Ok(Some(t)) => t,
                        other => {
                            let kind = match &other {
                                Err(e) if e.is_timeout() => "ReadTimeout",
                                _ => "BodyReadError",
                            };
                            last_error = Some(LlmError::gemini(
                                format!("Gemini network error ({kind})"),
                                None,
                                false,
                            ));
                            break;
                        }
                    };
                    return self.handle_success(&text, &model_name, req.use_search);
                }
                if status == 400 && include_thinking {
                    include_thinking = false;
                    continue;
                }
                last_error = Some(LlmError::gemini(
                    format!("Gemini HTTP {status} ({model_name})"),
                    Some(status),
                    status == 429,
                ));
                break;
            }
            if let Some(e) = &last_error
                && e.status_code
                    .is_some_and(|s| FALLBACK_STATUS_CODES.contains(&s))
            {
                tracing::warn!(
                    "Gemini model {model_name} failed (HTTP {:?}); trying next fallback model",
                    e.status_code
                );
                continue;
            }
            break;
        }
        fail(
            last_error
                .unwrap_or_else(|| LlmError::gemini("Gemini: no model configured", None, false)),
        )
    }

    fn handle_success(&self, text: &str, model_name: &str, use_search: bool) -> GeminiOutcome {
        let Ok(payload) = serde_json::from_str::<Value>(text) else {
            return GeminiOutcome {
                usage: None,
                result: Err(LlmError::gemini(
                    "Gemini returned non-JSON response",
                    Some(200),
                    false,
                )),
            };
        };
        let usage = payload.get("usageMetadata").filter(|u| u.is_object());
        let has_usage = usage.is_some();
        let u = |k: &str| py_int(usage.and_then(|m| m.get(k)));
        let input_tokens = u("promptTokenCount");
        let output_tokens = u("candidatesTokenCount") + u("thoughtsTokenCount");
        let total = u("totalTokenCount");
        let total_tokens = if total != 0 {
            total
        } else {
            input_tokens + output_tokens
        };
        let (queries, urls) = extract_grounding(&payload);
        let result = GeminiResult {
            text: extract_text(&payload),
            model_name: model_name.to_string(),
            input_tokens,
            output_tokens,
            total_tokens,
            search_calls: use_search as i64,
            web_search_queries: queries,
            grounding_urls: urls,
            has_usage,
        };
        let usage_out = has_usage.then(|| result.clone());
        if result.text.trim().is_empty() {
            return GeminiOutcome {
                usage: usage_out,
                result: Err(LlmError::gemini(
                    "Gemini returned an empty candidate",
                    Some(200),
                    false,
                )),
            };
        }
        GeminiOutcome {
            usage: usage_out,
            result: Ok(result),
        }
    }
}

pub struct HttpGemini {
    pub http: reqwest::Client,
}

#[async_trait]
impl GeminiApi for HttpGemini {
    async fn generate(&self, settings: &Settings, req: GeminiRequest<'_>) -> GeminiOutcome {
        GeminiClient::from_settings(settings, self.http.clone())
            .generate(req)
            .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn to_gemini_schema_matches_python_output() {
        let expected: Value =
            serde_json::from_str(include_str!("schemas/gemini_response_schema.expected.json"))
                .unwrap();
        assert_eq!(*MENU_OUTPUT_GEMINI_SCHEMA, expected);
        let schema = &*MENU_OUTPUT_GEMINI_SCHEMA;
        let dumped = schema.to_string();
        assert!(!dumped.contains("$ref") && !dumped.contains("$defs"));
        assert!(!dumped.contains("\"default\"") && !dumped.contains("\"maxLength\""));
        assert_eq!(schema["type"], "OBJECT");
        assert!(schema.get("title").is_none());
        let menu = &schema["properties"]["menus"]["items"];
        assert_eq!(menu["type"], "OBJECT");
        assert!(menu.get("title").is_none());
        assert_eq!(menu["properties"]["title"]["type"], "STRING");
        assert_eq!(
            menu["properties"]["youtube_url"],
            json!({"type": "STRING", "nullable": true})
        );
        // Phase 263: 가격 정보를 없앴다 — 모델에게 가격 칸을 요구하지 않는다(부족 재료는 이름·필요량·분류만)
        let missing = &menu["properties"]["missing_ingredients"]["items"];
        assert_eq!(
            missing["properties"]
                .as_object()
                .unwrap()
                .keys()
                .collect::<Vec<_>>(),
            ["name", "required_amount", "category"]
        );
        for gone in [
            "nearby_mart_options",
            "online_shopping_options",
            "estimated_missing_cost",
            "price_krw",
            "store_name",
        ] {
            assert!(!dumped.contains(gone), "{gone}");
            assert!(!OPENAI_RESPONSE_FORMAT.to_string().contains(gone), "{gone}");
        }
    }

    #[test]
    fn openai_body_shape() {
        let s = Settings::default();
        let body = HttpOpenAi::build_body(&s, "gpt-5.6-luna", "SYS", "USER");
        assert_eq!(body["max_completion_tokens"], 4000);
        assert_eq!(body["response_format"]["type"], "json_schema");
        assert_eq!(body["response_format"]["json_schema"]["strict"], true);
        assert_eq!(
            body["response_format"]["json_schema"]["name"],
            "MenuRecommendationAgentOutput"
        );
        assert_eq!(
            body["messages"][0],
            json!({"content": "SYS", "role": "system"})
        );
    }

    #[test]
    fn error_classification() {
        let e = openai_status_error(429, r#"{"error":{"message":"quota"}}"#);
        assert_eq!(e.message, "Error code: 429 - quota");
        assert!(e.is_quota_error());
        assert!(openai_status_error(401, "{}").is_auth_error());
        assert!(!LlmError::gemini("Gemini HTTP 500", Some(500), false).is_quota_error());
        assert!(
            LlmError::new(
                "RuntimeError",
                "RateLimitError: Error code: 429 - insufficient_quota"
            )
            .is_quota_error()
        );
    }

    #[test]
    fn strip_fence() {
        assert_eq!(strip_code_fence("```json\n{\"a\":1}\n```"), "{\"a\":1}");
        assert_eq!(strip_code_fence(" {} "), "{}");
    }
}
