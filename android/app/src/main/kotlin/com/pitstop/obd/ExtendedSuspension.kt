package com.pitstop.obd

/**
 * Pauses Mode 22 (extended) polling after repeated ELM desyncs (`STOPPED` /
 * `?`), so the standard readings recover by themselves, and decides when to
 * try again.
 *
 * It never gives up. Until v0.1.292 the third pause of a bridge session was
 * permanent, and one session can span several drives: on 2026-12-23 two pauses
 * at lunch made the evening drive's first one the third, and tire pressure,
 * gear and ATF were gone for the whole drive. Now each pause in a drive lasts
 * longer than the one before, up to [MAX_PAUSE_MS], so a link that cannot
 * carry Mode 22 costs little, and [startDrive] starts the count again.
 */
class ExtendedSuspension {
    private val desyncs = ArrayDeque<Long>()
    private var sinceMs = 0L

    @get:Synchronized
    var suspended = false
        private set

    /** Pauses since the drive began. */
    @get:Synchronized
    var count = 0
        private set

    /** Length of the current (or latest) pause. */
    @get:Synchronized
    val pauseMs: Long
        get() = (BASE_PAUSE_MS shl (count - 1).coerceIn(0, 8)).coerceAtMost(MAX_PAUSE_MS)

    /** Record one desync. True when this one starts a pause. */
    @Synchronized
    fun noteDesync(nowMs: Long): Boolean {
        if (suspended) return false
        desyncs.addLast(nowMs)
        while (nowMs - desyncs.first() > WINDOW_MS) desyncs.removeFirst()
        if (desyncs.size < LIMIT) return false
        desyncs.clear()
        suspended = true
        sinceMs = nowMs
        count++
        return true
    }

    @Synchronized
    fun retryDue(nowMs: Long): Boolean = suspended && nowMs - sinceMs >= pauseMs

    /** End the pause. False when there was none. */
    @Synchronized
    fun resume(): Boolean {
        if (!suspended) return false
        suspended = false
        desyncs.clear()
        return true
    }

    /** A new drive or bridge session: no pause, count from zero. */
    @Synchronized
    fun startDrive() {
        suspended = false
        count = 0
        desyncs.clear()
    }

    companion object {
        const val LIMIT = 4
        const val WINDOW_MS = 30_000L
        const val BASE_PAUSE_MS = 120_000L
        const val MAX_PAUSE_MS = 600_000L
    }
}
