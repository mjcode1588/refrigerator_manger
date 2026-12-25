//! Phase 26: Python AI 워커 위임 클라이언트 (`deepagents` 파이프라인).
//!
//! 계약 (단일 기준: `docs/03-features/05-ai-menu-recommendation.md` 2.6절):
//! `POST {PY_AI_WORKER_URL}/internal/v1/menu-agent/deepagents`, 헤더 `X-Worker-Token`.
//! - 200: `{"output", "synthesis_model", "usage": [...], "notices": [...], "route"?, "trace"?}`
//!   (Phase 242 `trace`: 워커 실행 요약 — 수치·코드만, 선택. 검사를 통과한 것만 운영자용 요약에 싣는다)
//!   (Phase 148 `route`: 워커 결정 노드가 고른 실행 등급, 선택 — 없거나 형식이 틀리면 무시)
//! - 오류: `{"error": {"code", "message", "details"}}` + HTTP 상태, 소비된 사용량은 `error.details.usage`.
//!
//! 워커는 무상태이며 Rust 서버가 쿼터 예약·사용량 기록·결과 검증을 담당한다.

use async_trait::async_trait;
use serde_json::{Map, Value, json};

use crate::ai::schema::{AgentOutput, truncate_chars};
use crate::config::Settings;

pub const WORKER_DEEPAGENTS_PATH: &str = "/internal/v1/menu-agent/deepagents";
pub const WORKER_TOKEN_HEADER: &str = "X-Worker-Token";
/// Phase 119: 워커 호출에 싣는 요청 id 헤더.
pub const REQUEST_ID_HEADER: &str = "X-Request-ID";
/// Phase 112: 워커 응답 본문 최대 크기(1 MB). 넘으면 끝까지 읽지 않고 잘못된 응답으로 본다.
pub const WORKER_MAX_BODY_BYTES: usize = 1024 * 1024;
/// Phase 112: 워커 결과에서 받아들이는 메뉴 수 상한.
pub const WORKER_MAX_MENUS: usize = 5;
/// Phase 112: 메뉴 안 재료·양념·가격 선택지 목록 하나의 상한.
pub const WORKER_MAX_LIST_ITEMS: usize = 20;

/// Phase 112: 워커 결과(`AgentOutput::from_value` 뒤)의 메뉴 5개·목록마다 20개로 자른다.
pub fn cap_worker_output(output: &mut AgentOutput) {
    output.menus.truncate(WORKER_MAX_MENUS);
    for menu in &mut output.menus {
        menu.available_ingredients.truncate(WORKER_MAX_LIST_ITEMS);
        menu.missing_ingredients.truncate(WORKER_MAX_LIST_ITEMS);
        menu.used_expiring_items.truncate(WORKER_MAX_LIST_ITEMS);
        menu.used_selected_items.truncate(WORKER_MAX_LIST_ITEMS);
        menu.pantry_seasonings.truncate(WORKER_MAX_LIST_ITEMS);
        for miss in &mut menu.missing_ingredients {
            miss.nearby_mart_options.truncate(WORKER_MAX_LIST_ITEMS);
            miss.online_shopping_options.truncate(WORKER_MAX_LIST_ITEMS);
        }
    }
}

/// Phase 112: 본문을 `limit` 바이트까지만 읽는다. 넘으면 `Ok(None)`.
pub async fn read_body_limited(
    mut resp: reqwest::Response,
    limit: usize,
) -> Result<Option<String>, reqwest::Error> {
    if resp.content_length().is_some_and(|n| n > limit as u64) {
        return Ok(None);
    }
    let mut buf: Vec<u8> = Vec::new();
    while let Some(chunk) = resp.chunk().await? {
        if buf.len() + chunk.len() > limit {
            return Ok(None);
        }
        buf.extend_from_slice(&chunk);
    }
    Ok(Some(String::from_utf8_lossy(&buf).into_owned()))
}

/// Phase 148: 워커 응답 `route` 의 허용 값 (`legacy/fastapi-server/app/services/menu_graph.py`).
pub const ROUTE_TIERS: [&str; 3] = ["lite", "standard", "deep"];
pub const ROUTE_DECIDED_BY: [&str; 2] = ["rules", "model"];
pub const ROUTE_PRICE_LOOKUP: [&str; 3] = ["done", "skipped", "none"];
/// Phase 148: `route.reason` 최대 글자 수.
pub const ROUTE_REASON_MAX_CHARS: usize = 80;

/// Phase 148: 워커 응답 `route` 를 정리한다. `tier` 가 허용 값이 아니면 버리고(`None`, 결과는 그대로 받음),
/// 나머지 필드는 허용 값만 남긴다(`decided_by` 기본 `rules`, `price_lookup` 기본 `none`, `reason` 80자).
pub fn parse_route(v: Option<&Value>) -> Option<Value> {
    let o = v?.as_object()?;
    let pick = |key: &str, allowed: &[&str]| -> Option<String> {
        o.get(key)
            .and_then(Value::as_str)
            .map(|s| s.trim().to_lowercase())
            .filter(|s| allowed.contains(&s.as_str()))
    };
    let tier = pick("tier", &ROUTE_TIERS)?;
    let reason: String = o
        .get("reason")
        .and_then(Value::as_str)
        .map(|s| s.chars().filter(|c| !c.is_control()).collect::<String>())
        .map(|s| truncate_chars(s.trim(), ROUTE_REASON_MAX_CHARS))
        .unwrap_or_default();
    let mut out = json!({
        "tier": tier,
        "reason": reason,
        "decided_by": pick("decided_by", &ROUTE_DECIDED_BY).unwrap_or_else(|| "rules".into()),
        "price_lookup": pick("price_lookup", &ROUTE_PRICE_LOOKUP).unwrap_or_else(|| "none".into()),
    });
    if let Some(from) = pick("escalated_from", &ROUTE_TIERS) {
        out["escalated_from"] = Value::String(from);
    }
    Some(out)
}

/// 워커가 보고한 LLM 호출 1건의 사용량 (`usage[]` / `error.details.usage[]`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WorkerUsage {
    pub provider: String,
    pub model_name: String,
    pub task_role: String,
    pub input_tokens: i64,
    pub output_tokens: i64,
    pub total_tokens: i64,
    pub search_calls: i64,
}

/// 200 응답. `output` 은 Rust 쪽에서 `AgentOutput::from_value` 로 검증한다.
#[derive(Debug, Clone)]
pub struct WorkerSuccess {
    pub output: Value,
    pub synthesis_model: String,
    pub usage: Vec<WorkerUsage>,
    pub notices: Vec<String>,
    /// Phase 148: 정리한 `route` (`parse_route`). 옛 워커·형식 오류면 `None`.
    pub route: Option<Value>,
    /// Phase 242: 워커가 준 실행 요약 `trace`(Phase 241, 선택) 원본. 객체일 때만 담고, 저장 전에
    /// `crate::ai::trace::validate_worker_trace` 로 검사한다(수치·코드만 통과).
    pub trace: Option<Value>,
}

#[derive(Debug, Clone)]
pub enum WorkerError {
    /// 연결 실패 / 타임아웃 / 본문 수신 실패.
    Transport {
        message: String,
        timeout: bool,
        /// Phase 86: 요청을 보낸 뒤의 실패(연결 끊김·본문 수신 실패 등). 연결 자체가 실패하면 `false`.
        sent: bool,
    },
    /// 비 2xx 응답. `code` 는 `error.code` (본문이 에러 포맷이 아니면 None).
    Status {
        status: u16,
        code: Option<String>,
        message: String,
        details: Map<String, Value>,
        usage: Vec<WorkerUsage>,
    },
    /// 2xx 이지만 본문이 계약 형식이 아님.
    InvalidResponse {
        message: String,
        usage: Vec<WorkerUsage>,
    },
}

impl WorkerError {
    /// 실패 응답에 포함된(이미 소비된) 사용량.
    pub fn usage(&self) -> &[WorkerUsage] {
        match self {
            WorkerError::Transport { .. } => &[],
            WorkerError::Status { usage, .. } | WorkerError::InvalidResponse { usage, .. } => usage,
        }
    }

    /// Phase 86: 워커가 이미 LLM 토큰을 썼을 수 있는데 사용량을 받지 못한 실패
    /// (시간 초과, 요청을 보낸 뒤 연결이 끊김 — 워커 메모리 부족 종료 등, 사용량 없는 깨진 응답).
    /// 호출한 쪽이 예약 추정치로 기록한다. 연결 자체 실패는 호출이 없었으므로 제외.
    pub fn may_have_consumed(&self) -> bool {
        match self {
            WorkerError::Transport { timeout, sent, .. } => *timeout || *sent,
            WorkerError::InvalidResponse { usage, .. } => usage.is_empty(),
            WorkerError::Status { .. } => false,
        }
    }

    pub fn code(&self) -> Option<&str> {
        match self {
            WorkerError::Status { code, .. } => code.as_deref(),
            _ => None,
        }
    }
}

impl std::fmt::Display for WorkerError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            WorkerError::Transport {
                message, timeout, ..
            } => {
                if *timeout {
                    write!(f, "worker timeout: {message}")
                } else {
                    write!(f, "worker connection error: {message}")
                }
            }
            WorkerError::Status {
                status,
                code,
                message,
                ..
            } => write!(
                f,
                "worker HTTP {status} ({}): {message}",
                code.as_deref().unwrap_or("-")
            ),
            WorkerError::InvalidResponse { message, .. } => {
                write!(f, "worker invalid response: {message}")
            }
        }
    }
}

pub type WorkerResult = Result<WorkerSuccess, WorkerError>;

/// Python AI 워커 추상화 (테스트에서 가짜 워커 주입).
#[async_trait]
pub trait PyWorkerApi: Send + Sync {
    /// `body` = 계약의 요청 JSON.
    async fn run_deepagents(&self, settings: &Settings, body: &Value) -> WorkerResult;
}

fn int_field(o: &Map<String, Value>, key: &str) -> i64 {
    match o.get(key) {
        Some(Value::Number(n)) => n
            .as_i64()
            .or_else(|| n.as_f64().map(|f| f as i64))
            .unwrap_or(0),
        Some(Value::String(s)) => s.trim().parse().unwrap_or(0),
        _ => 0,
    }
}

fn str_field(o: &Map<String, Value>, key: &str) -> String {
    o.get(key)
        .and_then(Value::as_str)
        .map(|s| s.trim().to_string())
        .unwrap_or_default()
}

/// `usage` 배열을 관대하게 파싱한다 (객체가 아닌 항목은 무시).
pub fn parse_usage_list(v: Option<&Value>) -> Vec<WorkerUsage> {
    let Some(Value::Array(items)) = v else {
        return vec![];
    };
    items
        .iter()
        .filter_map(Value::as_object)
        .map(|o| WorkerUsage {
            provider: str_field(o, "provider"),
            model_name: str_field(o, "model_name"),
            task_role: str_field(o, "task_role"),
            input_tokens: int_field(o, "input_tokens"),
            output_tokens: int_field(o, "output_tokens"),
            total_tokens: int_field(o, "total_tokens"),
            search_calls: int_field(o, "search_calls"),
        })
        .collect()
}

/// 200 응답 본문 파싱.
pub fn parse_success_body(body: &str) -> WorkerResult {
    let v: Value = serde_json::from_str(body).map_err(|e| WorkerError::InvalidResponse {
        message: format!("invalid JSON: {e}"),
        usage: vec![],
    })?;
    let usage = parse_usage_list(v.get("usage"));
    let Some(obj) = v.as_object() else {
        return Err(WorkerError::InvalidResponse {
            message: "response body is not an object".into(),
            usage,
        });
    };
    let output = match obj.get("output") {
        Some(o @ Value::Object(_)) => o.clone(),
        _ => {
            return Err(WorkerError::InvalidResponse {
                message: "missing `output` object".into(),
                usage,
            });
        }
    };
    let notices = match obj.get("notices") {
        Some(Value::Array(a)) => a
            .iter()
            .filter_map(Value::as_str)
            .map(String::from)
            .collect(),
        _ => vec![],
    };
    Ok(WorkerSuccess {
        output,
        synthesis_model: str_field(obj, "synthesis_model"),
        usage,
        notices,
        route: parse_route(obj.get("route")),
        // Phase 242: 객체가 아니면 없는 것으로 본다(결과는 그대로 받는다)
        trace: obj.get("trace").filter(|t| t.is_object()).cloned(),
    })
}

/// 비 2xx 응답 본문 파싱 (`{"error": {"code","message","details"}}`).
pub fn parse_error_body(status: u16, body: &str) -> WorkerError {
    let parsed: Option<Value> = serde_json::from_str(body).ok();
    let err = parsed
        .as_ref()
        .and_then(|v| v.get("error"))
        .and_then(Value::as_object);
    match err {
        Some(e) => {
            let details = e
                .get("details")
                .and_then(Value::as_object)
                .cloned()
                .unwrap_or_default();
            WorkerError::Status {
                status,
                code: e
                    .get("code")
                    .and_then(Value::as_str)
                    .map(String::from)
                    .filter(|c| !c.is_empty()),
                message: str_field(e, "message"),
                usage: parse_usage_list(details.get("usage")),
                details,
            }
        }
        None => WorkerError::Status {
            status,
            code: None,
            message: crate::ai::schema::truncate_chars(body.trim(), 300),
            details: Map::new(),
            usage: vec![],
        },
    }
}

/// `{PY_AI_WORKER_URL}/internal/v1/menu-agent/deepagents`
pub fn deepagents_endpoint(base_url: &str) -> String {
    format!(
        "{}{WORKER_DEEPAGENTS_PATH}",
        base_url.trim().trim_end_matches('/')
    )
}

/// reqwest 기반 HTTP 구현.
pub struct HttpPyWorker {
    pub http: reqwest::Client,
}

#[async_trait]
impl PyWorkerApi for HttpPyWorker {
    async fn run_deepagents(&self, settings: &Settings, body: &Value) -> WorkerResult {
        let url = deepagents_endpoint(&settings.py_ai_worker_url);
        // Phase 66: fast 폴백 시간을 남기도록 보정한 제한 시간
        let timeout = settings.py_ai_worker_timeout();
        let transport = |e: reqwest::Error| WorkerError::Transport {
            timeout: e.is_timeout(),
            sent: !e.is_connect(),
            message: e.to_string(),
        };
        let req = self
            .http
            .post(&url)
            // Phase 86: 워커는 토큰 앞뒤 공백을 지우고 비교하므로 같은 값을 보낸다(.env 끝 공백·CR).
            .header(WORKER_TOKEN_HEADER, settings.py_ai_worker_token.trim())
            .timeout(timeout);
        // Phase 119: 워커 로그에서 같은 요청을 찾을 수 있게 요청 id를 넘긴다(AI 작업은 `REQUEST_ID` 범위 안).
        let req = match crate::error::current_request_id() {
            Some(id) if !id.is_empty() => req.header(REQUEST_ID_HEADER, id),
            _ => req,
        };
        let resp = req.json(body).send().await.map_err(transport)?;
        let status = resp.status().as_u16();
        let Some(text) = read_body_limited(resp, WORKER_MAX_BODY_BYTES)
            .await
            .map_err(transport)?
        else {
            // 사용량을 읽지 못했으므로 호출한 쪽이 예약 추정치로 기록한다(`may_have_consumed`).
            return Err(WorkerError::InvalidResponse {
                message: format!(
                    "response body exceeds {WORKER_MAX_BODY_BYTES} bytes (HTTP {status})"
                ),
                usage: vec![],
            });
        };
        if (200..300).contains(&status) {
            parse_success_body(&text)
        } else {
            Err(parse_error_body(status, &text))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn endpoint_joins_without_double_slash() {
        assert_eq!(
            deepagents_endpoint("http://ai-worker:8100/"),
            "http://ai-worker:8100/internal/v1/menu-agent/deepagents"
        );
        assert_eq!(
            deepagents_endpoint(" http://w:1 "),
            "http://w:1/internal/v1/menu-agent/deepagents"
        );
    }

    #[test]
    fn error_body_extracts_code_and_usage() {
        let body = json!({"error": {"code": "AI_TIMEOUT", "message": "느림", "details": {
            "stage": "deep_research",
            "usage": [{"provider": "openai_bulk", "model_name": "m", "task_role": "SUPERVISOR",
                       "input_tokens": 3, "output_tokens": 4, "total_tokens": 7, "search_calls": 0}]
        }}});
        let e = parse_error_body(504, &body.to_string());
        assert_eq!(e.code(), Some("AI_TIMEOUT"));
        assert_eq!(e.usage().len(), 1);
        assert_eq!(e.usage()[0].total_tokens, 7);
        let e = parse_error_body(502, "<html>bad gateway</html>");
        assert_eq!(e.code(), None);
        assert!(e.usage().is_empty());
    }

    #[test]
    fn success_body_requires_output_object() {
        assert!(matches!(
            parse_success_body("not json"),
            Err(WorkerError::InvalidResponse { .. })
        ));
        let e = parse_success_body(
            &json!({"usage": [{"provider": "openai_bulk", "total_tokens": 5}]}).to_string(),
        )
        .unwrap_err();
        assert_eq!(e.usage().len(), 1);
        let ok = parse_success_body(
            &json!({"output": {"menus": []}, "synthesis_model": "x", "usage": [], "notices": ["n"]})
                .to_string(),
        )
        .unwrap();
        assert_eq!(ok.synthesis_model, "x");
        assert_eq!(ok.notices, vec!["n".to_string()]);
        assert_eq!(ok.route, None);
    }

    #[test]
    fn success_body_route_is_sanitized_and_optional() {
        let ok = parse_success_body(
            &json!({"output": {"menus": []}, "usage": [], "route": {
                "tier": " Standard ", "reason": "레시피 검색 후 생성\n", "decided_by": "model",
                "escalated_from": "lite", "price_lookup": "done", "extra": 1
            }})
            .to_string(),
        )
        .unwrap();
        assert_eq!(
            ok.route,
            Some(
                json!({"tier": "standard", "reason": "레시피 검색 후 생성", "decided_by": "model",
                        "price_lookup": "done", "escalated_from": "lite"})
            )
        );
        // 모르는 등급·객체 아님 → 버리고 결과는 그대로
        for bad in [json!({"tier": "ultra"}), json!("deep"), Value::Null] {
            let ok =
                parse_success_body(&json!({"output": {"menus": []}, "route": bad}).to_string())
                    .unwrap();
            assert_eq!(ok.route, None);
        }
        let r = parse_route(Some(&json!({"tier": "deep", "decided_by": "x",
            "price_lookup": "maybe", "escalated_from": "x", "reason": "가".repeat(200)})))
        .unwrap();
        assert_eq!(r["decided_by"], "rules");
        assert_eq!(r["price_lookup"], "none");
        assert!(r.get("escalated_from").is_none());
        assert_eq!(
            r["reason"].as_str().unwrap().chars().count(),
            ROUTE_REASON_MAX_CHARS
        );
    }
}
