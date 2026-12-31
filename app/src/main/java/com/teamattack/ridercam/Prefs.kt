package com.teamattack.ridercam

import android.content.Context

/** SharedPreferences wrapper for user settings. */
object Prefs {
    private const val NAME = "rider_cam_prefs"

    fun rearOn(c: Context): Boolean = sp(c).getBoolean("rear_on", true)
    fun generalOn(c: Context): Boolean = sp(c).getBoolean("general_on", true)
    fun distance(c: Context): Int = sp(c).getInt("distance_m", 200)
    fun volume(c: Context): Int = sp(c).getInt("volume", 100)
    fun running(c: Context): Boolean = sp(c).getBoolean("running", false)
    fun paused(c: Context): Boolean = sp(c).getBoolean("paused", false)

    fun setRearOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("rear_on", v).apply() }
    fun setGeneralOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("general_on", v).apply() }
    fun setDistance(c: Context, v: Int) { sp(c).edit().putInt("distance_m", v).apply() }
    fun setVolume(c: Context, v: Int) { sp(c).edit().putInt("volume", v.coerceIn(0, 100)).apply() }
    fun setRunning(c: Context, v: Boolean) { sp(c).edit().putBoolean("running", v).apply() }
    fun setPaused(c: Context, v: Boolean) { sp(c).edit().putBoolean("paused", v).apply() }

    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}
