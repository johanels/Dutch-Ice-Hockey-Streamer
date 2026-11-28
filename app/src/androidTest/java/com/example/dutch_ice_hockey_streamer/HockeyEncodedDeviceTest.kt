package com.example.dutch_ice_hockey_streamer

import android.graphics.Color
import android.graphics.PixelFormat
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.hockey.HOCKEY_INTERNAL_OVERLAY_ID
import com.example.dutch_ice_hockey_streamer.hockey.HockeyGraphic
import com.example.dutch_ice_hockey_streamer.hockey.hockeyOverlaySelection
import com.example.dutch_ice_hockey_streamer.pipeline.FrameCompositor
import com.example.dutch_ice_hockey_streamer.pipeline.SurfaceVideoEncoder
import com.example.dutch_ice_hockey_streamer.pipeline.gl.GlCore
import com.pedro.common.VideoCodec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class HockeyEncodedDeviceTest {
    @Test fun scoreboardSurvivesH264EncodingAndMp4Muxing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("hockey-encoded-", ".mp4", context.cacheDir)
        val imageFile = File(context.cacheDir, "hockey-encoded-synthetic.png")
        val failure = AtomicReference<String?>()
        val frames = AtomicInteger()
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var track = -1
        val encoder = SurfaceVideoEncoder(object : SurfaceVideoEncoder.Listener {
            override fun onVideoFormat(format: MediaFormat) {
                try {
                    track = muxer.addTrack(format)
                    muxer.start()
                    muxerStarted = true
                } catch (e: Exception) {
                    failure.set("Muxer setup: ${e.message}")
                }
            }
            override fun onCodecConfig(csd0: ByteBuffer, csd1: ByteBuffer?, csd2: ByteBuffer?) = Unit
            override fun onEncodedFrame(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
                if (!muxerStarted || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
                try {
                    muxer.writeSampleData(track, buffer, info)
                    frames.incrementAndGet()
                } catch (e: Exception) {
                    failure.set("Muxer write: ${e.message}")
                }
            }
            override fun onEncoderError(reason: String) { failure.set(reason) }
        })
        val compositor = FrameCompositor(context, onOverlayFailed = { id, reason -> failure.set("$id: $reason") })
        val preview = ImageReader.newInstance(640, 360, PixelFormat.RGBA_8888, 3)
        val previewThread = HandlerThread("HockeyEncodedPreview").apply { start() }
        preview.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(previewThread.looper))
        val running = AtomicBoolean(true)
        var producer: Thread? = null
        var finalized = false
        try {
            assertNull(encoder.prepare(640, 360, 30, 2_000_000, 1, VideoCodec.H264))
            compositor.setOutputSize(640, 360)
            assertNull(compositor.start(640, 360))
            assertTrue(compositor.setEncoderSurface(encoder.inputSurface(), 640, 360))
            compositor.setPreviewSurface(preview.surface, 640, 360)
            compositor.setOverlays(hockeyOverlaySelection(HockeyGraphic.SCOREBOARD, emptyList()))
            assertTrue(encoder.start())
            producer = thread(name = "HockeyEncodedSyntheticCamera") {
                val core = GlCore()
                try {
                    check(core.initialize())
                    val target = requireNotNull(core.createWindowSurface(requireNotNull(compositor.cameraSurface), 640, 360))
                    check(core.makeCurrent(target))
                    while (running.get()) {
                        GLES20.glViewport(0, 0, 640, 360)
                        GLES20.glClearColor(0f, 1f, 0f, 1f)
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                        core.setPresentationTime(target, System.nanoTime())
                        core.swapBuffers(target)
                        Thread.sleep(33)
                    }
                } catch (e: Exception) {
                    failure.set("Synthetic video: ${e.message}")
                } finally {
                    core.release()
                }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            var ready = false
            while (System.nanoTime() < deadline && !ready) {
                failure.get()?.let { throw AssertionError(it) }
                val webView = compositor.overlayWebView(HOCKEY_INTERNAL_OVERLAY_ID)?.webView
                if (webView != null) {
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
            val startFrames = frames.get()
            val frameDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (frames.get() < startFrames + 60 && System.nanoTime() < frameDeadline) {
                failure.get()?.let { throw AssertionError(it) }
                Thread.sleep(50)
            }
            assertTrue("Not enough frames encoded after the graphic was shown", frames.get() >= startFrames + 60)
            running.set(false)
            producer.join(5_000)
            assertFalse("Synthetic video producer did not stop", producer.isAlive)
            compositor.setEncoderSurface(null, 0, 0)
            encoder.stop()
            assertNull(failure.get())
            assertTrue(muxerStarted)
            muxer.stop()
            finalized = true
            muxer.release()

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                assertEquals(1, extractor.trackCount)
                assertEquals("video/avc", extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME))
                extractor.selectTrack(0)
                var samples = 0
                while (extractor.sampleTime >= 0) {
                    samples++
                    extractor.advance()
                }
                assertTrue("MP4 did not contain enough video samples", samples >= 60)
            } finally { extractor.release() }

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                val durationMs = requireNotNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
                assertTrue("Recording too short", durationMs >= 2_000)
                val bitmap = requireNotNull(retriever.getFrameAtTime((durationMs - 500) * 1_000,
                    MediaMetadataRetriever.OPTION_CLOSEST))
                try {
                    val background = bitmap.getPixel(500, 200)
                    val score = bitmap.getPixel(10, 10)
                    val whiteScore = bitmap.getPixel(63, 10)
                    assertTrue("Transparent area did not preserve green video",
                        Color.green(background) > 160 && Color.red(background) < 80 && Color.blue(background) < 80)
                    assertTrue("Scoreboard background missing after decoding",
                        Color.red(score) < 80 && Color.green(score) < 80 && Color.blue(score) < 80)
                    assertTrue("Scoreboard score cell missing after decoding",
                        Color.red(whiteScore) > 170 && Color.green(whiteScore) > 170 && Color.blue(whiteScore) > 170)
                    imageFile.outputStream().use { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { bitmap.recycle() }
            } finally { retriever.release() }
        } finally {
            running.set(false)
            producer?.join(5_000)
            compositor.setEncoderSurface(null, 0, 0)
            compositor.setPreviewSurface(null, 0, 0)
            encoder.release()
            if (!finalized) {
                if (muxerStarted) muxer.stop()
                muxer.release()
            }
            compositor.release()
            preview.close()
            previewThread.quitSafely()
            instrumentation.waitForIdleSync()
            assertTrue("Could not remove synthetic recording", file.delete())
        }
    }
}
