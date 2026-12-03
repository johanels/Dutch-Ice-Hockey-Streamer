package com.example.dutch_ice_hockey_streamer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class YouTubeRetryTest {
    @Test fun retriesBackOffAndCancellationPreventsAnotherAttempt() = runBlocking {
        val attempts = mutableListOf<Int>()
        val ran = CompletableDeferred<Unit>()
        val retry = YouTubeRetry(this) { 20L }
        retry.schedule({ attempt, _ -> attempts += attempt }) {
            retry.schedule({ attempt, _ -> attempts += attempt }) { ran.complete(Unit) }
        }
        retry.schedule({ _, _ -> fail("Duplicate retry scheduled") }, { fail("Unexpected retry") })
        ran.await()
        assertEquals(listOf(1, 2), attempts)
        retry.schedule({ attempt, _ -> attempts += attempt }, { fail("Cancelled retry ran") })
        retry.cancel()
        delay(40)
        retry.schedule({ attempt, _ -> attempts += attempt }, {})
        assertEquals(listOf(1, 2, 3, 1), attempts)
        retry.cancel()
    }

    @Test fun defaultBackoffCapsAtThirtySeconds() {
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L),
            (1..7).map(::youtubeRetryDelayMillis))
    }

    @Test fun retryRequiresPositiveAttempt() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            youtubeRetryDelayMillis(0)
        }
    }
}
