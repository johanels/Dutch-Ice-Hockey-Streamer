package com.example.dutch_ice_hockey_streamer

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalLensFacing
import androidx.camera.lifecycle.ProcessCameraProvider
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A selectable camera: either a logical camera exposed by CameraX, or one physical lens
 * (ultra-wide, telephoto, ...) inside a logical multi-camera.
 */
data class CameraOption(
    val logicalId: String,
    val physicalId: String?,
    val lensFacing: Int,
    val focalLength35mm: Int?,
    val megapixels: Int?,
    val label: String
) {
    val key: String get() = if (physicalId == null) logicalId else "$logicalId/$physicalId"

    @OptIn(ExperimentalCamera2Interop::class)
    fun selector(usePhysical: Boolean = true): CameraSelector =
        CameraSelector.Builder()
            .addCameraFilter { infos -> infos.filter { Camera2CameraInfo.from(it).cameraId == logicalId } }
            .apply { if (usePhysical && physicalId != null) setPhysicalCameraId(physicalId) }
            .build()
}

private const val FULL_FRAME_DIAGONAL_MM = 43.27f

@OptIn(ExperimentalCamera2Interop::class, ExperimentalLensFacing::class)
fun enumerateCameraOptions(context: Context, provider: ProcessCameraProvider): List<CameraOption> {
    val manager = context.getSystemService(CameraManager::class.java)
    val logicalIds = provider.availableCameraInfos.map { Camera2CameraInfo.from(it).cameraId }
    val options = mutableListOf<CameraOption>()

    for ((index, info) in provider.availableCameraInfos.withIndex()) {
        val logicalId = logicalIds[index]
        val chars = runCatching { manager.getCameraCharacteristics(logicalId) }.getOrNull() ?: continue
        val facing = cameraXFacing(info, chars)
        if (facing == CameraSelector.LENS_FACING_FRONT) continue
        val physicalIds = chars.physicalCameraIds.filter { it !in logicalIds }
        val multi = physicalIds.size > 1
        val logicalFocal = focalLength35mm(chars)
        options += CameraOption(
            logicalId, null, facing, logicalFocal, megapixels(chars),
            label = buildLabel(facing, logicalFocal, megapixels(chars), if (multi) "auto" else null)
        )
        if (multi) {
            for (physicalId in physicalIds) {
                val physChars = runCatching { manager.getCameraCharacteristics(physicalId) }
                    .onFailure { Log.w("CameraOptions", "No characteristics for $physicalId", it) }
                    .getOrNull() ?: continue
                val focal = focalLength35mm(physChars)
                val megapixels = megapixels(physChars)
                options += CameraOption(
                    logicalId, physicalId, facing, focal, megapixels,
                    buildLabel(facing, focal, megapixels, null)
                )
            }
        }
    }

    val facingOrder = listOf(
        CameraSelector.LENS_FACING_BACK,
        CameraSelector.LENS_FACING_EXTERNAL
    )
    return options.sortedWith(
        compareBy(
            { facingOrder.indexOf(it.lensFacing).let { i -> if (i < 0) facingOrder.size else i } },
            { if (it.physicalId == null) 0 else 1 },
            { it.focalLength35mm ?: Int.MAX_VALUE }
        )
    )
}

/** Drops the duplicate logical-camera entry when physical lenses are selectable. */
fun List<CameraOption>.switchableOptions(): List<CameraOption> =
    filter { option ->
        option.physicalId != null || none { it.logicalId == option.logicalId && it.physicalId != null }
    }.sortedWith(
        compareBy(
            { switchOrder(it.focalLength35mm) },
            { it.focalLength35mm ?: Int.MAX_VALUE }
        )
    )

/** Resolves the saved selection, falling back to the first camera facing [lensFacing]. */
fun List<CameraOption>.resolve(cameraId: String, lensFacing: Int): CameraOption? =
    firstOrNull { it.key == cameraId }
        ?: firstOrNull { it.lensFacing == lensFacing && it.physicalId == null }
        ?: firstOrNull()

@OptIn(ExperimentalLensFacing::class)
private fun cameraXFacing(info: CameraInfo, chars: CameraCharacteristics): Int =
    when (chars.get(CameraCharacteristics.LENS_FACING)) {
        CameraCharacteristics.LENS_FACING_FRONT -> CameraSelector.LENS_FACING_FRONT
        CameraCharacteristics.LENS_FACING_BACK -> CameraSelector.LENS_FACING_BACK
        CameraCharacteristics.LENS_FACING_EXTERNAL -> CameraSelector.LENS_FACING_EXTERNAL
        else -> info.lensFacing
    }

private fun focalLength35mm(chars: CameraCharacteristics): Int? {
    val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: return null
    val size = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
    val diagonal = sqrt(size.width * size.width + size.height * size.height)
    if (diagonal <= 0f) return null
    return (focal * FULL_FRAME_DIAGONAL_MM / diagonal).roundToInt()
}

private fun megapixels(chars: CameraCharacteristics): Int? {
    val size = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION)
        ?: chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        ?: return null
    return (size.width.toLong() * size.height / 1_000_000L).toInt()
}

private fun switchOrder(focalLength35mm: Int?): Int = when {
    focalLength35mm == null -> 4
    focalLength35mm in 18..40 -> 0
    focalLength35mm < 18 -> 1
    focalLength35mm <= 85 -> 2
    else -> 3
}

@OptIn(ExperimentalLensFacing::class)
private fun buildLabel(facing: Int, focal35mm: Int?, megapixels: Int?, suffix: String?): String {
    val facingName = when (facing) {
        CameraSelector.LENS_FACING_FRONT -> "Front"
        CameraSelector.LENS_FACING_EXTERNAL -> "External"
        else -> "Back"
    }
    val kind = when {
        focal35mm == null -> "Camera"
        focal35mm < 18 -> "Ultra-Wide Camera"
        focal35mm > 85 -> "Periscope Telephoto (${zoomMultiplier(focal35mm)}x Zoom)"
        focal35mm > 40 -> "Telephoto (${zoomMultiplier(focal35mm)}x Zoom)"
        megapixels != null && megapixels >= 100 -> "Main (Wide) Camera"
        else -> "Wide Camera"
    }
    return buildString {
        append(facingName).append(' ')
        if (megapixels != null) append(megapixels).append(" MP ")
        append(kind)
        if (focal35mm != null) append(" · ${focal35mm}mm")
        if (suffix != null) append(" · $suffix")
    }
}

private fun zoomMultiplier(focalLength35mm: Int): Int =
    (focalLength35mm / 22f).roundToInt().coerceAtLeast(1)
