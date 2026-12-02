package com.example.dutch_ice_hockey_streamer.youtube

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryState
import com.example.dutch_ice_hockey_streamer.hockey.HockeyHttpMediaDownloader
import com.example.dutch_ice_hockey_streamer.hockey.HockeyScheduleGame
import com.example.dutch_ice_hockey_streamer.logging.AppLog
import com.example.dutch_ice_hockey_streamer.submenus.gameScheduleDescription
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
fun StreamGameDialog(
    state: HockeyDiscoveryState,
    selecting: Boolean,
    onSelect: (HockeyScheduleGame) -> Unit,
    onRetry: () -> Unit,
    onSettings: () -> Unit,
    onCancel: () -> Unit
) {
    val division = state.preference?.division
    val games = state.games.takeIf { state.division?.id == division?.id && state.level == 3 }.orEmpty()
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.9f).fillMaxHeight(0.9f).widthIn(max = 720.dp),
            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Choose the game to stream", style = MaterialTheme.typography.titleLarge)
                        division?.let { Text(it.name, style = MaterialTheme.typography.bodyMedium) }
                    }
                    TextButton(onClick = onCancel) { Text("Close") }
                }
                if (state.loading || selecting) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (division == null || !state.credentialsReady) {
                    Text("Set up HockeyData and a preferred division first.")
                    OutlinedButton(onClick = onSettings) { Text("HockeyData settings") }
                } else {
                    if (state.activeGame != null) {
                        Text("End the active game in HockeyData settings to select another.",
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onSettings) { Text("HockeyData settings") }
                    }
                    if (!state.loading && games.isEmpty()) {
                        Text("No games available.")
                        OutlinedButton(onClick = onRetry) { Text("Retry") }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(games, key = { it.id }) { game ->
                            val enabled = !state.loading && !selecting &&
                                (state.activeGame == null || state.activeGame.gameId == game.id)
                            StreamGameCard(game, enabled) { onSelect(game) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun StreamGameCard(game: HockeyScheduleGame, enabled: Boolean, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GameLogo(game.homeLogoUrl, game.homeName)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${game.homeName} vs\n${game.awayName}", textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium)
                Text(gameScheduleDescription(game), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium)
            }
            GameLogo(game.awayLogoUrl, game.awayName)
        }
    }
}

@Composable
private fun GameLogo(url: String?, team: String) {
    val downloader = remember { HockeyHttpMediaDownloader() }
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, url) {
        if (url == null) return@produceState
        try {
            val data = downloader.download(url)
            value = withContext(Dispatchers.IO) {
                val bytes = Base64.decode(data.substringAfter("base64,"), Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        } catch (e: IOException) {
            AppLog.w("StreamGameDialog", "Team logo unavailable")
        } catch (e: IllegalArgumentException) {
            AppLog.w("StreamGameDialog", "Team logo could not be decoded")
        }
    }
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        if (image != null) Image(image!!, contentDescription = "$team logo", modifier = Modifier.fillMaxSize())
        else Text(team.take(1), style = MaterialTheme.typography.headlineSmall)
    }
}
