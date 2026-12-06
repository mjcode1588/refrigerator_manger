from datetime import datetime

from sqlalchemy import DateTime, ForeignKey, Index, Integer, String, Text, func
from sqlalchemy.orm import Mapped, mapped_column

from app.db.base import Base, BigIntPK, pk_identity_column, utc_now


class DiagnosticReport(Base):
    """앱에서 전송된 민감정보 마스킹 완료 진단 리포트 (14일 자동 만료)."""

    __tablename__ = "diagnostic_reports"
    __table_args__ = (
        Index("ix_diagnostic_reports_created_at", "created_at"),
        Index("ix_diagnostic_reports_expires_at", "expires_at"),
    )

    id: Mapped[int] = pk_identity_column()
    user_id: Mapped[int] = mapped_column(
        BigIntPK,
        ForeignKey("users.id", ondelete="CASCADE"),
        nullable=False,
    )
    app_version: Mapped[str] = mapped_column(String(64), nullable=False)
    device_model: Mapped[str | None] = mapped_column(String(100), nullable=True)
    android_version: Mapped[str | None] = mapped_column(String(32), nullable=True)
    event_count: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    summary: Mapped[str | None] = mapped_column(String(300), nullable=True)
    payload_text: Mapped[str] = mapped_column(Text, nullable=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        default=utc_now,
        server_default=func.now(),
        nullable=False,
    )
    expires_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
    )
