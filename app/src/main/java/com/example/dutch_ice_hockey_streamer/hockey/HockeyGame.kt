package com.example.dutch_ice_hockey_streamer.hockey

const val PERIOD_MILLIS = 20 * 60 * 1_000L

fun hockeyPeriodLabel(period: Int): String = when (period) {
    4 -> "OT"
    5 -> "PS"
    else -> "P$period"
}

fun periodDurationMillis(period: Int): Long = when (period) {
    in 1..3 -> PERIOD_MILLIS
    4 -> 5 * 60 * 1_000L
    5 -> 0L
    else -> error("Invalid hockey period: $period")
}

enum class HockeySide { HOME, AWAY }

data class HockeyPenalty(
    val id: String,
    val side: HockeySide,
    val durationMillis: Long,
    val startedAtMillis: Long,
    val playerId: String? = null,
    val removed: Boolean = false,
    val jerseyNumber: String? = null
) {
    init {
        require(id.isNotBlank())
        require(durationMillis in listOf(120_000L, 240_000L, 300_000L))
        require(startedAtMillis >= 0)
        require(jerseyNumber == null || (jerseyNumber.length in 1..3 && jerseyNumber.all(Char::isDigit)))
    }

    fun remainingMillis(elapsedMillis: Long): Long =
        (durationMillis - (elapsedMillis - startedAtMillis))
            .coerceIn(0L, durationMillis)

    fun isActive(elapsedMillis: Long): Boolean =
        !removed && elapsedMillis >= startedAtMillis && remainingMillis(elapsedMillis) > 0
}

/**
 * Timestamps passed to this model must use the same monotonic clock. The stored
 * state must be paused on restoration: monotonic timestamps do not survive reboot.
 */
data class HockeyGame(
    val gameId: String,
    val period: Int = 1,
    val remainingMillis: Long = PERIOD_MILLIS,
    val elapsedMillis: Long = 0,
    val homeScore: Int = 0,
    val awayScore: Int = 0,
    val penalties: List<HockeyPenalty> = emptyList(),
    val runningSinceMillis: Long? = null,
    val sessionId: String? = null
) {
    init {
        require(gameId.isNotBlank())
        require(sessionId == null || sessionId.isNotBlank())
        require(period in 1..5)
        require(remainingMillis in 0..periodDurationMillis(period))
        require(elapsedMillis >= 0)
        require(homeScore >= 0 && awayScore >= 0)
        require(penalties.map { it.id }.distinct().size == penalties.size)
    }

    fun at(nowMillis: Long): HockeyGame {
        val since = runningSinceMillis ?: return this
        val delta = (nowMillis - since).coerceAtLeast(0L).coerceAtMost(remainingMillis)
        val remaining = remainingMillis - delta
        return copy(
            remainingMillis = remaining,
            elapsedMillis = elapsedMillis + delta,
            runningSinceMillis = if (remaining == 0L) null else maxOf(since, nowMillis)
        )
    }

    fun start(nowMillis: Long): HockeyGame =
        if (runningSinceMillis != null || remainingMillis == 0L) this
        else copy(runningSinceMillis = nowMillis)

    fun pause(nowMillis: Long): HockeyGame = at(nowMillis).copy(runningSinceMillis = null)

    fun correctClock(newRemainingMillis: Long, nowMillis: Long): HockeyGame {
        require(newRemainingMillis in 0..periodDurationMillis(period))
        val current = at(nowMillis)
        val delta = current.remainingMillis - newRemainingMillis
        return current.copy(
            remainingMillis = newRemainingMillis,
            elapsedMillis = (current.elapsedMillis + delta).coerceAtLeast(0L),
            runningSinceMillis = current.runningSinceMillis.takeIf { newRemainingMillis > 0 }
        )
    }

    fun selectPeriod(newPeriod: Int, nowMillis: Long): HockeyGame {
        require(newPeriod in 1..5)
        if (period == newPeriod) return this
        return pause(nowMillis).copy(period = newPeriod, remainingMillis = periodDurationMillis(newPeriod))
    }

    fun correctPeriodClock(newPeriod: Int, newRemainingMillis: Long, nowMillis: Long): HockeyGame {
        require(newPeriod in 1..5)
        val selected = if (period == newPeriod) this else selectPeriod(newPeriod, nowMillis)
        return selected.correctClock(newRemainingMillis, nowMillis)
    }

    fun changeScore(side: HockeySide, delta: Int): HockeyGame = when (side) {
        HockeySide.HOME -> copy(homeScore = (homeScore.toLong() + delta).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
        HockeySide.AWAY -> copy(awayScore = (awayScore.toLong() + delta).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
    }

    fun addPenalty(
        id: String,
        side: HockeySide,
        minutes: Int,
        playerId: String?,
        nowMillis: Long,
        jerseyNumber: String? = null
    ): HockeyGame {
        require(id.isNotBlank() && penalties.none { it.id == id })
        require(minutes in listOf(2, 4, 5))
        val current = at(nowMillis)
        return current.copy(penalties = current.penalties + HockeyPenalty(
            id, side, minutes * 60_000L, current.elapsedMillis, playerId, jerseyNumber = jerseyNumber
        ))
    }

    fun removePenalty(id: String, nowMillis: Long): HockeyGame {
        val current = at(nowMillis)
        require(current.penalties.any { it.id == id && !it.removed })
        return current.copy(penalties = current.penalties.map {
            if (it.id == id) it.copy(removed = true) else it
        })
    }
}
