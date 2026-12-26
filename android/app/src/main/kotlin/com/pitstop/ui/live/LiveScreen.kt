package com.pitstop.ui.live

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import com.pitstop.ui.components.ScaleBar
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pitstop.service.MetricSample
import android.content.res.Configuration
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BluetoothSearching
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LocalParking
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.semantics
import com.pitstop.ui.components.EmptyState
import com.pitstop.ui.components.PitstopTopAppBar
import com.pitstop.ui.components.StatusWord
import com.pitstop.ui.components.FlatRow
import com.pitstop.ui.components.SectionHead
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
    val fuelFullL by viewModel.fuelFullL.collectAsStateWithLifecycle()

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
        fuelFullL = fuelFullL,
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
    fuelFullL: Double? = null,
    nowMs: Long = System.currentTimeMillis(),
) {
    // Stale guard: once OBD has been quiet >10 s the numbers are the last
    // reading, not the current one — say so and dim them.
    val stale = metrics.isNotEmpty() && (obdAgeS == null || obdAgeS > 10)
    if (driveMode) {
        DriveModeContent(withFuelDisplay(metrics, live = true, fuelDisplay, fuelFullL).first, unitSystem, obdAgeS, stale)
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
                .padding(top = 4.dp, bottom = 24.dp),
        ) {
            // ── One status word (the detail is in the bridge sheet) ───
            val newestMs = if (parked) shown.values.maxOfOrNull { it.tsMs } else null
            if (parked) {
                ParkedRow(onStartBridge = onStartBridge, onOpen = onOpenBridgeStatus, age = LiveFormat.parkedAge(newestMs, nowMs))
            } else {
                LiveStatus(
                    LiveFormat.status(bridgeStatus.phase, obdAgeS, parked),
                    // Under a minute the status itself says how far behind it is.
                    note = if (stale && (obdAgeS == null || obdAgeS >= 60)) noDataText(obdAgeS) else null,
                    onClick = onOpenBridgeStatus,
                )
            }
            // Parked or stale values stay fully legible in the muted text
            // colour (no alpha dimming); one line above says how old they are.
            val muted = parked || stale
            val ageLine: (Long?) -> String? = { ts -> if (parked) LiveFormat.tileAge(ts, newestMs, nowMs) else null }

            bridgeStatus.blePairing.message()?.let { PairingBanner(it) }
            // ── Speed, with engine speed and economy beside it ──────────────────────────────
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
            LiveHero(
                speed = if (parked) 0.0 else speedKphRaw?.let {
                    UnitFormat.Quantity.SpeedKph.convert(speedAnim.toDouble(), unitSystem)
                },
                speedUnit = UnitFormat.Quantity.SpeedKph.unit(unitSystem),
                rpm = if (parked) 0.0 else rpmRaw?.let { rpmAnim.toDouble() },
                economy = instantEconomy(shown, unitSystem, parked),
                lastSpeed = if (parked) {
                    LiveFormat.lastValue(speedKphRaw?.takeIf { it >= 1.0 }?.let { UnitFormat.Quantity.SpeedKph.convert(it, unitSystem) })
                } else null,
                lastRpm = if (parked) LiveFormat.lastValue(rpmRaw) else null,
                muted = stale,
            )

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
                    TileSpec("Air flow", "maf_air_flow", UnitFormat.Quantity.MassFlowGramsPerSec, 1),
                    TileSpec("Manifold", "manifold_pressure", UnitFormat.Quantity.PressureKpa, 0),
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
                        "Cylinders on", VehicleSignals.ACTIVE_CYLINDERS,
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
                        muted = muted,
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
                        "Fluid temp", VehicleSignals.ATF_TEMP, UnitFormat.Quantity.TempC, 0,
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
            val (fuelShown, fuelCaption) = withFuelDisplay(shown, live = !parked, fuelDisplay, fuelFullL)
            LiveSection(
                title = "Fuel system",
                tiles = listOf(
                    TileSpec(
                        "Fuel level", FUEL_PCT_KEY, UnitFormat.Quantity.Percent, 0,
                        scale = LiveScale(0.0, 100.0, normal = null, limit = 10.0, low = true),
                        caption = fuelCaption,
                    ),
                    TileSpec("In the tank", FUEL_L_KEY, UnitFormat.Quantity.VolumeL, 1, caption = fuelCaption),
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

            // ── Electrical, brakes and vehicle ──
            // Brake pressure (VSA, Mode 22 224005 on module 28) is stored in
            // bar, shown in whole psi in every unit system. Odometer prefers
            // the cluster's own miles (equals the dash exactly); the PCM
            // odometer (km, PID 0xA6) minus the vehicle's offset is only the
            // fallback, web parity.
            val odo = odometerTile(shown, odometerOffsetKm)
            // ────────────────────────────────────────────
            LiveSection(
                title = "Electrical, brakes and vehicle",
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
                    TileSpec("Brake pressure", "brake_pressure", UnitFormat.Quantity.BrakeBar, 0),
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
                        tires, unitSystem,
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
                            modifier = Modifier.padding(top = 6.dp),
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

            battery?.let { BatteryHealthCard(it) }
        }
    }
}

/** One group on Live: hairline, heading, readings three to a row on the bare background. */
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
    SectionHead(title)
    if (tiles.isNotEmpty()) {
        // Two to a row at large text sizes, so names and units still fit.
        val perRow = if (LocalDensity.current.fontScale > 1.3f) 2 else 3
        tiles.chunked(perRow).forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            ) {
                row.forEach { spec ->
                    val sample = metrics[spec.key]
                    Reading(
                        label = spec.label,
                        value = sample?.value,
                        quantity = spec.quantity,
                        digits = spec.digits,
                        system = system,
                        text = sample?.value?.let { v -> spec.text?.invoke(v, system) },
                        unitless = spec.unitless,
                        good = sample?.value?.let { v -> spec.good?.invoke(v) } == true,
                        caption = spec.caption.takeIf { sample != null },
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
                repeat(perRow - row.size) { Box(modifier = Modifier.weight(1f)) }
            }
        }
    }
    customBody?.let { Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 14.dp)) { it() } }
}

/** Speed at arm's length; rpm and economy smaller beside it. */
@Composable
private fun LiveHero(
    speed: Double?,
    speedUnit: String,
    rpm: Double?,
    economy: Pair<String, String>,
    lastSpeed: String?,
    lastRpm: String?,
    /** Stale values: shown in the muted text colour. */
    muted: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeroNumber(speed.whole(), speedUnit, 84, "Speed", muted, lastSpeed, Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            HeroNumber(rpm.whole(), "rpm", 36, "Engine speed", muted, lastRpm)
            HeroNumber(economy.first, economy.second, 36, "Economy", muted, null)
        }
    }
}

private fun Double?.whole(): String = this?.let { "%,.0f".format(max(0.0, it)) } ?: "—"

/** A number and its unit on one baseline, with "last 47" under it while parked. */
@Composable
private fun HeroNumber(
    value: String,
    unit: String,
    size: Int,
    name: String,
    muted: Boolean,
    last: String?,
    modifier: Modifier = Modifier,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.clearAndSetSemantics { contentDescription = listOfNotNull("$name $value $unit", last).joinToString(", ") }) {
        Row {
            Text(
                value,
                style = MaterialTheme.typography.displayLarge.copy(
                    fontSize = size.sp, lineHeight = size.sp, fontFeatureSettings = "tnum",
                ),
                fontWeight = FontWeight.SemiBold,
                color = if (muted) quiet else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
            Text(
                " $unit",
                style = if (size > 50) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Normal,
                color = quiet,
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
        }
        if (last != null) Text(last, style = MaterialTheme.typography.bodyMedium, color = quiet)
    }
}

/** One reading: its name, the figure, and a scale bar where one helps. */
@Composable
private fun Reading(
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
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val display = text ?: quantity.number(value, system, digits)
        val unit = if (unitless) "" else quantity.unit(system)
        Row {
            Text(
                display,
                modifier = Modifier.alignByBaseline(),
                style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                fontWeight = FontWeight.SemiBold,
                color = when {
                    good -> MaterialTheme.ext.good
                    muted || display == "—" -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> androidx.compose.ui.graphics.Color.Unspecified
                },
            )
            if (unit.isNotEmpty() && display != "—") {
                Text(
                    " $unit",
                    modifier = Modifier.alignByBaseline(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        scale?.invoke()
        if (caption != null) {
            Text(
                caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
        if (asOf != null) {
            Text(
                asOf,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
    }
}

/** Parked header: what the grey values are, and the way back to live data. */
@Composable
private fun ParkedRow(onStartBridge: () -> Unit, onOpen: () -> Unit, age: String?) {
    FlatRow(
        icon = Icons.Outlined.LocalParking,
        title = "Parked, bridge off",
        detail = age ?: "Last values shown",
        onClickLabel = "Show connection details",
        onClick = onOpen,
    ) {
        Button(colors = com.pitstop.ui.theme.accentButtonColors(), onClick = onStartBridge) { Text("Start bridge") }
    }
}

/** Firmware-6 WiCAN pairing needed / in progress / failed — see BlePairing. */
@Composable
private fun PairingBanner(message: String) =
    FlatRow(icon = Icons.Outlined.BluetoothSearching, tint = MaterialTheme.ext.warn, title = message, detail = null)

@Composable
private fun StaleBanner(obdAgeS: Long?) =
    FlatRow(icon = Icons.Outlined.ErrorOutline, tint = MaterialTheme.ext.bad, title = noDataText(obdAgeS), detail = null)

private fun noDataText(obdAgeS: Long?): String {
    val age = obdAgeS?.let { s -> if (s >= 60) "${s / 60}m ${s % 60}s" else "${s}s" }
    return if (age != null) "No OBD data for $age" else "No OBD data yet"
}

/** Live's one status word; tapping it opens the bridge sheet. */
@Composable
private fun LiveStatus(status: LiveFormat.Status, note: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Show connection details", onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusWord(tone = status.tone, label = status.label, subject = "Live data")
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
            idle -> "Bridge not running"
            else -> "Waiting for the WiCAN"
        },
        body = pairingMessage,
        actionLabel = if (idle) "Start bridge" else "Bridge status",
        onAction = if (idle) onStartBridge else onOpenBridgeStatus,
        primaryAction = idle,
        modifier = modifier.fillMaxSize(),
    )
}

/**
 * Instantaneous economy from the ECU fuel rate and road speed as a value and
 * its unit: mpg or L/100 km per the unit toggle. Idle / standstill shows the
 * burn rate instead, because "0.2 mpg" at a light is true and useless.
 */
private fun instantEconomy(metrics: Map<String, MetricSample>, system: String, parked: Boolean = false): Pair<String, String> {
    val rate = metrics["engine_fuel_rate"]?.value
    val mpg = UnitFormat.instantMpg(rate, metrics["vehicle_speed"]?.value)
    val now = "${UnitFormat.economyUnit(system)} now"
    return when {
        // Parked: no burn to show.
        parked -> "—" to now
        mpg != null -> UnitFormat.economyNumber(mpg, system) to now
        rate != null -> UnitFormat.Quantity.FuelRateGramsPerSec.number(rate, system, 2) to
            "${UnitFormat.Quantity.FuelRateGramsPerSec.unit(system)} idle"
        else -> "—" to now
    }
}

/**
 * Landscape "drive mode": what a dash-mounted phone should show. Speed
 * biggest, then rpm and economy, then three readings; nothing that scrolls.
 * Same stale grey as portrait.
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
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeroNumber(
                metrics["vehicle_speed"]?.value?.let { UnitFormat.Quantity.SpeedKph.convert(it, system) }.whole(),
                UnitFormat.Quantity.SpeedKph.unit(system), 132, "Speed", stale, null,
                Modifier.weight(1.2f),
            )
            val economy = instantEconomy(metrics, system)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                HeroNumber(metrics["engine_rpm"]?.value.whole(), "rpm", 60, "Engine speed", stale, null)
                HeroNumber(economy.first, economy.second, 60, "Economy", stale, null)
            }
            Column(Modifier.weight(0.55f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                val tiles = listOf(
                    TileSpec("Coolant", "coolant_temp", UnitFormat.Quantity.TempC, 0),
                    TileSpec("Fuel level", FUEL_PCT_KEY, UnitFormat.Quantity.Percent, 0),
                    TileSpec("Battery", "control_module_voltage", UnitFormat.Quantity.Volt, 1),
                )
                for (spec in tiles) {
                    Reading(
                        label = spec.label,
                        value = metrics[spec.key]?.value,
                        quantity = spec.quantity,
                        digits = spec.digits,
                        system = system,
                        modifier = Modifier.fillMaxWidth(),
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
    fullL: Double?,
): Pair<Map<String, MetricSample>, String?> {
    // A WiCAN MQTT value may be a replayed frozen frame (ADR-025): not live.
    val cluster = if (live) metrics[VehicleSignals.FUEL_LEVEL_L]?.takeIf { !it.fromWicanMqtt } else null
    if (cluster != null) {
        val pct = fullL?.takeIf { it > 0 }?.let { (cluster.value / it * 100.0).coerceIn(0.0, 100.0) }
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
