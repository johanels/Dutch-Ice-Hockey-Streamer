package com.example.dutch_ice_hockey_streamer.hockey

import org.junit.Assert.*
import org.junit.Test

class HockeyGameTest {
    @Test fun overtimeAndShootoutPauseAndPreservePenaltyCarryover() {
        val before = HockeyGame("game").addPenalty("p", HockeySide.HOME, 2, null, 0)
            .start(0).at(30_000)
        val overtime = before.selectPeriod(4, 30_000)
        assertEquals("OT", hockeyPeriodLabel(overtime.period))
        assertEquals(300_000, overtime.remainingMillis)
        assertNull(overtime.runningSinceMillis)
        assertEquals(90_000, overtime.penalties.single().remainingMillis(overtime.elapsedMillis))
        val shootout = overtime.start(40_000).selectPeriod(5, 50_000)
        assertEquals("PS", hockeyPeriodLabel(shootout.period))
        assertEquals(0, shootout.remainingMillis)
        assertNull(shootout.start(60_000).runningSinceMillis)
        assertEquals(80_000, shootout.penalties.single().remainingMillis(shootout.elapsedMillis))
        assertEquals(PERIOD_MILLIS, shootout.selectPeriod(3, 60_000).remainingMillis)
    }

    @Test fun selectingCurrentPeriodDoesNotResetClock() {
        val game = HockeyGame("game").start(0).at(10_000)
        assertEquals(game, game.selectPeriod(1, 10_000))
    }

    @Test fun correctionsRespectOvertimeAndShootoutLimits() {
        val overtime = HockeyGame("game").selectPeriod(4, 0)
        assertThrows(IllegalArgumentException::class.java) { overtime.correctClock(301_000, 0) }
        assertThrows(IllegalArgumentException::class.java) { HockeyGame("game", period = 5, remainingMillis = 1) }
        assertEquals(0, overtime.correctPeriodClock(5, 0, 0).elapsedMillis)
    }

    @Test fun clockStopsAtEndAndPenaltiesCarryAcrossPeriods() {
        var game = HockeyGame("game").correctClock(30_000, 0)
            .addPenalty("p", HockeySide.HOME, 2, null, 0).start(0).at(40_000)
        assertEquals(0, game.remainingMillis)
        assertNull(game.runningSinceMillis)
        assertEquals(90_000, game.penalties.single().remainingMillis(game.elapsedMillis))
        game = game.selectPeriod(2, 40_000).start(60_000).at(80_000)
        assertEquals(PERIOD_MILLIS - 20_000, game.remainingMillis)
        assertEquals(70_000, game.penalties.single().remainingMillis(game.elapsedMillis))
    }

    @Test fun applyingPeriodCorrectionPausesAndAccountsForTimePlayedInNewPeriod() {
        val game = HockeyGame("game").correctClock(30_000, 0)
            .addPenalty("p", HockeySide.HOME, 2, null, 0).start(0).at(30_000)
            .correctPeriodClock(2, PERIOD_MILLIS - 15_000, 30_000)
        assertEquals(2, game.period)
        assertNull(game.runningSinceMillis)
        assertEquals(75_000, game.penalties.single().remainingMillis(game.elapsedMillis))
    }

    @Test fun correctingCurrentPeriodDoesNotPauseRunningClock() {
        val game = HockeyGame("game").start(0).correctPeriodClock(1, PERIOD_MILLIS - 5_000, 1_000)
        assertNotNull(game.runningSinceMillis)
        assertEquals(PERIOD_MILLIS - 6_000, game.at(2_000).remainingMillis)
    }

    @Test fun correctingClockRestoresExpiredButNotRemovedPenalties() {
        var game = HockeyGame("game").addPenalty("expired", HockeySide.AWAY, 2, null, 0)
            .addPenalty("removed", HockeySide.AWAY, 2, null, 0).start(0)
            .removePenalty("removed", 10_000).at(120_000)
        assertFalse(game.penalties.first().isActive(game.elapsedMillis))
        game = game.correctClock(PERIOD_MILLIS - 60_000, 120_000)
        assertEquals(60_000, game.penalties.first().remainingMillis(game.elapsedMillis))
        assertTrue(game.penalties.first().isActive(game.elapsedMillis))
        assertFalse(game.penalties.last().isActive(game.elapsedMillis))
    }

    @Test fun pauseAndScoreAreIndependentOfClock() {
        val game = HockeyGame("game").start(100).pause(1_100)
            .changeScore(HockeySide.HOME, 1).changeScore(HockeySide.AWAY, -1).at(50_000)
        assertEquals(PERIOD_MILLIS - 1_000, game.remainingMillis)
        assertEquals(1, game.homeScore)
        assertEquals(0, game.awayScore)
    }

    @Test fun changingClockForwardExpiresPenaltyAndZeroStopsClock() {
        val game = HockeyGame("game").addPenalty("p", HockeySide.HOME, 2, "player", 0)
            .start(0).correctClock(0, 0)
        assertNull(game.runningSinceMillis)
        assertFalse(game.penalties.single().isActive(game.elapsedMillis))
    }

    @Test fun correctionBeforePenaltyStartDoesNotActivatePenalty() {
        val game = HockeyGame("game").start(0).at(60_000)
            .addPenalty("p", HockeySide.HOME, 2, null, 60_000)
            .correctClock(PERIOD_MILLIS, 60_000)
        assertFalse(game.penalties.single().isActive(game.elapsedMillis))
    }

    @Test fun scheduleSortsUpcomingThenPastThenUndetermined() {
        fun game(id: String, start: Long?, tbd: Boolean = false) =
            HockeyScheduleGame(id, "d", "h", "a", "Home", "Away", null, null, null,
                start, tbd, false)
        val games = listOf(game("old", 10), game("tbd", null, true), game("later", 300),
            game("recent", 90), game("next", 150))
        assertEquals(listOf("next", "later", "recent", "old", "tbd"),
            games.upcomingFirst(100).map { it.id })
    }
}
