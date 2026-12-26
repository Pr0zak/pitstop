package com.pitstop.screenshots

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.ScreenOrientation
import com.pitstop.drive.UploadProgress
import com.pitstop.service.BridgePhase
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import com.pitstop.ui.components.CostPerMileCard
import com.pitstop.ui.components.MonthlySpendCard
import com.pitstop.ui.components.MpgLifetimeCard
import com.pitstop.ui.components.MpgYearChart
import com.pitstop.ui.components.TrendPage
import com.pitstop.ui.components.TrendsCarousel
import com.pitstop.ui.config.ConfigRootContent
import com.pitstop.ui.config.ConnTest
import com.pitstop.ui.config.settingsRows
import com.pitstop.ui.fuel.FuelAddContent
import com.pitstop.ui.history.FillupFilter
import com.pitstop.ui.history.FillupSortOrder
import com.pitstop.ui.history.TripsListContent
import com.pitstop.ui.history.HistorySubTab
import com.pitstop.ui.history.CarSection
import com.pitstop.ui.components.AppBarHost
import com.pitstop.ui.components.LocalAppBarHost
import com.pitstop.ui.fuel.FuelHubContent
import com.pitstop.ui.fuel.NearbyPricesCard
import com.pitstop.ui.config.PlacesKeySection
import com.pitstop.ui.config.PlacesKeyStatus
import com.pitstop.ui.config.PlacesKeyUi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import com.pitstop.ui.fuel.LogFillupSheetContent
import com.pitstop.ui.vehicle.CarContent
import com.pitstop.ui.vehicle.CodesList
import com.pitstop.ui.vehicle.ServiceContent
import com.pitstop.ui.status.BridgeSheetContent
import com.pitstop.ui.BridgeSheetState
import com.pitstop.ui.history.MergeState
import com.pitstop.ui.history.TripSelection
import com.pitstop.ui.history.TripSortOrder
import com.pitstop.ui.history.TripSourceFilter
import com.pitstop.ui.history.detail.DtcDetailContent
import com.pitstop.ui.history.detail.FillupDetailContent
import com.pitstop.ui.history.detail.StoredSeries
import com.pitstop.ui.history.detail.TripDetailContent
import com.pitstop.ui.live.LiveContent
import com.pitstop.ui.onboarding.SetupWizardContent
import com.pitstop.ui.onboarding.WizardStep
import com.pitstop.ui.status.StatusContent
import com.pitstop.ui.status.StatusUiState
import com.pitstop.ui.theme.LocalUnitSystem
import com.pitstop.ui.theme.PitstopTheme
import org.junit.Rule
import org.junit.Test

/** Renders screens from [Fixtures] at Pixel 6 size, tall enough to show a whole scroll. */
class ScreenShots {
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.copy(screenHeight = 4200, softButtons = false),
        useDeviceResolution = true,
    )

    /** The phone's text size setting at 150 %. */
    @Composable
    private fun LargeText(content: @Composable () -> Unit) {
        val d = androidx.compose.ui.platform.LocalDensity.current
        CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, 1.5f),
            content = content,
        )
    }

    private fun shot(name: String, units: String = "imperial", dark: Boolean = true, content: @Composable () -> Unit) =
        paparazzi.snapshot(name) {
            PitstopTheme(useDarkTheme = dark) {
                // Inspection mode: lazy lists skip their prefetch scheduler,
                // which layoutlib can't run (see rememberPitstopListState).
                CompositionLocalProvider(
                    LocalUnitSystem provides units,
                    LocalInspectionMode provides true,
                    // The tab shell's top bar: vehicle switcher, logging chip, gear.
                    LocalAppBarHost provides AppBarHost(Fixtures.appBar),
                ) {
                    // Same root Surface MainActivity provides, so bodies that
                    // are not inside their own Scaffold get the app's colours.
                    Surface(color = MaterialTheme.colorScheme.background) { content() }
                }
            }
        }

    // ── Home ────────────────────────────────────────────────────────
    @Test fun home() = shot("home") { home(Fixtures.home) }

    @Test fun homeMetric() = shot("home_metric", units = "metric") { home(Fixtures.home) }

    /** Home's Tires card: FR highlighted low (verified 2026-10-21 values), tappable into Tire detail. */
    @Test fun homeTires() = shot("home_tires") {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(16.dp)) {
            com.pitstop.ui.components.TiresCard(
                tires = Fixtures.homeTires.tires,
                newestMs = Fixtures.homeTires.newestMs,
                nowMs = Fixtures.NOW,
                system = "imperial",
                placardFrontKpa = Fixtures.homeTires.placardFrontKpa,
                placardRearKpa = Fixtures.homeTires.placardRearKpa,
                onClick = {},
            )
        }
    }

    /** Parked overnight, all four fine: the green line carries the readings' age. */
    @Test fun homeTiresOld() = shot("home_tires_old") {
        androidx.compose.foundation.layout.Box(Modifier.padding(16.dp)) {
            com.pitstop.ui.components.TiresCard(
                tires = com.pitstop.domain.VehicleSignals.Corner.entries.map {
                    com.pitstop.domain.VehicleSignals.Tire(it, 262.0, 22.0, low = false, tsMs = Fixtures.NOW - 12 * 3_600_000L)
                },
                newestMs = Fixtures.NOW - 12 * 3_600_000L,
                nowMs = Fixtures.NOW,
                system = "imperial",
                placardFrontKpa = Fixtures.homeTires.placardFrontKpa,
                placardRearKpa = Fixtures.homeTires.placardRearKpa,
                onClick = {},
            )
        }
    }

    /** Mid-drive: FL and FR have woken and reported; RL and RR still show last night's values, greyed. */
    @Test fun homeTiresLast() = shot("home_tires_last") {
        val fresh = Fixtures.NOW - 30_000L
        val old = Fixtures.NOW - 16 * 3_600_000L
        val ts = mapOf(
            com.pitstop.domain.VehicleSignals.Corner.FL to fresh,
            com.pitstop.domain.VehicleSignals.Corner.FR to fresh,
            com.pitstop.domain.VehicleSignals.Corner.RL to old,
            com.pitstop.domain.VehicleSignals.Corner.RR to old,
        )
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(16.dp)) {
            com.pitstop.ui.components.TiresCard(
                tires = Fixtures.homeTires.tires.map { it.copy(tsMs = ts[it.corner]) },
                newestMs = fresh,
                nowMs = Fixtures.NOW,
                system = "imperial",
                placardFrontKpa = Fixtures.homeTires.placardFrontKpa,
                placardRearKpa = Fixtures.homeTires.placardRearKpa,
                onClick = {},
            )
        }
    }

    /** The tire home-screen widget bitmaps (2×2, 2×1, stale + placard, empty). */
    @Test fun tireWidget() = shot("tire_widget") {
        val now = Fixtures.NOW
        fun snap(ageMs: Long, placard: Boolean = false) = buildMap {
            put("tire_pressure_fl", com.pitstop.data.CachedReading(213.0, now - ageMs))
            put("tire_pressure_fr", com.pitstop.data.CachedReading(196.0, now - ageMs))
            put("tire_pressure_rl", com.pitstop.data.CachedReading(209.0, now - ageMs))
            put("tire_pressure_rr", com.pitstop.data.CachedReading(205.0, now - ageMs))
            put("tire_temp_fl", com.pitstop.data.CachedReading(24.0, now - ageMs))
            put("tire_temp_fr", com.pitstop.data.CachedReading(23.0, now - ageMs))
            if (placard) {
                put("_tire_placard_front_kpa", com.pitstop.data.CachedReading(241.3, now))
                put("_tire_placard_rear_kpa", com.pitstop.data.CachedReading(241.3, now))
            }
        }
        val fresh = com.pitstop.widget.TireWidgetProvider.modelOf(snap(5 * 60_000L, placard = true), now, "imperial")
        val stale = com.pitstop.widget.TireWidgetProvider.modelOf(snap(30 * 3_600_000L, placard = true), now, "imperial")
        val empty = com.pitstop.widget.TireWidgetProvider.modelOf(emptyMap(), now, "imperial")
        // Each size on the widget's own background, at roughly launcher scale.
        @androidx.compose.runtime.Composable
        fun cell(m: com.pitstop.domain.TireWidgetModel, size: com.pitstop.widget.TireWidgetRender.Size, wDp: Int, hDp: Int) {
            androidx.compose.foundation.layout.Box(
                Modifier
                    .size(wDp.dp, hDp.dp)
                    .background(androidx.compose.ui.graphics.Color(0xFF2A2F37), androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
                    .padding(6.dp),
            ) {
                androidx.compose.foundation.Image(
                    bitmap = com.pitstop.widget.TireWidgetRender.render(m, size).asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(16.dp)) {
            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                cell(fresh, com.pitstop.widget.TireWidgetRender.Size.Tiny, 80, 80)
                cell(stale, com.pitstop.widget.TireWidgetRender.Size.Tiny, 80, 80)
                cell(empty, com.pitstop.widget.TireWidgetRender.Size.Tiny, 80, 80)
            }
            cell(fresh, com.pitstop.widget.TireWidgetRender.Size.Wide, 176, 80)
            cell(stale, com.pitstop.widget.TireWidgetRender.Size.Wide, 176, 80)
            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                cell(fresh, com.pitstop.widget.TireWidgetRender.Size.Large, 176, 176)
                cell(stale, com.pitstop.widget.TireWidgetRender.Size.Large, 176, 176)
            }
        }
    }

    /**
     * "Fuel & tires" widget (design B, polished 2026-10-22): every state at
     * 1×1, 2×1 and 2×2, on a dark and a light wallpaper with the matching
     * theme's tile and bitmap.
     */
    @Test fun comboWidgetDark() = shot("combo_b_polish_dark") { comboWidgetSheet(dark = true) }

    @Test fun comboWidgetLight() = shot("combo_b_polish_light", dark = false) { comboWidgetSheet(dark = false) }

    @Composable
    private fun comboWidgetSheet(dark: Boolean) {
        val now = Fixtures.NOW
        val min = 60_000L
        val hour = 3_600_000L
        // psi → kPa as stored: 35 = 241.3, 34 = 234.4, 32 = 220.6, 26 = 179.3.
        fun tires(fr: Double, ageMs: Long) = mapOf(
            "tire_pressure_fl" to com.pitstop.data.CachedReading(241.3, now - ageMs),
            "tire_pressure_fr" to com.pitstop.data.CachedReading(fr, now - ageMs),
            "tire_pressure_rl" to com.pitstop.data.CachedReading(234.4, now - ageMs),
            "tire_pressure_rr" to com.pitstop.data.CachedReading(241.3, now - ageMs),
            "_tire_placard_front_kpa" to com.pitstop.data.CachedReading(241.3, now),
            "_tire_placard_rear_kpa" to com.pitstop.data.CachedReading(241.3, now),
        )
        fun fuel(pct: Double, mi: Double, ageMs: Long) = com.pitstop.data.CachedFuel(pct, mi, now - ageMs, "Cluster")
        fun model(fr: Double = 241.3, pct: Double = 62.0, mi: Double = 260.0, ageMs: Long = min) =
            com.pitstop.widget.ComboWidgetProvider.modelOf(fuel(pct, mi, ageMs), tires(fr, ageMs), now, "imperial")
        val states = listOf(
            "normal" to model(),
            "tire low (amber)" to model(fr = 220.6),
            "tire under (red)" to model(fr = 179.3),
            "fuel 12 %" to model(pct = 12.0, mi = 45.0),
            "3 h old" to model(ageMs = 3 * hour),
            "1 day old" to model(ageMs = 26 * hour),
            "never read" to com.pitstop.widget.ComboWidgetProvider.modelOf(null, emptyMap(), now, "imperial"),
        )
        val tileBg = androidx.compose.ui.graphics.Color(if (dark) 0xFF2A2F37 else 0xFFF1EFF4)
        val wallpaper = if (dark) {
            androidx.compose.ui.graphics.Brush.linearGradient(listOf(androidx.compose.ui.graphics.Color(0xFF2C3E58), androidx.compose.ui.graphics.Color(0xFF07090D)))
        } else {
            androidx.compose.ui.graphics.Brush.linearGradient(listOf(androidx.compose.ui.graphics.Color(0xFFCBD8EC), androidx.compose.ui.graphics.Color(0xFFFFF3E0)))
        }
        val labelColor = androidx.compose.ui.graphics.Color(if (dark) 0xFFC9D1DC else 0xFF3B4250)

        @Composable
        fun tile(m: com.pitstop.widget.ComboWidgetRender.Model, size: com.pitstop.widget.ComboWidgetRender.Size, label: String) {
            val (wDp, hDp) = when (size) {
                com.pitstop.widget.ComboWidgetRender.Size.Tiny -> 72 to 72
                com.pitstop.widget.ComboWidgetRender.Size.Wide -> 170 to 80
                com.pitstop.widget.ComboWidgetRender.Size.Large -> 170 to 170
            }
            Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                androidx.compose.foundation.layout.Box(
                    Modifier
                        .size(wDp.dp, hDp.dp)
                        .background(tileBg, androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
                        .padding(4.dp),
                ) {
                    androidx.compose.foundation.Image(
                        bitmap = com.pitstop.widget.ComboWidgetRender.render(m, size, dark).asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                androidx.compose.material3.Text(label, color = labelColor, fontSize = androidx.compose.ui.unit.TextUnit(9f, androidx.compose.ui.unit.TextUnitType.Sp))
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.background(wallpaper).padding(12.dp),
        ) {
            for (size in com.pitstop.widget.ComboWidgetRender.Size.entries) {
                androidx.compose.material3.Text(
                    when (size) {
                        com.pitstop.widget.ComboWidgetRender.Size.Tiny -> "1×1"
                        com.pitstop.widget.ComboWidgetRender.Size.Wide -> "2×1"
                        com.pitstop.widget.ComboWidgetRender.Size.Large -> "2×2"
                    } + if (dark) " · dark" else " · light",
                    style = MaterialTheme.typography.titleSmall,
                    color = labelColor,
                )
                val perRow = if (size == com.pitstop.widget.ComboWidgetRender.Size.Tiny) 4 else 2
                for (row in states.chunked(perRow)) {
                    androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for ((label, m) in row) tile(m, size, label)
                    }
                }
            }
        }
    }

    /** Home's car: rear corners last heard 16 h ago; all fine; a car with no drawing and no readings; 1.5x text. */
    @Test fun homeCarStates() = shot("home_car_states") {
        val old = Fixtures.NOW - 16 * 3_600_000L
        val rear = setOf(com.pitstop.domain.VehicleSignals.Corner.RL, com.pitstop.domain.VehicleSignals.Corner.RR)
        val h = Fixtures.homeTires
        val fine = com.pitstop.domain.VehicleSignals.Corner.entries.map {
            com.pitstop.domain.VehicleSignals.Tire(it, 248.0, 22.0, low = false, tsMs = Fixtures.NOW - 30_000L)
        }
        val none = com.pitstop.domain.VehicleSignals.tpms(emptyMap())
        val pilot = com.pitstop.domain.CarArt.Pilot2016
        Column {
            com.pitstop.ui.status.HomeCarPanel(h.copy(tires = h.tires.map { it.copy(tsMs = if (it.corner in rear) old else Fixtures.NOW) }), pilot, Fixtures.NOW, "imperial", {})
            com.pitstop.ui.status.HomeCarPanel(h.copy(tires = fine, newestMs = Fixtures.NOW - 30_000L), pilot, Fixtures.NOW, "imperial", {})
            com.pitstop.ui.status.HomeCarPanel(com.pitstop.ui.status.HomeTires(none, null), com.pitstop.domain.CarArt.Generic, Fixtures.NOW, "imperial", {})
            val d = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, 1.5f)) {
                com.pitstop.ui.status.HomeCarPanel(h, pilot, Fixtures.NOW, "imperial", {})
            }
        }
    }

    /**
     * Home's car as a photo. The repo ships none, so these need a private one
     * (data/ is gitignored) and are skipped without it.
     */
    private fun carPhoto(): com.pitstop.data.CarPhoto {
        val dir = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "data/design/2026-12-25-car") }.firstOrNull { it.isDirectory }
        org.junit.Assume.assumeTrue("no private car photo here", dir != null)
        val bytes = java.io.File(dir, "car.png").readBytes()
        return com.pitstop.data.CarPhoto(
            "demo",
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap(),
            kotlinx.serialization.json.Json.decodeFromString(
                com.pitstop.http.CarPhotoLayoutDto.serializer(), java.io.File(dir, "pilot19.json").readText(),
            ),
        )
    }

    private fun carTires(fl: Double, fr: Double, rl: Double, rr: Double, ageMs: Long = 30_000L): com.pitstop.ui.status.HomeTires {
        val c = com.pitstop.domain.VehicleSignals.Corner.entries
        val psi = mapOf(c[0] to fl, c[1] to fr, c[2] to rl, c[3] to rr)
        return Fixtures.homeTires.copy(
            tires = com.pitstop.domain.VehicleSignals.tpms(
                psi.mapValues { it.value / com.pitstop.domain.VehicleSignals.PSI_PER_KPA }, c.associateWith { 22.0 }, 241.3, 241.3,
                c.associateWith { Fixtures.NOW - ageMs },
            ),
            newestMs = Fixtures.NOW - ageMs,
        )
    }

    @Composable
    private fun CarPhotoPanel(p: com.pitstop.data.CarPhoto, t: com.pitstop.ui.status.HomeTires, rest: Double?, live: Double? = null) =
        com.pitstop.ui.status.HomeCarPanel(
            t, com.pitstop.domain.CarArt.Pilot2016, Fixtures.NOW, "imperial", {}, photo = p,
            battery = com.pitstop.domain.CarView.battery(rest, live, Fixtures.NOW, live != null, Fixtures.NOW),
        )

    @Test fun homeCarPhoto() = carPhoto().let { p ->
        shot("home_car_photo") {
            Column {
                CarPhotoPanel(p, carTires(38.0, 31.0, 37.0, 36.0, ageMs = 6 * 3_600_000L), 12.28)
                CarPhotoPanel(p, carTires(35.0, 35.0, 36.0, 35.0), 12.6, live = 14.2)
            }
        }
    }

    @Test fun homeCarPhotoBad() = carPhoto().let { p ->
        shot("home_car_photo_bad") {
            Column {
                CarPhotoPanel(p, carTires(24.0, 30.0, 35.0, 35.0), 11.8)
                CarPhotoPanel(p, carTires(35.0, 35.0, 22.0, 35.0), null)
            }
        }
    }

    @Test fun homeCarPhotoLight() = carPhoto().let { p ->
        shot("home_car_photo_light", dark = false) { CarPhotoPanel(p, carTires(35.0, 31.0, 35.0, 35.0), 12.28) }
    }

    @Test fun homeCarPhotoLargeText() = carPhoto().let { p ->
        shot("home_car_photo_large_text") { LargeText { CarPhotoPanel(p, carTires(35.0, 31.0, 35.0, 35.0), 12.28) } }
    }

    @Test fun homeWithCarPhoto() = carPhoto().let { p ->
        shot("home_with_car_photo") { home(Fixtures.home.copy(carPhoto = p)) }
    }

    /** Metric units: temps in °C, pressures still whole psi (dash parity). */
    @Test fun homeTiresMetric() = shot("home_tires_metric", units = "metric") {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(16.dp)) {
            com.pitstop.ui.components.TiresCard(
                tires = Fixtures.homeTires.tires,
                newestMs = Fixtures.homeTires.newestMs,
                nowMs = Fixtures.NOW,
                system = "metric",
            )
        }
    }

    /** Nothing needs attention → no attention strip at all. */
    @Test fun homeQuiet() = shot("home_quiet") { home(Fixtures.homeQuiet) }

    @Test fun homeSetup() = shot("home_setup") {
        home(StatusUiState(hasServer = true, hasVehicle = false))
    }

    /** Every Trends-carousel page, stacked: the pager itself can't run
     *  under layoutlib, so the Home shot only shows page one. */
    @Test fun homeTrendPages() = shot("home_trend_pages") {
        val h = Fixtures.home
        androidx.compose.foundation.layout.Column(
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
            modifier = androidx.compose.ui.Modifier.padding(16.dp),
        ) {
            TrendsCarousel(listOf(TrendPage("MPG, last 12 months") { MpgYearChart(h.mpgMonthly!!, framed = false) }))
            TrendsCarousel(listOf(TrendPage("Lifetime MPG") { MpgLifetimeCard(h.mpgYearly!!, framed = false) }))
            TrendsCarousel(listOf(TrendPage("Cost per mile") { CostPerMileCard(h.costPerMile!!, framed = false) }))
            TrendsCarousel(listOf(TrendPage("Monthly fuel spend") { MonthlySpendCard(h.monthlySpend!!, framed = false) }))
            TrendsCarousel(
                listOf(
                    TrendPage("Fuel spend, 2026 vs 2025") {
                        com.pitstop.ui.components.SpendYoyChart(ChartFixtures.spendYoy, framed = false)
                    },
                ),
            )
        }
    }

    // ── Fuel charts (MPG over time, paid vs market, spend by year) ──
    @Test fun mpgHistory() = shot("mpg_history") { mpgHistory(com.pitstop.domain.FuelCharts.MpgSpan.ThreeYears, 30) }

    @Test fun mpgHistoryAll() = shot("mpg_history_all") { mpgHistory(com.pitstop.domain.FuelCharts.MpgSpan.All, -1) }

    @Test fun mpgHistoryMetric() = shot("mpg_history_metric", units = "metric") {
        mpgHistory(com.pitstop.domain.FuelCharts.MpgSpan.Year, 5)
    }

    @Composable
    private fun mpgHistory(span: com.pitstop.domain.FuelCharts.MpgSpan, selected: Int) =
        com.pitstop.ui.status.MpgHistoryContent(
            points = ChartFixtures.mpgMonths, span = span, onSpan = {},
            selected = selected, onSelect = {}, onBack = {},
        )

    @Test fun fuelCharts() = shot("fuel_charts") {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            com.pitstop.ui.fuel.MarketPriceCard(ChartFixtures.marketCompare)
            com.pitstop.ui.fuel.MarketPriceCard(ChartFixtures.marketCompare, initialSelected = 10)
            TrendsCarousel(
                listOf(
                    TrendPage("Fuel spend, 2026 vs 2025") {
                        com.pitstop.ui.components.SpendYoyChart(ChartFixtures.spendYoy, framed = false)
                    },
                ),
            )
            com.pitstop.ui.components.SpendYoyChart(ChartFixtures.spendYoy, initialSelected = 12)
        }
    }

    @Test fun homeFuelCards() = shot("home_fuel_cards") {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            com.pitstop.ui.fuel.MarketPriceCard(ChartFixtures.marketCompare, compact = true, onClick = {})
            com.pitstop.ui.fuel.TankMpgCard(
                com.pitstop.domain.FuelCharts.tankSeries(ChartFixtures.tankFills, zone = java.time.ZoneOffset.UTC)!!,
            )
        }
    }

    @Test fun fuelChartsMetric() = shot("fuel_charts_metric", units = "metric") {
        Column(Modifier.padding(12.dp)) {
            com.pitstop.ui.fuel.MarketPriceCard(ChartFixtures.marketCompare, initialSelected = 3)
        }
    }

    @Composable
    private fun home(ui: StatusUiState, insights: com.pitstop.ui.insights.InsightsUi = InsightsFixtures.ui) = StatusContent(
        ui = ui, uploadProgress = UploadProgress.Idle, pendingDrives = 0,
        onRefresh = {}, onSync = {}, onCancelSync = {},
        onOpenHistory = {}, onOpenSettings = {},
        insights = insights,
    )

    /**
     * Home's one Needs attention card with insights merged in: red findings
     * as rows (one, then three), the amber-only "N insights" row
     * on its own, and nothing at all when all is clear.
     */
    @Test fun homeInsights() = shot("home_insights") {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (ui in listOf(InsightsFixtures.ui, InsightsFixtures.uiThreeCritical, InsightsFixtures.uiWatchOnly, InsightsFixtures.uiAllClear)) {
                com.pitstop.ui.status.HomeAttention(
                    dtcs = emptyList(),
                    reminders = emptyList(),
                    distInMiles = true,
                    badInsights = com.pitstop.ui.insights.criticalInsights(ui.data),
                    watchInsights = com.pitstop.ui.insights.watchInsightCount(ui.data),
                )
            }
        }
    }

    // ── Tire detail (Home → Tires) ──────────────────────────────────
    private fun tireDetail(
        ui: com.pitstop.ui.tires.TireDetailUi,
        mode: com.pitstop.domain.TireHistory.PressureMode = com.pitstop.domain.TireHistory.PressureMode.Cold,
        insights: List<com.pitstop.http.InsightCardDto> = listOf(InsightsFixtures.tireLeak),
        live: com.pitstop.ui.status.HomeTires? = Fixtures.homeTires,
    ): @Composable () -> Unit = {
        com.pitstop.ui.tires.TireDetailContent(
            ui = ui, live = live, tireInsights = insights, mode = mode,
            onMode = {}, onDays = {}, onRefresh = {}, onBack = {},
            nowMs = Fixtures.NOW, zone = java.time.ZoneOffset.UTC,
        )
    }

    @Test fun tireDetail() = shot("tire_detail", content = tireDetail(TireFixtures.ui))

    @Test fun tireDetailLight() = shot("tire_detail_light", dark = false, content = tireDetail(TireFixtures.ui))

    @Test fun tireDetailAverageMetric() = shot(
        "tire_detail_average_metric",
        units = "metric",
        content = tireDetail(TireFixtures.ui, mode = com.pitstop.domain.TireHistory.PressureMode.Average),
    )

    /** Few cold readings, no placard, no tire insight. */
    @Test fun tireDetailYoung() = shot("tire_detail_young", content = tireDetail(TireFixtures.uiYoung, insights = emptyList()))

    @Test fun tireDetailStates() = shot("tire_detail_states") {
        Column {
            androidx.compose.foundation.layout.Box(Modifier.size(width = 412.dp, height = 520.dp)) {
                tireDetail(TireFixtures.uiEmpty, insights = emptyList())()
            }
            androidx.compose.foundation.layout.Box(Modifier.size(width = 412.dp, height = 520.dp)) {
                tireDetail(TireFixtures.uiLoading, insights = emptyList())()
            }
            androidx.compose.foundation.layout.Box(Modifier.size(width = 412.dp, height = 520.dp)) {
                tireDetail(TireFixtures.uiError, insights = emptyList(), live = null)()
            }
        }
    }

    @Test fun bridgeSheet() = shot("bridge_sheet") {
        BridgeSheetContent(
            state = BridgeSheetState(
                status = Fixtures.staleStatus,
                wican = com.pitstop.domain.WicanSetup.State.AutoStartOff,
                configured = true,
            ),
            onStart = {}, onStop = {}, onOpenSettings = {},
        )
    }

    // ── Live ────────────────────────────────────────────────────────
    @Test fun live() = shot("live") {
        LiveContent(Fixtures.liveMetrics, Fixtures.connected, brokerConnected = true, unitSystem = "imperial", obdAgeS = 2, driveMode = false)
    }

    /** Firmware-6 WiCAN asking for its passkey: the Live pairing banner. */
    @Test fun livePairing() = shot("live_pairing") {
        LiveContent(
            Fixtures.liveMetrics,
            Fixtures.connected.copy(blePairing = com.pitstop.service.BlePairing.InProgress),
            brokerConnected = true, unitSystem = "imperial", obdAgeS = 2, driveMode = false,
        )
    }

    /** Stale bond after a reflash: the loud "Connect WiCAN" sheet card. */
    @Test fun bridgeSheetRejected() = shot("bridge_sheet_rejected") {
        BridgeSheetContent(
            state = BridgeSheetState(
                status = Fixtures.staleStatus,
                wican = com.pitstop.domain.WicanSetup.State.BluetoothRejected,
                configured = true,
            ),
            onStart = {}, onStop = {}, onOpenSettings = {},
        )
    }

    /** The unified WiCAN card in each state the user can meet. */
    @Test fun wicanSetupStates() = shot("wican_setup_states") {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            for (ui in Fixtures.wicanStates) {
                com.pitstop.ui.components.WicanSetupCard(ui = ui, onAction = {})
            }
        }
    }

    @Test fun liveStale() = shot("live_stale") {
        LiveContent(Fixtures.liveMetrics, Fixtures.staleStatus, brokerConnected = true, unitSystem = "imperial", obdAgeS = 95, driveMode = false)
    }

    @Test fun liveLargeText() = shot("live_large_text") {
        LargeText {
            LiveContent(Fixtures.liveMetrics, Fixtures.connected, brokerConnected = true, unitSystem = "imperial", obdAgeS = 2, driveMode = false)
        }
    }

    /** Bridge off, nothing live: last server values dimmed, battery card. */
    @Test fun liveParked() = shot("live_parked") {
        val old = Fixtures.NOW - 16 * 3_600_000L
        LiveContent(
            emptyMap(), Fixtures.connected.copy(phase = BridgePhase.Idle), brokerConnected = false,
            unitSystem = "imperial", obdAgeS = null, driveMode = false,
            parkedMetrics = Fixtures.liveMetrics.filterKeys { it != "engine_rpm" && it != "vehicle_speed" }
                .mapValues { (_, m) -> m.copy(tsMs = old) },
            battery = listOf(12.15, 12.4, 11.98, 12.4, 12.2, 12.4, 12.1, 12.3, 12.0, 12.27).mapIndexed { i, v ->
                com.pitstop.ui.live.BatteryDay(java.time.LocalDate.of(2026, 9, 19).plusDays(i.toLong()), v)
            },
            nowMs = Fixtures.NOW,
        )
    }

    @Test fun liveEmpty() = shot("live_empty") {
        LiveContent(emptyMap(), Fixtures.connected.copy(phase = BridgePhase.Idle), brokerConnected = false, unitSystem = "imperial", obdAgeS = null, driveMode = false)
    }

    // ── Trips ───────────────────────────────────────────────────────
    @Test fun trips() = shot("trips") { tripsList() }

    @Test fun tripsLight() = shot("trips_light", dark = false) { tripsList() }

    @Test fun tripsMetric() = shot("trips_metric", units = "metric") { tripsList() }

    /** Ranked and narrowed: date ranges, full dates, and the note with Clear. */
    @Test fun tripsFiltered() = shot("trips_filtered") {
        tripsList(sort = TripSortOrder.FurthestFirst, filter = TripSourceFilter.Phone)
    }

    @Test fun tripsFilterSheet() = shot("trips_filter_sheet") {
        com.pitstop.ui.history.TripFilterOptions(TripSortOrder.RecentFirst, TripSourceFilter.All, true, {}, {}, {})
    }

    /** Flags, idle and weather at 1.5x text. */
    @Test fun tripsLargeText() = shot("trips_large_text") {
        val d = androidx.compose.ui.platform.LocalDensity.current
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, 1.5f),
        ) { tripsList() }
    }

    @Test fun homeOilDue() = shot("home_oil_due") { home(Fixtures.home.copy(oilLife = com.pitstop.ui.components.OilLife(5.0, Fixtures.NOW - 7_200_000))) }

    @Test fun tripsSelecting() = shot("trips_selecting") {
        tripsList(TripSelection(mode = true, ids = setOf("t2", "t3", "t5")))
    }

    /** A row swiped open: its quick-tag chips showing under it. */
    @Test fun tripsTagging() = shot("trips_tagging") { tripsList(tagging = "t2") }

    @Composable
    private fun tripsList(selection: TripSelection = TripSelection(), tagging: String? = null, sort: TripSortOrder = TripSortOrder.RecentFirst, filter: TripSourceFilter = TripSourceFilter.All) = TripsListContent(
        subTab = HistorySubTab.Trips, onSubTab = {}, ui = Fixtures.historyUi, pendingCount = 2,
        uploadProgress = UploadProgress.Idle, onSync = {}, onCancelSync = {}, onRefresh = {},
        selection = selection, mergeState = MergeState.Idle, hiddenTripIds = emptySet(),
        tripSort = sort, tripFilter = filter, towingOnly = false,
        onTripSort = {}, onTripFilter = {}, onTowingOnly = {}, onToggleSelect = {}, onLongPress = {},
        onCancelSelection = {}, onMerge = {}, onDelete = {}, onOpenTrip = {},
        taggingTripId = tagging,
    )

    // ── Fuel ────────────────────────────────────────────────────────
    @Composable
    private fun fuelTab(ui: com.pitstop.ui.history.HistoryUiState = Fixtures.historyUi, sort: FillupSortOrder = FillupSortOrder.RecentFirst) =
        FuelHubContent(
            ui = ui.copy(marketCompare = ChartFixtures.marketCompare),
            sort = sort,
            filter = FillupFilter.All,
            onPhoto = {},
            nowMs = Fixtures.NOW,
            nearbyCard = { NearbyPricesCard(Fixtures.nearbyClosed, nowMs = Fixtures.NOW) },
        )

    @Test fun fuelHub() = shot("fuel_hub") { fuelTab() }

    @Test fun fuelHubLight() = shot("fuel_hub_light", dark = false) { fuelTab() }

    @Test fun fuelHubMetric() = shot("fuel_hub_metric", units = "metric") { fuelTab() }

    @Test fun fuelHubLargeText() = shot("fuel_hub_large_text") { LargeText { fuelTab() } }

    @Test fun fuelHubRanked() = shot("fuel_hub_ranked") { fuelTab(sort = FillupSortOrder.BestMpg) }

    /** New car: no reading, no fill-ups, no photo reader. */
    @Test fun fuelHubEmpty() = shot("fuel_hub_empty") {
        FuelHubContent(
            ui = com.pitstop.ui.history.HistoryUiState(), sort = FillupSortOrder.RecentFirst, filter = FillupFilter.All, nowMs = Fixtures.NOW,
        )
    }

    @Test fun fuelMarketOpen() = shot("fuel_market_open") {
        Column {
            com.pitstop.ui.fuel.MarketPriceRow(ChartFixtures.marketCompare, open = true, onToggle = {}, initialSelected = 10)
        }
    }

    @Test fun fuelFilterSheet() = shot("fuel_filter_sheet") {
        com.pitstop.ui.fuel.FillupFilterOptions(FillupSortOrder.BestMpg, FillupFilter.All, {}, {})
    }

    @Test fun nearbyPrices() = shot("nearby_prices") {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NearbyPricesCard(Fixtures.nearbyClosed, nowMs = Fixtures.NOW)
            NearbyPricesCard(Fixtures.nearbyExpanded.copy(open = true), nowMs = Fixtures.NOW)
            NearbyPricesCard(Fixtures.nearbyVehicle.copy(open = true), nowMs = Fixtures.NOW)
        }
    }

    @Test fun nearbyPricesStates() = shot("nearby_prices_states") {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (s in listOf(
                Fixtures.nearbyNoKey, Fixtures.nearbyNoLocation, Fixtures.nearbyQuota,
                Fixtures.nearbyUpstream, Fixtures.nearbyEmpty, Fixtures.nearbyLoading, Fixtures.nearbyFailed,
            )) {
                NearbyPricesCard(s.copy(open = true), nowMs = Fixtures.NOW)
            }
        }
    }

    @Test fun nearbyPricesMetric() = shot("nearby_prices_metric", units = "metric") {
        Column(Modifier.padding(12.dp)) { NearbyPricesCard(Fixtures.nearbyOk, nowMs = Fixtures.NOW) }
    }

    @Test fun settingsPlacesKey() = shot("settings_places_key") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PlacesKeySection(PlacesKeyUi(status = PlacesKeyStatus.Loaded(keySet = false, monthCalls = 0, monthlyCap = 900)))
            PlacesKeySection(
                PlacesKeyUi(status = PlacesKeyStatus.Loaded(keySet = true, monthCalls = 37, monthlyCap = 900), draft = "demo-key"),
            )
            PlacesKeySection(PlacesKeyUi(status = PlacesKeyStatus.Unsupported))
        }
    }

    @Test fun logFillupSheet() = shot("log_fillup_sheet") {
        LogFillupSheetContent(form = Fixtures.quickForm, more = false)
    }

    @Test fun logFillupSheetPhoto() = shot("log_fillup_sheet_photo") {
        LogFillupSheetContent(
            form = Fixtures.quickForm, more = false,
            photo = com.pitstop.ui.fuel.FillupPhotoUi(com.pitstop.ai.PhotoModel.Ready, note = "Read from photo. The numbers add up."),
        )
    }

    @Test fun logFillupSheetPhotoWarn() = shot("log_fillup_sheet_photo_warn") {
        LogFillupSheetContent(
            form = Fixtures.quickForm, more = false,
            photo = com.pitstop.ui.fuel.FillupPhotoUi(
                com.pitstop.ai.PhotoModel.Ready, note = "These numbers don't add up. Check them against the pump.", warn = true,
            ),
        )
    }

    @Test fun logFillupSheetMore() = shot("log_fillup_sheet_more") {
        LogFillupSheetContent(form = Fixtures.quickForm, more = true)
    }

    // ── Car ─────────────────────────────────────────────────────────
    @Test fun carCodes() = shot("car_codes") {
        CarContent(section = CarSection.Codes, onSection = {}, codes = {
            CodesList(
                state = com.pitstop.ui.history.HistoryListState(data = Fixtures.carDtcs),
                lastRefresh = Fixtures.historyUi.lastRefresh, onRefresh = {}, onOpen = { _, _ -> },
            )
        })
    }

    @Test fun carCodesMany() = shot("car_codes_many") {
        CarContent(section = CarSection.Codes, onSection = {}, codes = {
            CodesList(
                state = com.pitstop.ui.history.HistoryListState(
                    data = Fixtures.carDtcs + Fixtures.carDtcs.first().copy(id = "m1", code = "P0300", description = null) +
                        Fixtures.carDtcs.first().copy(id = "m2", code = "P1234", description = null),
                ),
                lastRefresh = Fixtures.historyUi.lastRefresh, onRefresh = {}, onOpen = { _, _ -> },
            )
        })
    }

    @Test fun carServiceLargeText() = shot("car_service_large_text") {
        LargeText {
            CarContent(section = CarSection.Service, onSection = {}, service = { ServiceContent(Fixtures.serviceWithReminders) })
        }
    }

    /** Nothing being confirmed, and the car asking for an oil change. */
    @Test fun carServiceOilDue() = shot("car_service_oil_due") {
        CarContent(section = CarSection.Service, onSection = {}, service = { ServiceContent(Fixtures.serviceOilDue) })
    }

    @Test fun carService() = shot("car_service") {
        CarContent(section = CarSection.Service, onSection = {}, service = { ServiceContent(Fixtures.serviceWithReminders) })
    }

    @Test fun carServicePresets() = shot("car_service_presets") {
        CarContent(section = CarSection.Service, onSection = {}, service = { ServiceContent(Fixtures.serviceEmpty) })
    }

    // ── Insights ────────────────────────────────────────────────────
    private fun insights(ui: com.pitstop.ui.insights.InsightsUi, group: String? = null, expanded: Set<String> = emptySet()): @Composable () -> Unit = {
        com.pitstop.ui.insights.InsightsContent(
            ui = ui, group = group, onGroup = {}, expandedHow = expanded, onToggleHow = {},
            onRefresh = {}, onBack = {},
        )
    }

    @Test fun insights() = shot("insights", content = insights(InsightsFixtures.ui))

    @Test fun insightsLight() = shot("insights_light", dark = false, content = insights(InsightsFixtures.ui))

    @Test fun insightsEngine() = shot("insights_engine", content = insights(InsightsFixtures.ui, group = "engine", expanded = setOf("battery")))

    @Test fun insightsAllClear() = shot("insights_all_clear", content = insights(InsightsFixtures.uiAllClear))

    @Test fun insightsLoading() = shot("insights_loading", content = insights(InsightsFixtures.uiLoading))

    @Test fun insightsError() = shot("insights_error", content = insights(InsightsFixtures.uiError))

    /** Every card in a plain column (the lazy list only lays out what fits). */
    @Test fun insightCards() = shot("insight_cards") {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (c in listOf(InsightsFixtures.bestSpeed, InsightsFixtures.fillDay, InsightsFixtures.tireLeak, InsightsFixtures.priceVsMarket, InsightsFixtures.warmup, InsightsFixtures.misfires)) {
                com.pitstop.ui.insights.InsightCard(card = c, howExpanded = c.id == "tire_leak", onToggleHow = {})
            }
        }
    }

    @Test fun insightCardsLight() = shot("insight_cards_light", dark = false) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (c in listOf(InsightsFixtures.shortTrips, InsightsFixtures.trimSplit, InsightsFixtures.battery, InsightsFixtures.fillDay)) {
                com.pitstop.ui.insights.InsightCard(card = c, howExpanded = false, onToggleHow = {})
            }
        }
    }

    @Test fun carInsightsEntry() = shot("car_insights_entry") {
        CarContent(
            section = CarSection.Service, onSection = {},
            service = { ServiceContent(Fixtures.serviceWithReminders) },
            insightsEntry = { com.pitstop.ui.insights.InsightsEntryRow(InsightsFixtures.ui, onOpen = {}) },
        )
    }

    @Test fun insightsEntryStates() = shot("insights_entry_states") {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            com.pitstop.ui.insights.InsightsEntryRow(InsightsFixtures.ui, onOpen = {})
            com.pitstop.ui.insights.InsightsEntryRow(InsightsFixtures.uiAllClear, onOpen = {})
            com.pitstop.ui.insights.InsightsEntryRow(InsightsFixtures.uiLoading, onOpen = {})
            com.pitstop.ui.insights.InsightsEntryRow(InsightsFixtures.uiError, onOpen = {})
        }
    }

    // ── Details ─────────────────────────────────────────────────────
    @Test fun tripDetail() = shot("trip_detail") { tripDetail("imperial") }

    @Test fun tripDetailMetric() = shot("trip_detail_metric", units = "metric") { tripDetail("metric") }

    @Composable
    private fun tripDetail(units: String) = TripDetailContent(
        trip = Fixtures.tripDetail, route = emptyList(), baseline = Fixtures.baseline,
        unitSystem = units, storedSeries = StoredSeries(loaded = true, metrics = null),
        onPersistSeries = {}, onOpenDtc = { _, _ -> }, onOpenMap = {}, onEdit = {},
    )

    /** Trip-detail Tires card: shared-axis psi chart + start→end summary, FR LOW. */
    @Test fun tripTires() = shot("trip_tires") {
        androidx.compose.foundation.layout.Box(Modifier.padding(16.dp)) {
            com.pitstop.ui.history.detail.TripTiresCard(
                samples = Fixtures.tripDetail.samples,
                tires = Fixtures.tripTires,
                system = "imperial",
            )
        }
    }

    @Test fun fillupDetail() = shot("fillup_detail") {
        FillupDetailContent(fillup = Fixtures.fillups[0], context = Fixtures.fillups)
    }

    @Test fun dtcDetail() = shot("dtc_detail") {
        DtcDetailContent(entry = Fixtures.dtcTimeline, onOpenTrip = {})
    }

    /** A code that isn't in the bundled table: the honest family fallback. */
    @Test fun dtcDetailUnknown() = shot("dtc_detail_unknown") {
        DtcDetailContent(
            entry = Fixtures.dtcTimeline.copy(code = "P1456", description = "EVAP control system leak (fuel tank)"),
            onOpenTrip = {},
        )
    }

    // ── Fuel ────────────────────────────────────────────────────────
    @Test fun fuelAdd() = shot("fuel_add") { FuelAddContent(form = Fixtures.fuelForm) }

    @Test fun fuelAddErrors() = shot("fuel_add_errors") { FuelAddContent(form = Fixtures.fuelFormErrors) }

    @Test fun fuelAddMetric() = shot("fuel_add_metric", units = "metric") {
        FuelAddContent(form = Fixtures.fuelForm.copy(volume = "52.39", pricePerVolume = "0.866", odometer = "123795", lastOdometer = 123_293.0))
    }

    // ── Settings + setup ────────────────────────────────────────────
    @Test fun settingsRoot() = shot("settings_root") {
        ConfigRootContent(
            rows = settingsRows(
                form = Fixtures.settingsForm,
                connTest = ConnTest.Ok(emptyList()),
                autoStartStatus = Fixtures.autoStart,
                latestIsNewer = false,
                installedByPlay = true,
            ),
            autoStartStatus = Fixtures.autoStart,
            pairing = false,
        )
    }

    @Test fun wizardConnect() = shot("wizard_connect") {
        SetupWizardContent(
            step = WizardStep.Connect, form = Fixtures.wizardForm, connTest = ConnTest.Idle,
            permissionsAsked = false, companionSupported = true, companionPaired = false, pairing = false,
        )
    }

    @Test fun wizardVehicle() = shot("wizard_vehicle") {
        SetupWizardContent(
            step = WizardStep.Vehicle, form = Fixtures.wizardForm.copy(vehicleSlug = "demo"),
            connTest = Fixtures.wizardVehicles,
            permissionsAsked = false, companionSupported = true, companionPaired = false, pairing = false,
        )
    }

    @Test fun wizardPermissions() = shot("wizard_permissions") {
        SetupWizardContent(
            step = WizardStep.Permissions, form = Fixtures.wizardForm, connTest = Fixtures.wizardVehicles,
            permissionsAsked = false, companionSupported = true, companionPaired = false, pairing = false,
        )
    }
}

/** Live's landscape "drive mode" needs a landscape device. */
class LandscapeShots {
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.copy(
            screenWidth = 2400,
            screenHeight = 1080,
            orientation = ScreenOrientation.LANDSCAPE,
            softButtons = false,
        ),
        useDeviceResolution = true,
    )

    @Test fun liveDriveMode() = paparazzi.snapshot("live_drive_mode") {
        PitstopTheme {
            Surface(color = MaterialTheme.colorScheme.background) {
            LiveContent(Fixtures.liveMetrics, Fixtures.connected, brokerConnected = true, unitSystem = "imperial", obdAgeS = 1, driveMode = true)
            }
        }
    }
}
