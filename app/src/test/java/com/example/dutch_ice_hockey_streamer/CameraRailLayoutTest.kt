package com.example.dutch_ice_hockey_streamer

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraRailLayoutTest {
    @Test
    fun rowsFillAvailableHeightWithAndWithoutGameControls() {
        assertEquals(52.dp, cameraRailActionHeight(300.dp, hasActiveGame = false))
        assertEquals(40.dp, cameraRailActionHeight(330.dp, hasActiveGame = true))
        assertEquals(72.dp, cameraRailActionHeight(400.dp, hasActiveGame = false))
    }

    @Test
    fun shortRailsKeepMinimumHeightAndReserveSpaceForPinnedActions() {
        assertEquals(26.dp, cameraRailActionHeight(180.dp, hasActiveGame = true))
        assertEquals(12.dp, cameraRailActionHeight(60.dp, hasActiveGame = true))
        assertEquals(0.dp, cameraRailActionHeight(0.dp, hasActiveGame = false))
    }
}
