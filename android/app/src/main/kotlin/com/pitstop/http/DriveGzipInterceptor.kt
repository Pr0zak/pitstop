package com.pitstop.http

import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.GzipSink
import okio.buffer
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gzips `POST /api/ingest/drive` bodies and gives them a longer write
 * timeout.
 *
 * A long drive is about 2 MB of JSON. On 2026-12-15 one such upload
 * over cellular (through the home subnet router) stalled past the 60 s
 * timeout twice and never reached the server, while small requests on
 * the same link went through. The JSON compresses to roughly a tenth.
 *
 * The backend inflates `Content-Encoding: gzip` bodies since v0.1.289.
 * An older backend cannot read them and answers 422 `json_invalid` (or
 * 415); in that case the request is sent once more uncompressed, so a
 * phone that updates before the server still uploads.
 *
 * Application-layer interceptor: it runs once per call, and the
 * network-layer [DriveUploadProgressInterceptor] below it then counts
 * the compressed bytes actually written to the socket.
 */
@Singleton
class DriveGzipInterceptor @Inject constructor() : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val body = request.body
        if (!isDriveUpload(request) || body == null ||
            request.header("Content-Encoding") != null
        ) {
            return chain.proceed(request)
        }

        val slowChain = chain.withWriteTimeout(WRITE_TIMEOUT_S, TimeUnit.SECONDS)
        val gzipped = request.newBuilder()
            .header("Content-Encoding", "gzip")
            .method(request.method, gzip(body))
            .build()
        val response = slowChain.proceed(gzipped)
        if (!serverRejectedGzip(response)) return response

        response.close()
        return slowChain.proceed(request)
    }

    private fun serverRejectedGzip(response: Response): Boolean {
        if (response.code == 415) return true
        if (response.code != 422) return false
        val text = runCatching { response.peekBody(4096).string() }.getOrDefault("")
        return "json_invalid" in text || "JSON decode error" in text
    }

    private fun isDriveUpload(request: Request): Boolean =
        request.method.equals("POST", ignoreCase = true) &&
            request.url.encodedPath.endsWith(DRIVE_INGEST_PATH)

    companion object {
        private const val DRIVE_INGEST_PATH = "/ingest/drive"

        /** Longest pause allowed between two socket writes of a drive body. */
        const val WRITE_TIMEOUT_S = 120

        /**
         * Compresses [body] up front so the result has a known length
         * (the progress bar needs a total) and can be written again on
         * an OkHttp retry.
         */
        fun gzip(body: RequestBody): RequestBody {
            val compressed = Buffer()
            GzipSink(compressed).buffer().use { body.writeTo(it) }
            val bytes = compressed.readByteString()
            val type = body.contentType()
            return object : RequestBody() {
                override fun contentType(): MediaType? = type
                override fun contentLength(): Long = bytes.size.toLong()
                override fun writeTo(sink: BufferedSink) {
                    sink.write(bytes)
                }
            }
        }
    }
}
