//! `app/api/routers/households.py` 포팅 (가구 생성·조회·수정, 구성원, 초대 코드/참여).

use axum::extract::State;
use axum::http::StatusCode;
use axum::routing::{delete, get, patch, post};
use axum::{Json, Router};
use chrono::{DateTime, Duration, Utc};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

use crate::auth::{CurrentUser, HouseholdMember, HouseholdOwner};
use crate::db::{Row, Tx};
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiPath};
use crate::params;
use crate::routes::auth::JoinRateLimit;
use crate::routes::auth::fields::{check_len, check_range, lax_bool, lax_i64, line_text};
use crate::security::generate_invite_code;
use crate::services::activity::record_activity;
use crate::services::categories::ensure_default_categories;
use crate::state::AppState;
use crate::time::utc_now;

pub fn router() -> Router<AppState> {
    Router::new()
        .route(
            "/households",
            post(create_household).get(list_my_households),
        )
        .route("/households/join", post(join_household))
        .route("/households/{household_id}", patch(update_household))
        .route(
            "/households/{household_id}/location-settings",
            patch(update_household_location_settings),
        )
        .route(
            "/households/{household_id}/members",
            get(list_household_members),
        )
        .route(
            "/households/{household_id}/members/{target_user_id}",
            delete(remove_or_leave_member).patch(update_member_role),
        )
        .route("/households/{household_id}/invites", post(create_invite))
}

// ---------------------------------------------------------------------------
// 스키마 (`app/schemas/household.py`)
// ---------------------------------------------------------------------------

fn default_true() -> bool {
    true
}

#[derive(Debug, Deserialize)]
pub struct CreateHouseholdRequest {
    pub name: String,
    #[serde(default = "default_true", deserialize_with = "lax_bool")]
    pub create_default_locations: bool,
}

#[derive(Debug, Deserialize)]
pub struct UpdateHouseholdRequest {
    pub name: String,
}

fn validate_name(name: &mut String) -> AppResult<()> {
    *name = line_text("name", name, 1, 100)?;
    Ok(())
}

#[derive(Debug, Deserialize)]
pub struct UpdateHouseholdLocationRequest {
    #[serde(default)]
    pub region_name: Option<String>,
    #[serde(default)]
    pub preferred_marts: Option<String>,
    /// Phase 136: `true` 면 보낸 칸만 바꾼다 — 빠지거나 `null` 인 칸은 그대로, `""`(공백만 포함)는 지움.
    /// 없거나 `false` 면 이전 동작(구버전 앱: 두 칸을 함께 덮어씀, 빠진 칸은 지움)을 그대로 따른다.
    #[serde(default)]
    pub partial: bool,
}

impl UpdateHouseholdLocationRequest {
    /// Phase 109: 정규화(형식 문자 제거·NFC·앞뒤 공백 제거)한 값으로 한 줄 규칙·길이 검사.
    fn validate(&mut self) -> AppResult<()> {
        if let Some(r) = self.region_name.take() {
            self.region_name = Some(line_text("region_name", &r, 0, 100)?);
        }
        if let Some(m) = self.preferred_marts.take() {
            self.preferred_marts = Some(line_text("preferred_marts", &m, 0, 255)?);
        }
        Ok(())
    }
}

fn default_expires_in_hours() -> i64 {
    24
}
fn default_max_uses() -> i64 {
    5
}

#[derive(Debug, Deserialize)]
pub struct CreateInviteRequest {
    #[serde(default = "default_expires_in_hours", deserialize_with = "lax_i64")]
    pub expires_in_hours: i64,
    #[serde(default = "default_max_uses", deserialize_with = "lax_i64")]
    pub max_uses: i64,
}

impl CreateInviteRequest {
    fn validate(&self) -> AppResult<()> {
        check_range("expires_in_hours", self.expires_in_hours, 1, 168)?;
        check_range("max_uses", self.max_uses, 1, 50)
    }
}

#[derive(Debug, Deserialize)]
pub struct UpdateMemberRoleRequest {
    pub role: String,
}

#[derive(Debug, Deserialize)]
pub struct JoinHouseholdRequest {
    pub code: String,
}

#[derive(Debug, Serialize)]
pub struct HouseholdResponse {
    pub id: i64,
    pub name: String,
    pub role: String,
    pub region_name: Option<String>,
    pub preferred_marts: Option<String>,
    #[serde(with = "crate::time::serde_dt")]
    pub created_at: DateTime<Utc>,
}

impl HouseholdResponse {
    fn from_row(r: &Row, role: &str) -> AppResult<Self> {
        Ok(HouseholdResponse {
            id: r.get("id")?,
            name: r.get("name")?,
            role: role.to_string(),
            region_name: r.get("region_name")?,
            preferred_marts: r.get("preferred_marts")?,
            created_at: r.get("created_at")?,
        })
    }
}

#[derive(Debug, Serialize)]
pub struct HouseholdMemberResponse {
    pub user_id: i64,
    pub nickname: String,
    // Phase 259: 다른 구성원의 이메일은 돌려주지 않는다(`email` 칸 삭제). 본인 것은 `/users/me` 에 있다.
    pub role: String,
    #[serde(with = "crate::time::serde_dt")]
    pub joined_at: DateTime<Utc>,
}

#[derive(Debug, Serialize)]
pub struct InviteCodeResponse {
    pub code: String,
    #[serde(with = "crate::time::serde_dt")]
    pub expires_at: DateTime<Utc>,
    pub max_uses: i64,
    pub used_count: i64,
}

// ---------------------------------------------------------------------------
// 헬퍼
// ---------------------------------------------------------------------------

const HOUSEHOLD_COLUMNS: &str = "id, name, region_name, preferred_marts, created_at";

async fn load_household(
    tx: &mut Tx,
    household_id: i64,
    role: &str,
) -> AppResult<HouseholdResponse> {
    let sql = format!("SELECT {HOUSEHOLD_COLUMNS} FROM households WHERE id = $1");
    match tx.fetch_optional(&sql, params![household_id]).await? {
        Some(r) => HouseholdResponse::from_row(&r, role),
        None => Err(AppError::not_found("NOT_FOUND", "가구를 찾을 수 없습니다.")),
    }
}

/// 가구 구성 변경(탈퇴·참여·소유자 넘기기·초대 코드 발급) 트랜잭션의 첫 단계 (Phase 59).
///
/// PostgreSQL(READ COMMITTED)에서는 가구 단위 advisory lock(`Members` 범위)으로, 마지막 소유자의 탈퇴와
/// 초대 코드 참여·소유자 넘기기가 서로 끼어들지 못하게 직렬화한다. 잠금을 얻은 뒤의 조회는 앞선
/// 트랜잭션이 커밋한 결과를 본다. SQLite 는 `BEGIN IMMEDIATE` 로 이미 쓰기 트랜잭션이 직렬화된다.
async fn lock_household(tx: &mut Tx, household_id: i64) -> AppResult<()> {
    // households 행 `FOR UPDATE` 대신 advisory lock: 품목·장보기 등 가구를 참조하는 모든 INSERT 가
    // FK 로 households 행에 `FOR KEY SHARE` 를 잡으므로, 행 잠금은 관계없는 쓰기까지 막는다 (Phase 60 과 같은 방식).
    crate::services::household_lock::lock_household(
        tx,
        household_id,
        crate::services::household_lock::HouseholdLockScope::Members,
    )
    .await
}

/// 사용자당 가구(소속) 수 상한 (Phase 91).
pub const MAX_HOUSEHOLDS_PER_USER: i64 = 20;

/// Phase 222: 가구 하나의 구성원 수 상한(가족 앱 — 넉넉하게).
const HOUSEHOLD_MEMBER_LIMIT: i64 = 30;

/// 가구를 하나 더 만들거나 참여할 수 있는지 확인한다 (넘으면 `409 HOUSEHOLD_LIMIT_REACHED`, Phase 91).
/// 호출 전에 `lock_user_households` 를 잡아야 동시 요청이 상한을 넘기지 않는다.
async fn ensure_household_capacity(tx: &mut Tx, user_id: i64) -> AppResult<()> {
    let count = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM household_members WHERE user_id = $1",
            params![user_id],
        )
        .await?;
    if count >= MAX_HOUSEHOLDS_PER_USER {
        return Err(AppError::new(
            "HOUSEHOLD_LIMIT_REACHED",
            format!(
                "가구는 한 사람당 최대 {MAX_HOUSEHOLDS_PER_USER}개까지 만들거나 참여할 수 있습니다. 쓰지 않는 가구에서 나간 뒤 다시 시도해 주세요."
            ),
            409,
        ));
    }
    Ok(())
}

/// 트랜잭션 안에서 다시 읽은 구성원 역할 (`None` 이면 구성원 아님).
async fn member_role(tx: &mut Tx, household_id: i64, user_id: i64) -> AppResult<Option<String>> {
    tx.fetch_optional(
        "SELECT role FROM household_members WHERE household_id = $1 AND user_id = $2",
        params![household_id, user_id],
    )
    .await?
    .map(|r| r.get::<String>("role"))
    .transpose()
}

fn owner_required() -> AppError {
    AppError::forbidden("가구 방장(OWNER) 권한이 필요합니다.")
}

/// `_create_default_locations`: 주방 냉장고(냉장실/냉동실) + 팬트리.
async fn create_default_locations(tx: &mut Tx, household_id: i64) -> AppResult<()> {
    let now = utc_now();
    let ins = "INSERT INTO storage_locations (household_id, parent_id, name, storage_type, icon, sort_order, created_at, updated_at) \
               VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING id";
    let fridge = tx
        .insert_returning_id(
            ins,
            params![
                household_id,
                None::<i64>,
                "주방 냉장고",
                "FRIDGE",
                "🧊",
                0i64,
                now,
                now
            ],
        )
        .await?;
    tx.insert_returning_id(
        ins,
        params![
            household_id,
            None::<i64>,
            "팬트리",
            "PANTRY",
            "📦",
            1i64,
            now,
            now
        ],
    )
    .await?;
    tx.insert_returning_id(
        ins,
        params![
            household_id,
            Some(fridge),
            "냉장실",
            "FRIDGE",
            "🥗",
            0i64,
            now,
            now
        ],
    )
    .await?;
    tx.insert_returning_id(
        ins,
        params![
            household_id,
            Some(fridge),
            "냉동실",
            "FREEZER",
            "❄️",
            1i64,
            now,
            now
        ],
    )
    .await?;
    Ok(())
}

// ---------------------------------------------------------------------------
// 엔드포인트
// ---------------------------------------------------------------------------

/// `POST /households`
async fn create_household(
    State(state): State<AppState>,
    CurrentUser(user): CurrentUser,
    ApiJson(mut body): ApiJson<CreateHouseholdRequest>,
) -> AppResult<(StatusCode, Json<HouseholdResponse>)> {
    validate_name(&mut body.name)?;
    let now = utc_now();
    let mut tx = state.db.begin().await?;
    // Phase 91: 사용자당 가구 수 상한 (동시 생성·참여는 사용자 잠금으로 직렬화)
    crate::services::household_lock::lock_user_households(&mut tx, user.id).await?;
    ensure_household_capacity(&mut tx, user.id).await?;
    let household_id = tx
        .insert_returning_id(
            "INSERT INTO households (name, created_by, created_at) VALUES ($1, $2, $3) RETURNING id",
            params![body.name.trim(), user.id, now],
        )
        .await?;
    tx.execute(
        "INSERT INTO household_members (household_id, user_id, role, joined_at) VALUES ($1, $2, $3, $4)",
        params![household_id, user.id, "OWNER", now],
    )
    .await?;
    if body.create_default_locations {
        create_default_locations(&mut tx, household_id).await?;
    }
    ensure_default_categories(&mut tx, household_id).await?;
    let resp = load_household(&mut tx, household_id, "OWNER").await?;
    tx.commit().await?;
    Ok((StatusCode::CREATED, Json(resp)))
}

/// `GET /households`
async fn list_my_households(
    State(state): State<AppState>,
    CurrentUser(user): CurrentUser,
) -> AppResult<Json<Vec<HouseholdResponse>>> {
    let mut tx = state.db.begin().await?;
    let rows = tx
        .fetch_all(
            "SELECT h.id, h.name, h.region_name, h.preferred_marts, h.created_at, m.role \
             FROM households h JOIN household_members m ON m.household_id = h.id \
             WHERE m.user_id = $1 ORDER BY h.id",
            params![user.id],
        )
        .await?;
    tx.commit().await?;
    let list = rows
        .iter()
        .map(|r| HouseholdResponse::from_row(r, &r.get::<String>("role")?))
        .collect::<AppResult<Vec<_>>>()?;
    Ok(Json(list))
}

/// `PATCH /households/{household_id}` (OWNER)
async fn update_household(
    State(state): State<AppState>,
    HouseholdOwner(member): HouseholdOwner,
    ApiJson(mut body): ApiJson<UpdateHouseholdRequest>,
) -> AppResult<Json<HouseholdResponse>> {
    validate_name(&mut body.name)?;
    let mut tx = state.db.begin().await?;
    lock_household(&mut tx, member.household_id).await?;
    // Phase 81: 잠금 뒤 다시 확인 — 그사이 소유자를 넘겼다면 이전 소유자의 이름 변경은 막는다.
    if member_role(&mut tx, member.household_id, member.user.id)
        .await?
        .as_deref()
        != Some("OWNER")
    {
        return Err(owner_required());
    }
    let current = load_household(&mut tx, member.household_id, &member.role).await?;
    let name = body.name.trim().to_string();
    if current.name != name {
        tx.execute(
            "UPDATE households SET name = $1 WHERE id = $2",
            params![&name, member.household_id],
        )
        .await?;
    }
    let resp = load_household(&mut tx, member.household_id, &member.role).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

/// `PATCH /households/{household_id}/location-settings` (구성원)
///
/// Phase 261: 동네 기능을 없앴다. 새 앱은 이 API 를 부르지 않는다. 예전 앱을 위해 전과 똑같이 동작하게 둔다
/// (지역·단골 마트를 저장하고 그대로 돌려준다) — 저장하지 않고 성공만 돌려주면 예전 앱 화면에서 방금 적은
/// 값이 사라져 고장처럼 보인다. 저장된 값은 어디에도 쓰이지 않는다: AI 경로는 `households.region_name`·
/// `preferred_marts` 를 읽지 않는다(`routes/menu_recommendations.rs` `load_household`).
async fn update_household_location_settings(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(mut body): ApiJson<UpdateHouseholdLocationRequest>,
) -> AppResult<Json<HouseholdResponse>> {
    body.validate()?;
    let normalize = |v: &Option<String>| -> Option<String> {
        v.as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(String::from)
    };
    let region = normalize(&body.region_name);
    let marts = normalize(&body.preferred_marts);
    let mut tx = state.db.begin().await?;
    load_household(&mut tx, member.household_id, &member.role).await?;
    if body.partial {
        // Phase 136: 부분 수정 — 보낸 칸만 그 칸 하나씩 갱신한다(읽고 다시 쓰지 않아 동시에 다른 칸을 바꾼
        // 가족의 값을 덮지 않음). 빠지거나 `null` 인 칸은 그대로, 빈 값은 지움.
        if body.region_name.is_some() {
            tx.execute(
                "UPDATE households SET region_name = $1 WHERE id = $2",
                params![region, member.household_id],
            )
            .await?;
        }
        if body.preferred_marts.is_some() {
            tx.execute(
                "UPDATE households SET preferred_marts = $1 WHERE id = $2",
                params![marts, member.household_id],
            )
            .await?;
        }
    } else {
        tx.execute(
            "UPDATE households SET region_name = $1, preferred_marts = $2 WHERE id = $3",
            params![region, marts, member.household_id],
        )
        .await?;
    }
    let resp = load_household(&mut tx, member.household_id, &member.role).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

/// `GET /households/{household_id}/members`
async fn list_household_members(
    State(state): State<AppState>,
    member: HouseholdMember,
) -> AppResult<Json<Vec<HouseholdMemberResponse>>> {
    let mut tx = state.db.begin().await?;
    let list = fetch_member_rows(&mut tx, member.household_id).await?;
    tx.commit().await?;
    Ok(Json(list))
}

async fn fetch_member_rows(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<Vec<HouseholdMemberResponse>> {
    let rows = tx
        .fetch_all(
            "SELECT u.id AS user_id, u.nickname, m.role, m.joined_at \
             FROM household_members m JOIN users u ON u.id = m.user_id \
             WHERE m.household_id = $1 ORDER BY m.joined_at, m.id",
            params![household_id],
        )
        .await?;
    rows.iter()
        .map(|r| {
            Ok(HouseholdMemberResponse {
                user_id: r.get("user_id")?,
                nickname: r.get("nickname")?,
                role: r.get("role")?,
                joined_at: r.get("joined_at")?,
            })
        })
        .collect::<AppResult<Vec<_>>>()
}

/// `DELETE /households/{household_id}/members/{target_user_id}` — 내보내기 / 탈퇴.
async fn remove_or_leave_member(
    State(state): State<AppState>,
    actor: HouseholdMember,
    ApiPath((_household_id, target_user_id)): ApiPath<(i64, i64)>,
) -> AppResult<Json<Value>> {
    let household_id = actor.household_id;
    if actor.user.id != target_user_id && actor.role != "OWNER" {
        return Err(AppError::forbidden("다른 구성원을 내보낼 권한이 없습니다."));
    }
    let mut tx = state.db.begin().await?;
    lock_household(&mut tx, household_id).await?;
    let target = tx
        .fetch_optional(
            "SELECT id, role FROM household_members WHERE household_id = $1 AND user_id = $2",
            params![household_id, target_user_id],
        )
        .await?;
    let Some(target) = target else {
        return Err(AppError::not_found(
            "MEMBER_NOT_FOUND",
            "구성원을 찾을 수 없습니다.",
        ));
    };
    let target_member_id: i64 = target.get("id")?;
    // 잠금 뒤 다시 확인: 그사이 소유자를 넘겼다면 다른 구성원은 내보낼 수 없다.
    if actor.user.id != target_user_id
        && member_role(&mut tx, household_id, actor.user.id)
            .await?
            .as_deref()
            != Some("OWNER")
    {
        return Err(AppError::forbidden("다른 구성원을 내보낼 권한이 없습니다."));
    }
    let other_members = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM household_members WHERE household_id = $1 AND user_id != $2",
            params![household_id, target_user_id],
        )
        .await?;
    if target.get::<String>("role")? == "OWNER" {
        let other_owners = tx
            .scalar_i64(
                "SELECT COUNT(*) FROM household_members \
                 WHERE household_id = $1 AND role = 'OWNER' AND user_id != $2",
                params![household_id, target_user_id],
            )
            .await?;
        if other_owners == 0 && other_members > 0 {
            return Err(AppError::new(
                "LAST_OWNER_CANNOT_LEAVE",
                "다른 방장이 없으면 가구를 떠날 수 없습니다.",
                400,
            ));
        }
    }
    tx.execute(
        "DELETE FROM household_members WHERE id = $1",
        params![target_member_id],
    )
    .await?;
    if other_members == 0 || actor.user.id != target_user_id {
        // Phase 81: 다른 구성원을 내보냈을 때도 지운다. 내보낸 사람이 아직 살아 있는 같은 초대
        // 코드로 바로 다시 들어오는 일을 막기 위해서다(남은 구성원은 새 코드를 발급받으면 된다).
        // Phase 59: 마지막 구성원이 나가면 남은 초대 코드를 지워, 소유자 없는 가구에 누가 들어오는
        // 일을 막는다. 가구 데이터(품목·장소·이력 등)는 지우지 않는다.
        tx.execute(
            "DELETE FROM invite_codes WHERE household_id = $1",
            params![household_id],
        )
        .await?;
    }
    record_activity(
        &mut tx,
        household_id,
        actor.user.id,
        "MEMBER",
        target_user_id,
        "LEFT",
        Some(json!({"target_user_id": target_user_id})),
    )
    .await?;
    tx.commit().await?;
    Ok(Json(json!({"status": "ok"})))
}

/// `PATCH /households/{household_id}/members/{target_user_id}` (OWNER) — 소유자 넘기기 (Phase 59).
///
/// 본문 `{"role": "OWNER"}` 만 받는다. 대상 구성원을 `OWNER` 로, 요청자를 `MEMBER` 로 바꿔
/// 가구에 방장이 한 명만 있게 유지한다. 응답은 바뀐 구성원 목록.
async fn update_member_role(
    State(state): State<AppState>,
    HouseholdOwner(actor): HouseholdOwner,
    ApiPath((_household_id, target_user_id)): ApiPath<(i64, i64)>,
    ApiJson(body): ApiJson<UpdateMemberRoleRequest>,
) -> AppResult<Json<Vec<HouseholdMemberResponse>>> {
    if body.role != "OWNER" {
        return Err(AppError::validation_typed(
            &["body", "role"],
            "literal_error",
            "Input should be 'OWNER'",
        ));
    }
    let household_id = actor.household_id;
    if target_user_id == actor.user.id {
        return Err(AppError::new(
            "CANNOT_TRANSFER_TO_SELF",
            "자기 자신에게는 방장을 넘길 수 없습니다.",
            400,
        ));
    }
    let mut tx = state.db.begin().await?;
    lock_household(&mut tx, household_id).await?;
    // 잠금 뒤 다시 확인: 동시에 들어온 다른 넘기기 요청으로 이미 방장이 아닐 수 있다.
    if member_role(&mut tx, household_id, actor.user.id)
        .await?
        .as_deref()
        != Some("OWNER")
    {
        return Err(owner_required());
    }
    if member_role(&mut tx, household_id, target_user_id)
        .await?
        .is_none()
    {
        return Err(AppError::not_found(
            "MEMBER_NOT_FOUND",
            "구성원을 찾을 수 없습니다.",
        ));
    }
    tx.execute(
        "UPDATE household_members SET role = 'OWNER' WHERE household_id = $1 AND user_id = $2",
        params![household_id, target_user_id],
    )
    .await?;
    tx.execute(
        "UPDATE household_members SET role = 'MEMBER' WHERE household_id = $1 AND user_id = $2",
        params![household_id, actor.user.id],
    )
    .await?;
    record_activity(
        &mut tx,
        household_id,
        actor.user.id,
        "MEMBER",
        target_user_id,
        "OWNER_TRANSFERRED",
        Some(json!({"from_user_id": actor.user.id, "to_user_id": target_user_id})),
    )
    .await?;
    let rows = fetch_member_rows(&mut tx, household_id).await?;
    tx.commit().await?;
    Ok(Json(rows))
}

/// 가구당 활성 초대 코드 수 상한 (Phase 128). 넘으면 가장 오래된 활성 코드를 폐기한다.
pub const MAX_ACTIVE_INVITES_PER_HOUSEHOLD: i64 = 10;

/// `POST /households/{household_id}/invites` (OWNER)
async fn create_invite(
    State(state): State<AppState>,
    HouseholdOwner(member): HouseholdOwner,
    ApiJson(body): ApiJson<CreateInviteRequest>,
) -> AppResult<(StatusCode, Json<InviteCodeResponse>)> {
    body.validate()?;
    let now = utc_now();
    let expires_at = now + Duration::hours(body.expires_in_hours);
    let mut tx = state.db.begin().await?;
    // Phase 59: 소유자가 나가거나 넘긴 직후 발급되는 코드가 남지 않도록 잠금 뒤 역할을 다시 확인.
    lock_household(&mut tx, member.household_id).await?;
    if member_role(&mut tx, member.household_id, member.user.id)
        .await?
        .as_deref()
        != Some("OWNER")
    {
        return Err(owner_required());
    }
    // Phase 128: 가구당 활성 초대 코드(만료 전·남은 사용 횟수 있음)는 최대 10개. 새로 만들면 넘치는 만큼
    // 가장 오래된 활성 코드를 폐기(삭제)한다 — 방장이 초대를 못 만드는 일은 없게 한다. 구성원 잠금 안에서 센다.
    let active = tx
        .fetch_all(
            "SELECT id FROM invite_codes WHERE household_id = $1 AND expires_at >= $2 \
             AND used_count < max_uses ORDER BY created_at, id",
            params![member.household_id, now],
        )
        .await?;
    let overflow = (active.len() as i64 + 1 - MAX_ACTIVE_INVITES_PER_HOUSEHOLD).max(0) as usize;
    for row in active.iter().take(overflow) {
        tx.execute(
            "DELETE FROM invite_codes WHERE id = $1",
            params![row.get::<i64>("id")?],
        )
        .await?;
    }
    // 코드 충돌(UNIQUE) 시 500 대신 재생성
    let mut code = generate_invite_code(8);
    for _ in 0..10 {
        let exists = tx
            .scalar_i64(
                "SELECT COUNT(*) FROM invite_codes WHERE code = $1",
                params![&code],
            )
            .await?;
        if exists == 0 {
            break;
        }
        code = generate_invite_code(8);
    }
    tx.execute(
        "INSERT INTO invite_codes (household_id, code, created_by, expires_at, max_uses, used_count, created_at) \
         VALUES ($1, $2, $3, $4, $5, $6, $7)",
        params![
            member.household_id,
            &code,
            member.user.id,
            expires_at,
            body.max_uses,
            0i64,
            now
        ],
    )
    .await?;
    tx.commit().await?;
    Ok((
        StatusCode::CREATED,
        Json(InviteCodeResponse {
            code,
            expires_at,
            max_uses: body.max_uses,
            used_count: 0,
        }),
    ))
}

fn invalid_invite_code() -> AppError {
    AppError::not_found("INVALID_INVITE_CODE", "존재하지 않는 초대 코드입니다.")
}

fn invite_exhausted() -> AppError {
    AppError::new(
        "INVITE_CODE_EXHAUSTED",
        "사용 횟수를 초과한 초대 코드입니다.",
        400,
    )
}

/// 초대 코드를 읽어 없으면 `404`, 만료면 `INVITE_CODE_EXPIRED`, 횟수를 다 썼으면 `INVITE_CODE_EXHAUSTED`.
/// (초대 id, 가구 id) 반환. 참여는 가구 잠금 전후 두 번 부른다 (Phase 91).
async fn load_valid_invite(tx: &mut Tx, code: &str) -> AppResult<(i64, i64)> {
    let invite = tx
        .fetch_optional(
            "SELECT id, household_id, expires_at, max_uses, used_count FROM invite_codes WHERE code = $1",
            params![code],
        )
        .await?;
    let Some(invite) = invite else {
        return Err(invalid_invite_code());
    };
    let expires_at: DateTime<Utc> = invite.get("expires_at")?;
    if expires_at < utc_now() {
        return Err(AppError::new(
            "INVITE_CODE_EXPIRED",
            "만료된 초대 코드입니다.",
            400,
        ));
    }
    if invite.get::<i64>("used_count")? >= invite.get::<i64>("max_uses")? {
        return Err(invite_exhausted());
    }
    Ok((invite.get("id")?, invite.get("household_id")?))
}

/// `POST /households/join` — 초대 코드로 가구 참여.
async fn join_household(
    State(state): State<AppState>,
    _rl: JoinRateLimit,
    CurrentUser(user): CurrentUser,
    ApiJson(body): ApiJson<JoinHouseholdRequest>,
) -> AppResult<Json<HouseholdResponse>> {
    check_len("code", &body.code, 4, 16)?;
    let normalized = body.code.trim().to_uppercase();
    let mut tx = state.db.begin().await?;
    // Phase 91: 사용자 잠금 → 가구 잠금 순 (사용자당 가구 수 상한은 잠금 뒤 소속을 센다)
    crate::services::household_lock::lock_user_households(&mut tx, user.id).await?;
    let (_, household_id) = load_valid_invite(&mut tx, &normalized).await?;
    // Phase 59: 가구 행을 잠근 뒤 소유자가 있는지 확인한다. 마지막 소유자의 탈퇴와 동시에 들어와도
    // 탈퇴가 먼저 커밋되면 여기서 거부되고(초대 코드도 지워진 상태), 참여가 먼저면 탈퇴가
    // `LAST_OWNER_CANNOT_LEAVE` 로 막힌다.
    lock_household(&mut tx, household_id).await?;
    // Phase 91: 잠금 전에 읽은 초대로 판단하면, 그 사이 초대가 지워졌을 때 `INVITE_CODE_EXHAUSTED` 가 되고
    // 만료도 다시 보지 않았다. 잠금 뒤 다시 읽어 없으면 `404 INVALID_INVITE_CODE`, 만료·횟수를 다시 확인한다.
    let (invite_id, locked_household_id) = load_valid_invite(&mut tx, &normalized).await?;
    if locked_household_id != household_id {
        return Err(invalid_invite_code());
    }
    let owners = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM household_members WHERE household_id = $1 AND role = 'OWNER'",
            params![household_id],
        )
        .await?;
    if owners == 0 {
        return Err(AppError::new(
            "HOUSEHOLD_HAS_NO_OWNER",
            "방장이 없는 가구라 참여할 수 없습니다.",
            409,
        ));
    }
    let existing = tx
        .fetch_optional(
            "SELECT id FROM household_members WHERE household_id = $1 AND user_id = $2",
            params![household_id, user.id],
        )
        .await?;
    if existing.is_some() {
        return Err(AppError::new(
            "ALREADY_HOUSEHOLD_MEMBER",
            "이미 참여 중인 가구입니다.",
            409,
        ));
    }
    // Phase 222: 가구당 구성원 수 상한(Phase 224: 이미 구성원인지 확인한 뒤에 센다 — 가득 찬 가구의 기존
    // 구성원이 다시 참여하려 하면 `이미 참여 중`이 나와야 한다). 가구 잠금 뒤에 세므로 동시에 참여해도 넘지 않는다.
    // (초대는 10개 × 50회로 계속 다시 만들 수 있어 상한이 없었다 — 구성원 목록은 전부 돌려준다.)
    let members = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM household_members WHERE household_id = $1",
            params![household_id],
        )
        .await?;
    if members >= HOUSEHOLD_MEMBER_LIMIT {
        return Err(AppError::new(
            "HOUSEHOLD_MEMBER_LIMIT_REACHED",
            "이 가구는 구성원이 가득 찼습니다.",
            409,
        ));
    }
    ensure_household_capacity(&mut tx, user.id).await?;
    let claimed = tx
        .execute(
            "UPDATE invite_codes SET used_count = used_count + 1 WHERE id = $1 AND used_count < max_uses",
            params![invite_id],
        )
        .await?;
    if claimed != 1 {
        tx.rollback().await?;
        return Err(invite_exhausted());
    }
    tx.execute(
        "INSERT INTO household_members (household_id, user_id, role, joined_at) VALUES ($1, $2, $3, $4)",
        params![household_id, user.id, "MEMBER", utc_now()],
    )
    .await?;
    record_activity(
        &mut tx,
        household_id,
        user.id,
        "MEMBER",
        user.id,
        "JOINED",
        Some(json!({"nickname": user.nickname})),
    )
    .await?;
    let resp = load_household(&mut tx, household_id, "MEMBER").await?;
    tx.commit().await?;
    Ok(Json(resp))
}
