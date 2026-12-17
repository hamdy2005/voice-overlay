package com.hamdy.voiceroom

// Transport abstraction: the app never hard-codes one voice transport.
// LiveKitTransport = LiveKit Cloud room service (primary, TURN included).
// MeshTransport    = our signalling Worker + direct WebRTC mesh (fallback).
interface VoiceTransport {
    interface Listener {
        fun onStatus(text: String)
        fun onPeerJoined(id: String)
        fun onPeerLeft(id: String)
    }

    fun join(roomCode: String, displayName: String)
    fun leave()
    fun setMuted(muted: Boolean)
    fun setListener(listener: Listener)
}

enum class TransportKind { LIVEKIT, MESH }

object TransportFactory {
    // LiveKit is the primary path. Switch here (or from settings later) without touching UI code.
    var kind: TransportKind = TransportKind.LIVEKIT

    fun create(context: android.content.Context): VoiceTransport = when (kind) {
        TransportKind.LIVEKIT -> LiveKitTransport(context)
        TransportKind.MESH -> MeshTransport(context)
    }
}
