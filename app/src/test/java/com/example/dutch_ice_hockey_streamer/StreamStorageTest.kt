package com.example.dutch_ice_hockey_streamer

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class StreamStorageTest {
    @Test fun createsRequestedMatchLayoutAndFilenames() {
        val session = StreamStorageSession(
            StreamMatch("Tilburg Trappers", "HYS The Hague"),
            LocalDateTime.of(2026, 12, 3, 9, 8, 7),
            "game-session.log"
        )

        assertEquals(
            "Streams/20261203 - Tilburg Trappers vs HYS The Hague",
            session.matchDirectory
        )
        assertEquals(
            "Movies/Streams/20261203 - Tilburg Trappers vs HYS The Hague/Recording",
            session.mediaPath("Recording")
        )
        assertEquals(
            "Pictures/Streams/20261203 - Tilburg Trappers vs HYS The Hague/Screenshots",
            session.imagePath("Screenshots")
        )
        assertEquals("261203090807.mp4", session.recordingName(session.startedAt))
        assertEquals("261203090807.log", session.logName())
        assertEquals("game-session.log", session.gameLogName)
        assertEquals("20261203090807.mp4", session.replayName(session.startedAt))
        assertEquals("20261203090807.png", session.screenshotName("png", session.startedAt))
    }

    @Test fun keepsTeamNamesInsideOneDirectory() {
        val session = StreamStorageSession(
            StreamMatch("Home/Team", "Away\\Team"),
            LocalDateTime.of(2026, 12, 3, 0, 0)
        )

        assertEquals(
            "Streams/20261203 - Home_Team vs Away_Team",
            session.matchDirectory
        )
    }
}
