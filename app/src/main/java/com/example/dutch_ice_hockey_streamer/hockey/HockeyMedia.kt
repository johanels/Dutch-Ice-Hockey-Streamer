package com.example.dutch_ice_hockey_streamer.hockey

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import org.json.JSONException
import java.io.IOException
import java.security.MessageDigest

fun interface HockeyMediaDownloader {
    suspend fun download(url: String): String
}

class HockeyMedia(private val cache: HockeyDiscoveryCache, private val downloader: HockeyMediaDownloader) {
    fun cacheKey(credentials: HockeyCredentials, game: HockeyScheduleGame): String =
        hash("hockey-media", credentials.apiKey, credentials.referer, game.divisionId, game.id)

    suspend fun prepare(
        credentials: HockeyCredentials,
        game: HockeyScheduleGame,
        home: JSONObject,
        away: JSONObject,
        refresh: Boolean
    ): HockeyDiscoveryResult<Map<String, String>> = withContext(Dispatchers.IO) {
        val references = linkedMapOf<String, String>()
        fun add(key: String, value: String?) {
            if (!value.isNullOrBlank() && value != "null") references[key] = value
        }
        fun logo(side: String, data: JSONObject, fallbackLogo: String?) {
            add(side, data.optJSONObject("data")?.optJSONObject("teamData")?.optJSONObject("images")
                ?.optString("teamLogo")?.takeIf { it.isNotBlank() && it != "null" } ?: fallbackLogo)
        }
        fun roster(side: String, data: JSONObject) {
            val root = data.optJSONObject("data") ?: return
            val roster = root.optJSONArray("teamRoster") ?: return
            for (index in 0 until roster.length()) {
                add("$side:$index", roster.optJSONObject(index)?.optJSONObject("images")
                    ?.optString("playerSmallPortrait"))
            }
        }
        logo("HOME", home, game.homeLogoUrl)
        logo("AWAY", away, game.awayLogoUrl)
        if (listOf(home, away).any { team ->
                val roster = team.optJSONObject("data")?.optJSONArray("teamRoster")
                roster != null && (0 until roster.length()).any { roster.optJSONObject(it) != null }
            }) {
            add("PLAYER_FALLBACK", GHOST_PLAYER_URL)
        }
        roster("HOME", home)
        roster("AWAY", away)
        val key = cacheKey(credentials, game)
        val stored = try {
            cache.read(key)?.let(::JSONObject) ?: JSONObject()
        } catch (_: IOException) {
            return@withContext HockeyDiscoveryResult(emptyMap(), cached = false,
                warning = "Could not read the team and player image cache; placeholders will be shown.")
        } catch (_: JSONException) {
            return@withContext HockeyDiscoveryResult(emptyMap(), cached = false,
                warning = "The team and player image cache is invalid; placeholders will be shown.")
        }
        val urls = references.values.distinct().take(MAX_IMAGES)
        val semaphore = Semaphore(4)
        val resolved = coroutineScope {
            urls.map { url ->
                async {
                    semaphore.withPermit {
                        val imageKey = hash(url)
                        val old = stored.optString(imageKey).takeIf(::isValidDataUrl)
                        if (old != null && !refresh) return@withPermit Triple(imageKey, old, false)
                        try {
                            val image = downloader.download(url)
                            if (!isValidDataUrl(image)) throw IOException("Invalid cached image")
                            Triple(imageKey, image, false)
                        } catch (_: IOException) {
                            Triple(imageKey, old, true)
                        }
                    }
                }
            }.awaitAll()
        }
        val next = JSONObject()
        resolved.forEach { (imageKey, image, _) -> if (image != null) next.put(imageKey, image) }
        if (next.length() > 0) {
            try {
                cache.write(key, next.toString())
            } catch (_: IOException) {
                return@withContext HockeyDiscoveryResult(emptyMap(), cached = false,
                    warning = "Could not save team and player images for offline use; placeholders will be shown.")
            }
        }
        val byUrl = resolved.associate { (imageKey, image, _) -> imageKey to image }
        val images = references.mapNotNull { (slot, url) ->
            byUrl[hash(url)]?.let { slot to it }
        }.toMap()
        val missing = references.size - images.size
        val stale = resolved.count { (_, image, failed) -> failed && image != null }
        val warning = listOfNotNull(
            if (missing > 0) "$missing team or player image(s) unavailable; placeholders will be shown." else null,
            if (stale > 0) "$stale image(s) could not be refreshed; cached images will be used." else null
        ).joinToString(" ").ifBlank { null }
        HockeyDiscoveryResult(images, cached = false,
            warning = warning)
    }

    suspend fun preparePlayerPortraits(
        credentials: HockeyCredentials,
        game: HockeyScheduleGame,
        current: Map<String, String>,
        portraits: Map<String, String>,
        refresh: Boolean = false
    ): HockeyDiscoveryResult<Map<String, String>> = withContext(Dispatchers.IO) {
        val references = portraits.filterValues { it.isNotBlank() && it != "null" }
        if (references.isEmpty()) return@withContext HockeyDiscoveryResult(current, cached = true)
        val key = cacheKey(credentials, game)
        val stored = try {
            cache.read(key)?.let(::JSONObject) ?: JSONObject()
        } catch (_: IOException) {
            return@withContext HockeyDiscoveryResult(current, cached = false,
                warning = "Could not read the player image cache; placeholders will be shown.")
        } catch (_: JSONException) {
            return@withContext HockeyDiscoveryResult(current, cached = false,
                warning = "The player image cache is invalid; placeholders will be shown.")
        }
        val semaphore = Semaphore(4)
        val resolved = coroutineScope {
            references.values.distinct().map { url ->
                async {
                    semaphore.withPermit {
                        val imageKey = hash(url)
                        val old = stored.optString(imageKey).takeIf(::isValidDataUrl)
                        if (old != null && !refresh) return@withPermit Triple(imageKey, old, false)
                        try {
                            val image = downloader.download(url)
                            if (!isValidDataUrl(image)) throw IOException("Invalid downloaded image")
                            Triple(imageKey, image, false)
                        } catch (_: IOException) {
                            Triple(imageKey, old, true)
                        }
                    }
                }
            }.awaitAll()
        }
        resolved.forEach { (imageKey, image) -> if (image != null) stored.put(imageKey, image) }
        try {
            cache.write(key, stored.toString())
        } catch (_: IOException) {
            return@withContext HockeyDiscoveryResult(current, cached = false,
                warning = "Could not save player images for offline use; placeholders will be shown.")
        }
        val byUrl = resolved.associate { (imageKey, image) -> imageKey to image }
        val loaded = references.mapNotNull { (slot, url) ->
            byUrl[hash(url)]?.let { slot to it }
        }.toMap()
        val missing = references.size - loaded.size
        val stale = resolved.count { (_, image, failed) -> failed && image != null }
        val warning = listOfNotNull(
            if (missing > 0) "$missing lineup player image(s) unavailable; placeholders will be shown." else null,
            if (stale > 0) "$stale lineup player image(s) could not be refreshed; cached images will be used." else null
        ).joinToString(" ").ifBlank { null }
        HockeyDiscoveryResult(current + loaded, cached = false, warning = warning)
    }

    private fun isValidDataUrl(value: String): Boolean =
        value.startsWith("data:image/png;base64,") && value.length <= MAX_DATA_URL_CHARS

    private fun hash(vararg values: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        values.forEach { digest.update(it.toByteArray(Charsets.UTF_8)); digest.update(0) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val GHOST_PLAYER_URL = "https://api.hockeydata.net/img/icehockey/_static/ghost-player.png"
        const val MAX_IMAGES = 72
        const val MAX_DATA_URL_CHARS = 44 * 1024
    }
}
