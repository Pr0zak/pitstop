package com.pitstop.service

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

enum class BridgePhase { Idle, Scanning, Connecting, Connected, Disconnected, Error }

/**
 * BLE pairing (bonding) state with the WiCAN, tracked beside [BridgePhase]
 * rather than inside it: pairing is a reason a connect is slow or failing,
 * not a link state of its own. Firmware 6 WiCANs require a Secure
 * Connections bond with a static passkey; 4.x never asks, so on 4.x this
 * stays [None].
 */
enum class BlePairing {
    None,
    /** The system passkey dialog is up (or its notification). */
    InProgress,
    /** The WiCAN wants pairing and the last attempt didn't finish it. */
    Required,
    /** Pairing ran and failed — usually a mistyped passkey. */
    Failed,
    /** We hold a bond the WiCAN refuses — it was reflashed or reset. */
    Rejected,
    ;

    /**
     * One line for the Live banner; null when nothing to say. Same words as
     * [com.pitstop.domain.WicanSetup] (no "Pair" anywhere).
     */
    fun message(): String? = when (this) {
        None -> null
        InProgress ->
            "Connecting the WiCAN. Enter the passkey from its Settings › Bluetooth page."
        Required ->
            "The WiCAN needs a Bluetooth connection with this phone."
        Failed ->
            "WiCAN Bluetooth connection failed"
        Rejected ->
            "The WiCAN no longer accepts this phone's saved Bluetooth connection."
    }

    /** Short foreground-notification text; null keeps the current one. */
    fun notificationText(): String? = when (this) {
        None -> null
        InProgress -> "Connecting the WiCAN — enter its passkey"
        Required -> "Connect WiCAN — Bluetooth passkey needed"
        Failed -> "WiCAN Bluetooth connection failed"
        Rejected -> "WiCAN rejected the saved Bluetooth connection"
    }
}

/**
 * Engine state derived from WiCAN responses, not BLE link state. Knowing whether
 * the engine is *actually running* is independent from whether we are paired:
 *   - WiCAN sleeps ~5 min after key-off; BLE drops once it sleeps. Before that
 *     drop, we'll see [Off] frames (`STOPPED`/`NO DATA`) but BLE is still up.
 *   - When the phone returns to the car after a long break, BLE may not link
 *     until the engine starts and CAN traffic wakes WiCAN.
 *   - [Unknown] is the start-up / no-data-yet state — we haven't decided yet.
 */
enum class EngineState { Unknown, On, Off }

data class BridgeStatus(
    val phase: BridgePhase = BridgePhase.Idle,
    val deviceName: String? = null,
    val deviceMac: String? = null,
    val rssi: Int? = null,
    val errorMessage: String? = null,
    /** BLE bonding with the WiCAN; see [BlePairing]. */
    val blePairing: BlePairing = BlePairing.None,
    val brokerUrl: String? = null,
    val brokerConnected: Boolean = false,
    val publishedLastMinute: Int = 0,
    val totalPublished: Long = 0,
    /**
     * Last time ANY metric sample landed on the bus — BLE OBD frame, GPS
     * fix, or WiCAN-MQTT metric. Drives the Live "last frame" indicator.
     * Do NOT use this for the ADR-017 watchdogs: GPS fixes (every 5s,
     * un-gated by engine state) and WiCAN-MQTT metrics keep it fresh
     * even when the BLE OBD link is dead — use [lastObdFrameAtMs].
     */
    val lastFrameAtMs: Long? = null,
    /**
     * Last time a parsed OBD frame arrived over the BLE link specifically
     * (written only from the OBD parsed-frame path). The OBD-quiet (60s)
     * and BLE-lost (3min) watchdogs gate on this so unrelated GPS/WiCAN
     * traffic can't defeat them (ADR-017). Also the freshness signal for
     * the BLE-3 phone_health beacon's `obd_age_s`.
     */
    val lastObdFrameAtMs: Long? = null,
    val metricsActive: Int = 0,
    /** Engine running / off / unknown — derived from OBD frames (see EngineState). */
    val engineState: EngineState = EngineState.Unknown,
    /** When the engine state was last positively asserted (ms epoch). */
    val engineStateChangedAtMs: Long? = null,
    /**
     * Phone-side "user is in the car" signal — combined Android Auto
     * projection state + the user's paired-car HFP Bluetooth profile
     * connection. Used by the adaptive BLE retry strategy and surfaced
     * as a Live-screen pill so the user can see why the bridge thinks
     * (or doesn't think) they're driving.
     */
    val inCar: Boolean = false,
    /**
     * Bytes currently sitting in the on-disk [com.pitstop.mqtt.OfflineBuffer]
     * waiting to drain. Drives the "X queued" pill in the Live view so the
     * user can see the bridge is keeping data even with no cellular.
     */
    val offlineBufferBytes: Long = 0L,
)

data class MetricSample(
    val name: String,
    val value: Double,
    val tsMs: Long,
    /**
     * True for a value that came off the WiCAN's MQTT topic. Those carry no
     * capture time, so [tsMs] is when the phone RECEIVED them — and the
     * WiCAN (firmware 6) republishes its last AutoPID frame every period
     * after key-off and while the phone holds BLE. A frame captured at the
     * start of a drive can therefore land after the drive with a fresh
     * stamp. Fine for a Live tile; never let it outrank a real reading.
     */
    val fromWicanMqtt: Boolean = false,
)

/**
 * Live tire samples that are safe to merge by timestamp: the phone's own
 * OBD poll only. WiCAN-MQTT tire values are stamped at receipt, so a
 * replayed frame would beat the server's newer reading (2026-11-16: Home
 * and the widgets showed the 06:17 frame, FR 32 psi, over the drive's
 * final FR 25 psi from 06:35).
 */
/** How long a phone-polled sample shields its metric from WiCAN-MQTT values. */
const val OWN_SAMPLE_PRIORITY_MS = 120_000L

fun Map<String, MetricSample>.ownTireSamples(): Map<String, Pair<Double, Long>> =
    filter { (k, v) -> k.startsWith("tire_") && !v.fromWicanMqtt }
        .mapValues { it.value.value to it.value.tsMs }

/**
 * Singleton in-process bus the foreground service writes to and the UI reads from.
 *
 * The Live view reads [latestByMetric] directly; nothing is round-tripped through MQTT
 * for the on-screen gauges. That is the whole point — the broker may be unreachable
 * while driving and we still want gauges.
 */
@Singleton
class BridgeStateBus @Inject constructor() {

    private val _status = MutableStateFlow(BridgeStatus())
    val status: StateFlow<BridgeStatus> = _status.asStateFlow()

    private val _latestByMetric = MutableStateFlow<Map<String, MetricSample>>(emptyMap())
    val latestByMetric: StateFlow<Map<String, MetricSample>> = _latestByMetric.asStateFlow()

    /**
     * The bridge vehicle's last polled odometer (km, engine-computer basis).
     * Survives [clearMetrics] and [reset]: a fill-up is typed with the engine
     * off, after the live values are gone and before the drive has uploaded.
     */
    @Volatile var lastOdometerKm: Double? = null
        private set

    /**
     * Engine-state merge inputs. The published [BridgeStatus.engineState]
     * is derived from these two whenever either changes, so callers
     * shouldn't write `engineState` directly — go through
     * [setBleEngineState] (BLE/OBD-derived) or [setInCarEngineHint]
     * (presence-derived, e.g. [com.pitstop.presence.InCarDetector]).
     *
     * Merge precedence (per the v0.1.176 GPS-only fix):
     *   - BLE explicit On wins
     *   - BLE explicit Off wins (the WiCAN reported STOPPED, trust it
     *     over a stale Bluetooth-headset-still-connected hint)
     *   - Otherwise (BLE Unknown / link down / collector disabled) the
     *     in-car hint becomes the source of truth so GPS-only drives
     *     transition engine state at all
     */
    @Volatile private var bleEngineState: EngineState = EngineState.Unknown
    @Volatile private var inCarEngineHint: Boolean? = null

    /**
     * External signal that an immediate BLE reconnect attempt is now
     * worth trying — e.g. WiCAN just came online via MQTT, so the
     * adaptive backoff loop should stop sleeping and try BLE now.
     * One-shot fire-and-forget; new subscribers don't replay.
     */
    private val _wakeEvents = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val wakeEvents: SharedFlow<Unit> = _wakeEvents.asSharedFlow()

    fun wakeUp() {
        _wakeEvents.tryEmit(Unit)
    }

    fun update(transform: (BridgeStatus) -> BridgeStatus) {
        _status.update(transform)
    }

    /**
     * True while the bridge is still doing real work — a live GATT link
     * (phase Connected), the engine running, or an OBD frame within the
     * BLE-lost window. The auto-stop paths — CDM presence in
     * [com.pitstop.companion.WicanCompanionService] and the
     * [com.pitstop.presence.InCarDetector] — consult this before tearing the
     * foreground service down, so a spurious "device gone / you left" signal
     * mid-drive can't seal the in-progress drive (which split one drive into
     * ~14 trips on 2026-07-18). Once everything has genuinely gone quiet
     * (parked, WiCAN asleep) it returns false and teardown proceeds.
     */
    fun isDriveLikelyActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        val s = _status.value
        if (s.phase == BridgePhase.Connected) return true
        if (s.engineState == EngineState.On) return true
        val lastObd = s.lastObdFrameAtMs ?: return false
        return (nowMs - lastObd) < BLE_LOST_WINDOW_MS
    }

    /**
     * Record the BLE/OBD view of the engine. Callers feed this from
     * the WiCAN response parser (engine-on / STOPPED), the OBD-quiet
     * watchdog, and the BLE-lost watchdog. The merged
     * [BridgeStatus.engineState] is recomputed and the change-time
     * stamp updated only when the public state actually flips.
     */
    fun setBleEngineState(state: EngineState, atMs: Long = System.currentTimeMillis()) {
        bleEngineState = state
        applyEngineMerge(atMs)
    }

    /**
     * Record the presence-detector hint that the user is in the car.
     * Used as the engine-state source of truth when BLE is disabled,
     * the link is down, or the WiCAN hasn't reported anything yet —
     * see the merge rules on [bleEngineState]. Pass `null` to clear
     * the hint (e.g. when the InCarDetector is turned off).
     */
    fun setInCarEngineHint(active: Boolean?, atMs: Long = System.currentTimeMillis()) {
        inCarEngineHint = active
        applyEngineMerge(atMs)
    }

    private fun applyEngineMerge(atMs: Long) {
        val merged = when {
            bleEngineState == EngineState.On -> EngineState.On
            bleEngineState == EngineState.Off -> EngineState.Off
            inCarEngineHint == true -> EngineState.On
            inCarEngineHint == false -> EngineState.Off
            else -> EngineState.Unknown
        }
        _status.update { cur ->
            if (cur.engineState == merged) cur
            else cur.copy(engineState = merged, engineStateChangedAtMs = atMs)
        }
    }

    fun publishMetric(name: String, value: Double, fromWicanMqtt: Boolean = false) {
        val sample = MetricSample(
            name = name, value = value, tsMs = System.currentTimeMillis(), fromWicanMqtt = fromWicanMqtt,
        )
        // While the phone polls the car itself, the WiCAN's AutoPID is paused
        // and its MQTT frames are replays: never let one overwrite a recent
        // reading from the phone's own poll (Live tiles flipped to the
        // frozen frame mid-drive).
        if (fromWicanMqtt) {
            val cur = _latestByMetric.value[name]
            if (cur != null && !cur.fromWicanMqtt && sample.tsMs - cur.tsMs < OWN_SAMPLE_PRIORITY_MS) return
        }
        if (name == "odometer" && !fromWicanMqtt) lastOdometerKm = value
        _latestByMetric.update { it + (name to sample) }
        _status.update {
            it.copy(
                lastFrameAtMs = sample.tsMs,
                metricsActive = (_latestByMetric.value.keys + name).size,
            )
        }
    }

    /**
     * Stamp the dedicated OBD-frame clock. Called ONLY from the BLE
     * parsed-frame path so the ADR-017 watchdogs and the BLE-3
     * `obd_age_s` beacon see a clock that GPS / WiCAN-MQTT traffic can't
     * keep artificially fresh.
     */
    fun recordObdFrame(atMs: Long = System.currentTimeMillis()) {
        _status.update { it.copy(lastObdFrameAtMs = atMs) }
    }

    fun reset() {
        bleEngineState = EngineState.Unknown
        inCarEngineHint = null
        _status.value = BridgeStatus()
        _latestByMetric.value = emptyMap()
    }

    /**
     * Drop every cached metric sample (Live screen goes blank). Called
     * on `engine_off` so the user doesn't see stale RPM / speed from
     * the prior drive sitting on the gauges indefinitely. The next
     * engine_on repopulates as fresh OBD frames arrive.
     */
    fun clearMetrics() {
        _latestByMetric.value = emptyMap()
        _status.update { it.copy(metricsActive = 0) }
    }

    companion object {
        /** Matches the BLE-lost watchdog window in PitstopBridgeService — an
         *  OBD frame newer than this means a drive is still plausibly live. */
        private const val BLE_LOST_WINDOW_MS = 3L * 60L * 1000L
    }
}
