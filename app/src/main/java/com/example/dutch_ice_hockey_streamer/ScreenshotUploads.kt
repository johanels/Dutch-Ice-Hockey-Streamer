package com.example.dutch_ice_hockey_streamer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

data class ScreenshotTarget(val origin: String, val uid: String) {
    val endpoint: String get() = "$origin/api/v1/overlay/$uid/screenshots"
}

fun List<OverlayItemConfig>.screenshotTarget(log: (String) -> Unit = {}): ScreenshotTarget? {
    val url = sortedByDescending { it.level }
        .firstNotNullOfOrNull { if (it.type == OVERLAY_TYPE_URL) it.resolvedUrl() else null }
    if (url == null) {
        log("No screenshot target: no enabled URL overlay")
        return null
    }
    // Parse only the web identity. Screenshot eligibility never depends on game/overlay type.
    val (identity, reason) = ClockTarget.parse(url)
    if (identity == null) {
        log("No screenshot target: $reason (${redactedUrl(url)})")
        return null
    }
    return ScreenshotTarget(identity.origin, identity.uid)
        .also { log("Screenshot target ${it.endpoint}") }
}

data class ScreenshotCapture(
    val captureId: String,
    val target: ScreenshotTarget,
    val session: Long,
    val completedAtMillis: Long
)

interface ScreenshotImage : Closeable {
    val size: Long
    val mimeType: String
    val filename: String
    fun open(): InputStream
}

data class ScreenshotReply(
    val code: Int,
    val message: String,
    val confirmed: Boolean = false,
    val retryAfterMillis: Long? = null,
    val url: String? = null
)

fun interface ScreenshotTransport {
    suspend fun send(capture: ScreenshotCapture, image: ScreenshotImage): ScreenshotReply
}

enum class ScreenshotPhase { SAVING, UPLOADING, UPLOADED, SAVED_LOCAL_ONLY, SAVE_FAILED, UPLOAD_FAILED }

data class ScreenshotStatus(val captureId: String, val message: String, val phase: ScreenshotPhase) {
    val failed: Boolean get() = phase == ScreenshotPhase.SAVE_FAILED || phase == ScreenshotPhase.UPLOAD_FAILED
}

/** Main-dispatcher owner; distinct captures are never coalesced or persisted for later replay. */
class ScreenshotUploads(
    private val scope: CoroutineScope,
    private val transport: ScreenshotTransport,
    private val capacity: Int = 3,
    private val retryDelaysMillis: List<Long> = listOf(1_000, 3_000),
    private val retryWindowMillis: Long = 30_000,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val report: (ScreenshotStatus) -> Unit = {},
    private val log: (String, Throwable?) -> Unit = { _, _ -> }
) {
    private var target: ScreenshotTarget? = null
    private var session = 0L
    private val sessionChanges = MutableStateFlow(session)
    private var active = 0
    private var latestId: String? = null
    private var rateLimitedUntil = 0L
    private val mutableStatus = MutableStateFlow<ScreenshotStatus?>(null)
    val status = mutableStatus.asStateFlow()

    /** Uploads do not depend on streaming; only a changed or removed target invalidates retries. */
    fun configure(value: ScreenshotTarget?) {
        if (value != target) {
            session++
            log("Upload state: target=${value?.endpoint ?: "none"} session=$session", null)
        }
        sessionChanges.value = session
        target = value
    }

    fun captureStarted(captureId: String = UUID.randomUUID().toString()): String {
        latestId = captureId
        mutableStatus.value = ScreenshotStatus(captureId, "Saving screenshot", ScreenshotPhase.SAVING)
        return captureId
    }

    fun captureFailed(captureId: String, reason: String) {
        publish(ScreenshotStatus(captureId, "Screenshot save failed: $reason", ScreenshotPhase.SAVE_FAILED))
    }

    fun captureCompleted(captureId: String = captureStarted()): ScreenshotCapture? {
        val skip = if (target == null) "no enabled /overlay/{uid} URL overlay" else null
        log("Capture $captureId saved; eligibility=${if (skip == null) "upload" else "skip ($skip)"} " +
            "target=${target?.endpoint ?: "none"} session=$session", null)
        if (skip != null) {
            publish(ScreenshotStatus(captureId, "Saved locally; not uploaded: $skip", ScreenshotPhase.SAVED_LOCAL_ONLY))
            return null
        }
        publish(ScreenshotStatus(captureId, "Saved locally; upload pending", ScreenshotPhase.UPLOADING))
        return ScreenshotCapture(captureId, target!!, session, nowMillis())
    }

    private fun valid(capture: ScreenshotCapture) =
        target == capture.target && session == capture.session

    private fun publish(value: ScreenshotStatus) {
        if (value.captureId == latestId) mutableStatus.value = value
        report(value)
    }

    fun enqueue(capture: ScreenshotCapture, prepare: suspend () -> ScreenshotImage) {
        if (active >= capacity) {
            fail(capture, "upload capacity reached")
            return
        }
        active++
        scope.launch {
            var image: ScreenshotImage? = null
            try {
                if (!valid(capture) || nowMillis() - capture.completedAtMillis >= retryWindowMillis) {
                    fail(capture, "overlay changed or retry window expired")
                    return@launch
                }
                // Assign ownership before returning to a possibly cancelled parent dispatcher.
                val preparedImage = withContext(NonCancellable) { prepare().also { image = it } }
                log("Capture ${capture.captureId} prepared ${preparedImage.mimeType} " +
                    "${preparedImage.size} bytes as ${preparedImage.filename}", null)
                var attempt = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (!valid(capture) || nowMillis() - capture.completedAtMillis >= retryWindowMillis) {
                        fail(capture, "overlay changed or retry window expired")
                        break
                    }
                    val cooldown = (rateLimitedUntil - nowMillis()).coerceAtLeast(0)
                    if (cooldown > 0) {
                        if (cooldown >= retryWindowMillis - (nowMillis() - capture.completedAtMillis)) {
                            fail(capture, "rate limited beyond retry window")
                            break
                        }
                        waitForRetry(capture, cooldown)
                        continue
                    }
                    log("Capture ${capture.captureId} POST ${capture.target.endpoint} attempt=${attempt + 1}", null)
                    val reply = try {
                        transport.send(capture, preparedImage)
                    } catch (e: IOException) {
                        log("Capture ${capture.captureId} network failure: ${OverlayClockClient.causeChain(e)}", e)
                        ScreenshotReply(0, e.message ?: "Network failure")
                    }
                    log("Capture ${capture.captureId} HTTP ${reply.code} confirmed=${reply.confirmed} " +
                        reply.message.take(300), null)
                    if (reply.code == 429) {
                        val now = nowMillis()
                        rateLimitedUntil = now + (reply.retryAfterMillis ?: 60_000)
                            .coerceIn(0, Long.MAX_VALUE - now)
                    }
                    if (reply.confirmed) {
                        publish(ScreenshotStatus(capture.captureId, "Saved locally; upload confirmed", ScreenshotPhase.UPLOADED))
                        break
                    }
                    fail(capture, reply.message)
                    val retryable = reply.code == 0 || reply.code == 429 || reply.code in 500..599
                    if (!retryable || attempt >= retryDelaysMillis.size || !valid(capture)) break
                    val wait = if (reply.code == 429) (rateLimitedUntil - nowMillis()).coerceAtLeast(1)
                        else retryDelaysMillis[attempt]
                    attempt++
                    if (wait >= retryWindowMillis - (nowMillis() - capture.completedAtMillis)) break
                    waitForRetry(capture, wait)
                }
            } catch (e: CancellationException) {
                fail(capture, "upload cancelled")
                throw e
            } catch (e: IOException) {
                log("Screenshot ${capture.captureId} preparation failed", e)
                fail(capture, e.message ?: "Cannot encode image within upload limits")
            } catch (e: RuntimeException) {
                log("Screenshot ${capture.captureId} upload failed", e)
                fail(capture, "${e.javaClass.simpleName}: ${e.message}")
            } finally {
                try {
                    withContext(NonCancellable + Dispatchers.IO) { image?.close() }
                } catch (e: IOException) {
                    log("Screenshot ${capture.captureId} temporary cleanup failed", e)
                } finally {
                    active--
                }
            }
        }
    }

    private fun fail(capture: ScreenshotCapture, reason: String) {
        log("Capture ${capture.captureId} upload failed: ${reason.take(300)}", null)
        publish(ScreenshotStatus(capture.captureId, "Saved locally; upload failed: $reason", ScreenshotPhase.UPLOAD_FAILED))
    }

    private suspend fun waitForRetry(capture: ScreenshotCapture, millis: Long) {
        withTimeoutOrNull(millis.milliseconds) { sessionChanges.first { it != capture.session } }
    }
}
