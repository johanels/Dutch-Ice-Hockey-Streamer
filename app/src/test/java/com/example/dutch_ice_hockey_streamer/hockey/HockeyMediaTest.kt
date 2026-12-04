package com.example.dutch_ice_hockey_streamer.hockey

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class HockeyMediaTest {
    private class Cache : HockeyDiscoveryCache {
        val entries = mutableMapOf<String, String>()
        var failWrite = false
        override suspend fun read(key: String) = entries[key]
        override suspend fun write(key: String, value: String) {
            if (failWrite) throw IOException("disk full")
            entries[key] = value
        }
        override suspend fun delete(key: String) { entries.remove(key) }
    }

    private val credentials = HockeyCredentials("secret", "site")
    private val game = HockeyScheduleGame("game", "division", "h", "a", "Home", "Away",
        "home-fallback", "away-fallback", null, null, false, false)
    private fun team(logo: String?, vararg portraits: String) = JSONObject().put("data",
        JSONObject().put("teamData", JSONObject().put("images", JSONObject().put("teamLogo", logo)))
            .put("teamRoster", JSONArray().apply {
                portraits.forEach { put(JSONObject().put("images", JSONObject().put("playerSmallPortrait", it))) }
            }))

    @Test fun cachesImagesForOfflineReprepareAndRetainsThemOnFailedRefresh() = runBlocking {
        val cache = Cache()
        val calls = Collections.synchronizedList(mutableListOf<String>())
        var offline = false
        val media = HockeyMedia(cache) { url ->
            calls.add(url)
            if (offline) throw IOException("offline")
            "data:image/png;base64,${url.reversed()}"
        }
        val home = team("home-logo", "shared", "home-player")
        val away = team(null, "shared")
        val first = media.prepare(credentials, game, home, away, false)
        assertNull(first.warning)
        assertEquals(5, calls.size)
        assertEquals(first.value["HOME:0"], first.value["AWAY:0"])
        assertNotNull(first.value["HOME"])
        assertNotNull(first.value["AWAY"])
        assertTrue(cache.entries.keys.none { it.contains("secret") })
        assertTrue(cache.entries.values.none { it.contains("secret") })

        offline = true
        val cached = media.prepare(credentials, game, home, away, false)
        assertEquals(first.value, cached.value)
        assertEquals(5, calls.size)
        val refreshed = media.prepare(credentials, game, home, away, true)
        assertEquals(first.value, refreshed.value)
        assertTrue(refreshed.warning!!.contains("cached images"))
        assertEquals(10, calls.size)
    }

    @Test fun missingImagesUsePlaceholdersAndCacheWriteFailureIsReported() = runBlocking {
        val cache = Cache()
        val media = HockeyMedia(cache) { url ->
            if (url == "bad") throw IOException("offline")
            "data:image/png;base64,AA=="
        }
        val home = team("bad", "good")
        val away = team(null)
        val result = media.prepare(credentials, game, home, away, false)
        assertFalse(result.value.containsKey("HOME"))
        assertTrue(result.value.containsKey("HOME:0"))
        assertTrue(result.warning!!.contains("placeholders"))
        cache.failWrite = true
        val failure = media.prepare(credentials, game, home, away, true)
        assertTrue(failure.value.isEmpty())
        assertTrue(failure.warning!!.contains("offline use"))
    }

    @Test fun prioritizesBothTeamLogosWhenImageLimitIsExceeded() = runBlocking {
        val cache = Cache()
        val downloads = AtomicInteger()
        val media = HockeyMedia(cache) {
            downloads.incrementAndGet()
            "data:image/png;base64,AA=="
        }
        val home = team("home", *Array(80) { "portrait-$it" })
        val result = media.prepare(credentials, game, home, team("away"), false)
        assertEquals(72, downloads.get())
        assertTrue(result.value.containsKey("HOME"))
        assertTrue(result.value.containsKey("AWAY"))
        assertEquals(72, result.value.size)
        assertTrue(result.value.containsKey("PLAYER_FALLBACK"))
        assertTrue(result.warning!!.contains("11 team or player image(s)"))
    }

    @Test fun usesScheduleLogosWhenTeamDetailsAreMissing() = runBlocking {
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val media = HockeyMedia(Cache()) { url ->
            calls.add(url)
            "data:image/png;base64,AA=="
        }
        val result = media.prepare(credentials, game, JSONObject(), JSONObject(), false)
        assertEquals(setOf("home-fallback", "away-fallback"), calls.toSet())
        assertEquals(setOf("HOME", "AWAY"), result.value.keys)
        assertNull(result.warning)
    }

    @Test fun cachesSharedGhostForMissingAndUnavailablePortraits() = runBlocking {
        val cache = Cache()
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val ghostUrl = "https://api.hockeydata.net/img/icehockey/_static/ghost-player.png"
        var offline = false
        val media = HockeyMedia(cache) { url ->
            calls.add(url)
            if (offline || url == "broken") throw IOException("offline")
            "data:image/png;base64,${if (url == ghostUrl) "GHOST" else "OTHER"}"
        }
        val home = team("home", "", "broken")
        val away = team("away", "null")
        val first = media.prepare(credentials, game, home, away, false)
        assertEquals("data:image/png;base64,GHOST", first.value["PLAYER_FALLBACK"])
        assertEquals(1, calls.count { it == ghostUrl })
        assertFalse(first.value.containsKey("HOME:0"))
        assertFalse(first.value.containsKey("HOME:1"))
        assertFalse(first.value.containsKey("AWAY:0"))
        assertTrue(first.warning!!.contains("unavailable"))
        offline = true
        val restored = media.prepare(credentials, game, home, away, false)
        assertEquals(first.value["PLAYER_FALLBACK"], restored.value["PLAYER_FALLBACK"])
        assertEquals(1, calls.count { it == ghostUrl })
    }

    @Test fun deletingGameMediaCacheDoesNotDeleteOtherGames() = runBlocking {
        val cache = Cache()
        var downloads = 0
        val media = HockeyMedia(cache) {
            downloads++
            "data:image/png;base64,AA=="
        }
        val other = game.copy(id = "other")
        val home = team("home", "player")
        val away = team("away")
        media.prepare(credentials, game, home, away, false)
        media.prepare(credentials, other, home, away, false)
        val before = downloads
        cache.delete(media.cacheKey(credentials, game))
        media.prepare(credentials, other, home, away, false)
        assertEquals(before, downloads)
        media.prepare(credentials, game, home, away, false)
        assertTrue(downloads > before)
    }

    @Test fun downloadsPlayerIdSlotsAndPreservesExistingMedia() = runBlocking {
        val cache = Cache()
        val media = HockeyMedia(cache) { "data:image/png;base64,AA==" }

        val result = media.preparePlayerPortraits(
            credentials,
            game,
            mapOf("HOME" to "existing-logo"),
            mapOf("PLAYER:guest" to "guest-portrait")
        )

        assertEquals("existing-logo", result.value["HOME"])
        assertEquals("data:image/png;base64,AA==", result.value["PLAYER:guest"])
        assertNull(result.warning)
        assertEquals(1, cache.entries.size)
    }
}
