import { apiQuery, apiIngest } from "./index";
import type {
  Vehicle,
  Profile,
  Reading,
  AggregateBucket,
  Trip,
  TripDetail,
  Dtc,
  Settings,
  SettingsPatch,
  FuelGrade,
  NearbyPrices,
  Fillup,
  Expense,
  Category,
  Reminder,
  ReminderGroup,
  MpgPoint,
  CostPerMiPoint,
  MonthlySpend,
  StationCluster,
  MpgOverlay,
  AnalyticsWindow,
  FuelioImportPreview,
  LogEntry,
  LogIngestEntry,
  LogRecentParams,
  InsightsResponse,
} from "./types";

// ─── vehicles ─────────────────────────────────────────────────────────

export async function listVehicles(): Promise<Vehicle[]> {
  const r = await apiQuery.get<Vehicle[]>("/vehicles");
  return r.data;
}
export async function getVehicle(id: string): Promise<Vehicle> {
  const r = await apiQuery.get<Vehicle>(`/vehicles/${id}`);
  return r.data;
}
export async function createVehicle(payload: Partial<Vehicle>): Promise<Vehicle> {
  const r = await apiIngest.post<Vehicle>("/vehicles", payload);
  return r.data;
}
export async function updateVehicle(id: string, payload: Partial<Vehicle>): Promise<Vehicle> {
  const r = await apiIngest.patch<Vehicle>(`/vehicles/${id}`, payload);
  return r.data;
}
export async function deleteVehicle(id: string): Promise<void> {
  await apiIngest.delete(`/vehicles/${id}`);
}

// ─── profiles ─────────────────────────────────────────────────────────

export async function listProfiles(): Promise<Profile[]> {
  const r = await apiQuery.get<Profile[]>("/profiles");
  return r.data;
}
export async function getProfile(id: string): Promise<Profile> {
  const r = await apiQuery.get<Profile>(`/profiles/${id}`);
  return r.data;
}
export async function createProfile(payload: Partial<Profile>): Promise<Profile> {
  const r = await apiIngest.post<Profile>("/profiles", payload);
  return r.data;
}
export async function updateProfile(id: string, payload: Partial<Profile>): Promise<Profile> {
  const r = await apiIngest.put<Profile>(`/profiles/${id}`, payload);
  return r.data;
}
export async function deleteProfile(id: string): Promise<void> {
  await apiIngest.delete(`/profiles/${id}`);
}

// ─── readings ─────────────────────────────────────────────────────────

export interface ReadingsParams {
  vehicle_id: string;
  metric: string;
  from?: string;
  to?: string;
  limit?: number;
}
export async function listReadings(p: ReadingsParams): Promise<Reading[]> {
  const r = await apiQuery.get<Reading[]>("/readings", { params: p });
  return r.data;
}

export interface AggregateParams extends ReadingsParams {
  bucket: "hour" | "day";
}
export async function aggregateReadings(p: AggregateParams): Promise<AggregateBucket[]> {
  const r = await apiQuery.get<AggregateBucket[]>("/readings/aggregate", { params: p });
  return r.data;
}

export interface LatestReading {
  metric: string;
  value: number | string | null;
  time: string;
  source: string;
}
/** Newest reading per metric in the last 30 days (GET /readings/latest).
 *  Resolves null when the backend predates the endpoint (404) so callers can
 *  fall back to their old behaviour instead of surfacing an error. */
export async function latestReadings(vehicleId: string): Promise<LatestReading[] | null> {
  try {
    const r = await apiQuery.get<LatestReading[]>("/readings/latest", {
      params: { vehicle_id: vehicleId },
    });
    return r.data;
  } catch (e: unknown) {
    const status = (e as { response?: { status?: number } })?.response?.status;
    if (status === 404 || status === 405) return null;
    throw e;
  }
}

// ─── trips ────────────────────────────────────────────────────────────

export type TripSort = "recent" | "distance" | "duration" | "top_speed" | "max_rpm" | "fuel";
export type TripSourceFilter = "phone_batch" | "manual_merge" | "other";
export interface TripListParams {
  vehicle_id?: string;
  from?: string;
  to?: string;
  limit?: number;
  offset?: number;
  /** Server-side ordering (newer backends; older ones ignore it). */
  sort?: TripSort;
  /** Server-side provenance filter; omit for all. */
  source?: TripSourceFilter;
  /** true → towing trips only. */
  towing?: boolean;
}
export async function listTrips(
  p: TripListParams,
): Promise<{ items: Trip[]; total: number }> {
  const r = await apiQuery.get<Trip[]>("/trips", { params: p });
  const total = parseInt(r.headers["x-total-count"] ?? "0", 10) || r.data.length;
  return { items: r.data, total };
}
export interface ServerVersion {
  version: string;
  git_sha: string;
  build_time: string;
}
/** Latest release on GitHub. Direct fetch — no auth, no apiQuery
 *  client, no token. Used by the sidebar to compare to the deployed
 *  /version and surface an "update available" badge (UX-2). */
export interface GithubRelease {
  tag_name: string;
  html_url: string;
  published_at: string;
}
export async function getLatestGithubRelease(): Promise<GithubRelease | null> {
  try {
    const r = await fetch("https://api.github.com/repos/Pr0zak/pitstop/releases/latest", {
      headers: { Accept: "application/vnd.github+json" },
    });
    if (!r.ok) return null;
    return await r.json() as GithubRelease;
  } catch {
    return null;
  }
}

/** Compare semver-ish "vX.Y.Z" strings. Returns negative if a<b,
 *  zero if equal, positive if a>b. Non-numeric segments compare
 *  lexically. */
export function compareVersions(a: string, b: string): number {
  const norm = (v: string) => v.replace(/^v/i, "").split(".");
  const A = norm(a);
  const B = norm(b);
  for (let i = 0; i < Math.max(A.length, B.length); i++) {
    const ai = parseInt(A[i] ?? "0", 10);
    const bi = parseInt(B[i] ?? "0", 10);
    if (Number.isNaN(ai) || Number.isNaN(bi)) {
      const cmp = (A[i] ?? "").localeCompare(B[i] ?? "");
      if (cmp !== 0) return cmp;
      continue;
    }
    if (ai !== bi) return ai - bi;
  }
  return 0;
}

export async function getVersion(): Promise<ServerVersion> {
  // /version is unauthenticated — include skipAuth via raw axios.
  const r = await apiQuery.get<ServerVersion>("/version");
  return r.data;
}

/** Server-side update check — backend calls GitHub /releases/latest and
 *  compares to the running PITSTOP_VERSION. Cached 60 s server-side so
 *  we don't burn the unauthenticated rate limit. Mirrors Zonik's
 *  /api/updates response shape. */
export interface UpdateCheck {
  update_available: boolean;
  current_version: string;
  current_sha: string;
  latest_version?: string;
  latest_name?: string | null;
  latest_body?: string | null;
  latest_url?: string | null;
  latest_published_at?: string | null;
  error?: string;
}
export async function checkUpdates(): Promise<UpdateCheck> {
  const r = await apiQuery.get<UpdateCheck>("/admin/updates");
  return r.data;
}

/** Kick the in-app upgrade. Returns immediately; the backend spawns a
 *  detached `docker:27-cli` sidecar that does the pull + recreate. This
 *  request's connection will be torn down when the new backend container
 *  takes over — callers should poll /version to detect completion. */
export interface UpgradeKick {
  status: string;
  target: string;
  current: string;
  sidecar_container: string;
}
export async function triggerUpgrade(target?: string): Promise<UpgradeKick> {
  const r = await apiIngest.post<UpgradeKick>("/admin/upgrade", null, {
    params: target ? { target } : {},
  });
  return r.data;
}

export async function getTrip(id: string): Promise<TripDetail> {
  const r = await apiQuery.get<TripDetail>(`/trips/${id}`);
  return r.data;
}
export interface TripRoutePoint {
  t: string;
  lat: number;
  lon: number;
  alt_m: number | null;
  speed_mps: number | null;
  heading_deg: number | null;
  accuracy_m: number | null;
}
export async function getTripRoute(id: string): Promise<{ trip_id: string; points: TripRoutePoint[] }> {
  const r = await apiQuery.get<{ trip_id: string; points: TripRoutePoint[] }>(`/trips/${id}/route`);
  return r.data;
}
export async function updateTrip(id: string, payload: Partial<Trip>): Promise<Trip> {
  const r = await apiIngest.patch<Trip>(`/trips/${id}`, payload);
  return r.data;
}
export async function deleteTrip(id: string): Promise<void> {
  await apiIngest.delete(`/trips/${id}`);
}
/** Merge two or more trips into one (MERGE-N). The earliest trip (by
 *  `started_at`) wins as the surviving row regardless of which id is
 *  passed as `keepId`; `otherIds` are deleted server-side and their
 *  stats folded in. Source becomes `manual_merge`. */
export async function mergeTrips(keepId: string, otherIds: string[]): Promise<Trip> {
  const r = await apiIngest.post<Trip>(`/trips/${keepId}/merge`, {
    other_trip_ids: otherIds,
  });
  return r.data;
}

// ─── DTCs ─────────────────────────────────────────────────────────────

export async function listDtcs(vehicleId: string, activeOnly = true): Promise<Dtc[]> {
  const r = await apiQuery.get<Dtc[]>("/dtcs", {
    params: { vehicle_id: vehicleId, active_only: activeOnly },
  });
  return r.data;
}
export async function clearDtc(id: string): Promise<void> {
  await apiIngest.post(`/dtcs/clear/${id}`);
}
export interface DtcTimelineCode {
  code: string;
  description: string | null;
  count: number;
  first_seen: string;
  last_seen: string;
  active: boolean;
  /** trip_id / trip_distance_km: the drive the occurrence fell in (newer
   *  backends; absent or null otherwise). */
  events: { id: string; seen_at: string; trip_id?: string | null; trip_distance_km?: number | null }[];
}
export interface DtcTimeline {
  codes: DtcTimelineCode[];
  window_days: number;
}
export async function getDtcsTimeline(
  vehicleId: string,
  days = 365,
): Promise<DtcTimeline> {
  const r = await apiQuery.get<DtcTimeline>("/dtcs/timeline", {
    params: { vehicle_id: vehicleId, days },
  });
  return r.data;
}

// ─── settings ─────────────────────────────────────────────────────────

export async function getSettings(): Promise<Settings> {
  const r = await apiQuery.get<Settings>("/settings");
  return r.data;
}
export async function updateSettings(payload: SettingsPatch): Promise<Settings> {
  const r = await apiIngest.patch<Settings>("/settings", payload);
  return r.data;
}
export async function testHa(): Promise<{ ok: boolean; status_code?: number }> {
  const r = await apiIngest.post<{ ok: boolean; status_code?: number }>("/settings/ha/test");
  return r.data;
}

// ─── HondaLink connectivity test (diagnostic; nothing is stored) ───────
export interface HondaLinkStep {
  step: string;
  ok: boolean;
  detail: string;
}
export interface HondaLinkVehicle {
  model_year?: number | string | null;
  model?: string | null;
  vin_last4?: string;
}
export interface HondaLinkTestResult {
  ok: boolean;
  steps: HondaLinkStep[];
  vehicles: HondaLinkVehicle[];
  dashboard: Record<string, unknown> | null;
}
export async function testHondaLink(
  email: string,
  password: string,
): Promise<HondaLinkTestResult> {
  // Read-only diagnostic → query token. It deliberately does NOT use the
  // ingest client: a 401 there wipes the stored ingest token (the global
  // response interceptor), and this test being the first write-scoped
  // action most users click made that easy to trip.
  // The async dashboard path polls Honda for up to ~50s while the car's
  // modem wakes, so this one call needs a longer timeout than the 30s
  // default the shared client uses.
  const r = await apiQuery.post<HondaLinkTestResult>(
    "/hondalink/test",
    { email, password },
    { timeout: 90_000 },
  );
  return r.data;
}

// ─── PID Lab (one-shot Mode 22 probes through the WiCAN; nothing stored) ──
export interface PidLabSignalDef {
  name: string;
  unit: string;
  payload_index: number;
}
export interface PidLabProbe {
  id: string;
  module: string;
  module_id: string;
  did: string;
  title: string;
  tx_id: string;
  check: string;
  verified: boolean;
  signals: PidLabSignalDef[];
}
export interface PidLabCatalog {
  wican_url: string;
  probes: PidLabProbe[];
}
export interface PidLabSignal {
  name: string;
  value: number | null;
  unit: string;
  label: string | null;
  payload_index: number;
}
export interface PidLabResult {
  ok: boolean;
  request: { tx_id: string; rx_id: string; data: string };
  http_status?: number;
  elapsed_ms?: number;
  response?: string;
  length?: number;
  signals?: PidLabSignal[];
  error?: string;
  transcript?: string;
}
export interface PidLabDevice {
  base_url: string;
  info: Record<string, unknown> | null;
  autopid: Record<string, unknown> | null;
  autopid_live_params: number;
  errors?: Record<string, string>;
}
export async function getPidLabCatalog(): Promise<PidLabCatalog> {
  const r = await apiQuery.get<PidLabCatalog>("/pidlab/catalog");
  return r.data;
}
export async function getPidLabDevice(baseUrl: string): Promise<PidLabDevice> {
  const r = await apiQuery.get<PidLabDevice>("/pidlab/device", {
    params: baseUrl ? { base_url: baseUrl } : {},
  });
  return r.data;
}
export async function runPidLab(body: {
  probe?: string;
  module_id?: string;
  data?: string;
  base_url?: string;
}): Promise<PidLabResult> {
  const r = await apiQuery.post<PidLabResult>("/pidlab/run", body);
  return r.data;
}

// ─── fillups ──────────────────────────────────────────────────────────

export interface FillupListParams {
  vehicle_id?: string;
  from?: string;
  to?: string;
  limit?: number;
  offset?: number;
}
export async function listFillups(
  p: FillupListParams,
): Promise<{ items: Fillup[]; total: number }> {
  const r = await apiQuery.get<Fillup[]>("/fillups", { params: p });
  const total = parseInt(r.headers["x-total-count"] ?? "0", 10) || r.data.length;
  return { items: r.data, total };
}
export async function createFillup(payload: Partial<Fillup>): Promise<Fillup> {
  const r = await apiIngest.post<Fillup>("/fillups", payload);
  return r.data;
}
export async function updateFillup(id: string, payload: Partial<Fillup>): Promise<Fillup> {
  const r = await apiIngest.patch<Fillup>(`/fillups/${id}`, payload);
  return r.data;
}
export async function deleteFillup(id: string): Promise<void> {
  await apiIngest.delete(`/fillups/${id}`);
}

// ─── expenses ─────────────────────────────────────────────────────────

export interface ExpenseListParams {
  vehicle_id?: string;
  category_id?: string;
  from?: string;
  to?: string;
}
export async function listExpenses(p: ExpenseListParams): Promise<Expense[]> {
  const r = await apiQuery.get<Expense[]>("/expenses", { params: p });
  return r.data;
}
export async function createExpense(payload: Partial<Expense>): Promise<Expense> {
  const r = await apiIngest.post<Expense>("/expenses", payload);
  return r.data;
}
export async function updateExpense(id: string, payload: Partial<Expense>): Promise<Expense> {
  const r = await apiIngest.patch<Expense>(`/expenses/${id}`, payload);
  return r.data;
}
export async function deleteExpense(id: string): Promise<void> {
  await apiIngest.delete(`/expenses/${id}`);
}
export async function listCategories(): Promise<Category[]> {
  const r = await apiQuery.get<Category[]>("/expense-categories");
  return r.data;
}

// ─── analytics ────────────────────────────────────────────────────────

export async function mpgTrend(
  vehicleId: string,
  window: AnalyticsWindow,
): Promise<{ points: MpgPoint[] }> {
  const r = await apiQuery.get<{ points: MpgPoint[] }>("/analytics/mpg", {
    params: { vehicle_id: vehicleId, window },
  });
  return r.data;
}
export async function costPerMile(
  vehicleId: string,
  window: AnalyticsWindow,
): Promise<{ points: CostPerMiPoint[] }> {
  const r = await apiQuery.get<{ points: CostPerMiPoint[] }>("/analytics/cost-per-mi", {
    params: { vehicle_id: vehicleId, window },
  });
  return r.data;
}
export async function monthlySpend(
  vehicleId: string,
  months = 12,
): Promise<{ months: MonthlySpend[] }> {
  const r = await apiQuery.get<{ months: MonthlySpend[] }>("/analytics/monthly-spend", {
    params: { vehicle_id: vehicleId, months },
  });
  return r.data;
}
export async function stationsCluster(vehicleId: string): Promise<StationCluster[]> {
  const r = await apiQuery.get<StationCluster[]>("/analytics/stations", {
    params: { vehicle_id: vehicleId },
  });
  return r.data;
}

export interface StationPrice {
  cluster_id: string;
  name: string | null;
  lat: number | null;
  lon: number | null;
  fillup_count: number;
  latest_price: number;
  latest_date: string;
  avg_price: number;
  delta_pct: number | null;
  recent: { date: string; price_per_unit: number; fuel_volume: number }[];
}

export async function stationPrices(
  vehicleId?: string,
  limitPerStation = 5,
): Promise<StationPrice[]> {
  const r = await apiQuery.get<StationPrice[]>("/analytics/station-prices", {
    params: {
      ...(vehicleId ? { vehicle_id: vehicleId } : {}),
      limit_per_station: limitPerStation,
    },
  });
  return r.data;
}
// Live nearby prices from Google Places (ADR-026). No lat/lon from the
// web: the UI is plain http on the LAN where browsers refuse geolocation,
// so the server searches around the car's last GPS point, then home.
// Always a 200 — the card renders `status`. Uncached lookups cost money,
// so callers fetch on demand only (no polling).
export async function nearbyFuelPrices(
  vehicleId: string | null | undefined,
  grade: FuelGrade = "REGULAR_UNLEADED",
): Promise<NearbyPrices> {
  const r = await apiQuery.get<NearbyPrices>("/fuel-prices/nearby", {
    params: { ...(vehicleId ? { vehicle_id: vehicleId } : {}), grade },
  });
  return r.data;
}

export interface EiaWeeklyPoint {
  week_of: string;
  price: number;
}
export interface EiaWeekly {
  region: string;
  points: EiaWeeklyPoint[];
}

export async function eiaWeekly(
  region = "midwest",
  weeks = 52,
): Promise<EiaWeekly> {
  const r = await apiQuery.get<EiaWeekly>("/analytics/eia-weekly", {
    params: { region, weeks },
  });
  return r.data;
}

export async function mpgOverlay(
  vehicleId: string,
  from?: string,
  to?: string,
): Promise<MpgOverlay> {
  const r = await apiQuery.get<MpgOverlay>("/analytics/mpg-overlay", {
    params: { vehicle_id: vehicleId, from, to },
  });
  return r.data;
}

// Combined-trips heatmap (MAP-1). Each point is [lat, lon, weight]
// where weight is count(*) for the density metric or avg(speed_mps)
// for the speed metric — server-side rounded to 4 decimals (~11 m)
// and grouped, capped at 30k cells per response.
export type HeatmapMetric = "density" | "speed";
export interface HeatmapResponse {
  metric: HeatmapMetric;
  count: number;
  points: [number, number, number][];
}
export async function getHeatmap(
  vehicleId: string,
  metric: HeatmapMetric = "density",
): Promise<HeatmapResponse> {
  const r = await apiQuery.get<HeatmapResponse>("/analytics/heatmap", {
    params: { vehicle_id: vehicleId, metric },
  });
  return r.data;
}

// Combined-trips polyline trace (MAP-3). Returns every Nth ordered GPS
// fix so the frontend can break the stream into per-trip polyline
// segments and render them with per-segment colour. Polyline overlap
// gives free density visualization — drawing the same road 50 times at
// low opacity makes it saturated.
export interface RouteTracePoint {
  // [lat, lon, speed_mps, epoch_seconds]
  0: number;
  1: number;
  2: number;
  3: number;
}
export interface RouteTraceResponse {
  total: number;
  stride: number;
  count: number;
  points: [number, number, number, number][];
}
export async function getRouteTrace(
  vehicleId: string,
  maxPoints = 25000,
): Promise<RouteTraceResponse> {
  const r = await apiQuery.get<RouteTraceResponse>("/analytics/route-trace", {
    params: { vehicle_id: vehicleId, max_points: maxPoints },
  });
  return r.data;
}

export interface EngineHoursPoint {
  month: string;
  cumulative_hours: number;
  cumulative_km: number | null;
}
export interface EngineHours {
  total_hours: number;
  hrs_per_100mi: number | null;
  points: EngineHoursPoint[];
}
export async function getEngineHours(vehicleId: string): Promise<EngineHours> {
  const r = await apiQuery.get<EngineHours>("/analytics/engine-hours", {
    params: { vehicle_id: vehicleId },
  });
  return r.data;
}

export interface FuelTrimPoint { time: string; pct: number }
export interface FuelTrimResponse {
  series: Record<string, FuelTrimPoint[]>;
  window_days: number;
}
export async function getFuelTrimHistory(
  vehicleId: string,
  days = 180,
): Promise<FuelTrimResponse> {
  const r = await apiQuery.get<FuelTrimResponse>("/analytics/fuel-trim", {
    params: { vehicle_id: vehicleId, days },
  });
  return r.data;
}

/** GET /analytics/tires — see backend pitstop/tires.py assemble_tire_analytics.
 *  Days are UTC days; every day of the window is present (nulls when empty). */
export interface TireDaily {
  day: string;
  pressure_min_kpa: number | null;
  pressure_mean_kpa: number | null;
  pressure_max_kpa: number | null;
  temp_mean_c: number | null;
  temp_max_c: number | null;
  /** First cold reading of that day (parked ≥ cold_park_hours). */
  cold_pressure_kpa: number | null;
  /** Day max − day cold, psi. */
  warmup_psi: number | null;
}
export interface TireColdReading {
  time: string;
  pressure_kpa: number;
  temp_c: number | null;
}
export interface TireCornerHistory {
  corner: "fl" | "fr" | "rl" | "rr";
  daily: TireDaily[];
  cold_readings: TireColdReading[];
  current_cold_kpa: number | null;
  current_cold_at: string | null;
  /** True after air was added and no cold reading since: current_cold_kpa
   *  is the newest reading corrected to the outside temperature. */
  current_cold_estimated?: boolean;
  /** Last time air was seen going in; the trend restarts there. */
  aired_up_at?: string | null;
  slope_psi_per_week: number | null;
  slope_samples: number;
  /** From the Slow-leak check (temperature-corrected, split at air-ups),
   *  the same rule as the phone's Insights card. */
  possible_slow_leak: boolean;
  /** That check's rate for a flagged tire, psi/day (negative); else null. */
  leak_psi_per_day?: number | null;
  warmup_median_psi: number | null;
  /** Placard verdict on current_cold_kpa. */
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
export interface TireAnalytics {
  has_data: boolean;
  window_days: number;
  days: string[];
  ambient: { day: string; ambient_mean_f: number | null }[];
  corners: TireCornerHistory[];
  low_corners: string[];
  low_delta_psi: number;
  slow_leak_psi_per_week: number;
  slow_leak_min_samples: number;
  cold_park_hours: number;
  /** Door-placard cold pressure per axle, kPa; null = not set. */
  placard_front_kpa?: number | null;
  placard_rear_kpa?: number | null;
  under_inflated_fraction?: number;
  below_spec_psi?: number;
}
export async function getTireAnalytics(vehicleId: string, days = 90): Promise<TireAnalytics> {
  const r = await apiQuery.get<TireAnalytics>("/analytics/tires", {
    params: { vehicle_id: vehicleId, days },
  });
  return r.data;
}

export interface CostBreakdownMonth {
  month: string;
  total: number;
  categories: Record<string, number>;
}
export interface CostBreakdown {
  months: CostBreakdownMonth[];
  summary: Record<string, number>;
  category_order: string[];
}
export async function getCostBreakdown(
  vehicleId: string,
  months = 12,
): Promise<CostBreakdown> {
  const r = await apiQuery.get<CostBreakdown>("/analytics/cost-breakdown", {
    params: { vehicle_id: vehicleId, months },
  });
  return r.data;
}

export interface CostOfOwnership {
  purchase_price: number | null;
  purchase_date: string | null;
  fuel_total: number;
  maintenance_total: number;
  total: number;
  lifetime_mi: number | null;
  cost_per_mi: number | null;
  /** Lifetime priced-fillup volume in the vehicle's fuel unit (newer
   *  backends). Lifetime $/volume = fuel_total / this. */
  fuel_volume_total?: number | null;
}
export async function getCostOfOwnership(vehicleId: string): Promise<CostOfOwnership> {
  const r = await apiQuery.get<CostOfOwnership>("/analytics/cost-of-ownership", {
    params: { vehicle_id: vehicleId },
  });
  return r.data;
}

export interface MpgBySpeedClassRow {
  class: string;
  trip_count: number;
  avg_mpg: number | null;
}
export async function getMpgBySpeedClass(
  vehicleId: string,
): Promise<{ classes: MpgBySpeedClassRow[] }> {
  const r = await apiQuery.get<{ classes: MpgBySpeedClassRow[] }>(
    "/analytics/mpg-by-speed-class",
    { params: { vehicle_id: vehicleId } },
  );
  return r.data;
}

export interface FuelGradeRow {
  grade: number;
  fillup_count: number;
  avg_mpg: number | null;
  avg_price_per_unit: number | null;
  total_volume: number;
  total_cost: number;
  first_fillup: string;
  last_fillup: string;
}
export async function getFuelGradeBreakdown(
  vehicleId: string,
): Promise<{ grades: FuelGradeRow[] }> {
  const r = await apiQuery.get<{ grades: FuelGradeRow[] }>("/analytics/fuel-grade", {
    params: { vehicle_id: vehicleId },
  });
  return r.data;
}

/**
 * Fuelio's `fuel_type` numeric codes — best-effort label table.
 * 0 is what Fuelio writes when no type was picked.
 * Codes vary by region/version of the Fuelio export. Any code not
 * in this table is shown as "Grade <N>". 100 is the most common
 * default in modern exports.
 */
export const FUEL_GRADE_LABELS: Record<number, string> = {
  0: "Not set",
  1: "Regular (87)",
  2: "Mid-grade (89)",
  3: "Premium (91)",
  4: "Premium (93)",
  5: "E85",
  6: "LPG",
  7: "CNG",
  100: "Regular",
  101: "Mid-grade",
  102: "Premium",
};

export interface AnomalyItem {
  type: string;
  severity: "warn" | "danger";
  headline: string;
  detail: string;
  deep_link: string;
  fingerprint: string;
}
export interface AnomaliesResponse { anomalies: AnomalyItem[] }
export async function getAnomalies(vehicleId: string): Promise<AnomaliesResponse> {
  const r = await apiQuery.get<AnomaliesResponse>("/analytics/anomalies", {
    params: { vehicle_id: vehicleId },
  });
  return r.data;
}

export interface OdometerHistoryPoint { time: string; odo_km: number }
export interface OdometerHistorySummary {
  window: string;
  n_points: number;
  delta_km?: number;
  delta_mi?: number;
  miles_per_day?: number;
  current_km?: number;
  current_mi?: number;
}
export interface OdometerHistory {
  points: OdometerHistoryPoint[];
  summary: OdometerHistorySummary;
}
export async function getOdometerHistory(
  vehicleId: string,
  window: "year" | "3y" | "all" = "all",
): Promise<OdometerHistory> {
  const r = await apiQuery.get<OdometerHistory>("/analytics/odometer", {
    params: { vehicle_id: vehicleId, window },
  });
  return r.data;
}

export interface TripBaseline {
  bucket_label: string;
  sample_size: number;
  sufficient: boolean;
  avg_distance_km: number | null;
  avg_duration_s: number | null;
  avg_speed_kph: number | null;
  avg_max_speed_kph: number | null;
  avg_mpg: number | null;
}

export async function getTripBaseline(
  vehicleId: string,
  distanceKm: number,
): Promise<TripBaseline> {
  const r = await apiQuery.get<TripBaseline>("/analytics/trip-baseline", {
    params: { vehicle_id: vehicleId, distance_km: distanceKm },
  });
  return r.data;
}

/** GET /analytics/insights — plain-language correlation cards (backend
 *  pitstop/insights.py). Each card picks its own data window server-side.
 *  `tz` buckets "by day / by weekday" findings in the user's own zone;
 *  `refresh` skips the server's 2-minute cache. */
export interface InsightsParams {
  vehicle_id: string;
  tz: string;
  refresh?: boolean;
}
export async function getInsights(p: InsightsParams): Promise<InsightsResponse> {
  const r = await apiQuery.get<InsightsResponse>("/analytics/insights", {
    params: { ...p, refresh: p.refresh ? true : undefined },
    // A cold build walks a year of samples; give it room past the 30 s default.
    timeout: 60_000,
  });
  return r.data;
}

// ─── maintenance ──────────────────────────────────────────────────────

// The backend sends `category`, `miles_over`/`days_over` (overdue) and
// `miles_until`/`days_until` (upcoming) with no `status`; the view reads a
// signed `miles_remaining`/`days_remaining`, `category_name` and `status`.
// Map here so the "N mi left / over" badges and overdue styling render.
type RawReminder = Omit<Reminder, "status" | "category_name" | "miles_remaining" | "days_remaining"> & {
  category?: string | null;
  miles_over?: number | null;
  days_over?: number | null;
  miles_until?: number | null;
  days_until?: number | null;
};
function normalizeReminder(r: RawReminder, status: Reminder["status"]): Reminder {
  const neg = (v: number | null | undefined) => (v == null ? null : -v);
  return {
    ...r,
    status,
    category_name: r.category ?? null,
    miles_remaining: status === "overdue" ? neg(r.miles_over) : (r.miles_until ?? null),
    days_remaining: status === "overdue" ? neg(r.days_over) : (r.days_until ?? null),
  };
}

export async function listReminders(vehicleId?: string): Promise<ReminderGroup> {
  const r = await apiQuery.get<{ overdue: RawReminder[]; upcoming: RawReminder[] }>(
    "/maintenance/reminders",
    { params: vehicleId ? { vehicle_id: vehicleId } : {} },
  );
  return {
    overdue: (r.data.overdue ?? []).map((x) => normalizeReminder(x, "overdue")),
    upcoming: (r.data.upcoming ?? []).map((x) => normalizeReminder(x, "upcoming")),
  };
}
export async function markReminderDone(expenseId: string): Promise<void> {
  await apiIngest.post(`/maintenance/reminders/${expenseId}/done`);
}

// ─── logs ─────────────────────────────────────────────────────────────

export async function listRecentLogs(p: LogRecentParams = {}): Promise<LogEntry[]> {
  const r = await apiQuery.get<LogEntry[]>("/logs/recent", { params: p });
  return r.data;
}

export async function ingestLogs(entries: LogIngestEntry[]): Promise<void> {
  await apiIngest.post("/logs", { entries });
}

export async function deleteLogsOlderThan(days: number): Promise<void> {
  await apiIngest.delete("/logs/older-than", { params: { days } });
}

// ─── admin: storage stats + retention purges ──────────────────────────

export interface StorageTableStats {
  table: string;
  rows: number | null;
  size_bytes: number;
  is_hypertable: boolean;
}
export interface StorageStats {
  total_size_bytes: number;
  tables: StorageTableStats[];
  oldest_reading_at: string | null;
}
export interface PurgePreview {
  preview: boolean;
  older_than_days: number;
  cutoff_iso: string;
  rows_to_delete?: number;
  rows_deleted?: number;
}

export async function getStorageStats(): Promise<StorageStats> {
  const r = await apiQuery.get<StorageStats>("/admin/storage");
  return r.data;
}

export async function purgeReadings(
  olderThanDays: number,
  confirm: boolean,
): Promise<PurgePreview> {
  const r = await apiIngest.post<PurgePreview>(
    `/admin/purge/readings?older_than_days=${olderThanDays}&confirm=${confirm}`,
  );
  return r.data;
}

export async function purgeLogs(
  olderThanDays: number,
  confirm: boolean,
): Promise<PurgePreview> {
  const r = await apiIngest.post<PurgePreview>(
    `/admin/purge/logs?older_than_days=${olderThanDays}&confirm=${confirm}`,
  );
  return r.data;
}

// ── admin: device → vehicle mapping ───────────────────────────────────

export interface DeviceMapping {
  device_id: string;
  kind?: string;
  label?: string | null;
  vehicle_id?: string | null;
  vehicle_name?: string | null;
  vehicle_slug?: string | null;
  first_seen_at?: string | null;
  last_seen_at?: string | null;
  warn_count?: number;
  mapped: boolean;
}

export async function listDevices(): Promise<DeviceMapping[]> {
  const r = await apiQuery.get<DeviceMapping[]>("/admin/devices");
  return r.data;
}

export async function mapDevice(
  deviceId: string,
  vehicleId: string,
  kind = "wican",
  label: string | null = null,
): Promise<DeviceMapping> {
  const r = await apiIngest.post<DeviceMapping>(
    `/admin/devices/${encodeURIComponent(deviceId)}/map`,
    { vehicle_id: vehicleId, kind, label },
  );
  return r.data;
}

export async function unmapDevice(deviceId: string): Promise<void> {
  await apiIngest.delete(
    `/admin/devices/${encodeURIComponent(deviceId)}/map`,
  );
}

// ─── imports ──────────────────────────────────────────────────────────

export async function importFuelio(
  files: File[],
  dryRun: boolean,
  attachVehicleSlug: string | null = null,
): Promise<FuelioImportPreview> {
  const fd = new FormData();
  for (const f of files) fd.append("files", f, f.name);
  const params = new URLSearchParams({ dry_run: dryRun ? "true" : "false" });
  if (attachVehicleSlug) params.set("attach_vehicle_slug", attachVehicleSlug);
  const r = await apiIngest.post<FuelioImportPreview>(
    `/import/fuelio?${params.toString()}`,
    fd,
    { headers: { "Content-Type": "multipart/form-data" } },
  );
  return r.data;
}
