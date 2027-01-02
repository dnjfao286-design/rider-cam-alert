package com.teamattack.ridercam

/**
 * v0.3.4 — GPS 튐(엘리베이터·지하·터널) 방지 필터 + 체류(대기) 확인 로직 (순수 Kotlin, Android 의존 없음 → JVM 단위 테스트).
 *
 * 라이더허브 타임라인은 이 필터를 통과한 "연속으로 정상"인 위치만 기록한다.
 *  1) 정확도 필터: accuracy > maxAccuracyM(기본 50m) 인 위치는 버린다.
 *  2) 물리적 불가능 점프: 직전 정상 위치에서 dt(초) 동안의 이동이 함의 속도 maxSpeedKmh(기본 140km/h = 38.89m/s)를
 *     넘으면 버린다. 단, dt 가 reacquireGapMs(기본 60초) 이상이면 오래 끊긴 뒤의 정상 재획득으로 보고 받는다.
 *  3) 재동기화(resync): 불가능 점프가 연속 resyncAfterRejects(기본 3)번이고 그 점들이 서로
 *     resyncClusterRadiusM(기본 55m) 안에 뭉쳐 있으면 "진짜로 그쪽으로 옮겨간 것"으로 보고 앵커를 새 위치로 재설정한다
 *     (터널·지하주차장 출구처럼 한동안 GPS 가 다른 곳을 찍다가 돌아오는 경우에 영원히 막히지 않게).
 *  4) 대기 열기/닫기 확인: 반경 dwellRadiusM(기본 55m) 안에 confirmOpenCount(기본 2)개의 연속 정상 위치가 있어야
 *     체류를 연다. 체류 중에는 dwellExitRadiusM(기본 80m, 히스테리시스) 밖으로 confirmCloseCount(기본 2)개의
 *     연속 정상 위치가 나와야 닫는다. → 엘리베이터에서 한 번 튀는 점으로 가짜 대기가 생기거나 진짜 대기가 끊기지 않는다.
 *
 * (거리 계산은 AlertEngine.kt 의 Geo.distance 를 그대로 쓴다 — 앱 전체와 같은 하버사인 공식)
 */
data class GpsFix(
    val ts: Long,
    val lat: Double,
    val lng: Double,
    val accM: Float,
    val speedMps: Float = -1f
)

enum class DwellEvent { NONE, OPENED, CLOSED }

data class GpsDecision(
    val accepted: Boolean,
    val reason: String,
    val impliedSpeedMps: Double = 0.0,
    val dwellEvent: DwellEvent = DwellEvent.NONE
)

data class DwellSnapshot(
    val active: Boolean,
    val lat: Double,
    val lng: Double,
    val startTs: Long,
    val endTs: Long,
    val n: Int
)

class GpsJumpFilter(
    val maxAccuracyM: Float = 50f,
    val maxSpeedKmh: Double = 140.0,
    val dwellRadiusM: Double = 55.0,
    val dwellExitRadiusM: Double = 80.0,
    val confirmOpenCount: Int = 2,
    val confirmCloseCount: Int = 2,
    val resyncAfterRejects: Int = 3,
    val resyncClusterRadiusM: Double = 55.0,
    val reacquireGapMs: Long = 60_000L
) {
    companion object {
        const val REASON_OK = "ok"
        const val REASON_LOW_ACCURACY = "low_accuracy"
        const val REASON_STALE = "stale"
        const val REASON_IMPOSSIBLE_JUMP = "impossible_jump"
        const val REASON_RESYNC = "resync"
    }

    private var lastAccepted: GpsFix? = null

    // 불가능 점프 재동기화 후보
    private var resyncCandidate: GpsFix? = null
    private var resyncHits = 0

    // 체류 후보/열림 상태
    private var candidateCount = 0
    private var candidateLat = 0.0
    private var candidateLng = 0.0
    private var candidateStartTs = 0L
    private var candidateEndTs = 0L
    private var dwellOpen = false
    private var outsideStreak = 0

    /** 마지막으로 닫힌 체류(CLOSED 이벤트 직후에만 값이 있다). */
    var lastClosed: DwellSnapshot? = null
        private set

    val maxSpeedMps: Double get() = maxSpeedKmh / 3.6

    fun reset() {
        lastAccepted = null
        resyncCandidate = null
        resyncHits = 0
        resetCandidate()
        lastClosed = null
    }

    /** 체류 후보만 초기화(기록 초기화 버튼 등에서 사용). */
    fun resetCandidate() {
        candidateCount = 0
        candidateLat = 0.0
        candidateLng = 0.0
        candidateStartTs = 0L
        candidateEndTs = 0L
        dwellOpen = false
        outsideStreak = 0
    }

    /** 현재 체류 상태 스냅샷(후보 포함). 후보가 없으면 null. */
    fun snapshot(): DwellSnapshot? {
        if (candidateCount <= 0) return null
        return DwellSnapshot(dwellOpen, candidateLat, candidateLng, candidateStartTs, candidateEndTs, candidateCount)
    }

    fun accept(fix: GpsFix): GpsDecision {
        // 1) 정확도 필터
        if (!(fix.accM <= maxAccuracyM)) {
            return GpsDecision(false, REASON_LOW_ACCURACY)
        }
        val last = lastAccepted
        if (last != null) {
            if (fix.ts <= last.ts) return GpsDecision(false, REASON_STALE)
            val dtMs = fix.ts - last.ts
            val dtS = dtMs / 1000.0
            val dist = Geo.distance(last.lat, last.lng, fix.lat, fix.lng)
            val implied = if (dtS > 0.0) dist / dtS else Double.MAX_VALUE

            // 2) 물리적 불가능 점프 (짧은 간격에서 140km/h 초과)
            if (dtMs < reacquireGapMs && implied > maxSpeedMps) {
                val rc = resyncCandidate
                if (rc != null && Geo.distance(rc.lat, rc.lng, fix.lat, fix.lng) <= resyncClusterRadiusM) {
                    resyncHits += 1
                } else {
                    resyncCandidate = fix
                    resyncHits = 1
                }
                // 3) 새 위치가 연속으로 뭉쳐 있으면 재동기화(진짜 이동으로 인정)
                if (resyncHits >= resyncAfterRejects) {
                    resyncCandidate = null
                    resyncHits = 0
                    lastAccepted = fix
                    var ev = DwellEvent.NONE
                    if (dwellOpen) {
                        lastClosed = DwellSnapshot(true, candidateLat, candidateLng, candidateStartTs, candidateEndTs, candidateCount)
                        ev = DwellEvent.CLOSED
                    }
                    resetCandidate()
                    resetCandidateWith(fix)
                    return GpsDecision(true, REASON_RESYNC, implied, ev)
                }
                return GpsDecision(false, REASON_IMPOSSIBLE_JUMP, implied)
            }
        }

        // 정상 위치
        lastAccepted = fix
        resyncCandidate = null
        resyncHits = 0
        val ev = updateDwell(fix)
        return GpsDecision(true, REASON_OK, 0.0, ev)
    }

    private fun resetCandidateWith(fix: GpsFix) {
        candidateCount = 1
        candidateLat = fix.lat
        candidateLng = fix.lng
        candidateStartTs = fix.ts
        candidateEndTs = fix.ts
        dwellOpen = false
        outsideStreak = 0
    }

    private fun updateDwell(fix: GpsFix): DwellEvent {
        if (!dwellOpen) {
            if (candidateCount == 0) {
                resetCandidateWith(fix)
                return DwellEvent.NONE
            }
            val d = Geo.distance(candidateLat, candidateLng, fix.lat, fix.lng)
            if (d <= dwellRadiusM) {
                candidateCount += 1
                candidateLat += (fix.lat - candidateLat) / candidateCount
                candidateLng += (fix.lng - candidateLng) / candidateCount
                candidateEndTs = fix.ts
                if (candidateCount >= confirmOpenCount) {
                    dwellOpen = true
                    outsideStreak = 0
                    return DwellEvent.OPENED
                }
            } else {
                // 반경 밖 → 이동 중. 이 점부터 새 후보 시작
                resetCandidateWith(fix)
            }
            return DwellEvent.NONE
        }

        // 체류 중
        val d = Geo.distance(candidateLat, candidateLng, fix.lat, fix.lng)
        if (d <= dwellExitRadiusM) {
            outsideStreak = 0
            candidateCount += 1
            candidateLat += (fix.lat - candidateLat) / candidateCount
            candidateLng += (fix.lng - candidateLng) / candidateCount
            candidateEndTs = fix.ts
            return DwellEvent.NONE
        }
        outsideStreak += 1
        if (outsideStreak < confirmCloseCount) return DwellEvent.NONE

        // 연속으로 밖 확인 → 대기 종료 (endTs 는 마지막 안쪽 점 시각 유지)
        lastClosed = DwellSnapshot(true, candidateLat, candidateLng, candidateStartTs, candidateEndTs, candidateCount)
        dwellOpen = false
        resetCandidateWith(fix)
        return DwellEvent.CLOSED
    }
}
