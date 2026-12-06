package com.example.dutch_ice_hockey_streamer.onboarding

import org.junit.Assert.*
import org.junit.Test

class TokenRefreshDeadlineTest {
    @Test fun refreshesOneMinuteBeforeExpiryOrImmediatelyForShortTokens() {
        assertEquals(3_541_000L, tokenRefreshDeadline(1_000, 3_600))
        assertEquals(1_000L, tokenRefreshDeadline(1_000, 30))
    }

    @Test fun rejectsInvalidExpiryAndAvoidsOverflow() {
        assertThrows(IllegalArgumentException::class.java) { tokenRefreshDeadline(0, 0) }
        assertEquals(Long.MAX_VALUE, tokenRefreshDeadline(Long.MAX_VALUE - 10, 3_600))
    }
}
