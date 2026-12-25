//! 공통 에러 응답 (FastAPI `app/core/errors.py` 대응).
//!
//! - 업무 에러: `{"error": {"code", "message", "details", "request_id"}}` + `X-Request-ID`
//! - 요청 검증 에러(422): FastAPI 기본 형식 `{"detail": [{"type","loc","msg"}]}`
//! - 처리되지 않은 에러(500): `INTERNAL_SERVER_ERROR`

use axum::http::{HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use serde_json::{Map, Value, json};

tokio::task_local! {
    /// 요청 단위 Request-ID (request_id 미들웨어가 설정).
    pub static REQUEST_ID: String;
}

/// Phase 241: DB 대기 상한에 걸린 요청의 오류 코드·문구 (`503`).
pub const DB_BUSY_CODE: &str = "DB_BUSY";
pub const DB_BUSY_MESSAGE: &str = "서버가 잠시 바빠요. 잠시 후 다시 시도해 주세요.";

/// Phase 241: PostgreSQL `query_canceled`(57014, 문장 실행 상한)·`lock_not_available`(55P03, 잠금 대기 상한).
pub fn is_db_wait_limit_sqlstate(code: &str) -> bool {
    matches!(code, "57014" | "55P03")
}

pub fn current_request_id() -> Option<String> {
    REQUEST_ID.try_with(|id| id.clone()).ok()
}

#[derive(Debug, Clone)]
pub enum ErrorKind {
    /// 업무 에러 (`AppError`)
    App,
    /// 요청 검증 에러 (422, `detail` 배열)
    Validation(Vec<Value>),
    /// 예상치 못한 내부 에러 (500)
    Internal { error_type: String },
}

#[derive(Debug, Clone)]
pub struct AppError {
    pub code: String,
    pub message: String,
    pub status: StatusCode,
    pub details: Map<String, Value>,
    pub kind: ErrorKind,
    /// 내부 원인 메시지 (로그/디버깅용, 응답에는 노출하지 않음)
    pub internal_message: Option<String>,
}

pub type AppResult<T> = Result<T, AppError>;

impl AppError {
    /// `AppError(code, message, status_code)` 와 동일.
    pub fn new(code: impl Into<String>, message: impl Into<String>, status: u16) -> Self {
        AppError {
            code: code.into(),
            message: message.into(),
            status: StatusCode::from_u16(status).unwrap_or(StatusCode::BAD_REQUEST),
            details: Map::new(),
            kind: ErrorKind::App,
            internal_message: None,
        }
    }

    pub fn with_details(mut self, details: Value) -> Self {
        if let Value::Object(map) = details {
            self.details = map;
        }
        self
    }

    pub fn with_detail(mut self, key: &str, value: impl Into<Value>) -> Self {
        self.details.insert(key.to_string(), value.into());
        self
    }

    /// FastAPI 요청 검증 에러(422) 한 건. `loc` 예: `["body", "name"]`, `["query", "limit"]`.
    pub fn validation(loc: &[&str], msg: impl Into<String>) -> Self {
        Self::validation_typed(loc, "value_error", msg)
    }

    pub fn validation_typed(loc: &[&str], err_type: &str, msg: impl Into<String>) -> Self {
        let loc: Vec<Value> = loc
            .iter()
            .map(|s| match s.parse::<i64>() {
                Ok(n) => Value::from(n),
                Err(_) => Value::from(*s),
            })
            .collect();
        Self::validation_many(vec![
            json!({"type": err_type, "loc": loc, "msg": msg.into()}),
        ])
    }

    pub fn validation_many(detail: Vec<Value>) -> Self {
        AppError {
            code: "VALIDATION_ERROR".into(),
            message: "요청 값이 올바르지 않습니다.".into(),
            status: StatusCode::UNPROCESSABLE_ENTITY,
            details: Map::new(),
            kind: ErrorKind::Validation(detail),
            internal_message: None,
        }
    }

    /// DB 유니크 제약 위반 여부 (SQLite / PostgreSQL).
    pub fn is_unique_violation(&self) -> bool {
        self.internal_message.as_deref().is_some_and(|m| {
            m.contains("UNIQUE constraint failed")
                || m.contains("duplicate key value")
                || m.contains("23505")
        })
    }

    pub fn internal(err: impl std::fmt::Display, error_type: &str) -> Self {
        tracing::error!(request_id = ?current_request_id(), "Unhandled error: {err}");
        Self::internal_unlogged(err, error_type)
    }

    /// `internal`과 같은 500 오류를 만들되 로그는 남기지 않는다(호출한 쪽이 수준을 정함).
    fn internal_unlogged(err: impl std::fmt::Display, error_type: &str) -> Self {
        AppError {
            code: "INTERNAL_SERVER_ERROR".into(),
            message: "서버 내부 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.".into(),
            status: StatusCode::INTERNAL_SERVER_ERROR,
            details: Map::new(),
            kind: ErrorKind::Internal {
                error_type: error_type.to_string(),
            },
            internal_message: Some(err.to_string()),
        }
    }

    /// Phase 241: DB 대기 상한(문장 실행·잠금 대기)에 걸렸을 때의 `503 DB_BUSY`.
    pub fn db_busy(err: impl std::fmt::Display) -> Self {
        let mut e = AppError::new(DB_BUSY_CODE, DB_BUSY_MESSAGE, 503);
        e.internal_message = Some(err.to_string());
        e
    }

    // 자주 쓰는 업무 에러 헬퍼
    pub fn not_found(code: &str, message: &str) -> Self {
        Self::new(code, message, 404)
    }
    pub fn forbidden(message: &str) -> Self {
        Self::new("FORBIDDEN", message, 403)
    }
    pub fn unauthorized(code: &str, message: &str) -> Self {
        Self::new(code, message, 401)
    }
}

impl std::fmt::Display for AppError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(
            f,
            "{} ({}): {}",
            self.code,
            self.status.as_u16(),
            self.message
        )
    }
}

impl std::error::Error for AppError {}

impl From<sqlx::Error> for AppError {
    fn from(e: sqlx::Error) -> Self {
        // Phase 119: 중복 키 충돌은 호출한 쪽이 `is_unique_violation`으로 처리하는 경우가 있어 ERROR가
        // 아니라 한 단계 낮춘다. Phase 123: 처리하지 않고 500이 되는 경우도 원인을 알 수 있게 warn으로
        // 남긴다(제약 이름만, 값 없음). 응답은 지금처럼 500(`DatabaseError`).
        if let sqlx::Error::Database(db) = &e
            && db.is_unique_violation()
        {
            tracing::warn!(request_id = ?current_request_id(), "Unique violation: {e}");
            return AppError::internal_unlogged(e, "DatabaseError");
        }
        // Phase 241: 문장 실행 상한(57014)·잠금 대기 상한(55P03)에 걸린 것은 서버 오류가 아니라 잠시 바쁜 상태다.
        // 500 대신 `503 DB_BUSY` 로 답해 앱이 다시 시도하게 한다 (원문은 로그에만).
        if let sqlx::Error::Database(db) = &e
            && let Some(code) = db.code()
            && is_db_wait_limit_sqlstate(&code)
        {
            tracing::warn!(request_id = ?current_request_id(), "DB wait limit hit ({code}): {e}");
            return AppError::db_busy(e);
        }
        AppError::internal(e, "DatabaseError")
    }
}

impl From<serde_json::Error> for AppError {
    fn from(e: serde_json::Error) -> Self {
        AppError::internal(e, "JSONDecodeError")
    }
}

impl From<std::io::Error> for AppError {
    fn from(e: std::io::Error) -> Self {
        AppError::internal(e, "OSError")
    }
}

impl From<anyhow::Error> for AppError {
    fn from(e: anyhow::Error) -> Self {
        AppError::internal(e, "Exception")
    }
}

impl IntoResponse for AppError {
    fn into_response(self) -> Response {
        let request_id = current_request_id();
        let body = match &self.kind {
            ErrorKind::Validation(detail) => json!({ "detail": detail }),
            ErrorKind::App => {
                let mut payload = json!({
                    "code": self.code,
                    "message": self.message,
                    "details": Value::Object(self.details.clone()),
                });
                if let Some(id) = &request_id {
                    payload["request_id"] = Value::from(id.clone());
                }
                json!({ "error": payload })
            }
            ErrorKind::Internal { error_type } => {
                let mut payload = json!({
                    "code": self.code,
                    "message": self.message,
                    "details": {"error_type": error_type},
                });
                if let Some(id) = &request_id {
                    payload["request_id"] = Value::from(id.clone());
                }
                json!({ "error": payload })
            }
        };
        let mut resp = (self.status, axum::Json(body)).into_response();
        if let Some(id) = request_id
            && let Ok(v) = HeaderValue::from_str(&id)
        {
            resp.headers_mut().insert("X-Request-ID", v);
        }
        resp
    }
}
