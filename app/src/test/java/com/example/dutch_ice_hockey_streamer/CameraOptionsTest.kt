package com.example.dutch_ice_hockey_streamer

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraOptionsTest {
    @Test
    fun switchableOptionsSkipAutoAndOrderPhysicalLensesByUse() {
        val options = listOf(
            camera("0", null, 22, "auto"),
            camera("0", "main", 22, "main"),
            camera("0", "ultra", 14, "ultra"),
            camera("0", "tele", 61, "tele"),
            camera("0", "periscope", 113, "periscope")
        )

        assertEquals(
            listOf("main", "ultra", "tele", "periscope"),
            options.switchableOptions().map { it.key.substringAfter('/') }
        )
    }

    @Test
    fun switchableOptionsRetainStandaloneLogicalCameras() {
        val camera = camera("0", null, 22, "standalone")

        assertEquals(listOf(camera), listOf(camera).switchableOptions())
    }

    private fun camera(
        logicalId: String,
        physicalId: String?,
        focalLength35mm: Int,
        label: String
    ) = CameraOption(
        logicalId = logicalId,
        physicalId = physicalId,
        lensFacing = androidx.camera.core.CameraSelector.LENS_FACING_BACK,
        focalLength35mm = focalLength35mm,
        megapixels = null,
        label = label
    )
}
