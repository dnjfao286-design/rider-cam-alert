package com.teamattack.ridercam

/**
 * v0.3.5 — 라이더허브 "타임라인" 탭 지도·리스트 공용 타임라인 구간 계산 (순수 Kotlin, Android 의존 없음 → JVM 단위 테스트).
 *
 *  · 하루의 track_points(GpsJumpFilter 를 통과해 저장된 위치)와 stays(대기)를 시간순으로 엮어
 *    "이동 구간(move) / 대기(stay)" 아이템 목록을 만든다.
 *  · 대기 아이템의 red 여부는 "선택한 기준(dwellMin: 3/5/10분)" 하나로만 결정한다.
 *    → 요약 카드 "N분↑ 대기" 건수, 리스트 빨간 카드/배지, 지도 빨간점 마커가 모두 같은 규칙을 쓴다.
 *  · 이동 구간은 시작/끝 시각·좌표, 경로 거리(m), day.points 배열의 시작/끝 인덱스(p0/p1)를 함께 담는다.
 *    (타임라인 지도가 이 구간만 확대·강조할 때 쓴다)
 *
 * 날짜/시각 표기는 shell.html 과 같은 방식(로컬 시각의 epoch 밀리초)을 그대로 받는다.
 */
data class TlPoint(val lat: Double, val lng: Double, val ts: Long)
data class TlStay(val start: Long, val end: Long, val lat: Double, val lng: Double)

data class TlItem(
    val type: String,        // "stay" | "move"
    val start: Long,
    val end: Long,
    val mins: Int,           // stay: 1 이상 정수 분, move: 0
    val red: Boolean,        // stay: mins >= dwellMin
    val lat: Double,         // stay: 대기 위치, move: 중간점 대신 from 과 동일
    val lng: Double,
    val distM: Double,       // move: 구간 안 이동 거리 합(m)
    val fromLat: Double,     // move: 시작 좌표 (없으면 0.0)
    val fromLng: Double,
    val toLat: Double,       // move: 끝 좌표 (없으면 0.0)
    val toLng: Double,
    val p0: Int,             // move: day.points 에서 [start,end] 안 첫 인덱스 (-1 없음)
    val p1: Int              // move: day.points 에서 [start,end] 안 마지막 인덱스 (-1 없음)
)

object TimelineMap {
    /** 기록이 없을 때 지도 기본 중심 — 라이더허브 날씨 탭 기본 위치(송파 삼전동)와 같은 곳. */
    const val DEFAULT_LAT = 37.493231
    const val DEFAULT_LNG = 127.090016

    /** 리스트 카드의 "대기 · N분" 과 같은 반올림(최소 1분). shell.html 의 mins 계산과 동일. */
    fun stayMinutes(start: Long, end: Long): Int {
        val m = Math.round((end - start) / 60000.0)
        return Math.max(1, m.toInt())
    }

    fun isRed(start: Long, end: Long, dwellMin: Int): Boolean = stayMinutes(start, end) >= dwellMin

    /** 선택 기준 이상인 대기(빨간점) 개수. 요약 카드의 "N분↑ 대기" 값. */
    fun redCount(stays: List<TlStay>, dwellMin: Int): Int {
        var n = 0
        for (s in stays) if (isRed(s.start, s.end, dwellMin)) n++
        return n
    }

    /**
     * 하루의 points·stays → 시간순 타임라인 아이템.
     *  cursor 는 첫 위치 시각(또는 첫 대기 시작)에서 시작해, 대기 앞에 이동 구간을 끼워 넣고 대기 뒤로 넘어간다.
     *  마지막에는 마지막 대기 이후 ~ 마지막 위치 시각까지를 이동 구간으로 붙인다.
     */
    fun buildItems(points: List<TlPoint>, staysIn: List<TlStay>, dwellMin: Int): List<TlItem> {
        val pts = points.sortedBy { it.ts }
        val stays = staysIn.sortedBy { it.start }
        val out = ArrayList<TlItem>()
        if (pts.isEmpty() && stays.isEmpty()) return out

        var cursor = if (pts.isNotEmpty()) pts[0].ts else stays[0].start
        for (s in stays) {
            if (s.start > cursor) addMove(out, pts, cursor, s.start)
            val mins = stayMinutes(s.start, s.end)
            out.add(
                TlItem(
                    type = "stay", start = s.start, end = s.end,
                    mins = mins, red = mins >= dwellMin,
                    lat = s.lat, lng = s.lng,
                    distM = 0.0, fromLat = s.lat, fromLng = s.lng, toLat = s.lat, toLng = s.lng,
                    p0 = -1, p1 = -1
                )
            )
            if (s.end > cursor) cursor = s.end
        }
        val lastTs = if (pts.isNotEmpty()) pts[pts.size - 1].ts else 0L
        if (lastTs > cursor) addMove(out, pts, cursor, lastTs)
        return out
    }

    private fun addMove(out: ArrayList<TlItem>, pts: List<TlPoint>, start: Long, end: Long) {
        var dist = 0.0
        var p0 = -1
        var p1 = -1
        for (i in 1 until pts.size) {
            val t = pts[i].ts
            if (t >= start && t <= end) {
                dist += Geo.distance(pts[i - 1].lat, pts[i - 1].lng, pts[i].lat, pts[i].lng)
            }
        }
        for (i in pts.indices) {
            val t = pts[i].ts
            if (t >= start && t <= end) {
                if (p0 < 0) p0 = i
                p1 = i
            }
        }
        val fromLat: Double
        val fromLng: Double
        val toLat: Double
        val toLng: Double
        if (p0 >= 0) {
            // 구간 안에 점이 있으면: 시작 좌표는 구간 직전 점(있으면)에서 출발해 첫 점으로, 끝은 마지막 점.
            val f = if (p0 > 0) pts[p0 - 1] else pts[p0]
            fromLat = f.lat
            fromLng = f.lng
            toLat = pts[p1].lat
            toLng = pts[p1].lng
        } else {
            // 구간 안에 점이 없으면: 시작 이전 마지막 점과 종료 이후 첫 점을 잇는다(있으면).
            val before = pts.lastOrNull { it.ts < start }
            val after = pts.firstOrNull { it.ts > end }
            fromLat = before?.lat ?: 0.0
            fromLng = before?.lng ?: 0.0
            toLat = after?.lat ?: fromLat
            toLng = after?.lng ?: fromLng
        }
        out.add(
            TlItem(
                type = "move", start = start, end = end,
                mins = 0, red = false,
                lat = fromLat, lng = fromLng,
                distM = dist, fromLat = fromLat, fromLng = fromLng, toLat = toLat, toLng = toLng,
                p0 = p0, p1 = p1
            )
        )
    }
}
