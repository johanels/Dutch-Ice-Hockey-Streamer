package com.example.dutch_ice_hockey_streamer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.ImageReader
import android.opengl.GLES20
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.pipeline.FrameCompositor
import com.example.dutch_ice_hockey_streamer.pipeline.gl.GlCore
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySource
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec
import com.example.dutch_ice_hockey_streamer.hockey.HockeyGraphic
import com.example.dutch_ice_hockey_streamer.hockey.hockeyOverlaySelection
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class HockeyCompositorDeviceTest {
    @Test fun hockeyCompositeKeepsExternalAndReachesBothOutputs() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val failure = AtomicReference<String?>()
        val compositor = FrameCompositor(context, onOverlayFailed = { id, reason -> failure.set("$id: $reason") })
        val preview = ImageReader.newInstance(640, 360, PixelFormat.RGBA_8888, 3)
        val encoderOutput = ImageReader.newInstance(640, 360, PixelFormat.RGBA_8888, 3)
        val running = AtomicBoolean(true)
        var producer: Thread? = null
        val externalHtml = "<html><body style='margin:0;background:transparent'>" +
            "<div style='width:60px;height:40px;background:red'></div>" +
            "<div style='position:absolute;left:400px;top:150px;width:10px;height:10px;background:red'></div></body></html>"
        val external = OverlaySpec("external-test", 0, OverlaySource.Html("data:text/html," +
            java.net.URLEncoder.encode(externalHtml, "UTF-8").replace("+", "%20")))

        fun frame(reader: ImageReader): Bitmap? {
            val image = reader.acquireLatestImage() ?: return null
            image.use {
                val plane = it.planes[0]
                val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
                val pixels = IntArray(640 * 360)
                for (y in 0 until 360) for (x in 0 until 640) {
                    val offset = y * plane.rowStride + x * plane.pixelStride
                    pixels[y * 640 + x] = Color.rgb(
                        plane.buffer.get(offset).toInt() and 255,
                        plane.buffer.get(offset + 1).toInt() and 255,
                        plane.buffer.get(offset + 2).toInt() and 255)
                }
                bitmap.setPixels(pixels, 0, 640, 0, 0, 640, 360)
                return bitmap
            }
        }
        fun awaitFrame(reader: ImageReader, description: String, matches: (Bitmap) -> Boolean): Bitmap {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (System.nanoTime() < deadline) {
                failure.get()?.let { throw AssertionError(it) }
                (if (reader === preview) encoderOutput else preview).acquireLatestImage()?.close()
                val bitmap = frame(reader)
                if (bitmap != null) {
                    if (matches(bitmap)) return bitmap
                    bitmap.recycle()
                }
                Thread.sleep(50)
            }
            throw AssertionError("Timed out waiting for $description")
        }
        fun green(color: Int) = Color.green(color) > 180 && Color.red(color) < 60 && Color.blue(color) < 60
        fun red(color: Int) = Color.red(color) > 180 && Color.green(color) < 60 && Color.blue(color) < 60
        fun blue(color: Int) = Color.blue(color) > 150 && Color.red(color) < 60 && Color.green(color) < 100
        fun black(color: Int) = Color.red(color) < 60 && Color.green(color) < 60 && Color.blue(color) < 60
        try {
            compositor.setOutputSize(640, 360)
            assertNull(compositor.start(640, 360))
            compositor.setPreviewSurface(preview.surface, 640, 360)
            assertTrue(compositor.setEncoderSurface(encoderOutput.surface, 640, 360))
            producer = thread(name = "HockeySyntheticCamera") {
                val core = GlCore()
                try {
                    check(core.initialize())
                    val surface = requireNotNull(core.createWindowSurface(requireNotNull(compositor.cameraSurface), 640, 360))
                    check(core.makeCurrent(surface))
                    while (running.get()) {
                        GLES20.glViewport(0, 0, 640, 360)
                        GLES20.glClearColor(0f, 1f, 0f, 1f)
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                        core.setPresentationTime(surface, System.nanoTime())
                        core.swapBuffers(surface)
                        Thread.sleep(33)
                    }
                } catch (e: Exception) {
                    failure.set("Synthetic camera: ${e.message}")
                } finally {
                    core.release()
                }
            }
            compositor.setOverlays(hockeyOverlaySelection(null, listOf(external)))
            awaitFrame(preview, "external overlay") { red(it.getPixel(20, 10)) && green(it.getPixel(500, 200)) }.recycle()
            compositor.setOverlays(hockeyOverlaySelection(HockeyGraphic.SCOREBOARD, listOf(external)))
            val pageDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            var ready = false
            while (System.nanoTime() < pageDeadline && !ready) {
                val webView = compositor.overlayWebView("internal-hockey")?.webView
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
            val screenshot = awaitFrame(preview, "hockey preview") {
                black(it.getPixel(10, 10)) && red(it.getPixel(405, 155)) && green(it.getPixel(500, 200))
            }
            try {
                File(context.cacheDir, "hockey-composite-synthetic.png").outputStream().use {
                    assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { screenshot.recycle() }
            awaitFrame(encoderOutput, "hockey encoder output") {
                black(it.getPixel(10, 10)) && red(it.getPixel(405, 155)) && green(it.getPixel(500, 200))
            }.recycle()
            val penaltiesUpdated = CountDownLatch(1)
            instrumentation.runOnMainSync {
                requireNotNull(compositor.overlayWebView("internal-hockey")?.webView).evaluateJavascript("""
                    window.updateHockey({
                      graphic:'SCOREBOARD',homeName:'Synthetic Home',awayName:'Synthetic Away',
                      homeScore:2,awayScore:1,period:2,clock:'19:40',
                      penalties:Array.from({length:24},(_,i)=>({
                        side:i%2?'AWAY':'HOME',minutes:1,seconds:i,remaining:true
                      }))
                    }); true
                """.trimIndent()) { penaltiesUpdated.countDown() }
            }
            assertTrue("Penalties graphic did not update", penaltiesUpdated.await(5, TimeUnit.SECONDS))
            fun penaltyFrame(bitmap: Bitmap): Boolean {
                var rows = 0
                var wasRed = false
                for (y in 55 until 160) {
                    val hasRed = (0 until 640).count { red(bitmap.getPixel(it, y)) } > 30
                    if (hasRed && !wasRed) rows++
                    wasRed = hasRed
                }
                return rows >= 3 && green(bitmap.getPixel(500, 200))
            }
            val penaltiesScreenshot = awaitFrame(preview, "wrapped penalties preview", ::penaltyFrame)
            try {
                File(context.cacheDir, "hockey-penalties-synthetic.png").outputStream().use {
                    assertTrue(penaltiesScreenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { penaltiesScreenshot.recycle() }
            awaitFrame(encoderOutput, "wrapped penalties encoder output", ::penaltyFrame).recycle()
            val teamsUpdated = CountDownLatch(1)
            instrumentation.runOnMainSync {
                requireNotNull(compositor.overlayWebView("internal-hockey")?.webView).evaluateJavascript("""
                    window.updateHockey({
                      graphic:'TEAMS',homeName:'Synthetic Home',awayName:'Synthetic Away',
                      items:[{side:'HOME',name:'Home player'},
                        ...Array.from({length:20},(_,i)=>({side:'AWAY',name:'Away '+i}))]
                    }); true
                """.trimIndent()) { teamsUpdated.countDown() }
            }
            assertTrue("Teams graphic did not update", teamsUpdated.await(5, TimeUnit.SECONDS))
            fun teamsFrame(bitmap: Bitmap) =
                red(bitmap.getPixel(25, 40)) && green(bitmap.getPixel(200, 40)) &&
                    blue(bitmap.getPixel(330, 40)) && green(bitmap.getPixel(600, 350))
            val teamsScreenshot = awaitFrame(preview, "unequal teams preview", ::teamsFrame)
            try {
                File(context.cacheDir, "hockey-teams-synthetic.png").outputStream().use {
                    assertTrue(teamsScreenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { teamsScreenshot.recycle() }
            awaitFrame(encoderOutput, "unequal teams encoder output", ::teamsFrame).recycle()
            compositor.setOverlays(hockeyOverlaySelection(null, listOf(external)))
            awaitFrame(preview, "restored external overlay") {
                red(it.getPixel(20, 10)) && green(it.getPixel(500, 200))
            }.recycle()
            awaitFrame(encoderOutput, "restored external encoder output") {
                red(it.getPixel(20, 10)) && green(it.getPixel(500, 200))
            }.recycle()
            assertNull(failure.get())
        } finally {
            running.set(false)
            producer?.join(5_000)
            compositor.setEncoderSurface(null, 0, 0)
            compositor.setPreviewSurface(null, 0, 0)
            compositor.release()
            preview.close()
            encoderOutput.close()
            instrumentation.waitForIdleSync()
        }
    }
}
