package com.mylive

import android.os.SystemClock
import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Lock-safe, zero-allocation primitive stereo 48 kHz PCM ring buffer with linear resampling.
 * Supports 16-bit PCM and 32-bit float PCM from any sample rate and channel count (including
 * AirPods Bluetooth HFP 16 kHz mono and 44.1 kHz MP3 music).
 */
class StereoPcmRingBuffer(private val capacityFrames: Int = 48_000, private val soundThreshold: Int = 220) {
    private val left = ShortArray(capacityFrames)
    private val right = ShortArray(capacityFrames)
    private var writePos = 0
    private var readPos = 0
    private var sizeFrames = 0

    private var srcRate = 48_000
    private var srcChannels = 2
    private var srcEncoding = C.ENCODING_PCM_16BIT
    private var pos = 0.0
    private var lastL = 0f
    private var lastR = 0f

    @Volatile var peakLevel = 0f
        private set
    @Volatile var rmsLevel = 0f
        private set
    @Volatile var lastSoundMs = 0L
        private set
    @Volatile var lastWriteMs = 0L
        private set

    fun configure(sampleRateHz: Int, channelCount: Int, encoding: Int, clearBuffer: Boolean = true) {
        synchronized(this) {
            srcRate = if (sampleRateHz > 0) sampleRateHz else 48_000
            srcChannels = if (channelCount > 0) channelCount else 1
            srcEncoding = encoding
            pos = 0.0
            lastL = 0f
            lastR = 0f
            if (clearBuffer) {
                readPos = 0
                writePos = 0
                sizeFrames = 0
            }
        }
    }

    fun clear() {
        synchronized(this) {
            readPos = 0
            writePos = 0
            sizeFrames = 0
            pos = 0.0
            lastL = 0f
            lastR = 0f
            peakLevel = 0f
            rmsLevel = 0f
        }
    }

    fun availableFrames(): Int = synchronized(this) { sizeFrames }

    fun writeBuffer(buffer: ByteBuffer) {
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        if (!dup.hasRemaining()) return
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            val ch = srcChannels
            val rate = srcRate
            if (ch <= 0 || rate <= 0) return
            val step = rate.toDouble() / 48_000.0
            val isFloat = srcEncoding == C.ENCODING_PCM_FLOAT
            val bytesPerSample = if (isFloat) 4 else 2
            val frameCount = dup.remaining() / (bytesPerSample * ch)
            if (frameCount <= 0) return

            var peak = 0f
            var sumSq = 0.0
            var written = 0

            for (f in 0 until frameCount) {
                val l: Float
                val r: Float
                if (isFloat) {
                    l = (dup.float.coerceIn(-1f, 1f)) * 32767f
                    r = if (ch > 1) (dup.float.coerceIn(-1f, 1f)) * 32767f else l
                    for (skip in 2 until ch) dup.float
                } else {
                    l = dup.short.toFloat()
                    r = if (ch > 1) dup.short.toFloat() else l
                    for (skip in 2 until ch) dup.short
                }

                val mag = max(abs(l), abs(r))
                if (mag > peak) peak = mag
                sumSq += (l * l + r * r) * 0.5

                while (pos < 1.0) {
                    val outL = (lastL + (l - lastL) * pos.toFloat()).toInt().coerceIn(-32768, 32767).toShort()
                    val outR = (lastR + (r - lastR) * pos.toFloat()).toInt().coerceIn(-32768, 32767).toShort()
                    if (sizeFrames >= capacityFrames) {
                        readPos = (readPos + 1) % capacityFrames
                        sizeFrames--
                    }
                    left[writePos] = outL
                    right[writePos] = outR
                    writePos = (writePos + 1) % capacityFrames
                    sizeFrames++
                    written++
                    pos += step
                }
                pos -= 1.0
                lastL = l
                lastR = r
            }

            if (written > 0) {
                lastWriteMs = now
                if (peak > soundThreshold) lastSoundMs = now
                val normPeak = (peak / 32767f).coerceIn(0f, 1f)
                val normRms = (sqrt(sumSq / frameCount) / 32767.0).toFloat().coerceIn(0f, 1f)
                peakLevel = max(normPeak, peakLevel * 0.72f)
                rmsLevel = rmsLevel * 0.55f + normRms * 0.45f
            }
        }
    }

    /**
     * Batch-reads up to [count] stereo frames into caller-provided primitive arrays.
     * Remaining frames (if underflowed) are zero-filled so output stays click-free.
     */
    fun readFrames(outL: FloatArray, outR: FloatArray, count: Int): Int {
        synchronized(this) {
            val n = minOf(count, sizeFrames)
            var i = 0
            while (i < n) {
                outL[i] = left[readPos].toFloat()
                outR[i] = right[readPos].toFloat()
                readPos = (readPos + 1) % capacityFrames
                i++
            }
            sizeFrames -= n
            while (i < count) {
                outL[i] = 0f
                outR[i] = 0f
                i++
            }
            if (n == 0) {
                peakLevel *= 0.8f
                rmsLevel *= 0.8f
            }
            return n
        }
    }
}

/** Simple primitive stereo delay line (up to 500 ms at 48 kHz) for lip/beat-sync compensation. */
class StereoDelayLine(private val maxFrames: Int = 24_000) {
    private val bufL = FloatArray(maxFrames)
    private val bufR = FloatArray(maxFrames)
    private var idx = 0

    fun clear() {
        bufL.fill(0f)
        bufR.fill(0f)
        idx = 0
    }

    fun process(inL: Float, inR: Float, delayFrames: Int, out: FloatArray) {
        val d = delayFrames.coerceIn(0, maxFrames - 1)
        bufL[idx] = inL
        bufR[idx] = inR
        if (d == 0) {
            out[0] = inL
            out[1] = inR
        } else {
            var r = idx - d
            if (r < 0) r += maxFrames
            out[0] = bufL[r]
            out[1] = bufR[r]
        }
        idx++
        if (idx >= maxFrames) idx = 0
    }
}
