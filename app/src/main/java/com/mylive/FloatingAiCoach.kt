package com.mylive

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** Real-time snapshot analyzed automatically by the circular **Live** AI assistant. */
data class CoachSnapshot(
    val studioName: String,
    val phase: String,
    val ytReady: Boolean,
    val fbReady: Boolean,
    val igReady: Boolean,
    val ytOn: Boolean,
    val fbOn: Boolean,
    val igOn: Boolean,
    val phoneSet: Boolean,
    val phoneConnected: Boolean,
    val phoneVoice: Boolean,
    val jblLinked: Boolean,
    val jblClientType: String,
    val jblUrl: String,
    val songCount: Int,
    val ytSongCount: Int,
    val musicSourceMode: String,
    val musicPlaying: Boolean,
    val shapeMode: ShapeMode,
    val audioMode: AudioMode,
    val titleSet: Boolean,
    val tabletMicOff: Boolean,
    val duckEnabled: Boolean,
    val liveAlert: String
)

/** One automatically verified step (zero manual checkboxes — ticks itself!). */
data class AutoStep(
    val id: String,
    val title: String,
    val ok: Boolean,
    val tab: Int,
    val doText: String,
    val dontText: String,
    val voicePrompt: String,
    val doneSpeak: String
)

/**
 * Pure circular glowing AI orb named **"Live"** with subtle animated progress ring,
 * breathing halo, and speaking ripple!
 */
class LiveOrbView(context: Context) : View(context) {
    var ready = false
    var speaking = false
    var alert = false
    var progress = 0f
    var badgeText = "0/9"

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFDF3D1.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private var tickMs = 0L

    private val anim = object : Runnable {
        override fun run() {
            tickMs += 40L
            if (isAttachedToWindow && visibility == VISIBLE) {
                invalidate()
                postDelayed(this, 40L)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(anim)
        post(anim)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(anim)
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val size = min(w, h)
        if (size <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val coreR = size * 0.36f
        val phase = tickMs / if (speaking) 180.0 else 900.0
        val pulse = (sin(phase).toFloat() + 1f) * 0.5f

        // Soft animated glowing halo
        val haloR = coreR + size * (if (speaking || alert) 0.14f * pulse + 0.04f else 0.08f * pulse + 0.02f)
        val glowColor = when {
            alert -> 0x77DC2626
            ready -> 0x5516A34A
            else -> 0x66C99A2E
        }
        haloPaint.shader = RadialGradient(cx, cy, haloR, glowColor, 0x00000000, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, haloR, haloPaint)

        // Core circular gradient orb
        val c1 = when {
            alert -> 0xFFEF4444.toInt()
            ready -> 0xFF22C55E.toInt()
            else -> 0xFFE8BE52.toInt()
        }
        val c2 = when {
            alert -> 0xFFB91C1C.toInt()
            ready -> 0xFF15803D.toInt()
            else -> 0xFFB0821A.toInt()
        }
        corePaint.shader = RadialGradient(cx - coreR * 0.3f, cy - coreR * 0.3f, coreR * 1.4f, c1, c2, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, coreR, corePaint)

        // Progress ring wrapping the circle
        val ringR = coreR + size * 0.055f
        val sw = size * 0.048f
        ringBgPaint.color = 0x33FFFFFF
        ringBgPaint.strokeWidth = sw
        c.drawCircle(cx, cy, ringR, ringBgPaint)

        ringPaint.color = if (ready) 0xFF86EFAC.toInt() else 0xFFFFFFFF.toInt()
        ringPaint.strokeWidth = sw
        rect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
        c.drawArc(rect, -90f, 360f * progress.coerceIn(0f, 1f), false, ringPaint)

        // Label "Live" centered inside the orb
        titlePaint.textSize = size * 0.21f
        val textY = if (speaking) cy - size * 0.01f else cy + size * 0.04f
        c.drawText("Live", cx, textY, titlePaint)

        if (speaking) {
            // Subtle live voice bars when speaking aloud
            wavePaint.strokeWidth = size * 0.028f
            for (i in -2..2) {
                val barH = size * (0.04f + 0.04f * abs(sin(tickMs / 110.0 + i * 0.9)).toFloat())
                val bx = cx + i * size * 0.055f
                val by = cy + size * 0.14f
                c.drawLine(bx, by - barH / 2f, bx, by + barH / 2f, wavePaint)
            }
        } else {
            subPaint.textSize = size * 0.115f
            c.drawText(if (alert) "ALERT !" else if (ready) "READY ✓" else badgeText, cx, cy + size * 0.19f, subPaint)
        }
    }
}

/**
 * Personalized circular AI Assistant named **"Live"**.
 * - Pure draggable circular orb named **Live** with live completion arc + speaking animation.
 * - **Automatic real-time studio analysis**: auto-ticks every step (`✓`) the instant you finish it
 *   — ZERO manual checkboxes!
 * - **Natural humanistic voice (`TextToSpeech`)**: automatically selects the warmest high-quality
 *   voice on your Redmi Pad 2 (with Voice Picker, Mute toggle, and Repeat button!).
 * - **True Side-by-Side Walkthrough Mode**: docks neatly on the side with NO dimmed backdrop so you
 *   can tap the real buttons on `Live` / `Devices` / `Sound` / `Accounts` while **Live** speaks
 *   what TO DO, what NOT to do, celebrates each auto-tick, and moves straight to the next step!
 * - Supports **English + Hinglish** chat AND **voice questions (`🎙`)**!
 */
class FloatingAiCoach(
    private val context: Context,
    private val prefs: Prefs,
    private val getSnapshot: () -> CoachSnapshot,
    private val onJumpTab: (Int) -> Unit,
    private val onFixShape: (ShapeMode) -> Unit,
    private val onRefreshCamera: () -> Unit,
    private val onStartVoiceInput: () -> Unit,
    private val onAutoFixAll: () -> String,
    private val onAutoFindPhone: () -> Unit,
    private val onShowJblQr: () -> Unit,
    private val onOpenYtSongs: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = StudioUi.dp(context, v)

    // UI nodes
    val orb: LiveOrbView
    val panel: FrameLayout       // Full expanded AI dialog
    val dockCard: LinearLayout   // Side-by-side non-blocking floating guide!
    private val headerOrb: LiveOrbView
    private val dockOrb: LiveOrbView
    private val statusLine: TextView
    private val voiceBtn: TextView
    private val checklistBox: LinearLayout
    private val chatLog: LinearLayout
    private val chatScroll: ScrollView
    private val input: EditText
    private val dockStepTitle: TextView
    private val dockDoText: TextView
    private val dockDontText: TextView
    private val dockProgress: TextView
    private val dockMuteBtn: TextView

    // Voice (TextToSpeech)
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var voiceEnabled = prefs.bool("liveAiVoice", true)
    @Volatile private var isSpeaking = false
    private var lastAnalyzedStates = mutableMapOf<String, Boolean>()
    private var lastChecklistKey = ""
    private var lastSpokenStepId = ""
    private var greetedThisOpen = false
    private var inSideBySide = false
    private var userMutedForLive = false

    init {
        initTts()

        // 1. Draggable circular orb named "Live"
        orb = LiveOrbView(context).apply {
            elevation = dp(10).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(80), dp(80), Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(16), dp(78))
            }
        }
        setupDraggableTap(orb) { openFullPanel() }

        // 2. Full Circular-Header Expanded Panel
        headerOrb = LiveOrbView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
        }
        statusLine = StudioUi.label(context, "Analyzing your studio…", 12f, Palette.MUTED)
        voiceBtn = StudioUi.badge(context, if (voiceEnabled) "🔊 Voice On" else "🔇 Muted", Palette.GOLD_DARK, Palette.GOLD_TINT).apply {
            setOnClickListener { toggleVoice() }
        }
        checklistBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        chatLog = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        chatScroll = ScrollView(context).apply {
            addView(chatLog)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        input = EditText(context).apply {
            hint = "Ask Live (type or tap 🎙)…"
            textSize = 13f
            setTextColor(Palette.CREAM)
            setHintTextColor(Palette.MUTED)
            background = StudioUi.rounded(Palette.CARD_ALT, 20, Palette.BORDER, 1, context)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        input.setOnEditorActionListener { _, _, _ -> sendText(); true }

        val fullCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = StudioUi.rounded(Palette.SURFACE, 24, Palette.GOLD, 2, context)
            elevation = dp(14).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            val w = (context.resources.displayMetrics.widthPixels * 0.56f).toInt().coerceIn(dp(340), dp(540))
            val h = (context.resources.displayMetrics.heightPixels * 0.86f).toInt().coerceIn(dp(400), dp(650))
            layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)

            // Circular orb header row
            addView(StudioUi.row(context).apply {
                addView(headerOrb)
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, dp(8), 0)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    addView(StudioUi.label(context, "Live • Your Personal AI", 17f, Palette.CREAM, bold = true))
                    addView(statusLine)
                })
                addView(voiceBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
                addView(StudioUi.badge(context, "Voice Style", Palette.INFO, Palette.INFO_BG).apply {
                    setOnClickListener { pickVoiceDialog() }
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
                })
                addView(StudioUi.badge(context, "✕", Palette.CREAM, Palette.CARD_ALT).apply {
                    setOnClickListener { closeAllPanels() }
                })
            })

            // Prominent Side-by-Side Guided Mode + 1-tap Auto-Fix row
            addView(StudioUi.row(context).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(6) }
                addView(StudioUi.button(context, "▶ Guide Side-by-Side", primary = true, heightDp = 42) {
                    enterSideBySide()
                }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1.55f).apply { rightMargin = dp(6) } })
                addView(StudioUi.button(context, "⚡ Auto-Fix", heightDp = 42) {
                    val summary = onAutoFixAll()
                    addBotBubble("⚡ $summary")
                    speak(summary)
                    lastChecklistKey = ""
                    updateBadge()
                }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
            })

            // Auto-analyzed checklist (scrolls gently if screen is short)
            addView(StudioUi.label(context, "AUTO-ANALYZED STUDIO CHECK (Ticks automatically ✓)", 10f, Palette.GOLD_DARK, bold = true).apply {
                setPadding(dp(2), dp(2), dp(2), dp(2))
            })
            addView(ScrollView(context).apply {
                addView(checklistBox)
                layoutParams = LinearLayout.LayoutParams(-1, dp(170))
            })

            // Chat header + quick question chips
            addView(StudioUi.row(context).apply {
                setPadding(0, dp(6), 0, dp(4))
                listOf(
                    "Diagnose" to "check everything diagnose",
                    "JBL App" to "jbl qr companion app",
                    "YouTube" to "youtube songs music",
                    "AirPods" to "teacher airpods voice setup",
                    "IG Wide" to "instagram wide 16:9 or shorts"
                ).forEach { (label, query) ->
                    addView(StudioUi.button(context, label, heightDp = 30) {
                        addUserBubble(label); answer(query)
                    }.apply {
                        textSize = 9.5f; setPadding(dp(2), dp(2), dp(2), dp(2))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(3) }
                    })
                }
            })

            addView(chatScroll)

            // Input bar with 🎙 voice button
            addView(StudioUi.row(context).apply {
                setPadding(0, dp(6), 0, 0)
                addView(StudioUi.button(context, "🎙", heightDp = 40) { onStartVoiceInput() }.apply {
                    textSize = 16f; setPadding(0, 0, 0, 0)
                    layoutParams = LinearLayout.LayoutParams(dp(44), -2).apply { rightMargin = dp(6) }
                })
                addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                addView(StudioUi.button(context, "Ask", primary = true, heightDp = 40) { sendText() }.apply {
                    layoutParams = LinearLayout.LayoutParams(dp(64), -2)
                })
            })
        }

        panel = FrameLayout(context).apply {
            visibility = View.GONE
            setBackgroundColor(0x66141118)
            setOnClickListener { closeAllPanels() }
            fullCard.isClickable = true
            addView(fullCard)
        }

        // 3. Non-Blocking Side-by-Side Walkthrough Dock (pinned top-left over dark preview surround
        //    so ALL right-side tabs AND bottom Scene / GO LIVE buttons stay 100% reachable!)
        dockOrb = LiveOrbView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(6) }
        }
        dockProgress = StudioUi.badge(context, "0/8", Palette.GOLD_DARK, Palette.GOLD_TINT)
        dockMuteBtn = StudioUi.badge(context, if (voiceEnabled) "🔊" else "🔇", Palette.CREAM, Palette.CARD_ALT).apply {
            setOnClickListener { toggleVoice() }
        }
        dockStepTitle = StudioUi.label(context, "Checking your setup…", 13f, Palette.CREAM, bold = true)
        dockDoText = StudioUi.label(context, "", 12f, Palette.CREAM)
        dockDontText = StudioUi.label(context, "", 11f, Palette.ERROR)

        dockCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = StudioUi.rounded(0xFAFFFFFF.toInt(), 20, Palette.GOLD, 2, context)
            elevation = dp(12).toFloat()
            setPadding(dp(12), dp(10), dp(12), dp(10))
            val dw = (context.resources.displayMetrics.widthPixels * 0.44f).toInt().coerceIn(dp(290), dp(430))
            layoutParams = FrameLayout.LayoutParams(dw, -2, Gravity.TOP or Gravity.START).apply {
                setMargins(dp(12), dp(58), 0, 0)
            }

            addView(StudioUi.row(context).apply {
                addView(dockOrb)
                addView(StudioUi.label(context, "Live Guide", 13f, Palette.GOLD_DARK, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(dockProgress, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(5) })
                addView(dockMuteBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(5) })
                addView(StudioUi.badge(context, "Expand", Palette.INFO, Palette.INFO_BG).apply {
                    setOnClickListener { inSideBySide = false; dockCard.visibility = View.GONE; openFullPanel() }
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(5) }
                })
                addView(StudioUi.badge(context, "✕", Palette.CREAM, Palette.CARD_ALT).apply {
                    setOnClickListener { closeAllPanels() }
                })
            })
            addView(dockStepTitle.apply { setPadding(0, dp(5), 0, dp(2)) })
            addView(dockDoText)
            addView(dockDontText.apply { setPadding(0, dp(3), 0, dp(5)) })
            addView(StudioUi.row(context).apply {
                addView(StudioUi.button(context, "🔊 Repeat", heightDp = 32) { repeatCurrentStepVoice() }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
                })
                addView(StudioUi.button(context, "Open Tab →", primary = true, heightDp = 32) {
                    val next = analyze(getSnapshot()).firstOrNull { !it.ok }
                    if (next != null) onJumpTab(next.tab)
                }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1.2f).apply { rightMargin = dp(4) } })
                addView(StudioUi.button(context, "🎙 Talk", heightDp = 32) { onStartVoiceInput() }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 0.9f)
                })
            })
        }

        addBotBubble("Namaste! I am Live, your personal studio assistant. I automatically check every part of your setup and tick it off as soon as it works — no manual checkboxes! Tap 'Guide Me Step-by-Step' to set up side-by-side with my voice.")
    }

    fun attachTo(root: FrameLayout) {
        root.addView(orb)
        root.addView(dockCard)
        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
    }

    // ─── Automatic Real-Time Studio Analyzer (Zero Manual Checkboxes!) ───

    private fun analyze(s: CoachSnapshot): List<AutoStep> {
        val anyDest = s.ytOn || s.fbOn || s.igOn
        val accOk = anyDest && (!s.ytOn || s.ytReady) && (!s.fbOn || s.fbReady) && (!s.igOn || s.igReady)
        val needJblPhone = s.audioMode == AudioMode.JBL_PHONE
        val songsOk = !needJblPhone || s.songCount > 0 || s.ytSongCount > 0 || s.jblLinked
        val jblOk = !needJblPhone || s.jblLinked
        val shapeOk = !(s.igOn && s.shapeMode == ShapeMode.WIDE_16_9)
        val audioSafetyOk = !needJblPhone || (s.tabletMicOff && s.duckEnabled)

        return listOf(
            AutoStep(
                id = "dest",
                title = "Choose where to go live",
                ok = anyDest,
                tab = 0,
                doText = "On the Live tab, pick YT, FB+IG, YT+IG, YT+FB, or All 3.",
                dontText = "Don't leave all platforms turned off.",
                voicePrompt = "First, pick where you want to go live on the Live tab, like YouTube, Facebook and Instagram, or all three.",
                doneSpeak = "Great! Your live platforms are selected."
            ),
            AutoStep(
                id = "accounts",
                title = "Connect selected accounts",
                ok = accOk,
                tab = 3,
                doText = "Open Accounts tab and connect any platform that does not say Ready.",
                dontText = "Don't turn on Test or Practice mode during a real class.",
                voicePrompt = "Now open the Accounts tab and connect YouTube, Facebook, or Instagram until they show green Ready badges.",
                doneSpeak = "Perfect! Your selected accounts are ready."
            ),
            AutoStep(
                id = "iphone",
                title = "Upstairs iPhone camera connected",
                ok = s.phoneConnected,
                tab = 1,
                doText = "Upstairs: plug iPhone in charger, open 'RTSP Camera' (1080p), tap Start. Then tap Scan QR or Auto-Find in Devices.",
                dontText = "Don't use this tablet's camera — keep the iPhone unlocked on the same Wi-Fi.",
                voicePrompt = "Next, connect the upstairs iPhone camera. Make sure R T S P Camera is running on the iPhone at 1080p, then tap Scan Q R or Auto-Find in Devices.",
                doneSpeak = "Awesome! Your upstairs iPhone camera is connected!"
            ),
            AutoStep(
                id = "voice",
                title = "Teacher's AirPods voice heard",
                ok = s.phoneVoice,
                tab = 2,
                doText = "Have the teacher wear AirPods connected to the upstairs iPhone and speak a test sentence. Watch the green bar move!",
                dontText = "Don't connect AirPods to this tablet, and keep Tablet Mic at zero percent downstairs.",
                voicePrompt = "Now let's test the teacher's voice. Connect the AirPods to the upstairs iPhone, not this tablet, and ask the teacher to speak a few words.",
                doneSpeak = "Wonderful! I can hear the teacher's AirPods voice clearly!"
            ),
            AutoStep(
                id = "songs",
                title = "Music ready (Saved or YouTube)",
                ok = songsOk,
                tab = 2,
                doText = "In Sound tab add Saved MP3/M4A files (best for online viewers) OR paste YouTube song/playlist links.",
                dontText = "Don't forget to press Play before your class starts.",
                voicePrompt = "Add your yoga songs in the Sound tab. You can use saved M P 3 files or paste YouTube links.",
                doneSpeak = "Nice! Your music library is ready."
            ),
            AutoStep(
                id = "jbl",
                title = "Upstairs JBL Android phone linked",
                ok = jblOk,
                tab = 2,
                doText = "Open the MyLive JBL app on the upstairs Android phone (auto-connects!) or scan the QR in Sound tab.",
                dontText = "Don't forget to pair the upstairs phone to JBL PartyBox via Bluetooth.",
                voicePrompt = "Now connect the upstairs J B L Android phone. Just open the My Live J B L app and it auto-connects, or scan the Q R code in the Sound tab.",
                doneSpeak = if (s.jblClientType == "app") "Brilliant! Your My Live J B L app is linked automatically!" else "Brilliant! Your J B L phone is linked via web bridge!"
            ),
            AutoStep(
                id = "audio_safety",
                title = "Clean audio balance (Mic 0% + Ducking)",
                ok = audioSafetyOk,
                tab = 2,
                doText = "Keep Tablet Mic at 0% downstairs and Auto-Duck ON (or tap Auto-Fix above!).",
                dontText = "Don't leave the tablet mic raised downstairs or noise enters the live.",
                voicePrompt = "Tap Auto-Fix to set the tablet mic to zero percent and turn on automatic music ducking.",
                doneSpeak = "Clean audio balance is locked in!"
            ),
            AutoStep(
                id = "shape",
                title = "Screen shape fits all platforms",
                ok = shapeOk,
                tab = 0,
                doText = "On the Live tab, pick 'Wide in Tall' for Instagram + YouTube together, or 'Shorts 9:16' for vertical Reels & Shorts.",
                dontText = "Don't send plain Wide 16:9 to Instagram — it cuts off the sides.",
                voicePrompt = "Instagram looks cropped in plain wide mode. On the Live tab, tap Wide in Tall to show the full wide picture inside a vertical screen, or Shorts 9 by 16 for Reels.",
                doneSpeak = "Great! Your screen shape fits every selected platform."
            ),
            AutoStep(
                id = "title",
                title = "Class title written",
                ok = s.titleSet,
                tab = 0,
                doText = "On the Live tab, tap 'Set Title' and write today's class name.",
                dontText = "Don't leave the title blank.",
                voicePrompt = "Almost done! On the Live tab, tap Set Title and type today's yoga class name.",
                doneSpeak = "Everything is checked and ticked! You are 100 percent ready. Tap the gold Go Live button whenever the teacher is ready!"
            )
        )
    }

    /** Called periodically (~1s) by MainActivity to auto-analyze & auto-tick steps! */
    fun updateBadge() {
        val s = getSnapshot()
        userMutedForLive = s.phase != "idle" && s.phase != "preparing"
        if (userMutedForLive && isSpeaking) stopSpeaking()
        val steps = analyze(s)
        val done = steps.count { it.ok }
        val total = steps.size
        val allDone = done == total
        val ratio = done.toFloat() / total.toFloat()

        val hasAlert = s.liveAlert.isNotEmpty()
        orb.ready = allDone && !hasAlert; orb.alert = hasAlert; orb.progress = ratio; orb.badgeText = "$done/$total"; orb.speaking = isSpeaking
        headerOrb.ready = allDone && !hasAlert; headerOrb.alert = hasAlert; headerOrb.progress = ratio; headerOrb.badgeText = "$done/$total"; headerOrb.speaking = isSpeaking
        dockOrb.ready = allDone && !hasAlert; dockOrb.alert = hasAlert; dockOrb.progress = ratio; dockOrb.badgeText = "$done/$total"; dockOrb.speaking = isSpeaking

        // Detect newly completed steps and celebrate automatically!
        val firstRun = lastAnalyzedStates.isEmpty()
        var newlyDone: AutoStep? = null
        steps.forEach { st ->
            val prev = lastAnalyzedStates[st.id]
            if (!firstRun && prev == false && st.ok) newlyDone = st
            lastAnalyzedStates[st.id] = st.ok
        }

        val next = steps.firstOrNull { !it.ok }
        if (panel.visibility == View.VISIBLE || inSideBySide) {
            val renderKey = steps.joinToString(",") { "${it.id}:${it.ok}" } + "|${s.jblUrl}|${s.jblClientType}|${s.liveAlert}"
            if (renderKey != lastChecklistKey) {
                lastChecklistKey = renderKey
                renderChecklist(steps)
            }
            renderDock(done, total, next)
            statusLine.text = when {
                s.liveAlert.isNotEmpty() -> "⚠ ${s.liveAlert}"
                allDone -> "All $total/$total checks passed ✓ Ready!"
                else -> "$done of $total done automatically"
            }

            val celebrated = newlyDone
            if (celebrated != null) {
                val followUp = if (next != null) " Next: ${next.voicePrompt}" else ""
                val msg = celebrated.doneSpeak + followUp
                addBotBubble("✓ ${celebrated.title} — ${celebrated.doneSpeak}")
                speak(msg)
                lastSpokenStepId = next?.id.orEmpty()
            } else if (inSideBySide && next != null && next.id != lastSpokenStepId && s.phase == "idle") {
                lastSpokenStepId = next.id
                speak(next.voicePrompt)
            }
        }
    }

    private fun renderChecklist(steps: List<AutoStep>) {
        checklistBox.removeAllViews()
        steps.forEach { st ->
            checklistBox.addView(StudioUi.row(context).apply {
                background = StudioUi.rounded(if (st.ok) Palette.LIVE_BG else Palette.CARD_ALT, 12, if (st.ok) Palette.LIVE else Palette.BORDER, 1, context)
                setPadding(dp(10), dp(7), dp(10), dp(7))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) }
                // Auto-ticked circle icon (NOT a manual checkbox!)
                addView(StudioUi.label(context, if (st.ok) "✓" else "○", 14f, if (st.ok) Palette.LIVE else Palette.WARN, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = StudioUi.rounded(if (st.ok) 0xFFDCFCE7.toInt() else 0xFFFFF4E0.toInt(), 20, if (st.ok) Palette.LIVE else Palette.WARN, 1, context)
                    layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(8) }
                })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    addView(StudioUi.label(context, st.title, 12f, if (st.ok) Palette.LIVE else Palette.CREAM, bold = true))
                    if (!st.ok) addView(StudioUi.label(context, st.doText, 10f, Palette.MUTED))
                })
                if (!st.ok) {
                    addView(StudioUi.badge(context, "Go →", Palette.INFO, Palette.INFO_BG).apply {
                        setOnClickListener {
                            inSideBySide = true
                            panel.visibility = View.GONE
                            dockCard.visibility = View.VISIBLE
                            orb.visibility = View.GONE
                            lastSpokenStepId = st.id
                            onJumpTab(st.tab)
                            updateBadge()
                            speak(st.voicePrompt)
                        }
                    })
                }
            })
        }
    }

    private fun renderDock(done: Int, total: Int, next: AutoStep?) {
        dockProgress.text = "$done/$total"
        if (next == null) {
            dockStepTitle.text = "✓ All Ready — Go Live!"
            dockStepTitle.setTextColor(Palette.LIVE)
            dockDoText.text = "Every check passed automatically. Tap the gold GO LIVE button whenever your teacher is ready!"
            dockDontText.text = "Tip: Leave JBL Android phone Chrome tab open upstairs."
        } else {
            dockStepTitle.text = "Next: ${next.title}"
            dockStepTitle.setTextColor(Palette.CREAM)
            dockDoText.text = "✓ Do: ${next.doText}"
            dockDontText.text = "✕ Avoid: ${next.dontText}"
        }
    }

    fun openFullPanel() {
        val s = getSnapshot()
        inSideBySide = false
        dockCard.visibility = View.GONE
        orb.visibility = View.GONE
        panel.visibility = View.VISIBLE
        lastChecklistKey = ""
        updateBadge()
        if (!greetedThisOpen) {
            greetedThisOpen = true
            val steps = analyze(s)
            val done = steps.count { it.ok }
            val next = steps.firstOrNull { !it.ok }
            val greeting = if (s.phase != "idle") {
                "Your live session is running smoothly right now! You can switch screens below the video anytime, or tap End Live when class finishes."
            } else if (next == null) {
                "Namaste! I checked everything for ${s.studioName}. All ${steps.size} steps are ticked automatically! You are ready to tap Go Live."
            } else {
                "Namaste! I am Live. I already checked your studio — $done of ${steps.size} steps are done. Next: ${next.voicePrompt}"
            }
            speak(greeting)
        }
    }

    private fun enterSideBySide() {
        panel.visibility = View.GONE
        orb.visibility = View.GONE
        inSideBySide = true
        dockCard.visibility = View.VISIBLE
        val next = analyze(getSnapshot()).firstOrNull { !it.ok }
        if (next != null) {
            onJumpTab(next.tab)
            lastSpokenStepId = next.id
            speak("Let's do this together side by side. ${next.voicePrompt}")
        } else {
            speak("Everything is already ticked and ready! Just tap the gold Go Live button whenever you're ready.")
        }
        updateBadge()
    }

    private fun repeatCurrentStepVoice() {
        val next = analyze(getSnapshot()).firstOrNull { !it.ok }
        speak(next?.voicePrompt ?: "All checks are complete. You can tap Go Live now.")
    }

    fun closeAllPanels() {
        panel.visibility = View.GONE
        dockCard.visibility = View.GONE
        orb.visibility = View.VISIBLE
        inSideBySide = false
        greetedThisOpen = false
        stopSpeaking()
    }

    fun isOpen(): Boolean = panel.visibility == View.VISIBLE || dockCard.visibility == View.VISIBLE

    fun announce(message: String) {
        if (voiceEnabled && !userMutedForLive) speak(message)
    }

    // ─── Voice Input & Chat Brain ───

    fun handleVoiceInput(spoken: String) {
        if (spoken.isBlank()) return
        if (panel.visibility != View.VISIBLE) openFullPanel()
        addUserBubble("🎙 $spoken")
        answer(spoken)
    }

    private fun sendText() {
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        input.setText("")
        addUserBubble(q)
        answer(q)
    }

    private fun answer(raw: String) {
        val q = raw.lowercase()
        val s = getSnapshot()
        val reply = when {
            hasAny(q, "fix", "auto fix", "autofix", "repair", "theek") -> {
                val msg = onAutoFixAll()
                lastChecklistKey = ""
                updateBadge()
                "⚡ $msg"
            }
            hasAny(q, "diagnose", "check", "report", "status", "health", "sab") -> {
                val steps = analyze(s)
                val okCount = steps.count { it.ok }
                val missing = steps.filter { !it.ok }.joinToString("\n") { "• ${it.title}: ${it.doText}" }
                if (s.liveAlert.isNotEmpty()) {
                    "Live alert right now: ${s.liveAlert}. Fix this first!"
                } else if (missing.isEmpty()) {
                    "Full check passed ($okCount/${steps.size})! iPhone ✓, AirPods voice ✓, JBL ${if (s.jblClientType == "app") "App" else "Web"} ✓, shape ${s.shapeMode.shortLabel} ✓, accounts ✓. You are 100% ready to Go Live!"
                } else {
                    "Studio check: $okCount/${steps.size} ready.\nStill pending:\n$missing"
                }
            }
            hasAny(q, "preset", "meditation", "zumba", "group", "thumbnail", "preview", "look", "screen show") ->
                "Use Class Presets at the top of the Live tab! Tap Meditation, Zumba, Yoga Flow, or save your own preset — it automatically loads the saved Title, Description, Thumbnail, Platforms, Screen Shape, AND Songs in 1 tap. You can also tap ▶ next to any song to preview it privately on this tablet, and tap Preview YT / FB / IG to see exactly how viewers see your live!"
            hasAny(q, "youtube", "yt song", "playlist", "gaana", "copyright", "library") -> {
                main.post { addQuickAction("Open YouTube Songs") { onOpenYtSongs() } }
                "In Sound tab you have TWO flexible options:\n1) Saved Songs (MP3/M4A — including free YouTube Audio Library downloads): best for live streaming because JBL and online viewers hear clean synced music with auto-ducking and zero copyright mute.\n2) YouTube Songs: tap 'Find on YouTube' right inside Sound tab to search and select any YouTube video/playlist, or paste a link — it plays on the upstairs JBL phone using the official YouTube player!"
            }
            hasAny(q, "qr", "app", "download", "jbl", "speaker", "music", "android", "bluetooth", "partybox") -> {
                main.post { addQuickAction("Show JBL QR / App") { onShowJblQr() } }
                "Best setup for upstairs JBL PartyBox: install the downloadable 'MyLive JBL' companion app on that Android phone (tap Get JBL App QR in Sound tab). It auto-connects on Wi-Fi forever and keeps playing even when the phone screen locks! Or scan the QR right inside Sound tab with Chrome."
            }
            hasAny(q, "not to do", "mistake", "avoid", "wrong", "dont", "don't", "galti") ->
                "Here is what NOT to do:\n1. Do NOT connect AirPods to this tablet — connect them to the upstairs iPhone.\n2. Do NOT raise Tablet Mic downstairs — keep it at 0%.\n3. Do NOT send plain Wide 16:9 to Instagram — use Wide in Tall or Shorts 9:16.\n4. Do NOT play copyrighted YouTube hits into live streams if you want to avoid muting — use Saved Songs / YouTube Audio Library for direct stream audio!"
            hasAny(q, "face", "pin", "lock", "password", "mom", "security", "30", "60") ->
                "My Live uses two-factor security: first your Studio PIN, then live Face Lock (you + your mother, up to 3 encrypted faces) with blink + head-turn/smile liveness check. The 30 → 40 → 50 → 60 min lockout timer applies ONLY to wrong PIN passwords — Face Lock has NO lockout timer so lighting or glasses never lock you out! Manage faces inside More → Face Lock."
            hasAny(q, "airpod", "voice", "mic", "awaz", "teacher", "admin", "quiet", "hear", "sound") ->
                "Keep Tablet Mic at 0% because you are downstairs. Connect the AirPods to the upstairs iPhone before starting R T S P Camera. In the Sound tab, adjust Teacher's Voice loudness around 160 to 200 percent. ${if (s.phoneVoice) "Great news — voice is arriving right now." else "Ask the teacher to speak once connected to test."}"
            hasAny(q, "instagram", "ig", "wide", "horizontal", "vertical", "tall", "short", "shorts", "reel", "reels", "crop") -> {
                main.post { addQuickAction("Use Wide in Tall") { onFixShape(ShapeMode.WIDE_IN_TALL) }; addQuickAction("Use Shorts 9:16") { onFixShape(ShapeMode.TALL_9_16) } }
                "Use Wide in Tall to show the full wide 16 by 9 yoga class inside a vertical 9 by 16 screen — perfect for Instagram together with YouTube and Facebook! Or choose Shorts 9 by 16 for full vertical YouTube Shorts, Facebook Reels, and Instagram Reels."
            }
            hasAny(q, "iphone", "camera", "cam", "connect", "upstairs", "wifi") -> {
                main.post { addQuickAction("Auto-Find iPhone") { onAutoFindPhone() } }
                "Upstairs, plug the iPhone into a charger, connect the AirPods to it, open R T S P Camera at 1080p, keep it unlocked on the same Wi-Fi, and tap Start. Then tap Scan Q R or Auto-Find in Devices. ${if (s.phoneConnected) "Your iPhone is connected right now." else "It is not connected yet."}"
            }
            hasAny(q, "black", "blank", "freeze", "minimize", "background") -> {
                main.post { addQuickAction("Refresh Camera") { onRefreshCamera() } }
                "Minimizing My Live is safe — your live stays running and the camera returns when you reopen it. If it ever looks black, tap the refresh button below the video."
            }
            hasAny(q, "guide", "step", "walk", "kaise", "shuru", "start", "help") -> {
                main.postDelayed({ enterSideBySide() }, 350L)
                "Starting your side-by-side voice walkthrough right now!"
            }
            hasAny(q, "end", "stop", "exit", "band", "outro", "ending") ->
                "When class finishes, tap the red End Live button and pick Play Ending and Stop. Your Namaste screen plays automatically, and YouTube, Facebook, and Instagram all stop cleanly."
            else -> {
                val next = analyze(s).firstOrNull { !it.ok }
                if (next == null) "Everything in your studio is ticked and ready! Tap Go Live whenever the teacher is ready, or say Diagnose for a full summary."
                else "Right now your next step is: ${next.voicePrompt} You can also ask me to Auto-Fix, show the J B L Q R code, explain YouTube Songs, or Diagnose everything."
            }
        }
        addBotBubble(reply)
        speak(reply)
    }

    private fun hasAny(t: String, vararg words: String) = words.any { t.contains(it) }

    // ─── Natural Humanistic TextToSpeech Engine ───

    private fun initTts() {
        runCatching {
            tts = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    tts?.setAudioAttributes(attrs)
                    selectBestVoice(prefs.str("liveAiVoiceName"))
                    tts?.setSpeechRate(prefs.flt("liveAiSpeed", 0.94f).coerceIn(0.75f, 1.25f))
                    tts?.setPitch(1.02f)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {
                            isSpeaking = true
                            main.post { orb.speaking = true; headerOrb.speaking = true; dockOrb.speaking = true }
                        }
                        override fun onDone(id: String?) {
                            isSpeaking = false
                            main.post { orb.speaking = false; headerOrb.speaking = false; dockOrb.speaking = false }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) {
                            isSpeaking = false
                            main.post { orb.speaking = false; headerOrb.speaking = false; dockOrb.speaking = false }
                        }
                    })
                }
            }
        }
    }

    private fun selectBestVoice(savedName: String) {
        val engine = tts ?: return
        val voices = runCatching { engine.voices?.filter { it.locale.language.equals("en", true) }.orEmpty() }.getOrDefault(emptyList())
        val saved = if (savedName.isNotEmpty()) voices.firstOrNull { it.name == savedName } else null
        val best = saved ?: voices
            .sortedByDescending { v -> scoreVoice(v) }
            .firstOrNull()
        if (best != null) runCatching { engine.voice = best }
    }

    private fun scoreVoice(v: Voice): Int {
        var score = 0
        val n = v.name.lowercase()
        val loc = v.locale.toString().lowercase()
        if (loc.contains("in")) score += 40 // Warm familiar Indian English if installed!
        if (loc.contains("us") || loc.contains("gb")) score += 25
        if (n.contains("local") || !v.isNetworkConnectionRequired) score += 20 // Fast zero-glitch offline
        if (n.contains("x-") || n.contains("neural") || n.contains("natural") || n.contains("wavenet")) score += 35
        if (v.quality >= Voice.QUALITY_HIGH) score += 30
        else if (v.quality >= Voice.QUALITY_NORMAL) score += 10
        return score
    }

    private fun pickVoiceDialog() {
        val engine = tts
        val voices = runCatching { engine?.voices?.filter { it.locale.language.equals("en", true) }?.sortedByDescending { scoreVoice(it) }?.take(12).orEmpty() }.getOrDefault(emptyList())
        if (voices.isEmpty()) {
            AlertDialog.Builder(context).setTitle("Live Voice")
                .setMessage("No extra English voices found yet. Open Tablet Settings → System → Languages → Text-to-speech → Google Speech Services to download high-quality natural voices.")
                .setPositiveButton("OK", null).show()
            return
        }
        val labels = voices.map { v -> "${v.locale.displayCountry.ifEmpty { v.locale.displayLanguage }} • ${v.name.substringAfterLast('-').uppercase()} (${if (v.quality >= Voice.QUALITY_HIGH) "Natural HD" else "Standard"})" }.toTypedArray()
        AlertDialog.Builder(context).setTitle("Choose Live's Voice").setItems(labels) { _, i ->
            val v = voices[i]
            prefs.putStr("liveAiVoiceName", v.name)
            runCatching { engine?.voice = v }
            speak("Hi! I am Live, your personal studio assistant. I will guide you step by step.")
        }.setNeutralButton("Voice Speed") { _, _ ->
            val speeds = arrayOf("Slow & Calm (0.85x)", "Natural (0.94x)", "Brisk (1.05x)")
            val vals = floatArrayOf(0.85f, 0.94f, 1.05f)
            AlertDialog.Builder(context).setTitle("Speaking Speed").setItems(speeds) { _, si ->
                prefs.putFlt("liveAiSpeed", vals[si])
                runCatching { engine?.setSpeechRate(vals[si]) }
                speak("Okay! I will speak at this pace from now on.")
            }.show()
        }.setNegativeButton("Close", null).show()
    }

    private fun toggleVoice() {
        voiceEnabled = !voiceEnabled
        prefs.putBool("liveAiVoice", voiceEnabled)
        voiceBtn.text = if (voiceEnabled) "🔊 Voice On" else "🔇 Muted"
        dockMuteBtn.text = if (voiceEnabled) "🔊" else "🔇"
        if (!voiceEnabled) stopSpeaking() else speak("Voice turned on.")
    }

    private fun speak(text: String) {
        if (!ttsReady || !voiceEnabled || userMutedForLive) return
        val clean = text.replace("✓", "").replace("✕", "").replace("•", ",").replace("http://", "").replace(":8090", " port 8090")
        runCatching { tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "live_${System.currentTimeMillis()}") }
    }

    private fun stopSpeaking() {
        isSpeaking = false
        main.post { orb.speaking = false; headerOrb.speaking = false; dockOrb.speaking = false }
        runCatching { tts?.stop() }
    }

    fun release() {
        stopSpeaking()
        runCatching { tts?.shutdown() }
        tts = null
    }

    // ─── UI Helpers ───

    private fun addUserBubble(text: String) {
        chatLog.addView(StudioUi.label(context, text, 12f, 0xFFFFFFFF.toInt()).apply {
            background = StudioUi.rounded(Palette.GOLD_DARK, 14, 0, 0, context)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; topMargin = dp(4); leftMargin = dp(32) }
        })
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun addBotBubble(text: String) {
        chatLog.addView(StudioUi.label(context, text, 12f, Palette.CREAM).apply {
            background = StudioUi.rounded(Palette.CARD_ALT, 14, Palette.BORDER, 1, context)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5); rightMargin = dp(18) }
        })
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun addQuickAction(label: String, action: () -> Unit) {
        chatLog.addView(StudioUi.button(context, label, primary = true, heightDp = 32) { action() }.apply {
            textSize = 11f; layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) }
        })
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDraggableTap(v: View, onTap: () -> Unit) {
        var downX = 0f; var downY = 0f; var startTx = 0f; var startTy = 0f; var moved = false
        v.setOnTouchListener { view, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; startTx = view.translationX; startTy = view.translationY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX; val dy = ev.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) { view.translationX = startTx + dx; view.translationY = startTy + dy }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!moved) onTap(); true }
                else -> false
            }
        }
    }
}
