package com.mylive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.media.Image
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class FaceStrictness(val id: String, val label: String, val minCosine: Float) {
    BALANCED("balanced", "Balanced (0.64)", 0.64f),
    STRICT("strict", "Strict (0.72)", 0.72f),
    ULTRA("ultra", "Ultra Tight (0.80)", 0.80f);

    companion object {
        fun fromId(id: String?): FaceStrictness =
            entries.firstOrNull { it.id == id } ?: STRICT
    }
}

data class FaceProfile(
    val id: String,
    val name: String,
    val embeddings: List<FloatArray>,
    val createdAt: Long
)

data class FaceMatchResult(
    val profile: FaceProfile?,
    val score: Float,
    val matched: Boolean
)

data class FaceQuality(
    val ok: Boolean,
    val message: String,
    val avgLuma: Float,
    val sharpness: Float
)

data class FaceSaveResult(
    val ok: Boolean,
    val error: String = ""
)

/**
 * Hardware-keystore encrypted storage & math helpers for multi-face recognition (max 3 people).
 * Stores ONLY 192-d mathematical embeddings encrypted with AES-256-GCM inside AndroidKeyStore —
 * zero raw photos are ever written to disk or uploaded anywhere!
 */
object FaceSecurity {
    const val MAX_FACES = 3
    const val SAMPLES_PER_FACE = 5
    const val EMBEDDING_DIM = 192
    private const val STORE_FILE = "face_templates.enc"
    private const val KEY_ALIAS = "mylive_face_templates_v1"
    private const val PREF_STRICTNESS = "faceStrictness"
    private const val PREF_CAM_ROT = "faceCamRotOverride"

    fun strictness(prefs: Prefs): FaceStrictness =
        FaceStrictness.fromId(prefs.str(PREF_STRICTNESS, FaceStrictness.STRICT.id))

    fun setStrictness(prefs: Prefs, value: FaceStrictness) {
        prefs.putStr(PREF_STRICTNESS, value.id)
    }

    /** Saved working camera rotation (-1 = auto from sensorOrientation + displayRotation). */
    fun savedCameraRotation(prefs: Prefs): Int = prefs.int(PREF_CAM_ROT, -1)

    fun saveCameraRotation(prefs: Prefs, rotDeg: Int) {
        prefs.putInt(PREF_CAM_ROT, ((rotDeg % 360) + 360) % 360)
    }

    @Synchronized
    fun listProfiles(context: Context): List<FaceProfile> {
        val file = File(context.filesDir, STORE_FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            val raw = decryptBytes(file.readBytes())
            val arr = JSONArray(String(raw, Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val embsJson = obj.getJSONArray("embs")
                    val embs = mutableListOf<FloatArray>()
                    for (j in 0 until embsJson.length()) {
                        val fArr = embsJson.getJSONArray(j)
                        if (fArr.length() == EMBEDDING_DIM) {
                            val vec = FloatArray(EMBEDDING_DIM) { k -> fArr.getDouble(k).toFloat() }
                            embs.add(l2Normalize(vec))
                        }
                    }
                    if (embs.isNotEmpty()) {
                        add(
                            FaceProfile(
                                id = obj.getString("id"),
                                name = obj.getString("name"),
                                embeddings = embs,
                                createdAt = obj.optLong("at", 0L)
                            )
                        )
                    }
                }
            }
        }.onFailure { AppLog.e("Face", "Failed reading face store", it) }.getOrDefault(emptyList())
    }

    @Synchronized
    fun enrolledCount(context: Context): Int = listProfiles(context).size

    /**
     * Saves a new face profile OR replaces an existing one if `replaceId` is provided.
     * Always returns an explicit error message on failure so nothing ever fails silently!
     */
    @Synchronized
    fun addOrReplaceProfile(
        context: Context,
        name: String,
        embeddings: List<FloatArray>,
        replaceId: String? = null
    ): FaceSaveResult {
        if (embeddings.isEmpty()) return FaceSaveResult(false, "No face scans captured.")
        val cleanName = name.trim().ifEmpty { "Face" }.take(24)
        val current = listProfiles(context).toMutableList()
        val normalized = embeddings.map { l2Normalize(it) }

        if (!replaceId.isNullOrEmpty()) {
            val idx = current.indexOfFirst { it.id == replaceId }
            if (idx >= 0) {
                current[idx] = current[idx].copy(
                    name = cleanName,
                    embeddings = normalized,
                    createdAt = System.currentTimeMillis()
                )
                return saveProfiles(context, current)
            }
        }
        if (current.size >= MAX_FACES) {
            return FaceSaveResult(false, "Maximum $MAX_FACES faces already saved. Remove or re-scan a slot.")
        }
        current.add(
            FaceProfile(
                id = UUID.randomUUID().toString(),
                name = cleanName,
                embeddings = normalized,
                createdAt = System.currentTimeMillis()
            )
        )
        return saveProfiles(context, current)
    }

    @Synchronized
    fun removeProfile(context: Context, id: String): Boolean {
        val current = listProfiles(context).filterNot { it.id == id }
        return if (current.isEmpty()) {
            val file = File(context.filesDir, STORE_FILE)
            !file.exists() || file.delete()
        } else {
            saveProfiles(context, current).ok
        }
    }

    private fun saveProfiles(context: Context, profiles: List<FaceProfile>): FaceSaveResult {
        return try {
            val arr = JSONArray()
            profiles.forEach { p ->
                val embsJson = JSONArray()
                p.embeddings.forEach { vec ->
                    val fArr = JSONArray()
                    vec.forEach { fArr.put(it.toDouble()) }
                    embsJson.put(fArr)
                }
                arr.put(JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("at", p.createdAt)
                    put("embs", embsJson)
                })
            }
            val encrypted = encryptBytes(arr.toString().toByteArray(Charsets.UTF_8))
            val target = File(context.filesDir, STORE_FILE)
            val tmp = File(context.filesDir, "$STORE_FILE.tmp")
            tmp.writeBytes(encrypted)
            if (!tmp.renameTo(target)) {
                target.writeBytes(encrypted)
                tmp.delete()
            }
            FaceSaveResult(true)
        } catch (e: Exception) {
            AppLog.e("Face", "Failed saving face store", e)
            FaceSaveResult(false, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    private fun encryptBytes(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        return ByteArray(1 + iv.size + ct.size).apply {
            this[0] = iv.size.toByte()
            System.arraycopy(iv, 0, this, 1, iv.size)
            System.arraycopy(ct, 0, this, 1 + iv.size, ct.size)
        }
    }

    private fun decryptBytes(blob: ByteArray): ByteArray {
        require(blob.size > 14) { "Invalid encrypted store" }
        val ivLen = blob[0].toInt() and 0xFF
        val iv = blob.copyOfRange(1, 1 + ivLen)
        val ct = blob.copyOfRange(1 + ivLen, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }

    fun l2Normalize(vec: FloatArray): FloatArray {
        var sum = 0.0
        for (v in vec) sum += (v * v).toDouble()
        val norm = sqrt(sum).toFloat()
        if (norm <= 1e-6f) return vec.copyOf()
        return FloatArray(vec.size) { vec[it] / norm }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        val n = min(a.size, b.size)
        for (i in 0 until n) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        if (denom <= 1e-8) return 0f
        return (dot / denom).toFloat()
    }

    fun matchEmbedding(
        liveRaw: FloatArray,
        profiles: List<FaceProfile>,
        minCosine: Float
    ): FaceMatchResult {
        if (profiles.isEmpty()) return FaceMatchResult(null, 0f, false)
        val live = l2Normalize(liveRaw)
        var bestProfile: FaceProfile? = null
        var bestScore = -1f
        profiles.forEach { p ->
            val centroid = FloatArray(EMBEDDING_DIM)
            p.embeddings.forEach { e -> for (i in 0 until EMBEDDING_DIM) centroid[i] += e[i] }
            val centroidNorm = l2Normalize(centroid)
            val centroidSim = cosineSimilarity(live, centroidNorm)
            val sims = p.embeddings.map { cosineSimilarity(live, it) }.sortedDescending()
            val top2Avg = if (sims.size >= 2) (sims[0] + sims[1]) / 2f else sims.first()
            val score = max(centroidSim, top2Avg)
            if (score > bestScore) {
                bestScore = score
                bestProfile = p
            }
        }
        return FaceMatchResult(bestProfile, bestScore, bestProfile != null && bestScore >= minCosine)
    }

    /** Exact MobileFaceNet distortion-free square crop padded with 15% breathing room. */
    fun extractCenteredSquareFace(source: Bitmap, box: Rect): Bitmap {
        val side = (max(box.width(), box.height()) * 1.15f).toInt().coerceAtLeast(32)
        val left = box.centerX() - side / 2
        val top = box.centerY() - side / 2
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        out.eraseColor(0xFF1E1B16.toInt())
        val canvas = Canvas(out)
        val srcLeft = left.coerceIn(0, source.width)
        val srcTop = top.coerceIn(0, source.height)
        val srcRight = (left + side).coerceIn(0, source.width)
        val srcBottom = (top + side).coerceIn(0, source.height)
        if (srcRight > srcLeft && srcBottom > srcTop) {
            val srcRect = Rect(srcLeft, srcTop, srcRight, srcBottom)
            val dstRect = Rect(srcLeft - left, srcTop - top, srcRight - left, srcBottom - top)
            canvas.drawBitmap(source, srcRect, dstRect, null)
        }
        return out
    }

    /** Rejects pitch-dark frames, pure screen glare, and ultra-blurry/flat spoof photos. */
    fun assessQuality(faceCrop: Bitmap): FaceQuality {
        val scaled = Bitmap.createScaledBitmap(faceCrop, 48, 48, true)
        val px = IntArray(48 * 48)
        scaled.getPixels(px, 0, 48, 0, 0, 48, 48)
        if (scaled !== faceCrop) scaled.recycle()

        var sumLuma = 0.0
        var sumGrad = 0.0
        var count = 0
        val luma = FloatArray(48 * 48)
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val y = 0.299f * r + 0.587f * g + 0.114f * b
            luma[i] = y
            sumLuma += y
        }
        val avg = (sumLuma / px.size).toFloat()
        for (y in 1 until 47) {
            for (x in 1 until 47) {
                val idx = y * 48 + x
                val gx = abs(luma[idx + 1] - luma[idx - 1])
                val gy = abs(luma[idx + 48] - luma[idx - 48])
                sumGrad += (gx + gy)
                count++
            }
        }
        val sharp = (sumGrad / count.coerceAtLeast(1)).toFloat()
        return when {
            avg < 28f -> FaceQuality(false, "Too dark — face a light source.", avg, sharp)
            avg > 240f -> FaceQuality(false, "Too bright / glare — step away from bright backlight.", avg, sharp)
            sharp < 4.2f -> FaceQuality(false, "Too blurry — hold still and move slightly closer.", avg, sharp)
            else -> FaceQuality(true, "Good", avg, sharp)
        }
    }

    fun thumbLuma(bitmap: Bitmap): FloatArray {
        val t = Bitmap.createScaledBitmap(bitmap, 16, 16, false)
        val px = IntArray(256)
        t.getPixels(px, 0, 16, 0, 0, 16, 16)
        if (t !== bitmap) t.recycle()
        return FloatArray(256) { i ->
            val c = px[i]
            0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)
        }
    }

    fun meanAbsDiff(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var sum = 0f
        for (i in a.indices) sum += abs(a[i] - b[i])
        return sum / a.size
    }

    /**
     * Bounds-safe, stride-safe YUV_420_888 -> upright mirrored ARGB Bitmap!
     * Uses buffer.duplicate() + index clamping so MediaTek / Qualcomm HALs never throw
     * IndexOutOfBoundsException on the final UV byte.
     */
    fun yuvToMirroredUprightBitmap(image: Image, rotationDeg: Int): Bitmap {
        val srcW = image.width
        val srcH = image.height
        val step = if (max(srcW, srcH) > 720) 2 else 1
        val w = srcW / step
        val h = srcH / step

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer.duplicate()
        val uBuf = uPlane.buffer.duplicate()
        val vBuf = vPlane.buffer.duplicate()
        val yLimit = (yBuf.limit() - 1).coerceAtLeast(0)
        val uLimit = (uBuf.limit() - 1).coerceAtLeast(0)
        val vLimit = (vBuf.limit() - 1).coerceAtLeast(0)
        val yRow = yPlane.rowStride
        val yPix = yPlane.pixelStride
        val uRow = uPlane.rowStride
        val uPix = uPlane.pixelStride
        val vRow = vPlane.rowStride
        val vPix = vPlane.pixelStride

        val pixels = IntArray(w * h)
        var outIdx = 0
        for (row in 0 until h) {
            val sy = row * step
            val cy = sy / 2
            val yBase = sy * yRow
            val uBase = cy * uRow
            val vBase = cy * vRow
            for (col in 0 until w) {
                val sx = col * step
                val cx = sx / 2
                val yIdx = (yBase + sx * yPix).coerceIn(0, yLimit)
                val uIdx = (uBase + cx * uPix).coerceIn(0, uLimit)
                val vIdx = (vBase + cx * vPix).coerceIn(0, vLimit)
                val yVal = yBuf.get(yIdx).toInt() and 0xFF
                val uVal = (uBuf.get(uIdx).toInt() and 0xFF) - 128
                val vVal = (vBuf.get(vIdx).toInt() and 0xFF) - 128
                val r = (yVal + 1.370705f * vVal).toInt().coerceIn(0, 255)
                val g = (yVal - 0.337633f * uVal - 0.698001f * vVal).toInt().coerceIn(0, 255)
                val b = (yVal + 1.732446f * uVal).toInt().coerceIn(0, 255)
                pixels[outIdx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val raw = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        val rot = ((rotationDeg % 360) + 360) % 360
        val matrix = Matrix().apply {
            if (rot != 0) postRotate(rot.toFloat())
            // Mirror horizontally so left/right on screen matches ML Kit yaw 1-to-1!
            postScale(-1f, 1f)
        }
        val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (upright !== raw) raw.recycle()
        return upright
    }
}

/**
 * On-device MobileFaceNet embedding extractor via LiteRT 1.4.x (`org.tensorflow.lite.Interpreter`).
 * Matches MCarlomagno/FaceRecognitionAuth preprocessing: [1, 112, 112, 3], (pixel - 128) / 128 -> 192-d.
 */
class MobileFaceNetEngine(context: Context) {
    companion object {
        private const val INPUT_SIZE = 112
        private const val MODEL_ASSET = "mobilefacenet.tflite"
    }

    private val lock = Any()
    private var interpreter: Interpreter? = null
    private val inputBuffer: ByteBuffer = ByteBuffer.allocateDirect(4 * INPUT_SIZE * INPUT_SIZE * 3)
        .apply { order(ByteOrder.nativeOrder()) }
    private val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)

    init {
        val afd = context.assets.openFd(MODEL_ASSET)
        val mapped = FileInputStream(afd.fileDescriptor).channel.map(
            FileChannel.MapMode.READ_ONLY,
            afd.startOffset,
            afd.declaredLength
        )
        afd.close()
        val opts = Interpreter.Options().apply { setNumThreads(2) }
        interpreter = Interpreter(mapped, opts)
    }

    fun isReady(): Boolean = synchronized(lock) { interpreter != null }

    fun embed(faceCrop: Bitmap): FloatArray = synchronized(lock) {
        val interp = interpreter ?: throw IllegalStateException("Face engine closed")
        val scaled = if (faceCrop.width == INPUT_SIZE && faceCrop.height == INPUT_SIZE) faceCrop
        else Bitmap.createScaledBitmap(faceCrop, INPUT_SIZE, INPUT_SIZE, true)
        scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        if (scaled !== faceCrop) scaled.recycle()

        inputBuffer.rewind()
        for (c in pixels) {
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            inputBuffer.putFloat((r - 128f) / 128f)
            inputBuffer.putFloat((g - 128f) / 128f)
            inputBuffer.putFloat((b - 128f) / 128f)
        }
        val output = Array(1) { FloatArray(FaceSecurity.EMBEDDING_DIM) }
        interp.run(inputBuffer, output)
        return FaceSecurity.l2Normalize(output[0])
    }

    fun close() = synchronized(lock) {
        runCatching { interpreter?.close() }
        interpreter = null
    }
}
