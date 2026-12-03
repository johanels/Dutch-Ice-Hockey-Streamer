package com.example.dutch_ice_hockey_streamer.pipeline

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.view.Surface
import com.example.dutch_ice_hockey_streamer.pipeline.gl.GlCore
import com.example.dutch_ice_hockey_streamer.pipeline.gl.GlFramebuffer
import com.example.dutch_ice_hockey_streamer.pipeline.gl.MatrixUtils
import com.example.dutch_ice_hockey_streamer.pipeline.gl.TextureProgram
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.ImageOverlayLayer
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlayLayer
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySource
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.OverlaySpec
import com.example.dutch_ice_hockey_streamer.pipeline.overlay.WebViewOverlayLayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

/** Composite throughput, used by the status line and to detect a cadence that has slipped. */
data class CompositorMetrics(val composedFps: Int = 0, val overlayCount: Int = 0)

/**
 * The whole video path in one place: one GL context, one camera texture, one texture per overlay,
 * and exactly one draw pass per captured frame that ends in a `swapBuffers` onto the MediaCodec
 * input surface.
 *
 * ```
 * CameraX -> SurfaceTexture(camera) --+
 * WebView -> VirtualDisplay ----------+-> single pass -> eglSwapBuffers -> MediaCodec input Surface
 * Image  -> GL_TEXTURE_2D -----------+
 * ```
 *
 * Pacing comes from the sensor: the camera `SurfaceTexture`'s `OnFrameAvailableListener` posts
 * exactly one compose per captured frame, coalesced so a slow frame can never build a backlog.
 * Nothing here sleeps, polls, or uses a timer.
 *
 * All GL work happens on [compositorThread]; every public method is safe to call from the main
 * thread and marshals across.
 */
class FrameCompositor(
    private val appContext: Context,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val windowToken: () -> Any? = { null },
    private val onOverlayFailed: (id: String, reason: String) -> Unit = { _, _ -> },
    private val onOverlayPageReady: (WebViewOverlayLayer) -> Unit = {}
) {

    private val glCore = GlCore()

    @Volatile
    private var compositorThread: HandlerThread? = null

    @Volatile
    private var glHandler: Handler? = null

    /** The Surface handed to CameraX. Non-null once [start] has succeeded. */
    @Volatile
    var cameraSurface: Surface? = null
        private set

    private var program: TextureProgram? = null
    private var framebuffer: GlFramebuffer? = null

    private var cameraTextureId = 0
    private var cameraTexture: SurfaceTexture? = null
    private val cameraTexMatrix = MatrixUtils.identityTexMatrix()

    private val identityMvp = MatrixUtils.identity()

    private var encoderEglSurface: EGLSurface? = null
    private var previewEglSurface: EGLSurface? = null
    private var replayFeedEglSurface: EGLSurface? = null
    private var replayTextureId = 0
    private var replayTexture: SurfaceTexture? = null
    private var replaySurface: Surface? = null
    private val replayTexMatrix = MatrixUtils.identityTexMatrix()
    private val pendingReplayFrame = AtomicBoolean(false)
    private var replayFrameReady = false
    private var replayWidth = 0
    private var replayHeight = 0
    @Volatile var replayVisible = false

    /** Camera frames signalled but not yet latched; see [onCameraFrameAvailable]. */
    private val pendingCameraFrames = AtomicInteger(0)
    @Volatile private var lastComposedFrameAtElapsedMillis = 0L
    fun lastComposedFrameAtElapsedMillis(): Long = lastComposedFrameAtElapsedMillis

    @Volatile private var outputWidth = 0
    @Volatile private var outputHeight = 0
    @Volatile private var cameraBufferWidth = 0
    @Volatile private var cameraBufferHeight = 0
    @Volatile private var rotationDegrees = 0
    @Volatile private var frontFacing = false
    /** Undoes the camera transform baked into the SurfaceTexture matrix; null when there is none. */
    @Volatile private var cameraTransformCorrection: FloatArray? = null
    /** Set synchronously when the preview attaches, because the camera decision is made off-thread. */
    @Volatile private var previewRequested = false
    @Volatile private var previewWidth = 0
    @Volatile private var previewHeight = 0

    /** Set before the GL thread exists so a preview that starts it still gets the overlays. */
    @Volatile
    private var pendingSpecs: List<OverlaySpec> = emptyList()

    /** GL-thread only: layers by [OverlaySpec.id], and the specs they were built from. */
    private val layers = LinkedHashMap<String, OverlayLayer>()
    private val activeSpecs = LinkedHashMap<String, OverlaySpec>()

    /** GL-thread only: already sorted by [OverlayLayer.zIndex], so the draw loop never sorts. */
    private var drawOrder: List<OverlayLayer> = emptyList()

    private val _metrics = MutableStateFlow(CompositorMetrics())
    val metrics: StateFlow<CompositorMetrics> = _metrics.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /**
     * Brings up the GL thread, context, shader programs and the camera texture. Returns null on
     * success or a message describing why the pipeline cannot run.
     */
    fun start(cameraWidth: Int, cameraHeight: Int): String? {
        if (compositorThread != null) return null
        val thread = HandlerThread("FrameCompositor", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        compositorThread = thread
        val handler = Handler(thread.looper)
        glHandler = handler
        cameraBufferWidth = cameraWidth
        cameraBufferHeight = cameraHeight

        val error = runOnGlThreadBlocking {
            if (!glCore.initialize()) return@runOnGlThreadBlocking "Could not create an EGL context"
            // Resources can be created with no surface current; the encoder surface is attached later.
            glCore.makeCurrent(null)
            val textureProgram = TextureProgram()
            if (!textureProgram.build()) return@runOnGlThreadBlocking "Could not build the compositing shaders"
            program = textureProgram
            createCameraTexture()
            // Overlay pixels are premultiplied, so source-over is (ONE, ONE_MINUS_SRC_ALPHA).
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            null
        }
        if (error != null) {
            release()
            return error
        }
        val specs = pendingSpecs
        if (specs.isNotEmpty()) runOnGlThreadBlocking { applyOverlays(specs) }
        _running.value = true
        return null
    }

    /**
     * The size the composite is authored in, which is also what the encoder wants. Set before the
     * first frame; changing it on a running compositor only forces the offscreen buffer to be rebuilt.
     */
    fun setOutputSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        outputWidth = width
        outputHeight = height
        glHandler?.post {
            framebuffer?.release()
            framebuffer = null
        }
    }

    /**
     * Creates the EGL window surface the composite is swapped onto, or with null detaches the
     * encoder and leaves the preview as the only destination. Detaching has to happen before the
     * surface itself is released, otherwise the swap keeps targeting a dead surface.
     */
    fun setEncoderSurface(surface: Surface?, width: Int, height: Int): Boolean {
        if (surface == null) {
            return runOnGlThreadBlocking {
                encoderEglSurface?.let { glCore.destroyWindowSurface(it) }
                encoderEglSurface = null
                framebuffer?.release()
                framebuffer = null
                true
            } ?: false
        }

        setOutputSize(width, height)
        return runOnGlThreadBlocking {
            encoderEglSurface = glCore.createWindowSurface(surface, width, height)
            encoderEglSurface != null
        } ?: false
    }

    /** Independent live output: this target never includes the replay or its inset. */
    fun setReplayFeedSurface(surface: Surface?): Boolean = runOnGlThreadBlocking {
        replayFeedEglSurface?.let { glCore.destroyWindowSurface(it) }
        replayFeedEglSurface = surface?.let { glCore.createWindowSurface(it, outputWidth, outputHeight) }
        surface == null || replayFeedEglSurface != null
    } ?: false

    fun createReplaySurface(width: Int, height: Int): Surface? = runOnGlThreadBlocking {
        clearReplayTexture()
        glCore.makeCurrent(null)
        replayWidth = width
        replayHeight = height
        replayTextureId = glCore.createExternalTexture()
        replayTexture = SurfaceTexture(replayTextureId).apply {
            setDefaultBufferSize(width, height)
            setOnFrameAvailableListener({ texture ->
                if (replayTexture === texture) pendingReplayFrame.set(true)
            }, glHandler)
        }
        Surface(replayTexture).also { replaySurface = it }
    }

    fun clearReplaySurface() {
        replayVisible = false
        runOnGlThreadBlocking { clearReplayTexture() }
    }

    private fun clearReplayTexture() {
        replaySurface?.release()
        replaySurface = null
        replayTexture?.setOnFrameAvailableListener(null)
        replayTexture?.release()
        replayTexture = null
        if (replayTextureId != 0) GLES20.glDeleteTextures(1, intArrayOf(replayTextureId), 0)
        replayTextureId = 0
        replayFrameReady = false
        pendingReplayFrame.set(false)
    }

    /** Attaches (or with null detaches) the on-screen preview surface. */
    fun setPreviewSurface(surface: Surface?, width: Int, height: Int) {
        previewRequested = surface != null
        previewWidth = width
        previewHeight = height
        glHandler?.post {
            previewEglSurface?.let { glCore.destroyWindowSurface(it) }
            previewEglSurface = surface?.let { glCore.createWindowSurface(it, width, height) }
        }
    }

    /**
     * True when there is somewhere to put frames, camera included. The camera binding only has to be
     * live while this holds, which is what keeps the preview up between streams.
     */
    val acceptsFrames: Boolean
        get() = encoderEglSurface != null || replayFeedEglSurface != null || previewRequested

    /** Applies the resolution CameraX actually negotiated for the video use case. */
    fun updateCameraResolution(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        glHandler?.post {
            cameraBufferWidth = width
            cameraBufferHeight = height
            cameraTexture?.setDefaultBufferSize(width, height)
        }
    }

    /**
     * CameraX reports the rotation and mirroring the encoder output needs, relative to the raw sensor
     * buffer. When the camera also wrote its own transform into the buffer ([hasCameraTransform]),
     * that transform is removed first so the rotation is not applied twice.
     */
    fun updateTransformation(
        rotation: Int,
        isMirroring: Boolean,
        hasCameraTransform: Boolean,
        sensorRotationDegrees: Int,
        isFrontLens: Boolean
    ) {
        cameraTransformCorrection = if (hasCameraTransform) {
            MatrixUtils.cameraTransformCorrection(sensorRotationDegrees, isFrontLens)
        } else {
            null
        }
        rotationDegrees = ((rotation % 360) + 360) % 360
        frontFacing = isMirroring
    }

    /**
     * Reconciles the running layers with [specs]: creating, destroying and reordering as needed.
     * In the steady state this is a no-op, so the per-frame path never rebuilds the draw list.
     */
    fun setOverlays(specs: List<OverlaySpec>) {
        pendingSpecs = specs
        glHandler?.post { applyOverlays(specs) }
    }

    /** WebView owned by an HTML overlay, for the telemetry polls; null when not HTML. */
    fun overlayWebView(id: String): WebViewOverlayLayer? = runOnGlThreadBlocking {
        layers[id] as? WebViewOverlayLayer
    }

    private fun applyOverlays(specs: List<OverlaySpec>) {
        val desired = LinkedHashMap<String, OverlaySpec>()
        specs.forEach { desired[it.id] = it }

        // Drop layers that were removed, and rebuild any whose configuration changed.
        val stale = activeSpecs.keys.filter { id -> activeSpecs[id] != desired[id] }
        stale.forEach { id ->
            layers.remove(id)?.release()
            activeSpecs.remove(id)
        }

        specs.filter { it.id !in layers }.forEach { spec ->
            val layer = createLayer(spec) ?: return@forEach
            layers[spec.id] = layer
            activeSpecs[spec.id] = spec
            layer.onGlReady()
        }

        drawOrder = layers.entries.sortedBy { it.value.zIndex }.map { it.value }
        _metrics.value = _metrics.value.copy(overlayCount = drawOrder.size)
    }

    private fun createLayer(spec: OverlaySpec): OverlayLayer? = when (spec.source) {
        is OverlaySource.Html -> WebViewOverlayLayer(
            appContext = appContext,
            glCore = glCore,
            spec = spec,
            mainHandler = mainHandler,
            windowToken = windowToken,
            onFailed = onOverlayFailed,
            onPageReady = onOverlayPageReady
        )

        is OverlaySource.Image -> ImageOverlayLayer(
            appContext = appContext,
            spec = spec,
            mainHandler = mainHandler,
            onFailed = onOverlayFailed
        )
    }

    /** Frees the GL context, every overlay and the camera texture, then stops the thread. */
    fun release() {
        val thread = compositorThread
        val handler = glHandler
        compositorThread = null
        glHandler = null
        _running.value = false
        if (thread != null && handler != null) {
            val latch = CountDownLatch(1)
            handler.post {
                try {
                    layers.values.forEach { it.release() }
                    layers.clear()
                    activeSpecs.clear()
                    drawOrder = emptyList()
                    clearReplayTexture()
                    replayVisible = false
                    replayFeedEglSurface = null
                    encoderEglSurface = null
                    previewEglSurface = null
                    cameraTexture?.setOnFrameAvailableListener(null)
                    cameraTexture?.release()
                    cameraTexture = null
                    if (cameraTextureId != 0) {
                        GLES20.glDeleteTextures(1, intArrayOf(cameraTextureId), 0)
                        cameraTextureId = 0
                    }
                    cameraSurface?.release()
                    cameraSurface = null
                    framebuffer?.release()
                    framebuffer = null
                    program?.release()
                    program = null
                    previewRequested = false
                    outputWidth = 0
                    outputHeight = 0
                    glCore.makeUnCurrent()
                    glCore.release()
                } finally {
                    latch.countDown()
                }
            }
            latch.await(RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            thread.quitSafely()
        }
        lastComposedFrameAtElapsedMillis = 0L
        _metrics.value = CompositorMetrics()
    }

    /** Must run on the compositor thread with the context current. */
    private fun createCameraTexture() {
        cameraTextureId = glCore.createExternalTexture()
        val texture = SurfaceTexture(cameraTextureId)
        texture.setDefaultBufferSize(
            cameraBufferWidth.coerceAtLeast(1),
            cameraBufferHeight.coerceAtLeast(1)
        )
        texture.setOnFrameAvailableListener({ onCameraFrameAvailable() }, glHandler)
        cameraTexture = texture
        cameraSurface = Surface(texture)
    }

    /**
     * One compose per captured camera frame: this is the only clock in the video path.
     *
     * Every callback is counted, but only the first one of a burst posts a compose. If a compose
     * overran the sensor interval, updateTexImage latches the newest buffer and discards older ones,
     * so the camera's BufferQueue never fills up and latency stays at one frame instead of growing.
     */
    private fun onCameraFrameAvailable() {
        if (pendingCameraFrames.getAndIncrement() != 0) return
        glHandler?.post {
            try {
                composeAndPresent()
            } catch (e: Exception) {
                Log.e(TAG, "Compose failed", e)
            }
        }
    }

    /**
     * The single per-frame GPU pass.
     *
     * Latches the camera frame, clears, draws the camera as a background quad, then draws every
     * overlay in z-order as another quad, stamps the frame with the capture timestamp and swaps.
     * Cost is one quad per visible overlay regardless of what produced that overlay, and there is
     * no CPU copy anywhere.
     */
    private fun composeAndPresent() {
        // With no encoder attached the preview is the only destination, which is the state the app
        // sits in between streams.
        val encoderTarget = encoderEglSurface
        val previewTarget = previewEglSurface
        val replayFeedTarget = replayFeedEglSurface
        // Taken first so a frame signalled during this compose posts the next one.
        pendingCameraFrames.set(0)
        val target = encoderTarget ?: previewTarget ?: replayFeedTarget ?: return drainCamera()
        val textureProgram = program ?: return drainCamera()
        val width = outputWidth
        val height = outputHeight
        if (width <= 0 || height <= 0) return drainCamera()
        if (!glCore.makeCurrent(target)) {
            Log.e(TAG, "Could not make the output surface current")
            return
        }

        val camera = cameraTexture
        val presentationTimeNanos: Long
        if (camera != null) {
            try {
                // updateTexImage acquires the latest buffer itself; repeating it for every callback
                // adds driver synchronization without recovering the already-discarded frames.
                camera.updateTexImage()
                camera.getTransformMatrix(cameraTexMatrix)
                if (MatrixUtils.isDegenerate(cameraTexMatrix)) {
                    MatrixUtils.identity().copyInto(cameraTexMatrix)
                }
                cameraTransformCorrection?.let { MatrixUtils.multiply(cameraTexMatrix, it).copyInto(cameraTexMatrix) }
                val stamp = camera.timestamp
                presentationTimeNanos = if (stamp > 0) stamp else System.nanoTime()
            } catch (e: Exception) {
                Log.w(TAG, "Dropped a camera frame", e)
                return
            }
        } else {
            presentationTimeNanos = System.nanoTime()
        }

        // Every producer texture is latched before any framebuffer object is bound: on Adreno, the
        // first sample of an external texture latched while an FBO is bound reads opaque black,
        // which blacked out every WebView overlay whenever the offscreen path (recording) was used.
        drawOrder.forEach { it.updateFrame() }
        if (pendingReplayFrame.getAndSet(false)) {
            replayTexture?.let {
                it.updateTexImage()
                it.getTransformMatrix(replayTexMatrix)
                replayFrameReady = true
            }
        }

        // Two destinations need one offscreen pass to draw into both; one destination is direct, in
        // which case the viewport is that surface's own size so clip space scales onto all of it.
        val offscreen = if (replayFeedTarget != null || replayVisible ||
            (encoderTarget != null && previewTarget != null)) ensureFramebuffer(width, height) else null
        if ((replayFeedTarget != null || replayVisible) && offscreen == null) {
            throw IllegalStateException("Could not allocate the independent live replay framebuffer")
        }

        if (offscreen != null) {
            offscreen.bind()
            GLES20.glViewport(0, 0, offscreen.width, offscreen.height)
        } else {
            val directWidth = if (encoderTarget == null) previewWidth else width
            val directHeight = if (encoderTarget == null) previewHeight else height
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, directWidth, directHeight)
        }

        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (cameraTextureId != 0 && camera != null && cameraBufferWidth > 0 && cameraBufferHeight > 0) {
            val mvp = MatrixUtils.fitQuad(
                outputWidth = width,
                outputHeight = height,
                contentWidth = cameraBufferWidth,
                contentHeight = cameraBufferHeight,
                rotationDegrees = rotationDegrees,
                mirrorHorizontal = frontFacing
            )
            textureProgram.draw(cameraTextureId, mvp, cameraTexMatrix, alpha = 1f, isExternal = true)
        }

        drawOrder.forEach { layer -> layer.drawFrame(textureProgram, width, height) }

        if (offscreen != null) {
            if (replayFeedTarget != null) present(replayFeedTarget, width, height, offscreen, textureProgram, presentationTimeNanos)
            if (previewTarget != null) present(previewTarget, previewWidth, previewHeight, offscreen, textureProgram, presentationTimeNanos, broadcast = true)
            if (encoderTarget != null) present(encoderTarget, width, height, offscreen, textureProgram, presentationTimeNanos, broadcast = true)
        } else {
            val directWidth = if (encoderTarget == null) previewWidth else width
            val directHeight = if (encoderTarget == null) previewHeight else height
            // Already current from the draw above, so this only stamps and swaps.
            present(target, directWidth, directHeight, null, textureProgram, presentationTimeNanos)
        }

        recordFrame()
    }

    /**
     * With nowhere to present, camera buffers still have to be released or the producer stalls.
     * Needs a current context; with no surface attached, the surfaceless one from [start] is used.
     */
    private fun drainCamera() {
        val camera = cameraTexture ?: return
        if (!glCore.makeCurrent(null)) return
        runCatching { camera.updateTexImage() }
    }

    /**
     * Presents one frame to a destination. The viewport has to match that surface's own size, while
     * the geometry stays in output space: the viewport is what scales clip space onto the surface.
     */
    private fun present(
        destination: EGLSurface,
        width: Int,
        height: Int,
        offscreen: GlFramebuffer?,
        textureProgram: TextureProgram,
        presentationTimeNanos: Long,
        broadcast: Boolean = false
    ) {
        if (width <= 0 || height <= 0) return
        if (!glCore.makeCurrent(destination)) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, width, height)
        glCore.setPresentationTime(destination, presentationTimeNanos)
        if (offscreen != null) {
            if (broadcast && replayVisible && replayFrameReady) {
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                textureProgram.draw(
                    replayTextureId,
                    MatrixUtils.fitQuad(width, height, replayWidth, replayHeight),
                    replayTexMatrix,
                    isExternal = true
                )
                textureProgram.draw(offscreen.texture, MatrixUtils.liveReplayInset(), isExternal = false)
            } else {
                textureProgram.draw(offscreen.texture, identityMvp, isExternal = false)
            }
        }
        glCore.swapBuffers(destination)
    }

    private fun ensureFramebuffer(width: Int, height: Int): GlFramebuffer? {
        val existing = framebuffer
        if (existing != null && existing.width == width && existing.height == height) return existing
        existing?.release()
        return glCore.createFramebuffer(width, height).also { framebuffer = it }
    }

    /** Rolling one-second window of composed frames, published for the status line. */
    private var fpsWindowStartNanos = 0L
    private var fpsWindowFrames = 0

    private fun recordFrame() {
        val now = System.nanoTime()
        lastComposedFrameAtElapsedMillis = SystemClock.elapsedRealtime()
        if (fpsWindowStartNanos == 0L) {
            fpsWindowStartNanos = now
            return
        }
        fpsWindowFrames++
        val elapsed = now - fpsWindowStartNanos
        if (elapsed >= FPS_WINDOW_NANOS) {
            _metrics.value = _metrics.value.copy(composedFps = (fpsWindowFrames * 1_000_000_000L / elapsed).toInt())
            fpsWindowStartNanos = now
            fpsWindowFrames = 0
        }
    }

    private fun <T> runOnGlThreadBlocking(block: () -> T): T? {
        val handler = glHandler ?: return null
        if (Thread.currentThread() === handler.looper.thread) return block()
        var result: T? = null
        val latch = CountDownLatch(1)
        handler.post {
            try {
                result = block()
            } finally {
                latch.countDown()
            }
        }
        latch.await(BLOCKING_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        return result
    }

    companion object {
        private const val TAG = "FrameCompositor"
        private const val FPS_WINDOW_NANOS = 1_000_000_000L
        private const val BLOCKING_TIMEOUT_MS = 5_000L
        private const val RELEASE_TIMEOUT_MS = 5_000L
    }
}
