package com.mylive.jbl

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Dedicated downloadable **MyLive JBL** companion app for the upstairs Android phone
 * Bluetooth-paired to the JBL PartyBox!
 * - Auto-discovers & auto-connects to the Redmi Pad 2 every single time (zero re-typing!).
 * - Plays **Saved Songs** cleanly in the background even when screen turns off (`JblService`).
 * - Plays **YouTube Songs / Playlists** via the official YouTube IFrame Player + 1-tap Open in YouTube App fallback!
 */
class MainActivity : Activity() {
    companion object {
        private const val REQ_UPLOAD = 10
    }

    private lateinit var statusBadge: TextView
    private lateinit var studioLabel: TextView
    private lateinit var trackLabel: TextView
    private lateinit var ytBox: LinearLayout
    private lateinit var ytWeb: WebView
    private lateinit var openYtBtn: Button
    private var lastYtId = ""
    private var lastYtRev = -1L
    private var lastYtPlaying = false
    private var lastYtVol = -1

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rounded(fill: Int, radius: Int = 14, stroke: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun btn(text: String, primary: Boolean = false, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 14f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        stateListAnimator = null
        setPadding(dp(12), dp(12), dp(12), dp(12))
        if (primary) {
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFFE3B94E.toInt(), 0xFFC99A2E.toInt(), 0xFF9B7114.toInt())).apply {
                cornerRadius = dp(12).toFloat()
            }
        } else {
            setTextColor(0xFF1E1B16.toInt())
            background = rounded(0xFFF1ECE0.toInt(), 12, 0xFFE3DAC4.toInt())
        }
        setOnClickListener { onClick() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        statusBadge = TextView(this).apply {
            text = "Searching Wi-Fi…"
            textSize = 12f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(0xFFB45309.toInt())
            background = rounded(0xFFFFF4E0.toInt(), 20, 0xFFB45309.toInt())
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        studioLabel = TextView(this).apply {
            text = "✦ MyLive JBL Receiver"
            textSize = 20f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(0xFF9B7114.toInt())
            gravity = Gravity.CENTER
        }
        trackLabel = TextView(this).apply {
            text = "Keep this phone paired to your JBL PartyBox"
            textSize = 15f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(0xFF1E1B16.toInt())
            gravity = Gravity.CENTER
        }

        ytWeb = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            webChromeClient = WebChromeClient()
            webViewClient = WebViewClient()
            loadDataWithBaseURL("https://www.youtube.com", YT_HTML, "text/html", "utf-8", null)
        }
        openYtBtn = btn("Open in YouTube App (if blocked)") {
            val u = JblService.current.ytUrl
            if (u.isNotEmpty()) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
        }
        ytBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(ytWeb, LinearLayout.LayoutParams(-1, dp(220)))
            addView(openYtBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }

        val card1 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(0xFFFFFFFF.toInt(), 18, 0xFFE3DAC4.toInt())
            setPadding(dp(18), dp(20), dp(18), dp(18))
            addView(studioLabel)
            addView(statusBadge, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10); bottomMargin = dp(10) })
            addView(trackLabel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            addView(ytBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(btn("⏮ Prev") { JblService.instance?.sendCommand("prev") }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                addView(btn("Play / Pause", primary = true) { JblService.instance?.sendCommand("toggle") }, LinearLayout.LayoutParams(0, -2, 1.5f).apply { rightMargin = dp(6) })
                addView(btn("Next ⏭") { JblService.instance?.sendCommand("next") }, LinearLayout.LayoutParams(0, -2, 1f))
            }, LinearLayout.LayoutParams(-1, -2))
        }

        val card2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFFFFFFFF.toInt(), 18, 0xFFE3DAC4.toInt())
            setPadding(dp(18), dp(16), dp(18), dp(16))
            addView(btn("Scan Tablet QR Code", primary = true) { scanQr() }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            addView(btn("Auto-Find Redmi Pad 2") {
                startService(Intent(this@MainActivity, JblService::class.java).setAction(JblService.ACTION_SCAN_NOW))
                toast("Searching Wi-Fi for Redmi Pad 2…")
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            addView(btn("+ Send Song File to Tablet") {
                runCatching {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*"), REQ_UPLOAD)
                }.onFailure { toast("No file picker found") }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            addView(btn("Open Bluetooth Settings (JBL)") {
                runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            }, LinearLayout.LayoutParams(-1, -2))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF8F5EE.toInt())
            setPadding(dp(16), dp(22), dp(16), dp(22))
            addView(card1, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
            addView(card2, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(ScrollView(this).apply { addView(root) })

        // Start foreground auto-discovery service right away!
        startForegroundService(Intent(this, JblService::class.java))
        JblService.onUpdate = { st -> renderState(st) }
        renderState(JblService.current)
    }

    private fun renderState(st: BridgeState) {
        if (!st.connected) {
            statusBadge.text = "Searching Wi-Fi…"
            statusBadge.setTextColor(0xFFB45309.toInt())
            statusBadge.background = rounded(0xFFFFF4E0.toInt(), 20, 0xFFB45309.toInt())
            trackLabel.text = st.title
            return
        }
        statusBadge.text = if (st.sourceMode == "youtube") "● Connected • YouTube Mode" else "● Connected • Saved Songs"
        statusBadge.setTextColor(0xFF15803D.toInt())
        statusBadge.background = rounded(0xFFEAFBF0.toInt(), 20, 0xFF15803D.toInt())
        studioLabel.text = "✦ ${st.studioName}"

        if (st.sourceMode == "youtube") {
            trackLabel.text = if (st.ytId.isNotEmpty()) "YouTube: ${st.ytTitle}" else "Pick a YouTube link on the tablet"
            ytBox.visibility = if (st.ytId.isNotEmpty()) View.VISIBLE else View.GONE
            if (st.ytId.isNotEmpty()) {
                if (st.ytId != lastYtId || st.ytRev != lastYtRev) {
                    lastYtId = st.ytId; lastYtRev = st.ytRev; lastYtPlaying = st.ytPlaying
                    val safeId = st.ytId.replace(Regex("[^a-zA-Z0-9_-]"), "")
                    ytWeb.evaluateJavascript("loadTrack('$safeId', ${st.ytIsPlaylist}, ${st.ytPlaying});", null)
                }
                val volInt = (st.volume * 100).toInt().coerceIn(0, 100)
                if (volInt != lastYtVol) {
                    lastYtVol = volInt
                    ytWeb.evaluateJavascript("setVol($volInt);", null)
                }
                if (st.ytPlaying != lastYtPlaying) {
                    lastYtPlaying = st.ytPlaying
                    ytWeb.evaluateJavascript(if (st.ytPlaying) "playNow();" else "pauseNow();", null)
                }
            }
        } else {
            ytBox.visibility = View.GONE
            if (lastYtPlaying) {
                lastYtPlaying = false
                ytWeb.evaluateJavascript("pauseNow();", null)
            }
            trackLabel.text = if (st.count > 0) "${st.index + 1}/${st.count} — ${st.title}${if (st.playing) " ♪" else " (Paused)"}" else "No saved songs yet"
        }
    }

    private fun scanQr() {
        GmsBarcodeScanning.getClient(this).startScan()
            .addOnSuccessListener { code ->
                val raw = code.rawValue.orEmpty().trim()
                if (raw.startsWith("http://") || raw.startsWith("https://")) {
                    startService(Intent(this, JblService::class.java).setAction(JblService.ACTION_SET_URL).putExtra(JblService.EXTRA_URL, raw))
                    toast("Connected to tablet ✓")
                } else {
                    toast("Scan the JBL QR shown inside My Live → Sound")
                }
            }.addOnFailureListener {
                toast("QR scanner unavailable — tap Auto-Find Redmi Pad 2")
            }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_UPLOAD || resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        val tabletUrl = JblService.current.studioUrl
        if (tabletUrl.isEmpty()) { toast("Connect to Redmi Pad 2 first"); return }
        val name = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: "song.mp3"
        toast("Sending $name to tablet…")
        Thread {
            runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw Exception("Cannot read file")
                val conn = (URL("$tabletUrl/upload?client=app&name=${URLEncoder.encode(name, "UTF-8")}").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setFixedLengthStreamingMode(bytes.size)
                    connectTimeout = 5000; readTimeout = 15000
                }
                conn.outputStream.use { it.write(bytes) }
                val code = conn.responseCode
                conn.disconnect()
                runOnUiThread { toast(if (code == 200) "Song sent to tablet ✓" else "Upload failed ($code)") }
            }.onFailure { runOnUiThread { toast("Upload error: ${it.message}") } }
        }.start()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        JblService.onUpdate = null
        runCatching { ytWeb.destroy() }
        super.onDestroy()
    }

    private val YT_HTML = """
<!DOCTYPE html><html><body style="margin:0;background:#000">
<div id="p" style="width:100%;height:100vh"></div>
<script src="https://www.youtube.com/iframe_api"></script>
<script>
let player=null, ready=false, pending=null;
function onYouTubeIframeAPIReady(){
  player=new YT.Player('p',{height:'100%',width:'100%',playerVars:{autoplay:0,playsinline:1,rel:0},
    events:{onReady:()=>{ready=true; if(pending){loadTrack(pending.id,pending.pl,pending.play); pending=null;}}}});
}
function loadTrack(id,pl,play){
  if(!ready||!player){pending={id,pl,play};return;}
  if(pl){
    if(play) player.loadPlaylist({listType:'playlist',list:id});
    else player.cuePlaylist({listType:'playlist',list:id});
  } else {
    if(play) player.loadVideoById(id);
    else player.cueVideoById(id);
  }
}
function playNow(){if(ready&&player) player.playVideo();}
function pauseNow(){if(ready&&player) player.pauseVideo();}
function setVol(v){if(ready&&player) player.setVolume(v);}
</script></body></html>
""".trimIndent()
}
