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

    private fun askPin() {
        val saved = prefs.getString("pin", null)
        ask(if (saved == null) "Create a PIN (4 digits or more)" else "Enter your PIN", true) { pin ->
            when {
                saved == null && pin.length >= 4 -> { prefs.edit().putString("pin", pin).apply(); build() }
                saved == pin -> build()
                else -> askPin()
            }
        }
    }

    private fun ask(title: String, secret: Boolean, done: (String) -> Unit) {
        val input = EditText(this)
        if (secret) input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        AlertDialog.Builder(this).setTitle(title).setView(input).setCancelable(false)
            .setPositiveButton("OK") { _, _ -> done(input.text.toString().trim()) }.show()
    }

    private fun button(text: String, action: () -> Unit) = Button(this).apply { this.text = text; setOnClickListener { action() } }

    private fun build() {
        stream = MultiStream(this, arrayOf(checker(0), checker(1), checker(2)), null, null, null)
        if (!stream.prepareVideo(1280, 720, 2_500_000) || !stream.prepareAudio(48000, true, 128_000)) {
            Toast.makeText(this, "This tablet could not start the video encoder", Toast.LENGTH_LONG).show(); finish(); return
        }
        val preview = SurfaceView(this)
        status = TextView(this).apply { textSize = 18f; setPadding(16, 16, 16, 16) }
        liveButton = button("GO LIVE") { if (phase == "idle") goLive() else confirmEnd() }
        setupButtons = listOf(
            button("Choose intro") { pick(10) },
            button("Choose outro") { pick(11) },
            button("Choose music") { pick(12) },
            button("iPhone address") { ask("Address shown on the iPhone (empty = tablet camera)", false) { prefs.edit().putString("phone", it).apply(); camera() } },
            button("YouTube key") { ask("Paste YouTube stream key (empty = skip)", false) { prefs.edit().putString("key0", it).apply() } },
            button("Facebook key") { ask("Paste Facebook stream key (empty = skip)", false) { prefs.edit().putString("key1", it).apply() } },
            button("Instagram address + key") {
                ask("Paste Instagram stream URL", false) { url ->
                    ask("Paste Instagram stream key (empty = skip)", false) { prefs.edit().putString("igurl", url).putString("key2", it).apply() }
                }
            })
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            addView(status); setupButtons.forEach { addView(it) }
            addView(button("Mute / unmute voice") { Levels.muted = !Levels.muted; show() })
            addView(slider("Voice", Levels.voice) { Levels.voice = it })
            addView(slider("Music in stream", Levels.music) { Levels.music = it })
            addView(button("Earbud mic on / off") { earbud() })
            addView(button("Check for update") { update() })
            addView(button("Setup guide") { guide() })
            addView(button("Watch YouTube") { watch("https://studio.youtube.com") })
            addView(button("Watch Facebook") { watch("https://www.facebook.com/live/producer") })
            addView(button("Watch Instagram") { watch("https://www.instagram.com") })
            addView(liveButton, -1, 200)
        }
        setContentView(LinearLayout(this).apply {
            addView(preview, LinearLayout.LayoutParams(0, -1, 3f)); addView(ScrollView(this@MainActivity).apply { addView(side) }, LinearLayout.LayoutParams(0, -1, 1f))
        })
        stream.startPreview(preview, true)
        camera()
        show()
    }

    private fun show() {
        status.text = "Now: $phase${if (Levels.muted) " (VOICE MUTED)" else ""}\nYouTube: ${states[0]}\nFacebook: ${states[1]}\nInstagram: ${states[2]}"
        liveButton.text = when (phase) { "idle" -> "GO LIVE"; "outro" -> "STOP NOW"; else -> "END LIVE" }
        setupButtons.forEach { it.isEnabled = phase == "idle" }
    }

    private fun pick(code: Int) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(if (code == 12) "audio/*" else "video/*"), code)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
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
            stream.changeVideoSource(if (phone.startsWith("rtsp://")) PhoneSource(this, phone) else Camera2Source(this))
            val song = prefs.getString("music", null)?.let { Uri.parse(it) }
            try { stream.changeAudioSource(Mixer(this, song)) } catch (e: IllegalArgumentException) {
                stream.changeAudioSource(Mixer(this, null))
                Toast.makeText(this, "Music file must be 48 kHz stereo", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) { Toast.makeText(this, "Camera or sound problem: ${e.message}", Toast.LENGTH_LONG).show() }
    }

    private fun slider(label: String, start: Float, set: (Float) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply { text = label })
        addView(SeekBar(context).apply {
            max = 200; progress = (start * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) = set(value / 100f)
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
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

    private fun guide() {
        AlertDialog.Builder(this).setTitle("Setup guide").setMessage(
            "ONE TIME\n1. Choose intro, outro and music.\n2. Paste YouTube and Facebook keys.\n3. Enter the iPhone address.\n\n" +
            "EVERY LIVE\n1. Same Wi-Fi. Start IP Camera Lite on the iPhone and plug in its charger.\n2. Connect the mic and the JBL.\n" +
            "3. Instagram only: paste its new address and key.\n4. Press GO LIVE. To finish, press END LIVE.\n\n" +
            "PROBLEMS\nBlack picture: check the iPhone address and Wi-Fi.\nWrong key: paste the key again.\n" +
            "Weak internet: stop downloads or use fewer platforms.\nMute any video you are watching, or it will echo.")
            .setPositiveButton("OK", null).show()
    }

    private fun update() {
        Thread {
            try {
                val json = org.json.JSONObject(java.net.URL("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").readText())
                val latest = json.getString("tag_name").removePrefix("v").toInt()
                val link = json.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
                runOnUiThread {
                    if (latest > BuildConfig.VERSION_CODE && phase == "idle") startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
                    else Toast.makeText(this, if (phase != "idle") "Update after your live ends" else "You have the latest version", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) { runOnUiThread { Toast.makeText(this, "Could not check: ${e.message}", Toast.LENGTH_LONG).show() } }
        }.start()
    }

    private fun goLive() {
        active = listOf(0, 1, 2).filter { !prefs.getString("key$it", "").isNullOrEmpty() }
        if (active.isEmpty()) { Toast.makeText(this, "Add a stream key first", Toast.LENGTH_LONG).show(); return }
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
