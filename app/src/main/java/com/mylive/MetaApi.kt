package com.mylive

import org.json.JSONObject
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

data class MetaPage(
    val pageId: String,
    val pageName: String,
    val pageToken: String,
    val igUserId: String,
    val igUsername: String
)

data class MetaLiveResult(
    val id: String,
    val streamUrl: String,
    val status: String
)

data class IgLiveStatus(
    val liveStatus: String,
    val readyToStart: Boolean,
    val viewers: Int
)

data class FbLiveStatus(
    val status: String,
    val viewers: Int
)

/**
 * Complete Meta Graph API v27.0 client for BOTH:
 * 1. Facebook Page Live Video API (auto-create, schedule, thumbnail upload, status, end live)
 * 2. Instagram Live API (auto-create via /{ig-user-id}/live_media, poll ingest_is_ready_to_start,
 *    auto-start status=started, live viewer count, and auto-end status=ended!)
 *
 * Call off the main thread.
 */
object MetaApi {
    private const val BASE = "https://graph.facebook.com/v27.0/"

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    private fun parseError(code: Int, text: String): String = runCatching {
        val err = JSONObject(text).getJSONObject("error")
        val userMsg = err.optString("error_user_msg")
        val msg = err.optString("message")
        val errCode = err.optInt("code", 0)
        val best = userMsg.ifEmpty { msg }.ifEmpty { "HTTP $code" }
        if (errCode != 0) "$best (code $errCode)" else best
    }.getOrDefault(if (text.isNotBlank()) text.take(180) else "HTTP $code")

    private fun readAndCheck(c: HttpURLConnection): JSONObject {
        val code = c.responseCode
        val ok = code in 200..299
        val text = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        if (!ok) throw Exception(parseError(code, text))
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    fun get(path: String, token: String, params: Map<String, String> = emptyMap()): JSONObject {
        val query = (params + ("access_token" to token)).entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        val url = if (path.contains("?")) "$BASE$path&$query" else "$BASE$path?$query"
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "GET"
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        return readAndCheck(c)
    }

    fun postForm(path: String, token: String, fields: Map<String, String>): JSONObject {
        val c = URL("$BASE$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        val body = (fields + ("access_token" to token)).entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return readAndCheck(c)
    }

    fun postMultipart(
        path: String,
        token: String,
        fields: Map<String, String>,
        fileField: String,
        fileName: String,
        mimeType: String,
        fileBytes: ByteArray
    ): JSONObject {
        val boundary = "----MyLive${UUID.randomUUID()}"
        val c = URL("$BASE$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15_000
        c.readTimeout = 45_000
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        DataOutputStream(c.outputStream).use { out ->
            for ((k, v) in (fields + ("access_token" to token))) {
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"$k\"\r\n\r\n")
                out.write(v.toByteArray(Charsets.UTF_8))
                out.writeBytes("\r\n")
            }
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"$fileField\"; filename=\"$fileName\"\r\n")
            out.writeBytes("Content-Type: $mimeType\r\n\r\n")
            out.write(fileBytes)
            out.writeBytes("\r\n--$boundary--\r\n")
        }
        return readAndCheck(c)
    }

    // ─── Account & Token Discovery ───

    fun exchangeLongLivedToken(appId: String, appSecret: String, shortToken: String): String {
        val res = get(
            "oauth/access_token",
            shortToken,
            mapOf(
                "grant_type" to "fb_exchange_token",
                "client_id" to appId,
                "client_secret" to appSecret,
                "fb_exchange_token" to shortToken
            )
        )
        return res.getString("access_token")
    }

    fun inspectPermissions(token: String): List<String> = runCatching {
        val arr = get("me/permissions", token).optJSONArray("data") ?: return@runCatching emptyList()
        (0 until arr.length())
            .map { arr.getJSONObject(it) }
            .filter { it.optString("status") == "granted" }
            .map { it.optString("permission") }
    }.getOrDefault(emptyList())

    /**
     * Discovers Facebook Pages AND any linked Instagram Professional (Business/Creator) accounts.
     * Works with either a User Access Token (via /me/accounts) OR a Page Access Token (via /me).
     */
    fun fetchPagesAndInstagram(token: String): List<MetaPage> {
        val pages = mutableListOf<MetaPage>()
        val accountsErr = runCatching {
            val res = get("me/accounts", token, mapOf("fields" to "id,name,access_token,instagram_business_account{id,username}", "limit" to "50"))
            val data = res.optJSONArray("data")
            if (data != null) {
                for (i in 0 until data.length()) {
                    val o = data.getJSONObject(i)
                    val ig = o.optJSONObject("instagram_business_account")
                    pages.add(
                        MetaPage(
                            pageId = o.getString("id"),
                            pageName = o.optString("name", "Page ${o.getString("id")}"),
                            pageToken = o.optString("access_token").ifEmpty { token },
                            igUserId = ig?.optString("id").orEmpty(),
                            igUsername = ig?.optString("username").orEmpty()
                        )
                    )
                }
            }
        }.exceptionOrNull()

        if (pages.isEmpty()) {
            // Fallback: token might already be a Page Access Token!
            val me = runCatching {
                get("me", token, mapOf("fields" to "id,name,instagram_business_account{id,username}"))
            }.getOrElse { throw accountsErr ?: it }
            val ig = me.optJSONObject("instagram_business_account")
            pages.add(
                MetaPage(
                    pageId = me.getString("id"),
                    pageName = me.optString("name", "My Page"),
                    pageToken = token,
                    igUserId = ig?.optString("id").orEmpty(),
                    igUsername = ig?.optString("username").orEmpty()
                )
            )
        }
        return pages
    }

    // ─── Facebook Live Video API ───

    fun createFacebookLive(
        pageId: String,
        pageToken: String,
        title: String,
        description: String,
        unpublished: Boolean
    ): MetaLiveResult {
        val status = if (unpublished) "UNPUBLISHED" else "LIVE_NOW"
        val fields = mutableMapOf("status" to status)
        if (title.isNotBlank()) fields["title"] = title.trim().take(255)
        if (description.isNotBlank()) fields["description"] = description.trim()
        val o = postForm("$pageId/live_videos", pageToken, fields)
        val url = o.optString("secure_stream_url").ifEmpty { o.getString("stream_url") }
        return MetaLiveResult(o.getString("id"), url, status)
    }

    fun scheduleFacebookLive(
        pageId: String,
        pageToken: String,
        title: String,
        description: String,
        startEpochSec: Long
    ): MetaLiveResult {
        val baseFields = mutableMapOf(
            "status" to "SCHEDULED_UNPUBLISHED",
            "title" to title.trim().ifEmpty { "Live Session" }.take(255),
            "description" to description.trim()
        )
        val o = try {
            postForm("$pageId/live_videos", pageToken, baseFields + ("event_params" to startEpochSec.toString()))
        } catch (e: Exception) {
            // Fallback for nodes expecting JSON event_params or planned_start_time
            try {
                postForm("$pageId/live_videos", pageToken, baseFields + ("planned_start_time" to startEpochSec.toString()))
            } catch (_: Exception) {
                throw e
            }
        }
        val url = o.optString("secure_stream_url").ifEmpty { o.getString("stream_url") }
        return MetaLiveResult(o.getString("id"), url, "SCHEDULED_UNPUBLISHED")
    }

    fun uploadFacebookThumbnail(videoId: String, pageToken: String, jpegBytes: ByteArray) {
        postMultipart(
            path = "$videoId/thumbnails",
            token = pageToken,
            fields = mapOf("is_preferred" to "true"),
            fileField = "source",
            fileName = "thumbnail.jpg",
            mimeType = "image/jpeg",
            fileBytes = jpegBytes
        )
    }

    fun getFacebookLiveStatus(videoId: String, pageToken: String): FbLiveStatus {
        val o = get(videoId, pageToken, mapOf("fields" to "status,live_views"))
        return FbLiveStatus(o.optString("status", "UNKNOWN"), o.optInt("live_views", 0))
    }

    fun endFacebookLive(videoId: String, pageToken: String) {
        postForm(videoId, pageToken, mapOf("end_live_video" to "true"))
    }

    // ─── Instagram Live API (v27.0) ───

    fun createInstagramLive(
        igUserId: String,
        token: String,
        title: String,
        isPractice: Boolean
    ): MetaLiveResult {
        val fields = mutableMapOf("is_practice" to if (isPractice) "true" else "false")
        if (title.isNotBlank()) fields["title"] = title.trim().take(200)
        val o = postForm("$igUserId/live_media", token, fields)
        val id = o.getString("id")
        val ingestUrl = o.optString("ingest_url")
        val ingestKey = o.optString("ingest_key")
        val fullUrl = when {
            ingestUrl.isNotEmpty() && ingestKey.isNotEmpty() -> ingestUrl.trimEnd('/') + "/" + ingestKey
            o.optString("secure_stream_url").isNotEmpty() -> o.getString("secure_stream_url")
            o.optString("stream_url").isNotEmpty() -> o.getString("stream_url")
            else -> throw Exception("Instagram did not return an RTMPS stream URL. Check instagram_content_publish permission.")
        }
        return MetaLiveResult(id, fullUrl, o.optString("status", "preview"))
    }

    fun getInstagramLiveStatus(liveMediaId: String, token: String): IgLiveStatus {
        val o = get(
            liveMediaId,
            token,
            mapOf("fields" to "id,live_status,ingest_is_ready_to_start,current_live_viewer_count")
        )
        return IgLiveStatus(
            liveStatus = o.optString("live_status", "UNKNOWN"),
            readyToStart = o.optBoolean("ingest_is_ready_to_start", false),
            viewers = o.optInt("current_live_viewer_count", 0)
        )
    }

    fun startInstagramLive(liveMediaId: String, token: String) {
        postForm(liveMediaId, token, mapOf("status" to "started"))
    }

    fun endInstagramLive(liveMediaId: String, token: String) {
        postForm(liveMediaId, token, mapOf("status" to "ended"))
    }
}
