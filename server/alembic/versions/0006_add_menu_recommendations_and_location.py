"""Add household location settings and menu_recommendations table

Revision ID: 0006_add_menu_recommendations_and_location
Revises: 0005_add_shopping_items
Create Date: 2026-11-30 06:00:00
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0006_add_menu_recommendations_and_location"
down_revision: str | Sequence[str] | None = "0005_add_shopping_items"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column(
        "households",
        sa.Column("region_name", sa.String(length=100), nullable=True),
    )
    op.add_column(
        "households",
        sa.Column("preferred_marts", sa.String(length=255), nullable=True),
    )

    op.create_table(
        "menu_recommendations",
        sa.Column("id", sa.BigInteger(), sa.Identity(always=False), nullable=False),
        sa.Column("household_id", sa.BigInteger(), nullable=False),
        sa.Column("requested_by", sa.BigInteger(), nullable=False),
        sa.Column("request_context_json", sa.Text(), nullable=False),
        sa.Column("result_json", sa.Text(), nullable=False),
        sa.Column("model_name", sa.String(length=64), nullable=False),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.func.now(),
            nullable=False,
        ),
        sa.ForeignKeyConstraint(["household_id"], ["households.id"], ondelete="CASCADE"),
        sa.ForeignKeyConstraint(["requested_by"], ["users.id"]),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index(
        "ix_menu_recommendations_household_created",
        "menu_recommendations",
        ["household_id", "created_at"],
        unique=False,
    )


def downgrade() -> None:
    op.drop_index(
        "ix_menu_recommendations_household_created",
        table_name="menu_recommendations",
    )
    op.drop_table("menu_recommendations")
    op.drop_column("households", "preferred_marts")
    op.drop_column("households", "region_name")
