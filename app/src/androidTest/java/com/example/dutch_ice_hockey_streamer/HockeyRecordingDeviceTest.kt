package com.example.dutch_ice_hockey_streamer

import android.graphics.Color
import android.graphics.PixelFormat
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.hockey.HOCKEY_INTERNAL_OVERLAY_ID
import com.example.dutch_ice_hockey_streamer.hockey.HockeyGraphic
import com.example.dutch_ice_hockey_streamer.hockey.hockeyOverlaySelection
import com.example.dutch_ice_hockey_streamer.pipeline.GpuPipeline
import com.example.dutch_ice_hockey_streamer.pipeline.gl.GlCore
import com.example.dutch_ice_hockey_streamer.replay.LocalReplayBuffer
import com.pedro.common.TimeUtils
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class HockeyRecordingDeviceTest {
    @Test fun applicationRecorderSavesScoreboardWithSyntheticAudioAndVideo() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val id = UUID.randomUUID().toString()
        val file = File(context.cacheDir, "hockey-recording-$id.mp4")
        val directory = File(context.cacheDir, "hockey-recording-replay-$id")
        val database = "hockey-recording-$id.db"
        val replay = LocalReplayBuffer(context, directory, database)
        val failure = AtomicReference<String?>()
        val pipeline = GpuPipeline(context, ToneSource(), object : GpuPipeline.Listener {
            override fun onStreamConnected() = Unit
            override fun onStreamDisconnected() = Unit
            override fun onStreamFailed(reason: String) { failure.set(reason) }
            override fun onRecordingError(reason: String) { failure.set(reason) }
            override fun onEncoderError(reason: String) { failure.set(reason) }
            override fun onOverlayFailed(id: String, reason: String) { failure.set("$id: $reason") }
            override fun onReplayError(reason: String) { failure.set(reason) }
        }, replay)
        val preview = ImageReader.newInstance(1280, 720, PixelFormat.RGBA_8888, 3)
        val previewThread = HandlerThread("HockeyRecordingPreview").apply { start() }
        preview.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(previewThread.looper))
        val running = AtomicBoolean(true)
        var producer: Thread? = null
        var recording = false
        try {
            val replayDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (!replay.state.value.libraryReady && replay.state.value.error == null &&
                System.nanoTime() < replayDeadline) Thread.sleep(25)
            assertNull(replay.state.value.error)
            assertTrue("Isolated replay storage did not initialize", replay.state.value.libraryReady)
            instrumentation.runOnMainSync {
                pipeline.setPreviewSurface(preview.surface, 1280, 720)
                assertNull(pipeline.prepare(AppSettings(videoSize = "720p", framerate = 30,
                    audioSampleRate = 48_000, audioChannels = "Mono"), 30))
                pipeline.setOverlays(hockeyOverlaySelection(HockeyGraphic.SCOREBOARD, emptyList()))
            }
            producer = thread(name = "HockeyRecordingVideo") {
                val core = GlCore()
                try {
                    check(core.initialize())
                    val target = requireNotNull(core.createWindowSurface(
                        requireNotNull(pipeline.compositor.cameraSurface), 1280, 720))
                    check(core.makeCurrent(target))
                    var next = TimeUtils.getCurrentTimeNano()
                    while (running.get()) {
                        GLES20.glViewport(0, 0, 1280, 720)
                        GLES20.glClearColor(0f, 1f, 0f, 1f)
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                        core.setPresentationTime(target, TimeUtils.getCurrentTimeNano())
                        core.swapBuffers(target)
                        next += 1_000_000_000 / 30
                        LockSupport.parkNanos(maxOf(0, next - TimeUtils.getCurrentTimeNano()))
                    }
                } catch (e: Exception) {
                    failure.set("Synthetic video: ${e.message}")
                } finally { core.release() }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            var ready = false
            while (!ready && System.nanoTime() < deadline) {
                failure.get()?.let { throw AssertionError(it) }
                pipeline.overlayWebView(HOCKEY_INTERNAL_OVERLAY_ID)?.webView?.let { webView ->
                    val done = CountDownLatch(1)
                    instrumentation.runOnMainSync {
                        webView.evaluateJavascript("""
                            window.updateHockey ? (window.updateHockey({
                              graphic:'SCOREBOARD',homeName:'Synthetic Home',awayName:'Synthetic Away',
                              homeScore:2,awayScore:1,period:2,clock:'19:40',penalties:[]
                            }),true) : false
                        """.trimIndent()) { ready = it == "true"; done.countDown() }
                    }
                    assertTrue(done.await(5, TimeUnit.SECONDS))
                }
                if (!ready) Thread.sleep(100)
            }
            assertTrue("Hockey page not ready", ready)
            Thread.sleep(500)
            instrumentation.runOnMainSync {
                assertNull(pipeline.startRecording(file.absolutePath))
                recording = true
            }
            Thread.sleep(5_000)
            assertNull(failure.get())
            instrumentation.runOnMainSync {
                assertEquals(file.absolutePath, pipeline.stopRecording()?.absolutePath)
                recording = false
            }
            running.set(false)
            producer.join(5_000)
            assertFalse(producer.isAlive)
            assertNull(failure.get())

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                val tracks = (0 until extractor.trackCount).associateBy {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                }
                val video = requireNotNull(tracks["video/avc"])
                val audio = requireNotNull(tracks["audio/mp4a-latm"])
                fun inspect(index: Int): Pair<Int, LongRange> {
                    extractor.selectTrack(index)
                    var first = -1L
                    var last = -1L
                    var count = 0
                    while (extractor.sampleTime >= 0) {
                        val timestamp = extractor.sampleTime
                        if (first < 0) first = timestamp
                        assertTrue("Track timestamps went backwards", timestamp >= last)
                        last = timestamp
                        count++
                        extractor.advance()
                    }
                    extractor.unselectTrack(index)
                    extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    return count to (first..last)
                }
                val (videoSamples, videoTimes) = inspect(video)
                val (audioSamples, audioTimes) = inspect(audio)
                assertTrue("Too few video samples: $videoSamples", videoSamples >= 60)
                assertTrue("Too few audio samples: $audioSamples", audioSamples >= 100)
                assertTrue("Video span too short", videoTimes.last - videoTimes.first >= 2_000_000)
                assertTrue("Audio span too short", audioTimes.last - audioTimes.first >= 2_000_000)
                assertTrue("Track starts are more than 500 ms apart: $videoTimes / $audioTimes",
                    kotlin.math.abs(videoTimes.first - audioTimes.first) <= 500_000)
                assertTrue("Track ends are more than 500 ms apart: $videoTimes / $audioTimes",
                    kotlin.math.abs(videoTimes.last - audioTimes.last) <= 500_000)
                extractor.selectTrack(audio)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val decoder = MediaCodec.createDecoderByType("audio/mp4a-latm")
                try {
                    decoder.configure(extractor.getTrackFormat(audio), null, null, 0)
                    decoder.start()
                    val info = MediaCodec.BufferInfo()
                    val decodeDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    var inputEnded = false
                    var peak = 0
                    while (peak < 1_000 && System.nanoTime() < decodeDeadline) {
                        if (!inputEnded) {
                            val inputIndex = decoder.dequeueInputBuffer(10_000)
                            if (inputIndex >= 0) {
                                val input = requireNotNull(decoder.getInputBuffer(inputIndex))
                                input.clear()
                                val size = extractor.readSampleData(input, 0)
                                if (size < 0) {
                                    decoder.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputEnded = true
                                } else {
                                    decoder.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                        val outputIndex = decoder.dequeueOutputBuffer(info, 10_000)
                        if (outputIndex >= 0) {
                            val output = requireNotNull(decoder.getOutputBuffer(outputIndex))
                                .duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
                            output.position(info.offset)
                            output.limit(info.offset + info.size)
                            while (output.remaining() >= 2) {
                                peak = maxOf(peak, kotlin.math.abs(output.short.toInt()))
                            }
                            decoder.releaseOutputBuffer(outputIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                    }
                    assertTrue("Decoded audio does not contain the synthetic tone (peak=$peak)", peak >= 1_000)
                } finally {
                    decoder.stop()
                    decoder.release()
                }
            } finally { extractor.release() }

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                val duration = requireNotNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
                val bitmap = requireNotNull(retriever.getFrameAtTime((duration - 500) * 1_000,
                    MediaMetadataRetriever.OPTION_CLOSEST))
                try {
                    val bg = bitmap.getPixel(1000, 400)
                    val black = bitmap.getPixel(20, 20)
                    val white = bitmap.getPixel(126, 20)
                    assertTrue("Video background missing", Color.green(bg) > 160 && Color.red(bg) < 80 && Color.blue(bg) < 80)
                    assertTrue("Scoreboard background missing", Color.red(black) < 80 && Color.green(black) < 80 && Color.blue(black) < 80)
                    assertTrue("Score cell missing", Color.red(white) > 170 && Color.green(white) > 170 && Color.blue(white) > 170)
                } finally { bitmap.recycle() }
            } finally { retriever.release() }
        } finally {
            running.set(false)
            producer?.join(5_000)
            instrumentation.runOnMainSync {
                if (recording) pipeline.stopRecording()
                pipeline.dispose()
            }
            preview.close()
            previewThread.quitSafely()
            instrumentation.waitForIdleSync()
            if (file.exists()) assertTrue("Could not remove synthetic recording", file.delete())
            directory.listFiles()?.forEach { assertTrue(it.delete()) }
            if (directory.exists()) assertTrue(directory.delete())
            context.deleteDatabase(database)
        }
    }

    private class ToneSource : AudioSource() {
        private val running = AtomicBoolean()
        private var producer: Thread? = null
        override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean,
                            noiseSuppressor: Boolean) = sampleRate == 48_000 && !isStereo
        override fun start(getMicrophoneData: GetMicrophoneData) {
            if (!running.compareAndSet(false, true)) return
            producer = thread(name = "HockeyRecordingAudio") {
                val origin = TimeUtils.getCurrentTimeNano()
                var samples = 0L
                while (running.get()) {
                    val pcm = ByteArray(2048)
                    for (i in 0 until 1024) {
                        val value = (sin(2 * PI * 440 * (samples + i) / 48_000) * 12_000).toInt()
                        pcm[2 * i] = value.toByte()
                        pcm[2 * i + 1] = (value shr 8).toByte()
                    }
                    getMicrophoneData.inputPCMData(Frame(pcm, 0, pcm.size, origin / 1000 + samples * 1_000_000 / 48_000))
                    samples += 1024
                    LockSupport.parkNanos(maxOf(0, origin + samples * 1_000_000_000 / 48_000 - TimeUtils.getCurrentTimeNano()))
                }
            }
        }
        override fun stop() { running.set(false); producer?.join(2_000); producer = null }
        override fun isRunning() = running.get()
        override fun release() = stop()
    }
}
