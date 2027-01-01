package com.hands.db

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 落盘与历史 —— 对应 LenoMusic 的 dl_settings / dl_history / name_template / library(dedupe)。
 * 目录与文件名模板都在设置里改，下载完写一条历史，重复下载先查历史，不重复占空间。
 */
data class DlHistoryEntry(
    val src: String, val id: String,
    val title: String, val artist: String, val album: String,
    val path: String, val bytes: Long, val hasLyric: Boolean, val time: Long
) {
    val key: String get() = "$src:$id"
}

object MusicStore {
    private const val PREFS = "music"

    fun root(ctx: Context): File {
        val ext = try { ctx.getExternalFilesDir(null) } catch (e: Exception) { null }
        val base = ext ?: ctx.filesDir
        return File(base, "music").apply { mkdirs() }
    }

    fun partDir(ctx: Context): File = File(root(ctx), ".parts").apply { mkdirs() }

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** "title"：歌名 - 歌手（默认）；"artist"：歌手 - 歌名。 */
    fun nameTemplate(ctx: Context): String = prefs(ctx).getString("nameTpl", "title") ?: "title"

    fun set_nameTemplate(ctx: Context, v: String) {
        prefs(ctx).edit().putString("nameTpl", v).apply()
    }

    /** true：按音源分目录（music/netease/…）；false：平铺在 music/。 */
    fun bySource(ctx: Context): Boolean = prefs(ctx).getBoolean("bySource", false)

    fun set_bySource(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("bySource", v).apply() }

    private fun sanitize(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.')
            .take(120)
            .ifBlank { "未命名" }

    fun fileName(track: MTrack, ext: String, template: String = "title"): String {
        val t = sanitize(track.title)
        val a = sanitize(track.artist.ifBlank { "未知歌手" })
        val stem = if (template == "artist") "$a - $t" else "$t - $a"
        return "${sanitize(stem)}.$ext"
    }

    fun finalFile(ctx: Context, track: MTrack, ext: String): File {
        val dir = if (bySource(ctx)) File(root(ctx), track.src).apply { mkdirs() } else root(ctx)
        return File(dir, fileName(track, ext, nameTemplate(ctx)))
    }

    // ==================== 历史 ====================

    private fun historyFile(ctx: Context) = File(root(ctx), ".history.json")

    fun history(ctx: Context): List<DlHistoryEntry> {
        val f = historyFile(ctx)
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                DlHistoryEntry(
                    src = o.optString("src"), id = o.optString("id"),
                    title = o.optString("title"), artist = o.optString("artist"),
                    album = o.optString("album"), path = o.optString("path"),
                    bytes = o.optLong("bytes"), hasLyric = o.optBoolean("lyric"),
                    time = o.optLong("time")
                )
            }
        } catch (e: Exception) { emptyList() }
    }

    fun addHistory(ctx: Context, track: MTrack, file: File, hasLyric: Boolean) {
        val rows = history(ctx).filterNot { it.key == track.key }.toMutableList()
        rows.add(
            DlHistoryEntry(
                track.src, track.id, track.title, track.artist, track.album,
                file.absolutePath, file.length(), hasLyric, System.currentTimeMillis()
            )
        )
        val arr = JSONArray()
        for (r in rows.takeLast(500)) {
            arr.put(JSONObject().apply {
                put("src", r.src); put("id", r.id)
                put("title", r.title); put("artist", r.artist); put("album", r.album)
                put("path", r.path); put("bytes", r.bytes); put("lyric", r.hasLyric)
                put("time", r.time)
            })
        }
        try { historyFile(ctx).writeText(arr.toString()) } catch (e: Exception) { }
    }

    /** 已下载过且文件还在 → 直接返回那个文件，点一下就能载入，不用重下。 */
    fun downloaded(ctx: Context, track: MTrack): File? {
        val row = history(ctx).lastOrNull { it.key == track.key } ?: return null
        val f = File(row.path)
        return if (f.exists() && f.length() > 32 * 1024) f else null
    }

    /** 按歌名+歌手找已下载音频：重启后重新生成同一首歌时把音频重新挂回播放器，
     *  否则只有歌词在动、没有声音（player/pcm 都是进程内状态，退出即丢）。 */
    fun findByTitleArtist(ctx: Context, title: String, artist: String): File? {
        fun norm(x: String) = x.lowercase().replace(Regex("[\\s\\p{Punct}]"), "")
        val nt = norm(title); if (nt.isEmpty()) return null
        val na = norm(artist)
        val rows = history(ctx).filter { norm(it.title) == nt }
        val row = rows.lastOrNull { na.isEmpty() || norm(it.artist) == na || norm(it.artist).contains(na) || na.contains(norm(it.artist)) }
            ?: rows.lastOrNull() ?: return null
        val f = File(row.path)
        return if (f.exists() && f.length() > 32 * 1024) f else null
    }

    fun removeHistory(ctx: Context, track: MTrack) {
        val rows = history(ctx).filterNot { it.key == track.key }
        val arr = JSONArray()
        for (r in rows) {
            arr.put(JSONObject().apply {
                put("src", r.src); put("id", r.id); put("title", r.title); put("artist", r.artist)
                put("album", r.album); put("path", r.path); put("bytes", r.bytes)
                put("lyric", r.hasLyric); put("time", r.time)
            })
        }
        try { historyFile(ctx).writeText(arr.toString()) } catch (e: Exception) { }
    }

    fun totalBytes(ctx: Context): Long = history(ctx).sumOf { it.bytes }
}
