//! `app/api/routers/activities.py` 포팅 — 가구 활동 피드 (커서 페이지네이션).

use std::collections::HashMap;

use axum::extract::State;
use axum::routing::get;
use axum::{Json, Router};
use chrono::{DateTime, Utc};
use serde::Serialize;

use crate::auth::HouseholdMember;
use crate::db::Value;
use crate::error::AppResult;
use crate::extract::ApiQuery;
use crate::routes::items::common::{QueryMap, err_ge, err_le};
use crate::state::AppState;
use crate::time::serde_dt;

pub fn router() -> Router<AppState> {
    Router::new().route(
        "/households/{household_id}/activities",
        get(list_activities),
    )
}

#[derive(Debug, Serialize)]
pub struct ActivityLogResponse {
    pub id: i64,
    pub household_id: i64,
    pub actor_user_id: i64,
    pub actor_nickname: String,
    pub entity_type: String,
    pub entity_id: i64,
    pub action_type: String,
    pub detail: Option<serde_json::Value>,
    #[serde(with = "serde_dt")]
    pub created_at: DateTime<Utc>,
}

#[derive(Debug, Serialize)]
pub struct ActivityListResponse {
    pub items: Vec<ActivityLogResponse>,
    pub next_cursor: Option<i64>,
}

async fn list_activities(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiQuery(query): ApiQuery<HashMap<String, String>>,
) -> AppResult<Json<ActivityListResponse>> {
    let query = QueryMap(query);
    let cursor = query.int("cursor")?;
    let item_id = query.int("item_id")?;
    let limit = query.int("limit")?.unwrap_or(20);
    if limit < 1 {
        return Err(err_ge(&["query", "limit"], "1"));
    }
    if limit > 100 {
        return Err(err_le(&["query", "limit"], "100"));
    }

    let mut sql = String::from(
        "SELECT a.id, a.household_id, a.actor_user_id, u.nickname, a.entity_type, a.entity_id, \
         a.action_type, a.detail_json, a.created_at FROM activity_logs a \
         JOIN users u ON u.id = a.actor_user_id WHERE a.household_id = $1",
    );
    let mut p: Vec<Value> = vec![Value::from(member.household_id)];
    if let Some(c) = cursor {
        p.push(Value::from(c));
        sql.push_str(&format!(" AND a.id < ${}", p.len()));
    }
    // Phase 217: 한 품목의 기록만(품목 상세 창 `이 품목 기록`). 품목·묶음 동작은 모두 `entity_type = 'ITEM'` 으로 남는다.
    if let Some(item_id) = item_id {
        p.push(Value::from(item_id));
        sql.push_str(&format!(
            " AND a.entity_type = 'ITEM' AND a.entity_id = ${}",
            p.len()
        ));
    }
    p.push(Value::from(limit + 1));
    sql.push_str(&format!(" ORDER BY a.id DESC LIMIT ${}", p.len()));

    let mut tx = state.db.begin().await?;
    let rows = tx.fetch_all(&sql, p).await?;
    tx.commit().await?;

    let has_next = rows.len() as i64 > limit;
    let mut items = Vec::new();
    for r in rows.iter().take(limit as usize) {
        let detail_json: Option<String> = r.get("detail_json")?;
        let detail = match detail_json.filter(|s| !s.is_empty()) {
            Some(s) => Some(serde_json::from_str(&s)?),
            None => None,
        };
        items.push(ActivityLogResponse {
            id: r.get("id")?,
            household_id: r.get("household_id")?,
            actor_user_id: r.get("actor_user_id")?,
            actor_nickname: r.get("nickname")?,
            entity_type: r.get("entity_type")?,
            entity_id: r.get("entity_id")?,
            action_type: r.get("action_type")?,
            detail,
            created_at: r.get("created_at")?,
        });
    }
    let next_cursor = if has_next {
        items.last().map(|i| i.id)
    } else {
        None
    };
    Ok(Json(ActivityListResponse { items, next_cursor }))
}
