package com.example.dutch_ice_hockey_streamer.hockey

import org.json.JSONArray
import org.json.JSONObject

fun HockeyDiscoveryState.overlayPayload(includeBrandLogo: Boolean = false): JSONObject {
    val prepared = prepared ?: return JSONObject()
    val game = activeGame ?: return JSONObject()
    val graphic = graphic ?: return JSONObject()
    val elapsed = game.elapsedMillis
    val payload = JSONObject()
        .put("gameId", prepared.game.id)
        .put("graphic", graphic.name)
        .put("homeName", prepared.game.homeName)
        .put("awayName", prepared.game.awayName)
        .put("homeScore", game.homeScore)
        .put("awayScore", game.awayScore)
        .put("period", game.period)
        .put("clock", formatGameClock(game.remainingMillis))
        .put("message", graphicMessage(prepared, graphic, branding))
        .put("broadcasterName", branding.broadcasterName)
        .put("scoreboardText", branding.scoreboardText)
    if (includeBrandLogo) {
        payload.put("broadcasterLogoDataUrl", branding.broadcasterLogoDataUrl)
    }
    val penalties = JSONArray()
    game.penalties.filter { it.isActive(elapsed) }.forEach { penalty ->
        val remainingSeconds = (penalty.remainingMillis(elapsed) + 999) / 1000
        penalties.put(JSONObject()
            .put("side", penalty.side.name)
            .put("jerseyNumber", penalty.jerseyNumber ?: penaltyJerseyNumber(
                penalty.playerId,
                penaltyRoster(if (penalty.side == HockeySide.HOME) prepared.homeTeam else prepared.awayTeam)
            ))
            .put("minutes", remainingSeconds / 60)
            .put("seconds", remainingSeconds % 60)
            .put("remaining", true))
    }
    payload.put("penalties", penalties)
    payload.put("items", when (graphic) {
        HockeyGraphic.TEAMS -> teams(prepared)
        HockeyGraphic.LINEUPS -> lineups(prepared)
        HockeyGraphic.EVENTS -> events(prepared)
        else -> JSONArray()
    })
    return payload
}

fun formatGameClock(millis: Long): String {
    val seconds = (millis.coerceAtLeast(0) + 999) / 1_000
    return "%02d:%02d".format(seconds / 60, seconds % 60)
}

private fun lineups(prepared: HockeyPreparedGame): JSONArray {
    val data = prepared.report.optJSONObject("data") ?: return JSONArray()
    val gameData = data.optJSONObject("gameData") ?: return JSONArray()
    if (gameData.optInt("gameStatus", 0) <= 0) return JSONArray()
    val items = JSONArray()
    appendPublishedRoster(
        items,
        data.optJSONArray("homeFieldPlayers"),
        data.optJSONArray("homeGoalKeepers"),
        prepared.homeTeam,
        HockeySide.HOME
    )
    appendPublishedRoster(
        items,
        data.optJSONArray("awayFieldPlayers"),
        data.optJSONArray("awayGoalKeepers"),
        prepared.awayTeam,
        HockeySide.AWAY
    )
    return items
}

private fun teams(prepared: HockeyPreparedGame): JSONArray {
    val items = JSONArray()
    appendTeamRoster(items, prepared.homeTeam, HockeySide.HOME)
    appendTeamRoster(items, prepared.awayTeam, HockeySide.AWAY)
    return items
}

private fun appendTeamRoster(items: JSONArray, team: JSONObject, side: HockeySide) {
    val roster = team.optJSONObject("data")?.optJSONArray("teamRoster") ?: return
    for (index in 0 until roster.length()) {
        appendLineupPlayer(items, roster.optJSONObject(index) ?: continue, side, index)
    }
}

private fun appendPublishedRoster(
    items: JSONArray,
    fieldPlayers: JSONArray?,
    goalkeepers: JSONArray?,
    team: JSONObject,
    side: HockeySide
) {
    listOfNotNull(fieldPlayers, goalkeepers).forEach { roster ->
        for (index in 0 until roster.length()) {
            val player = roster.optJSONObject(index) ?: continue
            val rosterIndex = teamRosterIndex(team, player.optionalText("id"))
            appendLineupPlayer(items, player, side, rosterIndex)
        }
    }
}

private fun teamRosterIndex(team: JSONObject, playerId: String?): Int? {
    if (playerId == null) return null
    val roster = team.optJSONObject("data")?.optJSONArray("teamRoster") ?: return null
    return (0 until roster.length()).firstOrNull { index ->
        roster.optJSONObject(index)?.optionalText("id") == playerId
    }
}

private fun appendLineupPlayer(
    items: JSONArray,
    player: JSONObject,
    side: HockeySide,
    rosterIndex: Int?
) {
    val first = player.optString("playerFirstname").takeUnless { it == "null" }.orEmpty()
    val middle = player.optString("playerMiddlename").takeUnless { it == "null" }.orEmpty()
    val last = player.optString("playerLastname").takeUnless { it == "null" }.orEmpty()
    val name = listOf(first, middle, last).filter { it.isNotBlank() }.joinToString(" ")
    items.put(JSONObject()
        .put("side", side.name)
        .put("imageKey", rosterIndex?.let { "${side.name}:$it" }
            ?: player.optionalText("id")?.let { "PLAYER:$it" }
            ?: "")
        .put("name", name.ifBlank { "Player" })
        .put("number", player.optString("playerJerseyNr", ""))
        .put("position", player.optString("position", "")))
}

private fun events(prepared: HockeyPreparedGame): JSONArray {
    val data = prepared.report.optJSONObject("data") ?: return JSONArray()
    val game = prepared.game
    val merged = mutableListOf<JSONObject>()
    val seen = mutableSetOf<String>()
    fun addEvent(event: JSONObject, syntheticId: String? = null) {
        val goalieId = event.optionalText("id")?.takeIf {
            it.matches(Regex("^(home|away)_goalie_change_[0-9]+_.+$"))
        }
        val key = event.optionalText("guid")?.let { "guid:$it" }
            ?: (syntheticId ?: goalieId)?.let { "goalie:$it" }
        if (key == null || seen.add(key)) merged.add(event)
    }

    val source = data.optJSONArray("events")
    if (source != null) {
        for (index in 0 until source.length()) {
            source.optJSONObject(index)?.let { event ->
                addEvent(event)
            }
        }
    }

    listOf(
        "homeGoals" to "homeGoal",
        "awayGoals" to "awayGoal",
        "homePenalties" to "homePenalty",
        "awayPenalties" to "awayPenalty",
        "homeGoalKeeperChanges" to "homeGoalieChange",
        "awayGoalKeeperChanges" to "awayGoalieChange"
    ).forEach { (field, eventName) ->
        val rows = data.optJSONArray(field) ?: return@forEach
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val normalized = JSONObject(row.toString()).put("event", eventName)
            val syntheticId = if (eventName.endsWith("GoalieChange")) {
                val side = if (eventName.startsWith("home")) "home" else "away"
                "${side}_goalie_change_${index}_${row.optString("gametime")}"
            } else null
            addEvent(normalized, syntheticId)
        }
    }

    val result = JSONArray()
    merged.sortedBy { event ->
        event.optDouble("gameTime", event.optDouble("gametime", 0.0)).takeIf { it.isFinite() } ?: 0.0
    }.forEach { event ->
        val eventName = event.optString("event", event.optString("type", "event"))
        val lowerName = eventName.lowercase()
        val side = if (lowerName.startsWith("away")) "AWAY" else "HOME"
        val mappedType = when {
            lowerName.endsWith("goal") -> "goal"
            lowerName.endsWith("penalty") -> "penalty"
            lowerName.contains("goaliechange") -> "goalie_change"
            lowerName.endsWith("timeout") -> "timeout"
            lowerName == "periodstart" -> "period_start"
            lowerName == "periodend" -> "period_end"
            else -> "event"
        }
        val seconds = event.optDouble("gameTime", event.optDouble("gametime", 0.0))
            .takeIf { it.isFinite() && it >= 0 }?.toInt() ?: 0
        val defaultPeriod = if (seconds == 0) 1 else ((seconds - 1) / 1200 + 1).coerceIn(1, 3)
        val suppliedPeriod = event.optInt("gameTimePeriod", 0)
        val period = suppliedPeriod.takeIf { it > 0 } ?: defaultPeriod
        val playerData = listOf("scoredBy", "offender", "player").firstNotNullOfOrNull { key ->
            event.optJSONObject(key)
        }
        val player = playerData?.let(::playerName)?.takeIf { it.isNotBlank() }
        val playerId = playerData?.optionalText("id")
        val roster = (if (side == "HOME") prepared.homeTeam else prepared.awayTeam)
            .optJSONObject("data")?.optJSONArray("teamRoster")
        val playerIndex = if (playerId != null && roster != null) {
            (0 until roster.length()).firstOrNull { roster.optJSONObject(it)?.optionalText("id") == playerId }
        } else null
        val rosterPlayer = playerIndex?.let { roster?.optJSONObject(it) }
        val cardName = rosterPlayer?.let(::playerName)?.takeIf { it.isNotBlank() } ?: player.orEmpty()
        val cardNumber = rosterPlayer?.optionalText("playerJerseyNr")
            ?: playerData?.optionalText("playerJerseyNr") ?: ""
        val cardPosition = rosterPlayer?.optionalText("position")
            ?: playerData?.optionalText("position") ?: ""
        val team = if (side == "HOME") game.homeName else game.awayName
        val title = when (mappedType) {
            "goal" -> "GOAL · $side"
            "penalty" -> "PENALTY · $side"
            "goalie_change" -> "GOALIE CHANGE · $side"
            else -> eventName.replace('_', ' ').uppercase()
        }
        val detailParts = listOfNotNull(
            player ?: team?.takeIf { it.isNotBlank() && it != "null" },
            event.optionalText("offence", "action", "gameStrength"),
            event.optJSONObject("assistBy")?.let(::playerName)?.takeIf { it.isNotBlank() }?.let { "A: $it" },
            event.optJSONObject("assist2By")?.let(::playerName)?.takeIf { it.isNotBlank() }?.let { "A: $it" },
            event.optLong("penaltyLength", 0L).takeIf { it > 0 }?.let { "${it / 60} min" }
        ).filter { it.isNotBlank() }
        val formattedTime = event.optString("gameTimeFormatted").takeIf { it.isNotBlank() && it != "null" }
            ?: "%02d:%02d".format((seconds % 1200) / 60, seconds % 60)
        result.put(JSONObject()
            .put("type", mappedType)
            .put("side", side)
            .put("imageKey", playerIndex?.let { "$side:$it" } ?: "")
            .put("name", cardName)
            .put("number", cardNumber)
            .put("position", cardPosition)
            .put("period", period)
            .put("time", formattedTime)
            .put("title", title)
            .put("detail", detailParts.joinToString(" · ")))
    }
    return result
}

internal fun hockeyLogEvents(prepared: HockeyPreparedGame): List<String> {
    val items = events(prepared)
    return (0 until items.length()).map { index ->
        val event = items.getJSONObject(index)
        "type=${event.getString("type")} side=${event.getString("side")} " +
            "period=${event.getInt("period")} time=${event.getString("time")} jersey=${event.getString("number")}"
    }
}

internal fun hockeyLogEventChanges(previous: HockeyPreparedGame, next: HockeyPreparedGame): List<String> {
    val before = hockeyLogEvents(previous).groupingBy { it }.eachCount()
    val after = hockeyLogEvents(next).groupingBy { it }.eachCount()
    return buildList {
        after.forEach { (event, count) ->
            repeat((count - (before[event] ?: 0)).coerceAtLeast(0)) {
                add("Backend event first observed (not event wall time): $event")
            }
        }
        before.forEach { (event, count) ->
            repeat((count - (after[event] ?: 0)).coerceAtLeast(0)) {
                add("Backend event removed or corrected: $event")
            }
        }
    }
}

private fun playerName(player: JSONObject): String = listOf(
    "playerFirstname", "playerMiddlename", "playerLastname"
).map { player.optString(it, "").takeUnless { value -> value == "null" }.orEmpty() }
    .filter { it.isNotBlank() }
    .joinToString(" ")

private fun JSONObject.optionalText(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { key ->
        optString(key).takeIf { it.isNotBlank() && it != "null" }
    }

private fun graphicMessage(
    prepared: HockeyPreparedGame,
    graphic: HockeyGraphic,
    branding: HockeyBranding
): String = when (graphic) {
    HockeyGraphic.START -> "${prepared.game.homeName} vs ${prepared.game.awayName}"
    HockeyGraphic.STANDBY -> branding.standbyMessage
    HockeyGraphic.END -> branding.endMessage
    else -> ""
}
