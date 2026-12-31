package com.mylive

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bright, warm sunlit ivory & studio gold palette — crisp, friendly, and effortless to read. */
object Palette {
    const val BG = 0xFFF8F5EE.toInt()          // Sunlit warm ivory
    const val SURFACE = 0xFFFFFFFF.toInt()     // Pure crisp white
    const val CARD = 0xFFFFFFFF.toInt()        // Crisp white card
    const val CARD_ALT = 0xFFF1ECE0.toInt()    // Soft warm stone surface
    const val GOLD_TINT = 0xFFFFF8E1.toInt()   // Soft sunlit gold highlight
    const val BORDER = 0xFFE3DAC4.toInt()      // Clean warm divider
    const val BORDER_STRONG = 0xFFC99A2E.toInt()
    const val GOLD = 0xFFC99A2E.toInt()        // Rich readable studio gold
    const val GOLD_LIGHT = 0xFFE3B94E.toInt()
    const val GOLD_DARK = 0xFF9B7114.toInt()
    const val CREAM = 0xFF1E1B16.toInt()       // Primary readable dark espresso text
    const val MUTED = 0xFF6B6353.toInt()       // Friendly secondary warm gray
    const val DARK_TEXT = 0xFFFFFFFF.toInt()   // High-contrast white text on gold/dark pills
    const val LIVE = 0xFF15803D.toInt()        // Clear forest green
    const val LIVE_BG = 0xFFEAFBF0.toInt()     // Soft mint green tint
    const val WARN = 0xFFB45309.toInt()        // Clear amber
    const val WARN_BG = 0xFFFFF4E0.toInt()     // Soft warm amber tint
    const val ERROR = 0xFFDC2626.toInt()       // Clear coral red
    const val ERROR_BG = 0xFFFEECEC.toInt()    // Soft blush tint
    const val INFO = 0xFF2563EB.toInt()        // Clear royal blue
    const val INFO_BG = 0xFFEEF4FF.toInt()     // Soft sky blue tint
    const val YT = 0xFFDC2626.toInt()
    const val FB = 0xFF2563EB.toInt()
    const val IG = 0xFFDB2777.toInt()
    // Dark cinema colors reserved ONLY for viewer-facing video slates (Intro / BRB / Ending)
    const val SLATE_BG = 0xFF141118.toInt()
    const val SLATE_TEXT = 0xFFF6E7BD.toInt()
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
    INTRO("Welcome"),
    BRB("Pause"),
    OUTRO("Ending")
}

/**
 * Three clear video framing modes:
 * - WIDE_16_9: Standard landscape 1920x1080 (best for YouTube & Facebook wide lives).
 * - WIDE_IN_TALL: Full uncropped 16:9 wide camera centered inside a 9:16 vertical screen!
 *   Ideal when going live on Instagram + YouTube/Facebook together — nobody gets cropped!
 * - TALL_9_16: Full-screen vertical 1080x1920 (YouTube Shorts Live, Facebook Reels, Instagram Reels!).
 */
enum class ShapeMode(val id: String, val shortLabel: String, val label: String, val desc: String, val isVerticalOutput: Boolean) {
    WIDE_16_9(
        "wide",
        "Wide 16:9",
        "Wide (16:9)",
        "Normal wide TV/laptop view. Best for YouTube & Facebook.",
        false
    ),
    WIDE_IN_TALL(
        "wide_in_tall",
        "Wide in Tall",
        "Wide inside Tall",
        "Full 16:9 wide picture inside a vertical 9:16 screen. Best for Instagram + YouTube together!",
        true
    ),
    TALL_9_16(
        "tall",
        "Shorts 9:16",
        "Tall (Shorts / Reels)",
        "Full vertical screen for YouTube Shorts, Facebook Reels & Instagram Reels.",
        true
    );

    companion object {
        fun fromId(id: String?, legacyVertical: Boolean): ShapeMode =
            entries.firstOrNull { it.id == id } ?: if (legacyVertical) TALL_9_16 else WIDE_IN_TALL
    }
}

enum class AudioMode(val id: String, val label: String, val summary: String) {
    JBL_PHONE(
        "jbl_phone",
        "JBL Android Phone",
        "Best for your setup! Tablet stays silent downstairs while the upstairs Android phone plays songs on JBL and online viewers hear clean music + teacher's AirPods voice."
    ),
    JBL_MIC(
        "jbl_mic",
        "Room Mic (Spotify)",
        "Only use if this tablet is sitting near the JBL speaker in the yoga room."
    ),
    STUDIO(
        "studio",
        "JBL on Tablet",
        "Use only if the JBL PartyBox is Bluetooth-connected directly to this Redmi Pad 2."
    ),
    BACKUP(
        "backup",
        "Tablet Mic Backup",
        "Emergency backup: uses this tablet's own microphone if the iPhone AirPods stop."
    );

    companion object {
        fun fromId(id: String?): AudioMode = entries.firstOrNull { it.id == id } ?: JBL_PHONE
    }
}

enum class QualityPreset(val id: String, val label: String, val width: Int, val height: Int, val bitrate: Int, val fps: Int) {
    SAVER("saver", "720p Smooth (2.5 Mbps)", 1280, 720, 2_500_000, 30),
    BALANCED("balanced", "1080p Clear (4 Mbps)", 1920, 1080, 4_000_000, 30),
    HIGH("high", "1080p Ultra (6 Mbps)", 1920, 1080, 6_000_000, 30);

    companion object {
        fun fromId(id: String?): QualityPreset = entries.firstOrNull { it.id == id } ?: BALANCED
    }
}

data class PlaylistTrack(val uri: String, val title: String)

/** Saved 1-tap studio preset grouping title, description, thumbnail, shape, platforms & songs. */
data class ClassPreset(
    val id: String,
    val name: String,
    val title: String,
    val description: String,
    val thumbUri: String = "",
    val shapeModeId: String = ShapeMode.WIDE_IN_TALL.id,
    val musicSourceMode: String = "files",
    val fileTracks: List<PlaylistTrack> = emptyList(),
    val ytTracks: List<YouTubeTrack> = emptyList(),
    val platforms: List<Int> = listOf(0, 1, 2)
)

data class YouTubeTrack(
    val id: String,          // 11-char video ID or playlist ID
    val title: String,
    val url: String,
    val isPlaylist: Boolean = false
) {
    companion object {
        fun parseUrl(raw: String, customTitle: String = ""): YouTubeTrack? {
            val url = raw.trim()
            if (url.isEmpty()) return null
            val listId = Regex("[?&]list=([a-zA-Z0-9_-]{10,})").find(url)?.groupValues?.get(1)
            val vidId = Regex("(?:youtu\\.be/|youtube\\.com/(?:watch\\?(?:.*&)?v=|shorts/|embed/|live/)|music\\.youtube\\.com/watch\\?(?:.*&)?v=)([a-zA-Z0-9_-]{11})")
                .find(url)?.groupValues?.get(1)
            return when {
                vidId != null -> YouTubeTrack(
                    id = vidId,
                    title = customTitle.trim().ifEmpty { "YouTube Track ($vidId)" },
                    url = url,
                    isPlaylist = false
                )
                listId != null -> YouTubeTrack(
                    id = listId,
                    title = customTitle.trim().ifEmpty { "YouTube Playlist" },
                    url = url,
                    isPlaylist = true
                )
                Regex("^[a-zA-Z0-9_-]{11}$").matches(url) -> YouTubeTrack(
                    id = url,
                    title = customTitle.trim().ifEmpty { "YouTube Track ($url)" },
                    url = "https://www.youtube.com/watch?v=$url",
                    isPlaylist = false
                )
                else -> null
            }
        }
    }
}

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

    @Volatile var onUpdate: (() -> Unit)? = null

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
        if (entries.isEmpty()) "No events recorded yet." else entries.joinToString("\n")
    }

    fun clear() = synchronized(entries) { entries.clear() }
}

/** Clean typed wrapper around SharedPreferences (100% backward-compatible with v1 & v2). */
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

    var shapeMode: ShapeMode
        get() = ShapeMode.fromId(str("shapeMode").ifEmpty { null }, bool("vertical", false))
        set(v) {
            putStr("shapeMode", v.id)
            putBool("vertical", v.isVerticalOutput)
        }

    var vertical: Boolean
        get() = shapeMode.isVerticalOutput
        set(v) { shapeMode = if (v) ShapeMode.TALL_9_16 else ShapeMode.WIDE_16_9 }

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
        get() = AudioMode.fromId(str("audioMode", "jbl_phone"))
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

    // Platform helpers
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

    fun visibility(i: Int): String = str("vis$i").ifEmpty { "Public" }

    fun isYouTubeAutoReady(): Boolean = bool("ytConnected", false) && streamKey(0).isNotEmpty()
    fun isFacebookAutoReady(): Boolean = str("fbPage").isNotEmpty() && str("fbToken").isNotEmpty()
    fun igToken(): String = str("igToken").ifEmpty { str("fbUserToken") }.ifEmpty { str("fbToken") }
    fun isInstagramAutoReady(): Boolean = str("igUserId").isNotEmpty() && igToken().isNotEmpty()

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

    fun getPlaylist(): List<PlaylistTrack> {
        val raw = str("playlist")
        val list = mutableListOf<PlaylistTrack>()
        if (raw.isNotEmpty()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val u = o.optString("uri")
                    if (u.isNotEmpty()) list.add(PlaylistTrack(u, o.optString("title", "Song ${i + 1}")))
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

    var musicSourceMode: String
        get() = str("musicSrcMode", "files").let { if (it == "youtube") "youtube" else "files" }
        set(v) = putStr("musicSrcMode", if (v == "youtube") "youtube" else "files")

    fun getYouTubeTracks(): List<YouTubeTrack> {
        val raw = str("ytTracks")
        if (raw.isEmpty()) return emptyList()
        val list = mutableListOf<YouTubeTrack>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                val url = o.optString("url")
                if (id.isNotEmpty() && url.isNotEmpty()) {
                    list.add(YouTubeTrack(id, o.optString("title", "YouTube ${i + 1}"), url, o.optBoolean("pl", false)))
                }
            }
        }
        return list
    }

    fun setYouTubeTracks(tracks: List<YouTubeTrack>) {
        val arr = JSONArray()
        tracks.forEach { t ->
            arr.put(JSONObject().put("id", t.id).put("title", t.title).put("url", t.url).put("pl", t.isPlaylist))
        }
        putStr("ytTracks", arr.toString())
    }

    var activePresetId: String
        get() = str("activePresetId")
        set(v) = putStr("activePresetId", v)

    fun getClassPresets(): List<ClassPreset> {
        val raw = str("classPresets")
        if (raw.isEmpty()) {
            // Friendly starter presets ready to customize with your own thumbnail & songs!
            val defaults = listOf(
                ClassPreset(
                    id = "meditation",
                    name = "Meditation",
                    title = "Morning Guided Meditation • Peace & Breath",
                    description = "Join Atmik Yoga & Fitness for a calm guided meditation and breathing session. Find a quiet spot, sit comfortably, and breathe deeply.",
                    shapeModeId = ShapeMode.WIDE_IN_TALL.id,
                    platforms = listOf(0, 1, 2)
                ),
                ClassPreset(
                    id = "zumba",
                    name = "Zumba",
                    title = "Live Zumba Fitness Party • Full Energy",
                    description = "High-energy live Zumba dance workout with Atmik Yoga & Fitness! Grab water, clear space, and move to the rhythm.",
                    shapeModeId = ShapeMode.WIDE_IN_TALL.id,
                    platforms = listOf(0, 1, 2)
                ),
                ClassPreset(
                    id = "yoga",
                    name = "Yoga Flow",
                    title = "Atmik Yoga Flow • Live Class",
                    description = "Welcome to Atmik Yoga & Fitness live session. Unroll your mat, listen to your body, and enjoy your practice.",
                    shapeModeId = ShapeMode.WIDE_IN_TALL.id,
                    platforms = listOf(0, 1, 2)
                )
            )
            setClassPresets(defaults)
            return defaults
        }
        val list = mutableListOf<ClassPreset>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val fList = mutableListOf<PlaylistTrack>()
                o.optJSONArray("files")?.let { fa ->
                    for (j in 0 until fa.length()) {
                        val fo = fa.getJSONObject(j)
                        val u = fo.optString("uri")
                        if (u.isNotEmpty()) fList.add(PlaylistTrack(u, fo.optString("title", "Song ${j + 1}")))
                    }
                }
                val yList = mutableListOf<YouTubeTrack>()
                o.optJSONArray("yt")?.let { ya ->
                    for (j in 0 until ya.length()) {
                        val yo = ya.getJSONObject(j)
                        val id = yo.optString("id")
                        val url = yo.optString("url")
                        if (id.isNotEmpty() && url.isNotEmpty()) {
                            yList.add(YouTubeTrack(id, yo.optString("title", "YouTube ${j + 1}"), url, yo.optBoolean("pl", false)))
                        }
                    }
                }
                val pList = mutableListOf<Int>()
                o.optJSONArray("platforms")?.let { pa ->
                    for (j in 0 until pa.length()) pList.add(pa.getInt(j))
                }
                list.add(
                    ClassPreset(
                        id = o.getString("id"),
                        name = o.optString("name", "Preset ${i + 1}"),
                        title = o.optString("title", ""),
                        description = o.optString("desc", ""),
                        thumbUri = o.optString("thumb", ""),
                        shapeModeId = o.optString("shape", ShapeMode.WIDE_IN_TALL.id),
                        musicSourceMode = o.optString("src", "files"),
                        fileTracks = fList,
                        ytTracks = yList,
                        platforms = if (pList.isEmpty()) listOf(0, 1, 2) else pList
                    )
                )
            }
        }
        return list
    }

    fun setClassPresets(presets: List<ClassPreset>) {
        val arr = JSONArray()
        presets.forEach { p ->
            val fa = JSONArray().apply {
                p.fileTracks.forEach { t -> put(JSONObject().put("uri", t.uri).put("title", t.title)) }
            }
            val ya = JSONArray().apply {
                p.ytTracks.forEach { t -> put(JSONObject().put("id", t.id).put("title", t.title).put("url", t.url).put("pl", t.isPlaylist)) }
            }
            val pa = JSONArray().apply { p.platforms.forEach { put(it) } }
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("title", p.title)
                    .put("desc", p.description)
                    .put("thumb", p.thumbUri)
                    .put("shape", p.shapeModeId)
                    .put("src", p.musicSourceMode)
                    .put("files", fa)
                    .put("yt", ya)
                    .put("platforms", pa)
            )
        }
        putStr("classPresets", arr.toString())
    }
}
