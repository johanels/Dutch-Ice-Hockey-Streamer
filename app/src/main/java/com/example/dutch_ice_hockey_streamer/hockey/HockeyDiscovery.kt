package com.example.dutch_ice_hockey_streamer.hockey

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import java.io.IOException
import java.security.MessageDigest

interface HockeyDiscoveryCache {
    suspend fun read(key: String): String?
    suspend fun write(key: String, value: String)
    suspend fun delete(key: String)
}

data class HockeyDiscoveryResult<T>(
    val value: T,
    val cached: Boolean,
    val warning: String? = null
)

data class HockeyGameRefresh(
    val report: JSONObject,
    val media: Map<String, String>
)

data class HockeyPreparedGame(
    val game: HockeyScheduleGame,
    val report: JSONObject,
    val homeTeam: JSONObject,
    val awayTeam: JSONObject,
    val media: Map<String, String> = emptyMap(),
    val mediaCacheKey: String? = null,
    val competition: HockeyPreference? = null
)

/**
 * Cached results are used until explicitly refreshed. Cache entries are
 * partitioned by credentials without writing the credentials themselves.
 */
class HockeyDiscovery(
    private val cache: HockeyDiscoveryCache,
    private val client: HockeyDataClient = HockeyDataClient(),
    private val media: HockeyMedia? = null
) {
    private val mutex = Mutex()

    suspend fun leagues(credentials: HockeyCredentials, refresh: Boolean = false) =
        load(credentials, "GetLeagues", mapOf("sport" to "icehockey"), refresh, HockeyDataParser::leagues)

    suspend fun seasons(credentials: HockeyCredentials, leagueId: String, refresh: Boolean = false) =
        load(credentials, "GetSeasons", mapOf("sport" to "icehockey", "leagueId" to leagueId),
            refresh, HockeyDataParser::seasons)

    suspend fun divisions(credentials: HockeyCredentials, leagueId: String, seasonId: String, refresh: Boolean = false) =
        load(credentials, "GetDivisionInfo", mapOf(
            "sport" to "icehockey", "leagueId" to leagueId, "id" to seasonId, "seasonId" to seasonId
        ), refresh, HockeyDataParser::divisions)

    suspend fun schedule(credentials: HockeyCredentials, divisionId: String, refresh: Boolean = false) =
        load(credentials, "Schedule", mapOf(
            "sport" to "icehockey", "referer" to credentials.referer, "divisionId" to divisionId
        ), refresh) { HockeyDataParser.schedule(it, divisionId) }

    suspend fun prepareGame(
        credentials: HockeyCredentials,
        game: HockeyScheduleGame,
        refresh: Boolean = false
    ): HockeyDiscoveryResult<HockeyPreparedGame> {
        val report = load(credentials, "GetGameReport", mapOf(
            "referer" to credentials.referer, "divisionId" to game.divisionId, "gameId" to game.id
        ), refresh) {
            HockeyDataParser.validateGameReport(it, game.id)
            it
        }

        suspend fun team(teamId: String) = load(credentials, "GetTeamDetails", mapOf(
            "referer" to credentials.referer, "divisionId" to game.divisionId, "teamId" to teamId, "lang" to "en"
        ), refresh) {
            HockeyDataParser.validateTeamDetails(it, teamId)
            it
        }
        val home = team(game.homeTeamId)
        val away = team(game.awayTeamId)
        val images = media?.prepare(credentials, game, home.value, away.value, refresh)
        return HockeyDiscoveryResult(
            HockeyPreparedGame(game, report.value, home.value, away.value, images?.value.orEmpty(),
                media?.cacheKey(credentials, game)),
            cached = report.cached || home.cached || away.cached,
            warning = listOfNotNull(report.warning, home.warning, away.warning, images?.warning).joinToString(" ").ifBlank { null }
        )
    }

    suspend fun refreshEvents(credentials: HockeyCredentials, game: HockeyScheduleGame): HockeyDiscoveryResult<JSONObject> =
        load(credentials, "GetGameReport", mapOf(
            "referer" to credentials.referer, "divisionId" to game.divisionId, "gameId" to game.id
        ), true) {
            HockeyDataParser.validateGameReport(it, game.id)
            it
        }

    suspend fun refreshGame(
        credentials: HockeyCredentials,
        prepared: HockeyPreparedGame
    ): HockeyDiscoveryResult<HockeyGameRefresh> {
        val report = refreshEvents(credentials, prepared.game)
        if (report.cached || media == null) {
            return HockeyDiscoveryResult(
                HockeyGameRefresh(report.value, prepared.media),
                report.cached,
                report.warning
            )
        }
        val portraits = mutableMapOf<String, String>()
        val warnings = mutableListOf<String>()
        val uncachedIds = (
            publishedPlayerIds(report.value, HockeySide.HOME, prepared.homeTeam) +
                publishedPlayerIds(report.value, HockeySide.AWAY, prepared.awayTeam)
        ).distinct().filter { "PLAYER:$it" !in prepared.media }
        uncachedIds.forEach { playerId ->
            try {
                lineupPortrait(client.playerDetails(credentials, prepared.game.divisionId, playerId), playerId)
                    ?.let { portraits["PLAYER:$playerId"] = it }
                    ?: warnings.add("The published portrait for player $playerId was unavailable.")
            } catch (_: IOException) {
                warnings.add("The published portrait for player $playerId could not be loaded.")
            }
        }
        val images = media.preparePlayerPortraits(
            credentials, prepared.game, prepared.media, portraits, refresh = false
        )
        return HockeyDiscoveryResult(
            HockeyGameRefresh(report.value, images.value),
            cached = false,
            warning = (warnings + listOfNotNull(report.warning, images.warning))
                .joinToString(" ").ifBlank { null }
        )
    }

    private fun publishedPlayerIds(report: JSONObject, side: HockeySide, team: JSONObject): List<String> {
        val data = report.optJSONObject("data") ?: return emptyList()
        val gameStatus = data.optJSONObject("gameData")?.optInt("gameStatus", 0) ?: 0
        if (gameStatus <= 0) return emptyList()
        val knownIds = team.optJSONObject("data")?.optJSONArray("teamRoster")?.let { roster ->
            (0 until roster.length()).mapNotNull { index ->
                roster.optJSONObject(index)?.optString("id")?.takeIf { it.isNotBlank() && it != "null" }
            }.toSet()
        }.orEmpty()
        val prefix = if (side == HockeySide.HOME) "home" else "away"
        return listOf("${prefix}FieldPlayers", "${prefix}GoalKeepers").flatMap { field ->
            val rows = data.optJSONArray(field) ?: return@flatMap emptyList()
            (0 until rows.length()).mapNotNull { index ->
                rows.optJSONObject(index)?.optString("id")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?.takeUnless { it in knownIds }
            }
        }.distinct()
    }

    private fun lineupPortrait(response: JSONObject, playerId: String): String? {
        fun find(value: JSONObject): String? {
            if (value.optString("id") == playerId) {
                return value.optJSONObject("images")?.optString("playerSmallPortrait")
                    ?.takeIf { it.isNotBlank() && it != "null" }
            }
            value.keys().forEach { key ->
                val child = value.opt(key)
                val portrait = when (child) {
                    is JSONObject -> find(child)
                    is JSONArray -> (0 until child.length()).firstNotNullOfOrNull { index ->
                        child.optJSONObject(index)?.let(::find)
                    }
                    null -> null
                    else -> null
                }
                if (portrait != null) return portrait
            }
            return null
        }
        return find(response)
    }

    private suspend fun <T> load(
        credentials: HockeyCredentials,
        endpoint: String,
        parameters: Map<String, String>,
        refresh: Boolean,
        parse: (JSONObject) -> T
    ): HockeyDiscoveryResult<T> = mutex.withLock {
        val key = cacheKey(credentials, endpoint, parameters)
        var invalidCache = false
        val cached = try {
            cache.read(key)?.let {
                val json = JSONObject(it)
                if (json.optInt("statusId", -1) != 1) {
                    throw HockeyDataException("Cached HockeyData returned an unsuccessful status")
                }
                HockeyDiscoveryResult(parse(json), cached = true)
            }
        } catch (_: IOException) {
            invalidCache = true
            null
        } catch (_: JSONException) {
            invalidCache = true
            null
        }
        if (cached != null && !refresh) return@withLock cached
        val response = try {
            val response = client.request(endpoint, credentials, parameters)
            val value = parse(response)
            response to value
        } catch (e: IOException) {
            if (cached != null) {
                return@withLock cached.copy(warning = "Refresh failed; showing cached data. ${e.message}")
            }
            if (invalidCache) throw HockeyDataException("HockeyData cache is invalid or unreadable, and refresh failed.")
            throw e
        }
        cache.write(key, response.first.toString())
        HockeyDiscoveryResult(response.second, cached = false,
            warning = if (invalidCache) "Invalid or unreadable HockeyData cache was replaced with fresh data." else null)
    }

    private fun cacheKey(
        credentials: HockeyCredentials,
        endpoint: String,
        parameters: Map<String, String>
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        listOf(credentials.apiKey, credentials.referer, endpoint).forEach {
            digest.update(it.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        parameters.toSortedMap().forEach { (key, value) ->
            digest.update(key.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(value.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
