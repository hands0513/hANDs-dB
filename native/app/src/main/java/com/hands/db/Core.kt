package com.hands.db

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.io.File
import java.io.FileOutputStream

// Word-by-word timing model (idea borrowed from Kirakara/MiliKara data models):
// each cue carries per-word start times; when only line timing exists, words are
// interpolated across the cue span so karaoke fill can render progressively.
data class Word(val text: String, val start: Double, val end: Double)
data class Cue(var t: Double, val en: String, var zh: String = "", var words: List<Word> = emptyList())
data class Song(var title: String = "", var artist: String = "", var coverUrl: String = "",
                var cover: Bitmap? = null, var album: String = "", var duration: Double = 0.0, var cues: MutableList<Cue> = mutableListOf())

fun httpText(url: String, timeout: Int = 15000): String {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = timeout; c.readTimeout = timeout
    c.setRequestProperty("User-Agent", "Mozilla/5.0 hANDs-dB")
    return c.inputStream.bufferedReader().readText()
}
fun httpJson(url: String): Any {
    val t = httpText(url).trim()
    return if (t.startsWith("[")) JSONArray(t) else JSONObject(t)
}
fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
fun loadBitmap(url: String): Bitmap? = try {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 15000; c.readTimeout = 15000
    c.setRequestProperty("User-Agent", "Mozilla/5.0")
    // Full-resolution decode, no inSampleSize downsampling (foreground cover stays sharp).
    BitmapFactory.decodeStream(c.inputStream, null, BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false
    })
} catch (e: Exception) { null }

/** Cover URL candidates, highest resolution first. Foreground cover is drawn
 *  sharp (no gloss/blur overlay), so fetch the largest source available:
 *  NetEase up to 2000px, QQ up to 1200px, Apple up to 3000px, Spotify 640px
 *  (its max), YouTube maxres. Falls back down the list on 404/small images. */
fun hiResCoverUrls(url: String): List<String> {
    val out = mutableListOf<String>()
    when {
        url.contains("music.126.net") -> {
            val base = url.substringBefore("?")
            out += "$base?param=2000y2000"; out += "$base?param=1200y1200"; out += "$base?param=800y800"
        }
        url.contains("y.qq.com") || url.contains("gtimg.cn") || url.contains("qqmusic") -> {
            out += url.replace(Regex("R\\d+x\\d+"), "R1200x1200")
            out += url.replace(Regex("R\\d+x\\d+"), "R800x800")
        }
        url.contains("i.scdn.co") -> {
            out += url.replace("ab67616d00004851", "ab67616d0000b273")
                .replace("ab67616d00001e02", "ab67616d0000b273")
                .replace("ab67616d0000e02e", "ab67616d0000b273")
        }
        url.contains("mzstatic.com") -> {
            out += url.replace(Regex("\\d+x\\d+bb"), "3000x3000bb")
            out += url.replace(Regex("\\d+x\\d+bb"), "1200x1200bb")
            out += url.replace(Regex("\\d+x\\d+bb"), "800x800bb")
        }
        url.contains("ytimg.com") -> {
            out += url.replace("hqdefault", "maxresdefault")
                .replace("mqdefault", "maxresdefault").replace("sddefault", "maxresdefault")
        }
    }
    out += url
    return out.distinct()
}
fun loadCover(url: String): Bitmap? {
    var best: Bitmap? = null
    for (u in hiResCoverUrls(url)) {
        val bmp = loadBitmap(u) ?: continue
        if (best == null || bmp.width > best.width) best = bmp
        if (bmp.width >= 1000) break // sharp enough for 2K large-cover layout
    }
    return best
}

private val han = Regex("[\\u4e00-\\u9fff]")
fun splitTrans(txt0: String): Pair<String, String> {
    val txt = txt0.trim()
    val m = Regex("^(.*?)\\s*[（(]([^（）()]{1,160})[）)]\\s*$").find(txt)
    if (m != null) {
        val a = m.groupValues[1].trim(); val b = m.groupValues[2].trim()
        if (a.isNotEmpty() && han.containsMatchIn(b) && !mostlyHan(a)) return a to b
    }
    val m2 = Regex("^(.*?)\\s+/\\s+(.+)$").find(txt)
    if (m2 != null && han.containsMatchIn(m2.groupValues[2]) && !mostlyHan(m2.groupValues[1]))
        return m2.groupValues[1].trim() to m2.groupValues[2].trim()
    return txt to ""
}
fun mostlyHan(s: String): Boolean {
    val h = han.findAll(s).count()
    val o = Regex("[A-Za-z\\u3040-\\u30ff\\uac00-\\ud7af]").findAll(s).count()
    return h > 0 && h >= o
}

fun parseLRC(text: String): MutableList<Cue> {
    val out = mutableListOf<Cue>()
    val re = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\]")
    for (line in text.split(Regex("\\r?\\n"))) {
        val times = re.findAll(line).map { it.groupValues[1].toInt() * 60 + it.groupValues[2].toDouble() }.toList()
        val txt = line.replace(Regex("\\[[^\\]]*\\]"), "").trim()
        if (times.isEmpty() || txt.isEmpty()) continue
        if (Regex("^(作词|作曲|编曲|制作人|混音|母带|录音|出品|发行|翻译|词|曲)\\s*[:：]").containsMatchIn(txt) && times[0] < 20) continue
        if (txt.contains("纯音乐")) continue
        val (en, zh) = splitTrans(txt)
        times.forEach { out.add(Cue(it, en, zh)) }
    }
    out.sortBy { it.t }
    val merged = mutableListOf<Cue>()
    for (c in out) {
        val last = merged.lastOrNull()
        if (last != null && kotlin.math.abs(c.t - last.t) <= 0.05) {
            if (c.en == last.en) { if (last.zh.isEmpty()) last.zh = c.zh; continue }
            if (han.containsMatchIn(c.en) && !han.containsMatchIn(last.en) && last.zh.isEmpty()) { last.zh = c.en; continue }
            if (han.containsMatchIn(last.en) && !han.containsMatchIn(c.en) && c.zh.isEmpty()) { c.zh = last.en; merged[merged.size - 1] = c; continue }
        }
        merged.add(c)
    }
    buildWords(merged)
    return merged
}

// Interpolate word timings inside each cue span (karaoke fill).
fun buildWords(cues: List<Cue>, preserve: Boolean = false) {
    for (i in cues.indices) {
        val c = cues[i]
        if (preserve && c.words.isNotEmpty()) continue // keep Whisper word timestamps
        val end = if (i + 1 < cues.size) cues[i + 1].t else c.t + 4.0
        val parts = if (mostlyHan(c.en)) c.en.map { it.toString() }
                    else c.en.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) { c.words = emptyList(); continue }
        val span = (end - c.t).coerceIn(0.3, 12.0)
        val total = parts.sumOf { it.length.coerceAtLeast(1) }.toDouble()
        var acc = c.t
        c.words = parts.map { p ->
            val d = span * p.length.coerceAtLeast(1) / total
            Word(p, acc, acc + d).also { acc += d }
        }
    }
}

const val METING = "https://api.injahow.cn/meting/"
fun meting(server: String, type: String, id: String) = "$METING?server=$server&type=$type&id=${enc(id)}"

fun fetchSong(inputRaw: String): Song {
    val input = inputRaw.trim()
    val song = Song()
    val neteaseId = Regex("(?:music\\.163\\.com|163cn\\.tv|y\\.music\\.163\\.com)[^\\s]*?[?&/]?(?:song\\?id=|id=)?(\\d{5,})").find(input)?.groupValues?.get(1)
        ?: if (input.contains("163")) Regex("id=(\\d+)").find(input)?.groupValues?.get(1) else null
    val qqMid = Regex("y\\.qq\\.com[^\\s]*?songDetail/([A-Za-z0-9]+)").find(input)?.groupValues?.get(1)
        ?: Regex("qq\\.com[^\\s]*?[?&]songmid=([A-Za-z0-9]+)").find(input)?.groupValues?.get(1)
    when {
        neteaseId != null -> fillMeting(song, "netease", neteaseId)
        qqMid != null -> fillMeting(song, "tencent", qqMid)
        input.contains("open.spotify.com") -> {
            val o = httpJson("https://open.spotify.com/oembed?url=${enc(input)}") as JSONObject
            val title = o.optString("title")
            val parts = title.split(" - ")
            song.title = parts.getOrNull(0)?.trim() ?: title
            song.artist = parts.getOrNull(1)?.trim() ?: ""
            song.coverUrl = o.optString("thumbnail_url")
            fillLrclib(song); fillItunes(song, "${song.title} ${song.artist}")
        }
        input.contains("music.apple.com") -> {
            val id = Regex("[?&]i=(\\d+)").find(input)?.groupValues?.get(1)
                ?: Regex("/(\\d+)(?:\\?|$)").find(input)?.groupValues?.get(1)
            if (id != null) {
                val r = (httpJson("https://itunes.apple.com/lookup?id=$id&country=US") as JSONObject)
                    .optJSONArray("results")?.optJSONObject(0)
                if (r != null) {
                    song.title = r.optString("trackName"); song.artist = r.optString("artistName")
                    song.coverUrl = r.optString("artworkUrl100").replace("100x100", "3000x3000")
                    song.duration = r.optLong("trackTimeMillis") / 1000.0
                }
            }
            fillLrclib(song)
        }
        input.contains("youtube.com") || input.contains("youtu.be") -> {
            val o = httpJson("https://www.youtube.com/oembed?format=json&url=${enc(input)}") as JSONObject
            song.title = o.optString("title"); song.artist = o.optString("author_name")
            song.coverUrl = o.optString("thumbnail_url")
            fillLrclib(song)
        }
        else -> { // search by "title artist"
            fillItunes(song, input)
            if (song.title.isEmpty()) song.title = input
            fillLrclib(song)
        }
    }
    if (song.coverUrl.isNotEmpty()) song.cover = loadCover(song.coverUrl)
    if (song.cues.any { it.zh.isEmpty() && !mostlyHan(it.en) }) translateCues(song.cues)
    return song
}

fun fillMeting(song: Song, server: String, id: String) {
    val list = httpJson(meting(server, "song", id)) as? JSONArray
    val info = list?.optJSONObject(0)
    if (info != null) {
        song.title = info.optString("name").ifEmpty { info.optString("title") }
        song.artist = info.optString("artist")
        song.coverUrl = info.optString("pic")
        // NOTE: info may contain an audio url field; deliberately never read/used.
    }
    if (song.coverUrl.isEmpty()) song.coverUrl = meting(server, "pic", id)
    try { song.cues = parseLRC(httpText(info?.optString("lrc")?.ifEmpty { null } ?: meting(server, "lrc", id))) }
    catch (e: Exception) { }
    if (song.cues.isEmpty()) fillLrclib(song)
}

fun fillLrclib(song: Song) {
    if (song.title.isEmpty()) return
    try {
        val arr = httpJson("https://lrclib.net/api/search?track_name=${enc(song.title)}" +
            if (song.artist.isNotEmpty()) "&artist_name=${enc(song.artist)}" else "") as? JSONArray ?: return
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val synced = r.optString("syncedLyrics")
            if (synced.isNotEmpty()) {
                song.cues = parseLRC(synced)
                if (song.duration == 0.0) song.duration = r.optDouble("duration", 0.0)
                return
            }
        }
        val r0 = arr.optJSONObject(0)
        val plain = r0?.optString("plainLyrics") ?: ""
        if (plain.isNotEmpty()) {
            val lines = plain.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }
            val dur = if (song.duration > 0) song.duration else 240.0
            val step = maxOf(2.0, (dur - 15) / maxOf(1, lines.size))
            song.cues = lines.mapIndexed { i, s -> val (en, zh) = splitTrans(s); Cue(5 + i * step, en, zh) }.toMutableList()
            buildWords(song.cues)
        }
    } catch (e: Exception) { }
}

fun fillItunes(song: Song, term: String) {
    try {
        val r = (httpJson("https://itunes.apple.com/search?term=${enc(term)}&entity=song&limit=5") as JSONObject)
            .optJSONArray("results")?.optJSONObject(0) ?: return
        if (song.title.isEmpty()) song.title = r.optString("trackName")
        if (song.artist.isEmpty()) song.artist = r.optString("artistName")
        if (song.coverUrl.isEmpty()) song.coverUrl = r.optString("artworkUrl100").replace("100x100", "3000x3000")
        if (song.duration == 0.0) song.duration = r.optLong("trackTimeMillis") / 1000.0
    } catch (e: Exception) { }
}

fun translateCues(cues: MutableList<Cue>) {
    val need = cues.filter { it.zh.isEmpty() && !mostlyHan(it.en) }
    if (need.isEmpty()) return
    try {
        val joined = need.joinToString("\n") { it.en }
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-CN&dt=t&q=${enc(joined)}"
        val arr = httpJson(url) as JSONArray
        val sb = StringBuilder()
        val segs = arr.optJSONArray(0)
        if (segs != null) for (i in 0 until segs.length()) sb.append(segs.optJSONArray(i)?.optString(0) ?: "")
        val lines = sb.toString().split("\n")
        if (lines.size == need.size) need.forEachIndexed { i, c -> c.zh = lines[i].trim() }
    } catch (e: Exception) { /* translation optional */ }
}

// ---- parity additions ----
fun transCoverage(song: Song): String {
    if (song.cues.isEmpty()) return "无歌词"
    val need = song.cues.count { !mostlyHan(it.en) }
    val have = song.cues.count { it.zh.isNotEmpty() }
    return "翻译覆盖 $have/${song.cues.size} 行" + if (need > 0) "（外语行 $need）" else ""
}

fun parseSRT(text: String): MutableList<Cue> {
    val out = mutableListOf<Cue>()
    val re = Regex("(\\d+):(\\d+):(\\d+)[,.](\\d+)\\s*-->")
    val blocks = text.split(Regex("\\r?\\n\\s*\\r?\\n"))
    for (b in blocks) {
        val m = re.find(b) ?: continue
        val t = m.groupValues[1].toInt() * 3600 + m.groupValues[2].toInt() * 60 +
            m.groupValues[3].toInt() + m.groupValues[4].padEnd(3, '0').take(3).toInt() / 1000.0
        val lines = b.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.all { c -> c.isDigit() } && !it.contains("-->") }
        if (lines.isEmpty()) continue
        val (en, zh0) = splitTrans(lines[0])
        out.add(Cue(t, en, if (lines.size > 1) lines[1] else zh0))
    }
    out.sortBy { it.t }; buildWords(out); return out
}

fun parsePlainLyrics(text: String, duration: Double): MutableList<Cue> {
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val dur = if (duration > 0) duration else 240.0
    val step = maxOf(2.0, (dur - 15) / maxOf(1, lines.size))
    val out = lines.mapIndexed { i, s -> val (en, zh) = splitTrans(s); Cue(5 + i * step, en, zh) }.toMutableList()
    buildWords(out); return out
}

fun importLyrics(text: String, duration: Double): MutableList<Cue> = when {
    text.contains("-->") -> parseSRT(text)
    Regex("\\[\\d+:\\d+").containsMatchIn(text) -> parseLRC(text)
    else -> parsePlainLyrics(text, duration)
}

// merge imported translation by nearest timestamp (<=1.5s) else by line order
fun mergeTranslation(cues: MutableList<Cue>, imported: List<Cue>): Int {
    var n = 0
    for (imp in imported) {
        val txt = imp.zh.ifEmpty { imp.en }
        if (txt.isEmpty()) continue
        val near = cues.minByOrNull { kotlin.math.abs(it.t - imp.t) }
        if (near != null && kotlin.math.abs(near.t - imp.t) <= 1.5) { near.zh = txt; n++ }
    }
    if (n == 0 && imported.isNotEmpty()) {
        cues.forEachIndexed { i, c -> imported.getOrNull(i)?.let { c.zh = it.zh.ifEmpty { it.en }; n++ } }
    }
    return n
}

private fun fmtT(t: Double, srt: Boolean): String {
    val ms = (t * 1000).toLong().coerceAtLeast(0)
    val h = ms / 3600000; val m = ms % 3600000 / 60000; val s = ms % 60000 / 1000; val milli = ms % 1000
    return if (srt) "%02d:%02d:%02d,%03d".format(h, m, s, milli)
    else "%02d:%02d.%02d".format(h * 60 + m, s, milli / 10)
}
fun exportSRT(cues: List<Cue>, offset: Double): String {
    val sb = StringBuilder()
    cues.forEachIndexed { i, c ->
        val end = cues.getOrNull(i + 1)?.t ?: c.t + 4
        sb.append("${i + 1}\n${fmtT(c.t + offset, true)} --> ${fmtT(end + offset, true)}\n${c.en}\n")
        if (c.zh.isNotEmpty()) sb.append("${c.zh}\n")
        sb.append("\n")
    }
    return sb.toString()
}
fun exportLRC(cues: List<Cue>, offset: Double): String =
    cues.joinToString("\n") { c ->
        "[${fmtT(c.t + offset, false)}]${c.en}" + if (c.zh.isNotEmpty()) " (${c.zh})" else ""
    }

// Pollinations free AI: copy (concise title/intro/tags format) + cover background (no text in image)
fun pollinationsCopy(song: Song): String {
    // Sample lyric lines across the song (with translation when present) so the
    // hook/intro fit the actual lyric story instead of generic praise.
    val cues = song.cues.filter { it.en.isNotBlank() }
    val sample = if (cues.size <= 8) cues else (0 until 8).map { cues[it * cues.size / 8] }
    val lyrics = sample.joinToString(" / ") { c ->
        if (c.zh.isNotBlank()) "${c.en}（${c.zh}）" else c.en
    }.take(900)
    val prompt = """
        为一首歌写音乐分享文案，只输出下面这个格式，不要解释、不要多个标题、不要「简介：」「标签：」这类标签词：
        「一句贴合歌词意象的钩子」| 歌手名《歌名》

        第一段：一到两句，曲风 + 一点点歌手背景，像人说话。
        第二段：一到两句，歌词在讲什么、听感如何，落到一句具体歌词意象上。

        #曲风 #歌手名 #宝藏歌曲 #小众音乐 #深夜歌单

        格式示例（只学格式和语气，内容换成这首歌的）：
        「银线从你眼里落下来，别跑」| ANOTR《Silver Lines》

        荷兰双人组 ANOTR 做的是带迪斯科和 funk 味的 house，贝斯线一弹一弹的，Emily Warren 的人声飘在上面，又甜又有点想哭。

        歌词讲一段已经结束、却还舍不得放手的关系，眼泪成了 silver lines。副歌一直求对方别跑，舞池里听着，越跳越难过。

        #House #ANOTR #EmilyWarren #电子音乐 #宝藏歌曲 #迪斯科

        要求：标题只给一个，钩子诗意但像人话、贴曲风和歌词；简介两段加起来中不溜，不要营销腔，不要「神仙」「绝绝子」「天花板」；歌手背景不确定的不要编，只写曲风和歌词；标签一行 5 到 6 个。
        歌曲：《${song.title}》 歌手：${song.artist} 专辑：${song.album.ifBlank { "未知" }}
        歌词节选：$lyrics
    """.trimIndent()
    val raw = httpText("https://text.pollinations.ai/${enc(prompt)}?model=openai", 30000)
    // Light cleanup only: drop code fences / label prefixes the model may add.
    return raw.lines().map { line ->
        line.trim().removePrefix("```").removePrefix("简介：").removePrefix("简介:")
            .removePrefix("标签：").removePrefix("标签:").trim()
    }.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
}
fun pollinationsBg(song: Song): Bitmap? {
    val prompt = "minimal liquid glass abstract background, gaussian blur soft color halos, " +
        "pure black base with rose pink and deep indigo glow, translucent glass, generous negative space, " +
        "song mood: ${song.title} ${song.artist}, no text, no letters, no watermark, no people, no clutter, no collage"
    return loadBitmap("https://image.pollinations.ai/prompt/${enc(prompt)}?width=1280&height=800&nologo=true&seed=${(Math.random() * 99999).toInt()}")
}

/** AI剪辑: analyze lyric mood per section (Pollinations text), generate one
 *  image per section (Pollinations image), cache on disk by song+section.
 *  Any failure yields fewer/no images; renderer falls back to cover melt. */
fun pollinationsAiEditImages(song: Song, cacheDir: File?,
                             onProgress: (String) -> Unit = {}): List<Bitmap> {
    val sections = 4
    val cues = song.cues.filter { it.en.isNotBlank() }
    fun sectionLyric(i: Int): String {
        if (cues.isEmpty()) return song.title
        val from = cues.size * i / sections; val to = maxOf(from + 1, cues.size * (i + 1) / sections)
        return cues.subList(from, minOf(to, cues.size)).take(4)
            .joinToString(" / ") { if (it.zh.isNotBlank()) "${it.en}（${it.zh}）" else it.en }.take(320)
    }
    val keyBase = (song.title + "|" + song.artist).hashCode().toUInt().toString(16)
    val dir = cacheDir?.let { File(it, "ai-edit").apply { mkdirs() } }
    // Return fully cached set without any network call.
    val cached = (0 until sections).map { i ->
        dir?.let { File(it, "$keyBase-$i.jpg") }?.takeIf { it.exists() && it.length() > 4096 }
            ?.let { BitmapFactory.decodeFile(it.absolutePath) }
    }
    if (cached.all { it != null }) return cached.filterNotNull()
    onProgress("AI 分析歌词情绪…")
    val prompts: List<String> = try {
        val ask = "Song: ${song.title} by ${song.artist}. Four lyric sections:\n" +
            (0 until sections).joinToString("\n") { "${it + 1}. ${sectionLyric(it)}" } +
            "\nWrite exactly 4 lines, one English image prompt per section: cinematic scene, mood, " +
            "lighting, color palette matching the lyric emotion. No text, no letters, no faces close-up, " +
            "no watermark. Output only the 4 lines."
        httpText("https://text.pollinations.ai/${enc(ask)}?model=openai", 30000)
            .lines().map { it.trim().replace(Regex("^\\d+[.、)]\\s*"), "") }
            .filter { it.length > 12 }.take(sections)
    } catch (e: Exception) { emptyList() }
    val out = mutableListOf<Bitmap>()
    for (i in 0 until sections) {
        val hit = cached[i]
        if (hit != null) { out.add(hit); continue }
        onProgress("AI 生成段落图片 ${i + 1}/$sections…")
        val prompt = (prompts.getOrNull(i)
            ?: "cinematic music video still, emotional scene inspired by: ${sectionLyric(i)}") +
            ", wide 16:9 composition, soft light, no text, no watermark, no close-up faces"
        val seed = (keyBase.hashCode() + i * 7919) and 0x7fffffff
        val bmp = loadBitmap("https://image.pollinations.ai/prompt/${enc(prompt)}" +
            "?width=1280&height=720&nologo=true&seed=$seed")
        if (bmp != null) {
            out.add(bmp)
            try {
                dir?.let { FileOutputStream(File(it, "$keyBase-$i.jpg")).use { os ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, os) } }
            } catch (e: Exception) { }
        }
    }
    return out
}

// Draft file JSON (audio excluded, cover by URL)
fun draftToJson(song: Song, st: Style, res: Int, fps: Int, offset: Float, palName: String): String {
    val o = JSONObject()
    o.put("title", song.title); o.put("album", song.album); o.put("artist", song.artist); o.put("coverUrl", song.coverUrl)
    o.put("duration", song.duration); o.put("res", res); o.put("fps", fps); o.put("offset", offset.toDouble())
    o.put("palette", palName)
    o.put("style", JSONObject().apply {
        put("showTrans", st.showTrans); put("showSpectrum", st.showSpectrum); put("showTonearm", st.showTonearm)
        put("liquefy", st.liquefy); put("grain", st.grain); put("watermark", st.watermark); put("hook", st.hook)
        put("blur", st.blur.toDouble()); put("darken", st.darken.toDouble()); put("fontScale", st.fontScale.toDouble())
        put("vertical", st.vertical); put("layout", st.layout); put("serif", st.serif); put("align", st.align)
        put("transFirst", st.transFirst); put("aspect", st.aspect); put("karaoke", st.karaoke)
        put("template", st.template); put("fontFamily", st.fontFamily)
    })
    val arr = JSONArray()
    for (c in song.cues) arr.put(JSONObject().apply { put("t", c.t); put("en", c.en); put("zh", c.zh) })
    o.put("cues", arr)
    return o.toString(2)
}
data class Draft(val song: Song, val style: Style, val res: Int, val fps: Int, val offset: Float, val palette: String)
fun draftFromJson(text: String): Draft {
    val o = JSONObject(text)
    val song = Song(o.optString("title"), o.optString("artist"), o.optString("coverUrl"),
        null, o.optString("album"), o.optDouble("duration", 0.0), mutableListOf())
    val arr = o.optJSONArray("cues")
    if (arr != null) for (i in 0 until arr.length()) {
        val c = arr.optJSONObject(i) ?: continue
        song.cues.add(Cue(c.optDouble("t"), c.optString("en"), c.optString("zh")))
    }
    buildWords(song.cues)
    if (song.coverUrl.isNotEmpty()) song.cover = loadCover(song.coverUrl)
    val s = o.optJSONObject("style") ?: JSONObject()
    val st = Style(
        showTrans = s.optBoolean("showTrans", true), showSpectrum = s.optBoolean("showSpectrum", true),
        showTonearm = s.optBoolean("showTonearm", false), liquefy = s.optBoolean("liquefy", false),
        grain = s.optBoolean("grain", false), watermark = s.optString("watermark", "@hANDs_dB"),
        hook = s.optString("hook", ""), blur = s.optDouble("blur", 55.0).toFloat(),
        darken = s.optDouble("darken", 0.45).toFloat(), fontScale = s.optDouble("fontScale", 1.0).toFloat(),
        vertical = s.optBoolean("vertical", false), layout = s.optInt("layout", 0),
        serif = s.optBoolean("serif", false), align = s.optInt("align", 0),
        transFirst = s.optBoolean("transFirst", false), aspect = s.optInt("aspect", 0),
        karaoke = s.optBoolean("karaoke", true), template = s.optInt("template", 0),
        fontFamily = s.optInt("fontFamily", 0))
    return Draft(song, st, o.optInt("res", 1440), o.optInt("fps", 60),
        o.optDouble("offset", 0.0).toFloat(), o.optString("palette", "黑玫红"))
}

// ---- Playlist import (public links only, no login/cookie) ----
data class PlaylistTrack(val title: String, val artist: String, val coverUrl: String = "", val duration: Double = 0.0)
fun isPlaylistLink(input: String): Boolean =
    input.contains("playlist") || input.contains("dissid") || input.contains("/playlist/")
fun fetchPlaylist(inputRaw: String): Pair<String, List<PlaylistTrack>> {
    val input = inputRaw.trim()
    val tracks = mutableListOf<PlaylistTrack>()
    var name = "歌单"
    when {
        input.contains("163.com") || input.contains("163cn.tv") -> {
            val id = Regex("(?:playlist\\?id=|playlist/|id=)(\\d{5,})").find(input)?.groupValues?.get(1)
                ?: throw Exception("没识别到网易云歌单 ID")
            val arr = httpJson(meting("netease", "playlist", id)) as? JSONArray
                ?: throw Exception("歌单为空或不公开")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("name").ifEmpty { o.optString("title") }
                if (t.isNotEmpty()) tracks.add(PlaylistTrack(t, o.optString("artist"), o.optString("pic"), o.optDouble("duration", 0.0)))
                // audio url field deliberately never read
            }
        }
        input.contains("qq.com") -> {
            val id = Regex("(?:dissid=|playlist/|id=)(\\d{5,})").find(input)?.groupValues?.get(1)
                ?: throw Exception("没识别到 QQ 歌单 ID")
            val arr = httpJson(meting("tencent", "playlist", id)) as? JSONArray
                ?: throw Exception("歌单为空或不公开")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("name").ifEmpty { o.optString("title") }
                if (t.isNotEmpty()) tracks.add(PlaylistTrack(t, o.optString("artist"), o.optString("pic"), o.optDouble("duration", 0.0)))
            }
        }
        input.contains("open.spotify.com") -> {
            val id = Regex("playlist/([A-Za-z0-9]+)").find(input)?.groupValues?.get(1)
                ?: throw Exception("没识别到 Spotify 歌单 ID")
            try {
                val o = httpJson("https://open.spotify.com/oembed?url=${enc(input)}") as JSONObject
                name = o.optString("title").ifEmpty { name }
            } catch (e: Exception) { }
            // Public embed page carries track titles without login (best effort).
            val html = httpText("https://open.spotify.com/embed/playlist/$id")
            val seen = HashSet<String>()
            for (m in Regex("\"title\":\"([^\"]{1,120})\",\"subtitle\":\"([^\"]{0,120})\"").findAll(html)) {
                val t = m.groupValues[1].replace("\\u0026", "&")
                val a = m.groupValues[2].replace("\\u0026", "&")
                if (t != name && seen.add(t + "|" + a)) tracks.add(PlaylistTrack(t, a))
                if (tracks.size >= 100) break
            }
            if (tracks.isEmpty()) throw Exception("Spotify 公开页没读到曲目，换网易云/QQ 歌单试试")
        }
        else -> throw Exception("只支持网易云 / QQ / Spotify 公开歌单链接")
    }
    if (tracks.isEmpty()) throw Exception("歌单为空或不公开")
    return name to tracks.take(100)
}
