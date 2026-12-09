from datetime import datetime

from sqlalchemy import DateTime, ForeignKey, Index, Integer, String, func
from sqlalchemy.orm import Mapped, mapped_column

from app.db.base import Base, BigIntPK, pk_identity_column, utc_now


class AiUsageLog(Base):
    """Phase 24: LLM 호출 1건당 1행 — 무료 한도 버킷 잔여량 및 추천별 usage_summary 계산용.

    DB 벤더 중립 타입만 사용(BIGINT/VARCHAR/INTEGER/TIMESTAMP WITH TIME ZONE).
    가구·추천이 삭제되어도 서버 전체 한도 집계를 유지하도록 FK는 ON DELETE SET NULL.
    """

    __tablename__ = "ai_usage_logs"
    __table_args__ = (
        Index("ix_ai_usage_logs_provider_created", "provider", "created_at"),
        Index("ix_ai_usage_logs_household_created", "household_id", "created_at"),
        Index("ix_ai_usage_logs_recommendation", "recommendation_id"),
    )

    id: Mapped[int] = pk_identity_column()
    household_id: Mapped[int | None] = mapped_column(
        BigIntPK, ForeignKey("households.id", ondelete="SET NULL"), nullable=True
    )
    recommendation_id: Mapped[int | None] = mapped_column(
        BigIntPK, ForeignKey("menu_recommendations.id", ondelete="SET NULL"), nullable=True
    )
    provider: Mapped[str] = mapped_column(String(32), nullable=False)
    model_name: Mapped[str] = mapped_column(String(64), nullable=False)
    task_role: Mapped[str] = mapped_column(String(32), nullable=False)
    input_tokens: Mapped[int] = mapped_column(
        Integer, nullable=False, default=0, server_default="0"
    )
    output_tokens: Mapped[int] = mapped_column(
        Integer, nullable=False, default=0, server_default="0"
    )
    total_tokens: Mapped[int] = mapped_column(
        Integer, nullable=False, default=0, server_default="0"
    )
    search_calls: Mapped[int] = mapped_column(
        Integer, nullable=False, default=0, server_default="0"
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        default=utc_now,
        server_default=func.now(),
        nullable=False,
    )
