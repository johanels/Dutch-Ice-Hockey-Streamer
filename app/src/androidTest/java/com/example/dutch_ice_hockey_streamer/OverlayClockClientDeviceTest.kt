package com.example.dutch_ice_hockey_streamer

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.milliseconds

@RunWith(AndroidJUnit4::class)
class OverlayClockClientDeviceTest {
    private val target = ClockTarget("https://configured-overlay.example:8443",
        "bb08e529-0c63-4e6a-b867-7a57e80b7581")
    private val body = """
        {"data":{"game_id":123,"overlay":"scoreboardfull","clock_running":true,
        "clock_runs_down":true,"clock_seconds_duration":1200,"clock_seconds_remaining":600,
        "clock_seconds_display":600,"clock_start":"2026-10-10T14:00:00+00:00","clock_stop":null}}
    """.trimIndent()

    private class FakeConnection(
        url: URL,
        private val code: Int,
        private val body: String,
        private val retryAfter: String? = null,
        private val read: (() -> InputStream)? = null
    ) : HttpURLConnection(url) {
        val written = ByteArrayOutputStream()
        var disconnected = false
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getOutputStream() = written
        override fun getResponseCode() = code
        override fun getInputStream(): InputStream = read?.invoke()
            ?: ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        override fun getHeaderField(name: String?): String? = if (name == "Retry-After") retryAfter else null
    }

    @Test fun sendsBooleanPayloadToConfiguredWebUidWithoutAuthenticationOrRedirects() = runBlocking {
        for (muted in listOf(false, true)) {
            lateinit var connection: FakeConnection
            val client = OverlayClockClient(openConnection = { url ->
                assertNotEquals(Looper.getMainLooper(), Looper.myLooper())
                FakeConnection(url, 200, body.replace("\"clock_running\":true",
                    "\"clock_running\":${!muted}")).also { connection = it }
            })
            val reply = withContext(Dispatchers.Main) { client.send(target, muted) }
            assertEquals(200, reply.code)
            assertEquals(!muted, reply.clockRunning)
            assertEquals(target.endpoint, connection.url.toString())
            assertEquals("POST", connection.requestMethod)
            assertEquals("application/json", connection.getRequestProperty("Accept"))
            assertEquals("application/json", connection.getRequestProperty("Content-Type"))
            val value = JSONObject(connection.written.toString("UTF-8")).get("microphone_muted")
            assertTrue(value is Boolean)
            assertEquals(muted, value)
            assertNull(connection.getRequestProperty("Authorization"))
            assertNull(connection.getRequestProperty("Cookie"))
            assertFalse(connection.instanceFollowRedirects)
            assertEquals(5_000, connection.connectTimeout)
            assertEquals(5_000, connection.readTimeout)
            assertTrue(connection.disconnected)
        }
    }

    @Test fun readsAllErrorStatusesAndValidationDetails() = runBlocking {
        for (code in listOf(404, 409, 422, 429, 500, 503)) {
            val json = """{"message":"Server explanation","errors":{"microphone_muted":["Must be boolean"]}}"""
            val connection = FakeConnection(URL(target.endpoint), code, json, "2")
            val reply = OverlayClockClient({ connection }).send(target, false)
            assertEquals(code, reply.code)
            assertTrue(reply.message.contains("Server explanation"))
            assertTrue(reply.message.contains("Must be boolean"))
            assertEquals(2_000L, reply.retryAfterMillis)
            assertNull(reply.clockRunning)
            assertTrue(connection.disconnected)
        }
    }

    @Test fun rejectsMalformedSuccessFieldsAndNeverClaimsSuccessForRedirect() = runBlocking {
        val invalidBodies = listOf(
            "<html>login</html>",
            body.replace("\"clock_running\":true", "\"clock_running\":\"true\""),
            body.replace("\"game_id\":123", "\"game_id\":\"123\""),
            body.replace("\"clock_seconds_remaining\":600", "\"clock_seconds_remaining\":600.5"),
            body.replace("\"clock_runs_down\":true", "\"clock_runs_down\":1"),
            body.replace("\"scoreboardfull\"", "\"scoreboardfullevents\""),
            body.replace("\"clock_stop\":null", "\"clock_stop\":123"),
            body.replace("2026-10-10T14:00:00+00:00", "not-a-date")
        )
        for (invalid in invalidBodies) {
            val reply = OverlayClockClient({ FakeConnection(it, 200, invalid) }).send(target, false)
            assertNull(reply.clockRunning)
            assertTrue(reply.message.startsWith("Invalid server"))
        }
        val redirect = OverlayClockClient({ FakeConnection(it, 302, "<html>login</html>") })
            .send(target, false)
        assertEquals(302, redirect.code)
        assertNull(redirect.clockRunning)
    }

    @Test fun retryAfterSupportsSecondsAndHttpDate() {
        assertEquals(2_000L, OverlayClockClient.parseRetryAfter("2"))
        assertEquals(0L, OverlayClockClient.parseRetryAfter("-1"))
        val now = 1_800_000_000_000L
        val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            Instant.ofEpochMilli(now + 10_000).atZone(ZoneOffset.UTC))
        assertEquals(10_000L, OverlayClockClient.parseRetryAfter(date, now))
        assertNull(OverlayClockClient.parseRetryAfter("bad"))
        assertNull(OverlayClockClient.parseRetryAfter(null))
    }

    @Test fun timeoutsAndCancellationDisconnectAndNeverEscapeAsSuccess() = runBlocking {
        val entered = Channel<Unit>(Channel.UNLIMITED)
        lateinit var connection: FakeConnection
        val client = OverlayClockClient(openConnection = {
            FakeConnection(it, 200, body, read = {
                entered.trySend(Unit)
                Thread.sleep(10_000)
                ByteArrayInputStream(body.toByteArray())
            }).also { c -> connection = c }
        }, requestTimeoutMillis = 100)
        try {
            client.send(target, false)
            fail("Expected request timeout")
        } catch (_: SocketTimeoutException) {
            assertTrue(connection.disconnected)
        }
        entered.receive()
        val job = launch { client.send(target, false) }
        withTimeout(2_000.milliseconds) { entered.receive() }
        job.cancelAndJoin()
        assertTrue(connection.disconnected)
    }

    @Test fun sharedMuteControlKeepsReplacementMusicIndependentFromClockFailures() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withContext(Dispatchers.Main) {
            val controller = LiveStreamController(context, object : LiveStreamController.Listener {
                override fun onStreamConnected() = Unit
                override fun onStreamFailed(reason: String) = Unit
                override fun onStreamDisconnected() = Unit
                override fun onRecordingError(reason: String) = Unit
                override fun onEncoderError(reason: String) = Unit
                override fun onOverlayFailed(id: String, reason: String) = Unit
            })
            val sync = ClockSynchronizer(CoroutineScope(coroutineContext),
                { _, _ -> ClockReply(409, "Not eligible") })
            try {
                controller.musicPlayer.setFolder("content://com.example.unavailable.music/tree/missing")
                controller.setAudioMuted(true)
                sync.setTarget(target)
                sync.setMicrophoneMuted(true, userAction = true)
                withTimeout(2_000.milliseconds) { sync.status.first { it.failed } }
                assertTrue(controller.musicPlayer.state.value.active)
                val effect = MeteringMuteEffect(AudioLevelMeter(), controller.musicPlayer)
                val pcm = byteArrayOf(1, 2, 3, 4)
                effect.muted = false
                assertSame(pcm, effect.process(pcm))
                effect.muted = true
                assertNotSame(pcm, effect.process(pcm))
                controller.setAudioMuted(false)
                assertFalse(controller.musicPlayer.state.value.active)
            } finally {
                sync.close()
                controller.release()
            }
        }
    }
}
