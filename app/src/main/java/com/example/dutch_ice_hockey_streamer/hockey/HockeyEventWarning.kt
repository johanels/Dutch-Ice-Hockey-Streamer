package com.example.dutch_ice_hockey_streamer.hockey

import com.example.dutch_ice_hockey_streamer.ui.StudioConfirmationDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Composable
internal fun HockeyEventWarning(warning: String?) {
    HockeyWarning(warning, "EVENTS STALE", "HockeyData events")
}

@Composable
internal fun HockeyRecoveryWarning(warning: String?) {
    HockeyWarning(warning, "GAME NOT RESTORED", "Hockey session")
}

@Composable
internal fun HockeySaveWarning(warning: String?, onRetry: () -> Unit) {
    HockeyWarning(warning, "NOT SAVED", "Hockey session", onRetry)
}

@Composable
private fun HockeyWarning(warning: String?, label: String, title: String, onRetry: (() -> Unit)? = null) {
    if (warning == null) return
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = true }) {
        Text(label, color = Color(0xFFFFC14D), fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
    if (expanded) {
        StudioConfirmationDialog(
            onDismissRequest = { expanded = false },
            title = { Text(title) },
            text = { Text(warning) },
            confirmButton = {
                if (onRetry != null) {
                    TextButton(onClick = { expanded = false; onRetry() }) { Text("Retry save") }
                } else {
                    TextButton(onClick = { expanded = false }) { Text("OK") }
                }
            },
            dismissButton = if (onRetry != null) {
                { TextButton(onClick = { expanded = false }) { Text("Close") } }
            } else null
        )
    }
}
