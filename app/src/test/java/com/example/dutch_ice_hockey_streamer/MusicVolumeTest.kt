package com.example.dutch_ice_hockey_streamer

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicVolumeTest {
    @Test
    fun scalesSignedPcmToEightyPercent() {
        assertEquals(0, MusicVolume.scale(0))
        assertEquals(8_000, MusicVolume.scale(10_000))
        assertEquals(-8_000, MusicVolume.scale(-10_000))
        assertEquals(26_214, MusicVolume.scale(Short.MAX_VALUE))
        assertEquals(-26_214, MusicVolume.scale(Short.MIN_VALUE))
        assertEquals(0.8f, MusicVolume.LEVEL, 0f)
    }
}
