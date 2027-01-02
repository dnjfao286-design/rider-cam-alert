package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.3 — 위치 수정 100m 제한 단위 테스트 (순수 JVM).
 * 기준점(anchor) = 내장 카메라 원래 좌표 / 대체 공유 카메라면 그 내장 좌표 / 독립 공유면 수정 전 좌표.
 *  - 100m 안이면 그대로, 밖이면 기준점에서 같은 방향으로 정확히 100m 지점으로 당긴다(JS clampToAnchor 와 같은 공식).
 */
class EditLimitTest {

    private val anchorLat = 37.502454
    private val anchorLng = 127.097061   // 배명사거리 내장 후면 카메라
    private val movedLat = 37.5026062018214
    private val movedLng = 127.097753989802  // v0.3.2 라이브 배명사거리 공유 핀 (약 63.4m)

    /** 위도·경도에서 방위각 brgDeg로 distM 미터 이동한 지점. */
    private fun dest(lat: Double, lng: Double, brgDeg: Double, distM: Double): Pair<Double, Double> {
        val r = 6371000.0
        val br = Math.toRadians(brgDeg)
        val p1 = Math.toRadians(lat)
        val l1 = Math.toRadians(lng)
        val dr = distM / r
        val p2 = Math.asin(Math.sin(p1) * Math.cos(dr) + Math.cos(p1) * Math.sin(dr) * Math.cos(br))
        val l2 = l1 + Math.atan2(Math.sin(br) * Math.sin(dr) * Math.cos(p1), Math.cos(dr) - Math.sin(p1) * Math.sin(p2))
        return Math.toDegrees(p2) to Math.toDegrees(l2)
    }

    @Test
    fun liveBaemyeongShift63m_isWithinLimit_andNotClamped() {
        // v0.3.2에서 옮긴 배명사거리(63.4m)는 새 규칙에서도 허용 범위 안
        val d = EditLimit.distanceM(anchorLat, anchorLng, movedLat, movedLng)
        assertTrue("63.4m 근처: $d", d in 60.0..67.0)
        assertTrue(EditLimit.withinLimit(anchorLat, anchorLng, movedLat, movedLng))
        val c = EditLimit.clamp(anchorLat, anchorLng, movedLat, movedLng)
        assertEquals(movedLat, c.first, 1e-12)
        assertEquals(movedLng, c.second, 1e-12)
    }

    @Test
    fun withinLimit_checks100mBoundary() {
        val inside = dest(anchorLat, anchorLng, 45.0, 99.9)
        assertTrue(EditLimit.withinLimit(anchorLat, anchorLng, inside.first, inside.second))
        val edge = dest(anchorLat, anchorLng, 45.0, 100.0)
        assertTrue("정확히 100m 경계는 허용", EditLimit.withinLimit(anchorLat, anchorLng, edge.first, edge.second))
        val outside = dest(anchorLat, anchorLng, 45.0, 100.5)
        assertFalse(EditLimit.withinLimit(anchorLat, anchorLng, outside.first, outside.second))
    }

    @Test
    fun clamp_pullsBackTo100mAlongSameBearing() {
        val far = dest(anchorLat, anchorLng, 30.0, 250.0)
        val c = EditLimit.clamp(anchorLat, anchorLng, far.first, far.second)
        val dc = EditLimit.distanceM(anchorLat, anchorLng, c.first, c.second)
        assertTrue("클램프 결과는 100m: $dc", dc in 99.9..100.05)
        assertTrue("100m 안으로 판정", EditLimit.withinLimit(anchorLat, anchorLng, c.first, c.second))
        // 방향은 그대로(북동 30°)
        val b = Geo.bearing(anchorLat, anchorLng, c.first, c.second)
        assertEquals(30.0, b, 0.5)
        // 원래 대상보다 기준점에 가깝다
        val dFar = EditLimit.distanceM(anchorLat, anchorLng, far.first, far.second)
        assertTrue(dFar in 249.0..251.0)
    }

    @Test
    fun clamp_insideOrOnBoundary_leavesPositionUnchanged() {
        val inside = dest(anchorLat, anchorLng, 200.0, 80.0)
        val c1 = EditLimit.clamp(anchorLat, anchorLng, inside.first, inside.second)
        assertEquals(inside.first, c1.first, 1e-12)
        assertEquals(inside.second, c1.second, 1e-12)
        // 기준점과 같은 좌표(0m)도 그대로
        val c0 = EditLimit.clamp(anchorLat, anchorLng, anchorLat, anchorLng)
        assertEquals(anchorLat, c0.first, 1e-12)
        assertEquals(anchorLng, c0.second, 1e-12)
    }

    @Test
    fun clamp_allBearingsStayWithin100m() {
        var deg = 0.0
        while (deg < 360.0) {
            val far = dest(anchorLat, anchorLng, deg, 400.0)
            val c = EditLimit.clamp(anchorLat, anchorLng, far.first, far.second)
            val d = EditLimit.distanceM(anchorLat, anchorLng, c.first, c.second)
            assertTrue("방위 $deg → 클램프 거리 $d", d in 99.5..100.05)
            val b = Geo.bearing(anchorLat, anchorLng, c.first, c.second)
            // 0°/360° 경계(정북=0°가 359.999…°로 계산됨)를 감안해 각도 차이(0~180)로 비교한다
            val diff = Geo.angleDiff(deg, b)
            assertTrue("방위 $deg 유지 (실제 $b°, 차이 $diff°)", diff <= 0.6)
            deg += 10.0
        }
    }
}
