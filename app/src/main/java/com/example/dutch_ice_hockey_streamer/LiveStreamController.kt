package com.example.dutch_ice_hockey_streamer

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.view.Surface
import com.example.dutch_ice_hockey_streamer.pipeline.CaptureFpsRange
import com.example.dutch_ice_hockey_streamer.pipeline.GpuPipeline
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.io.File
import java.time.LocalDateTime

private const val CLOCK_TAG = "ClockSync"

internal fun startOptionalReplayForRecording(
    shouldStart: Boolean,
    start: () -> String?,
    report: (String) -> Unit
): Boolean {
    if (!shouldStart) return false
    val error = start()
    if (error == null) return true
    report("Recording started, but local replay could not start: $error")
    return false
}

data class StreamMetrics(
    val deliveredFps: Int? = null,
    val encodedBitrateEstimateBps: Int? = null,
    val networkSendBps: Long? = null,
    val totalBytesSent: Long? = null
)

/**
 * Owns the GPU video pipeline and the microphone side of the stream.
 *
 * Video is composed on the device GPU — camera frame plus overlay quads — straight into the
 * MediaCodec surface; RootEncoder still handles audio, RTMP publishing and MP4 muxing. Keeping this
 * class as the single owner means the UI never touches an encoder: it hands over overlays, a
 * preview surface and start/stop intents, and reads state back.
 */
class LiveStreamController(
    context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onStreamConnected()
        fun onStreamFailed(reason: String)
        fun onStreamDisconnected()
        fun onRecordingError(reason: String)
        fun onEncoderError(reason: String)
        fun onOverlayFailed(id: String, reason: String)
        fun onReplayError(reason: String) {}
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var monitoringSettings: AppSettings? = null
    private val clockScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val clockSync = ClockSynchronizer(
        clockScope,
        OverlayClockClient(log = { message, error -> Log.d(CLOCK_TAG, message, error) }),
        log = { Log.d(CLOCK_TAG, it) }
    )
    val clockSyncStatus = clockSync.status

    private val levelMeter = AudioLevelMeter()
    private val microphone = RearMicrophoneSource(appContext, levelMeter::updateInputSource)

    /** Background music that replaces the microphone while it is muted. */
    val musicPlayer = MusicPlayer(appContext)
    private val meteringEffect = MeteringMuteEffect(levelMeter, musicPlayer)
    private val levelMonitor = MicrophoneLevelMonitor(appContext, levelMeter)

    /** Live microphone PPM readings, available while monitoring or encoding. */
    val audioLevels: StateFlow<AudioLevels> = levelMeter.levels
    val audioInputSource: StateFlow<AudioInputSource> = levelMeter.inputSource

    private val pipeline = GpuPipeline(
        appContext = appContext,
        microphone = microphone,
        listener = object : GpuPipeline.Listener {
            override fun onStreamConnected() = onMain { listener.onStreamConnected() }
            override fun onStreamFailed(reason: String) = onMain { listener.onStreamFailed(reason) }
            override fun onStreamDisconnected() = onMain { listener.onStreamDisconnected() }
            override fun onRecordingError(reason: String) = onMain { listener.onRecordingError(reason) }
            override fun onEncoderError(reason: String) = onMain { listener.onEncoderError(reason) }
            override fun onOverlayFailed(id: String, reason: String) = onMain {
                listener.onOverlayFailed(id, reason)
            }
            override fun onReplayError(reason: String) = onMain { listener.onReplayError(reason) }
        }
    )

    /** The CameraX use case input the UI binds; camera frames go directly into the compositor. */
    val videoOutput get() = pipeline.videoSource

    val streamMetrics: StateFlow<StreamMetrics> = pipeline.streamMetrics
    val compositorMetrics get() = pipeline.compositorMetrics
    val lastComposedFrameAtElapsedMillis get() = pipeline.lastComposedFrameAtElapsedMillis

    val isStreaming: Boolean get() = pipeline.isStreaming
    val isRecording: Boolean get() = pipeline.isRecording
    val isReplayBuffering: Boolean get() = pipeline.isReplayBuffering
    val replayPlaying get() = pipeline.replayPlaying
    val localReplayState get() = pipeline.localReplayState
    val savedReplays get() = pipeline.savedReplays
    private var streamMatch: StreamMatch? = null
    private var recordingSession: StreamStorageSession? = null
    private val recordingSessions = mutableMapOf<String, StreamStorageSession>()
    private var replayStartedWithRecording = false

    init {
        microphone.setAudioEffect(meteringEffect)
        combine(localReplayState, replayPlaying) { _, _ -> }
            .onEach { if (!isReplayBuffering) resumeMonitorIfIdle() }.launchIn(clockScope)
    }

    // ---------------------------------------------------------------- overlays and preview

    fun setOverlays(specs: List<OverlaySpec>) = pipeline.setOverlays(specs)

    /** The activity window token the overlay windows are added with. */
    fun setOverlayWindowToken(token: Any?) = pipeline.setOverlayWindowToken(token)

    /**
     * The composited frame size. It is applied as soon as the settings change, not when a stream is
     * prepared, because the idle preview composes at the same size.
     */
    fun setOutputSize(width: Int, height: Int) = pipeline.setOutputSize(width, height)

    /** The on-screen preview is the same composite that is encoded, so it is just another target. */
    fun setPreviewSurface(surface: Surface?, width: Int, height: Int) =
        pipeline.setPreviewSurface(surface, width, height)

    fun overlayWebView(id: String) = pipeline.overlayWebView(id)

    // ------------------------------------------------------------------ stream and recorder

    /** Starts publishing. Returns an error message, or null once the connection attempt has started. */
    fun startStream(url: String, settings: AppSettings, fps: Int): String? {
        if (isStreaming) return null
        prepareIfIdle(settings, fps)?.let { return it }
        return pipeline.startStream(url).also {
            if (it != null) resumeMonitorIfIdle()
        }
    }

    fun stopStream(keepPrepared: Boolean = false) {
        pipeline.stopStream(keepPrepared)
        if (!keepPrepared) resumeMonitorIfIdle()
    }

    /** Starts local recording. Returns an error message or null on success. */
    fun startRecording(settings: AppSettings, fps: Int): String? {
        if (isRecording) return null
        prepareIfIdle(settings, fps)?.let { return it }
        val session = StreamStorageSession.create(
            streamMatch,
            gameLogName = Log.currentActiveGameLogName()
        )
        val shouldStartReplay = !localReplayState.value.enabled
        pipeline.configureLocalReplayStorage(session)
        val file = newRecordingFile(session)
        val error = pipeline.startRecording(file.absolutePath)
        if (error != null) {
            recordingSessions.remove(file.absolutePath)
            file.delete()
            resumeMonitorIfIdle()
        } else {
            recordingSession = session
            replayStartedWithRecording = startOptionalReplayForRecording(
                shouldStartReplay, pipeline::startLocalReplayBuffer, listener::onReplayError
            )
        }
        return error
    }

    /**
     * Closes the current MP4 and continues recording into a new one while the encoders keep
     * running. The new file starts at the next keyframe, which is requested immediately.
     * Returns the finished file, or null if not recording.
     */
    fun splitRecording(): File? {
        val session = checkNotNull(recordingSession) { "Recording session is unavailable" }
        val next = newRecordingFile(session)
        return pipeline.splitRecording(next.absolutePath).also {
            if (!isRecording) recordingSessions.remove(next.absolutePath)
        }
    }

    private fun newRecordingFile(session: StreamStorageSession): File {
        val dir = appContext.getExternalFilesDirs(Environment.DIRECTORY_MOVIES)
            .filterNotNull()
            .firstOrNull { candidate ->
                Environment.getExternalStorageState(candidate) == Environment.MEDIA_MOUNTED &&
                    (candidate.isDirectory || candidate.mkdirs()) &&
                    candidate.canWrite()
            }
            ?: appContext.filesDir.also {
                Log.w("RecordingStorage", "External storage unavailable; using internal storage")
            }
        return File(dir, session.recordingName()).also {
            recordingSessions[it.absolutePath] = session
        }
    }

    fun takeRecordingSession(file: File): StreamStorageSession =
        recordingSessions.remove(file.absolutePath)
            ?: recordingSession
            ?: StreamStorageSession.create(streamMatch, LocalDateTime.now())

    fun currentStorageSession(): StreamStorageSession? = recordingSession

    fun setStreamMatch(match: StreamMatch?) {
        streamMatch = match
        currentStorageSession()?.let(pipeline::configureLocalReplayStorage)
    }

    /** Stops recording and returns the finished MP4 file, if any. */
    fun stopRecording(): File? {
        val file = pipeline.stopRecording()
        recordingSession = null
        if (replayStartedWithRecording) {
            pipeline.stopLocalReplayBuffer()
            replayStartedWithRecording = false
        }
        resumeMonitorIfIdle()
        return file
    }

    fun stopReplayPlayback() = pipeline.stopReplayPlayback()

    fun startLocalReplayBuffer(settings: AppSettings, fps: Int): String? {
        prepareIfIdle(settings, fps)?.let { return it }
        val session = recordingSession ?: StreamStorageSession.create(streamMatch)
        pipeline.configureLocalReplayStorage(session)
        return pipeline.startLocalReplayBuffer().also { if (it != null) resumeMonitorIfIdle() }
    }

    fun stopLocalReplayBuffer() {
        pipeline.stopLocalReplayBuffer()
        resumeMonitorIfIdle()
    }

    fun saveLocalReplay() = pipeline.saveLocalReplay()

    fun playSavedReplay(captureId: String, settings: AppSettings, fps: Int): String? {
        prepareIfIdle(settings, fps)?.let { return it }
        pipeline.playSavedReplay(captureId)
        return null
    }

    // Muting is applied inside the metering effect so the meter still sees the microphone input.
    fun setAudioMuted(muted: Boolean, userAction: Boolean = false) {
        Log.d(CLOCK_TAG, "Microphone muted=$muted userAction=$userAction " +
            "(streaming=$isStreaming, recording=$isRecording)")
        meteringEffect.muted = muted
        musicPlayer.setActive(muted)
        clockSync.setMicrophoneMuted(muted, userAction)
    }

    fun setClockOverlays(overlays: List<OverlayItemConfig>) {
        clockSync.setTarget(overlays.clockTarget { Log.d(CLOCK_TAG, it) })
    }

    /** Enables the idle-time microphone meter; pass null to stop it (e.g. when the UI is hidden). */
    fun setLevelMonitoring(settings: AppSettings?) {
        monitoringSettings = settings
        if (settings == null) levelMonitor.stop() else resumeMonitorIfIdle()
    }

    fun release() {
        clockSync.close()
        clockScope.cancel()
        levelMonitor.stop()
        musicPlayer.release()
        pipeline.dispose()
    }

    // ------------------------------------------------------------------------- internals

    private fun resumeMonitorIfIdle() {
        val settings = monitoringSettings ?: return
        if (isStreaming || isRecording || isReplayBuffering) return
        levelMonitor.start(settings.audioSampleRate, !settings.audioChannels.equals("Mono", true))
    }

    /**
     * The pipeline is built lazily on the first stream or recording and torn down once neither
     * needs it, so an idle app holds no encoder and no GL context.
     */
    private fun prepareIfIdle(settings: AppSettings, fps: Int): String? {
        if (isStreaming || isRecording || isReplayBuffering) return null
        // Release the microphone so the encoder can open it; the effect takes over metering.
        levelMonitor.stop()
        levelMeter.channels = if (settings.audioChannels.equals("Mono", true)) 1 else 2
        musicPlayer.configure(settings.audioSampleRate, levelMeter.channels)
        setAudioMuted(settings.audioMuted)
        return pipeline.prepare(settings, fps).also { if (it != null) resumeMonitorIfIdle() }
    }

    /** The FPS range the sensor can actually deliver, falling back to the requested setting. */
    fun sensorFps(settings: AppSettings): Int {
        val cameraId = pipeline.videoSource.boundCameraId ?: settings.cameraId
        val range = CaptureFpsRange.select(
            CaptureFpsRange.availableRanges(appContext, cameraId),
            settings.framerate
        )
        return CaptureFpsRange.effectiveFps(range?.upper, settings.framerate)
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post { block() }
    }
}