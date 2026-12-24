package com.pitstop.mqtt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same vectors as the backend's test_wican_layout.py. */
class WicanLayoutGuardTest {
    private val shifted = mapOf(
        "engine_rpm" to 1100.0, "gear_position" to 0.0, "atf_temp" to -37.0,
        "active_cylinders" to 0.0, "odometer_dash" to 0.0, "fuel_level_l" to 0.34,
    )
    private val good = mapOf(
        "engine_rpm" to 900.0, "gear_position" to 0.0, "atf_temp" to 12.0,
        "active_cylinders" to 6.0, "odometer_dash" to 81069.0, "fuel_level_l" to 55.2,
    )

    @Test fun `a shifted snapshot is rejected and a good one passes`() {
        val g = WicanLayoutGuard()
        assertTrue(g.shifted(shifted))
        assertFalse(g.shifted(good))
    }

    @Test fun `the first partial snapshot is judged by the ATF alone`() {
        assertTrue(WicanLayoutGuard().shifted(mapOf("atf_temp" to -36.0, "gear_position" to 0.0)))
    }

    @Test fun `the verdict holds for a snapshot with nothing to check`() {
        val g = WicanLayoutGuard()
        assertTrue(g.shifted(shifted))
        assertTrue(g.shifted(mapOf("fuel_level_l" to 0.34)))
    }

    @Test fun `one impossible reading is enough`() {
        assertTrue(WicanLayoutGuard().shifted(good + ("odometer_dash" to 0.0)))
    }

    @Test fun `a profile without the checked readings is untouched`() {
        assertFalse(WicanLayoutGuard().shifted(mapOf("engine_rpm" to 800.0, "intake_air_temp" to 20.0)))
    }

    @Test fun `standard readings are never dropped, misfires are`() {
        for (m in listOf("engine_rpm", "vehicle_speed", "coolant_temp", "fuel_level", "odometer")) {
            assertFalse(m, m in WicanLayoutGuard.CUSTOM_METRICS)
        }
        for (n in 1..6) assertTrue("misfire_count_$n" in WicanLayoutGuard.CUSTOM_METRICS)
    }
}
