package com.example.dutch_ice_hockey_streamer.onboarding

import com.google.android.gms.common.api.CommonStatusCodes
import org.junit.Assert.*
import org.junit.Test

class GoogleAuthorizationErrorTest {
    @Test fun providerFailureTakesPrecedenceOverActivityCancellation() {
        val error = googleAuthorizationError(CommonStatusCodes.DEVELOPER_ERROR, cancelled = true)
        assertTrue(error.contains("SHA-1"))
        assertTrue(error.contains("Google status 10"))
        assertFalse(error.contains("cancelled"))
    }

    @Test fun onlyExplicitGoogleCancellationIsDescribedAsCancelled() {
        assertTrue(googleAuthorizationError(CommonStatusCodes.CANCELED, true).contains("cancelled"))
        assertFalse(googleAuthorizationError(null, true).contains("was cancelled"))
        assertTrue(googleAuthorizationError(null, true).contains("without a result"))
    }

    @Test fun statusesHaveActionableMessagesWithoutProviderText() {
        for ((status, expected) in listOf(
            CommonStatusCodes.NETWORK_ERROR to "internet",
            CommonStatusCodes.TIMEOUT to "timed out",
            CommonStatusCodes.INTERRUPTED to "interrupted",
            CommonStatusCodes.SIGN_IN_REQUIRED to "Android Settings",
            CommonStatusCodes.INVALID_ACCOUNT to "Android Settings",
            CommonStatusCodes.API_NOT_CONNECTED to "Google Play services",
            99999 to "test-user"
        )) {
            val error = googleAuthorizationError(status, false)
            assertTrue(error, error.contains(expected))
            assertTrue(error.contains("Google status $status"))
        }
    }
}
