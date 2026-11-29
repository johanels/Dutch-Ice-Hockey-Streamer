package com.example.dutch_ice_hockey_streamer.pipeline.gl

import android.opengl.GLES20
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * The single program set used to draw every layer: the camera frame, WebView overlays and image
 * overlays are all one textured quad, differing only in which texture target they sample and which
 * MVP they use.
 *
 * Programs must be built and used with the compositor's EGL context current.
 */
class TextureProgram {

    private var externalProgram = 0
    private var texture2dProgram = 0

    private val handles = mutableMapOf<Int, Handles>()

    private data class Handles(
        val position: Int,
        val texCoord: Int,
        val mvpMatrix: Int,
        val texMatrix: Int,
        val sampler: Int,
        val alpha: Int
    )

    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_COORDS.size * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(QUAD_COORDS); position(0) }

    private val texCoordBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_TEX_COORDS.size * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(QUAD_TEX_COORDS); position(0) }

    private val mvpScratch = FloatArray(16)
    private val identityTexMatrix = MatrixUtils.identityTexMatrix()

    /** Compiles the external and 2D variants. False when either fails to build. */
    fun build(): Boolean {
        release()
        externalProgram = buildProgram(VERTEX_SHADER, EXTERNAL_FRAGMENT_SHADER)
        texture2dProgram = buildProgram(VERTEX_SHADER, TEXTURE_2D_FRAGMENT_SHADER)
        if (externalProgram == 0 || texture2dProgram == 0) {
            release()
            return false
        }
        handles[externalProgram] = locateUniforms(externalProgram)
        handles[texture2dProgram] = locateUniforms(texture2dProgram)
        return true
    }

    private fun locateUniforms(program: Int): Handles = Handles(
        position = GLES20.glGetAttribLocation(program, "aPosition"),
        texCoord = GLES20.glGetAttribLocation(program, "aTexCoord"),
        mvpMatrix = GLES20.glGetUniformLocation(program, "uMvpMatrix"),
        texMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix"),
        sampler = GLES20.glGetUniformLocation(program, "uTexture"),
        alpha = GLES20.glGetUniformLocation(program, "uAlpha")
    )

    /**
     * Draws one full-target quad.
     *
     * [textureId] must be either an `GL_TEXTURE_EXTERNAL_OES` (camera, WebView overlays) or a
     * `GL_TEXTURE_2D` (image overlays); the correct program is picked from [isExternal].
     */
    fun draw(
        textureId: Int,
        mvp: FloatArray,
        texMatrix: FloatArray = identityTexMatrix,
        alpha: Float = 1f,
        isExternal: Boolean = true
    ) {
        val program = if (isExternal) externalProgram else texture2dProgram
        val uniform = handles[program] ?: return
        val textureTarget = if (isExternal) GlCore.EXTERNAL_TEXTURE_TARGET else GLES20.GL_TEXTURE_2D

        System.arraycopy(mvp, 0, mvpScratch, 0, 16)
        GLES20.glUseProgram(program)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(textureTarget, textureId)

        GLES20.glEnableVertexAttribArray(uniform.position)
        GLES20.glVertexAttribPointer(uniform.position, 2, GLES20.GL_FLOAT, false, 0, quadBuffer)
        GLES20.glEnableVertexAttribArray(uniform.texCoord)
        GLES20.glVertexAttribPointer(uniform.texCoord, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

        GLES20.glUniformMatrix4fv(uniform.mvpMatrix, 1, false, mvpScratch, 0)
        GLES20.glUniformMatrix4fv(uniform.texMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform1i(uniform.sampler, 0)
        GLES20.glUniform1f(uniform.alpha, alpha)

        // Blending is left enabled with premultiplied source-over so transparent WebView and PNG
        // overlays composite over the camera frame in the same pass.
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(uniform.position)
        GLES20.glDisableVertexAttribArray(uniform.texCoord)
        GLES20.glBindTexture(textureTarget, 0)
    }

    fun release() {
        if (externalProgram != 0) GLES20.glDeleteProgram(externalProgram)
        if (texture2dProgram != 0) GLES20.glDeleteProgram(texture2dProgram)
        externalProgram = 0
        texture2dProgram = 0
        handles.clear()
    }

    private fun buildProgram(vertexSource: String, fragmentSource: String): Int {
        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        if (vertex == 0) return 0
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        if (fragment == 0) {
            GLES20.glDeleteShader(vertex)
            return 0
        }
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        if (linked[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(program)}")
            GLES20.glDeleteProgram(program)
            return 0
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) return 0
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.e(TAG, "Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        private const val TAG = "TextureProgram"

        /** Position and texCoord interleaved as two separate streams, matching the attributes. */
        private val QUAD_COORDS = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f,
        )

        private val QUAD_TEX_COORDS = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f,
        )

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uMvpMatrix;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uMvpMatrix * aPosition;
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        /**
         * `GL_OES_EGL_image_external` is what lets the camera and WebView frames be sampled
         * directly from their producer buffers, with no CPU readback anywhere in the chain. Both
         * producers deliver premultiplied alpha, so opacity scales all four channels.
         */
        private const val EXTERNAL_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            uniform float uAlpha;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord) * uAlpha;
            }
        """

        /** Bitmaps are uploaded premultiplied, so opacity scales all four channels, as above. */
        private const val TEXTURE_2D_FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexture;
            uniform float uAlpha;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord) * uAlpha;
            }
        """
    }
}