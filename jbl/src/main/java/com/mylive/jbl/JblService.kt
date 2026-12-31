package com.mylive.jbl

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.abs

data class BridgeState(
    val connected: Boolean = false,
    val studioUrl: String = "",
    val studioName: String = "My Live Tablet",
    val sourceMode: String = "files",
    val playing: Boolean = false,
    val index: Int = 0,
    val count: Int = 0,
    val title: String = "Searching Wi-Fi…",
    val positionMs: Long = 0L,
    val volume: Float = 0.8f,
    val ytPlaying: Boolean = false,
    val ytId: String = "",
    val ytTitle: String = "",
    val ytUrl: String = "",
    val ytIsPlaylist: Boolean = false,
    val ytRev: Long = 0L
)

/**
 * Background ForegroundService for the dedicated **MyLive JBL** companion app:
 * - Auto-discovers the Redmi Pad 2 via UDP beacon (port 8091) OR saved URL OR subnet scan!
 * - Keeps playing Saved Songs cleanly through the JBL PartyBox even when screen locks!
 * - Streams official YouTube sync commands live to MainActivity's embedded YouTube player!
 */
@OptIn(UnstableApi::class)
class JblService : Service() {
    companion object {
        const val CHANNEL_ID = "mylive_jbl_bg"
        const val NOTIF_ID = 8090
        const val BEACON_PORT = 8091
        const val ACTION_STOP = "com.mylive.jbl.STOP"
        const val ACTION_SET_URL = "com.mylive.jbl.SET_URL"
        const val ACTION_SCAN_NOW = "com.mylive.jbl.SCAN_NOW"
        const val EXTRA_URL = "url"
        const val PREFS = "mylive_jbl"
        const val KEY_URL = "tablet_url"

        @Volatile var current = BridgeState()
        @Volatile var onUpdate: ((BridgeState) -> Unit)? = null
        @Volatile var instance: JblService? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newCachedThreadPool()
    private var running = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var player: ExoPlayer? = null
    private var udpSocket: DatagramSocket? = null
    private var tabletUrl = ""
    private var curFileIdx = -1
    private var curFileCount = -1
    private var curFileUrl = ""
    private var lastFailCount = 0
    private var scanning = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        tabletUrl = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_URL, "") ?: ""
        createChannel()
        startForegroundSafe("Searching Wi-Fi for Redmi Pad 2…")
        acquireLocks()
        initPlayer()
        running = true
        pool.execute { listenUdpBeacon() }
        pool.execute { pollLoop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_SET_URL -> {
                val u = intent.getStringExtra(EXTRA_URL)?.trim()?.trimEnd('/').orEmpty()
                if (u.startsWith("http://") || u.startsWith("https://")) saveUrl(u)
            }
            ACTION_SCAN_NOW -> pool.execute { scanSubnetForTablet() }
        }
        return START_STICKY
    }

    private fun saveUrl(url: String) {
        val clean = url.trim().trimEnd('/')
        if (clean == tabletUrl) return
        tabletUrl = clean
        curFileIdx = -1
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_URL, clean).apply()
        updateState(current.copy(studioUrl = clean))
    }

    fun sendCommand(action: String) {
        val u = tabletUrl
        if (u.isEmpty()) return
        pool.execute {
            runCatching {
                val conn = (URL("$u/cmd?client=app&a=$action").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 2000
                    readTimeout = 2000
                }
                conn.responseCode
                conn.disconnect()
            }
        }
    }

    private fun initPlayer() {
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(attrs, /* handleAudioFocus = */ false)
            .build()
    }

    private fun listenUdpBeacon() {
        val ds = runCatching {
            DatagramSocket(BEACON_PORT).apply { reuseAddress = true; broadcast = true }
        }.getOrNull() ?: return
        udpSocket = ds
        val buf = ByteArray(512)
        while (running && !ds.isClosed) {
            val pkt = DatagramPacket(buf, buf.size)
            val ok = runCatching { ds.receive(pkt) }.isSuccess
            if (!ok) break
            val msg = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
            if (msg.startsWith("MYLIVE_JBL|")) {
                val parts = msg.split("|")
                val url = parts.getOrNull(1).orEmpty().trimEnd('/')
                if (url.startsWith("http://")) saveUrl(url)
            }
        }
    }

    private fun scanSubnetForTablet() {
        if (scanning) return
        scanning = true
        try {
            val myIp = localIpv4() ?: return
            val prefix = myIp.substringBeforeLast('.')
            val workers = Executors.newFixedThreadPool(32)
            val tasks = (1..254).map { host ->
                val url = "http://$prefix.$host:8090"
                workers.submit<String?> {
                    runCatching {
                        val c = (URL("$url/ping").openConnection() as HttpURLConnection).apply {
                            connectTimeout = 350; readTimeout = 350
                        }
                        if (c.responseCode == 200) {
                            val body = c.inputStream.bufferedReader().readText()
                            c.disconnect()
                            if (body.contains("\"mylive\"")) url else null
                        } else { c.disconnect(); null }
                    }.getOrNull()
                }
            }
            val found = tasks.firstNotNullOfOrNull { runCatching { it.get() }.getOrNull() }
            workers.shutdownNow()
            if (found != null) saveUrl(found)
        } finally { scanning = false }
    }

    private fun pollLoop() {
        while (running) {
            val u = tabletUrl
            if (u.isEmpty()) {
                scanSubnetForTablet()
                updateState(current.copy(connected = false, title = "Searching Wi-Fi for Redmi Pad 2…"))
                sleepSafe(1800L)
                continue
            }
            val ok = runCatching {
                val c = (URL("$u/state?client=app").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1800; readTimeout = 2000
                }
                val code = c.responseCode
                if (code != 200) { c.disconnect(); throw Exception("HTTP $code") }
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                c.disconnect()
                lastFailCount = 0
                val st = BridgeState(
                    connected = true,
                    studioUrl = u,
                    studioName = j.optString("studio", "My Live"),
                    sourceMode = j.optString("sourceMode", "files"),
                    playing = j.optBoolean("playing", false),
                    index = j.optInt("index", 0),
                    count = j.optInt("count", 0),
                    title = j.optString("title", "No songs"),
                    positionMs = j.optLong("positionMs", 0L),
                    volume = j.optDouble("volume", 0.8).toFloat().coerceIn(0f, 1f),
                    ytPlaying = j.optBoolean("ytPlaying", false),
                    ytId = j.optString("ytId", ""),
                    ytTitle = j.optString("ytTitle", ""),
                    ytUrl = j.optString("ytUrl", ""),
                    ytIsPlaylist = j.optBoolean("ytIsPlaylist", false),
                    ytRev = j.optLong("ytRev", 0L)
                )
                main.post { applyExoSync(st) }
                updateState(st)
                true
            }.getOrDefault(false)

            if (!ok) {
                lastFailCount++
                main.post { player?.pause() }
                updateState(current.copy(connected = false, playing = false, ytPlaying = false, title = "Reconnecting to tablet…"))
                if (lastFailCount % 5 == 0) scanSubnetForTablet()
            }
            sleepSafe(950L)
        }
    }

    private fun applyExoSync(st: BridgeState) {
        val p = player ?: return
        if (st.sourceMode != "files" || st.count <= 0) {
            if (p.isPlaying) p.pause()
            return
        }
        p.volume = st.volume
        val wantUrl = "${st.studioUrl}/audio/${st.index}"
        if (st.index != curFileIdx || st.count != curFileCount || wantUrl != curFileUrl) {
            curFileIdx = st.index; curFileCount = st.count; curFileUrl = wantUrl
            p.setMediaItem(MediaItem.fromUri(wantUrl))
            p.prepare()
        }
        if (st.playing) {
            val drift = abs(p.currentPosition - st.positionMs)
            if (p.duration > 0 && drift > 1800L) p.seekTo(st.positionMs.coerceAtLeast(0L))
            if (!p.isPlaying) p.play()
        } else {
            if (p.isPlaying) p.pause()
        }
    }

    private fun updateState(st: BridgeState) {
        current = st
        main.post {
            onUpdate?.invoke(st)
            val txt = when {
                !st.connected -> "Searching Wi-Fi for Redmi Pad 2…"
                st.sourceMode == "youtube" -> "YouTube: ${st.ytTitle.ifEmpty { "Ready" }}"
                st.playing -> "Playing: ${st.title}"
                else -> "Connected • ${st.studioName}"
            }
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif(txt))
        }
    }

    private fun acquireLocks() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyLiveJbl::Audio").apply {
            setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L)
        }
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        val wifiMode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm.createWifiLock(wifiMode, "MyLiveJbl::Wifi").apply {
            setReferenceCounted(false); acquire()
        }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "MyLive JBL Playback", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotif(text: String): Notification {
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stopPi = PendingIntent.getService(this, 1, Intent(this, JblService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("MyLive JBL Receiver")
            .setContentText(text)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .build()
    }

    private fun startForegroundSafe(text: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, buildNotif(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, buildNotif(text))
        }
    }

    private fun sleepSafe(ms: Long) {
        runCatching { Thread.sleep(ms) }
    }

    private fun localIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    override fun onDestroy() {
        running = false
        instance = null
        onUpdate = null
        runCatching { udpSocket?.close() }
        pool.shutdownNow()
        main.post { runCatching { player?.release() }; player = null }
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        super.onDestroy()
    }
}
