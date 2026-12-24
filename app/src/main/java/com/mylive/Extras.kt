package com.mylive

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.common.audio.AudioProcessor
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.OrientationConfig
import com.pedro.encoder.input.sources.OrientationForced
import com.pedro.encoder.input.sources.audio.AudioFileSource
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.VideoSource

/** iPhone picture, received over the home Wi-Fi. Its sound is not used. */
class PhoneSource(private val context: Context, private val url: String, private val vertical: Boolean) : VideoSource() {
    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    override fun create(width: Int, height: Int, fps: Int, rotation: Int) = true
    override fun start(surfaceTexture: SurfaceTexture) {
        this.surfaceTexture = surfaceTexture
        val out = Surface(surfaceTexture); surface = out
        player = ExoPlayer.Builder(context, PhoneSound.renderers(context)).build().apply {
            setVideoSurface(out); volume = 0f
            setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).createMediaSource(MediaItem.fromUri(url)))
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = retry()
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) retry() }
            })
            prepare(); play()
        }
    }
    private fun retry() {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ player?.run { seekToDefaultPosition(); prepare() } }, 3000)
    }
    override fun stop() { player?.release(); player = null; surface?.release(); surface = null }
    override fun release() = stop()
    override fun isRunning() = player != null
    override fun getOrientationConfig() = OrientationConfig(forced = if (vertical) OrientationForced.PORTRAIT else OrientationForced.LANDSCAPE)
}

/** Copies the iPhone's sound (48 kHz stereo) into a queue for the live stream. */
object PhoneSound : TeeAudioProcessor.AudioBufferSink {
    val queue = java.util.ArrayDeque<Short>()
    private var rate = 48000
    private var channels = 2
    private var pos = 0.0
    private var lastL: Short = 0
    private var lastR: Short = 0
    @Volatile var heard = 0L
    fun renderers(context: Context) = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf<AudioProcessor>(TeeAudioProcessor(PhoneSound))).build()
    }
    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        rate = sampleRateHz; channels = channelCount; pos = 0.0
        synchronized(queue) { queue.clear() }
    }
    override fun handleBuffer(buffer: ByteBuffer) {
        val data = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val step = rate / 48000.0
        synchronized(queue) {
            for (f in 0 until data.remaining() / channels) {
                val l = data.get(f * channels)
                if (l > 1500 || l < -1500) heard = android.os.SystemClock.elapsedRealtime()
                val r = if (channels > 1) data.get(f * channels + 1) else l
                while (pos < 1.0) {
                    queue.add((lastL + (l - lastL) * pos).toInt().toShort())
                    queue.add((lastR + (r - lastR) * pos).toInt().toShort())
                    pos += step
                }
                pos -= 1.0; lastL = l; lastR = r
            }
            while (queue.size > 96000) { queue.poll(); queue.poll() }
        }
    }
}

object Levels { @Volatile var phone = 1f; @Volatile var voice = 1f; @Volatile var music = 0.3f; @Volatile var muted = false }

/** Microphone plus a looping song. The song also plays on the tablet's speaker output. */
class Mixer(context: Context, song: Uri?) : AudioSource() {
    private val mic = MicrophoneSource()
    private val music = song?.let { AudioFileSource(context, it, true) }
    private val queue = java.util.ArrayDeque<Short>()

    override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean): Boolean {
        music?.init(sampleRate, isStereo, echoCanceler, noiseSuppressor)
        return mic.init(sampleRate, isStereo, echoCanceler, true)
    }

    override fun start(getMicrophoneData: GetMicrophoneData) {
        this.getMicrophoneData = getMicrophoneData
        music?.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) = synchronized(queue) {
                var i = frame.offset
                while (i + 1 < frame.offset + frame.size) {
                    queue.add(((frame.buffer[i].toInt() and 255) or (frame.buffer[i + 1].toInt() shl 8)).toShort()); i += 2
                }
                while (queue.size > 48000) queue.poll() // never more than half a second behind
            }
        })
        music?.playAudioDevice()
        mic.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) {
                val voice = if (Levels.muted) 0f else Levels.voice
                val phone = if (Levels.muted) 0f else Levels.phone
                val song = if (Levels.muted) 0f else Levels.music
                synchronized(queue) {
                    var i = frame.offset
                    while (i + 1 < frame.offset + frame.size) {
                        val v = ((frame.buffer[i].toInt() and 255) or (frame.buffer[i + 1].toInt() shl 8)).toShort()
                        val mixed = (v * voice + (queue.poll() ?: 0) * song + (synchronized(PhoneSound.queue) { PhoneSound.queue.poll() } ?: 0) * phone).toInt().coerceIn(-32768, 32767)
                        frame.buffer[i] = mixed.toByte(); frame.buffer[i + 1] = (mixed shr 8).toByte(); i += 2
                    }
                }
                this@Mixer.getMicrophoneData?.inputPCMData(frame)
            }
        })
    }

    override fun stop() { getMicrophoneData = null; mic.stop(); music?.stop() }
    override fun isRunning() = mic.isRunning()
    override fun release() { mic.release(); music?.release() }
}
