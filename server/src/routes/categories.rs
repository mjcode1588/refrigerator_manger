//! `app/api/routers/categories.py` 포팅 — 가구별 카테고리 CRUD.

use std::collections::{HashMap, HashSet};
use std::sync::LazyLock;

use axum::extract::State;
use axum::http::StatusCode;
use axum::routing::{get, patch};
use axum::{Json, Router};
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::json;

use crate::auth::HouseholdMember;
use crate::db::DbKind;
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiPath, ApiQuery};
use crate::params;
use crate::routes::items::common::{
    QueryMap, blank_to_none, check_opt_len, check_sort_order, line_text, opt_line_text, present,
};
use crate::services::activity::record_activity;
use crate::services::categories::{
    HouseholdCategory, ensure_default_categories, generate_custom_category_code,
};
use crate::services::household_lock::{HouseholdLockScope, lock_household};
use crate::state::AppState;
use crate::text::fold_key;
use crate::time::utc_now;

pub fn router() -> Router<AppState> {
    Router::new()
        .route(
            "/households/{household_id}/categories",
            get(list_categories).post(create_category),
        )
        .route(
            "/households/{household_id}/categories/{category_id}",
            patch(update_category).delete(delete_category),
        )
}

static HEX_COLOR_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^#[0-9A-Fa-f]{6}$").unwrap());

#[derive(Debug, Serialize)]
pub struct CategoryResponse {
    pub id: i64,
    pub household_id: i64,
    pub code: String,
    pub name: String,
    pub icon: Option<String>,
    pub color_hex: Option<String>,
    pub sort_order: i64,
    pub is_default: bool,
}

impl From<&HouseholdCategory> for CategoryResponse {
    fn from(c: &HouseholdCategory) -> Self {
        CategoryResponse {
            id: c.id,
            household_id: c.household_id,
            code: c.code.clone(),
            name: c.name.clone(),
            icon: c.icon.clone(),
            color_hex: c.color_hex.clone(),
            sort_order: c.sort_order,
            is_default: c.is_default,
        }
    }
}

/// `_normalize_color_hex`: 공백→None, `#RRGGBB` 검증 후 대문자화.
fn normalize_color_hex(v: Option<String>) -> AppResult<Option<String>> {
    match blank_to_none(v) {
        None => Ok(None),
        Some(c) => {
            if !HEX_COLOR_RE.is_match(&c) {
                return Err(AppError::validation(
                    &["body", "color_hex"],
                    "Value error, color_hex must be in #RRGGBB format",
                ));
            }
            Ok(Some(c.to_uppercase()))
        }
    }
}

#[derive(Debug, Deserialize)]
pub struct CreateCategoryRequest {
    name: String,
    #[serde(default)]
    icon: Option<String>,
    #[serde(default)]
    color_hex: Option<String>,
    #[serde(default)]
    sort_order: Option<i64>,
}

impl CreateCategoryRequest {
    fn validate(mut self) -> AppResult<Self> {
        self.name = line_text(&["body", "name"], &self.name, 1, 50)?;
        self.icon = opt_line_text(&["body", "icon"], self.icon, 50)?;
        self.color_hex = normalize_color_hex(self.color_hex)?;
        check_opt_len(&["body", "color_hex"], self.color_hex.as_deref(), 0, 16)?;
        if let Some(s) = self.sort_order {
            check_sort_order(&["body", "sort_order"], s)?;
        }
        Ok(self)
    }
}

#[derive(Debug, Deserialize)]
pub struct UpdateCategoryRequest {
    #[serde(default)]
    name: Option<String>,
    #[serde(default, deserialize_with = "present")]
    icon: Option<Option<String>>,
    #[serde(default, deserialize_with = "present")]
    color_hex: Option<Option<String>>,
    #[serde(default)]
    sort_order: Option<i64>,
}

impl UpdateCategoryRequest {
    fn validate(mut self) -> AppResult<Self> {
        if let Some(n) = &self.name {
            self.name = Some(line_text(&["body", "name"], n, 1, 50)?);
        }
        if let Some(icon) = self.icon.take() {
            self.icon = Some(opt_line_text(&["body", "icon"], icon, 50)?);
        }
        if let Some(color) = self.color_hex.take() {
            let color = normalize_color_hex(color)?;
            check_opt_len(&["body", "color_hex"], color.as_deref(), 0, 16)?;
            self.color_hex = Some(color);
        }
        if let Some(s) = self.sort_order {
            check_sort_order(&["body", "sort_order"], s)?;
        }
        Ok(self)
    }
}

/// 카테고리 유니크 제약(`household_id, code`) 위반을 `409` 로 바꾼다 (Phase 60). 가구 단위 잠금으로
/// 동시 생성은 직렬화되지만, 잠금 밖 경로(기본 카테고리 시드 등)와 겹친 경우에도 `500` 이 되지 않게 한다.
fn map_category_conflict(err: AppError) -> AppError {
    if err.is_unique_violation() {
        AppError::new(
            "CATEGORY_CONFLICT",
            "다른 요청과 겹쳐 카테고리를 저장하지 못했습니다. 다시 시도해 주세요.",
            409,
        )
    } else {
        err
    }
}

async fn list_categories(
    State(state): State<AppState>,
    member: HouseholdMember,
) -> AppResult<Json<Vec<CategoryResponse>>> {
    let mut tx = state.db.begin().await?;
    let (categories, _) = ensure_default_categories(&mut tx, member.household_id).await?;
    tx.commit().await?;
    Ok(Json(
        categories.iter().map(CategoryResponse::from).collect(),
    ))
}

/// 가구당 카테고리 수 상한 (Phase 128, 기본 카테고리 포함).
pub const MAX_CATEGORIES_PER_HOUSEHOLD: i64 = 100;

async fn create_category(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(body): ApiJson<CreateCategoryRequest>,
) -> AppResult<(StatusCode, Json<CategoryResponse>)> {
    let body = body.validate()?;
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    // Phase 60: 이름 중복 검사·코드 생성은 목록을 읽고 판단하므로 가구 단위 잠금으로 직렬화한다.
    lock_household(&mut tx, household_id, HouseholdLockScope::Categories).await?;
    let (categories, _) = ensure_default_categories(&mut tx, household_id).await?;
    // Phase 128: 가구당 카테고리 수 상한 (기본 카테고리 포함 — 기본도 이름·순서를 바꾸거나 지울 수 있어 똑같이 센다)
    if categories.len() as i64 >= MAX_CATEGORIES_PER_HOUSEHOLD {
        return Err(AppError::new(
            "CATEGORY_LIMIT_REACHED",
            format!(
                "카테고리는 가구당 최대 {MAX_CATEGORIES_PER_HOUSEHOLD}개까지 만들 수 있습니다. 쓰지 않는 카테고리를 정리한 뒤 다시 시도해 주세요."
            ),
            409,
        ));
    }
    let existing_codes: HashSet<String> = categories.iter().map(|c| c.code.clone()).collect();
    // Phase 109: 정규화·대소문자 무시 비교 (`Snack`·`snack`, 정규화 전 저장된 NFD 이름 포함)
    let name_key = fold_key(&body.name);
    if categories.iter().any(|c| fold_key(&c.name) == name_key) {
        return Err(AppError::new(
            "CATEGORY_NAME_DUPLICATE",
            "이미 같은 이름의 카테고리가 존재합니다.",
            409,
        ));
    }
    let next_order = body.sort_order.unwrap_or_else(|| {
        let next = categories.iter().map(|c| c.sort_order).max().unwrap_or(-1) + 1;
        next.min(i64::from(i32::MAX))
    });
    let code = generate_custom_category_code(&existing_codes)?;
    let icon = body.icon.clone().unwrap_or_else(|| "label".to_string());
    let color = body
        .color_hex
        .clone()
        .unwrap_or_else(|| "#00685F".to_string());
    let now = utc_now();
    let id = tx
        .insert_returning_id(
            "INSERT INTO household_categories (household_id, code, name, icon, color_hex, sort_order, is_default, created_at, updated_at) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9) RETURNING id",
            params![household_id, &code, &body.name, &icon, &color, next_order, false, now, now],
        )
        .await
        .map_err(map_category_conflict)?;
    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "CATEGORY",
        id,
        "CREATED",
        Some(json!({"code": code, "name": body.name})),
    )
    .await?;
    tx.commit().await?;
    Ok((
        StatusCode::CREATED,
        Json(CategoryResponse {
            id,
            household_id,
            code,
            name: body.name,
            icon: Some(icon),
            color_hex: Some(color),
            sort_order: next_order,
            is_default: false,
        }),
    ))
}

async fn update_category(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, category_id)): ApiPath<(i64, i64)>,
    ApiJson(body): ApiJson<UpdateCategoryRequest>,
) -> AppResult<Json<CategoryResponse>> {
    let body = body.validate()?;
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    // Phase 60: 이름 중복 검사·코드 생성은 목록을 읽고 판단하므로 가구 단위 잠금으로 직렬화한다.
    lock_household(&mut tx, household_id, HouseholdLockScope::Categories).await?;
    let (categories, _) = ensure_default_categories(&mut tx, household_id).await?;
    let Some(original) = categories.iter().find(|c| c.id == category_id) else {
        return Err(AppError::not_found(
            "CATEGORY_NOT_FOUND",
            "카테고리를 찾을 수 없습니다.",
        ));
    };
    let mut target = original.clone();

    if let Some(name) = &body.name
        && *name != target.name
    {
        let name_key = fold_key(name);
        if categories
            .iter()
            .any(|c| c.id != category_id && fold_key(&c.name) == name_key)
        {
            return Err(AppError::new(
                "CATEGORY_NAME_DUPLICATE",
                "이미 같은 이름의 카테고리가 존재합니다.",
                409,
            ));
        }
        target.name = name.clone();
    }
    if let Some(icon) = &body.icon {
        target.icon = icon.clone();
    }
    if let Some(color) = &body.color_hex {
        target.color_hex = color.clone();
    }
    if let Some(order) = body.sort_order {
        target.sort_order = order;
    }

    // SQLAlchemy 는 값이 실제로 바뀐 경우에만 UPDATE(+updated_at) 를 실행한다.
    let changed = target.name != original.name
        || target.icon != original.icon
        || target.color_hex != original.color_hex
        || target.sort_order != original.sort_order;
    if changed {
        tx.execute(
            "UPDATE household_categories SET name = $1, icon = $2, color_hex = $3, sort_order = $4, updated_at = $5 \
             WHERE id = $6",
            params![
                &target.name,
                &target.icon,
                &target.color_hex,
                target.sort_order,
                utc_now(),
                target.id
            ],
        )
        .await
        .map_err(map_category_conflict)?;
        // Phase 60: 바뀐 것이 없는 수정은 활동 기록을 남기지 않는다.
        record_activity(
            &mut tx,
            household_id,
            member.user.id,
            "CATEGORY",
            target.id,
            "UPDATED",
            Some(json!({"code": target.code, "name": target.name})),
        )
        .await?;
    }
    tx.commit().await?;
    Ok(Json(CategoryResponse::from(&target)))
}

async fn delete_category(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, category_id)): ApiPath<(i64, i64)>,
    ApiQuery(query): ApiQuery<HashMap<String, String>>,
) -> AppResult<Json<serde_json::Value>> {
    let query = QueryMap(query);
    let move_to_code = query.string("move_to_code", Some(30))?;
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    // Phase 63: 카테고리 가구 잠금으로 삭제·생성·수정을 직렬화한다.
    lock_household(&mut tx, household_id, HouseholdLockScope::Categories).await?;
    let (categories, _) = ensure_default_categories(&mut tx, household_id).await?;
    let Some(target) = categories.iter().find(|c| c.id == category_id).cloned() else {
        return Err(AppError::not_found(
            "CATEGORY_NOT_FOUND",
            "카테고리를 찾을 수 없습니다.",
        ));
    };
    if categories.len() <= 1 {
        return Err(AppError::new(
            "LAST_CATEGORY_CANNOT_DELETE",
            "최소 1개 이상의 카테고리는 유지해야 합니다.",
            400,
        ));
    }
    let remaining: Vec<&HouseholdCategory> =
        categories.iter().filter(|c| c.id != category_id).collect();
    let remaining_codes: HashSet<&str> = remaining.iter().map(|c| c.code.as_str()).collect();

    let resolved = match move_to_code.as_deref().map(str::trim) {
        Some(code) if !code.is_empty() => {
            let code = code.to_uppercase();
            if !remaining_codes.contains(code.as_str()) {
                return Err(AppError::new(
                    "INVALID_MOVE_TARGET",
                    "이관할 대상 카테고리를 찾을 수 없습니다.",
                    400,
                ));
            }
            code
        }
        _ => {
            if remaining_codes.contains("ETC") {
                "ETC".to_string()
            } else {
                remaining[0].code.clone()
            }
        }
    };

    let now = utc_now();
    // Phase 63: `냉장고에 넣기`와 같은 순서(장보기 행 → 품목 행, 각각 id 순)로 잠근 뒤 일괄 수정한다.
    // 일괄 `UPDATE` 는 행을 훑는 순서대로 잠가 순서가 보장되지 않으므로 PostgreSQL 에서는 먼저
    // `ORDER BY id FOR UPDATE` 로 잠근다 (전역 잠금 순서는 `services::household_lock` 모듈 설명).
    if tx.kind() == DbKind::Postgres {
        for table in ["shopping_items", "items"] {
            tx.execute(
                &format!(
                    "SELECT id FROM {table} WHERE household_id = $1 AND category = $2 ORDER BY id FOR UPDATE"
                ),
                params![household_id, &target.code],
            )
            .await?;
        }
    }
    tx.execute(
        "UPDATE shopping_items SET category = $1, updated_at = $2 WHERE household_id = $3 AND category = $4",
        params![&resolved, now, household_id, &target.code],
    )
    .await?;
    tx.execute(
        "UPDATE items SET category = $1, updated_at = $2 WHERE household_id = $3 AND category = $4",
        params![&resolved, now, household_id, &target.code],
    )
    .await?;
    tx.execute(
        "DELETE FROM household_categories WHERE id = $1",
        params![target.id],
    )
    .await?;
    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "CATEGORY",
        category_id,
        "DELETED",
        Some(json!({
            "code": target.code,
            "name": target.name,
            "move_to_code": resolved,
        })),
    )
    .await?;
    tx.commit().await?;
    Ok(Json(json!({"status": "ok", "moved_to_code": resolved})))
}
