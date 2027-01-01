//! Phase 137: 생성 요청 중복 방지 키 (`Idempotency-Key` 머리글).
//!
//! 서버는 저장했는데 응답만 늦게 와 앱이 시간 초과로 다시 보내면 품목·묶음·장보기·장소가 두 번 만들어졌다.
//! 아래 생성 경로(`IDEMPOTENT_ROUTES`)에 `Idempotency-Key` 머리글이 오면:
//!
//! - 키 범위는 (사용자, `POST` + 경로 틀, 키). 키는 `[A-Za-z0-9_-]` 1~128자, 그 밖은 `422`.
//! - 처음 요청: `completed_at` 이 비어 있는 행을 먼저 넣고 핸들러를 실행한다. 성공(2xx)이면 상태·
//!   `Content-Type`·본문을 저장하고, 실패(2xx 아님)면 행을 지워 고친 요청을 같은 키로 다시 보낼 수 있게 한다.
//! - 처음 요청이 아직 처리 중일 때 같은 키: `409 IDEMPOTENCY_IN_PROGRESS`.
//! - 같은 키에 다른 요청(실제 경로·쿼리·본문의 SHA-256 이 다름): `422 IDEMPOTENCY_KEY_REUSED`.
//! - 끝난 요청을 같은 키로 다시: 저장한 상태·본문·`Content-Type` 그대로 + `Idempotent-Replayed: true`.
//! - 머리글이 없거나 인증 토큰이 없거나 잘못됐으면 지금과 똑같이 동작한다(핸들러가 `401`을 낸다).
//!
//! 트랜잭션: 핸들러는 자기 트랜잭션을 커밋하고, 응답 저장은 핸들러가 끝난 뒤 별도 문장으로 한다. 커밋과
//! 저장 사이에 프로세스가 죽으면 행이 처리 중으로 남고, `PENDING_STALE_SECONDS` 뒤 다시 시도하면 다시
//! 실행된다(작은 틈, 받아들임). 연결이 끊겨 요청이 취소돼도 핸들러·응답 저장은 별도 작업에서 끝까지 돈다.
//! 저장 본문은 `MAX_STORED_RESPONSE_BYTES`(256KB)까지이고, 넘으면 저장하지 않고 행을 지운다.
//! 보존 기간(`IDEMPOTENCY_KEY_RETENTION_HOURS`, 기본 24시간)이 지난 행은 주기 정리 작업이 500행씩 지운다.

use std::panic::AssertUnwindSafe;

use axum::body::{Body, to_bytes};
use axum::extract::{MatchedPath, OriginalUri, Request, State};
use axum::http::{HeaderValue, Method, StatusCode, header};
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use chrono::{DateTime, Duration, Utc};
use futures::FutureExt;
use sha2::{Digest, Sha256};

use crate::db::Db;
use crate::error::{AppError, AppResult, REQUEST_ID, current_request_id};
use crate::params;
use crate::security::decode_access_token;
use crate::state::AppState;
use crate::time::utc_now;
use tracing::Instrument;

/// 요청 머리글 이름.
pub const IDEMPOTENCY_KEY_HEADER: &str = "idempotency-key";
/// 저장한 응답을 다시 돌려줄 때 붙이는 머리글.
pub const IDEMPOTENT_REPLAYED_HEADER: &str = "idempotent-replayed";

/// 중복 방지 키를 받는 `POST` 경로 틀 (`API_V1_PREFIX` 뺀 값).
pub const IDEMPOTENT_ROUTES: &[&str] = &[
    "/households/{household_id}/items",
    "/households/{household_id}/items/{item_id}/lots",
    "/households/{household_id}/items/{item_id}/lots/{lot_id}/open",
    // Phase 154: 되돌리기 (응답이 사라져 다시 보내도 같은 결과)
    "/households/{household_id}/items/{item_id}/restore",
    // Phase 226: 소비 (응답이 사라져 다시 보내도 `amount` 가 한 번만 빠진다)
    "/households/{household_id}/items/{item_id}/consume",
    "/households/{household_id}/items/{item_id}/lots/{lot_id}/consume",
    "/households/{household_id}/shopping-items",
    "/households/{household_id}/locations",
    // Phase 145: `요리했어요` 기록 (같은 날 같은 메뉴는 서버도 한 번만 넣는다)
    "/households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/cooked",
    // Phase 270: 메뉴 하나 바꾸기·후보에서 직접 고르기 (응답이 사라져 다시 보내도 한 번만 바꾸고 한 번만 만든다)
    "/households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/replace",
    "/households/{household_id}/menu-recommendations/from-catalog",
];

/// 저장하는 응답 본문 상한 (넘으면 저장하지 않고 행을 지움).
pub const MAX_STORED_RESPONSE_BYTES: usize = 256 * 1024;
/// 요청 본문을 읽는 상한 (axum 기본 본문 상한과 같은 2MB).
pub const MAX_REQUEST_BODY_BYTES: usize = 2 * 1024 * 1024;
/// 처리 중(`completed_at` 없음)으로 이 시간(초) 넘게 남은 행은 비정상 종료로 보고 다시 실행을 허용한다.
pub const PENDING_STALE_SECONDS: i64 = 300;
/// 정리 작업이 한 번에 지우는 행 수.
pub const IDEMPOTENCY_CLEANUP_BATCH: i64 = 500;

const KEY_PATTERN_MSG: &str = "String should match pattern '^[A-Za-z0-9_-]{1,128}$'";

fn valid_key(key: &str) -> bool {
    (1..=128).contains(&key.len())
        && key
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

fn key_error() -> AppError {
    AppError::validation_typed(
        &["header", "Idempotency-Key"],
        "string_pattern_mismatch",
        KEY_PATTERN_MSG,
    )
}

/// `Authorization: Bearer` 액세스 토큰의 사용자 id (없거나 잘못되면 `None` → 핸들러가 `401`).
fn bearer_user_id(req: &Request, state: &AppState) -> Option<i64> {
    let raw = req.headers().get(header::AUTHORIZATION)?.to_str().ok()?;
    let (scheme, token) = raw.trim().split_once(' ')?;
    if !scheme.eq_ignore_ascii_case("bearer") {
        return None;
    }
    decode_access_token(&state.settings, token.trim()).ok()
}

/// 실제 경로·쿼리와 본문을 묶은 SHA-256 (같은 키를 다른 가구·다른 본문에 쓰면 거절).
fn request_hash(path_and_query: &str, body: &[u8]) -> String {
    let mut h = Sha256::new();
    h.update(path_and_query.as_bytes());
    h.update(b"\n");
    h.update(body);
    hex::encode(h.finalize())
}

struct Stored {
    status_code: i64,
    content_type: Option<String>,
    body: String,
}

enum Claim {
    /// 새로 넣은 행 id — 핸들러를 실행한다.
    Proceed(i64),
    Replay(Stored),
    InProgress,
    Reused,
}

async fn try_claim(
    db: &Db,
    user_id: i64,
    scope: &str,
    key: &str,
    hash: &str,
    retention_hours: i64,
) -> AppResult<Option<Claim>> {
    let now = utc_now();
    let mut tx = db.begin().await?;
    let row = tx
        .fetch_optional(
            "SELECT id, request_hash, status_code, content_type, response_body, created_at, completed_at \
             FROM idempotency_keys WHERE user_id = $1 AND scope = $2 AND idempotency_key = $3",
            params![user_id, scope, key],
        )
        .await?;
    if let Some(row) = row {
        let id: i64 = row.get("id")?;
        let created_at: DateTime<Utc> = row.get("created_at")?;
        let completed_at: Option<DateTime<Utc>> = row.get("completed_at")?;
        let expired = retention_hours > 0 && created_at < now - Duration::hours(retention_hours);
        let abandoned =
            completed_at.is_none() && created_at < now - Duration::seconds(PENDING_STALE_SECONDS);
        if expired || abandoned {
            tx.execute("DELETE FROM idempotency_keys WHERE id = $1", params![id])
                .await?;
        } else {
            tx.commit().await?;
            let stored_hash: String = row.get("request_hash")?;
            if stored_hash != hash {
                return Ok(Some(Claim::Reused));
            }
            if completed_at.is_none() {
                return Ok(Some(Claim::InProgress));
            }
            return Ok(Some(Claim::Replay(Stored {
                status_code: row.get::<Option<i64>>("status_code")?.unwrap_or(200),
                content_type: row.get("content_type")?,
                body: row
                    .get::<Option<String>>("response_body")?
                    .unwrap_or_default(),
            })));
        }
    }
    match tx
        .insert_returning_id(
            "INSERT INTO idempotency_keys (user_id, scope, idempotency_key, request_hash, created_at) \
             VALUES ($1, $2, $3, $4, $5) RETURNING id",
            params![user_id, scope, key, hash, now],
        )
        .await
    {
        Ok(id) => {
            tx.commit().await?;
            Ok(Some(Claim::Proceed(id)))
        }
        // 같은 키가 동시에 들어와 다른 요청이 먼저 넣음 → 다시 조회
        Err(e) if e.is_unique_violation() => {
            tx.rollback().await?;
            Ok(None)
        }
        Err(e) => Err(e),
    }
}

async fn claim(
    db: &Db,
    user_id: i64,
    scope: &str,
    key: &str,
    hash: &str,
    retention_hours: i64,
) -> AppResult<Claim> {
    for _ in 0..3 {
        if let Some(c) = try_claim(db, user_id, scope, key, hash, retention_hours).await? {
            return Ok(c);
        }
    }
    Ok(Claim::InProgress)
}

async fn delete_row(db: &Db, id: i64) {
    let res: AppResult<()> = async {
        let mut tx = db.begin().await?;
        tx.execute("DELETE FROM idempotency_keys WHERE id = $1", params![id])
            .await?;
        tx.commit().await
    }
    .await;
    if let Err(e) = res {
        tracing::warn!("Idempotency key row {id} delete failed: {e}");
    }
}

async fn store_row(db: &Db, id: i64, status: u16, content_type: Option<&str>, body: &str) {
    let res: AppResult<()> = async {
        let mut tx = db.begin().await?;
        tx.execute(
            "UPDATE idempotency_keys SET status_code = $1, content_type = $2, response_body = $3, \
             completed_at = $4 WHERE id = $5",
            params![i64::from(status), content_type, body, utc_now(), id],
        )
        .await?;
        tx.commit().await
    }
    .await;
    if let Err(e) = res {
        tracing::warn!("Idempotency key row {id} store failed: {e}");
        delete_row(db, id).await;
    }
}

/// 핸들러 응답을 모아 성공이면 저장, 아니면 행을 지운 뒤 같은 응답을 돌려준다.
async fn finish(db: &Db, id: i64, resp: Response) -> Response {
    let (parts, body) = resp.into_parts();
    let bytes = match to_bytes(body, usize::MAX).await {
        Ok(b) => b,
        Err(e) => {
            delete_row(db, id).await;
            return AppError::internal(format!("response body read failed: {e}"), "Exception")
                .into_response();
        }
    };
    let text = std::str::from_utf8(&bytes).ok();
    match text {
        Some(text) if parts.status.is_success() && bytes.len() <= MAX_STORED_RESPONSE_BYTES => {
            let ct = parts
                .headers
                .get(header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok());
            store_row(db, id, parts.status.as_u16(), ct, text).await;
        }
        _ => delete_row(db, id).await,
    }
    Response::from_parts(parts, Body::from(bytes))
}

fn replay(stored: Stored) -> Response {
    let status = u16::try_from(stored.status_code)
        .ok()
        .and_then(|s| StatusCode::from_u16(s).ok())
        .unwrap_or(StatusCode::OK);
    let mut resp = (status, stored.body).into_response();
    let headers = resp.headers_mut();
    match stored
        .content_type
        .as_deref()
        .and_then(|ct| HeaderValue::from_str(ct).ok())
    {
        Some(ct) => headers.insert(header::CONTENT_TYPE, ct),
        None => headers.remove(header::CONTENT_TYPE),
    };
    headers.insert(IDEMPOTENT_REPLAYED_HEADER, HeaderValue::from_static("true"));
    resp
}

/// `from_fn_with_state` 미들웨어. API 라우터 전체에 걸지만 `IDEMPOTENT_ROUTES` 의 `POST` 만 처리한다
/// (`Router::layer` 는 경로가 정해진 뒤 돌아 `MatchedPath` 를 볼 수 있다).
pub async fn idempotency_middleware(
    State(state): State<AppState>,
    req: Request,
    next: Next,
) -> Response {
    if req.method() != Method::POST || !req.headers().contains_key(IDEMPOTENCY_KEY_HEADER) {
        return next.run(req).await;
    }
    let prefix = state.settings.api_v1_prefix.trim_end_matches('/');
    let Some(route) = req.extensions().get::<MatchedPath>().map(|m| {
        let p = m.as_str();
        p.strip_prefix(prefix).unwrap_or(p).to_string()
    }) else {
        return next.run(req).await;
    };
    if !IDEMPOTENT_ROUTES.contains(&route.as_str()) {
        return next.run(req).await;
    }
    let Some(user_id) = bearer_user_id(&req, &state) else {
        return next.run(req).await;
    };
    let key = match req
        .headers()
        .get(IDEMPOTENCY_KEY_HEADER)
        .and_then(|v| v.to_str().ok())
        .map(str::to_string)
    {
        Some(k) if valid_key(&k) => k,
        _ => return key_error().into_response(),
    };
    let scope = format!("POST {route}");
    let (parts, body) = req.into_parts();
    let bytes = match to_bytes(body, MAX_REQUEST_BODY_BYTES).await {
        Ok(b) => b,
        Err(_) => {
            return AppError::validation_typed(
                &["body"],
                "json_invalid",
                "Failed to buffer the request body: length limit exceeded",
            )
            .into_response();
        }
    };
    // 중첩 라우터 안에서는 접두사가 빠진 URI 가 보이므로 원래 URI 로 계산한다.
    let uri = parts
        .extensions
        .get::<OriginalUri>()
        .map(|o| &o.0)
        .unwrap_or(&parts.uri);
    let path_and_query = uri.path_and_query().map(|p| p.as_str()).unwrap_or("");
    let hash = request_hash(path_and_query, &bytes);
    let retention_hours = state.settings.idempotency_key_retention_hours;
    let row_id = match claim(&state.db, user_id, &scope, &key, &hash, retention_hours).await {
        Ok(Claim::Proceed(id)) => id,
        Ok(Claim::Replay(stored)) => return replay(stored),
        Ok(Claim::InProgress) => {
            return AppError::new(
                "IDEMPOTENCY_IN_PROGRESS",
                "같은 요청을 아직 처리하고 있어요. 잠시 후 다시 확인해 주세요.",
                409,
            )
            .into_response();
        }
        Ok(Claim::Reused) => {
            return AppError::new(
                "IDEMPOTENCY_KEY_REUSED",
                "같은 중복 방지 키로 다른 요청을 보냈어요. 새 요청에는 새 키를 써 주세요.",
                422,
            )
            .into_response();
        }
        Err(e) => return e.into_response(),
    };

    // 연결이 끊겨 이 요청이 취소돼도 핸들러와 응답 저장은 끝까지 돌도록 별도 작업에서 실행한다.
    let req = Request::from_parts(parts, Body::from(bytes));
    let db = state.db.clone();
    let job = async move {
        match AssertUnwindSafe(next.run(req)).catch_unwind().await {
            Ok(resp) => finish(&db, row_id, resp).await,
            Err(panic) => {
                delete_row(&db, row_id).await;
                std::panic::resume_unwind(panic)
            }
        }
    };
    // Phase 241: 따로 띄운 작업도 요청 구간(`req`) 안에서 돌려, 요청이 끊긴 뒤 남는 로그 줄에도 요청 id가 붙게 한다.
    let span = tracing::Span::current();
    let handle = match current_request_id() {
        Some(id) => tokio::spawn(REQUEST_ID.scope(id, job).instrument(span)),
        None => tokio::spawn(job.instrument(span)),
    };
    match handle.await {
        Ok(resp) => resp,
        Err(e) if e.is_panic() => std::panic::resume_unwind(e.into_panic()),
        Err(e) => {
            delete_row(&state.db, row_id).await;
            AppError::internal(format!("idempotent request task failed: {e}"), "JoinError")
                .into_response()
        }
    }
}

/// 보존 기간(시간)이 지난 중복 방지 키를 500행씩 지운다 (0 이하면 아무것도 하지 않음).
pub async fn cleanup_expired_idempotency_keys(db: &Db, retention_hours: i64) -> AppResult<u64> {
    if retention_hours <= 0 {
        return Ok(0);
    }
    let cutoff = utc_now() - Duration::hours(retention_hours);
    let mut total: u64 = 0;
    loop {
        let mut tx = db.begin().await?;
        // Phase 241: 묶음 삭제는 연결의 문장 실행 상한에서 뺀다.
        tx.disable_statement_timeout().await?;
        let n = tx
            .execute(
                "DELETE FROM idempotency_keys WHERE id IN \
                 (SELECT id FROM idempotency_keys WHERE created_at < $1 ORDER BY id LIMIT $2)",
                params![cutoff, IDEMPOTENCY_CLEANUP_BATCH],
            )
            .await?;
        tx.commit().await?;
        total += n;
        if n < IDEMPOTENCY_CLEANUP_BATCH as u64 {
            return Ok(total);
        }
        tokio::task::yield_now().await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn key_rules() {
        assert!(valid_key("a"));
        assert!(valid_key("550e8400-e29b-41d4-a716-446655440000"));
        assert!(valid_key("A_b-9"));
        assert!(valid_key(&"x".repeat(128)));
        assert!(!valid_key(""));
        assert!(!valid_key(&"x".repeat(129)));
        assert!(!valid_key("has space"));
        assert!(!valid_key("키"));
        assert!(!valid_key("a.b"));
    }

    #[test]
    fn hash_covers_path_and_body() {
        let a = request_hash("/api/v1/households/1/items", b"{}");
        assert_eq!(a.len(), 64);
        assert_ne!(a, request_hash("/api/v1/households/2/items", b"{}"));
        assert_ne!(a, request_hash("/api/v1/households/1/items", b"{ }"));
    }
}
