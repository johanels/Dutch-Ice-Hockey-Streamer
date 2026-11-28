package com.example.dutch_ice_hockey_streamer.pipeline.gl

import org.junit.Assert.assertEquals
import org.junit.Test

class MatrixUtilsTest {
    @Test
    fun liveReplayInsetIsExactlyTwentyPercentAndBottomRight() {
        val inset = MatrixUtils.liveReplayInset()
        assertMaps(inset, -1f, -1f, 0.6f, -1f)
        assertMaps(inset, 1f, 1f, 1f, -0.6f)
        assertEquals(0.2f, inset[0], 0f)
        assertEquals(0.2f, inset[5], 0f)
    }

    private fun assertMaps(mvp: FloatArray, vx: Float, vy: Float, cx: Float, cy: Float) {
        val (x, y) = MatrixUtils.transformPoint(mvp, vx, vy)
        assertEquals("x of ($vx,$vy)", cx, x, 1e-4f)
        assertEquals("y of ($vx,$vy)", cy, y, 1e-4f)
    }

    @Test
    fun `same-size surface texture fills the output with t=0 at the bottom`() {
        val mvp = MatrixUtils.fitQuad(1920, 1080, 1920, 1080)
        assertMaps(mvp, -1f, -1f, -1f, -1f)
        assertMaps(mvp, 1f, 1f, 1f, 1f)
    }

    @Test
    fun `narrower content is pillarboxed and centred`() {
        val mvp = MatrixUtils.fitQuad(1920, 1080, 1440, 1080)
        assertMaps(mvp, -1f, -1f, -0.75f, -1f)
        assertMaps(mvp, 1f, 1f, 0.75f, 1f)
    }

    @Test
    fun `quarter turn rotates clockwise and refits the swapped axes`() {
        // A 1080x1920 portrait buffer rotated 90° clockwise fills a 1920x1080 output.
        val mvp = MatrixUtils.fitQuad(1920, 1080, 1080, 1920, rotationDegrees = 90)
        // Content bottom-left ends up top-left after a clockwise turn.
        assertMaps(mvp, -1f, -1f, -1f, 1f)
        assertMaps(mvp, 1f, 1f, 1f, -1f)
    }

    @Test
    fun `mirroring flips horizontally only`() {
        val mvp = MatrixUtils.fitQuad(1920, 1080, 1920, 1080, mirrorHorizontal = true)
        assertMaps(mvp, -1f, -1f, 1f, -1f)
        assertMaps(mvp, 1f, 1f, -1f, 1f)
    }

    @Test
    fun `bitmap texture is stretched with t=0 at the top`() {
        val mvp = MatrixUtils.stretchQuad(1280, 720)
        assertMaps(mvp, -1f, -1f, -1f, 1f)
        assertMaps(mvp, 1f, 1f, 1f, -1f)
    }

    @Test
    fun cameraTransformCorrectionLeavesOnlyTheGlFlip() {
        // Reported by a back camera with a 90 degree sensor: (s, t) -> (1 - t, 1 - s).
        val surfaceTextureMatrix = floatArrayOf(
            0f, -1f, 0f, 0f,
            -1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f,
            1f, 1f, 0f, 1f,
        )
        val corrected = MatrixUtils.multiply(surfaceTextureMatrix, MatrixUtils.cameraTransformCorrection(90, false))
        for ((s, t) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 0.25f to 0.75f)) {
            val (u, v) = MatrixUtils.transformPoint(corrected, s, t)
            assertEquals(s, u, 1e-5f)
            assertEquals(1f - t, v, 1e-5f)
        }
    }

    @Test
    fun cameraTransformCorrectionUndoesFrontMirror() {
        // The predicted front camera transform: vflip * rotate(270) * hflip, all about the centre.
        val sensor = 270
        val predicted = MatrixUtils.multiply(
            MatrixUtils.multiply(flipY(), rotateAboutCentre(sensor)),
            flipX()
        )
        val corrected = MatrixUtils.multiply(predicted, MatrixUtils.cameraTransformCorrection(sensor, true))
        for ((s, t) in listOf(0f to 0f, 1f to 0f, 0.3f to 0.6f)) {
            val (u, v) = MatrixUtils.transformPoint(corrected, s, t)
            assertEquals(s, u, 1e-5f)
            assertEquals(1f - t, v, 1e-5f)
        }
    }

    private fun flipY() = MatrixUtils.identity().also { it[5] = -1f; it[13] = 1f }
    private fun flipX() = MatrixUtils.identity().also { it[0] = -1f; it[12] = 1f }
    private fun rotateAboutCentre(degrees: Int): FloatArray {
        val r = Math.toRadians(degrees.toDouble())
        val c = Math.round(Math.cos(r)).toFloat()
        val sn = Math.round(Math.sin(r)).toFloat()
        val rot = MatrixUtils.identity().also { it[0] = c; it[1] = sn; it[4] = -sn; it[5] = c }
        val toCentre = MatrixUtils.identity().also { it[12] = 0.5f; it[13] = 0.5f }
        val fromCentre = MatrixUtils.identity().also { it[12] = -0.5f; it[13] = -0.5f }
        return MatrixUtils.multiply(MatrixUtils.multiply(toCentre, rot), fromCentre)
    }
}
