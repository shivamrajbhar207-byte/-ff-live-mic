
package com.fflivemic.app

import android.app.*
import android.app.Activity
import android.content.Intent
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import android.content.SharedPreferences
import android.graphics.Color
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Environment
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.net.HttpURLConnection
import java.net.URL
import java.io.InputStreamReader
import org.json.JSONObject
import kotlin.concurrent.thread
import android.app.ActivityManager
import android.util.Log
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.gl.render.filters.`object`.TextFilterRender
import com.pedro.encoder.utils.gl.AspectRatioMode
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.audio.MixAudioSource
import com.pedro.encoder.input.sources.video.ScreenSource
import com.pedro.library.rtmp.RtmpStream
import kotlin.math.min

class CaptureService : Service(), ConnectChecker, StreamChatBus.Listener {

    companion object {
        const val ACTION_START = "com.fflivemic.app.START_CAPTURE"
        const val ACTION_STOP = "com.fflivemic.app.STOP_CAPTURE"
        const val ACTION_CHAT_ON = "com.fflivemic.app.CHAT_ON"
        const val ACTION_CHAT_OFF = "com.fflivemic.app.CHAT_OFF"
        const val ACTION_FACECAM_ON = "com.fflivemic.app.FACECAM_ON"
        const val ACTION_FACECAM_OFF = "com.fflivemic.app.FACECAM_OFF"
        const val ACTION_AUDIO_STATUS = "com.fflivemic.app.AUDIO_STATUS"
        // Sent when the live pipeline has fully stopped, for any reason
        // (Stop button, system "Stop sharing", error, notification action).
        const val ACTION_STREAM_STOPPED = "com.fflivemic.app.STREAM_STOPPED"

        /** True from pipeline start until stopPipeline(); read by MainActivity. */
        @Volatile
        var streamRunning = false
            private set
        const val ACTION_SET_AUDIO_LEVEL = "com.fflivemic.app.SET_AUDIO_LEVEL"
        const val EXTRA_GAME_VOLUME = "game_volume"
        const val EXTRA_MIC_VOLUME = "mic_volume"
        const val ACTION_MIC_TOGGLE = "com.fflivemic.app.MIC_TOGGLE"
        const val ACTION_RECONNECT = "com.fflivemic.app.RECONNECT"
        const val ACTION_RECORD_TOGGLE = "com.fflivemic.app.RECORD_TOGGLE"
        const val EXTRA_MIC_STATUS = "mic_status"
        const val EXTRA_GAME_STATUS = "game_status"
        const val EXTRA_STREAM_STATUS = "stream_status"
        const val EXTRA_BITRATE = "stream_bitrate"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        const val EXTRA_SERVER = "rtmp_server"
        const val EXTRA_KEY = "rtmp_key"
        const val EXTRA_YOUTUBE_ACCESS_TOKEN = "youtube_access_token"
        const val EXTRA_YOUTUBE_BROADCAST_ID = "youtube_broadcast_id"
        const val EXTRA_YOUTUBE_STREAM_ID = "youtube_stream_id"

        const val EXTRA_QUALITY = "stream_quality"
        const val QUALITY_AUTO = "AUTO"
        const val QUALITY_HD = "HD"
        const val QUALITY_ULTRA = "ULTRA"

        const val EXTRA_STREAM_MODE = "stream_mode"
        const val EXTRA_FPS_SETTING = "stream_fps_setting"
        const val EXTRA_BITRATE_SETTING = "stream_bitrate_setting"
        const val MODE_LONG = "LONG"
        const val MODE_CROP = "CROP"
        const val MODE_FIT = "FIT"

        private const val CHANNEL = "ff_live_stream"
        private const val NOTIFICATION_ID = 304
        private const val TAG = "FFLiveMic"
        private const val AUDIO_RATE = 44100
        private const val MAX_CHAT_LINES = 4
    }

    private data class VideoProfile(
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrate: Int,
        val label: String
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val chatLines = mutableListOf<String>()

    // Keep crop/zoom controls live while the stream is already running.
    // LayoutEditorActivity writes these values to the same preference file.
    private val gameCropPreferences by lazy {
        getSharedPreferences("game_crop_settings", MODE_PRIVATE)
    }
    private val gameCropPreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            // Current GameCropConfig.save() writes zoom_v2. Keep listening to
            // legacy "zoom" as well so older settings remain compatible.
            if (key == "zoom_v2" || key == "zoom" || key == "pan_x" || key == "pan_y") {
                mainHandler.post {
                    if (!stopped) {
                        val latest = GameCropConfig.load(this)
                        gameCropRenderer?.update(latest)
                        Log.i(
                            TAG,
                            "Live game crop updated: zoom=${latest.zoom}, " +
                                "panX=${latest.panX}, panY=${latest.panY}"
                        )
                    }
                }
            }
        }

    private var projection: MediaProjection? = null
    private var rtmpStream: RtmpStream? = null
    private var chatFilter: TextFilterRender? = null
    private var gameLayoutRenderer: GameLayoutRenderer? = null
    private var gameCropRenderer: GameCropRenderer? = null
    private var floatingChat: FloatingChatOverlay? = null
    private val floatingChatSender = YouTubeLiveChatClient()
    private var facecamOverlay: FacecamOverlay? = null
    private var facecamStreamOverlay: FacecamStreamOverlay? = null
    private val galleryMediaStreamOverlays = mutableListOf<GalleryMediaStreamOverlay>()
    private var floatingControls: FloatingControlPanel? = null
    private var mixAudioSource: MixAudioSource? = null
    @Volatile private var micMuted = false
    @Volatile private var micVolumeLevel = 1.5f
    @Volatile private var gameVolumeLevel = 0.85f
    @Volatile private var facecamForegroundTypeEnabled = false
    @Volatile private var latestBitrate = 0L
    @Volatile private var gameAudioConfigured = false
    @Volatile private var streamConnected = false
    @Volatile private var youtubeAccessToken: String? = null
    @Volatile private var youtubeBroadcastId: String? = null
    private var youtubeStreamId: String? = null
    @Volatile private var youtubeTransitionStarted = false
    @Volatile private var localRecording = false
    private var localRecordingPath: String? = null

    private val audioStatusRunnable = object : Runnable {
        override fun run() {
            if (stopped || rtmpStream == null) return
            publishAudioStatus()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    @Volatile private var stopped = false
    @Volatile private var overlayEnabled = false
    // The selected output mode determines which independently saved layout is used.
    @Volatile private var currentLayoutMode: StreamLayoutMode = StreamLayoutMode.LONG

    override fun onCreate() {
        super.onCreate()
        StreamChatBus.register(this)
        gameCropPreferences.registerOnSharedPreferenceChangeListener(
            gameCropPreferenceListener
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopPipeline()
                stopSelf()
            }
            ACTION_START -> {
                if (rtmpStream == null) startPipeline(intent)
            }
            ACTION_MIC_TOGGLE -> toggleStreamMic()
            ACTION_SET_AUDIO_LEVEL -> updateAudioLevels(intent)
            ACTION_RECONNECT -> reconnectStreamManually()
            ACTION_RECORD_TOGGLE -> toggleLocalRecording()
            ACTION_CHAT_ON -> onChatEnabled(true)
            ACTION_CHAT_OFF -> onChatEnabled(false)
            ACTION_FACECAM_ON -> {
                if (rtmpStream == null) {
                    mainHandler.post {
                        android.widget.Toast.makeText(
                            applicationContext,
                            "पहले YouTube Live शुरू करें, फिर Face Camera चालू करें।",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                } else if (enableFacecamForegroundType()) {
                    showFacecam()
                }
            }
            ACTION_FACECAM_OFF -> {
                facecamStreamOverlay?.close()
                facecamStreamOverlay = null
                facecamOverlay?.hide()
                disableFacecamForegroundType()
            }
        }
        return START_NOT_STICKY
    }

    private fun enableFacecamForegroundType(): Boolean {
        if (Build.VERSION.SDK_INT < 30 || facecamForegroundTypeEnabled) return true
        return try {
            val notification = buildNotification("YouTube Live • Face Camera चालू")
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
            facecamForegroundTypeEnabled = true
            true
        } catch (e: Exception) {
            Log.e(TAG, "Could not enable camera foreground-service type", e)
            mainHandler.post {
                android.widget.Toast.makeText(
                    applicationContext,
                    "Android ने Face Camera शुरू करने की अनुमति नहीं दी: ${e.message}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
            false
        }
    }

    private fun disableFacecamForegroundType() {
        if (Build.VERSION.SDK_INT < 30 || !facecamForegroundTypeEnabled) return
        try {
            val notification = buildNotification("YouTube Live चल रहा है")
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not remove camera foreground-service type", e)
        } finally {
            facecamForegroundTypeEnabled = false
        }
    }

    private fun showFacecam() {
        mainHandler.post {
            try {
                if (checkSelfPermission(android.Manifest.permission.CAMERA) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    android.widget.Toast.makeText(
                        applicationContext,
                        "Facecam के लिए Camera permission दें",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                    return@post
                }

                val stream = rtmpStream ?: run {
                    android.widget.Toast.makeText(
                        applicationContext,
                        "पहले YouTube Live शुरू करें।",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                    return@post
                }
                val layout = StreamLayoutConfig.load(this, currentLayoutMode)
                    .firstOrNull { it.id == "facecam" }
                if (layout == null || !layout.visible) {
                    android.widget.Toast.makeText(
                        applicationContext,
                        "Layout Editor में Facecam को ON करें।",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                    return@post
                }

                facecamStreamOverlay?.close()
                facecamStreamOverlay = FacecamStreamOverlay(
                    this,
                    stream.getGlInterface(),
                    layout
                ).also { it.start() }

                android.widget.Toast.makeText(
                    applicationContext,
                    "Facecam अब YouTube स्ट्रीम में जोड़ी जा रही है।",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                Log.e(TAG, "Facecam stream start failed", e)
                android.widget.Toast.makeText(
                    applicationContext,
                    "Facecam शुरू नहीं हुई: ${e.message}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onChatEnabled(enabled: Boolean) {
        overlayEnabled = enabled
        Log.i(TAG, "onChatEnabled received: $enabled")

        mainHandler.post {
            try {
                android.widget.Toast.makeText(
                    applicationContext,
                    "CaptureService: Chat $enabled",
                    android.widget.Toast.LENGTH_SHORT
                ).show()

                if (enabled) {
                    // The in-stream chat is rendered by RootEncoder and does NOT
                    // require SYSTEM_ALERT_WINDOW. Only the optional phone-screen
                    // floating panel needs that Android permission.
                    if (android.provider.Settings.canDrawOverlays(this)) {
                        if (floatingChat == null) {
                            val overlay = FloatingChatOverlay(this)
                            overlay.onSendMessage = { message ->
                                val token = youtubeAccessToken
                                if (token.isNullOrBlank()) {
                                    android.widget.Toast.makeText(
                                        applicationContext,
                                        "पहले YouTube अकाउंट से Live शुरू करें।",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                } else {
                                    floatingChatSender.sendMessage(
                                        accessToken = token,
                                        message = message,
                                        callback = object : YouTubeLiveChatClient.ActionCallback {
                                            override fun onSuccess(messageText: String) {
                                                overlay.addMessage("You", message)
                                                android.widget.Toast.makeText(
                                                    applicationContext,
                                                    messageText,
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                            }

                                            override fun onFailure(error: String) {
                                                android.widget.Toast.makeText(
                                                    applicationContext,
                                                    "कमेंट नहीं भेजा गया: $error",
                                                    android.widget.Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    )
                                }
                            }
                            floatingChat = overlay
                        }
                        floatingChat?.show()
                    } else {
                        Log.i(TAG, "Floating panel permission is off; in-stream chat remains enabled")
                        android.widget.Toast.makeText(
                            applicationContext,
                            "स्ट्रीम में Chat चालू है। फोन पर Floating Chat के लिए Overlay permission दें।",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    floatingChat?.hide()
                }

                // Always update the actual stream overlay, even without floating permission.
                updateChatOverlay()
            } catch (e: Exception) {
                Log.e(TAG, "Floating chat service error", e)
                android.widget.Toast.makeText(
                    applicationContext,
                    "Floating Chat Error: ${e.message}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onChatMessage(line: StreamChatBus.ChatLine) {
        mainHandler.post {
            if (!overlayEnabled || stopped) return@post

            val author = line.author.replace("\n", " ").take(22)
            val message = line.message.replace("\n", " ").take(100)

            chatLines.add("$author: $message")
            floatingChat?.addMessage(author, message)
            while (chatLines.size > MAX_CHAT_LINES) {
                chatLines.removeAt(0)
            }
            updateChatOverlay()
        }
    }

    private fun updateChatOverlay() {
        val stream = rtmpStream ?: return

        try {
            val commentsLayout = StreamLayoutConfig.load(this, currentLayoutMode)
                .firstOrNull { it.id == "comments" }

            if (!overlayEnabled || stopped || commentsLayout?.visible == false) {
                chatFilter?.let { existing ->
                    try {
                        stream.getGlInterface().removeFilter(existing)
                    } catch (removeError: Exception) {
                        Log.w(TAG, "Could not remove comments filter", removeError)
                    }
                }
                chatFilter = null
                return
            }

            var filter = chatFilter
            if (filter == null) {
                filter = TextFilterRender()
                filter.setText("LIVE CHAT", 12f, Color.WHITE)
                stream.getGlInterface().addFilter(filter)
                chatFilter = filter
            }

            // LayoutEditor stores normalized preview coordinates (0..1).
            // RootEncoder object filters use percentage coordinates (0..100).
            commentsLayout?.let { layout ->
                filter.setScale(
                    (layout.width * 100f).coerceIn(8f, 100f),
                    (layout.height * 100f).coerceIn(8f, 100f)
                )
                filter.setPosition(
                    (layout.x * 100f).coerceIn(0f, 100f),
                    (layout.y * 100f).coerceIn(0f, 100f)
                )
            }

            val displayText = buildString {
                append("LIVE CHAT")
                chatLines.forEach {
                    append("\n")
                    append(it)
                }
            }

            filter.setText(displayText, 12f, Color.WHITE)

        } catch (e: Exception) {
            Log.e(TAG, "Chat overlay update failed", e)
        }
    }

    private fun chooseProfile(
        requested: String,
        portrait: Boolean,
        requestedFps: Int? = null,
        customBitrate: Int? = null
    ): VideoProfile {
        val metrics = resources.displayMetrics
        val rawW = metrics.widthPixels.coerceAtLeast(2)
        val rawH = metrics.heightPixels.coerceAtLeast(2)

        val activityManager =
            getSystemService(ACTIVITY_SERVICE) as ActivityManager

        val memoryMb = activityManager.memoryClass

        val maxLongSide = when (requested) {
            QUALITY_HD -> 1280
            QUALITY_ULTRA -> 1920
            else -> if (memoryMb >= 6) 1920 else 1280
        }

        val defaultFps = when (requested) {
            QUALITY_HD -> 30
            QUALITY_ULTRA -> 60
            else -> if (memoryMb >= 6) 60 else 30
        }
        val fps = requestedFps?.takeIf { it == 30 || it == 60 } ?: defaultFps

        val defaultBitrate = when (requested) {
            QUALITY_HD -> 3_500_000
            QUALITY_ULTRA -> 8_000_000
            else -> if (memoryMb >= 6) 5_000_000 else 2_500_000
        }
        val bitrate = customBitrate?.takeIf { it in 500_000..12_000_000 }
            ?: defaultBitrate

        // Try the requested resolution first, then step down if this phone's
        // hardware H.264 encoder cannot handle it. The previous hard 1280 cap
        // prevented ULTRA mode from ever reaching 1920 pixels.
        val candidates = listOf(maxLongSide, 1280, 960, 720).distinct()
        var selectedWidth = 0
        var selectedHeight = 0
        var selectedFps = fps
        var selectedBitrate = bitrate
        var encoderFound = false

        for (longSide in candidates) {
            val candidateWidth: Int
            val candidateHeight: Int
            if (portrait) {
                candidateWidth = (longSide * 9 / 16 / 2) * 2
                candidateHeight = longSide
            } else {
                candidateWidth = longSide
                candidateHeight = (longSide * 9 / 16 / 2) * 2
            }

            if (findH264Encoder(candidateWidth, candidateHeight, fps, bitrate) != null) {
                selectedWidth = candidateWidth
                selectedHeight = candidateHeight
                encoderFound = true
                break
            }

            // If 60 FPS is unsupported, retry this resolution at 30 FPS.
            if (fps > 30 && findH264Encoder(candidateWidth, candidateHeight, 30, bitrate) != null) {
                selectedWidth = candidateWidth
                selectedHeight = candidateHeight
                selectedFps = 30
                selectedBitrate = min(bitrate, 5_000_000)
                encoderFound = true
                break
            }
        }

        check(encoderFound) { "इस फोन में समर्थित H.264 वीडियो एन्कोडर नहीं मिला" }

        return VideoProfile(
            selectedWidth.coerceAtLeast(2),
            selectedHeight.coerceAtLeast(2),
            selectedFps,
            selectedBitrate,
            "${selectedWidth}x${selectedHeight} @ ${selectedFps} FPS"
        )
    }

    private fun findH264Encoder(
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int
    ): String? {
        return try {
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)

            codecs.codecInfos.firstOrNull { info ->
                if (!info.isEncoder) return@firstOrNull false

                info.supportedTypes.any { type ->
                    if (!type.equals(
                            MediaFormat.MIMETYPE_VIDEO_AVC,
                            ignoreCase = true
                        )
                    ) return@any false

                    try {
                        val caps = info.getCapabilitiesForType(type)
                        caps.videoCapabilities.areSizeAndRateSupported(
                            width,
                            height,
                            fps.toDouble()
                        )
                    } catch (_: Exception) {
                        false
                    }
                }
            }?.name
        } catch (e: Exception) {
            Log.w(TAG, "H264 capability check failed", e)
            null
        }
    }

    /** Sends only status that Android/the RTMP callback actually reports. */
    private fun publishAudioStatus() {
        var micStatus = "Android API उपलब्ध नहीं"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val configs = getSystemService(AudioManager::class.java).activeRecordingConfigurations
                val silenced = configs.count { it.isClientSilenced }
                micStatus = when {
                    configs.isEmpty() -> "Active recording नहीं मिली"
                    silenced > 0 -> "${configs.size} recording active; $silenced silenced"
                    else -> "${configs.size} recording active; silence रिपोर्ट नहीं"
                }
            } catch (e: Exception) {
                micStatus = "जाँच विफल: ${e.javaClass.simpleName}"
            }
        }

        val gameStatus = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> "Internal audio capture समर्थित नहीं (Android 10+)"
            projection == null -> "MediaProjection उपलब्ध नहीं"
            gameAudioConfigured -> "MixAudioSource configured; अलग level Android नहीं देता"
            else -> "MixAudioSource तैयार नहीं"
        }
        val streamStatus = if (streamConnected) "RTMP connected" else "RTMP connection pending"

        val update = Intent(ACTION_AUDIO_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_MIC_STATUS, micStatus)
            putExtra(EXTRA_GAME_STATUS, gameStatus)
            putExtra(EXTRA_STREAM_STATUS, streamStatus)
            putExtra(EXTRA_BITRATE, latestBitrate)
        }
        sendBroadcast(update)
    }

    /** Android microphone sharing status check for diagnosis only. */
    private fun logAudioRecordingState(showToast: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return

        try {
            val audioManager = getSystemService(AudioManager::class.java)
            val configs = audioManager.activeRecordingConfigurations
            val silencedCount = configs.count { it.isClientSilenced }

            Log.i(TAG, "===== AUDIO RECORDING CHECK =====")
            Log.i(TAG, "Active recording count: ${configs.size}")
            Log.i(TAG, "Silenced recording count: $silencedCount")

            configs.forEach { config ->
                Log.i(
                    TAG,
                    "AudioSource=${config.clientAudioSource}, " +
                        "Silenced=${config.isClientSilenced}, " +
                        "Session=${config.clientAudioSessionId}, " +
                        "Format=${config.format}"
                )
            }

            Log.i(TAG, "===== AUDIO CHECK END =====")

            if (showToast) {
                val message = when {
                    configs.isEmpty() ->
                        "Audio status: कोई active recording नहीं मिली"
                    silencedCount > 0 ->
                        "Audio warning: $silencedCount recording Android ने silence की"
                    else ->
                        "Audio status: active recording मिली, silence रिपोर्ट नहीं हुआ"
                }

                mainHandler.post {
                    android.widget.Toast.makeText(
                        applicationContext,
                        message,
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Audio recording check failed", e)
        }
    }

    private fun startPipeline(intent: Intent) {
        stopped = false
        streamRunning = true
        createChannel()

        val notification = buildNotification("YouTube Live तैयार हो रहा है…")

        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        try {
            val resultCode = intent.getIntExtra(
                EXTRA_RESULT_CODE,
                Activity.RESULT_CANCELED
            )

            @Suppress("DEPRECATION")
            val resultData =
                intent.getParcelableExtra<Intent>(EXTRA_DATA)
                    ?: error("MediaProjection permission data missing")

            youtubeAccessToken = intent.getStringExtra(EXTRA_YOUTUBE_ACCESS_TOKEN)?.takeIf { it.isNotBlank() }
            youtubeBroadcastId = intent.getStringExtra(EXTRA_YOUTUBE_BROADCAST_ID)?.takeIf { it.isNotBlank() }
            youtubeStreamId = intent.getStringExtra(EXTRA_YOUTUBE_STREAM_ID)?.takeIf { it.isNotBlank() }
            youtubeTransitionStarted = false

            val config = YouTubeRtmpConfig(
                intent.getStringExtra(EXTRA_SERVER).orEmpty(),
                intent.getStringExtra(EXTRA_KEY).orEmpty()
            )

            val publishUrl = config.validatedPublishUrl()

            val manager =
                getSystemService(MEDIA_PROJECTION_SERVICE)
                    as MediaProjectionManager

            val mp = manager.getMediaProjection(resultCode, resultData)
                ?: error("MediaProjection could not be created")

            projection = mp

            mp.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        mainHandler.post {
                            stopPipeline()
                            stopSelf()
                        }
                    }
                },
                mainHandler
            )

            val requested =
                intent.getStringExtra(EXTRA_QUALITY) ?: QUALITY_AUTO

            val mode =
                intent.getStringExtra(EXTRA_STREAM_MODE) ?: MODE_LONG
            currentLayoutMode = if (mode == MODE_LONG) StreamLayoutMode.LONG else StreamLayoutMode.SHORTS

            val portrait = mode != MODE_LONG
            val fpsSetting = intent.getIntExtra(EXTRA_FPS_SETTING, 0)
                .takeIf { it == 30 || it == 60 }
            val bitrateSettingKbps = intent.getIntExtra(EXTRA_BITRATE_SETTING, 0)
            val bitrateSettingBps = if (bitrateSettingKbps > 0) {
                (bitrateSettingKbps.coerceIn(500, 12_000) * 1_000)
            } else {
                null
            }
            val profile = chooseProfile(
                requested,
                portrait,
                fpsSetting,
                bitrateSettingBps
            )

            Log.i(
                TAG,
                "Mode=$mode, profile=${profile.label}, bitrate=${profile.bitrate}, " +
                    "fps=${profile.fps}"
            )

            gameAudioConfigured = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            latestBitrate = 0L
            streamConnected = false
            mixAudioSource = null
            micMuted = false
            val mixedAudio: AudioSource =
                if (gameAudioConfigured) {
                    MixAudioSource(mp).apply {
                        microphoneVolume = micVolumeLevel
                        internalVolume = gameVolumeLevel
                        mixAudioSource = this
                    }
                } else {
                    MicrophoneSource()
                }

            val stream = RtmpStream(
                applicationContext,
                this,
                ScreenSource(applicationContext, mp),
                mixedAudio
            )

            rtmpStream = stream
            stream.getStreamClient().setReTries(5)

            // Stream orientation and source fitting.
            stream.getGlInterface().setStreamIsPortrait(portrait)

            // Keep the complete MediaProjection source visible. The previous
            // fallback selected Fill for LONG/SHORTS modes (these are not
            // MODE_CROP/MODE_FIT), which cropped the source before our own
            // game crop/layout filters and could make the game appear tiny or cut.
            // User-controlled zoom is handled only by GameCropRenderer.
            stream.getGlInterface().setAspectRatioMode(AspectRatioMode.Adjust)

            check(
                stream.prepareVideo(
                    profile.width,
                    profile.height,
                    profile.bitrate,
                    profile.fps,
                    2,
                    0
                )
            ) {
                "H.264 video encoder preparation failed"
            }

            check(
                stream.prepareAudio(
                    AUDIO_RATE,
                    true,
                    128_000,
                    true,
                    true
                )
            ) {
                "AAC audio encoder preparation failed"
            }

            // Apply the game rectangle first. The crop filter is then inserted
            // at GL index 0, so the source is cropped before it is placed inside
            // the output rectangle. Both filters run before chat/facecam overlays.
            val gameLayout = StreamLayoutConfig.load(this, currentLayoutMode)
                .firstOrNull { it.id == "game" }
            if (gameLayout != null && gameLayout.visible) {
                gameLayoutRenderer?.close()
                gameLayoutRenderer = GameLayoutRenderer(stream.getGlInterface()).also { renderer ->
                    renderer.attach(
                        GameLayoutSettings(
                            x = gameLayout.x,
                            y = gameLayout.y,
                            width = gameLayout.width,
                            height = gameLayout.height
                        )
                    )
                }
                Log.i(
                    TAG,
                    "Game layout applied: x=${gameLayout.x}, y=${gameLayout.y}, " +
                        "w=${gameLayout.width}, h=${gameLayout.height}"
                )
            }

            // GameCropConfig is persisted independently from the layout rectangle.
            // Read the physical display's CURRENT rotated dimensions. Service
            // resources can retain the app's old portrait configuration after
            // Free Fire switches the display to landscape; using those stale
            // dimensions makes a landscape game appear as a tiny portrait strip.
            gameCropRenderer?.close()
            val captureMetrics = android.util.DisplayMetrics()
            try {
                val windowManager = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(captureMetrics)
            } catch (e: Exception) {
                Log.w(TAG, "Could not read rotated physical display size; using resource metrics", e)
                captureMetrics.setTo(resources.displayMetrics)
            }
            val sourceWidth = captureMetrics.widthPixels.coerceAtLeast(2)
            val sourceHeight = captureMetrics.heightPixels.coerceAtLeast(2)
            val cropSettings = GameCropConfig.load(this)
            gameCropRenderer = GameCropRenderer(
                gl = stream.getGlInterface(),
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                outputWidth = profile.width,
                outputHeight = profile.height
            ).also { renderer ->
                renderer.attach(cropSettings)
            }
            Log.i(
                TAG,
                "Game crop applied: source=${sourceWidth}x${sourceHeight}, " +
                    "output=${profile.width}x${profile.height}, zoom=${cropSettings.zoom}, " +
                    "panX=${cropSettings.panX}, panY=${cropSettings.panY}"
            )

            // Add a selected gallery photo/video to the encoded stream before RTMP starts.
            galleryMediaStreamOverlays.forEach { runCatching { it.close() } }
            galleryMediaStreamOverlays.clear()
            try {
                val mediaPrefs = getSharedPreferences("gallery_media_overlay", MODE_PRIVATE)
                val uriStrings = mediaPrefs.getStringSet("uris", emptySet()).orEmpty().toList().sorted()
                val layouts = StreamLayoutConfig.load(this, currentLayoutMode)
                uriStrings.forEachIndexed { index, uriString ->
                    val mediaUri = android.net.Uri.parse(uriString)
                    val mediaLayout = layouts.firstOrNull { it.id == "gallery_media_$index" }
                    if (mediaLayout?.visible == true) {
                        val isVideo = contentResolver.getType(mediaUri)?.startsWith("video/") == true
                        GalleryMediaStreamOverlay(
                            this, stream.getGlInterface(), mediaLayout, mediaUri,
                            isVideo, mediaPrefs.getBoolean("audio", false)
                        ).also { overlay -> overlay.start(); galleryMediaStreamOverlays.add(overlay) }
                    }
                }
                Log.i(TAG, "Gallery media overlays attached: ${galleryMediaStreamOverlays.size}")
            } catch (mediaError: Exception) {
                Log.e(TAG, "Gallery media overlays could not start", mediaError)
                showRecordingToast("Gallery फोटो/वीडियो लाइव में नहीं जुड़ सके: ${mediaError.message}")
            }

            updateChatOverlay()
            stream.startStream(publishUrl)
            showFloatingControls()
            mainHandler.removeCallbacks(audioStatusRunnable)
            mainHandler.post(audioStatusRunnable)

            // Diagnostic snapshots while the game microphone is in use.
            for (delaySeconds in listOf(3L, 6L, 9L, 12L, 15L)) {
                mainHandler.postDelayed({
                    if (!stopped) {
                        logAudioRecordingState(showToast = delaySeconds == 6L)
                    }
                }, delaySeconds * 1000L)
            }

            updateNotification(
                "YouTube Live शुरू • $mode • ${profile.label}"
            )

        } catch (e: Exception) {
            Log.e(TAG, "Live pipeline start failed", e)
            updateNotification(
                "स्ट्रीम शुरू नहीं हुई: ${e.message ?: "त्रुटि"}"
            )
            stopPipeline()
            stopSelf()
        }
    }

    private fun showFloatingControls() {
        if (!android.provider.Settings.canDrawOverlays(this)) return
        try {
            if (floatingControls == null) floatingControls = FloatingControlPanel(this)
            floatingControls?.show()
        } catch (e: Exception) { Log.e(TAG, "Floating controls failed", e) }
    }

    private fun updateAudioLevels(intent: Intent?) {
        if (intent == null) return

        intent.getIntExtra(EXTRA_MIC_VOLUME, -1)
            .takeIf { it >= 0 }
            ?.let { micVolumeLevel = it.coerceIn(0, 200) / 100f }

        intent.getIntExtra(EXTRA_GAME_VOLUME, -1)
            .takeIf { it >= 0 }
            ?.let { gameVolumeLevel = it.coerceIn(0, 200) / 100f }

        try {
            mixAudioSource?.let { mixer ->
                // Keep the microphone muted if it was muted before moving the slider.
                mixer.microphoneVolume = if (micMuted) 0f else micVolumeLevel
                mixer.internalVolume = gameVolumeLevel
            }
            Log.i(TAG, "Audio levels updated: mic=${micVolumeLevel}, game=${gameVolumeLevel}")
        } catch (e: Exception) {
            Log.e(TAG, "Audio level update failed", e)
        }
    }

    private fun toggleStreamMic() {
        val stream = rtmpStream ?: return
        micMuted = !micMuted
        try {
            val mixer = mixAudioSource
            if (mixer != null) {
                // Mute only microphone; keep internal/game audio running.
                mixer.microphoneVolume = if (micMuted) 0f else 1.5f
            } else {
                // On older Android the stream has a single microphone source.
                val mic = stream.audioSource as? MicrophoneSource
                if (micMuted) mic?.mute() else mic?.unMute()
            }
            floatingControls?.setMicMuted(micMuted)
            updateNotification(if (micMuted) "माइक म्यूट • लाइव जारी" else "माइक चालू • लाइव जारी")
        } catch (e: Exception) {
            micMuted = !micMuted
            Log.e(TAG, "Mic toggle failed", e)
        }
    }

    private fun reconnectStreamManually() {
        val stream = rtmpStream
        if (stream == null || stopped) { updateNotification("पहले LIVE शुरू करें"); return }
        try {
            val accepted = stream.getStreamClient().reTry(1500L, "Manual reconnect requested")
            updateNotification(if (accepted) "दोबारा कनेक्ट करने का प्रयास…" else "Reconnect उपलब्ध नहीं — नेटवर्क जाँचें")
        } catch (e: Exception) {
            Log.e(TAG, "Manual reconnect failed", e)
            updateNotification("Reconnect विफल — LIVE फिर शुरू करें")
        }
    }

    private fun updateNotification(message: String) {
        val notification = buildNotification(message.take(120))
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent =
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP)

        val stopPendingIntent = PendingIntent.getService(
            this,
            305,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL)
            .setContentTitle("FF LIVE MIC")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_media_pause,
                "STOP LIVE",
                stopPendingIntent
            )
            .build()
    }

    private fun toggleLocalRecording() {
        val stream = rtmpStream
        if (stream == null || stopped) {
            showRecordingToast("पहले LIVE शुरू करें, फिर REC चालू करें।")
            return
        }

        if (localRecording || stream.isRecording) {
            try {
                stream.stopRecord()
                localRecording = false
                val sourcePath = localRecordingPath
                localRecordingPath = null
                val galleryUri = sourcePath?.let { publishRecordingToGallery(File(it)) }
                updateNotification(if (galleryUri != null) "LIVE जारी • वीडियो Gallery में सेव" else "LIVE जारी • रिकॉर्डिंग सेव नहीं हुई")
                if (galleryUri != null) {
                    showRecordingToast("रिकॉर्डिंग फोन की Gallery में Movies/FFLiveMic में सेव हुई।")
                } else {
                    showRecordingToast("रिकॉर्डिंग बनी, लेकिन Gallery में सेव नहीं हो सकी। Movies/FFLiveMic फ़ोल्डर जाँचें।")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not stop/publish local recording", e)
                showRecordingToast("रिकॉर्डिंग सेव करने में समस्या: ${e.message}")
            }
            return
        }

        try {
            val moviesDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                ?: error("फोन में रिकॉर्डिंग फ़ोल्डर उपलब्ध नहीं है")
            val appDir = File(moviesDir, "FFLiveMic").apply { if (!exists() && !mkdirs()) error("रिकॉर्डिंग फ़ोल्डर नहीं बन सका") }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val file = File(appDir, "FFLiveMic_$stamp.mp4")
            stream.startRecord(file.absolutePath) { status ->
                Log.i(TAG, "Local recording status: $status")
            }
            localRecordingPath = file.absolutePath
            localRecording = true
            updateNotification("LIVE जारी • लोकल रिकॉर्डिंग चालू")
            showRecordingToast("लोकल रिकॉर्डिंग चालू है। LIVE बंद करने से पहले REC OFF करें।")
            Log.i(TAG, "Local recording started: ${file.absolutePath}")
        } catch (e: Exception) {
            localRecording = false
            localRecordingPath = null
            Log.e(TAG, "Could not start local recording", e)
            showRecordingToast("रिकॉर्डिंग शुरू नहीं हुई: ${e.message}")
        }
    }


    /** Copy the finalized app-private recording into the public Movies collection. */
    @Suppress("DEPRECATION")
    private fun publishRecordingToGallery(source: File): Uri? {
        if (!source.exists() || source.length() <= 0L) {
            Log.e(TAG, "Recording file missing or empty: ${source.absolutePath}")
            return null
        }

        val resolver = contentResolver
        val displayName = source.name
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FFLiveMic")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            } else {
                val publicDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "FFLiveMic")
                if (!publicDir.exists() && !publicDir.mkdirs()) error("Movies folder could not be created")
                put(MediaStore.Video.Media.DATA, File(publicDir, displayName).absolutePath)
            }
        }

        val destination = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Gallery MediaStore entry could not be created")
        try {
            resolver.openOutputStream(destination, "w")?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: error("Gallery output stream unavailable")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(destination, ready, null, null)
            }
            source.delete()
            Log.i(TAG, "Recording published to Gallery: $destination (${source.length()} bytes source before delete)")
            return destination
        } catch (e: Exception) {
            resolver.delete(destination, null, null)
            Log.e(TAG, "Could not publish recording to Gallery", e)
            throw e
        }
    }

    private fun showRecordingToast(message: String) {
        mainHandler.post {
            android.widget.Toast.makeText(applicationContext, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun stopPipeline() {
        if (stopped) return
        stopped = true
        streamRunning = false
        mainHandler.removeCallbacks(audioStatusRunnable)
        streamConnected = false
        latestBitrate = 0L
        gameAudioConfigured = false
        publishAudioStatus()

        try {
            if (rtmpStream?.isRecording == true || localRecording) {
                rtmpStream?.stopRecord()
                val sourcePath = localRecordingPath
                if (sourcePath != null) publishRecordingToGallery(File(sourcePath))
            }
            localRecording = false
            localRecordingPath = null
        } catch (e: Exception) {
            Log.w(TAG, "Local recording finalize/publish", e)
            showRecordingToast("लाइव बंद हुई, लेकिन रिकॉर्डिंग Gallery में सेव नहीं हो सकी: ${e.message}")
        }

        galleryMediaStreamOverlays.forEach { overlay ->
            try { overlay.close() } catch (e: Exception) { Log.w(TAG, "Gallery media overlay cleanup", e) }
        }
        galleryMediaStreamOverlays.clear()

        try {
            gameCropRenderer?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Game crop filter cleanup", e)
        }
        gameCropRenderer = null

        try {
            gameLayoutRenderer?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Game layout filter cleanup", e)
        }
        gameLayoutRenderer = null

        try {
            rtmpStream?.stopStream()
        } catch (e: Exception) {
            Log.w(TAG, "RTMP stop", e)
        }

        // Keep the credentials locally long enough for the asynchronous YouTube
        // transition request; clear the service fields below as usual.
        val tokenToComplete = youtubeAccessToken
        val broadcastToComplete = youtubeBroadcastId
        if (youtubeTransitionStarted && !tokenToComplete.isNullOrBlank() && !broadcastToComplete.isNullOrBlank()) {
            YouTubeLiveApiClient().completeBroadcast(
                accessToken = tokenToComplete,
                broadcastId = broadcastToComplete,
                callback = object : YouTubeLiveApiClient.OperationCallback {
                    override fun onSuccess(message: String) {
                        Log.i(TAG, message)
                    }

                    override fun onError(message: String) {
                        Log.w(TAG, "YouTube broadcast completion: $message")
                    }
                }
            )
        }

        try {
            rtmpStream?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Encoder release", e)
        }

        rtmpStream = null
        youtubeAccessToken = null
        youtubeBroadcastId = null
        youtubeTransitionStarted = false
        chatFilter = null
        chatLines.clear()
        floatingChat?.close()
        floatingChat = null
        floatingControls?.close()
        floatingControls = null
        mixAudioSource = null
        micMuted = false
        facecamStreamOverlay?.close()
        facecamStreamOverlay = null
        facecamOverlay?.close()
        facecamOverlay = null
        facecamForegroundTypeEnabled = false

        try {
            projection?.stop()
        } catch (_: Exception) {
        }

        projection = null

        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }

        // Tell MainActivity so its Live/Stop buttons never stay out of sync.
        try {
            sendBroadcast(Intent(ACTION_STREAM_STOPPED).setPackage(packageName))
        } catch (e: Exception) {
            Log.w(TAG, "Stop broadcast failed", e)
        }
    }

    override fun onConnectionStarted(url: String) {
        updateNotification("YouTube RTMP कनेक्शन शुरू…")
    }

    override fun onConnectionSuccess() {
        streamConnected = true
        publishAudioStatus()
        updateNotification("YouTube RTMP कनेक्टेड")
        transitionYouTubeBroadcastWhenReady()
    }

    /**
     * For API-created broadcasts only: ask YouTube to transition the broadcast to live
     * after RTMP has connected. Manual Stream Key streams do not have a broadcast ID/token
     * and continue using the existing behavior.
     */
    private fun transitionYouTubeBroadcastWhenReady() {
        val token = youtubeAccessToken ?: return
        val broadcastId = youtubeBroadcastId ?: return
        val streamId = youtubeStreamId ?: run {
            updateNotification("YouTube Stream ID नहीं मिली — Google Login से Live दोबारा बनाएँ")
            return
        }
        if (youtubeTransitionStarted || stopped) return
        youtubeTransitionStarted = true

        thread(name = "YouTubeBroadcastTransition") {
            var lastError = "YouTube को अभी RTMP वीडियो नहीं मिला।"
            // YouTube requires the bound live stream to report status=active before
            // the broadcast can transition to live. RTMP socket success alone is not enough.
            for (attempt in 1..24) {
                if (stopped || !streamConnected) return@thread
                try {
                    val statusUrl = URL(
                        "https://www.googleapis.com/youtube/v3/liveStreams" +
                            "?part=status&id=${java.net.URLEncoder.encode(streamId, "UTF-8") }"
                    )
                    val statusConnection = (statusUrl.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 15000
                        readTimeout = 15000
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("Accept", "application/json")
                    }
                    val statusCode: Int
                    val statusBody: String
                    try {
                        statusCode = statusConnection.responseCode
                        val bodyStream = if (statusCode in 200..299) statusConnection.inputStream else statusConnection.errorStream
                        statusBody = bodyStream?.let { InputStreamReader(it, Charsets.UTF_8).use { reader -> reader.readText() } }.orEmpty()
                    } finally { statusConnection.disconnect() }

                    if (statusCode in 200..299) {
                        val item = JSONObject(statusBody).optJSONArray("items")?.optJSONObject(0)
                        val streamStatus = item?.optJSONObject("status")?.optString("streamStatus").orEmpty()
                        if (streamStatus == "active") {
                            val transitionUrl = URL(
                                "https://www.googleapis.com/youtube/v3/liveBroadcasts/transition" +
                                    "?broadcastStatus=live&id=${java.net.URLEncoder.encode(broadcastId, "UTF-8")}&part=status"
                            )
                            val transitionConnection = (transitionUrl.openConnection() as HttpURLConnection).apply {
                                requestMethod = "POST"
                                connectTimeout = 15000
                                readTimeout = 15000
                                doOutput = true
                                setRequestProperty("Authorization", "Bearer $token")
                                setRequestProperty("Accept", "application/json")
                                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                            }
                            val transitionCode: Int
                            val transitionBody: String
                            try {
                                transitionConnection.outputStream.use { it.write(ByteArray(0)) }
                                transitionCode = transitionConnection.responseCode
                                val bodyStream = if (transitionCode in 200..299) transitionConnection.inputStream else transitionConnection.errorStream
                                transitionBody = bodyStream?.let { InputStreamReader(it, Charsets.UTF_8).use { reader -> reader.readText() } }.orEmpty()
                            } finally { transitionConnection.disconnect() }

                            if (transitionCode in 200..299) {
                                mainHandler.post {
                                    updateNotification("YouTube Broadcast LIVE हो गई")
                                    Log.i(TAG, "YouTube broadcast transitioned to live: $broadcastId")
                                }
                                return@thread
                            }
                            val apiMessage = try { JSONObject(transitionBody).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                            lastError = "YouTube transition API ($transitionCode): ${apiMessage ?: transitionBody}"
                        } else {
                            lastError = "YouTube stream status=$streamStatus (अभी active नहीं)"
                        }
                    } else {
                        val apiMessage = try { JSONObject(statusBody).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                        lastError = "YouTube stream status API ($statusCode): ${apiMessage ?: statusBody}"
                    }
                    Log.i(TAG, "Waiting for YouTube stream active: $lastError")
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                    Log.w(TAG, "YouTube stream readiness check failed", e)
                }
                if (attempt < 24) Thread.sleep(5000L)
            }
            mainHandler.post {
                updateNotification("YouTube को वीडियो नहीं मिला; LIVE नहीं हुई। $lastError")
                Log.e(TAG, "YouTube broadcast transition timed out: $lastError")
            }
        }
    }

    override fun onConnectionFailed(reason: String) {
        streamConnected = false
        publishAudioStatus()
        if (!stopped && !reason.contains("auth", true) && !reason.contains("key", true)) {
            val accepted = try { rtmpStream?.getStreamClient()?.reTry(3000L, reason) == true }
            catch (e: Exception) { Log.w(TAG, "Automatic reconnect failed", e); false }
            updateNotification(if (accepted) "नेटवर्क वापस आने की प्रतीक्षा…" else "कनेक्शन नहीं हुआ — RECONNECT दबाएँ")
        } else {
            updateNotification("कनेक्शन अस्वीकृत — Stream Key जाँचें")
        }
    }

    override fun onNewBitrate(bitrate: Long) {
        latestBitrate = bitrate
        publishAudioStatus()
        updateNotification("लाइव • ${bitrate / 1000} kbps")
    }

    override fun onDisconnect() {
        streamConnected = false
        publishAudioStatus()
        updateNotification("YouTube RTMP डिस्कनेक्ट हुआ")
    }

    override fun onAuthError() {
        updateNotification("YouTube ने Stream Key अस्वीकार की")
    }

    override fun onAuthSuccess() {
        updateNotification("YouTube RTMP प्रमाणीकरण सफल")
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(
                    NotificationChannel(
                        CHANNEL,
                        "FF Live Mic streaming",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
        }
    }

    override fun onDestroy() {
        gameCropPreferences.unregisterOnSharedPreferenceChangeListener(
            gameCropPreferenceListener
        )
        StreamChatBus.unregister(this)
        stopPipeline()
        super.onDestroy()
    }
}
