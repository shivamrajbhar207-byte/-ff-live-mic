package com.fflivemic.app

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Reads messages and basic statistics from the signed-in user's active YouTube broadcast. */
class YouTubeLiveChatClient {

    data class ChatMessage(
        val author: String,
        val message: String,
        val publishedAt: String,
        /** Non-null for YouTube paid messages or membership events. */
        val eventLabel: String? = null,
        /** Super Chat amount in micros and ISO currency, when supplied by YouTube. */
        val superChatAmountMicros: Long? = null,
        val superChatCurrency: String? = null
    )

    data class LiveStats(
        val viewers: Long?,
        val likes: Long?,
        val subscribers: Long? = null
    )

    interface Listener {
        fun onStatus(status: String)
        fun onMessage(message: ChatMessage)
        fun onError(error: String)
        fun onStats(stats: LiveStats) {}
    }

    private data class ActiveBroadcast(
        val videoId: String,
        val liveChatId: String
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionCounter = AtomicLong(0L)

    @Volatile
    private var running = false

    @Volatile
    private var worker: Thread? = null

    fun start(accessToken: String, listener: Listener) {
        stop()

        if (accessToken.isBlank()) {
            mainHandler.post { listener.onError("YouTube login token नहीं मिला।") }
            return
        }

        val session = sessionCounter.incrementAndGet()
        running = true

        worker = thread(start = true, name = "YouTubeLiveChat-$session") {
            try {
                postStatus(session, listener, "YouTube Live Chat खोज रहे हैं...")

                val broadcast = getActiveBroadcast(accessToken)
                if (!isCurrent(session)) return@thread

                if (broadcast == null) {
                    postError(
                        session,
                        listener,
                        "कोई चालू YouTube Live Broadcast/Chat नहीं मिली। पहले YouTube पर लाइव शुरू करें, फिर APP CHAT चालू करें।"
                    )
                    return@thread
                }

                postStatus(session, listener, "YouTube Live Chat कनेक्ट हो गई।")

                var pageToken: String? = null
                var pollingInterval = 5000L
                var lastStatsUpdate = 0L

                while (isCurrent(session) && !Thread.currentThread().isInterrupted) {
                    val result = getMessages(
                        accessToken,
                        broadcast.liveChatId,
                        pageToken
                    )
                    if (!isCurrent(session)) break

                    val nextToken = result.optString("nextPageToken", "")
                    if (nextToken.isNotBlank()) pageToken = nextToken

                    // YouTube specifies the minimum interval; respect it to avoid quota/rate errors.
                    pollingInterval = result.optLong(
                        "pollingIntervalMillis",
                        pollingInterval
                    ).coerceIn(1000L, 60000L)

                    val items = result.optJSONArray("items")
                    if (items != null) {
                        for (i in 0 until items.length()) {
                            if (!isCurrent(session)) break

                            val item = items.optJSONObject(i) ?: continue
                            val snippet = item.optJSONObject("snippet") ?: continue
                            val authorDetails = item.optJSONObject("authorDetails") ?: continue

                            val chatMessage = ChatMessage(
                                author = authorDetails.optString("displayName", "Viewer"),
                                message = snippet.optString("displayMessage", ""),
                                publishedAt = snippet.optString("publishedAt", ""),
                                eventLabel = describeSpecialEvent(snippet),
                                superChatAmountMicros = snippet.optJSONObject("superChatDetails")
                                    ?.optString("amountMicros")?.toLongOrNull(),
                                superChatCurrency = snippet.optJSONObject("superChatDetails")
                                    ?.optString("currency")?.takeIf { it.isNotBlank() }
                            )

                            if (chatMessage.message.isNotBlank() || !chatMessage.eventLabel.isNullOrBlank()) {
                                mainHandler.post {
                                    if (isCurrent(session)) listener.onMessage(chatMessage)
                                }
                            }
                        }
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastStatsUpdate >= 30_000L && isCurrent(session)) {
                        lastStatsUpdate = now
                        try {
                            val stats = getLiveStats(accessToken, broadcast.videoId)
                            if (isCurrent(session)) {
                                mainHandler.post {
                                    if (isCurrent(session)) listener.onStats(stats)
                                }
                            }
                        } catch (e: Exception) {
                            if (isCurrent(session)) {
                                postStatus(
                                    session,
                                    listener,
                                    "चैट चालू है; लाइव आँकड़े अभी उपलब्ध नहीं हैं।"
                                )
                            }
                        }
                    }

                    if (isCurrent(session)) Thread.sleep(pollingInterval)
                }
            } catch (_: InterruptedException) {
                // Normal when the user turns chat off or starts a new session.
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                if (isCurrent(session)) {
                    postError(session, listener, friendlyApiError(e.message))
                }
            } finally {
                // An older request must never switch off a newer chat session.
                if (sessionCounter.get() == session) {
                    running = false
                    worker = null
                }
            }
        }
    }


    interface ActionCallback {
        fun onSuccess(message: String)
        fun onFailure(error: String)
    }

    /**
     * Sends a message to the currently active YouTube Live Chat.
     * Callbacks are always delivered on the main thread.
     */
    fun sendMessage(accessToken: String, message: String, callback: ActionCallback) {
        val cleanMessage = message.trim()
        if (accessToken.isBlank()) {
            mainHandler.post { callback.onFailure("पहले YouTube अकाउंट कनेक्ट करें।") }
            return
        }
        if (cleanMessage.isBlank()) {
            mainHandler.post { callback.onFailure("कमेंट खाली नहीं हो सकता।") }
            return
        }
        if (cleanMessage.length > 200) {
            mainHandler.post { callback.onFailure("कमेंट 200 अक्षरों से छोटा रखें।") }
            return
        }

        thread(start = true, name = "YouTubeLiveChatSend") {
            try {
                val broadcast = getActiveBroadcast(accessToken)
                    ?: throw IllegalStateException("कोई चालू YouTube Live Chat नहीं मिली।")
                val snippet = JSONObject().apply {
                    put("liveChatId", broadcast.liveChatId)
                    put("type", "textMessageEvent")
                    put("textMessageDetails", JSONObject().put("messageText", cleanMessage))
                }
                val body = JSONObject().put("snippet", snippet)
                apiPost(
                    "https://www.googleapis.com/youtube/v3/liveChat/messages?part=snippet",
                    accessToken,
                    body
                )
                mainHandler.post { callback.onSuccess("कमेंट YouTube Live पर भेज दिया गया।") }
            } catch (e: Exception) {
                mainHandler.post { callback.onFailure(friendlyActionError(e.message)) }
            }
        }
    }

    /**
     * Deletes a chat message. YouTube permits this only to the channel owner
     * or an authorized moderator; the API decides whether the account has access.
     */
    fun deleteMessage(accessToken: String, messageId: String, callback: ActionCallback) {
        if (accessToken.isBlank()) {
            mainHandler.post { callback.onFailure("पहले YouTube अकाउंट कनेक्ट करें।") }
            return
        }
        if (messageId.isBlank()) {
            mainHandler.post { callback.onFailure("कमेंट ID उपलब्ध नहीं है।") }
            return
        }

        thread(start = true, name = "YouTubeLiveChatDelete") {
            try {
                val encodedId = URLEncoder.encode(messageId, "UTF-8")
                apiDelete(
                    "https://www.googleapis.com/youtube/v3/liveChat/messages?id=$encodedId",
                    accessToken
                )
                mainHandler.post { callback.onSuccess("कमेंट डिलीट कर दिया गया।") }
            } catch (e: Exception) {
                mainHandler.post { callback.onFailure(friendlyActionError(e.message)) }
            }
        }
    }

    private fun apiPost(address: String, token: String, payload: JSONObject): JSONObject {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw apiException(code, body)
            return if (body.isBlank()) JSONObject() else JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun apiDelete(address: String, token: String) {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "DELETE"
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            if (code !in 200..299) {
                val body = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw apiException(code, body)
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun apiException(code: Int, body: String): YouTubeApiException {
        val error = try { JSONObject(body).optJSONObject("error") } catch (_: Exception) { null }
        val message = error?.optString("message")?.takeIf { it.isNotBlank() }
        val reason = error?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason")
        val detail = listOfNotNull(message, reason).distinct().joinToString(" — ")
        return YouTubeApiException(code, detail.ifBlank { "HTTP $code" })
    }

    private fun friendlyActionError(raw: String?): String {
        val message = raw.orEmpty()
        return when {
            message.contains("HTTP 401") || message.contains("invalidCredentials", true) ->
                "YouTube लॉगिन की अनुमति समाप्त हो गई है। अकाउंट दोबारा कनेक्ट करें।"
            message.contains("liveChatDisabled", true) || message.contains("liveChatNotFound", true) ->
                "इस लाइव की चैट उपलब्ध नहीं है।"
            message.contains("forbidden", true) || message.contains("HTTP 403") ->
                "YouTube ने इस कार्रवाई की अनुमति नहीं दी। चैनल/मॉडरेटर अधिकार और OAuth अनुमति जाँचें।"
            message.contains("quotaExceeded", true) ->
                "YouTube API की दैनिक सीमा पूरी हो गई है।"
            else -> message.ifBlank { "YouTube कमेंट कार्रवाई में समस्या आई।" }
        }
    }

    private fun isCurrent(session: Long): Boolean =
        running && sessionCounter.get() == session

    private fun getActiveBroadcast(token: String): ActiveBroadcast? {
        val url = "https://www.googleapis.com/youtube/v3/liveBroadcasts" +
            "?part=snippet&broadcastStatus=active"
        val response = apiGet(url, token)
        val items = response.optJSONArray("items") ?: return null

        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val snippet = item.optJSONObject("snippet") ?: continue
            val videoId = item.optString("id", "")
            val liveChatId = snippet.optString("liveChatId", "")

            if (videoId.isNotBlank() && liveChatId.isNotBlank()) {
                return ActiveBroadcast(videoId, liveChatId)
            }
        }
        return null
    }

    private fun getLiveStats(token: String, videoId: String): LiveStats {
        val encodedId = URLEncoder.encode(videoId, "UTF-8")
        val url = "https://www.googleapis.com/youtube/v3/videos" +
            "?part=statistics,liveStreamingDetails&id=$encodedId"
        val response = apiGet(url, token)
        val item = response.optJSONArray("items")?.optJSONObject(0)
            ?: return LiveStats(null, null, null)

        val statistics = item.optJSONObject("statistics")
        val liveDetails = item.optJSONObject("liveStreamingDetails")
        // Channel subscriber totals are channel-level data, not video statistics.
        // Keep viewer/like results even if the optional channel lookup is unavailable.
        val subscribers = try {
            val channelResponse = apiGet(
                "https://www.googleapis.com/youtube/v3/channels?part=statistics&mine=true",
                token
            )
            channelResponse.optJSONArray("items")?.optJSONObject(0)
                ?.optJSONObject("statistics")?.optString("subscriberCount")?.toLongOrNull()
        } catch (_: Exception) {
            null
        }
        return LiveStats(
            viewers = liveDetails?.optString("concurrentViewers")?.toLongOrNull(),
            likes = statistics?.optString("likeCount")?.toLongOrNull(),
            subscribers = subscribers
        )
    }


    /** Converts YouTube Live Chat paid/membership event payloads into readable alert labels. */
    private fun describeSpecialEvent(snippet: JSONObject): String? {
        return when (snippet.optString("type")) {
            "superChatEvent" -> {
                val details = snippet.optJSONObject("superChatDetails")
                val amount = details?.optString("amountDisplayString", "")?.takeIf { it.isNotBlank() }
                val text = details?.optString("userComment", "")?.takeIf { it.isNotBlank() }
                "💰 SUPER CHAT${amount?.let { " • $it" }.orEmpty()}${text?.let { " • $it" }.orEmpty()}"
            }
            "newSponsorEvent" -> {
                val details = snippet.optJSONObject("newSponsorDetails")
                val level = details?.optString("memberLevelName", "")?.takeIf { it.isNotBlank() }
                "🌟 NEW CHANNEL MEMBER${level?.let { " • $it" }.orEmpty()}"
            }
            "memberMilestoneChatEvent" -> {
                val details = snippet.optJSONObject("memberMilestoneChatDetails")
                val months = details?.optInt("memberMonth", 0)?.takeIf { it > 0 }
                val text = details?.optString("userComment", "")?.takeIf { it.isNotBlank() }
                "🎉 MEMBERSHIP MILESTONE${months?.let { " • $it महीने" }.orEmpty()}${text?.let { " • $it" }.orEmpty()}"
            }
            "membershipGiftingEvent" -> {
                val details = snippet.optJSONObject("membershipGiftingDetails")
                val count = details?.optInt("giftMembershipsCount", 0)?.takeIf { it > 0 }
                "🎁 MEMBERSHIP GIFTS${count?.let { " • $it gifted" }.orEmpty()}"
            }
            "giftMembershipReceivedEvent" -> "🎁 MEMBERSHIP GIFT RECEIVED"
            else -> null
        }
    }

    private fun getMessages(
        token: String,
        chatId: String,
        pageToken: String?
    ): JSONObject {
        val encodedChatId = URLEncoder.encode(chatId, "UTF-8")
        val url = buildString {
            append("https://www.googleapis.com/youtube/v3/liveChat/messages")
            append("?liveChatId=").append(encodedChatId)
            append("&part=snippet,authorDetails")
            if (!pageToken.isNullOrBlank()) {
                append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
            }
        }
        return apiGet(url, token)
    }

    private fun apiGet(address: String, token: String): JSONObject {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                val error = try {
                    JSONObject(body).optJSONObject("error")
                } catch (_: Exception) {
                    null
                }
                val message = error?.optString("message")?.takeIf { it.isNotBlank() }
                val reason = error?.optJSONArray("errors")
                    ?.optJSONObject(0)
                    ?.optString("reason")
                val detail = listOfNotNull(message, reason).distinct().joinToString(" — ")
                throw YouTubeApiException(code, detail.ifBlank { "HTTP $code" })
            }

            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun friendlyApiError(raw: String?): String {
        val message = raw.orEmpty()
        return when {
            message.contains("HTTP 401") || message.contains("invalidCredentials", true) ->
                "YouTube लॉगिन की अनुमति समाप्त हो गई है। दोबारा Connect YouTube Account करें।"
            message.contains("liveChatEnded", true) ->
                "YouTube Live Chat समाप्त हो गई है।"
            message.contains("liveChatNotFound", true) ->
                "इस लाइव ब्रॉडकास्ट की चैट उपलब्ध नहीं है।"
            message.contains("quotaExceeded", true) ->
                "YouTube API की दैनिक सीमा पूरी हो गई है। बाद में फिर कोशिश करें।"
            message.contains("forbidden", true) || message.contains("HTTP 403") ->
                "YouTube API की अनुमति नहीं मिली। Google OAuth में YouTube read-only अनुमति जाँचें।"
            else -> message.ifBlank { "YouTube Live Chat में समस्या आई।" }
        }
    }

    private class YouTubeApiException(
        val httpCode: Int,
        detail: String
    ) : Exception("HTTP $httpCode: $detail")

    private fun postStatus(session: Long, listener: Listener, status: String) {
        mainHandler.post {
            // Keep the final status (for example, no active broadcast) visible,
            // but discard it if the user has since started/stopped another session.
            if (sessionCounter.get() == session) listener.onStatus(status)
        }
    }

    private fun postError(session: Long, listener: Listener, error: String) {
        mainHandler.post {
            if (sessionCounter.get() == session) listener.onError(error)
        }
    }

    fun stop() {
        running = false
        sessionCounter.incrementAndGet()
        worker?.interrupt()
        worker = null
    }
}
