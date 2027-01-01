package com.teamattack.ridercam

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * v0.2.5 — 깔끔한 홈 화면: 상태 카드 + 큰 알림 시작/일시정지 + 🗺 지도 열기 + ⚙ 설정.
 * 알림 거리·볼륨·수리점 레이어·날씨·제보·권한·타임라인 등 모든 설정/기능은 SettingsActivity 한 화면에 모았다.
 */
class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var statusDetail: TextView
    private lateinit var startBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var dataNote: TextView

    private val reqBase = 101
    private val reqBg = 102

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())

        Thread {
            try {
                CameraStore.ensureLoaded(applicationContext)
            } catch (_: Exception) {
            }
            try {
                SharedCamStore.ensureLoaded(applicationContext)
            } catch (_: Exception) {
            }
            runOnUiThread { if (!isFinishing) updateDataNote() }
        }.start()
        if (Prefs.weatherAlertOn(this)) WeatherScheduler.schedule(this)
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        try {
            SharedCamStore.ensureLoaded(applicationContext)
            SharedCamStore.syncAsync(applicationContext, minIntervalMs = 30_000L) {
                runOnUiThread { if (!isFinishing) updateDataNote() }
            }
        } catch (_: Exception) {
        }
        updateDataNote()
    }

    // ---------------------------------------------------------------- UI

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(bg: Int, radiusDp: Int, strokeDp: Int = 0, strokeColor: Int? = null): GradientDrawable {
        val g = GradientDrawable()
        g.cornerRadius = dp(radiusDp).toFloat()
        g.setColor(bg)
        if (strokeColor != null && strokeDp > 0) g.setStroke(dp(strokeDp), strokeColor)
        return g
    }

    private fun label(text: String, sizeSp: Float, bold: Boolean = false, color: Int = Color.parseColor("#1A1A1A")): TextView {
        val t = TextView(this)
        t.text = text
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        t.setTextColor(color)
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD)
        return t
    }

    private fun button(text: String, bg: Int, fg: Int, stroke: Int? = null): Button {
        val b = Button(this)
        b.text = text
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        b.setTextColor(fg)
        b.isAllCaps = false
        b.setTypeface(Typeface.DEFAULT_BOLD)
        b.background = rounded(bg, 14, if (stroke != null) 1 else 0, stroke)
        b.elevation = 0f
        return b
    }

    private fun buildUi(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(22), dp(30), dp(22), dp(24))
        root.setBackgroundColor(Color.parseColor("#F2F4F7"))

        root.addView(label("📷 단속카메라 알림", 26f, true))
        val sub = label("후면 단속카메라 전용 · v0.2.6", 13f, false, Color.parseColor("#666666"))
        val lpSub = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpSub.topMargin = dp(2)
        root.addView(sub, lpSub)

        // ---- 상태 카드
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(18), dp(16), dp(18), dp(16))
        card.background = rounded(Color.WHITE, 18)
        card.elevation = dp(1).toFloat()
        val lpCard = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpCard.topMargin = dp(22)
        root.addView(card, lpCard)

        card.addView(label("상태", 12.5f, true, Color.parseColor("#1E88E5")))
        statusText = label("꺼짐", 20f, true)
        val lpSt = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpSt.topMargin = dp(6)
        card.addView(statusText, lpSt)
        statusDetail = label("알림 거리 30m · 음성 100% · 후면 전용", 14f, false, Color.parseColor("#555555"))
        val lpSd = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpSd.topMargin = dp(6)
        card.addView(statusDetail, lpSd)

        // ---- 시작/일시정지 (크게)
        startBtn = button("▶ 알림 시작", Color.parseColor("#D32F2F"), Color.WHITE)
        val lpStart = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64))
        lpStart.topMargin = dp(18)
        root.addView(startBtn, lpStart)
        startBtn.setOnClickListener { onStartStopClicked() }

        pauseBtn = button("⏸ 일시중지", Color.parseColor("#E3E6EB"), Color.parseColor("#1A1A1A"))
        val lpPause = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54))
        lpPause.topMargin = dp(10)
        root.addView(pauseBtn, lpPause)
        pauseBtn.setOnClickListener { onPauseResumeClicked() }

        // ---- 지도 열기 (주 버튼)
        val mapBtn = button("🗺 지도 열기", Color.parseColor("#2E7D32"), Color.WHITE)
        val lpMap = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(60))
        lpMap.topMargin = dp(26)
        root.addView(mapBtn, lpMap)
        mapBtn.setOnClickListener { startActivity(Intent(this, MapActivity::class.java)) }

        // ---- 설정
        val setBtn = button("⚙ 설정", Color.WHITE, Color.parseColor("#1A1A1A"), Color.parseColor("#C9CED6"))
        val lpSet = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56))
        lpSet.topMargin = dp(12)
        root.addView(setBtn, lpSet)
        setBtn.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }

        // ---- 작은 데이터 메모
        dataNote = label("불러오는 중…", 12f, false, Color.parseColor("#888888"))
        dataNote.gravity = Gravity.CENTER
        val lpNote = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpNote.topMargin = dp(24)
        root.addView(dataNote, lpNote)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#F2F4F7"))
        scroll.isFillViewport = true
        scroll.addView(root)
        return scroll
    }

    private fun updateDataNote() {
        val rear = CameraStore.rearCount
        val shared = SharedCamStore.cams.size
        val rearPart = if (rear > 0) "전국 후면 단속카메라 ${rear}대" else "후면 단속카메라 불러오는 중…"
        dataNote.text = "$rearPart 내장 · 공유 ${shared}대 · 지도에서 30초마다 자동 새로고침"
    }

    private fun onStartStopClicked() {
        if (AlertService.isRunning) {
            startService(Intent(this, AlertService::class.java).setAction(AlertService.ACTION_STOP))
            Prefs.setRunning(this, false)
            Prefs.setPaused(this, false)
            statusText.postDelayed({ updateStatus() }, 400)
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
        statusText.postDelayed({ updateStatus() }, 600)
    }

    private fun onPauseResumeClicked() {
        if (!AlertService.isRunning) return
        val nowPaused = Prefs.paused(this)
        if (nowPaused) {
            Prefs.setPaused(this, false)
            startService(Intent(this, AlertService::class.java).setAction(AlertService.ACTION_RESUME))
        } else {
            Prefs.setPaused(this, true)
            startService(Intent(this, AlertService::class.java).setAction(AlertService.ACTION_PAUSE))
        }
        statusText.postDelayed({ updateStatus() }, 300)
    }

    private fun updateStatus() {
        val running = AlertService.isRunning
        val paused = Prefs.paused(this)
        startBtn.text = if (running) "■ 알림 끄기" else "▶ 알림 시작"
        startBtn.background = rounded(
            if (running) Color.parseColor("#37474F") else Color.parseColor("#D32F2F"), 14
        )
        pauseBtn.visibility = if (running) View.VISIBLE else View.GONE
        pauseBtn.text = if (paused) "▶ 재개" else "⏸ 일시중지"
        statusDetail.text = "알림 거리 ${Prefs.distance(this)}m · 음성 ${Prefs.volume(this)}% · 후면 전용"
        when {
            running && paused -> {
                statusText.text = "일시중지됨"
                statusText.setTextColor(Color.parseColor("#EF6C00"))
            }
            running -> {
                statusText.text = "작동 중"
                statusText.setTextColor(Color.parseColor("#2E7D32"))
            }
            else -> {
                statusText.text = "꺼짐"
                statusText.setTextColor(Color.parseColor("#1A1A1A"))
            }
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
