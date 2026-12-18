
package com.fflivemic.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.net.Uri
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.ProgressBar
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel

class MainActivity : Activity() {

    companion object {
        private const val TAG = "FFLiveMicAuth"
        private const val CAPTURE_REQUEST = 4401
        private const val YOUTUBE_AUTH_REQUEST = 4403
        private const val TWITCH_CLIENT_ID = "bw4f21z2hiaxjk1das5ayu27bl0zxa"
        private const val TWITCH_REDIRECT_URI = "https://ff-live-mic-twitch-auth.netlify.app/"
        // Twitch RTMPS ingest; the stream key is appended by the app from the key field.
        private const val TWITCH_INGEST_URL = "rtmps://live.twitch.tv:443/app"
        private const val PERMISSION_REQUEST = 4402
        private const val FACECAM_PERMISSION_REQUEST = 4404
        private const val THUMBNAIL_PICK_REQUEST = 4405

        private const val YOUTUBE_SCOPE =
            "https://www.googleapis.com/auth/youtube"
    }

    private lateinit var status: TextView
    private lateinit var firebaseAuth: FirebaseAuth
    private lateinit var credentialManager: CredentialManager
    private lateinit var firebaseAuthStatus: TextView
    private lateinit var firebaseSignInButton: Button
    private lateinit var firebaseSignOutButton: Button
    private val firebaseAuthScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var serverInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var liveTitleInput: EditText
    private lateinit var liveDescriptionInput: EditText
    private lateinit var privacySpinner: Spinner

    private lateinit var qualitySpinner: Spinner
    private lateinit var modeSpinner: Spinner
    private lateinit var shortsStyleSpinner: Spinner
    private lateinit var fpsSpinner: Spinner
    private lateinit var bitrateInput: EditText

    private lateinit var chatLog: TextView
    private lateinit var chatScroll: ScrollView
    private lateinit var liveStatsText: TextView
    private lateinit var subscriberGoalInput: EditText
    private lateinit var subscriberGoalBar: ProgressBar
    private lateinit var subscriberGoalText: TextView
    private lateinit var latestSupporterText: TextView
    private lateinit var topDonorText: TextView
    private var subscriberGoal = 1000L
    private var latestSubscriberCount: Long? = null
    private val donorTotals = linkedMapOf<String, Pair<String, Long>>()
    private lateinit var chatButton: Button
    private lateinit var streamChatButton: Button
    private lateinit var goLiveButton: Button
    private lateinit var stopLiveButton: Button
    private lateinit var facecamOnButton: Button
    private lateinit var facecamOffButton: Button
    private lateinit var floatingChatButton: Button
    private lateinit var chatTtsButton: Button
    private lateinit var chatFilterButton: Button
    private lateinit var milestoneButton: Button
    private lateinit var audioStatusText: TextView
    private var audioReceiverRegistered = false

    private val audioStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == CaptureService.ACTION_STREAM_STOPPED) {
                onStreamEnded()
                return
            }
            if (intent?.action != CaptureService.ACTION_AUDIO_STATUS) return
            val mic = intent.getStringExtra(CaptureService.EXTRA_MIC_STATUS) ?: "जाँच जारी"
            val game = intent.getStringExtra(CaptureService.EXTRA_GAME_STATUS) ?: "जाँच जारी"
            val stream = intent.getStringExtra(CaptureService.EXTRA_STREAM_STATUS) ?: "अभी शुरू नहीं"
            val bitrate = intent.getLongExtra(CaptureService.EXTRA_BITRATE, 0L)
            audioStatusText.text = "🎙 MIC: $mic\n🎮 GAME AUDIO: $game\n📡 STREAM: $stream" +
                if (bitrate > 0L) "  •  ${bitrate / 1000} kbps" else ""
        }
    }

    private var pendingConfig: YouTubeRtmpConfig? = null
    private var youtubeAccessToken: String? = null
    private var twitchAccessToken: String? = null
    private var twitchPendingState: String? = null
    private var twitchCodeVerifier: String? = null
    private var youtubeApiBroadcastId: String? = null
    private var youtubeApiStreamId: String? = null
    private val youtubeLiveApiClient = YouTubeLiveApiClient()

    private val chatClient = YouTubeLiveChatClient()
    private lateinit var chatAssistant: LiveChatAssistant
    private var chatTtsEnabled = false
    private var chatFilterEnabled = true
    private var latestViewerCount: Long? = null
    private var latestLikeCount: Long? = null
    private lateinit var milestoneAlerts: StreamMilestoneAlerts
    private var milestoneAlertsEnabled = false

    private var chatEnabled = false
    private var streamChatEnabled = false
    private var liveActive = false
    private var liveStartRequestedAt = 0L
    private var awaitingOverlayPermission = false
    private var facecamEnabled = false
    private var authorizationInProgress = false
    private var youtubeBroadcastCreationInProgress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        firebaseAuth = FirebaseAuth.getInstance()
        credentialManager = CredentialManager.create(this)
        chatAssistant = LiveChatAssistant(this)
        milestoneAlerts = StreamMilestoneAlerts(this) { alert -> appendChat(alert) }
        window.statusBarColor = 0xFF06111F.toInt()
        window.navigationBarColor = 0xFF06111F.toInt()
        window.decorView.systemUiVisibility = 0

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(10))
            setBackgroundColor(0xFF06111F.toInt())
        }
        val scroller = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(page)
        }

        var activeSection = "home"
        fun panel(caption: String): LinearLayout {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = GradientDrawable().apply {
                    setColor(0xFF102237.toInt())
                    setCornerRadius(dp(17).toFloat())
                    setStroke(dp(1), 0xFF23617C.toInt())
                }
            }
            val heading = TextView(this).apply {
                text = caption
                textSize = 13f
                setTextColor(0xFF72E9FF.toInt())
                setPadding(0, 0, 0, dp(7))
                letterSpacing = 0.02f
            }
            box.addView(heading)
            box.tag = activeSection
            val lp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) }
            page.addView(box, lp)
            return box
        }
        fun line(parent: LinearLayout): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        fun action(parent: LinearLayout, caption: String, click: () -> Unit): Button {
            val b = Button(this).apply {
                text = caption
                textSize = 12f
                isAllCaps = false
                setTextColor(0xFF071522.toInt())
                background = GradientDrawable().apply {
                    setColor(0xFFD9F5FF.toInt())
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), 0xFF48C9F2.toInt())
                }
                setPadding(dp(5), 0, dp(5), 0)
                setOnClickListener { click() }
            }
            val lp = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                marginStart = dp(3); marginEnd = dp(3); topMargin = dp(3); bottomMargin = dp(3)
            }
            parent.addView(b, lp)
            return b
        }
        fun caption(value: String) = TextView(this).apply {
            text = value; textSize = 11f; setTextColor(0xFFB7D0DF.toInt())
            setPadding(dp(2), dp(3), 0, dp(2))
        }
        fun styledField(field: EditText) {
            field.textSize = 14f
            field.setPadding(dp(10), dp(7), dp(10), dp(7))
            field.background = GradientDrawable().apply {
                setColor(0xFF081827.toInt()); cornerRadius = dp(11).toFloat()
                setStroke(dp(1), 0xFF37647C.toInt())
            }
        }

        // Header / status
        val header = panel("🔥  FF LIVE MIC     •     YOUTUBE GAMING")
        val brandRow = line(header)
        brandRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ff_live_mic_logo)
            contentDescription = "FF LIVE MIC"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(58), dp(58)))
        val brandText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(9), 0, 0, 0) }
        brandText.addView(TextView(this).apply {
            text = "FF LIVE MIC"; textSize = 22f; setTextColor(Color.WHITE); setTypeface(null, 1)
        })
        brandText.addView(TextView(this).apply {
            text = "YouTube Live  •  H.264 + Mixed AAC"; textSize = 11f; setTextColor(0xFF8DDCF4.toInt())
        })
        brandRow.addView(brandText, LinearLayout.LayoutParams(0, -2, 1f))
        status = TextView(this).apply {
            text = "तैयार — YouTube अकाउंट कनेक्ट करें"; textSize = 11f
            setTextColor(0xFFFFD18A.toInt()); setPadding(dp(3), dp(5), 0, 0)
        }

        // Setup tab: account connection
        activeSection = "setup"
        val connection = panel("CONNECTION   •   YOUTUBE LIVE")
        action(line(connection), "▶  CONNECT YOUTUBE ACCOUNT") { connectYouTubeAccount() }
        action(line(connection), "🟣  CONNECT TWITCH ACCOUNT") { startTwitchLogin() }
        action(line(connection), "📺  CREATE LIVE WITH GOOGLE LOGIN") { createYouTubeLiveWithLogin() }

        // Firebase app account sign-in is separate from YouTube channel authorization.
        val firebasePanel = panel("🔐  FF LIVE MIC ACCOUNT • FIREBASE")
        firebaseAuthStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFB7D0DF.toInt())
            setPadding(dp(2), dp(4), dp(2), dp(6))
        }
        firebasePanel.addView(firebaseAuthStatus)
        firebaseSignInButton = action(line(firebasePanel), "G  SIGN IN WITH GOOGLE") {
            signInToFirebaseWithGoogle()
        }
        firebaseSignOutButton = action(line(firebasePanel), "SIGN OUT") {
            signOutFromFirebase()
        }
        updateFirebaseAuthUi()
        connection.addView(caption("SERVER URL"))
        serverInput = EditText(this).apply {
            setSingleLine(true); setText("rtmp://a.rtmp.youtube.com/live2"); hint = "YouTube Server URL"
            setTextColor(Color.WHITE); setHintTextColor(0xFF8CA5B7.toInt())
        }
        styledField(serverInput); connection.addView(serverInput, LinearLayout.LayoutParams(-1, dp(43)))
        connection.addView(caption("STREAM KEY"))
        keyInput = EditText(this).apply {
            setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "YouTube Studio से Stream Key"; setTextColor(Color.WHITE); setHintTextColor(0xFF8CA5B7.toInt())
        }
        styledField(keyInput); connection.addView(keyInput, LinearLayout.LayoutParams(-1, dp(43)))

        // YouTube broadcast metadata and thumbnail controls
        val youtubeSettings = panel("📺  YOUTUBE LIVE DETAILS & THUMBNAIL")
        youtubeSettings.addView(caption("LIVE TITLE"))
        liveTitleInput = EditText(this).apply {
            setSingleLine(true)
            setText("FF Live Mic Live")
            hint = "Live stream का Title"
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF8CA5B7.toInt())
        }
        styledField(liveTitleInput)
        youtubeSettings.addView(liveTitleInput, LinearLayout.LayoutParams(-1, dp(43)))

        youtubeSettings.addView(caption("LIVE DESCRIPTION"))
        liveDescriptionInput = EditText(this).apply {
            minLines = 2
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText("Live stream from FF Live Mic")
            hint = "Live stream का Description"
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF8CA5B7.toInt())
            gravity = Gravity.TOP or Gravity.START
        }
        styledField(liveDescriptionInput)
        youtubeSettings.addView(liveDescriptionInput, LinearLayout.LayoutParams(-1, dp(88)))

        youtubeSettings.addView(caption("VIDEO VISIBILITY"))
        privacySpinner = spinner(listOf("Unlisted", "Public", "Private"))
        youtubeSettings.addView(privacySpinner, LinearLayout.LayoutParams(-1, dp(42)))

        action(line(youtubeSettings), "💾  UPDATE LIVE DETAILS") { updateYouTubeBroadcastDetails() }
        action(line(youtubeSettings), "🖼  CHOOSE THUMBNAIL") { chooseYouTubeThumbnail() }
        youtubeSettings.addView(caption("Thumbnail के लिए Gallery से JPG/PNG चुनें। YouTube की सीमा 2 MB है।"))

        // Advanced settings
        val advanced = panel("⚙  ADVANCED STREAM CONTROLS")
        val settingsRow = line(advanced)
        val qualityCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        qualityCol.addView(caption("VIDEO QUALITY"))
        qualitySpinner = spinner(listOf("Auto (recommended)", "720p", "1080p"))
        qualityCol.addView(qualitySpinner, LinearLayout.LayoutParams(-1, dp(42)))
        settingsRow.addView(qualityCol, LinearLayout.LayoutParams(0, -2, 1f))
        val modeCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(7), 0, 0, 0) }
        modeCol.addView(caption("STREAM MODE"))
        modeSpinner = spinner(listOf("LONG LIVE 16:9", "SHORTS LIVE 9:16"))
        modeCol.addView(modeSpinner, LinearLayout.LayoutParams(-1, dp(42)))
        settingsRow.addView(modeCol, LinearLayout.LayoutParams(0, -2, 1f))
        shortsStyleSpinner = spinner(listOf("Portrait Crop", "Full Game View"))
        shortsStyleSpinner.visibility = View.GONE
        advanced.addView(shortsStyleSpinner)

        val encodingRow = line(advanced)
        val fpsCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fpsCol.addView(caption("FRAME RATE"))
        fpsSpinner = spinner(listOf("30 FPS", "60 FPS"))
        fpsCol.addView(fpsSpinner, LinearLayout.LayoutParams(-1, dp(42)))
        encodingRow.addView(fpsCol, LinearLayout.LayoutParams(0, -2, 1f))

        val bitrateCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7), 0, 0, 0)
        }
        bitrateCol.addView(caption("BITRATE (KBPS)"))
        bitrateInput = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("")
            hint = "खाली = Auto"
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF8CA5B7.toInt())
        }
        styledField(bitrateInput)
        bitrateCol.addView(bitrateInput, LinearLayout.LayoutParams(-1, dp(42)))
        encodingRow.addView(bitrateCol, LinearLayout.LayoutParams(0, -2, 1f))
        modeSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                shortsStyleSpinner.visibility = if (position == 1) View.VISIBLE else View.GONE
                shortsStyleSpinner.isEnabled = position == 1
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        advanced.addView(TextView(this).apply {
            text = "H.264 VIDEO    •    AAC AUDIO    •    RTMP OUTPUT"
            textSize = 10f; setTextColor(0xFF8DDCF4.toInt()); setPadding(0, dp(5), 0, 0)
        })

        // Home tab: audio status
        activeSection = "home"
        // Audio monitor
        val audio = panel("LIVE AUDIO INPUT STATUS  •  REAL DEVICE STATUS")
        audioStatusText = TextView(this).apply {
            text = "🎙 MIC: स्ट्रीम शुरू होने पर जाँच होगी\n🎮 GAME AUDIO: स्ट्रीम शुरू होने पर जाँच होगी\n📡 STREAM: अभी शुरू नहीं"
            textSize = 12f
            setTextColor(0xFFD3E5F0.toInt())
            setLineSpacing(dp(3).toFloat(), 1.0f)
            setPadding(dp(3), dp(3), dp(3), dp(4))
        }
        audio.addView(audioStatusText, LinearLayout.LayoutParams(-1, -2))
        audio.addView(TextView(this).apply {
            text = "नोट: Android अलग-अलग Mic/Game Audio का वॉल्यूम हर फोन पर उपलब्ध नहीं कराता। यहाँ केवल सिस्टम द्वारा रिपोर्ट की गई स्थिति दिखाई जाएगी।"
            textSize = 10f
            setTextColor(0xFF91AFC0.toInt())
        })

        // Live tab
        activeSection = "live"
        // Live controls
        val live = panel("LIVE STREAM")
        val liveRow = line(live)
        goLiveButton = action(liveRow, "🚀  GO LIVE") { validateAndRequestCapture() }
        stopLiveButton = action(liveRow, "■  STOP LIVE") {
            val stopIntent = Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP)
            startService(stopIntent)
            // Forget the finished broadcast so a new Live can be created
            // and Update/Thumbnail never target the old one.
            youtubeApiBroadcastId = null
            youtubeApiStreamId = null
            youtubeBroadcastCreationInProgress = false
            setLiveState(false)
            status.text = "स्ट्रीम बंद करने का अनुरोध भेजा गया"
        }

        // Layout tab
        activeSection = "layout"
        // Features
        val features = panel("LIVE FEATURES   •   CHAT & FACE CAMERA")
        val r1 = line(features)
        chatButton = action(r1, "APP CHAT ON") { if (chatEnabled) stopAppChat() else startAppChat() }
        streamChatButton = action(r1, "STREAM CHAT OFF") { setStreamChat(!streamChatEnabled) }
        val r2 = line(features)
        facecamOnButton = action(r2, "📷  FACE CAM ON") { requestFacecam() }
        facecamOffButton = action(r2, "FACE CAM OFF") { setFacecam(false) }
        floatingChatButton = action(line(features), "ENABLE FLOATING CHAT") { requestFloatingChatPermission() }
        val chatToolsRow = line(features)
        chatTtsButton = action(chatToolsRow, "CHAT TTS OFF") { setChatTts(!chatTtsEnabled) }
        chatFilterButton = action(chatToolsRow, "CHAT FILTER ON") { setChatFilter(!chatFilterEnabled) }
        milestoneButton = action(line(features), "MILESTONE ALERTS OFF") { setMilestoneAlerts(!milestoneAlertsEnabled) }
        action(line(features), "🎨  CUSTOMIZE LIVE LAYOUT") {
            startActivity(Intent(this, LayoutEditorActivity::class.java))
        }

        // Live tab: chat and real stats
        activeSection = "live"
        val chat = panel("CHAT PREVIEW")
        liveStatsText = TextView(this).apply {
            text = "👥 Viewers: —     👍 Likes: —"; textSize = 11f; setTextColor(0xFF8DDCF4.toInt())
        }
        chat.addView(liveStatsText)
        subscriberGoalText = TextView(this).apply {
            text = "⭐ Subscribers: —  •  Goal: 0 / 1000"
            textSize = 11f
            setTextColor(0xFFFFD27A.toInt())
            setPadding(0, dp(6), 0, dp(2))
        }
        chat.addView(subscriberGoalText)
        subscriberGoalBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
        }
        chat.addView(subscriberGoalBar, LinearLayout.LayoutParams(-1, dp(8)))
        val goalRow = line(chat)
        subscriberGoalInput = EditText(this).apply {
            hint = "Subscriber goal (e.g. 1000)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            setText(subscriberGoal.toString())
            textSize = 11f
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF9BB3C8.toInt())
        }
        goalRow.addView(subscriberGoalInput, LinearLayout.LayoutParams(0, dp(42), 1f))
        action(goalRow, "SET GOAL") {
            val value = subscriberGoalInput.text.toString().toLongOrNull()
            if (value == null || value <= 0L) {
                status.text = "Subscriber goal 1 या उससे अधिक रखें"
            } else {
                subscriberGoal = value.coerceAtMost(Int.MAX_VALUE.toLong())
                updateSubscriberGoal(latestSubscriberCount)
                status.text = "Subscriber goal अपडेट हो गया"
            }
        }
        latestSupporterText = TextView(this).apply {
            text = "🌟 Latest Member: —"
            textSize = 11f
            setTextColor(0xFFD3E5F0.toInt())
            setPadding(0, dp(5), 0, 0)
        }
        chat.addView(latestSupporterText)
        topDonorText = TextView(this).apply {
            text = "💎 Top Donor: —"
            textSize = 11f
            setTextColor(0xFFD3E5F0.toInt())
        }
        chat.addView(topDonorText)
        chatScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        chatLog = TextView(this).apply {
            text = "Live Chat बंद है। • Messages यहाँ दिखेंगे"; textSize = 11f
            setTextColor(0xFFD3E5F0.toInt()); setPadding(dp(5), dp(6), dp(5), dp(6))
        }
        chatScroll.addView(chatLog)
        chat.addView(chatScroll, LinearLayout.LayoutParams(-1, dp(55)))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF1B1744.toInt())
        }
        root.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
        // Keep the status visible on every navigation section.
        status.setPadding(dp(10), dp(7), dp(10), dp(7))
        status.setBackgroundColor(0xFF102237.toInt())
        root.addView(status, LinearLayout.LayoutParams(-1, -2))

        val bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            setBackgroundColor(0xFF211B50.toInt())
            background = GradientDrawable().apply {
                setColor(0xFF211B50.toInt())
                setStroke(dp(1), 0xFF39316F.toInt())
            }
        }
        val navItems = listOf(
            Triple("home", "⌂", "होम"),
            Triple("setup", "☷", "सेटअप"),
            Triple("layout", "▣", "लेआउट"),
            Triple("live", "◉", "लाइव")
        )
        val navButtons = mutableMapOf<String, LinearLayout>()
        fun showSection(section: String) {
            for (i in 0 until page.childCount) {
                val child = page.getChildAt(i)
                child.visibility = if (child.tag == section) View.VISIBLE else View.GONE
            }
            navButtons.forEach { (key, item) ->
                val selected = key == section
                val icon = item.getChildAt(0) as TextView
                val text = item.getChildAt(1) as TextView
                val color = if (selected) 0xFF35C9F4.toInt() else 0xFFB8B0D8.toInt()
                icon.setTextColor(color)
                text.setTextColor(color)
                item.setBackgroundColor(if (selected) 0x222FCBFF else Color.TRANSPARENT)
            }
            scroller.scrollTo(0, 0)
        }
        navItems.forEach { (key, symbol, title) ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(5), dp(3), dp(5), dp(3))
                isClickable = true
                isFocusable = true
                setOnClickListener { showSection(key) }
            }
            item.addView(TextView(this).apply {
                text = symbol
                textSize = 27f
                gravity = Gravity.CENTER
                setTextColor(0xFFB8B0D8.toInt())
            }, LinearLayout.LayoutParams(-1, dp(34)))
            item.addView(TextView(this).apply {
                text = title
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(0xFFB8B0D8.toInt())
            }, LinearLayout.LayoutParams(-1, dp(25)))
            bottomNav.addView(item, LinearLayout.LayoutParams(0, dp(62), 1f))
            navButtons[key] = item
        }
        root.addView(bottomNav, LinearLayout.LayoutParams(-1, dp(68)))
        setContentView(root)
        showSection("home")
        refreshStateButtonColors()
        handleTwitchCallback(intent)
    }

    // ---------------- TWITCH OAUTH (PUBLIC CLIENT + PKCE) ----------------

    private fun startTwitchLogin() {
        try {
            val random = SecureRandom()
            val verifierBytes = ByteArray(32).also { random.nextBytes(it) }
            val verifier = Base64.encodeToString(
                verifierBytes,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val stateBytes = ByteArray(24).also { random.nextBytes(it) }
            val state = Base64.encodeToString(
                stateBytes,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val challengeBytes = MessageDigest.getInstance("SHA-256")
                .digest(verifier.toByteArray(Charsets.US_ASCII))
            val challenge = Base64.encodeToString(
                challengeBytes,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )

            twitchPendingState = state
            twitchCodeVerifier = verifier
            twitchAccessToken = null

            val authUri = Uri.parse("https://id.twitch.tv/oauth2/authorize").buildUpon()
                .appendQueryParameter("client_id", TWITCH_CLIENT_ID)
                .appendQueryParameter("redirect_uri", TWITCH_REDIRECT_URI)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("scope", "channel:read:stream_key")
                .appendQueryParameter("state", state)
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .build()

            status.text = "Twitch Login खुल रहा है..."
            startActivity(Intent(Intent.ACTION_VIEW, authUri))
        } catch (e: Exception) {
            Log.e(TAG, "Could not start Twitch OAuth", e)
            status.text = "Twitch Login शुरू नहीं हुआ: ${e.message ?: "दोबारा प्रयास करें"}"
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            handleTwitchCallback(intent)
        }
    }

    private fun handleTwitchCallback(intent: Intent?) {
        val callback = intent?.data ?: return
        if (callback.scheme != "com.fflivemic.app" || callback.host != "twitch-callback") return

        val error = callback.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            status.text = "Twitch Login रद्द/असफल: $error"
            twitchPendingState = null
            twitchCodeVerifier = null
            return
        }

        val code = callback.getQueryParameter("code")
        val returnedState = callback.getQueryParameter("state")
        val expectedState = twitchPendingState
        val verifier = twitchCodeVerifier

        if (code.isNullOrBlank() || returnedState.isNullOrBlank() ||
            expectedState.isNullOrBlank() || verifier.isNullOrBlank() ||
            returnedState != expectedState
        ) {
            status.text = "Twitch callback सत्यापित नहीं हुआ। Login दोबारा करें।"
            twitchPendingState = null
            twitchCodeVerifier = null
            return
        }

        twitchPendingState = null
        twitchCodeVerifier = null
        status.text = "Twitch अनुमति मिली। अकाउंट कनेक्ट हो रहा है..."
        exchangeTwitchCode(code, verifier)
    }

    
private fun exchangeTwitchCode(code: String, verifier: String) {
    Thread {
        var connection: HttpURLConnection? = null

        try {
            val endpoint =
                "https://ff-live-mic-twitch-auth.netlify.app/.netlify/functions/twitch-token"

            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
            }

            val requestBody = JSONObject().apply {
                put("code", code)
                put("code_verifier", verifier)
                put("redirect_uri", TWITCH_REDIRECT_URI)
                put("client_id", TWITCH_CLIENT_ID)
            }.toString()

            connection.outputStream.use { output ->
                output.write(requestBody.toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode

            val responseText = (
                if (responseCode in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }
            )?.bufferedReader()?.use { it.readText() }.orEmpty()

            if (responseCode !in 200..299) {
                val error = JSONObject(responseText)
                throw IllegalStateException(
                    "Netlify HTTP $responseCode: " +
                    error.optString("message",
                        error.optString("error", "Token exchange failed"))
                )
            }

            val result = JSONObject(responseText)
            val accessToken = result.optString("access_token")

            if (accessToken.isBlank()) {
                throw IllegalStateException("Twitch access token नहीं मिला")
            }

            runOnUiThread {
                twitchAccessToken = accessToken
                status.text = "Twitch अकाउंट कनेक्ट हो गया। Stream Key लाई जा रही है..."
                appendChat("Twitch अकाउंट कनेक्ट हो गया।")
                fetchTwitchStreamKey(accessToken)
            }

        } catch (e: Exception) {
            Log.e(TAG, "Netlify Twitch token exchange failed", e)

            runOnUiThread {
                status.text =
                    "Twitch Login Error: ${e.message ?: "कनेक्शन असफल"}"
            }
        } finally {
            connection?.disconnect()
        }
    }.start()
}

    /** Gets the connected channel's stream key and fills Server URL + Stream Key. */
    private fun fetchTwitchStreamKey(token: String) {
        Thread {
            try {
                val userId = twitchApiGet("https://api.twitch.tv/helix/users", token)
                    .optJSONArray("data")?.optJSONObject(0)?.optString("id").orEmpty()
                if (userId.isBlank()) {
                    throw IllegalStateException("Twitch Channel ID नहीं मिली")
                }

                val key = twitchApiGet(
                    "https://api.twitch.tv/helix/streams/key?broadcaster_id=" + Uri.encode(userId),
                    token
                ).optJSONArray("data")?.optJSONObject(0)?.optString("stream_key").orEmpty()
                if (key.isBlank()) {
                    throw IllegalStateException("Twitch Stream Key नहीं मिली")
                }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    serverInput.setText(TWITCH_INGEST_URL)
                    keyInput.setText(key)
                    // Streaming to Twitch: forget any YouTube broadcast created earlier.
                    youtubeApiBroadcastId = null
                    youtubeApiStreamId = null
                    status.text = "Twitch Server और Stream Key भर दी गईं। अब GO LIVE दबाएँ।"
                }
            } catch (e: Exception) {
                // Never log the key itself.
                Log.e(TAG, "Twitch stream key fetch failed: ${e.javaClass.simpleName}")
                runOnUiThread {
                    status.text = "Twitch Stream Key नहीं मिली: ${e.message ?: "दोबारा प्रयास करें"}"
                }
            }
        }.start()
    }

    private fun twitchApiGet(url: String, token: String): JSONObject {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20000
                readTimeout = 20000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Client-Id", TWITCH_CLIENT_ID)
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            val body = (
                if (code in 200..299) connection.inputStream else connection.errorStream
            )?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val message = try {
                    JSONObject(body).optString("message", "HTTP $code")
                } catch (_: Exception) {
                    "HTTP $code"
                }
                throw IllegalStateException("Twitch HTTP $code: $message")
            }
            return JSONObject(body)
        } finally {
            connection?.disconnect()
        }
    }

    // ---------------- YOUTUBE AUTHORIZATION ----------------

    private fun connectYouTubeAccount() {

        if (authorizationInProgress) {
            status.text = "Google अनुमति पहले से खुली है"
            return
        }

        authorizationInProgress = true
        youtubeAccessToken = null

        status.text = "Google अकाउंट की अनुमति माँगी जा रही है..."

        val request = AuthorizationRequest.builder()
            .setRequestedScopes(
                listOf(Scope(YOUTUBE_SCOPE))
            )
            .build()

        Identity.getAuthorizationClient(this)
            .authorize(request)
            .addOnSuccessListener { result ->

                if (isFinishing || isDestroyed) {
                    authorizationInProgress = false
                    return@addOnSuccessListener
                }

                if (result.hasResolution()) {

                    val pendingIntent = result.pendingIntent

                    if (pendingIntent == null) {
                        authorizationInProgress = false
                        status.text =
                            "Google ने अनुमति स्क्रीन नहीं दी। दोबारा प्रयास करें।"
                        return@addOnSuccessListener
                    }

                    try {
                        status.text =
                            "Google अकाउंट चुनें और अनुमति पूरी करें..."

                        startIntentSenderForResult(
                            pendingIntent.intentSender,
                            YOUTUBE_AUTH_REQUEST,
                            null,
                            0,
                            0,
                            0
                        )

                    } catch (e: Exception) {

                        authorizationInProgress = false
                        Log.e(TAG, "Could not open Google authorization", e)

                        status.text =
                            "Google स्क्रीन नहीं खुली: ${e.message}"
                    }

                } else {
                    authorizationInProgress = false
                    acceptAuthorizationResult(result.accessToken)
                }
            }
            .addOnFailureListener { error ->

                authorizationInProgress = false
                Log.e(TAG, "Authorization request failed", error)

                status.text =
                    "Google Login Error: " +
                    (error.message ?: error.javaClass.simpleName)
            }
    }


    private fun createYouTubeLiveWithLogin() {
        val token = youtubeAccessToken
        if (token.isNullOrBlank()) {
            status.text = "पहले CONNECT YOUTUBE ACCOUNT करें"
            return
        }
        if (youtubeBroadcastCreationInProgress) {
            status.text = "YouTube Broadcast बनाया जा रहा है। कृपया प्रतीक्षा करें।"
            return
        }
        if (!youtubeApiBroadcastId.isNullOrBlank()) {
            status.text = "इस ऐप से Broadcast पहले ही बनाया गया है। नया Broadcast बनाने के लिए अभी बटन दोबारा न दबाएँ।"
            return
        }

        youtubeBroadcastCreationInProgress = true
        status.text = "YouTube API से Live Broadcast बनाया जा रहा है..."
        youtubeLiveApiClient.createBroadcastAndStream(
            accessToken = token,
            title = liveTitleInput.text.toString().trim(),
            description = liveDescriptionInput.text.toString().trim(),
            privacyStatus = selectedPrivacyStatus(),
            callback = object : YouTubeLiveApiClient.Callback {
                override fun onSuccess(live: YouTubeLiveApiClient.CreatedLive) {
                    runOnUiThread {
                        youtubeBroadcastCreationInProgress = false
                        youtubeApiBroadcastId = live.broadcastId
                        youtubeApiStreamId = live.streamId
                        serverInput.setText(live.ingestionAddress)
                        keyInput.setText(live.streamName)
                        status.text = "YouTube Live तैयार: ${live.watchUrl}\nअब GO LIVE दबाएँ।"
                        appendChat("YouTube API ने Broadcast बनाया और RTMP Stream bind की।")
                        validateAndRequestCapture()
                    }
                }
                override fun onError(message: String) {
                    runOnUiThread {
                        youtubeBroadcastCreationInProgress = false
                        status.text = "YouTube API Error: $message"
                    }
                }
            }
        )
    }

    private fun selectedPrivacyStatus(): String {
        return when (privacySpinner.selectedItemPosition) {
            1 -> "public"
            2 -> "private"
            else -> "unlisted"
        }
    }

    private fun updateYouTubeBroadcastDetails() {
        val token = youtubeAccessToken
        val broadcastId = youtubeApiBroadcastId
        if (token.isNullOrBlank()) {
            status.text = "पहले CONNECT YOUTUBE ACCOUNT करें"
            return
        }
        if (broadcastId.isNullOrBlank()) {
            status.text = "पहले CREATE LIVE WITH GOOGLE LOGIN से Broadcast बनाएँ।"
            return
        }
        val title = liveTitleInput.text.toString().trim()
        if (title.isBlank()) {
            liveTitleInput.error = "Title खाली नहीं हो सकता"
            return
        }
        status.text = "YouTube Live की जानकारी अपडेट हो रही है..."
        youtubeLiveApiClient.updateBroadcastDetails(
            accessToken = token,
            broadcastId = broadcastId,
            title = title,
            description = liveDescriptionInput.text.toString().trim(),
            privacyStatus = selectedPrivacyStatus(),
            callback = object : YouTubeLiveApiClient.OperationCallback {
                override fun onSuccess(message: String) {
                    runOnUiThread {
                        status.text = message
                        appendChat(message)
                    }
                }
                override fun onError(message: String) {
                    runOnUiThread { status.text = "YouTube Update Error: $message" }
                }
            }
        )
    }

    private fun chooseYouTubeThumbnail() {
        if (youtubeAccessToken.isNullOrBlank()) {
            status.text = "पहले CONNECT YOUTUBE ACCOUNT करें"
            return
        }
        if (youtubeApiBroadcastId.isNullOrBlank()) {
            status.text = "Thumbnail लगाने से पहले CREATE LIVE WITH GOOGLE LOGIN करें।"
            return
        }
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(picker, THUMBNAIL_PICK_REQUEST)
        } catch (e: Exception) {
            Log.e(TAG, "Thumbnail picker could not open", e)
            status.text = "Gallery नहीं खुली: ${e.message ?: "दोबारा प्रयास करें"}"
        }
    }

    private fun uploadYouTubeThumbnail(imageUri: Uri) {
        val token = youtubeAccessToken ?: run {
            status.text = "YouTube अकाउंट फिर से Connect करें।"
            return
        }
        val broadcastId = youtubeApiBroadcastId ?: run {
            status.text = "YouTube Broadcast ID नहीं मिली।"
            return
        }
        status.text = "Thumbnail YouTube पर अपलोड हो रहा है..."
        youtubeLiveApiClient.setBroadcastThumbnail(
            accessToken = token,
            broadcastId = broadcastId,
            contentResolver = contentResolver,
            imageUri = imageUri,
            callback = object : YouTubeLiveApiClient.OperationCallback {
                override fun onSuccess(message: String) {
                    runOnUiThread {
                        status.text = message
                        appendChat(message)
                    }
                }
                override fun onError(message: String) {
                    runOnUiThread { status.text = "Thumbnail Error: $message" }
                }
            }
        )
    }

    private fun signInToFirebaseWithGoogle() {
        firebaseSignInButton.isEnabled = false
        firebaseAuthStatus.text = "Google अकाउंट चुना जा रहा है..."
        firebaseAuthScope.launch {
            try {
                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(getString(R.string.default_web_client_id))
                    .setAutoSelectEnabled(false)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()
                val result = credentialManager.getCredential(this@MainActivity, request)
                val credential = result.credential
                if (credential is CustomCredential &&
                    credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                ) {
                    val googleToken = GoogleIdTokenCredential.createFrom(credential.data)
                    val firebaseCredential = GoogleAuthProvider.getCredential(googleToken.idToken, null)
                    firebaseAuth.signInWithCredential(firebaseCredential)
                        .addOnCompleteListener(this@MainActivity) { task ->
                            firebaseSignInButton.isEnabled = true
                            if (task.isSuccessful) {
                                updateFirebaseAuthUi()
                                val user = firebaseAuth.currentUser
                                status.text = "FF Live Mic अकाउंट में सफलतापूर्वक लॉगिन हो गया।"
                                appendChat("Firebase अकाउंट लॉगिन: ${user?.email ?: "Google user"}")
                            } else {
                                firebaseAuthStatus.text = "लॉगिन असफल: ${task.exception?.localizedMessage ?: "फिर प्रयास करें"}"
                            }
                        }
                } else {
                    firebaseSignInButton.isEnabled = true
                    firebaseAuthStatus.text = "Google ने मान्य ID credential नहीं दिया। फिर प्रयास करें।"
                }
            } catch (e: GetCredentialException) {
                firebaseSignInButton.isEnabled = true
                firebaseAuthStatus.text = when (e) {
                    is androidx.credentials.exceptions.GetCredentialCancellationException -> "लॉगिन रद्द किया गया।"
                    else -> "Google Sign-In समस्या: ${e.localizedMessage ?: "फिर प्रयास करें"}"
                }
                Log.w(TAG, "Firebase Google sign-in credential request failed", e)
            } catch (e: Exception) {
                firebaseSignInButton.isEnabled = true
                firebaseAuthStatus.text = "लॉगिन समस्या: ${e.localizedMessage ?: "फिर प्रयास करें"}"
                Log.e(TAG, "Firebase Google sign-in failed", e)
            }
        }
    }

    private fun signOutFromFirebase() {
        firebaseAuth.signOut()
        firebaseAuthScope.launch {
            try {
                credentialManager.clearCredentialState(
                    androidx.credentials.ClearCredentialStateRequest()
                )
            } catch (e: Exception) {
                Log.w(TAG, "Could not clear Google credential state", e)
            }
            updateFirebaseAuthUi()
            status.text = "FF Live Mic अकाउंट से साइन आउट हो गया।"
        }
    }

    private fun updateFirebaseAuthUi() {
        if (!::firebaseAuthStatus.isInitialized) return
        val user = firebaseAuth.currentUser
        if (user == null) {
            firebaseAuthStatus.text = "अभी FF Live Mic अकाउंट लॉगिन नहीं है।"
            if (::firebaseSignInButton.isInitialized) firebaseSignInButton.isEnabled = true
            if (::firebaseSignOutButton.isInitialized) firebaseSignOutButton.isEnabled = false
        } else {
            firebaseAuthStatus.text = "लॉगिन: ${user.displayName ?: "Google user"}\n${user.email ?: ""}"
            if (::firebaseSignInButton.isInitialized) firebaseSignInButton.isEnabled = false
            if (::firebaseSignOutButton.isInitialized) firebaseSignOutButton.isEnabled = true
        }
    }

    private fun acceptAuthorizationResult(token: String?) {

        if (token.isNullOrBlank()) {
            youtubeAccessToken = null
            status.text =
                "Google से Access Token नहीं मिला। अनुमति दोबारा दें।"
            return
        }

        youtubeAccessToken = token

        status.text =
            "YouTube अकाउंट कनेक्ट हो गया! अब APP CHAT चालू कर सकते हैं।"

        appendChat("YouTube अकाउंट कनेक्ट हो गया।")
    }

    override fun onStart() {
        super.onStart()
        updateFirebaseAuthUi()
    }

    @Deprecated("Permission callback")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        // GOOGLE AUTH CALLBACK

        if (requestCode == YOUTUBE_AUTH_REQUEST) {

            authorizationInProgress = false

            Log.i(
                TAG,
                "Google authorization callback. Result code: $resultCode, " +
                    "Intent available: ${data != null}"
            )

            if (data == null) {
                youtubeAccessToken = null

                status.text =
                    "Google ने परिणाम नहीं भेजा। Result code: $resultCode. " +
                    "दोबारा Connect करें।"

                Log.e(TAG, "Google authorization returned null Intent")
                return
            }

            try {

                val result = Identity
                    .getAuthorizationClient(this)
                    .getAuthorizationResultFromIntent(data)

                Log.i(
                    TAG,
                    "Google authorization returned. Granted scopes: " +
                        result.grantedScopes.joinToString()
                )

                acceptAuthorizationResult(result.accessToken)

            } catch (e: ApiException) {

                youtubeAccessToken = null
                Log.e(TAG, "Google authorization API error", e)

                status.text =
                    "Google Login Error ${e.statusCode}: " +
                    (e.message ?: "अनुमति पूरी नहीं हुई") +
                    " (Result: $resultCode)"

            } catch (e: Exception) {

                youtubeAccessToken = null
                Log.e(TAG, "Authorization result processing failed", e)

                status.text =
                    "Login परिणाम पढ़ने में समस्या: " +
                    (e.message ?: e.javaClass.simpleName)
            }

            return
        }

        // YOUTUBE THUMBNAIL PICKER CALLBACK
        if (requestCode == THUMBNAIL_PICK_REQUEST) {
            if (resultCode == RESULT_OK && data?.data != null) {
                val imageUri = data.data!!
                try {
                    contentResolver.takePersistableUriPermission(
                        imageUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                    // Some document providers grant temporary read access only.
                }
                uploadYouTubeThumbnail(imageUri)
            } else {
                status.text = "Thumbnail चुनना रद्द किया गया।"
            }
            return
        }

        // SCREEN CAPTURE CALLBACK

        if (requestCode == CAPTURE_REQUEST) {

            if (resultCode == RESULT_OK && data != null) {

                val config = pendingConfig ?: run {
                    status.text = "RTMP configuration गायब"
                    return
                }

                val selectedQuality =
                    qualitySpinner.selectedItemPosition

                val selectedMode =
                    if (modeSpinner.selectedItemPosition == 0) {
                        CaptureService.MODE_LONG
                    } else if (shortsStyleSpinner.selectedItemPosition == 0) {
                        CaptureService.MODE_CROP
                    } else {
                        CaptureService.MODE_FIT
                    }

                val service = Intent(
                    this,
                    CaptureService::class.java
                ).apply {

                    action = CaptureService.ACTION_START

                    putExtra(
                        CaptureService.EXTRA_RESULT_CODE,
                        resultCode
                    )

                    putExtra(
                        CaptureService.EXTRA_DATA,
                        data
                    )

                    putExtra(
                        CaptureService.EXTRA_SERVER,
                        config.serverUrl
                    )

                    putExtra(
                        CaptureService.EXTRA_KEY,
                        config.streamKey
                    )
                    // Pass the YouTube token whenever the account is connected, so
                    // Floating Chat can send comments even with a manually entered key.
                    // Broadcast/stream IDs exist only for API-created broadcasts; the
                    // service transitions or completes a broadcast only when they are set.
                    youtubeAccessToken?.takeIf { it.isNotBlank() }?.let { token ->
                        putExtra(CaptureService.EXTRA_YOUTUBE_ACCESS_TOKEN, token)
                        youtubeApiBroadcastId?.takeIf { it.isNotBlank() }?.let {
                            putExtra(CaptureService.EXTRA_YOUTUBE_BROADCAST_ID, it)
                        }
                        youtubeApiStreamId?.takeIf { it.isNotBlank() }?.let {
                            putExtra(CaptureService.EXTRA_YOUTUBE_STREAM_ID, it)
                        }
                    }

                    putExtra(
                        CaptureService.EXTRA_QUALITY,
                        when (selectedQuality) {
                            0 -> CaptureService.QUALITY_AUTO
                            1 -> CaptureService.QUALITY_HD
                            else -> CaptureService.QUALITY_ULTRA
                        }
                    )

                    putExtra(
                        CaptureService.EXTRA_STREAM_MODE,
                        selectedMode
                    )

                    putExtra("stream_fps_setting", if (fpsSpinner.selectedItemPosition == 1) 60 else 30)

                    val customBitrateKbps = bitrateInput.text.toString()
                        .trim()
                        .takeIf { it.isNotEmpty() }
                        ?.toIntOrNull()
                        ?.coerceIn(500, 12000)
                        ?: 0
                    putExtra("stream_bitrate_setting", customBitrateKbps)
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(service)
                } else {
                    startService(service)
                }

                liveStartRequestedAt = System.currentTimeMillis()
                setLiveState(true)
                status.text =
                    "स्ट्रीम शुरू हो रही है — YouTube Studio Preview जाँचें"

                keyInput.text.clear()
                pendingConfig = null

            } else {
                status.text =
                    "स्क्रीन अनुमति रद्द — Streaming शुरू नहीं हुई"
            }
        }
    }
    // ---------------- FACECAM CONTROLS ----------------

    private fun requestFacecam() {
        // Facecam is composited into RootEncoder's GL output; overlay permission
        // is only needed for Floating Chat, not for the stream camera.
        if (checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.CAMERA),
                FACECAM_PERMISSION_REQUEST
            )
            return
        }

        setFacecam(true)
    }

    private fun setFacecam(enabled: Boolean) {
        val facecamIntent = Intent(
            this@MainActivity,
            CaptureService::class.java
        ).setAction(
            if (enabled) CaptureService.ACTION_FACECAM_ON
            else CaptureService.ACTION_FACECAM_OFF
        )

        try {
            startService(facecamIntent)
            facecamEnabled = enabled
            refreshStateButtonColors()
            status.text = if (enabled) {
                "Face Camera चालू करने का अनुरोध भेजा गया।"
            } else {
                "Face Camera बंद करने का अनुरोध भेजा गया।"
            }
        } catch (e: Exception) {
            Log.e(TAG, "Facecam command failed", e)
            status.text = "Face Camera Error: ${e.message ?: "दोबारा प्रयास करें"}"
        }
    }

    // ---------------- FLOATING CHAT PERMISSION ----------------

private fun requestFloatingChatPermission() {

    if (android.provider.Settings.canDrawOverlays(this)) {
        status.text = "Floating Chat की अनुमति पहले से चालू है।"
        return
    }

    try {
        val permissionIntent = Intent(
            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:$packageName")
        )

        awaitingOverlayPermission = true
        startActivity(permissionIntent)

    } catch (e: Exception) {
        awaitingOverlayPermission = false
        Log.e(TAG, "Floating Chat permission error", e)
        status.text = "Floating Chat Permission स्क्रीन नहीं खुली।"
    }
}

override fun onResume() {
    super.onResume()

    if (!audioReceiverRegistered) {
        val filter = IntentFilter(CaptureService.ACTION_AUDIO_STATUS).apply {
            addAction(CaptureService.ACTION_STREAM_STOPPED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(audioStatusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(audioStatusReceiver, filter)
        }
        audioReceiverRegistered = true
    }

    // The stop broadcast can be missed while the app is in the background
    // (for example while the game is open), so re-check the real service state.
    if (liveActive && !CaptureService.streamRunning &&
        System.currentTimeMillis() - liveStartRequestedAt > 8000L
    ) {
        onStreamEnded()
    }

    // Show the permission result only when returning from the Settings screen,
    // so other status messages (errors, Live state) are not overwritten.
    if (awaitingOverlayPermission) {
        awaitingOverlayPermission = false
        if (::status.isInitialized) {
            status.text = if (android.provider.Settings.canDrawOverlays(this)) {
                "Floating Chat की अनुमति चालू है।"
            } else {
                "Floating Chat की अनुमति नहीं दी गई।"
            }
        }
    }
    if (::floatingChatButton.isInitialized) refreshStateButtonColors()
}

override fun onPause() {
    if (audioReceiverRegistered) {
        try { unregisterReceiver(audioStatusReceiver) } catch (_: Exception) { }
        audioReceiverRegistered = false
    }
    super.onPause()
}
    // ---------------- LIVE CHAT ----------------

    private fun setStreamChat(enabled: Boolean) {

        streamChatEnabled = enabled
        StreamChatBus.setOverlayEnabled(enabled)

        streamChatButton.text =
            if (enabled) {
                "STREAM CHAT ON"
            } else {
                "STREAM CHAT OFF"
            }
        refreshStateButtonColors()

        status.text =
            if (enabled) {
                "Stream Chat Overlay संदेश भेजना चालू"
            } else {
                "Stream Chat Overlay संदेश भेजना बंद"
            }
    }

    private fun startAppChat() {

        val token = youtubeAccessToken

        if (token.isNullOrBlank()) {
            status.text = "पहले Connect YouTube Account करें"
            return
        }

        chatEnabled = true
        chatButton.text = "APP CHAT OFF"
        refreshStateButtonColors()
        chatAssistant.resetSession()
        latestViewerCount = null
        latestLikeCount = null
        milestoneAlerts.reset()
        chatLog.text = "YouTube Live Chat कनेक्ट हो रही है...\n"

        liveStatsText.text = "👥 लाइव दर्शक: —     👍 लाइक: —"

        chatClient.start(
            token,
            object : YouTubeLiveChatClient.Listener {

                override fun onStatus(statusText: String) {
                    runOnUiThread {
                        status.text = statusText
                        appendChat(statusText)
                    }
                }

                override fun onMessage(
                    message: YouTubeLiveChatClient.ChatMessage
                ) {
                    // Paid chats and membership events are shown as priority alerts and
                    // bypass normal profanity/spam filtering so genuine support is not hidden.
                    val eventLabel = message.eventLabel
                    if (!eventLabel.isNullOrBlank()) {
                        runOnUiThread {
                            val alertText = "$eventLabel — ${message.author}" +
                                message.message.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                            appendChat(alertText)
                            StreamChatBus.publish("FF Live Alert", alertText)
                            if (eventLabel.contains("NEW CHANNEL MEMBER", ignoreCase = true)) {
                                latestSupporterText.text = "🌟 Latest Member: ${message.author}"
                            }
                            val amountMicros = message.superChatAmountMicros
                            val currency = message.superChatCurrency
                            if (amountMicros != null && amountMicros > 0L && !currency.isNullOrBlank()) {
                                val old = donorTotals[message.author]
                                val total = if (old?.first == currency) old.second + amountMicros else amountMicros
                                donorTotals[message.author] = currency to total
                                val top = donorTotals.maxByOrNull { it.value.second }
                                if (top != null && donorTotals.values.map { it.first }.distinct().size == 1) {
                                    val formatted = String.format(java.util.Locale.US, "%.2f", top.value.second / 1_000_000.0)
                                    topDonorText.text = "💎 Top Donor: ${top.key} • $formatted ${top.value.first}"
                                } else if (top != null) {
                                    topDonorText.text = "💎 Top Donor: ${message.author} • ${eventLabel.substringAfter('•', "Super Chat").trim()}"
                                }
                            }
                        }
                        return
                    }

                    val result = chatAssistant.process(
                        author = message.author,
                        rawMessage = message.message,
                        viewers = latestViewerCount,
                        likes = latestLikeCount
                    ) ?: return

                    if (result.suppressedReason != null) {
                        appendChat("⚠ ${message.author}: संदेश फ़िल्टर हुआ (${result.suppressedReason})")
                        return
                    }

                    result.welcomeMessage?.let { appendChat("👋 $it") }
                    appendChat("${message.author}: ${result.displayMessage}")
                    StreamChatBus.publish(message.author, result.displayMessage)
                    result.botReply?.let { appendChat("🤖 FF Bot: $it") }
                }

                override fun onStats(
                    stats: YouTubeLiveChatClient.LiveStats
                ) {
                    runOnUiThread {
                        latestViewerCount = stats.viewers
                        latestLikeCount = stats.likes
                        latestSubscriberCount = stats.subscribers
                        milestoneAlerts.onStats(stats.viewers, stats.likes, stats.subscribers)
                        val viewers = stats.viewers?.toString() ?: "—"
                        val likes = stats.likes?.toString() ?: "—"
                        val subscribers = stats.subscribers?.toString() ?: "—"
                        liveStatsText.text =
                            "👥 लाइव दर्शक: $viewers     👍 लाइक: $likes\n⭐ Subscribers: $subscribers"
                        updateSubscriberGoal(stats.subscribers)
                    }
                }

                override fun onError(error: String) {
                    runOnUiThread {
                        status.text = "Chat Error: $error"
                        appendChat("त्रुटि: $error")

                        chatEnabled = false
                        chatButton.text = "APP CHAT ON"
                        refreshStateButtonColors()
                    }
                }
            }
        )
    }

    private fun stopAppChat() {

        chatClient.stop()
        chatAssistant.resetSession()

        chatEnabled = false
        chatButton.text = "APP CHAT ON"
        refreshStateButtonColors()

        status.text = "Live Chat बंद कर दी गई"
        appendChat("Live Chat बंद है।")
    }

    private fun setChatTts(enabled: Boolean) {
        chatTtsEnabled = enabled
        chatAssistant.setTtsEnabled(enabled)
        chatTtsButton.text = if (enabled) "CHAT TTS ON" else "CHAT TTS OFF"
        refreshStateButtonColors()
        status.text = if (enabled) "Chat TTS चालू" else "Chat TTS बंद"
    }

    private fun setChatFilter(enabled: Boolean) {
        chatFilterEnabled = enabled
        chatAssistant.setFilterEnabled(enabled)
        chatFilterButton.text = if (enabled) "CHAT FILTER ON" else "CHAT FILTER OFF"
        refreshStateButtonColors()
        status.text = if (enabled) "Chat spam/profanity filter चालू" else "Chat filter बंद"
    }

    private fun setMilestoneAlerts(enabled: Boolean) {
        milestoneAlertsEnabled = enabled
        milestoneAlerts.setEnabled(enabled)
        milestoneButton.text = if (enabled) "MILESTONE ALERTS ON" else "MILESTONE ALERTS OFF"
        refreshStateButtonColors()
        status.text = if (enabled) "Subscriber/Viewer/Like alerts चालू" else "Milestone alerts बंद"
    }

    private fun updateSubscriberGoal(subscribers: Long?) {
        if (!::subscriberGoalText.isInitialized || !::subscriberGoalBar.isInitialized) return
        val current = subscribers ?: run {
            subscriberGoalText.text = "⭐ Subscribers: —  •  Goal: 0 / $subscriberGoal"
            subscriberGoalBar.progress = 0
            return
        }
        val progress = ((current.toDouble() / subscriberGoal.toDouble()) * 1000.0)
            .toInt().coerceIn(0, 1000)
        subscriberGoalBar.max = 1000
        subscriberGoalBar.progress = progress
        subscriberGoalText.text = "⭐ Subscriber Goal: $current / $subscriberGoal  •  ${(current * 100L / subscriberGoal).coerceAtMost(100L)}%"
    }

    private fun appendChat(message: String) {

        runOnUiThread {

            if (isFinishing) return@runOnUiThread

            val lines =
                (chatLog.text.toString() + "\n" + message)
                    .lines()
                    .takeLast(100)

            chatLog.text = lines.joinToString("\n")

            chatScroll.post {
                chatScroll.fullScroll(ScrollView.FOCUS_DOWN)
            }
        }
    }

    // ---------------- STATE-BASED BUTTON COLORS ----------------

    private fun setStateButtonColor(button: Button, isOn: Boolean) {
        val fill = if (isOn) 0xFF2EAD68.toInt() else 0xFFE04444.toInt()
        val stroke = if (isOn) 0xFF168348.toInt() else 0xFFB92727.toInt()
        button.setTextColor(Color.WHITE)
        button.background = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = 8f * resources.displayMetrics.density
            setStroke((1 * resources.displayMetrics.density).toInt().coerceAtLeast(1), stroke)
        }
    }

    private fun setLiveState(active: Boolean) {
        liveActive = active
        refreshStateButtonColors()
    }

    private fun refreshStateButtonColors() {
        if (::goLiveButton.isInitialized) setStateButtonColor(goLiveButton, liveActive)
        if (::stopLiveButton.isInitialized) setStateButtonColor(stopLiveButton, !liveActive)
        if (::chatButton.isInitialized) setStateButtonColor(chatButton, chatEnabled)
        if (::streamChatButton.isInitialized) setStateButtonColor(streamChatButton, streamChatEnabled)
        if (::facecamOnButton.isInitialized) setStateButtonColor(facecamOnButton, facecamEnabled)
        if (::facecamOffButton.isInitialized) setStateButtonColor(facecamOffButton, !facecamEnabled)
        if (::floatingChatButton.isInitialized) {
            val permissionOn = android.provider.Settings.canDrawOverlays(this)
            setStateButtonColor(floatingChatButton, permissionOn)
        }
        if (::chatTtsButton.isInitialized) setStateButtonColor(chatTtsButton, chatTtsEnabled)
        if (::chatFilterButton.isInitialized) setStateButtonColor(chatFilterButton, chatFilterEnabled)
        if (::milestoneButton.isInitialized) setStateButtonColor(milestoneButton, milestoneAlertsEnabled)
    }

    // ---------------- UI HELPERS ----------------

    private fun spinner(items: List<String>): Spinner {

        return Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                items
            )
        }
    }

    private fun label(value: String): TextView {

        return TextView(this).apply {
            text = value
            textSize = 13f
            setTextColor(0xFFFFCC80.toInt())
            gravity = Gravity.START
        }
    }

    private fun fieldParams() =
        LinearLayout.LayoutParams(
            
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply {
        bottomMargin = 12
    }

    // ---------------- SCREEN CAPTURE ----------------

    /** Called when the service stopped by itself (error, system "Stop sharing", notification). */
    private fun onStreamEnded() {
        if (!liveActive) return
        youtubeApiBroadcastId = null
        youtubeApiStreamId = null
        youtubeBroadcastCreationInProgress = false
        setLiveState(false)
        status.text = "स्ट्रीम बंद हो गई। दोबारा शुरू करने के लिए Stream Key डालकर GO LIVE दबाएँ।"
    }

    private fun validateAndRequestCapture() {

        if (liveActive && CaptureService.streamRunning) {
            status.text = "Live पहले से चालू है। नई स्ट्रीम से पहले STOP LIVE दबाएँ।"
            return
        }

        try {
            pendingConfig = YouTubeRtmpConfig(
                serverInput.text.toString(),
                keyInput.text.toString()
            ).also {
                it.validatedPublishUrl()
            }

        } catch (e: IllegalArgumentException) {
            status.text = e.message ?: "RTMP details जाँचें"
            return
        }

        val requiredPermissions = mutableListOf(
            Manifest.permission.RECORD_AUDIO
        )

        if (Build.VERSION.SDK_INT >= 33) {
            requiredPermissions.add(
                Manifest.permission.POST_NOTIFICATIONS
            )
        }

        val missingPermissions = requiredPermissions.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            requestPermissions(
                missingPermissions.toTypedArray(),
                PERMISSION_REQUEST
            )
        } else {
            requestScreenCapture()
        }
    }

    private fun requestScreenCapture() {
        try {
            val manager =
                getSystemService(MEDIA_PROJECTION_SERVICE)
                    as MediaProjectionManager

            status.text = "स्क्रीन रिकॉर्डिंग की अनुमति दें..."

            startActivityForResult(
                manager.createScreenCaptureIntent(),
                CAPTURE_REQUEST
            )

        } catch (e: Exception) {
            Log.e(TAG, "Screen capture permission failed", e)

            status.text =
                "Screen Capture Error: ${e.message ?: "दोबारा प्रयास करें"}"
        }
    }

    override fun onDestroy() {
        try { chatClient.stop() } catch (_: Exception) { }
        try { chatAssistant.shutdown() } catch (_: Exception) { }
        try { milestoneAlerts.shutdown() } catch (_: Exception) { }
        firebaseAuthScope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode == FACECAM_PERMISSION_REQUEST) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED

            if (granted) {
                setFacecam(true)
            } else {
                status.text = "Face Camera चलाने के लिए Camera permission दें।"
            }
            return
        }

        if (requestCode == PERMISSION_REQUEST) {

            val allGranted =
                grantResults.isNotEmpty() &&
                grantResults.all {
                    it == PackageManager.PERMISSION_GRANTED
                }

            if (allGranted) {
                requestScreenCapture()
            } else {
                status.text =
                    "Microphone और Notification की जरूरी अनुमति दें।"
            }
        }
    }
}
