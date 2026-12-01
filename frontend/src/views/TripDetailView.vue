<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute, useRouter, RouterLink } from "vue-router";
import StateCard from "@/components/StateCard.vue";
import { useAsync } from "@/composables/useAsync";
import * as api from "@/api/endpoints";
import type uPlot from "uplot";
import TripLanes, { type Lane } from "@/components/charts/TripLanes.vue";
import MapLibreMap from "@/components/charts/MapLibreMap.vue";
import TripTiresChart from "@/components/charts/TripTiresChart.vue";
import { buildTireChart, fillForwardWithin, hasTireData, tireWarmupC, type TireChartKind } from "@/lib/tripTires";
import {
  TIRE_CORNERS,
  TIRE_CORNER_COLOR,
  HARD_BRAKE_BAR,
  PSI_PER_BAR,
  MISFIRE_CYLINDERS,
  fToC,
  gearLabel,
  misfireMetric,
  fmtBrakePsi,
  fmtTempRiseC,
  fmtPlacardDelta,
  fmtTirePressure,
  kpaToPsi,
  placardBaselinesPsi,
  placardLabel,
  placardPsiText,
  tpmsReadings,
  type TireCorner,
  type TirePlacard,
} from "@/lib/vehicleSignals";
import {
  fmtTripTitle,
  fmtClockTime,
  fmtDuration,
  fmtDistanceKm,
  fmtSpeedKph,
  fmtRpm,
  fmtVolumeL,
  fmtTempC,
  fmtWindKph,
  fmtElevationM,
  fmtOdoKm,
  fmtMpg,
  fmtInt,
} from "@/composables/useFormat";
import { WMO_CODE } from "@/api/types";
import { useUnitsStore } from "@/stores/units";

function weatherEmoji(code: number | null | undefined): string {
  if (code == null) return "—";
  return WMO_CODE[code]?.icon ?? "·";
}
import { ChevronLeft, ChevronRight, RefreshCw } from "lucide-vue-next";

const route = useRoute();
const router = useRouter();
const tripId = computed(() => String(route.params.id ?? ""));

const { data: trip, loading, error, reload } = useAsync(
  () => api.getTrip(tripId.value),
  [tripId],
);
// Route polyline now comes from /trips/{id}/route which queries the
// dedicated gps_points hypertable. The legacy `samples.gps_lat/gps_lon`
// path is kept for backwards-compat with trips ingested before v0.1.78.
const { data: routeData } = useAsync(
  () => api.getTripRoute(tripId.value),
  [tripId],
);

// "This trip vs your average" baseline (Task #112). Fetches the
// vehicle's mean stats for trips in the same distance bucket. The
// computed flips active once `trip` resolves so we only fire once
// per detail page open. Backend returns `sufficient: false` when
// the bucket has < 5 samples and we hide the panel in that case.
const baselineKey = computed(() => {
  if (!trip.value || !trip.value.vehicle_id || trip.value.distance_km == null) {
    return null;
  }
  return `${trip.value.vehicle_id}:${trip.value.distance_km}`;
});
const { data: baseline } = useAsync(
  async () => {
    if (!trip.value || !trip.value.vehicle_id || trip.value.distance_km == null) {
      return null;
    }
    return api.getTripBaseline(trip.value.vehicle_id, trip.value.distance_km);
  },
  [baselineKey],
);

interface BaselineRow { label: string; thisTrip: string; avg: string; deltaPct: number | null }

/** Trip fuel economy in US mpg (null when fuel reading is too small to mean
 *  anything). Rendered through fmtMpg so metric users see L/100km. */
const tripMpg = computed<number | null>(() => {
  const t = trip.value;
  if (!t || t.distance_km == null || t.fuel_used_l == null || t.fuel_used_l <= 0.4) return null;
  const mpg = (t.distance_km * 0.621371) / (t.fuel_used_l * 0.264172);
  return mpg > 1 && mpg < 100 ? mpg : null;
});
const baselineRows = computed<BaselineRow[]>(() => {
  if (!trip.value || !baseline.value || !baseline.value.sufficient) return [];
  const t = trip.value;
  const b = baseline.value;
  const rows: BaselineRow[] = [];

  if (b.avg_duration_s != null && t.duration_s != null) {
    const tMin = Math.round(t.duration_s / 60);
    const aMin = Math.round(b.avg_duration_s / 60);
    rows.push({
      label: "Duration",
      thisTrip: `${tMin} min`,
      avg: `${aMin} min`,
      deltaPct: aMin > 0 ? ((tMin - aMin) / aMin) * 100 : null,
    });
  }
  if (b.avg_speed_kph != null && t.avg_speed_kph != null) {
    rows.push({
      label: "Avg speed",
      thisTrip: fmtSpeedKph(t.avg_speed_kph),
      avg: fmtSpeedKph(b.avg_speed_kph),
      deltaPct: b.avg_speed_kph > 0 ? ((t.avg_speed_kph - b.avg_speed_kph) / b.avg_speed_kph) * 100 : null,
    });
  }
  if (b.avg_max_speed_kph != null && t.max_speed_kph != null) {
    rows.push({
      label: "Top speed",
      thisTrip: fmtSpeedKph(t.max_speed_kph),
      avg: fmtSpeedKph(b.avg_max_speed_kph),
      deltaPct: b.avg_max_speed_kph > 0 ? ((t.max_speed_kph - b.avg_max_speed_kph) / b.avg_max_speed_kph) * 100 : null,
    });
  }
  const tMpg = tripMpg.value;
  if (b.avg_mpg != null && tMpg != null) {
    rows.push({
      label: "Economy",
      thisTrip: fmtMpg(tMpg),
      avg: fmtMpg(b.avg_mpg),
      // Delta on mpg regardless of display unit: "+8 %" = 8 % more efficient.
      deltaPct: b.avg_mpg > 0 ? ((tMpg - b.avg_mpg) / b.avg_mpg) * 100 : null,
    });
  }
  return rows;
});

// Helper for color tone on the delta cell. MPG / speed: positive
// = green ("better than average"). Duration: positive = red
// ("slower than average"). Top speed: positive = neutral-yellow
// (faster, but not necessarily better).
function deltaTone(label: string, pct: number): string {
  if (Math.abs(pct) < 3) return "neutral";
  const goodIfPositive = label === "Economy" || label === "Avg speed";
  const goodIfNegative = label === "Duration";
  if (goodIfPositive) return pct > 0 ? "good" : "bad";
  if (goodIfNegative) return pct < 0 ? "good" : "bad";
  return "neutral";
}

// Build uPlot data + options from samples. See chartData / chartOpts below —
// data and options are split so a Smooth-chip toggle (data-only) hits
// UPlotChart's setData() path instead of a full rebuild.

// Display-unit resolution for the chart. Everything else on this page already
// renders through useFormat (which reads the units store), but the series table
// below used to hard-code the imperial branch — a metric user got °F values
// under a "°F" axis and mph under "mph". That's the same class of bug
// AnalyticsView already fixed for its coolant chart, and it's fixed here the
// same way: derive the table from `imperial` rather than assuming it. For an
// imperial vehicle every existing row evaluates to exactly what it did before,
// so this is a no-op for the current fleet.
const units = useUnitsStore();
const imperial = computed(() => units.resolved === "imperial");

// Series definitions keyed on metric name. Each defines its display
// label, stroke color, axis scale, and a transform from canonical SI
// units to the display unit (kph→mph, °C→°F, etc).
interface TripSeries {
  metric: string;
  label: string;
  stroke: string;
  scale: string;
  axisLabel: string;
  transform: (v: number) => number;
  defaultVisible: boolean;
  /** Fixed decimal places for axis ticks and the legend readout. Omit to let
   *  uPlot pick its own precision. Needed by the near-1.0 ratio series
   *  (commanded_afr_ratio / o2_s1_lambda live in 0.98–1.02), which otherwise
   *  render as a column of identical "1"s on both the axis and the legend. */
  decimals?: number;
  /** Forward-fill limit in seconds. Omit for the default unlimited carry
   *  (right for slow metrics like fuel or coolant); set it where a held value
   *  would lie across a dropout — a brake press carried for minutes reads as
   *  the pedal held down. */
  maxCarryS?: number;
  /** Text for one (display-unit) value, used for the readout and the axis
   *  ticks. For discrete codes that read as words, not numbers (gear). */
  format?: (v: number) => string;
  /** Draw as a step line (discrete states: gear, cylinder count, counters). */
  step?: boolean;
  /** Lanes sharing a rangeKey share ONE y range. Each lane is its own chart,
   *  so without this a bank-to-bank gap (fuel trims) or a misfire step on one
   *  cylinder would be auto-scaled away — every lane fills its own height. */
  rangeKey?: string;
  /** Fixed y range in display units (overrides auto-scaling). */
  range?: [number, number];
}

// Rebuilt when the resolved unit system flips. `visibleSeries` → `chartOpts`
// depend on this, so a units change triggers a chart rebuild — correct, and
// rare enough not to matter.
const TRIP_SERIES = computed<TripSeries[]>(() => {
  const imp = imperial.value;
  const cToDisp = (v: number) => (imp ? (v * 9) / 5 + 32 : v);
  const degUnit = imp ? "°F" : "°C";
  // Pressures are stored in kPa and read psi for an imperial user — ONE policy
  // for every pressure series. MAP used to be pinned to kPa while the fuel rail
  // converted, so a single chart showed two pressures under two unit systems
  // and disagreed with the Live view (which hardcoded kPa) about the very same
  // fuel-rail metric. Matches Android's UnitFormat.Quantity.PressureKpa and the
  // web's fmtPressureKpa.
  const kpaToDisp = (v: number) => (imp ? v * 0.145038 : v);
  const presUnit = imp ? "psi" : "kPa";
  // engine_fuel_rate arrives in g/s (the ECU's own burn figure, PID 0x9D).
  // g/s → L/h is ×3600 ÷ 749.9 g/L (gasoline density); L → US gal ×0.264172.
  const GASOLINE_G_PER_L = 749.9;
  const L_PER_US_GAL = 0.264172;
  const litresToDisp = (l: number) => (imp ? l * L_PER_US_GAL : l);
  // gear_position: 0 = P/N, 1..9 forward, 15 = R. Reverse is redrawn at -1 so
  // the axis reads R · P/N · D1…D9 in order instead of parking R far above
  // ninth gear and squashing the forward gears into the bottom half.
  const GEAR_R_CODE = 15;
  const GEAR_R_LANE = -1;
  const gearToLane = (v: number) => (Math.round(v) === GEAR_R_CODE ? GEAR_R_LANE : v);
  const gearText = (v: number) =>
    !Number.isInteger(v) ? "" : gearLabel(v === GEAR_R_LANE ? GEAR_R_CODE : v);
  const intText = (v: number) => (Number.isInteger(v) ? String(v) : "");
  const fuelRate = (gPerS: number) => {
    const litresPerHour = (gPerS * 3600) / GASOLINE_G_PER_L;
    return imp ? litresPerHour * L_PER_US_GAL : litresPerHour;
  };
  return [
    { metric: "vehicle_speed",          label: imp ? "Speed (mph)" : "Speed (km/h)", stroke: "#2f81f7", scale: "speed",   axisLabel: imp ? "mph" : "km/h",   transform: (v) => (imp ? v * 0.621371 : v), defaultVisible: true },
    { metric: "engine_rpm",             label: "RPM",                                stroke: "#3fb950", scale: "rpm",     axisLabel: "rpm",                  transform: (v) => v,                       defaultVisible: true },
    { metric: "coolant_temp",           label: `Coolant (${degUnit})`,               stroke: "#d29922", scale: "temp",    axisLabel: degUnit,                transform: cToDisp,                        defaultVisible: false },
    { metric: "throttle_position",      label: "Throttle (%)",                       stroke: "#a78bfa", scale: "pct",     axisLabel: "%",                    transform: (v) => v,                       defaultVisible: false },
    { metric: "engine_load",            label: "Load (%)",                           stroke: "#ec4899", scale: "pct",     axisLabel: "%",                    transform: (v) => v,                       defaultVisible: false },
    { metric: "manifold_pressure",      label: `MAP (${presUnit})`,                  stroke: "#06b6d4", scale: "kpa",     axisLabel: presUnit,               transform: kpaToDisp,                      defaultVisible: false },
    { metric: "maf_air_flow",           label: "MAF (g/s)",                          stroke: "#14b8a6", scale: "maf",     axisLabel: "g/s",                  transform: (v) => v,                       defaultVisible: false },
    { metric: "fuel_level",             label: "Fuel (%)",                           stroke: "#f97316", scale: "pct",     axisLabel: "%",                    transform: (v) => v,                       defaultVisible: false },
    { metric: "control_module_voltage", label: "Battery (V)",                        stroke: "#facc15", scale: "volt",    axisLabel: "V",                    transform: (v) => v,                       defaultVisible: false },
    { metric: "intake_air_temp",        label: `Intake (${degUnit})`,                stroke: "#94a3b8", scale: "temp",    axisLabel: degUnit,                transform: cToDisp,                        defaultVisible: false },

    // --- Fuel + exhaust -------------------------------------------------
    // All default-hidden: the chart is already busy with the three
    // always-on series, and these are diagnostic add-ons the user opts
    // into. Anyone opening a trip today sees exactly what they saw before.
    //
    // Fuel rate gets its own scale rather than sharing "maf" — both are
    // mass/volume flows but they're an order of magnitude apart, so
    // sharing would flatten one of them.
    { metric: "engine_fuel_rate",       label: imp ? "Fuel rate (gal/h)" : "Fuel rate (L/h)", stroke: "#e11d48", scale: "fuelrate", axisLabel: imp ? "gal/h" : "L/h", transform: fuelRate,                       defaultVisible: false },
    // Deliberately NOT converted to lb/h — MAF above is likewise left in
    // its native g/s, and kg/h is how the PID is quoted. Flip both together
    // if imperial mass flow is ever wanted.
    { metric: "engine_exhaust_flow",    label: "Exhaust (kg/h)",                     stroke: "#a3e635", scale: "exflow",  axisLabel: "kg/h",                 transform: (v) => v,                       defaultVisible: false },
    // Catalyst temps get a scale of their own instead of joining "temp":
    // they run ~1040 °F against a ~195 °F coolant line, so sharing an axis
    // would squash coolant and intake into a flat band at the bottom.
    // B1/B2 share one scale with each other because their *divergence* is
    // the diagnostic — on separate axes a split would be invisible.
    { metric: "catalyst_temp_b1",       label: `Cat B1 (${degUnit})`,                stroke: "#f0abfc", scale: "cattemp", axisLabel: `${degUnit} cat`,       transform: cToDisp,                        defaultVisible: false },
    { metric: "catalyst_temp_b2",       label: `Cat B2 (${degUnit})`,                stroke: "#d946ef", scale: "cattemp", axisLabel: `${degUnit} cat`,       transform: cToDisp,                        defaultVisible: false },
    // Commanded vs measured: one shared "lambda" scale is mandatory here —
    // the whole point of the pair is reading the gap between them, which
    // only means anything when both sit on the same axis. Unitless, so no
    // imperial branch; 3 decimals because the interesting range is
    // 0.98–1.02 and 2 decimals quantises the signal away.
    { metric: "commanded_afr_ratio",    label: "AFR cmd (λ)",                        stroke: "#0d9488", scale: "lambda",  axisLabel: "λ",                    transform: (v) => v,                       defaultVisible: false, decimals: 3 },
    { metric: "o2_s1_lambda",           label: "O2 lambda (λ)",                      stroke: "#5eead4", scale: "lambda",  axisLabel: "λ",                    transform: (v) => v,                       defaultVisible: false, decimals: 3 },
    // ~3500 kPa on this fleet. Same pressure policy as MAP above — both
    // convert, so the chart never mixes unit systems within one dimension.
    { metric: "fuel_rail_pressure",     label: `Rail press (${presUnit})`,           stroke: "#fb7185", scale: "railp",   axisLabel: presUnit,               transform: kpaToDisp,                      defaultVisible: false },

    // --- Distance -------------------------------------------------------
    // Absolute odometer, already offset-corrected by the API (get_trip
    // subtracts vehicles.odometer_offset_km), so these values match the
    // dash. Its own scale, necessarily: ~200 000 on one axis with anything
    // else would flatten every other series into the baseline.
    // Published by the WiCAN only — absent on a cellular-only trip, where
    // the chip dims like any other unpolled metric.
    { metric: "odometer",               label: imp ? "Odometer (mi)" : "Odometer (km)", stroke: "#8b949e", scale: "odo", axisLabel: imp ? "mi" : "km",   transform: (v) => (imp ? v * 0.621371 : v), defaultVisible: false, decimals: 0 },

    // --- Braking --------------------------------------------------------
    // Line pressure: stored/served in bar, drawn in psi for every unit
    // system (see fmtBrakePsi). The API buckets it by MAX so a 1-s press keeps its
    // height. Carried at most 3 s: past that a dropout is a gap, not a
    // held pedal.
    { metric: "brake_pressure",         label: "Brake (psi)",                        stroke: "#ef4444", scale: "brake",   axisLabel: "psi",                  transform: (v) => Math.max(0, v) * PSI_PER_BAR,          defaultVisible: false, decimals: 0, maxCarryS: 3 },

    // --- Honda Mode 22 (WiCAN firmware-6 profile / phone Mode 22 poll) ---
    // ATF shares the coolant/intake "temp" family: same unit, same warm-up
    // story, and the lag between ATF and coolant is the point.
    { metric: "atf_temp",               label: `ATF (${degUnit})`,                   stroke: "#fbbf24", scale: "temp",    axisLabel: degUnit,                transform: cToDisp,                        defaultVisible: false },
    // Discrete gear code, step-drawn. The API buckets it by last value (an
    // average over a shift would read "gear 4.5"). Readout/axis go through
    // vehicleSignals.gearLabel, the same text Live shows.
    { metric: "gear_position",          label: "Gear",                               stroke: "#818cf8", scale: "gear",    axisLabel: "gear",                 transform: gearToLane,                     defaultVisible: false, format: gearText, step: true },
    // 6, or 3 while VCM has a bank off. Pinned to 0..6 so a trip that never
    // drops to 3 doesn't auto-scale a flat 6 into the middle of the lane.
    { metric: "active_cylinders",       label: "Cylinders",                          stroke: "#4ade80", scale: "cyl",     axisLabel: "cyl",                  transform: (v) => v,                       defaultVisible: false, format: intText, step: true, range: [0, 6] },
    // Cumulative per-cylinder counters on one shared range: a step on one
    // lane only stands out if the other five are drawn against the same
    // axis. Pastel ramp so six lanes stay apart on the dark surface.
    ...MISFIRE_CYLINDERS.map((n, i): TripSeries => ({
      metric: misfireMetric(n),
      label: `Misfire cyl ${n}`,
      stroke: ["#fda4af", "#fdba74", "#fde047", "#86efac", "#93c5fd", "#c4b5fd"][i],
      scale: "misfire",
      axisLabel: "count",
      transform: (v) => v,
      defaultVisible: false,
      decimals: 0,
      step: true,
      rangeKey: "misfire",
    })),
    // The cluster's own damped litres (what the fuel snap prefers), next to
    // the raw % series above — the gap between them is tank slosh.
    { metric: "fuel_level_l",           label: imp ? "Dash fuel (gal)" : "Dash fuel (L)", stroke: "#fdba74", scale: "fuelvol", axisLabel: imp ? "gal" : "L",  transform: litresToDisp,                   defaultVisible: false, decimals: 1 },
    // Arrives in °F from the cluster; normalise to °C first so it goes
    // through the same cToDisp as every other temperature.
    { metric: "ambient_air_temp_f",     label: `Outside (${degUnit})`,               stroke: "#67e8f9", scale: "temp",    axisLabel: degUnit,                transform: (v) => cToDisp(fToC(v)),        defaultVisible: false },
    // Fuel trims, %. One shared range across all four: the bank-to-bank gap
    // is the diagnostic, which separately auto-scaled lanes would hide.
    { metric: "stft_b1",                label: "STFT B1 (%)",                        stroke: "#34d399", scale: "trim",    axisLabel: "%",                    transform: (v) => v,                       defaultVisible: false, decimals: 1, rangeKey: "trim" },
    { metric: "stft_b2",                label: "STFT B2 (%)",                        stroke: "#a7f3d0", scale: "trim",    axisLabel: "%",                    transform: (v) => v,                       defaultVisible: false, decimals: 1, rangeKey: "trim" },
    { metric: "ltft_b1",                label: "LTFT B1 (%)",                        stroke: "#f9a8d4", scale: "trim",    axisLabel: "%",                    transform: (v) => v,                       defaultVisible: false, decimals: 1, rangeKey: "trim" },
    { metric: "ltft_b2",                label: "LTFT B2 (%)",                        stroke: "#fbcfe8", scale: "trim",    axisLabel: "%",                    transform: (v) => v,                       defaultVisible: false, decimals: 1, rangeKey: "trim" },
    // EVAP purge duty. commanded_egr stays off the chart: this PCM answers
    // it as a constant 0, which reads as "EGR failed" (see trips.py).
    { metric: "commanded_evap_purge",   label: "EVAP purge (%)",                     stroke: "#bef264", scale: "pct",     axisLabel: "%",                    transform: (v) => v,                       defaultVisible: false },

    // Derived series — computed below from successive vehicle_speed
    // samples (dv/dt → m/s², converted to g). Won't be found in
    // pid_readings; the chart loop synthesises the column.
    { metric: "acceleration",           label: "Accel (g)",                          stroke: "#fb923c", scale: "accel",   axisLabel: "g",                    transform: (v) => v,                       defaultVisible: false },
  ];
});

// Chip groups for the metric picker. Lane order follows TRIP_SERIES within
// the group order below, so Speed and RPM always sit on top.
type SeriesGroup = "Drive" | "Transmission" | "Engine" | "Fuel" | "Air" | "Emissions";
const SERIES_GROUPS: SeriesGroup[] = ["Drive", "Transmission", "Engine", "Fuel", "Air", "Emissions"];
const GROUP_OF: Record<string, SeriesGroup> = {
  vehicle_speed: "Drive",
  engine_rpm: "Drive",
  throttle_position: "Drive",
  engine_load: "Drive",
  acceleration: "Drive",
  odometer: "Drive",
  brake_pressure: "Drive",
  coolant_temp: "Engine",
  control_module_voltage: "Engine",
  fuel_rail_pressure: "Engine",
  fuel_level: "Fuel",
  engine_fuel_rate: "Fuel",
  commanded_afr_ratio: "Fuel",
  o2_s1_lambda: "Fuel",
  intake_air_temp: "Air",
  manifold_pressure: "Air",
  maf_air_flow: "Air",
  catalyst_temp_b1: "Emissions",
  catalyst_temp_b2: "Emissions",
  engine_exhaust_flow: "Emissions",
  atf_temp: "Transmission",
  gear_position: "Transmission",
  active_cylinders: "Engine",
  ...Object.fromEntries(MISFIRE_CYLINDERS.map((n) => [misfireMetric(n), "Engine" as const])),
  fuel_level_l: "Fuel",
  stft_b1: "Fuel",
  stft_b2: "Fuel",
  ltft_b1: "Fuel",
  ltft_b2: "Fuel",
  ambient_air_temp_f: "Air",
  commanded_evap_purge: "Emissions",
};
function groupOf(metric: string): SeriesGroup {
  return GROUP_OF[metric] ?? "Engine";
}
const seriesByGroup = computed(() =>
  SERIES_GROUPS.map((g) => ({
    group: g,
    series: TRIP_SERIES.value.filter((s) => groupOf(s.metric) === g),
  })).filter((g) => g.series.length > 0),
);
/** "Speed (mph)" → { name: "Speed", unit: "mph" }. */
function splitLabel(label: string): { name: string; unit: string } {
  const m = /^(.*?)\s*\((.*)\)$/.exec(label);
  return m ? { name: m[1], unit: m[2] } : { name: label, unit: "" };
}

// Metrics in TRIP_SERIES that are computed in the frontend rather
// than fetched from pid_readings.
const DERIVED_METRICS = new Set(["acceleration"]);

// Set of metric names that actually have at least one non-null
// sample in THIS trip. Powers the chip-dimming so the user can
// tell at a glance which toggles are useful — flipping on a
// metric the WiCAN profile doesn't poll just shows an empty line.
const metricsWithData = computed<Set<string>>(() => {
  const out = new Set<string>();
  const samples = trip.value?.samples ?? [];
  for (const s of samples as Array<{ metric?: string; value_num?: number | null }>) {
    if (s.metric && s.value_num != null) out.add(s.metric);
  }
  // Derived metrics have data if their inputs do.
  if (out.has("vehicle_speed")) out.add("acceleration");
  return out;
});

// Persisted visibility selection — survives reload + revisit. The key was
// bumped when the timeline became stacked lanes (each visible metric now
// costs a lane of height, and the default dropped Coolant to Speed + RPM).
const SERIES_VIS_KEY = "pitstop_trip_lanes_visible";
/** Resolve the persisted visibility map, merged OVER the current defaults.
 *
 *  The stored blob is a snapshot of whatever series existed the last time the
 *  user touched a chip, so an entry written before a new metric shipped has no
 *  key for it. This used to `return JSON.parse(raw)` verbatim, which left the
 *  new metrics `undefined`: survivable for the ones added here (undefined is
 *  falsy, so the series stays hidden and the first chip click flips it true —
 *  which happens to match defaultVisible:false), but it silently ignored
 *  `defaultVisible` altogether, so any series ever added with defaultVisible
 *  true would stay invisible forever for every existing user. Seeding from the
 *  defaults and overlaying only the keys actually stored fixes that.
 *
 *  It also (a) drops stale keys for metrics that no longer exist, so the blob
 *  can't accrete forever, and (b) survives a corrupt payload — a stored `null`
 *  or `[]` previously became `seriesVisible.value` itself and made every
 *  `seriesVisible[s.metric]` read in the template throw. */
function loadSeriesVis(): Record<string, boolean> {
  const vis: Record<string, boolean> = Object.fromEntries(
    TRIP_SERIES.value.map((s) => [s.metric, s.defaultVisible]),
  );
  try {
    const raw = localStorage.getItem(SERIES_VIS_KEY);
    if (raw) {
      const parsed: unknown = JSON.parse(raw);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
        const stored = parsed as Record<string, unknown>;
        for (const s of TRIP_SERIES.value) {
          if (typeof stored[s.metric] === "boolean") vis[s.metric] = stored[s.metric] as boolean;
        }
      }
    }
  } catch { /* ignore */ }
  return vis;
}
const seriesVisible = ref<Record<string, boolean>>(loadSeriesVis());
watch(seriesVisible, (v) => {
  try { localStorage.setItem(SERIES_VIS_KEY, JSON.stringify(v)); } catch { /* ignore */ }
}, { deep: true });

// Per-trip chart smoothing (Task #127). Applies a rolling median
// filter to every visible metric BEFORE the forward-fill + wide-form
// pivot step. Generalisation of the old fuel-only smoother — fuel
// level was the original motivator (tank-float slosh ±20% per second)
// but speed, throttle, RPM etc. all benefit from a light filter for
// readability on long zoomed-out timelines.
//
// Four discrete levels keyed on a window size; "off" returns raw
// values unchanged. Window sizes operate on array indices, not time,
// so denser series (1 Hz vehicle_speed) get more aggressive temporal
// smoothing than sparser ones (~1-per-30s fuel_level) at the same
// level — that's the intent, since dense series have more noise to
// suppress.
type SmoothLevel = "off" | "light" | "medium" | "heavy";
const SMOOTH_LEVELS: Record<SmoothLevel, number> = {
  off: 1,
  light: 3,
  medium: 7,
  heavy: 15,
};
const SMOOTH_LEVEL_ORDER: SmoothLevel[] = ["off", "light", "medium", "heavy"];
const SMOOTH_LEVEL_LABEL: Record<SmoothLevel, string> = {
  off: "Off",
  light: "Light",
  medium: "Medium",
  heavy: "Heavy",
};
const SMOOTH_LEVEL_KEY = "pitstop_trip_smooth_level";
const SMOOTH_LEGACY_KEY = "pitstop_trip_smooth";

/** Initial smoothing level. Resolution order:
 *  1. New key (pitstop_trip_smooth_level) if present.
 *  2. Migration: old boolean key — true → "medium", false → "off".
 *  3. Auto: "medium" when any per-metric raw sample count > 300,
 *     otherwise "off" (short drives default to raw).
 */
function initialSmoothLevel(samples: Array<{ metric?: string; value_num?: number | null }>): SmoothLevel {
  try {
    const stored = localStorage.getItem(SMOOTH_LEVEL_KEY);
    if (stored && stored in SMOOTH_LEVELS) return stored as SmoothLevel;
    const legacy = localStorage.getItem(SMOOTH_LEGACY_KEY);
    if (legacy != null) {
      const migrated: SmoothLevel = legacy === "false" ? "off" : "medium";
      localStorage.setItem(SMOOTH_LEVEL_KEY, migrated);
      localStorage.removeItem(SMOOTH_LEGACY_KEY);
      return migrated;
    }
  } catch { /* ignore */ }
  // Auto-pick based on density.
  const counts = new Map<string, number>();
  for (const s of samples) {
    if (s.metric && s.value_num != null) {
      counts.set(s.metric, (counts.get(s.metric) ?? 0) + 1);
    }
  }
  for (const n of counts.values()) {
    if (n > 300) return "medium";
  }
  return "off";
}

// Resolve persisted level synchronously up-front (covers cases 1 + 2
// from initialSmoothLevel — stored new key, or legacy migration). If
// nothing is stored, leave it "off" and let the trip-loaded watcher
// auto-pick a default once we know the sample density.
function storedSmoothLevel(): SmoothLevel | null {
  try {
    const stored = localStorage.getItem(SMOOTH_LEVEL_KEY);
    if (stored && stored in SMOOTH_LEVELS) return stored as SmoothLevel;
    const legacy = localStorage.getItem(SMOOTH_LEGACY_KEY);
    if (legacy != null) {
      const migrated: SmoothLevel = legacy === "false" ? "off" : "medium";
      localStorage.setItem(SMOOTH_LEVEL_KEY, migrated);
      localStorage.removeItem(SMOOTH_LEGACY_KEY);
      return migrated;
    }
  } catch { /* ignore */ }
  return null;
}
const initialStored = storedSmoothLevel();
const smoothLevel = ref<SmoothLevel>(initialStored ?? "off");
// `smoothInitialized` flips once either (a) a stored level was found
// at setup, or (b) the trip has resolved and we've auto-picked. After
// that, every change is treated as user intent and persisted.
let smoothInitialized = initialStored !== null;
watch(trip, (t) => {
  if (smoothInitialized || !t) return;
  smoothLevel.value = initialSmoothLevel((t.samples ?? []) as Array<{ metric?: string; value_num?: number | null }>);
  smoothInitialized = true;
}, { immediate: true });
watch(smoothLevel, (v) => {
  if (!smoothInitialized) return;
  try { localStorage.setItem(SMOOTH_LEVEL_KEY, v); } catch { /* ignore */ }
});
function cycleSmoothLevel() {
  const idx = SMOOTH_LEVEL_ORDER.indexOf(smoothLevel.value);
  smoothLevel.value = SMOOTH_LEVEL_ORDER[(idx + 1) % SMOOTH_LEVEL_ORDER.length];
}

/** Rolling median with a centered window of size `windowSize`. Null
 *  values are excluded from the window; if all values in the window
 *  are null, output is null. `windowSize` of 1 short-circuits and
 *  returns the input untouched. Operates on array indices (not time
 *  gaps), so cadence determines how much temporal smoothing a given
 *  window gives a series. */
function medianFilter(arr: (number | null)[], windowSize: number): (number | null)[] {
  if (windowSize <= 1) return arr.slice();
  const half = Math.floor(windowSize / 2);
  const out: (number | null)[] = new Array(arr.length).fill(null);
  for (let i = 0; i < arr.length; i++) {
    const win: number[] = [];
    for (let j = Math.max(0, i - half); j <= Math.min(arr.length - 1, i + half); j++) {
      const v = arr[j];
      if (v != null) win.push(v);
    }
    if (win.length === 0) continue;
    win.sort((a, b) => a - b);
    out[i] = win[Math.floor(win.length / 2)];
  }
  return out;
}

// The visible-series set drives BOTH the aligned-data column layout and the
// opts (series / scales / axes). Sharing one computed keeps chartData and
// chartOpts structurally in lock-step so they can never desync on a series
// toggle. Neither depends on smoothLevel, so a Smooth-chip toggle only
// re-derives chartData — chartOpts identity stays stable and UPlotChart takes
// the cheap setData() path instead of a full destroy()+rebuild.
const visibleSeries = computed(() =>
  SERIES_GROUPS.flatMap((g) =>
    TRIP_SERIES.value.filter((s) => groupOf(s.metric) === g && seriesVisible.value[s.metric]),
  ),
);

// Aligned data: pivots + smooths + forward-fills the trip samples into the
// column layout implied by visibleSeries. Recomputes on trip load, series
// toggle, and Smooth-level change.
const chartData = computed<uPlot.AlignedData | null>(() => {
  if (!trip.value || !trip.value.samples || trip.value.samples.length === 0) return null;
  type Sample = {
    time: string;
    metric?: string;
    value_num?: number | null;
    vehicle_speed?: number | null;
    engine_rpm?: number | null;
    coolant_temp?: number | null;
  };
  const allSamples = trip.value.samples as Sample[];

  // Pre-pass: take each metric's raw sparse sample sequence and apply
  // a rolling median filter BEFORE the wide-form pivot. Doing it on
  // the raw signal (not the forward-filled wide table) is the whole
  // point — forward-fill creates plateau steps, and the median of
  // identical values is the same value. Smoothing the raw sequence
  // first means the plateaus themselves are calmer, which is what
  // actually shows up on the chart at zoom-out.
  //
  // Window comes from the user's smoothing level. Off = window 1 =
  // identity (the per-metric loop below short-circuits because
  // medianFilter just slices when window <= 1, so the substitution
  // map ends up matching the raw values exactly).
  const window = SMOOTH_LEVELS[smoothLevel.value];
  const smoothedByTs = new Map<string, Map<number, number>>();
  if (window > 1) {
    // Collect every metric that actually has raw long-form samples
    // in this trip; smooth each one independently.
    const seqsByMetric = new Map<string, Array<{ ts: number; v: number }>>();
    for (const s of allSamples) {
      if (!s.metric || s.value_num == null) continue;
      const ts = Math.round((Date.parse(s.time) || 0) / 1000);
      if (!Number.isFinite(ts)) continue;
      const list = seqsByMetric.get(s.metric);
      const entry = { ts, v: s.value_num as number };
      if (list) list.push(entry);
      else seqsByMetric.set(s.metric, [entry]);
    }
    // Also fold in wide-form values (older API responses include
    // vehicle_speed / engine_rpm / coolant_temp directly on each
    // sample row alongside the long-form rows). Without this, the
    // wide-form columns would overwrite the smoothed long-form ones
    // in the pivot loop below.
    const wideMetrics = ["vehicle_speed", "engine_rpm", "coolant_temp"] as const;
    for (const wm of wideMetrics) {
      if (seqsByMetric.has(wm)) continue;
      const seq: Array<{ ts: number; v: number }> = [];
      for (const s of allSamples as Array<{ time: string } & Record<string, unknown>>) {
        const raw = s[wm];
        if (typeof raw !== "number") continue;
        const ts = Math.round((Date.parse(s.time) || 0) / 1000);
        if (!Number.isFinite(ts)) continue;
        seq.push({ ts, v: raw });
      }
      if (seq.length >= 2) seqsByMetric.set(wm, seq);
    }
    for (const [metric, seq] of seqsByMetric) {
      if (seq.length < 2) continue;
      seq.sort((a, b) => a.ts - b.ts);
      const vals = seq.map((x) => x.v);
      const filtered = medianFilter(vals, window);
      const map = new Map<number, number>();
      seq.forEach((x, idx) => {
        const v = filtered[idx];
        if (v != null) map.set(x.ts, v);
      });
      smoothedByTs.set(metric, map);
    }
  }

  // Pivot long-form samples ({time, metric, value_num}) to wide form
  // keyed on bucket time. Backwards-compat: handle the old wide-form
  // shape too in case an older API response sneaks in.
  const buckets = new Map<number, Record<string, number | null>>();
  for (const s of allSamples) {
    const ts = Math.round((Date.parse(s.time) || 0) / 1000);
    const slot = buckets.get(ts) ?? {};
    if (s.metric && s.value_num !== undefined && s.value_num !== null) {
      // Substitute the smoothed value when we built one for this metric.
      const smoothMap = smoothedByTs.get(s.metric);
      const smoothed = smoothMap?.get(ts);
      slot[s.metric] = smoothed ?? s.value_num;
    }
    if (s.vehicle_speed != null) {
      const sm = smoothedByTs.get("vehicle_speed")?.get(ts);
      slot["vehicle_speed"] = sm ?? s.vehicle_speed;
    }
    if (s.engine_rpm != null) {
      const sm = smoothedByTs.get("engine_rpm")?.get(ts);
      slot["engine_rpm"] = sm ?? s.engine_rpm;
    }
    if (s.coolant_temp != null) {
      const sm = smoothedByTs.get("coolant_temp")?.get(ts);
      slot["coolant_temp"] = sm ?? s.coolant_temp;
    }
    buckets.set(ts, slot);
  }
  const sortedTs = Array.from(buckets.keys()).sort((a, b) => a - b);
  const visible = visibleSeries.value;
  if (visible.length === 0) return null;

  // Pre-compute the acceleration column when it's visible. dv/dt
  // from successive vehicle_speed samples (km/h → m/s, then divided
  // by 9.81 to render as g — intuitive for "0.4g hard brake" cues).
  // Null when either neighbouring speed sample is missing.
  const accelByTs = new Map<number, number | null>();
  if (visible.some((s) => s.metric === "acceleration")) {
    const G = 9.80665;
    const KPH_TO_MPS = 1 / 3.6;
    let prevTs: number | null = null;
    let prevSpeed: number | null = null;
    for (const ts of sortedTs) {
      const speedKph = buckets.get(ts)?.["vehicle_speed"];
      if (speedKph == null || prevTs == null || prevSpeed == null) {
        accelByTs.set(ts, null);
      } else {
        const dt = ts - prevTs;
        if (dt <= 0) {
          accelByTs.set(ts, null);
        } else {
          const dv = (Number(speedKph) - prevSpeed) * KPH_TO_MPS;
          accelByTs.set(ts, dv / dt / G);
        }
      }
      if (speedKph != null) {
        prevTs = ts;
        prevSpeed = Number(speedKph);
      }
    }
  }

  const t: number[] = [];
  const arrays = visible.map(() => [] as (number | null)[]);
  for (const ts of sortedTs) {
    const slot = buckets.get(ts)!;
    t.push(ts);
    visible.forEach((s, i) => {
      if (s.metric === "acceleration") {
        arrays[i].push(accelByTs.get(ts) ?? null);
        return;
      }
      const v = slot[s.metric];
      arrays[i].push(v == null ? null : s.transform(v));
    });
  }
  // Forward-fill sparse series so they render as step lines instead
  // of disappearing into the gaps between samples. uPlot breaks
  // lines at nulls by default; a metric like fuel_level with one
  // reading per 30s amongst 1Hz vehicle_speed timestamps would have
  // ~96% null values and draw essentially nothing. Carrying the
  // previous value forward gives a horizontal-step visualisation
  // that's right for slow-changing metrics (fuel, coolant, oil,
  // battery, ATF). Speed / RPM / throttle have a sample at almost
  // every timestamp anyway so the no-op fill is harmless for them.
  visible.forEach((s, i) => {
    if (s.metric === "acceleration") return; // already null where expected
    if (s.maxCarryS != null) {
      arrays[i] = fillForwardWithin(t, arrays[i], s.maxCarryS);
      return;
    }
    let prev: number | null = null;
    const arr = arrays[i];
    for (let k = 0; k < arr.length; k++) {
      if (arr[k] == null) arr[k] = prev;
      else prev = arr[k];
    }
  });

  // (Smoothing happens up-front on each metric's raw sparse signal —
  // see the smoothedByTs build above. Doing it here on the
  // forward-filled arrays would no-op because the fill produces
  // plateaus and a median of N identical values is the same value.)
  return [t, ...arrays] as uPlot.AlignedData;
});

// Stacked lanes: one per visible metric, all sharing the pivoted x column.
const lanes = computed<Lane[]>(() => {
  const data = chartData.value;
  if (!data) return [];
  return visibleSeries.value.map((sr, i) => {
    const { name, unit } = splitLabel(sr.label);
    return {
      key: sr.metric,
      label: name,
      unit,
      color: sr.stroke,
      values: data[i + 1] as (number | null)[],
      decimals: sr.decimals,
      format: sr.format,
      step: sr.step,
      rangeKey: sr.rangeKey,
      range: sr.range,
    };
  });
});
const laneX = computed<number[]>(() => (chartData.value?.[0] as number[] | undefined) ?? []);

// ── Tires ──────────────────────────────────────────────────────────────
// Its own chart rather than four more lanes: the story is the spread between
// the corners, which only reads with all four on one axis. Offered as a
// "Tires" chip in the metric picker (persisted, on by default) and hidden
// outright when the trip has no tire data — most phone-only drives don't.
const tripSamples = computed(
  () => (trip.value?.samples ?? []) as Array<{ time: string; metric?: string; value_num?: number | null }>,
);
const tripHasTires = computed(() => hasTireData(tripSamples.value));
const TIRES_VIS_KEY = "pitstop_trip_tires_visible";
const tiresVisible = ref<boolean>(localStorage.getItem(TIRES_VIS_KEY) !== "false");
watch(tiresVisible, (v) => {
  try { localStorage.setItem(TIRES_VIS_KEY, String(v)); } catch { /* ignore */ }
});
const tireKind = ref<TireChartKind>("pressure");
const tireChart = computed(() => {
  if (!tripHasTires.value) return null;
  const imp = imperial.value;
  // Pressure is always psi (the dash's TPMS page), temps follow the setting.
  const transform =
    tireKind.value === "pressure" ? kpaToPsi : (c: number) => (imp ? (c * 9) / 5 + 32 : c);
  return buildTireChart(tripSamples.value, tireKind.value, transform);
});
const tireTempAvailable = computed(() =>
  buildTireChart(tripSamples.value, "temp", (v) => v) != null,
);
const tireUnit = computed(() =>
  tireKind.value === "pressure" ? "psi" : imperial.value ? "°F" : "°C",
);
const tripWindow = computed(() => {
  const t = trip.value;
  const start = t ? Math.round(Date.parse(t.started_at) / 1000) : 0;
  const end = t?.ended_at ? Math.round(Date.parse(t.ended_at) / 1000) : start;
  return { start, end };
});

// Door placard as the server returned it with the trip (null when unset).
const tripPlacard = computed<TirePlacard | null>(() => {
  const t = trip.value?.tires;
  if (!t || (t.placard_front_kpa == null && t.placard_rear_kpa == null)) return null;
  return { frontKpa: t.placard_front_kpa ?? null, rearKpa: t.placard_rear_kpa ?? null };
});
// Dashed baseline(s) on the pressure chart; none in temp mode / without one.
const tireBaselines = computed(() =>
  tireKind.value === "pressure" ? placardBaselinesPsi(tripPlacard.value) : [],
);
const tireBaselineLabel = computed(() => placardLabel(tripPlacard.value));

// Per-trip Tires summary card (from the API's `tires` block). LOW tags use
// the shared rule (tpmsReadings) on the end pressures — the same rule the
// server applies for `low_corners`. Placard verdicts (of 35 · −4, under,
// below spec) are the server's, judged on the START pressure.
interface TireSummaryRow {
  corner: TireCorner;
  label: string;
  start: string;
  end: string;
  changed: boolean;
  warmup: string | null;
  low: boolean;
  of: string | null;
  delta: string | null;
  underInflated: boolean;
  belowSpec: boolean;
}
const tireSummary = computed<TireSummaryRow[] | null>(() => {
  const tires = trip.value?.tires;
  if (!tires) return null;
  const byCorner = new Map(tires.corners.map((c) => [c.corner, c]));
  const endKpa = Object.fromEntries(
    TIRE_CORNERS.map((c) => [c, byCorner.get(c)?.pressure_end_kpa ?? null]),
  ) as Record<TireCorner, number | null>;
  const readings = tpmsReadings(endKpa, {}, tripPlacard.value);
  return readings.map((r) => {
    const c = byCorner.get(r.corner);
    const start = fmtTirePressure(c?.pressure_start_kpa ?? null);
    const end = fmtTirePressure(c?.pressure_end_kpa ?? null);
    const rise = c ? tireWarmupC(c) : null;
    return {
      corner: r.corner,
      label: r.label,
      start,
      end,
      changed: start !== end,
      warmup: rise != null ? fmtTempRiseC(rise, imperial.value) : null,
      low: r.low,
      of: placardPsiText(c?.placard_kpa ?? null),
      delta: fmtPlacardDelta(c?.below_placard_psi ?? null),
      underInflated: !!c?.under_inflated,
      belowSpec: !!c?.below_spec,
    };
  });
});

// Braking row in the Stats card — present only when the trip had brake data.
const braking = computed(() => {
  const t = trip.value;
  if (!t || t.brake_events == null) return null;
  return {
    events: t.brake_events,
    hard: t.hard_brake_events ?? 0,
    max: fmtBrakePsi(t.max_brake_bar ?? null),
    seconds: t.braking_s ?? null,
  };
});

// Vertical rules for DTC fire events (#110).
const dtcMarkers = computed<{ ts: number; code: string }[]>(() =>
  (trip.value?.dtcs ?? [])
    .map((d) => ({ ts: Math.round(Date.parse(d.seen_at) / 1000), code: d.code }))
    .filter((d) => Number.isFinite(d.ts)),
);

// Hover marker for chart ↔ map sync. The lanes emit the cursor's timestamp;
// the nearest GPS fix within ±15 s becomes the map's hover marker.
const hoverGps = ref<{ lat: number; lon: number } | null>(null);
const routeTs = computed<number[]>(() =>
  (routeData.value?.points ?? []).map((p) => Math.round((Date.parse(p.t) || 0) / 1000)),
);
function onLaneCursor(ts: number | null) {
  const points = routeData.value?.points;
  if (ts == null || !points || points.length === 0) {
    hoverGps.value = null;
    return;
  }
  // Binary search on the (sorted) fix timestamps.
  const xs = routeTs.value;
  let lo = 0;
  let hi = xs.length - 1;
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if (xs[mid] < ts) lo = mid + 1;
    else hi = mid;
  }
  let best = lo;
  if (lo > 0 && Math.abs(xs[lo - 1] - ts) < Math.abs(xs[lo] - ts)) best = lo - 1;
  hoverGps.value = Math.abs(xs[best] - ts) < 15 ? { lat: points[best].lat, lon: points[best].lon } : null;
}

// Mobile: the chip groups collapse into a compact picker.
const pickerOpen = ref(false);
const visibleNames = computed(() =>
  visibleSeries.value.map((s) => splitLabel(s.label).name).join(", ") || "None",
);

const odoDelta = computed<number | null>(() => {
  const t = trip.value;
  if (!t || t.odo_start_km == null || t.odo_end_km == null) return null;
  const d = t.odo_end_km - t.odo_start_km;
  // Reject obviously-wrong deltas (engine-off readings can return the
  // *previous* trip's value when the ECU hasn't logged yet, producing
  // a negative or 100x-too-large delta).
  if (d < 0 || d > 1000) return null;
  return d;
});

function fmtOdoDelta(km: number | null): string {
  if (km == null) return "—";
  return `+${fmtDistanceKm(km)}`;
}

const route2D = computed<[number, number][]>(() => {
  // Prefer gps_points (richer + accurate); fall back to legacy
  // samples.gps_lat/gps_lon for trips from before v0.1.78.
  if (routeData.value?.points?.length) {
    return routeData.value.points.map((p) => [p.lon, p.lat] as [number, number]);
  }
  if (!trip.value?.samples) return [];
  return trip.value.samples
    .filter((s) => s.gps_lat != null && s.gps_lon != null)
    .map((s) => [s.gps_lon as number, s.gps_lat as number]);
});

/**
 * Speed-bucketed polyline segments. Each segment is a 2-point
 * LineString colored by the speed at the segment's start.
 *   stopped (<1 m/s)         red    — traffic / parked / lights
 *   city (1-10 m/s, ~2-22mph) amber — surface streets
 *   suburban (10-24.6, ~22-55) green — main arterials
 *   highway (24.6+, 55+ mph)  blue  — interstate (matches /analytics/mpg-by-speed-class cutoff)
 * Falls back to a single blue segment when speed data is absent
 * (legacy trips with no /route endpoint coverage).
 */
/**
 * Continuous speed → color heatmap. Maps speeds 0 m/s (red, stopped)
 * → 36 m/s (≈80 mph, magenta) through the HSL spectrum red →
 * orange → yellow → green → cyan → blue → magenta. Anchored at a
 * fixed 0–36 m/s range so colors mean the same thing across trips
 * (a city-speed segment is always orange/yellow regardless of the
 * trip's max speed).
 */
const HEATMAP_MAX_MPS = 36;
function speedColor(speedMps: number | null): string {
  if (speedMps == null) return "hsl(215, 80%, 55%)";
  const clamped = Math.max(0, Math.min(speedMps, HEATMAP_MAX_MPS));
  const t = clamped / HEATMAP_MAX_MPS;
  // HSL hue: red (0°) → magenta (300°). Skip the wrap back to red.
  const hue = t * 300;
  return `hsl(${hue.toFixed(0)}, 80%, 50%)`;
}

/** Speed-bucket labels in the display unit. Cutoffs are the shared ones
 *  (<2 / 2–22 / 22–55 / ≥55 mph = 1 / 10 / 24.6 m/s); metric shows the
 *  same cutoffs in km/h (3 / 36 / 89). */
function speedBucketLabels(): [string, string, string, string] {
  if (units.resolved === "imperial") {
    return ["Stopped (<2 mph)", "City (2–22 mph)", "Suburban (22–55 mph)", "Highway (≥55 mph)"];
  }
  return ["Stopped (<4 km/h)", "City (4–36 km/h)", "Suburban (36–89 km/h)", "Highway (≥89 km/h)"];
}

// User preference for the route map: heatmap (continuous color
// per segment) vs plain (single accent line). Persisted across
// reloads / revisits.
const HEATMAP_KEY = "pitstop_route_heatmap";
const heatmapEnabled = ref<boolean>(localStorage.getItem(HEATMAP_KEY) !== "false");
watch(heatmapEnabled, (v) => {
  try { localStorage.setItem(HEATMAP_KEY, String(v)); } catch { /* ignore */ }
});

const routeSegments = computed<{ coords: [number, number][]; color: string }[]>(() => {
  const points = routeData.value?.points;
  if (!points || points.length < 2) return [];
  if (!heatmapEnabled.value) return [];   // fall back to plain `route` line
  const out: { coords: [number, number][]; color: string }[] = [];
  for (let i = 0; i < points.length - 1; i++) {
    out.push({
      coords: [
        [points[i].lon, points[i].lat],
        [points[i + 1].lon, points[i + 1].lat],
      ],
      color: speedColor(points[i].speed_mps),
    });
  }
  return out;
});

/** Speed distribution: seconds spent in each bucket. Inferred from
 *  consecutive GPS points; assumes ~5s cadence per fix. */
interface SpeedBucket { label: string; color: string; seconds: number }
const speedDistribution = computed<SpeedBucket[]>(() => {
  const points = routeData.value?.points;
  if (!points || points.length < 2) return [];
  // Bucket thresholds in m/s: <1, <10, <24.6, ≥24.6.
  // mph: <2, <22, <55, ≥55. The 55-mph highway cutoff matches the
  // backend's /analytics/mpg-by-speed-class boundary.
  const [l0, l1, l2, l3] = speedBucketLabels();
  const buckets: SpeedBucket[] = [
    { label: l0, color: "var(--c-danger)", seconds: 0 },
    { label: l1, color: "var(--c-warn)", seconds: 0 },
    { label: l2, color: "var(--c-success)", seconds: 0 },
    { label: l3, color: "var(--c-info)", seconds: 0 },
  ];
  for (let i = 1; i < points.length; i++) {
    const dt = (Date.parse(points[i].t) - Date.parse(points[i - 1].t)) / 1000;
    if (!Number.isFinite(dt) || dt <= 0 || dt > 60) continue;
    const sp = points[i - 1].speed_mps ?? 0;
    const idx = sp < 1 ? 0 : sp < 10 ? 1 : sp < 24.6 ? 2 : 3;
    buckets[idx].seconds += dt;
  }
  return buckets;
});
const speedTotalSeconds = computed(() =>
  speedDistribution.value.reduce((s, b) => s + b.seconds, 0),
);

/** Elevation profile: list of [cumulative_km, alt_m] pairs from
 *  gps_points. Skip if fewer than 4 points have altitude data. */
interface ElevationPoint { km: number; alt_m: number }
const elevationProfile = computed<ElevationPoint[]>(() => {
  const points = routeData.value?.points;
  if (!points || points.length < 4) return [];
  const out: ElevationPoint[] = [];
  let cumKm = 0;
  let prev: typeof points[0] | null = null;
  for (const p of points) {
    if (prev != null) {
      cumKm += haversineKm(prev.lat, prev.lon, p.lat, p.lon);
    }
    if (p.alt_m != null) out.push({ km: cumKm, alt_m: p.alt_m });
    prev = p;
  }
  return out.length >= 4 ? out : [];
});
const elevationStats = computed(() => {
  const pts = elevationProfile.value;
  if (pts.length === 0) return null;
  const alts = pts.map((p) => p.alt_m);
  const min = Math.min(...alts);
  const max = Math.max(...alts);
  let climb = 0;
  for (let i = 1; i < pts.length; i++) {
    const d = pts[i].alt_m - pts[i - 1].alt_m;
    if (d > 0) climb += d;
  }
  return { min, max, climb };
});

function haversineKm(lat1: number, lon1: number, lat2: number, lon2: number): number {
  const r = 6371;
  const dLat = ((lat2 - lat1) * Math.PI) / 180;
  const dLon = ((lon2 - lon1) * Math.PI) / 180;
  const a = Math.sin(dLat / 2) ** 2 +
    Math.cos((lat1 * Math.PI) / 180) * Math.cos((lat2 * Math.PI) / 180) *
    Math.sin(dLon / 2) ** 2;
  return 2 * r * Math.asin(Math.sqrt(a));
}

function fmtBucketSeconds(s: number): string {
  if (s < 60) return `${Math.round(s)}s`;
  const m = Math.round(s / 60);
  return m >= 60 ? `${Math.floor(m / 60)}h ${m % 60}m` : `${m}m`;
}

// Stop list (Task #113): consecutive GPS points where speed_mps < 1
// for ≥30 s. Reveals red-light wait times, brief errands, garage
// stops. Centroid is the median of the run's lat/lon.
interface TripStop { started_at: string; duration_s: number; lat: number; lon: number }
const stops = computed<TripStop[]>(() => {
  const points = routeData.value?.points;
  if (!points || points.length < 2) return [];
  const out: TripStop[] = [];
  let runStart = -1;
  for (let i = 0; i <= points.length; i++) {
    const stopped = i < points.length && (points[i].speed_mps ?? 0) < 1;
    if (stopped && runStart < 0) {
      runStart = i;
    } else if (!stopped && runStart >= 0) {
      const startP = points[runStart];
      const endP = points[i - 1];
      const dur = (Date.parse(endP.t) - Date.parse(startP.t)) / 1000;
      if (dur >= 30) {
        const mid = points[runStart + Math.floor((i - 1 - runStart) / 2)];
        out.push({
          started_at: startP.t,
          duration_s: Math.round(dur),
          lat: mid.lat,
          lon: mid.lon,
        });
      }
      runStart = -1;
    }
  }
  return out;
});

// Time-of-day badge (Task #113). Driven entirely by trip.started_at —
// hour-of-week categorisation. Useful context for MPG analysis ("rush
// hour drives average X mpg vs off-peak Y").
function todBadge(startedAt?: string | null): { label: string; tone: string } | null {
  if (!startedAt) return null;
  const d = new Date(startedAt);
  if (Number.isNaN(d.getTime())) return null;
  const dow = d.getDay();      // 0 Sun .. 6 Sat
  const hr = d.getHours();
  const isWeekend = dow === 0 || dow === 6;
  if (hr >= 22 || hr < 5) return { label: "Late night", tone: "tone-night" };
  if (isWeekend) {
    if (hr < 11) return { label: "Weekend morning", tone: "tone-weekend" };
    if (hr < 17) return { label: "Weekend afternoon", tone: "tone-weekend" };
    return { label: "Weekend evening", tone: "tone-weekend" };
  }
  if (hr >= 7 && hr < 9) return { label: "Morning rush", tone: "tone-rush" };
  if (hr >= 16 && hr < 19) return { label: "Evening rush", tone: "tone-rush" };
  return { label: "Off-peak", tone: "tone-offpeak" };
}
const tripBadge = computed(() => (trip.value ? todBadge(trip.value.started_at) : null));

function fmtClock(iso?: string | null): string {
  return iso ? fmtClockTime(iso) : "—";
}

// Auto-generated narrative sentence (Task #103). Synthesises headline
// numbers into one human-readable line at the top of the page. Each
// clause is independent — skipped when its inputs are missing — so a
// stub trip ("just started, no GPS yet") still produces a sane line.
const summarySentence = computed<string>(() => {
  const t = trip.value;
  if (!t) return "";
  const parts: string[] = [];

  // 1) "13-min morning drive" / "13-min drive"
  const minutes = t.duration_s ? Math.round(t.duration_s / 60) : null;
  const todLabel = (() => {
    if (!t.started_at) return null;
    const h = new Date(t.started_at).getHours();
    if (h >= 22 || h < 5) return "late-night";
    if (h < 11) return "morning";
    if (h < 17) return "afternoon";
    return "evening";
  })();
  if (minutes != null) {
    if (minutes < 1) parts.push("Brief drive");
    else parts.push(`${minutes}-min ${todLabel ? todLabel + " " : ""}drive`);
  }

  // 2) Weather. Suffix: "in 67°F clear conditions"
  if (t.weather_temp_c != null) {
    const wmo = t.weather_code != null ? WMO_CODE[t.weather_code]?.label : null;
    parts.push(`in ${fmtTempC(t.weather_temp_c).replace(" ", "")}${wmo ? ` ${wmo}` : ""} conditions`);
  }

  // 3) Speed split. Use bucket distribution if it produced totals.
  if (speedTotalSeconds.value > 0) {
    const total = speedTotalSeconds.value;
    const [, city, sub, hwy] = speedDistribution.value;
    const hwyPct = hwy ? Math.round((hwy.seconds / total) * 100) : 0;
    const subPct = sub ? Math.round((sub.seconds / total) * 100) : 0;
    const cityPct = city ? Math.round((city.seconds / total) * 100) : 0;
    if (hwyPct >= 50) parts.push(`mostly highway (${hwyPct}%)`);
    else if (cityPct >= 50) parts.push(`mostly city (${cityPct}%)`);
    else if (hwyPct + subPct + cityPct > 0)
      parts.push(`mixed: ${hwyPct}% hwy, ${subPct}% suburban, ${cityPct}% city`);
  }

  // 4) Stops & distance.
  if (t.distance_km != null && t.distance_km > 0) {
    parts.push(`${fmtDistanceKm(t.distance_km)} covered`);
  }
  if (stops.value.length >= 2) {
    parts.push(`${stops.value.length} stops`);
  }

  // 5) MPG. distance_km / fuel_used_l → mi/gal_us. Only when fuel reading
  // is meaningful (>0.1 gal).
  if (tripMpg.value != null) parts.push(`averaged ${fmtMpg(tripMpg.value)}`);

  // 6) Top speed.
  if (t.max_speed_kph != null && t.max_speed_kph > 0) {
    parts.push(`peaked at ${fmtSpeedKph(t.max_speed_kph)}`);
  }

  // 7) DTCs.
  if ((t.dtcs?.length ?? 0) > 0) {
    parts.push(`${t.dtcs!.length} DTC${t.dtcs!.length === 1 ? "" : "s"} fired`);
  }

  if (parts.length === 0) return "";
  // Join with commas, terminate. Keep it conversational by joining
  // the first weather suffix with the duration without a comma.
  const head = parts[0] + (parts[1]?.startsWith("in ") ? " " + parts[1] : "");
  const tail = parts.slice(parts[1]?.startsWith("in ") ? 2 : 1).join(", ");
  return tail ? `${head}, ${tail}.` : `${head}.`;
});

const lanesRef = ref<InstanceType<typeof TripLanes> | null>(null);
function resetZoom() {
  lanesRef.value?.resetZoom();
}

/** Peak coolant (°C) across long-form and legacy wide-form samples. */
const coolantPeakC = computed<number | null>(() => {
  let best = -Infinity;
  for (const s of (trip.value?.samples ?? []) as Array<{
    metric?: string;
    value_num?: number | null;
    coolant_temp?: number | null;
  }>) {
    if (s.metric === "coolant_temp" && s.value_num != null) best = Math.max(best, s.value_num);
    if (s.coolant_temp != null) best = Math.max(best, s.coolant_temp);
  }
  return best === -Infinity ? null : best;
});

// ── Prev / next trip ────────────────────────────────────────────────
// No neighbour endpoint, so two small list queries bracket this trip's
// start: the newest trip before it and the oldest trip after it.
const neighbours = ref<{ prev: string | null; next: string | null }>({ prev: null, next: null });
watch(
  () => [trip.value?.id, trip.value?.started_at, trip.value?.vehicle_id] as const,
  async ([id, startedAt, vid]) => {
    neighbours.value = { prev: null, next: null };
    if (!id || !startedAt || !vid) return;
    const t0 = Date.parse(startedAt);
    try {
      const [before, after] = await Promise.all([
        api.listTrips({ vehicle_id: vid, to: new Date(t0 - 1).toISOString(), limit: 1 }),
        api.listTrips({ vehicle_id: vid, from: new Date(t0 + 1).toISOString(), limit: 500 }),
      ]);
      let next: { id: string; started_at: string } | null = null;
      for (const x of after.items) {
        if (x.id === id) continue;
        if (!next || Date.parse(x.started_at) < Date.parse(next.started_at)) next = x;
      }
      if (trip.value?.id !== id) return;
      neighbours.value = {
        prev: before.items[0]?.id ?? null,
        next: next?.id ?? null,
      };
    } catch {
      /* arrows just stay disabled */
    }
  },
  { immediate: true },
);
function goTrip(id: string | null) {
  if (id) void router.push(`/trips/${id}`);
}

// Editable inline notes/category.
const editingNotes = ref(false);
const notesDraft = ref("");
const categoryDraft = ref("");
const towingDraft = ref(false);
const towingSaving = ref(false);

/**
 * Towing applies IMMEDIATELY, unlike notes and category which share this
 * card's Save button.
 *
 * It sits in the same card, but a checkbox reads as a control that has
 * already taken effect — a text field does not. Leaving it on the deferred
 * Save made it look broken: you untick it, nothing changes, and the badge in
 * the trip list stays until you happen to press Save. It also disagreed with
 * the phone, where the same flag is an immediately-applied switch.
 *
 * Optimistic, reverting on failure — same contract as the phone.
 */
async function toggleTowing(next: boolean) {
  if (!trip.value) return;
  const previous = towingDraft.value;
  towingDraft.value = next;
  towingSaving.value = true;
  metaError.value = null;
  try {
    await api.updateTrip(trip.value.id, { is_towing: next });
    if (trip.value) trip.value.is_towing = next;
  } catch (e: unknown) {
    towingDraft.value = previous;
    metaError.value = e instanceof Error ? e.message : "couldn't update towing";
  } finally {
    towingSaving.value = false;
  }
}
const savingMeta = ref(false);
const metaError = ref<string | null>(null);

watch(trip, (t) => {
  if (t) {
    notesDraft.value = t.notes ?? "";
    categoryDraft.value = t.category ?? "";
    towingDraft.value = t.is_towing ?? false;
  }
});

async function saveMeta() {
  if (!trip.value) return;
  savingMeta.value = true;
  metaError.value = null;
  try {
    await api.updateTrip(trip.value.id, {
      notes: notesDraft.value.trim() || null,
      category: categoryDraft.value.trim() || null,
      is_towing: towingDraft.value,
    });
    editingNotes.value = false;
    await reload();
  } catch (e: unknown) {
    metaError.value = e instanceof Error ? e.message : "save failed";
  } finally {
    savingMeta.value = false;
  }
}
</script>

<template>
  <div class="trip-detail">
    <header class="head">
      <div class="left">
        <RouterLink to="/trips" class="back"><ChevronLeft :size="14" aria-hidden="true" /> Trips</RouterLink>
        <h1 v-if="trip">{{ fmtTripTitle(trip.started_at) }}</h1>
        <h1 v-else>Trip</h1>
        <span v-if="tripBadge" class="tod-badge" :class="tripBadge.tone">
          {{ tripBadge.label }}
        </span>
      </div>
      <div class="head-nav">
        <button
          class="ghost icon-btn"
          type="button"
          :disabled="!neighbours.prev"
          aria-label="Previous (older) trip"
          title="Previous trip"
          @click="goTrip(neighbours.prev)"
        ><ChevronLeft :size="16" /></button>
        <button
          class="ghost icon-btn"
          type="button"
          :disabled="!neighbours.next"
          aria-label="Next (newer) trip"
          title="Next trip"
          @click="goTrip(neighbours.next)"
        ><ChevronRight :size="16" /></button>
        <button class="ghost icon-btn" type="button" aria-label="Refresh trip" title="Refresh" @click="reload">
          <RefreshCw :size="14" />
        </button>
      </div>
    </header>

    <StateCard v-if="loading && !trip" state="loading" title="Loading trip…" />
    <StateCard v-else-if="error" state="error" :message="error" @retry="reload()" />
    <template v-else-if="trip">
      <!-- Summary strip: the headline numbers, once. The side Stats card
           carries only what isn't here. -->
      <section class="summary-strip card" aria-label="Trip summary">
        <div class="ss-item">
          <span class="t-label">Distance</span>
          <span class="ss-v">{{ fmtDistanceKm(trip.distance_km ?? null) }}</span>
        </div>
        <div class="ss-item">
          <span class="t-label">Duration</span>
          <span class="ss-v">{{ fmtDuration(trip.duration_s) }}</span>
        </div>
        <div class="ss-item">
          <span class="t-label">Economy</span>
          <span class="ss-v">{{ fmtMpg(tripMpg) }}</span>
        </div>
        <div class="ss-item">
          <span class="t-label">Fuel used</span>
          <span class="ss-v">{{ fmtVolumeL(trip.fuel_used_l ?? null) }}</span>
        </div>
        <div class="ss-item">
          <span class="t-label">Max speed</span>
          <span class="ss-v">{{ fmtSpeedKph(trip.max_speed_kph ?? null) }}</span>
        </div>
        <div class="ss-item">
          <span class="t-label">Max RPM</span>
          <span class="ss-v">{{ fmtRpm(trip.max_rpm) }}</span>
        </div>
        <p v-if="summarySentence" class="trip-summary">{{ summarySentence }}</p>
      </section>
      <div class="layout">
        <section class="main-col">
          <div class="card">
            <header class="chart-head">
              <h3>Route</h3>
              <span v-if="routeData?.points?.length" class="muted small">
                {{ fmtInt(routeData.points.length) }} GPS points
              </span>
            </header>
            <StateCard v-if="route2D.length === 0" state="empty" bare title="No GPS data captured for this trip." />
            <template v-else>
              <MapLibreMap
                :route-segments="routeSegments.length ? routeSegments : undefined"
                :route="routeSegments.length ? undefined : route2D"
                :hover-marker="hoverGps"
                :height="360"
              />
              <div class="speed-legend">
                <label class="toggle">
                  <input type="checkbox" v-model="heatmapEnabled" />
                  Speed colours
                </label>
                <template v-if="heatmapEnabled">
                  <span class="muted small">0</span>
                  <span class="heatmap-gradient" aria-hidden="true" />
                  <span class="muted small">{{ fmtSpeedKph(HEATMAP_MAX_MPS * 3.6) }}</span>
                </template>
              </div>
            </template>
          </div>

          <div class="card">
            <header class="chart-head">
              <h3>Timeline</h3>
              <div class="head-tools">
                <button
                  type="button"
                  class="chip toggle-chip smooth-chip"
                  :class="{ active: smoothLevel !== 'off' }"
                  :title="`Rolling median over each series (window ${SMOOTH_LEVELS[smoothLevel]} samples). Click to cycle Off → Light → Medium → Heavy.`"
                  @click="cycleSmoothLevel"
                >
                  Smooth <span class="muted small">({{ SMOOTH_LEVEL_LABEL[smoothLevel] }})</span>
                </button>
                <button class="ghost" type="button" @click="resetZoom">Reset zoom</button>
              </div>
            </header>
            <!-- Metric picker: grouped chips on desktop; on a phone the groups
                 collapse behind one compact toggle so they don't dominate. -->
            <button
              type="button"
              class="picker-toggle"
              :aria-expanded="pickerOpen"
              aria-controls="trip-metric-picker"
              @click="pickerOpen = !pickerOpen"
            >
              <span class="t-label">Metrics</span>
              <span class="picker-summary">{{ visibleNames }}</span>
              <ChevronRight :size="14" class="picker-chev" :class="{ open: pickerOpen }" aria-hidden="true" />
            </button>
            <div id="trip-metric-picker" class="series-groups" :class="{ open: pickerOpen }">
              <div v-for="g in seriesByGroup" :key="g.group" class="series-group">
                <span class="group-name">{{ g.group }}</span>
                <div class="series-chips">
                  <button
                    v-for="s in g.series"
                    :key="s.metric"
                    class="chip"
                    :class="{
                      active: seriesVisible[s.metric],
                      empty: !metricsWithData.has(s.metric),
                    }"
                    :style="seriesVisible[s.metric] ? { borderColor: s.stroke, color: s.stroke } : {}"
                    :title="metricsWithData.has(s.metric) ? '' : 'No data for this trip'"
                    :aria-pressed="!!seriesVisible[s.metric]"
                    type="button"
                    @click="seriesVisible[s.metric] = !seriesVisible[s.metric]"
                  >{{ splitLabel(s.label).name }}</button>
                </div>
              </div>
              <div class="series-group">
                <span class="group-name">Tires</span>
                <div class="series-chips">
                  <button
                    class="chip"
                    :class="{ active: tiresVisible && tripHasTires, empty: !tripHasTires }"
                    :style="tiresVisible && tripHasTires ? { borderColor: TIRE_CORNER_COLOR.fl, color: TIRE_CORNER_COLOR.fl } : {}"
                    :title="tripHasTires ? 'Four-corner tire chart below the timeline' : 'No tire data for this trip'"
                    :aria-pressed="tiresVisible && tripHasTires"
                    :disabled="!tripHasTires"
                    type="button"
                    @click="tiresVisible = !tiresVisible"
                  >Tires</button>
                </div>
              </div>
            </div>
            <StateCard v-if="!chartData || lanes.length === 0" state="empty" bare title="No metrics selected (or no samples in this trip)." />
            <TripLanes
              v-else
              ref="lanesRef"
              class="trip-lanes"
              :x="laneX"
              :lanes="lanes"
              :markers="dtcMarkers"
              @cursor="onLaneCursor"
            />
            <p class="muted small lanes-hint">Drag across any lane to zoom all lanes · double-click to reset.</p>
          </div>

          <div v-if="tripHasTires && tiresVisible && tireChart" class="card">
            <header class="chart-head">
              <h3>Tires</h3>
              <div class="seg" role="group" aria-label="Tire chart quantity">
                <button
                  type="button"
                  class="chip toggle-chip"
                  :class="{ active: tireKind === 'pressure' }"
                  :aria-pressed="tireKind === 'pressure'"
                  @click="tireKind = 'pressure'"
                >Pressure</button>
                <button
                  type="button"
                  class="chip toggle-chip"
                  :class="{ active: tireKind === 'temp' }"
                  :aria-pressed="tireKind === 'temp'"
                  :disabled="!tireTempAvailable"
                  :title="tireTempAvailable ? '' : 'No tire temperatures for this trip'"
                  @click="tireKind = 'temp'"
                >Temp</button>
              </div>
            </header>
            <TripTiresChart
              :data="tireChart"
              :unit="tireUnit"
              :start="tripWindow.start"
              :end="tripWindow.end"
              :baselines="tireBaselines"
              :baseline-label="tireKind === 'pressure' ? tireBaselineLabel : null"
            />
          </div>

          <div v-if="stops.length" class="card">
            <header class="chart-head">
              <h3>Stops</h3>
              <span class="muted small">
                {{ stops.length }} stop{{ stops.length === 1 ? "" : "s" }}
                ≥30s · total
                {{ fmtBucketSeconds(stops.reduce((a, s) => a + s.duration_s, 0)) }}
              </span>
            </header>
            <ul class="stops">
              <li v-for="(s, i) in stops" :key="i">
                <span class="num">{{ fmtClock(s.started_at) }}</span>
                <span class="dot stop-dot" aria-hidden="true"></span>
                <span>{{ fmtBucketSeconds(s.duration_s) }} stop</span>
                <a
                  class="muted small"
                  :href="`https://www.openstreetmap.org/?mlat=${s.lat}&mlon=${s.lon}&zoom=17`"
                  target="_blank"
                  rel="noopener"
                >
                  {{ s.lat.toFixed(4) }}, {{ s.lon.toFixed(4) }}
                </a>
              </li>
            </ul>
          </div>

          <div v-if="speedTotalSeconds > 0" class="card">
            <h3>Speed distribution</h3>
            <div class="bucket-bar">
              <div
                v-for="b in speedDistribution"
                :key="b.label"
                class="bucket"
                :style="{
                  background: b.color,
                  width: ((b.seconds / speedTotalSeconds) * 100).toFixed(2) + '%',
                }"
                :title="`${b.label} · ${fmtBucketSeconds(b.seconds)}`"
              />
            </div>
            <dl class="bucket-list">
              <template v-for="b in speedDistribution" :key="b.label">
                <dt>
                  <span class="dot" :style="{ background: b.color }"></span>
                  {{ b.label }}
                </dt>
                <dd>
                  {{ fmtBucketSeconds(b.seconds) }}
                  <span class="muted small">
                    ({{ ((b.seconds / speedTotalSeconds) * 100).toFixed(0) }}%)
                  </span>
                </dd>
              </template>
            </dl>
          </div>

          <div v-if="elevationStats" class="card">
            <header class="chart-head">
              <h3>Elevation</h3>
              <span class="muted small">
                {{ fmtElevationM(elevationStats.min) }} – {{ fmtElevationM(elevationStats.max) }}
                · climb {{ fmtElevationM(elevationStats.climb) }}
              </span>
            </header>
            <svg
              :viewBox="`0 0 ${elevationProfile.length} 100`"
              preserveAspectRatio="none"
              class="elev-svg"
              role="img"
              :aria-label="`Elevation profile, ${fmtElevationM(elevationStats.min)} to ${fmtElevationM(elevationStats.max)}`"
            >
              <polyline
                :points="elevationProfile.map((p, i) => {
                  const min = elevationStats!.min;
                  const max = elevationStats!.max;
                  const range = Math.max(1, max - min);
                  const y = 100 - ((p.alt_m - min) / range) * 90 - 5;
                  return `${i},${y}`;
                }).join(' ')"
                fill="none"
                stroke="var(--chart-2)"
                stroke-width="1.4"
                vector-effect="non-scaling-stroke"
              />
            </svg>
          </div>
        </section>

        <aside class="side-col">
          <div class="card">
            <h3>Stats</h3>
            <dl class="stats">
              <dt v-if="trip.weather_temp_c != null">Weather</dt>
              <dd v-if="trip.weather_temp_c != null">
                <span aria-hidden="true">{{ weatherEmoji(trip.weather_code) }}</span>
                {{ fmtTempC(trip.weather_temp_c) }}
                <span v-if="trip.weather_wind_kph != null" class="muted small sub">
                  wind {{ fmtWindKph(trip.weather_wind_kph) }}
                </span>
                <span v-if="trip.weather_humidity_pct != null" class="muted small sub">
                  {{ trip.weather_humidity_pct }}% rh
                </span>
              </dd>
              <template v-if="trip.idle_s != null && trip.idle_s > 0">
                <dt>Idle</dt>
                <dd>
                  {{ fmtBucketSeconds(trip.idle_s) }}
                  <span v-if="trip.duration_s" class="muted small">
                    · {{ Math.round((trip.idle_s / trip.duration_s) * 100) }}%
                  </span>
                </dd>
              </template>
              <template v-if="trip.odo_start_km != null && trip.odo_end_km != null">
                <dt>Odometer</dt>
                <dd class="num">
                  {{ fmtOdoKm(trip.odo_start_km) }}
                  <span class="muted small sub">→ {{ fmtOdoKm(trip.odo_end_km) }}</span>
                </dd>
                <dt>Odo Δ</dt>
                <dd class="num">{{ fmtOdoDelta(odoDelta) }}</dd>
              </template>
              <template v-if="trip.fuel_level_start_pct != null && trip.fuel_level_end_pct != null">
                <dt>Fuel level</dt>
                <dd class="num">
                  {{ Math.round(trip.fuel_level_start_pct) }}%
                  <span class="muted">→</span>
                  {{ Math.round(trip.fuel_level_end_pct) }}%
                </dd>
              </template>
              <template v-if="coolantPeakC != null">
                <dt>Coolant peak</dt>
                <dd class="num">{{ fmtTempC(coolantPeakC) }}</dd>
              </template>
              <template v-if="braking">
                <dt>Braking</dt>
                <dd class="num">
                  {{ braking.events }} press{{ braking.events === 1 ? "" : "es" }}
                  <span class="muted small sub">
                    <span :title="`Hard = a press peaking at ≈ ${fmtBrakePsi(HARD_BRAKE_BAR)} or more (provisional)`">{{ braking.hard }} hard</span> · max {{ braking.max }}<template v-if="braking.seconds != null"> · {{ fmtBucketSeconds(braking.seconds) }} on pedal</template>
                  </span>
                </dd>
              </template>
              <dt>Ended</dt>
              <dd class="num">{{ trip.ended_at ? fmtClock(trip.ended_at) : "open" }}</dd>
              <template v-if="trip.samples?.length">
                <dt>Samples</dt>
                <dd class="num">{{ fmtInt(trip.samples.length) }}</dd>
              </template>
              <dt>DTCs</dt>
              <dd>
                <span v-if="(trip.dtc_count ?? trip.dtcs?.length ?? 0) > 0" class="badge danger">
                  {{ trip.dtc_count ?? trip.dtcs?.length }}
                </span>
                <span v-else class="muted">none</span>
              </dd>
            </dl>
            <ul v-if="trip.dtcs?.length" class="dtc-inline">
              <li v-for="d in trip.dtcs" :key="d.id">
                <code>{{ d.code }}</code>
                <span v-if="d.description" class="muted small">{{ d.description }}</span>
              </li>
            </ul>
          </div>

          <div v-if="tireSummary" class="card">
            <header class="chart-head">
              <h3>Tires</h3>
              <span class="muted small">start → end · warm-up</span>
            </header>
            <div class="tire-sum" role="group" aria-label="Tire pressures this trip">
              <div
                v-for="r in tireSummary"
                :key="r.corner"
                class="ts-cell"
                :class="[r.corner, { low: r.low, under: r.underInflated }]"
              >
                <span class="ts-corner">
                  <i class="ts-sw" :style="{ background: TIRE_CORNER_COLOR[r.corner] }" aria-hidden="true" />{{ r.label }}<span v-if="r.underInflated" class="ts-under">under</span><span v-else-if="r.low" class="ts-low">low</span>
                </span>
                <span class="ts-press num">
                  <template v-if="r.changed">{{ r.start.replace(" psi", "") }} → </template>{{ r.end }}
                </span>
                <span v-if="r.of" class="ts-plac muted small num"
                  >of {{ r.of }}<template v-if="r.delta"> · <span :class="{ spec: r.belowSpec }">{{ r.delta }}</span></template></span
                >
                <span class="ts-warm muted small num">{{ r.warmup ?? "—" }}</span>
              </div>
            </div>
            <p class="muted small ts-note">
              Low: {{ trip.tires?.low_delta_psi ?? 2 }} psi or more below the highest tire at trip end.
              <template v-if="tripPlacard">
                Placard delta at trip start; amber at {{ trip.tires?.below_spec_psi ?? 3 }}+ psi under,
                “under” at {{ Math.round((trip.tires?.under_inflated_fraction ?? 0.25) * 100) }} % under (the car's TPMS threshold).
              </template>
            </p>
          </div>

          <div v-if="baselineRows.length" class="card">
            <header class="chart-head">
              <h3>vs. your average</h3>
              <span class="muted small">
                {{ baseline?.bucket_label }} · n={{ baseline?.sample_size }}
              </span>
            </header>
            <table class="baseline">
              <thead>
                <tr>
                  <th></th>
                  <th>This</th>
                  <th>Avg</th>
                  <th>Δ</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="r in baselineRows" :key="r.label">
                  <th>{{ r.label }}</th>
                  <td class="num">{{ r.thisTrip }}</td>
                  <td class="num muted">{{ r.avg }}</td>
                  <td
                    v-if="r.deltaPct !== null"
                    class="num"
                    :class="deltaTone(r.label, r.deltaPct)"
                  >
                    {{ r.deltaPct >= 0 ? "+" : "" }}{{ r.deltaPct.toFixed(0) }}%
                  </td>
                  <td v-else class="muted">—</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div class="card">
            <h3>Notes &amp; tags</h3>
            <p v-if="trip?.gps_only" class="muted small gps-note">
              No engine data was recorded for this trip — the phone logged it
              alone. It may not have been this vehicle at all; tag it below so
              it is obvious later.
            </p>
            <label class="towing-toggle">
              <input
                type="checkbox"
                :checked="towingDraft"
                :disabled="towingSaving"
                @change="toggleTowing(($event.target as HTMLInputElement).checked)"
              />
              <span>
                <strong>Towing</strong>
                <small class="muted">
                  Fuel economy under tow is not comparable to an ordinary
                  trip. Flagging it keeps that obvious when you look back.
                </small>
              </span>
            </label>
            <label>
              Category
              <input
                v-model="categoryDraft"
                list="trip-category-suggestions"
                placeholder="Commute, Errands, Road trip, …"
              />
              <datalist id="trip-category-suggestions">
                <option value="Commute" />
                <option value="Errands" />
                <option value="Road trip" />
                <option value="Work" />
                <option value="Leisure" />
                <option value="Personal" />
              </datalist>
            </label>
            <label>
              Notes
              <textarea v-model="notesDraft" rows="4" />
            </label>
            <p v-if="metaError" class="error">{{ metaError }}</p>
            <button
              class="primary"
              type="button"
              :disabled="savingMeta"
              @click="saveMeta"
            >
              {{ savingMeta ? "Saving…" : "Save" }}
            </button>
          </div>

        </aside>
      </div>
    </template>
  </div>
</template>

<style scoped>
.trip-detail {
  display: flex;
  flex-direction: column;
  gap: 1rem;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.head .left {
  display: flex;
  align-items: center;
  gap: 0.7rem;
}
.back {
  display: inline-flex;
  align-items: center;
  gap: 0.2rem;
  color: var(--c-muted);
}
/* minmax(0, 1fr): a bare 1fr has an `auto` minimum, so the timeline
   canvas / map (sized in px at build time) could force the main column
   wider than the viewport and shove the side column off the right edge
   at 1280–1440 px. Both columns also get min-width: 0 so their own
   content can't do the same from inside. */
.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(280px, 340px);
  gap: 1rem;
  align-items: start;
}
.main-col,
.side-col {
  display: flex;
  flex-direction: column;
  gap: 1rem;
  min-width: 0;
}
.side-col .card {
  min-width: 0;
  overflow-wrap: anywhere;
}
.head-nav {
  display: flex;
  gap: 0.25rem;
}
.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0.4rem;
}
.summary-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 0.6rem 1.8rem;
  align-items: flex-end;
}
.ss-item {
  display: flex;
  flex-direction: column;
  gap: 0.15rem;
}
.ss-v {
  font-family: 'Geist Mono', ui-monospace, monospace;
  font-variant-numeric: tabular-nums;
  font-size: 1.25rem;
  font-weight: 500;
  color: var(--c-ink0);
  letter-spacing: -0.02em;
}
.stop-dot {
  background: var(--c-danger);
}
.stats dd .sub {
  display: block;
}
.chart-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.head-tools {
  display: flex;
  align-items: center;
  gap: 0.5rem;
}
.card label.towing-toggle {
  display: flex;
  flex-direction: row;
  align-items: flex-start;
  gap: 8px;
  margin-bottom: 10px;
}
.towing-toggle input {
  width: auto;
  margin-top: 3px;
  flex: none;
}
.towing-toggle small {
  display: block;
  font-size: 0.78rem;
  line-height: 1.35;
}

.toggle-chip {
  padding: 0.2rem 0.6rem;
  font-size: 0.75rem;
  border-radius: 999px;
  border: 1px solid var(--c-border-soft);
  background: var(--c-surface);
  color: var(--c-muted);
  cursor: pointer;
}
.toggle-chip.active {
  border-color: var(--c-accent);
  color: var(--c-accent);
}
.toggle-chip:hover {
  opacity: 0.85;
}
.smooth-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 0.25rem;
}
.smooth-chip .muted.small {
  font-size: 0.7rem;
  opacity: 0.85;
}
.smooth-chip.active .muted.small {
  color: inherit;
  opacity: 1;
}
.stats {
  display: grid;
  grid-template-columns: max-content minmax(0, 1fr);
  gap: 0.45rem 0.9rem;
  margin: 0;
}
.stats dt {
  color: var(--c-muted);
  font-size: 0.78rem;
  text-transform: uppercase;
  letter-spacing: 0.05em;
}
.stats dd {
  margin: 0;
  font-weight: 500;
  min-width: 0;
  text-align: right;
}
.trip-summary {
  flex-basis: 100%;
  margin: 0.2rem 0 0;
  padding-top: 0.6rem;
  border-top: 1px solid var(--c-line0);
  color: var(--c-ink2);
  font-size: 0.92rem;
  line-height: 1.45;
}
.tod-badge {
  display: inline-flex;
  align-items: center;
  padding: 0.05rem 0.55rem;
  border-radius: 999px;
  font-size: 0.78rem;
  font-weight: 500;
  border: 1px solid var(--c-border-soft);
  background: var(--c-bg3);
  color: var(--c-muted);
  margin-left: 0.6rem;
}
.tod-badge.tone-rush {
  background: var(--c-warn-soft);
  color: var(--c-warn);
}
.tod-badge.tone-night {
  color: var(--chart-4);
}
.tod-badge.tone-weekend {
  background: var(--c-success-soft);
  color: var(--c-success);
}
.tod-badge.tone-offpeak {
  background: var(--c-info-soft);
  color: var(--c-info);
}
.stops {
  list-style: none;
  margin: 0.3rem 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 0.3rem;
}
.stops li {
  display: grid;
  grid-template-columns: 4rem auto 1fr auto;
  gap: 0.6rem;
  align-items: center;
  font-size: 0.88rem;
}
.stops a {
  color: var(--c-muted);
  text-decoration: none;
}
.stops a:hover {
  color: var(--c-text);
  text-decoration: underline;
}
.baseline {
  width: 100%;
  border-collapse: collapse;
  margin-top: 0.3rem;
}
.baseline th, .baseline td {
  padding: 0.25rem 0.4rem;
  text-align: left;
  border-bottom: 1px solid var(--c-border-soft);
  font-size: 0.85rem;
}
.baseline thead th {
  color: var(--c-muted);
  font-size: 0.72rem;
  text-transform: uppercase;
  letter-spacing: 0.05em;
  border-bottom-color: var(--c-border);
}
.baseline tbody th {
  font-weight: 500;
  color: var(--c-text);
}
.baseline td.num {
  text-align: right;
  font-variant-numeric: tabular-nums;
}
.baseline td.good { color: var(--c-success); }
.baseline td.bad { color: var(--c-danger); }
.baseline td.neutral { color: var(--c-muted); }
.dtc-inline {
  list-style: none;
  margin: 0.3rem 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 0.15rem;
}
.dtc-inline {
  margin-top: 0.6rem;
}
.dtc-inline li {
  display: flex;
  gap: 0.4rem;
  align-items: baseline;
}
.dtc-inline code {
  background: var(--c-bg3);
  padding: 0 0.3rem;
  border-radius: 3px;
  color: var(--c-danger);
  font-size: 0.78rem;
}
.num {
  font-variant-numeric: tabular-nums;
}
.card label {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
  font-size: 0.85rem;
  color: var(--c-muted);
  margin-bottom: 0.6rem;
}
.error {
  color: var(--c-danger);
}
@media (max-width: 1100px) {
  .layout {
    grid-template-columns: minmax(0, 1fr);
  }
}
@media (max-width: 700px) {
  /* Prev / next / refresh stay in the title row: the title block shrinks
     (and wraps internally) instead of pushing the arrows onto a new line. */
  .head {
    gap: 0.4rem;
    align-items: flex-start;
  }
  .head .left {
    flex-wrap: wrap;
    gap: 0.2rem 0.6rem;
    min-width: 0;
    flex: 1;
  }
  .head .back {
    flex-basis: 100%;
  }
  .head h1 {
    font-size: 1.2rem;
    margin: 0;
  }
  .tod-badge {
    margin-left: 0;
  }
  .head-nav {
    flex: none;
  }
  /* (Higher specificity than the base rules further down the sheet.) */
  button.picker-toggle {
    display: flex;
  }
  .series-groups:not(.open) {
    display: none;
  }
  button.picker-toggle[aria-expanded="true"] {
    margin-bottom: 0.5rem;
  }
  .summary-strip {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .ss-v {
    font-size: 1rem;
  }
  .trip-summary {
    grid-column: 1 / -1;
  }
  .heatmap-gradient {
    width: 120px;
  }
}
.speed-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 0.6rem;
  margin-top: 0.5rem;
  font-size: 0.78rem;
  color: var(--c-muted);
  align-items: center;
}
.speed-legend .toggle {
  display: inline-flex;
  flex-direction: row;
  margin: 0;
  align-items: center;
  gap: 0.3rem;
  cursor: pointer;
  color: var(--c-text);
}
.heatmap-gradient {
  display: inline-block;
  width: 200px;
  height: 8px;
  border-radius: 4px;
  background: linear-gradient(
    to right,
    hsl(0, 80%, 50%),
    hsl(60, 80%, 50%),
    hsl(120, 80%, 50%),
    hsl(180, 80%, 50%),
    hsl(240, 80%, 50%),
    hsl(300, 80%, 50%)
  );
}
.speed-legend .dot,
.bucket-list .dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-right: 0.4em;
  vertical-align: middle;
}
.bucket-bar {
  display: flex;
  width: 100%;
  height: 14px;
  border-radius: 999px;
  overflow: hidden;
  margin-bottom: 0.6rem;
}
.bucket-bar .bucket {
  height: 100%;
}
.bucket-list {
  display: grid;
  grid-template-columns: max-content auto;
  gap: 0.3rem 0.8rem;
  margin: 0;
  font-size: 0.85rem;
}
.bucket-list dt {
  color: var(--c-ink1);
}
.bucket-list dd {
  margin: 0;
  color: var(--c-muted);
}
.elev-svg {
  width: 100%;
  height: 80px;
}
.series-groups {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem 1.4rem;
  margin: 0.4rem 0 1.8rem 0;
}
.series-group {
  display: flex;
  flex-direction: column;
  gap: 0.3rem;
}
.group-name {
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--c-ink3);
}
.series-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 0.3rem;
}
.picker-toggle {
  display: none;
  align-items: center;
  gap: 0.5rem;
  width: 100%;
  margin: 0.4rem 0 1.8rem;
  padding: 0.45rem 0.6rem;
  background: var(--c-bg3);
  text-align: left;
  font-weight: 400;
}
.picker-summary {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 0.82rem;
  color: var(--c-ink1);
}
.picker-chev {
  transition: transform 120ms;
}
.picker-chev.open {
  transform: rotate(90deg);
}
.lanes-hint {
  margin: 0.4rem 0 0;
  font-size: 0.72rem;
}
.seg {
  display: inline-flex;
  gap: 0.3rem;
}
.seg .toggle-chip:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
.tire-sum {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0.45rem;
}
.ts-cell {
  display: flex;
  flex-direction: column;
  gap: 0.1rem;
  padding: 0.4rem 0.55rem;
  border: 1px solid var(--c-line1);
  border-radius: var(--r-md);
  min-width: 0;
}
.ts-cell.fr,
.ts-cell.rr {
  text-align: right;
  align-items: flex-end;
}
.ts-corner {
  display: inline-flex;
  align-items: center;
  gap: 0.3rem;
  font-size: 0.72rem;
  color: var(--c-ink3);
  letter-spacing: 0.04em;
}
.ts-sw {
  display: inline-block;
  width: 8px;
  height: 3px;
  border-radius: 2px;
}
.ts-low {
  margin-left: 0.2rem;
  color: var(--c-warn);
  text-transform: uppercase;
  font-weight: 600;
}
.ts-press {
  font-family: 'Geist Mono', ui-monospace, monospace;
  font-size: 1rem;
  font-weight: 500;
  color: var(--c-ink0);
  white-space: nowrap;
}
.ts-cell.low {
  border-color: rgba(255, 176, 32, 0.55);
  background: var(--c-warn-soft);
}
.ts-cell.low .ts-press {
  color: var(--c-warn);
}
.ts-under {
  margin-left: 0.2rem;
  color: var(--c-danger);
  text-transform: uppercase;
  font-weight: 600;
}
.ts-cell.under {
  border-color: var(--c-danger);
}
.ts-cell.under .ts-press {
  color: var(--c-danger);
}
.ts-plac .spec {
  color: var(--c-warn);
  font-weight: 600;
}
.ts-note {
  margin: 0.5rem 0 0;
  font-size: 0.72rem;
}
.series-chips .chip.empty {
  opacity: 0.35;
  cursor: not-allowed;
}
.series-chips .chip.empty:hover {
  opacity: 0.45;
}
.series-chips .chip {
  padding: 0.2rem 0.55rem;
  border-radius: 999px;
  border: 1px solid var(--c-border-soft);
  background: var(--c-surface);
  color: var(--c-muted);
  font-size: 0.78rem;
  cursor: pointer;
}
.series-chips .chip:hover {
  background: var(--c-surface-2);
}
.series-chips .chip.active {
  background: var(--c-surface-2);
  border-width: 1.5px;
}
</style>
