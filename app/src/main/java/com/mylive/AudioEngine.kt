package com.mylive

import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tanh

/** Real-time shared audio parameters and VU meter telemetry. */
object AudioState {
    // Volumes (0f..4f for voice boost, 0f..2f for others)
    @Volatile var phoneVol = 1.3f      // iPhone / AirPods mic boost (up to 400%)
    @Volatile var micVol = 0f          // Tablet mic / room pickup (0..200%)
    @Volatile var musicStreamVol = 0.35f // Background music into online stream (0..200%)
    @Volatile var musicSpeakerVol = 0.7f // Background music out to JBL PartyBox / tablet (0..100%)
    @Volatile var muted = false
    @Volatile var agcEnabled = true
    @Volatile var duckEnabled = true
    @Volatile var highPassEnabled = true
    @Volatile var musicDelayMs = 0     // 0..500 ms sync delay for tablet→JBL music vs iPhone RTSP
    @Volatile var scene: Scene = Scene.CAMERA
    @Volatile var mediaAudioPriority = false // True while an intro/outro MP4 is actively supplying audio

    // Connection / playback status
    @Volatile var phoneStatus = "Not connected"
    @Volatile var phoneConnected = false
    @Volatile var musicPlaying = false
    @Volatile var musicTitle = "No tracks"
    @Volatile var musicIndex = 0
    @Volatile var musicCount = 0
    @Volatile var musicPositionMs = 0L
    @Volatile var musicRev = 1L
    @Volatile var jblBridgeMuteTablet = false
    @Volatile var jblBridgeActive = false
    @Volatile var jblBridgeLastClientMs = 0L
    @Volatile var jblClientType = "web" // "app" (MyLive JBL companion) or "web"

    // Dual flexible music deck: "files" (saved MP3/M4A) or "youtube" (official YouTube player on JBL phone)
    @Volatile var musicSourceMode = "files"
    @Volatile var ytPlaying = false
    @Volatile var ytIndex = 0
    @Volatile var ytCount = 0
    @Volatile var ytId = ""
    @Volatile var ytTitle = "No YouTube song"
    @Volatile var ytUrl = ""
    @Volatile var ytIsPlaylist = false
    @Volatile var ytRev = 1L

    // Live VU levels (0f..1f)
    @Volatile var phoneLevel = 0f
    @Volatile var micLevel = 0f
    @Volatile var musicLevel = 0f
    @Volatile var masterLevel = 0f
    @Volatile var duckGain = 1f
    @Volatile var agcGain = 1f

    // Buffers (48 kHz stereo)
    val phoneBuffer = StereoPcmRingBuffer(capacityFrames = 48_000, soundThreshold = 180)
    val musicBuffer = StereoPcmRingBuffer(capacityFrames = 48_000, soundThreshold = 80)
    val mediaBuffer = StereoPcmRingBuffer(capacityFrames = 72_000, soundThreshold = 80)

    fun isPhoneReceivingAudio(): Boolean =
        SystemClock.elapsedRealtime() - phoneBuffer.lastWriteMs < 2500

    fun isPhoneHearingVoice(): Boolean =
        SystemClock.elapsedRealtime() - phoneBuffer.lastSoundMs < 4000

    fun isJblPhoneConnected(): Boolean =
        jblBridgeActive && (SystemClock.elapsedRealtime() - jblBridgeLastClientMs < 4000)

    fun applyMode(mode: AudioMode, prefs: Prefs) {
        when (mode) {
            AudioMode.JBL_PHONE -> {
                phoneVol = prefs.flt("phoneVol", 1.6f)
                micVol = 0f // Host tablet is downstairs — keep tablet mic off so only teacher's AirPods are heard!
                musicStreamVol = prefs.flt("musicVol", 0.35f)
                jblBridgeMuteTablet = prefs.jblBridgeMuteTablet
            }
            AudioMode.JBL_MIC -> {
                phoneVol = prefs.flt("phoneVol", 1.7f)
                micVol = prefs.flt("micVol", 0.85f).coerceAtLeast(0.5f)
                musicStreamVol = prefs.flt("musicVol", 0.20f)
                jblBridgeMuteTablet = false
            }
            AudioMode.STUDIO -> {
                phoneVol = prefs.flt("phoneVol", 1.5f)
                micVol = prefs.flt("micVol", 0f)
                musicStreamVol = prefs.flt("musicVol", 0.35f)
                jblBridgeMuteTablet = false
            }
            AudioMode.BACKUP -> {
                phoneVol = 0f
                micVol = prefs.flt("micVol", 1.2f).coerceAtLeast(0.8f)
                musicStreamVol = prefs.flt("musicVol", 0.35f)
                jblBridgeMuteTablet = false
            }
        }
    }
}

/** Media3 audio sink tap feeding a [StereoPcmRingBuffer]. */
@OptIn(UnstableApi::class)
class BufferAudioSink(private val ring: StereoPcmRingBuffer) : TeeAudioProcessor.AudioBufferSink {
    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        ring.configure(sampleRateHz, channelCount, encoding, clearBuffer = true)
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        ring.writeBuffer(buffer)
    }

    companion object {
        fun renderers(context: Context, ring: StereoPcmRingBuffer): DefaultRenderersFactory =
            object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean
                ): AudioSink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setAudioProcessors(arrayOf<AudioProcessor>(TeeAudioProcessor(BufferAudioSink(ring))))
                    .build()
            }
    }
}

/**
 * Full-featured ExoPlayer playlist controller.
 * - Supports MP3, M4A, AAC, WAV, FLAC, OGG at any sample rate (no 48 kHz restriction!).
 * - Plays clean A2DP stereo out to the JBL PartyBox (controlled via [AudioState.musicSpeakerVol]).
 * - Simultaneously taps full-scale digital PCM into [AudioState.musicBuffer] for the live stream.
 * - Uses handleAudioFocus=false so tablet notifications never interrupt live class music.
 */
@OptIn(UnstableApi::class)
class MusicPlayer(private val context: Context, private val onStateChanged: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var previewPlayer: ExoPlayer? = null
    @Volatile var previewingUri: String = ""
        private set
    private var tracks: List<PlaylistTrack> = emptyList()
    private var fadeRunnable: Runnable? = null
    private var duckedForMedia = false
    private var loopEnabled = true
    private var shuffleEnabled = false

    private fun runMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val p = ExoPlayer.Builder(context, BufferAudioSink.renderers(context, AudioState.musicBuffer))
            .setAudioAttributes(attrs, /* handleAudioFocus = */ false)
            .build()
        p.volume = effectiveSpeakerVol()
        p.repeatMode = if (loopEnabled) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        p.shuffleModeEnabled = shuffleEnabled
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                AudioState.musicPlaying = isPlaying
                AudioState.musicPositionMs = p.currentPosition.coerceAtLeast(0L)
                AudioState.musicRev++
                if (!isPlaying) AudioState.musicBuffer.clear()
                onStateChanged()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                syncMetadata()
                AudioState.musicPositionMs = 0L
                AudioState.musicRev++
                onStateChanged()
            }

            override fun onPlayerError(error: PlaybackException) {
                AppLog.w("Music", "Skipped unreadable track: ${error.message}")
                if (tracks.size > 1 && p.hasNextMediaItem()) {
                    p.seekToNextMediaItem()
                    p.prepare()
                    p.play()
                } else {
                    AudioState.musicPlaying = false
                    AudioState.musicBuffer.clear()
                    onStateChanged()
                }
            }
        })
        player = p
        return p
    }

    private fun syncMetadata() {
        val p = player
        AudioState.musicCount = tracks.size
        if (p == null || tracks.isEmpty()) {
            AudioState.musicIndex = 0
            AudioState.musicTitle = "No tracks"
            return
        }
        val idx = p.currentMediaItemIndex.coerceIn(0, tracks.lastIndex)
        AudioState.musicIndex = idx
        AudioState.musicTitle = tracks[idx].title
    }

    fun setPlaylist(list: List<PlaylistTrack>, autoPrepare: Boolean = true) = runMain {
        tracks = list
        AudioState.musicCount = list.size
        if (list.isEmpty()) {
            player?.stop()
            player?.clearMediaItems()
            AudioState.musicBuffer.clear()
            AudioState.musicPlaying = false
            syncMetadata()
            onStateChanged()
            return@runMain
        }
        if (!autoPrepare && player == null) {
            AudioState.musicIndex = 0
            AudioState.musicTitle = list.first().title
            onStateChanged()
            return@runMain
        }
        val p = ensurePlayer()
        val wasPlaying = p.isPlaying
        val items = list.map { t ->
            MediaItem.Builder().setUri(Uri.parse(t.uri)).setMediaId(t.uri).build()
        }
        p.setMediaItems(items, 0, 0L)
        p.prepare()
        if (wasPlaying) p.play()
        syncMetadata()
        onStateChanged()
    }

    fun play() = runMain {
        if (tracks.isEmpty()) return@runMain
        val p = ensurePlayer()
        if (p.mediaItemCount == 0) {
            p.setMediaItems(tracks.map { MediaItem.fromUri(Uri.parse(it.uri)) }, 0, 0L)
        }
        if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) p.prepare()
        p.play()
        syncMetadata()
        onStateChanged()
    }

    fun pause() = runMain {
        player?.pause()
        AudioState.musicBuffer.clear()
        AudioState.musicPlaying = false
        onStateChanged()
    }

    fun togglePlayPause() = runMain {
        if (player?.isPlaying == true) pause() else play()
    }

    fun next() = runMain {
        val p = player ?: return@runMain
        if (p.mediaItemCount > 0) {
            p.seekToNextMediaItem()
            if (p.playbackState == Player.STATE_IDLE) p.prepare()
            syncMetadata()
            onStateChanged()
        }
    }

    fun prev() = runMain {
        val p = player ?: return@runMain
        if (p.mediaItemCount > 0) {
            p.seekToPreviousMediaItem()
            if (p.playbackState == Player.STATE_IDLE) p.prepare()
            syncMetadata()
            onStateChanged()
        }
    }

    fun playIndex(index: Int) = runMain {
        if (index !in tracks.indices) return@runMain
        val p = ensurePlayer()
        if (p.mediaItemCount != tracks.size) {
            p.setMediaItems(tracks.map { MediaItem.fromUri(Uri.parse(it.uri)) }, index, 0L)
        } else {
            p.seekTo(index, 0L)
        }
        p.prepare()
        p.play()
        syncMetadata()
        onStateChanged()
    }

    fun setLoop(enabled: Boolean) = runMain {
        loopEnabled = enabled
        player?.repeatMode = if (enabled) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
    }

    fun setShuffle(enabled: Boolean) = runMain {
        shuffleEnabled = enabled
        player?.shuffleModeEnabled = enabled
    }

    fun currentPositionMs(): Long = player?.currentPosition?.coerceAtLeast(0L) ?: AudioState.musicPositionMs

    private fun effectiveSpeakerVol(): Float {
        if (AudioState.muted || AudioState.jblBridgeMuteTablet) return 0f
        return if (duckedForMedia) AudioState.musicSpeakerVol * 0.12f else AudioState.musicSpeakerVol
    }

    fun setSpeakerVolume(vol: Float) = runMain {
        val v = vol.coerceIn(0f, 1f)
        AudioState.musicSpeakerVol = v
        AudioState.musicRev++
        player?.volume = effectiveSpeakerVol()
    }

    fun setDuckedForMedia(duck: Boolean) = runMain {
        duckedForMedia = duck
        fadeSpeakerTo(effectiveSpeakerVol(), 350L)
    }

    private fun fadeSpeakerTo(target: Float, durationMs: Long) {
        val p = player ?: return
        fadeRunnable?.let { main.removeCallbacks(it) }
        val start = p.volume
        val steps = 10
        var step = 0
        val r = object : Runnable {
            override fun run() {
                step++
                val frac = (step.toFloat() / steps).coerceIn(0f, 1f)
                p.volume = start + (target - start) * frac
                if (step < steps) main.postDelayed(this, durationMs / steps)
            }
        }
        fadeRunnable = r
        main.post(r)
    }

    fun refreshMute() = runMain {
        player?.volume = effectiveSpeakerVol()
        AudioState.musicRev++
    }

    fun release() = runMain {
        fadeRunnable?.let { main.removeCallbacks(it) }
        fadeRunnable = null
        stopPreview()
        player?.release()
        player = null
        AudioState.musicBuffer.clear()
        AudioState.musicPlaying = false
    }

    /** Private local song preview on the tablet speaker — NEVER enters the live broadcast stream! */
    fun previewTrack(uriStr: String) = runMain {
        if (previewingUri == uriStr && previewPlayer?.isPlaying == true) {
            stopPreview(); return@runMain
        }
        stopPreview()
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val pp = ExoPlayer.Builder(context)
            .setAudioAttributes(attrs, false)
            .build()
        pp.volume = 0.85f
        pp.setMediaItem(MediaItem.fromUri(Uri.parse(uriStr)))
        pp.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) stopPreview()
            }
            override fun onPlayerError(error: PlaybackException) {
                AppLog.w("MusicPreview", "Unreadable preview: ${error.message}")
                stopPreview()
            }
        })
        pp.prepare()
        pp.play()
        previewPlayer = pp
        previewingUri = uriStr
        onStateChanged()
    }

    fun stopPreview() = runMain {
        previewPlayer?.stop()
        previewPlayer?.release()
        previewPlayer = null
        if (previewingUri.isNotEmpty()) {
            previewingUri = ""
            onStateChanged()
        }
    }
}

/**
 * Continuous studio audio mixer for RootEncoder.
 * Uses tablet MIC as a reliable 48 kHz stereo master clock (never triggers Bluetooth SCO/HFP,
 * keeping the JBL PartyBox on high-quality Bluetooth A2DP stereo).
 *
 * Mixes per-block (zero boxing / zero GC):
 * 1. iPhone / AirPods voice (up to 400% boost)
 * 2. Tablet room mic (for blending JBL / distant students or emergency failover)
 * 3. Music playlist digital feed (with optional 0–500 ms delay sync)
 * 4. Intro / Outro MP4 audio track (automatically prioritized during video scenes)
 *
 * DSP: 80 Hz high-pass rumble filter, smooth Auto Gain Control (AGC),
 * smooth Auto-Ducking of music under instructor speech, click-free mute ramp, and soft limiter.
 */
class StudioMixer : AudioSource() {
    // Use MIC (not VOICE_COMMUNICATION) so JBL PartyBox stays on A2DP stereo!
    private val mic = MicrophoneSource(MediaRecorder.AudioSource.MIC)
    private val delayLine = StereoDelayLine(24_000) // 500 ms @ 48 kHz
    private val delayOut = FloatArray(2)

    private var phoneL = FloatArray(2048)
    private var phoneR = FloatArray(2048)
    private var musicL = FloatArray(2048)
    private var musicR = FloatArray(2048)
    private var mediaL = FloatArray(2048)
    private var mediaR = FloatArray(2048)

    // Simple 1-pole high-pass (~80 Hz @ 48 kHz) state per channel
    private var hpPrevInL = 0f
    private var hpPrevOutL = 0f
    private var hpPrevInR = 0f
    private var hpPrevOutR = 0f

    // Smooth gain followers
    private var agcGain = 1f
    private var duckGain = 1f
    private var muteRamp = 1f

    override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean): Boolean {
        // Keep hardware AEC/NS off for natural room/JBL pickup; software DSP handles rumble & levels cleanly.
        return mic.init(sampleRate, isStereo, false, false)
    }

    override fun start(getMicrophoneData: GetMicrophoneData) {
        this.getMicrophoneData = getMicrophoneData
        delayLine.clear()
        mic.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) {
                processFrame(frame)
                this@StudioMixer.getMicrophoneData?.inputPCMData(frame)
            }
        })
    }

    private fun ensureScratch(frames: Int) {
        if (phoneL.size < frames) {
            phoneL = FloatArray(frames)
            phoneR = FloatArray(frames)
            musicL = FloatArray(frames)
            musicR = FloatArray(frames)
            mediaL = FloatArray(frames)
            mediaR = FloatArray(frames)
        }
    }

    private fun processFrame(frame: Frame) {
        val totalFrames = frame.size / 4 // 16-bit stereo = 4 bytes per frame
        if (totalFrames <= 0) return
        ensureScratch(totalFrames)

        AudioState.phoneBuffer.readFrames(phoneL, phoneR, totalFrames)
        AudioState.musicBuffer.readFrames(musicL, musicR, totalFrames)
        val mediaRead = if (AudioState.mediaAudioPriority) {
            AudioState.mediaBuffer.readFrames(mediaL, mediaR, totalFrames)
        } else {
            0
        }

        val phoneGain = AudioState.phoneVol
        val micGain = AudioState.micVol
        val musicGain = AudioState.musicStreamVol
        val useAgc = AudioState.agcEnabled
        val useDuck = AudioState.duckEnabled
        val useHp = AudioState.highPassEnabled
        val delayFrames = (AudioState.musicDelayMs.coerceIn(0, 500) * 48)
        val targetMute = if (AudioState.muted) 0f else 1f
        val inMediaScene = AudioState.mediaAudioPriority && mediaRead > 0

        val buf = frame.buffer
        var offset = frame.offset
        var voiceSumSq = 0.0
        var micPeak = 0f
        var phonePeak = 0f
        var musicPeak = 0f
        var masterPeak = 0f

        for (i in 0 until totalFrames) {
            val rawMicL = ((buf[offset].toInt() and 0xFF) or (buf[offset + 1].toInt() shl 8)).toShort().toFloat()
            val rawMicR = ((buf[offset + 2].toInt() and 0xFF) or (buf[offset + 3].toInt() shl 8)).toShort().toFloat()

            // Smooth mute ramp (~20ms) to avoid clicks/pops
            muteRamp += (targetMute - muteRamp) * 0.002f

            var pL = phoneL[i] * phoneGain
            var pR = phoneR[i] * phoneGain
            val mL = rawMicL * micGain
            val mR = rawMicR * micGain

            val pMag = max(abs(pL), abs(pR))
            if (pMag > phonePeak) phonePeak = pMag
            val mMag = max(abs(mL), abs(mR))
            if (mMag > micPeak) micPeak = mMag

            var vL = pL + mL
            var vR = pR + mR

            // Optional 80 Hz 1-pole high-pass filter (alpha ≈ 0.9896 at 48 kHz)
            if (useHp) {
                val outL = 0.9896f * (hpPrevOutL + vL - hpPrevInL)
                hpPrevInL = vL; hpPrevOutL = outL; vL = outL
                val outR = 0.9896f * (hpPrevOutR + vR - hpPrevInR)
                hpPrevInR = vR; hpPrevOutR = outR; vR = outR
            }

            voiceSumSq += (vL * vL + vR * vR) * 0.5

            // Smooth music delay compensation
            delayLine.process(musicL[i], musicR[i], delayFrames, delayOut)
            val dMusicL = delayOut[0]
            val dMusicR = delayOut[1]
            val muMag = max(abs(dMusicL), abs(dMusicR)) * musicGain
            if (muMag > musicPeak) musicPeak = muMag

            val outL: Float
            val outR: Float
            if (inMediaScene) {
                // Intro/Outro MP4 audio plays crisp & clean; background music ducks softly underneath
                outL = (mediaL[i] + dMusicL * musicGain * 0.12f) * muteRamp
                outR = (mediaR[i] + dMusicR * musicGain * 0.12f) * muteRamp
            } else {
                val effectiveVoiceL = vL * agcGain
                val effectiveVoiceR = vR * agcGain
                val effectiveMusic = musicGain * duckGain
                outL = (effectiveVoiceL + dMusicL * effectiveMusic) * muteRamp
                outR = (effectiveVoiceR + dMusicR * effectiveMusic) * muteRamp
            }

            // Soft knee limiter prevents digital harsh clipping even at 400% vocal boost or loud JBL bass
            val limL = softLimit(outL)
            val limR = softLimit(outR)
            val masterMag = max(abs(limL), abs(limR))
            if (masterMag > masterPeak) masterPeak = masterMag

            val sL = limL.toInt().coerceIn(-32768, 32767)
            val sR = limR.toInt().coerceIn(-32768, 32767)
            buf[offset] = sL.toByte()
            buf[offset + 1] = (sL shr 8).toByte()
            buf[offset + 2] = sR.toByte()
            buf[offset + 3] = (sR shr 8).toByte()
            offset += 4
        }

        // Block-rate AGC and Auto-Ducking envelope updates
        val voiceRms = sqrt(voiceSumSq / totalFrames).toFloat() / 32767f
        val targetAgc = if (useAgc && !inMediaScene && voiceRms > 0.015f) {
            (0.20f / voiceRms).coerceIn(0.65f, 2.8f)
        } else {
            1f
        }
        val agcRate = if (targetAgc < agcGain) 0.25f else 0.03f
        agcGain += (targetAgc - agcGain) * agcRate

        val speaking = voiceRms * agcGain > 0.045f
        val targetDuck = if (useDuck && speaking && !inMediaScene) 0.30f else 1f
        val duckRate = if (targetDuck < duckGain) 0.35f else 0.06f
        duckGain += (targetDuck - duckGain) * duckRate

        // Smooth VU telemetry
        AudioState.phoneLevel = max((phonePeak / 32767f).coerceIn(0f, 1f), AudioState.phoneLevel * 0.75f)
        AudioState.micLevel = max((micPeak / 32767f).coerceIn(0f, 1f), AudioState.micLevel * 0.75f)
        AudioState.musicLevel = max((musicPeak / 32767f).coerceIn(0f, 1f), AudioState.musicLevel * 0.75f)
        AudioState.masterLevel = max((masterPeak / 32767f).coerceIn(0f, 1f), AudioState.masterLevel * 0.75f)
        AudioState.duckGain = duckGain
        AudioState.agcGain = agcGain
    }

    private fun softLimit(sample: Float): Float {
        val knee = 26000f
        val absVal = abs(sample)
        if (absVal <= knee) return sample
        val sign = if (sample >= 0f) 1f else -1f
        val over = (absVal - knee) / (32767f - knee)
        return sign * (knee + (32767f - knee) * tanh(over.toDouble()).toFloat())
    }

    override fun stop() {
        getMicrophoneData = null
        mic.stop()
    }

    override fun isRunning(): Boolean = mic.isRunning()

    override fun release() {
        mic.release()
    }
}
