package com.example.dutch_ice_hockey_streamer.hockey

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HockeyDataParserTest {
    @Test fun parsesDiscoveryResponsesAndPreservesIdentifiers() {
        assertEquals(
            HockeyChoice("409", "U23"),
            HockeyDataParser.leagues(JSONObject("""{"statusId":1,"data":[{"leagueId":409,"leagueName":"U23"}]}""")).single()
        )
        assertEquals(
            HockeyChoice("21810", "2026/27"),
            HockeyDataParser.seasons(JSONObject("""{"statusId":1,"data":[{"seasonId":21810,"seasonName":"2026/27"}]}""")).single()
        )
        assertEquals(
            HockeyChoice("21813", "U23"),
            HockeyDataParser.divisions(JSONObject("""{"statusId":1,"data":{"divisionInfo":{},"divisions":[{"id":21813,"divisionName":"U23"}],"teams":[]}}""")).single()
        )
        val schedule = JSONObject("""{"statusId":1,"data":{"rows":[{
            "id":"game-123","divisionId":21813,"homeTeamId":12,"awayTeamId":13,
            "homeTeamLongName":"Home","awayTeamLongName":"Away","gameUtcTimestamp":1790517600000,
            "dateIsToBeDetermined":false,"timeIsToBeDetermined":false,"location":{"longname":"Rink"}
        }]}}""")
        val game = HockeyDataParser.schedule(schedule, "21813").single()
        assertEquals("game-123", game.id)
        assertEquals("12", game.homeTeamId)
        assertEquals(1790517600000L, game.startUtcMillis)
        assertEquals("Rink", game.venue)
    }

    @Test fun rejectsMismatchedDivision() {
        val response = JSONObject("""{"data":{"rows":[{"divisionId":4}]}}""")
        assertThrows(HockeyDataException::class.java) {
            HockeyDataParser.schedule(response, "3")
        }
    }

    @Test fun duplicateLeagueEntriesAppearOnce() {
        val response = JSONObject("""{"data":[{"leagueId":409,"leagueName":"U23"},{"leagueId":409,"leagueName":"U23"}]}""")
        assertEquals(listOf(HockeyChoice("409", "U23")), HockeyDataParser.leagues(response))
    }

    @Test fun rejectsMissingScheduleData() {
        assertThrows(HockeyDataException::class.java) {
            HockeyDataParser.schedule(JSONObject("""{"data":{}}"""), "3")
        }
    }

    @Test fun validatesGameIdentityAndTeamRoster() {
        HockeyDataParser.validateGameReport(JSONObject("""{"data":{"gameData":{"id":123}}}"""), "123")
        assertThrows(HockeyDataException::class.java) {
            HockeyDataParser.validateGameReport(JSONObject("""{"data":{"gameData":{"id":124}}}"""), "123")
        }
        assertThrows(HockeyDataException::class.java) {
            HockeyDataParser.validateGameReport(JSONObject("""{"data":{}}"""), "123")
        }
        HockeyDataParser.validateTeamDetails(JSONObject("""{"data":{"teamData":{},"teamRoster":[]}}"""))
        assertThrows(HockeyDataException::class.java) {
            HockeyDataParser.validateTeamDetails(JSONObject("""{"data":{"teamData":{}}}"""))
        }
        HockeyDataParser.validateTeamDetails(
            JSONObject("""{"data":{"teamData":{"id":12},"teamRoster":[]}}"""), "12")
        assertThrows(HockeyDataException::class.java) {
            HockeyDataParser.validateTeamDetails(
                JSONObject("""{"data":{"teamData":{},"teamRoster":[]}}"""), "12")
        }
        assertThrows(HockeyDataException::class.java) {
            HockeyDataParser.validateTeamDetails(
                JSONObject("""{"data":{"teamData":{"id":13},"teamRoster":[]}}"""), "12")
        }
    }
}
