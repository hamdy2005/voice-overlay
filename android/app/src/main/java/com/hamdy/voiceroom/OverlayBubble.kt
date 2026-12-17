package com.hamdy.voiceroom

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * The floating mic button that stays over the game.
 *
 * One small draggable bubble: tap to mute/unmute, the × closes it. The ring takes
 * the colour of whoever is talking, and a row of dots shows one colour per player
 * in the room, brightening while that player speaks.
 *
 * It is an overlay window (SYSTEM_ALERT_WINDOW), so it lives in the foreground
 * service, not in the activity: leaving the app does not remove it.
 */
class OverlayBubble(
    private val context: Context,
    private val onTap: () -> Unit,
    private val onClose: () -> Unit,
    private val onPtt: (Boolean) -> Unit = {},
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var circle: TextView? = null
    private var dots: LinearLayout? = null
    private var muted = false
    private var peers: List<String> = emptyList()
    private var speaking: List<String> = emptyList()
    private var ptt = false

    private val sizePx = dp(64)

    fun show() {
        if (root != null) return
        val container = FrameLayout(context)
        val mic = TextView(context).apply {
            text = "🎤"
            textSize = 26f
            gravity = Gravity.CENTER
        }
        val close = TextView(context).apply {
            text = "×"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        container.addView(mic, FrameLayout.LayoutParams(sizePx, sizePx))
        container.addView(
            close,
            FrameLayout.LayoutParams(dp(20), dp(20)).apply { gravity = Gravity.TOP or Gravity.END },
        )
        container.addView(
            row,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(10)).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(4)
            },
        )

        close.setOnClickListener { onClose() }

        val layout = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(160)
        }

        container.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startX = 0
            private var startY = 0
            private var dragged = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val p = params ?: return false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = p.x
                        startY = p.y
                        dragged = false
                        if (ptt) onPtt(true)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (abs(dx) > dp(6) || abs(dy) > dp(6)) dragged = true
                        if (dragged) {
                            p.x = startX + dx.toInt()
                            p.y = startY + dy.toInt()
                            runCatching { windowManager.updateViewLayout(v, p) }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (ptt) onPtt(false) else if (!dragged) onTap()
                    }
                }
                return true
            }
        })

        // Only claim to be showing when the window manager really accepted the view;
        // a BadTokenException (permission revoked, odd window state) used to be swallowed.
        try {
            windowManager.addView(container, layout)
        } catch (e: Exception) {
            return
        }
        root = container
        params = layout
        circle = mic
        dots = row
        paint()
    }

    fun hide() {
        root?.let { runCatching { windowManager.removeView(it) } }
        root = null
        params = null
        circle = null
        dots = null
    }

    fun setPtt(enabled: Boolean) {
        ptt = enabled
        paint()
    }

    fun setMuted(value: Boolean) {
        muted = value
        paint()
    }

    fun setPeers(ids: List<String>) {
        peers = ids
        paint()
    }

    fun setSpeaking(ids: List<String>) {
        speaking = ids
        paint()
    }

    private fun paint() {
        val mic = circle ?: return
        val speakingColour = speaking.firstOrNull()?.let { colourFor(it) }
        val fill = when {
            muted -> Color.parseColor("#3A3F55")
            speakingColour != null -> speakingColour
            else -> Color.parseColor("#151B33")
        }
        val stroke = if (muted) Color.parseColor("#6B7390") else Color.parseColor("#7CFFC4")
        mic.text = when {
            muted -> "🔇"
            ptt -> "🎙"
            else -> "🎤"
        }
        mic.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            setStroke(dp(2), stroke)
        }

        val row = dots ?: return
        row.removeAllViews()
        peers.take(4).forEach { id ->
            val dot = View(context)
            val dotSize = dp(7)
            val isTalking = speaking.contains(id)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isTalking) colourFor(id) else Color.parseColor("#5A6280"))
            }
            val lp = LinearLayout.LayoutParams(dotSize, dotSize)
            lp.marginEnd = dp(3)
            row.addView(dot, lp)
        }
        row.visibility = if (peers.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Stable colour per player: same identity always gets the same colour. */
    fun colourFor(id: String): Int {
        val hue = (abs(id.hashCode()) % 360).toFloat()
        return Color.HSVToColor(floatArrayOf(hue, 0.62f, 1f))
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
