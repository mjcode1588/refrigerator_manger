//! 만료된 인증 관련 행 정리 (Phase 48).
//!
//! 리프레시 토큰은 갱신할 때마다 새 행이 생기고 이전 행은 폐기 표시만 되며, 초대 코드도 만료 후 남는다.
//! 만료 뒤 유예 기간이 지난 행은 어떤 요청에서도 쓰이지 않으므로 주기 작업에서 지운다.

use chrono::Duration;

use crate::db::Db;
use crate::error::AppResult;
use crate::params;
use crate::time::utc_now;

/// 만료 후 이 기간이 지난 행만 지운다 (서버·기기 시계 차이와 사후 확인을 위한 여유).
pub const EXPIRED_AUTH_ROW_GRACE_DAYS: i64 = 7;

/// 만료 + 유예 기간이 지난 리프레시 토큰·초대 코드를 지우고 `(토큰 수, 초대 코드 수)`를 돌려준다.
///
/// 폐기(`revoked_at`)됐지만 아직 만료 전인 토큰은 재사용 탐지에 쓰이므로 남긴다.
pub async fn cleanup_expired_auth_rows(db: &Db) -> AppResult<(u64, u64)> {
    let cutoff = utc_now() - Duration::days(EXPIRED_AUTH_ROW_GRACE_DAYS);
    let mut tx = db.begin().await?;
    let tokens = tx
        .execute(
            "DELETE FROM refresh_tokens WHERE expires_at < $1",
            params![cutoff],
        )
        .await?;
    let invites = tx
        .execute(
            "DELETE FROM invite_codes WHERE expires_at < $1",
            params![cutoff],
        )
        .await?;
    tx.commit().await?;
    Ok((tokens, invites))
}
