package com.example.dutch_ice_hockey_streamer.onboarding

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SetupProgressTest {
    @Test fun progressRoundTripsWithoutCredentials() {
        val progress = SetupProgress(2, false, "channel", "Test channel", true)
        assertEquals(progress, SetupProgress.fromJson(progress.toJson()))
        assertEquals(setOf("version", "step", "completed", "channelId", "channelName", "useYouTube"),
            progress.toJson().keys().asSequence().toSet())
    }

    @Test fun defaultsAreSkippableAndDoNotEnableYouTube() {
        assertFalse(SetupProgress().completed)
        assertFalse(SetupProgress().useYouTube)
        assertEquals(0, SetupProgress().step)
        val complete = SetupProgress(step = 3, completed = true)
        assertEquals(complete, SetupProgress.fromJson(complete.toJson()))
    }

    @Test fun invalidProgressIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { SetupProgress(step = 4) }
        assertThrows(IllegalArgumentException::class.java) { SetupProgress(useYouTube = true) }
        assertThrows(IllegalArgumentException::class.java) {
            SetupProgress.fromJson(JSONObject("""{"version":99}"""))
        }
    }
}
