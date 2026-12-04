package com.example.dutch_ice_hockey_streamer.youtube

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.ui.StudioDialog

@Composable
fun YouTubeThumbnailDialog(
    thumbnail: ByteArray?,
    error: String?,
    capturing: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onCapture: () -> Unit,
    onUse: () -> Unit
) {
    val preview = remember(thumbnail) {
        thumbnail?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    }
    StudioDialog(onDismissRequest = onClose, title = "YouTube Thumbnail", onBack = onBack,
        actions = {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCapture, enabled = !capturing) { Text("Capture Again") }
                Button(onClick = onUse, enabled = preview != null && !capturing) { Text("Use Thumbnail") }
            }
        }
    ) {
        when {
            preview != null -> Image(preview, "Start overlay thumbnail",
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            error != null -> Text("Could not capture thumbnail: $error",
                color = MaterialTheme.colorScheme.error)
            thumbnail != null -> Text("Could not decode thumbnail. Capture again.",
                color = MaterialTheme.colorScheme.error)
            else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Waiting for team logos and the Start graphic...",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}

@Composable
fun YouTubePreviewStatusDialog(
    connected: Boolean,
    busy: Boolean,
    liveRequested: Boolean,
    error: String?,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onStopLocally: () -> Unit,
    onEndBroadcast: () -> Unit
) {
    StudioDialog(onDismissRequest = onClose, fillHeight = false,
        title = if (liveRequested) "YouTube Broadcast" else "Preparing Preview",
        actions = {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onStopLocally, enabled = !liveRequested || !busy) {
                    Text("Stop Locally")
                }
                if (!liveRequested && !busy && connected) {
                    Button(onClick = onRetry) { Text("Retry Preview") }
                }
                if (liveRequested && !connected && !busy) {
                    Button(onClick = onEndBroadcast) { Text("End YouTube Broadcast") }
                }
            }
        }
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (busy || (!connected && !liveRequested && error == null)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text(when {
                liveRequested -> "Go-live requested. Verify broadcast status in YouTube Studio."
                !connected -> "Connecting to YouTube. You are not live."
                else -> "Preparing the YouTube private preview. You are not live."
            }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
