package com.example.dutch_ice_hockey_streamer.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.R
import com.example.dutch_ice_hockey_streamer.hockey.*
import com.example.dutch_ice_hockey_streamer.submenus.BrandingFields
import com.example.dutch_ice_hockey_streamer.submenus.rememberBroadcasterLogo
import com.example.dutch_ice_hockey_streamer.ui.StudioDialog

@Composable
fun SetupScreen(
    model: SetupViewModel,
    hockey: HockeyDiscoveryViewModel,
    authorize: () -> Unit,
    onDone: () -> Unit
) {
    val state by model.state.collectAsState()
    val h by hockey.state.collectAsState()
    val step = state.progress.step
    val busy = state.busy || h.loading || h.brandingLoading
    val titles = listOf("YouTube", "HockeyData API", "Branding", "Review")
    BackHandler {
        if (!busy) {
            if (step > 0) model.navigate(step - 1)
            else model.finish(onDone)
        }
    }
    StudioDialog(
        onDismissRequest = { model.finish(onDone) },
        busy = busy,
        title = if (step == 0) "Onboarding" else "Welcome — ${titles[step]}",
        onBack = if (step > 0) ({ model.navigate(step - 1) }) else null,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        actions = {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(enabled = !busy, onClick = { model.finish(onDone) }) {
                    Text("Finish later")
                }
                if (step < 3) {
                    Button(enabled = !busy, onClick = { model.navigate(step + 1) }) {
                        Text(if (step == 0 && state.progress.channelId.isNotBlank()) "Continue" else "Skip")
                    }
                } else {
                    Button(enabled = !busy, onClick = { model.finish(onDone) }) {
                        Text("Finish setup")
                    }
                }
            }
        }
    ) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SetupCard {
                Text(
                    when (step) {
                        0 -> "Step 1 of 3 - Google and YouTube"
                        1 -> "Step 2 of 3 - HockeyData API"
                        2 -> "Step 3 of 3 · Everything here is optional"
                        else -> "Check your setup"
                    },
                    style = MaterialTheme.typography.titleSmall
                )
                LinearProgressIndicator(
                    progress = { if (step < 3) (step + 1) / 3f else 1f },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.error?.let {
                SetupCard(MaterialTheme.colorScheme.errorContainer) {
                    Text(it, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            if (!state.loaded) {
                SetupCard {
                    Text("Setup settings could not be loaded.")
                    Button(enabled = !state.busy, onClick = model::retryLoad) {
                        Text("Retry loading setup")
                    }
                }
                return@StudioDialog
            }
            when (step) {
                0 -> SetupCard { YouTubeAccountFields(model, authorize) }
                1 -> SetupCard { HockeySetupFields(hockey) { model.navigate(2) } }
                2 -> SetupCard { if (h.brandingLoaded) BrandingFields(hockey) { model.navigate(3) } }
                3 -> ReviewSetup(state, h)
            }
            h.status?.let { if (step != 0) Text(it, color = MaterialTheme.colorScheme.primary) }
        }
    }
}

@Composable
private fun SetupCard(
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
private fun ReviewSetup(state: SetupState, hockey: HockeyDiscoveryState) {
    SetupCard(MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Image(
                painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = "Dutch Ice Hockey Streamer logo",
                modifier = Modifier.size(88.dp)
            )
            Text("Ready to set up your next stream", style = MaterialTheme.typography.titleLarge)
            Text("Nothing starts broadcasting automatically.")
        }
    }
    SetupCard {
        Text("YouTube", style = MaterialTheme.typography.titleMedium)
        Text(
            if (state.progress.channelId.isBlank()) "Not configured"
            else state.progress.channelName + if (state.progress.useYouTube) {
                " · selected destination"
            } else {
                " · manual RTMP selected"
            }
        )
    }
    SetupCard {
        Text("HockeyData", style = MaterialTheme.typography.titleMedium)
        val preferences = hockey.registeredPreferences
        Text(
            if (preferences.isEmpty()) {
                if (hockey.credentialsReady) "Credentials saved; no registered divisions"
                else "Not configured"
            } else {
                preferences.joinToString("\n") {
                    "${it.league.name} / ${it.season.name} / ${it.division.name}"
                }
            }
        )
    }
    SetupCard {
        Text("Branding", style = MaterialTheme.typography.titleMedium)
        val logo = rememberBroadcasterLogo(hockey.branding.broadcasterLogoDataUrl)
        if (logo != null) {
            Image(logo, "Broadcaster logo", Modifier.size(80.dp))
        }
        Text("Broadcaster: ${hockey.branding.broadcasterName.ifBlank { "not set" }}")
        Text("Opening graphic: team names")
        Text("Standby: ${hockey.branding.standbyMessage}")
        Text("End: ${hockey.branding.endMessage}")
        Text("Scoreboard: ${hockey.branding.scoreboardText.ifBlank { "not set" }}")
    }
    SetupCard {
        Text(
            "Video, audio, overlays, music, and recording remain available in Settings.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun HockeySetupFields(model: HockeyDiscoveryViewModel, onSaved: () -> Unit) {
    val state by model.state.collectAsState()
    val credentials by model.savedCredentials.collectAsState()
    var apiKey by remember { mutableStateOf("") }
    var referer by remember { mutableStateOf("") }
    LaunchedEffect(credentials) {
        credentials?.let { apiKey = it.apiKey; referer = it.referer }
    }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("HockeyData API access", style = MaterialTheme.typography.titleMedium)
            Text("Credentials are encrypted on this device and excluded from backup.")
            OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API key") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true,
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = referer, onValueChange = { referer = it }, label = { Text("Reference site") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(enabled = !state.loading && apiKey.isNotBlank() && referer.isNotBlank(),
                onClick = { model.validateCredentials(apiKey, referer) }) {
                Text("Validate and save")
            }
        }
    }
    HockeySetupBrowser(
        state = state,
        onOpenLeagues = { model.openLeagues(true) },
        onOpenSeasons = { model.openSeasons(it, true) },
        onOpenDivisions = { model.openDivisions(it, true) },
        onRegisterDivision = { model.registerDivision(it, onSaved) },
        onBack = model::back
    )
}

@Composable
internal fun HockeySetupBrowser(
    state: HockeyDiscoveryState,
    onOpenLeagues: () -> Unit,
    onOpenSeasons: (HockeyChoice) -> Unit,
    onOpenDivisions: (HockeyChoice) -> Unit,
    onRegisterDivision: (HockeyChoice) -> Unit,
    onBack: () -> Unit
) {
    if (!state.credentialsReady && !state.loaded) return
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!state.loaded) {
                OutlinedButton(enabled = !state.loading, onClick = onOpenLeagues) {
                    Text("Browse leagues")
                }
            } else {
                when (state.level) {
                    0 -> {
                        Text("Choose league")
                        state.leagues.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }).forEach { choice ->
                            OutlinedButton(enabled = !state.loading, onClick = { onOpenSeasons(choice) }) {
                                Text(choice.name)
                            }
                        }
                    }
                    1 -> {
                        Text("Choose season for ${state.league?.name}")
                        state.seasons.forEach { choice ->
                            OutlinedButton(enabled = !state.loading, onClick = { onOpenDivisions(choice) }) {
                                Text(choice.name)
                            }
                        }
                    }
                    2 -> {
                        Text("Choose division for ${state.season?.name}")
                        state.divisions.forEach { choice ->
                            OutlinedButton(enabled = !state.loading, onClick = { onRegisterDivision(choice) }) {
                                Text(state.divisionLabel(choice))
                            }
                        }
                    }
                }
                if (!state.loading && when (state.level) {
                        0 -> state.leagues.isEmpty()
                        1 -> state.seasons.isEmpty()
                        2 -> state.divisions.isEmpty()
                        else -> false
                    }) Text("No results. Try another competition or retry.")
                if (state.level in 1..2) {
                    OutlinedButton(enabled = !state.loading, onClick = onBack) {
                        Text(if (state.level == 1) "Back to league" else "Back to season")
                    }
                }
            }
        }
    }
}
