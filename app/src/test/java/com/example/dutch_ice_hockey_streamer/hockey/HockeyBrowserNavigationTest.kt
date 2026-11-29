package com.example.dutch_ice_hockey_streamer.hockey

import org.junit.Assert.*
import org.junit.Test

class HockeyBrowserNavigationTest {
    @Test fun backFromGamesPreservesDivisionsForAnotherSelection() {
        val divisions = listOf(HockeyChoice("one", "First"), HockeyChoice("two", "Second"))
        val current = HockeyDiscoveryState(
            loaded = true,
            level = 3,
            division = divisions.first(),
            divisions = divisions
        )
        val previous = current.browserBack()
        assertEquals(2, previous.level)
        assertTrue(previous.loaded)
        assertEquals(divisions, previous.divisions)
    }

    @Test fun backFromRestoredGameWithoutBrowsingHistoryReturnsToBrowserStart() {
        val previous = HockeyDiscoveryState(loaded = true, level = 4).browserBack()
        assertEquals(0, previous.level)
        assertFalse(previous.loaded)
    }

    @Test fun backDoesNotChangeStateWhileLoading() {
        val current = HockeyDiscoveryState(loaded = true, level = 3, loading = true)
        assertEquals(current, current.browserBack())
    }
}
