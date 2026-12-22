package com.pitstop.ui.fuel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrefillOdometerTest {
    private fun prefill(last: Double?, vararg readings: Double) =
        prefillOdometer(readings.toList(), last, maxJump = 10_000.0)

    @Test fun `takes the newest reading, which is the highest`() {
        assertEquals(1_310.0, prefill(1_000.0, 1_250.0, 1_310.0)!!, 0.0)
    }

    @Test fun `blank when nothing was driven since the last fill-up`() {
        // Prefilling the last fill-up's own value recorded a zero-mile tank.
        assertNull(prefill(1_000.0, 1_000.4))
        assertNull(prefill(1_000.0))
    }

    @Test fun `ignores readings that cannot be right but keeps the good one`() {
        assertEquals(1_250.0, prefill(1_000.0, 900.0, 1_250.0, 6_500_000.0)!!, 0.0)
    }

    @Test fun `uses the reading when there is no earlier fill-up`() {
        assertEquals(42.0, prefill(null, 42.0)!!, 0.0)
    }
}
