//! 인증/인가 추출기 (FastAPI `app/api/deps.py` 대응).
//!
//! - `CurrentUser`      : Bearer JWT → users 행
//! - `HouseholdMember`  : 경로의 `{household_id}` 가구 구성원 확인 (403 FORBIDDEN)
//! - `HouseholdOwner`   : 위 + role == OWNER
//! - `InboxPrincipal`   : `X-Inbox-Key` 또는 JWT (운영자 여부 포함)

use axum::extract::{FromRequestParts, RawPathParams};
use axum::http::request::Parts;
use chrono::{DateTime, Utc};

use crate::db::{Row, Tx};
use crate::error::{AppError, AppResult};
use crate::params;
use crate::security::{TokenError, constant_time_equals, decode_access_token};
use crate::state::AppState;

const MIN_INBOX_KEY_LENGTH: usize = 24;

pub const USER_COLUMNS: &str = "id, username, password_hash, nickname, email, failed_login_attempts, \
     locked_until, created_at, updated_at";

#[derive(Debug, Clone)]
pub struct User {
    pub id: i64,
    pub username: Option<String>,
    pub password_hash: Option<String>,
    pub nickname: String,
    pub email: Option<String>,
    pub failed_login_attempts: i64,
    pub locked_until: Option<DateTime<Utc>>,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
}

impl User {
    pub fn from_row(r: &Row) -> AppResult<User> {
        Ok(User {
            id: r.get("id")?,
            username: r.get("username")?,
            password_hash: r.get("password_hash")?,
            nickname: r.get("nickname")?,
            email: r.get("email")?,
            failed_login_attempts: r.get("failed_login_attempts")?,
            locked_until: r.get("locked_until")?,
            created_at: r.get("created_at")?,
            updated_at: r.get("updated_at")?,
        })
    }

    pub async fn find(tx: &mut Tx, id: i64) -> AppResult<Option<User>> {
        let sql = format!("SELECT {USER_COLUMNS} FROM users WHERE id = $1");
        tx.fetch_optional(&sql, params![id])
            .await?
            .as_ref()
            .map(User::from_row)
            .transpose()
    }
}

fn bearer_token(parts: &Parts) -> Option<String> {
    let header = parts.headers.get("authorization")?.to_str().ok()?;
    let (scheme, token) = header.trim().split_once(' ')?;
    if !scheme.eq_ignore_ascii_case("bearer") {
        return None;
    }
    let token = token.trim();
    if token.is_empty() {
        None
    } else {
        Some(token.to_string())
    }
}

async fn load_current_user(parts: &Parts, state: &AppState) -> AppResult<User> {
    let Some(token) = bearer_token(parts) else {
        return Err(AppError::unauthorized(
            "UNAUTHORIZED",
            "인증 토큰이 필요합니다.",
        ));
    };
    let user_id = decode_access_token(&state.settings, &token).map_err(|e| match e {
        TokenError::Expired => {
            AppError::unauthorized("TOKEN_EXPIRED", "액세스 토큰이 만료되었습니다.")
        }
        TokenError::Invalid => {
            AppError::unauthorized("INVALID_TOKEN", "유효하지 않은 액세스 토큰입니다.")
        }
    })?;
    let mut tx = state.db.begin().await?;
    let user = User::find(&mut tx, user_id).await?;
    tx.commit().await?;
    user.ok_or_else(|| AppError::unauthorized("USER_NOT_FOUND", "사용자를 찾을 수 없습니다."))
}

/// 인증된 사용자.
#[derive(Debug, Clone)]
pub struct CurrentUser(pub User);

impl FromRequestParts<AppState> for CurrentUser {
    type Rejection = AppError;

    async fn from_request_parts(
        parts: &mut Parts,
        state: &AppState,
    ) -> Result<Self, Self::Rejection> {
        if let Some(u) = parts.extensions.get::<CurrentUser>() {
            return Ok(u.clone());
        }
        let user = load_current_user(parts, state).await?;
        // Phase 241: 요청 구간에 사용자 번호만 남긴다 (이름·토큰 없음).
        crate::record_span_user_id(user.id);
        parts.extensions.insert(CurrentUser(user.clone()));
        Ok(CurrentUser(user))
    }
}

/// 가구 구성원 (`household_members` 행 + 사용자).
#[derive(Debug, Clone)]
pub struct HouseholdMember {
    pub member_id: i64,
    pub household_id: i64,
    pub role: String,
    pub joined_at: DateTime<Utc>,
    pub user: User,
}

impl HouseholdMember {
    pub fn is_owner(&self) -> bool {
        self.role == "OWNER"
    }
}

async fn path_household_id(parts: &mut Parts, state: &AppState) -> AppResult<i64> {
    let params = RawPathParams::from_request_parts(parts, state)
        .await
        .map_err(|e| {
            AppError::validation_typed(&["path", "household_id"], "int_parsing", e.body_text())
        })?;
    let raw = params
        .iter()
        .find(|(k, _)| *k == "household_id")
        .map(|(_, v)| v.to_string())
        .ok_or_else(|| {
            AppError::validation_typed(&["path", "household_id"], "missing", "Field required")
        })?;
    raw.parse::<i64>().map_err(|_| {
        AppError::validation_typed(
            &["path", "household_id"],
            "int_parsing",
            "Input should be a valid integer, unable to parse string as an integer",
        )
    })
}

/// 경로의 household_id 에 대한 구성원 정보 조회 (handler 내부에서 직접 호출할 때 사용).
pub async fn get_household_membership(
    tx: &mut Tx,
    household_id: i64,
    user: &User,
) -> AppResult<HouseholdMember> {
    let row = tx
        .fetch_optional(
            "SELECT id, household_id, role, joined_at FROM household_members \
             WHERE household_id = $1 AND user_id = $2",
            params![household_id, user.id],
        )
        .await?;
    let Some(r) = row else {
        return Err(AppError::forbidden("해당 가구에 접근 권한이 없습니다."));
    };
    // Phase 241: 구성원으로 확인된 가구 번호를 요청 구간에 남긴다.
    crate::record_span_household_id(household_id);
    Ok(HouseholdMember {
        member_id: r.get("id")?,
        household_id: r.get("household_id")?,
        role: r.get("role")?,
        joined_at: r.get("joined_at")?,
        user: user.clone(),
    })
}

impl FromRequestParts<AppState> for HouseholdMember {
    type Rejection = AppError;

    async fn from_request_parts(
        parts: &mut Parts,
        state: &AppState,
    ) -> Result<Self, Self::Rejection> {
        let CurrentUser(user) = CurrentUser::from_request_parts(parts, state).await?;
        let household_id = path_household_id(parts, state).await?;
        let mut tx = state.db.begin().await?;
        let m = get_household_membership(&mut tx, household_id, &user).await?;
        tx.commit().await?;
        Ok(m)
    }
}

/// 가구 방장(OWNER).
#[derive(Debug, Clone)]
pub struct HouseholdOwner(pub HouseholdMember);

impl FromRequestParts<AppState> for HouseholdOwner {
    type Rejection = AppError;

    async fn from_request_parts(
        parts: &mut Parts,
        state: &AppState,
    ) -> Result<Self, Self::Rejection> {
        let m = HouseholdMember::from_request_parts(parts, state).await?;
        if !m.is_owner() {
            return Err(AppError::forbidden("가구 방장(OWNER) 권한이 필요합니다."));
        }
        Ok(HouseholdOwner(m))
    }
}

/// 인박스(진단 리포트·기능 제안) 접근 주체.
#[derive(Debug, Clone)]
pub struct InboxPrincipal {
    pub is_inbox_key: bool,
    pub user: Option<User>,
    is_admin_user: bool,
}

impl InboxPrincipal {
    pub fn is_operator(&self) -> bool {
        self.is_inbox_key || self.is_admin_user
    }
}

impl FromRequestParts<AppState> for InboxPrincipal {
    type Rejection = AppError;

    async fn from_request_parts(
        parts: &mut Parts,
        state: &AppState,
    ) -> Result<Self, Self::Rejection> {
        if let Some(raw) = parts.headers.get("x-inbox-key") {
            let key = raw.to_str().unwrap_or("").trim().to_string();
            let expected = state.settings.inbox_read_key.trim();
            if expected.chars().count() >= MIN_INBOX_KEY_LENGTH
                && constant_time_equals(&key, expected)
            {
                return Ok(InboxPrincipal {
                    is_inbox_key: true,
                    user: None,
                    is_admin_user: false,
                });
            }
            return Err(AppError::unauthorized(
                "INVALID_INBOX_KEY",
                "유효하지 않은 인박스 접근 키입니다.",
            ));
        }
        let CurrentUser(user) = CurrentUser::from_request_parts(parts, state).await?;
        let is_admin_user = user
            .username
            .as_ref()
            .map(|u| {
                state
                    .settings
                    .inbox_admin_usernames_set()
                    .contains(&u.trim().to_lowercase())
            })
            .unwrap_or(false);
        Ok(InboxPrincipal {
            is_inbox_key: false,
            user: Some(user),
            is_admin_user,
        })
    }
}
