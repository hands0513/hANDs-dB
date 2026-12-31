package com.hands.db

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app installer download: the update page pulls the new APK straight
 * from the project's own GitHub Release, verifies size + SHA-256 from
 * hotupdate.json, then hands it to the system installer. Nothing else is
 * ever downloaded here (audio stays local-upload only).
 *
 * No androidx in this project, so instead of FileProvider a tiny
 * ContentProvider serves the downloaded APK from filesDir/updates with a
 * per-intent read grant.
 */
object UpdateInstaller {
    @Volatile var downloading = false
    @Volatile var cancelRequested = false
    @Volatile var progressPct = -1          // -1 idle, 0..100 downloading
    @Volatile var progressText = ""

    fun updateDir(ctx: Context): File = File(ctx.filesDir, "updates").apply { mkdirs() }

    fun apkFile(ctx: Context, versionName: String): File =
        File(updateDir(ctx), "hANDs-dB-v$versionName.apk")

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = ins.read(buf); if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** True when [file] matches the manifest size (if given) and SHA-256 (if given). */
    fun verify(file: File, size: Long, sha256: String): Boolean {
        if (!file.exists() || file.length() == 0L) return false
        if (size > 0 && file.length() != size) return false
        if (sha256.isNotEmpty() && !sha256(file).equals(sha256, ignoreCase = true)) return false
        return true
    }

    /**
     * Download [url] to [dest] with Range resume on a leftover .part file.
     * Blocking; call off the UI thread. [onProgress] fires on this thread.
     * Returns null on success, or a human-readable failure reason.
     */
    fun download(url: String, dest: File, size: Long, sha256: String,
                 onProgress: (pct: Int, text: String) -> Unit): String? {
        if (verify(dest, size, sha256)) return null
        val part = File(dest.parentFile, dest.name + ".part")
        downloading = true; cancelRequested = false
        try {
            var attempt = 0
            while (true) {
                attempt++
                try {
                    val have = if (part.exists()) part.length() else 0L
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15000; readTimeout = 30000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "hANDs-dB-updater")
                        if (have > 0) setRequestProperty("Range", "bytes=$have-")
                    }
                    val code = conn.responseCode
                    val resume = have > 0 && code == 206
                    if (code != 200 && code != 206) {
                        conn.disconnect()
                        if (attempt < 3) { Thread.sleep(1500); continue }
                        return "下载失败（HTTP $code），稍后再试"
                    }
                    val total = when {
                        size > 0 -> size
                        conn.contentLengthLong > 0 -> (if (resume) have else 0L) + conn.contentLengthLong
                        else -> -1L
                    }
                    var done = if (resume) have else 0L
                    conn.inputStream.use { ins ->
                        FileOutputStream(part, resume).use { out ->
                            val buf = ByteArray(128 * 1024)
                            var lastPct = -1
                            while (true) {
                                if (cancelRequested) return "已取消下载（已下部分保留，下次续传）"
                                val n = ins.read(buf); if (n < 0) break
                                out.write(buf, 0, n); done += n
                                val pct = if (total > 0) (done * 100 / total).toInt() else -1
                                if (pct != lastPct) {
                                    lastPct = pct; progressPct = pct
                                    progressText = if (total > 0)
                                        "下载中 $pct%（${done / 1048576} / ${total / 1048576} MB）"
                                    else "下载中 ${done / 1048576} MB"
                                    onProgress(pct, progressText)
                                }
                            }
                        }
                    }
                    conn.disconnect()
                    break
                } catch (e: Exception) {
                    if (cancelRequested) return "已取消下载（已下部分保留，下次续传）"
                    if (attempt >= 3) return "下载失败（${e.message ?: "网络"}），点重试可断点续传"
                    Thread.sleep(1500)
                }
            }
            if (size > 0 && part.length() != size)
                return "下载不完整（${part.length()} / $size 字节），点重试续传"
            if (sha256.isNotEmpty() && !sha256(part).equals(sha256, ignoreCase = true)) {
                part.delete()
                return "校验失败（SHA-256 不符），已删除坏包，请重新下载"
            }
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) { part.copyTo(dest, overwrite = true); part.delete() }
            progressPct = 100; progressText = "下载完成，校验通过"
            onProgress(100, progressText)
            return null
        } finally {
            downloading = false
        }
    }
}

/** Serves filesDir/updates 下的 apk to the system installer via a read grant. */
class ApkProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/vnd.android.package-archive"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val name = uri.lastPathSegment ?: return null
        if (name.contains("/") || name.contains("..") || !name.endsWith(".apk")) return null
        val f = File(File(context!!.filesDir, "updates"), name)
        if (!f.exists()) return null
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, p: Array<out String>?, s: String?,
                       a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
