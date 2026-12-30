package com.mylive

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * Lightweight zero-dependency LAN HTTP bridge for connecting a dedicated Android phone
 * (paired to the JBL PartyBox via Bluetooth) to My Live on the Redmi Pad 2!
 *
 * Open http://<tablet-ip>:8090 in Chrome on the Android music phone:
 * - Zero extra app install required on the Android music phone!
 * - Upload songs directly from the Android phone into the My Live playlist (`POST /upload`).
 * - Synced playback (`GET /state` + `GET /audio/{idx}` with HTTP 206 byte ranges):
 *   The Android phone outputs loud music to the JBL PartyBox while My Live simultaneously mixes
 *   crystal-clear 48 kHz digital stereo music into YouTube / Facebook / Instagram with Auto-Ducking!
 */
class JblWebServer(
    private val context: Context,
    private val prefs: Prefs,
    private val getPositionMs: () -> Long,
    private val onSongUploaded: (PlaylistTrack) -> Unit,
    private val onControl: (String) -> Unit,
    val port: Int = 8090
) {
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var running = false

    fun start(): Boolean {
        if (running) return true
        return runCatching {
            val ss = ServerSocket(port)
            ss.reuseAddress = true
            serverSocket = ss
            running = true
            AudioState.jblBridgeActive = true
            AppLog.i("JBL", "Wi-Fi Music Bridge started on port $port")
            pool.execute { acceptLoop(ss) }
            true
        }.getOrElse {
            AppLog.e("JBL", "Bridge start failed", it)
            false
        }
    }

    fun stop() {
        running = false
        AudioState.jblBridgeActive = false
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    fun isRunning(): Boolean = running

    fun bridgeUrl(): String {
        val ip = localIpv4() ?: "tablet-ip"
        return "http://$ip:$port"
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running && !ss.isClosed) {
            val client = runCatching { ss.accept() }.getOrNull() ?: break
            pool.execute { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 30_000
            val input = BufferedInputStream(s.getInputStream())
            val out = BufferedOutputStream(s.getOutputStream())

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val fullPath = parts[1]
            val path = fullPath.substringBefore('?')
            val query = fullPath.substringAfter('?', "")

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            // Record live client heartbeat
            AudioState.jblBridgeLastClientMs = SystemClock.elapsedRealtime()

            when {
                method == "GET" && path == "/" -> {
                    val bytes = HTML_PAGE.toByteArray(Charsets.UTF_8)
                    writeHeader(out, "200 OK", "text/html; charset=utf-8", bytes.size.toLong())
                    out.write(bytes)
                    out.flush()
                }
                method == "GET" && path == "/state" -> {
                    val tracks = prefs.getPlaylist()
                    val json = JSONObject()
                        .put("playing", AudioState.musicPlaying && !AudioState.muted)
                        .put("index", AudioState.musicIndex)
                        .put("count", tracks.size)
                        .put("title", AudioState.musicTitle)
                        .put("positionMs", getPositionMs())
                        .put("volume", AudioState.musicSpeakerVol.toDouble())
                        .put("rev", AudioState.musicRev)
                        .put("muted", AudioState.muted)
                    val bytes = json.toString().toByteArray(Charsets.UTF_8)
                    writeHeader(out, "200 OK", "application/json", bytes.size.toLong(), cache = false)
                    out.write(bytes)
                    out.flush()
                }
                method == "POST" && path == "/cmd" -> {
                    val action = queryParam(query, "a").ifEmpty { "toggle" }
                    onControl(action)
                    val ok = """{"ok":true}""".toByteArray()
                    writeHeader(out, "200 OK", "application/json", ok.size.toLong(), cache = false)
                    out.write(ok)
                    out.flush()
                }
                method == "POST" && path == "/upload" -> {
                    val contentLen = headers["content-length"]?.toLongOrNull() ?: 0L
                    if (contentLen <= 0L || contentLen > 80L * 1024L * 1024L) {
                        val err = """{"ok":false,"error":"File must be under 80 MB"}""".toByteArray()
                        writeHeader(out, "400 Bad Request", "application/json", err.size.toLong(), cache = false)
                        out.write(err); out.flush(); return
                    }
                    val rawName = queryParam(query, "name").ifEmpty { "song_${System.currentTimeMillis()}.mp3" }
                    val safeName = rawName.replace(Regex("[^a-zA-Z0-9._ -]"), "_").take(80)
                    val dir = File(context.filesDir, "music").apply { mkdirs() }
                    val target = File(dir, "${System.currentTimeMillis()}_$safeName")
                    FileOutputStream(target).use { fos ->
                        val buf = ByteArray(16_384)
                        var left = contentLen
                        while (left > 0) {
                            val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (r <= 0) break
                            fos.write(buf, 0, r)
                            left -= r
                        }
                    }
                    val title = safeName.substringBeforeLast('.')
                    val track = PlaylistTrack(Uri.fromFile(target).toString(), title)
                    onSongUploaded(track)
                    AppLog.i("JBL", "Received song from Android phone: $title")
                    val res = JSONObject().put("ok", true).put("title", title).toString().toByteArray(Charsets.UTF_8)
                    writeHeader(out, "200 OK", "application/json", res.size.toLong(), cache = false)
                    out.write(res); out.flush()
                }
                method == "GET" && path.startsWith("/audio/") -> {
                    val idx = path.removePrefix("/audio/").substringBefore('?').toIntOrNull()
                    val tracks = prefs.getPlaylist()
                    if (idx == null || idx !in tracks.indices) {
                        writeHeader(out, "404 Not Found", "text/plain", 9); out.write("Not found".toByteArray()); out.flush(); return
                    }
                    streamAudio(out, Uri.parse(tracks[idx].uri), headers["range"])
                }
                else -> {
                    writeHeader(out, "404 Not Found", "text/plain", 9)
                    out.write("Not found".toByteArray())
                    out.flush()
                }
            }
        }
    }

    private fun streamAudio(out: BufferedOutputStream, uri: Uri, rangeHeader: String?) {
        val mime = context.contentResolver.getType(uri) ?: "audio/mpeg"
        val totalSize = runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)

        var start = 0L
        var end = if (totalSize > 0) totalSize - 1 else -1L
        var partial = false
        if (rangeHeader != null && rangeHeader.startsWith("bytes=") && totalSize > 0) {
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            val sStr = spec.substringBefore('-')
            val eStr = spec.substringAfter('-', "")
            start = sStr.toLongOrNull() ?: 0L
            end = if (eStr.isNotEmpty()) (eStr.toLongOrNull() ?: (totalSize - 1)).coerceAtMost(totalSize - 1) else totalSize - 1
            if (start in 0..end) partial = true
        }

        val stream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
        if (stream == null) {
            writeHeader(out, "404 Not Found", "text/plain", 11)
            out.write("Unreadable".toByteArray()); out.flush(); return
        }

        stream.use { ins ->
            if (partial && start > 0) {
                var skipped = 0L
                while (skipped < start) {
                    val n = ins.skip(start - skipped)
                    if (n <= 0) break
                    skipped += n
                }
            }
            val length = if (totalSize > 0) (end - start + 1) else -1L
            val sb = StringBuilder()
            sb.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            sb.append("Content-Type: $mime\r\n")
            sb.append("Accept-Ranges: bytes\r\n")
            if (partial && totalSize > 0) sb.append("Content-Range: bytes $start-$end/$totalSize\r\n")
            if (length >= 0) sb.append("Content-Length: $length\r\n")
            sb.append("Cache-Control: no-store\r\n")
            sb.append("Connection: close\r\n\r\n")
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))

            val buf = ByteArray(16_384)
            var left = length
            while (running) {
                val toRead = if (length < 0) buf.size else minOf(buf.size.toLong(), left).toInt()
                if (toRead <= 0) break
                val r = ins.read(buf, 0, toRead)
                if (r <= 0) break
                runCatching { out.write(buf, 0, r) }.onFailure { return }
                if (length >= 0) left -= r
            }
            runCatching { out.flush() }
        }
    }

    private fun writeHeader(out: BufferedOutputStream, status: String, type: String, length: Long, cache: Boolean = true) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status\r\n")
        sb.append("Content-Type: $type\r\n")
        sb.append("Content-Length: $length\r\n")
        if (!cache) sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 4096) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun queryParam(query: String, key: String): String {
        if (query.isEmpty()) return ""
        return query.split('&')
            .firstOrNull { it.substringBefore('=') == key }
            ?.substringAfter('=', "")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            .orEmpty()
    }

    companion object {
        fun localIpv4(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
                ?.hostAddress
        }.getOrNull()

        private val HTML_PAGE = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<title>My Live — JBL PartyBox Receiver</title>
<style>
  *{box-sizing:border-box}
  body{margin:0;font-family:system-ui,-apple-system,sans-serif;background:#f8f5ee;color:#1e1b16;padding:20px;display:flex;flex-direction:column;align-items:center;min-height:100vh}
  .card{width:100%;max-width:440px;background:#ffffff;border:1px solid #e3dac4;border-radius:18px;padding:22px;margin:10px 0;text-align:center;box-shadow:0 4px 16px rgba(0,0,0,.05)}
  h1{color:#9b7114;font-size:20px;margin:0 0 6px;letter-spacing:.04em}
  .sub{color:#6b6353;font-size:13px;margin:0 0 14px}
  .status{display:inline-block;padding:6px 14px;border-radius:20px;font-size:12px;font-weight:700;background:#fff4e0;color:#b45309;margin-bottom:14px}
  .ok{background:#eafbf0;color:#15803d}
  .track{font-size:16px;font-weight:700;margin:10px 0;min-height:22px;color:#1e1b16}
  button,.upload{width:100%;border:none;border-radius:12px;padding:15px;font-size:15px;font-weight:700;cursor:pointer;margin:6px 0}
  .primary{background:linear-gradient(135deg,#e3b94e,#c99a2e,#9b7114);color:#ffffff}
  .alt{background:#f1ece0;color:#1e1b16;border:1px solid #e3dac4}
  .row{display:flex;gap:8px}
  input[type=file]{display:none}
  .tip{font-size:13px;color:#4a4337;text-align:left;line-height:1.55}
</style>
</head>
<body>
  <div class="card">
    <h1>✦ MY LIVE • JBL LINK</h1>
    <p class="sub">Keep this Android phone paired to your JBL PartyBox via Bluetooth</p>
    <div id="badge" class="status">Tap below to connect speaker</div>
    <div id="track" class="track">Waiting for Redmi Pad 2…</div>
    <button id="enableBtn" class="primary">▶ ENABLE JBL SPEAKER OUTPUT</button>
    <div class="row">
      <button class="alt" onclick="cmd('prev')">⏮ Prev</button>
      <button class="alt" onclick="cmd('toggle')">Play / Pause</button>
      <button class="alt" onclick="cmd('next')">Next ⏭</button>
    </div>
  </div>
  <div class="card">
    <h1>Send Songs to Studio</h1>
    <p class="sub">Upload MP3 / M4A / WAV from this phone straight into My Live</p>
    <label class="upload alt" style="display:block">
      + Choose Song File(s)
      <input id="fileInput" type="file" accept="audio/*" multiple>
    </label>
    <div id="upStatus" class="sub" style="margin:6px 0 0"></div>
  </div>
  <div class="card tip">
    <strong>Why this sounds amazing:</strong><br>
    • This phone plays loud music on the <b>JBL PartyBox</b>.<br>
    • Your <b>Redmi Pad 2</b> streams clean 48 kHz stereo music directly into YouTube, Facebook &amp; Instagram with automatic ducking under your AirPods voice.<br>
    • Zero room echo! Keep this tab open on screen while live.
  </div>
<audio id="player" preload="auto" playsinline></audio>
<script>
const p = document.getElementById('player');
const badge = document.getElementById('badge');
const track = document.getElementById('track');
const btn = document.getElementById('enableBtn');
let enabled = false, curIdx = -1, curCount = -1;

btn.onclick = async () => {
  enabled = true;
  btn.textContent = '✓ JBL Speaker Connected';
  btn.className = 'alt';
  try { await p.play().catch(()=>{}); } catch(e){}
  poll();
};

async function cmd(a) {
  await fetch('/cmd?a=' + a, { method: 'POST' }).catch(()=>{});
  setTimeout(poll, 180);
}

async function poll() {
  try {
    const r = await fetch('/state', { cache: 'no-store' });
    const s = await r.json();
    badge.textContent = enabled ? (s.playing ? '● PLAYING TO JBL' : '● CONNECTED (PAUSED)') : 'Tap Enable JBL Speaker';
    badge.className = 'status' + (enabled ? ' ok' : '');
    track.textContent = s.count > 0 ? ((s.index + 1) + '/' + s.count + ' — ' + s.title) : 'No songs added yet';
    if (!enabled || s.count === 0) return;

    p.volume = Math.max(0, Math.min(1, s.volume));
    if (s.index !== curIdx || s.count !== curCount) {
      curIdx = s.index;
      curCount = s.count;
      p.src = '/audio/' + curIdx + '?v=' + Date.now();
      p.load();
    }
    if (s.playing) {
      const targetSec = s.positionMs / 1000;
      if (p.readyState >= 1 && Math.abs(p.currentTime - targetSec) > 1.8) {
        p.currentTime = targetSec;
      }
      if (p.paused) p.play().catch(()=>{});
    } else {
      if (!p.paused) p.pause();
    }
  } catch (e) {
    badge.textContent = 'Reconnecting to Redmi Pad 2…';
    badge.className = 'status';
  }
}
setInterval(poll, 1000);
poll();

document.getElementById('fileInput').onchange = async (ev) => {
  const files = Array.from(ev.target.files || []);
  const out = document.getElementById('upStatus');
  for (let i = 0; i < files.length; i++) {
    const f = files[i];
    out.textContent = 'Sending ' + (i+1) + '/' + files.length + ': ' + f.name;
    const res = await fetch('/upload?name=' + encodeURIComponent(f.name), { method: 'POST', body: f });
    const j = await res.json();
    out.textContent = j.ok ? ('Added: ' + j.title) : (j.error || 'Upload failed');
  }
  ev.target.value = '';
  poll();
};
</script>
</body>
</html>
""".trimIndent()
    }
}
