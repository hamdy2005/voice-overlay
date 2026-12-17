package com.hamdy.voiceroom

import android.content.Context
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.room.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Primary voice path: LiveKit Cloud.
 *
 * Joining a room = POST the room code to our token endpoint, then Room.connect(url, token).
 * The room code is the LiveKit room name, so 1v1 and rooms of four use the same code.
 * TURN comes with LiveKit Cloud; the app never holds the LiveKit API secret.
 */
class LiveKitTransport(private val context: Context) : VoiceTransport {

    private var listener: VoiceTransport.Listener? = null
    private var room: Room? = null
    private var scope: CoroutineScope? = null
    private var eventsJob: Job? = null
    private var teardown: Job? = null
    private var muted = false

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    override fun setListener(listener: VoiceTransport.Listener) {
        this.listener = listener
    }

    override fun join(roomCode: String, displayName: String) {
        leave()
        val previous = teardown
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = s
        s.launch {
            // Wait for the old session to finish disconnecting, otherwise an old room
            // can overlap the new one and hold the microphone.
            runCatching { previous?.join() }
            try {
                listener?.onStatus("بجيب توكن الروم...")
                val grant = fetchToken(roomCode, displayName)
                val r = LiveKit.create(context)
                room = r
                watchEvents(r)
                listener?.onStatus("بدخل الروم...")
                // The token response carries the LiveKit URL; BuildConfig is only the fallback,
                // so the server can be moved without shipping a new APK.
                r.connect(grant.url.ifEmpty { BuildConfig.LIVEKIT_URL }, grant.token)
                // If the microphone does not come up, say so: otherwise he sits in the room
                // with no outgoing audio and no idea why nobody answers.
                val micResult: Any? = runCatching { r.localParticipant.setMicrophoneEnabled(!muted) }
                    .onFailure { listener?.onStatus("الميكروفون ما اشتغلش: ${it.message}") }
                    .getOrNull()
                if (micResult == false) {
                    listener?.onStatus("الميكروفون ما اشتغلش، صوتك مش هيوصل للروم. جرّب تخرج وتدخل تاني")
                } else {
                    listener?.onStatus("انت في الروم $roomCode")
                }
            } catch (e: Exception) {
                listener?.onStatus("دخول الروم فشل: ${e.message}")
            }
        }
    }

    override fun leave() {
        eventsJob?.cancel(); eventsJob = null
        val closing = room
        val closingScope = scope
        room = null
        scope = null
        // Disconnect and release off the caller's thread; join() waits on this job so a
        // new session never overlaps an old one.
        teardown = closingScope?.launch {
            runCatching { closing?.disconnect() }
            // release() frees the WebRTC peer connections and the audio device; without it
            // repeated joins leak resources and the microphone eventually stops working.
            runCatching { closing?.release() }
            closingScope.cancel()
        }
    }

    override fun setMuted(muted: Boolean) {
        this.muted = muted
        scope?.launch { room?.localParticipant?.setMicrophoneEnabled(!muted) }
    }

    private fun watchEvents(r: Room) {
        eventsJob = scope?.launch {
            r.events.events.collect { event ->
                when (event) {
                    is RoomEvent.ParticipantConnected ->
                        listener?.onPeerJoined(event.participant.identity?.value ?: "player")
                    is RoomEvent.ParticipantDisconnected ->
                        listener?.onPeerLeft(event.participant.identity?.value ?: "player")
                    is RoomEvent.Disconnected ->
                        listener?.onStatus("الاتصال بالروم اتقطع")
                    is RoomEvent.ActiveSpeakersChanged ->
                        listener?.onSpeaking(event.speakers.mapNotNull { it.identity?.value })
                    is RoomEvent.DataReceived -> {
                        val text = runCatching { String(event.data) }.getOrNull() ?: return@collect
                        val json = runCatching { JSONObject(text) }.getOrNull() ?: return@collect
                        if (json.optString("t") == "lock") {
                            listener?.onLockChanged(
                                json.optBoolean("locked"),
                                event.participant?.identity?.value ?: "لاعب",
                            )
                        }
                        if (json.optString("t") == "chat") {
                            listener?.onChatMessage(
                                event.participant?.identity?.value ?: "لاعب",
                                json.optString("text"),
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    /** In-room chat over the data channel: no extra server, no extra socket. */
    override fun sendChat(text: String) {
        publish(JSONObject().put("t", "chat").put("text", text))
    }

    /** Host locks the room for everyone in it. */
    override fun sendLock(locked: Boolean) {
        publish(JSONObject().put("t", "lock").put("locked", locked))
    }

    /** Send a data-channel message and say so out loud when it fails. */
    private fun publish(payload: JSONObject) {
        val bytes = payload.toString().toByteArray()
        val active = scope
        if (active == null || room == null) {
            listener?.onStatus("الرسالة ما اتبعتتش: انت مش في روم")
            return
        }
        active.launch {
            try {
                room?.localParticipant?.publishData(bytes, topic = "chat")
            } catch (e: Exception) {
                listener?.onStatus("الرسالة ما اتبعتتش: ${e.message}")
            }
        }
    }

    /** POST {room, name} to the token endpoint, get {token} back. See TOKEN-ENDPOINT.md. */
    private data class TokenGrant(val token: String, val url: String)

    private suspend fun fetchToken(roomCode: String, displayName: String): TokenGrant =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().put("room", roomCode).put("name", displayName).toString()
            val request = Request.Builder()
                .url(BuildConfig.TOKEN_ENDPOINT)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException("token ${response.code}: $text")
                }
                val json = JSONObject(text)
                val token = json.optString("token")
                if (token.isEmpty()) throw IllegalStateException("مفيش توكن في رد السيرفر")
                TokenGrant(token = token, url = json.optString("url"))
            }
        }
}
