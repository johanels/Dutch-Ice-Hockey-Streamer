package com.example.dutch_ice_hockey_streamer.submenus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.StreamingViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingSettingsScreen(
    viewModel: StreamingViewModel,
    onBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()

    var splitStream by remember(settings.splitStream) { mutableStateOf(settings.splitStream) }
    var sectionDuration by remember(settings.sectionDurationMinutes) { mutableIntStateOf(settings.sectionDurationMinutes) }
    var snapshotFormat by remember(settings.snapshotFormat) { mutableStateOf(settings.snapshotFormat) }
    var snapshotQuality by remember(settings.snapshotQuality) { mutableFloatStateOf(settings.snapshotQuality.toFloat()) }

    fun saveChanges() {
        viewModel.updateRecordingSettings(
            split = splitStream,
            duration = sectionDuration,
            format = snapshotFormat,
            quality = snapshotQuality.roundToInt()
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Recording & Snapshot") },
                navigationIcon = {
                    IconButton(onClick = {
                        saveChanges()
                        onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Split Recording Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Split Recording", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Start a new file every section while recording",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = splitStream, onCheckedChange = { splitStream = it; saveChanges() })
            }

            // Section Duration Minutes
            if (splitStream) {
                Text("Section Duration (Minutes)", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 10, 15, 30, 60).forEach { mins ->
                        FilterChip(
                            selected = sectionDuration == mins,
                            onClick = { sectionDuration = mins; saveChanges() },
                            label = { Text("$mins min") }
                        )
                    }
                }
            }

            // Snapshot Format
            Text("Snapshot Format", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("JPEG", "PNG").forEach { fmt ->
                    FilterChip(
                        selected = snapshotFormat == fmt,
                        onClick = { snapshotFormat = fmt; saveChanges() },
                        label = { Text(fmt) }
                    )
                }
            }

            // Snapshot Quality
            Text("Snapshot Quality: ${snapshotQuality.roundToInt()}%", style = MaterialTheme.typography.titleMedium)
            Slider(
                value = snapshotQuality,
                onValueChange = { snapshotQuality = it; saveChanges() },
                valueRange = 50f..100f,
                steps = 10
            )
        }
    }
}
