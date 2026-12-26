package com.pitstop.ui

import com.pitstop.ui.status.spelledOut
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeCarTextTest {
    @Test fun `corner codes are spelled out as on the drawing`() {
        assertEquals("Front right is 3 psi lower than the others", spelledOut("FR is 3 psi lower than the others"))
        assertEquals("Front left, front right and rear left are low", spelledOut("FL, FR and RL are low"))
        assertEquals("2 tires under the 35 psi placard", spelledOut("2 tires under the 35 psi placard"))
    }
}
