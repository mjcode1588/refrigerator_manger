//! `app/api/routers/feedback.py` 포팅 (기능 제안 · 개발 메모).
//!
//! - `POST   /feedback`               : 작성 (JWT, `diagnostic_report` 레이트리밋)
//! - `GET    /feedback`               : 목록 (X-Inbox-Key 운영자 전체 / JWT 본인 것만, `inbox` 레이트리밋)
//! - `PATCH  /feedback/{feedback_id}` : 상태 변경 (운영자 또는 작성자, `inbox` 레이트리밋)
//! - `DELETE /feedback/{feedback_id}` : 삭제 (JWT 작성자 본인만)

use axum::extract::State;
use axum::http::StatusCode;
use axum::routing::{get, patch};
use axum::{Json, Router};
use chrono::{DateTime, Utc};
use serde::Serialize;
use serde_json::Value;

use crate::auth::{CurrentUser, InboxPrincipal};
use crate::db::Row;
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiPath, ApiQuery};
use crate::params;
use crate::routes::diagnostics::limits::{LimitDiagnosticReport, LimitInbox};
use crate::routes::diagnostics::pyval::{self, Body};
use crate::services::diagnostics::{
    SubmissionKind, ensure_daily_submission_quota, sanitize_diagnostic_text,
};
use crate::state::AppState;
use crate::time::utc_now;

const FEEDBACK_CATEGORIES: &[&str] = &["FEATURE", "BUG", "UI"];
const FEEDBACK_STATUSES: &[&str] = &["OPEN", "IN_PROGRESS", "DONE"];

pub fn router() -> Router<AppState> {
    Router::new()
        .route(
            "/feedback",
            get(list_feature_requests).post(create_feature_request),
        )
        .route(
            "/feedback/{feedback_id}",
            patch(update_feature_request_status).delete(delete_feature_request),
        )
}

#[derive(Serialize)]
struct FeatureRequestResponse {
    id: i64,
    user_id: i64,
    user_nickname: String,
    category: String,
    title: String,
    content: String,
    status: String,
    app_version: Option<String>,
    #[serde(with = "crate::time::serde_dt")]
    created_at: DateTime<Utc>,
    #[serde(with = "crate::time::serde_dt")]
    updated_at: DateTime<Utc>,
}

impl FeatureRequestResponse {
    fn from_row(r: &Row) -> AppResult<Self> {
        Ok(FeatureRequestResponse {
            id: r.get("id")?,
            user_id: r.get("user_id")?,
            user_nickname: r.get("user_nickname")?,
            category: r.get("category")?,
            title: r.get("title")?,
            content: r.get("content")?,
            status: r.get("status")?,
            app_version: r.get("app_version")?,
            created_at: r.get("created_at")?,
            updated_at: r.get("updated_at")?,
        })
    }
}

const SELECT_WITH_NICKNAME: &str = "SELECT f.id, f.user_id, u.nickname AS user_nickname, f.category, f.title, \
     f.content, f.status, f.app_version, f.created_at, f.updated_at \
     FROM feature_requests f JOIN users u ON u.id = f.user_id";

struct FeatureRequestCreate {
    category: String,
    title: String,
    content: String,
    app_version: Option<String>,
}

impl FeatureRequestCreate {
    fn parse(body: &Value) -> AppResult<Self> {
        let mut b = Body::new(body)?;
        let category = b.with_default("category", "FEATURE".to_string(), |v| {
            pyval::literal(v, FEEDBACK_CATEGORIES)
        });
        // Phase 109: NFC·형식 문자 제거(pyval::string). 제목은 한 줄(제어 문자 거절), 본문은 줄바꿈·탭만 허용.
        // 앞뒤 공백은 뒤에서 마스킹이 지우므로 제어 문자 검사도 앞뒤 공백을 뺀 값으로 한다.
        let title = b.required("title", |v| {
            let s = pyval::string(v, str::to_string, 1, 120)?;
            crate::text::line_rule(s.trim())?;
            Ok(s)
        });
        let content = b.required("content", |v| {
            let s = pyval::string(v, str::to_string, 1, 4000)?;
            crate::text::multiline_rule(s.trim())?;
            Ok(s)
        });
        // 앱 버전은 앱이 채우는 값이라 거절하지 않고 제어 문자를 지운다
        let app_version = b.optional("app_version", |v| {
            pyval::string(v, |s| crate::text::strip_controls(s, false), 0, 64)
        });
        match (category, title, content, app_version) {
            (Some(category), Some(title), Some(content), Some(app_version)) => {
                b.finish()?;
                Ok(FeatureRequestCreate {
                    category,
                    title,
                    content,
                    app_version,
                })
            }
            _ => Err(b
                .finish()
                .err()
                .unwrap_or_else(|| AppError::validation(&["body"], "invalid feedback"))),
        }
    }
}

fn parse_status_update(body: &Value) -> AppResult<String> {
    let mut b = Body::new(body)?;
    let status = b.required("status", |v| pyval::literal(v, FEEDBACK_STATUSES));
    match status {
        Some(s) => {
            b.finish()?;
            Ok(s)
        }
        None => Err(b
            .finish()
            .err()
            .unwrap_or_else(|| AppError::validation(&["body", "status"], "invalid status"))),
    }
}

async fn create_feature_request(
    _limit: LimitDiagnosticReport,
    State(state): State<AppState>,
    CurrentUser(user): CurrentUser,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<(StatusCode, Json<FeatureRequestResponse>)> {
    let payload = FeatureRequestCreate::parse(&body)?;
    let title = sanitize_diagnostic_text(&payload.title, 120);
    let content = sanitize_diagnostic_text(&payload.content, 4000);
    if title.is_empty() || content.is_empty() {
        return Err(AppError::new(
            "INVALID_FEEDBACK",
            "제목과 내용을 모두 입력해 주세요.",
            400,
        ));
    }
    // Phase 109: 공백 제거 먼저 — 공백뿐인 값은 NULL
    let app_version = payload
        .app_version
        .map(|s| pyval::truncate_chars(s.trim(), 64))
        .filter(|s| !s.is_empty());
    let now = utc_now();

    let mut tx = state.db.begin().await?;
    ensure_daily_submission_quota(&mut tx, SubmissionKind::FeatureRequest, user.id).await?;
    let id = tx
        .insert_returning_id(
            "INSERT INTO feature_requests (user_id, category, title, content, status, app_version, created_at, updated_at) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING id",
            params![
                user.id,
                &payload.category,
                &title,
                &content,
                "OPEN",
                &app_version,
                now,
                now
            ],
        )
        .await?;
    tx.commit().await?;

    Ok((
        StatusCode::CREATED,
        Json(FeatureRequestResponse {
            id,
            user_id: user.id,
            user_nickname: user.nickname,
            category: payload.category,
            title,
            content,
            status: "OPEN".into(),
            app_version,
            created_at: now,
            updated_at: now,
        }),
    ))
}

async fn list_feature_requests(
    _limit: LimitInbox,
    State(state): State<AppState>,
    principal: InboxPrincipal,
    ApiQuery(query): ApiQuery<Vec<(String, String)>>,
) -> AppResult<Json<Vec<FeatureRequestResponse>>> {
    let mut errors = Vec::new();
    let status_filter = match pyval::query_value(&query, "status") {
        None => None,
        Some(s) if FEEDBACK_STATUSES.contains(&s) => Some(s.to_string()),
        Some(_) => {
            errors.push(serde_json::json!({
                "type": "literal_error",
                "loc": ["query", "status"],
                "msg": format!("Input should be {}", pyval::expected_list(FEEDBACK_STATUSES)),
            }));
            None
        }
    };
    let limit = match pyval::query_int(&query, "limit", 50, 1, 100) {
        Ok(l) => l,
        Err(e) => {
            if let crate::error::ErrorKind::Validation(d) = e.kind {
                errors.extend(d);
            }
            0
        }
    };
    if !errors.is_empty() {
        return Err(AppError::validation_many(errors));
    }

    let mut sql = format!("{SELECT_WITH_NICKNAME} WHERE 1 = 1");
    let mut params = params![];
    if !principal.is_operator() {
        let Some(user) = principal.user.as_ref() else {
            return Err(AppError::unauthorized(
                "UNAUTHORIZED",
                "인증 토큰이 필요합니다.",
            ));
        };
        params.push(user.id.into());
        sql.push_str(&format!(" AND f.user_id = ${}", params.len()));
    }
    if let Some(s) = status_filter {
        params.push(s.into());
        sql.push_str(&format!(" AND f.status = ${}", params.len()));
    }
    params.push(limit.into());
    sql.push_str(&format!(
        " ORDER BY f.created_at DESC, f.id DESC LIMIT ${}",
        params.len()
    ));

    let mut tx = state.db.begin().await?;
    let rows = tx.fetch_all(&sql, params).await?;
    tx.commit().await?;
    Ok(Json(
        rows.iter()
            .map(FeatureRequestResponse::from_row)
            .collect::<AppResult<Vec<_>>>()?,
    ))
}

fn not_found() -> AppError {
    AppError::new(
        "FEEDBACK_NOT_FOUND",
        "해당 기능 요청을 찾을 수 없습니다.",
        404,
    )
}

async fn update_feature_request_status(
    _limit: LimitInbox,
    State(state): State<AppState>,
    principal: InboxPrincipal,
    ApiPath(feedback_id): ApiPath<i64>,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<Json<FeatureRequestResponse>> {
    let new_status = parse_status_update(&body)?;
    let mut tx = state.db.begin().await?;
    let row = tx
        .fetch_optional(
            &format!("{SELECT_WITH_NICKNAME} WHERE f.id = $1"),
            params![feedback_id],
        )
        .await?
        .ok_or_else(not_found)?;
    let mut item = FeatureRequestResponse::from_row(&row)?;
    let is_owner = principal
        .user
        .as_ref()
        .is_some_and(|u| u.id == item.user_id);
    if !principal.is_operator() && !is_owner {
        return Err(AppError::new(
            "FORBIDDEN",
            "본인이 작성한 메모의 상태만 변경할 수 있습니다.",
            403,
        ));
    }
    // SQLAlchemy 는 값이 실제로 바뀐 경우에만 UPDATE(+ updated_at onupdate) 를 실행한다.
    if item.status != new_status {
        let now = utc_now();
        tx.execute(
            "UPDATE feature_requests SET status = $1, updated_at = $2 WHERE id = $3",
            params![&new_status, now, feedback_id],
        )
        .await?;
        item.status = new_status;
        item.updated_at = now;
    }
    tx.commit().await?;
    Ok(Json(item))
}

async fn delete_feature_request(
    State(state): State<AppState>,
    CurrentUser(user): CurrentUser,
    ApiPath(feedback_id): ApiPath<i64>,
) -> AppResult<StatusCode> {
    let mut tx = state.db.begin().await?;
    let row = tx
        .fetch_optional(
            "SELECT user_id FROM feature_requests WHERE id = $1",
            params![feedback_id],
        )
        .await?
        .ok_or_else(not_found)?;
    let owner: i64 = row.get("user_id")?;
    if owner != user.id {
        return Err(AppError::new(
            "FORBIDDEN",
            "본인이 작성한 메모만 삭제할 수 있습니다.",
            403,
        ));
    }
    tx.execute(
        "DELETE FROM feature_requests WHERE id = $1",
        params![feedback_id],
    )
    .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}
