package com.example.dutch_ice_hockey_streamer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun youtubeRetryDelayMillis(attempt: Int): Long {
    require(attempt > 0)
    return (1L shl (attempt - 1).coerceAtMost(5)).coerceAtMost(30) * 1000
}

internal class YouTubeRetry(
    private val scope: CoroutineScope,
    private val delayMillis: (Int) -> Long = ::youtubeRetryDelayMillis
) {
    private var job: Job? = null
    private var attempts = 0

    fun schedule(onWaiting: (Int, Long) -> Unit, onRetry: () -> Unit) {
        if (job?.isActive == true) return
        val attempt = ++attempts
        val wait = delayMillis(attempt)
        onWaiting(attempt, wait)
        job = scope.launch {
            delay(wait)
            job = null
            onRetry()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        attempts = 0
    }
}
