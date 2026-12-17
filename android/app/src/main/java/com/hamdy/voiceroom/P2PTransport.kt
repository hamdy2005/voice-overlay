package com.hamdy.voiceroom

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import livekit.org.webrtc.AudioSource
import livekit.org.webrtc.AudioTrack
import livekit.org.webrtc.DataChannel
import livekit.org.webrtc.IceCandidate
import livekit.org.webrtc.MediaConstraints
import livekit.org.webrtc.MediaStream
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.RtpReceiver
import livekit.org.webrtc.SdpObserver
import livekit.org.webrtc.SessionDescription

/**
 * Direct phone-to-phone voice: our own signalling worker plus public STUN.
 *
 * The newest joiner offers, the peers already in the room answer, and media goes
 * straight between the two phones, so a call costs nothing and works without any
 * relay service. It uses the WebRTC build LiveKit already ships (relocated to
 * livekit.org.webrtc), so the APK carries one WebRTC stack, not two. If ICE cannot connect (symmetric NAT, carrier CGNAT) it reports
 * "failed" and HybridTransport falls back to LiveKit.
 *
 * 1:1 only. A third person in the room means relay.
 */
class P2PTransport(
    private val context: Context,
    private val signalingBase: String = BuildConfig.SIGNALING_URL,
) : VoiceTransport {

    companion object {
        /** No direct connection in this long means the network will not allow it. */
        private const val DIRECT_TIMEOUT_MS = 12_000L
    }

    private var listener: VoiceTransport.Listener? = null
    private var socket: WebSocket? = null
    private var factory: PeerConnectionFactory? = null
    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null
    private var pc: PeerConnection? = null
    private var remoteId: String? = null
    private var direct = false
    private var finished = false
    private var peers = 0
    private var muted = false
    private val handler = Handler(Looper.getMainLooper())
    private val watchdog = Runnable { if (!direct && !finished) finish("failed") }

    override fun setListener(listener: VoiceTransport.Listener) {
        this.listener = listener
    }

    override fun join(roomCode: String, displayName: String) {
        initWebRtc()
        val name = java.net.URLEncoder.encode(displayName, "UTF-8")
        val url = "$signalingBase/?room=$roomCode&name=$name"
        socket = OkHttpClient().newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    onSignal(JSONObject(text))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    finish("failed")
                }
            },
        )
        handler.postDelayed(watchdog, DIRECT_TIMEOUT_MS)
    }

    override fun leave() {
        finished = true
        handler.removeCallbacks(watchdog)
        socket?.close(1000, "leave")
        socket = null
        pc?.close()
        pc = null
        localTrack?.dispose()
        localTrack = null
        audioSource?.dispose()
        audioSource = null
    }

    override fun setMuted(muted: Boolean) {
        this.muted = muted
        localTrack?.setEnabled(!muted)
    }

    private fun finish(state: String) {
        if (finished) return
        finished = true
        handler.removeCallbacks(watchdog)
        listener?.onMode(state)
    }

    private fun initWebRtc() {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        audioSource = factory?.createAudioSource(MediaConstraints())
        localTrack = factory?.createAudioTrack("audio0", audioSource)
        localTrack?.setEnabled(!muted)
    }

    private fun onSignal(message: JSONObject) {
        when (message.optString("type")) {
            "welcome" -> {
                val list = message.optJSONArray("peers")
                peers = list?.length() ?: 0
                if (peers > 1) {
                    // More than one other phone: this is a group call, direct 1:1 does not cover it.
                    finish("group")
                    return
                }
                if (peers == 1) {
                    // We are the newest, so we make the offer.
                    val other = list!!.getString(0)
                    offerTo(other)
                }
            }
            "peer-joined" -> {
                peers += 1
                if (peers > 1) finish("group")
            }
            "offer" -> {
                val from = message.optString("from")
                val sdp = message.optString("sdp")
                val connection = ensurePeerConnection(from)
                connection.setRemoteDescription(
                    observer(),
                    SessionDescription(SessionDescription.Type.OFFER, sdp),
                )
                connection.createAnswer(
                    observer { answer ->
                        connection.setLocalDescription(observer(), answer)
                        send(JSONObject().put("type", "answer").put("to", from).put("sdp", answer.description))
                    },
                    MediaConstraints(),
                )
            }
            "answer" -> {
                val sdp = message.optString("sdp")
                pc?.setRemoteDescription(
                    observer(),
                    SessionDescription(SessionDescription.Type.ANSWER, sdp),
                )
            }
            "ice" -> {
                val candidate = IceCandidate(
                    message.optString("sdpMid"),
                    message.optInt("sdpMLineIndex"),
                    message.optString("candidate"),
                )
                pc?.addIceCandidate(candidate)
            }
            "peer-left" -> {
                listener?.onPeerLeft(message.optString("id"))
                if (!direct) finish("failed")
            }
        }
    }

    private fun offerTo(remote: String) {
        val connection = ensurePeerConnection(remote)
        connection.createOffer(
            observer { offer ->
                connection.setLocalDescription(observer(), offer)
                send(JSONObject().put("type", "offer").put("to", remote).put("sdp", offer.description))
            },
            MediaConstraints(),
        )
    }

    private fun ensurePeerConnection(remote: String): PeerConnection {
        pc?.let { return it }
        remoteId = remote
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        )
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val connection = factory?.createPeerConnection(config, peerObserver)
            ?: throw IllegalStateException("WebRTC مش جاهز")
        localTrack?.let { connection.addTrack(it, listOf("voice")) }
        pc = connection
        return connection
    }

    private val peerObserver = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            val to = remoteId ?: return
            send(
                JSONObject()
                    .put("type", "ice")
                    .put("to", to)
                    .put("candidate", candidate.sdp)
                    .put("sdpMid", candidate.sdpMid)
                    .put("sdpMLineIndex", candidate.sdpMLineIndex),
            )
        }

        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            when (state) {
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> {
                    if (!direct) {
                        direct = true
                        handler.removeCallbacks(watchdog)
                        listener?.onMode("direct")
                    }
                }
                PeerConnection.IceConnectionState.FAILED -> finish("failed")
                PeerConnection.IceConnectionState.DISCONNECTED -> if (!direct) finish("failed")
                else -> Unit
            }
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
    }

    private fun observer(onLocal: (SessionDescription) -> Unit = {}) = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = onLocal(description)
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) = finish("failed")
        override fun onSetFailure(error: String?) = finish("failed")
    }

    private fun send(message: JSONObject) {
        socket?.send(message.toString())
    }
}
