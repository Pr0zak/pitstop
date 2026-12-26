package com.pitstop.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pitstop.data.SettingsRepository
import com.pitstop.drive.DriveUploader
import com.pitstop.drive.PendingDriveDao
import com.pitstop.drive.UploadProgress
import com.pitstop.drive.UploadProgressBus
import com.pitstop.http.CostPerMilePointDto
import com.pitstop.http.CostPerMileResponse
import com.pitstop.http.DtcDto
import com.pitstop.http.FillupDto
import com.pitstop.http.MonthlySpendPointDto
import com.pitstop.http.MonthlySpendResponse
import com.pitstop.http.NetworkFreshness
import com.pitstop.http.PitstopApi
import com.pitstop.http.TripDto
import com.pitstop.http.TripMergeRequest
import com.pitstop.log.LogBuffer
import com.pitstop.net.NetworkMonitor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Per-list state — generic over T so each subtab carries its own
 * loading / error / data without leaking shapes across.
 */
data class HistoryListState<T>(
    val data: List<T> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * Outcome of the most recent [HistoryViewModel.refresh] pass. Backs
 * the "Updated 14:03 · 187 trips · 2 new" line under the tab row —
 * without it a refresh that returned exactly what was already on
 * screen was indistinguishable from one that never ran.
 */
data class RefreshInfo(
    val atMs: Long,
    /** Trip ids present now that weren't in the previous page. The row
     *  counts themselves come from the live list state, not from here —
     *  this only carries what a snapshot can't reconstruct. */
    val newTrips: Int,
    /** At least one request in the pass was answered from the offline
     *  disk cache instead of the server, so the timestamp describes the
     *  attempt, not the data. */
    val fromCache: Boolean = false,
)

data class HistoryUiState(
    val trips: HistoryListState<TripDto> = HistoryListState(),
    /** The newest trips with no filter or other order applied: the 7-day
     *  totals and the 30-day average describe the driving, not whatever the
     *  list is narrowed to. */
    val recentTrips: List<TripDto> = emptyList(),
    val fillups: HistoryListState<FillupDto> = HistoryListState(),
    val dtcs: HistoryListState<DtcDto> = HistoryListState(),
    /** Backs the Fillups-tab stat strip. Both are best-effort — a
     *  failure leaves them null and the strip just hides those tiles
     *  rather than failing the whole tab. */
    val costPerMile: List<CostPerMilePointDto> = emptyList(),
    val monthlySpend: List<MonthlySpendPointDto> = emptyList(),
    /** Fuel tab "What you paid vs the market": the last 52 weeks of fillup
     *  $/gal against the EIA US weekly average. Null hides the card (no
     *  EIA data, or no priced fillup in the window). */
    val marketCompare: com.pitstop.domain.FuelCharts.MarketCompare? = null,
    /** Every EIA US week the server has (up to 520), oldest first — the
     *  fillup rows' "vs US avg" pills. Empty = no pills. */
    val eiaWeeks: List<com.pitstop.domain.FuelCharts.MarketWeek> = emptyList(),
    /** Null until the first pass completes. */
    val lastRefresh: RefreshInfo? = null,
    /** The vehicle these lists belong to (units, tank size, name). */
    val vehicle: com.pitstop.http.VehicleDto? = null,
    /** Range to empty for the Fuel hub header; null until computed. */
    val range: com.pitstop.domain.RangeEstimate? = null,
)

/** Sort orders for the Trips list (TRIPS-1). [param] is the server's
 *  `sort` value — the list is fetched in that order, so "longest" means
 *  the longest trips on record, not the longest of the 200 most recent.
 *  The same order is re-applied client-side (see [groupAndSortTrips]) so
 *  an older backend that ignores the param still reads correctly. */
enum class TripSortOrder(val label: String, val param: String) {
    RecentFirst("Most recent", "recent"),
    FurthestFirst("Longest distance", "distance"),
    LongestFirst("Longest duration", "duration"),
    FastestFirst("Fastest top speed", "top_speed"),
    HighestRpm("Highest RPM", "max_rpm"),
    MostFuel("Most fuel used", "fuel"),
}

/** Source filter for the Trips list; [param] is the server's `source`. */
enum class TripSourceFilter(val label: String, val param: String?) {
    All("All trips", null),
    Phone("Recorded by the phone", "phone_batch"),
    ManualMerge("Merged trips", "manual_merge"),
    Other("Other sources", "other"),
}

/** The Trips tab's two sub-tabs. Hoisted here (not `remember`ed in the
 *  screen) so Home and notification deep links can pick one before the tab
 *  shows. Fillups moved to the Fuel tab and trouble codes to Car → Codes. */
enum class HistorySubTab(val label: String) {
    Trips("Trips"),
    Map("Map"),
}

/** The Car tab's sub-sections. */
enum class CarSection(val label: String) {
    Live("Live"),
    Codes("Codes"),
    Service("Service"),
}

/** Which tab's NavHost a deep link is meant for. Every section host
 *  registers the same detail routes, so the target only decides where the
 *  detail is pushed (and what Back returns to). */
enum class SectionHostId { Trips, Fuel, Car }

/** A detail route a section NavHost should push once it is on screen. */
sealed interface HistoryDeepLink {
    val host: SectionHostId

    data class Dtc(val code: String, val vehicleId: String) : HistoryDeepLink {
        override val host get() = SectionHostId.Car
    }

    /** [edit] opens the trip with its tag / details sheet already up. */
    data class Trip(val id: String, val edit: Boolean = false) : HistoryDeepLink {
        override val host get() = SectionHostId.Trips
    }

    data class Fillup(val id: String) : HistoryDeepLink {
        override val host get() = SectionHostId.Fuel
    }
}

/** Quick trip-tag categories (stored in `trips.category`); Towing is the
 *  separate `is_towing` flag. "Errands" matches the trip editor's chip. */
val QUICK_TRIP_CATEGORIES = listOf("Commute", "Errands", "Road trip")

/** Trips hidden from the list while their delete sits in the Undo window. */
data class PendingTripDelete(val ids: Set<String>)

/** Sort orders for the Fillups list (FILLUPS-1). */
enum class FillupSortOrder(val label: String) {
    RecentFirst("Most recent"),
    HighestCost("Highest cost"),
    MostFuel("Most fuel"),
    BestMpg("Best economy"),
    HighestPpg("Highest price"),
}

/** Full / partial filter chip for fillups. */
enum class FillupFilter { All, Full, Partial }

/** Relative date bucket for group headers. */
enum class TripGroupKey(val label: String) {
    Today("Today"),
    Yesterday("Yesterday"),
    Past7Days("Past 7 days"),
    Past30Days("Past 30 days"),
    ThisYear("This year"),
    Older("Older"),
}

/** Cellular-confirm prompt before draining the queue on a metered
 *  network. Carries the queue depth so the dialog can show "Sync N
 *  drive(s) over cellular?" without an extra round-trip. */
data class SyncConfirmPrompt(
    val pendingCount: Int,
    val reason: String,
    /** Total size of the queued payload files; null until measured. */
    val payloadBytes: Long? = null,
)

/** Multi-select state for the Trips list — drives the merge-N-trips
 *  UX. When `mode` is true the trip cards toggle on tap instead of
 *  opening detail, and the selection action bar appears at the top of
 *  the list. Any two or more selections can be merged into one (a long
 *  drive the phone fragmented across BLE dropouts often needs 3+). */
data class TripSelection(
    val mode: Boolean = false,
    val ids: Set<String> = emptySet(),
)

/** Surfaced to the Trips list action bar while a manual merge is in
 *  flight (and briefly after) so the user gets feedback. */
sealed class MergeState {
    data object Idle : MergeState()
    data object InProgress : MergeState()
    data class Done(val keptTripId: String) : MergeState()
    data class Failed(val message: String) : MergeState()
}


@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val api: PitstopApi,
    private val settings: SettingsRepository,
    private val logBuffer: LogBuffer,
    private val pendingDao: PendingDriveDao,
    private val driveUploader: DriveUploader,
    private val uploadProgressBus: UploadProgressBus,
    private val networkFreshness: NetworkFreshness,
    private val networkMonitor: NetworkMonitor,
    private val activeVehicle: com.pitstop.data.ActiveVehicle,
    private val directory: com.pitstop.data.VehicleDirectory,
    private val rangeRepository: com.pitstop.data.RangeRepository,
    private val alerts: com.pitstop.notif.VehicleAlerts,
) : ViewModel() {

    private val _syncConfirm = MutableStateFlow<SyncConfirmPrompt?>(null)
    val syncConfirm: StateFlow<SyncConfirmPrompt?> = _syncConfirm.asStateFlow()

    private val _ui = MutableStateFlow(HistoryUiState())

    val ui: StateFlow<HistoryUiState> = _ui.asStateFlow()

    /**
     * Live upload state, straight off the process-wide bus. Not owned
     * by this ViewModel on purpose: a pass started here keeps reporting
     * after the History page is disposed, and a pass started anywhere
     * else (post-seal auto-kick, periodic worker, notification action)
     * shows up here without a second state machine to keep in step.
     */
    val uploadProgress: StateFlow<UploadProgress> = uploadProgressBus.state

    private val _tripSelection = MutableStateFlow(TripSelection())
    val tripSelection: StateFlow<TripSelection> = _tripSelection.asStateFlow()

    private val _mergeState = MutableStateFlow<MergeState>(MergeState.Idle)
    val mergeState: StateFlow<MergeState> = _mergeState.asStateFlow()

    /** Delete in its Undo window: the rows are hidden locally, nothing has
     *  been sent. Replaces the old "Delete N trips?" confirm dialog — an
     *  undo is the gentler guard and costs no extra tap on the happy path. */
    private val _pendingDelete = MutableStateFlow<PendingTripDelete?>(null)
    val pendingDelete: StateFlow<PendingTripDelete?> = _pendingDelete.asStateFlow()
    private var pendingDeleteJob: Job? = null

    /** One-shot user messages (merge done/failed, delete failed) for the
     *  screen's snackbar. */
    private val _messages = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: kotlinx.coroutines.flow.SharedFlow<String> = _messages

    private val _subTab = MutableStateFlow(HistorySubTab.Trips)
    val subTab: StateFlow<HistorySubTab> = _subTab.asStateFlow()
    fun selectSubTab(t: HistorySubTab) { _subTab.value = t }

    private val _pendingLink = MutableStateFlow<HistoryDeepLink?>(null)
    /** Consumed by HistoryScreen's NavHost, then cleared via [consumeLink]. */
    val pendingLink: StateFlow<HistoryDeepLink?> = _pendingLink.asStateFlow()

    private val _carSection = MutableStateFlow(CarSection.Live)
    val carSection: StateFlow<CarSection> = _carSection.asStateFlow()
    fun selectCarSection(s: CarSection) { _carSection.value = s }

    /** Home's attention strip / a notification: Car → Codes with that code's detail pushed. */
    fun openDtc(code: String, vehicleId: String) {
        _carSection.value = CarSection.Codes
        _pendingLink.value = HistoryDeepLink.Dtc(code, vehicleId)
    }

    /** Home's trip rows / the drive-summary notification: Trips with that trip pushed. */
    fun openTrip(id: String, edit: Boolean = false) {
        _subTab.value = HistorySubTab.Trips
        _pendingLink.value = HistoryDeepLink.Trip(id, edit)
    }

    fun openFillup(id: String) {
        _pendingLink.value = HistoryDeepLink.Fillup(id)
    }

    /** Trip whose quick-tag chips are showing (swipe on a Trips row). */
    private val _taggingTripId = MutableStateFlow<String?>(null)
    val taggingTripId: StateFlow<String?> = _taggingTripId.asStateFlow()
    fun toggleTagging(id: String) {
        _taggingTripId.value = if (_taggingTripId.value == id) null else id
    }

    /**
     * Quick tag from the Trips list — a category chip (tap the current one to
     * clear it) or the Towing flag. Optimistic: the row changes at once and
     * rolls back with a snackbar if the PATCH fails. Same endpoint and body
     * shape as the trip detail's Edit sheet (raw object so a clear is sent
     * as an explicit JSON null). Runs on this Activity-scoped ViewModel, so
     * a tab switch can't cancel it half-way.
     */
    fun tagTrip(id: String, category: String? = null, toggleTowing: Boolean = false) {
        val before = _ui.value.trips.data.firstOrNull { it.id == id } ?: return
        val body = kotlinx.serialization.json.buildJsonObject {
            if (toggleTowing) {
                put("is_towing", kotlinx.serialization.json.JsonPrimitive(!before.isTowing))
            } else {
                val next = if (before.category.equals(category, ignoreCase = true)) null else category
                put("category", kotlinx.serialization.json.JsonPrimitive(next))
            }
        }
        val after = if (toggleTowing) {
            before.copy(isTowing = !before.isTowing)
        } else {
            before.copy(category = if (before.category.equals(category, ignoreCase = true)) null else category)
        }
        replaceTrip(after)
        viewModelScope.launch {
            runCatching { api.patchTrip(id, body) }
                .onSuccess { logBuffer.info("trips: quick tag saved", mapOf("trip_id" to id)) }
                .onFailure { e ->
                    replaceTrip(before)
                    _messages.tryEmit("Couldn't tag the trip")
                    logBuffer.warn(
                        "trips: quick tag failed",
                        mapOf("trip_id" to id, "err" to (e.message ?: e::class.java.simpleName)),
                    )
                }
        }
    }

    private fun replaceTrip(t: TripDto) {
        _ui.update { st ->
            st.copy(trips = st.trips.copy(data = st.trips.data.map { if (it.id == t.id) t else it }))
        }
    }

    fun consumeLink() { _pendingLink.value = null }

    private val _tripSort = MutableStateFlow(TripSortOrder.RecentFirst)
    val tripSort: StateFlow<TripSortOrder> = _tripSort.asStateFlow()
    fun setTripSort(o: TripSortOrder) {
        if (_tripSort.value == o) return
        _tripSort.value = o
        refetchTrips()
    }

    private val _tripSourceFilter = MutableStateFlow(TripSourceFilter.All)
    val tripSourceFilter: StateFlow<TripSourceFilter> = _tripSourceFilter.asStateFlow()
    fun setTripSourceFilter(f: TripSourceFilter) {
        if (_tripSourceFilter.value == f) return
        _tripSourceFilter.value = f
        refetchTrips()
    }

    /** Show-only-towing chip (server `towing=true`). */
    private val _towingOnly = MutableStateFlow(false)
    val towingOnly: StateFlow<Boolean> = _towingOnly.asStateFlow()
    fun setTowingOnly(on: Boolean) {
        if (_towingOnly.value == on) return
        _towingOnly.value = on
        refetchTrips()
    }

    /** Vehicle UUID from the last successful refresh; lets a sort/filter
     *  change refetch just the trips page without re-resolving the slug. */
    private var resolvedVehicleId: String? = null
    private var tripsJob: Job? = null

    private suspend fun fetchTrips(vehicleId: String, cacheControl: String?): List<TripDto> =
        api.getTrips(
            vehicleId,
            // 200, not 30: the stat header aggregates a 14-day window, and at
            // ~9 trips/day 30 rows is barely three days — the totals would
            // silently under-report. Also gives the list more history.
            limit = 200,
            cacheControl = cacheControl,
            sort = _tripSort.value.param.takeIf { it != TripSortOrder.RecentFirst.param },
            source = _tripSourceFilter.value.param,
            towing = if (_towingOnly.value) true else null,
        )

    private fun plainTripList() = _tripSort.value == TripSortOrder.RecentFirst &&
        _tripSourceFilter.value == TripSourceFilter.All && !_towingOnly.value

    /** Re-query only the trips page after a sort / filter change. */
    private fun refetchTrips() {
        val vehicleId = resolvedVehicleId ?: run { refresh(); return }
        tripsJob?.cancel()
        tripsJob = viewModelScope.launch {
            _ui.update { it.copy(trips = it.trips.copy(loading = true, error = null)) }
            val plain = plainTripList()
            val result = runCatching { fetchTrips(vehicleId, null) }
            _ui.update {
                it.copy(
                    recentTrips = result.getOrNull()?.takeIf { plain } ?: it.recentTrips,
                    trips = HistoryListState(
                        data = result.getOrNull() ?: it.trips.data,
                        loading = false,
                        error = result.exceptionOrNull()?.let { e -> e.message ?: e::class.java.simpleName },
                    ),
                )
            }
        }
    }

    private val _fillupSort = MutableStateFlow(FillupSortOrder.RecentFirst)
    val fillupSort: StateFlow<FillupSortOrder> = _fillupSort.asStateFlow()
    fun setFillupSort(o: FillupSortOrder) { _fillupSort.value = o }

    private val _fillupFilter = MutableStateFlow(FillupFilter.All)
    val fillupFilter: StateFlow<FillupFilter> = _fillupFilter.asStateFlow()
    fun setFillupFilter(f: FillupFilter) { _fillupFilter.value = f }

    /**
     * Live count of unacked drives in the local queue (#117). Drives
     * accumulate when the phone can't reach the server; "Sync now"
     * kicks a worker. The badge surfaces in the History header so
     * the user always knows what's pending.
     */
    val pendingCount: StateFlow<Int> = pendingDao.observeUnackedCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    init {
        observeVehicle()
        observeUploads()
    }

    /**
     * The first emission is the initial load; a later one is the top-bar
     * vehicle switch — clear the lists (they belong to the other vehicle)
     * and fetch fresh.
     */
    private fun observeVehicle() {
        viewModelScope.launch {
            var last: String? = null
            activeVehicle.slug.collect { slug ->
                val switched = last != null && last != slug
                last = slug
                if (switched) {
                    resolvedVehicleId = null
                    _taggingTripId.value = null
                    _tripSelection.value = TripSelection()
                    _ui.value = HistoryUiState()
                }
                refresh(forceNetwork = switched)
            }
        }
    }

    /**
     * Pull the trip list forward when an upload pass actually lands
     * something. The uploaded drive becomes a trip row server-side on
     * the spot (POST /ingest/drive returns its trip id), so leaving the
     * list untouched meant the user watched "Synced 3 drives" scroll by
     * above a list that still showed none of them.
     */
    private fun observeUploads() {
        viewModelScope.launch {
            uploadProgressBus.state.collect { p ->
                if (p is UploadProgress.Finished && p.uploaded > 0) {
                    refresh(forceNetwork = true)
                }
            }
        }
    }

    /**
     * User tapped "Sync now". Hands off to [DriveUploader.requestDrain],
     * which runs the pass on the uploader's own process-lifetime scope
     * and reports through [uploadProgress]. Running it on
     * [viewModelScope] (the previous behaviour) meant swiping off the
     * History tab cancelled the upload mid-flight — the pager disposes
     * this page, taking the scope with it.
     *
     * This path explicitly represents user intent, so it ignores
     * manual-sync mode.
     */
    fun syncNow() {
        // Default entry point — gate on network class. Cellular gets a
        // confirmation dialog; WiFi / Ethernet go straight through.
        // The user's explicit "Sync anyway" from the dialog calls
        // confirmSync() which bypasses this check.
        if (uploadProgress.value is UploadProgress.Running) return
        if (_syncConfirm.value != null) return
        val pending = pendingCount.value
        when (networkMonitor.classify()) {
            NetworkMonitor.NetworkClass.Unmetered -> doDrain()
            NetworkMonitor.NetworkClass.Metered -> {
                val prompt = SyncConfirmPrompt(pendingCount = pending, reason = "cellular")
                _syncConfirm.value = prompt
                viewModelScope.launch {
                    val bytes = withContext(Dispatchers.IO) {
                        runCatching {
                            pendingDao.unackedPayloadFilePaths().sumOf { java.io.File(it).length() }
                        }.getOrNull()
                    }
                    if (bytes != null && _syncConfirm.value == prompt) {
                        _syncConfirm.value = prompt.copy(payloadBytes = bytes)
                    }
                }
                logBuffer.info(
                    "history: sync-now blocked, awaiting cellular confirm",
                    mapOf("pending" to pending),
                )
            }
            NetworkMonitor.NetworkClass.None -> {
                // No network at all. Still surface the prompt so the
                // user knows why nothing happened, but label it.
                _syncConfirm.value = SyncConfirmPrompt(
                    pendingCount = pending,
                    reason = "offline",
                )
                logBuffer.info(
                    "history: sync-now blocked, no network",
                    mapOf("pending" to pending),
                )
            }
        }
    }

    /** Called by the dialog's "Sync anyway" button — runs the drain
     *  regardless of network class. */
    fun confirmSync() {
        _syncConfirm.value = null
        doDrain()
    }

    /** Called by the dialog's Cancel / outside-tap. */
    fun cancelSyncConfirm() {
        _syncConfirm.value = null
    }

    /** Stop the pass in flight. The drive being sent stays queued —
     *  nothing is acked until the server answers — so cancelling costs
     *  only the bytes already on the wire. */
    fun cancelSync() {
        driveUploader.cancelDrain()
    }

    private fun doDrain() {
        if (uploadProgress.value is UploadProgress.Running) return
        logBuffer.info(
            "history: sync-now requested",
            mapOf("pending" to pendingCount.value),
        )
        driveUploader.requestDrain("history-sync-now")
    }

    /** Long-press on a trip card enters multi-select mode seeded with
     *  that trip (delegated to [toggleTripSelection]). From there the
     *  selection bar offers Delete (any ≥ 1) or Merge (any ≥ 2) — the
     *  same model as the web Trips view. */
    fun longPressTrip(tripId: String) = toggleTripSelection(tripId)

    /**
     * Contextual-bar Delete. Hides the selected trips immediately and opens
     * the Undo window; the DELETEs only go out when [commitPendingDelete]
     * runs (snackbar dismissed) or the safety timer lapses — whichever is
     * first. A second delete while one is pending commits the first.
     */
    fun deleteSelection() {
        val ids = _tripSelection.value.ids
        if (ids.isEmpty()) return
        commitPendingDelete()
        _pendingDelete.value = PendingTripDelete(ids)
        _tripSelection.value = TripSelection()
        pendingDeleteJob = viewModelScope.launch {
            delay(UNDO_WINDOW_MS)
            commitPendingDelete()
        }
    }

    /** Snackbar Undo: forget the pending delete; the rows reappear. */
    fun undoDelete() {
        pendingDeleteJob?.cancel()
        pendingDeleteJob = null
        _pendingDelete.value = null
    }

    /** Send the DELETEs for the pending set. Deletes are independent, so a
     *  single failure doesn't abort the rest — the snackbar reports it. */
    fun commitPendingDelete() {
        val pending = _pendingDelete.value ?: return
        pendingDeleteJob?.cancel()
        pendingDeleteJob = null
        val ids = pending.ids.toList()
        logBuffer.info(
            "trips delete requested",
            mapOf("count" to ids.size, "ids" to ids.joinToString(",")),
        )
        viewModelScope.launch {
            val failed = mutableListOf<String>()
            for (id in ids) {
                runCatching { api.deleteTrip(id) }.onFailure { t ->
                    failed.add(id)
                    logBuffer.warn(
                        "trip delete failed",
                        mapOf("err" to (t.message ?: t::class.java.simpleName), "id" to id),
                    )
                }
            }
            if (failed.isEmpty()) {
                logBuffer.info("trips delete accepted", mapOf("count" to ids.size))
            } else {
                _messages.tryEmit("${failed.size} of ${ids.size} not deleted")
            }
            // Refresh BEFORE clearing the hidden set, so the deleted rows
            // never flash back in between the DELETE and the new page.
            refresh(forceNetwork = true)
            refreshJob?.join()
            if (_pendingDelete.value == pending) _pendingDelete.value = null
        }
    }

    /** Toggle a trip in/out of the merge selection. First selection
     *  flips the list into selection mode. No cap — a fragmented long
     *  drive can need many legs merged at once (MERGE-N). */
    fun toggleTripSelection(tripId: String) {
        _tripSelection.update { sel ->
            if (tripId in sel.ids) {
                val newIds = sel.ids - tripId
                TripSelection(mode = newIds.isNotEmpty(), ids = newIds)
            } else {
                sel.copy(mode = true, ids = sel.ids + tripId)
            }
        }
    }

    fun exitTripSelection() {
        _tripSelection.value = TripSelection()
    }

    /** Fire POST /trips/{kept}/merge for every selected trip (MERGE-N).
     *  The server picks the earliest leg as the survivor regardless of
     *  which id anchors the path, so we just pass the first selected id
     *  and fold the rest in. Successful merge refreshes the list, drops
     *  selection mode, and briefly shows a Done banner. */
    fun mergeSelectedTrips() {
        val sel = _tripSelection.value
        if (sel.ids.size < 2) return
        if (_mergeState.value is MergeState.InProgress) return
        val ids = sel.ids.toList()
        val keep = ids[0]
        val others = ids.drop(1)
        _mergeState.value = MergeState.InProgress
        logBuffer.info(
            "trip merge requested",
            mapOf("keep" to keep, "others" to others.joinToString(","), "count" to ids.size),
        )
        viewModelScope.launch {
            runCatching { api.mergeTrips(keep, TripMergeRequest(otherTripIds = others)) }
                .onSuccess { merged ->
                    logBuffer.info("trip merge accepted", mapOf("kept" to merged.id))
                    _messages.tryEmit("Merged ${ids.size} trips")
                    _mergeState.value = MergeState.Done(merged.id)
                    _tripSelection.value = TripSelection()
                    refresh(forceNetwork = true)
                    delay(MERGE_DISMISS_MS)
                    if (_mergeState.value is MergeState.Done) _mergeState.value = MergeState.Idle
                }
                .onFailure { t ->
                    val msg = t.message ?: t::class.java.simpleName
                    logBuffer.warn("trip merge failed", mapOf("err" to msg))
                    _messages.tryEmit("Couldn't merge those trips")
                    _mergeState.value = MergeState.Failed(msg)
                    delay(MERGE_DISMISS_MS)
                    if (_mergeState.value is MergeState.Failed) _mergeState.value = MergeState.Idle
                }
        }
    }

    private companion object {
        const val MERGE_DISMISS_MS = 3_000L

        /** Longest the Undo window stays open if the snackbar never reports
         *  back (screen disposed). Just over a Long snackbar's 10 s. */
        const val UNDO_WINDOW_MS = 12_000L

        /** How old the loaded page may be before returning to the tab
         *  re-fetches it. Matches the OkHttp fresh window so a
         *  cache-served refresh can't be the thing that keeps firing. */
        const val STALE_AFTER_MS = 60_000L
    }

    /**
     * The in-flight refresh, if any. Pull-to-refresh, the post-upload
     * hook, merge/delete completion and the tab's on-appear staleness
     * check can all land at once; without this guard each one fanned
     * out five more requests and every completion flipped `loading`
     * independently, which read on screen as a spinner that restarted
     * itself indefinitely.
     */
    private var refreshJob: Job? = null

    /** Re-fetch only if the page is older than [STALE_AFTER_MS]. Called
     *  when the History tab becomes visible. */
    fun refreshIfStale() {
        val last = _ui.value.lastRefresh
        if (last != null && System.currentTimeMillis() - last.atMs < STALE_AFTER_MS) return
        refresh()
    }

    /**
     * Reload all three lists in parallel. Each list manages its own
     * loading + error state so a single failure doesn't blank the
     * others.
     *
     * [forceNetwork] adds `Cache-Control: no-cache`, which the explicit
     * user gestures and the post-upload hook need: OkHttp treats a GET
     * as fresh for 60 s, so a plain refetch right after an upload
     * replays the pre-upload list.
     */
    fun refresh(forceNetwork: Boolean = false) {
        val inFlight = refreshJob
        if (inFlight?.isActive == true) {
            if (!forceNetwork) {
                logBuffer.debug("history: refresh already in flight, ignoring")
                return
            }
            // An explicit gesture (or a just-completed upload / merge /
            // delete) supersedes a background pass rather than queuing
            // behind it. Cancel-and-replace keeps exactly one fan-out in
            // flight either way.
            inFlight.cancel()
        }
        val cacheControl = if (forceNetwork) "no-cache" else null
        refreshJob = viewModelScope.launch {
            // Flip loading up front, before the vehicles round-trip. It
            // used to be set only after that call returned, so a
            // pull-to-refresh released its spinner immediately and then
            // grew a second one seconds later.
            _ui.update {
                it.copy(
                    trips = it.trips.copy(loading = true, error = null),
                    fillups = it.fillups.copy(loading = true, error = null),
                    dtcs = it.dtcs.copy(loading = true, error = null),
                )
            }
            val secrets = settings.current()
            val slug = activeVehicle.current()
            val apiBaseUrl = secrets.settings.apiBaseUrl.trim()
            if (slug.isEmpty() || apiBaseUrl.isEmpty()) {
                _ui.update {
                    it.copy(
                        trips = it.trips.copy(loading = false, error = "Vehicle or server not set"),
                        fillups = it.fillups.copy(loading = false, error = "Vehicle or server not set"),
                        dtcs = it.dtcs.copy(loading = false, error = null),
                        lastRefresh = failedRefresh(),
                    )
                }
                return@launch
            }
            // Resolve slug → vehicle UUID once.
            val vehicles = runCatching { directory.refresh(cacheControl) }.getOrElse { exc ->
                logBuffer.warn(
                    "history: vehicles fetch failed",
                    mapOf("err" to (exc.message ?: exc::class.java.simpleName)),
                )
                _ui.update {
                    it.copy(
                        trips = it.trips.copy(loading = false, error = "Couldn't load vehicles"),
                        fillups = it.fillups.copy(loading = false, error = "Couldn't load vehicles"),
                        dtcs = it.dtcs.copy(loading = false, error = null),
                        lastRefresh = failedRefresh(),
                    )
                }
                return@launch
            }
            val vehicleId = vehicles.firstOrNull { it.slug == slug }?.id ?: run {
                logBuffer.warn("history: configured slug not found", mapOf("slug" to slug))
                // Clear loading so the pull-to-refresh spinner can't strand.
                _ui.update {
                    it.copy(
                        trips = it.trips.copy(loading = false, error = "Vehicle \"$slug\" not on server"),
                        fillups = it.fillups.copy(loading = false),
                        dtcs = it.dtcs.copy(loading = false),
                        lastRefresh = failedRefresh(),
                    )
                }
                return@launch
            }

            // Fan out — three independent fetches.
            val freshnessBefore = networkFreshness.snapshot()
            resolvedVehicleId = vehicleId
            val plain = plainTripList()
            val tripsDeferred = async {
                runCatching { fetchTrips(vehicleId, cacheControl) }
            }
            val fillupsDeferred = async {
                runCatching { api.getFillups(vehicleId, limit = 30, cacheControl = cacheControl) }
            }
            val dtcsDeferred = async {
                runCatching {
                    api.getDtcs(vehicleId, activeOnly = false, cacheControl = cacheControl)
                }
            }
            // Stat-strip inputs for the Fillups tab. Deliberately
            // best-effort: these feed a decorative header, so a failure
            // must not surface as a list error.
            val cpmDeferred = async {
                runCatching { api.getCostPerMile(vehicleId, cacheControl) }
            }
            val spendDeferred = async {
                runCatching { api.getMonthlySpend(vehicleId, cacheControl) }
            }
            // Paid-vs-market card: EIA's last 52 weeks + every fillup in
            // that window (the list fetch above stops at 30). Best-effort.
            val marketDeferred = async {
                runCatching {
                    coroutineScope {
                        // 520 weeks: the rows' pills reach back as far as the
                        // server has data; the chart uses the newest 52.
                        val eia = async { api.getEiaWeekly(region = "us", weeks = 520, cacheControl = cacheControl) }
                        val since = java.time.LocalDate.now().minusWeeks(54)
                        val fills = async {
                            api.getFillups(vehicleId, limit = 500, cacheControl = cacheControl, from = "${since}T00:00:00Z")
                        }
                        val points = eia.await().points
                        com.pitstop.domain.FuelCharts.marketCompare(
                            fills.await(),
                            com.pitstop.domain.FuelCharts.lastWeeks(points, 52),
                        ) to com.pitstop.domain.FuelCharts.marketWeeks(points)
                    }
                }
            }
            val (tripsResult, fillupsResult, dtcsResult, cpmResult, spendResult) = awaitAll(
                tripsDeferred, fillupsDeferred, dtcsDeferred, cpmDeferred, spendDeferred,
            )
            val vehicle = vehicles.firstOrNull { it.id == vehicleId }
            val market = marketDeferred.await()

            _ui.update { current ->
                @Suppress("UNCHECKED_CAST")
                val trips = (tripsResult as Result<List<TripDto>>)
                @Suppress("UNCHECKED_CAST")
                val fillups = (fillupsResult as Result<List<FillupDto>>)
                @Suppress("UNCHECKED_CAST")
                val dtcs = (dtcsResult as Result<List<DtcDto>>)
                @Suppress("UNCHECKED_CAST")
                val cpm = (cpmResult as Result<CostPerMileResponse>)
                @Suppress("UNCHECKED_CAST")
                val spend = (spendResult as Result<MonthlySpendResponse>)
                val tripRows = trips.getOrNull()
                // A failed fetch keeps the rows already on screen. The
                // old code substituted an empty list, so one flaky
                // request blanked a list the user was reading and left
                // only "Couldn't load" behind.
                val known = current.trips.data.mapTo(HashSet()) { it.id }
                current.copy(
                    vehicle = vehicle ?: current.vehicle,
                    recentTrips = tripRows?.takeIf { plain } ?: current.recentTrips,
                    costPerMile = cpm.getOrNull()?.points ?: current.costPerMile,
                    monthlySpend = spend.getOrNull()?.months ?: current.monthlySpend,
                    marketCompare = if (market.isSuccess) market.getOrNull()?.first else current.marketCompare,
                    eiaWeeks = market.getOrNull()?.second ?: current.eiaWeeks,
                    trips = HistoryListState(
                        data = tripRows ?: current.trips.data,
                        loading = false,
                        error = trips.exceptionOrNull()?.let { it.message ?: it::class.java.simpleName },
                    ),
                    fillups = HistoryListState(
                        data = fillups.getOrNull() ?: current.fillups.data,
                        loading = false,
                        error = fillups.exceptionOrNull()?.let { it.message ?: it::class.java.simpleName },
                    ),
                    dtcs = HistoryListState(
                        data = dtcs.getOrNull() ?: current.dtcs.data,
                        loading = false,
                        error = dtcs.exceptionOrNull()?.let { it.message ?: it::class.java.simpleName },
                    ),
                    lastRefresh = RefreshInfo(
                        atMs = System.currentTimeMillis(),
                        // Only meaningful once there's a previous page to
                        // diff against — otherwise a cold start would
                        // announce every trip in history as "new".
                        newTrips = if (current.lastRefresh == null || tripRows == null) 0
                        else tripRows.count { it.id !in known },
                        fromCache = networkFreshness.snapshot() != freshnessBefore,
                    ),
                )
            }
            if (vehicle != null) {
                // New-code notifications ride on data this pass already has.
                @Suppress("UNCHECKED_CAST")
                (dtcsResult as Result<List<DtcDto>>).getOrNull()?.let { all ->
                    runCatching { alerts.onActiveDtcs(vehicle, all.filter { it.clearedAt == null }) }
                }
                // Range for the Fuel hub header: cached basis unless stale.
                val basis = runCatching { rangeRepository.ensureBasis(vehicle) }.getOrNull()
                _ui.update {
                    it.copy(
                        range = com.pitstop.domain.RangeMath.estimate(
                            com.pitstop.domain.RangeMath.fuelSnapshot(vehicle),
                            basis,
                        ),
                    )
                }
            }
        }
    }

    /** Stamp for a pass that bailed before fetching anything. The
     *  per-list `error` is what tells the status line the attempt
     *  failed; this just moves the clock so the staleness gate doesn't
     *  retry on every recompose. */
    private fun failedRefresh() = RefreshInfo(
        atMs = System.currentTimeMillis(),
        newTrips = 0,
    )
}

// ── Trip-grouping helpers (TRIPS-1) ─────────────────────────────────

/** Relative-date bucket label for a trip's started_at.
 *
 *  Converts the ISO-8601 timestamp (always UTC on the wire) to the phone's
 *  local timezone before taking the date. Without this, a 7 PM CDT drive
 *  whose UTC timestamp rolls into the next day (00:25Z) would bucket as
 *  "Today" the morning after — surprising users who think of trips in
 *  local wall-clock time. */
fun bucketFor(
    startedAtIso: String,
    now: java.time.LocalDate = java.time.LocalDate.now(),
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
): TripGroupKey {
    val t = runCatching {
        java.time.OffsetDateTime.parse(startedAtIso)
            .atZoneSameInstant(zone)
            .toLocalDate()
    }.getOrNull() ?: return TripGroupKey.Older
    val daysAgo = java.time.temporal.ChronoUnit.DAYS.between(t, now)
    return when {
        daysAgo <= 0L -> TripGroupKey.Today
        daysAgo == 1L -> TripGroupKey.Yesterday
        daysAgo <= 7L -> TripGroupKey.Past7Days
        daysAgo <= 30L -> TripGroupKey.Past30Days
        t.year == now.year -> TripGroupKey.ThisYear
        else -> TripGroupKey.Older
    }
}

/** Apply filter + sort, then group by relative-date bucket. Returns
 *  the buckets in display order (Today first), each with its
 *  already-sorted items. Empty buckets are omitted. */
fun groupAndSortTrips(
    trips: List<com.pitstop.http.TripDto>,
    sort: TripSortOrder,
    filter: TripSourceFilter,
    towingOnly: Boolean = false,
    hidden: Set<String> = emptySet(),
): List<Pair<TripGroupKey, List<com.pitstop.http.TripDto>>> {
    val filtered = trips.filter { t ->
        t.id !in hidden && (!towingOnly || t.isTowing) && when (filter) {
            TripSourceFilter.All -> true
            TripSourceFilter.Phone -> t.source == "phone_batch"
            TripSourceFilter.ManualMerge -> t.source == "manual_merge"
            TripSourceFilter.Other -> t.source != "phone_batch" && t.source != "manual_merge"
        }
    }
    val comparator: Comparator<com.pitstop.http.TripDto> = when (sort) {
        TripSortOrder.RecentFirst -> compareByDescending { it.startedAt }
        TripSortOrder.FurthestFirst -> compareByDescending { it.distanceKm ?: 0.0 }
        TripSortOrder.FastestFirst -> compareByDescending { it.maxSpeedKph ?: 0.0 }
        TripSortOrder.LongestFirst -> compareByDescending { it.durationS ?: 0 }
        TripSortOrder.HighestRpm -> compareByDescending { it.maxRpm ?: 0.0 }
        TripSortOrder.MostFuel -> compareByDescending { it.fuelUsedL ?: 0.0 }
    }
    val byBucket = filtered.groupBy { bucketFor(it.startedAt) }
    return TripGroupKey.entries
        .mapNotNull { key ->
            val items = byBucket[key]?.sortedWith(comparator)
            if (items.isNullOrEmpty()) null else key to items
        }
}

// ── Fillup grouping helpers (FILLUPS-1) ─────────────────────────────

/** Reuses [TripGroupKey] buckets — both trips and fillups are
 *  relative-date-grouped the same way. */
fun groupAndSortFillups(
    fillups: List<com.pitstop.http.FillupDto>,
    sort: FillupSortOrder,
    filter: FillupFilter,
): List<Pair<TripGroupKey, List<com.pitstop.http.FillupDto>>> {
    val filtered = fillups.filter { f ->
        when (filter) {
            FillupFilter.All -> true
            FillupFilter.Full -> f.isFull
            FillupFilter.Partial -> !f.isFull
        }
    }
    val comparator: Comparator<com.pitstop.http.FillupDto> = when (sort) {
        FillupSortOrder.RecentFirst -> compareByDescending { it.fillupDate }
        FillupSortOrder.HighestCost -> compareByDescending { it.priceTotal ?: 0.0 }
        FillupSortOrder.MostFuel -> compareByDescending { it.fuelVolume ?: 0.0 }
        FillupSortOrder.BestMpg -> compareByDescending { it.mpg ?: 0.0 }
        FillupSortOrder.HighestPpg -> compareByDescending { it.pricePerUnit ?: 0.0 }
    }
    val byBucket = filtered.groupBy { bucketFor(it.fillupDate) }
    return TripGroupKey.entries
        .mapNotNull { key ->
            val items = byBucket[key]?.sortedWith(comparator)
            if (items.isNullOrEmpty()) null else key to items
        }
}
