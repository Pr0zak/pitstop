package com.pitstop.http

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.GzipSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveGzipInterceptorTest {

    @Test
    fun gzipRoundTripsAndShrinksJson() {
        val json = buildString {
            append("{\"pids\":[")
            repeat(5000) { i -> if (i > 0) append(','); append("{\"t\":$i,\"m\":\"engine_rpm\",\"v\":812.5}") }
            append("]}")
        }
        val body = json.toRequestBody("application/json".toMediaType())
        val gz = DriveGzipInterceptor.gzip(body)

        assertEquals(body.contentType(), gz.contentType())
        assertTrue(gz.contentLength() < body.contentLength() / 5)

        val wire = Buffer().also { gz.writeTo(it) }
        assertEquals(gz.contentLength(), wire.size)
        val inflated = GzipSource(wire).buffer().readUtf8()
        assertEquals(json, inflated)

        // Writable a second time (OkHttp retry).
        val again = Buffer().also { gz.writeTo(it) }
        assertEquals(gz.contentLength(), again.size)
    }
}
