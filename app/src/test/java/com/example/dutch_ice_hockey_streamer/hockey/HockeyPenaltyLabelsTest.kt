package com.example.dutch_ice_hockey_streamer.hockey

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HockeyPenaltyLabelsTest {
    @Test fun cachedRosterSuppliesPlayerNameAndNumber() {
        val team = JSONObject("""{"data":{"teamRoster":[
            {"id":"p1","playerFirstname":"Jane","playerMiddlename":"A","playerLastname":"Doe","playerJerseyNr":7},
            {"id":"p2","playerFirstname":"Alex","playerLastname":"Smith","playerJerseyNr":null},
            {"playerFirstname":"No ID"}
        ]}}""")
        val roster = penaltyRoster(team)
        assertEquals(2, roster.size)
        assertEquals("Jane A Doe · #7", penaltyPlayerLabel("p1", roster))
        assertEquals("Alex Smith", penaltyPlayerLabel("p2", roster))
        assertEquals("Unknown player (missing)", penaltyPlayerLabel("missing", roster))
        assertEquals("No player selected", penaltyPlayerLabel(null, roster))
        assertEquals("7", penaltyJerseyNumber("p1", roster))
        assertEquals("42", penaltyJerseyNumber("42", roster))
        assertTrue(penaltyRoster(null).isEmpty())
    }
}
