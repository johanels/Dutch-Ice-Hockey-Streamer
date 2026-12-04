package com.example.dutch_ice_hockey_streamer

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.util.Range
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.Window
import android.widget.Toast
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.VideoCapture
import androidx.compose.foundation.background
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GeometrySize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import com.example.dutch_ice_hockey_streamer.pipeline.CameraXFrameSource
import com.example.dutch_ice_hockey_streamer.pipeline.CaptureFpsRange
import com.example.dutch_ice_hockey_streamer.pipeline.GpuPipeline
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySource
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec
import com.example.dutch_ice_hockey_streamer.OVERLAY_TYPE_BUILT_IN
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.dutch_ice_hockey_streamer.hockey.HockeyDiscoveryViewModel
import com.example.dutch_ice_hockey_streamer.hockey.HockeyGraphic
import com.example.dutch_ice_hockey_streamer.hockey.HOCKEY_INTERNAL_OVERLAY_ID
import com.example.dutch_ice_hockey_streamer.hockey.hockeyOverlaySelection
import com.example.dutch_ice_hockey_streamer.hockey.HockeySide
import com.example.dutch_ice_hockey_streamer.hockey.overlayPayload
import com.example.dutch_ice_hockey_streamer.hockey.HockeyOperatorDialog
import com.example.dutch_ice_hockey_streamer.hockey.HockeyOperatorDialogs
import com.example.dutch_ice_hockey_streamer.hockey.HockeyEventWarning
import com.example.dutch_ice_hockey_streamer.hockey.HockeyRecoveryWarning
import com.example.dutch_ice_hockey_streamer.hockey.HockeySaveWarning
import com.example.dutch_ice_hockey_streamer.hockey.visibleEventWarning
import com.example.dutch_ice_hockey_streamer.youtube.awaitHockeyThumbnail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private fun formatBitrate(bitrate: Long): String =
    if (bitrate >= 1_000_000) "${"%.1f".format(Locale.US, bitrate / 1_000_000f)} Mbps"
    else "${bitrate / 1_000} kbps"

private fun formatDataSize(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "${"%.1f".format(Locale.US, bytes / 1_000_000_000.0)} GB"
    bytes >= 1_000_000 -> "${"%.1f".format(Locale.US, bytes / 1_000_000.0)} MB"
    bytes >= 1_000 -> "${"%.1f".format(Locale.US, bytes / 1_000.0)} KB"
    else -> "$bytes B"
}

private const val OVERLAY_POLL_TIMING_SCRIPT = """
    (function() {
        var entries = performance.getEntriesByType('resource');
        for (var i = entries.length - 1; i >= 0; i--) {
            var entry = entries[i];
            if ((entry.initiatorType === 'fetch' || entry.initiatorType === 'xmlhttprequest') &&
                /^\/livewire(?:-[^/]*)?\/update$/.test(new URL(entry.name).pathname) &&
                new URL(entry.name).origin === location.origin) {
                return [entry.responseEnd, entry.duration];
            }
        }
        return null;
    })();
"""

private suspend fun awaitCameraProvider(context: android.content.Context): ProcessCameraProvider {
    val future = ProcessCameraProvider.getInstance(context)
    return suspendCancellableCoroutine { continuation ->
        future.addListener({
            try {
                continuation.resume(future.get())
            } catch (e: Exception) {
                continuation.resumeWithException(e)
            }
        }, ContextCompat.getMainExecutor(context))
    }
}

/**
 * Social Stream Ninja pushes chat over a socket instead of polling, so liveness is tracked by
 * watching the theme's message list for appended message nodes.
 */
private const val SOCIAL_STREAM_OBSERVER_SCRIPT = """
    (function() {
        if (window.__wesSsnObserver) { return; }
        var wrapper = document.getElementById('message-list-wrapper');
        if (!wrapper) { return; }
        window.__wesSsnCount = wrapper.children.length;
        window.__wesSsnLastAt = window.__wesSsnCount > 0 ? performance.now() : null;
        window.__wesSsnObserver = new MutationObserver(function(records) {
            var added = 0;
            for (var i = 0; i < records.length; i++) {
                added += records[i].addedNodes.length;
            }
            if (added > 0) {
                window.__wesSsnCount += added;
                window.__wesSsnLastAt = performance.now();
            }
        });
        window.__wesSsnObserver.observe(wrapper, { childList: true });
    })();
"""

private const val SOCIAL_STREAM_STATS_SCRIPT = """
    (function() {
        if (typeof window.__wesSsnCount !== 'number') { return null; }
        var age = window.__wesSsnLastAt === null ? -1 : performance.now() - window.__wesSsnLastAt;
        return [age, window.__wesSsnCount];
    })();
"""

/** Vertical zoom slider shown beside the preview; drag or tap to set the zoom ratio. */
@Composable
private fun VerticalZoomControl(
    zoomRatio: Float,
    minZoom: Float,
    maxZoom: Float,
    enabled: Boolean,
    onZoomChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val span = maxZoom - minZoom
    val fraction = if (span > 0.001f) ((zoomRatio - minZoom) / span).coerceIn(0f, 1f) else 0f

    fun emit(y: Float, height: Int) {
        if (!enabled || height <= 0 || span <= 0.001f) return
        val newFraction = (1f - y / height).coerceIn(0f, 1f)
        onZoomChange(minZoom + span * newFraction)
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "ZOOM",
            color = Color(0xFFB5C2D1),
            fontSize = 8.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.7.sp
        )
        Spacer(Modifier.height(5.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .width(30.dp)
                .pointerInput(enabled, minZoom, maxZoom) {
                    detectTapGestures { offset -> emit(offset.y, size.height) }
                }
                .pointerInput(enabled, minZoom, maxZoom) {
                    detectVerticalDragGestures { change, _ -> emit(change.position.y, size.height) }
                }
                .drawBehind {
                    val corner = CornerRadius(size.width / 2)
                    drawRoundRect(Color(0xFF16212E), cornerRadius = corner)

                    val fillTop = size.height * (1f - fraction)
                    if (fillTop < size.height) {
                        drawRoundRect(
                            color = if (enabled) Color(0xFF1E6FA8) else Color(0xFF2A3644),
                            topLeft = Offset(0f, fillTop),
                            size = GeometrySize(size.width, size.height - fillTop),
                            cornerRadius = corner
                        )
                    }

                    val thumbHeight = 4.dp.toPx()
                    drawRoundRect(
                        color = if (enabled) Color.White else Color(0xFF6B7889),
                        topLeft = Offset(0f, (fillTop - thumbHeight / 2).coerceIn(0f, size.height - thumbHeight)),
                        size = GeometrySize(size.width, thumbHeight),
                        cornerRadius = CornerRadius(thumbHeight / 2)
                    )
                }
        )
        Spacer(Modifier.height(5.dp))
        Text(
            "%.1fx".format(Locale.US, zoomRatio),
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

internal fun screenshotPhaseColor(phase: ScreenshotPhase): Color = when (phase) {
    ScreenshotPhase.SAVING, ScreenshotPhase.UPLOADING -> Color(0xFFB7791F)
    ScreenshotPhase.UPLOADED -> Color(0xFF1F8A4C)
    ScreenshotPhase.SAVED_LOCAL_ONLY -> Color(0xFF2B6CB0)
    ScreenshotPhase.SAVE_FAILED, ScreenshotPhase.UPLOAD_FAILED -> Color(0xFFB42332)
}

internal fun screenshotButtonDescription(phase: ScreenshotPhase?): String = when (phase) {
    null -> "Take screenshot"
    ScreenshotPhase.SAVING -> "Take screenshot, saving"
    ScreenshotPhase.UPLOADING -> "Take screenshot, uploading"
    ScreenshotPhase.UPLOADED -> "Take screenshot, uploaded"
    ScreenshotPhase.SAVED_LOCAL_ONLY -> "Take screenshot, saved locally only"
    ScreenshotPhase.SAVE_FAILED -> "Take screenshot, save failed"
    ScreenshotPhase.UPLOAD_FAILED -> "Take screenshot, saved locally, upload failed"
}

internal fun cameraRailActionHeight(availableHeight: Dp, hasActiveGame: Boolean): Dp {
    val rowCount = if (hasActiveGame) 7 else 5
    val spacing = if (hasActiveGame) 50.dp else 40.dp
    val fittingHeight = (availableHeight - spacing) / rowCount
    val pinnedHeightLimit = ((availableHeight - 24.dp) / 3).coerceAtLeast(0.dp)
    return fittingHeight.coerceAtLeast(26.dp).coerceAtMost(pinnedHeightLimit)
}

private val LocalCameraRailActionHeight = staticCompositionLocalOf { 26.dp }

@Composable
internal fun YouTubeRecordAction(
    managed: Boolean,
    previewReady: Boolean,
    liveRequested: Boolean,
    busy: Boolean,
    recording: Boolean,
    modifier: Modifier = Modifier,
    onGoLive: () -> Unit,
    onToggleRecording: () -> Unit
) {
    val awaitingGoLive = managed && !liveRequested
    val ready = awaitingGoLive && previewReady && !busy
    val background = if (ready) {
        val transition = rememberInfiniteTransition(label = "YouTube ready")
        val pulse by transition.animateFloat(0.35f, 1f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "Orange pulse")
        androidx.compose.ui.graphics.lerp(Color(0xFF8A4B08), Color(0xFFFF9800), pulse)
    } else null
    CameraRailAction(null,
        contentDescription = when {
            ready -> "Go Live and Record"
            awaitingGoLive -> "Waiting for YouTube Preview"
            recording -> "Stop recording"
            else -> "Start recording"
        },
        modifier = modifier.semantics {
            if (ready) stateDescription = "YouTube private preview ready; not live"
        },
        alert = recording && !awaitingGoLive, background = background, emoji = "📼",
        enabled = !awaitingGoLive || ready,
        onClick = if (awaitingGoLive) onGoLive else onToggleRecording)
}

@Composable
private fun CameraRailAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    alert: Boolean = false,
    emoji: String? = null,
    background: Color? = null,
    enabled: Boolean = true,
    label: String? = null,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(LocalCameraRailActionHeight.current),
        shape = RoundedCornerShape(7.dp),
        color = when {
            background != null -> background
            alert -> Color(0xFFB42332)
            selected -> Color(0xFF102F4A)
            else -> Color(0xFF16212E)
        },
        contentColor = when {
            background != null || alert -> Color.White
            selected -> Color(0xFF39B8FF)
            else -> Color(0xFFD7E0EA)
        }
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            if (label != null) {
                Text(
                    label,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { this.contentDescription = contentDescription }
                )
            } else if (emoji != null) {
                Text(
                    emoji,
                    fontSize = 10.sp,
                    modifier = Modifier.semantics { this.contentDescription = contentDescription }
                )
            } else if (icon != null) {
                Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(11.dp))
            }
        }
    }
}

@Composable
internal fun StopStreamConfirmation(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    ActionConfirmation(
        title = "End Stream",
        confirmText = "Stop",
        testTag = "stop-stream-confirmation",
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}

@Composable
internal fun StopRecordingConfirmation(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    ActionConfirmation(
        title = "Stop Recording",
        confirmText = "Stop",
        testTag = "stop-recording-confirmation",
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}

@Composable
private fun ActionConfirmation(
    title: String,
    confirmText: String,
    testTag: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.widthIn(max = 280.dp).wrapContentHeight().testTag(testTag),
            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
            Column(
                Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(onClick = onDismiss) { Text("Cancel") }
                    Button(onClick = onConfirm) { Text(confirmText) }
                }
            }
        }
    }
}

@SuppressLint("ClickableViewAccessibility", "SetJavaScriptEnabled", "RestrictedApi")
@Composable
fun MainPreviewScreen(
    viewModel: StreamingViewModel,
    onNavigateSettings: () -> Unit,
    onToggleStreaming: () -> Unit = viewModel::toggleStreaming,
    onStopStreaming: () -> Unit = viewModel::stopStreamingAndRecording,
    thumbnailCaptureRequest: Int = 0,
    onThumbnailCaptured: (ByteArray, String) -> Unit = { _, _ -> },
    onThumbnailCaptureFailed: (String) -> Unit = {},
    youTubeManaged: Boolean = false,
    youTubePreviewReady: Boolean = false,
    youTubeLiveRequested: Boolean = false,
    youTubeBusy: Boolean = false,
    onYouTubeRecord: () -> Unit = {}
) {
    val context = LocalContext.current
    val hockeyViewModel: HockeyDiscoveryViewModel = viewModel()
    val hockeyState by hockeyViewModel.state.collectAsState()
    LaunchedEffect(hockeyState.prepared?.game) {
        viewModel.updateStreamMatch(
            hockeyState.prepared?.game?.homeName,
            hockeyState.prepared?.game?.awayName
        )
    }
    var hockeyDialog by remember { mutableStateOf<HockeyOperatorDialog?>(null) }
    val composeView = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val appSettings by viewModel.settings.collectAsState()
    val isStreaming by viewModel.isStreaming.collectAsState()
    val isRecording by viewModel.isRecording.collectAsState()
    val isStreamConnecting by viewModel.isStreamConnecting.collectAsState()
    var confirmStopStream by remember { mutableStateOf(false) }
    var confirmStopRecording by remember { mutableStateOf(false) }
    LaunchedEffect(isStreaming) {
        if (!isStreaming) confirmStopStream = false
    }
    LaunchedEffect(isRecording) {
        if (!isRecording) confirmStopRecording = false
    }
    if (confirmStopStream && isStreaming) {
        StopStreamConfirmation(
            onConfirm = {
                confirmStopStream = false
                onStopStreaming()
            },
            onDismiss = { confirmStopStream = false }
        )
    }
    if (confirmStopRecording && isRecording) {
        StopRecordingConfirmation(
            onConfirm = {
                confirmStopRecording = false
                viewModel.toggleRecording()
            },
            onDismiss = { confirmStopRecording = false }
        )
    }
    val streamMetrics by viewModel.streamMetrics.collectAsState()
    val replayPlaying by viewModel.replayPlaying.collectAsState()
    val localReplay by viewModel.localReplayState.collectAsState()
    val savedReplays by viewModel.savedReplays.collectAsState()
    var selectedReplayId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(replayPlaying) {
        if (!replayPlaying) selectedReplayId = null
    }
    LaunchedEffect(localReplay.error) {
        localReplay.error?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
    val replayOffColor = Color(0xFF16212E)
    val replayReadyColor = Color(0xFF176B43)
    val replayBusyColor = Color(0xFF8A5A10)
    val replayErrorColor = Color(0xFFB42332)
    val bufferColor = when {
        localReplay.error != null -> replayErrorColor
        !localReplay.enabled -> replayOffColor
        localReplay.bufferedUs >= 10_000_000 -> replayReadyColor
        else -> replayBusyColor
    }
    val saveColor = when {
        localReplay.error != null -> replayErrorColor
        localReplay.saving -> replayBusyColor
        localReplay.ready -> replayReadyColor
        else -> replayOffColor
    }
    val musicState by viewModel.musicState.collectAsState()
    val screenshotStatus by viewModel.screenshotStatus.collectAsState()
    var screenshotPhase by remember { mutableStateOf<ScreenshotPhase?>(null) }
    // Final results tint the button briefly; failures stay red until the next capture.
    LaunchedEffect(screenshotStatus) {
        val phase = screenshotStatus?.phase
        screenshotPhase = phase
        if (phase == ScreenshotPhase.UPLOADED || phase == ScreenshotPhase.SAVED_LOCAL_ONLY) {
            delay(3_000.milliseconds)
            screenshotPhase = null
        }
    }
    val audioInputSource by viewModel.audioInputSource.collectAsState()
    val cameraFramesWanted by viewModel.cameraFramesWanted.collectAsState()
    val compositorMetrics by viewModel.compositorMetrics.collectAsState()
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    val isResumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)

    DisposableEffect(isResumed) {
        hockeyViewModel.setProductionActive(isResumed)
        onDispose { hockeyViewModel.setProductionActive(false) }
    }

    DisposableEffect(isResumed) {
        viewModel.setAudioLevelMonitoring(isResumed)
        onDispose { viewModel.setAudioLevelMonitoring(false) }
    }

    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }
    var cameraInfo by remember { mutableStateOf<CameraInfo?>(null) }
    var cameraOptions by remember { mutableStateOf<List<CameraOption>>(emptyList()) }
    // Zoom target tracked locally because CameraInfo.zoomState lags behind rapid pinch updates.
    var pinchZoom by remember { mutableStateOf<Float?>(null) }
    var previewSurfaceViewRef by remember { mutableStateOf<SurfaceView?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<CameraXFrameSource>?>(null) }
    var cameraBindingAttempt by remember { mutableIntStateOf(0) }
    var logicalCameraFallbackKey by remember { mutableStateOf<String?>(null) }
    var overlayPollLatencyMs by remember { mutableStateOf<Int?>(null) }
    var lastOverlayPollEnd by remember { mutableDoubleStateOf(0.0) }
    var socialStreamMessageAgeMs by remember { mutableStateOf<Double?>(null) }
    var socialStreamMessageCount by remember { mutableStateOf<Int?>(null) }
    var appCpuPercent by remember { mutableStateOf<Double?>(null) }
    var batteryTemperatureC by remember { mutableStateOf<Double?>(null) }
    var windowFps by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(pinchZoom) {
        val zoomRatio = pinchZoom ?: return@LaunchedEffect
        delay(250.milliseconds)
        viewModel.updateCameraZoomRatio(zoomRatio)
    }

    val enabledOverlays = appSettings.overlayItems
        .sortedBy { it.level }
        .mapNotNull { overlay -> overlay.resolvedUrl()?.let { overlay to it } }
    val builtInOverlay = appSettings.overlayItems.firstOrNull { it.type == OVERLAY_TYPE_BUILT_IN }
    val internalGraphic = hockeyState.graphic
    // The compositor owns the overlay WebViews and their textures; the UI only describes what it wants.
    // A change to any overlay's type or URL rebuilds that one layer and leaves the rest alone.
    LaunchedEffect(enabledOverlays, internalGraphic, hockeyState.loading) {
        viewModel.setOverlays(
            hockeyOverlaySelection(
                if (hockeyState.loading) null else internalGraphic,
                enabledOverlays.map { (overlay, url) ->
                    OverlaySpec(
                        id = overlay.type,
                        source = OverlaySource.Html(
                            url = url,
                            // The chat page needs its observer re-armed on every load; the plain URL
                            // overlay drives itself and needs nothing.
                            pageScript = when (overlay.type) {
                                OVERLAY_TYPE_SOCIAL_STREAM_NINJA -> SOCIAL_STREAM_OBSERVER_SCRIPT
                                else -> null
                            }
                        ),
                        // A higher level draws later, so it ends up on top.
                        zIndex = overlay.level
                    )
                },
                builtInEnabled = builtInOverlay?.enabled ?: true,
                builtInLevel = builtInOverlay?.level ?: Int.MAX_VALUE
            )
        )
    }

    LaunchedEffect(hockeyState.activeGame?.gameId, hockeyState.graphic, hockeyState.branding.broadcasterLogoDataUrl) {
        var logoSent = false
        var lastOverlay: android.webkit.WebView? = null
        while (hockeyState.graphic != null) {
            val currentState = hockeyViewModel.state.value
            val overlay = viewModel.overlayWebView(HOCKEY_INTERNAL_OVERLAY_ID)
            if (overlay !== lastOverlay) {
                lastOverlay = overlay
                logoSent = false
            }
            val includeLogo = !logoSent
            val payload = currentState.overlayPayload(includeBrandLogo = includeLogo).toString()
            val argument = org.json.JSONObject.quote(payload)
            overlay?.evaluateJavascript(
                "window.updateHockey && window.hockeyMediaComplete === true" +
                    " && ($includeLogo || window.hockeyBrandLogoReceived === true)" +
                    " ? (window.updateHockey(JSON.parse($argument)), true) : false",
            ) { result ->
                if (overlay === lastOverlay &&
                    currentState.branding.broadcasterLogoDataUrl == hockeyViewModel.state.value.branding.broadcasterLogoDataUrl) {
                    logoSent = result == "true"
                }
            }
            delay(1.seconds)
        }
    }

    LaunchedEffect(hockeyState.activeGame?.sessionId, hockeyState.graphic != null, hockeyState.prepared?.media) {
        if (hockeyState.graphic == null) return@LaunchedEffect
        val version = java.util.UUID.randomUUID().toString()
        val entries = hockeyState.prepared?.media.orEmpty().entries.toList()
        val chunks = entries.chunked(2).ifEmpty { listOf(emptyList()) }.map { chunk ->
            org.json.JSONObject().apply { chunk.forEach { put(it.key, it.value) } }.toString()
        }
        var sent = false
        while (isActive) {
            val overlay = viewModel.overlayWebView(HOCKEY_INTERNAL_OVERLAY_ID)
            if (overlay == null) {
                sent = false
                delay(1.seconds)
                continue
            }
            suspend fun evaluate(script: String): Boolean =
                withTimeoutOrNull(2.seconds) {
                    suspendCancellableCoroutine { continuation ->
                        overlay.evaluateJavascript(script) {
                            if (continuation.isActive) continuation.resume(it == "true")
                        }
                    }
                } ?: false
            val ready = evaluate("window.hockeyMediaVersion === ${org.json.JSONObject.quote(version)}" +
                " && window.hockeyMediaComplete === true")
            if (!ready) sent = false
            if (!sent) {
                var delivered = true
                for (chunk in chunks) {
                    val result = evaluate("window.setHockeyMediaChunk ? window.setHockeyMediaChunk(" +
                        "${org.json.JSONObject.quote(version)},JSON.parse(${org.json.JSONObject.quote(chunk)})) : false")
                    if (!result) {
                        delivered = false
                        break
                    }
                    delay(100.milliseconds)
                }
                sent = delivered && evaluate("window.finishHockeyMedia ? window.finishHockeyMedia(" +
                    "${org.json.JSONObject.quote(version)},${entries.size}) : false")
            }
            delay(1.seconds)
        }
    }

    // The preview is not a CameraX use case anymore: it is the composite itself, drawn by the same
    // GL pass into this SurfaceView. The view is locked to 16:9 in the layout below, so the preview
    // shows exactly the crop the encoder gets.
    DisposableEffect(previewSurfaceViewRef) {
        val surfaceView = previewSurfaceViewRef
        val callback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val frame = holder.surfaceFrame
                viewModel.setPreviewSurface(holder.surface, frame?.width() ?: 0, frame?.height() ?: 0)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                viewModel.setPreviewSurface(holder.surface, width, height)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                viewModel.setPreviewSurface(null, 0, 0)
            }
        }
        surfaceView?.holder?.let { holder ->
            holder.addCallback(callback)
            // The surface is often created before this effect runs, in which case surfaceCreated
            // has already fired and would never reach the pipeline.
            if (holder.surface?.isValid == true) {
                val frame = holder.surfaceFrame
                viewModel.setPreviewSurface(holder.surface, frame?.width() ?: 0, frame?.height() ?: 0)
            }
        }
        onDispose {
            surfaceView?.holder?.removeCallback(callback)
            viewModel.setPreviewSurface(null, 0, 0)
        }
    }

    DisposableEffect(composeView, isResumed) {
        val activity = generateSequence(composeView.context) { context ->
            (context as? ContextWrapper)?.baseContext
        }.filterIsInstance<Activity>().firstOrNull()
        val window = activity?.window
        if (isResumed && window != null) {
            var frames = 0
            var intervalStartMs = SystemClock.elapsedRealtime()
            val listener = Window.OnFrameMetricsAvailableListener { _, _, _ ->
                frames++
                val now = SystemClock.elapsedRealtime()
                val elapsedMs = now - intervalStartMs
                if (elapsedMs >= 1_000) {
                    windowFps = (frames * 1_000.0 / elapsedMs).roundToInt()
                    frames = 0
                    intervalStartMs = now
                }
            }
            window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
            onDispose { window.removeOnFrameMetricsAvailableListener(listener) }
        } else {
            windowFps = null
            onDispose { }
        }
    }

    LaunchedEffect(isResumed) {
        if (isResumed) {
            var previousCpuMs = Process.getElapsedCpuTime()
            var previousTimeMs = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(1.seconds)
                val cpuMs = Process.getElapsedCpuTime()
                val timeMs = SystemClock.elapsedRealtime()
                val elapsedMs = timeMs - previousTimeMs
                if (elapsedMs > 0) {
                    appCpuPercent = (cpuMs - previousCpuMs) * 100.0 / elapsedMs
                }
                previousCpuMs = cpuMs
                previousTimeMs = timeMs

                val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val temperature = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                batteryTemperatureC = temperature?.takeIf { it != Int.MIN_VALUE }?.div(10.0)
            }
        }
    }

    // O1 measures the plain URL overlay, whose page drives itself with Livewire poll requests.
    LaunchedEffect(enabledOverlays.firstOrNull { it.first.type == OVERLAY_TYPE_URL }?.second, isResumed, internalGraphic) {
        if (isResumed && internalGraphic == null) {
            lastOverlayPollEnd = 0.0
            overlayPollLatencyMs = null
            while (isActive) {
                // The compositor owns the WebView now, so resolve it fresh on every pass.
                val webView = viewModel.overlayWebView(OVERLAY_TYPE_URL) ?: run {
                    delay(1.seconds)
                    continue
                }
                webView.evaluateJavascript(OVERLAY_POLL_TIMING_SCRIPT) { result ->
                    if (isActive && result != "null") {
                        try {
                            val timing = JSONArray(result)
                            val end = timing.getDouble(0)
                            val duration = timing.getDouble(1)
                            if (end > lastOverlayPollEnd && duration.isFinite() && duration >= 0) {
                                lastOverlayPollEnd = end
                                overlayPollLatencyMs = duration.toInt()
                            }
                        } catch (e: org.json.JSONException) {
                            Log.w("MainPreviewScreen", "Invalid overlay poll timing: $result", e)
                        }
                    }
                }
                delay(1.seconds)
            }
        }
    }

    // O2 reports how stale the Social Stream Ninja chat is and how many messages have arrived.
    LaunchedEffect(
        enabledOverlays.firstOrNull { it.first.type == OVERLAY_TYPE_SOCIAL_STREAM_NINJA }?.second,
        isResumed,
        internalGraphic
    ) {
        if (isResumed && internalGraphic == null) {
            socialStreamMessageAgeMs = null
            socialStreamMessageCount = null
            while (isActive) {
                val webView = viewModel.overlayWebView(OVERLAY_TYPE_SOCIAL_STREAM_NINJA) ?: run {
                    delay(1.seconds)
                    continue
                }
                // Re-arming is cheap and covers themes that build the message list after load.
                webView.evaluateJavascript(SOCIAL_STREAM_OBSERVER_SCRIPT, null)

                webView.evaluateJavascript(SOCIAL_STREAM_STATS_SCRIPT) { result ->
                    if (isActive && result != "null") {
                        try {
                            val stats = JSONArray(result)
                            val age = stats.getDouble(0)
                            socialStreamMessageAgeMs = age.takeIf { it >= 0 && it.isFinite() }
                            socialStreamMessageCount = stats.getInt(1)
                        } catch (e: org.json.JSONException) {
                            Log.w("MainPreviewScreen", "Invalid social stream stats: $result", e)
                        }
                    }
                }
                delay(1.seconds)
            }
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    // Keep camera binding on the composition's main coroutine. Awaiting the provider here means a
    // cancelled/restarted effect cannot leave behind a stale listener that later unbinds a newer
    // camera selection.
    LaunchedEffect(
        appSettings.cameraId,
        appSettings.cameraLens,
        appSettings.videoSize,
        appSettings.framerate,
        // The capture only accepts surfaces while the compositor has somewhere to put frames, and
        // CameraX asks for a surface when the use case is bound, so this state is part of the binding.
        cameraFramesWanted,
        cameraBindingAttempt,
        logicalCameraFallbackKey
    ) {
        try {
            val cameraProvider = awaitCameraProvider(context)
            val options = enumerateCameraOptions(context, cameraProvider)
            cameraOptions = options
            val selected = options.resolve(appSettings.cameraId, appSettings.cameraLens)
            val defaultSelector = CameraSelector.Builder()
                .requireLensFacing(appSettings.cameraLens)
                .build()

            // Without a target range the camera defaults to 30 fps, capping the encoder whatever the
            // settings say, and pinning a supported range keeps the delivered cadence matching the
            // encoder's frame rate instead of drifting.
            val cameraId = selected?.physicalId ?: selected?.logicalId
            viewModel.videoOutput.boundCameraId = cameraId
            val fpsRange = CaptureFpsRange.select(
                CaptureFpsRange.availableRanges(context, cameraId),
                appSettings.framerate
            ) ?: Range(appSettings.framerate, appSettings.framerate)

            val (outputWidth, outputHeight) = GpuPipeline.outputSize(appSettings)

            // With nowhere to put frames the output declines every surface request, and CameraX
            // answers a declined request by rebuilding the session in a tight loop. Keep the camera
            // unbound until the compositor is up; this effect re-runs when that changes.
            if (!cameraFramesWanted) {
                videoCapture?.let(cameraProvider::unbind)
                videoCapture = null
                cameraControl = null
                cameraInfo = null
                return@LaunchedEffect
            }

            val capture = VideoCapture.Builder(viewModel.videoOutput)
                .setCustomOrderedResolutions(listOf(android.util.Size(outputWidth, outputHeight)))
                .setTargetFrameRate(fpsRange)
                .build()

            try {
                videoCapture?.let(cameraProvider::unbind)
                videoCapture = null
                cameraControl = null
                cameraInfo = null
                cameraProvider.unbindAll()
                delay(150.milliseconds)
                val usePhysical = logicalCameraFallbackKey != selected?.key
                val camera = try {
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        selected?.selector(usePhysical = usePhysical) ?: defaultSelector,
                        capture
                    )
                } catch (exc: Exception) {
                    // Some devices can't stream from an individual physical lens; fall back to its logical camera.
                    if (selected?.physicalId == null) throw exc
                    Log.w("MainPreviewScreen", "Physical camera ${selected.key} failed, using logical camera", exc)
                    Toast.makeText(context, "${selected.label} unavailable, using default lens", Toast.LENGTH_LONG).show()
                    runCatching { cameraProvider.unbind(capture) }
                        .onFailure { Log.w("MainPreviewScreen", "Could not detach failed physical camera binding", it) }
                    viewModel.videoOutput.boundCameraId = selected.logicalId
                    viewModel.updateCamera(selected.logicalId, selected.lensFacing)
                    cameraProvider.bindToLifecycle(lifecycleOwner, selected.selector(usePhysical = false), capture)
                }
                videoCapture = capture
                pinchZoom = null
                cameraControl = camera.cameraControl
                cameraInfo = camera.cameraInfo
                val zoomState = camera.cameraInfo.zoomState.value
                val zoomRatio = zoomState?.let {
                    appSettings.cameraZoomRatio.coerceIn(it.minZoomRatio, it.maxZoomRatio)
                } ?: appSettings.cameraZoomRatio
                pinchZoom = zoomRatio
                camera.cameraControl.setZoomRatio(zoomRatio)
            } catch (exc: Exception) {
                runCatching { cameraProvider.unbind(capture) }
                    .onFailure { Log.w("MainPreviewScreen", "Could not detach failed camera binding", it) }
                videoCapture = null
                cameraControl = null
                cameraInfo = null
                Log.w("MainPreviewScreen", "Camera bind failed", exc)
                viewModel.onCameraBindFailed(exc.message ?: exc.javaClass.simpleName)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (exc: Exception) {
            Log.w("MainPreviewScreen", "Camera provider unavailable", exc)
            viewModel.onCameraBindFailed(exc.message ?: exc.javaClass.simpleName)
        }
    }

    LaunchedEffect(
        isResumed,
        cameraFramesWanted,
        cameraControl != null,
        appSettings.cameraId,
        appSettings.cameraLens
    ) {
        if (!isResumed || !cameraFramesWanted || cameraControl == null) return@LaunchedEffect
        while (isActive) {
            delay(3_000.milliseconds)
            if (!isResumed || cameraControl == null) return@LaunchedEffect
            val lastFrame = viewModel.lastComposedFrameAtElapsedMillis
            if (lastFrame > 0 && SystemClock.elapsedRealtime() - lastFrame <= 2_500) continue
            break
        }
        if (!isActive) return@LaunchedEffect
        val selected = cameraOptions.resolve(appSettings.cameraId, appSettings.cameraLens)
        val usingPhysical = selected?.physicalId != null && logicalCameraFallbackKey != selected.key
        if (usingPhysical) {
            Log.w("MainPreviewScreen",
                "Camera graph stalled on physical camera ${selected.key}; retrying logical camera")
            logicalCameraFallbackKey = selected.key
        } else {
            Log.w("MainPreviewScreen", "Camera graph stalled; rebinding camera")
            cameraBindingAttempt++
        }
        Toast.makeText(context, "Camera preview stalled; reconnecting camera", Toast.LENGTH_LONG).show()
    }

    LaunchedEffect(
        cameraControl, cameraInfo, appSettings.focusMode, appSettings.whiteBalance,
        appSettings.antiFlicker, appSettings.electronicImageStabilization,
        appSettings.opticalImageStabilization, appSettings.exposureCompensation, appSettings.framerate
    ) {
        val control = cameraControl ?: return@LaunchedEffect
        val info = cameraInfo ?: return@LaunchedEffect
        val executor = ContextCompat.getMainExecutor(context)
        val request = applyCameraVideoSettings(control, info, appSettings)
        request.addListener({
            try {
                request.get()
            } catch (e: java.util.concurrent.ExecutionException) {
                if (e.cause !is CameraControl.OperationCanceledException) {
                    Log.e("MainPreviewScreen", "Video settings could not be applied", e)
                    Toast.makeText(context, "Video settings could not be applied: ${e.cause?.message}", Toast.LENGTH_LONG).show()
                }
            } catch (e: java.util.concurrent.CancellationException) {
                Log.d("MainPreviewScreen", "Video settings superseded", e)
            }
        }, executor)
        if (info.exposureState.isExposureCompensationSupported) {
            val range = info.exposureState.exposureCompensationRange
            val exposureRequest = control.setExposureCompensationIndex(
                appSettings.exposureCompensation.coerceIn(range.lower, range.upper)
            )
            exposureRequest.addListener({
                try {
                    exposureRequest.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    if (e.cause !is CameraControl.OperationCanceledException) {
                        Log.e("MainPreviewScreen", "Exposure compensation could not be applied", e)
                        Toast.makeText(context, "Exposure compensation could not be applied", Toast.LENGTH_LONG).show()
                    }
                } catch (e: java.util.concurrent.CancellationException) {
                    Log.d("MainPreviewScreen", "Exposure compensation superseded", e)
                }
            }, executor)
        }
    }

    fun captureCompositedPreview(onCapture: (Bitmap) -> Unit, onFailure: (String) -> Unit) {
        val surfaceView = previewSurfaceViewRef
        if (surfaceView == null) {
            onFailure("Preview unavailable")
            return
        }
        if (surfaceView.width <= 0 || surfaceView.height <= 0) {
            onFailure("Preview unavailable")
            return
        }
        val (width, height) = GpuPipeline.outputSize(appSettings)
        // A SurfaceView's pixels cannot be read with getBitmap(), so copy the composited frame out
        // of the surface itself. This is the same image the encoder is receiving, overlays included.
        val captured = createBitmap(surfaceView.width, surfaceView.height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(surfaceView, captured, { result ->
                if (result != PixelCopy.SUCCESS) {
                    onFailure("Cannot copy preview (PixelCopy $result)")
                    captured.recycle()
                    return@request
                }
                var bitmap: Bitmap? = null
                try {
                    val composed = createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap = composed
                    Canvas(composed).drawBitmap(
                        captured, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), null
                    )
                    onCapture(composed)
                    bitmap = null
                } catch (e: RuntimeException) {
                    Log.e("MainPreviewScreen", "Screenshot composition failed", e)
                    onFailure(e.message ?: "Composition failed")
                } finally {
                    captured.recycle()
                    bitmap?.recycle()
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: IllegalArgumentException) {
            captured.recycle()
            Log.e("MainPreviewScreen", "Screenshot preview unavailable", e)
            onFailure(e.message ?: "Preview unavailable")
        }
    }

    fun takeScreenshot() {
        val png = appSettings.snapshotFormat.equals("PNG", ignoreCase = true)
        val quality = appSettings.snapshotQuality
        val captureId = viewModel.beginScreenshot() ?: return
        captureCompositedPreview(
            onCapture = { viewModel.saveScreenshot(it, png, quality, captureId) },
            onFailure = {
                Toast.makeText(context, "Screenshot failed: $it", Toast.LENGTH_SHORT).show()
                viewModel.screenshotCaptureFailed(captureId, it)
            })
    }

    LaunchedEffect(thumbnailCaptureRequest) {
        if (thumbnailCaptureRequest == 0) return@LaunchedEffect
        val prepared = hockeyViewModel.state.value.prepared
        if (prepared == null || listOf("HOME", "AWAY").any { prepared.media[it].isNullOrBlank() }) {
            onThumbnailCaptureFailed("Team logos are unavailable. In HockeyData settings, end the active game, refresh its images, and select it again.")
            return@LaunchedEffect
        }
        try {
            awaitHockeyThumbnail(prepared.game.id) { viewModel.overlayWebView(HOCKEY_INTERNAL_OVERLAY_ID) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            Log.w("Thumbnail", "Team logos or the Start graphic did not become ready")
            onThumbnailCaptureFailed(checkNotNull(e.message))
            return@LaunchedEffect
        }
        captureCompositedPreview(
            onCapture = { bitmap ->
                try {
                    val output = ByteArrayOutputStream()
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output) || output.size() == 0) {
                        onThumbnailCaptureFailed("Could not encode thumbnail")
                    } else {
                        onThumbnailCaptured(output.toByteArray(), "image/jpeg")
                    }
                } catch (e: RuntimeException) {
                    onThumbnailCaptureFailed(e.message ?: "Could not encode thumbnail")
                } finally {
                    bitmap.recycle()
                }
            },
            onFailure = onThumbnailCaptureFailed)
    }

    val activeConnection = appSettings.connections
        .firstOrNull { it.id == appSettings.activeConnectionId }
        ?: appSettings.connections.firstOrNull()
    val activeConnectionTitle = activeConnection?.title ?: "No connection"
    val streamActive = isStreaming || isStreamConnecting
    val selectedCamera = cameraOptions.resolve(appSettings.cameraId, appSettings.cameraLens)

    // Readiness is only claimed once the camera is bound and a destination exists to stream to.
    val cameraBound = cameraControl != null
    val readinessLabel = when {
        isStreaming -> "LIVE"
        isStreamConnecting -> "LINKING"
        !cameraBound -> "NO CAM"
        activeConnection == null -> "NO DEST"
        else -> "STANDBY"
    }
    val readinessBlocked = !streamActive && (!cameraBound || activeConnection == null)
    val statusLine = buildList {
        add("${appSettings.videoSize}${appSettings.framerate}")
        add(selectedCamera?.focalLength35mm?.let { "${it}mm" } ?: "--mm")
        add("WB:${appSettings.whiteBalance}")
        add("EV:${if (appSettings.exposureCompensation > 0) "+" else ""}${appSettings.exposureCompensation}")
        add("CPU: ${appCpuPercent?.let { "%.0f%%".format(Locale.US, it) } ?: "--"}")
        add(batteryTemperatureC?.let { "%.1f°C".format(Locale.US, it) } ?: "--")
        add(activeConnectionTitle)
        add("UI FPS: ${windowFps ?: "--"}")
        // Frames the GPU actually composited, which is what the camera and overlays deliver.
        add("GPU FPS: ${compositorMetrics.composedFps}${if (cameraFramesWanted) "" else " (idle)"}")
        add("LAYERS: ${compositorMetrics.overlayCount}")
        if (streamActive) {
            add("ENC FPS: ${streamMetrics.deliveredFps ?: "--"}/${appSettings.framerate}")
            add("ENC: ${streamMetrics.encodedBitrateEstimateBps?.let { formatBitrate(it.toLong()) } ?: "--"}")
            add("TX: ${streamMetrics.networkSendBps?.let(::formatBitrate) ?: "--"}")
            add("SENT: ${streamMetrics.totalBytesSent?.let(::formatDataSize) ?: "--"}")
        }
    }.joinToString("|")

    val statusScrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .background(Color(0xFF05080D))
    ) {
        // The action rail spans the preview and its bottom status strip.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.Start
        ) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .weight(1f)
            ) {
                // Preview snapped to the left, with the audio PPM and zoom control stacked beside it.
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
                ) {
                    val meterWidth = 30.dp
                    val zoomWidth = 30.dp
                    val gap = 5.dp
                    val outputAspectRatio = 16f / 9f
                    val availableWidth = maxWidth - meterWidth - zoomWidth - gap * 2
                    val previewWidth = if (availableWidth / maxHeight > outputAspectRatio) {
                        maxHeight * outputAspectRatio
                    } else {
                        availableWidth
                    }
                    val previewHeight = previewWidth / outputAspectRatio

                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        Box(
                            modifier = Modifier
                                .width(previewWidth)
                                .height(previewHeight)
                                .clip(RoundedCornerShape(14.dp))
                                .border(1.dp, Color(0xFF263746), RoundedCornerShape(14.dp))
                        ) {
                            // 1. The composited camera frame, drawn by the GPU compositor into this
                            // SurfaceView rather than by CameraX, so preview and recording are the
                            // same pixels.
                            AndroidView(
                                factory = { ctx ->
                                    SurfaceView(ctx).apply {
                                        previewSurfaceViewRef = this
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )

                            // 2. Topmost gesture layer: the preview view would otherwise swallow touches.
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(Unit) {
                                        detectTapGestures { offset ->
                                            // The preview is the encoder's own surface, so the tap is mapped
                                            // through a surface-oriented factory on the capture use case.
                                            val capture = videoCapture ?: return@detectTapGestures
                                            val surfaceView = previewSurfaceViewRef ?: return@detectTapGestures
                                            val factory = SurfaceOrientedMeteringPointFactory(
                                                surfaceView.height.toFloat(),
                                                surfaceView.width.toFloat(),
                                                capture
                                            )
                                            val point = factory.createPoint(offset.x, offset.y)
                                            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                                .build()
                                            cameraControl?.startFocusAndMetering(action)
                                        }
                                    }
                                    .pointerInput(Unit) {
                                        detectTransformGestures { _, _, zoomChange, _ ->
                                            val ctrl = cameraControl ?: return@detectTransformGestures
                                            val zoomState = cameraInfo?.zoomState?.value ?: return@detectTransformGestures
                                            val current = pinchZoom ?: zoomState.zoomRatio
                                            val newZoom = max(zoomState.minZoomRatio, min(zoomState.maxZoomRatio, current * zoomChange))
                                            pinchZoom = newZoom
                                            ctrl.setZoomRatio(newZoom)
                                        }
                                    }
                            )
                        }

                        // Audio PPM beside the preview.
                        Column(
                            modifier = Modifier.height(previewHeight),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                if (appSettings.audioMuted) "MUTE" else "AUDIO",
                                color = if (appSettings.audioMuted) Color(0xFFFF7B85) else Color(0xFFB5C2D1),
                                fontSize = 8.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.7.sp
                            )
                            Spacer(Modifier.height(5.dp))
                            AudioPpm(
                                levelsFlow = viewModel.audioLevels,
                                muted = appSettings.audioMuted,
                                modifier = Modifier
                                    .width(meterWidth)
                                    .weight(1f)
                            )
                            Spacer(Modifier.height(5.dp))
                            Icon(
                                imageVector = when (audioInputSource) {
                                    AudioInputSource.PHONE -> Icons.Default.PhoneAndroid
                                    AudioInputSource.WIRED -> Icons.Default.HeadsetMic
                                    AudioInputSource.USB -> Icons.Default.Usb
                                    AudioInputSource.BLUETOOTH -> Icons.Default.Bluetooth
                                    AudioInputSource.OTHER -> Icons.Default.Mic
                                    AudioInputSource.NONE -> Icons.Default.MicOff
                                },
                                contentDescription = audioInputSource.description,
                                tint = if (audioInputSource == AudioInputSource.NONE) {
                                    Color(0xFF8595A6)
                                } else Color(0xFFB5C2D1),
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        val zoomCapability = cameraInfo?.zoomState?.value
                        VerticalZoomControl(
                            zoomRatio = pinchZoom ?: zoomCapability?.zoomRatio ?: 1f,
                            minZoom = zoomCapability?.minZoomRatio ?: 1f,
                            maxZoom = zoomCapability?.maxZoomRatio ?: 1f,
                            enabled = zoomCapability != null && zoomCapability.maxZoomRatio > zoomCapability.minZoomRatio,
                            onZoomChange = { newZoom ->
                                pinchZoom = newZoom
                                cameraControl?.setZoomRatio(newZoom)
                            },
                            modifier = Modifier
                                .width(zoomWidth)
                                .height(previewHeight)
                        )
                    }
                }
                PreviewStatusBar(streamActive, readinessBlocked, readinessLabel, statusLine, statusScrollState,
                    hockeyState.visibleEventWarning(), hockeyState.recoveryWarning,
                    hockeyState.persistenceWarning, hockeyViewModel::retrySaveGame)
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(124.dp)
                    .background(Color(0xFF0B111A))
                    .border(1.dp, Color(0xFF1B2734))
                    .padding(horizontal = 8.dp, vertical = 8.dp)
            ) {
                CompositionLocalProvider(
                    LocalCameraRailActionHeight provides cameraRailActionHeight(maxHeight, hockeyState.activeGame != null)
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Keep the primary actions together so the remaining rail height is available
                        // for replay, hockey and other operator controls.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CameraRailAction(
                                Icons.Default.Cameraswitch,
                                "Switch camera",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val options = cameraOptions
                                    val switchOptions = options.switchableOptions()
                                    if (switchOptions.size > 1) {
                                        val current = options.resolve(appSettings.cameraId, appSettings.cameraLens)
                                        val currentIndex = switchOptions.indexOfFirst { it.key == current?.key }
                                        val anchorIndex = currentIndex.takeIf { it >= 0 }
                                            ?: switchOptions.indexOfFirst {
                                                it.logicalId == current?.logicalId &&
                                                    it.focalLength35mm in 18..40
                                            }
                                        val next = switchOptions[
                                            ((anchorIndex + 1).coerceAtLeast(0)) % switchOptions.size
                                        ]
                                        viewModel.updateCamera(next.key, next.lensFacing)
                                        Toast.makeText(context, next.label, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                            CameraRailAction(
                                Icons.Default.Settings,
                                "Settings",
                                modifier = Modifier.weight(1f),
                                onClick = onNavigateSettings
                            )
                            CameraRailAction(
                                if (streamActive) Icons.Default.Stop else Icons.Default.PlayArrow,
                                if (isStreaming) "Stop stream" else if (isStreamConnecting) "Cancel connecting" else "Start stream",
                                modifier = Modifier.weight(1f),
                                selected = isStreamConnecting,
                                alert = isStreaming,
                                onClick = {
                                    if (isStreaming) confirmStopStream = true else onToggleStreaming()
                                }
                            )
                            YouTubeRecordAction(
                                managed = youTubeManaged,
                                previewReady = youTubePreviewReady && isStreaming,
                                liveRequested = youTubeLiveRequested,
                                busy = youTubeBusy,
                                recording = isRecording,
                                modifier = Modifier.weight(1f),
                                onGoLive = onYouTubeRecord,
                                onToggleRecording = {
                                    if (isRecording) confirmStopRecording = true
                                    else viewModel.toggleRecording()
                                }
                            )
                        }

                        Spacer(Modifier.height(8.dp))

                        // Audio controls share the row directly below the primary actions.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CameraRailAction(
                                Icons.Default.SkipPrevious,
                                "Restart or previous track",
                                modifier = Modifier.weight(1f),
                                onClick = { viewModel.skipToPreviousTrack() }
                            )
                            CameraRailAction(
                                if (musicState.playing) Icons.Default.Pause else Icons.Default.MusicNote,
                                if (musicState.playing) "Pause music" else "Play music",
                                modifier = Modifier.weight(1f),
                                selected = musicState.playing,
                                onClick = {
                                    when {
                                        !musicState.active -> Toast.makeText(
                                            context,
                                            "Mute the microphone to play music",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        musicState.trackCount == 0 -> Toast.makeText(
                                            context,
                                            musicState.error ?: "No music found in ${appSettings.musicFolderName}",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        else -> viewModel.toggleMusicPlayback()
                                    }
                                }
                            )
                            CameraRailAction(
                                Icons.Default.SkipNext,
                                "Next track",
                                modifier = Modifier.weight(1f),
                                onClick = { viewModel.skipToNextTrack() }
                            )
                        }

                        Spacer(Modifier.height(8.dp))

                        Column(
                            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        ) {
                            if (hockeyState.activeGame != null) {
                                Spacer(Modifier.height(5.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    CameraRailAction(Icons.Default.Layers, "Hockey graphic",
                                        modifier = Modifier.weight(1f),
                                        selected = hockeyState.graphic != null,
                                        onClick = { hockeyDialog = HockeyOperatorDialog.OVERLAY })
                                    CameraRailAction(Icons.Default.Add, "Adjust score",
                                        modifier = Modifier.weight(1f),
                                        onClick = { hockeyDialog = HockeyOperatorDialog.SCORE })
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    CameraRailAction(Icons.Default.AccessTime, "Correct clock or period",
                                        modifier = Modifier.weight(1f),
                                        onClick = { hockeyDialog = HockeyOperatorDialog.CLOCK })
                                    CameraRailAction(Icons.Default.Warning, "Manage penalties",
                                        modifier = Modifier.weight(1f),
                                        onClick = { hockeyDialog = HockeyOperatorDialog.PENALTIES })
                                }
                                Spacer(Modifier.height(5.dp))
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CameraRailAction(
                                    if (replayPlaying) Icons.Default.LiveTv else Icons.Default.History,
                                    if (replayPlaying) "Return to live" else
                                        (if (localReplay.enabled) "Stop local replay buffer" else "Start local replay buffer") +
                                            ". ${localReplay.error ?: localReplay.message}",
                                    modifier = Modifier.weight(1f),
                                    background = if (replayPlaying) replayErrorColor else bufferColor,
                                    onClick = {
                                        if (replayPlaying) viewModel.returnToLive() else viewModel.toggleLocalReplayBuffer()
                                    }
                                )
                                CameraRailAction(
                                    Icons.Default.Save,
                                    "Save last 10 seconds locally. ${localReplay.error ?: localReplay.message}",
                                    modifier = Modifier.weight(1f),
                                    enabled = localReplay.ready,
                                    background = saveColor,
                                    onClick = { viewModel.saveLocalReplay() }
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                repeat(3) { index ->
                                    val replay = savedReplays.getOrNull(index)
                                    val playing = replayPlaying && replay?.captureId == selectedReplayId
                                    CameraRailAction(
                                        icon = null,
                                        contentDescription = "Play saved replay ${index + 1}" +
                                            if (replay == null) ". Empty slot" else if (playing) ". Playing" else "",
                                        modifier = Modifier.weight(1f),
                                        label = "${index + 1}",
                                        background = when {
                                            playing -> replayErrorColor
                                            replay == null -> replayOffColor
                                            localReplay.preparing -> replayBusyColor
                                            else -> replayReadyColor
                                        },
                                        enabled = replay != null && !replayPlaying && !localReplay.preparing,
                                        onClick = {
                                            replay?.let {
                                                selectedReplayId = it.captureId
                                                viewModel.playSavedReplay(it.captureId)
                                            }
                                        }
                                    )
                                }
                            }

                        }
                        Spacer(Modifier.height(8.dp))

                        // Most important operator actions remain pinned at the bottom.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CameraRailAction(
                                if (appSettings.audioMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                if (appSettings.audioMuted) "Unmute audio" else "Mute audio",
                                modifier = Modifier.weight(1f),
                                selected = appSettings.audioMuted,
                                alert = appSettings.audioMuted,
                                onClick = {
                                    val muted = !appSettings.audioMuted
                                    if (hockeyState.graphic != null) hockeyViewModel.operatorClockAction(muted)
                                    viewModel.updateAudioMuted(muted)
                                }
                            )
                            CameraRailAction(
                                Icons.Default.PhotoCamera,
                                screenshotButtonDescription(screenshotPhase),
                                modifier = Modifier.weight(1f),
                                background = screenshotPhase?.let(::screenshotPhaseColor),
                                onClick = { takeScreenshot() }
                            )
                        }
                        HockeyOperatorDialogs(
                            dialog = hockeyDialog,
                            state = hockeyState,
                            viewModel = hockeyViewModel,
                            onDismiss = { hockeyDialog = null }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewStatusBar(
    streamActive: Boolean,
    readinessBlocked: Boolean,
    readinessLabel: String,
    statusLine: String,
    statusScrollState: androidx.compose.foundation.ScrollState,
    hockeyEventWarning: String?,
    hockeyRecoveryWarning: String?,
    hockeySaveWarning: String?,
    onRetryHockeySave: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0B111A))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(7.dp),
            color = when {
                streamActive -> Color(0xFFB42332)
                readinessBlocked -> Color(0xFF6B4B12)
                else -> Color(0xFF172331)
            }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    Modifier
                        .size(5.dp)
                        .background(
                            when {
                                streamActive -> Color.White
                                readinessBlocked -> Color(0xFFFFC14D)
                                else -> Color(0xFF55D98A)
                            },
                            CircleShape
                        )
                )
                Text(
                    readinessLabel,
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp
                )
            }
        }
        HockeyRecoveryWarning(hockeyRecoveryWarning)
        HockeySaveWarning(hockeySaveWarning, onRetryHockeySave)
        HockeyEventWarning(hockeyEventWarning)
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(statusScrollState)
        ) {
            Text(
                statusLine,
                color = Color(0xFFD7E0EA),
                fontSize = 11.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
