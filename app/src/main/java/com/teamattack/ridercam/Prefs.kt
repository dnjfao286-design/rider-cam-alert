package com.teamattack.ridercam

import android.content.Context

/** SharedPreferences wrapper for user settings. */
object Prefs {
    private const val NAME = "rider_cam_prefs"

    // v0.2.5 — 후면 전용: 후면 알림은 항상 켜짐, 일반(신호·과속) 카메라 알림은 항상 꺼짐.
    // 홈·설정 화면에서 후면/일반 ON·OFF 스위치를 없앴고, 예전에 저장된 값과 상관없이 항상 이 값을 쓴다.
    fun rearOn(c: Context): Boolean = true
    fun generalOn(c: Context): Boolean = false
    // v0.3.6 — 기본 알림 거리 30m → 50m (이미 사용자가 직접 바꿔 저장한 값은 그대로 유지)
    fun distance(c: Context): Int = sp(c).getInt("distance_m", 50)
    fun volume(c: Context): Int = sp(c).getInt("volume", 100)
    fun running(c: Context): Boolean = sp(c).getBoolean("running", false)
    fun paused(c: Context): Boolean = sp(c).getBoolean("paused", false)

    // v0.2 — 날씨·통제 알림 / 타임라인 / 제보
    fun weatherAlertOn(c: Context): Boolean = sp(c).getBoolean("weather_alert_on", true)
    fun timelineOn(c: Context): Boolean = sp(c).getBoolean("timeline_on", true)
    fun dwellMin(c: Context): Int = sp(c).getInt("dwell_min", 5)
    fun reportsRearOn(c: Context): Boolean = sp(c).getBoolean("reports_rear_on", true)

    // v0.2.1 — 지도 오토바이 수리점 레이어 (기본 OFF)
    fun repairOn(c: Context): Boolean = sp(c).getBoolean("repair_on", false)

    // v0.2.2 — 공유 카메라 작성자(앱에 기억) · 오프라인 로컬 캐시
    fun sharedReporter(c: Context): String = sp(c).getString("shared_reporter", "") ?: ""
    fun sharedCamsCache(c: Context): String = sp(c).getString("shared_cams_cache", "") ?: ""
    // v0.3.7 — 다른 사람이 올린 공유 카메라를 내 기기 지도·알림에서만 숨긴 id 목록(서버는 그대로)
    fun hiddenSharedIds(c: Context): Set<String> = sp(c).getStringSet("hidden_shared_ids", emptySet())?.toSet() ?: emptySet()

    fun lastWeatherCheck(c: Context): Long = sp(c).getLong("last_weather_check", 0L)
    fun weatherSnapshot(c: Context): String = sp(c).getString("weather_snapshot", "") ?: ""
    fun seenChangeIds(c: Context): String = sp(c).getString("seen_change_ids", "") ?: ""
    fun seenTrafficIds(c: Context): String = sp(c).getString("seen_traffic_ids", "") ?: ""

    fun setRearOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("rear_on", v).apply() }
    fun setGeneralOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("general_on", v).apply() }
    fun setDistance(c: Context, v: Int) { sp(c).edit().putInt("distance_m", v).apply() }
    fun setVolume(c: Context, v: Int) { sp(c).edit().putInt("volume", v.coerceIn(0, 100)).apply() }
    fun setRunning(c: Context, v: Boolean) { sp(c).edit().putBoolean("running", v).apply() }
    fun setPaused(c: Context, v: Boolean) { sp(c).edit().putBoolean("paused", v).apply() }
    fun setWeatherAlertOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("weather_alert_on", v).apply() }
    fun setTimelineOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("timeline_on", v).apply() }
    fun setDwellMin(c: Context, v: Int) { sp(c).edit().putInt("dwell_min", v).apply() }
    fun setReportsRearOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("reports_rear_on", v).apply() }
    fun setRepairOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("repair_on", v).apply() }
    fun setSharedReporter(c: Context, v: String) { sp(c).edit().putString("shared_reporter", v).apply() }
    fun setSharedCamsCache(c: Context, v: String) { sp(c).edit().putString("shared_cams_cache", v).apply() }
    fun setHiddenSharedIds(c: Context, ids: Set<String>) { sp(c).edit().putStringSet("hidden_shared_ids", ids.toSet()).apply() }
    fun setLastWeatherCheck(c: Context, v: Long) { sp(c).edit().putLong("last_weather_check", v).apply() }
    fun setWeatherSnapshot(c: Context, v: String) { sp(c).edit().putString("weather_snapshot", v).apply() }
    fun setSeenChangeIds(c: Context, v: String) { sp(c).edit().putString("seen_change_ids", v).apply() }
    fun setSeenTrafficIds(c: Context, v: String) { sp(c).edit().putString("seen_traffic_ids", v).apply() }

    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}
