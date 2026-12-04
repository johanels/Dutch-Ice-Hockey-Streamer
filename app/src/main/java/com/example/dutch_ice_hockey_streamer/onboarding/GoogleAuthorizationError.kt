package com.example.dutch_ice_hockey_streamer.onboarding

import com.google.android.gms.common.api.CommonStatusCodes

internal fun googleAuthorizationError(statusCode: Int?, cancelled: Boolean): String {
    val message = when (statusCode) {
        CommonStatusCodes.CANCELED -> "Google authorization was cancelled. Retry or skip this step."
        CommonStatusCodes.DEVELOPER_ERROR -> "Google authorization is not configured for this build. Check the Android OAuth package name and signing SHA-1 in the correct Google Cloud project."
        CommonStatusCodes.NETWORK_ERROR -> "Could not reach Google. Check your internet connection and retry."
        CommonStatusCodes.TIMEOUT, CommonStatusCodes.INTERRUPTED ->
            "Google authorization was interrupted or timed out. Retry when your connection is stable."
        CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INVALID_ACCOUNT ->
            "Google requires account sign-in. Check the account in Android Settings, then reconnect."
        CommonStatusCodes.API_NOT_CONNECTED ->
            "Google authorization is unavailable. Check Google Play services and retry."
        else -> if (cancelled && statusCode == null) {
            "Google authorization closed without a result. Retry; if it repeats, check Google Play services, OAuth configuration, and test-user access."
        } else {
            "Google authorization failed. Check Google Play services, the Android OAuth package/signing SHA-1, consent configuration, and test-user access, then retry."
        }
    }
    return if (statusCode == null) message else "$message (Google status $statusCode)"
}
