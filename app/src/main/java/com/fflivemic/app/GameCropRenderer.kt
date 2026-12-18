package com.fflivemic.app

import android.opengl.GLES20
import android.opengl.Matrix
import android.util.Log
import com.pedro.encoder.input.gl.render.BaseRenderOffScreen
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.utils.gl.GlUtil
import com.pedro.library.view.GlInterface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Persisted zoom and pan values for the game capture. */
data class GameCropSettings(
    val zoom: Float = 0f,
    val panX: Float = 0.5f,
    val panY: Float = 0.5f
) {
    /**
     * zoom is an offset from normal size:
     * 0.00 = normal, negative = zoom out, positive = zoom in.
     * Effective scale is kept above zero to avoid invalid GL matrices.
     */
    fun normalized(): GameCropSettings = copy(
        zoom = zoom.coerceIn(-0.75f, 3f),
        panX = panX.coerceIn(0f, 1f),
        panY = panY.coerceIn(0f, 1f)
    )

    fun effectiveScale(): Float = (1f + normalized().zoom).coerceAtLeast(0.25f)
}

object GameCropConfig {
    private const val PREFS = "game_crop_settings"

    fun load(context: android.content.Context): GameCropSettings {
        val prefs = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        // Read the new scale-offset format when present. Migrate old 1x..4x
        // values so the former 1.00x setting becomes the new 0.00x normal.
        val zoom = if (prefs.contains("zoom_v2")) {
            prefs.getFloat("zoom_v2", 0f)
        } else {
            (prefs.getFloat("zoom", 1f) - 1f).coerceIn(-0.75f, 3f)
        }
        return GameCropSettings(
            zoom,
            prefs.getFloat("pan_x", 0.5f),
            prefs.getFloat("pan_y", 0.5f)
        ).normalized()
    }

    fun save(context: android.content.Context, settings: GameCropSettings) {
        val value = settings.normalized()
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
            .putFloat("zoom_v2", value.zoom)
            .putFloat("pan_x", value.panX)
            .putFloat("pan_y", value.panY)
            .apply()
    }

    fun reset(context: android.content.Context) = save(context, GameCropSettings())
}

/**
 * Crop filter that applies matrix changes only from drawFilter(), which runs
 * on the GL render thread. This avoids changing OpenGL matrices from the UI
 * or SharedPreferences callback thread while a frame is being rendered.
 */
private class GameCropFilterRender(
    private val baseWidthPercent: Float,
    private val baseHeightPercent: Float
) : BaseFilterRender() {
    private val vertexData = floatArrayOf(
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
    private var settings = GameCropSettings()

    init {
        squareVertex = ByteBuffer.allocateDirect(
            vertexData.size * BaseRenderOffScreen.FLOAT_SIZE_BYTES
        ).order(ByteOrder.nativeOrder()).asFloatBuffer()
        squareVertex.put(vertexData).position(0)
        Matrix.setIdentityM(MVPMatrix, 0)
        Matrix.setIdentityM(STMatrix, 0)
    }

    override fun initGlFilter(context: android.content.Context?) {
        requireNotNull(context) { "GameCropFilterRender requires a GL context" }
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
        applyCropMatrix(settings.normalized())
        GLES20.glUseProgram(program)

        squareVertex.position(BaseRenderOffScreen.SQUARE_VERTEX_DATA_POS_OFFSET)
        GLES20.glVertexAttribPointer(
            aPositionHandle, 3, GLES20.GL_FLOAT, false,
            BaseRenderOffScreen.SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex
        )
        GLES20.glEnableVertexAttribArray(aPositionHandle)

        squareVertex.position(BaseRenderOffScreen.SQUARE_VERTEX_DATA_UV_OFFSET)
        GLES20.glVertexAttribPointer(
            aTextureHandle, 2, GLES20.GL_FLOAT, false,
            BaseRenderOffScreen.SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex
        )
        GLES20.glEnableVertexAttribArray(aTextureHandle)

        GLES20.glUniformMatrix4fv(uMvpMatrixHandle, 1, false, MVPMatrix, 0)
        GLES20.glUniformMatrix4fv(uStMatrixHandle, 1, false, STMatrix, 0)
        GLES20.glUniform1i(uSamplerHandle, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previousTexId)
    }

    fun update(value: GameCropSettings) {
        // Immutable snapshot; the GL thread reads the latest complete value.
        settings = value.normalized()
    }

    private fun applyCropMatrix(value: GameCropSettings) {
        // Do not apply independent X/Y fitting scales here. The stream's
        // AspectRatioMode.Adjust already fits the MediaProjection texture to
        // the encoder canvas while preserving its source aspect ratio. Applying
        // another width/height correction here squeezes the game (most visible
        // when a landscape game is streamed into a portrait canvas).
        // This filter therefore performs ONLY a uniform user zoom.
        // At zoom 0 the matrix is identity, so the captured game keeps its
        // original proportions. Positive/negative zoom scales both axes equally.
        val zoomScale = value.effectiveScale()

        // Pan is neutral at 0x. Clamp movement so the image cannot be dragged
        // completely away from the output viewport. Translation is expressed
        // in pre-scale coordinates because it is applied after the scale.
        val maxPan = (1f - 1f / zoomScale).coerceAtLeast(0f)
        val translateX = (0.5f - value.panX) * 2f * maxPan
        val translateY = (value.panY - 0.5f) * 2f * maxPan

        Matrix.setIdentityM(MVPMatrix, 0)
        Matrix.scaleM(MVPMatrix, 0, zoomScale, zoomScale, 1f)
        Matrix.translateM(MVPMatrix, 0, translateX, translateY, 0f)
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
}

/** Adds a fixed output-aspect crop before the game layout and other overlays. */
class GameCropRenderer(
    private val gl: GlInterface,
    private val sourceWidth: Int,
    private val sourceHeight: Int,
    private val outputWidth: Int,
    private val outputHeight: Int
) {
    companion object {
        private const val TAG = "FFLiveMicGameCrop"
    }

    private val baseCropSize = calculateBaseCropSize()
    private val filter = GameCropFilterRender(baseCropSize.first, baseCropSize.second)
    @Volatile private var attached = false
    @Volatile private var current = GameCropSettings()

    init {
        require(sourceWidth > 0 && sourceHeight > 0) { "Invalid screen source dimensions" }
        require(outputWidth > 0 && outputHeight > 0) { "Invalid stream output dimensions" }
    }

    private fun calculateBaseCropSize(): Pair<Float, Float> {
        val sourceAspect = sourceWidth.toFloat() / sourceHeight.toFloat()
        val outputAspect = outputWidth.toFloat() / outputHeight.toFloat()
        // Fit the complete source inside the output while preserving its
        // aspect ratio: a wider source gets vertical letterboxing; a taller
        // source gets horizontal letterboxing. Do not independently shrink
        // the source's width when it is wider, as that distorts the game image.
        return if (sourceAspect >= outputAspect) {
            100f to (outputAspect / sourceAspect * 100f)
        } else {
            (sourceAspect / outputAspect * 100f) to 100f
        }
    }

    @Synchronized
    fun attach(settings: GameCropSettings = GameCropSettings()) {
        if (attached) {
            update(settings)
            return
        }
        current = settings.normalized()
        filter.update(current)
        gl.addFilter(0, filter)
        attached = true
        Log.i(TAG, "Game crop filter attached: ${sourceWidth}x${sourceHeight} -> ${outputWidth}x${outputHeight}")
    }

    @Synchronized
    fun update(settings: GameCropSettings) {
        current = settings.normalized()
        // Safe from any caller: only a volatile settings snapshot is changed.
        filter.update(current)
    }

    fun currentSettings(): GameCropSettings = current

    @Synchronized
    fun close() {
        if (!attached) return
        try {
            gl.removeFilter(filter)
        } catch (e: Exception) {
            Log.w(TAG, "Could not remove crop filter", e)
        } finally {
            attached = false
        }
    }
}
