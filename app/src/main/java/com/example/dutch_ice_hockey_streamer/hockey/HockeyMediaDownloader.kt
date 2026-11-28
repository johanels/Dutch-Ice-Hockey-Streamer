package com.example.dutch_ice_hockey_streamer.hockey

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class HockeyHttpMediaDownloader(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
) : HockeyMediaDownloader {

    override suspend fun download(url: String): String = withContext(Dispatchers.IO) {
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null || !parsed.isHttps || parsed.host != "api.hockeydata.net" ||
            parsed.port != 443 || parsed.username.isNotEmpty() || parsed.password.isNotEmpty() ||
            !parsed.encodedPath.startsWith("/img/") && !parsed.encodedPath.startsWith("//img/")) {
            throw IOException("Unsupported HockeyData image URL")
        }
        val request = Request.Builder().url(parsed).header("Accept", "image/png,image/jpeg,image/webp").build()
        val bytes = try {
            client.newCall(request).execute().use { response ->
                val type = response.body.contentType()?.toString()?.substringBefore(';')?.lowercase()
                if (!response.isSuccessful || type !in setOf("image/png", "image/jpeg", "image/webp")) {
                    throw IOException("Unsupported HockeyData image response")
                }
                val source = response.body.source()
                if (response.body.contentLength() > MAX_SOURCE_BYTES || source.request(MAX_SOURCE_BYTES + 1L)) {
                    throw IOException("HockeyData image is too large")
                }
                source.readByteArray()
            }
        } catch (_: IOException) {
            throw IOException("Could not download HockeyData image")
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outWidth.toLong() * bounds.outHeight > 40_000_000L) {
            throw IOException("Invalid HockeyData image")
        }
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 256) sample *= 2
        var bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException("Could not decode HockeyData image")
        try {
            while (true) {
                val largest = maxOf(bitmap.width, bitmap.height)
                if (largest > 128) {
                    val scaled = bitmap.scale(
                        (bitmap.width * 128 / largest).coerceAtLeast(1),
                        (bitmap.height * 128 / largest).coerceAtLeast(1))
                    if (scaled !== bitmap) bitmap.recycle()
                    bitmap = scaled
                }
                val png = ByteArrayOutputStream().use {
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("Could not encode HockeyData image")
                    it.toByteArray()
                }
                if (png.size <= 32 * 1024) {
                    return@withContext "data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP)
                }
                if (maxOf(bitmap.width, bitmap.height) <= 32) throw IOException("HockeyData image exceeds storage limit")
                val scaled = bitmap.scale(
                    (bitmap.width * 3 / 4).coerceAtLeast(1),
                    (bitmap.height * 3 / 4).coerceAtLeast(1))
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
            }
            @Suppress("UNREACHABLE_CODE")
            throw IOException("Could not encode HockeyData image")
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val MAX_SOURCE_BYTES = 2 * 1024 * 1024
    }
}
