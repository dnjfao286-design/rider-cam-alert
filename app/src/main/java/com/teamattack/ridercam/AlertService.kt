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
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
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
    private var paused = false
    private var updatesOn = false
    private var lastLoc: Location? = null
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
                t.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
            } catch (_: Exception) {
            }
            ttsReady = true
            val p = pendingSpeech
            pendingSpeech = null
            if (p != null) speak(p)
        }
    }

    private fun speak(text: String) {
        val t = tts
        if (t != null && ttsReady) {
            try {
                val params = Bundle()
                params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Prefs.volume(this) / 100f)
                t.speak(text, TextToSpeech.QUEUE_ADD, params, "camera-alert")
            } catch (_: Exception) {
            }
        } else {
            pendingSpeech = text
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
            sharedCams = SharedCamStore.cams
        } catch (_: Exception) {
        }
        if (storeReady && CameraStore.count > 0) {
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
        val parts = ArrayList<String>()
        parts.add("거리 ${Prefs.distance(this)}m")
        parts.add("후면 ${if (Prefs.rearOn(this)) "ON" else "OFF"}")
        parts.add("일반 ${if (Prefs.generalOn(this)) "ON" else "OFF"}")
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
