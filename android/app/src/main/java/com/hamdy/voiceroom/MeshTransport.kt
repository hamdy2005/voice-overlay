package com.hamdy.voiceroom

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaRecorder
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.TimeUnit

/**
 * Fallback path: our signalling Worker + direct WebRTC mesh.
 * One PeerConnection per remote peer, so a room of four keeps three live connections.
 * Signalling messages only on join/leave/negotiation. No heartbeat: Durable Object
 * messages count as requests.
 */
class MeshTransport(private val context: Context) : VoiceTransport {

    private var listener: VoiceTransport.Listener? = null
    private var ws: WebSocket? = null
    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var localTrack: AudioTrack? = null
    private var selfId: String? = null
    private var muted = false

    private val peers = LinkedHashMap<String, PeerConnection>()
    private val remoteTracks = LinkedHashMap<String, AudioTrack>()

    // 0 = no WebSocket ping interval, so signalling stays quiet between joins.
    private val http = OkHttpClient.Builder()
        .pingInterval(0, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .build()

    override fun setListener(listener: VoiceTransport.Listener) {
        this.listener = listener
    }

    override fun join(roomCode: String, displayName: String) {
        initWebRtc()
        val encodedName = java.net.URLEncoder.encode(displayName, "UTF-8")
        val url = "${BuildConfig.SIGNALING_URL}/?room=$roomCode&name=$encodedName"
        ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { onSignal(JSONObject(text)) }
                    .onFailure { listener?.onStatus("رسالة إشارة غير مفهومة") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                listener?.onStatus("الاتصال فشل: ${t.message}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                listener?.onStatus("اتقفل الاتصال بالروم")
            }
        })
    }

    override fun leave() {
        ws?.close(1000, "leave")
        ws = null
        peers.values.forEach { it.close() }
        peers.clear()
        remoteTracks.clear()
        selfId = null
    }

    override fun setMuted(muted: Boolean) {
        this.muted = muted
        localTrack?.setEnabled(!muted)
    }

    private fun initWebRtc() {
        if (factory != null) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        // USAGE_MEDIA keeps capture and playout on the media path, so game audio keeps
        // playing next to the friends instead of being routed to the call path.
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        adm = JavaAudioDeviceModule.builder(context)
            .setAudioAttributes(attributes)
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .setSampleRate(48000)
            .createAudioDeviceModule()
        val f = PeerConnectionFactory.builder()
            .setOptions(PeerConnectionFactory.Options())
            .setAudioDeviceModule(adm)
            .createPeerConnectionFactory()
        factory = f
        localTrack = f.createAudioTrack("mic", f.createAudioSource(MediaConstraints()))
            .apply { setEnabled(!muted) }
    }

    private fun peerFor(remoteId: String): PeerConnection {
        peers[remoteId]?.let { return it }
        val iceServers = ICE_URLS.map { PeerConnection.IceServer.builder(it).createIceServer() }
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }
        val pc = factory!!.createPeerConnection(config, observerFor(remoteId))!!
        localTrack?.let { pc.addTrack(it, listOf("voice-room")) }
        peers[remoteId] = pc
        return pc
    }

    private fun observerFor(remoteId: String) = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            listener?.onStatus("حالة الاتصال: $state")
            if (state == PeerConnection.IceConnectionState.FAILED) restartIce(remoteId)
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
        override fun onIceCandidate(candidate: IceCandidate?) {
            candidate ?: return
            send(
                JSONObject().put("type", "ice").put("to", remoteId)
                    .put("candidate", candidate.sdp)
                    .put("sdpMid", candidate.sdpMid)
                    .put("sdpMLineIndex", candidate.sdpMLineIndex)
            )
        }
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onAddStream(stream: MediaStream?) {
            stream?.audioTracks?.forEach { track ->
                track.setEnabled(true)
                remoteTracks[remoteId] = track
            }
        }
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(channel: DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) = Unit
        // Remote audio arrives here with UNIFIED_PLAN. Playout runs through the audio
        // device module, so keeping the track enabled is enough to hear the peer.
        override fun onTrack(transceiver: RtpTransceiver?) {
            val track = transceiver?.receiver?.track()
            if (track is AudioTrack) {
                track.setEnabled(true)
                remoteTracks[remoteId] = track
            }
        }
    }

    private fun restartIce(remoteId: String) {
        val pc = peers[remoteId] ?: return
        pc.restartIce()
        pc.createOffer(sdpObserver(pc) { sdp ->
            send(JSONObject().put("type", "offer").put("to", remoteId).put("sdp", sdp.description))
        }, MediaConstraints())
    }

    private fun onSignal(msg: JSONObject) {
        when (msg.optString("type")) {
            "welcome" -> {
                selfId = msg.optString("id")
                val existing = msg.optJSONArray("peers")
                val count = existing?.length() ?: 0
                listener?.onStatus(if (count == 0) "انت لوحدك، مستني صاحبك" else "بنتصل بـ$count")
                for (i in 0 until count) {
                    val remote = existing!!.getString(i)
                    listener?.onPeerJoined(remote)
                    val pc = peerFor(remote)
                    pc.createOffer(sdpObserver(pc) { sdp ->
                        send(JSONObject().put("type", "offer").put("to", remote).put("sdp", sdp.description))
                    }, MediaConstraints())
                }
            }
            "peer-joined" -> {
                val remote = msg.optString("id")
                if (remote.isNotEmpty()) {
                    peerFor(remote)
                    listener?.onPeerJoined(remote)
                }
            }
            "offer" -> {
                val from = msg.optString("from")
                val pc = peerFor(from)
                pc.setRemoteDescription(
                    simpleObserver(),
                    SessionDescription(SessionDescription.Type.OFFER, msg.optString("sdp"))
                )
                pc.createAnswer(sdpObserver(pc) { sdp ->
                    send(JSONObject().put("type", "answer").put("to", from).put("sdp", sdp.description))
                }, MediaConstraints())
            }
            "answer" -> {
                val from = msg.optString("from")
                peers[from]?.setRemoteDescription(
                    simpleObserver(),
                    SessionDescription(SessionDescription.Type.ANSWER, msg.optString("sdp"))
                )
            }
            "ice" -> {
                val from = msg.optString("from")
                peers[from]?.addIceCandidate(
                    IceCandidate(
                        msg.optString("sdpMid"),
                        msg.optInt("sdpMLineIndex"),
                        msg.optString("candidate")
                    )
                )
            }
            "peer-left" -> {
                val id = msg.optString("id")
                peers.remove(id)?.close()
                remoteTracks.remove(id)
                listener?.onPeerLeft(id)
            }
        }
    }

    private fun sdpObserver(pc: PeerConnection, onLocal: (SessionDescription) -> Unit) =
        object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                sdp ?: return
                pc.setLocalDescription(simpleObserver(), sdp)
                onLocal(sdp)
            }
            override fun onSetSuccess() = Unit
            override fun onCreateFailure(error: String?) {
                listener?.onStatus("خطأ في الصوت: $error")
            }
            override fun onSetFailure(error: String?) {
                listener?.onStatus("خطأ في الصوت: $error")
            }
        }

    private fun simpleObserver() = object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }

    private fun send(message: JSONObject) {
        ws?.send(message.toString())
    }

    private companion object {
        val ICE_URLS = listOf(
            "stun:stun.cloudflare.com:3478",
            "stun:stun.l.google.com:19302"
        )
    }
}
