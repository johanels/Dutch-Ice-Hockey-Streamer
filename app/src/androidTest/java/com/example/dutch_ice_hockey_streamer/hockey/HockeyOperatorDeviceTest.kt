package com.example.dutch_ice_hockey_streamer.hockey

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.dutch_ice_hockey_streamer.HockeyTestActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class HockeyOperatorDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<HockeyTestActivity>()

    @Test fun portraitControlsFitWithoutScrolling() = verifyLayout(false)

    @Test fun landscapeControlsFitWithoutScrolling() = verifyLayout(true)

    private fun verifyLayout(landscape: Boolean) {
        compose.activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        compose.waitUntil(10_000) {
            compose.activity.resources.configuration.orientation ==
                if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        }
        compose.setContent {
            HockeyGameDialog(HockeyDiscoveryState(activeGame = HockeyGame("layout",
                penalties = listOf(HockeyPenalty("p", HockeySide.HOME, 120_000, 0, jerseyNumber = "27")))),
                {}, {}, { _, _ -> }, { _, _, _ -> }, {}, {})
        }
        listOf("+60", "+10", "+1", "-1", "-10", "-60", "P1", "P2", "P3", "OT", "PS",
            "Clear", "Delete", "Add", "Done", "HOME · #27 · 02:00").forEach {
            compose.onNodeWithText(it).assertIsDisplayed()
        }
        val density = compose.activity.resources.displayMetrics.density
        listOf("+60", "-60", "P1", "PS", "Clear", "Delete", "Add").forEach { label ->
            val bounds = compose.onNode(hasText(label) and hasClickAction()).fetchSemanticsNode().boundsInRoot
            assertTrue("$label must be fully visible, not clipped: $bounds", bounds.height >= 48 * density - 1)
        }
        listOf("Increase HOME score", "Decrease HOME score", "Increase AWAY score",
            "Decrease AWAY score").forEach {
            compose.onNodeWithContentDescription(it).assertIsDisplayed()
            val bounds = compose.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot
            assertTrue("$it must be fully visible, not clipped: $bounds", bounds.height >= 48 * density - 1)
        }
        val image = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        File(compose.activity.cacheDir, "game-controls-${if (landscape) "landscape" else "portrait"}.png")
            .outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun liveControlsApplyImmediatelyAndStayInOneModal() {
        var state by mutableStateOf(HockeyDiscoveryState(activeGame =
            HockeyGame("game", remainingMillis = 600_000)))
        var dismissed = false
        compose.setContent {
            MaterialTheme {
                HockeyGameDialog(state,
                    { delta -> state = state.copy(activeGame = state.activeGame!!.let {
                        it.correctClock((it.remainingMillis + delta * 1_000L)
                            .coerceIn(0, periodDurationMillis(it.period)), 0)
                    }) },
                    { period -> state = state.copy(activeGame = state.activeGame!!.selectPeriod(period, 0)) },
                    { side, delta -> state = state.copy(activeGame = state.activeGame!!.changeScore(side, delta)) },
                    { _, _, _ -> }, {}, { dismissed = true })
            }
        }
        listOf("+60", "+10", "+1", "-1", "-10", "-60", "P1", "P2", "P3", "OT", "PS",
            "Clear", "Delete", "Add").forEach {
            compose.onNodeWithText(it).assertIsDisplayed()
        }
        compose.onNodeWithText("+60").performClick()
        compose.onNodeWithText("-10").performClick()
        compose.onNodeWithContentDescription("Increase HOME score").performClick()
        compose.onNodeWithContentDescription("Increase AWAY score").performClick()
        compose.runOnIdle {
            assertEquals(650_000, state.activeGame!!.remainingMillis)
            assertEquals(1, state.activeGame!!.homeScore)
            assertEquals(1, state.activeGame!!.awayScore)
            assertFalse(dismissed)
        }
        compose.onNodeWithText("OT").performClick()
        compose.runOnIdle {
            assertEquals(300_000, state.activeGame!!.remainingMillis)
            assertNull(state.activeGame!!.runningSinceMillis)
        }
        compose.onNodeWithText("PS").performClick()
        compose.onNodeWithText("+60").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, state.activeGame!!.remainingMillis) }
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test fun penaltyUsesNumericJerseyInputAndDurationButtons() {
        var added: Triple<HockeySide, Int, String?>? = null
        compose.setContent {
            MaterialTheme {
                HockeyGameDialog(HockeyDiscoveryState(activeGame = HockeyGame("game")), {}, {},
                    { _, _ -> }, { side, minutes, player -> added = Triple(side, minutes, player) }, {}, {})
            }
        }
        compose.onNodeWithText("2").performClick()
        compose.onNodeWithText("7").performClick()
        compose.onNode(hasText("AWAY") and hasClickAction()).performClick()
        compose.onNodeWithText("4 min").performClick()
        compose.onNodeWithContentDescription("Add penalty").performClick()
        compose.runOnIdle { assertEquals(Triple(HockeySide.AWAY, 4, "27"), added) }
        compose.onNodeWithContentDescription("Add penalty").assertIsNotEnabled()
    }

    @Test fun jerseyKeypadLimitsDigitsAndPreservesDraftDuringGameUpdates() {
        var state by mutableStateOf(HockeyDiscoveryState(activeGame = HockeyGame("game")))
        compose.setContent {
            HockeyGameDialog(state, {}, {}, { _, _ -> }, { _, _, _ -> }, {}, {})
        }
        listOf("1", "2", "3", "4").forEach {
            compose.onNodeWithContentDescription("Jersey $it").performClick()
        }
        compose.onNodeWithContentDescription("Jersey number: 123").assertExists()
        compose.runOnIdle { state = state.copy(activeGame = state.activeGame!!.changeScore(HockeySide.HOME, 1)) }
        compose.onNodeWithContentDescription("Jersey number: 123").assertExists()
        compose.onNodeWithContentDescription("Jersey Delete").performClick()
        compose.onNodeWithContentDescription("Jersey number: 12").assertExists()
        compose.onNodeWithContentDescription("Jersey Clear").performClick()
        compose.onNodeWithContentDescription("Add penalty").assertIsNotEnabled()
    }

    @Test fun eventWarningIsVisibleInspectableAndClearsAfterRecovery() {
        var warning by mutableStateOf<String?>(EVENT_REFRESH_WARNING)
        compose.setContent {
            MaterialTheme { HockeyEventWarning(warning) }
        }
        compose.onNodeWithText("EVENTS STALE").performClick()
        compose.onNodeWithText(EVENT_REFRESH_WARNING).assertExists()
        compose.onNodeWithText("OK").performClick()
        compose.runOnIdle { warning = null }
        compose.onNodeWithText("EVENTS STALE").assertDoesNotExist()
        compose.runOnIdle { warning = EVENT_CREDENTIALS_WARNING }
        compose.onNodeWithText("EVENTS STALE").performClick()
        compose.onNodeWithText(EVENT_CREDENTIALS_WARNING).assertExists()
    }

    @Test fun sessionRecoveryWarningExplainsThatSavedGameWasNotRestored() {
        compose.setContent {
            MaterialTheme { HockeyRecoveryWarning(SESSION_RECOVERY_WARNING) }
        }
        compose.onNodeWithText("GAME NOT RESTORED").performClick()
        compose.onNodeWithText(SESSION_RECOVERY_WARNING).assertExists()
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("GAME NOT RESTORED").assertExists()
    }

    @Test fun saveWarningRemainsVisibleUntilSaveSucceedsAndOffersRetry() {
        var warning by mutableStateOf<String?>(SESSION_SAVE_WARNING)
        var retries = 0
        compose.setContent {
            MaterialTheme { HockeySaveWarning(warning) { retries++ } }
        }
        compose.onNodeWithText("NOT SAVED").performClick()
        compose.onNodeWithText(SESSION_SAVE_WARNING).assertExists()
        compose.onNodeWithText("Retry save").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
        compose.onNodeWithText("NOT SAVED").assertExists()
        compose.runOnIdle { warning = null }
        compose.onNodeWithText("NOT SAVED").assertDoesNotExist()
    }

    @Test fun penaltyListCanScrollToAndRemoveLastPenalty() {
        val penalties = (1..10).map {
            HockeyPenalty("p$it", HockeySide.HOME, 120_000L, 0)
        }
        var removed: String? = null
        compose.setContent {
            MaterialTheme {
                HockeyGameDialog(HockeyDiscoveryState(activeGame = HockeyGame("game", penalties = penalties)),
                    {}, {}, { _, _ -> }, { _, _, _ -> }, { removed = it }, {})
            }
        }
        compose.onAllNodesWithText("HOME · #— · 02:00")[9].performScrollTo().performClick()
        compose.runOnIdle { assertEquals("p10", removed) }
    }

    @Test fun activePenaltiesIdentifyPlayersAndRemoveTheSelectedPenalty() {
        fun team(vararg players: Pair<String, String>): JSONObject {
            val roster = JSONArray()
            players.forEachIndexed { index, (id, name) ->
                roster.put(JSONObject().put("id", id).put("playerFirstname", name)
                    .put("playerJerseyNr", index + 7))
            }
            return JSONObject().put("data", JSONObject().put("teamRoster", roster))
        }
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "h", "a", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject(), team("1" to "HomeOne", "2" to "HomeTwo"), team("1" to "AwayOne"))
        val penalties = listOf(
            HockeyPenalty("first", HockeySide.HOME, 120_000L, 0, "1"),
            HockeyPenalty("second", HockeySide.HOME, 240_000L, 0, "2"),
            HockeyPenalty("third", HockeySide.AWAY, 120_000L, 0, "1")
        )
        var removed: String? = null
        compose.setContent {
            MaterialTheme {
                HockeyGameDialog(HockeyDiscoveryState(prepared = prepared,
                    activeGame = HockeyGame("game", penalties = penalties)),
                    {}, {}, { _, _ -> }, { _, _, _ -> }, { removed = it }, {})
            }
        }
        compose.onNodeWithText("HOME · #7 · 02:00").performScrollTo().assertExists()
        compose.onNodeWithText("HOME · #8 · 04:00").performScrollTo().assertExists()
        compose.onNodeWithText("AWAY · #7 · 02:00").performScrollTo().assertExists()
        compose.onNode(hasContentDescription("Clear penalty: HOME · #8 · 04:00") and
            hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle { assertEquals("second", removed) }
    }
}
