package com.teamattack.ridercam

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v0.3.6 — 인앱 자동 업데이트.
 *
 *  · 앱 실행/포그라운드(onResume) 때 GitHub 공개 API
 *    https://api.github.com/repos/dnjfao286-design/rider-cam-alert/releases/latest 를 조회한다(인증 불필요).
 *  · 2시간 쿨다운으로 과도한 호출을 막고, "나중에"를 누른 버전은 그날 하루 무시한다.
 *  · 새 버전이 있으면 다크 네이비·앰버 톤 모달(v0.3.6 → v0.3.7 · 릴리스 노트 최대 6줄 · [나중에]/[업데이트])을 띄운다.
 *  · [업데이트] → "알 수 없는 앱 설치 허용"(REQUEST_INSTALL_PACKAGES / canRequestPackageInstalls) 확인 →
 *    cacheDir/updates/riderhub-{ver}.apk 로 HTTPS 스트리밍 다운로드(진행률 % / MB) →
 *    UpdateFileProvider(${applicationId}.fileprovider, res/xml/file_paths.xml) 로 ACTION_VIEW 설치창.
 *  · 실패 시 [다시 시도] · [브라우저에서 열기] 폴백.
 *  · 순수 로직(SemVer·릴리스 JSON 파싱·노트 요약·당일 무시)은 UpdaterCore 에 두어 JVM 단위 테스트(AppUpdaterTest)로 검증한다.
 */
data class LatestRelease(
    val tag: String,          // 예: v0.3.7
    val version: String,      // 정규화: 0.3.7
    val name: String,
    val notes: String,
    val apkUrl: String,
    val htmlUrl: String
)

/** 순수 Kotlin(Android 의존 없음) — 단위 테스트 대상. */
object UpdaterCore {

    /** "v0.3.7" · " V1.2 " → "0.3.7" · "1.2". 숫자 구간이 없으면 null. */
    fun normalizeVersion(raw: String): String? {
        var s = raw.trim()
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1)
        val cut = s.indexOfFirst { it == '-' || it == '+' || it == ' ' || it == '(' }
        if (cut >= 0) s = s.substring(0, cut)
        if (s.isEmpty()) return null
        val parts = s.split('.')
        if (parts.isEmpty() || parts.size > 6) return null
        for (p in parts) {
            if (p.isEmpty() || !p.all { it.isDigit() }) return null
        }
        return parts.joinToString(".")
    }

    /** 숫자 SemVer 비교. a<b → -1, a==b → 0, a>b → 1. 해석 불가면 0(같음 취급). */
    fun compareVersions(a: String, b: String): Int {
        val na = normalizeVersion(a) ?: return 0
        val nb = normalizeVersion(b) ?: return 0
        val pa = na.split('.').map { it.toLongOrNull() ?: 0L }
        val pb = nb.split('.').map { it.toLongOrNull() ?: 0L }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val x = pa.getOrElse(i) { 0L }
            val y = pb.getOrElse(i) { 0L }
            if (x < y) return -1
            if (x > y) return 1
        }
        return 0
    }

    /** latest 가 current 보다 높은 버전인가 (예: "v0.3.7" > "0.3.6"). */
    fun isNewer(latest: String, current: String): Boolean = compareVersions(latest, current) > 0

    /** "나중에"로 오늘 하루 무시할 버전인지. skipVersion/skipDay 는 SharedPreferences 에 저장해 둔 값. */
    fun isSkipActive(skipVersion: String, skipDay: String, todayDay: String, candidateVersion: String): Boolean {
        val a = normalizeVersion(skipVersion) ?: return false
        val b = normalizeVersion(candidateVersion) ?: return false
        return skipDay == todayDay && a == b
    }

    /** 다운로드 파일명: cacheDir/updates/riderhub-{ver}.apk */
    fun apkFileName(version: String): String {
        val v = normalizeVersion(version) ?: version.trim().ifEmpty { "latest" }
        return "riderhub-$v.apk"
    }

    /** 릴리스 body → 최대 maxLines 줄 요약(빈 줄 제외, 마크다운 머리글/불릿 기호 제거, 한 줄 90자 제한). */
    fun summaryLines(body: String, maxLines: Int = 6): List<String> {
        if (body.isBlank() || maxLines <= 0) return emptyList()
        val out = ArrayList<String>()
        for (raw in body.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            var s = raw.trim()
            if (s.isEmpty()) continue
            if (s.startsWith("```")) continue
            s = s.replace(Regex("^#{1,6}\\s*"), "")
            s = s.replace(Regex("^[-*•]\\s+"), "")
            s = s.replace(Regex("^\\d+[.)]\\s+"), "")
            s = s.replace("**", "").replace("__", "").replace("`", "")
            s = s.replace(Regex("\\s+"), " ").trim()
            if (s.isEmpty()) continue
            if (s.length > 90) s = s.substring(0, 89).trimEnd() + "…"
            out.add(s)
            if (out.size >= maxLines) break
        }
        return out
    }

    /**
     * GitHub releases/latest JSON → LatestRelease.
     *  · draft / prerelease 는 null.
     *  · APK 에셋(*.apk)의 browser_download_url 을 우선 고르고, 없으면 첫 에셋의 browser_download_url,
     *    그것도 없으면 html_url 로 폴백한다.
     */
    fun parseRelease(json: String): LatestRelease? {
        val root = try {
            MiniJson.parse(json) as? Map<*, *>
        } catch (_: Exception) {
            null
        } ?: return null
        if (root["draft"] == true) return null
        if (root["prerelease"] == true) return null
        val tag = (root["tag_name"] as? String)?.trim().orEmpty()
        if (tag.isEmpty()) return null
        val version = normalizeVersion(tag) ?: tag.trim()
        val name = (root["name"] as? String)?.trim().orEmpty()
        val body = root["body"] as? String ?: ""
        val htmlUrl = (root["html_url"] as? String)?.trim().orEmpty()

        var apkUrl = ""
        var firstAssetUrl = ""
        val assets = root["assets"] as? List<*> ?: emptyList<Any?>()
        for (a in assets) {
            val m = a as? Map<*, *> ?: continue
            val n = (m["name"] as? String)?.trim().orEmpty()
            val u = (m["browser_download_url"] as? String)?.trim().orEmpty()
            if (u.isEmpty()) continue
            if (firstAssetUrl.isEmpty()) firstAssetUrl = u
            if (n.endsWith(".apk", ignoreCase = true)) {
                apkUrl = u
                break
            }
        }
        if (apkUrl.isEmpty()) apkUrl = firstAssetUrl
        if (apkUrl.isEmpty()) apkUrl = htmlUrl
        return LatestRelease(tag = tag, version = version, name = name, notes = body, apkUrl = apkUrl, htmlUrl = htmlUrl)
    }
}

/**
 * 아주 작은 JSON 파서(순수 Kotlin). org.json 은 JVM 단위 테스트에서 스텁으로 대체돼 안 믿을 수 있으므로
 * 릴리스 JSON 파싱은 이 파서로 하고 테스트한다.
 */
internal object MiniJson {
    fun parse(text: String): Any? {
        val p = Parser(text)
        val v = p.readValue()
        p.skipWs()
        return v
    }

    private class Parser(val s: String) {
        var i = 0

        fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun readValue(): Any? {
            skipWs()
            if (i >= s.length) return null
            return when (s[i]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> {
                    expect("true"); true
                }
                'f' -> {
                    expect("false"); false
                }
                'n' -> {
                    expect("null"); null
                }
                else -> readNumber()
            }
        }

        private fun expect(word: String) {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("JSON: expected $word at $i")
            i += word.length
        }

        private fun readObject(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++ // {
            skipWs()
            if (i < s.length && s[i] == '}') {
                i++; return out
            }
            while (i < s.length) {
                skipWs()
                val key = readString()
                skipWs()
                if (i >= s.length || s[i] != ':') throw IllegalArgumentException("JSON: expected : at $i")
                i++
                out[key] = readValue()
                skipWs()
                if (i >= s.length) break
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++; return out
                    }
                    else -> throw IllegalArgumentException("JSON: expected , or } at $i")
                }
            }
            throw IllegalArgumentException("JSON: unterminated object")
        }

        private fun readArray(): List<Any?> {
            val out = ArrayList<Any?>()
            i++ // [
            skipWs()
            if (i < s.length && s[i] == ']') {
                i++; return out
            }
            while (i < s.length) {
                out.add(readValue())
                skipWs()
                if (i >= s.length) break
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++; return out
                    }
                    else -> throw IllegalArgumentException("JSON: expected , or ] at $i")
                }
            }
            throw IllegalArgumentException("JSON: unterminated array")
        }

        private fun readString(): String {
            if (i >= s.length || s[i] != '"') throw IllegalArgumentException("JSON: expected string at $i")
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) break
                        val e = s[i++]
                        when (e) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 <= s.length) {
                                    val hex = s.substring(i, i + 4)
                                    val code = hex.toIntOrNull(16)
                                    if (code != null) sb.append(code.toChar())
                                    i += 4
                                }
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("JSON: unterminated string")
        }

        private fun readNumber(): Any {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '-' || s[i] == '+' || s[i] == '.' || s[i] == 'e' || s[i] == 'E')) i++
            if (start == i) throw IllegalArgumentException("JSON: unexpected char at $i")
            val tok = s.substring(start, i)
            return tok.toDoubleOrNull() ?: 0.0
        }
    }
}

object AppUpdater {
    private const val SP = "riderhub_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_SKIP_VERSION = "skip_version"
    private const val KEY_SKIP_DAY = "skip_day"

    const val LATEST_API = "https://api.github.com/repos/dnjfao286-design/rider-cam-alert/releases/latest"

    /** 자동 확인 쿨다운(2시간 — 1~6시간 범위). */
    const val COOLDOWN_MS = 2 * 60 * 60 * 1000L

    private val main = Handler(Looper.getMainLooper())

    private var dialogShowing = false
    private var checking = false
    private var downloading = false
    @Volatile private var cancelDownload = false
    private var pendingAfterPermission: LatestRelease? = null

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)

    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun currentVersion(c: Context): String {
        return try {
            c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: BuildConfig.VERSION_NAME
        } catch (_: Exception) {
            BuildConfig.VERSION_NAME
        }
    }

    fun markChecked(c: Context) {
        sp(c).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
    }

    fun shouldAutoCheck(c: Context): Boolean {
        val last = sp(c).getLong(KEY_LAST_CHECK, 0L)
        return last <= 0L || System.currentTimeMillis() - last >= COOLDOWN_MS
    }

    fun markSkippedToday(c: Context, version: String) {
        sp(c).edit().putString(KEY_SKIP_VERSION, version)
            .putString(KEY_SKIP_DAY, todayKey()).apply()
    }

    fun isSkippedToday(c: Context, version: String): Boolean {
        val p = sp(c)
        return UpdaterCore.isSkipActive(
            p.getString(KEY_SKIP_VERSION, "") ?: "",
            p.getString(KEY_SKIP_DAY, "") ?: "",
            todayKey(),
            version
        )
    }

    /** 앱 시작/포그라운드: 쿨다운 안이면 조용히 넘어가고, 새 버전이 있으면(오늘 "나중에" 안 눌렀으면) 모달을 띄운다. */
    fun autoCheck(activity: Activity) {
        if (activity.isFinishing) return
        if (!shouldAutoCheck(activity)) return
        if (checking || dialogShowing || downloading) return
        checkAsync(activity, force = false, showUpToDate = false, onStatus = null)
    }

    /** 설정 탭 [🔄 업데이트 확인]: 쿨다운 무시하고 즉시 확인. 최신이면 "최신 버전이에요 (v0.3.6)" 안내. */
    fun manualCheck(activity: Activity, onStatus: (String) -> Unit) {
        if (checking) {
            onStatus("업데이트 확인 중이에요…")
            return
        }
        checkAsync(activity, force = true, showUpToDate = true, onStatus = onStatus)
    }

    private fun checkAsync(activity: Activity, force: Boolean, showUpToDate: Boolean, onStatus: ((String) -> Unit)?) {
        if (!force && !shouldAutoCheck(activity)) return
        markChecked(activity)
        checking = true
        val app = activity.applicationContext
        val current = currentVersion(activity)
        Thread {
            var release: LatestRelease? = null
            var error: String? = null
            try {
                val text = httpGetText(LATEST_API)
                release = UpdaterCore.parseRelease(text)
                if (release == null) error = "릴리스 정보를 읽지 못했어요"
            } catch (e: Exception) {
                error = "업데이트 확인 실패 · 인터넷 연결을 확인해 주세요"
            }
            checking = false
            main.post {
                if (activity.isFinishing) return@post
                when {
                    error != null -> onStatus?.invoke(error)
                    release == null -> onStatus?.invoke("업데이트 정보를 읽지 못했어요")
                    UpdaterCore.isNewer(release.tag, current) -> {
                        onStatus?.invoke("새 버전 ${release.tag} 발견")
                        if (!force && isSkippedToday(activity, release.version)) return@post
                        showUpdateDialog(activity, current, release)
                    }
                    else -> {
                        val msg = "최신 버전이에요 (v$current)"
                        if (showUpToDate) Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                        onStatus?.invoke(msg)
                    }
                }
            }
        }.start()
    }

    private fun httpGetText(url: String): String {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "riderhub-updater/" + BuildConfig.VERSION_NAME)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    // ---------------------------------------------------------------- 공통 UI 헬퍼

    private fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(bg: Int, radiusDp: Int, c: Context, strokeDp: Int = 0, strokeColor: Int = 0): GradientDrawable {
        val g = GradientDrawable()
        g.cornerRadius = dp(c, radiusDp).toFloat()
        g.setColor(bg)
        if (strokeDp > 0) g.setStroke(dp(c, strokeDp), strokeColor)
        return g
    }

    private fun darkButton(c: Context, text: String, bg: Int, fg: Int): Button {
        val b = Button(c)
        b.text = text
        b.isAllCaps = false
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        b.setTextColor(fg)
        b.setTypeface(Typeface.DEFAULT_BOLD)
        b.background = rounded(bg, 12, c)
        b.elevation = 0f
        b.setPadding(dp(c, 8), 0, dp(c, 8), 0)
        return b
    }

    private fun darkDialog(activity: Activity, content: View): AlertDialog {
        val dlg = AlertDialog.Builder(activity).setView(content).create()
        dlg.setCanceledOnTouchOutside(true)
        dlg.setOnDismissListener { dialogShowing = false }
        return dlg
    }

    private fun showTransparent(dlg: AlertDialog) {
        try {
            dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- 업데이트 모달 (다크 네이비 · 앰버)

    private fun showUpdateDialog(activity: Activity, current: String, release: LatestRelease) {
        if (activity.isFinishing || dialogShowing) return
        dialogShowing = true
        val c = activity
        val root = LinearLayout(c)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 14))
        root.background = rounded(Color.parseColor("#111A2C"), 20, c, 1, Color.parseColor("#2A3A57"))

        val title = TextView(c)
        title.text = "🚀 새 버전이 있어요"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        title.setTypeface(Typeface.DEFAULT_BOLD)
        title.setTextColor(Color.parseColor("#F59E0B"))
        root.addView(title)

        val ver = TextView(c)
        ver.text = "v${UpdaterCore.normalizeVersion(current) ?: current}  →  ${release.tag}"
        ver.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        ver.setTypeface(Typeface.DEFAULT_BOLD)
        ver.setTextColor(Color.parseColor("#F1F5FB"))
        val lpVer = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpVer.topMargin = dp(c, 6)
        root.addView(ver, lpVer)

        val sub = TextView(c)
        sub.text = "라이더허브 업데이트 · 지금 설치하면 바로 적용돼요"
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        sub.setTextColor(Color.parseColor("#8FA0B8"))
        root.addView(sub)

        val lines = UpdaterCore.summaryLines(release.notes, 6)
        if (lines.isNotEmpty()) {
            val notes = TextView(c)
            notes.text = lines.joinToString("\n")
            notes.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            notes.setTextColor(Color.parseColor("#CBD5E1"))
            notes.setLineSpacing(0f, 1.25f)
            notes.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10))
            notes.background = rounded(Color.parseColor("#18233A"), 12, c, 1, Color.parseColor("#22304A"))
            val sc = ScrollView(c)
            sc.addView(notes)
            val lpSc = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpSc.topMargin = dp(c, 12)
            root.addView(sc, lpSc)
        }

        val row = LinearLayout(c)
        row.orientation = LinearLayout.HORIZONTAL
        val later = darkButton(c, "나중에", Color.parseColor("#18233A"), Color.parseColor("#CBD5E1"))
        val update = darkButton(c, "업데이트", Color.parseColor("#F59E0B"), Color.parseColor("#111827"))
        row.addView(later, LinearLayout.LayoutParams(0, dp(c, 48), 1f))
        val lpUp = LinearLayout.LayoutParams(0, dp(c, 48), 1.6f)
        lpUp.leftMargin = dp(c, 8)
        row.addView(update, lpUp)
        val lpRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpRow.topMargin = dp(c, 14)
        root.addView(row, lpRow)

        val dlg = darkDialog(activity, root)
        later.setOnClickListener {
            markSkippedToday(c, release.version)
            dlg.dismiss()
        }
        update.setOnClickListener {
            dlg.dismiss()
            startUpdateFlow(activity, release)
        }
        dlg.show()
        showTransparent(dlg)
    }

    // ---------------------------------------------------------------- 설치 권한 → 다운로드 → 설치

    private fun startUpdateFlow(activity: Activity, release: LatestRelease) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            pendingAfterPermission = release
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName))
                )
                Toast.makeText(activity, "‘알 수 없는 앱 설치 허용’을 켜고 돌아오면 이어서 설치해요", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                openInBrowser(activity, release.apkUrl.ifBlank { release.htmlUrl })
            }
            return
        }
        downloadAndInstall(activity, release)
    }

    /** “알 수 없는 앱 설치 허용” 설정에서 돌아왔을 때 이어서 설치. MainActivity/SettingsActivity onResume 에서 호출. */
    fun resumePendingInstall(activity: Activity) {
        val rel = pendingAfterPermission ?: return
        if (activity.isFinishing) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) return
        pendingAfterPermission = null
        downloadAndInstall(activity, rel)
    }

    private fun showProgressDialog(activity: Activity, release: LatestRelease, onCancel: () -> Unit): AlertDialog {
        val c = activity
        val root = LinearLayout(c)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 14))
        root.background = rounded(Color.parseColor("#111A2C"), 20, c, 1, Color.parseColor("#2A3A57"))

        val title = TextView(c)
        title.text = "⬇ 업데이트 다운로드 중"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        title.setTypeface(Typeface.DEFAULT_BOLD)
        title.setTextColor(Color.parseColor("#F59E0B"))
        root.addView(title)

        val ver = TextView(c)
        ver.text = "라이더허브 ${release.tag}"
        ver.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        ver.setTextColor(Color.parseColor("#8FA0B8"))
        root.addView(ver)

        val bar = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        bar.progress = 0
        try {
            bar.progressTintList = ColorStateList.valueOf(Color.parseColor("#F59E0B"))
        } catch (_: Exception) {
        }
        val lpBar = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 14))
        lpBar.topMargin = dp(c, 14)
        root.addView(bar, lpBar)

        val status = TextView(c)
        status.text = "0% · 연결 중…"
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        status.setTextColor(Color.parseColor("#F1F5FB"))
        status.setPadding(0, dp(c, 6), 0, 0)
        status.tag = "update_progress_text"
        root.addView(status)

        val cancel = darkButton(c, "취소", Color.parseColor("#18233A"), Color.parseColor("#CBD5E1"))
        val lpCancel = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 44))
        lpCancel.topMargin = dp(c, 12)
        root.addView(cancel, lpCancel)

        val dlg = AlertDialog.Builder(c).setView(root).setCancelable(false).create()
        cancel.setOnClickListener {
            onCancel()
            dlg.dismiss()
        }
        return dlg
    }

    private fun updateProgress(dlg: AlertDialog, release: LatestRelease, done: Long, total: Long) {
        try {
            if (!dlg.isShowing) return
            val root = dlg.window?.decorView?.findViewWithTag<TextView>("update_progress_text") ?: return
            val bar = findProgressBar(dlg.window?.decorView)
            val mb = done / (1024.0 * 1024.0)
            if (total > 0) {
                val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                if (bar != null) bar.progress = pct
                root.text = "$pct% · ${String.format(Locale.US, "%.1f", mb)} / ${String.format(Locale.US, "%.1f", total / (1024.0 * 1024.0))} MB"
            } else {
                if (bar != null) bar.isIndeterminate = true
                root.text = "${String.format(Locale.US, "%.1f", mb)} MB 받는 중…"
            }
        } catch (_: Exception) {
        }
    }

    private fun findProgressBar(v: View?): ProgressBar? {
        if (v == null) return null
        if (v is ProgressBar) return v
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                val r = findProgressBar(v.getChildAt(i))
                if (r != null) return r
            }
        }
        return null
    }

    private fun openFollowing(url: String): HttpURLConnection {
        var u = url
        for (i in 0 until 6) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10000
            c.readTimeout = 20000
            c.requestMethod = "GET"
            c.setRequestProperty("User-Agent", "riderhub-updater/" + BuildConfig.VERSION_NAME)
            c.setRequestProperty("Accept", "*/*")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                try {
                    c.disconnect()
                } catch (_: Exception) {
                }
                if (loc.isNullOrBlank()) throw IOException("HTTP $code")
                u = if (loc.startsWith("http://") || loc.startsWith("https://")) loc else URL(URL(u), loc).toString()
                continue
            }
            return c
        }
        throw IOException("리다이렉트가 너무 많아요")
    }

    private fun downloadAndInstall(activity: Activity, release: LatestRelease) {
        if (downloading) return
        val url = release.apkUrl.ifBlank { release.htmlUrl }
        if (url.isBlank()) {
            Toast.makeText(activity, "다운로드 주소가 없어요", Toast.LENGTH_SHORT).show()
            return
        }
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            openInBrowser(activity, url)
            return
        }
        val dir = File(activity.cacheDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, UpdaterCore.apkFileName(release.version))
        val tmp = File(dir, target.name + ".part")
        downloading = true
        cancelDownload = false
        val dlg = showProgressDialog(activity, release) { cancelDownload = true }
        dlg.show()
        showTransparent(dlg)
        val ui = Handler(Looper.getMainLooper())
        Thread {
            var ok = false
            var err = ""
            var cancelled = false
            try {
                if (tmp.exists()) tmp.delete()
                val conn = openFollowing(url)
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) throw IOException("HTTP $code")
                    val total = conn.contentLengthLong.takeIf { it > 0 } ?: -1L
                    conn.inputStream.use { input ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(16 * 1024)
                            var done = 0L
                            var lastPost = 0L
                            while (true) {
                                if (cancelDownload) {
                                    cancelled = true
                                    throw IOException("cancelled")
                                }
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - lastPost >= 120) {
                                    lastPost = now
                                    val d = done
                                    ui.post { updateProgress(dlg, release, d, total) }
                                }
                            }
                            val d = done
                            ui.post { updateProgress(dlg, release, d, total) }
                        }
                    }
                } finally {
                    try {
                        conn.disconnect()
                    } catch (_: Exception) {
                    }
                }
                if (tmp.length() < 1024) throw IOException("빈 파일")
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                ok = true
            } catch (e: Exception) {
                cancelled = cancelled || e.message == "cancelled"
                err = when {
                    cancelled -> ""
                    e.message?.startsWith("HTTP") == true -> e.message ?: "네트워크 오류"
                    else -> "다운로드 실패 (${e.javaClass.simpleName})"
                }
                try {
                    if (tmp.exists()) tmp.delete()
                } catch (_: Exception) {
                }
            }
            downloading = false
            ui.post {
                try {
                    if (dlg.isShowing) dlg.dismiss()
                } catch (_: Exception) {
                }
                if (cancelled) {
                    Toast.makeText(activity, "다운로드를 취소했어요", Toast.LENGTH_SHORT).show()
                    return@post
                }
                if (activity.isFinishing) return@post
                if (ok) installApk(activity, target, release)
                else showDownloadFailDialog(activity, release, err) { downloadAndInstall(activity, release) }
            }
        }.start()
    }

    private fun installApk(activity: Activity, file: File, release: LatestRelease) {
        if (!file.exists()) {
            showDownloadFailDialog(activity, release, "다운로드한 파일이 없어요") { downloadAndInstall(activity, release) }
            return
        }
        try {
            val uri = Uri.parse("content://" + activity.packageName + ".fileprovider/updates/" + file.name)
            val intent = Intent(Intent.ACTION_VIEW)
            intent.setDataAndType(uri, "application/vnd.android.package-archive")
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(activity, "설치 화면을 열지 못했어요 · 브라우저로 내려받아 주세요", Toast.LENGTH_LONG).show()
            openInBrowser(activity, release.apkUrl.ifBlank { release.htmlUrl })
        }
    }

    private fun showDownloadFailDialog(activity: Activity, release: LatestRelease, reason: String, onRetry: () -> Unit) {
        if (activity.isFinishing) return
        val c = activity
        val root = LinearLayout(c)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 14))
        root.background = rounded(Color.parseColor("#111A2C"), 20, c, 1, Color.parseColor("#2A3A57"))

        val title = TextView(c)
        title.text = "⚠ 업데이트 다운로드 실패"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        title.setTypeface(Typeface.DEFAULT_BOLD)
        title.setTextColor(Color.parseColor("#F59E0B"))
        root.addView(title)

        val msg = TextView(c)
        msg.text = "라이더허브 ${release.tag} · ${reason.ifBlank { "네트워크 오류" }}\nWi-Fi나 데이터 연결을 확인한 뒤 다시 시도해 주세요."
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        msg.setTextColor(Color.parseColor("#CBD5E1"))
        msg.setLineSpacing(0f, 1.25f)
        val lpMsg = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpMsg.topMargin = dp(c, 8)
        root.addView(msg, lpMsg)

        val retry = darkButton(c, "다시 시도", Color.parseColor("#F59E0B"), Color.parseColor("#111827"))
        val lpRetry = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 48))
        lpRetry.topMargin = dp(c, 14)
        root.addView(retry, lpRetry)

        val row = LinearLayout(c)
        row.orientation = LinearLayout.HORIZONTAL
        val browser = darkButton(c, "브라우저에서 열기", Color.parseColor("#18233A"), Color.parseColor("#CBD5E1"))
        val close = darkButton(c, "닫기", Color.parseColor("#18233A"), Color.parseColor("#CBD5E1"))
        row.addView(browser, LinearLayout.LayoutParams(0, dp(c, 44), 1.7f))
        val lpClose = LinearLayout.LayoutParams(0, dp(c, 44), 1f)
        lpClose.leftMargin = dp(c, 8)
        row.addView(close, lpClose)
        val lpRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpRow.topMargin = dp(c, 8)
        root.addView(row, lpRow)

        val dlg = darkDialog(activity, root)
        retry.setOnClickListener {
            dlg.dismiss()
            onRetry()
        }
        browser.setOnClickListener {
            dlg.dismiss()
            openInBrowser(activity, release.apkUrl.ifBlank { release.htmlUrl })
        }
        close.setOnClickListener { dlg.dismiss() }
        dlg.show()
        showTransparent(dlg)
    }

    private fun openInBrowser(activity: Activity, url: String) {
        if (url.isBlank()) return
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(activity, "브라우저를 열 수 없어요", Toast.LENGTH_SHORT).show()
        }
    }
}
