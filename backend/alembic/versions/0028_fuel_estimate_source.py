"""fuel estimate source + cluster ceiling

Two vehicle columns for the fuel display (ADR-025 amendment 2):

* ``fuel_level_estimate_source`` — what last set ``fuel_level_estimate_l``:
  ``cluster`` (snapped to the dash gauge), ``sensor`` (snapped to the raw
  % PID), ``fillup_full``, ``fillup`` (partial), or ``trip``. Without it the
  display rule could not tell "the estimate is the gauge's figure" from
  "the estimate after a drive", so a gauge snap was labelled "estimate"
  ten minutes after the car was parked. NULL for estimates written before
  this column existed.

* ``fuel_cluster_max_l`` — the highest litres the instrument cluster
  reports on a full tank. A Honda gauge stops a few litres below the
  configured tank capacity (the float tops out before the filler neck is
  full), so a reading at this ceiling means "at least this much". The
  snap must not pull a fresh fill-up down to it. Learned from phone
  readings after full fill-ups; seeded here from history.

Revision ID: 0028_fuel_estimate_source
Revises: 0027_wican_health
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision: str = "0028_fuel_estimate_source"
down_revision: str | None = "0027_wican_health"
branch_labels: str | None = None
depends_on: str | None = None


def upgrade() -> None:
    op.add_column(
        "vehicles", sa.Column("fuel_level_estimate_source", sa.Text(), nullable=True)
    )
    op.add_column("vehicles", sa.Column("fuel_cluster_max_l", sa.Float(), nullable=True))
    # Seed the ceiling from the highest phone-captured cluster reading that
    # is a plausible full tank (80-105 % of capacity). Dongle rows are left
    # out: they can be replayed frames (ADR-025).
    op.execute(
        """
        UPDATE vehicles v
           SET fuel_cluster_max_l = m.max_l
          FROM (
            SELECT r.vehicle_id, max(r.value_num) AS max_l
              FROM pid_readings r
              JOIN vehicles vv ON vv.id = r.vehicle_id
             WHERE r.metric = 'fuel_level_l'
               AND r.source IN ('bridge', 'phone_batch')
               AND vv.tank_capacity_l IS NOT NULL
               AND r.value_num >= vv.tank_capacity_l * 0.8
               AND r.value_num <= vv.tank_capacity_l * 1.05
             GROUP BY r.vehicle_id
          ) m
         WHERE v.id = m.vehicle_id
        """
    )


def downgrade() -> None:
    op.drop_column("vehicles", "fuel_cluster_max_l")
    op.drop_column("vehicles", "fuel_level_estimate_source")
