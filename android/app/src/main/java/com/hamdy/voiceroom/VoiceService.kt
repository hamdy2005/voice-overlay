package com.hamdy.voiceroom

import android.Manifest
import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Foreground microphone service. It owns the voice transport and the floating
 * bubble, so the call and the bubble keep running when the app is in the
 * background over a game.
 */
class VoiceService : Service(), VoiceTransport.Listener {

    companion object {
        const val ACTION_STOP = "com.hamdy.voiceroom.STOP"
        const val ACTION_JOIN = "com.hamdy.voiceroom.JOIN"
        const val ACTION_LEAVE = "com.hamdy.voiceroom.LEAVE"
        const val ACTION_SHOW_OVERLAY = "com.hamdy.voiceroom.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "com.hamdy.voiceroom.HIDE_OVERLAY"
        const val ACTION_TOGGLE_MUTE = "com.hamdy.voiceroom.TOGGLE_MUTE"
        const val EXTRA_CODE = "code"

        private const val CHANNEL_ID = "voice_room"
        private const val NOTIFICATION_ID = 1

        @Volatile
        var instance: VoiceService? = null
            private set

        /** The activity, when it is on screen. Null while the app is in the background. */
        @Volatile
        var uiListener: VoiceTransport.Listener? = null
    }

    private var transport: VoiceTransport? = null
    private var bubble: OverlayBubble? = null
    private val peers = LinkedHashSet<String>()
    private var speaking: List<String> = emptyList()

    var muted = false
        private set
    var locked = false
        private set
    var isHost = false
        private set

    /** Push-to-talk: the mic opens only while the button (or bubble) is held. */
    private var pttEnabled = false
    /** Low-data mode: same behaviour as push-to-talk, which is what actually saves data on voice. */
    private var dataSaver = false
    private var pttHeld = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        transport = TransportFactory.create(this).also { it.setListener(this) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Nothing to keep alive: no intent (the system restarted us) or an explicit stop.
        if (intent?.action == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_STOP -> {
                leave()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_LEAVE -> {
                leave()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        createChannel()
        startForegroundNow()
        when (intent.action) {
            ACTION_JOIN -> intent.getStringExtra(EXTRA_CODE)?.let { join(it) }
            ACTION_SHOW_OVERLAY -> showOverlay()
            ACTION_HIDE_OVERLAY -> hideOverlay()
            ACTION_TOGGLE_MUTE -> toggleMute()
        }
        // Not sticky: a system restart with an empty intent would show a microphone
        // notification with nothing behind it. The app starts us again on join.
        return START_NOT_STICKY
    }

    fun join(code: String) {
        peers.clear()
        isHost = false
        transport?.join(code, playerName())
        bubble?.setPeers(emptyList())
        // The first one in the room is the host: nobody arrives after us, so we own the lock.
        android.os.Handler(mainLooper).postDelayed({
            if (peers.isEmpty() && instance === this) {
                isHost = true
                uiListener?.onStatus("انت صاحب الروم، تقدر تقفلها")
            }
        }, 1500)
    }

    /** A stable short id per phone, so the people list can tell players apart. */
    private fun playerName(): String {
        val prefs = getSharedPreferences("voice_room", MODE_PRIVATE)
        val id = prefs.getString("player_id", null) ?: (1000..9999).random().toString().also {
            prefs.edit().putString("player_id", it).apply()
        }
        return "لاعب-$id"
    }

    fun leave() {
        transport?.leave()
        peers.clear()
        hideOverlay()
    }

    fun toggleMute(): Boolean {
        muted = !muted
        applyMute()
        return muted
    }

    fun setPushToTalk(enabled: Boolean) {
        pttEnabled = enabled
        if (enabled) muted = false
        applyMute()
    }

    fun setDataSaver(enabled: Boolean) {
        dataSaver = enabled
        if (enabled) muted = false
        applyMute()
    }

    fun pushToTalkDown() {
        pttHeld = true
        applyMute()
    }

    fun pushToTalkUp() {
        pttHeld = false
        applyMute()
    }

    /** Mic is open only when not muted and, in push-to-talk / low-data mode, only while held. */
    private fun applyMute() {
        val handsFree = !(pttEnabled || dataSaver)
        val effective = muted || (!handsFree && !pttHeld)
        transport?.setMuted(effective)
        bubble?.setMuted(effective)
    }

    fun setRoomLock(lockedNow: Boolean) {
        if (!isHost) return
        locked = lockedNow
        transport?.sendLock(lockedNow)
        uiListener?.onLockChanged(lockedNow, "أنا")
    }

    fun sendChat(text: String) {
        if (text.isBlank()) return
        transport?.sendChat(text.trim())
    }

    fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) return
        if (bubble != null) return
        bubble = OverlayBubble(
            context = this,
            onTap = { toggleMute() },
            // Closing the bubble must never leave the microphone running silently:
            // it leaves the room and stops the service.
            onClose = {
                hideOverlay()
                leave()
                stopSelf()
            },
            onPtt = { pressed -> if (pressed) pushToTalkDown() else pushToTalkUp() },
        ).also {
            it.setPtt(pttEnabled || dataSaver)
            it.setMuted(muted)
            it.setPeers(peers.toList())
            it.setSpeaking(speaking)
            it.show()
        }
    }

    fun hideOverlay() {
        bubble?.hide()
        bubble = null
    }

    fun overlayVisible(): Boolean = bubble != null

    // --- VoiceTransport.Listener -------------------------------------------------

    override fun onStatus(text: String) {
        uiListener?.onStatus(text)
    }

    override fun onPeerJoined(id: String) {
        peers.add(id)
        bubble?.setPeers(peers.toList())
        uiListener?.onPeerJoined(id)
    }

    override fun onPeerLeft(id: String) {
        peers.remove(id)
        speaking = speaking.filter { it != id }
        bubble?.setPeers(peers.toList())
        bubble?.setSpeaking(speaking)
        uiListener?.onPeerLeft(id)
    }

    override fun onSpeaking(ids: List<String>) {
        speaking = ids
        bubble?.setSpeaking(ids)
        uiListener?.onSpeaking(ids)
    }

    override fun onChatMessage(from: String, text: String) {
        uiListener?.onChatMessage(from, text)
    }

    override fun onLockChanged(lockedNow: Boolean, by: String) {
        locked = lockedNow
        uiListener?.onLockChanged(lockedNow, by)
    }

    override fun onMode(mode: String) {
        uiListener?.onMode(mode)
        // Direct failed and the relay budget is gone: close the room instead of pretending.
        if (mode == "blocked") {
            leave()
            stopSelf()
        }
    }

    override fun onRelayMinutes(used: Int, cap: Int) {
        uiListener?.onRelayMinutes(used, cap)
    }

    // --- notification ------------------------------------------------------------

    private fun startForegroundNow() {
        // Android 14 throws SecurityException for a microphone foreground service without
        // the runtime permission, so stop instead of crashing.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return
        }
        val muteIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VoiceService::class.java).setAction(ACTION_TOGGLE_MUTE),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val exitIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, VoiceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("الروم الصوتي شغال")
            .setContentText("الميكروفون شغال وانت بتلعب")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(0, "كتم / فتح", muteIntent)
            .addAction(0, "خروج", exitIntent)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "روم صوتي", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onDestroy() {
        hideOverlay()
        transport?.leave()
        if (instance === this) instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
