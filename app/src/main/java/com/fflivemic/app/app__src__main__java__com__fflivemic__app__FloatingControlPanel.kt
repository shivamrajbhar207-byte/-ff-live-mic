package com.fflivemic.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** Quick-settings style movable controls for the active streaming foreground service. */
class FloatingControlPanel(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
    }

    private var panel: LinearLayout? = null
    private var layout: WindowManager.LayoutParams? = null
    private var micMuted = false
    private var facecamOn = false
    private var chatOn = false
    private var recordingOn = false
    private var micTile: TextView? = null
    private var faceTile: TextView? = null
    private var chatTile: TextView? = null
    private var recordTile: TextView? = null

    fun show() {
        if (panel != null || !Settings.canDrawOverlays(context)) return

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), dp(8), dp(9), dp(8))
            background = rounded(0xD916202B.toInt(), dp(18))
            alpha = 0.96f
        }
        val header = TextView(context).apply {
            text = "🔥 FF LIVE MIC   •   DRAG"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(6), dp(5), dp(6), dp(9))
        }
        root.addView(header)

        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(grid)
        val row1 = gridRow(grid)
        micTile = addTile(row1, "🎙", "MIC", !micMuted) { toggleMic() }
        faceTile = addTile(row1, "📷", "FACE", facecamOn) {
            facecamOn = !facecamOn
            refreshTile(faceTile, "📷", "FACE", facecamOn)
            send(if (facecamOn) CaptureService.ACTION_FACECAM_ON else CaptureService.ACTION_FACECAM_OFF)
        }
        chatTile = addTile(row1, "💬", "CHAT", chatOn) {
            chatOn = !chatOn
            refreshTile(chatTile, "💬", "CHAT", chatOn)
            send(if (chatOn) CaptureService.ACTION_CHAT_ON else CaptureService.ACTION_CHAT_OFF)
        }
        addTile(row1, "📡", "RECONNECT", null) { send(CaptureService.ACTION_RECONNECT) }

        val row2 = gridRow(grid)
        recordTile = addTile(row2, "⏺", "RECORD", recordingOn) {
            recordingOn = !recordingOn
            refreshTile(recordTile, "⏺", "RECORD", recordingOn)
            send(CaptureService.ACTION_RECORD_TOGGLE)
        }
        addTile(row2, "➖", "MINIMIZE", null) { minimize() }
        addTile(row2, "⏹", "STOP LIVE", null) {
            send(CaptureService.ACTION_STOP)
            close()
        }
        addTile(row2, "⚙️", "SETTINGS", null) {
            val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent != null) context.startActivity(intent)
        }

        addVolumeControl(root, "🎮 GAME", "game_volume", 85)
        addVolumeControl(root, "🎙 MIC", "mic_volume", 150)

        val lp = WindowManager.LayoutParams(
            dp(304), WindowManager.LayoutParams.WRAP_CONTENT, windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(120)
        }
        panel = root
        layout = lp
        drag(header, root)
        try { wm.addView(root, lp) } catch (_: Exception) { panel = null; layout = null }
    }

    private fun gridRow(parent: LinearLayout) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        parent.addView(this, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun addTile(
        row: LinearLayout,
        glyph: String,
        label: String,
        enabled: Boolean?,
        action: () -> Unit
    ): TextView {
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(1), dp(3), dp(1), dp(5))
            isClickable = true
            isFocusable = true
        }
        val circle = TextView(context).apply {
            text = glyph
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = circleBackground(tileColor(enabled))
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                gravity = Gravity.CENTER
            }
        }
        val caption = TextView(context).apply {
            text = label
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(0xFFE7EDF4.toInt())
            maxLines = 2
            setPadding(0, dp(4), 0, 0)
        }
        tile.addView(circle)
        tile.addView(caption, LinearLayout.LayoutParams(-1, dp(27)))
        tile.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        tile.setOnClickListener { action() }
        row.addView(tile)
        return circle
    }

    private fun refreshTile(tile: TextView?, glyph: String, label: String, enabled: Boolean) {
        tile?.apply {
            text = glyph
            background = circleBackground(tileColor(enabled))
            contentDescription = "$label ${if (enabled) "ON" else "OFF"}"
        }
    }

    private fun addVolumeControl(root: LinearLayout, title: String, extraName: String, initial: Int) {
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(4), dp(5), dp(1))
        }
        val label = TextView(context).apply {
            text = "$title  ${initial}%"
            textSize = 10f
            setTextColor(Color.WHITE)
        }
        val slider = SeekBar(context).apply {
            max = 200
            progress = initial
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    label.text = "$title  ${progress}%"
                    if (fromUser) sendAudioLevel(extraName, progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        line.addView(label)
        line.addView(slider, LinearLayout.LayoutParams(-1, dp(28)))
        root.addView(line)
    }

    private fun sendAudioLevel(extraName: String, value: Int) {
        val intent = Intent(context, CaptureService::class.java)
            .setAction("com.fflivemic.app.SET_AUDIO_LEVEL")
            .putExtra(extraName, value)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
    }

    private fun toggleMic() {
        micMuted = !micMuted
        send(CaptureService.ACTION_MIC_TOGGLE)
        refreshTile(micTile, "🎙", "MIC", !micMuted)
    }

    private fun tileColor(enabled: Boolean?): Int = when (enabled) {
        true -> 0xFF176B50.toInt()
        false -> 0xFF3A3D43.toInt()
        null -> 0xFF343A43.toInt()
    }

    fun setMicMuted(value: Boolean) {
        micMuted = value
        refreshTile(micTile, "🎙", "MIC", !micMuted)
    }

    private fun send(action: String) {
        val intent = Intent(context, CaptureService::class.java).setAction(action)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
    }

    private fun minimize() {
        val old = panel ?: return
        val lp = layout ?: return
        try { wm.removeView(old) } catch (_: Exception) { }
        val bubble = TextView(context).apply {
            text = "FF"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(0xDDB3261E.toInt(), dp(28))
            alpha = 0.92f
            setOnClickListener {
                try { wm.removeView(this) } catch (_: Exception) { }
                minimizedBubble = null
                panel = null
                show()
            }
        }
        val bp = WindowManager.LayoutParams(
            dp(48), dp(48), windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = lp.x; y = lp.y }
        panel = null
        try { wm.addView(bubble, bp) } catch (_: Exception) { }
        minimizedBubble = bubble
        minimizedParams = bp
        drag(bubble, bubble)
    }

    private var minimizedBubble: TextView? = null
    private var minimizedParams: WindowManager.LayoutParams? = null

    private fun drag(handle: View, target: View) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        val threshold = dp(8)
        handle.setOnTouchListener { _, event ->
            val params = (if (target === minimizedBubble) minimizedParams else layout)
                ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = params.x; startY = params.y; touchX = event.rawX; touchY = event.rawY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX; val dy = event.rawY - touchY
                    if (!moved && (kotlin.math.abs(dx) > threshold || kotlin.math.abs(dy) > threshold)) moved = true
                    if (moved) { params.x = (startX + dx).roundToInt(); params.y = (startY + dy).roundToInt(); try { wm.updateViewLayout(target, params) } catch (_: Exception) { } }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!moved) handle.performClick(); true }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    fun close() {
        panel?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        panel = null
        minimizedBubble?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        minimizedBubble = null
        layout = null
        minimizedParams = null
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        setStroke(dp(1), 0x665D7894)
    }

    private fun circleBackground(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke(dp(1), 0x335D7894)
    }

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).roundToInt()
}
