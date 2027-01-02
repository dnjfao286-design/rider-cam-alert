package com.teamattack.ridercam

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * v0.3.6 — 앱 내부 cacheDir/updates 에 받은 업데이트 APK 를 설치 Intent 로 안전하게 넘기는 최소 FileProvider.
 *  · AndroidX 없이(순수 프레임워크) 동작하도록 ContentProvider 로 직접 구현한다.
 *  · authority: ${applicationId}.fileprovider (AndroidManifest provider 참조)
 *  · 노출 경로는 res/xml/file_paths.xml 의 <cache-path name="updates" path="updates/"/> 만 허용한다.
 *  · URI 예: content://com.teamattack.ridercam.fileprovider/updates/riderhub-0.3.7.apk
 */
class UpdateFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = "application/vnd.android.package-archive"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("no context")
        if (mode != "r") throw SecurityException("읽기 전용입니다")
        val file = resolveFile(uri) ?: throw FileNotFoundException("허용되지 않은 경로: $uri")
        if (!file.exists() || !file.isFile) throw FileNotFoundException("파일 없음: $uri")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** file_paths.xml 에 선언된 cache-path(업데이트 폴더) 안의 파일만 돌려준다. 경로 탈출(..) 금지. */
    private fun resolveFile(uri: Uri): File? {
        val ctx = context ?: return null
        val segs = uri.pathSegments
        if (segs.size < 2) return null
        val name = segs[0]
        val rel = segs.subList(1, segs.size).joinToString("/")
        if (rel.isEmpty() || rel.contains("..") || rel.contains('\\')) return null
        val rootRel = allowedRoots(ctx.applicationContext)[name] ?: return null
        val root = File(ctx.cacheDir, rootRel).canonicalFile
        val file = File(root, rel).canonicalFile
        val prefix = root.path + File.separator
        if (!file.path.startsWith(prefix)) return null
        return file
    }

    /** res/xml/file_paths.xml 의 <cache-path name="..." path="..."/> 목록을 읽는다. */
    private fun allowedRoots(ctx: android.content.Context): Map<String, String> {
        val out = HashMap<String, String>()
        try {
            val ai = ctx.packageManager.getApplicationInfo(ctx.packageName, PackageManager.GET_META_DATA)
            val resId = ai.metaData?.getInt("android.support.FILE_PROVIDER_PATHS", 0) ?: 0
            if (resId == 0) return out
            val xp = ctx.resources.getXml(resId)
            var ev = xp.eventType
            while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (ev == org.xmlpull.v1.XmlPullParser.START_TAG && xp.name == "cache-path") {
                    val name = xp.getAttributeValue(null, "name")?.trim().orEmpty()
                    val path = xp.getAttributeValue(null, "path")?.trim()?.trim('/') ?: ""
                    if (name.isNotEmpty()) out[name] = path
                }
                ev = xp.next()
            }
        } catch (_: Exception) {
        }
        if (out.isEmpty()) out["updates"] = "updates"
        return out
    }
}
