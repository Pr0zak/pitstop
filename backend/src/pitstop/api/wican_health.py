"""Read side of the WiCAN health collector (workers/wican_health.py)."""

from __future__ import annotations

import json
from typing import Any

import asyncpg
from fastapi import APIRouter, Depends, Query

from ..auth import require_query_token
from ..db.deps import get_pool

router = APIRouter(prefix="/wican", tags=["wican"])


def _row(r: asyncpg.Record, with_text: bool) -> dict[str, Any]:
    out: dict[str, Any] = {
        "time": r["time"].isoformat(),
        "kind": r["kind"],
        "boot_count": r["boot_count"],
        "unexpected_resets": r["unexpected_resets"],
        "uptime_s": r["uptime_s"],
        "temp_c": r["temp_c"],
        "data": json.loads(r["data"]) if r["data"] else None,
    }
    if with_text:
        out["text"] = r["text"]
    return out


@router.get("/health", dependencies=[Depends(require_query_token)])
async def wican_health(
    hours: int = Query(72, ge=1, le=24 * 180),
    with_text: bool = False,
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Latest document of each kind, plus the status trend for ``hours``.

    The trend carries the numbers only (no raw document) to stay small;
    ``with_text`` adds the crash report and log ring to ``latest``.
    """
    async with pool.acquire() as conn:
        latest = await conn.fetch(
            "SELECT DISTINCT ON (kind) * FROM wican_health ORDER BY kind, time DESC"
        )
        trend = await conn.fetch(
            "SELECT time, boot_count, unexpected_resets, uptime_s, temp_c, "
            "data->'memory' AS memory FROM wican_health "
            "WHERE kind = 'status' AND time > now() - make_interval(hours => $1) "
            "ORDER BY time",
            hours,
        )
    return {
        "latest": {r["kind"]: _row(r, with_text) for r in latest},
        "trend": [
            {
                "time": r["time"].isoformat(),
                "boot_count": r["boot_count"],
                "unexpected_resets": r["unexpected_resets"],
                "uptime_s": r["uptime_s"],
                "temp_c": r["temp_c"],
                "memory": json.loads(r["memory"]) if r["memory"] else None,
            }
            for r in trend
        ],
    }
