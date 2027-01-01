package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v0.2.2 방향별 단속 판정 단위 테스트 (순수 JVM).
 * 시나리오: 길동사거리 후면 카메라 — "천호 방향"으로 달릴 때는 알림 O, "서하남IC 방향" 반대/교차 방향은 알림 X, 양방향 카메라는 모든 방향 O.
 */
class DirectionRuleTest {

    @Before
    fun setUp() {
        AlertEngine.reset()
    }

    // ── 각도차 ──
    @Test
    fun circularAngleDiff_basics() {
        assertEquals(180.0, DirectionRule.circularAngleDiff(85.0, 265.0), 1e-9)
        assertEquals(5.0, DirectionRule.circularAngleDiff(85.0, 90.0), 1e-9)
        assertEquals(20.0, DirectionRule.circularAngleDiff(350.0, 10.0), 1e-9)
        assertEquals(20.0, DirectionRule.circularAngleDiff(10.0, 350.0), 1e-9)
        assertEquals(180.0, DirectionRule.circularAngleDiff(0.0, 180.0), 1e-9)
        assertEquals(90.0, DirectionRule.circularAngleDiff(85.0, 175.0), 1e-9)
        assertEquals(0.0, DirectionRule.circularAngleDiff(360.0, 0.0), 1e-9)
        // 기존 Geo.angleDiff 와도 일치
        assertEquals(DirectionRule.circularAngleDiff(350.0, 10.0), Geo.angleDiff(350.0, 10.0), 1e-9)
    }

    // ── 방향 판정 (천호 방향 = 85°) ──
    @Test
    fun headingAllows_cheonhoDirection_alerts() {
        // 천호 방향(85°)으로 달리면 → O
        assertTrue(DirectionRule.headingAllows(85, 85.0, 10f))
        // ±55° 이내(경계 포함)
        assertTrue(DirectionRule.headingAllows(85, 140.0, 10f))
        assertTrue(DirectionRule.headingAllows(85, 30.0, 10f))
        // 55° 밖
        assertFalse(DirectionRule.headingAllows(85, 141.0, 10f))
        assertFalse(DirectionRule.headingAllows(85, 29.0, 10f))
    }

    @Test
    fun headingAllows_seohanamIcOppositeOrCross_neverAlerts() {
        // 반대 방향(서하남IC 방향 = 265°, 180° 차이) → 절대 X
        assertFalse(DirectionRule.headingAllows(85, 265.0, 10f))
        assertFalse(DirectionRule.headingAllows(85, 265.0, 25f))
        // 교차 방향(90° 차이) → 절대 X
        assertFalse(DirectionRule.headingAllows(85, 175.0, 10f))
        assertFalse(DirectionRule.headingAllows(85, 355.0, 10f))
        // 반대·교차 사이 전 구간에서도 X (125°~235° 밖은 여기서 확인)
        var deg = 0.0
        while (deg < 360.0) {
            val diff = DirectionRule.circularAngleDiff(deg, 85.0)
            val allowed = DirectionRule.headingAllows(85, deg, 10f)
            if (diff <= 55.0) assertTrue("diff=$diff should be allowed", allowed)
            else assertFalse("diff=$diff should be blocked", allowed)
            deg += 1.0
        }
    }

    @Test
    fun headingAllows_speedAndBearingGuards() {
        // 1.5m/s 미만(정차·저속)이면 방향 카메라 X
        assertFalse(DirectionRule.headingAllows(85, 85.0, 1.49f))
        assertTrue(DirectionRule.headingAllows(85, 85.0, 1.5f))
        // bearing 없음 → X
        assertFalse(DirectionRule.headingAllows(85, null, 10f))
        assertFalse(DirectionRule.headingAllows(85, Double.NaN, 10f))
        // 양방향(null) → 방향 조건 없음(모든 방향 O)
        assertTrue(DirectionRule.headingAllows(null, 265.0, 10f))
        assertTrue(DirectionRule.headingAllows(null, 175.0, 10f))
        assertTrue(DirectionRule.headingAllows(null, null, 0f))
    }

    // ── 전체 판정: 길동사거리 후면 카메라 시나리오 ──
    private val camLat = 37.5385
    private val camLng = 127.1452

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

    private fun gildongCam(heading: Int?, label: String) = SharedCam(
        id = "cam-gildong",
        lat = camLat,
        lng = camLng,
        camType = "rear",
        headingDeg = heading,
        directionLabel = label,
        memo = "길동사거리",
        reporter = "정승우"
    )

    @Test
    fun evaluateShared_cheonhoDirection_alertsWithLabel() {
        // 카메라 서쪽 26m 지점에서 동쪽(천호 방향 85°)으로 접근
        val rider = dest(camLat, camLng, 265.0, 26.0)
        val res = AlertEngine.evaluateShared(
            nowMs = 1000L, lat = rider.first, lon = rider.second,
            riderBearing = 85.0, speedMps = 10f, threshold = 30,
            cams = listOf(gildongCam(85, "천호 방향")), rearOn = true, generalOn = true
        )
        assertNotNull("천호 방향 접근은 알림 O", res)
        assertTrue(res!!.rear)
        assertTrue("멘트에 방향 메모 포함: ${res.message}", res.message.contains("천호 방향"))
        assertTrue("멘트에 후면 단속 포함: ${res.message}", res.message.contains("후면 단속"))
        assertTrue(res.message.startsWith("전방 "))
        // 25m → 10m 단위 반올림 30
        assertEquals("전방 30미터 천호 방향 후면 단속", res.message)
    }

    @Test
    fun evaluateShared_seohanamIcDirection_noAlert() {
        // 카메라 동쪽 25m 지점에서 서쪽(서하남IC 방향 265°)으로 접근 → 반대 방향이라 절대 X
        val rider = dest(camLat, camLng, 85.0, 25.0)
        val res = AlertEngine.evaluateShared(
            nowMs = 1000L, lat = rider.first, lon = rider.second,
            riderBearing = 265.0, speedMps = 10f, threshold = 30,
            cams = listOf(gildongCam(85, "천호 방향")), rearOn = true, generalOn = true
        )
        assertNull("서하남IC(반대) 방향은 알림 X", res)
    }

    @Test
    fun evaluateShared_crossDirection_noAlert() {
        // 카메라 남쪽 25m 지점에서 북쪽(0°)으로 접근 → 85° 차이(교차 방향) → X
        val rider = dest(camLat, camLng, 180.0, 25.0)
        val res = AlertEngine.evaluateShared(
            nowMs = 1000L, lat = rider.first, lon = rider.second,
            riderBearing = 0.0, speedMps = 10f, threshold = 30,
            cams = listOf(gildongCam(85, "천호 방향")), rearOn = true, generalOn = true
        )
        assertNull("교차 방향(90° 차)은 알림 X", res)
    }

    @Test
    fun evaluateShared_bidirectional_alertsFromAnyDirection() {
        // 양방향(heading null) 카메라: 동쪽에서 서쪽으로 접근해도 O
        val riderEast = dest(camLat, camLng, 85.0, 26.0)
        val res1 = AlertEngine.evaluateShared(
            nowMs = 1000L, lat = riderEast.first, lon = riderEast.second,
            riderBearing = 265.0, speedMps = 10f, threshold = 30,
            cams = listOf(gildongCam(null, "")), rearOn = true, generalOn = true
        )
        assertNotNull("양방향은 서쪽 진행도 알림 O", res1)
        assertEquals("전방 30미터 후면 단속", res1!!.message)
        AlertEngine.resetShared()
        // 반대쪽(서쪽에서 동쪽 85°)도 O
        val riderWest = dest(camLat, camLng, 265.0, 25.0)
        val res2 = AlertEngine.evaluateShared(
            nowMs = 1000L, lat = riderWest.first, lon = riderWest.second,
            riderBearing = 85.0, speedMps = 10f, threshold = 30,
            cams = listOf(gildongCam(null, "")), rearOn = true, generalOn = true
        )
        assertNotNull("양방향은 동쪽 진행도 알림 O", res2)
    }

    @Test
    fun evaluateShared_sameCameraCooldownAndRearm() {
        val cam = gildongCam(85, "천호 방향")
        val rider = dest(camLat, camLng, 265.0, 25.0)
        val first = AlertEngine.evaluateShared(1000L, rider.first, rider.second, 85.0, 10f, 30, listOf(cam), true, true)
        assertNotNull(first)
        // 같은 자리 15초 안 → 쿨다운
        val second = AlertEngine.evaluateShared(5000L, rider.first, rider.second, 85.0, 10f, 30, listOf(cam), true, true)
        assertNull(second)
        // 멀리 벗어났다가(재무장) 다시 들어오면 알림
        val far = dest(camLat, camLng, 265.0, 120.0)
        AlertEngine.evaluateShared(6000L, far.first, far.second, 85.0, 10f, 30, listOf(cam), true, true)
        val again = AlertEngine.evaluateShared(7000L, rider.first, rider.second, 85.0, 10f, 30, listOf(cam), true, true)
        assertNotNull("이탈 후 재진입 시 다시 알림", again)
    }

    @Test
    fun evaluateShared_respectsRearGeneralToggles() {
        val cam = gildongCam(85, "천호 방향")
        val rider = dest(camLat, camLng, 265.0, 25.0)
        assertNull(AlertEngine.evaluateShared(1000L, rider.first, rider.second, 85.0, 10f, 30, listOf(cam), false, true))
        val normalCam = cam.copy(id = "cam-normal", camType = "normal")
        assertNull(AlertEngine.evaluateShared(1000L, rider.first, rider.second, 85.0, 10f, 30, listOf(normalCam), true, false))
        assertNotNull(AlertEngine.evaluateShared(1000L, rider.first, rider.second, 85.0, 10f, 30, listOf(normalCam), true, true))
    }
}
