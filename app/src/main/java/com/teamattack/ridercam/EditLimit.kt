package com.teamattack.ridercam

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * v0.3.3 — 카메라 위치 수정은 "원래(기준) 위치"에서 최대 100m까지만 이동할 수 있다.
 *  - 내장 카메라를 수정(공유 등록)할 때: 기준 = 그 내장 카메라의 원래 좌표.
 *  - replaces_builtin_key 가 있는 공유 카메라를 수정할 때: 기준 = 그 키의 내장 카메라 원래 좌표(내장 데이터에 없으면 그 공유 카메라의 현재 좌표).
 *  - 독립 공유 카메라를 수정할 때: 기준 = 수정 전 현재 좌표.
 *  - 새 카메라 추가(＋)에는 제한 없음(기준 없음).
 *
 * map.html 의 clampToAnchor 와 같은 공식(구면 대원거리 + 목적지 좌표)을 쓴다:
 *  100m를 넘으면 기준점에서 대상 방향으로 정확히 100m 지점으로 당긴다.
 */
object EditLimit {
    const val MAX_MOVE_M = 100.0

    /** 기준 위치에서 (lat, lng)까지 거리(미터). */
    fun distanceM(anchorLat: Double, anchorLng: Double, lat: Double, lng: Double): Double =
        Geo.distance(anchorLat, anchorLng, lat, lng)

    /** 기준에서 100m 안인지(계산 오차 0.01m 허용). */
    fun withinLimit(anchorLat: Double, anchorLng: Double, lat: Double, lng: Double): Boolean =
        distanceM(anchorLat, anchorLng, lat, lng) <= MAX_MOVE_M + 0.01

    /** 100m를 넘으면 기준점에서 대상을 향한 방위각 그대로 100m 지점으로 당긴다. 안이면 그대로. */
    fun clamp(anchorLat: Double, anchorLng: Double, lat: Double, lng: Double): Pair<Double, Double> {
        val d = distanceM(anchorLat, anchorLng, lat, lng)
        if (d <= MAX_MOVE_M || d <= 0.0) return lat to lng
        val brg = Geo.bearing(anchorLat, anchorLng, lat, lng)
        val r = 6371000.0
        val dr = MAX_MOVE_M / r
        val p1 = Math.toRadians(anchorLat)
        val l1 = Math.toRadians(anchorLng)
        val br = Math.toRadians(brg)
        val p2 = asin(sin(p1) * cos(dr) + cos(p1) * sin(dr) * cos(br))
        val l2 = l1 + atan2(sin(br) * sin(dr) * cos(p1), cos(dr) - sin(p1) * sin(p2))
        return Math.toDegrees(p2) to Math.toDegrees(l2)
    }
}
