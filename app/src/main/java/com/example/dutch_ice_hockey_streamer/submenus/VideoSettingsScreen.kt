package com.example.dutch_ice_hockey_streamer.submenus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.StreamingViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoSettingsScreen(
    viewModel: StreamingViewModel,
    onBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()
    val capabilities by viewModel.videoCapabilities.collectAsState()
    val probeRunning by viewModel.videoProbeRunning.collectAsState()
    val probeResult by viewModel.videoProbeResult.collectAsState()
    BackHandler(enabled = probeRunning) { viewModel.cancelVideoFrameRateCheck() }
    DisposableEffect(viewModel) {
        onDispose { viewModel.cancelVideoFrameRateCheck() }
    }

    fun saveVideoSettings(
        focus: String = settings.focusMode,
        wb: String = settings.whiteBalance,
        flicker: String = settings.antiFlicker,
        exposure: Int = settings.exposureCompensation,
        encoder: String = settings.encoderParameters,
        eis: Boolean = settings.electronicImageStabilization,
        ois: Boolean = settings.opticalImageStabilization
    ) {
        viewModel.updateVideoSettings(focus, wb, flicker, exposure, encoder, eis, ois)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Video Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !probeRunning) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            capabilities.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            VideoOptionPicker("Resolution", capabilities.resolutions, settings.videoSize) {
                viewModel.updateVideoSize(it)
            }
            VideoOptionPicker(
                "Framerate (fps)",
                capabilities.frameRates[settings.videoSize].orEmpty().map { "${it}fps" },
                "${settings.framerate}fps"
            ) { viewModel.updateFramerate(it.removeSuffix("fps").toInt()) }
            val unverified = capabilities.unverifiedFrameRates[settings.videoSize].orEmpty()
            if (unverified.isNotEmpty()) {
                Text("Additional frame rates require a capture check before they can be selected.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    unverified.forEach { fps ->
                        OutlinedButton(
                            onClick = { viewModel.checkVideoFrameRate(settings.videoSize, fps) },
                            enabled = !probeRunning
                        ) { Text("Check ${fps}fps", softWrap = false, maxLines = 1) }
                    }
                }
            }
            if (probeRunning) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            probeResult?.let { Text(it) }
            VideoOptionPicker("Focus Mode", capabilities.focusModes, settings.focusMode) {
                saveVideoSettings(focus = it)
            }
            VideoOptionPicker("White Balance", capabilities.whiteBalances, settings.whiteBalance) {
                saveVideoSettings(wb = it)
            }
            VideoOptionPicker("Anti Flicker", capabilities.antiFlickerModes, settings.antiFlicker) {
                saveVideoSettings(flicker = it)
            }
            if (settings.framerate >= 60 && settings.antiFlicker == "50Hz") {
                Text("50Hz anti-flicker may reduce the delivered frame rate on some devices.")
            }

            capabilities.exposureRange?.let { range ->
                var exposure by remember(settings.exposureCompensation) {
                    mutableFloatStateOf(settings.exposureCompensation.toFloat())
                }
                Text("Exposure Compensation: ${exposure.roundToInt()}", style = MaterialTheme.typography.titleMedium)
                Slider(
                    value = exposure,
                    onValueChange = { exposure = it },
                    onValueChangeFinished = { saveVideoSettings(exposure = exposure.roundToInt()) },
                    valueRange = range.first.toFloat()..range.last.toFloat(),
                    steps = range.last - range.first - 1
                )
            }
            VideoOptionPicker(
                "Encoder", capabilities.encoderProfiles(settings.videoSize, settings.framerate),
                settings.encoderParameters
            ) { saveVideoSettings(encoder = it) }
            if (capabilities.eis) {
                Text("Electronic Image Stabilization (EIS)", style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = settings.electronicImageStabilization,
                    onCheckedChange = { saveVideoSettings(eis = it) }
                )
            }
            if (capabilities.ois) {
                Text("Optical Image Stabilization (OIS)", style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = settings.opticalImageStabilization,
                    onCheckedChange = { saveVideoSettings(ois = it) }
                )
            }
        }
    }
}

@Composable
private fun VideoOptionPicker(
    title: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    if (options.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { option ->
                FilterChip(
                    selected = selected == option,
                    onClick = { onSelect(option) },
                    label = { Text(option, softWrap = false, maxLines = 1) }
                )
            }
        }
    }
}
