package com.hamdy.voiceroom

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Direct first, relay only when it has to be.
 *
 * join() starts the phone-to-phone path. If ICE cannot connect (symmetric NAT,
 * carrier CGNAT) or the room has more than two people, it falls back to LiveKit
 * automatically, which spends the local relay budget. When that budget is used up
 * the call is refused with a plain message instead of silently running up minutes.
 */
class HybridTransport(private val context: Context) : VoiceTransport {

    private var listener: VoiceTransport.Listener? = null
    private val p2p = P2PTransport(context)
    private var relay: LiveKitTransport? = null
    private var mode = "connecting"
    private var code = ""
    private var name = ""
    private var relayActive = false
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            if (!relayActive) return
            RelayBudget.add(context, 1)
            val used = RelayBudget.usedToday(context)
            listener?.onRelayMinutes(used, RelayBudget.CAP_MINUTES)
            if (used >= RelayBudget.CAP_MINUTES) {
                stopRelay(
                    "المكالمة المباشرة مش شغالة على الشبكة دي، ورصيد السيرفر النهاردة خلص " +
                        "(${RelayBudget.CAP_MINUTES} دقيقة). الروم هتقفل."
                )
            } else {
                handler.postDelayed(this, 60_000)
            }
        }
    }

    override fun setListener(listener: VoiceTransport.Listener) {
        this.listener = listener
        p2p.setListener(p2pListener)
        relay?.setListener(relayListener)
    }

    override fun join(roomCode: String, displayName: String) {
        code = roomCode
        name = displayName
        mode = "connecting"
        listener?.onMode("connecting")
        listener?.onRelayMinutes(RelayBudget.usedToday(context), RelayBudget.CAP_MINUTES)
        p2p.setListener(p2pListener)
        p2p.join(roomCode, displayName)
    }

    override fun leave() {
        handler.removeCallbacks(ticker)
        relayActive = false
        p2p.leave()
        relay?.leave()
        relay = null
        mode = "idle"
    }

    override fun setMuted(muted: Boolean) {
        p2p.setMuted(muted)
        relay?.setMuted(muted)
    }

    override fun sendChat(text: String) {
        // The relay carries the data channel; the direct path is audio only for now.
        val r = relay
        if (r != null) r.sendChat(text) else listener?.onStatus("الشات بيشتغل في وضع السيرفر بس")
    }

    override fun sendLock(locked: Boolean) {
        val r = relay
        if (r != null) r.sendLock(locked) else listener?.onStatus("قفل الروم بيشتغل في وضع السيرفر بس")
    }

    private fun startRelay(reason: String) {
        if (relayActive || relay != null) return
        if (RelayBudget.remainingToday(context) <= 0) {
            mode = "blocked"
            listener?.onMode("blocked")
            listener?.onStatus(
                "الاتصال المباشر فشل، ورصيد السيرفر النهاردة خلص " +
                    "(${RelayBudget.CAP_MINUTES} دقيقة). اقفل الروم وجرب تاني بكرة."
            )
            return
        }
        listener?.onStatus("الاتصال المباشر مش متاح ($reason)، بحوّل على السيرفر...")
        val r = LiveKitTransport(context)
        relay = r
        r.setListener(relayListener)
        r.join(code, name)
        relayActive = true
        mode = "relay"
        listener?.onMode("relay")
        handler.postDelayed(ticker, 60_000)
    }

    private fun stopRelay(message: String) {
        handler.removeCallbacks(ticker)
        relayActive = false
        relay?.leave()
        relay = null
        mode = "blocked"
        listener?.onMode("blocked")
        listener?.onStatus(message)
    }

    private val p2pListener = object : VoiceTransport.Listener {
        override fun onStatus(text: String) { listener?.onStatus(text) }
        override fun onPeerJoined(id: String) { listener?.onPeerJoined(id) }
        override fun onPeerLeft(id: String) { listener?.onPeerLeft(id) }
        override fun onSpeaking(ids: List<String>) { listener?.onSpeaking(ids) }
        override fun onChatMessage(from: String, text: String) { listener?.onChatMessage(from, text) }
        override fun onLockChanged(locked: Boolean, by: String) { listener?.onLockChanged(locked, by) }

        override fun onMode(newMode: String) {
            when (newMode) {
                "direct" -> {
                    mode = "direct"
                    listener?.onMode("direct")
                    listener?.onStatus("المكالمة مباشرة بين الجهازين")
                }
                "group" -> startRelay("الروم فيها أكتر من شخصين")
                "failed" -> startRelay("الشبكة مش سامحة باتصال مباشر")
            }
        }
    }

    private val relayListener = object : VoiceTransport.Listener {
        override fun onStatus(text: String) { listener?.onStatus(text) }
        override fun onPeerJoined(id: String) { listener?.onPeerJoined(id) }
        override fun onPeerLeft(id: String) { listener?.onPeerLeft(id) }
        override fun onSpeaking(ids: List<String>) { listener?.onSpeaking(ids) }
        override fun onChatMessage(from: String, text: String) { listener?.onChatMessage(from, text) }
        override fun onLockChanged(locked: Boolean, by: String) { listener?.onLockChanged(locked, by) }
    }
}
