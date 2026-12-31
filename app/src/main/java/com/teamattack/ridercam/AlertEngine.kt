package com.teamattack.ridercam

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    private const val EARTH_R = 6371000.0

    /** Great-circle distance in metres. */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1)
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_R * asin(min(1.0, sqrt(a)))
    }

    /** Initial bearing from point 1 to point 2 (degrees, 0..360). */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Smallest absolute difference between two bearings (0..180). */
    fun angleDiff(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }
}

data class AlertResult(
    val camIndex: Int,
    val distanceM: Int,
    val rear: Boolean,
    val message: String
)

/**
 * Decides when to announce a camera.
 *  - 저속/정차(10.8km/h 미만)에는 알림하지 않는다.
 *  - v0.2: 오토바이용 짧은 거리(기본 30m, 옵션 20/30/50/100/150/200m).
 *    가까운 카메라는 같은 교차로 군집(짧은 거리에서는 20m, 그 외 60m)으로 함께 "알림됨" 처리.
 *  - 알림 거리 + 40m 밖으로 벗어나면 다시 알림 가능 상태로 되돌린다(짧은 거리에 비례한 재무장).
 *  - 진행 방향(heading)이 있을 때는 뒤쪽 카메라를 건너뛴다. heading이 없으면 거리 기반으로만 판단한다.
 *  - 내가 제보한 후면카메라(로컬 SQLite)도 같은 규칙으로 안내한다.
 */
object AlertEngine {
    const val MIN_SPEED_MPS = 3.0          // ~10.8 km/h
    private const val COOLDOWN_MS = 15000L  // 같은 카메라 최소 재알림 간격
    private const val CLUSTER_M = 60.0      // 같은 교차로 묶음
    private const val CLUSTER_SHORT_M = 20.0
    private const val REARM_MARGIN_M = 40.0
    private const val AHEAD_LIMIT_DEG = 100.0
    private const val REPORT_BASE_ID = 1_000_000

    private val alerted = HashSet<Int>()
    private val lastAlertMs = HashMap<Int, Long>()

    fun reset() {
        alerted.clear()
        lastAlertMs.clear()
    }

    fun evaluate(
        nowMs: Long,
        lat: Double,
        lon: Double,
        heading: Double?,
        speedMps: Float,
        threshold: Int,
        rearOn: Boolean,
        generalOn: Boolean
    ): AlertResult? {
        if (!rearOn && !generalOn) return null
        val radius = threshold + 80.0
        val resetDist = threshold + REARM_MARGIN_M
        val clusterM = if (threshold <= 50) CLUSTER_SHORT_M else CLUSTER_M
        val ids = CameraStore.query(lat, lon, radius)
        val moving = speedMps >= MIN_SPEED_MPS

        var bestIdx = -1
        var bestDist = Double.MAX_VALUE

        for (k in ids.indices) {
            val i = ids[k]
            val cam = CameraStore.get(i)
            val d = Geo.distance(lat, lon, cam.lat, cam.lon)
            if (d > resetDist) {
                alerted.remove(i)
                lastAlertMs.remove(i)
                continue
            }
            if (!moving) continue
            if (cam.rear) {
                if (!rearOn) continue
            } else {
                if (!generalOn) continue
            }
            if (d > threshold) continue
            if (alerted.contains(i)) continue
            if (heading != null) {
                val brg = Geo.bearing(lat, lon, cam.lat, cam.lon)
                if (Geo.angleDiff(brg, heading) > AHEAD_LIMIT_DEG) continue
            }
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        if (bestIdx < 0) return null

        val last = lastAlertMs[bestIdx]
        if (last != null && nowMs - last < COOLDOWN_MS) return null

        val bestCam = CameraStore.get(bestIdx)
        // 같은 교차로 군집은 함께 알림됨 처리
        for (k in ids.indices) {
            val i = ids[k]
            if (i == bestIdx) continue
            val c = CameraStore.get(i)
            if (Geo.distance(bestCam.lat, bestCam.lon, c.lat, c.lon) <= clusterM) {
                alerted.add(i)
            }
        }
        alerted.add(bestIdx)
        lastAlertMs[bestIdx] = nowMs

        val distM = bestDist.toInt().coerceAtLeast(1)
        return AlertResult(bestIdx, distM, bestCam.rear, messageFor(bestCam, distM))
    }

    /** 라이더가 직접 제보한 후면카메라(로컬 SQLite) — 실제 후면 단속이므로 후면으로 안내. */
    fun evaluateReported(
        nowMs: Long,
        lat: Double,
        lon: Double,
        heading: Double?,
        speedMps: Float,
        threshold: Int,
        pts: List<ExtraPoint>
    ): AlertResult? {
        if (pts.isEmpty() || speedMps < MIN_SPEED_MPS) return null
        val resetDist = threshold + REARM_MARGIN_M
        var best = -1
        var bestDist = Double.MAX_VALUE
        for (k in pts.indices) {
            val id = REPORT_BASE_ID + k
            val d = Geo.distance(lat, lon, pts[k].lat, pts[k].lon)
            if (d > resetDist) {
                alerted.remove(id)
                lastAlertMs.remove(id)
                continue
            }
            if (d > threshold) continue
            if (alerted.contains(id)) continue
            if (heading != null) {
                val brg = Geo.bearing(lat, lon, pts[k].lat, pts[k].lon)
                if (Geo.angleDiff(brg, heading) > AHEAD_LIMIT_DEG) continue
            }
            if (d < bestDist) {
                bestDist = d
                best = id
            }
        }
        if (best < 0) return null
        val last = lastAlertMs[best]
        if (last != null && nowMs - last < COOLDOWN_MS) return null
        alerted.add(best)
        lastAlertMs[best] = nowMs
        val distM = bestDist.toInt().coerceAtLeast(1)
        val dd = (((distM + 5) / 10) * 10).coerceAtLeast(10)
        return AlertResult(best, distM, true, "전방 ${dd}미터 후면 단속")
    }

    /** 짧고 빠른 라이더용 멘트 (예: "전방 30미터 후면 단속"). */
    fun messageFor(cam: Camera, distMeters: Int): String {
        val d = (((distMeters + 5) / 10) * 10).coerceAtLeast(10)
        return if (cam.rear) {
            "전방 ${d}미터 후면 단속"
        } else when (cam.type) {
            1 -> "전방 ${d}미터 과속 단속" + speedTail(cam)
            2 -> "전방 ${d}미터 신호 단속"
            3 -> "전방 ${d}미터 신호 과속 단속" + speedTail(cam)
            4 -> "전방 ${d}미터 통행위반 단속"
            5 -> "전방 ${d}미터 구간단속" + speedTail(cam)
            else -> "전방 ${d}미터 단속카메라"
        }
    }

    private fun speedTail(cam: Camera): String =
        if (cam.speed > 0) " 제한 ${cam.speed}킬로" else ""

    data class ExtraPoint(val lat: Double, val lon: Double)
}
