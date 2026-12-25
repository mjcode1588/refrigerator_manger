//! `app/api/routers/auth.py` 포팅 (가족 전용 회원가입·로그인·체험 로그인·토큰 회전·로그아웃·내 정보).

pub(crate) mod fields;

use std::sync::Arc;

use axum::error_handling::HandleErrorLayer;
use axum::extract::{DefaultBodyLimit, FromRequestParts, State};
use axum::http::StatusCode;
use axum::http::request::Parts;
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::{DateTime, Duration, Utc};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::sync::Semaphore;

use crate::auth::{CurrentUser, USER_COLUMNS, User};
use crate::db::{DbKind, Tx};
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ClientIp};
use crate::login_guard::credential_tag;
use crate::params;
use crate::rate_limit::{Bucket, rate_limit_subject};
use crate::security::{
    DUMMY_PASSWORD_HASH, constant_time_equals, create_access_token, generate_refresh_token,
    hash_password, hash_token, verify_password,
};
use crate::services::household_lock::lock_user_refresh_tokens;
use crate::state::AppState;
use crate::time::utc_now;

use self::fields::{check_len, check_username_pattern, line_text};

/// Phase 168: 로그인 전 인증 경로의 본문 상한 (아이디·비밀번호·토큰뿐이라 작다).
const PUBLIC_AUTH_BODY_LIMIT_BYTES: usize = 16 * 1024;
/// Phase 168: 로그인 전 인증 경로만 함께 쓰는 동시 처리 자리. 계정 없는 사람이 느린 요청으로
/// 전체 자리(`SERVER_MAX_CONCURRENT_REQUESTS`, 기본 64)를 모두 차지하지 못하게 따로 둔다.
pub const PUBLIC_AUTH_MAX_CONCURRENCY: usize = 16;

pub fn router(public_permits: Arc<Semaphore>) -> Router<AppState> {
    let public = Router::new()
        .route("/auth/register", post(register))
        .route("/auth/login", post(login))
        .route("/auth/dev-login", post(dev_login))
        .route("/auth/refresh", post(refresh_tokens))
        .layer(DefaultBodyLimit::max(PUBLIC_AUTH_BODY_LIMIT_BYTES))
        .layer(
            tower::ServiceBuilder::new()
                .layer(HandleErrorLayer::new(crate::server_busy))
                .layer(tower::load_shed::LoadShedLayer::new())
                .layer(tower::limit::GlobalConcurrencyLimitLayer::with_semaphore(
                    public_permits,
                )),
        );
    Router::new()
        .merge(public)
        .route("/auth/logout", post(logout))
        .route("/users/me", get(get_me).patch(update_me))
        .route("/users/me/password", post(change_password))
}

// ---------------------------------------------------------------------------
// Rate limit 의존성 (`dependencies=[Depends(limit_auth)]`): 본문 검증보다 먼저 실행된다.
// ---------------------------------------------------------------------------

async fn check_bucket(parts: &mut Parts, state: &AppState, bucket: Bucket) -> AppResult<()> {
    let Ok(ClientIp(ip)) = ClientIp::from_request_parts(parts, state).await;
    state.check_rate_limit(bucket, &ip)
}

/// `limit_auth`
pub struct AuthRateLimit;

impl FromRequestParts<AppState> for AuthRateLimit {
    type Rejection = AppError;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> AppResult<Self> {
        check_bucket(parts, state, Bucket::Auth).await?;
        Ok(AuthRateLimit)
    }
}

/// `limit_join`
pub struct JoinRateLimit;

impl FromRequestParts<AppState> for JoinRateLimit {
    type Rejection = AppError;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> AppResult<Self> {
        check_bucket(parts, state, Bucket::Join).await?;
        Ok(JoinRateLimit)
    }
}

// ---------------------------------------------------------------------------
// 스키마 (`app/schemas/auth.py`)
// ---------------------------------------------------------------------------

#[derive(Debug, Deserialize)]
pub struct RegisterRequest {
    pub username: String,
    pub password: String,
    pub nickname: String,
    pub registration_code: String,
}

impl RegisterRequest {
    fn validate(&mut self) -> AppResult<()> {
        check_len("username", &self.username, 3, 32)?;
        check_username_pattern("username", &self.username)?;
        check_len("password", &self.password, 8, 128)?;
        self.nickname = line_text("nickname", &self.nickname, 1, 100)?;
        self.registration_code = self.registration_code.trim().to_string();
        check_len("registration_code", &self.registration_code, 1, 128)?;
        Ok(())
    }
}

#[derive(Debug, Deserialize)]
pub struct LoginRequest {
    pub username: String,
    pub password: String,
}

impl LoginRequest {
    fn validate(&self) -> AppResult<()> {
        check_len("username", &self.username, 1, 64)?;
        check_len("password", &self.password, 1, 128)
    }
}

#[derive(Debug, Deserialize)]
pub struct DevLoginRequest {
    pub nickname: String,
    #[serde(default)]
    pub email: Option<String>,
}

impl DevLoginRequest {
    fn validate(&mut self) -> AppResult<()> {
        self.nickname = line_text("nickname", &self.nickname, 1, 100)?;
        if let Some(email) = &self.email {
            check_len("email", email, 0, 255)?;
        }
        Ok(())
    }
}

/// `RefreshTokenRequest` / `LogoutRequest`
#[derive(Debug, Deserialize)]
pub struct RefreshTokenRequest {
    pub refresh_token: String,
}

impl RefreshTokenRequest {
    fn validate(&self) -> AppResult<()> {
        check_len("refresh_token", &self.refresh_token, 1, usize::MAX)
    }
}

#[derive(Debug, Deserialize)]
pub struct UpdateUserMeRequest {
    pub nickname: String,
}

impl UpdateUserMeRequest {
    fn validate(&mut self) -> AppResult<()> {
        self.nickname = line_text("nickname", &self.nickname, 1, 100)?;
        Ok(())
    }
}

/// Phase 156: `POST /users/me/password`
#[derive(Debug, Deserialize)]
pub struct ChangePasswordRequest {
    pub current_password: String,
    pub new_password: String,
}

impl ChangePasswordRequest {
    /// 길이는 가입·로그인과 같은 422 검증 오류, 공백만·NUL 은 가입과 같은 `400 INVALID_PASSWORD`,
    /// 지금과 같은 새 비밀번호는 `400 PASSWORD_UNCHANGED`. 모두 시도 횟수를 세기 전에 거절한다.
    fn validate(&self) -> AppResult<()> {
        check_len("current_password", &self.current_password, 1, 128)?;
        check_len("new_password", &self.new_password, 8, 128)?;
        if let Err(why) = crate::admin::validate_new_password(&self.new_password) {
            return Err(AppError::new("INVALID_PASSWORD", why, 400));
        }
        if self.new_password == self.current_password {
            return Err(AppError::new(
                "PASSWORD_UNCHANGED",
                "새 비밀번호가 지금 비밀번호와 같습니다.",
                400,
            ));
        }
        Ok(())
    }
}

#[derive(Debug, Serialize)]
pub struct UserSummary {
    pub id: i64,
    pub nickname: String,
    pub email: Option<String>,
}

impl UserSummary {
    fn of(user: &User) -> Self {
        UserSummary {
            id: user.id,
            nickname: user.nickname.clone(),
            email: user.email.clone(),
        }
    }
}

#[derive(Debug, Serialize)]
pub struct TokenResponse {
    pub access_token: String,
    pub refresh_token: String,
    pub token_type: &'static str,
    pub expires_in: i64,
    pub user: UserSummary,
}

#[derive(Debug, Serialize)]
pub struct UserHouseholdBrief {
    pub id: i64,
    pub name: String,
    pub role: String,
}

#[derive(Debug, Serialize)]
pub struct UserMeResponse {
    pub id: i64,
    pub nickname: String,
    pub email: Option<String>,
    pub households: Vec<UserHouseholdBrief>,
}

// ---------------------------------------------------------------------------
// 공통 헬퍼
// ---------------------------------------------------------------------------

/// Phase 111: 계정 잠금 응답 — 남은 시간(초)을 `details.retry_after_seconds`로, 문구에는 분(올림, 최소 1).
fn account_locked_error(locked_until: Option<DateTime<Utc>>, now: DateTime<Utc>) -> AppError {
    let secs = locked_until
        .map(|until| (until - now).num_seconds().max(1))
        .unwrap_or(60);
    let minutes = (secs + 59) / 60;
    AppError::new(
        "ACCOUNT_LOCKED",
        format!("로그인 시도가 너무 많습니다. {minutes}분 후 다시 시도해 주세요."),
        429,
    )
    .with_detail("retry_after_seconds", secs)
}

fn invalid_credentials() -> AppError {
    AppError::unauthorized(
        "INVALID_CREDENTIALS",
        "아이디 또는 비밀번호가 올바르지 않습니다.",
    )
}

fn invalid_refresh_token() -> AppError {
    AppError::unauthorized(
        "INVALID_REFRESH_TOKEN",
        "유효하지 않거나 만료된 리프레시 토큰입니다.",
    )
}

fn username_taken() -> AppError {
    AppError::new(
        "USERNAME_ALREADY_EXISTS",
        "이미 사용 중인 아이디입니다.",
        409,
    )
}

/// scrypt 해시/검증은 CPU 를 오래 쓰므로 블로킹 스레드에서 실행한다.
async fn blocking<T: Send + 'static>(f: impl FnOnce() -> T + Send + 'static) -> AppResult<T> {
    tokio::task::spawn_blocking(f)
        .await
        .map_err(|e| AppError::internal(e, "RuntimeError"))
}

/// Phase 90: 해시 차례를 기다리는 최대 시간. 넘기면 503 `AUTH_BUSY`.
const AUTH_HASH_WAIT: std::time::Duration = std::time::Duration::from_secs(5);

/// Phase 90: scrypt 는 한 번에 약 16MiB 를 쓰므로 동시에 도는 해시·검증 수를 공용 세마포어로 묶는다.
/// 상한이 없으면 짧은 시간에 몰린 로그인 요청만으로 작은 컨테이너가 메모리 부족으로 재시작될 수 있다.
async fn hash_blocking<T: Send + 'static>(
    state: &AppState,
    f: impl FnOnce() -> T + Send + 'static,
) -> AppResult<T> {
    let permit = acquire_hash_permit(state).await?;
    hash_with_permit(permit, f).await
}

/// Phase 98: 해시 차례를 먼저 얻는다. 로그인은 차례를 얻은 뒤에 시도를 세어, `503 AUTH_BUSY` 로 끝난
/// 요청이 실패 횟수에 들어가 몰린 요청만으로 계정이 잠기지 않게 한다.
async fn acquire_hash_permit(state: &AppState) -> AppResult<tokio::sync::OwnedSemaphorePermit> {
    tokio::time::timeout(
        AUTH_HASH_WAIT,
        state.auth_hash_permits.clone().acquire_owned(),
    )
    .await
    .ok()
    .and_then(|r| r.ok())
    .ok_or_else(|| {
        AppError::new(
            "AUTH_BUSY",
            "로그인 요청이 많아 잠시 처리할 수 없습니다. 잠시 후 다시 시도해 주세요.",
            503,
        )
    })
}

async fn hash_with_permit<T: Send + 'static>(
    permit: tokio::sync::OwnedSemaphorePermit,
    f: impl FnOnce() -> T + Send + 'static,
) -> AppResult<T> {
    blocking(move || {
        let out = f();
        drop(permit);
        out
    })
    .await
}

/// `_issue_tokens`: 액세스 토큰 발급 + 리프레시 토큰 저장 (commit 은 호출자가 한다).
async fn issue_tokens(tx: &mut Tx, state: &AppState, user: &User) -> AppResult<TokenResponse> {
    Ok(issue_tokens_with_id(tx, state, user).await?.0)
}

/// Phase 129: 사용자당 살아 있는(폐기·만료 전) 리프레시 토큰 상한. 넘으면 가장 오래된 것부터 폐기한다.
pub const MAX_LIVE_REFRESH_TOKENS_PER_USER: i64 = 20;

/// Phase 129: 상한 초과로 폐기한 토큰의 `replaced_by_id` 표시 값. 실제 토큰 id 는 1부터라 겹치지 않고,
/// Phase 76 유예 재발급(후속 토큰 조회)에 걸리지 않으며, 재사용 시 전체 폐기 대신 401만 준다
/// (오래 안 쓴 기기가 나중에 보낸 정상 토큰을 탈취로 보지 않게).
pub const REFRESH_REVOKED_BY_CAP: i64 = 0;

/// Phase 156: 비밀번호 변경으로 폐기한 토큰의 `replaced_by_id` 표시 값. 다른 기기가 나중에 이 토큰으로 갱신해도
/// 탈취로 보지 않고(전체 폐기하면 방금 비밀번호를 바꾼 이 기기의 새 토큰까지 사라진다) 401만 준다.
pub const REFRESH_REVOKED_BY_PASSWORD_CHANGE: i64 = -1;

/// 새 토큰을 넣은 뒤, 살아 있는 토큰이 상한을 넘으면 id 가 작은(오래된) 것부터 폐기한다.
async fn enforce_refresh_token_cap(tx: &mut Tx, user_id: i64, now: DateTime<Utc>) -> AppResult<()> {
    // Phase 65 와 같은 사용자 단위 잠금 (회전 경로는 이미 잡고 있음, 같은 트랜잭션에서 다시 잡아도 된다).
    lock_user_refresh_tokens(tx, user_id).await?;
    tx.execute(
        "UPDATE refresh_tokens SET revoked_at = $1, replaced_by_id = $2 \
         WHERE user_id = $3 AND revoked_at IS NULL AND expires_at > $1 AND id NOT IN \
         (SELECT id FROM refresh_tokens WHERE user_id = $3 AND revoked_at IS NULL AND expires_at > $1 \
          ORDER BY id DESC LIMIT $4)",
        params![
            now,
            REFRESH_REVOKED_BY_CAP,
            user_id,
            MAX_LIVE_REFRESH_TOKENS_PER_USER
        ],
    )
    .await?;
    Ok(())
}

/// 토큰을 발급하고 새 리프레시 토큰 행 id 도 돌려준다 (회전 시 `replaced_by_id` 기록용, Phase 76).
/// Phase 129: 발급 뒤 사용자당 살아 있는 토큰 상한(`MAX_LIVE_REFRESH_TOKENS_PER_USER`)을 적용한다.
async fn issue_tokens_with_id(
    tx: &mut Tx,
    state: &AppState,
    user: &User,
) -> AppResult<(TokenResponse, i64)> {
    let settings = &state.settings;
    let access_token = create_access_token(settings, user.id);
    let raw_refresh = generate_refresh_token();
    let now = utc_now();
    let expires_at = now + Duration::days(settings.jwt_refresh_expire_days);
    let id = tx
        .insert_returning_id(
            "INSERT INTO refresh_tokens (user_id, token_hash, expires_at, revoked_at, created_at) \
             VALUES ($1, $2, $3, $4, $5) RETURNING id",
            params![
                user.id,
                hash_token(&raw_refresh),
                expires_at,
                None::<DateTime<Utc>>,
                now
            ],
        )
        .await?;
    enforce_refresh_token_cap(tx, user.id, now).await?;
    Ok((
        TokenResponse {
            access_token,
            refresh_token: raw_refresh,
            token_type: "bearer",
            expires_in: settings.jwt_access_expire_minutes * 60,
            user: UserSummary::of(user),
        },
        id,
    ))
}

async fn find_user_by_username(tx: &mut Tx, username: &str) -> AppResult<Option<User>> {
    let sql = format!("SELECT {USER_COLUMNS} FROM users WHERE username = $1");
    tx.fetch_optional(&sql, params![username])
        .await?
        .as_ref()
        .map(User::from_row)
        .transpose()
}

async fn insert_user(
    tx: &mut Tx,
    username: Option<&str>,
    password_hash: Option<&str>,
    nickname: &str,
    email: Option<&str>,
) -> AppResult<User> {
    let now = utc_now();
    let id = tx
        .insert_returning_id(
            "INSERT INTO users (username, password_hash, nickname, email, failed_login_attempts, \
             locked_until, created_at, updated_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING id",
            params![
                username,
                password_hash,
                nickname,
                email,
                0i64,
                None::<DateTime<Utc>>,
                now,
                now
            ],
        )
        .await?;
    User::find(tx, id)
        .await?
        .ok_or_else(|| AppError::internal("inserted user not found", "NoResultFound"))
}

// ---------------------------------------------------------------------------
// 엔드포인트
// ---------------------------------------------------------------------------

/// 가입 직렬화용 PostgreSQL advisory lock 키 (임의의 고정값, Phase 51).
const REGISTRATION_ADVISORY_LOCK_KEY: i64 = 0x6672_6964_6765_0001;

/// `POST /auth/register` — 가족 등록코드 + 최대 가입자 수 제한.
async fn register(
    State(state): State<AppState>,
    _rl: AuthRateLimit,
    ApiJson(mut body): ApiJson<RegisterRequest>,
) -> AppResult<(StatusCode, Json<TokenResponse>)> {
    body.validate()?;
    let Some(expected_code) = state.settings.usable_registration_code() else {
        return Err(AppError::new(
            "REGISTRATION_DISABLED",
            "현재 신규 가족 등록이 비활성화되어 있습니다.",
            403,
        ));
    };

    // Phase 243: 비밀번호 해시(수백 ms)를 가입 잠금·트랜잭션 밖으로 뺐다. 예전에는 advisory lock 을
    // 쥔 채 해시해서 가입이 몰리면 뒤 요청이 Phase 241 의 lock_timeout(10초)에 걸려 503 이 될 수
    // 있었다. 순서: ① 잠금 없는 읽기 트랜잭션으로 오류 검사(오류 순서는 예전과 같다 — 마감 → 등록코드
    // → 닉네임 → 비밀번호 → 아이디 중복) ② 모두 통과했을 때만 해시 ③ 잠금을 쥐고 마감·아이디 중복을
    // 다시 확인한 뒤 삽입. 마감·코드 오류·중복이면 해시를 하지 않으므로 응답 시간으로 등록코드가
    // 맞는지 알 수 없고(Phase 90), 코드 없이 비싼 해시를 시킬 수도 없다.
    let username = body.username.trim().to_lowercase();
    let nickname = body.nickname.trim().to_string();
    let mut tx = state.db.begin().await?;
    let precheck =
        registration_precheck(&mut tx, &state, &body, expected_code, &username, &nickname).await;
    // 읽기만 했으므로 결과와 상관없이 끝낸다(오류면 그 오류가 먼저).
    let _ = tx.rollback().await;
    precheck?;

    let password = body.password;
    let password_hash = hash_blocking(&state, move || hash_password(&password)).await?;

    let mut tx = state.db.begin().await?;
    // Phase 51: 인원 수를 센 뒤 삽입하기까지 동시 가입이 끼어들지 않도록 PostgreSQL 에서는
    // 트랜잭션 범위 advisory lock 으로 가입을 직렬화한다 (READ COMMITTED 에서는 삽입 후 다시
    // 세어도 서로의 미커밋 행이 보이지 않아 막을 수 없다). SQLite 는 `BEGIN IMMEDIATE` 로 이미 직렬화.
    if tx.kind() == DbKind::Postgres {
        tx.execute(
            "SELECT pg_advisory_xact_lock($1)",
            params![REGISTRATION_ADVISORY_LOCK_KEY],
        )
        .await?;
    }
    // Phase 243: 해시하는 동안 다른 가입이 끝났을 수 있으므로 잠금 안에서 다시 확인한다.
    ensure_registration_open(&mut tx, &state).await?;
    if find_user_by_username(&mut tx, &username).await?.is_some() {
        return Err(username_taken());
    }

    let user = match insert_user(
        &mut tx,
        Some(&username),
        Some(&password_hash),
        &nickname,
        None,
    )
    .await
    {
        Ok(u) => u,
        Err(e) if e.is_unique_violation() => {
            let _ = tx.rollback().await;
            return Err(username_taken());
        }
        Err(e) => return Err(e),
    };
    let tokens = issue_tokens(&mut tx, &state, &user).await?;
    tx.commit().await?;
    Ok((StatusCode::CREATED, Json(tokens)))
}

/// Phase 243: 가입 인원이 다 찼으면 `403 REGISTRATION_CLOSED`.
async fn ensure_registration_open(tx: &mut Tx, state: &AppState) -> AppResult<()> {
    let registered_count = tx
        .scalar_i64(
            "SELECT COUNT(id) FROM users WHERE username IS NOT NULL",
            params![],
        )
        .await?;
    if registered_count >= state.settings.max_registered_users {
        return Err(AppError::new(
            "REGISTRATION_CLOSED",
            "가입할 수 있는 인원이 모두 찼습니다. 서버 관리자에게 인원을 늘려 달라고 요청해 주세요.",
            403,
        ));
    }
    Ok(())
}

/// Phase 243: 비밀번호 해시 전에 하는 가입 검사 (잠금 없음, 오류 순서는 Phase 90 그대로).
async fn registration_precheck(
    tx: &mut Tx,
    state: &AppState,
    body: &RegisterRequest,
    expected_code: &str,
    username: &str,
    nickname: &str,
) -> AppResult<()> {
    ensure_registration_open(tx, state).await?;
    // Phase 90: 마감 뒤에는 등록코드가 맞는지 알려 주지 않도록 마감 여부를 먼저 확인한다.
    if !constant_time_equals(body.registration_code.trim(), expected_code) {
        return Err(AppError::new(
            "INVALID_REGISTRATION_CODE",
            "가족 등록코드가 올바르지 않습니다.",
            403,
        ));
    }
    if nickname.is_empty() {
        return Err(AppError::new(
            "INVALID_NICKNAME",
            "닉네임을 입력해 주세요.",
            400,
        ));
    }
    if body.password.trim().is_empty() {
        return Err(AppError::new(
            "INVALID_PASSWORD",
            "공백만 포함된 비밀번호는 사용할 수 없습니다.",
            400,
        ));
    }
    if find_user_by_username(tx, username).await?.is_some() {
        return Err(username_taken());
    }
    Ok(())
}

/// Phase 90·98·111(Phase 156에서 함수로 뺌): 비밀번호 검사 전에 이번 시도를 먼저 센다. 잠긴 행은 갱신되지
/// 않으므로(0행) 동시에 몰린 시도도 상한까지만 검사되고, 잠겨 있으면 `429 ACCOUNT_LOCKED` 를 돌려준다.
/// 상한에 닿은 이 시도까지는 검사하고 이후 시도는 잠근다(맞으면 호출자가 횟수·잠금을 지운다).
/// Phase 50: 잠금이 끝난 뒤의 첫 시도는 1회로 다시 센다. Phase 63: 판단은 한 문장 안의 현재 행 값으로.
/// 로그인과 `POST /users/me/password`(Phase 156)가 같은 횟수·잠금을 쓴다.
async fn count_password_attempt(state: &AppState, user_id: i64) -> AppResult<()> {
    let now = utc_now();
    let mut tx = state.db.begin().await?;
    let sql = "UPDATE users SET \
         failed_login_attempts = CASE WHEN locked_until IS NOT NULL AND locked_until <= $1 \
             THEN 1 ELSE failed_login_attempts + 1 END, \
         locked_until = NULL, \
         updated_at = $1 \
         WHERE id = $2 AND (locked_until IS NULL OR locked_until <= $1) \
         RETURNING failed_login_attempts";
    let Some(row) = tx.fetch_optional(sql, params![now, user_id]).await? else {
        // Phase 111: 남은 잠금 시간을 알려 준다 (분 단위 올림, 최소 1분).
        let locked_until = tx
            .fetch_optional(
                "SELECT locked_until FROM users WHERE id = $1",
                params![user_id],
            )
            .await?
            .map(|r| r.get::<Option<DateTime<Utc>>>("locked_until"))
            .transpose()?
            .flatten();
        tx.commit().await?;
        return Err(account_locked_error(locked_until, now));
    };
    let attempts = row.get::<i64>("failed_login_attempts")?;
    if attempts >= state.settings.auth_max_failed_attempts {
        let until = now + Duration::minutes(state.settings.auth_lockout_minutes);
        tx.execute(
            "UPDATE users SET locked_until = $1, updated_at = $2 WHERE id = $3",
            params![until, now, user_id],
        )
        .await?;
    }
    tx.commit().await?;
    Ok(())
}

/// Phase 157: 비밀번호 바꾸기 확인 결과.
enum PasswordCheck {
    /// 지금 비밀번호가 맞음.
    Current,
    /// 지금 비밀번호는 틀리지만 새 비밀번호가 저장된 비밀번호와 같음(앞선 요청이 이미 바꿈).
    AlreadyChanged,
    /// 둘 다 틀림.
    Wrong,
}

/// Phase 157: 잠긴 계정이면 시도를 세지 않고 바로 `429 ACCOUNT_LOCKED`.
async fn ensure_not_locked(state: &AppState, user_id: i64) -> AppResult<()> {
    let now = utc_now();
    let mut tx = state.db.begin().await?;
    let locked_until = tx
        .fetch_optional(
            "SELECT locked_until FROM users WHERE id = $1",
            params![user_id],
        )
        .await?
        .map(|r| r.get::<Option<DateTime<Utc>>>("locked_until"))
        .transpose()?
        .flatten();
    tx.commit().await?;
    match locked_until {
        Some(until) if until > now => Err(account_locked_error(Some(until), now)),
        _ => Ok(()),
    }
}

/// Phase 177·181: 이 계정이 지금 비밀번호로 최근 로그인한 주소면 그 주소의 횟수를 세는 키.
fn known_address_key(
    state: &AppState,
    user_id: i64,
    address: &str,
    tag: &str,
    now: DateTime<Utc>,
) -> Option<String> {
    state
        .known_addresses
        .contains(user_id, address, tag, now)
        .then(|| format!("{user_id}:{tag}:{address}"))
}

/// Phase 183: 쓰던 주소들에서 온 시도를 계정 단위로 한 번 더 세는 키. 주소 키(`사용자:비밀번호표시:주소`)에서 주소를 뗀다.
/// 훔친 토큰으로 주소를 계속 바꿔 가며 쓰던 주소로 만들어도 전체 시도 수가 늘지 않게 한다.
fn known_account_key(address_key: &str) -> String {
    let mut parts = address_key.splitn(3, ':');
    format!(
        "{}:{}",
        parts.next().unwrap_or_default(),
        parts.next().unwrap_or_default()
    )
}

/// 쓰던 주소 전체에서 한 잠금 시간 동안 틀릴 수 있는 횟수 = 계정 상한의 이 배수.
const KNOWN_ADDRESS_TOTAL_FACTOR: i64 = 3;

/// 비밀번호가 맞았을 때 쓰던 주소의 횟수(주소·계정 단위)를 지운다.
fn clear_known_attempts(state: &AppState, known_key: Option<&str>) {
    if let Some(key) = known_key {
        state.known_address_logins.clear(key);
        state.known_address_logins.clear(&known_account_key(key));
    }
}

/// 비밀번호 시도 하나를 센다: 쓰던 주소면 그 주소의 횟수로, 아니면 계정 횟수로. 잠겨 있으면 429.
async fn count_attempt(
    state: &AppState,
    user_id: i64,
    known_key: Option<&str>,
    now: DateTime<Utc>,
) -> AppResult<()> {
    let Some(key) = known_key else {
        return count_password_attempt(state, user_id).await;
    };
    let max = state.settings.auth_max_failed_attempts;
    let lockout = Duration::minutes(state.settings.auth_lockout_minutes);
    let attempts = &state.known_address_logins;
    attempts
        .count(key, max, lockout, now)
        .and_then(|()| {
            attempts.count(
                &known_account_key(key),
                max * KNOWN_ADDRESS_TOTAL_FACTOR,
                lockout,
                now,
            )
        })
        .map_err(|until| account_locked_error(Some(until), now))
}

/// `POST /auth/login` — 아이디/비밀번호 로그인 (연속 실패 시 계정 잠금).
async fn login(
    State(state): State<AppState>,
    _rl: AuthRateLimit,
    ClientIp(ip): ClientIp,
    ApiJson(body): ApiJson<LoginRequest>,
) -> AppResult<Json<TokenResponse>> {
    body.validate()?;
    let username = body.username.trim().to_lowercase();

    let mut tx = state.db.begin().await?;
    let user = find_user_by_username(&mut tx, &username).await?;
    tx.commit().await?;

    let password = body.password;
    let (user, stored_hash) = match user {
        Some(u) if u.password_hash.is_some() => {
            let h = u.password_hash.clone().unwrap_or_default();
            (u, h)
        }
        _ => {
            // 존재하지 않는 계정도 동일한 해시 비용을 소모해 타이밍 차이를 줄인다.
            // Phase 174: 실패 횟수·잠금도 있는 계정과 같은 순서로 처리한다(잠겨 있으면 해시 없이 바로 429).
            let permit = acquire_hash_permit(&state).await?;
            let now = utc_now();
            state
                .unknown_logins
                .count(
                    &username,
                    state.settings.auth_max_failed_attempts,
                    Duration::minutes(state.settings.auth_lockout_minutes),
                    now,
                )
                .map_err(|until| account_locked_error(Some(until), now))?;
            hash_with_permit(permit, move || {
                verify_password(&password, &DUMMY_PASSWORD_HASH)
            })
            .await?;
            return Err(invalid_credentials());
        }
    };

    let permit = acquire_hash_permit(&state).await?;
    let address = rate_limit_subject(&ip);
    let now = utc_now();
    // Phase 177: 이 계정으로 최근 로그인한 주소면 남이 건 계정 잠금 대신 그 주소의 횟수로 센다.
    let tag = credential_tag(Some(&stored_hash));
    let known_key = known_address_key(&state, user.id, &address, &tag, now);
    count_attempt(&state, user.id, known_key.as_deref(), now).await?;

    let ok = hash_with_permit(permit, move || verify_password(&password, &stored_hash)).await?;
    if !ok {
        return Err(invalid_credentials());
    }

    let mut tx = state.db.begin().await?;
    // 맞으면 이번 시도로 센 횟수와 잠금을 함께 지운다. Phase 181: 쓰던 주소의 로그인은 계정 횟수를 세지 않았으므로
    // 지우지도 않는다(남이 건 잠금이 집에서 로그인할 때마다 풀려 추측 기회를 더 주지 않게).
    if known_key.is_none() {
        tx.execute(
            "UPDATE users SET failed_login_attempts = 0, locked_until = $1, updated_at = $2 WHERE id = $3",
            params![None::<DateTime<Utc>>, utc_now(), user.id],
        )
        .await?;
    }
    let tokens = issue_tokens(&mut tx, &state, &user).await?;
    tx.commit().await?;
    clear_known_attempts(&state, known_key.as_deref());
    state
        .known_addresses
        .remember(user.id, &address, &tag, utc_now());
    Ok(Json(tokens))
}

/// `POST /auth/dev-login` — 닉네임 기반 체험 로그인 (ALLOW_DEV_LOGIN).
async fn dev_login(
    State(state): State<AppState>,
    _rl: AuthRateLimit,
    ApiJson(mut body): ApiJson<DevLoginRequest>,
) -> AppResult<Json<TokenResponse>> {
    body.validate()?;
    if !state.settings.allow_dev_login {
        return Err(AppError::not_found(
            "NOT_FOUND",
            "체험 로그인이 비활성화되어 있습니다.",
        ));
    }
    let provider = "DEV";
    let provider_user_id = body.nickname.trim().to_lowercase();
    let nickname = body.nickname.trim().to_string();

    let mut tx = state.db.begin().await?;
    let social = tx
        .fetch_optional(
            "SELECT user_id FROM social_accounts WHERE provider = $1 AND provider_user_id = $2",
            params![provider, &provider_user_id],
        )
        .await?;
    let user = match social {
        Some(row) => {
            let user_id: i64 = row.get("user_id")?;
            User::find(&mut tx, user_id).await?.ok_or_else(|| {
                AppError::not_found("USER_NOT_FOUND", "연결된 사용자를 찾을 수 없습니다.")
            })?
        }
        None => {
            let user = insert_user(&mut tx, None, None, &nickname, body.email.as_deref()).await?;
            tx.execute(
                "INSERT INTO social_accounts (user_id, provider, provider_user_id, created_at) \
                 VALUES ($1, $2, $3, $4)",
                params![user.id, provider, &provider_user_id, utc_now()],
            )
            .await?;
            user
        }
    };
    let tokens = issue_tokens(&mut tx, &state, &user).await?;
    tx.commit().await?;
    Ok(Json(tokens))
}

/// `_handle_revoked_refresh_reuse`: 폐기된 토큰 재사용 처리.
///
/// Phase 76: 회전으로 폐기된 토큰을 유예 시간 안에 다시 보냈고 그 후속 토큰이 아직 살아 있으면, 앱이 회전 응답을
/// 받지 못한 것(읽기 제한 시간 초과·앱 종료)으로 보고 새 토큰을 한 번 더 발급한다. 후속 토큰은 그대로 둔다
/// (동시에 보낸 두 요청 중 먼저 받은 응답을 쓰는 경우도 깨지지 않게). 그 밖에는 401 이다.
async fn handle_revoked_refresh_reuse(
    mut tx: Tx,
    state: &AppState,
    token_id: i64,
    user_id: i64,
    revoked_at: DateTime<Utc>,
    now: DateTime<Utc>,
) -> AppResult<Json<TokenResponse>> {
    // Phase 129: 상한 초과로 폐기된 토큰은 탈취 신호가 아니다 — 다른 토큰은 건드리지 않고 401만.
    // Phase 156: 비밀번호 변경으로 폐기된 토큰도 같다.
    let revoked_by_cap = tx
        .fetch_optional(
            "SELECT id FROM refresh_tokens WHERE id = $1 AND replaced_by_id IN ($2, $3)",
            params![
                token_id,
                REFRESH_REVOKED_BY_CAP,
                REFRESH_REVOKED_BY_PASSWORD_CHANGE
            ],
        )
        .await?
        .is_some();
    if revoked_by_cap {
        let _ = tx.rollback().await;
        return Err(invalid_refresh_token());
    }
    let grace = state.settings.auth_refresh_reuse_grace_seconds.max(0);
    let elapsed = (now - revoked_at).num_microseconds().unwrap_or(i64::MAX) as f64 / 1_000_000.0;
    if grace > 0 && elapsed <= grace as f64 {
        if let Some(user) = live_successor_owner(&mut tx, token_id, user_id, now).await? {
            let tokens = issue_tokens(&mut tx, state, &user).await?;
            tx.commit().await?;
            return Ok(Json(tokens));
        }
        // 짧은 회전 유예 윈도우 내 동시 중복 요청은 타 세션을 폐기하지 않고 401만 반환
        let _ = tx.rollback().await;
        return Err(invalid_refresh_token());
    }
    // Phase 157: 회전 응답을 못 받은 옛 토큰을 유예 뒤 다시 보냈는데, 그 후속 토큰이 상한·비밀번호 변경(재설정 포함)
    // 으로 폐기됐다면 탈취 신호가 아니다(후속 토큰도 정상 사유로 이미 끊김) — 다른 토큰은 건드리지 않고 401만.
    // 후속 토큰이 살아 있거나 정상 회전·로그아웃으로 폐기됐으면 아래처럼 탈취로 본다.
    if successor_revoked_benignly(&mut tx, token_id, user_id).await? {
        let _ = tx.rollback().await;
        return Err(invalid_refresh_token());
    }
    // 폐기된 토큰 재사용 = 탈취 의심: 해당 사용자의 모든 활성 토큰 폐기
    let res = async {
        tx.execute(
            "UPDATE refresh_tokens SET revoked_at = $1 WHERE user_id = $2 AND revoked_at IS NULL",
            params![now, user_id],
        )
        .await?;
        tx.commit().await
    }
    .await;
    match res {
        Ok(()) => Err(invalid_refresh_token()),
        Err(e) => Err(e),
    }
}

/// Phase 157: 회전으로 폐기된 토큰(`replaced_by_id > 0`)의 후속 토큰이 상한 초과(`0`)·비밀번호 변경(`-1`)으로
/// 폐기됐는지.
async fn successor_revoked_benignly(tx: &mut Tx, token_id: i64, user_id: i64) -> AppResult<bool> {
    Ok(tx
        .fetch_optional(
            "SELECT s.id FROM refresh_tokens t JOIN refresh_tokens s ON s.id = t.replaced_by_id \
             WHERE t.id = $1 AND t.replaced_by_id > 0 AND s.user_id = $2 \
             AND s.revoked_at IS NOT NULL AND s.replaced_by_id IN ($3, $4)",
            params![
                token_id,
                user_id,
                REFRESH_REVOKED_BY_CAP,
                REFRESH_REVOKED_BY_PASSWORD_CHANGE
            ],
        )
        .await?
        .is_some())
}

/// 회전으로 폐기된 토큰의 후속 토큰이 아직 살아 있으면(폐기·만료 전) 그 사용자를 돌려준다 (Phase 76).
/// 로그아웃·전체 폐기로 폐기된 토큰은 `replaced_by_id` 가 없고, 전체 폐기 뒤에는 후속 토큰도 폐기돼 있다.
async fn live_successor_owner(
    tx: &mut Tx,
    token_id: i64,
    user_id: i64,
    now: DateTime<Utc>,
) -> AppResult<Option<User>> {
    let successor = tx
        .fetch_optional(
            "SELECT s.id FROM refresh_tokens t JOIN refresh_tokens s ON s.id = t.replaced_by_id \
             WHERE t.id = $1 AND s.user_id = $2 AND s.revoked_at IS NULL AND s.expires_at > $3",
            params![token_id, user_id, now],
        )
        .await?;
    if successor.is_none() {
        return Ok(None);
    }
    User::find(tx, user_id).await
}

/// `POST /auth/refresh` — 리프레시 토큰 회전.
async fn refresh_tokens(
    State(state): State<AppState>,
    _rl: AuthRateLimit,
    ClientIp(ip): ClientIp,
    ApiJson(body): ApiJson<RefreshTokenRequest>,
) -> AppResult<Json<TokenResponse>> {
    body.validate()?;
    let token_hash = hash_token(&body.refresh_token);
    let select = "SELECT id, user_id, expires_at, revoked_at FROM refresh_tokens";
    let now = utc_now();

    let mut tx = state.db.begin().await?;
    let stored = tx
        .fetch_optional(
            &format!("{select} WHERE token_hash = $1"),
            params![&token_hash],
        )
        .await?;
    let Some(stored) = stored else {
        return Err(invalid_refresh_token());
    };
    let token_id: i64 = stored.get("id")?;
    let user_id: i64 = stored.get("user_id")?;
    // Phase 65: 회전·재사용 처리를 사용자 단위로 직렬화한다. 잠금을 기다리는 동안 상태가 바뀌어도 아래
    // 원자적 폐기(`revoked_at IS NULL` 조건)와 재조회가 처리하므로, 잠근 뒤 다시 읽지 않아도 된다.
    lock_user_refresh_tokens(&mut tx, user_id).await?;
    if let Some(revoked_at) = stored.get::<Option<DateTime<Utc>>>("revoked_at")? {
        return handle_revoked_refresh_reuse(tx, &state, token_id, user_id, revoked_at, now).await;
    }
    let expires_at: DateTime<Utc> = stored.get("expires_at")?;
    if expires_at < now {
        return Err(invalid_refresh_token());
    }

    let Some(user) = User::find(&mut tx, user_id).await? else {
        return Err(AppError::not_found(
            "USER_NOT_FOUND",
            "사용자를 찾을 수 없습니다.",
        ));
    };

    let claimed = tx
        .execute(
            "UPDATE refresh_tokens SET revoked_at = $1 WHERE id = $2 AND revoked_at IS NULL",
            params![now, token_id],
        )
        .await?;
    if claimed != 1 {
        tx.rollback().await?;
        let mut tx = state.db.begin().await?;
        lock_user_refresh_tokens(&mut tx, user_id).await?;
        let fresh = tx
            .fetch_optional(&format!("{select} WHERE id = $1"), params![token_id])
            .await?;
        if let Some(fresh) = fresh
            && let Some(revoked_at) = fresh.get::<Option<DateTime<Utc>>>("revoked_at")?
        {
            let uid: i64 = fresh.get("user_id")?;
            return handle_revoked_refresh_reuse(tx, &state, token_id, uid, revoked_at, now).await;
        }
        tx.rollback().await?;
        return Err(invalid_refresh_token());
    }
    let (tokens, new_id) = issue_tokens_with_id(&mut tx, &state, &user).await?;
    tx.execute(
        "UPDATE refresh_tokens SET replaced_by_id = $1 WHERE id = $2",
        params![new_id, token_id],
    )
    .await?;
    tx.commit().await?;
    state.known_addresses.remember(
        user.id,
        &rate_limit_subject(&ip),
        &credential_tag(user.password_hash.as_deref()),
        utc_now(),
    );
    Ok(Json(tokens))
}

/// `POST /auth/logout` — 본인 리프레시 토큰 폐기.
async fn logout(
    State(state): State<AppState>,
    _rl: AuthRateLimit,
    CurrentUser(user): CurrentUser,
    ApiJson(body): ApiJson<RefreshTokenRequest>,
) -> AppResult<Json<Value>> {
    body.validate()?;
    let token_hash = hash_token(&body.refresh_token);
    let mut tx = state.db.begin().await?;
    let stored = tx
        .fetch_optional(
            "SELECT id, user_id, revoked_at FROM refresh_tokens WHERE token_hash = $1",
            params![&token_hash],
        )
        .await?;
    if let Some(stored) = stored {
        if stored.get::<i64>("user_id")? != user.id {
            return Err(AppError::forbidden("본인의 리프레시 토큰이 아닙니다."));
        }
        if stored.get::<Option<DateTime<Utc>>>("revoked_at")?.is_none() {
            tx.execute(
                "UPDATE refresh_tokens SET revoked_at = $1 WHERE id = $2",
                params![utc_now(), stored.get::<i64>("id")?],
            )
            .await?;
        }
    }
    tx.commit().await?;
    Ok(Json(json!({"status": "ok"})))
}

/// `GET /users/me`
async fn get_me(
    State(state): State<AppState>,
    CurrentUser(user): CurrentUser,
) -> AppResult<Json<UserMeResponse>> {
    let mut tx = state.db.begin().await?;
    let rows = tx
        .fetch_all(
            "SELECT h.id, h.name, m.role FROM households h \
             JOIN household_members m ON m.household_id = h.id \
             WHERE m.user_id = $1 ORDER BY h.id",
            params![user.id],
        )
        .await?;
    tx.commit().await?;
    let households = rows
        .iter()
        .map(|r| {
            Ok(UserHouseholdBrief {
                id: r.get("id")?,
                name: r.get("name")?,
                role: r.get("role")?,
            })
        })
        .collect::<AppResult<Vec<_>>>()?;
    Ok(Json(UserMeResponse {
        id: user.id,
        nickname: user.nickname,
        email: user.email,
        households,
    }))
}

/// `PATCH /users/me` — 닉네임 변경.
async fn update_me(
    State(state): State<AppState>,
    CurrentUser(mut user): CurrentUser,
    ApiJson(mut body): ApiJson<UpdateUserMeRequest>,
) -> AppResult<Json<UserSummary>> {
    body.validate()?;
    if body.nickname != user.nickname {
        let mut tx = state.db.begin().await?;
        tx.execute(
            "UPDATE users SET nickname = $1, updated_at = $2 WHERE id = $3",
            params![&body.nickname, utc_now(), user.id],
        )
        .await?;
        tx.commit().await?;
        user.nickname = body.nickname;
    }
    Ok(Json(UserSummary::of(&user)))
}

/// `POST /users/me/password` — 앱에서 비밀번호 바꾸기 (Phase 156).
///
/// - 지금 비밀번호 확인은 로그인과 **같은 실패 횟수·잠금**(`count_password_attempt`)을 쓴다. 액세스 토큰만 가진
///   사람이 이 경로로 비밀번호를 무제한 추측하지 못하게 하려는 것이다. 이 경로로 잠글 수 있는 정도는 아이디만
///   알면 로그인 경로로도 이미 가능하므로 새 위험이 아니다. IP 단위 `limit_auth` 도 같이 건다.
/// - 틀린 지금 비밀번호는 `400 INVALID_CURRENT_PASSWORD` — 401 이면 앱이 토큰 만료로 보고 갱신·로그아웃을 탄다.
/// - Phase 157: 지금 비밀번호가 틀려도 새 비밀번호가 저장된 비밀번호와 같으면(응답 유실 뒤 재시도) 이미 바뀐 것으로
///   보고 실패로 세지 않은 채 이 기기용 새 토큰을 준다. 시도 횟수는 두 비교가 모두 틀렸을 때만 센다(잠긴 계정은
///   해시 전에 바로 429). 확인한 사이 다른 요청이 먼저 바꿨으면 `409 PASSWORD_CHANGE_CONFLICT`.
/// - 성공하면 실패 횟수·잠금을 지우고, 이 사용자의 살아 있는 리프레시 토큰을 **모두** 폐기한 뒤 이 기기용 새 토큰
///   쌍을 로그인과 같은 모양(`TokenResponse`)으로 돌려준다. 다른 기기의 액세스 토큰은 만료(기본 30분)까지 남는다.
/// - 응답에 토큰이 들어 있어 `Idempotency-Key` 재생 대상에 넣지 않는다(토큰을 저장하지 않게).
async fn change_password(
    State(state): State<AppState>,
    _rl: AuthRateLimit,
    CurrentUser(user): CurrentUser,
    ClientIp(ip): ClientIp,
    ApiJson(body): ApiJson<ChangePasswordRequest>,
) -> AppResult<Json<TokenResponse>> {
    body.validate()?;
    let mut tx = state.db.begin().await?;
    let fresh = User::find(&mut tx, user.id).await?;
    tx.commit().await?;
    let Some(user) = fresh else {
        return Err(AppError::not_found(
            "USER_NOT_FOUND",
            "사용자를 찾을 수 없습니다.",
        ));
    };
    let Some(stored_hash) = user.password_hash.clone() else {
        return Err(AppError::new(
            "PASSWORD_NOT_SET",
            "비밀번호로 로그인하는 계정이 아닙니다.",
            400,
        ));
    };

    // Phase 157: 잠긴 계정은 해시 확인 전에 바로 429(로그인과 같은 문구).
    // Phase 181: 쓰던 주소에서는 로그인과 같이 남이 건 계정 잠금 대신 그 주소의 횟수를 쓴다(시도를 먼저 센다).
    let address = rate_limit_subject(&ip);
    let known_key = known_address_key(
        &state,
        user.id,
        &address,
        &credential_tag(Some(&stored_hash)),
        utc_now(),
    );
    // 해시 차례를 먼저 받는다: 서버가 바빠 503 으로 끝난 요청이 시도로 세어지지 않게 (로그인과 같은 순서)
    let permit = acquire_hash_permit(&state).await?;
    match known_key.as_deref() {
        Some(key) => count_attempt(&state, user.id, Some(key), utc_now()).await?,
        None => ensure_not_locked(&state, user.id).await?,
    }
    let current = body.current_password;
    let retried_new = body.new_password.clone();
    let checked_hash = stored_hash.clone();
    // Phase 157: 지금 비밀번호가 틀리면 새 비밀번호와도 비교한다 — 앞선 요청이 이미 바꿨는데 응답이 사라져 다시
    // 보낸 경우다. 해시 두 번은 같은 차례(permit) 안에서 한다.
    let check = hash_with_permit(permit, move || {
        if verify_password(&current, &checked_hash) {
            PasswordCheck::Current
        } else if verify_password(&retried_new, &checked_hash) {
            PasswordCheck::AlreadyChanged
        } else {
            PasswordCheck::Wrong
        }
    })
    .await?;
    match check {
        PasswordCheck::Current => {
            // 맞았으므로 위에서 먼저 센 이번 시도를 지운다
            clear_known_attempts(&state, known_key.as_deref());
        }
        PasswordCheck::AlreadyChanged => {
            // 이미 바뀐 것으로 본다: 실패로 세지 않고, 로그인 성공처럼 횟수·잠금을 지운 뒤 이 기기용 새 토큰만 준다.
            // 다른 토큰은 앞선 요청이 이미 폐기했고, 그 뒤 새 비밀번호로 로그인한 기기는 건드리지 않는다.
            let mut tx = state.db.begin().await?;
            tx.execute(
                "UPDATE users SET failed_login_attempts = 0, locked_until = $1, updated_at = $2 WHERE id = $3",
                params![None::<DateTime<Utc>>, utc_now(), user.id],
            )
            .await?;
            let tokens = issue_tokens(&mut tx, &state, &user).await?;
            tx.commit().await?;
            clear_known_attempts(&state, known_key.as_deref());
            return Ok(Json(tokens));
        }
        PasswordCheck::Wrong => {
            // 두 비교가 모두 틀렸을 때만 센다(잠금·남은 분 문구는 로그인과 같음).
            if known_key.is_none() {
                count_password_attempt(&state, user.id).await?;
            }
            return Err(AppError::new(
                "INVALID_CURRENT_PASSWORD",
                "지금 비밀번호가 맞지 않습니다.",
                400,
            ));
        }
    }

    let new_password = body.new_password;
    let new_hash = hash_blocking(&state, move || hash_password(&new_password)).await?;

    let now = utc_now();
    let mut tx = state.db.begin().await?;
    lock_user_refresh_tokens(&mut tx, user.id).await?;
    // 확인한 뒤 다른 요청(다른 기기의 변경·관리자 재설정)이 먼저 바꿨다면 덮어쓰지 않는다.
    let updated = tx
        .execute(
            "UPDATE users SET password_hash = $1, failed_login_attempts = 0, locked_until = $2, \
             updated_at = $3 WHERE id = $4 AND password_hash = $5",
            params![&new_hash, None::<DateTime<Utc>>, now, user.id, &stored_hash],
        )
        .await?;
    if updated != 1 {
        // Phase 157: 확인한 사이 다른 요청이 먼저 바꿨다 — 지금 비밀번호가 틀린 것이 아니므로 별도 코드.
        let _ = tx.rollback().await;
        return Err(AppError::new(
            "PASSWORD_CHANGE_CONFLICT",
            "다른 요청이 먼저 비밀번호를 바꿨습니다. 잠시 뒤 다시 시도해 주세요.",
            409,
        ));
    }
    tx.execute(
        "UPDATE refresh_tokens SET revoked_at = $1, replaced_by_id = $2 \
         WHERE user_id = $3 AND revoked_at IS NULL",
        params![now, REFRESH_REVOKED_BY_PASSWORD_CHANGE, user.id],
    )
    .await?;
    let tokens = issue_tokens(&mut tx, &state, &user).await?;
    tx.commit().await?;
    Ok(Json(tokens))
}
