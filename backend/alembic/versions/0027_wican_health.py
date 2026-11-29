"""wican_health — diagnostics pulled from the WiCAN-Pro over its HTTP API

The dongle cut out mid-drive on long trips (Nov 2026) and the only fix
was a power cycle. Firmware 6 keeps reboot forensics, a stored crash
report, latched faults, memory/temperature counters and a log ring, but
only answers on the home WiFi and a power cycle wipes most of it. The
wican_health worker saves them whenever the device is reachable.

One row per snapshot. ``kind`` is one of:

* ``status``  — GET /api/status every poll (uptime, boot counts, memory,
  die temperature, health counters): the trend.
* ``restart`` — GET /api/restart/history, stored when it changes.
* ``faults``  — GET /api/faults, stored when it changes.
* ``report``  — GET /api/restart/report (text), stored when it changes.
* ``ring``    — GET /api/logs/ring (text), on a new boot or every 30 min.

``digest`` is the SHA-256 of the body, so an unchanged document is not
stored twice.

Revision ID: 0027_wican_health
Revises: 0026_insight_features
"""

from __future__ import annotations

import sqlalchemy as sa
from sqlalchemy.dialects import postgresql

from alembic import op

revision: str = "0027_wican_health"
down_revision: str | None = "0026_insight_features"
branch_labels: str | None = None
depends_on: str | None = None


def upgrade() -> None:
    op.create_table(
        "wican_health",
        sa.Column("id", sa.BigInteger(), primary_key=True, autoincrement=True),
        sa.Column(
            "time", sa.DateTime(timezone=True), nullable=False, server_default=sa.text("now()")
        ),
        sa.Column("kind", sa.Text(), nullable=False),
        sa.Column("boot_count", sa.Integer(), nullable=True),
        sa.Column("unexpected_resets", sa.Integer(), nullable=True),
        sa.Column("uptime_s", sa.Integer(), nullable=True),
        sa.Column("temp_c", sa.Float(), nullable=True),
        sa.Column("data", postgresql.JSONB(), nullable=True),
        sa.Column("text", sa.Text(), nullable=True),
        sa.Column("digest", sa.Text(), nullable=False),
    )
    op.create_index("ix_wican_health_kind_time", "wican_health", ["kind", sa.text("time DESC")])


def downgrade() -> None:
    op.drop_index("ix_wican_health_kind_time", table_name="wican_health")
    op.drop_table("wican_health")
