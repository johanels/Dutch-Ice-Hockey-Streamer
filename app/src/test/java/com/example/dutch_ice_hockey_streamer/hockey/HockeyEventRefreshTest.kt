package com.example.dutch_ice_hockey_streamer.hockey

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HockeyEventRefreshTest {
    private fun report(event: String) = JSONObject("""{"data":{"event":"$event"}}""")

    private fun prepared() = HockeyPreparedGame(
        HockeyScheduleGame("game", "division", "home", "away", "Home", "Away",
            null, null, null, null, false, false),
        report("current"),
        JSONObject("""{"roster":"home"}"""),
        JSONObject("""{"roster":"away"}"""),
        mapOf("HOME" to "logo")
    )

    @Test fun liveReportUpdatesOnlyEventsAndPreservesCurrentOperatorState() {
        val prepared = prepared()
        val game = HockeyGame("game", homeScore = 3, awayScore = 2)
        val current = HockeyDiscoveryState(prepared = prepared, activeGame = game,
            graphic = HockeyGraphic.EVENTS, status = "unrelated error", eventWarning = EVENT_REFRESH_WARNING)
        val report = report("new")
        val updated = current.applyEventRefresh(prepared, HockeyDiscoveryResult(
            HockeyGameRefresh(report, prepared.media + ("PLAYER:guest" to "portrait")),
            cached = false,
            warning = "A lineup portrait is unavailable"
        ))

        assertSame(report, updated.prepared?.report)
        assertEquals("portrait", updated.prepared?.media?.get("PLAYER:guest"))
        assertSame(prepared.homeTeam, updated.prepared?.homeTeam)
        assertSame(prepared.awayTeam, updated.prepared?.awayTeam)
        assertEquals("logo", updated.prepared?.media?.get("HOME"))
        assertSame(game, updated.activeGame)
        assertEquals(HockeyGraphic.EVENTS, updated.graphic)
        assertNull(updated.eventWarning)
        assertEquals("unrelated error", updated.status)
    }

    @Test fun offlineFallbackNeverReplacesCurrentSessionWithOlderCachedReport() {
        val prepared = prepared()
        val current = HockeyDiscoveryState(prepared = prepared, activeGame = HockeyGame("game"))
        val updated = current.applyEventRefresh(prepared,
            HockeyDiscoveryResult(
                HockeyGameRefresh(report("older"), mapOf("PLAYER:guest" to "older")),
                cached = true,
                warning = "offline"
            ))

        assertSame(prepared, updated.prepared)
        assertEquals("current", updated.prepared!!.report.getJSONObject("data").getString("event"))
        assertEquals(EVENT_REFRESH_WARNING, updated.eventWarning)
    }

    @Test fun warningIsVisibleOnlyForActiveGamesAndReportsMissingCredentials() {
        val state = HockeyDiscoveryState(activeGame = HockeyGame("game"), credentialsReady = true,
            eventWarning = EVENT_REFRESH_WARNING)
        assertEquals(EVENT_REFRESH_WARNING, state.visibleEventWarning())
        assertEquals(EVENT_CREDENTIALS_WARNING, state.copy(credentialsReady = false).visibleEventWarning())
        assertNull(state.copy(activeGame = null).visibleEventWarning())
        assertNull(state.copy(eventWarning = null).visibleEventWarning())
        assertNull(HockeyDiscoveryState(activeGame = HockeyGame("game"), loading = true).visibleEventWarning())
    }

    @Test fun lateRefreshCannotChangeEndedOrReplacedGameEvenWithSameGameId() {
        val previous = prepared()
        val result = HockeyDiscoveryResult(
            HockeyGameRefresh(report("late"), emptyMap()), cached = false
        )
        val ended = HockeyDiscoveryState(prepared = previous)
        val differentGame = HockeyDiscoveryState(prepared = previous, activeGame = HockeyGame("other"))
        val restarted = HockeyDiscoveryState(prepared = prepared(), activeGame = HockeyGame("game"))

        for (state in listOf(ended, differentGame, restarted)) {
            assertFalse(state.matchesEventRefresh(previous))
            assertSame(state, state.applyEventRefresh(previous, result))
        }
    }
}
