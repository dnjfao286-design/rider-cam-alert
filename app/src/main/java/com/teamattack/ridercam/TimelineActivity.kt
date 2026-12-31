package com.teamattack.ridercam

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 📅 상세 라이더 타임라인 — 구글 타임라인 업그레이드 버전.
 * 그날의 이동 경로(폴리라인) + 체류(대기) 지점 번호 핀 + 시간순 리스트(이동 → 🛑 대기 → 이동).
 * 모든 기록은 기기 내 로컬 SQLite(rider_timeline.db)에만 저장된다.
 */
class TimelineActivity : Activity() {
    private lateinit var dateLabel: TextView
    private lateinit var summary: TextView
    private lateinit var web: WebView
    private lateinit var listBox: LinearLayout
    private lateinit var prevBtn: Button
    private lateinit var nextBtn: Button

    private var dateKey: String = Timeline.dateKey(System.currentTimeMillis())
    private var mapReady = false
    private var pendingJs: String? = null
    private val stayLabels = ArrayList<String>()

    private val hm = SimpleDateFormat("HH:mm", Locale.KOREA)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.parseColor("#F5F7FA"))

        // ---- 날짜 내비게이션
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.setPadding(dp(8), dp(10), dp(8), dp(4))
        prevBtn = Button(this)
        prevBtn.text = "◀ 이전 날"
        prevBtn.isAllCaps = false
        prevBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        top.addView(prevBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
        dateLabel = TextView(this)
        dateLabel.gravity = Gravity.CENTER
        dateLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        dateLabel.setTypeface(Typeface.DEFAULT_BOLD)
        dateLabel.setTextColor(Color.parseColor("#1A1A1A"))
        top.addView(dateLabel, LinearLayout.LayoutParams(0, dp(44), 1.3f))
        nextBtn = Button(this)
        nextBtn.text = "다음 날 ▶"
        nextBtn.isAllCaps = false
        nextBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        top.addView(nextBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
        val todayBtn = Button(this)
        todayBtn.text = "오늘"
        todayBtn.isAllCaps = false
        todayBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        top.addView(todayBtn, LinearLayout.LayoutParams(0, dp(44), 0.7f))
        root.addView(top)

        // ---- 요약 카드
        summary = TextView(this)
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        summary.setTextColor(Color.parseColor("#0D47A1"))
        summary.setBackgroundColor(Color.parseColor("#E3F2FD"))
        summary.setPadding(dp(14), dp(8), dp(14), dp(8))
        root.addView(summary)

        // ---- 지도
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.setBackgroundColor(Color.parseColor("#EEF0F2"))
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                mapReady = true
                val js = pendingJs
                pendingJs = null
                if (js != null) web.evaluateJavascript(js, null)
            }
        }
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(290)))

        // ---- 아래는 스크롤 영역 (설정 + 시간순 리스트)
        val scroll = ScrollView(this)
        val below = LinearLayout(this)
        below.orientation = LinearLayout.VERTICAL
        below.setPadding(dp(12), dp(8), dp(12), dp(28))

        val onSwitch = Switch(this)
        onSwitch.text = "📅 타임라인 기록 ON/OFF"
        onSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        onSwitch.isChecked = Prefs.timelineOn(this)
        onSwitch.setOnCheckedChangeListener { _, on -> Prefs.setTimelineOn(this, on) }
        below.addView(onSwitch)

        val dwellRow = LinearLayout(this)
        dwellRow.orientation = LinearLayout.HORIZONTAL
        val dwellTitle = TextView(this)
        dwellTitle.text = "최소 대기시간: "
        dwellTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        dwellRow.addView(dwellTitle)
        val rg = RadioGroup(this)
        rg.orientation = RadioGroup.HORIZONTAL
        val curDwell = Prefs.dwellMin(this)
        for (m in intArrayOf(3, 5, 10)) {
            val rb = RadioButton(this)
            rb.id = View.generateViewId()
            rb.text = "${m}분"
            rb.tag = m
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            rb.isChecked = m == curDwell
            rg.addView(rb, RadioGroup.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        rg.setOnCheckedChangeListener { group, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId)
            val v = rb?.tag as? Int ?: return@setOnCheckedChangeListener
            Prefs.setDwellMin(this, v)
            Toast.makeText(this, "최소 대기시간 ${v}분 — 다음 체류부터 적용", Toast.LENGTH_SHORT).show()
        }
        dwellRow.addView(rg)
        below.addView(dwellRow)

        val resetBtn = Button(this)
        resetBtn.text = "🗑 이 날 기록 초기화"
        resetBtn.isAllCaps = false
        resetBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        below.addView(resetBtn)
        resetBtn.setOnClickListener { confirmClear() }

        val listTitle = TextView(this)
        listTitle.text = "🕒 시간순 기록"
        listTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        listTitle.setTypeface(Typeface.DEFAULT_BOLD)
        listTitle.setTextColor(Color.parseColor("#D84315"))
        listTitle.setPadding(0, dp(12), 0, dp(4))
        below.addView(listTitle)

        listBox = LinearLayout(this)
        listBox.orientation = LinearLayout.VERTICAL
        below.addView(listBox)

        scroll.addView(below)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        web.loadUrl("file:///android_asset/timeline.html")

        prevBtn.setOnClickListener { shiftDate(-1) }
        nextBtn.setOnClickListener { shiftDate(1) }
        todayBtn.setOnClickListener {
            dateKey = Timeline.dateKey(System.currentTimeMillis())
            render()
        }
        render()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun shiftDate(delta: Int) {
        try {
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val c = Calendar.getInstance()
            c.time = f.parse(dateKey) ?: Date()
            c.add(Calendar.DAY_OF_MONTH, delta)
            val next = f.format(c.time)
            val today = Timeline.dateKey(System.currentTimeMillis())
            if (next > today) {
                Toast.makeText(this, "오늘 이후는 볼 수 없어요", Toast.LENGTH_SHORT).show()
                return
            }
            dateKey = next
            render()
        } catch (_: Exception) {
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("기록 초기화")
            .setMessage("${dateKey}의 타임라인 기록(이동 경로·대기 지점)을 모두 지울까요?")
            .setNegativeButton("취소", null)
            .setPositiveButton("지우기") { _, _ ->
                Timeline.clearDay(this, dateKey)
                render()
                Toast.makeText(this, "삭제했어요", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    override fun onDestroy() {
        try {
            web.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun render() {
        val today = Timeline.dateKey(System.currentTimeMillis())
        nextBtn.isEnabled = dateKey < today
        nextBtn.alpha = if (dateKey < today) 1f else 0.35f
        dateLabel.text = dateLabelOf(dateKey)

        val pts = Timeline.dayPoints(this, dateKey)
        val stays = Timeline.dayStays(this, dateKey)

        // ---- 요약 계산
        var distM = 0.0
        var driveMs = 0L
        for (i in 1 until pts.size) {
            val a = pts[i - 1]
            val b = pts[i]
            val d = Geo.distance(a.lat, a.lng, b.lat, b.lng)
            val dt = b.ts - a.ts
            if (dt <= 0) continue
            if (d >= 8.0 || (d / (dt / 1000.0)) >= 0.8) {
                distM += d
                if ((d / (dt / 1000.0)) >= 0.8) driveMs += dt
            }
        }
        var dwellMs = 0L
        for (s in stays) dwellMs += (s.endTs - s.startTs)
        val km = distM / 1000.0
        summary.text = String.format(
            Locale.KOREA,
            "📏 총 이동 %.1fkm · 🛵 주행 %s · 🛑 대기 %s (%d회)",
            km, dur(driveMs), dur(dwellMs), stays.size
        )

        // ---- 지도 데이터
        val sb = StringBuilder()
        sb.append("window.setDay([")
        for (i in pts.indices) {
            if (i > 0) sb.append(",")
            sb.append("[").append(fmt6(pts[i].lat)).append(",").append(fmt6(pts[i].lng)).append("]")
        }
        sb.append("],[")
        stayLabels.clear()
        for (i in stays.indices) {
            val s = stays[i]
            val label = "${hm.format(Date(s.startTs))} ~ ${hm.format(Date(s.endTs))} (${((s.endTs - s.startTs) / 60000).coerceAtLeast(1)}분 대기)"
            stayLabels.add(label)
            if (i > 0) sb.append(",")
            sb.append("{\"n\":").append(i + 1).append(",\"lat\":").append(fmt6(s.lat)).append(",\"lng\":").append(fmt6(s.lng))
            sb.append(",\"label\":\"").append(jsEscape(label)).append("\"}")
        }
        sb.append("])")
        val js = sb.toString()
        if (mapReady) web.evaluateJavascript(js, null) else pendingJs = js

        // ---- 시간순 리스트
        listBox.removeAllViews()
        if (pts.isEmpty() && stays.isEmpty()) {
            val empty = TextView(this)
            empty.text = "이 날 기록이 없어요.\n📅 타임라인 기록이 ON이고 알림(▶)이 켜져 있으면 위치가 자동 기록돼요."
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            empty.setTextColor(Color.parseColor("#757575"))
            empty.setPadding(0, dp(8), 0, dp(8))
            listBox.addView(empty)
            return
        }

        // 이동 구간: 체류 시작 전까지의 경로를 '이동' 항목으로 묶는다
        val items = ArrayList<Triple<Long, Long, Int>>() // (startTs, endTs, stayIndex or -1)
        var cursorTs = pts.firstOrNull()?.ts ?: stays.first().startTs
        for (i in stays.indices) {
            val s = stays[i]
            if (s.startTs > cursorTs) items.add(Triple(cursorTs, s.startTs, -1))
            items.add(Triple(s.startTs, s.endTs, i))
            cursorTs = s.endTs
        }
        val lastTs = pts.lastOrNull()?.ts ?: 0L
        if (lastTs > cursorTs) items.add(Triple(cursorTs, lastTs, -1))

        for (it in items) {
            val v = TextView(this)
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            v.setPadding(dp(10), dp(9), dp(10), dp(9))
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(4)
            v.layoutParams = lp
            if (it.third >= 0) {
                val label = stayLabels[it.third]
                v.text = "🛑 ${it.third + 1}번  $label — 탭하면 지도에서 보기"
                v.setTextColor(Color.parseColor("#BF360C"))
                v.setBackgroundColor(Color.parseColor("#FFF3E0"))
                v.setTypeface(Typeface.DEFAULT_BOLD)
                val idx = it.third
                v.setOnClickListener {
                    web.evaluateJavascript("window.focusStay($idx)", null)
                }
            } else {
                // 이동 구간 거리 계산
                var dM = 0.0
                for (k in 1 until pts.size) {
                    if (pts[k].ts >= it.first && pts[k].ts <= it.second) {
                        dM += Geo.distance(pts[k - 1].lat, pts[k - 1].lng, pts[k].lat, pts[k].lng)
                    }
                }
                val mins = ((it.second - it.first) / 60000).coerceAtLeast(1)
                v.text = String.format(Locale.KOREA, "🛵 이동 %s ~ %s · %d분 · %.1fkm", hm.format(Date(it.first)), hm.format(Date(it.second)), mins, dM / 1000.0)
                v.setTextColor(Color.parseColor("#37474F"))
                v.setBackgroundColor(Color.parseColor("#FFFFFF"))
            }
            listBox.addView(v)
        }
    }

    private fun dateLabelOf(key: String): String {
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val d = f.parse(key) ?: return key
            val out = SimpleDateFormat("M월 d일 (E)", Locale.KOREA)
            var s = out.format(d)
            if (key == Timeline.dateKey(System.currentTimeMillis())) s += " · 오늘"
            s
        } catch (_: Exception) {
            key
        }
    }

    private fun dur(ms: Long): String {
        val m = (ms / 60000).roundToInt()
        return if (m >= 60) "${m / 60}시간 ${m % 60}분" else "${m}분"
    }

    private fun fmt6(v: Double): String = String.format(Locale.US, "%.6f", v)

    private fun jsEscape(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
}
