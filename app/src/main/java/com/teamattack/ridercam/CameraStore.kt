package com.teamattack.ridercam

import android.content.Context
import java.util.Locale
import kotlin.math.cos
import kotlin.math.floor

/** One enforcement camera. type: 1 과속, 2 신호, 3 신호+과속, 4 통행위반, 5 구간단속, 6 기타 */
data class Camera(
    val lat: Double,
    val lon: Double,
    val type: Int,
    val speed: Int,
    val rear: Boolean,
    val name: String
)

/**
 * v0.3.3 — 내장 카메라의 안정된 키. 공유 카메라의 replaces_builtin_key 와 같은 규칙(앱·서버 공용).
 *   형식: "<rear|normal>:<위도 소수 5자리 반올림>,<경도 소수 5자리 반올림>"   예: rear:37.50245,127.09706 (배명사거리)
 *  - 앱 내장 데이터(cameras.tsv)에는 관리번호가 없어 좌표 + 종류로 만든다(소수 6자리 원본을 5자리로 반올림).
 *  - 서버 후백필도 같은 규칙: Python Decimal(ROUND_HALF_UP) 로 계산한 문자열을 넣었다.
 *  - 좌표가 같은 쌍둥이 카메라(전국 후면 8쌍)는 같은 키가 된다 — 같은 지점이라 같이 대체된다.
 */
object BuiltinKey {
    fun of(lat: Double, lng: Double, rear: Boolean): String =
        String.format(Locale.US, "%s:%.5f,%.5f", if (rear) "rear" else "normal", lat, lng)

    fun of(cam: Camera): String = of(cam.lat, cam.lon, cam.rear)
}

/**
 * Loads assets/cameras.tsv (전국무인교통단속카메라표준데이터) into memory once and
 * exposes a simple 0.01° grid index for fast nearby queries.
 */
object CameraStore {
    @Volatile
    private var loaded = false

    private var lat = DoubleArray(0)
    private var lon = DoubleArray(0)
    private var type = IntArray(0)
    private var speed = IntArray(0)
    private var rear = BooleanArray(0)
    private var name = Array(0) { "" }

    private const val CELL = 0.01
    private var cellIndex: HashMap<Long, IntArray> = HashMap()

    @Volatile
    var count: Int = 0
        private set

    @Volatile
    var rearCount: Int = 0
        private set

    private fun cellKey(la: Int, lo: Int): Long =
        (la.toLong() shl 32) or (lo.toLong() and 0xffffffffL)

    @Synchronized
    fun ensureLoaded(c: Context) {
        if (loaded) return
        val tmpLat = ArrayList<Double>(34000)
        val tmpLon = ArrayList<Double>(34000)
        val tmpType = ArrayList<Int>(34000)
        val tmpSpeed = ArrayList<Int>(34000)
        val tmpRear = ArrayList<Boolean>(34000)
        val tmpName = ArrayList<String>(34000)

        c.assets.open("cameras.tsv").bufferedReader(Charsets.UTF_8).use { br ->
            var line = br.readLine()
            while (line != null) {
                if (line.isNotEmpty() && line[0] != '#') {
                    val p = line.split(',', limit = 6)
                    if (p.size >= 6) {
                        try {
                            tmpLat.add(p[0].toDouble())
                            tmpLon.add(p[1].toDouble())
                            tmpType.add(p[2].toInt())
                            tmpSpeed.add(p[3].toInt())
                            tmpRear.add(p[4] == "1")
                            tmpName.add(p[5])
                        } catch (_: Exception) {
                        }
                    }
                }
                line = br.readLine()
            }
        }

        val n = tmpLat.size
        val la = DoubleArray(n)
        val lo = DoubleArray(n)
        val ty = IntArray(n)
        val sp = IntArray(n)
        val re = BooleanArray(n)
        val nm = Array(n) { "" }
        for (i in 0 until n) {
            la[i] = tmpLat[i]
            lo[i] = tmpLon[i]
            ty[i] = tmpType[i]
            sp[i] = tmpSpeed[i]
            re[i] = tmpRear[i]
            nm[i] = tmpName[i]
        }
        install(la, lo, ty, sp, re, nm)
    }

    /**
     * v0.2.3 — 단위 테스트 전용: 에셋(Context) 없이 카메라 목록을 메모리에 직접 적재한다.
     * JVM 테스트에서 내장 카메라 + 공유 카메라 중복 억제(SharedPriorityTest)를 검증할 때 사용.
     */
    @Synchronized
    fun loadForTest(cams: List<Camera>) {
        val n = cams.size
        val la = DoubleArray(n)
        val lo = DoubleArray(n)
        val ty = IntArray(n)
        val sp = IntArray(n)
        val re = BooleanArray(n)
        val nm = Array(n) { "" }
        for (i in 0 until n) {
            val c = cams[i]
            la[i] = c.lat
            lo[i] = c.lon
            ty[i] = c.type
            sp[i] = c.speed
            re[i] = c.rear
            nm[i] = c.name
        }
        install(la, lo, ty, sp, re, nm)
    }

    private fun install(
        la: DoubleArray,
        lo: DoubleArray,
        ty: IntArray,
        sp: IntArray,
        re: BooleanArray,
        nm: Array<String>
    ) {
        val n = la.size
        val grid = HashMap<Long, ArrayList<Int>>()
        var rc = 0
        for (i in 0 until n) {
            if (re[i]) rc++
            val k = cellKey(floor(la[i] / CELL).toInt(), floor(lo[i] / CELL).toInt())
            var list = grid[k]
            if (list == null) {
                list = ArrayList()
                grid[k] = list
            }
            list.add(i)
        }
        val idx = HashMap<Long, IntArray>(grid.size)
        for ((k, v) in grid) idx[k] = v.toIntArray()

        lat = la
        lon = lo
        type = ty
        speed = sp
        rear = re
        name = nm
        cellIndex = idx
        count = n
        rearCount = rc
        loaded = true
    }

    fun get(i: Int): Camera = Camera(lat[i], lon[i], type[i], speed[i], rear[i], name[i])

    /** v0.3.3 — 내장 키(BuiltinKey)로 내장 카메라 한 대를 찾는다. 없으면 null(에쟛 데이터가 바뀐 경우). */
    fun findByKey(key: String?): Camera? {
        if (!loaded || key.isNullOrBlank()) return null
        for (i in 0 until count) {
            if (BuiltinKey.of(lat[i], lon[i], rear[i]) == key) return get(i)
        }
        return null
    }

    /** Indices of cameras within radiusM metres of (curLat, curLon). */
    fun query(curLat: Double, curLon: Double, radiusM: Double): IntArray {
        if (!loaded) return IntArray(0)
        val dLat = radiusM / 111320.0
        val cosLat = cos(Math.toRadians(curLat)).coerceAtLeast(0.1)
        val dLon = radiusM / (111320.0 * cosLat)
        val la0 = floor((curLat - dLat) / CELL).toInt()
        val la1 = floor((curLat + dLat) / CELL).toInt()
        val lo0 = floor((curLon - dLon) / CELL).toInt()
        val lo1 = floor((curLon + dLon) / CELL).toInt()
        val out = ArrayList<Int>(64)
        for (a in la0..la1) {
            for (o in lo0..lo1) {
                val arr = cellIndex[cellKey(a, o)] ?: continue
                for (i in arr) out.add(i)
            }
        }
        return out.toIntArray()
    }

    fun typeLabel(t: Int): String = when (t) {
        1 -> "과속 단속"
        2 -> "신호 단속"
        3 -> "신호+과속 단속"
        4 -> "통행위반 단속"
        5 -> "구간단속"
        else -> "기타 단속"
    }
}
