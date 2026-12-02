package com.pitstop.ui.status

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.pitstop.domain.VehicleSignals
import com.pitstop.ui.insights.InsightsScreen
import com.pitstop.ui.insights.InsightsViewModel
import com.pitstop.ui.tires.TireDetailScreen
import com.pitstop.util.requireActivity

/**
 * The Home tab's own back stack: the dashboard, and the detail screens
 * Home opens itself (MPG over time, Insights, Tires). Everything else Home links to
 * lives on another tab and is handed over by MainActivity's callbacks.
 *
 * [StatusViewModel] is resolved HERE, outside the NavHost, so it keeps the
 * owner it always had (the activity, via the pager page) instead of being
 * re-scoped to a back-stack entry.
 */
@Composable
fun HomeSection(
    onOpenHistory: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenDtc: (code: String, vehicleId: String) -> Unit = { _, _ -> },
    onOpenTrip: (id: String) -> Unit = {},
    onOpenService: () -> Unit = {},
    onOpenFuel: () -> Unit = {},
    onOpenFillup: (String) -> Unit = {},
    onWicanAction: () -> Unit = onOpenSettings,
    onOpenLive: () -> Unit = {},
) {
    val viewModel: StatusViewModel = hiltViewModel()
    // Activity-scoped, shared with Car's entry card and the Insights screen.
    val insightsVm: InsightsViewModel = hiltViewModel(LocalContext.current.requireActivity())
    val insights by insightsVm.ui.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    var insightFocus by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { insightsVm.refreshIfStale() }
    NavHost(navController = nav, startDestination = ROUTE_HOME, modifier = Modifier.fillMaxSize()) {
        composable(ROUTE_HOME) {
            StatusScreen(
                viewModel = viewModel,
                onOpenHistory = onOpenHistory,
                onOpenSettings = onOpenSettings,
                onOpenDtc = onOpenDtc,
                onOpenTrip = onOpenTrip,
                onOpenService = onOpenService,
                onOpenMpgHistory = { nav.navigate(ROUTE_MPG) },
                onOpenFuel = onOpenFuel,
                onOpenFillup = onOpenFillup,
                onWicanAction = onWicanAction,
                onOpenTires = { nav.navigate(ROUTE_TIRES) },
                insights = insights,
                onOpenInsight = { id ->
                    insightFocus = id
                    nav.navigate(ROUTE_INSIGHTS)
                },
                onOpenLive = onOpenLive,
            )
        }
        composable(ROUTE_MPG) {
            val ui by viewModel.uiState.collectAsStateWithLifecycle()
            MpgHistoryScreen(points = ui.mpgMonthly, onBack = { nav.popBackStack() })
        }
        composable(ROUTE_INSIGHTS) {
            InsightsScreen(onBack = { nav.popBackStack() }, initialFocus = insightFocus)
        }
        composable(ROUTE_TIRES) {
            val ui by viewModel.uiState.collectAsStateWithLifecycle()
            TireDetailScreen(
                live = ui.tires ?: if (ui.hasVehicle) HomeTires(VehicleSignals.tpms(emptyMap()), null) else null,
                onBack = { nav.popBackStack() },
            )
        }
    }
}

private const val ROUTE_HOME = "home"
private const val ROUTE_MPG = "mpg-history"
private const val ROUTE_INSIGHTS = "insights"
private const val ROUTE_TIRES = "tires"
