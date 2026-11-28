package com.example.dutch_ice_hockey_streamer

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import com.example.dutch_ice_hockey_streamer.pipeline.CaptureFpsRange
import com.google.common.util.concurrent.ListenableFuture

@OptIn(ExperimentalCamera2Interop::class)
fun applyCameraVideoSettings(
    control: CameraControl,
    info: CameraInfo,
    settings: AppSettings
): ListenableFuture<Void?> {
    val cameraInfo = Camera2CameraInfo.from(info)
    val options = CaptureRequestOptions.Builder()
    // CameraX can clamp its request to a conservative stream-duration limit, even after a real
    // capture probe verified a faster normal AE range. Apply the validated selection explicitly.
    val ranges = cameraInfo.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
    CaptureFpsRange.select(ranges, settings.framerate)?.let {
        options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
    }
    val afModes = cameraInfo.getCameraCharacteristic(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
    val af = if (settings.focusMode == "Manual") CaptureRequest.CONTROL_AF_MODE_OFF
        else if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in afModes) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
        else CaptureRequest.CONTROL_AF_MODE_AUTO
    if (af in afModes) {
        options.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, af)
        if (settings.focusMode == "Manual") {
            options.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
        }
    }
    val wb = when (settings.whiteBalance) {
        "Daylight" -> CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT
        "Cloudy" -> CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
        "Fluorescent" -> CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
        else -> CaptureRequest.CONTROL_AWB_MODE_AUTO
    }
    if (wb in (cameraInfo.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf())) {
        options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, wb)
    }
    val flicker = when (settings.antiFlicker) {
        "50Hz" -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ
        "60Hz" -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_60HZ
        else -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_OFF
    }
    if (flicker in (cameraInfo.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES) ?: intArrayOf())) {
        options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, flicker)
    }
    val eis = if (settings.electronicImageStabilization) CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
        else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
    if (eis in (cameraInfo.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf())) {
        options.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, eis)
    }
    val ois = if (settings.opticalImageStabilization) CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
        else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
    if (ois in (cameraInfo.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf())) {
        options.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, ois)
    }
    return Camera2CameraControl.from(control).setCaptureRequestOptions(options.build())
}
