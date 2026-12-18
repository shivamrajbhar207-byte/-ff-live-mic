package com.fflivemic.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.app.AlertDialog
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** Small, movable YouTube live-chat overlay. */
class FloatingChatOverlay(private val context: Context) {

    companion object {
        private const val TAG = "FFFloatingChat"
        private const val MAX_MESSAGES = 4
        private const val MAX_PINNED_MESSAGES = 4
        private const val MAX_AUTHOR_LENGTH = 18
        private const val MAX_MESSAGE_LENGTH = 64
    }

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private var chatPanel: LinearLayout? = null
    private var bubble: TextView? = null
    private var chatText: TextView? = null
    private var chatParams: WindowManager.LayoutParams? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    @Volatile private var visible = false
    @Volatile private var closed = false
    private val preferences = context.getSharedPreferences("ff_live_chat_overlay", Context.MODE_PRIVATE)
    private var scale = preferences.getFloat("scale", 0.82f).coerceIn(0.60f, 1.40f)
    private var textSizeSp = preferences.getFloat("text_size", 9f).coerceIn(7f, 16f)
    private var backgroundOpacity = preferences.getInt("opacity", 0).coerceIn(0, 100)
    private var savedX = preferences.getInt("x", dp(10))
    private var savedY = preferences.getInt("y", dp(105))
    private val messages = mutableListOf<String>()
    private val pinnedMessages = mutableListOf<String>()
    var onSendMessage: ((String) -> Unit)? = null

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    private fun roundedBackground(color: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(9).toFloat()
            setStroke(dp(1), Color.argb(95, 255, 255, 255))
        }

    fun show() {
        if (closed || visible) return
        if (!Settings.canDrawOverlays(context)) {
            showError("Display over other apps अनुमति चालू करें।")
            return
        }

        mainHandler.post {
            if (closed || visible) return@post
            try {
                removeBubble()

                val panel = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(6), dp(4), dp(6), dp(4))
                    background = roundedBackground(Color.argb((backgroundOpacity * 2.55f).roundToInt(), 12, 12, 16))
                }

                val header = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                }

                val title = TextView(context).apply {
                    text = "● LIVE CHAT"
                    setTextColor(Color.WHITE)
                    textSize = 10f
                    setPadding(dp(3), 0, dp(4), 0)
                    gravity = Gravity.CENTER_VERTICAL
                }

                val settingsButton = Button(context).apply {
                    text = "⚙"
                    textSize = 11f
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = 0
                    minimumHeight = 0
                    setPadding(0, 0, 0, 0)
                    setTextColor(Color.WHITE)
                    background = roundedBackground(Color.argb(150, 70, 70, 80))
                    setOnClickListener { showCustomizationDialog() }
                }

                val hideButton = Button(context).apply {
                    text = "×"
                    textSize = 14f
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = 0
                    minimumHeight = 0
                    setPadding(0, 0, 0, 0)
                    setTextColor(Color.WHITE)
                    background = roundedBackground(Color.argb(210, 170, 35, 25))
                    setOnClickListener { hide() }
                }

                header.addView(title, LinearLayout.LayoutParams(0, dp(24), 1f))
                header.addView(settingsButton, LinearLayout.LayoutParams(dp(27), dp(23)))
                header.addView(hideButton, LinearLayout.LayoutParams(dp(27), dp(23)))

                val scroll = ScrollView(context).apply {
                    isFillViewport = false
                    overScrollMode = View.OVER_SCROLL_NEVER
                    isVerticalScrollBarEnabled = false
                }

                val text = TextView(context).apply {
                    setTextColor(Color.WHITE)
                    textSize = textSizeSp
                    maxLines = MAX_MESSAGES
                    setLineSpacing(dp(1).toFloat(), 1f)
                    setPadding(dp(3), dp(3), dp(3), dp(2))
                    this.text = currentMessagesText()
                }

                scroll.addView(text, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ))

                panel.addView(header)
                panel.addView(scroll, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(66)
                ))

                val actionRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val sendButton = Button(context).apply {
                    this.text = "SEND"
                    textSize = 9f
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = 0
                    minimumHeight = 0
                    setPadding(dp(4), 0, dp(4), 0)
                    setTextColor(Color.WHITE)
                    background = roundedBackground(Color.argb(210, 30, 105, 65))
                    setOnClickListener { showSendDialog() }
                }
                val pinButton = Button(context).apply {
                    this.text = "PIN LAST"
                    textSize = 8f
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = 0
                    minimumHeight = 0
                    setPadding(dp(2), 0, dp(2), 0)
                    setTextColor(Color.WHITE)
                    background = roundedBackground(Color.argb(190, 75, 75, 90))
                    setOnClickListener {
                        val latest = messages.lastOrNull()
                        if (latest == null) showError("Pin करने के लिए अभी कोई कमेंट नहीं है।")
                        else {
                            if (latest !in pinnedMessages) pinnedMessages.add(latest)
                            while (pinnedMessages.size > MAX_PINNED_MESSAGES) pinnedMessages.removeAt(0)
                            chatText?.text = currentMessagesText()
                        }
                    }
                }
                val unpinButton = Button(context).apply {
                    this.text = "UNPIN"
                    textSize = 8f
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = 0
                    minimumHeight = 0
                    setPadding(dp(2), 0, dp(2), 0)
                    setTextColor(Color.WHITE)
                    background = roundedBackground(Color.argb(170, 110, 55, 55))
                    setOnClickListener {
                        if (pinnedMessages.isEmpty()) showError("कोई pinned कमेंट नहीं है।")
                        else {
                            pinnedMessages.removeAt(pinnedMessages.lastIndex)
                            chatText?.text = currentMessagesText()
                        }
                    }
                }
                actionRow.addView(sendButton, LinearLayout.LayoutParams(0, dp(27), 1.1f))
                actionRow.addView(pinButton, LinearLayout.LayoutParams(0, dp(27), 1f))
                actionRow.addView(unpinButton, LinearLayout.LayoutParams(0, dp(27), 0.8f))
                panel.addView(actionRow)

                val params = WindowManager.LayoutParams(
                    dp(190), dp(132), windowType,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = savedX
                    y = savedY
                }

                chatPanel = panel
                chatText = text
                chatParams = params
                panel.scaleX = scale
                panel.scaleY = scale
                setupPanelTouch(title, panel)
                windowManager.addView(panel, params)
                visible = true
                Log.i(TAG, "Compact chat overlay shown")
            } catch (e: Exception) {
                visible = false
                removeChatPanel()
                Log.e(TAG, "Overlay show failed", e)
                showError("Floating Chat Error: ${e.message ?: "Unknown error"}")
            }
        }
    }

    /**
     * User controls for overlay size, comment text size and panel transparency.
     * Values are saved locally and restored the next time the chat is opened.
     */
    private fun showCustomizationDialog() {
        if (closed) return
        try {
            val content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(8), dp(18), dp(4))
            }

            fun addSetting(label: String, max: Int, initial: Int, onChanged: (Int) -> Unit) {
                val caption = TextView(context).apply {
                    text = label
                    textSize = 13f
                    setTextColor(Color.WHITE)
                    setPadding(0, dp(8), 0, dp(2))
                }
                val seek = SeekBar(context).apply {
                    this.max = max
                    progress = initial.coerceIn(0, max)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                            if (fromUser) onChanged(progress)
                        }
                        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                    })
                }
                content.addView(caption)
                content.addView(seek, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(38)
                ))
            }

            addSetting("Chat panel size", 80, ((scale - 0.60f) / 0.80f * 80).roundToInt()) { value ->
                scale = 0.60f + (value / 80f * 0.80f)
                applyAppearance()
                preferences.edit().putFloat("scale", scale).apply()
            }
            addSetting("Comment text size", 9, (textSizeSp - 7f).roundToInt()) { value ->
                textSizeSp = 7f + value
                chatText?.textSize = textSizeSp
                preferences.edit().putFloat("text_size", textSizeSp).apply()
            }
            addSetting("Background opacity (0 = पूरी तरह पारदर्शी)", 100, backgroundOpacity) { value ->
                backgroundOpacity = value
                chatPanel?.background = roundedBackground(
                    Color.argb((backgroundOpacity * 2.55f).roundToInt(), 12, 12, 16)
                )
                preferences.edit().putInt("opacity", backgroundOpacity).apply()
            }

            val dialog = AlertDialog.Builder(context)
                .setTitle("Live Chat Customize")
                .setView(content)
                .setPositiveButton("Done", null)
                .create()
            // This settings window contains only SeekBars and buttons. Keep it
            // non-focusable so it cannot take keyboard/input focus away from
            // the game or interfere with the active MediaProjection session.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            } else {
                @Suppress("DEPRECATION")
                dialog.window?.setType(WindowManager.LayoutParams.TYPE_PHONE)
            }
            dialog.window?.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            )
            dialog.show()
        } catch (e: Exception) {
            Log.e(TAG, "Customization panel failed", e)
            showError("Chat settings नहीं खुलीं: ${e.message ?: "Unknown error"}")
        }
    }

    private fun applyAppearance() {
        val panel = chatPanel ?: return
        panel.scaleX = scale
        panel.scaleY = scale
        chatText?.textSize = textSizeSp
        chatPanel?.background = roundedBackground(
            Color.argb((backgroundOpacity * 2.55f).roundToInt(), 12, 12, 16)
        )
    }

    private fun currentMessagesText(): String {
        val pinned = pinnedMessages.joinToString("\n") { "📌 $it" }
        val recent = messages.takeLast(MAX_MESSAGES).joinToString("\n")
            .ifBlank { "अभी कोई चैट संदेश नहीं है।" }
        return listOf(pinned, recent).filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun showSendDialog() {
        if (closed) return
        val input = EditText(context).apply {
            hint = "अपना YouTube Live कमेंट लिखें"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            minLines = 1
            maxLines = 3
            filters = arrayOf(android.text.InputFilter.LengthFilter(200))
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("YouTube Live Comment")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val message = input.text?.toString()?.trim().orEmpty()
                when {
                    message.isBlank() -> showError("कमेंट खाली नहीं हो सकता।")
                    onSendMessage == null -> showError("YouTube कमेंट भेजने का कनेक्शन अभी उपलब्ध नहीं है।")
                    else -> {
                        onSendMessage?.invoke(message)
                        dialog.dismiss()
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        } else {
            @Suppress("DEPRECATION")
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_PHONE)
        }
        dialog.show()
    }

    private fun setupPanelTouch(dragView: View, panel: View) {
        val detector = ScaleGestureDetector(context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    scale = (scale * detector.scaleFactor).coerceIn(0.75f, 1.45f)
                    panel.scaleX = scale
                    panel.scaleY = scale
                    preferences.edit().putFloat("scale", scale).apply()
                    return true
                }
            })

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f

        dragView.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            val params = chatParams ?: return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> if (!detector.isInProgress && event.pointerCount == 1) {
                    params.x = (startX + event.rawX - touchX).roundToInt()
                    params.y = (startY + event.rawY - touchY).roundToInt()
                    savedX = params.x
                    savedY = params.y
                    preferences.edit().putInt("x", savedX).putInt("y", savedY).apply()
                    try { windowManager.updateViewLayout(panel, params) }
                    catch (e: Exception) { Log.w(TAG, "Panel move failed", e) }
                }
            }
            true
        }
    }

    fun addMessage(author: String, message: String) {
        if (closed) return
        val safeAuthor = author.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_AUTHOR_LENGTH)
        val safeMessage = message.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_MESSAGE_LENGTH)
        if (safeMessage.isBlank()) return

        mainHandler.post {
            if (closed) return@post
            messages.add("$safeAuthor: $safeMessage")
            while (messages.size > MAX_MESSAGES) messages.removeAt(0)
            chatText?.text = currentMessagesText()
        }
    }

    fun hide() {
        if (closed) return
        mainHandler.post {
            if (closed) return@post
            removeChatPanel()
            visible = false
            showBubble()
        }
    }

    private fun showBubble() {
        if (bubble != null || closed || !Settings.canDrawOverlays(context)) return
        try {
            val button = TextView(context).apply {
                text = "CHAT"
                textSize = 10f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(9), dp(5), dp(9), dp(5))
                background = roundedBackground(Color.argb(235, 180, 35, 20))
            }
            val params = WindowManager.LayoutParams(
                dp(54), dp(34), windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = savedX
                y = savedY
            }
            windowManager.addView(button, params)
            bubble = button
            bubbleParams = params
            setupBubbleDrag(button, params)
        } catch (e: Exception) {
            Log.e(TAG, "Bubble show failed", e)
            showError("CHAT Button Error: ${e.message ?: "Unknown error"}")
        }
    }

    private fun setupBubbleDrag(view: View, params: WindowManager.LayoutParams) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > dp(5) || kotlin.math.abs(dy) > dp(5)) moved = true
                    if (moved) {
                        params.x = (startX + dx).roundToInt()
                        params.y = (startY + dy).roundToInt()
                        savedX = params.x
                        savedY = params.y
                        preferences.edit().putInt("x", savedX).putInt("y", savedY).apply()
                        try { windowManager.updateViewLayout(view, params) }
                        catch (e: Exception) { Log.w(TAG, "Bubble move failed", e) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    // Reopen directly after a tap; don't depend on performClick()
                    // being dispatched through the custom drag touch listener.
                    if (!moved && !closed) show()
                    true
                }
                else -> true
            }
        }
    }

    private fun showError(message: String) {
        mainHandler.post {
            if (!closed) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun removeChatPanel() {
        chatPanel?.let {
            try { windowManager.removeView(it) }
            catch (e: Exception) { Log.w(TAG, "Panel removal failed", e) }
        }
        chatPanel = null
        chatText = null
        chatParams = null
    }

    private fun removeBubble() {
        bubble?.let {
            try { windowManager.removeView(it) }
            catch (e: Exception) { Log.w(TAG, "Bubble removal failed", e) }
        }
        bubble = null
        bubbleParams = null
    }

    fun close() {
        if (closed) return
        closed = true
        mainHandler.post {
            removeChatPanel()
            removeBubble()
            messages.clear()
            pinnedMessages.clear()
            visible = false
        }
    }
}
