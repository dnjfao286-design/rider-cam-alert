package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.2.4 지도 2단계 방향 선택기(핀 → 탭 지점) 방위각 계산 단위 테스트 (순수 JVM).
 *  - 동/서/남/북 기본 방향
 *  - 배명사거리(37.502454, 127.097061) → 삼전역(37.5048, 127.0873) ≈ 287° (잠실 방향, 실제 라이브 공유 카메라 287°와 일치)
 *  - 359.6° → 0°(북) 랩어라운드, 1m 미세 이동도 방향이 살짝 바뀐다
 */
class BearingUtilTest {

    private val bmyeongLat = 37.502454
    private val bmyeongLng = 127.097061
    // 삼전역 부근 (배명사거리에서 서쪽으로 약 900m, 살짝 북쪽)
    private val samjeonLat = 37.5048
    private val samjeonLng = 127.0873

    @Test
    fun headingDeg_northEastSouthWest() {
        val lat = 37.5
        val lng = 127.0
        assertEquals("북 → 0°", 0, BearingUtil.headingDeg(lat, lng, lat + 0.001, lng))
        assertEquals("동 → 90°", 90, BearingUtil.headingDeg(lat, lng, lat, lng + 0.001))
        assertEquals("남 → 180°", 180, BearingUtil.headingDeg(lat, lng, lat - 0.001, lng))
        assertEquals("서 → 270°", 270, BearingUtil.headingDeg(lat, lng, lat, lng - 0.001))
    }

    @Test
    fun headingDeg_baemyeongToSamjeon_isAbout287() {
        val h = BearingUtil.headingDeg(bmyeongLat, bmyeongLng, samjeonLat, samjeonLng)
        assertEquals(287, h)
        assertTrue("287° 는 서(270°)~북서(315°) 사이", h in 270..315)
    }

    @Test
    fun headingDeg_smallFineTuneChangesSlightly() {
        // 배명사거리에서 서쪽으로 약 10m 옮긴 지점을 탭하면 거의 서(270°~287° 사이)지만 남쪽으로 조금 치우친 값
        val h = BearingUtil.headingDeg(bmyeongLat, bmyeongLng, 37.50247, 127.09695)
        assertEquals(280, h)
        assertTrue("같은 자리(0m)는 계산하지 않지만 1m 안쪽 탭은 0..359 안의 값", h in 0..359)
        // 아주 가까운(1m) 북쪽 탭 → 0°
        assertEquals(0, BearingUtil.headingDeg(37.5, 127.0, 37.5 + 0.000009, 127.0))
    }

    @Test
    fun headingDeg_wraps360ToNorth() {
        // 거의 북쪽(359.6°) → 반올림 360 → 0°(북)
        val h = BearingUtil.headingDeg(37.5, 127.0, 37.501, 127.0 - 0.0000075)
        assertEquals(0, h)
        // 모든 방향이 0..359 범위 안
        var deg = 0
        while (deg < 360) {
            val rad = Math.toRadians(deg.toDouble())
            val tLat = 37.5 + 0.001 * Math.cos(rad)
            val tLng = 127.0 + 0.001 * Math.sin(rad) / Math.cos(Math.toRadians(37.5))
            val got = BearingUtil.headingDeg(37.5, 127.0, tLat, tLng)
            assertTrue("deg=$deg got=$got", got in 0..359)
            deg += 15
        }
    }

    @Test
    fun headingDeg_matchesGeoBearingRounded() {
        val raw = Geo.bearing(bmyeongLat, bmyeongLng, samjeonLat, samjeonLng)
        assertEquals(Math.round(raw).toInt() % 360, BearingUtil.headingDeg(bmyeongLat, bmyeongLng, samjeonLat, samjeonLng))
    }
}
