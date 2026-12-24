package com.mylive

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.*
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.AudioFileSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.sources.video.VideoFileSource
import com.pedro.library.multiple.MultiStream
import com.pedro.library.multiple.MultiType

class MainActivity : Activity() {
    companion object { private var unlocked = false }
    private val vertical get() = prefs.getBoolean("vertical", false)
    private lateinit var stream: MultiStream
    private lateinit var status: TextView
    private lateinit var liveButton: Button
    private lateinit var setupButtons: List<Button>
    private val prefs by lazy { getSharedPreferences("mylive", MODE_PRIVATE) }
    private val names = arrayOf("YouTube", "Facebook", "Instagram")
    private val states = arrayOf("off", "off", "off")
    private var active = listOf<Int>()
    private var phase = "idle" // idle, intro, live, outro
    private var introVideo: VideoFileSource? = null
    private var introAudio: AudioFileSource? = null
    private var introRestarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) askPin()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, results: IntArray) {
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) askPin() else finish()
    }

    private fun hash(pin: String) = java.security.MessageDigest.getInstance("SHA-256")
        .digest("mylive:$pin".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun askPin() {
        if (unlocked) { build(); return }
        val saved = prefs.getString("pin", null)
        ask(if (saved == null) "Create a PIN (4 digits or more)" else "Enter your PIN", 1) { pin ->
            val ok = if (saved == null) pin.length >= 4 else saved == hash(pin) || saved == pin
            if (ok) { prefs.edit().putString("pin", hash(pin)).apply(); unlocked = true; build() } else askPin()
        }
    }

    /** kind: 0 = text, 1 = PIN, 2 = hidden key */
    private fun ask(title: String, kind: Int, initial: String = "", done: (String) -> Unit) {
        val input = EditText(this)
        input.inputType = when (kind) {
            1 -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            2 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        input.setText(initial); input.setSelection(input.text.length)
        input.hint = listOf("Type or paste here", "PIN", "Paste your key here")[kind]
        input.textSize = 18f; input.setTextColor(cream); input.setHintTextColor(0x80F5E6B8.toInt())
        input.background = shape(0xFF0E0D11.toInt(), 0xFF17161A.toInt()).apply { cornerRadius = dp(14).toFloat(); setStroke(dp(2), gold) }
        input.setPadding(dp(18), dp(16), dp(18), dp(16))
        input.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(4)); addView(input, -1, -2) }
        if (kind != 0) box.addView(CheckBox(this).apply {
            text = "Show what I type"; setTextColor(cream)
            setOnCheckedChangeListener { _, on ->
                input.transformationMethod = if (on) null else android.text.method.PasswordTransformationMethod.getInstance()
                input.setSelection(input.text.length)
            }
        })
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(box).setCancelable(kind != 1)
            .setPositiveButton("SAVE") { _, _ -> done(input.text.toString().trim()) }.create()
        input.setOnEditorActionListener { _, _, _ -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); true }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show(); input.requestFocus()
    }

    private fun shape(vararg colors: Int) = android.graphics.drawable.GradientDrawable(
        android.graphics.drawable.GradientDrawable.Orientation.TL_BR, colors).apply { cornerRadius = 36f }

    private val gold = 0xFFD4AF37.toInt()
    private val cream = 0xFFF5E6B8.toInt()
    private lateinit var demoBox: LinearLayout
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(text: String, primary: Boolean = false, action: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; textSize = 14f; minHeight = dp(48)
        setTextColor(if (primary) 0xFF141210.toInt() else cream)
        background = (if (primary) shape(0xFFF7E08A.toInt(), gold, 0xFFA67C1B.toInt()) else shape(0xFF211F25.toInt(), 0xFF17161A.toInt()))
            .apply { cornerRadius = dp(12).toFloat(); if (!primary) setStroke(dp(1), 0x66D4AF37) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) }
        setOnClickListener { action() }
    }

    private fun label(text: String, size: Float = 14f) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(cream); setPadding(dp(4), dp(10), dp(4), dp(4))
    }

    private fun page(title: String, vararg views: android.view.View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; visibility = android.view.View.GONE
        addView(label(title, 17f)); views.forEach { addView(it) }
    }

    private fun shared(kind: String, i: Int): String {
        val own = if (i < 0) "" else prefs.getString("$kind$i", "").orEmpty()
        return own.ifEmpty { prefs.getString(kind, "").orEmpty() }
    }

    /** i = -1 means the same title and thumbnail for all three. */
    private fun details(i: Int) {
        val name = if (i < 0) "All platforms" else listOf("YouTube", "Facebook", "Instagram")[i]
        val id = if (i < 0) "" else "$i"
        val items = mutableListOf("Write title", "Choose thumbnail")
        if (i >= 0) items.addAll(listOf("Use the shared title and thumbnail", "Copy title and open $name"))
        AlertDialog.Builder(this).setTitle("$name: ${shared("title", i).ifEmpty { "no title yet" }}")
            .setItems(items.toTypedArray()) { _, n ->
                when (n) {
                    0 -> ask("$name title", 0, shared("title", i)) { prefs.edit().putString("title$id", it).apply(); toast("Title saved") }
                    1 -> pick(if (i < 0) 20 else 21 + i)
                    2 -> { prefs.edit().remove("title$id").remove("thumb$id").apply(); toast("Using the shared ones") }
                    else -> {
                        getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("title", shared("title", i)))
                        toast("Title copied. Paste it there and set who can watch")
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(listOf("https://studio.youtube.com",
                            "https://www.facebook.com/live/producer", "https://www.instagram.com")[i])))
                    }
                }
            }.show()
    }

    /** A private picture of how the live may look. Nothing is sent anywhere. */
    private fun demo(kind: Int) {
        demoBox.removeAllViews()
        demoBox.visibility = if (kind < 0) android.view.View.GONE else android.view.View.VISIBLE
        if (kind < 0) return
        val top = listOf("● LIVE   YouTube style", "Your Page  ● LIVE   Facebook style", "◯ your_name  LIVE  👁 1   Instagram style")[kind]
        val title = shared("title", kind).ifEmpty { "Your live title" }
        val bottom = listOf("$title\n1 watching    👍   👎   ↗ Share\nChat…",
            "$title\n👍 Like    💬 Comment    ↗ Share", "$title\nAdd a comment…      ♡    ✈")[kind]
        fun bar(t: String) = label(t, 16f).apply { setTextColor(-1); setBackgroundColor(0xAA000000.toInt()); setPadding(dp(16), dp(12), dp(72), dp(12)) }
        demoBox.addView(bar("$top\nDEMO: only on this tablet"), LinearLayout.LayoutParams(-1, -2))
        val thumb = shared("thumb", kind)
        if (thumb.isNotEmpty()) demoBox.addView(ImageView(this).apply { setImageURI(Uri.parse(thumb)) }, LinearLayout.LayoutParams(dp(200), dp(112)))
        demoBox.addView(android.view.View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        demoBox.addView(bar(bottom), LinearLayout.LayoutParams(-1, -2))
    }

    private fun key(i: Int, page: String) {
        AlertDialog.Builder(this).setTitle("${names[i]} stream key (one time)")
            .setMessage("1. Tap OPEN PAGE and copy the stream key.\n2. Come back and tap PASTE.")
            .setPositiveButton("PASTE") { _, _ ->
                val clip = getSystemService(android.content.ClipboardManager::class.java).primaryClip
                val text = clip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
                if (text.length < 8 || text.contains(' ') || text.startsWith("http")) toast("That is not a stream key. Copy it again")
                else { prefs.edit().putString("key$i", text).apply(); toast("${names[i]} key saved") }
            }
            .setNeutralButton("OPEN PAGE") { _, _ -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
            .setNegativeButton("TYPE IT") { _, _ -> ask("${names[i]} key (empty = skip)", 2) { prefs.edit().putString("key$i", it).apply() } }
            .show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun phoneAddress() = ask("iPhone address (type once, e.g. 192.168.1.20)", 0, prefs.getString("phone", "").orEmpty()) {
        val url = if (it.isEmpty() || it.startsWith("rtsp://")) it else "rtsp://admin:admin@$it:8554/live"
        prefs.edit().putString("phone", url).apply(); Levels.voice = if (url.isEmpty()) 1f else 0f; recreate()
    }

    private fun scanQr() {
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this).startScan()
            .addOnSuccessListener { code ->
                val text = code.rawValue.orEmpty()
                val link = Regex("rtsp://[^\\s\"'<>]+").find(text)?.value
                val ip = Regex("(?:\\d{1,3}\\.){3}\\d{1,3}").find(text)?.value
                val url = link ?: ip?.let { "rtsp://admin:admin@$it:8554/live" }
                if (url == null) { toast("This QR has no address. Searching the Wi-Fi instead"); findPhone() }
                else { prefs.edit().putString("phone", url).apply(); recreate() }
            }
            .addOnFailureListener { toast("Scanner not ready. Check internet and try again") }
    }

    /** If the iPhone got a new IP number, search this Wi-Fi and save the new one. */
    private fun findPhone() {
        val saved = prefs.getString("phone", "").orEmpty()
        val url = saved.ifEmpty { "rtsp://admin:admin@0.0.0.0:8554/live" }
        Thread {
            try {
                val uri = java.net.URI(url)
                val host = uri.host ?: return@Thread
                val port = if (uri.port > 0) uri.port else 554
                fun open(ip: String) = try { java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, port), 700) }; true } catch (e: Exception) { false }
                if (open(host)) return@Thread
                val mine = java.net.NetworkInterface.getNetworkInterfaces().toList()
                    .filter { it.name.startsWith("wlan") || it.name.startsWith("ap") }
                    .flatMap { it.inetAddresses.toList() }
                    .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress ?: return@Thread
                val pool = java.util.concurrent.Executors.newFixedThreadPool(40)
                val found = (1..254).map { n -> mine.substringBeforeLast('.') + ".$n" }
                    .map { ip -> pool.submit<String?> { if (open(ip)) ip else null } }.mapNotNull { it.get() }
                pool.shutdown()
                runOnUiThread {
                    if (found.size == 1 && phase == "idle") {
                        prefs.edit().putString("phone", url.replace("@$host", "@${found[0]}").replace("//$host", "//${found[0]}")).apply()
                        toast("iPhone connected"); if (saved.isEmpty()) recreate() else camera()
                    } else if (found.isEmpty() && saved.isNotEmpty()) toast("iPhone not found. Start the camera app on it")
                }
            } catch (e: Exception) { runOnUiThread { toast("iPhone search failed: ${e.message}") } }
        }.start()
    }

    private fun build() {
        requestedOrientation = if (vertical) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        Levels.voice = prefs.getFloat("voice", if (prefs.getString("phone", "").isNullOrEmpty()) 1f else 0f)
        Levels.phone = prefs.getFloat("phoneVol", 1f)
        Levels.music = prefs.getFloat("musicVol", 0.3f)
        stream = MultiStream(this, arrayOf(checker(0), checker(1), checker(2)), null, null, null)
        if (!stream.prepareVideo(1920, 1080, 4_500_000, rotation = if (vertical) 90 else 0) || !stream.prepareAudio(48000, true, 128_000)) {
            Toast.makeText(this, "This tablet could not start the video encoder", Toast.LENGTH_LONG).show(); finish(); return
        }
        val preview = SurfaceView(this)
        status = label("", 14f).apply { background = shape(0xFF1C1A20.toInt(), 0xFF121115.toInt()).apply { setStroke(dp(1), gold) }; setPadding(dp(14), dp(10), dp(14), dp(10)) }
        liveButton = button("GO LIVE", true) { if (phase == "idle") goLive() else confirmEnd() }.apply { textSize = 20f; minHeight = dp(60) }
        val shapeButton = button(if (vertical) "Shape: Vertical (change)" else "Shape: Horizontal (change)") { prefs.edit().putBoolean("vertical", !vertical).apply(); recreate() }
        val connect = listOf(button("Scan iPhone QR") { scanQr() }, button("Find iPhone automatically") { findPhone() }, button("Type iPhone address") { phoneAddress() })
        val accounts = listOf(button("YouTube key") { key(0, "https://studio.youtube.com/channel/UC/livestreaming") },
            button("Facebook key") { key(1, "https://www.facebook.com/live/producer") },
            button("Instagram URL + key") {
                ask("Paste Instagram stream URL", 0, prefs.getString("igurl", "").orEmpty()) { url ->
                    ask("Paste Instagram stream key (empty = skip)", 2) { prefs.edit().putString("igurl", url).putString("key2", it).apply() }
                }
            })
        val videos = listOf(button("Choose intro") { pick(10) }, button("Choose outro") { pick(11) }, button("Choose music file") { pick(12) })
        setupButtons = listOf(shapeButton) + connect + accounts + videos
        val pages = listOf(
            page("Camera", shapeButton, *connect.toTypedArray(), label("Videos and music"), *videos.toTypedArray()),
            page("Accounts", *accounts.toTypedArray()),
            page("Sound", button("Mute / unmute all") { Levels.muted = !Levels.muted; show() },
                slider("iPhone (voice + speaker music)", Levels.phone, "phoneVol") { Levels.phone = it },
                slider("Tablet / earbud mic", Levels.voice, "voice") { Levels.voice = it },
                slider("Music file", Levels.music, "musicVol") { Levels.music = it },
                button("Earbud mic on / off") { earbud() }),
            page("Private demo", button("YouTube look") { demo(0) }, button("Facebook look") { demo(1) },
                button("Instagram look") { demo(2) }, button("Close demo") { demo(-1) },
                label("Watch a real live"), button("Open YouTube") { watch("https://studio.youtube.com") },
                button("Open Facebook") { watch("https://www.facebook.com/live/producer") },
                button("Open Instagram") { watch("https://www.instagram.com") }),
            page("Before you go live", button("YouTube: public or private") { audience(0) }, button("Facebook: who can watch") { audience(1) },
                button("Instagram: who can watch") { audience(2) }, label("Titles and thumbnails"), button("Same for all") { details(-1) }, button("YouTube") { details(0) },
                button("Facebook") { details(1) }, button("Instagram") { details(2) }),
            page("Help", button("Setup helper (ask)", true) { assistant() }, button("Setup guide") { guide() }, button("Check for update") { update() }))
        fun open(n: Int) = pages.forEachIndexed { i, p -> p.visibility = if (i == n) android.view.View.VISIBLE else android.view.View.GONE }
        val tabs = LinearLayout(this).apply {
            listOf("📷", "🔑", "🎚", "▶", "✏", "⚙").forEachIndexed { i, icon ->
                addView(button(icon) { open(i) }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(6), dp(2), dp(2)) })
            }
        }
        open(0)
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(label("MY LIVE  •  STUDIO", 20f).apply { setTextColor(gold); letterSpacing = 0.12f })
            addView(status); addView(liveButton); addView(tabs); pages.forEach { addView(it) }
        }
        val panel = ScrollView(this).apply { addView(side); setBackgroundColor(0xFF0E0D11.toInt()) }
        demoBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = android.view.View.GONE }
        val menu = button("☰", true) { panel.visibility = if (panel.visibility == android.view.View.GONE) android.view.View.VISIBLE else android.view.View.GONE }
        banner = label("", 15f).apply { setTextColor(-1); setPadding(dp(14), dp(8), dp(14), dp(8)); visibility = android.view.View.GONE }
        val stage = android.widget.FrameLayout(this).apply {
            addView(preview, -1, -1); addView(demoBox, -1, -1)
            addView(banner, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })
            addView(menu, android.widget.FrameLayout.LayoutParams(dp(48), dp(48), android.view.Gravity.TOP or android.view.Gravity.END).apply { setMargins(dp(10), dp(10), dp(10), dp(10)) })
        }
        setContentView(LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF000000.toInt())
            val w = if (vertical) -1 else 0; val h = if (vertical) 0 else -1
            addView(stage, LinearLayout.LayoutParams(w, h, if (vertical) 1.3f else 2.4f))
            addView(panel, LinearLayout.LayoutParams(w, h, 1f))
        })
        stream.startPreview(preview, true)
        banner.post(ticker)
        camera()
        show()
        findPhone()
    }

    private lateinit var banner: TextView
    private var liveSince = 0L
    private val ticker = object : Runnable {
        override fun run() { tick(); banner.postDelayed(this, 1000) }
    }

    private fun tick() {
        if (phase == "idle") { liveSince = 0L; banner.visibility = android.view.View.GONE; return }
        val sending = active.count { states[it].startsWith("LIVE") }
        val now = android.os.SystemClock.elapsedRealtime()
        if (sending > 0 && liveSince == 0L) liveSince = now
        val secs = if (liveSince == 0L) 0L else (now - liveSince) / 1000
        val time = "%02d:%02d:%02d".format(secs / 3600, secs / 60 % 60, secs % 60)
        banner.visibility = android.view.View.VISIBLE
        banner.text = when (sending) {
            0 -> "NOT SENDING YET  $time"
            active.size -> "● SENDING to $sending of ${active.size}  $time"
            else -> "▲ ONLY $sending of ${active.size} sending  $time"
        }
        val color = when (sending) { 0 -> 0xFFB91C1C.toInt(); active.size -> 0xFF15803D.toInt(); else -> 0xFFB45309.toInt() }
        banner.background = shape(color, color)
    }

    private fun audience(i: Int) {
        val name = listOf("YouTube", "Facebook", "Instagram")[i]
        val steps = listOf("Edit the stream, choose Visibility: Public or Private, then Save.",
            "Choose your audience: Public or Only me.",
            "Look for an audience choice. If there is none, assume your followers can see the live.")[i]
        val url = listOf("https://studio.youtube.com", "https://www.facebook.com/live/producer", "https://www.instagram.com")[i]
        AlertDialog.Builder(this).setTitle("$name: who can watch").setMessage("$steps\n\nThen come back to My Live.")
            .setPositiveButton("OPEN PAGE") { _, _ -> if (phase == "idle") startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) else watch(url) }
            .setNegativeButton("Close", null).show()
    }

    private fun show() {
        val lines = listOf("YouTube", "Facebook", "Instagram").mapIndexed { i, n ->
            val st = states[i]
            val mark = if (st.startsWith("LIVE")) "✅" else if (st.startsWith("failed")) "❌" else if (st == "off") "○" else "⏳"
            "$mark $n: $st"
        }
        status.text = (if (phase == "idle") "Ready" else "Now: $phase") + (if (Levels.muted) " (MUTED)" else "") + "\n" + lines.joinToString("\n")
        if (::banner.isInitialized) tick()
        liveButton.text = when (phase) { "idle" -> "GO LIVE"; "outro" -> "STOP NOW"; else -> "END LIVE" }
        setupButtons.forEach { it.isEnabled = phase == "idle"; it.alpha = if (phase == "idle") 1f else 0.4f }
    }

    private fun pick(code: Int) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(if (code >= 20) "image/*" else if (code == 12) "audio/*" else "video/*"), code)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit().putString(if (code >= 20) (if (code == 20) "thumb" else "thumb${code - 21}") else when (code) { 10 -> "intro"; 11 -> "outro"; else -> "music" }, uri.toString()).apply()
        Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        if (code == 12 && phase == "idle") camera()
    }

    /** Switches picture and sound to a video file. Returns false if the file cannot be used. */
    private fun play(key: String, then: () -> Unit): Boolean {
        val uri = Uri.parse(prefs.getString(key, null) ?: return false)
        return try {
            val video = VideoFileSource(this, uri, false) { loop -> if (!loop) runOnUiThread { then() } }
            val audio = AudioFileSource(this, uri, false)
            stream.changeAudioSource(audio)
            stream.changeVideoSource(video)
            introVideo = video; introAudio = audio
            true
        } catch (e: Exception) {
            camera()
            Toast.makeText(this, "Cannot play $key: ${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun camera() {
        val phone = prefs.getString("phone", "").orEmpty()
        try {
            stream.changeVideoSource(if (phone.startsWith("rtsp://")) PhoneSource(this, phone, vertical) else Camera2Source(this))
            val song = prefs.getString("music", null)?.let { Uri.parse(it) }
            try { stream.changeAudioSource(Mixer(this, song)) } catch (e: IllegalArgumentException) {
                stream.changeAudioSource(Mixer(this, null))
                Toast.makeText(this, "Music file must be 48 kHz stereo", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) { Toast.makeText(this, "Camera or sound problem: ${e.message}", Toast.LENGTH_LONG).show() }
    }

    private fun slider(label: String, start: Float, save: String, set: (Float) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply { text = label; setTextColor(cream) })
        addView(SeekBar(context).apply {
            max = 200; progress = (start * 100).toInt()
            progressTintList = android.content.res.ColorStateList.valueOf(gold); thumbTintList = progressTintList
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) = set(value / 100f)
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) { prefs.edit().putFloat(save, bar.progress / 100f).apply() }
            })
        })
    }

    private fun earbud() {
        if (android.os.Build.VERSION.SDK_INT < 31) return
        val audio = getSystemService(android.media.AudioManager::class.java)
        if (audio.communicationDevice?.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            audio.clearCommunicationDevice(); audio.mode = android.media.AudioManager.MODE_NORMAL
        } else {
            val bud = audio.availableCommunicationDevices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            if (bud == null) { Toast.makeText(this, "Connect the earbuds in Bluetooth first", Toast.LENGTH_LONG).show(); return }
            audio.mode = android.media.AudioManager.MODE_IN_COMMUNICATION; audio.setCommunicationDevice(bud)
        }
        if (phase == "idle" || phase == "live") camera()
    }

    private fun watch(url: String) {
        if (!isInMultiWindowMode) {
            Toast.makeText(this, "First put My Live in split screen, so your live does not stop", Toast.LENGTH_LONG).show(); return
        }
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private val help = listOf(
        "iphone camera install watermark" to "On the iPhone install 'RTSP Camera' by suhong kim. Allow camera, microphone and local network. Choose 1080p and tap Start. Delete IP Camera Lite. Check the test live for any watermark.",
        "connect qr scan address find preview" to "Same Wi-Fi. Start RTSP Camera, then camera tab > Scan iPhone QR. If that fails, tap Find iPhone automatically, or type the address the iPhone shows.",
        "black blank picture not showing frozen" to "Keep RTSP Camera open and the iPhone unlocked. Check the Wi-Fi, then tap Find iPhone automatically.",
        "sound voice audio mic earbud headphone music echo" to "Pair mother's earbuds with the TABLET and tap Earbud mic. The iPhone mic hears students and music. Start iPhone 100, earbud 120. Echo: lower iPhone.",
        "youtube key" to "Keys tab > YouTube key > OPEN PAGE. Copy the default stream key (do not Reset), come back and tap PASTE.",
        "facebook instagram key url" to "Facebook: turn on persistent stream key, copy and PASTE. Instagram: save both the stream URL and key; check whether the key changed before each live.",
        "public private who see audience" to "Pencil tab > choose the site > OPEN PAGE and set who can watch. My Live cannot set this itself.",
        "go live start end stop timer green red sending" to "GO LIVE > GO LIVE NOW. Green means the sites are receiving. Confirm Live on each site. Tap END LIVE to finish.",
        "slow internet weak stutter lag buffering" to "Move near the router. Stream to fewer sites. Three sites need about 20 Mbps upload.",
        "update build github zip red error" to "Upload MyLive.zip with that exact name to GitHub, wait for the green tick in Actions, then Help tab > Check for update.")

    private fun assistant() {
        val answer = label("Ask about setup, camera, sound, keys or going live. Works offline.", 16f)
        val input = EditText(this).apply { hint = "Type your question in English"; setTextColor(cream); setHintTextColor(0x80F5E6B8.toInt())
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI; inputType = InputType.TYPE_CLASS_TEXT }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(8))
            addView(input); addView(button("Ask", true) {
                val words = input.text.toString().lowercase().split(Regex("[^a-z]+")).filter { it.length > 1 }
                val scored = help.map { (keys, text) -> words.count { w -> keys.split(" ").any { it == w || it + "s" == w } } to text }
                val best = scored.maxByOrNull { it.first }
                answer.text = if (best == null || best.first == 0) "I do not know that one. Try words like camera, sound, key, private or update." else best.second
            }); addView(answer)
        }
        AlertDialog.Builder(this).setTitle("Setup helper").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Close", null).show()
    }

    private fun guide() {
        AlertDialog.Builder(this).setTitle("Setup guide").setMessage(
            "PART 1: ONE TIME\n\n" +
            "1. iPhone: install 'RTSP Camera' by suhong kim (free, iOS 18 or newer). Allow camera, microphone and local network.\n" +
            "2. iPhone: Settings > Wi-Fi > (i) > Private Wi-Fi Address > Fixed or Off.\n" +
            "3. In RTSP Camera choose 1080p, then tap Start.\n" +
            "4. Tablet: camera tab > Scan iPhone QR, or Find iPhone automatically.\n" +
            "5. Keys tab: save YouTube and Facebook keys (turn on Facebook's persistent key).\n" +
            "6. Choose intro, outro, title, thumbnail and shape.\n\n" +
            "PART 2: SOUND\n\n" +
            "• Mother's voice: pair her earbuds or wireless mic with the TABLET, then tap Earbud mic on. Keep the tablet near her (about 10 metres at most).\n" +
            "• Students' voices: the iPhone microphone. Keep nothing plugged into the iPhone.\n" +
            "• Music: play it softly on the Android phone through the speaker.\n" +
            "• Sound tab: start with iPhone 100 and Tablet/earbud 120. If her voice echoes, lower iPhone.\n\n" +
            "PART 3: EVERY LIVE\n\n" +
            "1. Same Wi-Fi. iPhone on charger. Open RTSP Camera and tap Start. Do not lock the iPhone.\n" +
            "2. Connect the earbuds and start the music.\n" +
            "3. Check the preview, then GO LIVE > GO LIVE NOW.\n" +
            "4. If YouTube or Facebook shows its own Go live button, tap it.\n" +
            "5. END LIVE when finished.\n\n" +
            "PUBLIC OR PRIVATE\n\nSet this on each site: YouTube visibility, Facebook audience. Check it before going live.\n\n" +
            "PROBLEMS\n\nBlack picture: tap Find iPhone automatically.\nNo students' sound: restart the camera app.\nNo voice from earbuds: tap Earbud mic again and raise its slider.\nStuttering: move closer to the router, or go to fewer sites.")
            .setPositiveButton("OK", null).show()
    }

    private fun update() {
        if (phase != "idle") { toast("Update after your live ends"); return }
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Allow My Live to install updates, then tap Update again")
            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))); return
        }
        toast("Checking for update")
        Thread {
            try {
                val json = org.json.JSONObject(java.net.URL("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").readText())
                if (json.getString("tag_name").removePrefix("v").toInt() <= BuildConfig.VERSION_CODE) {
                    runOnUiThread { toast("You have the latest version") }; return@Thread
                }
                val link = json.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
                val dm = getSystemService(android.app.DownloadManager::class.java)
                val id = dm.enqueue(android.app.DownloadManager.Request(Uri.parse(link)).setTitle("My Live update")
                    .setDestinationInExternalFilesDir(this, null, "MyLive-${System.currentTimeMillis()}.apk"))
                var done = 0
                while (done != 8 && done != 16) {
                    Thread.sleep(1000)
                    dm.query(android.app.DownloadManager.Query().setFilterById(id)).use {
                        done = if (it.moveToFirst()) it.getInt(it.getColumnIndexOrThrow("status")) else 16
                    }
                }
                runOnUiThread {
                    if (done == 8 && phase == "idle") startActivity(Intent(Intent.ACTION_VIEW)
                        .setDataAndType(dm.getUriForDownloadedFile(id), "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    else toast("Update not installed. Try again after the live")
                }
            } catch (e: Exception) { runOnUiThread { toast("Could not update: ${e.message}") } }
        }.start()
    }

    private fun goLive() {
        active = listOf(0, 1, 2).filter { !prefs.getString("key$it", "").isNullOrEmpty() }
        if (active.isEmpty()) { Toast.makeText(this, "Add a stream key first", Toast.LENGTH_LONG).show(); return }
        val where = active.joinToString { listOf("YouTube", "Facebook", "Instagram")[it] }
        AlertDialog.Builder(this).setTitle("Ready to go live?").setMessage("Going to: $where\n\nDid you check who can watch on each site? If not, tap Cancel and open the ✏ tab.")
            .setPositiveButton("GO LIVE NOW") { _, _ -> if (phase == "idle") startLive() }
            .setNeutralButton("See demo first") { _, _ -> demo(active.first()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun startLive() {
        demo(-1)
        introRestarted = false
        phase = "intro"
        if (!play("intro") { if (phase == "intro") { camera(); phase = "live"; show() } }) phase = "live"
        val servers = arrayOf("rtmps://a.rtmps.youtube.com:443/live2/", "rtmps://live-api-s.facebook.com:443/rtmp/",
            prefs.getString("igurl", "").orEmpty().trimEnd('/') + "/")
        active.forEach {
            stream.getStreamClient(MultiType.RTMP, it).setReTries(10)
            stream.startStream(MultiType.RTMP, it, servers[it] + prefs.getString("key$it", ""))
        }
        show()
    }

    private fun confirmEnd() {
        if (phase == "outro") { stopAll(); return }
        AlertDialog.Builder(this).setTitle("End the live stream?")
            .setPositiveButton("End") { _, _ ->
                phase = "outro"
                if (play("outro") { if (phase == "outro") stopAll() }) show() else stopAll()
            }.setNegativeButton("Keep going", null).show()
    }

    private fun stopAll() {
        phase = "idle"
        active.forEach { stream.stopStream(MultiType.RTMP, it); states[it] = "off" }
        // second call, once all are disconnected, also stops the encoder
        liveButton.isEnabled = false
        liveButton.postDelayed({
            active.firstOrNull()?.let { stream.stopStream(MultiType.RTMP, it) }
            camera(); liveButton.isEnabled = true
        }, 1500)
        show()
    }

    private fun checker(i: Int) = object : ConnectChecker {
        private fun set(text: String) = runOnUiThread { states[i] = text; if (::status.isInitialized) show() }
        override fun onConnectionStarted(url: String) { set("connecting") }
        override fun onConnectionSuccess() {
            set("LIVE")
            runOnUiThread {
                // restart the intro once connected so viewers see it from the beginning
                if (phase == "intro" && !introRestarted) { introRestarted = true; introVideo?.moveTo(0.0); introAudio?.moveTo(0.0) }
            }
        }
        override fun onConnectionFailed(reason: String) {
            runOnUiThread {
                if (phase != "idle" && stream.getStreamClient(MultiType.RTMP, i).reTry(5000, reason)) set("reconnecting")
                else set("failed: $reason")
            }
        }
        override fun onDisconnect() { set("off") }
        override fun onAuthError() { set("wrong key") }
        override fun onAuthSuccess() {}
        override fun onNewBitrate(bitrate: Long) {
            val kbps = bitrate / 1000
            if (states[i].startsWith("LIVE")) set(if (kbps < 1500) "LIVE, WEAK INTERNET ($kbps kbps)" else "LIVE, good ($kbps kbps)")
        }
    }

    override fun onDestroy() {
        if (::stream.isInitialized) stream.release()
        super.onDestroy()
    }
}
