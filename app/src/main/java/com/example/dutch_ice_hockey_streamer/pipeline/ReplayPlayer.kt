package com.example.dutch_ice_hockey_streamer.pipeline

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.view.Surface
import com.example.dutch_ice_hockey_streamer.replay.ReplayClip
import com.pedro.encoder.Frame
import com.pedro.common.TimeUtils
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

/** Decodes the keyframe pre-roll off-screen, then presents exactly the selected ten-second window. */
class ReplayPlayer(
    private val clip: ReplayClip,
    private val surface: Surface,
    private val sampleRate: Int,
    private val channels: Int,
    private val onStarted: (startNanos: Long, endNanos: Long) -> Unit,
    private val onPcm: (Frame) -> Unit,
    private val onFinished: (String?) -> Unit
) {
    private val active = AtomicBoolean(true)
    private val failure = AtomicReference<String?>(null)
    private val ready = CountDownLatch(2)
    private val start = CountDownLatch(1)
    @Volatile private var startNanos = 0L
    private var coordinator: Thread? = null
    private val workers = ArrayList<Thread>()

    fun start() {
        check(coordinator == null) { "Replay player already started" }
        coordinator = thread(name = "ReplayPlayback") {
            try {
                synchronized(workers) {
                    workers += thread(name = "ReplayVideo") { decode(video = true) }
                    workers += thread(name = "ReplayAudio") { decode(video = false) }
                }
                if (!ready.await(5, TimeUnit.SECONDS)) {
                    failure.compareAndSet(null, "Replay decoders did not become ready")
                    active.set(false)
                }
                if (active.get() && failure.get() == null) {
                    startNanos = TimeUtils.getCurrentTimeNano() + 100_000_000L
                    onStarted(startNanos, startNanos + clip.durationUs * 1000)
                }
                start.countDown()
                synchronized(workers) { workers.toList() }.forEach { it.join() }
                waitUntil(startNanos + clip.durationUs * 1000)
            } catch (e: InterruptedException) {
                active.set(false)
                start.countDown()
                synchronized(workers) { workers.toList() }.forEach { it.interrupt() }
                synchronized(workers) { workers.toList() }.forEach { it.join(1000) }
            } finally {
                active.set(false)
                if (!clip.releaseFile()) Log.w(TAG, "Could not delete replay clip")
                onFinished(failure.get())
            }
        }
    }

    fun close() {
        active.set(false)
        start.countDown()
        synchronized(workers) { workers.toList() }.forEach { it.interrupt() }
        coordinator?.interrupt()
        if (Thread.currentThread() != coordinator) coordinator?.join(2500)
    }

    private fun decode(video: Boolean) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var signalledReady = false
        try {
            extractor.setDataSource(clip.file.absolutePath)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith(if (video) "video/" else "audio/") == true
            } ?: throw IOException("Replay is missing its ${if (video) "video" else "audio"} track")
            val format = extractor.getTrackFormat(index)
            if (!video) {
                require(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == sampleRate &&
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == channels) {
                    "Replay audio does not match the active stream"
                }
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            }
            extractor.selectTrack(index)
            val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            codec = decoder
            decoder.configure(format, if (video) surface else null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var reachedWindow = false
            var audioBasePtsUs: Long? = null
            var audioDecodedFrames = 0L
            var audioDeliveredFrames = 0L
            val endUs = clip.playbackOffsetUs + clip.durationUs
            while (active.get() && failure.get() == null) {
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = requireNotNull(decoder.getInputBuffer(inputIndex))
                        val pts = extractor.sampleTime
                        val size = if (pts >= 0 && (!video || pts < endUs)) extractor.readSampleData(input, 0) else -1
                        if (size < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, size, pts, 0)
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = decoder.dequeueOutputBuffer(info, 10_000)
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && !video) {
                    val outputFormat = decoder.outputFormat
                    require(outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) == sampleRate &&
                        outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == channels &&
                        (!outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                            outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)) {
                        "Replay decoder produced an incompatible audio format"
                    }
                }
                if (outputIndex < 0) continue
                val ptsUs = info.presentationTimeUs
                if (!video && info.size > 0 && audioBasePtsUs == null) audioBasePtsUs = ptsUs
                val audioFrames = if (video) 0 else info.size / (channels * 2)
                val trim = if (video || audioBasePtsUs == null) null else ReplayPcmWindow.trim(
                    audioBasePtsUs, audioDecodedFrames, audioFrames,
                    sampleRate, clip.playbackOffsetUs, endUs
                )
                audioDecodedFrames += audioFrames
                val visible = if (video) {
                    info.size > 0 && ptsUs >= clip.playbackOffsetUs && ptsUs < endUs
                } else {
                    (trim?.frameCount ?: 0) > 0
                }
                if (visible && !signalledReady) {
                    reachedWindow = true
                    signalledReady = true
                    ready.countDown()
                    start.await()
                }
                if (visible && active.get() && failure.get() == null) {
                    val relativeUs = if (video) ptsUs - clip.playbackOffsetUs else requireNotNull(trim).relativeUs
                    waitUntil(startNanos + relativeUs * 1000)
                    if (video) {
                        decoder.releaseOutputBuffer(outputIndex, active.get())
                    } else {
                        val range = requireNotNull(trim)
                        val output = requireNotNull(decoder.getOutputBuffer(outputIndex)).duplicate()
                        output.position(info.offset + range.firstFrame * channels * 2)
                        output.limit(output.position() + range.frameCount * channels * 2)
                        // RootEncoder's PCM input capacity is 8192 bytes.
                        var consumedFrames = 0
                        while (output.hasRemaining() && active.get()) {
                            val size = minOf(output.remaining(), 8192 / (channels * 2) * (channels * 2))
                            val pcm = ByteArray(size)
                            output.get(pcm)
                            val stampUs = relativeUs + consumedFrames * 1_000_000L / sampleRate
                            waitUntil(startNanos + stampUs * 1000)
                            if (active.get()) onPcm(Frame(pcm, 0, size, startNanos / 1000 + stampUs))
                            consumedFrames += size / (channels * 2)
                            audioDeliveredFrames += size / (channels * 2)
                        }
                        decoder.releaseOutputBuffer(outputIndex, false)
                    }
                } else {
                    decoder.releaseOutputBuffer(outputIndex, false)
                }
                val windowDone = if (video) ptsUs >= endUs else audioDeliveredFrames >= clip.durationUs * sampleRate / 1_000_000
                if (windowDone || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    if (!reachedWindow && active.get()) throw IOException("Replay track ends before the selected window")
                    if (!video && active.get() && audioDeliveredFrames != clip.durationUs * sampleRate / 1_000_000) {
                        Log.e(TAG, "Incomplete replay audio: delivered=$audioDeliveredFrames decoded=$audioDecodedFrames " +
                            "base=$audioBasePtsUs window=${clip.playbackOffsetUs}..$endUs")
                        throw IOException("Replay audio does not cover the complete ten-second window")
                    }
                    break
                }
            }
        } catch (e: InterruptedException) {
            if (active.get()) fail("Replay playback interrupted", e)
        } catch (e: IOException) {
            if (active.get()) fail("Replay could not be read: ${e.message}", e)
        } catch (e: RuntimeException) {
            if (active.get()) fail("Replay decoding failed: ${e.message}", e)
        } finally {
            if (!signalledReady) ready.countDown()
            codec?.let {
                try {
                    it.release()
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Replay decoder release failed", e)
                }
            }
            extractor.release()
        }
    }

    private fun fail(message: String, error: Exception) {
        Log.e(TAG, message, error)
        failure.compareAndSet(null, message)
        start.countDown()
    }

    private fun waitUntil(targetNanos: Long) {
        while (active.get() && failure.get() == null) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val remaining = targetNanos - TimeUtils.getCurrentTimeNano()
            if (remaining <= 0) return
            LockSupport.parkNanos(minOf(remaining, 10_000_000))
        }
    }

    companion object {
        private const val TAG = "ReplayPlayer"
    }
}

internal object ReplayPcmWindow {
    data class Trim(val firstFrame: Int, val frameCount: Int, val relativeUs: Long)

    fun trim(firstPtsUs: Long, decodedFrames: Long, frames: Int, rate: Int, startUs: Long, endUs: Long): Trim? {
        require(rate > 0 && frames >= 0 && decodedFrames >= 0 && endUs > startUs)
        fun ceilFrames(deltaUs: Long): Long =
            if (deltaUs <= 0) 0 else (deltaUs * rate + 999_999) / 1_000_000
        // Count decoded samples; rounding each AAC packet timestamp can lose boundary samples.
        val windowStart = ceilFrames(startUs - firstPtsUs)
        val windowEnd = windowStart + (endUs - startUs) * rate / 1_000_000
        val first = (windowStart - decodedFrames).coerceIn(0, frames.toLong()).toInt()
        val end = (windowEnd - decodedFrames).coerceIn(0, frames.toLong()).toInt()
        if (end <= first) return null
        return Trim(first, end - first, (decodedFrames + first - windowStart) * 1_000_000 / rate)
    }
}
