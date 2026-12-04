package com.example.dutch_ice_hockey_streamer.hockey

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import com.example.dutch_ice_hockey_streamer.ui.StudioConfirmationDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.json.JSONObject

enum class HockeyOperatorDialog { OVERLAY, SCORE, CLOCK, PENALTIES }

@Composable
fun HockeyOperatorDialogs(
    dialog: HockeyOperatorDialog?,
    state: HockeyDiscoveryState,
    viewModel: HockeyDiscoveryViewModel,
    onDismiss: () -> Unit
) {
    val game = state.activeGame ?: return
    when (dialog) {
        HockeyOperatorDialog.OVERLAY -> StudioConfirmationDialog(
            onDismissRequest = onDismiss,
            title = { Text("Select hockey graphic") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HockeyGraphic.entries.chunked(2).forEach { graphics ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            graphics.forEach { graphic ->
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = { viewModel.selectGraphic(graphic); onDismiss() }
                                ) {
                                    Text(if (state.graphic == graphic) "✓  ${graphic.title}" else graphic.title)
                                }
                            }
                            if (graphics.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                    TextButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { viewModel.selectGraphic(null); onDismiss() }
                    ) { Text("Hide internal graphic") }
                }
            },
            confirmButton = {}
        )
        HockeyOperatorDialog.SCORE -> StudioConfirmationDialog(
            onDismissRequest = onDismiss,
            title = { Text("Adjust score") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ScoreControls("Home · ${state.prepared?.game?.homeName.orEmpty()}", game.homeScore,
                        { viewModel.adjustScore(HockeySide.HOME, -1) },
                        { viewModel.adjustScore(HockeySide.HOME, 1) })
                    ScoreControls("Away · ${state.prepared?.game?.awayName.orEmpty()}", game.awayScore,
                        { viewModel.adjustScore(HockeySide.AWAY, -1) },
                        { viewModel.adjustScore(HockeySide.AWAY, 1) })
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
        )
        HockeyOperatorDialog.CLOCK -> ClockDialog(state, viewModel::correctClock, onDismiss)
        HockeyOperatorDialog.PENALTIES -> PenaltyDialog(
            state,
            viewModel::addPenalty,
            viewModel::removePenalty,
            onDismiss,
            viewModel::adjustClock
        )
        null -> Unit
    }
}

@Composable
private fun ScoreControls(label: String, score: Int, minus: () -> Unit, plus: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = minus) { Text("−") }
            Text("$score")
            Button(onClick = plus) { Text("+") }
        }
    }
}

@Composable
internal fun ClockDialog(
    state: HockeyDiscoveryState,
    onApply: (Int, Int, Int) -> Unit,
    onDismiss: () -> Unit
) {
    val game = state.activeGame ?: return
    var period by remember(game.gameId) { mutableIntStateOf(game.period) }
    val displayedSeconds = ((game.remainingMillis + 999) / 1_000).toInt()
    val drafts = remember(game.gameId) {
        mutableStateMapOf(game.period to (
            (displayedSeconds / 60).toString() to (displayedSeconds % 60).toString().padStart(2, '0')
        ))
    }
    val (minutes, seconds) = drafts[period] ?: ("20" to "00")
    val minuteValue = minutes.toIntOrNull()
    val secondValue = seconds.toIntOrNull()
    val valid = minuteValue != null && secondValue != null &&
        minuteValue in 0..20 && secondValue in 0..59 && (minuteValue != 20 || secondValue == 0)
    StudioConfirmationDialog(
        onDismissRequest = onDismiss,
        title = { Text("Correct game clock") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..3).forEach { value ->
                        FilterChip(period == value, { period = value }, label = { Text("Period $value") })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(minutes, { drafts[period] = it.filter(Char::isDigit).take(2) to seconds },
                        label = { Text("Minutes") }, modifier = Modifier.weight(1f), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(seconds, { drafts[period] = minutes to it.filter(Char::isDigit).take(2) },
                        label = { Text("Seconds") }, modifier = Modifier.weight(1f), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                ClockQuickAdjustments(enabled = valid) { deltaSeconds ->
                    val corrected = ((checkNotNull(minuteValue) * 60 + checkNotNull(secondValue)) + deltaSeconds)
                        .coerceIn(0, PERIOD_SECONDS)
                    drafts[period] = (corrected / 60).toString() to
                        (corrected % 60).toString().padStart(2, '0')
                }
                Text("Another period defaults to 20:00; applying it pauses the clock. Corrections adjust penalty time, and the clock stops at 00:00.")
                if (!valid) Text("Enter a time from 00:00 to 20:00.")
            }
        },
        confirmButton = {
            Button(enabled = valid, onClick = {
                onApply(period, checkNotNull(minuteValue), checkNotNull(secondValue))
                onDismiss()
            }) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun PenaltyDialog(
    state: HockeyDiscoveryState,
    onAdd: (HockeySide, Int, String?) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
    onClockAdjustment: (Int) -> Unit = {}
) {
    val game = state.activeGame ?: return
    var side by remember(game.gameId) { mutableStateOf(HockeySide.HOME) }
    var minutes by remember(game.gameId) { mutableIntStateOf(2) }
    var jerseyNumber by remember(game.gameId) { mutableStateOf("") }
    val homeRoster = penaltyRoster(state.prepared?.homeTeam)
    val awayRoster = penaltyRoster(state.prepared?.awayTeam)
    StudioConfirmationDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Penalties")
                Text(formatGameClock(game.remainingMillis))
            }
        },
        text = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val form: @Composable ColumnScope.() -> Unit = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            HockeySide.entries.forEach { value ->
                                FilterChip(side == value, {
                                    if (side != value) side = value
                                }, label = { Text(value.name) })
                            }
                        }
                        OutlinedTextField(
                            value = jerseyNumber,
                            onValueChange = {},
                            label = { Text("Jersey number") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            readOnly = true
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(2, 4, 5).forEach { value ->
                            FilterChip(minutes == value, { minutes = value }, label = { Text("$value min") })
                        }
                    }
                    ClockQuickAdjustments { onClockAdjustment(it) }
                    Button(
                        enabled = jerseyNumber.isNotBlank(),
                        onClick = {
                            onAdd(side, minutes, jerseyNumber)
                            jerseyNumber = ""
                        }
                    ) {
                        Text("Add penalty")
                    }
                    game.penalties
                        .filter { it.isActive(game.elapsedMillis) }
                        .chunked(2)
                        .forEach { penalties ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                penalties.forEach { penalty ->
                                    val remaining = penalty.remainingMillis(game.elapsedMillis)
                                    val penaltyRoster =
                                        if (penalty.side == HockeySide.HOME) homeRoster else awayRoster
                                    val number = penaltyJerseyNumber(penalty.playerId, penaltyRoster)
                                        .ifBlank { "—" }
                                    val detail =
                                        "${penalty.side} · #$number · ${formatGameClock(remaining)}"
                                    OutlinedButton(
                                        onClick = { onRemove(penalty.id) },
                                        modifier = Modifier.weight(1f).semantics {
                                            contentDescription = "Clear penalty: $detail"
                                        }
                                    ) { Text(detail) }
                                }
                                if (penalties.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                }
                val keypad: @Composable ColumnScope.() -> Unit = {
                    listOf(
                        listOf("1", "2", "3"),
                        listOf("4", "5", "6"),
                        listOf("7", "8", "9"),
                        listOf("Clear", "0", "Delete")
                    ).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            row.forEach { key ->
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        jerseyNumber = when (key) {
                                            "Clear" -> ""
                                            "Delete" -> jerseyNumber.dropLast(1)
                                            else -> (jerseyNumber + key).take(3)
                                        }
                                    }
                                ) { Text(key) }
                            }
                        }
                    }
                }
                if (maxWidth >= 560.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1.15f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            content = form
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            content = keypad
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = {
                            form()
                            keypad()
                        }
                    )
                }
            }
        },
        confirmButton = {},
        showActions = false
    )
}

private const val PERIOD_SECONDS = 20 * 60

@Composable
private fun ClockQuickAdjustments(enabled: Boolean = true, onAdjust: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(60, 10, 1, -1, -10, -60).forEach { seconds ->
            OutlinedButton(
                modifier = Modifier.weight(1f),
                enabled = enabled,
                onClick = { onAdjust(seconds) }
            ) {
                Text(if (seconds > 0) "+$seconds" else "$seconds")
            }
        }
    }
}

internal fun penaltyRoster(team: JSONObject?): List<Pair<String, String>> {
    val rows = team?.optJSONObject("data")?.optJSONArray("teamRoster") ?: return emptyList()
    return (0 until rows.length()).mapNotNull { index ->
        val player = rows.optJSONObject(index) ?: return@mapNotNull null
        val id = player.optString("id").takeUnless { it.isBlank() || it == "null" } ?: return@mapNotNull null
        val name = listOf("playerFirstname", "playerMiddlename", "playerLastname")
            .map { player.optString(it, "").takeUnless { value -> value == "null" }.orEmpty() }
            .filter(String::isNotBlank).joinToString(" ")
        val number = player.optString("playerJerseyNr", "").takeUnless { it.isBlank() || it == "null" }
        id to (name.ifBlank { "Player" } + (number?.let { " · #$it" } ?: ""))
    }
}

internal fun penaltyJerseyNumber(
    playerId: String?,
    roster: List<Pair<String, String>>
): String {
    if (playerId == null) return ""
    if (playerId.all(Char::isDigit)) return playerId
    return roster.firstOrNull { it.first == playerId }?.second
        ?.substringAfterLast('#')?.trim().orEmpty()
}

internal fun penaltyPlayerLabel(playerId: String?, roster: List<Pair<String, String>>): String =
    when {
        playerId == null -> "No player selected"
        else -> roster.firstOrNull { it.first == playerId }?.second ?: "Unknown player ($playerId)"
    }
