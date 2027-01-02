package com.teamattack.ridercam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v0.3.0 — 지도 엔진을 Leaflet/OpenStreetMap → Kakao Maps JavaScript SDK v2 로 전환.
 * v0.3.3 — 내장 대체 키(replaces_builtin_key): 내장 카메라를 수정해 공유로 등록하면 그 내장 카메라 키(BuiltinKey)를
 *   함께 저장하고, 그 뒤로는 그 내장 카메라는 거리와 무관하게 숨는다(공유 삭제 시 자동 복귀).
 *   위치 수정은 기준(원래) 위치에서 최대 100m까지만 이동 가능(지도 선택기 점선 원 + 드래그·탭·5m 버튼 클램프 + Kotlin 재검증).
 *  - Kakao JS SDK 는 등록된 도메인 Origin/Referer 를 확인하므로 file:///android_asset 대신
 *    loadDataWithBaseURL("https://appassets.androidplatform.net/", …) 로 map.html 을 올린다
 *    (등록 도메인: appassets.androidplatform.net · dnjfao286-design.github.io · localhost).
 *  - JavaScript App Key 는 도메인 제한이 걸린 공개 클라이언트 키다(비밀키 아님).
 *  - v0.2.6 — 지도에서 내장 후면 카메라를 바로 위치·방향 수정(공유 등록): 내장 카메라 팝업의 [✏ 위치·방향 수정 (공유 등록)]
 *  - 내장 후면 카메라 팝업 버튼 → 그 카메라 좌표에서 기존 2단계 선택기(mode=add, 공유 후면 등록, 위치 메모=깔끔한 라벨 자동 입력).
 *  - 저장 후 그 자리(먼 카메라)에 머물도록 endPicker(true) + focusSaved(lat,lng) — 자동 추적은 ◎ FAB 를 누를 때만 재개.
 * v0.2.5 — 내비게이션처럼 따라오는 실시간 후면 단속카메라 지도 (전체 화면 WebView + 미니멀 플로팅 오버레이).
 *  - 후면 전용: 지도에는 후면 내장 카메라(rear == 1, 공유 후면 카메라 45m 내 억제)와 활성 공유 후면 카메라만 표시.
 *  - 지도 열면 자동 추적(followMe) ON · 카카오 레벨 3(Leaflet 줌 17 = 교차로가 또렷한 거리 단위): MapActivity 가 LocationManager 로 1초/2m 간격 위치를 받아
 *    window.updateMyLocation(lat, lng, headingDeg, accuracyM) 로 전달 → 파란 점 + 펄스 헤일로 + 방향 화살표가 부드럽게 따라온다.
 *  - 지도를 직접 드래그하면 추적 일시정지, 오른쪽 아래 ◎ FAB 를 누르면 즉시 내 위치로 복귀·추적 재개.
 *  - 플로팅 오버레이(map.html): 상단 뒤로/제목 pill, 오른쪽 아래 ⚙ 설정 · ＋ 카메라 추가 · ◎ 내 위치 추적.
 *  - v0.2.4 의 2단계 위치·방향 선택기(추가·수정 공용)와 핀 팝업(✏ 수정 · 🗑 삭제)은 그대로 유지(선택 중에는 추적 일시정지).
 *  - v0.2.3 공유 카메라 우선(45m) · 34px 방향 화살표 핀 · 30초 자동 새로고침 유지.
 *  v0.3.6 — 🚨 제보 빠른 시트(map.html): 사고·위험 제보(핀 선택기→메모→지도 핀) · 후면카메라 제보(핀 선택기→방향→바로 rider_cam_shared 업로드)
 *           · 내장 카메라 수정 안내. 핀 선택기·제보 팝업은 위도·경도 대신 카카오 역지오코딩 주소를 보여 준다.
 *           지도 SDK 로드 실패/지연 재시도·[다시 시도] 버튼·relayout 보강(간헐적 빈 지도 대응).
 */
class MapActivity : Activity() {

    companion object {
        /** v0.2.3 — 지도 화면이 보이는 동안의 공유 카메라 자동 새로고침 주기(30초). */
        private const val SHARED_REFRESH_INTERVAL_MS = 30_000L
        /** v0.2.5 — 내 위치 추적 위치 재조회: 마지막 조회 지점에서 이만큼 이동하면 주변 카메라를 다시 불러온다. */
        private const val REFETCH_MOVE_M = 1500.0
        private const val REFETCH_MIN_INTERVAL_MS = 10_000L
        private const val REQ_LOC = 201
        /** v0.2.6 — 이보다 먼 곳(또는 내장 카메라 수정)을 저장하면 자동 추적을 재개하지 않고 그 자리에 머문다(◎ FAB 로 복귀). */
        private const val KEEP_FOLLOW_PAUSED_AFTER_SAVE_M = 100.0
        /** v0.3.0 — Kakao JS SDK 에 등록된 WebView 기본 URL(Origin/Referer). 지도 문서는 이 주소로 loadDataWithBaseURL 된다. */
        private const val MAP_BASE_URL = "https://appassets.androidplatform.net/"
        /** v0.3.6 — 설정 화면의 [📍 후면카메라 제보]처럼 지도 핀 선택기를 바로 여는 요청. */
        const val EXTRA_START_REPORT = "start_report_picker"
    }

    private lateinit var web: WebView
    private var pageLoaded = false
    private var pendingStartReport = false
    @Volatile private var pickerActive = false

    private var repairOn = false
    @Volatile private var repairSeq = 0
    private val repairLock = Any()
    private var builtinRepair: List<RepairShop>? = null

    // v0.2.5 — 내 위치 실시간 추적
    @Volatile private var lastMapFix: Location? = null
    private var locUpdatesOn = false
    private var askedLocPermission = false
    private var pendingMeJs: String? = null

    // v0.2.5 — 이동 시 주변 카메라 자동 재조회용 마지막 조회 중심
    private var lastFeedLat: Double? = null
    private var lastFeedLon: Double? = null
    private var lastFeedAt = 0L

    // v0.2.3 — 지도 화면이 열려 있는 동안 30초마다 공유 카메라 자동 새로고침(백그라운드에서는 멈춤)
    private val sharedRefreshHandler = Handler(Looper.getMainLooper())
    private val sharedRefreshRunnable = object : Runnable {
        override fun run() {
            try {
                if (!isFinishing) syncShared(force = false, showFailToast = false)
            } catch (_: Exception) {
            }
            sharedRefreshHandler.postDelayed(this, SHARED_REFRESH_INTERVAL_MS)
        }
    }

    private data class RepairShop(
        val lat: Double,
        val lon: Double,
        val name: String,
        val phone: String,
        val addr: String,
        val cat: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repairOn = Prefs.repairOn(this)
        pendingStartReport = intent?.getBooleanExtra(EXTRA_START_REPORT, false) == true

        // v0.3.0 — Kakao Maps JS SDK v2 는 등록된 JS SDK 도메인을 Origin/Referer 로 확인한다.
        // file:///android_asset/map.html 로 열면 Referer 가 없어 타일·SDK 가 401 로 막히므로,
        // 등록 도메인(https://appassets.androidplatform.net/)을 기본 URL 로 하여 문서를 올린다.
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        web.setBackgroundColor(Color.parseColor("#EEF0F2"))
        web.addJavascriptInterface(RepairBridge(), "AndroidRepair")
        web.addJavascriptInterface(SharedBridge(), "AndroidShared")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (repairOn) web.evaluateJavascript("window.setRepairEnabled(true)", null)
                pageLoaded = true
                feedCameras()
                syncShared(force = false, showFailToast = false)
                // v0.2.5 — 페이지가 준비되기 전에 받아 둔 내 위치가 있으면 바로 반영
                pendingMeJs?.let { js ->
                    web.evaluateJavascript(js, null)
                }
                // v0.3.6 — 사고·위험 제보 핀도 바로 올린다
                web.evaluateJavascript(hazardsJs(), null)
                // v0.3.6 — 설정 [후면카메라 제보] 등에서 바로 핀 선택기를 연다
                if (pendingStartReport) {
                    pendingStartReport = false
                    val here = currentLocation()
                    openAddPicker(here?.first, here?.second)
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return openExternal(url)
            }
        }

        setContentView(web)
        // v0.3.0 — assets/map.html 을 UTF-8 문자열로 읽어 등록 도메인(https)을 기준 URL 로 올린다.
        val mapHtml = assets.open("map.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        web.loadDataWithBaseURL(MAP_BASE_URL, mapHtml, "text/html", "UTF-8", null)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onResume() {
        super.onResume()
        // v0.2.3 — 화면이 보이기 시작하면 30초 주기 공유 카메라 자동 새로고침 시작
        sharedRefreshHandler.removeCallbacks(sharedRefreshRunnable)
        sharedRefreshHandler.postDelayed(sharedRefreshRunnable, SHARED_REFRESH_INTERVAL_MS)

        // v0.2.5 — 설정 화면에서 🔧 수리점 레이어를 바꿨으면 지도에 바로 반영
        val prefRepair = Prefs.repairOn(this)
        if (prefRepair != repairOn) {
            repairOn = prefRepair
            if (pageLoaded) {
                web.evaluateJavascript("window.setRepairEnabled($repairOn)", null)
                if (repairOn) {
                    val here = currentLocation()
                    val qLat = here?.first ?: 37.5048
                    val qLon = here?.second ?: 127.0901
                    fetchRepair(qLat, qLon, here?.first, here?.second)
                } else {
                    repairSeq++
                }
            }
        }
        if (pageLoaded) {
            pushHazardsToMap()
            pushSharedToMap()
            syncShared(force = false, showFailToast = false)
        }

        // v0.2.5 — 화면이 보이면 내 위치 실시간 추적 시작 (onPause 에서 해제)
        if (!hasAnyLocationPermission()) {
            if (!askedLocPermission) {
                askedLocPermission = true
                requestLocationPermission()
            }
        } else {
            startLocationUpdates()
            seedMapLocation()
        }
    }

    override fun onPause() {
        // v0.2.3 — 화면을 벗어나면 자동 새로고침 중지(배터리·데이터 절약)
        sharedRefreshHandler.removeCallbacks(sharedRefreshRunnable)
        // v0.2.5 — 화면을 벗어나면 내 위치 추적 위치 수신도 멈춘다(배터리 절약)
        stopLocationUpdates()
        super.onPause()
    }

    /** v0.2.4 — 지도 선택기(1·2단계)가 켜져 있으면 뒤로가기로 선택기만 닫고, 아니면 지도 화면을 닫는다. */
    override fun onBackPressed() {
        if (pickerActive) {
            web.evaluateJavascript("window.cancelPicker()", null)
            pickerActive = false
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        sharedRefreshHandler.removeCallbacks(sharedRefreshRunnable)
        stopLocationUpdates()
        try {
            web.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    // ── v0.2.5: 내 위치 실시간 추적 ──

    private fun hasAnyLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestLocationPermission() {
        requestPermissions(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            REQ_LOC
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOC) {
            if (hasAnyLocationPermission()) {
                startLocationUpdates()
                seedMapLocation()
            } else {
                Toast.makeText(this, "위치 권한이 없어 내 위치 추적을 켤 수 없어요. ⚙ 설정에서 권한을 허용해 주세요", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val locListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onMapFix(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
        }

        override fun onProviderEnabled(provider: String) {
        }

        override fun onProviderDisabled(provider: String) {
        }
    }

    private fun startLocationUpdates() {
        if (locUpdatesOn || !hasAnyLocationPermission()) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var any = false
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, 1000L, 2f, locListener, Looper.getMainLooper()
                )
                any = true
            }
        } catch (_: Exception) {
        }
        try {
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, 2000L, 2f, locListener, Looper.getMainLooper()
                )
                any = true
            }
        } catch (_: Exception) {
        }
        locUpdatesOn = any
    }

    private fun stopLocationUpdates() {
        if (!locUpdatesOn) return
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.removeUpdates(locListener)
        } catch (_: Exception) {
        }
        locUpdatesOn = false
    }

    /** v0.2.5 — 지도가 열리자마자 마지막으로 알려진 위치(또는 서비스의 마지막 fix)로 파란 점을 먼저 띄운다. */
    private fun seedMapLocation() {
        val candidates = ArrayList<Location>()
        lastMapFix?.let { candidates.add(it) }
        try {
            AlertService.lastFix?.let { candidates.add(it) }
            if (hasAnyLocationPermission()) {
                val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { candidates.add(it) }
                lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)?.let { candidates.add(it) }
                lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)?.let { candidates.add(it) }
            }
        } catch (_: Exception) {
        }
        val best = candidates.maxByOrNull { it.time } ?: return
        lastMapFix = best
        val acc = if (best.hasAccuracy()) best.accuracy else 0f
        val h: Float? = if (best.hasBearing()) ((best.bearing % 360f) + 360f) % 360f else null
        pushMyLocation(best.latitude, best.longitude, h, acc)
    }

    /** v0.2.5 — 위치 fix → JS(window.updateMyLocation). 진행 방향은 bearing(속도 1m/s 이상) 또는 이동 방향으로 계산. */
    private fun onMapFix(location: Location) {
        val prev = lastMapFix
        lastMapFix = location

        var h: Float? = null
        if (location.hasBearing()) {
            val okSpeed = if (location.hasSpeed()) location.speed >= 1.0f else true
            if (okSpeed) h = ((location.bearing % 360f) + 360f) % 360f
        }
        if (h == null && prev != null) {
            val dd = Geo.distance(prev.latitude, prev.longitude, location.latitude, location.longitude)
            if (dd >= 3.0) {
                val b = Geo.bearing(prev.latitude, prev.longitude, location.latitude, location.longitude).toFloat()
                h = ((b % 360f) + 360f) % 360f
            }
        }
        val acc = if (location.hasAccuracy()) location.accuracy else 0f
        pushMyLocation(location.latitude, location.longitude, h, acc)

        // v0.2.5 — 주행 중 1.5km 이상 이동하면 주변 후면 카메라를 새 위치 기준으로 다시 불러온다
        val fLat = lastFeedLat
        val fLon = lastFeedLon
        if (fLat != null && fLon != null) {
            val moved = Geo.distance(fLat, fLon, location.latitude, location.longitude)
            if (moved > REFETCH_MOVE_M && System.currentTimeMillis() - lastFeedAt > REFETCH_MIN_INTERVAL_MS) {
                feedCameras()
            }
        }
    }

    private fun pushMyLocation(lat: Double, lng: Double, heading: Float?, acc: Float) {
        val h = if (heading == null || heading.isNaN()) "null" else String.format(Locale.US, "%.1f", heading)
        val a = if (acc.isNaN() || acc < 0f) "0" else String.format(Locale.US, "%.1f", acc)
        val js = "window.updateMyLocation(" + fmt6(lat) + "," + fmt6(lng) + "," + h + "," + a + ")"
        pendingMeJs = js
        if (pageLoaded) {
            runOnUiThread {
                if (!isFinishing) web.evaluateJavascript(js, null)
            }
        }
    }

    // ── v0.2.1: 🔧 수리점 레이어 (설정 화면의 스위치로 ON/OFF) ──

    /** JS bridge: map dragged → reload repair shops around the new center. */
    private inner class RepairBridge {
        @JavascriptInterface
        fun search(lat: Double, lon: Double) {
            runOnUiThread {
                if (!isFinishing && Prefs.repairOn(this@MapActivity)) {
                    val here = currentLocation()
                    fetchRepair(lat, lon, here?.first, here?.second)
                }
            }
        }
    }

    private fun jsStr(s: String): String = JSONObject.quote(s)

    private fun jsStatus(text: String) {
        val js = "window.setRepairStatus(${jsStr(text)})"
        runOnUiThread {
            if (!isFinishing && repairOn) web.evaluateJavascript(js, null)
        }
    }

    private fun loadBuiltinRepair(): List<RepairShop> {
        synchronized(repairLock) {
            builtinRepair?.let { return it }
            val out = ArrayList<RepairShop>()
            try {
                BufferedReader(InputStreamReader(assets.open("repair_shops.tsv"), Charsets.UTF_8)).use { br ->
                    var first = true
                    while (true) {
                        val line = br.readLine() ?: break
                        if (first) {
                            first = false
                            continue
                        }
                        if (line.isBlank()) continue
                        val p = line.split('\t')
                        if (p.size < 6) continue
                        val la = p[0].toDoubleOrNull() ?: continue
                        val lo = p[1].toDoubleOrNull() ?: continue
                        out.add(RepairShop(la, lo, p[2], p[3], p[4], p[5]))
                    }
                }
            } catch (_: Exception) {
            }
            builtinRepair = out
            return out
        }
    }

    /** Fetches live repair shops around (qLat, qLon) via Overpass, merges with embedded TSV, pushes to map. */
    private fun fetchRepair(qLat: Double, qLon: Double, userLat: Double?, userLon: Double?) {
        val seq = ++repairSeq
        jsStatus("🔧 주변 수리점 찾는 중...")
        Thread {
            val radius = 4500.0
            val rInt = radius.toInt()
            val builtin = loadBuiltinRepair()
            val builtinNear = builtin.filter { Geo.distance(qLat, qLon, it.lat, it.lon) <= radius }
            if (builtinNear.isNotEmpty() && seq == repairSeq) {
                jsStatus("🔧 주변 수리점 ${builtinNear.size}곳 · 최신 정보 확인 중…")
            }

            val liveQuery = "[out:json][timeout:15];(" +
                "nwr[\"shop\"=\"motorcycle_repair\"](around:$rInt,${fmt6(qLat)},${fmt6(qLon)});" +
                "nwr[\"shop\"=\"motorcycle\"](around:$rInt,${fmt6(qLat)},${fmt6(qLon)});" +
                "nwr[\"craft\"=\"motorcycle_repair\"](around:$rInt,${fmt6(qLat)},${fmt6(qLon)});" +
                ");out center tags;"
            val endpoints = listOf(
                "https://overpass-api.de/api/interpreter",
                "https://overpass.kumi.systems/api/interpreter"
            )
            var online = false
            var live: List<RepairShop> = emptyList()
            for (ep in endpoints) {
                if (seq != repairSeq) return@Thread
                val res = overpassPost(ep, liveQuery)
                if (res != null) {
                    online = true
                    live = res
                    break
                }
            }

            // merge embedded + live, dedupe within 30m
            val merged = ArrayList<RepairShop>()
            merged.addAll(builtinNear)
            for (l in live) {
                val idx = merged.indexOfFirst { Geo.distance(it.lat, it.lon, l.lat, l.lon) <= 30.0 }
                if (idx >= 0) {
                    val e = merged[idx]
                    merged[idx] = e.copy(
                        name = e.name.ifBlank { l.name },
                        phone = e.phone.ifBlank { l.phone },
                        addr = e.addr.ifBlank { l.addr },
                        cat = e.cat.ifBlank { l.cat }
                    )
                } else {
                    merged.add(l)
                }
            }

            val uLat = userLat ?: qLat
            val uLon = userLon ?: qLon
            val withDist = merged.map { s -> s to Geo.distance(uLat, uLon, s.lat, s.lon) }
                .sortedBy { it.second }

            val arr = JSONArray()
            for ((s, d) in withDist) {
                val o = JSONObject()
                o.put("a", s.lat)
                o.put("o", s.lon)
                o.put("n", s.name)
                o.put("ph", s.phone)
                o.put("ad", s.addr)
                o.put("c", s.cat)
                o.put("d", Math.round(d).toInt())
                arr.put(o)
            }

            val n = withDist.size
            val status = when {
                online && n == 0 -> "🔧 이 근처에 등록된 수리점이 없어요 (지도 이동 후 다시 시도)"
                online -> "🔧 주변 수리점 ${n}곳"
                n > 0 -> "🔧 오프라인 · 내장 수리점 ${n}곳 표시"
                else -> "🔧 오프라인 · 주변 수리점 정보를 불러오지 못했어요"
            }

            val js = "window.setRepairShops(${fmt6(qLat)},${fmt6(qLon)},$arr,${jsStr(status)})"
            runOnUiThread {
                if (!isFinishing && seq == repairSeq && Prefs.repairOn(this)) {
                    web.evaluateJavascript(js, null)
                }
            }
        }.start()
    }

    private fun fmt6(v: Double): String = String.format(Locale.US, "%.6f", v)

    /** POST to Overpass API; returns null on any failure. */
    private fun overpassPost(endpoint: String, query: String): List<RepairShop>? {
        var conn: HttpURLConnection? = null
        try {
            val c = URL(endpoint).openConnection() as HttpURLConnection
            conn = c
            c.requestMethod = "POST"
            c.connectTimeout = 6000
            c.readTimeout = 15000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "rider-cam-alert/0.3.7 (Android; repair-shop layer)")
            val body = "data=" + URLEncoder.encode(query, "UTF-8")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code != 200) return null
            val text = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(text)
            val els = root.optJSONArray("elements") ?: return emptyList()
            val out = ArrayList<RepairShop>()
            for (i in 0 until els.length()) {
                val e = els.optJSONObject(i) ?: continue
                val t = e.optJSONObject("tags") ?: continue
                val center = e.optJSONObject("center")
                val la = center?.optDouble("lat", Double.NaN) ?: e.optDouble("lat", Double.NaN)
                val lo = center?.optDouble("lon", Double.NaN) ?: e.optDouble("lon", Double.NaN)
                if (la.isNaN() || lo.isNaN()) continue
                val name = t.optString("name").trim().ifBlank { "이름 없는 수리점" }
                val phone = firstNonBlank(
                    t.optString("phone"),
                    t.optString("contact:phone"),
                    t.optString("contact:mobile")
                )
                var addr = t.optString("addr:full").trim()
                if (addr.isBlank()) {
                    addr = listOf("addr:state", "addr:district", "addr:street", "addr:housenumber")
                        .map { t.optString(it).trim() }
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                }
                val shop = t.optString("shop")
                val craft = t.optString("craft")
                val cat = if (shop == "motorcycle_repair" || craft == "motorcycle_repair") "정비·수리" else "오토바이 매장"
                out.add(RepairShop(la, lo, name, phone, addr, cat))
            }
            return out
        } catch (_: Exception) {
            return null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun firstNonBlank(vararg vals: String): String {
        for (v in vals) {
            val s = v.trim()
            if (s.isNotBlank() && s != "null") return s
        }
        return ""
    }

    /** Opens tel:, geo:, and map links from popups in external apps. */
    private fun openExternal(url: String?): Boolean {
        if (url == null) return false
        return try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: ""
            val intent = when (scheme) {
                "tel" -> Intent(Intent.ACTION_DIAL, uri)
                "geo" -> Intent(Intent.ACTION_VIEW, uri)
                "http", "https" -> {
                    if (url.contains("map.kakao.com") || url.contains("map.naver.com") || url.contains("naver.me")) {
                        Intent(Intent.ACTION_VIEW, uri)
                    } else {
                        return false
                    }
                }
                else -> return false
            }
            startActivity(intent)
            true
        } catch (_: Exception) {
            Toast.makeText(this, "이 링크를 열 수 있는 앱이 없어요", Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun currentLocation(): Pair<Double, Double>? {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        lastMapFix?.let { return it.latitude to it.longitude }
        AlertService.lastFix?.let { return it.latitude to it.longitude }
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
            if (loc != null) loc.latitude to loc.longitude else null
        } catch (_: Exception) {
            null
        }
    }

    private fun jsEscape(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")

    /** v0.2.5 — 후면 전용: 반경 4km 의 후면 내장 카메라(rear == 1)만 지도로 보낸다. (map.html 도 다시 c.r 로 거른다) */
    private fun feedCameras() {
        val here = currentLocation()
        val lat = here?.first ?: 37.5048
        val lon = here?.second ?: 127.0901
        lastFeedLat = lat
        lastFeedLon = lon
        lastFeedAt = System.currentTimeMillis()

        Thread {
            try {
                CameraStore.ensureLoaded(applicationContext)
            } catch (_: Exception) {
            }
            val ids = CameraStore.query(lat, lon, 4000.0)
            val sb = StringBuilder()
            sb.append("[")
            var n = 0
            for (i in ids) {
                if (n >= 800) break
                val c = CameraStore.get(i)
                if (!c.rear) continue
                val d = Geo.distance(lat, lon, c.lat, c.lon)
                if (d > 4000.0) continue
                if (n > 0) sb.append(",")
                sb.append("{\"a\":").append(String.format(Locale.US, "%.6f", c.lat))
                sb.append(",\"o\":").append(String.format(Locale.US, "%.6f", c.lon))
                sb.append(",\"t\":").append(c.type)
                sb.append(",\"r\":1")
                sb.append(",\"s\":").append(c.speed)
                sb.append(",\"n\":\"").append(jsEscape(c.name)).append("\"")
                // v0.3.3 — 내장 카메라 키(BuiltinKey): 지도가 replaces_builtin_key 와 같은 키의 내장 핀을 거리 무관하게 숨긴다
                sb.append(",\"k\":\"").append(BuiltinKey.of(c)).append("\"}")
                n++
            }
            sb.append("]")
            val js = "window.setData($lat,$lon,$sb)"
            val rjs = reportsJs()
            val hjs = hazardsJs()
            runOnUiThread {
                if (!isFinishing) {
                    web.evaluateJavascript(js, null)
                    web.evaluateJavascript(rjs, null)
                    web.evaluateJavascript(hjs, null)
                }
            }
            if (Prefs.repairOn(this)) {
                fetchRepair(lat, lon, here?.first, here?.second)
            }
        }.start()
    }

    // ── v0.2.2: 실시간 공유 카메라(방향별) — 지도 표시 · 추가/수정/삭제 · 동기화 ──

    private fun shortTime(iso: String): String {
        if (iso.isBlank()) return ""
        return try {
            val odt = java.time.OffsetDateTime.parse(iso)
            val kst = odt.atZoneSameInstant(java.time.ZoneId.of("Asia/Seoul"))
            java.time.format.DateTimeFormatter.ofPattern("MM/dd HH:mm").format(kst)
        } catch (_: Exception) {
            ""
        }
    }

    private fun sharedJson(): String {
        val arr = JSONArray()
        // v0.3.7 — 내 기기에서 숨긴 공유 카메라는 지도에 보내지 않는다(서버·다른 사람에게는 그대로).
        val hidden = Prefs.hiddenSharedIds(applicationContext)
        for (c in SharedVisibility.visible(SharedCamStore.cams, hidden)) {
            val o = JSONObject()
            o.put("i", c.id)
            o.put("a", c.lat)
            o.put("o", c.lng)
            o.put("ct", c.camType)
            if (c.headingDeg == null) o.put("h", JSONObject.NULL) else o.put("h", c.headingDeg)
            o.put("dl", c.directionLabel)
            o.put("m", c.memo)
            o.put("rp", c.reporter)
            o.put("u", shortTime(c.updatedAt))
            o.put("act", c.isActive)
            // v0.3.3 — 이 공유 카메라가 대신하는 내장 카메라 키(null 이면 45m 근접 억제만)
            if (c.replacesBuiltinKey == null) o.put("rk", JSONObject.NULL) else o.put("rk", c.replacesBuiltinKey)
            arr.put(o)
        }
        return arr.toString()
    }

    private fun pushSharedToMap() {
        if (!pageLoaded) return
        val js = "window.setSharedCams(${sharedJson()})"
        runOnUiThread {
            if (!isFinishing) web.evaluateJavascript(js, null)
        }
    }

    private fun syncShared(force: Boolean, showFailToast: Boolean) {
        SharedCamStore.ensureLoaded(applicationContext)
        pushSharedToMap()
        SharedCamStore.syncAsync(applicationContext, force = force) { ok ->
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (ok == true) {
                    pushSharedToMap()
                } else if (ok == false && showFailToast) {
                    Toast.makeText(this, "공유 카메라를 불러오지 못했어요 (오프라인 · 저장된 ${SharedCamStore.cams.size}대 표시)", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** v0.2.4 — 지도 선택기 1단계(위치 찍기)를 시작한다. lat/lng 가 null 이면 지도 중심에서 시작. */
    private fun openAddPicker(lat: Double?, lng: Double?) {
        if (!pageLoaded) {
            Toast.makeText(this, "지도를 아직 불러오는 중이에요. 잠시 후 다시 눌러 주세요", Toast.LENGTH_SHORT).show()
            return
        }
        val la = if (lat == null) "null" else String.format(Locale.US, "%.6f", lat)
        val lo = if (lng == null) "null" else String.format(Locale.US, "%.6f", lng)
        web.evaluateJavascript("window.startAddPicker($la,$lo)", null)
    }

    /** v0.3.3 — 수정 기준 위치(anchor): replaces_builtin_key 가 있는 공유 카메라면 그 내장 카메라의 원래 좌표,
     *  아니면(독립 공유 카메라) 현재 좌표. 이동은 이 기준에서 최대 100m까지만 허용한다. */
    private fun anchorForShared(cam: SharedCam): Pair<Double, Double> {
        val key = cam.replacesBuiltinKey
        if (key != null) {
            try {
                CameraStore.ensureLoaded(applicationContext)
                CameraStore.findByKey(key)?.let { return it.lat to it.lon }
            } catch (_: Exception) {
            }
        }
        return cam.lat to cam.lng
    }

    /** v0.3.3 — 내장 카메라 키의 원래 좌표(내장 데이터에 없으면 null). */
    private fun anchorForBuiltinKey(key: String?): Pair<Double, Double>? {
        if (key.isNullOrBlank()) return null
        return try {
            CameraStore.ensureLoaded(applicationContext)
            CameraStore.findByKey(key)?.let { it.lat to it.lon }
        } catch (_: Exception) {
            null
        }
    }

    /** v0.2.4 — 핀 팝업 [✏ 수정] → 그 카메라의 현재 위치·방향에서 시작하는 지도 선택기.
     *  v0.3.3 — 기준 위치(anchor)를 같이 넘겨 100m 점선 원을 그리고 이동을 100m 로 제한한다. */
    private fun openEditPicker(cam: SharedCam) {
        if (!pageLoaded) {
            Toast.makeText(this, "지도를 아직 불러오는 중이에요. 잠시 후 다시 눌러 주세요", Toast.LENGTH_SHORT).show()
            return
        }
        val h = cam.headingDeg?.toString() ?: "null"
        val anchor = anchorForShared(cam)
        val js = "window.startEditPicker(${jsStr(cam.id)},${fmt6(cam.lat)},${fmt6(cam.lng)},$h,${fmt6(anchor.first)},${fmt6(anchor.second)})"
        web.evaluateJavascript(js, null)
    }

    /** JS bridge — 지도 선택기 상태·저장 요청, 팝업에서 수정·삭제, 플로팅 버튼(⚙ · ＋ · ◎ · ←). */
    private inner class SharedBridge {
        /** JS 선택기(1·2단계)가 켜지고 꺼질 때 알려 준다 → 뒤로가기 처리용. */
        @JavascriptInterface
        fun pickState(active: Boolean) {
            runOnUiThread { pickerActive = active }
        }

        @JavascriptInterface
        fun pickCancelled() {
            runOnUiThread { pickerActive = false }
        }

        /** v0.2.5 — 지도 ＋ FAB: 현재 위치(모르면 지도 중심)에서 2단계 추가 선택기 시작. */
        @JavascriptInterface
        fun addRequest() {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val here = currentLocation()
                openAddPicker(here?.first, here?.second)
            }
        }

        /** v0.2.5 — 지도 ⚙ FAB: 통합 설정 화면 열기. */
        @JavascriptInterface
        fun openSettings() {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                startActivity(Intent(this@MapActivity, SettingsActivity::class.java))
            }
        }

        /** v0.2.5 — 지도 상단 ← pill: 지도 화면 닫기. */
        @JavascriptInterface
        fun closeMap() {
            runOnUiThread { if (!isFinishing) finish() }
        }

        /** v0.2.5 — ◎ FAB 를 눌렀는데 아직 위치가 없을 때: 위치 수신을 다시 시작한다. */
        @JavascriptInterface
        fun requestLocation() {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (!hasAnyLocationPermission()) {
                    askedLocPermission = true
                    requestLocationPermission()
                } else {
                    startLocationUpdates()
                    seedMapLocation()
                }
            }
        }

        /** v0.3.6 — 사고·위험 제보: 핀 선택기에서 고른 위치(주소 포함)로 메모 입력 시트를 띄운다. */
        @JavascriptInterface
        fun hazardRequest(lat: Double, lng: Double, addr: String) {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                showHazardDialog(lat, lng, addr)
            }
        }

        /** v0.3.6 — 사고·위험 제보 삭제(내 지도에서만). */
        @JavascriptInterface
        fun deleteHazard(id: String) {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val rid = id.toLongOrNull() ?: return@runOnUiThread
                RoadReports.delete(applicationContext, rid)
                pushHazardsToMap()
                Toast.makeText(this@MapActivity, "사고·위험 제보를 삭제했어요", Toast.LENGTH_SHORT).show()
            }
        }

        /** v0.2.4 — 2단계(방향 찍기/양방향)에서 [저장하기] 를 누르면 호출. 짧은 확인 시트를 띄운다. */
        @JavascriptInterface
        fun prepareSave(payload: String) {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                try {
                    val o = JSONObject(payload)
                    val mode = o.optString("mode", "add")
                    val id = o.optString("id", "")
                    val lat = o.optDouble("lat", Double.NaN)
                    val lng = o.optDouble("lng", Double.NaN)
                    if (lat.isNaN() || lng.isNaN()) {
                        Toast.makeText(this@MapActivity, "위치를 읽지 못했어요. 다시 찍어 주세요", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    val heading: Int? = if (o.isNull("heading")) null else {
                        val h = o.optInt("heading", -1)
                        if (h in 0..359) h else null
                    }
                    // v0.2.6 — 내장 카메라 수정(공유 등록)이면 위치 메모 기본값(깔끔한 라벨)과 대체 안내를 넘긴다
                    val presetMemo = if (o.isNull("memo")) "" else o.optString("memo", "").trim()
                    val fromBuiltin = o.optString("src", "shared") == "builtin"
                    // v0.3.3 — 내장 카메라 수정이면 그 내장 키(대체 대상)도 같이 받는다
                    val builtinKey = if (o.isNull("bkey")) "" else o.optString("bkey", "").trim()
                    val existing = if (mode == "edit") SharedCamStore.cams.firstOrNull { it.id == id } else null
                    if (mode == "edit" && existing == null) {
                        Toast.makeText(this@MapActivity, "카메라 정보를 찾을 수 없어요. 새로고침 후 다시 시도해 주세요", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    // v0.3.3 — 이동 제한 재검증(JS 클램프를 지나도 서버 저장 전에 Kotlin 에서 한 번 더 확인)
                    val anchor = when {
                        existing != null -> anchorForShared(existing)
                        fromBuiltin -> anchorForBuiltinKey(builtinKey)
                        else -> null
                    }
                    if (anchor != null && !EditLimit.withinLimit(anchor.first, anchor.second, lat, lng)) {
                        Toast.makeText(this@MapActivity, "원래 위치에서 최대 100m까지만 이동할 수 있어요", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    showSaveConfirmDialog(existing, lat, lng, heading, presetMemo, fromBuiltin, builtinKey)
                } catch (_: Exception) {
                    Toast.makeText(this@MapActivity, "저장 정보를 읽지 못했어요. 다시 시도해 주세요", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun edit(id: String) {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val cam = SharedCamStore.cams.firstOrNull { it.id == id }
                if (cam == null) {
                    Toast.makeText(this@MapActivity, "카메라 정보를 찾을 수 없어요. 새로고침 후 다시 시도해 주세요", Toast.LENGTH_SHORT).show()
                } else {
                    openEditPicker(cam)
                }
            }
        }

        @JavascriptInterface
        fun delete(id: String) {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                confirmDeleteShared(id)
            }
        }

        /** v0.3.7 — 공유 카메라 팝업 [🙈 숨김]: 내 기기 지도·알림에서만 즉시 제외한다(서버는 건드리지 않는다). */
        @JavascriptInterface
        fun hide(id: String) {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val cam = SharedCamStore.cams.firstOrNull { it.id == id }
                if (cam == null) {
                    Toast.makeText(this@MapActivity, "카메라 정보를 찾을 수 없어요. 새로고침 후 다시 시도해 주세요", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                SharedCamStore.hide(applicationContext, id)
                pushSharedToMap()
                Toast.makeText(this@MapActivity, "내 지도·알림에서만 숨긴 카메라예요 · ⚙ 설정에서 다시 볼 수 있어요", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun headingDesc(h: Int?): String {
        if (h == null) return "↔ 양방향 (모든 방향 알림)"
        val names = arrayOf("북", "북동", "동", "남동", "남", "남서", "서", "북서")
        return "${h}° · ${names[Math.round(h / 45.0).toInt() % 8]}"
    }

    /**
     * v0.2.4 — 3단계: 지도에서 고른 위치·방향을 짧게 확인하고 저장하는 시트.
     * v0.2.5 — 후면 전용: 구분은 항상 "후면 단속"으로 고정(일반 선택 제거).
     * v0.2.6 — 내장 카메라 수정(fromBuiltin)이면 위치 메모를 그 카메라의 깔끔한 라벨로 미리 채우고
     *   "저장하면 기존 빨간 점이 이 위치·방향으로 대체됩니다 (45m 내)" 안내를 작게 보여 준다.
     * v0.3.3 — 내장(replaces_builtin_key) 대체는 거리 무관(키로 매칭)이라 안내 문구를 바꿨고, 수정 위치는 기준에서 100m까지.
     *  방향/위치 메모(수정 시 기존 값) · 작성자(앱에 기억) → [저장].
     */
    private fun showSaveConfirmDialog(
        existing: SharedCam?, lat: Double, lng: Double, heading: Int?,
        presetMemo: String = "", fromBuiltin: Boolean = false, builtinKey: String = ""
    ) {
        val isEdit = existing != null
        val scroll = ScrollView(this)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(10), dp(20), dp(6))
        scroll.addView(box)

        val summary = TextView(this)
        summary.text = String.format(Locale.US, "📍 위치 %.6f, %.6f", lat, lng) +
            "\n🧭 방향 " + headingDesc(heading) +
            "\n📷 구분 후면 단속 (후면 전용)"
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        summary.setTextColor(Color.parseColor("#6A1B9A"))
        summary.setPadding(0, 0, 0, dp(4))
        box.addView(summary)

        if (fromBuiltin) {
            val hint = TextView(this)
            hint.text = "저장하면 기존 빨간 점이 이 위치·방향으로 대체됩니다 (거리 무관 · 공유를 삭제하면 빨간 점이 다시 나타나요)"
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            hint.setTextColor(Color.parseColor("#888888"))
            hint.setPadding(0, dp(1), 0, 0)
            box.addView(hint)
        }

        fun section(text: String) {
            val t = TextView(this)
            t.text = text
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            t.setTypeface(null, android.graphics.Typeface.BOLD)
            t.setTextColor(Color.parseColor("#333333"))
            t.setPadding(0, dp(10), 0, dp(2))
            box.addView(t)
        }

        fun mkEdit(hint: String, value: String): EditText {
            val e = EditText(this)
            e.hint = hint
            e.inputType = InputType.TYPE_CLASS_TEXT
            e.setText(value)
            e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            e.setSingleLine(true)
            box.addView(e, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            return e
        }

        section("방향 메모 (선택) — 예: 잠실 방향, 천호 방향")
        val dirMemo = mkEdit("예: 잠실 방향", existing?.directionLabel ?: "")
        section("위치 메모 (선택) — 예: 배명사거리")
        val locMemo = mkEdit("예: 배명사거리", existing?.memo ?: presetMemo)
        section("작성자 (선택, 앱에 기억)")
        val reporter = mkEdit("예: 정승우", existing?.reporter?.takeIf { it.isNotBlank() } ?: Prefs.sharedReporter(this))

        val builder = AlertDialog.Builder(this)
            .setTitle(
                when {
                    isEdit -> "✏ 수정 저장"
                    fromBuiltin -> "✏ 내장 카메라 수정 저장 (공유 등록)"
                    else -> "＋ 추가 저장"
                }
            )
            .setView(scroll)
            .setNegativeButton("취소", null)
            .setPositiveButton("저장", null)
        val dlg = builder.create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val dl = dirMemo.text.toString().trim()
                val memo = locMemo.text.toString().trim()
                val rp = reporter.text.toString().trim()
                if (rp.isNotBlank()) Prefs.setSharedReporter(this, rp)
                dlg.dismiss()
                saveShared(existing, lat, lng, "rear", heading, dl, memo, rp, fromBuiltin, builtinKey)
            }
        }
        dlg.show()
    }

    private fun saveShared(
        existing: SharedCam?, lat: Double, lng: Double, camType: String,
        headingDeg: Int?, directionLabel: String, memo: String, reporter: String,
        fromBuiltin: Boolean = false, builtinKey: String = ""
    ) {
        val app = applicationContext
        // v0.3.3 — 서버 저장 직전 마지막 재검증: 기준 위치에서 100m를 넘으면 저장하지 않는다(추가(＋)는 기준 없음 → 무제한).
        val anchor = when {
            existing != null -> anchorForShared(existing)
            fromBuiltin -> anchorForBuiltinKey(builtinKey)
            else -> null
        }
        if (anchor != null && !EditLimit.withinLimit(anchor.first, anchor.second, lat, lng)) {
            Toast.makeText(this, "원래 위치에서 최대 100m까지만 이동할 수 있어요", Toast.LENGTH_SHORT).show()
            return
        }
        // v0.3.3 — 대체할 내장 카메라 키: 내장 카메라를 수정해 새로 등록할 때는 그 내장 키, 공유 카메라 수정 시에는 기존 키를 그대로 보낸다.
        val replacesKey: String? = if (existing == null) {
            val k = if (fromBuiltin) builtinKey.trim() else ""
            if (k.isEmpty()) null else k
        } else existing.replacesBuiltinKey
        // v0.2.6 — 내장 카메라 수정이거나 현재 내 위치에서 100m 넘게 떨어진 곳이면
        // 저장 후에도 자동 추적을 켜지 않고 수정한 카메라 자리에 머문다(◎ FAB 를 누르면 내 위치로 복귀).
        val here = currentLocation()
        val far = here == null || Geo.distance(here.first, here.second, lat, lng) > KEEP_FOLLOW_PAUSED_AFTER_SAVE_M
        val keepPaused = fromBuiltin || far
        val msg = when {
            existing == null && fromBuiltin -> "공유 후면 카메라로 등록했어요 · 기존 빨간 점이 대체돼요"
            existing == null -> "공유 카메라에 추가했어요 · 지금 모두에게 반영돼요"
            else -> "공유 카메라를 수정했어요 · 지금 모두에게 반영돼요"
        }
        Thread {
            val res = if (existing == null) {
                SharedCamApi.add(lat, lng, camType, headingDeg, directionLabel, memo, reporter, replacesKey)
            } else {
                SharedCamApi.update(existing.id, lat, lng, camType, headingDeg, directionLabel, memo, reporter, replacesKey)
            }
            if (res.ok) SharedCamStore.refresh(app)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (res.ok) {
                    // v0.2.4 — 저장 성공: 지도 선택기(1·2단계)를 닫고 공유 핀·내장 마커 억제를 바로 갱신
                    // v0.2.6 — 먼 곳·내장 카메라 수정이면 추적을 끈 채 그 카메라 근처에 머문다
                    if (keepPaused) {
                        web.evaluateJavascript("window.endPicker(true)", null)
                        web.evaluateJavascript("window.focusSaved(${fmt6(lat)},${fmt6(lng)})", null)
                    } else {
                        web.evaluateJavascript("window.endPicker()", null)
                    }
                    pickerActive = false
                    pushSharedToMap()
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "저장 실패: ${res.error}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun confirmDeleteShared(id: String) {
        val cam = SharedCamStore.cams.firstOrNull { it.id == id }
        val msg = if (cam?.replacesBuiltinKey != null) {
            "이 공유 카메라를 공용 목록에서 삭제할까요?\n지금 모두의 지도와 알림에서 사라지고, 기존 내장 카메라가 원래대로 돌아와요."
        } else {
            "이 공유 카메라를 공용 목록에서 삭제할까요?\n지금 모두의 지도와 알림에서 사라져요."
        }
        AlertDialog.Builder(this)
            .setTitle("🗑 공유 카메라 공용 삭제")
            .setMessage(msg)
            .setNegativeButton("취소", null)
            .setPositiveButton("삭제") { _, _ -> doDeleteShared(id) }
            .show()
    }

    private fun doDeleteShared(id: String) {
        val app = applicationContext
        Thread {
            val res = SharedCamApi.delete(id)
            if (res.ok) SharedCamStore.refresh(app)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (res.ok) {
                    pushSharedToMap()
                    Toast.makeText(this, "공유 카메라를 삭제했어요", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "삭제 실패: ${res.error}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun reportsJs(): String {
        val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA)
        val list = Reports.all(this)
        val sb = StringBuilder("window.setReports([")
        for (i in list.indices) {
            val r = list[i]
            if (i > 0) sb.append(",")
            sb.append("{\"a\":").append(String.format(Locale.US, "%.6f", r.lat))
            sb.append(",\"o\":").append(String.format(Locale.US, "%.6f", r.lng))
            sb.append(",\"m\":\"").append(jsEscape(r.memo)).append("\"")
            sb.append(",\"s\":\"").append(r.status).append("\"")
            sb.append(",\"t\":\"").append(jsEscape(fmt.format(Date(r.ts)))).append("\"}")
        }
        sb.append("])")
        return sb.toString()
    }

    // ── v0.3.6: 사고·위험 제보(로컬 SQLite road_reports) — 지도 핀·팝업은 주소로 표시 ──

    private fun hazardsJs(): String {
        val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA)
        val list = RoadReports.all(this)
        val sb = StringBuilder("window.setHazards([")
        for (i in list.indices) {
            val r = list[i]
            if (i > 0) sb.append(",")
            sb.append("{\"id\":").append(r.id)
            sb.append(",\"a\":").append(String.format(Locale.US, "%.6f", r.lat))
            sb.append(",\"o\":").append(String.format(Locale.US, "%.6f", r.lng))
            sb.append(",\"m\":\"").append(jsEscape(r.memo)).append("\"")
            sb.append(",\"ad\":\"").append(jsEscape(r.addr)).append("\"")
            sb.append(",\"t\":\"").append(jsEscape(fmt.format(Date(r.ts)))).append("\"}")
        }
        sb.append("])")
        return sb.toString()
    }

    private fun pushHazardsToMap() {
        if (!pageLoaded) return
        val js = hazardsJs()
        runOnUiThread {
            if (!isFinishing) web.evaluateJavascript(js, null)
        }
    }

    /** JS: 사고·위험 제보 핀 선택기에서 [다음: 내용 입력 →] → 메모 입력 시트 → 로컬 저장 → 지도 핀. */
    private fun showHazardDialog(lat: Double, lng: Double, addr: String) {
        val la = if (lat.isFinite() && lat != 0.0) lat else (currentLocation()?.first ?: 37.5048)
        val lo = if (lng.isFinite() && lng != 0.0) lng else (currentLocation()?.second ?: 127.0901)
        val where = if (addr.isNotBlank()) addr else String.format(Locale.US, "%.5f, %.5f", la, lo)
        val edit = EditText(this)
        edit.hint = "상황 메모 (예: 접촉사고 · 낙하물 · 공사 중)"
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        edit.setSingleLine(true)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), dp(4))
        val locView = TextView(this)
        locView.text = "📍 $where"
        locView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        locView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        locView.setTextColor(Color.parseColor("#C2410C"))
        box.addView(locView)
        val hint = TextView(this)
        hint.text = "지도에 표시할 사고·위험 위치를 확인하고 한 줄 메모를 적어 주세요."
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        hint.setTextColor(Color.parseColor("#777777"))
        hint.setPadding(0, dp(4), 0, dp(4))
        box.addView(hint)
        box.addView(edit)
        val dlg = AlertDialog.Builder(this)
            .setTitle("⚠️ 사고·위험 제보")
            .setView(box)
            .setNegativeButton("취소", null)
            .setPositiveButton("지도에 표시", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val memo = edit.text.toString().trim()
                if (memo.isEmpty()) {
                    Toast.makeText(this, "상황 메모를 한 줄 적어 주세요", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val id = RoadReports.add(applicationContext, la, lo, memo, addr.trim())
                dlg.dismiss()
                if (id > 0) {
                    web.evaluateJavascript("window.endPicker && window.endPicker()", null)
                    pickerActive = false
                    pushHazardsToMap()
                    Toast.makeText(this, "사고·위험 제보를 지도에 표시했어요", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "제보를 저장하지 못했어요", Toast.LENGTH_SHORT).show()
                }
            }
        }
        dlg.show()
    }
}
