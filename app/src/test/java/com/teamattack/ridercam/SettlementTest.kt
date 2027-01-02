package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** v0.3.4 — 정산 초안 합계 계산 단위 테스트 (순수 JVM). */
class SettlementTest {
    private val today = "2027-01-02"

    private fun e(date: String, amount: Int, done: Boolean = true, platform: String = "쿠팡이츠", id: String = date + amount) =
        SettlementEntry(id, date, platform, 10, amount, "", done, 0L)

    @Test
    fun todayTotals_splitsDoneAndPending() {
        val list = listOf(
            e(today, 124_500, done = true, id = "a"),
            e(today, 35_000, done = false, platform = "배민", id = "b"),
            e("2027-01-01", 99_000, done = true, id = "c"),      // 어제
            e(today, 3_500, done = false, platform = "기타", id = "d")
        )
        val (done, pending) = SettlementMath.todayTotals(list, today)
        assertEquals(124_500, done)
        assertEquals(38_500, pending)
    }

    @Test
    fun todayTotals_emptyIsZero() {
        assertEquals(0 to 0, SettlementMath.todayTotals(emptyList(), today))
    }

    @Test
    fun weekTotals_last7DaysAscending_withZerosFilled() {
        val list = listOf(
            e("2026-12-27", 10_000, id = "1"),   // 7일 전(포함)
            e("2026-12-26", 999_999, id = "2"),  // 8일 전(제외)
            e("2026-12-30", 50_000, id = "3"),
            e("2026-12-30", 15_000, done = false, id = "4"), // 같은 날 합산(완료·대기 모두 합계에 포함)
            e("2027-01-02", 124_500, id = "5")
        )
        val w = SettlementMath.weekTotals(list, today)
        assertEquals(7, w.size)
        assertEquals("2026-12-27", w[0].first)
        assertEquals("2027-01-02", w[6].first)
        assertEquals(10_000, w[0].second)
        assertEquals(0, w[1].second)       // 12-28
        assertEquals(0, w[2].second)       // 12-29
        assertEquals(65_000, w[3].second)  // 12-30
        assertEquals(0, w[4].second)       // 12-31
        assertEquals(0, w[5].second)       // 01-01
        assertEquals(124_500, w[6].second) // 01-02
        // 날짜 중복 없음
        assertEquals(7, w.map { it.first }.toSet().size)
    }

    @Test
    fun weekTotals_spansYearBoundary() {
        val w = SettlementMath.weekTotals(emptyList(), "2027-01-01")
        assertEquals("2026-12-26", w.first().first)
        assertEquals("2027-01-01", w.last().first)
        assertEquals(7, w.size)
    }

    @Test
    fun formatWon_andParseDate() {
        assertEquals("124,500원", SettlementMath.formatWon(124_500))
        assertEquals("0원", SettlementMath.formatWon(0))
        assertNull(SettlementMath.parseDate("not-a-date"))
    }
}
