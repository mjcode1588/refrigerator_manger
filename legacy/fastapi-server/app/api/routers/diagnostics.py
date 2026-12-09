from datetime import timedelta

from fastapi import APIRouter, Depends, Query, status
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.api.deps import InboxPrincipal, get_current_user, get_db, get_inbox_principal
from app.core.config import settings
from app.core.errors import AppError
from app.core.rate_limit import limit_diagnostic_report, limit_inbox
from app.db.base import utc_now
from app.db.models import DiagnosticReport, User
from app.schemas.diagnostic import (
    DiagnosticReportCreate,
    DiagnosticReportCreatedResponse,
    DiagnosticReportItem,
)
from app.services.diagnostics import (
    cleanup_expired_diagnostic_reports,
    sanitize_diagnostic_text,
)

router = APIRouter(prefix="/diagnostics", tags=["diagnostics"])


@router.post(
    "/reports",
    response_model=DiagnosticReportCreatedResponse,
    status_code=status.HTTP_201_CREATED,
    dependencies=[Depends(limit_diagnostic_report)],
)
def create_diagnostic_report(
    payload: DiagnosticReportCreate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> DiagnosticReportCreatedResponse:
    sanitized_payload = sanitize_diagnostic_text(
        payload.payload_text,
        max_chars=settings.diagnostic_report_max_chars,
    )
    if not sanitized_payload:
        raise AppError("EMPTY_DIAGNOSTIC_REPORT", "전송할 진단 로그 내용이 비어 있습니다.", 400)

    sanitized_summary = (
        sanitize_diagnostic_text(payload.summary, max_chars=300)
        if payload.summary
        else None
    )
    now = utc_now()
    expires_at = now + timedelta(days=max(1, settings.diagnostic_report_retention_days))

    report = DiagnosticReport(
        user_id=user.id,
        app_version=payload.app_version.strip()[:64],
        device_model=payload.device_model.strip()[:100] if payload.device_model else None,
        android_version=payload.android_version.strip()[:32] if payload.android_version else None,
        event_count=payload.event_count,
        summary=sanitized_summary,
        payload_text=sanitized_payload,
        created_at=now,
        expires_at=expires_at,
    )
    db.add(report)
    db.commit()
    db.refresh(report)

    return DiagnosticReportCreatedResponse(
        id=report.id,
        created_at=report.created_at,
        expires_at=report.expires_at,
    )


@router.get(
    "/reports",
    response_model=list[DiagnosticReportItem],
    dependencies=[Depends(limit_inbox)],
)
def list_diagnostic_reports(
    limit: int = Query(default=20, ge=1, le=50),
    principal: InboxPrincipal = Depends(get_inbox_principal),
    db: Session = Depends(get_db),
) -> list[DiagnosticReportItem]:
    # 조회 시 만료된 리포트가 있으면 함께 정리
    cleanup_expired_diagnostic_reports(db)
    now = utc_now()
    stmt = (
        select(DiagnosticReport, User.nickname)
        .join(User, User.id == DiagnosticReport.user_id)
        .where(DiagnosticReport.expires_at >= now)
    )
    if not principal.is_operator:
        if principal.user is None:
            raise AppError("UNAUTHORIZED", "인증 토큰이 필요합니다.", 401)
        stmt = stmt.where(DiagnosticReport.user_id == principal.user.id)

    rows = db.execute(
        stmt.order_by(DiagnosticReport.created_at.desc(), DiagnosticReport.id.desc()).limit(limit)
    ).all()

    return [
        DiagnosticReportItem(
            id=report.id,
            user_id=report.user_id,
            user_nickname=nickname,
            app_version=report.app_version,
            device_model=report.device_model,
            android_version=report.android_version,
            event_count=report.event_count,
            summary=report.summary,
            payload_text=report.payload_text,
            created_at=report.created_at,
            expires_at=report.expires_at,
        )
        for report, nickname in rows
    ]
