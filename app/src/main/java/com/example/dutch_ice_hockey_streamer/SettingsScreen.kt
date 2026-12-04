package com.example.dutch_ice_hockey_streamer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: StreamingViewModel,
    onBack: () -> Unit,
    onNavigateSubmenu: (String) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SettingsCategoryItem(
                    title = "Setup wizard",
                    subtitle = "YouTube, HockeyData, and broadcaster branding",
                    icon = Icons.Default.Checklist,
                    onClick = { onNavigateSubmenu("onboarding") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "YouTube",
                    subtitle = "Connect or change channel; choose YouTube or manual RTMP",
                    icon = Icons.Default.VideoLibrary,
                    onClick = { onNavigateSubmenu("youtube") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "Connections",
                    subtitle = "RTMP servers, URLs, and stream keys",
                    icon = Icons.Default.Wifi,
                    onClick = { onNavigateSubmenu("connections") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "Video",
                    subtitle = "Resolution, FPS, focus, WB, exposure, and stabilization",
                    icon = Icons.Default.Videocam,
                    onClick = { onNavigateSubmenu("video") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "Audio",
                    subtitle = "Audio source, channels, bitrate, gain, AEC, NS, WN",
                    icon = Icons.Default.Mic,
                    onClick = { onNavigateSubmenu("audio") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "Music Player",
                    subtitle = "Choose the folder for background music",
                    icon = Icons.Default.MusicNote,
                    onClick = { onNavigateSubmenu("music") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "Recording",
                    subtitle = "Record stream, split sections, duration, snapshots",
                    icon = Icons.Default.FiberSmartRecord,
                    onClick = { onNavigateSubmenu("recording") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "Overlays",
                    subtitle = "Social Stream Ninja, website URL, and layering levels",
                    icon = Icons.Default.Layers,
                    onClick = { onNavigateSubmenu("overlays") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "HockeyData API",
                    subtitle = "HockeyData credentials and game browsing",
                    icon = Icons.Default.SportsHockey,
                    onClick = { onNavigateSubmenu("hockey") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "Game logs",
                    subtitle = "Export timestamped diagnostics for the last 10 games",
                    icon = Icons.Default.Description,
                    onClick = { onNavigateSubmenu("logs") }
                )
            }
            item {
                SettingsCategoryItem(
                    title = "About",
                    subtitle = "App details and camera hardware reported by Android",
                    icon = Icons.Default.Info,
                    onClick = { onNavigateSubmenu("about") }
                )
            }
        }
    }
}

@Composable
fun SettingsCategoryItem(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
