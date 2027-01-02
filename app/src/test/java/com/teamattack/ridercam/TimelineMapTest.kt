package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.5 — 타임라인 지도/리스트 구간 계산(TimelineMap) 단위 테스트 (순수 JVM).
 *
 *  · 대기 기준 3/5/10분 선택이 "N분↑ 대기" 건수·빨간점·카드 배지에 같은 규칙으로 적용되는지
 *  · 이동 구간의 시작/끝·거리·points 인덱스(p0/p1)가 지도 강조에 쓸 수 있게 정확한지
 *  · 실사용 샘플(14:29~17:19 대기 37.49813,127.09825 + 17:19~17:35 4.7km 이동)이 그대로 재현되는지
 */
class TimelineMapTest {
    private val min = 60_000L

    @Test
    fun stayMinutes_roundsAndAtLeastOne() {
        assertEquals(1, TimelineMap.stayMinutes(0L, 0L))
        assertEquals(1, TimelineMap.stayMinutes(0L, 59_000L))
        assertEquals(1, TimelineMap.stayMinutes(0L, 89_000L))
        assertEquals(2, TimelineMap.stayMinutes(0L, 90_000L))
        assertEquals(3, TimelineMap.stayMinutes(0L, 2 * min + 30_000L))
        assertEquals(5, TimelineMap.stayMinutes(0L, 4 * min + 31_000L))
        assertEquals(170, TimelineMap.stayMinutes(0L, 170 * min))
    }

    @Test
    fun isRed_followsSelectedDwellMin() {
        val start = 1_000L
        val eightMin = start + 8 * min
        assertTrue(TimelineMap.isRed(start, eightMin, 3))
        assertTrue(TimelineMap.isRed(start, eightMin, 5))
        assertFalse(TimelineMap.isRed(start, eightMin, 10))

        val exactlyThree = start + 3 * min
        assertTrue(TimelineMap.isRed(start, exactlyThree, 3))
        assertFalse(TimelineMap.isRed(start, exactlyThree, 5))

        // 4분 31초 = 반올림 5분 → 5분 기준에서 빨간점
        val fourHalf = start + 4 * min + 31_000L
        assertTrue(TimelineMap.isRed(start, fourHalf, 5))
        assertFalse(TimelineMap.isRed(start, fourHalf, 10))
    }

    @Test
    fun redCount_changesWithThreshold() {
        val t = 1_000_000L
        // 2, 4, 7, 10, 15분 대기
        val stays = listOf(
            TlStay(t, t + 2 * min, 37.5, 127.0),
            TlStay(t + 10 * min, t + 14 * min, 37.5, 127.0),
            TlStay(t + 20 * min, t + 27 * min, 37.5, 127.0),
            TlStay(t + 30 * min, t + 40 * min, 37.5, 127.0),
            TlStay(t + 50 * min, t + 65 * min, 37.5, 127.0)
        )
        assertEquals(4, TimelineMap.redCount(stays, 3))
        assertEquals(3, TimelineMap.redCount(stays, 5))
        assertEquals(2, TimelineMap.redCount(stays, 10))
    }

    @Test
    fun buildItems_emptyDay() {
        assertTrue(TimelineMap.buildItems(emptyList(), emptyList(), 5).isEmpty())
        assertEquals(0, TimelineMap.redCount(emptyList(), 5))
    }

    @Test
    fun buildItems_onlyStay_noPoints() {
        val t = 5_000_000L
        val items = TimelineMap.buildItems(emptyList(), listOf(TlStay(t, t + 6 * min, 37.49813, 127.09825)), 5)
        assertEquals(1, items.size)
        assertEquals("stay", items[0].type)
        assertEquals(6, items[0].mins)
        assertTrue(items[0].red)
        assertEquals(37.49813, items[0].lat, 1e-9)
        assertEquals(127.09825, items[0].lng, 1e-9)
    }

    @Test
    fun buildItems_ordersMoveAndStay() {
        val t0 = 1_790_000_000_000L
        val pts = listOf(
            TlPoint(37.500, 127.000, t0),
            TlPoint(37.501, 127.000, t0 + 1 * min),
            TlPoint(37.502, 127.000, t0 + 3 * min),
            TlPoint(37.502, 127.000, t0 + 8 * min),
            TlPoint(37.503, 127.000, t0 + 14 * min),
            TlPoint(37.504, 127.000, t0 + 16 * min)
        )
        val stays = listOf(TlStay(t0 + 3 * min, t0 + 13 * min, 37.502, 127.000))
        val items = TimelineMap.buildItems(pts, stays, 5)
        assertEquals(listOf("move", "stay", "move"), items.map { it.type })
        assertEquals(t0, items[0].start)
        assertEquals(t0 + 3 * min, items[0].end)
        assertEquals(t0 + 3 * min, items[1].start)
        assertEquals(t0 + 13 * min, items[1].end)
        assertEquals(10, items[1].mins)
        assertTrue(items[1].red)
        assertEquals(t0 + 13 * min, items[2].start)
        assertEquals(t0 + 16 * min, items[2].end)
        // 마지막 이동 아이템은 마지막 대기 이후만 — 종료 시각 = 마지막 위치 시각
        assertEquals(t0 + 16 * min, items[2].end)
    }

    @Test
    fun buildItems_moveDistanceAndPointRange() {
        val t0 = 1_790_000_000_000L
        val pts = listOf(
            TlPoint(37.500, 127.000, t0),
            TlPoint(37.501, 127.000, t0 + 1 * min),
            TlPoint(37.502, 127.000, t0 + 2 * min),
            TlPoint(37.503, 127.000, t0 + 10 * min)
        )
        val stays = listOf(TlStay(t0 + 2 * min, t0 + 8 * min, 37.502, 127.000))
        val items = TimelineMap.buildItems(pts, stays, 5)
        assertEquals(3, items.size)

        val m1 = items[0]
        assertEquals("move", m1.type)
        assertEquals(0, m1.p0)
        assertEquals(2, m1.p1)
        assertEquals(0.0, m1.fromLat - 37.500, 1e-9)
        assertEquals(37.502, m1.toLat, 1e-9)
        // 37.500→37.501→37.502 = 약 222.4m
        assertEquals(222.4, m1.distM, 0.5)

        val m2 = items[2]
        assertEquals(3, m2.p0)
        assertEquals(3, m2.p1)
        // 구간 안 점은 마지막 점 하나뿐이지만 직전 점(37.502)에서 출발해 37.503 으로 온 것 → 약 111.2m
        assertEquals(37.502, m2.fromLat, 1e-9)
        assertEquals(37.503, m2.toLat, 1e-9)
        assertEquals(111.2, m2.distM, 0.5)
    }

    @Test
    fun buildItems_redFlagsFollowThresholdWithoutChangingStructure() {
        val t0 = 1_790_000_000_000L
        val pts = listOf(
            TlPoint(37.500, 127.000, t0),
            TlPoint(37.501, 127.000, t0 + 4 * min),
            TlPoint(37.501, 127.000, t0 + 14 * min),
            TlPoint(37.502, 127.000, t0 + 18 * min)
        )
        val stays = listOf(
            TlStay(t0 + 4 * min, t0 + 8 * min, 37.501, 127.000),    // 4분
            TlStay(t0 + 14 * min, t0 + 27 * min, 37.501, 127.000)   // 13분
        )
        val at3 = TimelineMap.buildItems(pts, stays, 3)
        val at5 = TimelineMap.buildItems(pts, stays, 5)
        val at10 = TimelineMap.buildItems(pts, stays, 10)
        assertEquals(at3.map { it.type }, at5.map { it.type })
        assertEquals(at5.map { it.type }, at10.map { it.type })
        assertEquals(listOf(true, true), at3.filter { it.type == "stay" }.map { it.red })
        assertEquals(listOf(false, true), at5.filter { it.type == "stay" }.map { it.red })
        assertEquals(listOf(false, true), at10.filter { it.type == "stay" }.map { it.red })
    }

    @Test
    fun buildItems_planSampleStay170MinPlusMove4_7km() {
        // 2027-01-02 실사용 샘플: 14:29~17:19 대기(37.49813, 127.09825) + 17:19~17:35 16분 이동(4.7km)
        val t1429 = 1_790_000_000_000L
        val stayStart = t1429
        val stayEnd = stayStart + 170 * min
        val moveEnd = stayEnd + 16 * min
        val route = listOf(
            doubleArrayOf(37.49813, 127.09825),
            doubleArrayOf(37.50063, 127.10411),
            doubleArrayOf(37.50313, 127.10997),
            doubleArrayOf(37.50563, 127.11583),
            doubleArrayOf(37.50813, 127.12169),
            doubleArrayOf(37.51063, 127.12755),
            doubleArrayOf(37.51313, 127.13341),
            doubleArrayOf(37.51563, 127.13927),
            doubleArrayOf(37.51813, 127.14513)
        )
        val pts = ArrayList<TlPoint>()
        // 대기 시작 직전 14:25 위치(같은 자리) → 14:29 대기 시작
        pts.add(TlPoint(37.49813, 127.09825, stayStart - 4 * min))
        pts.add(TlPoint(37.49813, 127.09825, stayStart))
        // 17:19 부터 2분 간격으로 8구간 이동 → 17:35 도착
        for (i in route.indices) {
            pts.add(TlPoint(route[i][0], route[i][1], stayEnd + (16.0 / 8.0 * i * min).toLong()))
        }
        val stays = listOf(TlStay(stayStart, stayEnd, 37.49813, 127.09825))

        val items = TimelineMap.buildItems(pts, stays, 5)
        assertEquals(listOf("move", "stay", "move"), items.map { it.type })

        val stay = items[1]
        assertEquals(170, stay.mins)
        assertTrue(stay.red)
        assertTrue(TimelineMap.isRed(stay.start, stay.end, 3))
        assertTrue(TimelineMap.isRed(stay.start, stay.end, 5))
        assertTrue(TimelineMap.isRed(stay.start, stay.end, 10))
        assertEquals(37.49813, stay.lat, 1e-9)
        assertEquals(127.09825, stay.lng, 1e-9)

        val move = items[2]
        assertEquals(16 * min, move.end - move.start)
        assertEquals(4.7, move.distM / 1000.0, 0.06)
        assertEquals(37.49813, move.fromLat, 1e-9)
        assertEquals(37.51813, move.toLat, 1e-9)
        assertTrue(move.p0 in 2..3)
        assertEquals(pts.size - 1, move.p1)
        assertEquals("move", items[0].type)
        assertEquals(4 * min, items[0].end - items[0].start)
    }
}
