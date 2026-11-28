package com.example.dutch_ice_hockey_streamer.replay

import org.junit.Assert.assertThrows
import org.junit.Test

class ReplayRecordTest {
    private fun record() = ReplayRecord(
        captureId = "capture", capturedAtMs = 10, durationUs = 10_000_000,
        location = ReplayLocation.THIS_DEVICE, locationId = "local",
        localUri = "content://test/clip", saveStatus = ReplaySaveStatus.READY
    )

    @Test fun rejectsMissingReadyMediaAndOverflowingWindow() {
        assertThrows(IllegalArgumentException::class.java) { record().copy(localUri = null) }
        assertThrows(IllegalArgumentException::class.java) {
            record().copy(playbackOffsetUs = Long.MAX_VALUE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            record().copy(location = ReplayLocation.SECOND_PHONE, remoteClipId = null)
        }
    }
}
