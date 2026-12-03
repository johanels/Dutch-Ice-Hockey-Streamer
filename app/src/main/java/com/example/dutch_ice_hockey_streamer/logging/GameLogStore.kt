package com.example.dutch_ice_hockey_streamer.logging

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

data class LogFileInfo(val name: String, val bytes: Long, val title: String = name, val active: Boolean = false)

/** All operations are serialized by AppLog's file worker. */
internal class GameLogStore(
    private val directory: File,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) {
    private val marker = File(directory, "active-game")
    private var active: File? = null

    fun open() {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create log directory")
        if (marker.exists()) {
            val name = marker.readText()
            if (!isGameLog(name)) throw IOException("Invalid active game log marker")
            active = File(directory, name)
            if (!checkNotNull(active).isFile) throw IOException("Active game log is missing")
        }
        prune(10)
    }

    fun beginGame(sessionId: String, description: String, elapsedMillis: Long) {
        require(sessionId.isNotBlank())
        val suffix = MessageDigest.getInstance("SHA-256")
            .digest(sessionId.toByteArray()).joinToString("") { "%02x".format(it) }
        val existing = gameFiles().singleOrNull { it.name.endsWith("-$suffix.log") }
        val file = existing ?: run {
            val sequence = (gameFiles().maxOfOrNull { it.name.split("-")[1].toLong() } ?: 0) + 1
            prune(9)
            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmssSSS")
                .withZone(ZoneOffset.UTC).format(clock())
            File(directory, "game-${"%012d".format(Locale.ROOT, sequence)}-$stamp-$suffix.log").also {
                append(it, entry("INFO", "Game", "GAME START: $description", elapsedMillis))
            }
        }
        val temporary = File(directory, "active-game.tmp")
        FileOutputStream(temporary).use {
            it.write(file.name.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        Files.move(temporary.toPath(), marker.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        active = file
        if (existing != null) write("INFO", "Game", "GAME RESUMED: $description", elapsedMillis)
    }

    fun endGame(elapsedMillis: Long, reason: String = "GAME END") {
        if (active == null) return
        try {
            write("INFO", "Game", reason, elapsedMillis)
            if (marker.exists() && !marker.delete()) throw IOException("Cannot clear active game log marker")
        } finally {
            active = null
        }
    }

    fun write(level: String, tag: String, message: String, elapsedMillis: Long, streamMillis: Long? = null,
              instant: Instant = clock(), eventZone: ZoneId = zone()) {
        val file = active ?: File(directory, "application.log")
        if (active == null && file.length() >= 2 * 1024 * 1024) {
            Files.move(file.toPath(), File(directory, "application-previous.log").toPath(),
                StandardCopyOption.REPLACE_EXISTING)
        }
        append(file, entry(level, tag, message, elapsedMillis, streamMillis, instant, eventZone))
    }

    fun list(): List<LogFileInfo> = (gameFiles().sortedByDescending { it.name } +
        listOf(File(directory, "application.log"), File(directory, "application-previous.log")).filter { it.isFile })
        .map { file ->
            val title = if (isGameLog(file.name)) {
                file.inputStream().use { it.readNBytes(4096) }.toString(Charsets.UTF_8)
                    .substringBefore('\n').substringAfter("GAME START: ", file.name)
            } else file.name
            LogFileInfo(file.name, file.length(), title, file == active)
        }

    fun file(name: String): File {
        if (name !in list().map { it.name }) throw IOException("Log no longer available")
        return File(directory, name)
    }

    fun streamEvents(): List<String> {
        val file = active ?: return emptyList()
        val pattern = Regex("""stream=(\d{2}:\d{2}:\d{2})\] INFO (Hockey): (.*)""")
        return file.useLines { lines ->
            lines.mapNotNull { line ->
                val match = pattern.find(line) ?: return@mapNotNull null
                val timing = match.groupValues[1]
                val message = match.groupValues[3]
                if (message.startsWith("Prepared backend event") ||
                    message.startsWith("Production preview active=") ||
                    message.startsWith("Events refreshed")) null else "$timing $message"
            }.distinct().toList()
        }
    }

    private fun gameFiles(): List<File> =
        (directory.listFiles() ?: throw IOException("Cannot list log directory"))
            .filter { it.isFile && isGameLog(it.name) }

    private fun prune(limit: Int) {
        val files = gameFiles().sortedBy { it.name }
        val remove = (files.size - limit).coerceAtLeast(0)
        val candidates = files.filter { it != active }
        if (candidates.size < remove) throw IOException("Cannot rotate active game log")
        candidates.take(remove).forEach {
            if (!it.delete()) throw IOException("Cannot rotate game log ${it.name}")
        }
    }

    private fun entry(level: String, tag: String, message: String, elapsedMillis: Long, streamMillis: Long? = null,
                      instant: Instant = clock(), eventZone: ZoneId = zone()): String {
        val timestamp = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atZone(eventZone))
        val stream = streamMillis?.let { " stream=${formatLogElapsed(it)}" }.orEmpty()
        return "$timestamp [uptimeMs=$elapsedMillis$stream] $level ${redactLogText(tag)}: ${redactLogText(message)}\n"
    }

    private fun append(file: File, text: String) {
        FileOutputStream(file, true).use {
            it.write(text.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
    }

    private fun isGameLog(name: String) = name.matches(Regex("game-\\d{12}-\\d{8}-\\d{9}-[a-f0-9]{64}\\.log"))
}

internal fun formatLogElapsed(millis: Long): String {
    val seconds = millis.coerceAtLeast(0) / 1000
    return "%02d:%02d:%02d".format(Locale.ROOT, seconds / 3600, seconds / 60 % 60, seconds % 60)
}

internal fun redactLogText(text: String): String = text
    .replace(Regex("(?i)\\b(?:https?|rtmps?|content|file)://[^\\s<>\"']+"), "[URL redacted]")
    .replace(Regex("(?i)(authorization\\s*[=:]\\s*)(?:Bearer|Basic)\\s+[^\\s,;]+"), "$1[redacted]")
    .replace(Regex("(?i)([\"']?(?:api[_-]?key|stream[_-]?key|token|authorization|password|referer)[\"']?\\s*[=:]\\s*)(?:\"[^\"]*\"|'[^']*'|[^\\s,;}]+)"),
        "$1[redacted]")
    .replace("\r", "\\r").replace("\n", "\\n")
