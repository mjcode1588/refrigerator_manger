//! 가구별 카테고리 (`app/services/categories.py`).

use chrono::{DateTime, Utc};

use crate::db::{Row, Tx};
use crate::error::{AppError, AppResult};
use crate::params;
use crate::time::utc_now;

/// (code, name, icon, color_hex, sort_order)
pub const DEFAULT_CATEGORIES: &[(&str, &str, &str, &str, i64)] = &[
    ("FRESH", "신선식품", "eco", "#00685F", 0),
    ("MEAT_FISH", "육류/수산", "set_meal", "#DC2626", 1),
    ("DAIRY", "유제품", "egg", "#2563EB", 2),
    ("PROCESSED", "가공/완제품", "inventory_2", "#D97706", 3),
    ("BEVERAGE", "음료", "local_cafe", "#0891B2", 4),
    ("SAUCE", "양념/소스", "soup_kitchen", "#7C3AED", 5),
    ("ETC", "기타", "category", "#64748B", 6),
];

pub const CATEGORY_COLUMNS: &str =
    "id, household_id, code, name, icon, color_hex, sort_order, is_default, created_at, updated_at";

#[derive(Debug, Clone)]
pub struct HouseholdCategory {
    pub id: i64,
    pub household_id: i64,
    pub code: String,
    pub name: String,
    pub icon: Option<String>,
    pub color_hex: Option<String>,
    pub sort_order: i64,
    pub is_default: bool,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
}

impl HouseholdCategory {
    pub fn from_row(r: &Row) -> AppResult<Self> {
        Ok(HouseholdCategory {
            id: r.get("id")?,
            household_id: r.get("household_id")?,
            code: r.get("code")?,
            name: r.get("name")?,
            icon: r.get("icon")?,
            color_hex: r.get("color_hex")?,
            sort_order: r.get("sort_order")?,
            is_default: r.get("is_default")?,
            created_at: r.get("created_at")?,
            updated_at: r.get("updated_at")?,
        })
    }
}

pub async fn list_household_categories(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<Vec<HouseholdCategory>> {
    let sql = format!(
        "SELECT {CATEGORY_COLUMNS} FROM household_categories WHERE household_id = $1 ORDER BY sort_order, id"
    );
    tx.fetch_all(&sql, params![household_id])
        .await?
        .iter()
        .map(HouseholdCategory::from_row)
        .collect()
}

/// 카테고리가 하나도 없으면 기본 7종을 시드한다. (목록, 시드여부) 반환.
pub async fn ensure_default_categories(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<(Vec<HouseholdCategory>, bool)> {
    let existing = list_household_categories(tx, household_id).await?;
    if !existing.is_empty() {
        return Ok((existing, false));
    }
    // 처음 조회하는 두 요청이 동시에 기본 카테고리를 넣으면 (household_id, code) 유니크 위반으로 500 이 났다.
    // 넣기 전에 카테고리 잠금(Phase 60, 같은 트랜잭션에서 다시 잡아도 됨)을 잡고 다시 읽는다.
    crate::services::household_lock::lock_household(
        tx,
        household_id,
        crate::services::household_lock::HouseholdLockScope::Categories,
    )
    .await?;
    let existing = list_household_categories(tx, household_id).await?;
    if !existing.is_empty() {
        return Ok((existing, false));
    }
    let now = utc_now();
    for (code, name, icon, color, sort) in DEFAULT_CATEGORIES {
        tx.execute(
            "INSERT INTO household_categories (household_id, code, name, icon, color_hex, sort_order, is_default, created_at, updated_at) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)",
            params![household_id, *code, *name, *icon, *color, *sort, true, now, now],
        )
        .await?;
    }
    Ok((list_household_categories(tx, household_id).await?, true))
}

pub fn generate_custom_category_code(
    existing: &std::collections::HashSet<String>,
) -> AppResult<String> {
    for _ in 0..20 {
        let candidate = format!(
            "CUSTOM_{}",
            uuid::Uuid::new_v4().simple().to_string()[..8].to_uppercase()
        );
        if !existing.contains(&candidate) {
            return Ok(candidate);
        }
    }
    Err(AppError::new(
        "CATEGORY_CODE_GENERATION_FAILED",
        "카테고리 코드 생성에 실패했습니다.",
        500,
    ))
}

/// 카테고리 코드를 확인해 쓰기 전에 잡는 공유 잠금 (Phase 83, PostgreSQL 만 의미 있음).
///
/// 확인한 카테고리가 이 트랜잭션이 끝나기 전에 삭제되면(삭제 쪽 일괄 변경은 아직 커밋하지 않은 품목을
/// 보지 못한다) 없는 코드가 남는다. 카테고리 생성·수정·삭제는 같은 범위를 배타로 잡으므로 서로 기다린다.
/// 기본 카테고리 시드(배타 잠금)는 공유 잠금을 잡기 전에 끝낸다. 같은 트랜잭션에서 다시 불러도 된다.
pub async fn lock_categories_shared(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<Vec<HouseholdCategory>> {
    ensure_default_categories(tx, household_id).await?;
    crate::services::household_lock::lock_household_shared(
        tx,
        household_id,
        crate::services::household_lock::HouseholdLockScope::Categories,
    )
    .await?;
    list_household_categories(tx, household_id).await
}

/// 코드 정규화(trim+upper) 후 가구 카테고리에 존재하는지 검증.
/// 등록 기본 카테고리(`ETC`)를 지운 가구에서는 카테고리를 보내지 않은 등록이 `400` 이 되지 않도록
/// 가구의 첫 카테고리로 대체한다 (Phase 80, `냉장고에 넣기`와 같은 규칙). 그 밖의 코드는 [`validate_category_code`].
pub async fn validate_category_code_or_default(
    tx: &mut Tx,
    household_id: i64,
    code: &str,
) -> AppResult<String> {
    let normalized = code.trim().to_uppercase();
    if normalized == DEFAULT_CATEGORY_CODE {
        let categories = lock_categories_shared(tx, household_id).await?;
        if !categories.iter().any(|c| c.code == normalized)
            && let Some(first) = categories.first()
        {
            return Ok(first.code.clone());
        }
    }
    validate_category_code(tx, household_id, &normalized).await
}

/// 카테고리를 보내지 않은 품목·장보기 등록의 기본값
pub const DEFAULT_CATEGORY_CODE: &str = "ETC";

pub async fn validate_category_code(
    tx: &mut Tx,
    household_id: i64,
    code: &str,
) -> AppResult<String> {
    let normalized = code.trim().to_uppercase();
    let categories = lock_categories_shared(tx, household_id).await?;
    if !categories.iter().any(|c| c.code == normalized) {
        return Err(AppError::new(
            "INVALID_CATEGORY",
            format!("존재하지 않는 카테고리 코드입니다: {normalized}"),
            400,
        ));
    }
    Ok(normalized)
}
