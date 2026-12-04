package com.example.dutch_ice_hockey_streamer.pipeline

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.view.Surface
import com.pedro.common.TimeUtils
import com.pedro.common.VideoCodec
import com.pedro.encoder.video.VideoEncoderHelper
import java.nio.ByteBuffer

/**
 * Surface-input video encoder: the compositor swaps buffers straight onto [inputSurface], so no
 * frame is ever copied into Java memory.
 *
 * The format pins both `frame-rate` and `capture-rate` to the target cadence. `capture-rate` is
 * what tells the encoder the true arrival rate of its input; with it set the encoder times frames
 * from the sensor's actual delivery instead of assuming, which is what keeps the MP4 timestamps
 * aligned with the audio track.
 */
class SurfaceVideoEncoder(private val listener: Listener) {

    interface Listener {
        /** The output format became known; hand it to the muxer so it can add its track. */
        fun onVideoFormat(format: MediaFormat)

        /** Codec-specific configuration records (SPS/PPS for H.264, VPS/SPS/PPS for H.265). */
        fun onCodecConfig(csd0: ByteBuffer, csd1: ByteBuffer?, csd2: ByteBuffer?)

        /** One encoded access unit. [buffer] is only valid for the duration of the call. */
        fun onEncodedFrame(buffer: ByteBuffer, info: MediaCodec.BufferInfo)

        fun onEncoderError(reason: String)
    }

    private var codec: MediaCodec? = null
    private var thread: HandlerThread? = null
    private var threadHandler: Handler? = null

    @Volatile
    private var running = false

    private var codecType = VideoCodec.H264
    private var configSent = false
    private var formatDelivered = false
    private var timestampOriginUs = 0L

    @Volatile
    private var lastTimestampUs = 0L

    var width = 0
        private set
    var height = 0
        private set
    var frameRate = 0
        private set

    private var fpsWindowStartMs = 0L
    private var fpsWindowFrames = 0

    /** Frames the encoder actually emitted per second, over a rolling one-second window. */
    @Volatile
    var encodedFps = 0
        private set

    /**
     * Configures the encoder and creates the surface the compositor renders into.
     * Returns null on success, or a message describing why the configuration is unusable.
     */
    fun prepare(
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int,
        iFrameIntervalSeconds: Int,
        codecType: VideoCodec,
        profile: Int? = null
    ): String? {
        if (width <= 0 || height <= 0 || fps <= 0) return "Invalid video format ${width}x$height@${fps}"
        if (width % 2 != 0 || height % 2 != 0) return "Video dimensions must be even, got ${width}x$height"
        this.width = width
        this.height = height
        this.frameRate = fps
        this.codecType = codecType

        val mime = codecType.mime
        val encoderInfo = findEncoderFor(mime, width, height, fps, profile)
            ?: return "No encoder available for $mime"

        val created = try {
            MediaCodec.createByCodecName(encoderInfo.name)
        } catch (e: Exception) {
            Log.e(TAG, "Video encoder creation failed", e)
            return "Video encoder setup failed: ${e.message}"
        }
        // Realtime hints first; some vendor codecs reject them, so a plain format is the fallback.
        var lastError: Exception? = null
        for (realtime in booleanArrayOf(true, false)) {
            try {
                created.configure(
                    buildFormat(mime, width, height, fps, bitrate, iFrameIntervalSeconds, realtime, profile),
                    null, null, MediaCodec.CONFIGURE_FLAG_ENCODE
                )
                if (!realtime) Log.w(TAG, "Encoder refused realtime hints; configured without them")
                lastError = null
                break
            } catch (e: Exception) {
                lastError = e
                runCatching { created.reset() }
            }
        }
        if (lastError != null) {
            Log.e(TAG, "Video encoder setup failed", lastError)
            runCatching { created.release() }
            return "Video encoder setup failed: ${lastError.message}"
        }
        // Deliberately left in the Configured state: the compositor's input surface can only be
        // asked for before start(), and the caller needs it to build its EGL window surface.
        codec = created
        return null
    }

    private fun buildFormat(
        mime: String,
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int,
        iFrameIntervalSeconds: Int,
        realtime: Boolean,
        profile: Int?
    ): MediaFormat = MediaFormat.createVideoFormat(mime, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameIntervalSeconds)
        profile?.let { setInteger(MediaFormat.KEY_PROFILE, it) }
        // Declares that the producer pushes at exactly this rate, so the encoder neither re-times
        // nor drops frames and the muxer interleaves cleanly with audio.
        setInteger(MediaFormat.KEY_CAPTURE_RATE, fps)
        if (realtime) {
            // Realtime priority plus an operating rate at the cadence keeps vendor encoders from
            // clocking down to a 30fps power profile mid-stream.
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
        }
    }

    /** The surface the compositor's EGL window surface must be created on. */
    fun inputSurface(): Surface? = try {
        codec?.createInputSurface()
    } catch (e: Exception) {
        Log.e(TAG, "Could not create the encoder input surface", e)
        null
    }

    /** Starts the codec and drains its output on a dedicated thread. */
    fun start(timestampOriginUs: Long = TimeUtils.getCurrentTimeMicro()): Boolean {
        val activeCodec = codec ?: return false
        if (running) return true
        this.timestampOriginUs = timestampOriginUs
        try {
            activeCodec.start()
        } catch (e: Exception) {
            Log.e(TAG, "Could not start the video codec", e)
            return false
        }
        val handlerThread = HandlerThread("VideoEncode").apply { start() }
        thread = handlerThread
        val handler = Handler(handlerThread.looper)
        threadHandler = handler
        configSent = false
        formatDelivered = false
        running = true
        handler.post { drainLoop(activeCodec) }
        return true
    }

    private fun drainLoop(activeCodec: MediaCodec) {
        val bufferInfo = MediaCodec.BufferInfo()
        var delivered = 0
        while (running && codec === activeCodec) {
            val outputIndex = try {
                activeCodec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
            } catch (e: MediaCodec.CodecException) {
                if (!running || codec !== activeCodec) return
                running = false
                listener.onEncoderError("Video codec failed: ${e.diagnosticInfo}")
                return
            } catch (e: IllegalStateException) {
                // A stop() while a dequeue is pending cancels it; that is the normal shutdown path.
                if (running) {
                    Log.e(TAG, "Dequeue failed, stopping the drain loop", e)
                    running = false
                    listener.onEncoderError("Video encoder is no longer running: ${e.message}")
                }
                return
            }

            if (outputIndex >= 0) {
                try {
                    if (running && codec === activeCodec && bufferInfo.size > 0) {
                        val buffer = activeCodec.getOutputBuffer(outputIndex)
                        if (buffer != null) {
                            buffer.position(bufferInfo.offset)
                            buffer.limit(bufferInfo.offset + bufferInfo.size)
                            deliver(buffer, bufferInfo)
                            recordFps()
                            delivered++
                            if (delivered % 60 == 1) Log.i(TAG, "Encoded $delivered frames")
                        }
                    }
                } catch (e: IllegalStateException) {
                    if (running && codec === activeCodec) {
                        running = false
                        listener.onEncoderError("Video output failed: ${e.message}")
                    }
                    return
                } finally {
                    try {
                        activeCodec.releaseOutputBuffer(outputIndex, false)
                    } catch (e: IllegalStateException) {
                        if (running && codec === activeCodec) {
                            running = false
                            listener.onEncoderError("Video output release failed: ${e.message}")
                        }
                    }
                }
                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) running = false
            } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                Log.i(TAG, "Output format changed")
                runCatching { activeCodec.outputFormat }.getOrNull()?.let { format ->
                    // The format is delivered even after stop() so the muxer can add its track.
                    if (!formatDelivered) {
                        listener.onVideoFormat(format)
                        formatDelivered = true
                    }
                    if (!configSent && emitConfigFrom(format)) configSent = true
                }
            }
        }
    }

    /** Rebases video onto the same monotonic origin used by the audio encoder. */
    private fun deliver(buffer: ByteBuffer, bufferInfo: MediaCodec.BufferInfo) {
        val raw = bufferInfo.presentationTimeUs
        if (raw <= 0) return
        bufferInfo.presentationTimeUs = maxOf(0, raw - timestampOriginUs)
        lastTimestampUs = bufferInfo.presentationTimeUs
        if (!configSent && bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) {
            configSent = emitConfigFrom(buffer, bufferInfo.size)
        }
        listener.onEncodedFrame(buffer, bufferInfo)
    }

    /** True once the parameter sets have been forwarded; false leaves the in-band fallback armed. */
    private fun emitConfigFrom(format: MediaFormat): Boolean {
        if (codecType == VideoCodec.H265) {
            format.getByteBuffer("csd-0")?.duplicate()?.let { csd0 ->
                val nals = VideoEncoderHelper.extractVpsSpsPpsFromH265(csd0)
                if (nals.size >= 3) {
                    listener.onCodecConfig(nals[1], nals[2], nals[0])
                    return true
                }
            }
        } else {
            val csd0 = format.getByteBuffer("csd-0")?.duplicate()
            val csd1 = format.getByteBuffer("csd-1")?.duplicate()
            if (csd0 != null) {
                listener.onCodecConfig(csd0, csd1, null)
                return true
            }
        }
        return false
    }

    /**
     * Encoders are supposed to publish `csd-0`/`csd-1`, but some only repeat the parameter sets in
     * band. When that happens they are lifted out of the first keyframe so the RTMP sequence
     * header and the MP4 track are still valid.
     */
    private fun emitConfigFrom(buffer: ByteBuffer, size: Int): Boolean {
        val duplicate = buffer.duplicate()
        if (codecType == VideoCodec.H265) {
            VideoEncoderHelper.extractVpsSpsPpsFromH265(duplicate).takeIf { it.size >= 3 }?.let {
                listener.onCodecConfig(it[1], it[2], it[0])
                return true
            }
        } else {
            VideoEncoderHelper.decodeSpsPpsFromBuffer(duplicate, size)?.let { pair ->
                listener.onCodecConfig(pair.first, pair.second, null)
                return true
            }
        }
        return false
    }

    /** Asks the encoder for an immediate keyframe; used to align a recording split. */
    fun requestKeyFrame() {
        val activeCodec = codec ?: return
        val frameParameter = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 1) }
        if (!runCatching { activeCodec.setParameters(frameParameter) }.isSuccess) {
            val legacy = Bundle().apply { putInt("requestSyncFrame", 1) }
            runCatching { activeCodec.setParameters(legacy) }
        }
    }

    fun stop() {
        running = false
        val draining = thread
        threadHandler?.removeCallbacksAndMessages(null)
        draining?.quitSafely()
        // Let the current output callback release its buffer before stopping the codec.
        if (draining != null && Thread.currentThread() !== draining) {
            try {
                draining.join(1500)
                if (draining.isAlive) Log.w(TAG, "Video drain did not stop within 1500 ms")
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                Log.w(TAG, "Interrupted while stopping video drain", e)
            }
        }
        thread = null
        threadHandler = null
        runCatching { codec?.stop() }
        encodedFps = 0
    }

    fun release() {
        stop()
        runCatching { codec?.release() }
        codec = null
    }

    private fun recordFps() {
        val now = SystemClock.elapsedRealtime()
        if (fpsWindowStartMs == 0L) {
            fpsWindowStartMs = now
            return
        }
        fpsWindowFrames++
        val elapsed = now - fpsWindowStartMs
        if (elapsed >= FPS_WINDOW_MS) {
            encodedFps = (fpsWindowFrames * 1000L / elapsed).toInt()
            fpsWindowStartMs = now
            fpsWindowFrames = 0
        }
    }

    companion object {
        private const val TAG = "SurfaceVideoEncoder"
        private const val DEQUEUE_TIMEOUT_US = 10_000L
        private const val FPS_WINDOW_MS = 1_000L

        /** Prefers hardware, but only selects an encoder that supports the requested format. */
        private fun findEncoderFor(mime: String, width: Int, height: Int, fps: Int, profile: Int?): MediaCodecInfo? = try {
            val candidates = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            fun sustains(info: MediaCodecInfo) = runCatching {
                val caps = info.getCapabilitiesForType(mime)
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats &&
                    caps.videoCapabilities?.areSizeAndRateSupported(width, height, fps.toDouble()) == true &&
                    (profile == null || caps.profileLevels.any { it.profile == profile })
            }.getOrDefault(false)
            val hardware = candidates.filter { it.isHardwareAccelerated }
            hardware.firstOrNull(::sustains) ?: candidates.firstOrNull(::sustains)
        } catch (e: Exception) {
            Log.w(TAG, "Encoder lookup failed for $mime", e)
            null
        }
    }
}