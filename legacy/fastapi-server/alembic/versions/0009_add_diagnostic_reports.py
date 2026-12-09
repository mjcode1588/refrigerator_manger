"""Add diagnostic_reports table for secure remote diagnostic collection

Revision ID: 0009_add_diagnostic_reports
Revises: 0008_add_menu_job_status
Create Date: 2026-12-06 13:50:00
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0009_add_diagnostic_reports"
down_revision: str | Sequence[str] | None = "0008_add_menu_job_status"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "diagnostic_reports",
        sa.Column(
            "id",
            sa.BigInteger().with_variant(sa.Integer, "sqlite"),
            sa.Identity(),
            primary_key=True,
        ),
        sa.Column(
            "user_id",
            sa.BigInteger().with_variant(sa.Integer, "sqlite"),
            sa.ForeignKey("users.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("app_version", sa.String(length=64), nullable=False),
        sa.Column("device_model", sa.String(length=100), nullable=True),
        sa.Column("android_version", sa.String(length=32), nullable=True),
        sa.Column("event_count", sa.Integer(), server_default="0", nullable=False),
        sa.Column("summary", sa.String(length=300), nullable=True),
        sa.Column("payload_text", sa.Text(), nullable=False),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.func.now(),
            nullable=False,
        ),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
    )
    op.create_index("ix_diagnostic_reports_created_at", "diagnostic_reports", ["created_at"])
    op.create_index("ix_diagnostic_reports_expires_at", "diagnostic_reports", ["expires_at"])


def downgrade() -> None:
    op.drop_index("ix_diagnostic_reports_expires_at", table_name="diagnostic_reports")
    op.drop_index("ix_diagnostic_reports_created_at", table_name="diagnostic_reports")
    op.drop_table("diagnostic_reports")
