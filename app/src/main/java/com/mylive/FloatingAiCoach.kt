package com.mylive

import android.annotation.SuppressLint
import android.content.Context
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

/** Real-time snapshot passed to [FloatingAiCoach] so its advice always matches your live studio! */
data class CoachSnapshot(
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
    val jblUrl: String,
    val songCount: Int,
    val musicPlaying: Boolean,
    val shapeMode: ShapeMode,
    val audioMode: AudioMode,
    val titleSet: Boolean
)

/**
 * Draggable Floating AI Studio Coach — works 100% offline, instant, warm, and human-friendly.
 * Reads your real-time studio status and walks you step-by-step through connecting accounts,
 * upstairs iPhone + AirPods, JBL Android phone, screen shape (Wide / Wide in Tall / Shorts),
 * sound balance, going live, and ending cleanly — understands both English and Hinglish!
 */
class FloatingAiCoach(
    private val context: Context,
    private val getSnapshot: () -> CoachSnapshot,
    private val onJumpTab: (Int) -> Unit,
    private val onFixShape: (ShapeMode) -> Unit,
    private val onRefreshCamera: () -> Unit
) {
    private fun dp(v: Int) = StudioUi.dp(context, v)

    val bubble: LinearLayout
    private val dot: View
    val panel: FrameLayout
    private val checklistBox: LinearLayout
    private val nextStepText: TextView
    private val chatLog: LinearLayout
    private val input: EditText
    private val chatScroll: ScrollView
    private var walkStep = 0

    @SuppressLint("ClickableViewAccessibility")
    constructor(
        context: Context,
        getSnapshot: () -> CoachSnapshot,
        onJumpTab: (Int) -> Unit,
        onFixShape: (ShapeMode) -> Unit,
        onRefreshCamera: () -> Unit,
        @Suppress("UNUSED_PARAMETER") initTag: Boolean
    ) : this(context, getSnapshot, onJumpTab, onFixShape, onRefreshCamera)

    init {
        dot = View(context).apply {
            background = StudioUi.rounded(Palette.WARN, 10, 0xFFFFFFFF.toInt(), 2, context)
            layoutParams = LinearLayout.LayoutParams(dp(11), dp(11)).apply { rightMargin = dp(6) }
        }
        bubble = StudioUi.row(context).apply {
            background = StudioUi.gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 30, context, 0xFFFFFFFF.toInt(), 2)
            elevation = dp(8).toFloat()
            setPadding(dp(14), dp(10), dp(16), dp(10))
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(18), dp(82))
            }
            addView(dot)
            addView(StudioUi.label(context, "✦ AI Guide", 13f, 0xFFFFFFFF.toInt(), bold = true))
        }

        // Draggable bubble + tap-to-open logic
        var downX = 0f
        var downY = 0f
        var startTx = 0f
        var startTy = 0f
        var moved = false
        bubble.setOnTouchListener { v, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    startTx = v.translationX; startTy = v.translationY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        v.translationX = startTx + dx
                        v.translationY = startTy + dy
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel()
                    true
                }
                else -> false
            }
        }

        checklistBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        nextStepText = StudioUi.label(context, "", 13f, Palette.CREAM)
        chatLog = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        chatScroll = ScrollView(context).apply {
            addView(chatLog)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        input = EditText(context).apply {
            hint = "Ask me anything (English or Hinglish)…"
            textSize = 13f
            setTextColor(Palette.CREAM)
            setHintTextColor(Palette.MUTED)
            background = StudioUi.rounded(Palette.CARD_ALT, 12, Palette.BORDER, 1, context)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = StudioUi.rounded(Palette.SURFACE, 20, Palette.GOLD, 2, context)
            elevation = dp(12).toFloat()
            val pad = dp(14)
            setPadding(pad, pad, pad, pad)
            val w = (context.resources.displayMetrics.widthPixels * 0.44f).toInt().coerceIn(dp(300), dp(420))
            val h = (context.resources.displayMetrics.heightPixels * 0.80f).toInt().coerceIn(dp(380), dp(600))
            layoutParams = FrameLayout.LayoutParams(w, h, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(dp(16), dp(16), dp(16), dp(16))
            }

            // Header
            addView(StudioUi.row(context).apply {
                addView(StudioUi.label(context, "✦ Your AI Studio Guide", 15f, Palette.GOLD_DARK, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(StudioUi.badge(context, "Close ✕", Palette.CREAM, Palette.CARD_ALT).apply {
                    setOnClickListener { panel.visibility = View.GONE }
                })
            })

            // Live Next-Step Banner
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = StudioUi.rounded(Palette.GOLD_TINT, 12, Palette.GOLD, 1, context)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(6) }
                addView(StudioUi.label(context, "DO THIS RIGHT NOW:", 10f, Palette.GOLD_DARK, bold = true))
                addView(nextStepText)
            })

            // Live checklist
            addView(checklistBox)

            // Quick 1-tap help chips
            addView(StudioUi.row(context).apply {
                setPadding(0, dp(4), 0, dp(6))
                listOf(
                    "Walkthrough" to { startWalkthrough() },
                    "JBL Setup" to { answerQuestion("how to connect jbl android phone music") },
                    "IG Wide" to { answerQuestion("instagram horizontal wide vertical shorts") },
                    "No Sound" to { answerQuestion("no sound voice music") }
                ).forEach { (label, fn) ->
                    addView(StudioUi.button(context, label, heightDp = 30) { fn() }.apply {
                        textSize = 10f
                        setPadding(dp(4), dp(2), dp(4), dp(2))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(3) }
                    })
                }
            })

            // Chat area
            addView(chatScroll)

            // Input bar
            addView(StudioUi.row(context).apply {
                setPadding(0, dp(6), 0, 0)
                addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                addView(StudioUi.button(context, "Ask", primary = true, heightDp = 40) { sendInput() }.apply {
                    layoutParams = LinearLayout.LayoutParams(dp(64), -2)
                })
            })
        }

        input.setOnEditorActionListener { _, _, _ -> sendInput(); true }

        panel = FrameLayout(context).apply {
            visibility = View.GONE
            setBackgroundColor(0x55000000)
            setOnClickListener { visibility = View.GONE }
            card.isClickable = true
            addView(card)
        }

        addBotMessage("Namaste! I'm your My Live Guide. I can see your exact setup live — tap **Walkthrough** above or ask me anything in English or Hinglish, like \"How do I connect JBL?\" or \"Instagram is too vertical!\".")
    }

    fun attachTo(root: FrameLayout) {
        root.addView(bubble)
        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
    }

    fun updateBadge() {
        val s = getSnapshot()
        val ready = isReady(s)
        dot.background = StudioUi.rounded(if (ready) Palette.LIVE else Palette.WARN, 10, 0xFFFFFFFF.toInt(), 2, context)
        if (panel.visibility == View.VISIBLE) refreshChecklist(s)
    }

    fun open() {
        refreshChecklist(getSnapshot())
        panel.visibility = View.VISIBLE
    }

    private fun togglePanel() {
        if (panel.visibility == View.VISIBLE) panel.visibility = View.GONE else open()
    }

    private fun isReady(s: CoachSnapshot): Boolean {
        val anyDest = s.ytOn || s.fbOn || s.igOn
        val accOk = (!s.ytOn || s.ytReady) && (!s.fbOn || s.fbReady) && (!s.igOn || s.igReady)
        return anyDest && accOk && s.phoneConnected && s.titleSet
    }

    private fun refreshChecklist(s: CoachSnapshot) {
        checklistBox.removeAllViews()
        val items = listOf(
            Triple((!s.ytOn || s.ytReady) && (!s.fbOn || s.fbReady) && (!s.igOn || s.igReady) && (s.ytOn || s.fbOn || s.igOn),
                "1. Accounts connected", 3),
            Triple(s.phoneConnected, "2. Upstairs iPhone camera connected", 1),
            Triple(s.phoneVoice, "3. Teacher's AirPods voice heard", 2),
            Triple(s.audioMode != AudioMode.JBL_PHONE || s.jblLinked || s.songCount > 0, "4. JBL Android phone music ready", 2),
            Triple(!(s.igOn && s.shapeMode == ShapeMode.WIDE_16_9), "5. Screen shape fits Instagram", 0),
            Triple(s.titleSet, "6. Live title written", 0)
        )
        items.forEach { (ok, text, tab) ->
            checklistBox.addView(StudioUi.row(context).apply {
                setPadding(dp(2), dp(2), dp(2), dp(2))
                addView(StudioUi.label(context, if (ok) "✓" else "○", 12f, if (ok) Palette.LIVE else Palette.WARN, bold = true), LinearLayout.LayoutParams(dp(18), -2))
                addView(StudioUi.label(context, text, 11f, if (ok) Palette.LIVE else Palette.CREAM), LinearLayout.LayoutParams(0, -2, 1f))
                if (!ok) {
                    addView(StudioUi.label(context, "Fix →", 11f, Palette.INFO, bold = true).apply {
                        setOnClickListener {
                            panel.visibility = View.GONE
                            onJumpTab(tab)
                        }
                    })
                }
            })
        }

        nextStepText.text = when {
            s.phase != "idle" -> "You are currently live! Use the buttons below the video to switch Camera / Welcome / Pause / Ending. Tap END LIVE when class finishes."
            !(s.ytOn || s.fbOn || s.igOn) -> "Step 1: Go to Live tab and choose where to go live (YT, FB+IG, YT+IG, or All 3)."
            (s.ytOn && !s.ytReady) -> "Go to Accounts tab and tap 'Connect YouTube (Auto Sign-In)'."
            (s.fbOn && !s.fbReady) || (s.igOn && !s.igReady) -> "Go to Accounts tab and paste your Meta token in 'Connect Meta Token'."
            !s.phoneSet -> "Go to Devices tab and connect the upstairs iPhone camera (tap Scan QR or Auto-Find)."
            !s.phoneConnected -> "Make sure 'RTSP Camera' is open and started on the upstairs iPhone (same Wi-Fi!), then tap Auto-Find in Devices."
            s.igOn && s.shapeMode == ShapeMode.WIDE_16_9 -> "Tip: On the Live tab, switch Screen Shape to 'Wide inside Tall' so Instagram shows your full wide 16:9 class without cutting off sides!"
            s.audioMode == AudioMode.JBL_PHONE && s.songCount == 0 -> "Go to Sound tab and tap '+ Add Songs' (or upload songs from the JBL Android phone at ${s.jblUrl})."
            s.audioMode == AudioMode.JBL_PHONE && !s.jblLinked -> "Open Chrome on the upstairs Android phone (paired to JBL) and open: ${s.jblUrl} → tap 'Enable JBL Speaker'!"
            !s.titleSet -> "Go to Live tab and tap 'Set Title' for today's class."
            else -> "Everything looks great! Tap the gold GO LIVE button whenever the teacher is ready."
        }
    }

    private fun startWalkthrough() {
        val s = getSnapshot()
        walkStep = (walkStep % 5) + 1
        when (walkStep) {
            1 -> {
                onJumpTab(3)
                addBotMessage("Step 1 of 5 (Accounts): Connect YouTube, Facebook, and Instagram once here. Green 'Ready ✓' badges mean automatic start and stop work!")
            }
            2 -> {
                onJumpTab(1)
                addBotMessage("Step 2 of 5 (Devices — Upstairs iPhone): Plug the iPhone into a charger upstairs, connect AirPods to the iPhone, start 'RTSP Camera' at 1080p, then tap Scan QR or Auto-Find here.")
            }
            3 -> {
                onJumpTab(2)
                addBotMessage("Step 3 of 5 (Sound — JBL Android Phone): Because you're downstairs with the tablet, keep Tablet Mic OFF! Open Chrome on the Android phone connected to JBL and go to ${s.jblUrl}, then tap Enable JBL Speaker. You control music loudness right from here!")
            }
            4 -> {
                onJumpTab(0)
                addBotMessage("Step 4 of 5 (Live Tab — Platforms & Shape): Pick YT, FB+IG, YT+IG, YT+FB, or All 3. For Instagram + YouTube together with a wide view, choose 'Wide inside Tall' (full 16:9 inside vertical 9:16!). For Shorts/Reels, choose 'Tall 9:16'.")
            }
            else -> {
                onJumpTab(0)
                addBotMessage("Step 5 of 5 (Go Live & Ending): Set your Title, tap GO LIVE! Welcome screen plays first, then your teacher's camera goes live. When class finishes, tap END LIVE — the Namaste ending screen plays and all platforms stop cleanly! Tap Walkthrough again anytime.")
            }
        }
    }

    private fun sendInput() {
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        input.setText("")
        addUserMessage(q)
        answerQuestion(q)
    }

    private fun answerQuestion(raw: String) {
        val q = raw.lowercase()
        val s = getSnapshot()
        when {
            hasAny(q, "jbl", "speaker", "song", "music", "gaana", "android", "bluetooth", "partybox") -> {
                addBotMessage(
                    "Here is the exact easy setup for your upstairs JBL speaker:\n" +
                        "1. Keep the JBL PartyBox paired to the upstairs Android phone.\n" +
                        "2. On that Android phone, open Chrome and go to:\n   ${s.jblUrl}\n" +
                        "3. Tap 'Enable JBL Speaker Output' (you can upload MP3/M4A songs right there too!).\n" +
                        "4. On this tablet, tap Sound → press Play! The JBL plays loud upstairs, while online viewers hear crystal-clear music automatically lowered when the teacher speaks.\n" +
                        "Current status: ${if (s.jblLinked) "Connected ✓" else "Waiting for Android phone to open that link."}"
                )
            }
            hasAny(q, "airpod", "voice", "mic", "awaz", "teacher", "admin", "quiet", "hear", "sound") -> {
                addBotMessage(
                    "Because your tablet is downstairs, keep Tablet Mic OFF (0%). The teacher's voice comes ONLY from the AirPods connected to the upstairs iPhone:\n" +
                        "• Connect AirPods to the iPhone BEFORE starting 'RTSP Camera'.\n" +
                        "• Go to Sound tab and move 'Teacher's Voice' up (try 160%–220% if soft).\n" +
                        "• Current AirPods status: ${if (s.phoneVoice) "Voice arriving clearly ✓" else if (s.phoneConnected) "iPhone connected — ask teacher to speak into AirPods to test!" else "iPhone not connected yet — open Devices tab."}"
                )
            }
            hasAny(q, "instagram", "ig", "wide", "horizontal", "vertical", "tall", "short", "shorts", "reel", "reels", "crop", "cut") -> {
                addBotMessage(
                    "Pick the exact Screen Shape on the Live tab:\n" +
                        "• Wide 16:9 — Normal horizontal live (best for YouTube & Facebook only).\n" +
                        "• Wide inside Tall — Keeps the FULL wide 16:9 yoga picture uncropped inside a vertical 9:16 screen! Perfect when Instagram is live together with YouTube/Facebook.\n" +
                        "• Tall (Shorts / Reels) — Full vertical screen for YouTube Shorts Live, Facebook Reels, and Instagram Reels!\n" +
                        "Tap one below to switch (when idle):"
                )
                addQuickAction("Switch to Wide inside Tall") { onFixShape(ShapeMode.WIDE_IN_TALL) }
                addQuickAction("Switch to Tall (Shorts / Reels)") { onFixShape(ShapeMode.TALL_9_16) }
            }
            hasAny(q, "iphone", "camera", "cam", "qr", "connect", "ip", "wifi", "upstairs") -> {
                addBotMessage(
                    "To connect the upstairs iPhone camera:\n" +
                        "1. Plug iPhone into a charger on the tripod & keep screen unlocked.\n" +
                        "2. Connect AirPods to the iPhone.\n" +
                        "3. Open free 'RTSP Camera' (by suhong kim) → pick 1080p → tap Start.\n" +
                        "4. Make sure iPhone and this tablet use the same Wi-Fi.\n" +
                        "5. Tap Devices → Scan QR or Auto-Find!\n" +
                        "Current status: ${if (s.phoneConnected) "Connected ✓" else "Not connected yet."}"
                )
                addQuickAction("Open Devices Tab") { panel.visibility = View.GONE; onJumpTab(1) }
            }
            hasAny(q, "black", "blank", "freeze", "stuck", "minimize", "background") -> {
                addBotMessage("If you minimize My Live, your stream stays running safely and the preview comes right back when you return. If it ever looks blank, tap the ↻ button below the preview (or tap the button below right now!).")
                addQuickAction("Refresh Camera Now") { onRefreshCamera() }
            }
            hasAny(q, "start", "go live", "shuru", "kaise", "how", "first", "begin", "step") -> {
                startWalkthrough()
            }
            hasAny(q, "end", "stop", "exit", "band", "outro", "ending", "close") -> {
                addBotMessage("To finish a live cleanly: tap the red END LIVE button → choose 'Play Ending & Stop'. Your Namaste ending screen plays for viewers, then YouTube, Facebook, and Instagram stop automatically and show a summary screen with 'Back to Studio' and 'Exit App'.")
            }
            hasAny(q, "youtube", "yt", "facebook", "fb", "account", "login", "token", "only", "two") -> {
                addBotMessage("You can pick ANY combo on the Live tab: YT only, FB+IG, YT+IG, YT+FB, or All 3! Check your green 'Ready ✓' badges in the Accounts tab.")
                addQuickAction("Open Accounts Tab") { panel.visibility = View.GONE; onJumpTab(3) }
            }
            else -> {
                addBotMessage(
                    "I'm here to help! Right now: " +
                        (if (s.phoneConnected) "iPhone is connected ✓. " else "iPhone needs connecting. ") +
                        (if (s.jblLinked) "JBL phone is linked ✓. " else "JBL phone link is ${s.jblUrl}. ") +
                        "Try asking about: **JBL music**, **AirPods voice**, **Instagram wide / Shorts**, **iPhone camera**, **black screen**, or tap **Walkthrough** above!"
                )
            }
        }
    }

    private fun hasAny(text: String, vararg words: String) = words.any { text.contains(it) }

    private fun addUserMessage(text: String) {
        chatLog.addView(StudioUi.label(context, text, 12f, 0xFFFFFFFF.toInt()).apply {
            background = StudioUi.rounded(Palette.GOLD_DARK, 12, 0, 0, context)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.END
                topMargin = dp(4)
                leftMargin = dp(28)
            }
        })
        scrollBottom()
    }

    private fun addBotMessage(text: String) {
        chatLog.addView(StudioUi.label(context, text.replace("**", ""), 12f, Palette.CREAM).apply {
            background = StudioUi.rounded(Palette.CARD_ALT, 12, Palette.BORDER, 1, context)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(5)
                rightMargin = dp(18)
            }
        })
        scrollBottom()
    }

    private fun addQuickAction(label: String, action: () -> Unit) {
        chatLog.addView(StudioUi.button(context, label, primary = true, heightDp = 32) { action() }.apply {
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3); bottomMargin = dp(2) }
        })
        scrollBottom()
    }

    private fun scrollBottom() {
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }
}
