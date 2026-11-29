package com.pitstop.fillup

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pitstop.http.FillupRequest
import com.pitstop.http.PitstopApi
import com.pitstop.log.LogBuffer
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fillups the server could not take yet (it was down, or the phone had
 * no route to it). Each one is a JSON [FillupRequest] in
 * `${filesDir}/pending-fillups/<uuid>.json`, written before the form
 * reports success, so a fillup typed at the pump survives the app being
 * killed. [PendingFillupWorker] posts them once a network is up.
 *
 * The request is stored exactly as it would have been sent, including
 * its `ts`. The server treats a second POST with the same vehicle, time,
 * volume and price as the same fillup, so a retry after a lost response
 * does not create a duplicate.
 */
@Singleton
class PendingFillupStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json,
) {
    private val dir: File get() = File(context.filesDir, "pending-fillups").apply { mkdirs() }
    private val mutex = Mutex()

    private val _count = MutableStateFlow(pendingFiles().size)
    /** Fillups waiting to upload; drives the Fuel tab's notice. */
    val count: StateFlow<Int> = _count.asStateFlow()

    private fun pendingFiles(): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedBy { it.lastModified() }
            .orEmpty()

    suspend fun add(request: FillupRequest): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val id = UUID.randomUUID().toString()
            val tmp = File(dir, "$id.tmp")
            tmp.writeText(json.encodeToString(FillupRequest.serializer(), request))
            check(tmp.renameTo(File(dir, "$id.json"))) { "could not store pending fillup" }
            _count.value = pendingFiles().size
            id
        }
    }

    /** Oldest first. Unreadable files are set aside, not retried forever. */
    suspend fun list(): List<Pair<File, FillupRequest>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            pendingFiles().mapNotNull { f ->
                runCatching { f to json.decodeFromString(FillupRequest.serializer(), f.readText()) }
                    .getOrElse {
                        f.renameTo(File(dir, f.name.removeSuffix(".json") + ".unreadable"))
                        null
                    }
            }.also { _count.value = pendingFiles().size }
        }
    }

    suspend fun remove(file: File) = withContext(Dispatchers.IO) {
        mutex.withLock {
            file.delete()
            _count.value = pendingFiles().size
        }
    }

    /** The server refused it (4xx): keep the file for diagnosis, stop retrying. */
    suspend fun reject(file: File) = withContext(Dispatchers.IO) {
        mutex.withLock {
            file.renameTo(File(dir, file.name.removeSuffix(".json") + ".rejected"))
            _count.value = pendingFiles().size
        }
    }
}

/** True when a failed POST is worth retrying later: no route, a timeout,
 *  or the server (or Caddy in front of it) answering 5xx / 408 / 429. */
fun isRetriableUploadError(e: Throwable): Boolean = when (e) {
    is IOException -> true
    is HttpException -> e.code() >= 500 || e.code() == 408 || e.code() == 429
    else -> false
}

@HiltWorker
class PendingFillupWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val store: PendingFillupStore,
    private val api: PitstopApi,
    private val logs: LogBuffer,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        var uploaded = 0
        for ((file, request) in store.list()) {
            try {
                val resp = api.postFillup(request)
                store.remove(file)
                uploaded++
                logs.info(
                    "fuel: queued fillup uploaded",
                    mapOf("id" to resp.id, "ts" to request.timestampIso),
                )
            } catch (e: Exception) {
                if (isRetriableUploadError(e)) {
                    logs.info(
                        "fuel: queued fillup upload deferred",
                        mapOf("err" to (e.message ?: e::class.java.simpleName), "pending" to store.count.value.toString()),
                    )
                    if (uploaded > 0) com.pitstop.widget.FuelWidgetProvider.refreshWidgets(applicationContext)
                    return Result.retry()
                }
                logs.warn(
                    "fuel: queued fillup rejected by server",
                    mapOf("err" to (e.message ?: e::class.java.simpleName), "file" to file.name),
                )
                store.reject(file)
            }
        }
        if (uploaded > 0) com.pitstop.widget.FuelWidgetProvider.refreshWidgets(applicationContext)
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "pending-fillup-upload"
    }
}

/**
 * Post queued fillups once any network is up, retrying with backoff while
 * the server is down. APPEND_OR_REPLACE so a fillup queued while a drain
 * is running still gets its own pass after it.
 */
fun enqueuePendingFillupUpload(context: Context) {
    val req = OneTimeWorkRequestBuilder<PendingFillupWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
        .build()
    WorkManager.getInstance(context)
        .enqueueUniqueWork(PendingFillupWorker.UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
}
