package com.fflivemic.app

import android.content.Context
import android.opengl.GLES20
import android.opengl.Matrix
import android.util.Log
import com.pedro.encoder.input.gl.render.BaseRenderOffScreen
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.utils.gl.GlUtil
import com.pedro.library.view.GlInterface

/**
 * Places the complete screen-capture image inside a configurable rectangle.
 *
 * Coordinates are normalized to the output canvas:
 * x/y = top-left position, width/height = size (0f..1f).
 *
 * Attach this filter at index 0 so later filters (facecam/chat overlays)
 * continue to render above the game image.
 */
data class GameLayoutSettings(
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 1f,
    val height: Float = 1f
) {
    fun normalized(): GameLayoutSettings {
        val w = width.coerceIn(0.10f, 1f)
        val h = height.coerceIn(0.10f, 1f)
        val left = x.coerceIn(0f, 1f - w)
        val top = y.coerceIn(0f, 1f - h)
        return copy(x = left, y = top, width = w, height = h)
    }
}

/**
 * GL filter that scales and positions the incoming screen texture on a black
 * canvas. It does not crop the game image and does not modify audio.
 */
class GameLayoutFilterRender : BaseFilterRender() {

    companion object {
        private const val TAG = "FFLiveMicGameLayout"
    }

    private val vertexData = floatArrayOf(
        // X, Y, Z, U, V
        -1f, -1f, 0f, 0f, 0f,
         1f, -1f, 0f, 1f, 0f,
        -1f,  1f, 0f, 0f, 1f,
         1f,  1f, 0f, 1f, 1f
    )

    private var program = -1
    private var aPositionHandle = -1
    private var aTextureHandle = -1
    private var uMvpMatrixHandle = -1
    private var uStMatrixHandle = -1
    private var uSamplerHandle = -1

    @Volatile
    private var layout = GameLayoutSettings()

    init {
        squareVertex = java.nio.ByteBuffer
            .allocateDirect(vertexData.size * BaseRenderOffScreen.FLOAT_SIZE_BYTES)
            .order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer()
        squareVertex.put(vertexData).position(0)
        Matrix.setIdentityM(MVPMatrix, 0)
        Matrix.setIdentityM(STMatrix, 0)
    }

    override fun initGlFilter(context: Context?) {
        requireNotNull(context) { "GameLayoutFilterRender requires a GL context" }

        val vertexShader = GlUtil.getStringFromRaw(context, com.pedro.encoder.R.raw.simple_vertex)
        val fragmentShader = GlUtil.getStringFromRaw(context, com.pedro.encoder.R.raw.simple_fragment)

        program = GlUtil.createProgram(vertexShader, fragmentShader)
        aPositionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        aTextureHandle = GLES20.glGetAttribLocation(program, "aTextureCoord")
        uMvpMatrixHandle = GLES20.glGetUniformLocation(program, "uMVPMatrix")
        uStMatrixHandle = GLES20.glGetUniformLocation(program, "uSTMatrix")
        uSamplerHandle = GLES20.glGetUniformLocation(program, "uSampler")

    }

    override fun drawFilter() {
        // The unused area around the game image stays black.
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // Matrix state belongs to the GL render thread. Rebuild it here rather
        // than from setLayout(), which can be called by the Android UI thread.
        applyLayoutMatrix(layout)
        GLES20.glUseProgram(program)

        squareVertex.position(BaseRenderOffScreen.SQUARE_VERTEX_DATA_POS_OFFSET)
        GLES20.glVertexAttribPointer(
            aPositionHandle,
            3,
            GLES20.GL_FLOAT,
            false,
            BaseRenderOffScreen.SQUARE_VERTEX_DATA_STRIDE_BYTES,
            squareVertex
        )
        GLES20.glEnableVertexAttribArray(aPositionHandle)

        squareVertex.position(BaseRenderOffScreen.SQUARE_VERTEX_DATA_UV_OFFSET)
        GLES20.glVertexAttribPointer(
            aTextureHandle,
            2,
            GLES20.GL_FLOAT,
            false,
            BaseRenderOffScreen.SQUARE_VERTEX_DATA_STRIDE_BYTES,
            squareVertex
        )
        GLES20.glEnableVertexAttribArray(aTextureHandle)

        GLES20.glUniformMatrix4fv(uMvpMatrixHandle, 1, false, MVPMatrix, 0)
        GLES20.glUniformMatrix4fv(uStMatrixHandle, 1, false, STMatrix, 0)
        GLES20.glUniform1i(uSamplerHandle, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previousTexId)
    }

    override fun disableResources() {
        GlUtil.disableResources(aTextureHandle, aPositionHandle)
    }

    override fun release() {
        if (program >= 0) {
            GLES20.glDeleteProgram(program)
            program = -1
        }
    }

    /**
     * Update the game rectangle. Values are fractions, not percentages.
     * Example: x=.05, y=.05, width=.90, height=.75.
     */
    fun setLayout(settings: GameLayoutSettings) {
        // Publish only immutable settings across threads. drawFilter() applies
        // the corresponding OpenGL matrix on the GL thread.
        layout = settings.normalized()
    }

    fun getLayout(): GameLayoutSettings = layout

    private fun applyLayoutMatrix(settings: GameLayoutSettings) {
        val s = settings.normalized()
        val centerX = s.x + s.width / 2f
        val centerYFromTop = s.y + s.height / 2f

        // Convert top-left normalized coordinates to OpenGL clip coordinates.
        val translateX = (centerX * 2f) - 1f
        val translateY = 1f - (centerYFromTop * 2f)

        Matrix.setIdentityM(MVPMatrix, 0)
        Matrix.translateM(MVPMatrix, 0, translateX, translateY, 0f)
        Matrix.scaleM(MVPMatrix, 0, s.width, s.height, 1f)
    }
}

/**
 * Small controller for attaching/updating/removing the game layout filter.
 * Keep one instance for the lifetime of the active stream.
 */
class GameLayoutRenderer(
    private val gl: GlInterface
) {
    private val filter = GameLayoutFilterRender()

    @Volatile
    private var attached = false

    @Synchronized
    fun attach(settings: GameLayoutSettings = GameLayoutSettings()) {
        if (attached) {
            update(settings)
            return
        }
        filter.setLayout(settings)
        gl.addFilter(0, filter)
        attached = true
        Log.i("FFLiveMicGameLayout", "Game layout filter attached")
    }

    @Synchronized
    fun update(settings: GameLayoutSettings) {
        filter.setLayout(settings)
    }

    fun currentSettings(): GameLayoutSettings = filter.getLayout()

    @Synchronized
    fun close() {
        if (!attached) return
        try {
            gl.removeFilter(filter)
        } catch (e: Exception) {
            Log.w("FFLiveMicGameLayout", "Could not remove game layout filter", e)
        } finally {
            attached = false
        }
    }
}
