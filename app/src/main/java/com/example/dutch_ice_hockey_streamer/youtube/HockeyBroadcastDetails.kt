package com.example.dutch_ice_hockey_streamer.youtube

import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class HockeyBroadcastDetails(val gameId: String, val title: String, val description: String)

internal fun String.youtubeText(limit: Int): String {
    val clean = replace("<", "").replace(">", "")
    if (clean.length <= limit) return clean
    return clean.substring(0, if (clean[limit - 1].isHighSurrogate()) limit - 1 else limit)
}

fun HockeyDiscoveryState.broadcastDetails(zone: ZoneId = ZoneId.systemDefault()): HockeyBroadcastDetails? {
    val game = prepared?.game ?: return null
    val competition = prepared.competition?.takeIf { it.division.id == game.divisionId }
    val description = buildList {
        add("${game.homeName} vs ${game.awayName}")
        add("")
        add("Home team: ${game.homeName}")
        add("Away team: ${game.awayName}")
        competition?.league?.name?.takeIf { it.isNotBlank() }?.let { add("League: $it") }
        competition?.season?.name?.takeIf { it.isNotBlank() }?.let { add("Season: $it") }
        competition?.division?.name?.takeIf { it.isNotBlank() }?.let { add("Division: $it") }
        if (game.dateToBeDetermined) {
            add("Scheduled: date to be confirmed")
        } else {
            game.startUtcMillis?.let { timestamp ->
                val date = Instant.ofEpochMilli(timestamp).atZone(zone)
                add(if (game.timeToBeDetermined) "Scheduled: ${date.toLocalDate()} (time to be confirmed)"
                    else "Scheduled: ${date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z XXX"))}")
            }
        }
        game.venue?.takeIf { it.isNotBlank() }?.let { add("Venue: $it") }
        branding.broadcasterName.takeIf { it.isNotBlank() }?.let { add("Broadcaster: $it") }
    }.joinToString("\n").youtubeText(5000)
    val title = "🏒${"${game.homeName} vs ${game.awayName}".youtubeText(96)}🏒"
    return HockeyBroadcastDetails(game.id, title, description)
}
