//! 진단 리포트 마스킹/만료 정리 (`app/services/diagnostics.py`).

use std::sync::LazyLock;

use regex::Regex;

use crate::db::{Db, Tx};
use crate::error::{AppError, AppResult};
use crate::params;
use crate::time::utc_now;

static REDACT_PATTERNS: LazyLock<Vec<(Regex, &'static str)>> = LazyLock::new(|| {
    vec![
        (Regex::new(r"(?i)(Bearer\s+)[A-Za-z0-9\-._~+/]+=*").unwrap(), "${1}[REDACTED]"),
        (
            Regex::new(r"\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b").unwrap(),
            "[REDACTED_JWT]",
        ),
        (Regex::new(r"\bsk-[A-Za-z0-9_\-]{12,}\b").unwrap(), "[REDACTED_KEY]"),
        (
            Regex::new(
                r#"(?i)("?(?:authorization|password|passwd|refresh_token|access_token|cookie|set-cookie|api_key|secret)"?\s*[:=]\s*"?)([^",\s\r\n}]+)"#,
            )
            .unwrap(),
            "${1}[REDACTED]",
        ),
        (Regex::new(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b").unwrap(), "[REDACTED_EMAIL]"),
    ]
});

/// 민감정보 패턴 제거 + 최대 길이(문자 수) 제한.
pub fn sanitize_diagnostic_text(text: &str, max_chars: usize) -> String {
    let mut cleaned = text.trim().to_string();
    for (re, rep) in REDACT_PATTERNS.iter() {
        cleaned = re.replace_all(&cleaned, *rep).into_owned();
    }
    if cleaned.chars().count() > max_chars {
        let suffix = "\n... [TRUNCATED]";
        let keep = max_chars.saturating_sub(suffix.chars().count());
        cleaned = cleaned.chars().take(keep).collect::<String>() + suffix;
    }
    cleaned
}

/// 만료(expires_at)된 진단 리포트 삭제.
pub async fn cleanup_expired_diagnostic_reports(db: &Db) -> AppResult<u64> {
    let mut tx = db.begin().await?;
    let n = tx
        .execute(
            "DELETE FROM diagnostic_reports WHERE expires_at < $1",
            params![utc_now()],
        )
        .await?;
    tx.commit().await?;
    Ok(n)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn redacts_secrets() {
        let s = sanitize_diagnostic_text(
            "Authorization: Bearer abc.def.ghi user@example.com \"password\":\"hunter2\" sk-abcdefghijklmnop",
            32768,
        );
        assert!(!s.contains("abc.def.ghi"));
        assert!(s.contains("[REDACTED_EMAIL]"));
        assert!(!s.contains("hunter2"));
        assert!(s.contains("[REDACTED_KEY]"));
        let long = sanitize_diagnostic_text(&"가".repeat(100), 50);
        assert_eq!(long.chars().count(), 50);
        assert!(long.ends_with("[TRUNCATED]"));
    }
}

/// Phase 71: 사용자별 최근 24시간 작성 한도 (진단 리포트·기능 제안 각각).
/// 앱은 사용자가 직접 누를 때만 보내므로 정상 사용에서는 닿지 않는다.
pub const DAILY_SUBMISSION_LIMIT: i64 = 20;

/// 작성 테이블별 사용자 하루 한도. IP 분당 제한만으로는 로그인한 한 사용자가 계속 보내면 저장량이
/// 끝없이 늘 수 있어(기능 제안은 보관 기한 없음) 사용자 단위로도 막는다.
#[derive(Debug, Clone, Copy)]
pub enum SubmissionKind {
    DiagnosticReport,
    FeatureRequest,
}

pub async fn ensure_daily_submission_quota(
    tx: &mut Tx,
    kind: SubmissionKind,
    user_id: i64,
) -> AppResult<()> {
    let table = match kind {
        SubmissionKind::DiagnosticReport => "diagnostic_reports",
        SubmissionKind::FeatureRequest => "feature_requests",
    };
    let since = utc_now() - chrono::Duration::hours(24);
    let n = tx
        .scalar_i64(
            &format!("SELECT COUNT(*) AS n FROM {table} WHERE user_id = $1 AND created_at > $2"),
            params![user_id, since],
        )
        .await?;
    if n >= DAILY_SUBMISSION_LIMIT {
        return Err(AppError::new(
            "DAILY_SUBMISSION_LIMIT",
            format!(
                "하루에 보낼 수 있는 횟수({DAILY_SUBMISSION_LIMIT}회)를 넘었습니다. 내일 다시 보내 주세요."
            ),
            429,
        ));
    }
    Ok(())
}
