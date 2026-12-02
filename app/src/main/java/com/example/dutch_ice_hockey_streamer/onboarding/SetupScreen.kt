package com.example.dutch_ice_hockey_streamer.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.hockey.*
import com.example.dutch_ice_hockey_streamer.submenus.BrandingFields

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
    BackHandler {
        if (!busy) {
            if (step > 0) model.navigate(step - 1)
            else model.finish(onDone)
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
        .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Welcome — ${listOf("YouTube", "HockeyData", "Branding", "Review")[step]}",
            style = MaterialTheme.typography.headlineSmall)
        Text(if (step < 3) "Step ${step + 1} of 3 - Everything here is optional" else "Setup review")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (!state.loaded) {
            Button(enabled = !state.busy, onClick = model::retryLoad) { Text("Retry loading setup") }
            return@Column
        }
        when (step) {
            0 -> YouTubeAccountFields(model, authorize)
            1 -> HockeySetupFields(hockey) { model.navigate(2) }
            2 -> if (!h.loading) BrandingFields(hockey) { model.navigate(3) }
            3 -> {
                Text(if (state.progress.channelId.isBlank()) "YouTube: not configured"
                    else "YouTube: ${state.progress.channelName}" +
                        if (state.progress.useYouTube) " (selected destination)" else " (manual RTMP selected)")
                val preference = h.preference
                Text(if (preference == null) "HockeyData: ${if (h.credentialsReady) "credentials saved; no preferred competition" else "not configured"}"
                    else "Preferred competition: ${preference.league.name} / ${preference.season.name} / ${preference.division.name}")
                Text("Broadcaster: ${h.branding.broadcasterName.ifBlank { "not set" }}")
                Text("Logo: ${if (h.branding.broadcasterLogoDataUrl.isBlank()) "not set" else "configured"}")
                Text("Start: ${h.branding.startMessage.ifBlank { "team names" }}")
                Text("Standby: ${h.branding.standbyMessage}")
                Text("End: ${h.branding.endMessage}")
                Text("Scoreboard: ${h.branding.scoreboardText.ifBlank { "not set" }}")
                Text("Video, audio, overlays, music, and recording remain in Settings. Nothing starts broadcasting automatically.")
                Button(enabled = !busy, onClick = { model.finish(onDone) }) { Text("Finish setup") }
            }
        }
        if (step < 3) {
            Button(enabled = !busy, onClick = { model.navigate(step + 1) }) {
                Text(if (step == 0 && state.progress.channelId.isNotBlank()) "Continue" else "Skip / keep saved settings")
            }
        }
        if (step > 0) OutlinedButton(enabled = !busy, onClick = { model.navigate(step - 1) }) { Text("Back") }
        TextButton(enabled = !busy, onClick = { model.finish(onDone) }) { Text("Finish later in Settings") }
        h.status?.let { if (step != 0) Text(it, color = MaterialTheme.colorScheme.primary) }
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
    Text("HockeyData access", style = MaterialTheme.typography.titleLarge)
    Text("Use your authorized API key and reference site. Credentials are encrypted on this device and excluded from backup.")
    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API key") },
        visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = referer, onValueChange = { referer = it }, label = { Text("Reference site") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    Button(enabled = !state.loading && apiKey.isNotBlank() && referer.isNotBlank(),
        onClick = { model.validateCredentials(apiKey, referer) }) { Text("Validate and save credentials") }
    state.preference?.let { Text("Saved: ${it.league.name} / ${it.season.name} / ${it.division.name}") }
    if (state.credentialsReady) {
        OutlinedButton(enabled = !state.loading, onClick = { model.openLeagues(true) }) { Text("Choose preferred competition") }
    }
    if (state.loaded) {
        when (state.level) {
            0 -> {
                Text("Choose league")
                state.leagues.forEach { choice ->
                    OutlinedButton(enabled = !state.loading, onClick = { model.openSeasons(choice, true) }) { Text(choice.name) }
                }
            }
            1 -> {
                Text("Choose season for ${state.league?.name}")
                state.seasons.forEach { choice ->
                    OutlinedButton(enabled = !state.loading,
                        onClick = { model.openDivisions(choice, true, countGames = false) }) { Text(choice.name) }
                }
            }
            2 -> {
                Text("Choose division for ${state.season?.name}")
                state.divisions.forEach { choice ->
                    OutlinedButton(enabled = !state.loading,
                        onClick = { model.savePreferredDivision(choice, onSaved) }) { Text(choice.name) }
                }
            }
        }
        if (!state.loading && when (state.level) {
                0 -> state.leagues.isEmpty()
                1 -> state.seasons.isEmpty()
                2 -> state.divisions.isEmpty()
                else -> false
            }) Text("No results. Try another competition or retry.")
        if (state.level in 1..2) OutlinedButton(enabled = !state.loading, onClick = model::back) { Text("Back in competition list") }
    }
}
