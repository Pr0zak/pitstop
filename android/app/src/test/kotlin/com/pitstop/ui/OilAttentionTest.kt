package com.pitstop.ui

import com.pitstop.ui.components.OilLife
import com.pitstop.ui.status.oilNeedsAttention
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OilAttentionTest {
    @Test fun `oil joins the warnings at 15 percent and below`() {
        assertFalse(oilNeedsAttention(OilLife(16.0, 0)))
        assertTrue(oilNeedsAttention(OilLife(15.0, 0)))
        assertTrue(oilNeedsAttention(OilLife(5.0, 0)))
        assertFalse(oilNeedsAttention(OilLife(Double.NaN, 0)))
    }
}
