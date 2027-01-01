package com.teamattack.ridercam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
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
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private lateinit var statusText: TextView
    private lateinit var startBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var rearSwitch: Switch
    private lateinit var generalSwitch: Switch
    private lateinit var rearNote: TextView
    private lateinit var generalNote: TextView
    private lateinit var dataNote: TextView
    private lateinit var volumeLabel: TextView
    private lateinit var volumeBar: SeekBar
    private lateinit var reportStatus: TextView

    private var testTts: TextToSpeech? = null
    private var testReady = false
    private val testQueue = ArrayList<String>()

    private val reqBase = 101
    private val reqBg = 102

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        testTts = TextToSpeech(this, this)

        Thread {
            CameraStore.ensureLoaded(applicationContext)
            runOnUiThread { updateDataNotes() }
        }.start()
        if (Prefs.weatherAlertOn(this)) WeatherScheduler.schedule(this)
        // v0.2.2 — 앱 시작 시 공유 카메라를 미리 받아 둔다(오프라인 캐시 + 실시간 동기화)
        try {
            SharedCamStore.syncAsync(applicationContext, minIntervalMs = 30_000L)
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        updateReportStatus()
        try {
            SharedCamStore.ensureLoaded(applicationContext)
            SharedCamStore.syncAsync(applicationContext, minIntervalMs = 30_000L)
        } catch (_: Exception) {
        }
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
            params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Prefs.volume(this) / 100f)
            t.speak(text, TextToSpeech.QUEUE_ADD, params, "test")
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- UI

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun label(text: String, sizeSp: Float, bold: Boolean = false, color: Int = Color.parseColor("#1A1A1A")): TextView {
        val t = TextView(this)
        t.text = text
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        t.setTextColor(color)
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD)
        return t
    }

    private fun sectionTitle(text: String): TextView {
        val t = label(text, 13f, true, Color.parseColor("#D32F2F"))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(18)
        lp.bottomMargin = dp(6)
        t.layoutParams = lp
        return t
    }

    private fun button(text: String, bg: Int = Color.parseColor("#EEEEEE"), fg: Int = Color.parseColor("#1A1A1A")): Button {
        val b = Button(this)
        b.text = text
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        b.setTextColor(fg)
        b.isAllCaps = false
        b.setBackgroundColor(bg)
        return b
    }

    private fun buildUi(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(24), dp(20), dp(24))
        root.setBackgroundColor(Color.parseColor("#F7F7FA"))

        root.addView(label("📷 단속카메라 알림", 24f, true))
        val sub = label("라이더용 · 후면/전체 단속카메라 음성 안내 (v0.2.0)", 13f, false, Color.parseColor("#666666"))
        root.addView(sub)

        // ---- status
        root.addView(sectionTitle("상태"))
        statusText = label("꺼짐", 15f, true)
        root.addView(statusText)

        val btnRow = LinearLayout(this)
        btnRow.orientation = LinearLayout.HORIZONTAL
        val lpRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpRow.topMargin = dp(8)
        btnRow.layoutParams = lpRow

        startBtn = button("▶ 알림 시작", Color.parseColor("#D32F2F"), Color.WHITE)
        btnRow.addView(startBtn, LinearLayout.LayoutParams(0, dp(52), 1.4f))
        pauseBtn = button("⏸ 일시중지", Color.parseColor("#E0E0E0"), Color.parseColor("#1A1A1A"))
        val lpPause = LinearLayout.LayoutParams(0, dp(52), 1f)
        lpPause.leftMargin = dp(8)
        btnRow.addView(pauseBtn, lpPause)
        root.addView(btnRow)

        startBtn.setOnClickListener { onStartStopClicked() }
        pauseBtn.setOnClickListener { onPauseResumeClicked() }

        // ---- targets
        root.addView(sectionTitle("알림 대상 (기본: 전체 ON)"))
        rearSwitch = Switch(this)
        rearSwitch.text = "후면 단속 카메라"
        rearSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        rearSwitch.isChecked = Prefs.rearOn(this)
        rearSwitch.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setRearOn(this, isChecked)
            refreshServiceNotification()
        }
        root.addView(rearSwitch)
        rearNote = label("불러오는 중…", 12f, false, Color.parseColor("#777777"))
        root.addView(rearNote)

        generalSwitch = Switch(this)
        generalSwitch.text = "신호·과속 일반 카메라"
        generalSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        generalSwitch.isChecked = Prefs.generalOn(this)
        generalSwitch.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setGeneralOn(this, isChecked)
            refreshServiceNotification()
        }
        val lpGen = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpGen.topMargin = dp(8)
        generalSwitch.layoutParams = lpGen
        root.addView(generalSwitch)
        generalNote = label("불러오는 중…", 12f, false, Color.parseColor("#777777"))
        root.addView(generalNote)

        // ---- distance (오토바이용 짧은 거리 중심: 기본 30m)
        root.addView(sectionTitle("알림 거리 (오토바이는 짧게! 기본 30m)"))
        val radioGroup = RadioGroup(this)
        radioGroup.orientation = RadioGroup.HORIZONTAL
        val curDist = Prefs.distance(this)
        val options = intArrayOf(20, 30, 50, 100, 150, 200)
        for (d in options) {
            val rb = RadioButton(this)
            rb.id = View.generateViewId()
            rb.text = "${d}m"
            rb.tag = d
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            rb.isChecked = d == curDist
            val lp = RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f)
            radioGroup.addView(rb, lp)
        }
        radioGroup.setOnCheckedChangeListener { group, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId)
            val d = rb?.tag as? Int ?: return@setOnCheckedChangeListener
            Prefs.setDistance(this, d)
            refreshServiceNotification()
            updateStatus()
        }
        root.addView(radioGroup)

        // ---- volume
        root.addView(sectionTitle("음성 볼륨"))
        volumeLabel = label("음성 볼륨: ${Prefs.volume(this)}%", 15f)
        root.addView(volumeLabel)
        volumeBar = SeekBar(this)
        volumeBar.max = 100
        volumeBar.progress = Prefs.volume(this)
        volumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                volumeLabel.text = "음성 볼륨: $progress%"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                Prefs.setVolume(this@MainActivity, seekBar?.progress ?: 100)
                refreshServiceNotification()
            }
        })
        root.addView(volumeBar)

        val testBtn = button("🔊 테스트 알림 듣기", Color.parseColor("#1E88E5"), Color.WHITE)
        val lpTest = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52))
        lpTest.topMargin = dp(8)
        root.addView(testBtn, lpTest)
        testBtn.setOnClickListener {
            val d = Prefs.distance(this)
            queueTest("전방 ${d}미터 후면 단속")
            queueTest("전방 ${d}미터 신호 과속 단속")
            Toast.makeText(this, "테스트 음성을 재생합니다 (볼륨 ${Prefs.volume(this)}%)", Toast.LENGTH_SHORT).show()
        }

        // ---- 날씨·통제
        root.addView(sectionTitle("날씨·통제 · 타임라인"))
        val weatherBtn = button("🌤️ 날씨·도로통제 보기", Color.parseColor("#0288D1"), Color.WHITE)
        val lpW = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50))
        root.addView(weatherBtn, lpW)
        weatherBtn.setOnClickListener { startActivity(Intent(this, WeatherActivity::class.java)) }

        val weatherSwitch = Switch(this)
        weatherSwitch.text = "🌤️ 비·눈 · 도로통제 알림"
        weatherSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        weatherSwitch.isChecked = Prefs.weatherAlertOn(this)
        weatherSwitch.setOnCheckedChangeListener { _, on ->
            Prefs.setWeatherAlertOn(this, on)
            if (on) WeatherScheduler.schedule(this) else WeatherScheduler.cancel(this)
        }
        root.addView(weatherSwitch)
        val weatherNote = label("맑은 날엔 조용히 · 새 비·눈 / 예보 변경 / 새 송파구 도로통제만 알림 (30분 간격 체크)", 11f, false, Color.parseColor("#777777"))
        root.addView(weatherNote)

        val timelineBtn = button("📅 상세 라이더 타임라인", Color.parseColor("#5E35B1"), Color.WHITE)
        val lpT = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50))
        lpT.topMargin = dp(8)
        root.addView(timelineBtn, lpT)
        timelineBtn.setOnClickListener { startActivity(Intent(this, TimelineActivity::class.java)) }

        // ---- map
        root.addView(sectionTitle("지도·설정"))
        val mapBtn = button("🗺 주변 카메라 지도 보기", Color.parseColor("#43A047"), Color.WHITE)
        val lpMap = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52))
        root.addView(mapBtn, lpMap)
        mapBtn.setOnClickListener { startActivity(Intent(this, MapActivity::class.java)) }
        val mapNote = label(
            "📡 공유 카메라(방향별) 실시간 동기화 · 지도에서 길게 누르기 또는 ＋ 카메라 추가로 입력, 핀에서 수정·삭제\n" +
                "예: 길동사거리 후면 → '천호 방향' 지정 시 천호 방향으로 달릴 때만 알림(서하남IC 방향은 조용)",
            11f, false, Color.parseColor("#777777")
        )
        root.addView(mapNote)

        // ---- 라이더 후면카메라 제보
        root.addView(sectionTitle("라이더 후면카메라 제보"))
        val repBtn = button("📍 후면카메라 제보", Color.parseColor("#F57C00"), Color.WHITE)
        val lpRep = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52))
        root.addView(repBtn, lpRep)
        repBtn.setOnClickListener { showReportDialog() }

        reportStatus = label("대기 0건 · 업로드 0건 · 예상 보상 0일권", 13f, true, Color.parseColor("#E65100"))
        root.addView(reportStatus)

        val repRow = LinearLayout(this)
        repRow.orientation = LinearLayout.HORIZONTAL
        val upBtn = button("⬆ 지금 일괄 업로드", Color.parseColor("#EF6C00"), Color.WHITE)
        upBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        repRow.addView(upBtn, LinearLayout.LayoutParams(0, dp(46), 1f))
        val exBtn = button("📤 내보내기(JSON)", Color.parseColor("#E0E0E0"), Color.parseColor("#1A1A1A"))
        exBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        val lpEx = LinearLayout.LayoutParams(0, dp(46), 1f)
        lpEx.leftMargin = dp(6)
        repRow.addView(exBtn, lpEx)
        root.addView(repRow)
        upBtn.setOnClickListener { doUpload() }
        exBtn.setOnClickListener { exportReports() }

        val repNote = label(
            "· 제보 1건당 광고 제거 1일권 (향후 도입 예정)\n" +
            "· 같은 지점 다수 제보 시 전체 반영\n" +
            "· 5건 이상 쌓이면 자동 업로드 대기 · 내 제보는 지도에 노란핀으로 표시되고 내 알림에도 바로 포함",
            11f, false, Color.parseColor("#777777")
        )
        root.addView(repNote)

        val repRearSwitch = Switch(this)
        repRearSwitch.text = "📍 내가 제보한 후면카메라도 알림"
        repRearSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        repRearSwitch.isChecked = Prefs.reportsRearOn(this)
        repRearSwitch.setOnCheckedChangeListener { _, on -> Prefs.setReportsRearOn(this, on) }
        root.addView(repRearSwitch)

        val permBtn = button("📍 위치·알림 권한 허용 (항상 허용까지)")
        val lpPerm = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))
        lpPerm.topMargin = dp(8)
        root.addView(permBtn, lpPerm)
        permBtn.setOnClickListener { requestAllPermissions() }

        val battBtn = button("🔋 배터리 제한 해제 (백그라운드 유지)")
        val lpBatt = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))
        lpBatt.topMargin = dp(8)
        root.addView(battBtn, lpBatt)
        battBtn.setOnClickListener { requestBatteryExemption() }

        // ---- data note
        dataNote = label("데이터 불러오는 중…", 12f, false, Color.parseColor("#777777"))
        val lpNote = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpNote.topMargin = dp(18)
        dataNote.layoutParams = lpNote
        root.addView(dataNote)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#F7F7FA"))
        scroll.addView(root)
        return scroll
    }

    private fun updateDataNotes() {
        val total = CameraStore.count
        val rear = CameraStore.rearCount
        rearNote.text = "전국 ${rear}대 · 후면 단속으로 확인된 카메라 (서울경찰청 공식 목록 반영)"
        generalNote.text = "전국 ${total - rear}대 · 과속·신호·구간·통행 등 일반 단속 카메라"
        dataNote.text =
            "데이터: 전국무인교통단속카메라표준데이터 (공공데이터포털 data.go.kr 15028200) ${total}대 내장 · 불법주정차 제외\n" +
            "후면 보강(v0.2): 서울특별시경찰청 '무인교통단속용 장비 운영장소 안내[2026. 12. 28. 현재]' 공식 목록의 후면 장비(164대)를 표준데이터와 이름·좌표 매칭해 127대를 추가 (후면 88대 → ${rear}대, 서울 25개 구 · 송파구 2대)\n" +
            "정차 중(시속 10km 미만)에는 안내하지 않고, 같은 카메라는 벗어났다가 다시 접근하면 또 안내해요."
    }

    private fun updateReportStatus() {
        val pending = Reports.pendingCount(this)
        val uploaded = Reports.uploadedCount(this)
        val total = pending + uploaded
        reportStatus.text = "대기 ${pending}건 · 업로드 ${uploaded}건 · 예상 보상 ${uploaded}일권 (총 제보 ${total}건)"
    }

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
        val here = currentLatLng()
        if (here == null) {
            Toast.makeText(this, "위치를 알 수 없어요. 위치 권한을 허용하고 알림을 잠시 켜 주세요", Toast.LENGTH_LONG).show()
            return
        }
        val edit = EditText(this)
        edit.hint = "한 줄 메모 (예: 여기 후면 단속 시작됨)"
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), dp(4))
        box.addView(label("현재 위치", 13f, true))
        box.addView(label(String.format(Locale.US, "%.5f, %.5f (정확도 ±%.0fm)", here.first, here.second, here.third), 12f, false, Color.parseColor("#666666")))
        box.addView(edit)
        AlertDialog.Builder(this)
            .setTitle("📍 후면카메라 제보")
            .setView(box)
            .setMessage("이 위치를 후면 단속카메라 제보로 저장할까요? 주행 중에는 멈춘 뒤 눌러 주세요.")
            .setNegativeButton("취소", null)
            .setPositiveButton("제보하기") { _, _ ->
                val fix = AlertService.lastFix
                val bearing = if (fix != null && fix.hasBearing()) fix.bearing.toDouble() else 0.0
                val speed = if (fix != null && fix.hasSpeed()) fix.speed else 0f
                val id = Reports.add(applicationContext, here.first, here.second, here.third, bearing, speed, edit.text.toString().trim())
                updateReportStatus()
                if (id > 0) Toast.makeText(this, "제보 저장됨 · 대기 ${Reports.pendingCount(this)}건", Toast.LENGTH_SHORT).show()
                else Toast.makeText(this, "제보 저장 실패", Toast.LENGTH_SHORT).show()
            }
            .show()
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

    private fun refreshServiceNotification() {
        if (!AlertService.isRunning) return
        // sending ACTION_RESUME when not paused or ACTION_PAUSE when paused would change state,
        // so only refresh the text by re-delivering a no-op start command
        val action = if (Prefs.paused(this)) AlertService.ACTION_PAUSE else AlertService.ACTION_RESUME
        startService(Intent(this, AlertService::class.java).setAction(action))
    }

    private fun updateStatus() {
        val running = AlertService.isRunning
        val paused = Prefs.paused(this)
        startBtn.text = if (running) "■ 알림 끄기" else "▶ 알림 시작"
        pauseBtn.visibility = if (running) View.VISIBLE else View.GONE
        pauseBtn.text = if (paused) "▶ 재개" else "⏸ 일시중지"
        statusText.text = when {
            running && paused -> "일시중지됨 — 재개를 누르면 다시 안내해요"
            running -> "작동 중 · 거리 ${Prefs.distance(this)}m · 음성 ${Prefs.volume(this)}%"
            else -> "꺼짐 — 알림을 시작하면 다른 앱을 켜 둬도 백그라운드에서 안내해요"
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
