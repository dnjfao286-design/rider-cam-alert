package com.teamattack.ridercam

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * v0.2.2 — 송파 등에서 라이더들이 직접 입력해 실시간 공유하는 단속카메라.
 *  camType: "rear" | "normal"
 *  headingDeg: null = 양방향(모든 방향 알림), 0~359 = 그 방향으로 달릴 때만 알림(0=북, 90=동, 180=남, 270=서)
 *  v0.3.3 replacesBuiltinKey: 이 공유 카메라가 대신하는 내장 카메라 키(BuiltinKey, 예 "rear:37.50245,127.09706").
 *   값이 있으면 그 내장 카메라는 거리와 무관하게 숨겨지고(지도·알림), 삭제·비활성하면 내장이 자동 복귀한다. null 이면 기존 45m 근접 억제만.
 */
data class SharedCam(
    val id: String,
    val lat: Double,
    val lng: Double,
    val camType: String,
    val headingDeg: Int?,
    val directionLabel: String,
    val memo: String,
    val reporter: String,
    val isActive: Boolean = true,
    val updatedAt: String = "",
    val replacesBuiltinKey: String? = null
) {
    val isRear: Boolean get() = camType == "rear"
}

/** JSONObject → SharedCam. 잘못된 좌표면 null. */
fun parseSharedCam(o: JSONObject): SharedCam? {
    val id = if (o.isNull("id")) "" else o.optString("id", "")
    if (id.isBlank()) return null
    val lat = o.optDouble("lat", Double.NaN)
    val lng = o.optDouble("lng", Double.NaN)
    if (lat.isNaN() || lng.isNaN()) return null
    val heading = if (o.isNull("heading_deg")) null else {
        val h = o.optInt("heading_deg", -1)
        if (h in 0..359) h else null
    }
    fun s(k: String): String = if (o.isNull(k)) "" else o.optString(k, "").trim()
    val ct = s("cam_type").let { if (it == "normal") "normal" else "rear" }
    return SharedCam(
        id = id,
        lat = lat,
        lng = lng,
        camType = ct,
        headingDeg = heading,
        directionLabel = s("direction_label"),
        memo = s("memo"),
        reporter = s("reporter"),
        isActive = o.optBoolean("is_active", true),
        updatedAt = s("updated_at"),
        replacesBuiltinKey = s("replaces_builtin_key").let { if (it.isBlank()) null else it }
    )
}

/**
 * rider-cam-api Edge Function 클라이언트 (서울 수파베이스 team-attack-live).
 * APK에는 어떤 비밀키도 넣지 않는다 — 서버 쪽 Edge Function이 service_role로 전용 테이블 rider_cam_shared만 다룬다.
 */
object SharedCamApi {
    const val BASE = "https://hmyukcqlynanbbzjtxbf.supabase.co/functions/v1/rider-cam-api"

    data class Result(val ok: Boolean, val camera: SharedCam? = null, val error: String = "")

    private fun http(method: String, url: String, body: JSONObject?): JSONObject? {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection)
            conn.connectTimeout = 8000
            conn.readTimeout = 15000
            conn.requestMethod = method
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (text.isBlank()) return null
            return JSONObject(text)
        } catch (_: Exception) {
            return null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /** 활성 공유 카메라 목록. 실패(오프라인 등)면 null. */
    fun list(): List<SharedCam>? {
        val o = http("GET", "$BASE?action=list", null) ?: return null
        if (!o.optBoolean("ok", false)) return null
        val arr = o.optJSONArray("cameras") ?: return emptyList()
        val out = ArrayList<SharedCam>()
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val cam = parseSharedCam(c) ?: continue
            out.add(cam)
        }
        return out
    }

    private fun one(o: JSONObject?): Result {
        if (o == null) return Result(false, error = "네트워크 오류")
        if (!o.optBoolean("ok", false)) {
            return Result(false, error = if (o.isNull("error")) "오류" else o.optString("error", "오류"))
        }
        val cam = o.optJSONObject("camera")?.let { parseSharedCam(it) }
        return Result(true, camera = cam)
    }

    fun add(
        lat: Double,
        lng: Double,
        camType: String,
        headingDeg: Int?,
        directionLabel: String,
        memo: String,
        reporter: String,
        replacesBuiltinKey: String? = null
    ): Result {
        val b = JSONObject()
        b.put("action", "add")
        b.put("lat", lat)
        b.put("lng", lng)
        b.put("cam_type", camType)
        if (headingDeg == null) b.put("heading_deg", JSONObject.NULL) else b.put("heading_deg", headingDeg)
        b.put("direction_label", directionLabel)
        b.put("memo", memo)
        b.put("reporter", reporter)
        // v0.3.3 — 내장 카메라를 수정해 공유로 등록할 때는 그 내장 카메라 키를 같이 저장한다(거리 무관 대체).
        if (!replacesBuiltinKey.isNullOrBlank()) b.put("replaces_builtin_key", replacesBuiltinKey)
        return one(http("POST", BASE, b))
    }

    /** v0.3.3 — replacesBuiltinKey 가 null 이면 필드를 안 보낸다 → 서버가 기존 값을 보존한다(명시적으로 지울 때만 null 전송). */
    fun update(
        id: String,
        lat: Double,
        lng: Double,
        camType: String,
        headingDeg: Int?,
        directionLabel: String,
        memo: String,
        reporter: String,
        replacesBuiltinKey: String? = null
    ): Result {
        val b = JSONObject()
        b.put("action", "update")
        b.put("id", id)
        b.put("lat", lat)
        b.put("lng", lng)
        b.put("cam_type", camType)
        if (headingDeg == null) b.put("heading_deg", JSONObject.NULL) else b.put("heading_deg", headingDeg)
        b.put("direction_label", directionLabel)
        b.put("memo", memo)
        b.put("reporter", reporter)
        if (!replacesBuiltinKey.isNullOrBlank()) b.put("replaces_builtin_key", replacesBuiltinKey)
        return one(http("POST", BASE, b))
    }

    fun delete(id: String): Result {
        val b = JSONObject()
        b.put("action", "delete")
        b.put("id", id)
        val o = http("POST", BASE, b)
        if (o == null) return Result(false, error = "네트워크 오류")
        if (!o.optBoolean("ok", false)) {
            return Result(false, error = if (o.isNull("error")) "오류" else o.optString("error", "오류"))
        }
        return Result(true)
    }
}

/**
 * v0.3.7 — 공유 카메라 로컬 숨김(내 기기에서만).
 *  다른 사람이 엉뚱한 곳에 올린 공유 카메라를 서버·다른 라이더에게는 그대로 두고,
 *  내 지도·단속 음성 알림에서만 빼고 싶을 때 쓴다.
 *  숨긴 id 는 Prefs.hiddenSharedIds 에만 저장되고 서버로는 아무것도 보내지 않는다.
 */
object SharedVisibility {
    /** 숨긴 id 를 뺀, 지도·알림에 보일 공유 카메라만 돌려준다(입력 순서 유지). */
    fun visible(cams: List<SharedCam>, hiddenIds: Set<String>): List<SharedCam> =
        if (hiddenIds.isEmpty()) cams else cams.filter { it.id !in hiddenIds }

    /** 숨긴 카메라 목록(설정 '숨긴 카메라 관리' 표시용) — 서버 목록 순서 유지. */
    fun hiddenCams(cams: List<SharedCam>, hiddenIds: Set<String>): List<SharedCam> =
        if (hiddenIds.isEmpty()) emptyList() else cams.filter { it.id in hiddenIds }

    /** 숨긴 id 중 서버 활성 목록에 더 이상 없는(삭제된) id 를 정리한 집합. */
    fun prune(hiddenIds: Set<String>, activeCams: List<SharedCam>): Set<String> {
        if (hiddenIds.isEmpty()) return emptySet()
        val ids = activeCams.map { it.id }.toSet()
        return hiddenIds.filter { it in ids }.toSet()
    }

    /** 숨김 추가·해제 순수 계산. */
    fun hide(hiddenIds: Set<String>, id: String): Set<String> = if (id.isBlank()) hiddenIds else hiddenIds + id
    fun unhide(hiddenIds: Set<String>, id: String): Set<String> = hiddenIds - id
}

/**
 * 공유 카메라 메모리 + 로컬 캐시(SharedPreferences JSON) + 실시간 동기화.
 * - 오프라인이어도 마지막으로 받아 둔 목록으로 지도 표시·알림이 계속 동작한다.
 * - refresh()는 네트워크 호출(블로킹), syncAsync()는 스로틀 걸린 백그라운드 동기화.
 */
object SharedCamStore {
    @Volatile
    var cams: List<SharedCam> = emptyList()
        private set

    @Volatile
    private var cacheLoaded = false

    private val lock = Any()
    private var syncing = false
    private var lastAttemptMs = 0L

    fun ensureLoaded(c: Context) {
        if (cacheLoaded) return
        synchronized(lock) {
            if (cacheLoaded) return
            cacheLoaded = true
            cams = decodeCache(Prefs.sharedCamsCache(c.applicationContext))
        }
    }

    /** 네트워크에서 최신 목록을 받아 메모리·캐시 갱신. 성공 시 true, 실패 시 캐시 유지하고 false. */
    fun refresh(c: Context): Boolean {
        val app = c.applicationContext
        val list = SharedCamApi.list() ?: return false
        cams = list
        Prefs.setSharedCamsCache(app, encodeCache(list))
        // v0.3.7 — 서버에서 사라진 카메라의 숨김 id 는 정리한다.
        val hidden = Prefs.hiddenSharedIds(app)
        if (hidden.isNotEmpty()) {
            val pruned = SharedVisibility.prune(hidden, list)
            if (pruned.size != hidden.size) Prefs.setHiddenSharedIds(app, pruned)
        }
        return true
    }

    /** v0.3.7 — 내 지도·알림에 보일 공유 카메라(로컬에서 숨긴 것 제외). */
    fun visibleCams(c: Context): List<SharedCam> {
        ensureLoaded(c)
        return SharedVisibility.visible(cams, Prefs.hiddenSharedIds(c.applicationContext))
    }

    /** v0.3.7 — 내 기기에서만 숨김(서버·다른 사람에게는 그대로). */
    fun hide(c: Context, id: String) {
        Prefs.setHiddenSharedIds(c.applicationContext, SharedVisibility.hide(Prefs.hiddenSharedIds(c.applicationContext), id))
    }

    /** v0.3.7 — 숨김 해제(다시 보기). */
    fun unhide(c: Context, id: String) {
        Prefs.setHiddenSharedIds(c.applicationContext, SharedVisibility.unhide(Prefs.hiddenSharedIds(c.applicationContext), id))
    }

    /**
     * 백그라운드 동기화. minIntervalMs 안에 이미 시도했으면 건너뛴다(force=true면 무시).
     * onDone(ok) — 성공 true, 실패 false, 이미 동기화 중이거나 간격 안이라 건너뜀 null.
     */
    fun syncAsync(c: Context, minIntervalMs: Long = 5000L, force: Boolean = false, onDone: ((Boolean?) -> Unit)? = null) {
        val app = c.applicationContext
        ensureLoaded(app)
        val start: Boolean
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (syncing || (!force && now - lastAttemptMs < minIntervalMs)) {
                start = false
            } else {
                syncing = true
                lastAttemptMs = now
                start = true
            }
        }
        if (!start) {
            onDone?.invoke(null)
            return
        }
        Thread {
            var ok = false
            try {
                ok = refresh(app)
            } catch (_: Exception) {
            }
            synchronized(lock) { syncing = false }
            onDone?.invoke(ok)
        }.start()
    }

    private fun encodeCache(list: List<SharedCam>): String {
        val arr = JSONArray()
        for (c in list) {
            val o = JSONObject()
            o.put("id", c.id)
            o.put("lat", c.lat)
            o.put("lng", c.lng)
            o.put("cam_type", c.camType)
            if (c.headingDeg == null) o.put("heading_deg", JSONObject.NULL) else o.put("heading_deg", c.headingDeg)
            o.put("direction_label", c.directionLabel)
            o.put("memo", c.memo)
            o.put("reporter", c.reporter)
            o.put("is_active", c.isActive)
            o.put("updated_at", c.updatedAt)
            if (c.replacesBuiltinKey == null) o.put("replaces_builtin_key", JSONObject.NULL) else o.put("replaces_builtin_key", c.replacesBuiltinKey)
            arr.put(o)
        }
        return arr.toString()
    }

    private fun decodeCache(raw: String): List<SharedCam> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<SharedCam>()
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                parseSharedCam(c)?.let { out.add(it) }
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }
}
