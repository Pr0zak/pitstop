package com.pitstop.ui.status

import com.pitstop.http.InsightCardDto
import com.pitstop.ui.insights.InsightsUi
import com.pitstop.ui.insights.criticalInsights
import com.pitstop.ui.insights.watchInsightCount
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Speed
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Navigation
import androidx.compose.material.icons.outlined.OilBarrel
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.vector.ImageVector
import com.pitstop.ui.components.LocalAppBarHost
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pitstop.domain.CarArt
import com.pitstop.domain.DriveSummary
import com.pitstop.domain.DtcGuide
import com.pitstop.domain.DueState
import com.pitstop.domain.Maintenance
import com.pitstop.domain.Parked
import com.pitstop.domain.ParkedSpot
import com.pitstop.domain.RangeEstimate
import com.pitstop.domain.ReminderItem
import com.pitstop.drive.UploadProgress
import com.pitstop.http.DtcDto
import com.pitstop.ui.components.CostPerMileCard
import com.pitstop.ui.components.HeroCardData
import com.pitstop.ui.components.MonthlySpendCard
import com.pitstop.ui.components.MpgLifetimeCard
import com.pitstop.ui.components.MpgYearChart
import com.pitstop.ui.components.PitstopTopAppBar
import com.pitstop.ui.components.FuelBar
import com.pitstop.ui.components.RangeFormat
import com.pitstop.ui.components.TrendPage
import com.pitstop.ui.components.TrendsCarousel
import com.pitstop.ui.components.SpendYoyChart
import com.pitstop.ui.components.BackToTopButton
import com.pitstop.ui.components.rememberBackToTopVisible
import com.pitstop.ui.components.rememberReducedMotion
import com.pitstop.ui.components.scrollToTop
import com.pitstop.ui.fuel.MarketPriceCard
import com.pitstop.ui.fuel.TankMpgCard
import com.pitstop.domain.RouteShape
import com.pitstop.domain.VehicleSignals
import com.pitstop.ui.components.UploadStatusCard
import com.pitstop.ui.components.is24HourClock
import com.pitstop.ui.theme.LocalUnitSystem
import com.pitstop.ui.theme.ext
import com.pitstop.util.DateLabel
import com.pitstop.util.UnitFormat
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Home — the car at a glance. Top to bottom:
 *   1. Finish-setup / pair CTA (only while setup is incomplete)
 *   2. Range to empty, big, with the fuel bar
 *   3. The car from above with its four tires ([HomeCarPanel])
 *   4. One lighter sheet, its sections split by hairlines instead of boxes:
 *      Needs attention (codes, service due, red insights; the one place for
 *      warnings), Last drive, Parked, oil life, three key numbers, Trends,
 *      the fuel charts and "Open Live"
 *
 * The bridge card moved behind the top-bar logging chip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(
    viewModel: StatusViewModel = hiltViewModel(),
    onOpenHistory: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenDtc: (code: String, vehicleId: String) -> Unit = { _, _ -> },
    onOpenTrip: (id: String) -> Unit = {},
    onOpenService: () -> Unit = {},
    onOpenMpgHistory: () -> Unit = {},
    onOpenFuel: () -> Unit = {},
    onOpenFillup: (String) -> Unit = {},
    onWicanAction: () -> Unit = onOpenSettings,
    /** Tapping the Tires card: the Tire detail screen. */
    onOpenTires: () -> Unit = {},
    /** Insights state (HomeSection supplies it); red findings join Needs attention. */
    insights: InsightsUi? = null,
    /** Open Insights, scrolled to one finding (null = the top). */
    onOpenInsight: (String?) -> Unit = {},
    /** The native Live screen (Car tab → Live). */
    onOpenLive: () -> Unit = {},
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val uploadProgress by viewModel.uploadProgress.collectAsStateWithLifecycle()
    val pendingDrives by viewModel.pendingDriveCount.collectAsStateWithLifecycle()
    val pairCardCompact by viewModel.pairCardCompact.collectAsStateWithLifecycle()
    val context = LocalContext.current
    StatusContent(
        ui = ui,
        uploadProgress = uploadProgress,
        pendingDrives = pendingDrives,
        onRefresh = { viewModel.refreshHomeData().join() },
        onSync = { viewModel.syncNow() },
        onCancelSync = { viewModel.cancelSync() },
        onOpenHistory = onOpenHistory,
        onOpenSettings = onOpenSettings,
        onOpenDtc = onOpenDtc,
        onOpenTrip = onOpenTrip,
        onOpenService = onOpenService,
        onOpenMpgHistory = onOpenMpgHistory,
        onOpenFuel = onOpenFuel,
        onOpenFillup = onOpenFillup,
        onNavigate = { spot -> navigateTo(context, spot) },
        onWicanAction = onWicanAction,
        onOpenTires = onOpenTires,
        pairCardCompact = pairCardCompact,
        onPairCardShown = viewModel::onPairCardShown,
        onCollapsePairCard = viewModel::collapsePairCard,
        insights = insights,
        onOpenInsight = onOpenInsight,
        onOpenLive = onOpenLive,
    )
}

/** Hand the parking spot to a maps app; fall back to a browser map. */
internal fun navigateTo(context: Context, spot: ParkedSpot) {
    val geo = Intent(Intent.ACTION_VIEW, Parked.geoUri(spot).toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(geo)
    } catch (_: ActivityNotFoundException) {
        runCatching {
            context.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    "https://www.openstreetmap.org/?mlat=${spot.lat}&mlon=${spot.lon}#map=18/${spot.lat}/${spot.lon}".toUri(),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/** Stateless body of [StatusScreen], split out so screenshot tests can render it from fixtures. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StatusContent(
    ui: StatusUiState,
    uploadProgress: UploadProgress,
    pendingDrives: Int,
    onRefresh: suspend () -> Unit,
    onSync: () -> Unit,
    onCancelSync: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDtc: (code: String, vehicleId: String) -> Unit = { _, _ -> },
    onOpenTrip: (id: String) -> Unit = {},
    onOpenService: () -> Unit = {},
    onOpenMpgHistory: () -> Unit = {},
    onOpenFuel: () -> Unit = {},
    onOpenFillup: (String) -> Unit = {},
    onNavigate: (ParkedSpot) -> Unit = {},
    /** Settings, on the WiCAN card, running its primary action. */
    onWicanAction: () -> Unit = onOpenSettings,
    onOpenTires: () -> Unit = {},
    nowMs: Long = System.currentTimeMillis(),
    pairCardCompact: Boolean = false,
    onPairCardShown: () -> Unit = {},
    onCollapsePairCard: () -> Unit = {},
    insights: InsightsUi? = null,
    onOpenInsight: (String?) -> Unit = {},
    onOpenLive: () -> Unit = {},
) {
    val context = LocalContext.current
    val refreshing = remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val system = LocalUnitSystem.current
    val scroll = rememberScrollState()
    val reduceMotion = rememberReducedMotion()

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        topBar = { PitstopTopAppBar() },
        floatingActionButton = {
            BackToTopButton(
                visible = rememberBackToTopVisible(scroll),
                onClick = { coroutineScope.launch { scroll.scrollToTop(reduceMotion) } },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing.value,
            onRefresh = {
                refreshing.value = true
                coroutineScope.launch {
                    // Await actual completion so the spinner dismisses when
                    // data lands, not after a fixed delay.
                    onRefresh()
                    refreshing.value = false
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll),
            ) {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Fresh install (no server/vehicle) or auto-start without a
                    // paired WiCAN → the setup CTA stays on Home.
                    if (!ui.configured) {
                        val serverIncomplete = !ui.hasServer || !ui.hasVehicle
                        if (!serverIncomplete && pairCardCompact) {
                            // The top bar's status is the persistent reminder; after
                            // the first visit this is one line.
                            WicanLine(state = ui.wican, onAction = onWicanAction)
                        } else {
                            if (!serverIncomplete) LaunchedEffect(Unit) { onPairCardShown() }
                            SetupPromptCard(
                                hasServer = ui.hasServer,
                                hasVehicle = ui.hasVehicle,
                                wican = ui.wican,
                                onSetUp = if (serverIncomplete) onOpenSettings else onWicanAction,
                                onCollapse = if (serverIncomplete) null else onCollapsePairCard,
                            )
                        }
                    }
                    val waiting = ui.hasServer && ui.hasVehicle && ui.hero == null && ui.range == null
                    // The skeleton gives up after 10 s (or as soon as the refresh
                    // reports why it couldn't load) and names the cause instead.
                    var slow by remember { mutableStateOf(false) }
                    LaunchedEffect(waiting) {
                        slow = false
                        if (waiting) {
                            delay(10_000)
                            slow = true
                        }
                    }
                    if (waiting) {
                        val problem = ui.loadProblem
                        if (problem == null && !slow) {
                            HomeSkeleton()
                        } else {
                            HomeLoadProblem(
                                reason = problem ?: "Slow server response",
                                onRetry = { coroutineScope.launch { onRefresh() } },
                                onOpenSettings = onOpenSettings,
                            )
                        }
                    }

                    // Drive-upload state. Renders nothing when the queue is
                    // empty and no pass has run recently.
                    UploadStatusCard(
                        progress = uploadProgress,
                        pendingCount = pendingDrives,
                        onSync = onSync,
                        onCancel = onCancelSync,
                    )
                }

                ui.range?.let {
                    // The hero knows only the server's figure; a newer dash reading isn't a stale estimate.
                    val stale = ui.hero?.fuelLevelStale == true && it.fuel.source == com.pitstop.domain.FuelSource.Estimate
                    RangeHero(it, nowMs = nowMs, stale = stale)
                }

                // TPMS, phone-first (the user lives in this tab).
                // Always present once a vehicle is picked: last known value
                // per corner with its age (user requirement 2026-10-22).
                (ui.tires ?: if (ui.hasVehicle) HomeTires(emptyTiresList(), null) else null)?.let {
                    HomeCarPanel(
                        tires = it,
                        art = it.art ?: CarArt.ofName(LocalAppBarHost.current?.state?.vehicleName),
                        photo = ui.carPhoto,
                        battery = com.pitstop.domain.CarView.battery(
                            restV = insights?.data?.insights.orEmpty().firstOrNull { c -> c.id == "battery" }?.value,
                            liveV = ui.liveVolts?.volts,
                            liveAtMs = ui.liveVolts?.atMs,
                            engineOn = ui.liveVolts?.engineOn == true,
                            nowMs = nowMs,
                        ),
                        onOpenBattery = { onOpenInsight("battery") },
                        nowMs = nowMs,
                        system = system,
                        onOpenTires = onOpenTires,
                    )
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(top = 6.dp),
                ) {
                    // One place for warnings: codes, service due, then red
                    // insights. Insights stay off Home until setup is done.
                    val insightData = insights?.data?.takeIf { ui.hasServer && ui.hasVehicle }
                    HomeAttention(
                        dtcs = ui.activeDtcs.orEmpty(),
                        reminders = ui.reminders.orEmpty(),
                        distInMiles = ui.distInMiles,
                        badInsights = criticalInsights(insightData),
                        watchInsights = watchInsightCount(insightData),
                        oil = ui.oilLife,
                        nowMs = nowMs,
                        onOpenDtc = onOpenDtc,
                        onOpenService = onOpenService,
                        onOpenInsight = onOpenInsight,
                    )

                    ui.lastDrive?.let { LastDriveRow(it, onOpen = { onOpenTrip(it.trip.id) }); SheetLine() }
                    ui.parked?.let { ParkedRow(it, nowMs = nowMs, onNavigate = { onNavigate(it) }); SheetLine() }
                    // Due soon or due now is a row under "Needs attention" instead.
                    ui.oilLife?.takeUnless(::oilNeedsAttention)?.let {
                        com.pitstop.ui.components.OilLifeCard(
                            it, nowMs = nowMs, modifier = Modifier.padding(horizontal = 4.dp),
                            containerColor = MaterialTheme.colorScheme.surface,
                        )
                        SheetLine()
                    }
                    ui.hero?.let { HomeKpiRow(it); SheetLine() }

                    // Long-range trends as one swipeable card. Pages only render
                    // state the ViewModel already loaded.
                    val trendPages = buildList {
                        ui.mpgMonthly?.takeIf { it.size >= 2 }?.let { monthly ->
                            add(
                                TrendPage(if (system == "imperial") "MPG, last 12 months" else "L/100 km, last 12 months") {
                                    MpgYearChart(points = monthly, framed = false, onOpen = onOpenMpgHistory)
                                },
                            )
                        }
                        ui.mpgYearly?.takeIf { it.size >= 2 }?.let { yearly ->
                            add(
                                TrendPage(if (system == "imperial") "Lifetime MPG" else "Lifetime L/100 km") {
                                    MpgLifetimeCard(yearlyPoints = yearly, framed = false)
                                },
                            )
                        }
                        ui.costPerMile?.takeIf { it.isNotEmpty() }?.let { cost ->
                            add(
                                TrendPage(if (system == "imperial") "Cost per mile" else "Cost per km") {
                                    CostPerMileCard(points = cost, framed = false)
                                },
                            )
                        }
                        ui.monthlySpend?.takeIf { it.size >= 2 }?.let { spend ->
                            add(TrendPage("Monthly fuel spend") { MonthlySpendCard(months = spend, framed = false) })
                        }
                        ui.spendYoy?.let { yoy ->
                            add(TrendPage("Fuel spend, ${yoy.year} vs ${yoy.year - 1}") { SpendYoyChart(yoy, framed = false) })
                        }
                    }
                    if (trendPages.isNotEmpty()) {
                        TrendsCarousel(pages = trendPages, modifier = Modifier.padding(horizontal = 6.dp))
                        SheetLine()
                    }

                    // Fuel: what the pump cost against the market and tank-by-tank
                    // economy — neither is in the Trends carousel. (Recent trips
                    // moved out: the Trips tab is that list, Last drive stays.)
                    if (ui.homeMarket != null || ui.tanks != null) {
                        Text(
                            "Fuel",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier
                                .padding(start = 20.dp, top = 14.dp)
                                .semantics { heading() },
                        )
                    }
                    ui.homeMarket?.let { MarketPriceCard(it, modifier = Modifier.padding(horizontal = 6.dp), compact = true, onClick = onOpenFuel) }
                    ui.tanks?.let { TankMpgCard(it, modifier = Modifier.padding(horizontal = 6.dp), onOpenFillup = onOpenFillup, onClick = onOpenFuel) }

                    Column(
                        Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                    ui.update?.takeIf { it.isNewer }?.let { info ->
                        UpdateAvailableCard(
                            info = info,
                            // Play, never the GitHub release page — see
                            // PlayStore's KDoc for why this is a policy matter.
                            onOpen = { com.pitstop.update.PlayStore.open(context) },
                        )
                    }

                    // The native Live screen; the web's Live page is linked from
                    // Settings → Connection.
                    OutlinedButton(onClick = onOpenLive, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Outlined.Speed, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text("Open Live")
                    }

                    Spacer(Modifier.size(4.dp))
                    Text(
                        "pitstop  v${com.pitstop.BuildConfig.VERSION_NAME}  ·  build ${com.pitstop.BuildConfig.VERSION_CODE}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

// ── Range hero ─────────────────────────────────────────────────────────

/** Hairline between two sections of Home's sheet. */
@Composable
private fun SheetLine() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

/**
 * Range to empty, big, over a full-width fuel bar. Without an mpg basis (a
 * new vehicle) it shows the fuel left instead of inventing a range.
 */
@Composable
private fun RangeHero(range: RangeEstimate, nowMs: Long, stale: Boolean) {
    val system = LocalUnitSystem.current
    val pct = range.fuel.pct
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val hasRange = range.rangeMi != null
    val fuel = UnitFormat.Quantity.VolumeGal.format(range.fuel.usGallons, system, 1)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 8.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(if (hasRange) "Range" else "Fuel left", style = MaterialTheme.typography.bodyMedium, color = muted)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Row {
                Text(
                    if (hasRange) UnitFormat.Quantity.DistanceMi.number(range.rangeMi, system, 0)
                    else UnitFormat.Quantity.VolumeGal.number(range.fuel.usGallons, system, 1),
                    style = MaterialTheme.typography.displayLarge.copy(fontSize = 72.sp, lineHeight = 72.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = if (range.low) MaterialTheme.ext.warn else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.alignByBaseline(),
                )
                Text(
                    if (hasRange) { if (system == "imperial") " mi" else " km" } else { if (system == "imperial") " gal" else " L" },
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Normal,
                    color = muted,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Column(
                Modifier.weight(1f).padding(start = 12.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                if (hasRange) Text(fuel, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.End)
                pct?.let { Text("${it.roundToInt()} % full", style = MaterialTheme.typography.bodyMedium, color = muted, textAlign = TextAlign.End) }
                range.basis?.let {
                    Text(
                        "${UnitFormat.economy(it.mpg, system)}, ${it.source.label}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        FuelBar(range, Modifier.padding(top = 6.dp))
        // Where the fuel figure came from + its age (server-picked), stated
        // once: amber when over an hour old.
        val old = stale || RangeFormat.isOld(range.fuel.readingAtMs, nowMs)
        listOfNotNull(
            RangeFormat.fuelSourceLine(range.fuel, nowMs),
            "old estimate".takeIf { stale },
            "No range yet. Needs a few drives or fill-ups.".takeIf { range.basis == null },
        ).forEach {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = if (old) MaterialTheme.ext.warn else muted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

// ── Needs attention ────────────────────────────────────────────────────

/**
 * Home's one warnings list: active trouble codes with their severity,
 * an oil change the car asks for, service that's due soon or overdue, then the red ("bad") insights, each
 * row tappable to its detail. Amber insights are not warnings: they add one
 * "N insights" row, on its own when nothing else needs attention. Nothing at all → nothing.
 */
@Composable
internal fun HomeAttention(
    dtcs: List<DtcDto>,
    reminders: List<ReminderItem>,
    distInMiles: Boolean,
    badInsights: List<InsightCardDto> = emptyList(),
    watchInsights: Int = 0,
    oil: com.pitstop.ui.components.OilLife? = null,
    nowMs: Long = System.currentTimeMillis(),
    onOpenDtc: (String, String) -> Unit = { _, _ -> },
    onOpenService: () -> Unit = {},
    onOpenInsight: (String?) -> Unit = {},
) {
    val due = reminders
        .map { it to Maintenance.dueState(it, distInMiles) }
        .filter { it.second != DueState.Ok }
        .sortedBy { if (it.second == DueState.Overdue) 0 else 1 }
    val watchLine = if (watchInsights == 1) "1 insight" else "$watchInsights insights"
    val oilDue = oil?.takeIf(::oilNeedsAttention)
    val oilNow = oilDue != null && VehicleSignals.oilLifeStatus(oilDue.pct) == VehicleSignals.OilStatus.DUE_NOW
    val alone = dtcs.isEmpty() && due.isEmpty() && badInsights.isEmpty() && oilDue == null
    if (alone && watchInsights == 0) return
    val system = LocalUnitSystem.current
    Column(Modifier.fillMaxWidth()) {
        if (!alone) {
            Text(
                "Needs attention",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 2.dp)
                    .semantics { heading() },
            )
        }
        for (dtc in dtcs) {
            val g = DtcGuide.lookup(dtc.code, dtc.description)
            AttentionRow(
                onClick = { onOpenDtc(dtc.code, dtc.vehicleId) },
                clickLabel = "Open ${dtc.code}",
                icon = Icons.Outlined.ErrorOutline,
                color = com.pitstop.ui.components.severityColor(g.severity),
                title = "${dtc.code}, ${g.title}",
                state = g.severity.label,
            )
        }
        // Due now goes above the service list, due soon below it.
        if (oilDue != null && oilNow) OilRow(oilDue, nowMs, MaterialTheme.ext.bad, onOpenService)
        for ((r, state) in due) {
            val left = r.distanceRemaining?.let { d ->
                val s = com.pitstop.ui.vehicle.vehicleDistance(abs(d), distInMiles, system)
                if (d < 0) "$s over" else "$s left"
            } ?: r.daysRemaining?.let { d -> if (d < 0) "${-d} d over" else "$d d left" }
            AttentionRow(
                onClick = onOpenService,
                clickLabel = "Open service",
                icon = Icons.Outlined.Build,
                color = if (state == DueState.Overdue) MaterialTheme.ext.bad else MaterialTheme.ext.warn,
                title = listOfNotNull(r.title, left).joinToString(", "),
                state = if (state == DueState.Overdue) "Overdue" else "Due soon",
            )
        }
        if (oilDue != null && !oilNow) OilRow(oilDue, nowMs, MaterialTheme.ext.warn, onOpenService)
        for (c in badInsights) {
            AttentionRow(
                onClick = { onOpenInsight(c.id) },
                clickLabel = "Open ${c.title}",
                icon = Icons.Outlined.Insights,
                color = MaterialTheme.ext.bad,
                title = c.headline,
                state = c.title,
            )
        }
        if (watchInsights > 0) {
            AttentionRow(
                onClick = { onOpenInsight(null) },
                clickLabel = "Open Insights",
                icon = Icons.Outlined.Insights,
                color = MaterialTheme.ext.warn,
                title = watchLine,
                state = null,
            )
        }
    }
}

/** The car's own oil life is at "due soon" or "due now". */
internal fun oilNeedsAttention(oil: com.pitstop.ui.components.OilLife): Boolean =
    when (VehicleSignals.oilLifeStatus(oil.pct)) {
        VehicleSignals.OilStatus.DUE_SOON, VehicleSignals.OilStatus.DUE_NOW -> true
        else -> false
    }

@Composable
private fun OilRow(oil: com.pitstop.ui.components.OilLife, nowMs: Long, color: Color, onOpen: () -> Unit) {
    AttentionRow(
        onClick = onOpen,
        clickLabel = "Open service",
        icon = Icons.Outlined.OilBarrel,
        color = color,
        title = "Oil life ${oil.pct.roundToInt()}%, read ${DateLabel.agoMs(nowMs - oil.atMs)}",
        state = VehicleSignals.oilLifeHeadline(oil.pct),
    )
}

/** One warning: a coloured icon, what it is, and its state in the same colour underneath. */
@Composable
private fun AttentionRow(
    onClick: () -> Unit,
    clickLabel: String,
    icon: ImageVector,
    color: Color,
    title: String,
    state: String?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color)
        // No line cap: a 2-line cap once hid a slow-leak warning's
        // conclusion. A warning is read in full or not at all.
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            state?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = color) }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    SheetLine()
}

// ── Last drive + parked ────────────────────────────────────────────────

@Composable
private fun LastDriveRow(d: LastDrive, onOpen: () -> Unit) {
    val system = LocalUnitSystem.current
    val is24h = is24HourClock()
    val trip = d.trip
    val mpg = UnitFormat.mpgFrom(trip.distanceKm, trip.fuelUsedL)
    val mpgDelta = DriveSummary.mpgDeltaPct(trip, d.baseline)
    val durDelta = DriveSummary.durationDeltaPct(trip, d.baseline)
    val shape = d.shape ?: remember(d.route) { RouteShape.of(d.route) }
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Open the last drive", onClick = onOpen)) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RouteSketch(shape, Modifier.size(76.dp))
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Last drive · " + DateLabel.list(trip.startedAt, withTime = true, grouped = false, is24h = is24h),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        listOfNotNull(
                            UnitFormat.distanceKm(trip.distanceKm, system),
                            mpg?.let { UnitFormat.economy(it, system) },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    if (mpgDelta != null && abs(mpgDelta) >= 1) {
                        Spacer(Modifier.size(6.dp))
                        Text(
                            if (mpgDelta > 0) "▲" else "▼",
                            color = if (mpgDelta > 0) MaterialTheme.ext.good else MaterialTheme.ext.bad,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics {
                                contentDescription = "${DriveSummary.signedPct(mpgDelta)} economy vs usual"
                            },
                        )
                    }
                }
                Text(
                    listOfNotNull(
                        trip.durationS?.let { DriveSummary.durationLabel(it) },
                        durDelta?.let { "${DriveSummary.signedPct(it)} vs usual" },
                    ).joinToString(" · ").ifEmpty { " " },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (shape?.mph != null) {
            SpeedLegend(system, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp))
        }
    }
}

@Composable
private fun ParkedRow(spot: ParkedSpot, nowMs: Long, onNavigate: () -> Unit) {
    val is24h = is24HourClock()
    Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Place, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Parked", style = MaterialTheme.typography.titleMedium)
                Text(
                    parkedSince(spot.sinceMs, nowMs, is24h),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = onNavigate) {
                Icon(Icons.Outlined.Navigation, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("Navigate")
            }
    }
}

/** "since 6:13 PM · 2h ago" / "since Tue 6:13 PM · 3d ago". */
internal fun parkedSince(sinceMs: Long?, nowMs: Long, is24h: Boolean): String {
    if (sinceMs == null) return "Last trip's end point"
    val zone = java.time.ZoneId.systemDefault()
    val at = java.time.Instant.ofEpochMilli(sinceMs).atZone(zone)
    val when_ = DateLabel.list(at.toOffsetDateTime().toString(), withTime = true, grouped = false, is24h = is24h)
        .removePrefix("Today ")
    val ago = DateLabel.agoMs(nowMs - sinceMs)
    return "since $when_ · $ago"
}

// ── KPI row ────────────────────────────────────────────────────────────

/** What's left of the old 2×2: average economy, gas price, this month. */
@Composable
private fun HomeKpiRow(hero: HeroCardData) {
    val system = LocalUnitSystem.current
    Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Kpi(
            title = "Average",
            value = UnitFormat.economyNumber(hero.avgConsumptionMpg, system),
            unit = UnitFormat.economyUnit(system),
            sub = "90 days",
            modifier = Modifier.weight(1f),
        )
        val delta = hero.ppgDeltaPct
        Kpi(
            title = "Gas price",
            value = UnitFormat.money(UnitFormat.pricePerVolumeValue(hero.latestPpg, system), 3),
            unit = UnitFormat.perVolumeUnit(system),
            sub = delta?.let { d ->
                val arrow = when { d > 0.5 -> "▲"; d < -0.5 -> "▼"; else -> "·" }
                "$arrow ${"%.1f".format(abs(d))}% vs avg"
            } ?: "—",
            subColor = delta?.let { d ->
                when { d > 0.5 -> MaterialTheme.ext.bad; d < -0.5 -> MaterialTheme.ext.good; else -> null }
            },
            modifier = Modifier.weight(1f),
        )
        Kpi(
            title = "This month",
            value = UnitFormat.money(hero.monthCost, 0),
            unit = "",
            sub = "${hero.monthCount} fill${if (hero.monthCount == 1) "" else "s"}",
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun Kpi(
    title: String,
    value: String,
    unit: String,
    sub: String,
    modifier: Modifier = Modifier,
    subColor: Color? = null,
) {
        Column(modifier = modifier.semantics(mergeDescendants = true) {}) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (unit.isNotEmpty()) {
                    Spacer(Modifier.size(2.dp))
                    Text(
                        unit,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 1.dp),
                    )
                }
            }
            Text(sub, style = MaterialTheme.typography.bodyMedium, color = subColor ?: MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
}

/**
 * Shown on Home when the app isn't configured yet (no server URL or vehicle
 * slug). Replaces the never-resolving shimmer with a named state, a two-item
 * checklist, and a button that jumps to Settings.
 */
@Composable
private fun SetupPromptCard(
    hasServer: Boolean,
    hasVehicle: Boolean,
    wican: com.pitstop.domain.WicanSetup.State,
    onSetUp: () -> Unit,
    onCollapse: (() -> Unit)? = null,
) {
    // Two flavours share one card: the fresh-install "connect your server" state
    // and the subtler "everything's set but the WiCAN isn't paired, so drives
    // silently never auto-log" state. The headline adapts so the pairing case
    // doesn't tell an already-connected user to "connect to your server".
    val serverIncomplete = !hasServer || !hasVehicle
    Card(modifier = Modifier.fillMaxWidth()) {
      Box {
        if (onCollapse != null) {
            IconButton(onClick = onCollapse, modifier = Modifier.align(Alignment.TopEnd)) {
                Icon(Icons.Filled.Close, contentDescription = "Show as one line")
            }
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                if (serverIncomplete) Icons.Outlined.CloudOff else Icons.Outlined.Bluetooth,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp),
            )
            Text(
                when {
                    serverIncomplete -> "Setup not finished"
                    wican == com.pitstop.domain.WicanSetup.State.AutoStartOff -> "Auto-start is off"
                    else -> "WiCAN not connected"
                },
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                if (serverIncomplete) {
                    "Server or vehicle not set up."
                } else {
                    com.pitstop.domain.WicanSetup.message(wican).orEmpty()
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SetupChecklistRow(done = hasServer, label = "Server", missing = "not set")
                SetupChecklistRow(done = hasVehicle, label = "Vehicle", missing = "not picked")
                // One WiCAN row, worded like the top-bar pill.
                if (!serverIncomplete) {
                    SetupChecklistRow(
                        done = com.pitstop.domain.WicanSetup.action(wican) == null,
                        label = "WiCAN",
                        missing = com.pitstop.domain.WicanSetup.pill(wican)?.first?.removePrefix("WiCAN ")?.lowercase() ?: "ready",
                    )
                }
            }
            Button(
                colors = com.pitstop.ui.theme.accentButtonColors(),
                onClick = onSetUp,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                Text(
                    if (serverIncomplete) "Set up"
                    else com.pitstop.domain.WicanSetup.action(wican) ?: "Open settings",
                )
            }
        }
      }
    }
}

/** Collapsed WiCAN reminder: one line, one action — same words as the pill. */
@Composable
private fun WicanLine(state: com.pitstop.domain.WicanSetup.State, onAction: () -> Unit) {
    val action = com.pitstop.domain.WicanSetup.action(state) ?: return
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                Icons.Outlined.Bluetooth,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                if (state == com.pitstop.domain.WicanSetup.State.AutoStartOff) {
                    "Auto-start is off"
                } else {
                    "WiCAN not connected"
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAction) { Text(action) }
        }
    }
}

/** Replaces the skeleton once Home knows (or suspects) it won't load. */
@Composable
private fun HomeLoadProblem(reason: String, onRetry: () -> Unit, onOpenSettings: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    Icons.Outlined.CloudOff,
                    contentDescription = null,
                    tint = MaterialTheme.ext.warn,
                    modifier = Modifier.size(20.dp),
                )
                Text(reason, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onOpenSettings) { Text("Settings") }
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
}

@Composable
private fun SetupChecklistRow(done: Boolean, label: String, missing: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            if (done) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
            contentDescription = if (done) "Done" else "Missing",
            tint = if (done) MaterialTheme.ext.good else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(20.dp),
        )
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.weight(1f))
        if (!done) {
            Text(
                missing,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/**
 * Cold-start placeholder for the Home dashboard: a shimmering fuel-hero
 * 2×2 plus a chart-height block, so the screen reads as "loading" rather
 * than near-blank while the first payload fetches.
 */
@Composable
private fun HomeSkeleton() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShimmerBlock(modifier = Modifier.weight(1f).height(96.dp))
            ShimmerBlock(modifier = Modifier.weight(1f).height(96.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShimmerBlock(modifier = Modifier.weight(1f).height(120.dp))
            ShimmerBlock(modifier = Modifier.weight(1f).height(120.dp))
        }
        ShimmerBlock(modifier = Modifier.fillMaxWidth().height(180.dp))
    }
}

@Composable
private fun ShimmerBlock(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "shimmer-alpha",
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)),
    )
}

@Composable
private fun UpdateAvailableCard(
    info: com.pitstop.update.UpdateInfo,
    onOpen: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                "Update available",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "v${info.currentVersion} → v${info.latestVersion}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Spacer(Modifier.height(8.dp))
            Button(colors = com.pitstop.ui.theme.accentButtonColors(), onClick = onOpen) {
                Icon(Icons.Filled.OpenInBrowser, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Download v${info.latestVersion}")
            }
        }
    }
}

private fun emptyTiresList() = com.pitstop.domain.VehicleSignals.tpms(emptyMap())
