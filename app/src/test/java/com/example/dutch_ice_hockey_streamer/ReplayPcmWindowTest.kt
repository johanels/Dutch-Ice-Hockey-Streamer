package com.example.dutch_ice_hockey_streamer

import com.example.dutch_ice_hockey_streamer.pipeline.ReplayPcmWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplayPcmWindowTest {
    @Test fun discardsKeyframePrerollAudio() {
        assertNull(ReplayPcmWindow.trim(0, 0, 1024, 48000, 500_000, 10_500_000))
    }

    @Test fun trimsAudioAtBothWindowBoundaries() {
        val first = requireNotNull(ReplayPcmWindow.trim(490_000, 0, 1024, 48000, 500_000, 10_500_000))
        assertEquals(480, first.firstFrame)
        assertEquals(544, first.frameCount)
        assertEquals(0, first.relativeUs)
        val last = requireNotNull(ReplayPcmWindow.trim(490_000, 480000, 1024, 48000, 500_000, 10_500_000))
        assertEquals(480, last.frameCount)
    }

    @Test fun selectsExactlyTenSecondsOfPcmSamples() {
        for (rate in listOf(16000, 44100, 48000)) {
            val start = 543_210L
            var count = 0
            var frame = 0L
            while (frame * 1_000_000 / rate < start + 10_000_000) {
                count += ReplayPcmWindow.trim(0, frame, 1024, rate, start, start + 10_000_000)?.frameCount ?: 0
                frame += 1024
            }

            assertEquals("rate=$rate", rate * 10, count)
        }
    }

    @Test fun usesTheDecodedSampleClockRatherThanRoundedPacketTimestamps() {
        val firstPts = 8_984L
        val start = 30_317L
        val rate = 48_000
        var delivered = 0
        var decoded = 0L
        while (decoded < rate * 11) {
            delivered += ReplayPcmWindow.trim(firstPts, decoded, 1024, rate, start, start + 10_000_000)
                ?.frameCount ?: 0
            decoded += 1024
        }
        assertEquals(480_000, delivered)
    }
}
