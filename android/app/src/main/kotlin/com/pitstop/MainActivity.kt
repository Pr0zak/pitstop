package com.pitstop

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.pitstop.ui.AppBarViewModel
import com.pitstop.ui.components.AppBarHost
import com.pitstop.ui.components.LocalAppBarHost
import com.pitstop.ui.fuel.FuelScreen
import com.pitstop.ui.history.CarSection
import com.pitstop.ui.history.TripsScreen
import com.pitstop.ui.status.BridgeSheetContent
import com.pitstop.ui.vehicle.CarScreen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LocalGasStation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pitstop.ui.RootViewModel
import com.pitstop.ui.config.ConfigScreen
import com.pitstop.ui.config.SettingsTarget
import com.pitstop.ui.history.HistorySubTab
import com.pitstop.ui.history.HistoryViewModel
import com.pitstop.ui.onboarding.OnboardingGateViewModel
import com.pitstop.ui.onboarding.SetupWizardScreen
import com.pitstop.ui.status.HomeSection
import com.pitstop.ui.theme.LocalUnitSystem
import com.pitstop.ui.theme.PitstopTheme
import com.pitstop.util.requireActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The four primary destinations, in bottom-bar order. The pager index IS
 * the ordinal — nothing else in the app hard-codes a page number, so
 * reordering the bar is an edit here and nowhere else. Settings is not a
 * tab: it opens full-screen from the top-bar gear.
 */
enum class Tab(
    val label: String,
    val iconActive: ImageVector,
    val iconInactive: ImageVector,
) {
    Home("Home", Icons.Filled.Home, Icons.Outlined.Home),
    Trips("Trips", Icons.Filled.Route, Icons.Outlined.Route),
    Fuel("Fuel", Icons.Filled.LocalGasStation, Icons.Outlined.LocalGasStation),
    Car("Car", Icons.Filled.DirectionsCar, Icons.Outlined.DirectionsCar),
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /** Cleared by the launcher when a deep-link intent fires and the
     *  pager scrolls there; subsequent recomposes don't re-navigate. */
    private val pendingTab = MutableStateFlow<Tab?>(null)

    /** A pitstop://setup?… link tapped from a QR page / message. Consumed once
     *  by ConfigScreen (which imports it) then cleared. */
    private val pendingSetupLink = MutableStateFlow<String?>(null)

    /** Open the Settings overlay (setup link). */
    private val pendingSettings = MutableStateFlow(false)

    /** The "Add fillup" shortcut: open the Fuel tab's quick-log sheet. */
    private val pendingLogSheet = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // pitstop is dark-only (PitstopTheme), but enableEdgeToEdge()'s
        // default follows the SYSTEM light/dark mode: on a light-mode phone
        // it drew dark status-bar icons on the app's near-black background.
        // Pin both bars to the dark style so their icons are always light.
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        // Belt-and-suspenders fuel-widget refresh. Opening the app is
        // the user's strongest "fix this thing" signal; if the widget
        // got stuck on a failed onUpdate after an APK install (Hilt
        // not ready, no network, etc.) and is now waiting for the next
        // 30-min OS tick, we unstick it here.
        com.pitstop.widget.FuelWidgetProvider.refreshWidgets(this)
        com.pitstop.widget.TireWidgetProvider.refreshWidgets(this)
        val initialTab = routeIntent(intent) ?: Tab.Home
        setContent {
            PitstopTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    PitstopRoot(
                        initialTab = initialTab,
                        pendingTabFlow = pendingTab,
                        pendingSetupLinkFlow = pendingSetupLink,
                        pendingSettingsFlow = pendingSettings,
                        pendingLogSheetFlow = pendingLogSheet,
                    )
                }
            }
        }
    }

    /** Single-task launchMode means a shortcut / notification tap on an
     *  already-running app reuses this instance — we get the new intent
     *  here. Surface it to the composable so the pager scrolls. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        routeIntent(intent)?.let { pendingTab.value = it }
    }

    /**
     * Every external way into the app, in one place:
     *   pitstop://setup?…      → Settings overlay, link handed to ConfigScreen
     *   ACTION_ADD_FILLUP      → Fuel, quick-log sheet open (launcher shortcut)
     *   ACTION_SYNC_DRIVES     → Trips (sync-reminder notification)
     *   ACTION_OPEN_TRIP       → Trips → trip detail (drive summary; EXTRA_EDIT = tag sheet)
     *   ACTION_OPEN_DTC        → Car → Codes → code detail (new-code alert)
     *   ACTION_OPEN_SERVICE    → Car → Service (service reminder)
     *   ACTION_OPEN_HOME       → Home (tire widget)
     * Returns the tab to show, or null to stay put.
     */
    private fun routeIntent(intent: Intent?): Tab? {
        intent ?: return null
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "pitstop") {
            pendingSetupLink.value = intent.data.toString()
            pendingSettings.value = true
            return null
        }
        val history = { ViewModelProvider(this)[HistoryViewModel::class.java] }
        return when (intent.action) {
            ACTION_ADD_FILLUP -> {
                pendingLogSheet.value = true
                Tab.Fuel
            }
            ACTION_SYNC_DRIVES -> {
                history().selectSubTab(HistorySubTab.Trips)
                Tab.Trips
            }
            ACTION_OPEN_TRIP -> {
                intent.getStringExtra(EXTRA_TRIP_ID)?.let { history().openTrip(it, intent.getBooleanExtra(EXTRA_EDIT, false)) }
                Tab.Trips
            }
            ACTION_OPEN_DTC -> {
                val code = intent.getStringExtra(EXTRA_DTC_CODE)
                val vid = intent.getStringExtra(EXTRA_VEHICLE_ID).orEmpty()
                if (code != null) history().openDtc(code, vid) else history().selectCarSection(CarSection.Codes)
                Tab.Car
            }
            ACTION_OPEN_HOME -> Tab.Home
            ACTION_OPEN_SERVICE -> {
                history().selectCarSection(CarSection.Service)
                Tab.Car
            }
            else -> null
        }
    }

    companion object {
        const val ACTION_ADD_FILLUP = "com.pitstop.action.ADD_FILLUP"
        const val ACTION_SYNC_DRIVES = "com.pitstop.action.SYNC_DRIVES"
        const val ACTION_OPEN_TRIP = "com.pitstop.action.OPEN_TRIP"
        const val ACTION_OPEN_DTC = "com.pitstop.action.OPEN_DTC"
        const val ACTION_OPEN_SERVICE = "com.pitstop.action.OPEN_SERVICE"
        /** Tire widget tap. */
        const val ACTION_OPEN_HOME = "com.pitstop.action.OPEN_HOME"
        const val EXTRA_TRIP_ID = "trip_id"
        const val EXTRA_EDIT = "edit"
        const val EXTRA_DTC_CODE = "dtc_code"
        const val EXTRA_VEHICLE_ID = "vehicle_id"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PitstopRoot(
    initialTab: Tab = Tab.Home,
    pendingTabFlow: MutableStateFlow<Tab?>? = null,
    pendingSetupLinkFlow: MutableStateFlow<String?>? = null,
    pendingSettingsFlow: MutableStateFlow<Boolean>? = null,
    pendingLogSheetFlow: MutableStateFlow<Boolean>? = null,
    gateViewModel: OnboardingGateViewModel = hiltViewModel(),
    rootViewModel: RootViewModel = hiltViewModel(),
) {
    val unitSystem by rootViewModel.unitSystem.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalUnitSystem provides unitSystem) {
        PitstopRootBody(initialTab, pendingTabFlow, pendingSetupLinkFlow, pendingSettingsFlow, pendingLogSheetFlow, gateViewModel)
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun PitstopRootBody(
    initialTab: Tab,
    pendingTabFlow: MutableStateFlow<Tab?>?,
    pendingSetupLinkFlow: MutableStateFlow<String?>?,
    pendingSettingsFlow: MutableStateFlow<Boolean>?,
    pendingLogSheetFlow: MutableStateFlow<Boolean>?,
    gateViewModel: OnboardingGateViewModel,
) {
    // First-run gate (#12): while un-onboarded + unconfigured, the setup wizard
    // replaces the whole pager. `null` = still loading settings — render nothing
    // rather than flash the pager before swapping to the wizard.
    val showWizard by gateViewModel.showWizard.collectAsStateWithLifecycle()
    when (showWizard) {
        // Settings still loading — render nothing (a blank frame) and return, so
        // the pager isn't briefly drawn under a fresh install before the wizard
        // swaps in. Returning here (not just `Unit`) is what prevents that flash.
        null -> return
        true -> {
            SetupWizardScreen(
                onDone = { gateViewModel.markComplete() },
                pendingSetupLinkFlow = pendingSetupLinkFlow,
            )
            return
        }
        false -> Unit // fall through to the pager
    }

    // The current tab. NOT a HorizontalPager any more (v0.1.256): swiping was
    // already disabled, and the pager's SubcomposeLayout slot reuse crashed
    // switching Live → Home in v0.1.255 ("Cannot disable reuse from root if
    // it was caused by other groups"). Compose runtime 1.7–1.10 compare
    // `reusingGroup` — a slot-table INDEX set by ReusableContent — against
    // `rootKey` (the constant 100) in endReuseFromRoot/endReusableGroup, so a
    // reused page whose ReusableContent group happens to sit under group
    // index 100 trips the precondition. Which page layout lands on 100 is
    // pure chance (0.1.255's new Home/Live content moved the indexes), so
    // the fix is to stop reusing one tab's composition for another at all.
    var currentTab by rememberSaveable { mutableIntStateOf(initialTab.ordinal) }
    val tabStateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val goTo: (Tab) -> Unit = { tab -> currentTab = tab.ordinal }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    // Where Settings should land when opened from a feature card; consumed
    // (reset to null) by ConfigScreen once it has navigated.
    var settingsTarget by remember { mutableStateOf<SettingsTarget?>(null) }
    var bridgeSheetOpen by rememberSaveable { mutableStateOf(false) }

    // Route an onNewIntent deep link (shortcut / notification tap on an
    // already-running app) to the right pager page. Clears the pending value
    // so a recompose doesn't repeat the scroll. A notification tap also
    // closes Settings, or the destination would open hidden behind it.
    val pendingTab = pendingTabFlow?.collectAsStateWithLifecycle()
    LaunchedEffect(pendingTab?.value) {
        val target = pendingTab?.value
        if (target != null) {
            settingsOpen = false
            currentTab = target.ordinal
            pendingTabFlow?.value = null
        }
    }
    val pendingSettings = pendingSettingsFlow?.collectAsStateWithLifecycle()
    LaunchedEffect(pendingSettings?.value) {
        if (pendingSettings?.value == true) {
            settingsOpen = true
            pendingSettingsFlow?.value = false
        }
    }

    val context = LocalContext.current
    // History's ViewModel is Activity-scoped (Trips, Fuel and Car all read
    // it); Home reaches it the same way to hand over a detail route before
    // switching tabs. Resolved lazily in the callbacks.
    val historyVm: () -> HistoryViewModel = {
        ViewModelProvider(context.requireActivity())[HistoryViewModel::class.java]
    }
    val appBarVm: AppBarViewModel = hiltViewModel(context.requireActivity())
    val appBar by appBarVm.state.collectAsStateWithLifecycle()
    val bridge by appBarVm.bridge.collectAsStateWithLifecycle()

    // Up-front permission request (notifications + bluetooth + foreground
    // location). ACCESS_BACKGROUND_LOCATION is deliberately NOT in this batch —
    // Android 11+ rejects a request that bundles background with foreground
    // location, and the OS only shows the "Allow all the time" option once
    // fine/coarse is already granted. It's requested in the second step below.
    val perms = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    // Step 2 of the Android 11+ two-step location flow: "Allow all the time".
    // On Android 11+ this MUST be its own request, launched only after fine
    // location is granted; the system takes the user to a settings-style
    // screen for it. Required so the bridge's FOREGROUND_SERVICE_TYPE_LOCATION
    // survives a CDM background start (screen-off in-car GPS). No-op below
    // Android 10, where background location is implied by fine/coarse.
    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { /* No-op: startGpsUpdates / startForeground re-check at use time. */ }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        // Only prompt for "Allow all the time" once foreground location is in
        // hand (either just granted here or granted on a prior launch). Below
        // Android 10 the background permission doesn't exist as a separate grant.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fineGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
            val backgroundGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            if (fineGranted && !backgroundGranted) {
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
    }

    // A missing permission gets a one-paragraph explanation before the
    // system prompt; firing the bare "Nearby devices" dialog the moment the
    // pager appears (e.g. right after Skip in the wizard) gave no reason.
    var permRationale by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val missing = perms.any {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        // All granted (e.g. after the wizard's Permissions step): launching
        // is a silent no-op that still drives the background-location
        // follow-up above.
        // Once per process: a user who denied shouldn't see it on every
        // tab-host recomposition or rotation.
        if (missing && !permRationaleShown) {
            permRationaleShown = true
            permRationale = true
        } else if (!missing) {
            launcher.launch(perms)
        }
    }
    if (permRationale) {
        AlertDialog(
            onDismissRequest = { permRationale = false },
            title = { Text("Permissions Pitstop uses") },
            text = {
                Text(
                    "Nearby devices finds the WiCAN over Bluetooth. Location tags " +
                        "drives and fill-ups with where they happened. Notifications " +
                        "report saved drives and vehicle alerts.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    permRationale = false
                    launcher.launch(perms)
                }) { Text("Continue") }
            },
            dismissButton = {
                TextButton(onClick = { permRationale = false }) { Text("Not now") }
            },
        )
    }

    val appBarHost = AppBarHost(
        state = appBar,
        onSelectVehicle = appBarVm::selectVehicle,
        onOpenStatus = { bridgeSheetOpen = true },
        onOpenSettings = { settingsOpen = true },
        onOpenSettingsAt = { target ->
            settingsTarget = target
            settingsOpen = true
        },
    )

    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalAppBarHost provides appBarHost) {
            Scaffold(
                bottomBar = {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            for (tab in Tab.entries) {
                                val selected = currentTab == tab.ordinal
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { goTo(tab) },
                                    icon = {
                                        // The label below already names the item; a
                                        // matching contentDescription made TalkBack read
                                        // "Home, Home".
                                        Icon(
                                            if (selected) tab.iconActive else tab.iconInactive,
                                            contentDescription = null,
                                        )
                                    },
                                    label = { Text(tab.label) },
                                    // No indicator blob: the current tab is its filled
                                    // icon and label in the accent colour.
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                // One tab at a time, as before: the bottom bar switches tabs
                // and swiping never did (every tab wants horizontal drags for
                // itself — maps, the trip scrub, chip rails, swipe-to-tag).
                // Off-screen tabs are still DISPOSED, so nothing cancellable
                // may live on a tab-scoped ViewModel (Trips/Fuel/Car/Service
                // use Activity scope). rememberSaveable state per tab survives
                // the switch, as it did inside the pager.
                val page = currentTab
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                ) {
                  key(page) {
                    tabStateHolder.SaveableStateProvider(Tab.entries[page].name) {
                    // Each screen owns its own Scaffold + top bar; the shared
                    // PitstopTopAppBar reads LocalAppBarHost for the vehicle
                    // switcher, logging chip and gear.
                    when (Tab.entries[page]) {
                        Tab.Home -> HomeSection(
                            onOpenHistory = {
                                historyVm().selectSubTab(HistorySubTab.Trips)
                                goTo(Tab.Trips)
                            },
                            onOpenSettings = { settingsOpen = true },
                            onWicanAction = {
                                settingsTarget = com.pitstop.ui.config.SettingsTarget.WicanAction
                                settingsOpen = true
                            },
                            onOpenDtc = { code, vehicleId ->
                                historyVm().openDtc(code, vehicleId)
                                goTo(Tab.Car)
                            },
                            onOpenTrip = { id ->
                                historyVm().openTrip(id)
                                goTo(Tab.Trips)
                            },
                            onOpenService = {
                                historyVm().selectCarSection(CarSection.Service)
                                goTo(Tab.Car)
                            },
                            onOpenFuel = { goTo(Tab.Fuel) },
                            onOpenFillup = { id ->
                                historyVm().openFillup(id)
                                goTo(Tab.Fuel)
                            },
                            onOpenLive = {
                                historyVm().selectCarSection(CarSection.Live)
                                goTo(Tab.Car)
                            },
                        )
                        Tab.Trips -> TripsScreen()
                        Tab.Fuel -> FuelScreen(pendingLogSheet = pendingLogSheetFlow)
                        Tab.Car -> CarScreen(onOpenBridgeStatus = { bridgeSheetOpen = true })
                    }
                    }
                  }
                }
            }
        }

        // Settings: full-screen over the tabs (the tab host stays composed
        // underneath, so every tab's back stack survives a trip to the gear).
        if (settingsOpen) {
            BackHandler { settingsOpen = false }
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBars),
            ) {
                ConfigScreen(
                    pendingSetupLinkFlow = pendingSetupLinkFlow,
                    onClose = {
                        settingsOpen = false
                        settingsTarget = null
                    },
                    target = settingsTarget,
                    onTargetConsumed = { settingsTarget = null },
                )
            }
        }
    }

    if (bridgeSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { bridgeSheetOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            BridgeSheetContent(
                state = bridge,
                onStart = appBarVm::startBridge,
                onStop = appBarVm::stopBridge,
                onOpenSettings = {
                    bridgeSheetOpen = false
                    settingsOpen = true
                },
                onWicanAction = {
                    bridgeSheetOpen = false
                    settingsTarget = com.pitstop.ui.config.SettingsTarget.WicanAction
                    settingsOpen = true
                },
                modifier = Modifier.navigationBarsPadding(),
            )
        }
    }
}

/** Process-lifetime latch for the permission explanation dialog. */
private var permRationaleShown = false
