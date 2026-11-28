package com.example.dutch_ice_hockey_streamer.hockey

import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySource
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec

const val HOCKEY_INTERNAL_OVERLAY_ID = "internal-hockey"

fun hockeyOverlaySelection(graphic: HockeyGraphic?, external: List<OverlaySpec>): List<OverlaySpec> =
    if (graphic == null) external else external + listOf(
        OverlaySpec(
            id = HOCKEY_INTERNAL_OVERLAY_ID,
            zIndex = Int.MAX_VALUE,
            source = OverlaySource.Html("file:///android_asset/hockey.html", trustedLocalAsset = true)
        )
    )
