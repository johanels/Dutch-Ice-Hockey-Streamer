package com.example.dutch_ice_hockey_streamer.onboarding

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.dutch_ice_hockey_streamer.logging.AppLog
import com.example.dutch_ice_hockey_streamer.youtube.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class SetupState(
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val operationMessage: String? = null,
    val progress: SetupProgress = SetupProgress(),
    val error: String? = null,
    val channels: List<YouTubeChannel> = emptyList(),
    val broadcasts: List<YouTubeBroadcast> = emptyList(),
    val broadcast: YouTubeBroadcast? = null,
    val destination: YouTubeDestination? = null,
    val activeBroadcast: YouTubeBroadcast? = null,
    val liveRequested: Boolean = false,
    val previewReady: Boolean = false,
    val authorized: Boolean = false,
    val creationNeedsReview: Boolean = false
)

class SetupViewModel @JvmOverloads constructor(
    application: Application,
    private val store: SetupStore = SetupStore(application),
    private val youtube: YouTubeClient = YouTubeClient(),
    private val refreshTokens: YouTubeRefreshTokenStore = YouTubeRefreshTokenStore(application)
) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(SetupState())
    val state = _state.asStateFlow()
    private var token: String? = null
    private var tokenExpiresAtMillis: Long? = null
    internal var refreshBrowserToken: suspend (String) -> YouTubeOAuthTokens = ::refreshYouTubeOAuthToken
    private var previewJob: Job? = null
    private val pendingStreams = mutableMapOf<String, String>()

    init { retryLoad() }

    fun retryLoad() = work {
        val progress = store.load()
        store.save(progress)
        _state.value = _state.value.copy(loaded = true, progress = progress)
        if (progress.authorizationMode == SetupAuthorizationMode.BROWSER && progress.channelId.isNotBlank()) {
            try {
                val refreshToken = refreshTokens.load()
                if (refreshToken != null) {
                    val refreshed = refreshBrowserToken(refreshToken)
                    val accessToken = refreshed.accessToken
                    val channels = youtube.channels(accessToken)
                    if (channels.any { it.id == progress.channelId }) {
                        token = accessToken
                        setTokenExpiry(refreshed.expiresInSeconds)
                        _state.value = _state.value.copy(
                            authorized = true,
                            channels = channels
                        )
                    } else {
                        throw YouTubeException(
                            "Reconnect because the saved Brand Account is no longer available."
                        )
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                AppLog.w(
                    "YouTube",
                    "Saved browser authorization restore failed (${exception.javaClass.simpleName})"
                )
                _state.value = _state.value.copy(
                    error = "Could not restore the saved YouTube connection. Open YouTube Settings and reconnect."
                )
            }
        }
    }

    private fun work(action: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, error = null, operationMessage = null)
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Authorization failures and arbitrary platform exceptions can contain private account data.
                AppLog.e("Setup", "Setup operation failed (${e.javaClass.simpleName}); private details omitted")
                _state.value = _state.value.copy(error = if (e is YouTubeException) e.message
                    else "Could not complete setup. Check your connection or device storage and retry.")
            } finally {
                _state.value = _state.value.copy(busy = false, operationMessage = null)
            }
        }
    }

    fun navigate(step: Int, onSaved: () -> Unit = {}) = work {
        persist(_state.value.progress.copy(step = step))
        onSaved()
    }

    fun finish(onSaved: () -> Unit) = work {
        persist(_state.value.progress.copy(completed = true, step = 3))
        onSaved()
    }

    fun restart(onSaved: () -> Unit) = navigate(0, onSaved)

    private suspend fun persist(progress: SetupProgress) {
        store.save(progress)
        _state.value = _state.value.copy(progress = progress)
    }

    fun authorizationStarted() {
        if (_state.value.busy) return
        token = null
        _state.value = _state.value.copy(busy = true, authorized = false, error = null,
            channels = emptyList(), broadcasts = emptyList(), broadcast = null, destination = null)
    }

    fun authorizationFailed(cancelled: Boolean = false, statusCode: Int? = null) {
        token = null
        AppLog.w("YouTube", "Authorization unsuccessful status=${statusCode ?: "unavailable"}; private details omitted")
        _state.value = _state.value.copy(busy = false, authorized = false,
            error = googleAuthorizationError(statusCode, cancelled))
    }

    fun browserAuthorizationFailed(cancelled: Boolean = false, exchangeReason: String? = null) {
        token = null
        AppLog.w("YouTube", "Browser authorization unsuccessful; provider details omitted")
        _state.value = _state.value.copy(
            busy = false,
            authorized = false,
            error = if (cancelled) {
                "Google account authorization was cancelled. Retry to choose a Google or Brand Account."
            } else if (exchangeReason == "invalid_client") {
                "Google rejected the app's Desktop OAuth client. Recreate or download its latest client credentials, then rebuild the app."
            } else if (exchangeReason == "invalid_grant") {
                "The Google authorization code expired or did not match this attempt. Retry authorization from the app."
            } else if (exchangeReason == "network_dns") {
                "Google authorization succeeded, but the device could not reach Google's token service. Reconnect the network and retry."
            } else {
                "Could not authorize the selected Google or Brand Account. Retry, check test-user access, and ensure the OAuth client is configured for this app."
            }
        )
    }

    fun authorized(
        accessToken: String?,
        loadScheduled: Boolean = false,
        authorizationMode: SetupAuthorizationMode = SetupAuthorizationMode.NATIVE,
        refreshToken: String? = null,
        expiresInSeconds: Long? = null
    ) {
        _state.value = _state.value.copy(busy = false)
        if (accessToken.isNullOrBlank()) {
            authorizationFailed()
            return
        }
        token = accessToken
        tokenExpiresAtMillis = null
        setTokenExpiry(expiresInSeconds ?: 45 * 60L)
        work {
            if (authorizationMode == SetupAuthorizationMode.BROWSER && refreshToken.isNullOrBlank()) {
                throw YouTubeException(
                    "Google did not return a reusable authorization. Retry and approve offline access."
                )
            }
            val channels = youtube.channels(accessToken)
            if (channels.isEmpty()) throw YouTubeException("No YouTube channel was returned. Create a channel or choose a different Google account.")
            if (loadScheduled) {
                if (channels.none { it.id == _state.value.progress.channelId }) {
                    throw YouTubeException("The authorized channel does not match the saved channel. Open YouTube Settings to reconnect and confirm it.")
                }
                val broadcasts = youtube.broadcasts(accessToken)
                if (authorizationMode == SetupAuthorizationMode.BROWSER) refreshTokens.save(requireNotNull(refreshToken))
                persist(_state.value.progress.copy(authorizationMode = authorizationMode))
                _state.value = _state.value.copy(authorized = true, channels = channels, broadcasts = broadcasts)
            } else {
                if (channels.size != 1) {
                    throw YouTubeException("Google returned multiple YouTube channels. Reconnect and choose one channel in Google.")
                }
                val channel = channels.single()
                val progress = _state.value.progress
                val changed = progress.channelId != channel.id
                if (authorizationMode == SetupAuthorizationMode.BROWSER) refreshTokens.save(requireNotNull(refreshToken))
                persist(progress.copy(channelId = channel.id, channelName = channel.name,
                    useYouTube = if (changed) true else progress.useYouTube, authorizationMode = authorizationMode))
                if (changed) pendingStreams.clear()
                _state.value = _state.value.copy(broadcasts = emptyList(), broadcast = null, destination = null)
                _state.value = _state.value.copy(authorized = true, channels = channels)
            }
        }
    }

    fun selectChannel(channel: YouTubeChannel, loadScheduled: Boolean = false) = work {
        require(channel in _state.value.channels)
        val changed = channel.id != _state.value.progress.channelId
        persist(_state.value.progress.copy(channelId = channel.id, channelName = channel.name, useYouTube = true))
        if (changed) pendingStreams.clear()
        _state.value = _state.value.copy(broadcasts = emptyList(), broadcast = null, destination = null)
        if (loadScheduled) {
            _state.value = _state.value.copy(broadcasts = youtube.broadcasts(checkedToken()))
        }
    }

    fun useYouTube(enabled: Boolean) = work {
        persist(_state.value.progress.copy(useYouTube = enabled))
    }

    fun setMadeForKids(enabled: Boolean) = work {
        persist(_state.value.progress.copy(madeForKids = enabled))
    }

    fun silentAuthorizationNeedsSettings() {
        token = null
        _state.value = _state.value.copy(busy = false, authorized = false,
            error = "YouTube authorization needs attention. Open YouTube Settings to reconnect.")
    }

    fun silentBrowserAuthorizationNeedsSettings() {
        token = null
        _state.value = _state.value.copy(
            busy = false,
            authorized = false,
            error = "Reconnect in YouTube Settings and choose the Google or Brand Account in the browser."
        )
    }

    fun disconnect(onDisconnected: () -> Unit) = work {
        persist(_state.value.progress.copy(channelId = "", channelName = "", useYouTube = false))
        refreshTokens.clear()
        token = null
        pendingStreams.clear()
        _state.value = _state.value.copy(channels = emptyList(), authorized = false,
            broadcasts = emptyList(), broadcast = null, destination = null)
        onDisconnected()
    }

    private fun setTokenExpiry(seconds: Long) {
        tokenExpiresAtMillis = tokenRefreshDeadline(SystemClock.elapsedRealtime(), seconds)
    }

    private suspend fun checkedToken(): String {
        if (!_state.value.authorized || _state.value.channels.none { it.id == _state.value.progress.channelId }) {
            throw YouTubeException("Reconnect and confirm the saved YouTube channel before continuing.")
        }
        if (tokenExpiresAtMillis?.let { SystemClock.elapsedRealtime() >= it } == true) {
            if (_state.value.progress.authorizationMode == SetupAuthorizationMode.BROWSER) {
                val refreshToken = refreshTokens.load()
                    ?: throw YouTubeException("Reconnect your Google account to restore authorization.")
                val refreshed = refreshBrowserToken(refreshToken)
                token = refreshed.accessToken
                setTokenExpiry(refreshed.expiresInSeconds)
            } else {
                val refreshed = refreshNativeToken()
                if (youtube.channels(refreshed).none { it.id == _state.value.progress.channelId }) {
                    throw YouTubeException("Reconnect and confirm the saved YouTube channel before continuing.")
                }
                token = refreshed
                setTokenExpiry(45 * 60L)
            }
        }
        return token ?: throw YouTubeException("Reconnect your Google account.")
    }

    private suspend fun refreshNativeToken(): String = suspendCancellableCoroutine { continuation ->
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(YOUTUBE_SCOPE))).build()
        Identity.getAuthorizationClient(getApplication()).authorize(request)
            .addOnSuccessListener { result ->
                if (continuation.isActive) {
                    val accessToken = result.accessToken
                    if (result.hasResolution() || YOUTUBE_SCOPE !in result.grantedScopes || accessToken.isNullOrBlank()) {
                        continuation.resumeWithException(
                            YouTubeException("YouTube authorization needs attention. Open YouTube Settings to reconnect.")
                        )
                    } else continuation.resume(accessToken)
                }
            }
            .addOnFailureListener {
                if (continuation.isActive) continuation.resumeWithException(
                    YouTubeException("Could not refresh YouTube authorization. Check your connection or reconnect.")
                )
            }
    }

    fun loadBroadcasts() = work {
        val broadcasts = youtube.broadcasts(checkedToken())
        _state.value = _state.value.copy(broadcasts = broadcasts, broadcast = null, destination = null)
    }

    fun createBroadcast(title: String, privacy: String, madeForKids: Boolean, description: String = "") = work {
        val broadcast = youtube.create(checkedToken(), title.trim(), privacy, madeForKids, description.trim(),
            previewBeforeLive = true)
        _state.value = _state.value.copy(broadcasts = listOf(broadcast) + _state.value.broadcasts,
            broadcast = null, destination = null)
    }

    fun createAndPrepareBroadcast(
        title: String,
        privacy: String,
        description: String,
        thumbnail: ByteArray? = null,
        thumbnailMime: String? = null
    ) = work {
        val accessToken = checkedToken()
        if (_state.value.creationNeedsReview) {
            throw YouTubeException("Check YouTube Studio for a previously created broadcast before creating another.")
        }
        _state.value = _state.value.copy(creationNeedsReview = true,
            operationMessage = "Creating your YouTube broadcast...")
        val broadcast = youtube.create(accessToken, title.trim(), privacy, _state.value.progress.madeForKids,
            description.trim(), previewBeforeLive = true)
        _state.value = _state.value.copy(broadcasts = listOf(broadcast) + _state.value.broadcasts)
        prepareBroadcastInternal(broadcast, thumbnail, thumbnailMime)
        _state.value = _state.value.copy(creationNeedsReview = false)
    }

    fun acknowledgeCreationReview() {
        _state.value = _state.value.copy(creationNeedsReview = false)
    }

    fun prepareBroadcast(
        broadcast: YouTubeBroadcast,
        thumbnail: ByteArray? = null,
        thumbnailMime: String? = null
    ) = work {
        prepareBroadcastInternal(broadcast, thumbnail, thumbnailMime)
    }

    private suspend fun prepareBroadcastInternal(
        broadcast: YouTubeBroadcast,
        thumbnail: ByteArray? = null,
        thumbnailMime: String? = null
    ) {
        _state.value = _state.value.copy(broadcast = null, destination = null,
            operationMessage = "Preparing the YouTube private preview...")
        // Re-read before confirmation: visibility/binding may have changed in YouTube Studio.
        val fresh = youtube.preparePreview(checkedToken(), broadcast.id)
        if (fresh.lifecycleStatus !in listOf("created", "ready", "testing")) {
            throw YouTubeException("This broadcast is no longer upcoming. Refresh and choose another.")
        }
        _state.value = _state.value.copy(operationMessage = "Setting up the video stream...")
        val streamId = fresh.streamId.ifBlank {
            pendingStreams[fresh.id] ?: youtube.createStream(checkedToken()).also { pendingStreams[fresh.id] = it }
        }
        if (fresh.streamId.isBlank()) youtube.bind(checkedToken(), fresh.id, streamId)
        if (thumbnail != null) {
            _state.value = _state.value.copy(operationMessage = "Uploading your thumbnail...")
            youtube.setThumbnail(checkedToken(), fresh.id, thumbnail, checkNotNull(thumbnailMime))
        }
        _state.value = _state.value.copy(operationMessage = "Getting the secure stream connection...")
        val destination = youtube.destination(checkedToken(), streamId)
        _state.value = _state.value.copy(broadcast = fresh.copy(streamId = streamId), destination = destination)
    }

    fun activateBroadcast(onActivated: (YouTubeDestination) -> Unit = {}) = work {
        val broadcast = _state.value.broadcast ?: return@work
        val destination = _state.value.destination ?: return@work
        _state.value = _state.value.copy(operationMessage = "Starting video transmission...")
        persist(_state.value.progress.copy(recovery =
            BroadcastRecovery(_state.value.progress.channelId, broadcast.id, broadcast.streamId,
                AppLog.currentActiveGameLogName())))
        _state.value = _state.value.copy(activeBroadcast = broadcast, liveRequested = false, previewReady = false,
            broadcast = null, destination = null)
        onActivated(destination)
    }

    private suspend fun clearActiveBroadcast() {
        persist(_state.value.progress.copy(recovery = null))
        _state.value = _state.value.copy(activeBroadcast = null, liveRequested = false, previewReady = false)
    }

    fun forgetActiveBroadcast(onForgotten: () -> Unit = {}) = work {
        clearActiveBroadcast()
        onForgotten()
    }

    fun resumeBroadcast(start: (YouTubeDestination, Boolean) -> Boolean) = work {
        val recovery = _state.value.progress.recovery
            ?: throw YouTubeException("No saved broadcast is available to resume.")
        if (recovery.channelId != _state.value.progress.channelId) {
            throw YouTubeException("The saved broadcast belongs to another channel. Reconnect that channel in YouTube Settings.")
        }
        val accessToken = checkedToken()
        var fresh = youtube.broadcast(accessToken, recovery.broadcastId)
        if (fresh.streamId != recovery.streamId) {
            throw YouTubeException("The broadcast's stream binding changed. Check YouTube Studio before resuming.")
        }
        val live = when (fresh.lifecycleStatus) {
            "live" -> true
            "ready", "created", "testing" -> {
                fresh = youtube.preparePreview(checkedToken(), fresh.id)
                false
            }
            else -> throw YouTubeException("The saved broadcast cannot be resumed (${fresh.lifecycleStatus.ifBlank { "unknown status" }}). Check YouTube Studio.")
        }
        val destination = youtube.destination(checkedToken(), recovery.streamId)
        if (start(destination, live)) {
            _state.value = _state.value.copy(activeBroadcast = fresh, liveRequested = live,
                previewReady = false)
        } else {
            _state.value = _state.value.copy(error = "Could not resume video or recording. The broadcast remains available to retry.")
        }
    }

    fun cancelYouTubePreview() {
        val job = previewJob
        previewJob = null
        if (job?.isActive == true) {
            job.cancel()
            _state.value = _state.value.copy(busy = false, previewReady = false)
        } else {
            _state.value = _state.value.copy(previewReady = false)
        }
    }

    fun startYouTubePreview() = work {
        val broadcast = _state.value.activeBroadcast ?: return@work
        if (_state.value.liveRequested) return@work
        previewJob = currentCoroutineContext()[Job]
        _state.value = _state.value.copy(previewReady = false)
        var testingRequested = false
        repeat(30) {
            val accessToken = checkedToken()
            val fresh = youtube.broadcast(accessToken, broadcast.id)
            if (fresh.streamId != broadcast.streamId) {
                throw YouTubeException("The broadcast's stream binding changed. Check YouTube Studio.")
            }
            fresh.requireManualStart()
            if (fresh.monitorEnabled != true) {
                throw YouTubeException("YouTube preview is disabled. Stop sending video and resume the broadcast to enable it.")
            }
            when (fresh.lifecycleStatus) {
                "testing" -> {
                    _state.value = _state.value.copy(activeBroadcast = fresh, previewReady = true)
                    return@work
                }
                "ready", "created" -> if (!testingRequested &&
                    youtube.streamStatus(accessToken, fresh.streamId) == "active") {
                    // This is private testing, never a request to go live.
                    youtube.transition(accessToken, fresh.id, fresh.streamId, YouTubeTransition.TESTING)
                    testingRequested = true
                }
                "testStarting" -> Unit
                else -> throw YouTubeException("YouTube preview is unavailable (${fresh.lifecycleStatus}). Check YouTube Studio.")
            }
            delay(2_000)
        }
        throw YouTubeException("YouTube preview did not become ready. Check Stream health in Studio, then retry preview.")
    }

    fun goLive(startRecording: () -> String?, onLiveRequested: () -> Unit = {}) = work {
        val broadcast = _state.value.activeBroadcast
            ?: throw YouTubeException("No YouTube broadcast is ready.")
        val accessToken = checkedToken()
        if (!_state.value.previewReady) {
            throw YouTubeException("Wait for the YouTube preview to become ready before going live.")
        }
        if (youtube.streamStatus(accessToken, broadcast.streamId) != "active") {
            throw YouTubeException("YouTube has not received an active stream yet. Wait and retry.")
        }
        startRecording()?.let { throw YouTubeException("Cannot go live: $it") }
        _state.value = _state.value.copy(liveRequested = true)
        try {
            youtube.transition(checkedToken(), broadcast.id, broadcast.streamId, YouTubeTransition.LIVE)
            onLiveRequested()
        } catch (e: YouTubeException) {
            throw YouTubeException("${e.message} Recording continues. Check YouTube Studio before retrying: the broadcast may already be live.")
        }
    }

    fun finishActiveBroadcast(onFinished: () -> Unit) = work {
        val broadcast = _state.value.activeBroadcast
            ?: throw YouTubeException("No YouTube broadcast is active.")
        val accessToken = checkedToken()
        youtube.transition(accessToken, broadcast.id, broadcast.streamId, YouTubeTransition.COMPLETE)
        try {
            val gameLogName = _state.value.progress.recovery?.gameLogName
            if (gameLogName != null) {
                youtube.updateDescription(checkedToken(), broadcast, AppLog.streamEventTimings(gameLogName))
            } else {
                AppLog.w("YouTube", "No game log is associated with this broadcast; description was not changed")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e("YouTube", "Broadcast ended but description update failed", e)
            _state.value = _state.value.copy(
                error = "Broadcast ended, but event timings were not added. Check YouTube Studio; the game log remains available.")
        }
        onFinished()
        clearActiveBroadcast()
    }

    fun clearBroadcast() {
        _state.value = _state.value.copy(broadcast = null, destination = null)
    }
}
