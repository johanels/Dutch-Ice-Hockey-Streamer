package com.example.dutch_ice_hockey_streamer.hockey

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

private const val MAX_LOGO_DATA_URL_CHARS = 420 * 1024
const val DEFAULT_STANDBY_MESSAGE =
    "While we wait for the game to continue, consider making a donation on the website."

data class HockeyBranding(
    val broadcasterName: String = "",
    val startMessage: String = "",
    val standbyMessage: String = DEFAULT_STANDBY_MESSAGE,
    val endMessage: String = "Thank you for watching",
    val broadcasterLogoDataUrl: String = "",
    val scoreboardText: String = ""
) {
    init {
        require(broadcasterName.length <= 60)
        require(startMessage.length <= 160)
        require(standbyMessage.length <= 160)
        require(endMessage.length <= 160)
        require(scoreboardText.length <= 60)
        require(broadcasterLogoDataUrl.length <= MAX_LOGO_DATA_URL_CHARS)
    }
}

class HockeyBrandingStore(private val context: Context) {
    private val file = AtomicFile(File(context.filesDir, "hockey_branding.json"))

    suspend fun save(branding: HockeyBranding) = withContext(Dispatchers.IO) {
        val bytes = JSONObject()
            .put("version", 1)
            .put("broadcasterName", branding.broadcasterName)
            .put("startMessage", branding.startMessage)
            .put("standbyMessage", branding.standbyMessage)
            .put("endMessage", branding.endMessage)
            .put("broadcasterLogoDataUrl", branding.broadcasterLogoDataUrl)
            .put("scoreboardText", branding.scoreboardText)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    suspend fun load(): HockeyBranding? = withContext(Dispatchers.IO) {
        if (!file.baseFile.exists()) return@withContext null
        val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
        require(json.getInt("version") == 1) { "Unsupported hockey branding version" }
        HockeyBranding(
            broadcasterName = json.optString("broadcasterName"),
            startMessage = json.optString("startMessage"),
            standbyMessage = json.optString("standbyMessage", DEFAULT_STANDBY_MESSAGE).let {
                if (it == LEGACY_DEFAULT_STANDBY_MESSAGE) DEFAULT_STANDBY_MESSAGE else it
            },
            endMessage = json.optString("endMessage", HockeyBranding().endMessage),
            broadcasterLogoDataUrl = json.optString("broadcasterLogoDataUrl"),
            scoreboardText = json.optString("scoreboardText")
        )
    }

    suspend fun importLogo(uri: Uri): String = withContext(Dispatchers.IO) {
        val source = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Could not open selected logo")
        val encoded = source.use { input ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8_192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_SOURCE_BYTES) { "Selected logo is too large" }
                bytes.write(buffer, 0, count)
            }
            bytes.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 &&
            bounds.outWidth.toLong() * bounds.outHeight <= MAX_SOURCE_PIXELS) {
            "Selected file is not a supported image or has excessive dimensions"
        }
        var sampleSize = 1
        while (maxOf(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > MAX_LOGO_DIMENSION * 2) {
            sampleSize *= 2
        }
        var bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize })
            ?: throw IllegalArgumentException("Selected logo could not be decoded")
        val initialScale = minOf(1f, MAX_LOGO_DIMENSION.toFloat() / maxOf(bitmap.width, bitmap.height))
        if (initialScale < 1f) {
            val scaled = bitmap.scale(
                (bitmap.width * initialScale).toInt().coerceAtLeast(1),
                (bitmap.height * initialScale).toInt().coerceAtLeast(1))
            bitmap.recycle()
            bitmap = scaled
        }
        var result: String? = null
        try {
            while (result == null) {
                val png = ByteArrayOutputStream().use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        "Could not encode selected logo"
                    }
                    output.toByteArray()
                }
                if (png.size <= MAX_LOGO_BYTES) {
                    result = "data:image/png;base64," +
                        android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)
                } else {
                    require(maxOf(bitmap.width, bitmap.height) > 96) {
                        "Selected logo cannot be reduced to the supported size"
                    }
                    val scaled = bitmap.scale(
                        (bitmap.width * 0.8f).toInt().coerceAtLeast(1),
                        (bitmap.height * 0.8f).toInt().coerceAtLeast(1))
                    bitmap.recycle()
                    bitmap = scaled
                }
            }
        } finally {
            bitmap.recycle()
        }
        result ?: error("Could not encode selected logo")
    }

    private companion object {
        const val LEGACY_DEFAULT_STANDBY_MESSAGE = "While we wait for the game to continue"
        const val MAX_SOURCE_BYTES = 12 * 1024 * 1024
        const val MAX_SOURCE_PIXELS = 100_000_000L
        const val MAX_LOGO_DIMENSION = 640
        const val MAX_LOGO_BYTES = 300 * 1024
    }
}
