package com.example.dutch_ice_hockey_streamer.youtube

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.OnboardingTestActivity
import com.example.dutch_ice_hockey_streamer.hockey.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StreamGameDialogDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<OnboardingTestActivity>()

    private val division = HockeyChoice("division", "Sample division")
    private val game = HockeyScheduleGame("game", "division", "home", "away", "Home", "Away",
        null, null, "Sample rink", null, false, false)
    private val state = HockeyDiscoveryState(credentialsReady = true, division = division,
        preference = HockeyPreference(HockeyChoice("league", "League"), HockeyChoice("season", "Season"), division),
        level = 3, games = listOf(game))

    @Test fun selectingCardChoosesGameWithoutConfirmation() {
        var selected: HockeyScheduleGame? = null
        compose.setContent {
            MaterialTheme {
                StreamGameDialog(state, false, { selected = it }, {}, {}, {})
            }
        }
        compose.onNodeWithText("Sample division").assertExists()
        compose.onNodeWithText("Sample rink", substring = true).assertExists()
        compose.onNodeWithText("Confirm game").assertDoesNotExist()
        val card = compose.onNode(hasText("Home vs", substring = true) and hasClickAction())
        val image = card.captureToImage().asAndroidBitmap()
        val file = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "stream-game-card.png")
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        card.performClick()
        compose.runOnIdle { assertEquals(game, selected) }
    }

    @Test fun activeDifferentGameCannotBeReplaced() {
        compose.setContent {
            MaterialTheme {
                StreamGameDialog(state.copy(activeGame = HockeyGame("other")), false, {}, {}, {}, {})
            }
        }
        compose.onNode(hasText("Home vs", substring = true) and hasClickAction()).assertIsNotEnabled()
        compose.onNodeWithText("HockeyData settings").assertExists()
    }

    @Test fun missingPreferenceOffersSettings() {
        var settings = 0
        compose.setContent {
            MaterialTheme {
                StreamGameDialog(HockeyDiscoveryState(), false, {}, {}, { settings++ }, {})
            }
        }
        compose.onNodeWithText("HockeyData settings").performClick()
        compose.runOnIdle { assertEquals(1, settings) }
    }

    @Test fun cardsAreTwoWideAndHeaderActionsWork() {
        val second = game.copy(id = "second", homeName = "Other Home", awayName = "Other Away")
        var closed = 0
        var settings = 0
        compose.setContent {
            MaterialTheme {
                StreamGameDialog(state.copy(games = listOf(game, second)), false, {}, {},
                    { settings++ }, { closed++ })
            }
        }
        compose.onNodeWithText("Choose the game to stream").assertDoesNotExist()
        compose.onNodeWithText("End the active game in HockeyData settings to select another.").assertDoesNotExist()
        val firstBounds = compose.onNode(hasText("Home vs\nAway") and hasClickAction())
            .fetchSemanticsNode().boundsInRoot
        val secondBounds = compose.onNode(hasText("Other Home vs", substring = true) and hasClickAction())
            .fetchSemanticsNode().boundsInRoot
        assertTrue(secondBounds.left >= firstBounds.right)
        assertEquals(firstBounds.top, secondBounds.top, 1f)
        val image = compose.onNode(hasAnyDescendant(hasText("Sample division")) and
            hasAnyDescendant(hasText("Other Home vs\nOther Away"))).captureToImage().asAndroidBitmap()
        val file = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "stream-game-grid.png")
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        compose.onNodeWithText("HockeyData settings").performClick()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.runOnIdle {
            assertEquals(1, settings)
            assertEquals(1, closed)
        }
    }

    @Test fun resumeModalUsesGameCardAndAlignedActions() {
        var settings = 0
        var forgot = 0
        var resumed = 0
        var closed = 0
        compose.setContent {
            MaterialTheme {
                ResumeBroadcastDialog(
                    game = game,
                    busy = false,
                    authorized = true,
                    error = null,
                    onSettings = { settings++ },
                    onForget = { forgot++ },
                    onResume = { resumed++ },
                    onCancel = { closed++ })
            }
        }
        compose.onNodeWithText("Home vs\nAway").assertExists()
        compose.onNodeWithText("Sample rink", substring = true).assertExists()
        val image = compose.onNode(hasAnyDescendant(hasText("YouTube Settings")) and
            hasAnyDescendant(hasText("Resume broadcast"))).captureToImage().asAndroidBitmap()
        val file = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "resume-broadcast-modal.png")
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        compose.onNodeWithText("YouTube Settings").performClick()
        compose.onNodeWithText("Forget broadcast").performClick()
        compose.onNodeWithText("Resume broadcast").performClick()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.runOnIdle {
            assertEquals(1, settings)
            assertEquals(1, forgot)
            assertEquals(1, resumed)
            assertEquals(1, closed)
        }
    }
}
