package com.example.dutch_ice_hockey_streamer.submenus

import android.hardware.camera2.CameraAccessException
import android.os.Build
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.BuildConfig
import com.example.dutch_ice_hockey_streamer.CameraApiReport
import com.example.dutch_ice_hockey_streamer.CameraSensorReport
import com.example.dutch_ice_hockey_streamer.R
import com.example.dutch_ice_hockey_streamer.readCameraApiReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var report by remember { mutableStateOf<CameraApiReport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context) {
        try {
            report = withContext(Dispatchers.IO) { readCameraApiReport(context) }
        } catch (e: CameraAccessException) {
            Log.e("AboutScreen", "Unable to query camera API", e)
            error = e.message ?: "Unable to query camera API"
        } catch (e: SecurityException) {
            Log.e("AboutScreen", "Camera permission is required for camera details", e)
            error = "Camera permission is required to read camera details."
        } catch (e: IllegalArgumentException) {
            Log.e("AboutScreen", "Invalid camera API metadata", e)
            error = e.message ?: "Unable to read camera details"
        }
    }

    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("About") },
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
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}")
            Text(stringResource(R.string.about_developers))
            Text("${Build.MANUFACTURER} ${Build.MODEL}")
            Text(
                "Camera details below are read from Android Camera2 characteristics. " +
                    "Android reports sensor IDs and capabilities, not manufacturer marketing names."
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            report?.let { cameraReport ->
                Text("Camera2 public IDs: ${cameraReport.publicCameraIds.joinToString().ifEmpty { "None" }}")
                if (cameraReport.sensors.isEmpty()) {
                    Text("No camera sensors were reported.")
                } else {
                    cameraReport.sensors.forEach { sensor ->
                        CameraSensorCard(sensor)
                    }
                }
            }
            if (report == null && error == null) {
                Text("Reading camera capabilities…")
            }
        }
    }
}

@Composable
private fun CameraSensorCard(sensor: CameraSensorReport) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = if (sensor.parentId == null) {
                    "Camera ${sensor.id} · ${sensor.facing}"
                } else {
                    "Physical camera ${sensor.id} · ${sensor.facing} · parent ${sensor.parentId}"
                },
                style = MaterialTheme.typography.titleMedium
            )
            sensor.error?.let {
                Text("Could not read characteristics: $it", color = MaterialTheme.colorScheme.error)
            }
            SensorValue("Pixel array", sensor.pixelArray)
            SensorValue("Pixel count", sensor.megapixels)
            SensorValue("Maximum-resolution pixel array", sensor.maximumResolutionPixelArray)
            SensorValue("Maximum-resolution pixel count", sensor.maximumResolutionMegapixels)
            SensorValue("Focal length", sensor.focalLengths)
            SensorValue("35 mm equivalent (derived)", sensor.equivalentFocalLengths)
            SensorValue("Maximum digital zoom", sensor.maxDigitalZoom)
            SensorValue("Camera2 capabilities", sensor.capabilities.joinToString().ifEmpty { "Not reported" })
            SensorValue(
                "SurfaceTexture output sizes",
                sensor.videoOutputSizes.joinToString().ifEmpty { "Not reported" }
            )
            SensorValue(
                "Maximum-resolution JPEG sizes",
                sensor.maximumResolutionJpegSizes.joinToString().ifEmpty { "Not reported" }
            )
        }
    }
}

@Composable
private fun SensorValue(label: String, value: String?) {
    if (value != null) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text("$label: ", style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
