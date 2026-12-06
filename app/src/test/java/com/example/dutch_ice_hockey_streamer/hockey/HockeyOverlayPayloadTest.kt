package com.example.dutch_ice_hockey_streamer.hockey

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HockeyOverlayPayloadTest {
    @Test fun extraPeriodsReachTheBroadcastPayload() {
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "1", "2", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject(), JSONObject(), JSONObject()
        )
        val overtime = HockeyGame("game").selectPeriod(4, 0)
        val state = HockeyDiscoveryState(prepared = prepared, activeGame = overtime,
            graphic = HockeyGraphic.SCOREBOARD)
        assertEquals(4, state.overlayPayload().getInt("period"))
        assertEquals("05:00", state.overlayPayload().getString("clock"))
        val shootout = state.copy(activeGame = overtime.selectPeriod(5, 0)).overlayPayload()
        assertEquals(5, shootout.getInt("period"))
        assertEquals("00:00", shootout.getString("clock"))
    }

    @Test fun scoreboardPayloadIncludesLocalStatePenaltiesAndLineups() {
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "1", "2", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject("""{"data":{"gameData":{"gameStatus":2},"events":[
                {"event":"homeGoal","gameTime":62,"gameTimePeriod":1,"scoredBy":{"id":"H-1","playerFirstname":"Pat","playerLastname":"Player"}},
                {"event":"awayPenalty","gameTime":80,"offence":"TRIP"}
            ],"homeFieldPlayers":[
                {"id":"H-1","playerFirstname":"Home","playerLastname":"Player","playerJerseyNr":12,"position":"F"}
            ],"awayGoalKeepers":[
                {"id":"A-1","playerFirstname":"Away","playerLastname":"Player","playerJerseyNr":9,"position":"G"}
            ]}}"""),
            team("H-1", "Home Player", 12),
            team("A-1", "Away Player", 9)
        )
        val game = HockeyGame("game", remainingMillis = 75_000, elapsedMillis = 30_000,
            homeScore = 2, awayScore = 1,
            penalties = listOf(HockeyPenalty("p", HockeySide.AWAY, 120_000, 10_000, "A-1")))
        val state = HockeyDiscoveryState(prepared = prepared, activeGame = game,
            graphic = HockeyGraphic.SCOREBOARD)
        val payload = state.overlayPayload()
        assertEquals("01:15", payload.getString("clock"))
        assertEquals(2, payload.getInt("homeScore"))
        assertEquals(1, payload.getInt("awayScore"))
        assertEquals(1, payload.getJSONArray("penalties").length())
        assertEquals("9", payload.getJSONArray("penalties").getJSONObject(0).getString("jerseyNumber"))

        val teams = state.copy(graphic = HockeyGraphic.TEAMS).overlayPayload()
            .getJSONArray("items")
        assertEquals(2, teams.length())
        assertEquals("Home Player", teams.getJSONObject(0).getString("name"))
        assertEquals("AWAY", teams.getJSONObject(1).getString("side"))

        val lineups = state.copy(graphic = HockeyGraphic.LINEUPS).overlayPayload()
            .getJSONArray("items")
        assertEquals(2, lineups.length())
        assertEquals("Home Player", lineups.getJSONObject(0).getString("name"))
        assertEquals("AWAY", lineups.getJSONObject(1).getString("side"))

        val events = state.copy(graphic = HockeyGraphic.EVENTS).overlayPayload()
            .getJSONArray("items")
        assertEquals("goal", events.getJSONObject(0).getString("type"))
        assertEquals("HOME:0", events.getJSONObject(0).getString("imageKey"))
        assertEquals("Home Player", events.getJSONObject(0).getString("name"))
        assertEquals("12", events.getJSONObject(0).getString("number"))
        assertEquals("", events.getJSONObject(0).getString("position"))
        assertEquals("Pat Player", events.getJSONObject(0).getString("detail"))
        assertEquals("penalty", events.getJSONObject(1).getString("type"))
    }

    @Test fun emptyOrUnselectedStateDoesNotProduceOverlayPayload() {
        assertEquals(0, HockeyDiscoveryState().overlayPayload().length())
    }

    @Test fun eventCardUsesRosterPositionAndFallsBackToEventDetails() {
        val rosterPlayer = JSONObject()
            .put("id", "h1").put("playerFirstname", "Roster").put("playerLastname", "Player")
            .put("playerJerseyNr", 8).put("position", "F")
        val home = JSONObject().put("data", JSONObject().put("teamRoster", JSONArray().put(rosterPlayer)))
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "h", "a", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject("""{"data":{"events":[
                {"event":"homeGoal","gameTime":1,"scoredBy":{"id":"h1","playerFirstname":"Event","playerLastname":"Name"}},
                {"event":"awayPenalty","gameTime":2,"offender":{"id":"missing","playerFirstname":"Away","playerLastname":"Player","playerJerseyNr":9,"position":"D"}}
            ]}}"""),
            home, JSONObject().put("data", JSONObject().put("teamRoster", JSONArray()))
        )
        val items = HockeyDiscoveryState(prepared = prepared, activeGame = HockeyGame("game"),
            graphic = HockeyGraphic.EVENTS).overlayPayload().getJSONArray("items")
        assertEquals("Roster Player", items.getJSONObject(0).getString("name"))
        assertEquals("8", items.getJSONObject(0).getString("number"))
        assertEquals("F", items.getJSONObject(0).getString("position"))
        assertEquals("HOME:0", items.getJSONObject(0).getString("imageKey"))
        assertEquals("Away Player", items.getJSONObject(1).getString("name"))
        assertEquals("9", items.getJSONObject(1).getString("number"))
        assertEquals("D", items.getJSONObject(1).getString("position"))
        assertEquals("", items.getJSONObject(1).getString("imageKey"))
    }

    @Test fun mediaIsSentOnlyWhenRequestedAndRosterUsesStableSlots() {
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "1", "2", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject("""{"data":{"gameData":{"gameStatus":2},"homeFieldPlayers":[
                {"id":"H-1","playerFirstname":"Home","playerLastname":"Player","playerJerseyNr":12}
            ],"awayFieldPlayers":[
                {"id":"A-1","playerFirstname":"Away","playerLastname":"Player","playerJerseyNr":9}
            ]}}"""), team("H-1", "Home Player", 12),
            team("A-1", "Away Player", 9),
            mapOf("HOME" to "data:image/png;base64,AA==", "AWAY:0" to "data:image/png;base64,BB==")
        )
        val state = HockeyDiscoveryState(prepared = prepared, activeGame = HockeyGame("game"),
            graphic = HockeyGraphic.LINEUPS)
        val payload = state.overlayPayload(includeBrandLogo = true)
        assertFalse(payload.has("media"))
        assertEquals("HOME:0", payload.getJSONArray("items").getJSONObject(0).getString("imageKey"))
        assertEquals("AWAY:0", payload.getJSONArray("items").getJSONObject(1).getString("imageKey"))
        assertFalse(state.overlayPayload().has("media"))
    }

    @Test fun lineupCardsWaitForPublishedGameReportPlayers() {
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "1", "2", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject("""{"data":{"gameData":{"gameStatus":0},"homeFieldPlayers":[
                {"id":"H-1","playerFirstname":"Unpublished","playerLastname":"Player"}
            ]}}"""),
            team("H-1", "Cached Home", 12),
            team("A-1", "Cached Away", 9)
        )
        val state = HockeyDiscoveryState(
            prepared = prepared,
            activeGame = HockeyGame("game"),
            graphic = HockeyGraphic.LINEUPS
        )

        assertEquals(0, state.overlayPayload().getJSONArray("items").length())

        val published = prepared.copy(report = JSONObject("""{"data":{"gameData":{"gameStatus":2},
            "homeFieldPlayers":[
                {"id":"H-1","playerFirstname":"Published","playerLastname":"Skater","playerJerseyNr":12,"position":"F"}
            ],
            "homeGoalKeepers":[
                {"id":"H-G","playerFirstname":"Published","playerLastname":"Goalie","playerJerseyNr":30,"position":"G"}
            ]
        }}"""))
        val items = state.copy(prepared = published).overlayPayload().getJSONArray("items")
        assertEquals(2, items.length())
        assertEquals("Published Skater", items.getJSONObject(0).getString("name"))
        assertEquals("HOME:0", items.getJSONObject(0).getString("imageKey"))
        assertEquals("Published Goalie", items.getJSONObject(1).getString("name"))
        assertEquals("PLAYER:H-G", items.getJSONObject(1).getString("imageKey"))
    }

    @Test fun publishedGameWithoutLineupsDoesNotFallBackToCachedTeamRosters() {
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "1", "2", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject("""{"data":{"gameData":{"gameStatus":2}}}"""),
            team("H-1", "Cached Home", 12),
            team("A-1", "Cached Away", 9)
        )
        val items = HockeyDiscoveryState(
            prepared = prepared,
            activeGame = HockeyGame("game"),
            graphic = HockeyGraphic.LINEUPS
        ).overlayPayload().getJSONArray("items")

        assertEquals(0, items.length())
        val teamItems = HockeyDiscoveryState(
            prepared = prepared,
            activeGame = HockeyGame("game"),
            graphic = HockeyGraphic.TEAMS
        ).overlayPayload().getJSONArray("items")
        assertEquals(2, teamItems.length())
    }

    @Test fun brandingMessagesAndUpstreamEventArraysAreRenderedAndMerged() {
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "1", "2", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject("""{"data":{
                "events":[{"guid":"goal-1","event":"homeGoal","gameTime":61,"scoredBy":{"playerFirstname":"Pat","playerLastname":"Player"}}],
                "homeGoals":[{"guid":"goal-1","gameTime":61,"scoredBy":{"playerFirstname":"Pat","playerLastname":"Player"}}],
                "awayPenalties":[{"guid":"penalty-1","gametime":1250,"gameTimePeriod":2,"offence":"TRIP","penaltyLength":120}]
            }}"""),
            team("H-1", "Home Player", 12),
            team("A-1", "Away Player", 9)
        )
        val state = HockeyDiscoveryState(
            prepared = prepared,
            activeGame = HockeyGame("game"),
            graphic = HockeyGraphic.EVENTS,
            branding = HockeyBranding("Broadcaster", "Puck drop!", "Intermission", "Final whistle",
                scoreboardText = "example.test")
        )
        val payload = state.overlayPayload()
        assertEquals("Broadcaster", payload.getString("broadcasterName"))
        assertEquals("example.test", payload.getString("scoreboardText"))
        assertEquals(2, payload.getJSONArray("items").length())
        assertEquals("goal", payload.getJSONArray("items").getJSONObject(0).getString("type"))
        assertEquals("penalty", payload.getJSONArray("items").getJSONObject(1).getString("type"))
        assertEquals("AWAY", payload.getJSONArray("items").getJSONObject(1).getString("side"))

        assertEquals("Home vs Away", state.copy(graphic = HockeyGraphic.START).overlayPayload()
            .getString("message"))
        assertFalse(state.copy(graphic = HockeyGraphic.START).overlayPayload().has("startMessage"))
        assertEquals("Home vs Away", state.copy(
            graphic = HockeyGraphic.START,
            branding = HockeyBranding()
        ).overlayPayload().getString("message"))
        assertFalse(state.overlayPayload().has("startMessage"))
        assertEquals("Intermission", state.copy(graphic = HockeyGraphic.STANDBY).overlayPayload()
            .getString("message"))
        assertEquals("Final whistle", state.copy(graphic = HockeyGraphic.END).overlayPayload()
            .getString("message"))
    }

    @Test fun retainsDistinctAnonymousEventsAndDeduplicatesOnlyStableIdentities() {
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "1", "2", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject("""{"data":{
                "events":[
                    {"guid":"goal-1","event":"homeGoal","gameTime":61},
                    {"guid":null,"event":"homePenalty","gameTime":120,"offence":"TRIP"},
                    {"guid":"","event":"homePenalty","gameTime":120,"offence":"TRIP"},
                    {"id":"home_goalie_change_0_180","event":"homeGoalieChange","gametime":180}
                ],
                "homeGoals":[{"guid":"goal-1","gameTime":61}],
                "homeGoalKeeperChanges":[{"gametime":180},{"gametime":180}]
            }}"""),
            team("H-1", "Home Player", 12), team("A-1", "Away Player", 9)
        )
        val items = HockeyDiscoveryState(prepared = prepared, activeGame = HockeyGame("game"),
            graphic = HockeyGraphic.EVENTS).overlayPayload().getJSONArray("items")
        val types = (0 until items.length()).map { items.getJSONObject(it).getString("type") }

        assertEquals(listOf("goal", "penalty", "penalty", "goalie_change", "goalie_change"), types)
    }

    @Test fun eventPeriodInferenceNeverExceedsThreePeriods() {
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "1", "2", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject("""{"data":{"events":[
                {"event":"homeGoal","gameTime":2400},
                {"event":"awayGoal","gameTime":3601}
            ]}}"""),
            team("H-1", "Home Player", 12),
            team("A-1", "Away Player", 9)
        )
        val items = HockeyDiscoveryState(prepared = prepared, activeGame = HockeyGame("game"),
            graphic = HockeyGraphic.EVENTS).overlayPayload().getJSONArray("items")
        assertEquals(2, items.getJSONObject(0).getInt("period"))
        assertEquals(3, items.getJSONObject(1).getInt("period"))
    }

    @Test fun logEventsTrackNewRemovedAndDuplicateEventsWithoutPlayerNamesOrRawResponses() {
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "1", "2", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject("""{"data":{"events":[
                {"event":"homeGoal","gameTime":62,"scoredBy":{"id":"H-1","playerFirstname":"Pat","playerLastname":"Player"}}
            ]}}"""),
            team("H-1", "Home Player", 12), team("A-1", "Away Player", 9)
        )
        val summary = hockeyLogEvents(prepared).single()
        assertEquals("type=goal side=HOME period=1 time=01:02 jersey=12", summary)
        assertFalse(summary.contains("Player"))
        assertTrue(hockeyLogEventChanges(prepared, prepared).isEmpty())
        val empty = prepared.copy(report = JSONObject("""{"data":{}}"""))
        assertTrue(hockeyLogEventChanges(empty, prepared).single().contains("first observed"))
        assertTrue(hockeyLogEventChanges(prepared, empty).single().contains("removed or corrected"))
        val doubled = prepared.copy(report = JSONObject(prepared.report.toString()))
        doubled.report.getJSONObject("data").getJSONArray("events")
            .put(JSONObject(prepared.report.getJSONObject("data").getJSONArray("events").getJSONObject(0).toString()))
        assertEquals(1, hockeyLogEventChanges(prepared, doubled).size)
    }

    private fun team(id: String, name: String, jersey: Int) = JSONObject().put("data",
        JSONObject().put("teamRoster", JSONArray().put(JSONObject()
            .put("id", id).put("playerFirstname", name.substringBefore(' '))
            .put("playerLastname", name.substringAfter(' ')).put("playerJerseyNr", jersey))))
}
