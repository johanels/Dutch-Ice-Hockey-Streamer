package com.example.dutch_ice_hockey_streamer

import org.junit.Assert.*
import org.junit.Test

class VideoCaptureProbeTest {
    @Test
    fun measuresSensorCadenceRatherThanCallbackTiming() {
        val stamps = (0..180).map { it * 16_666_667L }
        assertEquals(60.0, measuredCaptureFps(stamps), 0.01)
        assertEquals(30.0, measuredCaptureFps((0..90).map { it * 33_333_333L }), 0.01)
        assertEquals(0.0, measuredCaptureFps(emptyList()), 0.0)
    }

    @Test
    fun unverifiedRatesStayHiddenUntilTheMatchingConfigurationPasses() {
        val caps = VideoSettingsCapabilities(
            cameraKey = "0",
            frameRates = linkedMapOf("2160p" to listOf(30)),
            unverifiedFrameRates = mapOf("2160p" to listOf(60))
        )
        assertEquals(listOf(30), caps.withVerifiedRates("H264", emptySet()).frameRates["2160p"])
        assertEquals(listOf(30), caps.withVerifiedRates("H264", setOf(videoRateKey("1", "H264", "2160p", 60))).frameRates["2160p"])
        assertEquals(listOf(30), caps.withVerifiedRates("H264", setOf(videoRateKey("0", "H265", "2160p", 60))).frameRates["2160p"])
        val verified = caps.withVerifiedRates("H264", setOf(videoRateKey("0", "H264", "2160p", 60)))
        assertEquals(listOf(30, 60), verified.frameRates["2160p"])
        assertTrue(verified.unverifiedFrameRates["2160p"].orEmpty().isEmpty())
    }
}
