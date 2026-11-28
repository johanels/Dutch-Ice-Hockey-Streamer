package com.example.dutch_ice_hockey_streamer.hockey

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
        HockeyOperatorDialog.OVERLAY -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Select hockey graphic") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HockeyGraphic.entries.forEach { graphic ->
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { viewModel.selectGraphic(graphic); onDismiss() }
                        ) {
                            Text(if (state.graphic == graphic) "✓  ${graphic.title}" else graphic.title)
                        }
                    }
                    TextButton(onClick = { viewModel.selectGraphic(null); onDismiss() }) { Text("Hide internal graphic") }
                }
            },
            confirmButton = {}
        )
        HockeyOperatorDialog.SCORE -> AlertDialog(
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
        HockeyOperatorDialog.PENALTIES -> PenaltyDialog(state, viewModel::addPenalty, viewModel::removePenalty, onDismiss)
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
    AlertDialog(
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
    onDismiss: () -> Unit
) {
    val game = state.activeGame ?: return
    var side by remember { mutableStateOf(HockeySide.HOME) }
    var minutes by remember { mutableIntStateOf(2) }
    var playerId by remember { mutableStateOf<String?>(null) }
    var playersExpanded by remember { mutableStateOf(false) }
    val homeRoster = penaltyRoster(state.prepared?.homeTeam)
    val awayRoster = penaltyRoster(state.prepared?.awayTeam)
    val roster = if (side == HockeySide.HOME) homeRoster else awayRoster
    val selectedPlayer = roster.firstOrNull { it.first == playerId }?.second ?: "No player selected"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Penalties") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Add penalty")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HockeySide.entries.forEach { value ->
                        FilterChip(side == value, {
                            if (side != value) {
                                side = value
                                playerId = null
                            }
                        }, label = { Text(value.name) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(2, 4, 5).forEach { value ->
                        FilterChip(minutes == value, { minutes = value }, label = { Text("$value min") })
                    }
                }
                Box {
                    OutlinedButton(onClick = { playersExpanded = true }) { Text(selectedPlayer) }
                    DropdownMenu(expanded = playersExpanded, onDismissRequest = { playersExpanded = false }) {
                        DropdownMenuItem(text = { Text("No player") }, onClick = {
                            playerId = null
                            playersExpanded = false
                        })
                        roster.forEach { (id, name) ->
                            DropdownMenuItem(text = { Text(name) }, onClick = {
                                playerId = id
                                playersExpanded = false
                            })
                        }
                    }
                }
                Button(onClick = { onAdd(side, minutes, playerId) }) { Text("Add penalty") }
                game.penalties.filter { it.isActive(game.elapsedMillis) }.forEach { penalty ->
                    val remaining = penalty.remainingMillis(game.elapsedMillis)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        val penaltyRoster = if (penalty.side == HockeySide.HOME) homeRoster else awayRoster
                        val player = penaltyPlayerLabel(penalty.playerId, penaltyRoster)
                        val detail = "${penalty.side} · ${formatGameClock(remaining)} · ${penalty.durationMillis / 60_000} min"
                        Column(Modifier.weight(1f)) {
                            Text(detail)
                            Text(player)
                        }
                        TextButton(
                            onClick = { onRemove(penalty.id) },
                            modifier = Modifier.semantics { contentDescription = "Remove penalty: $detail · $player" }
                        ) { Text("Remove") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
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

internal fun penaltyPlayerLabel(playerId: String?, roster: List<Pair<String, String>>): String =
    when {
        playerId == null -> "No player selected"
        else -> roster.firstOrNull { it.first == playerId }?.second ?: "Unknown player ($playerId)"
    }
