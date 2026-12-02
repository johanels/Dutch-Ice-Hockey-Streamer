package com.example.dutch_ice_hockey_streamer

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class PreviewPermissionGateDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<OnboardingTestActivity>()

    @Test fun delayedGrantStartsCaptureAndRevocationRemovesIt() {
        var permissions by mutableStateOf(CapturePermissions())
        var active = false
        compose.setContent {
            MaterialTheme {
                PreviewPermissionGate(permissions, {}, {}) {
                    DisposableEffect(Unit) {
                        active = true
                        onDispose { active = false }
                    }
                    Text("Capture initialized")
                }
            }
        }
        compose.onNodeWithText("Capture initialized").assertDoesNotExist()
        compose.runOnIdle { assertFalse(active); permissions = CapturePermissions(camera = true) }
        compose.onNodeWithText("Microphone access is not granted. Allow it for preview audio and broadcasting.").assertExists()
        compose.runOnIdle { assertFalse(active); permissions = CapturePermissions(true, true) }
        compose.onNodeWithText("Capture initialized").assertExists()
        compose.runOnIdle { assertTrue(active); permissions = CapturePermissions(false, true) }
        compose.onNodeWithText("Capture initialized").assertDoesNotExist()
        compose.runOnIdle { assertFalse(active); permissions = CapturePermissions(true, true) }
        compose.onNodeWithText("Capture initialized").assertExists()
        compose.runOnIdle { assertTrue(active) }
    }

    @Test fun denialShowsRetryAndSettingsWithoutStartingCapture() {
        var requests = 0
        var settings = 0
        compose.setContent {
            MaterialTheme {
                PreviewPermissionGate(CapturePermissions(), { requests++ }, { settings++ }) {
                    Text("Capture initialized")
                }
            }
        }
        compose.onNodeWithText("Camera preview needs permission").assertExists()
        compose.onNodeWithText("Allow camera and microphone").performClick()
        compose.onNodeWithText("Open App settings").performClick()
        compose.onNodeWithText("Capture initialized").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, requests); assertEquals(1, settings) }
        val output = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "preview-permission-gate.png")
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
