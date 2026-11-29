package com.example.dutch_ice_hockey_streamer.pipeline.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.net.toUri
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.Looper
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import com.example.dutch_ice_hockey_streamer.pipeline.gl.MatrixUtils
import com.example.dutch_ice_hockey_streamer.pipeline.gl.TextureProgram
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * A still-image overlay uploaded once to a `GL_TEXTURE_2D` and then drawn as a quad every frame.
 *
 * Decoding and any network fetch happen off the compositor thread; once uploaded, the per-frame
 * cost is identical to an HTML overlay.
 */
class ImageOverlayLayer(
    private val appContext: Context,
    private val spec: OverlaySpec,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val onFailed: (id: String, reason: String) -> Unit = { _, _ -> }
) : OverlayLayer {

    override val id: String get() = spec.id
    override val zIndex: Int get() = spec.zIndex
    override val alpha: Float get() = spec.alpha

    private var textureId = 0
    private var textureWidth = 0
    private var textureHeight = 0
    private var uploaded = false

    @Volatile
    private var pendingBitmap: Bitmap? = null

    @Volatile
    private var released = false

    private var lastUploaded: Bitmap? = null

    private val decodeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "OverlayImageDecode").apply { isDaemon = true }
    }

    override val isReady: Boolean get() = !released && uploaded

    fun loadFromLocation(location: String) {
        decodeExecutor.execute {
            try {
                pendingBitmap = decode(location)
            } catch (e: Exception) {
                Log.w(TAG, "Overlay ${spec.id} could not be decoded", e)
                mainHandler.post { onFailed(spec.id, e.message ?: "decode failed") }
            }
        }
    }

    private fun decode(location: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream(location)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val sample = sampleSizeFor(bounds.outWidth, bounds.outHeight)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return openStream(location)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    private fun openStream(location: String): InputStream? = when {
        location.startsWith("http://") || location.startsWith("https://") -> {
            val connection = (URL(location).openConnection() as HttpURLConnection).apply {
                connectTimeout = LOAD_TIMEOUT_MS
                readTimeout = LOAD_TIMEOUT_MS
                instanceFollowRedirects = true
            }
            connection.connect()
            if (connection.responseCode !in 200..299) {
                connection.disconnect()
                null
            } else {
                connection.inputStream
            }
        }

        location.startsWith(ContentScheme) -> appContext.contentResolver.openInputStream(location.toUri())

        else -> location.removePrefix("file://").let { path ->
            java.io.File(path).takeIf { it.isFile }?.inputStream()
        }
    }

    /** Decodes no larger than the design resolution; anything bigger is only wasted bandwidth. */
    private fun sampleSizeFor(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= OVERLAY_DESIGN_WIDTH &&
            height / (sample * 2) >= OVERLAY_DESIGN_HEIGHT
        ) {
            sample *= 2
        }
        return sample
    }

    override fun onGlReady() {
        if (released) return
        val bitmap = pendingBitmap ?: run {
            val location = (spec.source as? OverlaySource.Image)?.location ?: return
            loadFromLocation(location)
            return
        }
        upload(bitmap)
    }

    override fun updateFrame() {
        // A new bitmap can arrive while the stream is running (the user picked a different image);
        // upload it and the rest of the frames are unchanged.
        val bitmap = pendingBitmap ?: return
        upload(bitmap)
    }

    private fun upload(bitmap: Bitmap) {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)

        if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
        textureId = id
        textureWidth = bitmap.width
        textureHeight = bitmap.height
        lastUploaded = bitmap
        pendingBitmap = null
        uploaded = true
    }

    override fun drawFrame(program: TextureProgram, outputWidth: Int, outputHeight: Int) {
        if (!isReady) return
        // Images are authored at the video size, so stretching matches the previous behaviour of
        // drawing them over the whole frame.
        val mvp = MatrixUtils.stretchQuad(outputWidth, outputHeight)
        program.draw(textureId, mvp, alpha = alpha, isExternal = false)
    }

    override fun release() {
        if (released) return
        released = true
        if (textureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
        lastUploaded?.recycle()
        lastUploaded = null
        decodeExecutor.shutdownNow()
    }

    companion object {
        private const val TAG = "ImageOverlayLayer"
        private const val ContentScheme = "content://"
        private const val LOAD_TIMEOUT_MS = 10_000
    }
}