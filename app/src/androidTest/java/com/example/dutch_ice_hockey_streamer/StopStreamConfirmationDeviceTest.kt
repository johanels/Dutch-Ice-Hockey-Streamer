package com.example.dutch_ice_hockey_streamer

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
                StopStreamConfirmation(true, { confirmed++ }, { dismissed++ })
            }
        }
        compose.onNodeWithText("This will stop the stream and local recording.", substring = true).assertExists()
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
                StopStreamConfirmation(false, { confirmed++ }, { dismissed++ })
            }
        }
        compose.onNodeWithText("Check your streaming platform", substring = true).assertExists()
        compose.onNodeWithText("Stop stream").performClick()
        compose.runOnIdle {
            assertEquals(1, confirmed)
            assertEquals(0, dismissed)
        }
    }
}
