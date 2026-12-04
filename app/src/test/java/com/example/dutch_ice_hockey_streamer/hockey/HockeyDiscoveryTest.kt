package com.example.dutch_ice_hockey_streamer.hockey

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class HockeyDiscoveryTest {
    private class Cache : HockeyDiscoveryCache {
        val entries = mutableMapOf<String, String>()
        var failRead = false
        var failWrite = false
        override suspend fun read(key: String): String? {
            if (failRead) throw IOException("cache read failed")
            return entries[key]
        }
        override suspend fun write(key: String, value: String) {
            if (failWrite) throw IOException("cache write failed")
            entries[key] = value
        }
        override suspend fun delete(key: String) { entries.remove(key) }
    }

    @Test fun cachesByCredentialsAndParentAndFallsBackOnRefresh() = runBlocking {
        val cache = Cache()
        var calls = 0
        var offline = false
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            if (offline) throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"statusId":1,"data":[{"seasonId":42,"seasonName":"Season"}]}""".toResponseBody())
                .build()
        }.build()
        val discovery = HockeyDiscovery(cache, HockeyDataClient(http))
        val credential = HockeyCredentials("secret-key", "example.test")
        val first = discovery.seasons(credential, "league-a")
        assertFalse(first.cached)
        assertEquals(1, calls)
        assertTrue(discovery.seasons(credential, "league-a").cached)
        assertEquals(1, calls)
        discovery.seasons(credential, "league-b")
        discovery.seasons(HockeyCredentials("another-key", "example.test"), "league-a")
        assertEquals(3, calls)
        assertEquals(3, cache.entries.size)
        assertTrue(cache.entries.keys.none { it.contains("secret-key") })
        offline = true
        val stale = discovery.seasons(credential, "league-a", refresh = true)
        assertTrue(stale.cached)
        assertNotNull(stale.warning)
        assertEquals(first.value, stale.value)
        try {
            discovery.seasons(credential, "missing")
            fail("A cache miss must fail while offline")
        } catch (_: HockeyDataException) {
            assertEquals(5, calls)
        }

    }

    @Test fun preparesAndReusesGameReportAndBothTeamRostersOffline() = runBlocking {
        val cache = Cache()
        var calls = 0
        var offline = false
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            if (offline) throw IOException("offline")
            val url = chain.request().url
            assertEquals("key", url.queryParameter("apiKey"))
            val body = when (url.pathSegments.last()) {
                "GetGameReport" -> """{"statusId":1,"data":{"gameData":{"id":"g"}}}"""
                "GetTeamDetails" -> """{"statusId":1,"data":{"teamData":{"id":"${url.queryParameter("teamId")}"},"teamRoster":[]}}"""
                else -> error("Unexpected endpoint")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val discovery = HockeyDiscovery(cache, HockeyDataClient(http))
        val credentials = HockeyCredentials("key", "example.test")
        val game = HockeyScheduleGame("g", "d", "h", "a", "Home", "Away", null, null,
            null, null, false, false)
        assertFalse(discovery.prepareGame(credentials, game).cached)
        assertEquals(3, calls)
        offline = true
        val cached = discovery.prepareGame(credentials, game)
        assertTrue(cached.cached)
        assertEquals(3, calls)
        assertEquals("h", cached.value.homeTeam.getJSONObject("data").getJSONObject("teamData").getString("id"))
        assertEquals("a", cached.value.awayTeam.getJSONObject("data").getJSONObject("teamData").getString("id"))
        val refreshed = discovery.prepareGame(credentials, game, refresh = true)
        assertTrue(refreshed.cached)
        assertNotNull(refreshed.warning)
        assertEquals(6, calls)
        assertEquals("g", refreshed.value.report.getJSONObject("data").getJSONObject("gameData").getString("id"))
    }

    @Test fun cannotPrepareOfflineWithoutBothCachedRosters() = runBlocking {
        val cache = Cache()
        var offline = false
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            if (offline || url.queryParameter("teamId") == "a") throw IOException("offline")
            val body = when (url.pathSegments.last()) {
                "GetGameReport" -> """{"statusId":1,"data":{"gameData":{"id":"g"}}}"""
                "GetTeamDetails" -> """{"statusId":1,"data":{"teamData":{"id":"h"},"teamRoster":[]}}"""
                else -> error("Unexpected endpoint")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val discovery = HockeyDiscovery(cache, HockeyDataClient(http))
        val credentials = HockeyCredentials("key", "example.test")
        val game = HockeyScheduleGame("g", "d", "h", "a", "Home", "Away", null, null,
            null, null, false, false)
        assertThrows(HockeyDataException::class.java) {
            runBlocking { discovery.prepareGame(credentials, game) }
        }
        assertEquals(2, cache.entries.size)
        offline = true
        assertThrows(HockeyDataException::class.java) {
            runBlocking { discovery.prepareGame(credentials, game) }
        }
        Unit
    }

    @Test fun eventRefreshKeepsMostRecentReportWhenOfflineOrInvalid() = runBlocking {
        val cache = Cache()
        var mode = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (mode == 2) throw IOException("offline")
            val id = if (mode == 3) "other-game" else "g"
            val body = """{"statusId":1,"data":{"gameData":{"id":"$id"},"events":[{"event":"homeGoal","gameTime":${mode + 1}}]}}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val discovery = HockeyDiscovery(cache, HockeyDataClient(http))
        val credentials = HockeyCredentials("key", "example.test")
        val game = HockeyScheduleGame("g", "d", "h", "a", "Home", "Away", null, null,
            null, null, false, false)
        assertEquals(1, discovery.refreshEvents(credentials, game).value
            .getJSONObject("data").getJSONArray("events").getJSONObject(0).getInt("gameTime"))
        mode = 1
        assertEquals(2, discovery.refreshEvents(credentials, game).value
            .getJSONObject("data").getJSONArray("events").getJSONObject(0).getInt("gameTime"))
        for (failure in listOf(2, 3)) {
            mode = failure
            val fallback = discovery.refreshEvents(credentials, game)
            assertTrue(fallback.cached)
            assertNotNull(fallback.warning)
            assertEquals(2, fallback.value.getJSONObject("data").getJSONArray("events")
                .getJSONObject(0).getInt("gameTime"))
        }
    }

    @Test fun publishedLineupPlayerOutsideTeamRosterGetsPortrait() = runBlocking {
        val cache = Cache()
        val endpoints = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val endpoint = chain.request().url.pathSegments.last()
            endpoints += endpoint
            val body = when (endpoint) {
                "GetGameReport" -> """{"statusId":1,"data":{"gameData":{"id":"g","gameStatus":2},
                    "homeFieldPlayers":[
                        {"id":"known"},
                        {"id":"guest"}
                    ]}}"""
                "GetPlayerDetails" -> {
                    assertEquals("guest", chain.request().url.queryParameter("playerId"))
                    """{"statusId":1,"data":{"playerData":{"id":"guest",
                        "images":{"playerSmallPortrait":"guest-portrait"}}}}"""
                }
                else -> error("Unexpected endpoint")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val media = HockeyMedia(cache) { url ->
            assertEquals("guest-portrait", url)
            "data:image/png;base64,AA=="
        }
        val discovery = HockeyDiscovery(cache, HockeyDataClient(http), media)
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("g", "d", "h", "a", "Home", "Away",
                null, null, null, null, false, false),
            org.json.JSONObject("""{"data":{"gameData":{"id":"g","gameStatus":0}}}"""),
            org.json.JSONObject("""{"data":{"teamRoster":[{"id":"known"}]}}"""),
            org.json.JSONObject("""{"data":{"teamRoster":[]}}"""),
            mapOf("HOME" to "existing-logo")
        )

        val result = discovery.refreshGame(
            HockeyCredentials("key", "example.test"), prepared
        )

        assertEquals(listOf("GetGameReport", "GetPlayerDetails"), endpoints)
        assertEquals("existing-logo", result.value.media["HOME"])
        assertEquals("data:image/png;base64,AA==", result.value.media["PLAYER:guest"])
        discovery.refreshGame(
            HockeyCredentials("key", "example.test"),
            prepared.copy(report = result.value.report, media = result.value.media)
        )
        assertEquals(
            listOf("GetGameReport", "GetPlayerDetails", "GetGameReport"),
            endpoints
        )
    }

    @Test fun invalidCacheCanBeRepairedOnlineAndFailsExplicitlyOffline() = runBlocking {
        val cache = Cache()
        var online = true
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            if (!online) throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"statusId":1,"data":{"gameData":{"id":"g"}}}""".toResponseBody()).build()
        }.build()
        val discovery = HockeyDiscovery(cache, HockeyDataClient(http))
        val credentials = HockeyCredentials("secret-key", "example.test")
        val game = HockeyScheduleGame("g", "d", "h", "a", "Home", "Away",
            null, null, null, null, false, false)
        discovery.refreshEvents(credentials, game)
        val key = cache.entries.keys.single()
        for (invalid in listOf(
            "{invalid",
            """{"statusId":1,"data":{"gameData":{"id":"wrong"}}}""",
            """{"statusId":0,"data":{"gameData":{"id":"g"}}}"""
        )) {
            cache.entries[key] = invalid
            online = false
            val exception = assertThrows(HockeyDataException::class.java) {
                runBlocking { discovery.refreshEvents(credentials, game) }
            }
            assertTrue(exception.message!!.contains("cache is invalid or unreadable"))
            assertFalse(exception.message!!.contains("secret-key"))
            assertEquals(invalid, cache.entries[key])
            online = true
            val repaired = discovery.refreshEvents(credentials, game)
            assertFalse(repaired.cached)
            assertTrue(repaired.warning!!.contains("replaced"))
            assertEquals("g", repaired.value.getJSONObject("data").getJSONObject("gameData").getString("id"))
            assertTrue(cache.entries[key]!!.contains("\"id\":\"g\""))
        }
        assertEquals(7, calls)
    }

    @Test fun unreadableCacheCanRecoverAndWriteFailureIsNotReportedAsNetworkFallback() = runBlocking {
        val cache = Cache()
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"statusId":1,"data":[{"seasonId":42,"seasonName":"Season"}]}""".toResponseBody())
                .build()
        }.build()
        val discovery = HockeyDiscovery(cache, HockeyDataClient(http))
        val credentials = HockeyCredentials("key", "example.test")
        discovery.seasons(credentials, "league")
        cache.failRead = true
        val recovered = discovery.seasons(credentials, "league")
        assertFalse(recovered.cached)
        assertTrue(recovered.warning!!.contains("replaced"))
        cache.failRead = false
        cache.failWrite = true
        val error = assertThrows(IOException::class.java) {
            runBlocking { discovery.seasons(credentials, "league", refresh = true) }
        }
        assertEquals("cache write failed", error.message)
        assertEquals(3, calls)
    }
}
