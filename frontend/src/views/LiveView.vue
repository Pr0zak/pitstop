<script setup lang="ts">
import { agoLabel } from "@/composables/useNow";
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import { useVehiclesStore } from "@/stores/vehicles";
import { useAuthStore } from "@/stores/auth";
import { useLive } from "@/composables/useLive";
import ArcGauge from "@/components/charts/ArcGauge.vue";
import ScaleBar from "@/components/charts/ScaleBar.vue";
import Pill from "@/components/Pill.vue";
import QtyValue from "@/components/QtyValue.vue";
import TpmsGrid from "@/components/TpmsGrid.vue";
import * as api from "@/api/endpoints";
import { pickFuelDisplay, formatReadingAge } from "@/lib/fuelDisplay";
import {
  fmtPct,
  fmtTempC,
  fmtFuelRateLh,
  fmtPressureKpa,
  fmtVolume,
  convDistance,
  speedUnitLabel,
} from "@/composables/useFormat";
import {
  MISFIRE_CYLINDERS,
  cylindersLabel,
  fmtBrakePsi,
  fmtTempF,
  gearLabel,
  TIRE_CORNERS,
  misfireMetric,
  vcmActive,
  vehiclePlacard,
} from "@/lib/vehicleSignals";
import { useUnitsStore } from "@/stores/units";

const vehicles = useVehiclesStore();
const tirePlacard = computed(() => vehiclePlacard(vehicles.selectedVehicle));
const auth = useAuthStore();
const vehicleIdRef = ref<string | null>(vehicles.selectedVehicleId);

watch(
  () => vehicles.selectedVehicleId,
  (id) => {
    vehicleIdRef.value = id;
  },
);

const { metrics, status } = useLive(vehicleIdRef);
const units = useUnitsStore();
const useImperial = computed(() => units.resolved === "imperial");

// Lightweight 1 Hz tick so the freshness-derived pills below
// (Stream / Bridge / Broker) re-evaluate even when no new frame
// arrived for a while. Without this they'd only update on a frame.
const tick = ref(Date.now());
let tickInterval: number | undefined;
onMounted(() => {
  tickInterval = window.setInterval(() => {
    tick.value = Date.now();
  }, 1000);
});
onUnmounted(() => {
  if (tickInterval) window.clearInterval(tickInterval);
});

// ── Last-known seed (parked) ───────────────────────────────────────────
// The WebSocket only carries frames that arrive after the page opens, so a
// parked car used to show a wall of "—". /readings/latest gives the newest
// value per metric (30-day window); those seed the tiles, dimmed, until a
// live frame arrives. A backend without the endpoint (404) resolves null and
// the view behaves exactly as before.
type MetricMap = Record<string, { value: number | string | null; time: number }>;
const seed = ref<MetricMap>({});
let seedFor: string | null = null;
async function loadSeed(id: string | null) {
  seedFor = id;
  seed.value = {};
  if (!id || !auth.queryOk) return;
  try {
    const rows = await api.latestReadings(id);
    if (seedFor !== id || !rows) return;
    const m: MetricMap = {};
    for (const r of rows) {
      const t = Date.parse(r.time);
      if (Number.isFinite(t)) m[r.metric] = { value: r.value, time: t };
    }
    seed.value = m;
  } catch {
    /* seed is best-effort; live frames still work */
  }
}
watch(vehicleIdRef, (id) => void loadSeed(id), { immediate: true });

/** Most recent frame timestamp across all metrics in this session. */
const lastFrameMs = computed<number | null>(() => {
  const m = metrics.value ?? {};
  let max = 0;
  for (const k of Object.keys(m)) {
    const t = m[k]?.time ?? 0;
    if (typeof t === "number" && t > max) max = t;
  }
  return max > 0 ? max : null;
});

/** Stream older than 60 s → tiles dim and a banner names the reading age. */
const STALE_MS = 60_000;
const streamStale = computed(
  () => lastFrameMs.value != null && tick.value - lastFrameMs.value > STALE_MS,
);
/** A fresh live frame is on screen — seeded values step aside. */
const liveNow = computed(() => lastFrameMs.value != null && !streamStale.value);

/** What the tiles read: live frames while streaming; otherwise the newest of
 *  seed vs whatever this session's (now stale) frames left behind. */
const shown = computed<MetricMap>(() => {
  const live = (metrics.value ?? {}) as MetricMap;
  if (liveNow.value) return live;
  const out: MetricMap = { ...seed.value };
  for (const k of Object.keys(live)) {
    const l = live[k];
    if (l && (!out[k] || l.time >= out[k].time)) out[k] = l;
  }
  return out;
});
/** Newest reading behind the (parked) tiles, epoch ms. */
const newestShownMs = computed<number | null>(() => {
  let best = 0;
  for (const v of Object.values(shown.value)) if (v.time > best) best = v.time;
  return best > 0 ? best : null;
});
const parked = computed(() => !liveNow.value && newestShownMs.value != null);

// One age format app-wide ("9h ago"): agoLabel from useNow.
const ageText = (thenMs: number, nowMs: number): string => agoLabel(thenMs, nowMs);

/** Per-tile freshness while parked: "16h ago", or "no reading". */
function asOf(...keys: string[]): string {
  for (const k of keys) {
    const v = shown.value[k];
    if (v) return ageText(v.time, tick.value);
  }
  return "no reading";
}

function num(key: string): number | null {
  const v = shown.value?.[key]?.value;
  if (typeof v === "number") return v;
  if (typeof v === "string") {
    const n = Number(v);
    return Number.isFinite(n) ? n : null;
  }
  return null;
}

type PillState = "healthy" | "connecting" | "degraded" | "offline" | "neutral";

/**
 * One status for the page, merged from the browser ↔ backend socket and the
 * age of the newest frame. It used to be two pills ("WS live" + "Stream
 * idle") beside the top bar's own "Last seen", three signals that could
 * disagree. A parked car shows no pill: the Parked banner says it.
 */
const liveStatus = computed<{ text: string; state: PillState } | null>(() => {
  if (status.value === "disconnected") return { text: "Connection lost", state: "offline" };
  if (status.value === "connecting") return { text: "Connecting…", state: "connecting" };
  const lf = lastFrameMs.value;
  if (lf == null) return null;
  const age = (tick.value - lf) / 1000;
  if (age < 5) return { text: "Live", state: "healthy" };
  if (age < 60) return { text: `Live · ${age.toFixed(0)} s behind`, state: "degraded" };
  return null;
});

// RPM gauge scale from the vehicle's redline (null → the old constants).
const rpmScale = computed(() => {
  const r = vehicles.selectedVehicle?.redline_rpm;
  if (r == null || !Number.isFinite(r) || r < 1000) {
    return { max: 8000, warn: 5500, danger: 6500 };
  }
  return {
    max: Math.ceil((r + 1000) / 1000) * 1000,
    warn: Math.max(0, r - 1000),
    danger: r,
  };
});

// === Live values, by category ============================================

// Hero
const rpm = computed(() => num("engine_rpm"));
const speed = computed(() => num("vehicle_speed"));
const speedShown = computed(() =>
  speed.value == null ? null : useImperial.value ? speed.value * 0.62137 : speed.value,
);

// Engine health
const coolant = computed(() => num("coolant_temp"));
const voltage = computed(() => num("control_module_voltage"));
// Raw PCM fuel sender %, unsmoothed. It is NOT the fuel level the app shows
// elsewhere: it sloshes and reads well below the dash (13 % against the
// cluster's 28 % on 2026-12-01). Kept as its own "Fuel sensor" tile.
const fuelSensorPct = computed(() => num("fuel_level"));
// Cluster fuel quantity in LITRES (Mode 22 `fuel_level_l`) — the dash's own
// figure. Volume follows the units toggle.
const fuelLitresLive = computed(() => num("fuel_level_l"));
// The fuel level shown in the Fuel level / Fuel in tank tiles. While frames
// stream, the cluster's own live litres; otherwise the server's display pick
// (`fuel_display_l`, cluster or estimate), the same figure Overview and the
// phone show. Clients never re-derive the server's pick.
const fuelView = computed<{ liters: number; pct: number | null; caption: string } | null>(() => {
  const v = vehicles.selectedVehicle;
  const tank = v?.tank_capacity_l ?? null;
  if (liveNow.value && fuelLitresLive.value != null) {
    const l = fuelLitresLive.value;
    return { liters: l, pct: tank && tank > 0 ? Math.min(100, (l / tank) * 100) : null, caption: "from cluster, live" };
  }
  const d = pickFuelDisplay(v);
  if (!d) return null;
  const age = d.at ? formatReadingAge(d.at, tick.value) : null;
  return { liters: d.liters, pct: d.pct, caption: age ? `${d.label} · ${age}` : d.label };
});
// Per-cylinder misfire counters (Mode 22), unsigned and most likely
// cumulative, so any non-zero cell is worth a look rather than an alarm.
const misfires = computed(() =>
  MISFIRE_CYLINDERS.map((cyl) => ({ cyl, count: num(misfireMetric(cyl)) })),
);
const misfireKeys = MISFIRE_CYLINDERS.map(misfireMetric);

// Transmission + cylinder deactivation (Mode 22, firmware-6 WiCAN profile).
// Gear / VCM formatting lives in lib/vehicleSignals so Overview and the
// Android app share one spec.
const gear = computed(() => num("gear_position"));
const atfTemp = computed(() => num("atf_temp")); // °C
const activeCyl = computed(() => num("active_cylinders"));

// TPMS (Mode 22): pressures in kPa, temps in °C, mapped per wheel as the dash.
// While live, the sensors stay asleep until the car rolls, so the stream has
// no tire values for the first minutes. Each corner falls back to the seeded
// last reading, which TpmsCar greys ("last, 9h ago") until the sensor
// reports again, instead of a blank corner. The phone does the same.
function tireSample(key: string) {
  return shown.value[key] ?? seed.value[key] ?? null;
}
function tireNum(key: string): number | null {
  const v = tireSample(key)?.value;
  const n = typeof v === "number" ? v : typeof v === "string" ? Number(v) : NaN;
  return Number.isFinite(n) ? n : null;
}
const tirePressure = computed(() =>
  Object.fromEntries(TIRE_CORNERS.map((c) => [c, tireNum(`tire_pressure_${c}`)])),
);
const tireTemp = computed(() =>
  Object.fromEntries(TIRE_CORNERS.map((c) => [c, tireNum(`tire_temp_${c}`)])),
);
const tireTs = computed(() =>
  Object.fromEntries(TIRE_CORNERS.map((c) => [c, tireSample(`tire_pressure_${c}`)?.time ?? null])),
);
const tireKeys = TIRE_CORNERS.map((c) => `tire_pressure_${c}`);

// Drivability
const throttle = computed(() => num("throttle_position"));
const load = computed(() => num("engine_load"));
const maf = computed(() => num("maf_air_flow"));
const torque = computed(() => num("engine_torque_pct"));
// Brake line pressure, stored in bar as the ECU reports it (0 off the pedal,
// ~85-93 bar on a firm press); shown in whole psi in every unit system — see
// fmtBrakePsi.
const brake = computed(() => num("brake_pressure"));
const refTorque = computed(() => num("engine_reference_torque"));

// Fuel + economy
// Fuel rate. The canonical metric is `engine_fuel_rate` (OBD PID 0x9D) in
// GRAMS PER SECOND; this tile and the economy widget below want l/h.
//
// The legacy `fuel_rate` metric is deliberately only a fallback: the WiCAN's
// built-in 0x9D decoder is broken and published a constant 0.000 for 11,586
// readings before it stopped altogether on 2026-05-23, which is why this tile
// and instant-economy silently showed nothing for months. The live value now
// comes from a custom WiCAN PID (and the phone's own 0x9D poll), both of which
// publish g/s under `engine_fuel_rate`.
const FUEL_G_PER_L = 749.9; // gasoline density ~0.7499 kg/L
const fuelRate = computed(() => {
  const gPerS = num("engine_fuel_rate");
  if (gPerS != null) return (gPerS * 3600) / FUEL_G_PER_L; // g/s -> l/h
  return num("fuel_rate"); // legacy, already l/h
});
// Exhaust mass flow, OBD PID 0x9E, published in KILOGRAMS PER HOUR under
// `engine_exhaust_flow`. Deliberately NOT converted per unit system — there is
// no imperial convention for exhaust mass flow a driver would recognise, and
// the Android tile makes the same call (UnitFormat.Quantity.MassFlowKgPerHour).
// MAP / baro / fuel rail are NOT in this category: they go through
// fmtPressureKpa and read psi for an imperial user, matching the phone.
const exhaustFlow = computed(() => num("engine_exhaust_flow"));
const stftB1 = computed(() => num("stft_b1"));
const ltftB1 = computed(() => num("ltft_b1"));
const stftB2 = computed(() => num("stft_b2"));
const ltftB2 = computed(() => num("ltft_b2"));

// Mixture + fuel delivery
// `commanded_afr_ratio` (PID 0x44) is the PCM's commanded air-fuel
// EQUIVALENCE ratio — lambda, not the 14.7:1 mass ratio — and `o2_s1_lambda`
// (PID 0x24) is what the upstream wide-range sensor actually measured. Both
// live within a couple of percent of 1.000 in closed loop, so they render at
// three decimals: rounding to the 1 dp the other tiles use would flatten the
// entire meaningful range into a constant "1.0".
//
// There is deliberately NO O2-sensor-1 voltage tile: PID 0x24's voltage field
// is invariant in the stored data (2 distinct values across 29,103 rows, a
// flat 2.000 for the last six weeks), so it is left unaliased at ingest and
// has no canonical metric to render. Lambda is that sensor's real output.
const cmdAfr = computed(() => num("commanded_afr_ratio"));
const o2S1Lambda = computed(() => num("o2_s1_lambda"));
const fuelRail = computed(() => num("fuel_rail_pressure"));

// Emissions + aftertreatment
// Catalyst temps are stored in °C like every other temp metric, so they go
// through fmtTempC and follow the imperial toggle. The two commanded-actuator
// percentages have no imperial variant.
const catB1 = computed(() => num("catalyst_temp_b1"));
const catB2 = computed(() => num("catalyst_temp_b2"));
const cmdEgr = computed(() => num("commanded_egr"));
const cmdEvapPurge = computed(() => num("commanded_evap_purge"));

// Air / atmosphere
const iat = computed(() => num("intake_air_temp"));
// Outside air from the cluster, in °F as published (fmtTempF converts).
const ambientF = computed(() => num("ambient_air_temp_f"));
const map = computed(() => num("intake_manifold_pressure"));
const baro = computed(() => num("barometric_pressure"));
const timing = computed(() => num("timing_advance"));

// Trip context
// Odometer. The OBD metric is KILOMETRES; this tile used to render it raw and
// unlabelled, so an imperial user read "126959" as miles when it was really
// 126,959 km = 78,889 mi.
//
// `odometer_offset_km` is a per-vehicle correction the user sets on the Vehicles
// page. The PCM's internal distance counter and the instrument cluster are
// separate modules and do not agree — on the Pilot the PID reads ~51 km (32 mi)
// above the dash. That matters because fillup odometers are recorded from the
// DASH, and mixing the two sources into one odo chain corrupts the Δodo that
// recomputed MPG divides by.
//
// The column stores (PCM − dash), so a positive offset means the PCM reads high
// and we SUBTRACT to land on the dash-equivalent number the user expects to see.
const odometerKm = computed(() => {
  const raw = num("odometer");
  if (raw == null) return null;
  return raw - (vehicles.selectedVehicle?.odometer_offset_km ?? 0);
});
// `odometer_dash` (Mode 22, MILES) is the instrument cluster's own reading —
// exactly the number on the dash — so it wins whenever it exists and the
// offset-corrected PCM value above is only the fallback.
const odometerDashMi = computed(() => num("odometer_dash"));
const odometer = computed(() => {
  if (odometerDashMi.value != null) return convDistance(odometerDashMi.value, "mi");
  const km = odometerKm.value;
  if (km == null) return null;
  return useImperial.value ? km * 0.621371 : km;
});
const distUnit = computed(() => (useImperial.value ? "mi" : "km"));
// Kept as its own name so the odometer tile's template reads unambiguously;
// both distance tiles in this section share one unit.
const odometerUnit = distUnit;
const timeSinceStart = computed(() => num("time_since_engine_start"));
// PID 0x31, also KILOMETRES — same class of bug as the odometer above, and it
// sits in the same section. No offset applies (it is a since-code-clear
// counter, not the odo chain), but it still needs the conversion and the label.
const distSinceClear = computed(() => {
  const km = num("distance_since_code_clear");
  if (km == null) return null;
  return useImperial.value ? km * 0.621371 : km;
});

// === Derived widgets =====================================================

// Instant economy. fuel_rate from PID 9D is l/h, speed is km/h (WiCAN).
//   metric  : l/100km   = (l/h) ÷ (km/h) × 100
//   imperial: mpg (US)  = (km/h ÷ l/h) × 2.35215
const instantEconomy = computed<{ value: number | null; unit: string }>(() => {
  const s = speed.value; // km/h per WiCAN convention
  const fr = fuelRate.value; // l/h
  if (s == null || fr == null || fr <= 0.05 || s < 1) {
    return { value: null, unit: useImperial.value ? "mpg" : "L/100km" };
  }
  if (useImperial.value) return { value: (s / fr) * 2.35215, unit: "mpg" };
  return { value: (fr / s) * 100, unit: "L/100km" };
});

// Instant torque from torque % and reference torque (Honda Mode 01).
// The reference is N·m; imperial shows lb·ft (N·m × 0.7376).
const instantTorque = computed<string | null>(() => {
  const pct = torque.value;
  const ref = refTorque.value;
  if (pct == null || ref == null) return null;
  const nm = (pct / 100) * ref;
  return useImperial.value ? `≈ ${(nm * 0.7376).toFixed(0)} lb·ft` : `≈ ${nm.toFixed(0)} N·m`;
});

// Helpers
function fmtNum(v: number | null, digits = 1): string {
  return v == null ? "—" : v.toFixed(digits);
}
function fmtInt(v: number | null): string {
  return v == null ? "—" : Math.round(v).toLocaleString();
}
function fmtRunTime(seconds: number | null): string {
  if (seconds == null) return "—";
  const s = Math.round(seconds);
  if (s < 60) return s + " s";
  const m = Math.floor(s / 60);
  const r = s % 60;
  if (m < 60) return `${m}m ${r}s`;
  const h = Math.floor(m / 60);
  const rm = m % 60;
  return `${h}h ${rm}m`;
}
function fmtTrim(v: number | null): string {
  return v == null ? "—" : (v >= 0 ? "+" : "") + v.toFixed(1) + "%";
}
function trimClass(v: number | null): string {
  if (v == null) return "";
  if (Math.abs(v) >= 10) return "danger";
  if (Math.abs(v) >= 5) return "warn";
  return "ok";
}
</script>

<template>
  <div class="live">
    <header class="head">
      <h1>Live</h1>
      <div class="status">
        <Pill v-if="liveStatus" :state="liveStatus.state" :label="liveStatus.text" />
      </div>
    </header>

    <div v-if="!auth.queryOk" class="card">
      <p class="muted">Set up your QUERY token in Settings to start the live feed.</p>
    </div>
    <div v-else-if="!vehicleIdRef" class="card">
      <p class="muted">Select a vehicle from the picker above.</p>
    </div>
    <template v-else>
      <div v-if="parked" class="stale-banner" role="status">
        <span class="dot" aria-hidden="true" />
        <span><strong>Parked</strong>, last reading {{ ageText(newestShownMs!, tick) }}</span>
        <span class="banner-note">Gauges rest at zero; the dashed mark is where they last read. Tiles show last known values.</span>
      </div>
      <div v-else-if="lastFrameMs == null && status !== 'connecting'" class="stale-banner idle" role="status">
        <span class="dot" aria-hidden="true" />
        Waiting for the first frame — the vehicle is probably parked.
      </div>
      <div class="live-body" :class="{ parked }">
      <!-- Hero: RPM + speed -->
      <section class="hero">
        <ArcGauge
          :value="parked ? null : rpm"
          :ghost="parked ? rpm : null"
          :max="rpmScale.max"
          :warn-at="rpmScale.warn"
          :danger-at="rpmScale.danger"
          label="Engine RPM"
          unit="rpm"
          :size="240"
        />
        <ArcGauge
          :value="parked ? null : speedShown"
          :ghost="parked ? speedShown : null"
          :max="useImperial ? 120 : 200"
          :warn-at="useImperial ? 75 : 120"
          label="Speed"
          :unit="speedUnitLabel()"
          :size="240"
        />
      </section>

      <!-- Engine health -->
      <section>
        <h2 class="section-title">Engine</h2>
        <div class="tiles primary">
          <div class="card tile">
            <h3>Coolant</h3>
            <div class="big"><QtyValue :text="fmtTempC(coolant)" /></div>
            <ScaleBar :value="coolant" :min="40" :max="125" :normal="90" :limit="110" limit-side="high"
                      label="Coolant temperature" :value-text="fmtTempC(coolant)" />
            <div v-if="parked" class="tile-age">{{ asOf('coolant_temp') }}</div>
          </div>
          <div class="card tile">
            <h3>Battery</h3>
            <div class="big"><QtyValue :text="fmtNum(voltage, 2)" unit="V" /></div>
            <ScaleBar :value="voltage" :min="11" :max="15" :normal="parked ? 12.6 : 14.2" :limit="11.8" limit-side="low"
                      label="Battery voltage" :value-text="`${fmtNum(voltage, 2)} V`" />
            <div v-if="parked" class="tile-age">{{ asOf('control_module_voltage') }}</div>
          </div>
          <div class="card tile">
            <h3>Fuel level</h3>
            <div class="big"><QtyValue :text="fmtNum(fuelView?.pct ?? null, 0)" unit="%" /></div>
            <ScaleBar :value="fuelView?.pct ?? null" :min="0" :max="100" :limit="10" limit-side="low"
                      label="Fuel level" :value-text="`${fmtNum(fuelView?.pct ?? null, 0)} %`" />
            <div class="tile-age">{{ fuelView?.caption ?? "no reading" }}</div>
          </div>
          <div class="card tile">
            <h3>Fuel in tank</h3>
            <div class="big"><QtyValue :text="fmtVolume(fuelView?.liters ?? null, 'L', 1)" /></div>
            <div class="tile-age">{{ fuelView?.caption ?? "no reading" }}</div>
          </div>
          <div class="card tile wide">
            <h3>Misfires</h3>
            <div class="misfires">
              <div v-for="m in misfires" :key="m.cyl" class="cyl" :class="{ warn: (m.count ?? 0) > 0 }">
                <span class="cyl-n">{{ m.cyl }}</span>
                <span class="cyl-v">{{ fmtInt(m.count) }}</span>
              </div>
            </div>
            <div class="muted small">per-cylinder counters</div>
            <div v-if="parked" class="tile-age">{{ asOf(...misfireKeys) }}</div>
          </div>
        </div>
      </section>

      <!-- Transmission / cylinder deactivation -->
      <section>
        <h2 class="section-title">Transmission</h2>
        <div class="tiles primary">
          <div class="card tile">
            <h3>Gear</h3>
            <div class="big">{{ gearLabel(gear) }}</div>
            <div v-if="parked" class="tile-age">{{ asOf('gear_position') }}</div>
          </div>
          <div class="card tile">
            <h3>ATF temp</h3>
            <div class="big"><QtyValue :text="fmtTempC(atfTemp)" /></div>
            <ScaleBar :value="atfTemp" :min="30" :max="130" :normal="80" :limit="110" limit-side="high"
                      label="Transmission fluid temperature" :value-text="fmtTempC(atfTemp)" />
            <div v-if="parked" class="tile-age">{{ asOf('atf_temp') }}</div>
          </div>
          <div class="card tile">
            <h3>Active cylinders</h3>
            <div class="big" :class="{ ok: vcmActive(activeCyl) }">{{ cylindersLabel(activeCyl) }}</div>
            <div v-if="parked" class="tile-age">{{ asOf('active_cylinders') }}</div>
          </div>
        </div>
      </section>

      <!-- Tires -->
      <section>
        <h2 class="section-title">Tires</h2>
        <div class="card tpms-card">
          <TpmsGrid
            :pressure-kpa="tirePressure"
            :temp-c="tireTemp"
            :placard="tirePlacard"
            :ts-ms="tireTs"
            :now-ms="tick"
          />
          <div v-if="parked" class="tile-age">{{ asOf(...tireKeys) }}</div>
        </div>
      </section>

      <!-- Drivability -->
      <section>
        <h2 class="section-title">Drivability</h2>
        <div class="tiles">
          <div class="card tile">
            <h3>Throttle</h3>
            <div class="big"><QtyValue :text="fmtPct(throttle)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('throttle_position') }}</div>
          </div>
          <div class="card tile">
            <h3>Engine load</h3>
            <div class="big"><QtyValue :text="fmtPct(load)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('engine_load') }}</div>
          </div>
          <div class="card tile">
            <h3>MAF</h3>
            <div class="big"><QtyValue :text="fmtNum(maf, 2)" unit="g/s" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('maf_air_flow') }}</div>
          </div>
          <div class="card tile">
            <h3>Torque</h3>
            <div class="big"><QtyValue :text="fmtNum(torque, 0)" unit="%" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('engine_torque_pct') }}</div>
            <div class="muted small" v-if="instantTorque != null">{{ instantTorque }}</div>
          </div>
          <div class="card tile">
            <h3>Brake pressure</h3>
            <div class="big"><QtyValue :text="fmtBrakePsi(brake)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('brake_pressure') }}</div>
          </div>
        </div>
      </section>

      <!-- Fuel / economy -->
      <section>
        <h2 class="section-title">Fuel &amp; economy</h2>
        <div class="tiles">
          <div class="card tile">
            <h3>Fuel sensor</h3>
            <div class="big"><QtyValue :text="fmtNum(fuelSensorPct, 0)" unit="%" /></div>
            <div class="muted small">raw PCM reading, unsmoothed</div>
            <div v-if="parked" class="tile-age">{{ asOf('fuel_level') }}</div>
          </div>
          <div class="card tile">
            <h3>Fuel rate</h3>
            <div class="big"><QtyValue :text="fmtFuelRateLh(fuelRate)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('engine_fuel_rate', 'fuel_rate') }}</div>
          </div>
          <div class="card tile">
            <h3>Exhaust flow</h3>
            <div class="big"><QtyValue :text="fmtNum(exhaustFlow, 1)" unit="kg/h" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('engine_exhaust_flow') }}</div>
          </div>
          <div class="card tile" :class="{ highlight: instantEconomy.value != null }">
            <h3>Instant economy</h3>
            <div class="big">
              <QtyValue :text="fmtNum(instantEconomy.value, 1)" :unit="instantEconomy.unit" />
            </div>
            <div class="muted small">computed from fuel rate ÷ speed</div>
            <div v-if="parked" class="tile-age">{{ asOf('engine_fuel_rate', 'fuel_rate') }}</div>
          </div>
          <div class="card tile">
            <h3>STFT B1</h3>
            <div class="big" :class="trimClass(stftB1)">{{ fmtTrim(stftB1) }}</div>
            <div v-if="parked" class="tile-age">{{ asOf('stft_b1') }}</div>
          </div>
          <div class="card tile">
            <h3>LTFT B1</h3>
            <div class="big" :class="trimClass(ltftB1)">{{ fmtTrim(ltftB1) }}</div>
            <div v-if="parked" class="tile-age">{{ asOf('ltft_b1') }}</div>
          </div>
          <div class="card tile">
            <h3>STFT B2</h3>
            <div class="big" :class="trimClass(stftB2)">{{ fmtTrim(stftB2) }}</div>
            <div v-if="parked" class="tile-age">{{ asOf('stft_b2') }}</div>
          </div>
          <div class="card tile">
            <h3>LTFT B2</h3>
            <div class="big" :class="trimClass(ltftB2)">{{ fmtTrim(ltftB2) }}</div>
            <div v-if="parked" class="tile-age">{{ asOf('ltft_b2') }}</div>
          </div>
        </div>
      </section>

      <!-- Mixture / fuel delivery -->
      <section>
        <h2 class="section-title">Mixture &amp; fuel delivery</h2>
        <div class="tiles">
          <div class="card tile">
            <h3>Commanded AFR</h3>
            <div class="big"><QtyValue :text="fmtNum(cmdAfr, 3)" unit="λ" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('commanded_afr_ratio') }}</div>
          </div>
          <div class="card tile">
            <h3>O2 S1 lambda</h3>
            <div class="big"><QtyValue :text="fmtNum(o2S1Lambda, 3)" unit="λ" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('o2_s1_lambda') }}</div>
            <div class="muted small">upstream wide-range</div>
          </div>
          <div class="card tile">
            <h3>Fuel rail</h3>
            <div class="big"><QtyValue :text="fmtPressureKpa(fuelRail)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('fuel_rail_pressure') }}</div>
          </div>
        </div>
      </section>

      <!-- Emissions / aftertreatment -->
      <section>
        <h2 class="section-title">Emissions &amp; aftertreatment</h2>
        <div class="tiles">
          <div class="card tile">
            <h3>Catalyst B1</h3>
            <div class="big"><QtyValue :text="fmtTempC(catB1)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('catalyst_temp_b1') }}</div>
          </div>
          <div class="card tile">
            <h3>Catalyst B2</h3>
            <div class="big"><QtyValue :text="fmtTempC(catB2)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('catalyst_temp_b2') }}</div>
          </div>
          <div class="card tile">
            <h3>Commanded EGR</h3>
            <div class="big"><QtyValue :text="fmtPct(cmdEgr)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('commanded_egr') }}</div>
          </div>
          <div class="card tile">
            <h3>Evap purge</h3>
            <div class="big"><QtyValue :text="fmtPct(cmdEvapPurge)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('commanded_evap_purge') }}</div>
          </div>
        </div>
      </section>

      <!-- Air / atmosphere -->
      <section>
        <h2 class="section-title">Air &amp; atmosphere</h2>
        <div class="tiles">
          <div class="card tile">
            <h3>Intake air</h3>
            <div class="big"><QtyValue :text="fmtTempC(iat)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('intake_air_temp') }}</div>
          </div>
          <div class="card tile">
            <h3>Outside air</h3>
            <div class="big"><QtyValue :text="fmtTempF(ambientF)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('ambient_air_temp_f') }}</div>
          </div>
          <div class="card tile">
            <h3>MAP</h3>
            <div class="big"><QtyValue :text="fmtPressureKpa(map)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('intake_manifold_pressure') }}</div>
          </div>
          <div class="card tile">
            <h3>Baro</h3>
            <div class="big"><QtyValue :text="fmtPressureKpa(baro)" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('barometric_pressure') }}</div>
          </div>
          <div class="card tile">
            <h3>Timing</h3>
            <div class="big"><QtyValue :text="fmtNum(timing, 1)" unit="°" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('timing_advance') }}</div>
          </div>
        </div>
      </section>

      <!-- Trip context -->
      <section>
        <h2 class="section-title">Trip context</h2>
        <div class="tiles">
          <div class="card tile">
            <h3>Odometer</h3>
            <div class="big"><QtyValue :text="fmtInt(odometer)" :unit="odometerUnit" /></div>
            <div class="muted small">{{ odometerDashMi != null ? "from cluster" : "PCM, offset-corrected" }}</div>
            <div v-if="parked" class="tile-age">{{ asOf(odometerDashMi != null ? 'odometer_dash' : 'odometer') }}</div>
          </div>
          <div class="card tile">
            <h3>Run time</h3>
            <div class="big"><QtyValue :text="fmtRunTime(timeSinceStart)" unit="" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('time_since_engine_start') }}</div>
          </div>
          <div class="card tile">
            <h3>Distance since DTC clear</h3>
            <div class="big"><QtyValue :text="fmtInt(distSinceClear)" :unit="distUnit" /></div>
            <div v-if="parked" class="tile-age">{{ asOf('distance_since_code_clear') }}</div>
          </div>
        </div>
      </section>
      </div>
    </template>
  </div>
</template>

<style scoped>
.live {
  display: flex;
  flex-direction: column;
  gap: 1.2rem;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.status .badge {
  font-size: var(--fs-xs);
}
.hero {
  display: flex;
  flex-wrap: wrap;
  gap: 2rem;
  justify-content: center;
  background: var(--c-surface);
  border: 1px solid var(--c-border-soft);
  border-radius: var(--r-md);
  padding: 1.5rem 1rem;
}
.section-title {
  margin: 0 0 0.5rem 0;
  font-size: var(--fs-base);
  color: var(--c-ink1);
  font-weight: 600;
}
.tiles {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: 0.7rem;
}
.tile .scale {
  margin: 0.35rem 0 0.1rem;
}
.tile .big {
  font-size: 1.3rem;
  font-weight: 500;
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
}
/* Engine + transmission are what a glance is for; the diagnostic sections
   below keep every tile but read one step quieter. */
.tiles.primary .tile .big {
  font-size: 1.85rem;
}
.live-body {
  display: flex;
  flex-direction: column;
  gap: 1.2rem;
  transition: opacity 200ms;
}
/* Parked: values stay full contrast (the old 50 % opacity failed WCAG);
   the banner, the resting needles and each tile's age carry the state. */
.stale-banner {
  display: flex;
  align-items: center;
  gap: 0.55rem;
  padding: 0.6rem 0.9rem;
  border-radius: var(--r-md);
  border: 1px solid rgba(255, 176, 32, 0.35);
  background: var(--c-warn-soft);
  color: var(--c-ink1);
  font-size: var(--fs-sm);
}
.banner-note {
  margin-left: auto;
  font-size: var(--fs-sm);
  color: var(--c-ink2);
}
@media (max-width: 700px) {
  .stale-banner {
    flex-wrap: wrap;
  }
  .banner-note {
    margin-left: 0;
    flex-basis: 100%;
  }
}
.stale-banner .dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--c-warn);
}
.stale-banner.idle {
  border-color: var(--c-line1);
  background: var(--c-bg2);
  color: var(--c-ink2);
}
.stale-banner.idle .dot {
  background: var(--c-ink4);
}
.tile .big.ok {
  color: var(--c-success);
}
.tile .big.warn {
  color: var(--c-warn);
}
.tile .big.danger {
  color: var(--c-danger);
}
.tile.highlight {
  border-color: rgba(74, 222, 128, 0.35);
  box-shadow: 0 0 0 1px rgba(74, 222, 128, 0.2);
}
.tile .small {
  font-size: var(--fs-xs);
  margin-top: 0.15rem;
}
.tile.wide {
  grid-column: span 2;
}
@media (max-width: 400px) {
  .tile.wide {
    grid-column: auto;
  }
}
.misfires {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 0.3rem;
  margin-top: 0.2rem;
}
.cyl {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 0.2rem 0;
  border: 1px solid var(--c-line1);
  border-radius: 6px;
}
.cyl-n {
  font-size: var(--fs-xs);
  color: var(--c-ink3);
}
.cyl-v {
  font-family: "Geist Mono", ui-monospace, monospace;
  font-variant-numeric: tabular-nums;
  font-size: 1rem;
}
.cyl.warn {
  border-color: rgba(255, 176, 32, 0.55);
}
.cyl.warn .cyl-v {
  color: var(--c-warn);
}
.tpms-card {
  max-width: 420px;
}
.tpms-card .small {
  font-size: var(--fs-xs);
  margin-top: 0.4rem;
}
.tile-age {
  margin-top: 0.15rem;
  font-size: var(--fs-xs);
  color: var(--c-ink3);
}
</style>
