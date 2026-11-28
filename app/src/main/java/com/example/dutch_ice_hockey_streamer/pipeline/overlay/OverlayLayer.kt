package com.example.dutch_ice_hockey_streamer.pipeline.overlay

/**
 * The size an overlay is authored and rasterised at. One CSS pixel is one device pixel here, which is
 * what overlay HTML expects, so pages lay out exactly as they will appear in the frame.
 */
const val OVERLAY_DESIGN_WIDTH = 1920
const val OVERLAY_DESIGN_HEIGHT = 1080

/** Where an overlay's pixels come from. */
sealed interface OverlaySource {
    /**
     * A web page rendered by a WebView into its own GPU texture.
     *
     * [pageScript] is evaluated after every load, after the design-size CSS is applied; it is how an
     * overlay installs its own observers, which have to survive navigations.
     */
    data class Html(
        val url: String,
        val pageScript: String? = null,
        val trustedLocalAsset: Boolean = false
    ) : OverlaySource

    /** A still image uploaded to a `GL_TEXTURE_2D`. */
    data class Image(val location: String) : OverlaySource
}

/**
 * One overlay as configured by the user. [zIndex] decides the draw order inside the compositing
 * pass; higher values are drawn later, so they end up on top.
 */
data class OverlaySpec(
    val id: String,
    val zIndex: Int,
    val source: OverlaySource,
    val alpha: Float = 1f
)

/**
 * A single overlay the compositor draws once per frame.
 *
 * Lifecycle is driven by [FrameCompositor]: [onGlReady] and the two frame methods always run on
 * the compositor thread with its EGL context current, while anything touching a `View` is posted to
 * the main thread by the implementation itself.
 */
interface OverlayLayer {

    val id: String
    val zIndex: Int
    val alpha: Float get() = 1f

    /** True once the layer has content worth drawing. Failed layers report false forever. */
    val isReady: Boolean

    /** Allocate GL resources. Called once, on the compositor thread with the context current. */
    fun onGlReady()

    /** Latch the newest producer frame. Called once per frame, before any [drawFrame]. */
    fun updateFrame()

    /** Issue exactly one textured quad for this layer. */
    fun drawFrame(program: com.example.dutch_ice_hockey_streamer.pipeline.gl.TextureProgram, outputWidth: Int, outputHeight: Int)

    /** Free GL resources. Called on the compositor thread; view teardown is done asynchronously. */
    fun release()
}