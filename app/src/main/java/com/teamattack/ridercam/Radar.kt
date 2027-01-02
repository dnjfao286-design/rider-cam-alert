package com.teamattack.ridercam

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * v0.3.4 — 기상청 날씨누리(wgis-nuri) 합성 강수 레이더 프레임 목록.
 *
 * 기존 "생각대로 날씨·정보" PWA 가 쓰던 기상청 레이더 지도(wgis-nuri map.html)와 같은 원본 API 를 쓴다:
 *   GET https://www.weather.go.kr/wgis-nuri/radar?type=radar&date=  → { urls:[레이더 합성영상 PNG 12장(10분 간격)], dates:[...] }
 *   - urls 의 각 주소는 tm=YYYYMMDDHHMM(KST) 파라미터를 가진 기상청 레이더 합성 이미지(전국 범위, 투명 PNG)다.
 *   - API 는 최근 2시간(12장)만 준다. "3시간" 은 같은 이미지 주소의 tm 만 10분씩 앞으로 당겨 6장을 더 만들어
 *     최근 3시간(18장)을 만든다(기상청 이미지 서버는 과거 tm 도 그대로 내려준다 — 실측 확인).
 *   - "1시간" = 최근 6장(60분), "3시간" = 최근 18장(180분).
 *
 * 좌표 → 레이더 이미지 픽셀 매핑(자르기·내 위치 표시)은 shell.html 의 LCC 투영(기상청 wgis-nuri 와 동일
 * EPSG:980201, +proj=lcc lat_1=30 lat_2=60 lon_0=126, extent [-440000, 3797382.72, 584000, 4821382.72])으로 계산한다.
 */
object RadarApi {
    private const val LIST_URL = "https://www.weather.go.kr/wgis-nuri/radar?type=radar&date="
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
    private const val IMG_SIZE = 1453 // 기상청 레이더 이미지 해상도(위치 자를 때 충분히 선명 · 장당 약 45KB)

    private val tmRe = Regex("tm=(\\d{12})")
    private val sizeRe = Regex("size=\\d+")

    fun fetch(lat: Double, lon: Double): JSONObject {
        val out = JSONObject()
        try {
            val body = httpGet(LIST_URL)
            val arr = JSONObject(body)
            val urls = arr.optJSONArray("urls") ?: JSONArray()

            val base = ArrayList<String>()
            for (i in 0 until urls.length()) {
                val u = urls.optString(i)
                if (u.startsWith("http") && tmRe.containsMatchIn(u)) base.add(resize(u))
            }
            if (base.size < 2) {
                out.put("ok", false)
                out.put("reason", "empty_frames")
                return out
            }

            val (frames1h, frames3h) = buildFrameLists(base)
            out.put("ok", true)
            out.put("lat", lat)
            out.put("lon", lon)
            out.put("frames1h", toArr(frames1h))
            out.put("frames3h", toArr(frames3h))
            out.put("latestLabel", frames1h.last().second)
            out.put("count1h", frames1h.size)
            out.put("count3h", frames3h.size)
            out.put("source", "기상청 날씨누리 합성 레이더")
            out.put("fetchedAt", SimpleDateFormat("HH:mm", Locale.KOREA).format(Date()))
            out.put("sourceUrl", wgisUrl(lat, lon))
        } catch (e: Exception) {
            out.put("ok", false)
            out.put("reason", e.javaClass.simpleName)
            out.put("sourceUrl", wgisUrl(lat, lon))
        }
        return out
    }

    /** "생각대로 날씨·정보" PWA 에서 쓰던 기상청 wgis-nuri 레이더 지도 주소(경도,위도 순서). */
    fun wgisUrl(lat: Double, lon: Double): String {
        val ll = String.format(Locale.US, "%.6f,%.6f", lon, lat)
        return "https://www.weather.go.kr/wgis-nuri/html/map.html?_1st=simple&_2nd=simple-pop&location=$ll&center=$ll&zoom=8.5&fold=on"
    }

    /**
     * 기상청 API 가 준 레이더 이미지 주소 목록(오래된 것 → 최신, 보통 12장 = 2시간)에서
     * 1시간(최근 6장) / 3시간(최근 12장 + 10분 간격으로 6장 앞으로 더 만든 18장) 목록을 만든다. (순수 함수 — 단위 테스트 대상)
     */
    fun buildFrameLists(baseUrls: List<String>, olderCount: Int = 6): Pair<List<Pair<String, String>>, List<Pair<String, String>>> {
        val frames = ArrayList<Pair<String, String>>()
        for (u in baseUrls) frames.add(u to tmLabel(tmOf(u)))
        if (frames.isEmpty()) return emptyList<Pair<String, String>>() to emptyList<Pair<String, String>>()

        val older = ArrayList<Pair<String, String>>()
        val firstTm = tmOf(baseUrls[0])
        for (k in olderCount downTo 1) {
            val t = shiftTm(firstTm, -10L * k)
            if (t != null) older.add(replaceTm(baseUrls[0], t) to tmLabel(t))
        }
        val all3h = older + frames
        return frames.takeLast(6) to all3h.takeLast(18)
    }

    private fun toArr(list: List<Pair<String, String>>): JSONArray {
        val a = JSONArray()
        for ((u, label) in list) {
            val o = JSONObject()
            o.put("url", u)
            o.put("label", label)
            a.put(o)
        }
        return a
    }

    private fun resize(u: String): String = u.replace(sizeRe, "size=$IMG_SIZE")

    fun tmOf(u: String): String = tmRe.find(u)?.groupValues?.get(1) ?: ""

    /** tm=202701021350 → "13:50" (KST 벽시계 그대로) */
    fun tmLabel(tm: String): String = if (tm.length == 12) tm.substring(8, 10) + ":" + tm.substring(10, 12) else ""

    fun shiftTm(tm: String, deltaMin: Long): String? {
        if (tm.length != 12) return null
        return try {
            val f = SimpleDateFormat("yyyyMMddHHmm", Locale.US)
            f.timeZone = TimeZone.getTimeZone("UTC") // KST 벽시계 문자열을 그대로 더하고 빼기만 한다
            val d = f.parse(tm) ?: return null
            val c = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            c.time = d
            c.add(java.util.Calendar.MINUTE, deltaMin.toInt())
            f.format(c.time)
        } catch (_: Exception) {
            null
        }
    }

    private fun replaceTm(u: String, tm: String): String = u.replace(tmRe, "tm=$tm")

    private fun httpGet(url: String): String {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection)
            conn.connectTimeout = 12000
            conn.readTimeout = 15000
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Referer", "https://www.weather.go.kr/wgis-nuri/html/map.html")
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }
}
