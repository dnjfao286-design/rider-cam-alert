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
import android.util.TypedValue
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
 *  v0.2.1: optional 🔧 motorcycle repair shop layer (default OFF, persisted). */
class MapActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var info: TextView
    private lateinit var repairBtn: Button
    private var baseMsg = ""

    private var repairOn = false
    @Volatile private var repairSeq = 0
    private val repairLock = Any()
    private var builtinRepair: List<RepairShop>? = null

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
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (repairOn) web.evaluateJavascript("window.setRepairEnabled(true)", null)
                feedCameras()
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

    override fun onDestroy() {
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
            c.setRequestProperty("User-Agent", "rider-cam-alert/0.2.1 (Android; repair-shop layer)")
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
                    info.text = "$baseMsg · ${finalN}대 표시 · 내 제보 ${Reports.pendingCount(this) + Reports.uploadedCount(this)}건"
                }
            }
            if (Prefs.repairOn(this)) {
                fetchRepair(lat, lon, here?.first, here?.second)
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
