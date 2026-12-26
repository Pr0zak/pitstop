package com.pitstop.data

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.pitstop.http.CarPhotoLayoutDto
import com.pitstop.http.PitstopApi
import com.pitstop.log.LogBuffer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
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
import javax.inject.Inject
import javax.inject.Singleton

/** A vehicle's photo and where its wheels and hood are. */
data class CarPhoto(val slug: String, val image: ImageBitmap, val layout: CarPhotoLayoutDto)

/**
 * The photo Home shows in place of the drawn car, if the owner put one on
 * their server. A copy stays in app storage so it is there at once and
 * offline; the server is asked at each Home refresh and only sends the
 * picture again when it changed.
 */
@Singleton
class CarPhotoStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: PitstopApi,
    private val json: Json,
    private val logs: LogBuffer,
) {
    private val _photo = MutableStateFlow<CarPhoto?>(null)
    val photo: StateFlow<CarPhoto?> = _photo.asStateFlow()
    private val lock = Mutex()

    private val dir get() = File(context.filesDir, "car-photo")
    private fun imageFile(slug: String) = File(dir, "${slug.replace(Regex("[^A-Za-z0-9_-]"), "_")}.img")
    private fun layoutFile(slug: String) = File(dir, "${slug.replace(Regex("[^A-Za-z0-9_-]"), "_")}.json")

    /** The saved copy. Another vehicle's photo is dropped first. */
    suspend fun showSaved(slug: String) = lock.withLock {
        if (_photo.value?.slug != slug) _photo.value = withContext(Dispatchers.IO) { readSaved(slug) }
    }

    /** Ask the server; keeps what is showing when it can't be reached. */
    suspend fun refresh(slug: String, vehicleId: String) = lock.withLock {
        try {
            val layout = api.getCarPhotoLayout(vehicleId, "no-cache")
            if (!layout.valid) return@withLock
            if (_photo.value?.let { it.slug == slug && it.layout.version == layout.version } == true) return@withLock
            _photo.value = withContext(Dispatchers.IO) {
                val bytes = api.getCarPhoto(vehicleId, "no-cache").use { it.bytes() }
                val image = decode(bytes) ?: error("not a picture")
                dir.mkdirs()
                // The layout goes last: it carries the version, so a write
                // cut short is fetched again instead of trusted.
                layoutFile(slug).delete()
                imageFile(slug).writeBytes(bytes)
                layoutFile(slug).writeText(json.encodeToString(CarPhotoLayoutDto.serializer(), layout))
                CarPhoto(slug, image, layout)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is HttpException && e.code() == 404) {
                // No photo (any more), or a server without the feature.
                _photo.value = null
                withContext(Dispatchers.IO) {
                    layoutFile(slug).delete()
                    imageFile(slug).delete()
                }
            } else {
                logs.warn("car photo: refresh failed", mapOf("err" to (e.message ?: e::class.java.simpleName)))
            }
        }
    }

    private fun readSaved(slug: String): CarPhoto? = runCatching {
        val layout = json.decodeFromString(CarPhotoLayoutDto.serializer(), layoutFile(slug).readText())
        val image = decode(imageFile(slug).readBytes())
        if (image != null && layout.valid) CarPhoto(slug, image, layout) else null
    }.getOrNull()

    /** Decoded at no more than about twice a phone's width. */
    private fun decode(bytes: ByteArray): ImageBitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth <= 0) return null
        var sample = 1
        while (size.outWidth / (sample * 2) >= 1200) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.asImageBitmap()
    }
}
