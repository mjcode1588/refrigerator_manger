//! Phase 154: 운영 명령 — `fridge-server reset-password <아이디>`.
//!
//! 가족이 비밀번호를 잊으면 앱에서 되찾을 방법이 없고 가입은 상한(기본 2명)이 있어 새로 만들 수도 없다.
//! 서버 관리자가 컨테이너 안에서 새 비밀번호를 표준 입력으로 넣으면:
//! - 가입과 같은 비밀번호 규칙(8~128자, 공백만은 안 됨, NUL 안 됨)으로 검사하고 같은 함수(`hash_password`)로 저장,
//! - 로그인 실패 횟수·잠금(`failed_login_attempts`·`locked_until`)을 지우고,
//! - 그 사용자의 살아 있는 리프레시 토큰을 모두 폐기한다(다른 기기는 다시 로그인).

use std::io::BufRead;

use crate::db::Db;
use crate::error::AppError;
use crate::params;
use crate::routes::auth::REFRESH_REVOKED_BY_PASSWORD_CHANGE;
use crate::security::hash_password;
use crate::services::household_lock::lock_user_refresh_tokens;
use crate::time::utc_now;

/// 비밀번호 길이 규칙 (가입 `RegisterRequest` 와 같음).
pub const PASSWORD_MIN_CHARS: usize = 8;
pub const PASSWORD_MAX_CHARS: usize = 128;

#[derive(Debug)]
pub enum ResetPasswordError {
    /// 아이디가 없거나 아이디·비밀번호 계정이 아님
    UnknownUser,
    /// 비밀번호 규칙 위반 (사람이 읽을 이유)
    InvalidPassword(&'static str),
    Db(AppError),
}

impl std::fmt::Display for ResetPasswordError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ResetPasswordError::UnknownUser => write!(f, "해당 아이디의 계정이 없습니다."),
            ResetPasswordError::InvalidPassword(why) => {
                write!(f, "비밀번호를 쓸 수 없습니다: {why}")
            }
            ResetPasswordError::Db(e) => write!(f, "DB 오류: {e:?}"),
        }
    }
}

impl std::error::Error for ResetPasswordError {}

impl From<AppError> for ResetPasswordError {
    fn from(e: AppError) -> Self {
        ResetPasswordError::Db(e)
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct ResetPasswordOutcome {
    pub user_id: i64,
    pub username: String,
    /// 이번에 폐기한 리프레시 토큰 수
    pub revoked_refresh_tokens: u64,
}

/// 가입과 같은 비밀번호 규칙.
pub fn validate_new_password(password: &str) -> Result<(), &'static str> {
    if password.contains('\0') {
        return Err("NUL 문자는 쓸 수 없습니다.");
    }
    let n = password.chars().count();
    if n < PASSWORD_MIN_CHARS {
        return Err("8자 이상이어야 합니다.");
    }
    if n > PASSWORD_MAX_CHARS {
        return Err("128자 이하여야 합니다.");
    }
    if password.trim().is_empty() {
        return Err("공백만 포함된 비밀번호는 쓸 수 없습니다.");
    }
    Ok(())
}

/// 표준 입력에서 한 줄을 읽어 끝의 줄바꿈(`\n`·`\r\n`)만 뗀다. 입력이 없으면 `None`.
pub fn read_password_line(reader: &mut impl BufRead) -> std::io::Result<Option<String>> {
    let mut line = String::new();
    if reader.read_line(&mut line)? == 0 {
        return Ok(None);
    }
    if line.ends_with('\n') {
        line.pop();
        if line.ends_with('\r') {
            line.pop();
        }
    }
    Ok(Some(line))
}

/// 비밀번호 재설정. 아이디는 로그인과 같이 앞뒤 공백을 떼고 소문자로 찾는다.
pub async fn reset_password(
    db: &Db,
    username: &str,
    new_password: &str,
) -> Result<ResetPasswordOutcome, ResetPasswordError> {
    validate_new_password(new_password).map_err(ResetPasswordError::InvalidPassword)?;
    let username = username.trim().to_lowercase();
    if username.is_empty() {
        return Err(ResetPasswordError::UnknownUser);
    }
    let mut tx = db.begin().await?;
    let row = tx
        .fetch_optional(
            "SELECT id, password_hash FROM users WHERE username = $1",
            params![&username],
        )
        .await?;
    tx.commit().await?;
    let Some(row) = row else {
        return Err(ResetPasswordError::UnknownUser);
    };
    let user_id: i64 = row.get("id")?;
    if row.get::<Option<String>>("password_hash")?.is_none() {
        return Err(ResetPasswordError::UnknownUser);
    }

    let password = new_password.to_string();
    let hash = tokio::task::spawn_blocking(move || hash_password(&password))
        .await
        .map_err(|e| ResetPasswordError::Db(AppError::internal(e, "RuntimeError")))?;

    let now = utc_now();
    let mut tx = db.begin().await?;
    lock_user_refresh_tokens(&mut tx, user_id).await?;
    tx.execute(
        "UPDATE users SET password_hash = $1, failed_login_attempts = 0, locked_until = $2, \
         updated_at = $3 WHERE id = $4",
        params![&hash, None::<chrono::DateTime<chrono::Utc>>, now, user_id],
    )
    .await?;
    // Phase 157: 비밀번호 변경과 같은 표시(-1)로 폐기한다. 표시가 없으면 옛 기기가 나중에 이 토큰으로 갱신할 때
    // 탈취로 보고 재설정 뒤 새로 로그인한 기기까지 모두 끊는다.
    let revoked = tx
        .execute(
            "UPDATE refresh_tokens SET revoked_at = $1, replaced_by_id = $2 \
             WHERE user_id = $3 AND revoked_at IS NULL",
            params![now, REFRESH_REVOKED_BY_PASSWORD_CHANGE, user_id],
        )
        .await?;
    tx.commit().await?;
    Ok(ResetPasswordOutcome {
        user_id,
        username,
        revoked_refresh_tokens: revoked,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn password_rules_match_registration() {
        assert!(validate_new_password("short").is_err());
        assert!(validate_new_password("        ").is_err());
        assert!(validate_new_password("abc\0defgh").is_err());
        assert!(validate_new_password(&"가".repeat(129)).is_err());
        assert!(validate_new_password(&"가".repeat(128)).is_ok());
        assert!(validate_new_password("new-pass-123").is_ok());
    }

    #[test]
    fn reads_one_line_without_newline() {
        let mut r = std::io::Cursor::new(b"pass word\r\nnext\n".to_vec());
        assert_eq!(
            read_password_line(&mut r).unwrap().as_deref(),
            Some("pass word")
        );
        let mut empty = std::io::Cursor::new(Vec::<u8>::new());
        assert_eq!(read_password_line(&mut empty).unwrap(), None);
    }
}
