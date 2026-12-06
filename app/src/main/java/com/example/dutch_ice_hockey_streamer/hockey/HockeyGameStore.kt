package com.example.dutch_ice_hockey_streamer.hockey

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Stores one active game; monotonic running timestamps are never persisted. */
class HockeyGameStore(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "hockey_active_game.json"))
    private val lock = Any()

    suspend fun save(game: HockeyGame, nowMillis: Long) = withContext(Dispatchers.IO) {
        val snapshot = game.pause(nowMillis)
        val json = JSONObject().apply {
            put("version", if (snapshot.sessionId == null) 1 else 2)
            snapshot.sessionId?.let { put("sessionId", it) }
            put("gameId", snapshot.gameId)
            put("period", snapshot.period)
            put("remainingMillis", snapshot.remainingMillis)
            put("elapsedMillis", snapshot.elapsedMillis)
            put("homeScore", snapshot.homeScore)
            put("awayScore", snapshot.awayScore)
            put("penalties", JSONArray().apply {
                snapshot.penalties.forEach { penalty ->
                    put(JSONObject().apply {
                        put("id", penalty.id)
                        put("side", penalty.side.name)
                        put("durationMillis", penalty.durationMillis)
                        put("startedAtMillis", penalty.startedAtMillis)
                        put("playerId", penalty.playerId ?: JSONObject.NULL)
                        put("jerseyNumber", penalty.jerseyNumber ?: JSONObject.NULL)
                        put("removed", penalty.removed)
                    })
                }
            })
        }
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_GAME_STATE_BYTES) throw IOException("Hockey game state exceeds storage limit")
        synchronized(lock) {
            val output = file.startWrite()
            try {
                output.write(bytes)
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
        }
    }

    suspend fun load(): HockeyGame? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (!file.baseFile.exists()) return@synchronized null
            val bytes = file.openRead().use { it.readNBytes(MAX_GAME_STATE_BYTES + 1) }
            require(bytes.size <= MAX_GAME_STATE_BYTES) { "Stored hockey game state exceeds storage limit" }
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            val version = json.getInt("version")
            require(version in 1..2) { "Unsupported hockey game version" }
            val penalties = json.getJSONArray("penalties")
            HockeyGame(
                gameId = json.getString("gameId"),
                period = json.getInt("period"),
                remainingMillis = json.getLong("remainingMillis"),
                elapsedMillis = json.getLong("elapsedMillis"),
                homeScore = json.getInt("homeScore"),
                awayScore = json.getInt("awayScore"),
                sessionId = if (version == 2) json.getString("sessionId").also {
                    require(it.isNotBlank() && it != "null") { "Missing hockey session ID" }
                } else null,
                penalties = (0 until penalties.length()).map { i ->
                    val penalty = penalties.getJSONObject(i)
                    HockeyPenalty(
                        id = penalty.getString("id"),
                        side = HockeySide.valueOf(penalty.getString("side")),
                        durationMillis = penalty.getLong("durationMillis"),
                        startedAtMillis = penalty.getLong("startedAtMillis"),
                        playerId = if (penalty.isNull("playerId")) null else penalty.getString("playerId"),
                        removed = penalty.getBoolean("removed"),
                        jerseyNumber = if (penalty.isNull("jerseyNumber")) null else penalty.getString("jerseyNumber")
                    )
                }
            )
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(lock) {
            file.delete()
        }
    }

    private companion object {
        const val MAX_GAME_STATE_BYTES = 4 * 1024 * 1024
    }
}
