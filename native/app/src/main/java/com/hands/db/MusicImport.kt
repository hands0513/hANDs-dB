package com.hands.db

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 歌单导入 —— 移植 LenoMusic import + match_score：
 *   · 链接：网易云 / QQ 公开歌单（不登录、不收 cookie）
 *   · 文本：CSV / M3U / M3U8 / TXT（"歌名 - 歌手" 混排也能吃）
 *   · 批量搜索 → 打分分档 → 高分的直接进下载队列，低分留给用户手动挑
 */

data class ImportQuery(val title: String, val artist: String, val durationSec: Int = 0) {
    fun text(): String = if (artist.isBlank()) title else "$title $artist"
    val key: String get() = "$title|$artist"
}

data class ImportHit(val q: ImportQuery, var track: MTrack?, var score: Int, var note: String = "")

object MusicImport {

    // ==================== 解析 ====================

    fun parseText(raw: String): List<ImportQuery> {
        val out = ArrayList<ImportQuery>()
        for (lineRaw in raw.split("\n")) {
            val line = lineRaw.trim().trimEnd(',', '\r')
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("http")) continue
            var title = ""
            var artist = ""
            var dur = 0
            when {
                line.contains("\t") -> {
                    val p = line.split("\t")
                    title = p.getOrElse(0) { "" }.trim(); artist = p.getOrElse(1) { "" }.trim()
                }
                line.count { it == ',' } >= 1 -> {
                    val p = line.split(",").map { it.trim() }
                    title = p.getOrElse(0) { "" }; artist = p.getOrElse(1) { "" }
                    dur = p.getOrNull(2)?.filter { it.isDigit() }?.toIntOrNull() ?: 0
                }
                else -> {
                    // "A - B" / "A — B" / "A – B"：谁在前不猜，两边都留着，
                    // 打分时两种排列都试一遍（见 score()）
                    val m = Regex("^(.+?)\\s*[-—–/]\\s*(.+)$").find(line)
                    if (m != null) {
                        title = m.groupValues[1].trim(); artist = m.groupValues[2].trim()
                    } else title = line
                }
            }
            if (title.isBlank()) continue
            out.add(ImportQuery(title, artist, dur))
        }
        return out.distinctBy { it.key }
    }

    /** 只从歌单链接里扒 id。 */
    private fun playlistId(url: String): Pair<String, String>? {
        val netease = Regex("music\\.163\\.com/(?:#/)?(?:playlist|discover/toplist)(?:\\?|.*?[?&])id=(\\d+)").find(url)
            ?: Regex("163cn\\.tv/([A-Za-z0-9]+)").find(url)
        if (netease != null) return "netease" to netease.groupValues[1]
        val qq = Regex("y\\.qq\\.com/n/ryqq/playlist/(\\d+)").find(url)
            ?: Regex("y\\.qq\\.com.*?[?&]disstid=(\\d+)").find(url)
        if (qq != null) return "tencent" to qq.groupValues[1]
        // Spotify：歌单可以整表导入（音频仍然回自家源取，见 SpotifyApi 注释）
        SpotifyApi.playlistId(url)?.let { return "spotify" to it }
        SpotifyApi.albumId(url)?.let { return "spotify-album" to it }
        SpotifyApi.trackId(url)?.let { return "spotify-track" to it }
        return null
    }

    fun parsePlaylist(ctx: Context, url: String): List<ImportQuery> {
        val (src, id) = playlistId(url) ?: throw SourceError(
            "不认识的歌单链接（支持网易云 / QQ / Spotify 公开歌单）")
        if (src.startsWith("spotify")) {
            if (!SpotifyApi.configured(ctx)) throw SourceError(
                "Spotify 链接要先填 Client ID / Secret（搜索下载 →「Spotify…」）")
            val tracks = when (src) {
                "spotify-album" -> SpotifyApi.albumTracks(ctx, id, 100)
                "spotify-track" -> SpotifyApi.track(ctx, id)?.let { listOf(it) } ?: emptyList()
                else -> SpotifyApi.playlistTracks(ctx, id, 300)
            }
            if (tracks.isEmpty()) throw SourceError("这个 Spotify 链接里没读到曲目（可能是私密歌单）")
            // 只留元数据，音频回自家源取；ImportQuery 的 15 字段够用
            return tracks.map { ImportQuery(it.title, it.artist, it.durationSec) }
                .distinctBy { it.key }
        }
        val hs = mapOf("User-Agent" to UA_DESKTOP, "Referer" to if (src == "netease") "https://music.163.com/" else "https://y.qq.com/")
        val out = ArrayList<ImportQuery>()
        if (src == "netease") {
            val txt = mFetchText("https://music.163.com/api/v6/playlist/detail?id=$id&n=1000&s=0", hs, timeout = 20000)
            val tracks = org.json.JSONObject(txt).optJSONObject("playlist")?.optJSONArray("tracks")
                ?: return emptyList()
            for (i in 0 until tracks.length()) {
                val o = tracks.optJSONObject(i) ?: continue
                val ar = o.optJSONArray("ar")
                val names = (0 until (ar?.length() ?: 0)).mapNotNull { ar?.optJSONObject(it)?.optString("name") }
                out.add(ImportQuery(o.optString("name"), names.filter { it.isNotBlank() }.joinToString("/"),
                    (o.optLong("dt") / 1000).toInt()))
            }
        } else {
            val txt = mFetchText(
                "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg" +
                        "?type=1&json=1&utf8=1&onlysong=0&format=json&disstid=$id", hs, timeout = 20000)
            val list = org.json.JSONObject(txt).optJSONArray("cdlist")?.optJSONObject(0)?.optJSONArray("songlist")
                ?: return emptyList()
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val sg = o.optJSONArray("singer")
                val names = (0 until (sg?.length() ?: 0)).mapNotNull { sg?.optJSONObject(it)?.optString("name") }
                out.add(ImportQuery(o.optString("songname"), names.filter { it.isNotBlank() }.joinToString("/"),
                    o.optInt("interval", 0)))
            }
        }
        return out.distinctBy { it.key }
    }

    // ==================== 打分 ====================

    private val noise = Regex("\\(|（|\\[|【|feat|ft\\.|live|remix|伴奏|翻唱|instrumental|remaster",
        RegexOption.IGNORE_CASE)

    private fun norm(s: String): String {
        var t = s.lowercase()
        // 全角 → 半角
        t = t.map { c -> if (c.code in 0xFF01..0xFF5E) (c.code - 0xFEE0).toChar() else c }.joinToString("")
        t = t.replace(noise, " ")
        t = t.replace(Regex("[\\p{Punct}、·\\s]+"), "")
        return t
    }

    private fun titleScoreOf(a0: String, b0: String): Double {
        val a = norm(a0); val b = norm(b0)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return when {
            a == b -> 100.0
            a.contains(b) || b.contains(a) -> 82.0 + 10.0 * minOf(a.length, b.length) / maxOf(a.length, b.length)
            else -> overlap(a, b) * 74.0
        }
    }

    private fun artistScoreOf(a0: String, b0: String): Double {
        if (a0.isBlank() || b0.isBlank()) return -1.0
        val a = norm(a0); val b = norm(b0)
        if (a.isEmpty() || b.isEmpty()) return -1.0
        return if (a.contains(b) || b.contains(a)) 1.0 else overlap(a, b)
    }

    /**
     * 0..100，>85 视为可靠，60..85 需要人看一眼，<60 当作没找到。
     * "A - B" 到底哪边是歌名不猜：两种排列都算，取高的。
     */
    fun score(q: ImportQuery, t: MTrack): Int {
        fun one(title: String, artist: String): Double {
            var s = titleScoreOf(title, t.title) * 0.66
            val ar = artistScoreOf(artist, t.artist)
            s += if (ar < 0) 12.0 else ar * 34.0
            return s
        }
        var best = one(q.title, q.artist)
        if (q.artist.isNotBlank()) best = maxOf(best, one(q.artist, q.title))
        if (q.durationSec > 0 && t.durationSec > 0) {
            val d = kotlin.math.abs(q.durationSec - t.durationSec)
            if (d <= 3) best += 8.0 else if (d > 25) best -= 12.0
        }
        return best.toInt().coerceIn(0, 100)
    }

    private fun overlap(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val sa = a.toSet(); val sb = b.toSet()
        val inter = sa.intersect(sb).size
        return inter.toDouble() / maxOf(sa.size, sb.size)
    }

    // ==================== 批量匹配 ====================

    /**
     * 每首歌只在"够用"的源里搜：默认网易云优先（它直链能真下），
     * 命中 >= 85 就停，不再去别的源浪费请求。
     */
    fun resolve(
        ctx: Context,
        queries: List<ImportQuery>,
        onProgress: (done: Int, total: Int, hit: ImportHit) -> Unit
    ): List<ImportHit> {
        // 顺序＝尝试顺序：先能真下的源。命中 ≥85 就停，所以正常只打 1～2 个请求。
        // 以前只有网易云/QQ/自定义三家，Spotify 歌单里冷门曲命中率太低，补上后面几家兜底。
        val order = listOf("netease", "tencent", "remote", "migu", "kuwo", "kugou", "5sing", "bilibili", "audius")
        val providers = MusicSources.all(ctx)
            .sortedBy { p -> order.indexOf(p.id).let { if (it < 0) 99 else it } }
            .ifEmpty { MusicSources.all(ctx) }
        val hits = arrayOfNulls<ImportHit>(queries.size)
        val done = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(3)
        val total = queries.size
        for ((idx, q) in queries.withIndex()) {
            pool.execute {
                var best: MTrack? = null
                var bestScore = 0
                var note = ""
                for (p in providers) {
                    try {
                        val list = p.search(q.text(), 3)
                        for (t in list) {
                            val s = score(q, t)
                            if (s > bestScore) { bestScore = s; best = t }
                        }
                        if (bestScore >= 85) break
                    } catch (e: Exception) {
                        note = (e as? SourceError)?.message ?: (e.message ?: "源失败")
                    }
                }
                val h = ImportHit(q, best, bestScore, if (best == null) note.ifBlank { "没搜到" } else "")
                hits[idx] = h
                onProgress(done.incrementAndGet(), total, h)
            }
        }
        pool.shutdown()
        pool.awaitTermination(180, java.util.concurrent.TimeUnit.SECONDS)
        return hits.filterNotNull()
    }
}
