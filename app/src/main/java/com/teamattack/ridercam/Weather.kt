package com.teamattack.ridercam

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 생각대로 날씨·정보 백엔드 (서울 수파베이스 team-attack-live, weather-api v8) — 읽기 전용 호출만 한다. */
object WeatherApi {
    const val BASE = "https://hmyukcqlynanbbzjtxbf.supabase.co/functions/v1/weather-api"

    fun getWeather(): JSONObject? = getWeatherAt(37.5048, 127.0901)

    /** v0.3.4 — 라이더허브 날씨 탭: 현재 위치(기본 송파 삼전동) 기준 날씨. */
    fun getWeatherAt(lat: Double, lon: Double): JSONObject? =
        getJson(String.format(Locale.US, "%s?action=getWeather&lat=%.5f&lon=%.5f", BASE, lat, lon))

    fun getTraffic(): JSONObject? = getJson("$BASE?action=getTrafficAlerts")

    private fun getJson(u: String): JSONObject? {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(u).openConnection() as HttpURLConnection)
            conn.connectTimeout = 12000
            conn.readTimeout = 15000
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return JSONObject(body)
        } catch (_: Exception) {
            return null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }
}

/**
 * 날씨/통제 변화 감시 — 맑은 날엔 조용히, 새 비·눈 / 예보 변경 / 새 송파구 도로통제가 있을 때만 상단바 알림.
 * 최소 20분 간격으로만 실제 호출(과다 호출 방지).
 */
object WeatherMonitor {
    private const val CHANNEL = "weather_alerts"
    private const val NOTIF_BASE = 2100
    private const val KEY_WEATHER = "w_alert"
    private const val KEY_CHANGE = "w_change"
    private const val KEY_TRAFFIC = "w_traffic"

    fun checkAsync(c: Context) {
        val app = c.applicationContext
        val now = System.currentTimeMillis()
        val last = Prefs.lastWeatherCheck(app)
        if (last > 0 && now - last < 20 * 60 * 1000L) return
        Prefs.setLastWeatherCheck(app, now)
        Thread {
            try {
                check(app)
            } catch (_: Exception) {
            }
        }.start()
    }

    fun check(c: Context) {
        if (!Prefs.weatherAlertOn(c)) return
        val w = WeatherApi.getWeather() ?: return
        if (!w.optBoolean("ok", false)) return
        val t = WeatherApi.getTraffic()
        val msgs = ArrayList<Pair<String, String>>()

        // 1) 36시간 시간별 강수 상태 스냅샷 비교
        val cur = LinkedHashMap<String, String>()
        val arr = w.optJSONArray("hourly") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val time = o.optString("time")
            if (time.isEmpty()) continue
            val isP = o.optBoolean("isPrecip", false)
            cur[time] = if (isP) o.optString("weatherKind") else "dry"
        }
        val prevRaw = Prefs.weatherSnapshot(c)
        val firstRun = prevRaw.isEmpty()
        if (firstRun) {
            val firstP = cur.entries.firstOrNull { it.value == "rain" || it.value == "snow" }
            if (firstP != null) {
                val kd = if (firstP.value == "snow") "눈" else "비"
                msgs.add(Pair(KEY_WEATHER, "🌧 36시간 내 ${kd} 예보 — ${hm(firstP.key)}부터"))
            }
        } else {
            try {
                val prev = JSONObject(prevRaw)
                var started: String? = null
                var startedKind = ""
                var ended: String? = null
                var endedWas = ""
                var endedNow = ""
                for ((time, kind) in cur) {
                    val was = prev.optString(time, "")
                    if (was.isEmpty()) continue
                    val wasP = was == "rain" || was == "snow"
                    val nowP = kind == "rain" || kind == "snow"
                    if (nowP && !wasP && started == null) {
                        started = time
                        startedKind = kind
                    }
                    if (!nowP && wasP && ended == null) {
                        ended = time
                        endedWas = was
                        endedNow = kind
                    }
                }
                if (started != null) {
                    val kd = if (startedKind == "snow") "눈" else "비"
                    msgs.add(Pair(KEY_WEATHER, "🌧 새 ${kd} 예보 — ${hm(started)}부터"))
                } else if (ended != null) {
                    msgs.add(Pair(KEY_WEATHER, "🌤 예보 변경 — ${hm(ended)} ${kindKo(endedWas)}→${kindKo(endedNow)}"))
                }
            } catch (_: Exception) {
            }
        }
        val sj = JSONObject()
        for ((k, v) in cur) sj.put(k, v)
        Prefs.setWeatherSnapshot(c, sj.toString())

        // 2) 예보 변경 로그 (recent_changes) — 새 id만
        val rc = w.optJSONArray("recent_changes")
        val seenCh = Prefs.seenChangeIds(c).split(",").filter { it.isNotEmpty() }.toMutableSet()
        if (rc != null) {
            var newest: JSONObject? = null
            for (i in 0 until rc.length()) {
                val o = rc.getJSONObject(i)
                val id = o.optString("id")
                if (id.isEmpty() || seenCh.contains(id)) continue
                seenCh.add(id)
                if (newest == null) newest = o
            }
            // 첫 실행에는 과거 변경 로그를 알리지 않고 "이미 본 것"으로만 저장한다
            if (newest != null && !firstRun) {
                val m = newest.optString("message")
                if (m.isNotEmpty()) msgs.add(Pair(KEY_CHANGE, "🔄 예보 변경 — $m"))
            }
        }
        Prefs.setSeenChangeIds(c, seenCh.toList().takeLast(200).joinToString(","))

        // 3) 새 송파구 도로통제·행사
        if (t != null && t.optBoolean("ok", false)) {
            val alerts = t.optJSONArray("alerts") ?: JSONArray()
            val seenTr = Prefs.seenTrafficIds(c).split(",").filter { it.isNotEmpty() }.toMutableSet()
            for (i in 0 until alerts.length()) {
                val a = alerts.getJSONObject(i)
                val id = a.optString("id")
                if (id.isEmpty() || seenTr.contains(id)) continue
                seenTr.add(id)
                val area = a.optString("area")
                val txt = "🚧 ${a.optString("title")}" + if (area.isNotEmpty()) " · $area" else ""
                msgs.add(Pair(KEY_TRAFFIC, txt))
            }
            Prefs.setSeenTrafficIds(c, seenTr.toList().takeLast(200).joinToString(","))
        }

        for ((key, text) in msgs) notify(c, key, text)
    }

    private fun hm(time: String): String = try {
        val d = time.substring(5, 10) + " " + time.substring(11, 13) + "시"
        d
    } catch (_: Exception) {
        time
    }

    private fun kindKo(k: String): String = when (k) {
        "rain" -> "비"
        "snow" -> "눈"
        else -> "맑음·흐림"
    }

    private fun notify(c: Context, key: String, text: String) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL, "날씨·도로통제 알림", NotificationManager.IMPORTANCE_DEFAULT)
            ch.description = "새 비·눈 예보, 예보 변경, 송파구 도로통제 알림"
            nm.createNotificationChannel(ch)
            val open = PendingIntent.getActivity(
                c, 30,
                Intent(c, WeatherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val b = Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_cam)
                .setContentTitle("생각대로 날씨·통제")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            val id = NOTIF_BASE + Math.abs(key.hashCode()) % 50
            nm.notify(id, b)
        } catch (_: Exception) {
        }
    }
}

/** 앱이 백그라운드에 있을 때도 30분 간격으로 날씨 체크(AlarmManager, inexact). */
object WeatherScheduler {
    private const val ACTION = "com.teamattack.ridercam.WEATHER_POLL"

    private fun pending(c: Context): PendingIntent =
        PendingIntent.getBroadcast(
            c, 41,
            Intent(c, WeatherPollReceiver::class.java).setAction(ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun schedule(c: Context) {
        try {
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val iv = 30 * 60 * 1000L
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + iv, iv, pending(c))
        } catch (_: Exception) {
        }
    }

    fun cancel(c: Context) {
        try {
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(pending(c))
        } catch (_: Exception) {
        }
    }
}

class WeatherPollReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            if (Prefs.weatherAlertOn(app)) WeatherScheduler.schedule(app)
            return
        }
        if (Prefs.weatherAlertOn(app)) WeatherMonitor.checkAsync(app)
    }
}

/** 🌤️ 날씨·통제 화면 — 현재 날씨, 어제 비교, 7일 비·눈, 36시간 변경 로그, 송파구 도로통제, 레이더 링크. */
class WeatherActivity : Activity() {
    private lateinit var body: TextView
    private lateinit var updated: TextView
    private lateinit var alertSwitch: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18), dp(20), dp(18), dp(24))
        root.setBackgroundColor(Color.parseColor("#F2F6FB"))

        val title = TextView(this)
        title.text = "🌤️ 생각대로 날씨·통제"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        title.setTypeface(Typeface.DEFAULT_BOLD)
        title.setTextColor(Color.parseColor("#0D47A1"))
        root.addView(title)

        updated = TextView(this)
        updated.text = "불러오는 중…"
        updated.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        updated.setTextColor(Color.parseColor("#607D8B"))
        root.addView(updated)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(8)
        row.layoutParams = lp
        val refresh = Button(this)
        refresh.text = "🔄 새로고침"
        refresh.isAllCaps = false
        row.addView(refresh, LinearLayout.LayoutParams(0, dp(46), 1f))
        val radar = Button(this)
        radar.text = "📡 레이더"
        radar.isAllCaps = false
        row.addView(radar, LinearLayout.LayoutParams(0, dp(46), 1f))
        val kma = Button(this)
        kma.text = "🏠 날씨누리"
        kma.isAllCaps = false
        row.addView(kma, LinearLayout.LayoutParams(0, dp(46), 1f))
        root.addView(row)

        alertSwitch = Switch(this)
        alertSwitch.text = "🌤️ 비·눈 · 도로통제 알림"
        alertSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        alertSwitch.isChecked = Prefs.weatherAlertOn(this)
        alertSwitch.setOnCheckedChangeListener { _, on ->
            Prefs.setWeatherAlertOn(this, on)
            if (on) WeatherScheduler.schedule(this) else WeatherScheduler.cancel(this)
        }
        root.addView(alertSwitch)

        body = TextView(this)
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        body.setTextColor(Color.parseColor("#1A1A1A"))
        body.setLineSpacing(dp(2).toFloat(), 1f)
        val lpB = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpB.topMargin = dp(10)
        body.layoutParams = lpB
        root.addView(body)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#F2F6FB"))
        scroll.addView(root)
        setContentView(scroll)

        refresh.setOnClickListener { load() }
        radar.setOnClickListener { open("https://www.weather.go.kr/w/radar/radar-composite.do") }
        kma.setOnClickListener { open("https://www.weather.go.kr/w/index.do") }
        load()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun open(u: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
        } catch (_: Exception) {
        }
    }

    private fun load() {
        updated.text = "불러오는 중…"
        Thread {
            val w = WeatherApi.getWeather()
            val t = WeatherApi.getTraffic()
            val sb = StringBuilder()
            if (w == null || !w.optBoolean("ok", false)) {
                sb.append("날씨 정보를 불러오지 못했어요.\n인터넷 연결을 확인하고 새로고침을 눌러 주세요.")
            } else {
                val temp = w.opt("temp")
                val wt = w.optString("weatherText")
                sb.append("🌡 현재 ${temp}°C · $wt\n")
                sb.append("📊 ${w.optString("diffText")}\n")
                sb.append("🤔 체감 ${w.opt("feelsLike")}°C · 습도 ${w.opt("humidity")}% · 바람 ${w.opt("wind")}m/s\n")
                sb.append("☔ 강수확률 ${w.opt("popNow")}% · 강수량 ${w.opt("precipNow")}mm · 오늘 ${w.opt("minTemp")}~${w.opt("maxTemp")}°C\n")
                val up = w.optString("updatedAt")
                if (up.isNotEmpty()) sb.append("🕒 기상청 발표 ${up} · ${w.optString("sourceLabel")}\n")
                val ph = w.optString("precipHeadline")
                if (ph.isNotEmpty()) sb.append("\n💧 ${ph}\n")

                sb.append("\n📅 7일 예보\n")
                val daily = w.optJSONArray("daily") ?: JSONArray()
                for (i in 0 until daily.length()) {
                    val d = daily.getJSONObject(i)
                    val pop = d.optInt("popMax", 0)
                    sb.append("· ${d.optString("dayLabel")}(${d.optString("dow")}) ${d.optString("weatherText")}  ${d.opt("min")}~${d.opt("max")}°C")
                    if (d.optBoolean("isPrecip", false) || pop >= 30) sb.append("  ☔${pop}%")
                    sb.append("\n")
                }

                val wp = w.optJSONArray("week_precip_alerts")
                if (wp != null && wp.length() > 0) {
                    sb.append("\n🌧 비·눈 소식\n")
                    for (i in 0 until wp.length()) {
                        val p = wp.getJSONObject(i)
                        val kd = if (p.optString("weatherKind") == "snow") "눈" else "비"
                        sb.append("· ${p.optString("dayLabel")}(${p.optString("dow")}) $kd ${p.opt("pop")}% ${p.optString("weatherText")}\n")
                    }
                }

                sb.append("\n⏰ 다음 12시간\n")
                val hourly = w.optJSONArray("hourly") ?: JSONArray()
                val lim = Math.min(12, hourly.length())
                val hb = StringBuilder()
                for (i in 0 until lim) {
                    val h = hourly.getJSONObject(i)
                    if (i > 0) hb.append("  ")
                    hb.append(h.optString("hour")).append(" ").append(h.opt("temp")).append("°")
                    val pop = h.optInt("pop", 0)
                    if (h.optBoolean("isPrecip", false)) hb.append(" ").append(h.optString("weatherText")).append("${pop}%")
                    else if (pop >= 30) hb.append(" ☔${pop}%")
                    if (i == 5) hb.append("\n")
                }
                sb.append(hb.toString()).append("\n")

                sb.append("\n🔄 36시간 예보 변경 로그\n")
                val rc = w.optJSONArray("recent_changes")
                if (rc == null || rc.length() == 0) {
                    sb.append("· 최근 변경 없음\n")
                } else {
                    val shown = Math.min(8, rc.length())
                    for (i in 0 until shown) {
                        val ch = rc.getJSONObject(i)
                        sb.append("· ${fmtIso(ch.optString("detected_at"))}  ${ch.optString("message")}\n")
                    }
                }
            }

            sb.append("\n🚧 송파구 도로통제·행사\n")
            if (t == null || !t.optBoolean("ok", false)) {
                sb.append("· 도로통제 정보를 불러오지 못했어요\n")
            } else {
                val alerts = t.optJSONArray("alerts") ?: JSONArray()
                if (alerts.length() == 0) {
                    sb.append("· 현재 진행 중인 통제·행사 없음\n")
                } else {
                    for (i in 0 until alerts.length()) {
                        val a = alerts.getJSONObject(i)
                        val st = a.optString("status")
                        val stKo = when (st) {
                            "ongoing" -> "진행 중"
                            "upcoming" -> "예정"
                            else -> "최근 종료"
                        }
                        sb.append("· [${stKo}] ${a.optString("title")}\n")
                        val area = a.optString("area")
                        if (area.isNotEmpty()) sb.append("   📍 $area\n")
                        sb.append("   🕒 ${fmtIso(a.optString("start_at"))} ~ ${fmtIso(a.optString("end_at"))}\n")
                        val sm = a.optString("summary")
                        if (sm.isNotEmpty()) sb.append("   ${sm}\n")
                    }
                }
            }

            val nowTxt = "마지막 확인 " + SimpleDateFormat("HH:mm", Locale.KOREA).format(Date())
            runOnUiThread {
                if (!isFinishing) {
                    body.text = sb.toString()
                    updated.text = nowTxt
                }
            }
        }.start()
    }

    /** 2026-12-31T21:30:00+00:00 → 01/01 06:30 (KST) */
    private fun fmtIso(s: String): String {
        if (s.length < 19) return s
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            val d = f.parse(s.substring(0, 19))!!
            val kst = Date(d.time + 9 * 3600 * 1000L)
            SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(kst)
        } catch (_: Exception) {
            s
        }
    }
}
