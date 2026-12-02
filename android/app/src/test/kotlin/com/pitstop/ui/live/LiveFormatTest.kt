package com.pitstop.ui.live

import com.pitstop.service.BridgePhase
import com.pitstop.service.BridgeStatus
import com.pitstop.service.EngineState
import com.pitstop.ui.components.PillTone
import com.pitstop.ui.components.ScaleMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFormatTest {

    @Test fun `one pill with a plain word`() {
        assertEquals(LiveFormat.Status("Live", PillTone.Healthy), LiveFormat.status(BridgePhase.Connected, 2, parked = false))
        assertEquals("Live · 12 s behind", LiveFormat.status(BridgePhase.Connected, 12, parked = false).label)
        assertEquals("Connection lost", LiveFormat.status(BridgePhase.Connected, 90, parked = false).label)
        assertEquals("Connecting…", LiveFormat.status(BridgePhase.Connected, null, parked = false).label)
        assertEquals("Connecting…", LiveFormat.status(BridgePhase.Scanning, null, parked = false).label)
        assertEquals("Connection lost", LiveFormat.status(BridgePhase.Disconnected, 3, parked = false).label)
        assertEquals("Parked", LiveFormat.status(BridgePhase.Idle, null, parked = true).label)
    }

    @Test fun `run time reads in minutes and hours`() {
        assertEquals("45 s", LiveFormat.runTime(45.0))
        assertEquals("21 min", LiveFormat.runTime(1260.0))
        assertEquals("1 h 4 min", LiveFormat.runTime(3840.0))
        assertEquals("0 s", LiveFormat.runTime(-3.0))
    }

    @Test fun `parked staleness is one banner line plus outliers`() {
        val now = 100L * 3_600_000
        val newest = now - 16 * 3_600_000L
        assertEquals("Last values from 16 h ago", LiveFormat.parkedAge(newest, now))
        assertNull(LiveFormat.parkedAge(null, now))
        // Within the hour of the newest: no own line.
        assertNull(LiveFormat.tileAge(newest - 10 * 60_000L, newest, now))
        // Days older than the rest: keeps its own age.
        assertEquals("as of 3 d ago", LiveFormat.tileAge(now - 72 * 3_600_000L, newest, now))
        assertNull(LiveFormat.tileAge(null, newest, now))
    }

    @Test fun `last value is grouped`() {
        assertEquals("last 1,850", LiveFormat.lastValue(1850.4))
        assertNull(LiveFormat.lastValue(null))
    }

    @Test fun `scale description reads value, normal and limit`() {
        assertEquals("Coolant 196 °F, normal 194, limit 230", LiveFormat.scaleDescription("Coolant", "196 °F", "194", "230"))
        assertEquals("Fuel level no reading, limit 10", LiveFormat.scaleDescription("Fuel level", null, null, "10"))
    }

    @Test fun `scale math clamps and finds the limit side`() {
        assertEquals(0.5f, ScaleMath.fraction(82.5, 40.0, 125.0), 1e-6f)
        assertEquals(0f, ScaleMath.fraction(10.0, 40.0, 125.0), 0f)
        assertEquals(1f, ScaleMath.fraction(200.0, 40.0, 125.0), 0f)
        assertTrue(ScaleMath.atLimit(112.0, 110.0, limitLow = false))
        assertFalse(ScaleMath.atLimit(100.0, 110.0, limitLow = false))
        assertTrue(ScaleMath.atLimit(11.5, 11.8, limitLow = true))
        assertFalse(ScaleMath.atLimit(null, 11.8, limitLow = true))
    }

    @Test fun `signals spell the bridge out`() {
        val s = BridgeStatus(
            phase = BridgePhase.Connected, brokerConnected = false, engineState = EngineState.On,
            lastObdFrameAtMs = 1_000L, inCar = true,
        )
        assertEquals(
            listOf(
                "Bluetooth to WiCAN" to "Connected",
                "Server link" to "Not connected",
                "Engine" to "Running",
                "Latest engine reading" to "2 s ago",
                "In car" to "Yes",
            ),
            LiveFormat.signals(s, 3_000L),
        )
    }
}
