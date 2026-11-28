package com.example.dutch_ice_hockey_streamer.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureFpsRangeTest {

    @Test
    fun `prefers a fixed range at exactly the target`() {
        val candidates = listOf(
            FpsRange(15, 30),
            FpsRange(30, 30),
            FpsRange(30, 60),
            FpsRange(60, 60)
        )

        assertEquals(FpsRange(30, 30), CaptureFpsRange.rank(candidates, 30))
    }

    @Test
    fun `prefers the lowest fixed range above the target over one below it`() {
        val candidates = listOf(FpsRange(24, 24), FpsRange(30, 30), FpsRange(60, 60))

        assertEquals(FpsRange(30, 30), CaptureFpsRange.rank(candidates, 30))
    }

    @Test
    fun `takes a fixed range above the target rather than one below`() {
        val candidates = listOf(FpsRange(15, 15), FpsRange(24, 24), FpsRange(60, 60))

        // The encoder is told the real cadence either way, so overshooting is better than dropping
        // frames the settings asked for.
        assertEquals(FpsRange(60, 60), CaptureFpsRange.rank(candidates, 30))
    }

    @Test
    fun `falls back to the highest fixed range below the target`() {
        val candidates = listOf(FpsRange(15, 15), FpsRange(24, 24))

        assertEquals(FpsRange(24, 24), CaptureFpsRange.rank(candidates, 30))
    }

    @Test
    fun `prefers a variable range whose floor is the target over a faster one`() {
        val candidates = listOf(FpsRange(30, 60), FpsRange(8, 30))

        assertEquals(FpsRange(30, 60), CaptureFpsRange.rank(candidates, 30))
    }

    @Test
    fun `prefers a floor at the target over a higher ceiling reached by dropping below it`() {
        val candidates = listOf(FpsRange(15, 60), FpsRange(30, 60))

        assertEquals(FpsRange(30, 60), CaptureFpsRange.rank(candidates, 30))
    }

    @Test
    fun `uses the highest ceiling when no range holds the target as a floor`() {
        val candidates = listOf(FpsRange(15, 30), FpsRange(20, 24))

        assertEquals(FpsRange(15, 30), CaptureFpsRange.rank(candidates, 30))
    }

    @Test
    fun `returns null when there is nothing to rank`() {
        assertNull(CaptureFpsRange.rank(emptyList(), 30))
        assertNull(CaptureFpsRange.rank(listOf(FpsRange(30, 30)), 0))
    }

    @Test
    fun `streaming prefers requested ceiling over a lower fixed rate`() {
        assertEquals(
            FpsRange(30, 60),
            CaptureFpsRange.streamingRange(listOf(FpsRange(30, 30), FpsRange(30, 60)), 60)
        )
    }

    @Test
    fun `streaming does not exceed a supported requested rate`() {
        assertEquals(
            FpsRange(15, 30),
            CaptureFpsRange.streamingRange(listOf(FpsRange(15, 30), FpsRange(30, 60)), 30)
        )
    }

    @Test
    fun `streaming chooses fixed 120fps when available`() {
        assertEquals(
            FpsRange(120, 120),
            CaptureFpsRange.streamingRange(listOf(FpsRange(30, 30), FpsRange(30, 120), FpsRange(120, 120)), 120)
        )
    }

    @Test
    fun `effective fps is the ceiling so the encoder matches the sensor`() {
        assertEquals(60, CaptureFpsRange.effectiveFps(60, 30))
        assertEquals(30, CaptureFpsRange.effectiveFps(30, 30))
    }

    @Test
    fun `effective fps falls back to the requested rate when nothing was selected`() {
        assertEquals(30, CaptureFpsRange.effectiveFps(null, 30))
        assertEquals(1, CaptureFpsRange.effectiveFps(null, 0))
        assertEquals(30, CaptureFpsRange.effectiveFps(0, 30))
    }
}