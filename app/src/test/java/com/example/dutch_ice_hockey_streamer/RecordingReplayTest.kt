package com.example.dutch_ice_hockey_streamer

import org.junit.Assert.*
import org.junit.Test

class RecordingReplayTest {
    @Test fun optionalReplayFailureIsReportedWithoutClaimingReplayStarted() {
        var message: String? = null
        assertFalse(startOptionalReplayForRecording(true, { "encoder unavailable" }) { message = it })
        assertEquals("Recording started, but local replay could not start: encoder unavailable", message)
    }

    @Test fun existingReplayIsNotStartedOrOwnedByRecording() {
        assertFalse(startOptionalReplayForRecording(false, { error("must not start") }, { error(it) }))
        assertTrue(startOptionalReplayForRecording(true, { null }, { error(it) }))
    }
}
