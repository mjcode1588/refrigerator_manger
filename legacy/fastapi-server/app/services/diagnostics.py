import re

from sqlalchemy import delete
from sqlalchemy.orm import Session

from app.db.base import utc_now
from app.db.models.diagnostic_report import DiagnosticReport

# 민감정보 자동 마스킹 정규식 (토큰·JWT·비밀번호·쿠키·API 키·이메일)
_REDACT_PATTERNS: list[tuple[re.Pattern[str], str]] = [
    (re.compile(r"(?i)(Bearer\s+)[A-Za-z0-9\-._~+/]+=*"), r"\1[REDACTED]"),
    (
        re.compile(r"\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b"),
        "[REDACTED_JWT]",
    ),
    (re.compile(r"\bsk-[A-Za-z0-9_\-]{12,}\b"), "[REDACTED_KEY]"),
    (
        re.compile(
            r'(?i)("?(?:authorization|password|passwd|refresh_token|access_token|cookie|set-cookie|api_key|secret)"?\s*[:=]\s*"?)([^",\s\r\n}]+)'
        ),
        r"\1[REDACTED]",
    ),
    (re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"), "[REDACTED_EMAIL]"),
]


def sanitize_diagnostic_text(text: str, max_chars: int = 32_768) -> str:
    """진단 로그 본문에서 민감정보 패턴을 제거하고 최대 길이를 제한한다."""
    cleaned = text.strip()
    for pattern, replacement in _REDACT_PATTERNS:
        cleaned = pattern.sub(replacement, cleaned)
    if len(cleaned) > max_chars:
        suffix = "\n... [TRUNCATED]"
        cleaned = cleaned[: max_chars - len(suffix)] + suffix
    return cleaned


def cleanup_expired_diagnostic_reports(db: Session) -> int:
    """만료 시각(expires_at)이 지난 진단 리포트를 DB에서 자동 삭제한다."""
    now = utc_now()
    result = db.execute(delete(DiagnosticReport).where(DiagnosticReport.expires_at < now))
    db.commit()
    return int(result.rowcount or 0)
