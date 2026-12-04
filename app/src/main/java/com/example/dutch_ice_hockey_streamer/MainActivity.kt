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
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import com.example.dutch_ice_hockey_streamer.youtube.ResumeBroadcastDialog
import com.example.dutch_ice_hockey_streamer.ui.StudioConfirmationDialog
import com.example.dutch_ice_hockey_streamer.ui.StudioDialog
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryViewModel
import kotlinx.coroutines.launch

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
                    val connected by viewModel.isStreaming.collectAsState()
                    val reconnecting by viewModel.isReconnecting.collectAsState()
                    var confirmGoLive by remember { mutableStateOf(false) }
                    var confirmLocalStop by remember { mutableStateOf(false) }
                    var confirmFinishDisconnected by remember { mutableStateOf(false) }
                    var confirmForgetRecovery by remember { mutableStateOf(false) }
                    var thumbnailCaptureRequest by rememberSaveable { mutableIntStateOf(0) }
                    var thumbnail by remember { mutableStateOf<Pair<ByteArray, String>?>(null) }
                    var thumbnailError by remember { mutableStateOf<String?>(null) }
                    val authorizeYouTube = rememberYouTubeAuthorization(setup)
                    val refreshYouTube = rememberSilentYouTubeAuthorization(setup)
                    val refreshYouTubeRecovery = rememberSilentYouTubeAuthorization(setup, loadScheduled = false)
                    LaunchedEffect(connected, setupState.activeBroadcast?.id) {
                        if (connected && setupState.activeBroadcast != null && !setupState.liveRequested) {
                            setup.startYouTubePreview()
                        } else if (!connected) {
                            setup.cancelYouTubePreview()
                        }
                    }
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
                                if (!setupState.busy) {
                                    setup.clearBroadcast()
                                    currentScreen = "preview"
                                }
                            }
                            "youtubeForStream" -> if (!setupState.busy) currentScreen = "youtubeBroadcast"
                            "youtubeRecovery" -> if (!setupState.busy) currentScreen = "preview"
                            "youtubeRecoverySettings" -> if (!setupState.busy) currentScreen = "youtubeRecovery"
                            "selectStreamGame" -> currentScreen = "preview"
                            "streamThumbnail" -> currentScreen = "preview"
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
                        requestedOrientation = if (currentScreen in listOf("preview", "youtubeBroadcast", "youtubeRecovery", "selectStreamGame", "streamThumbnail")) {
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
                            "preview", "youtubeBroadcast", "youtubeRecovery", "selectStreamGame", "streamThumbnail" -> PreviewPermissionGate(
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
                                            if (setup.state.value.activeBroadcast != null &&
                                                !viewModel.isStreaming.value && viewModel.isStreamConnecting.value) {
                                                confirmFinishDisconnected = true
                                            } else if (setup.state.value.progress.recovery != null &&
                                                !viewModel.isStreaming.value && !viewModel.isStreamConnecting.value) {
                                                currentScreen = "youtubeRecovery"
                                            } else if (setup.state.value.progress.useYouTube &&
                                                !viewModel.isStreaming.value && !viewModel.isStreamConnecting.value) {
                                                setup.clearBroadcast()
                                                currentScreen = "selectStreamGame"
                                            } else {
                                                viewModel.toggleStreaming()
                                                if (!viewModel.isStreaming.value && !viewModel.isStreamConnecting.value &&
                                                    !setup.state.value.liveRequested) setup.forgetActiveBroadcast()
                                            }
                                        },
                                        onStopStreaming = {
                                            setup.cancelYouTubePreview()
                                            if (setup.state.value.busy && setup.state.value.activeBroadcast != null) {
                                                Toast.makeText(context, "Wait for the YouTube request to finish.", Toast.LENGTH_LONG).show()
                                            } else if (setup.state.value.activeBroadcast == null) {
                                                viewModel.stopStreamingAndRecording()
                                            } else if (!setup.state.value.liveRequested) {
                                                viewModel.stopStreamingAndRecording()
                                                setup.forgetActiveBroadcast()
                                            } else {
                                                setup.finishActiveBroadcast { viewModel.stopStreamingAndRecording() }
                                            }
                                        },
                                        thumbnailCaptureRequest = thumbnailCaptureRequest,
                                        onThumbnailCaptured = { bytes, mime ->
                                        thumbnail = bytes to mime
                                        thumbnailError = null
                                        thumbnailCaptureRequest = 0
                                        },
                                        onThumbnailCaptureFailed = {
                                        thumbnailError = it
                                        thumbnailCaptureRequest = 0
                                        }
                                    )
                                    if (currentScreen == "preview" && setupState.activeBroadcast != null) {
                                        Surface(Modifier.align(Alignment.TopCenter).padding(8.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                            Column(Modifier.padding(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(if (setupState.liveRequested)
                                                    "Go-live requested. Verify broadcast status in YouTube Studio."
                                                else if (setupState.previewReady) "YouTube private preview ready; not live"
                                                else "Preparing YouTube private preview; not live")
                                                if (reconnecting) Text("Connection lost. Retrying YouTube…")
                                                setupState.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                                if (setupState.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                                                if (!setupState.liveRequested) Button(
                                                    enabled = connected && setupState.previewReady && !setupState.busy,
                                                    onClick = { confirmGoLive = true }
                                                ) { Text("Go live and record") }
                                                if (connected && !setupState.liveRequested &&
                                                    !setupState.previewReady && !setupState.busy) {
                                                    TextButton(onClick = { setup.startYouTubePreview() }) {
                                                        Text("Retry YouTube preview")
                                                    }
                                                }
                                                if (!connected && setupState.liveRequested && !setupState.busy) {
                                                    TextButton(onClick = { confirmFinishDisconnected = true }) {
                                                        Text("End YouTube broadcast")
                                                    }
                                                }
                                                if (setupState.error != null && !setupState.busy) {
                                                    TextButton(onClick = { confirmLocalStop = true }) {
                                                        Text("Stop video and recording locally")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (confirmGoLive) {
                                        StudioConfirmationDialog(
                                            onDismissRequest = { confirmGoLive = false },
                                            title = { Text("Go live on YouTube?") },
                                            text = { Text("Start local recording and make this broadcast live for its selected audience.") },
                                            confirmButton = { Button(onClick = {
                                                confirmGoLive = false
                                                setup.goLive(viewModel::startRecordingForGoLive, viewModel::onYouTubeLiveRequested)
                                            }) { Text("Go live and record") } },
                                            dismissButton = { TextButton(onClick = { confirmGoLive = false }) { Text("Cancel") } }
                                        )
                                    }
                                    if (confirmLocalStop) {
                                        StudioConfirmationDialog(
                                            onDismissRequest = { confirmLocalStop = false },
                                            title = { Text("Stop locally?") },
                                            text = { Text("This stops video and recording on this device. It does not end the YouTube broadcast. Check and end it in YouTube Studio.") },
                                            confirmButton = { Button(onClick = {
                                                confirmLocalStop = false
                                                viewModel.stopStreamingAndRecording()
                                            }) { Text("Stop locally") } },
                                            dismissButton = { TextButton(onClick = { confirmLocalStop = false }) { Text("Cancel") } }
                                        )
                                    }
                                    if (confirmFinishDisconnected) {
                                        StudioConfirmationDialog(
                                            onDismissRequest = { confirmFinishDisconnected = false },
                                            title = { Text("End YouTube broadcast?") },
                                            text = { Text("The video connection is not active. End the broadcast on YouTube and stop any local recording?") },
                                            confirmButton = { Button(onClick = {
                                                confirmFinishDisconnected = false
                                                if (setup.state.value.liveRequested) {
                                                    setup.finishActiveBroadcast { viewModel.stopStreamingAndRecording() }
                                                } else {
                                                    viewModel.stopStreamingAndRecording()
                                                    setup.forgetActiveBroadcast()
                                                }
                                            }) { Text("End broadcast") } },
                                            dismissButton = { TextButton(onClick = { confirmFinishDisconnected = false }) { Text("Cancel") } }
                                        )
                                    }
                                    if (currentScreen == "selectStreamGame") {
                                        val hockey: HockeyDiscoveryViewModel =
                                            androidx.lifecycle.viewmodel.compose.viewModel()
                                        val hockeyState by hockey.state.collectAsState()
                                        val scope = rememberCoroutineScope()
                                        var requested by remember { mutableStateOf(false) }
                                        var selecting by remember { mutableStateOf(false) }
                                        LaunchedEffect(hockeyState.loading, hockeyState.preference, hockeyState.credentialsReady) {
                                            if (!requested && !hockeyState.loading) {
                                                requested = true
                                                if (hockeyState.preference != null && hockeyState.credentialsReady) {
                                                    hockey.openPreferredSchedule()
                                                }
                                            }
                                        }
                                        StreamGameDialog(
                                            state = hockeyState,
                                            selecting = selecting,
                                            onSelect = { game ->
                                                selecting = true
                                                scope.launch {
                                                    try {
                                                        if (hockey.selectStreamGame(game)) {
                                                            thumbnail = null
                                                            thumbnailError = null
                                                            hockey.selectGraphic(
                                                                com.example.dutch_ice_hockey_streamer.hockey.HockeyGraphic.START)
                                                            currentScreen = "streamThumbnail"
                                                        }
                                                    } finally {
                                                        selecting = false
                                                    }
                                                }
                                            },
                                            onRetry = hockey::openPreferredSchedule,
                                            onSettings = { currentScreen = "hockeyForStream" },
                                            onCancel = { currentScreen = "preview" }
                                        )
                                    }
                                    if (currentScreen == "youtubeBroadcast") {
                                        StudioDialog(
                                            onDismissRequest = {
                                                if (!setupState.busy) { setup.clearBroadcast(); currentScreen = "preview" }
                                            },
                                            busy = setupState.busy,
                                            heading = {
                                                OutlinedButton(enabled = !setupState.busy,
                                                    onClick = { setup.clearBroadcast(); currentScreen = "youtubeForStream" }) {
                                                    Text("YouTube Settings")
                                                }
                                            }
                                        ) {
                                                val hockey: HockeyDiscoveryViewModel =
                                                    androidx.lifecycle.viewmodel.compose.viewModel()
                                                val hockeyState by hockey.state.collectAsState()
                                                YouTubeBroadcastScreen(setup, refreshYouTube,
                                                    onSettings = { setup.clearBroadcast(); currentScreen = "youtubeForStream" },
                                                    onBack = { setup.clearBroadcast(); currentScreen = "preview" },
                                                    onStart = { destination ->
                                                        currentScreen = "preview"
                                                        if (!viewModel.startYouTubeStream(destination)) return@YouTubeBroadcastScreen
                                                        thumbnail = null
                                                    },
                                                    thumbnail = thumbnail,
                                                    gameDetails = hockeyState.broadcastDetails(),
                                                    showHeader = false)
                                        }
                                    }
                                    if (currentScreen == "streamThumbnail") {
                                        LaunchedEffect(currentScreen) {
                                            kotlinx.coroutines.delay(600)
                                            thumbnailCaptureRequest++
                                        }
                                        StudioConfirmationDialog(
                                            onDismissRequest = { currentScreen = "preview" },
                                            title = { Text("YouTube thumbnail") },
                                            text = {
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    when {
                                                        thumbnail != null -> {
                                                            val preview = remember(thumbnail) {
                                                                BitmapFactory.decodeByteArray(thumbnail!!.first, 0, thumbnail!!.first.size)
                                                                    .asImageBitmap()
                                                            }
                                                            Image(preview, "Start overlay thumbnail",
                                                                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                                                                contentScale = ContentScale.Crop)
                                                        }
                                                        thumbnailError != null -> Text(
                                                            "Could not capture thumbnail: $thumbnailError",
                                                            color = MaterialTheme.colorScheme.error)
                                                        else -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                                    }
                                                    TextButton(onClick = {
                                                        thumbnail = null
                                                        thumbnailError = null
                                                        thumbnailCaptureRequest++
                                                    }) { Text("Capture again") }
                                                }
                                            },
                                            confirmButton = {
                                                Button(enabled = thumbnail != null,
                                                    onClick = { currentScreen = "youtubeBroadcast" }) {
                                                    Text("Use thumbnail")
                                                }
                                            },
                                            dismissButton = {
                                                TextButton(onClick = { currentScreen = "preview" }) { Text("Close") }
                                            })
                                    }
                                    if (currentScreen == "youtubeRecovery") {
                                        LaunchedEffect(Unit) { refreshYouTubeRecovery() }
                                        val hockey: HockeyDiscoveryViewModel =
                                            androidx.lifecycle.viewmodel.compose.viewModel()
                                        val hockeyState by hockey.state.collectAsState()
                                        ResumeBroadcastDialog(
                                            game = hockeyState.prepared?.game,
                                            busy = setupState.busy,
                                            authorized = setupState.authorized,
                                            error = setupState.error,
                                            onSettings = { currentScreen = "youtubeRecoverySettings" },
                                            onForget = { confirmForgetRecovery = true },
                                            onResume = {
                                                setup.resumeBroadcast { destination, live ->
                                                    val started = viewModel.startYouTubeStream(destination)
                                                    if (!started) return@resumeBroadcast false
                                                    val recordingError = if (live) viewModel.startRecordingForResume() else null
                                                    if (recordingError != null) {
                                                        viewModel.stopStreamingAndRecording()
                                                        Toast.makeText(context, "Cannot resume recording: $recordingError", Toast.LENGTH_LONG).show()
                                                        false
                                                    } else {
                                                        if (live) viewModel.onYouTubeBroadcastResumed()
                                                        currentScreen = "preview"
                                                        true
                                                    }
                                                }
                                            },
                                            onCancel = { currentScreen = "preview" }
                                        )
                                    }
                                    if (confirmForgetRecovery) {
                                        StudioConfirmationDialog(
                                            onDismissRequest = { confirmForgetRecovery = false },
                                            title = { Text("Forget saved broadcast?") },
                                            text = { Text("This does not end the broadcast on YouTube. Check YouTube Studio first.") },
                                            confirmButton = { TextButton(onClick = {
                                                confirmForgetRecovery = false
                                                setup.forgetActiveBroadcast { currentScreen = "preview" }
                                            }) { Text("Forget") } },
                                            dismissButton = { TextButton(onClick = { confirmForgetRecovery = false }) { Text("Cancel") } }
                                        )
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
                            "youtube", "youtubeForStream", "youtubeRecoverySettings" -> Column(Modifier.fillMaxSize()
                                .safeDrawingPadding().imePadding()
                                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                                .padding(16.dp)) {
                                TextButton(enabled = !setupState.busy,
                                    onClick = { currentScreen = when (currentScreen) {
                                        "youtubeForStream" -> "youtubeBroadcast"
                                        "youtubeRecoverySettings" -> "youtubeRecovery"
                                        else -> "settings"
                                    } }) {
                                    Text(if (currentScreen != "youtube") "Back to broadcast" else "Back to Settings")
                                }
                                if (setupState.busy) LinearProgressIndicator()
                                setupState.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                YouTubeAccountFields(setup, authorizeYouTube)
                                YouTubeAudienceSettings(setup)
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
