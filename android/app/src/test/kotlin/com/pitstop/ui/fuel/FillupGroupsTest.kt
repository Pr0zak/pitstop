package com.pitstop.ui.fuel

import com.pitstop.http.FillupDto
import com.pitstop.ui.history.FillupFilter
import com.pitstop.ui.history.FillupSortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class FillupGroupsTest {
    private val today = LocalDate.of(2026, 12, 25)

    private fun f(id: String, date: String, mpg: Double? = null, full: Boolean = true) = FillupDto(
        id = id, vehicleId = "v", fillupDate = "${date}T12:00:00Z", odo = 1.0,
        fuelVolume = 10.0, priceTotal = 30.5, isFull = full, mpg = mpg,
    )

    private val fills = listOf(
        f("a", "2026-12-20", 20.0), f("b", "2026-12-01", 24.0), f("c", "2026-11-30", full = false), f("d", "2025-12-05", 22.0),
    )

    private fun groups(sort: FillupSortOrder, filter: FillupFilter = FillupFilter.All) =
        fillupGroups(fills, sort, filter, ZoneOffset.UTC, today)

    @Test fun `date order groups by month, with the year once it is not this one`() {
        val g = groups(FillupSortOrder.RecentFirst)
        assertEquals(listOf("December", "November", "December 2025"), g.map { it.label })
        assertEquals(listOf("a", "b"), g.first().fillups.map { it.id })
        assertEquals(3, g.map { it.key }.toSet().size)
    }

    @Test fun `any other order is one ranked list over all dates`() {
        val g = groups(FillupSortOrder.BestMpg).single()
        assertEquals("All dates", g.label)
        assertEquals(listOf("b", "d", "a", "c"), g.fillups.map { it.id })
    }

    @Test fun `filters, and nothing left means no groups`() {
        assertEquals(listOf("c"), groups(FillupSortOrder.RecentFirst, FillupFilter.Partial).single().fillups.map { it.id })
        assertTrue(fillupGroups(emptyList(), FillupSortOrder.BestMpg, FillupFilter.All).isEmpty())
    }

    @Test fun `summary, note and dates`() {
        assertEquals("2 fill-ups, 20.0 gal, $61.00", fillupGroupSummary(fills.take(2), "imperial"))
        assertEquals("1 fill-up", fillupGroupSummary(listOf(fills[0].copy(fuelVolume = null, priceTotal = null)), "imperial"))
        assertNull(fillupListNote(FillupSortOrder.RecentFirst, FillupFilter.All))
        assertEquals("Best economy, full tanks", fillupListNote(FillupSortOrder.BestMpg, FillupFilter.Full))
        assertEquals("Dec 20", fillupDateLabel(fills[0].fillupDate, today, ZoneOffset.UTC))
        assertEquals("Dec 5\n2025", fillupDateLabel(fills[3].fillupDate, today, ZoneOffset.UTC))
    }
}
