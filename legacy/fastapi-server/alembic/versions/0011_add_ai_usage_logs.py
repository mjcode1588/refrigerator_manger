"""Add ai_usage_logs table for multi-LLM free-tier quota tracking (Phase 24)

Revision ID: 0011_add_ai_usage_logs
Revises: 0010_add_feature_requests
Create Date: 2026-12-08 12:00:00
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0011_add_ai_usage_logs"
down_revision: str | Sequence[str] | None = "0010_add_feature_requests"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

_BIGINT = sa.BigInteger().with_variant(sa.Integer, "sqlite")


def upgrade() -> None:
    op.create_table(
        "ai_usage_logs",
        sa.Column("id", _BIGINT, sa.Identity(), primary_key=True),
        sa.Column(
            "household_id",
            _BIGINT,
            sa.ForeignKey("households.id", ondelete="SET NULL"),
            nullable=True,
        ),
        sa.Column(
            "recommendation_id",
            _BIGINT,
            sa.ForeignKey("menu_recommendations.id", ondelete="SET NULL"),
            nullable=True,
        ),
        sa.Column("provider", sa.String(length=32), nullable=False),
        sa.Column("model_name", sa.String(length=64), nullable=False),
        sa.Column("task_role", sa.String(length=32), nullable=False),
        sa.Column("input_tokens", sa.Integer(), server_default="0", nullable=False),
        sa.Column("output_tokens", sa.Integer(), server_default="0", nullable=False),
        sa.Column("total_tokens", sa.Integer(), server_default="0", nullable=False),
        sa.Column("search_calls", sa.Integer(), server_default="0", nullable=False),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.func.now(),
            nullable=False,
        ),
    )
    op.create_index(
        "ix_ai_usage_logs_provider_created",
        "ai_usage_logs",
        ["provider", "created_at"],
    )
    op.create_index(
        "ix_ai_usage_logs_household_created",
        "ai_usage_logs",
        ["household_id", "created_at"],
    )
    op.create_index(
        "ix_ai_usage_logs_recommendation",
        "ai_usage_logs",
        ["recommendation_id"],
    )


def downgrade() -> None:
    op.drop_index("ix_ai_usage_logs_recommendation", table_name="ai_usage_logs")
    op.drop_index("ix_ai_usage_logs_household_created", table_name="ai_usage_logs")
    op.drop_index("ix_ai_usage_logs_provider_created", table_name="ai_usage_logs")
    op.drop_table("ai_usage_logs")
