package com.example.dutch_ice_hockey_streamer.youtube

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.OnboardingTestActivity
import com.example.dutch_ice_hockey_streamer.YouTubeRecordAction
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class YouTubeStreamDialogsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<OnboardingTestActivity>()

    private fun thumbnail(): ByteArray {
        val image = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.rgb(24, 78, 124))
        return try {
            ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally { image.recycle() }
    }

    @Test fun thumbnailHasCenteredTitleBackCloseAndBottomActionsInPortrait() =
        thumbnailLayout(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)

    @Test fun thumbnailHasCenteredTitleBackCloseAndBottomActionsInLandscape() =
        thumbnailLayout(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)

    private fun thumbnailLayout(orientation: Int) {
        compose.runOnUiThread { compose.activity.requestedOrientation = orientation }
        val expected = if (orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
            Configuration.ORIENTATION_PORTRAIT else Configuration.ORIENTATION_LANDSCAPE
        compose.waitUntil(5_000) { compose.activity.resources.configuration.orientation == expected }
        var back = 0
        var close = 0
        var capture = 0
        var use = 0
        val bytes = thumbnail()
        compose.setContent {
            MaterialTheme {
                YouTubeThumbnailDialog(bytes, null, false,
                    { back++ }, { close++ }, { capture++ }, { use++ })
            }
        }
        try {
            compose.onNodeWithText("YouTube Thumbnail").assertIsDisplayed()
            compose.onAllNodesWithText("Close").assertCountEquals(0)
            val title = compose.onNodeWithText("YouTube Thumbnail").fetchSemanticsNode().boundsInRoot
            val backBounds = compose.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot
            val closeBounds = compose.onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInRoot
            val preview = compose.onNodeWithContentDescription("Start overlay thumbnail").fetchSemanticsNode().boundsInRoot
            val captureBounds = compose.onNodeWithText("Capture Again").fetchSemanticsNode().boundsInRoot
            val useBounds = compose.onNodeWithText("Use Thumbnail").fetchSemanticsNode().boundsInRoot
            assertEquals((backBounds.center.x + closeBounds.center.x) / 2, title.center.x, 2f)
            assertTrue(preview.width > 0 && preview.height > 0)
            assertTrue("Preview must fit above actions", preview.bottom <= captureBounds.top)
            assertEquals(captureBounds.center.y, useBounds.center.y, 2f)
            compose.onNodeWithText("Capture Again").assertIsDisplayed().performClick()
            compose.onNodeWithText("Use Thumbnail").assertIsDisplayed().performClick()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithContentDescription("Close").performClick()
            saveScreenshot("youtube-thumbnail-${expected}.png")
        } finally {
            compose.runOnUiThread {
                compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
        assertEquals(1, back)
        assertEquals(1, close)
        assertEquals(1, capture)
        assertEquals(1, use)
    }

    @Test fun unavailableLogosBlockUseButAllowRetryAfterFailure() {
        val error = mutableStateOf<String?>(null)
        val capturing = mutableStateOf(true)
        var captures = 0
        compose.setContent {
            MaterialTheme {
                YouTubeThumbnailDialog(null, error.value, capturing.value, {}, {}, { captures++ }, {})
            }
        }
        compose.onNodeWithText("Waiting for team logos and the Start graphic...").assertIsDisplayed()
        compose.onNodeWithText("Use Thumbnail").assertIsNotEnabled()
        compose.onNodeWithText("Capture Again").assertIsNotEnabled()
        compose.runOnIdle { capturing.value = false; error.value = "Team logos are unavailable." }
        compose.onNodeWithText("Could not capture thumbnail: Team logos are unavailable.").assertIsDisplayed()
        compose.onNodeWithText("Use Thumbnail").assertIsNotEnabled()
        compose.onNodeWithText("Capture Again").performClick()
        assertEquals(1, captures)
    }

    @Test fun previewPreparationIsCenteredAndOffersExplicitRecoveryActions() {
        val busy = mutableStateOf(true)
        val error = mutableStateOf<String?>(null)
        var retry = 0
        var stop = 0
        compose.setContent {
            MaterialTheme {
                YouTubePreviewStatusDialog(true, busy.value, false, error.value,
                    {}, { retry++ }, { stop++ }, {})
            }
        }
        compose.onNode(isDialog()).assertExists()
        compose.onNodeWithText("Preparing Preview").assertIsDisplayed()
        compose.onNodeWithText("Retry Preview").assertDoesNotExist()
        compose.onNodeWithText("Go Live and Record").assertDoesNotExist()
        saveScreenshot("youtube-preparing-preview.png")
        compose.runOnIdle { busy.value = false; error.value = "Check stream health and retry." }
        compose.onNodeWithText("Check stream health and retry.").assertIsDisplayed()
        compose.onNodeWithText("Retry Preview").performClick()
        compose.onNodeWithText("Stop Locally").performClick()
        assertEquals(1, retry)
        assertEquals(1, stop)
    }

    @Test fun orangeRecordActionPulsesAndOnlyRequestsConfirmationWhenReady() {
        val ready = mutableStateOf(false)
        val live = mutableStateOf(false)
        var goLive = 0
        var localRecording = 0
        compose.setContent {
            MaterialTheme {
                YouTubeRecordAction(true, ready.value, live.value, false, false,
                    Modifier.width(80.dp), { goLive++ }, { localRecording++ })
            }
        }
        compose.onNodeWithContentDescription("Waiting for YouTube Preview").assertIsNotEnabled()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { ready.value = true }
        compose.mainClock.advanceTimeBy(16)
        compose.onNodeWithContentDescription("Go Live and Record").assertIsEnabled().performClick()
        assertEquals(1, goLive)
        assertEquals(0, localRecording)
        compose.mainClock.advanceTimeBy(16)
        val first = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(10, 10)
        compose.mainClock.advanceTimeBy(500)
        val second = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(10, 10)
        assertNotEquals("Ready indicator must visibly pulse", first, second)
        assertTrue(android.graphics.Color.red(second) > android.graphics.Color.blue(second))
        saveScreenshot("youtube-ready-record-control.png")
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { live.value = true }
        compose.onNodeWithContentDescription("Start recording").performClick()
        assertEquals(1, goLive)
        assertEquals(1, localRecording)
    }

    @Test fun thumbnailCaptureWaitsForBothLogosAndAVisualFrameOfTheSelectedGame() = runBlocking {
        val loaded = java.util.concurrent.atomic.AtomicBoolean(false)
        val captured = java.util.concurrent.atomic.AtomicBoolean(false)
        lateinit var overlay: android.webkit.WebView
        val dataUrl = org.json.JSONObject.quote("data:image/png;base64," +
            android.util.Base64.encodeToString(thumbnail(), android.util.Base64.NO_WRAP))
        compose.setContent {
            AndroidView(factory = { context ->
                android.webkit.WebView(context).also {
                    overlay = it
                    it.settings.javaScriptEnabled = true
                    it.settings.allowFileAccess = true
                    it.webViewClient = object : android.webkit.WebViewClient() {
                        override fun onPageFinished(view: android.webkit.WebView, url: String) {
                            loaded.set(true)
                        }
                    }
                    it.loadUrl("file:///android_asset/hockey.html")
                }
            })
        }
        compose.waitUntil(5_000) { loaded.get() }
        val waiting = launch(Dispatchers.Main) {
            awaitHockeyThumbnail("selected-game") { overlay }
            captured.set(true)
        }
        try {
            compose.runOnUiThread {
                overlay.evaluateJavascript("""
                    window.setHockeyMediaChunk('one',{HOME:$dataUrl});
                    window.finishHockeyMedia('one',1);
                    window.updateHockey({gameId:'selected-game',graphic:'START',broadcasterLogoDataUrl:''});
                """.trimIndent(), null)
            }
            delay(300)
            assertFalse("A missing away logo must block capture", captured.get())
            compose.runOnUiThread {
                overlay.evaluateJavascript("""
                    window.setHockeyMediaChunk('two',{HOME:$dataUrl,AWAY:$dataUrl});
                    window.finishHockeyMedia('two',2);
                    window.updateHockey({gameId:'old-game',graphic:'START',broadcasterLogoDataUrl:''});
                """.trimIndent(), null)
            }
            delay(300)
            assertFalse("Stale game graphics must block capture", captured.get())
            compose.runOnUiThread {
                overlay.evaluateJavascript("""
                    window.updateHockey({gameId:'selected-game',graphic:'START',broadcasterLogoDataUrl:''});
                """.trimIndent(), null)
            }
            compose.waitUntil(5_000) { captured.get() }
            waiting.join()
        } finally {
            waiting.cancelAndJoin()
            compose.runOnUiThread { overlay.destroy() }
        }
    }

    private fun saveScreenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.cacheDir, name).outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        image.recycle()
    }
}
