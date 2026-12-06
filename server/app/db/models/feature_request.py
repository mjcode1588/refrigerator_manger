from sqlalchemy import ForeignKey, Index, String, Text
from sqlalchemy.orm import Mapped, mapped_column

from app.db.base import Base, BigIntPK, TimestampMixin, pk_identity_column


class FeatureRequest(Base, TimestampMixin):
    """앱 사용 중 작성한 기능 제안 · 개발 메모 (가족 인증 계정 전용)."""

    __tablename__ = "feature_requests"
    __table_args__ = (Index("ix_feature_requests_status_created_at", "status", "created_at"),)

    id: Mapped[int] = pk_identity_column()
    user_id: Mapped[int] = mapped_column(
        BigIntPK,
        ForeignKey("users.id", ondelete="CASCADE"),
        nullable=False,
    )
    category: Mapped[str] = mapped_column(String(20), default="FEATURE", nullable=False)
    title: Mapped[str] = mapped_column(String(120), nullable=False)
    content: Mapped[str] = mapped_column(Text, nullable=False)
    status: Mapped[str] = mapped_column(String(20), default="OPEN", nullable=False)
    app_version: Mapped[str | None] = mapped_column(String(64), nullable=True)
