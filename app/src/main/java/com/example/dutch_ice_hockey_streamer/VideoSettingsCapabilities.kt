package com.example.dutch_ice_hockey_streamer

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalLensFacing

val VIDEO_RESOLUTIONS = linkedMapOf(
    "720p" to (1280 to 720),
    "1080p" to (1920 to 1080),
    "1440p" to (2560 to 1440),
    "2160p" to (3840 to 2160)
)

fun avcProfile(label: String): Int? = when (label) {
    "High Profile" -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
    "Medium Profile" -> MediaCodecInfo.CodecProfileLevel.AVCProfileMain
    "Low Profile" -> MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
    else -> null
}

internal fun supportedStreamingFrameRates(
    availableCeilings: Set<Int>,
    minFrameDurationNs: Long,
    encoderSupports: (Int) -> Boolean
): List<Int> = listOf(30, 60, 120).filter { fps ->
    fps in availableCeilings &&
        (minFrameDurationNs == 0L || minFrameDurationNs <= 1_000_000_000L / fps + 1L) &&
        encoderSupports(fps)
}

data class VideoSettingsCapabilities(
    val cameraKey: String = "",
    val frameRates: Map<String, List<Int>> = emptyMap(),
    val unverifiedFrameRates: Map<String, List<Int>> = emptyMap(),
    val profiles: Map<Pair<String, Int>, List<String>> = emptyMap(),
    val focusModes: List<String> = emptyList(),
    val whiteBalances: List<String> = emptyList(),
    val antiFlickerModes: List<String> = emptyList(),
    val exposureRange: IntRange? = null,
    val eis: Boolean = false,
    val ois: Boolean = false,
    val error: String? = null
) {
    val resolutions: List<String> get() = frameRates.keys.toList()
    fun encoderProfiles(size: String, fps: Int): List<String> = profiles[size to fps].orEmpty()

    fun withVerifiedRates(codec: String, verified: Set<String>): VideoSettingsCapabilities {
        val rates = frameRates.toMutableMap()
        val unverified = unverifiedFrameRates.mapValues { (size, candidates) ->
            val confirmed = candidates.filter { videoRateKey(cameraKey, codec, size, it) in verified }
            if (confirmed.isNotEmpty()) rates[size] = (rates[size].orEmpty() + confirmed).distinct().sorted()
            candidates - confirmed.toSet()
        }
        return copy(frameRates = rates, unverifiedFrameRates = unverified)
    }

    fun normalize(settings: AppSettings): AppSettings {
        val size = settings.videoSize.takeIf { it in resolutions } ?: resolutions.lastOrNull()
            ?: settings.videoSize
        val rates = frameRates[size].orEmpty()
        val fps = settings.framerate.takeIf { it in rates } ?: rates.lastOrNull() ?: settings.framerate
        fun option(value: String, choices: List<String>, default: String) =
            value.takeIf { it in choices } ?: default.takeIf { it in choices } ?: choices.firstOrNull() ?: default
        return settings.copy(
            videoSize = size,
            framerate = fps,
            focusMode = option(settings.focusMode, focusModes, "Auto"),
            whiteBalance = option(settings.whiteBalance, whiteBalances, "Auto"),
            antiFlicker = option(settings.antiFlicker, antiFlickerModes, "50Hz"),
            exposureCompensation = exposureRange?.let { settings.exposureCompensation.coerceIn(it) } ?: 0,
            encoderParameters = option(settings.encoderParameters, encoderProfiles(size, fps), "High Profile"),
            electronicImageStabilization = settings.electronicImageStabilization && eis,
            opticalImageStabilization = settings.opticalImageStabilization && ois
        )
    }

}

fun videoRateKey(cameraKey: String, codec: String, size: String, fps: Int): String =
    "$cameraKey|$codec|$size|$fps"

class VideoSettingsCapabilitiesProvider(private val context: Context) {
    private val cache = mutableMapOf<Triple<String, Int, String>, VideoSettingsCapabilities>()

    @Synchronized
    fun forCamera(cameraKey: String, lensFacing: Int, codec: String): VideoSettingsCapabilities {
        val key = Triple(cameraKey, lensFacing, codec)
        cache[key]?.let { return it }
        val capabilities = try {
            read(cameraKey, lensFacing, codec)
        } catch (e: android.hardware.camera2.CameraAccessException) {
            failure(e)
        } catch (e: IllegalArgumentException) {
            failure(e)
        } catch (e: SecurityException) {
            failure(e)
        }
        if (capabilities.error == null) cache[key] = capabilities
        return capabilities
    }

    private fun failure(e: Exception): VideoSettingsCapabilities {
        Log.e("VideoSettings", "Unable to read video capabilities", e)
        return VideoSettingsCapabilities(error = "Unable to read device video capabilities: ${e.message}")
    }

    @OptIn(ExperimentalLensFacing::class)
    private fun read(cameraKey: String, lensFacing: Int, codec: String): VideoSettingsCapabilities {
        val manager = context.getSystemService(CameraManager::class.java)
        val facing = when (lensFacing) {
            CameraSelector.LENS_FACING_FRONT -> CameraCharacteristics.LENS_FACING_FRONT
            CameraSelector.LENS_FACING_EXTERNAL -> CameraCharacteristics.LENS_FACING_EXTERNAL
            else -> CameraCharacteristics.LENS_FACING_BACK
        }
        val id = cameraKey.takeIf { it.isNotBlank() }?.substringAfter('/')
            ?: manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing
            } ?: manager.cameraIdList.firstOrNull()
            ?: return VideoSettingsCapabilities(error = "No camera available")
        val chars = manager.getCameraCharacteristics(id)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return VideoSettingsCapabilities(error = "Camera does not report video sizes")
        val sizes = map.getOutputSizes(SurfaceTexture::class.java).orEmpty().toSet()
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val mime = if (codec.equals("H265", true) || codec.equals("HEVC", true)) {
            MediaFormat.MIMETYPE_VIDEO_HEVC
        } else MediaFormat.MIMETYPE_VIDEO_AVC
        val encoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && it.supportedTypes.any { type -> type.equals(mime, true) } }
            .map { it.getCapabilitiesForType(mime) }
            .filter { MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in it.colorFormats }
        val rates = linkedMapOf<String, List<Int>>()
        val unverifiedRates = linkedMapOf<String, List<Int>>()
        val profiles = mutableMapOf<Pair<String, Int>, List<String>>()
        for ((label, dimensions) in VIDEO_RESOLUTIONS) {
            val (width, height) = dimensions
            val size = Size(width, height)
            if (size !in sizes) continue
            val duration = map.getOutputMinFrameDuration(SurfaceTexture::class.java, size)
            // Constrained high-speed ranges require a different capture session; do not advertise
            // them as normal streaming rates.
            val supportedRates = supportedStreamingFrameRates(ranges.map { it.upper }.toSet(), duration) { fps ->
                encoders.any { it.videoCapabilities?.areSizeAndRateSupported(width, height, fps.toDouble()) == true }
            }
            // Candidates still require a normal AE range and a capable encoder. The duration is
            // only bypassed after a separate real capture session proves the requested cadence.
            val candidates = supportedStreamingFrameRates(ranges.map { it.upper }.toSet(), 0) { fps ->
                encoders.any { it.videoCapabilities?.areSizeAndRateSupported(width, height, fps.toDouble()) == true }
            }
            if (supportedRates.isNotEmpty()) rates[label] = supportedRates
            unverifiedRates[label] = candidates - supportedRates.toSet()
            for (fps in candidates) {
                profiles[label to fps] = if (mime == MediaFormat.MIMETYPE_VIDEO_AVC) {
                    listOf("High Profile", "Medium Profile", "Low Profile").filter { profile ->
                        encoders.any {
                            it.videoCapabilities?.areSizeAndRateSupported(width, height, fps.toDouble()) == true &&
                                it.profileLevels.any { level -> level.profile == avcProfile(profile) }
                        }
                    }
                } else emptyList()
            }
        }
        fun supported(choices: List<Pair<String, Int>>, modes: IntArray?) =
            choices.filter { it.second in (modes ?: intArrayOf()) }.map { it.first }
        val af = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
        val focus = buildList {
            if (CameraCharacteristics.CONTROL_AF_MODE_CONTINUOUS_VIDEO in af ||
                CameraCharacteristics.CONTROL_AF_MODE_AUTO in af) add("Auto")
            if (CameraCharacteristics.CONTROL_AF_MODE_OFF in af &&
                (chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f) add("Manual")
        }
        val exposure = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let {
            maxOf(-5, it.lower)..minOf(5, it.upper)
        }?.takeIf { it.first < it.last }
        return VideoSettingsCapabilities(
            cameraKey = cameraKey.takeIf { it.isNotBlank() } ?: id,
            frameRates = rates,
            unverifiedFrameRates = unverifiedRates,
            profiles = profiles,
            focusModes = focus,
            whiteBalances = supported(
                listOf("Auto" to CameraCharacteristics.CONTROL_AWB_MODE_AUTO,
                    "Daylight" to CameraCharacteristics.CONTROL_AWB_MODE_DAYLIGHT,
                    "Cloudy" to CameraCharacteristics.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
                    "Fluorescent" to CameraCharacteristics.CONTROL_AWB_MODE_FLUORESCENT),
                chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
            ),
            antiFlickerModes = supported(
                listOf("Disable" to CameraCharacteristics.CONTROL_AE_ANTIBANDING_MODE_OFF,
                    "50Hz" to CameraCharacteristics.CONTROL_AE_ANTIBANDING_MODE_50HZ,
                    "60Hz" to CameraCharacteristics.CONTROL_AE_ANTIBANDING_MODE_60HZ),
                chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
            ),
            exposureRange = exposure,
            eis = CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_ON in
                (chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf()),
            ois = CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON in
                (chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()),
            error = if (rates.isEmpty()) "No supported streaming resolution and frame rate available" else null
        )
    }
}
