package com.example.dutch_ice_hockey_streamer

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun screenshotHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

class ScreenshotClient(
    private val calls: Call.Factory = screenshotHttpClient()
) : ScreenshotTransport {
    override suspend fun send(capture: ScreenshotCapture, image: ScreenshotImage): ScreenshotReply = withContext(Dispatchers.IO) {
        if (image.size !in 1..SCREENSHOT_MAX_BYTES) throw IOException("Upload too large or empty")
        if (image.mimeType !in listOf("image/jpeg", "image/png", "image/webp")) throw IOException("Unsupported image MIME type")
        val binary = object : RequestBody() {
            override fun contentType() = image.mimeType.toMediaType()
            override fun contentLength() = image.size
            override fun writeTo(sink: BufferedSink) {
                image.open().use { input -> input.source().use { sink.writeAll(it) } }
            }
        }
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("capture_id", capture.captureId)
            .addFormDataPart("image", image.filename, binary).build()
        val payload = object : RequestBody() {
            override fun contentType() = multipart.contentType()
            override fun contentLength() = multipart.contentLength()
            override fun writeTo(sink: BufferedSink) = multipart.writeTo(sink)
            // Only the capture owner may replay, never an implicit HTTP follow-up.
            override fun isOneShot() = true
        }
        val request = Request.Builder().url(capture.target.endpoint)
            .header("Accept", "application/json")
            .post(payload)
            .build()
        val completed = CompletableDeferred<Unit>()
        val call = calls.newCall(request)
        try {
            suspendCancellableCoroutine { continuation ->
                // Cancellation must wait for the writer before the owner can delete its copy.
                continuation.invokeOnCancellation { call.cancel() }
                try {
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            continuation.resumeWithException(e)
                            completed.complete(Unit)
                        }
                        override fun onResponse(call: Call, response: Response) {
                            try {
                                val reply = response.use {
                                    val source = it.body?.source()
                                    val body = if (source == null) "" else {
                                        if (source.request(16_385)) "<response too large>" else source.readUtf8()
                                    }
                                    parseReply(it.code, body, capture.captureId,
                                        OverlayClockClient.parseRetryAfter(it.header("Retry-After")))
                                }
                                continuation.resume(reply)
                            } catch (e: IOException) {
                                continuation.resumeWithException(e)
                            } finally {
                                completed.complete(Unit)
                            }
                        }
                    })
                } catch (e: RuntimeException) {
                    completed.complete(Unit)
                    continuation.resumeWithException(e)
                }
            }
        } finally {
            withContext(NonCancellable) { completed.await() }
        }
    }

    companion object {
        internal fun parseReply(code: Int, body: String, captureId: String, retryAfter: Long?): ScreenshotReply {
            if (code != 200 && code != 201) {
                val detail = try {
                    val json = JSONObject(body)
                    val errors = json.optJSONObject("errors")
                    listOfNotNull(json.optString("message", "HTTP $code"),
                        errors?.optJSONArray("capture_id")?.toString(),
                        errors?.optJSONArray("image")?.toString()).joinToString(": ")
                } catch (_: JSONException) {
                    "HTTP $code (non-JSON server response)"
                }
                val message = when (code) {
                    404 -> "Screenshot unavailable: $detail"
                    413 -> "Upload too large: $detail"
                    422 -> "Invalid screenshot payload: $detail"
                    else -> detail
                }
                return ScreenshotReply(code, message, retryAfterMillis = retryAfter)
            }
            return try {
                val data = JSONObject(body).getJSONObject("data")
                for (field in listOf("media_id", "game_id", "size")) {
                    val value = data.get(field)
                    if ((value !is Int && value !is Long) || (value as Number).toLong() <= 0) {
                        throw JSONException("Invalid $field")
                    }
                }
                if (data.get("capture_id") != captureId || data.get("collection") != "games_screenshots" ||
                    data.get("mime_type") !in listOf("image/jpeg", "image/png", "image/webp")) {
                    throw JSONException("Unexpected screenshot identity or format")
                }
                val url = data.get("url")
                val uploadedAt = data.get("uploaded_at")
                if (url !is String || url.isBlank() || uploadedAt !is String) throw JSONException("Invalid media metadata")
                OffsetDateTime.parse(uploadedAt)
                ScreenshotReply(code, "Upload confirmed", true, url = url)
            } catch (e: JSONException) {
                ScreenshotReply(code, "Invalid server response: ${e.message}")
            } catch (e: DateTimeParseException) {
                ScreenshotReply(code, "Invalid server timestamp: ${e.message}")
            }
        }
    }
}
