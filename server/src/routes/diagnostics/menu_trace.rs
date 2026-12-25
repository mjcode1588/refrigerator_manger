//! Phase 242: 추천 실행 요약(`menu_recommendations.trace_json`) 운영자 조회.
//!
//! - `GET /diagnostics/menu-recommendations/traces?limit=20` : 최근 추천의 요약(최신순, limit 1~50)
//! - `GET /diagnostics/menu-recommendations/{id}/trace`      : 추천 하나의 요약 (없으면 404)
//!
//! 인박스(진단 리포트·기능 제안)와 같은 방식으로 지킨다: `inbox` 레이트리밋 → `X-Inbox-Key`(상수 시간 비교)
//! 또는 관리자 아이디(`INBOX_ADMIN_USERNAMES`)의 JWT. 가구 구성원을 포함한 일반 사용자는 볼 수 없다(403).
//! 요약에는 수치·코드만 있고(`crate::ai::trace`), 결과·요청 내용(메뉴·재료 이름)은 여기서 돌려주지 않는다.

use axum::Json;
use axum::extract::State;
use chrono::{DateTime, Utc};
use serde::Serialize;
use serde_json::Value;

use crate::auth::InboxPrincipal;
use crate::db::Row;
use crate::error::{AppError, AppResult};
use crate::extract::{ApiPath, ApiQuery};
use crate::params;
use crate::state::AppState;

use super::limits::LimitInbox;
use super::pyval;

const TRACE_COLUMNS: &str =
    "id, household_id, status, created_at, model_name, error_code, trace_json";

#[derive(Serialize)]
pub struct MenuRecommendationTrace {
    id: i64,
    household_id: i64,
    status: String,
    #[serde(with = "crate::time::serde_dt")]
    created_at: DateTime<Utc>,
    model_name: String,
    error_code: Option<String>,
    /// 저장된 요약(없거나 읽을 수 없으면 null — Phase 242 이전 추천, 정리된 작업 등).
    trace: Value,
}

impl MenuRecommendationTrace {
    fn from_row(r: &Row) -> AppResult<Self> {
        let trace = r
            .get::<Option<String>>("trace_json")?
            .and_then(|t| serde_json::from_str::<Value>(&t).ok())
            .filter(Value::is_object)
            .unwrap_or(Value::Null);
        Ok(MenuRecommendationTrace {
            id: r.get("id")?,
            household_id: r.get("household_id")?,
            status: r.get("status")?,
            created_at: r.get("created_at")?,
            model_name: r.get("model_name")?,
            error_code: r.get("error_code")?,
            trace,
        })
    }
}

fn require_operator(principal: &InboxPrincipal) -> AppResult<()> {
    if principal.is_operator() {
        Ok(())
    } else {
        Err(AppError::forbidden("운영자만 조회할 수 있습니다."))
    }
}

pub async fn get_menu_recommendation_trace(
    _limit: LimitInbox,
    State(state): State<AppState>,
    principal: InboxPrincipal,
    ApiPath(recommendation_id): ApiPath<i64>,
) -> AppResult<Json<MenuRecommendationTrace>> {
    require_operator(&principal)?;
    let mut tx = state.db.begin().await?;
    let row = tx
        .fetch_optional(
            &format!("SELECT {TRACE_COLUMNS} FROM menu_recommendations WHERE id = $1"),
            params![recommendation_id],
        )
        .await?;
    tx.commit().await?;
    let row = row.ok_or_else(|| {
        AppError::not_found(
            "MENU_RECOMMENDATION_NOT_FOUND",
            "메뉴 추천 기록을 찾을 수 없습니다.",
        )
    })?;
    Ok(Json(MenuRecommendationTrace::from_row(&row)?))
}

pub async fn list_menu_recommendation_traces(
    _limit: LimitInbox,
    State(state): State<AppState>,
    principal: InboxPrincipal,
    ApiQuery(query): ApiQuery<Vec<(String, String)>>,
) -> AppResult<Json<Vec<MenuRecommendationTrace>>> {
    require_operator(&principal)?;
    let limit = pyval::query_int(&query, "limit", 20, 1, 50)?;
    let mut tx = state.db.begin().await?;
    let rows = tx
        .fetch_all(
            &format!(
                // Phase 243: 기본 키 순서(id 는 단조 증가) — `created_at` 에는 색인이 없어 전체 정렬이었다.
                "SELECT {TRACE_COLUMNS} FROM menu_recommendations ORDER BY id DESC LIMIT $1"
            ),
            params![limit],
        )
        .await?;
    tx.commit().await?;
    Ok(Json(
        rows.iter()
            .map(MenuRecommendationTrace::from_row)
            .collect::<AppResult<Vec<_>>>()?,
    ))
}
