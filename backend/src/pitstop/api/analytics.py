"""Fuel + cost analytics.

All time-grouping is done in Python over chronologically-sorted fillups —
the dataset is small (hundreds of rows over years) and recomputed MPG must
respect partial-fill rollups. Pushing this into SQL would lose the rollup
semantics.
"""

from __future__ import annotations

import logging
from collections import defaultdict
from datetime import UTC, date, datetime, timedelta
from typing import Any, Literal
from uuid import UUID

import asyncpg
from fastapi import APIRouter, Depends, HTTPException, Query

from ..auth import require_query_token
from ..db.deps import get_pool
from ..tires import (
    KPA_PER_PSI,
    TIRE_AIR_UP_MAX_GAP_S,
    TIRE_AIR_UP_PSI,
    TIRE_COLD_PARK_HOURS,
    TIRE_METRICS,
    TIRE_PRESSURE_METRICS,
    TIRE_WAKE_GATE_SINCE,
    assemble_tire_analytics,
    valid_tire_value,
)
from .fillups import compute_recomputed_mpg
from .insights import tire_leaks

log = logging.getLogger(__name__)

router = APIRouter(prefix="/analytics", tags=["analytics"])


AnalyticsWindow = Literal["month", "3m", "year", "all"]
HeatmapMetric = Literal["density", "speed"]


@router.get("/heatmap", dependencies=[Depends(require_query_token)])
async def heatmap(
    vehicle_id: UUID = Query(...),
    metric: HeatmapMetric = Query(default="density"),
    from_: datetime | None = Query(default=None, alias="from"),
    to: datetime | None = Query(default=None),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Aggregated GPS points across all trips for a vehicle (MAP-1).

    Used by the web frontend's combined-trips heatmap. Server-side
    rounding to 4 decimals (~11 m precision) so repeated drives down
    the same road collapse into one cell with a weight equal to the
    number of times the user has been there. LIMIT 30k cells keeps the
    response under ~1 MB even for years of data.

    Metric switches the weight:
      density → count(*) (how many times we've been here)
      speed   → avg(speed_mps) (how fast we typically move through)

    Future metrics (RPM, fuel_rate, engine_load) require joining
    gps_points to pid_readings on the time axis; out of scope for v1.
    """
    args: list[Any] = [vehicle_id]
    where = ["vehicle_id = $1", "lat IS NOT NULL", "lon IS NOT NULL"]
    if from_ is not None:
        args.append(from_)
        where.append(f"time >= ${len(args)}")
    if to is not None:
        args.append(to)
        where.append(f"time <= ${len(args)}")

    # Pick the aggregate per the metric — density (count) vs avg speed.
    # Both share the same group_by; the SELECT list flips.
    agg_sql = (
        "count(*)::bigint AS weight"
        if metric == "density"
        else "avg(speed_mps) AS weight"
    )
    speed_filter = "" if metric == "density" else " AND speed_mps IS NOT NULL"

    sql = f"""
        SELECT round(lat::numeric, 4)::float8 AS lat,
               round(lon::numeric, 4)::float8 AS lon,
               {agg_sql}
          FROM gps_points
         WHERE {' AND '.join(where)}{speed_filter}
         GROUP BY 1, 2
         ORDER BY 3 DESC
         LIMIT 30000
    """
    async with pool.acquire() as conn:
        rows = await conn.fetch(sql, *args)

    # Compact array-of-arrays — smaller payload than rows of objects.
    points = [
        [r["lat"], r["lon"], float(r["weight"]) if r["weight"] is not None else 0.0]
        for r in rows
    ]
    return {
        "metric": metric,
        "count": len(points),
        "points": points,
    }


@router.get("/route-trace", dependencies=[Depends(require_query_token)])
async def route_trace(
    vehicle_id: UUID = Query(...),
    from_: datetime | None = Query(default=None, alias="from"),
    to: datetime | None = Query(default=None),
    max_points: int = Query(default=25_000, ge=500, le=100_000),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Ordered GPS points across all trips for the combined-trips heatmap
    (MAP-3). Returns `[lat, lon, speed_mps, t]` tuples in time order so
    the frontend can break the stream into polyline segments at time
    gaps (>30 s = new trip) and render per-segment speed-colored lines.

    Polyline overlap naturally encodes density: a road driven once
    shows as a single faint line, a road driven 100 times is 100
    overlapping lines that alpha-blend to opaque. No per-cell
    normalisation needed.

    Server-side stride downsampling caps the response at `max_points`.
    For most fleets this preserves the route shape because adjacent
    GPS fixes are sub-meter apart and dropping every other one is
    visually lossless.
    """
    args: list[Any] = [vehicle_id]
    where = ["vehicle_id = $1", "lat IS NOT NULL", "lon IS NOT NULL"]
    if from_ is not None:
        args.append(from_)
        where.append(f"time >= ${len(args)}")
    if to is not None:
        args.append(to)
        where.append(f"time <= ${len(args)}")

    # Get total first so the client can show "downsampled N→M".
    async with pool.acquire() as conn:
        total = await conn.fetchval(
            f"SELECT count(*) FROM gps_points WHERE {' AND '.join(where)}",
            *args,
        ) or 0

        stride = max(1, total // max_points)
        # row_number() over time order, keep every Nth row. Cheap on a
        # time-ordered hypertable index — Timescale plans this as a
        # streaming index scan rather than a sort.
        stride_idx = len(args) + 1
        args.append(stride)
        sql = f"""
            SELECT lat, lon, speed_mps, extract(epoch FROM time)::bigint AS t
              FROM (
                SELECT lat, lon, speed_mps, time,
                       row_number() OVER (ORDER BY time) AS rn
                  FROM gps_points
                 WHERE {' AND '.join(where)}
              ) g
             WHERE rn % ${stride_idx} = 0
             ORDER BY time
        """
        rows = await conn.fetch(sql, *args)

    points = [
        [
            float(r["lat"]),
            float(r["lon"]),
            float(r["speed_mps"]) if r["speed_mps"] is not None else 0.0,
            int(r["t"]),
        ]
        for r in rows
    ]
    return {
        "total": int(total),
        "stride": stride,
        "count": len(points),
        "points": points,
    }


def _period_key(d: datetime | date, window: AnalyticsWindow) -> str:
    """Bucket a date for the MPG / cost-per-mile trend charts.
    Returns ISO-8601-parseable strings so the frontend can drop them
    into Date.parse and get a real time axis.

    Granularity by window:
      month → YYYY-MM (one bucket for the recent month — KPI-style)
      3m    → YYYY-MM (three monthly buckets across the quarter)
      year  → YYYY-MM (twelve monthly buckets for the year view)
      all   → YYYY     (yearly buckets across the full history)

    Previously "year" returned just "YYYY" (single yearly point per
    year — looked wrong on a 12-month view) and "all" returned the
    literal "all", which the chart parsed as NaN → epoch 0 → year
    1970.
    """
    if isinstance(d, datetime):
        d = d.date()
    if window == "all":
        return f"{d.year:04d}"
    return d.strftime("%Y-%m")


@router.get("/mpg", dependencies=[Depends(require_query_token)])
async def mpg_series(
    vehicle_id: UUID = Query(...),
    window: AnalyticsWindow = Query(default="year"),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    async with pool.acquire() as conn:
        # is_missed must be in the projection — compute_recomputed_mpg
        # reads row["is_missed"] and the default-False fallback was
        # silently letting missed fillups produce bogus MPG (e.g. a
        # missed fill between two full fills shows up as ~2× normal
        # because the distance covers two tanks but only one volume is
        # recorded).
        rows = await conn.fetch(
            "SELECT id, fillup_date, odo, fuel_volume, is_full, is_missed, "
            "weather_temp_c "
            "FROM fillups WHERE vehicle_id = $1 ORDER BY fillup_date ASC",
            vehicle_id,
        )
    chain = [dict(r) for r in rows]
    mpg_map = compute_recomputed_mpg(chain)

    by_period: dict[str, list[float]] = defaultdict(list)
    # Outside temperature per period: mean of the Open-Meteo temperature
    # stored on every fillup in the period (MPG or not), so the MPG chart
    # can overlay it. None when no fillup in the period has weather.
    temps: dict[str, list[float]] = defaultdict(list)
    for row in chain:
        key = _period_key(row["fillup_date"], window)
        if row["weather_temp_c"] is not None:
            temps[key].append(float(row["weather_temp_c"]))
        mpg = mpg_map.get(row["id"])
        if mpg is None:
            continue
        by_period[key].append(mpg)
    points = [
        {
            "period": k,
            "mpg": round(sum(v) / len(v), 3) if v else None,
            "fillup_count": len(v),
            "temp_c": round(sum(temps[k]) / len(temps[k]), 1) if temps.get(k) else None,
        }
        for k, v in sorted(by_period.items())
    ]
    return {"points": points}


@router.get("/cost-per-mi", dependencies=[Depends(require_query_token)])
async def cost_per_mi(
    vehicle_id: UUID = Query(...),
    window: AnalyticsWindow = Query(default="year"),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    async with pool.acquire() as conn:
        fills = await conn.fetch(
            "SELECT fillup_date, odo, fuel_volume, is_full, "
            "       price_total, price_per_unit "
            "FROM fillups WHERE vehicle_id = $1 ORDER BY fillup_date ASC",
            vehicle_id,
        )
        exps = await conn.fetch(
            "SELECT expense_date, cost FROM expenses "
            "WHERE vehicle_id = $1 AND is_income = false",
            vehicle_id,
        )
    rows = [dict(r) for r in fills]
    # Compute per-period: distance between full-fill checkpoints, and the cost
    # of fuel + service in that period.
    fuel_cost_by_period: dict[str, float] = defaultdict(float)
    distance_by_period: dict[str, float] = defaultdict(float)
    last_full_odo: float | None = None
    for row in rows:
        period = _period_key(row["fillup_date"], window)
        # Fuel cost: prefer price_total else price_per_unit * volume.
        cost: float | None = None
        if row.get("price_total") is not None:
            cost = float(row["price_total"])
        elif row.get("price_per_unit") is not None:
            cost = float(row["price_per_unit"]) * float(row["fuel_volume"])
        if cost is not None:
            fuel_cost_by_period[period] += cost
        # Distance: only between full fills; assign to the later full's period.
        if row["is_full"]:
            if last_full_odo is not None:
                distance = float(row["odo"]) - last_full_odo
                if distance > 0:
                    # Split distance proportionally would be more accurate;
                    # simpler to attribute to the later period.
                    distance_by_period[period] += distance
            last_full_odo = float(row["odo"])
    service_cost_by_period: dict[str, float] = defaultdict(float)
    for ex in exps:
        period = _period_key(ex["expense_date"], window)
        service_cost_by_period[period] += float(ex["cost"])

    periods = sorted(
        set(fuel_cost_by_period) | set(service_cost_by_period) | set(distance_by_period)
    )
    points = []
    for p in periods:
        miles = distance_by_period.get(p, 0.0)
        total = fuel_cost_by_period.get(p, 0.0) + service_cost_by_period.get(p, 0.0)
        cpm: float | None = round(total / miles, 4) if miles > 0 else None
        points.append(
            {
                "period": p,
                "cost_per_mi": cpm,
                "miles": round(miles, 2),
                "total_cost": round(total, 2),
            }
        )
    return {"points": points}


@router.get("/monthly-spend", dependencies=[Depends(require_query_token)])
async def monthly_spend(
    vehicle_id: UUID = Query(...),
    months: int = Query(default=12, ge=1, le=120),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    async with pool.acquire() as conn:
        fuel = await conn.fetch(
            """
            SELECT to_char(fillup_date, 'YYYY-MM') AS month,
                   sum(COALESCE(price_total,
                                price_per_unit * fuel_volume,
                                0)) AS total
              FROM fillups
             WHERE vehicle_id = $1
             GROUP BY 1
             ORDER BY 1 DESC
             LIMIT $2
            """,
            vehicle_id,
            months,
        )
        service = await conn.fetch(
            """
            SELECT to_char(expense_date, 'YYYY-MM') AS month,
                   COALESCE(sum(cost), 0) AS total
              FROM expenses
             WHERE vehicle_id = $1 AND is_income = false
             GROUP BY 1
             ORDER BY 1 DESC
             LIMIT $2
            """,
            vehicle_id,
            months,
        )
    fuel_map: dict[str, float] = {r["month"]: float(r["total"] or 0) for r in fuel}
    service_map: dict[str, float] = {
        r["month"]: float(r["total"] or 0) for r in service
    }
    keys = sorted(set(fuel_map) | set(service_map), reverse=True)[:months]
    out = []
    for k in sorted(keys):
        f = fuel_map.get(k, 0.0)
        s = service_map.get(k, 0.0)
        out.append(
            {
                "month": k,
                "fuel": round(f, 2),
                "service": round(s, 2),
                "total": round(f + s, 2),
            }
        )
    return {"months": out}


@router.get("/stations", dependencies=[Depends(require_query_token)])
async def stations(
    vehicle_id: UUID | None = Query(default=None),
    pool: asyncpg.Pool = Depends(get_pool),
) -> list[dict[str, Any]]:
    """Cluster fillups by station_id, falling back to rounded lat/lon."""
    where: list[str] = []
    args: list[Any] = []
    if vehicle_id is not None:
        args.append(vehicle_id)
        where.append(f"vehicle_id = ${len(args)}")
    where_sql = (" WHERE " + " AND ".join(where)) if where else ""
    async with pool.acquire() as conn:
        rows = await conn.fetch(
            f"""
            SELECT station_id, lat, lon, city, fuel_volume,
                   COALESCE(price_total, price_per_unit * fuel_volume) AS cost,
                   fillup_date
              FROM fillups
              {where_sql}
            """,
            *args,
        )

    clusters: dict[str, dict[str, Any]] = {}
    for r in rows:
        # Drop "Null Island" — Fuelio exports sometimes carry (0, 0)
        # for fillups where the user didn't record a location. Without
        # this filter the cluster shows up off the African coast.
        lat_v = r["lat"]
        lon_v = r["lon"]
        if (
            lat_v is not None and lon_v is not None
            and abs(float(lat_v)) < 0.01 and abs(float(lon_v)) < 0.01
        ):
            lat_v = None
            lon_v = None
        if r["station_id"] is not None:
            key = f"sid:{r['station_id']}"
        elif lat_v is not None and lon_v is not None:
            key = f"ll:{round(float(lat_v), 3)}:{round(float(lon_v), 3)}"
        else:
            key = "unknown"
        c = clusters.setdefault(
            key,
            {
                "cluster_id": key,
                "lat": lat_v,
                "lon": lon_v,
                "name": r["city"],
                "fillup_count": 0,
                "total_volume": 0.0,
                "total_cost": 0.0,
                "last_visit": None,
            },
        )
        c["fillup_count"] += 1
        c["total_volume"] += float(r["fuel_volume"] or 0)
        c["total_cost"] += float(r["cost"] or 0)
        if c["last_visit"] is None or r["fillup_date"] > c["last_visit"]:
            c["last_visit"] = r["fillup_date"]

    return sorted(
        clusters.values(), key=lambda x: x["fillup_count"], reverse=True
    )


@router.get(
    "/station-prices",
    dependencies=[Depends(require_query_token)],
)
async def station_prices(
    vehicle_id: UUID | None = Query(default=None),
    limit_per_station: int = Query(default=5, ge=1, le=50),
    pool: asyncpg.Pool = Depends(get_pool),
) -> list[dict[str, Any]]:
    """Per-station price history derived from the user's own fillups.

    Useful for "is QuikTrip on 87th still cheaper than the Phillips
    66 on State Line?" comparisons without leaving pitstop. For each
    cluster (station_id when present, rounded lat/lon when not):

      cluster_id            same key shape as /analytics/stations
      name                  city / station label
      lat, lon              first non-null lat/lon in the cluster
      fillup_count          all rows in the cluster
      latest_price          most-recent price_per_unit (USD/unit)
      latest_date           timestamp of that fill
      avg_price             mean of last `limit_per_station` prices
      delta_pct             latest vs the rest-of-recent avg, +/-
      recent                array of {date, price_per_unit, fuel_volume}
                            for the last N fills, newest first

    All prices come straight from the fillups table (already in the
    user's locale's $/gal or $/L). No external lookups; this is the
    "personal price intelligence" layer of the gas-price plan.
    """
    where: list[str] = ["price_per_unit IS NOT NULL"]
    args: list[Any] = []
    if vehicle_id is not None:
        args.append(vehicle_id)
        where.append(f"vehicle_id = ${len(args)}")
    where_sql = " WHERE " + " AND ".join(where)
    async with pool.acquire() as conn:
        rows = await conn.fetch(
            f"""
            SELECT station_id, lat, lon, city, fuel_volume,
                   price_per_unit, fillup_date
              FROM fillups
              {where_sql}
              ORDER BY fillup_date DESC
            """,
            *args,
        )

    # Bucket by station, keep up to `limit_per_station * 2` rows per
    # cluster so we can compute a stable avg and surface the most
    # recent N for the trend visualization.
    buckets: dict[str, dict[str, Any]] = {}
    keep_per = limit_per_station * 2
    for r in rows:
        if r["station_id"] is not None:
            key = f"sid:{r['station_id']}"
        elif r["lat"] is not None and r["lon"] is not None:
            key = f"ll:{round(float(r['lat']), 3)}:{round(float(r['lon']), 3)}"
        else:
            continue  # skip unknowns — no useful station label
        b = buckets.setdefault(
            key,
            {
                "cluster_id": key,
                "name": r["city"],
                "lat": float(r["lat"]) if r["lat"] is not None else None,
                "lon": float(r["lon"]) if r["lon"] is not None else None,
                "fillup_count": 0,
                "rows": [],
            },
        )
        b["fillup_count"] += 1
        if len(b["rows"]) < keep_per:
            b["rows"].append(
                {
                    "date": r["fillup_date"].isoformat(),
                    "price_per_unit": float(r["price_per_unit"]),
                    "fuel_volume": float(r["fuel_volume"] or 0),
                }
            )
        # First non-null name wins for stations with mixed labels.
        if not b["name"] and r["city"]:
            b["name"] = r["city"]

    out = []
    for b in buckets.values():
        recent = b["rows"][:limit_per_station]
        if not recent:
            continue
        latest = recent[0]
        avg_window = recent[1:] if len(recent) > 1 else recent
        avg_price = sum(x["price_per_unit"] for x in avg_window) / len(avg_window)
        delta_pct = (
            ((latest["price_per_unit"] - avg_price) / avg_price * 100.0)
            if avg_price > 0
            else None
        )
        out.append(
            {
                "cluster_id": b["cluster_id"],
                "name": b["name"],
                "lat": b["lat"],
                "lon": b["lon"],
                "fillup_count": b["fillup_count"],
                "latest_price": latest["price_per_unit"],
                "latest_date": latest["date"],
                "avg_price": round(avg_price, 4),
                "delta_pct": round(delta_pct, 2) if delta_pct is not None else None,
                "recent": recent,
            }
        )
    return sorted(out, key=lambda x: x["latest_date"], reverse=True)


@router.get(
    "/eia-weekly",
    dependencies=[Depends(require_query_token)],
)
async def eia_weekly(
    region: str = Query(default="us"),
    weeks: int = Query(default=52, ge=1, le=520),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """EIA weekly retail-gasoline averages for a region.

    Returns the last `weeks` Mondays of regular-grade $/gal pulled by
    workers/eia_fetcher. Region codes: us, east_coast, new_england,
    central_atlantic, lower_atlantic, midwest, gulf_coast, rocky_mtn,
    west_coast, california.

    Used by the frontend Overview hero card for "vs region avg" delta
    and (optionally) overlaid on the $/gal trend chart.
    """
    async with pool.acquire() as conn:
        rows = await conn.fetch(
            """
            SELECT week_of, price_usd_per_gal
              FROM fuel_market_weekly
             WHERE region = $1 AND grade = 'regular'
             ORDER BY week_of DESC
             LIMIT $2
            """,
            region,
            weeks,
        )
    return {
        "region": region,
        "points": [
            {"week_of": r["week_of"].isoformat(), "price": float(r["price_usd_per_gal"])}
            for r in rows
        ],
    }


@router.get("/mpg-overlay", dependencies=[Depends(require_query_token)])
async def mpg_overlay(
    vehicle_id: UUID = Query(...),
    from_: datetime | None = Query(default=None, alias="from"),
    to: datetime | None = Query(default=None),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """OBD-derived MPG (per trip) vs fillup-pump MPG (per full fill)."""
    if from_ is None:
        from_ = datetime.now(UTC) - timedelta(days=365)
    if to is None:
        to = datetime.now(UTC)

    async with pool.acquire() as conn:
        trips = await conn.fetch(
            """
            SELECT ended_at, distance_km, fuel_used_l
              FROM trips
             WHERE vehicle_id = $1
               AND ended_at IS NOT NULL
               AND ended_at >= $2 AND ended_at <= $3
               AND distance_km > 0 AND fuel_used_l > 0
             ORDER BY ended_at ASC
            """,
            vehicle_id,
            from_,
            to,
        )
        fills = await conn.fetch(
            """
            SELECT id, fillup_date, odo, fuel_volume, is_full, is_missed
              FROM fillups
             WHERE vehicle_id = $1
             ORDER BY fillup_date ASC
            """,
            vehicle_id,
        )

    # OBD: km / L → mi/gal
    km_per_mi = 1.609344
    l_per_gal = 3.785411784
    obd_series = []
    for t in trips:
        km = float(t["distance_km"])
        liters = float(t["fuel_used_l"])
        if liters <= 0:
            continue
        mpg = (km / km_per_mi) / (liters / l_per_gal)
        obd_series.append({"time": t["ended_at"].isoformat(), "mpg": round(mpg, 3)})

    chain = [dict(r) for r in fills]
    mpg_map = compute_recomputed_mpg(chain)
    fillup_series = []
    for r in chain:
        if from_ and r["fillup_date"] < from_:
            continue
        if to and r["fillup_date"] > to:
            continue
        m = mpg_map.get(r["id"])
        if m is None:
            continue
        fillup_series.append(
            {"time": r["fillup_date"].isoformat(), "mpg": round(float(m), 3)}
        )

    return {"obd_mpg": obd_series, "fillup_mpg": fillup_series}


# Distance bucket boundaries in km (5 buckets: <3.2, <16, <48, <161, ≥161 km
# = <2 mi, <10 mi, <30 mi, <100 mi, ≥100 mi). Matches the task description's
# bucketing — keeps the math fair when comparing 1-mi school runs against
# 90-mi commutes.
_TRIP_BUCKETS_KM = [3.2, 16, 48, 161]
_TRIP_BUCKET_LABELS = ["<2 mi", "2-10 mi", "10-30 mi", "30-100 mi", "100+ mi"]


def _bucket_index(km: float) -> int:
    for i, edge in enumerate(_TRIP_BUCKETS_KM):
        if km < edge:
            return i
    return len(_TRIP_BUCKETS_KM)


@router.get("/cost-breakdown", dependencies=[Depends(require_query_token)])
async def cost_breakdown(
    vehicle_id: UUID = Query(...),
    months: int = Query(default=12, ge=1, le=120),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Per-month spend rolled up by category (Task #92). Joins fillups
    (always category=fuel) + expenses (category from cost_types) and
    groups by year-month for a stacked-bar chart.

    Returns one row per month with a `categories` map of label→amount,
    plus the overall total. Frontend renders a stacked bar where each
    color is a category and the bar height is the month's total.
    """
    cutoff = datetime.now(UTC) - timedelta(days=months * 31)
    async with pool.acquire() as conn:
        fuel_rows = await conn.fetch(
            """
            SELECT date_trunc('month', fillup_date) AS month,
                   COALESCE(SUM(price_total), 0)    AS total
              FROM fillups
             WHERE vehicle_id = $1
               AND fillup_date >= $2
               AND price_total IS NOT NULL
             GROUP BY 1
            """,
            vehicle_id, cutoff,
        )
        # Expenses joined to expense_categories for the human label.
        # Skip income rows + template rows (those are reminder
        # placeholders, not actual spend).
        expense_rows = await conn.fetch(
            """
            SELECT date_trunc('month', e.expense_date) AS month,
                   COALESCE(c.name, 'Other')           AS category,
                   COALESCE(SUM(e.cost), 0)            AS total
              FROM expenses e
              LEFT JOIN expense_categories c ON c.id = e.cost_type_id
             WHERE e.vehicle_id = $1
               AND e.expense_date >= $2
               AND COALESCE(e.is_income, false) = false
               AND COALESCE(e.is_template, false) = false
             GROUP BY 1, 2
            """,
            vehicle_id, cutoff,
        )

    # Pivot into month → {category: amount}
    months_map: dict[datetime, dict[str, float]] = defaultdict(dict)
    categories: set[str] = {"Fuel"}
    for r in fuel_rows:
        months_map[r["month"]]["Fuel"] = float(r["total"])
    for r in expense_rows:
        months_map[r["month"]][r["category"]] = float(r["total"])
        categories.add(r["category"])

    # Sort months ascending, build the response shape
    sorted_months = sorted(months_map.keys())
    out = []
    for m in sorted_months:
        cats = months_map[m]
        total = sum(cats.values())
        out.append({
            "month": m.isoformat(),
            "total": round(total, 2),
            "categories": {k: round(v, 2) for k, v in cats.items()},
        })

    # Year-total summary across all categories
    summary: dict[str, float] = defaultdict(float)
    for m in sorted_months:
        for k, v in months_map[m].items():
            summary[k] += v
    summary_rounded = {k: round(v, 2) for k, v in summary.items()}

    return {
        "months": out,
        "summary": summary_rounded,
        "category_order": sorted(categories),
    }


@router.get("/mpg-by-speed-class", dependencies=[Depends(require_query_token)])
async def mpg_by_speed_class(
    vehicle_id: UUID = Query(...),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Per-trip MPG split by driving environment (Task #87).

    Each trip with both distance and fuel data gets one classification
    from its avg_speed_kph:
        Highway     ≥ 88 kph (≈ 55 mph)
        Mixed   56–88 kph (≈ 35–55 mph)
        City        < 56 kph (≈ 35 mph)

    Returns the count + averaged OBD-derived MPG per class. Answers
    "how much do city errands hurt MPG vs highway driving?" without
    needing to attribute fillup MPG to mid-trip distance shares —
    the per-trip MPG is already direct measurement.

    Trips with fuel_used_l < 0.1 are excluded — too short to give a
    stable MPG figure (one MAF outlier dominates).
    """
    km_per_mi = 1.609344
    l_per_gal = 3.785411784
    async with pool.acquire() as conn:
        rows = await conn.fetch(
            """
            SELECT avg_speed_kph, distance_km, fuel_used_l
              FROM trips
             WHERE vehicle_id = $1
               AND avg_speed_kph IS NOT NULL
               AND distance_km IS NOT NULL AND distance_km > 0
               AND fuel_used_l IS NOT NULL AND fuel_used_l > 0.1
            """,
            vehicle_id,
        )

    classes: dict[str, list[float]] = {
        "Highway": [],
        "Mixed": [],
        "City": [],
    }
    for r in rows:
        kph = float(r["avg_speed_kph"])
        mpg = (float(r["distance_km"]) / km_per_mi) / (float(r["fuel_used_l"]) / l_per_gal)
        if mpg < 1 or mpg > 100:
            continue  # implausible (MAF glitch, short trip)
        cls = "Highway" if kph >= 88 else "City" if kph < 56 else "Mixed"
        classes[cls].append(mpg)

    out = []
    for label in ("Highway", "Mixed", "City"):
        mpgs = classes[label]
        out.append({
            "class": label,
            "trip_count": len(mpgs),
            "avg_mpg": round(sum(mpgs) / len(mpgs), 2) if mpgs else None,
        })
    return {"classes": out}


def mpg_by_burned_grade(fills: list[dict[str, Any]]) -> dict[int, list[float]]:
    """Each tank's MPG, grouped by the grade that was burned in it.

    ``fills`` is one vehicle's whole history in date order. Tanks that mix
    grades, or contain a fill with no recorded grade, are left out.
    """
    mpg_map = compute_recomputed_mpg(fills)
    out: dict[int, list[float]] = defaultdict(list)
    tank: set[int | None] = set()
    for r in fills:
        mpg = mpg_map.get(r["id"])
        if mpg is not None and len(tank) == 1:
            (grade,) = tank
            if grade is not None:
                out[int(grade)].append(float(mpg))
        if r["is_full"]:
            tank = {r["fuel_type"]}
        else:
            tank.add(r["fuel_type"])
    return out


@router.get("/fuel-grade", dependencies=[Depends(require_query_token)])
async def fuel_grade_breakdown(
    vehicle_id: UUID = Query(...),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Per-grade fuel comparison (Task #93). Groups fillups by
    `fuel_type` and reports recomputed MPG, mean price/unit, total
    volume, total cost, and fillup count per grade. Lets the user
    see whether premium is buying them anything.

    MPG comes from the vehicle's full fill-up chain. A tank's MPG is
    measured at the fill that ends it, but the fuel burned went in at the
    fill before, so it counts for that earlier grade, and only when every
    fill of the tank was the same grade. (Running the chain over one
    grade's fills alone counted the miles driven on other grades but not
    their fuel, which inflated MPG for mixed histories.)
    """
    async with pool.acquire() as conn:
        fills = await conn.fetch(
            """
            SELECT id, fillup_date, odo, fuel_volume, is_full, is_missed,
                   fuel_type, price_total, price_per_unit
              FROM fillups
             WHERE vehicle_id = $1
             ORDER BY fillup_date ASC, odo ASC
            """,
            vehicle_id,
        )

    grades: dict[int, list[dict[str, Any]]] = defaultdict(list)
    for r in fills:
        if r["fuel_type"] is not None:
            grades[int(r["fuel_type"])].append(dict(r))
    if not grades:
        return {"grades": []}
    mpgs_by_grade = mpg_by_burned_grade([dict(r) for r in fills])

    out: list[dict[str, Any]] = []
    for grade, rows in grades.items():
        mpgs = mpgs_by_grade.get(grade, [])
        avg_mpg = sum(mpgs) / len(mpgs) if mpgs else None

        prices = [
            float(r["price_per_unit"]) for r in rows
            if r["price_per_unit"] is not None
        ]
        avg_price = sum(prices) / len(prices) if prices else None
        total_volume = sum(
            float(r["fuel_volume"]) for r in rows if r["fuel_volume"] is not None
        )
        total_cost = sum(
            float(r["price_total"]) for r in rows if r["price_total"] is not None
        )
        out.append({
            "grade": grade,
            "fillup_count": len(rows),
            "avg_mpg": round(avg_mpg, 2) if avg_mpg is not None else None,
            "avg_price_per_unit": round(avg_price, 3) if avg_price is not None else None,
            "total_volume": round(total_volume, 2),
            "total_cost": round(total_cost, 2),
            "first_fillup": rows[0]["fillup_date"].isoformat(),
            "last_fillup": rows[-1]["fillup_date"].isoformat(),
        })
    out.sort(key=lambda g: g["fillup_count"], reverse=True)
    return {"grades": out}


@router.get("/cost-of-ownership", dependencies=[Depends(require_query_token)])
async def cost_of_ownership(
    vehicle_id: UUID = Query(...),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Lifetime $/mile breakdown (Task #98). Sums fillups + expenses
    + optional purchase price; divides by lifetime miles. The honest
    "what is this car costing me?" number.

    Returns components separately so the UI can render a stacked
    bar / breakdown without re-fetching. `cost_per_mi` is null when
    we don't yet have a meaningful odometer (latest_odo_km - the
    odometer at purchase isn't computable).
    """
    async with pool.acquire() as conn:
        v = await conn.fetchrow(
            """
            SELECT id, purchase_price, purchase_date, latest_odo_km, dist_unit
              FROM vehicles
             WHERE id = $1
            """,
            vehicle_id,
        )
        if v is None:
            raise HTTPException(status_code=404, detail="vehicle not found")
        fuel = await conn.fetchrow(
            """
            SELECT COALESCE(SUM(price_total), 0) AS fuel_total,
                   COALESCE(SUM(fuel_volume) FILTER (WHERE price_total IS NOT NULL), 0)
                       AS fuel_volume_total
              FROM fillups
             WHERE vehicle_id = $1
            """,
            vehicle_id,
        )
        fuel_total = fuel["fuel_total"] if fuel is not None else 0
        # Lifetime volume in the fillups' own unit (vehicles.fuel_unit), so
        # the client can derive lifetime $/volume = fuel_total / this. Only
        # priced fillups count, matching fuel_total; an unpriced fillup's
        # volume would otherwise drag the derived $/volume down.
        fuel_volume_total = fuel["fuel_volume_total"] if fuel is not None else 0
        # Maintenance = sum of expenses where is_income is not true.
        maint_total = await conn.fetchval(
            """
            SELECT COALESCE(SUM(cost), 0)
              FROM expenses
             WHERE vehicle_id = $1
               AND COALESCE(is_income, false) = false
               AND COALESCE(is_template, false) = false
            """,
            vehicle_id,
        )

    purchase_price = (
        float(v["purchase_price"]) if v["purchase_price"] is not None else None
    )
    fuel_total_f = float(fuel_total or 0)
    maint_total_f = float(maint_total or 0)
    total = (purchase_price or 0) + fuel_total_f + maint_total_f

    # Lifetime miles: prefer latest_odo_km; null when no odometer
    # data yet. We can't subtract a "purchase odometer" because it's
    # not stored — caveat documented in the response.
    latest_odo_km = float(v["latest_odo_km"]) if v["latest_odo_km"] is not None else None
    lifetime_mi = latest_odo_km / 1.609344 if latest_odo_km is not None else None

    cost_per_mi = (
        round(total / lifetime_mi, 3)
        if lifetime_mi and lifetime_mi > 0
        else None
    )

    return {
        "purchase_price": purchase_price,
        "purchase_date": v["purchase_date"].isoformat() if v["purchase_date"] else None,
        "fuel_total": round(fuel_total_f, 2),
        "fuel_volume_total": round(float(fuel_volume_total or 0), 2),
        "maintenance_total": round(maint_total_f, 2),
        "total": round(total, 2),
        "lifetime_mi": round(lifetime_mi, 1) if lifetime_mi else None,
        "cost_per_mi": cost_per_mi,
    }


@router.get("/anomalies", dependencies=[Depends(require_query_token)])
async def anomalies(
    vehicle_id: UUID = Query(...),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Compute the headline-worthy anomalies for a vehicle. v1 covers
    only "MPG below personal baseline at this temperature" — other
    types (cost/mile drift, station price shock, DTC spike) plug in
    later as additional checkers (Task #86).

    Returns at most one anomaly per type, sorted by severity. The
    frontend keeps a localStorage dismiss-cooldown so a user who
    explicitly waved off "MPG dropped" doesn't get nagged by the
    same one for a week.
    """
    out: list[dict[str, Any]] = []

    async with pool.acquire() as conn:
        # Build temp-bucketed MPG baseline from all fillups that have
        # weather + recomputed MPG. Only chains long enough to get
        # decent coverage land here (skip vehicles with < 8 weather-
        # tagged fillups — too noisy).
        fills = await conn.fetch(
            """
            SELECT id, fillup_date, odo, fuel_volume, is_full, is_missed,
                   weather_temp_c
              FROM fillups
             WHERE vehicle_id = $1
             ORDER BY fillup_date ASC
            """,
            vehicle_id,
        )
        v = await conn.fetchrow(
            "SELECT dist_unit, fuel_unit FROM vehicles WHERE id = $1",
            vehicle_id,
        )

    if v is None or len(fills) < 8:
        return {"anomalies": out}
    chain = [dict(r) for r in fills]
    mpg_map = compute_recomputed_mpg(chain)
    weathered: list[tuple[float, float, datetime]] = []  # (temp_c, mpg, date)
    for r in chain:
        m = mpg_map.get(r["id"])
        if m is None or r["weather_temp_c"] is None:
            continue
        weathered.append((float(r["weather_temp_c"]), float(m), r["fillup_date"]))

    if len(weathered) < 8:
        return {"anomalies": out}

    # Bucket by 10°F (≈5.6°C). Mean per bucket.
    buckets: dict[int, list[float]] = defaultdict(list)
    for tc, mpg, _ in weathered:
        tf = tc * 9 / 5 + 32
        bucket_idx = int(tf // 10)
        buckets[bucket_idx].append(mpg)
    bucket_mean: dict[int, float] = {
        i: sum(v) / len(v) for i, v in buckets.items() if len(v) >= 2
    }

    # Look at the most recent 3 fillups with weather. Compute
    # mean deviation from bucket baseline.
    recent = weathered[-3:]
    if len(recent) < 3:
        return {"anomalies": out}
    deviations: list[tuple[float, float, int]] = []  # (mpg, expected, bucket)
    for tc, mpg, _ in recent:
        tf = tc * 9 / 5 + 32
        bucket_idx = int(tf // 10)
        expected = bucket_mean.get(bucket_idx)
        if expected is None:
            continue
        deviations.append((mpg, expected, bucket_idx))
    if len(deviations) < 2:
        return {"anomalies": out}

    avg_actual = sum(d[0] for d in deviations) / len(deviations)
    avg_expected = sum(d[1] for d in deviations) / len(deviations)
    pct = (avg_actual - avg_expected) / avg_expected * 100
    if pct < -7:
        # Bucket the warning by its dominant temperature band
        bucket_idx = max((d[2] for d in deviations), key=[d[2] for d in deviations].count)
        bucket_lo = bucket_idx * 10
        bucket_hi = bucket_lo + 10
        out.append({
            "type": "mpg_below_baseline",
            "severity": "warn" if pct > -12 else "danger",
            "headline": (
                f"MPG is {abs(pct):.1f}% below baseline at "
                f"{bucket_lo}–{bucket_hi}°F"
            ),
            "detail": (
                f"Last {len(deviations)} fill-ups: {avg_actual:.1f} mpg, "
                f"expected {avg_expected:.1f} mpg at this temperature."
            ),
            "deep_link": "/analytics",
            # Fingerprint lets the frontend store a dismiss cooldown
            # without re-nagging on every page load.
            "fingerprint": f"mpg-bucket-{bucket_idx}",
        })

    return {"anomalies": out}


@router.get("/engine-hours", dependencies=[Depends(require_query_token)])
async def engine_hours(
    vehicle_id: UUID = Query(...),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Cumulative engine hours derived from time_since_engine_start
    (Task #96). The PID resets to 0 at each engine start, so cycle
    duration = max value of the cycle. Total = sum across cycles.

    Returns the headline total + a monthly-bucketed series
    [{month, cumulative_hours, cumulative_km}] for charting hours
    vs miles over time. The hrs/100mi ratio surfaces creeping idle
    issues or use-pattern changes.
    """
    async with pool.acquire() as conn:
        rows = await conn.fetch(
            """
            SELECT time, value_num
              FROM pid_readings
             WHERE vehicle_id = $1
               AND metric = 'time_since_engine_start'
               AND value_num IS NOT NULL
             ORDER BY time ASC
            """,
            vehicle_id,
        )
        # Odometer readings for the cumulative-km curve. Same source
        # the latest_odo_km field draws from. Fall back to fillups
        # max-odo per month if pid_readings is sparse.
        odo_rows = await conn.fetch(
            """
            SELECT date_trunc('month', time) AS month,
                   max(value_num)            AS odo_km
              FROM pid_readings
             WHERE vehicle_id = $1
               AND metric = 'odometer'
               AND value_num IS NOT NULL
               -- Reject poisoned CAN frames (observed 10,496,563 km) that
               -- would spike the cumulative-km curve 85x. Mirrors the
               -- sanity filter in trip_deriver._refresh_latest_odo.
               AND value_num > 0 AND value_num < 1000000
             GROUP BY 1
             ORDER BY 1 ASC
            """,
            vehicle_id,
        )

    # Walk the time_since_engine_start trail. A drop > 50 % from
    # the rolling max signals a cycle reset; the prior max is the
    # cycle's duration.
    monthly_hours: dict[datetime, float] = defaultdict(float)
    cycle_max = 0.0
    prev_val = 0.0
    cycle_month: datetime | None = None
    for r in rows:
        v = float(r["value_num"])
        ts = r["time"]
        m = ts.replace(day=1, hour=0, minute=0, second=0, microsecond=0)
        if v < prev_val * 0.5 and prev_val > 0:
            # End of cycle; close out
            if cycle_month is not None:
                monthly_hours[cycle_month] += cycle_max
            cycle_max = v
            cycle_month = m
        else:
            cycle_max = max(cycle_max, v)
            cycle_month = m
        prev_val = v
    # Close the final cycle
    if cycle_month is not None and cycle_max > 0:
        monthly_hours[cycle_month] += cycle_max

    # Build cumulative series, paired with monthly odometer max.
    odo_by_month = {r["month"]: float(r["odo_km"]) for r in odo_rows}
    all_months = sorted(set(monthly_hours.keys()) | set(odo_by_month.keys()))
    cum_h_s = 0.0
    last_odo_km: float | None = None
    points = []
    for m in all_months:
        cum_h_s += monthly_hours.get(m, 0.0)
        if m in odo_by_month:
            last_odo_km = odo_by_month[m]
        points.append({
            "month": m.isoformat(),
            "cumulative_hours": round(cum_h_s / 3600.0, 2),
            "cumulative_km": round(last_odo_km, 1) if last_odo_km is not None else None,
        })

    total_hours = cum_h_s / 3600.0
    last_km = last_odo_km
    hrs_per_100mi: float | None = None
    if last_km and last_km > 0:
        miles = last_km / 1.609344
        hrs_per_100mi = round(total_hours / miles * 100, 2)

    return {
        "total_hours": round(total_hours, 2),
        "hrs_per_100mi": hrs_per_100mi,
        "points": points,
    }


@router.get("/fuel-trim", dependencies=[Depends(require_query_token)])
async def fuel_trim_history(
    vehicle_id: UUID = Query(...),
    days: int = Query(default=180, ge=7, le=3650),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Long-term fuel trim drift (Task #89). Daily-bucketed averages
    of STFT/LTFT for both banks. LTFT trending +5% over months means
    the ECU has learned to add fuel — usually a vacuum leak,
    weakening O2 sensors, or a clogging air filter. STFT swings
    around zero are normal; the long-term line is the diagnostic.

    Falls back to a flat LIMIT scan if Timescale isn't available.
    """
    cutoff = datetime.now(UTC) - timedelta(days=days)
    metrics = ("stft_b1", "stft_b2", "ltft_b1", "ltft_b2")

    async with pool.acquire() as conn:
        try:
            # Fast path: the pid_daily continuous aggregate (materialized,
            # refreshed every ~15 min) rather than re-scanning raw
            # compressed chunks — ~69x faster on a multi-month window.
            # Decoder garbage (the -97.66% STFT/LTFT sentinel) is kept out
            # by the ingest plausibility guard + a one-time backfill, so the
            # materialized avg is clean. The current in-progress day is
            # omitted until the next refresh — fine for a long-term drift
            # line.
            rows = await conn.fetch(
                """
                SELECT bucket, metric, avg_value AS avg_pct
                  FROM pid_daily
                 WHERE vehicle_id = $1
                   AND metric = ANY($2)
                   AND bucket >= $3
                 ORDER BY bucket ASC
                """,
                vehicle_id, list(metrics), cutoff,
            )
        except asyncpg.UndefinedTableError:
            # No continuous aggregate (e.g. a test DB without TimescaleDB).
            # Raw scan with a plausibility filter so decoder garbage can't
            # drag the average.
            rows = await conn.fetch(
                """
                SELECT date_trunc('day', time) AS bucket,
                       metric,
                       avg(value_num) AS avg_pct
                  FROM pid_readings
                 WHERE vehicle_id = $1
                   AND metric = ANY($2)
                   AND time >= $3
                   AND value_num IS NOT NULL
                   AND value_num > -50 AND value_num < 50
                 GROUP BY 1, 2
                 ORDER BY 1 ASC
                """,
                vehicle_id, list(metrics), cutoff,
            )

    series: dict[str, list[dict[str, Any]]] = {m: [] for m in metrics}
    for r in rows:
        series[r["metric"]].append({
            "time": r["bucket"].isoformat(),
            "pct": round(float(r["avg_pct"]), 2),
        })
    return {"series": series, "window_days": days}


_TIRE_DAILY_METRICS: tuple[str, ...] = TIRE_METRICS + ("ambient_air_temp_f",)


@router.get("/tires", dependencies=[Depends(require_query_token)])
async def tire_history(
    vehicle_id: UUID = Query(...),
    days: int = Query(default=90, ge=7, le=365),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """TPMS history: daily pressure/temp per corner, cold pressure, slow-leak
    trend and warm-up, with the day's outside temperature alongside.

    Days are UTC days, the same buckets as the pid_daily continuous
    aggregate. Every day in the window is present; a day with no reading is
    nulls, never zeros. Shape and rules: pitstop/tires.py
    assemble_tire_analytics.

    Cold detection (documented choice): a corner's first pressure reading
    after >= 3 h with NO reading for that corner, rejected when its tire temp
    is > 8 °C above the outside temp at that moment (the WiCAN only publishes
    on home WiFi, so arriving home from an un-logged drive also ends a long
    gap -- with hot tires). Readings-based rather than engine_events because
    engine_events carries WiCAN LWT on/off, which flips on WiFi
    reconnects as well as on key cycles.
    """
    now = datetime.now(UTC)
    today = now.date()
    first_day = today - timedelta(days=days - 1)
    cutoff = datetime(first_day.year, first_day.month, first_day.day, tzinfo=UTC)
    # pid_daily is refreshed with end_offset 1 day, so only buckets before
    # yesterday are materialized; yesterday + today come from raw rows.
    raw_from = datetime(today.year, today.month, today.day, tzinfo=UTC) - timedelta(days=1)
    raw_from = max(raw_from, cutoff)
    metrics = list(_TIRE_DAILY_METRICS)

    daily: dict[tuple[date, str], tuple[float | None, float | None, float | None]] = {}
    async with pool.acquire() as conn:
        veh = await conn.fetchrow(
            "SELECT tire_placard_front_kpa, tire_placard_rear_kpa "
            "FROM vehicles WHERE id = $1",
            vehicle_id,
        )
        placard: tuple[float | None, float | None] = (
            (
                float(veh["tire_placard_front_kpa"])
                if veh is not None and veh["tire_placard_front_kpa"] is not None
                else None
            ),
            (
                float(veh["tire_placard_rear_kpa"])
                if veh is not None and veh["tire_placard_rear_kpa"] is not None
                else None
            ),
        )
        try:
            agg_rows = await conn.fetch(
                """
                SELECT bucket, metric, avg_value, min_value, max_value
                  FROM pid_daily
                 WHERE vehicle_id = $1
                   AND metric = ANY($2::text[])
                   AND bucket >= $3 AND bucket < $4
                """,
                vehicle_id, metrics, cutoff, raw_from,
            )
            raw_daily_from = raw_from
        except asyncpg.UndefinedTableError:
            # No continuous aggregate (test DB without TimescaleDB): raw
            # aggregation over the whole window instead.
            agg_rows = []
            raw_daily_from = cutoff
        # Sentinel-free aggregation for the raw part (0 kPa / -40 °C are a
        # sensor not answering; see tires.valid_tire_value). pid_daily can't
        # filter, so its rows are only trusted when min is above the floor.
        raw_rows = await conn.fetch(
            """
            SELECT date_trunc('day', time AT TIME ZONE 'UTC') AS bucket,
                   metric,
                   avg(value_num) AS avg_value,
                   min(value_num) AS min_value,
                   max(value_num) AS max_value
              FROM pid_readings
             WHERE vehicle_id = $1
               AND metric = ANY($2::text[])
               AND time >= $3
               AND value_num IS NOT NULL
               AND NOT (metric LIKE 'tire_pressure_%' AND value_num <= 0)
               AND NOT (metric LIKE 'tire_temp_%' AND value_num <= -40)
             GROUP BY 1, 2
            """,
            vehicle_id, metrics, raw_daily_from,
        )
        cold_rows = await conn.fetch(
            """
            WITH l AS (
                SELECT time, metric, value_num,
                       lag(time) OVER (PARTITION BY metric ORDER BY time) AS prev_time
                  FROM pid_readings
                 WHERE vehicle_id = $1
                   AND metric = ANY($2::text[])
                   AND time >= $3::timestamptz - make_interval(hours => $4)
                   AND value_num IS NOT NULL AND value_num > 0
            ), s AS (
                -- One session per park: a new one after >= $4 h with no reading.
                SELECT *, sum(CASE WHEN prev_time IS NULL
                                     OR time - prev_time >= make_interval(hours => $4)
                                   THEN 1 ELSE 0 END)
                          OVER (PARTITION BY metric ORDER BY time) AS sess
                  FROM l
            ), f AS (
                SELECT *, first_value(value_num) OVER w AS sess_first,
                          first_value(time) OVER w AS sess_start
                  FROM s
                WINDOW w AS (PARTITION BY metric, sess ORDER BY time)
            ), p AS (
                -- The session's cold reading. Sessions from before the TPMS
                -- wake gate ($5, tires.TIRE_WAKE_GATE_SINCE) start with the
                -- module's stored set, so take the first reading after the
                -- pressure changed (the sensor woke). Gated sessions already
                -- start with a woken reading. A session that never changed
                -- has no cold reading.
                SELECT DISTINCT ON (metric, sess) time, metric, value_num
                  FROM f
                 WHERE sess_start >= $3
                   AND (sess_start >= $5 OR value_num <> sess_first)
                 ORDER BY metric, sess, time
            )
            SELECT p.time, p.metric, p.value_num,
                   (SELECT t.value_num FROM pid_readings t
                     WHERE t.vehicle_id = $1
                       AND t.metric = replace(p.metric, 'tire_pressure_', 'tire_temp_')
                       AND t.time BETWEEN p.time - interval '2 minutes'
                                      AND p.time + interval '2 minutes'
                       AND t.value_num IS NOT NULL AND t.value_num > -40
                     ORDER BY abs(extract(epoch FROM (t.time - p.time)))
                     LIMIT 1) AS temp_c,
                   (SELECT a.value_num FROM pid_readings a
                     WHERE a.vehicle_id = $1
                       AND a.metric = 'ambient_air_temp_f'
                       AND a.time BETWEEN p.time - interval '10 minutes'
                                      AND p.time + interval '10 minutes'
                       AND a.value_num IS NOT NULL
                     ORDER BY abs(extract(epoch FROM (a.time - p.time)))
                     LIMIT 1) AS ambient_f
              FROM p
             ORDER BY p.time ASC
            """,
            vehicle_id, list(TIRE_PRESSURE_METRICS), cutoff, TIRE_COLD_PARK_HOURS,
            TIRE_WAKE_GATE_SINCE,
        )
        # Air going in: a reading at least TIRE_AIR_UP_PSI above the lowest
        # one in the preceding TIRE_AIR_UP_MAX_GAP_S (tires.py). A fill can
        # land over two sensor updates; warm-up from driving is far slower.
        air_rows = await conn.fetch(
            """
            SELECT metric, time FROM (
                SELECT time, metric, value_num,
                       min(value_num) OVER (
                           PARTITION BY metric ORDER BY time
                           RANGE BETWEEN make_interval(secs => $5) PRECEDING
                                     AND CURRENT ROW
                       ) AS recent_min
                  FROM pid_readings
                 WHERE vehicle_id = $1
                   AND metric = ANY($2::text[])
                   AND time >= $3
                   AND value_num IS NOT NULL AND value_num > 0
            ) x
             WHERE value_num - recent_min >= $4
            """,
            vehicle_id, list(TIRE_PRESSURE_METRICS), cutoff,
            TIRE_AIR_UP_PSI * KPA_PER_PSI, TIRE_AIR_UP_MAX_GAP_S,
        )
        # Newest reading per corner with its tire temp and the outside temp,
        # for the estimated cold pressure after a fill.
        latest_rows = await conn.fetch(
            """
            SELECT p.metric, p.time, p.value_num,
                   (SELECT t.value_num FROM pid_readings t
                     WHERE t.vehicle_id = $1
                       AND t.metric = replace(p.metric, 'tire_pressure_', 'tire_temp_')
                       AND t.time BETWEEN p.time - interval '2 minutes' AND p.time
                       AND t.value_num IS NOT NULL AND t.value_num > -40
                     ORDER BY t.time DESC LIMIT 1) AS temp_c,
                   (SELECT a.value_num FROM pid_readings a
                     WHERE a.vehicle_id = $1
                       AND a.metric = 'ambient_air_temp_f'
                       AND a.time BETWEEN p.time - interval '6 hours' AND p.time
                       AND a.value_num IS NOT NULL
                     ORDER BY a.time DESC LIMIT 1) AS ambient_f
              FROM (
                SELECT DISTINCT ON (metric) metric, time, value_num
                  FROM pid_readings
                 WHERE vehicle_id = $1
                   AND metric = ANY($2::text[])
                   AND time >= $3
                   AND value_num IS NOT NULL AND value_num > 0
                 ORDER BY metric, time DESC
              ) p
            """,
            vehicle_id, list(TIRE_PRESSURE_METRICS), cutoff,
        )

    def _day(b: Any) -> date:
        return b.date() if isinstance(b, datetime) else b

    for r in agg_rows:
        m = r["metric"]
        mn = r["min_value"]
        # A materialized day that includes a sentinel would drag min/mean;
        # skip it rather than chart a 0 kPa dip.
        if mn is not None and not valid_tire_value(m, float(mn)):
            continue
        daily[(_day(r["bucket"]), m)] = (r["avg_value"], mn, r["max_value"])
    for r in raw_rows:
        daily[(_day(r["bucket"]), r["metric"])] = (
            r["avg_value"], r["min_value"], r["max_value"],
        )

    window_days = [first_day + timedelta(days=i) for i in range(days)]
    cold = [
        (
            r["time"],
            r["metric"].removeprefix("tire_pressure_"),
            float(r["value_num"]),
            float(r["temp_c"]) if r["temp_c"] is not None else None,
            float(r["ambient_f"]) if r["ambient_f"] is not None else None,
        )
        for r in cold_rows
    ]
    air_ups: dict[str, list[datetime]] = {}
    for r in air_rows:
        air_ups.setdefault(r["metric"].removeprefix("tire_pressure_"), []).append(r["time"])
    latest = {
        r["metric"].removeprefix("tire_pressure_"): (
            r["time"],
            float(r["value_num"]),
            float(r["temp_c"]) if r["temp_c"] is not None else None,
            float(r["ambient_f"]) if r["ambient_f"] is not None else None,
        )
        for r in latest_rows
    }
    out = assemble_tire_analytics(
        window_days, daily, cold,
        placard_front_kpa=placard[0], placard_rear_kpa=placard[1],
        air_ups=air_ups, latest=latest,
    )
    out["window_days"] = days
    # The leak flag comes from the Slow-leak check (temperature-corrected,
    # split at air-ups), not from this window's raw cold trend: the raw trend
    # ignores air-ups and the season, and on 2026-12-02 it flagged RR while
    # the phone's Slow-leak card flagged FR. slope_psi_per_week stays for the
    # chart's trend column.
    async with pool.acquire() as conn:
        leaks = await tire_leaks(conn, vehicle_id)
    for corner in out.get("corners", []):
        hit = leaks.get(corner["corner"])
        corner["possible_slow_leak"] = hit is not None
        corner["leak_psi_per_day"] = round(hit[0], 2) if hit else None
    return out


@router.get("/odometer", dependencies=[Depends(require_query_token)])
async def odometer_history(
    vehicle_id: UUID = Query(...),
    window: Literal["year", "3y", "all"] = Query(default="all"),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Deduped odometer line over time (Task #101). Pulls from
    `pid_readings` where metric='odometer' and only emits a sample
    when the value changes from the prior point — long runs of
    identical readings between km transitions collapse to a single
    edge. Augmented with fillup `odo` values converted to km when
    the fillup pre-dates the WiCAN coverage window. Capped to ~500
    points by uniform downsampling so a 5-year history stays fast.
    """
    # Pull pid_readings odometer history
    if window == "year":
        cutoff = datetime.now(UTC) - timedelta(days=365)
    elif window == "3y":
        cutoff = datetime.now(UTC) - timedelta(days=3 * 365)
    else:
        cutoff = datetime.fromtimestamp(0, UTC)

    async with pool.acquire() as conn:
        pid_rows = await conn.fetch(
            """
            SELECT time, value_num
              FROM pid_readings
             WHERE vehicle_id = $1
               AND metric = 'odometer'
               AND value_num IS NOT NULL
               -- Reject poisoned CAN frames (>1,000,000 km) so the
               -- deduped odometer line + miles/day summary stay sane.
               AND value_num > 0 AND value_num < 1000000
               AND time >= $2
             ORDER BY time ASC
            """,
            vehicle_id, cutoff,
        )
        # Fillup odometers — Fuelio-style stored in either km or mi
        # depending on vehicle.dist_unit. Read the unit once and
        # normalise to km here.
        v = await conn.fetchrow(
            "SELECT dist_unit FROM vehicles WHERE id = $1", vehicle_id,
        )
        fill_rows = await conn.fetch(
            """
            SELECT fillup_date, odo
              FROM fillups
             WHERE vehicle_id = $1
               AND odo IS NOT NULL
               AND fillup_date >= $2
             ORDER BY fillup_date ASC
            """,
            vehicle_id, cutoff,
        )

    dist_unit = int(v["dist_unit"]) if v and v["dist_unit"] is not None else 1
    mi_to_km = 1.609344
    fillup_points: list[tuple[datetime, float]] = []
    for r in fill_rows:
        odo_native = float(r["odo"])
        odo_km = odo_native * mi_to_km if dist_unit == 1 else odo_native
        fillup_points.append((r["fillup_date"], odo_km))

    pid_points: list[tuple[datetime, float]] = [
        (r["time"], float(r["value_num"])) for r in pid_rows
    ]

    # Merge: prefer pid_readings inside the WiCAN-covered window;
    # take fillups for the prefix the live data doesn't reach.
    merged: list[tuple[datetime, float]] = []
    if pid_points:
        first_pid_t = pid_points[0][0]
        for ts, odo in fillup_points:
            if ts < first_pid_t:
                merged.append((ts, odo))
        merged.extend(pid_points)
    else:
        merged = fillup_points

    # Dedupe consecutive identical readings — keep the first sample
    # of each plateau, plus the last seen reading so the chart tail
    # always reflects the freshest value.
    deduped: list[tuple[datetime, float]] = []
    for ts, odo in merged:
        if not deduped or deduped[-1][1] != odo:
            deduped.append((ts, odo))
    if merged and (not deduped or deduped[-1][0] != merged[-1][0]):
        deduped.append(merged[-1])

    # Cap to ~500 points by uniform downsampling.
    cap = 500
    if len(deduped) > cap:
        step = len(deduped) / cap
        deduped = [deduped[int(i * step)] for i in range(cap)] + [deduped[-1]]

    points = [
        {"time": ts.isoformat(), "odo_km": round(odo, 3)}
        for ts, odo in deduped
    ]

    # Summary: total Δ over the window + miles/day mean
    summary: dict[str, Any] = {"window": window, "n_points": len(points)}
    if len(deduped) >= 2:
        first_ts, first_odo = deduped[0]
        last_ts, last_odo = deduped[-1]
        delta_km = last_odo - first_odo
        days = max((last_ts - first_ts).total_seconds() / 86400.0, 1)
        summary["delta_km"] = round(delta_km, 1)
        summary["delta_mi"] = round(delta_km / mi_to_km, 1)
        summary["miles_per_day"] = round((delta_km / mi_to_km) / days, 2)
        summary["current_km"] = round(last_odo, 1)
        summary["current_mi"] = round(last_odo / mi_to_km, 1)
    return {"points": points, "summary": summary}


@router.get("/trip-baseline", dependencies=[Depends(require_query_token)])
async def trip_baseline(
    vehicle_id: UUID = Query(...),
    distance_km: float = Query(..., gt=0),
    pool: asyncpg.Pool = Depends(get_pool),
) -> dict[str, Any]:
    """Average MPG / speed / duration for trips in the same distance
    bucket as `distance_km`. Powers the "this trip vs your average"
    panel on TripDetail (Task #112).

    Returns `null` averages when the bucket has < 5 samples — the UI
    hides the panel in that case to avoid drawing conclusions from a
    single trip.
    """
    bucket_i = _bucket_index(distance_km)
    lo = _TRIP_BUCKETS_KM[bucket_i - 1] if bucket_i > 0 else 0.0
    hi = _TRIP_BUCKETS_KM[bucket_i] if bucket_i < len(_TRIP_BUCKETS_KM) else None
    where_hi = "AND distance_km < $3" if hi is not None else ""

    args: list[Any] = [vehicle_id, lo]
    if hi is not None:
        args.append(hi)

    async with pool.acquire() as conn:
        row = await conn.fetchrow(
            f"""
            SELECT
                count(*) AS n,
                avg(distance_km) AS avg_km,
                avg(duration_s) AS avg_duration_s,
                avg(avg_speed_kph) AS avg_speed_kph,
                avg(max_speed_kph) AS avg_max_speed_kph,
                -- Recomputed MPG: km/mi ÷ L/gal, only for trips with
                -- meaningful fuel data
                avg(
                  CASE WHEN fuel_used_l > 0.4
                       THEN (distance_km / 1.609344) / (fuel_used_l / 3.785411784)
                  END
                ) AS avg_mpg
              FROM trips
             WHERE vehicle_id = $1
               AND ended_at IS NOT NULL
               AND distance_km IS NOT NULL
               AND distance_km >= $2
               {where_hi}
            """,
            *args,
        )

    n = int(row["n"] or 0)
    sufficient = n >= 5
    return {
        "bucket_label": _TRIP_BUCKET_LABELS[bucket_i],
        "sample_size": n,
        "sufficient": sufficient,
        "avg_distance_km": float(row["avg_km"]) if sufficient and row["avg_km"] else None,
        "avg_duration_s": (
            int(row["avg_duration_s"]) if sufficient and row["avg_duration_s"] else None
        ),
        "avg_speed_kph": (
            float(row["avg_speed_kph"]) if sufficient and row["avg_speed_kph"] else None
        ),
        "avg_max_speed_kph": (
            float(row["avg_max_speed_kph"])
            if sufficient and row["avg_max_speed_kph"]
            else None
        ),
        "avg_mpg": float(row["avg_mpg"]) if sufficient and row["avg_mpg"] else None,
    }
