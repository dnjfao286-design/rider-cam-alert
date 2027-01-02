package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/**
 * v0.3.4 — GPS 튐(엘리베이터·지하·터널) 방지 필터 단위 테스트 (순수 JVM).
 */
class GpsJumpFilterTest {

    private val baseLat = 37.502606
    private val baseLng = 127.097754
    private val t0 = 1_767_000_000_000L

    /** 기준점에서 북쪽 northM 미터, 동쪽 eastM 미터 떨어진 좌표(근사). */
    private fun at(northM: Double, eastM: Double = 0.0): Pair<Double, Double> {
        val dLat = northM / 111_320.0
        val dLng = eastM / (111_320.0 * cos(Math.toRadians(baseLat)))
        return (baseLat + dLat) to (baseLng + dLng)
    }

    private fun fix(ts: Long, northM: Double, eastM: Double = 0.0, acc: Float = 8f): GpsFix {
        val (la, lo) = at(northM, eastM)
        return GpsFix(ts, la, lo, acc)
    }

    @Test
    fun lowAccuracy_isRejected_over50m() {
        val f = GpsJumpFilter()
        val bad = f.accept(fix(t0, 0.0, acc = 51f))
        assertFalse(bad.accepted)
        assertEquals(GpsJumpFilter.REASON_LOW_ACCURACY, bad.reason)

        val ok = f.accept(fix(t0 + 1000, 0.0, acc = 50f))
        assertTrue("정확히 50m 는 허용", ok.accepted)
        assertEquals(GpsJumpFilter.REASON_OK, ok.reason)
    }

    @Test
    fun staleTimestamp_isRejected() {
        val f = GpsJumpFilter()
        assertTrue(f.accept(fix(t0, 0.0)).accepted)
        val same = f.accept(fix(t0, 0.0))
        assertFalse(same.accepted)
        assertEquals(GpsJumpFilter.REASON_STALE, same.reason)
        val older = f.accept(fix(t0 - 5000, 3.0))
        assertFalse(older.accepted)
    }

    @Test
    fun impossibleJump_isRejected_thenNormalMoveAccepted() {
        val f = GpsJumpFilter()
        assertTrue(f.accept(fix(t0, 0.0)).accepted)

        // 1초에 200m → 200m/s (720km/h) 불가능
        val jump = f.accept(fix(t0 + 1000, 200.0))
        assertFalse(jump.accepted)
        assertEquals(GpsJumpFilter.REASON_IMPOSSIBLE_JUMP, jump.reason)
        assertTrue(jump.impliedSpeedMps > 150.0)

        // 20초에 200m → 10m/s (36km/h) 정상 이동
        val ok = f.accept(fix(t0 + 20_000, 200.0))
        assertTrue(ok.accepted)
        assertEquals(GpsJumpFilter.REASON_OK, ok.reason)
    }

    @Test
    fun speedThreshold_is140kmh() {
        // 38 m/s (136.8km/h) 허용
        val okFilter = GpsJumpFilter()
        assertTrue(okFilter.accept(fix(t0, 0.0)).accepted)
        val ok = okFilter.accept(fix(t0 + 10_000, 380.0))
        assertTrue("38m/s 는 140km/h 이하라 허용", ok.accepted)

        // 40 m/s (144km/h) 거부
        val badFilter = GpsJumpFilter()
        assertTrue(badFilter.accept(fix(t0, 0.0)).accepted)
        val bad = badFilter.accept(fix(t0 + 10_000, 400.0))
        assertFalse("40m/s 는 140km/h 초과라 거부", bad.accepted)
        assertEquals(GpsJumpFilter.REASON_IMPOSSIBLE_JUMP, bad.reason)
    }

    @Test
    fun longGap_reacquireIsAccepted() {
        val f = GpsJumpFilter()
        assertTrue(f.accept(fix(t0, 0.0)).accepted)
        // 2분 뒤 500m 밖 → 오래 끊긴 뒤 재획득이므로 허용
        val re = f.accept(fix(t0 + 120_000, 500.0))
        assertTrue(re.accepted)
        assertEquals(GpsJumpFilter.REASON_OK, re.reason)
    }

    @Test
    fun threeConsistentJumpsAtNewPlace_resyncs() {
        val f = GpsJumpFilter()
        assertTrue(f.accept(fix(t0, 0.0)).accepted)

        // 같은 새 자리(300m 밖)에서 1초 간격으로 3번 → 앞의 두 번은 거부, 세 번째에 재동기화
        val j1 = f.accept(fix(t0 + 1000, 300.0))
        val j2 = f.accept(fix(t0 + 2000, 302.0, 3.0))
        assertFalse(j1.accepted)
        assertFalse(j2.accepted)
        val j3 = f.accept(fix(t0 + 3000, 301.0, -2.0))
        assertTrue(j3.accepted)
        assertEquals(GpsJumpFilter.REASON_RESYNC, j3.reason)

        // 이제 새 자리 기준으로 정상 이동이 이어진다
        val next = f.accept(fix(t0 + 4000, 305.0))
        assertTrue(next.accepted)
        assertEquals(GpsJumpFilter.REASON_OK, next.reason)
    }

    @Test
    fun scatteredJumps_doNotResync() {
        val f = GpsJumpFilter()
        assertTrue(f.accept(fix(t0, 0.0)).accepted)
        // 매번 다른 먼 곳으로 튀면(서로 55m 밖) 재동기화되지 않는다
        assertFalse(f.accept(fix(t0 + 1000, 300.0)).accepted)
        assertFalse(f.accept(fix(t0 + 2000, 900.0)).accepted)
        assertFalse(f.accept(fix(t0 + 3000, 1500.0)).accepted)
        assertFalse(f.accept(fix(t0 + 4000, 2200.0)).accepted)
    }

    @Test
    fun dwell_opensOnlyAfterTwoConsecutiveValidFixesInside55m() {
        val f = GpsJumpFilter()
        val first = f.accept(fix(t0, 0.0))
        assertTrue(first.accepted)
        assertEquals(DwellEvent.NONE, first.dwellEvent)
        assertNotNull(f.snapshot())
        assertFalse("한 점만으로는 대기 열림 아님", f.snapshot()!!.active)

        val second = f.accept(fix(t0 + 5000, 10.0))
        assertEquals(DwellEvent.OPENED, second.dwellEvent)
        assertTrue(f.snapshot()!!.active)
        assertEquals(t0, f.snapshot()!!.startTs)
    }

    @Test
    fun passingThrough_doesNotFabricateDwell() {
        val f = GpsJumpFilter()
        // A → 200m 이동 지점(B) → 200m 더(C) : 55m 반경에 연속 두 점이 없다
        assertTrue(f.accept(fix(t0, 0.0)).accepted)
        val b = f.accept(fix(t0 + 10_000, 200.0))
        assertTrue(b.accepted)
        assertEquals(DwellEvent.NONE, b.dwellEvent)
        val c = f.accept(fix(t0 + 20_000, 400.0))
        assertTrue(c.accepted)
        assertEquals(DwellEvent.NONE, c.dwellEvent)
        assertFalse(f.snapshot()?.active ?: false)
    }

    @Test
    fun singleOutsideGlitch_doesNotCloseDwell_secondOutsideCloses() {
        val f = GpsJumpFilter()
        f.accept(fix(t0, 0.0))
        assertEquals(DwellEvent.OPENED, f.accept(fix(t0 + 10_000, 5.0)).dwellEvent)

        // 대기 중 1초 만에 300m 밖으로 튀는 엘리베이터 글리치 → 필터가 거부(대기 유지)
        val glitch = f.accept(fix(t0 + 11_000, 300.0))
        assertFalse(glitch.accepted)
        assertTrue(f.snapshot()!!.active)

        // 안쪽 점이 이어지면 대기 계속
        assertEquals(DwellEvent.NONE, f.accept(fix(t0 + 15_000, 8.0)).dwellEvent)
        assertTrue(f.snapshot()!!.active)

        // 현실적으로 가능한 속도(30초에 120m = 4m/s)로 반경 80m 밖으로 한 점 → 아직 유지
        val out1 = f.accept(fix(t0 + 45_000, 120.0))
        assertTrue(out1.accepted)
        assertEquals(DwellEvent.NONE, out1.dwellEvent)
        assertTrue("한 점 밖은 대기를 닫지 않음", f.snapshot()!!.active)

        // 두 번째 연속 밖 → 대기 닫힘. endTs 는 마지막 안쪽 점 시각
        val out2 = f.accept(fix(t0 + 50_000, 130.0))
        assertTrue(out2.accepted)
        assertEquals(DwellEvent.CLOSED, out2.dwellEvent)
        assertFalse(f.snapshot()!!.active)
        val closed = f.lastClosed
        assertNotNull(closed)
        assertEquals(t0, closed!!.startTs)
        assertEquals(t0 + 15_000, closed.endTs)
    }

    @Test
    fun resyncWhileDwelling_closesDwellAtLastInsideTime() {
        val f = GpsJumpFilter()
        f.accept(fix(t0, 0.0))
        assertEquals(DwellEvent.OPENED, f.accept(fix(t0 + 10_000, 3.0)).dwellEvent)

        // 진짜로 300m 밖으로 옮겨간 뒤(같은 자리 3연속) → 재동기화 + 대기 닫힘
        val r1 = f.accept(fix(t0 + 11_000, 300.0))
        assertFalse(r1.accepted)
        assertEquals(DwellEvent.NONE, r1.dwellEvent)
        assertFalse(f.accept(fix(t0 + 12_000, 301.0)).accepted)
        val third = f.accept(fix(t0 + 13_000, 302.0))
        assertTrue(third.accepted)
        assertEquals(GpsJumpFilter.REASON_RESYNC, third.reason)
        assertEquals(DwellEvent.CLOSED, third.dwellEvent)
        assertEquals(t0 + 10_000, f.lastClosed!!.endTs)
    }

    @Test
    fun resetCandidate_clearsDwellButKeepsAnchor() {
        val f = GpsJumpFilter()
        f.accept(fix(t0, 0.0))
        f.accept(fix(t0 + 5000, 2.0))
        assertTrue(f.snapshot()!!.active)
        f.resetCandidate()
        assertNull(f.snapshot())
        // 앵커는 남아 있어 다음 점이 점프로 판정된다
        assertFalse(f.accept(fix(t0 + 6000, 500.0)).accepted)
    }
}
