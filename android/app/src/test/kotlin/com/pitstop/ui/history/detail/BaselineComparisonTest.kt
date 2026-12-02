package com.pitstop.ui.history.detail

import com.pitstop.util.UnitFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class BaselineComparisonTest {

    private fun economy(tripMpg: Double, usualMpg: Double, system: String) = comparison(
        "Economy",
        UnitFormat.economyValue(tripMpg, system),
        UnitFormat.economyValue(usualMpg, system),
        higherIsBetter = UnitFormat.economyHigherIsBetter(system),
    ) { "%.1f".format(Locale.US, it) to UnitFormat.economyUnit(system) }!!

    @Test fun `metric economy percent follows the litres shown`() {
        // 24.8 mpg ≈ 9.5 L/100km, 21.2 mpg ≈ 11.1 L/100km: fewer litres, so −15 % and better.
        val c = economy(24.8, 21.2, "metric")
        assertEquals("9.5 vs 11.1 L/100km (−15%)", c.text)
        assertEquals(true, c.better)
    }

    @Test fun `imperial economy percent is in mpg`() {
        val c = economy(24.8, 21.2, "imperial")
        assertEquals("24.8 vs 21.2 mpg (+17%)", c.text)
        assertEquals(true, c.better)
        assertEquals(false, economy(18.0, 21.2, "imperial").better)
        assertEquals(false, economy(18.0, 21.2, "metric").better)
    }

    @Test fun `bucket label converts to km in metric`() {
        assertEquals("10–30 mi", bucketLabelFor("10-30 mi", "imperial"))
        assertEquals("16–48 km", bucketLabelFor("10-30 mi", "metric"))
        assertEquals("<3 km", bucketLabelFor("<2 mi", "metric"))
        assertEquals("161+ km", bucketLabelFor("100+ mi", "metric"))
    }
}
