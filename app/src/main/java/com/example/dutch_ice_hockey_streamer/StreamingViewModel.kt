package com.example.dutch_ice_hockey_streamer

import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.view.Surface
import android.webkit.WebView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.dutch_ice_hockey_streamer.BuildConfig
import com.example.dutch_ice_hockey_streamer.pipeline.CameraXFrameSource
import com.example.dutch_ice_hockey_streamer.pipeline.GpuPipeline
import com.example.dutch_ice_hockey_streamer.pipeline.CompositorMetrics
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import androidx.core.net.toUri
import kotlin.time.Duration.Companion.milliseconds

class StreamingViewModel @JvmOverloads constructor(
    application: Application,
    screenshotTransport: ScreenshotTransport = ScreenshotClient()
) : AndroidViewModel(application) {
    private val repository = SettingsRepository(application)

    val settings: StateFlow<AppSettings> = repository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AppSettings()
    )

    val videoCapabilities: StateFlow<VideoSettingsCapabilities> = repository.videoCapabilitiesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), VideoSettingsCapabilities())

    private val _videoProbeRunning = MutableStateFlow(false)
    val videoProbeRunning = _videoProbeRunning.asStateFlow()
    private val _videoProbeResult = MutableStateFlow<String?>(null)
    val videoProbeResult = _videoProbeResult.asStateFlow()
    private var videoProbeJob: Job? = null

    fun cancelVideoFrameRateCheck() {
        Log.i(TAG, "Cancel video capture check")
        videoProbeJob?.cancel()
    }

    fun checkVideoFrameRate(size: String, fps: Int) {
        Log.i(TAG, "Check video capture size=$size fps=$fps")
        if (_videoProbeRunning.value) return
        if (_isRecording.value || _isStreaming.value || _isStreamConnecting.value || liveStream.isReplayBuffering) {
            _videoProbeResult.value = "Stop recording, streaming, and replay buffering before checking capture support"
            return
        }
        val current = settings.value
        val caps = videoCapabilities.value
        if (fps !in caps.unverifiedFrameRates[size].orEmpty()) {
            _videoProbeResult.value = "No unverified capture configuration available"
            return
        }
        val dimensions = VIDEO_RESOLUTIONS.getValue(size)
        _videoProbeRunning.value = true
        _videoProbeResult.value = null
        videoProbeJob = viewModelScope.launch {
            try {
                val result = VideoCaptureProbe(getApplication()).run(caps.cameraKey, dimensions.first, dimensions.second, fps)
                _videoProbeResult.value = result.message
                if (result.supported) repository.saveVerifiedVideoRate(caps.cameraKey, current.codec, size, fps)
                else Log.w("VideoCaptureProbe", result.message)
            } finally {
                _videoProbeRunning.value = false
            }
        }
    }

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _streamStatus = MutableStateFlow("Idle")

    private val _isStreamConnecting = MutableStateFlow(false)
    val isStreamConnecting: StateFlow<Boolean> = _isStreamConnecting.asStateFlow()
    private val _isReconnecting = MutableStateFlow(false)
    val isReconnecting = _isReconnecting.asStateFlow()
    private var youtubeConnection: RtmpConnection? = null
    private val youtubeRetry = YouTubeRetry(viewModelScope)
    private var resumeLogWhenConnected = false

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private val screenshotFiles = ScreenshotFiles(application)
    private val screenshotUploads = ScreenshotUploads(viewModelScope, screenshotTransport,
        log = { message, error ->
            if (error == null) Log.i(SCREENSHOT_TAG, message) else Log.w(SCREENSHOT_TAG, message, error)
        })
    val screenshotStatus = screenshotUploads.status
    private var pendingSaves = 0
    private var streamMatch: StreamMatch? = null

    fun updateStreamMatch(homeTeam: String?, awayTeam: String?) {
        streamMatch = if (!homeTeam.isNullOrBlank() && !awayTeam.isNullOrBlank()) {
            StreamMatch(homeTeam, awayTeam)
        } else {
            null
        }
        liveStream.setStreamMatch(streamMatch)
    }


    fun beginScreenshot(): String? {
        if (pendingSaves >= 3) {
            Log.w(SCREENSHOT_TAG, "Capture rejected: $pendingSaves local saves pending")
            _messages.tryEmit("Screenshot failed: capture capacity reached")
            return null
        }
        pendingSaves++
        return screenshotUploads.captureStarted().also {
            Log.i(SCREENSHOT_TAG, "Capture $it started (build ${BuildConfig.VERSION_NAME}/" +
                "${BuildConfig.VERSION_CODE} ${BuildConfig.BUILD_TYPE})")
        }
    }

    fun screenshotCaptureFailed(captureId: String, reason: String) {
        Log.w(SCREENSHOT_TAG, "Capture $captureId failed before save: $reason")
        pendingSaves--
        screenshotUploads.captureFailed(captureId, reason)
    }

    /** Shared successful camera-roll completion path; takes ownership of the captured bitmap. */
    fun saveScreenshot(bitmap: Bitmap, png: Boolean, quality: Int, captureId: String) {
        if (!viewModelScope.isActive) {
            bitmap.recycle()
            screenshotCaptureFailed(captureId, "Capture owner released")
            return
        }
        viewModelScope.launch {
            try {
                val saved = withContext(NonCancellable + Dispatchers.IO) {
                    try {
                        screenshotFiles.save(
                            bitmap,
                            png,
                            quality,
                            liveStream.currentStorageSession() ?: StreamStorageSession.create(streamMatch)
                        )
                    } finally {
                        bitmap.recycle()
                    }
                }
                val capture = screenshotUploads.captureCompleted(captureId)
                if (capture != null) screenshotUploads.enqueue(capture) { screenshotFiles.prepare(saved) }
            } catch (e: IOException) {
                Log.e(SCREENSHOT_TAG, "Local screenshot save failed", e)
                screenshotUploads.captureFailed(captureId, e.message ?: "Cannot save screenshot")
            } catch (e: RuntimeException) {
                // MediaStore reports security/state faults as runtime exceptions; never crash capture.
                Log.e(SCREENSHOT_TAG, "Local screenshot save failed", e)
                screenshotUploads.captureFailed(captureId, e.message ?: e.javaClass.simpleName)
            } finally {
                pendingSaves--
            }
        }
    }

    /** One-off user-facing messages (connection, encoder and recording failures). */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var activeConnectionTitle = ""
    private var splitJob: Job? = null

    /** Stream lifecycle events; internal so device tests can drive the real streaming state. */
    internal val streamEvents: LiveStreamController.Listener = object : LiveStreamController.Listener {
        override fun onStreamConnected() {
            youtubeRetry.cancel()
            _isReconnecting.value = false
            if (youtubeConnection != null) {
                if (resumeLogWhenConnected) {
                    Log.streamConnected()
                    resumeLogWhenConnected = false
                }
                Log.i(TAG, "YouTube ingestion connected; broadcast has not necessarily started")
            } else {
                Log.streamConnected()
            }
            _isStreamConnecting.value = false
            _isStreaming.value = true
            _streamStatus.value = if (youtubeConnection != null)
                "Connected to YouTube (check broadcast status)" else "Live: $activeConnectionTitle"
        }

        override fun onStreamFailed(reason: String) = handleConnectionLoss(reason)

        override fun onStreamDisconnected() {
            handleConnectionLoss("Disconnected from server")
        }

        override fun onRecordingError(reason: String) {
            Log.e(TAG, "Recording error: $reason")
            if (_isRecording.value) stopRecording()
            _messages.tryEmit("Recording error: $reason")
        }

        override fun onEncoderError(reason: String) {
            cancelYouTubeRetry()
            Log.e(TAG, "Encoder error: $reason")
            liveStream.stopLocalReplayBuffer()
            liveStream.stopStream()
            if (_isRecording.value) stopRecording()
            reportStreamError("Encoder error: $reason")
        }

        override fun onOverlayFailed(id: String, reason: String) {
            Log.e(TAG, "Overlay $id failed: $reason")
            _messages.tryEmit("Overlay \"$id\" disabled: $reason")
        }
        override fun onReplayError(reason: String) {
            Log.e(TAG, "Replay error: $reason")
            _messages.tryEmit("Replay error: $reason")
        }
    }

    private val liveStream: LiveStreamController = LiveStreamController(application, streamEvents)

    /** CameraX output the UI binds; camera frames land in the compositor's texture through it. */
    val videoOutput: CameraXFrameSource = liveStream.videoOutput
    /**
     * True while the compositor has a destination for camera frames — the preview, an encoder, or
     * both. The camera binding has to cover exactly this, so it is what the UI rebinds on.
     */
    val cameraFramesWanted: StateFlow<Boolean> = videoOutput.active

    /** Encoder frame rate, outgoing bitrate, and total bytes sent for the current stream. */
    val streamMetrics: StateFlow<StreamMetrics> = liveStream.streamMetrics

    /** Camera-to-GL throughput, used by the preview overlay to show where the frames are going. */
    val compositorMetrics: StateFlow<CompositorMetrics> = liveStream.compositorMetrics
    val lastComposedFrameAtElapsedMillis: Long
        get() = liveStream.lastComposedFrameAtElapsedMillis
    val replayPlaying = liveStream.replayPlaying
    val localReplayState = liveStream.localReplayState
    val savedReplays = liveStream.savedReplays
    fun returnToLive() {
        Log.i(TAG, "Return to live requested")
        liveStream.stopReplayPlayback()
    }

    fun toggleLocalReplayBuffer() {
        Log.i(TAG, "Toggle local replay buffer enabled=${localReplayState.value.enabled}")
        if (localReplayState.value.enabled) {
            liveStream.stopLocalReplayBuffer()
        } else if (_videoProbeRunning.value) {
            _messages.tryEmit("Wait for the camera capture check to finish")
        } else {
            val current = settings.value
            liveStream.startLocalReplayBuffer(current, liveStream.sensorFps(current))
                ?.let { _messages.tryEmit(it) }
        }
    }

    fun saveLocalReplay() {
        Log.i(TAG, "Save local replay requested")
        liveStream.saveLocalReplay()
    }

    fun playSavedReplay(captureId: String) {
        Log.i(TAG, "Play saved replay id=$captureId")
        if (_videoProbeRunning.value) {
            _messages.tryEmit("Wait for the camera capture check to finish")
            return
        }
        val current = settings.value
        liveStream.playSavedReplay(captureId, current, liveStream.sensorFps(current))
            ?.let { _messages.tryEmit(it) }
    }

    /** Hands the overlay configuration to the GPU compositor, which owns the WebViews and textures. */
    fun setOverlays(specs: List<OverlaySpec>) = liveStream.setOverlays(specs)


    /**
     * The activity's window token, needed before an overlay window can be opened on its virtual
     * display. The window only exists after the first layout pass, so this can arrive late.
     */
    fun setOverlayWindowToken(token: Any?) = liveStream.setOverlayWindowToken(token)

    /** The on-screen preview renders the same composite that is encoded. */
    fun setPreviewSurface(surface: Surface?, width: Int, height: Int) {
        liveStream.setPreviewSurface(surface, width, height)
    }

    /** The WebView backing an HTML overlay, so telemetry can poll it. Null for image overlays. */
    fun overlayWebView(id: String): WebView? = liveStream.overlayWebView(id)?.webView

    /** Microphone PPM readings (dBFS per channel). */
    val audioLevels: StateFlow<AudioLevels> = liveStream.audioLevels
    val audioInputSource: StateFlow<AudioInputSource> = liveStream.audioInputSource

    /** Background music that replaces the microphone while it is muted. */
    val musicState: StateFlow<MusicState> = liveStream.musicPlayer.state

    fun toggleMusicPlayback() {
        Log.i(TAG, "Toggle music playback")
        liveStream.musicPlayer.playPause()
    }
    fun skipToNextTrack() {
        Log.i(TAG, "Music next track")
        liveStream.musicPlayer.next()
    }
    fun skipToPreviousTrack() {
        Log.i(TAG, "Music previous track")
        liveStream.musicPlayer.previous()
    }

    private val _musicFolderSaving = MutableStateFlow(false)
    val musicFolderSaving = _musicFolderSaving.asStateFlow()
    private val _musicFolderError = MutableStateFlow<String?>(null)
    val musicFolderError = _musicFolderError.asStateFlow()

    fun updateMusicFolder(uri: Uri?) = viewModelScope.launch {
        if (_musicFolderSaving.value) return@launch
        _musicFolderSaving.value = true
        _musicFolderError.value = null
        try {
            withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                val oldUri = repository.settingsFlow.first().musicFolderUri
                val name = if (uri == null) {
                    MusicPlayer.MUSIC_RELATIVE_PATH
                } else {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val document = DocumentsContract.buildDocumentUriUsingTree(
                        uri, DocumentsContract.getTreeDocumentId(uri)
                    )
                    val projection = arrayOf(
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE
                    )
                    val cursor = resolver.query(document, projection, null, null, null)
                        ?: throw IOException("The folder provider returned no cursor")
                    cursor.use {
                        if (!it.moveToFirst() ||
                            it.getString(1) != DocumentsContract.Document.MIME_TYPE_DIR
                        ) throw IOException("The selected folder is unavailable")
                        it.getString(0)?.takeIf(String::isNotBlank) ?: uri.toString()
                    }
                }
                repository.updateMusicFolder(uri?.toString().orEmpty(), name)
                if (oldUri.isNotEmpty() && oldUri != uri?.toString()) {
                    try {
                        resolver.releasePersistableUriPermission(
                            oldUri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (e: SecurityException) {
                        Log.w("MusicPlayer", "The previous folder permission was already revoked", e)
                    }
                }
            }
        } catch (e: SecurityException) {
            reportMusicFolderError(e)
        } catch (e: IOException) {
            reportMusicFolderError(e)
        } catch (e: IllegalArgumentException) {
            reportMusicFolderError(e)
        } finally {
            _musicFolderSaving.value = false
        }
    }

    private fun reportMusicFolderError(error: Exception) {
        Log.w("MusicPlayer", "Could not save the music folder", error)
        _musicFolderError.value = "Could not access or save this folder. Please choose it again."
    }

    private val levelMonitoringEnabled = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            repository.settingsFlow.map { it.overlayItems }.distinctUntilChanged()
                .collect {
                    liveStream.setClockOverlays(it)
                    screenshotUploads.configure(it.screenshotTarget { message -> Log.i(SCREENSHOT_TAG, message) })
                }
        }
        viewModelScope.launch {
            repository.settingsFlow.map { it.musicFolderUri to it.audioMuted }
                .distinctUntilChanged().collect { (folder, muted) ->
                    liveStream.musicPlayer.setFolder(folder)
                    liveStream.setAudioMuted(muted)
                }
        }
        viewModelScope.launch {
            settings.map { GpuPipeline.outputSize(it) }.distinctUntilChanged().collect { (width, height) ->
                liveStream.setOutputSize(width, height)
            }
        }
        viewModelScope.launch {
            combine(levelMonitoringEnabled, settings) { enabled, s -> if (enabled) s else null }
                .distinctUntilChanged { a, b ->
                    // Null (monitoring disabled) is already distinguished by the nullable comparisons.
                    a?.audioSampleRate == b?.audioSampleRate &&
                        a?.audioChannels == b?.audioChannels
                }
                .collect { liveStream.setLevelMonitoring(it) }
        }
    }

    /** Meters the microphone while idle; enable only while the preview is visible. */
    fun setAudioLevelMonitoring(enabled: Boolean) {
        levelMonitoringEnabled.value = enabled
    }

    fun updateVideoSize(size: String) = viewModelScope.launch { repository.updateVideoSize(size) }
    fun updateFramerate(fps: Int) = viewModelScope.launch { repository.updateFramerate(fps) }
    fun updateAudioMuted(muted: Boolean) = viewModelScope.launch {
        liveStream.setAudioMuted(muted, userAction = true)
        repository.updateAudioMuted(muted)
    }

    fun updateCamera(cameraId: String, lens: Int) = viewModelScope.launch { repository.updateCamera(cameraId, lens) }
    fun updateCameraZoomRatio(zoomRatio: Float) = viewModelScope.launch {
        repository.updateCameraZoomRatio(zoomRatio)
    }

    fun saveConnections(connections: List<RtmpConnection>) = viewModelScope.launch { repository.saveConnections(connections) }
    fun saveActiveConnectionId(id: String) = viewModelScope.launch { repository.saveActiveConnectionId(id) }
    fun saveOverlays(overlays: List<OverlayItemConfig>) = viewModelScope.launch { repository.saveOverlays(overlays) }
    fun updateOverlayFpsDivisor(divisor: Int) = viewModelScope.launch { repository.updateOverlayFpsDivisor(divisor) }

    fun updateVideoSettings(
        focusMode: String,
        whiteBalance: String,
        antiFlicker: String,
        exposure: Int,
        encoder: String,
        eis: Boolean,
        ois: Boolean
    ) = viewModelScope.launch {
        repository.updateVideoSettings(focusMode, whiteBalance, antiFlicker, exposure, encoder, eis, ois)
    }

    fun updateAudioSettings(
        source: String,
        channels: String,
        bitrate: Int,
        sampleRate: Int,
        gain: Float,
        aec: Boolean,
        ns: Boolean,
        wn: Boolean
    ) = viewModelScope.launch {
        repository.updateAudioSettings(source, channels, bitrate, sampleRate, gain, aec, ns, wn)
    }

    fun updateRecordingSettings(
        split: Boolean,
        duration: Int,
        format: String,
        quality: Int
    ) = viewModelScope.launch {
        repository.updateRecordingSettings(split, duration, format, quality)
    }

    fun toggleStreaming() {
        Log.i(TAG, "Toggle stream live=${_isStreaming.value} connecting=${_isStreamConnecting.value}")
        if (_isStreaming.value || _isStreamConnecting.value) {
            liveStream.stopStream()
            Log.streamStopped()
            resetStreamState("Idle")
            return
        }
        val current = settings.value
        val connection = current.connections.firstOrNull { it.id == current.activeConnectionId }
            ?: current.connections.firstOrNull()
        if (connection == null) {
            reportStreamError("No RTMP connection configured")
            return
        }
        startConnection(connection)
    }

    fun stopStreamingAndRecording() {
        cancelYouTubeRetry()
        if (_isStreaming.value || _isStreamConnecting.value) {
            liveStream.stopStream()
            Log.streamStopped()
            resetStreamState("Idle")
        }
        if (_isRecording.value) stopRecording()
    }

    fun startYouTubeStream(destination: com.example.dutch_ice_hockey_streamer.youtube.YouTubeDestination): Boolean {
        if (_isStreaming.value || _isStreamConnecting.value) {
            _messages.tryEmit("Stop the current stream before starting another broadcast.")
            return false
        }
        if (settings.value.codec != "H264") {
            _messages.tryEmit("Select H.264 in Video settings before streaming to YouTube.")
            return false
        }
        youtubeConnection = RtmpConnection("youtube", "YouTube", destination.url, destination.key)
        startConnection(checkNotNull(youtubeConnection))
        if (!_isStreamConnecting.value) cancelYouTubeRetry()
        return _isStreamConnecting.value
    }

    fun startRecordingForResume(): String? = if (_isRecording.value) null else startRecording()

    fun startRecordingForGoLive(): String? {
        if (!_isStreaming.value) return "The YouTube video connection is not active."
        return if (_isRecording.value) null else startRecording()
    }

    fun onYouTubeLiveRequested() {
        Log.streamConnected()
        Log.i(TAG, "YouTube live transition accepted; logged elapsed time is approximate")
    }

    fun onYouTubeBroadcastResumed() {
        resumeLogWhenConnected = true
        Log.w(TAG, "Broadcast resume requested; stream elapsed logging restarts after ingestion reconnects")
    }

    private fun startConnection(connection: RtmpConnection) {
        val current = settings.value
        val url = buildPublishUrl(connection).getOrElse {
            reportStreamError(it.message ?: "Invalid RTMP URL")
            return
        }
        activeConnectionTitle = connection.title
        Log.i(TAG, "Stream connection requested id=${connection.id}; " +
            "size=${current.videoSize} fps=${current.framerate} codec=${current.codec}")
        val error = liveStream.startStream(url, current, liveStream.sensorFps(current))
        if (error != null) {
            if (_isReconnecting.value) scheduleYouTubeRetry(error) else reportStreamError(error)
            return
        }
        _isStreamConnecting.value = true
        _streamStatus.value = "Connecting to ${connection.title}…"
    }

    private fun handleConnectionLoss(reason: String) {
        if (youtubeConnection == null) {
            liveStream.stopStream()
            reportStreamError(reason)
            return
        }
        if (reason.contains("Authentication rejected", ignoreCase = true)) {
            cancelYouTubeRetry()
            liveStream.stopStream(keepPrepared = true)
            reportStreamError(reason)
            return
        }
        liveStream.stopStream(keepPrepared = true)
        scheduleYouTubeRetry(reason)
    }

    private fun scheduleYouTubeRetry(reason: String) {
        if (youtubeConnection == null) return
        _isStreaming.value = false
        _isStreamConnecting.value = true
        _isReconnecting.value = true
        youtubeRetry.schedule(onWaiting = { attempt, wait ->
            Log.w(TAG, "YouTube connection lost; retry $attempt in ${wait / 1000}s: $reason")
            _streamStatus.value = "Reconnecting to YouTube…"
            _messages.tryEmit("YouTube connection lost. Retrying in ${wait / 1000}s.")
        }, onRetry = { youtubeConnection?.let(::startConnection) })
    }

    private fun cancelYouTubeRetry() {
        youtubeRetry.cancel()
        youtubeConnection = null
        resumeLogWhenConnected = false
        _isReconnecting.value = false
    }

    fun toggleRecording() {
        Log.i(TAG, "Toggle recording active=${_isRecording.value}")
        if (_isRecording.value) {
            stopRecording()
            return
        }
        startRecording()?.let { _messages.tryEmit(it) }
    }

    private fun startRecording(): String? {
        val current = settings.value
        val error = liveStream.startRecording(current, liveStream.sensorFps(current))
        if (error != null) Log.e(TAG, "Recording start failed: $error")
        else Log.i(TAG, "Recording started")
        if (error == null) {
            _isRecording.value = true
            startSplitTimer()
        }
        return error
    }

    /** While recording, rolls over to a new file every section when splitting is enabled. */
    private fun startSplitTimer() {
        splitJob?.cancel()
        splitJob = viewModelScope.launch {
            // Restart the countdown whenever the split settings change mid-recording.
            settings.map { it.splitStream to it.sectionDurationMinutes }
                .distinctUntilChanged()
                .collectLatest { (split, minutes) ->
                    if (!split || minutes <= 0) return@collectLatest
                    while (this@launch.isActive && _isRecording.value) {
                        delay(minutes.minutes)
                        if (!_isRecording.value) break
                        liveStream.splitRecording()?.let(::publishRecording)
                    }
                }
        }
    }

    fun onCameraBindFailed(reason: String) {
        cancelYouTubeRetry()
        Log.e(TAG, "Camera bind failed: $reason")
        liveStream.stopLocalReplayBuffer()
        liveStream.stopStream()
        if (_isRecording.value) stopRecording()
        if (_isStreaming.value || _isStreamConnecting.value) reportStreamError("Camera error: $reason")
        else _messages.tryEmit("Camera error: $reason")
    }

    private fun stopRecording() {
        Log.i(TAG, "Stop recording")
        splitJob?.cancel()
        splitJob = null
        val file = liveStream.stopRecording()
        _isRecording.value = false
        if (file != null) publishRecording(file)
    }

    private fun publishRecording(file: File) {
        viewModelScope.launch {
            val session = liveStream.takeRecordingSession(file)
            val saved = withContext(Dispatchers.IO) { publishToMovies(file, session) }
            if (saved) Log.i(TAG, "Recording published to Movies file=${file.name}")
            else Log.e(TAG, "Recording publish failed file=${file.name}")
            try {
                if (Log.publishGameToDocuments(getApplication(), session)) {
                    Log.i(TAG, "Game log published to Documents file=${session.logName()}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Game log publish failed file=${session.logName()}", e)
                _messages.tryEmit("Could not save the game log to Documents; the private game log remains available.")
            }
            _messages.tryEmit(if (saved) "Recording saved to Movies" else "Could not save recording")
        }
    }

    private fun publishToMovies(file: File, session: StreamStorageSession): Boolean {
        if (!file.exists() || file.length() == 0L) {
            file.delete()
            return false
        }
        val resolver = getApplication<Application>().contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, session.mediaPath("Recording"))
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                ?: throw IOException("Cannot open MediaStore output")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            file.delete()
            true
        } catch (e: IOException) {
            Log.e(TAG, "Failed to publish recording", e)
            resolver.delete(uri, null, null)
            false
        }
    }

    private fun resetStreamState(status: String) {
        _isStreaming.value = false
        _isStreamConnecting.value = false
        _streamStatus.value = status
    }

    private fun reportStreamError(reason: String) {
        Log.e("StreamingViewModel", "Reported stream error: $reason")
        Log.streamStopped()
        resetStreamState("Stream error: $reason")
        _messages.tryEmit("Stream error: $reason")
    }

    override fun onCleared() {
        cancelYouTubeRetry()
        Log.i(TAG, "Streaming owner released")
        liveStream.release()
    }

    companion object {
        private const val TAG = "StreamingViewModel"
        private const val SCREENSHOT_TAG = "ScreenshotUpload"

        /** Combines the server URL with the stream key and checks that a key is present. */
        fun buildPublishUrl(connection: RtmpConnection): Result<String> {
            val base = connection.url.trim()
            if (!base.startsWith("rtmp://", ignoreCase = true) && !base.startsWith("rtmps://", ignoreCase = true)) {
                return Result.failure(IllegalArgumentException("URL must start with rtmp:// or rtmps://"))
            }
            val key = connection.streamKey.trim()
            val url = if (key.isEmpty()) base else base.trimEnd('/') + "/" + key
            val pathSegments = url.substringAfter("://").substringAfter('/', "")
                .split('/').filter { it.isNotBlank() }
            if (pathSegments.size < 2) {
                return Result.failure(IllegalArgumentException("Missing stream key for \"${connection.title}\""))
            }
            return Result.success(url)
        }
    }
}
