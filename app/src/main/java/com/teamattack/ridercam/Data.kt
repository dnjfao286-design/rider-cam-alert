package com.teamattack.ridercam

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.location.Location
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TrackPoint(val ts: Long, val lat: Double, val lng: Double, val speed: Float)
data class Stay(val id: Long, val startTs: Long, val endTs: Long, val lat: Double, val lng: Double)
data class CamReport(
    val id: Long,
    val ts: Long,
    val lat: Double,
    val lng: Double,
    val acc: Float,
    val bearing: Double,
    val memo: String,
    val status: String
)

/** v0.3.6 — 사고·위험 제보(로컬 지도 핀). addr = 카카오 역지오코딩 한국어 주소(비어 있으면 좌표 폴백). */
data class RoadReport(
    val id: Long,
    val ts: Long,
    val lat: Double,
    val lng: Double,
    val memo: String,
    val addr: String
)

class RiderDb(c: Context) : SQLiteOpenHelper(c, "rider_timeline.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        createTables(db)
    }

    // v0.3.6 — DB 버전 1 → 2: 사고·위험 제보 테이블만 추가(기존 track_points/stays/camera_reports 그대로)
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createTables(db)
    }

    private fun createTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS track_points(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, lat REAL, lng REAL, speed REAL, acc REAL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tp_ts ON track_points(ts)")
        db.execSQL("CREATE TABLE IF NOT EXISTS stays(id INTEGER PRIMARY KEY AUTOINCREMENT, date TEXT, start_ts INTEGER, end_ts INTEGER, lat REAL, lng REAL, n INTEGER)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_st_date ON stays(date)")
        db.execSQL("CREATE TABLE IF NOT EXISTS camera_reports(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, lat REAL, lng REAL, acc REAL, bearing REAL, speed REAL, memo TEXT, status TEXT DEFAULT 'pending', uploaded_at INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS road_reports(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, lat REAL, lng REAL, memo TEXT, addr TEXT DEFAULT '')")
    }
}

/** 기기 내 로컬 SQLite 하나만 사용 (서버 비용 0원, 오프라인 동작). */
object Db {
    @Volatile
    private var helper: RiderDb? = null

    @Synchronized
    fun get(c: Context): SQLiteDatabase {
        var h = helper
        if (h == null) {
            h = RiderDb(c.applicationContext)
            helper = h
        }
        return h.writableDatabase
    }
}

/**
 * 상세 라이더 타임라인 — 위치 수신 시 track_points 저장(이동 15m 이상 또는 20초 간격, 정확도 50m 이하),
 * 반경 55m 안에 설정 시간(기본 5분) 이상 머물면 stays(체류) 행을 자동 생성·갱신.
 *
 * v0.3.4 — GpsJumpFilter 를 통과한 위치만 기록한다.
 *  · 정확도 50m 초과 / 140km/h 넘는 물리적 불가능 점프(엘리베이터·지하·터널 튐)는 버림
 *  · 체류는 연속 2개 정상 위치로 열고, 반경 80m 밖으로 연속 2개가 나와야 닫음 (가짜 대기·대기 끊김 방지)
 */
object Timeline {
    private val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private val filter = GpsJumpFilter()
    private var lastStoredTs = 0L
    private var lastLat = 0.0
    private var lastLng = 0.0
    private var stayId = -1L
    private var stayDate = ""

    fun dateKey(ts: Long): String = fmt.format(Date(ts))

    fun dayRange(date: String): LongArray {
        return try {
            val s = fmt.parse(date)!!.time
            longArrayOf(s, s + 86400000L)
        } catch (_: Exception) {
            val now = System.currentTimeMillis()
            longArrayOf(now - 86400000L, now + 86400000L)
        }
    }

    @Synchronized
    fun resetCandidate() {
        filter.resetCandidate()
        stayId = -1L
        stayDate = ""
    }

    @Synchronized
    fun onFix(c: Context, loc: Location, speed: Float) {
        if (!Prefs.timelineOn(c)) return
        val acc = if (loc.hasAccuracy()) loc.accuracy else 999f
        val ts = if (loc.time > 0) loc.time else System.currentTimeMillis()
        val la = loc.latitude
        val lo = loc.longitude

        // v0.3.4 — GPS 튐 방지 필터(정확도·불가능 점프·재동기화·대기 열기/닫기 확인)
        val dec = filter.accept(GpsFix(ts, la, lo, acc, speed))
        if (!dec.accepted) return

        // 저장 필터: 첫 기록 · 15m 이상 이동 · 20초 이상 경과
        if (lastStoredTs == 0L || Geo.distance(lastLat, lastLng, la, lo) >= 15.0 || ts - lastStoredTs >= 20000L) {
            try {
                val cv = ContentValues()
                cv.put("ts", ts)
                cv.put("lat", la)
                cv.put("lng", lo)
                cv.put("speed", speed.toDouble())
                cv.put("acc", acc.toDouble())
                Db.get(c).insert("track_points", null, cv)
            } catch (_: Exception) {
            }
            lastStoredTs = ts
            lastLat = la
            lastLng = lo
        }

        // 체류(대기) 감지: 반경 55m 안에 dwellMin 분 이상 (열기/닫기 모두 연속 정상 위치 확인)
        val dwellMs = Prefs.dwellMin(c) * 60 * 1000L
        when (dec.dwellEvent) {
            DwellEvent.OPENED -> {
                stayId = -1L
                filter.snapshot()?.let { upsertStay(c, it, dwellMs) }
            }
            DwellEvent.CLOSED -> {
                finalizeStay(c, filter.lastClosed)
                stayId = -1L
                stayDate = ""
            }
            DwellEvent.NONE -> {
                val snap = filter.snapshot()
                if (snap != null && snap.active) upsertStay(c, snap, dwellMs)
            }
        }
    }

    private fun upsertStay(c: Context, snap: DwellSnapshot, dwellMs: Long) {
        if (snap.endTs - snap.startTs < dwellMs) return
        val date = dateKey(snap.startTs)
        try {
            val db = Db.get(c)
            if (stayId >= 0 && stayDate == date) {
                val cv = ContentValues()
                cv.put("end_ts", snap.endTs)
                cv.put("lat", snap.lat)
                cv.put("lng", snap.lng)
                cv.put("n", snap.n)
                db.update("stays", cv, "id=?", arrayOf(stayId.toString()))
            } else {
                val cv = ContentValues()
                cv.put("date", date)
                cv.put("start_ts", snap.startTs)
                cv.put("end_ts", snap.endTs)
                cv.put("lat", snap.lat)
                cv.put("lng", snap.lng)
                cv.put("n", snap.n)
                stayId = db.insert("stays", null, cv)
                stayDate = date
            }
        } catch (_: Exception) {
        }
    }

    private fun finalizeStay(c: Context, closed: DwellSnapshot?) {
        if (closed == null || stayId < 0) return
        try {
            val cv = ContentValues()
            cv.put("end_ts", closed.endTs)
            cv.put("lat", closed.lat)
            cv.put("lng", closed.lng)
            cv.put("n", closed.n)
            Db.get(c).update("stays", cv, "id=?", arrayOf(stayId.toString()))
        } catch (_: Exception) {
        }
    }

    fun dayPoints(c: Context, date: String): ArrayList<TrackPoint> {
        val out = ArrayList<TrackPoint>()
        val r = dayRange(date)
        try {
            Db.get(c).rawQuery("SELECT ts,lat,lng,speed FROM track_points WHERE ts>=? AND ts<? ORDER BY ts ASC", arrayOf(r[0].toString(), r[1].toString())).use { cur ->
                while (cur.moveToNext()) {
                    out.add(TrackPoint(cur.getLong(0), cur.getDouble(1), cur.getDouble(2), cur.getFloat(3)))
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun dayStays(c: Context, date: String): ArrayList<Stay> {
        val out = ArrayList<Stay>()
        try {
            Db.get(c).rawQuery("SELECT id,start_ts,end_ts,lat,lng FROM stays WHERE date=? ORDER BY start_ts ASC", arrayOf(date)).use { cur ->
                while (cur.moveToNext()) {
                    out.add(Stay(cur.getLong(0), cur.getLong(1), cur.getLong(2), cur.getDouble(3), cur.getDouble(4)))
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun clearDay(c: Context, date: String) {
        val r = dayRange(date)
        try {
            val db = Db.get(c)
            db.delete("track_points", "ts>=? AND ts<?", arrayOf(r[0].toString(), r[1].toString()))
            db.delete("stays", "date=?", arrayOf(date))
        } catch (_: Exception) {
        }
        resetCandidate()
    }

    fun hasAny(c: Context): Boolean {
        try {
            Db.get(c).rawQuery("SELECT COUNT(*) FROM track_points", null).use { cur ->
                if (cur.moveToFirst()) return cur.getInt(0) > 0
            }
        } catch (_: Exception) {
        }
        return false
    }
}

/**
 * v0.3.6 — 사고·위험 제보 로컬 저장(SQLite road_reports). 지도에 ⚠ 핀으로 표시하고, 팝업은 주소를 보여 준다.
 * (전용 공유 테이블은 아직 없어 로컬 저장만 한다 — rider_cam_shared 는 단속카메라 전용이라 건드리지 않는다)
 */
object RoadReports {
    fun add(c: Context, lat: Double, lng: Double, memo: String, addr: String): Long {
        return try {
            val cv = ContentValues()
            cv.put("ts", System.currentTimeMillis())
            cv.put("lat", lat)
            cv.put("lng", lng)
            cv.put("memo", memo)
            cv.put("addr", addr)
            Db.get(c).insert("road_reports", null, cv)
        } catch (_: Exception) {
            -1L
        }
    }

    fun all(c: Context): ArrayList<RoadReport> {
        val out = ArrayList<RoadReport>()
        try {
            Db.get(c).rawQuery("SELECT id,ts,lat,lng,memo,addr FROM road_reports ORDER BY ts DESC", null).use { cur ->
                while (cur.moveToNext()) {
                    out.add(
                        RoadReport(
                            cur.getLong(0), cur.getLong(1), cur.getDouble(2), cur.getDouble(3),
                            cur.getString(4) ?: "", cur.getString(5) ?: ""
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun delete(c: Context, id: Long): Boolean {
        return try {
            Db.get(c).delete("road_reports", "id=?", arrayOf(id.toString())) > 0
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * 라이더 후면카메라 제보 — 로컬 SQLite 큐(pending → uploaded).
 * 기본 배치 규칙: pending 5건 이상 쌓이면 업로드 시도(또는 사용자가 "지금 일괄 업로드").
 * 업로드 서버는 아직 연결 전(엔드포인트 상수 비어 있음)이라, 지금은 로컬 큐 + JSON 내보내기로 동작한다.
 */
object Reports {
    /** 나중에 Supabase `rider_cam_reports` 등으로 연결할 때 이 URL만 채우면 된다. */
    const val UPLOAD_URL = ""
    const val BATCH_SIZE = 5

    fun add(c: Context, lat: Double, lon: Double, acc: Float, bearing: Double, speed: Float, memo: String): Long {
        return try {
            val cv = ContentValues()
            cv.put("ts", System.currentTimeMillis())
            cv.put("lat", lat)
            cv.put("lng", lon)
            cv.put("acc", acc.toDouble())
            cv.put("bearing", bearing)
            cv.put("speed", speed.toDouble())
            cv.put("memo", memo)
            cv.put("status", "pending")
            cv.put("uploaded_at", 0L)
            Db.get(c).insert("camera_reports", null, cv)
        } catch (_: Exception) {
            -1L
        }
    }

    fun all(c: Context): ArrayList<CamReport> {
        val out = ArrayList<CamReport>()
        try {
            Db.get(c).rawQuery("SELECT id,ts,lat,lng,acc,bearing,memo,status FROM camera_reports ORDER BY ts DESC", null).use { cur ->
                while (cur.moveToNext()) {
                    out.add(
                        CamReport(
                            cur.getLong(0), cur.getLong(1), cur.getDouble(2), cur.getDouble(3),
                            cur.getFloat(4), cur.getDouble(5), cur.getString(6) ?: "", cur.getString(7) ?: "pending"
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun pendingCount(c: Context): Int = all(c).count { it.status == "pending" }
    fun uploadedCount(c: Context): Int = all(c).count { it.status == "uploaded" }

    fun rearPoints(c: Context): List<AlertEngine.ExtraPoint> {
        val out = ArrayList<AlertEngine.ExtraPoint>()
        for (r in all(c)) out.add(AlertEngine.ExtraPoint(r.lat, r.lng))
        return out
    }

    fun markUploaded(c: Context, ids: List<Long>) {
        if (ids.isEmpty()) return
        try {
            val cv = ContentValues()
            cv.put("status", "uploaded")
            cv.put("uploaded_at", System.currentTimeMillis())
            for (id in ids) Db.get(c).update("camera_reports", cv, "id=?", arrayOf(id.toString()))
        } catch (_: Exception) {
        }
    }

    fun exportJson(c: Context): String {
        val arr = JSONArray()
        for (r in all(c)) {
            val o = JSONObject()
            o.put("id", r.id)
            o.put("ts", r.ts)
            o.put("lat", r.lat)
            o.put("lng", r.lng)
            o.put("acc", r.acc.toDouble())
            o.put("bearing", r.bearing)
            o.put("memo", r.memo)
            o.put("status", r.status)
            arr.put(o)
        }
        val root = JSONObject()
        root.put("type", "rider_cam_reports")
        root.put("version", 1)
        root.put("generated_at", System.currentTimeMillis())
        root.put("reports", arr)
        return root.toString()
    }

    /** UPLOAD_URL 이 설정돼 있으면 pending을 전송한다. 지금은 미연결이라 null 반환. */
    fun uploadPending(c: Context): String? {
        if (UPLOAD_URL.isEmpty()) return null
        return try {
            val pend = all(c).filter { it.status == "pending" }
            if (pend.isEmpty()) return "대기 중인 제보가 없어요"
            val url = java.net.URL(UPLOAD_URL)
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { os -> os.write(exportJson(c).toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299) {
                markUploaded(c, pend.map { it.id })
                "업로드 완료 ${pend.size}건"
            } else {
                "업로드 실패 (HTTP $code)"
            }
        } catch (e: Exception) {
            "업로드 실패: ${e.javaClass.simpleName}"
        }
    }
}
