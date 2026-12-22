package com.pitstop.ui.fuel

import org.junit.Assert.assertEquals
import org.junit.Test

class FuelTypeLabelTest {
    @Test fun `saved codes use the add form labels`() {
        assertEquals("Regular (87)", fuelTypeLabel(100))
        assertEquals("Premium (91)", fuelTypeLabel(102))
        assertEquals("Premium (93)", fuelTypeLabel(103))
        assertEquals("E85", fuelTypeLabel(300))
    }

    @Test fun `unknown codes read Type N`() {
        assertEquals("Not set", fuelTypeLabel(0))
        assertEquals("Type 2", fuelTypeLabel(2))
    }
}
