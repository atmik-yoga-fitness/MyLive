package com.mylive

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Unified Obsidian & Luxury Gold studio palette. */
object Palette {
    const val BG = 0xFF0B0A0E.toInt()
    const val SURFACE = 0xFF141219.toInt()
    const val CARD = 0xFF1A1822.toInt()
    const val CARD_ALT = 0xFF23202D.toInt()
    const val BORDER = 0x38D4AF37.toInt()
    const val BORDER_STRONG = 0xAAD4AF37.toInt()
    const val GOLD = 0xFFD4AF37.toInt()
    const val GOLD_LIGHT = 0xFFF7E08A.toInt()
    const val GOLD_DARK = 0xFF9F7418.toInt()
    const val CREAM = 0xFFF5E6B8.toInt()
    const val MUTED = 0xFFA59B82.toInt()
    const val DARK_TEXT = 0xFF16130B.toInt()
    const val LIVE = 0xFF16A34A.toInt()
    const val LIVE_BG = 0xFF0F2E1A.toInt()
    const val WARN = 0xFFD97706.toInt()
    const val WARN_BG = 0xFF2F2009.toInt()
    const val ERROR = 0xFFDC2626.toInt()
    const val ERROR_BG = 0xFF331111.toInt()
    const val INFO = 0xFF3B82F6.toInt()
    const val YT = 0xFFEF4444.toInt()
    const val FB = 0xFF3B82F6.toInt()
    const val IG = 0xFFE1306C.toInt()
}

enum class Platform(
    val index: Int,
    val displayName: String,
    val shortName: String,
    val defaultUrl: String,
    val siteUrl: String,
    val brandColor: Int
) {
    YOUTUBE(0, "YouTube", "YT", "rtmps://a.rtmps.youtube.com:443/live2/", "https://studio.youtube.com", Palette.YT),
    FACEBOOK(1, "Facebook", "FB", "rtmps://live-api-s.facebook.com:443/rtmp/", "https://www.facebook.com/live/producer", Palette.FB),
    INSTAGRAM(2, "Instagram", "IG", "rtmps://live-upload.instagram.com:443/rtmp/", "https://www.instagram.com", Palette.IG);

    companion object {
        fun byIndex(i: Int): Platform = entries.first { it.index == i }
    }
}

enum class Scene(val label: String) {
    CAMERA("Camera"),
    INTRO("Intro"),
    BRB("BRB"),
    OUTRO("Ending")
}

enum class AudioMode(val id: String, val label: String, val summary: String) {
    JBL_PHONE(
        "jbl_phone",
        "JBL Phone (Wi-Fi)",
        "Best for JBL on a separate Android phone: zero-echo 48 kHz music synced over Wi-Fi to the JBL phone + crisp AirPods voice."
    ),
    JBL_MIC(
        "jbl_mic",
        "JBL Phone (Room Mic)",
        "When the Android phone plays Spotify/YouTube Music to JBL: AirPods voice + Redmi Pad 2 mic picks up JBL & students."
    ),
    STUDIO(
        "studio",
        "JBL on Tablet",
        "Voice from iPhone AirPods + music played straight from Redmi Pad 2 Bluetooth to JBL PartyBox."
    ),
    BACKUP(
        "backup",
        "Tablet Mic Backup",
        "Emergency failover: uses Redmi Pad 2 microphone + music playlist directly."
    );

    companion object {
        fun fromId(id: String?): AudioMode = entries.firstOrNull { it.id == id } ?: JBL_PHONE
    }
}

enum class QualityPreset(val id: String, val label: String, val width: Int, val height: Int, val bitrate: Int, val fps: Int) {
    SAVER("saver", "720p Saver (2.5 Mbps)", 1280, 720, 2_500_000, 30),
    BALANCED("balanced", "1080p Balanced (4 Mbps)", 1920, 1080, 4_000_000, 30),
    HIGH("high", "1080p High (6 Mbps)", 1920, 1080, 6_000_000, 30);

    companion object {
        fun fromId(id: String?): QualityPreset = entries.firstOrNull { it.id == id } ?: BALANCED
    }
}

data class PlaylistTrack(val uri: String, val title: String)

data class LiveEndReport(
    val durationSec: Long,
    val platformResults: List<Pair<Platform, String>>,
    val recordingPath: String?
)

/** In-memory timestamped log ring buffer for live troubleshooting. */
object AppLog {
    private const val MAX = 200
    private val entries = ArrayDeque<String>(MAX)
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile
    var onUpdate: (() -> Unit)? = null

    fun i(tag: String, msg: String) = add("INFO", tag, msg)
    fun w(tag: String, msg: String) = add("WARN", tag, msg)
    fun e(tag: String, msg: String, err: Throwable? = null) =
        add("ERR ", tag, if (err != null) "$msg: ${err.message ?: err.javaClass.simpleName}" else msg)

    private fun add(level: String, tag: String, msg: String) {
        val line = "${fmt.format(Date())} [$level][$tag] $msg"
        synchronized(entries) {
            if (entries.size >= MAX) entries.removeFirst()
            entries.addLast(line)
        }
        onUpdate?.invoke()
    }

    fun dump(): String = synchronized(entries) {
        if (entries.isEmpty()) "No log entries yet." else entries.joinToString("\n")
    }

    fun clear() = synchronized(entries) { entries.clear() }
}

/** Clean typed wrapper around SharedPreferences with backward-compatible keys. */
class Prefs(context: Context) {
    val sp: SharedPreferences = context.getSharedPreferences("mylive", Context.MODE_PRIVATE)

    fun str(key: String, def: String = ""): String = sp.getString(key, def) ?: def
    fun putStr(key: String, value: String) { sp.edit().putString(key, value).apply() }
    fun bool(key: String, def: Boolean = false): Boolean = sp.getBoolean(key, def)
    fun putBool(key: String, value: Boolean) { sp.edit().putBoolean(key, value).apply() }
    fun flt(key: String, def: Float = 0f): Float = sp.getFloat(key, def)
    fun putFlt(key: String, value: Float) { sp.edit().putFloat(key, value).apply() }
    fun int(key: String, def: Int = 0): Int = sp.getInt(key, def)
    fun putInt(key: String, value: Int) { sp.edit().putInt(key, value).apply() }
    fun lng(key: String, def: Long = 0L): Long = sp.getLong(key, def)
    fun putLng(key: String, value: Long) { sp.edit().putLong(key, value).apply() }
    fun remove(key: String) { sp.edit().remove(key).apply() }

    var vertical: Boolean
        get() = bool("vertical", false)
        set(v) = putBool("vertical", v)

    var cameraRotation: Int
        get() = int("camRot", 0)
        set(v) = putInt("camRot", ((v % 360) + 360) % 360)

    var phoneUrl: String
        get() = str("phone")
        set(v) = putStr("phone", v)

    var quality: QualityPreset
        get() = QualityPreset.fromId(str("quality", "balanced"))
        set(v) = putStr("quality", v.id)

    var audioMode: AudioMode
        get() = AudioMode.fromId(str("audioMode", if (phoneUrl.isNotEmpty()) "jbl_phone" else "backup"))
        set(v) = putStr("audioMode", v.id)

    var jblBridgeEnabled: Boolean
        get() = bool("jblBridge", true)
        set(v) = putBool("jblBridge", v)

    var jblBridgeMuteTablet: Boolean
        get() = bool("jblBridgeMuteTab", true)
        set(v) = putBool("jblBridgeMuteTab", v)

    var recordLocally: Boolean
        get() = bool("recordLocal", false)
        set(v) = putBool("recordLocal", v)

    var secureScreen: Boolean
        get() = bool("secureScreen", false)
        set(v) = putBool("secureScreen", v)

    var pinEnabled: Boolean
        get() = bool("pinEnabled", str("pin").isNotEmpty())
        set(v) = putBool("pinEnabled", v)

    // Platform helpers (backward-compatible with v1.x keys)
    fun urlKey(i: Int) = if (i == 2) "igurl" else "url$i"
    fun serverUrl(i: Int): String = str(urlKey(i)).ifEmpty { Platform.byIndex(i).defaultUrl }
    fun streamKey(i: Int): String = str("key$i")
    fun isPlatformOn(i: Int): Boolean = bool("on$i", streamKey(i).isNotEmpty() || (i == 1 && isFacebookAutoReady()) || (i == 2 && isInstagramAutoReady()))
    fun setPlatformOn(i: Int, on: Boolean) = putBool("on$i", on)

    fun sharedTitle(i: Int): String {
        val own = if (i < 0) "" else str("title$i")
        return own.ifEmpty { str("title") }
    }

    fun sharedThumb(i: Int): String {
        val own = if (i < 0) "" else str("thumb$i")
        return own.ifEmpty { str("thumb") }
    }

    fun visibility(i: Int): String = str("vis$i").ifEmpty {
        when (i) {
            0 -> "Public"
            1 -> "Public"
            else -> "Public"
        }
    }

    // YouTube auto state
    fun isYouTubeAutoReady(): Boolean = bool("ytConnected", false) && streamKey(0).isNotEmpty()

    // Facebook auto state
    fun isFacebookAutoReady(): Boolean = str("fbPage").isNotEmpty() && str("fbToken").isNotEmpty()

    // Instagram auto state (uses Meta Graph API v27.0)
    fun igToken(): String = str("igToken").ifEmpty { str("fbUserToken") }.ifEmpty { str("fbToken") }
    fun isInstagramAutoReady(): Boolean = str("igUserId").isNotEmpty() && igToken().isNotEmpty()

    // Active / scheduled broadcast IDs (persisted for crash recovery)
    var activeYtBroadcastId: String
        get() = str("activeYtId")
        set(v) = putStr("activeYtId", v)
    var activeFbLiveId: String
        get() = str("activeFbId")
        set(v) = putStr("activeFbId", v)
    var activeIgLiveId: String
        get() = str("activeIgId")
        set(v) = putStr("activeIgId", v)

    var scheduledYtBroadcastId: String
        get() = str("schedYtId")
        set(v) = putStr("schedYtId", v)
    var scheduledYtTime: Long
        get() = lng("schedYtTime", 0L)
        set(v) = putLng("schedYtTime", v)
    var scheduledFbLiveId: String
        get() = str("schedFbId")
        set(v) = putStr("schedFbId", v)
    var scheduledFbStreamUrl: String
        get() = str("schedFbUrl")
        set(v) = putStr("schedFbUrl", v)
    var scheduledFbTime: Long
        get() = lng("schedFbTime", 0L)
        set(v) = putLng("schedFbTime", v)

    // Branded Slate settings
    var studioName: String
        get() = str("studioName", "ATMIK YOGA & FITNESS")
        set(v) = putStr("studioName", v)
    var introTitle: String
        get() = str("introTitle", "Starting Soon")
        set(v) = putStr("introTitle", v)
    var introSubtitle: String
        get() = str("introSubtitle", "Find a quiet space, unroll your mat, and breathe")
        set(v) = putStr("introSubtitle", v)
    var introSeconds: Int
        get() = int("introSec", 8).coerceIn(3, 60)
        set(v) = putInt("introSec", v.coerceIn(3, 60))
    var brbTitle: String
        get() = str("brbTitle", "We'll Be Right Back")
        set(v) = putStr("brbTitle", v)
    var brbSubtitle: String
        get() = str("brbSubtitle", "Take a deep breath — resuming shortly")
        set(v) = putStr("brbSubtitle", v)
    var outroTitle: String
        get() = str("outroTitle", "Namaste • Thank You for Joining")
        set(v) = putStr("outroTitle", v)
    var outroSubtitle: String
        get() = str("outroSubtitle", "See you on the mat in our next live session")
        set(v) = putStr("outroSubtitle", v)
    var outroSeconds: Int
        get() = int("outroSec", 10).coerceIn(3, 60)
        set(v) = putInt("outroSec", v.coerceIn(3, 60))
    var slateImageUri: String
        get() = str("slateImg")
        set(v) = putStr("slateImg", v)
    var useSlateFallback: Boolean
        get() = bool("useSlateFallback", true)
        set(v) = putBool("useSlateFallback", v)

    // Music Playlist persistence (also migrates legacy single "music" URI)
    fun getPlaylist(): List<PlaylistTrack> {
        val raw = str("playlist")
        val list = mutableListOf<PlaylistTrack>()
        if (raw.isNotEmpty()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val u = o.optString("uri")
                    if (u.isNotEmpty()) list.add(PlaylistTrack(u, o.optString("title", "Track ${i + 1}")))
                }
            }
        }
        if (list.isEmpty()) {
            val legacy = str("music")
            if (legacy.isNotEmpty()) list.add(PlaylistTrack(legacy, "Background Music"))
        }
        return list
    }

    fun setPlaylist(tracks: List<PlaylistTrack>) {
        val arr = JSONArray()
        tracks.forEach { t -> arr.put(JSONObject().put("uri", t.uri).put("title", t.title)) }
        putStr("playlist", arr.toString())
        putStr("music", tracks.firstOrNull()?.uri.orEmpty())
    }
}
