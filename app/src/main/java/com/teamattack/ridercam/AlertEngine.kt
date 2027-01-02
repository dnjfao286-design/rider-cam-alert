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

/**
 * v0.2.2 — 방향별 단속 판정 (순수 로직, 단위 테스트 대상).
 *  - 카메라 heading_deg(단속 방향: 그 방향으로 달릴 때 단속되는 방향)와 라이더 진행 방향(bearing)의 각도차가 55° 이내일 때만 알림.
 *  - 반대 방향(180° 차)이나 교차 방향(90° 차)에서는 울리지 않는다.
 *  - heading_deg == null 이면 양방향 카메라 → 방향 조건 없음(모든 방향 허용).
 *  - 방향 카메라는 이동 중(bearing 유효 + speed >= 1.5m/s)일 때만 판정한다.
 */
object DirectionRule {
    const val MAX_ANGLE_DIFF_DEG = 55.0
    const val DIRECTIONAL_MIN_SPEED_MPS = 1.5f

    /** 두 방위각의 최소 각도차 (0..180). 음수·360 초과도 정규화. */
    fun circularAngleDiff(a: Double, b: Double): Double {
        var d = ((a - b) % 360.0 + 360.0) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d
    }

    /** 이번 fix에서 이 카메라의 방향 조건이 맞는지. */
    fun headingAllows(camHeadingDeg: Int?, riderBearingDeg: Double?, speedMps: Float): Boolean {
        if (camHeadingDeg == null) return true
        if (riderBearingDeg == null || riderBearingDeg.isNaN()) return false
        if (speedMps < DIRECTIONAL_MIN_SPEED_MPS) return false
        return circularAngleDiff(riderBearingDeg, camHeadingDeg.toDouble()) <= MAX_ANGLE_DIFF_DEG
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
 *  - v0.2: 오토바이용 짧은 거리(옵션 20/30/50/100/150/200m — v0.3.6 기본 50m).
 *  - v0.3.6: effectiveThresholdM = 설정거리 + min(speedMps × 1.3초, 60m) 선행 보정, 멘트는 설정 거리 숫자 유지.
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

    /** v0.3.6 — 속도·지연 선행 보정: GPS(1초)·TTS/블루투스(0.5~1.2초) 지연을 미리 당겨 울린다. */
    const val LEAD_SECONDS = 1.3
    const val MAX_LEAD_M = 60.0

    /**
     * v0.3.6 — 설정한 알림 거리를 실제로 "울리기 시작할" 거리로 보정한다.
     *  effectiveThreshold = base + min(speedMps * 1.3, 60)
     *  예: 설정 30m · 시속 40km(11.1m/s) → 30 + 14.4 = 44.4m 에서 미리 발화
     *      → GPS(1초)·TTS/블루투스(0.5~1.2초) 지연 뒤 실제 음성이 들릴 때 거의 정확히 30m 전.
     *  정지·초저속(speedMps < MIN_SPEED_MPS) 판정은 기존 그대로 유지된다.
     */
    fun effectiveThresholdM(baseThresholdM: Int, speedMps: Float): Double {
        val v = if (speedMps.isNaN() || speedMps < 0f) 0.0 else speedMps.toDouble()
        val lead = min(v * LEAD_SECONDS, MAX_LEAD_M)
        return baseThresholdM + lead
    }

    /** 멘트용 거리 반올림(10m 단위, 최소 10m). 설정 거리 숫자(20/30/50/100/150/200)는 그대로 "전방 N미터"로 유지된다. */
    private fun announceMeters(meters: Int): Int = (((meters + 5) / 10) * 10).coerceAtLeast(10)

    /** v0.2.3 — 이 거리(45m) 안에 활성 공유 카메라가 있으면 같은 지점의 내장 카메라보다 공유 카메라가 우선한다. */
    const val SHARED_SUPPRESS_RADIUS_M = 45.0

    private val alerted = HashSet<Int>()
    private val lastAlertMs = HashMap<Int, Long>()

    // v0.2.2 공유 카메라 상태 (id 기준 — 목록이 새로고침돼도 유지)
    private val alertedShared = HashSet<String>()
    private val lastSharedMs = HashMap<String, Long>()

    fun reset() {
        alerted.clear()
        lastAlertMs.clear()
        alertedShared.clear()
        lastSharedMs.clear()
    }

    fun resetShared() {
        alertedShared.clear()
        lastSharedMs.clear()
    }

    /**
     * v0.2.3 — 공유 카메라 우선(내장 카메라 중복 알림 억제).
     * (lat, lon) 반경 SHARED_SUPPRESS_RADIUS_M(45m) 안에 활성 공유 카메라가 있고,
     * 지금 알림 스위치로 그 공유 카메라가 대상이면 true.
     * riderLat/riderLon/maxRiderDistM 을 주면 공유 카메라가 라이더 알림 반경(maxRiderDistM) 안에 있을 때만 억제한다
     * (공유 카메라가 내장 카메라 근처에 있지만 라이더 반경 밖이면 내장 알림을 그대로 살린다).
     * 예: 배명사거리 내장 양방향 후면 카메라 위에 "잠실 방향 287°" 공유 후면 카메라가 있으면
     *     내장 카메라는 울리지 않고 공유 카메라의 방향 규칙(±55°)·멘트만 적용된다.
     *
     * v0.3.3 — 명시적 대체(replaces_builtin_key): 활성 공유 카메라 중 하나의 replacesBuiltinKey 가
     *   이 내장 카메라의 BuiltinKey 와 같으면 거리와 상관없이 억제한다(예: 배명사거리 내장을 63.4m 옮겨
     *   저장해도 옛 빨간 점은 안 울린다). 그 공유 카메라를 삭제·비활성하면 키가 사라져 내장이 자동 복귀한다.
     *   replacesBuiltinKey 가 없는 기존 공유 카메라는 예전처럼 45m 근접 억제만 한다.
     */
    fun isSuppressedByShared(
        lat: Double,
        lon: Double,
        shared: List<SharedCam>,
        rearOn: Boolean,
        generalOn: Boolean,
        riderLat: Double = lat,
        riderLon: Double = lon,
        maxRiderDistM: Double = Double.MAX_VALUE,
        builtinKey: String? = null
    ): Boolean {
        if (shared.isEmpty()) return false
        for (c in shared) {
            if (!c.isActive) continue
            if (c.isRear) {
                if (!rearOn) continue
            } else {
                if (!generalOn) continue
            }
            // v0.3.3 — 이 공유 카메라가 "이 내장 카메라를 대신한다"고 지정되어 있으면 거리 무관하게 억제
            if (builtinKey != null && c.replacesBuiltinKey != null && c.replacesBuiltinKey == builtinKey) return true
            if (Geo.distance(lat, lon, c.lat, c.lng) > SHARED_SUPPRESS_RADIUS_M) continue
            if (Geo.distance(riderLat, riderLon, c.lat, c.lng) > maxRiderDistM) continue
            return true
        }
        return false
    }

    fun evaluate(
        nowMs: Long,
        lat: Double,
        lon: Double,
        heading: Double?,
        speedMps: Float,
        threshold: Int,
        rearOn: Boolean,
        generalOn: Boolean,
        shared: List<SharedCam> = emptyList()
    ): AlertResult? {
        if (!rearOn && !generalOn) return null
        // v0.3.6 — 속도·지연 선행 보정: 이번 fix 의 속도만큼 미리 넓은 반경에서 발화한다.
        val effThreshold = effectiveThresholdM(threshold, speedMps)
        val radius = effThreshold + 80.0
        val resetDist = effThreshold + REARM_MARGIN_M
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
            // v0.2.3 — 같은 지점(45m 내)에 활성 공유 카메라가 있고 라이더 알림 반경 안이면 내장 카메라는 건너뛴다(공유 카메라 우선).
            // v0.3.3 — 공유 카메라의 replaces_builtin_key 가 이 내장 카메라 키와 같으면 거리 무관하게 건너뛴다.
            if (shared.isNotEmpty() &&
                isSuppressedByShared(cam.lat, cam.lon, shared, rearOn, generalOn, lat, lon, effThreshold, BuiltinKey.of(cam))
            ) continue
            if (!moving) continue
            if (cam.rear) {
                if (!rearOn) continue
            } else {
                if (!generalOn) continue
            }
            if (d > effThreshold) continue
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
        // v0.3.6 — 선행 보정으로 더 일찍 울리므로 멘트는 사용자가 설정한 거리 숫자로 일관되게 안내한다.
        return AlertResult(bestIdx, distM, bestCam.rear, messageFor(bestCam, threshold))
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
        val effThreshold = effectiveThresholdM(threshold, speedMps)
        val resetDist = effThreshold + REARM_MARGIN_M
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
            if (d > effThreshold) continue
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
        val dd = announceMeters(threshold)
        return AlertResult(best, distM, true, "전방 ${dd}미터 후면 단속")
    }

    /**
     * v0.2.2 — 실시간 공유 카메라(방향별) 판정.
     *  - headingDeg != null: DirectionRule(각도차 <= 55°, speed >= 1.5m/s, bearing 필요) + 앞쪽 100° 이내일 때만.
     *  - headingDeg == null(양방향): 기존 내장 카메라와 같은 규칙(이동 중 speed >= 3m/s, 앞쪽 100° 이내).
     *  - 거리 이탈 시 재무장, 같은 카메라 15초 쿨다운, 20m 안 같은 방향 카메라 군집 처리.
     */
    fun evaluateShared(
        nowMs: Long,
        lat: Double,
        lon: Double,
        riderBearing: Double?,
        speedMps: Float,
        threshold: Int,
        cams: List<SharedCam>,
        rearOn: Boolean,
        generalOn: Boolean
    ): AlertResult? {
        if (cams.isEmpty()) return null
        if (!rearOn && !generalOn) return null
        val effThreshold = effectiveThresholdM(threshold, speedMps)
        val resetDist = effThreshold + REARM_MARGIN_M
        val moving = speedMps >= MIN_SPEED_MPS

        var best: SharedCam? = null
        var bestIdx = -1
        var bestDist = Double.MAX_VALUE

        for (k in cams.indices) {
            val cam = cams[k]
            if (!cam.isActive) continue
            val key = cam.id
            val d = Geo.distance(lat, lon, cam.lat, cam.lng)
            if (d > resetDist) {
                alertedShared.remove(key)
                lastSharedMs.remove(key)
                continue
            }
            if (cam.isRear) {
                if (!rearOn) continue
            } else {
                if (!generalOn) continue
            }
            if (d > effThreshold) continue
            if (alertedShared.contains(key)) continue

            if (cam.headingDeg != null) {
                // 방향 카메라: 단속 방향과 내 진행 방향이 55° 이내일 때만
                if (!DirectionRule.headingAllows(cam.headingDeg, riderBearing, speedMps)) continue
                if (riderBearing != null) {
                    val brg = Geo.bearing(lat, lon, cam.lat, cam.lng)
                    if (Geo.angleDiff(brg, riderBearing) > AHEAD_LIMIT_DEG) continue
                }
            } else {
                // 양방향: 기존과 같은 속도·앞쪽 규칙만 적용, 방향 조건 없음
                if (!moving) continue
                if (riderBearing != null) {
                    val brg = Geo.bearing(lat, lon, cam.lat, cam.lng)
                    if (Geo.angleDiff(brg, riderBearing) > AHEAD_LIMIT_DEG) continue
                }
            }
            if (d < bestDist) {
                bestDist = d
                bestIdx = k
                best = cam
            }
        }
        val cam = best ?: return null

        val last = lastSharedMs[cam.id]
        if (last != null && nowMs - last < COOLDOWN_MS) return null

        // 같은 지점(20m) · 같은 방향 카메라 군집은 함께 알림됨 처리
        for (i in cams.indices) {
            val c = cams[i]
            if (c.id == cam.id) continue
            if (c.headingDeg != cam.headingDeg) continue
            if (Geo.distance(cam.lat, cam.lng, c.lat, c.lng) <= CLUSTER_SHORT_M) {
                alertedShared.add(c.id)
            }
        }
        alertedShared.add(cam.id)
        lastSharedMs[cam.id] = nowMs

        val distM = bestDist.toInt().coerceAtLeast(1)
        return AlertResult(bestIdx, distM, cam.isRear, sharedMessageFor(cam, threshold))
    }

    /** 공유 카메라 멘트 — 방향 메모가 있으면 자연스럽게 넣는다. 예: "전방 30미터 천호 방향 후면 단속" */
    fun sharedMessageFor(cam: SharedCam, distMeters: Int): String {
        val d = announceMeters(distMeters)
        val label = cam.directionLabel.trim()
        val dirPart = if (label.isEmpty()) "" else "$label "
        return if (cam.isRear) {
            "전방 ${d}미터 ${dirPart}후면 단속"
        } else {
            "전방 ${d}미터 ${dirPart}단속 카메라"
        }
    }

    /** 짧고 빠른 라이더용 멘트 (예: "전방 30미터 후면 단속"). */
    fun messageFor(cam: Camera, distMeters: Int): String {
        val d = announceMeters(distMeters)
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
