package com.pitstop.ui.history

import com.pitstop.ui.history.detail.speedBucketLegend
import com.pitstop.ui.history.detail.speedColor
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The four shared speed buckets. The web's `speedColor` uses the same
 * cutoffs (m/s) and the same hex values; if one side changes, both must.
 */
class SpeedColorTest {

    private val stopped = 0xFF8A909B.toInt()
    private val city = 0xFF4D9DE0.toInt()
    private val suburban = 0xFFE8B33C.toInt()
    private val highway = 0xFFFF5B3A.toInt()

    @Test fun bucketsByMetresPerSecond() {
        assertEquals(stopped, speedColor(0.0))
        assertEquals(stopped, speedColor(0.99))
        assertEquals(city, speedColor(1.0))
        assertEquals(city, speedColor(9.99))
        assertEquals(suburban, speedColor(10.0))
        assertEquals(suburban, speedColor(24.59))
        assertEquals(highway, speedColor(24.6))
        assertEquals(highway, speedColor(60.0))
    }

    @Test fun unknownSpeedIsGrey() {
        assertEquals(stopped, speedColor(null))
        assertEquals(stopped, speedColor(Double.NaN))
        assertEquals(stopped, speedColor(Double.POSITIVE_INFINITY))
    }

    @Test fun legendCutoffsInUserUnit() {
        assertEquals(
            listOf("Stopped <2", "City 2–22", "Suburban 22–55", "Highway 55+ mph"),
            speedBucketLegend("imperial").map { it.first },
        )
        assertEquals(
            listOf("Stopped <4", "City 4–36", "Suburban 36–89", "Highway 89+ km/h"),
            speedBucketLegend("metric").map { it.first },
        )
        assertEquals(listOf(stopped, city, suburban, highway), speedBucketLegend("imperial").map { it.second })
    }
}
