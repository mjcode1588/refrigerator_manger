//! `app/api/routers/shopping_items.py` 포팅 (가구 공유 장보기 목록).
//!
//! - `GET    /households/{household_id}/shopping-items`
//! - `POST   /households/{household_id}/shopping-items`
//! - `PATCH  /households/{household_id}/shopping-items/{shopping_item_id}` (구매/구매취소 포함)
//! - `DELETE /households/{household_id}/shopping-items/{shopping_item_id}`
//! - `POST   /households/{household_id}/shopping-items/clear-purchased`
//! - `POST   /households/{household_id}/shopping-items/move-to-inventory`

use std::cmp::Reverse;
use std::collections::HashSet;

use axum::extract::State;
use axum::http::StatusCode;
use axum::routing::{get, patch, post};
use axum::{Json, Router};
use chrono::{DateTime, NaiveDate, Utc};
use rust_decimal::Decimal;
use rust_decimal::prelude::ToPrimitive;
use serde::Serialize;
use serde_json::{Value, json};

use crate::auth::HouseholdMember;
use crate::db::{DbKind, Row, Tx};
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiPath};
use crate::params;
use crate::routes::diagnostics::pyval::{self, Body};
use crate::routes::items::common::quantity_rule;
use crate::services::activity::record_activity;
use crate::services::categories::{
    lock_categories_shared, validate_category_code, validate_category_code_or_default,
};
use crate::services::household_lock::{
    HouseholdLockScope, for_update_suffix, key_share_suffix, lock_household,
};
use crate::state::AppState;
use crate::time::utc_now;

const EXPIRY_TYPES: &[&str] = &["USE_BY", "BEST_BEFORE", "NONE"];
const MERGE_UNIT_MISMATCH_MSG: &str = "단위가 달라 기존 품목에 합칠 수 없습니다.";

pub fn router() -> Router<AppState> {
    Router::new()
        .route(
            "/households/{household_id}/shopping-items",
            get(list_shopping_items).post(create_shopping_item),
        )
        .route(
            "/households/{household_id}/shopping-items/clear-purchased",
            post(clear_purchased_shopping_items),
        )
        .route(
            "/households/{household_id}/shopping-items/move-to-inventory",
            post(move_shopping_items_to_inventory),
        )
        .route(
            "/households/{household_id}/shopping-items/{shopping_item_id}",
            patch(update_shopping_item).delete(delete_shopping_item),
        )
}

// ---------------------------------------------------------------------------
// 모델 / 응답
// ---------------------------------------------------------------------------

const SHOPPING_SELECT: &str = "SELECT s.id, s.household_id, s.name, s.category, s.quantity, s.unit, s.memo, \
     s.is_purchased, s.purchased_by, s.purchased_at, s.created_by, s.updated_by, s.created_at, s.updated_at, \
     u.nickname AS purchased_by_nickname \
     FROM shopping_items s LEFT JOIN users u ON u.id = s.purchased_by";

#[derive(Debug, Clone)]
struct ShoppingItem {
    id: i64,
    household_id: i64,
    name: String,
    category: String,
    quantity: Decimal,
    unit: String,
    memo: Option<String>,
    is_purchased: bool,
    purchased_by: Option<i64>,
    purchased_at: Option<DateTime<Utc>>,
    created_by: i64,
    updated_by: i64,
    created_at: DateTime<Utc>,
    updated_at: DateTime<Utc>,
    purchased_by_nickname: Option<String>,
}

impl ShoppingItem {
    fn from_row(r: &Row) -> AppResult<Self> {
        Ok(ShoppingItem {
            id: r.get("id")?,
            household_id: r.get("household_id")?,
            name: r.get("name")?,
            category: r.get("category")?,
            quantity: r.get("quantity")?,
            unit: r.get("unit")?,
            memo: r.get("memo")?,
            is_purchased: r.get("is_purchased")?,
            purchased_by: r.get("purchased_by")?,
            purchased_at: r.get("purchased_at")?,
            created_by: r.get("created_by")?,
            updated_by: r.get("updated_by")?,
            created_at: r.get("created_at")?,
            updated_at: r.get("updated_at")?,
            purchased_by_nickname: r.get("purchased_by_nickname")?,
        })
    }

    fn to_response(&self) -> ShoppingItemResponse {
        ShoppingItemResponse {
            id: self.id,
            household_id: self.household_id,
            name: self.name.clone(),
            category: self.category.clone(),
            quantity: decimal_to_f64(self.quantity),
            unit: self.unit.clone(),
            memo: self.memo.clone(),
            is_purchased: self.is_purchased,
            purchased_by: self.purchased_by,
            purchased_by_nickname: self.purchased_by.and(self.purchased_by_nickname.clone()),
            purchased_at: self.purchased_at,
            created_by: self.created_by,
            created_at: self.created_at,
            updated_at: self.updated_at,
        }
    }
}

#[derive(Serialize)]
struct ShoppingItemResponse {
    id: i64,
    household_id: i64,
    name: String,
    category: String,
    quantity: f64,
    unit: String,
    memo: Option<String>,
    is_purchased: bool,
    purchased_by: Option<i64>,
    purchased_by_nickname: Option<String>,
    #[serde(with = "crate::time::serde_dt_opt")]
    purchased_at: Option<DateTime<Utc>>,
    created_by: i64,
    #[serde(with = "crate::time::serde_dt")]
    created_at: DateTime<Utc>,
    #[serde(with = "crate::time::serde_dt")]
    updated_at: DateTime<Utc>,
}

#[derive(Serialize)]
struct ClearPurchasedResponse {
    deleted_count: i64,
}

#[derive(Serialize)]
struct MoveToInventoryResponse {
    moved_count: i64,
    created_item_ids: Vec<i64>,
    /// Phase 38: 기존 품목에 묶음으로 합친 품목 id (요청 순서, 중복 제거)
    merged_item_ids: Vec<i64>,
}

/// Python `float(Decimal)`
fn decimal_to_f64(d: Decimal) -> f64 {
    d.to_string()
        .parse::<f64>()
        .unwrap_or_else(|_| d.to_f64().unwrap_or(0.0))
}

/// 가구당 장보기 항목 수 상한 (Phase 91, 구매 완료 포함).
pub const MAX_SHOPPING_ITEMS_PER_HOUSEHOLD: i64 = 500;

/// 장보기 항목을 `adding` 개 더 넣을 수 있는지 확인한다 (넘으면 `409 SHOPPING_LIMIT_REACHED`, Phase 91).
///
/// 같은 가구의 동시 추가가 서로의 미커밋 행을 못 보고 상한을 넘기지 않도록, 호출 전에
/// `HouseholdLockScope::Shopping` 배타 잠금을 잡아야 한다(카테고리 공유 잠금 다음, 장보기 행보다 먼저).
pub async fn ensure_shopping_capacity(
    tx: &mut Tx,
    household_id: i64,
    adding: i64,
) -> AppResult<()> {
    let count = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM shopping_items WHERE household_id = $1",
            params![household_id],
        )
        .await?;
    if count + adding > MAX_SHOPPING_ITEMS_PER_HOUSEHOLD {
        return Err(AppError::new(
            "SHOPPING_LIMIT_REACHED",
            format!(
                "장보기 목록에는 최대 {MAX_SHOPPING_ITEMS_PER_HOUSEHOLD}개까지 담을 수 있습니다. 구매한 항목을 정리한 뒤 다시 시도해 주세요."
            ),
            409,
        ));
    }
    Ok(())
}

fn not_found() -> AppError {
    AppError::new(
        "SHOPPING_ITEM_NOT_FOUND",
        "장보기 품목을 찾을 수 없습니다.",
        404,
    )
}

async fn get_shopping_item_or_404(
    tx: &mut Tx,
    household_id: i64,
    shopping_item_id: i64,
) -> AppResult<ShoppingItem> {
    let row = tx
        .fetch_optional(
            &format!("{SHOPPING_SELECT} WHERE s.id = $1"),
            params![shopping_item_id],
        )
        .await?;
    match row {
        Some(r) => {
            let item = ShoppingItem::from_row(&r)?;
            if item.household_id != household_id {
                return Err(not_found());
            }
            Ok(item)
        }
        None => Err(not_found()),
    }
}

/// 수정·삭제용으로 장보기 행을 잠그고 읽는다 (PostgreSQL `FOR UPDATE`, Phase 91).
/// 다른 가구의 항목이거나 없으면(이미 삭제·`냉장고에 넣기`) `404`.
async fn get_shopping_item_for_update(
    tx: &mut Tx,
    household_id: i64,
    shopping_item_id: i64,
) -> AppResult<ShoppingItem> {
    let sql = format!(
        "SELECT id FROM shopping_items WHERE id = $1 AND household_id = $2{}",
        for_update_suffix(tx)
    );
    if tx
        .fetch_optional(&sql, params![shopping_item_id, household_id])
        .await?
        .is_none()
    {
        return Err(not_found());
    }
    get_shopping_item_or_404(tx, household_id, shopping_item_id).await
}

// ---------------------------------------------------------------------------
// 요청 스키마 (Pydantic 검증 재현)
// ---------------------------------------------------------------------------

/// Phase 109: 공통 정규화(형식 문자 제거·NFC·앞뒤 공백 제거).
fn strip(s: &str) -> String {
    crate::text::normalize_text(s)
}

fn strip_upper(s: &str) -> String {
    crate::text::normalize_text(s).to_uppercase()
}

/// `memo: str | None = Field(None, max_length=500)` + `_blank_to_none` before-validator
fn parse_memo(b: &mut Body<'_>) -> Option<Option<String>> {
    match b.field("memo") {
        pyval::Field::Missing | pyval::Field::Null => Some(None),
        pyval::Field::Val(v) => {
            let r = pyval::as_str(v).and_then(|s| match pyval::blank_to_none(s) {
                None => Ok(None),
                Some(t) => crate::text::multiline_rule(&t)
                    .and_then(|_| pyval::check_len(&t, 0, 500))
                    .map(|_| Some(t)),
            });
            b.record("memo", r)
        }
    }
}

struct CreateShoppingItemRequest {
    name: String,
    category: String,
    quantity: Decimal,
    unit: String,
    memo: Option<String>,
}

impl CreateShoppingItemRequest {
    fn parse(body: &Value) -> AppResult<Self> {
        let mut b = Body::new(body)?;
        let name = b.required("name", |v| pyval::line_string(v, strip, 1, 150));
        let category = b.with_default("category", "ETC".to_string(), |v| {
            pyval::line_string(v, strip_upper, 1, 30)
        });
        let quantity = b.with_default("quantity", Decimal::ONE, |v| {
            pyval::decimal(v).and_then(quantity_rule)
        });
        let unit = b.with_default("unit", "개".to_string(), |v| {
            pyval::line_string(v, strip, 1, 30)
        });
        let memo = parse_memo(&mut b);
        if let (Some(name), Some(category), Some(quantity), Some(unit), Some(memo)) =
            (name, category, quantity, unit, memo)
        {
            b.finish()?;
            return Ok(CreateShoppingItemRequest {
                name,
                category,
                quantity,
                unit,
                memo,
            });
        }
        Err(b.finish().err().unwrap_or_else(invalid_body))
    }
}

struct UpdateShoppingItemRequest {
    name: Option<String>,
    category: Option<String>,
    quantity: Option<Decimal>,
    unit: Option<String>,
    memo: Option<String>,
    clear_memo: bool,
    is_purchased: Option<bool>,
}

impl UpdateShoppingItemRequest {
    fn parse(body: &Value) -> AppResult<Self> {
        let mut b = Body::new(body)?;
        let name = b.optional("name", |v| pyval::line_string(v, strip, 1, 150));
        let category = b.optional("category", |v| pyval::line_string(v, strip_upper, 1, 30));
        let quantity = b.optional("quantity", |v| pyval::decimal(v).and_then(quantity_rule));
        let unit = b.optional("unit", |v| pyval::line_string(v, strip, 1, 30));
        let memo = parse_memo(&mut b);
        let clear_memo = b.with_default("clear_memo", false, pyval::boolean);
        let is_purchased = b.optional("is_purchased", pyval::boolean);
        if let (
            Some(name),
            Some(category),
            Some(quantity),
            Some(unit),
            Some(memo),
            Some(clear_memo),
            Some(is_purchased),
        ) = (
            name,
            category,
            quantity,
            unit,
            memo,
            clear_memo,
            is_purchased,
        ) {
            b.finish()?;
            return Ok(UpdateShoppingItemRequest {
                name,
                category,
                quantity,
                unit,
                memo,
                clear_memo,
                is_purchased,
            });
        }
        Err(b.finish().err().unwrap_or_else(invalid_body))
    }
}

struct MoveEntry {
    /// 요청 `items[]` 안의 위치 (검증 오류 loc 용)
    index: usize,
    shopping_item_id: i64,
    location_id: i64,
    expiry_date: Option<NaiveDate>,
    expiry_type: String,
    /// Phase 38: 지정하면 새 품목 대신 이 품목에 묶음을 추가한다.
    merge_into_item_id: Option<i64>,
}

fn parse_move_request(body: &Value) -> AppResult<Vec<MoveEntry>> {
    let mut b = Body::new(body)?;
    let list = match b.field("items") {
        pyval::Field::Missing => {
            b.push_error("items", pyval::missing());
            None
        }
        pyval::Field::Null => {
            b.push_error(
                "items",
                ("list_type", "Input should be a valid list".into()),
            );
            None
        }
        pyval::Field::Val(Value::Array(arr)) => Some(arr),
        pyval::Field::Val(_) => {
            b.push_error(
                "items",
                ("list_type", "Input should be a valid list".into()),
            );
            None
        }
    };
    let mut entries = Vec::new();
    if let Some(arr) = list {
        for (idx, raw) in arr.iter().enumerate() {
            let prefix = vec![json!("body"), json!("items"), json!(idx)];
            let mut e = match Body::nested(raw, prefix.clone()) {
                Ok(e) => e,
                Err(err) => {
                    if let crate::error::ErrorKind::Validation(d) = err.kind {
                        for item in d {
                            b.push_raw(item);
                        }
                    }
                    continue;
                }
            };
            let shopping_item_id = e.required("shopping_item_id", pyval::integer);
            let location_id = e.required("location_id", pyval::integer);
            let expiry_date = e.optional("expiry_date", pyval::date);
            let expiry_type = e.with_default("expiry_type", "USE_BY".to_string(), |v| {
                pyval::literal(v, EXPIRY_TYPES).map_err(|(_, m)| ("enum", m))
            });
            let merge_into_item_id = e.optional("merge_into_item_id", pyval::integer);
            for err in e.take_errors() {
                b.push_raw(err);
            }
            if let (
                Some(shopping_item_id),
                Some(location_id),
                Some(expiry_date),
                Some(expiry_type),
                Some(merge_into_item_id),
            ) = (
                shopping_item_id,
                location_id,
                expiry_date,
                expiry_type,
                merge_into_item_id,
            ) {
                entries.push(MoveEntry {
                    index: idx,
                    shopping_item_id,
                    location_id,
                    expiry_date,
                    expiry_type,
                    merge_into_item_id,
                });
            }
        }
        // Field(min_length=1, max_length=50) 은 항목 검증 이후 길이를 검사한다
        if arr.is_empty() {
            b.push_error(
                "items",
                (
                    "too_short",
                    "List should have at least 1 item after validation, not 0".into(),
                ),
            );
        } else if arr.len() > 50 {
            b.push_error(
                "items",
                (
                    "too_long",
                    format!(
                        "List should have at most 50 items after validation, not {}",
                        arr.len()
                    ),
                ),
            );
        }
    }
    b.finish()?;
    Ok(entries)
}

fn invalid_body() -> AppError {
    AppError::validation(&["body"], "invalid request body")
}

// ---------------------------------------------------------------------------
// 핸들러
// ---------------------------------------------------------------------------

async fn list_shopping_items(
    State(state): State<AppState>,
    member: HouseholdMember,
) -> AppResult<Json<Vec<ShoppingItemResponse>>> {
    let mut tx = state.db.begin().await?;
    let rows = tx
        .fetch_all(
            &format!("{SHOPPING_SELECT} WHERE s.household_id = $1"),
            params![member.household_id],
        )
        .await?;
    tx.commit().await?;
    let mut items = rows
        .iter()
        .map(ShoppingItem::from_row)
        .collect::<AppResult<Vec<_>>>()?;
    // 미구매 먼저(최근 추가순), 구매 완료는 아래(최근 구매순), 동률은 id 역순
    items.sort_by_key(|item| {
        let ts = match (item.is_purchased, item.purchased_at) {
            (true, Some(at)) => at,
            _ => item.created_at,
        };
        (item.is_purchased as u8, Reverse(ts), Reverse(item.id))
    });
    Ok(Json(items.iter().map(ShoppingItem::to_response).collect()))
}

async fn create_shopping_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<(StatusCode, Json<ShoppingItemResponse>)> {
    let payload = CreateShoppingItemRequest::parse(&body)?;
    let hh_id = member.household_id;
    let user_id = member.user.id;

    let mut tx = state.db.begin().await?;
    let category = validate_category_code_or_default(&mut tx, hh_id, &payload.category).await?;
    // Phase 91: 카테고리 공유 잠금 → `Shopping` 잠금 순으로 잡고 가구당 항목 수 상한을 확인한다.
    lock_household(&mut tx, hh_id, HouseholdLockScope::Shopping).await?;
    ensure_shopping_capacity(&mut tx, hh_id, 1).await?;
    let now = utc_now();
    let id = tx
        .insert_returning_id(
            "INSERT INTO shopping_items (household_id, name, category, quantity, unit, memo, is_purchased, \
             purchased_by, purchased_at, created_by, updated_by, created_at, updated_at) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13) RETURNING id",
            params![
                hh_id,
                &payload.name,
                &category,
                payload.quantity,
                &payload.unit,
                &payload.memo,
                false,
                None::<i64>,
                None::<DateTime<Utc>>,
                user_id,
                user_id,
                now,
                now
            ],
        )
        .await?;
    record_activity(
        &mut tx,
        hh_id,
        user_id,
        "SHOPPING_ITEM",
        id,
        "CREATED",
        Some(json!({
            "name": payload.name,
            "quantity": decimal_to_f64(payload.quantity),
            "unit": payload.unit,
        })),
    )
    .await?;
    let mut item = get_shopping_item_or_404(&mut tx, hh_id, id).await?;
    tx.commit().await?;
    // 생성 응답은 구매자 닉네임 맵 없이 만든다 (Python `_to_shopping_item_response(item, {})`)
    item.purchased_by_nickname = None;
    Ok((StatusCode::CREATED, Json(item.to_response())))
}

async fn update_shopping_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_household_id, shopping_item_id)): ApiPath<(i64, i64)>,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<Json<ShoppingItemResponse>> {
    let payload = UpdateShoppingItemRequest::parse(&body)?;
    let hh_id = member.household_id;
    let user_id = member.user.id;

    let mut tx = state.db.begin().await?;
    // Phase 91: 잠금 없이 읽은 행으로 모든 열을 다시 쓰면 동시에 바뀐 값(구매 체크·메모)을 되돌리고,
    // 카테고리 삭제와 겹치면 삭제된 코드를 되살렸다. 전역 잠금 순서대로 카테고리 공유 잠금 → 장보기 행
    // `FOR UPDATE` 로 잡은 뒤 읽어 계산한다 (카테고리 삭제는 배타 잠금 뒤 장보기 행을 잠근다).
    lock_categories_shared(&mut tx, hh_id).await?;
    let current = get_shopping_item_for_update(&mut tx, hh_id, shopping_item_id).await?;
    let mut next = current.clone();

    if let Some(name) = payload.name {
        next.name = name;
    }
    if let Some(category) = payload.category {
        next.category = validate_category_code(&mut tx, hh_id, &category).await?;
    }
    if let Some(quantity) = payload.quantity {
        next.quantity = quantity;
    }
    if let Some(unit) = payload.unit {
        next.unit = unit;
    }
    if payload.clear_memo {
        next.memo = None;
    } else if payload.memo.is_some() {
        next.memo = payload.memo;
    }

    let mut action_type = "UPDATED";
    if let Some(is_purchased) = payload.is_purchased {
        if is_purchased && !current.is_purchased {
            next.is_purchased = true;
            next.purchased_by = Some(user_id);
            next.purchased_at = Some(utc_now());
            action_type = "PURCHASED";
        } else if !is_purchased && current.is_purchased {
            next.is_purchased = false;
            next.purchased_by = None;
            next.purchased_at = None;
            action_type = "UNPURCHASED";
        }
    }
    // Phase 60: 내용이 하나도 바뀌지 않은 수정은 UPDATE·활동 기록을 하지 않는다
    // (이전에는 `updated_by` 만 바뀌어도, 또는 같은 값의 `PATCH` 에도 `UPDATED` 가 쌓였다).
    let changed = next.name != current.name
        || next.category != current.category
        || next.quantity != current.quantity
        || next.unit != current.unit
        || next.memo != current.memo
        || next.is_purchased != current.is_purchased
        || next.purchased_by != current.purchased_by
        || next.purchased_at != current.purchased_at;
    if changed {
        next.updated_by = user_id;
        tx.execute(
            "UPDATE shopping_items SET name = $1, category = $2, quantity = $3, unit = $4, memo = $5, \
             is_purchased = $6, purchased_by = $7, purchased_at = $8, updated_by = $9, updated_at = $10 \
             WHERE id = $11",
            params![
                &next.name,
                &next.category,
                next.quantity,
                &next.unit,
                &next.memo,
                next.is_purchased,
                next.purchased_by,
                next.purchased_at,
                next.updated_by,
                utc_now(),
                next.id
            ],
        )
        .await?;
        record_activity(
            &mut tx,
            hh_id,
            user_id,
            "SHOPPING_ITEM",
            next.id,
            action_type,
            Some(json!({"name": next.name, "is_purchased": next.is_purchased})),
        )
        .await?;
    }
    let item = get_shopping_item_or_404(&mut tx, hh_id, next.id).await?;
    tx.commit().await?;
    Ok(Json(item.to_response()))
}

async fn delete_shopping_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_household_id, shopping_item_id)): ApiPath<(i64, i64)>,
) -> AppResult<StatusCode> {
    let hh_id = member.household_id;
    let mut tx = state.db.begin().await?;
    // Phase 91: 먼저 지우고 실제로 1행을 지웠을 때만 기록한다(없으면 `404`). 이전에는 읽은 뒤 기록부터
    // 남기고 삭제 행 수를 보지 않아, 동시 삭제나 `냉장고에 넣기`와 겹치면 `DELETED` 가 두 번 또는 사실과
    // 다르게 남았다. PostgreSQL 에서 동시 삭제는 행 잠금을 기다린 뒤 0행이 된다.
    let deleted = tx
        .fetch_optional(
            "DELETE FROM shopping_items WHERE id = $1 AND household_id = $2 RETURNING id, name",
            params![shopping_item_id, hh_id],
        )
        .await?;
    let Some(deleted) = deleted else {
        return Err(not_found());
    };
    let name: String = deleted.get("name")?;
    record_activity(
        &mut tx,
        hh_id,
        member.user.id,
        "SHOPPING_ITEM",
        shopping_item_id,
        "DELETED",
        Some(json!({"name": name})),
    )
    .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}

async fn clear_purchased_shopping_items(
    State(state): State<AppState>,
    member: HouseholdMember,
) -> AppResult<Json<ClearPurchasedResponse>> {
    let hh_id = member.household_id;
    let mut tx = state.db.begin().await?;
    // Phase 222: 지울 행을 id 순으로 먼저 잠근다(냉장고로 옮기기·카테고리 삭제와 같은 순서).
    // 잠그지 않고 지우면 다른 가족의 `냉장고로 옮기기`와 잠금 순서가 엇갈려 교착(500)이 날 수 있다.
    let lock_sql = format!(
        "SELECT id FROM shopping_items WHERE household_id = $1 AND is_purchased = $2 ORDER BY id{}",
        for_update_suffix(&tx)
    );
    tx.fetch_all(&lock_sql, params![hh_id, true]).await?;
    let deleted = tx
        .execute(
            "DELETE FROM shopping_items WHERE household_id = $1 AND is_purchased = $2",
            params![hh_id, true],
        )
        .await? as i64;
    if deleted > 0 {
        record_activity(
            &mut tx,
            hh_id,
            member.user.id,
            "SHOPPING_ITEM",
            hh_id,
            "CLEARED",
            Some(json!({"deleted_count": deleted})),
        )
        .await?;
    }
    tx.commit().await?;
    Ok(Json(ClearPurchasedResponse {
        deleted_count: deleted,
    }))
}

async fn move_shopping_items_to_inventory(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(body): ApiJson<Value>,
) -> AppResult<(StatusCode, Json<MoveToInventoryResponse>)> {
    let entries = parse_move_request(&body)?;
    // Phase 80: 새 품목으로 들어가는 항목도 품목 등록과 같이 기한 없음(NONE)이면 기한을 둘 수 없다
    // (합치는 항목은 대상 품목의 기한 종류로 `merge_into_item` 에서 검사)
    for entry in entries.iter().filter(|e| e.merge_into_item_id.is_none()) {
        let idx = entry.index.to_string();
        crate::routes::items::lots::check_expiry_allowed(
            &["body", "items", idx.as_str(), "expiry_date"],
            &entry.expiry_type,
            entry.expiry_date,
        )?;
    }
    let hh_id = member.household_id;
    let user_id = member.user.id;

    let mut tx = state.db.begin().await?;
    // Phase 83: 카테고리 공유 잠금을 장소·장보기·품목 행보다 먼저 잡는다(뒤의 확인은 다시 잡아도 바로 통과).
    let fallback_categories = lock_categories_shared(&mut tx, hh_id).await?;
    let fallback_code = fallback_categories
        .first()
        .map(|c| c.code.clone())
        .unwrap_or_else(|| "ETC".to_string());
    // Phase 128: 새 품목·다 쓴 품목 되살리기는 가구당 ACTIVE 품목 수 상한에 센다. 카테고리 공유 잠금 다음,
    // 장소·장보기·품목 행보다 먼저 잡는다(`household_lock` 잠금 순서).
    crate::routes::items::lots::lock_item_capacity(&mut tx, hh_id).await?;

    // 모든 대상 위치 소속 선검증 (Phase 80: 합치는 항목은 장소를 쓰지 않으므로 새 품목 항목만)
    let requested: Vec<i64> = entries
        .iter()
        .filter(|e| e.merge_into_item_id.is_none())
        .map(|e| e.location_id)
        .collect::<HashSet<_>>()
        .into_iter()
        .collect();
    let placeholders: Vec<String> = (0..requested.len())
        .map(|i| format!("${}", i + 2))
        .collect();
    let mut loc_params = params![hh_id];
    loc_params.extend(requested.iter().map(|id| (*id).into()));
    // Phase 60: 장소 행을 `FOR KEY SHARE` 로 잠가, 동시에 삭제되는 장소에 입고되지 않게 한다
    // (삭제가 먼저 끝나면 행이 보이지 않아 404, 입고가 먼저면 삭제 쪽에서 비어 있지 않음으로 거절).
    let valid = if requested.is_empty() {
        0
    } else {
        tx.fetch_all(
            &format!(
                "SELECT id FROM storage_locations WHERE household_id = $1 AND id IN ({}) ORDER BY id{}",
                placeholders.join(", "),
                key_share_suffix(&tx)
            ),
            loc_params,
        )
        .await?
        .len()
    };
    if valid != requested.len() {
        return Err(AppError::new(
            "LOCATION_NOT_FOUND",
            "입고할 보관 장소를 찾을 수 없습니다.",
            404,
        ));
    }

    // Phase 63: 장보기 행 → 합칠 품목 행을 각각 id 순으로 먼저 잠근다(전역 잠금 순서는
    // `services::household_lock` 모듈 설명). 요청 순서대로 잠그면 순서가 다른 두 요청이 서로 기다려
    // PostgreSQL `40P01`(→ 500)이 난다.
    let vanished = lock_move_targets(&mut tx, hh_id, &entries).await?;

    let mut created_item_ids: Vec<i64> = Vec::new();
    let mut merged_item_ids: Vec<i64> = Vec::new();
    let mut moved_count: i64 = 0;
    let mut moved_names: Vec<String> = Vec::new();
    let mut seen: HashSet<i64> = HashSet::new();

    for entry in &entries {
        if !seen.insert(entry.shopping_item_id) {
            continue;
        }
        if vanished.contains(&entry.shopping_item_id) {
            return Err(already_moved());
        }
        let shopping = get_shopping_item_or_404(&mut tx, hh_id, entry.shopping_item_id).await?;
        claim_shopping_item(&mut tx, hh_id, shopping.id).await?;
        if let Some(target_id) = entry.merge_into_item_id {
            merge_into_item(&mut tx, hh_id, user_id, entry, &shopping, target_id).await?;
            if !merged_item_ids.contains(&target_id) {
                merged_item_ids.push(target_id);
            }
            moved_count += 1;
            continue;
        }
        let category_code = match validate_category_code(&mut tx, hh_id, &shopping.category).await {
            Ok(code) => code,
            Err(e) if e.code == "INVALID_CATEGORY" => fallback_code.clone(),
            Err(e) => return Err(e),
        };
        let expiry_type = if entry.expiry_date.is_some() {
            entry.expiry_type.as_str()
        } else {
            "NONE"
        };
        crate::routes::items::lots::ensure_item_capacity(&mut tx, hh_id, 1).await?;
        let now = utc_now();
        let item_id = tx
            .insert_returning_id(
                "INSERT INTO items (household_id, location_id, name, category, quantity, initial_quantity, unit, \
                 expiry_date, expiry_type, status, memo, created_by, updated_by, created_at, updated_at) \
                 VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14, $15) RETURNING id",
                params![
                    hh_id,
                    entry.location_id,
                    &shopping.name,
                    &category_code,
                    shopping.quantity,
                    shopping.quantity,
                    &shopping.unit,
                    entry.expiry_date,
                    expiry_type,
                    "ACTIVE",
                    &shopping.memo,
                    user_id,
                    user_id,
                    now,
                    now
                ],
            )
            .await?;
        // Phase 36: 새 품목은 ACTIVE 묶음 1개 (합치기는 `merge_into_item_id` 로 명시할 때만 — Phase 38)
        crate::routes::items::lots::insert_lot(
            &mut tx,
            item_id,
            hh_id,
            user_id,
            &crate::routes::items::lots::NewLot {
                quantity: shopping.quantity,
                initial_quantity: shopping.quantity,
                expiry_date: entry.expiry_date,
                opened_at: None,
                memo: None,
            },
        )
        .await?;
        created_item_ids.push(item_id);
        moved_count += 1;
        moved_names.push(shopping.name.clone());
    }

    if let Some(first_id) = created_item_ids.first() {
        let name = if moved_names.len() == 1 {
            moved_names[0].clone()
        } else {
            format!("{} 외 {}건", moved_names[0], moved_names.len() - 1)
        };
        record_activity(
            &mut tx,
            hh_id,
            user_id,
            "ITEM",
            *first_id,
            "CREATED",
            Some(json!({
                "source": "shopping_list",
                "moved_count": created_item_ids.len(),
                "name": name,
            })),
        )
        .await?;
    }
    tx.commit().await?;
    Ok((
        StatusCode::CREATED,
        Json(MoveToInventoryResponse {
            moved_count,
            created_item_ids,
            merged_item_ids,
        }),
    ))
}

/// Phase 51: 입고할 장보기 행을 품목을 만들기 전에 먼저 지운다. 1행을 지우지 못하면(동시에 들어온
/// 같은 요청이 이미 입고함) 품목이 두 번 생기지 않도록 `409 SHOPPING_ITEM_ALREADY_MOVED` 로 끝낸다
/// (트랜잭션은 커밋하지 않으므로 롤백). PostgreSQL 에서는 `DELETE` 가 행 잠금을 잡아 늦은 요청이
/// 앞선 요청의 커밋을 기다린 뒤 0행을 얻는다.
async fn claim_shopping_item(tx: &mut Tx, hh_id: i64, shopping_item_id: i64) -> AppResult<()> {
    let deleted = tx
        .execute(
            "DELETE FROM shopping_items WHERE id = $1 AND household_id = $2",
            params![shopping_item_id, hh_id],
        )
        .await?;
    if deleted != 1 {
        return Err(already_moved());
    }
    Ok(())
}

fn already_moved() -> AppError {
    AppError::new(
        "SHOPPING_ITEM_ALREADY_MOVED",
        "이미 냉장고에 넣었거나 삭제된 장보기 항목입니다. 목록을 새로고침해 주세요.",
        409,
    )
}

/// Phase 63: `냉장고에 넣기` 대상 장보기 행과 합칠 품목 행을 id 순으로 미리 잠근다 (PostgreSQL 만).
///
/// 잠그기 전에 보이던 장보기 행이 잠근 뒤 사라졌으면(같은 항목을 넣는 다른 요청이 먼저 커밋)
/// 그 id 집합을 돌려준다 → 호출자는 Phase 51 과 같이 `409 SHOPPING_ITEM_ALREADY_MOVED` 로 끝낸다.
/// 처음부터 없던 행은 집합에 들어가지 않아 기존대로 `404` 가 된다.
async fn lock_move_targets(
    tx: &mut Tx,
    hh_id: i64,
    entries: &[MoveEntry],
) -> AppResult<HashSet<i64>> {
    if tx.kind() != DbKind::Postgres {
        return Ok(HashSet::new());
    }
    let mut shopping_ids: Vec<i64> = entries.iter().map(|e| e.shopping_item_id).collect();
    shopping_ids.sort_unstable();
    shopping_ids.dedup();
    if shopping_ids.is_empty() {
        return Ok(HashSet::new());
    }
    let mut item_ids: Vec<i64> = entries
        .iter()
        .filter_map(|e| e.merge_into_item_id)
        .collect();
    item_ids.sort_unstable();
    item_ids.dedup();

    let id_set = |rows: Vec<Row>| -> AppResult<HashSet<i64>> {
        rows.iter().map(|r| r.get::<i64>("id")).collect()
    };
    let in_list = (0..shopping_ids.len())
        .map(|i| format!("${}", i + 2))
        .collect::<Vec<_>>()
        .join(", ");
    let mut shop_params = params![hh_id];
    shop_params.extend(shopping_ids.iter().map(|id| (*id).into()));
    let visible = id_set(
        tx.fetch_all(
            &format!("SELECT id FROM shopping_items WHERE household_id = $1 AND id IN ({in_list})"),
            shop_params.clone(),
        )
        .await?,
    )?;
    let locked = id_set(
        tx.fetch_all(
            &format!(
                "SELECT id FROM shopping_items WHERE household_id = $1 AND id IN ({in_list}) \
                 ORDER BY id FOR UPDATE"
            ),
            shop_params,
        )
        .await?,
    )?;

    if !item_ids.is_empty() {
        let in_list = (0..item_ids.len())
            .map(|i| format!("${}", i + 2))
            .collect::<Vec<_>>()
            .join(", ");
        let mut item_params = params![hh_id];
        item_params.extend(item_ids.iter().map(|id| (*id).into()));
        tx.execute(
            &format!(
                "SELECT id FROM items WHERE household_id = $1 AND id IN ({in_list}) \
                 ORDER BY id FOR UPDATE"
            ),
            item_params,
        )
        .await?;
    }
    Ok(visible.difference(&locked).copied().collect())
}

/// Phase 38 (`06-item-lots.md` 4.12): 장보기 항목을 기존 품목의 새 묶음으로 합친다 (4.7 규칙 재사용).
/// `location_id`·`expiry_type` 은 무시하고 품목 값을 유지한다.
async fn merge_into_item(
    tx: &mut Tx,
    hh_id: i64,
    user_id: i64,
    entry: &MoveEntry,
    shopping: &ShoppingItem,
    target_id: i64,
) -> AppResult<()> {
    use crate::routes::items::lots;

    // 같은 요청에서 여러 번 합칠 수 있으므로 매번 최신 상태를 다시 읽는다.
    let item = lots::get_item_for_lot(tx, hh_id, target_id).await?;
    let shopping_unit = shopping.unit.trim();
    if !shopping_unit.is_empty() && shopping_unit != item.unit.trim() {
        let details = json!({
            "item_id": item.id,
            "shopping_item_id": shopping.id,
            "item_unit": item.unit,
            "shopping_unit": shopping.unit,
        });
        let err = AppError::new("MERGE_UNIT_MISMATCH", MERGE_UNIT_MISMATCH_MSG, 409);
        return Err(err.with_details(details));
    }
    let idx = entry.index.to_string();
    lots::check_expiry_allowed(
        &["body", "items", idx.as_str(), "expiry_date"],
        &item.expiry_type,
        entry.expiry_date,
    )?;
    // 장보기 메모는 최대 500자, 묶음 메모는 최대 200자 → 200자로 자른다.
    let memo = shopping
        .memo
        .as_deref()
        .map(str::trim)
        .filter(|m| !m.is_empty())
        .map(|m| m.chars().take(lots::LOT_MEMO_MAX).collect::<String>());
    let new_lot = lots::NewLot {
        quantity: shopping.quantity,
        initial_quantity: shopping.quantity,
        expiry_date: entry.expiry_date,
        opened_at: None,
        memo,
    };
    let mut extra = serde_json::Map::new();
    extra.insert("source".into(), json!("SHOPPING"));
    extra.insert("shopping_item_id".into(), json!(shopping.id));
    let quantity_loc = ["body", "items", idx.as_str(), "quantity"];
    lots::add_lot_to_item(tx, &item, user_id, &new_lot, extra, &quantity_loc).await?;
    Ok(())
}
