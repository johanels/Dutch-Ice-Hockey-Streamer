package com.example.dutch_ice_hockey_streamer

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import androidx.core.graphics.scale

const val SCREENSHOT_MAX_BYTES = 5_242_880L
const val SCREENSHOT_MAX_DIMENSION = 8192

data class SavedScreenshot(val uri: Uri, val mimeType: String, val filename: String)

class ScreenshotFiles(
    private val context: Context,
    private val now: () -> LocalDateTime = { LocalDateTime.now() }
) {
    private val resolver get() = context.contentResolver

    /** Caller owns the bitmap. Completion occurs only after compression, close and publication. */
    fun save(bitmap: Bitmap, png: Boolean, quality: Int): SavedScreenshot {
        val mime = if (png) "image/png" else "image/jpeg"
        val timestamp = now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT))
        val name = "${timestamp}_screenshot.${if (png) "png" else "jpg"}"
        var lastError: Exception? = null
        for (collection in imageCollections()) {
            var uri: Uri? = null
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                uri = resolver.insert(collection, values)
                    ?: throw IOException("Cannot create camera-roll image")
                (resolver.openOutputStream(uri) ?: throw IOException("Cannot open camera-roll image")).use {
                    if (!bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                            quality, it)) throw IOException("Screenshot encoding failed")
                }
                if (resolver.update(uri, ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }, null, null) != 1) throw IOException("Cannot publish camera-roll image")
                return SavedScreenshot(uri, mime, name)
            } catch (e: Exception) {
                uri?.let { resolver.delete(it, null, null) }
                lastError = e
                if (collection != MediaStore.Images.Media.EXTERNAL_CONTENT_URI) {
                    Log.w(TAG, "Could not save screenshot to removable storage; trying primary storage", e)
                }
            }
        }
        throw lastError ?: IOException("Cannot create camera-roll image")
    }

    private fun imageCollections(): List<Uri> {
        val availableVolumes = MediaStore.getExternalVolumeNames(context)
        val removableVolumeNames = context.getSystemService(StorageManager::class.java)
            .storageVolumes
            .asSequence()
            .filter { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }
            .mapNotNull { it.uuid }
            .filter { uuid -> availableVolumes.any { it.equals(uuid, ignoreCase = true) } }
            .map { uuid -> MediaStore.Images.Media.getContentUri(uuid) }
            .toList()
        return removableVolumeNames + MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }

    private fun open(saved: SavedScreenshot): InputStream =
        resolver.openInputStream(saved.uri) ?: throw IOException("Cannot read saved screenshot")

    suspend fun prepare(saved: SavedScreenshot): ScreenshotImage =
        withContext(NonCancellable + Dispatchers.IO) {
            val file = File.createTempFile("screenshot-upload-", ".image", context.cacheDir)
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                open(saved).use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Invalid saved image dimensions")
                var originalFits = bounds.outWidth <= SCREENSHOT_MAX_DIMENSION &&
                    bounds.outHeight <= SCREENSHOT_MAX_DIMENSION &&
                    saved.mimeType in listOf("image/jpeg", "image/png", "image/webp")
                if (originalFits) {
                    try {
                        file.outputStream().use { out -> open(saved).use { it.copyTo(LimitedOutput(out)) } }
                    } catch (_: ImageTooLarge) {
                        originalFits = false
                    }
                }
                var mime = saved.mimeType
                var filename = saved.filename
                if (!originalFits) {
                    encodeBounded(saved, file, bounds)
                    mime = "image/jpeg"
                    filename = "${saved.filename.substringBeforeLast('.')}.jpg"
                }
                if (file.length() !in 1..SCREENSHOT_MAX_BYTES) throw IOException("Cannot encode image within 5 MiB")
                FileScreenshotImage(file, mime, filename)
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }

    private fun encodeBounded(saved: SavedScreenshot, file: File, bounds: BitmapFactory.Options) {
        var sample = 1
        // Bound decode memory as well as dimensions, without altering the local original.
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > 4096) sample *= 2
        var bitmap = open(saved).use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IOException("Cannot decode screenshot for upload")
        try {
            repeat(16) {
                for (quality in listOf(90, 75, 60, 45)) {
                    try {
                        file.outputStream().use { out ->
                            val limited = LimitedOutput(out)
                            val encoded = bitmap.compress(Bitmap.CompressFormat.JPEG, quality, limited)
                            // Android's native encoder can swallow the output stream exception.
                            if (limited.exceeded) throw ImageTooLarge()
                            if (!encoded) throw IOException("Upload-only JPEG encoding failed")
                        }
                        if (file.length() in 1..SCREENSHOT_MAX_BYTES &&
                            bitmap.width <= SCREENSHOT_MAX_DIMENSION && bitmap.height <= SCREENSHOT_MAX_DIMENSION) return
                    } catch (_: ImageTooLarge) {
                        // Retry encoding this same captured content at lower quality/resolution.
                    }
                }
                if (bitmap.width == 1 && bitmap.height == 1) throw IOException("Cannot encode image within upload limits")
                val scaled = bitmap.scale(
                    (bitmap.width * 3 / 4).coerceAtLeast(1),
                    (bitmap.height * 3 / 4).coerceAtLeast(1)
                )
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
            }
            throw IOException("Cannot encode image within upload limits")
        } finally {
            bitmap.recycle()
        }
    }

    private class ImageTooLarge : IOException()
    private companion object {
        const val TAG = "ScreenshotFiles"
    }

    private class LimitedOutput(private val out: OutputStream) : OutputStream() {
        private var count = 0L
        var exceeded = false
            private set
        override fun write(value: Int) {
            checkLimit(1)
            out.write(value)
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            checkLimit(length)
            out.write(bytes, offset, length)
        }
        private fun checkLimit(length: Int) {
            count += length
            if (count > SCREENSHOT_MAX_BYTES) {
                exceeded = true
                throw ImageTooLarge()
            }
        }
    }
}

class FileScreenshotImage(
    private val file: File,
    override val mimeType: String,
    override val filename: String
) : ScreenshotImage {
    override val size: Long get() = file.length()
    override fun open(): InputStream = file.inputStream()
    override fun close() {
        if (file.exists() && !file.delete()) throw IOException("Cannot remove upload temporary file")
    }
}
