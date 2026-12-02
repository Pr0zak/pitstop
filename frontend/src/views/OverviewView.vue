<script setup lang="ts">
import { computed, ref } from "vue";
import { RouterLink } from "vue-router";
import FillupModal from "@/components/FillupModal.vue";
import StateCard from "@/components/StateCard.vue";
import TpmsGrid from "@/components/TpmsGrid.vue";
import { useNow } from "@/composables/useNow";
import OilLifeCard from "@/components/OilLifeCard.vue";
import CarHealthRow from "@/components/CarHealthRow.vue";
import { TIRE_CORNERS, vehiclePlacard, type TireCorner } from "@/lib/vehicleSignals";
import { formatReadingAge, pickFuelDisplay } from "@/lib/fuelDisplay";
import Sparkline from "@/components/charts/Sparkline.vue";
import ScaleBar from "@/components/charts/ScaleBar.vue";
import InsightChart from "@/components/charts/InsightChart.vue";
import type uPlot from "uplot";
import {
  batterySummary,
  compareSpend,
  localDay,
  quarterTicks,
  type BatteryBand,
} from "@/lib/fuelInsights";
import {
  MONTH_ABBR,
  endDotSeries,
  fixedScales,
  insightAxes,
  insightColors,
  lineSeries,
  stepVertices,
} from "@/lib/insightChartOpts";
import { cssVar } from "@/lib/chartTheme";
import type { Fillup } from "@/api/types";
import { useVehiclesStore } from "@/stores/vehicles";
import { useAuthStore } from "@/stores/auth";
import { useAsync } from "@/composables/useAsync";
import * as api from "@/api/endpoints";
import {
  fmtRelative,
  fmtMpg,
  fmtMoney,
  fmtDate,
  fmtWhen,
  fmtDistanceKm,
  fmtVolume,
  fmtPricePerVolume,
  fmtDistance,
  fmtOdoKm,
  fmtInt,
  nf,
  toNum,
  convEconomyMpg,
  convVolume,
  convDistance,
  convPricePerVolume,
  economyUnitLabel,
  volUnitLabel,
  distUnitLabel,
  vehicleDistUnit,
  vehicleVolUnit,
} from "@/composables/useFormat";
import { Fuel, Route, AlertTriangle, ChevronDown, Gauge } from "lucide-vue-next";

const auth = useAuthStore();
const vehicles = useVehiclesStore();
const tirePlacard = computed(() => vehiclePlacard(vehicles.selectedVehicle));
const vehicleId = computed(() => vehicles.selectedVehicleId);

const tripsQ = useAsync(
  () =>
    vehicleId.value
      ? api.listTrips({ vehicle_id: vehicleId.value, limit: 5 })
      : Promise.resolve({ items: [], total: 0 }),
  [vehicleId],
);
// 30 most-recent fillups feed the hero cards (latest $/gal, this-month
// cost). One query covers both — server caps at 30 by default. The
// recent-fillups table below shows the first 5 of these, so no separate
// limit-5 call is needed (the limit-5 list is a strict prefix of this
// list — same vehicle, same default ordering).
const heroFillupsQ = useAsync(
  () =>
    vehicleId.value
      ? api.listFillups({ vehicle_id: vehicleId.value, limit: 30 })
      : Promise.resolve({ items: [], total: 0 }),
  [vehicleId],
);

// Recent-fillups table: first 5 of the hero list. Derived, not fetched.
const recentFillups = computed(() =>
  (heroFillupsQ.data.value?.items ?? []).slice(0, 5),
);

// Monthly MPG trend feeds the economy tile (90-day value + 12-month
// sparkline). NOTE: /analytics/mpg does not filter by `window` — every
// non-"all" window returns every month since the first fillup — so the
// 3- and 12-month slices are cut client-side from the period keys.
const mpgTrendQ = useAsync(
  () =>
    vehicleId.value
      ? api.mpgTrend(vehicleId.value, "year")
      : Promise.resolve({ points: [] }),
  [vehicleId],
);

/** "YYYY-MM" of the month `back` months before the current one. */
function monthKey(back: number): string {
  const d = new Date();
  d.setDate(1);
  d.setMonth(d.getMonth() - back);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}`;
}
/** Monthly MPG points in the trailing `months` calendar months (incl. this one). */
function recentMpgPoints(months: number) {
  const from = monthKey(months - 1);
  return (mpgTrendQ.data.value?.points ?? []).filter(
    (p) => p.period >= from && p.mpg != null && p.mpg > 0,
  );
}

// Thirteen months of spend for the "This month" bars (same endpoint the
// Android Home uses): 12 bars plus the month before them for the average.
const monthlyQ = useAsync(
  () =>
    vehicleId.value
      ? api.monthlySpend(vehicleId.value, 13)
      : Promise.resolve({ months: [] as { month: string; fuel: number; service: number; total: number }[] }),
  [vehicleId],
);

// Long-range MPG trend (yearly buckets) for the MPG-trend hero card.
const mpgAllQ = useAsync(
  () =>
    vehicleId.value
      ? api.mpgTrend(vehicleId.value, "all")
      : Promise.resolve({ points: [] }),
  [vehicleId],
);

// Odometer history for the Odo hero sparkline.
const odoHistoryQ = useAsync(
  () =>
    vehicleId.value
      ? api.getOdometerHistory(vehicleId.value, "all")
      : Promise.resolve({
          points: [] as api.OdometerHistoryPoint[],
          summary: { window: "all", n_points: 0 } as api.OdometerHistorySummary,
        }),
  [vehicleId],
);

// ── Fuel spend, this year vs last ──────────────────────────────────────
// Every fillup since Jan 1 of last year → running total of price_total by
// day of year, this year (accent, end dot) against last year (compare blue)
// as stepped lines. Maths in lib/fuelInsights.compareSpend.
const spendYear = new Date().getFullYear();
const spendFillupsQ = useAsync(
  () =>
    vehicleId.value
      ? api.listFillups({ vehicle_id: vehicleId.value, from: `${spendYear - 1}-01-01`, limit: 500 })
      : Promise.resolve({ items: [] as Fillup[], total: 0 }),
  [vehicleId],
);
const spend = computed(() => {
  const items = spendFillupsQ.data.value?.items ?? [];
  if (items.length === 0) return null;
  const fills = items
    .filter((f) => !!f.fillup_date)
    .map((f) => ({ day: localDay(f.fillup_date), cost: toNum(f.price_total) }));
  const c = compareSpend(fills, spendYear);
  if (c.current.length < 2 && c.previous.length < 2) return null;
  return c;
});
const spendHeadline = computed(() => {
  const c = spend.value;
  if (!c) return null;
  const prevYear = c.year - 1;
  return {
    total: fmtMoney(c.total, 0),
    sub:
      c.previous.length < 2
        ? `no fillups recorded in ${prevYear}`
        : `${fmtMoney(Math.abs(c.delta), 0)} ${c.delta >= 0 ? "more" : "less"} than ${prevYear} by the same date (${fmtMoney(c.previousAtSameDate, 0)})`,
  };
});
const spendChart = computed(() => {
  const c = spend.value;
  if (!c) return null;
  const col = insightColors();
  // Same-day fillups collapse to the day's final running total, then each
  // series becomes explicit staircase vertices on one shared x axis.
  const steps = (rows: typeof c.current) => {
    const byDay = new Map<number, number>();
    for (const r of rows) byDay.set(r.doy, r.total);
    return stepVertices([...byDay].map(([x, y]) => ({ x, y })));
  };
  const cur = steps(c.current);
  const prev = steps(c.previous);
  const xs = Array.from(new Set([...cur.map((p) => p.x), ...prev.map((p) => p.x)])).sort((a, b) => a - b);
  const curBy = new Map(cur.map((p) => [p.x, p.y]));
  const prevBy = new Map(prev.map((p) => [p.x, p.y]));
  const lastCur = c.current[c.current.length - 1];
  const yMax = Math.max(c.previous[c.previous.length - 1].total, lastCur.total) * 1.06 || 1;
  const opts: uPlot.Options = {
    width: 600,
    height: 240,
    scales: fixedScales([0, 365], [0, yMax]),
    axes: insightAxes(
      quarterTicks(c.year).map((t) => ({ v: t.doy, label: t.label })),
      (v) => (v >= 1000 ? `$${nf(0, 1).format(v / 1000)}k` : `$${nf(0).format(v)}`),
    ),
    series: [
      {},
      lineSeries(String(c.year - 1), col.compare),
      lineSeries(String(c.year), col.accent),
      endDotSeries(col.accent),
    ],
  };
  const data = [
    xs,
    xs.map((x) => prevBy.get(x) ?? null),
    xs.map((x) => curBy.get(x) ?? null),
    xs.map((x) => (x === lastCur.doy && c.current.length > 1 ? lastCur.total : null)),
  ] as uPlot.AlignedData;
  const pts = c.current.slice(1);
  return {
    data,
    opts,
    hover: pts.map((p) => ({ x: p.doy, y: p.total })),
    tips: pts.map((p) => {
      const [y, m, d] = (p.day as string).split("-").map(Number);
      const prev = c.previous.filter((q) => q.doy <= p.doy);
      return {
        title: `${MONTH_ABBR[m - 1]} ${d}, ${y}`,
        main: `${c.year}: ${fmtMoney(p.total, 0)}`,
        sub: `${c.year - 1} by then: ${fmtMoney(prev[prev.length - 1]?.total ?? 0, 0)}`,
      };
    }),
  };
});

// ── Battery, resting voltage ──────────────────────────────────────────
// Daily average of battery_voltage over the last 14 days. The WiCAN wakes
// while parked, so these are mostly resting readings. Good ≥ 12.4 V,
// Fair 12.0–12.4, Low < 12.0. Hidden when there's no data.
const batteryQ = useAsync(
  () =>
    vehicleId.value
      ? api.aggregateReadings({
          vehicle_id: vehicleId.value,
          metric: "battery_voltage",
          bucket: "day",
          from: new Date(Date.now() - 14 * 86_400_000).toISOString(),
        })
      : Promise.resolve([]),
  [vehicleId],
);
const BAND_LABEL: Record<BatteryBand, string> = { good: "Good", fair: "Fair", low: "Low" };
const battery = computed(() => {
  const rows = (batteryQ.data.value ?? [])
    .filter((b) => b.avg != null && Number.isFinite(b.avg))
    .map((b) => ({ day: b.bucket.slice(0, 10), v: b.avg as number }))
    .sort((a, b) => (a.day < b.day ? -1 : 1));
  const sum = batterySummary(rows.map((r) => r.v));
  if (!sum) return null;
  const [lo, hi] = [Math.min(11.6, ...rows.map((r) => r.v - 0.1)), Math.max(12.8, ...rows.map((r) => r.v + 0.1))];
  const t = rows.map((r) => {
    const [y, m, d] = r.day.split("-").map(Number);
    return new Date(y, m - 1, d, 12).getTime();
  });
  const label = (day: string) => {
    const [, m, d] = day.split("-").map(Number);
    return `${MONTH_ABBR[m - 1]} ${d}`;
  };
  const ink = cssVar("--c-ink1", "#e7e9ee");
  const bands: [number, number, string][] = [
    [12.4, hi, cssVar("--c-success", "#4ade80")],
    [12.0, 12.4, cssVar("--c-warn", "#ffb020")],
    [lo, 12.0, cssVar("--c-danger", "#ff3a2e")],
  ];
  const x0 = t[0] - 0.5 * 86_400_000;
  const x1 = t[t.length - 1] + 0.5 * 86_400_000;
  const axes = insightAxes(
    rows.length > 1
      ? [
          { v: t[0], label: label(rows[0].day) },
          { v: t[t.length - 1], label: label(rows[rows.length - 1].day) },
        ]
      : [{ v: t[0], label: label(rows[0].day) }],
    (v) => v.toFixed(1),
  );
  axes[1] = { ...axes[1], splits: () => [12.0, 12.4] };
  const opts: uPlot.Options = {
    width: 400,
    height: 120,
    scales: fixedScales([x0, x1], [lo, hi]),
    axes,
    series: [
      {},
      { ...lineSeries("Resting voltage", ink), points: { show: true, size: 6, width: 0, fill: ink, stroke: ink } },
    ],
    hooks: {
      // Faint good / fair / low bands behind the line.
      drawAxes: [
        (u: uPlot) => {
          const ctx = u.ctx;
          ctx.save();
          ctx.globalAlpha = 0.08;
          for (const [a, b, c] of bands) {
            const yTop = u.valToPos(b, "y", true);
            const yBot = u.valToPos(a, "y", true);
            ctx.fillStyle = c;
            ctx.fillRect(u.bbox.left, yTop, u.bbox.width, yBot - yTop);
          }
          ctx.restore();
        },
      ],
    },
  };
  return {
    ...sum,
    data: [t, rows.map((r) => r.v)] as uPlot.AlignedData,
    opts,
    hover: rows.map((r, i) => ({ x: t[i], y: r.v })),
    tips: rows.map((r) => ({ title: label(r.day), main: `${r.v.toFixed(2)} V` })),
    pill: BAND_LABEL[sum.band],
    sentence: `Mostly in the ${sum.mostly} band. A healthy resting battery sits at 12.4 V or more; a steady slide under 12.0 V usually means it's near the end.`,
  };
});

// EIA weekly retail-gasoline averages — feeds the "vs region avg"
// sub-line on the Gas price hero. Region is hard-coded to "midwest"
// for the user's KC-area driving; future iteration could pick
// per-vehicle or per-home-coord. Falls back gracefully to no
// comparison line if the worker hasn't fetched yet.
// "us" = U.S. all-region weekly average. The XLS source EIA still
// publishes only carries the U.S. aggregate for now; future iteration
// can add regional sheets (Midwest, West Coast, etc).
const eiaQ = useAsync(
  () => api.eiaWeekly("us", 13),
  [],
);

// ── Hero card derivations ─────────────────────────────────────────────
//
// All four numbers fall out of two queries (30 most-recent fillups +
// /analytics/mpg windowed to 3 months). No new endpoints needed — the
// data is already on the wire for the existing charts. We compute on
// the client so the cards stay coupled to the same fillup list users
// see further down the page; if a fillup edit changes a value, both
// the card and the table refresh together.

interface HeroFillup {
  fillup_date: string;
  // Backend serializes numeric(10,N) Decimal as JSON string, not number.
  // We coerce defensively below so the type signature reflects reality.
  price_total: number | string | null;
  price_per_unit: number | string | null;
  fuel_volume: number;
  odo: number;
  is_full: boolean;
  is_missed: boolean;
}


// Tires card: the four TPMS corners from vehicle_state.latest (WiCAN Mode 22,
// kPa / °C). Absent until any corner has reported — a Home summary card, not a
// Live tile, so it doesn't render a block of dashes for a car without TPMS.
const tireNow = useNow(30_000);
const tires = computed(() => {
  const latest = vehicles.selectedVehicle?.latest ?? {};
  const pressure: Partial<Record<TireCorner, number | null>> = {};
  const temp: Partial<Record<TireCorner, number | null>> = {};
  const ts: Partial<Record<TireCorner, number | null>> = {};
  let newest = 0;
  for (const c of TIRE_CORNERS) {
    const p = latest[`tire_pressure_${c}`];
    pressure[c] = toNum(p?.value_num ?? null);
    temp[c] = toNum(latest[`tire_temp_${c}`]?.value_num ?? null);
    const t = p ? Date.parse(p.time) : NaN;
    ts[c] = Number.isFinite(t) ? t : null;
    if (Number.isFinite(t) && t > newest) newest = t;
  }
  if (!TIRE_CORNERS.some((c) => pressure[c] != null)) return null;
  return {
    pressure,
    temp,
    ts,
    age: newest > 0 ? formatReadingAge(new Date(newest).toISOString()) : null,
  };
});

const heroData = computed(() => {
  const fillups = (heroFillupsQ.data.value?.items ?? []) as HeroFillup[];
  // Last three calendar months of monthly MPG averages.
  const mpgPoints = recentMpgPoints(3);

  // 90-day MPG — fillup-weighted mean of the monthly averages in the window.
  const w = mpgPoints.reduce((s, p) => s + (p.fillup_count ?? 1), 0);
  const mpg90 = mpgPoints.length > 0 && w > 0
    ? mpgPoints.reduce((s, p) => s + (p.mpg ?? 0) * (p.fillup_count ?? 1), 0) / w
    : null;

  // Latest fillup price/gal + 30-day average for delta.
  const latest = fillups[0] ?? null;
  const latestPpg = toNum(latest?.price_per_unit ?? null);
  const ppgPoints = fillups
    .map((f) => toNum(f.price_per_unit))
    .filter((v): v is number => v != null && v > 0);
  const avgPpg = ppgPoints.length > 0
    ? ppgPoints.reduce((s, v) => s + v, 0) / ppgPoints.length
    : null;
  const ppgDelta =
    latestPpg != null && avgPpg != null && avgPpg > 0
      ? ((latestPpg - avgPpg) / avgPpg) * 100
      : null;

  // This calendar month's fuel cost (sum of fillups with this YYYY-MM).
  const now = new Date();
  const thisMonth = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}`;
  // Null (rendered "—") until the fillups have loaded without error: a
  // failed or pending request must never read as a measured $0.00.
  const fillupsKnown = heroFillupsQ.data.value != null && !heroFillupsQ.error.value;
  const monthCost = fillupsKnown
    ? fillups
        .filter((f) => (f.fillup_date ?? "").startsWith(thisMonth))
        .reduce((s, f) => s + (toNum(f.price_total) ?? 0), 0)
    : null;
  const monthName = now.toLocaleString(undefined, { month: "long" });
  const monthCount = fillups.filter((f) =>
    (f.fillup_date ?? "").startsWith(thisMonth),
  ).length;

  // Fuel level + volume + reading age. Two sources, picked by availability:
  //
  // 1. **Server display pick (preferred, ADR-025 amendment):**
  //    `fuel_display_l` is the instrument cluster's own litres while that
  //    reading is fresh (or nothing has moved the estimate since), else the
  //    hybrid estimator's `fuel_level_estimate_l` (fillup reset, trip
  //    decrement, parked snap). The server picks; we caption the source.
  //
  // 2. **Raw smoothed sensor (legacy fallback):** when the estimator
  //    hasn't been seeded yet (no fillup logged since the migration, no
  //    truth-up snap fired yet), fall back to the JSONB
  //    `latest.fuel_level` field which goes through the p75 smoothing
  //    in /vehicles. Same behavior as pre-phase-2.
  const sv = vehicles.selectedVehicle;
  const estimateL = sv?.fuel_level_estimate_l ?? null;
  const display = pickFuelDisplay(sv);
  const tankCapacityGal = sv?.tank1_capacity ?? null;  // user-fuel-unit
  const fuelEntry = sv?.latest?.fuel_level ?? null;

  let fuelLevelPct: number | null;
  let fuelGallons: number | null;
  let fuelLevelAge: string | null;
  // "from cluster" / "estimated"; null on the raw-sensor fallback.
  let fuelSourceLabel: string | null = null;
  let fuelFromCluster = false;
  if (display) {
    fuelLevelPct = display.pct;
    // Show in user's fuel unit (the "gallons" name is historical).
    fuelGallons = convVolume(display.liters, "L");
    fuelLevelAge = display.at ? formatReadingAge(display.at) : null;
    fuelSourceLabel = display.label;
    fuelFromCluster = display.source === "cluster";
  } else {
    fuelLevelPct =
      fuelEntry?.value_num != null && Number.isFinite(fuelEntry.value_num)
        ? fuelEntry.value_num
        : null;
    fuelGallons =
      fuelLevelPct != null && tankCapacityGal != null && tankCapacityGal > 0
        ? convVolume((tankCapacityGal * fuelLevelPct) / 100, vehicleVolUnit(sv))
        : null;
    fuelLevelAge = fuelEntry?.time ? formatReadingAge(fuelEntry.time) : null;
  }

  // Fuel-estimate staleness (FUEL-CONFIDENCE-UI). The hybrid estimator is
  // updated by fillups / trips / engine-off snaps; if none of those have
  // fired in over a week the displayed level is increasingly untrustworthy.
  // Surface a warn badge so the number isn't read as gospel. Mirrored on
  // the phone.
  const STALE_MS = 7 * 86_400_000;
  const estUpdatedAt = sv?.fuel_level_estimate_updated_at;
  const estUpdatedMs = estUpdatedAt ? Date.parse(estUpdatedAt) : NaN;
  const estimateStale =
    !fuelFromCluster &&
    estimateL != null &&
    Number.isFinite(estUpdatedMs) &&
    Date.now() - estUpdatedMs > STALE_MS;
  const estimateStaleDays =
    estimateStale && Number.isFinite(estUpdatedMs)
      ? Math.floor((Date.now() - estUpdatedMs) / 86_400_000)
      : null;

  // EIA region-avg comparison. Pulls the most-recent week's $/gal for
  // the configured region; computes a % delta vs the user's latest
  // pump price. Null when EIA data isn't available yet.
  const eiaPoints = eiaQ.data.value?.points ?? [];
  const eiaLatest = eiaPoints[0]?.price ?? null;
  const ppgVsRegion =
    latestPpg != null && eiaLatest != null && eiaLatest > 0
      ? ((latestPpg - eiaLatest) / eiaLatest) * 100
      : null;
  const eiaRegionLabel = (() => {
    const r = eiaQ.data.value?.region ?? "us";
    return r === "us" ? "U.S. avg" : r.replace(/_/g, " ") + " avg";
  })();

  // Lifetime + per-fill aggregates from the same fillups window.
  const totalGallons = fillups.reduce((s, f) => s + (toNum(f.fuel_volume) ?? 0), 0);
  const totalCost = fillupsKnown && fillups.length > 0
    ? fillups.reduce((s, f) => s + (toNum(f.price_total) ?? 0), 0)
    : null;
  const totalMiles = fillups.length >= 2
    ? Math.max(0, (toNum(fillups[0]?.odo) ?? 0) - (toNum(fillups[fillups.length - 1]?.odo) ?? 0))
    : null;
  const costPerMile = totalCost != null && totalMiles && totalMiles > 0 ? totalCost / totalMiles : null;
  // Best / worst MPG across the trend window.
  const mpgVals = mpgPoints.map((p) => p.mpg ?? 0).filter((v) => v > 0);
  const bestMpg = mpgVals.length ? Math.max(...mpgVals) : null;
  const worstMpg = mpgVals.length ? Math.min(...mpgVals) : null;

  return {
    mpg90,
    latestPpg,
    ppgDelta,
    monthCost,
    monthCount,
    monthName,
    fillupsKnown,
    fuelLevelPct,
    fuelGallons,
    fuelLevelAge,
    fuelSourceLabel,
    estimateStale,
    estimateStaleDays,
    hasLatest: !!latest,
    eiaLatest,
    ppgVsRegion,
    eiaRegionLabel,
    totalGallons,
    totalCost,
    totalMiles,
    costPerMile,
    bestMpg,
    worstMpg,
  };
});
// ── KPI sparklines ───────────────────────────────────────────────────
// One slot per calendar month, so a month without fillups is a gap in the
// line rather than a fake dip. No data → no sparkline (never a row of zeros).
const econSpark = computed<{ values: (number | null)[]; min: number; max: number } | null>(() => {
  const byMonth = new Map(recentMpgPoints(12).map((p) => [p.period, p.mpg as number]));
  const values = Array.from({ length: 12 }, (_, i) => {
    const v = byMonth.get(monthKey(11 - i));
    return v != null ? convEconomyMpg(v) : null;
  });
  const finite = values.filter((v): v is number => v != null);
  if (finite.length < 2) return null;
  return { values, min: Math.min(...finite), max: Math.max(...finite) };
});

// $/volume of the recent fillups, oldest → newest.
const priceSpark = computed<{ values: number[]; n: number } | null>(() => {
  const vals = [...(heroFillupsQ.data.value?.items ?? [])]
    .sort((a, b) => (a.fillup_date ?? "").localeCompare(b.fillup_date ?? ""))
    .map((f) => toNum(f.price_per_unit))
    .filter((v): v is number => v != null && v > 0)
    .slice(-12)
    .map((v) => convPricePerVolume(v, volSrc.value));
  return vals.length >= 2 ? { values: vals, n: vals.length } : null;
});

// Scale bars for the economy and price cards (components/charts/ScaleBar):
// the reading on the range it has actually moved in, with a tick at your
// own normal. Padded 8 % so neither end sits flush on the track edge.
function padRange(lo: number, hi: number): { min: number; max: number } {
  const pad = Math.max((hi - lo) * 0.08, Math.abs(hi) * 0.02, 0.01);
  return { min: lo - pad, max: hi + pad };
}
const econScale = computed(() => {
  const sp = econSpark.value;
  const v = heroData.value.mpg90;
  if (!sp || v == null) return null;
  const value = convEconomyMpg(v);
  const finite = sp.values.filter((x): x is number => x != null);
  const normal = finite.reduce((a, b) => a + b, 0) / finite.length;
  const lo = Math.min(sp.min, value);
  const hi = Math.max(sp.max, value);
  return { value, normal, lo: sp.min, hi: sp.max, ...padRange(lo, hi) };
});
const priceScale = computed(() => {
  const sp = priceSpark.value;
  const latest = heroData.value.latestPpg;
  if (!sp || latest == null) return null;
  const value = convPricePerVolume(latest, volSrc.value);
  const normal = sp.values.reduce((a, b) => a + b, 0) / sp.values.length;
  const lo = Math.min(...sp.values, value);
  const hi = Math.max(...sp.values, value);
  return { value, normal, n: sp.n, ...padRange(lo, hi) };
});

// Monthly fuel spend, last 12 calendar months with the current one
// highlighted; the average is over the 12 complete months before it.
const spendBars = computed<{ values: number[]; avg: number | null } | null>(() => {
  const months = monthlyQ.data.value?.months ?? [];
  if (months.length === 0) return null;
  const byMonth = new Map(months.map((m) => [m.month.slice(0, 7), m.fuel ?? 0]));
  const values = Array.from({ length: 12 }, (_, i) => byMonth.get(monthKey(11 - i)) ?? 0);
  const prior = Array.from({ length: 12 }, (_, i) => byMonth.get(monthKey(12 - i)))
    .filter((v): v is number => v != null);
  const avg = prior.length ? prior.reduce((a, b) => a + b, 0) / prior.length : null;
  if (!values.some((v) => v > 0)) return null;
  return { values, avg };
});

const gaugeColor = computed(() => {
  const p = heroData.value.fuelLevelPct;
  if (p == null) return 'var(--c-line0)';
  if (p < 15) return 'var(--c-danger)';
  if (p < 30) return 'var(--c-warn)';
  return 'var(--c-success)';
});

// Fuel gauge geometry — the phone's range-card arc (mock B): a 234° sweep
// from lower-left (E) over the top to lower-right (F), centre (110, 100),
// radius 82 in a 220×160 box. A non-zero level always shows a 2 % sliver.
const G = { cx: 110, cy: 100, r: 82, a0: Math.PI * 0.85, a1: Math.PI * 2.15 };
function gaugePt(a: number, r = G.r): [number, number] {
  return [G.cx + r * Math.cos(a), G.cy + r * Math.sin(a)];
}
function gaugeArcPath(pctIn: number): string {
  const pct = Math.max(0, Math.min(100, pctIn));
  if (pct <= 0) return '';
  const to = G.a0 + (G.a1 - G.a0) * Math.max(0.02, pct / 100);
  const [x0, y0] = gaugePt(G.a0);
  const [x1, y1] = gaugePt(to);
  const large = to - G.a0 > Math.PI ? 1 : 0;
  return `M ${x0.toFixed(2)} ${y0.toFixed(2)} A ${G.r} ${G.r} 0 ${large} 1 ${x1.toFixed(2)} ${y1.toFixed(2)}`;
}
/** Quarter ticks just inside the arc. */
function gaugeTickPath(): string {
  return [0, 0.25, 0.5, 0.75, 1]
    .map((f) => {
      const a = G.a0 + (G.a1 - G.a0) * f;
      const [x1, y1] = gaugePt(a, G.r - 12);
      const [x2, y2] = gaugePt(a, G.r - 18);
      return `M ${x1.toFixed(2)} ${y1.toFixed(2)} L ${x2.toFixed(2)} ${y2.toFixed(2)}`;
    })
    .join(' ');
}
const gaugeEnds = { e: gaugePt(G.a0), f: gaugePt(G.a1) };

const dtcsQ = useAsync(
  () => (vehicleId.value ? api.listDtcs(vehicleId.value, true) : Promise.resolve([])),
  [vehicleId],
);

// Engine hours (Task #96).
const hoursQ = useAsync(
  () =>
    vehicleId.value
      ? api.getEngineHours(vehicleId.value)
      : Promise.resolve(null as api.EngineHours | null),
  [vehicleId],
);

// Lifetime cost-of-ownership (Task #98).
const cooQ = useAsync(
  () =>
    vehicleId.value
      ? api.getCostOfOwnership(vehicleId.value)
      : Promise.resolve(null as api.CostOfOwnership | null),
  [vehicleId],
);

// Build a normalised SVG path "M0,y0 L1,y1 …" from an array of
// numbers, mapped into a 0–100 × 0–30 viewBox so the same SVG
// renders cleanly at any tile width. Returns null when not enough
// data to draw a line.
function sparkPath(values: (number | null)[]): string | null {
  const xs: { i: number; v: number }[] = [];
  values.forEach((v, i) => { if (v != null && Number.isFinite(v)) xs.push({ i, v }); });
  if (xs.length < 2) return null;
  const min = Math.min(...xs.map((p) => p.v));
  const max = Math.max(...xs.map((p) => p.v));
  const range = max - min || 1;
  const stepX = 100 / (values.length - 1 || 1);
  return xs.map((p, k) => {
    const x = (p.i * stepX).toFixed(2);
    const y = (30 - ((p.v - min) / range) * 28 - 1).toFixed(2);
    return (k === 0 ? "M" : "L") + x + "," + y;
  }).join(" ");
}

// MPG long-range trend for the hero card. Pulls from mpgAllQ
// (yearly buckets) and exposes latest, prior, delta-vs-prior, and
// a sparkline path of the per-year averages.
interface MpgTrendHero {
  latest: number | null;
  prior: number | null;
  deltaPct: number | null;
  spark: string | null;
}
const mpgTrendHero = computed<MpgTrendHero>(() => {
  const pts = (mpgAllQ.data.value?.points ?? []).filter((p) => p.mpg != null);
  if (pts.length === 0) {
    return { latest: null, prior: null, deltaPct: null, spark: null };
  }
  const latest = pts[pts.length - 1].mpg!;
  const prior = pts.length >= 2 ? pts[pts.length - 2].mpg! : null;
  const deltaPct = prior != null && prior > 0
    ? ((latest - prior) / prior) * 100
    : null;
  return {
    latest,
    prior,
    deltaPct,
    spark: sparkPath(pts.map((p) => p.mpg)),
  };
});

// Odometer hero: current reading + lifetime delta + sparkline. All three
// numbers are canonical km (field names are historical); the template
// converts at render.
interface OdoHero {
  currentMi: number | null;
  deltaMi: number | null;
  milesPerDay: number | null;
  spark: string | null;
}
const odoHero = computed<OdoHero>(() => {
  const summary = odoHistoryQ.data.value?.summary;
  const pts = odoHistoryQ.data.value?.points ?? [];
  // current/delta in km (fall back to the mi fields for older backends).
  const curKm = summary?.current_km ?? (summary?.current_mi != null ? summary.current_mi * 1.609344 : null);
  const deltaKm = summary?.delta_km ?? (summary?.delta_mi != null ? summary.delta_mi * 1.609344 : null);
  const perDayKm = summary?.miles_per_day != null ? summary.miles_per_day * 1.609344 : null;
  return {
    currentMi: curKm,
    deltaMi: deltaKm,
    milesPerDay: perDayKm,
    spark: pts.length >= 2 ? sparkPath(pts.map((p) => p.odo_km ?? null)) : null,
  };
});

// Anomaly card (Task #86). Fetches on vehicle change. The single
// surfaced item is filtered through a localStorage dismiss list
// (fingerprint → expiry epoch ms) so users who explicitly waved off
// "MPG dropped" don't get re-nagged for 7 days.
const ANOM_DISMISS_KEY = "pitstop_anomaly_dismiss";
const COOLDOWN_DAYS = 7;
const anomQ = useAsync(
  () =>
    vehicleId.value
      ? api.getAnomalies(vehicleId.value)
      : Promise.resolve({ anomalies: [] as api.AnomalyItem[] }),
  [vehicleId],
);
function readDismissals(): Record<string, number> {
  try {
    const raw = localStorage.getItem(ANOM_DISMISS_KEY);
    if (!raw) return {};
    const parsed = JSON.parse(raw) as Record<string, number>;
    // Drop expired entries on read so the map doesn't grow unbounded.
    const now = Date.now();
    const live: Record<string, number> = {};
    for (const [k, v] of Object.entries(parsed)) {
      if (v > now) live[k] = v;
    }
    return live;
  } catch {
    return {};
  }
}
const visibleAnomaly = computed<api.AnomalyItem | null>(() => {
  const items = anomQ.data.value?.anomalies ?? [];
  if (!items.length) return null;
  const dismissed = readDismissals();
  for (const a of items) {
    if (!(a.fingerprint in dismissed)) return a;
  }
  return null;
});
function dismissAnomaly(fingerprint: string) {
  const dismissed = readDismissals();
  dismissed[fingerprint] = Date.now() + COOLDOWN_DAYS * 86400_000;
  try {
    localStorage.setItem(ANOM_DISMISS_KEY, JSON.stringify(dismissed));
  } catch {
    /* ignore quota / disabled */
  }
  // Force the visibleAnomaly computed to re-evaluate.
  void anomQ.reload();
}

// ── Display-unit helpers for the hero numbers ─────────────────────────
// Fillup-derived values are in the vehicle's own units; convert once here.
const volSrc = computed(() => vehicleVolUnit(vehicles.selectedVehicle));
const distSrc = computed(() => vehicleDistUnit(vehicles.selectedVehicle));
function econ(mpg: number | null | undefined): string {
  return mpg != null && mpg > 0 ? nf(1).format(convEconomyMpg(mpg)) : "—";
}
function ppv(v: number | null | undefined): string {
  return v != null ? fmtMoney(convPricePerVolume(v, volSrc.value), 3) : "—";
}

// Lifetime $/volume. Needs the lifetime fillup VOLUME the backend now
// returns (fuel_volume_total); dividing lifetime dollars by the last-30
// fillups' volume (the old code) overstated it several-fold. When an older
// backend omits the field the sub-line is hidden rather than wrong.
const lifetimePpv = computed<number | null>(() => {
  const c = cooQ.data.value;
  const vol = toNum(c?.fuel_volume_total);
  if (!c || vol == null || vol <= 0 || !(c.fuel_total > 0)) return null;
  return c.fuel_total / vol;
});

// Secondary "Ownership" tiles collapse behind a toggle; remember the choice.
const OWN_KEY = "pitstop_overview_ownership_open";
const ownershipOpen = ref<boolean>(
  (() => {
    try {
      return localStorage.getItem(OWN_KEY) === "1";
    } catch {
      return false;
    }
  })(),
);
function toggleOwnership() {
  ownershipOpen.value = !ownershipOpen.value;
  try {
    localStorage.setItem(OWN_KEY, ownershipOpen.value ? "1" : "0");
  } catch {
    /* ignore */
  }
}

// Recent-fillup rows open the shared FillupModal in edit mode.
const editing = ref<Fillup | null>(null);
function onFillupSaved() {
  void heroFillupsQ.reload();
  void cooQ.reload();
  void vehicles.fetchVehicles().catch(() => {});
}
</script>

<template>
  <div class="overview">
    <header class="head">
      <h1>{{ vehicles.selectedVehicle?.name ?? "Overview" }}</h1>
      <p class="muted" v-if="vehicles.selectedVehicle">
        Last seen {{ vehicles.selectedVehicle.last_seen_at ? fmtRelative(vehicles.selectedVehicle.last_seen_at) : "never" }}
      </p>
    </header>

    <div
      v-if="visibleAnomaly"
      class="anomaly-card"
      :class="`tone-${visibleAnomaly.severity}`"
    >
      <div class="anomaly-icon">
        <AlertTriangle :size="20" aria-hidden="true" />
      </div>
      <div class="anomaly-body">
        <div class="anomaly-headline">{{ visibleAnomaly.headline }}</div>
        <div class="anomaly-detail muted">{{ visibleAnomaly.detail }}</div>
      </div>
      <div class="anomaly-actions">
        <RouterLink
          v-if="visibleAnomaly.deep_link"
          :to="visibleAnomaly.deep_link"
          class="link"
        >Details →</RouterLink>
        <button
          type="button"
          class="ghost"
          @click="dismissAnomaly(visibleAnomaly.fingerprint)"
        >Dismiss</button>
      </div>
    </div>

    <div v-if="!auth.queryOk" class="card need-token">
      <h2>Set up your API tokens</h2>
      <p class="muted">
        pitstop hasn't been authenticated with this browser yet. Add your QUERY token in
        Settings to start loading data.
      </p>
      <RouterLink to="/settings" class="link">Open Settings →</RouterLink>
    </div>

    <StateCard v-else-if="vehicles.loading && !vehicles.loaded" state="loading" title="Loading vehicles…" />
    <StateCard
      v-else-if="vehicles.error && !vehicles.loaded"
      state="error"
      :message="vehicles.error"
      @retry="vehicles.fetchVehicles().catch(() => {})"
    />

    <StateCard v-else-if="vehicles.vehicles.length === 0" state="empty" title="No vehicles yet">
      Add a vehicle on the <RouterLink to="/vehicles">Vehicles</RouterLink> page, or import your
      Fuelio history on the <RouterLink to="/fuel/import">Fuel Import</RouterLink> page.
    </StateCard>

    <template v-else-if="vehicles.selectedVehicle">
      <!-- Four primary tiles. Every tile names the window it covers. -->
      <section class="hero-grid primary" aria-label="Key figures">
        <div class="card hero fuel-gauge" :style="{ '--gauge-accent': gaugeColor }">
          <h2>Fuel level</h2>
          <div class="fuel-gauge-wrap">
            <svg
              class="fuel-gauge-svg"
              viewBox="0 0 220 160"
              role="img"
              :aria-label="heroData.fuelLevelPct != null ? `Fuel ${heroData.fuelLevelPct.toFixed(0)} percent` : 'No fuel reading'"
            >
              <path class="gauge-track" :d="gaugeArcPath(100)" fill="none" stroke-width="14" stroke-linecap="round" />
              <path
                v-if="heroData.fuelLevelPct != null && heroData.fuelLevelPct > 0"
                :d="gaugeArcPath(heroData.fuelLevelPct)"
                fill="none"
                :stroke="gaugeColor"
                stroke-width="14"
                stroke-linecap="round"
              />
              <path class="gauge-tick" :d="gaugeTickPath()" fill="none" stroke-width="1.5" stroke-linecap="round" />
              <text class="gauge-pct" :x="110" :y="104" text-anchor="middle">
                {{ heroData.fuelLevelPct != null ? heroData.fuelLevelPct.toFixed(0) + '%' : '—' }}
              </text>
              <text class="gauge-end" :x="gaugeEnds.e[0] - 4" :y="gaugeEnds.e[1] + 22" text-anchor="middle">E</text>
              <text class="gauge-end" :x="gaugeEnds.f[0] + 4" :y="gaugeEnds.f[1] + 22" text-anchor="middle">F</text>
            </svg>
            <span
              v-if="heroData.estimateStale"
              class="stale-badge"
              :title="`Estimate hasn't been updated by a fillup, trip, or sensor snap in ${heroData.estimateStaleDays} day${heroData.estimateStaleDays === 1 ? '' : 's'}`"
            >stale</span>
          </div>
          <div class="hero-sub muted">
            <template v-if="heroData.fuelGallons != null">
              {{ nf(1).format(heroData.fuelGallons) }} {{ volUnitLabel() }}
            </template>
            <template v-if="heroData.fuelGallons != null && heroData.fuelLevelAge">, </template>
            <template v-if="heroData.fuelSourceLabel">{{ heroData.fuelSourceLabel }}<template v-if="heroData.fuelLevelAge">{{ " " + heroData.fuelLevelAge }}</template></template>
            <template v-else-if="heroData.fuelLevelAge">{{ heroData.fuelLevelAge }}</template>
            <template v-if="heroData.fuelGallons == null && !heroData.fuelLevelAge">no reading yet</template>
          </div>
        </div>

        <div class="card hero">
          <h2>Avg economy</h2>
          <div class="hero-value">
            <span class="big">{{ econ(heroData.mpg90) }}</span>
            <span class="unit">{{ economyUnitLabel() }}</span>
          </div>
          <div class="hero-sub muted">last 90 days, from fill-ups</div>
          <div v-if="econScale" class="hero-trend">
            <ScaleBar
              :value="econScale.value"
              :min="econScale.min"
              :max="econScale.max"
              :normal="econScale.normal"
              label="Average economy against your 12-month range"
              :value-text="`${nf(1).format(econScale.value ?? 0)} ${economyUnitLabel()}`"
            />
            <span class="trend-cap">12-month range <span class="num">{{ nf(1).format(econScale.lo) }}–{{ nf(1).format(econScale.hi) }}</span>; tick is your average</span>
          </div>
        </div>

        <div class="card hero">
          <h2>Gas price</h2>
          <div class="hero-value">
            <span class="big">{{ ppv(heroData.latestPpg) }}</span>
            <span class="unit">/{{ volUnitLabel() }}</span>
          </div>
          <div class="hero-sub muted" v-if="recentFillups[0]">latest fill-up, {{ fmtWhen(recentFillups[0].fillup_date) }}</div>
          <div
            v-if="heroData.ppgDelta != null"
            class="hero-sub"
            :class="{ up: heroData.ppgDelta > 0, down: heroData.ppgDelta < 0 }"
          >
            <span aria-hidden="true">{{ heroData.ppgDelta > 0 ? '▲' : heroData.ppgDelta < 0 ? '▼' : '·' }}</span>
            <span class="num">{{ Math.abs(heroData.ppgDelta).toFixed(1) }}%</span>{{ heroData.ppgDelta > 0 ? " above" : " below" }} your last-30 average
          </div>
          <div
            v-if="heroData.ppgVsRegion != null"
            class="hero-sub"
            :class="{ up: heroData.ppgVsRegion > 0, down: heroData.ppgVsRegion < 0 }"
          >
            <span aria-hidden="true">{{ heroData.ppgVsRegion > 0 ? '▲' : heroData.ppgVsRegion < 0 ? '▼' : '·' }}</span>
            <span class="num">{{ Math.abs(heroData.ppgVsRegion).toFixed(1) }}%</span>{{ (heroData.ppgVsRegion > 0 ? " above " : " below ") + heroData.eiaRegionLabel }}
            <span class="muted small">{{ " (" }}<span class="num">{{ fmtPricePerVolume(heroData.eiaLatest, "gal") }}</span> this week)</span>
          </div>
          <div v-if="priceScale" class="hero-trend">
            <ScaleBar
              :value="priceScale.value"
              :min="priceScale.min"
              :max="priceScale.max"
              :normal="priceScale.normal"
              :label="`Latest price against your last ${priceScale.n} fill-ups`"
              :value-text="ppv(heroData.latestPpg)"
            />
            <span class="trend-cap">range of your last {{ priceScale.n }} fill-ups; tick is their average</span>
          </div>
        </div>

        <div class="card hero">
          <h2>This month</h2>
          <div class="hero-value">
            <span class="big">{{ fmtMoney(heroData.monthCost) }}</span>
          </div>
          <div class="hero-sub muted">
            <template v-if="!heroData.fillupsKnown">{{ heroFillupsQ.error.value ? "couldn't load fill-ups" : "loading fill-ups" }}</template>
            <template v-else-if="heroData.monthCount === 0">no fill-ups yet in {{ heroData.monthName }}</template>
            <template v-else>{{ heroData.monthName }}, {{ heroData.monthCount }} fill-up{{ heroData.monthCount === 1 ? '' : 's' }}</template>
          </div>
          <div v-if="spendBars" class="hero-trend">
            <Sparkline
              :values="spendBars.values"
              kind="bars"
              :label="`Monthly fuel spend, last 12 months`"
            />
            <span v-if="spendBars.avg != null" class="trend-cap">12-mo avg {{ fmtMoney(spendBars.avg, 0) }}</span>
          </div>
        </div>
      </section>

      <CarHealthRow :vehicle-id="vehicleId" />

      <section v-if="spendChart && spendHeadline && spend" class="card spend-yoy">
        <h2>Fuel spend, this year vs last</h2>
        <div class="insight-head">
          <span class="insight-big">{{ spendHeadline.total }}<small>so far in {{ spend.year }}</small></span>
          <span class="insight-sub">{{ spendHeadline.sub }}</span>
        </div>
        <div class="insight-legend">
          <span><i class="sw" style="background: var(--c-accent)"></i>{{ spend.year }}</span>
          <span><i class="sw" style="background: var(--c-compare)"></i>{{ spend.year - 1 }}</span>
        </div>
        <InsightChart
          :data="spendChart.data"
          :options="spendChart.opts"
          :hover="spendChart.hover"
          mode="x"
          :label="`Running fuel spend by day of year, ${spend.year} against ${spend.year - 1}`"
        >
          <template #tip="{ index }">
            <span class="k">{{ spendChart.tips[index].title }}</span><br />
            <b>{{ spendChart.tips[index].main }}</b><br />
            <span class="k">{{ spendChart.tips[index].sub }}</span>
          </template>
        </InsightChart>
      </section>

      <!-- Ownership row: everything else, collapsed by default. -->
      <section class="ownership">
        <button
          type="button"
          class="own-toggle ghost"
          :aria-expanded="ownershipOpen"
          aria-controls="ownership-grid"
          @click="toggleOwnership"
        >
          <ChevronDown :size="14" class="chev" :class="{ open: ownershipOpen }" aria-hidden="true" />
          Ownership
          <span class="muted own-summary" v-if="!ownershipOpen">
            <template v-if="cooQ.data.value">{{ fmtMoney(cooQ.data.value.fuel_total, 0) }} fuel lifetime</template>
            <template v-if="odoHero.currentMi != null"> · {{ fmtOdoKm(odoHero.currentMi) }}</template>
          </span>
        </button>
        <div v-show="ownershipOpen" id="ownership-grid" class="hero-grid secondary">
          <div class="card hero">
            <h2>Cost / {{ distUnitLabel() }}</h2>
            <div class="hero-value">
              <span class="big sm">{{ heroData.costPerMile != null ? fmtMoney(heroData.costPerMile / convDistance(1, distSrc), 3) : '—' }}</span>
              <span class="unit">/{{ distUnitLabel() }}</span>
            </div>
            <div class="hero-sub muted">
              fuel only · last {{ heroFillupsQ.data.value?.items?.length ?? 0 }} fillups
              <template v-if="heroData.totalMiles != null">
                · {{ fmtDistance(heroData.totalMiles, distSrc, 0) }}
              </template>
            </div>
          </div>

          <div class="card hero">
            <h2>Best month</h2>
            <div class="hero-value">
              <span class="big sm">{{ econ(heroData.bestMpg) }}</span>
              <span class="unit">{{ economyUnitLabel() }}</span>
            </div>
            <div class="hero-sub muted">
              monthly avg · last 90 days<template v-if="heroData.worstMpg != null"> · worst {{ fmtMpg(heroData.worstMpg) }}</template>
            </div>
          </div>

          <div class="card hero">
            <h2>Fuel bought</h2>
            <div class="hero-value">
              <span class="big sm">{{ heroData.totalGallons ? nf(0).format(convVolume(heroData.totalGallons, volSrc)) : '—' }}</span>
              <span class="unit">{{ volUnitLabel() }}</span>
            </div>
            <div class="hero-sub muted">
              <template v-if="heroData.fillupsKnown">last {{ heroFillupsQ.data.value?.items?.length ?? 0 }} fill-ups, {{ fmtMoney(heroData.totalCost, 0) }}</template>
              <template v-else>—</template>
            </div>
          </div>

          <div v-if="mpgTrendHero.latest != null" class="card hero">
            <h2>Economy trend</h2>
            <div class="hero-value">
              <span class="big sm">{{ econ(mpgTrendHero.latest) }}</span>
              <span class="unit">{{ economyUnitLabel() }}</span>
            </div>
            <div
              v-if="mpgTrendHero.deltaPct != null"
              class="hero-sub"
              :class="{ up: mpgTrendHero.deltaPct < 0, down: mpgTrendHero.deltaPct > 0 }"
            >
              <span aria-hidden="true">{{ mpgTrendHero.deltaPct > 0 ? '▲' : mpgTrendHero.deltaPct < 0 ? '▼' : '·' }}</span>
              {{ Math.abs(mpgTrendHero.deltaPct).toFixed(1) }}% this year vs last
            </div>
            <div v-else class="hero-sub muted">this calendar year · yearly avg</div>
            <svg v-if="mpgTrendHero.spark" class="hero-spark" viewBox="0 0 100 30" preserveAspectRatio="none" aria-hidden="true">
              <path :d="mpgTrendHero.spark" stroke="var(--chart-1)" stroke-width="1.4" fill="none" />
            </svg>
          </div>

          <div v-if="cooQ.data.value && cooQ.data.value.fuel_total > 0" class="card hero">
            <h2>Fuel cost</h2>
            <div class="hero-value">
              <span class="big sm">{{ fmtMoney(cooQ.data.value.fuel_total, 0) }}</span>
            </div>
            <div class="hero-sub muted">
              lifetime<template v-if="lifetimePpv != null"> · {{ ppv(lifetimePpv) }}/{{ volUnitLabel() }} avg</template>
            </div>
          </div>

          <div v-if="odoHero.currentMi != null" class="card hero">
            <h2>Odometer</h2>
            <div class="hero-value">
              <span class="big sm">{{ fmtInt(convDistance(odoHero.currentMi, 'km')) }}</span>
              <span class="unit">{{ distUnitLabel() }}</span>
            </div>
            <div v-if="odoHero.deltaMi != null" class="hero-sub muted">
              lifetime · +{{ fmtOdoKm(odoHero.deltaMi) }} tracked
              <template v-if="odoHero.milesPerDay != null"> · {{ fmtDistance(odoHero.milesPerDay, 'km', 1) }}/day</template>
            </div>
            <svg v-if="odoHero.spark" class="hero-spark" viewBox="0 0 100 30" preserveAspectRatio="none" aria-hidden="true">
              <path :d="odoHero.spark" stroke="var(--chart-2)" stroke-width="1.4" fill="none" />
            </svg>
          </div>

          <div v-if="hoursQ.data.value && hoursQ.data.value.total_hours > 0" class="card hero">
            <h2>Engine hours</h2>
            <div class="hero-value">
              <span class="big sm">{{ fmtInt(hoursQ.data.value.total_hours) }}</span>
              <span class="unit">hrs</span>
            </div>
            <div class="hero-sub muted">
              lifetime (tracked)
              <template v-if="hoursQ.data.value.hrs_per_100mi != null">
                · {{ hoursQ.data.value.hrs_per_100mi.toFixed(2) }} hrs/100 mi
              </template>
            </div>
          </div>

          <div v-if="cooQ.data.value" class="card hero coo">
            <h2>Lifetime cost / mi</h2>
            <div class="hero-value">
              <span class="big sm">{{ cooQ.data.value.cost_per_mi != null ? fmtMoney(cooQ.data.value.cost_per_mi, 3) : '—' }}</span>
            </div>
            <div class="hero-sub muted">
              <template v-if="cooQ.data.value.purchase_price != null">
                lifetime · {{ fmtMoney(cooQ.data.value.total, 0) }} total
                <template v-if="cooQ.data.value.lifetime_mi != null">
                  · {{ fmtDistance(cooQ.data.value.lifetime_mi, 'mi', 0) }}
                </template>
              </template>
              <RouterLink
                v-else
                :to="{ path: '/vehicles', query: { edit: vehicles.selectedVehicle.id } }"
                class="link"
              >Add purchase price →</RouterLink>
            </div>
            <div v-if="cooQ.data.value.total > 0" class="coo-bar" aria-hidden="true">
              <span
                class="coo-seg coo-purchase"
                :style="{ width: (((cooQ.data.value.purchase_price ?? 0) / cooQ.data.value.total) * 100).toFixed(1) + '%' }"
                :title="`Purchase ${fmtMoney(cooQ.data.value.purchase_price ?? 0, 0)}`"
              />
              <span
                class="coo-seg coo-fuel"
                :style="{ width: ((cooQ.data.value.fuel_total / cooQ.data.value.total) * 100).toFixed(1) + '%' }"
                :title="`Fuel ${fmtMoney(cooQ.data.value.fuel_total, 0)}`"
              />
              <span
                class="coo-seg coo-maint"
                :style="{ width: ((cooQ.data.value.maintenance_total / cooQ.data.value.total) * 100).toFixed(1) + '%' }"
                :title="`Maintenance ${fmtMoney(cooQ.data.value.maintenance_total, 0)}`"
              />
            </div>
          </div>
        </div>
      </section>

      <div class="row-grid">
        <section class="card">
          <h2>
            <Route :size="14" aria-hidden="true" /> Recent trips
            <RouterLink to="/trips" class="more">all →</RouterLink>
          </h2>
          <StateCard v-if="tripsQ.loading.value && !tripsQ.data.value" state="loading" bare />
          <StateCard v-else-if="tripsQ.error.value" state="error" bare :message="tripsQ.error.value" @retry="tripsQ.reload()" />
          <StateCard v-else-if="!tripsQ.data.value || tripsQ.data.value.items.length === 0" state="empty" bare title="No trips yet." />
          <ul v-else class="recent">
            <li v-for="t in tripsQ.data.value.items" :key="t.id">
              <RouterLink :to="`/trips/${t.id}`">
                <span>{{ fmtWhen(t.started_at, { withTime: true }) }}</span>
                <span class="muted">{{ fmtDistanceKm(t.distance_km ?? null) }}</span>
              </RouterLink>
            </li>
          </ul>
        </section>

        <section class="card">
          <h2>
            <Fuel :size="14" aria-hidden="true" /> Recent fillups
            <RouterLink to="/fuel" class="more">all →</RouterLink>
          </h2>
          <StateCard v-if="heroFillupsQ.loading.value && !heroFillupsQ.data.value" state="loading" bare />
          <StateCard v-else-if="heroFillupsQ.error.value" state="error" bare :message="heroFillupsQ.error.value" @retry="heroFillupsQ.reload()" />
          <StateCard v-else-if="recentFillups.length === 0" state="empty" bare title="No fillups recorded." />
          <ul v-else class="recent">
            <li v-for="f in recentFillups" :key="f.id">
              <button type="button" class="row-btn" :aria-label="`Edit fillup from ${fmtDate(f.fillup_date)}`" @click="editing = f">
                <span>{{ fmtWhen(f.fillup_date) }}</span>
                <span class="muted">
                  {{ fmtVolume(f.fuel_volume, volSrc, 1) }} · {{ fmtMpg(f.mpg) }} · {{ fmtMoney(f.price_total) }}
                </span>
              </button>
            </li>
          </ul>
        </section>

        <section class="card">
          <h2>
            <AlertTriangle :size="14" aria-hidden="true" /> Active DTCs
            <RouterLink to="/dtcs" class="more">all →</RouterLink>
          </h2>
          <StateCard v-if="dtcsQ.loading.value && !dtcsQ.data.value" state="loading" bare />
          <StateCard v-else-if="dtcsQ.error.value" state="error" bare :message="dtcsQ.error.value" @retry="dtcsQ.reload()" />
          <StateCard v-else-if="!dtcsQ.data.value || dtcsQ.data.value.length === 0" state="empty" bare title="No active codes." />
          <ul v-else class="recent">
            <li v-for="d in dtcsQ.data.value" :key="d.id">
              <span><code>{{ d.code }}</code> {{ d.description ?? "" }}</span>
            </li>
          </ul>
        </section>

        <section v-if="tires" class="card">
          <h2>
            <Gauge :size="14" aria-hidden="true" /> Tires
            <span v-if="tires.age" class="muted tires-age">updated {{ tires.age }}</span>
          </h2>
          <TpmsGrid
            :pressure-kpa="tires.pressure"
            :temp-c="tires.temp"
            :placard="tirePlacard"
            :ts-ms="tires.ts"
            :now-ms="tireNow"
          />
        </section>

        <OilLifeCard />

        <section v-if="battery" class="card battery">
          <h2>
            Battery, resting voltage
            <span class="band-pill" :class="battery.band">{{ battery.pill }}</span>
          </h2>
          <div class="insight-head">
            <span class="insight-big">{{ battery.latest.toFixed(2) }}<small>V</small></span>
            <span class="insight-sub">latest day · {{ battery.days }} day{{ battery.days === 1 ? "" : "s" }} with data</span>
          </div>
          <InsightChart
            :data="battery.data"
            :options="battery.opts"
            :hover="battery.hover"
            mode="xy"
            :label="`Daily battery voltage over ${battery.days} days`"
          >
            <template #tip="{ index }">
              <span class="k">{{ battery.tips[index].title }}</span><br />
              <b>{{ battery.tips[index].main }}</b>
            </template>
          </InsightChart>
          <p class="muted small battery-note">{{ battery.sentence }}</p>
        </section>
      </div>

      <FillupModal
        v-if="editing"
        :vehicle="vehicles.selectedVehicle"
        :initial="editing"
        :station-suggestions="[]"
        :all-vehicles="vehicles.vehicles"
        @close="editing = null"
        @saved="onFillupSaved"
      />
    </template>
  </div>
</template>

<style scoped>
.overview {
  display: flex;
  flex-direction: column;
  gap: 1.2rem;
}
.head h1 {
  margin-bottom: 0.2rem;
}
.tires-age {
  margin-left: auto;
  font-size: var(--fs-xs);
  font-weight: 400;
  text-transform: none;
  letter-spacing: 0;
}
.hero-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 0.8rem;
}
.hero-grid.primary {
  grid-template-columns: repeat(4, minmax(0, 1fr));
}
@media (max-width: 1000px) {
  .hero-grid.primary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
.hero-grid.secondary {
  margin-top: 0.6rem;
}
.hero-value .big.sm {
  font-size: 1.5rem;
}
.ownership {
  display: flex;
  flex-direction: column;
}
.own-toggle {
  align-self: flex-start;
  display: inline-flex;
  align-items: center;
  gap: 0.4rem;
  padding: 0.35rem 0.5rem;
  font-size: 11px;
  color: var(--c-ink2);
}
.own-summary {
  text-transform: none;
  letter-spacing: 0;
  font-size: var(--fs-sm);
  font-family: 'Geist Mono', ui-monospace, monospace;
}
.chev {
  transition: transform 120ms;
  transform: rotate(-90deg);
}
.chev.open {
  transform: none;
}
.row-btn {
  display: flex;
  justify-content: space-between;
  width: 100%;
  background: transparent;
  border: 0;
  padding: 0;
  border-radius: 0;
  font-weight: 400;
  color: var(--c-ink1);
  text-align: left;
  gap: 0.5rem;
}
.row-btn:hover:not(:disabled) {
  background: transparent;
  color: var(--c-ink0);
}
.hero {
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
}
.hero h2 {
  font-size: 11px;
  font-weight: 500;
  color: var(--c-ink3);
  margin: 0;
}
.hero-value {
  display: flex;
  align-items: baseline;
  gap: 0.35rem;
}
.hero-value .big {
  font-family: 'Geist Mono', ui-monospace, monospace;
  font-size: 2rem;
  font-weight: 500;
  letter-spacing: -0.04em;
  line-height: 1.0;
  font-variant-numeric: tabular-nums;
  color: var(--c-ink0);
}
.hero-value .unit {
  font-family: 'Geist', sans-serif;
  font-size: 0.9rem;
  color: var(--c-ink3);
  font-weight: 500;
}
/* Prose in Geist; figures inside get .num (mono, tabular). Mono for whole
   sentences read as costume, not data. */
.hero-sub {
  font-size: var(--fs-sm);
  color: var(--c-ink2);
  font-variant-numeric: tabular-nums;
}
.hero-sub.up {
  color: var(--c-danger);
}
.hero-sub.down {
  color: var(--c-success);
}
.hero-trend {
  margin-top: auto;
  padding-top: 0.5rem;
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
}
.trend-cap {
  font-size: var(--fs-xs);
  color: var(--c-ink2);
  font-variant-numeric: tabular-nums;
}
.hero-spark {
  display: block;
  width: 100%;
  height: 30px;
  margin-top: 0.4rem;
  opacity: 0.75;
}
.hero.fuel-gauge {
  border: 1.5px solid var(--gauge-accent, var(--c-line0));
  transition: border-color 200ms ease;
}
.fuel-gauge-wrap {
  position: relative;
  width: 100%;
  margin: 0.1rem 0 0.1rem 0;
}
.fuel-gauge-svg {
  display: block;
  width: 100%;
  height: auto;
}
.gauge-track {
  stroke: var(--c-line0);
}
.gauge-tick {
  stroke: var(--c-ink3);
  opacity: 0.7;
}
.gauge-pct {
  font-family: 'Geist Mono', ui-monospace, monospace;
  font-size: 36px;
  font-weight: 600;
  letter-spacing: -0.04em;
  font-variant-numeric: tabular-nums;
  fill: var(--c-ink0);
}
.gauge-end {
  font-family: 'Geist', sans-serif;
  font-size: 12px;
  font-weight: 700;
  fill: var(--c-ink3);
}
.fuel-gauge-svg {
  max-height: 150px;
}
.stale-badge {
  position: absolute;
  top: 4px;
  right: 4px;
  font-family: 'Geist', sans-serif;
  font-size: var(--fs-xs);
  font-weight: 700;
  padding: 1px 5px;
  border-radius: 999px;
  color: var(--c-warn);
  background: var(--c-warn-soft);
  border: 1px solid rgba(255, 176, 32, 0.4);
  cursor: help;
}
.row-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 1rem;
}
.recent {
  list-style: none;
  padding: 0;
  margin: 0;
  display: flex;
  flex-direction: column;
}
.recent li {
  display: flex;
  justify-content: space-between;
  padding: 0.5rem 0;
  border-bottom: 1px solid var(--c-line0);
  font-size: 0.9rem;
}
.recent li .muted {
  font-family: 'Geist Mono', ui-monospace, monospace;
  font-variant-numeric: tabular-nums;
  font-size: var(--fs-sm);
}
.recent li:last-child {
  border-bottom: none;
}
.recent a {
  display: flex;
  justify-content: space-between;
  width: 100%;
  color: var(--c-ink1);
}
.recent a:hover {
  color: var(--c-ink0);
}
.card h2 {
  display: flex;
  align-items: center;
  gap: 0.4rem;
}
.more {
  margin-left: auto;
  color: var(--c-ink2);
  font-size: var(--fs-xs);
  text-transform: none;
  letter-spacing: 0;
  font-weight: 500;
}
.need-token .link {
  display: inline-block;
  margin-top: 0.6rem;
}
.anomaly-card {
  display: grid;
  grid-template-columns: auto 1fr auto;
  gap: 0.85rem;
  align-items: center;
  padding: 0.75rem 1rem;
  border-radius: var(--r-md);
  border: 1px solid;
  background: var(--c-surface);
}
.anomaly-card.tone-warn {
  border-color: rgba(255, 176, 32, 0.4);
  background: linear-gradient(0deg, var(--c-warn-soft), transparent);
}
.anomaly-card.tone-danger {
  border-color: rgba(255, 58, 46, 0.4);
  background: linear-gradient(0deg, var(--c-danger-soft), transparent);
}
.anomaly-icon {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border-radius: 50%;
  background: var(--c-bg3);
  color: var(--c-warn);
}
.anomaly-card.tone-danger .anomaly-icon {
  color: var(--c-danger);
}
.anomaly-body {
  display: flex;
  flex-direction: column;
  gap: 0.15rem;
  min-width: 0;
}
.anomaly-headline {
  font-weight: 600;
  font-size: 0.95rem;
}
.anomaly-detail {
  font-size: var(--fs-sm);
}
.anomaly-actions {
  display: flex;
  gap: 0.5rem;
  align-items: center;
  flex: none;
}
.coo-bar {
  display: flex;
  height: 6px;
  margin-top: 0.5rem;
  border-radius: 3px;
  overflow: hidden;
  background: var(--c-bg3);
}
.coo-seg {
  display: inline-block;
  height: 100%;
}
.coo-purchase { background: var(--chart-4); }
.coo-fuel    { background: var(--chart-1); }
.coo-maint   { background: var(--chart-3); }
.battery h2 {
  display: flex;
  align-items: center;
  gap: 0.5rem;
}
.band-pill {
  margin-left: auto;
  padding: 0.05rem 0.5rem;
  border-radius: 999px;
  font-size: var(--fs-xs);
  font-weight: 600;
}
.band-pill.good {
  color: var(--c-success);
  background: var(--c-success-soft);
}
.band-pill.fair {
  color: var(--c-warn);
  background: var(--c-warn-soft);
}
.band-pill.low {
  color: var(--c-danger);
  background: var(--c-danger-soft);
}
.battery-note {
  margin: 0.4rem 0 0;
}
.spend-yoy h2,
.battery h2 {
  margin-bottom: 0.4rem;
}
</style>
