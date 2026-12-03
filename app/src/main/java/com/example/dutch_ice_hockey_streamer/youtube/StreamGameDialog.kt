package com.example.dutch_ice_hockey_streamer.youtube

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
                    OutlinedButton(onClick = onSettings) { Text("HockeyData settings") }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        division?.let { Text(it.name, style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }
                if (state.loading || selecting) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (division == null || !state.credentialsReady) {
                    Text("Set up HockeyData and a preferred division first.")
                } else {
                    if (!state.loading && games.isEmpty()) {
                        Text("No games available.")
                        OutlinedButton(onClick = onRetry) { Text("Retry") }
                    }
                    LazyVerticalGrid(columns = GridCells.Fixed(2),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(games, key = { it.id }) { game ->
                            val enabled = !state.loading && !selecting &&
                                (state.activeGame == null || state.activeGame.gameId == game.id)
                            StreamGameCard(game, enabled,
                                blockedByActiveGame = state.activeGame != null && state.activeGame.gameId != game.id
                            ) { onSelect(game) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ResumeBroadcastDialog(
    game: HockeyScheduleGame?,
    busy: Boolean,
    authorized: Boolean,
    error: String?,
    onSettings: () -> Unit,
    onForget: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit
) {
    Dialog(onDismissRequest = { if (!busy) onCancel() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.9f).fillMaxHeight(0.9f).widthIn(max = 720.dp),
            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = onSettings, enabled = !busy) { Text("YouTube Settings") }
                    Box(Modifier.weight(1f))
                    IconButton(onClick = onCancel, enabled = !busy) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (game != null) {
                    StreamGameCard(game = game, enabled = false) {}
                } else {
                    Card(Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                        Text("Current game is unavailable.",
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.titleMedium)
                    }
                }
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onForget, enabled = !busy) {
                        Text("Forget broadcast")
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = onResume, enabled = authorized && !busy) {
                        Text("Resume broadcast")
                    }
                }
            }
        }
    }
}

@Composable
internal fun StreamGameCard(
    game: HockeyScheduleGame,
    enabled: Boolean,
    blockedByActiveGame: Boolean = false,
    onClick: () -> Unit
) {
    Card(Modifier.fillMaxWidth()
        .semantics {
            if (blockedByActiveGame) {
                stateDescription = "Unavailable while another game is active"
                disabled()
            }
        }
        .clickable(enabled = enabled, onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(8.dp)) {
            if (maxWidth < 220.dp) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        GameLogo(game.homeLogoUrl, game.homeName)
                        GameLogo(game.awayLogoUrl, game.awayName)
                    }
                    GameDetails(game)
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GameLogo(game.homeLogoUrl, game.homeName)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        GameDetails(game)
                    }
                    GameLogo(game.awayLogoUrl, game.awayName)
                }
            }
        }
    }
}

@Composable
private fun GameDetails(game: HockeyScheduleGame) {
    Text("${game.homeName} vs\n${game.awayName}", textAlign = TextAlign.Center,
        style = MaterialTheme.typography.titleMedium)
    Text(gameScheduleDescription(game), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium)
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
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        if (image != null) Image(image!!, contentDescription = "$team logo", modifier = Modifier.fillMaxSize())
        else Text(team.take(1), style = MaterialTheme.typography.headlineSmall)
    }
}
