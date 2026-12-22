package com.pitstop.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import com.pitstop.log.LogBuffer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

enum class PhotoModel { Unavailable, NeedsDownload, Downloading, Ready }

/**
 * Asks Gemini Nano, the model built into the phone (AICore, through ML
 * Kit's Prompt API), a question about a photo. Inference runs on the
 * phone: the photo is not uploaded. ML Kit itself reports device and usage
 * metrics to Google. Phones without the model report
 * [PhotoModel.Unavailable] and the feature stays hidden.
 */
@Singleton
class PhotoReader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: LogBuffer,
) {
    private val model by lazy { Generation.getClient() }
    private var lastLogged: Int? = null

    suspend fun status(): PhotoModel {
        // ImageDecoder needs API 28; no phone with Gemini Nano is older.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return PhotoModel.Unavailable
        val status = try {
            model.checkStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.info("photo reader: status check failed", mapOf("err" to describe(e)))
            return PhotoModel.Unavailable
        }
        if (status != lastLogged) {
            lastLogged = status
            log.info("photo reader: model status", mapOf("status" to status, "device" to Build.MODEL))
        }
        return when (status) {
            FeatureStatus.AVAILABLE -> PhotoModel.Ready
            FeatureStatus.DOWNLOADABLE -> PhotoModel.NeedsDownload
            FeatureStatus.DOWNLOADING -> PhotoModel.Downloading
            else -> PhotoModel.Unavailable
        }
    }

    /** Download the model. [onBytes] gets (done, total); total is null when unknown. */
    suspend fun download(onBytes: (Long, Long?) -> Unit) {
        var total: Long? = null
        model.download().collect { s ->
            when (s) {
                is DownloadStatus.DownloadStarted -> total = s.bytesToDownload.takeIf { it > 0 }
                is DownloadStatus.DownloadProgress -> onBytes(s.totalBytesDownloaded, total)
                is DownloadStatus.DownloadFailed -> {
                    log.warn("photo reader: download failed", mapOf("err" to describe(s.e)))
                    throw s.e
                }
                else -> Unit
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    suspend fun ask(photo: Uri, prompt: String): String {
        val bitmap = withContext(Dispatchers.IO) { decode(photo) }
        val started = System.currentTimeMillis()
        try {
            val request = generateContentRequest(ImagePart(bitmap), TextPart(prompt)) {
                temperature = 0f
                topK = 1
                candidateCount = 1
                maxOutputTokens = 128
            }
            val reply = withTimeout(TIMEOUT_MS) {
                try {
                    model.generateContent(request)
                } catch (e: GenAiException) {
                    // Back from the camera the app may not count as in the
                    // foreground yet, and AICore refuses background callers.
                    if (e.errorCode != GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED &&
                        e.errorCode != GenAiException.ErrorCode.BUSY
                    ) throw e
                    delay(RETRY_MS)
                    model.generateContent(request)
                }
            }
            log.info("photo reader: answered", mapOf("ms" to System.currentTimeMillis() - started))
            return reply.candidates.firstOrNull()?.text.orEmpty()
        } catch (e: Exception) {
            log.warn(
                "photo reader: failed",
                mapOf("err" to describe(e), "ms" to System.currentTimeMillis() - started),
            )
            throw e
        }
    }

    /** Upright (ImageDecoder applies EXIF rotation) and small enough for the model. */
    @RequiresApi(Build.VERSION_CODES.P)
    private fun decode(uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > MAX_EDGE) {
                val k = MAX_EDGE.toDouble() / longest
                d.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
            }
        }

    private fun describe(e: Throwable): String =
        if (e is GenAiException) "GenAi ${e.errorCode}: ${e.message}" else "${e::class.java.simpleName}: ${e.message}"

    private companion object {
        const val MAX_EDGE = 1536
        const val TIMEOUT_MS = 60_000L
        const val RETRY_MS = 1_500L
    }
}
