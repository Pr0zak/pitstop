"""MQTT ingest worker.

Subscribes to ``wican/+/+`` and ``bridge/+/+``, resolves the vehicle slug to
its UUID, parses the payload (numeric → float; hex → formula via the
vehicle's PID profile; otherwise raw text), batches inserts into the
``pid_readings`` hypertable, and best-effort updates ``vehicle_state`` with
the latest value.

Each parsed event is also published to the in-process :mod:`EventBus` so the
trip detector worker can react to it.
"""

from __future__ import annotations

import ast
import asyncio
import contextlib
import json
import logging
import operator
import time
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any
from uuid import UUID

import aiomqtt
import asyncpg

from ..config import Settings
from ..config import settings as default_settings
from ..tires import TpmsWakeGate
from .bus import EventBus, TelemetryEvent
from .bus import bus as default_bus
from .wican_aliases import normalise
from .wican_layout import CUSTOM_METRICS, WicanLayoutGuard

log = logging.getLogger(__name__)


# ---------------------------------------------------------------------------
# Topic parsing
# ---------------------------------------------------------------------------


VALID_SOURCES = {"wican", "bridge"}

# Physical-plausibility bounds for metrics the WiCAN AutoPID decoder is known
# to emit garbage for. Values outside these are decode artifacts — a poisoned
# CAN odometer frame (10,496,563 km), the -37 C coolant byte-0x03 value, the
# -97.66% fuel-trim byte-0x03 sentinel — that pollute trip averages and the
# pid_daily/hourly continuous aggregates (which can't be re-filtered after
# materialization). Bounds are conservative so genuine extremes survive
# (real fuel trims stay within ±40%, operating coolant within [-20,150]).
_METRIC_BOUNDS: dict[str, tuple[float, float]] = {
    "odometer": (1.0, 1_000_000.0),
    "coolant_temp": (-20.0, 215.0),
    "intake_air_temp": (-40.0, 150.0),
}
_TRIM_METRICS = frozenset({
    "stft_b1", "stft_b2", "ltft_b1", "ltft_b2",
    "stft_sec_b1", "stft_sec_b2", "ltft_sec_b1", "ltft_sec_b2",
})


def _implausible(metric: str, value_num: float | None) -> bool:
    """True when a numeric reading is outside physical plausibility for a
    known-garbage-prone metric (see _METRIC_BOUNDS). Unlisted metrics always
    pass — this is a targeted decoder-artifact filter, not a general clamp."""
    if value_num is None:
        return False
    bounds = _METRIC_BOUNDS.get(metric)
    if bounds is not None and not (bounds[0] <= value_num <= bounds[1]):
        return True
    if metric in _TRIM_METRICS and abs(value_num) > 60.0:
        return True
    return False

# Active loopback liveness probe. Instead of tearing down a healthy
# connection whenever the broker is merely silent (a parked car publishes
# nothing — the old 90 s passive watchdog reconnected every ~95 s forever,
# MQTT-2), we publish a tiny heartbeat to a dedicated topic we're also
# subscribed to and only declare a stall when the loopback fails to return
# within ~2 probe intervals. A truly hung broker (subscription silently
# dropped) still trips this; legitimate silence does not.
PROBE_TOPIC = "pitstop/_probe"
PROBE_INTERVAL_S = 30.0
# Allow ~2 missed probes before declaring the broker hung.
PROBE_STALL_TIMEOUT_S = PROBE_INTERVAL_S * 2 + 15.0


@dataclass(frozen=True, slots=True)
class ParsedTopic:
    source: str  # "wican" | "bridge"
    vehicle_slug: str
    metric: str


def parse_topic(topic: str) -> ParsedTopic | None:
    """Parse a 3-part ``<source>/<slug>/<metric>`` or a 4-part WiCAN
    structured topic like ``wican/<id>/can/status`` or
    ``wican/<id>/battery/voltage``. The 4-part forms get joined into
    the metric (``can/status``) so existing dispatch code can match
    them by exact name.
    """
    if not topic:
        return None
    parts = topic.split("/")
    if len(parts) == 3:
        source, slug, metric = parts
    elif len(parts) == 4 and parts[0] == "wican":
        source = parts[0]
        slug = parts[1]
        metric = "/".join(parts[2:])
    else:
        return None
    if source not in VALID_SOURCES:
        return None
    if not slug or not metric:
        return None
    return ParsedTopic(source=source, vehicle_slug=slug, metric=metric)


# ---------------------------------------------------------------------------
# Hex payload + WiCAN expression evaluator
# ---------------------------------------------------------------------------


_HEX_CHARS = set("0123456789abcdefABCDEF")


def is_hex_payload(payload: str) -> bool:
    """True for an even-length, len>2 hex blob (multi-byte response)."""
    if len(payload) <= 2:
        return False
    if len(payload) % 2:
        return False
    return all(c in _HEX_CHARS for c in payload)


# Allowed AST nodes for the WiCAN expression language. Profiles use formulas
# like ``((A*256)+B)/4`` and ``(A*100)/255`` over per-byte names. We never
# eval untrusted Python — only this restricted grammar.
_BIN_OPS: dict[type[ast.AST], Any] = {
    ast.Add: operator.add,
    ast.Sub: operator.sub,
    ast.Mult: operator.mul,
    ast.Div: operator.truediv,
    ast.FloorDiv: operator.floordiv,
    ast.Mod: operator.mod,
    ast.Pow: operator.pow,
    ast.LShift: operator.lshift,
    ast.RShift: operator.rshift,
    ast.BitOr: operator.or_,
    ast.BitXor: operator.xor,
    ast.BitAnd: operator.and_,
}
_UNARY_OPS: dict[type[ast.AST], Any] = {
    ast.UAdd: operator.pos,
    ast.USub: operator.neg,
    ast.Invert: operator.invert,
}


def _eval_expr(node: ast.AST, env: dict[str, int]) -> float:
    if isinstance(node, ast.Expression):
        return _eval_expr(node.body, env)
    if isinstance(node, ast.Constant):
        if isinstance(node.value, (int, float)):
            return float(node.value)
        raise ValueError(f"unsupported constant: {node.value!r}")
    if isinstance(node, ast.Name):
        if node.id not in env:
            raise ValueError(f"unknown name {node.id!r}")
        return float(env[node.id])
    if isinstance(node, ast.BinOp):
        op_fn = _BIN_OPS.get(type(node.op))
        if op_fn is None:
            raise ValueError(f"unsupported binop {type(node.op).__name__}")
        return op_fn(_eval_expr(node.left, env), _eval_expr(node.right, env))
    if isinstance(node, ast.UnaryOp):
        op_fn = _UNARY_OPS.get(type(node.op))
        if op_fn is None:
            raise ValueError(f"unsupported unaryop {type(node.op).__name__}")
        return op_fn(_eval_expr(node.operand, env))
    raise ValueError(f"unsupported node {type(node).__name__}")


def _byte_env(payload_hex: str) -> dict[str, int]:
    """Map ``A``..``Z``, ``AA``..``ZZ`` to byte values from the hex payload.

    WiCAN convention: A is the first byte, B the second, etc. Some custom
    PIDs use AA which means "two bytes A and A interpreted as a 16-bit int."
    Honda's ATF formula uses ``AA`` (the docs read it as a single 16-bit
    word starting at A). We expose both: per-byte single-letter names AND
    the two-letter form ``AA`` = (A<<8)|B, ``BB`` = (B<<8)|C, etc.
    """
    raw = bytes.fromhex(payload_hex)
    env: dict[str, int] = {}
    for i, b in enumerate(raw):
        if i < 26:
            env[chr(ord("A") + i)] = b
    # Two-letter forms = consecutive 16-bit big-endian word starting at index i.
    for i in range(len(raw) - 1):
        if i < 26:
            name = chr(ord("A") + i) * 2
            env[name] = (raw[i] << 8) | raw[i + 1]
    return env


def evaluate_expression(expression: str, payload_hex: str) -> float:
    """Apply a WiCAN profile expression to a hex byte payload."""
    tree = ast.parse(expression, mode="eval")
    env = _byte_env(payload_hex)
    return _eval_expr(tree, env)


# ---------------------------------------------------------------------------
# Vehicle slug → UUID + profile cache
# ---------------------------------------------------------------------------


@dataclass
class _CacheEntry:
    vehicle_id: UUID
    profile_pids: dict[str, dict]  # metric name -> pid def
    expires_at: float


class VehicleCache:
    """Slug → (vehicle_id, profile-by-metric) with TTL."""

    def __init__(self, ttl_s: int = 300) -> None:
        self._ttl = ttl_s
        self._cache: dict[str, _CacheEntry] = {}
        self._misses: set[str] = set()  # remember slugs we've already warned for
        self._lock = asyncio.Lock()

    async def get(
        self, pool: asyncpg.Pool, slug: str
    ) -> tuple[UUID, dict[str, dict]] | None:
        now = time.monotonic()
        entry = self._cache.get(slug)
        if entry and entry.expires_at > now:
            return entry.vehicle_id, entry.profile_pids
        async with self._lock:
            # double-check after acquiring lock
            entry = self._cache.get(slug)
            if entry and entry.expires_at > now:
                return entry.vehicle_id, entry.profile_pids
            # First try the direct slug match (covers the common case where
            # the WiCAN MQTT prefix was set to a real vehicle slug like
            # "pilot19" at config time).
            row = await pool.fetchrow(
                """
                SELECT v.id, p.profile
                  FROM vehicles v
                  LEFT JOIN pid_profiles p ON p.id = v.pid_profile_id
                 WHERE v.slug = $1
                """,
                slug,
            )
            if row is None:
                # Fall back to device_vehicle_map — handles the WiCAN-using-
                # MAC-as-topic case ("wican/94a9901b16d1/...") so the user
                # doesn't have to reconfigure the device.
                row = await pool.fetchrow(
                    """
                    SELECT v.id, p.profile
                      FROM device_vehicle_map d
                      JOIN vehicles v ON v.id = d.vehicle_id
                      LEFT JOIN pid_profiles p ON p.id = v.pid_profile_id
                     WHERE d.device_id = $1
                    """,
                    slug,
                )
                if row is not None:
                    # Touch last_seen_at on the mapping so the admin UI
                    # can sort active devices first. Fire-and-forget so
                    # ingest doesn't block on the write.
                    await pool.execute(
                        "UPDATE device_vehicle_map SET last_seen_at = now() "
                        "WHERE device_id = $1",
                        slug,
                    )
            if row is None:
                if slug not in self._misses:
                    log.warning(
                        "dropping message for unknown device/slug %r — "
                        "map it via POST /admin/devices/%s/map "
                        "or set the device's MQTT topic to a vehicle slug",
                        slug, slug,
                    )
                    self._misses.add(slug)
                return None
            profile_pids: dict[str, dict] = {}
            profile_json = row["profile"]
            if profile_json:
                pids = profile_json.get("pids") or []
                for pid in pids:
                    name = pid.get("name")
                    if name:
                        profile_pids[name] = pid
            self._cache[slug] = _CacheEntry(
                vehicle_id=row["id"],
                profile_pids=profile_pids,
                expires_at=now + self._ttl,
            )
            self._misses.discard(slug)
            return row["id"], profile_pids

    def invalidate(self, slug: str | None = None) -> None:
        if slug is None:
            self._cache.clear()
            self._misses.clear()
        else:
            self._cache.pop(slug, None)
            self._misses.discard(slug)


# ---------------------------------------------------------------------------
# Reading shape passed to the batch inserter
# ---------------------------------------------------------------------------


@dataclass(slots=True)
class _PendingReading:
    vehicle_id: UUID
    time: datetime
    metric: str
    value_num: float | None
    value_text: str | None
    source: str


# ---------------------------------------------------------------------------
# MqttIngest
# ---------------------------------------------------------------------------


class MqttIngest:
    """aiomqtt-driven ingest pipeline."""

    def __init__(
        self,
        *,
        pool: asyncpg.Pool,
        bus_: EventBus | None = None,
        config: Settings | None = None,
    ) -> None:
        self._pool = pool
        self._bus = bus_ or default_bus
        self._cfg = config or default_settings
        self._cache = VehicleCache(ttl_s=self._cfg.vehicle_cache_ttl_s)
        self._batch: list[_PendingReading] = []
        self._batch_lock = asyncio.Lock()
        self._stop = asyncio.Event()
        self._unparsed_warns: set[tuple[UUID, str]] = set()
        # Last WiCAN AutoPID snapshot per vehicle, minus its timestamp; see
        # _is_frozen_wican_snapshot.
        self._last_wican_snapshot: dict[UUID, str] = {}
        # WiCAN TPMS values stay out until the sensors wake; see tires.TpmsWakeGate.
        self._tpms_gate = TpmsWakeGate()
        # WiCAN custom rows that read the wrong bytes; see wican_layout.
        self._layout_guard = WicanLayoutGuard()
        # wican_lwt debounce state: per vehicle, last RECORDED (state, time).
        # WiCAN's LWT message conflates broker-connection state with
        # engine state. On flaky cellular, the broker can fire LWT
        # off-on flaps every 30-90 s without the engine ever changing.
        # We suppress: (a) duplicate same-state events (broker
        # re-delivering retained), (b) state transitions where the
        # previous recorded transition was < 30 s ago (likely flap).
        # See LWT-1 in pitstop/TODO.md.
        self._last_lwt: dict[UUID, tuple[str, datetime]] = {}
        # HEALTH-1: monotonic-clock timestamp of the last MQTT message we
        # actually received from the broker (any topic, including our own
        # loopback probe). Distinct from "last NEW row written to
        # pid_readings" — exposed via /health/ingest so the dashboard can
        # tell "broker link alive" apart from "fresh telemetry flowing".
        self._last_received_at: datetime | None = None
        # Last time the loopback probe round-tripped back to us. Drives the
        # active stall detection in run().
        self._last_probe_at: float = time.monotonic()

    # -- public liveness accessor (HEALTH-1) ----------------------------

    @property
    def last_received_at(self) -> datetime | None:
        """Wall-clock time of the most recent MQTT receipt (any topic)."""
        return self._last_received_at

    # -- helpers ---------------------------------------------------------

    def _parse_payload(
        self,
        metric: str,
        payload: str,
        profile_pids: dict[str, dict],
        vehicle_id: UUID,
    ) -> tuple[float | None, str | None]:
        s = payload.strip()
        if not s:
            return None, None
        # Numeric first.
        try:
            return float(s), None
        except ValueError:
            pass
        # Hex with profile lookup.
        if is_hex_payload(s):
            pid_def = profile_pids.get(metric)
            expression = pid_def.get("expression") if pid_def else None
            if expression:
                try:
                    return float(evaluate_expression(expression, s)), None
                except (ValueError, ZeroDivisionError, SyntaxError) as exc:
                    log.warning(
                        "expression eval failed vehicle=%s metric=%s expr=%r err=%s",
                        vehicle_id,
                        metric,
                        expression,
                        exc,
                    )
                    return None, s
            # No formula known — store hex as text, warn once.
            key = (vehicle_id, metric)
            if key not in self._unparsed_warns:
                log.warning(
                    "no profile formula for hex payload vehicle=%s metric=%s",
                    vehicle_id,
                    metric,
                )
                self._unparsed_warns.add(key)
            return None, s
        # Otherwise plain text.
        return None, s

    @staticmethod
    def _parse_v2_scalar(payload: str, default_when: datetime) -> tuple[float, datetime] | None:
        """Recognise the bridge payload v2 shape: ``{"v": <number>, "t": <ms>}``.

        Phone bridge wraps every per-metric value in this envelope so the
        original capture timestamp survives an offline-buffer drain. ``t``
        is unix milliseconds (System.currentTimeMillis on the phone).

        Returns ``None`` if the payload isn't this shape (caller falls back
        to the legacy scalar/AutoPID paths). Returns ``(value, when)`` on
        match — when ``t`` is missing we use ``default_when`` so partial v2
        payloads (e.g. live-stream paths that haven't been migrated yet)
        still work.
        """
        s = payload.strip()
        if not (s.startswith("{") and s.endswith("}")):
            return None
        try:
            obj = json.loads(s)
        except json.JSONDecodeError:
            return None
        if not isinstance(obj, dict):
            return None
        # v2 has at most {"v","t"}. WiCAN's AutoPID payloads have many keys.
        if "v" not in obj:
            return None
        if not set(obj.keys()).issubset({"v", "t"}):
            return None
        v = obj["v"]
        if not isinstance(v, (int, float, bool)):
            return None
        when = default_when
        t_ms = obj.get("t")
        if isinstance(t_ms, (int, float)):
            try:
                when = datetime.fromtimestamp(float(t_ms) / 1000.0, tz=UTC)
            except (OverflowError, OSError, ValueError):
                pass  # fall back to default_when
        return float(v), when

    def _is_frozen_wican_snapshot(self, vehicle_id: UUID, payload: str) -> bool:
        """True when a WiCAN snapshot repeats the previous one exactly.

        Firmware 6's MQTT destination republishes the last AutoPID values
        every period whether or not anything was polled: after key-off, and
        while AutoPID is paused for a BLE client (2026-10-21). Live polling
        always moves RPM / trims / sensor voltages, so a snapshot identical
        to the previous one (ignoring its ``timestamp``) is a replay, and
        storing it would put frozen values on fresh timestamps.
        Timestamp-only heartbeats carry no readings and pass through.
        """
        try:
            data = json.loads(payload)
        except ValueError:
            return False
        if not isinstance(data, dict):
            return False
        data.pop("timestamp", None)
        if len(data) < 2:
            return False
        key = json.dumps(data, sort_keys=True)
        frozen = self._last_wican_snapshot.get(vehicle_id) == key
        self._last_wican_snapshot[vehicle_id] = key
        return frozen

    def _fanout_json_payload(
        self,
        payload: str,
        profile_pids: dict[str, dict] | None,
        vehicle_id: UUID,
        source: str,
        when: datetime,
    ) -> list[_PendingReading] | None:
        """Recognise a WiCAN AutoPID consolidated-JSON payload and fan it out.

        WiCAN publishes one JSON object per polling cycle to a single topic,
        with per-PID name→value pairs at the top level (e.g.
        ``{"engine_rpm": 1600, "vehicle_speed": 42}``). For pitstop's table
        we want one reading per (vehicle, metric, time), so we expand the
        object here into a list of _PendingReading rows that share the
        same timestamp.

        Returns ``None`` when the payload isn't a JSON object — caller falls
        back to the scalar path. Returns ``[]`` when the payload is a JSON
        object but every key is unparseable, so we silently drop and don't
        re-treat the whole string as a scalar.
        """
        s = payload.strip()
        if not (s.startswith("{") and s.endswith("}")):
            return None
        try:
            obj = json.loads(s)
        except json.JSONDecodeError:
            return None
        if not isinstance(obj, dict):
            return None
        # Bridge v2 envelope ({"v":..,"t":..}) is handled by _parse_v2_scalar.
        # If we see a v2 shape here, decline and let the caller route it.
        if "v" in obj and set(obj.keys()).issubset({"v", "t"}):
            return None
        out: list[_PendingReading] = []
        for k, v in obj.items():
            if not isinstance(k, str):
                continue
            metric = k.strip()
            if not metric:
                continue
            # Translate WiCAN auto-names ("0C-EngineRPM") to pitstop canonical
            # names ("engine_rpm") so the frontend gauges + analytics work
            # without renaming every PID in the WiCAN UI.
            canonical = normalise(metric)
            if canonical is None:
                continue  # explicitly-dropped key (e.g. WiCAN's synthetic timestamp)
            metric = canonical
            value_num: float | None = None
            value_text: str | None = None
            if isinstance(v, bool):
                value_num = float(v)
            elif isinstance(v, (int, float)):
                value_num = float(v)
            elif v is None:
                continue  # drop nulls; nothing to record
            elif isinstance(v, str):
                # If the value is itself a hex/string blob, run it through
                # the same per-metric path so profile formulas still apply.
                vn, vt = self._parse_payload(metric, v, profile_pids, vehicle_id)
                value_num, value_text = vn, vt
            else:
                value_text = json.dumps(v)
            if value_num is None and value_text is None:
                continue
            # Drop WiCAN decoder-garbage before it lands: a poisoned CAN
            # odometer frame (observed 10,496,563 km), the -37 C coolant
            # byte-0x03 artifact, or the -97.66% fuel-trim sentinel would
            # otherwise pollute trip averages + the pid_daily/hourly
            # continuous aggregates (which can't re-filter after the fact).
            if _implausible(metric, value_num):
                log.debug(
                    "ingest: dropping implausible %s=%s (source=%s)",
                    metric, value_num, source,
                )
                continue
            out.append(
                _PendingReading(
                    vehicle_id=vehicle_id,
                    time=when,
                    metric=metric,
                    value_num=value_num,
                    value_text=value_text,
                    source=source,
                )
            )
        return out

    async def _handle_message(self, msg: aiomqtt.Message) -> None:
        topic = str(msg.topic)
        # Any receipt — including our own loopback probe — proves the broker
        # link is alive (HEALTH-1 + active-probe liveness, MQTT-2).
        self._last_received_at = datetime.now(tz=UTC)
        if topic == PROBE_TOPIC:
            self._last_probe_at = time.monotonic()
            return
        parsed = parse_topic(topic)
        if parsed is None:
            log.debug("rejecting bad topic %r", topic)
            return
        # Retained WiCAN PID-data redelivery pollutes pid_readings: every
        # backend reconnect, mosquitto re-delivers the last retained
        # `wican/<id>/pid` snapshot. The AutoPID payload carries no
        # capture timestamp, so the consolidated-JSON fan-out wrote each
        # redelivery as a fresh sample at now(). Over a day of 90s
        # watchdog cycles that injects fake idle-MAF samples into the time
        # series and corrupted trip-end fuel integration (27 L on a 69 km
        # drive observed 2026-05-24). LWT (`status` / `can/status`) is
        # handled below as authoritative state and intentionally honors
        # retain so engine-state survives backend restarts.
        #
        # This applies to ALL sources, not just wican: a retained legacy
        # bridge scalar would otherwise re-insert at now() on every
        # reconnect and re-create the same HEALTH lie. The only retained
        # messages we keep are the authoritative status/LWT topics.
        if msg.retain and parsed.metric not in ("status", "can/status"):
            log.debug("skipping retained msg on %r", topic)
            return
        try:
            payload = msg.payload.decode("utf-8") if msg.payload else ""
        except UnicodeDecodeError:
            log.warning("non-utf8 payload on topic %r; dropping", topic)
            return
        resolved = await self._cache.get(self._pool, parsed.vehicle_slug)
        if resolved is None:
            return
        vehicle_id, profile_pids = resolved
        now = datetime.now(tz=UTC)

        # Bridge v2 dedicated topics — these don't land in pid_readings;
        # they have their own tables so /trips can render maps and trip
        # boundaries cleanly.
        if parsed.source == "bridge" and parsed.metric == "location":
            await self._handle_location(payload, vehicle_id, now)
            return
        if parsed.source == "bridge" and parsed.metric == "engine_state":
            await self._handle_engine_state(payload, vehicle_id, now)
            return
        if parsed.source == "bridge" and parsed.metric == "phone_health":
            await self._handle_phone_health(payload, vehicle_id, now)
            return

        # WiCAN authoritative engine state, two flavours depending on
        # firmware config:
        #   wican/<id>/status        — device-level LWT (sleep timeout)
        #   wican/<id>/can/status    — CAN-bus presence (immediate)
        # Both carry {"status":"online"|"offline"}. The bus deduplication
        # in trip_detector means receiving both for the same transition
        # is harmless. The trip detector treats them as authoritative
        # engine on/off boundary signals via the synthetic `_engine_state`
        # metric on the in-process bus.
        if parsed.source == "wican" and parsed.metric in ("status", "can/status"):
            await self._handle_wican_status(payload, vehicle_id, now)
            return

        # Firmware 6 rules publish to wican/<id>/events: {"event": ..., ...}
        # (bump, motion, battery thresholds, the low-tire rule). They are
        # notices, not telemetry: log them to the depot instead of fanning
        # their keys out into pid_readings.
        if parsed.source == "wican" and parsed.metric == "events":
            log.info("wican event: %s", payload[:300])
            return

        if parsed.source == "wican" and self._is_frozen_wican_snapshot(vehicle_id, payload):
            return

        # Bridge v2 envelope: {"v": <num>, "t": <unix_ms>}. Honors the
        # original capture time so an offline-buffer drain doesn't collapse
        # an hour of driving into a 3-minute ingest window.
        v2 = self._parse_v2_scalar(payload, now)
        if v2 is not None:
            value_num, when = v2
            readings = [
                _PendingReading(
                    vehicle_id=vehicle_id,
                    time=when,
                    metric=parsed.metric,
                    value_num=value_num,
                    value_text=None,
                    source=parsed.source,
                )
            ]
        else:
            # Legacy AutoPID consolidated-JSON path (WiCAN) or scalar
            # payload (bridge/<slug>/<metric> bare value, pre-v2 phone
            # builds).
            readings = self._fanout_json_payload(
                payload, profile_pids, vehicle_id, parsed.source, now
            )
            if readings is None:
                value_num, value_text = self._parse_payload(
                    parsed.metric, payload, profile_pids, vehicle_id
                )
                if value_num is None and value_text is None:
                    return  # blank payload
                readings = [
                    _PendingReading(
                        vehicle_id=vehicle_id,
                        time=now,
                        metric=parsed.metric,
                        value_num=value_num,
                        value_text=value_text,
                        source=parsed.source,
                    )
                ]
        if parsed.source == "wican":
            if self._layout_guard.shifted(
                vehicle_id, {r.metric: r.value_num for r in readings}
            ):
                readings = [r for r in readings if r.metric not in CUSTOM_METRICS]
            # Pressures before temps: a corner's temp follows its pressure.
            readings.sort(key=lambda r: not r.metric.startswith("tire_pressure_"))
            readings = [
                r for r in readings
                if self._tpms_gate.admit(r.vehicle_id, r.metric, r.value_num, r.time)
            ]
        if not readings:
            return

        async with self._batch_lock:
            self._batch.extend(readings)
            full = len(self._batch) >= self._cfg.ingest_batch_max_rows
        if full:
            await self._flush()
        for reading in readings:
            await self._bus.publish(
                TelemetryEvent(
                    vehicle_id=reading.vehicle_id,
                    time=reading.time,
                    metric=reading.metric,
                    value_num=reading.value_num,
                    value_text=reading.value_text,
                    source=reading.source,
                )
            )

    async def _handle_location(
        self, payload: str, vehicle_id: UUID, default_when: datetime
    ) -> None:
        """Parse {"t","lat","lon","alt","speed","heading","acc"} and insert
        into gps_points. Required keys: lat, lon. All other fields optional.
        """
        s = payload.strip()
        if not (s.startswith("{") and s.endswith("}")):
            return
        try:
            obj = json.loads(s)
        except json.JSONDecodeError:
            return
        if not isinstance(obj, dict):
            return
        try:
            lat = float(obj["lat"])
            lon = float(obj["lon"])
        except (KeyError, TypeError, ValueError):
            return
        when = default_when
        t_ms = obj.get("t")
        if isinstance(t_ms, (int, float)):
            try:
                when = datetime.fromtimestamp(float(t_ms) / 1000.0, tz=UTC)
            except (OverflowError, OSError, ValueError):
                pass

        def _opt_float(key: str) -> float | None:
            v = obj.get(key)
            if isinstance(v, (int, float)):
                return float(v)
            return None

        try:
            async with self._pool.acquire() as conn:
                await conn.execute(
                    """
                    INSERT INTO gps_points
                        (time, vehicle_id, lat, lon, alt_m,
                         speed_mps, heading_deg, accuracy_m, source)
                    VALUES ($1, $2, $3, $4, $5, $6, $7, $8, 'bridge')
                    """,
                    when,
                    vehicle_id,
                    lat,
                    lon,
                    _opt_float("alt"),
                    _opt_float("speed"),
                    _opt_float("heading"),
                    _opt_float("acc"),
                )
        except (asyncpg.PostgresError, OSError) as exc:
            log.warning("gps_points insert failed: %s", exc)

    async def _handle_engine_state(
        self, payload: str, vehicle_id: UUID, default_when: datetime
    ) -> None:
        """Parse {"t","state":"on"|"off"} from the phone bridge."""
        s = payload.strip()
        if not (s.startswith("{") and s.endswith("}")):
            return
        try:
            obj = json.loads(s)
        except json.JSONDecodeError:
            return
        if not isinstance(obj, dict):
            return
        state = obj.get("state")
        if state not in ("on", "off"):
            return
        when = default_when
        t_ms = obj.get("t")
        if isinstance(t_ms, (int, float)):
            try:
                when = datetime.fromtimestamp(float(t_ms) / 1000.0, tz=UTC)
            except (OverflowError, OSError, ValueError):
                pass
        await self._record_engine_state(vehicle_id, when, state, "bridge")

    async def _handle_phone_health(
        self, payload: str, vehicle_id: UUID, default_when: datetime
    ) -> None:
        """Record a phone-telemetry heartbeat (BLE-3).

        Contract — the Android app publishes to ``bridge/<slug>/phone_health``:

            {
              "t": <unix_ms>,
              "obd_age_s": <int>,        # secs since last OBD frame
              "ble_phase": "connected",  # BLE link phase
              "gps_age_s": <int>,        # secs since last GPS fix
              "queue_drives": <int>,     # pending un-synced drives
              "offline_buffer_bytes": <int>,
              "app_version": "<str>"
            }

        Best-effort, non-fatal: a malformed payload or a DB hiccup is
        swallowed so it can never block telemetry ingest. We record the
        heartbeat as a structured ``client_logs`` row (source='phone',
        message='phone_health'); when ``obd_age_s`` is high while the
        engine is on the row is escalated to level='warn' so a stuck BLE
        link surfaces in the logs depot.
        """
        s = payload.strip()
        if not (s.startswith("{") and s.endswith("}")):
            return
        try:
            obj = json.loads(s)
        except json.JSONDecodeError:
            return
        if not isinstance(obj, dict):
            return

        when = default_when
        t_ms = obj.get("t")
        if isinstance(t_ms, (int, float)):
            try:
                when = datetime.fromtimestamp(float(t_ms) / 1000.0, tz=UTC)
            except (OverflowError, OSError, ValueError):
                pass

        def _opt_int(key: str) -> int | None:
            v = obj.get(key)
            if isinstance(v, bool):
                return None
            if isinstance(v, (int, float)):
                return int(v)
            return None

        obd_age_s = _opt_int("obd_age_s")

        # Escalate to a warning when OBD has gone quiet while the engine is
        # believed to be on — that's the "BLE link wedged mid-drive" case.
        level = "info"
        if obd_age_s is not None and obd_age_s >= 60:
            try:
                engine_on = await self._is_engine_on(vehicle_id)
            except (asyncpg.PostgresError, OSError):
                engine_on = False
            if engine_on:
                level = "warn"

        context = {
            "obd_age_s": obd_age_s,
            "ble_phase": obj.get("ble_phase"),
            "gps_age_s": _opt_int("gps_age_s"),
            "queue_drives": _opt_int("queue_drives"),
            "offline_buffer_bytes": _opt_int("offline_buffer_bytes"),
            "app_version": obj.get("app_version"),
        }
        try:
            async with self._pool.acquire() as conn:
                await conn.execute(
                    """
                    INSERT INTO client_logs
                        (source, level, message, vehicle_id, device_id,
                         context, client_ts)
                    VALUES ('phone', $1, 'phone_health', $2, NULL,
                            $3::jsonb, $4)
                    """,
                    level,
                    vehicle_id,
                    json.dumps(context),
                    when,
                )
        except (asyncpg.PostgresError, OSError) as exc:
            log.debug("phone_health insert failed vehicle=%s: %s", vehicle_id, exc)

    async def _is_engine_on(self, vehicle_id: UUID) -> bool:
        """True if the most recent engine_event for this vehicle is 'on'."""
        async with self._pool.acquire() as conn:
            state = await conn.fetchval(
                """
                SELECT state FROM engine_events
                 WHERE vehicle_id = $1
                 ORDER BY time DESC
                 LIMIT 1
                """,
                vehicle_id,
            )
        return state == "on"

    async def _handle_wican_status(
        self, payload: str, vehicle_id: UUID, default_when: datetime
    ) -> None:
        """Parse {"status":"online"|"offline"} from WiCAN's MQTT LWT.

        WiCAN publishes ``{"status":"online"}`` retained on connect
        and (via the broker's LWT mechanism) ``{"status":"offline"}``
        when its keepalive expires. We translate online→engine_on and
        offline→engine_off, dedupe via the trip detector's state.
        Treat repeated same-state messages as no-ops; the broker
        re-delivers the retained "online" on every connection.
        """
        s = payload.strip()
        if not (s.startswith("{") and s.endswith("}")):
            return
        try:
            obj = json.loads(s)
        except json.JSONDecodeError:
            return
        if not isinstance(obj, dict):
            return
        status = obj.get("status")
        if status == "online":
            state = "on"
        elif status == "offline":
            state = "off"
        else:
            return
        # LWT debounce — see self._last_lwt comment in __init__.
        prev = self._last_lwt.get(vehicle_id)
        if prev is not None:
            prev_state, prev_when = prev
            if state == prev_state:
                log.debug(
                    "wican_lwt suppress duplicate %s for vehicle %s",
                    state, vehicle_id,
                )
                return
            elapsed = (default_when - prev_when).total_seconds()
            if elapsed < 30.0:
                log.info(
                    "wican_lwt suppress flap %s→%s for vehicle %s (%.1f s since last)",
                    prev_state, state, vehicle_id, elapsed,
                )
                return
        self._last_lwt[vehicle_id] = (state, default_when)
        await self._record_engine_state(vehicle_id, default_when, state, "wican_lwt")

    async def _record_engine_state(
        self, vehicle_id: UUID, when: datetime, state: str, source: str
    ) -> None:
        """Insert into engine_events + fan out to the trip detector bus.

        Shared between the phone bridge's `bridge/<slug>/engine_state`
        publishes and WiCAN's `wican/<id>/status` LWT messages. The trip
        detector dedupes same-state events by checking its in-memory
        per-vehicle state, so repeated retained "online" messages are
        safe.
        """
        try:
            async with self._pool.acquire() as conn:
                await conn.execute(
                    """
                    INSERT INTO engine_events (time, vehicle_id, state, source)
                    VALUES ($1, $2, $3, $4)
                    """,
                    when,
                    vehicle_id,
                    state,
                    source,
                )
        except (asyncpg.PostgresError, OSError) as exc:
            log.warning("engine_events insert failed: %s", exc)
        await self._bus.publish(
            TelemetryEvent(
                vehicle_id=vehicle_id,
                time=when,
                metric="_engine_state",
                value_num=None,
                value_text=state,
                source=source,
            )
        )

    async def _flush(self) -> None:
        async with self._batch_lock:
            if not self._batch:
                return
            batch = self._batch
            self._batch = []
        rows = [
            (r.time, r.vehicle_id, r.metric, r.value_num, r.value_text, r.source)
            for r in batch
        ]
        try:
            async with self._pool.acquire() as conn:
                await conn.executemany(
                    """
                    INSERT INTO pid_readings
                        (time, vehicle_id, metric, value_num, value_text, source)
                    VALUES ($1, $2, $3, $4, $5, $6)
                    ON CONFLICT (vehicle_id, metric, time) DO NOTHING
                    """,
                    rows,
                )
        except (asyncpg.PostgresError, OSError) as exc:
            log.error("pid_readings batch insert failed (%d rows): %s", len(rows), exc)
            return
        # Best-effort vehicle_state update — separate connection so a failure
        # here can't block readings inserts. Keep the latest reading per
        # (vehicle, metric) within the batch so a fast burst of multiple
        # metrics all land in the snapshot, not just the last topic.
        latest_per_vm: dict[tuple[UUID, str], _PendingReading] = {}
        for r in batch:
            key = (r.vehicle_id, r.metric)
            cur = latest_per_vm.get(key)
            if cur is None or r.time >= cur.time:
                latest_per_vm[key] = r
        for r in latest_per_vm.values():
            try:
                async with self._pool.acquire() as conn:
                    await conn.execute(
                        """
                        INSERT INTO vehicle_state
                            (vehicle_id, last_seen_at, last_metric, latest, updated_at)
                        VALUES (
                            $1::uuid, $2::timestamptz, $3::text,
                            jsonb_build_object($3::text, jsonb_build_object(
                                'value_num', $4::float8,
                                'value_text', $5::text,
                                'time', to_char($2::timestamptz AT TIME ZONE 'UTC',
                                    'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"'),
                                'source', $6::text
                            )),
                            now()
                        )
                        ON CONFLICT (vehicle_id) DO UPDATE
                            SET last_seen_at = EXCLUDED.last_seen_at,
                                last_metric = EXCLUDED.last_metric,
                                latest = vehicle_state.latest || EXCLUDED.latest,
                                updated_at = now()
                        """,
                        r.vehicle_id,
                        r.time,
                        r.metric,
                        r.value_num,
                        r.value_text,
                        r.source,
                    )
            except (asyncpg.PostgresError, OSError) as exc:
                log.warning(
                    "vehicle_state update failed vehicle=%s: %s", r.vehicle_id, exc
                )

    async def _flush_loop(self) -> None:
        """Time-based flush. Triggers every ``ingest_batch_max_ms`` ms."""
        interval = max(self._cfg.ingest_batch_max_ms, 1) / 1000
        while not self._stop.is_set():
            try:
                await asyncio.wait_for(self._stop.wait(), timeout=interval)
                # stop signaled
                break
            except TimeoutError:
                pass
            await self._flush()

    # -- public lifecycle ------------------------------------------------

    async def _probe_loop(self, client: aiomqtt.Client, stall: asyncio.Event) -> None:
        """Active loopback liveness probe (MQTT-2).

        Publishes a tiny heartbeat to ``PROBE_TOPIC`` every
        ``PROBE_INTERVAL_S``. ``_handle_message`` stamps ``_last_probe_at``
        when the loopback returns. If the probe hasn't round-tripped within
        ``PROBE_STALL_TIMEOUT_S`` (≈2 intervals) the broker has silently
        dropped our subscription — set ``stall`` so the message loop
        reconnects. Legitimate broker silence (parked car) never trips this
        because the probe traffic is self-generated.

        This replaces the old passive 90 s "no messages = reconnect"
        watchdog that tore down healthy connections whenever the car was
        parked and publishing nothing.
        """
        while not self._stop.is_set() and not stall.is_set():
            try:
                await client.publish(PROBE_TOPIC, payload=b"1", qos=0)
            except aiomqtt.MqttError:
                stall.set()
                return
            age = time.monotonic() - self._last_probe_at
            if age > PROBE_STALL_TIMEOUT_S:
                # Routine probe-reconnect — INFO, not WARNING, so it doesn't
                # spam client_logs via DbLogHandler (which queues WARN+).
                log.info(
                    "MQTT loopback probe stalled (%.0fs since last round-trip); "
                    "reconnecting",
                    age,
                )
                stall.set()
                return
            try:
                await asyncio.wait_for(self._stop.wait(), timeout=PROBE_INTERVAL_S)
                return  # stop signaled
            except TimeoutError:
                pass

    async def run(self) -> None:
        """Main loop. Reconnects forever on transient broker failures."""
        flush_task = asyncio.create_task(self._flush_loop())
        try:
            while not self._stop.is_set():
                probe_task: asyncio.Task | None = None
                try:
                    async with aiomqtt.Client(
                        hostname=self._cfg.mqtt_host,
                        port=self._cfg.mqtt_port,
                        username=self._cfg.mqtt_user or None,
                        password=self._cfg.mqtt_password or None,
                        # keepalive: default 60 is right. v0.1.173 set
                        # this to 30 thinking faster broker-disconnect
                        # detection was better, but it caused mosquitto
                        # to drop the subscription every ~30s on local
                        # docker-bridge LAN (verified during cellular
                        # drive test 2026-05-23). The active loopback probe
                        # below handles silent stalls without reconnecting
                        # on legitimate silence.
                        keepalive=60,
                    ) as client:
                        log.info(
                            "MQTT connected host=%s port=%d",
                            self._cfg.mqtt_host,
                            self._cfg.mqtt_port,
                        )
                        await client.subscribe("wican/+/+")
                        # Pick up 4-part WiCAN structured topics like
                        # `wican/<id>/can/status` — the firmware emits
                        # these alongside the 3-part metric topics.
                        await client.subscribe("wican/+/+/+")
                        await client.subscribe("bridge/+/+")
                        # Subscribe to our own loopback probe topic — the
                        # active liveness check that replaced the passive
                        # silence watchdog (MQTT-2).
                        await client.subscribe(PROBE_TOPIC)
                        # Reset the probe clock so a slow first round-trip
                        # after reconnect doesn't immediately re-stall.
                        self._last_probe_at = time.monotonic()
                        stall = asyncio.Event()
                        probe_task = asyncio.create_task(
                            self._probe_loop(client, stall)
                        )
                        # Consume with the documented `async for` pattern.
                        # Wrapping `client.messages.__anext__()` in
                        # `asyncio.wait_for` cancels the generator's pending
                        # receive on every tick, which corrupts aiomqtt's
                        # message iteration so NO further messages (including
                        # our own loopback probe) are delivered — _last_probe_at
                        # never advances and the probe false-stalls every ~90s,
                        # reproducing the exact MQTT-2 reconnect storm we were
                        # trying to kill (regression caught on the 2026-06-13
                        # driveway data). Run the consumer as its own task and
                        # let the probe task flag a genuine stall concurrently;
                        # FIRST_COMPLETED tears the pair down so the outer loop
                        # reconnects. Legitimate silence just blocks the
                        # `async for` harmlessly — only the probe trips a
                        # reconnect.
                        async def _consume() -> None:
                            async for msg in client.messages:
                                if self._stop.is_set():
                                    return
                                await self._handle_message(msg)

                        consumer_task = asyncio.create_task(_consume())
                        done, _pending = await asyncio.wait(
                            {consumer_task, probe_task},
                            return_when=asyncio.FIRST_COMPLETED,
                        )
                        consumer_task.cancel()
                        with contextlib.suppress(
                            asyncio.CancelledError, Exception
                        ):
                            await consumer_task
                        if stall.is_set():
                            raise aiomqtt.MqttError(
                                "loopback probe stalled — broker hung"
                            )
                        # Surface a real consumer-side MqttError (broker drop)
                        # so the outer handler reconnects rather than spinning.
                        if consumer_task in done:
                            exc = consumer_task.exception()
                            if exc is not None:
                                raise exc
                except aiomqtt.MqttError as exc:
                    # Routine probe-reconnect already logged at INFO inside
                    # _probe_loop; log the reconnect itself at INFO too so
                    # the parked-car case stops spamming WARN into the logs
                    # depot. Genuine connection errors still surface here.
                    log.info("MQTT error, reconnecting in 5s: %s", exc)
                    try:
                        await asyncio.wait_for(self._stop.wait(), timeout=5.0)
                        break
                    except TimeoutError:
                        continue
                except asyncio.CancelledError:
                    raise
                except Exception:
                    log.exception("unexpected MQTT loop error; backing off 5s")
                    try:
                        await asyncio.wait_for(self._stop.wait(), timeout=5.0)
                        break
                    except TimeoutError:
                        continue
                finally:
                    if probe_task is not None:
                        probe_task.cancel()
                        with contextlib.suppress(
                            asyncio.CancelledError, Exception
                        ):
                            await probe_task
        finally:
            self._stop.set()
            flush_task.cancel()
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await flush_task
            await self._flush()

    def stop(self) -> None:
        self._stop.set()
