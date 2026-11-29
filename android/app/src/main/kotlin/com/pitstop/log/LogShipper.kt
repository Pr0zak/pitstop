package com.pitstop.log

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings as AndroidSettings
import com.pitstop.data.SettingsRepository
import com.pitstop.http.LogBatchRequest
import com.pitstop.http.LogEntryDto
import com.pitstop.http.PitstopApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drains [LogBuffer] into the backend's `/api/logs` endpoint.
 *
 * Lifecycle: [start] is called from [com.pitstop.service.PitstopBridgeService.onCreate];
 * [stop] from `onDestroy`. The shipper outlives a single bridge "session" (start/stop
 * button) — we want logs to survive even after the bridge shuts down — so it's a
 * Singleton with its own scope, not tied to the service's coroutine scope.
 *
 * Flush triggers (whichever happens first):
 *  - 60 s tick (or 120 s when [batterySaving] is true)
 *  - buffer length >= 50
 *  - explicit [flushNow]
 *
 * Failure handling: on POST failure the batch is written to `filesDir/log-spool` and sent
 * (oldest first, before newer lines) once the server answers again; an exponential backoff
 * (2s -> 4s -> 8s ... cap 60s) gates the next attempt.
 *
 * Privacy notes:
 *  - We DO NOT include any auth token in log context. The POST itself uses the same
 *    bearer token via [com.pitstop.http.PitstopAuthInterceptor].
 *  - `device_id` is `Settings.Secure.ANDROID_ID` (or a UUID fallback). On the user's own
 *    infra this is fine; documented so it isn't surprising.
 */
@Singleton
class LogShipper @Inject constructor(
    @ApplicationContext private val context: Context,
    private val buffer: LogBuffer,
    private val api: PitstopApi,
    private val settingsRepository: SettingsRepository,
    private val json: kotlinx.serialization.json.Json,
) {

    /**
     * Batches the server did not take, as JSON files, oldest first by name.
     * Before this the batch went back into the 1000-line memory ring, so a
     * long outage (Nov 26–28 2026: both long drives) lost every line the
     * ring could not hold, and everything at process death.
     */
    private val spoolDir: java.io.File
        get() = java.io.File(context.filesDir, "log-spool").apply { mkdirs() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flushMutex = Mutex()

    @Volatile private var deviceIdCache: String? = null
    @Volatile private var loopJob: Job? = null

    /** Halve the flush rate when the BLE/MQTT layer is in a long-disconnect backoff. */
    @Volatile var batterySaving: Boolean = false

    private val _lastFlushAtMs = MutableStateFlow<Long?>(null)
    val lastFlushAtMs: StateFlow<Long?> = _lastFlushAtMs.asStateFlow()

    private val _lastFlushResult = MutableStateFlow<FlushResult?>(null)
    val lastFlushResult: StateFlow<FlushResult?> = _lastFlushResult.asStateFlow()

    /**
     * Capacity-1 conflated channel: an eager-flush trigger from any source coalesces with
     * pending triggers, and the loop wakes immediately. Used instead of a busy-wait poll.
     */
    private val triggerChannel = Channel<Unit>(capacity = Channel.CONFLATED)

    /**
     * Idempotent: subsequent start() calls are no-ops while the loop is running.
     */
    fun start() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            // Kick off device-id resolution once.
            launch { resolveDeviceId() }

            // Watch the buffer to fire eager flushes when it crosses the 50-entry threshold.
            launch {
                buffer.bufferedCount.collect { count ->
                    if (count >= EAGER_FLUSH_THRESHOLD) bumpTrigger()
                }
            }

            runFlushLoop()
        }
    }

    fun stop() {
        loopJob?.cancel()
        loopJob = null
    }

    /**
     * Force a flush. Returns the count actually flushed (-1 on failure, 0 on empty buffer).
     * Suspends until the flush attempt completes.
     */
    suspend fun flushNow(): Int {
        if (buffer.snapshotSize() == 0 && spoolFiles().isEmpty()) {
            _lastFlushResult.value = FlushResult.Empty
            _lastFlushAtMs.value = System.currentTimeMillis()
            return 0
        }
        return tryFlushOnce()
    }

    private suspend fun runFlushLoop() {
        var backoffMs = MIN_BACKOFF_MS
        while (scope.isActive) {
            val flushPeriod = if (batterySaving) FLUSH_PERIOD_BATTERY_MS else FLUSH_PERIOD_MS
            // Wait for the period OR a trigger (eager flush / explicit flushNow). The
            // channel is conflated, so a stale trigger queued during an earlier flush is
            // consumed cleanly here.
            withTimeoutOrNull(flushPeriod) { triggerChannel.receive() }

            if (buffer.snapshotSize() == 0 && spoolFiles().isEmpty()) {
                // nothing to flush; reset backoff
                backoffMs = MIN_BACKOFF_MS
                continue
            }

            val accepted = try {
                tryFlushOnce()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                -1
            }
            backoffMs = if (accepted >= 0) {
                MIN_BACKOFF_MS
            } else {
                // exponential backoff up to MAX_BACKOFF_MS; sleep once before retrying
                delay(backoffMs)
                (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
    }

    private fun spoolFiles(): List<java.io.File> =
        spoolDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedBy { it.name }
            .orEmpty()

    /** Write a batch the server refused for now; trim the oldest past [MAX_SPOOL_BYTES]. */
    private fun spool(dtos: List<LogEntryDto>) {
        runCatching {
            val name = "%013d-%s.json".format(System.currentTimeMillis(), UUID.randomUUID().toString().take(8))
            val tmp = java.io.File(spoolDir, "$name.tmp")
            tmp.writeText(json.encodeToString(LogBatchRequest.serializer(), LogBatchRequest(entries = dtos)))
            tmp.renameTo(java.io.File(spoolDir, name))
            var files = spoolFiles()
            var total = files.sumOf { it.length() }
            while (total > MAX_SPOOL_BYTES && files.size > 1) {
                total -= files.first().length()
                files.first().delete()
                files = files.drop(1)
            }
        }.onFailure { android.util.Log.w("LogShipper", "spool write failed: ${it.message}") }
    }

    /**
     * Send spooled batches, oldest first. Stops at the first failure that
     * is worth retrying; a batch the server rejects outright (4xx) is
     * deleted so one bad file cannot block the queue. Returns false when
     * the server is still unreachable.
     */
    private suspend fun drainSpool(): Boolean {
        for (f in spoolFiles()) {
            val batch = runCatching {
                json.decodeFromString(LogBatchRequest.serializer(), f.readText())
            }.getOrNull()
            if (batch == null) {
                f.delete()
                continue
            }
            try {
                api.postLogs(batch)
                f.delete()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (com.pitstop.fillup.isRetriableUploadError(t)) return false
                f.delete()
            }
        }
        return true
    }

    private suspend fun tryFlushOnce(): Int = flushMutex.withLock {
        // Older spooled lines go first so the depot receives them in order.
        val spoolClear = spoolFiles().isEmpty() || drainSpool()
        val drained = buffer.drain(MAX_BATCH_SIZE)
        if (drained.isEmpty()) {
            _lastFlushResult.value = if (spoolClear) FlushResult.Empty else FlushResult.Error("server unreachable")
            _lastFlushAtMs.value = System.currentTimeMillis()
            return@withLock if (spoolClear) 0 else -1
        }

        val deviceId = deviceIdCache ?: resolveDeviceId()
        val dtos = drained.map { it.toDto(deviceId) }
        if (!spoolClear) {
            spool(dtos)
            _lastFlushResult.value = FlushResult.Error("server unreachable; ${dtos.size} lines kept on the phone")
            _lastFlushAtMs.value = System.currentTimeMillis()
            return@withLock -1
        }
        try {
            val resp = api.postLogs(LogBatchRequest(entries = dtos))
            _lastFlushResult.value = FlushResult.Ok(count = resp.accepted)
            _lastFlushAtMs.value = System.currentTimeMillis()
            resp.accepted
        } catch (ce: CancellationException) {
            // On cancellation keep the entries on disk — we'll retry next start.
            spool(dtos)
            throw ce
        } catch (t: Throwable) {
            spool(dtos)
            _lastFlushResult.value = FlushResult.Error(t.message ?: t::class.java.simpleName)
            _lastFlushAtMs.value = System.currentTimeMillis()
            -1
        }
    }

    private fun bumpTrigger() {
        triggerChannel.trySend(Unit)
    }

    @SuppressLint("HardwareIds")
    private suspend fun resolveDeviceId(): String {
        deviceIdCache?.let { return it }
        val persisted = settingsRepository.deviceIdOrNull()
        if (!persisted.isNullOrBlank()) {
            deviceIdCache = persisted
            return persisted
        }
        // Settings.Secure.ANDROID_ID is documented as "stable across reinstall on most
        // devices, but not after factory reset". Good enough for log correlation on the
        // user's own infra. If empty (rare), fall back to a random UUID.
        val androidId = try {
            AndroidSettings.Secure.getString(context.contentResolver, AndroidSettings.Secure.ANDROID_ID)
        } catch (_: Exception) {
            null
        }
        val resolved = if (!androidId.isNullOrBlank()) {
            "android-$androidId"
        } else {
            "android-${UUID.randomUUID()}"
        }
        settingsRepository.setDeviceId(resolved)
        deviceIdCache = resolved
        return resolved
    }

    sealed interface FlushResult {
        object Empty : FlushResult
        data class Ok(val count: Int) : FlushResult
        data class Error(val message: String) : FlushResult
    }

    companion object {
        const val MAX_BATCH_SIZE = 500
        const val EAGER_FLUSH_THRESHOLD = 50
        const val FLUSH_PERIOD_MS = 60_000L
        const val FLUSH_PERIOD_BATTERY_MS = 120_000L
        const val MIN_BACKOFF_MS = 2_000L
        const val MAX_BACKOFF_MS = 60_000L
        /** ~16 MB ≈ 40k lines: days of an outage after repeat folding. */
        const val MAX_SPOOL_BYTES = 16L * 1024 * 1024
    }
}

private fun LogBuffer.LogEntry.toDto(deviceId: String): LogEntryDto {
    // Stamp every entry with the app version so the depot can attribute lines
    // to a specific build — useful when a behavioural bug only shows up after
    // an upgrade. JsonObject is immutable; build a new one with the existing
    // context entries plus the version fields.
    val versioned = kotlinx.serialization.json.JsonObject(
        buildMap<String, kotlinx.serialization.json.JsonElement> {
            (this@toDto.context ?: kotlinx.serialization.json.JsonObject(emptyMap())).forEach { (k, v) -> put(k, v) }
            put("app_version", kotlinx.serialization.json.JsonPrimitive(com.pitstop.BuildConfig.VERSION_NAME))
            put("app_version_code", kotlinx.serialization.json.JsonPrimitive(com.pitstop.BuildConfig.VERSION_CODE))
        }
    )
    return LogEntryDto(
        ts = DateTimeFormatter.ISO_INSTANT.format(clientTs),
        source = "phone",
        level = level.wire,
        message = message,
        deviceId = deviceId,
        context = versioned,
    )
}
