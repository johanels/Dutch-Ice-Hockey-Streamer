package com.example.dutch_ice_hockey_streamer.hockey

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class HockeyCredentials(val apiKey: String, val referer: String) {
    init {
        require(apiKey.isNotBlank())
        require(referer.isNotBlank())
    }

    override fun toString(): String = "HockeyCredentials(redacted)"
}

data class HockeyChoice(val id: String, val name: String)

data class HockeyScheduleGame(
    val id: String,
    val divisionId: String,
    val homeTeamId: String,
    val awayTeamId: String,
    val homeName: String,
    val awayName: String,
    val homeLogoUrl: String?,
    val awayLogoUrl: String?,
    val venue: String?,
    val startUtcMillis: Long?,
    val dateToBeDetermined: Boolean,
    val timeToBeDetermined: Boolean
)

class HockeyDataException(message: String) : IOException(message)

class HockeyDataClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
) {
    suspend fun leagues(credentials: HockeyCredentials): List<HockeyChoice> =
        HockeyDataParser.leagues(request("GetLeagues", credentials, mapOf("sport" to "icehockey")))

    suspend fun seasons(credentials: HockeyCredentials, leagueId: String): List<HockeyChoice> =
        HockeyDataParser.seasons(request("GetSeasons", credentials, mapOf(
            "sport" to "icehockey", "leagueId" to leagueId
        )))

    suspend fun divisions(credentials: HockeyCredentials, leagueId: String, seasonId: String): List<HockeyChoice> =
        HockeyDataParser.divisions(request("GetDivisionInfo", credentials, mapOf(
            "sport" to "icehockey", "leagueId" to leagueId, "id" to seasonId, "seasonId" to seasonId
        )))

    suspend fun schedule(credentials: HockeyCredentials, divisionId: String): List<HockeyScheduleGame> =
        HockeyDataParser.schedule(request("Schedule", credentials, mapOf(
            "sport" to "icehockey", "referer" to credentials.referer, "divisionId" to divisionId
        )), divisionId)

    suspend fun gameReport(credentials: HockeyCredentials, divisionId: String, gameId: String): JSONObject {
        val result = request("GetGameReport", credentials, mapOf(
            "referer" to credentials.referer, "divisionId" to divisionId, "gameId" to gameId
        ))
        HockeyDataParser.validateGameReport(result, gameId)
        return result
    }

    suspend fun teamDetails(credentials: HockeyCredentials, divisionId: String, teamId: String): JSONObject {
        val result = request("GetTeamDetails", credentials, mapOf(
            "referer" to credentials.referer, "divisionId" to divisionId, "teamId" to teamId, "lang" to "en"
        ))
        HockeyDataParser.validateTeamDetails(result, teamId)
        return result
    }

    suspend fun playerDetails(credentials: HockeyCredentials, divisionId: String, playerId: String): JSONObject =
        request("GetPlayerDetails", credentials, mapOf(
            "referer" to credentials.referer, "divisionId" to divisionId,
            "playerId" to playerId, "lang" to "en"
        ))

    internal suspend fun request(
        endpoint: String,
        credentials: HockeyCredentials,
        params: Map<String, String>
    ): JSONObject = withContext(Dispatchers.IO) {
        val url = "https://api.hockeydata.net/data/ebel/".toHttpUrl().newBuilder()
            .addPathSegment(endpoint)
            .addQueryParameter(
                if (endpoint in setOf("GetGameReport", "GetTeamDetails", "GetPlayerDetails")) "apiKey" else "apikey",
                credentials.apiKey
            )
        params.forEach { (name, value) -> url.addQueryParameter(name, value) }
        val request = Request.Builder().url(url.build()).header("Accept", "application/json").build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    throw HockeyDataException("HockeyData credentials were rejected; check the API key and referer.")
                }
                if (!response.isSuccessful) throw HockeyDataException("HockeyData returned HTTP ${response.code}")
                val body = response.body
                if (body.contentLength() > MAX_RESPONSE_BYTES) {
                    throw HockeyDataException("HockeyData response is too large")
                }
                val source = body.source()
                if (source.request(MAX_RESPONSE_BYTES + 1L)) {
                    throw HockeyDataException("HockeyData response is too large")
                }
                val bytes = source.readByteArray()
                val json = JSONObject(bytes.toString(Charsets.UTF_8))
                if (json.optInt("statusId", -1) != 1) throw HockeyDataException("HockeyData returned an unsuccessful status")
                json
            }
        } catch (e: HockeyDataException) {
            throw e
        } catch (e: JSONException) {
            throw HockeyDataException("HockeyData returned invalid JSON")
        } catch (e: IOException) {
            // Some network exceptions include the full request URL, including its API key.
            throw HockeyDataException("HockeyData request failed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    }
}

object HockeyDataParser {
    fun validateGameReport(response: JSONObject, gameId: String) {
        val data = response.optJSONObject("data") ?: throw HockeyDataException("Missing game report data")
        val game = data.optJSONObject("gameData") ?: throw HockeyDataException("Missing game report gameData")
        if (game.optionalString("id") != gameId) throw HockeyDataException("Game report does not match selection")
    }

    fun validateTeamDetails(response: JSONObject, teamId: String? = null) {
        val data = response.optJSONObject("data") ?: throw HockeyDataException("Missing team data")
        val team = data.optJSONObject("teamData")
        if (team == null || data.optJSONArray("teamRoster") == null) {
            throw HockeyDataException("Missing team details or roster")
        }
        val returnedId = team.optionalString("id")
        if (teamId != null && returnedId != teamId) {
            throw HockeyDataException("Team details do not match selection")
        }
    }

    fun leagues(response: JSONObject): List<HockeyChoice> =
        choices(dataArray(response), "leagueId", "leagueName")

    fun seasons(response: JSONObject): List<HockeyChoice> =
        choices(dataArray(response), "seasonId", "seasonName")

    fun divisions(response: JSONObject): List<HockeyChoice> {
        val data = response.optJSONObject("data") ?: throw HockeyDataException("Missing division data")
        return choices(data.optJSONArray("divisions") ?: throw HockeyDataException("Missing divisions"),
            "id", "divisionName")
    }

    fun schedule(response: JSONObject, selectedDivisionId: String): List<HockeyScheduleGame> {
        val data = response.optJSONObject("data") ?: throw HockeyDataException("Missing schedule data")
        val rows = data.optJSONArray("rows") ?: throw HockeyDataException("Missing schedule rows")
        return (0 until rows.length()).map { i ->
            val row = rows.optJSONObject(i) ?: throw HockeyDataException("Invalid schedule row")
            val divisionId = row.requiredString("divisionId")
            if (divisionId != selectedDivisionId) throw HockeyDataException("Schedule division does not match selection")
            HockeyScheduleGame(
                id = row.requiredString("id"),
                divisionId = divisionId,
                homeTeamId = row.requiredString("homeTeamId"),
                awayTeamId = row.requiredString("awayTeamId"),
                homeName = row.requiredString("homeTeamLongName"),
                awayName = row.requiredString("awayTeamLongName"),
                homeLogoUrl = row.optionalString("homeTeamLogoUrl"),
                awayLogoUrl = row.optionalString("awayTeamLogoUrl"),
                venue = row.optJSONObject("location")?.optionalString("longname"),
                startUtcMillis = if (row.has("gameUtcTimestamp") && !row.isNull("gameUtcTimestamp"))
                    row.optLong("gameUtcTimestamp").takeIf { it > 0 } else null,
                dateToBeDetermined = row.optBoolean("dateIsToBeDetermined"),
                timeToBeDetermined = row.optBoolean("timeIsToBeDetermined")
            )
        }
    }

    private fun dataArray(response: JSONObject): JSONArray =
        response.optJSONArray("data") ?: throw HockeyDataException("Missing list data")

    private fun choices(array: JSONArray, idKey: String, nameKey: String): List<HockeyChoice> =
        (0 until array.length()).map { i ->
            val row = array.optJSONObject(i) ?: throw HockeyDataException("Invalid list item")
            HockeyChoice(row.requiredString(idKey), row.requiredString(nameKey))
        }.distinctBy { it.id }

    private fun JSONObject.requiredString(key: String): String =
        optionalString(key) ?: throw HockeyDataException("Missing $key")

    private fun JSONObject.optionalString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }
}

fun List<HockeyScheduleGame>.upcomingFirst(nowUtcMillis: Long): List<HockeyScheduleGame> =
    sortedWith(compareBy<HockeyScheduleGame> {
        when {
            it.dateToBeDetermined || it.timeToBeDetermined || it.startUtcMillis == null -> 2
            it.startUtcMillis >= nowUtcMillis -> 0
            else -> 1
        }
    }.thenBy {
        when {
            it.dateToBeDetermined || it.timeToBeDetermined -> Long.MAX_VALUE
            it.startUtcMillis == null -> Long.MAX_VALUE
            it.startUtcMillis >= nowUtcMillis -> it.startUtcMillis
            else -> -it.startUtcMillis
        }
    })
