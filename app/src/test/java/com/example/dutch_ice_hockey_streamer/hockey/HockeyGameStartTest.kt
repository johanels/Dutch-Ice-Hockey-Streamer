package com.example.dutch_ice_hockey_streamer.hockey

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class HockeyGameStartTest {
    private fun prepared() = HockeyPreparedGame(
        HockeyScheduleGame("game", "division", "home", "away", "Home", "Away",
            null, null, null, null, false, false),
        JSONObject(), JSONObject(), JSONObject()
    )

    @Test fun startBlocksBrowsingAndRepeatedStartsUntilSnapshotIsSaved() = runBlocking {
        val selected = prepared()
        val state = MutableStateFlow(HockeyDiscoveryState(prepared = selected, level = 4))
        val mutex = Mutex()
        val saving = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        var calls = 0
        startHockeyGame(this, state, mutex) { prepared, game ->
            calls++
            assertSame(selected, prepared)
            assertEquals(selected.game.id, game.gameId)
            assertNotNull(game.sessionId)
            saving.complete(Unit)
            complete.await()
        }
        assertTrue(state.value.loading)
        assertNull(state.value.activeGame)
        saving.await()
        startHockeyGame(this, state, mutex) { _, _ -> calls++ }
        assertEquals(1, calls)
        assertSame(selected, state.value.prepared)
        complete.complete(Unit)
        state.first { !it.loading }
        assertFalse(state.value.loading)
        assertSame(selected, state.value.prepared)
        assertEquals(selected.game.id, state.value.activeGame!!.gameId)
        assertEquals("Game ready.", state.value.status)
        startHockeyGame(this, state, mutex) { _, _ -> calls++ }
        assertEquals(1, calls)
    }

    @Test fun failedStartReleasesLoadingAndAllowsRetry() = runBlocking {
        val selected = prepared()
        val state = MutableStateFlow(HockeyDiscoveryState(prepared = selected, level = 4))
        val mutex = Mutex()
        startHockeyGame(this, state, mutex) { _, _ -> throw IOException("storage unavailable") }
        state.first { !it.loading }
        assertFalse(state.value.loading)
        assertNull(state.value.activeGame)
        assertSame(selected, state.value.prepared)
        assertEquals("Could not save the game session.", state.value.status)
        assertNull(state.value.recoveryWarning)
        startHockeyGame(this, state, mutex) { _, _ -> }
        state.first { !it.loading }
        assertFalse(state.value.loading)
        assertNotNull(state.value.activeGame)
        assertNull(state.value.recoveryWarning)
    }

    @Test fun failedStartPreservesAnExistingRestoreWarningWithoutInventingOne() = runBlocking {
        val selected = prepared()
        val state = MutableStateFlow(HockeyDiscoveryState(
            prepared = selected,
            recoveryWarning = SESSION_RECOVERY_WARNING
        ))
        val mutex = Mutex()
        startHockeyGame(this, state, mutex) { _, _ -> throw IOException("storage unavailable") }
        state.first { !it.loading }
        assertEquals("Could not save the game session.", state.value.status)
        assertEquals(SESSION_RECOVERY_WARNING, state.value.recoveryWarning)
    }

    @Test fun failedStartRunsOrphanCleanupBeforeReleasingLoading() = runBlocking {
        val selected = prepared()
        val state = MutableStateFlow(HockeyDiscoveryState(prepared = selected))
        val mutex = Mutex()
        var cleaned = false
        startHockeyGame(this, state, mutex,
            save = { _, _ -> throw IOException("session write failed") },
            onFailure = { cleaned = true })
        state.first { !it.loading }
        assertTrue(cleaned)
        assertFalse(state.value.loading)
        assertNull(state.value.activeGame)
        assertEquals("Could not save the game session.", state.value.status)
    }

    @Test fun selectingGameWaitsForPreparationAndSessionStart() = runBlocking {
        val selected = prepared()
        val state = MutableStateFlow(HockeyDiscoveryState())
        var started = 0
        val success = selectStreamGame(state, selected.game,
            prepare = { state.value = state.value.copy(prepared = selected); true },
            start = {
                started++
                state.value = state.value.copy(activeGame = HockeyGame(selected.game.id))
            })
        assertTrue(success)
        assertEquals(1, started)
    }

    @Test fun failedPreparationOrSaveNeverContinues() = runBlocking {
        val selected = prepared()
        val state = MutableStateFlow(HockeyDiscoveryState(prepared = selected))
        var started = 0
        assertFalse(selectStreamGame(state, selected.game, prepare = { false }, start = { started++ }))
        assertEquals(0, started)
        assertFalse(selectStreamGame(state, selected.game,
            prepare = { state.value = state.value.copy(prepared = selected.copy()); true },
            start = { started++ }))
        assertEquals(1, started)
    }

    @Test fun activeGameCanOnlyBeReselectedAndIsNotRecreated() = runBlocking {
        val selected = prepared()
        val state = MutableStateFlow(HockeyDiscoveryState(prepared = selected,
            activeGame = HockeyGame(selected.game.id)))
        var calls = 0
        assertTrue(selectStreamGame(state, selected.game, prepare = { calls++; true }, start = { calls++ }))
        assertFalse(selectStreamGame(state, selected.game.copy(id = "other"),
            prepare = { calls++; true }, start = { calls++ }))
        assertEquals(0, calls)
    }

}
