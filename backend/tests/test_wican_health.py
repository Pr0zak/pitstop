"""WiCAN health collector: parsing and one full poll against a fake device."""

from __future__ import annotations

import asyncio
import json

import httpx

from pitstop.workers import wican_health as wh


def test_parse_uptime():
    assert wh.parse_uptime("1d 02:03:04") == 86_400 + 2 * 3_600 + 3 * 60 + 4
    assert wh.parse_uptime("00:10:00") == 600
    assert wh.parse_uptime(42) == 42
    assert wh.parse_uptime("soon") is None
    assert wh.parse_uptime(None) is None


def test_crash_summary_reads_newest_record_only():
    hist = {"records": [{"seq": 2, "crash": {"summary": "task_wdt on core 0"}}, {"seq": 1}]}
    assert wh.crash_summary(hist) == "task_wdt on core 0"
    assert wh.crash_summary({"records": [{"seq": 3}, {"crash": {"summary": "old"}}]}) is None
    assert wh.crash_summary({}) is None


class _Conn:
    def __init__(self, rows):
        self.rows = rows

    async def execute(self, sql, *args):
        self.rows.append((sql, args))

    async def fetch(self, sql, *args):
        return []


class _Pool:
    def __init__(self):
        self.rows: list = []

    def acquire(self):
        pool = self

        class _Ctx:
            async def __aenter__(self):
                return _Conn(pool.rows)

            async def __aexit__(self, *a):
                return False

        return _Ctx()


def _device(status: dict, history: dict):
    def handler(req: httpx.Request) -> httpx.Response:
        path = req.url.path
        if path == "/api/status":
            return httpx.Response(200, json=status)
        if path == "/api/restart/history":
            return httpx.Response(200, json=history)
        if path == "/api/faults":
            return httpx.Response(200, json={"faults": []})
        if path == "/api/restart/report":
            return httpx.Response(404, json={"error": "no crash report is stored"})
        if path == "/api/logs/ring":
            return httpx.Response(200, text="I (1) boot: hello\n")
        return httpx.Response(404)

    return httpx.MockTransport(handler)


def _kinds(pool):
    return [args[0] for sql, args in pool.rows if "INSERT INTO wican_health" in sql]


def _notes(pool):
    return [args[0] for sql, args in pool.rows if "INSERT INTO client_logs" in sql]


def test_poll_saves_status_and_changes_only():
    status = {"uptime": "0d 01:00:00", "boot_count": 7, "unexpected_resets": 1, "temp_c": 51.5,
              "memory": {"internal": {"free": 1000}}}
    history = {"boot_count": 7, "records": [{"seq": 7}]}
    pool = _Pool()
    c = wh.Collector(pool, "http://wican", transport=_device(status, history))

    assert asyncio.run(c.poll_once(1_000.0)) is True
    assert _kinds(pool) == ["status", "restart", "faults", "ring"]
    status_args = pool.rows[0][1]
    assert status_args[1:5] == (7, 1, 3600, 51.5)

    # Second poll a minute later: same documents, so only the status row.
    pool.rows.clear()
    asyncio.run(c.poll_once(1_060.0))
    assert _kinds(pool) == ["status"]
    assert _notes(pool) == []


def test_unexpected_reset_and_crash_are_noted():
    pool = _Pool()
    first = {"boot_count": 7, "unexpected_resets": 1}
    c = wh.Collector(pool, "http://wican", transport=_device(first, {"records": [{"seq": 7}]}))
    asyncio.run(c.poll_once(1_000.0))

    pool.rows.clear()
    after = {"boot_count": 8, "unexpected_resets": 2}
    hist = {"records": [{"seq": 8, "crash": {"summary": "abort in autopid"}}]}
    c._transport = _device(after, hist)
    asyncio.run(c.poll_once(1_060.0))
    assert "wican unexpected reset" in _notes(pool)
    assert "wican crashed" in _notes(pool)
    ctx = json.loads(next(args[1] for sql, args in pool.rows
                          if "client_logs" in sql and args[0] == "wican crashed"))
    assert ctx["summary"] == "abort in autopid"


def test_unreachable_device_saves_nothing():
    def down(req):
        raise httpx.ConnectError("no route")

    pool = _Pool()
    c = wh.Collector(pool, "http://wican", transport=httpx.MockTransport(down))
    assert asyncio.run(c.poll_once(1_000.0)) is False
    assert pool.rows == []


def test_nul_bytes_from_the_log_ring_are_stripped():
    # 2026-12-23: a NUL in the ring failed every insert for the evening, and
    # took the rest of that poll with it.
    pool = _Pool()
    c = wh.Collector(pool, "http://wican")
    asyncio.run(c._insert("ring", "a\x00b", text="a\x00b", data={"k": ["x\x00y"]}))
    args = pool.rows[0][1]
    assert args[6] == "ab"
    assert "\\u0000" not in args[5]
    asyncio.run(c._note("wican crash report stored", {"report": "p\x00q"}))
    assert "\\u0000" not in pool.rows[1][1][1]
