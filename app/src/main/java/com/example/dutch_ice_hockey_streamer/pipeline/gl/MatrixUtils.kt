package com.example.dutch_ice_hockey_streamer.pipeline.gl

import kotlin.math.cos
import kotlin.math.sin

/**
 * Builds the MVP matrices consumed by [TextureProgram]. Pure Kotlin (column-major, same layout as
 * `android.opengl.Matrix` and `glUniformMatrix4fv`) so the geometry is verified by JVM unit tests.
 *
 * [TextureProgram] always draws the unit quad `[-1, 1]²`. Every helper maps that quad into a pixel
 * space with the origin at the top left, then through an orthographic projection into clip space.
 */
object MatrixUtils {

    fun identity(): FloatArray = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }

    /** A texture-coordinate matrix that leaves the raw quad UVs untouched. */
    fun identityTexMatrix(): FloatArray = identity()

    /** 20% of the output width and height, flush with the bottom-right corner. */
    fun liveReplayInset(): FloatArray = identity().also {
        it[0] = 0.2f
        it[5] = 0.2f
        it[12] = 0.8f
        it[13] = -0.8f
    }

    /**
     * True for the all-zero matrix SurfaceTexture reports before the producer sent a transform.
     * Sampling with it collapses every fragment onto texel (0,0), turning the frame into one colour.
     */
    fun isDegenerate(matrix: FloatArray): Boolean = matrix.all { it == 0f }

    /** `a * b`, column-major. */
    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (col in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) sum += a[k * 4 + row] * b[col * 4 + k]
                out[col * 4 + row] = sum
            }
        }
        return out
    }

    /**
     * Right-multiplied onto a camera `SurfaceTexture` transform matrix, removes the camera transform
     * (sensor orientation, plus the horizontal flip of a front lens) that camera2 bakes into buffers
     * it writes to a GPU consumer, leaving only the usual GL vertical flip.
     *
     * CameraX's `TransformationInfo.rotationDegrees` is relative to the raw sensor buffer, so without
     * this the sensor rotation would be applied twice: a landscape phone would show the frame
     * turned to the natural (portrait) orientation and squeezed into the landscape output.
     * Mirrors CameraX's own `SurfaceOutputImpl.calculateInvertedTextureTransform`, which predicts
     * that transform as `vflip * rotate(sensor) * [hflip]`; its inverse times `vflip` is this.
     */
    fun cameraTransformCorrection(sensorRotationDegrees: Int, frontFacing: Boolean): FloatArray {
        val undoRotation = chain(translation(0.5f, 0.5f), rotationZ(-sensorRotationDegrees), translation(-0.5f, -0.5f))
        if (!frontFacing) return undoRotation
        val undoMirror = chain(translation(1f, 0f), scaling(-1f, 1f))
        return multiply(undoMirror, undoRotation)
    }

    /** Orthographic projection for a [width]x[height] pixel space with y pointing down. */
    fun outputProjection(width: Int, height: Int): FloatArray = identity().also {
        it[0] = 2f / width
        it[5] = -2f / height
        it[12] = -1f
        it[13] = 1f
    }

    private fun translation(x: Float, y: Float): FloatArray = identity().also { it[12] = x; it[13] = y }

    private fun scaling(x: Float, y: Float): FloatArray = identity().also { it[0] = x; it[5] = y }

    /** Clockwise on screen, because the pixel space has y pointing down. */
    private fun rotationZ(degrees: Int): FloatArray {
        val radians = Math.toRadians(degrees.toDouble())
        // Snapped so the common 90° steps produce exact 0/±1 entries instead of 6e-17 noise.
        val c = cos(radians).let { if (kotlin.math.abs(it) < 1e-6) 0.0 else it }.toFloat()
        val s = sin(radians).let { if (kotlin.math.abs(it) < 1e-6) 0.0 else it }.toFloat()
        return identity().also { it[0] = c; it[1] = s; it[4] = -s; it[5] = c }
    }

    private fun chain(vararg matrices: FloatArray): FloatArray = matrices.reduce { acc, m -> multiply(acc, m) }

    /** Applies [matrix] to the point ([x], [y], 0, 1); returns clip-space x and y. For tests. */
    fun transformPoint(matrix: FloatArray, x: Float, y: Float): Pair<Float, Float> =
        (matrix[0] * x + matrix[4] * y + matrix[12]) to (matrix[1] * x + matrix[5] * y + matrix[13])

    /**
     * MVP that draws a [contentWidth]x[contentHeight] `SurfaceTexture` source (camera or WebView)
     * into [outputWidth]x[outputHeight], preserving aspect ratio and centred.
     *
     * SurfaceTexture's transform matrix puts texture `t = 0` at the *bottom* of the image, so quad
     * vertex `y = -1` is mapped to the bottom of the content box. [rotationDegrees] is the clockwise
     * rotation CameraX asks the consumer to apply; [mirrorHorizontal] then flips the rotated result.
     */
    fun fitQuad(
        outputWidth: Int,
        outputHeight: Int,
        contentWidth: Int,
        contentHeight: Int,
        rotationDegrees: Int = 0,
        mirrorHorizontal: Boolean = false
    ): FloatArray {
        require(contentWidth > 0 && contentHeight > 0) { "content must have a positive size" }
        require(outputWidth > 0 && outputHeight > 0) { "output must have a positive size" }

        // A quarter turn swaps the axes the content occupies, so it is fitted against the swapped box.
        val swapAxes = ((rotationDegrees % 180) + 180) % 180 != 0
        val boxWidth = if (swapAxes) outputHeight else outputWidth
        val boxHeight = if (swapAxes) outputWidth else outputHeight
        val scale = minOf(boxWidth.toFloat() / contentWidth, boxHeight.toFloat() / contentHeight)

        // Read right to left: unit quad -> centred content pixels (y flipped) -> rotate -> fit ->
        // mirror -> move to the output centre -> clip space.
        return chain(
            outputProjection(outputWidth, outputHeight),
            translation(outputWidth / 2f, outputHeight / 2f),
            scaling(if (mirrorHorizontal) -1f else 1f, 1f),
            scaling(scale, scale),
            rotationZ(rotationDegrees),
            scaling(contentWidth / 2f, -contentHeight / 2f)
        )
    }

    /**
     * MVP that stretches a `GL_TEXTURE_2D` uploaded from a Bitmap over the whole output. Bitmaps are
     * uploaded top row first, so `t = 0` is the *top* of the image and no y flip is wanted here.
     * Image overlays are authored at the video size, so no letterboxing is applied.
     */
    fun stretchQuad(outputWidth: Int, outputHeight: Int): FloatArray = chain(
        outputProjection(outputWidth, outputHeight),
        translation(outputWidth / 2f, outputHeight / 2f),
        scaling(outputWidth / 2f, outputHeight / 2f)
    )
}
