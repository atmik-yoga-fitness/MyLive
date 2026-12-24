package com.mylive

import android.content.Context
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
class PhoneSource(private val context: Context, private val url: String) : VideoSource() {
    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    override fun create(width: Int, height: Int, fps: Int, rotation: Int) = true
    override fun start(surfaceTexture: SurfaceTexture) {
        this.surfaceTexture = surfaceTexture
        val out = Surface(surfaceTexture); surface = out
        player = ExoPlayer.Builder(context).build().apply {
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
    override fun getOrientationConfig() = OrientationConfig(forced = OrientationForced.LANDSCAPE)
}

object Levels { @Volatile var voice = 1f; @Volatile var music = 0.3f; @Volatile var muted = false }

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
                synchronized(queue) {
                    var i = frame.offset
                    while (i + 1 < frame.offset + frame.size) {
                        val v = ((frame.buffer[i].toInt() and 255) or (frame.buffer[i + 1].toInt() shl 8)).toShort()
                        val mixed = (v * voice + (queue.poll() ?: 0) * Levels.music).toInt().coerceIn(-32768, 32767)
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
