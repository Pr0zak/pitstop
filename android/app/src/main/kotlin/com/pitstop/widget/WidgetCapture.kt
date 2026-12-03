package com.pitstop.widget

import android.content.Context
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import com.pitstop.R

/**
 * Whether the bridge is capturing from the WiCAN right now, for the
 * home-screen widgets: while it is, each widget gets a green ring and a
 * "● Live" label.
 *
 * Widgets render in the launcher from a provider that may run in a fresh
 * process, so the state lives in SharedPreferences, not a StateFlow. The
 * bridge service writes it ([set]) and a heartbeat with it; a state whose
 * heartbeat is older than [STALE_MS] reads as off, so a killed process can't
 * leave the ring on until the next 30-minute widget tick.
 */
object WidgetCapture {
    private const val PREFS = "widget_capture"
    private const val KEY_ACTIVE = "active"
    private const val KEY_BEAT = "heartbeat_ms"

    /** A heartbeat older than this reads as "not capturing". */
    const val STALE_MS = 3 * 60_000L

    /** How often an unchanged "on" state rewrites its heartbeat. */
    private const val BEAT_EVERY_MS = 60_000L

    fun isOn(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return p.getBoolean(KEY_ACTIVE, false) && nowMs - p.getLong(KEY_BEAT, 0L) < STALE_MS
    }

    /**
     * Record the capture state. A change re-renders every widget at once
     * (outside WidgetRefresher's rate limit: turning the ring on or off is
     * the point); an unchanged "on" only refreshes its heartbeat.
     */
    fun set(context: Context, active: Boolean, nowMs: Long = System.currentTimeMillis()) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val was = p.getBoolean(KEY_ACTIVE, false)
        if (was == active) {
            if (active && nowMs - p.getLong(KEY_BEAT, 0L) >= BEAT_EVERY_MS) {
                p.edit().putLong(KEY_BEAT, nowMs).apply()
            }
            return
        }
        p.edit().putBoolean(KEY_ACTIVE, active).putLong(KEY_BEAT, nowMs).apply()
        FuelWidgetProvider.refreshWidgets(context) // also refreshes the combo widget
        TireWidgetProvider.refreshWidgets(context)
    }

    /** Apply the ring and the label to one widget's views. */
    fun decorate(
        views: RemoteViews,
        context: Context,
        @IdRes rootId: Int,
        @DrawableRes normalBg: Int,
        @DrawableRes liveBg: Int,
    ) {
        val on = isOn(context)
        views.setInt(rootId, "setBackgroundResource", if (on) liveBg else normalBg)
        views.setViewVisibility(R.id.widget_live, if (on) View.VISIBLE else View.GONE)
    }
}
