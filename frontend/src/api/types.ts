// Types mirror the API contract documented in CLAUDE thread for Phase B.
// If the backend OpenAPI is wired up later, swap to openapi-typescript-generated types.

export interface Vehicle {
  id: string;
  name: string;
  slug: string;
  description?: string | null;
  make?: string | null;
  model?: string | null;
  year?: number | null;
  vin?: string | null;
  fuelio_guid?: string | null;
  pid_profile_id?: string | null;
  pid_profile?: { id: string; name: string; description?: string | null } | null;
  tank_count?: number | null;
  tank1_capacity?: number | null;
  tank2_capacity?: number | null;
  // Fuelio unit codes (used by the Auto units toggle):
  //   dist_unit:        0=km, 1=mi
  //   fuel_unit:        0=l, 1=us_gal, 2=uk_gal
  //   consumption_unit: 0=l/100km, 1=mpg_us, 2=mpg_uk, 3=km/l
  dist_unit?: number | null;
  fuel_unit?: number | null;
  consumption_unit?: number | null;
  active?: boolean;
  // server-augmented fields (if available)
  last_seen_at?: string | null;
  last_metric?: string | null;
  /** Per-metric snapshot from vehicle_state.latest JSONB. Keyed by canonical
   *  metric name (e.g. "fuel_level"). Each entry has the value at the
   *  moment we last saw a reading for that metric. Empty/null when the
   *  vehicle has never reported. */
  latest?: Record<
    string,
    {
      time: string;
      source: string;
      value_num?: number | null;
      value_text?: string | null;
    }
  > | null;
  // Lifetime odometer reading from the freshest pid_readings entry
  // (or fillup history when no live data). Stored canonically in km;
  // convert at render time per the user's preferred units.
  latest_odo_km?: number | null;
  latest_odo_at?: string | null;
  // Lifetime cost-of-ownership inputs (Task #98). Both nullable
  // — the COO card hides the headline number until the user
  // enters a purchase price.
  purchase_price?: number | null;
  purchase_date?: string | null;
  // EPA combined MPG sticker. Reference line on the MPG chart; null
  // hides the overlay. (Task #90)
  epa_mpg_combined?: number | null;
  // Per-vehicle calibration: the highest raw fuel_level value observed
  // around an is_full=true fillup. Used to normalize the noisy sensor
  // so a physically full tank displays 100% even when the sensor caps
  // at 85%. (Migration 0016)
  fuel_level_calibration_pct?: number;
  // Hybrid fuel-level estimator state (migration 0017, ADR-019 follow-up).
  // tank_capacity_l: configured usable tank volume in liters (default 80).
  // fuel_level_estimate_l: persisted running estimate, mutated by fillups
  // (reset), trips (decrement), and engine-off sensor-snap (HIGH).
  // NULL when the estimator hasn't been seeded yet — frontend falls back
  // to the legacy smoothed-sensor display in that case.
  tank_capacity_l?: number | null;
  fuel_level_estimate_l?: number | null;
  fuel_level_estimate_updated_at?: string | null;
  // Instrument-cluster fuel quantity (ADR-025 amendment): newest
  // phone-captured `fuel_level_l` reading (litres, the dash gauge's own
  // damped figure) and when it was taken. Null when none in 7 days.
  fuel_cluster_l?: number | null;
  fuel_cluster_at?: string | null;
  // What to show as "fuel in tank", picked server-side: 'cluster' while
  // the cluster reading is < 10 min old or newer than the estimate, else
  // 'estimate'. fuel_display_pct is against fuel_full_l, the litres at which
  // the car's own gauge reads full. Absent on an older server.
  fuel_display_pct?: number | null;
  fuel_full_l?: number | null;
  fuel_display_l?: number | null;
  fuel_display_source?: "cluster" | "estimate" | null;
  fuel_display_at?: string | null;
  // User-measured (PCM counter − dash cluster) difference, in KILOMETRES
  // (migration 0020). The odometer we ingest over OBD comes from the PCM;
  // the odometer the user reads — and types into a fillup — comes from the
  // instrument cluster, and on some vehicles the two counters disagree by
  // tens of km. A positive value means the PCM reads HIGH, so clients
  // SUBTRACT it to render a dash-equivalent number.
  //
  // NULL = "not calibrated", which is deliberately distinct from a measured
  // 0.0. Presentation-only: nothing server-side rewrites stored readings.
  odometer_offset_km?: number | null;
  /** Engine redline. Scales the Live RPM gauge; null = default 6500. */
  redline_rpm?: number | null;
  /** Door-placard (recommended COLD) tire pressure, kPa, front = fl/fr and
   *  rear = rl/rr (migration 0025). Null = not set → placard visuals hidden.
   *  Entered / shown in psi on the Vehicles page. */
  tire_placard_front_kpa?: number | null;
  tire_placard_rear_kpa?: number | null;
  /** Server-augmented count of fillups (newer backends). */
  fillup_count?: number | null;
}

export interface Profile {
  id: string;
  name: string;
  description?: string | null;
  body?: unknown;
}

export interface Reading {
  time: string;
  vehicle_id: string;
  metric: string;
  value_num?: number | null;
  value_text?: string | null;
  source?: string | null;
}

export interface AggregateBucket {
  bucket: string;
  avg: number | null;
  min: number | null;
  max: number | null;
  count: number;
}

export interface Trip {
  id: string;
  vehicle_id: string;
  started_at: string;
  ended_at?: string | null;
  duration_s?: number | null;
  // Backend stores SI canonical units (km, kph, litres); frontend
  // converts at render time per the user's preferred system. Old
  // mi/mph/gal aliases kept optional so any in-flight responses with
  // the old shape don't error out.
  distance_km?: number | null;
  max_speed_kph?: number | null;
  avg_speed_kph?: number | null;
  avg_coolant_c?: number | null;
  max_rpm?: number | null;
  fuel_used_l?: number | null;
  dtc_count?: number | null;
  // Seconds engine-on but stopped (Task #91). Null on legacy trips
  // until the deriver re-runs.
  idle_s?: number | null;
  category?: string | null;
  notes?: string | null;
  /** Towing load. A load CONDITION, orthogonal to `category` — a towing
   *  trip is still a commute. Fuel economy under tow is not comparable to
   *  an ordinary trip, which is the whole point of flagging it. */
  is_towing?: boolean;
  /** Derived: no engine data existed for this window, so the phone recorded
   *  it alone — a boat, a bike, a passenger seat. Real journey, but its
   *  distance is not distance this vehicle drove. */
  gps_only?: boolean;
  // Per-trip weather observation captured at trip-open via
  // services/weather.py (Task #78). Sampled at the first GPS point
  // in the trip window — accurate to a city block + 1 hour.
  weather_temp_c?: number | null;
  weather_humidity_pct?: number | null;
  weather_precip_mm?: number | null;
  weather_wind_kph?: number | null;
  weather_code?: number | null;
  /** Provenance for the source-filter UI (TRIPS-2). "phone_batch"
   *  (post-drive HTTP batch), "deriver" (server-derived from raw
   *  activity), or "manual_merge" (user combined trips). */
  source?: string | null;
  /** @deprecated use distance_km */ distance_mi?: number | null;
  /** @deprecated use max_speed_kph */ max_speed?: number | null;
  /** @deprecated use fuel_used_l */ fuel_used?: number | null;
}

/**
 * Lookup table for WMO weather codes 0..99 → short label + emoji
 * the UI can show alongside the numeric reading. Values follow
 * Open-Meteo's interpretation of the WMO standard. Unknown codes
 * fall back to "—".
 * Reference: https://open-meteo.com/en/docs (search "WMO Weather code")
 */
export const WMO_CODE: Record<number, { label: string; icon: string }> = {
  0: { label: "clear", icon: "☀️" },
  1: { label: "mainly clear", icon: "🌤" },
  2: { label: "partly cloudy", icon: "⛅" },
  3: { label: "overcast", icon: "☁️" },
  45: { label: "fog", icon: "🌫" },
  48: { label: "rime fog", icon: "🌫" },
  51: { label: "light drizzle", icon: "🌦" },
  53: { label: "drizzle", icon: "🌦" },
  55: { label: "heavy drizzle", icon: "🌧" },
  61: { label: "light rain", icon: "🌧" },
  63: { label: "rain", icon: "🌧" },
  65: { label: "heavy rain", icon: "🌧" },
  71: { label: "light snow", icon: "🌨" },
  73: { label: "snow", icon: "🌨" },
  75: { label: "heavy snow", icon: "❄️" },
  77: { label: "snow grains", icon: "🌨" },
  80: { label: "rain showers", icon: "🌦" },
  81: { label: "rain showers", icon: "🌧" },
  82: { label: "violent showers", icon: "🌧" },
  85: { label: "snow showers", icon: "🌨" },
  86: { label: "snow showers", icon: "❄️" },
  95: { label: "thunderstorm", icon: "⛈" },
  96: { label: "thunderstorm with hail", icon: "⛈" },
  99: { label: "severe thunder", icon: "⛈" },
};

export interface TripSample {
  time: string;
  vehicle_speed?: number | null;
  engine_rpm?: number | null;
  coolant_temp?: number | null;
  throttle_position?: number | null;
  fuel_level?: number | null;
  control_module_voltage?: number | null;
  gps_lat?: number | null;
  gps_lon?: number | null;
}

export interface TripDtcRef {
  id: string;
  code: string;
  seen_at: string;
  description?: string | null;
}

export interface TripDetail extends Trip {
  samples: TripSample[];
  // Closest pid_readings odometer value within ±15 min of trip
  // start / end. Null when WiCAN didn't publish in that window.
  odo_start_km?: number | null;
  odo_end_km?: number | null;
  // Calibration-normalized fuel level at trip boundaries (0–100).
  fuel_level_start_pct?: number | null;
  fuel_level_end_pct?: number | null;
  // DTCs that fired during the trip's open window (from
  // dtc_events.seen_at, ascending).
  dtcs?: TripDtcRef[];
  /** TPMS summary over the trip window; null when no tire sensor reported. */
  tires?: TripTires | null;
  /** Braking from raw brake_pressure (bar). All null — not 0 — when the
   *  trip has no brake samples. Press = rising edge above 5 bar (re-presses
   *  within 1 s merged); hard = press peak ≥ 60 bar (provisional). */
  brake_events?: number | null;
  hard_brake_events?: number | null;
  max_brake_bar?: number | null;
  braking_s?: number | null;
}

/** One wheel's readings inside a trip. kPa / °C as stored. */
export interface TripTireCorner {
  corner: "fl" | "fr" | "rl" | "rr";
  pressure_start_kpa: number | null;
  pressure_end_kpa: number | null;
  pressure_min_kpa: number | null;
  pressure_max_kpa: number | null;
  temp_start_c: number | null;
  temp_end_c: number | null;
  /** Placard verdict, judged on the START pressure (coldest of the trip). */
  /** Door-placard verdict (server: pitstop/tires.py placard_verdict).
   *  placard_kpa null = no placard for this axle. */
  placard_kpa?: number | null;
  /** psi UNDER placard; negative = above. */
  below_placard_psi?: number | null;
  /** ≥ under_inflated_fraction (25 %) below placard — the car's TPMS light. */
  under_inflated?: boolean;
  /** ≥ below_spec_psi (3) under placard. */
  below_spec?: boolean;
}

export interface TripTires {
  /** Always the four corners, FL, FR, RL, RR. */
  corners: TripTireCorner[];
  /** Server-side low rule on END pressures (≥ low_delta_psi below highest). */
  low_corners: string[];
  low_delta_psi: number;
  /** Door-placard cold pressure per axle, kPa; null = not set. */
  placard_front_kpa?: number | null;
  placard_rear_kpa?: number | null;
  under_inflated_fraction?: number;
  below_spec_psi?: number;
}

export interface Dtc {
  id: string;
  vehicle_id: string;
  code: string;
  description?: string | null;
  detected_at: string;
  cleared_at?: string | null;
  active: boolean;
}

export interface HaSettings {
  enabled: boolean;
  url?: string | null;
  token_set: boolean;
  discovery_prefix?: string | null;
  per_pid_toggles?: Record<string, boolean> | null;
}

export interface HomeLocation {
  lat?: number | null;
  lon?: number | null;
}

/** Google Places API (New) — live nearby fuel prices (ADR-026). The key
 *  itself is never returned; only whether one is stored. */
export interface PlacesSettings {
  key_set: boolean;
  month_calls: number;
  monthly_cap: number;
}

export interface Settings {
  ha: HaSettings;
  home: HomeLocation;
  /** Optional: absent on backends older than ADR-026. */
  places?: PlacesSettings;
  disk_alert_pct?: number | null;
  /** Null = no auto-purge for OBD readings. Positive integer = nightly cron. */
  retention_readings_days?: number | null;
  /** Null = no auto-purge for client logs (warn/info/error). */
  retention_logs_days?: number | null;
  /** Null = no auto-purge for level='debug' rows specifically. */
  retention_logs_debug_days?: number | null;
}

/** PATCH /settings body — the write shape differs from the read shape for
 *  secrets: `ha.token` / `places.api_key` are write-only. A non-blank
 *  string sets the secret, explicit `null` clears it, and the field must be
 *  OMITTED (never "") to leave it unchanged. */
export interface SettingsPatch {
  ha?: {
    enabled?: boolean;
    url?: string | null;
    discovery_prefix?: string | null;
    token?: string | null;
    per_pid_toggles?: Record<string, boolean> | null;
  };
  home?: HomeLocation;
  places?: { api_key: string | null };
  disk_alert_pct?: number | null;
  retention_readings_days?: number | null;
  retention_logs_days?: number | null;
  retention_logs_debug_days?: number | null;
}

// ─── Nearby fuel prices (GET /fuel-prices/nearby, ADR-026) ────────────

export type FuelGrade = "REGULAR_UNLEADED" | "MIDGRADE" | "PREMIUM" | "DIESEL";

/** Every response is HTTP 200; the card renders `status` directly. */
export type NearbyPricesStatus =
  | "ok"
  | "no_key"
  | "no_location"
  | "quota_reached"
  | "upstream_error";

export interface NearbyOrigin {
  lat: number;
  lon: number;
  /** device = caller's lat/lon (phone only); vehicle = car's last GPS
   *  point; home = Settings → home. */
  source: "device" | "vehicle" | "home";
  /** Time of the vehicle GPS fix; null for device / home. */
  as_of: string | null;
}

export interface NearbyOtherPrice {
  /** Google's grade code — may be outside FuelGrade (E85, SP91, …). */
  grade: string;
  price: number;
  currency: string | null;
  updated_at: string | null;
}

export interface NearbyStation {
  place_id: string;
  name: string | null;
  address: string | null;
  lat: number;
  lon: number;
  distance_m: number;
  /** Null when the station reports no price for the requested grade —
   *  render "—", never 0. */
  price: number | null;
  currency: string | null;
  price_updated_at: string | null;
  other_prices: NearbyOtherPrice[];
  my_last_price: number | null;
  my_last_date: string | null;
  my_fillup_count: number;
  maps_url: string;
}

export interface NearbyPrices {
  status: NearbyPricesStatus;
  detail: string | null;
  grade: FuelGrade;
  radius_m: number;
  origin: NearbyOrigin | null;
  /** Null unless status is "ok". */
  fetched_at: string | null;
  cached: boolean;
  usage: { month_calls: number; monthly_cap: number };
  /** Server order: priced cheapest-first, then unpriced nearest-first. */
  stations: NearbyStation[];
}

// Field names mirror the backend API exactly (which mirrors Fuelio's CSV
// shape — odo / fuel_volume / price_total / mpg). Renames here would require
// a transform in every endpoint client, which we deliberately avoid.
export interface Fillup {
  id: string;
  vehicle_id: string;
  fillup_date: string;
  odo?: number | null;             // miles or km depending on vehicle.dist_unit
  fuel_volume?: number | null;     // gallons or l depending on vehicle.fuel_unit
  is_full?: boolean;
  is_missed?: boolean;
  // Both NUMERIC(10,N) — backend's Pydantic serialises Decimal as JSON
  // string, so consumers must coerce via Number() / our `toNum` helper
  // before doing arithmetic. The type reflects that reality.
  price_total?: number | string | null;
  price_per_unit?: number | string | null;
  station_id?: number | null;
  city?: string | null;
  lat?: number | null;
  lon?: number | null;
  notes?: string | null;
  tank_number?: number | null;
  fuel_type?: number | null;
  /** Fuelio's free-text weather field (rarely populated). Different
   *  from the structured weather_* columns populated by the backend
   *  Open-Meteo fetcher (Task #78). */
  weather?: string | null;
  weather_temp_c?: number | null;
  weather_humidity_pct?: number | null;
  weather_precip_mm?: number | null;
  weather_wind_kph?: number | null;
  weather_code?: number | null;
  exclude_distance?: boolean;
  // Computed: backend returns `mpg` (recomputed from odo deltas + volume,
  // Fuelio-style chain rule with partial-fill rollup) and `mpg_reported`
  // (the value in the source export, kept for comparison).
  mpg?: number | null;
  mpg_reported?: number | null;
  fuelio_guid?: string | null;
}

export interface Expense {
  id: string;
  vehicle_id: string;
  title?: string | null;
  expense_date: string;
  /** Odometer in the vehicle's distance unit (backend field name). */
  odo?: number | null;
  /** Decimal on the wire — may arrive as a JSON string. */
  cost: number | string;
  /** Integer FK into /expense-categories. */
  cost_type_id?: number | null;
  notes?: string | null;
  remind_odo?: number | null;
  remind_date?: string | null;
  repeat_odo?: number | null;
  repeat_months?: number | null;
  is_income?: boolean;
  is_template?: boolean;
  fuelio_guid?: string | null;
}

export interface Category {
  id: number | string;
  name: string;
  priority?: number | null;
  color?: string | null;
}

export interface Reminder {
  expense_id: string;
  vehicle_id: string;
  title: string;
  category_name?: string | null;
  current_odo?: number | null;
  remind_odo?: number | null;
  remind_date?: string | null;
  miles_remaining?: number | null;
  days_remaining?: number | null;
  status: "overdue" | "upcoming";
}

export interface ReminderGroup {
  overdue: Reminder[];
  upcoming: Reminder[];
}

export interface MpgPoint {
  period: string;
  mpg: number | null;
  fillup_count?: number;
  /** Mean outside temperature (°C) of the period's fillups; null when none has weather. */
  temp_c?: number | null;
}

export interface CostPerMiPoint {
  period: string;
  cost_per_mi: number | null;
  miles?: number | null;
  total_cost?: number | null;
}

export interface MonthlySpend {
  month: string;
  fuel: number;
  service: number;
  total: number;
}

export interface StationCluster {
  cluster_id: string;
  lat: number | null;
  lon: number | null;
  name?: string | null;
  fillup_count: number;
  total_volume?: number | null;
  total_cost?: number | null;
  last_visit?: string | null;
}

/**
 * /analytics/mpg-overlay returns two parallel time-series:
 *   obd_mpg     — derived per-trip from distance / fuel-used-l
 *   fillup_mpg  — recomputed per-fillup from (distance since last full / volume)
 * Both are sparse — each entry is a single sample.
 */
export interface MpgOverlay {
  obd_mpg: { time: string; mpg: number }[];
  fillup_mpg: { time: string; mpg: number }[];
}

export interface LiveMessage {
  vehicle_id: string;
  time: string;
  metric: string;
  value_num?: number | null;
  value_text?: string | null;
  source?: string | null;
}

export type AnalyticsWindow = "month" | "3m" | "year" | "all";

// ─── logs ─────────────────────────────────────────────────────────────

export type LogLevel = "debug" | "info" | "warn" | "error";
export type LogSource = "phone" | "web" | "backend" | "wican" | "test";

export interface LogEntry {
  id: number | string;
  ts: string;
  source: LogSource;
  level: LogLevel;
  message: string;
  vehicle_id?: string | null;
  device_id?: string | null;
  context?: Record<string, unknown> | null;
  client_ts?: string | null;
}

export interface LogIngestEntry {
  ts?: string;
  source: LogSource;
  level: LogLevel;
  message: string;
  vehicle_id?: string | null;
  device_id?: string | null;
  client_ts?: string;
  context?: Record<string, unknown> | null;
}

export interface LogRecentParams {
  source?: string;
  level?: string;
  vehicle_id?: string;
  from?: string;
  to?: string;
  q?: string;
  limit?: number;
}

export interface FuelioImportPreview {
  dry_run: boolean;
  vehicles?: { name: string; guid: string; existing: boolean }[];
  fillups?: { total: number; new: number; updated: number };
  expenses?: { total: number; new: number; updated: number };
  pictures?: { total: number };
  warnings?: string[];
  errors?: string[];
  // backend may include other fields; we accept them as-is
  [key: string]: unknown;
}

// ─── insights (GET /analytics/insights) ─────────────────────────────────
// Contract: backend pitstop/insights.py module docstring. Every number is
// already in display units and every sentence is server-written; the web
// only lays them out (ADR-013).

export type InsightStatus = "good" | "watch" | "bad" | "info" | "learning";

export interface InsightBand {
  lo: number;
  hi: number;
  label: string;
}
export interface InsightRef {
  value: number;
  label: string;
}
export interface InsightBar {
  label: string;
  value: number;
  n: number;
  highlight: boolean;
}
export interface InsightBarsChart {
  kind: "bars";
  y_unit: string;
  bars: InsightBar[];
  band: InsightBand | null;
  ref: InsightRef | null;
}
export interface InsightLinesChart {
  kind: "lines";
  x_type: "time";
  y_unit: string;
  /** points: [epoch_ms, y] */
  series: { name: string; points: [number, number][] }[];
  band: InsightBand | null;
  ref: InsightRef | null;
}
export interface InsightPointsChart {
  kind: "points";
  x_unit: string;
  y_unit: string;
  points: [number, number][];
}
export type InsightChart = InsightBarsChart | InsightLinesChart | InsightPointsChart;

export interface InsightCard {
  id: string;
  group: string;
  title: string;
  status: InsightStatus;
  headline: string;
  detail: string | null;
  value: number | null;
  value_unit: string | null;
  chart: InsightChart | null;
  how: string;
  tip: string | null;
  sample: string | null;
  /** The period this card looked at ("Last 30 days", "All data", …).
   *  Each card picks its own window server-side. */
  window: string | null;
  progress: { have: number; need: number; unit: string } | null;
}

export interface InsightGroup {
  id: string;
  title: string;
}

export interface InsightsResponse {
  groups: InsightGroup[];
  /** Insight ids that need a look, worst first. */
  attention: string[];
  insights: InsightCard[];
  generated_at: string;
  /** Trips the background worker hasn't analysed yet (backfill after an
   *  upgrade); cards that need them fill in as it catches up. */
  pending_trips: number;
}
