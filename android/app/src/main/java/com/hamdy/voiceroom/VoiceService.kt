package com.hamdy.voiceroom

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat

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

    override fun onCreate() {
        super.onCreate()
        instance = this
        transport = TransportFactory.create(this).also { it.setListener(this) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        createChannel()
        startForegroundNow()
        when (intent?.action) {
            ACTION_JOIN -> intent.getStringExtra(EXTRA_CODE)?.let { join(it) }
            ACTION_LEAVE -> leave()
            ACTION_SHOW_OVERLAY -> showOverlay()
            ACTION_HIDE_OVERLAY -> hideOverlay()
            ACTION_TOGGLE_MUTE -> toggleMute()
        }
        return START_STICKY
    }

    fun join(code: String) {
        peers.clear()
        transport?.join(code, "لاعب")
        bubble?.setPeers(emptyList())
    }

    fun leave() {
        transport?.leave()
        peers.clear()
        hideOverlay()
    }

    fun toggleMute(): Boolean {
        muted = !muted
        transport?.setMuted(muted)
        bubble?.setMuted(muted)
        return muted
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
            onClose = { hideOverlay() },
        ).also {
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

    // --- notification ------------------------------------------------------------

    private fun startForegroundNow() {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("الروم الصوتي شغال")
            .setContentText("الميكروفون شغال وانت بتلعب")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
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
