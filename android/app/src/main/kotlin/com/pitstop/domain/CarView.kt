package com.pitstop.domain

import com.pitstop.domain.VehicleSignals.Corner
import com.pitstop.domain.VehicleSignals.TireStatus
import java.util.Locale

/** What Home's car photo shows: which side, and the battery's line. */
object CarView {
    enum class Side { Left, Right }

    fun side(c: Corner): Side = if (c == Corner.FL || c == Corner.RL) Side.Left else Side.Right

    private fun rank(s: TireStatus?) = when (s) {
        TireStatus.UNDER_INFLATED -> 2
        TireStatus.LOW -> 1
        else -> 0
    }

    /**
     * The side to show: the one with the worst tire that needs attention, the
     * lower pressure deciding a tie. With nothing wrong, the side the
     * picture was taken from.
     */
    fun shownSide(status: Map<Corner, TireStatus>, pressureKpa: Map<Corner, Double?>, native: Side): Side {
        val worst = Corner.entries
            .filter { rank(status[it]) > 0 }
            .minWithOrNull(compareBy({ -rank(status[it]) }, { pressureKpa[it] ?: Double.MAX_VALUE }))
            ?: return native
        return side(worst)
    }

    data class Battery(val volts: String, val note: String, val status: BatteryHealth.Status?)

    /** A live sample older than this no longer says the engine is running. */
    private const val LIVE_MS = 60_000L

    /** Above this the alternator is charging; no resting battery reads this high. */
    private const val CHARGING_V = 13.2

    /**
     * Engine running: the live voltage, never judged, because it is the
     * alternator's. Parked: Insights' two-week resting figure, by the same
     * limits as Insights and Live. Null = nothing to show.
     */
    fun battery(restV: Double?, liveV: Double?, liveAtMs: Long?, engineOn: Boolean, nowMs: Long): Battery? {
        if (liveV != null && liveAtMs != null && engineOn && nowMs - liveAtMs < LIVE_MS) {
            return Battery(
                String.format(Locale.US, "%.1f", liveV),
                if (liveV >= CHARGING_V) "Charging" else "Engine on",
                null,
            )
        }
        val v = restV ?: return null
        val note = when {
            v >= 12.6 -> "Fully charged"
            v >= BatteryHealth.GOOD_V -> "75% charged"
            v >= 12.2 -> "Half charged"
            else -> "Low"
        }
        return Battery(String.format(Locale.US, "%.2f", v), note, BatteryHealth.status(v))
    }
}
