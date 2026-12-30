package com.mylive

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.DownloadManager
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.library.base.recording.RecordController
import com.pedro.library.multiple.MultiStream
import com.pedro.library.multiple.MultiType
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {
    companion object {
        private var unlocked = false
        private const val REQ_PERMS = 1
        private const val REQ_INTRO = 10
        private const val REQ_OUTRO = 11
        private const val REQ_MUSIC = 12
        private const val REQ_SLATE_IMG = 13
        private const val REQ_THUMB_SHARED = 20
        private const val REQ_THUMB_YT = 21
        private const val REQ_THUMB_FB = 22
        private const val REQ_THUMB_IG = 23
        private const val REQ_YT_AUTH = 30
        private const val YT_SCOPE = "https://www.googleapis.com/auth/youtube"
    }

    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { Prefs(this) }
    private lateinit var musicPlayer: MusicPlayer
    private var jblServer: JblWebServer? = null
    private lateinit var stream: MultiStream
    private var streamReady = false

    private val previewHolderCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            reattachPreview(holder)
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (!streamReady) return
            if (!stream.isOnPreview) {
                reattachPreview(holder, width, height)
            } else if (width > 0 && height > 0) {
                runCatching { stream.getGlInterface().setPreviewResolution(width, height) }
            }
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (streamReady && stream.isOnPreview) {
                // Keep callback registered (removeCallbacks = false) so resuming restores preview!
                runCatching { stream.stopPreview(false) }
            }
        }
    }

    // Runtime broadcast state (mutated on main thread)
    private var phase = "idle" // idle, preparing, intro, live, brb, outro, stopping
    private var active = listOf<Int>()
    private val connStates = arrayOf("off", "off", "off")
    private val apiStates = arrayOf("", "", "")
    private val viewers = intArrayOf(0, 0, 0)
    private val bitrates = LongArray(3)
    private var liveSinceMs = 0L
    private var lastRecordingPath: String? = null
    private var isRecordingLocal = false
    private var currentScene = Scene.CAMERA
    private var currentMediaSource: MediaFileVideoSource? = null
    private var currentSlateSource: SlateVideoSource? = null
    private var introRestarted = false
    private var ytTokenAction: ((String?) -> Unit)? = null
    private var cachedYtToken: String? = null
    private var cachedYtTokenMs = 0L
    private var fbTargetUrl: String? = null
    private var igTargetUrl: String? = null
    private var igStartJobActive = false
    private var statusPollTick = 0
    private var backCallback: Any? = null
    private var activeTabIndex = 0
    private var audioAlertShown = false
    private var preparedVertical = false
    private var preparedQuality = QualityPreset.BALANCED

    // Key UI references
    private lateinit var previewSurface: SurfaceView
    private lateinit var aspectFrame: AspectFrameLayout
    private lateinit var demoBox: LinearLayout
    private lateinit var exitSummaryOverlay: FrameLayout
    private lateinit var onAirHud: LinearLayout
    private lateinit var hudDot: TextView
    private lateinit var hudText: TextView
    private lateinit var hudSub: TextView
    private lateinit var sceneBanner: TextView
    private lateinit var phonePill: TextView
    private lateinit var jblPill: TextView
    private lateinit var audioPill: TextView
    private lateinit var formatPill: TextView
    private lateinit var iphoneBanner: TextView
    private lateinit var liveBtn: Button
    private lateinit var muteBtn: Button
    private lateinit var musicBtn: Button
    private lateinit var duckBtn: Button
    private lateinit var recBtn: Button
    private lateinit var sceneBtns: List<Button>
    private lateinit var topPlatformPills: List<TextView>
    private lateinit var tabBtns: List<Button>
    private lateinit var tabPages: List<View>
    private lateinit var panelScroll: ScrollView

    // Dynamic widgets refreshed by ticker
    private lateinit var vuPhone: VuMeterView
    private lateinit var vuMic: VuMeterView
    private lateinit var vuMusic: VuMeterView
    private lateinit var vuMaster: VuMeterView
    private lateinit var vuDuckLabel: TextView
    private lateinit var phoneStatusCardText: TextView
    private lateinit var musicNowPlayingText: TextView
    private lateinit var jblStatusText: TextView
    private lateinit var jblLinkText: TextView
    private lateinit var playlistContainer: LinearLayout
    private lateinit var liveTabContainer: LinearLayout
    private lateinit var accountsTabContainer: LinearLayout
    private lateinit var cameraTabContainer: LinearLayout
    private lateinit var logTextView: TextView

    private val ticker = object : Runnable {
        override fun run() {
            onTick()
            main.postDelayed(this, 250L)
        }
    }
    private var tickCount = 0

    // ─── Lifecycle ───

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        musicPlayer = MusicPlayer(this) { main.post { refreshMusicUi() } }
        registerBackHandler()

        if (hasCorePermissions()) {
            requestNotificationPermissionIfNeeded()
            startGate()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), REQ_PERMS)
        }
    }

    override fun onResume() {
        super.onResume()
        if (streamReady && ::previewSurface.isInitialized) {
            main.postDelayed({
                if (!isDestroyed && !isFinishing) {
                    reattachPreview(previewSurface.holder)
                    if (currentScene == Scene.CAMERA && phase == "idle" && !stream.videoSource.isRunning()) {
                        applyCameraSource()
                    }
                    refreshAllUi()
                }
            }, 150L)
        }
    }

    private fun reattachPreview(holder: SurfaceHolder, w: Int = 0, h: Int = 0) {
        if (!streamReady || !holder.surface.isValid) return
        val pw = (if (w > 0) w else previewSurface.width).coerceAtLeast(1)
        val ph = (if (h > 0) h else previewSurface.height).coerceAtLeast(1)
        runCatching {
            if (!stream.isOnPreview) {
                stream.startPreview(holder.surface, pw, ph)
            } else {
                stream.getGlInterface().setPreviewResolution(pw, ph)
            }
            if (currentScene == Scene.CAMERA && !stream.videoSource.isRunning()) {
                applyCameraSource()
            }
        }.onFailure { AppLog.w("Preview", "Reattach deferred: ${it.message}") }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == LiveService.ACTION_END_FROM_NOTIF && phase != "idle" && phase != "stopping") {
            confirmEndLive()
        }
    }

    private fun hasCorePermissions(): Boolean =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == REQ_PERMS) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                requestNotificationPermissionIfNeeded()
                startGate()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Permissions needed")
                    .setMessage("My Live needs Camera and Microphone permission to run the video/audio encoder and connect your studio setup.")
                    .setCancelable(false)
                    .setPositiveButton("Try again") { _, _ ->
                        requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), REQ_PERMS)
                    }
                    .setNeutralButton("Open Settings") { _, _ ->
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                        finish()
                    }
                    .setNegativeButton("Exit") { _, _ -> finish() }
                    .show()
            }
        }
    }

    private fun registerBackHandler() {
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = OnBackInvokedCallback { handleBackPress() }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
    }

    @Deprecated("Handled via OnBackInvokedCallback on API 33+")
    override fun onBackPressed() {
        handleBackPress()
    }

    private fun handleBackPress() {
        if (::exitSummaryOverlay.isInitialized && exitSummaryOverlay.visibility == View.VISIBLE) {
            exitSummaryOverlay.visibility = View.GONE
            return
        }
        if (::demoBox.isInitialized && demoBox.visibility == View.VISIBLE) {
            demo(-1)
            return
        }
        if (phase != "idle") {
            AlertDialog.Builder(this)
                .setTitle("You are currently live")
                .setMessage("Do you want to end the live stream properly with your ending screen before exiting?")
                .setPositiveButton("END LIVE & STAY") { _, _ -> endWithOutro() }
                .setNeutralButton("Keep Live Running", null)
                .setNegativeButton("Stop Immediately") { _, _ -> stopAll(skipApiNote = false) }
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Exit My Live?")
                .setMessage("Close the studio app now?")
                .setPositiveButton("EXIT") { _, _ ->
                    musicPlayer.pause()
                    finish()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    // ─── PIN Gate ───

    private fun hashPin(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest("mylive:$pin".toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun startGate() {
        if (unlocked || !prefs.pinEnabled) {
            unlocked = true
            buildStudio()
            return
        }
        val saved = prefs.str("pin")
        askText(
            title = if (saved.isEmpty()) "Create Studio PIN (4+ digits)" else "Enter Studio PIN",
            kind = 1,
            cancelable = false,
            onDone = { pin ->
                if (saved.isEmpty()) {
                    if (pin.length < 4) {
                        toast("Please enter at least 4 digits")
                        startGate()
                    } else {
                        prefs.putStr("pin", hashPin(pin))
                        prefs.pinEnabled = true
                        unlocked = true
                        buildStudio()
                    }
                } else if (saved == hashPin(pin) || saved == pin) {
                    prefs.putStr("pin", hashPin(pin))
                    unlocked = true
                    buildStudio()
                } else {
                    toast("Wrong PIN — please try again")
                    startGate()
                }
            }
        )
    }

    // ─── Studio Build ───

    private fun buildStudio() {
        preparedVertical = prefs.vertical
        preparedQuality = prefs.quality
        requestedOrientation = if (preparedVertical) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        if (prefs.secureScreen) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)

        // Restore audio settings
        AudioState.phoneVol = prefs.flt("phoneVol", 1.3f)
        AudioState.micVol = prefs.flt("micVol", if (prefs.phoneUrl.isEmpty()) 1.1f else 0f)
        AudioState.musicStreamVol = prefs.flt("musicVol", 0.35f)
        AudioState.musicSpeakerVol = prefs.flt("jblVol", 0.75f)
        AudioState.agcEnabled = prefs.bool("agc", true)
        AudioState.duckEnabled = prefs.bool("duck", true)
        AudioState.highPassEnabled = prefs.bool("hp", true)
        AudioState.musicDelayMs = prefs.int("musicDelay", 0)
        AudioState.applyMode(prefs.audioMode, prefs)

        // Initialize MultiStream with continuous StudioMixer
        val rot = if (preparedVertical) 90 else 0
        val initVideo = createCameraSource()
        stream = MultiStream(
            this,
            arrayOf(checker(0), checker(1), checker(2)),
            null, null, null,
            initVideo,
            StudioMixer()
        )
        val okV = stream.prepareVideo(
            preparedQuality.width,
            preparedQuality.height,
            preparedQuality.bitrate,
            fps = preparedQuality.fps,
            iFrameInterval = 2,
            rotation = rot
        )
        val okA = stream.prepareAudio(48_000, true, 128_000, echoCanceler = false, noiseSuppressor = false)
        if (!okV || !okA) {
            toast("Video/audio encoder failed at ${preparedQuality.label}. Trying 720p saver…")
            preparedQuality = QualityPreset.SAVER
            if (!stream.prepareVideo(1280, 720, 2_500_000, fps = 30, iFrameInterval = 2, rotation = rot) ||
                !stream.prepareAudio(48_000, true, 128_000, false, false)
            ) {
                AlertDialog.Builder(this)
                    .setTitle("Encoder error")
                    .setMessage("This tablet could not initialize the video/audio encoder. Please close other camera apps and reopen My Live.")
                    .setPositiveButton("Exit") { _, _ -> finish() }
                    .show()
                return
            }
        }
        streamReady = true
        musicPlayer.setLoop(prefs.bool("musicLoop", true))
        musicPlayer.setShuffle(prefs.bool("musicShuffle", false))
        musicPlayer.setPlaylist(prefs.getPlaylist(), autoPrepare = false)
        initJblServer()

        // Root layout with edge-to-edge WindowInsets for Android 15 / Redmi Pad 2
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val sys = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }

        // Top studio header bar
        root.addView(buildTopBar(), LinearLayout.LayoutParams(-1, -2))

        // Main workspace split (landscape: Stage | Control Panel; portrait: Stage / Control Panel)
        val body = LinearLayout(this).apply {
            orientation = if (preparedVertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        val stageCol = buildStageColumn()
        val panelCol = buildControlPanel()
        if (preparedVertical) {
            body.addView(stageCol, LinearLayout.LayoutParams(-1, 0, 1.15f))
            body.addView(panelCol, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        } else {
            body.addView(stageCol, LinearLayout.LayoutParams(0, -1, 1.75f).apply { rightMargin = dp(10) })
            body.addView(panelCol, LinearLayout.LayoutParams(0, -1, 1.15f))
        }
        root.addView(body)

        // Wrap root so Post-Live Summary / Exit screen can overlay cleanly
        exitSummaryOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(0xEE0B0A0E.toInt())
        }
        val outer = FrameLayout(this).apply {
            addView(root, FrameLayout.LayoutParams(-1, -1))
            addView(exitSummaryOverlay, FrameLayout.LayoutParams(-1, -1))
        }
        setContentView(outer)

        // Attach permanent lifecycle-safe preview callback (fixes black screen on minimize/resume!)
        previewSurface.holder.addCallback(previewHolderCallback)
        previewSurface.post { reattachPreview(previewSurface.holder) }
        currentScene = Scene.CAMERA
        AudioState.scene = Scene.CAMERA
        AppLog.onUpdate = { main.post { if (::logTextView.isInitialized) logTextView.text = AppLog.dump() } }

        refreshAllUi()
        main.removeCallbacks(ticker)
        main.post(ticker)

        // Gently check for orphaned broadcasts from an earlier crash
        checkOrphanBroadcasts()

        // Silently verify iPhone reachability in background if already configured
        if (prefs.phoneUrl.startsWith("rtsp://")) {
            findPhone(silentIfMissing = true)
        }
    }

    private fun buildTopBar(): LinearLayout {
        phonePill = StudioUi.badge(this, "iPhone —", Palette.WARN, Palette.WARN_BG).apply {
            setOnClickListener { selectTab(1); findPhone(silentIfMissing = false) }
        }
        jblPill = StudioUi.badge(this, "JBL Ready", Palette.MUTED, Palette.CARD_ALT).apply {
            setOnClickListener { selectTab(2) }
        }
        audioPill = StudioUi.badge(this, "Audio", Palette.MUTED, Palette.CARD_ALT).apply {
            setOnClickListener { selectTab(2) }
        }
        val fmtLabel = "${if (preparedQuality == QualityPreset.SAVER) "720p" else "1080p"} • ${if (preparedVertical) "9:16" else "16:9"}"
        formatPill = StudioUi.badge(this, fmtLabel, Palette.GOLD_LIGHT, Palette.CARD_ALT).apply {
            setOnClickListener { selectTab(1) }
        }
        topPlatformPills = Platform.entries.map { p ->
            StudioUi.badge(this, p.shortName, Palette.MUTED, Palette.CARD_ALT).apply {
                setOnClickListener {
                    if (phase == "idle") {
                        prefs.setPlatformOn(p.index, !prefs.isPlatformOn(p.index))
                        refreshAllUi()
                    } else {
                        selectTab(0)
                    }
                }
            }
        }
        val exitBtn = StudioUi.badge(this, "EXIT", Palette.CREAM, Palette.CARD_ALT).apply {
            setOnClickListener { handleBackPress() }
        }

        val bar = StudioUi.row(this).apply {
            setBackgroundColor(Palette.SURFACE)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(
                StudioUi.label(this@MainActivity, "✦ MY LIVE", 15f, Palette.GOLD_LIGHT, bold = true).apply {
                    letterSpacing = 0.14f
                }
            )
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(10), 1))
            addView(phonePill)
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(6), 1))
            addView(jblPill)
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(6), 1))
            addView(audioPill)
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(6), 1))
            addView(formatPill)
            addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, 1f))
            topPlatformPills.forEach {
                addView(it, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(5) })
            }
            addView(exitBtn)
        }
        return bar
    }

    private fun buildStageColumn(): LinearLayout {
        previewSurface = SurfaceView(this)
        demoBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }

        hudDot = StudioUi.label(this, "●", 13f, Palette.ERROR, bold = true)
        hudText = StudioUi.label(this, "LIVE 00:00:00", 12f, 0xFFFFFFFF.toInt(), bold = true)
        hudSub = StudioUi.label(this, "", 11f, Palette.CREAM)
        onAirHud = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = StudioUi.rounded(0xBB0B0A0E.toInt(), 10, Palette.BORDER, 1, this@MainActivity)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            addView(StudioUi.row(this@MainActivity).apply {
                addView(hudDot)
                addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(6), 1))
                addView(hudText)
            })
            addView(hudSub)
        }

        sceneBanner = StudioUi.label(this, "", 13f, 0xFFFFFFFF.toInt(), bold = true).apply {
            visibility = View.GONE
            background = StudioUi.rounded(0xCC16151C.toInt(), 20, Palette.GOLD, 1, this@MainActivity)
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }

        iphoneBanner = StudioUi.label(this, "📷 Tablet preview only — Tap here to connect your iPhone camera", 12f, Palette.DARK_TEXT, bold = true).apply {
            background = StudioUi.rounded(Palette.GOLD, 18, 0, 0, this@MainActivity)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            visibility = if (prefs.phoneUrl.isEmpty()) View.VISIBLE else View.GONE
            setOnClickListener { selectTab(1) }
        }

        aspectFrame = AspectFrameLayout(this, if (preparedVertical) 9f / 16f else 16f / 9f).apply {
            background = StudioUi.rounded(0xFF000000.toInt(), 14, Palette.BORDER, 1, this@MainActivity)
            addView(previewSurface, FrameLayout.LayoutParams(-1, -1))
            addView(demoBox, FrameLayout.LayoutParams(-1, -1))
            addView(onAirHud, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(10), dp(10), dp(10), dp(10)) })
            addView(iphoneBanner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(10) })
            addView(sceneBanner, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
        }

        val stageWrap = FrameLayout(this).apply {
            background = StudioUi.rounded(0xFF060508.toInt(), 14, Palette.BORDER, 1, this@MainActivity)
            addView(aspectFrame, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }

        // Scene switcher bar + instant Camera Refresh button right below preview
        sceneBtns = Scene.entries.map { sc ->
            StudioUi.button(this, sc.label, heightDp = 38) { switchScene(sc) }.apply {
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
            }
        }
        val refreshCamBtn = StudioUi.button(this, "↻", heightDp = 38) {
            if (currentScene == Scene.CAMERA) {
                applyCameraSource()
                reattachPreview(previewSurface.holder)
                toast("Camera refreshed")
            } else {
                reattachPreview(previewSurface.holder)
                toast("Preview refreshed")
            }
        }.apply {
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(dp(44), -2).apply { leftMargin = dp(2) }
        }
        val sceneRow = StudioUi.row(this).apply {
            setPadding(0, dp(6), 0, dp(2))
            sceneBtns.forEach { addView(it) }
            addView(refreshCamBtn)
        }

        // Quick transport + giant GO LIVE / END LIVE bar
        muteBtn = StudioUi.button(this, "Mic On", heightDp = 48) { toggleMute() }.apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
        }
        musicBtn = StudioUi.button(this, "Music ▶", heightDp = 48) {
            if (prefs.getPlaylist().isEmpty()) {
                toast("Add a music file in the Audio tab first")
                selectTab(2)
            } else {
                musicPlayer.togglePlayPause()
            }
        }.apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
        }
        duckBtn = StudioUi.button(this, "Duck On", heightDp = 48) {
            AudioState.duckEnabled = !AudioState.duckEnabled
            prefs.putBool("duck", AudioState.duckEnabled)
            refreshQuickBar()
        }.apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
        }
        recBtn = StudioUi.button(this, "Rec Off", heightDp = 48) { toggleRecordButton() }.apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) }
        }
        liveBtn = StudioUi.button(this, "GO LIVE", primary = true, heightDp = 52) {
            when (phase) {
                "idle" -> confirmGoLive()
                "preparing" -> toast("Preparing broadcast…")
                "outro" -> stopAll(skipApiNote = false)
                "stopping" -> toast("Finishing broadcast…")
                else -> confirmEndLive()
            }
        }.apply {
            textSize = 16f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1.8f)
        }

        val transportRow = StudioUi.row(this).apply {
            setPadding(0, dp(4), 0, 0)
            addView(muteBtn)
            addView(musicBtn)
            addView(duckBtn)
            addView(recBtn)
            addView(liveBtn)
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(stageWrap)
            addView(sceneRow)
            addView(transportRow)
        }
    }

    private fun buildControlPanel(): LinearLayout {
        val tabNames = listOf("Live", "Camera", "Audio", "Accounts", "Settings")
        tabBtns = tabNames.mapIndexed { idx, name ->
            StudioUi.button(this, name, heightDp = 38) { selectTab(idx) }.apply {
                textSize = 12f
                setPadding(dp(4), dp(4), dp(4), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
            }
        }
        val tabBar = StudioUi.row(this).apply {
            setPadding(dp(4), dp(4), dp(4), dp(6))
            tabBtns.forEach { addView(it) }
        }

        liveTabContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cameraTabContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val audioTab = buildAudioTab()
        accountsTabContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val settingsTab = buildSettingsTab()

        tabPages = listOf(liveTabContainer, cameraTabContainer, audioTab, accountsTabContainer, settingsTab)
        val pagesHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(12))
            tabPages.forEach { addView(it) }
        }
        panelScroll = ScrollView(this).apply {
            addView(pagesHolder)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }

        selectTab(activeTabIndex)

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = StudioUi.rounded(Palette.SURFACE, 14, Palette.BORDER, 1, this@MainActivity)
            addView(tabBar)
            addView(panelScroll)
        }
    }

    private fun selectTab(idx: Int) {
        activeTabIndex = idx.coerceIn(0, 4)
        tabPages.forEachIndexed { i, v -> v.visibility = if (i == activeTabIndex) View.VISIBLE else View.GONE }
        tabBtns.forEachIndexed { i, b ->
            val sel = i == activeTabIndex
            b.setTextColor(if (sel) Palette.DARK_TEXT else Palette.CREAM)
            b.background = if (sel) StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD), 10, this)
            else StudioUi.rounded(Palette.CARD_ALT, 10, Palette.BORDER, 1, this)
        }
    }

    // ─── Dynamic Tab Builders ───

    private fun rebuildLiveTab() {
        liveTabContainer.removeAllViews()
        liveTabContainer.addView(StudioUi.sectionTitle(this, "Quick Combos (Any 1, 2, or All 3)"))

        // 1-tap platform combination presets
        val combos = listOf(
            "YT" to listOf(0),
            "FB+IG" to listOf(1, 2),
            "YT+IG" to listOf(0, 2),
            "YT+FB" to listOf(0, 1),
            "All 3" to listOf(0, 1, 2)
        )
        val curSel = (0..2).filter { prefs.isPlatformOn(it) }
        liveTabContainer.addView(StudioUi.row(this).apply {
            setPadding(0, 0, 0, dp(4))
            combos.forEach { (label, list) ->
                val isMatch = curSel == list
                addView(StudioUi.button(this@MainActivity, label, primary = isMatch, heightDp = 34) {
                    if (phase != "idle") { toast("End current live before changing destinations"); return@button }
                    for (i in 0..2) prefs.setPlatformOn(i, i in list)
                    refreshAllUi()
                }.apply {
                    textSize = 11f
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
                })
            }
        })

        liveTabContainer.addView(StudioUi.sectionTitle(this, "Destinations (Tap any card to toggle)"))

        Platform.entries.forEach { p ->
            val enabled = prefs.isPlatformOn(p.index)
            val isAuto = isAutoReady(p.index)
            val hasKey = prefs.streamKey(p.index).isNotEmpty()
            val card = StudioUi.card(this, if (enabled) Palette.CARD else 0xFF131117.toInt(), if (enabled) Palette.BORDER_STRONG else Palette.BORDER, 10)

            val modeText: String
            val modeColor: Int
            val modeBg: Int
            when {
                isAuto -> { modeText = "AUTO"; modeColor = Palette.LIVE; modeBg = Palette.LIVE_BG }
                hasKey -> { modeText = "MANUAL KEY"; modeColor = Palette.WARN; modeBg = Palette.WARN_BG }
                enabled -> { modeText = "SETUP NEEDED"; modeColor = Palette.ERROR; modeBg = Palette.ERROR_BG }
                else -> { modeText = "OFF"; modeColor = Palette.MUTED; modeBg = Palette.CARD_ALT }
            }

            val topRow = StudioUi.row(this).apply {
                addView(StudioUi.label(this@MainActivity, p.displayName, 14f, if (enabled) Palette.GOLD_LIGHT else Palette.MUTED, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(StudioUi.badge(this@MainActivity, modeText, modeColor, modeBg))
            }
            card.addView(topRow)

            val statusStr = if (phase == "idle") {
                val vis = prefs.visibility(p.index)
                val tit = prefs.sharedTitle(p.index).ifEmpty { "No title yet" }
                "Audience: $vis  •  $tit"
            } else if (p.index !in active) {
                "Not included in this broadcast"
            } else {
                val api = apiStates[p.index].let { if (it.isNotEmpty()) "  •  $it" else "" }
                val vw = if (viewers[p.index] > 0) "  •  👁 ${viewers[p.index]}" else ""
                val kp = if (bitrates[p.index] > 0) " (${bitrates[p.index] / 1000} kbps)" else ""
                "${connStates[p.index]}$kp$api$vw"
            }
            card.addView(StudioUi.label(this, statusStr, 11f, Palette.MUTED).apply { setPadding(0, dp(4), 0, 0) })

            if (phase == "idle") {
                card.setOnClickListener {
                    prefs.setPlatformOn(p.index, !enabled)
                    refreshAllUi()
                }
            }
            liveTabContainer.addView(card)
        }

        // Scheduled broadcast notices
        if (prefs.scheduledYtBroadcastId.isNotEmpty() || prefs.scheduledFbLiveId.isNotEmpty()) {
            val sc = StudioUi.card(this, Palette.WARN_BG, Palette.WARN, 10)
            sc.addView(StudioUi.label(this, "Scheduled broadcasts ready", 12f, Palette.GOLD_LIGHT, bold = true))
            val df = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
            if (prefs.scheduledYtBroadcastId.isNotEmpty()) {
                val t = if (prefs.scheduledYtTime > 0) df.format(Date(prefs.scheduledYtTime)) else "Ready"
                sc.addView(StudioUi.label(this, "• YouTube: $t (will start when you go live)", 11f, Palette.CREAM))
            }
            if (prefs.scheduledFbLiveId.isNotEmpty()) {
                val t = if (prefs.scheduledFbTime > 0) df.format(Date(prefs.scheduledFbTime)) else "Ready"
                sc.addView(StudioUi.label(this, "• Facebook: $t (will start when you go live)", 11f, Palette.CREAM))
            }
            sc.addView(StudioUi.button(this, "Clear / Cancel Scheduled", heightDp = 36) { cancelScheduledDialog() })
            liveTabContainer.addView(sc)
        }

        // Shared Broadcast Details Card
        liveTabContainer.addView(StudioUi.sectionTitle(this, "Title, Description & Thumbnail"))
        val detCard = StudioUi.card(this)
        val curTitle = prefs.str("title").ifEmpty { "Tap to set live title" }
        val curDesc = prefs.str("desc").let { if (it.isEmpty()) "No description yet" else it.take(65) + if (it.length > 65) "…" else "" }
        detCard.addView(StudioUi.label(this, "Shared Title: $curTitle", 13f, Palette.CREAM, bold = true))
        detCard.addView(StudioUi.label(this, curDesc, 11f, Palette.MUTED).apply { setPadding(0, dp(2), 0, dp(6)) })
        val sharedThumb = prefs.str("thumb")
        if (sharedThumb.isNotEmpty()) {
            runCatching {
                detCard.addView(ImageView(this).apply {
                    adjustViewBounds = true
                    maxHeight = dp(90)
                    setImageURI(Uri.parse(sharedThumb))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                })
            }
        }
        val bRow1 = StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Set Title", heightDp = 38) { editPlatformDetails(-1) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Description", heightDp = 38) { editDescription() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Thumbnail", heightDp = 38) { pickDocument(REQ_THUMB_SHARED, "image/*") }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
        }
        detCard.addView(bRow1)
        detCard.addView(StudioUi.button(this, "Schedule Broadcast (YT / FB)", heightDp = 38) { openSchedulePicker() })
        liveTabContainer.addView(detCard)

        // Vertical tip when Instagram is selected in horizontal mode
        if (prefs.isPlatformOn(2) && !preparedVertical) {
            val tip = StudioUi.card(this, 0xFF2B1220.toInt(), Palette.IG, 10)
            tip.addView(StudioUi.label(this, "Instagram tip: Vertical (9:16) fills phone screens best. You can switch in Camera tab while idle.", 11f, Palette.CREAM))
            liveTabContainer.addView(tip)
        }
    }

    private fun rebuildCameraTab() {
        cameraTabContainer.removeAllViews()
        cameraTabContainer.addView(StudioUi.sectionTitle(this, "iPhone Camera Setup (4 Easy Steps)"))
        val guideCard = StudioUi.card(this, 0xFF1A1710.toInt(), Palette.GOLD, 10)
        guideCard.addView(StudioUi.label(
            this,
            "1. iPhone: Install free 'RTSP Camera' (by suhong kim). Allow Camera, Mic & Local Network.\n" +
                "2. AirPods: Connect AirPods to the iPhone BEFORE opening RTSP Camera.\n" +
                "3. Start: Plug iPhone in charger, same Wi-Fi as tablet, choose 1080p → tap Start (keep unlocked).\n" +
                "4. Connect: Tap Scan QR or Auto-Find below.",
            11f, Palette.CREAM
        ))
        cameraTabContainer.addView(guideCard)

        cameraTabContainer.addView(StudioUi.sectionTitle(this, "iPhone Camera Source"))
        val camCard = StudioUi.card(this)
        val phoneUrl = prefs.phoneUrl
        phoneStatusCardText = StudioUi.label(
            this,
            if (phoneUrl.isEmpty()) "⚠ No iPhone connected yet (temporary tablet preview)" else "${AudioState.phoneStatus}\n$phoneUrl",
            12f,
            if (AudioState.phoneConnected) Palette.LIVE else Palette.GOLD_LIGHT
        )
        camCard.addView(phoneStatusCardText)
        val canEdit = phase == "idle"
        camCard.addView(StudioUi.row(this).apply {
            setPadding(0, dp(6), 0, 0)
            addView(StudioUi.button(this@MainActivity, "Scan QR", primary = true, heightDp = 40) {
                if (canEdit) scanQr() else toast("End live first")
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Auto-Find", heightDp = 40) {
                findPhone(silentIfMissing = false)
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Manual IP", heightDp = 40) {
                if (canEdit) editPhoneAddress() else toast("End live first")
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        if (phoneUrl.isNotEmpty() && canEdit) {
            camCard.addView(StudioUi.button(this, "Switch to Tablet Camera (Clear iPhone)", heightDp = 36) {
                prefs.phoneUrl = ""
                AudioState.phoneStatus = "Using tablet camera"
                applyCameraSource()
                rebuildCameraTab()
            })
        }
        cameraTabContainer.addView(camCard)

        cameraTabContainer.addView(StudioUi.sectionTitle(this, "Framing & Quality"))
        val fmtCard = StudioUi.card(this)
        fmtCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(
                this@MainActivity,
                if (preparedVertical) "9:16 Vertical ✓" else "Switch to 9:16 Vertical",
                primary = preparedVertical,
                heightDp = 38
            ) {
                if (phase != "idle") { toast("End live before changing orientation"); return@button }
                if (!preparedVertical) { prefs.vertical = true; restartStudio() }
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(
                this@MainActivity,
                if (!preparedVertical) "16:9 Horizontal ✓" else "Switch to 16:9 Horizontal",
                primary = !preparedVertical,
                heightDp = 38
            ) {
                if (phase != "idle") { toast("End live before changing orientation"); return@button }
                if (preparedVertical) { prefs.vertical = false; restartStudio() }
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        fmtCard.addView(StudioUi.button(this, "Rotate iPhone Feed: ${prefs.cameraRotation}° (tap to cycle)", heightDp = 38) {
            prefs.cameraRotation = (prefs.cameraRotation + 90) % 360
            if (currentScene == Scene.CAMERA) applyCameraSource()
            rebuildCameraTab()
        })
        fmtCard.addView(StudioUi.button(this, "Quality: ${prefs.quality.label}", heightDp = 38) {
            if (phase != "idle") { toast("End live before changing quality"); return@button }
            val opts = QualityPreset.entries.map { it.label }.toTypedArray()
            AlertDialog.Builder(this).setTitle("Stream quality").setItems(opts) { _, n ->
                prefs.quality = QualityPreset.entries[n]
                restartStudio()
            }.show()
        })
        cameraTabContainer.addView(fmtCard)

        cameraTabContainer.addView(StudioUi.sectionTitle(this, "Intro, BRB & Ending Screens"))
        val slateCard = StudioUi.card(this)
        val hasIntro = prefs.str("intro").isNotEmpty()
        val hasOutro = prefs.str("outro").isNotEmpty()
        slateCard.addView(StudioUi.label(
            this,
            "Intro: ${if (hasIntro) "Custom Video" else "Built-in Slate (${prefs.introSeconds}s)"}\n" +
                "Ending: ${if (hasOutro) "Custom Video" else "Built-in Slate (${prefs.outroSeconds}s)"}",
            12f, Palette.CREAM
        ))
        slateCard.addView(StudioUi.row(this).apply {
            setPadding(0, dp(4), 0, 0)
            addView(StudioUi.button(this@MainActivity, "Intro Video", heightDp = 38) { pickDocument(REQ_INTRO, "video/*") }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Ending Video", heightDp = 38) { pickDocument(REQ_OUTRO, "video/*") }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Slate BG Img", heightDp = 38) { pickDocument(REQ_SLATE_IMG, "image/*") }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
        })
        slateCard.addView(StudioUi.button(this, "Customize Built-in Intro / BRB / Ending Text", heightDp = 38) { editSlateSettings() })
        if (hasIntro || hasOutro || prefs.slateImageUri.isNotEmpty()) {
            slateCard.addView(StudioUi.button(this, "Clear Custom Video / Image Files", heightDp = 36) {
                prefs.remove("intro"); prefs.remove("outro"); prefs.remove("slateImg")
                toast("Using clean built-in Obsidian & Gold slates")
                rebuildCameraTab()
            })
        }
        slateCard.addView(StudioUi.switchRow(this, "Built-in Ending Screen Fallback", "Always show branded Namaste screen if no outro video is set", prefs.useSlateFallback) {
            prefs.useSlateFallback = it
        })
        cameraTabContainer.addView(slateCard)
    }

    private fun buildAudioTab(): LinearLayout {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Real-time VU Meters Card
        col.addView(StudioUi.sectionTitle(this, "Live Audio Meters"))
        val vuCard = StudioUi.card(this)
        vuPhone = VuMeterView(this)
        vuMic = VuMeterView(this)
        vuMusic = VuMeterView(this)
        vuMaster = VuMeterView(this)
        vuDuckLabel = StudioUi.label(this, "DSP ready", 11f, Palette.GOLD)

        fun meterRow(label: String, meter: VuMeterView) = StudioUi.row(this).apply {
            setPadding(0, dp(3), 0, dp(3))
            addView(StudioUi.label(this@MainActivity, label, 11f, Palette.MUTED), LinearLayout.LayoutParams(dp(96), -2))
            addView(meter, LinearLayout.LayoutParams(0, dp(10), 1f))
        }
        vuCard.addView(meterRow("iPhone/AirPods", vuPhone))
        vuCard.addView(meterRow("Tablet Mic", vuMic))
        vuCard.addView(meterRow("Music Feed", vuMusic))
        vuCard.addView(meterRow("Master Out", vuMaster))
        vuCard.addView(vuDuckLabel.apply { setPadding(0, dp(4), 0, 0) })
        col.addView(vuCard)

        // Audio Routing Mode Selector (2x2 grid for all 4 modes including Dedicated Android JBL Phone!)
        col.addView(StudioUi.sectionTitle(this, "Studio Routing Mode (AirPods + JBL Android Phone)"))
        val modeCard = StudioUi.card(this)
        val modeDesc = StudioUi.label(this, prefs.audioMode.summary, 11f, Palette.MUTED).apply { setPadding(0, dp(4), 0, 0) }
        lateinit var modeBtns: List<Button>
        lateinit var phoneSeek: SeekBar
        lateinit var micSeek: SeekBar
        lateinit var musicSeek: SeekBar

        fun paintModeBtns() {
            val cur = prefs.audioMode
            modeBtns.forEachIndexed { idx, b ->
                val activeMode = AudioMode.entries[idx] == cur
                b.setTextColor(if (activeMode) Palette.DARK_TEXT else Palette.CREAM)
                b.background = if (activeMode) StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD), 10, this)
                else StudioUi.rounded(Palette.CARD_ALT, 10, Palette.BORDER, 1, this)
            }
            modeDesc.text = cur.summary
            musicPlayer.refreshMute()
        }
        modeBtns = AudioMode.entries.map { mode ->
            StudioUi.button(this, mode.label, heightDp = 38) {
                prefs.audioMode = mode
                AudioState.applyMode(mode, prefs)
                phoneSeek.progress = (AudioState.phoneVol * 100).toInt().coerceIn(0, 400)
                micSeek.progress = (AudioState.micVol * 100).toInt().coerceIn(0, 200)
                musicSeek.progress = (AudioState.musicStreamVol * 100).toInt().coerceIn(0, 200)
                paintModeBtns()
                toast("Switched to ${mode.label}")
            }.apply {
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
            }
        }
        modeCard.addView(StudioUi.row(this).apply { addView(modeBtns[0]); addView(modeBtns[1]) })
        modeCard.addView(StudioUi.row(this).apply { addView(modeBtns[2]); addView(modeBtns[3]) })
        modeCard.addView(modeDesc)
        paintModeBtns()
        col.addView(modeCard)

        // Dedicated Android Phone → JBL PartyBox Wi-Fi Bridge Card
        col.addView(StudioUi.sectionTitle(this, "JBL Android Phone Link (Wi-Fi — Zero Echo)"))
        val jblCard = StudioUi.card(this, 0xFF131820.toInt(), Palette.GOLD, 10)
        jblStatusText = StudioUi.label(this, "Checking bridge…", 12f, Palette.GOLD_LIGHT, bold = true)
        jblLinkText = StudioUi.label(this, jblServer?.bridgeUrl() ?: "http://<tablet-ip>:8090", 15f, 0xFFFFFFFF.toInt(), bold = true).apply {
            setPadding(0, dp(4), 0, dp(2))
        }
        jblCard.addView(jblStatusText)
        jblCard.addView(StudioUi.label(this, "Open this link in Chrome on the Android phone connected to your JBL PartyBox (no extra app needed!):", 11f, Palette.MUTED))
        jblCard.addView(jblLinkText)
        jblCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Copy JBL Link", primary = true, heightDp = 36) {
                val url = jblServer?.bridgeUrl() ?: "http://${JblWebServer.localIpv4() ?: "tablet-ip"}:8090"
                copyText("JBL Link", url)
                toast("Copied: $url")
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Refresh IP", heightDp = 36) {
                jblLinkText.text = jblServer?.bridgeUrl() ?: "Connect Wi-Fi first"
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        jblCard.addView(StudioUi.switchRow(this, "Enable JBL Wi-Fi Bridge", "Lets the Android phone stream songs to JBL in sync", prefs.jblBridgeEnabled) {
            prefs.jblBridgeEnabled = it
            if (it) initJblServer() else { jblServer?.stop(); jblServer = null }
            jblLinkText.text = jblServer?.bridgeUrl() ?: "Bridge off"
        })
        jblCard.addView(StudioUi.switchRow(this, "Quiet Tablet Speaker in JBL Phone Mode", "Sound plays only on JBL PartyBox while online viewers hear clean 48 kHz music", prefs.jblBridgeMuteTablet) {
            prefs.jblBridgeMuteTablet = it
            if (prefs.audioMode == AudioMode.JBL_PHONE) AudioState.jblBridgeMuteTablet = it
            musicPlayer.refreshMute()
        })
        col.addView(jblCard)

        // Mixer Levels & Pro DSP Card
        col.addView(StudioUi.sectionTitle(this, "Mixer & Voice Clarity"))
        val mixCard = StudioUi.card(this)
        val (pRow, pS) = StudioUi.sliderRow(this, "iPhone / AirPods Voice Boost", (AudioState.phoneVol * 100).toInt(), 400, { "$it%" },
            { AudioState.phoneVol = it / 100f }, { prefs.putFlt("phoneVol", it / 100f) })
        phoneSeek = pS
        val (mRow, mS) = StudioUi.sliderRow(this, "Tablet Room Mic (JBL / Students)", (AudioState.micVol * 100).toInt(), 200, { "$it%" },
            { AudioState.micVol = it / 100f }, { prefs.putFlt("micVol", it / 100f) })
        micSeek = mS
        val (muRow, muS) = StudioUi.sliderRow(this, "Music Level → Online Stream", (AudioState.musicStreamVol * 100).toInt(), 200, { "$it%" },
            { AudioState.musicStreamVol = it / 100f }, { prefs.putFlt("musicVol", it / 100f) })
        musicSeek = muS
        val (jblRow, _) = StudioUi.sliderRow(this, "Music Volume → JBL PartyBox / Speaker", (AudioState.musicSpeakerVol * 100).toInt(), 100, { "$it%" },
            { musicPlayer.setSpeakerVolume(it / 100f) }, { prefs.putFlt("jblVol", it / 100f) })
        val (delayRow, _) = StudioUi.sliderRow(this, "Music Sync Delay (match iPhone RTSP)", AudioState.musicDelayMs, 500, { "$it ms" },
            { AudioState.musicDelayMs = it }, { prefs.putInt("musicDelay", it) })

        mixCard.addView(pRow)
        mixCard.addView(mRow)
        mixCard.addView(muRow)
        mixCard.addView(jblRow)
        mixCard.addView(delayRow)
        mixCard.addView(StudioUi.switchRow(this, "Auto Gain Control (AGC)", "Boosts quiet or distant voices automatically", AudioState.agcEnabled) {
            AudioState.agcEnabled = it; prefs.putBool("agc", it)
        })
        mixCard.addView(StudioUi.switchRow(this, "Auto-Duck Music", "Lowers music smoothly when instructor speaks", AudioState.duckEnabled) {
            AudioState.duckEnabled = it; prefs.putBool("duck", it); refreshQuickBar()
        })
        mixCard.addView(StudioUi.switchRow(this, "80 Hz Rumble Filter", "Removes AC hum, wind & stand bumps", AudioState.highPassEnabled) {
            AudioState.highPassEnabled = it; prefs.putBool("hp", it)
        })
        col.addView(mixCard)

        // Background Music Playlist Card
        col.addView(StudioUi.sectionTitle(this, "JBL / Background Music Playlist"))
        val plCard = StudioUi.card(this)
        musicNowPlayingText = StudioUi.label(this, "No tracks added", 12f, Palette.GOLD_LIGHT, bold = true)
        plCard.addView(musicNowPlayingText)
        plCard.addView(StudioUi.row(this).apply {
            setPadding(0, dp(6), 0, dp(4))
            addView(StudioUi.button(this@MainActivity, "⏮", heightDp = 38) { musicPlayer.prev() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 0.8f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Play / Pause", primary = true, heightDp = 38) { musicPlayer.togglePlayPause() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1.8f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "⏭", heightDp = 38) { musicPlayer.next() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 0.8f)
            })
        })
        plCard.addView(StudioUi.button(this, "+ Add Music Files (MP3 / M4A / WAV / FLAC)", heightDp = 38) {
            pickDocument(REQ_MUSIC, "audio/*", multiple = true)
        })
        plCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.switchRow(this@MainActivity, "Loop", "", prefs.bool("musicLoop", true)) {
                prefs.putBool("musicLoop", it); musicPlayer.setLoop(it)
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) } })
            addView(StudioUi.switchRow(this@MainActivity, "Shuffle", "", prefs.bool("musicShuffle", false)) {
                prefs.putBool("musicShuffle", it); musicPlayer.setShuffle(it)
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        playlistContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        plCard.addView(playlistContainer)
        col.addView(plCard)
        refreshMusicUi()

        return col
    }

    private fun refreshMusicUi() {
        if (!::musicNowPlayingText.isInitialized) return
        val tracks = prefs.getPlaylist()
        musicNowPlayingText.text = if (tracks.isEmpty()) {
            "No tracks yet — add songs to stream + play on JBL PartyBox"
        } else {
            val state = if (AudioState.musicPlaying) "♪ Playing" else "⏸ Paused"
            "$state: ${AudioState.musicTitle} (${(AudioState.musicIndex + 1).coerceAtMost(tracks.size)}/${tracks.size})"
        }
        playlistContainer.removeAllViews()
        tracks.forEachIndexed { idx, t ->
            val current = idx == AudioState.musicIndex && AudioState.musicPlaying
            val row = StudioUi.row(this).apply {
                background = StudioUi.rounded(if (current) Palette.LIVE_BG else Palette.CARD_ALT, 8, if (current) Palette.LIVE else 0, if (current) 1 else 0, this@MainActivity)
                setPadding(dp(10), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
                addView(StudioUi.label(this@MainActivity, "${idx + 1}. ${t.title}", 12f, if (current) Palette.GOLD_LIGHT else Palette.CREAM).apply {
                    setOnClickListener { musicPlayer.playIndex(idx) }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(StudioUi.label(this@MainActivity, "✕", 14f, Palette.MUTED, bold = true).apply {
                    setPadding(dp(10), dp(2), dp(6), dp(2))
                    setOnClickListener {
                        val updated = tracks.toMutableList().apply { removeAt(idx) }
                        prefs.setPlaylist(updated)
                        musicPlayer.setPlaylist(updated)
                        refreshMusicUi()
                    }
                })
            }
            playlistContainer.addView(row)
        }
        refreshQuickBar()
    }

    private fun rebuildAccountsTab() {
        accountsTabContainer.removeAllViews()

        // ── YouTube Card ──
        accountsTabContainer.addView(StudioUi.sectionTitle(this, "YouTube Live Automation"))
        val ytCard = StudioUi.card(this, Palette.CARD, if (prefs.isYouTubeAutoReady()) Palette.LIVE else Palette.BORDER)
        val ytStatus = when {
            prefs.isYouTubeAutoReady() -> "AUTO READY • ${prefs.str("ytChannel").ifEmpty { "Connected" }}"
            prefs.streamKey(0).isNotEmpty() -> "MANUAL KEY SAVED"
            else -> "NOT SET UP"
        }
        ytCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.label(this@MainActivity, "YouTube", 14f, Palette.CREAM, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(StudioUi.badge(this@MainActivity, ytStatus, if (prefs.isYouTubeAutoReady()) Palette.LIVE else Palette.WARN, if (prefs.isYouTubeAutoReady()) Palette.LIVE_BG else Palette.WARN_BG))
        })
        ytCard.addView(StudioUi.label(this, "Creates broadcast, binds stream, uploads thumbnail, transitions to live, and ends broadcast automatically.", 11f, Palette.MUTED).apply { setPadding(0, dp(3), 0, dp(6)) })
        ytCard.addView(StudioUi.button(this, "Connect YouTube (Auto Sign-In)", primary = true, heightDp = 40) { connectYouTubeAuto() })
        ytCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Details / Audience", heightDp = 36) { editPlatformDetails(0) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Manual Key", heightDp = 36) { viewOrEditKey(0) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
        })
        ytCard.addView(StudioUi.button(this, "Google Cloud OAuth Setup (SHA-1)", heightDp = 36) { showYouTubeSetupHelp() })
        accountsTabContainer.addView(ytCard)

        // ── Facebook Card ──
        accountsTabContainer.addView(StudioUi.sectionTitle(this, "Facebook & Instagram Meta Automation"))
        val fbCard = StudioUi.card(this, Palette.CARD, if (prefs.isFacebookAutoReady()) Palette.LIVE else Palette.BORDER)
        val fbMode = if (prefs.bool("fbUnpublished", false)) "Test (Unpublished)" else "Public"
        val fbBadge = if (prefs.isFacebookAutoReady()) "AUTO • ${prefs.str("fbPageName").ifEmpty { "Page" }}" else if (prefs.streamKey(1).isNotEmpty()) "MANUAL KEY" else "NOT SET UP"
        fbCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.label(this@MainActivity, "Facebook Page", 14f, Palette.CREAM, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(StudioUi.badge(this@MainActivity, fbBadge, if (prefs.isFacebookAutoReady()) Palette.LIVE else Palette.WARN, if (prefs.isFacebookAutoReady()) Palette.LIVE_BG else Palette.WARN_BG))
        })
        fbCard.addView(StudioUi.label(this, "Graph API v27.0: One token auto-discovers your Page AND linked Instagram Business/Creator account!", 11f, Palette.MUTED).apply { setPadding(0, dp(3), 0, dp(6)) })
        fbCard.addView(StudioUi.button(this, "Connect Meta Token (Auto FB + IG)", primary = true, heightDp = 40) { connectMetaDialog() })
        fbCard.addView(StudioUi.switchRow(this, "Facebook Test Mode (Unpublished)", "Only Page admins can see the broadcast while testing", prefs.bool("fbUnpublished", false)) {
            prefs.putBool("fbUnpublished", it); rebuildAccountsTab()
        })
        fbCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Details ($fbMode)", heightDp = 36) { editPlatformDetails(1) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Manual Key", heightDp = 36) { viewOrEditKey(1) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
        })
        fbCard.addView(StudioUi.button(this, "Exchange for Long-Lived Token (App ID + Secret)", heightDp = 36) { exchangeMetaTokenDialog() })
        accountsTabContainer.addView(fbCard)

        // ── Instagram Card ──
        val igCard = StudioUi.card(this, Palette.CARD, if (prefs.isInstagramAutoReady()) Palette.LIVE else Palette.BORDER)
        val igBadge = if (prefs.isInstagramAutoReady()) "AUTO • @${prefs.str("igUsername").ifEmpty { prefs.str("igUserId").takeLast(6) }}" else if (prefs.streamKey(2).isNotEmpty()) "MANUAL KEY" else "NOT SET UP"
        igCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.label(this@MainActivity, "Instagram Live", 14f, Palette.CREAM, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(StudioUi.badge(this@MainActivity, igBadge, if (prefs.isInstagramAutoReady()) Palette.LIVE else Palette.WARN, if (prefs.isInstagramAutoReady()) Palette.LIVE_BG else Palette.WARN_BG))
        })
        igCard.addView(StudioUi.label(this, "Uses Meta's Instagram Live API (/{ig-id}/live_media): creates broadcast, verifies ingest readiness, auto-starts & auto-ends!", 11f, Palette.MUTED).apply { setPadding(0, dp(3), 0, dp(6)) })
        igCard.addView(StudioUi.switchRow(this, "Instagram Practice Mode", "Only you can see the stream (does not notify followers)", prefs.bool("igPractice", false)) {
            prefs.putBool("igPractice", it); rebuildAccountsTab()
        })
        igCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Set IG ID / Token", heightDp = 36) { editInstagramManualApi() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Manual Key", heightDp = 36) { viewOrEditKey(2) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
        })
        igCard.addView(StudioUi.button(this, "Meta Permissions Checklist", heightDp = 36) { showMetaPermissionsHelp() })
        accountsTabContainer.addView(igCard)
    }

    private fun buildSettingsTab(): LinearLayout {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        col.addView(StudioUi.sectionTitle(this, "Private Look Preview (Demo)"))
        val demoCard = StudioUi.card(this)
        demoCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "YT Look", heightDp = 36) { demo(0) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "FB Look", heightDp = 36) { demo(1) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "IG Look", heightDp = 36) { demo(2) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Close", heightDp = 36) { demo(-1) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        col.addView(demoCard)

        col.addView(StudioUi.sectionTitle(this, "Recording & Security"))
        val secCard = StudioUi.card(this)
        secCard.addView(StudioUi.switchRow(this, "Record Backup Copy on Tablet", "Saves MP4 inside Movies/MyLive during live", prefs.recordLocally) {
            prefs.recordLocally = it; refreshQuickBar()
        })
        secCard.addView(StudioUi.switchRow(this, "Block Screenshots (FLAG_SECURE)", "Hides screen from recordings/screenshots", prefs.secureScreen) {
            prefs.secureScreen = it
            if (it) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        })
        secCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, if (prefs.pinEnabled) "Change PIN" else "Enable PIN", heightDp = 36) { changePinDialog() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            if (prefs.pinEnabled) {
                addView(StudioUi.button(this@MainActivity, "Disable PIN", heightDp = 36) {
                    prefs.pinEnabled = false; toast("PIN lock turned off"); rebuildSettingsInfoToast()
                }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
            }
        })
        col.addView(secCard)

        col.addView(StudioUi.sectionTitle(this, "Guides, Assistant & Updates"))
        val helpCard = StudioUi.card(this)
        helpCard.addView(StudioUi.button(this, "Complete iPhone + AirPods + JBL Setup Guide", primary = true, heightDp = 40) { showWiringGuide() })
        helpCard.addView(StudioUi.button(this, "Offline Setup Helper (Ask Anything)", heightDp = 38) { showAssistant() })
        helpCard.addView(StudioUi.button(this, "Check for App Update (v${BuildConfig.VERSION_NAME})", heightDp = 38) { checkForUpdate() })
        col.addView(helpCard)

        col.addView(StudioUi.sectionTitle(this, "Diagnostics Log"))
        val logCard = StudioUi.card(this)
        logTextView = StudioUi.label(this, AppLog.dump(), 10f, Palette.MUTED).apply {
            typeface = Typeface.MONOSPACE
            maxLines = 12
        }
        logCard.addView(ScrollView(this).apply {
            addView(logTextView)
            layoutParams = LinearLayout.LayoutParams(-1, dp(130))
        })
        logCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Copy Log", heightDp = 36) {
                copyText("MyLive Log", AppLog.dump()); toast("Diagnostics log copied")
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Clear Log", heightDp = 36) {
                AppLog.clear(); logTextView.text = AppLog.dump()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        col.addView(logCard)

        return col
    }

    private fun rebuildSettingsInfoToast() = toast("Updated")

    // ─── Periodic UI Ticker ───

    private fun onTick() {
        tickCount++
        // Safely mirror ExoPlayer position on main thread for the JBL Android Phone HTTP bridge
        if (AudioState.musicPlaying && ::musicPlayer.isInitialized) {
            AudioState.musicPositionMs = musicPlayer.currentPositionMs()
        }
        // Update VU meters @ 4 Hz
        if (::vuPhone.isInitialized) {
            vuPhone.setLevel(AudioState.phoneLevel)
            vuMic.setLevel(AudioState.micLevel)
            vuMusic.setLevel(AudioState.musicLevel)
            vuMaster.setLevel(AudioState.masterLevel)
            vuDuckLabel.text = buildString {
                if (AudioState.muted) append("MUTED")
                else {
                    append(if (AudioState.duckGain < 0.85f) "Ducking music (${(AudioState.duckGain * 100).toInt()}%)" else "Music full")
                    if (AudioState.agcEnabled) append("  •  AGC x${"%.1f".format(AudioState.agcGain)}")
                }
            }
        }

        // Update top pills every 1s
        if (tickCount % 4 == 0) {
            val hasPhone = prefs.phoneUrl.isNotEmpty()
            val phoneReceiving = AudioState.isPhoneReceivingAudio()
            val phoneVoice = AudioState.isPhoneHearingVoice()
            when {
                !hasPhone -> setPill(phonePill, "Tablet Cam", Palette.GOLD_LIGHT, Palette.CARD_ALT)
                AudioState.phoneConnected && phoneVoice -> setPill(phonePill, "iPhone ● Voice", Palette.LIVE, Palette.LIVE_BG)
                AudioState.phoneConnected && phoneReceiving -> setPill(phonePill, "iPhone ● Connected", Palette.LIVE, Palette.LIVE_BG)
                AudioState.phoneConnected -> setPill(phonePill, "iPhone ● Quiet", Palette.WARN, Palette.WARN_BG)
                else -> setPill(phonePill, "iPhone Offline", Palette.ERROR, Palette.ERROR_BG)
            }
            if (::phoneStatusCardText.isInitialized) {
                phoneStatusCardText.text = if (!hasPhone) "Using tablet camera & mic"
                else "${AudioState.phoneStatus} ${if (phoneVoice) "• Sound arriving!" else ""}\n${prefs.phoneUrl}"
                phoneStatusCardText.setTextColor(if (AudioState.phoneConnected) Palette.LIVE else Palette.CREAM)
            }

            setPill(
                audioPill,
                if (AudioState.muted) "MUTED" else if (AudioState.musicPlaying) "♪ Music On" else prefs.audioMode.label.substringBefore(" ("),
                if (AudioState.muted) Palette.ERROR else Palette.GOLD_LIGHT,
                if (AudioState.muted) Palette.ERROR_BG else Palette.CARD_ALT
            )

            if (::jblPill.isInitialized) {
                val jblLinked = AudioState.isJblPhoneConnected()
                when {
                    jblLinked -> setPill(jblPill, "JBL ● Linked", Palette.LIVE, Palette.LIVE_BG)
                    prefs.jblBridgeEnabled -> setPill(jblPill, "JBL Link Ready", Palette.GOLD_LIGHT, Palette.CARD_ALT)
                    else -> setPill(jblPill, "JBL Off", Palette.MUTED, Palette.CARD_ALT)
                }
            }
            if (::jblStatusText.isInitialized) {
                val linked = AudioState.isJblPhoneConnected()
                jblStatusText.text = when {
                    linked -> "● Android JBL Phone CONNECTED & Synced!"
                    prefs.jblBridgeEnabled -> "Waiting for Android JBL phone to open link…"
                    else -> "Wi-Fi JBL Bridge is turned off"
                }
                jblStatusText.setTextColor(if (linked) Palette.LIVE else Palette.GOLD_LIGHT)
            }
            if (::jblLinkText.isInitialized) {
                jblLinkText.text = jblServer?.bridgeUrl() ?: "Bridge off"
            }
            if (::iphoneBanner.isInitialized) {
                iphoneBanner.visibility = if (prefs.phoneUrl.isEmpty() && currentScene == Scene.CAMERA && phase == "idle") View.VISIBLE else View.GONE
            }

            // Silent alert if iPhone drops out for > 5s mid-live
            if (phase == "live" && hasPhone && prefs.audioMode != AudioMode.BACKUP && !phoneReceiving && !audioAlertShown) {
                audioAlertShown = true
                toast("⚠ iPhone audio dropped! Tap Audio > Tablet Mic Backup if needed.")
                AppLog.w("Audio", "iPhone audio stopped arriving mid-live")
            } else if (phoneReceiving) {
                audioAlertShown = false
            }

            updateOnAirHud()
            if (phase != "idle" && phase != "preparing") {
                val secs = elapsedLiveSec()
                LiveService.update(this, "LIVE • ${formatTime(secs)} • ${active.count { connStates[it].startsWith("LIVE") }}/${active.size} platforms")
            }

            // Poll API viewer counts & status every 12s while live
            if (phase == "live") {
                statusPollTick++
                if (statusPollTick % 12 == 0) pollLiveApiStatuses()
            }
        }
    }

    private fun setPill(tv: TextView, text: String, fg: Int, bg: Int) {
        tv.text = text
        tv.setTextColor(fg)
        tv.background = StudioUi.rounded(bg, 20, fg and 0x55FFFFFF, 1, this)
    }

    private fun elapsedLiveSec(): Long =
        if (liveSinceMs == 0L) 0L else ((SystemClock.elapsedRealtime() - liveSinceMs) / 1000L).coerceAtLeast(0L)

    private fun formatTime(secs: Long): String =
        "%02d:%02d:%02d".format(secs / 3600, (secs / 60) % 60, secs % 60)

    private fun updateOnAirHud() {
        if (phase == "idle") {
            onAirHud.visibility = View.GONE
            if (currentScene == Scene.CAMERA) sceneBanner.visibility = View.GONE
            return
        }
        onAirHud.visibility = View.VISIBLE
        val sending = active.count { connStates[it].startsWith("LIVE") }
        val t = formatTime(elapsedLiveSec())
        val totalVw = active.sumOf { viewers[it] }
        hudDot.setTextColor(when {
            phase == "outro" -> Palette.GOLD_LIGHT
            sending == active.size && sending > 0 -> Palette.LIVE
            sending > 0 -> Palette.WARN
            else -> Palette.ERROR
        })
        hudText.text = when (phase) {
            "preparing" -> "PREPARING BROADCAST…"
            "intro" -> "INTRO  $t"
            "brb" -> "BRB / PAUSED  $t"
            "outro" -> "ENDING SCREEN  $t"
            "stopping" -> "FINISHING…"
            else -> if (sending == active.size && sending > 0) "LIVE  $t  ($sending/${active.size})"
            else if (sending > 0) "PARTIAL  $t  ($sending/${active.size})"
            else "CONNECTING…  $t"
        }
        val vwTxt = if (totalVw > 0) "  •  👁 $totalVw" else ""
        val kbps = active.maxOfOrNull { bitrates[it] / 1000 } ?: 0L
        hudSub.text = "${if (kbps > 0) "${kbps} kbps" else "Waiting for uplink"}$vwTxt${if (isRecordingLocal) "  •  ● REC" else ""}${if (AudioState.muted) "  •  MUTED" else ""}"
    }

    private fun refreshQuickBar() {
        if (!::muteBtn.isInitialized) return
        muteBtn.text = if (AudioState.muted) "🔇 MUTED" else "Mic On"
        muteBtn.setTextColor(if (AudioState.muted) 0xFFFFFFFF.toInt() else Palette.CREAM)
        muteBtn.background = if (AudioState.muted) StudioUi.rounded(Palette.ERROR, 12, 0, 0, this) else StudioUi.rounded(Palette.CARD_ALT, 12, Palette.BORDER, 1, this)

        musicBtn.text = if (AudioState.musicPlaying) "Music ⏸" else "Music ▶"
        duckBtn.text = if (AudioState.duckEnabled) "Duck On" else "Duck Off"
        recBtn.text = if (isRecordingLocal) "● REC" else if (prefs.recordLocally) "Rec Auto" else "Rec Off"
        recBtn.setTextColor(if (isRecordingLocal) Palette.ERROR else Palette.CREAM)

        val selCodes = (0..2).filter { prefs.isPlatformOn(it) }.map { Platform.byIndex(it).shortName }
        val goLabel = when (selCodes.size) {
            0 -> "GO LIVE"
            3 -> "GO LIVE (ALL 3)"
            else -> "GO LIVE (${selCodes.joinToString("+")})"
        }
        liveBtn.text = when (phase) {
            "idle" -> goLabel
            "preparing" -> "PREPARING…"
            "outro" -> "STOP NOW"
            "stopping" -> "ENDING…"
            else -> "END LIVE"
        }
        liveBtn.background = when (phase) {
            "idle" -> StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 12, this)
            "outro", "stopping" -> StudioUi.gradient(intArrayOf(0xFFEF4444.toInt(), Palette.ERROR), 12, this)
            else -> StudioUi.gradient(intArrayOf(0xFFDC2626.toInt(), 0xFF991B1B.toInt()), 12, this)
        }
        liveBtn.setTextColor(if (phase == "idle") Palette.DARK_TEXT else 0xFFFFFFFF.toInt())

        sceneBtns.forEachIndexed { idx, b ->
            val sc = Scene.entries[idx]
            val sel = sc == currentScene
            b.setTextColor(if (sel) Palette.DARK_TEXT else Palette.CREAM)
            b.background = if (sel) StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD), 10, this)
            else StudioUi.rounded(Palette.CARD_ALT, 10, Palette.BORDER, 1, this)
        }
    }

    private fun refreshAllUi() {
        topPlatformPills.forEachIndexed { idx, tv ->
            val on = prefs.isPlatformOn(idx)
            val color = when {
                phase != "idle" && idx !in active -> Palette.MUTED
                phase != "idle" && connStates[idx].startsWith("LIVE") -> Palette.LIVE
                phase != "idle" && connStates[idx].startsWith("failed") -> Palette.ERROR
                phase != "idle" -> Palette.WARN
                on -> Platform.byIndex(idx).brandColor
                else -> Palette.MUTED
            }
            val bg = if (on || idx in active) 0xFF211C28.toInt() else Palette.CARD_ALT
            setPill(tv, (if (on) "● " else "") + Platform.byIndex(idx).shortName, color, bg)
        }
        if (::liveTabContainer.isInitialized) rebuildLiveTab()
        if (::cameraTabContainer.isInitialized) rebuildCameraTab()
        if (::accountsTabContainer.isInitialized) rebuildAccountsTab()
        refreshQuickBar()
        updateOnAirHud()
    }

    private fun isAutoReady(idx: Int): Boolean = when (idx) {
        0 -> prefs.isYouTubeAutoReady()
        1 -> prefs.isFacebookAutoReady()
        2 -> prefs.isInstagramAutoReady()
        else -> false
    }

    // ─── Scene Switching (Camera / Intro / BRB / Ending) ───

    private fun createCameraSource(): com.pedro.encoder.input.sources.video.VideoSource {
        val url = prefs.phoneUrl
        return if (url.startsWith("rtsp://")) {
            PhoneVideoSource(this, url, preparedVertical, prefs.cameraRotation) { connected, msg ->
                main.post {
                    AudioState.phoneConnected = connected
                    AudioState.phoneStatus = msg
                }
            }
        } else {
            Camera2Source(this)
        }
    }

    private fun applyCameraSource() {
        if (!streamReady) return
        stopActiveSceneVideo()
        currentScene = Scene.CAMERA
        AudioState.scene = Scene.CAMERA
        AudioState.mediaAudioPriority = false
        musicPlayer.setDuckedForMedia(false)
        runCatching { stream.changeVideoSource(createCameraSource()) }
            .onFailure { AppLog.e("Camera", "Failed to switch to camera", it); toast("Camera error: ${it.message}") }
        sceneBanner.visibility = View.GONE
        refreshQuickBar()
    }

    private fun stopActiveSceneVideo() {
        currentMediaSource = null
        currentSlateSource = null
    }

    private fun switchScene(scene: Scene, autoAdvance: Boolean = false) {
        if (!streamReady) return
        if (phase == "stopping") return
        if (phase == "outro" && scene != Scene.OUTRO) {
            toast("Ending screen active — tap STOP NOW to finish immediately")
            return
        }
        if (scene == Scene.CAMERA) {
            if (phase == "intro" || phase == "brb") phase = "live"
            applyCameraSource()
            return
        }
        if (scene == Scene.BRB) {
            stopActiveSceneVideo()
            currentScene = Scene.BRB
            AudioState.scene = Scene.BRB
            val s = SlateVideoSource(
                this,
                if (preparedVertical) preparedQuality.height else preparedQuality.width,
                if (preparedVertical) preparedQuality.width else preparedQuality.height,
                preparedVertical,
                prefs.studioName,
                prefs.brbTitle,
                prefs.brbSubtitle,
                footer = if (phase != "idle") "Live resumes in a moment" else "Preview: BRB Screen",
                imageUri = prefs.slateImageUri,
                durationSec = 0
            )
            currentSlateSource = s
            runCatching { stream.changeVideoSource(s) }.onFailure { toast("BRB error: ${it.message}") }
            if (phase == "live") phase = "brb"
            sceneBanner.text = "BRB Screen Active — Tap Camera to resume"
            sceneBanner.visibility = View.VISIBLE
            refreshQuickBar()
            return
        }
        if (scene == Scene.INTRO) {
            playIntroOrOutro(isOutro = false, autoAdvance = autoAdvance)
            return
        }
        if (scene == Scene.OUTRO) {
            playIntroOrOutro(isOutro = true, autoAdvance = autoAdvance)
        }
    }

    private fun playIntroOrOutro(isOutro: Boolean, autoAdvance: Boolean): Boolean {
        val key = if (isOutro) "outro" else "intro"
        val label = if (isOutro) "Ending Screen" else "Intro"
        val customUri = prefs.str(key)
        currentScene = if (isOutro) Scene.OUTRO else Scene.INTRO
        AudioState.scene = currentScene
        sceneBanner.visibility = View.VISIBLE
        sceneBanner.text = "$label playing…"
        refreshQuickBar()

        val onDone: () -> Unit = {
            if (autoAdvance) {
                if (isOutro && phase == "outro") stopAll(skipApiNote = false)
                else if (!isOutro && phase == "intro") {
                    phase = "live"
                    applyCameraSource()
                    refreshAllUi()
                }
            } else {
                applyCameraSource()
            }
        }

        if (customUri.isNotEmpty()) {
            val ok = runCatching {
                musicPlayer.setDuckedForMedia(true)
                val src = MediaFileVideoSource(
                    this,
                    Uri.parse(customUri),
                    preparedVertical,
                    monitorLocally = true,
                    onProgress = { pos, dur ->
                        sceneBanner.text = if (dur > 0) "$label  ${pos}s / ${dur}s" else "$label playing…"
                    },
                    onFinished = onDone
                )
                currentMediaSource = src
                currentSlateSource = null
                stream.changeVideoSource(src)
                true
            }.getOrElse {
                AppLog.e("Media", "Custom $key failed, using slate fallback", it)
                musicPlayer.setDuckedForMedia(false)
                false
            }
            if (ok) return true
        }

        if (!prefs.useSlateFallback && isOutro) return false

        val durSec = if (isOutro) prefs.outroSeconds else prefs.introSeconds
        val w = if (preparedVertical) preparedQuality.height else preparedQuality.width
        val h = if (preparedVertical) preparedQuality.width else preparedQuality.height
        val footer = if (isOutro && phase != "idle") "Session duration: ${formatTime(elapsedLiveSec())}" else ""
        val slate = SlateVideoSource(
            this, w, h, preparedVertical,
            prefs.studioName,
            if (isOutro) prefs.outroTitle else prefs.introTitle,
            if (isOutro) prefs.outroSubtitle else prefs.introSubtitle,
            footer = footer,
            imageUri = prefs.slateImageUri,
            durationSec = durSec,
            onProgress = { el, tot ->
                val rem = (tot - el).coerceAtLeast(0)
                sceneBanner.text = "$label  •  ${rem}s left"
            },
            onFinished = onDone
        )
        currentMediaSource = null
        currentSlateSource = slate
        runCatching { stream.changeVideoSource(slate) }.onFailure {
            AppLog.e("Slate", "Failed to show $key slate", it)
            return false
        }
        return true
    }

    // ─── Automated Multi-Platform Broadcast Flow ───

    private fun confirmGoLive() {
        val chosen = (0..2).filter { prefs.isPlatformOn(it) }
        if (chosen.isEmpty()) {
            toast("Select at least one platform (YouTube, Facebook, or Instagram)")
            selectTab(0)
            return
        }
        val missing = chosen.firstOrNull { !isAutoReady(it) && (prefs.streamKey(it).isEmpty() || !prefs.serverUrl(it).startsWith("rtmp")) }
        if (missing != null) {
            toast("${Platform.byIndex(missing).displayName} needs account connection or manual stream key")
            selectTab(3)
            return
        }

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), dp(4)) }
        chosen.forEach { idx ->
            val p = Platform.byIndex(idx)
            val mode = if (isAutoReady(idx)) "FULL AUTO" else "MANUAL KEY"
            val extra = when (idx) {
                1 -> if (prefs.bool("fbUnpublished", false)) " • Test (Unpublished)" else " • Public"
                2 -> if (prefs.bool("igPractice", false)) " • Practice (Only Me)" else " • Public"
                else -> " • ${prefs.visibility(0)}"
            }
            box.addView(StudioUi.label(this, "${p.displayName}  [$mode$extra]", 13f, Palette.GOLD_LIGHT, bold = true))
            box.addView(StudioUi.label(this, "Title: ${prefs.sharedTitle(idx).ifEmpty { "Live Session" }}", 12f, Palette.CREAM).apply {
                setPadding(0, 0, 0, dp(8))
            })
        }
        val phoneInfo = when {
            prefs.phoneUrl.isEmpty() -> "Camera: Tablet built-in camera + mic"
            AudioState.isPhoneReceivingAudio() -> "Camera: iPhone connected ✓ • Sound arriving ✓"
            AudioState.phoneConnected -> "Camera: iPhone connected ✓ • Waiting for voice/sound"
            else -> "⚠ Camera: iPhone not reachable yet!"
        }
        box.addView(StudioUi.label(this, "$phoneInfo\nAudio Mode: ${prefs.audioMode.label}\nQuality: ${preparedQuality.label} • ${if (preparedVertical) "Vertical 9:16" else "Horizontal 16:9"}", 11f, Palette.MUTED))
        if (chosen.contains(2) && !preparedVertical) {
            box.addView(StudioUi.label(this, "\n⚠ Instagram looks best in Vertical 9:16.", 11f, Palette.WARN))
        }

        AlertDialog.Builder(this)
            .setTitle("Ready to Go Live?")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("GO LIVE NOW") { _, _ ->
                if (phase == "idle") {
                    active = chosen
                    prepareAndStart()
                }
            }
            .setNeutralButton("Preview Demo") { _, _ -> demo(chosen.first()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun prepareAndStart() {
        phase = "preparing"
        fbTargetUrl = null
        igTargetUrl = null
        apiStates.fill("")
        connStates.fill("off")
        viewers.fill(0)
        bitrates.fill(0L)
        refreshAllUi()
        AppLog.i("Live", "Preparing ${active.joinToString { Platform.byIndex(it).shortName }}")

        // Step 1: Prepare YouTube if auto-ready (and no scheduled broadcast pending)
        if (0 in active && prefs.isYouTubeAutoReady() && prefs.scheduledYtBroadcastId.isEmpty()) {
            apiStates[0] = "Creating broadcast…"
            refreshAllUi()
            requestYouTubeToken { token ->
                if (token == null) {
                    abortPrepare("YouTube sign-in cancelled or failed.")
                    return@requestYouTubeToken
                }
                Thread {
                    try {
                        val thumb = YouTubeApi.encodeThumbnail(this, prefs.sharedThumb(0))
                        val startIso = Instant.ofEpochMilli(System.currentTimeMillis() + 5_000L).toString()
                        val res = YouTubeApi.createAndBind(
                            token = token,
                            title = prefs.sharedTitle(0).ifEmpty { "Live Session" },
                            description = prefs.str("desc"),
                            scheduledIso = startIso,
                            privacy = prefs.visibility(0),
                            streamKey = prefs.streamKey(0),
                            thumbJpeg = thumb
                        )
                        main.post {
                            prefs.activeYtBroadcastId = res.broadcastId
                            apiStates[0] = "Broadcast ready"
                            AppLog.i("YT", res.message)
                            prepareMetaPlatforms()
                        }
                    } catch (e: Exception) {
                        AppLog.e("YT", "Create broadcast failed", e)
                        main.post { abortPrepare("YouTube failed: ${e.message}") }
                    }
                }.start()
            }
            return
        } else if (0 in active && prefs.scheduledYtBroadcastId.isNotEmpty()) {
            prefs.activeYtBroadcastId = prefs.scheduledYtBroadcastId
            apiStates[0] = "Scheduled ready"
        }

        prepareMetaPlatforms()
    }

    private fun prepareMetaPlatforms() {
        val needFb = 1 in active && prefs.isFacebookAutoReady()
        val needIg = 2 in active && prefs.isInstagramAutoReady()
        if (!needFb && !needIg) {
            startStreamingNow()
            return
        }
        Thread {
            try {
                if (needFb) {
                    if (prefs.scheduledFbLiveId.isNotEmpty() && prefs.scheduledFbStreamUrl.isNotEmpty()) {
                        fbTargetUrl = prefs.scheduledFbStreamUrl
                        prefs.activeFbLiveId = prefs.scheduledFbLiveId
                        main.post { apiStates[1] = "Scheduled ready"; refreshAllUi() }
                    } else {
                        main.post { apiStates[1] = "Creating live…"; refreshAllUi() }
                        val res = MetaApi.createFacebookLive(
                            pageId = prefs.str("fbPage"),
                            pageToken = prefs.str("fbToken"),
                            title = prefs.sharedTitle(1).ifEmpty { "Live Session" },
                            description = prefs.str("desc"),
                            unpublished = prefs.bool("fbUnpublished", false)
                        )
                        fbTargetUrl = res.streamUrl
                        prefs.activeFbLiveId = res.id
                        // Upload thumbnail if chosen (non-fatal)
                        runCatching {
                            val jpeg = YouTubeApi.encodeThumbnail(this, prefs.sharedThumb(1))
                            if (jpeg != null) MetaApi.uploadFacebookThumbnail(res.id, prefs.str("fbToken"), jpeg)
                        }.onFailure { AppLog.w("FB", "Thumbnail skipped: ${it.message}") }
                        AppLog.i("FB", "Created live video ${res.id} (${res.status})")
                        main.post { apiStates[1] = "Ready (${res.status})"; refreshAllUi() }
                    }
                }

                if (needIg) {
                    main.post { apiStates[2] = "Creating IG live…"; refreshAllUi() }
                    val res = MetaApi.createInstagramLive(
                        igUserId = prefs.str("igUserId"),
                        token = prefs.igToken(),
                        title = prefs.sharedTitle(2).ifEmpty { "Live Session" },
                        isPractice = prefs.bool("igPractice", false)
                    )
                    igTargetUrl = res.streamUrl
                    prefs.activeIgLiveId = res.id
                    AppLog.i("IG", "Created Instagram live ${res.id} (${res.status})")
                    main.post { apiStates[2] = "Waiting for feed…"; refreshAllUi() }
                }

                main.post { startStreamingNow() }
            } catch (e: Exception) {
                AppLog.e("Meta", "Pre-live setup failed", e)
                main.post { abortPrepare("Meta setup failed: ${e.message}") }
            }
        }.start()
    }

    private fun abortPrepare(reason: String) {
        phase = "idle"
        // Clean up any half-created broadcasts so we don't leak orphans
        cleanupOrphanIdsSilently()
        refreshAllUi()
        AlertDialog.Builder(this).setTitle("Not started").setMessage(reason).setPositiveButton("OK", null).show()
    }

    private fun startStreamingNow() {
        demo(-1)
        introRestarted = false
        audioAlertShown = false
        liveSinceMs = SystemClock.elapsedRealtime()
        phase = "intro"
        LiveService.start(this, "Starting broadcast…")

        // Play Intro MP4 or built-in Obsidian & Gold Intro Slate
        val introStarted = playIntroOrOutro(isOutro = false, autoAdvance = true)
        if (!introStarted) {
            phase = "live"
            applyCameraSource()
        }

        // Start optional local backup MP4 recording
        if (prefs.recordLocally) startLocalRecording()

        // Connect all active RTMP streams
        active.forEach { idx ->
            val target = when (idx) {
                1 -> fbTargetUrl ?: (prefs.serverUrl(1).trimEnd('/') + "/" + prefs.streamKey(1))
                2 -> igTargetUrl ?: (prefs.serverUrl(2).trimEnd('/') + "/" + prefs.streamKey(2))
                else -> prefs.serverUrl(0).trimEnd('/') + "/" + prefs.streamKey(0)
            }
            connStates[idx] = "connecting"
            stream.getStreamClient(MultiType.RTMP, idx).setReTries(10)
            stream.startStream(MultiType.RTMP, idx, target)
            AppLog.i("RTMP", "Connecting ${Platform.byIndex(idx).displayName}")
        }

        // Automatically watch Instagram feed readiness & call status=started!
        if (2 in active && prefs.activeIgLiveId.isNotEmpty()) {
            watchAndStartInstagram(prefs.activeIgLiveId, prefs.igToken())
        } else if (2 in active) {
            AlertDialog.Builder(this)
                .setTitle("Manual Instagram Step")
                .setMessage("Instagram is using a manual stream key. Open Instagram Live Producer to press Go Live (or connect your Meta token in Accounts for full automation).")
                .setPositiveButton("OPEN INSTAGRAM") { _, _ -> openSiteInSplit(Platform.INSTAGRAM.siteUrl) }
                .setNegativeButton("Got it", null)
                .show()
        }

        refreshAllUi()
    }

    /** Polls Instagram ingest_is_ready_to_start and automatically flips broadcast to LIVE! */
    private fun watchAndStartInstagram(liveId: String, token: String) {
        if (igStartJobActive) return
        igStartJobActive = true
        Thread {
            try {
                for (attempt in 1..30) {
                    if (phase == "idle" || phase == "stopping") return@Thread
                    Thread.sleep(2_000L)
                    val st = runCatching { MetaApi.getInstagramLiveStatus(liveId, token) }.getOrNull() ?: continue
                    main.post { apiStates[2] = if (st.readyToStart) "Starting live…" else "Buffering (${st.liveStatus})" }
                    if (st.readyToStart) {
                        MetaApi.startInstagramLive(liveId, token)
                        AppLog.i("IG", "Instagram Live auto-started! ($liveId)")
                        main.post {
                            apiStates[2] = "LIVE ON IG ✓"
                            toast("Instagram Live is now LIVE automatically!")
                            refreshAllUi()
                        }
                        return@Thread
                    }
                    if (st.liveStatus.equals("STARTED", true) || st.liveStatus.equals("LIVE", true)) {
                        main.post { apiStates[2] = "LIVE ON IG ✓"; refreshAllUi() }
                        return@Thread
                    }
                }
                AppLog.w("IG", "Instagram feed did not report ready within 60s")
                main.post {
                    apiStates[2] = "Check IG status"
                    toast("Instagram didn't report ready yet — check Accounts or IG app")
                }
            } catch (e: Exception) {
                AppLog.e("IG", "Auto-start failed", e)
                main.post { apiStates[2] = "Auto-start error: ${e.message?.take(40)}" }
            } finally {
                igStartJobActive = false
            }
        }.start()
    }

    private fun pollLiveApiStatuses() {
        val ytId = prefs.activeYtBroadcastId
        val fbId = prefs.activeFbLiveId
        val igId = prefs.activeIgLiveId
        val ytTok = cachedYtToken
        val fbTok = prefs.str("fbToken")
        val igTok = prefs.igToken()

        Thread {
            if (0 in active && ytId.isNotEmpty() && !ytTok.isNullOrEmpty()) {
                runCatching { YouTubeApi.getBroadcastStatus(ytTok, ytId) }.onSuccess { st ->
                    main.post { apiStates[0] = st.lifeCycleStatus; viewers[0] = st.viewers }
                }
            }
            if (1 in active && fbId.isNotEmpty() && fbTok.isNotEmpty()) {
                runCatching { MetaApi.getFacebookLiveStatus(fbId, fbTok) }.onSuccess { st ->
                    main.post { apiStates[1] = st.status; viewers[1] = st.viewers }
                }
            }
            if (2 in active && igId.isNotEmpty() && igTok.isNotEmpty()) {
                runCatching { MetaApi.getInstagramLiveStatus(igId, igTok) }.onSuccess { st ->
                    main.post { apiStates[2] = st.liveStatus; viewers[2] = st.viewers }
                }
            }
        }.start()
    }

    // ─── Ending Screen & Exit Summary Flow ───

    private fun confirmEndLive() {
        AlertDialog.Builder(this)
            .setTitle("End this live broadcast?")
            .setMessage("Your ending screen will play cleanly for viewers, then all connected platforms will be ended automatically.")
            .setPositiveButton("PLAY ENDING & STOP") { _, _ -> endWithOutro() }
            .setNeutralButton("Stop Immediately") { _, _ -> stopAll(skipApiNote = false) }
            .setNegativeButton("Keep Live", null)
            .show()
    }

    private fun endWithOutro() {
        if (phase == "idle" || phase == "stopping") return
        phase = "outro"
        AppLog.i("Live", "Transitioning to Ending Screen")
        if (!playIntroOrOutro(isOutro = true, autoAdvance = true)) {
            stopAll(skipApiNote = false)
        } else {
            refreshAllUi()
        }
    }

    private fun stopAll(skipApiNote: Boolean) {
        if (phase == "idle" || phase == "stopping") return
        val sessionSecs = elapsedLiveSec()
        val prevActive = active.toList()
        val ytId = prefs.activeYtBroadcastId
        val fbId = prefs.activeFbLiveId
        val igId = prefs.activeIgLiveId
        val ytTok = cachedYtToken
        val fbTok = prefs.str("fbToken")
        val igTok = prefs.igToken()

        phase = "stopping"
        refreshAllUi()
        AppLog.i("Live", "Stopping broadcast (duration ${formatTime(sessionSecs)})")

        // Stop local recording gracefully
        val recPath = if (isRecordingLocal) {
            runCatching { stream.stopRecord() }
            isRecordingLocal = false
            lastRecordingPath
        } else null

        // Reset music ducking
        musicPlayer.setDuckedForMedia(false)

        // End remote broadcasts on background threads and gather report
        val reportResults = mutableListOf<Pair<Platform, String>>()
        val remaining = AtomicInteger(0)
        var rtmpStopped = false
        fun finalizeUi() {
            main.post {
                if (remaining.get() > 0 || !rtmpStopped) return@post
                if (!skipApiNote) {
                    showExitSummary(LiveEndReport(sessionSecs, synchronized(reportResults) { reportResults.sortedBy { it.first.index } }, recPath))
                }
            }
        }

        if (0 in prevActive) {
            if (ytId.isNotEmpty() && !ytTok.isNullOrEmpty()) {
                remaining.incrementAndGet()
                Thread {
                    val msg = runCatching {
                        YouTubeApi.transition(ytTok, ytId, "complete")
                        prefs.activeYtBroadcastId = ""
                        prefs.scheduledYtBroadcastId = ""
                        prefs.scheduledYtTime = 0L
                        "Ended cleanly on YouTube ✓"
                    }.getOrElse {
                        // YouTube enableAutoStop may already have completed it
                        prefs.activeYtBroadcastId = ""
                        prefs.scheduledYtBroadcastId = ""
                        "Auto-stop active (${it.message?.take(48) ?: "finished"})"
                    }
                    synchronized(reportResults) { reportResults.add(Platform.YOUTUBE to msg) }
                    remaining.decrementAndGet(); finalizeUi()
                }.start()
            } else {
                prefs.activeYtBroadcastId = ""; prefs.scheduledYtBroadcastId = ""
                reportResults.add(Platform.YOUTUBE to "Disconnected (check YouTube Studio if manual)")
            }
        }

        if (1 in prevActive) {
            if (fbId.isNotEmpty() && fbTok.isNotEmpty()) {
                remaining.incrementAndGet()
                Thread {
                    val msg = runCatching {
                        MetaApi.endFacebookLive(fbId, fbTok)
                        prefs.activeFbLiveId = ""
                        prefs.scheduledFbLiveId = ""
                        prefs.scheduledFbStreamUrl = ""
                        "Ended cleanly on Facebook ✓"
                    }.getOrElse { "End check needed: ${it.message?.take(60)}" }
                    synchronized(reportResults) { reportResults.add(Platform.FACEBOOK to msg) }
                    remaining.decrementAndGet(); finalizeUi()
                }.start()
            } else {
                reportResults.add(Platform.FACEBOOK to "Disconnected (manual stream key)")
            }
        }

        if (2 in prevActive) {
            if (igId.isNotEmpty() && igTok.isNotEmpty()) {
                remaining.incrementAndGet()
                Thread {
                    val msg = runCatching {
                        MetaApi.endInstagramLive(igId, igTok)
                        prefs.activeIgLiveId = ""
                        "Ended cleanly on Instagram ✓"
                    }.getOrElse { "End check needed: ${it.message?.take(60)}" }
                    synchronized(reportResults) { reportResults.add(Platform.INSTAGRAM to msg) }
                    remaining.decrementAndGet(); finalizeUi()
                }.start()
            } else {
                reportResults.add(Platform.INSTAGRAM to "Disconnected — please tap End on Instagram")
            }
        }

        // Disconnect all RTMP clients first, then guarantee encoder stops cleanly
        prevActive.forEach {
            runCatching { stream.stopStream(MultiType.RTMP, it) }
            connStates[it] = "off"
            apiStates[it] = ""
            viewers[it] = 0
            bitrates[it] = 0L
        }

        main.postDelayed({
            runCatching {
                prevActive.firstOrNull()?.let { stream.stopStream(MultiType.RTMP, it) }
                if (stream.isStreaming) stream.stopStream()
            }
            LiveService.stop(this)
            active = emptyList()
            fbTargetUrl = null
            igTargetUrl = null
            liveSinceMs = 0L
            phase = "idle"
            applyCameraSource()
            refreshAllUi()
            rtmpStopped = true
            finalizeUi()
        }, 900L)
    }

    private fun showExitSummary(report: LiveEndReport) {
        exitSummaryOverlay.removeAllViews()
        val card = StudioUi.card(this, Palette.CARD, Palette.GOLD, 24).apply {
            layoutParams = FrameLayout.LayoutParams(dp(460).coerceAtMost(resources.displayMetrics.widthPixels - dp(40)), -2, Gravity.CENTER)
        }
        card.addView(StudioUi.label(this, "✦ SESSION COMPLETE", 12f, Palette.GOLD, bold = true).apply {
            letterSpacing = 0.16f
            gravity = Gravity.CENTER
        })
        card.addView(StudioUi.label(this, "Namaste • Broadcast Ended", 22f, Palette.CREAM, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
        })
        card.addView(StudioUi.label(this, "Total live duration: ${formatTime(report.durationSec)}", 14f, Palette.GOLD_LIGHT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(14))
        })
        report.platformResults.forEach { (platform, msg) ->
            val ok = msg.contains("✓")
            card.addView(StudioUi.row(this).apply {
                background = StudioUi.rounded(if (ok) Palette.LIVE_BG else Palette.WARN_BG, 10, if (ok) Palette.LIVE else Palette.WARN, 1, this@MainActivity)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                addView(StudioUi.label(this@MainActivity, platform.displayName, 13f, Palette.CREAM, bold = true), LinearLayout.LayoutParams(dp(90), -2))
                addView(StudioUi.label(this@MainActivity, msg, 12f, if (ok) Palette.LIVE else Palette.GOLD_LIGHT), LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        if (report.recordingPath != null) {
            card.addView(StudioUi.label(this, "Backup MP4 saved:\n${report.recordingPath}", 11f, Palette.MUTED).apply {
                setPadding(0, dp(6), 0, dp(10))
            })
        }
        card.addView(StudioUi.row(this).apply {
            setPadding(0, dp(12), 0, 0)
            addView(StudioUi.button(this@MainActivity, "Back to Studio", primary = true, heightDp = 46) {
                exitSummaryOverlay.visibility = View.GONE
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) } })
            addView(StudioUi.button(this@MainActivity, "Exit App", heightDp = 46) {
                musicPlayer.pause()
                finish()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        exitSummaryOverlay.addView(card)
        exitSummaryOverlay.visibility = View.VISIBLE
    }

    private fun checkOrphanBroadcasts() {
        val fbId = prefs.activeFbLiveId
        val igId = prefs.activeIgLiveId
        val ytId = prefs.activeYtBroadcastId
        if (fbId.isEmpty() && igId.isEmpty() && ytId.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Previous broadcast detected")
            .setMessage("The last session closed before ending cleanly. End previous active live broadcasts now?")
            .setPositiveButton("END NOW") { _, _ ->
                Thread {
                    if (fbId.isNotEmpty() && prefs.str("fbToken").isNotEmpty()) {
                        runCatching { MetaApi.endFacebookLive(fbId, prefs.str("fbToken")) }
                    }
                    if (igId.isNotEmpty() && prefs.igToken().isNotEmpty()) {
                        runCatching { MetaApi.endInstagramLive(igId, prefs.igToken()) }
                    }
                    prefs.activeFbLiveId = ""
                    prefs.activeIgLiveId = ""
                    prefs.activeYtBroadcastId = ""
                    main.post { toast("Cleanup complete"); refreshAllUi() }
                }.start()
            }
            .setNegativeButton("Ignore") { _, _ ->
                prefs.activeFbLiveId = ""; prefs.activeIgLiveId = ""; prefs.activeYtBroadcastId = ""
            }.show()
    }

    private fun cleanupOrphanIdsSilently() {
        val fbId = prefs.activeFbLiveId
        val igId = prefs.activeIgLiveId
        prefs.activeFbLiveId = ""; prefs.activeIgLiveId = ""; prefs.activeYtBroadcastId = ""
        Thread {
            if (fbId.isNotEmpty() && prefs.str("fbToken").isNotEmpty()) {
                runCatching { MetaApi.endFacebookLive(fbId, prefs.str("fbToken")) }
            }
            if (igId.isNotEmpty() && prefs.igToken().isNotEmpty()) {
                runCatching { MetaApi.endInstagramLive(igId, prefs.igToken()) }
            }
        }.start()
    }

    // ─── Local Backup Recording ───

    private fun toggleRecordButton() {
        if (phase == "idle") {
            prefs.recordLocally = !prefs.recordLocally
            toast(if (prefs.recordLocally) "Will record backup MP4 when going live" else "Auto backup recording off")
            refreshQuickBar()
            return
        }
        if (isRecordingLocal) {
            runCatching { stream.stopRecord() }
            isRecordingLocal = false
            toast("Backup recording saved")
        } else {
            startLocalRecording()
        }
        refreshQuickBar()
    }

    private fun startLocalRecording() {
        val dir = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "MyLive").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "MyLive_$stamp.mp4")
        runCatching {
            stream.startRecord(file.absolutePath, null, RecordController.Listener { st ->
                main.post {
                    isRecordingLocal = st == RecordController.Status.STARTED || st == RecordController.Status.RECORDING || st == RecordController.Status.RESUMED
                    refreshQuickBar()
                }
            })
            lastRecordingPath = file.absolutePath
            isRecordingLocal = true
            AppLog.i("Rec", "Recording to ${file.name}")
        }.onFailure {
            AppLog.e("Rec", "Local record failed", it)
            toast("Recording unavailable: ${it.message}")
        }
    }

    // ─── RootEncoder RTMP ConnectChecker ───

    private fun checker(i: Int) = object : ConnectChecker {
        override fun onConnectionStarted(url: String) {
            main.post { if (phase != "idle") { connStates[i] = "connecting"; refreshAllUi() } }
        }

        override fun onConnectionSuccess() {
            main.post {
                if (phase == "idle") return@post
                connStates[i] = "LIVE"
                AppLog.i("RTMP", "${Platform.byIndex(i).displayName} connected!")
                // Restart intro once on first platform connect so viewers don't miss frame 0
                if (phase == "intro" && !introRestarted) {
                    introRestarted = true
                    currentMediaSource?.restart()
                    currentSlateSource?.restart()
                }
                refreshAllUi()
            }
        }

        override fun onConnectionFailed(reason: String) {
            main.post {
                if (phase == "idle" || phase == "stopping") return@post
                val retrying = stream.getStreamClient(MultiType.RTMP, i).reTry(4_000L, reason)
                connStates[i] = if (retrying) "reconnecting" else "failed: ${reason.take(40)}"
                AppLog.w("RTMP", "${Platform.byIndex(i).displayName} failed ($reason) retry=$retrying")
                refreshAllUi()
            }
        }

        override fun onDisconnect() {
            main.post { connStates[i] = "off"; bitrates[i] = 0L; refreshAllUi() }
        }

        override fun onAuthError() {
            main.post { connStates[i] = "failed: wrong key"; AppLog.e("RTMP", "${Platform.byIndex(i).displayName} auth error"); refreshAllUi() }
        }

        override fun onAuthSuccess() {}

        override fun onNewBitrate(bitrate: Long) {
            main.post {
                bitrates[i] = bitrate
                if (phase != "idle" && connStates[i].startsWith("LIVE")) {
                    connStates[i] = if (bitrate < 1_500_000L) "LIVE (weak)" else "LIVE"
                }
            }
        }
    }

    // ─── Account Setup Dialogs (YouTube / Facebook / Instagram) ───

    private fun requestYouTubeToken(callback: (String?) -> Unit) {
        val cached = cachedYtToken
        if (!cached.isNullOrEmpty() && SystemClock.elapsedRealtime() - cachedYtTokenMs < 40 * 60_000L) {
            callback(cached)
            return
        }
        ytTokenAction = callback
        val req = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(YT_SCOPE))).build()
        Identity.getAuthorizationClient(this).authorize(req)
            .addOnSuccessListener { res ->
                if (res.hasResolution() && res.pendingIntent != null) {
                    runCatching {
                        startIntentSenderForResult(res.pendingIntent!!.intentSender, REQ_YT_AUTH, null, 0, 0, 0)
                    }.onFailure {
                        ytTokenAction = null
                        toast("Sign-in window error: ${it.message}")
                        callback(null)
                    }
                } else {
                    cachedYtToken = res.accessToken
                    cachedYtTokenMs = SystemClock.elapsedRealtime()
                    ytTokenAction = null
                    callback(res.accessToken)
                }
            }
            .addOnFailureListener {
                ytTokenAction = null
                AlertDialog.Builder(this)
                    .setTitle("YouTube sign-in not configured")
                    .setMessage("Error: ${it.message}\n\nTap Google Cloud OAuth Setup (SHA-1) to link this APK once.")
                    .setPositiveButton("Show Setup") { _, _ -> showYouTubeSetupHelp() }
                    .setNegativeButton("Close", null)
                    .show()
                callback(null)
            }
    }

    private fun connectYouTubeAuto() {
        toast("Opening Google Sign-In…")
        requestYouTubeToken { token ->
            if (token == null) return@requestYouTubeToken
            Thread {
                try {
                    val channel = YouTubeApi.getChannelTitle(token)
                    val streams = YouTubeApi.listStreams(token)
                    val chosen = streams.firstOrNull { it.streamName == prefs.streamKey(0) }
                        ?: streams.firstOrNull()
                        ?: YouTubeApi.createPersistentStream(token, "My Live Studio Stream")
                    prefs.putStr("ytChannel", channel)
                    prefs.putStr(prefs.urlKey(0), chosen.ingestionAddress)
                    prefs.putStr("key0", chosen.streamName)
                    prefs.putBool("ytConnected", true)
                    prefs.setPlatformOn(0, true)
                    AppLog.i("YT", "Connected channel '$channel', stream '${chosen.title}'")
                    main.post {
                        toast("YouTube connected: $channel!")
                        refreshAllUi()
                    }
                } catch (e: Exception) {
                    AppLog.e("YT", "Auto-connect failed", e)
                    main.post { msgDialog("YouTube setup error", e.message ?: "Unknown error") }
                }
            }.start()
        }
    }

    private fun connectMetaDialog() {
        val input = EditText(this).apply {
            hint = "Paste Meta User or Page Access Token"
            setTextColor(Palette.CREAM)
            setHintTextColor(0x80F5E6B8.toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(StudioUi.label(this@MainActivity, "One token automatically discovers your Facebook Page AND linked Instagram Business/Creator account!", 12f, Palette.MUTED).apply { setPadding(0, 0, 0, dp(8)) })
            addView(input)
            addView(CheckBox(this@MainActivity).apply {
                text = "Show token"; setTextColor(Palette.CREAM)
                setOnCheckedChangeListener { _, on -> input.transformationMethod = if (on) null else PasswordTransformationMethod.getInstance() }
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Connect Facebook & Instagram")
            .setView(box)
            .setPositiveButton("DETECT ACCOUNTS") { _, _ ->
                val tok = input.text.toString().trim()
                if (tok.length < 20) { toast("Paste a valid Meta access token"); return@setPositiveButton }
                toast("Detecting Facebook Pages & Instagram…")
                Thread {
                    try {
                        val pages = MetaApi.fetchPagesAndInstagram(tok)
                        val perms = MetaApi.inspectPermissions(tok)
                        main.post {
                            if (pages.isEmpty()) {
                                msgDialog("No Pages found", "Make sure your token has pages_show_list and you manage a Facebook Page.")
                            } else if (pages.size == 1) {
                                saveMetaPage(pages.first(), tok, perms)
                            } else {
                                val labels = pages.map { p -> p.pageName + if (p.igUsername.isNotEmpty()) " (+ @${p.igUsername})" else "" }.toTypedArray()
                                AlertDialog.Builder(this).setTitle("Choose your Facebook Page").setItems(labels) { _, n ->
                                    saveMetaPage(pages[n], tok, perms)
                                }.show()
                            }
                        }
                    } catch (e: Exception) {
                        AppLog.e("Meta", "Discovery failed", e)
                        main.post { msgDialog("Meta connection error", e.message ?: "Unknown error") }
                    }
                }.start()
            }
            .setNeutralButton("Open Graph Explorer") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developers.facebook.com/tools/explorer/")))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveMetaPage(page: MetaPage, userToken: String, perms: List<String>) {
        prefs.putStr("fbUserToken", userToken)
        prefs.putStr("fbPage", page.pageId)
        prefs.putStr("fbPageName", page.pageName)
        prefs.putStr("fbToken", page.pageToken)
        prefs.setPlatformOn(1, true)
        if (page.igUserId.isNotEmpty()) {
            prefs.putStr("igUserId", page.igUserId)
            prefs.putStr("igUsername", page.igUsername)
            prefs.putStr("igToken", userToken)
            prefs.setPlatformOn(2, true)
        }
        AppLog.i("Meta", "Saved FB=${page.pageName}, IG=@${page.igUsername.ifEmpty { "none" }}")
        val missingPerms = listOf("pages_manage_posts", "instagram_basic", "instagram_content_publish").filter { perms.isNotEmpty() && it !in perms }
        val summary = buildString {
            append("Facebook Page: ${page.pageName} ✓\n")
            if (page.igUserId.isNotEmpty()) append("Instagram Account: @${page.igUsername} ✓\n")
            else append("Instagram: No Professional account linked to this Page.\n")
            if (missingPerms.isNotEmpty()) append("\nMissing permissions: ${missingPerms.joinToString(", ")}")
        }
        msgDialog("Meta Connected", summary)
        refreshAllUi()
    }

    private fun exchangeMetaTokenDialog() {
        fun field(hint: String, secret: Boolean = false) = EditText(this).apply {
            this.hint = hint
            setTextColor(Palette.CREAM)
            setHintTextColor(0x80F5E6B8.toInt())
            if (secret) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val appId = field("Meta App ID")
        val appSecret = field("Meta App Secret", true)
        val shortTok = field("Short-lived User Token", true).apply { setText(prefs.str("fbUserToken")) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), dp(4))
            addView(appId); addView(appSecret); addView(shortTok)
        }
        AlertDialog.Builder(this)
            .setTitle("Create Never-Expiring Page Token")
            .setView(box)
            .setPositiveButton("EXCHANGE") { _, _ ->
                val id = appId.text.toString().trim()
                val sec = appSecret.text.toString().trim()
                val st = shortTok.text.toString().trim()
                if (id.isEmpty() || sec.isEmpty() || st.isEmpty()) { toast("Fill all three fields"); return@setPositiveButton }
                Thread {
                    try {
                        val longTok = MetaApi.exchangeLongLivedToken(id, sec, st)
                        val pages = MetaApi.fetchPagesAndInstagram(longTok)
                        val match = pages.firstOrNull { it.pageId == prefs.str("fbPage") } ?: pages.first()
                        main.post { saveMetaPage(match, longTok, emptyList()) }
                    } catch (e: Exception) {
                        main.post { msgDialog("Exchange failed", e.message ?: "Unknown error") }
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun editInstagramManualApi() {
        fun field(v: String, hint: String, secret: Boolean = false) = EditText(this).apply {
            setText(v); this.hint = hint; setTextColor(Palette.CREAM); setHintTextColor(0x80F5E6B8.toInt())
            if (secret) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val igId = field(prefs.str("igUserId"), "Instagram User ID (numeric)")
        val igTok = field("", if (prefs.igToken().isEmpty()) "Access Token (instagram_content_publish)" else "New token (blank = keep saved)", true)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), dp(4))
            addView(igId); addView(igTok)
        }
        AlertDialog.Builder(this)
            .setTitle("Instagram Live API")
            .setView(box)
            .setPositiveButton("SAVE") { _, _ ->
                val id = igId.text.toString().trim()
                val tok = igTok.text.toString().trim().ifEmpty { prefs.igToken() }
                if (id.isEmpty() || tok.isEmpty()) { toast("Both ID and Token are required"); return@setPositiveButton }
                prefs.putStr("igUserId", id)
                prefs.putStr("igToken", tok)
                prefs.setPlatformOn(2, true)
                toast("Instagram API saved!")
                refreshAllUi()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openSchedulePicker() {
        val c = Calendar.getInstance()
        c.add(Calendar.MINUTE, 15)
        DatePickerDialog(this, { _, y, m, d ->
            TimePickerDialog(this, { _, h, min ->
                c.set(y, m, d, h, min, 0)
                c.set(Calendar.MILLISECOND, 0)
                if (c.timeInMillis <= System.currentTimeMillis() + 60_000L) {
                    toast("Pick a time at least 2 minutes in the future")
                } else {
                    showScheduleTargets(c.timeInMillis)
                }
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), false).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun showScheduleTargets(epochMs: Long) {
        val opts = arrayOf("YouTube (Auto API)", "Facebook Page (Auto API)", "Both YouTube + Facebook", "Add Calendar Reminder")
        AlertDialog.Builder(this).setTitle("Schedule broadcast").setItems(opts) { _, n ->
            if (n == 3) {
                runCatching {
                    startActivity(
                        Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                            .putExtra("title", "Live: ${prefs.sharedTitle(-1).ifEmpty { "My Live Session" }}")
                            .putExtra("beginTime", epochMs)
                    )
                }.onFailure { toast("No calendar app found") }
                return@setItems
            }
            if (n == 0 || n == 2) scheduleYouTube(epochMs)
            if (n == 1 || n == 2) scheduleFacebook(epochMs)
        }.show()
    }

    private fun scheduleYouTube(epochMs: Long) {
        if (!prefs.isYouTubeAutoReady()) { toast("Connect YouTube first in Accounts tab"); return }
        requestYouTubeToken { token ->
            if (token == null) return@requestYouTubeToken
            toast("Scheduling on YouTube…")
            Thread {
                try {
                    val thumb = YouTubeApi.encodeThumbnail(this, prefs.sharedThumb(0))
                    val res = YouTubeApi.createAndBind(
                        token,
                        prefs.sharedTitle(0).ifEmpty { "Live Session" },
                        prefs.str("desc"),
                        Instant.ofEpochMilli(epochMs).toString(),
                        prefs.visibility(0),
                        prefs.streamKey(0),
                        thumb
                    )
                    prefs.scheduledYtBroadcastId = res.broadcastId
                    prefs.scheduledYtTime = epochMs
                    AppLog.i("YT", "Scheduled broadcast ${res.broadcastId}")
                    main.post { toast("Scheduled on YouTube ✓"); refreshAllUi() }
                } catch (e: Exception) {
                    main.post { msgDialog("YouTube schedule error", e.message ?: "Failed") }
                }
            }.start()
        }
    }

    private fun scheduleFacebook(epochMs: Long) {
        if (!prefs.isFacebookAutoReady()) { toast("Connect Facebook Page first in Accounts tab"); return }
        toast("Scheduling on Facebook…")
        Thread {
            try {
                val res = MetaApi.scheduleFacebookLive(
                    prefs.str("fbPage"),
                    prefs.str("fbToken"),
                    prefs.sharedTitle(1).ifEmpty { "Live Session" },
                    prefs.str("desc"),
                    epochMs / 1000L
                )
                prefs.scheduledFbLiveId = res.id
                prefs.scheduledFbStreamUrl = res.streamUrl
                prefs.scheduledFbTime = epochMs
                runCatching {
                    val jpeg = YouTubeApi.encodeThumbnail(this, prefs.sharedThumb(1))
                    if (jpeg != null) MetaApi.uploadFacebookThumbnail(res.id, prefs.str("fbToken"), jpeg)
                }
                AppLog.i("FB", "Scheduled live ${res.id}")
                main.post { toast("Scheduled on Facebook ✓"); refreshAllUi() }
            } catch (e: Exception) {
                main.post { msgDialog("Facebook schedule error", e.message ?: "Failed") }
            }
        }.start()
    }

    private fun cancelScheduledDialog() {
        val ytId = prefs.scheduledYtBroadcastId
        val fbId = prefs.scheduledFbLiveId
        AlertDialog.Builder(this)
            .setTitle("Cancel scheduled broadcasts?")
            .setPositiveButton("CANCEL THEM") { _, _ ->
                if (ytId.isNotEmpty()) {
                    requestYouTubeToken { tok ->
                        if (tok != null) Thread { runCatching { YouTubeApi.deleteBroadcast(tok, ytId) } }.start()
                    }
                }
                if (fbId.isNotEmpty() && prefs.str("fbToken").isNotEmpty()) {
                    Thread { runCatching { MetaApi.endFacebookLive(fbId, prefs.str("fbToken")) } }.start()
                }
                prefs.scheduledYtBroadcastId = ""; prefs.scheduledYtTime = 0L
                prefs.scheduledFbLiveId = ""; prefs.scheduledFbStreamUrl = ""; prefs.scheduledFbTime = 0L
                toast("Scheduled broadcasts cleared")
                refreshAllUi()
            }
            .setNegativeButton("Keep", null)
            .show()
    }

    // ─── Platform Details & Manual Keys ───

    private fun editPlatformDetails(idx: Int) {
        val name = if (idx < 0) "All platforms" else Platform.byIndex(idx).displayName
        val items = mutableListOf("Set title", "Choose thumbnail", "Preview look")
        if (idx >= 0) items.addAll(listOf("Audience: ${prefs.visibility(idx)}", "Use shared title & thumbnail", "Open $name page"))
        AlertDialog.Builder(this).setTitle("$name details").setItems(items.toTypedArray()) { _, n ->
            when (n) {
                0 -> askText("$name title", 0, prefs.sharedTitle(idx)) { t ->
                    if (idx < 0) {
                        prefs.putStr("title", t)
                        for (i in 0..2) prefs.remove("title$i")
                    } else prefs.putStr("title$idx", t)
                    refreshAllUi()
                }
                1 -> pickDocument(if (idx < 0) REQ_THUMB_SHARED else REQ_THUMB_YT + idx, "image/*")
                2 -> demo(if (idx < 0) 0 else idx)
                3 -> {
                    val opts = when (idx) {
                        0 -> arrayOf("Public", "Unlisted", "Private")
                        1 -> arrayOf("Public", "Test (Unpublished)")
                        else -> arrayOf("Public", "Practice (Only me)")
                    }
                    AlertDialog.Builder(this).setTitle("$name audience").setItems(opts) { _, k ->
                        val v = opts[k]
                        prefs.putStr("vis$idx", v)
                        if (idx == 1) prefs.putBool("fbUnpublished", v.startsWith("Test"))
                        if (idx == 2) prefs.putBool("igPractice", v.startsWith("Practice"))
                        refreshAllUi()
                    }.show()
                }
                4 -> {
                    prefs.remove("title$idx"); prefs.remove("thumb$idx")
                    toast("Using shared title & thumbnail")
                    refreshAllUi()
                }
                else -> {
                    copyText("Title", prefs.sharedTitle(idx))
                    toast("Title copied")
                    openSiteInSplit(Platform.byIndex(idx).siteUrl)
                }
            }
        }.show()
    }

    private fun editDescription() {
        val input = EditText(this).apply {
            setText(prefs.str("desc")); hint = "Class details, hashtags, links…"
            minLines = 5; gravity = Gravity.TOP; setTextColor(Palette.CREAM); setHintTextColor(0x80F5E6B8.toInt())
        }
        AlertDialog.Builder(this).setTitle("Description").setView(LinearLayout(this).apply {
            setPadding(dp(20), dp(10), dp(20), dp(4)); addView(input)
        }).setPositiveButton("SAVE") { _, _ ->
            prefs.putStr("desc", input.text.toString()); toast("Description saved"); refreshAllUi()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun viewOrEditKey(i: Int) {
        val existing = prefs.streamKey(i)
        if (existing.isEmpty()) { editKeyDialog(i); return }
        AlertDialog.Builder(this)
            .setTitle("${Platform.byIndex(i).displayName} stream key")
            .setMessage("URL:\n${prefs.serverUrl(i)}\n\nKey:\n••••${existing.takeLast(4)}")
            .setPositiveButton("KEEP", null)
            .setNeutralButton("EDIT") { _, _ -> editKeyDialog(i) }
            .setNegativeButton("CLEAR") { _, _ -> prefs.remove("key$i"); toast("Key cleared"); refreshAllUi() }
            .show()
    }

    private fun editKeyDialog(i: Int) {
        val url = EditText(this).apply {
            setText(prefs.serverUrl(i)); hint = "rtmps://..."
            setTextColor(Palette.CREAM); setHintTextColor(0x80F5E6B8.toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val key = EditText(this).apply {
            hint = if (prefs.streamKey(i).isEmpty()) "Paste stream key" else "New key (blank = keep)"
            setTextColor(Palette.CREAM); setHintTextColor(0x80F5E6B8.toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this).setTitle("${Platform.byIndex(i).displayName} URL & Key")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), dp(4))
                addView(url); addView(key)
            })
            .setPositiveButton("SAVE") { _, _ ->
                val u = url.text.toString().trim()
                val k = key.text.toString().trim().ifEmpty { prefs.streamKey(i) }
                if (!(u.startsWith("rtmp://") || u.startsWith("rtmps://")) || k.length < 6 || k.contains(' ')) {
                    toast("Invalid URL or stream key")
                } else {
                    prefs.putStr(prefs.urlKey(i), u)
                    prefs.putStr("key$i", k)
                    prefs.setPlatformOn(i, true)
                    toast("${Platform.byIndex(i).displayName} saved")
                    refreshAllUi()
                }
            }
            .setNeutralButton("OPEN SITE") { _, _ -> openSiteInSplit(Platform.byIndex(i).siteUrl) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun editSlateSettings() {
        fun field(v: String, hint: String, num: Boolean = false) = EditText(this).apply {
            setText(v); this.hint = hint; setTextColor(Palette.CREAM); setHintTextColor(0x80F5E6B8.toInt())
            if (num) inputType = InputType.TYPE_CLASS_NUMBER
        }
        val studio = field(prefs.studioName, "Studio name")
        val iTitle = field(prefs.introTitle, "Intro headline")
        val iSub = field(prefs.introSubtitle, "Intro subtitle")
        val iSec = field(prefs.introSeconds.toString(), "Intro seconds (3–60)", true)
        val bTitle = field(prefs.brbTitle, "BRB headline")
        val oTitle = field(prefs.outroTitle, "Ending headline")
        val oSub = field(prefs.outroSubtitle, "Ending subtitle")
        val oSec = field(prefs.outroSeconds.toString(), "Ending seconds (3–60)", true)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(StudioUi.label(this@MainActivity, "Studio Name", 11f, Palette.GOLD)); addView(studio)
            addView(StudioUi.label(this@MainActivity, "Intro Headline / Subtitle / Seconds", 11f, Palette.GOLD)); addView(iTitle); addView(iSub); addView(iSec)
            addView(StudioUi.label(this@MainActivity, "Pause / BRB Headline", 11f, Palette.GOLD)); addView(bTitle)
            addView(StudioUi.label(this@MainActivity, "Ending Headline / Subtitle / Seconds", 11f, Palette.GOLD)); addView(oTitle); addView(oSub); addView(oSec)
        }
        AlertDialog.Builder(this).setTitle("Customize Studio Slates").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("SAVE") { _, _ ->
                prefs.studioName = studio.text.toString().trim().ifEmpty { "MY LIVE STUDIO" }
                prefs.introTitle = iTitle.text.toString().trim().ifEmpty { "Starting Soon" }
                prefs.introSubtitle = iSub.text.toString().trim()
                prefs.introSeconds = iSec.text.toString().toIntOrNull() ?: 8
                prefs.brbTitle = bTitle.text.toString().trim().ifEmpty { "We'll Be Right Back" }
                prefs.outroTitle = oTitle.text.toString().trim().ifEmpty { "Namaste • Thank You" }
                prefs.outroSubtitle = oSub.text.toString().trim()
                prefs.outroSeconds = oSec.text.toString().toIntOrNull() ?: 10
                toast("Slate settings saved")
                rebuildCameraTab()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ─── iPhone QR Scanner & Wi-Fi Auto-Discovery ───

    private fun editPhoneAddress() = askText("iPhone RTSP URL or IP (e.g. 192.168.1.20)", 0, prefs.phoneUrl) { raw ->
        val url = when {
            raw.isEmpty() -> ""
            raw.startsWith("rtsp://") -> raw
            else -> "rtsp://admin:admin@$raw:8554/live"
        }
        prefs.phoneUrl = url
        if (url.isNotEmpty() && prefs.audioMode == AudioMode.BACKUP) {
            prefs.audioMode = AudioMode.JBL_PHONE
            AudioState.applyMode(AudioMode.JBL_PHONE, prefs)
        }
        applyCameraSource()
        refreshAllUi()
    }

    private fun initJblServer() {
        if (!prefs.jblBridgeEnabled) return
        if (jblServer?.isRunning() == true) return
        jblServer = JblWebServer(
            context = this,
            prefs = prefs,
            getPositionMs = { AudioState.musicPositionMs },
            onSongUploaded = { track ->
                main.post {
                    val list = prefs.getPlaylist().toMutableList()
                    list.add(track)
                    prefs.setPlaylist(list)
                    musicPlayer.setPlaylist(list)
                    refreshMusicUi()
                    toast("Song received from JBL phone: ${track.title}")
                }
            },
            onControl = { action ->
                main.post {
                    when (action) {
                        "next" -> musicPlayer.next()
                        "prev" -> musicPlayer.prev()
                        "play" -> musicPlayer.play()
                        "pause" -> musicPlayer.pause()
                        else -> musicPlayer.togglePlayPause()
                    }
                    refreshMusicUi()
                }
            }
        ).also { it.start() }
    }

    private fun scanQr() {
        GmsBarcodeScanning.getClient(this).startScan()
            .addOnSuccessListener { code ->
                val text = code.rawValue.orEmpty()
                val rtsp = Regex("rtsp://[^\\s\"'<>]+").find(text)?.value
                val ip = Regex("(?:\\d{1,3}\\.){3}\\d{1,3}").find(text)?.value
                val url = rtsp ?: ip?.let { "rtsp://admin:admin@$it:8554/live" }
                if (url == null) {
                    toast("QR had no RTSP address — scanning Wi-Fi instead")
                    findPhone(silentIfMissing = false)
                } else {
                    prefs.phoneUrl = url
                    applyCameraSource()
                    toast("iPhone connected!")
                    refreshAllUi()
                }
            }
            .addOnFailureListener { toast("Scanner not ready — try Auto-Find or Manual IP") }
    }

    private fun findPhone(silentIfMissing: Boolean) {
        val current = prefs.phoneUrl.ifEmpty { "rtsp://admin:admin@0.0.0.0:8554/live" }
        if (!silentIfMissing) toast("Scanning Wi-Fi for iPhone RTSP Camera (ports 8554 & 554)…")
        Thread {
            try {
                val uri = URI(current)
                val oldHost = uri.host ?: "0.0.0.0"
                val oldPort = if (uri.port > 0) uri.port else 8554
                fun probe(ip: String, port: Int) = runCatching {
                    Socket().use { it.connect(InetSocketAddress(ip, port), 500) }
                    true
                }.getOrDefault(false)

                if (oldHost != "0.0.0.0" && probe(oldHost, oldPort)) {
                    main.post {
                        if (!silentIfMissing) toast("iPhone already reachable at $oldHost:$oldPort ✓")
                    }
                    return@Thread
                }

                val localIp = JblWebServer.localIpv4()
                    ?: run {
                        main.post { if (!silentIfMissing) toast("Connect tablet to the same Wi-Fi as your iPhone") }
                        return@Thread
                    }

                val prefix = localIp.substringBeforeLast('.')
                val ports = listOf(8554, 554)
                val pool = Executors.newFixedThreadPool(40)
                val found = (1..254).map { "$prefix.$it" }
                    .flatMap { ip -> ports.map { p -> pool.submit<Pair<String, Int>?> { if (probe(ip, p)) ip to p else null } } }
                    .mapNotNull { runCatching { it.get() }.getOrNull() }
                    .distinct()
                pool.shutdown()

                main.post {
                    when (found.size) {
                        0 -> if (!silentIfMissing) toast("No iPhone found on Wi-Fi (8554/554). Keep 'RTSP Camera' open & started on iPhone.")
                        1 -> saveFoundIp(current, found[0].first, found[0].second)
                        else -> {
                            AlertDialog.Builder(this).setTitle("Choose your iPhone")
                                .setItems(found.map { "${it.first}:${it.second}" }.toTypedArray()) { _, n ->
                                    saveFoundIp(current, found[n].first, found[n].second)
                                }.show()
                        }
                    }
                }
            } catch (e: Exception) {
                main.post { if (!silentIfMissing) toast("Wi-Fi scan error: ${e.message}") }
            }
        }.start()
    }

    private fun saveFoundIp(template: String, ip: String, port: Int) {
        val updated = runCatching {
            val u = URI(template)
            val auth = u.rawUserInfo?.let { "$it@" }.orEmpty()
            val path = u.rawPath?.takeIf { it.isNotEmpty() } ?: "/live"
            "rtsp://$auth$ip:$port$path"
        }.getOrDefault("rtsp://admin:admin@$ip:$port/live")
        prefs.phoneUrl = updated
        AppLog.i("iPhone", "Auto-found at $ip:$port")
        if (currentScene == Scene.CAMERA && phase == "idle") applyCameraSource()
        toast("iPhone connected at $ip ✓")
        refreshAllUi()
    }

    // ─── Demo Preview Overlay ───

    private fun demo(kind: Int) {
        demoBox.removeAllViews()
        demoBox.visibility = if (kind < 0) View.GONE else View.VISIBLE
        if (kind < 0) return
        val top = listOf("● LIVE  YouTube Preview", "Your Page  ● LIVE  Facebook Preview", "◯ @studio  LIVE  👁 12  Instagram Preview")[kind]
        val title = prefs.sharedTitle(kind).ifEmpty { "Live Yoga Session" }
        val bottom = listOf(
            "$title\n12 watching   👍  👎  ↗ Share\nLive chat…",
            "$title\n👍 Like   💬 Comment   ↗ Share",
            "$title\nAdd a comment…     ♡   ✈"
        )[kind]
        fun bar(t: String) = StudioUi.label(this, t, 13f, 0xFFFFFFFF.toInt()).apply {
            setBackgroundColor(0xAA000000.toInt())
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        demoBox.addView(bar("$top  (Tap to close)"), LinearLayout.LayoutParams(-1, -2))
        demoBox.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        demoBox.addView(bar(bottom), LinearLayout.LayoutParams(-1, -2))
        demoBox.setOnClickListener { demo(-1) }
    }

    // ─── Helpers, Guides & Updater ───

    private fun toggleMute() {
        AudioState.muted = !AudioState.muted
        musicPlayer.refreshMute()
        refreshQuickBar()
    }

    private fun restartStudio() {
        if (streamReady) runCatching { stream.release() }
        streamReady = false
        recreate()
    }

    private fun openSiteInSplit(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        if (phase != "idle" && isInMultiWindowMode) {
            intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }.onFailure { toast("No browser found") }
    }

    private fun pickDocument(code: Int, mime: String, multiple: Boolean = false) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        runCatching { startActivityForResult(intent, code) }.onFailure { toast("No file picker available") }
    }

    private fun queryDisplayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Audio Track"

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_YT_AUTH) {
            val cb = ytTokenAction
            ytTokenAction = null
            if (resultCode != RESULT_OK || data == null) {
                cb?.invoke(null)
                return
            }
            runCatching {
                val token = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data).accessToken
                cachedYtToken = token
                cachedYtTokenMs = SystemClock.elapsedRealtime()
                cb?.invoke(token)
            }.onFailure {
                toast("YouTube sign-in failed: ${it.message}")
                cb?.invoke(null)
            }
            return
        }

        if (resultCode != RESULT_OK || data == null) return

        if (requestCode == REQ_MUSIC) {
            val uris = mutableListOf<Uri>()
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
            } else data.data?.let { uris.add(it) }
            if (uris.isEmpty()) return
            val existing = prefs.getPlaylist().toMutableList()
            uris.forEach { u ->
                runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                existing.add(PlaylistTrack(u.toString(), queryDisplayName(u)))
            }
            prefs.setPlaylist(existing)
            musicPlayer.setPlaylist(existing)
            toast("Added ${uris.size} song(s) to playlist!")
            refreshMusicUi()
            return
        }

        val uri = data.data ?: return
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        when (requestCode) {
            REQ_INTRO -> { prefs.putStr("intro", uri.toString()); toast("Intro video saved"); rebuildCameraTab() }
            REQ_OUTRO -> { prefs.putStr("outro", uri.toString()); toast("Ending video saved"); rebuildCameraTab() }
            REQ_SLATE_IMG -> { prefs.slateImageUri = uri.toString(); toast("Slate background saved"); rebuildCameraTab() }
            REQ_THUMB_SHARED -> {
                prefs.putStr("thumb", uri.toString())
                for (p in 0..2) prefs.remove("thumb$p")
                toast("Shared thumbnail saved"); refreshAllUi()
            }
            REQ_THUMB_YT, REQ_THUMB_FB, REQ_THUMB_IG -> {
                prefs.putStr("thumb${requestCode - REQ_THUMB_YT}", uri.toString())
                toast("${Platform.byIndex(requestCode - REQ_THUMB_YT).displayName} thumbnail saved"); refreshAllUi()
            }
        }
    }

    private fun changePinDialog() {
        askText("Set new PIN (4+ digits)", 1, cancelable = true) { pin ->
            if (pin.length < 4) toast("PIN must be at least 4 digits")
            else {
                prefs.putStr("pin", hashPin(pin))
                prefs.pinEnabled = true
                toast("Studio PIN updated")
            }
        }
    }

    private fun askText(title: String, kind: Int, initial: String = "", cancelable: Boolean = true, onDone: (String) -> Unit) {
        val input = EditText(this).apply {
            inputType = when (kind) {
                1 -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                2 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            setText(initial); setSelection(text.length)
            setTextColor(Palette.CREAM); setHintTextColor(0x80F5E6B8.toInt())
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(input)
            if (kind != 0) addView(CheckBox(this@MainActivity).apply {
                text = "Show input"; setTextColor(Palette.CREAM)
                setOnCheckedChangeListener { _, on ->
                    input.transformationMethod = if (on) null else PasswordTransformationMethod.getInstance()
                    input.setSelection(input.text.length)
                }
            })
        }
        val d = AlertDialog.Builder(this).setTitle(title).setView(box).setCancelable(cancelable)
            .setPositiveButton("SAVE") { _, _ -> onDone(input.text.toString().trim()) }
            .apply { if (cancelable) setNegativeButton("Cancel", null) }
            .create()
        input.setOnEditorActionListener { _, _, _ -> d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); true }
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        input.requestFocus()
    }

    private fun showYouTubeSetupHelp() {
        val sha = if (Build.VERSION.SDK_INT < 28) "Needs Android 9+" else runCatching {
            val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            MessageDigest.getInstance("SHA-1").digest(info.signingInfo!!.apkContentsSigners[0].toByteArray())
                .joinToString(":") { "%02X".format(it) }
        }.getOrDefault("Unavailable")
        val text = "One-time setup at console.cloud.google.com:\n\n" +
            "1. Create a Google Cloud project\n" +
            "2. Enable 'YouTube Data API v3'\n" +
            "3. Configure OAuth consent screen → add your Gmail under Test Users\n" +
            "4. Create OAuth Client ID → Type: Android\n\n" +
            "Package name: $packageName\n" +
            "SHA-1 fingerprint:\n$sha\n\n" +
            "Then come back and tap 'Connect YouTube (Auto Sign-In)'."
        AlertDialog.Builder(this).setTitle("YouTube Auto Setup").setMessage(text)
            .setPositiveButton("COPY SHA-1") { _, _ -> copyText("SHA-1", sha); toast("SHA-1 copied") }
            .setNegativeButton("Close", null).show()
    }

    private fun showMetaPermissionsHelp() {
        val text = "To automate BOTH Facebook Page Live AND Instagram Live:\n\n" +
            "1. Convert your Instagram to a Business or Creator account and link it to your Facebook Page.\n" +
            "2. At developers.facebook.com → Graph API Explorer (or your Meta App), generate a User Token with:\n" +
            "   • pages_show_list\n" +
            "   • pages_read_engagement\n" +
            "   • pages_manage_posts\n" +
            "   • publish_video\n" +
            "   • instagram_basic\n" +
            "   • instagram_content_publish\n\n" +
            "3. In My Live → Accounts → tap 'Connect Meta Token (Auto FB + IG)'. It detects both accounts automatically!\n" +
            "4. Optional: use 'Exchange for Long-Lived Token' so you don't need to refresh it every hour."
        AlertDialog.Builder(this).setTitle("Meta FB + IG Permissions").setMessage(text)
            .setPositiveButton("OPEN EXPLORER") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developers.facebook.com/tools/explorer/")))
            }
            .setNegativeButton("Close", null).show()
    }

    private fun showWiringGuide() {
        val jblUrl = jblServer?.bridgeUrl() ?: "http://<tablet-ip>:8090"
        val text = "YOUR EXACT 3-DEVICE STUDIO SETUP\n\n" +
            "1. iPHONE (Camera + AirPods Instructor Voice)\n" +
            "   • Plug iPhone into charger on the tripod.\n" +
            "   • Connect AirPods to the iPhone (NOT the tablet).\n" +
            "   • Open 'RTSP Camera' by suhong kim → 1080p → tap Start.\n" +
            "   • Keep iPhone unlocked on the same Wi-Fi as Redmi Pad 2.\n" +
            "   • In My Live → Camera tab → tap Scan QR or Auto-Find.\n\n" +
            "2. DEDICATED ANDROID PHONE + JBL PARTYBOX (Background Music)\n" +
            "   • Keep that Android phone paired via Bluetooth to the JBL PartyBox.\n" +
            "   • BEST (Zero Echo!): Open Chrome on that Android phone and visit:\n     $jblUrl\n" +
            "     Tap 'Enable JBL Speaker Output' (you can also upload songs right from that phone!). Pick 'JBL Phone (Wi-Fi)' mode in Audio tab.\n" +
            "     Your Redmi Pad 2 controls Play/Pause/Next/Volume while viewers hear studio 48 kHz stereo music ducked under your AirPods voice!\n" +
            "   • IF PLAYING SPOTIFY / YOUTUBE MUSIC ON THAT PHONE:\n     Pick 'JBL Phone (Room Mic)' mode in Audio tab so the Redmi Pad 2 mic picks up JBL + students while AirPods capture your voice clearly.\n\n" +
            "3. FLEXIBLE PLATFORMS (REDMI PAD 2)\n" +
            "   • Live tab has 1-tap combos: YT, FB+IG, YT+IG, YT+FB, or All 3!\n" +
            "   • The GO LIVE button always shows exactly where you're streaming.\n\n" +
            "4. MINIMIZING THE APP\n" +
            "   • Safe! LiveService keeps the stream alive, and reopening My Live immediately restores your camera preview with zero black screen."
        AlertDialog.Builder(this).setTitle("Studio Setup Guide").setMessage(text)
            .setPositiveButton("Got it", null).show()
    }

    private fun showAssistant() {
        val help = listOf(
            "jbl music partybox bluetooth speaker song android phone" to "Keep your Android music phone paired to the JBL PartyBox! Open Chrome on that phone and visit the JBL Link shown in the Audio tab (http://<tablet-ip>:8090) — pick 'JBL Phone (Wi-Fi)' for zero-echo 48 kHz music synced across Wi-Fi! If playing Spotify/YouTube Music, pick 'JBL Phone (Room Mic)' mode.",
            "black screen minimize background switch app resume" to "Fixed in v2.1! My Live keeps your stream running in the background and automatically restores your camera preview when you return. You can also tap the ↻ button under the preview anytime.",
            "platform combo youtube facebook instagram only two" to "Use the 1-tap Quick Combos at the top of the Live tab: YT, FB+IG, YT+IG, YT+FB, or All 3! The GO LIVE button always shows exactly which platforms will start.",
            "airpods voice mic quiet far distance" to "Connect AirPods to the iPhone BEFORE pressing Start in RTSP Camera. If voice is quiet, turn up 'iPhone / AirPods Voice Boost' (up to 400%) and turn ON Auto Gain Control (AGC) in the Audio tab.",
            "students hear room echo" to "AirPods focus on your voice. To pick up distant students too, place the Redmi Pad 2 closer or switch to 'iPhone + Room' mode and gently raise 'Tablet Room Mic'.",
            "instagram auto live api" to "Instagram automation uses Meta Graph API v27.0! Link your IG Business/Creator account to your Facebook Page, grant instagram_basic + instagram_content_publish, then tap 'Connect Meta Token (Auto FB + IG)' in Accounts.",
            "facebook auto live token page" to "In Accounts tab, tap 'Connect Meta Token (Auto FB + IG)'. It detects your Page ID & Page token automatically. Use 'Exchange for Long-Lived Token' so it stays valid!",
            "youtube sign in oauth sha1" to "In Accounts tab, tap 'Google Cloud OAuth Setup (SHA-1)' once to register package com.mylive, then tap 'Connect YouTube (Auto Sign-In)'.",
            "intro outro ending exit screen" to "No video file needed! My Live includes built-in Obsidian & Gold Intro, BRB, and Ending slates. You can also pick custom MP4 files (any sample rate or silent!) in the Camera tab.",
            "sync delay lag behind ahead" to "Use the 'Music Sync Delay' slider (0–500 ms) in the Audio tab so tablet→JBL music lines up with iPhone RTSP video.",
            "update apk release" to "Open Settings → Check for App Update. It downloads and installs directly from GitHub Releases while preserving your PIN, keys, and settings."
        )
        val input = EditText(this).apply {
            hint = "Ask about JBL, AirPods, Instagram, Facebook, YouTube…"
            setTextColor(Palette.CREAM); setHintTextColor(0x80F5E6B8.toInt())
        }
        val answer = StudioUi.label(this, "Works offline! Ask anything about your setup.", 13f, Palette.CREAM)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(8))
            addView(input)
            addView(StudioUi.button(this@MainActivity, "Ask Helper", primary = true) {
                val words = input.text.toString().lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 1 }
                val best = help.maxByOrNull { (k, _) -> words.count { w -> k.split(" ").any { it == w || it + "s" == w } } }
                val score = best?.let { (k, _) -> words.count { w -> k.split(" ").any { it == w || it + "s" == w } } } ?: 0
                answer.text = if (best == null || score == 0) "Try keywords like: JBL, AirPods, Instagram, Facebook, YouTube, sync, intro, ending, or update." else best.second
            })
            addView(answer.apply { setPadding(0, dp(10), 0, 0) })
        }
        AlertDialog.Builder(this).setTitle("Setup Helper").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Close", null).show()
    }

    private fun checkForUpdate() {
        if (phase != "idle") { toast("Update after ending the live broadcast"); return }
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Allow installs from My Live, then tap Check for Update again")
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
            return
        }
        toast("Checking GitHub Releases…")
        Thread {
            try {
                val repo = BuildConfig.REPO.ifEmpty { "atmik-yoga-fitness/MyLive" }
                val json = JSONObject(URL("https://api.github.com/repos/$repo/releases/latest").readText())
                val tag = json.getString("tag_name")
                val remoteCode = Regex("\\d+").find(tag)?.value?.toIntOrNull() ?: 0
                if (remoteCode <= BuildConfig.VERSION_CODE) {
                    main.post { toast("You already have the latest version (v${BuildConfig.VERSION_NAME})") }
                    return@Thread
                }
                val assets = json.getJSONArray("assets")
                val apkUrl = (0 until assets.length())
                    .map { assets.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk", true) }
                    ?.getString("browser_download_url")
                    ?: throw Exception("No APK found in latest release ($tag)")

                main.post { toast("Downloading update $tag…") }
                val dm = getSystemService(DownloadManager::class.java)
                val id = dm.enqueue(
                    DownloadManager.Request(Uri.parse(apkUrl))
                        .setTitle("My Live $tag")
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                        .setDestinationInExternalFilesDir(this, null, "MyLive-$tag.apk")
                )
                var status = DownloadManager.STATUS_RUNNING
                while (status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PAUSED) {
                    Thread.sleep(1000L)
                    dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                        status = if (c.moveToFirst()) c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else DownloadManager.STATUS_FAILED
                    } ?: break
                }
                main.post {
                    if (status == DownloadManager.STATUS_SUCCESSFUL && phase == "idle") {
                        startActivity(
                            Intent(Intent.ACTION_VIEW)
                                .setDataAndType(dm.getUriForDownloadedFile(id), "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        )
                    } else toast("Update download failed — try again later")
                }
            } catch (e: Exception) {
                main.post { toast("Could not check update: ${e.message}") }
            }
        }.start()
    }

    private fun copyText(label: String, text: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun msgDialog(title: String, msg: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = StudioUi.dp(this, v)

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        AppLog.onUpdate = null
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? OnBackInvokedCallback)?.let {
                runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            }
        }
        if (::previewSurface.isInitialized) {
            runCatching { previewSurface.holder.removeCallback(previewHolderCallback) }
        }
        jblServer?.stop()
        jblServer = null
        if (::musicPlayer.isInitialized) musicPlayer.release()
        if (streamReady) {
            runCatching {
                if (isRecordingLocal) stream.stopRecord()
                stream.release()
            }
        }
        if (phase == "idle") LiveService.stop(this)
        super.onDestroy()
    }
}
