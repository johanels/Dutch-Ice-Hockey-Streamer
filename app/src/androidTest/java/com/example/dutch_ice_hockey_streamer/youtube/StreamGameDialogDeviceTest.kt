package com.example.dutch_ice_hockey_streamer.youtube

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.dutch_ice_hockey_streamer.OnboardingTestActivity
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryState
import com.example.dutch_ice_hockey_streamer.hockey.HockeyGame
import com.example.dutch_ice_hockey_streamer.hockey.HockeyPreparedGame
import com.example.dutch_ice_hockey_streamer.hockey.HockeyScheduleGame
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StreamGameDialogDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<OnboardingTestActivity>()

    @Test fun noActiveGameRequiresSelection() {
        var choices = 0
        var continued = 0
        compose.setContent {
            MaterialTheme {
                StreamGameDialog(HockeyDiscoveryState(), { choices++ }, { continued++ }, {})
            }
        }
        compose.onNodeWithText("Confirm game").assertIsNotEnabled()
        compose.onNodeWithText("Choose game").performClick()
        compose.runOnIdle {
            assertEquals(1, choices)
            assertEquals(0, continued)
        }
    }

    @Test fun matchingActiveGameCanBeConfirmed() {
        val game = HockeyScheduleGame("game", "division", "home", "away", "Home", "Away",
            null, null, null, null, false, false)
        val prepared = HockeyPreparedGame(game, JSONObject(), JSONObject(), JSONObject())
        val state = HockeyDiscoveryState(prepared = prepared, activeGame = HockeyGame("game"))
        var continued = 0
        compose.setContent {
            MaterialTheme {
                StreamGameDialog(state, {}, { continued++ }, {})
            }
        }
        compose.onNodeWithText("Selected game: Home vs Away", substring = true).assertExists()
        compose.onNodeWithText("Confirm game").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, continued) }
    }

    @Test fun mismatchedActiveGameCannotBeConfirmed() {
        val game = HockeyScheduleGame("game", "division", "home", "away", "Home", "Away",
            null, null, null, null, false, false)
        val prepared = HockeyPreparedGame(game, JSONObject(), JSONObject(), JSONObject())
        compose.setContent {
            MaterialTheme {
                StreamGameDialog(
                    HockeyDiscoveryState(prepared = prepared, activeGame = HockeyGame("other")),
                    {}, {}, {}
                )
            }
        }
        compose.onNodeWithText("Confirm game").assertIsNotEnabled()
    }
}
