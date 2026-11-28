package com.example.dutch_ice_hockey_streamer

import com.example.dutch_ice_hockey_streamer.pipeline.GpuPipeline
import org.junit.Assert.*
import org.junit.Test

class VideoSettingsCapabilitiesTest {
    private val capabilities = VideoSettingsCapabilities(
        frameRates = linkedMapOf("720p" to listOf(30, 60, 120), "1080p" to listOf(30, 60), "1440p" to listOf(30)),
        profiles = mapOf(
            ("1440p" to 30) to listOf("High Profile", "Medium Profile", "Low Profile"),
            ("1080p" to 60) to listOf("Medium Profile", "Low Profile")
        ),
        focusModes = listOf("Auto", "Manual"),
        whiteBalances = listOf("Auto", "Daylight"),
        antiFlickerModes = listOf("Disable", "50Hz", "60Hz"),
        exposureRange = -3..3
    )

    @Test
    fun defaultsUseHighestResolutionAndItsHighestFrameRate() {
        val settings = capabilities.normalize(AppSettings(videoSize = "", framerate = 0))
        assertEquals("1440p", settings.videoSize)
        assertEquals(30, settings.framerate)
        assertEquals("Auto", settings.focusMode)
        assertEquals("Auto", settings.whiteBalance)
        assertEquals("50Hz", settings.antiFlicker)
        assertEquals("High Profile", settings.encoderParameters)
        assertFalse(settings.electronicImageStabilization)
        assertFalse(settings.opticalImageStabilization)
    }

    @Test
    fun supportedSavedChoicesArePreserved() {
        val saved = AppSettings(videoSize = "720p", framerate = 60, focusMode = "Manual", whiteBalance = "Daylight")
        val actual = capabilities.normalize(saved)
        assertEquals("720p", actual.videoSize)
        assertEquals(60, actual.framerate)
        assertEquals("Manual", actual.focusMode)
        assertEquals("Daylight", actual.whiteBalance)
    }

    @Test
    fun unsupportedSavedChoicesAreReplaced() {
        val actual = capabilities.normalize(AppSettings(
            videoSize = "1080p", framerate = 25, focusMode = "Macro", whiteBalance = "Cloudy",
            antiFlicker = "Auto", encoderParameters = "Low Latency",
            electronicImageStabilization = true, opticalImageStabilization = true
        ))
        assertEquals(60, actual.framerate)
        assertEquals("Auto", actual.focusMode)
        assertEquals("Auto", actual.whiteBalance)
        assertEquals("50Hz", actual.antiFlicker)
        assertEquals("Medium Profile", actual.encoderParameters)
        assertFalse(actual.electronicImageStabilization)
        assertFalse(actual.opticalImageStabilization)
    }

    @Test
    fun stabilizationIsPreservedWhenSupported() {
        val actual = capabilities.copy(eis = true, ois = true).normalize(
            AppSettings(electronicImageStabilization = true, opticalImageStabilization = true)
        )
        assertTrue(actual.electronicImageStabilization)
        assertTrue(actual.opticalImageStabilization)
    }

    @Test
    fun resolutionAndFrameRateChoicesAreRestricted() {
        assertEquals(listOf("720p", "1080p", "1440p", "2160p"), VIDEO_RESOLUTIONS.keys.toList())
        assertEquals(listOf(30, 60, 120), capabilities.frameRates["720p"])
        assertEquals(listOf(30), capabilities.frameRates["1440p"])
        assertTrue(capabilities.encoderProfiles("2160p", 120).isEmpty())
    }

    @Test
    fun highestDeviceDefaultsInclude2160pAnd120fps() {
        val highest = capabilities.copy(
            frameRates = linkedMapOf("720p" to listOf(30, 60, 120), "2160p" to listOf(30, 60, 120))
        ).normalize(AppSettings(videoSize = "", framerate = 0))
        assertEquals("2160p", highest.videoSize)
        assertEquals(120, highest.framerate)
    }

    @Test
    fun frameRatesRespectCameraDurationAndEncoderLimits() {
        assertEquals(listOf(30, 60, 120), supportedStreamingFrameRates(setOf(24, 30, 60, 120, 240), 8_333_333L) { true })
        assertEquals(listOf(30, 60), supportedStreamingFrameRates(setOf(30, 60, 120), 16_666_667L) { true })
        assertEquals(listOf(30), supportedStreamingFrameRates(setOf(30, 60, 120), 33_333_333L) { true })
        assertEquals(listOf(30, 60), supportedStreamingFrameRates(setOf(30, 60, 120), 8_333_333L) { it <= 60 })
        assertEquals(emptyList<Int>(), supportedStreamingFrameRates(setOf(24, 25, 50), 0L) { true })
    }

    @Test
    fun exposureStaysWithinDeviceRange() {
        assertEquals(3, capabilities.normalize(AppSettings(exposureCompensation = 5)).exposureCompensation)
        assertEquals(-3, capabilities.normalize(AppSettings(exposureCompensation = -5)).exposureCompensation)
        assertEquals(2, capabilities.normalize(AppSettings(exposureCompensation = 2)).exposureCompensation)
    }

    @Test
    fun outputSupports1440p() {
        val settings = AppSettings(videoSize = "1440p")
        assertEquals(2560 to 1440, GpuPipeline.outputSize(settings))
        assertEquals(12_000_000, GpuPipeline.videoBitrateFor(settings))
    }
}
