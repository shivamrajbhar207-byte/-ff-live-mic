package com.fflivemic.app

import java.util.concurrent.CopyOnWriteArraySet

/**
 * In-process connection between MainActivity and CaptureService.
 * Carries YouTube chat messages, overlay ON/OFF state and outgoing comments.
 */
object StreamChatBus {

    data class ChatLine(
        val author: String,
        val message: String
    )

    fun interface SendMessageHandler {
        fun send(message: String, callback: (success: Boolean, status: String) -> Unit)
    }

    interface Listener {
        fun onChatEnabled(enabled: Boolean)
        fun onChatMessage(line: ChatLine)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile
    private var overlayEnabled = false

    @Volatile
    private var sendMessageHandler: SendMessageHandler? = null

    fun register(listener: Listener) {
        listeners.add(listener)
        listener.onChatEnabled(overlayEnabled)
    }

    fun unregister(listener: Listener) {
        listeners.remove(listener)
    }

    fun setOverlayEnabled(enabled: Boolean) {
        overlayEnabled = enabled
        listeners.forEach { listener -> listener.onChatEnabled(enabled) }
    }

    fun publish(author: String, message: String) {
        if (!overlayEnabled || message.isBlank()) return

        val line = ChatLine(
            author = author.take(40),
            message = message.take(180)
        )
        listeners.forEach { listener -> listener.onChatMessage(line) }
    }

    /** MainActivity installs the authenticated YouTube sender. */
    fun setSendMessageHandler(handler: SendMessageHandler?) {
        sendMessageHandler = handler
    }

    /** CaptureService forwards Floating Chat's Send action to MainActivity. */
    fun sendMessage(
        message: String,
        callback: (success: Boolean, status: String) -> Unit
    ) {
        val handler = sendMessageHandler
        if (handler == null) {
            callback(false, "YouTube अकाउंट कनेक्ट नहीं है या Chat सेवा चालू नहीं है।")
            return
        }
        handler.send(message, callback)
    }

    fun isOverlayEnabled(): Boolean = overlayEnabled
}
