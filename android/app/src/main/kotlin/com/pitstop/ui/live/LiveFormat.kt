package com.pitstop.ui.live

import com.pitstop.service.BridgePhase
import com.pitstop.service.BridgeStatus
import com.pitstop.service.EngineState
import com.pitstop.ui.components.PillTone
import com.pitstop.ui.status.parkedFor
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Pure wording for the Live screen, kept out of the composables so it is
 * unit-tested and matches the web's Live page (views/LiveView.vue).
 */
internal object LiveFormat {

    /** The one status pill: a plain word and its tone. */
    data class Status(val label: String, val tone: PillTone)

    /**
     * One pill instead of five (BLE / broker / engine / OBD age / in car):
     * Live, "Live · 12 s behind", Connecting…, Connection lost or Parked.
     * The detail lives in the bridge sheet the pill opens.
     */
    fun status(phase: BridgePhase, obdAgeS: Long?, parked: Boolean): Status = when {
        parked || phase == BridgePhase.Idle -> Status("Parked", PillTone.Neutral)
        phase == BridgePhase.Scanning || phase == BridgePhase.Connecting -> Status("Connecting…", PillTone.Connecting)
        phase == BridgePhase.Disconnected || phase == BridgePhase.Error -> Status("Connection lost", PillTone.Offline)
        obdAgeS == null -> Status("Connecting…", PillTone.Connecting)
        obdAgeS < 5 -> Status("Live", PillTone.Healthy)
        obdAgeS < 60 -> Status("Live · $obdAgeS s behind", PillTone.Degraded)
        else -> Status("Connection lost", PillTone.Offline)
    }

    /** Engine run time: "45 s", "21 min", "1 h 4 min". */
    fun runTime(seconds: Double): String {
        val s = max(0L, seconds.roundToLong())
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            else -> "${s / 3600} h ${(s % 3600) / 60} min"
        }
    }

    /** The parked banner's one staleness line: "Last values from 16h ago". */
    fun parkedAge(newestMs: Long?, nowMs: Long): String? =
        newestMs?.let { "Last values from ${com.pitstop.util.DateLabel.agoMs(nowMs - it)}" }

    /** How much older than the newest reading a tile must be to show its own age. */
    const val OWN_AGE_AFTER_MS = 60 * 60_000L

    /**
     * A tile's own age line while parked, only when its reading is much
     * older than the rest (the banner already dates the newest): "3d ago".
     */
    fun tileAge(sampleMs: Long?, newestMs: Long?, nowMs: Long): String? {
        if (sampleMs == null || newestMs == null) return null
        if (newestMs - sampleMs < OWN_AGE_AFTER_MS) return null
        return com.pitstop.util.DateLabel.agoMs(nowMs - sampleMs)
    }

    /** The small muted "last 1,850" under a parked hero gauge. */
    fun lastValue(v: Double?): String? = v?.let { "last " + String.format(Locale.US, "%,.0f", max(0.0, it)) }

    /** "Coolant 196 °F, normal 194, limit 230" — the scale bar's spoken summary. */
    fun scaleDescription(label: String, valueText: String?, normalText: String?, limitText: String?): String =
        buildString {
            append(label)
            append(' ')
            append(valueText ?: "no reading")
            normalText?.let { append(", normal ").append(it) }
            limitText?.let { append(", limit ").append(it) }
        }

    /** The bridge sheet's signal list, one plain-words line each. */
    fun signals(status: BridgeStatus, nowMs: Long): List<Pair<String, String>> {
        val ble = when (status.phase) {
            BridgePhase.Idle -> "Off"
            BridgePhase.Scanning -> "Looking for it"
            BridgePhase.Connecting -> "Connecting"
            BridgePhase.Connected -> "Connected"
            BridgePhase.Disconnected -> "Dropped, retrying"
            BridgePhase.Error -> "Stopped with an error"
        }
        val engine = when (status.engineState) {
            EngineState.On -> "Running"
            EngineState.Off -> "Off"
            EngineState.Unknown -> "Not known yet"
        }
        val data = status.lastObdFrameAtMs?.let {
            val s = ((nowMs - it) / 1000L).coerceAtLeast(0L)
            if (s < 60) "$s s ago" else com.pitstop.util.DateLabel.agoMs(nowMs - it)
        } ?: "None yet"
        return listOf(
            "Bluetooth to WiCAN" to ble,
            "Server link" to if (status.brokerConnected) "Connected" else "Not connected",
            "Engine" to engine,
            "Latest engine reading" to data,
            "In car" to if (status.inCar) "Yes" else "No",
        )
    }
}
