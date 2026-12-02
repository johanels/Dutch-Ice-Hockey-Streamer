package com.example.dutch_ice_hockey_streamer.youtube

import com.example.dutch_ice_hockey_streamer.hockey.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class HockeyBroadcastDetailsTest {
    private val competition = HockeyPreference(HockeyChoice("l", "League"), HockeyChoice("s", "2026/27"),
        HockeyChoice("d", "Premier"))
    private val game = HockeyScheduleGame("game", "d", "home-id", "away-id", "Home", "Away",
        "https://private.test/logo", null, "Ice rink", Instant.parse("2026-12-02T18:30:00Z").toEpochMilli(), false, false)
    private fun state() = HockeyDiscoveryState(
        prepared = HockeyPreparedGame(game, JSONObject("""{"secret":"never publish","players":["not included"]}"""),
            JSONObject(), JSONObject(), competition = competition),
        branding = HockeyBranding(broadcasterName = "Broadcaster"))

    @Test fun selectedGameProvidesOnlyApprovedMatchFields() {
        val details = state().broadcastDetails(ZoneId.of("Europe/Amsterdam"))!!
        assertEquals("🏒Home vs Away🏒", details.title)
        assertEquals("Home vs Away\n\nHome team: Home\nAway team: Away\nLeague: League\nSeason: 2026/27\n" +
            "Division: Premier\nScheduled: 2026-12-02 19:30 CET +01:00\nVenue: Ice rink\nBroadcaster: Broadcaster",
            details.description)
        assertFalse(details.description.contains("secret"))
        assertFalse(details.description.contains("home-id"))
        assertFalse(details.description.contains("private.test"))
    }

    @Test fun noSelectedGameDoesNotInventMetadata() {
        assertNull(HockeyDiscoveryState().broadcastDetails())
    }

    @Test fun unrelatedCompetitionIsNeverUsed() {
        val state = state().copy(prepared = state().prepared!!.copy(competition = null),
            division = HockeyChoice("other", "Wrong"), league = HockeyChoice("l", "Wrong league"),
            preference = competition.copy(division = HockeyChoice("other", "Wrong preferred")))
        val description = state.broadcastDetails()!!.description
        assertFalse(description.contains("League:"))
        assertFalse(description.contains("Wrong"))
    }

    @Test fun unknownDateAndTimeAreExplicitAndMissingFieldsOmitted() {
        val state = state()
        val prepared = state.prepared!!
        val unknownDate = state.copy(prepared = prepared.copy(game = game.copy(dateToBeDetermined = true,
            venue = null)))
        assertTrue(unknownDate.broadcastDetails()!!.description.contains("date to be confirmed"))
        assertFalse(unknownDate.broadcastDetails()!!.description.contains("Venue:"))
        val unknownTime = state.copy(prepared = prepared.copy(game = game.copy(timeToBeDetermined = true)))
        assertTrue(unknownTime.broadcastDetails(ZoneId.of("UTC"))!!.description
            .contains("2026-12-02 (time to be confirmed)"))
    }

    @Test fun textBoundsNeverSplitEmojiAndStripUnsupportedBrackets() {
        assertEquals("abc", "abc🏒".youtubeText(4))
        assertEquals("abc🏒", "abc🏒extra".youtubeText(5))
        assertEquals("Team", "<Team>".youtubeText(100))
        val state = state()
        val details = state.copy(prepared = state.prepared!!.copy(game = game.copy(homeName = "🏒".repeat(80))))
            .broadcastDetails()!!
        assertTrue(details.title.length <= 100)
        assertFalse(details.title.last().isHighSurrogate())
        assertTrue(details.title.startsWith("🏒") && details.title.endsWith("🏒"))
        assertEquals(5000, "x".repeat(5001).youtubeText(5000).length)
    }
}
