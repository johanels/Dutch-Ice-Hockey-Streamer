package com.example.dutch_ice_hockey_streamer.hockey

import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySource
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec
import org.junit.Assert.*
import org.junit.Test

class HockeyOverlaySelectionTest {
    @Test fun internalGraphicKeepsExternalLayers() {
        val layers = listOf(
            OverlaySpec("first", 1, OverlaySource.Html("https://example.test/first")),
            OverlaySpec("second", 2, OverlaySource.Html("https://example.test/second", pageScript = "observer"))
        )
        val original = layers.toList()
        HockeyGraphic.entries.forEach { graphic ->
            val result = hockeyOverlaySelection(graphic, layers)
            assertEquals(original, result.dropLast(1))
            val selected = result.last()
            assertEquals(HOCKEY_INTERNAL_OVERLAY_ID, selected.id)
            assertEquals(Int.MAX_VALUE, selected.zIndex)
            val source = selected.source as OverlaySource.Html
            assertEquals("file:///android_asset/hockey.html", source.url)
            assertTrue(source.trustedLocalAsset)
        }
        val configurable = hockeyOverlaySelection(HockeyGraphic.START, layers, builtInLevel = 7)
        assertEquals(7, configurable.last().zIndex)
        assertEquals(original, hockeyOverlaySelection(HockeyGraphic.START, layers, builtInEnabled = false))
        assertEquals(original, layers)
        assertEquals(original, hockeyOverlaySelection(null, layers))
        assertTrue(hockeyOverlaySelection(null, emptyList()).isEmpty())
    }
}
