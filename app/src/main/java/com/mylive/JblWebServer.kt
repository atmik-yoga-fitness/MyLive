package com.mylive

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * Dual-mode LAN HTTP bridge + UDP auto-discovery beacon connecting either:
 * 1) The dedicated **MyLive JBL** Android companion app (`MyLive-JBL.apk`, auto-connects & runs in background!), OR
 * 2) Chrome on any Android phone via `http://<tablet-ip>:8090` (QR code, zero install needed!).
 *
 * Supports BOTH flexible music sources:
 * - **Saved Song Files** (`files` mode): synced MP3/M4A/WAV on both JBL PartyBox AND live stream with Auto-Ducking!
 * - **YouTube Songs / Playlists** (`youtube` mode): official YouTube IFrame Player API on the JBL phone
 *   with 1-tap "Open in YouTube App" fallback (zero ripping/downloading, 100% compliant!).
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
            AppLog.i("JBL", "Wi-Fi Music Bridge started on port $port + UDP beacon $BEACON_PORT")
            pool.execute { acceptLoop(ss) }
            pool.execute { beaconLoop() }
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

    /** Periodic UDP broadcast so the MyLive JBL companion app finds this tablet automatically! */
    private fun beaconLoop() {
        val ds = runCatching { DatagramSocket().apply { broadcast = true } }.getOrNull() ?: return
        ds.use { sock ->
            while (running) {
                runCatching {
                    val ip = localIpv4()
                    if (ip != null) {
                        val payload = "MYLIVE_JBL|http://$ip:$port|${prefs.studioName.replace("|", " ")}".toByteArray(Charsets.UTF_8)
                        val bcastTargets = mutableListOf(InetAddress.getByName("255.255.255.255"))
                        val subnetBcast = ip.substringBeforeLast('.') + ".255"
                        runCatching { bcastTargets.add(InetAddress.getByName(subnetBcast)) }
                        bcastTargets.distinct().forEach { addr ->
                            runCatching { sock.send(DatagramPacket(payload, payload.size, addr, BEACON_PORT)) }
                        }
                    }
                }
                runCatching { Thread.sleep(2_000L) }.onFailure { return }
            }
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

            if (path == "/state" || path == "/cmd" || path == "/upload") {
                AudioState.jblBridgeLastClientMs = SystemClock.elapsedRealtime()
                val clientTag = queryParam(query, "client")
                if (clientTag == "app") AudioState.jblClientType = "app"
                else if (clientTag == "web" || headers["user-agent"]?.contains("Mozilla", true) == true) {
                    AudioState.jblClientType = "web"
                }
            }

            when {
                method == "GET" && path == "/" -> {
                    val bytes = HTML_PAGE.toByteArray(Charsets.UTF_8)
                    writeHeader(out, "200 OK", "text/html; charset=utf-8", bytes.size.toLong())
                    out.write(bytes)
                    out.flush()
                }
                method == "GET" && path == "/ping" -> {
                    val bytes = JSONObject()
                        .put("app", "mylive")
                        .put("studio", prefs.studioName)
                        .put("url", bridgeUrl())
                        .put("apkUrl", JBL_APK_DOWNLOAD_URL)
                        .toString().toByteArray(Charsets.UTF_8)
                    writeHeader(out, "200 OK", "application/json", bytes.size.toLong(), cache = false)
                    out.write(bytes)
                    out.flush()
                }
                method == "GET" && path == "/state" -> {
                    val tracks = prefs.getPlaylist()
                    val ytTracks = prefs.getYouTubeTracks()
                    val json = JSONObject()
                        .put("studio", prefs.studioName)
                        .put("sourceMode", AudioState.musicSourceMode)
                        .put("playing", AudioState.musicSourceMode == "files" && AudioState.musicPlaying && !AudioState.muted)
                        .put("index", AudioState.musicIndex)
                        .put("count", tracks.size)
                        .put("title", AudioState.musicTitle)
                        .put("positionMs", getPositionMs())
                        .put("volume", AudioState.musicSpeakerVol.toDouble())
                        .put("rev", AudioState.musicRev)
                        .put("muted", AudioState.muted)
                        // Official YouTube player sync state
                        .put("ytPlaying", AudioState.musicSourceMode == "youtube" && AudioState.ytPlaying && !AudioState.muted)
                        .put("ytIndex", AudioState.ytIndex)
                        .put("ytCount", ytTracks.size)
                        .put("ytId", AudioState.ytId)
                        .put("ytTitle", AudioState.ytTitle)
                        .put("ytUrl", AudioState.ytUrl)
                        .put("ytIsPlaylist", AudioState.ytIsPlaylist)
                        .put("ytRev", AudioState.ytRev)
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
        const val BEACON_PORT = 8091
        const val JBL_APK_DOWNLOAD_URL = "https://github.com/atmik-yoga-fitness/MyLive/releases/latest/download/MyLive-JBL.apk"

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
<title>My Live — JBL Speaker Receiver</title>
<style>
  *{box-sizing:border-box}
  body{margin:0;font-family:system-ui,-apple-system,sans-serif;background:#f8f5ee;color:#1e1b16;padding:18px;display:flex;flex-direction:column;align-items:center;min-height:100vh}
  .card{width:100%;max-width:450px;background:#ffffff;border:1px solid #e3dac4;border-radius:18px;padding:20px;margin:8px 0;text-align:center;box-shadow:0 4px 16px rgba(0,0,0,.05)}
  h1{color:#9b7114;font-size:19px;margin:0 0 6px}
  .sub{color:#6b6353;font-size:13px;margin:0 0 12px}
  .status{display:inline-block;padding:6px 14px;border-radius:20px;font-size:12px;font-weight:700;background:#fff4e0;color:#b45309;margin-bottom:10px}
  .ok{background:#eafbf0;color:#15803d}
  .track{font-size:16px;font-weight:700;margin:8px 0;min-height:22px;color:#1e1b16}
  button,.btn{display:block;width:100%;border:none;border-radius:12px;padding:14px;font-size:14px;font-weight:700;cursor:pointer;margin:6px 0;text-decoration:none}
  .primary{background:linear-gradient(135deg,#e3b94e,#c99a2e,#9b7114);color:#ffffff}
  .alt{background:#f1ece0;color:#1e1b16;border:1px solid #e3dac4}
  .row{display:flex;gap:8px}
  #ytBox{display:none;margin:10px 0;border-radius:12px;overflow:hidden;background:#000}
  #ytPlayer{width:100%;aspect-ratio:16/9}
  input[type=file]{display:none}
</style>
</head>
<body>
  <div class="card">
    <h1>✦ MY LIVE • JBL RECEIVER</h1>
    <p class="sub">Keep this Android phone Bluetooth-paired to your JBL PartyBox</p>
    <div id="badge" class="status">Tap below to start JBL audio</div>
    <div id="track" class="track">Connecting to Redmi Pad 2…</div>
    <button id="enableBtn" class="primary">▶ ENABLE JBL SPEAKER</button>
    <div id="ytBox">
      <div id="ytPlayer"></div>
      <a id="openYtApp" class="btn alt" href="#" target="_blank" style="margin:8px 0 0">Open in YouTube App (if blocked)</a>
    </div>
    <div class="row">
      <button class="alt" onclick="cmd('prev')">⏮ Prev</button>
      <button class="alt" onclick="cmd('toggle')">Play / Pause</button>
      <button class="alt" onclick="cmd('next')">Next ⏭</button>
    </div>
  </div>
  <div class="card">
    <h1>Best Experience: Download App</h1>
    <p class="sub">Auto-connects every time &amp; keeps playing when screen locks!</p>
    <a class="btn primary" href="$JBL_APK_DOWNLOAD_URL">⬇ Download MyLive JBL App (APK)</a>
  </div>
  <div class="card">
    <h1>Send Song Files to Tablet</h1>
    <p class="sub">Optional: upload MP3 / M4A / WAV files directly to My Live</p>
    <label class="btn alt">
      + Choose Song File(s)
      <input id="fileInput" type="file" accept="audio/*" multiple>
    </label>
    <div id="upStatus" class="sub" style="margin:6px 0 0"></div>
  </div>
<audio id="player" preload="auto" playsinline></audio>
<script src="https://www.youtube.com/iframe_api"></script>
<script>
const p = document.getElementById('player');
const badge = document.getElementById('badge');
const track = document.getElementById('track');
const btn = document.getElementById('enableBtn');
const ytBox = document.getElementById('ytBox');
const openYtApp = document.getElementById('openYtApp');
let enabled = false, curIdx = -1, curCount = -1, curMode = 'files', curYtId = '', curYtRev = -1;
let ytPlayer = null, ytReady = false;

function onYouTubeIframeAPIReady() {
  ytPlayer = new YT.Player('ytPlayer', {
    height: '220', width: '100%',
    playerVars: { autoplay: 1, playsinline: 1, rel: 0 },
    events: { onReady: () => { ytReady = true; } }
  });
}

btn.onclick = async () => {
  enabled = true;
  btn.textContent = '✓ JBL Speaker Connected';
  btn.className = 'alt';
  try { await p.play().catch(()=>{}); } catch(e){}
  poll();
};

async function cmd(a) {
  await fetch('/cmd?client=web&a=' + a, { method: 'POST' }).catch(()=>{});
  setTimeout(poll, 180);
}

async function poll() {
  try {
    const r = await fetch('/state?client=web', { cache: 'no-store' });
    const s = await r.json();
    curMode = s.sourceMode || 'files';
    if (curMode === 'youtube') {
      if (!p.paused) p.pause();
      ytBox.style.display = s.ytId ? 'block' : 'none';
      track.textContent = s.ytCount > 0 ? ('YouTube: ' + s.ytTitle) : 'Add a YouTube link on the tablet';
      badge.textContent = enabled ? (s.ytPlaying ? '● YOUTUBE → JBL PLAYING' : '● YOUTUBE READY (PAUSED)') : 'Tap Enable JBL Speaker';
      badge.className = 'status' + (enabled ? ' ok' : '');
      if (s.ytUrl) openYtApp.href = s.ytUrl;
      if (enabled && ytReady && ytPlayer && s.ytId) {
        if (s.ytId !== curYtId || s.ytRev !== curYtRev) {
          curYtId = s.ytId; curYtRev = s.ytRev;
          if (s.ytIsPlaylist) ytPlayer.loadPlaylist({ listType: 'playlist', list: s.ytId });
          else ytPlayer.loadVideoById(s.ytId);
        }
        ytPlayer.setVolume(Math.round(Math.max(0, Math.min(1, s.volume)) * 100));
        if (s.ytPlaying) ytPlayer.playVideo(); else ytPlayer.pauseVideo();
      }
      return;
    }
    // Saved files mode
    ytBox.style.display = 'none';
    if (ytReady && ytPlayer && ytPlayer.pauseVideo) try { ytPlayer.pauseVideo(); } catch(e){}
    badge.textContent = enabled ? (s.playing ? '● PLAYING TO JBL' : '● CONNECTED (PAUSED)') : 'Tap Enable JBL Speaker';
    badge.className = 'status' + (enabled ? ' ok' : '');
    track.textContent = s.count > 0 ? ((s.index + 1) + '/' + s.count + ' — ' + s.title) : 'No saved songs yet';
    if (!enabled || s.count === 0) return;

    p.volume = Math.max(0, Math.min(1, s.volume));
    if (s.index !== curIdx || s.count !== curCount) {
      curIdx = s.index; curCount = s.count;
      p.src = '/audio/' + curIdx + '?v=' + Date.now();
      p.load();
    }
    if (s.playing) {
      const targetSec = s.positionMs / 1000;
      if (p.readyState >= 1 && Math.abs(p.currentTime - targetSec) > 1.8) p.currentTime = targetSec;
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
    const res = await fetch('/upload?client=web&name=' + encodeURIComponent(f.name), { method: 'POST', body: f });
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
