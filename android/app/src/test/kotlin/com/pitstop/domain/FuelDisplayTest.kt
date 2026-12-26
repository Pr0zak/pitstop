package com.pitstop.domain

import com.pitstop.http.LatestReadingDto
import com.pitstop.http.VehicleDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server's fuel_display_* pick, rendered as given (never re-derived). */
class FuelDisplayTest {
    private val now = 1_800_000_000_000L
    private fun iso(msAgo: Long) = java.time.Instant.ofEpochMilli(now - msAgo).toString()

    private fun v(
        displayL: Double? = null, source: String? = null, displayAgoMs: Long = 120_000L,
        estimateL: Double? = 30.0, sensorPct: Double? = 80.0,
    ) = VehicleDto(
        id = "v", slug = "demo", name = "Demo", tank1Capacity = 19.5, fuelUnit = 1, tankCapacityL = 73.8,
        fuelLevelEstimateL = estimateL, fuelLevelEstimateUpdatedAt = iso(3 * 3_600_000L),
        fuelDisplayL = displayL, fuelDisplaySource = source, fuelDisplayAt = iso(displayAgoMs),
        latest = sensorPct?.let { mapOf("fuel_level" to LatestReadingDto(time = iso(60_000L), source = "bridge", valueNum = it)) }
            ?: emptyMap(),
    )

    @Test
    fun `cluster pick drives percent, gallons and the caption`() {
        val s = RangeMath.fuelSnapshot(v(displayL = 46.71, source = "cluster"))
        assertEquals(FuelSource.Cluster, s.source)
        assertEquals(46.71 / 73.8 * 100, s.pct!!, 1e-9)
        assertEquals(12.34, s.usGallons!!, 0.01)
        assertEquals("from cluster · 2m ago", s.caption(now))
        assertTrue(s.isEstimate) // stable: no live slosh overlay
    }

    @Test
    fun `percent is against the gauge's full mark, gallons are not`() {
        fun at(l: Double) = RangeMath.fuelSnapshot(v(displayL = l, source = "cluster").copy(fuelFullL = 69.5))
        assertEquals(100.0, at(69.5).pct!!, 1e-9)
        assertEquals(18.36, at(69.5).usGallons!!, 0.01)
        assertEquals(50.0, at(34.75).pct!!, 1e-9)
        assertEquals(100.0, at(73.8).pct!!, 1e-9) // fresh fill-up above the ceiling
    }

    @Test
    fun `car tile shows the dash level, not the raw sensor`() {
        fun s(name: String, value: Double, ts: Long, replay: Boolean = false) =
            name to com.pitstop.service.MetricSample(name, value, ts, replay)
        val raw = s("fuel_level", 91.4, now)
        fun pct(m: Map<String, com.pitstop.service.MetricSample>, full: Double? = 69.5) =
            com.pitstop.car.withDashFuelPct(m, full)["fuel_level"]!!.value
        assertEquals(100.0, pct(mapOf(raw, s("fuel_level_l", 69.5, now - 30_000L))), 1e-9)
        // Left over from before the fill-up, replayed, or no full mark: raw stays.
        assertEquals(91.4, pct(mapOf(raw, s("fuel_level_l", 12.5, now - 600_000L))), 1e-9)
        assertEquals(91.4, pct(mapOf(raw, s("fuel_level_l", 12.5, now, replay = true))), 1e-9)
        assertEquals(91.4, pct(mapOf(raw, s("fuel_level_l", 69.5, now)), full = null), 1e-9)
    }

    @Test
    fun `the phone's newer dash reading beats the server's older one`() {
        val car = v(displayL = 65.9, source = "cluster", displayAgoMs = 20 * 3_600_000L).copy(fuelFullL = 69.5)
        val s = RangeMath.fuelSnapshot(car, DashFuel(55.6, now - 20_000L))
        assertEquals(55.6 * 0.264172, s.usGallons!!, 1e-9)
        assertEquals(80.0, s.pct!!, 1e-9)
        assertEquals("Dash reading, live", com.pitstop.ui.components.RangeFormat.fuelSourceLine(s, now))
        // The raw sensor never replaces it.
        assertEquals(s, RangeMath.withLiveLevel(s, 91.4, now))
        // Parked: same reading, now with its age.
        assertEquals("Dash reading, 2h ago",
            com.pitstop.ui.components.RangeFormat.fuelSourceLine(s, now + 2 * 3_600_000L))
    }

    @Test
    fun `the server's figure stays when it is newer or the dash reading can't be used`() {
        val car = v(displayL = 65.9, source = "estimate", displayAgoMs = 3_600_000L).copy(fuelFullL = 69.5)
        val server = RangeMath.fuelSnapshot(car)
        assertEquals(server, RangeMath.fuelSnapshot(car, null))
        // A fill-up logged after the drive.
        assertEquals(server, RangeMath.fuelSnapshot(car, DashFuel(12.5, now - 7_200_000L)))
        // Bad decodes.
        assertEquals(server, RangeMath.fuelSnapshot(car, DashFuel(655.35, now)))
        assertEquals(server, RangeMath.fuelSnapshot(car, DashFuel(-1.0, now)))
        // Gauge resting at its full mark after a fill to 73 L.
        val filled = v(displayL = 73.0, source = "estimate", displayAgoMs = 3_600_000L).copy(fuelFullL = 69.5)
        assertEquals(RangeMath.fuelSnapshot(filled), RangeMath.fuelSnapshot(filled, DashFuel(69.2, now)))
        assertEquals(60.0 * 0.264172, RangeMath.fuelSnapshot(filled, DashFuel(60.0, now)).usGallons!!, 1e-9)
    }

    @Test
    fun `estimate pick says estimated`() {
        val s = RangeMath.fuelSnapshot(v(displayL = 30.0, source = "estimate", displayAgoMs = 3 * 3_600_000L))
        assertEquals(FuelSource.Estimate, s.source)
        assertEquals("estimated · 3h ago", s.caption(now))
    }

    @Test
    fun `older server without fuel_display falls back to the estimator`() {
        val s = RangeMath.fuelSnapshot(v())
        assertEquals(FuelSource.Estimate, s.source)
        assertEquals(30.0 / 73.8 * 100, s.pct!!, 1e-9)
    }

    @Test
    fun `nothing server-picked and no estimate uses the raw sensor`() {
        val s = RangeMath.fuelSnapshot(v(estimateL = null))
        assertEquals(FuelSource.Sensor, s.source)
        assertEquals(80.0, s.pct!!, 1e-9)
        assertEquals("live", s.caption(now)) // 60 s: under the 90 s "live" window
    }

    @Test
    fun `strict decode - new vehicle fields are optional and nullable`() {
        val json = Json { ignoreUnknownKeys = true }
        val full = json.decodeFromString(
            VehicleDto.serializer(),
            """{"id":"v","slug":"p","name":"P","fuel_cluster_l":46.71,"fuel_cluster_at":"2026-10-22T12:00:00Z",
               "fuel_display_l":46.71,"fuel_display_source":"cluster","fuel_display_at":"2026-10-22T12:00:00Z",
               "tire_placard_front_kpa":241.3,"tire_placard_rear_kpa":241.3}""",
        )
        assertEquals(46.71, full.fuelDisplayL!!, 0.0)
        assertEquals("cluster", full.fuelDisplaySource)
        assertEquals(241.3, full.tirePlacardRearKpa!!, 0.0)
        val nulls = json.decodeFromString(
            VehicleDto.serializer(),
            """{"id":"v","slug":"p","name":"P","fuel_cluster_l":null,"fuel_display_l":null,
               "fuel_display_source":null,"fuel_display_at":null,"tire_placard_front_kpa":null}""",
        )
        assertNull(nulls.fuelDisplaySource)
        assertNull(nulls.tirePlacardFrontKpa)
        val omitted = json.decodeFromString(VehicleDto.serializer(), """{"id":"v","slug":"p","name":"P"}""")
        assertNull(omitted.fuelDisplayL)
        assertNull(omitted.fuelClusterAt)
    }
}
