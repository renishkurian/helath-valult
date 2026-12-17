"""add_todo_tasks

Revision ID: add_todo_tasks
Revises: seed_category_icon_defaults
Create Date: 2026-11-26
"""
from alembic import op
import sqlalchemy as sa

revision = "add_todo_tasks"
down_revision = "seed_category_icon_defaults"
branch_labels = None
depends_on = None


def upgrade():
    op.create_table(
        "todo_tasks",
        sa.Column("id", sa.String(32), primary_key=True),
        sa.Column("user_id", sa.String(32), sa.ForeignKey("users.id"), nullable=False, index=True),
        sa.Column("description", sa.Text, nullable=False),
        sa.Column("status", sa.String(20), nullable=False, server_default="pending"),
        sa.Column("ready_for_qa", sa.Boolean, nullable=False, server_default=sa.false()),
        sa.Column("final_eta", sa.String(20), nullable=False),
        sa.Column("notes", sa.Text, nullable=True),
        sa.Column("deleted_at", sa.DateTime, nullable=True, index=True),
        sa.Column("created_at", sa.DateTime, nullable=False, server_default=sa.func.now()),
        sa.Column("updated_at", sa.DateTime, nullable=False, server_default=sa.func.now()),
    )
    op.create_index("ix_todo_tasks_status", "todo_tasks", ["status"])
    op.create_index("ix_todo_tasks_created_at", "todo_tasks", ["created_at"])


def downgrade():
    op.drop_table("todo_tasks")
