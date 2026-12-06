package com.example.dutch_ice_hockey_streamer.onboarding

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SetupProgressTest {
    @Test fun progressRoundTripsWithoutCredentials() {
        val progress = SetupProgress(2, false, "channel", "Test channel", true)
        assertEquals(progress, SetupProgress.fromJson(progress.toJson()))
        assertEquals(setOf("version", "step", "completed", "channelId", "channelName", "useYouTube", "madeForKids",
            "recovery", "authorizationMode"),
            progress.toJson().keys().asSequence().toSet())
    }

    @Test fun legacyProgressDefaultsAudienceToNotMadeForKids() {
        val old = JSONObject("""{"version":1,"step":0,"completed":false,"channelId":"","channelName":"","useYouTube":false}""")
        assertFalse(SetupProgress.fromJson(old).madeForKids)
        assertEquals(SetupAuthorizationMode.NATIVE, SetupProgress.fromJson(old).authorizationMode)
        assertTrue(SetupProgress.fromJson(SetupProgress(madeForKids = true).toJson()).madeForKids)
    }

    @Test fun browserAuthorizationModeRoundTrips() {
        val progress = SetupProgress(authorizationMode = SetupAuthorizationMode.BROWSER)
        assertEquals(SetupAuthorizationMode.BROWSER, SetupProgress.fromJson(progress.toJson()).authorizationMode)
    }

    @Test fun recoveryIdentifiersRoundTripWithoutCredentials() {
        val progress = SetupProgress(recovery = BroadcastRecovery("channel", "broadcast", "stream", "game.log"))
        assertEquals(progress, SetupProgress.fromJson(progress.toJson()))
        assertNull(BroadcastRecovery.fromJson(JSONObject("""{"channelId":"c","broadcastId":"b","streamId":"s"}""")).gameLogName)
        assertThrows(IllegalArgumentException::class.java) { BroadcastRecovery("", "broadcast", "stream") }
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
