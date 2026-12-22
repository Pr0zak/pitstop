"""Insights: correlations that turn raw telemetry into plain-language findings.

Pure functions only, no DB. ``api/insights.py`` fetches the rows and hands
them here. Every builder returns one card in the same shape, so the web and
the phone render all of them with one component and never compute anything
themselves (ADR-013: the server is the source of truth).

Card shape::

    {
      "id": "cold_weather", "group": "fuel", "title": "Cold weather",
      "status": "good" | "watch" | "bad" | "info" | "learning",
      "headline": "one sentence a driver understands",
      "detail": "one or two supporting sentences" | None,
      "value": 12.0 | None, "value_unit": "% worse" | None,   # the big number
      "chart": None | {"kind": "bars", ...} | {"kind": "lines", ...}
                     | {"kind": "points", ...},
      "how": "how the number was worked out",
      "tip": "what to do about it" | None,
      "sample": "Based on 214 trips" | None,
      "progress": None | {"have": 2, "need": 7, "unit": "days"},
      "window": "All data" | "Last 30 days" | ...,  # what the card looked at
    }

Charts (all values already in display units):

* bars:   {"kind", "y_unit", "bars": [{"label", "value", "n", "highlight"}],
           "band": {"lo", "hi", "label"} | None, "ref": {"value", "label"} | None}
* lines:  {"kind", "x_type": "time", "y_unit", "series": [{"name",
           "points": [[epoch_ms, y], ...]}], "band" | None, "ref" | None}
* points: {"kind", "x_unit", "y_unit", "points": [[x, y], ...]} (a scatter)

Units are US (mpg, mph, degrees F, psi, gallons, dollars), like
/dashboard/summary. "learning" = not enough data yet; the card says how much
more it needs instead of showing a number that can't be trusted.
"""

from __future__ import annotations

import statistics
from collections import defaultdict
from collections.abc import Iterable, Sequence
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any

KM_PER_MI = 1.609344
L_PER_GAL = 3.785411784
PSI_PER_KPA = 0.145038
ATM_KPA = 101.325
# J35Y6 in the 2019 Pilot. Only used for the airflow (volumetric-efficiency)
# trend, which compares the engine with itself over time, so a different
# engine only shifts the absolute level, never the trend.
DISPLACEMENT_L = 3.471
# Same density trip_stats uses to turn PID 0x9D grams into litres.
GASOLINE_G_PER_L = 749.9

GROUPS: list[dict[str, str]] = [
    {"id": "fuel", "title": "Fuel economy"},
    {"id": "engine", "title": "Engine health"},
    {"id": "tires", "title": "Tires & brakes"},
    {"id": "cost", "title": "Cost"},
]

STATUS_RANK = {"bad": 0, "watch": 1, "good": 2, "info": 3, "learning": 4}


# ── inputs ─────────────────────────────────────────────────────────────


@dataclass(slots=True)
class Trip:
    start: float  # epoch s
    end: float
    duration_s: float
    distance_km: float | None
    fuel_l: float | None
    avg_kph: float | None
    idle_s: float | None = None
    temp_c: float | None = None
    wind_kph: float | None = None
    precip_mm: float | None = None
    towing: bool = False

    @property
    def miles(self) -> float:
        return (self.distance_km or 0.0) / KM_PER_MI

    @property
    def gallons(self) -> float:
        return (self.fuel_l or 0.0) / L_PER_GAL

    @property
    def mpg(self) -> float | None:
        """OBD-measured trip MPG, or None when the trip is too short or the
        figure is implausible (one MAF glitch dominates a tiny trip)."""
        if not self.fuel_l or self.fuel_l < 0.1 or not self.distance_km or self.distance_km < 1.0:
            return None
        v = self.miles / self.gallons
        return v if 3.0 <= v <= 60.0 else None


@dataclass(slots=True)
class Sample:
    """One 2-second bucket of the pivoted PID stream. None = not read."""

    t: float
    spd: float | None = None  # kph
    fr: float | None = None  # engine fuel rate (PID 0x9D), grams of fuel per second
    rpm: float | None = None
    maf: float | None = None  # g/s
    map: float | None = None  # manifold absolute pressure, kPa
    iat: float | None = None  # degrees C
    load: float | None = None  # %
    ect: float | None = None  # coolant, degrees C
    ltft1: float | None = None
    ltft2: float | None = None
    stft1: float | None = None
    stft2: float | None = None
    cyl: float | None = None  # active cylinders
    frp: float | None = None  # fuel rail pressure, kPa


# ── small helpers ──────────────────────────────────────────────────────


def _card(
    id: str,
    group: str,
    title: str,
    status: str,
    headline: str,
    *,
    detail: str | None = None,
    value: float | None = None,
    value_unit: str | None = None,
    chart: dict[str, Any] | None = None,
    how: str,
    tip: str | None = None,
    sample: str | None = None,
    progress: dict[str, Any] | None = None,
) -> dict[str, Any]:
    return {
        "id": id,
        "group": group,
        "title": title,
        "status": status,
        "headline": headline,
        "detail": detail,
        "value": value,
        "value_unit": value_unit,
        "chart": chart,
        "how": how,
        "tip": tip,
        "sample": sample,
        "progress": progress,
    }


def _learning(
    id: str,
    group: str,
    title: str,
    headline: str,
    *,
    how: str,
    have: float,
    need: float,
    unit: str,
    detail: str | None = None,
    chart: dict[str, Any] | None = None,
) -> dict[str, Any]:
    return _card(
        id,
        group,
        title,
        "learning",
        headline,
        detail=detail,
        how=how,
        chart=chart,
        progress={"have": round(have), "need": round(need), "unit": unit},
    )


def c_to_f(c: float) -> float:
    return c * 9 / 5 + 32


def _r(v: float | None, nd: int = 1) -> float | None:
    return None if v is None else round(v, nd)


def _pct(a: float, b: float) -> float:
    """a relative to b, in percent (a 15 vs b 20 -> -25)."""
    return (a - b) / b * 100 if b else 0.0


def _mpg_of(trips: Iterable[Trip]) -> tuple[float | None, int]:
    """Distance-weighted MPG over trips that have a valid MPG (total miles /
    total gallons, so one short trip can't swing it), and the trip count."""
    mi = gal = 0.0
    n = 0
    for t in trips:
        if t.mpg is None:
            continue
        mi += t.miles
        gal += t.gallons
        n += 1
    return (mi / gal if gal > 0 else None), n


def _bars(
    bars: list[dict[str, Any]], y_unit: str, *, band: dict | None = None, ref: dict | None = None
) -> dict[str, Any]:
    return {"kind": "bars", "y_unit": y_unit, "bars": bars, "band": band, "ref": ref}


def _lines(
    series: list[dict[str, Any]], y_unit: str, *, band: dict | None = None, ref: dict | None = None
) -> dict[str, Any]:
    return {
        "kind": "lines",
        "x_type": "time",
        "y_unit": y_unit,
        "series": series,
        "band": band,
        "ref": ref,
    }


def _bar(label: str, value: float | None, n: int = 0, highlight: bool = False) -> dict[str, Any]:
    return {"label": label, "value": _r(value, 1), "n": n, "highlight": highlight}


def slope_per_day(points: Sequence[tuple[float, float]]) -> float | None:
    """Least-squares slope of (epoch s, y) in y per day; None under 2 points."""
    if len(points) < 2:
        return None
    xs = [p[0] / 86400 for p in points]
    ys = [p[1] for p in points]
    mx, my = statistics.fmean(xs), statistics.fmean(ys)
    sxx = sum((x - mx) ** 2 for x in xs)
    if sxx == 0:
        return None
    return sum((x - mx) * (y - my) for x, y in zip(xs, ys, strict=True)) / sxx


def _day(t: float) -> str:
    return datetime.fromtimestamp(t, UTC).strftime("%Y-%m-%d")


def _day_ms(day: str) -> int:
    return int(datetime.strptime(day, "%Y-%m-%d").replace(tzinfo=UTC).timestamp() * 1000)


def _month(t: float) -> str:
    return datetime.fromtimestamp(t, UTC).strftime("%Y-%m")


def _month_label(key: str) -> str:
    return datetime.strptime(key, "%Y-%m").strftime("%b")


# ── fuel economy ───────────────────────────────────────────────────────

_TEMP_BINS = [
    ("Below 32°F", -999, 32),
    ("32–50°F", 32, 50),
    ("50–70°F", 50, 70),
    ("70–85°F", 70, 85),
    ("Above 85°F", 85, 999),
]


def _cap(t: str) -> str:
    return t[:1].upper() + t[1:]


def _temp_phrase(label: str) -> str:
    """'Below 32°F' -> 'days below 32 °F'; '50–70°F' -> '50–70 °F days'."""
    t = label.replace("°F", " °F")
    if t.startswith(("Below", "Above")):
        return "days " + t[0].lower() + t[1:]
    return t + " days"


def cold_weather(trips: Sequence[Trip]) -> dict[str, Any]:
    how = (
        "Trips grouped by outside temperature. MPG is total miles divided by total gallons, "
        "from engine fuel flow."
    )
    title = "Outside temperature"
    usable = [t for t in trips if t.mpg is not None and t.temp_c is not None]
    if len(usable) < 15:
        return _learning(
            "cold_weather",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=len(usable),
            need=15,
            unit="trips",
        )
    bars = []
    for label, lo, hi in _TEMP_BINS:
        group = [t for t in usable if lo <= c_to_f(t.temp_c) < hi]  # type: ignore[arg-type]
        mpg, n = _mpg_of(group)
        if n >= 8 and mpg is not None:
            bars.append({"label": label, "mpg": mpg, "n": n})
    if len(bars) < 2:
        return _learning(
            "cold_weather",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=len(bars),
            need=2,
            unit="temperature ranges",
        )
    best = max(bars, key=lambda b: b["mpg"])
    worst = min(bars, key=lambda b: b["mpg"])
    drop = _pct(worst["mpg"], best["mpg"])
    if abs(drop) < 4:
        headline = "Little effect on MPG."
    else:
        headline = (
            f"Best on {_temp_phrase(best['label'])}: {best['mpg']:.1f} MPG. "
            f"{_cap(_temp_phrase(worst['label']))}: {worst['mpg']:.1f}."
        )
    return _card(
        "cold_weather",
        "fuel",
        title,
        "info",
        headline,
        value=_r(abs(drop), 0),
        value_unit="% swing",
        chart=_bars([_bar(b["label"], b["mpg"], b["n"], b is best) for b in bars], "mpg"),
        how=how,
        sample=f"{sum(b['n'] for b in bars)} trips",
    )


_DUR_BINS = [
    ("Under 5 min", 0, 5),
    ("5–10 min", 5, 10),
    ("10–20 min", 10, 20),
    ("20–40 min", 20, 40),
    ("Over 40 min", 40, 10_000),
]


def short_trips(trips: Sequence[Trip]) -> dict[str, Any]:
    how = (
        "Trips grouped by engine run time. MPG is total miles divided by total gallons."
    )
    title = "Short trips"
    usable = [t for t in trips if t.mpg is not None]
    if len(usable) < 15:
        return _learning(
            "short_trips",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=len(usable),
            need=15,
            unit="trips",
        )
    bars = []
    for label, lo, hi in _DUR_BINS:
        mpg, n = _mpg_of(t for t in usable if lo <= t.duration_s / 60 < hi)
        if n >= 3 and mpg is not None:
            bars.append((label, mpg, n))
    short_mpg, n_short = _mpg_of(t for t in usable if t.duration_s < 600)
    long_mpg, n_long = _mpg_of(t for t in usable if t.duration_s >= 1200)
    share = sum(1 for t in trips if t.duration_s < 600) / len(trips) * 100 if trips else 0
    best = max(bars, key=lambda b: b[1]) if bars else None
    chart = _bars(
        [_bar(lbl, m, n, best is not None and lbl == best[0]) for lbl, m, n in bars], "mpg"
    )
    if short_mpg is None or long_mpg is None or n_short < 3 or n_long < 3:
        headline = f"{share:.0f}% of trips are under 10 min."
        value = None
    else:
        drop = _pct(short_mpg, long_mpg)
        value = _r(abs(drop), 0)
        headline = f"Under 10 min: {short_mpg:.1f} MPG. Over 20 min: {long_mpg:.1f}."
    return _card(
        "short_trips",
        "fuel",
        title,
        "watch" if share >= 50 else "info",
        headline,
        value=value,
        value_unit=None if value is None else "% worse" if drop < 0 else "% better",
        detail=None if value is None else f"{share:.0f}% of trips are under 10 min.",
        chart=chart,
        how=how,
        sample=f"{len(usable)} trips",
    )


def idle_cost(
    trips: Sequence[Trip], idle_gs: float | None, price_per_gal: float | None
) -> dict[str, Any]:
    """trips: the last 12 months. idle_gs: typical fuel flow while stopped
    with the engine running, grams per second."""
    how = (
        "Engine time while stopped, across all trips. Fuel is from measured fuel flow, cost "
        "from the latest fill-up price."
    )
    title = "Idling"
    idle_trips = [t for t in trips if t.idle_s is not None]
    if not idle_trips or idle_gs is None:
        return _learning(
            "idle_cost",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=0,
            need=1,
            unit="drives with fuel data",
        )
    idle_h = sum(t.idle_s or 0 for t in idle_trips) / 3600
    run_h = sum(t.duration_s for t in idle_trips) / 3600
    share = idle_h / run_h * 100 if run_h else 0
    gal_h = idle_gs * 3600 / GASOLINE_G_PER_L / L_PER_GAL
    gal = idle_h * gal_h
    cost = gal * price_per_gal if price_per_gal else None
    months: dict[str, float] = defaultdict(float)
    for t in idle_trips:
        months[_month(t.start)] += (t.idle_s or 0) / 3600 * gal_h * (price_per_gal or 1)
    keys = sorted(months)[-12:]
    unit = "$" if price_per_gal else "gal"
    money = f"${cost:,.0f} of fuel ({gal:.1f} gal)" if cost is not None else f"{gal:.1f} gal"
    return _card(
        "idle_cost",
        "fuel",
        title,
        "watch" if share >= 25 else "info",
        f"{money} burned idling.",
        value=_r(cost if cost is not None else gal, 0),
        value_unit="$" if cost is not None else "gal",
        detail=(
            f"{idle_h:.1f} hours idling, {share:.0f}% of engine time. "
            f"About {gal_h:.2f} gal an hour."
        ),
        chart=_bars([_bar(_month_label(k), months[k]) for k in keys], unit),
        how=how,
        sample=f"{len(idle_trips)} trips",
    )


def best_speed(bins: dict[int, Sequence[float]]) -> dict[str, Any]:
    """bins: 5-mph band floor -> [sum of mph, sum of fuel g/s, samples],
    summed over every trip's 2-second samples."""
    how = (
        "Average speed divided by average fuel flow, in 5-mph bands."
    )
    title = "Most efficient speed"
    rows = []
    for b, (mph, gs, n) in sorted(bins.items()):
        gal_h = gs * 3600 / GASOLINE_G_PER_L / L_PER_GAL
        if n >= 50 and gal_h > 0:
            rows.append((b, mph / gal_h, int(n)))
    if len(rows) < 4:
        return _learning(
            "best_speed",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=len(rows),
            need=4,
            unit="speed bands",
        )
    cruise = [r for r in rows if r[0] >= 25] or rows
    best = max(cruise, key=lambda r: r[1])

    def label(b: int) -> str:
        return "80+" if b >= 80 else f"{b}–{b + 5}"

    fast = next((r for r in rows if r[0] == 70), rows[-1])
    detail = None
    if fast[0] > best[0]:
        detail = (
            f"At {label(fast[0])} mph: {fast[1]:.0f} MPG, "
            f"{abs(_pct(fast[1], best[1])):.0f}% less."
        )
    hours = sum(r[2] for r in rows) * 2 / 3600
    return _card(
        "best_speed",
        "fuel",
        title,
        "info",
        f"{label(best[0])} mph: {best[1]:.0f} MPG.",
        value=_r(best[1], 0),
        value_unit="mpg",
        detail=detail,
        chart=_bars([_bar(label(b), m, n, b == best[0]) for b, m, n in rows], "mpg"),
        how=how,
        sample=f"{hours:,.0f} hours of driving",
    )


def wind_rain(trips: Sequence[Trip]) -> dict[str, Any]:
    how = (
        "Calm is wind under 9 mph, windy is 16 mph and up. Wet is any rain. MPG is total "
        "miles divided by total gallons."
    )
    title = "Wind & rain"
    usable = [t for t in trips if t.mpg is not None]
    calm = [t for t in usable if t.wind_kph is not None and t.wind_kph < 15]
    windy = [t for t in usable if t.wind_kph is not None and t.wind_kph >= 25]
    dry = [t for t in usable if t.precip_mm is not None and t.precip_mm == 0]
    wet = [t for t in usable if t.precip_mm is not None and t.precip_mm > 0.2]
    bars: list[dict[str, Any]] = []
    parts: list[str] = []
    for a_lbl, a, b_lbl, b, what in (
        ("Calm", calm, "Windy", windy, "Strong wind"),
        ("Dry", dry, "Rain", wet, "Rain"),
    ):
        am, an = _mpg_of(a)
        bm, bn = _mpg_of(b)
        if an >= 5 and bn >= 5 and am and bm:
            bars += [_bar(a_lbl, am, an), _bar(b_lbl, bm, bn, True)]
            d = _pct(bm, am)
            parts.append(
                f"{what}: {abs(d):.0f}% lower MPG." if d < -2 else f"{what}: no loss."
            )
    if not bars:
        return _learning(
            "wind_rain",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=max(len(windy), len(wet)),
            need=5,
            unit="trips",
        )
    return _card(
        "wind_rain",
        "fuel",
        title,
        "info",
        " ".join(parts),
        chart=_bars(bars, "mpg"),
        how=how,
        sample=f"{len(usable)} trips",
    )


def towing(trips: Sequence[Trip]) -> dict[str, Any]:
    how = (
        "Trips marked as towing vs all others. MPG is total miles divided by total gallons."
    )
    title = "Towing"
    tow = [t for t in trips if t.towing]
    norm = [t for t in trips if not t.towing]
    tm, tn = _mpg_of(tow)
    nm, nn = _mpg_of(norm)
    if tn < 3 or not tm or not nm:
        return _learning(
            "towing",
            "fuel",
            title,
            "No towing trips to compare yet.",
            how=how,
            have=tn,
            need=3,
            unit="towing trips",
        )
    d = _pct(tm, nm)
    return _card(
        "towing",
        "fuel",
        title,
        "info",
        f"{tm:.1f} MPG towing, {nm:.1f} normally.",
        value=_r(abs(d), 0),
        value_unit="% worse" if d < 0 else "% better",
        chart=_bars([_bar("Normal", nm, nn), _bar("Towing", tm, tn, True)], "mpg"),
        how=how,
        sample=f"{tn} towing trips",
    )


# 0.25 g in kph per second. The stream is 2-second buckets, which smooths a
# real 0.3 g event to roughly this.
HARD_EVENT_KPH_S = 8.8


def hard_events(samples: Sequence[Sample]) -> tuple[int, int]:
    """(hard accelerations, hard brakes) in a time-sorted sample run, at most
    one event per 6 s so one long stop isn't counted three times."""
    acc = brk = 0
    last_a = last_b = -1e18
    prev: Sample | None = None
    for s in samples:
        if s.spd is None:
            continue
        if prev is not None and prev.spd is not None:
            dt = s.t - prev.t
            if 0 < dt <= 4:
                rate = (s.spd - prev.spd) / dt
                if rate >= HARD_EVENT_KPH_S and s.t - last_a > 6:
                    acc += 1
                    last_a = s.t
                elif rate <= -HARD_EVENT_KPH_S and s.t - last_b > 6:
                    brk += 1
                    last_b = s.t
        prev = s
    return acc, brk


def driving_style(trips: Sequence[Trip], feats: Sequence[dict[str, Any] | None]) -> dict[str, Any]:
    """feats[i]: stored features of trips[i] (hard_acc, hard_brk, n)."""
    how = (
        "Trips ranked by hard starts and stops (over about 0.25 g) per 10 miles, in three "
        "equal groups. MPG is total miles divided by total gallons."
    )
    title = "Driving style"
    rows = []
    for t, f in zip(trips, feats, strict=True):
        if t.mpg is None or t.miles < 2 or not f or f.get("n", 0) < 60:
            continue
        rows.append(((f["hard_acc"] + f["hard_brk"]) / t.miles * 10, t))
    if len(rows) < 15:
        return _learning(
            "driving_style",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=len(rows),
            need=15,
            unit="trips",
        )
    rows.sort(key=lambda r: r[0])
    k = len(rows) // 3
    groups = [
        ("Gentle", rows[:k]),
        ("Normal", rows[k : len(rows) - k]),
        ("Hard", rows[len(rows) - k :]),
    ]
    bars, stats = [], []
    for label, grp in groups:
        m, n = _mpg_of(t for _, t in grp)
        stats.append((label, m, statistics.fmean(r for r, _ in grp)))
        bars.append(_bar(label, m, n, label == "Gentle"))
    g, h = stats[0][1], stats[2][1]
    if not g or not h:
        return _learning(
            "driving_style",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=len(rows),
            need=15,
            unit="trips",
        )
    d = _pct(h, g)
    return _card(
        "driving_style",
        "fuel",
        title,
        "info",
        f"Gentle trips: {g:.1f} MPG. Hard trips: {h:.1f}.",
        value=_r(abs(d), 0),
        value_unit="% gap",
        detail=(
            f"Hard starts and stops per 10 mi: {stats[0][2]:.1f} gentle, "
            f"{stats[2][2]:.1f} hard."
        ),
        chart=_bars(bars, "mpg"),
        how=how,
        sample=f"{len(rows)} trips",
    )


def cylinder_mode(trips: Sequence[Trip], feats: Sequence[dict[str, Any] | None]) -> dict[str, Any]:
    """feats[i]["cyl"]: {band: [moving samples, samples on 3 cylinders]}."""
    how = (
        "Share of moving time on 3 of 6 cylinders, by road type. The engine shuts off half "
        "its cylinders at light, steady load."
    )
    title = "3-cylinder cruising"
    bands: dict[str, list[int]] = {"City": [0, 0], "Suburban": [0, 0], "Highway": [0, 0]}
    pairs = []
    for t, f in zip(trips, feats, strict=True):
        cyl = (f or {}).get("cyl")
        if not cyl:
            continue
        n = n3 = 0
        for band, (bn, b3) in cyl.items():
            bands.setdefault(band, [0, 0])
            bands[band][0] += bn
            bands[band][1] += b3
            n += bn
            n3 += b3
        if t.mpg is not None and n >= 60:
            pairs.append((n3 / n, t))
    moving = sum(v[0] for v in bands.values())
    if moving < 300:
        return _learning(
            "cylinder_mode",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=moving * 2 // 60,
            need=10,
            unit="minutes",
        )
    share = sum(v[1] for v in bands.values()) / moving * 100
    bars = [_bar(b, v[1] / v[0] * 100, v[0]) for b, v in bands.items() if v[0] >= 30]
    detail = None
    if len(pairs) >= 8:
        pairs.sort(key=lambda p: p[0])
        half = len(pairs) // 2
        lo_m, _ = _mpg_of(t for _, t in pairs[:half])
        hi_m, _ = _mpg_of(t for _, t in pairs[half:])
        if lo_m and hi_m:
            detail = f"More 3-cylinder time: {hi_m:.1f} MPG. Less: {lo_m:.1f}."
    else:
        detail = f"MPG comparison: {len(pairs)} of 8 trips."
    return _card(
        "cylinder_mode",
        "fuel",
        title,
        "info",
        f"On 3 cylinders {share:.0f}% of driving time.",
        value=_r(share, 0),
        value_unit="% of driving",
        detail=detail,
        chart=_bars(bars, "%"),
        how=how,
        sample=f"{moving * 2 / 3600:.1f} hours of driving",
    )


def tire_pressure_mpg(trips: Sequence[Trip], trip_psi_below: dict[int, float]) -> dict[str, Any]:
    """trip_psi_below: trip index -> average psi below the door placard
    during that trip (negative = above placard)."""
    how = (
        "Average of the four tires vs the door placard, per trip. MPG compared between softer "
        "and firmer trips."
    )
    title = "Tire pressure vs MPG"
    pairs = [
        (trip_psi_below[i], t)
        for i, t in enumerate(trips)
        if i in trip_psi_below and t.mpg is not None
    ]
    if len(pairs) < 10:
        return _learning(
            "tire_pressure_mpg",
            "fuel",
            title,
            "Not enough data yet.",
            how=how,
            have=len(pairs),
            need=10,
            unit="trips",
        )
    pairs.sort(key=lambda p: p[0])
    half = len(pairs) // 2
    firm, soft = pairs[:half], pairs[half:]
    fm, fn = _mpg_of(t for _, t in firm)
    sm, sn = _mpg_of(t for _, t in soft)
    spread = statistics.fmean(p for p, _ in soft) - statistics.fmean(p for p, _ in firm)
    if not fm or not sm or spread < 1:
        return _card(
            "tire_pressure_mpg",
            "fuel",
            title,
            "info",
            "Pressure was steady, nothing to compare.",
            how=how,
            sample=f"{len(pairs)} trips",
        )
    d = _pct(sm, fm)
    return _card(
        "tire_pressure_mpg",
        "fuel",
        title,
        "info",
        f"Tires {spread:.1f} psi lower: {sm:.1f} MPG vs {fm:.1f}.",
        value=_r(abs(d), 0),
        value_unit="% gap",
        chart=_bars([_bar("Firmer", fm, fn), _bar("Softer", sm, sn, True)], "mpg"),
        how=how,
        sample=f"{len(pairs)} trips",
    )


# ── engine health ──────────────────────────────────────────────────────


def _combine(meds: Iterable[Sequence[float] | None]) -> tuple[float, int] | None:
    """Count-weighted mean of stored [median, count] pairs."""
    tot = n = 0.0
    for m in meds:
        if m and m[1]:
            tot += m[0] * m[1]
            n += m[1]
    return (tot / n, int(n)) if n else None


def fuel_trim_split(days: Sequence[dict[str, Any]]) -> dict[str, Any]:
    """days: stored day features for the window (last 30 days)."""
    how = (
        "Fuel the computer adds (+) or removes (−) to hold the right mixture. Short- plus "
        "long-term trim, per bank, at warm idle and steady cruise. Within ±5% is healthy."
    )
    title = "Fuel mixture"
    keys = ["1idle", "1cruise", "2idle", "2cruise"]
    comb = {k: _combine((d.get("trim") or {}).get(k) for d in days) for k in keys}
    if any(comb[k] is None or comb[k][1] < 50 for k in keys):  # type: ignore[index]
        have = min((comb[k][1] if comb[k] else 0) for k in keys)  # type: ignore[index]
        return _learning(
            "fuel_trim_split",
            "engine",
            title,
            "Not enough data yet.",
            how=how,
            have=have,
            need=50,
            unit="readings",
        )
    v = {k: comb[k][0] for k in keys}  # type: ignore[index]
    worst = max(abs(x) for x in v.values())
    status = "good" if worst <= 5 else "watch" if worst <= 10 else "bad"
    idle = max(v["1idle"], v["2idle"])
    cruise = max(v["1cruise"], v["2cruise"])
    if idle > 5 and idle > cruise + 4:
        headline = "Fuel trim is highest at idle."
    elif cruise > 5 and cruise > idle + 4:
        headline = "Fuel trim is highest under load."
    elif min(v.values()) < -5:
        headline = "Fuel trim is negative (running rich)."
    elif worst > 5:
        headline = "Fuel trim is slightly high."
    else:
        headline = "Fuel trim is normal."
    labels = {
        "1idle": "Left idle",
        "1cruise": "Left cruise",
        "2idle": "Right idle",
        "2cruise": "Right cruise",
    }
    n_total = sum(comb[k][1] for k in keys)  # type: ignore[index]
    return _card(
        "fuel_trim_split",
        "engine",
        title,
        status,
        headline,
        value=_r(worst, 1),
        value_unit="% max correction",
        chart=_bars(
            [_bar(labels[k], v[k], comb[k][1], abs(v[k]) == worst) for k in keys],
            "%",  # type: ignore[index]
            band={"lo": -5, "hi": 5, "label": "Healthy ±5%"},
        ),
        how=how,
        sample=f"{n_total:,} readings",
    )


def bank_balance(daily: dict[str, dict[str, float]]) -> dict[str, Any]:
    """daily: metric -> {YYYY-MM-DD: avg}. Uses ltft_b1/ltft_b2 and
    catalyst_temp_b1/catalyst_temp_b2."""
    how = (
        "Long-term fuel trim and catalytic-converter temperature of each bank, averaged per "
        "day. Healthy banks match."
    )
    title = "Left vs right bank"
    b1, b2 = daily.get("ltft_b1", {}), daily.get("ltft_b2", {})
    days = sorted(set(b1) & set(b2))
    if len(days) < 5:
        return _learning(
            "bank_balance",
            "engine",
            title,
            "Not enough data yet.",
            how=how,
            have=len(days),
            need=5,
            unit="days",
        )
    recent = days[-14:]
    diff = statistics.fmean(b1[d] - b2[d] for d in recent)
    c1, c2 = daily.get("catalyst_temp_b1", {}), daily.get("catalyst_temp_b2", {})
    cdays = sorted(set(c1) & set(c2))[-14:]
    cat_diff_f = statistics.fmean(c1[d] - c2[d] for d in cdays) * 9 / 5 if cdays else None
    status = "good"
    if abs(diff) > 8 or (cat_diff_f is not None and abs(cat_diff_f) > 150):
        status = "bad"
    elif abs(diff) > 4 or (cat_diff_f is not None and abs(cat_diff_f) > 90):
        status = "watch"
    side = "left" if diff > 0 else "right"
    if status == "good":
        headline = "Both banks match."
    else:
        headline = (
            f"The {side} bank has {abs(diff):.1f}% more fuel correction."
        )
    detail = f"Fuel trim {abs(diff):.1f}% apart"
    if cat_diff_f is not None:
        detail += f", catalytic converters {abs(cat_diff_f):.0f} °F apart"
    detail += "."
    return _card(
        "bank_balance",
        "engine",
        title,
        status,
        headline,
        detail=detail,
        value=_r(abs(diff), 1),
        value_unit="% apart",
        chart=_lines(
            [
                {"name": "Left (bank 1)", "points": [[_day_ms(d), round(b1[d], 1)] for d in days]},
                {"name": "Right (bank 2)", "points": [[_day_ms(d), round(b2[d], 1)] for d in days]},
            ],
            "%",
            band={"lo": -5, "hi": 5, "label": "Healthy ±5%"},
        ),
        how=how,
        sample=f"{len(days)} days",
    )


def volumetric_efficiency(s: Sample) -> float | None:
    """Measured airflow / what a 3.5 L engine would draw at this rpm,
    manifold pressure and intake temperature, in %."""
    if s.maf is None or s.rpm is None or s.map is None or s.iat is None or s.rpm <= 0:
        return None
    rho = s.map * 1000 / (287.05 * (s.iat + 273.15))  # kg/m^3
    theo_g_s = s.rpm / 120 * DISPLACEMENT_L / 1000 * rho * 1000
    return s.maf / theo_g_s * 100 if theo_g_s > 0 else None


# 14 recent days plus 5 earlier ones to compare them with.
TREND_MIN_DAYS = 19


def _baseline_trend(
    daily: dict[str, float], *, base_days: int = 30, recent_days: int = 14
) -> tuple[float, float, float] | None:
    """(baseline, recent, change %) from a {day: value} series: median of the
    first base_days of data vs the last recent_days."""
    days = sorted(daily)
    if len(days) < TREND_MIN_DAYS:
        return None
    t0 = datetime.strptime(days[0], "%Y-%m-%d")
    # The two periods never share a day: a car with 14 days of data would
    # otherwise be compared with itself and always read "unchanged".
    base = [
        daily[d]
        for d in days[:-recent_days]
        if (datetime.strptime(d, "%Y-%m-%d") - t0).days < base_days
    ]
    recent = [daily[d] for d in days[-recent_days:]]
    b, r = statistics.median(base), statistics.median(recent)
    return b, r, _pct(r, b)


def airflow(daily: dict[str, float]) -> dict[str, Any]:
    """daily: day -> median breathing efficiency (%), all days with enough
    moderate-load samples."""
    how = (
        "Measured air vs expected air at moderate load (2,000–3,500 rpm, firm throttle, all "
        "cylinders). First month vs last two weeks."
    )
    title = "Engine breathing"
    trend = _baseline_trend(daily)
    if trend is None:
        return _learning(
            "airflow",
            "engine",
            title,
            "Not enough data yet.",
            how=how,
            have=len(daily),
            need=TREND_MIN_DAYS,
            unit="days",
        )
    base, recent, change = trend
    status = "good" if change > -6 else "watch" if change > -10 else "bad"
    headline = (
        "Airflow is unchanged."
        if abs(change) < 3
        else f"Airflow is {abs(change):.0f}% {'lower' if change < 0 else 'higher'} than at first."
    )
    days = sorted(daily)
    return _card(
        "airflow",
        "engine",
        title,
        status,
        headline,
        value=_r(recent, 0),
        value_unit="% efficiency",
        detail=f"{base:.0f}% at first, {recent:.0f}% now.",
        chart=_lines(
            [{"name": "Efficiency", "points": [[_day_ms(d), round(daily[d], 1)] for d in days]}],
            "%",
            ref={"value": round(base, 1), "label": "Starting level"},
        ),
        how=how,
        sample=f"{len(days)} days",
    )


def fuel_pressure(daily: dict[str, float]) -> dict[str, Any]:
    """daily: day -> median rail pressure (psi) at 60 %+ load."""
    how = (
        "Daily median rail pressure at 60% engine load or more. First month vs last two "
        "weeks."
    )
    title = "Fuel pump"
    trend = _baseline_trend(daily)
    if trend is None:
        return _learning(
            "fuel_pressure",
            "engine",
            title,
            "Not enough data yet.",
            how=how,
            have=len(daily),
            need=TREND_MIN_DAYS,
            unit="days",
        )
    base, recent, change = trend
    status = "good" if change > -10 else "watch" if change > -20 else "bad"
    days = sorted(daily)
    return _card(
        "fuel_pressure",
        "engine",
        title,
        status,
        (
            f"{recent:,.0f} psi under load, unchanged."
            if abs(change) < 5
            else f"{recent:,.0f} psi under load, {abs(change):.0f}% "
            f"{'lower' if change < 0 else 'higher'} than at first."
        ),
        value=_r(recent, 0),
        value_unit="psi",
        chart=_lines(
            [{"name": "Rail pressure", "points": [[_day_ms(d), round(daily[d])] for d in days]}],
            "psi",
            ref={"value": round(base), "label": "Starting level"},
        ),
        how=how,
        sample=f"{len(days)} days",
    )


def _soc_label(v: float) -> str:
    if v >= 12.6:
        return "fully charged"
    if v >= 12.4:
        return "about 75% charged"
    if v >= 12.2:
        return "about half charged"
    return "low"


def battery(per_day: dict[str, float], running_v: float | None) -> dict[str, Any]:
    """per_day: day -> median resting voltage (engine off). The verdict uses
    the last 14 days; the chart and trend use all of them."""
    how = (
        "Voltage while parked, last 14 days. 12.6 V is full, 12.4 V about 75%, 12.2 V about "
        "half."
    )
    title = "Battery"
    if len(per_day) < 5:
        return _learning(
            "battery",
            "engine",
            title,
            "Not enough data yet.",
            how=how,
            have=len(per_day),
            need=5,
            unit="days",
        )
    days = sorted(per_day)
    recent = statistics.median(per_day[d] for d in days[-14:])
    status = "good" if recent >= 12.4 else "watch" if recent >= 12.0 else "bad"
    slope = slope_per_day([(_day_ms(d) / 1000, per_day[d]) for d in days])
    detail = None
    if slope is not None and len(days) >= 30:
        per_month = slope * 30
        detail = f"Trend: {per_month:+.2f} V a month."
    if running_v:
        detail = (detail + " " if detail else "") + (
            f"{running_v:.1f} V while driving."
        )
    return _card(
        "battery",
        "engine",
        title,
        status,
        f"{recent:.2f} V at rest, {_soc_label(recent)}.",
        value=_r(recent, 2),
        value_unit="V",
        detail=detail,
        chart=_lines(
            [
                {
                    "name": "Resting voltage",
                    "points": [[_day_ms(d), round(per_day[d], 2)] for d in days],
                }
            ],
            "V",
            band={"lo": 12.4, "hi": 12.8, "label": "Healthy"},
        ),
        how=how,
        sample=f"{len(days)} days",
    )


def warmup(
    trips: Sequence[Trip], feats: Sequence[dict[str, Any] | None], recent_since: float
) -> dict[str, Any]:
    """Warm-up time from every cold start; running temperature (the
    verdict) from trips since ``recent_since`` (epoch s)."""
    how = (
        "Time from a cold start (coolant under 104 °F) to 176 °F. Status uses coolant "
        "temperature in steady driving, last 30 days."
    )
    title = "Warm-up & cooling"
    pts: list[list[float]] = []
    mins: list[float] = []
    recent: list[Sequence[float]] = []
    for t, f in zip(trips, feats, strict=True):
        if not f:
            continue
        m = f.get("warmup_min")
        if m is not None:
            mins.append(m)
            if t.temp_c is not None:
                pts.append([round(c_to_f(t.temp_c)), round(m, 1)])
        if f.get("cruise_ect") and t.start >= recent_since:
            recent.append(f["cruise_ect"])
    run = _combine(recent)
    if len(mins) < 5 or run is None or run[1] < 100:
        return _learning(
            "warmup",
            "engine",
            title,
            "Not enough data yet.",
            how=how,
            have=len(mins),
            need=5,
            unit="cold starts",
        )
    med = statistics.median(mins)
    run_f = c_to_f(run[0])
    if run_f < 176:
        status, headline = (
            "watch",
            f"Runs at {run_f:.0f} °F, below 176 °F.",
        )
    elif run_f > 220:
        status, headline = (
            "bad",
            f"Runs hot: {run_f:.0f} °F in steady driving.",
        )
    else:
        status, headline = (
            "good",
            f"Warms up in about {med:.0f} min, runs at {run_f:.0f} °F.",
        )
    return _card(
        "warmup",
        "engine",
        title,
        status,
        headline,
        value=_r(med, 0),
        value_unit="min warm-up",
        chart={"kind": "points", "x_unit": "°F outside", "y_unit": "min to warm", "points": pts}
        if len(pts) >= 3
        else None,
        how=how,
        sample=f"{len(mins)} cold starts",
    )


def misfires(daily_max: dict[int, dict[str, float]]) -> dict[str, Any]:
    """daily_max: cylinder (1-6) -> {day: max counter that day}."""
    how = (
        "The engine's own misfire counts, added up per cylinder. A few scattered misfires are "
        "normal."
    )
    title = "Misfires"
    days = {d for per in daily_max.values() for d in per}
    if len(days) < 3:
        return _learning(
            "misfires",
            "engine",
            title,
            "Not enough data yet.",
            how=how,
            have=len(days),
            need=3,
            unit="days",
        )
    totals = {c: sum(daily_max.get(c, {}).values()) for c in range(1, 7)}
    total = sum(totals.values())
    worst = max(totals, key=lambda c: totals[c])
    others = statistics.fmean(v for c, v in totals.items() if c != worst)
    if total == 0:
        status, headline = "good", "No misfires."
    elif totals[worst] >= 20 and totals[worst] > 4 * max(others, 1):
        status, headline = (
            "watch",
            f"Cylinder {worst} stands out: {totals[worst]:.0f} misfires.",
        )
    else:
        status, headline = (
            "good",
            f"{total:.0f} misfires, spread across cylinders.",
        )
    return _card(
        "misfires",
        "engine",
        title,
        status,
        headline,
        value=total,
        value_unit="misfires",
        chart=_bars(
            [_bar(f"Cyl {c}", totals[c], 0, status == "watch" and c == worst) for c in range(1, 7)],
            "count",
        ),
        how=how,
        sample=f"{len(days)} days",
    )


_ATF_BINS = [
    ("Under 140°F", -999, 140),
    ("140–175°F", 140, 175),
    ("175–200°F", 175, 200),
    ("200–220°F", 200, 220),
    ("Over 220°F", 220, 999),
]


def transmission(peak_f: float | None, bins: Sequence[int]) -> dict[str, Any]:
    """bins: reading counts per _ATF_BINS range, summed over every day."""
    how = (
        "Share of time in each temperature range. Fluid life halves for roughly every 20 °F "
        "above 175 °F."
    )
    title = "Transmission fluid"
    total = sum(bins)
    if total < 100 or peak_f is None:
        return _learning(
            "transmission",
            "engine",
            title,
            "Not enough data yet.",
            how=how,
            have=total,
            need=100,
            unit="readings",
        )
    hot = bins[-1] / total * 100
    bars = [
        _bar(lbl, c / total * 100, c, lo >= 200)
        for (lbl, lo, _), c in zip(_ATF_BINS, bins, strict=True)
    ]
    status = "bad" if hot > 5 else "watch" if peak_f >= 230 else "good"
    headline = (
        f"Peaked at {peak_f:.0f} °F."
        if status == "good"
        else f"Peaked at {peak_f:.0f} °F, above 220 °F {hot:.0f}% of the time."
    )
    return _card(
        "transmission",
        "engine",
        title,
        status,
        headline,
        value=_r(peak_f, 0),
        value_unit="°F peak",
        chart=_bars(bars, "% of time"),
        how=how,
        sample=f"{total:,} readings",
    )


# ── tires & brakes ─────────────────────────────────────────────────────

TIRE_REF_C = 20.0  # 68 °F, the temperature pressures are corrected to


def compensated_psi(pressure_kpa: float, tire_c: float) -> float:
    """Gauge pressure the tire would read at 68 °F (gas law on absolute
    pressure), in psi. Separates a real leak from cold weather."""
    abs_kpa = (pressure_kpa + ATM_KPA) * (TIRE_REF_C + 273.15) / (tire_c + 273.15)
    return (abs_kpa - ATM_KPA) * PSI_PER_KPA


# A rise of this much (temperature-corrected) between consecutive hourly
# medians is air being added, not weather: the correction already removes
# the warm-up from driving.
TIRE_AIR_ADDED_PSI = 2.0
_CORNER_NAMES = {"fl": "Front left", "fr": "Front right", "rl": "Rear left", "rr": "Rear right"}
_CORNER_SHORT = {"fl": "FL", "fr": "FR", "rl": "RL", "rr": "RR"}


def _days_txt(days: float) -> str:
    n = max(1, round(days))
    return f"{n} day{'s' if n != 1 else ''} of readings"


def leak_segments(
    hourly: Sequence[tuple[float, float]],
) -> tuple[list[dict[str, Any]], list[float]]:
    """Split a corner's corrected hourly series at air-ups. Returns
    (segments, air_added_times); each segment with >= 12 h span and >= 3
    points carries ``psi_per_day`` (least squares)."""
    segs: list[list[tuple[float, float]]] = [[]]
    airups: list[float] = []
    for i, (t, v) in enumerate(hourly):
        if i and v - hourly[i - 1][1] >= TIRE_AIR_ADDED_PSI:
            segs.append([])
            airups.append(t)
        segs[-1].append((t, v))
    out = []
    for seg in segs:
        if len(seg) >= 3 and seg[-1][0] - seg[0][0] >= 12 * 3600:
            out.append({"start": seg[0][0], "end": seg[-1][0], "psi_per_day": slope_per_day(seg)})
    return out, airups


def _rate_txt(per_day: float) -> str:
    per_day = abs(per_day)
    return f"{per_day:.1f} psi a day" if per_day >= 1 else f"{per_day * 7:.1f} psi a week"


def leaking_corners(
    hourly: dict[str, Sequence[tuple[float, float]]],
    leak_psi_week: float,
) -> tuple[dict[str, tuple[float, float | None]], bool]:
    """The one slow-leak rule, used by the Slow-leak check card AND by
    /analytics/tires (the web's tire tile), so the two can never name
    different tires. 2026-12-02: they did (web RR from a raw 90-day cold
    trend that ignored air-ups, phone FR from this rule).

    hourly: corner -> [(epoch s, psi corrected to 68 °F)], ascending.
    Judges the last 30 days before the newest reading. A corner leaks when
    the slope of its most recent measurable segment (between air-ups) is at
    or below ``leak_psi_week``. Returns ({corner: (psi_per_day, air_added_at
    or None)}, whether any corner had a measurable segment)."""
    if not hourly:
        return {}, False
    cutoff = max(h[-1][0] for h in hourly.values() if h) - 30 * 86400
    leaks: dict[str, tuple[float, float | None]] = {}
    any_seg = False
    for c, h in hourly.items():
        segs, airups = leak_segments([p for p in h if p[0] >= cutoff])
        if not segs:
            continue
        any_seg = True
        last = segs[-1]
        rate = last["psi_per_day"]
        if rate is not None and rate * 7 <= leak_psi_week:
            topped = [a for a in airups if a > last["end"]]
            leaks[c] = (rate, topped[-1] if topped else None)
    return leaks, any_seg


def tire_leak(
    hourly: dict[str, Sequence[Sequence[float]]],
    placard_kpa: float | None,
    leak_psi_week: float,
) -> dict[str, Any]:
    """hourly: corner -> [(epoch s, psi corrected to 68 °F)], the last 30 days."""
    how = (
        "Pressure corrected to 68 °F, about 1 psi per 10 °F. The rate is measured between "
        "times air was added."
    )
    title = "Slow leak"
    hourly = {c: [(float(t), float(v)) for t, v in h] for c, h in hourly.items() if h}
    if not hourly:
        return _learning(
            "tire_leak",
            "tires",
            title,
            "Not enough data yet.",
            how=how,
            have=0,
            need=7,
            unit="days",
        )
    cutoff = max(h[-1][0] for h in hourly.values()) - 30 * 86400
    series = [
        {
            "name": _CORNER_SHORT.get(c, c),
            "points": [[int(t * 1000), round(v, 1)] for t, v in h if t >= cutoff],
        }
        for c, h in sorted(
            hourly.items(),
            key=lambda kv: list(_CORNER_NAMES).index(kv[0]) if kv[0] in _CORNER_NAMES else 9,
        )
    ]
    ref = (
        {"value": round(placard_kpa * PSI_PER_KPA, 1), "label": "Door placard"}
        if placard_kpa
        else None
    )
    chart = _lines(series, "psi at 68°F", ref=ref)
    now_txt = ", ".join(f"{_CORNER_SHORT.get(c, c)} {h[-1][1]:.1f}" for c, h in hourly.items())
    detail_now = f"At 68 °F: {now_txt} psi."
    # Worst leak per corner: its most recent measurable segment, plus whether
    # air has been added since.
    found, any_seg = leaking_corners(hourly, leak_psi_week)
    leaks = [(rate, c, topped) for c, (rate, topped) in found.items()]
    span_days = (
        max(h[-1][0] for h in hourly.values()) - min(h[0][0] for h in hourly.values())
    ) / 86400
    if leaks:
        rate, c, topped = min(leaks)
        status = "bad" if rate <= -1.0 or rate * 7 <= 2 * leak_psi_week else "watch"
        if topped is not None:
            when = datetime.fromtimestamp(topped, UTC).strftime("%b %-d")
            headline = (
                f"{_CORNER_NAMES[c]} lost {_rate_txt(rate)}. Air added {when}."
            )
        else:
            headline = (
                f"{_CORNER_NAMES[c]} is losing {_rate_txt(rate)}."
            )
        # Name every flagged tire, the same set the web's tire tile lists.
        others = sorted((x for x in leaks if x[1] != c), key=lambda x: x[0])
        if others:
            headline += " Also " + ", ".join(
                f"{_CORNER_SHORT.get(oc, oc)} ({_rate_txt(orate)})" for orate, oc, _ in others
            ) + "."
        return _card(
            "tire_leak",
            "tires",
            title,
            status,
            headline,
            value=_r(rate, 1) if rate <= -1 else _r(rate * 7, 1),
            value_unit="psi/day" if rate <= -1 else "psi/week",
            detail=detail_now,
            chart=chart,
            how=how,
            sample=_days_txt(span_days),
        )
    if not any_seg or span_days < 7:
        return _learning(
            "tire_leak",
            "tires",
            title,
            "No leak so far.",
            how=how,
            have=span_days,
            need=7,
            unit="days",
            detail=detail_now,
            chart=chart,
        )
    return _card(
        "tire_leak",
        "tires",
        title,
        "good",
        "No slow leaks.",
        detail=detail_now,
        chart=chart,
        how=how,
        sample=_days_txt(span_days),
    )


def speedometer(monthly: dict[str, tuple[float, int]]) -> dict[str, Any]:
    """monthly: YYYY-MM -> (OBD speed / GPS speed ratio, paired samples)."""
    how = (
        "Car speed vs GPS at steady speeds over 30 mph, by month. Worn tires read higher: "
        "about 2–3% from new to bald. This is not the dash needle."
    )
    title = "Wheel speed & tread"
    good = {m: r for m, (r, n) in monthly.items() if n >= 200}
    if len(good) < 1:
        return _learning(
            "speedometer",
            "tires",
            title,
            "Not enough data yet.",
            how=how,
            have=0,
            need=1,
            unit="months",
        )
    months = sorted(good)
    now = good[months[-1]]
    err = (now - 1) * 100
    headline = (
        f"Reads {abs(err):.1f}% {'above' if err > 0 else 'below'} GPS"
    )
    detail = None
    if len(months) >= 3:
        drift = (now - good[months[0]]) * 100
        if abs(drift) < 0.3:
            headline += f", unchanged since {_month_label(months[0])}."
        else:
            headline += f", {abs(drift):.1f} points {'higher' if drift > 0 else 'lower'} than in {_month_label(months[0])}."
    else:
        headline += "."
    return _card(
        "speedometer",
        "tires",
        title,
        "info",
        headline,
        value=_r(err, 1),
        value_unit="% vs GPS",
        detail=detail,
        chart=_lines(
            [
                {
                    "name": "Car vs GPS",
                    "points": [[_day_ms(m + "-15"), round((good[m] - 1) * 100, 2)] for m in months],
                }
            ],
            "%",
            ref={"value": 0, "label": "GPS"},
        ),
        how=how,
        sample=f"{len(months)} months",
    )


def braking(
    trips: Sequence[Trip],
    feats: Sequence[dict[str, Any] | None],
    last_brake_service: tuple[str, float] | None,
    odo_mi: float | None,
) -> dict[str, Any]:
    how = (
        "Hard stops (over about 0.25 g) per 100 miles, by month."
    )
    title = "Braking"
    months: dict[str, list[float]] = defaultdict(lambda: [0.0, 0.0])
    total_b = 0
    total_mi = 0.0
    for t, f in zip(trips, feats, strict=True):
        if not f or f.get("n", 0) < 30 or t.miles < 1:
            continue
        b = f["hard_brk"]
        months[_month(t.start)][0] += b
        months[_month(t.start)][1] += t.miles
        total_b += b
        total_mi += t.miles
    if total_mi < 50:
        return _learning(
            "braking",
            "tires",
            title,
            "Not enough data yet.",
            how=how,
            have=total_mi,
            need=50,
            unit="miles",
        )
    rate = total_b / total_mi * 100
    keys = [k for k in sorted(months) if months[k][1] >= 20][-12:]
    detail = "No brake service logged."
    if last_brake_service is not None:
        date_s, at_mi = last_brake_service
        detail = f"Last brake service: {date_s}"
        if odo_mi is not None and at_mi:
            detail += f", {odo_mi - at_mi:,.0f} mi ago"
        detail += "."
    return _card(
        "braking",
        "tires",
        title,
        "info",
        f"{rate:.1f} hard stops per 100 miles.",
        value=_r(rate, 1),
        value_unit="per 100 mi",
        detail=detail,
        chart=_bars(
            [_bar(_month_label(k), months[k][0] / months[k][1] * 100) for k in keys], "per 100 mi"
        ),
        how=how,
        sample=f"{total_mi:,.0f} miles",
    )


# ── cost ───────────────────────────────────────────────────────────────


@dataclass(slots=True)
class Fill:
    t: float
    gallons: float
    price: float  # $/gal
    market: float | None  # US average $/gal that week


def price_vs_market(fills: Sequence[Fill]) -> dict[str, Any]:
    how = (
        "Price per gallon vs the national average for regular that week (EIA), times gallons "
        "bought."
    )
    title = "Price vs US average"
    rows = [f for f in fills if f.market]
    if len(rows) < 3:
        return _learning(
            "price_vs_market",
            "cost",
            title,
            "Not enough data yet.",
            how=how,
            have=len(rows),
            need=3,
            unit="fill-ups",
        )
    diff = statistics.fmean(f.price - f.market for f in rows)  # type: ignore[operator]
    total = sum((f.price - f.market) * f.gallons for f in rows)  # type: ignore[operator]
    cents = abs(diff) * 100
    if abs(diff) < 0.02:
        headline = "Within 2¢/gal of US average."
    elif diff < 0:
        headline = (
            f"{cents:.0f}¢/gal below US average. ${abs(total):,.0f} saved."
        )
    else:
        headline = f"{cents:.0f}¢/gal above US average. ${total:,.0f} extra."
    return _card(
        "price_vs_market",
        "cost",
        title,
        "good" if diff <= 0 else "info",
        headline,
        value=_r(diff * 100, 0),
        value_unit="¢/gal vs average",
        chart=_lines(
            [
                {
                    "name": "Price paid",
                    "points": [[int(f.t * 1000), round(f.price, 2)] for f in rows],
                },
                {
                    "name": "US average",
                    "points": [[int(f.t * 1000), round(f.market, 2)] for f in rows],
                },
            ],  # type: ignore[arg-type]
            "$/gal",
        ),
        how=how,
        sample=f"{len(rows)} fill-ups",
    )


_WEEKDAYS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]
_WEEKDAY_NAMES = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]


def fill_day(fills: Sequence[Fill], tz: Any) -> dict[str, Any]:
    how = (
        "Price vs that week's US average, by weekday. Below zero is cheaper than usual."
    )
    title = "Best day to fill up"
    rows = [f for f in fills if f.market]
    if len(rows) < 15:
        return _learning(
            "fill_day",
            "cost",
            title,
            "Not enough data yet.",
            how=how,
            have=len(rows),
            need=15,
            unit="fill-ups",
        )
    overall = statistics.fmean(f.price - f.market for f in rows)  # type: ignore[operator]
    by: dict[int, list[float]] = defaultdict(list)
    for f in rows:
        by[datetime.fromtimestamp(f.t, tz).weekday()].append(f.price - f.market - overall)  # type: ignore[operator]
    days = [(d, statistics.fmean(v) * 100, len(v)) for d, v in sorted(by.items()) if len(v) >= 2]
    if len(days) < 3:
        return _learning(
            "fill_day",
            "cost",
            title,
            "Not enough data yet.",
            how=how,
            have=len(days),
            need=3,
            unit="weekdays",
        )
    best = min(days, key=lambda r: r[1])
    worst = max(days, key=lambda r: r[1])
    spread = worst[1] - best[1]
    headline = (
        f"{_WEEKDAY_NAMES[best[0]]} is cheapest, {abs(best[1]):.0f}¢/gal below usual."
        if spread >= 3
        else "No weekday is clearly cheaper."
    )
    return _card(
        "fill_day",
        "cost",
        title,
        "info",
        headline,
        value=_r(spread, 0),
        value_unit="¢ spread",
        detail=f"{_WEEKDAY_NAMES[worst[0]]} is the priciest ({worst[1]:+.0f}¢)."
        if spread >= 3
        else None,
        chart=_bars([_bar(_WEEKDAYS[d], c, n, d == best[0]) for d, c, n in days], "¢ vs usual"),
        how=how,
        sample=f"{len(rows)} fill-ups",
    )


def cost_per_mile(trips: Sequence[Trip], price_per_gal: float | None) -> dict[str, Any]:
    how = (
        "MPG per trip type at the latest fill-up price. City averages under 35 mph, highway "
        "55 mph and up."
    )
    title = "Fuel cost per mile"
    if not price_per_gal:
        return _learning(
            "cost_per_mile",
            "cost",
            title,
            "Not enough data yet.",
            how=how,
            have=0,
            need=1,
            unit="fill-ups",
        )
    usable = [t for t in trips if t.mpg is not None and t.avg_kph is not None]
    groups = [
        ("Short (<10 min)", [t for t in usable if t.duration_s < 600]),
        ("City", [t for t in usable if t.duration_s >= 600 and t.avg_kph < 56]),  # type: ignore[operator]
        ("Suburban", [t for t in usable if t.duration_s >= 600 and 56 <= t.avg_kph < 88]),  # type: ignore[operator]
        ("Highway", [t for t in usable if t.duration_s >= 600 and t.avg_kph >= 88]),
    ]  # type: ignore[operator]
    rows = []
    for label, grp in groups:
        m, n = _mpg_of(grp)
        if m and n >= 3:
            rows.append((label, price_per_gal / m * 100, n))
    if len(rows) < 2:
        return _learning(
            "cost_per_mile",
            "cost",
            title,
            "Not enough data yet.",
            how=how,
            have=len(rows),
            need=2,
            unit="trip types",
        )
    cheap = min(rows, key=lambda r: r[1])
    dear = max(rows, key=lambda r: r[1])
    return _card(
        "cost_per_mile",
        "cost",
        title,
        "info",
        f"{dear[0].split(' ')[0]} trips: {dear[1]:.0f}¢ a mile. "
        f"{cheap[0].split(' ')[0]}: {cheap[1]:.0f}¢.",
        value=_r(dear[1] - cheap[1], 0),
        value_unit="¢/mi gap",
        detail=f"At ${price_per_gal:.2f}/gal.",
        chart=_bars([_bar(lbl, c, n, lbl == cheap[0]) for lbl, c, n in rows], "¢/mi"),
        how=how,
        sample=f"{len(usable)} trips",
    )


# The data each card looks at. Relationships ("does X move Y") use everything
# -- more trips, steadier answer, and they don't go stale. Health checks
# ("is something wrong now") judge recent data so an old problem doesn't
# linger and a new one isn't diluted. Money uses a fixed 12 months.
WINDOW_ALL = "All data"
WINDOW_12M = "Last 12 months"
WINDOW_30D = "Last 30 days"
WINDOW_14D = "Last 14 days"
WINDOWS: dict[str, str] = {
    "cold_weather": WINDOW_ALL,
    "short_trips": WINDOW_ALL,
    "idle_cost": WINDOW_12M,
    "best_speed": WINDOW_ALL,
    "driving_style": WINDOW_ALL,
    "cylinder_mode": WINDOW_ALL,
    "wind_rain": WINDOW_ALL,
    "tire_pressure_mpg": WINDOW_ALL,
    "towing": WINDOW_ALL,
    "fuel_trim_split": WINDOW_30D,
    "bank_balance": WINDOW_14D,
    "airflow": "First month vs last 14 days",
    "fuel_pressure": "First month vs last 14 days",
    "battery": WINDOW_14D,
    "warmup": WINDOW_ALL,
    "misfires": WINDOW_30D,
    "transmission": WINDOW_ALL,
    "tire_leak": WINDOW_30D,
    "speedometer": WINDOW_ALL,
    "braking": WINDOW_ALL,
    "price_vs_market": WINDOW_12M,
    "fill_day": WINDOW_ALL,
    "cost_per_mile": WINDOW_ALL,
}


def order_cards(cards: list[dict[str, Any]]) -> dict[str, Any]:
    """Stamp each card's window, and wrap them with groups and the 'needs
    attention' list (bad, then watch)."""
    for c in cards:
        c["window"] = WINDOWS.get(c["id"])
    attention = sorted(
        (c for c in cards if c["status"] in ("bad", "watch")),
        key=lambda c: STATUS_RANK[c["status"]],
    )
    return {"groups": GROUPS, "attention": [c["id"] for c in attention], "insights": cards}
