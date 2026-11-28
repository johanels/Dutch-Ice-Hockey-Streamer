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
fun AudioSettingsScreen(
    viewModel: StreamingViewModel,
    onBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()

    var audioChannels by remember(settings.audioChannels) { mutableStateOf(settings.audioChannels) }
    var audioBitrate by remember(settings.audioBitrate) { mutableIntStateOf(settings.audioBitrate) }
    var audioSampleRate by remember(settings.audioSampleRate) { mutableIntStateOf(settings.audioSampleRate) }
    var inputGain by remember(settings.inputGain) { mutableFloatStateOf(settings.inputGain) }
    var aec by remember(settings.acousticEchoCanceler) { mutableStateOf(settings.acousticEchoCanceler) }
    var ns by remember(settings.noiseSuppressor) { mutableStateOf(settings.noiseSuppressor) }
    var wn by remember(settings.windRemover) { mutableStateOf(settings.windRemover) }

    fun saveChanges() {
        viewModel.updateAudioSettings(
            source = "Camcorder",
            channels = audioChannels,
            bitrate = audioBitrate,
            sampleRate = audioSampleRate,
            gain = inputGain,
            aec = aec,
            ns = ns,
            wn = wn
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Audio Settings") },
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
            Text("Audio Source", style = MaterialTheme.typography.titleMedium)
            Text("External microphone when connected; otherwise phone microphones")
            Text(
                "USB, wired, and supported Bluetooth microphones take priority automatically. Without an external microphone, camcorder capture requests rear-facing phone pickup. The icon below the audio meter shows the actual input; rear pickup depends on hardware support.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Audio Channels
            Text("Audio Channels", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Mono", "Stereo").forEach { ch ->
                    FilterChip(
                        selected = audioChannels == ch,
                        onClick = { audioChannels = ch; saveChanges() },
                        label = { Text(ch) }
                    )
                }
            }

            // Audio Bitrate
            Text("Audio Bitrate", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(64, 128, 192, 320).forEach { br ->
                    FilterChip(
                        selected = audioBitrate == br,
                        onClick = { audioBitrate = br; saveChanges() },
                        label = { Text("$br kbps") }
                    )
                }
            }

            // Audio Sample Rate
            Text("Audio Sample Rate", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(22050, 44100, 48000).forEach { sr ->
                    FilterChip(
                        selected = audioSampleRate == sr,
                        onClick = { audioSampleRate = sr; saveChanges() },
                        label = { Text("$sr Hz") }
                    )
                }
            }

            // Input Gain (-40dB to +10dB)
            Text("Input Gain: ${inputGain.roundToInt()} dB", style = MaterialTheme.typography.titleMedium)
            Slider(
                value = inputGain,
                onValueChange = { inputGain = it; saveChanges() },
                valueRange = -40f..10f,
                steps = 50
            )

            // AEC Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Acoustic Echo Canceler (AEC)", style = MaterialTheme.typography.bodyLarge)
                Switch(checked = aec, onCheckedChange = { aec = it; saveChanges() })
            }

            // Noise Suppressor (NS) Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Noise Suppressor (NS)", style = MaterialTheme.typography.bodyLarge)
                Switch(checked = ns, onCheckedChange = { ns = it; saveChanges() })
            }

            // Wind Remover (WN) Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Wind Remover (WN)", style = MaterialTheme.typography.bodyLarge)
                Switch(checked = wn, onCheckedChange = { wn = it; saveChanges() })
            }
        }
    }
}
