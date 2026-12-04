package com.example.dutch_ice_hockey_streamer.pipeline

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.view.Surface
import com.example.dutch_ice_hockey_streamer.AppSettings
import com.example.dutch_ice_hockey_streamer.StreamStorageSession
import com.example.dutch_ice_hockey_streamer.StreamMetrics
import com.example.dutch_ice_hockey_streamer.replay.ReplayClip
import com.example.dutch_ice_hockey_streamer.replay.LocalReplayBuffer
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec
import com.pedro.common.AudioCodec
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.common.TimeUtils
import com.pedro.encoder.CodecErrorCallback
import com.pedro.encoder.audio.AudioEncoder
import com.pedro.encoder.audio.GetAudioData
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.utils.CodecUtil
import com.pedro.library.base.recording.RecordController
import com.pedro.library.util.AndroidMuxerRecordController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.ByteBuffer

/**
 * Ties the GPU compositor to the encoders and to the two outputs.
 *
 * ```
 * CameraX ──► FrameCompositor (one GL pass) ──► SurfaceVideoEncoder (surface input)
 *                                                     ├──► RtmpPublisher
 *                                                     └──► AndroidMuxerRecordController
 * MicrophoneSource ──► AudioEncoder ─────────────────────────┘
 * ```
 *
 * Audio deliberately stays on RootEncoder's encoder, and so do RTMP publishing and MP4 muxing; only
 * the video path is GPU-native here.
 */
class GpuPipeline(
    private val appContext: android.content.Context,
    private val microphone: AudioSource,
    private val listener: Listener,
    private val localReplay: LocalReplayBuffer = LocalReplayBuffer(appContext)
) {

    interface Listener {
        fun onStreamConnected()
        fun onStreamFailed(reason: String)
        fun onStreamDisconnected()
        fun onRecordingError(reason: String)
        fun onEncoderError(reason: String)
        fun onOverlayFailed(id: String, reason: String)
        fun onReplayError(reason: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Set before any deliberate teardown so the publisher can tell a stop from a dropped link. */
    @Volatile
    private var stopRequested = false

    private val connectChecker = PipelineConnectChecker(listener, ::isStopRequested, ::onNetworkSend, ::streamConnected)

    private val publisher: RtmpPublisher = RtmpPublisher(connectChecker)

    init {
        // The checker needs the publisher's byte counter and the publisher needs the checker, so the
        // link is made here: an explicit property type is what lets the compiler order the two.
        connectChecker.bytesSent = publisher::bytesSend
    }

    private fun isStopRequested() = stopRequested
    private fun streamConnected() {
        videoEncoder.requestKeyFrame()
        listener.onStreamConnected()
    }

    private fun onNetworkSend(sendBps: Long, totalBytes: Long) {
        _streamMetrics.value = _streamMetrics.value.copy(
            networkSendBps = sendBps,
            totalBytesSent = totalBytes
        )
    }

    /**
     * The hosting activity's window token, published by the UI. Overlay windows on a virtual
     * display are refused without one, and this is the only token the app has.
     */
    @Volatile
    var overlayWindowToken: Any? = null
        private set

    val compositor = FrameCompositor(
        appContext = appContext,
        windowToken = { overlayWindowToken },
        onOverlayFailed = { id, reason -> onMain { listener.onOverlayFailed(id, reason) } }
    )

    val videoSource = CameraXFrameSource(compositor)

    // Held directly so a recording can roll over to a new file without restarting the encoders.
    private val recordController: RecordController = AndroidMuxerRecordController()

    private var recordingFile: File? = null
    private var muxedFrames = 0
    private var audioBuffers = 0
    private var pcmFrames = 0L
    private val _replayPlaying = MutableStateFlow(false)
    val replayPlaying = _replayPlaying.asStateFlow()
    val localReplayState = localReplay.state
    val savedReplays = localReplay.clips
    @Volatile private var replayVideoFormat: MediaFormat? = null
    @Volatile private var replayAudioFormat: MediaFormat? = null
    private var playbackRequest = 0L
    @Volatile private var replayPlayer: ReplayPlayer? = null
    @Volatile private var replayStartNanos = Long.MAX_VALUE
    @Volatile private var replayEndNanos = Long.MIN_VALUE
    private var replayEncoderSurface: Surface? = null
    private var captureSampleRate = 0
    private var captureChannels = 0
    private var captureAudioBitrate = 0
    private var captureFps = 0
    private var replayVideoWidth = 0
    private var replayVideoHeight = 0
    val isReplayBuffering: Boolean
        get() = localReplayState.value.enabled || _replayPlaying.value

    private val replayVideoEncoder = SurfaceVideoEncoder(object : SurfaceVideoEncoder.Listener {
        override fun onVideoFormat(format: MediaFormat) {
            replayVideoFormat = format
            localReplay.setVideoFormat(format)
        }
        override fun onCodecConfig(csd0: ByteBuffer, csd1: ByteBuffer?, csd2: ByteBuffer?) = Unit
        override fun onEncodedFrame(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            localReplay.sendVideo(buffer, info)
        }
        override fun onEncoderError(reason: String) = onMain {
            stopAllReplay("Local replay video encoder failed: $reason")
            listener.onReplayError("Local replay video encoder failed: $reason")
        }
    })
    private val replayAudioEncoder = AudioEncoder(object : GetAudioData {
        override fun onAudioFormat(mediaFormat: MediaFormat) {
            replayAudioFormat = mediaFormat
            localReplay.setAudioFormat(mediaFormat)
        }
        override fun getAudioData(audioBuffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            localReplay.sendAudio(audioBuffer, info)
        }
    })

    private val videoEncoder = SurfaceVideoEncoder(object : SurfaceVideoEncoder.Listener {
        override fun onVideoFormat(format: MediaFormat) {
            Log.i(TAG, "Video format ready: ${format.getString(MediaFormat.KEY_MIME)}")
            recordController.setVideoFormat(format)
        }

        override fun onCodecConfig(csd0: ByteBuffer, csd1: ByteBuffer?, csd2: ByteBuffer?) {
            publisher.setVideoInfo(csd0, csd1, csd2)
        }

        override fun onEncodedFrame(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            runCatching { recordController.recordVideo(buffer, info) }
                .onFailure { Log.e(TAG, "recordVideo failed", it) }
            publisher.sendVideo(buffer, info)
            muxedFrames++
            if (muxedFrames % 120 == 1) {
                Log.i(TAG, "Forwarded $muxedFrames frames, recording=${recordController.isRecording()}")
            }
        }

        override fun onEncoderError(reason: String) = onMain { listener.onEncoderError(reason) }
    })

    private val audioEncoder = AudioEncoder(object : GetAudioData {
        override fun onAudioFormat(mediaFormat: MediaFormat) {
            Log.i(TAG, "Audio format ready: ${mediaFormat.getString(MediaFormat.KEY_MIME)}")
            recordController.setAudioFormat(mediaFormat)
            publisher.setAudioInfo(
                mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) > 1
            )
        }

        override fun getAudioData(audioBuffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            runCatching { recordController.recordAudio(audioBuffer, info) }
                .onFailure { Log.e(TAG, "recordAudio failed", it) }
            publisher.sendAudio(audioBuffer, info)
            audioBuffers++
            if (audioBuffers % 100 == 1) {
                Log.i(TAG, "Forwarded $audioBuffers audio buffers, recording=${recordController.isRecording()}")
            }
        }
    })

    private val getMicrophoneData = object : GetMicrophoneData {
        override fun inputPCMData(frame: com.pedro.encoder.Frame) {
            pcmFrames++
            if (pcmFrames == 1L) Log.i(TAG, "First PCM frame of size ${frame.size}")
            if (pcmFrames % 100 == 0L) Log.i(TAG, "Sent $pcmFrames PCM frames to the encoder")
            if (replayEncoderSurface != null) {
                val copy = frame.buffer.copyOfRange(frame.offset, frame.offset + frame.size)
                replayAudioEncoder.inputPCMData(com.pedro.encoder.Frame(copy, 0, copy.size, frame.timeStamp))
            }
            val now = TimeUtils.getCurrentTimeNano()
            if (now !in replayStartNanos..<replayEndNanos) audioEncoder.inputPCMData(frame)
        }
    }

    /*
     * No listener is given to the record controller on purpose: with one, RootEncoder's muxer
     * coroutine hops to the main thread once a second to report bitrate, while stopRecord() joins
     * that coroutine with runBlocking. Stopping from the main thread then deadlocks (ANR).
     */
    private val _streamMetrics = MutableStateFlow(StreamMetrics())
    val streamMetrics: StateFlow<StreamMetrics> = _streamMetrics.asStateFlow()

    /** Camera-to-GL throughput, published so the UI can show where the frames are going. */
    val compositorMetrics = compositor.metrics
    val lastComposedFrameAtElapsedMillis get() = compositor.lastComposedFrameAtElapsedMillis()

    private var videoBitrate = 0
    private var encoderSurface: Surface? = null
    private var prepared = false

    /** The composited size, owned by the settings and shared by the preview and the encoder. */
    private var outputWidth = 1920
    private var outputHeight = 1080

    private var metricsTicking = false
    private var lastBytesSample = 0L
    private var lastBytesSampleMs = 0L
    private var lastSendBps: Long? = null

    val isStreaming: Boolean get() = publisher.isStreaming
    val isRecording: Boolean get() = recordController.isRecording()

    /**
     * Builds the encoders, starts the compositor and connects the camera surface. Returns null on
     * success or a message for the user; nothing is left half-started when it fails.
     */
    fun prepare(settings: AppSettings, fps: Int): String? {
        if (prepared) return null
        val (width, height) = outputSize(settings)
        outputWidth = width
        outputHeight = height
        val targetFps = fps.coerceAtLeast(1)
        captureFps = targetFps
        captureSampleRate = settings.audioSampleRate
        captureChannels = if (settings.audioChannels.equals("Mono", true)) 1 else 2
        captureAudioBitrate = settings.audioBitrate * 1000
        val codecType = videoCodecFor(settings)
        videoBitrate = videoBitrateFor(settings)

        // The compositor owns its own GL context, so it can come up before the encoder does. A
        // preview-only compositor is already running at this point and just adopts this size.
        compositor.setOutputSize(width, height)
        compositor.start(width, height)?.let { return it }

        videoEncoder.prepare(
            width = width,
            height = height,
            fps = targetFps,
            bitrate = videoBitrate,
            iFrameIntervalSeconds = I_FRAME_INTERVAL_SECONDS,
            codecType = codecType,
            profile = if (codecType == VideoCodec.H264) {
                com.example.dutch_ice_hockey_streamer.avcProfile(settings.encoderParameters)
            } else null
        )?.let {
            stopEncoders()
            return it
        }

        val surface = videoEncoder.inputSurface()
        if (surface == null || !compositor.setEncoderSurface(surface, width, height)) {
            stopEncoders()
            return "Could not present the composited frames to the video encoder"
        }
        encoderSurface = surface

        recordController.setVideoCodec(codecType)
        recordController.setAudioCodec(AudioCodec.AAC)
        publisher.configure(width, height, targetFps, codecType)

        audioEncoder.setEncoderErrorCallback(object : CodecErrorCallback {
            override fun onCodecError(type: CodecUtil.CodecTypeError, e: MediaCodec.CodecException) =
                onMain {
                    Log.e(TAG, "Audio encoder error ($type)", e)
                    listener.onEncoderError("Audio encoder failed: ${e.diagnosticInfo}")
                }
        })

        val stereo = !settings.audioChannels.equals("Mono", true)
        try {
            if (!microphone.init(
                    settings.audioSampleRate, stereo,
                    settings.acousticEchoCanceler, settings.noiseSuppressor
                )) {
                stopEncoders()
                return "Rear microphone could not be initialized"
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Rear microphone initialization failed", e)
            stopEncoders()
            return "Rear microphone could not be initialized: ${e.message}"
        }
        if (!audioEncoder.prepareAudioEncoder(settings.audioBitrate * 1000, settings.audioSampleRate, stereo)) {
            stopEncoders()
            return "Audio encoder or microphone could not be initialized"
        }
        val mediaClockOriginUs = TimeUtils.getCurrentTimeMicro()
        if (!videoEncoder.start(mediaClockOriginUs)) {
            stopEncoders()
            return "Video encoder could not be started"
        }

        stopRequested = false
        // Both encoders subtract the same monotonic origin. Independent zeroing hides an actual
        // startup gap and leaves YouTube with audio and video on different timelines.
        audioEncoder.start(mediaClockOriginUs)
        try {
            microphone.start(getMicrophoneData)
        } catch (e: RuntimeException) {
            Log.e(TAG, "Rear microphone capture failed", e)
            stopEncoders()
            return "Rear microphone capture failed: ${e.message}"
        }
        // Only now does the camera have somewhere to put frames.
        videoSource.setActive(compositor.acceptsFrames)
        prepared = true
        startMetricsTicker()
        return null
    }

    fun startStream(url: String): String? {
        if (!prepared) return "The pipeline is not ready yet"
        if (publisher.isStreaming) return null
        stopRequested = false
        publisher.resetBytesSend()
        lastBytesSample = 0L
        lastBytesSampleMs = SystemClock.elapsedRealtime()
        lastSendBps = null
        return try {
            publisher.connect(url)
            null
        } catch (e: Exception) {
            Log.e(TAG, "Could not start the stream", e)
            "Could not start stream: ${e.message}"
        }
    }

    fun stopStream(keepPrepared: Boolean = false) {
        stopRequested = true
        publisher.disconnect()
        if (!keepPrepared) stopIfIdle()
    }

    fun startLocalReplayBuffer(): String? {
        if (!prepared) return "The camera pipeline is not ready"
        if (localReplayState.value.enabled) return null
        localReplay.start()
        startReplayEncoders()?.let {
            stopLocalReplayBuffer()
            return it
        }
        replayVideoFormat?.let(localReplay::setVideoFormat)
        replayAudioFormat?.let(localReplay::setAudioFormat)
        return null
    }

    fun configureLocalReplayStorage(session: StreamStorageSession) {
        localReplay.configureStorage(session)
    }

    private fun startReplayEncoders(): String? {
        if (replayEncoderSurface != null) return null
        try {
            replayVideoWidth = outputWidth
            replayVideoHeight = outputHeight
            replayVideoEncoder.prepare(
                replayVideoWidth, replayVideoHeight, captureFps,
                minOf(videoBitrate, 8_000_000), 1, VideoCodec.H264
            )?.let {
                releaseReplayEncoders()
                return it
            }
            val surface = replayVideoEncoder.inputSurface()
            if (surface == null || !compositor.setReplayFeedSurface(surface)) {
                surface?.release()
                releaseReplayEncoders()
                return "Could not attach the independent replay encoder"
            }
            replayEncoderSurface = surface
            replayAudioEncoder.setEncoderErrorCallback(object : CodecErrorCallback {
                override fun onCodecError(type: CodecUtil.CodecTypeError, e: MediaCodec.CodecException) = onMain {
                    Log.e(TAG, "Replay audio encoder failed", e)
                    stopAllReplay("Local replay audio encoder failed: ${e.diagnosticInfo}")
                    listener.onReplayError("Local replay audio encoder failed: ${e.diagnosticInfo}")
                }
            })
            if (!replayAudioEncoder.prepareAudioEncoder(
                    captureAudioBitrate, captureSampleRate, captureChannels == 2
                )) {
                releaseReplayEncoders()
                return "This phone could not start the additional replay encoders"
            }
            val mediaClockOriginUs = TimeUtils.getCurrentTimeMicro()
            if (!replayVideoEncoder.start(mediaClockOriginUs)) {
                releaseReplayEncoders()
                return "This phone could not start the additional replay encoders"
            }
            replayAudioEncoder.start(mediaClockOriginUs)
            videoSource.setActive(compositor.acceptsFrames)
            return null
        } catch (e: RuntimeException) {
            Log.e(TAG, "Replay setup failed", e)
            val message = "Replay setup failed: ${e.message}"
            releaseReplayEncoders()
            return message
        }
    }

    fun stopLocalReplayBuffer() {
        localReplay.stop()
        releaseReplayEncodersIfIdle()
        stopIfIdle()
    }

    fun saveLocalReplay() = localReplay.save()

    fun playSavedReplay(captureId: String) {
        if (!prepared || _replayPlaying.value || localReplayState.value.preparing) return
        val request = ++playbackRequest
        _replayPlaying.value = true
        localReplay.prepare(captureId, appContext.cacheDir) { clip ->
            onMain {
                if (clip == null) {
                    if (request == playbackRequest) {
                        _replayPlaying.value = false
                        stopIfIdle()
                    }
                } else if (request == playbackRequest && prepared) playReplay(clip)
                else if (!clip.releaseFile()) Log.w(TAG, "Could not delete cancelled replay input")
            }
        }
    }

    private fun stopAllReplay(message: String = "Replay off") {
        localReplay.stop()
        stopReplayPlayback()
    }

    private fun releaseReplayEncodersIfIdle() {
        if (!localReplayState.value.enabled) releaseReplayEncoders()
    }

    private fun releaseReplayEncoders() {
        compositor.setReplayFeedSurface(null)
        replayVideoEncoder.release()
        replayEncoderSurface?.release()
        replayEncoderSurface = null
        replayAudioEncoder.stop()
        replayVideoFormat = null
        replayAudioFormat = null
    }

    private fun playReplay(clip: ReplayClip) {
        if (!prepared || replayPlayer != null) {
            if (!clip.releaseFile()) Log.w(TAG, "Could not delete unused replay clip")
            return
        }
        try {
            val surface = compositor.createReplaySurface(
                outputWidth, outputHeight
            ) ?: throw IllegalStateException("Could not create the replay display surface")
            lateinit var player: ReplayPlayer
            player = ReplayPlayer(
                clip, surface, captureSampleRate, captureChannels,
                onStarted = { start, end ->
                    onMain {
                        if (replayPlayer === player) {
                            replayStartNanos = start
                            replayEndNanos = end
                            compositor.replayVisible = true
                        }
                    }
                },
                onPcm = { audioEncoder.inputPCMData(it) },
                onFinished = { error ->
                    onMain {
                        if (replayPlayer === player) {
                            replayPlayer = null
                            replayStartNanos = Long.MAX_VALUE
                            replayEndNanos = Long.MIN_VALUE
                            compositor.clearReplaySurface()
                            _replayPlaying.value = false
                            stopIfIdle()
                            if (error != null) {
                                listener.onReplayError(error)
                            }
                        }
                    }
                }
            )
            replayPlayer = player
            _replayPlaying.value = true
            player.start()
        } catch (e: RuntimeException) {
            replayPlaybackFailed(clip, e)
        }
    }

    private fun replayPlaybackFailed(clip: ReplayClip, error: Exception) {
        Log.e(TAG, "Replay playback could not start", error)
        compositor.clearReplaySurface()
        _replayPlaying.value = false
        stopIfIdle()
        if (!clip.releaseFile()) Log.w(TAG, "Could not delete failed replay clip")
        listener.onReplayError("Replay playback failed: ${error.message}")
    }

    fun stopReplayPlayback() {
        playbackRequest++
        val player = replayPlayer
        replayPlayer = null
        player?.close()
        replayStartNanos = Long.MAX_VALUE
        replayEndNanos = Long.MIN_VALUE
        compositor.clearReplaySurface()
        _replayPlaying.value = false
        stopIfIdle()
    }

    fun startRecording(path: String): String? {
        if (!prepared) return "The pipeline is not ready yet"
        if (recordController.isRecording()) return null
        return try {
            Log.i(TAG, "Starting a recording at $path")
            recordController.startRecord(path, null, RecordController.RecordTracks.ALL)
            Log.i(TAG, "startRecord returned, isRecording=${recordController.isRecording()}")
            recordingFile = File(path)
            null
        } catch (e: Exception) {
            Log.e(TAG, "Could not start recording", e)
            File(path).delete()
            "Could not start recording: ${e.message}"
        }
    }

    /** Stops recording and returns the finished MP4, if there was one. */
    fun stopRecording(): File? {
        if (recordController.isRecording()) recordController.stopRecord()
        val file = recordingFile
        Log.i(TAG, "Stopped recording ${file?.name}, ${file?.length() ?: -1} bytes")
        recordingFile = null
        stopIfIdle()
        return file
    }

    /**
     * Closes the current MP4 and continues into a new one while the encoders keep running. The new
     * file starts at the next keyframe, which is requested immediately. Returns the finished file.
     */
    fun splitRecording(nextPath: String): File? {
        if (!recordController.isRecording()) return null
        val finished = recordingFile
        recordController.stopRecord()
        return try {
            recordController.setRequestKeyFrame { videoEncoder.requestKeyFrame() }
            recordController.startRecord(nextPath, null, RecordController.RecordTracks.ALL)
            videoEncoder.requestKeyFrame()
            recordingFile = File(nextPath)
            finished
        } catch (e: Exception) {
            Log.e(TAG, "Could not roll the recording over", e)
            File(nextPath).delete()
            recordingFile = null
            listener.onRecordingError("Could not start next recording section: ${e.message}")
            finished
        }
    }

    fun setOverlays(specs: List<OverlaySpec>) = compositor.setOverlays(specs)

    /** Called by the activity once its window exists; see [overlayWindowToken]. */
    fun setOverlayWindowToken(token: Any?) {
        overlayWindowToken = token
    }

    /**
     * The composited frame size. It is pushed in from the settings rather than read at prepare time
     * because the preview needs it before any stream exists.
     */
    fun setOutputSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        outputWidth = width
        outputHeight = height
        compositor.setOutputSize(width, height)
    }

    fun setPreviewSurface(surface: Surface?, width: Int, height: Int) {
        Log.i(TAG, "Preview surface ${if (surface == null) "detached" else "${width}x$height"}, compositor running=${compositor.running.value}")
        if (surface != null && !compositor.running.value) {
            // Idle state: nothing has been prepared yet, so the compositor is started here. It has to
            // be up before the camera is asked for a surface, which is why the state flow that
            // triggers the binding is only published below.
            val error = compositor.start(outputWidth, outputHeight)
            if (error != null) Log.e(TAG, "Preview compositor did not start: $error")
            compositor.setOutputSize(outputWidth, outputHeight)
        }
        compositor.setPreviewSurface(surface, width, height)
        videoSource.setActive(compositor.acceptsFrames)
        // The last destination went away, so nothing needs the pipeline any more.
        if (!compositor.acceptsFrames && !isStreaming && !isRecording && !isReplayBuffering) release()
    }


    /** The WebView backing an HTML overlay, so telemetry can poll it. Null for image overlays. */
    fun overlayWebView(id: String) = compositor.overlayWebView(id)

    fun requestKeyFrame() = videoEncoder.requestKeyFrame()

    /**
     * Stops the encoders once neither the stream nor the recorder needs them. The compositor stays up
     * while the preview is on screen, so the camera view keeps running between streams.
     */
    private fun stopIfIdle() {
        if (publisher.isStreaming || recordController.isRecording() || isReplayBuffering) return
        stopEncoders()
        if (!compositor.acceptsFrames) compositor.release()
    }

    private fun stopEncoders() {
        stopMetricsTicker()
        // Every teardown here is deliberate, so the publisher's disconnect callback must not be
        // mistaken for the stream dropping on its own. prepare() clears the flag again.
        stopRequested = true
        publisher.disconnect()
        if (recordController.isRecording()) recordController.stopRecord()
        runCatching { microphone.stop() }
        runCatching { audioEncoder.stop() }
        // The EGL surface wraps the encoder's buffer queue, so it is detached before the codec that
        // owns that queue is released; the other order leaves the compositor swapping into a
        // dead surface (EGL_BAD_SURFACE).
        compositor.setEncoderSurface(null, 0, 0)
        runCatching { videoEncoder.release() }
        encoderSurface?.release()
        encoderSurface = null
        recordingFile = null
        prepared = false
        _streamMetrics.value = StreamMetrics()
        // Releasing the encoder surface takes away one reason to accept frames; the preview may
        // still be the only one left.
        videoSource.setActive(compositor.acceptsFrames)
    }

    fun release() {
        stopRequested = true
        stopAllReplay()
        stopEncoders()
        // Tell the camera to stop before the surface it writes into goes away.
        videoSource.detach()
        compositor.release()
    }

    fun dispose() {
        release()
        localReplay.close()
    }

    private fun startMetricsTicker() {
        if (metricsTicking) return
        metricsTicking = true
        lastBytesSampleMs = SystemClock.elapsedRealtime()
        mainHandler.post(metricsTick)
    }

    private fun stopMetricsTicker() {
        metricsTicking = false
        mainHandler.removeCallbacks(metricsTick)
    }

    private val metricsTick = object : Runnable {
        override fun run() {
            if (!metricsTicking) return
            val sent = if (publisher.isStreaming) publisher.bytesSend() else 0L
            _streamMetrics.value = _streamMetrics.value.copy(
                deliveredFps = if (publisher.isStreaming) videoEncoder.encodedFps else null,
                encodedBitrateEstimateBps = videoBitrate.takeIf { it > 0 },
                networkSendBps = sendBps(sent),
                totalBytesSent = sent.takeIf { publisher.isStreaming }
            )
            mainHandler.postDelayed(this, METRICS_INTERVAL_MS)
        }
    }

    /** Bytes are counted by the RTMP client, so throughput is a delta against the previous sample. */
    private fun sendBps(sent: Long): Long? {
        if (!publisher.isStreaming) {
            lastBytesSample = sent
            lastBytesSampleMs = SystemClock.elapsedRealtime()
            return null
        }
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - lastBytesSampleMs
        val bps = if (elapsed > 0) (sent - lastBytesSample) * 1000L / elapsed else lastSendBps
        lastBytesSample = sent
        lastBytesSampleMs = now
        lastSendBps = bps
        return bps
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    companion object {
        private const val TAG = "GpuPipeline"
        private const val I_FRAME_INTERVAL_SECONDS = 2
        private const val METRICS_INTERVAL_MS = 1_000L

        fun outputSize(settings: AppSettings): Pair<Int, Int> = when (settings.videoSize) {
            "720p" -> 1280 to 720
            "1440p" -> 2560 to 1440
            "2160p" -> 3840 to 2160
            else -> 1920 to 1080
        }

        fun videoBitrateFor(settings: AppSettings): Int = when (settings.videoSize) {
            "720p" -> 4_500_000
            "1440p" -> 12_000_000
            "2160p" -> 20_000_000
            else -> 6_000_000
        }

        fun videoCodecFor(settings: AppSettings): VideoCodec =
            if (settings.codec.equals("H265", true) || settings.codec.equals("HEVC", true)) {
                VideoCodec.H265
            } else {
                VideoCodec.H264
            }
    }
}

/**
 * Bridges RootEncoder's `ConnectChecker` onto [GpuPipeline.Listener].
 *
 * A named class rather than an anonymous object: the publisher and the checker refer to each other,
 * which the compiler cannot type-check through an anonymous object literal.
 */
private class PipelineConnectChecker(
    private val listener: GpuPipeline.Listener,
    private val stopRequested: () -> Boolean,
    private val onNetworkSend: (sendBps: Long, totalBytes: Long) -> Unit,
    private val onConnected: () -> Unit
) : ConnectChecker {

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Filled in by [GpuPipeline] after the publisher exists; see the publisher's declaration. */
    var bytesSent: () -> Long = { 0L }

    override fun onConnectionStarted(url: String) = Unit

    override fun onConnectionSuccess() = onMain { onConnected() }

    override fun onConnectionFailed(reason: String) = onMain { listener.onStreamFailed(reason) }

    override fun onNewBitrate(bitrate: Long) = onMain { onNetworkSend(bitrate, bytesSent()) }

    override fun onDisconnect() = onMain {
        if (!stopRequested()) listener.onStreamDisconnected()
    }

    override fun onAuthError() = onMain {
        listener.onStreamFailed("Authentication rejected by server")
    }

    override fun onAuthSuccess() = Unit

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }
}