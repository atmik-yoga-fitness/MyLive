package com.mylive

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Creates a YouTube live with title, description, time, privacy and thumbnail. Call off the main thread. */
object YouTube {
    private const val API = "https://www.googleapis.com/youtube/v3/"

    private fun call(token: String, url: String, method: String = "GET", body: ByteArray? = null, type: String = "application/json"): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("Authorization", "Bearer $token")
        if (method == "POST") {
            c.doOutput = true; c.setRequestProperty("Content-Type", type)
            c.outputStream.use { it.write(body ?: ByteArray(0)) }
        }
        val ok = c.responseCode in 200..299
        val text = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        if (!ok) throw Exception(runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault("Error ${c.responseCode}"))
        return if (text.isEmpty()) JSONObject() else JSONObject(text)
    }

    fun create(token: String, title: String, description: String, time: String, privacy: String, key: String, thumb: ByteArray?): String {
        // find the YouTube stream that belongs to the saved key, before creating anything
        val streams = call(token, API + "liveStreams?part=cdn&mine=true&maxResults=50").getJSONArray("items")
        val stream = (0 until streams.length()).map { streams.getJSONObject(it) }
            .firstOrNull { it.getJSONObject("cdn").getJSONObject("ingestionInfo").getString("streamName") == key }
            ?: throw Exception("The saved YouTube key is not on this channel")
        val body = JSONObject()
            .put("snippet", JSONObject().put("title", title).put("description", description).put("scheduledStartTime", time))
            .put("status", JSONObject().put("privacyStatus", privacy).put("selfDeclaredMadeForKids", false))
            .put("contentDetails", JSONObject().put("enableAutoStart", true).put("enableAutoStop", true))
        val id = call(token, API + "liveBroadcasts?part=snippet,status,contentDetails", "POST", body.toString().toByteArray()).getString("id")
        call(token, API + "liveBroadcasts/bind?part=id&id=$id&streamId=${stream.getString("id")}", "POST")
        if (thumb == null) return "Done. YouTube has your live (no thumbnail chosen)"
        return try {
            call(token, "https://www.googleapis.com/upload/youtube/v3/thumbnails/set?videoId=$id", "POST", thumb, "image/jpeg")
            "Done. YouTube has your live and thumbnail"
        } catch (e: Exception) { "Live created, but the thumbnail failed: ${e.message}" }
    }
}
