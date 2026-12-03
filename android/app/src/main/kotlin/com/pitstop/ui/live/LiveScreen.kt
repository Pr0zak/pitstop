package com.pitstop.ui.live

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.material3.minimumInteractiveComponentSize
import com.pitstop.ui.components.ScaleBar
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pitstop.service.MetricSample
import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.pitstop.ui.components.EmptyState
import com.pitstop.ui.components.PitstopTopAppBar
import com.pitstop.ui.components.StatusPill
import com.pitstop.domain.VehicleSignals
import com.pitstop.ui.theme.ext
import com.pitstop.ui.components.MisfireRow
import com.pitstop.ui.components.TpmsGrid
import com.pitstop.util.UnitFormat
import kotlin.math.max

/**
 * Tile spec — what label, which metric key, which physical quantity,
 * how many decimals. The screen renders one tile per spec; a missing
 * metric shows "—".
 *
 * The tile carries a [UnitFormat.Quantity], NOT a unit string: the unit
 * label and the value conversion both fall out of the user's
 * imperial/metric preference at render time. A literal unit string here
 * is how the Fuel-rate tile ended up showing L/h to an imperial user.
 */
private data class TileSpec(
    val label: String,
    val key: String,
    val quantity: UnitFormat.Quantity = UnitFormat.Quantity.None,
    val digits: Int = 1,
    /**
     * Text for a state rather than a quantity (gear "D3", cylinders
     * "3 (VCM)", a grouped odometer). Null renders through [quantity].
     * The quantity's unit is still appended unless [unitless].
     */
    val text: ((Double, String) -> String)? = null,
    val unitless: Boolean = false,
    /** Value turns green when true (VCM engaged). */
    val good: ((Double) -> Boolean)? = null,
    /** Small muted line under the value ("from cluster"). */
    val caption: String? = null,
    /** A dash-style scale bar under the value (coolant, battery, fuel, ATF). */
    val scale: LiveScale? = null,
)

/**
 * The scale bar for a tile, in the metric's own unit (°C, V, %), matching
 * the web's Live ScaleBars. [normal] is the white "your normal" tick;
 * [limit] the accent zone, at the low end when [low].
 */
private data class LiveScale(
    val min: Double,
    val max: Double,
    val normal: Double?,
    val limit: Double?,
    val low: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(
    onOpenBridgeStatus: () -> Unit = {},
    /** False when hosted under Car's own top bar + section tabs. */
    showTopBar: Boolean = true,
    viewModel: LiveViewModel = hiltViewModel(),
) {
    val metrics by viewModel.latestByMetric.collectAsStateWithLifecycle()
    val bridgeStatus by viewModel.status.collectAsStateWithLifecycle()
    val brokerConnected by viewModel.brokerConnected.collectAsStateWithLifecycle()
    val unitSystem by viewModel.unitSystem.collectAsStateWithLifecycle()
    val obdAgeS by viewModel.obdAgeS.collectAsStateWithLifecycle()
    val parked by viewModel.parked.collectAsStateWithLifecycle()
    val battery by viewModel.battery.collectAsStateWithLifecycle()
    val odometerOffsetKm by viewModel.odometerOffsetKm.collectAsStateWithLifecycle()
    val placards by viewModel.placards.collectAsStateWithLifecycle()
    val fuelDisplay by viewModel.fuelDisplay.collectAsStateWithLifecycle()
    val tankCapacityL by viewModel.tankCapacityL.collectAsStateWithLifecycle()

    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Smooth gauge movement is animated on JUST the two hero gauges via
    // animateFloatAsState (below). The old approach allocated a whole map
    // every 33 ms and recomposed the entire column even when converged /
    // engine-off — replaced to cut idle CPU + recomposition churn.

    LiveContent(
        metrics, bridgeStatus, brokerConnected, unitSystem, obdAgeS,
        onStartBridge = viewModel::startBridge,
        onOpenBridgeStatus = onOpenBridgeStatus,
        showTopBar = showTopBar,
        parkedMetrics = parked,
        odometerOffsetKm = odometerOffsetKm,
        placardFrontKpa = placards.first,
        placardRearKpa = placards.second,
        battery = battery,
        fuelDisplay = fuelDisplay,
        tankCapacityL = tankCapacityL,
    )
}

/** Stateless body of [LiveScreen], split out so screenshot tests can render it from fixtures. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveContent(
    metrics: Map<String, MetricSample>,
    bridgeStatus: com.pitstop.service.BridgeStatus,
    brokerConnected: Boolean,
    unitSystem: String,
    obdAgeS: Long?,
    onStartBridge: () -> Unit = {},
    onOpenBridgeStatus: () -> Unit = {},
    /** Landscape "drive mode": two big gauges + four tiles, no scroll. */
    driveMode: Boolean =
        LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE,
    showTopBar: Boolean = true,
    /** `/readings/latest`: shown dimmed while the bridge is off and nothing is live. */
    parkedMetrics: Map<String, MetricSample> = emptyMap(),
    /** The vehicle's (PCM − dash) odometer offset, for the PCM fallback. */
    odometerOffsetKm: Double? = null,
    /** Door placard (kPa) for the Tires grid's "of 35 · −4"; null = none. */
    placardFrontKpa: Double? = null,
    placardRearKpa: Double? = null,
    /** Resting battery voltage by day; null hides the card. */
    battery: List<BatteryDay>? = null,
    /** The server's fuel pick (cluster or estimate); null = none. */
    fuelDisplay: com.pitstop.domain.FuelSnapshot? = null,
    tankCapacityL: Double? = null,
    nowMs: Long = System.currentTimeMillis(),
) {
    // Stale guard: once OBD has been quiet >10 s the numbers are the last
    // reading, not the current one — say so and dim them.
    val stale = metrics.isNotEmpty() && (obdAgeS == null || obdAgeS > 10)
    if (driveMode) {
        DriveModeContent(withFuelDisplay(metrics, live = true, fuelDisplay, tankCapacityL).first, unitSystem, obdAgeS, stale)
        return
    }
    // contentWindowInsets is zeroed because MainActivity's outer Scaffold
    // already consumed the system bars; without it this page re-applies
    // the status-bar inset and leaves an empty band on top.
    Scaffold(
        topBar = { if (showTopBar) PitstopTopAppBar() },
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
    ) { padding ->
        val bridgeIdle = bridgeStatus.phase == com.pitstop.service.BridgePhase.Idle ||
            bridgeStatus.phase == com.pitstop.service.BridgePhase.Error
        // Parked: the bridge is off and nothing is live, but the server has
        // the last values the car sent — show those, dimmed and dated,
        // instead of an empty page.
        val parked = metrics.isEmpty() && bridgeIdle && parkedMetrics.isNotEmpty()
        val shown = if (parked) parkedMetrics else metrics
        if (metrics.isEmpty() && !parked) {
            LiveEmptyState(
                phase = bridgeStatus.phase,
                pairingMessage = bridgeStatus.blePairing.message(),
                onStartBridge = onStartBridge,
                onOpenBridgeStatus = onOpenBridgeStatus,
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // ── One status pill (the detail is in the bridge sheet) ───
            val newestMs = if (parked) shown.values.maxOfOrNull { it.tsMs } else null
            LiveStatusPill(
                status = LiveFormat.status(bridgeStatus.phase, obdAgeS, parked),
                onClick = onOpenBridgeStatus,
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
            )
            if (parked) ParkedBar(onStartBridge = onStartBridge, age = LiveFormat.parkedAge(newestMs, nowMs))
            // Parked or stale values stay fully legible in the muted text
            // colour (no alpha dimming); one line above says how old they are.
            val muted = parked || stale
            val ageLine: (Long?) -> String? = { ts -> if (parked) LiveFormat.tileAge(ts, newestMs, nowMs) else null }

            bridgeStatus.blePairing.message()?.let { PairingBanner(it) }
            if (stale) StaleBanner(obdAgeS)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // ── Hero gauges: Speed + RPM ──────────────────────────────
            val rpmRaw = shown["engine_rpm"]?.value
            val speedKphRaw = shown["vehicle_speed"]?.value
            // animateFloatAsState gives smooth needle movement without the
            // per-frame map allocation the old 30 fps loop did. Animate the
            // raw value and only render "—" when the source metric is null.
            // Parked: the car really is at 0, so the gauges read 0 with the
            // last driven value small underneath (web parity).
            val rpmAnim by animateFloatAsState(
                targetValue = if (parked) 0f else (rpmRaw ?: 0.0).toFloat(),
                animationSpec = tween(durationMillis = 250),
                label = "rpm",
            )
            val speedAnim by animateFloatAsState(
                targetValue = if (parked) 0f else (speedKphRaw ?: 0.0).toFloat(),
                animationSpec = tween(durationMillis = 250),
                label = "speed",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigGauge(
                    label = "Speed",
                    value = if (parked) 0.0 else speedKphRaw?.let {
                        UnitFormat.Quantity.SpeedKph.convert(speedAnim.toDouble(), unitSystem)
                    },
                    unit = UnitFormat.Quantity.SpeedKph.unit(unitSystem),
                    digits = 0,
                    modifier = Modifier.weight(1f),
                    muted = stale,
                    last = if (parked) {
                        LiveFormat.lastValue(speedKphRaw?.let { UnitFormat.Quantity.SpeedKph.convert(it, unitSystem) })
                    } else null,
                )
                BigGauge(
                    label = "RPM",
                    value = if (parked) 0.0 else rpmRaw?.let { rpmAnim.toDouble() },
                    unit = "",
                    digits = 0,
                    modifier = Modifier.weight(1f),
                    muted = stale,
                    last = if (parked) LiveFormat.lastValue(rpmRaw) else null,
                )
            }
            InstantEconomyTile(shown, unitSystem, modifier = Modifier.padding(top = 8.dp), parked = parked, muted = stale)

            // ── Engine ────────────────────────────────────────────────
            // Every tile names a UnitFormat.Quantity; the °C/°F, kPa/psi
            // and g/s ÷ lb/min splits are decided there, not here.
            // Engine load + throttle are unitless % so they pass through.
            LiveSection(
                title = "Engine",
                tiles = listOf(
                    TileSpec(
                        "Coolant", "coolant_temp", UnitFormat.Quantity.TempC, 0,
                        scale = LiveScale(40.0, 125.0, normal = 90.0, limit = 110.0),
                    ),
                    TileSpec("Intake", "intake_air_temp", UnitFormat.Quantity.TempC, 0),
                    TileSpec("Engine load", "engine_load", UnitFormat.Quantity.Percent, 0),
                    TileSpec("Throttle", "throttle_position", UnitFormat.Quantity.Percent, 0),
                    TileSpec("MAF", "maf_air_flow", UnitFormat.Quantity.MassFlowGramsPerSec, 1),
                    TileSpec("MAP", "manifold_pressure", UnitFormat.Quantity.PressureKpa, 0),
                    // PID 0x9E. kg/h in both systems on purpose — see
                    // Quantity.MassFlowKgPerHour for why.
                    TileSpec(
                        "Exhaust flow", "engine_exhaust_flow",
                        UnitFormat.Quantity.MassFlowKgPerHour, 1,
                    ),
                    // Mode 22 2615 (firmware-6 WiCAN, or the phone's opt-in
                    // extended poll). "6", or "3 (VCM)" in green while
                    // Variable Cylinder Management has a bank shut off.
                    TileSpec(
                        "Active cylinders", VehicleSignals.ACTIVE_CYLINDERS,
                        text = { v, _ -> VehicleSignals.cylindersLabel(v) },
                        unitless = true,
                        good = { VehicleSignals.vcmActive(it) },
                    ),
                ),
                metrics = shown,
                muted = muted,
                ageLine = ageLine,
                system = unitSystem,
                customBody = {
                    // Mode 22 2663: per-cylinder misfire counters.
                    MisfireRow(
                        counts = VehicleSignals.MISFIRE_CYLINDERS.associateWith {
                            shown[VehicleSignals.misfireMetric(it)]?.value
                        },
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp),
                    )
                },
            )

            // ── Transmission (ZF 9HP, Mode 22 on module 1E) ──────────
            LiveSection(
                title = "Transmission",
                tiles = listOf(
                    // 0 = P/N, 1-9 = D1-D9, 15 = R. Stopped in D reads D2:
                    // the 9HP launches in second, shown as-is.
                    TileSpec(
                        "Gear", VehicleSignals.GEAR,
                        text = { v, _ -> VehicleSignals.gearLabel(v) },
                        unitless = true,
                    ),
                    TileSpec(
                        "ATF temp", VehicleSignals.ATF_TEMP, UnitFormat.Quantity.TempC, 0,
                        scale = LiveScale(30.0, 130.0, normal = 80.0, limit = 110.0),
                    ),
                ),
                metrics = shown,
                muted = muted,
                ageLine = ageLine,
                system = unitSystem,
            )

            // ── Fuel system ───────────────────────────────────────────
            // Fuel level / Fuel in tank show the level the rest of the app
            // shows: the cluster's live litres while frames stream, else the
            // server's fuel_display_l (web parity, LiveView.vue fuelView).
            // The raw PCM sender sloshes and reads below the dash, so it is
            // its own "Fuel sensor" tile.
            val (fuelShown, fuelCaption) = withFuelDisplay(shown, live = !parked, fuelDisplay, tankCapacityL)
            LiveSection(
                title = "Fuel system",
                tiles = listOf(
                    TileSpec(
                        "Fuel level", FUEL_PCT_KEY, UnitFormat.Quantity.Percent, 0,
                        scale = LiveScale(0.0, 100.0, normal = null, limit = 10.0, low = true),
                        caption = fuelCaption,
                    ),
                    TileSpec("Fuel in tank", FUEL_L_KEY, UnitFormat.Quantity.VolumeL, 1, caption = fuelCaption),
                    TileSpec("Fuel sensor", "fuel_level", UnitFormat.Quantity.Percent, 0, caption = "raw, unsmoothed"),
                    // PID 0x9D. The metric is GRAMS PER SECOND; a mass rate
                    // means nothing at a glance, so it renders as a volume
                    // rate — L/h for metric, US gal/h for imperial, exactly
                    // what the web's fmtFuelRateLh() does. The conversion
                    // lives in Quantity.FuelRateGramsPerSec; this tile used
                    // to hardcode "L/h", which was wrong for every imperial
                    // user (i.e. all of them by default).
                    //
                    // Keyed on `engine_fuel_rate`, NOT the legacy `fuel_rate`
                    // — the latter is the WiCAN's broken built-in 0x9D
                    // decoder whose 11,586 historical rows are all 0.000.
                    //
                    // 2 decimals: idle is ~0.43 gph, so 1 decimal quantises
                    // the whole idle/creep range into two steps.
                    TileSpec(
                        "Fuel rate", "engine_fuel_rate",
                        UnitFormat.Quantity.FuelRateGramsPerSec, 2,
                    ),
                    TileSpec("STFT B1", "stft_b1", UnitFormat.Quantity.Percent, 1),
                    TileSpec("LTFT B1", "ltft_b1", UnitFormat.Quantity.Percent, 1),
                    TileSpec("STFT B2", "stft_b2", UnitFormat.Quantity.Percent, 1),
                    TileSpec("LTFT B2", "ltft_b2", UnitFormat.Quantity.Percent, 1),
                    // PID 0x23 — gauge pressure, reads ~3500 kPa on the Pilot.
                    // Same Quantity as MAP, so the imperial toggle gives psi.
                    TileSpec(
                        "Fuel rail", "fuel_rail_pressure",
                        UnitFormat.Quantity.PressureKpa, 0,
                    ),
                    // PID 0x44 — commanded fuel/air EQUIVALENCE ratio (lambda),
                    // not the 14.7:1 mass ratio. 1.000 = stoich, and closed-loop
                    // cruise sits within a percent of it, so 3 decimals is the
                    // minimum that shows any movement at all. A ratio has no
                    // imperial variant.
                    TileSpec("Cmd AFR", "commanded_afr_ratio", UnitFormat.Quantity.Lambda, 3),
                ),
                metrics = fuelShown,
                muted = muted,
                ageLine = ageLine,
                system = unitSystem,

            )

            // ── Emissions ─────────────────────────────────────────────
            // Catalyst temps run ~560 °C at cruise; O2 sensor 1 is the
            // pre-cat closed-loop sensor. EGR + evap purge are commanded
            // duty percentages, not measured positions.
            LiveSection(
                title = "Emissions",
                tiles = listOf(
                    TileSpec("Cat B1", "catalyst_temp_b1", UnitFormat.Quantity.TempC, 0),
                    TileSpec("Cat B2", "catalyst_temp_b2", UnitFormat.Quantity.TempC, 0),
                    // PID 0x24, wide-range sensor. Only the LAMBDA field is
                    // shown: the same PID's voltage field is invariant in the
                    // stored data (2 distinct values across 29,103 rows, flat
                    // 2.000 for the last six weeks), so it is left unaliased
                    // at ingest and never reaches a canonical metric name.
                    // 3 decimals — closed-loop lambda lives inside ±5% of 1.
                    TileSpec("O2 S1 λ", "o2_s1_lambda", UnitFormat.Quantity.Lambda, 3),
                    // Both sit near zero for most of a drive — 0 digits would
                    // render a permanent "0".
                    TileSpec("Cmd EGR", "commanded_egr", UnitFormat.Quantity.Percent, 1),
                    TileSpec("Evap purge", "commanded_evap_purge", UnitFormat.Quantity.Percent, 1),
                ),
                metrics = shown,
                muted = muted,
                ageLine = ageLine,
                system = unitSystem,

            )

            // ── Electrical ────────────────────────────────────────────
            LiveSection(
                title = "Electrical",
                tiles = listOf(
                    // Normal is ~12.6 V resting and ~14.2 V with the alternator charging.
                    TileSpec(
                        "Battery", "control_module_voltage", UnitFormat.Quantity.Volt, 1,
                        scale = LiveScale(
                            11.0, 15.0,
                            normal = if (!parked && bridgeStatus.engineState == com.pitstop.service.EngineState.On) 14.2 else 12.6,
                            limit = 11.8, low = true,
                        ),
                    ),
                    TileSpec(
                        "Run time", "run_time_since_start", UnitFormat.Quantity.Seconds, 0,
                        text = { v, _ -> LiveFormat.runTime(v) },
                        unitless = true,
                    ),
                ),
                metrics = shown,
                muted = muted,
                ageLine = ageLine,
                system = unitSystem,

            )

            // ── Brakes (VSA, Mode 22 224005 on module 28) ────────────
            // Stored in bar, shown in whole psi in every unit system.
            LiveSection(
                title = "Brakes",
                tiles = listOf(
                    TileSpec("Brake pressure", "brake_pressure", UnitFormat.Quantity.BrakeBar, 0),
                ),
                metrics = shown,
                muted = muted,
                ageLine = ageLine,
                system = unitSystem,
            )

            // ── Vehicle (instrument cluster, Mode 22 on module 60) ────
            // Odometer prefers the cluster's own miles (equals the dash
            // exactly); the PCM odometer (km, PID 0xA6) minus the vehicle's
            // offset is only the fallback — web parity.
            val odo = odometerTile(shown, odometerOffsetKm)
            LiveSection(
                title = "Vehicle",
                tiles = listOf(
                    TileSpec(
                        "Odometer", ODOMETER_TILE_KEY, UnitFormat.Quantity.DistanceMi,
                        text = { v, sys ->
                            "%,.0f".format(UnitFormat.Quantity.DistanceMi.convert(v, sys))
                        },
                        caption = odo?.second,
                    ),
                    TileSpec("Outside air", VehicleSignals.AMBIENT_F, UnitFormat.Quantity.TempF, 0),
                ),
                metrics = odo?.let { shown + (ODOMETER_TILE_KEY to it.first) } ?: shown,
                muted = muted,
                ageLine = ageLine,
                system = unitSystem,
            )

            // ── Tires (TPMS, Mode 22 on module 26) ───────────────────
            // Whole psi in both unit systems, as on the dash. Rendered even
            // with no readings: corners say "—" (Live tiles are never hidden).
            // While live, the TPMS sensors stay asleep until the car rolls,
            // so the stream has no tire values for the first minutes. Each
            // corner falls back to the server's last reading for it
            // (/readings/latest), which TpmsGrid greys as "last, 9h ago"
            // until the sensor reports again, instead of a blank corner.
            val tireSample = { m: String -> shown[m] ?: parkedMetrics[m] }
            val tires = VehicleSignals.tpms(
                VehicleSignals.Corner.entries.associateWith { tireSample(it.pressureMetric)?.value },
                VehicleSignals.Corner.entries.associateWith { tireSample(it.tempMetric)?.value },
                placardFrontKpa,
                placardRearKpa,
                VehicleSignals.Corner.entries.associateWith { tireSample(it.pressureMetric)?.tsMs },
            )
            LiveSection(
                title = "Tires",
                tiles = emptyList(),
                metrics = shown,
                system = unitSystem,
                customBody = {
                    TpmsGrid(
                        tires, unitSystem, Modifier.padding(horizontal = 4.dp),
                        placardFrontKpa = placardFrontKpa,
                        placardRearKpa = placardRearKpa,
                        nowMs = nowMs,
                    )
                    val newest = VehicleSignals.newestPressureMs(
                        (parkedMetrics + shown).mapValues { it.value.tsMs },
                    )
                    ageLine(newest)?.let { age ->
                        Text(
                            age,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 6.dp),
                        )
                    }
                },
            )

            // ── GPS (from the phone bridge) ───────────────────────────
            // gps_speed is m/s on the wire — metric users want km/h, not
            // the raw SI value, which is why SpeedMps converts on both
            // branches. Altitude follows the same toggle (m ↔ ft), as the
            // Settings blurb has always claimed it did.
            LiveSection(
                title = "Position",
                tiles = listOf(
                    TileSpec("GPS speed", "gps_speed", UnitFormat.Quantity.SpeedMps, 0),
                    TileSpec("Altitude", "gps_alt", UnitFormat.Quantity.AltitudeM, 0),
                    TileSpec("Lat", "gps_lat", UnitFormat.Quantity.Degrees, 5),
                    TileSpec("Lon", "gps_lon", UnitFormat.Quantity.Degrees, 5),
                ),
                metrics = shown,
                muted = muted,
                ageLine = ageLine,
                system = unitSystem,

            )

            }


            battery?.let { BatteryHealthCard(it, Modifier.padding(top = 12.dp)) }
            Box(modifier = Modifier.padding(bottom = 24.dp))
        }
    }
}

/**
 * Section pattern for Live: small caps header + 3-up tile grid. Tighter
 * than SettingsSection (no card wrapper, less vertical padding) so a
 * driver glance can take in 5-6 rows at once.
 */
@Composable
private fun LiveSection(
    title: String,
    tiles: List<TileSpec>,
    metrics: Map<String, MetricSample>,
    system: String,
    customBody: (@Composable () -> Unit)? = null,
    /** Parked or stale: values in the muted text colour. */
    muted: Boolean = false,
    /** A tile's own age line (only when much older than the rest), or null. */
    ageLine: (Long?) -> String? = { null },
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(start = 4.dp, top = 12.dp, bottom = 6.dp)
            .semantics { heading() },
    )
    if (tiles.isNotEmpty()) {
        // 3-up grid for tighter density on a phone screen.
        tiles.chunked(3).forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 6.dp),
            ) {
                row.forEach { spec ->
                    val sample = metrics[spec.key]
                    SmallTile(
                        label = spec.label,
                        value = sample?.value,
                        quantity = spec.quantity,
                        digits = spec.digits,
                        system = system,
                        text = sample?.value?.let { v -> spec.text?.invoke(v, system) },
                        unitless = spec.unitless,
                        good = sample?.value?.let { v -> spec.good?.invoke(v) } == true,
                        caption = spec.caption,
                        modifier = Modifier.weight(1f),
                        asOf = ageLine(sample?.tsMs),
                        muted = muted,
                        scale = spec.scale?.let { sc ->
                            {
                                val q = spec.quantity
                                fun t(v: Double) = q.number(v, system, spec.digits) + q.unit(system).let { u -> if (u.isEmpty()) "" else " $u" }
                                ScaleBar(
                                    value = sample?.value,
                                    min = sc.min,
                                    max = sc.max,
                                    normal = sc.normal,
                                    limit = sc.limit,
                                    limitLow = sc.low,
                                    description = LiveFormat.scaleDescription(
                                        spec.label,
                                        sample?.value?.let(::t),
                                        sc.normal?.let { q.number(it, system, spec.digits) },
                                        sc.limit?.let { q.number(it, system, spec.digits) },
                                    ),
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        },
                    )
                }
                // Pad incomplete rows so weights line up.
                repeat(3 - row.size) { Box(modifier = Modifier.weight(1f)) }
            }
        }
    }
    customBody?.invoke()
}

@Composable
private fun BigGauge(
    label: String,
    value: Double?,
    unit: String,
    digits: Int = 0,
    modifier: Modifier = Modifier,
    /** Stale value: shown in the muted text colour. */
    muted: Boolean = false,
    /** Parked: "last 1,850", the value before the car stopped. */
    last: String? = null,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        // fillMaxSize is a no-op in the portrait scroll (unbounded height)
        // and centres the number in landscape drive mode's full-height card.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 18.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value?.let { "%.${digits}f".format(max(0.0, it)) } ?: "—",
                style = MaterialTheme.typography.displayLarge,
                fontWeight = FontWeight.Medium,
                color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (unit.isNotEmpty()) {
                Text(
                    unit,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (last != null) {
                Text(
                    last,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SmallTile(
    label: String,
    value: Double?,
    quantity: UnitFormat.Quantity,
    digits: Int = 1,
    system: String = "imperial",
    modifier: Modifier = Modifier,
    /** "16h ago" / "no reading" under the value while parked. */
    asOf: String? = null,
    /** Pre-formatted value for state signals (gear, cylinders); null = quantity. */
    text: String? = null,
    unitless: Boolean = false,
    /** Render the value in the "good" green (VCM engaged). */
    good: Boolean = false,
    caption: String? = null,
    /** Parked or stale: the value in the muted text colour (no alpha). */
    muted: Boolean = false,
    /** A scale bar under the value, or null. */
    scale: (@Composable () -> Unit)? = null,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val display = text ?: quantity.number(value, system, digits)
            val unit = if (unitless) "" else quantity.unit(system)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    display,
                    style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Medium,
                    color = when {
                        good -> MaterialTheme.ext.good
                        muted -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> androidx.compose.ui.graphics.Color.Unspecified
                    },
                )
                if (unit.isNotEmpty() && display != "—") {
                    Text(
                        " $unit",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            scale?.invoke()
            if (caption != null) {
                Text(
                    caption,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (asOf != null) {
                Text(
                    asOf,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Parked header: what the dimmed tiles are, and the way back to live data. */
@Composable
private fun ParkedBar(onStartBridge: () -> Unit, age: String?) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Parked · bridge off", style = MaterialTheme.typography.titleSmall)
                Text(
                    age ?: "Showing the last values the car sent",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            androidx.compose.material3.Button(colors = com.pitstop.ui.theme.accentButtonColors(), onClick = onStartBridge) { Text("Start bridge") }
        }
    }
}

/** Firmware-6 WiCAN pairing needed / in progress / failed — see BlePairing. */
@Composable
private fun PairingBanner(message: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.ext.warnContainer),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun StaleBanner(obdAgeS: Long?) {
    val age = obdAgeS?.let { s -> if (s >= 60) "${s / 60}m ${s % 60}s" else "${s}s" }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        Text(
            if (age != null) "No OBD data for $age — showing the last reading" else "No OBD data yet",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/** The Live screen's one status pill; tapping it opens the bridge sheet. */
@Composable
private fun LiveStatusPill(status: LiveFormat.Status, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Show connection details", onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        StatusPill(tone = status.tone, label = status.label, subject = "Live data")
    }
}

/**
 * Nothing has arrived yet. Explains why and offers the fix in place: a
 * Start button while the bridge is idle / errored, otherwise the bridge
 * sheet (top-bar logging chip) where the connection detail lives.
 */
@Composable
private fun LiveEmptyState(
    phase: com.pitstop.service.BridgePhase,
    onStartBridge: () -> Unit,
    onOpenBridgeStatus: () -> Unit,
    modifier: Modifier = Modifier,
    /** Firmware-6 pairing problem, which beats the generic explanation. */
    pairingMessage: String? = null,
) {
    val idle = phase == com.pitstop.service.BridgePhase.Idle ||
        phase == com.pitstop.service.BridgePhase.Error
    EmptyState(
        icon = Icons.Outlined.Speed,
        title = when {
            pairingMessage != null -> "WiCAN pairing"
            idle -> "Bridge isn't running"
            else -> "Waiting for the WiCAN"
        },
        body = if (pairingMessage != null) {
            pairingMessage
        } else if (idle) {
            "Start the bridge to stream live engine data from the dongle."
        } else {
            "The bridge is running but no engine data has arrived yet. " +
                "Turn the ignition on, or check the connection."
        },
        actionLabel = if (idle) "Start bridge" else "Check connection",
        onAction = if (idle) onStartBridge else onOpenBridgeStatus,
        primaryAction = idle,
        modifier = modifier.fillMaxSize(),
    )
}

/**
 * Instantaneous economy from the ECU fuel rate and road speed — mpg or
 * L/100 km per the unit toggle. Idle / standstill shows the burn rate
 * instead, because "0.2 mpg" at a light is true and useless.
 */
@Composable
private fun InstantEconomyTile(
    metrics: Map<String, MetricSample>,
    system: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    /** Parked: no burn to show, so "—" and "parked" rather than an idle rate. */
    parked: Boolean = false,
    muted: Boolean = false,
) {
    val rate = metrics["engine_fuel_rate"]?.value
    val speed = metrics["vehicle_speed"]?.value
    val mpg = UnitFormat.instantMpg(rate, speed)
    val (value, unit) = when {
        parked -> "—" to "parked"
        mpg != null -> UnitFormat.economyNumber(mpg, system) to UnitFormat.economyUnit(system)
        rate != null -> UnitFormat.Quantity.FuelRateGramsPerSec.number(rate, system, 2) to
            "${UnitFormat.Quantity.FuelRateGramsPerSec.unit(system)} · idle"
        else -> "—" to UnitFormat.economyUnit(system)
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = if (compact) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Instant",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                value,
                style = if (compact) MaterialTheme.typography.displaySmall else MaterialTheme.typography.displayMedium,
                color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else androidx.compose.ui.graphics.Color.Unspecified,
            )
            Text(
                " $unit",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Landscape "drive mode": what a dash-mounted phone should show. Speed and
 * RPM as two big gauges on the left, four glanceable tiles on the right,
 * nothing that scrolls. Same stale dim as portrait.
 */
@Composable
private fun DriveModeContent(
    metrics: Map<String, MetricSample>,
    system: String,
    obdAgeS: Long?,
    stale: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (stale) StaleBanner(obdAgeS)
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BigGauge(
                label = "Speed",
                value = metrics["vehicle_speed"]?.value?.let {
                    UnitFormat.Quantity.SpeedKph.convert(it, system)
                },
                unit = UnitFormat.Quantity.SpeedKph.unit(system),
                modifier = Modifier.weight(1f).fillMaxHeight(),
                muted = stale,
            )
            BigGauge(
                label = "RPM",
                value = metrics["engine_rpm"]?.value,
                unit = "",
                modifier = Modifier.weight(1f).fillMaxHeight(),
                muted = stale,
            )
            Column(
                modifier = Modifier.weight(1.1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InstantEconomyTile(metrics, system, compact = true, modifier = Modifier.weight(1f), muted = stale)
                val tiles = listOf(
                    TileSpec("Coolant", "coolant_temp", UnitFormat.Quantity.TempC, 0),
                    TileSpec("Fuel level", FUEL_PCT_KEY, UnitFormat.Quantity.Percent, 0),
                    TileSpec("Battery", "control_module_voltage", UnitFormat.Quantity.Volt, 1),
                )
                for (spec in tiles) {
                    SmallTile(
                        label = spec.label,
                        value = metrics[spec.key]?.value,
                        quantity = spec.quantity,
                        digits = spec.digits,
                        system = system,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        muted = stale,
                    )
                }
            }
        }
    }
}

/** Synthetic key of the Live odometer tile (cluster miles, or the fallback). */
private const val ODOMETER_TILE_KEY = "_odometer_display"
private const val FUEL_PCT_KEY = "_fuel_display_pct"
private const val FUEL_L_KEY = "_fuel_display_l"
private const val US_GAL_PER_L = 0.264172

/**
 * [metrics] plus the two fuel display tiles (percent and litres) and their
 * caption. While frames stream ([live]) the cluster's own `fuel_level_l` is
 * used as is; otherwise the server's pick ([display]: cluster or estimate,
 * the same figure Home shows). Never re-derives the server's rule. Neither
 * available: the tiles have no value and read "—".
 */
private fun withFuelDisplay(
    metrics: Map<String, MetricSample>,
    live: Boolean,
    display: com.pitstop.domain.FuelSnapshot?,
    tankL: Double?,
): Pair<Map<String, MetricSample>, String?> {
    // A WiCAN MQTT value may be a replayed frozen frame (ADR-025): not live.
    val cluster = if (live) metrics[VehicleSignals.FUEL_LEVEL_L]?.takeIf { !it.fromWicanMqtt } else null
    if (cluster != null) {
        val pct = tankL?.takeIf { it > 0 }?.let { (cluster.value / it * 100.0).coerceIn(0.0, 100.0) }
        val extra = buildMap {
            put(FUEL_L_KEY, cluster.copy(name = FUEL_L_KEY))
            pct?.let { put(FUEL_PCT_KEY, cluster.copy(name = FUEL_PCT_KEY, value = it)) }
        }
        return metrics + extra to "from cluster, live"
    }
    val gal = display?.usGallons ?: return metrics to null
    val ts = display.readingAtMs ?: 0L
    val extra = buildMap {
        put(FUEL_L_KEY, MetricSample(FUEL_L_KEY, gal / US_GAL_PER_L, ts))
        display.pct?.let { put(FUEL_PCT_KEY, MetricSample(FUEL_PCT_KEY, it, ts)) }
    }
    return metrics + extra to display.source.label
}

/**
 * The odometer tile's value in MILES plus its source caption. Prefers the
 * cluster's `odometer_dash` (miles, equals the dash); falls back to the PCM
 * `odometer` (km) minus the vehicle's offset. Null when neither exists.
 */
private fun odometerTile(
    metrics: Map<String, MetricSample>,
    offsetKm: Double?,
): Pair<MetricSample, String>? {
    metrics[VehicleSignals.ODOMETER_DASH]?.let { return it to "from cluster" }
    val pcm = metrics["odometer"] ?: return null
    val mi = (pcm.value - (offsetKm ?: 0.0)) * 0.621371
    return pcm.copy(value = mi) to "PCM, offset-corrected"
}
