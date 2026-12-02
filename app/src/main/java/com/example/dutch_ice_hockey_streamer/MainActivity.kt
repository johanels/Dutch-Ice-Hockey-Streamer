package com.example.dutch_ice_hockey_streamer

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.verticalScroll
import com.example.dutch_ice_hockey_streamer.logging.AppLog
import com.example.dutch_ice_hockey_streamer.logging.LogsScreen
import androidx.core.content.ContextCompat
import com.example.dutch_ice_hockey_streamer.MainPreviewScreen
import com.example.dutch_ice_hockey_streamer.SettingsScreen
import com.example.dutch_ice_hockey_streamer.StreamingViewModel
import com.example.dutch_ice_hockey_streamer.submenus.*
import com.example.dutch_ice_hockey_streamer.ui.theme.WhoElsStreamerTheme
import com.example.dutch_ice_hockey_streamer.onboarding.*
import com.example.dutch_ice_hockey_streamer.youtube.broadcastDetails
import com.example.dutch_ice_hockey_streamer.youtube.StreamGameDialog
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: StreamingViewModel by viewModels()
    private val setupModel: SetupViewModel by viewModels()
    private var capturePermissions by mutableStateOf(CapturePermissions())

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        AppLog.i("Permissions", "Permission results=$grants")
        refreshCapturePermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshCapturePermissions()
        // Establish upgrade/new-install state before the streaming owner initializes settings.
        val setup = setupModel
        AppLog.i("Activity", "MainActivity created restored=${savedInstanceState != null}")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Overlay windows on their virtual display are only accepted with an application token, and
        // the token exists as soon as the first layout has added the window.
        window.decorView.post { viewModel.setOverlayWindowToken(window.attributes.token) }

        setContent {
            WhoElsStreamerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    var currentScreen by rememberSaveable { mutableStateOf("loading") }
                    var permissionsRequested by rememberSaveable { mutableStateOf(false) }
                    val setupState by setup.state.collectAsState()
                    val authorizeYouTube = rememberYouTubeAuthorization(setup)
                    LaunchedEffect(setupState.loaded) {
                        if (setupState.loaded && currentScreen == "loading") {
                            currentScreen = if (setupState.progress.completed) "preview" else "onboarding"
                        }
                    }
                    var lastBackPress by rememberSaveable { mutableLongStateOf(0L) }
                    val context = LocalContext.current
                    val activity = this@MainActivity

                    BackHandler {
                        when (currentScreen) {
                            "connections", "video", "audio", "music", "recording", "overlays", "about", "hockey", "logs", "youtube" -> {
                                currentScreen = "settings"
                                lastBackPress = 0L
                            }
                            "settings" -> {
                                currentScreen = "preview"
                                lastBackPress = 0L
                            }
                            "youtubeBroadcast" -> {
                                setup.clearBroadcast()
                                currentScreen = "preview"
                            }
                            "selectStreamGame" -> currentScreen = "preview"
                            "hockeyForStream" -> currentScreen = "selectStreamGame"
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
                        requestedOrientation = if (currentScreen in listOf("preview", "youtubeBroadcast", "selectStreamGame")) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                        }
                        if (currentScreen == "preview" && !capturePermissions.granted && !permissionsRequested) {
                            permissionsRequested = true
                            requestCapturePermissions()
                        }
                    }

                    val logWarning by AppLog.warning.collectAsState()
                    Column(Modifier.fillMaxSize()) {
                        logWarning?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp))
                        }
                        when (currentScreen) {
                            "preview", "youtubeBroadcast", "selectStreamGame" -> PreviewPermissionGate(
                                permissions = capturePermissions,
                                onRequest = ::requestCapturePermissions,
                                onOpenSettings = {
                                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", packageName, null)))
                                }
                            ) {
                                Box {
                                    MainPreviewScreen(
                                        viewModel = viewModel,
                                        onNavigateSettings = { currentScreen = "settings" },
                                        onToggleStreaming = {
                                            if (setup.state.value.progress.useYouTube &&
                                                !viewModel.isStreaming.value && !viewModel.isStreamConnecting.value) {
                                                setup.clearBroadcast()
                                                currentScreen = "selectStreamGame"
                                            } else viewModel.toggleStreaming()
                                        }
                                    )
                                    if (currentScreen == "selectStreamGame") {
                                        val hockey: HockeyDiscoveryViewModel =
                                            androidx.lifecycle.viewmodel.compose.viewModel()
                                        val hockeyState by hockey.state.collectAsState()
                                        StreamGameDialog(
                                            state = hockeyState,
                                            onChooseGame = { currentScreen = "hockeyForStream" },
                                            onContinue = { currentScreen = "youtubeBroadcast" },
                                            onCancel = { currentScreen = "preview" }
                                        )
                                    }
                                    if (currentScreen == "youtubeBroadcast") {
                                        androidx.compose.ui.window.Dialog(
                                            onDismissRequest = { setup.clearBroadcast(); currentScreen = "preview" },
                                            properties = androidx.compose.ui.window.DialogProperties(
                                                usePlatformDefaultWidth = false, dismissOnClickOutside = false)
                                        ) {
                                            Surface(Modifier.fillMaxSize()) {
                                                val hockey: HockeyDiscoveryViewModel =
                                                    androidx.lifecycle.viewmodel.compose.viewModel()
                                                val hockeyState by hockey.state.collectAsState()
                                                YouTubeBroadcastScreen(setup, authorizeYouTube,
                                                    onBack = { setup.clearBroadcast(); currentScreen = "preview" },
                                                    onStart = { destination ->
                                                        currentScreen = "preview"
                                                        viewModel.startYouTubeStream(destination)
                                                    },
                                                    gameDetails = hockeyState.broadcastDetails())
                                            }
                                        }
                                    }
                                }
                            }
                            "loading" -> Column(Modifier.padding(24.dp)) {
                                Text("Loading setup…")
                                setupState.error?.let {
                                    Text(it, color = MaterialTheme.colorScheme.error)
                                    Button(onClick = setup::retryLoad) { Text("Retry") }
                                }
                            }
                            "onboarding" -> SetupScreen(
                                model = setup,
                                hockey = androidx.lifecycle.viewmodel.compose.viewModel(),
                                authorize = authorizeYouTube,
                                onDone = { currentScreen = "preview" }
                            )
                            "youtube" -> Column(Modifier.fillMaxSize()
                                .safeDrawingPadding().imePadding()
                                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                                .padding(16.dp)) {
                                TextButton(onClick = { currentScreen = "settings" }) { Text("Back to Settings") }
                                if (setupState.busy) LinearProgressIndicator()
                                setupState.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                YouTubeAccountFields(setup, authorizeYouTube)
                            }
                            "settings" -> SettingsScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "preview" },
                                onNavigateSubmenu = { submenu ->
                                    if (submenu == "onboarding") setup.restart { currentScreen = "onboarding" }
                                    else currentScreen = submenu
                                }
                            )
                            "connections" -> ConnectionsScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "settings" },
                                useYouTube = setupState.progress.useYouTube,
                                onSelectManual = { setup.useYouTube(false) }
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
                            "hockeyForStream" -> HockeySettingsScreen(onBack = { currentScreen = "selectStreamGame" })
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

    override fun onResume() {
        super.onResume()
        refreshCapturePermissions()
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

    private fun refreshCapturePermissions() {
        capturePermissions = CapturePermissions(
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }

    private fun requestCapturePermissions() {
        val missing = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_MEDIA_AUDIO).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) refreshCapturePermissions()
        else permissionLauncher.launch(missing.toTypedArray())
    }
}
