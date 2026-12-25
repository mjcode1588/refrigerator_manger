//! `app/api/routers/items.py` 포팅 — 재고 품목 CRUD/소비/폐기/통계/사진 업로드 URL.

pub mod common;
pub mod lots;
pub mod restore;

use std::collections::HashMap;

use axum::body::Bytes;
use axum::extract::State;
use axum::http::StatusCode;
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::{DateTime, Datelike, Duration, NaiveDate, TimeZone, Utc};
use rust_decimal::Decimal;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::json;

use crate::auth::HouseholdMember;
use crate::db::{DbKind, Row, Tx, Value};
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiPath, ApiQuery};
use crate::params;
use crate::services::activity::record_activity;
use crate::services::categories::{validate_category_code, validate_category_code_or_default};
use crate::services::household_lock::key_share_suffix;
use crate::services::locations::{StorageLocation, build_location_paths, collect_descendant_ids};
use crate::services::media::{
    MEDIA_UPLOAD_TTL_SECONDS, build_media_url, build_upload_url, check_media_key_claimable,
    claim_media_key, delete_media_file, extract_household_id_from_media_key,
    generate_item_image_keys, record_issued_media_keys, release_media_keys,
};
use crate::state::AppState;
use crate::time::{KST, serde_dt, today_kst, utc_now};
use common::{
    QueryMap, check_date_range, check_enum, check_len, check_opt_len, check_quantity,
    de_decimal_opt, decimal_to_f64, err_ge, err_gt, err_le, line_text, opt_multiline_text,
    placeholders, present, q2,
};
use lots::{
    LotInput, LotRow, LotUsage, NewLot, apply_cache, apply_item_patch_to_lots,
    clear_active_lot_expiry, ensure_active_lots, fetch_active_lots, fetch_active_lots_by_household,
    fifo_deduct, insert_lot, save_lots, to_lot_response, usages_json, validate_create_lots,
};

pub fn router() -> Router<AppState> {
    Router::new()
        .route(
            "/households/{household_id}/items",
            get(list_items).post(create_item),
        )
        .route(
            "/households/{household_id}/items/expiring",
            get(list_expiring_items),
        )
        .route(
            "/households/{household_id}/items/stats",
            get(get_monthly_item_stats),
        )
        .route(
            "/households/{household_id}/items/photo-upload-url",
            post(create_photo_upload_url),
        )
        .route(
            "/households/{household_id}/items/{item_id}",
            get(get_item).patch(update_item).delete(delete_item),
        )
        .route(
            "/households/{household_id}/items/{item_id}/consume",
            post(consume_item),
        )
        .route(
            "/households/{household_id}/items/{item_id}/discard",
            post(discard_item),
        )
        // Phase 154: 다 먹었어요·폐기 되돌리기 (24시간 안)
        .route(
            "/households/{household_id}/items/{item_id}/restore",
            post(restore::restore_item),
        )
        .merge(lots::router())
}

const EXPIRY_TYPES: &[&str] = &["USE_BY", "BEST_BEFORE", "NONE"];
const ITEM_STATUSES: &[&str] = &["ACTIVE", "CONSUMED", "DISCARDED"];

pub const ITEM_COLUMNS: &str = "id, household_id, location_id, name, category, quantity, initial_quantity, unit, \
     expiry_date, expiry_type, status, memo, detail_image_key, thumb_image_key, created_by, updated_by, \
     created_at, updated_at";

#[derive(Debug, Clone, PartialEq)]
pub struct ItemRow {
    pub id: i64,
    pub household_id: i64,
    pub location_id: i64,
    pub name: String,
    pub category: String,
    pub quantity: Decimal,
    pub initial_quantity: Decimal,
    pub unit: String,
    pub expiry_date: Option<NaiveDate>,
    pub expiry_type: String,
    pub status: String,
    pub memo: Option<String>,
    pub detail_image_key: Option<String>,
    pub thumb_image_key: Option<String>,
    pub created_by: i64,
    pub updated_by: i64,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
}

impl ItemRow {
    pub fn from_row(r: &Row) -> AppResult<Self> {
        Ok(ItemRow {
            id: r.get("id")?,
            household_id: r.get("household_id")?,
            location_id: r.get("location_id")?,
            name: r.get("name")?,
            category: r.get("category")?,
            quantity: r.get("quantity")?,
            initial_quantity: r.get("initial_quantity")?,
            unit: r.get("unit")?,
            expiry_date: r.get("expiry_date")?,
            expiry_type: r.get("expiry_type")?,
            status: r.get("status")?,
            memo: r.get("memo")?,
            detail_image_key: r.get("detail_image_key")?,
            thumb_image_key: r.get("thumb_image_key")?,
            created_by: r.get("created_by")?,
            updated_by: r.get("updated_by")?,
            created_at: r.get("created_at")?,
            updated_at: r.get("updated_at")?,
        })
    }

    /// 변경 가능한 컬럼만 비교 (SQLAlchemy dirty 판정과 동일하게 값이 바뀐 경우에만 UPDATE).
    fn differs(&self, other: &ItemRow) -> bool {
        self.location_id != other.location_id
            || self.name != other.name
            || self.category != other.category
            || self.quantity != other.quantity
            || self.initial_quantity != other.initial_quantity
            || self.unit != other.unit
            || self.expiry_date != other.expiry_date
            || self.expiry_type != other.expiry_type
            || self.status != other.status
            || self.memo != other.memo
            || self.detail_image_key != other.detail_image_key
            || self.thumb_image_key != other.thumb_image_key
            || self.updated_by != other.updated_by
    }
}

/// 변경된 경우에만 UPDATE (+ updated_at onupdate).
async fn save_item(tx: &mut Tx, original: &ItemRow, item: &ItemRow) -> AppResult<()> {
    if !item.differs(original) {
        return Ok(());
    }
    write_item(tx, item).await
}

/// 묶음 변경 시: 품목 캐시가 같아도 `updated_at` 을 갱신해 동기화·최근순 정렬에 반영한다.
async fn save_item_touch(tx: &mut Tx, item: &ItemRow) -> AppResult<()> {
    write_item(tx, item).await
}

/// Phase 54: `finished_at` 은 상태 전이 때만 바뀐다 — `ACTIVE` 로 돌아가면 NULL,
/// 다른 완료 상태(`CONSUMED`/`DISCARDED`)로 바뀌면 지금 시각, 같은 상태면 그대로.
/// (SET 절의 `status` 는 UPDATE 이전 값을 가리킨다.)
async fn write_item(tx: &mut Tx, item: &ItemRow) -> AppResult<()> {
    tx.execute(
        "UPDATE items SET location_id = $1, name = $2, category = $3, quantity = $4, initial_quantity = $5, \
         unit = $6, expiry_date = $7, expiry_type = $8, status = $9, memo = $10, detail_image_key = $11, \
         thumb_image_key = $12, updated_by = $13, updated_at = $14, \
         finished_at = CASE WHEN $9 = 'ACTIVE' THEN NULL WHEN status = $9 THEN finished_at ELSE $14 END \
         WHERE id = $15",
        params![
            item.location_id,
            &item.name,
            &item.category,
            item.quantity,
            item.initial_quantity,
            &item.unit,
            item.expiry_date,
            &item.expiry_type,
            &item.status,
            &item.memo,
            &item.detail_image_key,
            &item.thumb_image_key,
            item.updated_by,
            utc_now(),
            item.id
        ],
    )
    .await?;
    Ok(())
}

/// `compute_expiry_meta` — KST 오늘 기준 D-day 와 상태.
pub fn compute_expiry_meta(
    expiry_date: Option<NaiveDate>,
    alert_days: i64,
    today: NaiveDate,
) -> (Option<i64>, &'static str) {
    let Some(exp) = expiry_date else {
        return (None, "NONE");
    };
    let d_day = (exp - today).num_days();
    if d_day < 0 {
        (Some(d_day), "EXPIRED")
    } else if d_day == 0 {
        (Some(0), "TODAY")
    } else if d_day <= alert_days {
        (Some(d_day), "EXPIRING_SOON")
    } else {
        (Some(d_day), "SAFE")
    }
}

#[derive(Debug, Serialize)]
pub struct ItemResponse {
    pub id: i64,
    pub household_id: i64,
    pub location_id: i64,
    pub location_path: String,
    pub name: String,
    pub category: String,
    pub quantity: f64,
    pub initial_quantity: f64,
    pub unit: String,
    pub expiry_date: Option<NaiveDate>,
    pub expiry_type: String,
    pub d_day: Option<i64>,
    pub expiry_state: &'static str,
    pub status: String,
    pub memo: Option<String>,
    pub detail_image_key: Option<String>,
    pub thumb_image_key: Option<String>,
    pub detail_image_url: Option<String>,
    pub thumb_image_url: Option<String>,
    #[serde(with = "serde_dt")]
    pub updated_at: DateTime<Utc>,
    /// Phase 36: ACTIVE 묶음 (FIFO 순서). 품목이 ACTIVE 가 아니면 빈 배열.
    pub lots: Vec<lots::ItemLotResponse>,
    pub lot_count: usize,
}

fn to_item_response(
    state: &AppState,
    item: &ItemRow,
    paths: &HashMap<i64, String>,
    alert_days: i64,
    item_lots: &[LotRow],
) -> ItemResponse {
    let today = today_kst();
    let (d_day, expiry_state) = compute_expiry_meta(item.expiry_date, alert_days, today);
    let lots: Vec<lots::ItemLotResponse> = if item.status == "ACTIVE" {
        item_lots
            .iter()
            .filter(|l| l.status == "ACTIVE")
            .map(|l| to_lot_response(l, alert_days, today))
            .collect()
    } else {
        Vec::new()
    };
    ItemResponse {
        id: item.id,
        household_id: item.household_id,
        location_id: item.location_id,
        location_path: paths.get(&item.location_id).cloned().unwrap_or_default(),
        name: item.name.clone(),
        category: item.category.clone(),
        quantity: decimal_to_f64(&item.quantity),
        initial_quantity: decimal_to_f64(&item.initial_quantity),
        unit: item.unit.clone(),
        expiry_date: item.expiry_date,
        expiry_type: item.expiry_type.clone(),
        d_day,
        expiry_state,
        status: item.status.clone(),
        memo: item.memo.clone(),
        detail_image_key: item.detail_image_key.clone(),
        thumb_image_key: item.thumb_image_key.clone(),
        detail_image_url: build_media_url(&state.settings, item.detail_image_key.as_deref()),
        thumb_image_url: build_media_url(&state.settings, item.thumb_image_key.as_deref()),
        updated_at: item.updated_at,
        lot_count: lots.len(),
        lots,
    }
}

/// `_get_location_paths` → (locations, location_id → full_path)
async fn location_paths(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<(Vec<StorageLocation>, HashMap<i64, String>)> {
    let locations = crate::services::locations::list_household_locations(tx, household_id).await?;
    let paths = build_location_paths(&locations)
        .into_iter()
        .map(|(id, (_, p))| (id, p))
        .collect();
    Ok((locations, paths))
}

async fn fetch_item(tx: &mut Tx, item_id: i64) -> AppResult<Option<ItemRow>> {
    let sql = format!("SELECT {ITEM_COLUMNS} FROM items WHERE id = $1");
    tx.fetch_optional(&sql, params![item_id])
        .await?
        .as_ref()
        .map(ItemRow::from_row)
        .transpose()
}

async fn get_item_or_404(tx: &mut Tx, household_id: i64, item_id: i64) -> AppResult<ItemRow> {
    check_item_household(fetch_item(tx, item_id).await?, household_id)
}

fn check_item_household(item: Option<ItemRow>, household_id: i64) -> AppResult<ItemRow> {
    match item {
        Some(item) if item.household_id == household_id => Ok(item),
        _ => Err(AppError::not_found(
            "ITEM_NOT_FOUND",
            "품목을 찾을 수 없습니다.",
        )),
    }
}

/// 수량·묶음을 바꾸는 트랜잭션의 첫 조회 (Phase 51).
///
/// PostgreSQL(READ COMMITTED)에서는 `SELECT … FOR UPDATE` 로 품목 행을 잠가, 같은 품목에 대한
/// 동시 요청(소비·묶음 변경·수정·폐기)이 수량을 읽고 쓰는 동안 직렬화되게 한다.
/// SQLite 는 `BEGIN IMMEDIATE` 로 이미 쓰기 트랜잭션이 직렬화되므로 일반 조회와 같다.
async fn get_item_for_update(tx: &mut Tx, household_id: i64, item_id: i64) -> AppResult<ItemRow> {
    let lock = if tx.kind() == DbKind::Postgres {
        " FOR UPDATE"
    } else {
        ""
    };
    let sql = format!("SELECT {ITEM_COLUMNS} FROM items WHERE id = $1{lock}");
    let item = tx
        .fetch_optional(&sql, params![item_id])
        .await?
        .as_ref()
        .map(ItemRow::from_row)
        .transpose()?;
    check_item_household(item, household_id)
}

/// 보관 장소가 가구 소속인지 확인한다. PostgreSQL 에서는 장소 행을 `FOR KEY SHARE` 로 잠가, 같은 장소를
/// 삭제 중인 요청이 있으면 끝날 때까지 기다린 뒤 삭제됐으면 `false`(→ 404)가 되게 한다 (Phase 60).
async fn location_belongs(tx: &mut Tx, location_id: i64, household_id: i64) -> AppResult<bool> {
    let sql = format!(
        "SELECT household_id FROM storage_locations WHERE id = $1{}",
        key_share_suffix(tx)
    );
    let row = tx.fetch_optional(&sql, params![location_id]).await?;
    Ok(match row {
        Some(r) => r.get::<i64>("household_id")? == household_id,
        None => false,
    })
}

/// `_validate_item_image_key`. `kind` 는 `detail`·`thumb` — Phase 62 부터 키 종류도 맞아야 한다
/// (detail 키를 thumb 칸에 넣으면 한 파일을 두 칸이 가리켜 한쪽 교체가 다른 쪽 파일을 지운다).
fn validate_item_image_key(
    household_id: i64,
    key: Option<&str>,
    kind: &str,
) -> AppResult<Option<String>> {
    let Some(key) = key else {
        return Ok(None);
    };
    let clean = key.trim().trim_start_matches('/');
    if clean.is_empty() {
        return Ok(None);
    }
    let key_hh = extract_household_id_from_media_key(clean)?;
    if key_hh != household_id {
        return Err(AppError::new(
            "INVALID_MEDIA_KEY",
            "현재 가구에 속하지 않은 미디어 키입니다.",
            400,
        ));
    }
    if !clean.ends_with(&format!("_{kind}.webp")) {
        return Err(AppError::new(
            "INVALID_MEDIA_KEY",
            format!("{kind} 사진 키가 아닙니다."),
            400,
        ));
    }
    Ok(Some(clean.to_string()))
}

/// 응답 생성 (커밋 전 같은 트랜잭션에서 최신 행 + 경로 조회 — `db.refresh` 대응).
async fn reload_response(
    state: &AppState,
    tx: &mut Tx,
    household_id: i64,
    item_id: i64,
) -> AppResult<ItemResponse> {
    let item = fetch_item(tx, item_id)
        .await?
        .ok_or_else(|| AppError::internal("item vanished", "NoResultFound"))?;
    let (_, paths) = location_paths(tx, household_id).await?;
    let item_lots = fetch_active_lots(tx, item_id).await?;
    Ok(to_item_response(state, &item, &paths, 3, &item_lots))
}

fn qty_detail(item: &ItemRow) -> serde_json::Value {
    json!({
        "name": item.name,
        "quantity": decimal_to_f64(&item.quantity),
        "unit": item.unit,
    })
}

// ---------------------------------------------------------------------------
// 조회

/// Phase 50: 품목 검색어 `q` 최대 길이(문자 수). 넘으면 `422 string_too_long`.
const SEARCH_Q_MAX: usize = 100;

/// `LIKE` 패턴에서 `\`·`%`·`_` 를 글자 그대로 찾도록 이스케이프 (`ESCAPE '\'` 와 함께 사용).
fn escape_like(q: &str) -> String {
    let mut out = String::with_capacity(q.len());
    for c in q.chars() {
        if matches!(c, '\\' | '%' | '_') {
            out.push('\\');
        }
        out.push(c);
    }
    out
}

/// 끝난 상태(`CONSUMED`·`DISCARDED`) 품목 목록 최대 개수 (Phase 128).
pub const FINISHED_ITEMS_LIST_LIMIT: i64 = 500;

async fn list_items(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiQuery(query): ApiQuery<HashMap<String, String>>,
) -> AppResult<Json<Vec<ItemResponse>>> {
    let query = QueryMap(query);
    let location_id = query.int("location_id")?;
    let include_sub = query.boolean("include_sublocations", true)?;
    let status = query.literal("status", "ACTIVE", ITEM_STATUSES)?;
    let category = query.text("category", 30)?;
    let q = query.text("q", SEARCH_Q_MAX)?;
    let sort = query.literal("sort", "expiry", &["expiry", "recent", "name"])?;
    let household_id = member.household_id;

    let mut tx = state.db.begin().await?;
    let (locations, paths) = location_paths(&mut tx, household_id).await?;
    let mut sql =
        format!("SELECT {ITEM_COLUMNS} FROM items WHERE household_id = $1 AND status = $2");
    let mut p: Vec<Value> = params![household_id, &status];
    if let Some(loc_id) = location_id {
        if include_sub {
            let ids: Vec<i64> = collect_descendant_ids(&locations, loc_id)
                .into_iter()
                .collect();
            sql.push_str(&format!(
                " AND location_id IN ({})",
                placeholders(p.len() + 1, ids.len())
            ));
            p.extend(ids.into_iter().map(Value::from));
        } else {
            p.push(Value::from(loc_id));
            sql.push_str(&format!(" AND location_id = ${}", p.len()));
        }
    }
    if let Some(cat) = category.as_deref().map(str::trim)
        && !cat.is_empty()
    {
        p.push(Value::from(cat.to_uppercase()));
        sql.push_str(&format!(" AND category = ${}", p.len()));
    }
    if let Some(q) = q.as_deref().map(str::trim)
        && !q.is_empty()
    {
        p.push(Value::from(format!("%{}%", escape_like(q))));
        let n = p.len();
        sql.push_str(&format!(
            " AND (LOWER(name) LIKE LOWER(${n}) ESCAPE '\\' \
             OR LOWER(memo) LIKE LOWER(${n}) ESCAPE '\\')"
        ));
    }
    if status == "ACTIVE" {
        sql.push_str(" ORDER BY id");
    } else {
        // Phase 128: 끝난 품목(소비·폐기)은 끝난 시각(없으면 수정 시각) 최근 순으로 최대 500개만 (ACTIVE 는 전부)
        sql.push_str(&format!(
            " ORDER BY COALESCE(finished_at, updated_at) DESC, id DESC LIMIT {FINISHED_ITEMS_LIST_LIMIT}"
        ));
    }
    let mut items: Vec<ItemRow> = tx
        .fetch_all(&sql, p)
        .await?
        .iter()
        .map(ItemRow::from_row)
        .collect::<AppResult<_>>()?;
    let lots_by_item = if status == "ACTIVE" {
        fetch_active_lots_by_household(&mut tx, household_id).await?
    } else {
        HashMap::new()
    };
    tx.commit().await?;

    match sort.as_str() {
        "expiry" => items.sort_by(|a, b| {
            (
                a.expiry_date.is_none(),
                a.expiry_date.unwrap_or(NaiveDate::MAX),
                a.id,
            )
                .cmp(&(
                    b.expiry_date.is_none(),
                    b.expiry_date.unwrap_or(NaiveDate::MAX),
                    b.id,
                ))
        }),
        "recent" => items.sort_by_key(|a| std::cmp::Reverse((a.updated_at, a.id))),
        _ => items.sort_by_key(|a| (a.name.to_lowercase(), a.id)),
    }
    Ok(Json(
        items
            .iter()
            .map(|it| {
                let l = lots_by_item.get(&it.id).map(Vec::as_slice).unwrap_or(&[]);
                to_item_response(&state, it, &paths, 3, l)
            })
            .collect(),
    ))
}

async fn list_expiring_items(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiQuery(query): ApiQuery<HashMap<String, String>>,
) -> AppResult<Json<Vec<ItemResponse>>> {
    let query = QueryMap(query);
    let within_days = query.int("within_days")?.unwrap_or(7);
    if within_days < 0 {
        return Err(err_ge(&["query", "within_days"], "0"));
    }
    if within_days > 90 {
        return Err(err_le(&["query", "within_days"], "90"));
    }
    let household_id = member.household_id;
    let cutoff = today_kst() + Duration::days(within_days);
    let mut tx = state.db.begin().await?;
    let (_, paths) = location_paths(&mut tx, household_id).await?;
    let sql = format!(
        "SELECT {ITEM_COLUMNS} FROM items WHERE household_id = $1 AND status = 'ACTIVE' \
         AND expiry_date IS NOT NULL AND expiry_date <= $2 ORDER BY expiry_date, id"
    );
    let items: Vec<ItemRow> = tx
        .fetch_all(&sql, params![household_id, cutoff])
        .await?
        .iter()
        .map(ItemRow::from_row)
        .collect::<AppResult<_>>()?;
    let lots_by_item = fetch_active_lots_by_household(&mut tx, household_id).await?;
    tx.commit().await?;
    Ok(Json(
        items
            .iter()
            .map(|it| {
                let l = lots_by_item.get(&it.id).map(Vec::as_slice).unwrap_or(&[]);
                to_item_response(&state, it, &paths, within_days, l)
            })
            .collect(),
    ))
}

#[derive(Debug, Serialize)]
pub struct MonthlyItemStatsResponse {
    pub month: String,
    pub consumed_count: i64,
    pub discarded_count: i64,
    pub consumption_rate_percent: Option<i64>,
    pub top_discarded_category: Option<String>,
    /// Phase 212: 그 달에 폐기한 품목(최근 순, 최대 [`DISCARDED_NAMES_LIMIT`]개). `discarded_count` 와 같은 집계에서 나온다.
    pub discarded_items: Vec<DiscardedItemName>,
}

#[derive(Debug, Serialize)]
pub struct DiscardedItemName {
    pub name: String,
    pub category: String,
}

/// Phase 212: 통계 카드에 보여 줄 폐기 품목 이름 상한.
const DISCARDED_NAMES_LIMIT: i64 = 30;

async fn get_monthly_item_stats(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiQuery(query): ApiQuery<HashMap<String, String>>,
) -> AppResult<Json<MonthlyItemStatsResponse>> {
    let query = QueryMap(query);
    let month = query.string("month", None)?;
    let (year, mon, target_month) = match month {
        Some(m) => {
            let valid = m.len() == 7
                && m.as_bytes()[4] == b'-'
                && m.bytes()
                    .enumerate()
                    .all(|(i, b)| i == 4 || b.is_ascii_digit());
            if !valid {
                return Err(AppError::validation_typed(
                    &["query", "month"],
                    "string_pattern_mismatch",
                    "String should match pattern '^\\d{4}-\\d{2}$'",
                ));
            }
            let year: i32 = m[..4].parse().unwrap_or(0);
            let mon: u32 = m[5..].parse().unwrap_or(0);
            if !(1..=12).contains(&mon) {
                return Err(AppError::new(
                    "INVALID_MONTH",
                    "올바른 월(YYYY-MM) 형식이 아닙니다.",
                    400,
                ));
            }
            (year, mon, m)
        }
        None => {
            let now = Utc::now().with_timezone(&KST);
            (
                now.year(),
                now.month(),
                format!("{:04}-{:02}", now.year(), now.month()),
            )
        }
    };
    let (ny, nm) = if mon == 12 {
        (year + 1, 1)
    } else {
        (year, mon + 1)
    };
    let kst_midnight = |y: i32, m: u32| -> AppResult<DateTime<Utc>> {
        // Phase 83: 서울 시간대 역사상 자정이 없거나 두 번인 달(예: 1948-06)은 `single()` 이 None 이라
        // `500` 이었다. 이른 쪽을 쓰고, 자정이 없으면 고정 +09:00 으로 계산한다.
        KST.with_ymd_and_hms(y, m, 1, 0, 0, 0)
            .earliest()
            .map(|d| d.with_timezone(&Utc))
            .or_else(|| {
                chrono::FixedOffset::east_opt(9 * 3600)?
                    .with_ymd_and_hms(y, m, 1, 0, 0, 0)
                    .single()
                    .map(|d| d.with_timezone(&Utc))
            })
            .ok_or_else(|| AppError::internal("invalid month boundary", "ValueError"))
    };
    let start_utc = kst_midnight(year, mon)?;
    let end_utc = kst_midnight(ny, nm)?;

    // Phase 226: 끝난 품목은 지워지지 않아 한 달치를 모두 읽어 메모리에서 세면 끝없이 커진다.
    // 개수·최다 폐기 카테고리는 DB 에서 묶어 세고, 이름은 최근 등록 순으로 상한까지만 따로 읽는다.
    let mut tx = state.db.begin().await?;
    let groups = tx
        .fetch_all(
            "SELECT status, category, COUNT(*) AS n, MIN(id) AS first_id FROM items WHERE household_id = $1 \
             AND status IN ('CONSUMED', 'DISCARDED') \
             AND COALESCE(finished_at, updated_at) >= $2 AND COALESCE(finished_at, updated_at) < $3 \
             GROUP BY status, category",
            params![member.household_id, start_utc, end_utc],
        )
        .await?;
    let name_rows = tx
        .fetch_all(
            "SELECT name, category FROM items WHERE household_id = $1 \
             AND status = 'DISCARDED' \
             AND COALESCE(finished_at, updated_at) >= $2 AND COALESCE(finished_at, updated_at) < $3 \
             ORDER BY id DESC LIMIT $4",
            params![
                member.household_id,
                start_utc,
                end_utc,
                DISCARDED_NAMES_LIMIT
            ],
        )
        .await?;
    tx.commit().await?;

    let mut consumed = 0i64;
    let mut discarded = 0i64;
    // Counter.most_common(1): 최빈값, 동률이면 먼저 등장한 값(= 첫 품목 id 가 가장 작은 카테고리)
    let mut top: Option<(String, i64, i64)> = None;
    for r in &groups {
        let st: String = r.get("status")?;
        let n: i64 = r.get("n")?;
        if st == "CONSUMED" {
            consumed += n;
        } else if st == "DISCARDED" {
            discarded += n;
            let first_id: i64 = r.get("first_id")?;
            if top.as_ref().is_none_or(|(_, best, best_first)| {
                n > *best || (n == *best && first_id < *best_first)
            }) {
                top = Some((r.get("category")?, n, first_id));
            }
        }
    }
    let mut discarded_items: Vec<DiscardedItemName> = Vec::with_capacity(name_rows.len());
    for r in &name_rows {
        discarded_items.push(DiscardedItemName {
            name: r.get("name")?,
            category: r.get("category")?,
        });
    }
    let total = consumed + discarded;
    // Python round() 은 banker's rounding
    let rate =
        (total > 0).then(|| ((consumed as f64 / total as f64) * 100.0).round_ties_even() as i64);
    Ok(Json(MonthlyItemStatsResponse {
        month: target_month,
        consumed_count: consumed,
        discarded_count: discarded,
        consumption_rate_percent: rate,
        top_discarded_category: top.map(|(k, _, _)| k),
        discarded_items,
    }))
}

// ---------------------------------------------------------------------------
// 사진 업로드 URL

#[derive(Debug, Deserialize)]
pub struct PhotoUploadUrlRequest {
    detail_size_bytes: i64,
    thumb_size_bytes: i64,
    #[serde(default = "default_content_type")]
    content_type: String,
}

fn default_content_type() -> String {
    "image/webp".to_string()
}

#[derive(Debug, Serialize)]
pub struct PhotoUploadUrlResponse {
    pub detail_image_key: String,
    pub thumb_image_key: String,
    pub detail_upload_url: String,
    pub thumb_upload_url: String,
    pub expires_in_seconds: i64,
}

async fn create_photo_upload_url(
    State(state): State<AppState>,
    crate::extract::ClientIp(ip): crate::extract::ClientIp,
    member: HouseholdMember,
    ApiJson(body): ApiJson<PhotoUploadUrlRequest>,
) -> AppResult<Json<PhotoUploadUrlResponse>> {
    // Phase 129: 발급도 IP당 분당 상한 (업로드 `PUT` 과 별도 버킷).
    state.check_rate_limit(crate::rate_limit::Bucket::MediaUploadUrl, &ip)?;
    // Phase 108: 업로드(`PUT /media/...`)와 같은 설정 값으로 검사한다 (운영자가 한도를 낮추면 발급 단계에서 거절).
    let max_detail = i64::try_from(state.settings.media_max_detail_bytes).unwrap_or(i64::MAX);
    let max_thumb = i64::try_from(state.settings.media_max_thumb_bytes).unwrap_or(i64::MAX);
    if body.detail_size_bytes <= 0 {
        return Err(err_gt(&["body", "detail_size_bytes"], "0"));
    }
    if body.detail_size_bytes > max_detail {
        return Err(err_le(
            &["body", "detail_size_bytes"],
            &max_detail.to_string(),
        ));
    }
    if body.thumb_size_bytes <= 0 {
        return Err(err_gt(&["body", "thumb_size_bytes"], "0"));
    }
    if body.thumb_size_bytes > max_thumb {
        return Err(err_le(
            &["body", "thumb_size_bytes"],
            &max_thumb.to_string(),
        ));
    }
    if body.content_type.trim().to_lowercase() != "image/webp" {
        return Err(AppError::validation(
            &["body", "content_type"],
            "Value error, Only image/webp is supported",
        ));
    }
    let (detail, thumb) = generate_item_image_keys(member.household_id);
    // Phase 62: 발급 기록 — 발급된 키만 업로드·품목 연결을 허용한다.
    let mut tx = state.db.begin().await?;
    // Phase 129: 가구당 미사용 키·사진 수 상한. 같은 가구의 동시 발급은 잠금으로 직렬화해 상한을 넘지 않게 한다.
    crate::services::household_lock::lock_household(
        &mut tx,
        member.household_id,
        crate::services::household_lock::HouseholdLockScope::MediaUploads,
    )
    .await?;
    crate::services::media::check_media_issue_quota(
        &mut tx,
        &state.settings,
        member.household_id,
        2,
    )
    .await?;
    record_issued_media_keys(
        &mut tx,
        member.household_id,
        member.user.id,
        &[&detail, &thumb],
    )
    .await?;
    tx.commit().await?;
    Ok(Json(PhotoUploadUrlResponse {
        detail_upload_url: build_upload_url(&state.settings, &detail),
        thumb_upload_url: build_upload_url(&state.settings, &thumb),
        detail_image_key: detail,
        thumb_image_key: thumb,
        expires_in_seconds: MEDIA_UPLOAD_TTL_SECONDS,
    }))
}

// ---------------------------------------------------------------------------
// 생성/수정

#[derive(Debug, Deserialize)]
pub struct CreateItemRequest {
    location_id: i64,
    name: String,
    #[serde(default = "default_category")]
    category: String,
    #[serde(default, deserialize_with = "de_decimal_opt")]
    quantity: Option<Decimal>,
    #[serde(default = "default_unit")]
    unit: String,
    #[serde(default)]
    expiry_date: Option<NaiveDate>,
    #[serde(default = "default_expiry_type")]
    expiry_type: String,
    #[serde(default)]
    memo: Option<String>,
    #[serde(default)]
    detail_image_key: Option<String>,
    #[serde(default)]
    thumb_image_key: Option<String>,
    /// Phase 36: 있으면 최상위 quantity·expiry_date 는 무시하고 묶음별로 등록.
    #[serde(default)]
    lots: Option<Vec<LotInput>>,
}

fn default_category() -> String {
    "ETC".to_string()
}
fn default_unit() -> String {
    "개".to_string()
}
fn default_expiry_type() -> String {
    "USE_BY".to_string()
}

impl CreateItemRequest {
    /// → (본문, 등록할 묶음들). `lots` 가 없으면 `quantity`(기본 1)·`expiry_date` 로 묶음 1개.
    fn validate(mut self) -> AppResult<(Self, Vec<NewLot>)> {
        self.name = line_text(&["body", "name"], &self.name, 1, 150)?;
        self.category = line_text(&["body", "category"], &self.category, 1, 30)?.to_uppercase();
        check_len(&["body", "category"], &self.category, 1, 30)?;
        let lots_input = self.lots.take();
        let quantity = self.quantity.unwrap_or(Decimal::ONE);
        if lots_input.is_none() {
            check_quantity(&["body", "quantity"], quantity)?;
        }
        self.unit = line_text(&["body", "unit"], &self.unit, 1, 30)?;
        check_enum(&["body", "expiry_type"], &self.expiry_type, EXPIRY_TYPES)?;
        self.memo = opt_multiline_text(&["body", "memo"], self.memo, 500)?;
        check_date_range(&["body", "expiry_date"], self.expiry_date)?;
        check_opt_len(
            &["body", "detail_image_key"],
            self.detail_image_key.as_deref(),
            0,
            255,
        )?;
        check_opt_len(
            &["body", "thumb_image_key"],
            self.thumb_image_key.as_deref(),
            0,
            255,
        )?;
        let lots = match lots_input {
            Some(lots) => validate_create_lots(lots, &self.expiry_type)?,
            None => {
                // Phase 78: 묶음 없이 등록해도 기한 없음(NONE) 품목에는 기한을 둘 수 없다
                lots::check_expiry_allowed(
                    &["body", "expiry_date"],
                    &self.expiry_type,
                    self.expiry_date,
                )?;
                vec![NewLot {
                    quantity: q2(quantity),
                    initial_quantity: q2(quantity),
                    expiry_date: self.expiry_date,
                    opened_at: None,
                    memo: None,
                }]
            }
        };
        Ok((self, lots))
    }
}

async fn create_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(body): ApiJson<CreateItemRequest>,
) -> AppResult<(StatusCode, Json<ItemResponse>)> {
    let (body, new_lots) = body.validate()?;
    let quantity = q2(new_lots.iter().map(|l| l.quantity).sum());
    let expiry_date = new_lots.iter().filter_map(|l| l.expiry_date).min();
    let household_id = member.household_id;
    let user_id = member.user.id;

    let mut tx = state.db.begin().await?;
    // Phase 83: 카테고리(공유 잠금) → 장소 순 (household_lock 잠금 순서)
    let category = validate_category_code_or_default(&mut tx, household_id, &body.category).await?;
    // Phase 128: 가구당 ACTIVE 품목 수 상한 (카테고리 공유 잠금 다음, 장소 행보다 먼저)
    lots::lock_item_capacity(&mut tx, household_id).await?;
    lots::ensure_item_capacity(&mut tx, household_id, 1).await?;
    if !location_belongs(&mut tx, body.location_id, household_id).await? {
        return Err(AppError::not_found(
            "LOCATION_NOT_FOUND",
            "보관 장소를 찾을 수 없습니다.",
        ));
    }
    let detail_key =
        validate_item_image_key(household_id, body.detail_image_key.as_deref(), "detail")?;
    let thumb_key =
        validate_item_image_key(household_id, body.thumb_image_key.as_deref(), "thumb")?;
    // Phase 62: 발급·업로드된, 다른 품목이 쓰지 않는 키만 (행 잠금 → 아래에서 연결 기록)
    for key in [&detail_key, &thumb_key].into_iter().flatten() {
        check_media_key_claimable(&mut tx, household_id, key, None).await?;
    }
    let now = utc_now();
    let id = tx
        .insert_returning_id(
            "INSERT INTO items (household_id, location_id, name, category, quantity, initial_quantity, unit, \
             expiry_date, expiry_type, status, memo, detail_image_key, thumb_image_key, created_by, updated_by, \
             created_at, updated_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, 'ACTIVE', $10, $11, $12, $13, $14, $15, $16) \
             RETURNING id",
            params![
                household_id,
                body.location_id,
                &body.name,
                &category,
                quantity,
                quantity,
                &body.unit,
                expiry_date,
                &body.expiry_type,
                &body.memo,
                &detail_key,
                &thumb_key,
                user_id,
                user_id,
                now,
                now
            ],
        )
        .await?;
    for key in [&detail_key, &thumb_key].into_iter().flatten() {
        claim_media_key(&mut tx, key, id).await?;
    }
    for lot in &new_lots {
        insert_lot(&mut tx, id, household_id, user_id, lot).await?;
    }
    let mut detail = json!({
        "name": body.name,
        "quantity": decimal_to_f64(&quantity),
        "unit": body.unit,
    });
    if new_lots.len() > 1 {
        detail["lot_count"] = json!(new_lots.len());
    }
    record_activity(
        &mut tx,
        household_id,
        user_id,
        "ITEM",
        id,
        "CREATED",
        Some(detail),
    )
    .await?;
    let resp = reload_response(&state, &mut tx, household_id, id).await?;
    tx.commit().await?;
    Ok((StatusCode::CREATED, Json(resp)))
}

async fn get_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
) -> AppResult<Json<ItemResponse>> {
    let mut tx = state.db.begin().await?;
    let item = get_item_or_404(&mut tx, member.household_id, item_id).await?;
    let (_, paths) = location_paths(&mut tx, member.household_id).await?;
    let item_lots = fetch_active_lots(&mut tx, item.id).await?;
    tx.commit().await?;
    Ok(Json(to_item_response(&state, &item, &paths, 3, &item_lots)))
}

#[derive(Debug, Deserialize)]
pub struct UpdateItemRequest {
    #[serde(default)]
    location_id: Option<i64>,
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    category: Option<String>,
    #[serde(default, deserialize_with = "de_decimal_opt")]
    quantity: Option<Decimal>,
    /// Phase 136: 지금(잠근) 수량에 더하거나 뺄 차이. `quantity` 와 함께 보낼 수 없다.
    /// 다른 가족의 소비·묶음 추가와 겹쳐도 기기의 오래된 수량으로 덮어쓰지 않는다.
    #[serde(default, deserialize_with = "de_decimal_opt")]
    quantity_delta: Option<Decimal>,
    #[serde(default)]
    unit: Option<String>,
    #[serde(default)]
    expiry_date: Option<NaiveDate>,
    #[serde(default)]
    clear_expiry_date: bool,
    #[serde(default)]
    expiry_type: Option<String>,
    #[serde(default, deserialize_with = "present")]
    memo: Option<Option<String>>,
    #[serde(default)]
    clear_memo: bool,
    #[serde(default)]
    detail_image_key: Option<String>,
    #[serde(default)]
    thumb_image_key: Option<String>,
    #[serde(default)]
    clear_images: bool,
}

impl UpdateItemRequest {
    fn validate(mut self) -> AppResult<Self> {
        if let Some(n) = self.name.take() {
            self.name = Some(line_text(&["body", "name"], &n, 1, 150)?);
        }
        if let Some(c) = self.category.take() {
            let c = line_text(&["body", "category"], &c, 1, 30)?.to_uppercase();
            check_len(&["body", "category"], &c, 1, 30)?;
            self.category = Some(c);
        }
        if let Some(q) = self.quantity {
            check_quantity(&["body", "quantity"], q)?;
        }
        if let Some(d) = self.quantity_delta {
            // Phase 136: 반올림 후 0 이 아니고, 크기는 수량 상한 이내
            let d = q2(d);
            if d.is_zero() {
                return Err(AppError::validation_typed(
                    &["body", "quantity_delta"],
                    "value_error",
                    "Value error, quantity_delta must not be 0",
                ));
            }
            check_quantity(&["body", "quantity_delta"], d.abs())?;
            self.quantity_delta = Some(d);
        }
        if self.quantity.is_some() && self.quantity_delta.is_some() {
            return Err(AppError::validation(
                &["body"],
                "Value error, Provide either quantity or quantity_delta, not both",
            ));
        }
        if let Some(u) = self.unit.take() {
            self.unit = Some(line_text(&["body", "unit"], &u, 1, 30)?);
        }
        check_date_range(&["body", "expiry_date"], self.expiry_date)?;
        if let Some(et) = &self.expiry_type {
            check_enum(&["body", "expiry_type"], et, EXPIRY_TYPES)?;
        }
        if let Some(m) = self.memo.take() {
            self.memo = Some(opt_multiline_text(&["body", "memo"], m, 500)?);
        }
        check_opt_len(
            &["body", "detail_image_key"],
            self.detail_image_key.as_deref(),
            0,
            255,
        )?;
        check_opt_len(
            &["body", "thumb_image_key"],
            self.thumb_image_key.as_deref(),
            0,
            255,
        )?;
        Ok(self)
    }
}

/// Phase 136: 끝난 품목에 온 PATCH 가 수량·기한을 바꾸려 하는지. 지금 값과 같은 값(구버전 앱이 모든 칸을
/// 보내는 경우)은 바꾸지 않는 것으로 보고, 차이(`quantity_delta`)는 늘 바꾸는 것으로 본다.
fn finished_item_patch_changes_stock(item: &ItemRow, body: &UpdateItemRequest) -> bool {
    body.quantity_delta.is_some()
        || body.quantity.is_some_and(|q| q2(q) != item.quantity)
        || body
            .expiry_date
            .is_some_and(|e| Some(e) != item.expiry_date)
        || (body.clear_expiry_date && item.expiry_date.is_some())
        // Phase 191: 기한 유형만 바꿔도 묶음의 날짜와 어긋난다(`기한 없음`인데 되살리면 날짜가 살아남)
        || body
            .expiry_type
            .as_deref()
            .is_some_and(|t| t != item.expiry_type)
}

async fn update_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
    ApiJson(body): ApiJson<UpdateItemRequest>,
) -> AppResult<Json<ItemResponse>> {
    let body = body.validate()?;
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    // Phase 83: 카테고리는 공유 잠금을 잡으므로 장소·품목 행보다 먼저 확인한다.
    let new_category = match &body.category {
        Some(c) => Some(validate_category_code(&mut tx, household_id, c).await?),
        None => None,
    };
    // Phase 63: 장소 → 품목 순으로 잠근다(생성·`냉장고에 넣기`·장소 연쇄 삭제와 같은 순서). 품목을
    // 먼저 잠그면 대상 장소를 `FOR UPDATE` 로 잠그고 품목을 지우려는 연쇄 삭제와 교착한다.
    let target_location = match body.location_id {
        Some(loc_id) => Some((
            loc_id,
            location_belongs(&mut tx, loc_id, household_id).await?,
        )),
        None => None,
    };
    let original = get_item_for_update(&mut tx, household_id, item_id).await?;
    // Phase 136: 다 쓰거나 버린 품목의 수량·기한은 바꾸지 않는다(늦게 온 수정이 `남은 2`처럼 되살리는 것 방지).
    // 이름·메모·카테고리·장소·사진은 그대로 고칠 수 있다(Phase 118). 지금 값과 같은 값은 변경으로 보지 않는다.
    if original.status != "ACTIVE" && finished_item_patch_changes_stock(&original, &body) {
        return Err(AppError::new(
            "ITEM_NOT_ACTIVE",
            "이미 다 쓰거나 버린 품목이라 수량·기한을 바꿀 수 없어요.",
            409,
        ));
    }
    let mut item = original.clone();
    let mut moved = false;

    if let Some((loc_id, belongs)) = target_location
        && loc_id != item.location_id
    {
        if !belongs {
            return Err(AppError::not_found(
                "LOCATION_NOT_FOUND",
                "이동할 보관 장소를 찾을 수 없습니다.",
            ));
        }
        item.location_id = loc_id;
        moved = true;
    }
    if let Some(n) = &body.name {
        item.name = n.clone();
    }
    if let Some(c) = new_category {
        item.category = c;
    }
    // Phase 36: quantity·expiry_date 는 묶음에 반영한 뒤 캐시로 다시 계산 (4.4 호환 규칙).
    // 묶음이 여러 개인데 기한을 바꾸려 하면 409 — 다른 필드도 바꾸지 않도록 가장 먼저 처리한다.
    // expiry_type 을 NONE 으로 바꾸면 ACTIVE 묶음 기한을 모두 비운다(묶음 개수 무관) → 기한 변경 요청은 무시.
    let lots_applied = item.status == "ACTIVE";
    let to_none = lots_applied && body.expiry_type.as_deref() == Some("NONE");
    // Phase 78: 기한 없음(NONE)으로 남는 품목에 기한을 넣을 수 없다(묶음 수정과 같은 규칙)
    if !to_none && !body.clear_expiry_date {
        let effective_type = body.expiry_type.as_deref().unwrap_or(&item.expiry_type);
        lots::check_expiry_allowed(&["body", "expiry_date"], effective_type, body.expiry_date)?;
    }
    let new_expiry = if to_none {
        None
    } else if body.clear_expiry_date {
        Some(None)
    } else {
        body.expiry_date.map(Some)
    };
    // Phase 118: 묶음 여러 개 품목의 수량을 줄이면 FIFO 로 차감한 묶음 내역을 활동에 남긴다.
    let mut patch_lot_usages: Vec<LotUsage> = Vec::new();
    if lots_applied {
        patch_lot_usages = apply_item_patch_to_lots(
            &mut tx,
            &mut item,
            body.quantity,
            body.quantity_delta,
            new_expiry,
        )
        .await?;
    }
    if to_none {
        clear_active_lot_expiry(&mut tx, &mut item).await?;
    }
    if lots_applied
        && (body.quantity.is_some() || body.quantity_delta.is_some())
        && item.quantity > item.initial_quantity
    {
        item.initial_quantity = item.quantity;
    }
    if let Some(u) = &body.unit {
        item.unit = u.clone();
    }
    if !lots_applied && let Some(e) = new_expiry {
        item.expiry_date = e;
    }
    if let Some(et) = &body.expiry_type {
        item.expiry_type = et.clone();
    }
    if body.clear_memo {
        item.memo = None;
    } else if let Some(m) = &body.memo {
        item.memo = m.clone();
    }
    let mut released_keys: Vec<String> = Vec::new();
    if body.clear_images {
        released_keys.extend(item.detail_image_key.take().filter(|k| !k.is_empty()));
        released_keys.extend(item.thumb_image_key.take().filter(|k| !k.is_empty()));
    } else {
        let item_id = item.id;
        for (kind, requested, slot) in [
            ("detail", &body.detail_image_key, &mut item.detail_image_key),
            ("thumb", &body.thumb_image_key, &mut item.thumb_image_key),
        ] {
            if requested.is_none() {
                continue;
            }
            let new_key = validate_item_image_key(household_id, requested.as_deref(), kind)?;
            if new_key.as_ref() == slot.as_ref() {
                // 지금 쓰는 키를 그대로 보내면 바뀌는 것이 없다 (마이그레이션 전 키 포함).
                continue;
            }
            if let Some(k) = &new_key {
                // Phase 62: 발급·업로드된, 다른 품목이 쓰지 않는 키만 연결
                check_media_key_claimable(&mut tx, household_id, k, Some(item_id)).await?;
                claim_media_key(&mut tx, k, item_id).await?;
            }
            released_keys.extend(slot.take().filter(|k| !k.is_empty()));
            *slot = new_key;
        }
    }
    // 교체·삭제된 키의 발급 기록을 지우고, 커밋 뒤 지울 파일을 정한다 (다른 품목이 쓰는 파일은 남김).
    let files_to_delete = release_media_keys(&mut tx, item.id, &released_keys).await?;
    item.updated_by = member.user.id;

    save_item(&mut tx, &original, &item).await?;
    let mut detail = qty_detail(&item);
    if !patch_lot_usages.is_empty() {
        detail["lots"] = usages_json(&patch_lot_usages);
    }
    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "ITEM",
        item.id,
        if moved { "MOVED" } else { "UPDATED" },
        Some(detail),
    )
    .await?;
    let resp = reload_response(&state, &mut tx, household_id, item.id).await?;
    tx.commit().await?;
    for key in &files_to_delete {
        delete_media_file(&state.settings, Some(key)).await;
    }
    Ok(Json(resp))
}

// ---------------------------------------------------------------------------
// 소비/폐기/삭제

#[derive(Debug, Default, Deserialize)]
pub struct ConsumeItemRequest {
    #[serde(default, deserialize_with = "de_decimal_opt")]
    amount: Option<Decimal>,
    #[serde(default, deserialize_with = "de_decimal_opt")]
    remaining_quantity: Option<Decimal>,
    #[serde(default)]
    note: Option<String>,
    /// Phase 36: 지정하면 그 묶음 기준 소비 (`POST .../lots/{lot_id}/consume` 과 같음).
    #[serde(default)]
    lot_id: Option<i64>,
}

impl ConsumeItemRequest {
    fn validate(mut self) -> AppResult<Self> {
        // Phase 54: Phase 50 수량 기준(반올림 후 `> 0`, 상한) — 반올림한 값으로 바꿔 둔다.
        self.amount = self
            .amount
            .map(|a| check_quantity(&["body", "amount"], a))
            .transpose()?;
        if self.remaining_quantity.is_some_and(|r| r < Decimal::ZERO) {
            return Err(err_ge(&["body", "remaining_quantity"], "0"));
        }
        // Phase 109: 정규화(공백 제거 포함) 후 여러 줄 규칙·길이 검사
        self.note = opt_multiline_text(&["body", "note"], self.note, 200)?;
        if self.amount.is_some() && self.remaining_quantity.is_some() {
            return Err(AppError::validation(
                &["body"],
                "Value error, Provide either amount or remaining_quantity, not both",
            ));
        }
        Ok(self)
    }
}

/// `body: Model | None = None` — 빈 본문/null 이면 None.
fn parse_optional_body<T: DeserializeOwned>(bytes: &[u8]) -> AppResult<Option<T>> {
    if bytes.iter().all(|b| b.is_ascii_whitespace()) {
        return Ok(None);
    }
    if bytes.iter().find(|b| !b.is_ascii_whitespace()) == Some(&b'[') {
        return Err(AppError::validation_typed(
            &["body"],
            "model_attributes_type",
            "Input should be a valid dictionary or object to extract fields from",
        ));
    }
    let de = &mut serde_json::Deserializer::from_slice(bytes);
    match serde_path_to_error::deserialize::<_, Option<T>>(de) {
        Ok(v) => Ok(v),
        Err(e) => {
            let path = e.path().to_string();
            let inner = e.into_inner();
            if inner.is_syntax() || inner.is_eof() {
                Err(AppError::validation_typed(
                    &["body"],
                    "json_invalid",
                    "JSON decode error",
                ))
            } else {
                let mut loc = vec!["body".to_string()];
                if !path.is_empty() && path != "." {
                    loc.extend(path.split('.').map(str::to_string));
                }
                let loc_ref: Vec<&str> = loc.iter().map(String::as_str).collect();
                Err(AppError::validation(&loc_ref, inner.to_string()))
            }
        }
    }
}

async fn consume_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
    body: Bytes,
) -> AppResult<Json<ItemResponse>> {
    let body = parse_optional_body::<ConsumeItemRequest>(&body)?
        .map(ConsumeItemRequest::validate)
        .transpose()?
        .unwrap_or_default();
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    let original = get_item_for_update(&mut tx, household_id, item_id).await?;
    if let Some(lot_id) = body.lot_id {
        let resp =
            lots::consume_single_lot(&state, &mut tx, &member, &original, lot_id, &body).await?;
        tx.commit().await?;
        return Ok(Json(resp));
    }
    // Phase 78: 끝난 품목을 다시 소비하면 폐기 ↔ 소비로 바뀌고 `finished_at` 이 바뀌어 지난 통계가 달라진다
    lots::require_item_active(&original)?;
    let resp = consume_item_fifo(&state, &mut tx, &member, &original, &body).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

/// ACTIVE 품목의 품목 단위 소비 — 합계 기준 `amount`/`remaining_quantity` 를 FIFO 로 묶음에 분배.
async fn consume_item_fifo(
    state: &AppState,
    tx: &mut Tx,
    member: &HouseholdMember,
    original: &ItemRow,
    body: &ConsumeItemRequest,
) -> AppResult<ItemResponse> {
    let household_id = member.household_id;
    let originals = ensure_active_lots(tx, original).await?;
    let before = q2(originals.iter().map(|l| l.quantity).sum());
    let consume = if let Some(remaining) = body.remaining_quantity {
        if q2(remaining) > before {
            return Err(AppError::new(
                "INVALID_REMAINING_QUANTITY",
                "남은 수량은 현재 보유 수량보다 클 수 없습니다.",
                422,
            ));
        }
        q2(before - q2(remaining))
    } else if body.amount.is_none_or(|a| a >= before) {
        before
    } else {
        q2(body.amount.unwrap_or_default())
    };
    // Phase 118: 반올림한 소비량이 0 이면(남은 양 = 지금 양) 활동·메모·`updated_at` 을 바꾸지 않고 현재 상태를 돌려준다.
    if consume <= Decimal::ZERO && before > Decimal::ZERO {
        return reload_response(state, tx, household_id, original.id).await;
    }
    let mut item_lots = originals.clone();
    let usages: Vec<LotUsage> = fifo_deduct(&mut item_lots, consume);
    save_lots(tx, &originals, &item_lots).await?;
    let mut item = original.clone();
    if !apply_cache(&mut item, &item_lots) {
        item.quantity = q2(Decimal::ZERO);
        item.status = "CONSUMED".into();
    }
    if let Some(note) = &body.note {
        item.memo = Some(note.clone());
    }
    item.updated_by = member.user.id;

    let mut detail = json!({
        "name": item.name,
        "consumed": decimal_to_f64(&consume),
        "remaining": decimal_to_f64(&item.quantity),
        "unit": item.unit,
        "lots": usages_json(&usages),
    });
    if let Some(note) = &body.note {
        detail["note"] = json!(note);
    }
    save_item_touch(tx, &item).await?;
    record_activity(
        tx,
        household_id,
        member.user.id,
        "ITEM",
        item.id,
        "CONSUMED",
        Some(detail),
    )
    .await?;
    reload_response(state, tx, household_id, item.id).await
}

async fn discard_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
) -> AppResult<Json<ItemResponse>> {
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    let original = get_item_for_update(&mut tx, household_id, item_id).await?;
    lots::require_item_active(&original)?;
    // Phase 154: 버린 묶음을 활동 기록에 남겨 `되돌리기`(restore)가 그 묶음만 되살리게 한다.
    let discarded_lots = ensure_active_lots(&mut tx, &original).await?;
    let mut item = original.clone();
    item.status = "DISCARDED".into();
    item.updated_by = member.user.id;
    // Phase 36: ACTIVE 묶음도 전부 폐기 (품목 수량·기한 캐시는 폐기 시점 값 유지 — 기존 동작)
    tx.execute(
        "UPDATE item_lots SET status = 'DISCARDED', updated_at = $1 WHERE item_id = $2 AND status = 'ACTIVE'",
        params![utc_now(), item.id],
    )
    .await?;
    save_item(&mut tx, &original, &item).await?;
    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "ITEM",
        item.id,
        "DISCARDED",
        Some({
            let mut d = qty_detail(&item);
            d["lots"] = json!(
                discarded_lots
                    .iter()
                    .map(|l| json!({"lot_id": l.id, "quantity": decimal_to_f64(&l.quantity)}))
                    .collect::<Vec<_>>()
            );
            d
        }),
    )
    .await?;
    let resp = reload_response(&state, &mut tx, household_id, item.id).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

async fn delete_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
) -> AppResult<Json<serde_json::Value>> {
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    let item = get_item_for_update(&mut tx, household_id, item_id).await?;
    let old_keys: Vec<String> = [&item.detail_image_key, &item.thumb_image_key]
        .into_iter()
        .flatten()
        .filter(|k| !k.is_empty())
        .cloned()
        .collect();
    let old_keys = release_media_keys(&mut tx, item_id, &old_keys).await?;
    tx.execute("DELETE FROM items WHERE id = $1", params![item_id])
        .await?;
    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "ITEM",
        item_id,
        "DELETED",
        Some(json!({"name": item.name})),
    )
    .await?;
    tx.commit().await?;
    for key in &old_keys {
        delete_media_file(&state.settings, Some(key)).await;
    }
    Ok(Json(json!({"status": "ok"})))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn expiry_meta_matches_python() {
        let today = NaiveDate::from_ymd_opt(2026, 1, 10).unwrap();
        let d = |n: i64| Some(today + Duration::days(n));
        assert_eq!(compute_expiry_meta(None, 3, today), (None, "NONE"));
        assert_eq!(compute_expiry_meta(d(-1), 3, today), (Some(-1), "EXPIRED"));
        assert_eq!(compute_expiry_meta(d(0), 3, today), (Some(0), "TODAY"));
        assert_eq!(
            compute_expiry_meta(d(3), 3, today),
            (Some(3), "EXPIRING_SOON")
        );
        assert_eq!(compute_expiry_meta(d(4), 3, today), (Some(4), "SAFE"));
        assert_eq!(q2(Decimal::new(125, 3)).to_string(), "0.12");
        assert_eq!(common::QUANTITY_MAX, Decimal::new(9_999_999_999, 2));
        assert_eq!(escape_like(r"50%_a\b"), r"50\%\_a\\b");
    }
}
