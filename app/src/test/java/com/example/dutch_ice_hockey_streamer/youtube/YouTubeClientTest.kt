package com.example.dutch_ice_hockey_streamer.youtube

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class YouTubeClientTest {
    private val requests = mutableListOf<Request>()
    private fun client(vararg responses: Pair<Int, String>): YouTubeClient {
        var index = 0
        return YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            val (code, body) = responses[index++]
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("Test").body(body.toResponseBody()).build()
        }.build())
    }

    private fun broadcast(id: String = "broadcast") = """{"id":"$id","snippet":{"title":"Hockey"},
        "status":{"privacyStatus":"unlisted"},"contentDetails":{"enableAutoStart":true}}"""

    @Test fun channelLookupUsesAuthorizedIdentityAndHeaderOnly() = runBlocking {
        val channels = client(200 to """{"items":[{"id":"channel","snippet":{"title":"Test"}}]}""").channels("private-token")
        assertEquals(listOf(YouTubeChannel("channel", "Test")), channels)
        assertEquals("true", requests.single().url.queryParameter("mine"))
        assertEquals("Bearer private-token", requests.single().header("Authorization"))
        assertFalse(requests.single().url.toString().contains("private-token"))
    }

    @Test fun broadcastsFollowPaginationAndRetainVisibility() = runBlocking {
        val result = client(
            200 to """{"items":[${broadcast("first")}],"nextPageToken":"next"}""",
            200 to """{"items":[${broadcast("second")}]}"""
        ).broadcasts("token")
        assertEquals(listOf("first", "second"), result.map { it.id })
        assertTrue(result.all { it.privacy == "unlisted" && it.autoStart == true })
        assertEquals("next", requests[1].url.queryParameter("pageToken"))
        assertEquals("upcoming", requests[0].url.queryParameter("broadcastStatus"))
    }

    @Test fun scheduledStartIsParsedWhenPresent() {
        val json = JSONObject(broadcast()).also {
            it.getJSONObject("snippet").put("scheduledStartTime", "2026-12-02T18:30:00Z")
        }
        assertEquals("2026-12-02T18:30:00Z", YouTubeClient.parseBroadcast(json).scheduledStartTime)
        assertEquals("", YouTubeClient.parseBroadcast(JSONObject(broadcast())).scheduledStartTime)
    }

    @Test fun createRequiresAudienceAndSendsExplicitVisibility() = runBlocking {
        client(200 to broadcast()).create("token", "Hockey", "unlisted", false, "Match details")
        val body = JSONObject(Buffer().also { requests.single().body!!.writeTo(it) }.readUtf8())
        assertEquals("POST", requests.single().method)
        assertEquals("Match details", body.getJSONObject("snippet").getString("description"))
        assertEquals("unlisted", body.getJSONObject("status").getString("privacyStatus"))
        assertFalse(body.getJSONObject("status").getBoolean("selfDeclaredMadeForKids"))
        assertTrue(body.getJSONObject("contentDetails").getBoolean("enableAutoStart"))
        assertTrue(body.getJSONObject("contentDetails").getBoolean("enableAutoStop"))
    }

    @Test fun previewBroadcastRequiresExplicitLiveAndExplicitStop() = runBlocking {
        client(200 to broadcast()).create("token", "Hockey", "private", false,
            "Details", previewBeforeLive = true)
        val body = JSONObject(Buffer().also { requests.single().body!!.writeTo(it) }.readUtf8())
        val details = body.getJSONObject("contentDetails")
        assertFalse(details.getBoolean("enableAutoStart"))
        assertFalse(details.getBoolean("enableAutoStop"))
        assertTrue(details.getJSONObject("monitorStream").getBoolean("enableMonitorStream"))
        assertEquals(0, details.getJSONObject("monitorStream").getInt("broadcastStreamDelayMs"))
    }

    @Test fun existingBroadcastMustExplicitlyDisableAutostartButAllowMonitor() {
        val safe = YouTubeBroadcast("b", "Game", "private", "s", false, true)
        safe.requireManualStart()
        safe.copy(monitorEnabled = false).requireManualStart()
        val unsafe = listOf(
            safe.copy(autoStart = true), safe.copy(autoStart = null)
        )
        unsafe.forEach {
            try {
                it.requireManualStart()
                fail("Unsafe or unknown settings must not be sent video")
            } catch (_: YouTubeException) { }
        }
    }

    @Test fun legacyBroadcastEnablesMonitorWithoutChangingOtherSettings() = runBlocking {
        val resource = JSONObject(broadcast()).also {
            it.getJSONObject("status").put("lifeCycleStatus", "ready")
            it.getJSONObject("contentDetails").put("enableAutoStart", false)
                .put("enableAutoStop", false).put("enableDvr", true)
                .put("latencyPreference", "normal").put("boundStreamId", "stream")
                .put("monitorStream", JSONObject().put("enableMonitorStream", false)
                    .put("broadcastStreamDelayMs", 0).put("embedHtml", "read-only"))
        }
        val enabled = JSONObject(resource.toString()).also {
            it.getJSONObject("contentDetails").getJSONObject("monitorStream").put("enableMonitorStream", true)
        }
        val result = client(
            200 to """{"items":[$resource]}""",
            200 to "{}",
            200 to """{"items":[$enabled]}"""
        ).preparePreview("token", "broadcast")
        assertEquals(true, result.monitorEnabled)
        assertEquals("stream", result.streamId)
        assertEquals("PUT", requests[1].method)
        assertEquals("contentDetails", requests[1].url.queryParameter("part"))
        val details = JSONObject(Buffer().also { requests[1].body!!.writeTo(it) }.readUtf8())
            .getJSONObject("contentDetails")
        assertFalse(details.getBoolean("enableAutoStart"))
        assertFalse(details.getBoolean("enableAutoStop"))
        assertTrue(details.getBoolean("enableDvr"))
        assertEquals("normal", details.getString("latencyPreference"))
        assertFalse(details.has("boundStreamId"))
        assertFalse(details.getJSONObject("monitorStream").has("embedHtml"))
        assertFalse(requests.any { it.url.pathSegments.last() == "transition" })
    }

    @Test fun enabledMonitorNeedsNoUpdateAndUnsafeBroadcastsAreNeverMutated() = runBlocking {
        for ((autoStart, monitor, status) in listOf(
            Triple(false, true, "ready"), Triple(true, false, "ready"),
            Triple(false, false, "live"), Triple(false, false, "testing")
        )) {
            requests.clear()
            val resource = JSONObject(broadcast()).also {
                it.getJSONObject("status").put("lifeCycleStatus", status)
                it.getJSONObject("contentDetails").put("enableAutoStart", autoStart)
                    .put("monitorStream", JSONObject().put("enableMonitorStream", monitor))
            }
            try {
                val ready = client(200 to """{"items":[$resource]}""").preparePreview("token", "broadcast")
                assertTrue(!autoStart && monitor)
                assertEquals(true, ready.monitorEnabled)
            } catch (_: YouTubeException) {
                assertTrue(autoStart || !monitor)
            }
            assertEquals(1, requests.size)
        }
    }

    @Test fun transitionChecksYouTubeStreamStatusBeforeSendingLiveOrTesting() = runBlocking {
        val api = client(
            200 to """{"items":[{"status":{"streamStatus":"inactive"}}]}""",
            200 to """{"items":[{"status":{"streamStatus":"active"}}]}""",
            200 to """{"id":"broadcast","status":{"lifeCycleStatus":"testing"}}""",
            200 to """{"id":"broadcast","status":{"lifeCycleStatus":"complete"}}"""
        )
        try {
            api.transition("token", "broadcast", "stream", YouTubeTransition.LIVE)
            fail("Inactive stream must not be transitioned live")
        } catch (e: YouTubeException) {
            assertTrue(e.message.orEmpty().contains("active stream"))
        }
        assertEquals(1, requests.size)
        api.transition("token", "broadcast", "stream", YouTubeTransition.TESTING)
        assertEquals("stream", requests[1].url.queryParameter("id"))
        assertEquals("POST", requests[2].method)
        assertEquals("testing", requests[2].url.queryParameter("broadcastStatus"))
        assertEquals("", Buffer().also { requests[2].body!!.writeTo(it) }.readUtf8())
        api.transition("token", "broadcast", "stream", YouTubeTransition.COMPLETE)
        assertEquals("complete", requests[3].url.queryParameter("broadcastStatus"))
    }

    @Test fun missingStreamDoesNotTransition() = runBlocking {
        val api = client(200 to """{"items":[]}""")
        try {
            api.transition("token", "broadcast", "stream", YouTubeTransition.TESTING)
            fail("Missing stream must not be transitioned")
        } catch (_: YouTubeException) { }
        assertEquals(1, requests.size)
    }

    @Test fun thumbnailUploadUsesMediaEndpointAndRejectsInvalidImages() = runBlocking {
        val image = byteArrayOf(1, 2, 3)
        val api = client(200 to """{"items":[]}""")
        api.setThumbnail("token", "broadcast", image, "image/png")
        val request = requests.single()
        assertEquals("/upload/youtube/v3/thumbnails/set", request.url.encodedPath)
        assertEquals("media", request.url.queryParameter("uploadType"))
        assertEquals("broadcast", request.url.queryParameter("videoId"))
        assertEquals("image/png", request.body!!.contentType().toString())
        assertArrayEquals(image, Buffer().also { request.body!!.writeTo(it) }.readByteArray())
        for ((bytes, type) in listOf(byteArrayOf() to "image/png", image to "image/gif")) {
            try {
                api.setThumbnail("token", "broadcast", bytes, type)
                fail("Invalid thumbnail must not be sent")
            } catch (_: IllegalArgumentException) { }
        }

        @Test fun descriptionUpdateReplacesOldEventsAndPreservesBase() = runBlocking {
            client(
                200 to """{"items":[{"id":"broadcast","snippet":{"title":"Game",
                    "description":"Base details\n\nStream events\n00:00:10 Edited in Studio","categoryId":"17"}}]}""",
                200 to """{"id":"broadcast"}"""
            ).updateDescription("token", YouTubeBroadcast(
                "broadcast", "Game", "private", "stream", false,
                description = "Stale local description"),
                listOf("00:00:20 Goal scored", "00:01:00 Period ended"))
            assertEquals("PUT", requests[1].method)
            val body = JSONObject(Buffer().also { requests[1].body!!.writeTo(it) }.readUtf8())
            assertEquals("/youtube/v3/videos", requests[1].url.encodedPath)
            assertEquals("Base details\n\nStream events\n00:00:20 Goal scored\n00:01:00 Period ended",
                body.getJSONObject("snippet").getString("description"))
            assertEquals("17", body.getJSONObject("snippet").getString("categoryId"))
        }

        @Test fun descriptionsRespectYouTubeLimit() {
            val description = descriptionWithEvents("Base", List(200) { "00:00:00 ${"x".repeat(100)}" })
            assertTrue(description.length <= 5000)
            assertTrue(description.contains("5,000 character limit"))
            assertTrue(descriptionWithEvents("x".repeat(5000), listOf("00:00:00 Goal")).length <= 5000)
        }
        assertEquals(1, requests.size)
    }

    @Test fun descriptionsRespectTheLimitAndDefaultToEmptyForManualCallers() = runBlocking {
        client(200 to broadcast()).create("token", "Hockey", "private", false)
        val manual = JSONObject(Buffer().also { requests.single().body!!.writeTo(it) }.readUtf8())
        assertEquals("", manual.getJSONObject("snippet").getString("description"))
        requests.clear()
        client(200 to broadcast()).create("token", "Hockey", "private", false, "x".repeat(5000))
        val full = JSONObject(Buffer().also { requests.single().body!!.writeTo(it) }.readUtf8())
        assertEquals(5000, full.getJSONObject("snippet").getString("description").length)
        requests.clear()
        for (invalid in listOf("x".repeat(5001), "<unsupported>")) {
            try {
                client().create("token", "Hockey", "private", false, invalid)
                fail("Invalid descriptions must not be sent")
            } catch (_: IllegalArgumentException) { }
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun prepareStreamBindsAndUsesSecureIngestion() = runBlocking {
        val api = client(200 to """{"id":"stream"}""", 200 to """{"id":"broadcast"}""",
            200 to """{"items":[{"cdn":{"ingestionInfo":{"rtmpsIngestionAddress":"rtmps://example.test/live2","streamName":"private-key"}}}]}""")
        val stream = api.createStream("token")
        api.bind("token", "broadcast", stream)
        val destination = api.destination("token", stream)
        assertEquals("rtmps://example.test/live2", destination.url)
        assertEquals("private-key", destination.key)
        assertFalse(destination.toString().contains("private-key"))
        assertEquals("stream", requests[1].url.queryParameter("streamId"))
        assertEquals("/youtube/v3/liveBroadcasts/bind", requests[1].url.encodedPath)
    }

    @Test fun errorsAreActionableAndDoNotExposeRawResponses() = runBlocking {
        val cases = listOf(
            Triple(401, "", "Reconnect"),
            Triple(403, "liveStreamingNotEnabled", "Enable live streaming"),
            Triple(403, "quotaExceeded", "quota"),
            Triple(403, "insufficientPermissions", "permissions"),
            Triple(429, "", "limiting")
        )
        for ((status, reason, expected) in cases) {
            val body = """{"error":{"message":"private-token","errors":[{"reason":"$reason"}]}}"""
            try {
                client(status to body).channels("private-token")
                fail("Expected failure")
            } catch (e: YouTubeException) {
                assertTrue(e.message.orEmpty().contains(expected, ignoreCase = true))
                assertFalse(e.message.orEmpty().contains("private-token"))
            }
        }
    }

    @Test fun malformedOversizedAndInsecureResponsesAreRejected() = runBlocking {
        for (body in listOf("not json", "x".repeat(2 * 1024 * 1024 + 1))) {
            try {
                client(200 to body).channels("token")
                fail("Expected failure")
            } catch (_: YouTubeException) { }
        }
        try {
            client(200 to """{"items":[{"cdn":{"ingestionInfo":{"rtmpsIngestionAddress":"rtmp://example.test/live","streamName":"key"}}}]}""")
                .destination("token", "stream")
            fail("Expected secure endpoint rejection")
        } catch (_: YouTubeException) { }
    }

    @Test fun networkFailuresOmitTokenAndUrl() = runBlocking {
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor {
            throw IOException("private-token https://private.test")
        }.build())
        try {
            api.channels("private-token")
            fail("Expected failure")
        } catch (e: YouTubeException) {
            assertFalse(e.message.orEmpty().contains("private-token"))
            assertFalse(e.message.orEmpty().contains("private.test"))
        }
    }
}
