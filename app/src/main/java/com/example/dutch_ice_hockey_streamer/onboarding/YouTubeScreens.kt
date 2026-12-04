package com.example.dutch_ice_hockey_streamer.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.common.api.ApiException
import com.example.dutch_ice_hockey_streamer.youtube.YOUTUBE_SCOPE
import com.example.dutch_ice_hockey_streamer.youtube.YouTubeDestination
import com.example.dutch_ice_hockey_streamer.youtube.HockeyBroadcastDetails
import com.example.dutch_ice_hockey_streamer.youtube.youtubeText
import com.example.dutch_ice_hockey_streamer.ui.StudioDialog
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle

@Composable
fun rememberSilentYouTubeAuthorization(model: SetupViewModel, loadScheduled: Boolean = true): () -> Unit {
    val context = LocalContext.current
    val client = remember(context) { Identity.getAuthorizationClient(context) }
    return {
        val state = model.state.value
        if (state.authorized) {
            Unit
        } else if (state.progress.authorizationMode == SetupAuthorizationMode.BROWSER) {
            model.silentBrowserAuthorizationNeedsSettings()
        } else if (!state.busy) {
            model.authorizationStarted()
            val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(YOUTUBE_SCOPE))).build()
            client.authorize(request).addOnSuccessListener { result ->
                if (result.hasResolution() || YOUTUBE_SCOPE !in result.grantedScopes || result.accessToken.isNullOrBlank()) {
                    model.silentAuthorizationNeedsSettings()
                } else {
                    model.authorized(result.accessToken, loadScheduled = loadScheduled)
                }
            }.addOnFailureListener {
                model.silentAuthorizationNeedsSettings()
            }
        }
    }
}

@Composable
fun YouTubeAccountFields(model: SetupViewModel, authorize: () -> Unit, compact: Boolean = false) {
    val state by model.state.collectAsState()
    Text("Link your YouTube channel", style = MaterialTheme.typography.titleLarge)
    if (!compact) {
        Text("Google handles authorization. Linking does not create a broadcast or start streaming. You can skip this step.")
        Text("YouTube requires channel-management permission to create broadcasts. The app does not receive your Google password.")
    }
    Button(enabled = !state.busy, onClick = authorize) {
        Text(
            if (state.progress.channelId.isBlank()) "Connect Google or Brand Account"
            else "Reconnect / change Google or Brand Account"
        )
    }
    if (state.channels.isNotEmpty()) {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            )
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Available channels", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (state.channels.size == 1) {
                        "Google returned one channel for the selected account identity."
                    } else {
                        "Select the channel this device should use."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                state.channels.forEach { channel ->
                    val selected = channel.id == state.progress.channelId
                    OutlinedCard(
                        onClick = { model.selectChannel(channel) },
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(
                            if (selected) 2.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant
                        )
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            RadioButton(selected = selected, onClick = null, enabled = !state.busy)
                            Column(Modifier.weight(1f)) {
                                Text(channel.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (selected) "Selected" else "Available",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    } else if (state.progress.channelId.isBlank() && state.authorized) {
        Text("No channels were returned for this account. Connect another Google account or create a channel first.")
    }
    if (state.channels.isNotEmpty() && !compact) {
        Text(
            "If a channel is missing, YouTube Studio Editor or Manager access may be the reason. " +
                "OAuth authorizes a Google or Brand Account identity, and delegated channel " +
                "permissions do not carry over to YouTube APIs."
        )
    }
    if (!compact && state.authorized) {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Why don't I see every channel?", style = MaterialTheme.typography.titleSmall)
                Text(
                    "This screen selects YouTube channels after Google authorizes a Google or " +
                        "Brand Account identity. Studio Editor/Manager access can manage live " +
                        "streams in YouTube, but channel-permissions delegates cannot manage the " +
                        "channel through YouTube APIs. If Brand Account access shows \"Users\" " +
                        "and directs you back to YouTube, access has moved exclusively to Studio " +
                        "permissions. Connect as the account that owns the channel or use " +
                        "manual RTMP in Settings.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
    if (state.progress.channelId.isNotBlank()) {
        Text("Saved channel: ${state.progress.channelName}")
        if (!compact) {
            Row {
                Checkbox(checked = state.progress.useYouTube, enabled = !state.busy,
                    onCheckedChange = model::useYouTube)
                Text("Use YouTube for the preview's Start stream button", modifier = Modifier.padding(top = 12.dp))
            }
            OutlinedButton(enabled = !state.busy, onClick = { model.disconnect {} }) { Text("Forget channel on this device") }
            Text("To revoke Google's permission too, remove this app at myaccount.google.com/connections.")
        }
    }
    if (!compact) Text("Your channel must have live streaming enabled. Broadcast access is checked when loading broadcasts; first-time activation can take up to 24 hours.")
}

@Composable
fun YouTubeAudienceSettings(model: SetupViewModel) {
    val state by model.state.collectAsState()
    Text("Audience for new broadcasts", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = !state.progress.madeForKids, enabled = !state.busy,
            onClick = { model.setMadeForKids(false) }, label = { Text("Not made for kids") })
        FilterChip(selected = state.progress.madeForKids, enabled = !state.busy,
            onClick = { model.setMadeForKids(true) }, label = { Text("Made for kids") })
    }
}

private fun scheduledTime(value: String): String {
    if (value.isBlank()) return value
    return try {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault()).format(Instant.parse(value))
    } catch (_: DateTimeParseException) {
        value
    }
}

@Composable
fun YouTubeBroadcastScreen(
    model: SetupViewModel,
    refreshAuthorization: () -> Unit,
    onSettings: () -> Unit,
    onBack: () -> Unit,
    onStart: (YouTubeDestination) -> Unit,
    thumbnail: Pair<ByteArray, String>? = null,
    gameDetails: HockeyBroadcastDetails? = null,
    showHeader: Boolean = true,
    onChangeAccount: () -> Unit = onSettings
) {
    val state by model.state.collectAsState()
    var title by rememberSaveable(gameDetails?.gameId) { mutableStateOf(gameDetails?.title.orEmpty()) }
    var description by rememberSaveable(gameDetails?.gameId) { mutableStateOf(gameDetails?.description.orEmpty()) }
    var privacy by rememberSaveable { mutableStateOf("unlisted") }
    var reviewCreation by remember { mutableStateOf(false) }
    var chooseChannel by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { refreshAuthorization() }
    LaunchedEffect(state.destination, state.busy) {
        val destination = state.destination
        if (destination != null && !state.busy) {
            model.activateBroadcast(onStart)
        }
    }
    Column(Modifier.fillMaxSize().then(
        if (showHeader) Modifier.safeDrawingPadding().padding(16.dp) else Modifier
    ), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showHeader) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                OutlinedButton(onClick = onSettings, enabled = !state.busy) { Text("YouTube Settings") }
                TextButton(onClick = onBack, enabled = !state.busy,
                    modifier = Modifier.semantics { contentDescription = "Close" }) { Text("X") }
            }
        }
        if (state.busy) {
            Card(Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(state.operationMessage ?: "Connecting to YouTube...",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics {
                            liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite
                        })
                    Text("Please wait. This can take a few seconds. You are not live.")
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().imePadding()
            .verticalScroll(rememberScrollState()).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(onClick = { chooseChannel = true }, enabled = !state.busy) {
                Text("Channel: ${state.progress.channelName.ifBlank { "Choose Channel" }}")
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Scheduled Broadcasts", style = MaterialTheme.typography.titleMedium)
                    if (state.broadcasts.isEmpty()) Text("No scheduled broadcasts available.")
                    state.broadcasts.forEach { broadcast ->
                        OutlinedCard(onClick = {
                            keyboard?.hide()
                            model.prepareBroadcast(broadcast, thumbnail?.first, thumbnail?.second)
                        },
                            enabled = !state.busy && state.authorized && thumbnail != null,
                            modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(broadcast.title, style = MaterialTheme.typography.titleSmall)
                                Text(listOf(scheduledTime(broadcast.scheduledStartTime), broadcast.privacy)
                                    .filter { it.isNotBlank() }.joinToString(" · "))
                            }
                        }
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("New Broadcast:", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(value = title, onValueChange = { title = it.youtubeText(100) },
                        label = { Text("Title") }, enabled = !state.busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = description,
                        onValueChange = { description = it.youtubeText(5000) },
                        label = { Text("Description") }, enabled = !state.busy, minLines = 4, maxLines = 8, modifier = Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("private", "unlisted", "public").forEach { value ->
                            FilterChip(selected = privacy == value, enabled = !state.busy, onClick = { privacy = value },
                                label = { Text(value.replaceFirstChar(Char::uppercaseChar)) })
                        }
                    }
                    if (state.creationNeedsReview && !state.busy) {
                        Text("Check YouTube Studio for a previously created broadcast before creating another.")
                        TextButton(enabled = !state.busy, onClick = { reviewCreation = true }) { Text("Create another broadcast") }
                    }
                    Button(enabled = !state.busy && state.authorized && title.isNotBlank() &&
                        !state.creationNeedsReview && thumbnail != null,
                        onClick = {
                            keyboard?.hide()
                            model.createAndPrepareBroadcast(title, privacy, description, thumbnail?.first, thumbnail?.second)
                        }) {
                        Text(if (state.busy && state.operationMessage != null) "Preparing stream..." else "Create and start streaming")
                    }
                }
            }
        }
    }
    if (reviewCreation) {
        com.example.dutch_ice_hockey_streamer.ui.StudioConfirmationDialog(onDismissRequest = { reviewCreation = false },
            title = { Text("Create another broadcast?") },
            text = { Text("Check YouTube Studio first. A previous request may have created a broadcast.") },
            confirmButton = { TextButton(onClick = { model.acknowledgeCreationReview(); reviewCreation = false }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { reviewCreation = false }) { Text("Cancel") } })
    }
    if (chooseChannel) {
        StudioDialog(onDismissRequest = { chooseChannel = false }, busy = state.busy,
            title = "YouTube Channel", onBack = { chooseChannel = false }) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text(
                    "Choose a channel belonging to the authorized Google or Brand Account. A " +
                        "channel-permissions Editor or Manager can use YouTube Studio but cannot " +
                        "manage the channel through YouTube APIs. Reconnect as the owner identity " +
                        "or use manual RTMP."
                )
                state.channels.forEach { channel ->
                    OutlinedButton(enabled = !state.busy, onClick = {
                        model.selectChannel(channel, loadScheduled = true)
                        chooseChannel = false
                    }) { Text("Use ${channel.name}") }
                }
                Button(enabled = !state.busy, onClick = onChangeAccount) {
                    Text("Change Google Account / Channel")
                }
            }
        }
    }
}
