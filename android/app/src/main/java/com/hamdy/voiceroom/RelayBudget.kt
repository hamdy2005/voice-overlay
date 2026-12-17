package com.hamdy.voiceroom

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * How many minutes of relayed (LiveKit) calling this phone may use per day.
 * Direct P2P calls cost nothing, so the relay budget is only spent when the
 * direct connection fails. The counter is local and survives restarts.
 */
object RelayBudget {
    const val CAP_MINUTES = 90

    private const val PREFS = "relay_budget"
    private const val KEY_DAY = "day"
    private const val KEY_MINUTES = "minutes"

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun usedToday(context: Context): Int {
        val p = prefs(context)
        if (p.getString(KEY_DAY, "") != today()) return 0
        return p.getInt(KEY_MINUTES, 0)
    }

    fun remainingToday(context: Context): Int = (CAP_MINUTES - usedToday(context)).coerceAtLeast(0)

    /** Adds minutes spent relayed today. */
    fun add(context: Context, minutes: Int) {
        if (minutes <= 0) return
        val p = prefs(context)
        val used = usedToday(context) + minutes
        p.edit().putString(KEY_DAY, today()).putInt(KEY_MINUTES, used).apply()
    }
}
