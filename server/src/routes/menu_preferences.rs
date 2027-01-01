//! Phase 145: 가구 못 먹는 재료 설정(`GET/PUT /households/{id}/menu-preferences`)과
//! `요리했어요` 기록(`POST /households/{id}/menu-recommendations/{rid}/menus/{index}/cooked`),
//! 추천 때 쓰는 가구 기록 읽기([`load_menu_history`]).
//! Phase 164: 메뉴 평가(`PUT /households/{id}/menu-recommendations/{rid}/menus/{index}/feedback`,
//! `{"rating":"LIKE"|"DISLIKE"|null}`, 가구·메뉴 이름 키당 마지막 평가 한 행, null 은 지움).
//! Phase 165: 이름 키가 비는 메뉴(공백뿐)는 평가·요리 기록을 422 `MENU_TITLE_INVALID` 로 거절.

use std::collections::BTreeMap;

use axum::body::Bytes;
use axum::extract::State;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post, put};
use axum::{Json, Router};
use chrono::{DateTime, Duration, NaiveDate, Utc};
use serde::Serialize;
use serde_json::Value;

use crate::ai::menu_history::{
    AVOID_INGREDIENT_MAX_CHARS, COOKED_DISH_TYPE_DAYS, COOKED_DISH_TYPE_MAX_ROWS,
    COOKED_STRONG_DAYS, DISLIKED_MENU_DAYS, DISLIKED_MENU_MAX_TITLES, LIKED_DISH_TYPE_DAYS,
    LIKED_DISH_TYPE_MAX_ROWS, MAX_AVOID_INGREDIENTS, MenuHistory, RECENT_MENU_DAYS,
    RECENT_MENU_MAX_TITLES, count_dish_types, dedupe_titles, merge_avoid_ingredients,
    normalize_title,
};
use crate::ai::schema::{AgentOutput, RecommendedMenu, truncate_chars};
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
        .route(
            "/households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/feedback",
            put(put_menu_feedback),
        )
}

/// 메뉴 이름(앞뒤 공백 제거, 150자)과 그 비교 키 (`요리했어요`·평가가 같은 키를 쓴다).
pub fn menu_title_key(raw_title: &str) -> (String, String) {
    let title = truncate_chars(raw_title.trim(), 150);
    let mut key = truncate_chars(&normalize_title(&title), 150);
    if key.is_empty() {
        key = truncate_chars(&crate::text::fold_key(&title), 150);
    }
    (title, key)
}

/// Phase 165: [`menu_title_key`] 에 키가 비면(공백뿐인 이름) 422 `MENU_TITLE_INVALID` — 평가·요리 기록이 한 줄을 나눠 쓰지 않게.
pub fn checked_menu_title_key(raw_title: &str) -> AppResult<(String, String)> {
    let (title, key) = menu_title_key(raw_title);
    if key.is_empty() {
        return Err(AppError::new(
            "MENU_TITLE_INVALID",
            "메뉴 이름이 비어 있어 기록할 수 없습니다.",
            422,
        ));
    }
    Ok((title, key))
}

// ---------------------------------------------------------------------------
// Phase 272: 순번으로 가리키는 메뉴가 화면의 메뉴와 같은지 확인 (`expected_title`)
// ---------------------------------------------------------------------------

/// Phase 272: `expected_title` 길이 상한 (메뉴 이름 저장 상한과 같다).
pub const EXPECTED_TITLE_MAX_CHARS: usize = 150;

/// Phase 272: 본문(객체)의 선택 필드 `expected_title`. 없거나 `null`·빈 문자열(공백뿐 포함)이면 `None`
/// (옛 앱 — 확인하지 않는다). 문자열이 아니거나 150자를 넘거나 제어 문자(줄바꿈 포함)가 있으면 422.
pub fn parse_expected_title(body: &Value) -> AppResult<Option<String>> {
    let loc = ["body", "expected_title"];
    match body.get("expected_title") {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) => {
            let t = s.trim();
            if t.is_empty() {
                return Ok(None);
            }
            if t.chars().count() > EXPECTED_TITLE_MAX_CHARS {
                return Err(AppError::validation_typed(
                    &loc,
                    "string_too_long",
                    format!("String should have at most {EXPECTED_TITLE_MAX_CHARS} characters"),
                ));
            }
            if let Err((err_type, msg)) = crate::text::line_rule(t) {
                return Err(AppError::validation_typed(&loc, err_type, msg));
            }
            Ok(Some(t.to_string()))
        }
        Some(_) => Err(AppError::validation_typed(
            &loc,
            "string_type",
            "Input should be a valid string",
        )),
    }
}

/// Phase 272: 본문이 원래 없던 경로(요리했어요·메뉴 바꾸기)의 선택 본문에서 `expected_title` 을 읽는다.
/// 빈 본문·JSON 이 아닌 본문·객체가 아닌 JSON 은 예전처럼 무시한다(`Content-Type` 도 보지 않는다).
pub fn expected_title_from_optional_body(bytes: &[u8]) -> AppResult<Option<String>> {
    if bytes.iter().all(u8::is_ascii_whitespace) {
        return Ok(None);
    }
    match serde_json::from_slice::<Value>(bytes) {
        Ok(v) if v.is_object() => parse_expected_title(&v),
        _ => Ok(None),
    }
}

/// Phase 272: 클라이언트가 보고 있던 메뉴 이름(`expected`)이 지금 그 순번의 메뉴 이름과 다르면
/// 409 `MENU_CHANGED`. 비교는 평가·요리 기록과 같은 이름 키([`menu_title_key`])로 한다.
pub fn ensure_expected_title(expected: Option<&str>, current_title: &str) -> AppResult<()> {
    let Some(expected) = expected else {
        return Ok(());
    };
    if menu_title_key(expected).1 == menu_title_key(current_title).1 {
        return Ok(());
    }
    Err(AppError::new(
        "MENU_CHANGED",
        "메뉴가 바뀌었어요. 화면을 새로 불러올게요.",
        409,
    ))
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
        disliked_titles: load_disliked_titles(tx, household_id).await?,
        liked_dish_types: load_liked_dish_types(tx, household_id).await?,
    })
}

/// Phase 164: 최근 60일 `별로예요` 메뉴 이름 (최근 것부터, 최대 50개).
pub async fn load_disliked_titles(tx: &mut Tx, household_id: i64) -> AppResult<Vec<String>> {
    let since = utc_now() - Duration::days(DISLIKED_MENU_DAYS);
    let rows = tx
        .fetch_all(
            "SELECT menu_title FROM menu_feedback WHERE household_id = $1 AND rating = 'DISLIKE' \
             AND updated_at >= $2 ORDER BY updated_at DESC, id DESC LIMIT $3",
            params![household_id, since, DISLIKED_MENU_MAX_TITLES as i64],
        )
        .await?;
    let titles: Vec<String> = rows
        .iter()
        .map(|r| r.get::<String>("menu_title"))
        .collect::<AppResult<_>>()?;
    Ok(dedupe_titles(
        titles.iter().map(String::as_str),
        DISLIKED_MENU_MAX_TITLES,
    ))
}

/// Phase 164: 최근 180일 `좋아요` 메뉴(최대 200개)의 종류별 평가 수 (`기타` 제외).
pub async fn load_liked_dish_types(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<BTreeMap<String, i64>> {
    let since = utc_now() - Duration::days(LIKED_DISH_TYPE_DAYS);
    let rows = tx
        .fetch_all(
            "SELECT menu_title FROM menu_feedback WHERE household_id = $1 AND rating = 'LIKE' \
             AND updated_at >= $2 ORDER BY updated_at DESC, id DESC LIMIT $3",
            params![household_id, since, LIKED_DISH_TYPE_MAX_ROWS],
        )
        .await?;
    let titles: Vec<String> = rows
        .iter()
        .map(|r| r.get::<String>("menu_title"))
        .collect::<AppResult<_>>()?;
    Ok(count_dish_types(titles.iter().map(String::as_str)))
}

/// Phase 164: 주어진 메뉴 이름 키들의 가구 평가 {title_key: rating} (추천 응답의 메뉴별 `feedback`).
pub async fn load_feedback_ratings(
    tx: &mut Tx,
    household_id: i64,
    mut keys: Vec<String>,
) -> AppResult<std::collections::HashMap<String, String>> {
    keys.sort();
    keys.dedup();
    keys.retain(|k| !k.is_empty());
    let mut out = std::collections::HashMap::new();
    for chunk in keys.chunks(200) {
        let ph: Vec<String> = (2..chunk.len() + 2).map(|i| format!("${i}")).collect();
        let sql = format!(
            "SELECT title_key, rating FROM menu_feedback WHERE household_id = $1 AND title_key IN ({})",
            ph.join(", ")
        );
        let mut params = vec![crate::db::Value::from(household_id)];
        params.extend(chunk.iter().map(|k| crate::db::Value::from(k.clone())));
        for r in tx.fetch_all(&sql, params).await? {
            out.insert(r.get::<String>("title_key")?, r.get::<String>("rating")?);
        }
    }
    Ok(out)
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

/// Phase 164: 이 가구의 `SUCCEEDED` 추천에서 `menu_index` 번째 메뉴 (요리했어요·평가 공통 확인).
/// 다른 가구·없는 추천은 404, 끝나지 않은 추천은 400(`not_succeeded_message`), 없는 순번은 404.
async fn load_succeeded_menu(
    tx: &mut Tx,
    household_id: i64,
    recommendation_id: i64,
    menu_index: i64,
    not_succeeded_message: &str,
) -> AppResult<RecommendedMenu> {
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
            not_succeeded_message,
            400,
        ));
    }
    let output = AgentOutput::from_json_str(&row.get::<String>("result_json")?)
        .unwrap_or_else(|_| AgentOutput::with_menus("대한민국", vec![]));
    usize::try_from(menu_index)
        .ok()
        .and_then(|i| output.menus.into_iter().nth(i))
        .ok_or_else(|| {
            AppError::new(
                "MENU_NOT_FOUND",
                "추천 결과에서 해당 메뉴를 찾을 수 없습니다.",
                404,
            )
        })
}

async fn record_menu_cooked(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_hh, recommendation_id, menu_index)): ApiPath<(i64, i64, i64)>,
    body: Bytes,
) -> AppResult<Response> {
    // Phase 272: 선택 본문 `{"expected_title": "…"}` — 없으면 예전과 같다
    let expected_title = expected_title_from_optional_body(&body)?;
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    let menu = load_succeeded_menu(
        &mut tx,
        household_id,
        recommendation_id,
        menu_index,
        "완료된 추천의 메뉴만 요리했어요로 기록할 수 있습니다.",
    )
    .await?;
    // Phase 272: 화면의 메뉴와 다른 메뉴를 기록하지 않는다
    ensure_expected_title(expected_title.as_deref(), &menu.title)?;
    let (title, title_key) = checked_menu_title_key(&menu.title)?;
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

// ---------------------------------------------------------------------------
// PUT /households/{household_id}/menu-recommendations/{rid}/menus/{index}/feedback (Phase 164)
// ---------------------------------------------------------------------------

/// Phase 164: 평가 값.
pub const RATING_LIKE: &str = "LIKE";
pub const RATING_DISLIKE: &str = "DISLIKE";
/// Phase 164: 메뉴 평가 보존 일수 (`updated_at` 기준).
pub const MENU_FEEDBACK_RETENTION_DAYS: i64 = 365;

#[derive(Debug, Serialize)]
pub struct MenuFeedbackResponse {
    pub menu_title: String,
    pub rating: Option<String>,
    #[serde(with = "crate::time::serde_dt")]
    pub updated_at: DateTime<Utc>,
}

/// 본문 `rating`: `"LIKE"`·`"DISLIKE"`·`null` (키가 없거나 다른 값이면 422).
pub fn parse_rating(body: &Value) -> AppResult<Option<&'static str>> {
    let Some(obj) = body.as_object() else {
        return Err(AppError::validation_typed(
            &["body"],
            "model_attributes_type",
            "Input should be a valid dictionary or object to extract fields from",
        ));
    };
    match obj.get("rating") {
        None => Err(AppError::validation_typed(
            &["body", "rating"],
            "missing",
            "Field required",
        )),
        Some(Value::Null) => Ok(None),
        Some(Value::String(s)) if s == RATING_LIKE => Ok(Some(RATING_LIKE)),
        Some(Value::String(s)) if s == RATING_DISLIKE => Ok(Some(RATING_DISLIKE)),
        Some(_) => Err(AppError::validation_typed(
            &["body", "rating"],
            "literal_error",
            "Input should be 'LIKE', 'DISLIKE' or null",
        )),
    }
}

async fn put_menu_feedback(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_hh, recommendation_id, menu_index)): ApiPath<(i64, i64, i64)>,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<Json<MenuFeedbackResponse>> {
    let rating = parse_rating(&body)?;
    // Phase 272: 선택 필드 `expected_title`
    let expected_title = parse_expected_title(&body)?;
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    let menu = load_succeeded_menu(
        &mut tx,
        household_id,
        recommendation_id,
        menu_index,
        "완료된 추천의 메뉴만 평가할 수 있습니다.",
    )
    .await?;
    // Phase 272: 화면의 메뉴와 다른 메뉴를 평가하지 않는다
    ensure_expected_title(expected_title.as_deref(), &menu.title)?;
    let (title, title_key) = checked_menu_title_key(&menu.title)?;
    let now = utc_now();
    let Some(rating) = rating else {
        tx.execute(
            "DELETE FROM menu_feedback WHERE household_id = $1 AND title_key = $2",
            params![household_id, title_key],
        )
        .await?;
        tx.commit().await?;
        return Ok(Json(MenuFeedbackResponse {
            menu_title: title,
            rating: None,
            updated_at: now,
        }));
    };
    let dish_type = menu
        .dish_type
        .clone()
        .unwrap_or_else(|| crate::ai::ingredient_match::classify_dish_type(&title).to_string());
    // 고유 인덱스 (household_id, title_key) 에 걸리면 마지막 평가로 덮어쓴다 (동시 요청도 한 행)
    tx.execute(
        "INSERT INTO menu_feedback (household_id, recommendation_id, menu_index, menu_title, title_key, \
         dish_type, rating, rated_by, created_at, updated_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10) \
         ON CONFLICT (household_id, title_key) DO UPDATE SET recommendation_id = excluded.recommendation_id, \
         menu_index = excluded.menu_index, menu_title = excluded.menu_title, dish_type = excluded.dish_type, \
         rating = excluded.rating, rated_by = excluded.rated_by, updated_at = excluded.updated_at",
        params![
            household_id,
            recommendation_id,
            menu_index,
            title.clone(),
            title_key,
            truncate_chars(&dish_type, 20),
            rating,
            member.user.id,
            now,
            now
        ],
    )
    .await?;
    tx.commit().await?;
    Ok(Json(MenuFeedbackResponse {
        menu_title: title,
        rating: Some(rating.to_string()),
        updated_at: now,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    // Phase 272
    #[test]
    fn expected_title_parsing_and_comparison() {
        assert_eq!(parse_expected_title(&json!({})).unwrap(), None);
        assert_eq!(
            parse_expected_title(&json!({"expected_title": null})).unwrap(),
            None
        );
        assert_eq!(
            parse_expected_title(&json!({"expected_title": "  "})).unwrap(),
            None
        );
        assert_eq!(
            parse_expected_title(&json!({"expected_title": " 김치찌개 "})).unwrap(),
            Some("김치찌개".to_string())
        );
        assert!(parse_expected_title(&json!({"expected_title": 1})).is_err());
        assert!(parse_expected_title(&json!({"expected_title": "가".repeat(151)})).is_err());
        assert!(parse_expected_title(&json!({"expected_title": "가".repeat(150)})).is_ok());
        assert!(parse_expected_title(&json!({"expected_title": "김치\n찌개"})).is_err());

        for ignored in [&b""[..], b"  \n", b"not json", b"[1]", b"\"x\"", b"{}"] {
            assert_eq!(expected_title_from_optional_body(ignored).unwrap(), None);
        }
        assert_eq!(
            expected_title_from_optional_body(br#"{"expected_title":"a"}"#).unwrap(),
            Some("a".to_string())
        );
        assert!(expected_title_from_optional_body(br#"{"expected_title":[]}"#).is_err());

        assert!(ensure_expected_title(None, "김치찌개").is_ok());
        assert!(ensure_expected_title(Some("김치 찌개"), "김치찌개").is_ok());
        assert!(ensure_expected_title(Some("KIMCHI  Stew"), "kimchi stew").is_ok());
        let err = ensure_expected_title(Some("된장찌개"), "김치찌개").unwrap_err();
        assert_eq!(err.code, "MENU_CHANGED");
        assert_eq!(err.status.as_u16(), 409);
    }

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
