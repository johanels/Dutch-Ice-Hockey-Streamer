package com.example.dutch_ice_hockey_streamer

import android.app.Application
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.milliseconds

/** Drives the real StreamingViewModel capture path (button -> save -> eligibility -> transport). */
@RunWith(AndroidJUnit4::class)
class ScreenshotViewModelDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    private class Sent(val capture: ScreenshotCapture, val filename: String, val bytes: Int)

    private class RecordingTransport : ScreenshotTransport {
        val sent = Channel<Sent>(Channel.UNLIMITED)
        override suspend fun send(capture: ScreenshotCapture, image: ScreenshotImage): ScreenshotReply {
            val bytes = withContext(Dispatchers.IO) { image.open().use { it.readBytes().size } }
            sent.send(Sent(capture, image.filename, bytes))
            return ScreenshotReply(201, "Upload confirmed", confirmed = true)
        }
    }

    private suspend fun capture(viewModel: StreamingViewModel): String = withContext(Dispatchers.Main) {
        // Same sequence as MainPreviewScreen.takeScreenshot after a successful PixelCopy.
        val id = viewModel.beginScreenshot()!!
        val bitmap = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        viewModel.saveScreenshot(bitmap, png = true, quality = 100, captureId = id)
        id
    }

    private suspend fun statusFor(viewModel: StreamingViewModel, id: String, prefix: String) =
        withTimeout(10_000.milliseconds) {
            viewModel.screenshotStatus.first { it?.captureId == id && it.message.startsWith(prefix) }!!
        }

    @Test
    fun everyCaptureUploadsOnceWithConfiguredSiteUidRegardlessOfStreaming(): Unit = runBlocking {
        // Read-only: never rewrites the user's stored overlays.
        val target = SettingsRepository(app).settingsFlow.first().overlayItems.screenshotTarget()
        assumeTrue("No enabled /overlay/{uid} URL overlay configured", target != null)
        val started = System.currentTimeMillis() / 1000
        val store = ViewModelStore()
        val transport = RecordingTransport()
        try {
            val viewModel = withContext(Dispatchers.Main) {
                ViewModelProvider(store, object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        StreamingViewModel(app, transport) as T
                })[StreamingViewModel::class.java]
            }
            delay(500.milliseconds)

            // Not streaming: captures still upload immediately, once each.
            val idle = capture(viewModel)
            val confirmed = statusFor(viewModel, idle, "Saved locally; upload confirmed")
            assertEquals(ScreenshotPhase.UPLOADED, confirmed.phase)
            val sent = withTimeout(5_000.milliseconds) { transport.sent.receive() }
            assertEquals(idle, sent.capture.captureId)
            assertEquals(target, sent.capture.target)
            assertTrue(target!!.endpoint.endsWith("/api/v1/overlay/${target.uid}/screenshots"))
            assertTrue(sent.filename.matches(Regex("\\d{14}_screenshot\\.png")))
            assertTrue(sent.bytes > 0)

            // Streaming state changes neither eligibility nor endpoint.
            withContext(Dispatchers.Main) { viewModel.streamEvents.onStreamConnected() }
            val live = capture(viewModel)
            assertNotEquals(idle, live)
            statusFor(viewModel, live, "Saved locally; upload confirmed")
            assertEquals(live, withTimeout(5_000.milliseconds) { transport.sent.receive() }.capture.captureId)
            withContext(Dispatchers.Main) { viewModel.streamEvents.onStreamFailed("probe ended") }
            val after = capture(viewModel)
            statusFor(viewModel, after, "Saved locally; upload confirmed")
            assertEquals(after, withTimeout(5_000.milliseconds) { transport.sent.receive() }.capture.captureId)
            delay(300.milliseconds)
            assertTrue("Exactly one request per capture", transport.sent.isEmpty)

        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            withContext(Dispatchers.IO) { deleteImagesSince(started) }
        }
    }

    private fun deleteImagesSince(seconds: Long) {
        val resolver = app.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        resolver.query(collection, arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.DATE_ADDED} >= ? AND ${MediaStore.Images.Media.OWNER_PACKAGE_NAME} = ?",
            arrayOf((seconds - 1).toString(), app.packageName), null)?.use { cursor ->
            while (cursor.moveToNext()) {
                resolver.delete(ContentUris.withAppendedId(collection, cursor.getLong(0)), null, null)
            }
        }
    }
}
