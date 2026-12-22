"""deleted trips

Remembers the time range of each trip the user deleted. The deriver builds
trips from raw readings every 5 minutes and looks back 24 hours, so without
this record a deleted trip was rebuilt a few minutes later.

Revision ID: 0029_deleted_trips
Revises: 0028_fuel_estimate_source
"""

from __future__ import annotations

from alembic import op

revision: str = "0029_deleted_trips"
down_revision: str | None = "0028_fuel_estimate_source"
branch_labels: str | None = None
depends_on: str | None = None


def upgrade() -> None:
    op.execute(
        """
        CREATE TABLE deleted_trips (
            trip_id     uuid PRIMARY KEY,
            vehicle_id  uuid NOT NULL REFERENCES vehicles(id) ON DELETE CASCADE,
            started_at  timestamptz NOT NULL,
            ended_at    timestamptz NOT NULL,
            deleted_at  timestamptz NOT NULL DEFAULT now()
        )
        """
    )
    op.execute(
        "CREATE INDEX ix_deleted_trips_vehicle_ended "
        "ON deleted_trips (vehicle_id, ended_at)"
    )


def downgrade() -> None:
    op.execute("DROP TABLE deleted_trips")
