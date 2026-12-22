"""Pure state-machine helpers for the hybrid fuel-level estimator.

Three operations mutate the per-vehicle estimate stored in
``vehicles.fuel_level_estimate_l``:

1. ``reset_on_fillup`` — called from ``POST /fillups``. is_full sets the
   estimate to tank capacity; partial fillups add the pumped liters.
2. ``decrement_on_trip`` — called from the fuel_state_worker after a
   trip's ``fuel_used_l`` is computed (MAF integration or de-sloshed
   fuel-level delta). Subtracts; floors at 0.
3. ``snap_to_sensor`` — called from the fuel_state_worker once the phone
   has been quiet long enough that the vehicle is parked, with the target
   ``summarize_snap_window`` extracted from the last minutes of driving.

Each function returns the new estimate + a short ``reason`` string for the
audit trail in logs. None of these touch the DB; the caller is responsible
for persisting via the small ``persist_estimate`` helper.

Snap targets come from one of two metrics (ADR-025 amendment, 2026-10-21):
``fuel_level_l`` — the instrument cluster's own fuel quantity in litres
(Honda DID 7029, already damped and calibrated by the cluster) — when the
phone captured it in the window, otherwise the raw ``fuel_level`` % PID.

All math is in liters. The sensor reads percentage (0-100); convert via
``sensor_pct_to_liters`` which accounts for the per-vehicle calibration
ceiling (Honda's PID 0x2F caps below 100% on a physically full tank — see
ADR-014 / migration 0016).
"""

from __future__ import annotations

import math
from collections.abc import Iterable
from dataclasses import dataclass
from datetime import datetime
from typing import Literal
from uuid import UUID

Confidence = Literal["HIGH", "MEDIUM", "LOW"]
# cluster = snapped to the dash gauge's litres with nothing charged since;
# sensor = snapped to the raw % PID; fillup_full / fillup = a logged
# fill-up (to full / partial); trip = a trip decrement, or a snap that had
# to subtract burn the reading could not know about.
EstimateSource = Literal["cluster", "sensor", "fillup_full", "fillup", "trip"]

# Snap dead-band, as a fraction of tank_capacity_l. 2 % is ~1.5 L on the
# Pilot's 73.8 L tank — tight enough that real drift gets corrected on the
# next park, wide enough not to chase the float sensor's quantisation.
SNAP_THRESHOLD_TANK_FRACTION = 0.02
# ...but never trigger on less than this, so a small tank doesn't end up
# with a hair-trigger.
SNAP_THRESHOLD_MIN_L = 1.0


# ── Snap window ───────────────────────────────────────────────────────
#
# Which rows may feed a snap, and how many of them it takes. Added after
# 2026-09-02, when the snap read one replayed WiCAN frame and lifted the
# estimate 23.4 L; see ADR-025.

# Only rows that carry the ECU's own answer time may feed a snap. The
# phone paths do (bridge v2 rows are stamped with the envelope's capture
# time, phone_batch rows with the recorded one) and they only write a row
# when the ECU actually answered. WiCAN AutoPID rows do neither: ingest
# stamps them at receipt, and the firmware republishes its cached frame
# after the ECU goes quiet — every post-park ``source='wican'`` session in
# the 30 days before 2026-09-05 was a single frozen value per metric.
SNAP_SOURCES: tuple[str, ...] = ("bridge", "phone_batch")
# The snap target is taken from this much driving before the last sample.
SNAP_WINDOW_S = 900.0
# 75th percentile, not the median. The float arm dips into slosh far more
# often than it spikes, so the upper quartile sits closest to the settled
# level — the same statistic ``api/vehicles._smooth_fuel_levels`` uses.
# Measured per driving day against trip fuel accounting on the Pilot:
# P75 mean |err| 1.9 L (max 3.0), median 3.2 L (max 8.4, low 9 days in 10).
SNAP_PERCENTILE = 0.75
# Below this many distinct readings the window is a short errand, not a
# drive; leave the estimate to the trip decrements. ~5 min at the phone's
# 30 s fuel_level cadence.
SNAP_MIN_READINGS = 10
# PID 0x2F is quantised at 100/255 = 0.39 raw and sloshes ±15 % while
# moving, so ten live readings always carry at least three distinct
# values (observed 9-22). A window with fewer is a replayed or stuck
# frame, whatever its source.
SNAP_MIN_DISTINCT_VALUES = 3
# Two samples closer together than this are one physical reading delivered
# twice (bridge live + phone_batch upload, 1-2 ms apart). Merged by
# proximity rather than by truncating to the wall-clock second, so a pair
# that straddles a second boundary still counts once.
SNAP_DEDUPE_S = 0.5
# A snap that moves the estimate by more than this fraction of the tank is
# logged loudly. It is still applied: a refusal never converges when the
# sensor is right, and on 2026-09-04 the old 25 % drop cap refused the
# same correction 565 times in a row while the gauge sat 20 L high.
LARGE_SNAP_FRACTION = 0.25


# ── Cluster-litres snap window (ADR-025 amendment) ────────────────────
#
# The cluster's fuel quantity (``fuel_level_l``, Honda DID 7029) is what
# the dash gauge draws: litres, already damped and calibrated by the
# cluster. Measured 2026-10-21 over a 7-min drive it held 44.46-44.94 L
# while PID 0x2F swung 27-58 %, and the estimate built from the % path sat
# 8.6 L above it. When the phone captured it, it is the snap target.

# The metric name, shared with the vehicles API and the fill-up check.
CLUSTER_METRIC = "fuel_level_l"
# Three readings, not ten. The % gate needs ten because one 0x2F reading
# can be 15 % off in a slosh dip; a cluster reading is already the damped
# gauge value, so three agreeing readings (~1.5 min at the phone's 30 s
# cadence) are as good as thirty. A 15-min drive window holds ~30.
CLUSTER_MIN_READINGS = 3
# No distinct-value gate on this path. The cluster value is damped and is
# legitimately constant for minutes at a time, so "few distinct values"
# says nothing about a replay here — and SNAP_SOURCES already keeps the
# dongle's replayed frames out. (The same reason ADR-025 never had a
# stddev gate.)


def _dedupe_by_proximity(
    ordered: list[tuple[datetime, float]],
) -> list[float]:
    """Merge samples within ``SNAP_DEDUPE_S`` of each other (bridge live +
    phone_batch upload carry the same reading 1-2 ms apart). ``ordered``
    must be sorted by time. Keeps the larger value of a merged pair."""
    readings: list[float] = []
    bucket_at: datetime | None = None
    for when, value in ordered:
        if (
            bucket_at is not None
            and (when - bucket_at).total_seconds() <= SNAP_DEDUPE_S
        ):
            readings[-1] = max(readings[-1], value)
        else:
            readings.append(value)
            bucket_at = when
    return readings


@dataclass(frozen=True)
class ClusterWindow:
    """What the trailing window of cluster litres says."""

    target_l: float
    n_readings: int
    anchor: datetime
    rejection: Literal["thin"] | None


def summarize_cluster_window(
    samples: Iterable[tuple[datetime, float]],
) -> ClusterWindow | None:
    """Reduce a trailing window of ``fuel_level_l`` samples to one target.

    Same contract as ``summarize_snap_window`` — the caller has already
    restricted to ``SNAP_SOURCES`` and the window — but the statistic is
    the plain median (the cluster has already smoothed slosh, so there is
    no one-sided dip to correct for) and the only gate is
    ``CLUSTER_MIN_READINGS``. For an even count the median is the mean of
    the middle pair. Returns None for an empty input.
    """
    ordered = sorted(samples, key=lambda s: s[0])
    if not ordered:
        return None
    values = sorted(_dedupe_by_proximity(ordered))
    n = len(values)
    mid = n // 2
    median = values[mid] if n % 2 else (values[mid - 1] + values[mid]) / 2.0
    return ClusterWindow(
        target_l=median,
        n_readings=n,
        anchor=ordered[-1][0],
        rejection="thin" if n < CLUSTER_MIN_READINGS else None,
    )


@dataclass(frozen=True)
class SnapWindow:
    """What the trailing drive window says, before any state is touched."""

    target_pct: float
    n_readings: int
    n_values: int
    anchor: datetime
    rejection: Literal["thin", "frozen"] | None


def summarize_snap_window(
    samples: Iterable[tuple[datetime, float]],
) -> SnapWindow | None:
    """Reduce a trailing window of raw fuel_level samples to one target.

    The caller has already restricted ``samples`` to ``SNAP_SOURCES`` and
    to the ``SNAP_WINDOW_S`` before the newest one. This function:

    * merges samples within ``SNAP_DEDUPE_S`` of each other — bridge
      (live MQTT) and phone_batch (drive upload) carry the same physical
      reading 1-2 ms apart, so counting rows would count every reading
      twice;
    * takes the discrete ``SNAP_PERCENTILE`` (a value the sender actually
      produced, ``percentile_disc`` semantics);
    * flags a window that is too thin to trust or has too few distinct
      values to be a live sensor.

    Returns None for an empty input. A rejected window still reports its
    numbers so the worker can log them.
    """
    ordered = sorted(samples, key=lambda s: s[0])
    if not ordered:
        return None
    anchor = ordered[-1][0]
    values = sorted(_dedupe_by_proximity(ordered))
    n = len(values)
    idx = min(max(math.ceil(SNAP_PERCENTILE * n) - 1, 0), n - 1)
    n_values = len({round(v, 1) for v in values})
    rejection: Literal["thin", "frozen"] | None = None
    if n < SNAP_MIN_READINGS:
        rejection = "thin"
    elif n_values < SNAP_MIN_DISTINCT_VALUES:
        rejection = "frozen"
    return SnapWindow(
        target_pct=values[idx],
        n_readings=n,
        n_values=n_values,
        anchor=anchor,
        rejection=rejection,
    )


@dataclass(frozen=True)
class EstimateUpdate:
    """A single state mutation, returned by the operations below."""

    liters: float
    confidence: Confidence
    reason: str
    when: datetime
    # What produced this value, persisted as
    # ``vehicles.fuel_level_estimate_source`` (migration 0028) so the
    # display rule can tell "the estimate IS the gauge's figure" from "the
    # estimate after a drive". One of ``EstimateSource``.
    source: EstimateSource | None = None


def sensor_pct_to_liters(
    sensor_pct: float,
    tank_capacity_l: float,
    calibration_pct: float = 100.0,
    empty_pct: float | None = None,
) -> float:
    """Convert raw fuel-level percentage to liters using per-vehicle calibration.

    TWO-POINT map (migration 0019). The sender curve is anchored at both
    ends:

      * ``calibration_pct`` (0016) — raw reading on a physically FULL
        tank. Honda's PID 0x2F stops below 100 because the float arm
        bottoms out above the fill line.
      * ``empty_pct`` (0019) — raw reading on an EMPTY tank. The same
        float arm also stops ABOVE the bottom, so the sender never
        reaches 0.

    Assuming raw 0 == empty (the old one-point behaviour) over-reports
    remaining fuel, and the error is worst at the bottom of the tank
    where it matters most: measured on the Pilot, a raw 14.902% mapped to
    3.18 gal when the tank actually held 2.10 gal — 51% high, and the
    driver was on the low-fuel light.

    ``empty_pct=None`` restores the one-point behaviour, so a vehicle
    that has never calibrated its low end renders exactly as before.
    """
    if calibration_pct <= 0:
        calibration_pct = 100.0
    # A bogus empty point (negative, or at/above the full point) would
    # invert or explode the slope — fall back to one-point rather than
    # emit nonsense.
    low = 0.0
    if empty_pct is not None and 0.0 <= empty_pct < calibration_pct:
        low = float(empty_pct)
    span = calibration_pct - low
    if span <= 0:
        return 0.0
    pct_real = ((sensor_pct - low) / span) * 100.0
    pct_real = max(0.0, min(100.0, pct_real))
    return tank_capacity_l * pct_real / 100.0


def derive_empty_pct(
    *,
    sensor_pct_before: float,
    liters_remaining_before: float,
    tank_capacity_l: float,
    calibration_pct: float,
) -> float | None:
    """Solve for the sender's EMPTY reading from one low-tank observation.

    A fill-to-full tells us exactly how much fuel was in the tank
    beforehand: ``tank_capacity - pumped``. Pair that with the raw sender
    reading taken just before the pump and we have a second point on the
    curve; the full-tank calibration is the first. Two points define the
    line, and its x-intercept is the reading the sender shows when dry.

        real% = (sensor% - empty%) / (calibration% - empty%) * 100

    Returns None when the observation can't constrain the low end —
    caller should leave the existing calibration alone.
    """
    if tank_capacity_l <= 0 or calibration_pct <= 0:
        return None
    if not (0.0 <= sensor_pct_before < calibration_pct):
        return None
    real_pct = liters_remaining_before / tank_capacity_l * 100.0
    if not (0.0 <= real_pct < 100.0):
        return None
    # Slope in real-% per sensor-%. Guard the degenerate case where the
    # observation sits on top of the full point.
    denom = calibration_pct - sensor_pct_before
    if denom <= 0:
        return None
    slope = (100.0 - real_pct) / denom
    if slope <= 0:
        return None
    empty = sensor_pct_before - real_pct / slope
    # A sender that reads negative-when-dry is physically meaningless,
    # and one that reads a third of scale when dry is a bad observation
    # rather than a real calibration.
    if not (0.0 <= empty <= min(30.0, calibration_pct * 0.5)):
        return None
    return empty


def reset_on_fillup(
    *,
    is_full: bool,
    pumped_liters: float | None,
    current_estimate_l: float | None,
    tank_capacity_l: float,
    when: datetime,
) -> EstimateUpdate:
    """Set state from a logged fillup. is_full overrides; else additive.

    is_full=true is the gold-standard reset: the user pumped to overflow,
    so we know exact tank contents = tank_capacity_l.

    Partial fillup adds pumped_liters to the previous estimate. If no
    previous estimate exists, we can't compute (return previous estimate
    as None and HIGH confidence ``unknown`` — caller may keep the existing
    value or fall back to sensor).
    """
    if is_full:
        return EstimateUpdate(
            liters=tank_capacity_l,
            confidence="HIGH",
            reason="fillup_is_full",
            when=when,
            source="fillup_full",
        )
    if pumped_liters is None or pumped_liters <= 0:
        # Defensive: a fillup with no pumped value is meaningless; keep state.
        return EstimateUpdate(
            liters=current_estimate_l if current_estimate_l is not None else 0.0,
            confidence="LOW",
            reason="fillup_skipped_no_liters",
            when=when,
        )
    if current_estimate_l is None:
        # Partial fillup with no prior state can't reconstruct contents.
        # Caller should consult sensor; we return a sentinel result.
        return EstimateUpdate(
            liters=pumped_liters,
            confidence="LOW",
            reason="fillup_partial_no_prior",
            when=when,
            source="fillup",
        )
    new = min(current_estimate_l + pumped_liters, tank_capacity_l)
    return EstimateUpdate(
        liters=new,
        confidence="HIGH",
        reason="fillup_partial",
        when=when,
        source="fillup",
    )


def decrement_on_trip(
    *,
    fuel_used_l: float,
    current_estimate_l: float | None,
    when: datetime,
) -> EstimateUpdate | None:
    """Subtract trip MAF-integrated consumption from the estimate.

    Returns None if the trip has no usable fuel value or there's no prior
    estimate — caller should skip the persist step.
    """
    if fuel_used_l is None or fuel_used_l <= 0:
        return None
    if current_estimate_l is None:
        return None
    new = max(0.0, current_estimate_l - fuel_used_l)
    return EstimateUpdate(
        liters=new,
        confidence="MEDIUM",
        reason=f"trip_decrement_{fuel_used_l:.2f}L",
        when=when,
        source="trip",
    )


def snap_threshold_for_tank(
    tank_capacity_l: float,
    *,
    override_l: float | None = None,
) -> float:
    """Dead-band, in liters, below which a snap is not worth making.

    Proportional to the tank, not a flat number. The flat 5.0 L this
    replaces was 6.8 % of the Pilot's 73.8 L tank — 1.3 gallons of error
    the estimator was designed to ignore, so any drift smaller than that
    could never self-correct no matter how long the car sat parked.
    Observed 2026-08-20: the estimate sat 4.89 L below a clean, settled
    sensor reading for hours, missing the snap by 0.11 L.

    The floor keeps a small tank from getting a hair-trigger that chases
    sensor quantisation, and ``override_l`` preserves the explicit knob
    for callers that want to pin an exact value.
    """
    if override_l is not None:
        return override_l
    return max(tank_capacity_l * SNAP_THRESHOLD_TANK_FRACTION, SNAP_THRESHOLD_MIN_L)


def snap_absorbs_trip(
    *,
    trip_ended_at: datetime,
    sensor_sample_at: datetime,
) -> bool:
    """True when a snap to ``sensor_sample_at`` already reflects this trip.

    The tank sensor moves the moment fuel is burned, but a trip's
    ``fuel_used_l`` decrement can arrive an hour later — the phone has to
    upload the drive and ``trip_deriver`` has to build the row. If a snap
    lands in that gap, the same fuel is charged twice: once because the
    sensor had already fallen, and again when the decrement finally runs.

    That is exactly what happened on 2026-08-20. Trip 94eb726b ended at
    20:55:34; ``snap_pass`` read the post-trip sensor at 21:05:12 and set
    15.38 L; the trip's own 3.13 L decrement then ran at 22:02:13, taking
    the estimate to 12.25 L when 15.38 L was already correct.

    ``snap_pass`` uses this rule to stamp ``fuel_applied_at`` on the trips
    a snap has absorbed, so their decrements can never run afterwards.
    The boundary is inclusive: a sample taken at the same instant a trip
    ended reflects that trip. The worker's SQL predicate
    (``ended_at <= sensor_time``) must mirror this.
    """
    return trip_ended_at <= sensor_sample_at


def snap_to_sensor(
    *,
    sensor_pct: float,
    tank_capacity_l: float,
    calibration_pct: float,
    current_estimate_l: float | None,
    when: datetime,
    snap_threshold_l: float | None = None,
    empty_pct: float | None = None,
    later_burn_l: float = 0.0,
) -> EstimateUpdate | None:
    """Snap the estimate to the sensor reading once the vehicle is parked.

    Called by the fuel_state_worker after the phone has been quiet for
    ``PARKED_QUIET_S`` and ``summarize_snap_window`` has accepted the
    trailing drive window; ``sensor_pct`` is that window's target. There
    is deliberately no "stable readings" gate here: a replayed frame has
    a standard deviation of exactly zero, so stability would select the
    one kind of sample that must never win.

    ``later_burn_l`` is the fuel already charged for trips that ended
    AFTER ``when`` (a drive with no phone samples, debited by the EPA
    fallback). The reading predates those trips, so their burn comes off
    the target. This is what makes a snap idempotent: the same window
    re-evaluated after such a trip lands exactly where the decrement left
    the estimate, inside the dead-band, instead of snapping back over it.

    Returns None when no update is needed (estimate is already within the
    dead-band of the target — see ``snap_threshold_for_tank``). Moves in
    either direction are applied in full; the worker logs any move larger
    than ``LARGE_SNAP_FRACTION`` of the tank.
    """
    sensor_l = max(
        0.0,
        sensor_pct_to_liters(sensor_pct, tank_capacity_l, calibration_pct, empty_pct)
        - max(0.0, later_burn_l),
    )
    if current_estimate_l is None:
        return EstimateUpdate(
            liters=sensor_l,
            confidence="HIGH",
            reason="snap_initial_from_sensor",
            when=when,
            source="sensor",
        )
    threshold_l = snap_threshold_for_tank(
        tank_capacity_l, override_l=snap_threshold_l
    )
    delta = abs(current_estimate_l - sensor_l)
    if delta < threshold_l:
        return None
    later = f"_less_{later_burn_l:.2f}L_later" if later_burn_l > 0 else ""
    return EstimateUpdate(
        liters=sensor_l,
        confidence="HIGH",
        reason=f"snap_delta_{delta:.1f}L_sensor_{sensor_pct:.1f}pct{later}",
        when=when,
        source="sensor",
    )


# ── Cluster ceiling (ADR-025 amendment 2) ────────────────────────────
#
# The Pilot's cluster reports at most 69.5 L on a full 73.8 L tank: the
# float tops out before the filler neck is full, so the first ~4 L burned
# after a fill don't move the gauge. Snapping a fresh fill-up to that
# reading took the tank from 100 % to 94 % on every fill (11-26, 11-27,
# 12-05). A reading at the ceiling means "at least this much".

# A reading within this much of ``fuel_cluster_max_l`` counts as pinned.
# Post-fill readings on 2026-12-05 ranged 68.87-69.50 L.
CLUSTER_PIN_MARGIN_L = 1.0
# The ceiling is learned only while the estimate is within this fraction
# of the tank of a full fill-up: there a gauge without a ceiling would
# read at least this full, so the learned value can't land far below it.
CLUSTER_MAX_LEARN_BURN_FRACTION = 0.05
# A plausible full-tank reading is at least this fraction of capacity.
CLUSTER_MAX_MIN_FRACTION = 0.80


def cluster_pinned(cluster_l: float | None, cluster_max_l: float | None) -> bool:
    """True when the gauge reads at its full-tank ceiling."""
    if cluster_l is None or cluster_max_l is None:
        return False
    return cluster_l >= cluster_max_l - CLUSTER_PIN_MARGIN_L


def full_mark_l(
    tank_capacity_l: float | None, cluster_max_l: float | None
) -> float | None:
    """The litres shown as 100 %: where the car's own gauge reads full.

    The gauge stops at ``cluster_max_l`` (69.5 L in the Pilot's 73.8 L
    tank), so dividing by the tank size showed 94 % beside a full dash.
    Tank size when no plausible ceiling is known. Percent only: litres and
    range stay on the real quantity.
    """
    if tank_capacity_l is None or tank_capacity_l <= 0:
        return None
    if (
        cluster_max_l is not None
        and tank_capacity_l * CLUSTER_MAX_MIN_FRACTION <= cluster_max_l <= tank_capacity_l
    ):
        return cluster_max_l
    return tank_capacity_l


def full_mark_pct(liters: float | None, full_l: float | None) -> float | None:
    """``liters`` as a percent of the full mark, held to 0..100."""
    if liters is None or not full_l:
        return None
    return max(0.0, min(100.0, liters / full_l * 100.0))


def learn_cluster_max(
    *,
    current_max_l: float | None,
    cluster_l: float,
    tank_capacity_l: float,
    estimate_l: float | None,
    last_fillup_full: bool,
) -> float | None:
    """A new (higher) ceiling, or None to keep ``current_max_l``.

    Only ratchets upward, only after a full fill-up with little burned
    since, and only from a reading that is a plausible full tank.
    """
    if not last_fillup_full or estimate_l is None:
        return None
    if estimate_l < tank_capacity_l * (1.0 - CLUSTER_MAX_LEARN_BURN_FRACTION):
        return None
    if not (
        tank_capacity_l * CLUSTER_MAX_MIN_FRACTION <= cluster_l <= tank_capacity_l * 1.05
    ):
        return None
    new = min(cluster_l, tank_capacity_l)
    if current_max_l is not None and new <= current_max_l:
        return None
    return new


def snap_to_cluster(
    *,
    cluster_l: float,
    tank_capacity_l: float,
    current_estimate_l: float | None,
    when: datetime,
    snap_threshold_l: float | None = None,
    later_burn_l: float = 0.0,
    cluster_max_l: float | None = None,
    current_source: str | None = None,
) -> EstimateUpdate | None:
    """Snap the estimate to the cluster's own fuel quantity, in litres.

    The litres-direct twin of ``snap_to_sensor``: no %->L calibration, no
    empty point — the cluster has applied its own. Same ``later_burn_l``
    subtraction (so the snap stays idempotent against trips charged after
    the window) and same "apply in full, the caller logs LARGE" rule. The
    target is clamped to ``[0, tank_capacity_l]``.

    Two differences from the % path:

    * A gauge pinned at its ceiling (``cluster_pinned``) never pulls the
      estimate DOWN: the tank holds at least that much, and the fill-up +
      trip estimate is the better number inside the blind zone above it.
      It may still pull it up (an unlogged fill-up).
    * Inside the dead-band the estimate still moves onto the gauge when
      something other than the gauge set it last, so the display can say
      "gauge" after every park, not only after a big correction. Once the
      estimate came from the gauge, the dead-band holds it still.
    """
    target_l = max(
        0.0,
        min(float(cluster_l), tank_capacity_l) - max(0.0, later_burn_l),
    )
    # Only a snap with nothing subtracted is the gauge's own figure.
    source: EstimateSource = "cluster" if later_burn_l <= 0 else "trip"
    if current_estimate_l is None:
        return EstimateUpdate(
            liters=target_l,
            confidence="HIGH",
            reason="snap_initial_from_cluster",
            when=when,
            source=source,
        )
    if cluster_pinned(cluster_l, cluster_max_l) and current_estimate_l > target_l:
        return None
    threshold_l = snap_threshold_for_tank(
        tank_capacity_l, override_l=snap_threshold_l
    )
    delta = abs(current_estimate_l - target_l)
    later = f"_less_{later_burn_l:.2f}L_later" if later_burn_l > 0 else ""
    if delta < threshold_l:
        if source != "cluster" or current_source == "cluster":
            return None
        return EstimateUpdate(
            liters=target_l,
            confidence="HIGH",
            reason=f"snap_confirm_{delta:.1f}L_cluster_{cluster_l:.2f}L",
            when=when,
            source=source,
        )
    return EstimateUpdate(
        liters=target_l,
        confidence="HIGH",
        reason=f"snap_delta_{delta:.1f}L_cluster_{cluster_l:.2f}L{later}",
        when=when,
        source=source,
    )


# ── Display rule + fill-up check (ADR-025 amendment) ──────────────────

# A cluster reading younger than this is "live": the car is on, or was a
# moment ago, and the dash is the best number there is.
CLUSTER_FRESH_S = 600.0
# The fill-up check looks this far back for the cluster's pre-pump level.
FILLUP_CLUSTER_LOOKBACK_S = 1800.0

DisplaySource = Literal["cluster", "estimate"]


@dataclass(frozen=True)
class FuelDisplay:
    liters: float | None
    source: DisplaySource | None
    at: datetime | None


def fuel_display(
    *,
    cluster_l: float | None,
    cluster_at: datetime | None,
    estimate_l: float | None,
    estimate_at: datetime | None,
    now: datetime,
    estimate_source: str | None = None,
    last_fillup_at: datetime | None = None,
    cluster_max_l: float | None = None,
) -> FuelDisplay:
    """The one rule every client uses to pick the fuel number it shows.

    The cluster reading itself is shown when it is younger than
    ``CLUSTER_FRESH_S`` (the car is on, or was a moment ago) or is the
    newest thing known about the tank — unless:

    * it was taken before the last fill-up (the pump has made it wrong;
      for ten minutes after logging a fill the old near-empty reading
      used to win), or
    * the gauge is pinned at its ceiling while the estimate is higher (a
      fresh fill-up shows 100 %, not the gauge's 94 %).

    Otherwise the estimate, labelled ``cluster`` when the gauge set it
    last and nothing (trip, fill-up) has changed it since — after a park
    the estimate IS the gauge's figure, it is just older than ten
    minutes. Both None when neither exists.
    """
    if (
        cluster_l is not None
        and cluster_at is not None
        and (last_fillup_at is None or cluster_at > last_fillup_at)
        and not (
            estimate_l is not None
            and estimate_l > cluster_l
            and cluster_pinned(cluster_l, cluster_max_l)
        )
    ):
        fresh = (now - cluster_at).total_seconds() < CLUSTER_FRESH_S
        newest = estimate_at is None or cluster_at > estimate_at
        if fresh or newest or estimate_l is None:
            return FuelDisplay(liters=cluster_l, source="cluster", at=cluster_at)
    if estimate_l is not None:
        label: DisplaySource = "cluster" if estimate_source == "cluster" else "estimate"
        return FuelDisplay(liters=estimate_l, source=label, at=estimate_at)
    return FuelDisplay(liters=None, source=None, at=None)


@dataclass(frozen=True)
class FillupCheck:
    """How well each source predicted a fill-to-full.

    ``implied_before_l`` = tank - pumped: what the tank actually held
    before the pump, if the fill really was to full. ``*_err_l`` =
    source_before - implied_before: positive means that source read HIGH.
    Errors are None for a partial fill (no ground truth) or a missing
    source.
    """

    pumped_l: float
    implied_before_l: float | None
    estimate_before_l: float | None
    estimate_err_l: float | None
    cluster_before_l: float | None
    cluster_err_l: float | None


def fillup_check(
    *,
    is_full: bool,
    pumped_l: float,
    tank_capacity_l: float,
    estimate_before_l: float | None,
    cluster_before_l: float | None,
) -> FillupCheck:
    implied = tank_capacity_l - pumped_l if is_full else None

    def err(before: float | None) -> float | None:
        if implied is None or before is None:
            return None
        return before - implied

    return FillupCheck(
        pumped_l=pumped_l,
        implied_before_l=implied,
        estimate_before_l=estimate_before_l,
        estimate_err_l=err(estimate_before_l),
        cluster_before_l=cluster_before_l,
        cluster_err_l=err(cluster_before_l),
    )


async def persist_estimate(
    conn, vehicle_id: UUID, update: EstimateUpdate
) -> None:
    """Write the new estimate + timestamp to vehicles.

    Caller-supplied connection (so this composes with existing
    transactions in the api / worker code).
    """
    await conn.execute(
        """
        UPDATE vehicles
           SET fuel_level_estimate_l = $2,
               fuel_level_estimate_updated_at = $3,
               fuel_level_estimate_source = $4
         WHERE id = $1
        """,
        vehicle_id,
        update.liters,
        update.when,
        update.source,
    )
