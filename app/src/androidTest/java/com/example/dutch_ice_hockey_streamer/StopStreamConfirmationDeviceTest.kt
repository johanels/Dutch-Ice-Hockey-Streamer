package com.example.dutch_ice_hockey_streamer

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import org.junit.Assert.assertTrue
import java.io.File
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StopStreamConfirmationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<OnboardingTestActivity>()

    @Test fun cancelDoesNotStopStreamOrRecording() {
        var confirmed = 0
        var dismissed = 0
        compose.setContent {
            MaterialTheme {
                StopStreamConfirmation({ confirmed++ }, { dismissed++ })
            }
        }
        compose.onNodeWithText("End Stream").assertExists()
        compose.onNodeWithText("Stop").assertExists()
        compose.onAllNodes(hasClickAction()).assertCountEquals(2)
        val node = compose.onNodeWithTag("stop-stream-confirmation").fetchSemanticsNode()
        val panel = node.boundsInWindow
        val screenPosition = node.layoutInfo.coordinates.localToScreen(androidx.compose.ui.geometry.Offset.Zero)
        val density = compose.activity.resources.displayMetrics.density
        assertTrue("Stop dialog must be narrow", panel.width <= 280 * density)
        assertTrue("Stop dialog must remain compact", panel.height <= 140 * density)
        val metrics = compose.activity.windowManager.currentWindowMetrics.bounds
        assertEquals(metrics.width() / 2f, screenPosition.x + panel.width / 2, 3 * density)
        assertEquals(metrics.height() / 2f, screenPosition.y + panel.height / 2, 30 * density)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.cacheDir, "compact-stop-confirmation.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        image.recycle()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(0, confirmed)
            assertEquals(1, dismissed)
        }
    }

    @Test fun confirmationInvokesStopOnlyWhenConfirmed() {
        var confirmed = 0
        var dismissed = 0
        compose.setContent {
            MaterialTheme {
                StopStreamConfirmation({ confirmed++ }, { dismissed++ })
            }
        }
        compose.onNodeWithText("Stop").performClick()
        compose.runOnIdle {
            assertEquals(1, confirmed)
            assertEquals(0, dismissed)
        }
    }

    @Test fun recordingConfirmationCanBeCancelled() {
        var confirmed = 0
        var dismissed = 0
        compose.setContent {
            MaterialTheme {
                StopRecordingConfirmation({ confirmed++ }, { dismissed++ })
            }
        }
        compose.onNodeWithText("Stop Recording").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(0, confirmed)
            assertEquals(1, dismissed)
        }
    }

    @Test fun recordingConfirmationInvokesStopOnlyWhenConfirmed() {
        var confirmed = 0
        var dismissed = 0
        compose.setContent {
            MaterialTheme {
                StopRecordingConfirmation({ confirmed++ }, { dismissed++ })
            }
        }
        compose.onNodeWithText("Stop").performClick()
        compose.runOnIdle {
            assertEquals(1, confirmed)
            assertEquals(0, dismissed)
        }
    }
}
