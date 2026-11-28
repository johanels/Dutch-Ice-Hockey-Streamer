package com.example.dutch_ice_hockey_streamer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.URI
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

/** Only the enabled URL layer supplies a web profile UID; chat and legacy fallback URLs do not. */
fun List<OverlayItemConfig>.clockTarget(log: (String) -> Unit = {}): ClockTarget? {
    log("Overlays: " + sortedByDescending { it.level }.joinToString { overlay ->
        // Only the URL layer is described in detail; other layers may carry session identifiers.
        val detail = if (overlay.type == OVERLAY_TYPE_URL) " ${redactedUrl(overlay.content)}" else ""
        "${overlay.type}(level=${overlay.level}, enabled=${overlay.enabled}$detail)"
    })
    val url = sortedByDescending { it.level }
        .firstNotNullOfOrNull { if (it.type == OVERLAY_TYPE_URL) it.resolvedUrl() else null }
    if (url == null) {
        log("No clock target: no enabled URL overlay")
        return null
    }
    val (target, reason) = ClockTarget.parse(url)
    log(if (target == null) "No clock target: $reason"
        else "Clock target origin=${target.origin} uid=${target.uid} path=${target.path}")
    return target
}

/** Scheme, authority and path only: query strings and credentials never reach the log. */
internal fun redactedUrl(url: String): String = try {
    val uri = URI(url.trim())
    "${uri.scheme}://${uri.host ?: "?"}${if (uri.port >= 0) ":${uri.port}" else ""}${uri.rawPath.orEmpty()}" +
        if (uri.rawQuery != null) "?…" else ""
} catch (_: java.net.URISyntaxException) {
    "<invalid URL>"
}

data class ClockTarget(val origin: String, val uid: String) {
    val path: String get() = "/api/v1/overlay/$uid/ice-hockey/clock"
    val endpoint: String get() = "$origin$path"

    companion object {
        fun fromOverlayUrl(url: String, overlayType: String? = null): ClockTarget? =
            parse(url, overlayType).first

        /**
         * A null [overlayType] means only the `/overlay/{uid}` URL is known; it is accepted and the
         * server decides scoreboardfull eligibility.
         */
        internal fun parse(url: String, overlayType: String? = null): Pair<ClockTarget?, String> {
            if (overlayType != null && overlayType != "scoreboardfull") {
                return null to "known overlay type is not scoreboardfull"
            }
            val uri = try {
                URI(url.trim())
            } catch (_: java.net.URISyntaxException) {
                return null to "overlay URL is not a valid URI"
            }
            if (uri.scheme !in listOf("https", "http")) return null to "overlay URL is not HTTP(S)"
            if (uri.host == null) return null to "overlay URL has no host"
            if (uri.userInfo != null) return null to "overlay URL contains credentials"
            val match = Regex("^/overlay/([0-9a-fA-F-]{36})/?$").matchEntire(uri.rawPath ?: "")
                ?: return null to "overlay path ${uri.rawPath} is not /overlay/{uuid}"
            val uid = match.groupValues[1]
            try {
                if (!UUID.fromString(uid).toString().equals(uid, ignoreCase = true)) {
                    return null to "overlay UID is not a canonical UUID"
                }
            } catch (_: IllegalArgumentException) {
                return null to "overlay UID is not a UUID"
            }
            return ClockTarget("${uri.scheme}://${uri.rawAuthority}", uid) to "ok"
        }
    }
}

data class ClockSyncStatus(val message: String, val failed: Boolean = false)

data class ClockReply(
    val code: Int,
    val message: String,
    val clockRunning: Boolean? = null,
    val retryAfterMillis: Long? = null
)

fun interface ClockTransport {
    suspend fun send(target: ClockTarget, microphoneMuted: Boolean): ClockReply
}

/**
 * One worker owns all requests, including across stream sessions. A sent request is allowed to
 * finish before reconciliation: cancelling it cannot undo a start already received by the server.
 * Call updates on the owning (main) dispatcher.
 */
class ClockSynchronizer(
    scope: CoroutineScope,
    private val transport: ClockTransport,
    private val retryDelaysMillis: List<Long> = listOf(1_000, 3_000),
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val log: (String) -> Unit = {}
) {
    private data class Desired(val target: ClockTarget, val muted: Boolean, val revision: Long)

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val mutableStatus = MutableStateFlow(ClockSyncStatus("Clock sync inactive"))
    val status = mutableStatus.asStateFlow()
    private var targetInitialized = false
    private var muted = false
    private var target: ClockTarget? = null
    private var suppressed = false
    private var revision = 0L
    private var desired: Desired? = null
    private var rateLimitedUntil = 0L

    private val worker = scope.launch {
        while (true) {
            wake.receive()
            var attempt = 0
            while (true) {
                val request = desired ?: break
                val cooldown = rateLimitedUntil - nowMillis()
                if (cooldown > 0) {
                    log("Rate limited; waiting ${cooldown}ms before sending muted=${request.muted}")
                    withTimeoutOrNull(cooldown.milliseconds) { wake.receive() }
                    if (desired != request) attempt = 0
                    continue
                }
                // Drain notifications already represented by this snapshot.
                wake.tryReceive()
                log("Dispatching rev=${request.revision} muted=${request.muted} attempt=${attempt + 1} " +
                    "to ${request.target.endpoint}")
                val reply = try {
                    transport.send(request.target, request.muted)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    ClockReply(0, e.message ?: e.javaClass.simpleName)
                } catch (e: RuntimeException) {
                    // A platform/configuration fault must surface as a clock error, never crash audio.
                    ClockReply(-1, "${e.javaClass.simpleName}: ${e.message}")
                }
                log("Result rev=${request.revision} muted=${request.muted}: HTTP ${reply.code} " +
                    "running=${reply.clockRunning} ${reply.message}")
                if (reply.code == 429) {
                    val now = nowMillis()
                    rateLimitedUntil = now + (reply.retryAfterMillis ?: 60_000)
                        .coerceIn(0, Long.MAX_VALUE - now)
                }
                if (desired != request) {
                    log("Discarding stale result rev=${request.revision}; reconciling latest state")
                    attempt = 0
                    continue
                }
                val success = reply.code == 200 && reply.clockRunning == !request.muted
                mutableStatus.value = when {
                    success -> ClockSyncStatus(if (request.muted) "Clock paused" else "Clock running")
                    reply.code == 404 || reply.code == 409 ->
                        ClockSyncStatus("Clock unavailable: ${reply.message}", failed = true)
                    else -> ClockSyncStatus("Clock sync failed: ${reply.message}", failed = true)
                }
                val retryable = reply.code == 0 || reply.code == 429 || reply.code in 500..599
                if (success || !retryable || attempt >= retryDelaysMillis.size) {
                    if (!success) log("Not retrying rev=${request.revision} (retryable=$retryable)")
                    break
                }
                val wait = if (reply.code == 429) {
                    (rateLimitedUntil - nowMillis()).coerceAtLeast(1)
                } else retryDelaysMillis[attempt]
                attempt++
                log("Retrying rev=${request.revision} in ${wait}ms")
                withTimeoutOrNull(wait.milliseconds) { wake.receive() }
                if (desired != request) attempt = 0
            }
        }
    }

    /**
     * [userAction] marks a deliberate mute-button change. Outside a stream only those are sent, so
     * restoring persisted state at launch can never start or stop the clock by itself.
     */
    /**
     * Restored settings ([userAction] false) only record the state, so launching the app never
     * starts or stops the clock. Streaming and recording state are irrelevant.
     */
    fun setMicrophoneMuted(value: Boolean, userAction: Boolean = false) {
        if (muted == value) {
            log("setMicrophoneMuted($value): skipped, state unchanged")
            return
        }
        muted = value
        reconcile("microphone muted=$value${if (userAction) " by user" else " (restored)"}",
            userAction && !suppressed)
    }

    /** The first target is the one loaded at launch and is not sent; later URL changes are. */
    fun setTarget(value: ClockTarget?) {
        if (targetInitialized && target == value) return
        val initial = !targetInitialized
        targetInitialized = true
        target = value
        reconcile("target ${value?.uid ?: "none"}${if (initial) " (loaded)" else " changed"}",
            !initial && !suppressed)
    }

    /** Cancels pending external clock retries while an internal hockey graphic owns the clock. */
    fun setSuppressed(value: Boolean) {
        if (suppressed == value) return
        suppressed = value
        if (value) {
            revision++
            desired = null
            mutableStatus.value = ClockSyncStatus("External clock sync paused")
            wake.trySend(Unit)
            log("External clock sync suppressed")
        } else {
            mutableStatus.value = if (target == null) ClockSyncStatus("Clock sync inactive")
            else ClockSyncStatus("Clock sync ready")
            log("External clock sync resumed; waiting for a user clock action")
        }
    }

    private fun reconcile(reason: String, send: Boolean) {
        revision++
        desired = target?.takeIf { send }?.let { Desired(it, muted, revision) }
        log(when {
            desired != null -> "Reconcile ($reason): queue rev=$revision muted=$muted"
            target == null -> "Reconcile ($reason): skipped, no eligible overlay target (muted=$muted)"
            else -> "Reconcile ($reason): skipped, not a mute-button press or overlay change (muted=$muted)"
        })
        mutableStatus.value = when {
            desired != null -> ClockSyncStatus("Clock sync pending")
            target == null -> ClockSyncStatus("Clock sync inactive")
            // Keep the last result visible when nothing new is sent.
            else -> mutableStatus.value.takeUnless {
                it.message == "Clock sync pending" || it.message == "Clock sync inactive"
            } ?: ClockSyncStatus("Clock sync ready")
        }
        wake.trySend(Unit)
    }

    fun close() {
        desired = null
        worker.cancel()
        wake.close()
        mutableStatus.value = ClockSyncStatus("Clock sync inactive")
    }
}
