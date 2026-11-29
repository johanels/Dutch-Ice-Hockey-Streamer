package com.example.dutch_ice_hockey_streamer.pipeline.gl

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.view.Surface

/**
 * Owns the single EGL14 context used for compositing, plus the window surfaces it renders into:
 * the MediaCodec input surface and (optionally) an on-screen preview surface.
 *
 * One context can be made current against several window surfaces, so the composited frame is
 * produced once and presented to the encoder and the preview from the same set of textures.
 *
 * Every method must be called on the compositor thread with the context current, except
 * [createExternalTexture] which also needs it current and therefore runs there too.
 */
class GlCore {

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null

    /**
     * Keyed by identity, not by size: the encoder surface and the preview surface are routinely the
     * same dimensions and must never share one EGLSurface.
     */
    private val windowSurfaces = java.util.IdentityHashMap<Surface, EGLSurface>()

    val isReady: Boolean get() = display != EGL14.EGL_NO_DISPLAY && context != EGL14.EGL_NO_CONTEXT

    /** Sets up the display, a recordable config and the GLES 2.0 context. Returns false on failure. */
    fun initialize(): Boolean {
        if (isReady) return true
        val eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            Log.e(TAG, "eglGetDisplay failed")
            return false
        }
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            Log.e(TAG, "eglInitialize failed")
            return false
        }
        val chosen = chooseConfig(eglDisplay)
            ?: run {
                Log.e(TAG, "No suitable EGL config (need EGL_RENDERABLE_TYPE + EGL_SURFACE_TYPE)")
                return false
            }
        val eglContext = EGL14.eglCreateContext(
            eglDisplay,
            chosen,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
            0
        )
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            Log.e(TAG, "eglCreateContext failed, error 0x${EGL14.eglGetError().toString(16)}")
            EGL14.eglTerminate(eglDisplay)
            return false
        }
        display = eglDisplay
        context = eglContext
        config = chosen
        return true
    }

    /**
     * Picks a colour config. `EGL_RECORDABLE_ANDROID` is what tells the driver the surface is a
     * MediaCodec input; some drivers reject it outright, so a second pass without it keeps those
     * devices working at the cost of slower (non fast-path) encoder input.
     */
    private fun chooseConfig(eglDisplay: EGLDisplay): EGLConfig? {
        val base = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        // The trailing EGL_NONE of [base] is replaced so the recordable attribute is actually read.
        val head = base.copyOf(base.size - 1)
        return findConfig(eglDisplay, head + intArrayOf(EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE))
            ?: findConfig(eglDisplay, base).also { Log.w(TAG, "No recordable EGL config, using a plain one") }
    }

    private fun findConfig(eglDisplay: EGLDisplay, attributes: IntArray): EGLConfig? {
        val configs = arrayOfNulls<EGLConfig>(MAX_CONFIGS)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, attributes, 0, configs, 0, configs.size, count, 0)) {
            return null
        }
        if (count[0] <= 0) return null
        return configs.firstOrNull()
    }

    /** Creates an EGL window surface for [surface] at [width]x[height]. Null when unsupported. */
    fun createWindowSurface(surface: Surface, width: Int, height: Int): EGLSurface? {
        val currentConfig = config ?: return null
        windowSurfaces[surface]?.let { return it }
        val eglSurface = EGL14.eglCreateWindowSurface(
            display,
            currentConfig,
            surface,
            intArrayOf(EGL14.EGL_NONE),
            0
        )
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
            Log.e(TAG, "eglCreateWindowSurface(${width}x$height) failed, error 0x${EGL14.eglGetError().toString(16)}")
            return null
        }
        windowSurfaces[surface] = eglSurface
        return eglSurface
    }

    fun makeCurrent(eglSurface: EGLSurface?): Boolean {
        val surface = eglSurface ?: EGL14.EGL_NO_SURFACE
        val ok = EGL14.eglMakeCurrent(display, surface, surface, context)
        if (!ok) {
            Log.e(TAG, "eglMakeCurrent($surface) failed, error 0x${EGL14.eglGetError().toString(16)}")
        }
        return ok
    }

    /** Detaches and frees a window surface; [eglSurface] must not be current. */
    fun destroyWindowSurface(eglSurface: EGLSurface) {
        if (display == EGL14.EGL_NO_DISPLAY) return
        windowSurfaces.entries.removeAll { it.value == eglSurface }
        EGL14.eglDestroySurface(display, eglSurface)
    }

    fun makeUnCurrent(): Boolean = EGL14.eglMakeCurrent(
        display,
        EGL14.EGL_NO_SURFACE,
        EGL14.EGL_NO_SURFACE,
        EGL14.EGL_NO_CONTEXT
    )

    /** Stamps the frame with a presentation time so the encoder keeps audio and video in step. */
    fun setPresentationTime(eglSurface: EGLSurface, presentationTimeNanos: Long) {
        EGLExt.eglPresentationTimeANDROID(display, eglSurface, presentationTimeNanos)
    }

    fun swapBuffers(eglSurface: EGLSurface): Boolean {
        if (!EGL14.eglSwapBuffers(display, eglSurface)) {
            Log.e(TAG, "eglSwapBuffers($eglSurface) failed, error 0x${EGL14.eglGetError().toString(16)}")
            return false
        }
        return true
    }

    /**
     * Allocates a texture that can back a `SurfaceTexture` (`GL_TEXTURE_EXTERNAL_OES`).
     *
     * A `SurfaceTexture` only ever samples through the OES target, so plain `glGenTextures` bound
     * to that target is the allocation the consumer actually needs; it is also the only path the
     * public SDK exposes, since `EGLExt.createExtendedTexture` is not public API.
     */
    fun createExternalTexture(): Int {
        val textureIds = IntArray(1)
        GLES20.glGenTextures(1, textureIds, 0)
        val textureId = textureIds[0]
        GLES20.glBindTexture(EXTERNAL_TEXTURE_TARGET, textureId)
        // External textures only support linear filtering and clamped edges.
        GLES20.glTexParameterf(EXTERNAL_TEXTURE_TARGET, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameterf(EXTERNAL_TEXTURE_TARGET, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameteri(EXTERNAL_TEXTURE_TARGET, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(EXTERNAL_TEXTURE_TARGET, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(EXTERNAL_TEXTURE_TARGET, 0)
        return textureId
    }

    /** Off-screen RGBA8 target used when the composited frame has to be presented twice. */
    fun createFramebuffer(width: Int, height: Int): GlFramebuffer? = GlFramebuffer.create(width, height)

    fun release() {
        windowSurfaces.values.forEach { EGL14.eglDestroySurface(display, it) }
        windowSurfaces.clear()
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(
                display,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT
            )
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
        config = null
    }

    companion object {
        private const val TAG = "GlCore"

        /** Generous upper bound; a device matching our attributes never returns more than a handful. */
        private const val MAX_CONFIGS = 32

        /** `EGL_RECORDABLE_ANDROID`; not exposed by the EGL14 bindings. */
        const val EGL_RECORDABLE_ANDROID = 0x3142

        /** `GL_TEXTURE_EXTERNAL_OES`; not exposed by GLES20. */
        const val EXTERNAL_TEXTURE_TARGET = 0x8D65
    }
}

/** A single-attachment (colour only) framebuffer the composite can be rendered into. */
class GlFramebuffer private constructor(private val textureId: Int, val framebufferId: Int, val width: Int, val height: Int) {

    val texture: Int get() = textureId

    companion object {
        fun create(width: Int, height: Int): GlFramebuffer? {
            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            val texture = textures[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0,
                GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val framebuffers = IntArray(1)
            GLES20.glGenFramebuffers(1, framebuffers, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffers[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                texture,
                0
            )
            val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                Log.e("GlFramebuffer", "Incomplete framebuffer: 0x${status.toString(16)}")
                GLES20.glDeleteFramebuffers(1, framebuffers, 0)
                GLES20.glDeleteTextures(1, textures, 0)
                return null
            }
            return GlFramebuffer(texture, framebuffers[0], width, height)
        }
    }

    fun bind() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebufferId)
    }

    fun release() {
        GLES20.glDeleteFramebuffers(1, intArrayOf(framebufferId), 0)
        GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
    }
}
