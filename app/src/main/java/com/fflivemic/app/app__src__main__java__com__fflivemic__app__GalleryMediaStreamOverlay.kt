package com.fflivemic.app

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import android.view.Surface
import com.pedro.encoder.input.gl.render.filters.`object`.SurfaceFilterRender
import com.pedro.library.view.GlInterface

/** Sends a user-selected gallery image or looping video into the encoded stream. */
class GalleryMediaStreamOverlay(
    private val context: Context,
    private val gl: GlInterface,
    private val layout: LayoutItem,
    private val mediaUri: Uri,
    private val isVideo: Boolean,
    private val audioEnabled: Boolean
) {
    companion object { private const val TAG = "FFGalleryMediaStream" }

    @Volatile private var closed = false
    private var added = false
    private var outputSurface: Surface? = null
    private var player: MediaPlayer? = null
    private val filter = SurfaceFilterRender { texture ->
        if (closed) return@SurfaceFilterRender
        try {
            texture.setDefaultBufferSize(1280, 720)
            val surface = Surface(texture)
            outputSurface = surface
            if (isVideo) startVideo(surface) else drawImage(surface)
        } catch (e: Exception) {
            Log.e(TAG, "Could not prepare gallery overlay surface", e)
        }
    }

    @Synchronized fun start() {
        check(!closed) { "Gallery overlay is closed" }
        updateLayout()
        gl.addFilter(filter)
        added = true
    }

    private fun updateLayout() {
        filter.setScale((layout.width * 100f).coerceIn(1f, 100f), (layout.height * 100f).coerceIn(1f, 100f))
        filter.setPosition((layout.x * 100f).coerceIn(0f, 100f), (layout.y * 100f).coerceIn(0f, 100f))
    }

    private fun drawImage(surface: Surface) {
        try {
            val bitmap = context.contentResolver.openInputStream(mediaUri)?.use { BitmapFactory.decodeStream(it) }
                ?: error("फोटो पढ़ी नहीं जा सकी")
            val canvas: Canvas = surface.lockCanvas(null)
            try {
                canvas.drawColor(Color.TRANSPARENT)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val scale = minOf(canvas.width.toFloat() / bitmap.width, canvas.height.toFloat() / bitmap.height)
                val w = bitmap.width * scale
                val h = bitmap.height * scale
                canvas.drawBitmap(bitmap, null, android.graphics.RectF((canvas.width-w)/2f, (canvas.height-h)/2f, (canvas.width+w)/2f, (canvas.height+h)/2f), paint)
            } finally { surface.unlockCanvasAndPost(canvas); bitmap.recycle() }
        } catch (e: Exception) { Log.e(TAG, "Gallery image rendering failed", e) }
    }

    private fun startVideo(surface: Surface) {
        try {
            player = MediaPlayer().apply {
                setDataSource(context, mediaUri)
                setSurface(surface)
                isLooping = true
                setVolume(if (audioEnabled) 1f else 0f, if (audioEnabled) 1f else 0f)
                setOnPreparedListener { if (!closed) it.start() }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "Gallery video playback error: $what/$extra")
                    true
                }
                prepareAsync()
            }
        } catch (e: Exception) { Log.e(TAG, "Gallery video startup failed", e) }
    }

    @Synchronized fun close() {
        if (closed) return
        closed = true
        try { player?.stop() } catch (_: Exception) { }
        try { player?.release() } catch (_: Exception) { }
        player = null
        try { if (added) gl.removeFilter(filter) } catch (e: Exception) { Log.w(TAG, "Filter removal failed", e) }
        added = false
        try { outputSurface?.release() } catch (_: Exception) { }
        outputSurface = null
    }
}
