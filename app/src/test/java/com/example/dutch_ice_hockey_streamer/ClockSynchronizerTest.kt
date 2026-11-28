package com.example.dutch_ice_hockey_streamer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.time.Duration.Companion.milliseconds

class ClockSynchronizerTest {
    private val uid = "bb08e529-0c63-4e6a-b867-7a57e80b7581"
    private val target = ClockTarget("https://overlay.example:8443", uid)

    private data class Call(
        val target: ClockTarget,
        val muted: Boolean,
        val result: CompletableDeferred<ClockReply> = CompletableDeferred()
    )

    private class Fake : ClockTransport {
        val calls = Channel<Call>(Channel.UNLIMITED)
        override suspend fun send(target: ClockTarget, microphoneMuted: Boolean): ClockReply {
            val call = Call(target, microphoneMuted)
            calls.send(call)
            return call.result.await()
        }
        suspend fun next() = withTimeout(2_000.milliseconds) { calls.receive() }
    }

    private fun CoroutineScope.sync(fake: Fake, retries: List<Long> = emptyList()) =
        ClockSynchronizer(this, fake, retries)

    private suspend fun success(sync: ClockSynchronizer, call: Call) {
        call.result.complete(ClockReply(200, "OK", !call.muted))
        withTimeout(2_000.milliseconds) {
            sync.status.first { it.message == if (call.muted) "Clock paused" else "Clock running" }
        }
    }

    @Test fun usesOnlyPublicWebUidAndConfiguredOrigin() {
        assertEquals(target, ClockTarget.fromOverlayUrl("${target.origin}/overlay/$uid?theme=x"))
        assertEquals("${target.origin}/api/v1/overlay/$uid/ice-hockey/clock", target.endpoint)
        for (url in listOf("about:blank", "https://overlay.example/overlay/firebase-id",
            "https://overlay.example/overlay/channel-id", "https://overlay.example/profile/$uid",
            "https://user:password@overlay.example/overlay/$uid",
            "https://overlay.example/overlay/$uid/extra")) {
            assertNull(url, ClockTarget.fromOverlayUrl(url))
        }
    }

    @Test fun exactKnownEligibilityAndUnknownTypeDelegatesToServer() {
        val url = "${target.origin}/overlay/$uid"
        assertNotNull(ClockTarget.fromOverlayUrl(url))
        assertNotNull(ClockTarget.fromOverlayUrl(url, "scoreboardfull"))
        for (type in listOf("scoreboardfullevents", "ScoreboardFull", "scoreboard", "")) {
            assertNull(ClockTarget.fromOverlayUrl(url, type))
        }

    }

    @Test fun selectedUrlLayerUsesItsUidAndHonorsDisabledAndUnrelatedOverlays() {
        val overlay = OverlayItemConfig(OVERLAY_TYPE_URL, "${target.origin}/overlay/$uid", 1)
        val chat = OverlayItemConfig(OVERLAY_TYPE_SOCIAL_STREAM_NINJA, uid, 2)
        assertEquals(target, listOf(overlay, chat).clockTarget())
        assertNull(listOf(overlay.copy(enabled = false), chat).clockTarget())
        assertNull(listOf(chat).clockTarget())
        assertNull(emptyList<OverlayItemConfig>().clockTarget())
        assertNull(listOf(overlay, overlay.copy(content = "https://other.example/chat", level = 3))
            .clockTarget())
    }

    /** Launch state: target loaded and mute state restored, neither of which sends. */
    private suspend fun ready(sync: ClockSynchronizer, fake: Fake, restoredMuted: Boolean = false) {
        sync.setTarget(target)
        sync.setMicrophoneMuted(restoredMuted)
        delay(20.milliseconds)
        assertTrue("Launch must not send", fake.calls.isEmpty)
    }

    @Test fun launchNeverSendsButEveryButtonPressDoesWithoutStreaming() = runBlocking {
        val fake = Fake()
        val sync = sync(fake)
        try {
            ready(sync, fake, restoredMuted = true)
            assertEquals("Clock sync ready", sync.status.value.message)
            sync.setMicrophoneMuted(false, userAction = true)
            val unmute = fake.next()
            assertEquals(target, unmute.target)
            assertFalse(unmute.muted)
            success(sync, unmute)
            sync.setMicrophoneMuted(true, userAction = true)
            val mute = fake.next()
            assertTrue(mute.muted)
            success(sync, mute)
            // The settings echo of the same press must not send again.
            sync.setMicrophoneMuted(true)
            delay(20.milliseconds)
            assertTrue(fake.calls.isEmpty)
            assertEquals("Clock paused", sync.status.value.message)
        } finally { sync.close() }
    }

    @Test fun overlayUrlChangeSendsCurrentStateButRemovalStopsSending() = runBlocking {
        val fake = Fake()
        val sync = sync(fake)
        try {
            ready(sync, fake, restoredMuted = true)
            val other = target.copy(uid = "11111111-1111-4111-8111-111111111111")
            sync.setTarget(other)
            val changed = fake.next()
            assertEquals(other, changed.target)
            assertTrue(changed.muted)
            success(sync, changed)
            sync.setTarget(other)
            sync.setTarget(null)
            sync.setMicrophoneMuted(false, userAction = true)
            delay(20.milliseconds)
            assertTrue(fake.calls.isEmpty)
            assertEquals("Clock sync inactive", sync.status.value.message)
            sync.setTarget(target)
            val reenabled = fake.next()
            assertEquals(target, reenabled.target)
            assertFalse(reenabled.muted)
            success(sync, reenabled)
        } finally { sync.close() }
    }

    @Test fun noOverlayAtLaunchNeverSends() = runBlocking {
        val fake = Fake()
        val sync = sync(fake)
        try {
            sync.setTarget(null)
            sync.setMicrophoneMuted(true, userAction = true)
            sync.setMicrophoneMuted(false, userAction = true)
            delay(20.milliseconds)
            assertTrue(fake.calls.isEmpty)
            assertEquals("Clock sync inactive", sync.status.value.message)
        } finally { sync.close() }
    }

    @Test fun suppressionCancelsRetriesAndRequiresFreshUserActionAfterResume() = runBlocking {
        val fake = Fake()
        val sync = sync(fake, listOf(10))
        try {
            ready(sync, fake)
            sync.setMicrophoneMuted(true, userAction = true)
            val first = fake.next()
            sync.setSuppressed(true)
            first.result.complete(ClockReply(500, "server failure"))
            delay(40.milliseconds)
            assertTrue(fake.calls.isEmpty)

            sync.setMicrophoneMuted(false, userAction = true)
            sync.setTarget(target.copy(uid = "11111111-1111-4111-8111-111111111111"))
            delay(20.milliseconds)
            assertTrue(fake.calls.isEmpty)

            sync.setSuppressed(false)
            delay(20.milliseconds)
            assertTrue(fake.calls.isEmpty)
            sync.setMicrophoneMuted(true, userAction = true)
            val fresh = fake.next()
            assertTrue(fresh.muted)
            success(sync, fresh)
        } finally { sync.close() }
    }

    @Test fun rapidChangesSerializeAndCoalesceToLatestStop() = runBlocking {
        val fake = Fake()
        val sync = sync(fake)
        try {
            ready(sync, fake)
            sync.setMicrophoneMuted(true, userAction = true)
            val sent = fake.next()
            sync.setMicrophoneMuted(false, userAction = true)
            sync.setMicrophoneMuted(true, userAction = true)
            sync.setMicrophoneMuted(false, userAction = true)
            sync.setMicrophoneMuted(true, userAction = true)
            assertTrue(fake.calls.isEmpty)
            sent.result.complete(ClockReply(200, "OK", false))
            val latest = fake.next()
            assertTrue(latest.muted)
            assertEquals("Clock sync pending", sync.status.value.message)
            success(sync, latest)
            delay(20.milliseconds)
            assertTrue(fake.calls.isEmpty)
        } finally { sync.close() }
    }

    @Test fun staleResponsesCannotChangeStatusOrReplayTransitions() = runBlocking {
        val fake = Fake()
        val sync = sync(fake, listOf(10))
        try {
            ready(sync, fake)
            sync.setMicrophoneMuted(true, userAction = true)
            val old = fake.next()
            val newTarget = target.copy(uid = "11111111-1111-4111-8111-111111111111")
            sync.setTarget(newTarget)
            old.result.complete(ClockReply(409, "Old game exhausted"))
            val current = fake.next()
            assertEquals(newTarget, current.target)
            assertTrue(current.muted)
            assertEquals("Clock sync pending", sync.status.value.message)
            success(sync, current)
            sync.setMicrophoneMuted(false, userAction = true)
            val stale = fake.next()
            sync.setTarget(null)
            stale.result.complete(ClockReply(500, "Failure"))
            delay(30.milliseconds)
            assertTrue(fake.calls.isEmpty)
            assertEquals("Clock sync inactive", sync.status.value.message)
        } finally { sync.close() }
    }

    @Test fun unavailableAndInvalidPayloadDoNotRetryButNextPressReevaluates() = runBlocking {
        for (code in listOf(404, 409, 422, 302, 200)) {
            val fake = Fake()
            val sync = sync(fake, listOf(5))
            try {
                ready(sync, fake)
                sync.setMicrophoneMuted(true, userAction = true)
                fake.next().result.complete(ClockReply(code, "Specific error"))
                withTimeout(2_000.milliseconds) { sync.status.first { it.failed } }
                assertTrue(sync.status.value.message.contains("Specific error"))
                delay(20.milliseconds)
                assertTrue(fake.calls.isEmpty)
                sync.setMicrophoneMuted(false, userAction = true)
                success(sync, fake.next())
            } finally { sync.close() }
        }
    }

    @Test fun networkTimeoutAndServerFailuresHaveBoundedRetries() = runBlocking {
        for (failure in listOf(IOException("Offline"), SocketTimeoutException("Timeout"))) {
            val fake = Fake()
            val sync = sync(fake, listOf(5, 5))
            try {
                ready(sync, fake)
                sync.setMicrophoneMuted(true, userAction = true)
                fake.next().result.completeExceptionally(failure)
                withTimeout(2_000.milliseconds) { sync.status.first { it.failed } }
                assertTrue(sync.status.value.message.contains(failure.message!!))
                fake.next().result.complete(ClockReply(503, "Unavailable"))
                fake.next().result.complete(ClockReply(500, "Unavailable"))
                delay(30.milliseconds)
                assertTrue(fake.calls.isEmpty)
                assertTrue(sync.status.value.failed)
            } finally { sync.close() }
        }
    }

    @Test fun rateLimitHonorsRetryAfterEvenWhenDesiredStateChanges() = runBlocking {
        val fake = Fake()
        val sync = sync(fake, listOf(1))
        try {
            ready(sync, fake, restoredMuted = true)
            sync.setMicrophoneMuted(false, userAction = true)
            fake.next().result.complete(ClockReply(429, "Slow down", retryAfterMillis = 180))
            withTimeout(2_000.milliseconds) { sync.status.first { it.failed } }
            sync.setMicrophoneMuted(true, userAction = true)
            delay(60.milliseconds)
            assertTrue(fake.calls.isEmpty)
            val retry = fake.next()
            assertTrue(retry.muted)
            success(sync, retry)
        } finally { sync.close() }
    }

    @Test fun retriesUseOnlyLatestStateAndRestoredStateCancelsThem() = runBlocking {
        val fake = Fake()
        val sync = sync(fake, listOf(100))
        try {
            ready(sync, fake)
            sync.setMicrophoneMuted(true, userAction = true)
            fake.next().result.complete(ClockReply(500, "Failure"))
            withTimeout(2_000.milliseconds) { sync.status.first { it.failed } }
            sync.setMicrophoneMuted(false, userAction = true)
            val latest = fake.next()
            assertFalse(latest.muted)
            latest.result.complete(ClockReply(500, "Failure"))
            withTimeout(2_000.milliseconds) { sync.status.first { it.failed } }
            // A non-user change (restored settings) must cancel a retry of an outdated state.
            sync.setMicrophoneMuted(true)
            delay(140.milliseconds)
            assertTrue(fake.calls.isEmpty)
        } finally { sync.close() }
    }

    @Test fun closeAndOwningScopeCancellationStopEverything() = runBlocking {
        val fake = Fake()
        val lifecycle = SupervisorJob(coroutineContext[kotlinx.coroutines.Job])
        val scope = CoroutineScope(coroutineContext + lifecycle)
        val sync = scope.sync(fake, listOf(150))
        try {
            ready(sync, fake)
            sync.setMicrophoneMuted(true, userAction = true)
            fake.next().result.complete(ClockReply(503, "Offline"))
            withTimeout(2_000.milliseconds) { sync.status.first { it.failed } }
            val currentTarget = target.copy(uid = "11111111-1111-4111-8111-111111111111")
            sync.setTarget(currentTarget)
            val latest = fake.next()
            assertEquals(currentTarget, latest.target)
            lifecycle.cancelAndJoin()
            latest.result.complete(ClockReply(200, "OK", true))
            delay(180.milliseconds)
            assertTrue(fake.calls.isEmpty)
            sync.close()
            assertEquals("Clock sync inactive", sync.status.value.message)
        } finally {
            sync.close()
            lifecycle.cancelAndJoin()
        }
    }
}
