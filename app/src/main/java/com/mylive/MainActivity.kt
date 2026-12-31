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
import android.speech.RecognizerIntent
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import com.pedro.encoder.utils.ViewPort
import com.pedro.library.base.recording.RecordController
import com.pedro.library.multiple.MultiStream
import com.pedro.library.multiple.MultiType
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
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
        private const val REQ_AI_SPEECH = 40
        private const val YT_SCOPE = "https://www.googleapis.com/auth/youtube"
    }

    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { Prefs(this) }
    private lateinit var musicPlayer: MusicPlayer
    private var jblServer: JblWebServer? = null
    private lateinit var stream: MultiStream
    private var streamReady = false
    private lateinit var aiCoach: FloatingAiCoach

    // Permanent SurfaceHolder.Callback — fixes black screen / camera loss on minimize & resume!
    private val previewHolderCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = reattachPreview(holder)
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (!streamReady) return
            if (!stream.isOnPreview) reattachPreview(holder, width, height)
            else {
                runCatching { stream.getGlInterface().setPreviewResolution(width, height) }
                applyViewportForScene(currentScene, width, height)
            }
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (streamReady && stream.isOnPreview) {
                runCatching { stream.stopPreview(false) } // keep callback registered!
            }
        }
    }

    // Broadcast runtime state (main thread)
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
    private var preparedShape = ShapeMode.WIDE_IN_TALL
    private var preparedQuality = QualityPreset.BALANCED
    private var showAdvancedSound = false

    // PIN Gate & escalating lockout state
    private var pinGateActive = false
    private var pinChecking = false
    private var pinUseLetters = false
    private var pinSetupFirst: String? = null
    private var pinLockTickRunnable: Runnable? = null
    private lateinit var pinTitleText: TextView
    private lateinit var pinSubText: TextView
    private lateinit var pinStatusBadge: TextView
    private lateinit var pinCountdownText: TextView
    private lateinit var pinAttemptsText: TextView
    private lateinit var pinTierRow: LinearLayout
    private lateinit var pinInput: EditText
    private lateinit var pinShowCheck: CheckBox
    private lateinit var pinKeypadToggle: Button
    private lateinit var pinFeedbackText: TextView
    private lateinit var pinSubmitBtn: Button
    private var changePinBtn: Button? = null
    private var turnOffPinBtn: Button? = null
    private var manageFacesBtn: Button? = null

    // Face Lock (two-factor after PIN) state
    private var faceGateActive = false
    private var faceManageModeActive = false
    private var faceLockController: FaceLockController? = null

    // UI references
    private lateinit var previewSurface: SurfaceView
    private lateinit var aspectFrame: AspectFrameLayout
    private lateinit var demoBox: LinearLayout
    private lateinit var exitSummaryOverlay: FrameLayout
    private lateinit var onAirHud: LinearLayout
    private lateinit var hudDot: TextView
    private lateinit var hudText: TextView
    private lateinit var hudSub: TextView
    private lateinit var sceneBanner: TextView
    private lateinit var iphoneBanner: TextView
    private lateinit var wideFrameTopLabel: TextView
    private lateinit var phonePill: TextView
    private lateinit var jblPill: TextView
    private lateinit var formatPill: TextView
    private lateinit var liveBtn: Button
    private lateinit var muteBtn: Button
    private lateinit var musicBtn: Button
    private lateinit var recBtn: Button
    private lateinit var sceneBtns: List<Button>
    private lateinit var topPlatformPills: List<TextView>
    private lateinit var tabBtns: List<Button>
    private lateinit var tabPages: List<View>
    private lateinit var panelScroll: ScrollView

    // Dynamic widgets
    private lateinit var vuPhone: VuMeterView
    private lateinit var vuMusic: VuMeterView
    private lateinit var vuVoiceStatus: TextView
    private lateinit var jblStatusText: TextView
    private lateinit var jblLinkText: TextView
    private lateinit var jblQrImage: ImageView
    private var lastQrUrl = ""
    private lateinit var phoneStatusCardText: TextView
    private lateinit var musicNowPlayingText: TextView
    private lateinit var playlistContainer: LinearLayout
    private lateinit var srcFilesBtn: Button
    private lateinit var srcYtBtn: Button
    private lateinit var savedDeckBox: LinearLayout
    private lateinit var ytDeckBox: LinearLayout
    private lateinit var ytNowPlayingText: TextView
    private lateinit var ytPlaylistContainer: LinearLayout
    private lateinit var liveTabContainer: LinearLayout
    private lateinit var devicesTabContainer: LinearLayout
    private lateinit var accountsTabContainer: LinearLayout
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

    override fun onPause() {
        if (pinGateActive) {
            PinSecurity.remainingLockoutMs(this, prefs, persistSnapshot = true)
            stopPinLockTicker()
        }
        if (faceGateActive) {
            faceLockController?.onPause()
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (faceGateActive) {
            faceLockController?.onResume()
            return
        }
        if (pinGateActive) {
            refreshPinGateUi()
            startPinLockTickerIfNeeded()
            return
        }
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
            if (!stream.isOnPreview) stream.startPreview(holder.surface, pw, ph)
            else stream.getGlInterface().setPreviewResolution(pw, ph)
            applyViewportForScene(currentScene, pw, ph)
            if (currentScene == Scene.CAMERA && !stream.videoSource.isRunning()) applyCameraSource()
        }.onFailure { AppLog.w("Preview", "Reattach deferred: ${it.message}") }
    }

    /**
     * Applies exact 16:9 letterbox viewport inside 9:16 vertical output when ShapeMode is WIDE_IN_TALL!
     * Keeps full wide yoga studio uncropped on Instagram, YouTube & Facebook simultaneously.
     * Slates (Welcome / Pause / Ending) always fill 100% of the canvas.
     */
    private fun applyViewportForScene(scene: Scene, previewW: Int = 0, previewH: Int = 0) {
        if (!streamReady) return
        val gl = stream.getGlInterface()
        if (preparedShape == ShapeMode.WIDE_IN_TALL && scene == Scene.CAMERA) {
            val encW = preparedQuality.height // 1080 (or 720 in smooth mode)
            val encH = preparedQuality.width  // 1920 (or 1280)
            val h16 = (encW * 9) / 16
            val yOff = (encH - h16) / 2
            gl.setStreamViewPort(ViewPort(0, yOff, encW, h16))

            val pw = if (previewW > 0) previewW else previewSurface.width
            val ph = if (previewH > 0) previewH else previewSurface.height
            if (pw > 0 && ph > 0) {
                val ph16 = ((pw * 9) / 16).coerceAtMost(ph)
                val pyOff = (ph - ph16) / 2
                gl.setPreviewViewPort(ViewPort(0, pyOff, pw, ph16))
            }
        } else {
            gl.setStreamViewPort(null)
            gl.setPreviewViewPort(null)
        }
        if (::wideFrameTopLabel.isInitialized) {
            wideFrameTopLabel.visibility =
                if (preparedShape == ShapeMode.WIDE_IN_TALL && scene == Scene.CAMERA) View.VISIBLE else View.GONE
        }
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
                    .setMessage("My Live needs Camera and Microphone permission to run the video/audio studio.")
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
    override fun onBackPressed() = handleBackPress()

    private fun handleBackPress() {
        if (faceGateActive) {
            if (faceManageModeActive) closeFaceGateAndOpenStudio()
            else finish()
            return
        }
        if (pinGateActive) {
            finish(); return
        }
        if (::aiCoach.isInitialized && aiCoach.isOpen()) {
            aiCoach.closeAllPanels(); return
        }
        if (::exitSummaryOverlay.isInitialized && exitSummaryOverlay.visibility == View.VISIBLE) {
            exitSummaryOverlay.visibility = View.GONE; return
        }
        if (::demoBox.isInitialized && demoBox.visibility == View.VISIBLE) {
            demo(-1); return
        }
        if (phase != "idle") {
            AlertDialog.Builder(this)
                .setTitle("You are currently live")
                .setMessage("Play your ending screen and stop all platforms cleanly before exiting?")
                .setPositiveButton("PLAY ENDING & STOP") { _, _ -> endWithOutro() }
                .setNeutralButton("Keep Live", null)
                .setNegativeButton("Stop Now") { _, _ -> stopAll(false) }
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Exit My Live?")
                .setMessage("Close the studio app now?")
                .setPositiveButton("EXIT") { _, _ -> musicPlayer.pause(); finish() }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    // ─── Hardened Studio PIN Gate (3 attempts -> 30m -> 40m -> 50m -> 60m max) ───

    private fun startGate() {
        if (unlocked) { buildStudio(); return }
        if (!PinSecurity.shouldRequireGateOnLaunch(prefs)) {
            if (FaceSecurity.enrolledCount(this) > 0) {
                startFaceGate(verifyFirst = true, firstTimeSetup = false, managingFromStudio = false)
                return
            }
            unlocked = true; buildStudio(); return
        }

        pinGateActive = true
        pinChecking = false
        pinSetupFirst = null
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        val root = FrameLayout(this).apply { setBackgroundColor(Palette.BG) }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val sys = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }

        pinStatusBadge = StudioUi.badge(this, "LOCKED", Palette.GOLD_DARK, Palette.GOLD_TINT)
        pinTitleText = StudioUi.label(this, "Enter Your Studio PIN", 22f, Palette.CREAM, bold = true).apply { gravity = Gravity.CENTER }
        pinSubText = StudioUi.label(this, "Only you can unlock My Live on this tablet.", 12f, Palette.MUTED).apply { gravity = Gravity.CENTER }
        pinCountdownText = StudioUi.label(this, "", 38f, Palette.ERROR, bold = true).apply {
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(6), 0, dp(2))
        }
        pinAttemptsText = StudioUi.label(this, "", 12f, Palette.MUTED, bold = true).apply { gravity = Gravity.CENTER }
        pinTierRow = StudioUi.row(this, Gravity.CENTER)
        pinInput = EditText(this).apply {
            hint = "Enter PIN / Password"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Palette.CREAM)
            setHintTextColor(Palette.MUTED)
            background = StudioUi.rounded(Palette.CARD_ALT, 14, Palette.BORDER, 1, this@MainActivity)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
            setOnEditorActionListener { _, _, _ -> submitPinGate(); true }
        }
        pinShowCheck = CheckBox(this).apply {
            text = "Show"
            setTextColor(Palette.CREAM)
            setOnCheckedChangeListener { _, on ->
                pinInput.transformationMethod = if (on) null else PasswordTransformationMethod.getInstance()
                pinInput.setSelection(pinInput.text.length)
            }
        }
        pinKeypadToggle = StudioUi.button(this, "Use ABC", heightDp = 34) {
            pinUseLetters = !pinUseLetters
            pinInput.inputType = if (pinUseLetters) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            }
            pinInput.transformationMethod = if (pinShowCheck.isChecked) null else PasswordTransformationMethod.getInstance()
            pinInput.setSelection(pinInput.text.length)
            pinKeypadToggle.text = if (pinUseLetters) "Use 123" else "Use ABC"
        }.apply {
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(-2, -2)
        }
        pinFeedbackText = StudioUi.label(this, "", 12f, Palette.ERROR, bold = true).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(4))
        }
        pinSubmitBtn = StudioUi.button(this, "UNLOCK STUDIO", primary = true, heightDp = 48) { submitPinGate() }.apply {
            textSize = 15f
        }

        val cardW = dp(460).coerceAtMost(resources.displayMetrics.widthPixels - dp(32))
        val card = StudioUi.card(this, Palette.SURFACE, Palette.GOLD, 22).apply {
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(cardW, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(18)
                bottomMargin = dp(18)
            }
            addView(StudioUi.label(this@MainActivity, "✦ ATMIK STUDIO SECURITY", 11f, Palette.GOLD_DARK, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(8))
            })
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER
                addView(pinStatusBadge)
            })
            addView(pinTitleText.apply { setPadding(0, dp(10), 0, dp(2)) })
            addView(pinSubText)
            addView(pinCountdownText)
            addView(pinAttemptsText.apply { setPadding(0, dp(6), 0, dp(6)) })
            addView(pinTierRow.apply { setPadding(0, 0, 0, dp(10)) })
            addView(pinInput, LinearLayout.LayoutParams(-1, -2))
            addView(StudioUi.row(this@MainActivity).apply {
                setPadding(0, dp(4), 0, dp(4))
                addView(pinShowCheck, LinearLayout.LayoutParams(0, -2, 1f))
                addView(pinKeypadToggle)
            })
            addView(pinFeedbackText)
            addView(pinSubmitBtn.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) } })
            addView(StudioUi.label(
                this@MainActivity,
                "3 wrong tries → 30 min → 40 min → 50 min → 60 min (max).",
                11f, Palette.MUTED
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
            })
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(card)
            })
        }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        refreshPinGateUi()
        startPinLockTickerIfNeeded()
    }

    private fun renderPinTierChips(activeStage: Int, lockedOut: Boolean) {
        pinTierRow.removeAllViews()
        listOf(1 to "30m", 2 to "40m", 3 to "50m", 4 to "60m max").forEachIndexed { idx, (st, label) ->
            val isCurrent = lockedOut && activeStage == st
            val isPast = activeStage > st || (!lockedOut && activeStage >= st)
            val fg = when {
                isCurrent -> 0xFFFFFFFF.toInt()
                isPast -> Palette.WARN
                else -> Palette.MUTED
            }
            val bg = when {
                isCurrent -> Palette.ERROR
                isPast -> Palette.WARN_BG
                else -> Palette.CARD_ALT
            }
            pinTierRow.addView(StudioUi.badge(this, if (isCurrent) "⏱ $label" else label, fg, bg).apply {
                textSize = 10f
                setPadding(dp(8), dp(3), dp(8), dp(3))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    if (idx < 3) rightMargin = dp(6)
                }
            })
        }
    }

    private fun refreshPinGateUi(feedback: String? = null, feedbackColor: Int = Palette.ERROR) {
        if (!pinGateActive || !::pinTitleText.isInitialized) return
        val hasPin = PinSecurity.hasPin(prefs)
        val remMs = if (hasPin) PinSecurity.remainingLockoutMs(this, prefs) else 0L
        val lockedOut = remMs > 0L
        val stage = PinSecurity.currentStage(prefs)
        val left = PinSecurity.attemptsLeft(prefs)
        val nextMin = PinSecurity.nextLockMinutes(prefs)

        renderPinTierChips(stage, lockedOut)

        if (lockedOut) {
            val activeMin = PinSecurity.lockoutMinutesForStage(stage.coerceAtLeast(1))
            val capTag = if (stage >= PinSecurity.MAX_LOCK_STAGE) " (MAX)" else ""
            pinStatusBadge.text = "LOCKED • $activeMin MIN WAIT$capTag"
            pinStatusBadge.setTextColor(Palette.ERROR)
            pinStatusBadge.background = StudioUi.rounded(Palette.ERROR_BG, 20, Palette.ERROR, 1, this)
            pinTitleText.text = "Too Many Wrong Attempts"
            pinSubText.text = "Wait for the timer to reach 00:00 before trying again."
            pinCountdownText.visibility = View.VISIBLE
            pinCountdownText.text = PinSecurity.formatRemaining(remMs)
            pinAttemptsText.text = if (stage >= PinSecurity.MAX_LOCK_STAGE) {
                "Next 3 wrong tries will lock again for 60 minutes (final limit)."
            } else {
                "After this wait you get 3 tries. Next lockout: ${(activeMin + 10L).coerceAtMost(60L)} min."
            }
            pinAttemptsText.setTextColor(Palette.ERROR)
            pinInput.setText("")
            pinInput.isEnabled = false
            pinKeypadToggle.isEnabled = false
            pinShowCheck.isEnabled = false
            pinSubmitBtn.isEnabled = false
            pinSubmitBtn.alpha = 0.45f
            pinSubmitBtn.text = "LOCKED (${PinSecurity.formatRemaining(remMs)})"
        } else if (!hasPin) {
            val confirming = pinSetupFirst != null
            pinStatusBadge.text = "FIRST-TIME SECURITY SETUP"
            pinStatusBadge.setTextColor(Palette.GOLD_DARK)
            pinStatusBadge.background = StudioUi.rounded(Palette.GOLD_TINT, 20, Palette.GOLD, 1, this)
            pinTitleText.text = if (confirming) "Confirm Your Studio PIN" else "Create Your Studio PIN"
            pinSubText.text = if (confirming) "Enter the same PIN/password one more time." else "Protect My Live with at least 4 digits or letters."
            pinCountdownText.visibility = View.GONE
            pinAttemptsText.text = "After setup: 3 wrong tries lock for 30 → 40 → 50 → 60 min."
            pinAttemptsText.setTextColor(Palette.MUTED)
            pinInput.isEnabled = !pinChecking
            pinKeypadToggle.isEnabled = !pinChecking
            pinShowCheck.isEnabled = !pinChecking
            pinSubmitBtn.isEnabled = !pinChecking
            pinSubmitBtn.alpha = if (pinChecking) 0.65f else 1f
            pinSubmitBtn.text = if (pinChecking) "SAVING…" else if (confirming) "SAVE & UNLOCK STUDIO" else "CONTINUE"
        } else {
            val stageHint = if (stage > 0) " • Next lockout: $nextMin min${if (stage >= PinSecurity.MAX_LOCK_STAGE - 1) " (max)" else ""}" else " • Next lockout: 30 min"
            pinStatusBadge.text = if (left == 1) "FINAL TRY" else "PROTECTED"
            val bFg = if (left == 1) Palette.ERROR else if (left == 2) Palette.WARN else Palette.LIVE
            val bBg = if (left == 1) Palette.ERROR_BG else if (left == 2) Palette.WARN_BG else Palette.LIVE_BG
            pinStatusBadge.setTextColor(bFg)
            pinStatusBadge.background = StudioUi.rounded(bBg, 20, bFg, 1, this)
            pinTitleText.text = "Enter Your Studio PIN"
            pinSubText.text = "Only the owner can open My Live."
            pinCountdownText.visibility = View.GONE
            pinAttemptsText.text = "Attempts left: $left / ${PinSecurity.MAX_ATTEMPTS_PER_CYCLE}$stageHint"
            pinAttemptsText.setTextColor(bFg)
            pinInput.isEnabled = !pinChecking
            pinKeypadToggle.isEnabled = !pinChecking
            pinShowCheck.isEnabled = !pinChecking
            pinSubmitBtn.isEnabled = !pinChecking
            pinSubmitBtn.alpha = if (pinChecking) 0.65f else 1f
            pinSubmitBtn.text = if (pinChecking) "CHECKING…" else "UNLOCK STUDIO"
        }

        if (feedback != null) {
            pinFeedbackText.text = feedback
            pinFeedbackText.setTextColor(feedbackColor)
            pinFeedbackText.visibility = View.VISIBLE
        } else if (!lockedOut && pinFeedbackText.text.isNullOrEmpty()) {
            pinFeedbackText.visibility = View.GONE
        }
    }

    private fun startPinLockTickerIfNeeded() {
        stopPinLockTicker()
        if (!pinGateActive || !PinSecurity.hasPin(prefs)) return
        if (PinSecurity.remainingLockoutMs(this, prefs) <= 0L) return
        var tick = 0
        val r = object : Runnable {
            override fun run() {
                if (!pinGateActive || isDestroyed || isFinishing) return
                tick++
                val rem = PinSecurity.remainingLockoutMs(this@MainActivity, prefs, persistSnapshot = (tick % 10 == 0))
                if (rem <= 0L) {
                    pinFeedbackText.text = "Wait finished — you have 3 tries now."
                    pinFeedbackText.setTextColor(Palette.LIVE)
                    pinFeedbackText.visibility = View.VISIBLE
                    refreshPinGateUi(feedback = "Wait finished — you have 3 tries now.", feedbackColor = Palette.LIVE)
                    stopPinLockTicker()
                } else {
                    refreshPinGateUi()
                    main.postDelayed(this, 1000L)
                }
            }
        }
        pinLockTickRunnable = r
        main.postDelayed(r, 1000L)
    }

    private fun stopPinLockTicker() {
        pinLockTickRunnable?.let { main.removeCallbacks(it) }
        pinLockTickRunnable = null
    }

    private fun submitPinGate() {
        if (!pinGateActive || pinChecking) return
        val entered = pinInput.text.toString().trim()

        if (!PinSecurity.hasPin(prefs)) {
            val first = pinSetupFirst
            if (first == null) {
                if (entered.length < 4) {
                    refreshPinGateUi("Please enter at least 4 digits or characters.")
                    return
                }
                pinSetupFirst = entered
                pinInput.setText("")
                refreshPinGateUi("Now re-enter the exact same PIN to confirm.", Palette.INFO)
                return
            }
            if (entered != first) {
                pinSetupFirst = null
                pinInput.setText("")
                refreshPinGateUi("PINs did not match. Start again.")
                return
            }
            pinChecking = true
            refreshPinGateUi("Saving securely…", Palette.INFO)
            Thread {
                PinSecurity.setNewPin(prefs, entered)
                main.post {
                    if (isDestroyed || isFinishing) return@post
                    pinChecking = false
                    pinGateActive = false
                    stopPinLockTicker()
                    pinSetupFirst = null
                    toast("Studio PIN saved ✓ Now set up Face Lock!")
                    startFaceGate(verifyFirst = false, firstTimeSetup = true, managingFromStudio = false)
                }
            }.start()
            return
        }

        val rem = PinSecurity.remainingLockoutMs(this, prefs)
        if (rem > 0L) {
            refreshPinGateUi("Locked. Wait ${PinSecurity.formatRemaining(rem)} before trying again.")
            startPinLockTickerIfNeeded()
            return
        }
        if (entered.isEmpty()) {
            refreshPinGateUi("Please enter your PIN first.")
            return
        }

        pinChecking = true
        refreshPinGateUi("Checking…", Palette.MUTED)
        val hasFaces = FaceSecurity.enrolledCount(this) > 0
        Thread {
            // Lockout (30m -> 40m -> 50m -> 60m) applies ONLY to the PIN password — never Face Lock!
            val res = PinSecurity.verifyPin(this, prefs, entered, resetLockoutOnSuccess = true)
            main.post {
                if (isDestroyed || isFinishing) return@post
                pinChecking = false
                pinInput.setText("")
                when (res) {
                    is PinCheckResult.Success -> {
                        pinGateActive = false
                        stopPinLockTicker()
                        if (hasFaces) {
                            startFaceGate(verifyFirst = true, firstTimeSetup = false, managingFromStudio = false)
                        } else {
                            startFaceGate(verifyFirst = false, firstTimeSetup = true, managingFromStudio = false)
                        }
                    }
                    is PinCheckResult.Wrong -> {
                        val msg = "Wrong PIN — ${res.attemptsLeft} ${if (res.attemptsLeft == 1) "try" else "tries"} left. Next lockout: ${res.nextLockMinutes} min."
                        refreshPinGateUi(msg, Palette.ERROR)
                    }
                    is PinCheckResult.LockedOut -> {
                        val capNote = if (res.stage >= PinSecurity.MAX_LOCK_STAGE) " (final max limit)" else ""
                        val msg = "3 wrong tries reached! Locked for ${res.lockMinutes} minutes$capNote."
                        refreshPinGateUi(msg, Palette.ERROR)
                        startPinLockTickerIfNeeded()
                    }
                }
            }
        }.start()
    }

    private fun displayRotationDeg(): Int {
        val r = if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: Surface.ROTATION_0
        else @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation
        return when (r) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    private fun startFaceGate(verifyFirst: Boolean, firstTimeSetup: Boolean, managingFromStudio: Boolean) {
        faceGateActive = true
        faceManageModeActive = managingFromStudio
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        var controller: FaceLockController? = null
        controller = FaceLockController(
            context = this,
            prefs = prefs,
            displayRotationDeg = { displayRotationDeg() },
            onVerified = { who ->
                if (managingFromStudio) {
                    // Passed live Face Lock check -> now allow adding/removing faces!
                    controller?.showManageSetup(firstTime = false)
                } else {
                    PinSecurity.markFullUnlockSuccess(prefs)
                    toast("Welcome, $who ✓")
                    closeFaceGateAndOpenStudio()
                }
            },
            onVerifyFailed = { reason ->
                // NO lockout timer on Face Lock — face lighting/angles can miss occasionally!
                // Face Lock remains strictly mandatory: only a live matched face opens the studio.
                if (managingFromStudio) {
                    toast("$reason — try again in brighter light.")
                    closeFaceGateAndOpenStudio()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Face Not Matched — Try Again")
                        .setMessage("$reason\n\nDon't worry — Face Lock has NO lockout timer. Move into brighter light, hold steady, and scan again.")
                        .setCancelable(false)
                        .setPositiveButton("RETRY FACE SCAN") { _, _ ->
                            if (faceGateActive && !isDestroyed && !isFinishing) controller?.startVerify()
                        }
                        .setNegativeButton("Back to PIN") { _, _ ->
                            faceLockController?.close(); faceLockController = null
                            faceGateActive = false; faceManageModeActive = false
                            unlocked = false
                            startGate()
                        }
                        .show()
                }
            },
            onSetupDone = {
                PinSecurity.markFullUnlockSuccess(prefs)
                closeFaceGateAndOpenStudio()
            },
            onCancelManage = {
                closeFaceGateAndOpenStudio()
            }
        )
        faceLockController?.close()
        faceLockController = controller
        setContentView(controller.root)
        if (verifyFirst) {
            controller.startVerify()
        } else {
            controller.showManageSetup(firstTime = firstTimeSetup)
        }
    }

    private fun closeFaceGateAndOpenStudio() {
        faceLockController?.close()
        faceLockController = null
        faceGateActive = false
        faceManageModeActive = false
        unlocked = true
        // Wait briefly so HyperOS/Android camera HAL fully releases the front camera before preview attaches
        main.postDelayed({
            if (!isDestroyed && !isFinishing) buildStudio()
        }, 200L)
    }

    private fun openFaceManagerFromMore() {
        if (phase != "idle") {
            toast("End the live broadcast before changing Face Lock.")
            return
        }
        val openManager: () -> Unit = {
            main.removeCallbacks(ticker)
            jblServer?.stop(); jblServer = null
            if (streamReady) { runCatching { stream.release() }; streamReady = false }
            val hasFaces = FaceSecurity.enrolledCount(this) > 0
            // Wait briefly so studio camera HAL closes cleanly before Face Lock front camera opens
            main.postDelayed({
                if (!isDestroyed && !isFinishing) {
                    startFaceGate(verifyFirst = hasFaces, firstTimeSetup = false, managingFromStudio = true)
                }
            }, 200L)
        }
        if (PinSecurity.hasPin(prefs)) {
            verifyCurrentPinThen("Enter current PIN to manage Face Lock", resetLockoutOnSuccess = true) { openManager() }
        } else {
            toast("Set a Studio PIN first to protect Face Lock.")
            changePinDialog()
        }
    }

    // ─── Build Bright, Easy-to-Use Studio ───

    private fun buildStudio() {
        preparedShape = prefs.shapeMode
        preparedQuality = prefs.quality
        // Always keep Redmi Pad 2 in comfortable landscape studio desk layout (except pure vertical Shorts on phones)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        if (prefs.secureScreen) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)

        // Restore audio (host is downstairs — tablet mic stays 0% in JBL_PHONE mode!)
        AudioState.phoneVol = prefs.flt("phoneVol", 1.6f)
        AudioState.micVol = if (prefs.audioMode == AudioMode.JBL_PHONE) 0f else prefs.flt("micVol", 0f)
        AudioState.musicStreamVol = prefs.flt("musicVol", 0.35f)
        AudioState.musicSpeakerVol = prefs.flt("jblVol", 0.75f)
        AudioState.agcEnabled = prefs.bool("agc", true)
        AudioState.duckEnabled = prefs.bool("duck", true)
        AudioState.highPassEnabled = prefs.bool("hp", true)
        AudioState.musicDelayMs = prefs.int("musicDelay", 0)
        AudioState.applyMode(prefs.audioMode, prefs)

        // Encoder rotation: 0 for Wide 16:9, 90 for Wide-in-Tall & Tall 9:16
        val encRotation = if (preparedShape.isVerticalOutput) 90 else 0
        stream = MultiStream(
            this,
            arrayOf(checker(0), checker(1), checker(2)),
            null, null, null,
            createCameraSource(),
            StudioMixer()
        )
        val okV = stream.prepareVideo(preparedQuality.width, preparedQuality.height, preparedQuality.bitrate, fps = preparedQuality.fps, iFrameInterval = 2, rotation = encRotation)
        val okA = stream.prepareAudio(48_000, true, 128_000, echoCanceler = false, noiseSuppressor = false)
        if (!okV || !okA) {
            preparedQuality = QualityPreset.SAVER
            if (!stream.prepareVideo(1280, 720, 2_500_000, fps = 30, iFrameInterval = 2, rotation = encRotation) ||
                !stream.prepareAudio(48_000, true, 128_000, false, false)
            ) {
                AlertDialog.Builder(this).setTitle("Encoder error")
                    .setMessage("Close any other camera apps and reopen My Live.")
                    .setPositiveButton("Exit") { _, _ -> finish() }.show()
                return
            }
        }
        streamReady = true
        musicPlayer.setLoop(prefs.bool("musicLoop", true))
        musicPlayer.setShuffle(prefs.bool("musicShuffle", false))
        musicPlayer.setPlaylist(prefs.getPlaylist(), autoPrepare = false)
        AudioState.musicSourceMode = prefs.musicSourceMode
        syncYtState(autoPickFirst = true)
        initJblServer()

        // Root bright sunlit ivory layout with safe WindowInsets
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val sys = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }

        root.addView(buildTopBar(), LinearLayout.LayoutParams(-1, -2))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            setPadding(dp(10), dp(8), dp(10), dp(10))
            addView(buildStageColumn(), LinearLayout.LayoutParams(0, -1, 1.55f).apply { rightMargin = dp(10) })
            addView(buildControlPanel(), LinearLayout.LayoutParams(0, -1, 1.25f))
        }
        root.addView(body)

        exitSummaryOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(0xD8F8F5EE.toInt())
        }

        val outer = FrameLayout(this).apply {
            addView(root, FrameLayout.LayoutParams(-1, -1))
            addView(exitSummaryOverlay, FrameLayout.LayoutParams(-1, -1))
        }

        // Attach draggable circular "Live" AI orb & side-by-side voice walkthrough!
        aiCoach = FloatingAiCoach(
            context = this,
            prefs = prefs,
            getSnapshot = { buildCoachSnapshot() },
            onJumpTab = { selectTab(it) },
            onFixShape = { switchShape(it) },
            onRefreshCamera = {
                applyCameraSource()
                reattachPreview(previewSurface.holder)
                toast("Camera refreshed!")
            },
            onStartVoiceInput = { startAiVoiceInput() },
            onAutoFixAll = { runAiAutoFixAll() },
            onAutoFindPhone = { selectTab(1); findPhone(false) },
            onShowJblQr = { selectTab(2); showJblAppQrDialog() },
            onOpenYtSongs = { selectTab(2); setMusicSourceMode("youtube") }
        )
        aiCoach.attachTo(outer)

        setContentView(outer)

        previewSurface.holder.addCallback(previewHolderCallback)
        previewSurface.post { reattachPreview(previewSurface.holder) }
        currentScene = Scene.CAMERA
        AudioState.scene = Scene.CAMERA
        AppLog.onUpdate = { main.post { if (::logTextView.isInitialized) logTextView.text = AppLog.dump() } }

        refreshAllUi()
        main.removeCallbacks(ticker)
        main.post(ticker)

        checkOrphanBroadcasts()
        if (prefs.phoneUrl.startsWith("rtsp://")) findPhone(silentIfMissing = true)
    }

    private fun computeLiveAlert(): String {
        if (phase != "live") return ""
        val failed = active.firstOrNull { connStates[it].startsWith("failed") || connStates[it] == "wrong key" }
        if (failed != null) return "${Platform.byIndex(failed).displayName} stream ${connStates[failed]} — check network/key!"
        if (prefs.phoneUrl.isNotEmpty() && !AudioState.phoneConnected) return "iPhone camera disconnected — check upstairs iPhone!"
        if (prefs.phoneUrl.isNotEmpty() && prefs.audioMode != AudioMode.BACKUP && !AudioState.isPhoneReceivingAudio()) return "iPhone AirPods audio stopped — check AirPods upstairs!"
        if (prefs.audioMode == AudioMode.JBL_PHONE && !AudioState.isJblPhoneConnected() && (AudioState.musicPlaying || AudioState.ytPlaying)) return "JBL Android phone disconnected — reopen MyLive JBL!"
        return ""
    }

    private fun runAiAutoFixAll(): String {
        val fixes = mutableListOf<String>()
        if (prefs.audioMode == AudioMode.JBL_PHONE && AudioState.micVol > 0.01f) {
            AudioState.micVol = 0f; prefs.putFlt("micVol", 0f)
            fixes.add("set Tablet Mic to 0%")
        }
        if (!AudioState.duckEnabled) {
            AudioState.duckEnabled = true; prefs.putBool("duck", true)
            fixes.add("turned Auto-Duck ON")
        }
        if (prefs.isPlatformOn(2) && preparedShape == ShapeMode.WIDE_16_9 && phase == "idle") {
            fixes.add("switching to Wide in Tall for Instagram")
            main.postDelayed({ switchShape(ShapeMode.WIDE_IN_TALL) }, 500L)
        }
        if (!AudioState.phoneConnected && prefs.phoneUrl.startsWith("rtsp://")) {
            findPhone(true)
            fixes.add("searching Wi-Fi for upstairs iPhone")
        }
        if (fixes.isEmpty()) {
            return "All automatic fixes look good! Check any remaining item with the Go arrow."
        }
        return "Done: ${fixes.joinToString(", ")}."
    }

    private fun buildCoachSnapshot() = CoachSnapshot(
        studioName = prefs.studioName,
        phase = phase,
        ytReady = prefs.isYouTubeAutoReady() || prefs.streamKey(0).isNotEmpty(),
        fbReady = prefs.isFacebookAutoReady() || prefs.streamKey(1).isNotEmpty(),
        igReady = prefs.isInstagramAutoReady() || prefs.streamKey(2).isNotEmpty(),
        ytOn = prefs.isPlatformOn(0),
        fbOn = prefs.isPlatformOn(1),
        igOn = prefs.isPlatformOn(2),
        phoneSet = prefs.phoneUrl.isNotEmpty(),
        phoneConnected = AudioState.phoneConnected,
        phoneVoice = AudioState.isPhoneHearingVoice(),
        jblLinked = AudioState.isJblPhoneConnected(),
        jblClientType = AudioState.jblClientType,
        jblUrl = jblServer?.bridgeUrl() ?: "http://${JblWebServer.localIpv4() ?: "tablet-ip"}:8090",
        songCount = prefs.getPlaylist().size,
        ytSongCount = prefs.getYouTubeTracks().size,
        musicSourceMode = AudioState.musicSourceMode,
        musicPlaying = AudioState.musicPlaying || AudioState.ytPlaying,
        shapeMode = preparedShape,
        audioMode = prefs.audioMode,
        titleSet = prefs.str("title").isNotEmpty(),
        tabletMicOff = AudioState.micVol <= 0.01f,
        duckEnabled = AudioState.duckEnabled,
        liveAlert = computeLiveAlert()
    )

    private fun startAiVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask Live anything…")
        }
        runCatching { startActivityForResult(intent, REQ_AI_SPEECH) }
            .onFailure { toast("Voice typing not available on this tablet — type your question below!") }
    }

    private fun buildTopBar(): LinearLayout {
        phonePill = StudioUi.badge(this, "iPhone —", Palette.WARN, Palette.WARN_BG).apply {
            setOnClickListener { selectTab(1); findPhone(false) }
        }
        jblPill = StudioUi.badge(this, "JBL Ready", Palette.MUTED, Palette.CARD_ALT).apply {
            setOnClickListener { selectTab(2) }
        }
        formatPill = StudioUi.badge(this, preparedShape.shortLabel, Palette.GOLD_DARK, Palette.GOLD_TINT).apply {
            setOnClickListener { selectTab(0) }
        }
        topPlatformPills = Platform.entries.map { p ->
            StudioUi.badge(this, p.shortName, Palette.MUTED, Palette.CARD_ALT).apply {
                setOnClickListener {
                    if (phase == "idle") { prefs.setPlatformOn(p.index, !prefs.isPlatformOn(p.index)); refreshAllUi() }
                    else selectTab(0)
                }
            }
        }
        val exitBtn = StudioUi.badge(this, "Exit", Palette.CREAM, Palette.CARD_ALT).apply {
            setOnClickListener { handleBackPress() }
        }

        return StudioUi.row(this).apply {
            setBackgroundColor(Palette.SURFACE)
            elevation = dp(2).toFloat()
            setPadding(dp(14), dp(9), dp(14), dp(9))
            addView(StudioUi.label(this@MainActivity, "✦ My Live", 16f, Palette.GOLD_DARK, bold = true))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(10), 1))
            addView(phonePill)
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(6), 1))
            addView(jblPill)
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(6), 1))
            addView(formatPill)
            addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, 1f))
            topPlatformPills.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(5) }) }
            addView(exitBtn)
        }
    }

    private fun buildStageColumn(): LinearLayout {
        previewSurface = SurfaceView(this)
        demoBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }

        hudDot = StudioUi.label(this, "●", 13f, Palette.ERROR, bold = true)
        hudText = StudioUi.label(this, "LIVE 00:00:00", 12f, 0xFFFFFFFF.toInt(), bold = true)
        hudSub = StudioUi.label(this, "", 11f, 0xFFF6E7BD.toInt())
        onAirHud = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = StudioUi.rounded(0xCC1E1B16.toInt(), 10, Palette.GOLD, 1, this@MainActivity)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            addView(StudioUi.row(this@MainActivity).apply {
                addView(hudDot); addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(6), 1)); addView(hudText)
            })
            addView(hudSub)
        }

        wideFrameTopLabel = StudioUi.label(this, "✦ ${prefs.studioName}  •  Wide 16:9 inside Vertical", 10f, 0xFFF6E7BD.toInt(), bold = true).apply {
            visibility = View.GONE
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        iphoneBanner = StudioUi.label(this, "Tap here to connect upstairs iPhone camera", 12f, 0xFFFFFFFF.toInt(), bold = true).apply {
            background = StudioUi.rounded(Palette.GOLD_DARK, 18, 0, 0, this@MainActivity)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            visibility = if (prefs.phoneUrl.isEmpty()) View.VISIBLE else View.GONE
            setOnClickListener { selectTab(1) }
        }

        sceneBanner = StudioUi.label(this, "", 12f, 0xFFFFFFFF.toInt(), bold = true).apply {
            visibility = View.GONE
            background = StudioUi.rounded(0xCC1E1B16.toInt(), 20, Palette.GOLD, 1, this@MainActivity)
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }

        val frameRatio = if (preparedShape.isVerticalOutput) 9f / 16f else 16f / 9f
        aspectFrame = AspectFrameLayout(this, frameRatio).apply {
            addView(previewSurface, FrameLayout.LayoutParams(-1, -1))
            addView(demoBox, FrameLayout.LayoutParams(-1, -1))
            addView(wideFrameTopLabel, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(onAirHud, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(10), dp(26), dp(10), dp(10)) })
            addView(iphoneBanner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(10) })
            addView(sceneBanner, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
        }

        val stageWrap = FrameLayout(this).apply {
            background = StudioUi.rounded(0xFF141118.toInt(), 16, Palette.BORDER, 1, this@MainActivity)
            addView(aspectFrame, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }

        // Clean scene buttons + refresh
        sceneBtns = Scene.entries.map { sc ->
            StudioUi.button(this, sc.label, heightDp = 40) { switchScene(sc) }.apply {
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
            }
        }
        val refreshCamBtn = StudioUi.button(this, "↻", heightDp = 40) {
            if (currentScene == Scene.CAMERA) applyCameraSource()
            reattachPreview(previewSurface.holder)
            toast("Camera refreshed")
        }.apply {
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(dp(44), -2).apply { leftMargin = dp(2) }
        }
        val sceneRow = StudioUi.row(this).apply {
            setPadding(0, dp(7), 0, dp(3))
            sceneBtns.forEach { addView(it) }
            addView(refreshCamBtn)
        }

        // Simple bottom action bar: Mute | Music | Record | Big GO LIVE button
        muteBtn = StudioUi.button(this, "Sound On", heightDp = 50) { toggleMute() }.apply {
            textSize = 12f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(5) }
        }
        musicBtn = StudioUi.button(this, "Music ▶", heightDp = 50) {
            if (AudioState.musicSourceMode == "youtube") {
                if (prefs.getYouTubeTracks().isEmpty()) { toast("Add a YouTube link in the Sound tab first"); selectTab(2) }
                else ytToggle()
            } else {
                if (prefs.getPlaylist().isEmpty()) { toast("Add a song in the Sound tab first"); selectTab(2) }
                else musicPlayer.togglePlayPause()
            }
        }.apply {
            textSize = 12f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(5) }
        }
        recBtn = StudioUi.button(this, "Record Off", heightDp = 50) { toggleRecordButton() }.apply {
            textSize = 12f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) }
        }
        liveBtn = StudioUi.button(this, "GO LIVE", primary = true, heightDp = 52) {
            when (phase) {
                "idle" -> confirmGoLive()
                "preparing" -> toast("Preparing broadcast…")
                "outro" -> stopAll(false)
                "stopping" -> toast("Ending broadcast…")
                else -> confirmEndLive()
            }
        }.apply {
            textSize = 16f; layoutParams = LinearLayout.LayoutParams(0, -2, 1.9f)
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(stageWrap)
            addView(sceneRow)
            addView(StudioUi.row(this@MainActivity).apply {
                setPadding(0, dp(3), 0, 0)
                addView(muteBtn); addView(musicBtn); addView(recBtn); addView(liveBtn)
            })
        }
    }

    private fun buildControlPanel(): LinearLayout {
        val tabNames = listOf("Live", "Devices", "Sound", "Accounts", "More")
        tabBtns = tabNames.mapIndexed { idx, name ->
            StudioUi.button(this, name, heightDp = 40) { selectTab(idx) }.apply {
                textSize = 12f
                setPadding(dp(4), dp(4), dp(4), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
            }
        }
        val tabBar = StudioUi.row(this).apply {
            setPadding(dp(6), dp(6), dp(6), dp(4))
            tabBtns.forEach { addView(it) }
        }

        liveTabContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        devicesTabContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val soundTab = buildSoundTab()
        accountsTabContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val moreTab = buildMoreTab()

        tabPages = listOf(liveTabContainer, devicesTabContainer, soundTab, accountsTabContainer, moreTab)
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(72)) // breathing room for floating AI button
            tabPages.forEach { addView(it) }
        }
        panelScroll = ScrollView(this).apply { addView(holder); layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }
        selectTab(activeTabIndex)

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = StudioUi.rounded(Palette.SURFACE, 18, Palette.BORDER, 1, this@MainActivity)
            elevation = dp(2).toFloat()
            addView(tabBar)
            addView(panelScroll)
        }
    }

    private fun selectTab(idx: Int) {
        activeTabIndex = idx.coerceIn(0, 4)
        tabPages.forEachIndexed { i, v -> v.visibility = if (i == activeTabIndex) View.VISIBLE else View.GONE }
        tabBtns.forEachIndexed { i, b ->
            val sel = i == activeTabIndex
            b.setTextColor(if (sel) 0xFFFFFFFF.toInt() else Palette.CREAM)
            b.background = if (sel) StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 10, this)
            else StudioUi.rounded(Palette.CARD_ALT, 10, Palette.BORDER, 1, this)
        }
    }

    // ─── Tab 1: Simple Live Home ───

    private fun rebuildLiveTab() {
        liveTabContainer.removeAllViews()

        // Step 0: 1-Tap Class Presets (Meditation, Zumba, Yoga Flow + Custom!)
        val presets = prefs.getClassPresets()
        val activePreset = presets.firstOrNull { it.id == prefs.activePresetId }
        liveTabContainer.addView(StudioUi.sectionTitle(this, "Class Presets (1-Tap Title, Photo, Details & Songs)"))
        val presetCard = StudioUi.card(this, Palette.GOLD_TINT, Palette.GOLD, 10)
        // Wrap preset chips neatly in rows of 3
        presets.chunked(3).forEach { rowItems ->
            presetCard.addView(StudioUi.row(this).apply {
                setPadding(0, 0, 0, dp(4))
                rowItems.forEachIndexed { idx, preset ->
                    val isSel = preset.id == prefs.activePresetId
                    addView(StudioUi.button(this@MainActivity, preset.name, primary = isSel, heightDp = 38) {
                        applyClassPreset(preset)
                    }.apply {
                        textSize = 11f
                        setPadding(dp(4), dp(2), dp(4), dp(2))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                            if (idx < rowItems.lastIndex) rightMargin = dp(4)
                        }
                    })
                }
                repeat(3 - rowItems.size) {
                    addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, 1f))
                }
            })
        }
        val activeSummary = if (activePreset != null) {
            "Active: ${activePreset.name} • ${if (activePreset.thumbUri.isNotEmpty()) "Photo ✓" else "No photo"} • ${activePreset.fileTracks.size + activePreset.ytTracks.size} song(s)"
        } else {
            "Tap a preset above (e.g. Meditation / Zumba) to load everything in 1 click."
        }
        presetCard.addView(StudioUi.label(this, activeSummary, 11f, Palette.MUTED).apply { setPadding(dp(2), dp(2), dp(2), dp(4)) })
        presetCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, if (activePreset != null) "Update '${activePreset.name}'" else "Save Current", heightDp = 34) {
                if (activePreset != null) updatePresetFromCurrent(activePreset) else saveNewPresetDialog()
            }.apply {
                textSize = 10f
                layoutParams = LinearLayout.LayoutParams(0, -2, 1.25f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "+ New Preset", heightDp = 34) {
                saveNewPresetDialog()
            }.apply {
                textSize = 10f
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Manage", heightDp = 34) {
                managePresetsDialog()
            }.apply {
                textSize = 10f
                layoutParams = LinearLayout.LayoutParams(0, -2, 0.85f)
            })
        })
        liveTabContainer.addView(presetCard)

        // Step 1: Platforms
        liveTabContainer.addView(StudioUi.sectionTitle(this, "Step 1 — Where to go live?"))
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
                addView(StudioUi.button(this@MainActivity, label, primary = isMatch, heightDp = 36) {
                    if (phase != "idle") { toast("End the live first"); return@button }
                    for (i in 0..2) prefs.setPlatformOn(i, i in list)
                    refreshAllUi()
                }.apply {
                    textSize = 11f
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
                })
            }
        })

        Platform.entries.forEach { p ->
            val enabled = prefs.isPlatformOn(p.index)
            val isAuto = isAutoReady(p.index)
            val hasKey = prefs.streamKey(p.index).isNotEmpty()
            val card = StudioUi.card(
                this,
                if (enabled) Palette.GOLD_TINT else Palette.CARD,
                if (enabled) Palette.GOLD else Palette.BORDER,
                10
            )
            val badgeTxt: String; val badgeFg: Int; val badgeBg: Int
            when {
                isAuto -> { badgeTxt = "Ready ✓"; badgeFg = Palette.LIVE; badgeBg = Palette.LIVE_BG }
                hasKey -> { badgeTxt = "Key Saved"; badgeFg = Palette.WARN; badgeBg = Palette.WARN_BG }
                enabled -> { badgeTxt = "Set Up"; badgeFg = Palette.ERROR; badgeBg = Palette.ERROR_BG }
                else -> { badgeTxt = "Off"; badgeFg = Palette.MUTED; badgeBg = Palette.CARD_ALT }
            }
            card.addView(StudioUi.row(this).apply {
                addView(StudioUi.label(this@MainActivity, p.displayName, 14f, if (enabled) Palette.CREAM else Palette.MUTED, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(StudioUi.badge(this@MainActivity, badgeTxt, badgeFg, badgeBg))
            })
            val sub = if (phase == "idle") {
                if (enabled) "Will go live • ${prefs.visibility(p.index)}" else "Tap to turn ON"
            } else if (p.index !in active) "Not selected"
            else "${connStates[p.index]}${if (viewers[p.index] > 0) " • 👁 ${viewers[p.index]}" else ""}${if (apiStates[p.index].isNotEmpty()) " • ${apiStates[p.index]}" else ""}"
            card.addView(StudioUi.label(this, sub, 11f, Palette.MUTED))
            if (phase == "idle") card.setOnClickListener { prefs.setPlatformOn(p.index, !enabled); refreshAllUi() }
            liveTabContainer.addView(card)
        }

        // Step 2: Screen Shape (Wide 16:9 | Wide in Tall | Tall Shorts/Reels)
        liveTabContainer.addView(StudioUi.sectionTitle(this, "Step 2 — Screen shape"))
        val shapeCard = StudioUi.card(this)
        shapeCard.addView(StudioUi.row(this).apply {
            ShapeMode.entries.forEach { sm ->
                val sel = sm == preparedShape
                addView(StudioUi.button(this@MainActivity, sm.shortLabel, primary = sel, heightDp = 38) {
                    switchShape(sm)
                }.apply {
                    textSize = 11f
                    setPadding(dp(4), dp(2), dp(4), dp(2))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
                })
            }
        })
        shapeCard.addView(StudioUi.label(this, preparedShape.desc, 11f, Palette.MUTED).apply { setPadding(dp(2), dp(4), dp(2), 0) })
        if (prefs.isPlatformOn(2) && preparedShape == ShapeMode.WIDE_16_9) {
            shapeCard.addView(StudioUi.label(
                this,
                "💡 Instagram tip: Tap 'Wide in Tall' above so the full wide 16:9 class fits neatly on Instagram without cutting off sides!",
                11f, Palette.WARN, bold = true
            ).apply { setPadding(dp(2), dp(6), dp(2), 0) })
        }
        liveTabContainer.addView(shapeCard)

        // Step 3: Title, Description, Thumbnail & Viewer Preview
        liveTabContainer.addView(StudioUi.sectionTitle(this, "Step 3 — Title, Description & Thumbnail"))
        val detCard = StudioUi.card(this)
        val curTitle = prefs.str("title").ifEmpty { "Tap 'Title' to write today's class name" }
        val curDesc = prefs.str("desc")
        detCard.addView(StudioUi.label(this, curTitle, 13f, Palette.CREAM, bold = true))
        if (curDesc.isNotEmpty()) {
            detCard.addView(StudioUi.label(this, curDesc.take(90) + if (curDesc.length > 90) "…" else "", 11f, Palette.MUTED).apply {
                setPadding(0, dp(2), 0, 0)
            })
        }
        val sharedThumb = prefs.str("thumb")
        if (sharedThumb.isNotEmpty()) {
            runCatching {
                detCard.addView(ImageView(this).apply {
                    adjustViewBounds = true; maxHeight = dp(105); setImageURI(Uri.parse(sharedThumb))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(4) }
                    setOnClickListener { pickDocument(REQ_THUMB_SHARED, "image/*") }
                })
            }
        }
        detCard.addView(StudioUi.row(this).apply {
            setPadding(0, dp(6), 0, 0)
            addView(StudioUi.button(this@MainActivity, "Title", heightDp = 36) { editPlatformDetails(-1) }.apply {
                textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Description", heightDp = 36) { editDescription() }.apply {
                textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, -2, 1.15f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Thumbnail", heightDp = 36) { pickDocument(REQ_THUMB_SHARED, "image/*") }.apply {
                textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, -2, 1.1f)
            })
        })
        detCard.addView(StudioUi.row(this).apply {
            setPadding(0, dp(4), 0, 0)
            addView(StudioUi.button(this@MainActivity, "Per-Platform (YT/FB/IG)", heightDp = 34) {
                AlertDialog.Builder(this@MainActivity).setTitle("Customize per platform")
                    .setItems(arrayOf("YouTube title / thumbnail / audience", "Facebook title / thumbnail / audience", "Instagram title / thumbnail / audience")) { _, n ->
                        editPlatformDetails(n)
                    }.setNegativeButton("Close", null).show()
            }.apply { textSize = 10f; layoutParams = LinearLayout.LayoutParams(0, -2, 1.15f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Schedule (YT/FB)", heightDp = 34) { openSchedulePicker() }.apply {
                textSize = 10f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
        })
        // 1-Tap Realistic Viewer Screen Preview
        detCard.addView(StudioUi.label(this, "Preview how viewers see your live:", 11f, Palette.GOLD_DARK, bold = true).apply {
            setPadding(dp(2), dp(8), dp(2), dp(2))
        })
        detCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Preview YT", heightDp = 34) { demo(0) }.apply { textSize = 10f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(3) } })
            addView(StudioUi.button(this@MainActivity, "Preview FB", heightDp = 34) { demo(1) }.apply { textSize = 10f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(3) } })
            addView(StudioUi.button(this@MainActivity, "Preview IG", heightDp = 34) { demo(2) }.apply { textSize = 10f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(3) } })
            addView(StudioUi.button(this@MainActivity, "Off", heightDp = 34) { demo(-1) }.apply { textSize = 10f; layoutParams = LinearLayout.LayoutParams(0, -2, 0.65f) })
        })
        liveTabContainer.addView(detCard)

        if (prefs.scheduledYtBroadcastId.isNotEmpty() || prefs.scheduledFbLiveId.isNotEmpty()) {
            val sc = StudioUi.card(this, Palette.WARN_BG, Palette.WARN, 10)
            sc.addView(StudioUi.label(this, "Scheduled live ready — starts when you tap GO LIVE", 12f, Palette.WARN, bold = true))
            sc.addView(StudioUi.button(this, "Cancel Scheduled", heightDp = 36) { cancelScheduledDialog() })
            liveTabContainer.addView(sc)
        }
    }

    private fun applyClassPreset(preset: ClassPreset) {
        if (phase != "idle") { toast("End the live before switching preset"); return }
        prefs.activePresetId = preset.id
        if (preset.title.isNotEmpty()) {
            prefs.putStr("title", preset.title)
            for (i in 0..2) prefs.remove("title$i")
        }
        prefs.putStr("desc", preset.description)
        if (preset.thumbUri.isNotEmpty()) {
            prefs.putStr("thumb", preset.thumbUri)
            for (i in 0..2) prefs.remove("thumb$i")
        }
        for (i in 0..2) prefs.setPlatformOn(i, i in preset.platforms)
        if (preset.fileTracks.isNotEmpty()) {
            prefs.setPlaylist(preset.fileTracks)
            musicPlayer.setPlaylist(preset.fileTracks, autoPrepare = false)
        }
        if (preset.ytTracks.isNotEmpty()) {
            prefs.setYouTubeTracks(preset.ytTracks)
            syncYtState(autoPickFirst = true)
            AudioState.ytRev++
        }
        setMusicSourceMode(preset.musicSourceMode)
        toast("Loaded '${preset.name}' ✓ (title, photo, details & songs)")
        val targetShape = ShapeMode.fromId(preset.shapeModeId, preset.shapeModeId == ShapeMode.TALL_9_16.id)
        if (targetShape != preparedShape) {
            prefs.shapeMode = targetShape
            restartStudio()
        } else {
            refreshAllUi()
            refreshMusicUi()
        }
    }

    private fun updatePresetFromCurrent(existing: ClassPreset) {
        val updated = existing.copy(
            title = prefs.str("title").ifEmpty { existing.title },
            description = prefs.str("desc"),
            thumbUri = prefs.str("thumb"),
            shapeModeId = preparedShape.id,
            musicSourceMode = prefs.musicSourceMode,
            fileTracks = prefs.getPlaylist(),
            ytTracks = prefs.getYouTubeTracks(),
            platforms = (0..2).filter { prefs.isPlatformOn(it) }.ifEmpty { listOf(0, 1, 2) }
        )
        val list = prefs.getClassPresets().map { if (it.id == existing.id) updated else it }
        prefs.setClassPresets(list)
        toast("Saved current title, description, thumbnail & songs into '${existing.name}' ✓")
        refreshAllUi()
    }

    private fun saveNewPresetDialog() {
        val nameInput = EditText(this).apply {
            hint = "Preset name (e.g. Meditation, Zumba, Pranayama)"
            setTextColor(Palette.CREAM)
            setHintTextColor(Palette.MUTED)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(StudioUi.label(this@MainActivity, "Saves your current Title, Description, Thumbnail, Platforms, Screen Shape, Saved Songs & YouTube Songs as a 1-tap preset.", 11f, Palette.MUTED))
            addView(nameInput)
        }
        AlertDialog.Builder(this)
            .setTitle("Create New Class Preset")
            .setView(box)
            .setPositiveButton("SAVE PRESET") { _, _ ->
                val name = nameInput.text.toString().trim()
                if (name.isEmpty()) { toast("Enter a preset name"); return@setPositiveButton }
                val newPreset = ClassPreset(
                    id = "p_${System.currentTimeMillis()}",
                    name = name.take(22),
                    title = prefs.str("title").ifEmpty { "$name • Live Class" },
                    description = prefs.str("desc"),
                    thumbUri = prefs.str("thumb"),
                    shapeModeId = preparedShape.id,
                    musicSourceMode = prefs.musicSourceMode,
                    fileTracks = prefs.getPlaylist(),
                    ytTracks = prefs.getYouTubeTracks(),
                    platforms = (0..2).filter { prefs.isPlatformOn(it) }.ifEmpty { listOf(0, 1, 2) }
                )
                prefs.setClassPresets(prefs.getClassPresets() + newPreset)
                prefs.activePresetId = newPreset.id
                toast("Created preset '${newPreset.name}' ✓")
                refreshAllUi()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun managePresetsDialog() {
        val list = prefs.getClassPresets()
        if (list.isEmpty()) { saveNewPresetDialog(); return }
        val labels = list.map { p ->
            "${p.name} (${p.fileTracks.size} saved • ${p.ytTracks.size} YT${if (p.thumbUri.isNotEmpty()) " • Photo ✓" else ""})"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Manage Class Presets")
            .setItems(labels) { _, i ->
                val p = list[i]
                val opts = mutableListOf("Apply '${p.name}' Now", "Overwrite with Current Studio", "Rename")
                if (p.fileTracks.isNotEmpty()) opts.add("Preview Songs (${p.fileTracks.size})")
                opts.add("Delete '${p.name}'")
                AlertDialog.Builder(this)
                    .setTitle(p.name)
                    .setMessage("Title: ${p.title.ifEmpty { "—" }}\nShape: ${ShapeMode.fromId(p.shapeModeId, false).shortLabel}\nThumbnail: ${if (p.thumbUri.isNotEmpty()) "Saved ✓" else "Not set yet"}\nSaved Songs: ${p.fileTracks.size} | YouTube Songs: ${p.ytTracks.size}")
                    .setItems(opts.toTypedArray()) { _, act ->
                        when (opts[act]) {
                            "Apply '${p.name}' Now" -> applyClassPreset(p)
                            "Overwrite with Current Studio" -> updatePresetFromCurrent(p)
                            "Rename" -> askText("New name for ${p.name}", 0, p.name) { n ->
                                if (n.isNotEmpty()) {
                                    prefs.setClassPresets(prefs.getClassPresets().map { if (it.id == p.id) it.copy(name = n.take(22)) else it })
                                    refreshAllUi()
                                }
                            }
                            "Delete '${p.name}'" -> {
                                prefs.setClassPresets(prefs.getClassPresets().filterNot { it.id == p.id })
                                if (prefs.activePresetId == p.id) prefs.activePresetId = ""
                                toast("Deleted '${p.name}'")
                                refreshAllUi()
                            }
                            else -> previewPresetSongsDialog(p)
                        }
                    }.setNegativeButton("Close", null).show()
            }
            .setPositiveButton("+ New Preset") { _, _ -> saveNewPresetDialog() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun previewPresetSongsDialog(p: ClassPreset) {
        val names = p.fileTracks.mapIndexed { idx, t ->
            val playing = musicPlayer.previewingUri == t.uri
            "${if (playing) "■ Stop: " else "▶ Preview: "}${idx + 1}. ${t.title}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Preview '${p.name}' Songs (Private)")
            .setItems(names) { _, i ->
                musicPlayer.previewTrack(p.fileTracks[i].uri)
            }
            .setPositiveButton("Stop Preview") { _, _ -> musicPlayer.stopPreview() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun switchShape(mode: ShapeMode) {
        if (phase != "idle") { toast("End the live before changing screen shape"); return }
        if (mode == preparedShape) return
        prefs.shapeMode = mode
        restartStudio()
    }

    // ─── Tab 2: Devices (Upstairs iPhone + Welcome/Ending Screens) ───

    private fun rebuildDevicesTab() {
        devicesTabContainer.removeAllViews()
        devicesTabContainer.addView(StudioUi.sectionTitle(this, "Upstairs iPhone Camera (With Teacher's AirPods)"))
        val guide = StudioUi.card(this, Palette.INFO_BG, Palette.INFO, 10)
        guide.addView(StudioUi.label(
            this,
            "1. Plug iPhone into a charger upstairs & keep unlocked.\n" +
                "2. Connect AirPods to the iPhone (NOT this tablet).\n" +
                "3. Open free 'RTSP Camera' (suhong kim) → 1080p → tap Start.\n" +
                "4. Tap Scan QR or Auto-Find below.",
            12f, Palette.CREAM
        ))
        devicesTabContainer.addView(guide)

        val camCard = StudioUi.card(this)
        val phoneUrl = prefs.phoneUrl
        phoneStatusCardText = StudioUi.label(
            this,
            if (phoneUrl.isEmpty()) "Not connected yet — showing temporary tablet camera" else "${AudioState.phoneStatus}\n$phoneUrl",
            12f, if (AudioState.phoneConnected) Palette.LIVE else Palette.WARN, bold = true
        )
        camCard.addView(phoneStatusCardText)
        camCard.addView(StudioUi.row(this).apply {
            setPadding(0, dp(6), 0, 0)
            addView(StudioUi.button(this@MainActivity, "Scan QR", primary = true, heightDp = 42) {
                if (phase == "idle") scanQr() else toast("End live first")
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Auto-Find", heightDp = 42) { findPhone(false) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Type IP", heightDp = 42) {
                if (phase == "idle") editPhoneAddress() else toast("End live first")
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        camCard.addView(StudioUi.button(this, "Rotate iPhone Picture: ${prefs.cameraRotation}°", heightDp = 38) {
            prefs.cameraRotation = (prefs.cameraRotation + 90) % 360
            if (currentScene == Scene.CAMERA) applyCameraSource()
            rebuildDevicesTab()
        })
        devicesTabContainer.addView(camCard)

        devicesTabContainer.addView(StudioUi.sectionTitle(this, "Welcome, Pause & Ending Screens"))
        val slateCard = StudioUi.card(this)
        val hasIntro = prefs.str("intro").isNotEmpty()
        val hasOutro = prefs.str("outro").isNotEmpty()
        slateCard.addView(StudioUi.label(
            this,
            "Welcome: ${if (hasIntro) "Your Video" else "Built-in Screen (${prefs.introSeconds}s)"}\n" +
                "Ending: ${if (hasOutro) "Your Video" else "Namaste Screen (${prefs.outroSeconds}s)"}",
            12f, Palette.CREAM
        ))
        slateCard.addView(StudioUi.row(this).apply {
            setPadding(0, dp(6), 0, 0)
            addView(StudioUi.button(this@MainActivity, "Intro Video", heightDp = 38) { pickDocument(REQ_INTRO, "video/*") }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "Ending Video", heightDp = 38) { pickDocument(REQ_OUTRO, "video/*") }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            })
            addView(StudioUi.button(this@MainActivity, "BG Photo", heightDp = 38) { pickDocument(REQ_SLATE_IMG, "image/*") }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
        })
        slateCard.addView(StudioUi.button(this, "Edit Welcome & Ending Text", heightDp = 38) { editSlateSettings() })
        if (hasIntro || hasOutro || prefs.slateImageUri.isNotEmpty()) {
            slateCard.addView(StudioUi.button(this, "Reset to Built-in Screens", heightDp = 36) {
                prefs.remove("intro"); prefs.remove("outro"); prefs.remove("slateImg")
                toast("Using built-in studio screens"); rebuildDevicesTab()
            })
        }
        devicesTabContainer.addView(slateCard)
    }

    // ─── Tab 3: ULTRA-SIMPLE Sound Tab (Built for Host Downstairs + JBL Upstairs!) ───

    private fun buildSoundTab(): LinearLayout {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Simple 2-bar live check
        col.addView(StudioUi.sectionTitle(this, "Sound Check (Green = Working!)"))
        val vuCard = StudioUi.card(this)
        vuPhone = VuMeterView(this)
        vuMusic = VuMeterView(this)
        vuVoiceStatus = StudioUi.label(this, "Waiting for teacher's AirPods…", 11f, Palette.MUTED)
        vuCard.addView(StudioUi.label(this, "Teacher's Voice (AirPods on iPhone)", 12f, Palette.CREAM, bold = true))
        vuCard.addView(vuPhone, LinearLayout.LayoutParams(-1, dp(12)).apply { topMargin = dp(3); bottomMargin = dp(2) })
        vuCard.addView(vuVoiceStatus)
        vuCard.addView(StudioUi.label(this, "Background Music (Online Stream)", 12f, Palette.CREAM, bold = true).apply { setPadding(0, dp(8), 0, 0) })
        vuCard.addView(vuMusic, LinearLayout.LayoutParams(-1, dp(12)).apply { topMargin = dp(3) })
        col.addView(vuCard)

        // 2 super easy volume sliders!
        col.addView(StudioUi.sectionTitle(this, "Easy Volume Controls"))
        val volCard = StudioUi.card(this)
        val (pRow, pSeek) = StudioUi.sliderRow(this, "Teacher's Voice Loudness", (AudioState.phoneVol * 100).toInt(), 400, { "$it%" },
            { AudioState.phoneVol = it / 100f }, { prefs.putFlt("phoneVol", it / 100f) })
        val (muRow, muSeek) = StudioUi.sliderRow(this, "Music Loudness (For Viewers)", (AudioState.musicStreamVol * 100).toInt(), 200, { "$it%" },
            { AudioState.musicStreamVol = it / 100f }, { prefs.putFlt("musicVol", it / 100f) })
        val (jblRow, _) = StudioUi.sliderRow(this, "Music Loudness (On JBL Speaker)", (AudioState.musicSpeakerVol * 100).toInt(), 100, { "$it%" },
            { musicPlayer.setSpeakerVolume(it / 100f) }, { prefs.putFlt("jblVol", it / 100f) })
        volCard.addView(pRow)
        volCard.addView(muRow)
        volCard.addView(jblRow)
        volCard.addView(StudioUi.switchRow(this, "Lower Music When Teacher Speaks", "Keeps the teacher's voice clear automatically", AudioState.duckEnabled) {
            AudioState.duckEnabled = it; prefs.putBool("duck", it)
        })
        col.addView(volCard)

        // JBL Android Phone Link WITH Live Scannable QR Code + Companion App QR!
        col.addView(StudioUi.sectionTitle(this, "Connect JBL Android Phone (Scan QR)"))
        val jblCard = StudioUi.card(this, Palette.GOLD_TINT, Palette.GOLD, 12)
        jblStatusText = StudioUi.label(this, "Waiting for JBL Android phone…", 13f, Palette.WARN, bold = true)
        val initUrl = jblServer?.bridgeUrl() ?: "http://${JblWebServer.localIpv4() ?: "tablet-ip"}:8090"
        jblLinkText = StudioUi.label(this, initUrl, 13f, Palette.CREAM, bold = true)
        jblQrImage = ImageView(this).apply {
            background = StudioUi.rounded(0xFFFFFFFF.toInt(), 12, Palette.BORDER, 1, this@MainActivity)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(120), dp(120)).apply { rightMargin = dp(12) }
        }
        updateJblQrIfNeeded(initUrl)
        jblCard.addView(StudioUi.row(this).apply {
            addView(jblQrImage)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                addView(jblStatusText)
                addView(StudioUi.label(this@MainActivity, "Scan this QR with the upstairs Android phone (or open the MyLive JBL app — it auto-connects!).", 11f, Palette.MUTED).apply {
                    setPadding(0, dp(3), 0, dp(4))
                })
                addView(jblLinkText)
            })
        })
        jblCard.addView(StudioUi.row(this).apply {
            setPadding(0, dp(8), 0, 0)
            addView(StudioUi.button(this@MainActivity, "Get JBL App (QR)", primary = true, heightDp = 38) {
                showJblAppQrDialog()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1.3f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Copy Link", heightDp = 38) {
                val url = jblServer?.bridgeUrl() ?: "http://${JblWebServer.localIpv4() ?: "tablet-ip"}:8090"
                copyText("JBL Link", url); toast("Copied: $url")
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 0.9f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "↻", heightDp = 38) {
                val u = jblServer?.bridgeUrl() ?: "Connect Wi-Fi first"
                jblLinkText.text = u
                if (u.startsWith("http://")) updateJblQrIfNeeded(u, force = true)
            }.apply { layoutParams = LinearLayout.LayoutParams(dp(42), -2) })
        })
        col.addView(jblCard)

        // Flexible Dual Music Deck (Saved MP3/M4A Files OR YouTube Links / Playlists!)
        col.addView(StudioUi.sectionTitle(this, "Music for Class (Flexible: Files + YouTube)"))
        val plCard = StudioUi.card(this)
        srcFilesBtn = StudioUi.button(this, "Saved Songs (Live Best)", primary = prefs.musicSourceMode == "files", heightDp = 36) {
            setMusicSourceMode("files")
        }.apply { textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } }
        srcYtBtn = StudioUi.button(this, "YouTube Songs", primary = prefs.musicSourceMode == "youtube", heightDp = 36) {
            setMusicSourceMode("youtube")
        }.apply { textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        plCard.addView(StudioUi.row(this).apply {
            setPadding(0, 0, 0, dp(6))
            addView(srcFilesBtn); addView(srcYtBtn)
        })

        // Saved Song Files Deck
        musicNowPlayingText = StudioUi.label(this, "No songs added yet", 12f, Palette.GOLD_DARK, bold = true)
        playlistContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        savedDeckBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(StudioUi.label(this@MainActivity, "Best for live! Heard on BOTH JBL speaker AND online viewers with zero copyright muting.", 11f, Palette.MUTED).apply { setPadding(0, 0, 0, dp(4)) })
            addView(musicNowPlayingText)
            addView(StudioUi.row(this@MainActivity).apply {
                setPadding(0, dp(6), 0, dp(4))
                addView(StudioUi.button(this@MainActivity, "⏮", heightDp = 40) { musicPlayer.prev() }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 0.8f).apply { rightMargin = dp(4) } })
                addView(StudioUi.button(this@MainActivity, "Play / Pause", primary = true, heightDp = 40) { setMusicSourceMode("files"); musicPlayer.togglePlayPause() }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1.8f).apply { rightMargin = dp(4) } })
                addView(StudioUi.button(this@MainActivity, "⏭", heightDp = 40) { musicPlayer.next() }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 0.8f) })
            })
            addView(StudioUi.row(this@MainActivity).apply {
                addView(StudioUi.button(this@MainActivity, "+ Add Song Files", heightDp = 38) {
                    pickDocument(REQ_MUSIC, "audio/*", multiple = true)
                }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1.2f).apply { rightMargin = dp(4) } })
                addView(StudioUi.button(this@MainActivity, "YouTube Free Library", heightDp = 38) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://studio.youtube.com"))) }
                }.apply { textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, -2, 1.1f) })
            })
            addView(playlistContainer)
        }

        // Official YouTube Songs / Playlists Deck
        ytNowPlayingText = StudioUi.label(this, "No YouTube songs yet", 12f, Palette.GOLD_DARK, bold = true)
        ytPlaylistContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ytDeckBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(StudioUi.label(this@MainActivity, "Plays on the upstairs JBL phone using the official YouTube player. Note: viewers hear room music via AirPods. For direct stream audio without copyright mute, use Saved Songs.", 11f, Palette.MUTED).apply { setPadding(0, 0, 0, dp(4)) })
            addView(ytNowPlayingText)
            addView(StudioUi.row(this@MainActivity).apply {
                setPadding(0, dp(6), 0, dp(4))
                addView(StudioUi.button(this@MainActivity, "⏮", heightDp = 40) { ytPrev() }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 0.8f).apply { rightMargin = dp(4) } })
                addView(StudioUi.button(this@MainActivity, "Play / Pause", primary = true, heightDp = 40) { ytToggle() }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1.8f).apply { rightMargin = dp(4) } })
                addView(StudioUi.button(this@MainActivity, "⏭", heightDp = 40) { ytNext() }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 0.8f) })
            })
            addView(StudioUi.row(this@MainActivity).apply {
                addView(StudioUi.button(this@MainActivity, "Find on YouTube", primary = true, heightDp = 38) {
                    openYouTubeSongPickerDialog()
                }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1.3f).apply { rightMargin = dp(4) } })
                addView(StudioUi.button(this@MainActivity, "+ Paste Link", heightDp = 38) {
                    addYouTubeSongDialog()
                }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
            })
            addView(ytPlaylistContainer)
        }

        plCard.addView(savedDeckBox)
        plCard.addView(ytDeckBox)
        col.addView(plCard)

        // Optional collapsed Advanced Sound panel (keeps UI ultra-clean!)
        val advBox = StudioUi.card(this).apply { visibility = if (showAdvancedSound) View.VISIBLE else View.GONE }
        advBox.addView(StudioUi.label(this, "Only change these if needed:", 11f, Palette.MUTED).apply { setPadding(0, 0, 0, dp(4)) })
        val modeBtns = AudioMode.entries.map { mode ->
            StudioUi.button(this@MainActivity, mode.label, heightDp = 34) {
                prefs.audioMode = mode
                AudioState.applyMode(mode, prefs)
                pSeek.progress = (AudioState.phoneVol * 100).toInt().coerceIn(0, 400)
                muSeek.progress = (AudioState.musicStreamVol * 100).toInt().coerceIn(0, 200)
                musicPlayer.refreshMute()
                toast("Mode: ${mode.label}")
            }.apply { textSize = 10f; layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), 0, dp(2), 0) } }
        }
        advBox.addView(StudioUi.row(this).apply { modeBtns.take(2).forEach { addView(it) } })
        advBox.addView(StudioUi.row(this).apply { modeBtns.drop(2).forEach { addView(it) } })
        val (mRow, _) = StudioUi.sliderRow(this, "This Tablet's Mic (Keep 0% Downstairs!)", (AudioState.micVol * 100).toInt(), 200, { "$it%" },
            { AudioState.micVol = it / 100f }, { prefs.putFlt("micVol", it / 100f) })
        val (dRow, _) = StudioUi.sliderRow(this, "Beat Sync Delay (Match iPhone Video)", AudioState.musicDelayMs, 500, { "$it ms" },
            { AudioState.musicDelayMs = it }, { prefs.putInt("musicDelay", it) })
        advBox.addView(mRow)
        advBox.addView(dRow)
        advBox.addView(StudioUi.switchRow(this, "Auto Boost Quiet Voice", "Makes soft teacher voice clearer", AudioState.agcEnabled) {
            AudioState.agcEnabled = it; prefs.putBool("agc", it)
        })
        advBox.addView(StudioUi.switchRow(this, "Keep Tablet Quiet in JBL Mode", "Plays sound only on JBL upstairs", prefs.jblBridgeMuteTablet) {
            prefs.jblBridgeMuteTablet = it
            if (prefs.audioMode == AudioMode.JBL_PHONE) AudioState.jblBridgeMuteTablet = it
            musicPlayer.refreshMute()
        })
        advBox.addView(StudioUi.switchRow(this, "Remove Fan / AC Rumble", "80 Hz low-noise filter", AudioState.highPassEnabled) {
            AudioState.highPassEnabled = it; prefs.putBool("hp", it)
        })

        col.addView(StudioUi.button(this, if (showAdvancedSound) "Hide Advanced Sound ▲" else "Advanced Sound Options ▼", heightDp = 36) {
            showAdvancedSound = !showAdvancedSound
            advBox.visibility = if (showAdvancedSound) View.VISIBLE else View.GONE
        })
        col.addView(advBox)

        refreshMusicUi()
        return col
    }

    private fun updateJblQrIfNeeded(url: String, force: Boolean = false) {
        if (!::jblQrImage.isInitialized || (!force && url == lastQrUrl) || !url.startsWith("http://")) return
        lastQrUrl = url
        QrUtils.makeQrBitmap(url, 400)?.let { jblQrImage.setImageBitmap(it) }
    }

    private fun showJblAppQrDialog() {
        val apkUrl = JblWebServer.JBL_APK_DOWNLOAD_URL
        val qr = QrUtils.makeQrBitmap(apkUrl, 512)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
            addView(StudioUi.label(this@MainActivity, "Scan this QR with your upstairs Android phone camera to download & install the MyLive JBL companion app:", 13f, Palette.CREAM).apply {
                gravity = Gravity.CENTER
            })
            if (qr != null) {
                addView(ImageView(this@MainActivity).apply {
                    setImageBitmap(qr)
                    layoutParams = LinearLayout.LayoutParams(dp(210), dp(210)).apply { topMargin = dp(12); bottomMargin = dp(8) }
                })
            }
            addView(StudioUi.label(this@MainActivity, "Once installed, just open MyLive JBL — it finds this Redmi Pad 2 automatically every time and keeps playing with screen off!", 11f, Palette.MUTED).apply {
                gravity = Gravity.CENTER
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Download MyLive JBL App")
            .setView(box)
            .setPositiveButton("OK", null)
            .setNeutralButton("Copy APK Link") { _, _ -> copyText("MyLive JBL APK", apkUrl); toast("Copied APK link!") }
            .show()
    }

    private fun setMusicSourceMode(mode: String) {
        val m = if (mode == "youtube") "youtube" else "files"
        prefs.musicSourceMode = m
        AudioState.musicSourceMode = m
        if (m == "youtube" && AudioState.musicPlaying) musicPlayer.pause()
        if (m == "files" && AudioState.ytPlaying) { AudioState.ytPlaying = false; AudioState.ytRev++ }
        refreshMusicUi()
    }

    private fun syncYtState(autoPickFirst: Boolean = false) {
        val list = prefs.getYouTubeTracks()
        AudioState.ytCount = list.size
        if (list.isEmpty()) {
            AudioState.ytIndex = 0; AudioState.ytId = ""; AudioState.ytTitle = "No YouTube song"; AudioState.ytUrl = ""; AudioState.ytIsPlaylist = false; AudioState.ytPlaying = false
            return
        }
        val idx = if (autoPickFirst && AudioState.ytIndex !in list.indices) 0 else AudioState.ytIndex.coerceIn(0, list.lastIndex)
        val t = list[idx]
        AudioState.ytIndex = idx; AudioState.ytId = t.id; AudioState.ytTitle = t.title; AudioState.ytUrl = t.url; AudioState.ytIsPlaylist = t.isPlaylist
    }

    private fun playYtIndex(idx: Int) {
        val list = prefs.getYouTubeTracks()
        if (idx !in list.indices) return
        setMusicSourceMode("youtube")
        AudioState.ytIndex = idx
        syncYtState()
        AudioState.ytPlaying = true
        AudioState.ytRev++
        refreshMusicUi()
    }

    private fun ytToggle() {
        val list = prefs.getYouTubeTracks()
        if (list.isEmpty()) { addYouTubeSongDialog(); return }
        setMusicSourceMode("youtube")
        syncYtState()
        AudioState.ytPlaying = !AudioState.ytPlaying
        refreshMusicUi()
    }

    private fun ytNext() {
        val list = prefs.getYouTubeTracks()
        if (list.isEmpty()) return
        playYtIndex((AudioState.ytIndex + 1) % list.size)
    }

    private fun ytPrev() {
        val list = prefs.getYouTubeTracks()
        if (list.isEmpty()) return
        playYtIndex((AudioState.ytIndex - 1 + list.size) % list.size)
    }

    private fun openYouTubeSongPickerDialog() {
        var detectedTrack: YouTubeTrack? = null
        var webViewRef: WebView? = null
        var pollActive = true
        val statusLabel = StudioUi.label(this, "Tap any song, video, or playlist on YouTube below:", 11f, Palette.MUTED)
        val selectBtn = StudioUi.button(this, "Tap a YouTube Song First", heightDp = 42) {
            val chosen = detectedTrack ?: return@button
            val list = prefs.getYouTubeTracks().toMutableList().apply { add(chosen) }
            prefs.setYouTubeTracks(list)
            setMusicSourceMode("youtube")
            AudioState.ytIndex = list.lastIndex
            syncYtState()
            AudioState.ytPlaying = true
            AudioState.ytRev++
            toast("Selected '${chosen.title}' ✓ Sent to JBL!")
            refreshMusicUi()
        }.apply {
            isEnabled = false
            alpha = 0.5f
        }

        val wv = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                private fun inspect(view: WebView?, rawUrl: String?) {
                    val u = rawUrl.orEmpty()
                    val parsed = YouTubeTrack.parseUrl(u, "")
                    if (parsed != null) {
                        val rawTitle = view?.title.orEmpty()
                            .replace(Regex("\\s*-\\s*YouTube.*$"), "")
                            .trim()
                        val finalTrack = parsed.copy(title = rawTitle.ifEmpty { parsed.title })
                        detectedTrack = finalTrack
                        statusLabel.text = "Ready to add: ${finalTrack.title}"
                        statusLabel.setTextColor(Palette.LIVE)
                        selectBtn.text = "✓ Select This Song for JBL"
                        selectBtn.isEnabled = true
                        selectBtn.alpha = 1f
                        selectBtn.setTextColor(0xFFFFFFFF.toInt())
                        selectBtn.background = StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 12, this@MainActivity)
                    } else {
                        detectedTrack = null
                        statusLabel.text = "Tap any song, video, or playlist on YouTube below:"
                        statusLabel.setTextColor(Palette.MUTED)
                        selectBtn.text = "Tap a YouTube Song First"
                        selectBtn.isEnabled = false
                        selectBtn.alpha = 0.5f
                        selectBtn.setTextColor(Palette.CREAM)
                        selectBtn.background = StudioUi.rounded(Palette.CARD_ALT, 12, Palette.BORDER, 1, this@MainActivity)
                    }
                }
                override fun onPageFinished(view: WebView?, url: String?) { inspect(view, url) }
                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) { inspect(view, url) }
            }
            loadUrl("https://m.youtube.com/results?search_query=relaxing+yoga+meditation+music")
        }
        webViewRef = wv

        val quickChips = listOf(
            "Meditation" to "https://m.youtube.com/results?search_query=calm+meditation+music+no+copyright",
            "Zumba" to "https://m.youtube.com/results?search_query=zumba+fitness+dance+workout+songs",
            "Flute / Om" to "https://m.youtube.com/results?search_query=indian+flute+om+chanting+yoga",
            "Yoga Flow" to "https://m.youtube.com/results?search_query=morning+yoga+background+music"
        )
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(6))
            addView(StudioUi.row(this@MainActivity).apply {
                setPadding(0, 0, 0, dp(4))
                quickChips.forEachIndexed { idx, (label, url) ->
                    addView(StudioUi.button(this@MainActivity, label, heightDp = 30) {
                        wv.loadUrl(url)
                    }.apply {
                        textSize = 10f; setPadding(dp(3), dp(2), dp(3), dp(2))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                            if (idx < quickChips.lastIndex) rightMargin = dp(3)
                        }
                    })
                }
            })
            addView(wv, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.56f).toInt().coerceIn(dp(260), dp(460))))
            addView(statusLabel.apply { setPadding(dp(2), dp(6), dp(2), dp(2)) })
            addView(selectBtn)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Select Song from YouTube")
            .setView(container)
            .setNegativeButton("Close", null)
            .create()

        val oldClick = selectBtn
        oldClick.setOnClickListener {
            val chosen = detectedTrack ?: return@setOnClickListener
            val list = prefs.getYouTubeTracks().toMutableList().apply { add(chosen) }
            prefs.setYouTubeTracks(list)
            setMusicSourceMode("youtube")
            AudioState.ytIndex = list.lastIndex
            syncYtState()
            AudioState.ytPlaying = true
            AudioState.ytRev++
            toast("Added '${chosen.title}' ✓ Playing on JBL!")
            refreshMusicUi()
            dialog.dismiss()
        }

        val poller = object : Runnable {
            override fun run() {
                if (!pollActive) return
                val curUrl = webViewRef?.url.orEmpty()
                val parsed = YouTubeTrack.parseUrl(curUrl, "")
                if (parsed != null) {
                    val rawTitle = webViewRef?.title.orEmpty().replace(Regex("\\s*-\\s*YouTube.*$"), "").trim()
                    val finalTrack = parsed.copy(title = rawTitle.ifEmpty { parsed.title })
                    detectedTrack = finalTrack
                    statusLabel.text = "Ready to add: ${finalTrack.title}"
                    statusLabel.setTextColor(Palette.LIVE)
                    selectBtn.text = "✓ Select This Song for JBL"
                    selectBtn.isEnabled = true
                    selectBtn.alpha = 1f
                    selectBtn.setTextColor(0xFFFFFFFF.toInt())
                    selectBtn.background = StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 12, this@MainActivity)
                }
                main.postDelayed(this, 700L)
            }
        }
        dialog.setOnDismissListener {
            pollActive = false
            main.removeCallbacks(poller)
            runCatching { wv.stopLoading(); wv.destroy() }
            webViewRef = null
        }
        dialog.show()
        main.postDelayed(poller, 900L)
    }

    private fun addYouTubeSongDialog() {
        val linkInput = EditText(this).apply {
            hint = "Paste YouTube or YouTube Music link"; setTextColor(Palette.CREAM); setHintTextColor(Palette.MUTED)
        }
        val titleInput = EditText(this).apply {
            hint = "Song / Playlist name (optional)"; setTextColor(Palette.CREAM); setHintTextColor(Palette.MUTED)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(linkInput); addView(titleInput)
        }
        AlertDialog.Builder(this)
            .setTitle("Add YouTube Song or Playlist")
            .setMessage("Paste any YouTube video, YouTube Music, or playlist link. It will play on your upstairs JBL phone automatically!")
            .setView(box)
            .setPositiveButton("ADD SONG") { _, _ ->
                val parsed = YouTubeTrack.parseUrl(linkInput.text.toString(), titleInput.text.toString())
                if (parsed == null) { toast("Could not recognize that YouTube link"); return@setPositiveButton }
                val list = prefs.getYouTubeTracks().toMutableList().apply { add(parsed) }
                prefs.setYouTubeTracks(list)
                setMusicSourceMode("youtube")
                AudioState.ytIndex = list.lastIndex
                syncYtState()
                AudioState.ytRev++
                toast("Added: ${parsed.title} ✓")
                refreshMusicUi()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshMusicUi() {
        if (!::musicNowPlayingText.isInitialized) return
        val ytMode = prefs.musicSourceMode == "youtube"
        if (::srcFilesBtn.isInitialized) {
            srcFilesBtn.setTextColor(if (!ytMode) 0xFFFFFFFF.toInt() else Palette.CREAM)
            srcFilesBtn.background = if (!ytMode) StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 12, this) else StudioUi.rounded(Palette.CARD_ALT, 12, Palette.BORDER, 1, this)
            srcYtBtn.setTextColor(if (ytMode) 0xFFFFFFFF.toInt() else Palette.CREAM)
            srcYtBtn.background = if (ytMode) StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 12, this) else StudioUi.rounded(Palette.CARD_ALT, 12, Palette.BORDER, 1, this)
            savedDeckBox.visibility = if (!ytMode) View.VISIBLE else View.GONE
            ytDeckBox.visibility = if (ytMode) View.VISIBLE else View.GONE
        }

        val tracks = prefs.getPlaylist()
        musicNowPlayingText.text = if (tracks.isEmpty()) "No saved songs yet — add files here OR upload from JBL phone"
        else "${if (AudioState.musicPlaying) "♪ Playing" else "⏸ Paused"}: ${AudioState.musicTitle} (${(AudioState.musicIndex + 1).coerceAtMost(tracks.size)}/${tracks.size})"
        playlistContainer.removeAllViews()
        tracks.forEachIndexed { idx, t ->
            val current = !ytMode && idx == AudioState.musicIndex && AudioState.musicPlaying
            val previewing = musicPlayer.previewingUri == t.uri
            playlistContainer.addView(StudioUi.row(this).apply {
                background = StudioUi.rounded(if (current) Palette.LIVE_BG else Palette.CARD_ALT, 10, if (current) Palette.LIVE else if (previewing) Palette.INFO else 0, if (current || previewing) 1 else 0, this@MainActivity)
                setPadding(dp(8), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
                addView(StudioUi.badge(this@MainActivity, if (previewing) "■" else "▶", if (previewing) 0xFFFFFFFF.toInt() else Palette.INFO, if (previewing) Palette.INFO else Palette.INFO_BG).apply {
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
                    setOnClickListener { musicPlayer.previewTrack(t.uri) }
                })
                addView(StudioUi.label(this@MainActivity, "${idx + 1}. ${t.title}", 12f, if (current) Palette.LIVE else Palette.CREAM, current).apply {
                    setOnClickListener { setMusicSourceMode("files"); musicPlayer.stopPreview(); musicPlayer.playIndex(idx) }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(StudioUi.label(this@MainActivity, "✕", 14f, Palette.MUTED, bold = true).apply {
                    setPadding(dp(8), dp(2), dp(6), dp(2))
                    setOnClickListener {
                        if (musicPlayer.previewingUri == t.uri) musicPlayer.stopPreview()
                        val updated = tracks.toMutableList().apply { removeAt(idx) }
                        prefs.setPlaylist(updated); musicPlayer.setPlaylist(updated); refreshMusicUi()
                    }
                })
            })
        }

        if (::ytNowPlayingText.isInitialized) {
            val ytList = prefs.getYouTubeTracks()
            ytNowPlayingText.text = if (ytList.isEmpty()) "No YouTube songs yet — tap '+ Paste YouTube Link' above"
            else "${if (AudioState.ytPlaying) "♪ Playing on JBL" else "⏸ Ready"}: ${AudioState.ytTitle} (${(AudioState.ytIndex + 1).coerceAtMost(ytList.size)}/${ytList.size})"
            ytPlaylistContainer.removeAllViews()
            ytList.forEachIndexed { idx, t ->
                val current = ytMode && idx == AudioState.ytIndex && AudioState.ytPlaying
                ytPlaylistContainer.addView(StudioUi.row(this).apply {
                    background = StudioUi.rounded(if (current) Palette.LIVE_BG else Palette.CARD_ALT, 10, if (current) Palette.LIVE else 0, if (current) 1 else 0, this@MainActivity)
                    setPadding(dp(8), dp(6), dp(6), dp(6))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
                    addView(StudioUi.badge(this@MainActivity, "Test", Palette.INFO, Palette.INFO_BG).apply {
                        textSize = 10f; setPadding(dp(7), dp(3), dp(7), dp(3))
                        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
                        setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(t.url))) } }
                    })
                    addView(StudioUi.label(this@MainActivity, "${idx + 1}. ${if (t.isPlaylist) "☰ " else "▶ "}${t.title}", 12f, if (current) Palette.LIVE else Palette.CREAM, current).apply {
                        setOnClickListener { playYtIndex(idx) }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(StudioUi.label(this@MainActivity, "✕", 14f, Palette.MUTED, bold = true).apply {
                        setPadding(dp(8), dp(2), dp(6), dp(2))
                        setOnClickListener {
                            val updated = ytList.toMutableList().apply { removeAt(idx) }
                            prefs.setYouTubeTracks(updated); syncYtState(autoPickFirst = true); AudioState.ytRev++; refreshMusicUi()
                        }
                    })
                })
            }
        }
        refreshQuickBar()
    }

    // ─── Tab 4: Accounts ───

    private fun rebuildAccountsTab() {
        accountsTabContainer.removeAllViews()
        accountsTabContainer.addView(StudioUi.sectionTitle(this, "YouTube Account"))
        val ytCard = StudioUi.card(this, if (prefs.isYouTubeAutoReady()) Palette.LIVE_BG else Palette.CARD, if (prefs.isYouTubeAutoReady()) Palette.LIVE else Palette.BORDER)
        ytCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.label(this@MainActivity, "YouTube", 14f, Palette.CREAM, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(StudioUi.badge(
                this@MainActivity,
                if (prefs.isYouTubeAutoReady()) "Ready ✓" else if (prefs.streamKey(0).isNotEmpty()) "Key Saved" else "Connect",
                if (prefs.isYouTubeAutoReady()) Palette.LIVE else Palette.WARN,
                if (prefs.isYouTubeAutoReady()) Palette.SURFACE else Palette.WARN_BG
            ))
        })
        ytCard.addView(StudioUi.button(this, "Connect YouTube (Auto Sign-In)", primary = true, heightDp = 40) { connectYouTubeAuto() })
        ytCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Audience: ${prefs.visibility(0)}", heightDp = 36) { editPlatformDetails(0) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Manual Key", heightDp = 36) { viewOrEditKey(0) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        accountsTabContainer.addView(ytCard)

        accountsTabContainer.addView(StudioUi.sectionTitle(this, "Facebook & Instagram Accounts"))
        val fbCard = StudioUi.card(this, if (prefs.isFacebookAutoReady()) Palette.LIVE_BG else Palette.CARD, if (prefs.isFacebookAutoReady()) Palette.LIVE else Palette.BORDER)
        fbCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.label(this@MainActivity, "Facebook Page", 14f, Palette.CREAM, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(StudioUi.badge(
                this@MainActivity,
                if (prefs.isFacebookAutoReady()) "Ready ✓ ${prefs.str("fbPageName").take(14)}" else "Connect",
                if (prefs.isFacebookAutoReady()) Palette.LIVE else Palette.WARN,
                if (prefs.isFacebookAutoReady()) Palette.SURFACE else Palette.WARN_BG
            ))
        })
        fbCard.addView(StudioUi.button(this, "Connect Meta Token (Auto FB + IG)", primary = true, heightDp = 40) { connectMetaDialog() })
        fbCard.addView(StudioUi.switchRow(this, "Facebook Test Mode (Only You See)", "Turn OFF when doing a real class", prefs.bool("fbUnpublished", false)) {
            prefs.putBool("fbUnpublished", it); rebuildAccountsTab()
        })
        fbCard.addView(StudioUi.button(this, "Manual Key (Backup)", heightDp = 36) { viewOrEditKey(1) })
        accountsTabContainer.addView(fbCard)

        val igCard = StudioUi.card(this, if (prefs.isInstagramAutoReady()) Palette.LIVE_BG else Palette.CARD, if (prefs.isInstagramAutoReady()) Palette.LIVE else Palette.BORDER)
        igCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.label(this@MainActivity, "Instagram", 14f, Palette.CREAM, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(StudioUi.badge(
                this@MainActivity,
                if (prefs.isInstagramAutoReady()) "Ready ✓ @${prefs.str("igUsername").take(14)}" else "Connect",
                if (prefs.isInstagramAutoReady()) Palette.LIVE else Palette.WARN,
                if (prefs.isInstagramAutoReady()) Palette.SURFACE else Palette.WARN_BG
            ))
        })
        igCard.addView(StudioUi.switchRow(this, "Instagram Practice Mode (Only You See)", "Turn OFF when doing a real class", prefs.bool("igPractice", false)) {
            prefs.putBool("igPractice", it); rebuildAccountsTab()
        })
        igCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Manual IG ID", heightDp = 36) { editInstagramManualApi() }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Manual Key", heightDp = 36) { viewOrEditKey(2) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        accountsTabContainer.addView(igCard)
    }

    // ─── Tab 5: More ───

    private fun buildMoreTab(): LinearLayout {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(StudioUi.sectionTitle(this, "Help & AI Guide"))
        val helpCard = StudioUi.card(this)
        helpCard.addView(StudioUi.button(this, "Open Live AI Assistant (Voice Guide)", primary = true, heightDp = 42) { aiCoach.openFullPanel() })
        helpCard.addView(StudioUi.button(this, "Check for App Update (v${BuildConfig.VERSION_NAME})", heightDp = 38) { checkForUpdate() })
        col.addView(helpCard)

        col.addView(StudioUi.sectionTitle(this, "Video Quality & Recording"))
        val qCard = StudioUi.card(this)
        qCard.addView(StudioUi.button(this, "Quality: ${prefs.quality.label}", heightDp = 38) {
            if (phase != "idle") { toast("End live first"); return@button }
            AlertDialog.Builder(this).setTitle("Video quality")
                .setItems(QualityPreset.entries.map { it.label }.toTypedArray()) { _, n ->
                    prefs.quality = QualityPreset.entries[n]; restartStudio()
                }.show()
        })
        qCard.addView(StudioUi.switchRow(this, "Save Backup Video on Tablet", "Saves MP4 copy during live", prefs.recordLocally) {
            prefs.recordLocally = it; refreshQuickBar()
        })
        col.addView(qCard)

        col.addView(StudioUi.sectionTitle(this, "Preview Look (Private Demo)"))
        val demoCard = StudioUi.card(this)
        demoCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "YT", heightDp = 36) { demo(0) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "FB", heightDp = 36) { demo(1) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "IG", heightDp = 36) { demo(2) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Off", heightDp = 36) { demo(-1) }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        col.addView(demoCard)

        col.addView(StudioUi.sectionTitle(this, "Security & Diagnostics"))
        val secCard = StudioUi.card(this)
        secCard.addView(StudioUi.row(this).apply {
            changePinBtn = StudioUi.button(this@MainActivity, if (PinSecurity.hasPin(prefs)) "Change PIN" else "Set Studio PIN", heightDp = 36) { changePinDialog() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
            }
            turnOffPinBtn = StudioUi.button(this@MainActivity, "Turn Off PIN", heightDp = 36) { turnOffPinDialog() }.apply {
                visibility = if (PinSecurity.hasPin(prefs)) View.VISIBLE else View.GONE
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            addView(changePinBtn)
            addView(turnOffPinBtn)
        })
        val fCount = FaceSecurity.enrolledCount(this)
        manageFacesBtn = StudioUi.button(this, "Face Lock: $fCount/${FaceSecurity.MAX_FACES} Faces (Add / Remove)", primary = fCount == 0, heightDp = 38) {
            openFaceManagerFromMore()
        }
        secCard.addView(manageFacesBtn)
        secCard.addView(StudioUi.label(this, "PIN lockout: 3 wrong PINs → 30m → 40m → 50m → 60m max. Face Lock (${FaceSecurity.strictness(prefs).label}) has NO lockout timer.", 10f, Palette.MUTED).apply { setPadding(0, dp(2), 0, dp(4)) })
        logTextView = StudioUi.label(this, AppLog.dump(), 10f, Palette.MUTED).apply { typeface = Typeface.MONOSPACE; maxLines = 8 }
        secCard.addView(ScrollView(this).apply { addView(logTextView); layoutParams = LinearLayout.LayoutParams(-1, dp(100)) })
        secCard.addView(StudioUi.row(this).apply {
            addView(StudioUi.button(this@MainActivity, "Copy Log", heightDp = 36) { copyText("Log", AppLog.dump()); toast("Log copied") }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) } })
            addView(StudioUi.button(this@MainActivity, "Clear Log", heightDp = 36) { AppLog.clear(); logTextView.text = AppLog.dump() }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        col.addView(secCard)
        return col
    }

    // ─── Periodic Ticker ───

    private fun onTick() {
        tickCount++
        if (AudioState.musicPlaying && ::musicPlayer.isInitialized) {
            AudioState.musicPositionMs = musicPlayer.currentPositionMs()
        }
        if (::vuPhone.isInitialized) {
            vuPhone.setLevel(AudioState.phoneLevel)
            vuMusic.setLevel(AudioState.musicLevel)
            vuVoiceStatus.text = when {
                AudioState.muted -> "Sound is MUTED"
                AudioState.isPhoneHearingVoice() -> "✓ Teacher's voice is arriving clearly!"
                AudioState.phoneConnected -> "iPhone connected — waiting for teacher to speak"
                else -> "iPhone not connected yet (open Devices tab)"
            }
            vuVoiceStatus.setTextColor(if (AudioState.isPhoneHearingVoice() && !AudioState.muted) Palette.LIVE else Palette.MUTED)
        }
        if (tickCount % 4 == 0) {
            val hasPhone = prefs.phoneUrl.isNotEmpty()
            val phoneVoice = AudioState.isPhoneHearingVoice()
            when {
                !hasPhone -> setPill(phonePill, "iPhone Needed", Palette.WARN, Palette.WARN_BG)
                AudioState.phoneConnected && phoneVoice -> setPill(phonePill, "iPhone ✓ Voice", Palette.LIVE, Palette.LIVE_BG)
                AudioState.phoneConnected -> setPill(phonePill, "iPhone ✓", Palette.LIVE, Palette.LIVE_BG)
                else -> setPill(phonePill, "iPhone Offline", Palette.ERROR, Palette.ERROR_BG)
            }
            if (::phoneStatusCardText.isInitialized) {
                phoneStatusCardText.text = if (!hasPhone) "Not connected yet — showing temporary tablet camera"
                else "${AudioState.phoneStatus}${if (phoneVoice) " • Voice arriving!" else ""}\n${prefs.phoneUrl}"
                phoneStatusCardText.setTextColor(if (AudioState.phoneConnected) Palette.LIVE else Palette.WARN)
            }
            val jblLinked = AudioState.isJblPhoneConnected()
            val jblKind = if (AudioState.jblClientType == "app") "App" else "Web"
            if (::jblPill.isInitialized) {
                when {
                    jblLinked -> setPill(jblPill, "JBL $jblKind ✓", Palette.LIVE, Palette.LIVE_BG)
                    prefs.jblBridgeEnabled -> setPill(jblPill, "JBL Waiting", Palette.GOLD_DARK, Palette.GOLD_TINT)
                    else -> setPill(jblPill, "JBL Off", Palette.MUTED, Palette.CARD_ALT)
                }
            }
            if (::jblStatusText.isInitialized) {
                jblStatusText.text = when {
                    jblLinked -> "✓ JBL Phone Connected ($jblKind Mode)!"
                    prefs.jblBridgeEnabled -> "Waiting for JBL phone — scan QR or open MyLive JBL app…"
                    else -> "JBL Wi-Fi link is turned off"
                }
                jblStatusText.setTextColor(if (jblLinked) Palette.LIVE else Palette.WARN)
            }
            val liveBridgeUrl = jblServer?.bridgeUrl() ?: ""
            if (::jblLinkText.isInitialized) jblLinkText.text = liveBridgeUrl.ifEmpty { "Bridge off" }
            if (liveBridgeUrl.startsWith("http://")) updateJblQrIfNeeded(liveBridgeUrl)
            if (::iphoneBanner.isInitialized) {
                iphoneBanner.visibility = if (prefs.phoneUrl.isEmpty() && currentScene == Scene.CAMERA && phase == "idle") View.VISIBLE else View.GONE
            }
            if (::aiCoach.isInitialized) aiCoach.updateBadge()

            if (phase == "live" && hasPhone && prefs.audioMode != AudioMode.BACKUP && !AudioState.isPhoneReceivingAudio() && !audioAlertShown) {
                audioAlertShown = true
                toast("⚠ iPhone sound stopped — check upstairs iPhone & AirPods")
            } else if (AudioState.isPhoneReceivingAudio()) audioAlertShown = false

            updateOnAirHud()
            if (phase != "idle" && phase != "preparing") {
                LiveService.update(this, "LIVE • ${formatTime(elapsedLiveSec())} • ${active.count { connStates[it].startsWith("LIVE") }}/${active.size}")
            }
            if (phase == "live") {
                statusPollTick++
                if (statusPollTick % 12 == 0) pollLiveApiStatuses()
            }
        }
    }

    private fun setPill(tv: TextView, text: String, fg: Int, bg: Int) {
        tv.text = text; tv.setTextColor(fg)
        tv.background = StudioUi.rounded(bg, 20, (fg and 0x00FFFFFF) or 0x44000000, 1, this)
    }

    private fun elapsedLiveSec(): Long =
        if (liveSinceMs == 0L) 0L else ((SystemClock.elapsedRealtime() - liveSinceMs) / 1000L).coerceAtLeast(0L)

    private fun formatTime(secs: Long): String = "%02d:%02d:%02d".format(secs / 3600, (secs / 60) % 60, secs % 60)

    private fun updateOnAirHud() {
        if (phase == "idle") { onAirHud.visibility = View.GONE; if (currentScene == Scene.CAMERA) sceneBanner.visibility = View.GONE; return }
        onAirHud.visibility = View.VISIBLE
        val sending = active.count { connStates[it].startsWith("LIVE") }
        val t = formatTime(elapsedLiveSec())
        val totalVw = active.sumOf { viewers[it] }
        hudDot.setTextColor(when {
            phase == "outro" -> Palette.GOLD_LIGHT
            sending == active.size && sending > 0 -> 0xFF4ADE80.toInt()
            sending > 0 -> 0xFFFBBF24.toInt()
            else -> 0xFFF87171.toInt()
        })
        hudText.text = when (phase) {
            "preparing" -> "PREPARING…"
            "intro" -> "WELCOME  $t"
            "brb" -> "PAUSED  $t"
            "outro" -> "ENDING  $t"
            "stopping" -> "FINISHING…"
            else -> if (sending == active.size && sending > 0) "LIVE  $t  ($sending/${active.size})" else "CONNECTING  $t"
        }
        val kbps = active.maxOfOrNull { bitrates[it] / 1000 } ?: 0L
        hudSub.text = "${if (kbps > 0) "$kbps kbps" else "Connecting…"}${if (totalVw > 0) " • 👁 $totalVw" else ""}${if (isRecordingLocal) " • ● REC" else ""}${if (AudioState.muted) " • MUTED" else ""}"
    }

    private fun refreshQuickBar() {
        if (!::muteBtn.isInitialized) return
        muteBtn.text = if (AudioState.muted) "🔇 MUTED" else "Sound On"
        muteBtn.setTextColor(if (AudioState.muted) 0xFFFFFFFF.toInt() else Palette.CREAM)
        muteBtn.background = if (AudioState.muted) StudioUi.rounded(Palette.ERROR, 12, 0, 0, this) else StudioUi.rounded(Palette.CARD_ALT, 12, Palette.BORDER, 1, this)
        val anyMusicPlaying = if (AudioState.musicSourceMode == "youtube") AudioState.ytPlaying else AudioState.musicPlaying
        musicBtn.text = if (anyMusicPlaying) "Music ⏸" else "Music ▶"
        recBtn.text = if (isRecordingLocal) "● REC" else if (prefs.recordLocally) "Rec Auto" else "Record Off"
        recBtn.setTextColor(if (isRecordingLocal) Palette.ERROR else Palette.CREAM)

        val selCodes = (0..2).filter { prefs.isPlatformOn(it) }.map { Platform.byIndex(it).shortName }
        val goLabel = when (selCodes.size) { 0 -> "GO LIVE"; 3 -> "GO LIVE (ALL 3)"; else -> "GO LIVE (${selCodes.joinToString("+")})" }
        liveBtn.text = when (phase) { "idle" -> goLabel; "preparing" -> "PREPARING…"; "outro" -> "STOP NOW"; "stopping" -> "ENDING…"; else -> "END LIVE" }
        liveBtn.background = if (phase == "idle") StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 12, this)
        else StudioUi.gradient(intArrayOf(0xFFEF4444.toInt(), Palette.ERROR), 12, this)
        liveBtn.setTextColor(0xFFFFFFFF.toInt())

        sceneBtns.forEachIndexed { idx, b ->
            val sel = Scene.entries[idx] == currentScene
            b.setTextColor(if (sel) 0xFFFFFFFF.toInt() else Palette.CREAM)
            b.background = if (sel) StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 10, this)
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
            val bg = if (on) Palette.GOLD_TINT else Palette.CARD_ALT
            setPill(tv, (if (on) "● " else "") + Platform.byIndex(idx).shortName, color, bg)
        }
        if (::liveTabContainer.isInitialized) rebuildLiveTab()
        if (::devicesTabContainer.isInitialized) rebuildDevicesTab()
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

    // ─── Scene Switching ───

    private fun createCameraSource(): com.pedro.encoder.input.sources.video.VideoSource {
        val url = prefs.phoneUrl
        val camIsPortrait = preparedShape == ShapeMode.TALL_9_16
        return if (url.startsWith("rtsp://")) {
            PhoneVideoSource(this, url, camIsPortrait, prefs.cameraRotation) { connected, msg ->
                main.post { AudioState.phoneConnected = connected; AudioState.phoneStatus = msg }
            }
        } else {
            Camera2Source(this)
        }
    }

    private fun applyCameraSource() {
        if (!streamReady) return
        currentMediaSource = null; currentSlateSource = null
        currentScene = Scene.CAMERA
        AudioState.scene = Scene.CAMERA
        AudioState.mediaAudioPriority = false
        musicPlayer.setDuckedForMedia(false)
        applyViewportForScene(Scene.CAMERA)
        runCatching { stream.changeVideoSource(createCameraSource()) }
            .onFailure { AppLog.e("Camera", "Camera switch error", it); toast("Camera error: ${it.message}") }
        sceneBanner.visibility = View.GONE
        refreshQuickBar()
    }

    private fun switchScene(scene: Scene, autoAdvance: Boolean = false) {
        if (!streamReady || phase == "stopping") return
        if (phase == "outro" && scene != Scene.OUTRO) { toast("Ending screen active — tap STOP NOW to finish"); return }
        if (scene == Scene.CAMERA) {
            if (phase == "intro" || phase == "brb") phase = "live"
            applyCameraSource(); return
        }
        applyViewportForScene(scene)
        if (scene == Scene.BRB) {
            currentMediaSource = null
            currentScene = Scene.BRB; AudioState.scene = Scene.BRB
            val w = if (preparedShape.isVerticalOutput) preparedQuality.height else preparedQuality.width
            val h = if (preparedShape.isVerticalOutput) preparedQuality.width else preparedQuality.height
            val s = SlateVideoSource(this, w, h, preparedShape.isVerticalOutput, prefs.studioName, prefs.brbTitle, prefs.brbSubtitle,
                footer = if (phase != "idle") "Live resumes shortly" else "Preview: Pause Screen", imageUri = prefs.slateImageUri, durationSec = 0)
            currentSlateSource = s
            runCatching { stream.changeVideoSource(s) }
            if (phase == "live") phase = "brb"
            sceneBanner.text = "Pause Screen Active — Tap Camera to resume"
            sceneBanner.visibility = View.VISIBLE
            refreshQuickBar(); return
        }
        playIntroOrOutro(isOutro = scene == Scene.OUTRO, autoAdvance = autoAdvance)
    }

    private fun playIntroOrOutro(isOutro: Boolean, autoAdvance: Boolean): Boolean {
        val key = if (isOutro) "outro" else "intro"
        val label = if (isOutro) "Ending Screen" else "Welcome Screen"
        val customUri = prefs.str(key)
        currentScene = if (isOutro) Scene.OUTRO else Scene.INTRO
        AudioState.scene = currentScene
        applyViewportForScene(currentScene)
        sceneBanner.visibility = View.VISIBLE
        sceneBanner.text = "$label playing…"
        refreshQuickBar()

        val onDone: () -> Unit = {
            if (autoAdvance) {
                if (isOutro && phase == "outro") stopAll(false)
                else if (!isOutro && phase == "intro") { phase = "live"; applyCameraSource(); refreshAllUi() }
            } else applyCameraSource()
        }

        if (customUri.isNotEmpty()) {
            val ok = runCatching {
                musicPlayer.setDuckedForMedia(true)
                val src = MediaFileVideoSource(this, Uri.parse(customUri), preparedShape.isVerticalOutput, monitorLocally = !prefs.jblBridgeMuteTablet,
                    onProgress = { pos, dur -> sceneBanner.text = if (dur > 0) "$label  ${pos}s / ${dur}s" else "$label playing…" }, onFinished = onDone)
                currentMediaSource = src; currentSlateSource = null
                stream.changeVideoSource(src); true
            }.getOrElse { musicPlayer.setDuckedForMedia(false); false }
            if (ok) return true
        }
        if (!prefs.useSlateFallback && isOutro) return false

        val durSec = if (isOutro) prefs.outroSeconds else prefs.introSeconds
        val w = if (preparedShape.isVerticalOutput) preparedQuality.height else preparedQuality.width
        val h = if (preparedShape.isVerticalOutput) preparedQuality.width else preparedQuality.height
        val footer = if (isOutro && phase != "idle") "Class time: ${formatTime(elapsedLiveSec())}" else ""
        val slate = SlateVideoSource(this, w, h, preparedShape.isVerticalOutput, prefs.studioName,
            if (isOutro) prefs.outroTitle else prefs.introTitle,
            if (isOutro) prefs.outroSubtitle else prefs.introSubtitle,
            footer = footer, imageUri = prefs.slateImageUri, durationSec = durSec,
            onProgress = { el, tot -> sceneBanner.text = "$label • ${(tot - el).coerceAtLeast(0)}s left" }, onFinished = onDone)
        currentMediaSource = null; currentSlateSource = slate
        return runCatching { stream.changeVideoSource(slate); true }.getOrDefault(false)
    }

    // ─── Automated Multi-Platform Broadcast Flow ───

    private fun confirmGoLive() {
        val chosen = (0..2).filter { prefs.isPlatformOn(it) }
        if (chosen.isEmpty()) { toast("Pick YouTube, Facebook, or Instagram first"); selectTab(0); return }
        val missing = chosen.firstOrNull { !isAutoReady(it) && (prefs.streamKey(it).isEmpty() || !prefs.serverUrl(it).startsWith("rtmp")) }
        if (missing != null) { toast("${Platform.byIndex(missing).displayName} needs connecting in Accounts"); selectTab(3); return }

        val msg = buildString {
            append("Going live on: ${chosen.joinToString(" + ") { Platform.byIndex(it).displayName }}\n")
            append("Screen shape: ${preparedShape.label}\n")
            append("Camera: ${if (prefs.phoneUrl.isEmpty()) "⚠ Tablet camera (iPhone not set)" else if (AudioState.phoneConnected) "Upstairs iPhone ✓" else "⚠ iPhone offline"}\n")
            append("Voice: ${if (AudioState.isPhoneHearingVoice()) "AirPods voice arriving ✓" else "Waiting for teacher's voice"}\n")
            append("JBL Music: ${if (AudioState.isJblPhoneConnected()) "Android JBL Phone linked ✓" else "${prefs.getPlaylist().size} song(s) ready"}")
        }
        AlertDialog.Builder(this).setTitle("Ready to Go Live?").setMessage(msg)
            .setPositiveButton("GO LIVE NOW") { _, _ -> if (phase == "idle") { active = chosen; prepareAndStart() } }
            .setNeutralButton("Ask Live AI") { _, _ -> aiCoach.openFullPanel() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun prepareAndStart() {
        phase = "preparing"
        if (::aiCoach.isInitialized) aiCoach.announce("Starting your live session now. Getting your platforms ready.")
        fbTargetUrl = null; igTargetUrl = null
        apiStates.fill(""); connStates.fill("off"); viewers.fill(0); bitrates.fill(0L)
        refreshAllUi()

        if (0 in active && prefs.isYouTubeAutoReady() && prefs.scheduledYtBroadcastId.isEmpty()) {
            apiStates[0] = "Creating…"; refreshAllUi()
            requestYouTubeToken { token ->
                if (token == null) { abortPrepare("YouTube sign-in cancelled."); return@requestYouTubeToken }
                Thread {
                    try {
                        val thumb = YouTubeApi.encodeThumbnail(this, prefs.sharedThumb(0))
                        val res = YouTubeApi.createAndBind(token, prefs.sharedTitle(0).ifEmpty { "Live Yoga Class" }, prefs.str("desc"),
                            Instant.ofEpochMilli(System.currentTimeMillis() + 5_000L).toString(), prefs.visibility(0), prefs.streamKey(0), thumb)
                        main.post { prefs.activeYtBroadcastId = res.broadcastId; apiStates[0] = "Ready"; prepareMetaPlatforms() }
                    } catch (e: Exception) {
                        AppLog.e("YT", "Create failed", e)
                        main.post { abortPrepare("YouTube error: ${e.message}") }
                    }
                }.start()
            }
            return
        } else if (0 in active && prefs.scheduledYtBroadcastId.isNotEmpty()) {
            prefs.activeYtBroadcastId = prefs.scheduledYtBroadcastId; apiStates[0] = "Scheduled ready"
        }
        prepareMetaPlatforms()
    }

    private fun prepareMetaPlatforms() {
        val needFb = 1 in active && prefs.isFacebookAutoReady()
        val needIg = 2 in active && prefs.isInstagramAutoReady()
        if (!needFb && !needIg) { startStreamingNow(); return }
        Thread {
            try {
                if (needFb) {
                    if (prefs.scheduledFbLiveId.isNotEmpty() && prefs.scheduledFbStreamUrl.isNotEmpty()) {
                        fbTargetUrl = prefs.scheduledFbStreamUrl; prefs.activeFbLiveId = prefs.scheduledFbLiveId
                    } else {
                        main.post { apiStates[1] = "Creating…"; refreshAllUi() }
                        val res = MetaApi.createFacebookLive(prefs.str("fbPage"), prefs.str("fbToken"),
                            prefs.sharedTitle(1).ifEmpty { "Live Yoga Class" }, prefs.str("desc"), prefs.bool("fbUnpublished", false))
                        fbTargetUrl = res.streamUrl; prefs.activeFbLiveId = res.id
                        runCatching {
                            val jpeg = YouTubeApi.encodeThumbnail(this, prefs.sharedThumb(1))
                            if (jpeg != null) MetaApi.uploadFacebookThumbnail(res.id, prefs.str("fbToken"), jpeg)
                        }
                        main.post { apiStates[1] = "Ready"; refreshAllUi() }
                    }
                }
                if (needIg) {
                    main.post { apiStates[2] = "Creating…"; refreshAllUi() }
                    val res = MetaApi.createInstagramLive(prefs.str("igUserId"), prefs.igToken(),
                        prefs.sharedTitle(2).ifEmpty { "Live Yoga Class" }, prefs.bool("igPractice", false))
                    igTargetUrl = res.streamUrl; prefs.activeIgLiveId = res.id
                    main.post { apiStates[2] = "Waiting for feed…"; refreshAllUi() }
                }
                main.post { startStreamingNow() }
            } catch (e: Exception) {
                AppLog.e("Meta", "Pre-live failed", e)
                main.post { abortPrepare("Meta error: ${e.message}") }
            }
        }.start()
    }

    private fun abortPrepare(reason: String) {
        phase = "idle"
        cleanupOrphanIdsSilently()
        refreshAllUi()
        msgDialog("Could not start live", reason)
    }

    private fun startStreamingNow() {
        demo(-1); musicPlayer.stopPreview(); introRestarted = false; audioAlertShown = false
        liveSinceMs = SystemClock.elapsedRealtime()
        phase = "intro"
        if (::aiCoach.isInitialized) aiCoach.updateBadge()
        LiveService.start(this, "Starting broadcast…")

        if (!playIntroOrOutro(isOutro = false, autoAdvance = true)) {
            phase = "live"; applyCameraSource()
        }
        if (prefs.recordLocally) startLocalRecording()

        active.forEach { idx ->
            val target = when (idx) {
                1 -> fbTargetUrl ?: (prefs.serverUrl(1).trimEnd('/') + "/" + prefs.streamKey(1))
                2 -> igTargetUrl ?: (prefs.serverUrl(2).trimEnd('/') + "/" + prefs.streamKey(2))
                else -> prefs.serverUrl(0).trimEnd('/') + "/" + prefs.streamKey(0)
            }
            connStates[idx] = "connecting"
            stream.getStreamClient(MultiType.RTMP, idx).setReTries(10)
            stream.startStream(MultiType.RTMP, idx, target)
        }
        if (2 in active && prefs.activeIgLiveId.isNotEmpty()) watchAndStartInstagram(prefs.activeIgLiveId, prefs.igToken())
        refreshAllUi()
    }

    private fun watchAndStartInstagram(liveId: String, token: String) {
        if (igStartJobActive) return
        igStartJobActive = true
        Thread {
            try {
                for (attempt in 1..30) {
                    if (phase == "idle" || phase == "stopping") return@Thread
                    Thread.sleep(2_000L)
                    val st = runCatching { MetaApi.getInstagramLiveStatus(liveId, token) }.getOrNull() ?: continue
                    main.post { apiStates[2] = if (st.readyToStart) "Going live…" else "Buffering…" }
                    if (st.readyToStart) {
                        MetaApi.startInstagramLive(liveId, token)
                        main.post { apiStates[2] = "LIVE ✓"; toast("Instagram is LIVE!"); refreshAllUi() }
                        return@Thread
                    }
                    if (st.liveStatus.equals("STARTED", true) || st.liveStatus.equals("LIVE", true)) {
                        main.post { apiStates[2] = "LIVE ✓"; refreshAllUi() }; return@Thread
                    }
                }
            } catch (e: Exception) {
                main.post { apiStates[2] = "IG start error" }
            } finally { igStartJobActive = false }
        }.start()
    }

    private fun pollLiveApiStatuses() {
        val ytId = prefs.activeYtBroadcastId; val fbId = prefs.activeFbLiveId; val igId = prefs.activeIgLiveId
        val ytTok = cachedYtToken; val fbTok = prefs.str("fbToken"); val igTok = prefs.igToken()
        Thread {
            if (0 in active && ytId.isNotEmpty() && !ytTok.isNullOrEmpty()) runCatching { YouTubeApi.getBroadcastStatus(ytTok, ytId) }.onSuccess { main.post { apiStates[0] = it.lifeCycleStatus; viewers[0] = it.viewers } }
            if (1 in active && fbId.isNotEmpty() && fbTok.isNotEmpty()) runCatching { MetaApi.getFacebookLiveStatus(fbId, fbTok) }.onSuccess { main.post { apiStates[1] = it.status; viewers[1] = it.viewers } }
            if (2 in active && igId.isNotEmpty() && igTok.isNotEmpty()) runCatching { MetaApi.getInstagramLiveStatus(igId, igTok) }.onSuccess { main.post { apiStates[2] = it.liveStatus; viewers[2] = it.viewers } }
        }.start()
    }

    // ─── Ending & Exit Summary ───

    private fun confirmEndLive() {
        AlertDialog.Builder(this).setTitle("End this live?")
            .setMessage("Your Namaste ending screen will play first, then all active platforms will stop automatically.")
            .setPositiveButton("PLAY ENDING & STOP") { _, _ -> endWithOutro() }
            .setNeutralButton("Stop Now") { _, _ -> stopAll(false) }
            .setNegativeButton("Keep Live", null).show()
    }

    private fun endWithOutro() {
        if (phase == "idle" || phase == "stopping") return
        phase = "outro"
        if (!playIntroOrOutro(isOutro = true, autoAdvance = true)) stopAll(false) else refreshAllUi()
    }

    private fun stopAll(skipApiNote: Boolean) {
        if (phase == "idle" || phase == "stopping") return
        val sessionSecs = elapsedLiveSec()
        val prevActive = active.toList()
        val ytId = prefs.activeYtBroadcastId; val fbId = prefs.activeFbLiveId; val igId = prefs.activeIgLiveId
        val ytTok = cachedYtToken; val fbTok = prefs.str("fbToken"); val igTok = prefs.igToken()
        phase = "stopping"; refreshAllUi()

        val recPath = if (isRecordingLocal) { runCatching { stream.stopRecord() }; isRecordingLocal = false; lastRecordingPath } else null
        musicPlayer.setDuckedForMedia(false)

        val reportResults = mutableListOf<Pair<Platform, String>>()
        val remaining = AtomicInteger(0)
        var rtmpStopped = false
        fun finalizeUi() {
            main.post {
                if (remaining.get() > 0 || !rtmpStopped) return@post
                if (::aiCoach.isInitialized) aiCoach.updateBadge()
                if (!skipApiNote) {
                    if (::aiCoach.isInitialized) aiCoach.announce("Your class is complete. All platforms have stopped cleanly. Namaste!")
                    showExitSummary(LiveEndReport(sessionSecs, synchronized(reportResults) { reportResults.sortedBy { it.first.index } }, recPath))
                }
            }
        }

        if (0 in prevActive) {
            if (ytId.isNotEmpty() && !ytTok.isNullOrEmpty()) {
                remaining.incrementAndGet()
                Thread {
                    val msg = runCatching { YouTubeApi.transition(ytTok, ytId, "complete"); "Ended cleanly ✓" }.getOrElse { "Auto-stop finishing" }
                    prefs.activeYtBroadcastId = ""; prefs.scheduledYtBroadcastId = ""; prefs.scheduledYtTime = 0L
                    synchronized(reportResults) { reportResults.add(Platform.YOUTUBE to msg) }
                    remaining.decrementAndGet(); finalizeUi()
                }.start()
            } else { prefs.activeYtBroadcastId = ""; prefs.scheduledYtBroadcastId = ""; reportResults.add(Platform.YOUTUBE to "Stopped ✓") }
        }
        if (1 in prevActive) {
            if (fbId.isNotEmpty() && fbTok.isNotEmpty()) {
                remaining.incrementAndGet()
                Thread {
                    val msg = runCatching { MetaApi.endFacebookLive(fbId, fbTok); prefs.activeFbLiveId = ""; prefs.scheduledFbLiveId = ""; prefs.scheduledFbStreamUrl = ""; "Ended cleanly ✓" }
                        .getOrElse { "Check Facebook: ${it.message?.take(50)}" }
                    synchronized(reportResults) { reportResults.add(Platform.FACEBOOK to msg) }
                    remaining.decrementAndGet(); finalizeUi()
                }.start()
            } else reportResults.add(Platform.FACEBOOK to "Stopped ✓")
        }
        if (2 in prevActive) {
            if (igId.isNotEmpty() && igTok.isNotEmpty()) {
                remaining.incrementAndGet()
                Thread {
                    val msg = runCatching { MetaApi.endInstagramLive(igId, igTok); prefs.activeIgLiveId = ""; "Ended cleanly ✓" }
                        .getOrElse { "Check Instagram: ${it.message?.take(50)}" }
                    synchronized(reportResults) { reportResults.add(Platform.INSTAGRAM to msg) }
                    remaining.decrementAndGet(); finalizeUi()
                }.start()
            } else reportResults.add(Platform.INSTAGRAM to "Stopped (check IG app)")
        }

        prevActive.forEach { runCatching { stream.stopStream(MultiType.RTMP, it) }; connStates[it] = "off"; apiStates[it] = ""; viewers[it] = 0; bitrates[it] = 0L }
        main.postDelayed({
            runCatching { prevActive.firstOrNull()?.let { stream.stopStream(MultiType.RTMP, it) }; if (stream.isStreaming) stream.stopStream() }
            LiveService.stop(this)
            active = emptyList(); fbTargetUrl = null; igTargetUrl = null; liveSinceMs = 0L; phase = "idle"
            applyCameraSource(); refreshAllUi(); rtmpStopped = true; finalizeUi()
        }, 900L)
    }

    private fun showExitSummary(report: LiveEndReport) {
        exitSummaryOverlay.removeAllViews()
        val card = StudioUi.card(this, Palette.SURFACE, Palette.GOLD, 24).apply {
            elevation = dp(10).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(440).coerceAtMost(resources.displayMetrics.widthPixels - dp(40)), -2, Gravity.CENTER)
        }
        card.addView(StudioUi.label(this, "✦ CLASS COMPLETE", 12f, Palette.GOLD_DARK, bold = true).apply { gravity = Gravity.CENTER })
        card.addView(StudioUi.label(this, "Namaste • Live Ended", 22f, Palette.CREAM, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(4)) })
        card.addView(StudioUi.label(this, "Duration: ${formatTime(report.durationSec)}", 14f, Palette.GOLD_DARK, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(12)) })
        report.platformResults.forEach { (p, msg) ->
            val ok = msg.contains("✓")
            card.addView(StudioUi.row(this).apply {
                background = StudioUi.rounded(if (ok) Palette.LIVE_BG else Palette.WARN_BG, 10, if (ok) Palette.LIVE else Palette.WARN, 1, this@MainActivity)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                addView(StudioUi.label(this@MainActivity, p.displayName, 13f, Palette.CREAM, bold = true), LinearLayout.LayoutParams(dp(90), -2))
                addView(StudioUi.label(this@MainActivity, msg, 12f, if (ok) Palette.LIVE else Palette.WARN), LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        if (report.recordingPath != null) card.addView(StudioUi.label(this, "Saved MP4:\n${report.recordingPath}", 11f, Palette.MUTED).apply { setPadding(0, dp(4), 0, dp(8)) })
        card.addView(StudioUi.row(this).apply {
            setPadding(0, dp(10), 0, 0)
            addView(StudioUi.button(this@MainActivity, "Back to Studio", primary = true, heightDp = 46) { exitSummaryOverlay.visibility = View.GONE }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) } })
            addView(StudioUi.button(this@MainActivity, "Exit App", heightDp = 46) { musicPlayer.pause(); finish() }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        })
        exitSummaryOverlay.addView(card)
        exitSummaryOverlay.visibility = View.VISIBLE
    }

    private fun checkOrphanBroadcasts() {
        val fbId = prefs.activeFbLiveId; val igId = prefs.activeIgLiveId; val ytId = prefs.activeYtBroadcastId
        if (fbId.isEmpty() && igId.isEmpty() && ytId.isEmpty()) return
        AlertDialog.Builder(this).setTitle("Previous live didn't finish cleanly")
            .setMessage("End the previous live broadcasts now?")
            .setPositiveButton("END NOW") { _, _ ->
                Thread {
                    if (fbId.isNotEmpty() && prefs.str("fbToken").isNotEmpty()) runCatching { MetaApi.endFacebookLive(fbId, prefs.str("fbToken")) }
                    if (igId.isNotEmpty() && prefs.igToken().isNotEmpty()) runCatching { MetaApi.endInstagramLive(igId, prefs.igToken()) }
                    prefs.activeFbLiveId = ""; prefs.activeIgLiveId = ""; prefs.activeYtBroadcastId = ""
                    main.post { toast("Cleanup done"); refreshAllUi() }
                }.start()
            }
            .setNegativeButton("Ignore") { _, _ -> prefs.activeFbLiveId = ""; prefs.activeIgLiveId = ""; prefs.activeYtBroadcastId = "" }.show()
    }

    private fun cleanupOrphanIdsSilently() {
        val fbId = prefs.activeFbLiveId; val igId = prefs.activeIgLiveId
        prefs.activeFbLiveId = ""; prefs.activeIgLiveId = ""; prefs.activeYtBroadcastId = ""
        Thread {
            if (fbId.isNotEmpty() && prefs.str("fbToken").isNotEmpty()) runCatching { MetaApi.endFacebookLive(fbId, prefs.str("fbToken")) }
            if (igId.isNotEmpty() && prefs.igToken().isNotEmpty()) runCatching { MetaApi.endInstagramLive(igId, prefs.igToken()) }
        }.start()
    }

    // ─── Recording & RTMP Checker ───

    private fun toggleRecordButton() {
        if (phase == "idle") {
            prefs.recordLocally = !prefs.recordLocally
            toast(if (prefs.recordLocally) "Will save backup video when live" else "Backup recording off")
            refreshQuickBar(); return
        }
        if (isRecordingLocal) { runCatching { stream.stopRecord() }; isRecordingLocal = false; toast("Video saved") }
        else startLocalRecording()
        refreshQuickBar()
    }

    private fun startLocalRecording() {
        val dir = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "MyLive").apply { mkdirs() }
        val file = File(dir, "MyLive_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4")
        runCatching {
            stream.startRecord(file.absolutePath, null, RecordController.Listener { st ->
                main.post { isRecordingLocal = st == RecordController.Status.STARTED || st == RecordController.Status.RECORDING || st == RecordController.Status.RESUMED; refreshQuickBar() }
            })
            lastRecordingPath = file.absolutePath; isRecordingLocal = true
        }.onFailure { toast("Recording unavailable: ${it.message}") }
    }

    private fun checker(i: Int) = object : ConnectChecker {
        override fun onConnectionStarted(url: String) { main.post { if (phase != "idle") { connStates[i] = "connecting"; refreshAllUi() } } }
        override fun onConnectionSuccess() {
            main.post {
                if (phase == "idle") return@post
                connStates[i] = "LIVE"
                if (phase == "intro" && !introRestarted) { introRestarted = true; currentMediaSource?.restart(); currentSlateSource?.restart() }
                refreshAllUi()
            }
        }
        override fun onConnectionFailed(reason: String) {
            main.post {
                if (phase == "idle" || phase == "stopping") return@post
                val retry = stream.getStreamClient(MultiType.RTMP, i).reTry(4_000L, reason)
                connStates[i] = if (retry) "reconnecting" else "failed"
                refreshAllUi()
            }
        }
        override fun onDisconnect() { main.post { connStates[i] = "off"; bitrates[i] = 0L; refreshAllUi() } }
        override fun onAuthError() { main.post { connStates[i] = "wrong key"; refreshAllUi() } }
        override fun onAuthSuccess() {}
        override fun onNewBitrate(bitrate: Long) { main.post { bitrates[i] = bitrate } }
    }

    // ─── Account Connection Dialogs ───

    private fun requestYouTubeToken(callback: (String?) -> Unit) {
        val cached = cachedYtToken
        if (!cached.isNullOrEmpty() && SystemClock.elapsedRealtime() - cachedYtTokenMs < 40 * 60_000L) { callback(cached); return }
        ytTokenAction = callback
        val req = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(YT_SCOPE))).build()
        Identity.getAuthorizationClient(this).authorize(req)
            .addOnSuccessListener { res ->
                if (res.hasResolution() && res.pendingIntent != null) {
                    runCatching { startIntentSenderForResult(res.pendingIntent!!.intentSender, REQ_YT_AUTH, null, 0, 0, 0) }
                        .onFailure { ytTokenAction = null; callback(null) }
                } else { cachedYtToken = res.accessToken; cachedYtTokenMs = SystemClock.elapsedRealtime(); ytTokenAction = null; callback(res.accessToken) }
            }
            .addOnFailureListener { ytTokenAction = null; msgDialog("YouTube sign-in error", it.message ?: "Failed"); callback(null) }
    }

    private fun connectYouTubeAuto() {
        toast("Opening Google Sign-In…")
        requestYouTubeToken { token ->
            if (token == null) return@requestYouTubeToken
            Thread {
                try {
                    val ch = YouTubeApi.getChannelTitle(token)
                    val streams = YouTubeApi.listStreams(token)
                    val chosen = streams.firstOrNull { it.streamName == prefs.streamKey(0) } ?: streams.firstOrNull() ?: YouTubeApi.createPersistentStream(token, "My Live Stream")
                    prefs.putStr("ytChannel", ch); prefs.putStr(prefs.urlKey(0), chosen.ingestionAddress); prefs.putStr("key0", chosen.streamName)
                    prefs.putBool("ytConnected", true); prefs.setPlatformOn(0, true)
                    main.post { toast("YouTube connected: $ch ✓"); refreshAllUi() }
                } catch (e: Exception) { main.post { msgDialog("YouTube error", e.message ?: "Failed") } }
            }.start()
        }
    }

    private fun connectMetaDialog() {
        val input = EditText(this).apply {
            hint = "Paste your never-expiring Meta token"; setTextColor(Palette.CREAM); setHintTextColor(Palette.MUTED)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(input)
            addView(CheckBox(this@MainActivity).apply {
                text = "Show token"; setTextColor(Palette.CREAM)
                setOnCheckedChangeListener { _, on -> input.transformationMethod = if (on) null else PasswordTransformationMethod.getInstance() }
            })
        }
        AlertDialog.Builder(this).setTitle("Connect Facebook & Instagram").setView(box)
            .setPositiveButton("DETECT ACCOUNTS") { _, _ ->
                val tok = input.text.toString().trim()
                if (tok.length < 20) { toast("Paste a valid token"); return@setPositiveButton }
                toast("Connecting Facebook & Instagram…")
                Thread {
                    try {
                        val pages = MetaApi.fetchPagesAndInstagram(tok)
                        main.post {
                            if (pages.isEmpty()) msgDialog("No Page found", "Make sure your token selected your Facebook Page.")
                            else if (pages.size == 1) saveMetaPage(pages.first(), tok)
                            else AlertDialog.Builder(this).setTitle("Choose Page").setItems(pages.map { it.pageName }.toTypedArray()) { _, n -> saveMetaPage(pages[n], tok) }.show()
                        }
                    } catch (e: Exception) { main.post { msgDialog("Meta error", e.message ?: "Failed") } }
                }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun saveMetaPage(page: MetaPage, userToken: String) {
        prefs.putStr("fbUserToken", userToken); prefs.putStr("fbPage", page.pageId); prefs.putStr("fbPageName", page.pageName)
        prefs.putStr("fbToken", page.pageToken); prefs.setPlatformOn(1, true)
        if (page.igUserId.isNotEmpty()) {
            prefs.putStr("igUserId", page.igUserId); prefs.putStr("igUsername", page.igUsername)
            prefs.putStr("igToken", userToken); prefs.setPlatformOn(2, true)
        }
        msgDialog("Connected ✓", "Facebook: ${page.pageName}\nInstagram: ${if (page.igUsername.isNotEmpty()) "@${page.igUsername}" else "Not linked"}")
        refreshAllUi()
    }

    private fun editInstagramManualApi() {
        val igId = EditText(this).apply { setText(prefs.str("igUserId")); hint = "IG User ID"; setTextColor(Palette.CREAM) }
        val igTok = EditText(this).apply { hint = "Token (blank = keep)"; setTextColor(Palette.CREAM); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        AlertDialog.Builder(this).setTitle("Instagram ID & Token").setView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), dp(4)); addView(igId); addView(igTok) })
            .setPositiveButton("SAVE") { _, _ ->
                val id = igId.text.toString().trim(); val tok = igTok.text.toString().trim().ifEmpty { prefs.igToken() }
                if (id.isNotEmpty() && tok.isNotEmpty()) { prefs.putStr("igUserId", id); prefs.putStr("igToken", tok); prefs.setPlatformOn(2, true); refreshAllUi() }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun openSchedulePicker() {
        val c = Calendar.getInstance().apply { add(Calendar.MINUTE, 15) }
        DatePickerDialog(this, { _, y, m, d ->
            TimePickerDialog(this, { _, h, min ->
                c.set(y, m, d, h, min, 0); c.set(Calendar.MILLISECOND, 0)
                if (c.timeInMillis <= System.currentTimeMillis() + 60_000L) toast("Pick a future time")
                else AlertDialog.Builder(this).setTitle("Schedule on").setItems(arrayOf("YouTube", "Facebook", "Both YT + FB", "Reminder")) { _, n ->
                    if (n == 3) runCatching { startActivity(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra("title", "Live Yoga").putExtra("beginTime", c.timeInMillis)) }
                    if (n == 0 || n == 2) scheduleYouTube(c.timeInMillis)
                    if (n == 1 || n == 2) scheduleFacebook(c.timeInMillis)
                }.show()
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), false).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun scheduleYouTube(epochMs: Long) {
        if (!prefs.isYouTubeAutoReady()) { toast("Connect YouTube first"); return }
        requestYouTubeToken { tok ->
            if (tok == null) return@requestYouTubeToken
            Thread {
                runCatching {
                    val thumb = YouTubeApi.encodeThumbnail(this, prefs.sharedThumb(0))
                    val r = YouTubeApi.createAndBind(tok, prefs.sharedTitle(0).ifEmpty { "Live Yoga Class" }, prefs.str("desc"), Instant.ofEpochMilli(epochMs).toString(), prefs.visibility(0), prefs.streamKey(0), thumb)
                    prefs.scheduledYtBroadcastId = r.broadcastId; prefs.scheduledYtTime = epochMs
                    main.post { toast("Scheduled on YouTube ✓"); refreshAllUi() }
                }.onFailure { main.post { msgDialog("Schedule error", it.message ?: "Failed") } }
            }.start()
        }
    }

    private fun scheduleFacebook(epochMs: Long) {
        if (!prefs.isFacebookAutoReady()) { toast("Connect Facebook first"); return }
        Thread {
            runCatching {
                val r = MetaApi.scheduleFacebookLive(prefs.str("fbPage"), prefs.str("fbToken"), prefs.sharedTitle(1).ifEmpty { "Live Yoga Class" }, prefs.str("desc"), epochMs / 1000L)
                prefs.scheduledFbLiveId = r.id; prefs.scheduledFbStreamUrl = r.streamUrl; prefs.scheduledFbTime = epochMs
                main.post { toast("Scheduled on Facebook ✓"); refreshAllUi() }
            }.onFailure { main.post { msgDialog("Schedule error", it.message ?: "Failed") } }
        }.start()
    }

    private fun cancelScheduledDialog() {
        AlertDialog.Builder(this).setTitle("Cancel scheduled live?").setPositiveButton("CANCEL IT") { _, _ ->
            prefs.scheduledYtBroadcastId = ""; prefs.scheduledYtTime = 0L
            prefs.scheduledFbLiveId = ""; prefs.scheduledFbStreamUrl = ""; prefs.scheduledFbTime = 0L
            toast("Cleared"); refreshAllUi()
        }.setNegativeButton("Keep", null).show()
    }

    // ─── Details, Keys & Slates ───

    private fun editPlatformDetails(idx: Int) {
        val name = if (idx < 0) "All platforms" else Platform.byIndex(idx).displayName
        val items = mutableListOf("Write title", "Choose photo")
        if (idx >= 0) items.add("Who can watch: ${prefs.visibility(idx)}")
        AlertDialog.Builder(this).setTitle(name).setItems(items.toTypedArray()) { _, n ->
            when (n) {
                0 -> askText("$name title", 0, prefs.sharedTitle(idx)) { t ->
                    if (idx < 0) { prefs.putStr("title", t); for (i in 0..2) prefs.remove("title$i") } else prefs.putStr("title$idx", t)
                    refreshAllUi()
                }
                1 -> pickDocument(if (idx < 0) REQ_THUMB_SHARED else REQ_THUMB_YT + idx, "image/*")
                else -> {
                    val opts = when (idx) { 0 -> arrayOf("Public", "Unlisted", "Private"); 1 -> arrayOf("Public", "Test (Unpublished)"); else -> arrayOf("Public", "Practice (Only me)") }
                    AlertDialog.Builder(this).setTitle("Who can watch?").setItems(opts) { _, k ->
                        prefs.putStr("vis$idx", opts[k])
                        if (idx == 1) prefs.putBool("fbUnpublished", opts[k].startsWith("Test"))
                        if (idx == 2) prefs.putBool("igPractice", opts[k].startsWith("Practice"))
                        refreshAllUi()
                    }.show()
                }
            }
        }.show()
    }

    private fun editDescription() {
        val input = EditText(this).apply { setText(prefs.str("desc")); hint = "Write class description…"; minLines = 4; gravity = Gravity.TOP; setTextColor(Palette.CREAM) }
        AlertDialog.Builder(this).setTitle("Description").setView(LinearLayout(this).apply { setPadding(dp(20), dp(10), dp(20), dp(4)); addView(input) })
            .setPositiveButton("SAVE") { _, _ -> prefs.putStr("desc", input.text.toString()); toast("Saved") }.setNegativeButton("Cancel", null).show()
    }

    private fun viewOrEditKey(i: Int) {
        val ex = prefs.streamKey(i)
        if (ex.isEmpty()) { editKeyDialog(i); return }
        AlertDialog.Builder(this).setTitle("${Platform.byIndex(i).displayName} Key").setMessage("URL:\n${prefs.serverUrl(i)}\n\nKey: ••••${ex.takeLast(4)}")
            .setPositiveButton("OK", null).setNeutralButton("Change") { _, _ -> editKeyDialog(i) }
            .setNegativeButton("Clear") { _, _ -> prefs.remove("key$i"); refreshAllUi() }.show()
    }

    private fun editKeyDialog(i: Int) {
        val url = EditText(this).apply { setText(prefs.serverUrl(i)); hint = "rtmps://..."; setTextColor(Palette.CREAM) }
        val key = EditText(this).apply { hint = "Paste stream key"; setTextColor(Palette.CREAM); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        AlertDialog.Builder(this).setTitle("${Platform.byIndex(i).displayName} Manual Key").setView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), dp(4)); addView(url); addView(key) })
            .setPositiveButton("SAVE") { _, _ ->
                val u = url.text.toString().trim(); val k = key.text.toString().trim().ifEmpty { prefs.streamKey(i) }
                if (u.startsWith("rtmp") && k.length >= 6) { prefs.putStr(prefs.urlKey(i), u); prefs.putStr("key$i", k); prefs.setPlatformOn(i, true); refreshAllUi() }
                else toast("Check URL and key")
            }.setNegativeButton("Cancel", null).show()
    }

    private fun editSlateSettings() {
        fun f(v: String, h: String, num: Boolean = false) = EditText(this).apply { setText(v); hint = h; setTextColor(Palette.CREAM); if (num) inputType = InputType.TYPE_CLASS_NUMBER }
        val st = f(prefs.studioName, "Studio name"); val it = f(prefs.introTitle, "Welcome headline"); val isec = f(prefs.introSeconds.toString(), "Welcome seconds", true)
        val ot = f(prefs.outroTitle, "Ending headline"); val os = f(prefs.outroSubtitle, "Ending message"); val osec = f(prefs.outroSeconds.toString(), "Ending seconds", true)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(st); addView(it); addView(isec); addView(ot); addView(os); addView(osec)
        }
        AlertDialog.Builder(this).setTitle("Edit Welcome & Ending Text").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("SAVE") { _, _ ->
                prefs.studioName = st.text.toString().trim().ifEmpty { "ATMIK YOGA & FITNESS" }
                prefs.introTitle = it.text.toString().trim().ifEmpty { "Starting Soon" }
                prefs.introSeconds = isec.text.toString().toIntOrNull() ?: 8
                prefs.outroTitle = ot.text.toString().trim().ifEmpty { "Namaste • Thank You" }
                prefs.outroSubtitle = os.text.toString().trim()
                prefs.outroSeconds = osec.text.toString().toIntOrNull() ?: 10
                toast("Saved!"); rebuildDevicesTab()
            }.setNegativeButton("Cancel", null).show()
    }

    // ─── iPhone Scanner, JBL Bridge & Helpers ───

    private fun editPhoneAddress() = askText("Upstairs iPhone IP (e.g. 192.168.1.20)", 0, prefs.phoneUrl) { raw ->
        val url = when { raw.isEmpty() -> ""; raw.startsWith("rtsp://") -> raw; else -> "rtsp://admin:admin@$raw:8554/live" }
        prefs.phoneUrl = url
        applyCameraSource(); refreshAllUi()
    }

    private fun initJblServer() {
        if (!prefs.jblBridgeEnabled || jblServer?.isRunning() == true) return
        jblServer = JblWebServer(
            context = this, prefs = prefs, getPositionMs = { AudioState.musicPositionMs },
            onSongUploaded = { track ->
                main.post {
                    val list = prefs.getPlaylist().toMutableList().apply { add(track) }
                    prefs.setPlaylist(list); musicPlayer.setPlaylist(list); refreshMusicUi()
                    toast("Song added from JBL phone: ${track.title}")
                }
            },
            onControl = { action ->
                main.post {
                    when (action) {
                        "mode_files" -> setMusicSourceMode("files")
                        "mode_youtube" -> setMusicSourceMode("youtube")
                        "yt_next" -> ytNext()
                        "yt_prev" -> ytPrev()
                        "yt_toggle" -> ytToggle()
                        "next" -> if (AudioState.musicSourceMode == "youtube") ytNext() else musicPlayer.next()
                        "prev" -> if (AudioState.musicSourceMode == "youtube") ytPrev() else musicPlayer.prev()
                        else -> if (AudioState.musicSourceMode == "youtube") ytToggle() else musicPlayer.togglePlayPause()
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
                if (url == null) findPhone(false)
                else { prefs.phoneUrl = url; applyCameraSource(); toast("Upstairs iPhone connected ✓"); refreshAllUi() }
            }.addOnFailureListener { toast("Scanner not ready — try Auto-Find") }
    }

    private fun findPhone(silentIfMissing: Boolean) {
        val current = prefs.phoneUrl.ifEmpty { "rtsp://admin:admin@0.0.0.0:8554/live" }
        if (!silentIfMissing) toast("Searching Wi-Fi for upstairs iPhone…")
        Thread {
            try {
                val uri = URI(current); val oldHost = uri.host ?: "0.0.0.0"; val oldPort = if (uri.port > 0) uri.port else 8554
                fun probe(ip: String, port: Int) = runCatching { Socket().use { it.connect(InetSocketAddress(ip, port), 500) }; true }.getOrDefault(false)
                if (oldHost != "0.0.0.0" && probe(oldHost, oldPort)) { main.post { if (!silentIfMissing) toast("iPhone connected at $oldHost ✓") }; return@Thread }
                val localIp = JblWebServer.localIpv4() ?: run { main.post { if (!silentIfMissing) toast("Connect to Wi-Fi first") }; return@Thread }
                val prefix = localIp.substringBeforeLast('.')
                val pool = Executors.newFixedThreadPool(40)
                val found = (1..254).map { "$prefix.$it" }
                    .flatMap { ip -> listOf(8554, 554).map { p -> pool.submit<Pair<String, Int>?> { if (probe(ip, p)) ip to p else null } } }
                    .mapNotNull { runCatching { it.get() }.getOrNull() }.distinct()
                pool.shutdown()
                main.post {
                    when (found.size) {
                        0 -> if (!silentIfMissing) toast("iPhone not found. Keep 'RTSP Camera' open & started upstairs.")
                        1 -> saveFoundIp(current, found[0].first, found[0].second)
                        else -> AlertDialog.Builder(this).setTitle("Pick your iPhone").setItems(found.map { "${it.first}:${it.second}" }.toTypedArray()) { _, n -> saveFoundIp(current, found[n].first, found[n].second) }.show()
                    }
                }
            } catch (e: Exception) { main.post { if (!silentIfMissing) toast("Search error: ${e.message}") } }
        }.start()
    }

    private fun saveFoundIp(template: String, ip: String, port: Int) {
        val updated = runCatching {
            val u = URI(template); val auth = u.rawUserInfo?.let { "$it@" }.orEmpty(); val path = u.rawPath?.takeIf { it.isNotEmpty() } ?: "/live"
            "rtsp://$auth$ip:$port$path"
        }.getOrDefault("rtsp://admin:admin@$ip:$port/live")
        prefs.phoneUrl = updated
        if (currentScene == Scene.CAMERA && phase == "idle") applyCameraSource()
        toast("Upstairs iPhone connected ✓"); refreshAllUi()
    }

    private fun demo(kind: Int) {
        demoBox.removeAllViews()
        demoBox.visibility = if (kind < 0) View.GONE else View.VISIBLE
        if (kind < 0) return

        val pName = listOf("YouTube Live Preview", "Facebook Live Preview", "Instagram Live Preview")[kind]
        val pColor = listOf(Palette.YT, Palette.FB, Palette.IG)[kind]
        val title = prefs.sharedTitle(kind).ifEmpty { prefs.studioName }
        val thumbUri = prefs.sharedThumb(kind)
        val descPreview = prefs.str("desc").take(60)

        // Top viewer chrome
        demoBox.addView(StudioUi.row(this).apply {
            setBackgroundColor(0xB8000000.toInt())
            setPadding(dp(10), dp(6), dp(8), dp(6))
            addView(StudioUi.badge(this@MainActivity, "● LIVE", 0xFFFFFFFF.toInt(), pColor).apply {
                textSize = 10f; setPadding(dp(8), dp(3), dp(8), dp(3))
            })
            addView(StudioUi.label(
                this@MainActivity,
                when (kind) {
                    0 -> "  ${prefs.studioName}  •  👁 124"
                    1 -> "  ${prefs.str("fbPageName").ifEmpty { prefs.studioName }}  •  👁 92"
                    else -> "  @${prefs.str("igUsername").ifEmpty { "your_instagram" }}  •  👁 86"
                },
                11f, 0xFFFFFFFF.toInt(), bold = true
            ), LinearLayout.LayoutParams(0, -2, 1f))
            addView(StudioUi.badge(this@MainActivity, "✕ Close", 0xFFFFFFFF.toInt(), 0x55FFFFFF).apply {
                textSize = 10f; setPadding(dp(8), dp(3), dp(8), dp(3))
                setOnClickListener { demo(-1) }
            })
        })

        // Middle transparent area showing real framing / crop guidance
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        if (kind == 2 && preparedShape == ShapeMode.WIDE_16_9) {
            middle.addView(StudioUi.label(this, "⚠ Sides will be cropped on Instagram!\nSwitch Screen Shape to 'Wide in Tall' or 'Shorts 9:16'", 12f, 0xFFFFFFFF.toInt(), bold = true).apply {
                gravity = Gravity.CENTER
                background = StudioUi.rounded(0xCCDC2626.toInt(), 12, 0xFFFFFFFF.toInt(), 1, this@MainActivity)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            })
        } else {
            middle.addView(StudioUi.label(this, "$pName • ${preparedShape.label}", 10f, 0xCCFFF8E1.toInt(), bold = true).apply {
                background = StudioUi.rounded(0x66000000, 10, 0, 0, this@MainActivity)
                setPadding(dp(8), dp(3), dp(8), dp(3))
            })
        }
        demoBox.addView(middle)

        // Bottom realistic viewer overlay (title, optional thumbnail badge, sample chat/reactions)
        demoBox.addView(StudioUi.row(this).apply {
            setBackgroundColor(0xC40E0D11.toInt())
            setPadding(dp(10), dp(7), dp(10), dp(7))
            if (thumbUri.isNotEmpty()) {
                runCatching {
                    addView(ImageView(this@MainActivity).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageURI(Uri.parse(thumbUri))
                        layoutParams = LinearLayout.LayoutParams(dp(56), dp(34)).apply { rightMargin = dp(8) }
                    })
                }
            }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                addView(StudioUi.label(this@MainActivity, title, 12f, 0xFFFFFFFF.toInt(), bold = true).apply { maxLines = 1 })
                val sampleLine = when (kind) {
                    0 -> if (descPreview.isNotEmpty()) descPreview else "💬 Priya: Namaste! Voice & music are super clear!"
                    1 -> "👍 ❤️ 👏  💬 Anita: Ready for class!"
                    else -> "💬 Comment…  ❤  ↗  (Safe zone check)"
                }
                addView(StudioUi.label(this@MainActivity, sampleLine, 10f, 0xDDD4AF37.toInt()).apply { maxLines = 1 })
            })
        })
        demoBox.setOnClickListener { demo(-1) }
    }

    private fun toggleMute() { AudioState.muted = !AudioState.muted; musicPlayer.refreshMute(); refreshQuickBar() }

    private fun restartStudio() {
        if (streamReady) runCatching { stream.release() }
        streamReady = false; recreate()
    }

    private fun pickDocument(code: Int, mime: String, multiple: Boolean = false) {
        runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).apply { if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, code) }
            .onFailure { toast("No file picker found") }
    }

    private fun queryDisplayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: "Song"

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_AI_SPEECH) {
            if (resultCode == RESULT_OK && data != null) {
                val spoken = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
                if (spoken.isNotBlank() && ::aiCoach.isInitialized) aiCoach.handleVoiceInput(spoken)
            }
            return
        }
        if (requestCode == REQ_YT_AUTH) {
            val cb = ytTokenAction; ytTokenAction = null
            if (resultCode != RESULT_OK || data == null) { cb?.invoke(null); return }
            runCatching {
                val tok = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data).accessToken
                cachedYtToken = tok; cachedYtTokenMs = SystemClock.elapsedRealtime(); cb?.invoke(tok)
            }.onFailure { toast("Sign-in error: ${it.message}"); cb?.invoke(null) }
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_MUSIC) {
            val uris = mutableListOf<Uri>()
            data.clipData?.let { c -> for (i in 0 until c.itemCount) uris.add(c.getItemAt(i).uri) } ?: data.data?.let { uris.add(it) }
            if (uris.isEmpty()) return
            val list = prefs.getPlaylist().toMutableList()
            uris.forEach { u -> runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }; list.add(PlaylistTrack(u.toString(), queryDisplayName(u))) }
            prefs.setPlaylist(list); musicPlayer.setPlaylist(list); toast("Added ${uris.size} song(s)!"); refreshMusicUi(); return
        }
        val uri = data.data ?: return
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        when (requestCode) {
            REQ_INTRO -> { prefs.putStr("intro", uri.toString()); toast("Intro saved"); rebuildDevicesTab() }
            REQ_OUTRO -> { prefs.putStr("outro", uri.toString()); toast("Ending saved"); rebuildDevicesTab() }
            REQ_SLATE_IMG -> { prefs.slateImageUri = uri.toString(); toast("Background saved"); rebuildDevicesTab() }
            REQ_THUMB_SHARED -> { prefs.putStr("thumb", uri.toString()); for (p in 0..2) prefs.remove("thumb$p"); toast("Photo saved"); refreshAllUi() }
            REQ_THUMB_YT, REQ_THUMB_FB, REQ_THUMB_IG -> { prefs.putStr("thumb${requestCode - REQ_THUMB_YT}", uri.toString()); toast("Photo saved"); refreshAllUi() }
        }
    }

    private fun refreshPinSecurityButtons() {
        val has = PinSecurity.hasPin(prefs)
        changePinBtn?.text = if (has) "Change PIN" else "Set Studio PIN"
        turnOffPinBtn?.visibility = if (has) View.VISIBLE else View.GONE
    }

    private fun verifyCurrentPinThen(title: String, resetLockoutOnSuccess: Boolean = true, onVerified: () -> Unit) {
        val rem = PinSecurity.remainingLockoutMs(this, prefs)
        if (rem > 0L) {
            toast("Locked! Try again in ${PinSecurity.formatRemaining(rem)}")
            return
        }
        askText(title, 2) { entered ->
            if (entered.isEmpty()) return@askText
            Thread {
                val res = PinSecurity.verifyPin(this, prefs, entered, resetLockoutOnSuccess = resetLockoutOnSuccess)
                main.post {
                    if (isDestroyed || isFinishing) return@post
                    when (res) {
                        is PinCheckResult.Success -> onVerified()
                        is PinCheckResult.Wrong ->
                            toast("Wrong PIN — ${res.attemptsLeft} ${if (res.attemptsLeft == 1) "try" else "tries"} left.")
                        is PinCheckResult.LockedOut -> {
                            toast("3 wrong tries! Locked for ${res.lockMinutes} min.")
                            if (phase == "idle") {
                                main.removeCallbacks(ticker)
                                jblServer?.stop(); jblServer = null
                                if (streamReady) { runCatching { stream.release() }; streamReady = false }
                                unlocked = false
                                startGate()
                            }
                        }
                    }
                }
            }.start()
        }
    }

    private fun promptSaveNewPin() {
        askText("New PIN / Password (4+ chars)", 2) { first ->
            if (first.length < 4) { toast("Use at least 4 digits or characters"); return@askText }
            askText("Confirm new PIN / Password", 2) { second ->
                if (first != second) { toast("PINs did not match"); return@askText }
                Thread {
                    PinSecurity.setNewPin(prefs, first)
                    main.post {
                        if (isDestroyed || isFinishing) return@post
                        refreshPinSecurityButtons()
                        toast("Studio PIN updated securely ✓")
                    }
                }.start()
            }
        }
    }

    private fun changePinDialog() {
        if (PinSecurity.hasPin(prefs)) verifyCurrentPinThen("Enter current PIN to change") { promptSaveNewPin() }
        else promptSaveNewPin()
    }

    private fun turnOffPinDialog() {
        if (!PinSecurity.hasPin(prefs)) return
        if (FaceSecurity.enrolledCount(this) > 0) {
            AlertDialog.Builder(this)
                .setTitle("Face Lock is Active")
                .setMessage("PIN + Face Lock work together for full security. Remove your enrolled faces in 'Face Lock' first if you really want to turn off PIN.")
                .setPositiveButton("OK", null).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Turn Off Studio PIN?")
            .setMessage("Anyone using this tablet will be able to open My Live without a PIN. Enter your current PIN to confirm.")
            .setPositiveButton("VERIFY & TURN OFF") { _, _ ->
                verifyCurrentPinThen("Enter current PIN to disable") {
                    PinSecurity.disablePin(prefs)
                    refreshPinSecurityButtons()
                    toast("PIN turned off")
                }
            }
            .setNegativeButton("Keep PIN", null)
            .show()
    }

    private fun askText(title: String, kind: Int, initial: String = "", cancelable: Boolean = true, onDone: (String) -> Unit) {
        val input = EditText(this).apply {
            inputType = when (kind) { 1 -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; 2 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
            setText(initial); setSelection(text.length); setTextColor(Palette.CREAM); imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(4)); addView(input)
            if (kind != 0) addView(CheckBox(this@MainActivity).apply {
                text = "Show input"; setTextColor(Palette.CREAM)
                setOnCheckedChangeListener { _, on -> input.transformationMethod = if (on) null else PasswordTransformationMethod.getInstance(); input.setSelection(input.text.length) }
            })
        }
        val d = AlertDialog.Builder(this).setTitle(title).setView(box).setCancelable(cancelable)
            .setPositiveButton("SAVE") { _, _ -> onDone(input.text.toString().trim()) }
            .apply { if (cancelable) setNegativeButton("Cancel", null) }.create()
        input.setOnEditorActionListener { _, _, _ -> d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); true }
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE); d.show(); input.requestFocus()
    }

    private fun checkForUpdate() {
        if (phase != "idle") { toast("Update after ending live"); return }
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Allow installs from My Live, then tap again")
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }; return
        }
        toast("Checking for updates…")
        Thread {
            try {
                val repo = BuildConfig.REPO.ifEmpty { "atmik-yoga-fitness/MyLive" }
                val json = JSONObject(URL("https://api.github.com/repos/$repo/releases/latest").readText())
                val tag = json.getString("tag_name")
                val code = Regex("\\d+").find(tag)?.value?.toIntOrNull() ?: 0
                if (code <= BuildConfig.VERSION_CODE) { main.post { toast("Already up to date (v${BuildConfig.VERSION_NAME})") }; return@Thread }
                val assets = json.getJSONArray("assets")
                val url = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk", true) }?.getString("browser_download_url") ?: throw Exception("No APK found")
                main.post { toast("Downloading $tag…") }
                val dm = getSystemService(DownloadManager::class.java)
                val id = dm.enqueue(DownloadManager.Request(Uri.parse(url)).setTitle("My Live $tag").setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE).setDestinationInExternalFilesDir(this, null, "MyLive-$tag.apk"))
                var st = DownloadManager.STATUS_RUNNING
                while (st == DownloadManager.STATUS_PENDING || st == DownloadManager.STATUS_RUNNING || st == DownloadManager.STATUS_PAUSED) {
                    Thread.sleep(1000L)
                    dm.query(DownloadManager.Query().setFilterById(id))?.use { st = if (it.moveToFirst()) it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else DownloadManager.STATUS_FAILED } ?: break
                }
                main.post {
                    if (st == DownloadManager.STATUS_SUCCESSFUL && phase == "idle") startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(dm.getUriForDownloadedFile(id), "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    else toast("Download failed — try later")
                }
            } catch (e: Exception) { main.post { toast("Update error: ${e.message}") } }
        }.start()
    }

    private fun copyText(label: String, text: String) { getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text)) }
    private fun msgDialog(title: String, msg: String) { AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show() }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = StudioUi.dp(this, v)

    override fun onDestroy() {
        stopPinLockTicker()
        faceLockController?.close(); faceLockController = null
        main.removeCallbacksAndMessages(null)
        AppLog.onUpdate = null
        if (::previewSurface.isInitialized) runCatching { previewSurface.holder.removeCallback(previewHolderCallback) }
        jblServer?.stop(); jblServer = null
        if (Build.VERSION.SDK_INT >= 33) (backCallback as? OnBackInvokedCallback)?.let { runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) } }
        if (::musicPlayer.isInitialized) musicPlayer.release()
        if (::aiCoach.isInitialized) aiCoach.release()
        if (streamReady) runCatching { if (isRecordingLocal) stream.stopRecord(); stream.release() }
        if (phase == "idle") LiveService.stop(this)
        super.onDestroy()
    }
}
