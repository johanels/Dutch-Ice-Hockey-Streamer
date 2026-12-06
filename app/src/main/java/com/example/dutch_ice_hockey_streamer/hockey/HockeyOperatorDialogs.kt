package com.example.dutch_ice_hockey_streamer.hockey

import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.ui.StudioConfirmationDialog
import org.json.JSONObject

enum class HockeyOperatorDialog { OVERLAY, GAME }

@Composable
fun HockeyOperatorDialogs(
    dialog: HockeyOperatorDialog?,
    state: HockeyDiscoveryState,
    viewModel: HockeyDiscoveryViewModel,
    onDismiss: () -> Unit
) {
    if (state.activeGame == null) return
    when (dialog) {
        HockeyOperatorDialog.OVERLAY -> StudioConfirmationDialog(
            onDismissRequest = onDismiss,
            title = { Text("Select hockey graphic") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HockeyGraphic.entries.chunked(2).forEach { graphics ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
        HockeyOperatorDialog.GAME -> HockeyGameDialog(
            state, viewModel::adjustClock, viewModel::selectPeriod,
            viewModel::adjustScore, viewModel::addPenalty, viewModel::removePenalty, onDismiss
        )
        null -> Unit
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

internal fun penaltyJerseyNumber(playerId: String?, roster: List<Pair<String, String>>): String {
    if (playerId == null) return ""
    return roster.firstOrNull { it.first == playerId }?.second
        ?.substringAfterLast('#', "")?.trim().orEmpty()
}

internal fun penaltyPlayerLabel(playerId: String?, roster: List<Pair<String, String>>): String =
    when {
        playerId == null -> "No player selected"
        else -> roster.firstOrNull { it.first == playerId }?.second ?: "Unknown player ($playerId)"
    }
