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
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = s
        s.launch {
            try {
                listener?.onStatus("بجيب توكن الروم...")
                val token = fetchToken(roomCode, displayName)
                val r = LiveKit.create(context)
                room = r
                watchEvents(r)
                listener?.onStatus("بدخل الروم...")
                r.connect(BuildConfig.LIVEKIT_URL, token)
                r.localParticipant.setMicrophoneEnabled(!muted)
                listener?.onStatus("انت في الروم $roomCode")
            } catch (e: Exception) {
                listener?.onStatus("دخول الروم فشل: ${e.message}")
            }
        }
    }

    override fun leave() {
        eventsJob?.cancel(); eventsJob = null
        runCatching { room?.disconnect() }
        room = null
        scope?.cancel(); scope = null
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
        val body = JSONObject().put("t", "chat").put("text", text).toString().toByteArray()
        scope?.launch {
            runCatching { room?.localParticipant?.publishData(body, topic = "chat") }
        }
    }

    /** Host locks the room for everyone in it. */
    override fun sendLock(locked: Boolean) {
        val body = JSONObject().put("t", "lock").put("locked", locked).toString().toByteArray()
        scope?.launch {
            runCatching { room?.localParticipant?.publishData(body, topic = "chat") }
        }
    }

    /** POST {room, name} to the token endpoint, get {token} back. See TOKEN-ENDPOINT.md. */
    private suspend fun fetchToken(roomCode: String, displayName: String): String =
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
                val token = JSONObject(text).optString("token")
                if (token.isEmpty()) throw IllegalStateException("مفيش توكن في رد السيرفر")
                token
            }
        }
}
