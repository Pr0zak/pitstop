package com.pitstop.ui.vehicle

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pitstop.domain.DtcGuide
import com.pitstop.domain.DueState
import com.pitstop.domain.Maintenance
import com.pitstop.domain.MaintenancePreset
import com.pitstop.domain.ReminderItem
import com.pitstop.http.DtcDto
import com.pitstop.http.ExpenseDto
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import com.pitstop.domain.VehicleSignals
import com.pitstop.ui.components.EmptyState
import com.pitstop.ui.components.FlatRow
import com.pitstop.ui.components.OilLife
import com.pitstop.ui.components.OilLifeCard
import com.pitstop.ui.components.SectionHead
import com.pitstop.ui.components.severityColor
import com.pitstop.ui.components.severityIcon
import com.pitstop.ui.history.TripsSyncNote
import com.pitstop.ui.components.LoadErrorState
import com.pitstop.ui.components.PitstopTopAppBar
import com.pitstop.ui.components.is24HourClock
import com.pitstop.ui.components.rememberPitstopListState
import com.pitstop.ui.history.CarSection
import com.pitstop.ui.history.HistoryListState
import com.pitstop.ui.history.HistoryViewModel
import com.pitstop.ui.history.RefreshInfo
import com.pitstop.ui.history.SectionHost
import com.pitstop.ui.history.SectionHostId
import com.pitstop.ui.history.listStates
import com.pitstop.ui.insights.InsightsEntryRow
import com.pitstop.ui.insights.InsightsViewModel
import com.pitstop.ui.live.LiveScreen
import com.pitstop.ui.theme.LocalUnitSystem
import com.pitstop.ui.theme.ext
import com.pitstop.util.DateLabel
import com.pitstop.util.UnitFormat
import com.pitstop.util.requireActivity
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * The Car tab: Live (the existing Live screen, every tile kept), Codes (the
 * trouble-code list with plain-language severity) and Service (reminders,
 * presets, history). Landscape on Live is still the full-screen drive mode.
 */
@Composable
fun CarScreen(
    onOpenBridgeStatus: () -> Unit,
    historyVm: HistoryViewModel = hiltViewModel(LocalContext.current.requireActivity()),
) {
    SectionHost(SectionHostId.Car, historyVm) { nav ->
        val section by historyVm.carSection.collectAsStateWithLifecycle()
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape && section == CarSection.Live) {
            // Drive mode owns the whole screen, as the Live tab always did.
            LiveScreen(onOpenBridgeStatus = onOpenBridgeStatus)
            return@SectionHost
        }
        val serviceVm: ServiceViewModel = hiltViewModel(LocalContext.current.requireActivity())
        val ui by historyVm.ui.collectAsStateWithLifecycle()
        val service by serviceVm.ui.collectAsStateWithLifecycle()
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(Unit) { serviceVm.messages.collect { snackbar.showSnackbar(it) } }
        LaunchedEffect(section) {
            when (section) {
                CarSection.Codes -> historyVm.refreshIfStale()
                CarSection.Service -> serviceVm.refreshIfStale()
                CarSection.Live -> Unit
            }
        }
        val insightsVm: InsightsViewModel = hiltViewModel(LocalContext.current.requireActivity())
        val insights by insightsVm.ui.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) { insightsVm.refreshIfStale() }
        CarContent(
            section = section,
            onSection = historyVm::selectCarSection,
            snackbarHostState = snackbar,
            insightsEntry = { InsightsEntryRow(insights, onOpen = nav.openInsights) },
            live = { LiveScreen(onOpenBridgeStatus = onOpenBridgeStatus, showTopBar = false) },
            codes = {
                CodesList(
                    state = ui.dtcs,
                    lastRefresh = ui.lastRefresh,
                    onRefresh = { historyVm.refresh(forceNetwork = true) },
                    onOpen = nav.openDtc,
                )
            },
            service = {
                ServiceContent(
                    ui = service,
                    onRefresh = { serviceVm.load(force = true) },
                    onAskDone = serviceVm::askDone,
                    onMarkDone = serviceVm::markDone,
                    onAskPreset = serviceVm::askPreset,
                    onConfirmPreset = serviceVm::confirmPreset,
                )
            },
        )
    }
}

/** Stateless Car shell: shared top bar, section tabs, the section's body. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CarContent(
    section: CarSection,
    onSection: (CarSection) -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    live: @Composable () -> Unit = {},
    codes: @Composable () -> Unit = {},
    service: @Composable () -> Unit = {},
    /** The way into Car → Insights, under the section tabs. Empty = hidden. */
    insightsEntry: (@Composable () -> Unit)? = null,
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { PitstopTopAppBar() },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            SecondaryTabRow(
                selectedTabIndex = section.ordinal,
                containerColor = MaterialTheme.colorScheme.background,
                divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) },
            ) {
                for (s in CarSection.entries) {
                    Tab(
                        selected = s == section,
                        onClick = { onSection(s) },
                        selectedContentColor = MaterialTheme.colorScheme.onSurface,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        text = { Text(s.label, style = MaterialTheme.typography.titleMedium) },
                    )
                }
            }
            insightsEntry?.invoke()
            Box(Modifier.weight(1f)) {
                when (section) {
                    CarSection.Live -> live()
                    CarSection.Codes -> codes()
                    CarSection.Service -> service()
                }
            }
        }
    }
}

// ── Codes ────────────────────────────────────────────────────────────

/** Active codes worst first, then newest; cleared ones newest first. */
internal fun splitCodes(codes: List<DtcDto>): Pair<List<DtcDto>, List<DtcDto>> {
    val (active, cleared) = codes.partition { it.clearedAt == null }
    return active.sortedWith(
        compareBy<DtcDto> { DtcGuide.lookup(it.code, it.description).severity.ordinal }.thenByDescending { it.seenAt },
    ) to cleared.sortedByDescending { it.seenAt }
}

/** Trouble codes: the most urgent active one large, the rest as rows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CodesList(
    state: HistoryListState<DtcDto>,
    lastRefresh: RefreshInfo?,
    onRefresh: () -> Unit,
    onOpen: (code: String, vehicleId: String) -> Unit,
) {
    val is24h = is24HourClock()
    val (active, cleared) = remember(state.data) { splitCodes(state.data) }
    PullToRefreshBox(
        isRefreshing = state.loading && state.data.isNotEmpty(),
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            state = rememberPitstopListState(),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "note") {
                TripsSyncNote(lastRefresh, failed = state.error != null, pendingDrives = 0, syncing = false, onSync = {})
            }
            listStates(
                loading = state.loading,
                error = state.error,
                empty = state.data.isEmpty(),
                filteredEmpty = false,
                what = "trouble codes",
                emptyIcon = Icons.Outlined.CheckCircle,
                emptyTitle = "No trouble codes",
                emptyBody = "No codes in the last year.",
                onRetry = onRefresh,
            )
            if (active.isEmpty() && cleared.isNotEmpty()) {
                item(key = "none-active") {
                    FlatRow(Icons.Outlined.CheckCircle, "No active codes", detail = null, tint = MaterialTheme.ext.good)
                }
            }
            active.firstOrNull()?.let { dtc ->
                item(key = dtc.id) { ActiveCode(dtc, is24h, onOpen = { onOpen(dtc.code, dtc.vehicleId) }) }
            }
            if (active.size > 1) {
                item(key = "also-head") { SectionHead("Also active", Modifier.padding(top = 6.dp)) }
                items(active.drop(1), key = { it.id }) { dtc ->
                    val guide = DtcGuide.lookup(dtc.code, dtc.description)
                    CodeRow(
                        dtc, guide.title, severityIcon(guide.severity), severityColor(guide.severity),
                        "${guide.severity.label}, since ${seenAt(dtc, is24h)}",
                        onOpen,
                    )
                }
            }
            if (cleared.isNotEmpty()) {
                item(key = "cleared-head") { SectionHead("Cleared", Modifier.padding(top = 6.dp)) }
                items(cleared, key = { it.id }) { dtc ->
                    CodeRow(
                        dtc, DtcGuide.lookup(dtc.code, dtc.description).title, Icons.Outlined.CheckCircle, MaterialTheme.ext.good,
                        "Seen ${seenAt(dtc, is24h)}",
                        onOpen,
                    )
                }
            }
            if (active.isNotEmpty()) {
                item(key = "disclaimer") {
                    HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        DtcGuide.DISCLAIMER,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                    )
                }
            }
        }
    }
}

/** "Yesterday" and a title's first word lose their capital in mid-sentence; "EVAP" and "Mon" keep theirs. */
internal fun midSentence(text: String): String {
    val first = text.substringBefore(' ')
    val keep = first.length < 2 || first[1].isUpperCase() || first in KEEP_CAPITAL
    return if (keep) text else text.replaceFirstChar(Char::lowercase)
}

private val KEEP_CAPITAL = setOf(
    "Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun",
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)

private fun seenAt(dtc: DtcDto, is24h: Boolean): String =
    midSentence(DateLabel.list(dtc.seenAt, withTime = true, grouped = false, is24h = is24h))

/** The code to look at first: what it is and whether the car can be driven, in plain words. */
@Composable
private fun ActiveCode(dtc: DtcDto, is24h: Boolean, onOpen: () -> Unit) {
    val guide = remember(dtc.code, dtc.description) { DtcGuide.lookup(dtc.code, dtc.description) }
    val color = severityColor(guide.severity)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Show details", onClick = onOpen)
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(severityIcon(guide.severity), contentDescription = null, tint = color, modifier = Modifier.size(34.dp))
            Column {
                Text(dtc.code, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "${guide.severity.label}, active since ${seenAt(dtc, is24h)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = color,
                )
            }
        }
        Text(guide.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 6.dp))
        Text(guide.safeToDrive, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            Modifier.heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Show details", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun CodeRow(
    dtc: DtcDto,
    title: String,
    icon: ImageVector,
    tint: Color,
    detail: String,
    onOpen: (code: String, vehicleId: String) -> Unit,
) = FlatRow(
    icon = icon,
    title = "${dtc.code}, ${midSentence(title)}",
    detail = detail,
    tint = tint,
    onClickLabel = "Show details",
    onClick = { onOpen(dtc.code, dtc.vehicleId) },
) {
    Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// ── Service ──────────────────────────────────────────────────────────

/** Reminders, the Scheduled list, presets when empty, and service history. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ServiceContent(
    ui: ServiceUi,
    onRefresh: () -> Unit = {},
    onAskDone: (String?) -> Unit = {},
    onMarkDone: (ReminderItem) -> Unit = {},
    onAskPreset: (MaintenancePreset?) -> Unit = {},
    onConfirmPreset: () -> Unit = {},
) {
    val system = LocalUnitSystem.current
    var showAll by rememberSaveable { mutableStateOf(false) }
    val dist: (Double?) -> String = { v -> vehicleDistance(v, ui.distInMiles, system) }
    PullToRefreshBox(
        isRefreshing = ui.loading && ui.vehicle != null,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = 4.dp, bottom = 24.dp),
        ) {
            when {
                ui.loading && ui.vehicle == null -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                ui.error != null && ui.reminders.isEmpty() -> LoadErrorState(what = "service reminders", onRetry = onRefresh)
            }

            // Maintenance Minder oil life, from vehicle_state.latest. The car
            // asking for an oil change comes before everything else here.
            val oil = ui.vehicle?.latest?.get(VehicleSignals.OIL_LIFE)?.let { e ->
                val at = DateLabel.epochMs(e.time)
                e.valueNum?.let { pct -> at?.let { OilLife(pct, it) } }
            }
            val oilDue = oil != null && VehicleSignals.oilLifeStatus(oil.pct).let {
                it == VehicleSignals.OilStatus.DUE_NOW || it == VehicleSignals.OilStatus.DUE_SOON
            }
            if (oil != null && oilDue) OilSection(oil)

            ui.stale?.let { st ->
                FlatRow(
                    Icons.Outlined.WarningAmber,
                    "Last service " + (st.behind?.let { "${dist(it)} ago " } ?: "") + "(${monthYear(st.lastDate)})",
                    detail = null,
                    tint = MaterialTheme.ext.warn,
                )
            }

            val reminders = remember(ui.reminders, ui.progress, ui.distInMiles) {
                byUrgency(ui.reminders, ui.progress, ui.distInMiles)
            }
            // The first is always open; another opens on a tap, or while its
            // "Mark done" waits for an answer.
            var opened by rememberSaveable { mutableStateOf<String?>(null) }
            val block: @Composable (ReminderItem) -> Unit = { r ->
                ReminderBlock(
                    item = r,
                    state = Maintenance.dueState(r, ui.distInMiles),
                    progress = ui.progress[r.expenseId],
                    dist = dist,
                    confirming = ui.confirmingDoneId == r.expenseId,
                    busy = ui.busyId == r.expenseId,
                    onAsk = { onAskDone(r.expenseId) },
                    onCancel = { onAskDone(null) },
                    onConfirm = { onMarkDone(r) },
                )
            }
            reminders.firstOrNull()?.let {
                if (oilDue || ui.stale != null) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                block(it)
            }
            if (oil != null && !oilDue) {
                if (reminders.isNotEmpty()) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                OilSection(oil)
            }

            val later = reminders.drop(1)
            if (later.isNotEmpty() || ui.scheduled.isNotEmpty()) {
                SectionHead(if (reminders.isEmpty()) "Scheduled" else "Later")
                for (r in later) {
                    val open = opened == r.expenseId || ui.confirmingDoneId == r.expenseId
                    if (open) {
                        block(r)
                    } else {
                        val state = Maintenance.dueState(r, ui.distInMiles)
                        FlatRow(
                            Icons.Outlined.Build,
                            r.title,
                            detail = if (state == DueState.Ok) dueLine(r, dist) else dueWord(state),
                            detailColor = dueColor(state, quiet = true),
                            onClickLabel = "Show",
                            onClick = { opened = r.expenseId },
                        ) { deltaLabel(r, dist)?.let { RowEnd(it) } }
                    }
                }
                for (e in ui.scheduled) {
                    FlatRow(Icons.Outlined.Schedule, e.title ?: "Service", detail = everyLabel(e, dist)) {
                        RowEnd(remindLabel(e, dist))
                    }
                }
            }

            if (ui.showPresets) {
                SectionHead("No active service reminders")
                Text(
                    "Start one from today's odometer" + (ui.currentOdo?.let { " (${dist(it)})" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
                )
                for (p in Maintenance.PRESETS) {
                    if (ui.pendingPreset == p) {
                        val interval = if (ui.distInMiles) p.miles else p.km
                        ConfirmBlock(
                            text = "${p.title} every ${presetInterval(p, ui.distInMiles, system)}" +
                                (ui.currentOdo?.let { ", first due ${dist(it + interval)}" } ?: ""),
                            action = if (ui.presetBusy) "Creating…" else "Create reminder",
                            enabled = !ui.presetBusy,
                            onCancel = { onAskPreset(null) },
                            onConfirm = onConfirmPreset,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        )
                    } else {
                        FlatRow(
                            Icons.Filled.Add,
                            p.title,
                            detail = "every ${presetInterval(p, ui.distInMiles, system)}",
                            tint = MaterialTheme.colorScheme.primary,
                            onClickLabel = "Start this reminder",
                            onClick = if (ui.presetBusy) null else ({ onAskPreset(p) }),
                        )
                    }
                }
            }

            SectionHead("Done", Modifier.padding(top = 6.dp))
            if (ui.history.isEmpty() && !ui.loading) {
                EmptyState(
                    icon = Icons.Outlined.Build,
                    title = "No services logged yet",
                    body = "Services from the web or Fuelio appear here.",
                )
            } else {
                for (e in if (showAll) ui.history else ui.history.take(10)) HistoryRow(e, ui.categories, dist)
                if (ui.history.size > 10) {
                    TextButton(onClick = { showAll = !showAll }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(if (showAll) "Show fewer" else "Show all ${ui.history.size}")
                    }
                }
            }
        }
    }
}

/** Overdue first, then due soon, then the rest; within each, the most used-up interval first. */
internal fun byUrgency(items: List<ReminderItem>, progress: Map<String, Double?>, distInMiles: Boolean): List<ReminderItem> =
    items.sortedWith(
        compareByDescending<ReminderItem> { Maintenance.dueState(it, distInMiles).ordinal }
            .thenByDescending { progress[it.expenseId] ?: -1.0 },
    )

private fun dueWord(state: DueState): String = when (state) {
    DueState.Overdue -> "Overdue"
    DueState.DueSoon -> "Due soon"
    DueState.Ok -> "Not due yet"
}

@Composable
private fun dueColor(state: DueState, quiet: Boolean = false): Color = when (state) {
    DueState.Overdue -> MaterialTheme.ext.bad
    DueState.DueSoon -> MaterialTheme.ext.warn
    DueState.Ok -> if (quiet) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.ext.good
}

@Composable
private fun RowEnd(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    textAlign = TextAlign.End,
    modifier = Modifier.widthIn(max = 150.dp),
)

@Composable
private fun OilSection(oil: OilLife) = OilLifeCard(
    oil,
    nowMs = System.currentTimeMillis(),
    modifier = Modifier.padding(horizontal = 4.dp),
    containerColor = Color.Transparent,
)

/** One reminder in full: what, how much is left, how far through the interval, and "Mark done". */
@Composable
private fun ReminderBlock(
    item: ReminderItem,
    state: DueState,
    progress: Double?,
    dist: (Double?) -> String,
    confirming: Boolean,
    busy: Boolean,
    onAsk: () -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val color = dueColor(state)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.headlineSmall)
                Text(dueWord(state), style = MaterialTheme.typography.bodyLarge, color = color)
            }
            remaining(item, dist)?.let { (number, unit) ->
                Row {
                    Text(
                        number,
                        style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        color = color,
                        maxLines = 1,
                        modifier = Modifier.alignByBaseline(),
                    )
                    Text(
                        " $unit",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
            }
        }
        DueBar(fraction = progress ?: if (state == DueState.Overdue) 1.0 else null, color = color)
        if (confirming) {
            ConfirmBlock(
                "Log it done today at the current odometer and schedule the next?",
                action = "Mark done",
                enabled = true,
                onCancel = onCancel,
                onConfirm = onConfirm,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    dueLine(item, dist).orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onAsk,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    colors = com.pitstop.ui.theme.accentButtonColors(),
                    modifier = Modifier.heightIn(min = 46.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.size(6.dp))
                    Text("Mark done")
                }
            }
        }
    }
}

/** A question with Cancel and one action, in place. */
@Composable
private fun ConfirmBlock(
    text: String,
    action: String,
    enabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
            TextButton(onClick = onCancel, enabled = enabled) { Text("Cancel") }
            Button(
                onClick = onConfirm,
                enabled = enabled,
                shape = RoundedCornerShape(14.dp),
                colors = com.pitstop.ui.theme.accentButtonColors(),
            ) { Text(action) }
        }
    }
}

/** Interval-used bar; an unknown start shows an empty track, not a guess. */
@Composable
private fun DueBar(fraction: Double?, color: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (fraction != null) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.toFloat().coerceIn(0.02f, 1f))
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(color),
            )
        }
    }
}

@Composable
private fun HistoryRow(e: ExpenseDto, categories: Map<Int, String>, dist: (Double?) -> String) = FlatRow(
    icon = Icons.Outlined.Build,
    title = e.title ?: "Service",
    detail = listOfNotNull(
        shortDate(e.expenseDate),
        e.odo?.takeIf { it > 0 }?.let { dist(it) }, // 0 = no odometer (Fuelio): omit, never "0 mi"
        e.costTypeId?.let { categories[it] },
        "reminder start".takeIf { Maintenance.isPresetAnchor(e) },
    ).joinToString(", "),
) { Text(Maintenance.costText(e), style = MaterialTheme.typography.bodyLarge) }

/** A distance stored in the vehicle's unit, shown in the user's. */
internal fun vehicleDistance(v: Double?, distInMiles: Boolean, system: String): String {
    val q = if (distInMiles) UnitFormat.Quantity.DistanceMi else UnitFormat.Quantity.DistanceKm
    val n = q.number(v, system, 0)
    if (n == "—") return n
    val grouped = n.toDoubleOrNull()?.let { "%,.0f".format(it) } ?: n
    return "$grouped ${q.unit(system)}"
}

private fun presetInterval(p: MaintenancePreset, distInMiles: Boolean, system: String): String {
    val every = vehicleDistance(if (distInMiles) p.miles else p.km, distInMiles, system)
    return if (p.months != null) "$every or ${p.months} months" else every
}

private fun deltaLabel(r: ReminderItem, dist: (Double?) -> String): String? = listOfNotNull(
    r.distanceRemaining?.let { if (it >= 0) "${dist(it)} left" else "${dist(-it)} over" },
    r.daysRemaining?.let { if (it >= 0) "$it d left" else "${-it} d over" },
).joinToString(", ").ifEmpty { null }

/** The big figure: "120" and "mi left"; in days when the reminder has no distance. */
private fun remaining(r: ReminderItem, dist: (Double?) -> String): Pair<String, String>? {
    r.distanceRemaining?.let { v ->
        val parts = dist(kotlin.math.abs(v)).split(' ', limit = 2)
        return parts[0] to listOfNotNull(parts.getOrNull(1), if (v >= 0) "left" else "over").joinToString(" ")
    }
    return r.daysRemaining?.let { d ->
        "${kotlin.math.abs(d)}" to "day${if (kotlin.math.abs(d) == 1) "" else "s"} ${if (d >= 0) "left" else "over"}"
    }
}

/** "Due at 76,820 mi or Oct 15". */
private fun dueLine(r: ReminderItem, dist: (Double?) -> String): String? =
    listOfNotNull(r.remindOdo?.let { "at ${dist(it)}" }, r.remindDate?.let { shortDate(it) })
        .takeIf { it.isNotEmpty() }?.let { "Due " + it.joinToString(" or ") }

private fun everyLabel(e: ExpenseDto, dist: (Double?) -> String): String? {
    val parts = listOfNotNull(
        e.repeatOdo?.takeIf { it > 0 }?.let { dist(it) },
        e.repeatMonths?.takeIf { it > 0 }?.let { "${it.toInt()} months" },
    )
    return if (parts.isEmpty()) null else "every " + parts.joinToString(" or ")
}

private fun remindLabel(e: ExpenseDto, dist: (Double?) -> String): String = listOfNotNull(
    e.remindOdo?.takeIf { it > 0 }?.let { "due at ${dist(it)}" },
    e.remindDate?.takeIf { it >= e.expenseDate.take(10) }?.let { shortDate(it) },
).joinToString(" or ")

private fun shortDate(iso: String): String {
    val d = runCatching { LocalDate.parse(iso.take(10)) }.getOrNull() ?: return iso
    val pattern = if (d.year == LocalDate.now().year) "MMM d" else "MMM d, yyyy"
    return d.format(DateTimeFormatter.ofPattern(pattern))
}

private fun monthYear(iso: String): String =
    runCatching { LocalDate.parse(iso.take(10)).format(DateTimeFormatter.ofPattern("MMM yyyy")) }.getOrDefault(iso)
