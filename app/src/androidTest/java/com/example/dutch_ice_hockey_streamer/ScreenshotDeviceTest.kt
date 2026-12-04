package com.example.dutch_ice_hockey_streamer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Timeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.milliseconds

@RunWith(AndroidJUnit4::class)
class ScreenshotDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val target = ScreenshotTarget("https://configured-overlay.example:8443", UUID.randomUUID().toString())
    private val capture get() = ScreenshotCapture(UUID.randomUUID().toString(), target, 1, 0)
    private fun body(id: String) = """{"data":{"media_id":456,"game_id":123,"capture_id":"$id",
        "collection":"games_screenshots","mime_type":"image/png","size":3,
        "url":"https://media.example/opaque-original","uploaded_at":"2026-10-10T15:00:00+00:00"}}"""

    private class FakeCall(
        private val request: Request,
        private val action: (FakeCall) -> Response
    ) : Call {
        @Volatile var cancelled = false
        @Volatile private var executed = false
        override fun request() = request
        override fun execute(): Response { executed = true; return action(this) }
        override fun enqueue(responseCallback: Callback) {
            executed = true
            Thread {
                try {
                    responseCallback.onResponse(this, action(this))
                } catch (e: IOException) {
                    responseCallback.onFailure(this, e)
                }
            }.start()
        }
        override fun cancel() { cancelled = true }
        override fun isExecuted() = executed
        override fun isCanceled() = cancelled
        override fun clone(): Call = FakeCall(request, action)
        override fun timeout() = Timeout()
        override fun addEventListener(eventListener: EventListener) = Unit
        override fun <T : Any> tag(type: KClass<T>): T? = request.tag(type)
        override fun <T> tag(type: Class<out T>): T? = request.tag(type)
        override fun <T : Any> tag(type: KClass<T>, computeIfAbsent: () -> T): T =
            tag(type) ?: computeIfAbsent()
        override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T =
            tag(type) ?: computeIfAbsent()
    }

    private fun response(request: Request, code: Int, body: String, retryAfter: String? = null): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Fake")
            .apply { if (retryAfter != null) header("Retry-After", retryAfter) }
            .body(body.toResponseBody()).build()

    private fun parts(request: Request): Pair<String, ByteArray> {
        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val bytes = buffer.readByteArray()
        val text = bytes.toString(Charsets.ISO_8859_1)
        val id = text.substringAfter("name=\"capture_id\"").substringAfter("\r\n\r\n").substringBefore("\r\n")
        val start = text.indexOf("\r\n\r\n", text.indexOf("name=\"image\"")) + 4
        return id to bytes.copyOfRange(start, text.lastIndexOf("\r\n--"))
    }

    private class BytesImage(private val bytes: ByteArray) : ScreenshotImage {
        @Volatile var closed = false
        override val size get() = bytes.size.toLong()
        override val filename = "same-capture.png"
        override val mimeType = "image/png"
        override fun open() = ByteArrayInputStream(bytes)
        override fun close() { closed = true }
    }

    @Test fun multipartContainsBinaryImageUuidCorrectOriginAndNoAuthentication() = runBlocking {
        val capture = capture
        val image = BytesImage(byteArrayOf(0, 1, 2, 127, -1))
        lateinit var sent: Request
        val client = ScreenshotClient { request ->
            sent = request
            FakeCall(request) {
                assertNotEquals(Looper.getMainLooper(), Looper.myLooper())
                val bytes = Buffer()
                request.body!!.writeTo(bytes)
                val payload = bytes.readByteArray()
                val text = payload.toString(Charsets.ISO_8859_1)
                val contentType = request.body!!.contentType().toString()
                assertTrue(contentType.startsWith("multipart/form-data; boundary="))
                val boundary = contentType.substringAfter("boundary=")
                assertTrue(text.startsWith("--$boundary\r\n"))
                assertTrue(text.endsWith("--$boundary--\r\n"))
                assertTrue(text.contains("name=\"capture_id\""))
                assertTrue(text.contains(capture.captureId))
                assertTrue(text.contains("name=\"image\"; filename=\"same-capture.png\""))
                assertTrue(text.contains("Content-Type: image/png"))
                assertTrue(
                    text.contains(
                        String(
                            byteArrayOf(0, 1, 2, 127, -1),
                            Charsets.ISO_8859_1
                        )
                    )
                )
                response(request, 201, body(capture.captureId))
            }
        }
        val reply = withContext(Dispatchers.Main) { client.send(capture, image) }
        assertTrue(reply.confirmed)
        assertEquals("https://media.example/opaque-original", reply.url)
        assertEquals(target.endpoint, sent.url.toString())
        assertEquals("POST", sent.method)
        assertEquals("application/json", sent.header("Accept"))
        assertNull(sent.header("Authorization"))
        assertNull(sent.header("Cookie"))
        assertTrue(sent.body!!.isOneShot())
    }

    @Test fun finiteTimeoutsNoRedirectsAndExactByteLimitAreEnforced() = runBlocking {
        val http = screenshotHttpClient()
        assertEquals(5_000, http.connectTimeoutMillis)
        assertEquals(5_000, http.readTimeoutMillis)
        assertEquals(5_000, http.writeTimeoutMillis)
        assertEquals(10_000, http.callTimeoutMillis)
        assertFalse(http.followRedirects)
        assertFalse(http.followSslRedirects)
        assertFalse(http.retryOnConnectionFailure)
        assertSame(okhttp3.CookieJar.NO_COOKIES, http.cookieJar)
        var calls = 0
        val capture = capture
        val client = ScreenshotClient { request ->
            calls++
            FakeCall(request) { response(request, 201, body(capture.captureId)) }
        }
        assertTrue(client.send(capture, BytesImage(ByteArray(SCREENSHOT_MAX_BYTES.toInt()))).confirmed)
        assertEquals(1, calls)
        try {
            client.send(capture, BytesImage(ByteArray(SCREENSHOT_MAX_BYTES.toInt() + 1)))
            fail("Expected byte-limit rejection")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("too large"))
        }
        assertEquals(1, calls)
    }

    @Test fun allStatusesNonJsonAndMalformedSuccessAreHandledWithoutFalseConfirmation() = runBlocking {
        val capture = capture
        for (code in listOf(201, 200, 404, 422, 429, 413, 500, 503, 302)) {
            for (json in listOf(true, false)) {
                val body = if (!json) "<html>upstream error</html>" else if (code in listOf(201, 200))
                    body(capture.captureId) else """{"message":"Explanation","errors":{"image":["Invalid image"]}}"""
                val client = ScreenshotClient { request ->
                    FakeCall(request) { response(request, code, body, "2") }
                }
                val reply = client.send(capture, BytesImage(byteArrayOf(1, 2, 3)))
                assertEquals(code, reply.code)
                assertEquals(json && code in listOf(201, 200), reply.confirmed)
                if (code !in listOf(201, 200)) {
                    assertEquals(2_000L, reply.retryAfterMillis)
                    if (json) assertTrue(reply.message.contains("Invalid image"))
                    if (code == 404) assertTrue(reply.message.contains("unavailable"))
                    if (code == 413) assertTrue(reply.message.contains("too large"))
                }
            }
        }
        for (invalid in listOf(
            body(capture.captureId).replace("\"media_id\":456", "\"media_id\":\"456\""),
            body(capture.captureId).replace("\"size\":3", "\"size\":3.5"),
            body(capture.captureId).replace("\"game_id\":123", "\"game_id\":null"),
            body(capture.captureId).replace(capture.captureId, UUID.randomUUID().toString()),
            body(capture.captureId).replace("games_screenshots", "other"),
            body(capture.captureId).replace("2026-10-10T15:00:00+00:00", "not-a-date")
        )) assertFalse(ScreenshotClient.parseReply(201, invalid, capture.captureId, null).confirmed)
        for (code in listOf(201, 404, 413)) {
            val client = ScreenshotClient { request ->
                FakeCall(request) { response(request, code, "x".repeat(100_000)) }
            }
            val reply = client.send(capture, BytesImage(byteArrayOf(1, 2, 3)))
            assertEquals(code, reply.code)
            assertFalse(reply.confirmed)
            if (code == 413) assertTrue(reply.message.contains("too large"))
        }
    }

    @Test fun localSaveUriAndOverlayPixelsRemainUnchangedAndImmediatelyUpload() = runBlocking {
        val files = ScreenshotFiles(context) { LocalDateTime.of(2026, 10, 10, 18, 19, 2) }
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
            for (x in 40..100) for (y in 10..50) setPixel(x, y, Color.YELLOW)
        }
        var saved: SavedScreenshot? = null
        val beforeFiles = context.cacheDir.list()?.filter { it.startsWith("screenshot-upload-") }?.toSet()
        val session = StreamStorageSession(
            StreamMatch("Screenshot Home", "Screenshot Away"),
            LocalDateTime.of(2026, 10, 10, 18, 19, 2)
        )
        try {
            saved = withContext(Dispatchers.IO) { files.save(bitmap, true, 100, session) }
            assertEquals("20261010181902.png", saved.filename)
            context.contentResolver.query(
                saved.uri,
                arrayOf(MediaStore.Images.Media.RELATIVE_PATH),
                null,
                null,
                null
            )!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(
                    "Pictures/Streams/20261010 - Screenshot Home vs Screenshot Away/Screenshots/",
                    it.getString(0)
                )
            }
            val original = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(saved.uri)!!.use { it.readBytes() }
            }
            val decoded = BitmapFactory.decodeByteArray(original, 0, original.size)
            assertEquals(320, decoded.width)
            assertEquals(180, decoded.height)
            assertEquals(Color.BLUE, decoded.getPixel(0, 0))
            assertEquals(Color.YELLOW, decoded.getPixel(50, 20))
            decoded.recycle()
            val uploads = ScreenshotUploads(this, ScreenshotClient { request ->
                FakeCall(request) {
                    val (id, bytes) = parts(request)
                    assertArrayEquals(original, bytes)
                    assertTrue(request.body!!.let { payload ->
                        Buffer().also { payload.writeTo(it) }.readUtf8()
                    }.contains("filename=\"20261010181902.png\""))
                    response(request, 201, body(id))
                }
            })
            uploads.configure(target)
            uploads.enqueue(uploads.captureCompleted()!!) { files.prepare(saved) }
            withTimeout(5_000.milliseconds) { uploads.status.first { it?.message == "Saved locally; upload confirmed" } }
            withTimeout(5_000.milliseconds) {
                while (context.cacheDir.list()?.filter { it.startsWith("screenshot-upload-") }?.toSet() != beforeFiles) delay(
                    10.milliseconds
                )
            }
            assertArrayEquals(original, withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(saved.uri)!!.use { it.readBytes() }
            })
        } finally {
            bitmap.recycle()
            saved?.let { context.contentResolver.delete(it.uri, null, null) }
        }
    }

    @Test fun oversizedBytesAndDimensionsGetBoundedUploadOnlyJpegAndOwnedFileCleanup() = runBlocking {
        val files = ScreenshotFiles(context)
        for ((first, second) in listOf(1600 to 1200, 3200 to 2400, 8193 to 2, 2 to 8193)) {
            val bitmap = Bitmap.createBitmap(first, second, Bitmap.Config.ARGB_8888)
            val random = Random(123)
            val pixels = IntArray(first * second) { random.nextInt() or -0x1000000 }
            bitmap.setPixels(pixels, 0, first, 0, 0, first, second)
            var saved: SavedScreenshot? = null
            try {
                saved = withContext(Dispatchers.IO) { files.save(bitmap, true, 100) }
                val original = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(saved.uri)!!.use { it.readBytes() } }
                if (first == 1600) assertTrue(original.size > SCREENSHOT_MAX_BYTES)
                if (first == 3200) {
                    val highQuality = ByteArrayOutputStream()
                    withContext(Dispatchers.IO) { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, highQuality) }
                    assertTrue("Exercise native JPEG byte-limit rejection", highQuality.size() > SCREENSHOT_MAX_BYTES)
                }
                val image = files.prepare(saved)
                try {
                    assertEquals("image/jpeg", image.mimeType)
                    assertEquals("${saved.filename.substringBeforeLast('.')}.jpg", image.filename)
                    val bytes = withContext(Dispatchers.IO) { image.open().use { it.readBytes() } }
                    assertEquals(bytes.size.toLong(), image.size)
                    assertTrue(bytes.size.toLong() in 1..SCREENSHOT_MAX_BYTES)
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    assertTrue(decoded.width <= SCREENSHOT_MAX_DIMENSION)
                    assertTrue(decoded.height <= SCREENSHOT_MAX_DIMENSION)
                    decoded.recycle()
                    assertArrayEquals(original, withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(saved.uri)!!.use { it.readBytes() }
                    })
                } finally {
                    withContext(Dispatchers.IO) { image.close() }
                }
                try {
                    image.open()
                    fail("Upload copy should be removed")
                } catch (_: java.io.FileNotFoundException) { }
            } finally {
                bitmap.recycle()
                saved?.let { context.contentResolver.delete(it.uri, null, null) }
            }
        }
    }

    @Test fun timeoutLostResponseDuplicateAndCancellationWaitForWriterBeforeCleanup() = runBlocking {
        var attempts = 0
        val ids = mutableListOf<String>()
        val image = BytesImage(byteArrayOf(1, 2, 3))
        val uploads = ScreenshotUploads(this, ScreenshotClient { request ->
            FakeCall(request) {
                val (id, _) = parts(request)
                ids.add(id)
                if (++attempts == 1) throw SocketTimeoutException("Response lost after server stored original")
                response(request, 200, body(id))
            }
        }, retryDelaysMillis = listOf(1))
        uploads.configure(target)
        uploads.enqueue(uploads.captureCompleted()!!) { image }
        withTimeout(5_000.milliseconds) { uploads.status.first { it?.message == "Saved locally; upload confirmed" } }
        assertEquals(2, ids.size)
        assertEquals(ids[0], ids[1])
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        lateinit var call: FakeCall
        val blocking = ScreenshotClient { request ->
            FakeCall(request) {
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                throw IOException("Cancelled writer finished")
            }.also { call = it }
        }
        val owned = BytesImage(byteArrayOf(1, 2, 3))
        val job = launch {
            owned.use { owned ->
                blocking.send(capture, owned)
            }
        }
        withContext(Dispatchers.IO) { assertTrue(entered.await(5, TimeUnit.SECONDS)) }
        job.cancel()
        delay(50.milliseconds)
        assertTrue(call.cancelled)
        assertFalse(owned.closed)
        release.countDown()
        job.cancelAndJoin()
        assertTrue(owned.closed)
    }

    @Test fun selectedJpegQualityIsPreservedAndUploadFailureKeepsGalleryOriginal() = runBlocking {
        val files = ScreenshotFiles(context) { LocalDateTime.of(2026, 1, 2, 0, 3, 4) }
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        var saved: SavedScreenshot? = null
        val beforeFiles = context.cacheDir.list()?.filter { it.startsWith("screenshot-upload-") }?.toSet()
        try {
            saved = withContext(Dispatchers.IO) { files.save(bitmap, false, 67) }
            assertEquals("20260102000304.jpg", saved.filename)
            assertEquals("image/jpeg", saved.mimeType)
            val expected = ByteArrayOutputStream()
            withContext(Dispatchers.IO) { bitmap.compress(Bitmap.CompressFormat.JPEG, 67, expected) }
            val uploads = ScreenshotUploads(this, ScreenshotClient { request ->
                FakeCall(request) {
                    assertArrayEquals(expected.toByteArray(), parts(request).second)
                    response(request, 413, "<html>Request body too large</html>")
                }
            })
            uploads.configure(target)
            uploads.enqueue(uploads.captureCompleted()!!) { files.prepare(saved) }
            withTimeout(5_000.milliseconds) { uploads.status.first { it?.message?.contains("Upload too large") == true } }
            withTimeout(5_000.milliseconds) {
                while (context.cacheDir.list()?.filter { it.startsWith("screenshot-upload-") }?.toSet() != beforeFiles) delay(
                    10.milliseconds
                )
            }
            assertArrayEquals(expected.toByteArray(), withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(saved.uri)!!.use { it.readBytes() }
            })
        } finally {
            bitmap.recycle()
            saved?.let { context.contentResolver.delete(it.uri, null, null) }
        }
    }
}
