package com.pitstop.ui.status

import com.pitstop.service.ownTireSamples
import android.app.Application
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pitstop.companion.WicanCompanionManager
import com.pitstop.data.SettingsRepository
import com.pitstop.drive.DriveUploader
import com.pitstop.drive.PendingDriveDao
import com.pitstop.drive.UploadProgress
import com.pitstop.drive.UploadProgressBus
import com.pitstop.http.CostPerMilePointDto
import com.pitstop.http.DtcDto
import com.pitstop.http.MonthlySpendPointDto
import com.pitstop.http.MpgPointDto
import com.pitstop.http.PitstopApi
import com.pitstop.log.LogBuffer
import com.pitstop.log.LogShipper
import com.pitstop.mqtt.MqttPublisher
import com.pitstop.service.BridgeStateBus
import com.pitstop.service.BridgeStatus
import com.pitstop.service.PitstopBridgeService
import com.pitstop.ui.components.HeroCardData
import com.pitstop.update.UpdateChecker
import com.pitstop.update.UpdateInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Home's "Last drive" card. [route] is a downsampled lat/lon polyline. */
/**
 * Home's Tires card: the four corners (low flag applied) and the newest
 * pressure reading's time, so the card can say how old it is — the values
 * only move while the WiCAN or the phone is reporting.
 */
data class HomeTires(
    val tires: List<com.pitstop.domain.VehicleSignals.Tire>,
    val newestMs: Long?,
    /** Door placard per axle (kPa) from the vehicle; null = none set. */
    val placardFrontKpa: Double? = null,
    val placardRearKpa: Double? = null,
    /** Which car Home draws; null until the vehicle record has loaded. */
    val art: com.pitstop.domain.CarArt? = null,
)

/** The car's voltage from the bridge, and whether the engine was turning. */
data class LiveVolts(val volts: Double, val atMs: Long, val engineOn: Boolean)

data class LastDrive(
    val trip: com.pitstop.http.TripDto,
    val baseline: com.pitstop.http.TripBaselineDto? = null,
    val route: List<Pair<Double, Double>> = emptyList(),
    /** [route] projected for drawing, with per-point speeds; built off the
     *  main thread. Null = derive from [route] (screenshot fixtures). */
    val shape: com.pitstop.domain.RouteShape? = null,
)

/**
 * Per-card state for the new Home dashboard. Each card loads
 * independently — one failed fetch shouldn't blank the others — so
 * the UI model surfaces nullable lists rather than a single monolithic
 * "is everything ready" flag.
 *
 * Null = still loading (or query token unset / api base unset).
 * Empty list = backend returned no data for this vehicle.
 */
data class StatusUiState(
    val status: BridgeStatus = BridgeStatus(),
    val brokerInfo: String? = null,
    val deepLinkUrl: String? = null,
    val totalPublished: Long = 0,
    val logsBuffered: Int = 0,
    val logsLastFlushMs: Long? = null,
    val logsLastResult: String = "—",
    val update: UpdateInfo? = null,
    val updateChecking: Boolean = false,
    val hero: HeroCardData? = null,
    val recentTrips: List<com.pitstop.http.TripDto>? = null,
    /** /analytics/mpg?window=month — last 12 months. Null while loading. */
    val mpgMonthly: List<MpgPointDto>? = null,
    /** /analytics/mpg?window=all — yearly buckets across the vehicle's life. */
    val mpgYearly: List<MpgPointDto>? = null,
    /** /analytics/cost-per-mi — full history, monthly. */
    val costPerMile: List<CostPerMilePointDto>? = null,
    /** /analytics/monthly-spend — full history, monthly. */
    val monthlySpend: List<MonthlySpendPointDto>? = null,
    /** This year's vs last year's running fuel spend; null while loading
     *  or when this year has no costed fillup (the Trends page hides). */
    val spendYoy: com.pitstop.domain.FuelCharts.SpendYoy? = null,
    /** Home's "Price you paid": last 52 weeks of fills vs the EIA US average. */
    val homeMarket: com.pitstop.domain.FuelCharts.MarketCompare? = null,
    /** Home's "MPG per tank": the last 20 full tanks. */
    val tanks: com.pitstop.domain.FuelCharts.TankSeries? = null,
    /** /dtcs?active_only=true — empty list when nothing active. */
    val activeDtcs: List<DtcDto>? = null,
    /** Mirrors [com.pitstop.data.Settings.manualSyncOnly]; the
     *  BridgeStatePill flips to a "Local-only" badge when this is on
     *  AND the bridge is otherwise running. */
    val manualSyncOnly: Boolean = false,
    /** Server URL + vehicle slug are set. Used by Home to tell an
     *  unconfigured fresh install (show the setup CTA) apart from a
     *  configured-but-still-loading one (show the shimmer skeleton). */
    val hasServer: Boolean = false,
    val hasVehicle: Boolean = false,
    /** Range to empty (fuel × recent mpg), with the live BLE overlay applied. */
    val range: com.pitstop.domain.RangeEstimate? = null,
    /** The most recent trip, its route sketch and its same-distance baseline. */
    val lastDrive: LastDrive? = null,
    /** Where the car was left; null while driving or without GPS. */
    val parked: com.pitstop.domain.ParkedSpot? = null,
    /** Due-soon / overdue service reminders for the attention strip. */
    val reminders: List<com.pitstop.domain.ReminderItem>? = null,
    /** The vehicle's distance unit is miles (reminder distances are in it). */
    val distInMiles: Boolean = true,
    /** Auto-start master toggle ([com.pitstop.data.Settings.bridgeAutoTrigger]). */
    val autoStartOn: Boolean = false,
    /** Unified WiCAN setup state (Bluetooth bond + auto-start link), from the
     *  same [com.pitstop.companion.WicanSetupTracker] the top-bar pill,
     *  bridge sheet and Settings read — so no two screens can disagree. */
    val wican: com.pitstop.domain.WicanSetup.State = com.pitstop.domain.WicanSetup.State.Ready,
    /** Why the last Home refresh couldn't load data, in one plain line;
     *  null once a refresh reaches the vehicle. Replaces the skeleton. */
    val loadProblem: String? = null,
    /** Four-corner TPMS; null until any corner has ever reported. */
    val tires: HomeTires? = null,
    /** Maintenance Minder oil life; null until the car has reported it. */
    val oilLife: com.pitstop.ui.components.OilLife? = null,
    /** The vehicle's own photo from the server; null = Home draws the car. */
    val carPhoto: com.pitstop.data.CarPhoto? = null,
    /** Live voltage while the bridge is recording this vehicle. */
    val liveVolts: LiveVolts? = null,
) {
    /**
     * The WiCAN needs something from the user: a Bluetooth connection
     * (firmware 6) or the auto-start link (API 31+ background start). A
     * deliberate manual-start user (auto-start off) is never nagged about
     * the latter — [com.pitstop.domain.WicanSetup.evaluate] handles that.
     */
    val wicanNeedsAction: Boolean
        get() = com.pitstop.domain.WicanSetup.action(wican) != null

    /** Show the Home setup card until server + vehicle are set AND the WiCAN
     *  needs nothing — so a half-set-up install stops looking healthy while
     *  drives silently don't log. */
    val configured: Boolean get() = hasServer && hasVehicle && !wicanNeedsAction
}

@HiltViewModel
class StatusViewModel @Inject constructor(
    application: Application,
    private val settingsRepository: SettingsRepository,
    stateBus: BridgeStateBus,
    private val mqttPublisher: MqttPublisher,
    private val logBuffer: LogBuffer,
    logShipper: LogShipper,
    private val updateChecker: UpdateChecker,
    private val api: PitstopApi,
    private val companionManager: WicanCompanionManager,
    private val driveUploader: DriveUploader,
    uploadProgressBus: UploadProgressBus,
    pendingDriveDao: PendingDriveDao,
    private val activeVehicle: com.pitstop.data.ActiveVehicle,
    private val directory: com.pitstop.data.VehicleDirectory,
    private val rangeRepository: com.pitstop.data.RangeRepository,
    private val alerts: com.pitstop.notif.VehicleAlerts,
    private val appPrefs: com.pitstop.data.AppPrefs,
    private val wicanSetup: com.pitstop.companion.WicanSetupTracker,
    private val parkedStore: com.pitstop.drive.ParkedStore,
    private val carPhotos: com.pitstop.data.CarPhotoStore,
) : AndroidViewModel(application) {

    private val bridgeStateBus: BridgeStateBus = stateBus

    /**
     * Upload state + queue depth, mirrored from the same process-wide
     * sources the History tab reads. Home is where the user lands after
     * a drive, so it is the surface that most needs to say "the phone is
     * uploading the drive you just finished" without being asked.
     */
    val uploadProgress: StateFlow<UploadProgress> = uploadProgressBus.state

    val pendingDriveCount: StateFlow<Int> = pendingDriveDao.observeUnackedCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Home's "Sync now" — no cellular gate here; the History tab owns
     *  that prompt, and the chip on Home only appears once a pass has
     *  already been attempted or drives are queued. */
    fun syncNow() {
        logBuffer.info("home: sync-now requested")
        driveUploader.requestDrain("home-sync-now")
    }

    fun cancelSync() = driveUploader.cancelDrain()

    private val updateInfo = MutableStateFlow<UpdateInfo?>(null)
    private val updateChecking = MutableStateFlow(false)
    private val heroData = MutableStateFlow<HeroCardData?>(null)
    private val recentTrips = MutableStateFlow<List<com.pitstop.http.TripDto>?>(null)
    private val mpgMonthly = MutableStateFlow<List<MpgPointDto>?>(null)
    private val mpgYearly = MutableStateFlow<List<MpgPointDto>?>(null)
    private val costPerMile = MutableStateFlow<List<CostPerMilePointDto>?>(null)
    private val monthlySpend = MutableStateFlow<List<MonthlySpendPointDto>?>(null)
    private val spendYoy = MutableStateFlow<com.pitstop.domain.FuelCharts.SpendYoy?>(null)
    private val homeFuel = MutableStateFlow(HomeFuel())
    private val activeDtcs = MutableStateFlow<List<DtcDto>?>(null)
    private val vehicle = MutableStateFlow<com.pitstop.http.VehicleDto?>(null)

    /** Live samples, empty while Home shows a vehicle the bridge is not recording. */
    private val liveMetrics: kotlinx.coroutines.flow.Flow<Map<String, com.pitstop.service.MetricSample>> =
        combine(bridgeStateBus.latestByMetric, activeVehicle.showsBridgeVehicle) { live, shown ->
            if (shown) live else emptyMap()
        }
    private val rangeBasis = MutableStateFlow<com.pitstop.domain.RangeBasis?>(null)
    private val lastDrive = MutableStateFlow<LastDrive?>(null)
    private val lastRoute = MutableStateFlow<List<com.pitstop.http.RoutePointDto>>(emptyList())
    private val reminders = MutableStateFlow<List<com.pitstop.domain.ReminderItem>?>(null)
    private val loadProblem = MutableStateFlow<String?>(null)

    /** `/readings/latest` for the TPMS card: metric -> (value, epoch ms). */
    private val serverReadings = MutableStateFlow<Map<String, Pair<Double, Long>>>(emptyMap())

    /**
     * Server snapshot overlaid with live bridge samples (newest per metric
     * wins), reduced to the Tires card. Live samples come from the phone's
     * own Mode 22 poll or the WiCAN's MQTT, whichever is running.
     */
    /**
     * The persisted last tire readings for the vehicle (shared with the tire
     * widget). Loaded at the start of every refresh and NOT cleared when the
     * server can't be reached — "last readings" must always show.
     */
    private val cachedTires = MutableStateFlow<Map<String, Pair<Double, Long>>>(emptyMap())

    private val homeTires: StateFlow<HomeTires?> = combine(
        cachedTires,
        serverReadings,
        liveMetrics,
        vehicle,
    ) { cache, server, live, v ->
        val merged = com.pitstop.domain.TireReadings.merge(
            cache, server, live.ownTireSamples(),
        )
        // ALWAYS a Tires section on Home: four corners from whatever is
        // known (dashes only if nothing was ever read for this vehicle).
        val tires = com.pitstop.domain.VehicleSignals.tpms(
            com.pitstop.domain.VehicleSignals.Corner.entries.associateWith { merged[it.pressureMetric]?.first },
            com.pitstop.domain.VehicleSignals.Corner.entries.associateWith { merged[it.tempMetric]?.first },
            v?.tirePlacardFrontKpa,
            v?.tirePlacardRearKpa,
            com.pitstop.domain.VehicleSignals.Corner.entries.associateWith { merged[it.pressureMetric]?.second },
        )
        HomeTires(
            tires = tires,
            newestMs = com.pitstop.domain.VehicleSignals.newestPressureMs(merged.mapValues { it.value.second }),
            placardFrontKpa = v?.tirePlacardFrontKpa,
            placardRearKpa = v?.tirePlacardRearKpa,
            art = v?.let { com.pitstop.domain.CarArt.of(it.make, it.model, it.year) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Newest oil_life_pct: server snapshot or a live sample, whichever is newer. */
    private val homeOil: StateFlow<com.pitstop.ui.components.OilLife?> = combine(
        serverReadings,
        liveMetrics,
    ) { server, live ->
        val key = com.pitstop.domain.VehicleSignals.OIL_LIFE
        val s = server[key]?.let { com.pitstop.ui.components.OilLife(it.first, it.second) }
        val l = live[key]?.let { com.pitstop.ui.components.OilLife(it.value, it.tsMs) }
        listOfNotNull(s, l).maxByOrNull { it.atMs }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Rounded to 0.1 V and 10 s: Home needn't redraw for every sample. */
    private val liveVolts: kotlinx.coroutines.flow.Flow<LiveVolts?> = liveMetrics.map { live ->
        live["control_module_voltage"]?.let {
            LiveVolts(
                volts = Math.round(it.value * 10) / 10.0,
                atMs = it.tsMs / 10_000 * 10_000,
                engineOn = (live["engine_rpm"]?.value ?: 0.0) > 0,
            )
        }
    }.distinctUntilChanged()

    /** Read once per ViewModel, so the full pairing card doesn't collapse
     *  while it is on screen; the next visit (tab ViewModels are disposed
     *  on swipe) shows the one-line version. */
    private val _pairCardCompact = MutableStateFlow(true)
    val pairCardCompact: StateFlow<Boolean> = _pairCardCompact.asStateFlow()

    fun onPairCardShown() {
        viewModelScope.launch { appPrefs.setPairCardSeen() }
    }

    fun collapsePairCard() {
        _pairCardCompact.value = true
        onPairCardShown()
    }

    init {
        viewModelScope.launch { _pairCardCompact.value = appPrefs.pairCardSeen.first() }
        viewModelScope.launch {
            updateChecking.value = true
            updateInfo.value = updateChecker.check()
            updateChecking.value = false
        }
        // First emission = initial load; later ones = the top-bar switcher.
        viewModelScope.launch {
            var last: String? = null
            activeVehicle.slug.collect { slug ->
                val switched = last != null && last != slug
                last = slug
                if (switched) clearHomeData()
                refreshHomeDataInternal(if (switched) "no-cache" else null)
            }
        }
        // A freshly uploaded drive changes Last drive / Parked / range.
        viewModelScope.launch {
            uploadProgressBus.state.collect { p ->
                if (p is UploadProgress.Finished && p.uploaded > 0) refreshHomeDataInternal("no-cache")
            }
        }
    }

    /**
     * Pull every Home-tab dataset in parallel. Each fetch is independently
     * `runCatching`-wrapped so a backend hiccup on (say) cost-per-mi
     * doesn't block the MPG card from updating. Per-card flows go to null
     * on failure → the corresponding component renders empty / skeleton.
     */
    private suspend fun refreshHomeDataInternal(cacheControl: String? = null) {
        val secrets = runCatching { settingsRepository.current() }.getOrNull()
        // The query token is optional: a server with auth off answers
        // without one, and one that needs it answers 401 (logged below).
        if (secrets == null || secrets.settings.apiBaseUrl.isBlank()) {
            logBuffer.warn("home refresh: API base URL not configured; skipping")
            loadProblem.value = "The server URL isn't set"
            clearHomeData()
            return
        }
        val slug = activeVehicle.current().ifEmpty {
            cachedTires.value = emptyMap()
            logBuffer.warn("home refresh: vehicle slug not set in Settings; skipping")
            loadProblem.value = "No vehicle is selected"
            clearHomeData()
            return
        }
        cachedTires.value = runCatching { appPrefs.tireSnapshot(slug) }.getOrDefault(emptyMap())
            .mapValues { it.value.v to it.value.t }
        carPhotos.showSaved(slug)
        // Resolve slug → UUID once; every other endpoint takes vehicle_id.
        val vehicles = runCatching { directory.refresh(cacheControl) }.getOrElse { exc ->
            logBuffer.warn(
                "home refresh: /vehicles fetch failed",
                mapOf("err" to (exc.message ?: exc::class.java.simpleName)),
            )
            loadProblem.value = when {
                exc is retrofit2.HttpException && (exc.code() == 401 || exc.code() == 403) ->
                    "Query token rejected"
                exc is retrofit2.HttpException -> "The server answered with error ${exc.code()}"
                else -> "Can't reach the server"
            }
            clearHomeData()
            return
        }
        val vehicleId = vehicles.firstOrNull { it.slug == slug }?.id ?: run {
            logBuffer.warn(
                "home refresh: configured slug not found",
                mapOf("slug" to slug, "available" to vehicles.map { it.slug }),
            )
            loadProblem.value = "Vehicle \"$slug\" not on server"
            clearHomeData()
            return
        }
        loadProblem.value = null
        viewModelScope.launch { carPhotos.refresh(slug, vehicleId) }

        // Parallel-fan-out: every fetch lives in its own async{}. They
        // resolve independently so the cards populate as soon as their
        // data lands instead of waiting for the slowest endpoint.
        coroutineScope {
            val fillupsJob = async {
                runCatching { api.getFillups(vehicleId, limit = 30, cacheControl = cacheControl) }.getOrNull()
            }
            val mpgMonthlyJob = async {
                runCatching { api.getMpgTrend(vehicleId, window = "month") }.getOrNull()
            }
            val mpgYearlyJob = async {
                runCatching { api.getMpgTrend(vehicleId, window = "all") }.getOrNull()
            }
            val costJob = async {
                runCatching { api.getCostPerMile(vehicleId) }.getOrNull()
            }
            val spendJob = async {
                runCatching { api.getMonthlySpend(vehicleId) }.getOrNull()
            }
            // Every fillup since Jan 1 last year, for the this-year-vs-last
            // spend page. A day early in UTC so a local-Jan-1 fill is in;
            // spendYoy() buckets by the device's local date.
            val today = java.time.LocalDate.now()
            // EIA weekly for "Price you paid" — the only extra request; the
            // fillups come from the since-last-January list below.
            val eiaJob = async {
                runCatching { api.getEiaWeekly(region = "us", weeks = 52, cacheControl = cacheControl) }.getOrNull()
            }
            val yoyJob = async {
                runCatching {
                    api.getFillups(
                        vehicleId,
                        limit = 500,
                        cacheControl = cacheControl,
                        from = "${java.time.LocalDate.of(today.year - 1, 1, 1).minusDays(1)}T00:00:00Z",
                    )
                }.getOrNull()
            }
            // One trips fetch serves both Recent trips and the 30-day range basis.
            val tripsJob = async {
                runCatching { rangeRepository.fetchBasisTrips(vehicleId, cacheControl) }.getOrNull()
            }
            val dtcsJob = async {
                runCatching { api.getDtcs(vehicleId, activeOnly = true, cacheControl = cacheControl) }.getOrNull()
            }
            val remindersJob = async {
                runCatching { api.getReminders(vehicleId, cacheControl) }.getOrNull()
            }
            // Newest value of every metric — feeds the Tires card. Honours
            // the refresh's no-cache so pull-to-refresh isn't replayed from
            // OkHttp's 60 s cache.
            val latestJob = async {
                runCatching { api.getReadingsLatest(vehicleId, cacheControl) }.getOrNull()
            }

            // Wait for each then publish; cards independently reactive.
            val fillups = fillupsJob.await()
            val monthly = mpgMonthlyJob.await()
            val yearly = mpgYearlyJob.await()
            val cost = costJob.await()
            val spend = spendJob.await()
            val yoyFills = yoyJob.await()
            val trips30 = tripsJob.await()
            val dtcs = dtcsJob.await()
            val rem = remindersJob.await()?.let { com.pitstop.domain.Maintenance.normalize(it) }
            latestJob.await()?.let { rows ->
                serverReadings.value = rows.mapNotNull { r ->
                    val v = r.value ?: return@mapNotNull null
                    val t = com.pitstop.util.DateLabel.epochMs(r.time) ?: return@mapNotNull null
                    r.metric to (v to t)
                }.toMap()
                // Keep the shared snapshot (tire widget + offline Home) current.
                val tires = serverReadings.value.filterKeys { it.startsWith("tire_") }
                    .mapValues { com.pitstop.data.CachedReading(it.value.first, it.value.second) }
                    .toMutableMap()
                if (tires.isNotEmpty()) {
                    // The placard rides along so the car's Tires tab can show
                    // the spec without the tire widget ever having run.
                    // From this refresh's vehicle list: `vehicle` is only set
                    // further down, so on a first load it is still null here.
                    val now = System.currentTimeMillis()
                    val v = vehicles.firstOrNull { it.id == vehicleId }
                    v?.tirePlacardFrontKpa?.let {
                        tires[com.pitstop.widget.TireWidgetProvider.PLACARD_FRONT] = com.pitstop.data.CachedReading(it, now)
                    }
                    v?.tirePlacardRearKpa?.let {
                        tires[com.pitstop.widget.TireWidgetProvider.PLACARD_REAR] = com.pitstop.data.CachedReading(it, now)
                    }
                    runCatching { appPrefs.mergeTireSnapshot(slug, tires) }
                    // The widget renders from the same snapshot.
                    com.pitstop.widget.TireWidgetProvider.refreshWidgets(getApplication())
                }
            }
            // A quiet month still has older trips worth listing.
            val trips = trips30?.takeIf { it.size >= 6 }
                ?: runCatching { api.getTrips(vehicleId, limit = 6, cacheControl = cacheControl) }.getOrNull()
                ?: trips30

            mpgMonthly.value = monthly?.points
            mpgYearly.value = yearly?.points
            costPerMile.value = cost?.points
            monthlySpend.value = spend?.months
            spendYoy.value = yoyFills?.let { com.pitstop.domain.FuelCharts.spendYoy(it, today) }
            val eia = eiaJob.await()
            homeFuel.value = HomeFuel(
                market = if (yoyFills != null && eia != null) {
                    com.pitstop.domain.FuelCharts.marketCompare(yoyFills, eia.points)
                } else {
                    null
                },
                tanks = yoyFills?.let { com.pitstop.domain.FuelCharts.tankSeries(it, 20) },
            )
            recentTrips.value = trips?.sortedByDescending { it.startedAt }?.take(6) ?: emptyList()
            activeDtcs.value = dtcs ?: emptyList()
            reminders.value = rem ?: reminders.value

            val v = vehicles.firstOrNull { it.id == vehicleId }
            vehicle.value = v
            val basis = rangeRepository.basisFrom(trips30, fillups)
            rangeBasis.value = basis
            if (v != null) {
                runCatching { rangeRepository.publish(v, basis) }
                dtcs?.let { runCatching { alerts.onActiveDtcs(v, it) } }
                rem?.let { runCatching { alerts.onReminders(v, it) } }
            }
            loadLastDrive(vehicleId, trips?.maxByOrNull { it.startedAt })

            // Derive the 2×2 hero strip from the same data the cards
            // load (no separate fetches). MPG sparkline source flips
            // from the year sparkline (now handled by MpgYearChart)
            // to a 90-day rolling derived from `monthly`.
            val vehicle = vehicles.firstOrNull { it.id == vehicleId }
            if (fillups != null && monthly != null) {
                heroData.value = buildHeroData(fillups, monthly.points, vehicle)
            }
        }
    }

    /** Route + baseline for the newest trip; only refetched when it changes. */
    private suspend fun loadLastDrive(vehicleId: String, trip: com.pitstop.http.TripDto?) {
        if (trip == null) {
            lastDrive.value = null
            lastRoute.value = emptyList()
            return
        }
        val known = lastDrive.value
        if (known?.trip?.id == trip.id && known.route.isNotEmpty()) {
            lastDrive.value = known.copy(trip = trip)
            return
        }
        lastDrive.value = LastDrive(trip = trip)
        coroutineScope {
            val routeJob = async { runCatching { api.getTripRoute(trip.id).points }.getOrNull() }
            val baseJob = async {
                trip.distanceKm?.takeIf { it > 0 }?.let { km ->
                    runCatching { api.getTripBaseline(vehicleId, km) }.getOrNull()?.takeIf { it.sufficient }
                }
            }
            val route = routeJob.await().orEmpty()
            lastRoute.value = route
            val (sketch, shape) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                downsample(route.map { it.lat to it.lon }, 160) to
                    com.pitstop.domain.RouteShape.of(route.map { it.lat to it.lon }, route.map { it.speedMps })
            }
            lastDrive.value = LastDrive(
                trip = trip,
                baseline = baseJob.await(),
                route = sketch,
                shape = shape,
            )
        }
    }

    private fun downsample(pts: List<Pair<Double, Double>>, max: Int): List<Pair<Double, Double>> {
        if (pts.size <= max) return pts
        val step = pts.size.toDouble() / max
        return (0 until max).map { pts[(it * step).toInt()] } + pts.last()
    }

    private fun buildHeroData(
        fillups: List<com.pitstop.http.FillupDto>,
        monthly: List<MpgPointDto>,
        vehicle: com.pitstop.http.VehicleDto?,
    ): HeroCardData {
        // "Average · 90 days": the last three CALENDAR months (this one
        // included), fill-up-weighted, exactly as the web Overview computes
        // it (OverviewView.vue heroData). It used to be a plain mean of the
        // last three non-empty months, so the phone said 18.3 where the web
        // said 18.0.
        val now0 = java.time.LocalDate.now().withDayOfMonth(1).minusMonths(2)
        val from = "%04d-%02d".format(now0.year, now0.monthValue)
        val window = monthly.filter { it.period >= from && (it.mpg ?: 0.0) > 0 }
        val weight = window.sumOf { (it.fillupCount ?: 1).toDouble() }
        val avgMpg = if (window.isNotEmpty() && weight > 0) {
            window.sumOf { it.mpg!! * (it.fillupCount ?: 1) } / weight
        } else null

        val latest = fillups.firstOrNull()
        val ppgList = fillups.mapNotNull { it.pricePerUnit }.filter { it > 0 }
        val avgPpg = if (ppgList.isNotEmpty()) ppgList.average() else null
        val latestPpg = latest?.pricePerUnit
        val ppgDelta = if (latestPpg != null && avgPpg != null && avgPpg > 0) {
            ((latestPpg - avgPpg) / avgPpg) * 100.0
        } else null

        val now = java.time.LocalDate.now()
        val thisMonthPrefix = "%04d-%02d".format(now.year, now.monthValue)
        val monthFills = fillups.filter { it.fillupDate.startsWith(thisMonthPrefix) }
        val monthCost = monthFills.mapNotNull { it.priceTotal }.sum()
        val monthCount = monthFills.size

        // Fuel level — two sources, picked by availability (parity with
        // OverviewView.vue's hero card post-ADR-019):
        //
        // 1. **Hybrid estimator (preferred):** backend's fuel_level_estimate_l
        //    is a persisted state mutated by fillups + trips + sensor-snap.
        //    Stable, monotonic between events, immune to MAF/slosh noise.
        // 2. **Raw smoothed sensor (legacy fallback):** when the estimator
        //    hasn't been seeded yet, fall back to vehicle_state.latest's
        //    fuel_level (server-side p75 smoothing).
        // ONE fuel rule for Home, the range card and the widget: the server's
        // fuel_display_* pick (cluster or estimate), then the estimator on an
        // older server, then the raw sensor — see RangeMath.fuelSnapshot.
        val tankCapacityGal = vehicle?.tank1Capacity?.takeIf { it > 0 }
        val snap = vehicle?.let { com.pitstop.domain.RangeMath.fuelSnapshot(it) }
        val fuelLevelPct: Double? = snap?.pct
        val fuelGallons: Double? = snap?.usGallons
        val fuelLevelTimestampMs: Long? = snap?.readingAtMs
        val fuelLevelAge: String? = snap?.caption(System.currentTimeMillis())

        return HeroCardData(
            avgConsumptionMpg = avgMpg,
            latestPpg = latestPpg,
            ppgDeltaPct = ppgDelta,
            monthCost = monthCost,
            monthCount = monthCount,
            fuelLevelPct = fuelLevelPct,
            fuelGallons = fuelGallons,
            fuelLevelAge = fuelLevelAge,
            fuelLevelTimestampMs = fuelLevelTimestampMs,
            tank1CapacityGal = tankCapacityGal,
            // mpgSeries field is now unused by the FuelHeroCards card
            // (the year sparkline moved into its own MpgYearChart), but
            // we keep the field populated for source-compat. Empty if
            // monthly is empty.
            mpgSeries = monthly.mapNotNull { it.mpg },
            fuelLevelIsEstimate = snap?.isEstimate == true,
            // FUEL-CONFIDENCE: stale when the estimate's updated-at is
            // > 7 days old (web parity). Only meaningful for the estimate
            // source — the cluster/sensor paths show their own age.
            fuelLevelStale = snap?.source == com.pitstop.domain.FuelSource.Estimate &&
                fuelLevelTimestampMs != null &&
                (System.currentTimeMillis() - fuelLevelTimestampMs) > 7L * 24 * 60 * 60 * 1000,
        )
    }

    /** Convert an ISO 8601 UTC timestamp into a short relative-time string
     *  ("live" / "Nm ago" / "Nh ago" / "Nd ago") for hero-card subtitles.
     *  Returns null if parsing fails. */
    private fun formatReadingAge(isoTime: String): String? = runCatching {
        val readingInstant = java.time.OffsetDateTime.parse(isoTime).toInstant()
        formatReadingAgeMs(readingInstant.toEpochMilli())
    }.getOrNull()

    /** Same as [formatReadingAge] but takes a raw epoch-ms timestamp — used
     *  by the local-in-process override path which works in epoch ms
     *  directly off [com.pitstop.service.MetricSample.tsMs]. */
    private fun formatReadingAgeMs(tsMs: Long): String {
        val ageSec = (System.currentTimeMillis() - tsMs) / 1000
        return when {
            ageSec < 0 -> "live"
            ageSec < 90 -> "live"
            ageSec < 3600 -> "${ageSec / 60}m ago"
            ageSec < 86_400 -> "${ageSec / 3600}h ago"
            else -> "${ageSec / 86_400}d ago"
        }
    }

    private fun clearHomeData() {
        heroData.value = null
        recentTrips.value = null
        mpgMonthly.value = null
        mpgYearly.value = null
        costPerMile.value = null
        monthlySpend.value = null
        spendYoy.value = null
        homeFuel.value = HomeFuel()
        activeDtcs.value = null
        vehicle.value = null
        rangeBasis.value = null
        lastDrive.value = null
        lastRoute.value = emptyList()
        reminders.value = null
        serverReadings.value = emptyMap()
    }

    /**
     * Returns the launched [kotlinx.coroutines.Job] so pull-to-refresh can
     * await actual completion (join) instead of a fixed delay — the spinner
     * now dismisses when the data truly lands.
     */
    fun refreshHomeData(): kotlinx.coroutines.Job =
        viewModelScope.launch { refreshHomeDataInternal("no-cache") }

    fun checkForUpdates() {
        viewModelScope.launch {
            updateChecking.value = true
            updateInfo.value = updateChecker.check()
            updateChecking.value = false
        }
    }

    /**
     * Hero card augmented with the latest in-process fuel_level sample
     * from BridgeStateBus. publishMetric fires on every BLE poll
     * regardless of manualSyncOnly, so this path stays fresh even when
     * MQTT publishes are suppressed and /vehicles is hours behind.
     */
    private val augmentedHero: StateFlow<HeroCardData?> = combine(
        heroData,
        liveMetrics.map { it["fuel_level"] },
    ) { hero, local ->
        if (hero == null) return@combine null
        if (local == null) return@combine hero
        // Estimator path is intentionally stable; never overlay live BLE
        // samples on top of fuel_level_estimate_l. The Live tab is the
        // place for raw real-time values.
        if (hero.fuelLevelIsEstimate) return@combine hero
        val serverTs = hero.fuelLevelTimestampMs
        if (serverTs != null && local.tsMs <= serverTs) return@combine hero
        val tank = hero.tank1CapacityGal
        val gallons = if (tank != null) tank * local.value / 100.0 else hero.fuelGallons
        hero.copy(
            fuelLevelPct = local.value,
            fuelGallons = gallons,
            fuelLevelAge = formatReadingAgeMs(local.tsMs),
            fuelLevelTimestampMs = local.tsMs,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The phone's own newest dash fuel reading for the vehicle on screen. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val dashFuel: kotlinx.coroutines.flow.Flow<com.pitstop.domain.DashFuel?> =
        vehicle.map { it?.slug }.distinctUntilChanged().flatMapLatest { slug ->
            slug?.let(appPrefs::dashFuel) ?: kotlinx.coroutines.flow.flowOf(null)
        }

    /**
     * Range, Last drive and Parked, which depend on live bridge state: the
     * phone's dash reading outranks an older server figure, the BLE
     * fuel_level overlays a sensor-path reading, and the car is not
     * "parked" while a drive is in progress.
     */
    private data class DriveBundle(
        val range: com.pitstop.domain.RangeEstimate?,
        val lastDrive: LastDrive?,
        val parked: com.pitstop.domain.ParkedSpot?,
        val reminders: List<com.pitstop.domain.ReminderItem>?,
        val distInMiles: Boolean,
    )

    private val driveBundle: StateFlow<DriveBundle> = combine(
        combine(vehicle, rangeBasis, liveMetrics.map { it["fuel_level"] }, dashFuel) { v, b, live, dash ->
            v?.let {
                val snap = com.pitstop.domain.RangeMath.withLiveLevel(
                    com.pitstop.domain.RangeMath.fuelSnapshot(it, dash),
                    live?.value,
                    live?.tsMs,
                )
                it to com.pitstop.domain.RangeMath.estimate(snap, b)
            }
        },
        lastDrive,
        combine(lastRoute, parkedStore.latest) { r, local -> r to local },
        bridgeStateBus.status,
        reminders,
    ) { vehicleRange, ld, (route, local), status, rem ->
        val v = vehicleRange?.first
        val range = vehicleRange?.second
        val driving = status.phase == com.pitstop.service.BridgePhase.Connected &&
            status.engineState == com.pitstop.service.EngineState.On
        DriveBundle(
            range = range,
            lastDrive = ld,
            // The server spot only knows uploaded drives; the phone's own
            // seal-time spot covers a drive still in the upload queue.
            parked = if (driving) null else com.pitstop.domain.Parked.newest(
                server = com.pitstop.domain.Parked.spot(ld?.trip, route, driveActive = false),
                local = local?.takeIf { v != null && it.vehicleId == v.id }?.spot,
            ),
            reminders = rem,
            distInMiles = com.pitstop.domain.Maintenance.distInMiles(v),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DriveBundle(null, null, null, null, true))

    val uiState: StateFlow<StatusUiState> =
        combine(
            // First five — the bridge / settings / logs / update group.
            combine(
                stateBus.status,
                settingsRepository.settings,
                logBuffer.bufferedCount,
                logShipper.lastFlushAtMs,
                logShipper.lastFlushResult,
            ) { status, settings, buffered, lastFlush, lastResult ->
                BridgeBundle(status, settings, buffered, lastFlush, lastResult)
            },
            updateInfo,
            updateChecking,
            augmentedHero,
            recentTrips,
            mpgMonthly,
            mpgYearly,
            costPerMile,
            monthlySpend,
            activeDtcs,
            driveBundle,
            loadProblem,
            spendYoy,
            homeFuel,
            homeTires,
            wicanSetup.state,
            homeOil,
            carPhotos.photo,
            liveVolts,
        ) { values ->
            @Suppress("UNCHECKED_CAST")
            val bridge = values[0] as BridgeBundle
            val info = values[1] as UpdateInfo?
            val checking = values[2] as Boolean
            val hero = values[3] as HeroCardData?
            @Suppress("UNCHECKED_CAST")
            val trips = values[4] as List<com.pitstop.http.TripDto>?
            @Suppress("UNCHECKED_CAST")
            val mpgM = values[5] as List<MpgPointDto>?
            @Suppress("UNCHECKED_CAST")
            val mpgY = values[6] as List<MpgPointDto>?
            @Suppress("UNCHECKED_CAST")
            val cost = values[7] as List<CostPerMilePointDto>?
            @Suppress("UNCHECKED_CAST")
            val spend = values[8] as List<MonthlySpendPointDto>?
            @Suppress("UNCHECKED_CAST")
            val dtcs = values[9] as List<DtcDto>?
            val drive = values[10] as DriveBundle
            val problem = values[11] as String?
            val yoy = values[12] as com.pitstop.domain.FuelCharts.SpendYoy?
            val fuel = values[13] as HomeFuel
            val tires = values[14] as HomeTires?

            StatusUiState(
                status = bridge.status.copy(
                    brokerConnected = mqttPublisher.isConnected(),
                    totalPublished = mqttPublisher.totalPublished,
                ),
                brokerInfo = bridge.settings.brokerUrl.takeIf { it.isNotBlank() },
                deepLinkUrl = bridge.settings.apiBaseUrl
                    .takeIf { it.isNotBlank() }
                    ?.trimEnd('/')
                    ?.let { "$it/live" },
                totalPublished = mqttPublisher.totalPublished,
                logsBuffered = bridge.buffered,
                logsLastFlushMs = bridge.lastFlush,
                logsLastResult = when (val r = bridge.lastResult) {
                    null -> "—"
                    LogShipper.FlushResult.Empty -> "empty"
                    is LogShipper.FlushResult.Ok -> "OK"
                    is LogShipper.FlushResult.Error -> "err: ${r.message}"
                },
                update = info,
                updateChecking = checking,
                hero = hero,
                recentTrips = trips,
                mpgMonthly = mpgM,
                mpgYearly = mpgY,
                costPerMile = cost,
                monthlySpend = spend,
                spendYoy = yoy,
                homeMarket = fuel.market,
                tanks = fuel.tanks,
                tires = tires,
                oilLife = values[16] as com.pitstop.ui.components.OilLife?,
                carPhoto = values[17] as com.pitstop.data.CarPhoto?,
                liveVolts = values[18] as LiveVolts?,
                activeDtcs = dtcs,
                range = drive.range,
                lastDrive = drive.lastDrive,
                parked = drive.parked,
                reminders = drive.reminders,
                distInMiles = drive.distInMiles,
                manualSyncOnly = bridge.settings.manualSyncOnly,
                hasServer = bridge.settings.apiBaseUrl.isNotBlank(),
                hasVehicle = bridge.settings.vehicleSlug.isNotBlank(),
                autoStartOn = bridge.settings.bridgeAutoTrigger,
                wican = values[15] as com.pitstop.domain.WicanSetup.State,
                loadProblem = problem,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = StatusUiState(),
        )

    private data class HomeFuel(
        val market: com.pitstop.domain.FuelCharts.MarketCompare? = null,
        val tanks: com.pitstop.domain.FuelCharts.TankSeries? = null,
    )

    private data class BridgeBundle(
        val status: BridgeStatus,
        val settings: com.pitstop.data.Settings,
        val buffered: Int,
        val lastFlush: Long?,
        val lastResult: LogShipper.FlushResult?,
    )

    fun startService() {
        val ctx = getApplication<Application>()
        ContextCompat.startForegroundService(ctx, PitstopBridgeService.startIntent(ctx))
    }

    fun stopService() {
        val ctx = getApplication<Application>()
        ctx.startService(PitstopBridgeService.stopIntent(ctx))
    }
}
