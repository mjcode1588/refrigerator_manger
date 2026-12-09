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
use crate::routes::auth::fields::{check_len, check_range, lax_bool, lax_i64};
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
            delete(remove_or_leave_member),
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
    *name = name.trim().to_string();
    check_len("name", name, 1, 100)
}

#[derive(Debug, Deserialize)]
pub struct UpdateHouseholdLocationRequest {
    #[serde(default)]
    pub region_name: Option<String>,
    #[serde(default)]
    pub preferred_marts: Option<String>,
}

impl UpdateHouseholdLocationRequest {
    fn validate(&self) -> AppResult<()> {
        if let Some(r) = &self.region_name {
            check_len("region_name", r, 0, 100)?;
        }
        if let Some(m) = &self.preferred_marts {
            check_len("preferred_marts", m, 0, 255)?;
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
    pub email: Option<String>,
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
async fn update_household_location_settings(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(body): ApiJson<UpdateHouseholdLocationRequest>,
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
    tx.execute(
        "UPDATE households SET region_name = $1, preferred_marts = $2 WHERE id = $3",
        params![region, marts, member.household_id],
    )
    .await?;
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
    let rows = tx
        .fetch_all(
            "SELECT u.id AS user_id, u.nickname, u.email, m.role, m.joined_at \
             FROM household_members m JOIN users u ON u.id = m.user_id \
             WHERE m.household_id = $1 ORDER BY m.joined_at, m.id",
            params![member.household_id],
        )
        .await?;
    tx.commit().await?;
    let list = rows
        .iter()
        .map(|r| {
            Ok(HouseholdMemberResponse {
                user_id: r.get("user_id")?,
                nickname: r.get("nickname")?,
                email: r.get("email")?,
                role: r.get("role")?,
                joined_at: r.get("joined_at")?,
            })
        })
        .collect::<AppResult<Vec<_>>>()?;
    Ok(Json(list))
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
    if target.get::<String>("role")? == "OWNER" {
        let other_owners = tx
            .scalar_i64(
                "SELECT COUNT(*) FROM household_members \
                 WHERE household_id = $1 AND role = 'OWNER' AND user_id != $2",
                params![household_id, target_user_id],
            )
            .await?;
        let other_members = tx
            .scalar_i64(
                "SELECT COUNT(*) FROM household_members WHERE household_id = $1 AND user_id != $2",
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
    let invite = tx
        .fetch_optional(
            "SELECT id, household_id, expires_at, max_uses, used_count FROM invite_codes WHERE code = $1",
            params![&normalized],
        )
        .await?;
    let Some(invite) = invite else {
        return Err(AppError::not_found(
            "INVALID_INVITE_CODE",
            "존재하지 않는 초대 코드입니다.",
        ));
    };
    let invite_id: i64 = invite.get("id")?;
    let household_id: i64 = invite.get("household_id")?;
    let expires_at: DateTime<Utc> = invite.get("expires_at")?;
    let exhausted = || {
        AppError::new(
            "INVITE_CODE_EXHAUSTED",
            "사용 횟수를 초과한 초대 코드입니다.",
            400,
        )
    };
    if expires_at < utc_now() {
        return Err(AppError::new(
            "INVITE_CODE_EXPIRED",
            "만료된 초대 코드입니다.",
            400,
        ));
    }
    if invite.get::<i64>("used_count")? >= invite.get::<i64>("max_uses")? {
        return Err(exhausted());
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
    let claimed = tx
        .execute(
            "UPDATE invite_codes SET used_count = used_count + 1 WHERE id = $1 AND used_count < max_uses",
            params![invite_id],
        )
        .await?;
    if claimed != 1 {
        tx.rollback().await?;
        return Err(exhausted());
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
