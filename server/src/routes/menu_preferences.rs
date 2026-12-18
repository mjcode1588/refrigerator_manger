//! Phase 145: 가구 못 먹는 재료 설정(`GET/PUT /households/{id}/menu-preferences`)과
//! `요리했어요` 기록(`POST /households/{id}/menu-recommendations/{rid}/menus/{index}/cooked`),
//! 추천 때 쓰는 가구 기록 읽기([`load_menu_history`]).

use std::collections::BTreeMap;

use axum::extract::State;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::{DateTime, Duration, NaiveDate, Utc};
use serde::Serialize;
use serde_json::Value;

use crate::ai::menu_history::{
    AVOID_INGREDIENT_MAX_CHARS, COOKED_DISH_TYPE_DAYS, COOKED_DISH_TYPE_MAX_ROWS,
    COOKED_STRONG_DAYS, MAX_AVOID_INGREDIENTS, MenuHistory, RECENT_MENU_DAYS,
    RECENT_MENU_MAX_TITLES, count_dish_types, dedupe_titles, merge_avoid_ingredients,
    normalize_title,
};
use crate::ai::schema::{AgentOutput, truncate_chars};
use crate::auth::HouseholdMember;
use crate::db::{Db, Tx};
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiPath};
use crate::params;
use crate::services::household_lock::{HouseholdLockScope, lock_household};
use crate::state::AppState;
use crate::time::{today_kst, utc_now};

/// 요청 본문 `avoid_ingredients` 원래 배열 길이 상한 (정리 전, 지나치게 큰 본문 거절).
const MAX_RAW_AVOID_ITEMS: usize = 100;
/// 최근 추천 이름을 읽을 때 훑는 추천 기록 수.
const RECENT_RECOMMENDATION_ROWS: i64 = 30;
/// 최근 요리 기록 이름 수 상한.
const RECENT_COOKED_ROWS: i64 = 30;

pub fn router() -> Router<AppState> {
    Router::new()
        .route(
            "/households/{household_id}/menu-preferences",
            get(get_menu_preferences).put(put_menu_preferences),
        )
        .route(
            "/households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/cooked",
            post(record_menu_cooked),
        )
}

// ---------------------------------------------------------------------------
// 가구 기록 읽기 (추천 작업용)
// ---------------------------------------------------------------------------

/// 가구에 저장한 못 먹는 재료 (행이 없거나 읽을 수 없으면 빈 목록).
pub async fn load_avoid_ingredients(tx: &mut Tx, household_id: i64) -> AppResult<Vec<String>> {
    let row = tx
        .fetch_optional(
            "SELECT avoid_ingredients FROM household_menu_preferences WHERE household_id = $1",
            params![household_id],
        )
        .await?;
    Ok(match row {
        Some(r) => parse_avoid_json(&r.get::<String>("avoid_ingredients")?),
        None => vec![],
    })
}

fn parse_avoid_json(raw: &str) -> Vec<String> {
    serde_json::from_str::<Vec<Value>>(raw)
        .unwrap_or_default()
        .iter()
        .filter_map(|v| v.as_str().map(String::from))
        .collect()
}

/// 최근 7일 성공 추천의 메뉴 이름 (최근 추천부터, 추천 안에서는 메뉴 순서, 정규화 이름 기준 중복 없이 15개).
/// `exclude_recommendation_id` (지금 만드는 추천)는 뺀다.
pub async fn load_recent_menu_titles(
    tx: &mut Tx,
    household_id: i64,
    exclude_recommendation_id: Option<i64>,
) -> AppResult<Vec<String>> {
    let since = utc_now() - Duration::days(RECENT_MENU_DAYS);
    let rows = tx
        .fetch_all(
            "SELECT result_json FROM menu_recommendations WHERE household_id = $1 AND created_at >= $2 \
             AND (status = 'SUCCEEDED' OR status IS NULL) AND id <> $3 \
             ORDER BY created_at DESC, id DESC LIMIT $4",
            params![
                household_id,
                since,
                exclude_recommendation_id.unwrap_or(0),
                RECENT_RECOMMENDATION_ROWS
            ],
        )
        .await?;
    let mut titles: Vec<String> = Vec::new();
    for r in rows {
        if let Ok(out) = AgentOutput::from_json_str(&r.get::<String>("result_json")?) {
            titles.extend(out.menus.into_iter().map(|m| m.title));
        }
    }
    Ok(dedupe_titles(
        titles.iter().map(String::as_str),
        RECENT_MENU_MAX_TITLES,
    ))
}

/// 최근 3일 `요리했어요` 기록 메뉴 이름 (최근 것부터).
pub async fn load_recent_cooked_titles(tx: &mut Tx, household_id: i64) -> AppResult<Vec<String>> {
    let since = utc_now() - Duration::days(COOKED_STRONG_DAYS);
    let rows = tx
        .fetch_all(
            "SELECT menu_title FROM menu_cooked_events WHERE household_id = $1 AND cooked_at >= $2 \
             ORDER BY cooked_at DESC, id DESC LIMIT $3",
            params![household_id, since, RECENT_COOKED_ROWS],
        )
        .await?;
    let titles: Vec<String> = rows
        .iter()
        .map(|r| r.get::<String>("menu_title"))
        .collect::<AppResult<_>>()?;
    Ok(dedupe_titles(
        titles.iter().map(String::as_str),
        RECENT_COOKED_ROWS as usize,
    ))
}

/// Phase 150: 최근 60일 `요리했어요` 기록(최근 것부터 최대 200개)의 메뉴 종류별 횟수 (`기타` 제외).
pub async fn load_cooked_dish_types(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<BTreeMap<String, i64>> {
    let since = utc_now() - Duration::days(COOKED_DISH_TYPE_DAYS);
    let rows = tx
        .fetch_all(
            "SELECT menu_title FROM menu_cooked_events WHERE household_id = $1 AND cooked_at >= $2 \
             ORDER BY cooked_at DESC, id DESC LIMIT $3",
            params![household_id, since, COOKED_DISH_TYPE_MAX_ROWS],
        )
        .await?;
    let titles: Vec<String> = rows
        .iter()
        .map(|r| r.get::<String>("menu_title"))
        .collect::<AppResult<_>>()?;
    Ok(count_dish_types(titles.iter().map(String::as_str)))
}

/// 추천 작업이 쓰는 가구 기록 (최근 추천·최근 요리·못 먹는 재료, Phase 150: 자주 해 먹는 종류).
pub async fn load_menu_history(
    tx: &mut Tx,
    household_id: i64,
    exclude_recommendation_id: Option<i64>,
) -> AppResult<MenuHistory> {
    Ok(MenuHistory {
        recent_titles: load_recent_menu_titles(tx, household_id, exclude_recommendation_id).await?,
        cooked_titles: load_recent_cooked_titles(tx, household_id).await?,
        avoid_ingredients: load_avoid_ingredients(tx, household_id).await?,
        cooked_dish_types: load_cooked_dish_types(tx, household_id).await?,
    })
}

// ---------------------------------------------------------------------------
// GET/PUT /households/{household_id}/menu-preferences
// ---------------------------------------------------------------------------

#[derive(Debug, Serialize)]
pub struct MenuPreferencesResponse {
    pub avoid_ingredients: Vec<String>,
    #[serde(with = "crate::time::serde_dt_opt")]
    pub updated_at: Option<DateTime<Utc>>,
}

async fn read_preferences(tx: &mut Tx, household_id: i64) -> AppResult<MenuPreferencesResponse> {
    let row = tx
        .fetch_optional(
            "SELECT avoid_ingredients, updated_at FROM household_menu_preferences WHERE household_id = $1",
            params![household_id],
        )
        .await?;
    Ok(match row {
        Some(r) => MenuPreferencesResponse {
            avoid_ingredients: parse_avoid_json(&r.get::<String>("avoid_ingredients")?),
            updated_at: Some(r.get("updated_at")?),
        },
        None => MenuPreferencesResponse {
            avoid_ingredients: vec![],
            updated_at: None,
        },
    })
}

async fn get_menu_preferences(
    State(state): State<AppState>,
    member: HouseholdMember,
) -> AppResult<Json<MenuPreferencesResponse>> {
    let mut tx = state.db.begin().await?;
    let resp = read_preferences(&mut tx, member.household_id).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

/// `avoid_ingredients` 검증: 문자열 배열, 각 값은 정규화(Phase 109)·한 줄·50자 이하, 빈 값은 버리고
/// 대소문자 무시 중복을 뺀 뒤 20개 이하. 어기면 `422 VALIDATION_ERROR`.
pub fn parse_avoid_ingredients(body: &Value) -> AppResult<Vec<String>> {
    let field = "avoid_ingredients";
    let Some(raw) = body.as_object().and_then(|o| o.get(field)) else {
        return Err(AppError::validation_typed(
            &["body", field],
            "missing",
            "Field required",
        ));
    };
    let Value::Array(items) = raw else {
        return Err(AppError::validation_typed(
            &["body", field],
            "list_type",
            "Input should be a valid list",
        ));
    };
    if items.len() > MAX_RAW_AVOID_ITEMS {
        return Err(AppError::validation_typed(
            &["body", field],
            "too_long",
            format!("List should have at most {MAX_RAW_AVOID_ITEMS} items"),
        ));
    }
    let mut names: Vec<String> = Vec::new();
    for (i, v) in items.iter().enumerate() {
        let idx = i.to_string();
        let loc = ["body", field, idx.as_str()];
        let Value::String(s) = v else {
            return Err(AppError::validation_typed(
                &loc,
                "string_type",
                "Input should be a valid string",
            ));
        };
        let t = crate::text::normalize_text(s);
        if t.is_empty() {
            continue;
        }
        crate::text::line_rule(&t).map_err(|(ty, m)| AppError::validation_typed(&loc, ty, m))?;
        if t.chars().count() > AVOID_INGREDIENT_MAX_CHARS {
            return Err(AppError::validation_typed(
                &loc,
                "string_too_long",
                format!("String should have at most {AVOID_INGREDIENT_MAX_CHARS} characters"),
            ));
        }
        names.push(t);
    }
    let names = merge_avoid_ingredients(&names, &[]);
    if names.len() > MAX_AVOID_INGREDIENTS {
        return Err(AppError::validation_typed(
            &["body", field],
            "too_long",
            format!(
                "List should have at most {MAX_AVOID_INGREDIENTS} items after removing duplicates"
            ),
        ));
    }
    Ok(names)
}

async fn put_menu_preferences(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<Json<MenuPreferencesResponse>> {
    let names = parse_avoid_ingredients(&body)?;
    let json = serde_json::to_string(&names).expect("serialize names");
    let mut tx = state.db.begin().await?;
    tx.execute(
        "INSERT INTO household_menu_preferences (household_id, avoid_ingredients, updated_at, updated_by) \
         VALUES ($1, $2, $3, $4) ON CONFLICT (household_id) DO UPDATE SET \
         avoid_ingredients = excluded.avoid_ingredients, updated_at = excluded.updated_at, \
         updated_by = excluded.updated_by",
        params![member.household_id, json, utc_now(), member.user.id],
    )
    .await?;
    let resp = read_preferences(&mut tx, member.household_id).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

// ---------------------------------------------------------------------------
// POST /households/{household_id}/menu-recommendations/{rid}/menus/{index}/cooked
// ---------------------------------------------------------------------------

#[derive(Debug, Serialize)]
pub struct MenuCookedResponse {
    pub id: i64,
    pub household_id: i64,
    pub recommendation_id: Option<i64>,
    pub menu_index: i64,
    pub menu_title: String,
    pub cooked_by: Option<i64>,
    pub cooked_by_nickname: Option<String>,
    #[serde(with = "crate::time::serde_dt")]
    pub cooked_at: DateTime<Utc>,
    /// 같은 날(KST) 같은 메뉴를 이미 기록해 그 기록을 돌려줬으면 `true`.
    pub already_recorded: bool,
}

fn recommendation_not_found() -> AppError {
    AppError::new(
        "MENU_RECOMMENDATION_NOT_FOUND",
        "메뉴 추천 기록을 찾을 수 없습니다.",
        404,
    )
}

async fn cooked_response(
    tx: &mut Tx,
    id: i64,
    already_recorded: bool,
) -> AppResult<MenuCookedResponse> {
    let r = tx
        .fetch_one(
            "SELECT e.id, e.household_id, e.recommendation_id, e.menu_index, e.menu_title, e.cooked_by, \
             e.cooked_at, u.nickname AS nickname FROM menu_cooked_events e \
             LEFT JOIN users u ON u.id = e.cooked_by WHERE e.id = $1",
            params![id],
        )
        .await?;
    Ok(MenuCookedResponse {
        id: r.get("id")?,
        household_id: r.get("household_id")?,
        recommendation_id: r.get("recommendation_id")?,
        menu_index: r.get("menu_index")?,
        menu_title: r.get("menu_title")?,
        cooked_by: r.get("cooked_by")?,
        cooked_by_nickname: r.get("nickname")?,
        cooked_at: r.get("cooked_at")?,
        already_recorded,
    })
}

async fn record_menu_cooked(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_hh, recommendation_id, menu_index)): ApiPath<(i64, i64, i64)>,
) -> AppResult<Response> {
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    let row = tx
        .fetch_optional(
            "SELECT household_id, status, result_json FROM menu_recommendations WHERE id = $1",
            params![recommendation_id],
        )
        .await?
        .ok_or_else(recommendation_not_found)?;
    if row.get::<i64>("household_id")? != household_id {
        return Err(recommendation_not_found());
    }
    let status: Option<String> = row.get("status")?;
    if status
        .as_deref()
        .is_some_and(|s| !s.is_empty() && s != "SUCCEEDED")
    {
        return Err(AppError::new(
            "MENU_RECOMMENDATION_NOT_SUCCEEDED",
            "완료된 추천의 메뉴만 요리했어요로 기록할 수 있습니다.",
            400,
        ));
    }
    let output = AgentOutput::from_json_str(&row.get::<String>("result_json")?)
        .unwrap_or_else(|_| AgentOutput::with_menus("대한민국", vec![]));
    let menu = usize::try_from(menu_index)
        .ok()
        .and_then(|i| output.menus.get(i))
        .ok_or_else(|| {
            AppError::new(
                "MENU_NOT_FOUND",
                "추천 결과에서 해당 메뉴를 찾을 수 없습니다.",
                404,
            )
        })?;
    let title = truncate_chars(menu.title.trim(), 150);
    let mut title_key = truncate_chars(&normalize_title(&title), 150);
    if title_key.is_empty() {
        title_key = truncate_chars(&crate::text::fold_key(&title), 150);
    }
    let cooked_date: NaiveDate = today_kst();

    // 같은 가구의 동시 기록이 둘 다 "없음"을 보고 넣지 않게 직렬화 (유니크 인덱스가 마지막 안전망)
    lock_household(&mut tx, household_id, HouseholdLockScope::MenuCooked).await?;
    let existing = tx
        .fetch_optional(
            "SELECT id FROM menu_cooked_events WHERE household_id = $1 AND title_key = $2 AND cooked_date = $3",
            params![household_id, title_key.clone(), cooked_date],
        )
        .await?;
    if let Some(e) = existing {
        let resp = cooked_response(&mut tx, e.get("id")?, true).await?;
        tx.commit().await?;
        return Ok((StatusCode::OK, Json(resp)).into_response());
    }
    let event = NewCookedEvent {
        household_id,
        recommendation_id,
        menu_index,
        menu_title: title,
        title_key,
        cooked_date,
        cooked_by: member.user.id,
    };
    let (created, resp) = insert_cooked_event(&state.db, tx, &event).await?;
    let status = if created {
        StatusCode::CREATED
    } else {
        StatusCode::OK
    };
    Ok((status, Json(resp)).into_response())
}

/// Phase 152: 새 `요리했어요` 기록 한 줄 (`insert_cooked_event` 입력).
#[derive(Debug, Clone)]
pub struct NewCookedEvent {
    pub household_id: i64,
    pub recommendation_id: i64,
    pub menu_index: i64,
    pub menu_title: String,
    pub title_key: String,
    pub cooked_date: NaiveDate,
    pub cooked_by: i64,
}

/// Phase 152: 기록을 넣고 커밋한다. 같은 가구·메뉴 키·날짜의 기록이 먼저 들어가 고유 인덱스를 어기면
/// (SQLite 동시 첫 기록 등) 이 트랜잭션을 되돌리고 새 트랜잭션에서 그 기록을 다시 읽어
/// `already_recorded: true`로 돌려준다. 반환값의 `bool`은 새로 넣었는지(201) 여부.
pub async fn insert_cooked_event(
    db: &Db,
    mut tx: Tx,
    event: &NewCookedEvent,
) -> AppResult<(bool, MenuCookedResponse)> {
    let inserted = tx
        .insert_returning_id(
            "INSERT INTO menu_cooked_events (household_id, recommendation_id, menu_index, menu_title, title_key, \
             cooked_date, cooked_by, cooked_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING id",
            params![
                event.household_id,
                event.recommendation_id,
                event.menu_index,
                event.menu_title.clone(),
                event.title_key.clone(),
                event.cooked_date,
                event.cooked_by,
                utc_now()
            ],
        )
        .await;
    match inserted {
        Ok(id) => {
            let resp = cooked_response(&mut tx, id, false).await?;
            tx.commit().await?;
            Ok((true, resp))
        }
        Err(e) if e.is_unique_violation() => {
            // PostgreSQL 은 오류 뒤 같은 트랜잭션을 쓸 수 없으므로 되돌리고 새로 읽는다
            tx.rollback().await?;
            let mut tx = db.begin().await?;
            let row = tx
                .fetch_optional(
                    "SELECT id FROM menu_cooked_events WHERE household_id = $1 AND title_key = $2 AND cooked_date = $3",
                    params![event.household_id, event.title_key.clone(), event.cooked_date],
                )
                .await?
                .ok_or(e)?;
            let resp = cooked_response(&mut tx, row.get("id")?, true).await?;
            tx.commit().await?;
            Ok((false, resp))
        }
        Err(e) => Err(e),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn avoid_ingredients_are_trimmed_deduped_and_limited() {
        let names = parse_avoid_ingredients(
            &json!({"avoid_ingredients": [" 새우 ", "", "  ", "Peanut", "peanut", "새우", "오이"]}),
        )
        .unwrap();
        assert_eq!(names, ["새우", "Peanut", "오이"]);
        assert!(parse_avoid_ingredients(&json!({})).is_err());
        assert!(parse_avoid_ingredients(&json!({"avoid_ingredients": "새우"})).is_err());
        assert!(parse_avoid_ingredients(&json!({"avoid_ingredients": [1]})).is_err());
        assert!(parse_avoid_ingredients(&json!({"avoid_ingredients": ["가".repeat(51)]})).is_err());
        let many: Vec<String> = (0..21).map(|i| format!("재료{i}")).collect();
        assert!(parse_avoid_ingredients(&json!({ "avoid_ingredients": many })).is_err());
        // 중복을 뺀 뒤 20개면 통과
        let mut dup: Vec<String> = (0..20).map(|i| format!("재료{i}")).collect();
        dup.push("재료0".into());
        assert_eq!(
            parse_avoid_ingredients(&json!({ "avoid_ingredients": dup }))
                .unwrap()
                .len(),
            20
        );
    }
}
