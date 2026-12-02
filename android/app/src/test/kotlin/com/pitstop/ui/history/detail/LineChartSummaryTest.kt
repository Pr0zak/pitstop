package com.pitstop.ui.history.detail

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class LineChartSummaryTest {
    private fun ds(label: String, unit: String, vararg v: Pair<Long, Double>) = DisplaySeries(
        series = MetricSeries(label.lowercase(), v.map { TimedPoint(it.first, it.second) }),
        color = Color.Red,
        unitLabel = unit,
        digits = 0,
        label = label,
    )

    @Test fun `summary names the series, the span and the first peak`() {
        val speed = ds("Speed", "mph", 0L to 10.0, 900_000L to 70.4, 1_800_000L to 30.0)
        val rpm = ds("RPM", "", 0L to 800.0, 1_800_000L to 2400.0)
        assertEquals("Speed and RPM over 30 minutes, Speed peaks 70 mph", lineChartSummary(listOf(speed, rpm)))
        val gear = ds("Gear", "", 0L to 1.0, 3_900_000L to 6.0).copy(tickFormat = { "D${it.toInt()}" })
        assertEquals("Gear over 1 h 5 min, Gear peaks D6", lineChartSummary(listOf(gear)))
        assertEquals("Empty chart", lineChartSummary(emptyList()))
    }
}
