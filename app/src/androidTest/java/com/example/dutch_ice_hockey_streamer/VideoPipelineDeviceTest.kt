package com.example.dutch_ice_hockey_streamer

import android.opengl.GLES20
import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.ImageReader
import android.graphics.PixelFormat
import android.util.Range
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.VideoCapture
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.example.dutch_ice_hockey_streamer.pipeline.FrameCompositor
import com.example.dutch_ice_hockey_streamer.pipeline.CameraXFrameSource
import com.example.dutch_ice_hockey_streamer.pipeline.SurfaceVideoEncoder
import com.pedro.common.VideoCodec
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.pipeline.gl.GlCore
import com.example.dutch_ice_hockey_streamer.pipeline.gl.TextureProgram
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySource
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.WebViewOverlayLayer
import java.nio.ByteBuffer
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoPipelineDeviceTest {
    @Test
    fun probes4k60WithoutChangingSettings() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        }
        val result = VideoCaptureProbe(context).run("0", 3840, 2160, 60)
        android.util.Log.i("VideoPipelineDeviceTest", "4K60 capture probe: $result")
        assertTrue("Capture check must report a reason", result.message.isNotBlank())
        if (result.supported) assertTrue(result.measuredFps >= 57.0)
    }

    @android.annotation.SuppressLint("RestrictedApi")
    @Test
    fun cameraX4k60ReachesPreviewAndRecordedEncoder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        }
        val available = VideoSettingsCapabilitiesProvider(context).forCamera("0", CameraSelector.LENS_FACING_BACK, "H264")
        org.junit.Assume.assumeTrue(60 in (available.frameRates["2160p"].orEmpty() + available.unverifiedFrameRates["2160p"].orEmpty()))
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        val file = File(context.cacheDir, "capture-4k60-test.mp4")
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var track = -1
        val frames = AtomicInteger()
        val error = AtomicReference<String?>()
        val encoder = SurfaceVideoEncoder(object : SurfaceVideoEncoder.Listener {
            override fun onVideoFormat(format: MediaFormat) {
                track = muxer.addTrack(format)
                muxer.start()
                muxerStarted = true
            }
            override fun onCodecConfig(csd0: ByteBuffer, csd1: ByteBuffer?, csd2: ByteBuffer?) = Unit
            override fun onEncodedFrame(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
                if (muxerStarted) {
                    muxer.writeSampleData(track, buffer, info)
                    frames.incrementAndGet()
                }
            }
            override fun onEncoderError(reason: String) { error.set(reason) }
        })
        val compositor = FrameCompositor(context)
        val previewThread = HandlerThread("ProbePreview").apply { start() }
        val preview = ImageReader.newInstance(1920, 1080, PixelFormat.RGBA_8888, 3)
        val previewFrames = AtomicInteger()
        preview.setOnImageAvailableListener({
            it.acquireLatestImage()?.use { previewFrames.incrementAndGet() }
        }, Handler(previewThread.looper))
        val provider = ProcessCameraProvider.getInstance(context).get(10, TimeUnit.SECONDS)
        try {
            assertNull(encoder.prepare(3840, 2160, 60, 20_000_000, 2, VideoCodec.H264, avcProfile("High Profile")))
            compositor.setOutputSize(3840, 2160)
            assertNull(compositor.start(3840, 2160))
            assertTrue(compositor.setEncoderSurface(encoder.inputSurface(), 3840, 2160))
            compositor.setPreviewSurface(preview.surface, 1920, 1080)
            val overlayHtml = "<html><body style='margin:0;background:transparent'>" +
                "<div id='colour' style='width:400px;height:200px;background:lime'></div>" +
                "<script>setInterval(()=>document.getElementById('colour').style.background=" +
                "['red','lime','blue'][Math.floor(Date.now()/100)%3],100)</script></body></html>"
            val overlayUrl = "data:text/html," +
                java.net.URLEncoder.encode(overlayHtml, "UTF-8").replace("+", "%20")
            compositor.setOverlays(listOf(
                OverlaySpec("bitmap-overlay-one", 0, OverlaySource.Html(overlayUrl)),
                OverlaySpec("bitmap-overlay-two", 1, OverlaySource.Html(overlayUrl))
            ))
            assertTrue(encoder.start())
            instrumentation.runOnMainSync {
                owner.registry.currentState = Lifecycle.State.RESUMED
                val source = CameraXFrameSource(compositor).apply { setActive(true) }
                val capture = VideoCapture.Builder(source)
                    .setCustomOrderedResolutions(listOf(Size(3840, 2160)))
                    .setTargetFrameRate(Range(60, 60))
                    .build()
                val camera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, capture)
                applyCameraVideoSettings(
                    camera.cameraControl, camera.cameraInfo,
                    AppSettings(videoSize = "2160p", framerate = 60, antiFlicker = "Disable")
                )
            }
            Thread.sleep(3000)
            val start = frames.get()
            val previewStart = previewFrames.get()
            val startNanos = System.nanoTime()
            Thread.sleep(10000)
            val seconds = (System.nanoTime() - startNanos) / 1_000_000_000.0
            val delivered = (frames.get() - start) / seconds
            val previewFps = (previewFrames.get() - previewStart) / seconds
            android.util.Log.i("VideoPipelineDeviceTest", "CameraX 4K60 with two bitmap overlays: encoder=$delivered fps, preview=$previewFps fps, bytes=${file.length()}")
            assertNull(error.get())
            assertTrue("CameraX encoder delivered only $delivered fps", delivered >= 57.0)
            assertTrue("Preview delivered only $previewFps fps", previewFps >= 57.0)
        } finally {
            instrumentation.runOnMainSync {
                provider.unbindAll()
                owner.registry.currentState = Lifecycle.State.DESTROYED
            }
            compositor.setEncoderSurface(null, 0, 0)
            encoder.release()
            compositor.release()
            preview.close()
            previewThread.quitSafely()
            if (muxerStarted) muxer.stop()
            muxer.release()
            file.delete()
        }
    }

    @Test
    fun htmlTransparencySurvives300FramesIncludingOpaqueBlackContent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val thread = HandlerThread("OverlayTransparencyTest").apply { start() }
        val handler = Handler(thread.looper)
        fun <T> onGl(block: () -> T): T {
            val task = FutureTask(block)
            handler.post(task)
            return task.get(10, TimeUnit.SECONDS)
        }
        val core = GlCore()
        val program = TextureProgram()
        val html = "<html><body style='margin:0;background:transparent'>" +
            "<div style='position:absolute;left:910px;top:490px;width:100px;height:100px;background:black'></div>" +
            "<div style='position:absolute;left:200px;top:200px;width:100px;height:100px;background:red'></div>" +
            "<div style='position:absolute;left:400px;top:200px;width:100px;height:100px;background:lime'></div>" +
            "<div style='position:absolute;left:600px;top:200px;width:100px;height:100px;background:blue'></div>" +
            "<div style='position:absolute;left:800px;top:200px;width:100px;height:100px;background:white'></div>" +
            "<div id='animated' style='position:absolute;left:1000px;top:200px;width:100px;height:100px;background:cyan'></div>" +
            "<script>setInterval(()=>{let e=document.getElementById('animated');" +
            "e.style.background=e.style.background==='cyan'?'yellow':'cyan'},100)</script>" +
            "</body></html>"
        val layer = WebViewOverlayLayer(
            context, core, OverlaySpec("transparency-test", 0,
                OverlaySource.Html("data:text/html," + java.net.URLEncoder.encode(html, "UTF-8").replace("+", "%20"))),
            onFailed = { _, reason -> throw AssertionError(reason) }
        )
        try {
            val target = onGl {
                assertTrue(core.initialize())
                assertTrue(core.makeCurrent(null))
                assertTrue(program.build())
                layer.onGlReady()
                requireNotNull(core.createFramebuffer(1920, 1080))
            }
            var ready = false
            for (i in 0 until 150) {
                ready = onGl {
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                    layer.updateFrame()
                    layer.isReady
                }
                if (ready) break
                Thread.sleep(33)
            }
            assertTrue("HTML overlay did not become ready", ready)
            Thread.sleep(1000)
            val animationColours = mutableSetOf<Int>()
            for (i in 0 until 300) {
                onGl {
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                    layer.updateFrame()
                    target.bind()
                    GLES20.glViewport(0, 0, 1920, 1080)
                    GLES20.glEnable(GLES20.GL_BLEND)
                    GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                    GLES20.glClearColor(1f, 0f, 0f, 1f)
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                    layer.drawFrame(program, 1920, 1080)
                    fun pixel(x: Int, y: Int): Int {
                        val buffer = ByteBuffer.allocateDirect(4)
                        GLES20.glReadPixels(x, y, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
                        return buffer.getInt(0)
                    }
                    assertEquals("Transparent region flashed black on frame $i", 0xff0000ff.toInt(), pixel(100, 100))
                    assertEquals("Opaque black HTML content must remain black", 0x000000ff, pixel(960, 540))
                    assertEquals("Red channel corrupted", 0xff0000ff.toInt(), pixel(250, 830))
                    assertEquals("Green channel corrupted", 0x00ff00ff, pixel(450, 830))
                    assertEquals("Blue channel corrupted", 0x0000ffff, pixel(650, 830))
                    assertEquals("White content tinted", 0xffffffff.toInt(), pixel(850, 830))
                    animationColours += pixel(1050, 830)
                    assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError())
                }
                Thread.sleep(33)
            }
            assertEquals("Animated HTML must refresh, not freeze", setOf(0x00ffffff, 0xffff00ff.toInt()), animationColours)
            onGl { target.release() }
        } finally {
            onGl {
                layer.release()
                program.release()
                core.release()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            thread.quitSafely()
        }
    }
}
