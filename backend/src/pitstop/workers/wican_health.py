"""WiCAN health collector.

The WiCAN-Pro cut out mid-drive on long trips (Nov 2026) and only a
power cycle brought it back. Firmware 6 records why a reboot happened,
keeps a crash report in NVS that survives a power cycle, latches fault
codes and reports memory, fragmentation, die temperature and a log ring.
It answers only on the home WiFi, so this worker probes it every
``POLL_SECONDS`` and saves what it finds to ``wican_health``:

* every reachable poll: ``/api/status`` (the trend),
* when it changed: ``/api/restart/history``, ``/api/faults``,
  ``/api/restart/report``,
* on a new boot or every ``RING_EVERY_S``: ``/api/logs/ring``.

A new crash report or a rise in ``unexpected_resets`` is also written to
``client_logs`` (source ``wican``, level warn) so it shows in the log
depot next to the phone's view of the same drive.

Nothing here writes to the device. ``/api/status`` and the other routes
used do not carry WiFi or MQTT credentials (unlike 4.x's /check_status).
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import re
import time
from typing import Any

import asyncpg
import httpx

log = logging.getLogger(__name__)

POLL_SECONDS = 60
RING_EVERY_S = 30 * 60
RETENTION_DAYS = 180
TIMEOUT = httpx.Timeout(10.0, connect=3.0)

_UPTIME_RE = re.compile(r"(?:(\d+)d\s*)?(\d+):(\d+):(\d+)")


def parse_uptime(value: Any) -> int | None:
    """``"1d 02:03:04"`` -> seconds. Numbers pass through."""
    if isinstance(value, (int, float)):
        return int(value)
    if not isinstance(value, str):
        return None
    m = _UPTIME_RE.search(value)
    if not m:
        return None
    days, h, mi, s = (int(g) if g else 0 for g in m.groups())
    return days * 86_400 + h * 3_600 + mi * 60 + s


def _int(value: Any) -> int | None:
    try:
        return int(value) if value is not None else None
    except (TypeError, ValueError):
        return None


def _float(value: Any) -> float | None:
    try:
        return float(value) if value is not None else None
    except (TypeError, ValueError):
        return None


def _digest(body: str) -> str:
    return hashlib.sha256(body.encode("utf-8", "replace")).hexdigest()


def _pg_text(value: str) -> str:
    """Postgres text cannot hold NUL, and the WiCAN's log ring sometimes does."""
    return value.replace("\x00", "")


def _pg_json(value: Any) -> str:
    """JSON for a jsonb column, which rejects an escaped NUL as well."""

    def clean(v: Any) -> Any:
        if isinstance(v, str):
            return _pg_text(v)
        if isinstance(v, dict):
            return {_pg_text(str(k)): clean(x) for k, x in v.items()}
        if isinstance(v, list):
            return [clean(x) for x in v]
        return v

    return json.dumps(clean(value))


def crash_summary(history: dict[str, Any]) -> str | None:
    """The newest record's crash summary, if the last boot followed a crash."""
    records = history.get("records") or []
    if not records:
        return None
    crash = records[0].get("crash") or {}
    return crash.get("summary") or crash.get("reason") or None


class Collector:
    def __init__(self, pool: asyncpg.Pool, base_url: str,
                 transport: httpx.AsyncBaseTransport | None = None) -> None:
        self._pool = pool
        self._transport = transport
        self._url = base_url.rstrip("/")
        self._last_digest: dict[str, str] = {}
        self._last_ring_at = 0.0
        self._last_boot: int | None = None
        self._last_unexpected: int | None = None
        self._reachable = False

    async def _load_state(self) -> None:
        async with self._pool.acquire() as conn:
            rows = await conn.fetch(
                "SELECT DISTINCT ON (kind) kind, digest, boot_count, unexpected_resets, "
                "extract(epoch from time) AS t FROM wican_health ORDER BY kind, time DESC"
            )
        for r in rows:
            self._last_digest[r["kind"]] = r["digest"]
            if r["kind"] == "status":
                self._last_boot = r["boot_count"]
                self._last_unexpected = r["unexpected_resets"]
            if r["kind"] == "ring":
                self._last_ring_at = float(r["t"])

    async def _insert(self, kind: str, body: str, *, data: Any = None, text: str | None = None,
                      boot: int | None = None, unexpected: int | None = None,
                      uptime: int | None = None, temp: float | None = None) -> None:
        async with self._pool.acquire() as conn:
            await conn.execute(
                "INSERT INTO wican_health (kind, boot_count, unexpected_resets, uptime_s, "
                "temp_c, data, text, digest) VALUES ($1,$2,$3,$4,$5,$6::jsonb,$7,$8)",
                kind, boot, unexpected, uptime, temp,
                _pg_json(data) if data is not None else None,
                _pg_text(text) if text is not None else None, _digest(body),
            )
        self._last_digest[kind] = _digest(body)

    async def _note(self, message: str, context: dict[str, Any]) -> None:
        async with self._pool.acquire() as conn:
            await conn.execute(
                "INSERT INTO client_logs (source, level, message, context) "
                "VALUES ('wican', 'warn', $1, $2::jsonb)",
                message, _pg_json(context),
            )

    async def _get(self, client: httpx.AsyncClient, path: str) -> httpx.Response | None:
        try:
            r = await client.get(self._url + path)
        except httpx.HTTPError as exc:
            log.debug("wican %s: %s", path, exc)
            return None
        return r

    async def poll_once(self, now: float) -> bool:
        """One probe. Returns True when the device answered."""
        async with httpx.AsyncClient(timeout=TIMEOUT, transport=self._transport) as client:
            r = await self._get(client, "/api/status")
            if r is None or r.status_code != 200:
                if self._reachable:
                    log.info("wican health: device went away")
                self._reachable = False
                return False
            try:
                status = r.json()
            except ValueError:
                log.warning("wican health: /api/status is not JSON")
                return False
            if not self._reachable:
                log.info("wican health: device reachable")
            self._reachable = True

            boot = _int(status.get("boot_count"))
            unexpected = _int(status.get("unexpected_resets"))
            uptime = parse_uptime(status.get("uptime"))
            temp = _float(status.get("temp_c"))
            await self._insert(
                "status", r.text, data=status, boot=boot, unexpected=unexpected,
                uptime=uptime, temp=temp,
            )

            new_boot = boot is not None and boot != self._last_boot
            if (
                unexpected is not None
                and self._last_unexpected is not None
                and unexpected > self._last_unexpected
            ):
                await self._note(
                    "wican unexpected reset",
                    {"unexpected_resets": unexpected, "was": self._last_unexpected,
                     "boot_count": boot, "uptime_s": uptime},
                )

            for kind, path in (("restart", "/api/restart/history"), ("faults", "/api/faults")):
                rr = await self._get(client, path)
                if rr is None or rr.status_code != 200:
                    continue
                if _digest(rr.text) == self._last_digest.get(kind):
                    continue
                try:
                    doc = rr.json()
                except ValueError:
                    doc = None
                await self._insert(kind, rr.text, data=doc, text=None if doc else rr.text,
                                   boot=boot, unexpected=unexpected, uptime=uptime)
                if kind == "restart" and isinstance(doc, dict):
                    summary = crash_summary(doc)
                    if summary:
                        await self._note("wican crashed", {"summary": summary, "boot_count": boot})
                if kind == "faults" and isinstance(doc, dict) and doc.get("faults"):
                    await self._note("wican faults latched", {"faults": doc["faults"]})

            rr = await self._get(client, "/api/restart/report")
            if (
                rr is not None
                and rr.status_code == 200
                and rr.text.strip()
                and _digest(rr.text) != self._last_digest.get("report")
            ):
                await self._insert("report", rr.text, text=rr.text, boot=boot,
                                   unexpected=unexpected, uptime=uptime)
                await self._note("wican crash report stored",
                                 {"report": rr.text[:1024], "boot_count": boot})

            if new_boot or now - self._last_ring_at >= RING_EVERY_S:
                rr = await self._get(client, "/api/logs/ring")
                if rr is not None and rr.status_code == 200 and rr.text.strip():
                    if _digest(rr.text) != self._last_digest.get("ring"):
                        await self._insert("ring", rr.text, text=rr.text, boot=boot,
                                           unexpected=unexpected, uptime=uptime)
                    self._last_ring_at = now

            self._last_boot = boot
            if unexpected is not None:
                self._last_unexpected = unexpected
            return True

    async def prune(self) -> None:
        async with self._pool.acquire() as conn:
            await conn.execute(
                f"DELETE FROM wican_health WHERE time < now() - interval '{RETENTION_DAYS} days'"
            )


async def run(pool: asyncpg.Pool, base_url: str) -> None:
    if not base_url.strip():
        log.info("wican health: WICAN_URL not set; collector off")
        return
    collector = Collector(pool, base_url)
    try:
        await collector._load_state()
    except asyncpg.PostgresError as exc:
        log.warning("wican health: table not ready (%s); collector off", exc)
        return
    polls = 0
    while True:
        try:
            await collector.poll_once(time.time())
            polls += 1
            if polls % 1440 == 0:
                await collector.prune()
        except asyncio.CancelledError:
            raise
        except Exception:  # noqa: BLE001 — never let one bad poll kill the worker
            log.exception("wican health poll failed")
        await asyncio.sleep(POLL_SECONDS)
