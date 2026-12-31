package com.teamattack.ridercam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.LocationManager
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shows nearby cameras (within 4 km) on a Leaflet/OSM map: red = 후면, blue = 일반. */
class MapActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var info: TextView
    private var baseMsg = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.setPadding(dp(14), dp(10), dp(10), dp(4))

        val title = TextView(this)
        title.text = "주변 단속카메라 (4km)"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        title.setTextColor(Color.parseColor("#1A1A1A"))
        top.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val refresh = Button(this)
        refresh.text = "내 위치"
        refresh.isAllCaps = false
        refresh.setOnClickListener { feedCameras() }
        top.addView(refresh)

        val report = Button(this)
        report.text = "📍 제보"
        report.isAllCaps = false
        report.setTextColor(Color.WHITE)
        report.setBackgroundColor(Color.parseColor("#F57C00"))
        report.setOnClickListener { showReportDialog() }
        top.addView(report)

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
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                feedCameras()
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
