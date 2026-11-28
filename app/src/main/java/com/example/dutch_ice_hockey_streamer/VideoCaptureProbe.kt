package com.example.dutch_ice_hockey_streamer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

data class VideoCaptureProbeResult(val supported: Boolean, val measuredFps: Double, val message: String)

internal fun measuredCaptureFps(timestamps: List<Long>): Double {
    if (timestamps.size < 2) return 0.0
    val elapsed = timestamps.last() - timestamps.first()
    return if (elapsed > 0) (timestamps.size - 1) * 1_000_000_000.0 / elapsed else 0.0
}

/**
 * A short, isolated camera2 recording session using GPU/video buffers, like the real pipeline.
 * No settings change until sensor timestamps demonstrate at least 95% of the requested cadence.
 */
class VideoCaptureProbe(private val context: Context) {
    @SuppressLint("MissingPermission")
    suspend fun run(cameraKey: String, width: Int, height: Int, fps: Int): VideoCaptureProbeResult =
        suspendCancellableCoroutine { continuation ->
            val thread = HandlerThread("VideoCaptureProbe").apply { start() }
            val handler = Handler(thread.looper)
            val executor = Executor { handler.post(it) }
            var camera: CameraDevice? = null
            var session: CameraCaptureSession? = null
            var reader: ImageReader? = null
            var finished = false
            val stamps = mutableListOf<Long>()
            var firstStamp = 0L

            fun finish(result: VideoCaptureProbeResult) {
                if (finished) return
                finished = true
                handler.removeCallbacksAndMessages(null)
                session?.close()
                camera?.close()
                reader?.close()
                thread.quitSafely()
                if (continuation.isActive) continuation.resume(result)
            }

            continuation.invokeOnCancellation {
                handler.post { finish(VideoCaptureProbeResult(false, 0.0, "Capture check cancelled")) }
            }
            handler.postDelayed({
                finish(VideoCaptureProbeResult(false, measuredCaptureFps(stamps), "Camera did not deliver enough frames before the capture check timed out"))
            }, 12_000)
            handler.post {
                try {
                    val manager = context.getSystemService(CameraManager::class.java)
                    val logicalId = cameraKey.substringBefore('/')
                    val physicalId = cameraKey.substringAfter('/', "").takeIf { it.isNotEmpty() }
                    val chars = manager.getCameraCharacteristics(physicalId ?: logicalId)
                    val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
                    val range = ranges.filter { it.upper == fps }.maxByOrNull { it.lower }
                    if (range == null) {
                        finish(VideoCaptureProbeResult(false, 0.0, "Camera does not advertise a $fps fps capture range"))
                        return@post
                    }
                    val outputReader = ImageReader.newInstance(
                        width, height, ImageFormat.PRIVATE, 3,
                        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_VIDEO_ENCODE
                    )
                    reader = outputReader
                    outputReader.setOnImageAvailableListener({ images -> images.acquireLatestImage()?.close() }, handler)
                    manager.openCamera(logicalId, object : CameraDevice.StateCallback() {
                        override fun onOpened(device: CameraDevice) {
                            if (finished) {
                                device.close()
                                return
                            }
                            camera = device
                            try {
                                val output = OutputConfiguration(outputReader.surface)
                                physicalId?.let { output.setPhysicalCameraId(it) }
                                device.createCaptureSession(SessionConfiguration(
                                    SessionConfiguration.SESSION_REGULAR, listOf(output), executor,
                                    object : CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(configured: CameraCaptureSession) {
                                            if (finished) {
                                                configured.close()
                                                return
                                            }
                                            session = configured
                                            try {
                                                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                                    addTarget(outputReader.surface)
                                                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                                    set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(range.lower, range.upper))
                                                }.build()
                                                configured.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                                                    override fun onCaptureCompleted(
                                                        captureSession: CameraCaptureSession,
                                                        request: CaptureRequest,
                                                        result: TotalCaptureResult
                                                    ) {
                                                        if (finished) return
                                                        val stamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
                                                        if (firstStamp == 0L) firstStamp = stamp
                                                        // Let AE and the sensor settle before measuring three seconds.
                                                        if (stamp - firstStamp < 1_000_000_000L) return
                                                        if (stamps.isNotEmpty() && stamp <= stamps.last()) return
                                                        stamps += stamp
                                                        if (stamp - stamps.first() >= 3_000_000_000L) {
                                                            val measured = measuredCaptureFps(stamps)
                                                            val supported = measured >= fps * 0.95
                                                            finish(VideoCaptureProbeResult(
                                                                supported, measured,
                                                                if (supported) "Verified ${width}x$height at %.1f fps".format(measured)
                                                                else "Camera delivered %.1f fps, below the required $fps fps".format(measured)
                                                            ))
                                                        }
                                                    }
                                                }, handler)
                                            } catch (e: android.hardware.camera2.CameraAccessException) {
                                                finish(VideoCaptureProbeResult(false, 0.0, "Capture check failed: ${e.message}"))
                                            } catch (e: IllegalArgumentException) {
                                                finish(VideoCaptureProbeResult(false, 0.0, "Capture configuration rejected: ${e.message}"))
                                            }
                                        }

                                        override fun onConfigureFailed(configured: CameraCaptureSession) {
                                            configured.close()
                                            finish(VideoCaptureProbeResult(false, 0.0, "Camera rejected ${width}x$height at $fps fps"))
                                        }
                                    }
                                ))
                            } catch (e: android.hardware.camera2.CameraAccessException) {
                                finish(VideoCaptureProbeResult(false, 0.0, "Capture check failed: ${e.message}"))
                            } catch (e: IllegalArgumentException) {
                                finish(VideoCaptureProbeResult(false, 0.0, "Capture configuration rejected: ${e.message}"))
                            }
                        }

                        override fun onDisconnected(device: CameraDevice) {
                            device.close()
                            finish(VideoCaptureProbeResult(false, 0.0, "Camera disconnected during the capture check"))
                        }

                        override fun onError(device: CameraDevice, error: Int) {
                            device.close()
                            finish(VideoCaptureProbeResult(false, 0.0, "Camera unavailable for capture check (error $error)"))
                        }
                    }, handler)
                } catch (e: android.hardware.camera2.CameraAccessException) {
                    finish(VideoCaptureProbeResult(false, 0.0, "Cannot open camera: ${e.message}"))
                } catch (e: SecurityException) {
                    finish(VideoCaptureProbeResult(false, 0.0, "Camera permission is required for the capture check"))
                } catch (e: IllegalArgumentException) {
                    finish(VideoCaptureProbeResult(false, 0.0, "Capture check unsupported: ${e.message}"))
                }
            }
        }
}
