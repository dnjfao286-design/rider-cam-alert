package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.3.4 — 기상청 레이더 프레임(1시간/3시간) 목록 만들기 단위 테스트 (순수 JVM). */
class RadarTest {

    private fun url(tm: String) =
        "https://www.weather.go.kr/w/cgi-bin/rdr_new/nph-vs_rdr_sfc_pty_img?tm=$tm&cmp=SFC&obs=RNSN2&qcd=PTY&acc=&aws=1&map=HR&color=C4&legend=1&size=1453&zoom_level=0"

    /** 기상청 API 가 주는 최근 2시간(12장, 10분 간격) — 2027-01-02 12:00~13:50 KST */
    private fun api12(): List<String> {
        val out = ArrayList<String>()
        var h = 12
        var m = 0
        repeat(12) {
            out.add(url("20270102%02d%02d".format(h, m)))
            m += 10
            if (m == 60) { m = 0; h += 1 }
        }
        return out
    }

    @Test
    fun tmOf_andLabel() {
        val u = url("202701021350")
        assertEquals("202701021350", RadarApi.tmOf(u))
        assertEquals("13:50", RadarApi.tmLabel("202701021350"))
        assertEquals("", RadarApi.tmOf("https://x/no-tm-here"))
        assertEquals("", RadarApi.tmLabel("bad"))
    }

    @Test
    fun shiftTm_moves10MinSteps_andCrossesHourAndDay() {
        assertEquals("202701021340", RadarApi.shiftTm("202701021350", -10))
        assertEquals("202701021250", RadarApi.shiftTm("202701021350", -60))
        assertEquals("202701012350", RadarApi.shiftTm("202701020010", -20))
        assertEquals("202701021400", RadarApi.shiftTm("202701021350", 10))
        assertNull(RadarApi.shiftTm("bad", -10))
    }

    @Test
    fun buildFrameLists_1hHas6Frames_3hHas18Frames_10MinApart() {
        val (f1, f3) = RadarApi.buildFrameLists(api12())
        assertEquals(6, f1.size)
        assertEquals(18, f3.size)

        // 1시간 = 최근 1시간: 13:00 ~ 13:50
        assertEquals("13:00", f1.first().second)
        assertEquals("13:50", f1.last().second)
        assertEquals(6, f1.map { it.second }.toSet().size)

        // 3시간 = 11:00 ~ 13:50, 18장 모두 10분 간격으로 서로 다르다
        assertEquals("11:00", f3.first().second)
        assertEquals("13:50", f3.last().second)
        assertEquals(18, f3.map { it.second }.toSet().size)
        val mins = f3.map { it.second.substring(0, 2).toInt() * 60 + it.second.substring(3, 5).toInt() }
        for (i in 1 until mins.size) assertEquals("10분 간격", 10, mins[i] - mins[i - 1])
    }

    @Test
    fun buildFrameLists_olderUrlsRewriteOnlyTmParam() {
        val (_, f3) = RadarApi.buildFrameLists(api12())
        val oldest = f3.first().first
        assertTrue(oldest.contains("tm=202701021100"))
        assertTrue(oldest.contains("size=1453"))
        assertTrue(oldest.contains("obs=RNSN2"))
        // 기존 12장은 그대로 뒤에 붙는다
        val newest = f3.last().first
        assertTrue(newest.contains("tm=202701021350"))
    }

    @Test
    fun wgisUrl_matchesSongpaWeatherPwaFormat() {
        val u = RadarApi.wgisUrl(37.493231, 127.090016)
        assertTrue(u.startsWith("https://www.weather.go.kr/wgis-nuri/html/map.html?_1st=simple&_2nd=simple-pop&location=127.090016,37.493231"))
        assertTrue(u.contains("center=127.090016,37.493231"))
        assertTrue(u.contains("zoom=8.5"))
        assertTrue(u.contains("fold=on"))
    }
}
