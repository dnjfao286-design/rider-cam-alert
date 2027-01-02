package com.teamattack.ridercam

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

fun hasFineLocation(c: Context): Boolean =
    c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

/**
 * Foreground service: listens to GPS continuously (even while other apps such as
 * 배민/쿠팡/티맵 are on screen) and announces nearby enforcement cameras with Korean TTS.
 */
class AlertService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START = "com.teamattack.ridercam.action.START"
        const val ACTION_PAUSE = "com.teamattack.ridercam.action.PAUSE"
        const val ACTION_RESUME = "com.teamattack.ridercam.action.RESUME"
        const val ACTION_STOP = "com.teamattack.ridercam.action.STOP"

        private const val CHANNEL_FG = "rider_cam_foreground"
        private const val CHANNEL_ALERT = "rider_cam_alert"
        private const val NOTIF_FG = 1001
        private const val NOTIF_ALERT = 1002

        /** v0.2.4 — TTS 완료 콜백이 오지 않아도 일시적 오디오 포커스를 반드시 돌려주는 시간 한도. */
        private const val FOCUS_TIMEOUT_MS = 15_000L

        @Volatile
        var isRunning = false

        @Volatile
        var lastFix: Location? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val weatherHandler = Handler(Looper.getMainLooper())
    private val weatherRunnable = object : Runnable {
        override fun run() {
            try {
                if (Prefs.weatherAlertOn(applicationContext)) WeatherMonitor.checkAsync(applicationContext)
            } catch (_: Exception) {
            }
            weatherHandler.postDelayed(this, 30 * 60 * 1000L)
        }
    }
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null
    // v0.2.4 — 내비게이션 안내 오디오 속성 + 일시적 오디오 포커스 + 통화 중 진동 보조
    private var focusRequest: AudioFocusRequest? = null
    private var focusHeld = false
    private val focusTimeoutRunnable = Runnable { abandonTransientFocus() }
    private var paused = false
    private var updatesOn = false
    private var lastLoc: Location? = null
    private var lastGoodGps: Location? = null
    private var heading: Double? = null
    private var lastNotifText = ""
    @Volatile
    private var storeReady = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onFix(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
        }

        override fun onProviderEnabled(provider: String) {
        }

        override fun onProviderDisabled(provider: String) {
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannels()
        paused = Prefs.paused(this)
        tts = TextToSpeech(this, this)
        try {
            val notif = buildForegroundNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_FG, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_FG, notif)
            }
        } catch (e: Exception) {
            isRunning = false
            stopSelf()
            return
        }
        isRunning = true
        lastNotifText = summaryText()
        try {
            SharedCamStore.ensureLoaded(applicationContext)
        } catch (_: Exception) {
        }
        Thread {
            try {
                CameraStore.ensureLoaded(applicationContext)
            } catch (_: Exception) {
            }
            storeReady = true
            mainHandler.post { startLocationUpdatesIfPossible() }
        }.start()
        weatherHandler.removeCallbacks(weatherRunnable)
        weatherHandler.postDelayed(weatherRunnable, 10000L)
    }

    private fun stopWeatherLoop() {
        weatherHandler.removeCallbacks(weatherRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                paused = true
                Prefs.setPaused(this, true)
                refreshForegroundNotification()
            }
            ACTION_RESUME -> {
                paused = false
                Prefs.setPaused(this, false)
                refreshForegroundNotification()
            }
            ACTION_START -> {
                paused = false
                Prefs.setPaused(this, false)
                Prefs.setRunning(this, true)
                refreshForegroundNotification()
            }
            else -> {
                // system restarted the service; keep the saved pause state
                paused = Prefs.paused(this)
                refreshForegroundNotification()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopLocationUpdates()
        stopWeatherLoop()
        abandonTransientFocus()
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ttsReady = false
        isRunning = false
        super.onDestroy()
    }

    // ---------------------------------------------------------------- TTS

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val t = tts ?: return
            try {
                t.setLanguage(Locale.KOREAN)
                t.setAudioAttributes(guidanceAttributes())
                // v0.2.4 — 안내 음성이 끝나면(또는 오류·중단 시) 일시적 오디오 포커스를 바로 돌려준다.
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                    }

                    override fun onDone(utteranceId: String?) {
                        mainHandler.post { abandonTransientFocus() }
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        mainHandler.post { abandonTransientFocus() }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post { abandonTransientFocus() }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        mainHandler.post { abandonTransientFocus() }
                    }
                })
            } catch (_: Exception) {
            }
            ttsReady = true
            val p = pendingSpeech
            pendingSpeech = null
            if (p != null) speak(p)
        }
    }

    /** v0.2.4 — 내비게이션 안내와 같은 오디오 속성(USAGE_ASSISTANCE_NAVIGATION_GUIDANCE + CONTENT_TYPE_SPEECH). */
    private fun guidanceAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun speak(text: String) {
        // v0.2.4 — 통화 중이면 블루투스 HFP가 TTS를 막아도 진동으로 먼저 알린다.
        vibrateIfInCall()
        val t = tts
        if (t != null && ttsReady) {
            try {
                // v0.2.4 — KEY_PARAM_STREAM(STREAM_MUSIC) 지정을 제거해 onInit에서 설정한 내비게이션 안내 오디오 속성이 그대로 쓰이게 한다.
                requestTransientFocus()
                val params = Bundle()
                params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Prefs.volume(this) / 100f)
                t.speak(text, TextToSpeech.QUEUE_ADD, params, "camera-alert")
            } catch (_: Exception) {
            }
        } else {
            pendingSpeech = text
        }
    }

    /**
     * v0.2.4 — 잠시 동안 다른 오디오(음악·내비)를 낮추고(DUCK) 안내 음성을 들려줄 수 있게
     * AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK 로 일시적 오디오 포커스를 요청한다. UtteranceProgressListener onDone/onError
     * 또는 FOCUS_TIMEOUT_MS 후에 포커스를 돌려준다.
     */
    private fun requestTransientFocus() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(guidanceAttributes())
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { }
                .build()
                .also { focusRequest = it }
            val res = am.requestAudioFocus(req)
            if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focusHeld = true
                mainHandler.removeCallbacks(focusTimeoutRunnable)
                mainHandler.postDelayed(focusTimeoutRunnable, FOCUS_TIMEOUT_MS)
            }
        } catch (_: Exception) {
        }
    }

    private fun abandonTransientFocus() {
        mainHandler.removeCallbacks(focusTimeoutRunnable)
        if (!focusHeld) return
        focusHeld = false
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val req = focusRequest ?: return
            am.abandonAudioFocusRequest(req)
        } catch (_: Exception) {
        }
    }

    /**
     * v0.2.4 — 통화 중(MODE_IN_CALL / MODE_IN_COMMUNICATION)에는 TTS가 블루투스 HFP 등에 막힐 수 있어
     * 짧고 구분되는 진동 패턴으로 단속카메라를 알린다. VIBRATE 권한이 없거나 진동 모터가 없으면 조용히 넘어간다.
     */
    private fun vibrateIfInCall() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val mode = am.mode
            if (mode != AudioManager.MODE_IN_CALL && mode != AudioManager.MODE_IN_COMMUNICATION) return
            if (checkSelfPermission(Manifest.permission.VIBRATE) != PackageManager.PERMISSION_GRANTED) return
            val vibe: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibe == null || !vibe.hasVibrator()) return
            // 길게-짧게-길게-짧게-더 길게 (0.28s / 0.12s / 0.28s / 0.12s / 0.55s) — 일반 알림과 구분되는 통화 중 카메라 신호
            val pattern = longArrayOf(0L, 280L, 120L, 280L, 120L, 550L)
            vibe.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- location

    private fun startLocationUpdatesIfPossible() {
        if (updatesOn) return
        if (!hasFineLocation(this)) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(
            LocationManager.GPS_PROVIDER to 1000L,
            LocationManager.NETWORK_PROVIDER to 2000L
        )
        for ((p, interval) in providers) {
            try {
                if (lm.isProviderEnabled(p)) {
                    lm.requestLocationUpdates(p, interval, 0f, listener, Looper.getMainLooper())
                    updatesOn = true
                }
            } catch (_: Exception) {
            }
        }
        // seed with last known position so the map/notification has something right away
        try {
            val seed = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (seed != null) onFix(seed)
        } catch (_: Exception) {
        }
    }

    private fun stopLocationUpdates() {
        if (!updatesOn) return
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.removeUpdates(listener)
        } catch (_: Exception) {
        }
        updatesOn = false
    }

    private fun onFix(location: Location) {
        val nowMs = System.currentTimeMillis()
        val accM = if (location.hasAccuracy()) location.accuracy else Float.MAX_VALUE
        val isGps = location.provider == LocationManager.GPS_PROVIDER
        if (isGps && accM <= 25f) lastGoodGps = location
        // v0.3.6 — 저정확도 NETWORK fix(accuracy > 50m)가 최근 3초 이내의 정확한 GPS fix(<= 25m) 위치·속도·heading을 덮어쓰지 않도록 보호
        if (!isGps && location.provider == LocationManager.NETWORK_PROVIDER && accM > 50f) {
            val good = lastGoodGps
            if (good != null && nowMs - good.time <= 3000L) return
        }
        lastFix = location
        val prev = lastLoc
        lastLoc = location

        var speed = if (location.hasSpeed()) location.speed else 0f
        if (!location.hasSpeed() && prev != null) {
            val dt = (location.time - prev.time) / 1000.0
            if (dt > 0.2) {
                val dd = Geo.distance(prev.latitude, prev.longitude, location.latitude, location.longitude)
                speed = (dd / dt).toFloat()
            }
        }
        if (speed.isNaN() || speed < 0f) speed = 0f

        // heading: prefer GPS bearing while moving; otherwise derive from movement between fixes
        if (location.hasBearing() && speed > 1.5f) {
            heading = location.bearing.toDouble()
        } else if (prev != null && speed > 1.5f) {
            val dd = Geo.distance(prev.latitude, prev.longitude, location.latitude, location.longitude)
            if (dd > 5.0) {
                heading = Geo.bearing(prev.latitude, prev.longitude, location.latitude, location.longitude)
            }
        }
        if (speed < 1.0f) heading = null

        // v0.2 상세 타임라인: 위치 수신 시 로컬 SQLite에 기록 + 체류(대기) 감지
        try {
            Timeline.onFix(applicationContext, location, speed)
        } catch (_: Exception) {
        }

        if (paused) return

        val threshold = Prefs.distance(this)
        var announced = false
        // v0.2.3 — 공유 카메라 목록을 먼저 읽어 두고 내장 카메라 판정에 넘긴다(같은 지점 중복 알림 억제 → 공유 카메라 우선).
        var sharedCams: List<SharedCam> = emptyList()
        try {
            SharedCamStore.ensureLoaded(applicationContext)
            // v0.3.7 — 내 기기에서 숨긴 공유 카메라는 알림·내장 대체 판정에서도 제외한다.
            sharedCams = SharedVisibility.visible(SharedCamStore.cams, Prefs.hiddenSharedIds(applicationContext))
        } catch (_: Exception) {
        }
        if (storeReady && CameraStore.count > 0) {
            // v0.2.5 — 후면 전용: Prefs.rearOn() = true, Prefs.generalOn() = false 로 고정돼 있어 후면 카메라만 안내한다.
            val res = AlertEngine.evaluate(
                System.currentTimeMillis(),
                location.latitude,
                location.longitude,
                heading,
                speed,
                threshold,
                Prefs.rearOn(this),
                Prefs.generalOn(this),
                sharedCams
            )
            if (res != null) {
                speak(res.message)
                showAlertNotification(res.message)
                announced = true
            }
        }
        // 라이더가 직접 제보한 후면카메라도 같은 규칙으로 안내
        if (!announced && Prefs.reportsRearOn(this)) {
            try {
                val pts = Reports.rearPoints(applicationContext)
                if (pts.isNotEmpty()) {
                    val rr = AlertEngine.evaluateReported(
                        System.currentTimeMillis(),
                        location.latitude,
                        location.longitude,
                        heading,
                        speed,
                        threshold,
                        pts
                    )
                    if (rr != null) {
                        speak(rr.message)
                        showAlertNotification(rr.message)
                    }
                }
            } catch (_: Exception) {
            }
        }
        // v0.2.2 실시간 공유 카메라(방향별): 로컬 캐시로 즉시 판정 + 2분 간격 백그라운드 동기화
        // v0.2.3 — 위에서 내장 카메라 판정에 같은 sharedCams 목록을 넘겨, 같은 지점 내장 카메라가 조용해도 공유 카메라가 이어서 판정된다.
        if (!announced) {
            try {
                if (sharedCams.isNotEmpty()) {
                    val sr = AlertEngine.evaluateShared(
                        System.currentTimeMillis(),
                        location.latitude,
                        location.longitude,
                        heading,
                        speed,
                        threshold,
                        sharedCams,
                        Prefs.rearOn(this),
                        Prefs.generalOn(this)
                    )
                    if (sr != null) {
                        speak(sr.message)
                        showAlertNotification(sr.message)
                    }
                }
                SharedCamStore.syncAsync(applicationContext, minIntervalMs = 120_000L)
            } catch (_: Exception) {
            }
        }
        if (summaryText() != lastNotifText) refreshForegroundNotification()
    }

    // ---------------------------------------------------------------- notifications

    private fun createChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val fg = NotificationChannel(CHANNEL_FG, "단속카메라 알림 실행 중", NotificationManager.IMPORTANCE_LOW)
        fg.description = "백그라운드 GPS·음성 안내가 켜져 있음을 알려주는 고정 알림"
        fg.setShowBadge(false)
        nm.createNotificationChannel(fg)

        val alert = NotificationChannel(CHANNEL_ALERT, "단속카메라 음성 알림", NotificationManager.IMPORTANCE_HIGH)
        alert.description = "단속카메라 안내 순간 화면에 띄우는 알림"
        alert.setSound(null, null)
        alert.enableVibration(false)
        nm.createNotificationChannel(alert)
    }

    private fun summaryText(): String {
        // v0.2.5 — 후면 전용 안내(일반 카메라 스위치 제거)
        val parts = ArrayList<String>()
        parts.add("거리 ${Prefs.distance(this)}m")
        parts.add("후면 전용")
        parts.add("음성 ${Prefs.volume(this)}%")
        val s = parts.joinToString(" · ")
        return if (paused) "일시중지됨 — [재개]를 누르세요 ($s)" else s
    }

    private fun servicePending(requestCode: Int, action: String): PendingIntent {
        val i = Intent(this, AlertService::class.java).setAction(action)
        return PendingIntent.getService(
            this, requestCode, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildForegroundNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 10,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, CHANNEL_FG)
            .setSmallIcon(R.drawable.ic_stat_cam)
            .setContentTitle(if (paused) "단속카메라 알림 일시중지됨" else "단속카메라 알림 작동 중")
            .setContentText(summaryText())
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (paused) {
            @Suppress("DEPRECATION")
            b.addAction(Notification.Action.Builder(0, "▶ 재개", servicePending(1, ACTION_RESUME)).build())
        } else {
            @Suppress("DEPRECATION")
            b.addAction(Notification.Action.Builder(0, "⏸ 일시중지", servicePending(1, ACTION_PAUSE)).build())
        }
        @Suppress("DEPRECATION")
        b.addAction(Notification.Action.Builder(0, "■ 종료", servicePending(2, ACTION_STOP)).build())
        return b.build()
    }

    private fun refreshForegroundNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_FG, buildForegroundNotification())
            lastNotifText = summaryText()
        } catch (_: Exception) {
        }
    }

    private fun showAlertNotification(text: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val n = Notification.Builder(this, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_stat_cam)
                .setContentTitle("단속카메라 안내")
                .setContentText(text)
                .setAutoCancel(true)
                .setTimeoutAfter(8000L)
                .setOnlyAlertOnce(true)
                .build()
            nm.notify(NOTIF_ALERT, n)
        } catch (_: Exception) {
        }
    }

    private fun stopEverything() {
        stopLocationUpdates()
        stopWeatherLoop()
        Prefs.setRunning(this, false)
        Prefs.setPaused(this, false)
        isRunning = false
        paused = false
        AlertEngine.reset()
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_FG)
            nm.cancel(NOTIF_ALERT)
        } catch (_: Exception) {
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
