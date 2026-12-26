package com.reeldial.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.util.Log

/** The on/off switch, shared state, and a short in-memory log for "Copy report". */
object App {
    private const val PREFS = "settings"
    private const val KEY_ON = "on"
    private const val KEY_TURN = "turn"
    const val INSTAGRAM = "com.instagram.android"

    /** Set while the accessibility service is running. */
    @Volatile var service: ReelService? = null

    fun isOn(c: Context) = prefs(c).getBoolean(KEY_ON, false)

    fun setOn(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(KEY_ON, on).apply()
        log(if (on) "switched on" else "switched off")
        service?.refresh()
        TileService.requestListeningState(c, ComponentName(c, ToggleTile::class.java))
    }

    /** Whether turning controls Reels. If not, it changes the volume as normal. */
    fun usesTurn(c: Context) = prefs(c).getBoolean(KEY_TURN, true)

    fun setUsesTurn(c: Context, use: Boolean) = prefs(c).edit().putBoolean(KEY_TURN, use).apply()

    private fun holdActivity(c: Context) = ComponentName(c, HoldActivity::class.java)

    fun usesHold(c: Context) = c.packageManager.getComponentEnabledSetting(holdActivity(c)) ==
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun setUsesHold(c: Context, use: Boolean) = c.packageManager.setComponentEnabledSetting(
        holdActivity(c),
        if (use) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
        PackageManager.DONT_KILL_APP,
    )

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val lines = ArrayDeque<String>()

    @Synchronized fun log(message: String) {
        if (BuildConfig.DEBUG) Log.d("ReelDial", message)
        if (lines.size >= 250) lines.removeFirst()
        lines.addLast("${SystemClock.elapsedRealtime()} $message")
    }

    @Synchronized fun logText() = lines.joinToString("\n")
}
