package com.teamattack.ridercam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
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

/** Shows nearby cameras (within 4 km) on a Leaflet/OSM map: red = 후면, blue = 일반.
 *  v0.2.1: optional 🔧 motorcycle repair shop layer (default OFF, persisted).
 *  v0.2.2: 실시간 공유 카메라(방향별) — 지도 탭/길게 누르기/현재 위치로 추가, 핀 팝업에서 수정·삭제, 새로고침.
 *  v0.2.3: 한 방향 SVG 화살표 핀 · 공유 카메라와 겹치는 내장 마커 숨김 · 지도가 열려 있는 동안 30초 주기 자동 새로고침. */
class MapActivity : Activity() {
    companion object {
        /** v0.2.3 — 지도 화면이 보이는 동안의 공유 카메라 자동 새로고침 주기(30초). */
        private const val SHARED_REFRESH_INTERVAL_MS = 30_000L
    }

    private lateinit var web: WebView
    private lateinit var info: TextView
    private lateinit var repairBtn: Button
    private lateinit var addBtn: Button
    private var baseMsg = ""
    private var pageLoaded = false
    private var addMode = false
    private var builtinN = -1

    private var repairOn = false
    @Volatile private var repairSeq = 0
    private val repairLock = Any()
    private var builtinRepair: List<RepairShop>? = null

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

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.setPadding(dp(10), dp(10), dp(8), dp(4))

        val title = TextView(this)
        title.text = "주변 단속카메라 (4km)"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        title.setTextColor(Color.parseColor("#1A1A1A"))
        top.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val refresh = Button(this)
        refresh.text = "내 위치"
        refresh.isAllCaps = false
        refresh.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        refresh.setPadding(dp(8), 0, dp(8), 0)
        refresh.minWidth = 0
        refresh.setOnClickListener { feedCameras() }
        top.addView(refresh)

        val report = Button(this)
        report.text = "📍 제보"
        report.isAllCaps = false
        report.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        report.setPadding(dp(8), 0, dp(8), 0)
        report.minWidth = 0
        report.setTextColor(Color.WHITE)
        report.setBackgroundColor(Color.parseColor("#F57C00"))
        report.setOnClickListener { showReportDialog() }
        top.addView(report)

        repairBtn = Button(this)
        repairBtn.isAllCaps = false
        repairBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        repairBtn.setPadding(dp(8), 0, dp(8), 0)
        repairBtn.minWidth = 0
        repairBtn.setOnClickListener { toggleRepair() }
        updateRepairBtn()
        top.addView(repairBtn)

        root.addView(top)

        // v0.2.2 — 공유 카메라: 추가/현재 위치에 추가/새로고침 (가로 스크롤 툴바)
        val shareScroll = HorizontalScrollView(this)
        shareScroll.isHorizontalScrollBarEnabled = false
        val shareRow = LinearLayout(this)
        shareRow.orientation = LinearLayout.HORIZONTAL
        shareRow.setPadding(dp(10), 0, dp(10), dp(2))

        fun smallBtn(text: String, bg: String, fg: Int): Button {
            val b = Button(this)
            b.text = text
            b.isAllCaps = false
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            b.setPadding(dp(10), 0, dp(10), 0)
            b.minWidth = 0
            b.setTextColor(fg)
            b.setBackgroundColor(Color.parseColor(bg))
            return b
        }

        addBtn = smallBtn("＋ 카메라 추가", "#8E24AA", Color.WHITE)
        addBtn.setOnClickListener { toggleAddMode() }
        shareRow.addView(addBtn)

        val addHereBtn = smallBtn("📍 현재 위치에 추가", "#8E24AA", Color.WHITE)
        addHereBtn.setOnClickListener { addAtHere() }
        val lpH = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpH.leftMargin = dp(6)
        shareRow.addView(addHereBtn, lpH)

        val sharedRefreshBtn = smallBtn("↻ 공유 새로고침", "#E0E0E0", Color.parseColor("#333333"))
        sharedRefreshBtn.setOnClickListener {
            syncShared(force = true, showFailToast = true)
            Toast.makeText(this, "공유 카메라 새로고침 중…", Toast.LENGTH_SHORT).show()
        }
        val lpR = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpR.leftMargin = dp(6)
        shareRow.addView(sharedRefreshBtn, lpR)

        shareScroll.addView(shareRow)
        root.addView(shareScroll)

        info = TextView(this)
        info.setPadding(dp(14), dp(2), dp(14), dp(6))
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        info.setTextColor(Color.parseColor("#666666"))
        info.text = "불러오는 중…"
        root.addView(info)

        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.setBackgroundColor(Color.parseColor("#EEF0F2"))
        web.addJavascriptInterface(RepairBridge(), "AndroidRepair")
        web.addJavascriptInterface(SharedBridge(), "AndroidShared")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (repairOn) web.evaluateJavascript("window.setRepairEnabled(true)", null)
                pageLoaded = true
                feedCameras()
                syncShared(force = false, showFailToast = false)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return openExternal(url)
            }
        }
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        web.loadUrl("file:///android_asset/map.html")
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onResume() {
        super.onResume()
        // v0.2.3 — 화면이 보이기 시작하면 30초 주기 공유 카메라 자동 새로고침 시작
        sharedRefreshHandler.removeCallbacks(sharedRefreshRunnable)
        sharedRefreshHandler.postDelayed(sharedRefreshRunnable, SHARED_REFRESH_INTERVAL_MS)
    }

    override fun onPause() {
        // v0.2.3 — 화면을 벗어나면 자동 새로고침 중지(배터리·데이터 절약)
        sharedRefreshHandler.removeCallbacks(sharedRefreshRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        sharedRefreshHandler.removeCallbacks(sharedRefreshRunnable)
        try {
            web.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    // ── v0.2.1: 🔧 수리점 ON/OFF 토글 ──
    private fun updateRepairBtn() {
        if (repairOn) {
            repairBtn.text = "🔧 수리점 ON"
            repairBtn.setTextColor(Color.WHITE)
            repairBtn.setBackgroundColor(Color.parseColor("#2E7D32"))
        } else {
            repairBtn.text = "🔧 수리점 OFF"
            repairBtn.setTextColor(Color.parseColor("#444444"))
            repairBtn.setBackgroundColor(Color.parseColor("#E0E0E0"))
        }
    }

    private fun toggleRepair() {
        repairOn = !repairOn
        Prefs.setRepairOn(this, repairOn)
        updateRepairBtn()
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
                        if (first) { first = false; continue }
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
            c.setRequestProperty("User-Agent", "rider-cam-alert/0.2.3 (Android; repair-shop layer)")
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

    /**
     * v0.2.3 — 지금 GPS 진행 방향(0~359°). 정지 중이거나 방위각을 알 수 없으면 null.
     * 공유 카메라 추가 다이얼로그의 "🧭 현재 진행 방향 사용" 버튼에서 쓴다.
     */
    private fun currentRiderHeadingDeg(): Int? {
        var fix: android.location.Location? = AlertService.lastFix
        if (fix == null) {
            try {
                val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                fix = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
            } catch (_: Exception) {
            }
        }
        val loc = fix ?: return null
        if (!loc.hasBearing()) return null
        if (loc.hasSpeed() && loc.speed < 1.0f) return null
        return ((Math.round(loc.bearing).toInt() % 360) + 360) % 360
    }

    private fun jsEscape(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")

    private fun feedCameras() {
        val here = currentLocation()
        val lat = here?.first ?: 37.5048
        val lon = here?.second ?: 127.0901
        baseMsg = if (here != null) {
            "현재 위치 기준 · 빨강=후면, 파랑=일반"
        } else {
            "위치 권한이 없어 송파 기준으로 표시 · 빨강=후면, 파랑=일반"
        }
        info.text = "$baseMsg · 검색 중…"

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
                if (n >= 1500) break
                val c = CameraStore.get(i)
                val d = Geo.distance(lat, lon, c.lat, c.lon)
                if (d > 4000.0) continue
                if (n > 0) sb.append(",")
                sb.append("{\"a\":").append(String.format(Locale.US, "%.6f", c.lat))
                sb.append(",\"o\":").append(String.format(Locale.US, "%.6f", c.lon))
                sb.append(",\"t\":").append(c.type)
                sb.append(",\"r\":").append(if (c.rear) 1 else 0)
                sb.append(",\"s\":").append(c.speed)
                sb.append(",\"n\":\"").append(jsEscape(c.name)).append("\"}")
                n++
            }
            sb.append("]")
            val finalN = n
            val js = "window.setData($lat,$lon,$sb)"
            val rjs = reportsJs()
            runOnUiThread {
                if (!isFinishing) {
                    web.evaluateJavascript(js, null)
                    web.evaluateJavascript(rjs, null)
                    builtinN = finalN
                    refreshInfo()
                }
            }
            if (Prefs.repairOn(this)) {
                fetchRepair(lat, lon, here?.first, here?.second)
            }
        }.start()
    }

    // ── v0.2.2: 실시간 공유 카메라(방향별) — 지도 표시 · 추가/수정/삭제 · 동기화 ──

    private fun refreshInfo() {
        val sharedN = SharedCamStore.cams.size
        val reportsN = Reports.pendingCount(this) + Reports.uploadedCount(this)
        val b = if (builtinN >= 0) "${builtinN}대 표시" else "검색 중…"
        info.text = "$baseMsg · $b · 내 제보 ${reportsN}건 · 공유 ${sharedN}대"
    }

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
        for (c in SharedCamStore.cams) {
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
        if (pageLoaded) refreshInfo()
        SharedCamStore.syncAsync(applicationContext, force = force) { ok ->
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (ok == true) {
                    pushSharedToMap()
                    refreshInfo()
                } else if (ok == false && showFailToast) {
                    Toast.makeText(this, "공유 카메라를 불러오지 못했어요 (오프라인 · 저장된 ${SharedCamStore.cams.size}대 표시)", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun updateAddBtn() {
        if (addMode) {
            addBtn.text = "✖ 추가 취소"
            addBtn.setBackgroundColor(Color.parseColor("#D84315"))
        } else {
            addBtn.text = "＋ 카메라 추가"
            addBtn.setBackgroundColor(Color.parseColor("#8E24AA"))
        }
    }

    private fun toggleAddMode() {
        addMode = !addMode
        updateAddBtn()
        if (pageLoaded) web.evaluateJavascript("window.setAddMode($addMode)", null)
        if (addMode) {
            Toast.makeText(this, "지도에서 카메라 위치를 탭하거나 길게 눌러 주세요", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addAtHere() {
        val here = currentLocation()
        if (here == null) {
            Toast.makeText(this, "현재 위치를 알 수 없어요. 위치 권한을 허용해 주세요", Toast.LENGTH_LONG).show()
            return
        }
        addMode = false
        updateAddBtn()
        if (pageLoaded) web.evaluateJavascript("window.setAddMode(false)", null)
        showSharedDialog(null, here.first, here.second)
    }

    /** JS bridge — 지도 탭/길게 누르기로 추가, 팝업에서 수정·삭제. */
    private inner class SharedBridge {
        @JavascriptInterface
        fun pickAdd(lat: Double, lng: Double) {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                addMode = false
                updateAddBtn()
                showSharedDialog(null, lat, lng)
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
                    showSharedDialog(cam, cam.lat, cam.lng)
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
    }

    private fun headingDesc(h: Int?): String {
        if (h == null) return "양방향"
        val names = arrayOf("북", "북동", "동", "남동", "남", "남서", "서", "북서")
        return "${h}° · ${names[Math.round(h / 45.0).toInt() % 8]}"
    }

    private fun showSharedDialog(existing: SharedCam?, lat: Double, lng: Double) {
        val isEdit = existing != null
        val scroll = ScrollView(this)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(10), dp(20), dp(6))
        scroll.addView(box)

        val loc = TextView(this)
        loc.text = String.format(Locale.US, "위치 %.5f, %.5f", lat, lng)
        loc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        loc.setTextColor(Color.parseColor("#777777"))
        box.addView(loc)

        fun section(text: String) {
            val t = TextView(this)
            t.text = text
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            t.setTypeface(null, android.graphics.Typeface.BOLD)
            t.setTextColor(Color.parseColor("#333333"))
            t.setPadding(0, dp(10), 0, dp(2))
            box.addView(t)
        }

        fun mkRadio(text: String): RadioButton {
            val rb = RadioButton(this)
            rb.text = text
            rb.id = View.generateViewId()
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            return rb
        }

        fun mkEdit(hint: String, value: String): EditText {
            val e = EditText(this)
            e.hint = hint
            e.setText(value)
            e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            e.setSingleLine(true)
            box.addView(e, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            return e
        }

        // 구분
        section("구분")
        val rgType = RadioGroup(this)
        rgType.orientation = RadioGroup.HORIZONTAL
        val rbRear = mkRadio("후면 단속")
        val rbNormal = mkRadio("일반 단속")
        rgType.addView(rbRear)
        rgType.addView(rbNormal)
        if (existing?.camType == "normal") rbNormal.isChecked = true else rbRear.isChecked = true
        box.addView(rgType)

        // 단속 방향 (필수) — v0.2.3: 방향을 지정하지 않으면 제보·추가할 수 없다(양방향 선택 없음)
        section("단속 방향 (필수 · 이 방향으로 달릴 때만 알림)")

        val headingEdit = EditText(this)
        headingEdit.inputType = InputType.TYPE_CLASS_NUMBER
        headingEdit.hint = "각도 0~359 (0=북, 90=동, 180=남, 270=서)"
        headingEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        headingEdit.setSingleLine(true)
        val hInit = existing?.headingDeg
        if (hInit != null) headingEdit.setText(hInit.toString())
        box.addView(headingEdit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val preview = TextView(this)
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        preview.setTextColor(Color.parseColor("#6A1B9A"))
        box.addView(preview)

        fun currentHeading(): Int? {
            val h = headingEdit.text.toString().trim().toIntOrNull() ?: return null
            return if (h in 0..359) h else null
        }

        fun updatePreview() {
            val h = currentHeading()
            if (h == null) {
                preview.setTextColor(Color.parseColor("#C62828"))
                preview.text = "방향을 선택하세요 — 아래 8방위 버튼 · 현재 진행 방향 · 또는 0~359 직접 입력 (방향 없이는 등록 불가)"
            } else {
                preview.setTextColor(Color.parseColor("#6A1B9A"))
                preview.text = "선택한 각도: ${headingDesc(h)}"
            }
        }

        fun setHeading(deg: Int) {
            val d = ((deg % 360) + 360) % 360
            headingEdit.setText(d.toString())
            headingEdit.setSelection(headingEdit.text.length)
            updatePreview()
        }

        headingEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updatePreview()
            }
        })

        // v0.2.3 — 지금 GPS 진행 방향을 한 번에 채워 넣는 버튼(주행 중이면 바로 사용 가능)
        val gpsDirBtn = Button(this)
        gpsDirBtn.text = "🧭 현재 진행 방향 사용"
        gpsDirBtn.isAllCaps = false
        gpsDirBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        gpsDirBtn.minWidth = 0
        gpsDirBtn.setOnClickListener {
            val h = currentRiderHeadingDeg()
            if (h == null) {
                Toast.makeText(this, "지금은 진행 방향을 알 수 없어요 — 8방위 버튼이나 각도를 직접 선택해 주세요", Toast.LENGTH_SHORT).show()
            } else {
                setHeading(h)
                Toast.makeText(this, "현재 진행 방향 ${headingDesc(h)} 선택", Toast.LENGTH_SHORT).show()
            }
        }
        val lpG = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46))
        lpG.topMargin = dp(4)
        box.addView(gpsDirBtn, lpG)

        // 8방위 버튼 (2줄 × 4개)
        val dirNames = arrayOf("북", "북동", "동", "남동", "남", "남서", "서", "북서")
        for (row in 0 until 2) {
            val rowView = LinearLayout(this)
            rowView.orientation = LinearLayout.HORIZONTAL
            for (col in 0 until 4) {
                val idx = row * 4 + col
                val deg = idx * 45
                val b = Button(this)
                b.text = "${dirNames[idx]} $deg°"
                b.isAllCaps = false
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                b.setPadding(0, 0, 0, 0)
                b.minWidth = 0
                b.setOnClickListener { setHeading(deg) }
                val lp = LinearLayout.LayoutParams(0, dp(46), 1f)
                if (col > 0) lp.leftMargin = dp(3)
                rowView.addView(b, lp)
            }
            box.addView(rowView)
        }

        // 미세 각도 조정 ±15°
        val fineRow = LinearLayout(this)
        fineRow.orientation = LinearLayout.HORIZONTAL
        val minus = Button(this)
        minus.text = "−15°"
        minus.isAllCaps = false
        minus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        minus.minWidth = 0
        minus.setOnClickListener { setHeading((currentHeading() ?: 0) - 15) }
        val plus = Button(this)
        plus.text = "+15°"
        plus.isAllCaps = false
        plus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        plus.minWidth = 0
        plus.setOnClickListener { setHeading((currentHeading() ?: 0) + 15) }
        val lpM = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpM.topMargin = dp(4)
        fineRow.addView(minus, lpM)
        val lpP = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpP.leftMargin = dp(6)
        lpP.topMargin = dp(4)
        fineRow.addView(plus, lpP)
        box.addView(fineRow)

        section("방향 메모 (선택) — 예: 천호 방향, 서하남IC 방향")
        val dirMemo = mkEdit("예: 천호 방향", existing?.directionLabel ?: "")
        section("위치 메모 (선택) — 예: 길동사거리")
        val locMemo = mkEdit("예: 길동사거리", existing?.memo ?: "")
        section("작성자 (선택, 앱에 기억)")
        val reporter = mkEdit("예: 정승우", existing?.reporter?.takeIf { it.isNotBlank() } ?: Prefs.sharedReporter(this))

        updatePreview()

        val builder = AlertDialog.Builder(this)
            .setTitle(if (isEdit) "✏ 공유 카메라 수정" else "＋ 공유 카메라 추가")
            .setView(scroll)
            .setNegativeButton("취소", null)
            .setPositiveButton(if (isEdit) "수정" else "추가", null)
        if (isEdit) builder.setNeutralButton("🗑 삭제", null)
        val dlg = builder.create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val camType = if (rbNormal.isChecked) "normal" else "rear"
                // v0.2.3 — 방향은 필수. 비어 있거나 0~359 밖이면 저장하지 않고 알려 준다.
                val heading = currentHeading()
                if (heading == null) {
                    Toast.makeText(this, "방향을 선택해야 등록할 수 있어요 — 8방위 버튼, 현재 진행 방향, 또는 각도 입력", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val dl = dirMemo.text.toString().trim()
                val memo = locMemo.text.toString().trim()
                val rp = reporter.text.toString().trim()
                if (rp.isNotBlank()) Prefs.setSharedReporter(this, rp)
                dlg.dismiss()
                saveShared(existing, lat, lng, camType, heading, dl, memo, rp)
            }
            if (isEdit && existing != null) {
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    dlg.dismiss()
                    confirmDeleteShared(existing.id)
                }
            }
        }
        dlg.show()
    }

    private fun saveShared(
        existing: SharedCam?, lat: Double, lng: Double, camType: String,
        headingDeg: Int, directionLabel: String, memo: String, reporter: String
    ) {
        val app = applicationContext
        val msg = if (existing == null) "공유 카메라에 추가했어요 · 지금 모두에게 반영돼요" else "공유 카메라를 수정했어요 · 지금 모두에게 반영돼요"
        Thread {
            val res = if (existing == null) {
                SharedCamApi.add(lat, lng, camType, headingDeg, directionLabel, memo, reporter)
            } else {
                SharedCamApi.update(existing.id, lat, lng, camType, headingDeg, directionLabel, memo, reporter)
            }
            if (res.ok) SharedCamStore.refresh(app)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (res.ok) {
                    pushSharedToMap()
                    refreshInfo()
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "저장 실패: ${res.error}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun confirmDeleteShared(id: String) {
        val cam = SharedCamStore.cams.firstOrNull { it.id == id }
        val title = cam?.let { (if (it.isRear) "후면" else "일반") + " 공유 카메라" } ?: "공유 카메라"
        AlertDialog.Builder(this)
            .setTitle("🗑 $title 삭제")
            .setMessage("이 공유 카메라를 삭제할까요? 지금 모두의 지도와 알림에서 사라져요.")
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
                    refreshInfo()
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

    private fun showReportDialog() {
        val here = currentLocation()
        if (here == null) {
            Toast.makeText(this, "위치를 알 수 없어요. 위치 권한을 허용해 주세요", Toast.LENGTH_LONG).show()
            return
        }
        val edit = EditText(this)
        edit.hint = "한 줄 메모 (예: 여기 후면 단속 시작됨)"
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), dp(4))
        box.addView(edit)
        AlertDialog.Builder(this)
            .setTitle("📍 후면카메라 제보")
            .setMessage("현재 위치를 후면 단속카메라 제보로 저장할까요? 주행 중에는 멈춘 뒤 눌러 주세요.")
            .setView(box)
            .setNegativeButton("취소", null)
            .setPositiveButton("제보하기") { _, _ ->
                val fix = AlertService.lastFix
                val acc = if (fix != null && fix.hasAccuracy()) fix.accuracy else 0f
                val bearing = if (fix != null && fix.hasBearing()) fix.bearing.toDouble() else 0.0
                val speed = if (fix != null && fix.hasSpeed()) fix.speed else 0f
                val id = Reports.add(applicationContext, here.first, here.second, acc, bearing, speed, edit.text.toString().trim())
                if (id > 0) Toast.makeText(this, "제보 저장됨 · 대기 ${Reports.pendingCount(this)}건", Toast.LENGTH_SHORT).show()
                else Toast.makeText(this, "제보 저장 실패", Toast.LENGTH_SHORT).show()
                feedCameras()
            }
            .show()
    }
}
