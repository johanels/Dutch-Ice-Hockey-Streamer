package com.example.dutch_ice_hockey_streamer.pipeline

import android.media.MediaCodec
import android.os.Handler
import android.os.Looper
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import com.pedro.common.AudioCodec
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.rtmp.rtmp.RtmpClient
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * RTMP publishing, reusing RootEncoder's `RtmpClient`.
 *
 * The client only needs the encoded access units and the codec configuration records, neither of
 * which depends on where the video came from, so it is driven directly instead of through the
 * library's own GL pipeline.
 */
class RtmpPublisher(private val connectChecker: ConnectChecker) {

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var generation = 0L
    private var client: RtmpClient? = null
    private var configuration: Configuration? = null
    private var audioInfo: Pair<Int, Boolean>? = null
    private var videoInfo: List<ByteArray?>? = null
    private data class Configuration(val width: Int, val height: Int, val fps: Int, val codec: VideoCodec)

    @Volatile
    var isStreaming: Boolean = false
        private set

    /** Declares the codecs before connecting; the RTMP handshake depends on them. */
    @Synchronized
    fun configure(width: Int, height: Int, fps: Int, videoCodec: VideoCodec) {
        configuration = Configuration(width, height, fps, videoCodec)
        videoInfo = null
        audioInfo = null
    }

    @Synchronized
    fun setAudioInfo(sampleRate: Int, isStereo: Boolean) {
        audioInfo = sampleRate to isStereo
        client?.setAudioInfo(sampleRate, isStereo)
    }

    /** Publishes the sequence header derived from SPS/PPS (or VPS/SPS/PPS for H.265). */
    @Synchronized
    fun setVideoInfo(csd0: ByteBuffer, csd1: ByteBuffer?, csd2: ByteBuffer?) {
        videoInfo = listOf(csd0, csd1, csd2).map { buffer ->
            buffer?.duplicate()?.let { copy -> ByteArray(copy.remaining()).also(copy::get) }
        }
        client?.setVideoInfo(csd0, csd1, csd2)
    }

    @Synchronized
    fun connect(url: String) {
        val config = checkNotNull(configuration) { "RTMP publisher is not configured" }
        val attempt = ++generation
        client?.let { previous ->
            runCatching { previous.disconnect() }
                .onFailure { Log.w(TAG, "Previous RTMP attempt cleanup failed", it) }
        }
        val checker = AttemptConnectChecker(handler, connectChecker,
            isCurrent = { attempt == generation && isStreaming },
            onEnded = { if (attempt == generation) isStreaming = false })
        val next = RtmpClient(checker)
        next.setVideoCodec(config.codec)
        next.setAudioCodec(AudioCodec.AAC)
        next.setVideoResolution(config.width, config.height)
        next.setFps(config.fps)
        audioInfo?.let { next.setAudioInfo(it.first, it.second) }
        videoInfo?.let { data ->
            next.setVideoInfo(ByteBuffer.wrap(checkNotNull(data[0])), data[1]?.let(ByteBuffer::wrap),
                data[2]?.let(ByteBuffer::wrap))
        }

        client = next
        isStreaming = true
        try {
            next.connect(url)
        } catch (e: Exception) {
            isStreaming = false
            generation++
            Log.e(TAG, "RTMP connect failed", e)
            throw e
        }

    }

    @Synchronized
    fun disconnect() {
        isStreaming = false
        generation++
        val previous = client
        client = null
        runCatching { previous?.disconnect() }
            .onFailure { Log.w(TAG, "RTMP disconnect failed", it) }
    }

    @Synchronized
    fun sendVideo(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (!isStreaming) return
        client?.sendVideo(buffer, info)
    }

    internal class AttemptConnectChecker(
        private val handler: Handler,
        private val target: ConnectChecker,
        private val isCurrent: () -> Boolean,
        private val onEnded: () -> Unit
    ) : ConnectChecker {
        private val ended = AtomicBoolean(false)

        private fun dispatch(block: () -> Unit) {
            handler.post { if (isCurrent()) block() }
        }

        private fun dispatchEnded(block: () -> Unit) {
            handler.post {
                if (isCurrent() && ended.compareAndSet(false, true)) {
                    onEnded()
                    block()
                }
            }
        }

        override fun onConnectionStarted(url: String) = dispatch { target.onConnectionStarted(url) }
        override fun onConnectionSuccess() = dispatch { target.onConnectionSuccess() }
        override fun onConnectionFailed(reason: String) = dispatchEnded { target.onConnectionFailed(reason) }
        override fun onNewBitrate(bitrate: Long) = dispatch { target.onNewBitrate(bitrate) }
        override fun onDisconnect() = dispatchEnded { target.onDisconnect() }
        override fun onAuthError() = dispatchEnded { target.onAuthError() }
        override fun onAuthSuccess() = dispatch { target.onAuthSuccess() }
    }

    @Synchronized
    fun sendAudio(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (!isStreaming) return
        client?.sendAudio(buffer, info)
    }

    @Synchronized fun resetBytesSend() { client?.resetBytesSend() }

    @Synchronized fun bytesSend(): Long = client?.bytesSend ?: 0L

    companion object {
        private const val TAG = "RtmpPublisher"
    }
}