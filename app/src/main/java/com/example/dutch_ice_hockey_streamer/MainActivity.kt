package com.example.dutch_ice_hockey_streamer

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.logging.AppLog
import com.example.dutch_ice_hockey_streamer.logging.LogsScreen
import androidx.core.content.ContextCompat
import com.example.dutch_ice_hockey_streamer.MainPreviewScreen
import com.example.dutch_ice_hockey_streamer.SettingsScreen
import com.example.dutch_ice_hockey_streamer.StreamingViewModel
import com.example.dutch_ice_hockey_streamer.submenus.*
import com.example.dutch_ice_hockey_streamer.ui.theme.WhoElsStreamerTheme

class MainActivity : ComponentActivity() {
    private val viewModel: StreamingViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        AppLog.i("Permissions", "Permission results=$grants")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.i("Activity", "MainActivity created restored=${savedInstanceState != null}")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (!hasRequiredPermissions()) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.READ_MEDIA_AUDIO
                )
            )
        }

        // Overlay windows on their virtual display are only accepted with an application token, and
        // the token exists as soon as the first layout has added the window.
        window.decorView.post { viewModel.setOverlayWindowToken(window.attributes.token) }

        setContent {
            WhoElsStreamerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    var currentScreen by rememberSaveable { mutableStateOf("preview") }
                    var lastBackPress by rememberSaveable { mutableLongStateOf(0L) }
                    val context = LocalContext.current
                    val activity = this@MainActivity

                    BackHandler {
                        when (currentScreen) {
                            "connections", "video", "audio", "music", "recording", "overlays", "about", "hockey", "logs" -> {
                                currentScreen = "settings"
                                lastBackPress = 0L
                            }
                            "settings" -> {
                                currentScreen = "preview"
                                lastBackPress = 0L
                            }
                            "preview" -> {
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastBackPress <= BACK_PRESS_CONFIRMATION_WINDOW_MS) {
                                    activity.finish()
                                } else {
                                    lastBackPress = now
                                    Toast.makeText(
                                        context,
                                        "Press back again to exit",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }

                    LaunchedEffect(currentScreen) {
                        AppLog.i("Navigation", "Screen=$currentScreen")
                        requestedOrientation = if (currentScreen == "preview") {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                        }
                    }

                    val logWarning by AppLog.warning.collectAsState()
                    Column(Modifier.fillMaxSize()) {
                        logWarning?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp))
                        }
                        when (currentScreen) {
                            "preview" -> MainPreviewScreen(
                                viewModel = viewModel,
                                onNavigateSettings = { currentScreen = "settings" }
                            )
                            "settings" -> SettingsScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "preview" },
                                onNavigateSubmenu = { submenu -> currentScreen = submenu }
                            )
                            "connections" -> ConnectionsScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "settings" }
                            )
                            "video" -> VideoSettingsScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "settings" }
                            )
                            "audio" -> AudioSettingsScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "settings" }
                            )
                            "recording" -> RecordingSettingsScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "settings" }
                            )
                            "music" -> MusicSettingsScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "settings" }
                            )
                            "overlays" -> OverlaysSettingsScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "settings" }
                            )
                            "hockey" -> HockeySettingsScreen(onBack = { currentScreen = "settings" })
                            "logs" -> LogsScreen(onBack = { currentScreen = "settings" })
                            "about" -> AboutScreen(
                                onBack = { currentScreen = "settings" }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppLog.i("Activity", "MainActivity started")
    }

    override fun onStop() {
        AppLog.i("Activity", "MainActivity stopped")
        super.onStop()
    }

    override fun onDestroy() {
        AppLog.i("Activity", "MainActivity destroyed finishing=$isFinishing")
        super.onDestroy()
    }

    private companion object {
        const val BACK_PRESS_CONFIRMATION_WINDOW_MS = 2_000L
    }

    private fun hasRequiredPermissions(): Boolean {
        val cameraGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val audioGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val musicGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_MEDIA_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        return cameraGranted && audioGranted && musicGranted
    }
}
