"""The phone's fill-up POST: missed flag, fuel type and the odometer fallback."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from uuid import uuid4

import pytest

from .conftest import _has_pg_env

pytestmark = pytest.mark.skipif(not _has_pg_env(), reason="no test Postgres configured")

NOW = datetime.now(UTC).replace(microsecond=0)


async def _vehicle(pg_pool, **cols) -> tuple[str, str]:
    slug = f"apitest-pf-{uuid4().hex[:8]}"
    cols = {"slug": slug, "name": "phone fill", "dist_unit": 1, "fuel_unit": 1, **cols}
    names = ", ".join(cols)
    marks = ", ".join(f"${i + 1}" for i in range(len(cols)))
    async with pg_pool.acquire() as conn:
        vid = await conn.fetchval(
            f"INSERT INTO vehicles ({names}) VALUES ({marks}) RETURNING id", *cols.values()
        )
    return vid, slug


async def _post(pg_pool, test_app, client, token, slug, **extra):
    from pitstop.api import api_phone

    if not any(getattr(r, "path", "") == "/phone/fillups" for r in test_app.routes):
        test_app.include_router(api_phone.router)
    body = {"vehicle_slug": slug, "ts": NOW.isoformat(), "gallons": 10.0, "total_price": 30.0}
    r = client.post(
        "/phone/fillups", json=body | extra, headers={"Authorization": f"Bearer {token}"}
    )
    assert r.status_code == 201, r.text
    async with pg_pool.acquire() as conn:
        return await conn.fetchrow("SELECT * FROM fillups WHERE id = $1::uuid", r.json()["id"])


async def test_missed_and_fuel_type_are_stored(
    pg_pool, cleanup_test_vehicles, test_app, client, ingest_token
) -> None:
    _, slug = await _vehicle(pg_pool)
    row = await _post(
        pg_pool, test_app, client, ingest_token, slug,
        odometer_mi=1000, is_missed=True, fuel_type=102,
    )
    assert row["is_missed"] is True
    assert row["fuel_type"] == 102


async def test_older_app_payload_still_works(
    pg_pool, cleanup_test_vehicles, test_app, client, ingest_token
) -> None:
    _, slug = await _vehicle(pg_pool)
    row = await _post(pg_pool, test_app, client, ingest_token, slug, odometer_mi=1000)
    assert row["is_missed"] is False
    assert row["fuel_type"] is None


async def test_blank_odometer_uses_the_car_reading_on_the_dash_basis(
    pg_pool, cleanup_test_vehicles, test_app, client, ingest_token
) -> None:
    vid, slug = await _vehicle(
        pg_pool,
        latest_odo_km=1000 * 1.609344 + 51.5,
        latest_odo_at=NOW - timedelta(minutes=5),
        odometer_offset_km=51.5,
    )
    async with pg_pool.acquire() as conn:
        await conn.execute(
            "INSERT INTO fillups (vehicle_id, fillup_date, odo, fuel_volume) "
            "VALUES ($1, $2, 700, 10)",
            vid, NOW - timedelta(days=7),
        )
    row = await _post(pg_pool, test_app, client, ingest_token, slug)
    assert row["odo"] == pytest.approx(1000, abs=0.1)


async def test_blank_odometer_ignores_a_reading_after_a_backdated_fill(
    pg_pool, cleanup_test_vehicles, test_app, client, ingest_token
) -> None:
    vid, slug = await _vehicle(pg_pool, latest_odo_km=2000.0, latest_odo_at=NOW)
    async with pg_pool.acquire() as conn:
        await conn.execute(
            "INSERT INTO fillups (vehicle_id, fillup_date, odo, fuel_volume) "
            "VALUES ($1, $2, 700, 10)",
            vid, NOW - timedelta(days=7),
        )
    row = await _post(
        pg_pool, test_app, client, ingest_token, slug, ts=(NOW - timedelta(days=3)).isoformat()
    )
    assert row["odo"] == 700


async def test_litres_vehicle_is_converted(
    pg_pool, cleanup_test_vehicles, test_app, client, ingest_token
) -> None:
    _, slug = await _vehicle(pg_pool, fuel_unit=0, dist_unit=0)
    row = await _post(pg_pool, test_app, client, ingest_token, slug, odometer_mi=100)
    assert row["fuel_volume"] == pytest.approx(37.854, abs=0.01)
    assert row["odo"] == pytest.approx(160.93, abs=0.01)
