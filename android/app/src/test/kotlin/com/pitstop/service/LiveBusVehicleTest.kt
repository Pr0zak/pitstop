package com.pitstop.service

import com.pitstop.data.isBridgeVehicle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveBusVehicleTest {
    @Test fun `live samples belong to the configured vehicle only`() {
        assertTrue(isBridgeVehicle("pilot", " pilot "))
        assertFalse(isBridgeVehicle("truck", "pilot"))
    }

    @Test fun `the last odometer outlives engine-off`() {
        val bus = BridgeStateBus()
        bus.publishMetric("odometer", 131_900.0)
        bus.clearMetrics()
        assertNull(bus.latestByMetric.value["odometer"])
        assertEquals(131_900.0, bus.lastOdometerKm!!, 0.0)
    }

    @Test fun `a replayed WiCAN odometer is not remembered`() {
        val bus = BridgeStateBus()
        bus.publishMetric("odometer", 100.0, fromWicanMqtt = true)
        assertNull(bus.lastOdometerKm)
    }
}
