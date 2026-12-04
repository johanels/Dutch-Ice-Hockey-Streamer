package com.example.dutch_ice_hockey_streamer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

data class CapturePermissions(val camera: Boolean = false, val microphone: Boolean = false) {
    val granted: Boolean get() = camera && microphone
}

@Composable
internal fun PreviewPermissionGate(
    permissions: CapturePermissions,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    content: @Composable () -> Unit
) {
    if (permissions.granted) {
        content()
    } else {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Camera preview needs permission", style = MaterialTheme.typography.headlineSmall)
            if (!permissions.camera) Text("Camera access is not granted. Allow it to show the live preview.")
            if (!permissions.microphone) Text("Microphone access is not granted. Allow it for preview audio and broadcasting.")
            Text("No capture has started. If Android no longer shows a permission prompt, enable access in App settings.")
            Button(onClick = onRequest) { Text("Allow camera and microphone") }
            OutlinedButton(onClick = onOpenSettings) { Text("Open App settings") }
        }
    }
}
