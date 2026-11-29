package com.example.dutch_ice_hockey_streamer.submenus

import android.content.ActivityNotFoundException
import android.net.Uri
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.MusicPlayer
import com.example.dutch_ice_hockey_streamer.StreamingViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicSettingsScreen(
    viewModel: StreamingViewModel,
    onBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()
    val saving by viewModel.musicFolderSaving.collectAsState()
    val saveError by viewModel.musicFolderError.collectAsState()
    val musicState by viewModel.musicState.collectAsState()
    var pickerError by remember { mutableStateOf<String?>(null) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) viewModel.updateMusicFolder(it)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Music Player") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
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
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Music folder", style = MaterialTheme.typography.titleMedium)
            Text(settings.musicFolderName, style = MaterialTheme.typography.bodyLarge)
            Text(
                "Audio files in this folder and its subfolders play in a shuffled loop while the microphone is muted. Changing the folder replaces the current playlist.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("Music playback level: 80%", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Local playback uses Bluetooth headphones when connected, otherwise the phone speaker. USB microphone outputs are never used.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                enabled = !saving,
                onClick = {
                    pickerError = null
                    try {
                        folderPicker.launch(
                            settings.musicFolderUri.takeIf(String::isNotEmpty)?.let(Uri::parse)
                        )
                    } catch (e: ActivityNotFoundException) {
                        Log.w("MusicPlayer", "No folder picker is available", e)
                        pickerError = "No folder picker is available on this device."
                    }
                }
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Choose folder")
            }
            if (settings.musicFolderUri.isNotEmpty()) {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        pickerError = null
                        viewModel.updateMusicFolder(null)
                    }
                ) {
                    Text("Use default folder (${MusicPlayer.MUSIC_RELATIVE_PATH})")
                }
            }
            if (saving) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            val error = pickerError ?: saveError ?: musicState.error
            if (error != null) {
                Text(error, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
