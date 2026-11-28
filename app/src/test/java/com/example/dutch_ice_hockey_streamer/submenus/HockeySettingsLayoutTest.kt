package com.example.dutch_ice_hockey_streamer.submenus

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Test

class HockeySettingsLayoutTest {
    @Test fun columnsFollowScreenOrientation() {
        assertEquals(2, hockeySettingsColumns(Configuration.ORIENTATION_LANDSCAPE))
        assertEquals(1, hockeySettingsColumns(Configuration.ORIENTATION_PORTRAIT))
        assertEquals(1, hockeySettingsColumns(Configuration.ORIENTATION_UNDEFINED))
    }
}
