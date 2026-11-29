package com.example.dutch_ice_hockey_streamer.pipeline

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.util.Range

/** An AE FPS range without the Android dependency, so the ranking can be unit tested on the JVM. */
data class FpsRange(val lower: Int, val upper: Int) {
    val isFixed: Boolean get() = lower == upper

    fun toRange(): Range<Int> = Range(lower, upper)
}

/**
 * Chooses the auto-exposure FPS range that locks the sensor cadence to the requested frame rate.
 *
 * A streaming pipeline is only as steady as its capture interval, so a *fixed* range (`lower ==
 * upper`) is strongly preferred: a variable range lets the camera halve the frame rate in low light,
 * which silently halves the encoded video too.
 *
 * The range is handed straight to `VideoCapture.Builder.setTargetFrameRate`, which CameraX turns into
 * `CONTROL_AE_TARGET_FPS_RANGE` for us: `Camera2Interop.Extender` cannot be used here because a
 * `VideoCapture.Builder` is not an `ExtendableBuilder`.
 */
object CaptureFpsRange {

    private const val TAG = "CaptureFpsRange"

    /** Reads the AE ranges the given camera supports, or null when it cannot be determined. */
    fun availableRanges(context: Context, cameraId: String?): Array<Range<Int>>? {
        if (cameraId.isNullOrBlank()) return null
        return try {
            context.getSystemService(CameraManager::class.java)
                .getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        } catch (e: Exception) {
            // A device without camera2 interop reports nothing here; that is not fatal.
            Log.w(TAG, "No AE FPS ranges for camera $cameraId", e)
            null
        }
    }

    /** The camera's ranges as a plain list, dropping entries that could not be honoured anyway. */
    fun candidates(available: Array<Range<Int>>?): List<FpsRange> =
        available.orEmpty().map { FpsRange(it.lower, it.upper) }.filter { it.lower > 0 && it.upper >= it.lower }

    /**
     * Ranks [candidates] against [targetFps] and returns the best one, or null when there is none, in
     * which case the caller should leave the frame rate to CameraX.
     *
     * Preference order:
     *  1. a fixed range exactly at the target,
     *  2. the lowest fixed range above the target, so nothing is encoded slower than requested,
     *  3. the highest fixed range below the target,
     *  4. a variable range whose *floor* is at the target, so the rate can only go higher,
     *  5. the variable range with the highest ceiling.
     */
    fun rank(candidates: List<FpsRange>, targetFps: Int): FpsRange? {
        if (candidates.isEmpty() || targetFps <= 0) return null

        val fixed = candidates.filter { it.isFixed }
        fixed.firstOrNull { it.lower == targetFps }?.let { return it }
        fixed.filter { it.lower >= targetFps }.minByOrNull { it.lower }?.let { return it }
        fixed.maxByOrNull { it.lower }?.let { return it }

        val variable = candidates.filter { !it.isFixed }
        // A floor at the target guarantees the cadence; among those, prefer the highest ceiling.
        variable.filter { it.lower == targetFps }.maxByOrNull { it.upper }?.let { return it }
        return variable.maxByOrNull { it.upper }
    }

    /** Locks the ceiling to the requested streaming rate before falling back to [rank]. */
    fun streamingRange(candidates: List<FpsRange>, targetFps: Int): FpsRange? =
        candidates.filter { it.upper == targetFps }
            .maxByOrNull { it.lower } ?: rank(candidates, targetFps)

    /** Selects the same cadence for capture and encoding; null means "let CameraX decide". */
    fun select(available: Array<Range<Int>>?, targetFps: Int): Range<Int>? =
        streamingRange(candidates(available), targetFps)?.toRange()

    /**
     * The cadence the sensor will actually deliver, from the ceiling of the selected range. The
     * encoder's frame rate has to match this or the muxed timestamps drift.
     */
    fun effectiveFps(ceiling: Int?, targetFps: Int): Int =
        ceiling?.takeIf { it > 0 } ?: targetFps.coerceAtLeast(1)
}