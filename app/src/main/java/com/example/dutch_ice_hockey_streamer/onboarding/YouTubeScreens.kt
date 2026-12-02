package com.example.dutch_ice_hockey_streamer.onboarding

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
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

@Composable
fun rememberYouTubeAuthorization(model: SetupViewModel): () -> Unit {
    val context = LocalContext.current
    val client = remember(context) { Identity.getAuthorizationClient(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val cancelled = result.resultCode != Activity.RESULT_OK
        if (result.data == null) {
            model.authorizationFailed(cancelled = cancelled)
        } else {
            try {
                val authorization = client.getAuthorizationResultFromIntent(result.data)
                if (cancelled) model.authorizationFailed(cancelled = true)
                else if (YOUTUBE_SCOPE !in authorization.grantedScopes) model.authorizationFailed()
                else model.authorized(authorization.accessToken)
            } catch (e: ApiException) {
                model.authorizationFailed(cancelled = cancelled, statusCode = e.statusCode)
            }
        }
    }
    return {
        model.authorizationStarted()
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(YOUTUBE_SCOPE)))
            .setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT).build()
        client.authorize(request).addOnSuccessListener { result ->
            if (result.hasResolution()) {
                val intent = result.pendingIntent
                if (intent == null) model.authorizationFailed()
                else launcher.launch(IntentSenderRequest.Builder(intent).build())
            } else if (YOUTUBE_SCOPE !in result.grantedScopes) model.authorizationFailed()
            else model.authorized(result.accessToken)
        }.addOnFailureListener { error ->
            model.authorizationFailed(statusCode = (error as? ApiException)?.statusCode)
        }
    }
}

@Composable
fun YouTubeAccountFields(model: SetupViewModel, authorize: () -> Unit) {
    val state by model.state.collectAsState()
    Text("Link your YouTube channel", style = MaterialTheme.typography.titleLarge)
    Text("Google handles authorization. Linking does not create a broadcast or start streaming. You can skip this step.")
    Text("YouTube requires channel-management permission to create broadcasts. The app does not receive your Google password.")
    Button(enabled = !state.busy, onClick = authorize) {
        Text(if (state.progress.channelId.isBlank()) "Connect Google account" else "Reconnect / change account or channel")
    }
    state.channels.forEach { channel ->
        OutlinedButton(enabled = !state.busy, onClick = { model.selectChannel(channel) }) {
            Text("Use ${channel.name}")
        }
    }
    if (state.channels.isNotEmpty()) {
        Text("Confirm the channel returned by Google. If your managed/Brand channel is missing, do not continue with the wrong channel; use manual RTMP in Settings instead.")
    }
    if (state.progress.channelId.isNotBlank()) {
        Text("Saved channel: ${state.progress.channelName}")
        Row {
            Checkbox(checked = state.progress.useYouTube, enabled = !state.busy,
                onCheckedChange = model::useYouTube)
            Text("Use YouTube for the preview's Start stream button", modifier = Modifier.padding(top = 12.dp))
        }
        OutlinedButton(enabled = !state.busy, onClick = { model.disconnect {} }) { Text("Forget channel on this device") }
        Text("To revoke Google's permission too, remove this app at myaccount.google.com/connections.")
    }
    Text("Your channel must have live streaming enabled. Broadcast access is checked when loading broadcasts; first-time activation can take up to 24 hours.")
}

@Composable
fun YouTubeBroadcastScreen(
    model: SetupViewModel,
    authorize: () -> Unit,
    onBack: () -> Unit,
    onStart: (YouTubeDestination) -> Unit,
    gameDetails: HockeyBroadcastDetails? = null
) {
    val state by model.state.collectAsState()
    var title by rememberSaveable(gameDetails?.gameId) { mutableStateOf(gameDetails?.title.orEmpty()) }
    var description by rememberSaveable(gameDetails?.gameId) { mutableStateOf(gameDetails?.description.orEmpty()) }
    var privacy by rememberSaveable { mutableStateOf("unlisted") }
    var kids by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var createConfirmed by rememberSaveable(gameDetails?.gameId) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
        .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("YouTube broadcast", style = MaterialTheme.typography.headlineSmall)
        OutlinedButton(enabled = !state.busy, onClick = onBack) { Text("Back to preview") }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        YouTubeAccountFields(model, authorize)
        HorizontalDivider()
        Button(enabled = !state.busy && state.authorized, onClick = model::loadBroadcasts) {
            Text("Load / refresh upcoming broadcasts")
        }
        Text("Create a broadcast", style = MaterialTheme.typography.titleMedium)
        if (gameDetails != null) Text("Prefilled from your selected hockey game. Review and edit before creating.")
        OutlinedTextField(value = title, onValueChange = { title = it.youtubeText(100); createConfirmed = false },
            label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = description,
            onValueChange = { description = it.youtubeText(5000); createConfirmed = false },
            label = { Text("Description") }, minLines = 4, maxLines = 8, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("private", "unlisted", "public").forEach { value ->
                FilterChip(selected = privacy == value, onClick = { privacy = value; createConfirmed = false },
                    label = { Text(value.replaceFirstChar(Char::uppercaseChar)) })
            }
        }
        Text("Unlisted is not private: anyone with the link can watch.")
        Text("Audience (required by YouTube)")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = kids == true, onClick = { kids = true; createConfirmed = false },
                label = { Text("Made for kids") })
            FilterChip(selected = kids == false, onClick = { kids = false; createConfirmed = false },
                label = { Text("Not made for kids") })
        }
        Row {
            Checkbox(checked = createConfirmed, onCheckedChange = { createConfirmed = it })
            Text("Create this $privacy broadcast on ${state.progress.channelName}. This saves it on YouTube but does not send video.",
                modifier = Modifier.weight(1f).padding(top = 12.dp))
        }
        Button(enabled = !state.busy && state.authorized && title.isNotBlank() && kids != null && createConfirmed,
            onClick = { model.createBroadcast(title, privacy, kids == true, description); createConfirmed = false }) {
            Text("Create broadcast")
        }
        state.broadcasts.forEach { broadcast ->
            OutlinedButton(enabled = !state.busy, onClick = { model.prepareBroadcast(broadcast) }) {
                Text("${broadcast.title} (${broadcast.privacy}) — select")
            }
        }
        Text("If a create/bind request fails, check YouTube Studio before retrying. Created broadcasts remain there even if you leave this screen.")
    }
    val destination = state.destination
    val broadcast = state.broadcast
    if (destination != null && broadcast != null) {
        AlertDialog(onDismissRequest = model::clearBroadcast,
            title = { Text("Send video to YouTube?") },
            text = { Text("Channel: ${state.progress.channelName}\nBroadcast: ${broadcast.title}\nVisibility: ${broadcast.privacy}\n\n" +
                if (broadcast.autoStart) "Sending video can make this broadcast live immediately. Stop streaming to disconnect; check YouTube Studio to confirm it has ended."
                else "This broadcast has auto-start disabled. After sending video, start and end the broadcast in YouTube Studio.") },
            confirmButton = { Button(onClick = { model.clearBroadcast(); onStart(destination) }) { Text("Confirm and send video") } },
            dismissButton = { TextButton(onClick = model::clearBroadcast) { Text("Cancel") } })
    }
}
