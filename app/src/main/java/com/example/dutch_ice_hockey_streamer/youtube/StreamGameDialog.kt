package com.example.dutch_ice_hockey_streamer.youtube

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.example.dutch_ice_hockey_streamer.ui.StudioDialog
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryState
import com.example.dutch_ice_hockey_streamer.hockey.HockeyHttpMediaDownloader
import com.example.dutch_ice_hockey_streamer.hockey.HockeyScheduleGame
import com.example.dutch_ice_hockey_streamer.logging.AppLog
import com.example.dutch_ice_hockey_streamer.submenus.gameScheduleDescription
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
    val registered = state.registeredPreferences
    val divisionIds = registered.map { it.division.id }.toSet()
    val games = state.games.filter { it.divisionId in divisionIds }
        .takeIf { state.level == 3 }.orEmpty()
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val nowUtcMillis = System.currentTimeMillis()
    val firstPastGameIndex = games.indexOfFirst {
        !it.dateToBeDetermined && !it.timeToBeDetermined &&
            it.startUtcMillis?.let { start -> start < nowUtcMillis } == true
    }
    StudioDialog(onDismissRequest = onCancel, busy = selecting,
        heading = {
            OutlinedButton(
                onClick = {
                    scope.launch { gridState.animateScrollToItem(firstPastGameIndex) }
                },
                enabled = firstPastGameIndex >= 0 && !state.loading && !selecting
            ) { Text("Jump to past") }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                OutlinedButton(onClick = onSettings, enabled = !selecting) {
                    Text(
                        if (registered.isEmpty()) "HockeyData settings"
                        else "${registered.size} registered " +
                            if (registered.size == 1) "division" else "divisions",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    ) {
        if (state.loading || selecting) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (registered.isEmpty() || !state.credentialsReady) {
            Text("Set up HockeyData and register a division first.")
        } else {
            if (!state.loading && games.isEmpty()) {
                Text("No games available.")
                OutlinedButton(onClick = onRetry, enabled = !selecting) { Text("Retry") }
            }
            LazyVerticalGrid(columns = GridCells.Fixed(2),
                state = gridState,
                modifier = Modifier.fillMaxWidth().weight(1f),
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
    StudioDialog(onDismissRequest = onCancel, busy = busy,
        heading = {
            OutlinedButton(onClick = onSettings, enabled = !busy) { Text("YouTube Settings") }
        },
        actions = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onForget, enabled = !busy) { Text("Forget broadcast") }
                Spacer(Modifier.weight(1f))
                Button(onClick = onResume, enabled = authorized && !busy) { Text("Resume broadcast") }
            }
        }
    ) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
