package com.example.dutch_ice_hockey_streamer

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class StreamMatch(val homeTeam: String, val awayTeam: String) {
    init {
        require(homeTeam.isNotBlank())
        require(awayTeam.isNotBlank())
    }
}

data class StreamStorageSession(
    val match: StreamMatch,
    val startedAt: LocalDateTime,
    val gameLogName: String? = null
) {
    val matchDirectory: String
        get() = "Streams/${startedAt.format(MATCH_DAY_FORMATTER)} - " +
            "${safeName(match.homeTeam)} vs ${safeName(match.awayTeam)}"

    fun mediaPath(section: String): String =
        "Movies/$matchDirectory/$section"

    fun imagePath(section: String): String =
        "Pictures/$matchDirectory/$section"

    fun documentPath(section: String): String =
        "Documents/$matchDirectory/$section"

    fun recordingName(now: LocalDateTime = LocalDateTime.now()): String =
        "${now.format(RECORDING_FILE_FORMATTER)}.mp4"

    fun logName(): String = "${startedAt.format(RECORDING_FILE_FORMATTER)}.txt"

    fun replayName(now: LocalDateTime = LocalDateTime.now()): String =
        "${now.format(MEDIA_FILE_FORMATTER)}.mp4"

    fun screenshotName(extension: String, now: LocalDateTime = LocalDateTime.now()): String =
        "${now.format(MEDIA_FILE_FORMATTER)}.$extension"

    companion object {
        private val MATCH_DAY_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT)
        private val RECORDING_FILE_FORMATTER = DateTimeFormatter.ofPattern("yyMMddHHmmss", Locale.ROOT)
        private val MEDIA_FILE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT)

        fun create(
            match: StreamMatch?,
            now: LocalDateTime = LocalDateTime.now(),
            gameLogName: String? = null
        ) =
            StreamStorageSession(
                match ?: StreamMatch("Unknown Home Team", "Unknown Away Team"),
                now,
                gameLogName
            )

        private fun safeName(value: String): String {
            val sanitized = buildString(value.length.coerceAtMost(100)) {
                value.trim().take(100).forEach { char ->
                    append(if (char.code < 32 || char in listOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')) '_' else char)
                }
            }.trim(' ', '.')
            return sanitized.ifBlank { "Unknown Team" }
        }
    }
}
