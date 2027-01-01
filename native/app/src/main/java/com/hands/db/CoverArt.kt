package com.hands.db

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import org.json.JSONObject
import java.io.File

/**
 * 封面落盘与取回 —— 一首歌的封面必须跟音频一起留下来，不能只在搜索列表里见过一次。
 *
 * 存法：和 .lrc 一个待遇，放在音频旁边，叫 `<同名>.cover.jpg`。
 *   music/Set U Free - Guz.mp3
 *   music/Set U Free - Guz.lrc
 *   music/Set U Free - Guz.cover.jpg   ← 这个
 * 这样换设备/断网/重装后点历史直接载入，封面立刻还在，不用再问接口要一遍。
 *
 * 取回顺序（先本地后网络，省流量也省时间）：
 *   ① 旁边的 .cover.jpg
 *   ② 音频文件里自带的封面（mp3 的 APIC / flac 的 PICTURE / m4a 的 covr）
 *   ③ 搜索结果的 pic URL（各源直给的封面地址）
 *   ④ 源的兜底拼法（酷狗按 AlbumID 拼 imge.kugou.com）
 */
object CoverArt {
    private const val MIN_BYTES = 1024   // 小于 1KB 基本是 1x1 占位图或错误页

    fun sidecar(audio: File): File =
        File(audio.parentFile, audio.nameWithoutExtension + ".cover.jpg")

    fun saved(audio: File): File? = sidecar(audio).takeIf { it.exists() && it.length() > MIN_BYTES }

    fun decode(f: File?): Bitmap? =
        if (f == null) null else try { BitmapFactory.decodeFile(f.absolutePath) } catch (e: Exception) { null }

    private fun isImage(b: ByteArray): Boolean {
        if (b.size < 12) return false
        val jpg = (b[0].toInt() and 0xFF) == 0xFF && (b[1].toInt() and 0xFF) == 0xD8
        val png = (b[0].toInt() and 0xFF) == 0x89 && b[1] == 'P'.code.toByte()
        val gif = String(b, 0, 3, Charsets.ISO_8859_1) == "GIF"
        val webp = String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
                String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP"
        return jpg || png || gif || webp
    }

    /** 音频容器自带的封面；没有就 null（很多 CDN 直链其实带着完整 ID3 封面）。 */
    fun embedded(audio: File): ByteArray? = try {
        val r = MediaMetadataRetriever()
        r.setDataSource(audio.absolutePath)
        val b = try { r.embeddedPicture } finally { r.release() }
        b?.takeIf { it.size > MIN_BYTES }
    } catch (e: Exception) { null }

    /** 落盘。只写真图片，避免把 404 的 HTML 存成 cover.jpg。 */
    fun save(audio: File, bytes: ByteArray): Boolean = try {
        if (bytes.size <= MIN_BYTES || !isImage(bytes)) false
        else {
            val f = sidecar(audio)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeBytes(bytes)
            if (f.exists()) f.delete()
            tmp.renameTo(f) || tmp.copyTo(f, overwrite = true).let { tmp.delete(); true }
            true
        }
    } catch (e: Exception) { false }

    /** 各源封面兜底：搜索接口没给 pic 时按自家规律拼。 */
    fun fallbackUrl(t: MTrack?): String {
        if (t == null) return ""
        if (t.pic.startsWith("http")) return t.pic
        return when (t.src) {
            // 酷狗搜索给的是 http://imge.kugou.com/stdmusic/{size}/xxx.jpg 这种带占位的模板
            "kugou" -> if (t.extra.isNotBlank())
                "https://imge.kugou.com/stdmusic/400/${t.extra}.jpg" else ""
            // 网易云老搜索接口偶尔只给 0 号 picId，走 v3 detail 捞 picUrl（实测匿名可用）
            "netease" -> neteaseDetailPic(t.id)
            else -> ""
        }
    }

    private fun neteaseDetailPic(songId: String): String {
        if (songId.isBlank()) return ""
        val ck = MusicSources.neCookie
        val cookie = if (ck.isBlank()) "appver=2.0.2; os=pc" else "appver=2.0.2; os=pc; $ck"
        return try {
            JSONObject(
                mFetchText(
                    "https://music.163.com/api/v3/song/detail?c=%5B%7B%22id%22%3A$songId%7D%5D",
                    mapOf("User-Agent" to UA_DESKTOP, "Referer" to "https://music.163.com/",
                        "Cookie" to cookie),
                    timeout = 10000
                )
            ).optJSONArray("songs")?.optJSONObject(0)
                ?.optJSONObject("al")?.optString("picUrl").orEmpty().replace("http://", "https://")
        } catch (e: Exception) { "" }
    }

    private fun headersOf(ctx: Context, t: MTrack?): Map<String, String> = try {
        if (t == null) emptyMap()
        else MusicSources.all(ctx).firstOrNull { it.id == t.src }?.headers(t) ?: emptyMap()
    } catch (e: Exception) { emptyMap() }

    private fun download(url: String, headers: Map<String, String>): ByteArray? = try {
        if (!url.startsWith("http")) null
        else mFetchBytes(url, headers, timeout = 12000).takeIf { isImage(it) }
    } catch (e: Exception) { null }

    /**
     * 拿封面并顺手存盘。给「下载完成」和「载入歌曲」两处调用。
     * 网络失败不算错 —— 返回 null，UI 继续用原来的占位色，不影响出片。
     */
    fun ensure(ctx: Context, t: MTrack?, audio: File): Bitmap? {
        decode(saved(audio))?.let { return it }

        embedded(audio)?.let { b ->
            if (save(audio, b)) decode(saved(audio))?.let { return it }
            return BitmapFactory.decodeByteArray(b, 0, b.size)
        }

        val headers = headersOf(ctx, t)
        for (u in listOf(fallbackUrl(t), t?.pic.orEmpty())) {
            if (!u.startsWith("http")) continue
            val b = download(u, headers) ?: continue
            if (save(audio, b)) decode(saved(audio))?.let { return it }
            return BitmapFactory.decodeByteArray(b, 0, b.size)
        }
        return null
    }
}
