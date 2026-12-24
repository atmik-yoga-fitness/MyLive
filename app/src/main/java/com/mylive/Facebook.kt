package com.mylive

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Facebook Page Live Video API. Call off the main thread. */
object Facebook {
    fun post(path: String, token: String, fields: Map<String, String>): JSONObject {
        val c = URL("https://graph.facebook.com/v26.0/$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 30000
        val body = (fields + ("access_token" to token)).entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        c.outputStream.use { it.write(body.toByteArray()) }
        val ok = c.responseCode in 200..299
        val text = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        if (!ok) throw Exception(runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault("Error ${c.responseCode}"))
        return JSONObject(text)
    }
}
