package com.example.dutch_ice_hockey_streamer

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.graphics.ImageFormat
import android.util.Size
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import java.util.Locale
import kotlin.math.sqrt

data class CameraApiReport(
    val publicCameraIds: List<String>,
    val sensors: List<CameraSensorReport>
)

data class CameraSensorReport(
    val id: String,
    val parentId: String?,
    val facing: String,
    val pixelArray: String?,
    val megapixels: String?,
    val maximumResolutionPixelArray: String?,
    val maximumResolutionMegapixels: String?,
    val focalLengths: String?,
    val equivalentFocalLengths: String?,
    val maxDigitalZoom: String?,
    val capabilities: List<String>,
    val videoOutputSizes: List<String>,
    val maximumResolutionJpegSizes: List<String>,
    val error: String? = null
)

fun readCameraApiReport(context: Context): CameraApiReport {
    val manager = context.getSystemService(CameraManager::class.java)
    val publicIds = manager.cameraIdList.toList()
    val publicIdSet = publicIds.toSet()
    val sensors = mutableListOf<CameraSensorReport>()

    for (cameraId in publicIds) {
        val characteristics = try {
            manager.getCameraCharacteristics(cameraId)
        } catch (e: CameraAccessException) {
            Log.e("CameraApiReport", "Unable to read camera $cameraId", e)
            sensors += CameraSensorReport(
                id = cameraId,
                parentId = null,
                facing = "Unknown",
                pixelArray = null,
                megapixels = null,
                maximumResolutionPixelArray = null,
                maximumResolutionMegapixels = null,
                focalLengths = null,
                equivalentFocalLengths = null,
                maxDigitalZoom = null,
                capabilities = emptyList(),
                videoOutputSizes = emptyList(),
                maximumResolutionJpegSizes = emptyList(),
                error = e.message ?: "Camera characteristics unavailable"
            )
            continue
        } catch (e: SecurityException) {
            Log.e("CameraApiReport", "Permission denied reading camera $cameraId", e)
            sensors += failedSensorReport(cameraId, null, e.message ?: "Camera permission denied")
            continue
        } catch (e: IllegalArgumentException) {
            Log.e("CameraApiReport", "Invalid camera ID $cameraId", e)
            sensors += failedSensorReport(cameraId, null, e.message ?: "Invalid camera ID")
            continue
        }

        sensors += cameraSensorReport(cameraId, null, characteristics)
        for (physicalId in characteristics.physicalCameraIds.filter { it !in publicIdSet }) {
            val physicalCharacteristics = try {
                manager.getCameraCharacteristics(physicalId)
            } catch (e: CameraAccessException) {
                Log.e("CameraApiReport", "Unable to read physical camera $physicalId", e)
                sensors += failedSensorReport(physicalId, cameraId, e.message ?: "Camera characteristics unavailable")
                continue
            } catch (e: SecurityException) {
                Log.e("CameraApiReport", "Permission denied reading physical camera $physicalId", e)
                sensors += failedSensorReport(physicalId, cameraId, e.message ?: "Camera permission denied")
                continue
            } catch (e: IllegalArgumentException) {
                Log.e("CameraApiReport", "Invalid physical camera ID $physicalId", e)
                sensors += failedSensorReport(physicalId, cameraId, e.message ?: "Invalid camera ID")
                continue
            }
            sensors += cameraSensorReport(physicalId, cameraId, physicalCharacteristics)
        }
    }
    return CameraApiReport(publicIds, sensors)
}

private fun failedSensorReport(id: String, parentId: String?, message: String) = CameraSensorReport(
    id = id,
    parentId = parentId,
    facing = "Unknown",
    pixelArray = null,
    megapixels = null,
    maximumResolutionPixelArray = null,
    maximumResolutionMegapixels = null,
    focalLengths = null,
    equivalentFocalLengths = null,
    maxDigitalZoom = null,
    capabilities = emptyList(),
    videoOutputSizes = emptyList(),
    maximumResolutionJpegSizes = emptyList(),
    error = message
)

private fun cameraSensorReport(
    id: String,
    parentId: String?,
    characteristics: CameraCharacteristics
): CameraSensorReport {
    val pixelArray = characteristics.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
    val pixelCount = pixelArray?.let { it.width.toLong() * it.height }
    val maximumResolutionPixelArray =
        characteristics.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION)
    val maximumResolutionPixelCount = maximumResolutionPixelArray?.let { it.width.toLong() * it.height }
    val focalLengths = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        ?.toList()
    val physicalSize = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
    val equivalentFocalLengths = if (focalLengths != null && physicalSize != null) {
        val sensorDiagonal = sqrt(
            physicalSize.width * physicalSize.width + physicalSize.height * physicalSize.height
        )
        if (sensorDiagonal > 0f) {
            focalLengths.map { focal ->
                (focal * 43.27f / sensorDiagonal).toInt()
            }.distinct()
        } else null
    } else null
    val streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    val videoSizes = streamMap?.getOutputSizes(SurfaceTexture::class.java)
        .orEmpty()
        .sortedByDescending { it.width.toLong() * it.height }
        .map(Size::toString)
    val maximumResolutionJpegSizes =
        characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            ?.getOutputSizes(ImageFormat.JPEG)
            .orEmpty()
            .sortedByDescending { it.width.toLong() * it.height }
            .map(Size::toString)
    val capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        ?: intArrayOf()
    val capabilityNames = capabilities.map { "${cameraCapabilityName(it)} ($it)" }
    val facing = when (characteristics.get(CameraCharacteristics.LENS_FACING)) {
        CameraCharacteristics.LENS_FACING_BACK -> "Back"
        CameraCharacteristics.LENS_FACING_FRONT -> "Front"
        CameraCharacteristics.LENS_FACING_EXTERNAL -> "External"
        else -> "Unknown"
    }

    return CameraSensorReport(
        id = id,
        parentId = parentId,
        facing = facing,
        pixelArray = pixelArray?.let { "${it.width} × ${it.height}" },
        megapixels = pixelCount?.let { String.format(Locale.US, "%.1f MP", it / 1_000_000.0) },
        maximumResolutionPixelArray = maximumResolutionPixelArray?.let { "${it.width} × ${it.height}" },
        maximumResolutionMegapixels = maximumResolutionPixelCount?.let {
            String.format(Locale.US, "%.1f MP", it / 1_000_000.0)
        },
        focalLengths = focalLengths?.joinToString { String.format(Locale.US, "%.1f mm", it) },
        equivalentFocalLengths = equivalentFocalLengths?.joinToString { "~${it} mm" },
        maxDigitalZoom = characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)
            ?.let { String.format(Locale.US, "%.1fx", it) },
        capabilities = capabilityNames,
        videoOutputSizes = videoSizes,
        maximumResolutionJpegSizes = maximumResolutionJpegSizes
    )
}

private fun cameraCapabilityName(capability: Int): String = when (capability) {
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE -> "Backward-compatible capture"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR -> "Manual sensor controls"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING -> "Manual post-processing"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW -> "RAW"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA -> "Logical multi-camera"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT -> "Depth output"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO -> "High-speed video"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR -> "Ultra-high-resolution sensor"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING -> "Private reprocessing"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING -> "YUV reprocessing"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE -> "Burst capture"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MOTION_TRACKING -> "Motion tracking"
    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME -> "Monochrome"
    else -> "Unknown capability"
}
