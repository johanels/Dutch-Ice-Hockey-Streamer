package com.example.dutch_ice_hockey_streamer.submenus

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.dutch_ice_hockey_streamer.HockeyTestActivity
import com.example.dutch_ice_hockey_streamer.hockey.HockeyCredentials
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryViewModel
import com.example.dutch_ice_hockey_streamer.hockey.HockeyScheduleGame
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HockeySettingsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<HockeyTestActivity>()

    @Test fun brandingDraftSurvivesLaterDivisionLoads() {
        val model = HockeyDiscoveryViewModel(compose.activity.application)
        compose.setContent { MaterialTheme { HockeySettingsScreen(onBack = {}, viewModel = model) } }
        compose.waitUntil(10_000) { model.state.value.brandingLoaded }
        compose.onNodeWithText("Broadcaster name").performScrollTo().performTextReplacement("Unsaved draft")
        compose.runOnIdle { model.unregisterDivision("synthetic-division") }
        compose.waitUntil(10_000) { !model.state.value.loading }
        compose.onNodeWithText("Broadcaster name").performScrollTo().assertTextContains("Unsaved draft")
    }

    @Test fun savedCredentialsAreEditableAndKeyIsVisible() {
        var saved by mutableStateOf<HockeyCredentials?>(null)
        var submitted: Pair<String, String>? = null
        compose.setContent {
            var key by remember { mutableStateOf("") }
            var site by remember { mutableStateOf("") }
            LaunchedEffect(saved) { saved?.let { key = it.apiKey; site = it.referer } }
            MaterialTheme {
                HockeyCredentialFields(key, { key = it }, site, { site = it }, false) { api, ref ->
                    submitted = api to ref
                }
            }
        }
        compose.runOnIdle { saved = HockeyCredentials("test-key", "test-site") }
        compose.onNodeWithText("Reference site").assertTextContains("test-site")
        compose.onNodeWithText("API key").assertTextContains("test-key")
        compose.onNodeWithText("Reference site").performTextReplacement("new-site")
        compose.onNodeWithText("Save credentials").performClick()
        compose.runOnIdle { assertEquals("test-key" to "new-site", submitted) }
    }

    @Test fun browserBackControlsReturnFromGamesToDivisions() {
        var level by mutableStateOf(3)
        var exited = false
        compose.setContent {
            MaterialTheme {
                Column {
                    HockeySettingsTopBar(level > 0, false, { level-- }, { exited = true })
                    HockeyBrowserBackButton(level, false, true) { level-- }
                }
            }
        }
        compose.onNodeWithText("Back to divisions").performClick()
        compose.runOnIdle { assertEquals(2, level) }
        compose.runOnIdle { level = 3 }
        compose.onNodeWithContentDescription("Back in game browser").performClick()
        compose.runOnIdle { assertEquals(2, level) }
        compose.runOnIdle {
            level = 3
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.runOnIdle {
            assertEquals(2, level)
            assertFalse(exited)
        }
    }

    @Test fun gridSwitchesBetweenTwoLandscapeColumnsAndOnePortraitColumn() {
        var orientation by mutableStateOf(Configuration.ORIENTATION_LANDSCAPE)
        compose.setContent {
            HockeySettingsGrid(orientation, Modifier.fillMaxWidth().height(300.dp)) {
                item { Box(Modifier.fillMaxWidth().height(50.dp).testTag("first")) }
                item { Box(Modifier.fillMaxWidth().height(50.dp).testTag("second")) }
            }
        }
        val firstLandscape = compose.onNodeWithTag("first").fetchSemanticsNode().boundsInRoot
        val secondLandscape = compose.onNodeWithTag("second").fetchSemanticsNode().boundsInRoot
        assertEquals(firstLandscape.top, secondLandscape.top, 1f)
        assertTrue(secondLandscape.left > firstLandscape.right)
        compose.runOnIdle { orientation = Configuration.ORIENTATION_PORTRAIT }
        val firstPortrait = compose.onNodeWithTag("first").fetchSemanticsNode().boundsInRoot
        val secondPortrait = compose.onNodeWithTag("second").fetchSemanticsNode().boundsInRoot
        assertEquals(firstPortrait.left, secondPortrait.left, 1f)
        assertTrue(secondPortrait.top > firstPortrait.bottom)
    }

    @Test fun activeGameCanBeViewedOrEndedOnlyAfterConfirmation() {
        var showingDialog by mutableStateOf(false)
        var viewed = false
        var ended = false
        val game = HockeyScheduleGame("game", "division", "h", "a", "Home", "Away",
            null, null, null, null, false, false)
        compose.setContent {
            MaterialTheme {
                ActiveHockeyGameCard(game, false, { viewed = true }) { showingDialog = true }
                if (showingDialog) EndHockeyGameDialog(
                    onConfirm = { ended = true; showingDialog = false },
                    onDismiss = { showingDialog = false }
                )
            }
        }
        compose.onNodeWithText("Home — Away").assertExists()
        compose.onNodeWithText("View game").performClick()
        compose.runOnIdle { assertTrue(viewed) }
        compose.onNodeWithText("End game").performClick()
        compose.onNodeWithText("End active game?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertFalse(ended) }
        compose.onNodeWithText("End game").performClick()
        compose.onNodeWithText("End active game?").assertExists()
        compose.onNode(hasText("End game") and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertTrue(ended) }
    }
}
