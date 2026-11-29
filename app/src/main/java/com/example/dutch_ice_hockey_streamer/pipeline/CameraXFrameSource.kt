package com.example.dutch_ice_hockey_streamer.pipeline

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.impl.Observable
import androidx.camera.video.MediaSpec
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapabilities
import androidx.camera.video.VideoOutput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor

/**
 * CameraX's half of the pipeline: hands the compositor's camera `Surface` to `VideoCapture` so the
 * sensor writes straight into the compositor's external texture.
 *
 * There is no intermediate encoder or bitmap here. CameraX reports the rotation and mirroring the
 * consumer still has to apply through `SurfaceRequest.TransformationInfo`; the compositor folds both
 * into its own draw pass, so nothing is copied or rotated twice.
 *
 * An idle [Recorder] supplies CameraX's media capabilities. The capture builder sets an exact custom
 * resolution, including 1440p, which has no CameraX quality preset. Keeping the recorder's default
 * quality selector lets CameraX honor that custom resolution.
 */
class CameraXFrameSource(private val compositor: FrameCompositor) : VideoOutput {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { mainHandler.post(it) }

    private val _active = MutableStateFlow(false)

    /** True while the compositor needs camera frames; the camera binding must include VideoCapture. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /**
     * The camera the caller actually bound. A logical camera and its physical lens can expose
     * different frame-rate ranges, so the encoder cadence is derived from this rather than from the
     * configured id.
     */
    @Volatile
    var boundCameraId: String? = null

    private val specProvider: Recorder = Recorder.Builder().build()

    @SuppressLint("RestrictedApi")
    override fun isQualitySelectorDefault(): Boolean = true

    @SuppressLint("RestrictedApi")
    override fun getMediaSpec(): Observable<MediaSpec> = specProvider.mediaSpec

    @SuppressLint("RestrictedApi")
    override fun getMediaCapabilities(cameraInfo: CameraInfo, sessionType: Int): VideoCapabilities =
        specProvider.getMediaCapabilities(cameraInfo, sessionType)

    override fun onSurfaceRequested(request: SurfaceRequest) {
        val surface = compositor.cameraSurface
        Log.i(TAG, "Surface requested ${request.resolution}: active=${_active.value} surface=$surface valid=${surface?.isValid}")
        if (!_active.value || surface == null) {
            request.willNotProvideSurface()
            return
        }
        val size = request.resolution
        compositor.updateCameraResolution(size.width, size.height)
        val cameraInfo = cameraInfoOf(request)
        request.setTransformationInfoListener(mainExecutor) { info ->
            compositor.updateTransformation(
                rotation = info.rotationDegrees,
                isMirroring = info.isMirroring,
                hasCameraTransform = info.hasCameraTransform(),
                sensorRotationDegrees = cameraInfo?.sensorRotationDegrees ?: 0,
                isFrontLens = cameraInfo?.lensFacing == CameraSelector.LENS_FACING_FRONT
            )
        }
        // One Surface is reused for the whole session; the compositor owns its lifetime.
        request.provideSurface(surface, mainExecutor) { }
    }

    /** The requesting camera is only exposed through CameraX's internal API. */
    @SuppressLint("RestrictedApi")
    private fun cameraInfoOf(request: SurfaceRequest): CameraInfo? = runCatching { request.camera.cameraInfo }.getOrNull()

    fun setActive(active: Boolean) {
        _active.value = active
    }

    /** Released when the compositor goes away so CameraX stops asking for frames. */
    fun detach() {
        _active.value = false
    }

    private companion object {
        const val TAG = "CameraXFrameSource"
    }
}