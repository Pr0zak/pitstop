"""A trip the user deleted stays deleted.

The raw readings outlive the trip row, and the deriver rebuilds trips from
them every 5 minutes, so a deleted trip used to come straight back.
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from uuid import uuid4

import pytest

from pitstop.config import settings
from pitstop.workers.trip_deriver import _derive_for_vehicle

from .conftest import _has_pg_env

pytestmark = pytest.mark.skipif(not _has_pg_env(), reason="no test Postgres configured")


async def _seed_drive(pg_pool, start: datetime) -> str:
    async with pg_pool.acquire() as conn:
        vid = await conn.fetchval(
            "INSERT INTO vehicles (slug, name) VALUES ($1, 'deleted trip') RETURNING id",
            f"apitest-del-{uuid4().hex[:8]}",
        )
        rows = []
        for i in range(120):
            t = start + timedelta(seconds=10 * i)
            rows.append((t, vid, "engine_rpm", 1800.0))
            rows.append((t, vid, "vehicle_speed", 60.0))
        await conn.executemany(
            "INSERT INTO pid_readings (time, vehicle_id, metric, value_num, source) "
            "VALUES ($1, $2, $3, $4, 'bridge')",
            rows,
        )
    return vid


async def _derive(pg_pool, vid, since) -> list:
    async with pg_pool.acquire() as conn:
        await _derive_for_vehicle(conn, vid, since, settings)
        return await conn.fetch("SELECT id FROM trips WHERE vehicle_id = $1", vid)


async def test_deleted_trip_is_not_rebuilt(
    pg_pool, cleanup_test_vehicles, client, ingest_token
) -> None:
    start = datetime.now(UTC) - timedelta(hours=3)
    since = start - timedelta(hours=1)
    vid = await _seed_drive(pg_pool, start)
    trips = await _derive(pg_pool, vid, since)
    assert len(trips) == 1

    r = client.delete(
        f"/trips/{trips[0]['id']}", headers={"Authorization": f"Bearer {ingest_token}"}
    )
    assert r.status_code == 204
    assert await _derive(pg_pool, vid, since) == []


def test_deleting_an_unknown_trip_is_404(client, ingest_token) -> None:
    r = client.delete(f"/trips/{uuid4()}", headers={"Authorization": f"Bearer {ingest_token}"})
    assert r.status_code == 404


async def test_resent_drive_does_not_bring_the_trip_back(
    pg_pool, cleanup_test_vehicles, test_app, client, ingest_token
) -> None:
    from pitstop.api import drive_ingest

    test_app.include_router(drive_ingest.router)
    start = datetime.now(UTC) - timedelta(hours=2)
    vid = await _seed_drive(pg_pool, start)
    auth = {"Authorization": f"Bearer {ingest_token}"}
    body = {
        "client_drive_uuid": str(uuid4()),
        "vehicle_id": str(vid),
        "device_id": "test",
        "started_at": start.isoformat(),
        "ended_at": (start + timedelta(minutes=20)).isoformat(),
        "frame_count": 0,
        "pid_readings": [],
        "gps_points": [],
        "engine_events": [],
    }
    first = client.post("/ingest/drive", json=body, headers=auth)
    assert first.status_code == 200, first.text
    trip_id = first.json()["trip_id"]
    assert client.delete(f"/trips/{trip_id}", headers=auth).status_code == 204

    again = client.post("/ingest/drive", json=body, headers=auth)
    assert again.status_code == 200, again.text
    assert again.json()["duplicate"] is True
    async with pg_pool.acquire() as conn:
        assert not await conn.fetchval("SELECT count(*) FROM trips WHERE vehicle_id = $1", vid)
