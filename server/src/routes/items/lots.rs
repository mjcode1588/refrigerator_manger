//! Phase 36 품목 묶음(로트) — 유통기한·개봉 상태별 수량 (`docs/03-features/06-item-lots.md`).
//!
//! - 품목은 ACTIVE 동안 ACTIVE 묶음을 1개 이상 가진다.
//! - `items.quantity` = ACTIVE 묶음 수량 합계, `items.expiry_date` = ACTIVE 묶음 최소 기한 (캐시).
//! - 품목 단위 소비는 FIFO(개봉 → 기한 빠른 순(NULL 뒤) → id) 로 묶음에 분배한다.

use std::collections::HashMap;

use axum::body::Bytes;
use axum::extract::State;
use axum::http::StatusCode;
use axum::{Json, Router};
use chrono::{DateTime, NaiveDate, Utc};
use rust_decimal::Decimal;
use serde::{Deserialize, Serialize};
use serde_json::json;

use super::common::{QUANTITY_MAX, check_quantity, check_quantity_total, err_gt, present};
use super::common::{check_date_range, de_decimal_opt, decimal_to_f64, opt_multiline_text};
use super::{
    ConsumeItemRequest, ItemResponse, ItemRow, compute_expiry_meta, get_item_for_update,
    parse_optional_body, q2, reload_response, save_item_touch,
};
use crate::auth::HouseholdMember;
use crate::db::{Row, Tx};
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiPath};
use crate::params;
use crate::services::activity::record_activity;
use crate::state::AppState;
use crate::time::{serde_dt, today_kst, utc_now};

pub const MAX_LOTS_PER_CREATE: usize = 20;
/// 품목당 ACTIVE 묶음 수 상한 (Phase 128). 품목 등록의 `lots`(최대 20개)는 새 품목이라 항상 이 안이다.
pub const MAX_ACTIVE_LOTS_PER_ITEM: i64 = 50;
/// 가구당 ACTIVE 품목 수 상한 (Phase 128). 다 쓴 품목을 묶음 추가·합치기로 되살릴 때도 센다.
pub const MAX_ACTIVE_ITEMS_PER_HOUSEHOLD: i64 = 2000;

/// 가구의 ACTIVE 품목 수 상한 확인용 잠금 (PostgreSQL 만, Phase 128).
///
/// "센 뒤 추가"가 동시 요청끼리 서로의 미커밋 품목을 못 보고 상한을 넘기지 않도록, 품목 등록·`냉장고에 넣기`·
/// 묶음 추가는 장소·장보기·품목 행보다 먼저 잡는다(카테고리 공유 잠금 다음, `household_lock` 잠금 순서).
pub async fn lock_item_capacity(tx: &mut Tx, household_id: i64) -> AppResult<()> {
    crate::services::household_lock::lock_household(
        tx,
        household_id,
        crate::services::household_lock::HouseholdLockScope::Items,
    )
    .await
}

/// ACTIVE 품목을 `adding` 개 더 둘 수 있는지 확인한다 (넘으면 `409 ITEM_LIMIT_REACHED`, Phase 128).
/// 호출 전에 [`lock_item_capacity`] 를 잡아야 한다.
pub async fn ensure_item_capacity(tx: &mut Tx, household_id: i64, adding: i64) -> AppResult<()> {
    let count = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM items WHERE household_id = $1 AND status = 'ACTIVE'",
            params![household_id],
        )
        .await?;
    if count + adding > MAX_ACTIVE_ITEMS_PER_HOUSEHOLD {
        return Err(AppError::new(
            "ITEM_LIMIT_REACHED",
            format!(
                "보관 중인 품목은 가구당 최대 {MAX_ACTIVE_ITEMS_PER_HOUSEHOLD}개까지 둘 수 있습니다. 다 먹거나 버린 품목을 정리한 뒤 다시 시도해 주세요."
            ),
            409,
        ));
    }
    Ok(())
}

/// 품목에 ACTIVE 묶음을 하나 더 둘 수 있는지 확인한다 (넘으면 `409 LOT_LIMIT_REACHED`, Phase 128).
/// 품목 행을 `FOR UPDATE` 로 잠근 뒤 부른다(같은 품목의 묶음 추가는 그 잠금으로 직렬화된다).
pub async fn ensure_lot_capacity(tx: &mut Tx, item_id: i64) -> AppResult<()> {
    let count = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM item_lots WHERE item_id = $1 AND status = 'ACTIVE'",
            params![item_id],
        )
        .await?;
    if count >= MAX_ACTIVE_LOTS_PER_ITEM {
        return Err(AppError::new(
            "LOT_LIMIT_REACHED",
            format!(
                "한 품목에는 묶음을 최대 {MAX_ACTIVE_LOTS_PER_ITEM}개까지 둘 수 있습니다. 다 먹은 묶음을 정리하거나 새 품목으로 등록해 주세요."
            ),
            409,
        ));
    }
    Ok(())
}
pub const LOT_MEMO_MAX: usize = 200;

pub const LOT_COLUMNS: &str = "id, item_id, household_id, quantity, initial_quantity, expiry_date, \
     opened_at, memo, status, created_by, created_at, updated_at";

pub fn router() -> Router<AppState> {
    use axum::routing::{patch, post};
    Router::new()
        .route(
            "/households/{household_id}/items/{item_id}/lots",
            post(add_lot),
        )
        .route(
            "/households/{household_id}/items/{item_id}/lots/{lot_id}",
            patch(update_lot),
        )
        .route(
            "/households/{household_id}/items/{item_id}/lots/{lot_id}/consume",
            post(consume_lot),
        )
        .route(
            "/households/{household_id}/items/{item_id}/lots/{lot_id}/open",
            post(open_lot),
        )
        .route(
            "/households/{household_id}/items/{item_id}/lots/{lot_id}/discard",
            post(discard_lot),
        )
}

// ---------------------------------------------------------------------------
// 모델

#[derive(Debug, Clone, PartialEq)]
pub struct LotRow {
    pub id: i64,
    pub item_id: i64,
    pub household_id: i64,
    pub quantity: Decimal,
    pub initial_quantity: Decimal,
    pub expiry_date: Option<NaiveDate>,
    pub opened_at: Option<NaiveDate>,
    pub memo: Option<String>,
    pub status: String,
    pub created_by: i64,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
}

impl LotRow {
    pub fn from_row(r: &Row) -> AppResult<Self> {
        Ok(LotRow {
            id: r.get("id")?,
            item_id: r.get("item_id")?,
            household_id: r.get("household_id")?,
            quantity: r.get("quantity")?,
            initial_quantity: r.get("initial_quantity")?,
            expiry_date: r.get("expiry_date")?,
            opened_at: r.get("opened_at")?,
            memo: r.get("memo")?,
            status: r.get("status")?,
            created_by: r.get("created_by")?,
            created_at: r.get("created_at")?,
            updated_at: r.get("updated_at")?,
        })
    }

    fn is_active(&self) -> bool {
        self.status == "ACTIVE"
    }

    fn differs(&self, other: &LotRow) -> bool {
        self.quantity != other.quantity
            || self.initial_quantity != other.initial_quantity
            || self.expiry_date != other.expiry_date
            || self.opened_at != other.opened_at
            || self.memo != other.memo
            || self.status != other.status
    }
}

/// FIFO 정렬 키: 개봉 묶음 먼저 → 기한 빠른 순(NULL 맨 뒤) → id 오름차순.
fn fifo_key(l: &LotRow) -> (bool, bool, NaiveDate, i64) {
    (
        l.opened_at.is_none(),
        l.expiry_date.is_none(),
        l.expiry_date.unwrap_or(NaiveDate::MAX),
        l.id,
    )
}

pub fn sort_fifo(lots: &mut [LotRow]) {
    lots.sort_by_key(fifo_key);
}

#[derive(Debug, Serialize)]
pub struct ItemLotResponse {
    pub id: i64,
    pub item_id: i64,
    pub quantity: f64,
    pub initial_quantity: f64,
    pub expiry_date: Option<NaiveDate>,
    pub d_day: Option<i64>,
    pub expiry_state: &'static str,
    pub opened_at: Option<NaiveDate>,
    pub memo: Option<String>,
    pub status: String,
    #[serde(with = "serde_dt")]
    pub created_at: DateTime<Utc>,
    #[serde(with = "serde_dt")]
    pub updated_at: DateTime<Utc>,
}

pub fn to_lot_response(lot: &LotRow, alert_days: i64, today: NaiveDate) -> ItemLotResponse {
    let (d_day, expiry_state) = compute_expiry_meta(lot.expiry_date, alert_days, today);
    ItemLotResponse {
        id: lot.id,
        item_id: lot.item_id,
        quantity: decimal_to_f64(&lot.quantity),
        initial_quantity: decimal_to_f64(&lot.initial_quantity),
        expiry_date: lot.expiry_date,
        d_day,
        expiry_state,
        opened_at: lot.opened_at,
        memo: lot.memo.clone(),
        status: lot.status.clone(),
        created_at: lot.created_at,
        updated_at: lot.updated_at,
    }
}

// ---------------------------------------------------------------------------
// 조회/저장 헬퍼

fn rows_to_lots(rows: &[Row]) -> AppResult<Vec<LotRow>> {
    rows.iter().map(LotRow::from_row).collect()
}

/// 품목 1개의 ACTIVE 묶음 (FIFO 순서).
pub async fn fetch_active_lots(tx: &mut Tx, item_id: i64) -> AppResult<Vec<LotRow>> {
    let sql = format!(
        "SELECT {LOT_COLUMNS} FROM item_lots WHERE item_id = $1 AND status = 'ACTIVE' ORDER BY id"
    );
    let mut lots = rows_to_lots(&tx.fetch_all(&sql, params![item_id]).await?)?;
    sort_fifo(&mut lots);
    Ok(lots)
}

/// 가구 전체 ACTIVE 묶음을 한 번에 조회해 품목별(FIFO 순서)로 묶는다 (목록 N+1 방지).
pub async fn fetch_active_lots_by_household(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<HashMap<i64, Vec<LotRow>>> {
    let sql = format!(
        "SELECT {LOT_COLUMNS} FROM item_lots WHERE household_id = $1 AND status = 'ACTIVE' ORDER BY id"
    );
    let mut map: HashMap<i64, Vec<LotRow>> = HashMap::new();
    for lot in rows_to_lots(&tx.fetch_all(&sql, params![household_id]).await?)? {
        map.entry(lot.item_id).or_default().push(lot);
    }
    for lots in map.values_mut() {
        sort_fifo(lots);
    }
    Ok(map)
}

pub struct NewLot {
    pub quantity: Decimal,
    pub initial_quantity: Decimal,
    pub expiry_date: Option<NaiveDate>,
    pub opened_at: Option<NaiveDate>,
    pub memo: Option<String>,
}

/// 묶음 INSERT → 새 묶음 id. (장보기 입고 등 다른 라우터에서도 사용)
pub async fn insert_lot(
    tx: &mut Tx,
    item_id: i64,
    household_id: i64,
    created_by: i64,
    lot: &NewLot,
) -> AppResult<i64> {
    let now = utc_now();
    tx.insert_returning_id(
        "INSERT INTO item_lots (item_id, household_id, quantity, initial_quantity, expiry_date, opened_at, \
         memo, status, created_by, created_at, updated_at) \
         VALUES ($1, $2, $3, $4, $5, $6, $7, 'ACTIVE', $8, $9, $10) RETURNING id",
        params![
            item_id,
            household_id,
            q2(lot.quantity),
            q2(lot.initial_quantity),
            lot.expiry_date,
            lot.opened_at,
            &lot.memo,
            created_by,
            now,
            now
        ],
    )
    .await
}

pub async fn save_lot(tx: &mut Tx, original: &LotRow, lot: &LotRow) -> AppResult<()> {
    if !lot.differs(original) {
        return Ok(());
    }
    tx.execute(
        "UPDATE item_lots SET quantity = $1, initial_quantity = $2, expiry_date = $3, opened_at = $4, \
         memo = $5, status = $6, updated_at = $7 WHERE id = $8",
        params![
            q2(lot.quantity),
            q2(lot.initial_quantity),
            lot.expiry_date,
            lot.opened_at,
            &lot.memo,
            &lot.status,
            utc_now(),
            lot.id
        ],
    )
    .await?;
    Ok(())
}

/// 원본과 비교해 바뀐 묶음만 저장.
pub async fn save_lots(tx: &mut Tx, originals: &[LotRow], lots: &[LotRow]) -> AppResult<()> {
    for lot in lots {
        if let Some(orig) = originals.iter().find(|o| o.id == lot.id) {
            save_lot(tx, orig, lot).await?;
        }
    }
    Ok(())
}

/// ACTIVE 품목의 ACTIVE 묶음 (FIFO). 묶음이 하나도 없으면(마이그레이션 이후 다른 경로로 생긴 품목 등)
/// 품목 캐시 값으로 묶음 1개를 만들어 불변식(ACTIVE 품목 ⇒ ACTIVE 묶음 ≥ 1)을 복구한다.
pub async fn ensure_active_lots(tx: &mut Tx, item: &ItemRow) -> AppResult<Vec<LotRow>> {
    let lots = fetch_active_lots(tx, item.id).await?;
    if !lots.is_empty() || item.status != "ACTIVE" {
        return Ok(lots);
    }
    insert_lot(
        tx,
        item.id,
        item.household_id,
        item.created_by,
        &NewLot {
            quantity: item.quantity,
            initial_quantity: item.initial_quantity.max(item.quantity),
            expiry_date: item.expiry_date,
            opened_at: None,
            memo: None,
        },
    )
    .await?;
    fetch_active_lots(tx, item.id).await
}

/// 품목 캐시(`quantity` 합계, `expiry_date` 최솟값)를 ACTIVE 묶음에서 다시 계산한다.
/// ACTIVE 묶음이 없으면 아무것도 바꾸지 않는다(호출자가 상태 전환을 결정).
pub fn apply_cache(item: &mut ItemRow, lots: &[LotRow]) -> bool {
    let active: Vec<&LotRow> = lots.iter().filter(|l| l.is_active()).collect();
    if active.is_empty() {
        return false;
    }
    item.quantity = q2(active.iter().map(|l| l.quantity).sum());
    item.expiry_date = active.iter().filter_map(|l| l.expiry_date).min();
    if item.quantity > item.initial_quantity {
        item.initial_quantity = item.quantity;
    }
    true
}

/// 묶음별 차감 내역 `{"lot_id", "consumed", "remaining"}`.
#[derive(Debug, Clone, PartialEq)]
pub struct LotUsage {
    pub lot_id: i64,
    pub consumed: Decimal,
    pub remaining: Decimal,
}

impl LotUsage {
    fn to_json(&self) -> serde_json::Value {
        json!({
            "lot_id": self.lot_id,
            "consumed": decimal_to_f64(&self.consumed),
            "remaining": decimal_to_f64(&self.remaining),
        })
    }
}

pub fn usages_json(usages: &[LotUsage]) -> serde_json::Value {
    serde_json::Value::Array(usages.iter().map(LotUsage::to_json).collect())
}

/// FIFO 순서(`lots` 는 이미 FIFO 정렬)로 `amount` 를 차감한다. 0 이 된 묶음은 `CONSUMED`.
pub fn fifo_deduct(lots: &mut [LotRow], amount: Decimal) -> Vec<LotUsage> {
    let mut left = q2(amount);
    let mut usages = Vec::new();
    for lot in lots.iter_mut().filter(|l| l.status == "ACTIVE") {
        if left <= Decimal::ZERO {
            break;
        }
        let take = left.min(lot.quantity);
        lot.quantity = q2(lot.quantity - take);
        left = q2(left - take);
        if lot.quantity <= Decimal::ZERO {
            lot.quantity = q2(Decimal::ZERO);
            lot.status = "CONSUMED".into();
        }
        usages.push(LotUsage {
            lot_id: lot.id,
            consumed: q2(take),
            remaining: lot.quantity,
        });
    }
    usages
}

/// 증가분을 가장 최근에 만든(id 최대) ACTIVE 묶음에 더한다.
pub fn add_to_newest(lots: &mut [LotRow], amount: Decimal) {
    if let Some(lot) = lots
        .iter_mut()
        .filter(|l| l.status == "ACTIVE")
        .max_by_key(|l| l.id)
    {
        lot.quantity = q2(lot.quantity + amount);
        if lot.quantity > lot.initial_quantity {
            lot.initial_quantity = lot.quantity;
        }
    }
}

/// `PATCH /items/{id}` 의 `quantity`·`expiry_date` 를 묶음에 반영 (4.4 호환 규칙).
/// `new_expiry`: `Some(v)` 이면 기한을 `v` 로 바꾸려는 요청.
/// `quantity_delta`(Phase 136, 반올림·0 아님 검증됨): 잠근 묶음 합계에 더한 값을 새 수량으로 쓴다. 음수는
/// 수량을 줄이는 것과 같이 FIFO 차감, 양수는 최신 묶음에 더함. 결과가 0 이하면 `422 INVALID_QUANTITY_DELTA`
/// (다 먹음은 소비 API로).
/// 반환: 묶음이 여러 개인 품목의 수량을 줄여 FIFO 로 차감한 묶음 내역(Phase 118, 그 밖에는 빈 목록).
pub async fn apply_item_patch_to_lots(
    tx: &mut Tx,
    item: &mut ItemRow,
    new_quantity: Option<Decimal>,
    quantity_delta: Option<Decimal>,
    new_expiry: Option<Option<NaiveDate>>,
) -> AppResult<Vec<LotUsage>> {
    let originals = ensure_active_lots(tx, item).await?;
    let new_quantity = match quantity_delta {
        Some(delta) if !originals.is_empty() => {
            let total: Decimal = originals.iter().map(|l| l.quantity).sum();
            let target = q2(total + delta);
            if target <= Decimal::ZERO {
                return Err(AppError::new(
                    "INVALID_QUANTITY_DELTA",
                    "남은 수량보다 많이 뺄 수 없어요. 다 먹었으면 '다 먹음'으로 처리해 주세요.",
                    422,
                ));
            }
            check_quantity_total(&["body", "quantity_delta"], target)?;
            Some(target)
        }
        _ => new_quantity,
    };
    let expiry_changed = new_expiry.is_some_and(|e| e != item.expiry_date);
    let qty_changed = new_quantity.is_some_and(|q| q2(q) != item.quantity);
    if !expiry_changed && !qty_changed {
        return Ok(Vec::new());
    }
    let mut lots = originals.clone();
    let mut usages = Vec::new();
    match lots.len() {
        // 비활성 품목: 묶음 없이 기존처럼 품목 값만 바꾼다.
        0 => return Ok(usages),
        1 => {
            let lot = &mut lots[0];
            if let Some(q) = new_quantity {
                lot.quantity = q2(q);
                if lot.quantity > lot.initial_quantity {
                    lot.initial_quantity = lot.quantity;
                }
            }
            if let Some(e) = new_expiry {
                lot.expiry_date = e;
            }
        }
        _ => {
            if expiry_changed {
                return Err(AppError::new(
                    "ITEM_HAS_MULTIPLE_LOTS",
                    "묶음이 여러 개인 품목은 묶음별로 기한을 수정하세요.",
                    409,
                ));
            }
            if let Some(q) = new_quantity {
                let total: Decimal = lots.iter().map(|l| l.quantity).sum();
                let target = q2(q);
                match target.cmp(&total) {
                    std::cmp::Ordering::Less => {
                        usages = fifo_deduct(&mut lots, total - target);
                    }
                    std::cmp::Ordering::Greater => add_to_newest(&mut lots, target - total),
                    std::cmp::Ordering::Equal => {}
                }
            }
        }
    }
    save_lots(tx, &originals, &lots).await?;
    apply_cache(item, &lots);
    Ok(usages)
}

/// 품목 `expiry_type` 이 NONE 으로 바뀔 때: ACTIVE 묶음 기한을 모두 비우고 품목 캐시를 다시 계산.
pub async fn clear_active_lot_expiry(tx: &mut Tx, item: &mut ItemRow) -> AppResult<()> {
    ensure_active_lots(tx, item).await?;
    tx.execute(
        "UPDATE item_lots SET expiry_date = NULL, updated_at = $1 \
         WHERE item_id = $2 AND status = 'ACTIVE' AND expiry_date IS NOT NULL",
        params![utc_now(), item.id],
    )
    .await?;
    let lots = fetch_active_lots(tx, item.id).await?;
    apply_cache(item, &lots);
    Ok(())
}

async fn get_lot_or_404(tx: &mut Tx, item: &ItemRow, lot_id: i64) -> AppResult<LotRow> {
    let sql = format!("SELECT {LOT_COLUMNS} FROM item_lots WHERE id = $1");
    let lot = tx
        .fetch_optional(&sql, params![lot_id])
        .await?
        .as_ref()
        .map(LotRow::from_row)
        .transpose()?;
    match lot {
        Some(l) if l.item_id == item.id && l.household_id == item.household_id => Ok(l),
        _ => Err(AppError::not_found(
            "LOT_NOT_FOUND",
            "묶음을 찾을 수 없습니다.",
        )),
    }
}

fn lot_not_active() -> AppError {
    AppError::new(
        "LOT_NOT_ACTIVE",
        "이미 소비되었거나 폐기된 묶음입니다.",
        409,
    )
}

/// Phase 78: 소비·폐기로 끝난 품목은 다시 소비·폐기하거나 묶음을 고칠 수 없다(상태가 바뀌어 지난 통계가 달라짐).
pub fn require_item_active(item: &ItemRow) -> AppResult<()> {
    if item.status == "ACTIVE" {
        Ok(())
    } else {
        Err(AppError::new(
            "ITEM_NOT_ACTIVE",
            "이미 소비되었거나 폐기된 품목입니다.",
            409,
        ))
    }
}

fn require_active(lot: &LotRow) -> AppResult<()> {
    if lot.is_active() {
        Ok(())
    } else {
        Err(lot_not_active())
    }
}

// ---------------------------------------------------------------------------
// 입력 검증

/// 품목 생성 `lots[]` 원소 / 묶음 추가 본문.
#[derive(Debug, Clone, Deserialize)]
pub struct LotInput {
    #[serde(default, deserialize_with = "de_decimal_opt")]
    pub quantity: Option<Decimal>,
    #[serde(default)]
    pub expiry_date: Option<NaiveDate>,
    #[serde(default)]
    pub opened_at: Option<NaiveDate>,
    #[serde(default)]
    pub memo: Option<String>,
}

fn check_not_future(loc: &[&str], d: Option<NaiveDate>) -> AppResult<()> {
    if let Some(d) = d
        && d > today_kst()
    {
        return Err(AppError::validation(
            loc,
            "Value error, opened_at cannot be in the future",
        ));
    }
    Ok(())
}

pub fn check_expiry_allowed(
    loc: &[&str],
    expiry_type: &str,
    d: Option<NaiveDate>,
) -> AppResult<()> {
    if expiry_type == "NONE" && d.is_some() {
        return Err(AppError::validation(
            loc,
            "Value error, expiry_date must be null when expiry_type is NONE",
        ));
    }
    Ok(())
}

impl LotInput {
    /// `prefix`: 오류 위치 접두사 (예: `["body", "lots", "0"]` 또는 `["body"]`).
    pub fn validate(self, prefix: &[&str], expiry_type: &str) -> AppResult<NewLot> {
        let loc = |f: &'static str| -> Vec<&str> {
            let mut v = prefix.to_vec();
            v.push(f);
            v
        };
        let Some(quantity) = self.quantity else {
            return Err(AppError::validation_typed(
                &loc("quantity"),
                "missing",
                "Field required",
            ));
        };
        let quantity = check_quantity(&loc("quantity"), quantity)?;
        check_date_range(&loc("expiry_date"), self.expiry_date)?;
        check_date_range(&loc("opened_at"), self.opened_at)?;
        check_not_future(&loc("opened_at"), self.opened_at)?;
        // Phase 109: 정규화(공백 제거) 뒤 길이·여러 줄 규칙 검사
        let memo = opt_multiline_text(&loc("memo"), self.memo, LOT_MEMO_MAX)?;
        check_expiry_allowed(&loc("expiry_date"), expiry_type, self.expiry_date)?;
        Ok(NewLot {
            quantity: q2(quantity),
            initial_quantity: q2(quantity),
            expiry_date: self.expiry_date,
            opened_at: self.opened_at,
            memo,
        })
    }
}

/// 품목 생성 `lots` 배열 검증 (1~20개).
pub fn validate_create_lots(lots: Vec<LotInput>, expiry_type: &str) -> AppResult<Vec<NewLot>> {
    if lots.is_empty() {
        return Err(AppError::validation_typed(
            &["body", "lots"],
            "too_short",
            "List should have at least 1 item after validation, not 0",
        ));
    }
    if lots.len() > MAX_LOTS_PER_CREATE {
        return Err(AppError::validation_typed(
            &["body", "lots"],
            "too_long",
            format!(
                "List should have at most {MAX_LOTS_PER_CREATE} items after validation, not {}",
                lots.len()
            ),
        ));
    }
    let lots: Vec<NewLot> = lots
        .into_iter()
        .enumerate()
        .map(|(i, l)| {
            let idx = i.to_string();
            l.validate(&["body", "lots", idx.as_str()], expiry_type)
        })
        .collect::<AppResult<_>>()?;
    check_quantity_total(&["body", "lots"], lots.iter().map(|l| l.quantity).sum())?;
    Ok(lots)
}

// ---------------------------------------------------------------------------
// 라우트

fn lot_brief(lot: &LotRow) -> serde_json::Value {
    json!({
        "quantity": decimal_to_f64(&lot.quantity),
        "expiry_date": lot.expiry_date,
        "opened_at": lot.opened_at,
        "memo": lot.memo,
    })
}

/// 합치기 대상 품목 조회·잠금 (다른 가구 품목이면 `404 ITEM_NOT_FOUND`). 장보기 입고에서 사용.
pub async fn get_item_for_lot(tx: &mut Tx, household_id: i64, item_id: i64) -> AppResult<ItemRow> {
    get_item_for_update(tx, household_id, item_id).await
}

/// 묶음 추가 핵심 규칙(4.7): 품목이 ACTIVE 가 아니면 다시 ACTIVE 로 되돌리고 묶음을 추가한 뒤
/// 품목 캐시를 갱신하고 `LOT_ADDED` 이력을 남긴다. `extra` 는 이력 상세에 덧붙일 키.
/// `POST .../lots` 와 장보기 입고 합치기(Phase 38)가 함께 쓴다. 커밋은 호출자가 한다.
/// `quantity_loc`: 합계 상한을 넘을 때 오류 위치 (Phase 118: 묶음 추가는 `["body", "quantity"]`,
/// 장보기 입고 합치기는 `["body", "items", i, "quantity"]`).
pub async fn add_lot_to_item(
    tx: &mut Tx,
    original: &ItemRow,
    user_id: i64,
    new_lot: &NewLot,
    extra: serde_json::Map<String, serde_json::Value>,
    quantity_loc: &[&str],
) -> AppResult<i64> {
    let mut item = original.clone();
    let reactivated = item.status != "ACTIVE";
    if reactivated {
        // 비활성 품목에 남아 있을 수 있는 ACTIVE 묶음(구버전 서버가 처리한 경우)을 품목 상태로 정리
        tx.execute(
            "UPDATE item_lots SET status = $1, updated_at = $2 WHERE item_id = $3 AND status = 'ACTIVE'",
            params![&item.status, utc_now(), item.id],
        )
        .await?;
        // Phase 128: 되살린 품목도 ACTIVE 품목 수 상한에 센다 (호출자가 품목 행보다 먼저 `lock_item_capacity`)
        ensure_item_capacity(tx, item.household_id, 1).await?;
        item.status = "ACTIVE".into();
        item.initial_quantity = new_lot.quantity;
    } else {
        let active = ensure_active_lots(tx, &item).await?;
        let total: Decimal = active.iter().map(|l| l.quantity).sum();
        check_quantity_total(quantity_loc, total + new_lot.quantity)?;
        // 기준 수량은 표시용(남은 비율)이라 범위를 넘으면 최댓값으로 맞춘다.
        item.initial_quantity = q2(item.initial_quantity + new_lot.quantity).min(QUANTITY_MAX);
    }
    // Phase 128: 품목당 ACTIVE 묶음 상한 (되살린 품목은 위에서 묶음을 정리해 0개부터)
    ensure_lot_capacity(tx, item.id).await?;
    let lot_id = insert_lot(tx, item.id, item.household_id, user_id, new_lot).await?;
    let lots = fetch_active_lots(tx, item.id).await?;
    apply_cache(&mut item, &lots);
    item.updated_by = user_id;
    save_item_touch(tx, &item).await?;
    let mut detail = json!({
        "name": item.name,
        "lot_id": lot_id,
        "quantity": decimal_to_f64(&new_lot.quantity),
        "expiry_date": new_lot.expiry_date,
        "unit": item.unit,
        "reactivated": reactivated,
    });
    if let Some(obj) = detail.as_object_mut() {
        obj.extend(extra);
    }
    record_activity(
        tx,
        item.household_id,
        user_id,
        "ITEM",
        item.id,
        "LOT_ADDED",
        Some(detail),
    )
    .await?;
    Ok(lot_id)
}

/// `POST .../items/{item_id}/lots` — 묶음 추가 (다 먹은 품목이면 ACTIVE 로 복귀).
async fn add_lot(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
    ApiJson(body): ApiJson<LotInput>,
) -> AppResult<(StatusCode, Json<ItemResponse>)> {
    let household_id = member.household_id;
    let user_id = member.user.id;
    let mut tx = state.db.begin().await?;
    // Phase 128: 다 쓴 품목을 되살리면 ACTIVE 품목 수가 늘어나므로 품목 행보다 먼저 상한 잠금을 잡는다.
    lock_item_capacity(&mut tx, household_id).await?;
    let original = get_item_for_update(&mut tx, household_id, item_id).await?;
    let new_lot = body.validate(&["body"], &original.expiry_type)?;
    let extra = serde_json::Map::new();
    add_lot_to_item(
        &mut tx,
        &original,
        user_id,
        &new_lot,
        extra,
        &["body", "quantity"],
    )
    .await?;
    let resp = reload_response(&state, &mut tx, household_id, original.id).await?;
    tx.commit().await?;
    Ok((StatusCode::CREATED, Json(resp)))
}

#[derive(Debug, Deserialize)]
pub struct UpdateLotRequest {
    #[serde(default, deserialize_with = "de_decimal_opt")]
    quantity: Option<Decimal>,
    #[serde(default)]
    expiry_date: Option<NaiveDate>,
    #[serde(default)]
    clear_expiry_date: bool,
    #[serde(default)]
    opened_at: Option<NaiveDate>,
    #[serde(default)]
    clear_opened_at: bool,
    #[serde(default, deserialize_with = "present")]
    memo: Option<Option<String>>,
    #[serde(default)]
    clear_memo: bool,
}

/// `PATCH .../lots/{lot_id}` — 묶음 수량·기한·개봉일·메모 수정.
async fn update_lot(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id, lot_id)): ApiPath<(i64, i64, i64)>,
    ApiJson(body): ApiJson<UpdateLotRequest>,
) -> AppResult<Json<ItemResponse>> {
    if let Some(q) = body.quantity {
        check_quantity(&["body", "quantity"], q)?;
    }
    check_date_range(&["body", "expiry_date"], body.expiry_date)?;
    check_date_range(&["body", "opened_at"], body.opened_at)?;
    check_not_future(&["body", "opened_at"], body.opened_at)?;
    let memo = body
        .memo
        .map(|m| opt_multiline_text(&["body", "memo"], m, LOT_MEMO_MAX))
        .transpose()?;

    let household_id = member.household_id;
    let user_id = member.user.id;
    let mut tx = state.db.begin().await?;
    let original_item = get_item_for_update(&mut tx, household_id, item_id).await?;
    require_item_active(&original_item)?;
    let original = get_lot_or_404(&mut tx, &original_item, lot_id).await?;
    require_active(&original)?;
    if !body.clear_expiry_date {
        check_expiry_allowed(
            &["body", "expiry_date"],
            &original_item.expiry_type,
            body.expiry_date,
        )?;
    }

    let mut lot = original.clone();
    if let Some(q) = body.quantity {
        lot.quantity = q2(q);
        if lot.quantity > lot.initial_quantity {
            lot.initial_quantity = lot.quantity;
        }
    }
    if body.clear_expiry_date {
        lot.expiry_date = None;
    } else if body.expiry_date.is_some() {
        lot.expiry_date = body.expiry_date;
    }
    if body.clear_opened_at {
        lot.opened_at = None;
    } else if body.opened_at.is_some() {
        lot.opened_at = body.opened_at;
    }
    if body.clear_memo {
        lot.memo = None;
    } else if let Some(m) = memo {
        lot.memo = m;
    }
    if lot.quantity != original.quantity {
        let others: Decimal = fetch_active_lots(&mut tx, original_item.id)
            .await?
            .iter()
            .filter(|l| l.id != lot.id)
            .map(|l| l.quantity)
            .sum();
        check_quantity_total(&["body", "quantity"], others + lot.quantity)?;
    }
    save_lot(&mut tx, &original, &lot).await?;

    let mut item = original_item.clone();
    let lots = ensure_active_lots(&mut tx, &item).await?;
    apply_cache(&mut item, &lots);
    item.updated_by = user_id;
    save_item_touch(&mut tx, &item).await?;

    let before = lot_brief(&original);
    let after = lot_brief(&lot);
    let mut changed_before = serde_json::Map::new();
    let mut changed_after = serde_json::Map::new();
    for key in ["quantity", "expiry_date", "opened_at", "memo"] {
        if before[key] != after[key] {
            changed_before.insert(key.into(), before[key].clone());
            changed_after.insert(key.into(), after[key].clone());
        }
    }
    record_activity(
        &mut tx,
        household_id,
        user_id,
        "ITEM",
        item.id,
        "LOT_UPDATED",
        Some(json!({
            "name": item.name,
            "lot_id": lot.id,
            "before": changed_before,
            "after": changed_after,
            "unit": item.unit,
        })),
    )
    .await?;
    let resp = reload_response(&state, &mut tx, household_id, item.id).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

/// 묶음 1개 소비 (품목 소비 `lot_id` 지정 / 묶음 소비 라우트 공용). 커밋은 호출자가 한다.
pub async fn consume_single_lot(
    state: &AppState,
    tx: &mut Tx,
    member: &HouseholdMember,
    original_item: &ItemRow,
    lot_id: i64,
    body: &ConsumeItemRequest,
) -> AppResult<ItemResponse> {
    let household_id = member.household_id;
    let user_id = member.user.id;
    require_item_active(original_item)?;
    let original = get_lot_or_404(tx, original_item, lot_id).await?;
    require_active(&original)?;
    let mut lot = original.clone();
    let before = lot.quantity;
    let consumed = if let Some(remaining) = body.remaining_quantity {
        if q2(remaining) > before {
            return Err(AppError::new(
                "INVALID_REMAINING_QUANTITY",
                "남은 수량은 현재 보유 수량보다 클 수 없습니다.",
                422,
            ));
        }
        lot.quantity = q2(remaining);
        q2(before - lot.quantity)
    } else if body.amount.is_none_or(|a| a >= before) {
        lot.quantity = q2(Decimal::ZERO);
        before
    } else {
        let amount = q2(body.amount.unwrap_or_default());
        lot.quantity = q2(before - amount);
        amount
    };
    // Phase 118: 반올림한 소비량이 0 이면(남은 양 = 지금 양) 아무것도 바꾸지 않고 현재 상태를 돌려준다.
    if consumed <= Decimal::ZERO && lot.quantity > Decimal::ZERO {
        return reload_response(state, tx, household_id, original_item.id).await;
    }
    if lot.quantity <= Decimal::ZERO {
        lot.quantity = q2(Decimal::ZERO);
        lot.status = "CONSUMED".into();
    }
    save_lot(tx, &original, &lot).await?;

    let mut item = original_item.clone();
    let lots = fetch_active_lots(tx, item.id).await?;
    if !apply_cache(&mut item, &lots) {
        item.quantity = q2(Decimal::ZERO);
        item.status = "CONSUMED".into();
    }
    if let Some(note) = &body.note {
        item.memo = Some(note.clone());
    }
    item.updated_by = user_id;
    save_item_touch(tx, &item).await?;

    let usage = LotUsage {
        lot_id: lot.id,
        consumed,
        remaining: lot.quantity,
    };
    let mut detail = json!({
        "name": item.name,
        "consumed": decimal_to_f64(&consumed),
        "remaining": decimal_to_f64(&item.quantity),
        "unit": item.unit,
        "lot_id": lot.id,
        "lots": usages_json(&[usage]),
    });
    if let Some(note) = &body.note {
        detail["note"] = json!(note);
    }
    record_activity(
        tx,
        household_id,
        user_id,
        "ITEM",
        item.id,
        "CONSUMED",
        Some(detail),
    )
    .await?;
    reload_response(state, tx, household_id, item.id).await
}

/// `POST .../lots/{lot_id}/consume` — 이 묶음 기준 `amount`/`remaining_quantity`.
async fn consume_lot(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id, lot_id)): ApiPath<(i64, i64, i64)>,
    body: Bytes,
) -> AppResult<Json<ItemResponse>> {
    let body = parse_optional_body::<ConsumeItemRequest>(&body)?
        .map(ConsumeItemRequest::validate)
        .transpose()?
        .unwrap_or_default();
    let mut tx = state.db.begin().await?;
    let item = get_item_for_update(&mut tx, member.household_id, item_id).await?;
    let resp = consume_single_lot(&state, &mut tx, &member, &item, lot_id, &body).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

#[derive(Debug, Default, Deserialize)]
pub struct OpenLotRequest {
    #[serde(default, deserialize_with = "de_decimal_opt")]
    quantity: Option<Decimal>,
    #[serde(default)]
    expiry_date: Option<NaiveDate>,
    #[serde(default)]
    opened_at: Option<NaiveDate>,
}

/// `POST .../lots/{lot_id}/open` — 개봉. 일부 수량이면 묶음을 나눈다.
async fn open_lot(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id, lot_id)): ApiPath<(i64, i64, i64)>,
    body: Bytes,
) -> AppResult<Json<ItemResponse>> {
    let mut body = parse_optional_body::<OpenLotRequest>(&body)?.unwrap_or_default();
    // Phase 54: Phase 50 수량 기준(반올림 후 `> 0`, 상한).
    body.quantity = body
        .quantity
        .map(|q| check_quantity(&["body", "quantity"], q))
        .transpose()?;
    check_date_range(&["body", "expiry_date"], body.expiry_date)?;
    check_date_range(&["body", "opened_at"], body.opened_at)?;
    check_not_future(&["body", "opened_at"], body.opened_at)?;

    let household_id = member.household_id;
    let user_id = member.user.id;
    let mut tx = state.db.begin().await?;
    let original_item = get_item_for_update(&mut tx, household_id, item_id).await?;
    require_item_active(&original_item)?;
    let original = get_lot_or_404(&mut tx, &original_item, lot_id).await?;
    require_active(&original)?;
    if original.opened_at.is_some() {
        return Err(AppError::new(
            "LOT_ALREADY_OPENED",
            "이미 개봉한 묶음입니다.",
            409,
        ));
    }
    let open_qty = q2(body.quantity.unwrap_or(Decimal::ONE).min(original.quantity));
    if body.quantity.is_some_and(|q| q2(q) > original.quantity) {
        return Err(AppError::new(
            "INVALID_OPEN_QUANTITY",
            "개봉 수량은 묶음 수량보다 클 수 없습니다.",
            422,
        ));
    }
    if open_qty <= Decimal::ZERO {
        return Err(err_gt(&["body", "quantity"], "0"));
    }
    let opened_at = body.opened_at.unwrap_or_else(today_kst);
    let expiry = if original_item.expiry_type == "NONE" {
        None
    } else {
        body.expiry_date.or(original.expiry_date)
    };

    let mut lot = original.clone();
    let new_lot_id = if open_qty >= original.quantity {
        lot.opened_at = Some(opened_at);
        lot.expiry_date = expiry;
        save_lot(&mut tx, &original, &lot).await?;
        None
    } else {
        lot.quantity = q2(original.quantity - open_qty);
        // Phase 118: 나눠 간 만큼 처음 수량도 줄인다(먹지 않았는데 줄어든 것처럼 보이지 않게, 남은 양 아래로는 안 내려감).
        lot.initial_quantity = q2((original.initial_quantity - open_qty).max(lot.quantity));
        save_lot(&mut tx, &original, &lot).await?;
        // Phase 128: 일부 개봉으로 묶음을 나눌 때도 품목당 ACTIVE 묶음 상한을 지킨다
        ensure_lot_capacity(&mut tx, original_item.id).await?;
        let id = insert_lot(
            &mut tx,
            original_item.id,
            household_id,
            user_id,
            &NewLot {
                quantity: open_qty,
                initial_quantity: open_qty,
                expiry_date: expiry,
                opened_at: Some(opened_at),
                memo: original.memo.clone(),
            },
        )
        .await?;
        Some(id)
    };

    let mut item = original_item.clone();
    let lots = fetch_active_lots(&mut tx, item.id).await?;
    apply_cache(&mut item, &lots);
    item.updated_by = user_id;
    save_item_touch(&mut tx, &item).await?;
    record_activity(
        &mut tx,
        household_id,
        user_id,
        "ITEM",
        item.id,
        "LOT_OPENED",
        Some(json!({
            "name": item.name,
            "lot_id": original.id,
            "new_lot_id": new_lot_id,
            "quantity": decimal_to_f64(&open_qty),
            "opened_at": opened_at,
            "expiry_date": expiry,
            "unit": item.unit,
        })),
    )
    .await?;
    let resp = reload_response(&state, &mut tx, household_id, item.id).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

/// `POST .../lots/{lot_id}/discard` — 묶음 폐기 (마지막 묶음이면 품목도 DISCARDED).
async fn discard_lot(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id, lot_id)): ApiPath<(i64, i64, i64)>,
) -> AppResult<Json<ItemResponse>> {
    let household_id = member.household_id;
    let user_id = member.user.id;
    let mut tx = state.db.begin().await?;
    let original_item = get_item_for_update(&mut tx, household_id, item_id).await?;
    require_item_active(&original_item)?;
    let original = get_lot_or_404(&mut tx, &original_item, lot_id).await?;
    require_active(&original)?;
    let mut lot = original.clone();
    lot.status = "DISCARDED".into();
    save_lot(&mut tx, &original, &lot).await?;

    let mut item = original_item.clone();
    let lots = fetch_active_lots(&mut tx, item.id).await?;
    let item_discarded = !apply_cache(&mut item, &lots);
    if item_discarded {
        // 품목 폐기와 같이 폐기 시점 수량·기한은 그대로 남긴다.
        item.status = "DISCARDED".into();
    }
    item.updated_by = user_id;
    save_item_touch(&mut tx, &item).await?;
    record_activity(
        &mut tx,
        household_id,
        user_id,
        "ITEM",
        item.id,
        "LOT_DISCARDED",
        Some(json!({
            "name": item.name,
            "lot_id": lot.id,
            "quantity": decimal_to_f64(&lot.quantity),
            "unit": item.unit,
            "item_discarded": item_discarded,
        })),
    )
    .await?;
    let resp = reload_response(&state, &mut tx, household_id, item.id).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn lot(id: i64, qty: i64, exp: Option<u32>, opened: bool) -> LotRow {
        let d = |day: u32| NaiveDate::from_ymd_opt(2026, 12, day).unwrap();
        LotRow {
            id,
            item_id: 1,
            household_id: 1,
            quantity: Decimal::from(qty),
            initial_quantity: Decimal::from(qty),
            expiry_date: exp.map(d),
            opened_at: opened.then(|| d(10)),
            memo: None,
            status: "ACTIVE".into(),
            created_by: 1,
            created_at: Utc::now(),
            updated_at: Utc::now(),
        }
    }

    #[test]
    fn fifo_order_opened_then_expiry_nulls_last_then_id() {
        let mut lots = vec![
            lot(1, 1, None, false),
            lot(2, 1, Some(31), false),
            lot(3, 1, Some(20), false),
            lot(4, 1, Some(25), true),
            lot(5, 1, Some(20), false),
        ];
        sort_fifo(&mut lots);
        let ids: Vec<i64> = lots.iter().map(|l| l.id).collect();
        assert_eq!(ids, vec![4, 3, 5, 2, 1]);
    }

    #[test]
    fn fifo_deduct_spans_lots_and_marks_consumed() {
        let mut lots = vec![lot(1, 2, Some(20), false), lot(2, 1, Some(31), false)];
        let usages = fifo_deduct(&mut lots, Decimal::new(25, 1));
        assert_eq!(lots[0].status, "CONSUMED");
        assert_eq!(lots[0].quantity, Decimal::ZERO);
        assert_eq!(lots[1].status, "ACTIVE");
        assert_eq!(lots[1].quantity, Decimal::new(5, 1));
        assert_eq!(usages.len(), 2);
        assert_eq!(usages[1].consumed, Decimal::new(5, 1));

        let mut item_lots = lots.clone();
        add_to_newest(&mut item_lots, Decimal::ONE);
        assert_eq!(item_lots[1].quantity, Decimal::new(15, 1));
    }
}
