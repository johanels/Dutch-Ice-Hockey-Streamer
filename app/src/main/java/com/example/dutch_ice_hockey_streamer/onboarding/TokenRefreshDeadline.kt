package com.example.dutch_ice_hockey_streamer.onboarding

internal fun tokenRefreshDeadline(nowMillis: Long, expiresInSeconds: Long): Long {
    require(nowMillis >= 0 && expiresInSeconds > 0 && expiresInSeconds <= Long.MAX_VALUE / 1000)
    val delay = (expiresInSeconds * 1000 - 60_000).coerceAtLeast(0)
    return if (delay > Long.MAX_VALUE - nowMillis) Long.MAX_VALUE else nowMillis + delay
}
