package com.hamdy.voiceroom

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

// Smallest proof screen: room code, join, 1v1 or room of four, mute, exit.
// Voice goes through VoiceTransport (LiveKit primary, mesh fallback).
class MainActivity : AppCompatActivity(), VoiceTransport.Listener {

    private lateinit var status: TextView
    private lateinit var codeInput: EditText
    private lateinit var transport: VoiceTransport
    private var muted = false
    private var serviceStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        transport = TransportFactory.create(this)
        transport.setListener(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        codeInput = EditText(this).apply {
            hint = "كود الروم"
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(6))
        }
        status = TextView(this).apply { text = "اكتب كود الروم وادخل" }
        val join = Button(this).apply { text = "ادخل الروم"; setOnClickListener { joinRoom() } }
        val mute = Button(this).apply { text = "كتم / فتح الميكروفون"; setOnClickListener { toggleMute() } }
        val leave = Button(this).apply { text = "خروج"; setOnClickListener { leaveRoom() } }

        root.addView(codeInput)
        root.addView(join)
        root.addView(mute)
        root.addView(leave)
        root.addView(status)
        setContentView(root)

        askPermissions()
        requestGameFriendlyAudioFocus()
    }

    private fun askPermissions() {
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
        }
    }

    // USAGE_MEDIA + MAY_DUCK so the game keeps playing and only dips while friends talk.
    // Never USAGE_VOICE_COMMUNICATION: that would send the game's audio to the call path.
    private fun requestGameFriendlyAudioFocus() {
        val am = getSystemService(AudioManager::class.java)
        am.mode = AudioManager.MODE_NORMAL
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(false)
            .build()
        am.requestAudioFocus(request)
    }

    // Foreground microphone service, started before the first join so the mic survives the game.
    private fun startVoiceService() {
        if (serviceStarted) return
        val intent = Intent(this, VoiceService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        serviceStarted = true
    }

    private fun joinRoom() {
        val code = codeInput.text.toString().trim().uppercase()
        if (!code.matches(Regex("[A-Z0-9]{4,6}"))) {
            status.text = "الكود 4 لـ6 حروف وأرقام"
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            status.text = "لازم إذن الميكروفون الأول"
            askPermissions()
            return
        }
        startVoiceService()
        status.text = "بدخل روم $code..."
        transport.join(code, "لاعب")
    }

    private fun toggleMute() {
        muted = !muted
        transport.setMuted(muted)
        status.text = if (muted) "الميكروفون مقفول" else "الميكروفون مفتوح"
    }

    private fun leaveRoom() {
        transport.leave()
        if (serviceStarted) {
            stopService(Intent(this, VoiceService::class.java))
            serviceStarted = false
        }
        status.text = "خرجت من الروم"
    }

    override fun onStatus(text: String) {
        runOnUiThread { status.text = text }
    }

    override fun onPeerJoined(id: String) {
        runOnUiThread { status.text = "صاحبك دخل الروم" }
    }

    override fun onPeerLeft(id: String) {
        runOnUiThread { status.text = "صاحبك خرج" }
    }

    override fun onDestroy() {
        transport.leave()
        super.onDestroy()
    }
}
