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
 *  - 알림한 카메라는 가까운 다른 카메라(60m 이내)까지 함께 "알림됨" 처리해 한 교차로에서 중복 안내를 막는다.
 *  - 알림 거리 + 80m 밖으로 벗어나면 다시 알림 가능 상태로 되돌린다(이탈 후 재알림).
 *  - 진행 방향(heading)이 있을 때는 뒤쪽 카메라를 건너뛴다. heading이 없으면 거리 기반으로만 판단한다.
 */
object AlertEngine {
    const val MIN_SPEED_MPS = 3.0          // ~10.8 km/h
    private const val COOLDOWN_MS = 15000L  // 같은 카메라 최소 재알림 간격
    private const val CLUSTER_M = 60.0      // 같은 교차로 묶음
    private const val AHEAD_LIMIT_DEG = 100.0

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
        val radius = threshold + 120.0
        val resetDist = threshold + 80.0
        val ids = CameraStore.query(lat, lon, radius)

        // 거리 계산 + 이탈한 카메라 상태 초기화
        val dists = DoubleArray(ids.size)
        var bestIdx = -1
        var bestDist = Double.MAX_VALUE
        val moving = speedMps >= MIN_SPEED_MPS

        for (k in ids.indices) {
            val i = ids[k]
            val cam = CameraStore.get(i)
            val d = Geo.distance(lat, lon, cam.lat, cam.lon)
            dists[k] = d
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
        // 같은 교차로 군집(60m 이내)은 함께 알림됨 처리
        alertLoop@ for (k in ids.indices) {
            val i = ids[k]
            if (i == bestIdx) continue
            val c = CameraStore.get(i)
            if (Geo.distance(bestCam.lat, bestCam.lon, c.lat, c.lon) <= CLUSTER_M) {
                alerted.add(i)
            }
        }
        alerted.add(bestIdx)
        lastAlertMs[bestIdx] = nowMs

        val distM = bestDist.toInt().coerceAtLeast(1)
        return AlertResult(bestIdx, distM, bestCam.rear, messageFor(bestCam, distM))
    }

    fun messageFor(cam: Camera, distMeters: Int): String {
        val d = (((distMeters + 5) / 10) * 10).coerceAtLeast(10)
        return if (cam.rear) {
            "전방 ${d}미터 후면 단속 카메라입니다."
        } else when (cam.type) {
            1 -> "전방 ${d}미터 과속 단속 카메라입니다." + speedTail(cam)
            2 -> "전방 ${d}미터 신호 단속 카메라입니다."
            3 -> "전방 ${d}미터 신호 과속 단속 카메라입니다." + speedTail(cam)
            4 -> "전방 ${d}미터 통행위반 단속 카메라입니다."
            5 -> "전방 ${d}미터 구간단속 카메라입니다." + speedTail(cam)
            else -> "전방 ${d}미터 단속 카메라입니다."
        }
    }

    private fun speedTail(cam: Camera): String =
        if (cam.speed > 0) " 제한속도 ${cam.speed}킬로미터입니다." else ""
}
