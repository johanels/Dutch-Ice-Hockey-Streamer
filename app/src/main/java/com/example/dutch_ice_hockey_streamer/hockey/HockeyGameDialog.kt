package com.example.dutch_ice_hockey_streamer.hockey

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val GameControlColors = darkColorScheme(
    primary = Color(0xFFE0E0E0), onPrimary = Color(0xFF181818),
    surface = Color(0xFF202020), onSurface = Color(0xFFF5F5F5),
    surfaceVariant = Color(0xFF303030), onSurfaceVariant = Color(0xFFE0E0E0),
    outline = Color(0xFF808080)
)

@Composable
internal fun HockeyGameDialog(
    state: HockeyDiscoveryState,
    onAdjustClock: (Int) -> Unit,
    onSelectPeriod: (Int) -> Unit,
    onScore: (HockeySide, Int) -> Unit,
    onAddPenalty: (HockeySide, Int, String?) -> Unit,
    onRemovePenalty: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val game = state.activeGame ?: return
    var side by rememberSaveable(game.gameId) { mutableStateOf(HockeySide.HOME) }
    var minutes by rememberSaveable(game.gameId) { mutableIntStateOf(2) }
    var jersey by rememberSaveable(game.gameId) { mutableStateOf("") }
    MaterialTheme(colorScheme = GameControlColors) {
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
            usePlatformDefaultWidth = false, dismissOnClickOutside = false,
            decorFitsSystemWindows = false
        )) {
            BoxWithConstraints(
                Modifier.fillMaxSize().safeDrawingPadding(),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier.width(minOf(maxWidth - 16.dp, 1100.dp))
                        .height(maxHeight - 16.dp),
                    shape = MaterialTheme.shapes.large,
                    color = GameControlColors.surface
                ) {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Game controls", fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f).semantics { heading() })
                            Text("${hockeyPeriodLabel(game.period)}  ${formatGameClock(game.remainingMillis)}  " +
                                if (game.runningSinceMillis == null) "Paused" else "Running",
                                style = MaterialTheme.typography.labelLarge)
                            TextButton(onClick = onDismiss) { Text("Done") }
                        }
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                            val showPanelTitles = maxHeight >= 240.dp
                            val controls: @Composable () -> Unit = {
                                GameClockAndScores(state, onAdjustClock, onSelectPeriod, onScore)
                            }
                            val registration: @Composable ColumnScope.() -> Unit = {
                                if (showPanelTitles) Text("Penalties", fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    HockeySide.entries.forEach { value ->
                                        GameButton(value.name, Modifier.weight(1f), selected = side == value) {
                                            side = value
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    listOf(2, 4, 5).forEach { value ->
                                        GameButton("$value min", Modifier.weight(1f), selected = minutes == value) {
                                            minutes = value
                                        }
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Jersey: #${jersey.ifBlank { "---" }}",
                                        modifier = Modifier.weight(1f).semantics {
                                            contentDescription = "Jersey number: ${jersey.ifBlank { "empty" }}"
                                        }, maxLines = 1, style = MaterialTheme.typography.labelLarge)
                                    GameButton("Add", enabled = jersey.isNotEmpty(),
                                        description = "Add penalty") {
                                        onAddPenalty(side, minutes, jersey)
                                        jersey = ""
                                    }
                                }
                                ActiveGamePenalties(state, onRemovePenalty, Modifier.weight(1f))
                            }
                            val keypad: @Composable () -> Unit = {
                                JerseyKeypad(showPanelTitles) { key ->
                                    jersey = when (key) {
                                        "Clear" -> ""
                                        "Delete" -> jersey.dropLast(1)
                                        else -> (jersey + key).take(3)
                                    }
                                }
                            }
                            if (maxWidth >= 600.dp) {
                                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    GamePanel(Modifier.weight(1.65f)) { controls() }
                                    GamePanel(Modifier.weight(1.05f), content = registration)
                                    GamePanel(Modifier.weight(1f)) { keypad() }
                                }
                            } else {
                                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    GamePanel(Modifier.fillMaxWidth(), fillHeight = false) { controls() }
                                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        GamePanel(Modifier.weight(1.1f), content = registration)
                                        GamePanel(Modifier.weight(1f)) { keypad() }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GamePanel(
    modifier: Modifier,
    fillHeight: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(modifier.then(if (fillHeight) Modifier.fillMaxHeight() else Modifier),
        color = GameControlColors.surfaceVariant, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

@Composable
private fun GameClockAndScores(
    state: HockeyDiscoveryState,
    onClock: (Int) -> Unit,
    onPeriod: (Int) -> Unit,
    onScore: (HockeySide, Int) -> Unit
) {
    val game = state.activeGame ?: return
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val correctionsPerRow = if (maxWidth >= 312.dp) 6 else 3
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(60, 10, 1, -1, -10, -60).chunked(correctionsPerRow).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.forEach { delta ->
                            GameButton(if (delta > 0) "+$delta" else "$delta", Modifier.weight(1f),
                                enabled = game.period != 5, description = "Adjust clock $delta seconds") {
                                onClock(delta)
                            }
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (1..5).forEach { period ->
                GameButton(hockeyPeriodLabel(period), Modifier.weight(1f),
                    selected = game.period == period, description = "Select ${hockeyPeriodLabel(period)}") {
                    onPeriod(period)
                }
            }
        }
        BoxWithConstraints {
            if (maxWidth < 312.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    HockeySide.entries.forEach { side ->
                        Column(Modifier.weight(1f)) {
                            Text(side.name, style = MaterialTheme.typography.labelSmall)
                            GameScore(state, side, onScore)
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    HockeySide.entries.forEach { side -> GameScore(state, side, onScore, showName = true) }
                }
            }
        }
    }
}

@Composable
private fun GameScore(
    state: HockeyDiscoveryState, side: HockeySide,
    onScore: (HockeySide, Int) -> Unit, showName: Boolean = false
) {
    val game = state.activeGame ?: return
    val score = if (side == HockeySide.HOME) game.homeScore else game.awayScore
    val name = if (side == HockeySide.HOME) state.prepared?.game?.homeName else state.prepared?.game?.awayName
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showName) Column(Modifier.weight(1f)) {
            Text(side.name, style = MaterialTheme.typography.labelSmall)
            if (!name.isNullOrBlank()) Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall)
        }
        GameButton("+", description = "Increase ${side.name} score") { onScore(side, 1) }
        Text("$score", fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { contentDescription = "${side.name} score $score" })
        GameButton("-", enabled = score > 0, description = "Decrease ${side.name} score") { onScore(side, -1) }
    }
}

@Composable
private fun JerseyKeypad(showTitle: Boolean, onKey: (String) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showTitle) Text("Jersey keypad", fontWeight = FontWeight.Bold)
        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"),
            listOf("7", "8", "9"), listOf("Clear", "0", "Delete")).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { key ->
                    GameButton(key, Modifier.weight(1f), description = "Jersey $key") { onKey(key) }
                }
            }
        }
    }
}

@Composable
private fun ActiveGamePenalties(state: HockeyDiscoveryState, onRemove: (String) -> Unit, modifier: Modifier) {
    val game = state.activeGame ?: return
    val homeRoster = penaltyRoster(state.prepared?.homeTeam)
    val awayRoster = penaltyRoster(state.prepared?.awayTeam)
    val active = game.penalties.filter { it.isActive(game.elapsedMillis) }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (active.isEmpty()) Text("No active penalties", style = MaterialTheme.typography.labelSmall)
        active.forEach { penalty ->
            val roster = if (penalty.side == HockeySide.HOME) homeRoster else awayRoster
            val number = penalty.jerseyNumber ?: penaltyJerseyNumber(penalty.playerId, roster).ifBlank { "—" }
            val detail = "${penalty.side} · #$number · ${formatGameClock(penalty.remainingMillis(game.elapsedMillis))}"
            GameButton(detail, Modifier.fillMaxWidth(), description = "Clear penalty: $detail") {
                onRemove(penalty.id)
            }
        }
    }
}

@Composable
private fun GameButton(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    description: String = label,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick, enabled = enabled,
        modifier = modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = description; this.selected = selected },
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, if (selected) Color(0xFFE0E0E0) else Color(0xFF808080)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) Color(0xFF606060) else Color(0xFF383838),
            contentColor = Color(0xFFF5F5F5),
            disabledContainerColor = Color(0xFF292929),
            disabledContentColor = Color(0xFF909090)
        )
    ) {
        Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}
