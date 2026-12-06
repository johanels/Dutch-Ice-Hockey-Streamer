package com.example.dutch_ice_hockey_streamer.replay

import android.content.ContentValues
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.MediaStore
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.view.Surface
import com.example.dutch_ice_hockey_streamer.pipeline.ReplayPcmWindow
import com.example.dutch_ice_hockey_streamer.pipeline.gl.GlCore
import com.example.dutch_ice_hockey_streamer.pipeline.gl.TextureProgram
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.nio.ByteBuffer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Owns detached replay files. All decoding, encoding and gallery I/O happens independently of the
 * receiver and live pipeline; no live surfaces, encoder clocks or camera resources are shared.
 */
class ReplayClipSaver(context: Context, private val onStatus: (String) -> Unit) {
    private val resolver = context.applicationContext.contentResolver
    private val lock = Any()
    private val pending = ArrayBlockingQueue<ReplayClip>(2)
    @Volatile private var closed = false
    private var outstanding = 0
    /** Successfully published item, exposed for verification without searching the user's gallery. */
    private val savedUri = MutableStateFlow<Uri?>(null)
    val lastSavedUri: StateFlow<Uri?> = savedUri.asStateFlow()
    private val worker = lazy {
        thread(name = "ReplayClipSaver", isDaemon = true) {
            while (!closed) {
                val clip = try {
                    pending.take()
                } catch (_: InterruptedException) {
                    break
                }
                try {
                    export(clip)
                } catch (e: Exception) {
                    Log.e(TAG, "Replay save failed", e)
                    status("Replay save failed: ${if (closed) "cancelled" else e.message ?: e.javaClass.simpleName}")
                } finally {
                    deleteInput(clip)
                    synchronized(lock) { outstanding-- }
                }
            }
        }
    }

    /** Non-blocking admission. At most two owned inputs (including the active save) are retained. */
    fun save(clip: ReplayClip) {
        val rejected = synchronized(lock) {
            when {
                closed -> "saver is closed"
                clip.durationUs != DURATION_US || clip.playbackOffsetUs < 0 ||
                    clip.playbackOffsetUs > Long.MAX_VALUE - DURATION_US -> "invalid ten-second window"
                !clip.file.isFile || clip.file.length() !in 1..MAX_INPUT_BYTES -> "input exceeds 128 MiB or is missing"
                outstanding >= 2 -> "save capacity reached (two clips)"
                else -> {
                    outstanding++
                    check(pending.offer(clip))
                    worker.value
                    null
                }
            }
        }
        if (rejected != null) {
            Log.e(TAG, rejected)
            deleteInput(clip)
            status("Replay save failed: $rejected")
        }
    }

    /** Cancels pending/active work without waiting on codecs; published gallery items survive. */
    fun close() {
        val discarded = ArrayList<ReplayClip>()
        synchronized(lock) {
            if (closed) return
            closed = true
            pending.drainTo(discarded)
            outstanding -= discarded.size
        }
        if (worker.isInitialized()) worker.value.interrupt()
        discarded.forEach(::deleteInput)
    }

    private fun status(message: String) {
        try {
            onStatus(message)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Replay status callback failed", e)
        }
    }

    private fun deleteInput(clip: ReplayClip) {
        if (!clip.releaseFile()) Log.w(TAG, "Could not delete owned replay input")
    }

    /** Blocking export for a dedicated file worker. The caller retains ownership of [clip]. */
    internal fun export(
        clip: ReplayClip,
        name: String = "${LocalDateTime.now().format(FILE_TIMESTAMP)}_replay.mp4",
        relativePath: String = "${Environment.DIRECTORY_MOVIES}/WhoElsStreamer"
    ): Uri {
        checkActive()
        status("Saving replay")
        var uri: Uri? = null
        var published = false
        try {
            uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }) ?: throw IOException("Could not create gallery item")
            resolver.openFileDescriptor(uri, "rw")?.use { destination ->
                val muxer = MediaMuxer(destination.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val output = Output(muxer)
                    transcode(clip, output)
                    checkActive()
                    output.finish()
                } finally {
                    muxer.release()
                }
            } ?: throw IOException("Could not open gallery item")
            // Check the actual container, not just the duration value subsequently put in MediaStore.
            resolver.openFileDescriptor(uri, "r")?.use { saved ->
                val metadata = MediaMetadataRetriever()
                try {
                    metadata.setDataSource(saved.fileDescriptor)
                    require(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() == 10_000L) {
                        "Encoded MP4 does not have an exact ten-second duration"
                    }
                } finally {
                    metadata.release()
                }
            } ?: throw IOException("Could not verify gallery item")
            synchronized(lock) {
                checkActive()
                val updated = resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                    put(MediaStore.Video.Media.DURATION, 10_000L)
                }, null, null)
                check(updated == 1) { "Could not publish gallery item" }
                published = true
                savedUri.value = uri
            }
            status("Replay saved: $name")
            return uri
        } finally {
            if (!published && uri != null) {
                try {
                    resolver.delete(uri, null, null)
                } catch (e: Exception) {
                    Log.e(TAG, "Could not roll back pending replay gallery item", e)
                }
            }
        }
    }

    private fun checkActive() {
        if (closed || Thread.currentThread().isInterrupted) throw CancellationException("Replay save cancelled")
    }

    private inner class Job {
        val failure = AtomicReference<Throwable?>(null)
        private val deadline = SystemClock.elapsedRealtime() + 120_000
        fun check() {
            checkActive()
            failure.get()?.let { throw IOException("Replay transcoding failed", it) }
            if (SystemClock.elapsedRealtime() > deadline) throw IOException("Replay transcoding timed out")
        }
    }

    private fun transcode(clip: ReplayClip, output: Output) {
        val job = Job()
        val children = listOf(true, false).map { isVideo ->
            thread(name = if (isVideo) "ReplaySaveVideo" else "ReplaySaveAudio") {
                try {
                    if (isVideo) video(clip, output, job) else audio(clip, output, job)
                } catch (e: Throwable) {
                    job.failure.compareAndSet(null, e)
                }
            }
        }
        var interrupted = false
        try {
            children.forEach { it.join() }
        } catch (_: InterruptedException) {
            interrupted = true
            children.forEach { it.interrupt() }
        } finally {
            // Do not delete the owned input or release the muxer while a decoder still uses it.
            children.forEach {
                while (it.isAlive) {
                    try {
                        it.join()
                    } catch (_: InterruptedException) {
                        interrupted = true
                        children.forEach { child -> child.interrupt() }
                    }
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
        job.check()
    }

    private fun select(extractor: MediaExtractor, clip: ReplayClip, video: Boolean): MediaFormat {
        extractor.setDataSource(clip.file.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                ?.startsWith(if (video) "video/" else "audio/") == true
        } ?: throw IOException("Replay is missing ${if (video) "video" else "recorded audio"}")
        extractor.selectTrack(track)
        return extractor.getTrackFormat(track)
    }

    private fun input(decoder: MediaCodec, extractor: MediaExtractor): Boolean {
        val index = decoder.dequeueInputBuffer(0)
        if (index < 0) return false
        val buffer = requireNotNull(decoder.getInputBuffer(index))
        val pts = extractor.sampleTime
        val size = if (pts < 0) -1 else extractor.readSampleData(buffer, 0)
        if (size < 0) {
            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        decoder.queueInputBuffer(index, 0, size, pts, 0)
        extractor.advance()
        return false
    }

    private fun video(clip: ReplayClip, output: Output, job: Job) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var encoderSurface: Surface? = null
        var decoderSurface: Surface? = null
        var texture: SurfaceTexture? = null
        val gl = GlCore()
        val program = TextureProgram()
        var callbacks: HandlerThread? = null
        try {
            val source = select(extractor, clip, true)
            val width = source.getInteger(MediaFormat.KEY_WIDTH)
            val height = source.getInteger(MediaFormat.KEY_HEIGHT)
            val fps = if (source.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                (source.getNumber(MediaFormat.KEY_FRAME_RATE)?.toInt() ?: 30).coerceIn(1, 120)
            } else 30
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder = codec
            codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, (width.toLong() * height * fps / 8).coerceIn(1_000_000, 20_000_000).toInt())
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderSurface = codec.createInputSurface()
            check(gl.initialize()) { "Could not initialize replay EGL" }
            val window = requireNotNull(gl.createWindowSurface(encoderSurface, width, height))
            check(gl.makeCurrent(window))
            check(program.build()) { "Could not initialize replay texture shader" }
            val textureId = gl.createExternalTexture()
            val available = Semaphore(0)
            val callbackThread = HandlerThread("ReplaySaveSurface").apply { start() }
            callbacks = callbackThread
            val decodedTexture = SurfaceTexture(textureId).apply {
                setDefaultBufferSize(width, height)
                setOnFrameAvailableListener({ available.release() }, Handler(callbackThread.looper))
            }
            texture = decodedTexture
            decoderSurface = Surface(decodedTexture)
            codec.start()
            val drain = EncoderDrain(codec, true, output, job)
            val decode = MediaCodec.createDecoderByType(requireNotNull(source.getString(MediaFormat.KEY_MIME)))
            decoder = decode
            decode.configure(source, decoderSurface, null, 0)
            decode.start()
            val info = MediaCodec.BufferInfo()
            val transform = FloatArray(16)
            val identity = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
            var inputDone = false
            var decodedDone = false
            var frames = 0
            var firstPts = -1L
            var lastPts = -1L
            while (!decodedDone) {
                job.check()
                drain.drain()
                if (!inputDone) inputDone = input(decode, extractor)
                val index = decode.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index < 0) continue
                val pts = info.presentationTimeUs
                val render = info.size > 0 && pts >= clip.playbackOffsetUs && pts < clip.playbackEndUs
                decode.releaseOutputBuffer(index, render)
                if (render) {
                    while (!available.tryAcquire(50, TimeUnit.MILLISECONDS)) {
                        job.check()
                        drain.drain()
                    }
                    decodedTexture.updateTexImage()
                    decodedTexture.getTransformMatrix(transform)
                    if (firstPts < 0) firstPts = pts
                    val stamp = if (frames == 0) 0 else pts - clip.playbackOffsetUs
                    check(stamp > lastPts) { "Replay video timestamps are not monotonic" }
                    GLES20.glViewport(0, 0, width, height)
                    program.draw(textureId, identity, transform)
                    gl.setPresentationTime(window, stamp * 1000)
                    check(gl.swapBuffers(window)) { "Could not submit replay video frame" }
                    lastPts = stamp
                    frames++
                    drain.drain()
                }
                decodedDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            }
            require(frames > 0 && firstPts - clip.playbackOffsetUs <= 250_000 &&
                lastPts >= DURATION_US - 250_000) { "Replay video does not cover the ten-second window" }
            codec.signalEndOfInputStream()
            drain.untilEnd()
        } finally {
            decoder?.let { runCatching { it.release() } }
            decoderSurface?.release()
            texture?.release()
            callbacks?.quitSafely()
            program.release()
            gl.release()
            encoderSurface?.release()
            encoder?.let { runCatching { it.release() } }
            extractor.release()
        }
    }

    private fun audio(clip: ReplayClip, output: Output, job: Job) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        try {
            val source = select(extractor, clip, false)
            val rate = source.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = source.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            require(rate in 8_000..192_000 && channels in 1..2) { "Unsupported replay audio format" }
            require(DURATION_US * rate % 1_000_000 == 0L)
            val targetFrames = DURATION_US * rate / 1_000_000
            val frameBytes = channels * 2
            source.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            val encode = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder = encode
            encode.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encode.start()
            val drain = EncoderDrain(encode, false, output, job)
            val decode = MediaCodec.createDecoderByType(requireNotNull(source.getString(MediaFormat.KEY_MIME)))
            decoder = decode
            decode.configure(source, null, null, 0)
            decode.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var basePts: Long? = null
            var decodedFrames = 0L
            var submittedFrames = 0L
            while (true) {
                job.check()
                drain.drain()
                if (!inputDone) inputDone = input(decode, extractor)
                val index = decode.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val format = decode.outputFormat
                    require(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == rate &&
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == channels &&
                        (!format.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                            format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)) {
                        "Replay audio decoder changed PCM format"
                    }
                }
                if (index < 0) continue
                try {
                    if (info.size > 0) {
                        require(info.size % frameBytes == 0) { "Incomplete decoded PCM frame" }
                        if (basePts == null) basePts = info.presentationTimeUs
                        val frames = info.size / frameBytes
                        val trim = ReplayPcmWindow.trim(
                            basePts, decodedFrames, frames,
                            rate, clip.playbackOffsetUs, clip.playbackEndUs)
                        decodedFrames += frames
                        if (trim != null) {
                            val pcm = requireNotNull(decode.getOutputBuffer(index)).duplicate()
                            pcm.position(info.offset + trim.firstFrame * frameBytes)
                            pcm.limit(pcm.position() + trim.frameCount * frameBytes)
                            while (pcm.hasRemaining()) {
                                job.check()
                                drain.drain()
                                val inputIndex = encode.dequeueInputBuffer(TIMEOUT_US)
                                if (inputIndex < 0) continue
                                val destination = requireNotNull(encode.getInputBuffer(inputIndex))
                                destination.clear()
                                val bytes = minOf(destination.remaining() / frameBytes * frameBytes, pcm.remaining())
                                check(bytes > 0) { "AAC encoder has no PCM input capacity" }
                                val part = pcm.duplicate().apply { limit(position() + bytes) }
                                destination.put(part)
                                pcm.position(pcm.position() + bytes)
                                encode.queueInputBuffer(inputIndex, 0, bytes, submittedFrames * 1_000_000 / rate, 0)
                                submittedFrames += bytes / frameBytes
                            }
                        }
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        if (submittedFrames < targetFrames) {
                            throw IOException("Recorded audio ends before the complete ten-second window")
                        }
                        break
                    }
                } finally {
                    decode.releaseOutputBuffer(index, false)
                }
            }
            check(submittedFrames == targetFrames) { "Replay PCM frame count is not exact" }
            var eosQueued = false
            while (!eosQueued) {
                job.check()
                drain.drain()
                val index = encode.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    encode.queueInputBuffer(index, 0, 0, DURATION_US, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosQueued = true
                }
            }
            drain.untilEnd()
        } finally {
            decoder?.let { runCatching { it.release() } }
            encoder?.let { runCatching { it.release() } }
            extractor.release()
        }
    }

    private inner class EncoderDrain(
        private val codec: MediaCodec,
        private val video: Boolean,
        private val output: Output,
        private val job: Job
    ) {
        private var ended = false
        private val info = MediaCodec.BufferInfo()
        fun drain(timeoutUs: Long = 0) {
            do {
                job.check()
                val index = codec.dequeueOutputBuffer(info, timeoutUs)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> output.format(video, codec.outputFormat)
                    index >= 0 -> {
                        try {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                output.sample(video, requireNotNull(codec.getOutputBuffer(index)), info)
                            }
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                    }
                    else -> return
                }
            } while (!ended)
        }
        fun untilEnd() {
            while (!ended) drain(TIMEOUT_US)
        }
    }

    /** The only shared codec resource. Copies the bounded startup backlog before releasing buffers. */
    private class Output(private val muxer: MediaMuxer) {
        private data class Packet(val video: Boolean, val data: ByteBuffer, val info: MediaCodec.BufferInfo)
        private val tracks = intArrayOf(-1, -1)
        private val first = booleanArrayOf(true, true)
        private val lastPts = longArrayOf(-1, -1)
        private val packets = ArrayList<Packet>()
        private var bufferedBytes = 0
        private var started = false
        @Synchronized fun format(video: Boolean, format: MediaFormat) {
            val slot = if (video) 0 else 1
            check(tracks[slot] == -1) { "Replay encoder changed output format twice" }
            tracks[slot] = muxer.addTrack(format)
            if (tracks.all { it >= 0 }) {
                muxer.start()
                started = true
                packets.forEach { write(it) }
                packets.clear()
                bufferedBytes = 0
            }
        }
        @Synchronized fun sample(video: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            // EOS below fixes the duration; do not include the AAC encoder's final padded packet.
            if (info.presentationTimeUs >= DURATION_US) return
            require(info.presentationTimeUs >= 0) { "Replay encoder produced a negative timestamp" }
            val copy = ByteBuffer.allocate(info.size)
            copy.put(buffer.duplicate().apply {
                position(info.offset)
                limit(info.offset + info.size)
            }).flip()
            val packet = Packet(video, copy, MediaCodec.BufferInfo().apply {
                set(0, info.size, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
            })
            if (started) write(packet) else {
                require(bufferedBytes.toLong() + info.size <= MAX_STARTUP_BYTES) { "Replay muxer startup capacity reached" }
                packets += packet
                bufferedBytes += info.size
            }
        }
        private fun write(packet: Packet) {
            val slot = if (packet.video) 0 else 1
            require(packet.info.presentationTimeUs > lastPts[slot]) { "Replay encoder timestamps are not increasing" }
            if (first[slot]) {
                require(packet.info.presentationTimeUs == 0L) { "Replay track does not start at zero" }
                if (packet.video) require(packet.info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) {
                    "Replay does not begin with a video keyframe"
                }
                first[slot] = false
            }
            muxer.writeSampleData(tracks[slot], packet.data, packet.info)
            lastPts[slot] = packet.info.presentationTimeUs
        }
        @Synchronized fun finish() {
            check(started && first.none { it }) { "Replay encoding produced no audio/video samples" }
            // MediaMuxer's documented empty EOS sample specifies the duration of the last sample.
            tracks.forEach { track ->
                muxer.writeSampleData(track, ByteBuffer.allocate(0), MediaCodec.BufferInfo().apply {
                    set(0, 0, DURATION_US, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                })
            }
            muxer.stop()
        }
    }

    companion object {
        private const val TAG = "ReplayClipSaver"
        private const val DURATION_US = 10_000_000L
        private const val MAX_INPUT_BYTES = 128L * 1024 * 1024
        private const val MAX_STARTUP_BYTES = 8L * 1024 * 1024
        private const val TIMEOUT_US = 10_000L
        private val FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT)
    }
}
