package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v0.3.6 — 단속 알림 거리·음성 지연 선행 보정(AlertEngine.effectiveThresholdM) 단위 테스트 (순수 JVM).
 *
 * 정승우님 피드백: "전방 30m, 이게 단속 음성 울리는 시점이 30m도 아니고 거의 10m 전에서 울리는데?"
 *  · effectiveThreshold = 설정거리 + min(speedMps * 1.3초, 60m)
 *  · 0 / 20 / 40 / 60 km/h 경계와 최대 보정 상한(60m), 정지·NaN 안전성
 *  · 보정으로 더 일찍 울려도 멘트는 설정 거리 숫자("전방 30미터 …")로 일관
 *  · 속도 40km/h · 설정 30m → 44.4m 보다 안쪽이면 울리고, 밖이면 조용
 */
class AlertLeadTimeTest {

    private val camLat = 37.502454
    private val camLng = 127.097061
    private val leadTol = 0.01

    private fun mpsFromKmh(kmh: Double): Float = (kmh / 3.6).toFloat()

    /** 위도·경도에서 방위각 brgDeg로 distM 미터 떨어진 지점. */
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

    @Before
    fun setUp() {
        AlertEngine.reset()
        AlertEngine.resetShared()
        CameraStore.loadForTest(listOf(Camera(camLat, camLng, 2, 50, true, "테스트 후면 카메라")))
    }

    // ── 1) 순수 계산: 0 / 20 / 40 / 60 km/h 경계 ──

    @Test
    fun effectiveThreshold_zeroSpeedIsBase() {
        assertEquals(30.0, AlertEngine.effectiveThresholdM(30, 0f), leadTol)
        assertEquals(50.0, AlertEngine.effectiveThresholdM(50, 0f), leadTol)
        assertEquals(30.0, AlertEngine.effectiveThresholdM(30, -5f), leadTol)
        assertEquals(30.0, AlertEngine.effectiveThresholdM(30, Float.NaN), leadTol)
    }

    @Test
    fun effectiveThreshold_20kmh() {
        // 5.556 m/s * 1.3 = 7.22m
        assertEquals(37.222, AlertEngine.effectiveThresholdM(30, mpsFromKmh(20.0)).toDouble(), 0.02)
    }

    @Test
    fun effectiveThreshold_40kmh_matchesPlanExample() {
        // 11.111 m/s * 1.3 = 14.44m → 30 + 14.44 = 44.44m
        val eff = AlertEngine.effectiveThresholdM(30, mpsFromKmh(40.0))
        assertEquals(44.444, eff, 0.02)
        // 기본 50m 설정 · 40km/h → 64.44m
        assertEquals(64.444, AlertEngine.effectiveThresholdM(50, mpsFromKmh(40.0)), 0.02)
    }

    @Test
    fun effectiveThreshold_60kmh() {
        // 16.667 m/s * 1.3 = 21.67m → 51.67m
        assertEquals(51.667, AlertEngine.effectiveThresholdM(30, mpsFromKmh(60.0)), 0.02)
    }

    @Test
    fun effectiveThreshold_capsLeadAt60m() {
        // 120km/h = 33.33m/s → 43.33m (상한 전)
        assertEquals(73.333, AlertEngine.effectiveThresholdM(30, mpsFromKmh(120.0)), 0.03)
        // 200km/h = 55.56m/s → 72.2m 이지만 상한 60m → 90m
        assertEquals(90.0, AlertEngine.effectiveThresholdM(30, mpsFromKmh(200.0)), leadTol)
        assertEquals(60.0, AlertEngine.LEAD_SECONDS * 46.154, 0.01)
        assertEquals(60.0, AlertEngine.MAX_LEAD_M, leadTol)
    }

    // ── 2) 내장 후면 카메라: 40km/h · 설정 30m → 44.4m 안이면 울리고 밖이면 조용 ──

    @Test
    fun evaluate_builtin_alertsEarlierAtSpeedAndKeepsBaseNumberInMessage() {
        val speed = mpsFromKmh(40.0)
        val inside = dest(camLat, camLng, 180.0, 42.0)   // 42m < 44.4m
        val res = AlertEngine.evaluate(1000L, inside.first, inside.second, 0.0, speed, 30, true, true, emptyList())
        assertNotNull("40km/h 에서 42m 앞이면 미리 울려야 함", res)
        assertTrue(res!!.rear)
        assertEquals("멘트는 설정 거리(30m)로 일관", "전방 30미터 후면 단속", res.message)

        AlertEngine.reset()
        val outside = dest(camLat, camLng, 180.0, 46.0)  // 46m > 44.4m
        assertNull(
            "44.4m 보정 밖(46m)에서는 아직 조용",
            AlertEngine.evaluate(1000L, outside.first, outside.second, 0.0, speed, 30, true, true, emptyList())
        )

        AlertEngine.reset()
        // 저속(3m/s 미만)은 보정과 무관하게 기존처럼 울리지 않는다
        val close = dest(camLat, camLng, 180.0, 10.0)
        assertNull(
            "정지·초저속은 기존처럼 알림 없음",
            AlertEngine.evaluate(1000L, close.first, close.second, 0.0, 2.5f, 30, true, true, emptyList())
        )
    }

    // ── 3) 공유 카메라(방향별)도 같은 선행 보정 + 멘트 일관 ──

    @Test
    fun evaluateShared_alertsEarlierAtSpeedWithBaseNumber() {
        val cam = SharedCam(
            id = "cam-lead-1",
            lat = camLat, lng = camLng,
            camType = "rear", headingDeg = 85,
            directionLabel = "천호 방향", memo = "", reporter = "정승우"
        )
        val speed = mpsFromKmh(40.0)
        val inside = dest(camLat, camLng, 265.0, 42.0)
        val res = AlertEngine.evaluateShared(1000L, inside.first, inside.second, 85.0, speed, 30, listOf(cam), true, true)
        assertNotNull("공유 카메라도 44.4m 안(42m)이면 미리 울림", res)
        assertEquals("전방 30미터 천호 방향 후면 단속", res!!.message)

        AlertEngine.resetShared()
        val outside = dest(camLat, camLng, 265.0, 46.0)
        assertNull(
            "보정 밖(46m)에서는 조용",
            AlertEngine.evaluateShared(1000L, outside.first, outside.second, 85.0, speed, 30, listOf(cam), true, true)
        )
    }

    // ── 4) 라이더 제보 후면카메라도 같은 규칙 ──

    @Test
    fun evaluateReported_alertsEarlierAtSpeedWithBaseNumber() {
        val speed = mpsFromKmh(40.0)
        val pts = listOf(AlertEngine.ExtraPoint(camLat, camLng))
        val inside = dest(camLat, camLng, 180.0, 42.0)
        val res = AlertEngine.evaluateReported(1000L, inside.first, inside.second, 0.0, speed, 30, pts)
        assertNotNull("제보 카메라도 44.4m 안이면 미리 울림", res)
        assertEquals("전방 30미터 후면 단속", res!!.message)

        AlertEngine.reset()
        val outside = dest(camLat, camLng, 180.0, 46.0)
        assertNull(
            "보정 밖(46m)에서는 조용",
            AlertEngine.evaluateReported(1000L, outside.first, outside.second, 0.0, speed, 30, pts)
        )
    }

    // ── 5) 기본 설정 거리 50m · 40km/h → 64.4m ──

    @Test
    fun evaluate_default50m_at40kmh_alertsAt62m() {
        val speed = mpsFromKmh(40.0)
        val inside = dest(camLat, camLng, 180.0, 62.0)
        val res = AlertEngine.evaluate(1000L, inside.first, inside.second, 0.0, speed, 50, true, true, emptyList())
        assertNotNull(res)
        assertEquals("전방 50미터 후면 단속", res!!.message)

        AlertEngine.reset()
        val outside = dest(camLat, camLng, 180.0, 67.0)
        assertNull(AlertEngine.evaluate(1000L, outside.first, outside.second, 0.0, speed, 50, true, true, emptyList()))
    }
}
