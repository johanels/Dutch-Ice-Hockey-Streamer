package com.example.dutch_ice_hockey_streamer.pipeline.overlay

import android.app.Presentation
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.Choreographer
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.example.dutch_ice_hockey_streamer.pipeline.gl.GlCore
import com.example.dutch_ice_hockey_streamer.pipeline.gl.MatrixUtils
import com.example.dutch_ice_hockey_streamer.pipeline.gl.TextureProgram
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.createBitmap

/**
 * One HTML overlay captured into a premultiplied ARGB bitmap and uploaded to a reusable GPU texture:
 *
 * ```
 * WebView -> software Canvas -> ARGB_8888 bitmap -> GL_TEXTURE_2D -> composite
 * ```
 *
 * A private [Presentation] keeps the WebView attached and animated, but its display output is not
 * sampled. Software capture bypasses both vendor HWC write-back and the Adreno/WebView hardware
 * capture path that can produce opaque black frames or corrupt colours.
 *
 * Captures are limited to 15fps independently of video cadence. Two reusable bitmaps hand frames
 * between the main and GL threads without concurrent drawing/uploading or an unbounded backlog.
 * The window keeps the page at its 1920x1080 design resolution.
 */
class WebViewOverlayLayer(
    private val appContext: Context,
    private val glCore: GlCore,
    private val spec: OverlaySpec,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    /**
     * The hosting activity's window token. A window on a virtual display still needs one: the
     * elevated window types that need no token are all behind SYSTEM_ALERT_WINDOW.
     */
    private val windowToken: () -> Any? = { null },
    private val onFailed: (id: String, reason: String) -> Unit = { _, _ -> },
    private val onPageReady: (WebViewOverlayLayer) -> Unit = {}
) : OverlayLayer {

    override val id: String get() = spec.id
    override val zIndex: Int get() = spec.zIndex
    override val alpha: Float get() = spec.alpha

    private val textureWidth = OVERLAY_DESIGN_WIDTH
    private val textureHeight = OVERLAY_DESIGN_HEIGHT

    private var textureId = 0
    private var hostTextureId = 0
    private var hostTexture: SurfaceTexture? = null
    private var hostSurface: Surface? = null
    private val hostFrames = AtomicInteger(0)
    private val renderQueued = AtomicBoolean(false)
    private val bitmapLock = Any()
    private var pendingBitmap: Bitmap? = null
    private var reusableBitmap: Bitmap? = null
    private var textureAllocated = false
    private var lastCaptureTimeMs = 0L
    private val textureMatrix = MatrixUtils.identityTexMatrix().apply {
        this[5] = -1f
        this[13] = 1f
    }
    private var hasFrame = false

    @Volatile private var released = false

    @Volatile
    private var failed = false

    @Volatile
    private var attachPosted = false

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var windowManager: WindowManager? = null
    private var container: ViewGroup? = null

    @Volatile
    var webView: WebView? = null
        private set

    @Volatile
    private var pageLive = false

    private val renderCallback = Choreographer.FrameCallback {
        renderQueued.set(false)
        if (!released && !failed) renderPage()
    }

    override val isReady: Boolean
        get() = !failed && !released && textureId != 0 && hasFrame && pageLive

    override fun onGlReady() {
        if (failed || released || textureId != 0) return
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        hostTextureId = glCore.createExternalTexture()
        hostTexture = SurfaceTexture(hostTextureId).apply {
            setDefaultBufferSize(textureWidth, textureHeight)
            setOnFrameAvailableListener { hostFrames.incrementAndGet() }
        }
        hostSurface = Surface(hostTexture)
        if (!attachPosted) {
            attachPosted = true
            mainHandler.post { attachToVirtualDisplay() }
        }
    }

    /**
     * Main thread. Creates the virtual display and the window that hosts the WebView.
     *
     * Anything that can be refused by a vendor policy is contained here: the layer reports the
     * failure, stays out of the draw loop, and the rest of the stream keeps running.
     */
    private fun attachToVirtualDisplay() {
        if (failed || released) return
        val surface = hostSurface
        if (surface == null) {
            fail("Torn down before the overlay could start")
            return
        }
        try {
            val displayManager = appContext.getSystemService(DisplayManager::class.java)
                ?: return fail("DisplayManager unavailable")
            val display = displayManager.createVirtualDisplay(
                VIRTUAL_DISPLAY_PREFIX + spec.id,
                textureWidth,
                textureHeight,
                CSS_DENSITY_DPI,
                surface,
                // No callbacks are needed: the overlay owns its lifetime and tears the display
                // down itself, and nothing needs to react to a surface being lost.
                DISPLAY_FLAGS
            )
            virtualDisplay = display

            val webView = showInPresentation(display)
                ?: showInWindow(display)
                ?: return fail("Could not open an overlay window on the virtual display")
            this.webView = webView
            loadUrl(webView)
        } catch (e: Exception) {
            fail(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun buildContent(context: Context): Pair<FrameLayout, WebView> {
        val webView = createWebView(context)
        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(webView, FrameLayout.LayoutParams(textureWidth, textureHeight))
        }
        return root to webView
    }

    /** Main thread. The preferred host; null when the platform refuses the presentation window. */
    private fun showInPresentation(display: VirtualDisplay): WebView? {
        val dialog = Presentation(appContext, display.display)
        return try {
            val (root, webView) = buildContent(dialog.context)
            dialog.window?.apply {
                setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
                setFormat(PixelFormat.TRANSLUCENT)
                addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                )
            }
            dialog.setCancelable(false)
            dialog.setContentView(root)
            dialog.show()
            presentation = dialog
            container = root
            webView
        } catch (e: Exception) {
            Log.w(TAG, "Overlay ${spec.id} presentation refused, trying a plain window", e)
            runCatching { dialog.dismiss() }
            null
        }
    }

    /** Main thread. Fallback host for builds that refuse private presentations. */
    private fun showInWindow(display: VirtualDisplay): WebView? {
        val displayContext = appContext.createDisplayContext(display.display)
        val (root, webView) = buildContent(displayContext)
        windowManager = addWindow(displayContext, root) ?: run {
            webView.destroy()
            return null
        }
        container = root
        return webView
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(displayContext: Context): WebView = WebView(displayContext).apply {
        setBackgroundColor(Color.TRANSPARENT)
        // HTML overlays require JavaScript and expose no native JavaScript bridge.
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        val trustedLocalAsset = (spec.source as? OverlaySource.Html)?.trustedLocalAsset == true
        if (trustedLocalAsset) {
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
        }
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean {
                if (!trustedLocalAsset) return false
                val uri = request.url
                return uri.scheme != "file" || uri.path != "/android_asset/hockey.html"
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                pageLive = false
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                applyDesignSizeCss(view)
                view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (released || failed) return
                        pageLive = true
                        requestRender()
                    }
                })
                (spec.source as? OverlaySource.Html)?.pageScript?.let { view.evaluateJavascript(it, null) }
                onPageReady(this@WebViewOverlayLayer)
            }

        }
    }

    private fun renderPage() {
        val view = webView ?: return
        if (!pageLive || released || failed || view.width <= 0 || view.height <= 0) return
        val now = SystemClock.uptimeMillis()
        if (now - lastCaptureTimeMs < CAPTURE_INTERVAL_MS) return
        val bitmap = synchronized(bitmapLock) {
            if (pendingBitmap != null) return
            reusableBitmap.also { reusableBitmap = null }
        } ?: createBitmap(textureWidth, textureHeight)
        try {
            bitmap.eraseColor(Color.TRANSPARENT)
            view.draw(Canvas(bitmap))
            lastCaptureTimeMs = now
            synchronized(bitmapLock) {
                if (released || failed) bitmap.recycle() else pendingBitmap = bitmap
            }
        } catch (e: Exception) {
            bitmap.recycle()
            Log.e(TAG, "Overlay ${spec.id} rendering failed", e)
            fail("Overlay rendering failed: ${e.message}")
        }
    }

    private fun requestRender() {
        if (!pageLive || released || failed || !renderQueued.compareAndSet(false, true)) return
        mainHandler.post {
            if (released || failed) {
                renderQueued.set(false)
            } else {
                Choreographer.getInstance().postFrameCallback(renderCallback)
            }
        }
    }

    private fun loadUrl(webView: WebView) {
        val url = (spec.source as? OverlaySource.Html)?.url ?: return
        webView.loadUrl(url)
    }

    /**
     * Forces the page to lay out at the design resolution in device pixels, and centres a bare
     * image so a single `<img>` overlay fills the frame. Same injection the previous on-screen
     * overlay used, so existing overlay pages keep working unchanged.
     */
    private fun applyDesignSizeCss(view: WebView) {
        val width = textureWidth
        val height = textureHeight
        view.loadUrl(
            "javascript:(function() { " +
                "var existingMeta = document.querySelector('meta[name=\"viewport\"]');" +
                "if (existingMeta) { existingMeta.remove(); }" +
                "var meta = document.createElement('meta');" +
                "meta.name = 'viewport';" +
                "meta.content = 'width=$width, user-scalable=no';" +
                "document.getElementsByTagName('head')[0].appendChild(meta);" +
                "document.documentElement.style.cssText += 'width:${width}px;height:${height}px;margin:0;overflow:hidden;';" +
                "document.body.style.cssText += 'width:${width}px;height:${height}px;margin:0;overflow:hidden;';" +
                "if (document.body.children.length === 1 && document.body.firstElementChild.tagName === 'IMG') {" +
                "document.body.style.display = 'flex';" +
                "document.body.style.alignItems = 'center';" +
                "document.body.style.justifyContent = 'center';" +
                "document.body.firstElementChild.style.cssText = 'width:100%;height:100%;object-fit:contain;';" +
                "}" +
                "})();"
        )
    }

    /**
     * Main thread. A window added through a display context belongs to that display only, so it is
     * never shown to the user and needs no overlay permission. Some vendor builds reject every
     * window type here, so a couple of fallbacks are attempted before giving up.
     */
    private fun addWindow(displayContext: Context, root: ViewGroup): WindowManager? {
        val windowManager = displayContext.getSystemService(WindowManager::class.java)
            ?: return null
        val token = windowToken()
        // A normal application window is the only type the platform allows without
        // SYSTEM_ALERT_WINDOW, and it is the one that needs the activity's token. The other two are
        // tried first because on some builds they succeed on an app-owned display and keep the
        // overlay out of the activity's window entirely.
        val attempts = if (token != null) {
            intArrayOf(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.TYPE_APPLICATION,
            )
        } else {
            intArrayOf(WindowManager.LayoutParams.TYPE_APPLICATION)
        }
        var lastError: Exception? = null
        for (type in attempts) {
            val params = WindowManager.LayoutParams(
                textureWidth,
                textureHeight,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            params.token = token as? android.os.IBinder
            try {
                windowManager.addView(root, params)
                return windowManager
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Overlay ${spec.id} rejected window type $type", e)
            }
        }
        lastError?.let { Log.w(TAG, "Overlay ${spec.id} could not be hosted", it) }
        return null
    }

    override fun updateFrame() {
        if (failed || released) return
        requestRender()
        if (hostFrames.getAndSet(0) > 0) {
            try {
                hostTexture?.updateTexImage()
            } catch (e: Exception) {
                Log.e(TAG, "Overlay ${spec.id} host surface failed", e)
                fail("Overlay host surface failed: ${e.message}")
                return
            }
        }
        val bitmap = synchronized(bitmapLock) {
            pendingBitmap.also { pendingBitmap = null }
        } ?: return
        try {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            if (textureAllocated) {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            } else {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                textureAllocated = true
            }
            val error = GLES20.glGetError()
            if (error != GLES20.GL_NO_ERROR) {
                fail("Overlay texture upload failed (GL error 0x${error.toString(16)})")
                return
            }
            hasFrame = true
        } catch (e: Exception) {
            Log.e(TAG, "Overlay ${spec.id} upload failed", e)
            fail("Overlay texture upload failed: ${e.message}")
        } finally {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            synchronized(bitmapLock) {
                if (released || failed) bitmap.recycle()
                else {
                    reusableBitmap?.recycle()
                    reusableBitmap = bitmap
                }
            }
        }
    }

    override fun drawFrame(program: TextureProgram, outputWidth: Int, outputHeight: Int) {
        if (!isReady) return
        val mvp = MatrixUtils.fitQuad(outputWidth, outputHeight, textureWidth, textureHeight)
        program.draw(textureId, mvp, textureMatrix, alpha, isExternal = false)
    }

    override fun release() {
        if (released) return
        released = true
        mainHandler.post { destroyView() }
        synchronized(bitmapLock) {
            pendingBitmap?.recycle()
            pendingBitmap = null
            reusableBitmap?.recycle()
            reusableBitmap = null
        }
        hostTexture?.setOnFrameAvailableListener(null)
        hostTexture?.release()
        hostTexture = null
        hostSurface?.release()
        hostSurface = null
        if (hostTextureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(hostTextureId), 0)
            hostTextureId = 0
        }
        if (textureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
    }

    /** Main thread. Tears down the window, display and WebView in the reverse order they were made. */
    private fun destroyView() {
        Choreographer.getInstance().removeFrameCallback(renderCallback)
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
        try {
            if (windowManager != null) windowManager?.removeViewImmediate(container)
        } catch (e: Exception) {
            Log.w(TAG, "Overlay ${spec.id} window removal failed", e)
        }
        webView?.let {
            it.stopLoading()
            it.webViewClient = WebViewClient()
            it.loadUrl("about:blank")
            it.destroy()
        }
        webView = null
        container = null
        windowManager = null
        virtualDisplay?.release()
        virtualDisplay = null
    }

    private fun fail(reason: String) {
        failed = true
        Log.w(TAG, "Overlay ${spec.id} disabled: $reason")
        onFailed(spec.id, reason)
    }

    companion object {
        private const val TAG = "WebViewOverlayLayer"
        private const val VIRTUAL_DISPLAY_PREFIX = "wes-overlay-"

        /**
         * Overlay pages are authored at 1920x1080 CSS pixels. Matching the virtual display density
         * to 160dpi makes one CSS pixel equal one device pixel, so the page rasterises exactly once
         * at the resolution the design expects.
         */
        private const val CSS_DENSITY_DPI = 160
        private const val CAPTURE_INTERVAL_MS = 67L

        /**
         * `OWN_CONTENT_ONLY` keeps the display private to this app, so the overlay never shows up on
         * a physical screen or in the system's display list, and the page's `getDisplay()` still
         * resolves to this display. `AUTO_MIRROR` is deliberately not set: it is ignored for a
         * display that owns its content, and it only widens what the display exposes.
         */
        private const val DISPLAY_FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
    }
}