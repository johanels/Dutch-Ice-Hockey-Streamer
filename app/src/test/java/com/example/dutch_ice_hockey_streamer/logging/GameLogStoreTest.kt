package com.example.dutch_ice_hockey_streamer.logging

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

class GameLogStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val instant = Instant.parse("2026-11-29T12:00:00Z")
    private fun store(root: File) = GameLogStore(root, { instant }, { ZoneId.of("Europe/Amsterdam") })
        .also { it.open() }

    @Test fun everyEntryHasRealClockOffsetUptimeAndStreamElapsed() {
        val logs = store(temporary.newFolder())
        logs.beginGame("session", "Home vs Away", 123)
        logs.write("INFO", "Hockey", "Score adjusted; period=2 clock=12:34 score=2-1", 456, 3_723_000)
        val text = logs.file(logs.list().single().name).readText()
        assertTrue(text.lines().filter { it.isNotEmpty() }.all { it.startsWith("2026-11-29T13:00:00+01:00") })
        assertTrue(text.contains("uptimeMs=456 stream=01:02:03"))
        assertTrue(text.contains("period=2 clock=12:34 score=2-1"))
    }

    @Test fun streamEventsExtractOnlyMeaningfulHockeyTimingsInOrder() {
        val logs = store(temporary.newFolder())
        logs.beginGame("session", "Home vs Away", 1)
        logs.write("INFO", "Hockey", "Production preview active=true", 2, 1_000)
        logs.write("INFO", "GameEvent", "Goal scored; score=1-0", 3, 65_000)
        logs.write("DEBUG", "GameEvent", "Frame diagnostic", 4, 66_000)
        logs.write("INFO", "Hockey", "Camera switched; device status changed", 5, 122_000)
        logs.write("INFO", "GameEvent", "Penalty added", 6, 123_000)
        logs.write("INFO", "Setup", "Not a hockey event", 6, 124_000)
        assertEquals(listOf(
            "00:01:05 Goal scored; score=1-0",
            "00:02:03 Penalty added"
        ), logs.streamEvents(requireNotNull(logs.activeFile()).name))
    }

    @Test fun eventsUseTheSelectedCompletedGameRatherThanTheActiveGame() {
        val logs = store(temporary.newFolder())
        logs.beginGame("first", "First", 1)
        val first = requireNotNull(logs.activeFile()).name
        logs.write("INFO", "GameEvent", "First goal", 2, 1_000)
        logs.endGame(3)
        assertEquals(listOf("00:00:01 First goal"), logs.streamEvents(first))
        logs.beginGame("second", "Second", 4)
        logs.write("INFO", "GameEvent", "Second goal", 5, 2_000)
        assertEquals(listOf("00:00:01 First goal"), logs.streamEvents(first))
    }

    @Test fun queuedWritesUseCapturedClockAndZoneNotWorkerClock() {
        val logs = store(temporary.newFolder())
        logs.write("INFO", "Action", "Captured earlier", 100, instant = instant.minusSeconds(5),
            eventZone = ZoneId.of("UTC"))
        assertTrue(logs.file("application.log").readText().startsWith("2026-11-29T11:59:55Z"))
    }

    @Test fun restartResumesSameGameAndWritesAfterEndGoToApplicationLog() {
        val root = temporary.newFolder()
        val logs = store(root)
        logs.beginGame("session", "Home vs Away", 1)
        val name = logs.list().single().name
        val reopened = store(root)
        reopened.write("ERROR", "Crash", "Previous game diagnostic", 2)
        reopened.beginGame("session", "Home vs Away", 3)
        assertEquals(name, reopened.list().single().name)
        reopened.endGame(4)
        reopened.write("INFO", "Navigation", "Outside game", 5)
        val text = reopened.file(name).readText()
        assertTrue(text.contains("Previous game diagnostic"))
        assertTrue(text.contains("GAME RESUMED"))
        assertTrue(text.contains("GAME END"))
        assertFalse(text.contains("Outside game"))
        assertTrue(reopened.file("application.log").readText().contains("Outside game"))
        assertFalse(File(root, "active-game").exists())
    }

    @Test fun onlyLastTenGamesSurviveEvenWhenClockMovesBackwards() {
        val root = temporary.newFolder()
        var time = instant
        val logs = GameLogStore(root, { time }).also { it.open() }
        val names = mutableListOf<String>()
        repeat(15) { index ->
            time = time.minusSeconds(3600)
            logs.beginGame("session-$index", "Game $index", index.toLong())
            names += logs.list().first().name
            assertTrue(logs.list().size <= 10)
            if (index < 14) logs.endGame(index.toLong())
        }
        assertEquals(names.takeLast(10).reversed(), logs.list().map { it.name })
        val reopened = store(root)
        reopened.beginGame("session-14", "Game 14", 50)
        assertEquals(10, reopened.list().size)
        assertEquals(names.last(), reopened.list().first().name)
    }

    @Test fun sameScheduledGameWithNewSessionGetsNewLog() {
        val logs = store(temporary.newFolder())
        logs.beginGame("first", "game=123", 0)
        logs.endGame(1)
        logs.beginGame("second", "game=123", 2)
        assertEquals(2, logs.list().size)
    }

    @Test fun applicationLogsRotateIndependentlyWithoutPruningGameLog() {
        val root = temporary.newFolder()
        val logs = store(root)
        logs.beginGame("game", "Game", 0)
        logs.endGame(1)
        File(root, "application.log").writeBytes(ByteArray(2 * 1024 * 1024))
        logs.write("INFO", "App", "After rotation", 2)
        assertEquals(3, logs.list().size)
        assertTrue(logs.file("application.log").readText().contains("After rotation"))
        assertEquals(2 * 1024 * 1024L, logs.file("application-previous.log").length())
    }

    @Test fun failedPrunePreventsEleventhGame() {
        val root = temporary.newFolder()
        val logs = store(root)
        repeat(10) {
            logs.beginGame("session-$it", "Game", it.toLong())
            logs.endGame(it.toLong())
        }
        val blocked = object : File(root.path) {
            override fun listFiles(): Array<File> = checkNotNull(super.listFiles()).map { file ->
                object : File(file.path) {
                    override fun delete() = false
                }
            }.toTypedArray()
        }
        val unableToPrune = store(blocked)
        assertThrows(IOException::class.java) { unableToPrune.beginGame("eleventh", "Game", 11) }
        assertEquals(10, logs.list().size)
    }

    @Test fun missingStorageAndInvalidMarkersAreExplicitFailures() {
        val root = temporary.newFolder()
        val notDirectory = File(root, "file").also { it.writeText("occupied") }
        assertThrows(IOException::class.java) { store(notDirectory) }
        File(root, "active-game").writeText("../outside.log")
        assertThrows(IOException::class.java) { store(root) }
    }

    @Test fun failedEndLogDoesNotKeepRoutingNewActionsToEndedGame() {
        val root = temporary.newFolder()
        val logs = store(root)
        logs.beginGame("session", "Game", 0)
        val name = logs.list().single().name
        assertTrue(File(root, name).delete())
        assertTrue(File(root, name).mkdir())
        assertThrows(IOException::class.java) { logs.endGame(1) }
        logs.write("INFO", "App", "After failed end", 2)
        assertTrue(logs.file("application.log").readText().contains("After failed end"))
    }

    @Test fun exportLookupRejectsTraversalAndDeletedLogs() {
        val logs = store(temporary.newFolder())
        assertThrows(IOException::class.java) { logs.file("../private") }
        assertThrows(IOException::class.java) { logs.file("missing.log") }
    }

    @Test fun credentialsUrlsAndEmbeddedNewlinesAreRedacted() {
        val safe = redactLogText(
            "https://host/path?apikey=private rtmps://host/live/stream-secret " +
                "apiKey=secret streamKey=secret token=secret password=secret referer=secret\nforged line"
        )
        assertFalse(safe.contains("private"))
        assertFalse(safe.contains("stream-secret"))
        assertFalse(safe.contains("secret"))
        assertFalse(safe.contains("\n"))
        assertTrue(safe.contains("\\nforged line"))
    }

    @Test fun quotedCredentialsAndAuthorizationHeadersAreRedacted() {
        val safe = redactLogText("""{"apiKey":"private secret","streamKey": "key", "token":"value"} Authorization: Bearer abc123""")
        listOf("private", "secret", "\"key\"", "\"value\"", "abc123").forEach {
            assertFalse(safe.contains(it))
        }
    }
}
