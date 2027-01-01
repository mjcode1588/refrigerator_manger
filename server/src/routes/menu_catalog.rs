//! Phase 270: AI 호출 없이 하는 메뉴 추천 기능.
//!
//! - `POST .../menu-recommendations/{recommendation_id}/menus/{menu_index}/replace` — 추천의 메뉴 하나를
//!   실제 요리 목록의 다른 요리로 바꾼다.
//! - `GET .../menu-recommendations/candidates` — 지금 냉장고로 만들 수 있는 요리 후보.
//! - `POST .../menu-recommendations/from-catalog` — 후보에서 직접 고른 요리로 추천을 만든다.
//!
//! 세 경로 모두 AI 설정·무료 한도·사용량 예약·웹 검색을 건드리지 않는다(AI 가 설정되지 않았거나 한도가 끝났을
//! 때 쓰라고 만든 기능이다). 레시피 링크는 기억해 둔 것([`crate::ai::links::LinkCache`])만 붙인다. 하루 AI 추천
//! 횟수에도 세지 않는다.

use std::collections::HashMap;

use axum::body::Bytes;
use axum::extract::{FromRequestParts, RawQuery, State};
use axum::http::request::Parts;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use serde::Serialize;
use serde_json::{Value, json};

use crate::ai::agent::{InventoryRow, prepare_inventory, validate_for_storage};
use crate::ai::dish_catalog::{
    CandidateOptions, DishCandidate, REPEAT_RANK_DISLIKED, catalog_fill_menus, catalog_picked_menu,
    dish_candidates, is_catalog_fallback_menu,
};
use crate::ai::links::{cache_key, is_10000recipe_url, needs_link};
use crate::ai::menu_history::{MenuHistory, merge_avoid_ingredients, normalize_title, repeat_rank};
use crate::ai::schema::{
    AgentOutput, MenuRecommendationRequest, NEUTRAL_REGION, RecommendedMenu, truncate_chars,
};
use crate::ai::trace::{RunTrace, TraceOutcome};
use crate::auth::HouseholdMember;
use crate::db::Tx;
use crate::error::{AppError, AppResult, current_request_id};
use crate::extract::{ApiJson, ApiPath, ClientIp};
use crate::params;
use crate::rate_limit::Bucket;
use crate::routes::menu_preferences::{
    ensure_expected_title, expected_title_from_optional_body, load_menu_history,
};
use crate::routes::menu_recommendations::{
    REC_COLUMNS, RecRow, created, get_recommendation_or_404, kst_today_bounds_utc,
    load_active_items, load_feedback_for_rows, load_nicknames, query_bool, query_limit, query_map,
    to_response,
};
use crate::services::activity::{python_json_dumps, record_activity};
use crate::services::household_lock::{HouseholdLockScope, lock_household};
use crate::state::AppState;
use crate::time::utc_now;

/// 후보에서 직접 골라 만든 추천의 `model_name` (하루 AI 추천 횟수에서 빼는 표시이기도 하다).
pub const CATALOG_MODEL_NAME: &str = "catalog";
/// 추천 하나에서 메뉴를 바꿀 수 있는 횟수.
pub const MENU_REPLACE_MAX_PER_RECOMMENDATION: usize = 10;
/// 가구가 하루(KST)에 후보에서 직접 골라 만들 수 있는 추천 수.
pub const CATALOG_DAILY_LIMIT_PER_HOUSEHOLD: i64 = 20;
/// 후보에서 직접 고를 수 있는 요리 수.
pub const FROM_CATALOG_MAX_TITLES: usize = 3;
/// 후보 목록 `limit` 기본값·상한.
pub const CANDIDATES_DEFAULT_LIMIT: i64 = 12;
pub const CANDIDATES_MAX_LIMIT: i64 = 20;
/// `result_json` 에 덧붙이는 키: 이 추천에서 바꿔서 내보낸 메뉴 이름들·바꾼 횟수 (`AgentOutput` 파서는 모르는
/// 키를 무시한다 — 마이그레이션 없음).
pub const REPLACED_TITLES_KEY: &str = "replaced_titles";
pub const REPLACE_COUNT_KEY: &str = "replace_count";

pub fn router() -> Router<AppState> {
    let base = "/households/{household_id}/menu-recommendations";
    Router::new()
        .route(&format!("{base}/candidates"), get(get_menu_candidates))
        .route(&format!("{base}/from-catalog"), post(create_from_catalog))
        .route(
            &format!("{base}/{{recommendation_id}}/menus/{{menu_index}}/replace"),
            post(replace_menu),
        )
}

/// AI 없이 하는 메뉴 쓰기의 레이트리밋 (인증·구성원 확인보다 먼저).
pub struct MenuCatalogRateLimit;

impl FromRequestParts<AppState> for MenuCatalogRateLimit {
    type Rejection = AppError;

    async fn from_request_parts(
        parts: &mut Parts,
        state: &AppState,
    ) -> Result<Self, Self::Rejection> {
        let Ok(ClientIp(ip)) = ClientIp::from_request_parts(parts, state).await;
        state.check_rate_limit(Bucket::MenuCatalog, &ip)?;
        Ok(MenuCatalogRateLimit)
    }
}

// ---------------------------------------------------------------------------
// 공통: 재고·가구 기록 읽기, 링크
// ---------------------------------------------------------------------------

/// 후보를 고르는 데 쓰는 가구의 현재 상태.
struct CatalogContext {
    /// 긴급도순 재고(기한 지난 품목은 뺀 것 — AI 경로와 같은 준비).
    inventory: Vec<InventoryRow>,
    history: MenuHistory,
    /// 가구에 저장한 못 먹는 재료 + 요청의 제외 재료.
    avoid: Vec<String>,
}

async fn load_catalog_context(
    tx: &mut Tx,
    household_id: i64,
    request: &MenuRecommendationRequest,
    exclude_recommendation_id: Option<i64>,
) -> AppResult<CatalogContext> {
    let items = load_active_items(tx, household_id).await?;
    let history = load_menu_history(tx, household_id, exclude_recommendation_id).await?;
    let avoid = merge_avoid_ingredients(&history.avoid_ingredients, &request.exclude_ingredients);
    Ok(CatalogContext {
        inventory: prepare_inventory(&items, request).rows,
        history,
        avoid,
    })
}

/// 기억해 둔 레시피 링크가 있으면 붙인다(검색하지 않는다). 대신 만든 메뉴의 규칙(Phase 268) 그대로 — 출처
/// 표기(`만개의레시피 검색`)는 그대로 두고 만개의레시피 주소만 붙인다. 유튜브 주소는 붙이지 않는다(확인하려면
/// 밖으로 요청을 보내야 한다).
fn attach_cached_link(state: &AppState, menu: &mut RecommendedMenu) {
    if !needs_link(menu) || !is_catalog_fallback_menu(menu) {
        return;
    }
    let Some(hit) = cache_key(&menu.title).and_then(|k| state.ai.link_cache.get(&k)) else {
        return;
    };
    if let Some(url) = hit.recipe_url.filter(|u| is_10000recipe_url(u)) {
        menu.recipe_url = Some(url);
    }
}

// ---------------------------------------------------------------------------
// GET /households/{household_id}/menu-recommendations/candidates
// ---------------------------------------------------------------------------

#[derive(Debug, Serialize)]
pub struct MenuCandidate {
    pub title: String,
    pub dish_type: String,
    pub minutes: i64,
    /// 주재료에 맞은 냉장고 품목 이름.
    pub owned_main: Vec<String>,
    /// 모자란 주재료 이름(실제 요리 목록의 재료 이름).
    pub missing_main: Vec<String>,
    /// 부재료에 맞은 냉장고 품목 이름.
    pub owned_optional: Vec<String>,
}

#[derive(Debug, Serialize)]
pub struct MenuCandidatesResponse {
    pub candidates: Vec<MenuCandidate>,
}

/// 후보 조건(조회 질의·직접 고르기 본문 공통).
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
struct PickConditions {
    fridge_only: bool,
    max_cook_minutes: Option<i64>,
}

impl PickConditions {
    /// 이 조건을 담은 요청(그 밖은 요청 기본값 — 원하는 스타일·고른 재료·제외 재료 없음).
    fn request(&self) -> MenuRecommendationRequest {
        MenuRecommendationRequest {
            fridge_only: self.fridge_only,
            max_cook_minutes: self.max_cook_minutes,
            ..MenuRecommendationRequest::default()
        }
    }
}

fn max_cook_minutes_error(loc: &[&str], err_type: &str, msg: &str) -> AppError {
    AppError::validation_typed(loc, err_type, msg)
}

/// 요청 스키마와 같은 범위(5~240분).
fn check_max_cook_minutes(loc: &[&str], v: i64) -> AppResult<i64> {
    if v < 5 {
        return Err(max_cook_minutes_error(
            loc,
            "greater_than_equal",
            "Input should be greater than or equal to 5",
        ));
    }
    if v > 240 {
        return Err(max_cook_minutes_error(
            loc,
            "less_than_equal",
            "Input should be less than or equal to 240",
        ));
    }
    Ok(v)
}

/// 지금 고를 수 있는 후보와 그 후보로 만든 메뉴. 가구의 못 먹는 재료·`별로예요` 를 준 메뉴는 뺀다. 메뉴로
/// 만들 수 없는 후보(못 먹는 재료가 부재료에 걸리는 요리 등)도 뺀다 — 목록에 보인 요리는 모두 고를 수 있다.
fn pickable_candidates(
    ctx: &CatalogContext,
    cond: PickConditions,
) -> Vec<(DishCandidate, RecommendedMenu)> {
    let candidates = dish_candidates(
        &ctx.inventory,
        &CandidateOptions {
            selected_item_ids: &[],
            fridge_only: cond.fridge_only,
            max_cook_minutes: cond.max_cook_minutes,
            avoid: &ctx.avoid,
            history: &ctx.history,
            prioritize_expiring: true,
            style_preference: None,
        },
    );
    candidates
        .into_iter()
        .filter(|c| repeat_rank(&c.title, &ctx.history) < REPEAT_RANK_DISLIKED)
        .filter_map(|c| {
            let menu = catalog_picked_menu(&c, &ctx.inventory, &[], &ctx.avoid)?;
            // 냉장고 재료 전용이면 모자란 재료가 있는 요리는 내지 않는다
            if cond.fridge_only && !menu.missing_ingredients.is_empty() {
                return None;
            }
            Some((c, menu))
        })
        .collect()
}

async fn get_menu_candidates(
    State(state): State<AppState>,
    member: HouseholdMember,
    RawQuery(raw): RawQuery,
) -> AppResult<Json<MenuCandidatesResponse>> {
    let q = query_map(&raw);
    let limit = query_limit(&q, CANDIDATES_DEFAULT_LIMIT, CANDIDATES_MAX_LIMIT)?;
    let max_cook_minutes = match q.get("max_cook_minutes").map(|s| s.trim()) {
        None | Some("") => None,
        Some(raw) => {
            let v: i64 = raw.parse().map_err(|_| {
                AppError::validation_typed(
                    &["query", "max_cook_minutes"],
                    "int_parsing",
                    "Input should be a valid integer, unable to parse string as an integer",
                )
            })?;
            Some(check_max_cook_minutes(&["query", "max_cook_minutes"], v)?)
        }
    };
    let cond = PickConditions {
        fridge_only: query_bool(&q, "fridge_only")?,
        max_cook_minutes,
    };
    let mut tx = state.db.begin().await?;
    let ctx = load_catalog_context(&mut tx, member.household_id, &cond.request(), None).await?;
    tx.commit().await?;
    let candidates = pickable_candidates(&ctx, cond)
        .into_iter()
        .take(limit as usize)
        .map(|(c, menu)| MenuCandidate {
            title: c.title,
            dish_type: c.dish_type,
            minutes: c.minutes,
            owned_main: c.owned_main,
            missing_main: menu
                .missing_ingredients
                .into_iter()
                .map(|m| m.name)
                .collect(),
            owned_optional: c.owned_optional,
        })
        .collect();
    Ok(Json(MenuCandidatesResponse { candidates }))
}

// ---------------------------------------------------------------------------
// POST /households/{household_id}/menu-recommendations/from-catalog
// ---------------------------------------------------------------------------

/// 본문 `{ "titles": [..1~3개..], "fridge_only"?: bool, "max_cook_minutes"?: int }`.
fn parse_from_catalog(body: &Value) -> AppResult<(Vec<String>, PickConditions)> {
    let Some(obj) = body.as_object() else {
        return Err(AppError::validation_typed(
            &["body"],
            "model_attributes_type",
            "Input should be a valid dictionary or object to extract fields from",
        ));
    };
    let titles = match obj.get("titles") {
        None => {
            return Err(AppError::validation_typed(
                &["body", "titles"],
                "missing",
                "Field required",
            ));
        }
        Some(Value::Array(a)) => a,
        Some(_) => {
            return Err(AppError::validation_typed(
                &["body", "titles"],
                "list_type",
                "Input should be a valid list",
            ));
        }
    };
    if titles.is_empty() {
        return Err(AppError::validation_typed(
            &["body", "titles"],
            "too_short",
            "List should have at least 1 item after validation, not 0",
        ));
    }
    if titles.len() > FROM_CATALOG_MAX_TITLES {
        return Err(AppError::validation_typed(
            &["body", "titles"],
            "too_long",
            format!(
                "List should have at most {FROM_CATALOG_MAX_TITLES} items after validation, not {}",
                titles.len()
            ),
        ));
    }
    let mut out: Vec<String> = Vec::new();
    for (i, t) in titles.iter().enumerate() {
        let index = i.to_string();
        let loc = ["body", "titles", index.as_str()];
        let Some(s) = t.as_str() else {
            return Err(AppError::validation_typed(
                &loc,
                "string_type",
                "Input should be a valid string",
            ));
        };
        let s = s.trim();
        if s.is_empty() || s.chars().count() > 150 {
            return Err(AppError::validation_typed(
                &loc,
                "value_error",
                "메뉴 이름은 1~150자여야 합니다.",
            ));
        }
        if out.iter().any(|o| normalize_title(o) == normalize_title(s)) {
            return Err(AppError::validation_typed(
                &loc,
                "value_error",
                "같은 요리를 두 번 고를 수 없어요.",
            ));
        }
        out.push(s.to_string());
    }
    let fridge_only = match obj.get("fridge_only") {
        None | Some(Value::Null) => false,
        Some(Value::Bool(b)) => *b,
        Some(_) => {
            return Err(AppError::validation_typed(
                &["body", "fridge_only"],
                "bool_type",
                "Input should be a valid boolean",
            ));
        }
    };
    let max_cook_minutes = match obj.get("max_cook_minutes") {
        None | Some(Value::Null) => None,
        Some(v) => match v.as_i64() {
            Some(n) => Some(check_max_cook_minutes(&["body", "max_cook_minutes"], n)?),
            None => {
                return Err(AppError::validation_typed(
                    &["body", "max_cook_minutes"],
                    "int_type",
                    "Input should be a valid integer",
                ));
            }
        },
    };
    Ok((
        out,
        PickConditions {
            fridge_only,
            max_cook_minutes,
        },
    ))
}

async fn create_from_catalog(
    _rl: MenuCatalogRateLimit,
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<Response> {
    let (titles, cond) = parse_from_catalog(&body)?;
    let household_id = member.household_id;
    let user_id = member.user.id;
    let request = cond.request();

    // 같은 가구의 동시 요청이 하루 상한 확인과 넣기 사이에 끼어들지 않게 한다(추천 생성과 같은 프로세스 안 잠금)
    let lock = state.ai.household_lock(household_id);
    let _guard = lock.lock().await;
    let mut tx = state.db.begin().await?;
    // 하루 상한은 기존 열(`model_name`·`created_at`)로 센다
    let (start, end) = kst_today_bounds_utc();
    let used = tx
        .fetch_all(
            "SELECT id FROM menu_recommendations WHERE household_id = $1 AND created_at >= $2 \
             AND created_at < $3 AND model_name = $4",
            params![household_id, start, end, CATALOG_MODEL_NAME],
        )
        .await?
        .len() as i64;
    if used >= CATALOG_DAILY_LIMIT_PER_HOUSEHOLD {
        return Err(AppError::new(
            "CATALOG_DAILY_LIMIT_REACHED",
            format!(
                "직접 고르기는 하루 {CATALOG_DAILY_LIMIT_PER_HOUSEHOLD}번까지 할 수 있어요. 내일 다시 이용해 주세요."
            ),
            429,
        )
        .with_details(json!({
            "daily_limit": CATALOG_DAILY_LIMIT_PER_HOUSEHOLD,
            "used_today": used,
        })));
    }

    let ctx = load_catalog_context(&mut tx, household_id, &request, None).await?;
    let mut pickable = pickable_candidates(&ctx, cond);
    let mut menus: Vec<RecommendedMenu> = Vec::new();
    for (i, title) in titles.iter().enumerate() {
        let key = normalize_title(title);
        let Some(pos) = pickable
            .iter()
            .position(|(c, _)| normalize_title(&c.title) == key)
        else {
            let index = i.to_string();
            return Err(AppError::validation_typed(
                &["body", "titles", index.as_str()],
                "value_error",
                "지금 냉장고로 만들 수 있는 요리 후보에 없는 이름이에요. 후보를 새로 불러온 뒤 다시 골라 주세요.",
            ));
        };
        let (_, mut menu) = pickable.remove(pos);
        attach_cached_link(&state, &mut menu);
        menus.push(menu);
    }
    let output = AgentOutput {
        fridge_only: cond.fridge_only,
        ..AgentOutput::with_menus(NEUTRAL_REGION, menus)
    };
    validate_for_storage(&output, None)?;

    // 실행 요약(운영자 전용): 수치만
    let trace = RunTrace::new();
    trace.set_pipeline(CATALOG_MODEL_NAME);
    trace.stage("from_catalog");
    trace.set_inventory(ctx.inventory.len(), 0, 0);
    trace.set_catalog_candidates(pickable.len() + output.menus.len());
    trace.set_catalog_menus(output.menus.len(), 0);
    let request_id = current_request_id();
    let trace_json = trace.build(&TraceOutcome {
        request_id: request_id.as_deref(),
        menus_returned: Some(output.menus.len()),
        error_code: None,
    });
    let mut context = request.to_json_without_coordinates();
    if let Some(o) = context.as_object_mut() {
        o.insert("source".into(), json!(CATALOG_MODEL_NAME));
    }
    let record_id = tx
        .insert_returning_id(
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, \
             model_name, created_at, status, progress_stage, trace_json) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9) RETURNING id",
            params![
                household_id,
                user_id,
                python_json_dumps(&context),
                output.to_json_string(),
                CATALOG_MODEL_NAME,
                utc_now(),
                "SUCCEEDED",
                "완료",
                trace_json
            ],
        )
        .await?;
    let titles: Vec<&str> = output.menus.iter().map(|m| m.title.as_str()).collect();
    record_activity(
        &mut tx,
        household_id,
        user_id,
        "MENU_RECOMMENDATION",
        record_id,
        "CREATED",
        Some(json!({
            "model_name": CATALOG_MODEL_NAME,
            "menu_titles": titles,
            "resolved_region": NEUTRAL_REGION,
            "fridge_only": output.fridge_only,
            "selected_item_count": 0,
            "provider_preference": Value::Null,
            "source": "from_catalog",
        })),
    )
    .await?;
    let rec = get_recommendation_or_404(&mut tx, household_id, record_id).await?;
    let feedback = load_feedback_for_rows(&mut tx, household_id, &[&rec]).await?;
    tx.commit().await?;
    Ok(created(to_response(
        &rec,
        Some(member.user.nickname.clone()),
        None,
        &feedback,
    )))
}

// ---------------------------------------------------------------------------
// POST /households/{household_id}/menu-recommendations/{rid}/menus/{index}/replace
// ---------------------------------------------------------------------------

/// 저장된 결과의 `replaced_titles` (없거나 형식이 틀리면 빈 목록 — 이 기능 전에 저장된 추천).
fn stored_replaced_titles(result: &Value) -> Vec<String> {
    result
        .get(REPLACED_TITLES_KEY)
        .and_then(Value::as_array)
        .map(|a| {
            a.iter()
                .filter_map(|v| v.as_str().map(String::from))
                .collect()
        })
        .unwrap_or_default()
}

/// 저장된 결과의 바꾼 횟수(키가 없으면 `replaced_titles` 수).
fn stored_replace_count(result: &Value, replaced: &[String]) -> usize {
    result
        .get(REPLACE_COUNT_KEY)
        .and_then(Value::as_u64)
        .map(|n| n as usize)
        .unwrap_or(replaced.len())
}

/// 저장된 요청 조건(읽을 수 없으면 — 예전 추천 — 결과에 남은 조건만으로 만든다).
fn stored_request(row: &RecRow, output: &AgentOutput) -> MenuRecommendationRequest {
    serde_json::from_str::<Value>(&row.request_context_json)
        .ok()
        .and_then(|v| MenuRecommendationRequest::from_value(&v).ok())
        .unwrap_or_else(|| MenuRecommendationRequest {
            fridge_only: output.fridge_only,
            selected_item_ids: output.selected_item_ids.clone(),
            ..MenuRecommendationRequest::default()
        })
}

/// 바꿀 요리 하나를 고른다(결정적): AI 경로와 같은 후보 고르기에, 이 추천에서 이미 보인 이름
/// (`shown` — 바꾸는 메뉴와 앞서 바꿔 내보낸 메뉴)은 `별로예요` 를 준 메뉴처럼 다뤄 쓰지 않는다. 남은 메뉴
/// (`kept`)와 겹치는 요리도 쓰지 않는다.
fn pick_replacement(
    ctx: &CatalogContext,
    request: &MenuRecommendationRequest,
    kept: &[RecommendedMenu],
    shown: &[String],
) -> Option<RecommendedMenu> {
    let mut history = ctx.history.clone();
    history.disliked_titles.extend(shown.iter().cloned());
    let candidates = dish_candidates(
        &ctx.inventory,
        &CandidateOptions {
            selected_item_ids: &request.selected_item_ids,
            fridge_only: request.fridge_only,
            max_cook_minutes: request.max_cook_minutes,
            avoid: &ctx.avoid,
            history: &history,
            prioritize_expiring: request.prioritize_expiring,
            style_preference: request.style_preference.as_deref(),
        },
    );
    catalog_fill_menus(
        &candidates,
        &ctx.inventory,
        &request.selected_item_ids,
        &ctx.avoid,
        &history,
        kept,
        1,
    )
    .into_iter()
    .next()
}

/// 저장된 실행 요약에 바꾼 횟수(수치만)를 적는다. 요약이 없거나 읽을 수 없으면 그 수치만 담아 만든다.
fn trace_with_replaced(trace_json: Option<String>, replaced: usize) -> String {
    let mut v = trace_json
        .and_then(|t| serde_json::from_str::<Value>(&t).ok())
        .filter(Value::is_object)
        .unwrap_or_else(|| json!({}));
    v["replaced"] = json!(replaced);
    v.to_string()
}

fn not_succeeded() -> AppError {
    AppError::new(
        "MENU_RECOMMENDATION_NOT_SUCCEEDED",
        "완료된 추천의 메뉴만 바꿀 수 있어요.",
        409,
    )
}

async fn replace_menu(
    _rl: MenuCatalogRateLimit,
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_hh, recommendation_id, menu_index)): ApiPath<(i64, i64, i64)>,
    body: Bytes,
) -> AppResult<Response> {
    // Phase 272: 선택 본문 `{"expected_title": "…"}` — 없으면 예전과 같다
    let expected_title = expected_title_from_optional_body(&body)?;
    let household_id = member.household_id;
    let user_id = member.user.id;
    let mut tx = state.db.begin().await?;
    // 같은 가구의 동시 바꾸기를 직렬화한다(PostgreSQL). 아래 `UPDATE` 의 비교 조건이 마지막 안전망이다.
    lock_household(&mut tx, household_id, HouseholdLockScope::MenuReplace).await?;
    let rec = get_recommendation_or_404(&mut tx, household_id, recommendation_id).await?;
    if rec.status() != "SUCCEEDED" {
        return Err(not_succeeded());
    }
    let output = AgentOutput::from_json_str(&rec.result_json)
        .unwrap_or_else(|_| AgentOutput::with_menus(NEUTRAL_REGION, vec![]));
    let menu_not_found = || {
        AppError::new(
            "MENU_NOT_FOUND",
            "추천 결과에서 해당 메뉴를 찾을 수 없습니다.",
            404,
        )
    };
    let index = usize::try_from(menu_index)
        .ok()
        .filter(|i| *i < output.menus.len())
        .ok_or_else(menu_not_found)?;
    // Phase 272: 화면의 메뉴와 다른 메뉴를 바꾸지 않는다 (아무것도 바꾸기 전에 확인)
    ensure_expected_title(expected_title.as_deref(), &output.menus[index].title)?;
    let mut result: Value = serde_json::from_str(&rec.result_json).map_err(|_| menu_not_found())?;
    // 저장된 글의 메뉴 배열이 읽은 메뉴와 어긋나면(생기지 않아야 한다) 읽은 결과로 다시 만든다(덧붙인 키는 옮긴다)
    if result["menus"].as_array().map(Vec::len) != Some(output.menus.len()) {
        let mut rebuilt = serde_json::to_value(&output).map_err(|_| menu_not_found())?;
        for key in ["route", REPLACED_TITLES_KEY, REPLACE_COUNT_KEY] {
            if let Some(v) = result.get(key) {
                rebuilt[key] = v.clone();
            }
        }
        result = rebuilt;
    }
    let mut replaced_titles = stored_replaced_titles(&result);
    let replace_count = stored_replace_count(&result, &replaced_titles);
    if replace_count >= MENU_REPLACE_MAX_PER_RECOMMENDATION {
        return Err(AppError::new(
            "MENU_REPLACE_LIMIT_REACHED",
            "이 추천에서는 더 바꿀 수 없어요. 새로 추천받아 주세요.",
            409,
        ));
    }

    let request = stored_request(&rec, &output);
    let ctx = load_catalog_context(&mut tx, household_id, &request, Some(rec.id)).await?;
    let old_title = output.menus[index].title.clone();
    let kept: Vec<RecommendedMenu> = output
        .menus
        .iter()
        .enumerate()
        .filter(|(i, _)| *i != index)
        .map(|(_, m)| m.clone())
        .collect();
    let mut shown = replaced_titles.clone();
    shown.push(old_title.clone());
    let Some(mut menu) = pick_replacement(&ctx, &request, &kept, &shown) else {
        return Err(AppError::new(
            "NO_REPLACEMENT",
            "바꿀 만한 다른 요리를 찾지 못했어요.",
            409,
        ));
    };
    attach_cached_link(&state, &mut menu);
    let new_title = menu.title.clone();

    // 그 자리만 바꾼다 — 다른 메뉴·덧붙인 키(`route`)는 저장된 글 그대로 둔다
    result["menus"][index] = serde_json::to_value(&menu).map_err(|_| menu_not_found())?;
    replaced_titles.push(truncate_chars(&old_title, 150));
    let replace_count = replace_count + 1;
    result[REPLACED_TITLES_KEY] = json!(replaced_titles);
    result[REPLACE_COUNT_KEY] = json!(replace_count);
    let new_json = result.to_string();
    // 바꾼 결과가 다시 읽히는지 확인한다(읽히지 않는 글은 저장하지 않는다)
    let reread = AgentOutput::from_json_str(&new_json).map_err(|_| menu_not_found())?;
    validate_for_storage(&reread, Some(rec.id))?;

    let trace_json: Option<String> = tx
        .fetch_one(
            "SELECT trace_json FROM menu_recommendations WHERE id = $1",
            params![rec.id],
        )
        .await?
        .get("trace_json")?;
    // 읽은 뒤 다른 요청이 결과를 바꿨으면(SQLite 등 잠금이 없는 곳) 덮어쓰지 않는다
    let updated = tx
        .execute(
            "UPDATE menu_recommendations SET result_json = $1, trace_json = $2 \
             WHERE id = $3 AND result_json = $4 AND (status = 'SUCCEEDED' OR status IS NULL)",
            params![
                new_json,
                trace_with_replaced(trace_json, replace_count),
                rec.id,
                rec.result_json.clone()
            ],
        )
        .await?;
    if updated == 0 {
        tx.rollback().await?;
        return Err(AppError::new(
            "MENU_REPLACE_CONFLICT",
            "다른 변경과 겹쳤어요. 잠시 후 다시 시도해 주세요.",
            409,
        ));
    }

    // Phase 270: 바꾼 메뉴를 `별로예요` 로 적지 않는다 — 오늘만 다른 것을 원한 것일 수 있고, 적으면 60일 동안
    // 가구 전체 추천에서 빠지며 되돌릴 방법도 없다. 같은 추천 안에서는 `replaced_titles` 가 다시 나오지 않게 막는다.
    record_activity(
        &mut tx,
        household_id,
        user_id,
        "MENU_RECOMMENDATION",
        rec.id,
        "UPDATED",
        Some(json!({
            "source": "menu_replace",
            "menu_index": menu_index,
            "replaced_title": old_title,
            "menu_title": new_title,
            "replace_count": replace_count,
        })),
    )
    .await?;

    // 단건 조회와 같은 모양으로 돌려준다(사용량 요약은 저장된 기록을 읽을 뿐 AI 를 부르지 않는다)
    let row = tx
        .fetch_one(
            &format!("SELECT {REC_COLUMNS} FROM menu_recommendations WHERE id = $1"),
            params![rec.id],
        )
        .await?;
    let rec = RecRow::from_row(&row)?;
    let nickname = load_nicknames(&mut tx, std::slice::from_ref(&rec))
        .await?
        .remove(&rec.requested_by);
    let summary = crate::ai::quota::summarize_usage(&mut tx, &[rec.id])
        .await?
        .remove(&rec.id);
    let feedback: HashMap<String, String> =
        load_feedback_for_rows(&mut tx, household_id, &[&rec]).await?;
    tx.commit().await?;
    Ok(Json(to_response(&rec, nickname, summary, &feedback)).into_response())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn from_catalog_body_rules() {
        assert!(parse_from_catalog(&json!([])).is_err());
        assert!(parse_from_catalog(&json!({})).is_err());
        assert!(parse_from_catalog(&json!({"titles": "김치찌개"})).is_err());
        assert!(parse_from_catalog(&json!({"titles": []})).is_err());
        assert!(parse_from_catalog(&json!({"titles": ["a", "b", "c", "d"]})).is_err());
        assert!(parse_from_catalog(&json!({"titles": [1]})).is_err());
        assert!(parse_from_catalog(&json!({"titles": [" "]})).is_err());
        assert!(parse_from_catalog(&json!({"titles": ["김치찌개", "김치 찌개"]})).is_err());
        assert!(parse_from_catalog(&json!({"titles": ["a"], "max_cook_minutes": 4})).is_err());
        assert!(parse_from_catalog(&json!({"titles": ["a"], "fridge_only": "yes"})).is_err());
        let (titles, cond) = parse_from_catalog(
            &json!({"titles": [" 김치찌개 ", "계란말이"], "fridge_only": true, "max_cook_minutes": 30}),
        )
        .unwrap();
        assert_eq!(titles, ["김치찌개", "계란말이"]);
        assert_eq!(
            cond,
            PickConditions {
                fridge_only: true,
                max_cook_minutes: Some(30)
            }
        );
    }

    #[test]
    fn replaced_titles_and_trace_note_tolerate_old_rows() {
        // 이 기능 전에 저장된 추천: 키가 없다
        let old = json!({"menus": []});
        assert!(stored_replaced_titles(&old).is_empty());
        assert_eq!(stored_replace_count(&old, &[]), 0);
        let bad = json!({"replaced_titles": "x", "replace_count": "y"});
        assert!(stored_replaced_titles(&bad).is_empty());
        assert_eq!(stored_replace_count(&bad, &[]), 0);
        let v: Value = serde_json::from_str(&trace_with_replaced(None, 1)).unwrap();
        assert_eq!(v, json!({"replaced": 1}));
        let v: Value = serde_json::from_str(&trace_with_replaced(
            Some(r#"{"pipeline":"fast"}"#.into()),
            3,
        ))
        .unwrap();
        assert_eq!(v, json!({"pipeline": "fast", "replaced": 3}));
    }
}
