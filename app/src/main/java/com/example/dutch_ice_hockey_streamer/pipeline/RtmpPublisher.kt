package com.example.dutch_ice_hockey_streamer.pipeline

import android.media.MediaCodec
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import com.pedro.common.AudioCodec
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.rtmp.rtmp.RtmpClient
import java.nio.ByteBuffer

/**
 * RTMP publishing, reusing RootEncoder's `RtmpClient`.
 *
 * The client only needs the encoded access units and the codec configuration records, neither of
 * which depends on where the video came from, so it is driven directly instead of through the
 * library's own GL pipeline.
 */
class RtmpPublisher(connectChecker: ConnectChecker) {

    private val client = RtmpClient(connectChecker)

    var isStreaming: Boolean = false
        private set

    /** Declares the codecs before connecting; the RTMP handshake depends on them. */
    fun configure(width: Int, height: Int, fps: Int, videoCodec: VideoCodec) {
        client.setVideoCodec(videoCodec)
        client.setAudioCodec(AudioCodec.AAC)
        client.setVideoResolution(width, height)
        client.setFps(fps)
    }

    fun setAudioInfo(sampleRate: Int, isStereo: Boolean) {
        client.setAudioInfo(sampleRate, isStereo)
    }

    /** Publishes the sequence header derived from SPS/PPS (or VPS/SPS/PPS for H.265). */
    fun setVideoInfo(csd0: ByteBuffer, csd1: ByteBuffer?, csd2: ByteBuffer?) {
        client.setVideoInfo(csd0, csd1, csd2)
    }

    fun connect(url: String) {
        isStreaming = true
        try {
            client.connect(url)
        } catch (e: Exception) {
            isStreaming = false
            Log.e(TAG, "RTMP connect failed", e)
            throw e
        }
    }

    fun disconnect() {
        isStreaming = false
        runCatching { client.disconnect() }
            .onFailure { Log.w(TAG, "RTMP disconnect failed", it) }
    }

    fun sendVideo(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (!isStreaming) return
        client.sendVideo(buffer, info)
    }

    fun sendAudio(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (!isStreaming) return
        client.sendAudio(buffer, info)
    }

    fun resetBytesSend() = client.resetBytesSend()

    fun bytesSend(): Long = client.bytesSend

    companion object {
        private const val TAG = "RtmpPublisher"
    }
}