package com.pitstop.domain

import com.pitstop.domain.CarView.Side
import com.pitstop.domain.VehicleSignals.Corner
import com.pitstop.domain.VehicleSignals.TireStatus
import com.pitstop.http.CarPhotoLayoutDto
import com.pitstop.ui.status.psiUnder
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarViewTest {
    private fun shown(vararg s: Pair<Corner, TireStatus>, psi: Map<Corner, Double?> = emptyMap()) =
        CarView.shownSide(mapOf(*s), psi, Side.Left)

    @Test fun `the picture turns only for a tire that needs attention`() {
        assertEquals(Side.Left, shown())
        assertEquals(Side.Left, shown(Corner.FR to TireStatus.UNDER_PLACARD))
        assertEquals(Side.Right, shown(Corner.FR to TireStatus.LOW))
        assertEquals(Side.Right, CarView.shownSide(emptyMap(), emptyMap(), Side.Right))
    }

    @Test fun `the worse side wins, then the lower pressure`() {
        assertEquals(Side.Left, shown(Corner.FR to TireStatus.LOW, Corner.RL to TireStatus.UNDER_INFLATED))
        val both = arrayOf(Corner.FL to TireStatus.LOW, Corner.RR to TireStatus.LOW)
        assertEquals(Side.Right, shown(*both, psi = mapOf(Corner.FL to 210.0, Corner.RR to 200.0)))
        assertEquals(Side.Left, shown(*both, psi = mapOf(Corner.FL to 200.0, Corner.RR to 210.0)))
    }

    @Test fun `parked battery is judged, a running engine is not`() {
        fun parked(v: Double) = CarView.battery(v, null, null, false, 0)!!
        assertEquals(CarView.Battery("12.28", "Half charged", BatteryHealth.Status.Fair), parked(12.28))
        assertEquals(CarView.Battery("12.65", "Fully charged", BatteryHealth.Status.Good), parked(12.65))
        assertEquals(CarView.Battery("12.10", "Low", BatteryHealth.Status.Fair), parked(12.1))
        assertEquals(BatteryHealth.Status.Low, parked(11.8).status)
        assertEquals(CarView.Battery("14.2", "Charging", null), CarView.battery(12.28, 14.2, 1_000, true, 5_000))
        assertEquals("Engine on", CarView.battery(12.28, 12.6, 1_000, true, 5_000)!!.note)
        // Old, or the engine off: back to the resting figure.
        assertEquals("12.28", CarView.battery(12.28, 14.2, 0, true, 60_000)!!.volts)
        assertEquals("12.28", CarView.battery(12.28, 12.4, 1_000, false, 5_000)!!.volts)
        assertNull(CarView.battery(null, null, null, false, 0))
    }

    @Test fun `pounds under the sticker match the numbers on screen`() {
        assertEquals("4 psi under", psiUnder(213.7, 241.3))
        assertNull(psiUnder(241.3, 241.3))
        assertNull(psiUnder(262.0, 241.3))
        assertNull(psiUnder(213.7, null))
    }

    @Test fun `server layout parses, and a short list is refused`() {
        val w = """{"tread":[0.5,0.7,0.07,0.2],"rim":[0.5,0.7,0.05,0.17]}"""
        val json = Json { ignoreUnknownKeys = true }
        fun parse(hood: String) = json.decodeFromString(
            CarPhotoLayoutDto.serializer(),
            """{"version":"a1","faces":"left","front":$w,"rear":$w,"far_front":[[0.1,0.8],[0.2,1],[0.3,0.8]],"hood":$hood}""",
        )
        assertTrue(parse("[0.16,0.35]").valid)
        assertFalse(parse("[0.16]").valid)
    }
}
