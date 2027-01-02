package com.teamattack.ridercam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * v0.2.5 — 모든 설정·기능을 한 화면에 모은 통합 설정 화면.
 *  1) 알림 설정 (거리 슬라이더 20~200m · 음성 볼륨 · 소리 테스트)
 *  2) 지도 & 부가 기능 (🔧 수리점 레이어 · ↻ 공유 카메라 지금 동기화 · 제보 후면카메라 알림)
 *  3) 후면카메라 제보 (제보 · 일괄 업로드 · JSON 내보내기)
 *  4) 날씨·통제 알림 (비·눈·도로통제 알림 · 날씨 화면 보기)
 *  5) 시스템 권한 & 상태 (위치·알림 권한 · 배터리 최적화 예외 · 상세 타임라인 · 앱 버전)
 * 홈(MainActivity)과 지도(MapActivity)의 ⚙ 버튼에서 연다.
 */
class SettingsActivity : Activity(), TextToSpeech.OnInitListener {

    private lateinit var root: LinearLayout
    private lateinit var distanceLabel: TextView
    private lateinit var volumeLabel: TextView
    private lateinit var syncStatus: TextView
    private lateinit var reportStatus: TextView
    private lateinit var permStatus: TextView
    private lateinit var dataStatus: TextView
    private var updateStatus: TextView? = null

    private var testTts: TextToSpeech? = null
    private var testReady = false
    private val testQueue = ArrayList<String>()

    private val reqBase = 101
    private val reqBg = 102

    private val distances = intArrayOf(20, 30, 50, 100, 150, 200)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        testTts = TextToSpeech(this, this)

        Thread {
            try {
                CameraStore.ensureLoaded(applicationContext)
            } catch (_: Exception) {
            }
            try {
                SharedCamStore.ensureLoaded(applicationContext)
            } catch (_: Exception) {
            }
            runOnUiThread {
                if (!isFinishing) {
                    updateSyncStatus()
                    updateReportStatus()
                    updateDataStatus()
                }
            }
        }.start()
        try {
            SharedCamStore.syncAsync(applicationContext, minIntervalMs = 30_000L) {
                runOnUiThread {
                    if (!isFinishing) {
                        updateSyncStatus()
                        updateDataStatus()
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        // v0.3.6 — “알 수 없는 앱 설치 허용” 설정에서 돌아오면 업데이트 설치 계속
        AppUpdater.resumePendingInstall(this)
        updatePermStatus()
        updateReportStatus()
        updateDataStatus()
    }

    override fun onDestroy() {
        try {
            testTts?.shutdown()
        } catch (_: Exception) {
        }
        testTts = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- TTS test

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val t = testTts
            try {
                t?.setLanguage(Locale.KOREAN)
            } catch (_: Exception) {
            }
            testReady = true
            val copy = ArrayList(testQueue)
            testQueue.clear()
            for (s in copy) speakTest(s)
        }
    }

    private fun queueTest(text: String) {
        if (testReady) speakTest(text) else testQueue.add(text)
    }

    private fun speakTest(text: String) {
        val t = testTts ?: return
        try {
            val params = Bundle()
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Prefs.volume(this) / 100f)
            t.speak(text, TextToSpeech.QUEUE_ADD, params, "test")
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- UI helpers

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

    private fun button(text: String, bg: Int, fg: Int): Button {
        val b = Button(this)
        b.text = text
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
        b.setTextColor(fg)
        b.isAllCaps = false
        b.setTypeface(Typeface.DEFAULT_BOLD)
        b.background = rounded(bg, 12)
        b.elevation = 0f
        b.setPadding(dp(10), 0, dp(10), 0)
        return b
    }

    private fun addCard(title: String): LinearLayout {
        val t = label(title, 13f, true, Color.parseColor("#1E88E5"))
        val lpT = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpT.topMargin = dp(18)
        lpT.bottomMargin = dp(6)
        lpT.leftMargin = dp(6)
        root.addView(t, lpT)
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(16), dp(14), dp(16), dp(14))
        c.background = rounded(Color.WHITE, 18)
        c.elevation = dp(1).toFloat()
        root.addView(c, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return c
    }

    private fun <T : View> add(parent: LinearLayout, v: T, topMargin: Int = 0, height: Int? = null): T {
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            if (height != null) dp(height) else LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(topMargin)
        parent.addView(v, lp)
        return v
    }

    private fun nearestDistanceIndex(d: Int): Int {
        var best = 0
        var bestDiff = Int.MAX_VALUE
        for (i in distances.indices) {
            val diff = Math.abs(distances[i] - d)
            if (diff < bestDiff) {
                bestDiff = diff
                best = i
            }
        }
        return best
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi(): View {
        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#F2F4F7"))
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18), dp(22), dp(18), dp(28))
        scroll.addView(root)

        // 헤더
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val back = TextView(this)
        back.text = "←"
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        back.setTextColor(Color.parseColor("#1A1A1A"))
        back.setPadding(dp(6), dp(2), dp(16), dp(4))
        back.setOnClickListener { finish() }
        header.addView(back)
        header.addView(label("⚙ 설정", 24f, true))
        root.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val sub = label("알림·지도·날씨·권한 설정을 여기서 한 번에 바꿀 수 있어요", 12.5f, false, Color.parseColor("#777777"))
        val lpSub = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpSub.topMargin = dp(2)
        lpSub.leftMargin = dp(6)
        root.addView(sub, lpSub)

        // ── 1. 알림 설정
        val c1 = addCard("알림 설정 (후면 전용)")
        distanceLabel = label("알림 거리: ${Prefs.distance(this)}m", 15f, true)
        add(c1, distanceLabel)
        val distBar = SeekBar(this)
        distBar.max = distances.size - 1
        distBar.progress = nearestDistanceIndex(Prefs.distance(this))
        add(c1, distBar, topMargin = 4)
        add(c1, label("20m · 30m · 50m · 100m · 150m · 200m (기본 50m)", 11.5f, false, Color.parseColor("#888888")))
        add(c1, label("속도에 맞춰 미리 알려드려요 — 빠를수록 조금 더 앞에서 울려요", 11.5f, false, Color.parseColor("#1E88E5")))
        distBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val idx = progress.coerceIn(0, distances.size - 1)
                distanceLabel.text = "알림 거리: ${distances[idx]}m"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val idx = (seekBar?.progress ?: 0).coerceIn(0, distances.size - 1)
                Prefs.setDistance(this@SettingsActivity, distances[idx])
                refreshServiceNotification()
            }
        })

        volumeLabel = label("음성 볼륨: ${Prefs.volume(this)}%", 15f, true)
        add(c1, volumeLabel, topMargin = 14)
        val volBar = SeekBar(this)
        volBar.max = 100
        volBar.progress = Prefs.volume(this)
        add(c1, volBar, topMargin = 4)
        volBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                volumeLabel.text = "음성 볼륨: $progress%"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                Prefs.setVolume(this@SettingsActivity, seekBar?.progress ?: 100)
                refreshServiceNotification()
            }
        })

        val testBtn = button("🔊 알림 소리 테스트", Color.parseColor("#1E88E5"), Color.WHITE)
        add(c1, testBtn, topMargin = 12, height = 50)
        testBtn.setOnClickListener {
            val d = Prefs.distance(this)
            queueTest("전방 ${d}미터 후면 단속")
            Toast.makeText(this, "테스트 음성을 재생합니다 (볼륨 ${Prefs.volume(this)}%)", Toast.LENGTH_SHORT).show()
        }

        // ── 2. 지도 & 부가 기능
        val c2 = addCard("지도 & 부가 기능")
        val repairSwitch = Switch(this)
        repairSwitch.text = "🔧 오토바이 수리점 레이어 표시"
        repairSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        repairSwitch.isChecked = Prefs.repairOn(this)
        repairSwitch.setOnCheckedChangeListener { _, on -> Prefs.setRepairOn(this, on) }
        add(c2, repairSwitch)

        val syncBtn = button("↻ 공유 카메라 지금 동기화", Color.parseColor("#546E7A"), Color.WHITE)
        add(c2, syncBtn, topMargin = 12, height = 48)
        syncStatus = label("", 12f, false, Color.parseColor("#777777"))
        add(c2, syncStatus, topMargin = 4)
        syncBtn.setOnClickListener {
            syncStatus.text = "공유 카메라 동기화 중…"
            SharedCamStore.syncAsync(applicationContext, force = true) { ok ->
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    when (ok) {
                        true -> {
                            syncStatus.text = "✓ 공유 카메라 ${SharedCamStore.cams.size}대 동기화됨"
                            Toast.makeText(this, "공유 카메라 ${SharedCamStore.cams.size}대 동기화됨", Toast.LENGTH_SHORT).show()
                        }
                        false -> {
                            syncStatus.text = "동기화 실패 — 저장된 ${SharedCamStore.cams.size}대 유지"
                            Toast.makeText(this, "공유 카메라를 불러오지 못했어요 (오프라인 · 저장된 ${SharedCamStore.cams.size}대 표시)", Toast.LENGTH_SHORT).show()
                        }
                        else -> syncStatus.text = "이미 동기화 중이에요 — 잠시 후 다시 눌러 주세요"
                    }
                    updateDataStatus()
                }
            }
        }
        updateSyncStatus()

        val repRearSwitch = Switch(this)
        repRearSwitch.text = "📍 내가 제보한 후면카메라도 알림"
        repRearSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        repRearSwitch.isChecked = Prefs.reportsRearOn(this)
        repRearSwitch.setOnCheckedChangeListener { _, on -> Prefs.setReportsRearOn(this, on) }
        add(c2, repRearSwitch, topMargin = 10)

        // ── 3. 후면카메라 제보
        val c3 = addCard("후면카메라 제보")
        val repBtn = button("📍 후면카메라 제보", Color.parseColor("#F57C00"), Color.WHITE)
        add(c3, repBtn, height = 48)
        repBtn.setOnClickListener { showReportDialog() }
        reportStatus = label("대기 0건 · 업로드 0건 · 예상 보상 0일권", 13f, true, Color.parseColor("#E65100"))
        add(c3, reportStatus, topMargin = 8)

        val repRow = LinearLayout(this)
        repRow.orientation = LinearLayout.HORIZONTAL
        val upBtn = button("⬆ 지금 일괄 업로드", Color.parseColor("#EF6C00"), Color.WHITE)
        upBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        repRow.addView(upBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
        val exBtn = button("📤 내보내기(JSON)", Color.parseColor("#E3E6EB"), Color.parseColor("#1A1A1A"))
        exBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        val lpEx = LinearLayout.LayoutParams(0, dp(44), 1f)
        lpEx.leftMargin = dp(8)
        repRow.addView(exBtn, lpEx)
        add(c3, repRow, topMargin = 10)
        upBtn.setOnClickListener { doUpload() }
        exBtn.setOnClickListener { exportReports() }

        add(
            c3,
            label(
                "· 지금은 소수 인원이 같이 쓰는 단계라, 위치·방향을 찍어 저장하면 바로 모두에게 공유돼요\n" +
                    "· 지도 왼쪽 아래 🚨 제보 버튼으로도 바로 제보할 수 있어요 (사고·위험 제보 포함)\n" +
                    "· 핀 선택기에서 위치를 찍으면 위도·경도 대신 주소로 보여요\n" +
                    "· 같은 지점 다수 제보 시 전체 반영 · 5건 이상 쌓이면 자동 업로드 대기 · 내 제보는 지도에 노란핀으로 표시",
                11f, false, Color.parseColor("#777777")
            ),
            topMargin = 8
        )

        // ── 4. 날씨·통제 알림
        val c4 = addCard("날씨·통제 알림")
        val weatherSwitch = Switch(this)
        weatherSwitch.text = "🌤️ 비·눈 · 도로통제 알림"
        weatherSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        weatherSwitch.isChecked = Prefs.weatherAlertOn(this)
        weatherSwitch.setOnCheckedChangeListener { _, on ->
            Prefs.setWeatherAlertOn(this, on)
            if (on) WeatherScheduler.schedule(this) else WeatherScheduler.cancel(this)
        }
        add(c4, weatherSwitch)
        add(
            c4,
            label("맑은 날엔 조용히 · 새 비·눈 / 예보 변경 / 새 송파구 도로통제만 알림 (30분 간격 체크)", 11.5f, false, Color.parseColor("#777777")),
            topMargin = 4
        )
        val weatherBtn = button("🌤️ 날씨·도로통제 보기", Color.parseColor("#0288D1"), Color.WHITE)
        add(c4, weatherBtn, topMargin = 12, height = 48)
        weatherBtn.setOnClickListener { startActivity(Intent(this, WeatherActivity::class.java)) }

        // ── 5. 시스템 권한 & 상태
        val c5 = addCard("시스템 권한 & 상태")
        permStatus = label("권한 확인 중…", 13f, false, Color.parseColor("#555555"))
        add(c5, permStatus)
        val permBtn = button("📍 위치·알림 권한 허용 (항상 허용까지)", Color.parseColor("#1E88E5"), Color.WHITE)
        add(c5, permBtn, topMargin = 10, height = 48)
        permBtn.setOnClickListener { requestAllPermissions() }
        val battBtn = button("🔋 배터리 최적화 예외 설정", Color.parseColor("#ECEFF1"), Color.parseColor("#1A1A1A"))
        add(c5, battBtn, topMargin = 8, height = 48)
        battBtn.setOnClickListener { requestBatteryExemption() }
        val timelineBtn = button("📅 상세 라이더 타임라인 보기", Color.parseColor("#5E35B1"), Color.WHITE)
        add(c5, timelineBtn, topMargin = 8, height = 48)
        timelineBtn.setOnClickListener { startActivity(Intent(this, TimelineActivity::class.java)) }

        dataStatus = label("", 12f, false, Color.parseColor("#777777"))
        add(c5, dataStatus, topMargin = 12)
        add(c5, label(appVersionText(), 13f, true, Color.parseColor("#333333")), topMargin = 6)

        // v0.3.6 — 앱 업데이트: 현재 버전 표시 + 🔄 업데이트 확인(쿨다운 무시하고 즉시 확인)
        val updateBtn = button("🔄 업데이트 확인", Color.parseColor("#F59E0B"), Color.parseColor("#111827"))
        add(c5, updateBtn, topMargin = 10, height = 48)
        val us = label("현재 버전 v${AppUpdater.currentVersion(this)} · 새 버전이 있으면 바로 설치할 수 있어요", 11.5f, false, Color.parseColor("#777777"))
        add(c5, us, topMargin = 4)
        updateStatus = us
        updateBtn.setOnClickListener {
            val st = updateStatus
            if (st != null) st.text = "업데이트 확인 중…"
            AppUpdater.manualCheck(this) { msg ->
                runOnUiThread {
                    if (!isFinishing) updateStatus?.text = msg
                }
            }
        }

        return scroll
    }

    private fun appVersionText(): String {
        return try {
            val pi = packageManager.getPackageInfo(packageName, 0)
            val name = pi.versionName ?: ""
            val code: Long = if (Build.VERSION.SDK_INT >= 28) {
                pi.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                val c = pi.versionCode
                c.toLong()
            }
            "앱 버전 v$name (versionCode $code)"
        } catch (_: Exception) {
            "앱 버전 v0.3.6 (versionCode 15)"
        }
    }

    private fun updateSyncStatus() {
        val n = SharedCamStore.cams.size
        syncStatus.text = if (n > 0) "공유 카메라 ${n}대 · 지도 열면 30초마다 자동 새로고침" else "저장된 공유 카메라 없음 (↻ 로 지금 동기화)"
    }

    private fun updateDataStatus() {
        val rear = CameraStore.rearCount
        val shared = SharedCamStore.cams.size
        val rearText = if (rear > 0) "${rear}대" else "불러오는 중…"
        dataStatus.text = "내장 후면 카메라 $rearText · 공유 카메라 ${shared}대"
    }

    private fun updateReportStatus() {
        val pending = Reports.pendingCount(this)
        val uploaded = Reports.uploadedCount(this)
        val total = pending + uploaded
        reportStatus.text = "대기 ${pending}건 · 업로드 ${uploaded}건 · 예상 보상 ${uploaded}일권 (총 제보 ${total}건)"
    }

    private fun updatePermStatus() {
        val loc = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val bg = if (Build.VERSION.SDK_INT >= 29) {
            checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        } else loc
        val notif = if (Build.VERSION.SDK_INT >= 33) {
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val batt = try {
            (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
        } catch (_: Exception) {
            false
        }
        permStatus.text = "위치 ${if (loc) "✓ 허용" else "✗ 미허용"}${if (bg) " (항상)" else ""} · 알림 ${if (notif) "✓" else "✗"} · 배터리 예외 ${if (batt) "✓" else "✗"}"
        permStatus.setTextColor(Color.parseColor(if (loc && bg && notif) "#2E7D32" else "#C62828"))
    }

    private fun refreshServiceNotification() {
        if (!AlertService.isRunning) return
        val action = if (Prefs.paused(this)) AlertService.ACTION_PAUSE else AlertService.ACTION_RESUME
        startService(Intent(this, AlertService::class.java).setAction(action))
    }

    // ---------------------------------------------------------------- 후면카메라 제보 (v0.2.0 기능 유지)

    private fun currentLatLng(): Triple<Double, Double, Float>? {
        val fix = AlertService.lastFix
        if (fix != null) return Triple(fix.latitude, fix.longitude, if (fix.hasAccuracy()) fix.accuracy else 0f)
        if (!hasFineLocation(this)) return null
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            val loc = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
            if (loc != null) Triple(loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else 0f) else null
        } catch (_: Exception) {
            null
        }
    }

    private fun showReportDialog() {
        // v0.3.6 — 위도·경도 숫자만 보여 주고 바로 저장하던 방식을 지도 핀 선택기로 바꿨다.
        //   지도에서 핀을 끌거나 탭/5m 버튼으로 위치를 맞추고(주소 표시) → 방향 찍기 → 바로 공유(rider_cam_shared) 등록.
        try {
            val i = Intent(this, MapActivity::class.java)
            i.putExtra(MapActivity.EXTRA_START_REPORT, true)
            startActivity(i)
        } catch (_: Exception) {
            Toast.makeText(this, "지도를 열지 못했어요. 잠시 후 다시 시도해 주세요", Toast.LENGTH_SHORT).show()
        }
    }

    private fun doUpload() {
        val pending = Reports.pendingCount(this)
        if (pending == 0) {
            Toast.makeText(this, "대기 중인 제보가 없어요", Toast.LENGTH_SHORT).show()
            return
        }
        val res = Reports.uploadPending(applicationContext)
        if (res == null) {
            Toast.makeText(this, "업로드 서버 준비 중 — 제보 ${pending}건은 로컬 대기열에 안전하게 저장돼 있어요. '내보내기(JSON)'로 백업·전송할 수 있어요", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
        }
        updateReportStatus()
    }

    private fun exportReports() {
        val json = Reports.exportJson(applicationContext)
        if (Reports.pendingCount(this) + Reports.uploadedCount(this) == 0) {
            Toast.makeText(this, "내보낼 제보가 없어요", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val i = Intent(Intent.ACTION_SEND)
            i.type = "text/plain"
            i.putExtra(Intent.EXTRA_SUBJECT, "rider_cam_reports.json")
            i.putExtra(Intent.EXTRA_TEXT, json)
            startActivity(Intent.createChooser(i, "제보 JSON 내보내기"))
        } catch (_: Exception) {
            Toast.makeText(this, "공유할 앱이 없어요", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------- permissions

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
        updatePermStatus()
    }

    private fun requestBatteryExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "이미 배터리 제한 없음 ✓", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "설정 → 배터리 → 최적화에서 이 앱을 '제한 없음'으로 바꿔주세요", Toast.LENGTH_LONG).show()
            }
        }
    }
}
