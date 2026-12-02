package com.example.dutch_ice_hockey_streamer.youtube

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryState

@Composable
fun StreamGameDialog(
    state: HockeyDiscoveryState,
    onChooseGame: () -> Unit,
    onContinue: () -> Unit,
    onCancel: () -> Unit
) {
    val game = state.prepared?.game?.takeIf { it.id == state.activeGame?.gameId }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Choose the game to stream") },
        text = {
            Text(if (game == null) {
                "Choose and start a hockey game before creating a YouTube broadcast."
            } else {
                "Selected game: ${game.homeName} vs ${game.awayName}. " +
                    "Confirm this is the correct game. To choose another, end the active game in HockeyData settings first."
            })
        },
        confirmButton = {
            Button(enabled = game != null && !state.loading, onClick = onContinue) {
                Text("Confirm game")
            }
        },
        dismissButton = {
            TextButton(onClick = onChooseGame) { Text("Choose game") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    )
}
