package com.example.dutch_ice_hockey_streamer.submenus

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.hockey.HockeyBranding
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryViewModel

@Composable
fun BrandingFields(model: HockeyDiscoveryViewModel, onSaved: () -> Unit = {}) {
    val state by model.state.collectAsState()
    var name by rememberSaveable { mutableStateOf(state.branding.broadcasterName) }
    var start by rememberSaveable { mutableStateOf(state.branding.startMessage) }
    var standby by rememberSaveable { mutableStateOf(state.branding.standbyMessage) }
    var end by rememberSaveable { mutableStateOf(state.branding.endMessage) }
    var scoreboard by rememberSaveable { mutableStateOf(state.branding.scoreboardText) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importBrandLogo)
    }
    Text("Broadcaster branding and messages", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(name, { name = it.take(60) }, label = { Text("Broadcaster name") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(start, { start = it.take(160) }, label = { Text("Start message (blank uses team names)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(standby, { standby = it.take(160) }, label = { Text("Standby message") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(end, { end = it.take(160) }, label = { Text("End message") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(scoreboard, { scoreboard = it.take(60) }, label = { Text("Scoreboard text") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedButton(enabled = !state.brandingLoading, onClick = { picker.launch(arrayOf("image/*")) }) {
        Text(if (state.branding.broadcasterLogoDataUrl.isBlank()) "Choose broadcaster logo" else "Replace broadcaster logo")
    }
    if (state.branding.broadcasterLogoDataUrl.isNotBlank()) {
        OutlinedButton(enabled = !state.brandingLoading, onClick = model::removeBrandLogo) { Text("Remove logo") }
        val logo = rememberBroadcasterLogo(state.branding.broadcasterLogoDataUrl)
        logo?.let { Image(it, "Broadcaster logo", Modifier.size(96.dp), contentScale = ContentScale.Fit) }
        if (logo == null) Text("Saved logo could not be displayed. Replace or remove it.", color = MaterialTheme.colorScheme.error)
    }
    if (state.brandingLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    OutlinedButton(enabled = !state.loading && !state.brandingLoading, onClick = {
        model.saveBranding(HockeyBranding(name.trim(), start.trim(), standby.trim(), end.trim(),
            state.branding.broadcasterLogoDataUrl, scoreboard.trim()), onSaved)
    }) { Text("Save branding and messages") }
}
