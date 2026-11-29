package com.example.dutch_ice_hockey_streamer.hockey

import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySource
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec

const val HOCKEY_INTERNAL_OVERLAY_ID = "internal-hockey"

fun hockeyOverlaySelection(
    graphic: HockeyGraphic?,
    external: List<OverlaySpec>,
    builtInEnabled: Boolean = true,
    builtInLevel: Int = Int.MAX_VALUE
): List<OverlaySpec> =
    if (graphic == null || !builtInEnabled) external else external + listOf(
        OverlaySpec(
            id = HOCKEY_INTERNAL_OVERLAY_ID,
            zIndex = builtInLevel,
            source = OverlaySource.Html("file:///android_asset/hockey.html", trustedLocalAsset = true)
        )
    )
