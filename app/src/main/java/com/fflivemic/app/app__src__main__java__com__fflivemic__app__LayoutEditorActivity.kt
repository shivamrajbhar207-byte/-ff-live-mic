package com.fflivemic.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.max
import kotlin.math.min

/** Compact layout editor. Stream coordinates remain normalized 0..1. */
class LayoutEditorActivity : Activity() {
    private lateinit var preview: LayoutPreview
    private lateinit var itemStatus: TextView
    private lateinit var modeStatus: TextView
    private lateinit var cropStatus: TextView
    private lateinit var previewParams: FrameLayout.LayoutParams
    private val items = mutableListOf<LayoutItem>()
    private var selected = 0
    private var mode: StreamLayoutMode = StreamLayoutMode.LONG
    private var crop = GameCropSettings()
    private var galleryUris = mutableListOf<Uri>()
    private var galleryAudio = false
    private lateinit var galleryStatus: TextView
    private val mediaPreviewBitmaps = mutableMapOf<String, Bitmap>()
    private lateinit var galleryThumbs: LinearLayout
    private var activeActionRow: LinearLayout? = null
    private var activeActionCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = StreamLayoutMode.fromStreamMode(intent.getStringExtra(EXTRA_LAYOUT_MODE))
        items.addAll(StreamLayoutConfig.load(this, mode))
        selected = items.indexOfFirst { it.id == "game" }.coerceAtLeast(0)
        crop = GameCropConfig.load(this)
        val mediaPrefs = getSharedPreferences("gallery_media_overlay", MODE_PRIVATE)
        galleryUris = mediaPrefs.getStringSet("uris", emptySet())!!.sorted().mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }.toMutableList()
        // Migrate the previous single-media selection without losing it.
        if (galleryUris.isEmpty()) mediaPrefs.getString("uri", null)?.let { galleryUris.add(Uri.parse(it)) }
        galleryAudio = mediaPrefs.getBoolean("audio", false)
        syncGalleryItems()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12))
            setBackgroundColor(Color.rgb(6, 17, 31))
        }
        content.addView(TextView(this).apply {
            text = "CUSTOMIZE LIVE LAYOUT"
            textSize = 19f
            typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        })
        modeStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.YELLOW)
            setPadding(dp(2), dp(1), dp(2), dp(2))
        }
        content.addView(modeStatus)
        addRow(content, 34, "LONG LIVE 16:9" to { switchMode(StreamLayoutMode.LONG) },
            "SHORTS LIVE 9:16" to { switchMode(StreamLayoutMode.SHORTS) })

        val previewHolder = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(9, 20, 32))
            foregroundGravity = Gravity.CENTER
        }
        preview = LayoutPreview().apply {
            setItems(items)
            setOnSelect { index -> selected = index; updateStatus() }
        }
        val screenW = resources.displayMetrics.widthPixels - dp(20)
        val pWidth = if (mode == StreamLayoutMode.SHORTS) (screenW * 0.44f).toInt() else screenW
        val pHeight = if (mode == StreamLayoutMode.SHORTS) pWidth * 16 / 9 else pWidth * 9 / 16
        previewParams = FrameLayout.LayoutParams(pWidth, pHeight, Gravity.CENTER)
        previewHolder.addView(preview, previewParams)
        content.addView(previewHolder, LinearLayout.LayoutParams(-1, pHeight + dp(4)))

        itemStatus = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            setLineSpacing(dp(2).toFloat(), 1.0f)
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }
        content.addView(itemStatus)

        addSectionTitle(content, "GAME CROP / ZOOM")
        cropStatus = TextView(this).apply {
            setTextColor(0xFF50E8E8.toInt())
            textSize = 12f
            setLineSpacing(dp(2).toFloat(), 1.0f)
            setPadding(dp(4), dp(3), dp(4), dp(5))
        }
        content.addView(cropStatus)
        addRow(content, 32, "ZOOM +" to {
            changeCrop(zoom = (crop.zoom + ZOOM_STEP).coerceAtMost(MAX_ZOOM_OFFSET))
        }, "ZOOM −" to {
            changeCrop(zoom = (crop.zoom - ZOOM_STEP).coerceAtLeast(MIN_ZOOM_OFFSET))
        })
        addRow(content, 32, "PAN LEFT" to { changeCrop(panX = (crop.panX - 0.05f).coerceAtLeast(0f)) },
            "PAN RIGHT" to { changeCrop(panX = (crop.panX + 0.05f).coerceAtMost(1f)) })
        addRow(content, 32, "PAN UP" to { changeCrop(panY = (crop.panY - 0.05f).coerceAtLeast(0f)) },
            "PAN DOWN" to { changeCrop(panY = (crop.panY + 0.05f).coerceAtMost(1f)) })
        addRow(content, 32, "ZOOM 0" to {
            crop = GameCropSettings(zoom = 0f, panX = 0.5f, panY = 0.5f)
            GameCropConfig.save(this, crop)
            updateCropStatus()
        }, "SAVE CROP" to {
            GameCropConfig.save(this, crop)
            Toast.makeText(this, "Crop सेव हो गया", Toast.LENGTH_SHORT).show()
        })

        addSectionTitle(content, "GALLERY PHOTO / VIDEO (MULTI MEDIA)")
        galleryStatus = TextView(this).apply {
            setTextColor(0xFF50E8E8.toInt()); textSize = 11f
            setPadding(dp(2), dp(1), dp(2), dp(2))
        }
        content.addView(galleryStatus)
        galleryThumbs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        content.addView(ScrollView(this).apply { isFillViewport = false; addView(galleryThumbs) }, LinearLayout.LayoutParams(-1, dp(92)))
        addRow(content, 32, "ADD PHOTOS / VIDEOS" to { openGalleryPicker() },
            "REMOVE SELECTED MEDIA" to { removeSelectedMedia() })
        addRow(content, 32, "VIDEO AUDIO ON / OFF" to {
            galleryAudio = !galleryAudio
            getSharedPreferences("gallery_media_overlay", MODE_PRIVATE).edit().putBoolean("audio", galleryAudio).apply()
            updateGalleryStatus()
        }, "SHOW / HIDE SELECTED" to {
            val item = items.getOrNull(selected)
            if (item != null && item.id.startsWith("gallery_media_")) changeSelected { it.copy(visible = !it.visible) }
        })
        addRow(content, 32, "MEDIA SIZE +" to {
            if (items.getOrNull(selected)?.id?.startsWith("gallery_media_") == true) changeSelected { it.copy(width = min(1f-it.x, it.width+STEP).coerceAtLeast(MIN_SIZE), height = min(1f-it.y, it.height+STEP).coerceAtLeast(MIN_SIZE)) }
        }, "MEDIA SIZE −" to {
            if (items.getOrNull(selected)?.id?.startsWith("gallery_media_") == true) changeSelected { it.copy(width = max(MIN_SIZE, it.width-STEP), height = max(MIN_SIZE, it.height-STEP)) }
        })
        addSectionTitle(content, "SELECTED ITEM")
        addRow(content, 32, "SHOW / HIDE" to { changeSelected { it.copy(visible = !it.visible) } },
            "RESET ITEM" to {
                val id = items.getOrNull(selected)?.id
                StreamLayoutConfig.defaults(mode).firstOrNull { it.id == id }?.let { items[selected] = it; refresh() }
            })
        addRow(content, 32, "WIDTH +" to { changeSelected { it.copy(width = min(1f - it.x, it.width + STEP).coerceAtLeast(MIN_SIZE)) } },
            "WIDTH −" to { changeSelected { it.copy(width = max(MIN_SIZE, it.width - STEP)) } })
        addRow(content, 32, "HEIGHT +" to { changeSelected { it.copy(height = min(1f - it.y, it.height + STEP).coerceAtLeast(MIN_SIZE)) } },
            "HEIGHT −" to { changeSelected { it.copy(height = max(MIN_SIZE, it.height - STEP)) } })
        addRow(content, 34, "RESET ALL" to {
            items.clear(); items.addAll(StreamLayoutConfig.defaults(mode))
            selected = items.indexOfFirst { it.id == "game" }.coerceAtLeast(0); refresh()
        }, "SAVE LAYOUT" to {
            StreamLayoutConfig.save(this, items, mode)
            GameCropConfig.save(this, crop)
            Toast.makeText(this, "Layout सेव हो गया", Toast.LENGTH_SHORT).show()
            finish()
        })

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        setContentView(scroll)
        updateStatus()
        updateCropStatus()
        rebuildGalleryThumbnails(galleryThumbs)
        updateGalleryStatus()
    }

    private fun rebuildGalleryThumbnails(container: LinearLayout) {
        container.removeAllViews()
        galleryUris.forEachIndexed { index, uri ->
            val bitmap = loadMediaThumbnail(uri)
            val tile = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(3), dp(2), dp(3), dp(2)); setBackgroundColor(0xFF172B40.toInt()) }
            val image = ImageView(this).apply {
                setBackgroundColor(0xFF263D55.toInt()); scaleType = ImageView.ScaleType.CENTER_CROP
                if (bitmap != null) setImageBitmap(bitmap)
                else setImageResource(android.R.drawable.ic_menu_report_image)
                setOnClickListener {
                    selected = items.indexOfFirst { it.id == "gallery_media_$index" }.coerceAtLeast(0)
                    refresh()
                }
            }
            tile.addView(image, LinearLayout.LayoutParams(dp(68), dp(58)))
            val label = TextView(this).apply { text = "${index + 1} • ${if (contentResolver.getType(uri).orEmpty().startsWith("video/")) "VIDEO ▶" else "PHOTO"}"; textSize = 9f; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
            tile.addView(label, LinearLayout.LayoutParams(dp(68), dp(22)))
            container.addView(tile, LinearLayout.LayoutParams(dp(74), dp(84)).apply { marginEnd = dp(4) })
        }
    }

    private fun loadMediaThumbnail(uri: Uri): Bitmap? {
        val key = uri.toString()
        mediaPreviewBitmaps[key]?.let { return it }
        val bitmap = try {
            if (contentResolver.getType(uri).orEmpty().startsWith("video/")) {
                val retriever = MediaMetadataRetriever()
                try { retriever.setDataSource(this, uri); retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) } finally { retriever.release() }
            } else contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
        } catch (_: Exception) { null }
        if (bitmap != null) mediaPreviewBitmaps[key] = bitmap
        return bitmap
    }

    private fun openGalleryPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_GALLERY_MEDIA)
    }

    @Deprecated("Legacy activity result is used for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_GALLERY_MEDIA || resultCode != RESULT_OK) return
        val selectedUris = mutableListOf<Uri>()
        data?.clipData?.let { clip -> for (i in 0 until clip.itemCount) selectedUris.add(clip.getItemAt(i).uri) }
        if (selectedUris.isEmpty()) data?.data?.let { selectedUris.add(it) }
        if (selectedUris.isEmpty()) return
        val flags = (data?.flags ?: 0) and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        selectedUris.forEach { uri ->
            val mime = contentResolver.getType(uri).orEmpty()
            if (mime.startsWith("image/") || mime.startsWith("video/")) {
                try { contentResolver.takePersistableUriPermission(uri, flags) } catch (_: Exception) { }
                if (!galleryUris.contains(uri)) galleryUris.add(uri)
            }
        }
        persistGalleryUris()
        syncGalleryItems()
        if (::galleryThumbs.isInitialized) rebuildGalleryThumbnails(galleryThumbs)
        selected = items.indexOfLast { it.id.startsWith("gallery_media_") }.coerceAtLeast(0)
        refresh(); updateGalleryStatus()
        Toast.makeText(this, "${galleryUris.size} फोटो/वीडियो जोड़ दिए", Toast.LENGTH_SHORT).show()
    }

    private fun persistGalleryUris() {
        getSharedPreferences("gallery_media_overlay", MODE_PRIVATE).edit()
            .putStringSet("uris", galleryUris.map { it.toString() }.toSet()).apply()
    }

    private fun syncGalleryItems() {
        val wanted = galleryUris.indices.map { "gallery_media_$it" }.toSet()
        items.removeAll { it.id.startsWith("gallery_media_") && it.id !in wanted }
        galleryUris.forEachIndexed { index, _ ->
            val id = "gallery_media_$index"
            if (items.none { it.id == id }) {
                val offset = index % 5
                items.add(LayoutItem(id, 0.08f + offset * 0.04f, 0.08f + offset * 0.04f, 0.30f, 0.30f, true))
            }
        }
    }

    private fun removeSelectedMedia() {
        val item = items.getOrNull(selected) ?: return
        if (!item.id.startsWith("gallery_media_")) return
        val index = item.id.removePrefix("gallery_media_").toIntOrNull() ?: return
        if (index in galleryUris.indices) galleryUris.removeAt(index)
        persistGalleryUris()
        if (::galleryThumbs.isInitialized) rebuildGalleryThumbnails(galleryThumbs)
        // Rebuild stable IDs and default positions after a deletion.
        items.removeAll { it.id.startsWith("gallery_media_") }
        syncGalleryItems(); selected = items.indexOfFirst { it.id == "game" }.coerceAtLeast(0)
        refresh()
    }

    private fun updateGalleryStatus() {
        if (!::galleryStatus.isInitialized) return
        val visible = items.count { it.id.startsWith("gallery_media_") && it.visible }
        galleryStatus.text = "${galleryUris.size} MEDIA SELECTED | $visible LIVE ON | VIDEO AUDIO ${if (galleryAudio) "ON" else "OFF"}"
    }

    private fun switchMode(next: StreamLayoutMode) {
        if (mode == next) return
        StreamLayoutConfig.save(this, items, mode)
        mode = next
        items.clear(); items.addAll(StreamLayoutConfig.load(this, mode))
        selected = items.indexOfFirst { it.id == "game" }.coerceAtLeast(0)
        modeStatus.text = modeLabel()
        val screenW = resources.displayMetrics.widthPixels - dp(20)
        val w = if (mode == StreamLayoutMode.SHORTS) (screenW * 0.44f).toInt() else screenW
        previewParams.width = w
        previewParams.height = if (mode == StreamLayoutMode.SHORTS) w * 16 / 9 else w * 9 / 16
        preview.layoutParams = previewParams
        (preview.parent as? View)?.layoutParams = LinearLayout.LayoutParams(-1, previewParams.height + dp(4))
        refresh()
    }

    private fun modeLabel() = if (mode == StreamLayoutMode.LONG) "MODE: LONG LIVE (16:9)" else "MODE: SHORTS LIVE (9:16)"
    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun addSectionTitle(parent: LinearLayout, title: String) {
        // Start a fresh compact button grid after each section heading.
        activeActionRow = null
        activeActionCount = 0
        val heading = TextView(this).apply {
            text = "  ✦  $title"
            textSize = 12f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            setTextColor(0xFF72E7F2.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF142B48.toInt(), 0xFF101B31.toInt())
            ).apply { cornerRadius = dp(10).toFloat(); setStroke(dp(1), 0xFF29466A.toInt()) }
        }
        parent.addView(heading, LinearLayout.LayoutParams(-1, dp(34)).apply {
            topMargin = dp(9); bottomMargin = dp(5)
        })
    }

    /**
     * Editing-app style compact tile grid.
     * Consecutive pairs are combined into one four-column row so controls stay
     * short and nearly square instead of stretching into long horizontal bars.
     */
    private fun addRow(parent: LinearLayout, height: Int, vararg actions: Pair<String, () -> Unit>) {
        actions.forEach { (label, action) ->
            var row = activeActionRow
            if (row == null || activeActionCount >= 4) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    weightSum = 4f
                }
                parent.addView(row, LinearLayout.LayoutParams(-1, -2))
                activeActionRow = row
                activeActionCount = 0
            }

            val tileText = when (label) {
                "LONG LIVE 16:9" -> "▭\nLONG LIVE"
                "SHORTS LIVE 9:16" -> "▯\nSHORTS"
                "ZOOM +" -> "＋\nZOOM IN"
                "ZOOM −" -> "−\nZOOM OUT"
                "PAN LEFT" -> "←\nLEFT"
                "PAN RIGHT" -> "→\nRIGHT"
                "PAN UP" -> "↑\nUP"
                "PAN DOWN" -> "↓\nDOWN"
                "ZOOM 0" -> "⟲\nRESET"
                "SAVE CROP" -> "✓\nSAVE CROP"
                "ADD PHOTOS / VIDEOS" -> "▧\nADD MEDIA"
                "REMOVE SELECTED MEDIA" -> "⌫\nREMOVE"
                "VIDEO AUDIO ON / OFF" -> "♫\nAUDIO"
                "SHOW / HIDE SELECTED", "SHOW / HIDE" -> "◉\nSHOW / HIDE"
                "MEDIA SIZE +" -> "＋\nSIZE +"
                "MEDIA SIZE −" -> "−\nSIZE −"
                "RESET ITEM" -> "⟲\nRESET"
                "WIDTH +" -> "↔＋\nWIDTH +"
                "WIDTH −" -> "↔−\nWIDTH −"
                "HEIGHT +" -> "↕＋\nHEIGHT +"
                "HEIGHT −" -> "↕−\nHEIGHT −"
                "RESET ALL" -> "⟲\nRESET ALL"
                "SAVE LAYOUT" -> "✓\nSAVE"
                else -> label.replace(" / ", "\n").replace("  ", " ")
            }
            val tile = Button(this).apply {
                text = tileText
                textSize = 9f
                isAllCaps = false
                gravity = Gravity.CENTER
                setTextColor(0xFFF2F7FF.toInt())
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setLineSpacing(0f, 0.92f)
                setPadding(dp(2), dp(2), dp(2), dp(2))
                minHeight = 0
                minimumHeight = 0
                minimumWidth = 0
                stateListAnimator = null
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(11).toFloat()
                    setColor(if (label == "SAVE LAYOUT") 0xFF0758D8.toInt() else 0xFF172640.toInt())
                    setStroke(dp(1), if (label == "SAVE LAYOUT") 0xFF25B9FF.toInt() else 0xFF334C70.toInt())
                }
                elevation = dp(1).toFloat()
                setOnClickListener { action() }
                contentDescription = label
            }
            row.addView(tile, LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                if (activeActionCount > 0) marginStart = dp(5)
                marginEnd = dp(2)
                bottomMargin = dp(5)
            })
            activeActionCount++
            if (activeActionCount >= 4) {
                activeActionRow = null
                activeActionCount = 0
            }
        }
    }

    private fun changeCrop(zoom: Float = crop.zoom, panX: Float = crop.panX, panY: Float = crop.panY) {
        crop = GameCropSettings(zoom, panX, panY).normalized()
        GameCropConfig.save(this, crop)
        updateCropStatus()
    }

    private fun updateCropStatus() {
        // 0.00 is the untouched, full original game frame (100%).
        // Positive values zoom in; negative values zoom out from the fitted frame.
        val currentScale = (1f + crop.zoom).coerceAtLeast(0.25f)
        val zoomOffsetLabel = if (crop.zoom > 0f) "+${"%.2f".format(crop.zoom)}"
            else "${"%.2f".format(crop.zoom)}"
        val zoomInRemaining = (MAX_ZOOM_OFFSET - crop.zoom).coerceAtLeast(0f)
        val zoomOutRemaining = (crop.zoom - MIN_ZOOM_OFFSET).coerceAtLeast(0f)

        val outputWidth = if (mode == StreamLayoutMode.SHORTS) 1080 else 1920
        val outputHeight = if (mode == StreamLayoutMode.SHORTS) 1920 else 1080
        cropStatus.text =
            "GAME ZOOM: ${"%.0f".format(currentScale * 100f)}%  |  ZOOM CHANGE: $zoomOffsetLabel\n" +
            "OUTPUT: ${outputWidth} × ${outputHeight} px\n" +
            "ZOOM RANGE LEFT: +${"%.2f".format(zoomInRemaining)}x IN  |  ${"%.2f".format(zoomOutRemaining)}x OUT\n" +
            "CROP POSITION: PAN X ${(crop.panX * 100).toInt()}%  |  PAN Y ${(crop.panY * 100).toInt()}%"
    }

    private fun changeSelected(change: (LayoutItem) -> LayoutItem) {
        val old = items.getOrNull(selected) ?: return
        items[selected] = change(old).normalizedForEditor(); refresh()
    }
    private fun refresh() { preview.setItems(items); updateStatus(); updateGalleryStatus() }
    private fun updateStatus() {
        val item = items.getOrNull(selected) ?: return
        val x = (item.x * 100f).toInt()
        val y = (item.y * 100f).toInt()
        val w = (item.width * 100f).toInt()
        val h = (item.height * 100f).toInt()
        val occupied = (item.width * item.height * 100f).toInt()
        // These are stream-output pixels, not the phone's screen resolution.
        val canvasWidth = if (mode == StreamLayoutMode.SHORTS) 1080 else 1920
        val canvasHeight = if (mode == StreamLayoutMode.SHORTS) 1920 else 1080
        val pixelX = (item.x * canvasWidth).toInt()
        val pixelY = (item.y * canvasHeight).toInt()
        val pixelW = (item.width * canvasWidth).toInt()
        val pixelH = (item.height * canvasHeight).toInt()
        val selectedInfo = "${item.id.uppercase()} • ${if (item.visible) "ON" else "OFF"}\n" +
            "POSITION: X $x%  |  Y $y%  ($pixelX, $pixelY px)\n" +
            "SIZE: W $w%  |  H $h%  ($pixelW × $pixelH px)\n" +
            "CANVAS: ${canvasWidth} × ${canvasHeight} px  |  AREA: $occupied%"
        itemStatus.text = if (item.id == "game") {
            val gameZoom = (1f + crop.zoom).coerceAtLeast(0.25f) * 100f
            selectedInfo + "\nGAME ZOOM: ${"%.0f".format(gameZoom)}%  |  SCREEN SPACE: $occupied%"
        } else {
            selectedInfo
        }
        modeStatus.text = modeLabel()
    }
    private fun LayoutItem.normalizedForEditor(): LayoutItem {
        val w = width.coerceIn(MIN_SIZE, 1f); val h = height.coerceIn(MIN_SIZE, 1f)
        return copy(x = x.coerceIn(0f, 1f - w), y = y.coerceIn(0f, 1f - h), width = w, height = h)
    }

    private inner class LayoutPreview : View(this@LayoutEditorActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var data: MutableList<LayoutItem> = mutableListOf()
        private var active = -1; private var resizing = false
        private var lastX = 0f; private var lastY = 0f
        private var selectCallback: ((Int) -> Unit)? = null
        private val handleSize get() = dp(18).toFloat()
        init { setBackgroundColor(Color.BLACK) }
        fun setItems(value: MutableList<LayoutItem>) { data = value; invalidate() }
        fun setOnSelect(callback: (Int) -> Unit) { selectCallback = callback }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas); canvas.drawColor(Color.rgb(9, 20, 32))
            paint.color = 0x334D7188; paint.strokeWidth = dp(1).toFloat()
            for (i in 1..9) {
                val gx = width * i / 10f; val gy = height * i / 10f
                canvas.drawLine(gx, 0f, gx, height.toFloat(), paint)
                canvas.drawLine(0f, gy, width.toFloat(), gy, paint)
            }
            data.forEachIndexed { index, item ->
                if (!item.visible) return@forEachIndexed
                val l = item.x * width; val t = item.y * height
                val r = l + item.width * width; val b = t + item.height * height
                paint.style = Paint.Style.FILL
                paint.color = when { item.id == "game" -> 0x665A91AA; item.id == "facecam" -> 0xAAE67E22.toInt(); item.id == "comments" -> 0xAA247A9B.toInt(); item.id.startsWith("gallery_media_") -> 0xAA8052B5.toInt(); else -> 0xAA8052B5.toInt() }
                canvas.drawRect(l, t, r, b, paint)
                if (item.id.startsWith("gallery_media_")) {
                    val mediaIndex = item.id.removePrefix("gallery_media_").toIntOrNull()
                    val uri = mediaIndex?.let { galleryUris.getOrNull(it) }
                    val bitmap = uri?.let { loadMediaThumbnail(it) }
                    if (bitmap != null) {
                        canvas.save()
                        canvas.clipRect(l, t, r, b)
                        val scale = max((r-l)/bitmap.width, (b-t)/bitmap.height)
                        val bw = bitmap.width * scale; val bh = bitmap.height * scale
                        val dst = android.graphics.RectF((l+r-bw)/2f, (t+b-bh)/2f, (l+r+bw)/2f, (t+b+bh)/2f)
                        paint.alpha = 255; canvas.drawBitmap(bitmap, null, dst, paint); paint.alpha = 255
                        canvas.restore()
                    }
                    if (uri != null && contentResolver.getType(uri).orEmpty().startsWith("video/")) {
                        paint.color = Color.WHITE; paint.textSize = dp(20).toFloat(); canvas.drawText("▶", (l+r)/2f-dp(6), (t+b)/2f+dp(7), paint)
                    }
                }
                paint.style = Paint.Style.STROKE; paint.color = if (index == selected) Color.YELLOW else Color.WHITE
                paint.strokeWidth = if (index == selected) dp(2).toFloat() else dp(1).toFloat()
                canvas.drawRect(l, t, r, b, paint)
                paint.style = Paint.Style.FILL; paint.color = Color.WHITE; paint.textSize = dp(11).toFloat()
                val label = item.id.uppercase()
                if (r - l > dp(42)) canvas.drawText(label, l + dp(4), t + dp(14), paint)
                if (index == selected) { paint.color = Color.YELLOW; canvas.drawCircle(r, b, handleSize / 2f, paint) }
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    active = data.indices.reversed().firstOrNull { i ->
                        val a = data[i]; a.visible && event.x >= a.x * width && event.x <= (a.x + a.width) * width && event.y >= a.y * height && event.y <= (a.y + a.height) * height
                    } ?: -1
                    if (active >= 0) {
                        // Prevent the outer page ScrollView from stealing drag gestures.
                        parent?.requestDisallowInterceptTouchEvent(true)
                        selected = active; val item = data[active]
                        val right = (item.x + item.width) * width; val bottom = (item.y + item.height) * height
                        resizing = event.x >= right - handleSize && event.y >= bottom - handleSize
                        lastX = event.x; lastY = event.y; selectCallback?.invoke(active); invalidate(); return true
                    }
                }
                MotionEvent.ACTION_MOVE -> if (active >= 0) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val old = data[active]; val dx = (event.x - lastX) / max(1, width); val dy = (event.y - lastY) / max(1, height)
                    data[active] = if (resizing) {
                        old.copy(width = (old.width + dx).coerceIn(MIN_SIZE, 1f - old.x), height = (old.height + dy).coerceIn(MIN_SIZE, 1f - old.y))
                    } else old.copy(x = (old.x + dx).coerceIn(0f, 1f - old.width), y = (old.y + dy).coerceIn(0f, 1f - old.height))
                    lastX = event.x; lastY = event.y; invalidate(); updateStatus(); return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Allow normal page scrolling again when item editing finishes.
                    parent?.requestDisallowInterceptTouchEvent(false)
                    // Persist drag/resize immediately so leaving the editor does not lose changes.
                    if (active >= 0) StreamLayoutConfig.save(this@LayoutEditorActivity, items, mode)
                    active = -1
                    resizing = false
                    return true
                }
            }
            return true
        }
    }

    companion object {
        const val EXTRA_LAYOUT_MODE = "stream_layout_mode"
        private const val REQUEST_GALLERY_MEDIA = 7402
        private const val STEP = 0.04f
        private const val MIN_SIZE = 0.08f
        private const val ZOOM_STEP = 0.25f
        private const val MIN_ZOOM_OFFSET = -0.75f
        private const val MAX_ZOOM_OFFSET = 3f
    }
}
