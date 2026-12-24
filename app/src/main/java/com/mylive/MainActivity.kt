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
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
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

    private val sites = listOf("https://studio.youtube.com", "https://www.facebook.com/live/producer", "https://www.instagram.com")
    private fun saved(k: String) = prefs.getString(k, "").orEmpty()
    private fun on(i: Int) = prefs.getBoolean("on$i", saved("key$i").isNotEmpty())
    private fun urlName(i: Int) = if (i == 2) "igurl" else "url$i"
    private fun server(i: Int) = saved(urlName(i)).ifEmpty { listOf("rtmps://a.rtmps.youtube.com:443/live2/", "rtmps://live-api-s.facebook.com:443/rtmp/", "")[i] }
    private fun thumbView(uri: String) = ImageView(this).apply { adjustViewBounds = true; maxHeight = dp(180); setImageURI(Uri.parse(uri)) }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
    private fun openSite(i: Int) {
        getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("title", shared("title", i)))
        toast("Title copied")
        if (phase == "idle") startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sites[i]))) else watch(sites[i])
    }

    /** i = -1 means the same title and thumbnail for all three. */
    private fun details(i: Int) {
        val name = if (i < 0) "All platforms" else names[i]
        val items = mutableListOf("Write title", "Choose thumbnail", "Preview")
        if (i >= 0) items.addAll(listOf("Who can watch: ${saved("vis$i").ifEmpty { "not chosen" }}", "Use the shared title and thumbnail", "Copy title and open $name"))
        AlertDialog.Builder(this).setTitle("$name: ${shared("title", i).ifEmpty { "no title yet" }}")
            .setItems(items.toTypedArray()) { _, n ->
                when (n) {
                    0 -> ask("$name title", 0, shared("title", i)) {
                        val edit = prefs.edit()
                        if (i < 0) { edit.putString("title", it); for (p in 0..2) edit.remove("title$p") } else edit.putString("title$i", it)
                        edit.apply(); toast(if (i < 0) "Title set for all three" else "$name title saved")
                    }
                    1 -> pick(if (i < 0) 20 else 21 + i)
                    2 -> demo(if (i < 0) 0 else i)
                    3 -> visibility(i)
                    4 -> useShared(i)
                    else -> openSite(i)
                }
            }.show()
    }

    private fun useShared(i: Int) {
        val thumb = saved("thumb")
        val d = AlertDialog.Builder(this).setNegativeButton("Cancel", null)
        if (thumb.isEmpty()) d.setTitle("There is no shared thumbnail yet").setPositiveButton("CHOOSE ONE") { _, _ -> pick(20) }
        else d.setTitle("Use this for ${names[i]}?").setMessage(saved("title").ifEmpty { "No shared title yet" }).setView(thumbView(thumb))
            .setPositiveButton("USE") { _, _ -> prefs.edit().remove("title$i").remove("thumb$i").apply(); toast("Using the shared ones") }
        d.show()
    }

    private fun confirmThumb(code: Int, uri: String) {
        val who = if (code == 20) "all three platforms" else names[code - 21]
        AlertDialog.Builder(this).setTitle("Thumbnail for $who?").setView(thumbView(uri))
            .setPositiveButton("USE THIS") { _, _ ->
                val edit = prefs.edit()
                if (code == 20) { edit.putString("thumb", uri); for (p in 0..2) edit.remove("thumb$p") } else edit.putString("thumb${code - 21}", uri)
                edit.apply(); toast("Thumbnail saved")
            }
            .setNeutralButton("CHOOSE ANOTHER") { _, _ -> pick(code) }.setNegativeButton("Cancel", null).show()
    }

    private fun visibility(i: Int) {
        val options = listOf(arrayOf("Public", "Unlisted", "Private"), arrayOf("Public", "Friends", "Only me"), arrayOf("Public", "Private"))[i]
        AlertDialog.Builder(this).setTitle("${names[i]}: who should watch?").setItems(options) { _, n ->
            prefs.edit().putString("vis$i", options[n]).apply()
            AlertDialog.Builder(this).setTitle("Now set ${options[n]} on ${names[i]}")
                .setMessage("A stream key cannot change this, so choose it on the ${names[i]} page too.")
                .setPositiveButton("OPEN PAGE") { _, _ -> openSite(i) }.setNegativeButton("Later", null).show()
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

    private fun key(i: Int) {
        val key = saved("key$i")
        if (key.isEmpty()) { editKey(i); return }
        fun summary(k: String) = "URL:\n${server(i)}\n\nKey:\n$k"
        val d = AlertDialog.Builder(this).setTitle("${names[i]} is saved").setMessage(summary("••••" + key.takeLast(4)))
            .setPositiveButton("KEEP", null).setNegativeButton("CHANGE") { _, _ -> editKey(i) }
            .setNeutralButton("SHOW KEY", null).create()
        d.show()
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { d.setMessage(summary(key)) }
    }

    private fun editKey(i: Int, typedUrl: String = server(i)) {
        fun field(text: String, tip: String, type: Int) = EditText(this).apply {
            setText(text); hint = tip; inputType = type; setTextColor(cream); setHintTextColor(0x80F5E6B8.toInt())
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val url = field(typedUrl, "Stream URL (starts with rtmp)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val key = field("", if (saved("key$i").isEmpty()) "Paste stream key" else "New key (empty = keep old)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        AlertDialog.Builder(this).setTitle("${names[i]} URL and key").setView(column().apply { addView(url); addView(key) })
            .setPositiveButton("SAVE") { _, _ ->
                val u = url.text.toString().trim()
                val k = key.text.toString().trim().ifEmpty { saved("key$i") }
                if (!(u.startsWith("rtmp://") || u.startsWith("rtmps://")) || k.length < 8 || k.contains(' ')) {
                    toast("Not saved. Check the URL and the key"); editKey(i, u)
                } else { prefs.edit().putString(urlName(i), u).putString("key$i", k).putBoolean("on$i", true).apply(); toast("${names[i]} saved"); show() }
            }
            .setNeutralButton("OPEN PAGE") { _, _ -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sites[i]))) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun message(text: String) { busy = false; afterSend = null; AlertDialog.Builder(this).setMessage(text).setPositiveButton("OK", null).show() }
    private var pendingTime = 0L
    private var busy = false
    private var afterSend: (() -> Unit)? = null
    private var fbTarget: String? = null
    private var fbId: String? = null
    private fun facebookAuto() = saved("fbToken").isNotEmpty() && saved("vis1") == "Public" // Page lives are public

    private fun facebookSetup() {
        fun field(text: String, tip: String) = EditText(this).apply { setText(text); hint = tip; setTextColor(cream); setHintTextColor(0x80F5E6B8.toInt()); setSingleLine() }
        val page = field(saved("fbPage"), "Facebook Page ID")
        val token = field("", if (saved("fbToken").isEmpty()) "Page access token" else "New token (empty = keep old)")
        AlertDialog.Builder(this).setTitle("Facebook automatic setup").setView(column().apply { addView(page); addView(token) })
            .setPositiveButton("SAVE") { _, _ -> prefs.edit().putString("fbPage", page.text.toString().trim())
                .putString("fbToken", token.text.toString().trim().ifEmpty { saved("fbToken") }).apply()
                if (saved("fbPage").isNotEmpty() && saved("fbToken").isNotEmpty()) {
                    prefs.edit().putBoolean("on1", true).putString("vis1", "Public").apply(); toast("Facebook is ready: selected, Public"); show()
                } else toast("Enter both the Page ID and the token") }
            .setNeutralButton("OPEN META PAGE") { _, _ -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developers.facebook.com/tools/explorer"))) }
            .setNegativeButton("Cancel", null).show()
    }

    /** One press: send YouTube details, create the Facebook live, then start. */
    private fun prepareAndStart() {
        busy = true
        if (0 in active && prefs.getBoolean("ytReady", false) && !prefs.getBoolean("ytSent", false) && shared("title", 0).isNotEmpty() && saved("vis0").isNotEmpty()) {
            afterSend = { prepareAndStart() }; scheduleYouTube(System.currentTimeMillis() + 60_000); return
        }
        if (1 !in active || !facebookAuto()) { busy = false; startLive(); return }
        val page = saved("fbPage"); val token = saved("fbToken"); val title = shared("title", 1); val desc = saved("desc")
        toast("Setting up Facebook")
        Thread {
            try {
                val live = Facebook.post("$page/live_videos", token, mapOf("status" to "LIVE_NOW", "title" to title, "description" to desc))
                val id = live.getString("id"); val url = live.getString("secure_stream_url")
                runOnUiThread { busy = false; fbId = id; fbTarget = url; startLive() }
            } catch (e: Exception) { runOnUiThread { message("Not started. Facebook said: ${e.message}") } }
        }.start()
    }


    private fun description() {
        val input = EditText(this).apply { setText(saved("desc")); hint = "Write your description once"; minLines = 6; gravity = Gravity.TOP; setTextColor(cream); setHintTextColor(0x80F5E6B8.toInt()) }
        AlertDialog.Builder(this).setTitle("Description").setView(column().apply { addView(input) })
            .setPositiveButton("SAVE") { _, _ -> prefs.edit().putString("desc", input.text.toString()).apply(); toast("Description saved") }
            .setNegativeButton("Cancel", null).show()
    }

    private fun whenLive(done: (Long) -> Unit) {
        AlertDialog.Builder(this).setTitle("When will you be live?")
            .setPositiveButton("PICK TIME") { _, _ ->
                val c = java.util.Calendar.getInstance()
                android.app.DatePickerDialog(this, { _, y, m, d ->
                    android.app.TimePickerDialog(this, { _, h, min ->
                        c.set(y, m, d, h, min, 0)
                        if (c.timeInMillis < System.currentTimeMillis()) toast("Choose a time in the future") else done(c.timeInMillis)
                    }, c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), false).show()
                }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
            }
            .setNeutralButton("NOW") { _, _ -> done(System.currentTimeMillis() + 60_000) }.setNegativeButton("Cancel", null).show()
    }

    private fun scheduleYouTube(time: Long) {
        if (shared("title", 0).isEmpty() || saved("vis0").isEmpty() || saved("key0").isEmpty()) {
            message("First save the YouTube key, a title, and who can watch (Pencil tab > YouTube)."); return
        }
        pendingTime = time
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/youtube"))).build()
        Identity.getAuthorizationClient(this).authorize(request)
            .addOnSuccessListener { r -> if (r.hasResolution()) startIntentSenderForResult(r.pendingIntent!!.intentSender, 30, null, 0, 0, 0) else send(r.accessToken) }
            .addOnFailureListener { message("YouTube sign-in is not set up: ${it.message}\nTap YouTube sign-in setup.") }
    }

    private fun send(token: String?) {
        if (token == null) { message("YouTube did not give permission"); return }
        val title = shared("title", 0); val desc = saved("desc"); val key = saved("key0"); val thumb = shared("thumb", 0)
        val privacy = saved("vis0").lowercase(); val time = java.time.Instant.ofEpochMilli(pendingTime).toString()
        toast("Sending to YouTube")
        Thread {
            val result = try {
                val jpeg = if (thumb.isEmpty()) null else {
                    val full = contentResolver.openInputStream(Uri.parse(thumb))!!.use { android.graphics.BitmapFactory.decodeStream(it) }
                    val small = android.graphics.Bitmap.createScaledBitmap(full, 1280, 1280 * full.height / full.width, true)
                    java.io.ByteArrayOutputStream().also { small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
                }
                YouTube.create(token, title, desc, time, privacy, key, jpeg)
            } catch (e: Exception) { "YouTube said: ${e.message}" }
            runOnUiThread {
                val ok = result.startsWith("Done") || result.startsWith("Live created")
                if (ok) prefs.edit().putBoolean("ytReady", true).putBoolean("ytSent", true).apply()
                val next = afterSend; afterSend = null
                if (ok && next != null) { toast(result); next() } else message(result)
            }
        }.start()
    }

    /** Facebook and Instagram: copy the words, add a calendar reminder, finish on their page. */
    private fun scheduleOther(i: Int, time: Long) {
        val text = shared("title", i) + "\n\n" + saved("desc")
        AlertDialog.Builder(this).setTitle("Finish on ${names[i]}")
            .setMessage("Your title and description will be copied. Paste them, add the thumbnail and set the time on ${names[i]}.")
            .setPositiveButton("COPY AND OPEN") { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("live", text))
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sites[i])))
            }
            .setNeutralButton("ADD REMINDER") { _, _ ->
                try { startActivity(Intent(Intent.ACTION_INSERT, android.provider.CalendarContract.Events.CONTENT_URI)
                    .putExtra("title", "Go live on ${names[i]}").putExtra("beginTime", time)) }
                catch (e: Exception) { toast("No calendar app found") }
            }.setNegativeButton("Close", null).show()
    }

    private fun signInHelp() {
        val sha = if (android.os.Build.VERSION.SDK_INT < 28) "needs Android 9 or newer" else
            java.security.MessageDigest.getInstance("SHA-1").digest(packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo!!.apkContentsSigners[0].toByteArray()).joinToString(":") { "%02X".format(it) }
        val text = "One time, at console.cloud.google.com:\n1. Create a project.\n2. Enable YouTube Data API v3.\n3. Set up the consent screen and add your Gmail as a test user.\n4. Create an OAuth client, type Android, with:\n\nPackage: $packageName\nSHA-1: $sha"
        AlertDialog.Builder(this).setTitle("YouTube sign-in setup").setMessage(text).setPositiveButton("COPY SHA-1") { _, _ ->
            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("sha", sha))
        }.setNegativeButton("Close", null).show()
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
        Levels.voice = if (saved("phone").isEmpty()) 1f else 0f // iPhone set: tablet mic stays off
        Levels.phone = prefs.getFloat("phoneVol", 1f)
        Levels.music = prefs.getFloat("musicVol", 0.3f)
        stream = MultiStream(this, arrayOf(checker(0), checker(1), checker(2)), null, null, null)
        if (!stream.prepareVideo(1920, 1080, 4_500_000, rotation = if (vertical) 90 else 0) || !stream.prepareAudio(48000, true, 128_000)) {
            Toast.makeText(this, "This tablet could not start the video encoder", Toast.LENGTH_LONG).show(); finish(); return
        }
        val preview = SurfaceView(this)
        status = label("", 14f).apply { background = shape(0xFF1C1A20.toInt(), 0xFF121115.toInt()).apply { setStroke(dp(1), gold) }; setPadding(dp(14), dp(10), dp(14), dp(10)) }
        liveButton = button("GO LIVE", true) { if (phase == "idle") goLive() else if (phase == "outro") stopAll() else endWithOutro() }.apply { textSize = 20f; minHeight = dp(60) }
        val shapeButton = button(if (vertical) "Shape: Vertical (change)" else "Shape: Horizontal (change)") { prefs.edit().putBoolean("vertical", !vertical).apply(); recreate() }
        val connect = listOf(button("Scan iPhone QR") { scanQr() }, button("Find iPhone automatically") { findPhone() }, button("Type iPhone address") { phoneAddress() })
        val accounts = listOf(button("YouTube URL + key") { key(0) }, button("Facebook URL + key") { key(1) }, button("Instagram URL + key") { key(2) })
        picks = (0..2).map { i -> button(names[i]) { prefs.edit().putBoolean("on$i", !on(i)).apply(); show() }
            .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(4), dp(2), dp(4)) }; textSize = 12f } }
        val pickRow = LinearLayout(this).apply { picks.forEach { addView(it) } }
        micLine = label("")
        val videos = listOf(button("Choose intro") { pick(10) }, button("Choose outro") { pick(11) }, button("Choose music file") { pick(12) })
        setupButtons = picks + shapeButton + connect + accounts + videos
        val pages = listOf(
            page("Camera", shapeButton, *connect.toTypedArray(), label("Videos and music"), *videos.toTypedArray()),
            page("Accounts", *accounts.toTypedArray()),
            page("Sound", button("Mute / unmute all") { Levels.muted = !Levels.muted; show() },
                slider("iPhone / AirPods sound", Levels.phone, "phoneVol") { Levels.phone = it },
                slider("Music file", Levels.music, "musicVol") { Levels.music = it }),
            page("Private demo", button("YouTube look") { demo(0) }, button("Facebook look") { demo(1) },
                button("Instagram look") { demo(2) }, button("Close demo") { demo(-1) },
                label("Watch a real live"), button("Open YouTube") { watch("https://studio.youtube.com") },
                button("Open Facebook") { watch("https://www.facebook.com/live/producer") },
                button("Open Instagram") { watch("https://www.instagram.com") }),
            page("Before you go live", label("Titles, thumbnails, who can watch"), button("Same for all") { details(-1) }, button("Description (stays saved)") { description() },
                button("Send / schedule on YouTube", true) { whenLive { scheduleYouTube(it) } },
                button("Schedule on Facebook") { whenLive { scheduleOther(1, it) } }, button("Schedule on Instagram") { whenLive { scheduleOther(2, it) } },
                button("YouTube sign-in setup") { signInHelp() }, button("Facebook automatic setup") { facebookSetup() },
                button("YouTube") { details(0) }, button("Facebook") { details(1) }, button("Instagram") { details(2) }),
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
            addView(label("Go live on (tap to choose)")); addView(pickRow); addView(status); addView(micLine); addView(liveButton); addView(tabs); pages.forEach { addView(it) }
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
    private lateinit var micLine: TextView
    private lateinit var picks: List<Button>
    private var liveSince = 0L
    private val ticker = object : Runnable {
        override fun run() { tick(); banner.postDelayed(this, 1000) }
    }

    private fun micText() = if (saved("phone").isEmpty()) "⚠ No iPhone set: using the tablet camera and mic"
        else if (android.os.SystemClock.elapsedRealtime() - PhoneSound.heard < 4000) "🎙 Sound is arriving from the iPhone" else "⚠ No sound from the iPhone right now"

    private fun tick() {
        micLine.text = micText()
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

    private fun show() {
        val lines = names.mapIndexed { i, n ->
            val st = states[i]
            if (phase == "idle") "$n: " + (if (!on(i)) "not chosen" else if (saved("key$i").isEmpty() && !(i == 1 && facebookAuto())) "⚠ key missing" else "✓ ready")
            else if (i !in active) "○ $n: not chosen"
            else (if (st.startsWith("LIVE")) "✅" else if (st.startsWith("failed")) "❌" else "⏳") + " $n: $st"
        }
        picks.forEachIndexed { i, b -> b.text = (if (on(i)) "✓ " else "") + names[i]; b.setTextColor(if (on(i)) gold else cream) }
        status.text = (if (phase == "idle") "Ready" else "Now: $phase") + (if (Levels.muted) " (MUTED)" else "") + "\n" + lines.joinToString("\n")
        if (::banner.isInitialized) tick()
        liveButton.text = when (phase) { "idle" -> "GO LIVE"; "outro" -> "STOP NOW"; else -> "END LIVE" }
        setupButtons.forEach { it.isEnabled = phase == "idle"; it.alpha = if (phase == "idle") 1f else 0.4f }
    }

    private fun pick(code: Int) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(if (code >= 20) "image/*" else if (code == 12) "audio/*" else "video/*"), code)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == 30) {
            try { send(Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data!!).accessToken) }
            catch (e: Exception) { message("YouTube sign-in did not finish: ${e.message}") }
            return
        }
        val uri = data?.data ?: return
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (code >= 20) { confirmThumb(code, uri.toString()); return }
        prefs.edit().putString(when (code) { 10 -> "intro"; 11 -> "outro"; else -> "music" }, uri.toString()).apply()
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
        "sound voice audio mic earbud headphone music echo" to "Connect the AirPods to the iPhone, not the tablet. The tablet mic is off while the iPhone is set.",
        "youtube key" to "Keys tab > YouTube URL + key > OPEN PAGE. Copy the key (do not Reset), come back, paste and SAVE.",
        "facebook instagram key url" to "Facebook: turn on persistent stream key, copy, paste and SAVE. Instagram: save both the stream URL and key; check whether the key changed before each live.",
        "public private who see audience" to "Pencil tab > choose the site > Who can watch. Then set the same on that site's page.",
        "go live start end stop timer green red sending" to "GO LIVE > GO LIVE NOW. Green means the sites are receiving. Confirm Live on each site. Tap END LIVE once: the outro plays, then everything ends.",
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
            "5. Keys tab: save the URL and key for each site you use (turn on Facebook's persistent key).\n" +
            "6. Choose intro, outro, title, thumbnail and shape.\n\n" +
            "PART 2: SOUND\n\n" +
            "• Connect the AirPods to the iPhone, not the tablet. The tablet stays in your room.\n" +
            "• Start RTSP Camera after the AirPods connect. Test: speak into them away from the iPhone and check the recording.\n" +
            "• Both floors must use the same Wi-Fi.\n\n" +
            "PART 3: EVERY LIVE\n\n" +
            "1. Same Wi-Fi. iPhone on charger. Open RTSP Camera and tap Start. Do not lock the iPhone.\n" +
            "2. Connect the AirPods to the iPhone and start the music.\n" +
            "3. Check the preview, then GO LIVE > GO LIVE NOW.\n" +
            "4. If YouTube or Facebook shows its own Go live button, tap it.\n" +
            "5. Tap END LIVE once. The outro plays, then it ends.\n\n" +
            "PUBLIC OR PRIVATE\n\nSet this on each site: YouTube visibility, Facebook audience. Check it before going live.\n\n" +
            "PROBLEMS\n\nBlack picture: tap Find iPhone automatically.\nNo students' sound: restart the camera app.\nNo voice: reconnect the AirPods to the iPhone, then restart RTSP Camera.\nStuttering: move closer to the router, or go to fewer sites.")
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
        if (busy) return
        afterSend = null
        val chosen = (0..2).filter { on(it) }
        if (chosen.isEmpty()) { toast("Choose YouTube, Facebook or Instagram first"); return }
        val missing = chosen.firstOrNull { !(it == 1 && facebookAuto()) && (saved("key$it").isEmpty() || !server(it).startsWith("rtmp")) }
        if (missing != null) { toast("${names[missing]} needs its URL and key"); editKey(missing); return }
        val box = column()
        chosen.forEach {
            box.addView(label("${names[it]}\nTitle: ${shared("title", it).ifEmpty { "none" }}\nWho can watch: ${saved("vis$it").ifEmpty { "not chosen" }}"))
            val thumb = shared("thumb", it)
            if (thumb.isEmpty()) box.addView(label("No thumbnail chosen")) else box.addView(thumbView(thumb))
        }
        box.addView(label(micText()))
        val checked = CheckBox(this).apply { text = "I set these on each site's own page"; setTextColor(cream) }
        box.addView(checked)
        val d = AlertDialog.Builder(this).setTitle("Ready to go live?").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("GO LIVE NOW") { _, _ -> if (phase == "idle") { active = chosen; prepareAndStart() } }
            .setNeutralButton("See demo first") { _, _ -> demo(chosen.first()) }
            .setNegativeButton("Cancel", null).create()
        d.show()
        val go = d.getButton(AlertDialog.BUTTON_POSITIVE)
        go.isEnabled = false
        checked.setOnCheckedChangeListener { _, yes -> go.isEnabled = yes }
    }

    private fun startLive() {
        demo(-1)
        introRestarted = false
        phase = "intro"
        if (!play("intro") { if (phase == "intro") { camera(); phase = "live"; show() } }) phase = "live"
        active.forEach {
            stream.getStreamClient(MultiType.RTMP, it).setReTries(10)
            stream.startStream(MultiType.RTMP, it, fbTarget?.takeIf { _ -> it == 1 } ?: (server(it).trimEnd('/') + "/" + saved("key$it")))
        }
        show()
        if (2 in active) instagramStep("Now press Go live on Instagram")
    }

    private fun instagramStep(text: String) {
        AlertDialog.Builder(this).setTitle(text).setMessage("My Live cannot press Instagram's button for you.")
            .setPositiveButton("OPEN INSTAGRAM") { _, _ -> if (phase == "idle") startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sites[2]))) else watch(sites[2]) }
            .setNegativeButton("Done", null).show()
    }

    private fun endWithOutro() {
        phase = "outro"
        if (play("outro") { if (phase == "outro") stopAll() }) show() else stopAll()
    }

    private fun stopAll() {
        if (phase != "idle" && 2 in active) instagramStep("Also end the live on Instagram")
        phase = "idle"
        val id = fbId; val token = saved("fbToken"); fbId = null; fbTarget = null
        if (id != null) Thread { try { Facebook.post(id, token, mapOf("end_live_video" to "true")) } catch (e: Exception) { runOnUiThread { toast("End it on Facebook too: ${e.message}") } } }.start()
        prefs.edit().putBoolean("ytSent", false).apply()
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
        private fun set(text: String) = runOnUiThread { states[i] = if (phase == "idle") "off" else text; if (::status.isInitialized) show() }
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
