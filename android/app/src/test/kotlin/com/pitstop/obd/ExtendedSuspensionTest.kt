package com.pitstop.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtendedSuspensionTest {
    private fun ExtendedSuspension.desyncBurst(atMs: Long): Boolean =
        (0 until ExtendedSuspension.LIMIT).map { noteDesync(atMs + it * 1_000L) }.last()

    @Test fun `four desyncs in the window pause, spread out they do not`() {
        val s = ExtendedSuspension()
        assertTrue(s.desyncBurst(0))
        assertTrue(s.suspended)
        val t = ExtendedSuspension()
        for (i in 0 until 20) assertFalse(t.noteDesync(i * 15_000L))
    }

    @Test fun `pauses grow to a cap and are always retried`() {
        val s = ExtendedSuspension()
        var now = 0L
        val pauses = (1..6).map {
            assertTrue(s.desyncBurst(now))
            now += 3_000L
            assertFalse(s.retryDue(now + s.pauseMs - 1))
            assertTrue(s.retryDue(now + s.pauseMs))
            now += s.pauseMs
            assertTrue(s.resume())
            s.pauseMs / 60_000L
        }
        assertEquals(listOf(2L, 4L, 8L, 10L, 10L, 10L), pauses)
    }

    /** 2026-12-23: two pauses at lunch, then the evening drive's first one. */
    @Test fun `earlier drives do not count against a new one`() {
        val s = ExtendedSuspension()
        repeat(2) { i ->
            s.desyncBurst(i * 1_000_000L)
            s.resume()
        }
        s.startDrive()
        val evening = 20_000_000L
        assertTrue(s.desyncBurst(evening))
        assertEquals(1, s.count)
        assertTrue(s.retryDue(evening + 3_000L + ExtendedSuspension.BASE_PAUSE_MS))
    }

    @Test fun `a new drive lifts a running pause`() {
        val s = ExtendedSuspension()
        s.desyncBurst(0)
        s.startDrive()
        assertFalse(s.suspended)
        assertFalse(s.resume())
    }
}
