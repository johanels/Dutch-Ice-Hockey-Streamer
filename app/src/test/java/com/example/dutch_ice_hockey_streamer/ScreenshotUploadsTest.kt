package com.example.dutch_ice_hockey_streamer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.SocketTimeoutException
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

class ScreenshotUploadsTest {
    private val target = ScreenshotTarget("https://configured.example:8443", UUID.randomUUID().toString())

    private class Image : ScreenshotImage {
        var closed = false
        override val size = 3L
        override val mimeType = "image/png"
        override val filename = "capture.png"
        override fun open() = ByteArrayInputStream(byteArrayOf(1, 2, 3))
        override fun close() { closed = true }
    }

    private data class Call(val capture: ScreenshotCapture, val image: ScreenshotImage,
        val result: CompletableDeferred<ScreenshotReply> = CompletableDeferred())

    private class Fake : ScreenshotTransport {
        val calls = Channel<Call>(Channel.UNLIMITED)
        override suspend fun send(capture: ScreenshotCapture, image: ScreenshotImage): ScreenshotReply {
            val call = Call(capture, image)
            calls.send(call)
            return call.result.await()
        }
        suspend fun next() = withTimeout(2_000.milliseconds) { calls.receive() }
    }

    private suspend fun awaitClosed(image: Image) = withTimeout(2_000.milliseconds) {
        while (!image.closed) delay(5.milliseconds)
    }

    @Test fun everyOverlaySelectionUsesConfiguredWebIdentityWithoutClockTypeGate() {
        for (type in listOf("scoreboardfull", "scoreboardfullevents", "scoreboard", "baseball", "softball",
            "ice-hockey", "minimal", "")) {
            val overlay = OverlayItemConfig(OVERLAY_TYPE_URL,
                "${target.origin}/overlay/${target.uid}?overlay=$type&game=baseball", 1)
            assertEquals(target, listOf(overlay).screenshotTarget())
            assertNull(listOf(overlay.copy(enabled = false)).screenshotTarget())
        }
        assertNull(emptyList<OverlayItemConfig>().screenshotTarget())
        assertNull(listOf(OverlayItemConfig(OVERLAY_TYPE_SOCIAL_STREAM_NINJA, target.uid, 1)).screenshotTarget())
        assertNull(listOf(OverlayItemConfig(OVERLAY_TYPE_URL, "${target.origin}/overlay/firebase-id", 1)).screenshotTarget())
        assertEquals("${target.origin}/api/v1/overlay/${target.uid}/screenshots", target.endpoint)
    }

    @Test fun onlyMissingOverlayKeepsCaptureLocalStreamingIsIrrelevant() = runBlocking {
        val fake = Fake()
        val uploads = ScreenshotUploads(this, fake)
        assertNull(uploads.captureCompleted())
        uploads.configure(null)
        assertNull(uploads.captureCompleted())
        assertTrue(fake.calls.isEmpty)
        assertEquals("Saved locally; not uploaded: no enabled /overlay/{uid} URL overlay", uploads.status.value?.message)
        assertEquals(ScreenshotPhase.SAVED_LOCAL_ONLY, uploads.status.value?.phase)
        uploads.configure(target)
        val capture = uploads.captureCompleted()
        assertNotNull("Uploads without any stream", capture)
        assertEquals("Saved locally; upload pending", uploads.status.value?.message)
        assertEquals(ScreenshotPhase.UPLOADING, uploads.status.value?.phase)
    }

    @Test fun distinctCapturesUploadImmediatelyWithOneUuidEachAndCleanupAfterConfirmation() = runBlocking {
        val fake = Fake()
        val uploads = ScreenshotUploads(this, fake)
        uploads.configure(target)
        val first = uploads.captureCompleted()!!
        val second = uploads.captureCompleted()!!
        assertNotEquals(first.captureId, second.captureId)
        assertEquals(first.captureId, UUID.fromString(first.captureId).toString())
        val a = Image()
        val b = Image()
        uploads.enqueue(first) { a }
        uploads.enqueue(second) { b }
        val callA = fake.next()
        val callB = fake.next()
        assertEquals(first, callA.capture)
        assertEquals(second, callB.capture)
        assertSame(a, callA.image)
        assertFalse(a.closed)
        callB.result.complete(ScreenshotReply(201, "OK", true))
        awaitClosed(b)
        val latest = uploads.status.value
        callA.result.complete(ScreenshotReply(200, "duplicate original game", true))
        awaitClosed(a)
        assertEquals(latest, uploads.status.value)
        assertEquals(second.captureId, latest?.captureId)
        assertEquals("Saved locally; upload confirmed", latest?.message)
        assertEquals(ScreenshotPhase.UPLOADED, latest?.phase)
    }

    @Test fun lostResponseTimeoutAndServerFailureRetrySameImageUidSessionAndId() = runBlocking {
        for (code in listOf(0, 500, 503)) {
            val fake = Fake()
            val uploads = ScreenshotUploads(this, fake, retryDelaysMillis = listOf(1))
            uploads.configure(target)
            val capture = uploads.captureCompleted()!!
            val image = Image()
            uploads.enqueue(capture) { image }
            val initial = fake.next()
            if (code == 0) initial.result.completeExceptionally(SocketTimeoutException("Lost response after store"))
            else initial.result.complete(ScreenshotReply(code, "Server unavailable"))
            val retry = fake.next()
            assertEquals(initial.capture, retry.capture)
            assertSame(initial.image, retry.image)
            retry.result.complete(ScreenshotReply(200, "already exists", true))
            awaitClosed(image)
            assertFalse(uploads.status.value!!.failed)
            assertTrue(fake.calls.isEmpty)
        }
    }

    @Test fun terminalErrorsNeverReplayAndRetriesAreFinite() = runBlocking {
        for (code in listOf(404, 422, 413, 302, 201, 500)) {
            val fake = Fake()
            val uploads = ScreenshotUploads(this, fake, retryDelaysMillis = listOf(1, 1))
            uploads.configure(target)
            val image = Image()
            uploads.enqueue(uploads.captureCompleted()!!) { image }
            repeat(if (code == 500) 3 else 1) {
                fake.next().result.complete(ScreenshotReply(code, "Failure"))
            }
            awaitClosed(image)
            assertTrue(uploads.status.value!!.message.startsWith("Saved locally; upload failed"))
            assertEquals(ScreenshotPhase.UPLOAD_FAILED, uploads.status.value!!.phase)
            assertTrue(fake.calls.isEmpty)
            uploads.configure(null)
            uploads.configure(target)
            delay(10.milliseconds)
            assertTrue(fake.calls.isEmpty)
        }
    }

    @Test fun rateLimitHonorsRetryAfterAndRefusesDelaysBeyondWindow() = runBlocking {
        for (retryAfter in listOf(50L, 60_000L)) {
            val fake = Fake()
            val uploads = ScreenshotUploads(this, fake, retryWindowMillis = 2_000)
            uploads.configure(target)
            val image = Image()
            uploads.enqueue(uploads.captureCompleted()!!) { image }
            fake.next().result.complete(ScreenshotReply(429, "Rate limited", retryAfterMillis = retryAfter))
            if (retryAfter == 50L) {
                delay(10.milliseconds)
                assertTrue(fake.calls.isEmpty)
                fake.next().result.complete(ScreenshotReply(201, "OK", true))
            }
            awaitClosed(image)
            assertEquals(retryAfter != 50L, uploads.status.value!!.failed)
            assertTrue(fake.calls.isEmpty)
        }
    }

    @Test fun uidOriginAndOverlayRemovalPreventRetriesEvenIfChangedBack() = runBlocking {
        for (change in 0..2) {
            val fake = Fake()
            val uploads = ScreenshotUploads(this, fake, retryDelaysMillis = listOf(1))
            uploads.configure(target)
            val image = Image()
            uploads.enqueue(uploads.captureCompleted()!!) { image }
            val call = fake.next()
            when (change) {
                0 -> uploads.configure(target.copy(uid = UUID.randomUUID().toString()))
                1 -> uploads.configure(target.copy(origin = "https://other.example"))
                2 -> uploads.configure(null)
            }
            uploads.configure(target)
            call.result.complete(ScreenshotReply(503, "Unavailable"))
            awaitClosed(image)
            assertTrue(fake.calls.isEmpty)
        }
    }

    @Test fun capacityDoesNotDiscardOlderCapturesAndPreparationFailuresAreExplicit() = runBlocking {
        val fake = Fake()
        val uploads = ScreenshotUploads(this, fake, capacity = 2)
        uploads.configure(target)
        val a = Image()
        val b = Image()
        uploads.enqueue(uploads.captureCompleted()!!) { a }
        uploads.enqueue(uploads.captureCompleted()!!) { b }
        var prepared = false
        uploads.enqueue(uploads.captureCompleted()!!) { prepared = true; Image() }
        assertFalse(prepared)
        assertTrue(uploads.status.value!!.message.contains("capacity"))
        fake.next().result.complete(ScreenshotReply(201, "OK", true))
        fake.next().result.complete(ScreenshotReply(201, "OK", true))
        awaitClosed(a)
        awaitClosed(b)
        uploads.enqueue(uploads.captureCompleted()!!) { throw java.io.IOException("Encoding cannot satisfy limits") }
        withTimeout(2_000.milliseconds) { uploads.status.first { it?.message?.contains("Encoding cannot") == true } }
        assertTrue(fake.calls.isEmpty)
    }

    @Test fun expiredCaptureIsNeverPreparedOrUploadedAndCancellationCleansOwnedImage() = runBlocking {
        val fake = Fake()
        var now = 0L
        val uploads = ScreenshotUploads(this, fake, nowMillis = { now })
        uploads.configure(target)
        val capture = uploads.captureCompleted()!!
        now = 30_000
        val image = Image()
        var prepared = false
        uploads.enqueue(capture) { prepared = true; image }
        withTimeout(2_000.milliseconds) { uploads.status.first { it?.failed == true } }
        assertFalse(prepared)
        assertTrue(fake.calls.isEmpty)
        val job = SupervisorJob()
        val scope = CoroutineScope(coroutineContext + job)
        val cancellable = ScreenshotUploads(scope, fake)
        cancellable.configure(target)
        val other = Image()
        cancellable.enqueue(cancellable.captureCompleted()!!) { other }
        fake.next()
        scope.cancel()
        awaitClosed(other)
    }

    @Test fun outOfOrderSaveCompletionsAndOldFailuresNeverOverwriteNewerCaptureStatus() = runBlocking {
        val fake = Fake()
        val uploads = ScreenshotUploads(this, fake)
        uploads.configure(target)
        val firstId = uploads.captureStarted()
        val secondId = uploads.captureStarted()
        val second = uploads.captureCompleted(secondId)!!
        val first = uploads.captureCompleted(firstId)!!
        assertEquals(secondId, uploads.status.value!!.captureId)
        val a = Image()
        val b = Image()
        uploads.enqueue(second) { b }
        uploads.enqueue(first) { a }
        fake.next().result.complete(ScreenshotReply(201, "OK", true))
        fake.next().result.complete(ScreenshotReply(404, "Unavailable"))
        awaitClosed(a)
        awaitClosed(b)
        uploads.captureFailed(firstId, "old save failed")
        assertNotEquals(ScreenshotPhase.SAVE_FAILED, uploads.status.value!!.phase)
        assertEquals(secondId, uploads.status.value!!.captureId)
        assertFalse(uploads.status.value!!.failed)
    }

    @Test fun cancellationDuringOffMainPreparationDoesNotLoseTemporaryFileOwnership() = runBlocking {
        val fake = Fake()
        val job = SupervisorJob()
        val scope = CoroutineScope(coroutineContext + job)
        val uploads = ScreenshotUploads(scope, fake)
        uploads.configure(target)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val image = Image()
        uploads.enqueue(uploads.captureCompleted()!!) {
            withContext(NonCancellable + Dispatchers.IO) {
                entered.complete(Unit)
                release.await()
                image
            }
        }
        entered.await()
        scope.cancel()
        release.complete(Unit)
        awaitClosed(image)
        assertTrue(fake.calls.isEmpty)
    }

    @Test fun reconfiguringSameTargetKeepsRetrying() = runBlocking {
        val fake = Fake()
        val uploads = ScreenshotUploads(this, fake, retryDelaysMillis = listOf(1))
        uploads.configure(target)
        val image = Image()
        uploads.enqueue(uploads.captureCompleted()!!) { image }
        val first = fake.next()
        uploads.configure(target)
        first.result.complete(ScreenshotReply(503, "Unavailable"))
        val retry = fake.next()
        assertEquals(first.capture, retry.capture)
        retry.result.complete(ScreenshotReply(200, "OK", true))
        awaitClosed(image)
    }

    @Test fun sessionChangeDuringRetryDelayReleasesCapacityImmediately() = runBlocking {
        val fake = Fake()
        val uploads = ScreenshotUploads(this, fake, capacity = 1, retryDelaysMillis = listOf(20_000))
        uploads.configure(target)
        val image = Image()
        uploads.enqueue(uploads.captureCompleted()!!) { image }
        fake.next().result.complete(ScreenshotReply(503, "Unavailable"))
        withTimeout(2_000.milliseconds) { uploads.status.first { it?.failed == true } }
        uploads.configure(null)
        uploads.configure(target)
        awaitClosed(image)
        val next = Image()
        uploads.enqueue(uploads.captureCompleted()!!) { next }
        fake.next().result.complete(ScreenshotReply(201, "OK", true))
        awaitClosed(next)
    }

    @Test fun everyPhaseHasDistinctButtonDescriptionAndSuccessFailureColors() {
        val phases = ScreenshotPhase.entries
        assertEquals(phases.size + 1, (phases.map { screenshotButtonDescription(it) } + screenshotButtonDescription(null)).toSet().size)
        assertEquals(screenshotPhaseColor(ScreenshotPhase.SAVE_FAILED), screenshotPhaseColor(ScreenshotPhase.UPLOAD_FAILED))
        assertNotEquals(screenshotPhaseColor(ScreenshotPhase.UPLOADED), screenshotPhaseColor(ScreenshotPhase.UPLOAD_FAILED))
        assertNotEquals(screenshotPhaseColor(ScreenshotPhase.UPLOADED), screenshotPhaseColor(ScreenshotPhase.SAVED_LOCAL_ONLY))
    }
}
