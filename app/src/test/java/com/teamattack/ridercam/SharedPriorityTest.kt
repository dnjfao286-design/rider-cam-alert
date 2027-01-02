package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v0.2.3 공유 카메라 우선(내장 카메라 중복 알림 억제) 단위 테스트 (순수 JVM).
 * 시나리오: 배명사거리 내장 양방향 후면 카메라(37.502454, 127.097061) 위에
 * "잠실 방향 287°" 공유 후면 카메라(id 81d6afc6-34ec-4fc7-a0ea-97555f871513)가 같은 좌표에 있다.
 *  - 287°로 접근 → 공유 카메라 알림 1번만(내장 카메라 억제, 중복 없음)
 *  - 107°(반대)로 접근 → 아무 알림 없음(내장 카메라도 억제 + 공유 방향 규칙 불일치)
 *  - 공유 카메라와 약 100m 떨어진 내장 카메라 → 그대로 알림(억제 반경 45m 밖)
 *  - 공유 카메라가 없으면 내장 카메라 → 기존처럼 알림
 */
class SharedPriorityTest {

    private val bmyeongLat = 37.502454
    private val bmyeongLng = 127.097061
    // 배명사거리에서 북쪽으로 약 100m 떨어진 내장 일반(과속) 카메라 — 공유 카메라와 무관
    private val farCamLat = 37.503354
    private val farCamLng = 127.097061

    private fun sharedBaemyeong() = SharedCam(
        id = "81d6afc6-34ec-4fc7-a0ea-97555f871513",
        lat = bmyeongLat,
        lng = bmyeongLng,
        camType = "rear",
        headingDeg = 287,
        directionLabel = "잠실 방향 (배명사거리 백제고분로)",
        memo = "승우님 제보: 잠실 방향 주행 시만 단속 (K0378 백제고분로 상행)",
        reporter = "정승우"
    )

    @Before
    fun setUp() {
        AlertEngine.reset()
        CameraStore.loadForTest(
            listOf(
                Camera(bmyeongLat, bmyeongLng, 2, 50, true, "배명사거리"),
                Camera(farCamLat, farCamLng, 1, 60, false, "배명사거리 북쪽 100m 과속")
            )
        )
    }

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

    /** AlertService.onFix 와 같은 순서: 내장 판정(공유 목록 전달) → 공유 판정. */
    private fun onFix(
        nowMs: Long,
        lat: Double,
        lon: Double,
        heading: Double?,
        speed: Float,
        threshold: Int,
        shared: List<SharedCam>
    ): AlertResult? {
        val builtin = AlertEngine.evaluate(nowMs, lat, lon, heading, speed, threshold, true, true, shared)
        if (builtin != null) return builtin
        return AlertEngine.evaluateShared(nowMs, lat, lon, heading, speed, threshold, shared, true, true)
    }

    // ── 1) 287° 접근 → 공유 카메라가 1번만, 내장 카메라 억제 ──
    @Test
    fun sharedDirectionalOverBuiltin_onDirection_alertsOnceViaShared() {
        val shared = listOf(sharedBaemyeong())
        // 공유 카메라(287° 잠실 방향)에서 107° 방향으로 26m 떨어진 지점 → 카메라를 향해 287°로 접근
        val rider = dest(bmyeongLat, bmyeongLng, 107.0, 26.0)

        // 대조: 공유 카메라가 없으면 내장 양방향 카메라가 기존처럼 울린다
        val builtinOnly = AlertEngine.evaluate(1000L, rider.first, rider.second, 287.0, 10f, 30, true, true)
        assertNotNull("공유 카메라가 없으면 내장 카메라가 알림", builtinOnly)
        assertTrue("내장 멘트: ${builtinOnly!!.message}", builtinOnly.message.contains("후면 단속"))
        AlertEngine.reset()

        // 공유 카메라가 있으면: 내장 카메라 억제 → 공유 카메라가 1번만 알림
        val first = onFix(1000L, rider.first, rider.second, 287.0, 10f, 30, shared)
        assertNotNull("287° 접근은 공유 카메라가 알림", first)
        assertTrue("공유 카메라 멘트여야 함: ${first!!.message}", first.message.contains("잠실 방향"))
        assertTrue("후면 단속 포함: ${first.message}", first.message.contains("후면 단속"))
        assertEquals("전방 30미터 잠실 방향 (배명사거리 백제고분로) 후면 단속", first.message)

        // 1초 뒤 같은 자리에서 다시 판정 → 내장·공유 모두 조용(중복 알림 없음)
        val second = onFix(2000L, rider.first, rider.second, 287.0, 10f, 30, shared)
        assertNull("두 번째 fix에서 중복 알림 없음", second)
        // 내장 판정 단독으로도 null(억제)
        assertNull("내장 카메라는 억제", AlertEngine.evaluate(3000L, rider.first, rider.second, 287.0, 10f, 30, true, true, shared))
    }

    // ── 2) 107°(반대 방향) 접근 → 내장도 공유도 알림 없음 ──
    @Test
    fun sharedDirectionalOverBuiltin_oppositeDirection_noAlertAtAll() {
        val shared = listOf(sharedBaemyeong())
        // 카메라에서 287° 방향으로 26m 떨어진 지점 → 카메라를 향해 107°로 접근
        val rider = dest(bmyeongLat, bmyeongLng, 287.0, 26.0)

        // 대조: 공유 카메라가 없으면 이 상황에서 내장 양방향 카메라가 울렸을 것
        val builtinOnly = AlertEngine.evaluate(1000L, rider.first, rider.second, 107.0, 10f, 30, true, true)
        assertNotNull("대조: 공유 카메라가 없으면 내장 카메라가 울림", builtinOnly)
        AlertEngine.reset()

        // 공유 카메라가 있으면 107°(반대 방향)에서는 아무 알림 없음
        val res = onFix(1000L, rider.first, rider.second, 107.0, 10f, 30, shared)
        assertNull("107° 반대 방향은 알림 없음(내장 억제 + 공유 방향 불일치)", res)

        // 287° ±55° 밖의 모든 진행 방향에서 알림 없음
        var deg = 0.0
        while (deg < 360.0) {
            AlertEngine.reset()
            val diff = DirectionRule.circularAngleDiff(deg, 287.0)
            if (diff > DirectionRule.MAX_ANGLE_DIFF_DEG) {
                val r = onFix(1000L, rider.first, rider.second, deg, 10f, 30, shared)
                assertNull("heading=$deg (diff=$diff)는 알림 없음", r)
            }
            deg += 1.0
        }
    }

    // ── 3) 287° ±55° 안쪽(342°)이면 공유 카메라가 알림, 내장은 여전히 억제 ──
    @Test
    fun sharedDirectionalOverBuiltin_withinAllowedCone_alertsSharedOnly() {
        val shared = listOf(sharedBaemyeong())
        val rider = dest(bmyeongLat, bmyeongLng, 107.0, 26.0)

        val res = onFix(1000L, rider.first, rider.second, 342.0, 10f, 30, shared)
        assertNotNull("287°+55° 경계 안쪽(342°)은 공유 카메라 알림", res)
        assertTrue(res!!.message.contains("잠실 방향"))
        assertNull("내장 판정은 억제", AlertEngine.evaluate(5000L, rider.first, rider.second, 342.0, 10f, 30, true, true, shared))
    }

    // ── 4) 공유 카메라와 약 100m 떨어진 내장 카메라는 그대로 알림(억제 반경 밖) ──
    @Test
    fun builtinAbout100mAwayFromShared_alertsNormally() {
        val shared = listOf(sharedBaemyeong())   // 배명사거리 — 북쪽 카메라와 약 100m
        // 북쪽 카메라에서 26m 남쪽 지점 → 카메라를 향해 북(0°)으로 접근
        val rider = dest(farCamLat, farCamLng, 180.0, 26.0)

        val res = AlertEngine.evaluate(1000L, rider.first, rider.second, 0.0, 10f, 30, true, true, shared)
        assertNotNull("공유 카메라와 100m 떨어진 내장 카메라는 그대로 알림", res)
        assertFalse("후면 카메라 아님", res!!.rear)
        assertTrue("과속 단속 멘트: ${res.message}", res.message.contains("과속 단속"))
        // 공유 카메라(배명사거리)는 약 75m 뒤 → 공유 알림 없음
        assertNull(AlertEngine.evaluateShared(1000L, rider.first, rider.second, 0.0, 10f, 30, shared, true, true))
    }

    // ── 4-1) 공유 카메라가 내장 카메라 45m 안이어도 라이더 알림 반경 밖이면 내장 알림을 살린다 ──
    @Test
    fun sharedNearBuiltinButOutOfRiderRange_doesNotSuppressBuiltin() {
        // 공유 카메라를 배명사거리 내장 카메라 동쪽 40m에 두고(45m 안)
        val east = dest(bmyeongLat, bmyeongLng, 90.0, 40.0)
        val shared = listOf(sharedBaemyeong().copy(lat = east.first, lng = east.second, headingDeg = 90))
        // 라이더는 내장 카메라 서쪽 26m 지점에서 동(90°)으로 접근 → 공유 카메라까지는 약 66m(알림 반경 30m 밖)
        val rider = dest(bmyeongLat, bmyeongLng, 270.0, 26.0)

        val res = onFix(1000L, rider.first, rider.second, 90.0, 10f, 30, shared)
        assertNotNull("공유 카메라가 라이더 반경 밖이면 내장 카메라가 그대로 알림", res)
        assertTrue("내장 카메라 멘트(방향 메모 없음): ${res!!.message}", res.message == "전방 30미터 후면 단속")
        // 공유 카메라는 66m 밖이라 알림 없음
        assertNull(AlertEngine.evaluateShared(1000L, rider.first, rider.second, 90.0, 10f, 30, shared, true, true))
        // isSuppressedByShared 자체는 45m 반경만 보면 true, 라이더 반경을 주면 false
        assertTrue(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, shared, true, true))
        assertFalse(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, shared, true, true, rider.first, rider.second, 30.0))
    }

    // ── 5) 억제 반경(45m) 경계와 스위치 ──
    @Test
    fun isSuppressedByShared_radiusAndToggles() {
        val shared = sharedBaemyeong()
        assertTrue(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, listOf(shared), true, true))
        val inside = dest(bmyeongLat, bmyeongLng, 0.0, 44.0)
        assertTrue("44m 안쪽은 억제", AlertEngine.isSuppressedByShared(inside.first, inside.second, listOf(shared), true, true))
        val outside = dest(bmyeongLat, bmyeongLng, 0.0, 60.0)
        assertFalse("60m는 억제 안 함", AlertEngine.isSuppressedByShared(outside.first, outside.second, listOf(shared), true, true))
        val far = dest(bmyeongLat, bmyeongLng, 0.0, 100.0)
        assertFalse("100m는 억제 안 함", AlertEngine.isSuppressedByShared(far.first, far.second, listOf(shared), true, true))
        // 비활성 공유 카메라는 억제하지 않는다
        assertFalse(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, listOf(shared.copy(isActive = false)), true, true))
        // 공유 카메라 종류가 꺼져 있으면 그 공유 카메라는 억제하지 않는다(후면 OFF)
        assertFalse(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, listOf(shared), false, true))
        // 일반 공유 카메라는 generalOn=false 일 때 억제하지 않는다
        val normal = shared.copy(camType = "normal")
        assertFalse(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, listOf(normal), true, false))
        assertTrue(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, listOf(normal), true, true))
    }

    // ── 6) 양방향 공유 카메라가 내장 카메라를 대체(방향 조건 없음) ──
    @Test
    fun sharedBidirectionalOverBuiltin_replacesBuiltin() {
        val shared = listOf(sharedBaemyeong().copy(headingDeg = null, directionLabel = ""))
        val rider = dest(bmyeongLat, bmyeongLng, 107.0, 26.0)

        val res = onFix(1000L, rider.first, rider.second, 287.0, 10f, 30, shared)
        assertNotNull("양방향 공유 카메라가 내장 카메라를 대체해 알림", res)
        assertEquals("전방 30미터 후면 단속", res!!.message)
        // 내장 카메라 판정은 억제
        assertNull(AlertEngine.evaluate(2000L, rider.first, rider.second, 287.0, 10f, 30, true, true, shared))
    }

    // ── 7) 공유 카메라가 없는 기존 상황은 그대로 ──
    @Test
    fun builtinWithoutAnyShared_stillAlerts() {
        val rider = dest(bmyeongLat, bmyeongLng, 107.0, 26.0)
        val res = AlertEngine.evaluate(1000L, rider.first, rider.second, 287.0, 10f, 30, true, true, emptyList())
        assertNotNull("공유 목록이 비면 내장 카메라가 기존처럼 알림", res)
        assertEquals("전방 30미터 후면 단속", res!!.message)
    }

    // ── v0.3.3: 명시적 대체 키(replaces_builtin_key) 억제 ──

    /** v0.3.2 라이브 배명사거리 행 그대로: 내장(37.502454, 127.097061)에서 약 63.4m 떨어진 보라 핀, heading 261°, 대체 키 포함. */
    private fun sharedBaemyeongMoved() = SharedCam(
        id = "81d6afc6-34ec-4fc7-a0ea-97555f871513",
        lat = 37.5026062018214,
        lng = 127.097753989802,
        camType = "rear",
        headingDeg = 261,
        directionLabel = "잠실 방향 (배명사거리 백제고분로)",
        memo = "승우님 제보: 잠실 방향 주행 시만 단속 (K0378 백제고분로 상행)",
        reporter = "정승우",
        replacesBuiltinKey = "rear:37.50245,127.09706"
    )

    @Test
    fun builtinKeyFormat_matchesServerRule() {
        // 서버(rider_cam_shared.replaces_builtin_key)에 넣은 배명사거리 키와 정확히 같은 문자열이어야 한다
        assertEquals("rear:37.50245,127.09706", BuiltinKey.of(bmyeongLat, bmyeongLng, true))
        assertTrue("배명 내장-공유 거리는 45m 초과 ∼ 70m 미만", Geo.distance(bmyeongLat, bmyeongLng, 37.5026062018214, 127.097753989802) in 45.0..70.0)
    }

    // ── 8) 63.4m 떨어진 공유라도 대체 키가 맞으면 내장 카메라는 거리 무관하게 억제된다 ──
    @Test
    fun explicitReplacesKey_suppressesBuiltinEvenAt63m() {
        val shared = listOf(sharedBaemyeongMoved())
        val bmKey = BuiltinKey.of(bmyeongLat, bmyeongLng, true)
        // 내장 카메라 남쪽 26m 지점에서 북(0°)으로 접근 → 내장이 울릴 수 있는 상황
        val rider = dest(bmyeongLat, bmyeongLng, 180.0, 26.0)

        // 대조: v0.3.2 공유(키 없음)에서는 63m 밖이라 45m 근접 억제가 안 되고 내장이 그대로 울렸다(이번에 고친 버그)
        val legacy = listOf(sharedBaemyeongMoved().copy(replacesBuiltinKey = null))
        val legacyAlerts = AlertEngine.evaluate(1000L, rider.first, rider.second, 0.0, 10f, 30, true, true, legacy)
        assertNotNull("키 없는 공유는 63m 밖 → 내장이 그대로 울림(기존 버그 재현)", legacyAlerts)
        assertEquals("전방 30미터 후면 단속", legacyAlerts!!.message)
        AlertEngine.reset()

        // 키가 맞으면 63.4m 떨어져 있어도 내장 카메라 억제
        assertTrue(
            "대체 키로 억제",
            AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, shared, true, true, rider.first, rider.second, 30.0, bmKey)
        )
        assertNull(
            "replaces_builtin_key 가 맞으면 거리 무관하게 내장 억제",
            AlertEngine.evaluate(1000L, rider.first, rider.second, 0.0, 10f, 30, true, true, shared)
        )

        // 키가 다른 내장 카메라(북쪽 100m 과속 카메라)는 그대로 울린다
        val farKey = BuiltinKey.of(farCamLat, farCamLng, false)
        val riderNearFar = dest(farCamLat, farCamLng, 180.0, 26.0)
        assertFalse(AlertEngine.isSuppressedByShared(farCamLat, farCamLng, shared, true, true, riderNearFar.first, riderNearFar.second, 30.0, farKey))
        val farRes = AlertEngine.evaluate(1000L, riderNearFar.first, riderNearFar.second, 0.0, 10f, 30, true, true, shared)
        assertNotNull("키가 다른 내장 카메라는 그대로 알림", farRes)
        assertTrue("과속 단속 멘트: ${farRes!!.message}", farRes.message.contains("과속 단속"))

        // 다른 내장 키(천일초교)를 가진 공유 카메라는 배명 내장을 억제하지 못한다
        val wrongKey = listOf(sharedBaemyeongMoved().copy(replacesBuiltinKey = "rear:37.54436,127.13358"))
        assertFalse(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, wrongKey, true, true, rider.first, rider.second, 30.0, bmKey))
    }

    // ── 9) 공유 카메라를 비활성·삭제하면 내장 카메라가 자동 복귀 ──
    @Test
    fun deactivatingOrDeletingSharedWithKey_restoresBuiltin() {
        val active = sharedBaemyeongMoved()
        val bmKey = BuiltinKey.of(bmyeongLat, bmyeongLng, true)
        val rider = dest(bmyeongLat, bmyeongLng, 180.0, 26.0)

        // 활성: 억제
        assertNull(AlertEngine.evaluate(1000L, rider.first, rider.second, 0.0, 10f, 30, true, true, listOf(active)))
        AlertEngine.reset()

        // is_active=false(비활성): 억제 안 함 → 내장 복귀
        val off = active.copy(isActive = false)
        assertFalse(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, listOf(off), true, true, rider.first, rider.second, 30.0, bmKey))
        val restored = AlertEngine.evaluate(1000L, rider.first, rider.second, 0.0, 10f, 30, true, true, listOf(off))
        assertNotNull("비활성 공유는 억제하지 못해 내장이 복귀", restored)
        assertEquals("전방 30미터 후면 단속", restored!!.message)
        AlertEngine.reset()

        // 삭제(목록에서 사라짐): 내장 복귀
        val afterDelete = AlertEngine.evaluate(1000L, rider.first, rider.second, 0.0, 10f, 30, true, true, emptyList())
        assertNotNull("공유 삭제 후 내장이 복귀", afterDelete)
        assertEquals("전방 30미터 후면 단속", afterDelete!!.message)
    }

    // ── 10) replaces_builtin_key 가 null 인 기존 공유 카메라는 예전처럼 45m 근접 억제만 ──
    @Test
    fun legacyProximityFallbackStillWorksWhenKeyIsNull() {
        val legacy = sharedBaemyeong().copy(replacesBuiltinKey = null)   // 내장과 같은 좌표(0m)
        val bmKey = BuiltinKey.of(bmyeongLat, bmyeongLng, true)
        val rider = dest(bmyeongLat, bmyeongLng, 180.0, 26.0)

        // 45m 안: 억제(기존 동작)
        assertTrue(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, listOf(legacy), true, true, rider.first, rider.second, 30.0, bmKey))
        assertNull(AlertEngine.evaluate(1000L, rider.first, rider.second, 0.0, 10f, 30, true, true, listOf(legacy)))
        AlertEngine.reset()

        // 45m 밖(동쪽 60m)으로 옮긴 키 없는 공유 카메라는 내장을 억제하지 못한다 → 예전처럼 내장이 울림
        val east = dest(bmyeongLat, bmyeongLng, 90.0, 60.0)
        val movedLegacy = legacy.copy(lat = east.first, lng = east.second)
        assertFalse(AlertEngine.isSuppressedByShared(bmyeongLat, bmyeongLng, listOf(movedLegacy), true, true, rider.first, rider.second, 30.0, bmKey))
        val alerts = AlertEngine.evaluate(1000L, rider.first, rider.second, 0.0, 10f, 30, true, true, listOf(movedLegacy))
        assertNotNull("45m 밖 키 없는 공유 → 내장이 그대로 알림", alerts)
    }
}
