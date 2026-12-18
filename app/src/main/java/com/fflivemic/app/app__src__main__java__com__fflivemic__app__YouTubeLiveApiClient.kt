package com.fflivemic.app

import android.content.ContentResolver
import android.net.Uri
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import kotlin.concurrent.thread

/**
 * YouTube Live broadcast/stream API helper.
 * Required OAuth scope: https://www.googleapis.com/auth/youtube
 * All callbacks are invoked on the worker thread; update the UI on the main thread.
 */
class YouTubeLiveApiClient {

    data class CreatedLive(
        val broadcastId: String,
        val streamId: String,
        val ingestionAddress: String,
        val streamName: String,
        val watchUrl: String
    )

    interface Callback {
        fun onSuccess(live: CreatedLive)
        fun onError(message: String)
    }

    interface OperationCallback {
        fun onSuccess(message: String)
        fun onError(message: String)
    }

    fun createBroadcastAndStream(
        accessToken: String,
        title: String,
        description: String = "",
        privacyStatus: String = "unlisted",
        callback: Callback
    ) {
        val validationError = validateCommon(accessToken, title, privacyStatus)
        if (validationError != null) {
            callback.onError(validationError)
            return
        }

        thread(name = "YouTubeLiveApi-create") {
            try {
                val broadcast = request(
                    method = "POST",
                    endpoint = "https://www.googleapis.com/youtube/v3/liveBroadcasts?part=snippet,status,contentDetails",
                    token = accessToken,
                    body = JSONObject().apply {
                        put("snippet", JSONObject().apply {
                            put("title", title.trim())
                            put("description", description.trim())
                            put("scheduledStartTime", java.time.Instant.now().toString())
                        })
                        put("status", JSONObject().put("privacyStatus", privacyStatus))
                        put("contentDetails", JSONObject().apply {
                            put("enableAutoStart", false)
                            put("enableAutoStop", false)
                            put("monitorStream", JSONObject().put("enableMonitorStream", false))
                        })
                    }
                )

                val broadcastId = broadcast.optString("id")
                if (broadcastId.isBlank()) error("YouTube ने Broadcast ID नहीं लौटाई।")

                val stream = request(
                    method = "POST",
                    endpoint = "https://www.googleapis.com/youtube/v3/liveStreams?part=snippet,cdn,contentDetails",
                    token = accessToken,
                    body = JSONObject().apply {
                        put("snippet", JSONObject().apply {
                            put("title", "${title.trim()} - FF Live Mic")
                            put("description", description.trim())
                        })
                        put("cdn", JSONObject().apply {
                            put("ingestionType", "rtmp")
                            put("resolution", "variable")
                            put("frameRate", "variable")
                        })
                        put("contentDetails", JSONObject())
                    }
                )

                val streamId = stream.optString("id")
                val ingestionInfo = stream.optJSONObject("cdn")?.optJSONObject("ingestionInfo")
                    ?: error("YouTube ने RTMP ingestion जानकारी नहीं लौटाई।")
                val ingestionAddress = ingestionInfo.optString("ingestionAddress")
                val streamName = ingestionInfo.optString("streamName")
                if (streamId.isBlank() || ingestionAddress.isBlank() || streamName.isBlank()) {
                    error("YouTube से RTMP Server URL या Stream Key नहीं मिली।")
                }

                request(
                    method = "POST",
                    endpoint = "https://www.googleapis.com/youtube/v3/liveBroadcasts/bind" +
                        "?id=${encode(broadcastId)}&part=id,contentDetails&streamId=${encode(streamId)}",
                    token = accessToken,
                    body = null
                )

                callback.onSuccess(CreatedLive(
                    broadcastId = broadcastId,
                    streamId = streamId,
                    ingestionAddress = ingestionAddress,
                    streamName = streamName,
                    watchUrl = "https://www.youtube.com/watch?v=$broadcastId"
                ))
            } catch (e: Exception) {
                callback.onError(e.message ?: "YouTube Live API request विफल हुई।")
            }
        }
    }

    /** Updates the title, description and visibility of an existing broadcast. */
    fun updateBroadcastDetails(
        accessToken: String,
        broadcastId: String,
        title: String,
        description: String,
        privacyStatus: String,
        callback: OperationCallback
    ) {
        val validationError = validateCommon(accessToken, title, privacyStatus)
            ?: if (broadcastId.isBlank()) "Broadcast ID नहीं मिली।" else null
        if (validationError != null) {
            callback.onError(validationError)
            return
        }

        thread(name = "YouTubeLiveApi-update") {
            try {
                val id = encode(broadcastId)
                val existing = request(
                    "GET",
                    "https://www.googleapis.com/youtube/v3/liveBroadcasts?part=snippet,status&id=$id",
                    accessToken,
                    null
                ).optJSONArray("items")?.optJSONObject(0)
                    ?: error("YouTube पर यह Live Broadcast नहीं मिला।")

                val snippet = existing.optJSONObject("snippet")
                    ?: error("YouTube Broadcast की जानकारी उपलब्ध नहीं है।")
                val scheduledStartTime = snippet.optString("scheduledStartTime")
                if (scheduledStartTime.isBlank()) error("Broadcast का scheduled start time नहीं मिला।")
                snippet.put("title", title.trim())
                snippet.put("description", description.trim())
                snippet.put("scheduledStartTime", scheduledStartTime)

                val status = (existing.optJSONObject("status") ?: JSONObject())
                    .put("privacyStatus", privacyStatus)
                val body = JSONObject().apply {
                    put("id", broadcastId)
                    put("snippet", snippet)
                    put("status", status)
                }
                request(
                    "PUT",
                    "https://www.googleapis.com/youtube/v3/liveBroadcasts?part=snippet,status",
                    accessToken,
                    body
                )
                callback.onSuccess("YouTube Live का Title, Description और Privacy अपडेट हो गया।")
            } catch (e: Exception) {
                callback.onError(e.message ?: "YouTube Live Settings अपडेट नहीं हुईं।")
            }
        }
    }

    /** Marks a live broadcast complete after the user stops streaming. */
    fun completeBroadcast(
        accessToken: String,
        broadcastId: String,
        callback: OperationCallback
    ) {
        if (accessToken.isBlank()) {
            callback.onError("YouTube OAuth token नहीं मिला।")
            return
        }
        if (broadcastId.isBlank()) {
            callback.onError("Broadcast ID नहीं मिली।")
            return
        }

        thread(name = "YouTubeLiveApi-complete") {
            try {
                val id = encode(broadcastId)
                request(
                    method = "POST",
                    endpoint = "https://www.googleapis.com/youtube/v3/liveBroadcasts/transition" +
                        "?broadcastStatus=complete&id=$id&part=id,status",
                    token = accessToken,
                    body = null
                )
                callback.onSuccess("YouTube Live Broadcast complete हो गया।")
            } catch (e: Exception) {
                callback.onError(e.message ?: "YouTube Live Broadcast complete नहीं हो सका।")
            }
        }
    }

    /** Uploads a selected gallery image as the broadcast's YouTube thumbnail. */
    fun setBroadcastThumbnail(
        accessToken: String,
        broadcastId: String,
        contentResolver: ContentResolver,
        imageUri: Uri,
        callback: OperationCallback
    ) {
        if (accessToken.isBlank()) {
            callback.onError("YouTube OAuth token नहीं मिला।")
            return
        }
        if (broadcastId.isBlank()) {
            callback.onError("Broadcast ID नहीं मिली।")
            return
        }

        thread(name = "YouTubeLiveApi-thumbnail") {
            try {
                val mimeType = contentResolver.getType(imageUri)
                    ?.takeIf { it.startsWith("image/") }
                    ?: error("कृपया Gallery से JPG या PNG इमेज चुनें।")
                val imageBytes = contentResolver.openInputStream(imageUri)?.use { input ->
                    val output = ByteArrayOutputStream()
                    input.copyTo(output)
                    output.toByteArray()
                } ?: error("चुनी गई Thumbnail इमेज पढ़ी नहीं जा सकी।")

                if (imageBytes.isEmpty()) error("Thumbnail इमेज खाली है।")
                if (imageBytes.size > MAX_THUMBNAIL_BYTES) {
                    error("Thumbnail इमेज 2 MB से छोटी होनी चाहिए।")
                }

                uploadThumbnail(
                    accessToken = accessToken,
                    broadcastId = broadcastId,
                    mimeType = mimeType,
                    imageBytes = imageBytes
                )
                callback.onSuccess("YouTube Live Thumbnail अपडेट हो गया।")
            } catch (e: Exception) {
                callback.onError(e.message ?: "Thumbnail अपलोड नहीं हो पाया।")
            }
        }
    }

    private fun uploadThumbnail(
        accessToken: String,
        broadcastId: String,
        mimeType: String,
        imageBytes: ByteArray
    ) {
        val boundary = "FFLiveMic-${UUID.randomUUID()}"
        val connection = (URL(
            "https://www.googleapis.com/upload/youtube/v3/thumbnails/set?videoId=${encode(broadcastId)}"
        ).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 30000
            readTimeout = 30000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            setRequestProperty("Accept", "application/json")
        }

        try {
            connection.outputStream.use { output ->
                output.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                output.write("Content-Type: application/json; charset=UTF-8\r\n\r\n".toByteArray(Charsets.UTF_8))
                output.write("{}\r\n".toByteArray(Charsets.UTF_8))
                output.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                output.write("Content-Type: $mimeType\r\n\r\n".toByteArray(Charsets.UTF_8))
                output.write(imageBytes)
                output.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val responseStream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = BufferedReader(InputStreamReader(responseStream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) {
                val message = try {
                    JSONObject(response).optJSONObject("error")?.optString("message")
                } catch (_: Exception) { null }
                throw IllegalStateException("YouTube Thumbnail API ($code): ${message ?: response}")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun validateCommon(accessToken: String, title: String, privacyStatus: String): String? {
        if (accessToken.isBlank()) return "YouTube OAuth token नहीं मिला।"
        if (title.isBlank()) return "Live stream का title खाली नहीं हो सकता।"
        if (privacyStatus !in ALLOWED_PRIVACY_STATUSES) {
            return "Privacy केवल Public, Private या Unlisted हो सकती है।"
        }
        return null
    }

    private fun request(
        method: String,
        endpoint: String,
        token: String,
        body: JSONObject?
    ): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20000
            readTimeout = 20000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) {
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            }
            val code = connection.responseCode
            val responseStream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = BufferedReader(InputStreamReader(responseStream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) {
                val message = try {
                    JSONObject(response).optJSONObject("error")?.optString("message")
                } catch (_: Exception) { null }
                throw IllegalStateException("YouTube API ($code): ${message ?: response}")
            }
            return if (response.isBlank()) JSONObject() else JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    companion object {
        private const val MAX_THUMBNAIL_BYTES = 2 * 1024 * 1024
        private val ALLOWED_PRIVACY_STATUSES = setOf("public", "private", "unlisted")
    }
}
