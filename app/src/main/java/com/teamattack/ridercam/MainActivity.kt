package com.teamattack.ridercam

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * v0.3.6 — 라이더허브(RiderHub) 5탭 슈퍼앱 셸.
 *  앱 시작/포그라운드마다 인앱 자동 업데이트 확인(AppUpdater, 2시간 쿨다운) · 타임라인 지도 로드/복귀 레이스 보강
 *  (relayout + fitBounds 재시도 · 다시 시도 버튼 · RH.onAppResume).
 *
 *  하단 네이티브 5탭(장갑 끼고도 누르기 쉽게 높이 64dp):
 *    1) 날씨      → shell.html 날씨 패널 (현재 날씨·어제 비교·KMA 레이더 1시간/3시간·시간별/7일·송파 도로통제)
 *    2) 카메라·지도 → 기존 MapActivity (v0.3.3 카카오맵·공유·수정 그대로 — 지도는 전체 화면으로 넓게)
 *    3) 타임라인   → shell.html 타임라인 패널 (rider_timeline.db, 3분 이상 대기 빨간점, GpsJumpFilter 적용 기록)
 *    4) 정산      → shell.html 정산 초안 패널 (로컬 SettlementStore)
 *    5) 설정      → 기존 SettingsActivity (v0.3.3 통합 설정 전부 그대로)
 *
 *  WebView 는 Kakao 등록 도메인과 같은 https://appassets.androidplatform.net/ 를 기본 URL 로 shell.html 을 올리고,
 *  네트워크(날씨·통제·레이더 API)는 Kotlin(브리지)이 대신 불러 JSON 으로 JS 에 넘긴다(오리진/CORS 문제 없음).
 *  알림 시작/중지·일시중지는 예전 홈의 기능을 헤더 알약으로 유지한다.
 */
class MainActivity : Activity() {

    companion object {
        const val BASE_URL = "https://appassets.androidplatform.net/"
        const val DEFAULT_LAT = 37.493231
        const val DEFAULT_LNG = 127.090016
        const val DEFAULT_LABEL = "송파 삼전동"
        const val VERSION_LABEL = "v0.3.7 (versionCode 16)"

        private const val TAB_WEATHER = 0
        private const val TAB_MAP = 1
        private const val TAB_TIMELINE = 2
        private const val TAB_SETTLEMENT = 3
        private const val TAB_SETTINGS = 4
    }

    private lateinit var web: WebView
    private val navItems = ArrayList<LinearLayout>()
    private val navIcons = ArrayList<TextView>()
    private val navLabels = ArrayList<TextView>()

    private var currentWebTab = "weather" // weather | timeline | settlement
    private var pageReady = false

    @Volatile private var weatherCache: String? = null
    @Volatile private var trafficCache: String? = null
    @Volatile private var radarCache: String? = null
    @Volatile private var weatherBusy = false
    @Volatile private var radarBusy = false

    @Volatile private var locLat = DEFAULT_LAT
    @Volatile private var locLng = DEFAULT_LNG
    @Volatile private var locLabel = DEFAULT_LABEL

    private val reqBase = 101
    private val reqBg = 102

    private val iconSel = Color.parseColor("#F59E0B")
    private val iconOff = Color.parseColor("#7C8AA0")

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        readLastKnownLocation()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.parseColor("#0B1220"))

        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#0B1220"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pageReady = true
                view?.evaluateJavascript("window.RH && window.RH.appReady && window.RH.appReady()", null)
            }
        }
        web.addJavascriptInterface(Bridge(), "Android")
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // 하단 5탭 (장갑 대응 큰 터치 영역)
        val divider = View(this)
        divider.setBackgroundColor(Color.parseColor("#1E2A3D"))
        root.addView(divider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))

        val nav = LinearLayout(this)
        nav.orientation = LinearLayout.HORIZONTAL
        nav.setBackgroundColor(Color.parseColor("#0E1626"))
        nav.setPadding(0, dp(4), 0, dp(6))
        val tabs = arrayOf(
            Triple("☀", "날씨", TAB_WEATHER),
            Triple("📷", "카메라·지도", TAB_MAP),
            Triple("🕒", "타임라인", TAB_TIMELINE),
            Triple("₩", "정산", TAB_SETTLEMENT),
            Triple("⚙", "설정", TAB_SETTINGS)
        )
        for ((icon, label, index) in tabs) {
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.gravity = Gravity.CENTER
            item.isClickable = true
            item.setOnClickListener { onTab(index) }

            val ic = TextView(this)
            ic.text = icon
            ic.gravity = Gravity.CENTER
            ic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            ic.setTypeface(Typeface.DEFAULT_BOLD)
            item.addView(ic, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(28)))

            val lb = TextView(this)
            lb.text = label
            lb.gravity = Gravity.CENTER
            lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            lb.setTypeface(Typeface.DEFAULT_BOLD)
            lb.maxLines = 1
            item.addView(lb, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            nav.addView(item, LinearLayout.LayoutParams(0, dp(58), 1f))
            navItems.add(item)
            navIcons.add(ic)
            navLabels.add(lb)
        }
        root.addView(nav, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        setContentView(root)
        updateNavSelection()

        // shell.html — Kakao SDK 등록 도메인과 같은 https 기준 URL 로 올린다
        val html = assets.open("shell.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        web.loadDataWithBaseURL(BASE_URL, html, "text/html", "UTF-8", null)

        if (Prefs.weatherAlertOn(this)) WeatherScheduler.schedule(this)
    }

    override fun onResume() {
        super.onResume()
        // v0.3.6 — "알 수 없는 앱 설치 허용" 설정에서 돌아오면 받아 둔 업데이트 설치를 이어서 진행
        AppUpdater.resumePendingInstall(this)
        // v0.3.6 — 앱 시작/포그라운드 자동 업데이트 확인(2시간 쿨다운, "나중에" 누른 버전은 당일 무시)
        AppUpdater.autoCheck(this)
        if (pageReady) {
            pushAlertStatus()
            pushSettlement()
            if (currentWebTab == "timeline") {
                // v0.3.6 — 탭 복귀/화면 재개 시 지도 relayout·현재 날짜 재렌더 보장
                js("window.RH && window.RH.onAppResume && window.RH.onAppResume()")
                pushTimeline(currentDate())
            }
        }
    }

    override fun onDestroy() {
        try {
            web.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (currentWebTab != "weather") {
            showWebTab("weather")
        } else {
            super.onBackPressed()
        }
    }

    // ---------------------------------------------------------------- tabs

    private fun onTab(index: Int) {
        when (index) {
            TAB_WEATHER -> showWebTab("weather")
            TAB_MAP -> startActivity(Intent(this, MapActivity::class.java))
            TAB_TIMELINE -> showWebTab("timeline")
            TAB_SETTLEMENT -> showWebTab("settlement")
            TAB_SETTINGS -> startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun showWebTab(tab: String) {
        currentWebTab = tab
        updateNavSelection()
        if (pageReady) {
            js("window.RH && window.RH.showTab('$tab')")
            if (tab == "timeline") pushTimeline(currentDate())
        }
    }

    /** 하단탭 색: 현재 웹 탭만 앰버. 지도·설정은 별도 화면이라 돌아오면 웹 탭 색이 유지된다. */
    private fun updateNavSelection() {
        val selected = when (currentWebTab) {
            "weather" -> TAB_WEATHER
            "timeline" -> TAB_TIMELINE
            "settlement" -> TAB_SETTLEMENT
            else -> TAB_WEATHER
        }
        for (i in navItems.indices) {
            val on = i == selected
            navIcons[i].setTextColor(if (on) iconSel else iconOff)
            navLabels[i].setTextColor(if (on) iconSel else iconOff)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun js(code: String) {
        runOnUiThread {
            if (!isFinishing) {
                try {
                    web.evaluateJavascript(code, null)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun currentDate(): String = Timeline.dateKey(System.currentTimeMillis())

    // ---------------------------------------------------------------- location

    private fun readLastKnownLocation() {
        try {
            if (!hasFineLocation(this)) return
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val g = try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: Exception) { null }
            val n = try { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { null }
            val best = listOfNotNull(g, n).maxByOrNull { it.time } ?: return
            if (System.currentTimeMillis() - best.time > 2 * 3600 * 1000L) return // 2시간 넘은 옛 위치는 기본값 유지
            locLat = best.latitude
            locLng = best.longitude
            locLabel = "현재 위치"
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- data push

    private fun initialJson(): String {
        val root = JSONObject()
        root.put("version", VERSION_LABEL)
        root.put("appName", "라이더허브")
        root.put("subName", "RiderHub")
        root.put("today", currentDate())
        root.put("tab", currentWebTab)

        val loc = JSONObject()
        loc.put("lat", locLat)
        loc.put("lng", locLng)
        loc.put("label", locLabel)
        loc.put("isDefault", locLabel == DEFAULT_LABEL)
        root.put("loc", loc)

        root.put("alert", alertJson())

        val tl = JSONObject()
        tl.put("on", Prefs.timelineOn(this))
        tl.put("dwellMin", Prefs.dwellMin(this))
        tl.put("today", currentDate())
        root.put("timelinePrefs", tl)

        root.put("settlement", JSONArray(settlementJson()))
        root.put("weather", weatherCache?.let { JSONObject(it) } ?: JSONObject.NULL)
        root.put("traffic", trafficCache?.let { JSONObject(it) } ?: JSONObject.NULL)
        root.put("radar", radarCache?.let { JSONObject(it) } ?: JSONObject.NULL)
        root.put("day", JSONObject(timelineJson(currentDate())))
        return root.toString()
    }

    private fun alertJson(): JSONObject {
        val a = JSONObject()
        a.put("running", AlertService.isRunning)
        a.put("paused", Prefs.paused(this))
        a.put("distance", Prefs.distance(this))
        a.put("volume", Prefs.volume(this))
        return a
    }

    private fun settlementJson(): String = SettlementStore.toJson(SettlementStore.all(this))

    private fun timelineJson(date: String): String {
        val o = JSONObject()
        o.put("date", date)
        val pts = Timeline.dayPoints(this, date)
        val pa = JSONArray()
        val tlPts = ArrayList<TlPoint>(pts.size)
        for (p in pts) {
            val a = JSONArray()
            a.put(p.lat)
            a.put(p.lng)
            a.put(p.ts)
            pa.put(a)
            tlPts.add(TlPoint(p.lat, p.lng, p.ts))
        }
        o.put("points", pa)
        val sa = JSONArray()
        val tlStays = ArrayList<TlStay>()
        for (s in Timeline.dayStays(this, date)) {
            val so = JSONObject()
            so.put("start", s.startTs)
            so.put("end", s.endTs)
            so.put("lat", s.lat)
            so.put("lng", s.lng)
            sa.put(so)
            tlStays.add(TlStay(s.startTs, s.endTs, s.lat, s.lng))
        }
        o.put("stays", sa)
        o.put("today", currentDate())

        // v0.3.5 — 타임라인 지도·리스트 공용 구간 목록(이동/대기). red 는 현재 설정된 대기 기준(dwellMin)으로 계산.
        val dwell = Prefs.dwellMin(this)
        o.put("dwellMin", dwell)
        val ia = JSONArray()
        for (it in TimelineMap.buildItems(tlPts, tlStays, dwell)) {
            val io = JSONObject()
            io.put("type", it.type)
            io.put("start", it.start)
            io.put("end", it.end)
            io.put("mins", it.mins)
            io.put("red", it.red)
            io.put("lat", it.lat)
            io.put("lng", it.lng)
            io.put("distM", it.distM)
            io.put("fromLat", it.fromLat)
            io.put("fromLng", it.fromLng)
            io.put("toLat", it.toLat)
            io.put("toLng", it.toLng)
            io.put("p0", it.p0)
            io.put("p1", it.p1)
            ia.put(io)
        }
        o.put("items", ia)
        return o.toString()
    }

    private fun pushAlertStatus() = js("window.RH && window.RH.onAlertStatus(${alertJson()})")
    private fun pushSettlement() = js("window.RH && window.RH.onSettlement(${settlementJson()})")
    private fun pushTimeline(date: String) = js("window.RH && window.RH.onTimeline(${timelineJson(date)})")
    private fun pushLocation() {
        val loc = JSONObject()
        loc.put("lat", locLat); loc.put("lng", locLng); loc.put("label", locLabel); loc.put("isDefault", locLabel == DEFAULT_LABEL)
        js("window.RH && window.RH.onLocation($loc)")
    }

    private fun refreshWeatherAsync() {
        if (weatherBusy) return
        weatherBusy = true
        val lat = locLat
        val lon = locLng
        Thread {
            try {
                val w = WeatherApi.getWeatherAt(lat, lon)
                val t = WeatherApi.getTraffic()
                if (w != null) weatherCache = w.toString()
                if (t != null) trafficCache = t.toString()
                if (w != null) js("window.RH && window.RH.onWeather(${w})")
                if (t != null) js("window.RH && window.RH.onTraffic($t)")
            } catch (_: Exception) {
            } finally {
                weatherBusy = false
            }
        }.start()
    }

    private fun refreshRadarAsync() {
        if (radarBusy) return
        radarBusy = true
        val lat = locLat
        val lon = locLng
        Thread {
            try {
                val r = RadarApi.fetch(lat, lon)
                radarCache = r.toString()
                js("window.RH && window.RH.onRadar($r)")
            } catch (_: Exception) {
            } finally {
                radarBusy = false
            }
        }.start()
    }

    // ---------------------------------------------------------------- alert service

    private fun toggleAlert() {
        if (AlertService.isRunning) {
            startService(Intent(this, AlertService::class.java).setAction(AlertService.ACTION_STOP))
            Prefs.setRunning(this, false)
            Prefs.setPaused(this, false)
            runOnUiThread { web.postDelayed({ pushAlertStatus() }, 400) ; updateNavSelection() }
            return
        }
        if (!hasFineLocation(this)) {
            requestAllPermissions()
            Toast.makeText(this, "위치 권한을 먼저 허용해 주세요", Toast.LENGTH_SHORT).show()
            return
        }
        Prefs.setRunning(this, true)
        Prefs.setPaused(this, false)
        val i = Intent(this, AlertService::class.java).setAction(AlertService.ACTION_START)
        startForegroundService(i)
        runOnUiThread { web.postDelayed({ pushAlertStatus() }, 600) }
    }

    private fun pauseResumeAlert() {
        if (!AlertService.isRunning) return
        val nowPaused = Prefs.paused(this)
        if (nowPaused) {
            Prefs.setPaused(this, false)
            startService(Intent(this, AlertService::class.java).setAction(AlertService.ACTION_RESUME))
        } else {
            Prefs.setPaused(this, true)
            startService(Intent(this, AlertService::class.java).setAction(AlertService.ACTION_PAUSE))
        }
        runOnUiThread { web.postDelayed({ pushAlertStatus() }, 300) }
    }

    // ---------------------------------------------------------------- JS bridge

    inner class Bridge {
        @JavascriptInterface
        fun initial(): String = initialJson()

        @JavascriptInterface
        fun ready() {
            pageReady = true
            js("window.RH && window.RH.onAlertStatus(${alertJson()})")
        }

        @JavascriptInterface
        fun refreshWeather() = refreshWeatherAsync()

        @JavascriptInterface
        fun refreshRadar() = refreshRadarAsync()

        @JavascriptInterface
        fun refreshLocation() {
            readLastKnownLocation()
            pushLocation()
            refreshWeatherAsync()
            refreshRadarAsync()
        }

        @JavascriptInterface
        fun timeline(date: String): String = timelineJson(date)

        @JavascriptInterface
        fun refreshTimeline(date: String) = pushTimeline(date)

        @JavascriptInterface
        fun toggleAlert() = runOnUiThread { this@MainActivity.toggleAlert() }

        @JavascriptInterface
        fun pauseResumeAlert() = runOnUiThread { this@MainActivity.pauseResumeAlert() }

        @JavascriptInterface
        fun openMap() = runOnUiThread { startActivity(Intent(this@MainActivity, MapActivity::class.java)) }

        @JavascriptInterface
        fun openSettings() = runOnUiThread { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }

        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "주소를 열 수 없어요", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun addSettlement(json: String): String {
            try {
                val o = JSONObject(json)
                SettlementStore.add(
                    this@MainActivity,
                    o.optString("date", currentDate()),
                    o.optString("platform", "기타"),
                    o.optInt("count", 0),
                    o.optInt("amount", 0),
                    o.optString("memo", ""),
                    o.optBoolean("done", true)
                )
            } catch (_: Exception) {
            }
            return settlementJson()
        }

        @JavascriptInterface
        fun deleteSettlement(id: String): String {
            SettlementStore.delete(this@MainActivity, id)
            return settlementJson()
        }

        @JavascriptInterface
        fun setTimelineOn(on: Boolean) {
            Prefs.setTimelineOn(this@MainActivity, on)
        }

        @JavascriptInterface
        fun setDwellMin(min: Int) {
            Prefs.setDwellMin(this@MainActivity, min.coerceIn(1, 60))
        }

        @JavascriptInterface
        fun toast(msg: String) {
            runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    // ---------------------------------------------------------------- permissions (알림 시작에 필요한 위치·알림 권한)

    private fun requestAllPermissions() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isNotEmpty()) {
            requestPermissions(need.toTypedArray(), reqBase)
        } else {
            requestBackgroundIfNeeded()
        }
    }

    private fun requestBackgroundIfNeeded() {
        if (Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), reqBg)
        } else {
            Toast.makeText(this, "권한 모두 허용됨 ✓", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqBase) {
            if (hasFineLocation(this)) requestBackgroundIfNeeded()
        } else if (requestCode == reqBg) {
            if (checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "위치 '항상 허용' 완료 ✓", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "설정 → 권한 → 위치에서 '항상 허용'을 골라주세요", Toast.LENGTH_LONG).show()
            }
        }
    }
}
