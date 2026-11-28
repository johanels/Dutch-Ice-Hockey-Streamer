package com.example.dutch_ice_hockey_streamer.hockey

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.dutch_ice_hockey_streamer.HockeyTestActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HockeyOperatorDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<HockeyTestActivity>()

    @Test fun clockEditsSurviveTicksAndInvalidTimeCannotBeApplied() {
        var state by mutableStateOf(HockeyDiscoveryState(activeGame =
            HockeyGame("game", remainingMillis = 600_000, runningSinceMillis = 0)))
        var applied: Triple<Int, Int, Int>? = null
        var dismissed = false
        compose.setContent {
            MaterialTheme {
                ClockDialog(state, { period, minutes, seconds ->
                    applied = Triple(period, minutes, seconds)
                }, { dismissed = true })
            }
        }
        compose.onNodeWithText("Minutes").performTextReplacement("9")
        compose.onNodeWithText("Seconds").performTextReplacement("32")
        compose.runOnIdle { state = state.copy(activeGame = state.activeGame!!.at(1_000)) }
        compose.onNodeWithText("Minutes").assertTextContains("9")
        compose.onNodeWithText("Seconds").assertTextContains("32")
        compose.onNodeWithText("Period 2").performClick()
        compose.onNodeWithText("Seconds").performTextReplacement("32")
        compose.onNodeWithText("Apply").assertIsNotEnabled()
        compose.onNodeWithText("Enter a time from 00:00 to 20:00.").assertExists()
        compose.onNodeWithText("Minutes").performTextReplacement("9")
        compose.onNodeWithText("Apply").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(Triple(2, 9, 32), applied)
            assertTrue(dismissed)
        }
    }

    @Test fun clockDialogKeepsSeparatePeriodDraftsWhenSwitching() {
        val state = HockeyDiscoveryState(activeGame = HockeyGame("game", remainingMillis = 612_000))
        var applied: Triple<Int, Int, Int>? = null
        compose.setContent {
            MaterialTheme {
                ClockDialog(state, { period, minutes, seconds ->
                    applied = Triple(period, minutes, seconds)
                }, {})
            }
        }
        compose.onNodeWithText("Minutes").performTextReplacement("9")
        compose.onNodeWithText("Period 2").performClick()
        compose.onNodeWithText("Minutes").assertTextContains("20")
        compose.onNodeWithText("Seconds").assertTextContains("00")
        compose.onNodeWithText("Minutes").performTextReplacement("17")
        compose.onNodeWithText("Seconds").performTextReplacement("30")
        compose.onNodeWithText("Period 3").performClick()
        compose.onNodeWithText("Minutes").assertTextContains("20")
        compose.onNodeWithText("Period 1").performClick()
        compose.onNodeWithText("Minutes").assertTextContains("9")
        compose.onNodeWithText("Seconds").assertTextContains("12")
        compose.onNodeWithText("Period 2").performClick()
        compose.onNodeWithText("Minutes").assertTextContains("17")
        compose.onNodeWithText("Seconds").assertTextContains("30")
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle { assertEquals(Triple(2, 17, 30), applied) }
    }

    @Test fun periodSelectionStartsAtTwentyMinutesAndPreservesPenaltyCarryover() {
        val before = HockeyGame("game").correctClock(30_000, 0)
            .addPenalty("p", HockeySide.HOME, 2, null, 0).start(0).at(30_000)
        var after: HockeyGame? = null
        compose.setContent {
            MaterialTheme {
                ClockDialog(HockeyDiscoveryState(activeGame = before), { period, minutes, seconds ->
                    after = before.correctPeriodClock(period, (minutes * 60L + seconds) * 1_000, 30_000)
                }, {})
            }
        }
        compose.onNodeWithText("Minutes").assertTextContains("0")
        compose.onNodeWithText("Seconds").assertTextContains("00")
        compose.onNodeWithText("Period 2").performClick()
        compose.onNodeWithText("Minutes").assertTextContains("20")
        compose.onNodeWithText("Seconds").assertTextContains("00")
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle {
            val game = requireNotNull(after)
            assertEquals(2, game.period)
            assertEquals(PERIOD_MILLIS, game.remainingMillis)
            assertNull(game.runningSinceMillis)
            assertEquals(90_000, game.penalties.single().remainingMillis(game.elapsedMillis))
        }
    }

    @Test fun changingPenaltySideClearsSelectedPlayer() {
        fun team(id: String, first: String) = JSONObject().put("data",
            JSONObject().put("teamRoster", JSONArray().put(JSONObject()
                .put("id", id).put("playerFirstname", first).put("playerLastname", "Player")
                .put("playerJerseyNr", 4))))
        val prepared = HockeyPreparedGame(
            HockeyScheduleGame("game", "division", "h", "a", "Home", "Away",
                null, null, null, null, false, false),
            JSONObject(), team("home-id", "Home"), team("away-id", "Away"))
        var added: Triple<HockeySide, Int, String?>? = null
        compose.setContent {
            MaterialTheme {
                PenaltyDialog(HockeyDiscoveryState(prepared = prepared, activeGame = HockeyGame("game")),
                    { side, minutes, player -> added = Triple(side, minutes, player) }, {}, {})
            }
        }
        compose.onNodeWithText("No player selected").performClick()
        compose.onNodeWithText("Home Player · #4").performClick()
        compose.onNodeWithText("AWAY").performClick()
        compose.onNodeWithText("No player selected").assertExists()
        compose.onNodeWithText("4 min").performClick()
        compose.onNode(hasText("Add penalty") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(Triple(HockeySide.AWAY, 4, null), added) }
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
                PenaltyDialog(HockeyDiscoveryState(activeGame = HockeyGame("game", penalties = penalties)),
                    { _, _, _ -> }, { removed = it }, {})
            }
        }
        compose.onAllNodes(hasText("Remove") and hasClickAction())[9].performScrollTo().performClick()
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
                PenaltyDialog(HockeyDiscoveryState(prepared = prepared,
                    activeGame = HockeyGame("game", penalties = penalties)),
                    { _, _, _ -> }, { removed = it }, {})
            }
        }
        compose.onNodeWithText("HomeOne · #7").performScrollTo().assertExists()
        compose.onNodeWithText("HomeTwo · #8").performScrollTo().assertExists()
        compose.onNodeWithText("AwayOne · #7").performScrollTo().assertExists()
        compose.onNodeWithText("HOME · 04:00 · 4 min").performScrollTo().assertExists()
        compose.onNode(hasContentDescription("Remove penalty: HOME · 04:00 · 4 min · HomeTwo · #8") and
            hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle { assertEquals("second", removed) }
    }
}
