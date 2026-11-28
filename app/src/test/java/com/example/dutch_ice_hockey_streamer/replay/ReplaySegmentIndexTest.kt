package com.example.dutch_ice_hockey_streamer.replay

import org.junit.Assert.*
import org.junit.Test

class ReplaySegmentIndexTest {
    private fun segment(index: Int, bytes: Long = 100) = ReplaySegmentIndex.Segment(
        id = "$index", startUs = index * 2_000_000L, endUs = (index + 1) * 2_000_000L,
        audioStartUs = (index * 2_000_000L - 30_000).coerceAtLeast(0),
        audioEndUs = (index + 1) * 2_000_000L + 30_000, bytes = bytes
    )

    @Test fun selectionKeepsKeyframeAndOverlappingAudioPreroll() {
        val index = ReplaySegmentIndex(maxBytes = 10_000)
        repeat(8) { index.add(segment(it)) }
        val lease = requireNotNull(index.pin(15_000_000))
        assertEquals(listOf("2", "3", "4", "5", "6", "7"), lease.selection.segments.map { it.id })
        assertEquals(5_000_000, lease.selection.cutoffUs)
        assertEquals(3_970_000, lease.selection.originUs)
        assertEquals(1_030_000, lease.selection.playbackOffsetUs)
        assertEquals(10_000_000, lease.selection.durationUs)
        lease.close()
    }

    @Test fun missingAudioAtCutoffFallsBackToEarlierKeyframe() {
        val index = ReplaySegmentIndex(maxBytes = 10_000)
        repeat(8) {
            val segment = segment(it)
            index.add(if (it == 2) segment.copy(audioStartUs = segment.startUs + 1_100_000) else segment)
        }
        // Audio coverage has a real gap, so adding a preceding keyframe cannot hide it.
        assertNull(index.pin(15_000_000))
    }

    @Test fun precedingSegmentSuppliesAudioCrossingCutoff() {
        val index = ReplaySegmentIndex(maxBytes = 10_000)
        repeat(8) {
            val segment = segment(it)
            index.add(when (it) {
                1 -> segment.copy(audioEndUs = 5_200_000)
                2 -> segment.copy(audioStartUs = 5_100_000)
                else -> segment
            })
        }
        val lease = requireNotNull(index.pin(15_000_000))
        assertEquals("1", lease.selection.segments.first().id)
        assertEquals(3_030_000, lease.selection.playbackOffsetUs)
        lease.close()
    }

    @Test fun rejectsIncompleteAndDiscontinuousWindows() {
        val index = ReplaySegmentIndex(maxBytes = 10_000)
        repeat(3) { index.add(segment(it)) }
        index.add(segment(4))
        repeat(3) { index.add(segment(it + 5)) }
        assertNull(index.pin(15_000_000))
        assertNull(index.pin(9_000_000))
        assertNull(index.pin(17_000_000))
    }

    @Test fun pinsProtectFilesAndFailedDeletionIsStillAccounted() {
        val index = ReplaySegmentIndex(windowUs = 10_000_000, maxBytes = 10_000)
        repeat(8) { index.add(segment(it)) }
        val first = requireNotNull(index.pin(10_000_000))
        val second = requireNotNull(index.pin(10_000_000))
        assertNull(index.pin(10_000_000))
        assertEquals(emptyList<String>(), index.reserveExpired(20_000_000).map { it.id })
        first.close()
        assertTrue(index.reserveExpired(20_000_000).isEmpty())
        second.close()
        second.close()
        val reserved = index.reserveExpired(20_000_000)
        assertEquals(listOf("0", "1", "2", "3"), reserved.map { it.id })
        assertNull(index.pin(10_000_000))
        index.finishEviction("0", deleted = false)
        assertEquals(800, index.storedBytes())
        assertEquals(listOf("0"), index.reserveExpired(20_000_000).map { it.id })
        index.finishEviction("0", deleted = true)
        assertEquals(700, index.storedBytes())
        reserved.drop(1).forEach { index.finishEviction(it.id, deleted = true) }
        assertEquals(400, index.storedBytes())
    }

    @Test fun invalidSettingsAndCapacityAreRejectedWithoutEvictingPinnedData() {
        assertThrows(IllegalArgumentException::class.java) {
            ReplaySegmentIndex(windowUs = 9, durationUs = 10, maxBytes = 100)
        }
        val index = ReplaySegmentIndex(maxBytes = 600, maxSegments = 6)
        repeat(6) { index.add(segment(it)) }
        val lease = requireNotNull(index.pin(12_000_000))
        assertThrows(IllegalStateException::class.java) { index.add(segment(6)) }
        assertEquals(600, index.storedBytes())
        assertEquals(5, lease.selection.segments.size)
        lease.close()
    }

    @Test fun rejectsDuplicateIdsAndOverlappingSegments() {
        val index = ReplaySegmentIndex(maxBytes = 1000)
        index.add(segment(0))
        assertThrows(IllegalArgumentException::class.java) {
            index.add(segment(1).copy(id = "0"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            index.add(segment(1).copy(startUs = 1_000_000))
        }
        assertEquals(100, index.storedBytes())
    }
}
