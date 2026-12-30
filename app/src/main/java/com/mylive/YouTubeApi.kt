package com.mylive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.max

data class YtStreamInfo(
    val id: String,
    val title: String,
    val streamName: String,
    val ingestionAddress: String,
    val status: String
)

data class YtBroadcastResult(
    val broadcastId: String,
    val streamTarget: String,
    val message: String,
    val thumbnailOk: Boolean
)

data class YtBroadcastStatus(
    val lifeCycleStatus: String,
    val viewers: Int
)

/**
 * Complete YouTube Data API v3 automation (call off the main thread).
 * Supports channel discovery, auto stream creation/binding, safe 1280x720 thumbnail upload,
 * live status polling, explicit start/complete transitions, and broadcast cancellation.
 */
object YouTubeApi {
    private const val API = "https://www.googleapis.com/youtube/v3/"
    private const val UPLOAD = "https://www.googleapis.com/upload/youtube/v3/"

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    private fun call(
        token: String,
        url: String,
        method: String = "GET",
        body: ByteArray? = null,
        contentType: String = "application/json"
    ): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("Authorization", "Bearer $token")
        if (method == "POST" || method == "PUT") {
            c.doOutput = true
            c.setRequestProperty("Content-Type", contentType)
            c.outputStream.use { it.write(body ?: ByteArray(0)) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        if (code !in 200..299) {
            val msg = runCatching {
                val err = JSONObject(text).getJSONObject("error")
                val reason = err.optJSONArray("errors")?.optJSONObject(0)?.optString("reason").orEmpty()
                val m = err.optString("message")
                if (reason.isNotEmpty() && !m.contains(reason)) "$m ($reason)" else m
            }.getOrDefault("HTTP $code")
            throw Exception(msg.ifEmpty { "HTTP $code" })
        }
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    fun getChannelTitle(token: String): String {
        val res = call(token, "${API}channels?part=snippet&mine=true")
        val items = res.optJSONArray("items") ?: return "YouTube Channel"
        if (items.length() == 0) throw Exception("No YouTube channel found on this Google account")
        return items.getJSONObject(0).getJSONObject("snippet").optString("title", "YouTube Channel")
    }

    fun listStreams(token: String): List<YtStreamInfo> {
        val res = call(token, "${API}liveStreams?part=id,snippet,cdn,status&mine=true&maxResults=50")
        val items = res.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).map { idx ->
            val o = items.getJSONObject(idx)
            val info = o.getJSONObject("cdn").getJSONObject("ingestionInfo")
            YtStreamInfo(
                id = o.getString("id"),
                title = o.optJSONObject("snippet")?.optString("title").orEmpty().ifEmpty { "Stream ${idx + 1}" },
                streamName = info.optString("streamName"),
                ingestionAddress = info.optString("ingestionAddress", Platform.YOUTUBE.defaultUrl),
                status = o.optJSONObject("status")?.optString("streamStatus").orEmpty()
            )
        }
    }

    fun createPersistentStream(token: String, title: String = "My Live Studio Stream"): YtStreamInfo {
        val body = JSONObject()
            .put("snippet", JSONObject().put("title", title.take(100)))
            .put(
                "cdn", JSONObject()
                    .put("frameRate", "30fps")
                    .put("ingestionType", "rtmp")
                    .put("resolution", "1080p")
            )
        val o = call(token, "${API}liveStreams?part=snippet,cdn,status", "POST", body.toString().toByteArray())
        val info = o.getJSONObject("cdn").getJSONObject("ingestionInfo")
        return YtStreamInfo(
            id = o.getString("id"),
            title = o.optJSONObject("snippet")?.optString("title").orEmpty(),
            streamName = info.getString("streamName"),
            ingestionAddress = info.optString("ingestionAddress", Platform.YOUTUBE.defaultUrl),
            status = o.optJSONObject("status")?.optString("streamStatus").orEmpty()
        )
    }

    fun createAndBind(
        token: String,
        title: String,
        description: String,
        scheduledIso: String,
        privacy: String,
        streamKey: String,
        thumbJpeg: ByteArray?
    ): YtBroadcastResult {
        val streams = listStreams(token)
        val stream = streams.firstOrNull { it.streamName == streamKey }
            ?: if (streamKey.isEmpty() && streams.isNotEmpty()) streams.first()
            else throw Exception("Saved YouTube stream key does not match this channel. Tap Connect YouTube to sync it automatically.")

        val safeTitle = title.trim().ifEmpty { "Live Session" }.take(100)
        val safeDesc = description.trim().take(5000)
        val safePrivacy = privacy.lowercase().takeIf { it in setOf("public", "unlisted", "private") } ?: "public"

        val body = JSONObject()
            .put(
                "snippet", JSONObject()
                    .put("title", safeTitle)
                    .put("description", safeDesc)
                    .put("scheduledStartTime", scheduledIso)
            )
            .put(
                "status", JSONObject()
                    .put("privacyStatus", safePrivacy)
                    .put("selfDeclaredMadeForKids", false)
            )
            .put(
                "contentDetails", JSONObject()
                    .put("enableAutoStart", true)
                    .put("enableAutoStop", true)
                    .put("enableDvr", true)
            )

        val broadcast = call(token, "${API}liveBroadcasts?part=snippet,status,contentDetails", "POST", body.toString().toByteArray())
        val id = broadcast.getString("id")
        call(token, "${API}liveBroadcasts/bind?part=id&id=${enc(id)}&streamId=${enc(stream.id)}", "POST")

        val target = stream.ingestionAddress.trimEnd('/') + "/" + stream.streamName
        if (thumbJpeg == null) {
            return YtBroadcastResult(id, target, "YouTube broadcast ready (no thumbnail chosen)", true)
        }
        return try {
            call(token, "${UPLOAD}thumbnails/set?videoId=${enc(id)}", "POST", thumbJpeg, "image/jpeg")
            YtBroadcastResult(id, target, "YouTube broadcast and thumbnail ready", true)
        } catch (e: Exception) {
            YtBroadcastResult(id, target, "Broadcast created, thumbnail failed: ${e.message}", false)
        }
    }

    fun getBroadcastStatus(token: String, broadcastId: String): YtBroadcastStatus {
        val res = call(token, "${API}liveBroadcasts?part=id,status&id=${enc(broadcastId)}")
        val item = res.optJSONArray("items")?.optJSONObject(0)
        val life = item?.optJSONObject("status")?.optString("lifeCycleStatus").orEmpty().ifEmpty { "unknown" }
        val viewers = runCatching {
            val vr = call(token, "${API}videos?part=liveStreamingDetails&id=${enc(broadcastId)}")
            val v = vr.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("liveStreamingDetails")
            v?.optString("concurrentViewers")?.toIntOrNull() ?: 0
        }.getOrDefault(0)
        return YtBroadcastStatus(life, viewers)
    }

    fun transition(token: String, broadcastId: String, targetStatus: String): String {
        val res = call(token, "${API}liveBroadcasts/transition?part=id,status&id=${enc(broadcastId)}&broadcastStatus=${enc(targetStatus)}", "POST")
        return res.optJSONObject("status")?.optString("lifeCycleStatus").orEmpty()
    }

    fun deleteBroadcast(token: String, broadcastId: String) {
        call(token, "${API}liveBroadcasts?id=${enc(broadcastId)}", "DELETE")
    }

    /** Safely decodes, center-crops to 1280x720, and compresses to JPEG under 2 MB. */
    fun encodeThumbnail(context: Context, uriString: String): ByteArray? {
        if (uriString.isEmpty()) return null
        val uri = Uri.parse(uriString)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / sample > 2560 && bounds.outHeight / sample > 1440) sample *= 2
        val raw = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null

        val targetW = 1280
        val targetH = 720
        val scale = max(targetW.toFloat() / raw.width, targetH.toFloat() / raw.height)
        val sw = (targetW / scale).toInt().coerceIn(1, raw.width)
        val sh = (targetH / scale).toInt().coerceIn(1, raw.height)
        val x = ((raw.width - sw) / 2).coerceAtLeast(0)
        val y = ((raw.height - sh) / 2).coerceAtLeast(0)
        val cropped = Bitmap.createBitmap(raw, x, y, sw, sh)
        val scaled = Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
        if (cropped !== raw && cropped !== scaled) cropped.recycle()
        if (scaled !== raw) raw.recycle()

        var bytes = ByteArray(0)
        for (quality in listOf(88, 76, 64, 50, 38)) {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            bytes = out.toByteArray()
            if (bytes.size <= 1_900_000) break
        }
        scaled.recycle()
        return bytes
    }
}
