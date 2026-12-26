package com.pitstop.http

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

// ============================================================================
// Write path — INGEST_TOKEN auth (PitstopAuthInterceptor switches by method).
// ============================================================================

@Serializable
data class FillupRequest(
    @SerialName("vehicle_slug") val vehicleSlug: String,
    @SerialName("ts") val timestampIso: String,
    @SerialName("gallons") val gallons: Double,
    @SerialName("total_price") val totalPrice: Double,
    @SerialName("odometer_mi") val odometerMi: Double? = null,
    @SerialName("partial") val partial: Boolean = false,
    @SerialName("is_missed") val isMissed: Boolean = false,
    @SerialName("fuel_type") val fuelType: Int? = null,
    @SerialName("lat") val lat: Double? = null,
    @SerialName("lon") val lon: Double? = null,
    @SerialName("station_name") val stationName: String? = null,
    @SerialName("notes") val notes: String? = null,
)

@Serializable
data class FillupResponse(
    @SerialName("id") val id: String,
)

@Serializable
data class LogEntryDto(
    @SerialName("ts") val ts: String? = null,
    @SerialName("source") val source: String = "phone",
    @SerialName("level") val level: String,
    @SerialName("message") val message: String,
    @SerialName("vehicle_id") val vehicleId: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("context") val context: JsonElement? = null,
)

@Serializable
data class LogBatchRequest(
    @SerialName("entries") val entries: List<LogEntryDto>,
)

@Serializable
data class LogBatchResponse(
    @SerialName("accepted") val accepted: Int,
)

// ============================================================================
// Read path — QUERY_TOKEN auth. Mirrors the web frontend's API client so the
// phone Home tab can render the same hero metrics + sparkline the web Overview
// shows. Only the fields actually consumed by the phone today are declared;
// adding more is a one-line append (kotlinx-serialization with
// ignoreUnknownKeys = true tolerates the rest of the payload).
// ============================================================================

/** GET /auth/config. Defaults to "required" so a field a future server
 *  drops can never silently look like auth-off. */
@Serializable
data class AuthConfigDto(
    @SerialName("query_required") val queryRequired: Boolean = true,
    @SerialName("ingest_required") val ingestRequired: Boolean = true,
)

@Serializable
data class VehicleDto(
    @SerialName("id") val id: String,
    @SerialName("slug") val slug: String,
    @SerialName("name") val name: String,
    @SerialName("year") val year: Int? = null,
    @SerialName("make") val make: String? = null,
    @SerialName("model") val model: String? = null,
    @SerialName("active") val active: Boolean? = null,
    @SerialName("tank1_capacity") val tank1Capacity: Double? = null,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("last_metric") val lastMetric: String? = null,
    /** Per-metric latest reading from vehicle_state.latest JSONB.
     *  Keyed by canonical metric name (e.g. "fuel_level", "coolant_temp").
     *  Empty map when the vehicle has never reported. */
    @SerialName("latest") val latest: Map<String, LatestReadingDto> = emptyMap(),
    /** Hybrid fuel-level estimator state (backend migration 0017,
     *  ADR-019 follow-up). When non-null, prefer over the raw
     *  latest.fuel_level sensor reading for the hero card — it's a
     *  persisted estimate mutated by fillups + trips + sensor-snap,
     *  stable between events. Null until first fillup or first snap. */
    @SerialName("tank_capacity_l") val tankCapacityL: Double? = null,
    @SerialName("fuel_level_estimate_l") val fuelLevelEstimateL: Double? = null,
    @SerialName("fuel_level_estimate_updated_at") val fuelLevelEstimateUpdatedAt: String? = null,
    // Instrument-cluster litres (Mode 22 7029) and the server-picked "fuel in
    // tank" every client shows (ADR-025 amendment). The phone never re-derives
    // the cluster-vs-estimate rule: it renders fuel_display_l / fuel_full_l
    // with the source as the caption. All absent on an older server.
    @SerialName("fuel_cluster_l") val fuelClusterL: Double? = null,
    @SerialName("fuel_cluster_at") val fuelClusterAt: String? = null,
    @SerialName("fuel_display_l") val fuelDisplayL: Double? = null,
    /** Litres at which the car's own gauge reads full: the 100 % mark. */
    @SerialName("fuel_full_l") val fuelFullL: Double? = null,
    /** "cluster" | "estimate" | null */
    @SerialName("fuel_display_source") val fuelDisplaySource: String? = null,
    @SerialName("fuel_display_at") val fuelDisplayAt: String? = null,
    /** Measured (PCM − dash) odometer difference in KILOMETRES, backend
     *  migration 0020. The OBD `odometer` PID and `latest_odo_km` come
     *  from the PCM; fillup odometers are typed off the instrument
     *  cluster, and on this Pilot the PCM runs ~51 km (~32 mi) AHEAD.
     *  Positive means the PCM reads high, so clients SUBTRACT it to land
     *  on a dash-equivalent number. Presentation only — nothing rewrites
     *  stored readings. Null = "not calibrated", which is deliberately
     *  distinct from a measured 0.0.
     *
     *  Defaulted (like every optional field here) because
     *  kotlinx-serialization is strict: without it, any backend older
     *  than migration 0020 would blow up deserialisation of the whole
     *  vehicle list. */
    @SerialName("odometer_offset_km") val odometerOffsetKm: Double? = null,
    // Door-placard (cold) tire pressures per axle, kPa; null = not set —
    // every placard baseline / verdict is hidden then.
    @SerialName("tire_placard_front_kpa") val tirePlacardFrontKpa: Double? = null,
    @SerialName("tire_placard_rear_kpa") val tirePlacardRearKpa: Double? = null,
    /** Tachometer redline (backend migration 0023). Null = not set; the
     *  Live RPM gauge then draws no redline band. */
    @SerialName("redline_rpm") val redlineRpm: Int? = null,
    /** Fuelio storage units: dist 0=km 1=mi; fuel 0=L 1=US gal 2=UK gal.
     *  Needed to PATCH a fillup in the units it is stored in. */
    @SerialName("dist_unit") val distUnit: Int? = null,
    @SerialName("fuel_unit") val fuelUnit: Int? = null,
    /** PCM odometer in km (float on the wire). The web's maintenance
     *  presets start their interval here, so the phone does too. */
    @SerialName("latest_odo_km") val latestOdoKm: Double? = null,
)

@Serializable
data class LatestReadingDto(
    @SerialName("time") val time: String,
    @SerialName("source") val source: String,
    @SerialName("value_num") val valueNum: Double? = null,
    @SerialName("value_text") val valueText: String? = null,
)

@Serializable
data class FillupDto(
    @SerialName("id") val id: String,
    @SerialName("vehicle_id") val vehicleId: String,
    @SerialName("fillup_date") val fillupDate: String,
    @SerialName("odo") val odo: Double,
    @SerialName("fuel_volume") val fuelVolume: Double? = null,
    @SerialName("is_full") val isFull: Boolean = true,
    @SerialName("is_missed") val isMissed: Boolean = false,
    @SerialName("price_total") val priceTotal: Double? = null,
    @SerialName("price_per_unit") val pricePerUnit: Double? = null,
    @SerialName("mpg") val mpg: Double? = null,
    @SerialName("mpg_reported") val mpgReported: Double? = null,
    @SerialName("city") val city: String? = null,
    @SerialName("lat") val lat: Double? = null,
    @SerialName("lon") val lon: Double? = null,
    // Backend serves station_id as an integer from the Fuelio import
    // (e.g. 63692). Typing this as String? caused a kotlinx-serialization
    // type-mismatch that broke /fillups deserialisation entirely — Home
    // hero + History list both went blank in v0.1.113.
    @SerialName("station_id") val stationId: Long? = null,
    @SerialName("fuel_type") val fuelType: Int? = null,
    @SerialName("notes") val notes: String? = null,
    @SerialName("weather_temp_c") val weatherTempC: Double? = null,
    @SerialName("weather_code") val weatherCode: Int? = null,
)


@Serializable
data class MpgPointDto(
    @SerialName("period") val period: String,
    @SerialName("mpg") val mpg: Double? = null,
    @SerialName("miles") val miles: Double? = null,
    @SerialName("volume") val volume: Double? = null,
    // Backend includes a fillup_count integer on every point. The hero's
    // lifetime-MPG card weight-averages by this so months with one fill
    // don't drag the lifetime number around. Nullable for safety against
    // older backend builds.
    @SerialName("fillup_count") val fillupCount: Int? = null,
)

@Serializable
data class MetricLatestDto(
    @SerialName("metric") val metric: String = "",
    /**
     * Numeric value, or null. The backend sends `value_num` when there is
     * one and otherwise the TEXT value — e.g. a stray `{"metric":"tire",
     * "value":"fr"}` row on 2026-10-22. A plain `Double?` made the whole
     * /readings/latest list fail to decode, which blanked the tire widget,
     * Home's Tires card and Live's parked tiles. Text values decode to null.
     */
    @Serializable(with = LenientDoubleSerializer::class)
    @SerialName("value") val value: Double? = null,
    @SerialName("time") val time: String = "",
    @SerialName("source") val source: String? = null,
)

@Serializable
data class ReadingBucketDto(
    @SerialName("bucket") val bucket: String = "",
    @SerialName("avg") val avg: Double? = null,
    @SerialName("min") val min: Double? = null,
    @SerialName("max") val max: Double? = null,
    @SerialName("count") val count: Int = 0,
)

/** One EIA week: `week_of` is the week's date (YYYY-MM-DD), `price` $/gal. */
@Serializable
data class EiaWeekDto(
    @SerialName("week_of") val weekOf: String = "",
    @SerialName("price") val price: Double? = null,
)

@Serializable
data class EiaWeeklyResponse(
    @SerialName("region") val region: String = "us",
    @SerialName("points") val points: List<EiaWeekDto> = emptyList(),
)

@Serializable
data class MpgTrendResponse(
    @SerialName("points") val points: List<MpgPointDto>,
)

// ── Cost-per-mile (monthly) ───────────────────────────────────────────
// Sample payload from /analytics/cost-per-mi:
//   { "points": [ { "period": "2026-04",
//                   "cost_per_mi": 0.2119,
//                   "miles": 759.0,
//                   "total_cost": 160.82 }, ... ] }
// `cost_per_mi` is null for any period where miles == 0 (the backend
// won't divide by zero); the phone lifetime calc must still pick up
// total_cost from those months. Note `total_cost` and `miles` come back
// as Double from the backend even when whole-mile — declared as Double
// to avoid the kotlinx-serialization type-mismatch trap.
@Serializable
data class CostPerMilePointDto(
    @SerialName("period") val period: String,
    @SerialName("cost_per_mi") val costPerMi: Double? = null,
    @SerialName("miles") val miles: Double = 0.0,
    @SerialName("total_cost") val totalCost: Double = 0.0,
)

@Serializable
data class CostPerMileResponse(
    @SerialName("points") val points: List<CostPerMilePointDto>,
)

// ── Monthly spend ─────────────────────────────────────────────────────
// Sample payload from /analytics/monthly-spend:
//   { "months": [ { "month": "2026-04",
//                   "fuel": 160.82,
//                   "service": 0.0,
//                   "total": 160.82 }, ... ] }
// Note the wrapper key is `months` (not `points`) and each row uses
// `month` (not `period`) — diverges from every other analytics endpoint.
@Serializable
data class MonthlySpendPointDto(
    @SerialName("month") val month: String,
    @SerialName("fuel") val fuel: Double = 0.0,
    @SerialName("service") val service: Double = 0.0,
    @SerialName("total") val total: Double = 0.0,
)

@Serializable
data class MonthlySpendResponse(
    @SerialName("months") val months: List<MonthlySpendPointDto>,
)

interface PitstopApi {
    // Path conventions, given the deployed Caddy in front of the backend:
    //   /api/*   — Caddy strips /api/, forwards to backend root mount
    //              points (vehicles, fillups, analytics, ...). Same shape
    //              as the web frontend's API client.
    //   /phone/* — Caddy forwards verbatim. Backend's api_phone.py owns
    //              that prefix for the slug-based write aliases the phone
    //              needs (POST /phone/fillups with vehicle_slug instead
    //              of UUID).
    //   /ws/*    — backend's WebSocket endpoint.
    // The auth interceptor switches token by HTTP method (GET → query
    // token, POST → ingest token).

    // ── Write path: phone-shaped, vehicle_slug-based ───────────────
    @POST("phone/fillups")
    suspend fun postFillup(@Body body: FillupRequest): FillupResponse

    @POST("api/logs")
    suspend fun postLogs(@Body body: LogBatchRequest): LogBatchResponse

    /**
     * Atomic per-drive batch upload (Task #117). The phone seals a
     * drive on the engine-off + presence-gone gate and POSTs the
     * whole thing — PIDs, GPS, engine events, IMU — in one request.
     * The server keys idempotency on `client_drive_uuid`.
     */
    @POST("api/ingest/drive")
    suspend fun postDrive(
        @Body body: com.pitstop.drive.DriveUploadDto,
    ): com.pitstop.drive.DriveUploadResponseDto

    // ── Read path: shared with the web frontend, /api/ stripped by Caddy ─
    //
    // A note on `cacheControl` (present on the endpoints the History and
    // Home pull-to-refresh gestures hit): CacheRewriteInterceptor stamps
    // every 2xx GET with `max-age=60`, so a second fetch inside a minute
    // is served straight from the OkHttp disk cache without a network
    // round-trip. That is right for tab switches and wrong for an
    // explicit refresh — pulling down right after a drive upload would
    // replay the pre-upload list and look like the refresh did nothing.
    // Passing "no-cache" forces the request onto the network. Null (the
    // default) leaves normal caching in place.

    /** Which token scopes the server enforces. Unauthenticated; a homelab
     *  deploy with blank QUERY_TOKEN / INGEST_TOKEN reports both false and
     *  then the phone must not ask for a token (web parity, v0.1.250). */
    @GET("api/auth/config")
    suspend fun getAuthConfig(
        @Header("Cache-Control") cacheControl: String? = "no-cache",
    ): AuthConfigDto

    @GET("api/vehicles")
    suspend fun getVehicles(
        @Header("Cache-Control") cacheControl: String? = null,
    ): List<VehicleDto>

    /** Where the wheels and hood are in the vehicle's photo; 404 = no photo. */
    @GET("api/vehicles/{id}/photo/layout")
    suspend fun getCarPhotoLayout(
        @retrofit2.http.Path("id") vehicleId: String,
        @Header("Cache-Control") cacheControl: String? = null,
    ): CarPhotoLayoutDto

    @GET("api/vehicles/{id}/photo")
    suspend fun getCarPhoto(
        @retrofit2.http.Path("id") vehicleId: String,
        @Header("Cache-Control") cacheControl: String? = null,
    ): okhttp3.ResponseBody

    /**
     * Returns a bare list (not wrapped). Backend returns
     * `[{...}, {...}]` ordered by fillup_date DESC.
     */
    @GET("api/fillups")
    suspend fun getFillups(
        @Query("vehicle_id") vehicleId: String,
        @Query("limit") limit: Int = 30,
        @Header("Cache-Control") cacheControl: String? = null,
        /** ISO datetime lower bound on fillup_date; null = no bound. */
        @Query("from") from: String? = null,
    ): List<FillupDto>

    /**
     * EIA weekly retail gasoline average for [region] ("us"), newest first.
     * Backs the Fuel tab's "What you paid vs the market" card.
     */
    /** The newest stored value of every metric for the vehicle. */
    @GET("api/readings/latest")
    suspend fun getReadingsLatest(
        @Query("vehicle_id") vehicleId: String,
        @Header("Cache-Control") cacheControl: String? = null,
    ): List<MetricLatestDto>

    /** Bucketed avg/min/max of one metric, oldest first. */
    @GET("api/readings/aggregate")
    suspend fun getReadingsAggregate(
        @Query("vehicle_id") vehicleId: String,
        @Query("metric") metric: String,
        @Query("bucket") bucket: String = "day",
        @Query("from") from: String? = null,
        @Header("Cache-Control") cacheControl: String? = null,
    ): List<ReadingBucketDto>

    @GET("api/analytics/eia-weekly")
    suspend fun getEiaWeekly(
        @Query("region") region: String = "us",
        @Query("weeks") weeks: Int = 52,
        @Header("Cache-Control") cacheControl: String? = null,
    ): EiaWeeklyResponse

    /**
     * Insights (Home + Car). Each card picks its own data window server-side.
     * [tz] is the phone's IANA zone (the server files fill-ups by weekday
     * with it). The server caches a build for 10
     * minutes; [refresh] = true rebuilds, and goes with `cacheControl =
     * "no-cache"` so OkHttp's 60 s cache doesn't replay the old body.
     */
    @GET("api/analytics/insights")
    suspend fun getInsights(
        @Query("vehicle_id") vehicleId: String,
        @Query("tz") tz: String,
        @Query("refresh") refresh: Boolean? = null,
        @Header("Cache-Control") cacheControl: String? = null,
    ): InsightsResponseDto

    /**
     * TPMS history for the Tire detail screen: every UTC day in the last
     * [days] (7..365) per corner, cold readings, slow-leak trend, warm-up
     * and placard verdict. Same body the web's Analytics → Tires reads.
     */
    @GET("api/analytics/tires")
    suspend fun getTireAnalytics(
        @Query("vehicle_id") vehicleId: String,
        @Query("days") days: Int,
        @Header("Cache-Control") cacheControl: String? = null,
    ): TireAnalyticsDto

    @GET("api/analytics/mpg")
    suspend fun getMpgTrend(
        @Query("vehicle_id") vehicleId: String,
        @Query("window") window: String = "year",
    ): MpgTrendResponse

    /**
     * Monthly $/mi for the vehicle (all history). Backend returns
     * `cost_per_mi=null` for months with miles=0 — see DTO note. The
     * lifetime calc on the phone does the sum-cost / sum-miles itself.
     */
    @GET("api/analytics/cost-per-mi")
    suspend fun getCostPerMile(
        @Query("vehicle_id") vehicleId: String,
        @Header("Cache-Control") cacheControl: String? = null,
    ): CostPerMileResponse

    /**
     * Monthly fuel + service spend (all history). The home card shows
     * the last 12 months of `fuel` only — service is rolled into a
     * separate maintenance card elsewhere.
     */
    @GET("api/analytics/monthly-spend")
    suspend fun getMonthlySpend(
        @Query("vehicle_id") vehicleId: String,
        @Header("Cache-Control") cacheControl: String? = null,
    ): MonthlySpendResponse

    /**
     * [sort] / [source] / [towing] are server-side list controls shared with
     * the web Trips view (sort: recent|distance|duration|top_speed|max_rpm|
     * fuel; source: phone_batch|manual_merge|other; towing=true → towing
     * trips only). Null omits the param, so an older backend that predates
     * them just returns its default recent-first page — the client-side
     * group/sort in HistoryViewModel then still gives the right order.
     */
    @GET("api/trips")
    suspend fun getTrips(
        @Query("vehicle_id") vehicleId: String,
        @Query("limit") limit: Int = 5,
        @Header("Cache-Control") cacheControl: String? = null,
        @Query("sort") sort: String? = null,
        @Query("source") source: String? = null,
        @Query("towing") towing: Boolean? = null,
        /** ISO-8601 lower bound on started_at (the range basis wants 30 days). */
        @Query("from") from: String? = null,
    ): List<TripDto>

    @GET("api/dtcs")
    suspend fun getDtcs(
        @Query("vehicle_id") vehicleId: String,
        @Query("active_only") activeOnly: Boolean = true,
        @Header("Cache-Control") cacheControl: String? = null,
    ): List<DtcDto>

    // ── Detail endpoints (Task #122) — the History tab drills into ─────
    // these via TripDetailScreen / FillupDetailScreen / DTCDetailScreen.
    // All three return the same payloads the web frontend already
    // consumes; the phone declares only the fields it renders today and
    // relies on Json { ignoreUnknownKeys = true } for the rest.

    @GET("api/trips/{id}")
    suspend fun getTripDetail(@Path("id") id: String): TripDetailDto

    /**
     * Manually merge two or more trips into one (MERGE-N). The earliest
     * leg (by `started_at`) absorbs the rest; the server returns the
     * kept trip with `source = "manual_merge"`. The other rows are
     * deleted server-side. `id` is just the path anchor — the server
     * picks the earliest leg as the survivor regardless of which id it
     * is.
     */
    /**
     * Partial trip update. The interceptor routes non-GET to the INGEST
     * token, matching the backend's auth policy, so no extra wiring.
     */
    @retrofit2.http.PATCH("api/trips/{id}")
    suspend fun updateTrip(
        @retrofit2.http.Path("id") id: String,
        @Body body: TripUpdateRequest,
    ): TripDetailDto

    /** Raw-object variant of [updateTrip] for edits that must send an
     *  explicit JSON null (clearing a category / notes): the app's Json
     *  has encodeDefaults=false, so a null data-class field is omitted. */
    @retrofit2.http.PATCH("api/trips/{id}")
    suspend fun patchTrip(
        @retrofit2.http.Path("id") id: String,
        @Body body: kotlinx.serialization.json.JsonObject,
    ): TripDetailDto

    @POST("api/trips/{id}/merge")
    suspend fun mergeTrips(
        @Path("id") id: String,
        @Body body: TripMergeRequest,
    ): TripDto

    /** Delete a trip permanently (server returns 204 on success, 404 if
     *  the trip is already gone). */
    @DELETE("api/trips/{id}")
    suspend fun deleteTrip(@Path("id") id: String)

    @GET("api/trips/{id}/route")
    suspend fun getTripRoute(@Path("id") id: String): TripRouteDto

    /**
     * Combined-trips polyline trace for the heatmap (MAP-2). Returns
     * ordered [lat, lon, speed_mps, epoch_seconds] tuples; server-side
     * stride downsampling caps at `max_points`.
     */
    @GET("api/analytics/route-trace")
    suspend fun getRouteTrace(
        @Query("vehicle_id") vehicleId: String,
        @Query("max_points") maxPoints: Int = 25_000,
    ): RouteTraceDto

    @GET("api/fillups/{id}")
    suspend fun getFillupDetail(@Path("id") id: String): FillupDto

    /** Partial fillup edit — same endpoint the web FillupModal uses. Every
     *  field is omitted when null (see [FillupUpdateRequest]). */
    @retrofit2.http.PATCH("api/fillups/{id}")
    suspend fun updateFillup(
        @Path("id") id: String,
        @Body body: FillupUpdateRequest,
    ): FillupDto

    /** Delete a fillup (web FuelView parity). 204 on success. */
    @DELETE("api/fillups/{id}")
    suspend fun deleteFillup(@Path("id") id: String)

    /**
     * "This trip vs your usual" — averages over trips in the same distance
     * bucket. `sufficient` is false (and the averages null) under five
     * samples; the phone hides the card then, like the web does.
     */
    @GET("api/analytics/trip-baseline")
    suspend fun getTripBaseline(
        @Query("vehicle_id") vehicleId: String,
        @Query("distance_km") distanceKm: Double,
    ): TripBaselineDto

    /**
     * DTC timeline groups all events by code over `days` for the given
     * vehicle. DTCDetailScreen filters client-side to the requested
     * code — there's no per-code endpoint and the response is small
     * (one row per distinct code, typically <10 for a real vehicle).
     */
    @GET("api/dtcs/timeline")
    suspend fun getDtcTimeline(
        @Query("vehicle_id") vehicleId: String,
        @Query("days") days: Int = 365,
    ): DtcTimelineResponse

    // ── Maintenance (Car → Service; web MaintenanceView parity) ──────

    /** Overdue + "upcoming" (within 500 mi / 30 days) reminders. Anything
     *  further out is omitted — see [com.pitstop.domain.Maintenance.scheduled]. */
    @GET("api/maintenance/reminders")
    suspend fun getReminders(
        @Query("vehicle_id") vehicleId: String,
        @Header("Cache-Control") cacheControl: String? = null,
    ): RemindersResponse

    /** Close a reminder: logs a $0 service today and advances the repeat. Ingest token. */
    @POST("api/maintenance/reminders/{expenseId}/done")
    suspend fun markReminderDone(@Path("expenseId") expenseId: String): kotlinx.serialization.json.JsonObject

    @GET("api/expenses")
    suspend fun getExpenses(
        @Query("vehicle_id") vehicleId: String,
        @Header("Cache-Control") cacheControl: String? = null,
    ): List<ExpenseDto>

    /** Ingest token. Used for the one-tap reminder presets. */
    @POST("api/expenses")
    suspend fun createExpense(@Body body: ExpenseCreateRequest): ExpenseDto

    @GET("api/expense-categories")
    suspend fun getExpenseCategories(): List<ExpenseCategoryDto>

    /** Per-station price history from the user's own fillups. */
    @GET("api/analytics/station-prices")
    suspend fun getStationPrices(
        @Query("vehicle_id") vehicleId: String,
        @Query("limit_per_station") limitPerStation: Int = 1,
    ): List<StationPriceDto>

    // ── Live nearby fuel prices (ADR-026) ────────────────────────────

    /**
     * Google Places prices around [lat]/[lon], joined to the user's own
     * fillups. Always a 200 — the outcome is in `status`. Null lat/lon are
     * omitted, and the server then searches around the car's last GPS point
     * or Settings → home (reported in `origin.source`). Pass
     * `cacheControl = "no-cache"` for an explicit refresh.
     */
    @GET("api/fuel-prices/nearby")
    suspend fun getNearbyFuelPrices(
        @Query("vehicle_id") vehicleId: String? = null,
        @Query("lat") lat: Double? = null,
        @Query("lon") lon: Double? = null,
        @Query("grade") grade: String = "REGULAR_UNLEADED",
        @Header("Cache-Control") cacheControl: String? = null,
    ): NearbyPricesDto

    /** Server-side settings — the phone reads only the Places key state. */
    @GET("api/settings")
    suspend fun getServerSettings(
        @Header("Cache-Control") cacheControl: String? = null,
    ): ServerSettingsDto

    /**
     * Raw-object PATCH (ingest token): the Places key clear must send an
     * explicit JSON null, which a data class under encodeDefaults=false
     * would omit. Build bodies with [com.pitstop.domain.PlacesKeyPatch].
     */
    @retrofit2.http.PATCH("api/settings")
    suspend fun patchServerSettings(
        @Body body: kotlinx.serialization.json.JsonObject,
    ): ServerSettingsDto
}

// ── Nearby fuel prices DTOs ─────────────────────────────────────────
// Shape captured from the live backend (2026-09-27). `distance_m`,
// `radius_m` and the usage counters are ints; `price` is a float or null
// (null = the station doesn't report this grade — show "—", never 0);
// `origin` is null for no_location / no_key-without-location; `fetched_at`
// is null unless status == ok. `stations` arrives sorted (priced
// cheapest-first, then unpriced nearest-first) — keep that order.

@Serializable
data class NearbyPricesDto(
    val status: String,
    val detail: String? = null,
    val grade: String? = null,
    @SerialName("radius_m") val radiusM: Int = 5_000,
    val origin: PriceOriginDto? = null,
    @SerialName("fetched_at") val fetchedAt: String? = null,
    val cached: Boolean = false,
    val usage: PlacesUsageDto? = null,
    val stations: List<NearbyStationDto> = emptyList(),
)

@Serializable
data class PriceOriginDto(
    val lat: Double,
    val lon: Double,
    /** device | vehicle | home */
    val source: String,
    /** When the car reported that fix (source == vehicle); else null. */
    @SerialName("as_of") val asOf: String? = null,
)

@Serializable
data class PlacesUsageDto(
    @SerialName("month_calls") val monthCalls: Int = 0,
    @SerialName("monthly_cap") val monthlyCap: Int = 0,
)

@Serializable
data class NearbyStationDto(
    @SerialName("place_id") val placeId: String,
    val name: String? = null,
    val address: String? = null,
    val lat: Double,
    val lon: Double,
    @SerialName("distance_m") val distanceM: Int,
    val price: Double? = null,
    val currency: String? = null,
    @SerialName("price_updated_at") val priceUpdatedAt: String? = null,
    @SerialName("other_prices") val otherPrices: List<OtherPriceDto> = emptyList(),
    @SerialName("my_last_price") val myLastPrice: Double? = null,
    @SerialName("my_last_date") val myLastDate: String? = null,
    @SerialName("my_fillup_count") val myFillupCount: Int = 0,
    @SerialName("maps_url") val mapsUrl: String? = null,
)

@Serializable
data class OtherPriceDto(
    val grade: String,
    val price: Double? = null,
    val currency: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/**
 * `GET /settings`. Only `places` is declared; the rest (ha, home,
 * retention, …) is web-only and skipped by ignoreUnknownKeys. `places` is
 * nullable so a backend predating ADR-026 still decodes — the Settings
 * section then says the server needs an update.
 */
@Serializable
data class ServerSettingsDto(
    val places: PlacesSettingsDto? = null,
)

@Serializable
data class PlacesSettingsDto(
    @SerialName("key_set") val keySet: Boolean = false,
    @SerialName("month_calls") val monthCalls: Int = 0,
    @SerialName("monthly_cap") val monthlyCap: Int = 0,
)

// ── Maintenance DTOs ────────────────────────────────────────────────
// Shapes verified against the live backend (2026-09-25):
//   reminders: {"overdue":[…], "upcoming":[…]} — overdue rows carry
//     miles_over / days_over, upcoming rows miles_until / days_until;
//     there is NO status field and NO vehicle_id.
//   expenses: cost is a Decimal serialised as a STRING ("241.50"), so it is
//     a JsonPrimitive here — typing it Double would, under coerceInputValues,
//     silently null every cost. remind_date is "YYYY-MM-DD"; odo / remind_odo
//     / repeat_* are floats (repeat_months too).

@kotlinx.serialization.Serializable
data class RemindersResponse(
    val overdue: List<ReminderDto> = emptyList(),
    val upcoming: List<ReminderDto> = emptyList(),
)

@kotlinx.serialization.Serializable
data class ReminderDto(
    @SerialName("expense_id") val expenseId: String,
    val title: String? = null,
    val category: String? = null,
    @SerialName("current_odo") val currentOdo: Double? = null,
    @SerialName("remind_odo") val remindOdo: Double? = null,
    @SerialName("remind_date") val remindDate: String? = null,
    @SerialName("miles_over") val milesOver: Double? = null,
    @SerialName("days_over") val daysOver: Int? = null,
    @SerialName("miles_until") val milesUntil: Double? = null,
    @SerialName("days_until") val daysUntil: Int? = null,
    val notes: String? = null,
)

@kotlinx.serialization.Serializable
data class ExpenseDto(
    val id: String,
    @SerialName("vehicle_id") val vehicleId: String,
    @SerialName("expense_date") val expenseDate: String,
    val odo: Double? = null,
    @SerialName("cost_type_id") val costTypeId: Int? = null,
    val title: String? = null,
    val notes: String? = null,
    val cost: kotlinx.serialization.json.JsonPrimitive? = null,
    @SerialName("is_income") val isIncome: Boolean = false,
    @SerialName("is_template") val isTemplate: Boolean = false,
    @SerialName("remind_odo") val remindOdo: Double? = null,
    @SerialName("remind_date") val remindDate: String? = null,
    @SerialName("repeat_odo") val repeatOdo: Double? = null,
    @SerialName("repeat_months") val repeatMonths: Double? = null,
) {
    val costValue: Double? get() = cost?.content?.toDoubleOrNull()
}

/**
 * POST /expenses. [cost] and [expenseDate] have no defaults on purpose: the
 * app's Json has encodeDefaults=false, and the backend requires both.
 */
@kotlinx.serialization.Serializable
data class ExpenseCreateRequest(
    @SerialName("vehicle_id") val vehicleId: String,
    val title: String,
    @SerialName("expense_date") val expenseDate: String,
    val cost: Double,
    val odo: Double? = null,
    val notes: String? = null,
    @SerialName("repeat_odo") val repeatOdo: Double? = null,
    @SerialName("repeat_months") val repeatMonths: Double? = null,
    @SerialName("remind_odo") val remindOdo: Double? = null,
    @SerialName("remind_date") val remindDate: String? = null,
)

@kotlinx.serialization.Serializable
data class ExpenseCategoryDto(
    val id: Int,
    val name: String,
)

/** One cluster of /analytics/station-prices. Prices are in the vehicle's
 *  fuel unit ($/gal for fuel_unit=1). */
@kotlinx.serialization.Serializable
data class StationPriceDto(
    @SerialName("cluster_id") val clusterId: String,
    val name: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    @SerialName("fillup_count") val fillupCount: Int = 0,
    @SerialName("latest_price") val latestPrice: Double? = null,
    @SerialName("latest_date") val latestDate: String? = null,
)

@kotlinx.serialization.Serializable
data class DtcDto(
    val id: String,
    @kotlinx.serialization.SerialName("vehicle_id") val vehicleId: String,
    val code: String,
    @kotlinx.serialization.SerialName("seen_at") val seenAt: String,
    @kotlinx.serialization.SerialName("cleared_at") val clearedAt: String? = null,
    val description: String? = null,
)

@kotlinx.serialization.Serializable
data class TripDto(
    val id: String,
    @kotlinx.serialization.SerialName("vehicle_id") val vehicleId: String,
    @kotlinx.serialization.SerialName("started_at") val startedAt: String,
    @kotlinx.serialization.SerialName("ended_at") val endedAt: String? = null,
    @kotlinx.serialization.SerialName("duration_s") val durationS: Int? = null,
    @kotlinx.serialization.SerialName("distance_km") val distanceKm: Double? = null,
    @kotlinx.serialization.SerialName("max_speed_kph") val maxSpeedKph: Double? = null,
    @kotlinx.serialization.SerialName("max_rpm") val maxRpm: Double? = null,
    @kotlinx.serialization.SerialName("fuel_used_l") val fuelUsedL: Double? = null,
    @kotlinx.serialization.SerialName("dtc_count") val dtcCount: Int = 0,
    val category: String? = null,
    @kotlinx.serialization.SerialName("gps_only") val gpsOnly: Boolean = false,
    /** Load condition, orthogonal to [category] — a towing trip is still a
     *  commute. Defaulted so older servers that don't send it decode. */
    @kotlinx.serialization.SerialName("is_towing") val isTowing: Boolean = false,
    /** Provenance — "phone_batch" (post-drive HTTP batch), "deriver"
     *  (server-derived from raw activity), or "manual_merge" (user
     *  combined two trips via MERGE-1). Surfaced in the History tab
     *  source-filter chips (TRIPS-1). */
    val source: String? = null,
    /** Seconds spent stopped with the engine on. */
    @kotlinx.serialization.SerialName("idle_s") val idleS: Int? = null,
    /** Open-Meteo weather at the trip's start: °C and WMO code. */
    @kotlinx.serialization.SerialName("weather_temp_c") val weatherTempC: Double? = null,
    @kotlinx.serialization.SerialName("weather_code") val weatherCode: Int? = null,
)

/**
 * PATCH body. Every field nullable and omitted when null: the backend builds
 * its SET clause from the fields actually present, so sending a whole trip
 * back would overwrite columns the user never touched.
 */
@kotlinx.serialization.Serializable
data class TripUpdateRequest(
    @kotlinx.serialization.SerialName("is_towing") val isTowing: Boolean? = null,
    val notes: String? = null,
    val category: String? = null,
)

@kotlinx.serialization.Serializable
data class TripMergeRequest(
    @kotlinx.serialization.SerialName("other_trip_ids") val otherTripIds: List<String>,
)

/** Response shape for /api/analytics/route-trace. Each point is the
 *  raw 4-tuple [lat, lon, speed_mps, epoch_seconds] so we can decode
 *  via the kotlinx.serialization JsonArray reader without making a
 *  per-point DTO per-allocation. */
@kotlinx.serialization.Serializable
data class RouteTraceDto(
    val total: Int,
    val stride: Int,
    val count: Int,
    val points: List<List<Double>>,
)

/**
 * Full trip payload returned by `/api/trips/{id}`. Mirrors the
 * `TripDetail` Pydantic schema the web frontend consumes plus the
 * derived bundles (`samples`, `dtcs`, `odo_*`,
 * weather, ...). Unknown keys are ignored at the Json layer.
 */
@kotlinx.serialization.Serializable
data class TripDetailDto(
    val id: String,
    @kotlinx.serialization.SerialName("vehicle_id") val vehicleId: String,
    @kotlinx.serialization.SerialName("started_at") val startedAt: String,
    @kotlinx.serialization.SerialName("ended_at") val endedAt: String? = null,
    @kotlinx.serialization.SerialName("duration_s") val durationS: Int? = null,
    @kotlinx.serialization.SerialName("distance_km") val distanceKm: Double? = null,
    @kotlinx.serialization.SerialName("max_rpm") val maxRpm: Double? = null,
    @kotlinx.serialization.SerialName("max_speed_kph") val maxSpeedKph: Double? = null,
    @kotlinx.serialization.SerialName("avg_speed_kph") val avgSpeedKph: Double? = null,
    @kotlinx.serialization.SerialName("avg_coolant_c") val avgCoolantC: Double? = null,
    @kotlinx.serialization.SerialName("fuel_used_l") val fuelUsedL: Double? = null,
    @kotlinx.serialization.SerialName("dtc_count") val dtcCount: Int = 0,
    @kotlinx.serialization.SerialName("is_towing") val isTowing: Boolean = false,
    @kotlinx.serialization.SerialName("gps_only") val gpsOnly: Boolean = false,
    @kotlinx.serialization.SerialName("idle_s") val idleS: Int? = null,
    val category: String? = null,
    val notes: String? = null,
    @kotlinx.serialization.SerialName("weather_temp_c") val weatherTempC: Double? = null,
    @kotlinx.serialization.SerialName("weather_humidity_pct") val weatherHumidityPct: Double? = null,
    @kotlinx.serialization.SerialName("weather_precip_mm") val weatherPrecipMm: Double? = null,
    @kotlinx.serialization.SerialName("weather_wind_kph") val weatherWindKph: Double? = null,
    @kotlinx.serialization.SerialName("weather_code") val weatherCode: Int? = null,
    val source: String? = null,
    val incomplete: Boolean? = null,
    @kotlinx.serialization.SerialName("odo_start_km") val odoStartKm: Double? = null,
    @kotlinx.serialization.SerialName("odo_end_km") val odoEndKm: Double? = null,
    @kotlinx.serialization.SerialName("fuel_level_start_pct") val fuelLevelStartPct: Double? = null,
    @kotlinx.serialization.SerialName("fuel_level_end_pct") val fuelLevelEndPct: Double? = null,
    val samples: List<TripSampleDto> = emptyList(),
    val dtcs: List<TripDtcDto> = emptyList(),
    // Braking (brake_pressure, bar). All null when the trip has no brake
    // sample — "not measured" must never read as "never braked".
    @kotlinx.serialization.SerialName("brake_events") val brakeEvents: Int? = null,
    @kotlinx.serialization.SerialName("hard_brake_events") val hardBrakeEvents: Int? = null,
    @kotlinx.serialization.SerialName("max_brake_bar") val maxBrakeBar: Double? = null,
    @kotlinx.serialization.SerialName("braking_s") val brakingS: Double? = null,
    /** Per-corner TPMS summary; null when the trip has no tire reading. */
    val tires: TripTiresDto? = null,
)

/** `tires` on GET /api/trips/{id} (backend `_tire_summary`). */
@kotlinx.serialization.Serializable
data class TripTiresDto(
    val corners: List<TripTireCornerDto> = emptyList(),
    /** Corners ("fl"...) >= low_delta_psi below the highest, at trip end. */
    @kotlinx.serialization.SerialName("low_corners") val lowCorners: List<String> = emptyList(),
    @kotlinx.serialization.SerialName("low_delta_psi") val lowDeltaPsi: Double? = null,
    @kotlinx.serialization.SerialName("placard_front_kpa") val placardFrontKpa: Double? = null,
    @kotlinx.serialization.SerialName("placard_rear_kpa") val placardRearKpa: Double? = null,
    @kotlinx.serialization.SerialName("under_inflated_fraction") val underInflatedFraction: Double? = null,
    @kotlinx.serialization.SerialName("below_spec_psi") val belowSpecPsi: Double? = null,
)

@kotlinx.serialization.Serializable
data class TripTireCornerDto(
    /** "fl" | "fr" | "rl" | "rr" */
    val corner: String,
    @kotlinx.serialization.SerialName("pressure_start_kpa") val pressureStartKpa: Double? = null,
    @kotlinx.serialization.SerialName("pressure_end_kpa") val pressureEndKpa: Double? = null,
    @kotlinx.serialization.SerialName("pressure_min_kpa") val pressureMinKpa: Double? = null,
    @kotlinx.serialization.SerialName("pressure_max_kpa") val pressureMaxKpa: Double? = null,
    @kotlinx.serialization.SerialName("temp_start_c") val tempStartC: Double? = null,
    @kotlinx.serialization.SerialName("temp_end_c") val tempEndC: Double? = null,
    // Server placard verdict, judged on the START (cold) pressure. Used as
    // given on the trip card — the phone does not re-judge it.
    @kotlinx.serialization.SerialName("placard_kpa") val placardKpa: Double? = null,
    /** psi UNDER placard, one decimal; negative = above. */
    @kotlinx.serialization.SerialName("below_placard_psi") val belowPlacardPsi: Double? = null,
    @kotlinx.serialization.SerialName("under_inflated") val underInflated: Boolean = false,
    @kotlinx.serialization.SerialName("below_spec") val belowSpec: Boolean = false,
)

@kotlinx.serialization.Serializable
data class TripSampleDto(
    val time: String,
    val metric: String,
    @kotlinx.serialization.SerialName("value_num") val valueNum: Double? = null,
)

@kotlinx.serialization.Serializable
data class TripDtcDto(
    val id: String,
    val code: String,
    @kotlinx.serialization.SerialName("seen_at") val seenAt: String,
    val description: String? = null,
)

@kotlinx.serialization.Serializable
data class TripRouteDto(
    @kotlinx.serialization.SerialName("trip_id") val tripId: String,
    val points: List<RoutePointDto> = emptyList(),
)

@kotlinx.serialization.Serializable
data class RoutePointDto(
    val t: String,
    val lat: Double,
    val lon: Double,
    @kotlinx.serialization.SerialName("alt_m") val altM: Double? = null,
    @kotlinx.serialization.SerialName("speed_mps") val speedMps: Double? = null,
    @kotlinx.serialization.SerialName("heading_deg") val headingDeg: Double? = null,
    @kotlinx.serialization.SerialName("accuracy_m") val accuracyM: Double? = null,
)

@kotlinx.serialization.Serializable
data class DtcTimelineResponse(
    val codes: List<DtcTimelineCode> = emptyList(),
    @kotlinx.serialization.SerialName("window_days") val windowDays: Int = 365,
)

@kotlinx.serialization.Serializable
data class DtcTimelineCode(
    val code: String,
    val description: String? = null,
    val count: Int = 0,
    @kotlinx.serialization.SerialName("first_seen") val firstSeen: String? = null,
    @kotlinx.serialization.SerialName("last_seen") val lastSeen: String? = null,
    val active: Boolean = false,
    val events: List<DtcTimelineEvent> = emptyList(),
)

@kotlinx.serialization.Serializable
data class DtcTimelineEvent(
    val id: String,
    @kotlinx.serialization.SerialName("seen_at") val seenAt: String,
    /** The trip whose window contains [seenAt], resolved server-side by
     *  time. Null for a code seen while parked — and on backends that
     *  predate the field, hence the default. */
    @kotlinx.serialization.SerialName("trip_id") val tripId: String? = null,
    @kotlinx.serialization.SerialName("trip_distance_km") val tripDistanceKm: Double? = null,
)

/** Response of /analytics/trip-baseline. Averages are null below the
 *  sample floor; [sufficient] says which. */
@kotlinx.serialization.Serializable
data class TripBaselineDto(
    @kotlinx.serialization.SerialName("bucket_label") val bucketLabel: String? = null,
    @kotlinx.serialization.SerialName("sample_size") val sampleSize: Int = 0,
    val sufficient: Boolean = false,
    @kotlinx.serialization.SerialName("avg_distance_km") val avgDistanceKm: Double? = null,
    @kotlinx.serialization.SerialName("avg_duration_s") val avgDurationS: Double? = null,
    @kotlinx.serialization.SerialName("avg_speed_kph") val avgSpeedKph: Double? = null,
    @kotlinx.serialization.SerialName("avg_max_speed_kph") val avgMaxSpeedKph: Double? = null,
    @kotlinx.serialization.SerialName("avg_mpg") val avgMpg: Double? = null,
)

/**
 * PATCH /fillups/{id}. Backend-canonical names and STORED units
 * (fuel_volume in the vehicle's fuel_unit, odo in its dist_unit) — unlike
 * the phone-shaped POST alias, there is no gal/mi conversion server-side,
 * so FuelAddViewModel converts before sending. Nulls are omitted.
 */
@kotlinx.serialization.Serializable
data class FillupUpdateRequest(
    @kotlinx.serialization.SerialName("fillup_date") val fillupDate: String? = null,
    val odo: Double? = null,
    @kotlinx.serialization.SerialName("fuel_volume") val fuelVolume: Double? = null,
    @kotlinx.serialization.SerialName("is_full") val isFull: Boolean? = null,
    @kotlinx.serialization.SerialName("is_missed") val isMissed: Boolean? = null,
    @kotlinx.serialization.SerialName("price_total") val priceTotal: Double? = null,
    @kotlinx.serialization.SerialName("price_per_unit") val pricePerUnit: Double? = null,
    @kotlinx.serialization.SerialName("fuel_type") val fuelType: Int? = null,
    val notes: String? = null,
)

/**
 * `Double?` that tolerates a JSON string (or any non-numeric) by decoding it
 * as null instead of failing the whole payload. Numeric strings ("1.5")
 * still parse.
 */
object LenientDoubleSerializer : kotlinx.serialization.KSerializer<Double?> {
    override val descriptor = kotlinx.serialization.descriptors.PrimitiveSerialDescriptor(
        "LenientDouble", kotlinx.serialization.descriptors.PrimitiveKind.DOUBLE,
    )

    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): Double? {
        val json = decoder as? kotlinx.serialization.json.JsonDecoder
            ?: return runCatching { decoder.decodeDouble() }.getOrNull()
        val el = json.decodeJsonElement()
        val prim = el as? kotlinx.serialization.json.JsonPrimitive ?: return null
        if (prim is kotlinx.serialization.json.JsonNull) return null
        return prim.content.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: Double?) {
        if (value == null) encoder.encodeNull() else encoder.encodeDouble(value)
    }
}
