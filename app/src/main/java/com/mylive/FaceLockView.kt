package com.mylive

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** Bright oval guide & animated progress arc drawn over the front-camera face lock preview. */
private class FaceOvalOverlayView(context: Context) : View(context) {
    var ringColor = Palette.GOLD
    var progress = 0f

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xAA1E1B16.toInt() }
    private val ringBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0x55FFFFFF
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val clipPath = Path()
    private val ovalRect = RectF()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val oh = h * 0.78f
        val ow = (oh * 0.76f).coerceAtMost(w * 0.68f)
        ovalRect.set((w - ow) / 2f, (h - oh) / 2f, (w + ow) / 2f, (h + oh) / 2f)

        // Subtle outer scrim using even-odd path
        clipPath.reset()
        clipPath.addRect(0f, 0f, w, h, Path.Direction.CW)
        clipPath.addOval(ovalRect, Path.Direction.CCW)
        clipPath.fillType = Path.FillType.EVEN_ODD
        c.drawPath(clipPath, scrimPaint)

        val sw = (min(w, h) * 0.022f).coerceAtLeast(6f)
        ringBgPaint.strokeWidth = sw
        c.drawOval(ovalRect, ringBgPaint)

        ringPaint.color = ringColor
        ringPaint.strokeWidth = sw
        c.drawArc(ovalRect, -90f, 360f * progress.coerceIn(0f, 1f), false, ringPaint)
    }
}

enum class FaceLockMode { VERIFY, SETUP_MANAGE, ENROLL_ONE }

private enum class LiveChallenge(val prompt: String) {
    TURN_LEFT("Slowly turn your head LEFT ←"),
    TURN_RIGHT("Slowly turn your head RIGHT →"),
    SMILE("Now SMILE naturally 😊")
}

private enum class VerifyStage {
    FRAME_1, BLINK_WAIT_CLOSE, BLINK_WAIT_OPEN, CHALLENGE, FRAME_2, FRAME_3, DONE
}

/**
 * Full-screen two-factor Face Lock controller (Camera2 front cam + ML Kit liveness + MobileFaceNet 192-d):
 * - Supports up to 3 encrypted faces (e.g. Me + Mom + optional 3rd person).
 * - Multi-angle 5-shot enrollment per person.
 * - Active anti-spoof verification: single face + good light/sharpness + natural blink +
 *   randomized head-turn/smile + frame-motion check + 3-frame same-identity consensus!
 * - Zero raw photos stored; strictly closes front camera before releasing control.
 */
class FaceLockController(
    private val context: Context,
    private val prefs: Prefs,
    private val displayRotationDeg: () -> Int,
    private val onVerified: (matchedName: String) -> Unit,
    private val onVerifyFailed: (reason: String) -> Unit,
    private val onSetupDone: () -> Unit,
    private val onCancelManage: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = StudioUi.dp(context, v)

    val root: FrameLayout
    private val badgeText: TextView
    private val titleText: TextView
    private val guideText: TextView
    private val subText: TextView
    private val camWrap: FrameLayout
    private val textureView: TextureView
    private val ovalOverlay: FaceOvalOverlayView
    private val managePanel: LinearLayout
    private val profileListBox: LinearLayout
    private val doneBtn: Button
    private val cancelBtn: Button
    private val strictnessBtn: Button

    // State
    private var mode = FaceLockMode.VERIFY
    private var isFirstTimeSetup = false
    private var closed = false
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var sensorOrientation = 270
    private var previewSize = Size(640, 480)
    private var facingAvailable = true
    private val processing = AtomicBoolean(false)
    private val camLock = Any()
    private var lastFrameMs = 0L

    // ML engines
    private var detector: FaceDetector? = null
    private var faceNet: MobileFaceNetEngine? = null
    private var cachedProfiles: List<FaceProfile> = emptyList()

    // Verification state
    private var verifyStage = VerifyStage.FRAME_1
    private var challenge = LiveChallenge.SMILE
    private var baseYaw = 0f
    private var baseSmile = 0f
    private var frame1Thumb: FloatArray? = null
    private val verifyMatches = mutableListOf<FaceMatchResult>()
    private var verifyDeadlineMs = 0L
    private var badIdentityStrikes = 0
    private var lastVerifyFrameMs = 0L
    private var verifyTimer: Runnable? = null

    // Enrollment state
    private var enrollName = "Me"
    private val enrollSamples = mutableListOf<FloatArray>()
    private var lastEnrollCaptureMs = 0L

    init {
        badgeText = StudioUi.badge(context, "FACE LOCK", Palette.GOLD_DARK, Palette.GOLD_TINT)
        titleText = StudioUi.label(context, "Verify Your Face", 20f, Palette.CREAM, bold = true).apply { gravity = Gravity.CENTER }
        guideText = StudioUi.label(context, "Starting front camera…", 15f, Palette.GOLD_DARK, bold = true).apply { gravity = Gravity.CENTER }
        subText = StudioUi.label(context, "Keep only your face inside the oval.", 12f, Palette.MUTED).apply { gravity = Gravity.CENTER }

        textureView = TextureView(context)
        ovalOverlay = FaceOvalOverlayView(context)
        camWrap = FrameLayout(context).apply {
            background = StudioUi.rounded(0xFF141118.toInt(), 22, Palette.GOLD, 2, context)
            clipToOutline = true
            addView(textureView, FrameLayout.LayoutParams(-1, -1))
            addView(ovalOverlay, FrameLayout.LayoutParams(-1, -1))
        }

        profileListBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        strictnessBtn = StudioUi.button(context, "Match: ${FaceSecurity.strictness(prefs).label}", heightDp = 38) {
            pickStrictness()
        }
        doneBtn = StudioUi.button(context, "DONE — ENTER STUDIO", primary = true, heightDp = 46) {
            closeCamera()
            if (isFirstTimeSetup) onSetupDone() else onCancelManage()
        }
        cancelBtn = StudioUi.button(context, "Back", heightDp = 40) {
            if (mode == FaceLockMode.ENROLL_ONE) {
                closeCamera()
                showManageSetup(isFirstTimeSetup)
            } else {
                close()
                onCancelManage()
            }
        }

        managePanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(profileListBox)
            addView(strictnessBtn.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) } })
            addView(doneBtn.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) } })
        }

        val cardW = dp(520).coerceAtMost(context.resources.displayMetrics.widthPixels - dp(28))
        val camH = (context.resources.displayMetrics.heightPixels * 0.46f).toInt().coerceIn(dp(200), dp(320))

        val card = StudioUi.card(context, Palette.SURFACE, Palette.GOLD, 18).apply {
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(cardW, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12); bottomMargin = dp(12)
            }
            addView(LinearLayout(context).apply { gravity = Gravity.CENTER; addView(badgeText) })
            addView(titleText.apply { setPadding(0, dp(6), 0, dp(2)) })
            addView(guideText.apply { setPadding(0, dp(2), 0, dp(2)) })
            addView(subText.apply { setPadding(0, 0, 0, dp(8)) })
            addView(camWrap, LinearLayout.LayoutParams(-1, camH))
            addView(managePanel)
            addView(cancelBtn.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) } })
        }

        root = FrameLayout(context).apply {
            setBackgroundColor(Palette.BG)
            addView(ScrollView(context).apply {
                isFillViewport = true
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    addView(card)
                })
            }, FrameLayout.LayoutParams(-1, -1))
        }

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                if (mode != FaceLockMode.SETUP_MANAGE && !closed) openFrontCamera()
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) =
                configurePreviewTransform(w, h)
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                closeCamera(); return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    private fun ensureEngines(): Boolean {
        if (detector == null) {
            val opts = FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setMinFaceSize(0.22f)
                .build()
            detector = FaceDetection.getClient(opts)
        }
        if (faceNet == null) {
            val ok = runCatching { faceNet = MobileFaceNetEngine(context) }
                .onFailure { AppLog.e("Face", "MobileFaceNet load failed", it) }
                .isSuccess
            if (!ok) {
                guideText.text = "Face model failed to load"
                subText.text = "Reinstall the latest My Live APK."
                return false
            }
        }
        return true
    }

    // ─── Modes ───

    fun startVerify(attemptsLeft: Int) {
        closed = false
        mode = FaceLockMode.VERIFY
        cachedProfiles = FaceSecurity.listProfiles(context)
        if (!ensureEngines()) {
            onVerifyFailed("Face recognition engine unavailable."); return
        }

        verifyStage = VerifyStage.FRAME_1
        challenge = LiveChallenge.entries[Random.nextInt(LiveChallenge.entries.size)]
        baseYaw = 0f; baseSmile = 0f; frame1Thumb = null
        verifyMatches.clear()
        badIdentityStrikes = 0
        lastVerifyFrameMs = 0L
        verifyDeadlineMs = SystemClock.elapsedRealtime() + 35_000L

        badgeText.text = "STEP 2 • LIVE FACE LOCK"
        badgeText.setTextColor(Palette.GOLD_DARK)
        badgeText.background = StudioUi.rounded(Palette.GOLD_TINT, 20, Palette.GOLD, 1, context)
        titleText.text = "Look at the Front Camera"
        guideText.text = "Center your face inside the oval"
        guideText.setTextColor(Palette.GOLD_DARK)
        subText.text = "Liveness + identity check active • Attempts left: $attemptsLeft / ${PinSecurity.MAX_ATTEMPTS_PER_CYCLE}"
        ovalOverlay.ringColor = Palette.GOLD
        ovalOverlay.progress = 0.08f
        ovalOverlay.invalidate()

        camWrap.visibility = View.VISIBLE
        managePanel.visibility = View.GONE
        cancelBtn.visibility = View.GONE // Strictly NO skip button during Face Lock!

        startVerifyWatchdog()
        if (textureView.isAvailable) openFrontCamera()
    }

    fun showManageSetup(firstTime: Boolean) {
        closed = false
        mode = FaceLockMode.SETUP_MANAGE
        isFirstTimeSetup = firstTime
        closeCamera()

        val profiles = FaceSecurity.listProfiles(context)
        badgeText.text = if (firstTime) "STEP 2 • SET UP FACE LOCK" else "FACE LOCK MANAGER"
        badgeText.setTextColor(Palette.GOLD_DARK)
        badgeText.background = StudioUi.rounded(Palette.GOLD_TINT, 20, Palette.GOLD, 1, context)
        titleText.text = if (firstTime) "Add Your Face (Up to 3)" else "Trusted Faces (${profiles.size}/${FaceSecurity.MAX_FACES})"
        guideText.text = if (profiles.isEmpty()) "Add your face first, then your mother's face" else "Only these faces can unlock My Live after PIN"
        guideText.setTextColor(Palette.CREAM)
        subText.text = "Encrypted on this tablet only — zero photos saved or uploaded."
        camWrap.visibility = View.GONE
        managePanel.visibility = View.VISIBLE
        strictnessBtn.text = "Match Strictness: ${FaceSecurity.strictness(prefs).label}"

        profileListBox.removeAllViews()
        profiles.forEachIndexed { idx, p ->
            profileListBox.addView(StudioUi.row(context).apply {
                background = StudioUi.rounded(Palette.LIVE_BG, 12, Palette.LIVE, 1, context)
                setPadding(dp(12), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                addView(StudioUi.label(context, "✓ ${idx + 1}. ${p.name}", 14f, Palette.LIVE, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(StudioUi.label(context, "${p.embeddings.size} scans", 11f, Palette.MUTED).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
                })
                if (!firstTime || profiles.size > 1) {
                    addView(StudioUi.badge(context, "Remove", Palette.ERROR, Palette.ERROR_BG).apply {
                        setOnClickListener { confirmRemoveProfile(p) }
                    })
                }
            })
        }

        val remainingSlots = FaceSecurity.MAX_FACES - profiles.size
        if (remainingSlots > 0) {
            val suggested = when (profiles.size) { 0 -> "Me"; 1 -> "Mom"; else -> "Trusted 3" }
            val btnLabel = when (profiles.size) {
                0 -> "+ Add My Face (Slot 1)"
                1 -> "+ Add Mom / Face 2"
                else -> "+ Add 3rd Face"
            }
            profileListBox.addView(StudioUi.button(context, btnLabel, primary = profiles.isEmpty(), heightDp = 44) {
                promptAndEnroll(suggested)
            })
        }

        val canFinish = profiles.isNotEmpty() || !hasFrontCamera()
        doneBtn.isEnabled = canFinish
        doneBtn.alpha = if (canFinish) 1f else 0.45f
        doneBtn.text = when {
            !hasFrontCamera() && profiles.isEmpty() -> "NO FRONT CAMERA — CONTINUE"
            firstTime -> "DONE — ENTER STUDIO (${profiles.size} FACE${if (profiles.size == 1) "" else "S"})"
            else -> "DONE"
        }
        cancelBtn.visibility = if (firstTime) View.GONE else View.VISIBLE
        cancelBtn.text = "Close"
    }

    private fun promptAndEnroll(defaultName: String) {
        val input = EditText(context).apply {
            setText(defaultName)
            setSelection(text.length)
            hint = "e.g. Me, Mom"
            setTextColor(Palette.CREAM)
        }
        val box = LinearLayout(context).apply {
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(input)
        }
        AlertDialog.Builder(context)
            .setTitle("Whose face is this?")
            .setMessage("We'll take 5 quick live angle scans (straight, left, right, smile, straight). No photo is saved.")
            .setView(box)
            .setPositiveButton("START SCAN") { _, _ ->
                startEnrollOne(input.text.toString().trim().ifEmpty { defaultName })
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startEnrollOne(name: String) {
        if (!ensureEngines()) return
        closed = false
        mode = FaceLockMode.ENROLL_ONE
        enrollName = name
        enrollSamples.clear()
        lastEnrollCaptureMs = 0L

        badgeText.text = "ADDING: ${name.uppercase()}"
        titleText.text = "Scanning $name (0/${FaceSecurity.SAMPLES_PER_FACE})"
        guideText.text = enrollPrompt(0)
        guideText.setTextColor(Palette.GOLD_DARK)
        subText.text = "Make sure only $name is visible in good light."
        ovalOverlay.ringColor = Palette.GOLD
        ovalOverlay.progress = 0f
        ovalOverlay.invalidate()

        camWrap.visibility = View.VISIBLE
        managePanel.visibility = View.GONE
        cancelBtn.visibility = View.VISIBLE
        cancelBtn.text = "Cancel Scan"

        if (textureView.isAvailable) openFrontCamera()
    }

    private fun enrollPrompt(idx: Int): String = when (idx) {
        0 -> "1/5: Look straight at the camera"
        1 -> "2/5: Turn head slightly LEFT ←"
        2 -> "3/5: Turn head slightly RIGHT →"
        3 -> "4/5: Smile naturally 😊"
        else -> "5/5: Look straight one last time"
    }

    private fun confirmRemoveProfile(p: FaceProfile) {
        val count = FaceSecurity.enrolledCount(context)
        if (count <= 1) {
            AlertDialog.Builder(context)
                .setTitle("Remove Last Face?")
                .setMessage("Removing ${p.name} turns off Face Lock until you add a face again. Continue?")
                .setPositiveButton("REMOVE") { _, _ ->
                    FaceSecurity.removeProfile(context, p.id)
                    showManageSetup(isFirstTimeSetup)
                }
                .setNegativeButton("Keep", null).show()
        } else {
            AlertDialog.Builder(context)
                .setTitle("Remove ${p.name}?")
                .setMessage("${p.name} will no longer be able to unlock My Live.")
                .setPositiveButton("REMOVE") { _, _ ->
                    FaceSecurity.removeProfile(context, p.id)
                    showManageSetup(isFirstTimeSetup)
                }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun pickStrictness() {
        val opts = FaceStrictness.entries
        AlertDialog.Builder(context)
            .setTitle("Face Match Strictness")
            .setItems(opts.map { it.label }.toTypedArray()) { _, i ->
                FaceSecurity.setStrictness(prefs, opts[i])
                strictnessBtn.text = "Match Strictness: ${opts[i].label}"
            }.setNegativeButton("Cancel", null).show()
    }

    // ─── Frame Analysis Pipeline ───

    private fun onFrame(uprightMirrored: android.graphics.Bitmap) {
        val det = detector ?: run { uprightMirrored.recycle(); return }
        val input = InputImage.fromBitmap(uprightMirrored, 0)
        det.process(input)
            .addOnSuccessListener { faces ->
                if (closed || mode == FaceLockMode.SETUP_MANAGE) {
                    uprightMirrored.recycle(); processing.set(false); return@addOnSuccessListener
                }
                if (mode == FaceLockMode.ENROLL_ONE) handleEnrollFaces(uprightMirrored, faces)
                else handleVerifyFaces(uprightMirrored, faces)
            }
            .addOnFailureListener {
                uprightMirrored.recycle()
                processing.set(false)
            }
    }

    private fun handleEnrollFaces(bmp: android.graphics.Bitmap, faces: List<Face>) {
        if (faces.size != 1) {
            main.post {
                ovalOverlay.ringColor = Palette.WARN; ovalOverlay.invalidate()
                subText.text = if (faces.isEmpty()) "No face seen — move closer to the oval." else "Only 1 person should be in front of the camera!"
            }
            bmp.recycle(); processing.set(false); return
        }
        val face = faces[0]
        val now = SystemClock.elapsedRealtime()
        if (now - lastEnrollCaptureMs < 750L) {
            bmp.recycle(); processing.set(false); return
        }
        val step = enrollSamples.size
        val yaw = face.headEulerAngleY
        val smile = face.smilingProbability ?: 0f
        val leftEye = face.leftEyeOpenProbability ?: 0f
        val rightEye = face.rightEyeOpenProbability ?: 0f
        val eyesOpen = leftEye > 0.55f && rightEye > 0.55f

        val poseOk = when (step) {
            0 -> abs(yaw) < 12f && eyesOpen
            1 -> yaw in -32f..-8f && eyesOpen
            2 -> yaw in 8f..32f && eyesOpen
            3 -> smile > 0.55f
            else -> abs(yaw) < 12f && eyesOpen
        }
        if (!poseOk) {
            main.post {
                ovalOverlay.ringColor = Palette.GOLD; ovalOverlay.invalidate()
                guideText.text = enrollPrompt(step)
                subText.text = if (!eyesOpen && step != 3) "Keep both eyes open." else "Follow the prompt above and hold steady."
            }
            bmp.recycle(); processing.set(false); return
        }

        val crop = FaceSecurity.extractCenteredSquareFace(bmp, face.boundingBox)
        val quality = FaceSecurity.assessQuality(crop)
        if (!quality.ok) {
            main.post {
                ovalOverlay.ringColor = Palette.WARN; ovalOverlay.invalidate()
                subText.text = quality.message
            }
            crop.recycle(); bmp.recycle(); processing.set(false); return
        }

        val emb = runCatching { faceNet?.embed(crop) }.getOrNull()
        crop.recycle(); bmp.recycle()
        if (emb == null) { processing.set(false); return }

        lastEnrollCaptureMs = now
        enrollSamples.add(emb)
        val count = enrollSamples.size
        main.post {
            ovalOverlay.ringColor = Palette.LIVE
            ovalOverlay.progress = count.toFloat() / FaceSecurity.SAMPLES_PER_FACE.toFloat()
            ovalOverlay.invalidate()
            titleText.text = "Scanning $enrollName ($count/${FaceSecurity.SAMPLES_PER_FACE})"
            if (count >= FaceSecurity.SAMPLES_PER_FACE) {
                val ok = FaceSecurity.addProfile(context, enrollName, enrollSamples.toList())
                closeCamera()
                if (!ok) {
                    subText.text = "Could not save face (max ${FaceSecurity.MAX_FACES})."
                }
                showManageSetup(isFirstTimeSetup)
            } else {
                guideText.text = enrollPrompt(count)
                subText.text = "Captured $count/${FaceSecurity.SAMPLES_PER_FACE} ✓"
            }
        }
        processing.set(false)
    }

    private fun handleVerifyFaces(bmp: android.graphics.Bitmap, faces: List<Face>) {
        if (verifyStage == VerifyStage.DONE) { bmp.recycle(); processing.set(false); return }
        if (faces.size != 1) {
            main.post {
                ovalOverlay.ringColor = Palette.WARN; ovalOverlay.invalidate()
                guideText.text = if (faces.isEmpty()) "Place your face inside the oval" else "Only 1 person allowed!"
                subText.text = "Security check paused until a single face is visible."
            }
            bmp.recycle(); processing.set(false); return
        }
        val face = faces[0]
        val now = SystemClock.elapsedRealtime()
        val leftEye = face.leftEyeOpenProbability ?: -1f
        val rightEye = face.rightEyeOpenProbability ?: -1f
        val yaw = face.headEulerAngleY
        val smile = face.smilingProbability ?: -1f
        val threshold = FaceSecurity.strictness(prefs).minCosine

        // Require natural quality on every active frame
        val crop = FaceSecurity.extractCenteredSquareFace(bmp, face.boundingBox)
        val quality = FaceSecurity.assessQuality(crop)
        if (!quality.ok) {
            main.post {
                ovalOverlay.ringColor = Palette.WARN; ovalOverlay.invalidate()
                subText.text = quality.message
            }
            crop.recycle(); bmp.recycle(); processing.set(false); return
        }

        when (verifyStage) {
            VerifyStage.FRAME_1 -> {
                if (abs(yaw) > 15f || leftEye < 0.55f || rightEye < 0.55f) {
                    main.post {
                        guideText.text = "Look straight at the camera"
                        subText.text = "Keep both eyes open inside the oval."
                    }
                    crop.recycle(); bmp.recycle(); processing.set(false); return
                }
                val emb = runCatching { faceNet?.embed(crop) }.getOrNull()
                if (emb != null) {
                    val m = FaceSecurity.matchEmbedding(emb, cachedProfiles, threshold)
                    if (!m.matched) {
                        badIdentityStrikes++
                        main.post {
                            ovalOverlay.ringColor = Palette.ERROR; ovalOverlay.invalidate()
                            guideText.text = "Face not recognized"
                            subText.text = "Try again in good light ($badIdentityStrikes/4)"
                        }
                        if (badIdentityStrikes >= 4) {
                            crop.recycle(); bmp.recycle(); processing.set(false)
                            failRound("Unrecognized face — access denied.")
                            return
                        }
                    } else {
                        badIdentityStrikes = 0
                        verifyMatches.clear()
                        verifyMatches.add(m)
                        frame1Thumb = FaceSecurity.thumbLuma(bmp)
                        baseYaw = yaw
                        baseSmile = smile.coerceAtLeast(0f)
                        verifyStage = VerifyStage.BLINK_WAIT_CLOSE
                        main.post {
                            ovalOverlay.ringColor = Palette.INFO
                            ovalOverlay.progress = 0.25f
                            ovalOverlay.invalidate()
                            guideText.text = "Now BLINK your eyes once"
                            subText.text = "Checking that you are live (not a photo)."
                        }
                    }
                }
            }
            VerifyStage.BLINK_WAIT_CLOSE -> {
                if (leftEye in 0f..0.32f && rightEye in 0f..0.32f) {
                    verifyStage = VerifyStage.BLINK_WAIT_OPEN
                    main.post {
                        ovalOverlay.progress = 0.42f
                        ovalOverlay.invalidate()
                        guideText.text = "Good! Open your eyes now"
                    }
                }
            }
            VerifyStage.BLINK_WAIT_OPEN -> {
                if (leftEye > 0.58f && rightEye > 0.58f) {
                    verifyStage = VerifyStage.CHALLENGE
                    main.post {
                        ovalOverlay.progress = 0.55f
                        ovalOverlay.invalidate()
                        guideText.text = challenge.prompt
                        subText.text = "Anti-spoof check — follow this live action."
                    }
                }
            }
            VerifyStage.CHALLENGE -> {
                val passedChallenge = when (challenge) {
                    LiveChallenge.TURN_LEFT -> (baseYaw - yaw) >= 13f
                    LiveChallenge.TURN_RIGHT -> (yaw - baseYaw) >= 13f
                    LiveChallenge.SMILE -> smile >= max(0.72f, baseSmile + 0.22f)
                }
                if (passedChallenge) {
                    verifyStage = VerifyStage.FRAME_2
                    lastVerifyFrameMs = now
                    main.post {
                        ovalOverlay.progress = 0.72f
                        ovalOverlay.invalidate()
                        guideText.text = "Great! Look straight to finish"
                        subText.text = "Confirming identity…"
                    }
                }
            }
            VerifyStage.FRAME_2, VerifyStage.FRAME_3 -> {
                if (now - lastVerifyFrameMs < 320L || abs(yaw) > 15f || leftEye < 0.50f || rightEye < 0.50f) {
                    crop.recycle(); bmp.recycle(); processing.set(false); return
                }
                // Check live frames actually differ from frame 1 (reject static frozen replay!)
                val prev = frame1Thumb
                if (prev != null && verifyStage == VerifyStage.FRAME_2) {
                    val diff = FaceSecurity.meanAbsDiff(prev, FaceSecurity.thumbLuma(bmp))
                    if (diff < 1.2f) {
                        crop.recycle(); bmp.recycle(); processing.set(false)
                        failRound("No live motion detected — try again.")
                        return
                    }
                }
                val emb = runCatching { faceNet?.embed(crop) }.getOrNull()
                if (emb != null) {
                    val m = FaceSecurity.matchEmbedding(emb, cachedProfiles, threshold)
                    val firstId = verifyMatches.firstOrNull()?.profile?.id
                    if (!m.matched || (firstId != null && m.profile?.id != firstId)) {
                        crop.recycle(); bmp.recycle(); processing.set(false)
                        failRound("Face did not match consistently — access denied.")
                        return
                    }
                    verifyMatches.add(m)
                    lastVerifyFrameMs = now
                    if (verifyStage == VerifyStage.FRAME_2) {
                        verifyStage = VerifyStage.FRAME_3
                        main.post {
                            ovalOverlay.progress = 0.88f
                            ovalOverlay.invalidate()
                            guideText.text = "Hold steady…"
                        }
                    } else {
                        verifyStage = VerifyStage.DONE
                        val who = m.profile?.name ?: "Owner"
                        main.post {
                            stopVerifyWatchdog()
                            ovalOverlay.ringColor = Palette.LIVE
                            ovalOverlay.progress = 1f
                            ovalOverlay.invalidate()
                            guideText.text = "✓ Verified — Welcome, $who!"
                            guideText.setTextColor(Palette.LIVE)
                            subText.text = "Opening studio…"
                            closeCamera()
                            main.postDelayed({ if (!closed) onVerified(who) }, 450L)
                        }
                    }
                }
            }
            VerifyStage.DONE -> {}
        }

        crop.recycle()
        bmp.recycle()
        processing.set(false)
    }

    private fun startVerifyWatchdog() {
        stopVerifyWatchdog()
        val r = object : Runnable {
            override fun run() {
                if (closed || mode != FaceLockMode.VERIFY || verifyStage == VerifyStage.DONE) return
                val remSec = ((verifyDeadlineMs - SystemClock.elapsedRealtime()) / 1000L).coerceAtLeast(0L)
                if (remSec <= 0L) {
                    failRound("Face check timed out — try again.")
                } else {
                    main.postDelayed(this, 1000L)
                }
            }
        }
        verifyTimer = r
        main.postDelayed(r, 1000L)
    }

    private fun stopVerifyWatchdog() {
        verifyTimer?.let { main.removeCallbacks(it) }
        verifyTimer = null
    }

    private fun failRound(reason: String) {
        stopVerifyWatchdog()
        closeCamera()
        main.post {
            if (closed) return@post
            ovalOverlay.ringColor = Palette.ERROR
            ovalOverlay.invalidate()
            guideText.text = reason
            guideText.setTextColor(Palette.ERROR)
            onVerifyFailed(reason)
        }
    }

    // ─── Camera2 Front Camera ───

    private fun hasFrontCamera(): Boolean = runCatching {
        val cm = context.getSystemService(CameraManager::class.java)
        cm.cameraIdList.any { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        }
    }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    private fun openFrontCamera() {
        synchronized(camLock) {
            if (closed || cameraDevice != null) return
            val cm = context.getSystemService(CameraManager::class.java)
            val camId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            }
            if (camId == null) {
                facingAvailable = false
                guideText.text = "No front camera detected"
                return
            }
            val chars = cm.getCameraCharacteristics(camId)
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            previewSize = yuvSizes
                .filter { it.width in 480..1280 && it.height in 360..960 }
                .minByOrNull { abs(it.width * it.height - 640 * 480) }
                ?: yuvSizes.minByOrNull { abs(it.width * it.height - 640 * 480) }
                ?: Size(640, 480)

            val thread = HandlerThread("FaceCam").also { it.start() }
            camThread = thread
            val handler = Handler(thread.looper)
            camHandler = handler

            val reader = ImageReader.newInstance(previewSize.width, previewSize.height, ImageFormat.YUV_420_888, 2)
            imageReader = reader
            reader.setOnImageAvailableListener({ ir ->
                val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                val now = SystemClock.elapsedRealtime()
                if (closed || now - lastFrameMs < 180L || !processing.compareAndSet(false, true)) {
                    img.close(); return@setOnImageAvailableListener
                }
                lastFrameMs = now
                val bmp = runCatching {
                    FaceSecurity.yuvToMirroredUprightBitmap(img, sensorOrientation, displayRotationDeg())
                }.getOrNull()
                img.close()
                if (bmp == null) { processing.set(false); return@setOnImageAvailableListener }
                onFrame(bmp)
            }, handler)

            runCatching {
                cm.openCamera(camId, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        synchronized(camLock) {
                            if (closed) { camera.close(); return }
                            cameraDevice = camera
                            startSession(camera)
                        }
                    }
                    override fun onDisconnected(camera: CameraDevice) { closeCamera() }
                    override fun onError(camera: CameraDevice, error: Int) {
                        closeCamera()
                        main.post { guideText.text = "Camera error ($error) — close other camera apps" }
                    }
                }, handler)
            }.onFailure {
                main.post { guideText.text = "Could not open front camera: ${it.message}" }
            }
        }
    }

    private fun startSession(camera: CameraDevice) {
        val st = textureView.surfaceTexture ?: return
        val ir = imageReader ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val previewSurface = Surface(st)
        main.post { configurePreviewTransform(textureView.width, textureView.height) }

        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(previewSurface)
            addTarget(ir.surface)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        }
        runCatching {
            camera.createCaptureSession(listOf(previewSurface, ir.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    synchronized(camLock) {
                        if (closed || cameraDevice == null) { session.close(); return }
                        captureSession = session
                        runCatching { session.setRepeatingRequest(req.build(), null, camHandler) }
                    }
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    main.post { guideText.text = "Camera preview configuration failed" }
                }
            }, camHandler)
        }
    }

    private fun configurePreviewTransform(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0) return
        val dRot = displayRotationDeg()
        val cx = viewW / 2f
        val cy = viewH / 2f
        val viewRect = RectF(0f, 0f, viewW.toFloat(), viewH.toFloat())
        val bufRect = if (dRot == 90 || dRot == 270) {
            RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
        } else {
            RectF(0f, 0f, previewSize.width.toFloat(), previewSize.height.toFloat())
        }
        bufRect.offset(cx - bufRect.centerX(), cy - bufRect.centerY())
        val matrix = Matrix()
        matrix.setRectToRect(viewRect, bufRect, Matrix.ScaleToFit.FILL)
        val scale = if (dRot == 90 || dRot == 270) {
            max(viewH.toFloat() / previewSize.height.toFloat(), viewW.toFloat() / previewSize.width.toFloat())
        } else {
            max(viewW.toFloat() / previewSize.width.toFloat(), viewH.toFloat() / previewSize.height.toFloat())
        }
        matrix.postScale(scale, scale, cx, cy)
        val previewRot = when (dRot) {
            90 -> 270f
            270 -> 90f
            180 -> 180f
            else -> 0f
        }
        if (previewRot != 0f) matrix.postRotate(previewRot, cx, cy)
        // Mirror horizontally so the front camera preview acts like a real mirror!
        matrix.postScale(-1f, 1f, cx, cy)
        textureView.setTransform(matrix)
    }

    fun closeCamera() {
        synchronized(camLock) {
            runCatching { captureSession?.stopRepeating() }
            runCatching { captureSession?.close() }
            captureSession = null
            runCatching { cameraDevice?.close() }
            cameraDevice = null
            runCatching { imageReader?.close() }
            imageReader = null
            camThread?.quitSafely()
            camThread = null
            camHandler = null
            processing.set(false)
        }
    }

    fun onPause() {
        stopVerifyWatchdog()
        closeCamera()
    }

    fun onResume() {
        if (!closed && mode != FaceLockMode.SETUP_MANAGE && textureView.isAvailable) {
            if (mode == FaceLockMode.VERIFY) {
                verifyDeadlineMs = SystemClock.elapsedRealtime() + 30_000L
                startVerifyWatchdog()
            }
            openFrontCamera()
        }
    }

    fun close() {
        closed = true
        stopVerifyWatchdog()
        closeCamera()
        runCatching { detector?.close() }; detector = null
        faceNet?.close(); faceNet = null
    }
}
