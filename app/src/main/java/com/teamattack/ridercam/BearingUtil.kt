package com.teamattack.ridercam

/**
 * v0.2.4 — 지도 2단계 방향 선택기에서 "핀 → 탭한 지점" 방위각을 계산하는 순수 JVM 유틸.
 * 지도(map.html)의 bearingDeg()와 같은 구면 초기 방위각 공식을 쓰며,
 * 0=북, 90=동, 180=남, 270=서 (0..359 정수 도).
 */
object BearingUtil {
    /** 핀(lat1,lng1) → 탭한 지점(lat2,lng2) 초기 방위각을 0..359 정수 도(°)로 반올림. 359.6° → 0°(북). */
    fun headingDeg(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Int {
        val b = Geo.bearing(lat1, lng1, lat2, lng2)
        return ((Math.round(b).toInt() % 360) + 360) % 360
    }
}
