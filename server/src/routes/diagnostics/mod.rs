//! `app/api/routers/diagnostics.py` 포팅.
//!
//! - `POST /diagnostics/reports` : 앱 진단 리포트 업로드 (JWT, `diagnostic_report` 레이트리밋)
//! - `GET  /diagnostics/reports` : 인박스 조회 (X-Inbox-Key 운영자 / JWT 본인 것만, `inbox` 레이트리밋)
//! - Phase 242: `GET /diagnostics/menu-recommendations/{id}/trace`·`…/traces` : 추천 실행 요약 (운영자만, `menu_trace`)

pub mod limits;
// Phase 242: 추천 실행 요약 운영자 조회
pub mod menu_trace;
pub mod pyval;

use axum::extract::State;
use axum::http::StatusCode;
use axum::routing::get;
use axum::{Json, Router};
use chrono::{DateTime, Utc};
use serde::Serialize;
use serde_json::Value;

use crate::auth::{CurrentUser, InboxPrincipal};
use crate::db::Row;
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiQuery};
use crate::params;
use crate::services::diagnostics::{
    SubmissionKind, cleanup_expired_diagnostic_reports, ensure_daily_submission_quota,
    sanitize_diagnostic_text,
};
use crate::state::AppState;
use crate::time::utc_now;

use self::limits::{LimitDiagnosticReport, LimitInbox};
use self::pyval::Body;

pub fn router() -> Router<AppState> {
    Router::new()
        .route(
            "/diagnostics/reports",
            get(list_diagnostic_reports).post(create_diagnostic_report),
        )
        // Phase 242: 추천 실행 요약(운영자 전용)
        .route(
            "/diagnostics/menu-recommendations/traces",
            get(menu_trace::list_menu_recommendation_traces),
        )
        .route(
            "/diagnostics/menu-recommendations/{recommendation_id}/trace",
            get(menu_trace::get_menu_recommendation_trace),
        )
}

struct DiagnosticReportCreate {
    app_version: String,
    device_model: Option<String>,
    android_version: Option<String>,
    event_count: i64,
    summary: Option<String>,
    payload_text: String,
}

impl DiagnosticReportCreate {
    fn parse(body: &Value) -> AppResult<Self> {
        let mut b = Body::new(body)?;
        // Phase 109: 진단 기록은 거절하지 않고 제어 문자를 지운다 (한 줄 필드는 전부, 요약·본문은 줄바꿈·탭 유지).
        let line = |s: &str| crate::text::strip_controls(s, false);
        let multi = |s: &str| crate::text::strip_controls(s, true);
        let app_version = b.required("app_version", |v| pyval::string(v, line, 1, 64));
        let device_model = b.optional("device_model", |v| pyval::string(v, line, 0, 100));
        let android_version = b.optional("android_version", |v| pyval::string(v, line, 0, 32));
        let event_count = b.with_default("event_count", 0, |v| {
            pyval::integer(v).and_then(|i| pyval::int_range(i, 0, 500))
        });
        let summary = b.optional("summary", |v| pyval::string(v, multi, 0, 300));
        let payload_text = b.required("payload_text", |v| pyval::string(v, multi, 1, 65_536));
        match (
            app_version,
            device_model,
            android_version,
            event_count,
            summary,
            payload_text,
        ) {
            (
                Some(app_version),
                Some(device_model),
                Some(android_version),
                Some(event_count),
                Some(summary),
                Some(payload_text),
            ) => {
                b.finish()?;
                Ok(DiagnosticReportCreate {
                    app_version,
                    device_model,
                    android_version,
                    event_count,
                    summary,
                    payload_text,
                })
            }
            _ => Err(b
                .finish()
                .err()
                .unwrap_or_else(|| AppError::validation(&["body"], "invalid diagnostic report"))),
        }
    }
}

#[derive(Serialize)]
struct DiagnosticReportCreatedResponse {
    id: i64,
    #[serde(with = "crate::time::serde_dt")]
    created_at: DateTime<Utc>,
    #[serde(with = "crate::time::serde_dt")]
    expires_at: DateTime<Utc>,
}

#[derive(Serialize)]
struct DiagnosticReportItem {
    id: i64,
    user_id: i64,
    user_nickname: String,
    app_version: String,
    device_model: Option<String>,
    android_version: Option<String>,
    event_count: i64,
    summary: Option<String>,
    payload_text: String,
    #[serde(with = "crate::time::serde_dt")]
    created_at: DateTime<Utc>,
    #[serde(with = "crate::time::serde_dt")]
    expires_at: DateTime<Utc>,
}

impl DiagnosticReportItem {
    fn from_row(r: &Row) -> AppResult<Self> {
        Ok(DiagnosticReportItem {
            id: r.get("id")?,
            user_id: r.get("user_id")?,
            user_nickname: r.get("user_nickname")?,
            app_version: r.get("app_version")?,
            device_model: r.get("device_model")?,
            android_version: r.get("android_version")?,
            event_count: r.get("event_count")?,
            summary: r.get("summary")?,
            payload_text: r.get("payload_text")?,
            created_at: r.get("created_at")?,
            expires_at: r.get("expires_at")?,
        })
    }
}

/// `x.strip()[:n]`, 공백 제거 후 비면 None (Phase 109: 공백뿐인 값도 NULL).
fn strip_truncate_opt(v: Option<String>, n: usize) -> Option<String> {
    v.map(|s| pyval::truncate_chars(s.trim(), n))
        .filter(|s| !s.is_empty())
}

async fn create_diagnostic_report(
    _limit: LimitDiagnosticReport,
    State(state): State<AppState>,
    CurrentUser(user): CurrentUser,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<(StatusCode, Json<DiagnosticReportCreatedResponse>)> {
    let payload = DiagnosticReportCreate::parse(&body)?;
    let settings = &state.settings;

    let sanitized_payload =
        sanitize_diagnostic_text(&payload.payload_text, settings.diagnostic_report_max_chars);
    if sanitized_payload.is_empty() {
        return Err(AppError::new(
            "EMPTY_DIAGNOSTIC_REPORT",
            "전송할 진단 로그 내용이 비어 있습니다.",
            400,
        ));
    }
    let sanitized_summary = payload
        .summary
        .as_deref()
        .map(|s| sanitize_diagnostic_text(s, 300))
        .filter(|s| !s.is_empty());

    let now = utc_now();
    let expires_at = now + chrono::Duration::days(settings.diagnostic_report_retention_days.max(1));
    let app_version = pyval::truncate_chars(payload.app_version.trim(), 64);
    let device_model = strip_truncate_opt(payload.device_model, 100);
    let android_version = strip_truncate_opt(payload.android_version, 32);

    let mut tx = state.db.begin().await?;
    ensure_daily_submission_quota(&mut tx, SubmissionKind::DiagnosticReport, user.id).await?;
    let id = tx
        .insert_returning_id(
            "INSERT INTO diagnostic_reports (user_id, app_version, device_model, android_version, \
             event_count, summary, payload_text, created_at, expires_at) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9) RETURNING id",
            params![
                user.id,
                app_version,
                device_model,
                android_version,
                payload.event_count,
                sanitized_summary,
                sanitized_payload,
                now,
                expires_at
            ],
        )
        .await?;
    tx.commit().await?;

    Ok((
        StatusCode::CREATED,
        Json(DiagnosticReportCreatedResponse {
            id,
            created_at: now,
            expires_at,
        }),
    ))
}

async fn list_diagnostic_reports(
    _limit: LimitInbox,
    State(state): State<AppState>,
    principal: InboxPrincipal,
    ApiQuery(query): ApiQuery<Vec<(String, String)>>,
) -> AppResult<Json<Vec<DiagnosticReportItem>>> {
    let limit = pyval::query_int(&query, "limit", 20, 1, 50)?;

    // 조회 시 만료된 리포트가 있으면 함께 정리
    cleanup_expired_diagnostic_reports(&state.db).await?;
    let now = utc_now();

    let mut sql = String::from(
        "SELECT d.id, d.user_id, u.nickname AS user_nickname, d.app_version, d.device_model, \
         d.android_version, d.event_count, d.summary, d.payload_text, d.created_at, d.expires_at \
         FROM diagnostic_reports d JOIN users u ON u.id = d.user_id \
         WHERE d.expires_at >= $1",
    );
    let mut params = params![now];
    if !principal.is_operator() {
        let Some(user) = principal.user.as_ref() else {
            return Err(AppError::unauthorized(
                "UNAUTHORIZED",
                "인증 토큰이 필요합니다.",
            ));
        };
        sql.push_str(" AND d.user_id = $2");
        params.push(user.id.into());
    }
    sql.push_str(&format!(
        " ORDER BY d.created_at DESC, d.id DESC LIMIT ${}",
        params.len() + 1
    ));
    params.push(limit.into());

    let mut tx = state.db.begin().await?;
    let rows = tx.fetch_all(&sql, params).await?;
    tx.commit().await?;
    let items = rows
        .iter()
        .map(DiagnosticReportItem::from_row)
        .collect::<AppResult<Vec<_>>>()?;
    Ok(Json(items))
}
