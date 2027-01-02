package com.teamattack.ridercam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.6 — 인앱 자동 업데이트(AppUpdater) 순수 로직 단위 테스트 (순수 JVM).
 *  · 숫자 SemVer 비교 (v0.3.7 > 0.3.6, 자리수 다른 버전, 접미사)
 *  · GitHub releases/latest JSON 파싱 (APK 에셋 선택 · browser_download_url 폴백 · draft/prerelease 제외)
 *  · 릴리스 노트 요약(최대 6줄, 마크다운 기호 제거)
 *  · "나중에" 당일 무시 규칙 · 다운로드 파일명
 */
class AppUpdaterTest {

    // ── 1) SemVer ──

    @Test
    fun normalizeVersion_stripsVAndSuffix() {
        assertEquals("0.3.7", UpdaterCore.normalizeVersion("v0.3.7"))
        assertEquals("0.3.7", UpdaterCore.normalizeVersion(" V0.3.7 "))
        assertEquals("0.3.7", UpdaterCore.normalizeVersion("v0.3.7-beta"))
        assertEquals("1.2", UpdaterCore.normalizeVersion("1.2"))
        assertNull(UpdaterCore.normalizeVersion(""))
        assertNull(UpdaterCore.normalizeVersion("v"))
        assertNull(UpdaterCore.normalizeVersion("abc"))
        assertNull(UpdaterCore.normalizeVersion("0.3.x"))
    }

    @Test
    fun compareVersions_numericNotLexicographic() {
        assertTrue(UpdaterCore.isNewer("v0.3.7", "0.3.6"))
        assertTrue(UpdaterCore.isNewer("0.4.0", "v0.3.9"))
        assertTrue(UpdaterCore.isNewer("v0.10.0", "v0.9.9"))
        assertTrue(UpdaterCore.isNewer("v1.0", "v0.9.9"))
        assertTrue(UpdaterCore.isNewer("v0.3.6.1", "0.3.6"))
        assertFalse(UpdaterCore.isNewer("v0.3.6", "0.3.6"))
        assertFalse(UpdaterCore.isNewer("0.3.5", "v0.3.6"))
        assertFalse(UpdaterCore.isNewer("garbage", "0.3.6"))
        assertEquals(0, UpdaterCore.compareVersions("v0.3.6", "0.3.6"))
        assertEquals(-1, UpdaterCore.compareVersions("0.3.5", "0.3.6"))
        assertEquals(1, UpdaterCore.compareVersions("0.3.7", "0.3.6"))
    }

    // ── 2) 릴리스 JSON 파싱 ──

    private val sampleRelease = """
        {
          "tag_name": "v0.3.7",
          "name": "라이더허브 v0.3.7",
          "html_url": "https://github.com/dnjfao286-design/rider-cam-alert/releases/tag/v0.3.7",
          "draft": false,
          "prerelease": false,
          "body": "라이더허브 v0.3.7\n- 속도 보정 개선\n- 제보 UI 수정\n- 타임라인 안정화\n- 버그 1\n- 버그 2\n- 버그 3\n- 버그 4",
          "assets": [
            { "name": "release-notes.txt", "browser_download_url": "https://example.com/notes.txt" },
            { "name": "rider-cam-alert-debug.apk", "browser_download_url": "https://github.com/dnjfao286-design/rider-cam-alert/releases/download/v0.3.7/rider-cam-alert-debug.apk" }
          ]
        }
    """.trimIndent()

    @Test
    fun parseRelease_picksApkAssetAndVersion() {
        val r = UpdaterCore.parseRelease(sampleRelease)
        assertNotNull(r)
        assertEquals("v0.3.7", r!!.tag)
        assertEquals("0.3.7", r.version)
        assertEquals("rider-cam-alert-debug.apk", r.apkUrl.substringAfterLast('/'))
        assertTrue(r.apkUrl.startsWith("https://"))
        assertEquals("https://github.com/dnjfao286-design/rider-cam-alert/releases/tag/v0.3.7", r.htmlUrl)
        assertTrue(UpdaterCore.isNewer(r.tag, "0.3.6"))
    }

    @Test
    fun parseRelease_fallsBackToFirstAssetUrlThenHtml() {
        val noApk = """{"tag_name":"v0.4.0","assets":[{"name":"app.zip","browser_download_url":"https://example.com/app.zip"}]}"""
        val r1 = UpdaterCore.parseRelease(noApk)
        assertNotNull(r1)
        assertEquals("https://example.com/app.zip", r1!!.apkUrl)

        val noAssets = """{"tag_name":"v0.4.1","html_url":"https://example.com/release"}"""
        val r2 = UpdaterCore.parseRelease(noAssets)
        assertNotNull(r2)
        assertEquals("https://example.com/release", r2!!.apkUrl)
    }

    @Test
    fun parseRelease_skipsDraftAndPrereleaseAndBadJson() {
        assertNull(UpdaterCore.parseRelease("""{"tag_name":"v0.3.7","draft":true}"""))
        assertNull(UpdaterCore.parseRelease("""{"tag_name":"v0.3.7","prerelease":true}"""))
        assertNull(UpdaterCore.parseRelease("""{"name":"no tag"}"""))
        assertNull(UpdaterCore.parseRelease("not json at all"))
        assertNull(UpdaterCore.parseRelease(""))
    }

    @Test
    fun parseRelease_handlesEscapesInNotes() {
        val json = """{"tag_name":"v0.3.8","body":"첫 줄\n\"따옴표\" \u2192 화살표 \\ 역슬래시"}"""
        val r = UpdaterCore.parseRelease(json)
        assertNotNull(r)
        assertEquals("첫 줄\n\"따옴표\" → 화살표 \\ 역슬래시", r!!.notes)
    }

    // ── 3) 릴리스 노트 요약 ──

    @Test
    fun summaryLines_maxSixCleanedLines() {
        val body = "## 라이더허브 v0.3.7\n\n- 속도 보정 개선\n- 제보 UI 수정\n* 타임라인 안정화\n1. 버그 1\n- 버그 2\n- 버그 3\n- 버그 4\n- 버그 5"
        val lines = UpdaterCore.summaryLines(body, 6)
        assertEquals(6, lines.size)
        assertEquals("라이더허브 v0.3.7", lines[0])
        assertEquals("속도 보정 개선", lines[1])
        assertEquals("제보 UI 수정", lines[2])
        assertEquals("타임라인 안정화", lines[3])
        assertEquals("버그 1", lines[4])
        assertEquals("버그 2", lines[5])
        assertTrue(UpdaterCore.summaryLines("", 6).isEmpty())
        assertTrue(UpdaterCore.summaryLines("  \n\n ", 6).isEmpty())
        // 아주 긴 줄은 90자로 줄임
        val long = UpdaterCore.summaryLines("가".repeat(200), 6)
        assertEquals(1, long.size)
        assertTrue(long[0].endsWith("…"))
        assertTrue(long[0].length <= 90)
    }

    // ── 4) "나중에" 당일 무시 · 파일명 ──

    @Test
    fun skipActive_onlySameVersionAndSameDay() {
        assertTrue(UpdaterCore.isSkipActive("0.3.7", "2027-01-02", "2027-01-02", "v0.3.7"))
        assertFalse(UpdaterCore.isSkipActive("0.3.7", "2027-01-02", "2027-01-03", "v0.3.7"))
        assertFalse(UpdaterCore.isSkipActive("0.3.7", "2027-01-02", "2027-01-02", "v0.3.8"))
        assertFalse(UpdaterCore.isSkipActive("", "", "2027-01-02", "v0.3.7"))
    }

    @Test
    fun apkFileName_usesNormalizedVersion() {
        assertEquals("riderhub-0.3.7.apk", UpdaterCore.apkFileName("v0.3.7"))
        assertEquals("riderhub-0.3.6.apk", UpdaterCore.apkFileName("0.3.6"))
    }
}
