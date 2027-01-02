package com.teamattack.ridercam

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * v0.3.4 초안 — 라이더허브 "정산" 탭 로컬 저장소 (SharedPreferences JSON).
 * 쿠팡이츠 / 배민 / 배달대행 / 기타 플랫폼별 건수·금액을 기기에만 저장한다.
 */
data class SettlementEntry(
    val id: String,
    val date: String,      // yyyy-MM-dd
    val platform: String,  // 쿠팡이츠 / 배민 / 배달대행 / 기타
    val count: Int,        // 건수
    val amount: Int,       // 금액(원)
    val memo: String,
    val done: Boolean,     // 완료(true) / 대기(false)
    val createdTs: Long
)

/** 정산 합계 계산 (순수 함수 — JVM 단위 테스트 대상). */
object SettlementMath {
    private val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    fun parseDate(key: String): Date? = try {
        fmt.parse(key)
    } catch (_: Exception) {
        null
    }

    /** 오늘 합계: (완료 금액, 대기 금액) */
    fun todayTotals(entries: List<SettlementEntry>, today: String): Pair<Int, Int> {
        var done = 0
        var pending = 0
        for (e in entries) {
            if (e.date != today) continue
            if (e.done) done += e.amount else pending += e.amount
        }
        return done to pending
    }

    /** 최근 7일(오늘 포함) 일별 합계 — 날짜 오름차순. 항목 없는 날은 0. */
    fun weekTotals(entries: List<SettlementEntry>, today: String): List<Pair<String, Int>> {
        val base = parseDate(today) ?: return emptyList()
        val c = Calendar.getInstance()
        c.time = base
        val keys = ArrayList<String>()
        for (i in 6 downTo 0) {
            val cc = Calendar.getInstance()
            cc.time = base
            cc.add(Calendar.DAY_OF_MONTH, -i)
            keys.add(fmt.format(cc.time))
        }
        val sums = HashMap<String, Int>()
        for (e in entries) sums[e.date] = (sums[e.date] ?: 0) + e.amount
        return keys.map { it to (sums[it] ?: 0) }
    }

    fun formatWon(v: Int): String = String.format(Locale.KOREA, "%,d원", v)
}

object SettlementStore {
    private const val PREFS = "riderhub_settlement"
    private const val KEY = "entries"

    private fun sp(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(c: Context): List<SettlementEntry> = fromJson(sp(c).getString(KEY, "[]") ?: "[]")

    fun add(c: Context, date: String, platform: String, count: Int, amount: Int, memo: String, done: Boolean): SettlementEntry {
        val e = SettlementEntry(
            id = UUID.randomUUID().toString(),
            date = date,
            platform = platform,
            count = count.coerceAtLeast(0),
            amount = amount.coerceAtLeast(0),
            memo = memo.take(120),
            done = done,
            createdTs = System.currentTimeMillis()
        )
        val list = all(c).toMutableList()
        list.add(0, e)
        save(c, list)
        return e
    }

    fun delete(c: Context, id: String): Boolean {
        val list = all(c).toMutableList()
        val removed = list.removeAll { it.id == id }
        if (removed) save(c, list)
        return removed
    }

    private fun save(c: Context, list: List<SettlementEntry>) {
        sp(c).edit().putString(KEY, toJson(list)).apply()
    }

    fun toJson(list: List<SettlementEntry>): String {
        val arr = JSONArray()
        for (e in list) arr.put(toObj(e))
        return arr.toString()
    }

    fun toObj(e: SettlementEntry): JSONObject {
        val o = JSONObject()
        o.put("id", e.id)
        o.put("date", e.date)
        o.put("platform", e.platform)
        o.put("count", e.count)
        o.put("amount", e.amount)
        o.put("memo", e.memo)
        o.put("done", e.done)
        o.put("createdTs", e.createdTs)
        return o
    }

    fun fromJson(s: String): List<SettlementEntry> {
        val out = ArrayList<SettlementEntry>()
        try {
            val arr = JSONArray(s)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    SettlementEntry(
                        id = o.optString("id"),
                        date = o.optString("date"),
                        platform = o.optString("platform", "기타"),
                        count = o.optInt("count", 0),
                        amount = o.optInt("amount", 0),
                        memo = o.optString("memo", ""),
                        done = o.optBoolean("done", true),
                        createdTs = o.optLong("createdTs", 0L)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }
}
