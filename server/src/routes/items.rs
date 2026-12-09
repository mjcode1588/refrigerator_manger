//! `app/api/routers/items.py` 포팅 — 재고 품목 CRUD/소비/폐기/통계/사진 업로드 URL.

pub mod common;

use std::collections::HashMap;

use axum::body::Bytes;
use axum::extract::State;
use axum::http::StatusCode;
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::{DateTime, Datelike, Duration, NaiveDate, TimeZone, Utc};
use rust_decimal::Decimal;
use serde::{Deserialize, Serialize};
use serde_json::json;

use crate::auth::HouseholdMember;
use crate::db::{Row, Tx, Value};
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiPath, ApiQuery};
use crate::params;
use crate::services::activity::record_activity;
use crate::services::categories::validate_category_code;
use crate::services::locations::{StorageLocation, build_location_paths, collect_descendant_ids};
use crate::services::media::{
    build_media_url, build_upload_url, delete_media_file, extract_household_id_from_media_key,
    generate_item_image_keys,
};
use crate::state::AppState;
use crate::time::{KST, serde_dt, today_kst, utc_now};
use common::{
    QueryMap, blank_to_none, check_enum, check_len, check_opt_len, de_decimal_opt, decimal_to_f64,
    err_ge, err_gt, err_le, placeholders, present,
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
    tx.execute(
        "UPDATE items SET location_id = $1, name = $2, category = $3, quantity = $4, initial_quantity = $5, \
         unit = $6, expiry_date = $7, expiry_type = $8, status = $9, memo = $10, detail_image_key = $11, \
         thumb_image_key = $12, updated_by = $13, updated_at = $14 WHERE id = $15",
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
}

fn to_item_response(
    state: &AppState,
    item: &ItemRow,
    paths: &HashMap<i64, String>,
    alert_days: i64,
) -> ItemResponse {
    let (d_day, expiry_state) = compute_expiry_meta(item.expiry_date, alert_days, today_kst());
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
    match fetch_item(tx, item_id).await? {
        Some(item) if item.household_id == household_id => Ok(item),
        _ => Err(AppError::not_found(
            "ITEM_NOT_FOUND",
            "품목을 찾을 수 없습니다.",
        )),
    }
}

async fn location_belongs(tx: &mut Tx, location_id: i64, household_id: i64) -> AppResult<bool> {
    let row = tx
        .fetch_optional(
            "SELECT household_id FROM storage_locations WHERE id = $1",
            params![location_id],
        )
        .await?;
    Ok(match row {
        Some(r) => r.get::<i64>("household_id")? == household_id,
        None => false,
    })
}

/// `_validate_item_image_key`
fn validate_item_image_key(household_id: i64, key: Option<&str>) -> AppResult<Option<String>> {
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
    Ok(to_item_response(state, &item, &paths, 3))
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

async fn list_items(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiQuery(query): ApiQuery<HashMap<String, String>>,
) -> AppResult<Json<Vec<ItemResponse>>> {
    let query = QueryMap(query);
    let location_id = query.int("location_id")?;
    let include_sub = query.boolean("include_sublocations", true)?;
    let status = query.literal("status", "ACTIVE", ITEM_STATUSES)?;
    let category = query.string("category", Some(30))?;
    let q = query.string("q", None)?;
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
        p.push(Value::from(format!("%{q}%")));
        let n = p.len();
        sql.push_str(&format!(
            " AND (LOWER(name) LIKE LOWER(${n}) OR LOWER(memo) LIKE LOWER(${n}))"
        ));
    }
    sql.push_str(" ORDER BY id");
    let mut items: Vec<ItemRow> = tx
        .fetch_all(&sql, p)
        .await?
        .iter()
        .map(ItemRow::from_row)
        .collect::<AppResult<_>>()?;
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
            .map(|it| to_item_response(&state, it, &paths, 3))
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
    tx.commit().await?;
    Ok(Json(
        items
            .iter()
            .map(|it| to_item_response(&state, it, &paths, within_days))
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
}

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
        KST.with_ymd_and_hms(y, m, 1, 0, 0, 0)
            .single()
            .map(|d| d.with_timezone(&Utc))
            .ok_or_else(|| AppError::internal("invalid month boundary", "ValueError"))
    };
    let start_utc = kst_midnight(year, mon)?;
    let end_utc = kst_midnight(ny, nm)?;

    let mut tx = state.db.begin().await?;
    let rows = tx
        .fetch_all(
            "SELECT status, category FROM items WHERE household_id = $1 \
             AND status IN ('CONSUMED', 'DISCARDED') AND updated_at >= $2 AND updated_at < $3 ORDER BY id",
            params![member.household_id, start_utc, end_utc],
        )
        .await?;
    tx.commit().await?;

    let mut consumed = 0i64;
    let mut discarded_cats: Vec<String> = Vec::new();
    for r in &rows {
        let st: String = r.get("status")?;
        if st == "CONSUMED" {
            consumed += 1;
        } else if st == "DISCARDED" {
            discarded_cats.push(r.get("category")?);
        }
    }
    let discarded = discarded_cats.len() as i64;
    let total = consumed + discarded;
    // Python round() 은 banker's rounding
    let rate =
        (total > 0).then(|| ((consumed as f64 / total as f64) * 100.0).round_ties_even() as i64);
    // Counter.most_common(1): 최빈값, 동률이면 먼저 등장한 값
    let mut counts: Vec<(String, usize)> = Vec::new();
    for c in &discarded_cats {
        match counts.iter_mut().find(|(k, _)| k == c) {
            Some(e) => e.1 += 1,
            None => counts.push((c.clone(), 1)),
        }
    }
    let mut top: Option<(String, usize)> = None;
    for (k, n) in counts {
        if top.as_ref().is_none_or(|(_, best)| n > *best) {
            top = Some((k, n));
        }
    }
    Ok(Json(MonthlyItemStatsResponse {
        month: target_month,
        consumed_count: consumed,
        discarded_count: discarded,
        consumption_rate_percent: rate,
        top_discarded_category: top.map(|(k, _)| k),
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
    member: HouseholdMember,
    ApiJson(body): ApiJson<PhotoUploadUrlRequest>,
) -> AppResult<Json<PhotoUploadUrlResponse>> {
    if body.detail_size_bytes <= 0 {
        return Err(err_gt(&["body", "detail_size_bytes"], "0"));
    }
    if body.detail_size_bytes > 512000 {
        return Err(err_le(&["body", "detail_size_bytes"], "512000"));
    }
    if body.thumb_size_bytes <= 0 {
        return Err(err_gt(&["body", "thumb_size_bytes"], "0"));
    }
    if body.thumb_size_bytes > 102400 {
        return Err(err_le(&["body", "thumb_size_bytes"], "102400"));
    }
    if body.content_type.trim().to_lowercase() != "image/webp" {
        return Err(AppError::validation(
            &["body", "content_type"],
            "Value error, Only image/webp is supported",
        ));
    }
    let (detail, thumb) = generate_item_image_keys(member.household_id);
    Ok(Json(PhotoUploadUrlResponse {
        detail_upload_url: build_upload_url(&state.settings, &detail),
        thumb_upload_url: build_upload_url(&state.settings, &thumb),
        detail_image_key: detail,
        thumb_image_key: thumb,
        expires_in_seconds: 300,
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
    fn validate(mut self) -> AppResult<(Self, Decimal)> {
        self.name = self.name.trim().to_string();
        check_len(&["body", "name"], &self.name, 1, 150)?;
        self.category = self.category.trim().to_uppercase();
        check_len(&["body", "category"], &self.category, 1, 30)?;
        let quantity = self.quantity.unwrap_or(Decimal::ONE);
        if quantity <= Decimal::ZERO {
            return Err(err_gt(&["body", "quantity"], "0"));
        }
        self.unit = self.unit.trim().to_string();
        check_len(&["body", "unit"], &self.unit, 1, 30)?;
        check_enum(&["body", "expiry_type"], &self.expiry_type, EXPIRY_TYPES)?;
        self.memo = blank_to_none(self.memo);
        check_opt_len(&["body", "memo"], self.memo.as_deref(), 0, 500)?;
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
        Ok((self, quantity))
    }
}

async fn create_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(body): ApiJson<CreateItemRequest>,
) -> AppResult<(StatusCode, Json<ItemResponse>)> {
    let (body, quantity) = body.validate()?;
    let household_id = member.household_id;
    let user_id = member.user.id;

    let mut tx = state.db.begin().await?;
    if !location_belongs(&mut tx, body.location_id, household_id).await? {
        return Err(AppError::not_found(
            "LOCATION_NOT_FOUND",
            "보관 장소를 찾을 수 없습니다.",
        ));
    }
    let category = validate_category_code(&mut tx, household_id, &body.category).await?;
    let detail_key = validate_item_image_key(household_id, body.detail_image_key.as_deref())?;
    let thumb_key = validate_item_image_key(household_id, body.thumb_image_key.as_deref())?;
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
                body.expiry_date,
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
    record_activity(
        &mut tx,
        household_id,
        user_id,
        "ITEM",
        id,
        "CREATED",
        Some(json!({
            "name": body.name,
            "quantity": decimal_to_f64(&quantity),
            "unit": body.unit,
        })),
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
    tx.commit().await?;
    Ok(Json(to_item_response(&state, &item, &paths, 3)))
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
            let n = n.trim().to_string();
            check_len(&["body", "name"], &n, 1, 150)?;
            self.name = Some(n);
        }
        if let Some(c) = self.category.take() {
            let c = c.trim().to_uppercase();
            check_len(&["body", "category"], &c, 1, 30)?;
            self.category = Some(c);
        }
        if self.quantity.is_some_and(|q| q <= Decimal::ZERO) {
            return Err(err_gt(&["body", "quantity"], "0"));
        }
        if let Some(u) = self.unit.take() {
            let u = u.trim().to_string();
            check_len(&["body", "unit"], &u, 1, 30)?;
            self.unit = Some(u);
        }
        if let Some(et) = &self.expiry_type {
            check_enum(&["body", "expiry_type"], et, EXPIRY_TYPES)?;
        }
        if let Some(m) = self.memo.take() {
            let m = blank_to_none(m);
            check_opt_len(&["body", "memo"], m.as_deref(), 0, 500)?;
            self.memo = Some(m);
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

async fn update_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
    ApiJson(body): ApiJson<UpdateItemRequest>,
) -> AppResult<Json<ItemResponse>> {
    let body = body.validate()?;
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    let original = get_item_or_404(&mut tx, household_id, item_id).await?;
    let mut item = original.clone();
    let mut moved = false;

    if let Some(loc_id) = body.location_id
        && loc_id != item.location_id
    {
        if !location_belongs(&mut tx, loc_id, household_id).await? {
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
    if let Some(c) = &body.category {
        item.category = validate_category_code(&mut tx, household_id, c).await?;
    }
    if let Some(q) = body.quantity {
        item.quantity = q;
        if q > item.initial_quantity {
            item.initial_quantity = q;
        }
    }
    if let Some(u) = &body.unit {
        item.unit = u.clone();
    }
    if body.clear_expiry_date {
        item.expiry_date = None;
    } else if body.expiry_date.is_some() {
        item.expiry_date = body.expiry_date;
    }
    if let Some(et) = &body.expiry_type {
        item.expiry_type = et.clone();
    }
    if body.clear_memo {
        item.memo = None;
    } else if let Some(m) = &body.memo {
        item.memo = m.clone();
    }
    let mut files_to_delete: Vec<String> = Vec::new();
    if body.clear_images {
        files_to_delete.extend(item.detail_image_key.take().filter(|k| !k.is_empty()));
        files_to_delete.extend(item.thumb_image_key.take().filter(|k| !k.is_empty()));
    } else {
        if body.detail_image_key.is_some() {
            let new_key = validate_item_image_key(household_id, body.detail_image_key.as_deref())?;
            if let Some(old) = &item.detail_image_key
                && !old.is_empty()
                && Some(old) != new_key.as_ref()
            {
                files_to_delete.push(old.clone());
            }
            item.detail_image_key = new_key;
        }
        if body.thumb_image_key.is_some() {
            let new_key = validate_item_image_key(household_id, body.thumb_image_key.as_deref())?;
            if let Some(old) = &item.thumb_image_key
                && !old.is_empty()
                && Some(old) != new_key.as_ref()
            {
                files_to_delete.push(old.clone());
            }
            item.thumb_image_key = new_key;
        }
    }
    item.updated_by = member.user.id;

    save_item(&mut tx, &original, &item).await?;
    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "ITEM",
        item.id,
        if moved { "MOVED" } else { "UPDATED" },
        Some(qty_detail(&item)),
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
}

impl ConsumeItemRequest {
    fn validate(mut self) -> AppResult<Self> {
        if self.amount.is_some_and(|a| a <= Decimal::ZERO) {
            return Err(err_gt(&["body", "amount"], "0"));
        }
        if self.remaining_quantity.is_some_and(|r| r < Decimal::ZERO) {
            return Err(err_ge(&["body", "remaining_quantity"], "0"));
        }
        // max_length 검증 후 after-validator 에서 공백 정규화
        check_opt_len(&["body", "note"], self.note.as_deref(), 0, 200)?;
        self.note = blank_to_none(self.note);
        if self.amount.is_some() && self.remaining_quantity.is_some() {
            return Err(AppError::validation(
                &["body"],
                "Value error, Provide either amount or remaining_quantity, not both",
            ));
        }
        Ok(self)
    }
}

/// `body: ConsumeItemRequest | None = None` — 빈 본문/null 이면 None.
fn parse_optional_consume_body(bytes: &[u8]) -> AppResult<Option<ConsumeItemRequest>> {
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
    match serde_path_to_error::deserialize::<_, Option<ConsumeItemRequest>>(de) {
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

fn q2(d: Decimal) -> Decimal {
    // Decimal.quantize(Decimal("0.01")) — 기본 ROUND_HALF_EVEN
    let mut r = d.round_dp(2);
    r.rescale(2);
    r
}

async fn consume_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
    body: Bytes,
) -> AppResult<Json<ItemResponse>> {
    let body = parse_optional_consume_body(&body)?
        .map(ConsumeItemRequest::validate)
        .transpose()?
        .unwrap_or_default();
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    let original = get_item_or_404(&mut tx, household_id, item_id).await?;
    let mut item = original.clone();
    let before = item.quantity;

    let consumed_amount;
    if let Some(remaining) = body.remaining_quantity {
        if remaining > before {
            return Err(AppError::new(
                "INVALID_REMAINING_QUANTITY",
                "남은 수량은 현재 보유 수량보다 클 수 없습니다.",
                422,
            ));
        }
        item.quantity = q2(remaining);
        consumed_amount = q2(before - item.quantity);
        if item.quantity <= Decimal::ZERO {
            item.quantity = q2(Decimal::ZERO);
            item.status = "CONSUMED".into();
        }
    } else if body.amount.is_none_or(|a| a >= before) {
        item.quantity = q2(Decimal::ZERO);
        item.status = "CONSUMED".into();
        consumed_amount = before;
    } else {
        let amount = body.amount.unwrap_or_default();
        item.quantity = q2(before - amount);
        consumed_amount = q2(amount);
    }
    if let Some(note) = &body.note {
        item.memo = Some(note.clone());
    }
    item.updated_by = member.user.id;

    let mut detail = json!({
        "name": item.name,
        "consumed": decimal_to_f64(&consumed_amount),
        "remaining": decimal_to_f64(&item.quantity),
        "unit": item.unit,
    });
    if let Some(note) = &body.note {
        detail["note"] = json!(note);
    }
    save_item(&mut tx, &original, &item).await?;
    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "ITEM",
        item.id,
        "CONSUMED",
        Some(detail),
    )
    .await?;
    let resp = reload_response(&state, &mut tx, household_id, item.id).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

async fn discard_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
) -> AppResult<Json<ItemResponse>> {
    let household_id = member.household_id;
    let mut tx = state.db.begin().await?;
    let original = get_item_or_404(&mut tx, household_id, item_id).await?;
    let mut item = original.clone();
    item.status = "DISCARDED".into();
    item.updated_by = member.user.id;
    save_item(&mut tx, &original, &item).await?;
    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "ITEM",
        item.id,
        "DISCARDED",
        Some(qty_detail(&item)),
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
    let item = get_item_or_404(&mut tx, household_id, item_id).await?;
    let old_keys: Vec<String> = [&item.detail_image_key, &item.thumb_image_key]
        .into_iter()
        .flatten()
        .filter(|k| !k.is_empty())
        .cloned()
        .collect();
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
    }
}
