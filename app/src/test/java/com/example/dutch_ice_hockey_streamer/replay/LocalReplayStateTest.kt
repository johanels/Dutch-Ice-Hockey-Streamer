package com.example.dutch_ice_hockey_streamer.replay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalReplayStateTest {
    @Test fun savingRequiresAnEnabledCompleteWindowAndNoOutstandingSave() {
        val ready = LocalReplayState(enabled = true, bufferedUs = 10_000_000, libraryReady = true)
        assertTrue(ready.ready)
        assertFalse(ready.copy(enabled = false).ready)
        assertFalse(ready.copy(bufferedUs = 9_999_999).ready)
        assertFalse(ready.copy(libraryReady = false).ready)
        assertFalse(ready.copy(saving = true).ready)
        assertTrue(ready.copy(preparing = true).ready)
    }
}
