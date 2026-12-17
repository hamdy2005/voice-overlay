package com.hamdy.voiceroom

// Transport abstraction: the app never hard-codes one voice transport.
// LiveKitTransport = LiveKit Cloud room service (TURN included).
interface VoiceTransport {

    interface Listener {
        fun onStatus(text: String)
        fun onPeerJoined(id: String)
        fun onPeerLeft(id: String)
        // Who is talking right now (LiveKit ActiveSpeakersChanged). Empty = silence.
        fun onSpeaking(ids: List<String>) {}
        // In-room text message, carried over LiveKit's data channel.
        fun onChatMessage(from: String, text: String) {}
        // Host locked or unlocked the room (advisory until the token endpoint enforces it).
        fun onLockChanged(locked: Boolean, by: String) {}
    }

    fun join(roomCode: String, displayName: String)
    fun leave()
    fun setMuted(muted: Boolean)
    fun setListener(listener: Listener)

    /** Optional: only LiveKit can carry chat and lock. */
    fun sendChat(text: String) {}
    fun sendLock(locked: Boolean) {}
}

enum class TransportKind { LIVEKIT }

object TransportFactory {
    var kind: TransportKind = TransportKind.LIVEKIT

    fun create(context: android.content.Context): VoiceTransport = when (kind) {
        TransportKind.LIVEKIT -> LiveKitTransport(context)
    }
}
