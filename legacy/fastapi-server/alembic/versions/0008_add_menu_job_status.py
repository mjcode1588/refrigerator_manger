"""Add async job status columns to menu_recommendations

Revision ID: 0008_add_menu_job_status
Revises: 0007_add_household_categories
Create Date: 2026-12-01 02:00:00
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0008_add_menu_job_status"
down_revision: str | Sequence[str] | None = "0007_add_household_categories"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column(
        "menu_recommendations",
        sa.Column(
            "status",
            sa.String(length=20),
            server_default="SUCCEEDED",
            nullable=False,
        ),
    )
    op.add_column(
        "menu_recommendations",
        sa.Column("progress_stage", sa.String(length=100), nullable=True),
    )
    op.add_column(
        "menu_recommendations",
        sa.Column("error_code", sa.String(length=64), nullable=True),
    )
    op.add_column(
        "menu_recommendations",
        sa.Column("error_message", sa.String(length=500), nullable=True),
    )


def downgrade() -> None:
    op.drop_column("menu_recommendations", "error_message")
    op.drop_column("menu_recommendations", "error_code")
    op.drop_column("menu_recommendations", "progress_stage")
    op.drop_column("menu_recommendations", "status")
