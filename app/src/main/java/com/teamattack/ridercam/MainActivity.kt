package com.teamattack.ridercam

import android.Manifest
import android.app.Activity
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
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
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
        val sub = label("라이더용 · 후면/전체 단속카메라 음성 안내 (MVP v0.1.0)", 13f, false, Color.parseColor("#666666"))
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

        // ---- distance
        root.addView(sectionTitle("알림 거리"))
        val radioGroup = RadioGroup(this)
        radioGroup.orientation = RadioGroup.HORIZONTAL
        val curDist = Prefs.distance(this)
        val options = intArrayOf(150, 200, 300)
        for (d in options) {
            val rb = RadioButton(this)
            rb.id = View.generateViewId()
            rb.text = "${d}m"
            rb.tag = d
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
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
            queueTest("전방 ${d}미터 후면 단속 카메라입니다.")
            queueTest("전방 ${d}미터 신호 과속 단속 카메라입니다.")
            Toast.makeText(this, "테스트 음성을 재생합니다 (볼륨 ${Prefs.volume(this)}%)", Toast.LENGTH_SHORT).show()
        }

        // ---- map
        root.addView(sectionTitle("지도·설정"))
        val mapBtn = button("🗺 주변 카메라 지도 보기", Color.parseColor("#43A047"), Color.WHITE)
        val lpMap = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52))
        root.addView(mapBtn, lpMap)
        mapBtn.setOnClickListener { startActivity(Intent(this, MapActivity::class.java)) }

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
        rearNote.text = "전국 ${rear}대 · 공공데이터에 '후면'으로 표기된 카메라"
        generalNote.text = "전국 ${total - rear}대 · 과속·신호·구간·통행 등 일반 단속 카메라"
        dataNote.text =
            "데이터: 전국무인교통단속카메라표준데이터 (공공데이터포털 data.go.kr 15028200, 수정일 2026-12-09) ${total}대 내장 · 불법주정차 단속 11,567대 제외\n" +
            "※ 공공데이터에는 촬영 방향(전면/후면) 항목이 없어, 설치장소에 '후면'이라고 적힌 카메라만 후면으로 분류했어요.\n" +
            "정차 중(시속 10km 미만)에는 안내하지 않고, 같은 카메라는 벗어났다가 다시 접근하면 또 안내해요."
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
