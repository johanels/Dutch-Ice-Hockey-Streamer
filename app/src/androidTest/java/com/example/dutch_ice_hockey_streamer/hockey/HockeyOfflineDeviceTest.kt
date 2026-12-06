package com.example.dutch_ice_hockey_streamer.hockey

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class HockeyOfflineDeviceTest {
    @Test fun overtimeAndShootoutRestorePausedWithPenalties() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "extra-period-storage-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val store = HockeyGameStore(context)
        try {
            val game = HockeyGame("game").addPenalty("p", HockeySide.HOME, 2, null, 0, "27")
                .selectPeriod(4, 0).start(0)
            store.save(game, 10_000)
            val restored = requireNotNull(store.load())
            assertEquals(4, restored.period)
            assertEquals(290_000, restored.remainingMillis)
            assertNull(restored.runningSinceMillis)
            assertEquals("27", restored.penalties.single().jerseyNumber)
            val shootout = restored.selectPeriod(5, 10_000)
            store.save(shootout, 10_000)
            assertEquals(shootout, store.load())
        } finally {
            store.clear()
            assertTrue(directory.delete())
        }
    }

    private fun preparedGame(gameId: String) = HockeyPreparedGame(
        HockeyScheduleGame(gameId, "d", "h", "a", "Home", "Away",
            null, null, null, null, false, false),
        JSONObject("""{"data":{"gameData":{"id":"$gameId"}}}"""),
        JSONObject("""{"data":{"teamData":{"id":"h"},"teamRoster":[]}}"""),
        JSONObject("""{"data":{"teamData":{"id":"a"},"teamRoster":[]}}""")
    )

    @Test fun penaltyJerseyAndLegacyPlayerIdRoundTripSeparately() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "penalty-storage-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val store = HockeyGameStore(context)
        try {
            val game = HockeyGame("game")
                .addPenalty("legacy", HockeySide.HOME, 2, "12345", 0)
                .addPenalty("keypad", HockeySide.AWAY, 4, null, 0, "42")
            store.save(game, 0)
            val restored = requireNotNull(store.load())
            assertEquals("12345", restored.penalties[0].playerId)
            assertNull(restored.penalties[0].jerseyNumber)
            assertNull(restored.penalties[1].playerId)
            assertEquals("42", restored.penalties[1].jerseyNumber)
            val file = File(directory, "hockey_active_game.json")
            val legacyJson = JSONObject(file.readText())
            legacyJson.getJSONArray("penalties").getJSONObject(0).remove("jerseyNumber")
            file.writeText(legacyJson.toString())
            assertEquals("12345", requireNotNull(store.load()).penalties[0].playerId)
            assertNull(requireNotNull(store.load()).penalties[0].jerseyNumber)
        } finally {
            store.clear()
            assertTrue(directory.delete())
        }
    }

    @Test fun oversizedGameStateIsRejectedWithoutDeletingPreparedSession() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-game-state-size-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val sessions = HockeySessionStore(context)
        val games = HockeyGameStore(context)
        val prepared = preparedGame("game")
        val gameFile = File(directory, "hockey_active_game.json")
        try {
            val game = HockeyGame("game", homeScore = 3, sessionId = "session")
            games.save(game, 0)
            sessions.save(prepared, HockeyGraphic.SCOREBOARD, "session")
            val validGame = gameFile.readBytes()
            gameFile.outputStream().use { output ->
                output.write(validGame)
                val chunk = ByteArray(8192) { ' '.code.toByte() }
                var remaining = 4 * 1024 * 1024 - validGame.size
                while (remaining > 0) {
                    val count = minOf(remaining, chunk.size)
                    output.write(chunk, 0, count)
                    remaining -= count
                }
            }
            assertEquals(3, requireNotNull(restoreHockeyGame(sessions, games)).game.homeScore)
            gameFile.appendText(" ")
            try {
                restoreHockeyGame(sessions, games)
                fail("Oversized game state was restored")
            } catch (e: IllegalArgumentException) {
                assertEquals("Stored hockey game state exceeds storage limit", e.message)
                assertEquals(4L * 1024 * 1024 + 1, gameFile.length())
                assertEquals("game", sessions.load()!!.prepared.game.id)
            }
            gameFile.writeBytes(validGame)
            assertEquals(3, requireNotNull(restoreHockeyGame(sessions, games)).game.homeScore)
        } finally {
            sessions.save(null, null)
            games.clear()
            assertTrue(directory.delete())
        }
    }

    @Test fun gameStartKeepsSelectedSessionWhileSavingAndRestoresIt() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-start-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val sessions = HockeySessionStore(context)
        val games = HockeyGameStore(context)
        val prepared = preparedGame("game")
        val state = MutableStateFlow(HockeyDiscoveryState(prepared = prepared))
        val mutex = Mutex()
        val saving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        try {
            startHockeyGame(this, state, mutex) { selected, game ->
                calls++
                saving.complete(Unit)
                release.await()
                games.save(game, 0)
                sessions.save(selected, null, game.sessionId)
            }
            assertTrue(state.value.loading)
            saving.await()
            startHockeyGame(this, state, mutex) { _, _ -> calls++ }
            assertEquals(1, calls)
            release.complete(Unit)
            state.first { !it.loading }
            val restored = requireNotNull(restoreHockeyGame(sessions, games))
            assertEquals(state.value.activeGame!!.sessionId, restored.game.sessionId)
            assertEquals("game", restored.session.prepared.game.id)
            assertEquals(restored.game.sessionId, restored.session.sessionId)
            assertFalse(state.value.loading)
        } finally {
            release.complete(Unit)
            state.first { !it.loading }
            sessions.save(null, null)
            games.clear()
            assertTrue(directory.delete())
        }
    }

    @Test fun failedPreparedSnapshotCanBeRetriedWithTheLatestGame() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-save-retry-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val sessions = HockeySessionStore(context)
        val games = HockeyGameStore(context)
        val prepared = preparedGame("game")
        val blockedPath = File(directory, "hockey_production.json.new")
        assertTrue(blockedPath.mkdir())
        try {
            val game = HockeyGame("game", homeScore = 1, sessionId = "session")
            try {
                saveHockeySnapshot(saveSession = true, retryPending = false,
                    saveGame = { games.save(game, 0) },
                    savePrepared = { sessions.save(prepared, HockeyGraphic.EVENTS, game.sessionId) })
                fail("Session write should fail")
            } catch (_: IOException) {
                assertEquals(1, games.load()!!.homeScore)
            }
            assertTrue(blockedPath.delete())
            val updated = game.changeScore(HockeySide.HOME, 1)
            saveHockeySnapshot(saveSession = false, retryPending = true,
                saveGame = { games.save(updated, 0) },
                savePrepared = { sessions.save(prepared, HockeyGraphic.EVENTS, updated.sessionId) })
            val restored = requireNotNull(restoreHockeyGame(sessions, games))
            assertEquals(2, restored.game.homeScore)
            assertEquals(HockeyGraphic.EVENTS, restored.session.graphic)
        } finally {
            if (blockedPath.isDirectory) assertTrue(blockedPath.delete())
            sessions.save(null, null)
            games.clear()
            assertTrue(directory.delete())
        }
    }

    @Test fun oversizedSavedSessionIsRejectedWithoutDeletingGameState() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-session-size-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val sessions = HockeySessionStore(context)
        val games = HockeyGameStore(context)
        val prepared = preparedGame("game")
        val sessionFile = File(directory, "hockey_production.json")
        try {
            games.save(HockeyGame("game", homeScore = 3, sessionId = "session"), 0)
            sessions.save(prepared, HockeyGraphic.SCOREBOARD, "session")
            val validSession = sessionFile.readBytes()
            sessionFile.outputStream().use { output ->
                output.write(validSession)
                val chunk = ByteArray(8192) { ' '.code.toByte() }
                var remaining = 16 * 1024 * 1024 - validSession.size
                while (remaining > 0) {
                    val count = minOf(remaining, chunk.size)
                    output.write(chunk, 0, count)
                    remaining -= count
                }
            }
            assertEquals(3, requireNotNull(restoreHockeyGame(sessions, games)).game.homeScore)
            sessionFile.appendText(" ")
            try {
                restoreHockeyGame(sessions, games)
                fail("Oversized session was restored")
            } catch (e: IllegalArgumentException) {
                assertEquals("Stored hockey game exceeds storage limit", e.message)
                assertEquals(16L * 1024 * 1024 + 1, sessionFile.length())
                assertEquals(3, games.load()!!.homeScore)
            }
            sessionFile.writeBytes(validSession)
            val restored = requireNotNull(restoreHockeyGame(sessions, games))
            assertEquals(3, restored.game.homeScore)
            assertEquals(HockeyGraphic.SCOREBOARD, restored.session.graphic)
        } finally {
            sessions.save(null, null)
            games.clear()
            assertTrue(directory.delete())
        }
    }

    @Test fun oversizedCachedResponseCanBeReplacedAfterNetworkRecovery() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-cache-repair-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val cache = HockeyDiscoveryDiskCache(context)
        var online = true
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (!online) throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"statusId":1,"data":[{"seasonId":42,"seasonName":"Season"}]}""".toResponseBody())
                .build()
        }.build()
        val discovery = HockeyDiscovery(cache, HockeyDataClient(http))
        val credentials = HockeyCredentials("test-key", "example.test")
        val cacheDirectory = File(directory, "hockey_discovery")
        try {
            discovery.seasons(credentials, "league")
            val entry = requireNotNull(cacheDirectory.listFiles()).single()
            entry.writeBytes(ByteArray(4 * 1024 * 1024 + 1))
            online = false
            try {
                discovery.seasons(credentials, "league")
                fail("Oversized cache cannot be used offline")
            } catch (e: HockeyDataException) {
                assertTrue(e.message!!.contains("cache is invalid or unreadable"))
                assertEquals(4L * 1024 * 1024 + 1, entry.length())
            }
            online = true
            val repaired = discovery.seasons(credentials, "league")
            assertEquals("42", repaired.value.single().id)
            assertTrue(repaired.warning!!.contains("replaced"))
            online = false
            assertTrue(discovery.seasons(credentials, "league").cached)
        } finally {
            cacheDirectory.listFiles()?.forEach { assertTrue(it.delete()) }
            if (cacheDirectory.exists()) assertTrue(cacheDirectory.delete())
            assertTrue(directory.delete())
        }
    }

    @Test fun sessionIdentityRejectsInterruptedReplacementOfSameGame() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-generation-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val sessions = HockeySessionStore(context)
        val games = HockeyGameStore(context)
        val prepared = preparedGame("game")
        try {
            games.save(HockeyGame("game", homeScore = 4), 0)
            sessions.save(prepared, HockeyGraphic.EVENTS)
            assertEquals(4, requireNotNull(restoreHockeyGame(sessions, games)).game.homeScore)

            val newGame = HockeyGame("game", sessionId = "new-session")
            games.save(newGame, 0)
            try {
                restoreHockeyGame(sessions, games)
                fail("New game state was combined with legacy session")
            } catch (_: IllegalStateException) {
                assertNull(sessions.load()!!.sessionId)
                assertEquals("new-session", games.load()!!.sessionId)
            }
            sessions.save(prepared, HockeyGraphic.SCOREBOARD, newGame.sessionId)
            val restored = requireNotNull(restoreHockeyGame(sessions, games))
            assertEquals("new-session", restored.session.sessionId)
            assertEquals("new-session", restored.game.sessionId)
            assertEquals(0, restored.game.homeScore)

            games.save(newGame.changeScore(HockeySide.HOME, 1), 0)
            sessions.save(prepared, HockeyGraphic.TEAMS, newGame.sessionId)
            assertEquals(1, requireNotNull(restoreHockeyGame(sessions, games)).game.homeScore)
            games.save(HockeyGame("game", sessionId = "next-session"), 0)
            try {
                restoreHockeyGame(sessions, games)
                fail("Different sessions for the same game were combined")
            } catch (_: IllegalStateException) {
                assertEquals("new-session", sessions.load()!!.sessionId)
                assertEquals("next-session", games.load()!!.sessionId)
            }
            val stateFile = File(directory, "hockey_active_game.json")
            val corruptGame = JSONObject(stateFile.readText()).put("sessionId", JSONObject.NULL)
            stateFile.writeText(corruptGame.toString())
            try {
                restoreHockeyGame(sessions, games)
                fail("Null session identity was accepted")
            } catch (_: IllegalArgumentException) {
                assertEquals("new-session", sessions.load()!!.sessionId)
                assertTrue(JSONObject(stateFile.readText()).isNull("sessionId"))
            }
        } finally {
            sessions.save(null, null)
            games.clear()
            assertTrue(directory.delete())
        }
    }

    @Test fun restoreRejectsIncompleteOrMismatchedSnapshotsWithoutDeletingThem() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-restore-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val sessions = HockeySessionStore(context)
        val games = HockeyGameStore(context)
        val prepared = preparedGame("game-a")
        try {
            assertNull(restoreHockeyGame(sessions, games))
            sessions.save(prepared, HockeyGraphic.SCOREBOARD)
            try {
                restoreHockeyGame(sessions, games)
                fail("Session without game state was restored")
            } catch (_: IllegalStateException) {
                assertEquals("game-a", sessions.load()!!.prepared.game.id)
            }
            games.save(HockeyGame("game-b", homeScore = 7), 0)
            try {
                restoreHockeyGame(sessions, games)
                fail("Mismatched snapshots were restored")
            } catch (_: IllegalStateException) {
                assertEquals("game-a", sessions.load()!!.prepared.game.id)
                assertEquals(7, games.load()!!.homeScore)
            }
            sessions.save(null, null)
            try {
                restoreHockeyGame(sessions, games)
                fail("Game state without session was restored")
            } catch (_: IllegalStateException) {
                assertEquals("game-b", games.load()!!.gameId)
            }
            games.save(HockeyGame("game-a", homeScore = 3).start(0), 1_000)
            sessions.save(prepared, HockeyGraphic.EVENTS)
            val restored = requireNotNull(restoreHockeyGame(sessions, games))
            assertEquals(3, restored.game.homeScore)
            assertEquals(PERIOD_MILLIS - 1_000, restored.game.remainingMillis)
            assertNull(restored.game.runningSinceMillis)
            assertEquals(HockeyGraphic.EVENTS, restored.session.graphic)
            val gameFile = File(directory, "hockey_active_game.json")
            gameFile.writeText("{invalid")
            try {
                restoreHockeyGame(sessions, games)
                fail("Unreadable game state was restored")
            } catch (_: org.json.JSONException) {
                assertEquals("{invalid", gameFile.readText())
                assertEquals("game-a", sessions.load()!!.prepared.game.id)
            }
        } finally {
            sessions.save(null, null)
            games.clear()
            assertTrue(directory.delete())
        }
    }

    @Test fun restoreRejectsSavedReportsAndRostersThatDoNotMatchSelectedGame() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-payload-validation-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val sessions = HockeySessionStore(context)
        val games = HockeyGameStore(context)
        val prepared = preparedGame("game")
        val game = HockeyGame("game", homeScore = 2, sessionId = "session")
        val wrongReport = JSONObject("""{"data":{"gameData":{"id":"other-game"}}}""")
        val wrongHome = JSONObject("""{"data":{"teamData":{"id":"other-team"},"teamRoster":[]}}""")
        val missingHomeId = JSONObject("""{"data":{"teamData":{"images":{"teamLogo":"logo"}},"teamRoster":[]}}""")
        val missingAwayRoster = JSONObject("""{"data":{"teamData":{"id":"a"}}}""")
        val invalidSessions = listOf(
            prepared.copy(report = wrongReport),
            prepared.copy(homeTeam = wrongHome),
            prepared.copy(homeTeam = missingHomeId),
            prepared.copy(awayTeam = missingAwayRoster)
        )
        try {
            games.save(game, 0)
            for (invalid in invalidSessions) {
                sessions.save(invalid, HockeyGraphic.SCOREBOARD, game.sessionId)
                try {
                    restoreHockeyGame(sessions, games)
                    fail("Mismatched or incomplete HockeyData payload was restored")
                } catch (_: HockeyDataException) {
                    assertEquals("game", sessions.load()!!.prepared.game.id)
                    assertEquals(2, games.load()!!.homeScore)
                }
            }
            sessions.save(prepared, HockeyGraphic.SCOREBOARD, game.sessionId)
            assertEquals(2, requireNotNull(restoreHockeyGame(sessions, games)).game.homeScore)
        } finally {
            sessions.save(null, null)
            games.clear()
            assertTrue(directory.delete())
        }
    }

    @Test fun cachedGameCanBeOperatedRestoredAndRenderedOffline() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-offline-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val cache = HockeyDiscoveryDiskCache(context)
        val sessionStore = HockeySessionStore(context)
        val gameStore = HockeyGameStore(context)
        var online = true
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (!online) throw IOException("offline")
            val url = chain.request().url
            val body = when (url.pathSegments.last()) {
                "GetGameReport" -> """{"statusId":1,"data":{"gameData":{"id":"g"},"events":[{"guid":"1","event":"homeGoal","gameTime":61}]}}"""
                "GetTeamDetails" -> {
                    val id = url.queryParameter("teamId")
                    """{"statusId":1,"data":{"teamData":{"id":"$id","images":{"teamLogo":"logo-$id"}},"teamRoster":[{"id":"player-$id","playerFirstname":"$id","playerLastname":"Player","playerJerseyNr":7,"images":{"playerSmallPortrait":"portrait-$id"}}]}}"""
                }
                else -> error("Unexpected endpoint")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val media = HockeyMedia(cache) {
            if (!online) throw IOException("offline")
            "data:image/png;base64,AA=="
        }
        val discovery = HockeyDiscovery(cache, HockeyDataClient(http), media)
        val credentials = HockeyCredentials("test-key", "example.test")
        val scheduled = HockeyScheduleGame("g", "d", "h", "a", "Home", "Away",
            null, null, null, null, false, false)
        try {
            val prepared = discovery.prepareGame(credentials, scheduled)
            assertEquals(4, prepared.value.media.size)
            online = false
            val offline = discovery.prepareGame(credentials, scheduled, refresh = true)
            assertTrue(offline.cached)
            assertNotNull(offline.warning)
            assertEquals(prepared.value.media, offline.value.media)

            var game = HockeyGame("g").correctClock(30_000, 0)
                .addPenalty("p", HockeySide.HOME, 2, "player-h", 0)
                .changeScore(HockeySide.HOME, 1).start(0).at(30_000)
            assertNull(game.runningSinceMillis)
            assertEquals(90_000, game.penalties.single().remainingMillis(game.elapsedMillis))
            game = game.selectPeriod(2, 30_000).start(40_000).at(60_000)
            gameStore.save(game, 60_000)
            sessionStore.save(offline.value, HockeyGraphic.SCOREBOARD)
            val restored = gameStore.load()!!
            val session = sessionStore.load()!!
            assertNull(restored.runningSinceMillis)
            assertEquals(2, restored.period)
            assertEquals(1, restored.homeScore)
            assertEquals(70_000, restored.penalties.single().remainingMillis(restored.elapsedMillis))
            assertEquals("player-h", restored.penalties.single().playerId)
            assertEquals("h Player · #7", penaltyPlayerLabel(restored.penalties.single().playerId,
                penaltyRoster(session.prepared.homeTeam)))
            assertEquals(prepared.value.media, session.prepared.media)
            val payload = HockeyDiscoveryState(prepared = session.prepared, activeGame = restored,
                graphic = session.graphic).overlayPayload()
            assertEquals("19:40", payload.getString("clock"))
            assertEquals(1, payload.getInt("homeScore"))
            assertEquals(1, payload.getJSONArray("penalties").length())
            val staleEvents = discovery.refreshEvents(credentials, scheduled)
            assertTrue(staleEvents.cached)
            assertNotNull(staleEvents.warning)
            assertEquals(1, staleEvents.value.getJSONObject("data").getJSONArray("events").length())

            val newerReport = JSONObject(session.prepared.report.toString())
            newerReport.getJSONObject("data").getJSONArray("events").put(
                JSONObject("""{"guid":"2","event":"awayGoal","gameTime":120}"""))
                .put(JSONObject("""{"event":"homePenalty","gameTime":140,"offence":"TRIP"}"""))
                .put(JSONObject("""{"event":"homePenalty","gameTime":140,"offence":"TRIP"}"""))
            val currentPrepared = session.prepared.copy(report = newerReport)
            val currentState = HockeyDiscoveryState(prepared = currentPrepared, activeGame = restored,
                graphic = HockeyGraphic.EVENTS)
            val afterFailure = currentState.applyEventRefresh(currentPrepared,
                HockeyDiscoveryResult(HockeyGameRefresh(staleEvents.value, currentPrepared.media),
                    staleEvents.cached, staleEvents.warning))
            assertEquals(4, afterFailure.overlayPayload().getJSONArray("items").length())
            assertEquals(1, afterFailure.activeGame!!.homeScore)
            assertEquals(EVENT_REFRESH_WARNING, afterFailure.eventWarning)
            sessionStore.save(afterFailure.prepared, afterFailure.graphic)
            assertEquals(4, sessionStore.load()!!.prepared.report.getJSONObject("data")
                .getJSONArray("events").length())
            val reloaded = HockeyDiscoveryState(prepared = sessionStore.load()!!.prepared,
                activeGame = restored, graphic = HockeyGraphic.EVENTS)
            assertEquals(4, reloaded.overlayPayload().getJSONArray("items").length())
        } finally {
            sessionStore.save(null, null)
            gameStore.clear()
            val cacheDir = File(directory, "hockey_discovery")
            cacheDir.listFiles()?.forEach { assertTrue(it.delete()) }
            if (cacheDir.exists()) assertTrue(cacheDir.delete())
            assertTrue(directory.delete())
        }
    }
}
