package com.example.dutch_ice_hockey_streamer.hockey

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

class HockeySessionStore(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "hockey_production.json"))

    suspend fun save(prepared: HockeyPreparedGame?, graphic: HockeyGraphic?, sessionId: String? = null) = withContext(Dispatchers.IO) {
        if (prepared == null) {
            file.delete()
            return@withContext
        }
        require(sessionId == null || sessionId.isNotBlank()) { "Invalid hockey session ID" }
        val json = JSONObject().put("version", if (sessionId == null) 1 else 2)
            .put("game", prepared.game.toJson())
            .put("report", prepared.report.toString())
            .put("homeTeam", prepared.homeTeam.toString())
            .put("awayTeam", prepared.awayTeam.toString())
            .put("media", JSONObject(prepared.media))
            .put("graphic", graphic?.name ?: JSONObject.NULL)
        prepared.mediaCacheKey?.let { json.put("mediaCacheKey", it) }
        prepared.competition?.let { json.put("competition", it.toJson()) }
        sessionId?.let { json.put("sessionId", it) }
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_SESSION_BYTES) { "Prepared hockey game exceeds storage limit" }
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    suspend fun load(): HockeyStoredSession? = withContext(Dispatchers.IO) {
        if (!file.baseFile.exists()) return@withContext null
        val bytes = file.openRead().use { it.readNBytes(MAX_SESSION_BYTES + 1) }
        require(bytes.size <= MAX_SESSION_BYTES) { "Stored hockey game exceeds storage limit" }
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        val version = json.getInt("version")
        require(version in 1..2) { "Unsupported hockey session version" }
        val sessionId = if (version == 2) json.getString("sessionId").also {
            require(it.isNotBlank() && it != "null") { "Missing hockey session ID" }
        } else null
        val graphic = if (json.isNull("graphic")) null else HockeyGraphic.valueOf(json.getString("graphic"))
        HockeyStoredSession(
            HockeyPreparedGame(
                json.getJSONObject("game").toScheduleGame(),
                JSONObject(json.getString("report")),
                JSONObject(json.getString("homeTeam")),
                JSONObject(json.getString("awayTeam")),
                json.optJSONObject("media")?.let { media ->
                    media.keys().asSequence().associateWith { media.getString(it) }
                }.orEmpty(),
                if (json.has("mediaCacheKey")) json.getString("mediaCacheKey").also {
                    require(it.matches(Regex("[a-f0-9]{64}"))) { "Invalid hockey media cache key" }
                } else null,
                competition = json.optJSONObject("competition")?.let(::hockeyPreferenceFromJson)
            ),
            graphic,
            sessionId
        )
    }

    private fun HockeyScheduleGame.toJson() = JSONObject()
        .put("id", id).put("divisionId", divisionId)
        .put("homeTeamId", homeTeamId).put("awayTeamId", awayTeamId)
        .put("homeName", homeName).put("awayName", awayName)
        .put("homeLogoUrl", homeLogoUrl ?: JSONObject.NULL)
        .put("awayLogoUrl", awayLogoUrl ?: JSONObject.NULL)
        .put("venue", venue ?: JSONObject.NULL)
        .put("startUtcMillis", startUtcMillis ?: JSONObject.NULL)
        .put("dateToBeDetermined", dateToBeDetermined)
        .put("timeToBeDetermined", timeToBeDetermined)

    private fun JSONObject.toScheduleGame() = HockeyScheduleGame(
        getString("id"), getString("divisionId"), getString("homeTeamId"), getString("awayTeamId"),
        getString("homeName"), getString("awayName"),
        if (isNull("homeLogoUrl")) null else getString("homeLogoUrl"),
        if (isNull("awayLogoUrl")) null else getString("awayLogoUrl"),
        if (isNull("venue")) null else getString("venue"),
        if (isNull("startUtcMillis")) null else getLong("startUtcMillis"),
        getBoolean("dateToBeDetermined"), getBoolean("timeToBeDetermined")
    )

    private companion object {
        const val MAX_SESSION_BYTES = 16 * 1024 * 1024
    }
}

data class HockeyStoredSession(val prepared: HockeyPreparedGame, val graphic: HockeyGraphic?, val sessionId: String? = null)

internal data class HockeyRestoredGame(val session: HockeyStoredSession, val game: HockeyGame)

internal suspend fun restoreHockeyGame(
    sessionStore: HockeySessionStore,
    gameStore: HockeyGameStore
): HockeyRestoredGame? {
    val session = sessionStore.load()
    val game = gameStore.load()
    if (session == null && game == null) return null
    checkNotNull(session) { "Saved hockey game has no prepared session" }
    checkNotNull(game) { "Saved hockey session has no match state" }
    check(session.prepared.game.id == game.gameId) { "Saved hockey session and match state do not match" }
    check(session.sessionId == game.sessionId) { "Saved hockey session and match state have different session IDs" }
    HockeyDataParser.validateGameReport(session.prepared.report, game.gameId)
    HockeyDataParser.validateTeamDetails(session.prepared.homeTeam, session.prepared.game.homeTeamId)
    HockeyDataParser.validateTeamDetails(session.prepared.awayTeam, session.prepared.game.awayTeamId)
    return HockeyRestoredGame(session, game)
}

enum class HockeyGraphic(val title: String) {
    START("Start"),
    STANDBY("Standby"),
    END("End"),
    SCOREBOARD("Scoreboard"),
    TEAMS("Teams"),
    LINEUPS("Lineups"),
    EVENTS("Events")
}
