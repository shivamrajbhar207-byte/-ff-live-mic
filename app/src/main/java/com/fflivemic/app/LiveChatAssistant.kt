package com.fflivemic.app

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

/** Local chat helpers: optional TTS, basic flood filtering, welcome notices and commands. */
class LiveChatAssistant(context: Context) : TextToSpeech.OnInitListener {

    data class Result(
        val displayMessage: String,
        val welcomeMessage: String? = null,
        val botReply: String? = null,
        val suppressedReason: String? = null
    )

    companion object {
        private const val TAG = "FFLiveChatAssistant"
        private const val DUPLICATE_WINDOW_MS = 12_000L
        private const val FLOOD_WINDOW_MS = 8_000L
        private const val MAX_MESSAGES_PER_WINDOW = 4
        private val PROFANITY = listOf(
            "fuck", "fucker", "fucking", "shit", "bitch", "asshole",
            "bastard", "motherfucker", "chutiya", "madarchod", "bhenchod",
            "gaand", "gandu", "harami"
        )
    }

    private val appContext = context.applicationContext
    private val speech = TextToSpeech(appContext, this)
    @Volatile private var speechReady = false
    @Volatile var ttsEnabled: Boolean = false
        private set
    @Volatile var filterEnabled: Boolean = true
        private set

    private val greetedAuthors = LinkedHashSet<String>()
    private val lastMessageByAuthor = HashMap<String, Pair<String, Long>>()
    private val burstByAuthor = HashMap<String, Pair<Long, Int>>()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = speech.setLanguage(Locale.getDefault())
            speechReady = result != TextToSpeech.LANG_MISSING_DATA &&
                result != TextToSpeech.LANG_NOT_SUPPORTED
            if (!speechReady) {
                speechReady = speech.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE
            }
        } else {
            Log.w(TAG, "Text-to-speech initialization failed: $status")
        }
    }

    fun setTtsEnabled(enabled: Boolean) {
        ttsEnabled = enabled
        if (!enabled && speechReady) speech.stop()
    }

    fun setFilterEnabled(enabled: Boolean) {
        filterEnabled = enabled
    }

    @Synchronized
    fun process(
        author: String,
        rawMessage: String,
        viewers: Long? = null,
        likes: Long? = null
    ): Result? {
        val name = author.trim().ifBlank { "Viewer" }.take(40)
        val message = rawMessage.trim().take(250)
        if (message.isBlank()) return null

        val now = System.currentTimeMillis()
        val authorKey = name.lowercase(Locale.ROOT)

        if (filterEnabled) {
            val previous = lastMessageByAuthor[authorKey]
            if (previous != null && previous.first.equals(message, ignoreCase = true) &&
                now - previous.second < DUPLICATE_WINDOW_MS
            ) {
                return Result(message, suppressedReason = "एक जैसा संदेश बार-बार भेजा गया")
            }

            val burst = burstByAuthor[authorKey]
            val count = if (burst == null || now - burst.first > FLOOD_WINDOW_MS) {
                1
            } else {
                burst.second + 1
            }
            burstByAuthor[authorKey] = now to count
            if (count > MAX_MESSAGES_PER_WINDOW) {
                return Result(message, suppressedReason = "बहुत तेज़ संदेश भेजे जा रहे हैं")
            }

            val urlCount = Regex("https?://|www\\.", RegexOption.IGNORE_CASE)
                .findAll(message).count()
            if (urlCount > 1) {
                return Result(message, suppressedReason = "लिंक स्पैम फ़िल्टर")
            }
            lastMessageByAuthor[authorKey] = message to now
        }

        val display = if (filterEnabled) maskProfanity(message) else message
        val welcome = if (greetedAuthors.add(authorKey)) "नए दर्शक का स्वागत है: $name" else null
        val reply = commandReply(display, viewers, likes)

        if (ttsEnabled && speechReady && reply == null) {
            val spoken = "$name ने कहा: $display".take(240)
            speech.speak(spoken, TextToSpeech.QUEUE_ADD, null, "chat-${now}")
        }

        return Result(display, welcome, reply)
    }

    private fun maskProfanity(input: String): String {
        var output = input
        PROFANITY.forEach { word ->
            output = Regex("(?i)\\b${Regex.escape(word)}\\b").replace(output) { match ->
                "*".repeat(match.value.length.coerceAtMost(12))
            }
        }
        return output
    }

    private fun commandReply(message: String, viewers: Long?, likes: Long?): String? {
        val command = message.trim().lowercase(Locale.ROOT).substringBefore(' ')
        return when (command) {
            "!help", "!commands" -> "कमांड: !help, !viewers, !likes, !about"
            "!viewers" -> "अभी लाइव दर्शक: ${viewers?.toString() ?: "उपलब्ध नहीं"}"
            "!likes" -> "अभी लाइक: ${likes?.toString() ?: "उपलब्ध नहीं"}"
            "!about" -> "आप FF Live Mic के साथ लाइव चैट देख रहे हैं।"
            else -> null
        }
    }

    @Synchronized
    fun resetSession() {
        greetedAuthors.clear()
        lastMessageByAuthor.clear()
        burstByAuthor.clear()
    }

    fun shutdown() {
        ttsEnabled = false
        if (speechReady) speech.stop()
        speech.shutdown()
        speechReady = false
    }
}
