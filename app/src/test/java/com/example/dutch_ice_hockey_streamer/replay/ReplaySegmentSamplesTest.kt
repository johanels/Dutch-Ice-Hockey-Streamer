package com.example.dutch_ice_hockey_streamer.replay

import org.junit.Assert.*
import org.junit.Test

class ReplaySegmentSamplesTest {
    private fun sample(track: Int, pts: Long, key: Boolean = false) =
        ReplaySegmentSamples.Sample(track, pts, key, byteArrayOf(1))

    private fun valid() = listOf(
        sample(0, 20_000, true), sample(0, 40_000),
        sample(1, 0), sample(1, 21_333), sample(1, 42_667)
    )

    @Test fun computesSharedOriginAndCompleteAudioCoverage() {
        val batch = ReplaySegmentSamples(valid(), 60_000, 48_000, 10)
        assertEquals(20_000, batch.videoStartUs)
        assertEquals(0, batch.audioStartUs)
        assertEquals(64_001, batch.audioEndUs)
        assertEquals(0, batch.originUs)
    }

    @Test fun rejectsIncompleteOrNondecodableSegments() {
        assertThrows(IllegalArgumentException::class.java) {
            ReplaySegmentSamples(valid().drop(1), 60_000, 48_000, 10)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReplaySegmentSamples(valid().dropLast(1), 60_000, 48_000, 10)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReplaySegmentSamples(valid().filterNot { it.ptsUs == 21_333L }, 60_000, 48_000, 10)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReplaySegmentSamples(valid().reversed(), 60_000, 48_000, 10)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReplaySegmentSamples(valid().toMutableList().apply { add(4, sample(1, 21_334)) }, 60_000, 48_000, 10)
        }
    }

    @Test fun rejectsInvalidConfigurationAndMemoryBudget() {
        assertThrows(IllegalArgumentException::class.java) {
            ReplaySegmentSamples(valid(), 60_000, 48_000, 4)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReplaySegmentSamples(valid(), 60_000, 0, 10)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReplaySegmentSamples(valid(), 40_000, 48_000, 10)
        }
    }
}
