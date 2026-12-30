package com.mylive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.pedro.encoder.input.sources.OrientationConfig
import com.pedro.encoder.input.sources.OrientationForced
import com.pedro.encoder.input.sources.video.VideoSource
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Low-latency iPhone RTSP camera source with AirPods audio tapped into [AudioState.phoneBuffer].
 * All ExoPlayer calls are marshaled onto the main looper with clean retry cancellation.
 */
@OptIn(UnstableApi::class)
class PhoneVideoSource(
    private val context: Context,
    private val url: String,
    private val vertical: Boolean,
    private val rotationDeg: Int,
    private val onStatus: (connected: Boolean, message: String) -> Unit = { _, _ -> }
) : VideoSource() {
    private val main = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    @Volatile private var running = false
    @Volatile private var stopped = false
    private var retryAttempts = 0
    private var retryRunnable: Runnable? = null

    override fun create(width: Int, height: Int, fps: Int, rotation: Int) = true

    override fun start(surfaceTexture: SurfaceTexture) {
        this.surfaceTexture = surfaceTexture
        running = true
        stopped = false
        retryAttempts = 0
        main.post { startOnMain(surfaceTexture) }
    }

    private fun startOnMain(st: SurfaceTexture) {
        if (stopped) return
        releasePlayerOnMain()
        AudioState.phoneBuffer.clear()
        AudioState.phoneConnected = false
        AudioState.phoneStatus = "Connecting to iPhone…"
        onStatus(false, AudioState.phoneStatus)

        val out = Surface(st)
        surface = out

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1000, 3000, 250, 500)
            .build()
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val p = ExoPlayer.Builder(context, BufferAudioSink.renderers(context, AudioState.phoneBuffer))
            .setLoadControl(loadControl)
            .setAudioAttributes(attrs, /* handleAudioFocus = */ false)
            .build()

        p.setVideoSurface(out)
        p.volume = 0f // Never echo iPhone audio out the tablet speaker/JBL; it goes only to StudioMixer!
        val mediaSource = RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .setTimeoutMs(8_000L)
            .createMediaSource(MediaItem.fromUri(url))
        p.setMediaSource(mediaSource)
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (stopped) return
                when (state) {
                    Player.STATE_READY -> {
                        retryAttempts = 0
                        AudioState.phoneConnected = true
                        AudioState.phoneStatus = "iPhone connected"
                        AppLog.i("iPhone", "RTSP stream connected")
                        onStatus(true, AudioState.phoneStatus)
                    }
                    Player.STATE_BUFFERING -> {
                        if (!AudioState.phoneConnected) {
                            AudioState.phoneStatus = "Connecting to iPhone…"
                            onStatus(false, AudioState.phoneStatus)
                        }
                    }
                    Player.STATE_ENDED -> scheduleRetry("Stream ended")
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (stopped) return
                AppLog.w("iPhone", "RTSP error: ${error.errorCodeName}")
                scheduleRetry("Reconnecting (${error.errorCodeName})")
            }
        })
        p.prepare()
        p.play()
        player = p
    }

    private fun scheduleRetry(reason: String) {
        if (stopped) return
        retryRunnable?.let { main.removeCallbacks(it) }
        AudioState.phoneConnected = false
        retryAttempts++
        val delayMs = when (retryAttempts) {
            1 -> 1500L
            2 -> 2500L
            3 -> 4000L
            else -> 5000L
        }
        AudioState.phoneStatus = "$reason — retrying…"
        onStatus(false, AudioState.phoneStatus)
        val r = Runnable {
            if (stopped) return@Runnable
            val p = player ?: return@Runnable
            runCatching {
                p.seekToDefaultPosition()
                p.prepare()
                p.play()
            }
        }
        retryRunnable = r
        main.postDelayed(r, delayMs)
    }

    private fun releasePlayerOnMain() {
        retryRunnable?.let { main.removeCallbacks(it) }
        retryRunnable = null
        player?.release()
        player = null
        surface?.release()
        surface = null
    }

    override fun stop() {
        stopped = true
        running = false
        AudioState.phoneConnected = false
        AudioState.phoneBuffer.clear()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releasePlayerOnMain()
        } else {
            main.post { releasePlayerOnMain() }
        }
    }

    override fun release() = stop()

    override fun isRunning(): Boolean = running

    override fun getOrientationConfig(): OrientationConfig =
        OrientationConfig(
            cameraOrientation = rotationDeg,
            isPortrait = vertical,
            forced = OrientationForced.NONE
        )
}

/**
 * ExoPlayer-backed Intro/Outro video file source.
 * Works with ANY video codec and ANY audio sample rate/channel count (even silent MP4s with no audio track!),
 * respects vertical/horizontal orientation properly, supports instant restart on first RTMP connect,
 * and enforces single-shot completion + watchdog timeout so Ending/Intro never hangs.
 */
@OptIn(UnstableApi::class)
class MediaFileVideoSource(
    private val context: Context,
    private val uri: Uri,
    private val vertical: Boolean,
    private val monitorLocally: Boolean,
    private val onProgress: (posSec: Int, totalSec: Int) -> Unit = { _, _ -> },
    private val onFinished: () -> Unit
) : VideoSource() {
    private val main = Handler(Looper.getMainLooper())
    private val finished = AtomicBoolean(false)
    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    @Volatile private var running = false
    @Volatile private var stopped = false
    private var progressRunnable: Runnable? = null
    private var watchdogRunnable: Runnable? = null

    override fun create(width: Int, height: Int, fps: Int, rotation: Int) = true

    override fun start(surfaceTexture: SurfaceTexture) {
        this.surfaceTexture = surfaceTexture
        running = true
        stopped = false
        finished.set(false)
        AudioState.mediaBuffer.clear()
        AudioState.mediaAudioPriority = true
        main.post { startOnMain(surfaceTexture) }
    }

    private fun startOnMain(st: SurfaceTexture) {
        if (stopped) return
        val out = Surface(st)
        surface = out
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val p = ExoPlayer.Builder(context, BufferAudioSink.renderers(context, AudioState.mediaBuffer))
            .setAudioAttributes(attrs, /* handleAudioFocus = */ false)
            .build()
        p.setVideoSurface(out)
        p.volume = if (monitorLocally && !AudioState.muted) 0.9f else 0f
        p.setMediaItem(MediaItem.fromUri(uri))
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (stopped) return
                if (state == Player.STATE_READY && p.duration > 0) {
                    armWatchdog(p.duration + 4_000L)
                } else if (state == Player.STATE_ENDED) {
                    triggerFinished()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                AppLog.e("Media", "Video playback error", error)
                triggerFinished()
            }
        })
        p.prepare()
        p.play()
        player = p
        armWatchdog(90_000L) // Absolute upper-bound failsafe before duration is known
        startProgressTicker()
    }

    private fun armWatchdog(delayMs: Long) {
        watchdogRunnable?.let { main.removeCallbacks(it) }
        val r = Runnable { if (!stopped) { AppLog.w("Media", "Watchdog ended video"); triggerFinished() } }
        watchdogRunnable = r
        main.postDelayed(r, delayMs.coerceIn(4_000L, 180_000L))
    }

    private fun startProgressTicker() {
        progressRunnable?.let { main.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                if (stopped) return
                val p = player
                if (p != null) {
                    val dur = if (p.duration > 0) (p.duration / 1000L).toInt() else 0
                    val pos = (p.currentPosition / 1000L).toInt().coerceAtLeast(0)
                    onProgress(pos, dur)
                }
                main.postDelayed(this, 500L)
            }
        }
        progressRunnable = r
        main.post(r)
    }

    fun restart() {
        main.post {
            val p = player ?: return@post
            if (stopped || finished.get()) return@post
            AudioState.mediaBuffer.clear()
            p.seekTo(0L)
            p.play()
            if (p.duration > 0) armWatchdog(p.duration + 4_000L)
        }
    }

    private fun triggerFinished() {
        if (finished.compareAndSet(false, true)) {
            main.post { onFinished() }
        }
    }

    private fun releaseOnMain() {
        progressRunnable?.let { main.removeCallbacks(it) }
        progressRunnable = null
        watchdogRunnable?.let { main.removeCallbacks(it) }
        watchdogRunnable = null
        player?.release()
        player = null
        surface?.release()
        surface = null
    }

    override fun stop() {
        stopped = true
        running = false
        AudioState.mediaAudioPriority = false
        AudioState.mediaBuffer.clear()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releaseOnMain()
        } else {
            main.post { releaseOnMain() }
        }
    }

    override fun release() = stop()

    override fun isRunning(): Boolean = running

    override fun getOrientationConfig(): OrientationConfig =
        OrientationConfig(
            cameraOrientation = 0,
            isPortrait = vertical,
            forced = OrientationForced.NONE
        )
}

/**
 * Built-in branded studio slate rendered directly to the video encoder Surface.
 * Powers Intro ("Starting Soon"), Pause/BRB ("We'll Be Right Back"), and Ending/Exit ("Namaste")
 * screens with zero external files required, crisp Obsidian & Gold design, optional background image,
 * smooth animated progress bar, and reliable countdown auto-completion.
 */
class SlateVideoSource(
    private val context: Context,
    private val slateWidth: Int,
    private val slateHeight: Int,
    private val vertical: Boolean,
    private val studioName: String,
    private val title: String,
    private val subtitle: String,
    private val footer: String = "",
    private val imageUri: String = "",
    private val durationSec: Int = 0, // 0 = indefinite (e.g., BRB screen)
    private val onProgress: (elapsedSec: Int, totalSec: Int) -> Unit = { _, _ -> },
    private val onFinished: () -> Unit = {}
) : VideoSource() {
    private val main = Handler(Looper.getMainLooper())
    private val finished = AtomicBoolean(false)
    private var executor: ScheduledExecutorService? = null
    private var surface: Surface? = null
    private var bgBitmap: Bitmap? = null
    @Volatile private var running = false
    private var startMs = 0L
    private var lastReportedSec = -1

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF7E08A.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.SLATE_TEXT
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD8CEB2.toInt()
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE3B94E.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    override fun create(width: Int, height: Int, fps: Int, rotation: Int) = true

    override fun start(surfaceTexture: SurfaceTexture) {
        this.surfaceTexture = surfaceTexture
        surfaceTexture.setDefaultBufferSize(slateWidth, slateHeight)
        AudioState.mediaAudioPriority = false
        finished.set(false)
        running = true
        startMs = SystemClock.elapsedRealtime()
        lastReportedSec = -1
        bgBitmap = loadBackground()
        val out = Surface(surfaceTexture)
        surface = out

        val exec = Executors.newSingleThreadScheduledExecutor()
        executor = exec
        exec.scheduleAtFixedRate({ drawFrame() }, 0L, 66L, TimeUnit.MILLISECONDS) // ~15 fps crisp slate
    }

    fun restart() {
        startMs = SystemClock.elapsedRealtime()
        lastReportedSec = -1
    }

    private fun loadBackground(): Bitmap? {
        if (imageUri.isEmpty()) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(Uri.parse(imageUri))?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
            var sample = 1
            while (opts.outWidth / sample > slateWidth * 2 && opts.outHeight / sample > slateHeight * 2) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = context.contentResolver.openInputStream(Uri.parse(imageUri))?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return@runCatching null
            val scaled = centerCrop(raw, slateWidth, slateHeight)
            if (scaled !== raw) raw.recycle()
            scaled
        }.getOrNull()
    }

    private fun centerCrop(src: Bitmap, tw: Int, th: Int): Bitmap {
        val scale = max(tw.toFloat() / src.width, th.toFloat() / src.height)
        val sw = (tw / scale).toInt().coerceIn(1, src.width)
        val sh = (th / scale).toInt().coerceIn(1, src.height)
        val x = ((src.width - sw) / 2).coerceAtLeast(0)
        val y = ((src.height - sh) / 2).coerceAtLeast(0)
        val crop = Bitmap.createBitmap(src, x, y, sw, sh)
        val out = Bitmap.createScaledBitmap(crop, tw, th, true)
        if (crop !== src && crop !== out) crop.recycle()
        return out
    }

    private fun drawFrame() {
        if (!running) return
        val s = surface ?: return
        if (!s.isValid) return
        val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
        val elapsedSec = (elapsedMs / 1000L).toInt()
        val progress = if (durationSec > 0) (elapsedMs.toFloat() / (durationSec * 1000f)).coerceIn(0f, 1f) else 0f

        var canvas: Canvas? = null
        try {
            canvas = s.lockCanvas(null)
            if (canvas != null) {
                render(canvas, elapsedMs, progress)
            }
        } catch (_: Throwable) {
            return
        } finally {
            if (canvas != null) runCatching { s.unlockCanvasAndPost(canvas) }
        }

        if (elapsedSec != lastReportedSec) {
            lastReportedSec = elapsedSec
            main.post { onProgress(elapsedSec, durationSec) }
        }
        if (durationSec > 0 && elapsedMs >= durationSec * 1000L && finished.compareAndSet(false, true)) {
            main.post { onFinished() }
        }
    }

    private fun render(c: Canvas, elapsedMs: Long, progress: Float) {
        val w = slateWidth.toFloat()
        val h = slateHeight.toFloat()
        val minDim = min(w, h)

        val bg = bgBitmap
        if (bg != null && !bg.isRecycled) {
            c.drawBitmap(bg, 0f, 0f, bgPaint)
            fillPaint.shader = LinearGradient(0f, 0f, 0f, h, 0xCC0B0A0E.toInt(), 0xEE0B0A0E.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, fillPaint)
            fillPaint.shader = null
        } else {
            fillPaint.shader = LinearGradient(0f, 0f, w, h, 0xFF0E0C14.toInt(), 0xFF19151F.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, fillPaint)
            fillPaint.shader = null
        }

        // Subtle double gold studio border
        val inset = minDim * 0.045f
        ringPaint.color = 0x55D4AF37
        ringPaint.strokeWidth = minDim * 0.004f
        c.drawRoundRect(RectF(inset, inset, w - inset, h - inset), minDim * 0.03f, minDim * 0.03f, ringPaint)

        // Subtle breathing gold halo ring at top-center
        val phase = elapsedMs / 1200.0
        val pulse = (0.85f + 0.15f * sin(phase).toFloat())
        val cx = w / 2f
        val ringY = h * if (vertical) 0.30f else 0.27f
        val r = minDim * 0.085f * pulse
        ringPaint.color = 0x66D4AF37
        ringPaint.strokeWidth = minDim * 0.007f
        c.drawCircle(cx, ringY, r, ringPaint)
        ringPaint.color = 0xFFF7E08A.toInt()
        ringPaint.strokeWidth = minDim * 0.003f
        val arcR = r * 1.18f
        val sweep = if (durationSec > 0) 360f * progress else 100f
        val startAngle = if (durationSec > 0) -90f else ((elapsedMs / 10L) % 360L).toFloat()
        c.drawArc(RectF(cx - arcR, ringY - arcR, cx + arcR, ringY + arcR), startAngle, sweep, false, ringPaint)

        // Center dot orbit accent
        val dotAngle = Math.toRadians((elapsedMs / 18.0) % 360.0)
        fillPaint.color = 0xFFF7E08A.toInt()
        c.drawCircle(cx + (arcR * cos(dotAngle)).toFloat(), ringY + (arcR * sin(dotAngle)).toFloat(), minDim * 0.008f, fillPaint)

        // Brand emblem letter/lotus mark
        badgePaint.textSize = minDim * 0.055f
        val markBounds = Rect()
        badgePaint.getTextBounds("✦", 0, 1, markBounds)
        c.drawText("✦", cx, ringY + markBounds.height() / 2f, badgePaint)

        // Studio Name
        val padX = (w * 0.10f).toInt()
        val textW = (w - padX * 2).toInt().coerceAtLeast(100)
        badgePaint.textSize = minDim * 0.032f
        badgePaint.letterSpacing = 0.18f
        c.drawText(studioName.uppercase(), cx, h * if (vertical) 0.41f else 0.41f, badgePaint)

        // Main Headline (wrapped and centered cleanly)
        titlePaint.textSize = minDim * if (vertical) 0.068f else 0.072f
        val titleLayout = StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, textW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.1f)
            .setMaxLines(3)
            .build()
        val titleY = h * 0.46f
        c.save()
        c.translate(padX.toFloat(), titleY)
        titleLayout.draw(c)
        c.restore()

        // Subtitle
        val subY = titleY + titleLayout.height + minDim * 0.04f
        subPaint.textSize = minDim * 0.032f
        val subLayout = StaticLayout.Builder.obtain(subtitle, 0, subtitle.length, subPaint, textW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.2f)
            .setMaxLines(3)
            .build()
        c.save()
        c.translate(padX.toFloat(), subY)
        subLayout.draw(c)
        c.restore()

        // Footer (e.g., session duration or countdown)
        val remaining = if (durationSec > 0) (durationSec - (elapsedMs / 1000L).toInt()).coerceAtLeast(0) else 0
        val footText = when {
            footer.isNotEmpty() && durationSec > 0 -> "$footer  •  Ending in ${remaining}s"
            footer.isNotEmpty() -> footer
            durationSec > 0 -> "Starting in ${remaining}s"
            else -> ""
        }
        if (footText.isNotEmpty()) {
            footerPaint.textSize = minDim * 0.028f
            c.drawText(footText, cx, h * if (vertical) 0.77f else 0.80f, footerPaint)
        }

        // Gold progress bar
        if (durationSec > 0) {
            val barW = w * 0.56f
            val barH = minDim * 0.010f
            val barX = (w - barW) / 2f
            val barY = h * if (vertical) 0.81f else 0.85f
            fillPaint.color = 0x33FFFFFF
            c.drawRoundRect(RectF(barX, barY, barX + barW, barY + barH), barH, barH, fillPaint)
            fillPaint.shader = LinearGradient(barX, barY, barX + barW, barY, Palette.GOLD_DARK, Palette.GOLD_LIGHT, Shader.TileMode.CLAMP)
            c.drawRoundRect(RectF(barX, barY, barX + barW * progress, barY + barH), barH, barH, fillPaint)
            fillPaint.shader = null
        }
    }

    override fun stop() {
        running = false
        executor?.shutdownNow()
        executor = null
        surface?.release()
        surface = null
        bgBitmap?.recycle()
        bgBitmap = null
    }

    override fun release() = stop()

    override fun isRunning(): Boolean = running

    override fun getOrientationConfig(): OrientationConfig =
        OrientationConfig(
            cameraOrientation = 0,
            isPortrait = vertical,
            forced = OrientationForced.NONE
        )
}
