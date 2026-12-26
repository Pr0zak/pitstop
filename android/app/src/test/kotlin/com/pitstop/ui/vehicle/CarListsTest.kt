package com.pitstop.ui.vehicle

import com.pitstop.domain.ReminderItem
import com.pitstop.http.DtcDto
import org.junit.Assert.assertEquals
import org.junit.Test

class CarListsTest {
    private fun dtc(id: String, code: String, seen: String, cleared: String? = null) =
        DtcDto(id = id, vehicleId = "v", code = code, seenAt = seen, clearedAt = cleared)

    @Test fun `the most severe active code comes first, not the newest`() {
        val (active, cleared) = splitCodes(
            listOf(
                dtc("old", "P0171", "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z"),
                dtc("cat", "P0420", "2026-12-20T00:00:00Z"),
                dtc("misfire", "P0300", "2026-12-01T00:00:00Z"),
                dtc("new", "P0171", "2026-02-01T00:00:00Z", "2026-02-02T00:00:00Z"),
            ),
        )
        assertEquals(listOf("misfire", "cat"), active.map { it.id })
        assertEquals(listOf("new", "old"), cleared.map { it.id })
    }

    @Test fun `reminders by urgency, then by how much of the interval is used`() {
        fun r(id: String, left: Double, overdue: Boolean = false) =
            ReminderItem(id, id, null, 0.0, 0.0, null, left, null, overdue)
        val items = listOf(r("far", 9_000.0), r("half", 5_000.0), r("soon", 100.0), r("over", -50.0, overdue = true))
        val sorted = byUrgency(items, mapOf("far" to 0.1, "half" to 0.5, "soon" to 0.98, "over" to 1.0), distInMiles = true)
        assertEquals(listOf("over", "soon", "half", "far"), sorted.map { it.expenseId })
    }

    @Test fun `mid-sentence text keeps acronyms and names`() {
        assertEquals("yesterday 12:03 PM", midSentence("Yesterday 12:03 PM"))
        assertEquals("Mon 8:00 AM", midSentence("Mon 8:00 AM"))
        assertEquals("EVAP control system leak", midSentence("EVAP control system leak"))
        assertEquals("system too lean", midSentence("System too lean"))
    }
}
