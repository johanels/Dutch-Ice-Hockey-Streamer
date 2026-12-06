package com.example.dutch_ice_hockey_streamer.submenus

import android.graphics.BitmapFactory
import android.util.Base64
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryViewModel
import com.example.dutch_ice_hockey_streamer.hockey.HockeyScheduleGame
import com.example.dutch_ice_hockey_streamer.hockey.MAX_REGISTERED_HOCKEY_DIVISIONS
import com.example.dutch_ice_hockey_streamer.hockey.formatGameClock
import com.example.dutch_ice_hockey_streamer.hockey.visibleEventWarning
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HockeySettingsScreen(onBack: () -> Unit, viewModel: HockeyDiscoveryViewModel = viewModel()) {
    val state by viewModel.state.collectAsState()
    val savedCredentials by viewModel.savedCredentials.collectAsState()
    var confirmEndGame by remember { mutableStateOf(false) }
    var apiKey by remember { mutableStateOf("") }
    var referer by remember { mutableStateOf("") }
    LaunchedEffect(savedCredentials) {
        savedCredentials?.let {
            apiKey = it.apiKey
            referer = it.referer
        }
    }
    if (confirmEndGame && state.activeGame != null) {
        EndHockeyGameDialog(
            onConfirm = { confirmEndGame = false; viewModel.endGame() },
            onDismiss = { confirmEndGame = false }
        )
    }
    Scaffold(topBar = {
        HockeySettingsTopBar(
            canBrowseBack = state.loaded && state.level > 0,
            loading = state.loading,
            onBrowseBack = viewModel::back,
            onExit = onBack
        )
    }) { padding ->
        HockeySettingsGrid(
            orientation = LocalConfiguration.current.orientation,
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)
        ) {
            if (state.activeGame != null) {
                item(key = "activeGame", span = { GridItemSpan(maxLineSpan) }) {
                    ActiveHockeyGameCard(state.prepared?.game, state.loading, viewModel::showActiveGame) {
                        confirmEndGame = true
                    }
                }
            }
            item(key = "credentials") {
                HockeySectionCard(MaterialTheme.colorScheme.surfaceContainerLow) {
                    HockeyCredentialFields(
                        apiKey, { apiKey = it }, referer, { referer = it },
                        state.loading, viewModel::saveCredentials
                    )
                }
            }
            item(key = "branding") {
                HockeySectionCard(MaterialTheme.colorScheme.surfaceContainer) {
                    if (state.brandingLoaded) BrandingFields(viewModel)
                }
            }
            item(key = "browsing", span = { GridItemSpan(maxLineSpan) }) {
                HockeySectionCard(MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Text("Game browsing", style = MaterialTheme.typography.titleMedium)
                    Text("After preparing a game, use the preview controls to manage the clock, score, penalties, and internal graphics. Game data, rosters and available team/player images are cached for offline use.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("Registered divisions · ${state.registeredPreferences.size}/$MAX_REGISTERED_HOCKEY_DIVISIONS",
                        style = MaterialTheme.typography.titleSmall)
                    if (state.registeredPreferences.isEmpty()) {
                        Text("Register up to $MAX_REGISTERED_HOCKEY_DIVISIONS divisions below to make their games available for streaming.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.registeredPreferences.forEach { preference ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(enabled = state.credentialsReady && !state.loading,
                                    onClick = { viewModel.openDivisionSchedule(preference) }) {
                                    Text(preference.division.name)
                                }
                                TextButton(
                                    enabled = !state.loading,
                                    onClick = { viewModel.unregisterDivision(preference.division.id) }
                                ) {
                                    Text("Remove")
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!state.loaded) {
                            Button(enabled = state.credentialsReady && !state.loading,
                                onClick = { viewModel.openLeagues() }) { Text("Browse leagues") }
                        } else {
                            if (state.level != 4 || state.activeGame == null) {
                                OutlinedButton(enabled = !state.loading, onClick = viewModel::refresh) { Text("Refresh") }
                            }
                        }
                    }
                    if (state.loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    state.status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                    state.recoveryWarning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    state.persistenceWarning?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = viewModel::retrySaveGame) { Text("Retry save") }
                    }
                    state.visibleEventWarning()?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            if (state.loaded) {
                item(key = "resultsHeading", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        HockeyBrowserBackButton(state.level, state.loading, state.division != null, viewModel::back)
                        val selectedDivision = state.division
                        Text(when (state.level) {
                            0 -> "Leagues"
                            1 -> "Seasons · ${state.league?.name}"
                            2 -> "Divisions · ${state.season?.name}"
                            3 -> if (selectedDivision == null) "Registered division games"
                                else "Games · ${selectedDivision.name}"
                            else -> "Prepared game"
                        }, style = MaterialTheme.typography.titleMedium)
                        val empty = when (state.level) {
                            0 -> state.leagues.isEmpty()
                            1 -> state.seasons.isEmpty()
                            2 -> state.divisions.isEmpty()
                            3 -> state.games.isEmpty()
                            else -> false
                        }
                        if (empty && !state.loading) Text("No results found.")
                        if (state.level == 3 && state.activeGame != null) {
                            Text("End the active game before selecting another.", color = MaterialTheme.colorScheme.error)
                            OutlinedButton(enabled = !state.loading, onClick = viewModel::showActiveGame) {
                                Text("View active game")
                            }
                        }
                    }
                }
                when (state.level) {
                    0 -> items(state.leagues) { choice ->
                        DiscoveryRow(choice.name, !state.loading) { viewModel.openSeasons(choice) }
                    }
                    1 -> items(state.seasons) { choice ->
                        DiscoveryRow(choice.name, !state.loading) { viewModel.openDivisions(choice) }
                    }
                    2 -> items(state.divisions) { choice ->
                        val count = state.divisionGameCounts[choice.id]
                        val label = when {
                            count != null -> "${choice.name} · $count ${if (count == 1) "game" else "games"}"
                            choice.id in state.divisionGameCountFailures -> "${choice.name} · Game count unavailable"
                            else -> "${choice.name} · Counting games..."
                        }
                        val registered = state.registeredPreferences.any { it.division.id == choice.id }
                        DivisionDiscoveryRow(
                            name = label,
                            registered = registered,
                            registrationFull = state.registeredPreferences.size >= MAX_REGISTERED_HOCKEY_DIVISIONS,
                            enabled = !state.loading,
                            onOpen = { viewModel.openSchedule(choice) },
                            onRegister = { viewModel.registerDivision(choice) }
                        )
                    }
                    3 -> items(state.games) { game ->
                        HockeySectionCard(
                            MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().clickable(enabled = !state.loading) {
                                viewModel.prepareGame(game)
                            }
                        ) {
                            Text("${game.homeName} — ${game.awayName}")
                            Text(gameScheduleDescription(game), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    else -> item(key = "prepared", span = { GridItemSpan(maxLineSpan) }) {
                        Column {
                            state.prepared?.game?.let { game ->
                                Text("${game.homeName} — ${game.awayName}")
                                Text(gameScheduleDescription(game), style = MaterialTheme.typography.bodySmall)
                                if (state.activeGame == null) {
                                    Button(enabled = !state.loading, onClick = viewModel::startGame) {
                                        Text("Start game")
                                    }
                                } else {
                                    state.activeGame?.let { live ->
                                        Text("Game ready · ${live.homeScore}-${live.awayScore} · P${live.period} · " +
                                            formatGameClock(live.remainingMillis),
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text("Published lineups refresh from the live game report.",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HockeySettingsTopBar(
    canBrowseBack: Boolean,
    loading: Boolean,
    onBrowseBack: () -> Unit,
    onExit: () -> Unit
) {
    BackHandler(enabled = canBrowseBack && !loading, onBack = onBrowseBack)
    TopAppBar(title = { Text("HockeyData API") }, navigationIcon = {
        IconButton(
            enabled = !canBrowseBack || !loading,
            onClick = if (canBrowseBack) onBrowseBack else onExit
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = if (canBrowseBack) "Back in game browser" else "Back to settings"
            )
        }
    })
}

@Composable
internal fun HockeyBrowserBackButton(level: Int, loading: Boolean, hasDivision: Boolean, onBack: () -> Unit) {
    val destination = when (level) {
        1 -> "leagues"
        2 -> "seasons"
        3 -> if (hasDivision) "divisions" else "game browsing"
        4 -> if (hasDivision) "games" else "game browsing"
        else -> return
    }
    OutlinedButton(enabled = !loading, onClick = onBack) { Text("Back to $destination") }
}

internal fun hockeySettingsColumns(orientation: Int): Int =
    if (orientation == Configuration.ORIENTATION_LANDSCAPE) 2 else 1

@Composable
internal fun HockeySettingsGrid(
    orientation: Int,
    modifier: Modifier = Modifier,
    content: LazyGridScope.() -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(hockeySettingsColumns(orientation)),
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        content = content
    )
}

@Composable
internal fun ActiveHockeyGameCard(
    game: HockeyScheduleGame?,
    loading: Boolean,
    onView: () -> Unit,
    onEnd: () -> Unit
) {
    HockeySectionCard(MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text("Active game", style = MaterialTheme.typography.titleMedium)
        game?.let { Text("${it.homeName} — ${it.awayName}") }
        Text("End this game before selecting another.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !loading, onClick = onView) { Text("View game") }
            OutlinedButton(enabled = !loading, onClick = onEnd) { Text("End game") }
        }
    }
}

@Composable
internal fun EndHockeyGameDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    com.example.dutch_ice_hockey_streamer.ui.StudioConfirmationDialog(
        onDismissRequest = onDismiss,
        title = { Text("End active game?") },
        text = { Text("This clears the saved game state, including the score, clock and penalties.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("End game") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun HockeyCredentialFields(
    apiKey: String,
    onApiKeyChange: (String) -> Unit,
    referer: String,
    onRefererChange: (String) -> Unit,
    loading: Boolean,
    onSave: (String, String) -> Unit
) {
    Text("HockeyData credentials", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = apiKey, onValueChange = onApiKeyChange, label = { Text("API key") },
        enabled = !loading, singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = referer, onValueChange = onRefererChange, label = { Text("Reference site") },
        enabled = !loading, singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    Button(enabled = !loading, onClick = { onSave(apiKey, referer) }) { Text("Save credentials") }
}

@Composable
private fun DiscoveryRow(name: String, enabled: Boolean, onClick: () -> Unit) {
    HockeySectionCard(
        MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)
    ) {
        Text(name)
    }
}

@Composable
private fun DivisionDiscoveryRow(
    name: String,
    registered: Boolean,
    registrationFull: Boolean,
    enabled: Boolean,
    onOpen: () -> Unit,
    onRegister: () -> Unit
) {
    HockeySectionCard(MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Text(name, modifier = Modifier.weight(1f).clickable(enabled = enabled, onClick = onOpen))
            OutlinedButton(
                enabled = enabled && !registered && !registrationFull,
                onClick = onRegister
            ) {
                Text(if (registered) "Registered" else "Register")
            }
            TextButton(enabled = enabled, onClick = onOpen) { Text("Games") }
        }
    }
}

@Composable
private fun HockeySectionCard(
    containerColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

@Composable
internal fun rememberBroadcasterLogo(dataUrl: String) = remember(dataUrl) {
    val encoded = dataUrl.substringAfter("base64,", missingDelimiterValue = "")
    if (encoded.isBlank()) {
        null
    } else {
        try {
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

internal fun gameScheduleDescription(game: HockeyScheduleGame): String {
    val date = when {
        game.dateToBeDetermined || game.startUtcMillis == null -> "Date TBD"
        game.timeToBeDetermined -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(game.startUtcMillis)) + " · Time TBD"
        else -> DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(game.startUtcMillis))
    }
    return listOfNotNull(date, game.venue).joinToString(" · ")
}
