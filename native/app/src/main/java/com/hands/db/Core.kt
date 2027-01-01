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
                var cover: Bitmap? = null, var album: String = "", var duration: Double = 0.0, var cues: MutableList<Cue> = mutableListOf(),
                // Same-title different-artist LRCLIB records (ALL of them,
                // deduped by artist) for the secondary scroll menu; empty or
                // single => no entry row. sameNameKey = picked artist key.
                var sameNameCandidates: List<SameNameCandidate> = emptyList(),
                var sameNameKey: String = "")

/** One same-name singer candidate: best LRCLIB record for that artist. */
data class SameNameCandidate(val artist: String, val album: String, val duration: Double,
                             val syncedLyrics: String, val plainLyrics: String) {
    val synced: Boolean get() = syncedLyrics.isNotEmpty()
}
fun normNameKey(s: String): String =
    s.lowercase().replace(Regex("[\\s\\-_·・'’‘()（）\\[\\].,!?，。！？&/]"), "")

/** ALL same-name singers: dedupe by normalized artist (best record per
 *  artist: synced first, then duration closeness), never capped.
 *  Order: exact preferred artist, then synced, then original order. */
fun dedupeSameNameCandidates(records: List<SameNameCandidate>,
                             preferredArtist: String = "",
                             refDuration: Double = 0.0): List<SameNameCandidate> {
    val best = LinkedHashMap<String, SameNameCandidate>()
    val firstIdx = HashMap<String, Int>()
    fun score(c: SameNameCandidate): Double {
        var sc = if (c.synced) 0.0 else 100000.0
        sc += when {
            refDuration > 0 && c.duration > 0 -> kotlin.math.abs(c.duration - refDuration)
            c.duration <= 0 -> 1000.0
            else -> 0.0
        }
        return sc
    }
    records.forEachIndexed { i, c ->
        if (c.artist.isBlank() || (!c.synced && c.plainLyrics.isBlank())) return@forEachIndexed
        val k = normNameKey(c.artist); if (k.isEmpty()) return@forEachIndexed
        if (k !in best) { best[k] = c; firstIdx[k] = i }
        else if (score(c) < score(best[k]!!)) best[k] = c
    }
    val pref = normNameKey(preferredArtist)
    return best.entries.sortedWith(compareBy(
        { if (pref.isNotEmpty() && it.key == pref) 0 else 1 },
        { if (it.value.synced) 0 else 1 },
        { firstIdx[it.key] ?: Int.MAX_VALUE }
    )).map { it.value }
}

fun cuesFromSameName(c: SameNameCandidate, fallbackDuration: Double = 0.0): MutableList<Cue> {
    if (c.synced) return parseLRC(c.syncedLyrics)
    val lines = c.plainLyrics.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }
    val dur = when { c.duration > 0 -> c.duration; fallbackDuration > 0 -> fallbackDuration; else -> 240.0 }
    val step = maxOf(2.0, (dur - 15) / maxOf(1, lines.size))
    val out = lines.mapIndexed { i, line ->
        val (en, zh) = splitTrans(line); Cue(5 + i * step, en, zh)
    }.toMutableList()
    buildWords(out)
    return out
}

/** Switch the song to another same-name singer in place: artist / album /
 *  duration / lyrics follow the pick; cover and title stay (they came from
 *  the link). Caller re-translates and refreshes the preview in place. */
fun applySameNameCandidate(song: Song, c: SameNameCandidate) {
    song.artist = c.artist
    song.album = c.album
    if (c.duration > 0) song.duration = c.duration
    song.cues = cuesFromSameName(c, song.duration)
    song.sameNameKey = normNameKey(c.artist)
}

fun httpText(url: String, timeout: Int = 15000): String {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = timeout; c.readTimeout = timeout
    c.setRequestProperty("User-Agent", "Mozilla/5.0 hANDs-dB")
    return c.inputStream.bufferedReader().readText()
}
/** Fetch bypassing caches; throws on non-200 instead of returning an error page. */
fun httpTextNoCache(url: String, timeout: Int = 8000): String {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = timeout; c.readTimeout = timeout
    c.useCaches = false
    c.setRequestProperty("User-Agent", "Mozilla/5.0 hANDs-dB")
    c.setRequestProperty("Cache-Control", "no-cache")
    c.setRequestProperty("Pragma", "no-cache")
    if (c.responseCode !in 200..299) throw java.io.IOException("HTTP " + c.responseCode)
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
            song.artist = parts.drop(1).joinToString(" - ").trim()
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
            val rawTitle = o.optString("title")
                .replace(Regex("\\s*[\\(\\[【].*?(official|video|audio|lyric|mv|hd|4k|remaster).*?[\\)\\]】]", RegexOption.IGNORE_CASE), "")
                .trim()
            val dash = rawTitle.split(Regex("\\s+[-–—]\\s+"))
            if (dash.size >= 2) {
                song.artist = dash[0].trim(); song.title = dash.drop(1).joinToString(" - ").trim()
            } else {
                song.title = rawTitle
                song.artist = o.optString("author_name")
                    .removeSuffix(" - Topic").removeSuffix("VEVO").trim()
            }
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
        fun search(artist: String): List<SameNameCandidate> {
            val arr = httpJson("https://lrclib.net/api/search?track_name=${enc(song.title)}" +
                if (artist.isNotEmpty()) "&artist_name=${enc(artist)}" else "") as? JSONArray
                ?: return emptyList()
            val out = mutableListOf<SameNameCandidate>()
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                out.add(SameNameCandidate(
                    artist = r.optString("artistName"), album = r.optString("albumName"),
                    duration = r.optDouble("duration", 0.0),
                    syncedLyrics = r.optString("syncedLyrics"),
                    plainLyrics = r.optString("plainLyrics")))
            }
            return out
        }
        // Known artist (Apple / parsed Spotify / YouTube / search pick):
        // exact search first so the pick never regresses, then title-only
        // search collects ALL same-name singers for the secondary menu.
        // Unknown artist: title-only search is the collection.
        val knownArtist = song.artist
        val exact = if (knownArtist.isNotEmpty()) search(knownArtist) else emptyList()
        val all = search("")
        val candidates = dedupeSameNameCandidates(exact + all, knownArtist, song.duration)
        if (candidates.isEmpty()) return
        song.sameNameCandidates = candidates
        val exactCands = dedupeSameNameCandidates(exact, knownArtist, song.duration)
        val pick = exactCands.firstOrNull { it.synced } ?: exactCands.firstOrNull()
            ?: candidates.firstOrNull { it.synced } ?: candidates.first()
        song.sameNameKey = normNameKey(pick.artist)
        if (song.artist.isEmpty()) song.artist = pick.artist
        if (song.album.isEmpty()) song.album = pick.album
        if (song.duration == 0.0 && pick.duration > 0) song.duration = pick.duration
        song.cues = cuesFromSameName(pick, song.duration)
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

/** Trim （剪切）: keep only [start, end) of the source timeline. Lyrics whose
 *  span does not overlap the kept range disappear; overlapping lines/words are
 *  shifted so the kept segment starts at 0. Duration follows the kept range. */
data class TrimRange(val start: Double, val end: Double) {
    val duration: Double get() = maxOf(0.0, end - start)
}
fun trimRange(fullDuration: Double, startSec: Double, endSec: Double): TrimRange {
    val full = fullDuration.coerceAtLeast(0.0)
    if (full <= 0.0) return TrimRange(0.0, 0.0)
    var start = startSec.coerceIn(0.0, maxOf(0.0, full - 0.1))
    var end = if (endSec <= 0.0 || endSec >= full) full else endSec
    end = end.coerceIn(0.1, full)
    if (end - start < 0.1) { // keep at least 0.1s, prefer moving start back
        start = maxOf(0.0, end - 0.1)
        if (end - start < 0.1) end = minOf(full, start + 0.1)
    }
    return TrimRange(start, end)
}
fun trimmedCues(cues: List<Cue>, range: TrimRange, fullDuration: Double,
                offset: Double = 0.0): MutableList<Cue> {
    val out = mutableListOf<Cue>()
    cues.forEachIndexed { i, c ->
        val cueStart = c.t + offset
        val nextStart = cues.getOrNull(i + 1)?.let { it.t + offset }
        val cueEnd = when {
            nextStart != null && nextStart > cueStart -> nextStart
            fullDuration > cueStart -> minOf(fullDuration, cueStart + 4.0)
            else -> cueStart + 4.0
        }
        if (cueEnd <= range.start || cueStart >= range.end) return@forEachIndexed
        val words = c.words.mapNotNull { w ->
            val ws = w.start + offset; val we = w.end + offset
            if (we <= range.start || ws >= range.end) null
            else Word(w.text, maxOf(0.0, ws - range.start),
                minOf(range.duration, maxOf(maxOf(0.0, ws - range.start), we - range.start)))
        }
        out += Cue(maxOf(0.0, cueStart - range.start), c.en, c.zh, words)
    }
    return out
}
fun trimmedSong(song: Song, range: TrimRange, fullDuration: Double,
                offset: Double = 0.0): Song =
    song.copy(duration = range.duration,
        cues = trimmedCues(song.cues, range, fullDuration, offset))

fun exportSRT(cues: List<Cue>, offset: Double, maxDuration: Double = 0.0): String {
    val sb = StringBuilder()
    cues.forEachIndexed { i, c ->
        var end = cues.getOrNull(i + 1)?.t ?: c.t + 4
        if (maxDuration > 0) end = minOf(end, maxDuration - offset)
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


/**
 * AI providers (official API-key endpoints only; no keys in code — the user
 * pastes their own key, stored AES-GCM encrypted on device by the UI layer).
 * Used ONLY for text analysis / copywriting: lyric-mood keywords for
 * real-footage search, title/intro copy, MV commands. It never generates
 * images; AI MV pictures are always real footage.
 * Claude uses Anthropic's native Messages API; the rest use each vendor's
 * official OpenAI-compatible chat-completions endpoint.
 */
data class AiProvider(val id: String, val label: String, val baseUrl: String,
                      val models: List<String>, val keyHint: String)
val AI_PROVIDERS = listOf(
    AiProvider("free", "免费接口（免 Key）", "", emptyList(), ""),
    AiProvider("openai", "OpenAI", "https://api.openai.com/v1",
        listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini"), "sk-…"),
    AiProvider("claude", "Claude（Anthropic）", "https://api.anthropic.com/v1",
        listOf("claude-sonnet-4-5", "claude-haiku-4-5", "claude-3-5-sonnet-latest"), "sk-ant-…"),
    AiProvider("gemini", "Gemini（Google）", "https://generativelanguage.googleapis.com/v1beta/openai",
        listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-2.5-pro"), "AIza…"),
    AiProvider("deepseek", "DeepSeek", "https://api.deepseek.com/v1",
        listOf("deepseek-chat", "deepseek-reasoner"), "sk-…"),
    AiProvider("qwen", "Qwen（通义千问）", "https://dashscope.aliyuncs.com/compatible-mode/v1",
        listOf("qwen-plus", "qwen-turbo", "qwen-max"), "sk-…"),
    AiProvider("kimi", "Kimi（Moonshot）", "https://api.moonshot.cn/v1",
        listOf("moonshot-v1-8k", "moonshot-v1-32k", "kimi-k2-0711-preview"), "sk-…"),
    AiProvider("glm", "GLM（智谱）", "https://open.bigmodel.cn/api/paas/v4",
        listOf("glm-4-flash", "glm-4-air", "glm-4-plus"), "…"),
    AiProvider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1",
        listOf("openai/gpt-4o-mini", "anthropic/claude-sonnet-4.5", "google/gemini-2.5-flash"), "sk-or-…"),
    AiProvider("custom", "自定义 OpenAI 兼容", "",
        listOf("gpt-4o-mini"), "sk-…")
)
fun aiProvider(id: String): AiProvider = AI_PROVIDERS.firstOrNull { it.id == id } ?: AI_PROVIDERS.last()
data class AiConfig(val baseUrl: String = "", val model: String = "", val apiKey: String = "",
                    val provider: String = "custom") {
    val valid: Boolean get() = provider != "free" && baseUrl.startsWith("http") &&
        model.isNotBlank() && apiKey.isNotBlank()
}
private fun aiHttp(url: String, ai: AiConfig, body: JSONObject?): String {
    val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
    c.requestMethod = if (body == null) "GET" else "POST"
    c.connectTimeout = 20000; c.readTimeout = 60000
    c.setRequestProperty("Content-Type", "application/json")
    if (ai.provider == "claude") {
        c.setRequestProperty("x-api-key", ai.apiKey)
        c.setRequestProperty("anthropic-version", "2023-06-01")
    } else c.setRequestProperty("Authorization", "Bearer ${ai.apiKey}")
    if (body != null) {
        c.doOutput = true
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
    }
    val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
        ?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
    if (c.responseCode !in 200..299)
        throw Exception("${aiProvider(ai.provider).label} 接口 ${c.responseCode}：${text.take(160)}")
    return text
}
fun aiChat(ai: AiConfig?, prompt: String): String? {
    if (ai == null || !ai.valid) return null
    val base = ai.baseUrl.trim().trimEnd('/')
    return if (ai.provider == "claude") {
        // Anthropic native Messages API (official endpoint + headers)
        val url = if (base.endsWith("/messages")) base else "$base/messages"
        val body = JSONObject().put("model", ai.model).put("max_tokens", 1024)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        val content = JSONObject(aiHttp(url, ai, body)).optJSONArray("content")
        val sb = StringBuilder()
        if (content != null) for (i in 0 until content.length()) {
            val block = content.optJSONObject(i) ?: continue
            if (block.optString("type") == "text") sb.append(block.optString("text"))
        }
        sb.toString().ifBlank { null }
    } else {
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val body = JSONObject().put("model", ai.model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            .put("temperature", 0.7)
        val content = JSONObject(aiHttp(url, ai, body)).optJSONArray("choices")
            ?.optJSONObject(0)?.optJSONObject("message")?.optString("content") ?: ""
        content.ifBlank { null }
    }
}
/** Live model list from the provider's official /models endpoint. */
fun aiListModels(ai: AiConfig): List<String> {
    if (!ai.valid && ai.apiKey.isBlank()) throw Exception("先填 API Key")
    val base = ai.baseUrl.trim().trimEnd('/')
        .removeSuffix("/chat/completions").removeSuffix("/messages")
    val data = JSONObject(aiHttp("$base/models", ai, null)).optJSONArray("data") ?: return emptyList()
    val out = mutableListOf<String>()
    for (i in 0 until data.length()) {
        val id = data.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() } ?: continue
        out.add(id)
    }
    return out.distinct().sorted()
}
/** Connection test: one tiny chat round-trip; returns latency + reply. */
fun aiTestConnection(ai: AiConfig): String {
    if (!ai.valid) throw Exception("先选服务商并填模型和 Key")
    val t0 = System.currentTimeMillis()
    val r = aiChat(ai, "Reply with exactly: ok") ?: throw Exception("接口无回复")
    return "${aiProvider(ai.provider).label} · ${ai.model} · ${System.currentTimeMillis() - t0}ms · ${r.trim().take(24)}"
}
/** Custom AI first, free Pollinations fallback. Text only. */
fun aiText(ai: AiConfig?, prompt: String): String =
    aiChat(ai, prompt) ?: httpText("https://text.pollinations.ai/${enc(prompt)}?model=openai", 30000)

// Pollinations free AI: copy (concise title/intro/tags format) + cover background (no text in image)
fun pollinationsCopy(song: Song, ai: AiConfig? = null): String {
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

        第一段：曲风介绍，两到三句。先说清这是什么流派、标志性元素是什么（节奏、贝斯、音色、律动、采样等具体听感），适合什么场景听；再带一点点歌手背景，像人说话，不要百科腔。
        第二段：一到两句，歌词在讲什么、听感如何，落到一句具体歌词意象上。

        #曲风 #歌手名 #宝藏歌曲 #小众音乐 #深夜歌单

        格式示例（只学格式和语气，内容换成这首歌的）：
        「银线从你眼里落下来，别跑」| ANOTR《Silver Lines》

        荷兰双人组 ANOTR 做的是带迪斯科和 funk 味的 house，贝斯线一弹一弹的，Emily Warren 的人声飘在上面，又甜又有点想哭。

        歌词讲一段已经结束、却还舍不得放手的关系，眼泪成了 silver lines。副歌一直求对方别跑，舞池里听着，越跳越难过。

        #House #ANOTR #EmilyWarren #电子音乐 #宝藏歌曲 #迪斯科

        要求：标题只给一个，钩子诗意但像人话、贴曲风和歌词；简介必须包含曲风介绍，流派拿不准就写听感特征，不要瞎编流派名；简介两段加起来中不溜，不要营销腔，不要「神仙」「绝绝子」「天花板」；歌手背景不确定的不要编，只写曲风和歌词；标签一行 5 到 6 个。
        歌曲：《${song.title}》 歌手：${song.artist} 专辑：${song.album.ifBlank { "未知" }}
        歌词节选：$lyrics
    """.trimIndent()
    val raw = aiText(ai, prompt)
    // Light cleanup only: drop code fences / label prefixes the model may add.
    return raw.lines().map { line ->
        line.trim().removePrefix("```").removePrefix("简介：").removePrefix("简介:")
            .removePrefix("标签：").removePrefix("标签:").trim()
    }.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
}

/** AI MV · 实景混剪: REAL internet footage, not generated images.
 *  AI only turns lyric mood into English search keywords; the pictures come
 *  from free-license sources that need no API key:
 *   1) Wikimedia Commons (primary, no key) — CC0 / Public domain / CC BY only
 *   2) Openverse (fallback, anonymous, rate-limited) — cc0/pdm/by only
 *   3) NASA / Met CC0 / Library of Congress — portrait, anime, art, vintage
 *  Pexels/Pixabay APIs require a personal API key, so they are not embedded.
 *  Every item carries a credit line (source · title · author · license · URL)
 *  shown in-app via 素材来源. Cached on disk by song+section. Any failure
 *  yields fewer/no images; renderer falls back to cover melt. */
/** Real footage for one lyric line: a still, or looping GIF/video frames. */
data class Footage(val frames: List<Bitmap>, val frameMs: Int, val credit: String) {
    constructor(bmp: Bitmap, credit: String) : this(listOf(bmp), 0, credit)
    val bmp: Bitmap get() = frames.first()
    val animated: Boolean get() = frames.size > 1
}

private fun stripHtml(s: String): String =
    s.replace(Regex("<[^>]+>"), " ").replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#039;", "'").replace(Regex("\\s+"), " ").trim()

private fun licenseOk(lic: String): Boolean {
    val l = lic.lowercase()
    if (l.contains("nc") || l.contains("nd") || l.contains("sa")) return false
    return l.contains("cc0") || l.contains("public domain") || l == "pd" ||
        l.startsWith("cc by") || l == "by"
}

private data class WikiCand(val info: JSONObject, val credit: String)
private fun wikimediaCandidates(keywords: String, suffix: String): List<WikiCand> {
    val url = "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
        "&generator=search&gsrsearch=${enc("$keywords $suffix")}&gsrnamespace=6&gsrlimit=10" +
        "&prop=imageinfo&iiprop=${enc("url|size|mime|extmetadata")}&iiurlwidth=1280"
    val pages = (httpJson(url) as? JSONObject)?.optJSONObject("query")
        ?.optJSONObject("pages") ?: return emptyList()
    val items = mutableListOf<JSONObject>()
    val keys = pages.keys()
    while (keys.hasNext()) pages.optJSONObject(keys.next())?.let { items.add(it) }
    items.sortBy { it.optInt("index", 99) }
    val out = mutableListOf<WikiCand>()
    for (page in items) {
        val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
        val meta = info.optJSONObject("extmetadata")
        val lic = meta?.optJSONObject("LicenseShortName")?.optString("value") ?: ""
        if (!licenseOk(lic)) continue
        val artist = stripHtml(meta?.optJSONObject("Artist")?.optString("value") ?: "")
            .ifEmpty { "Unknown" }
        val title = page.optString("title").removePrefix("File:")
        out.add(WikiCand(info,
            "Wikimedia Commons · $title · $artist · $lic · ${info.optString("descriptionurl")}"))
    }
    return out
}

private fun downloadBytes(url: String, maxBytes: Long): ByteArray? = try {
    val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
    c.connectTimeout = 15000; c.readTimeout = 30000
    c.setRequestProperty("User-Agent", "Mozilla/5.0 hANDs-dB")
    val out = java.io.ByteArrayOutputStream()
    c.inputStream.use { input ->
        val buf = ByteArray(64 * 1024); var total = 0L
        while (true) {
            val n = input.read(buf); if (n < 0) break
            total += n; if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
    }
    out.toByteArray()
} catch (e: Exception) { null }

private fun scaleToWidth(bmp: Bitmap, maxW: Int): Bitmap =
    if (bmp.width <= maxW) bmp
    else Bitmap.createScaledBitmap(bmp, maxW, maxOf(8, maxW * bmp.height / bmp.width), true)

/** Extract up to 8 looping frames from a real GIF (Movie decoder). */
@Suppress("DEPRECATION")
private fun gifFrames(bytes: ByteArray): Pair<List<Bitmap>, Int>? = try {
    val movie = android.graphics.Movie.decodeByteArray(bytes, 0, bytes.size)
    if (movie == null || movie.width() < 320 || movie.height() < 180) null
    else {
        val dur = movie.duration().takeIf { it > 0 } ?: 1600
        val n = 8
        val outW = minOf(640, movie.width())
        val outH = maxOf(8, outW * movie.height() / movie.width())
        val frames = (0 until n).map { i ->
            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val cv = android.graphics.Canvas(bmp)
            cv.scale(outW.toFloat() / movie.width(), outH.toFloat() / movie.height())
            movie.setTime(dur * i / n)
            movie.draw(cv, 0f, 0f)
            bmp
        }
        // a "GIF" whose frames are all identical is a still; treat as such
        if (frames.zipWithNext().all { (a, b) -> a.sameAs(b) }) null
        else frames to (dur / n).coerceIn(70, 300)
    }
} catch (e: Exception) { null }

/** Extract up to 8 looping frames from a real video file (small files only). */
private fun videoFrames(url: String): Pair<List<Bitmap>, Int>? {
    var tmp: File? = null
    return try {
        val bytes = downloadBytes(url, 8_000_000L) ?: return null
        tmp = File.createTempFile("footage", ".webm")
        tmp.writeBytes(bytes)
        val r = android.media.MediaMetadataRetriever()
        r.setDataSource(tmp.absolutePath)
        val durMs = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        if (durMs < 800) { r.release(); return null }
        val segMs = minOf(durMs, 4000L)
        val startMs = (durMs - segMs) / 5
        val n = 8
        val frames = (0 until n).mapNotNull { i ->
            r.getFrameAtTime((startMs + segMs * i / n) * 1000,
                android.media.MediaMetadataRetriever.OPTION_CLOSEST)
                ?.let { scaleToWidth(it, 640) }
        }
        r.release()
        if (frames.size < 4 || frames.first().width < 320) null
        else frames to (segMs / n).toInt().coerceIn(90, 450)
    } catch (e: Exception) { null } finally { tmp?.delete() }
}

/** Real animated footage for a line: Wikimedia GIF, then Wikimedia video. */
private fun wikimediaMotion(keywords: String): Footage? {
    for (cand in wikimediaCandidates(keywords, "filetype:bitmap gif")) {
        if (cand.info.optString("mime") != "image/gif") continue
        if (cand.info.optLong("size") !in 1..4_000_000L) continue
        if (cand.info.optInt("width") < 320) continue
        val bytes = downloadBytes(cand.info.optString("url"), 4_000_000L) ?: continue
        val (frames, ms) = gifFrames(bytes) ?: continue
        return Footage(frames, ms, cand.credit + "（GIF 动图）")
    }
    for (cand in wikimediaCandidates(keywords, "filetype:video")) {
        if (!cand.info.optString("mime").startsWith("video/")) continue
        if (cand.info.optLong("size") !in 1..8_000_000L) continue
        val (frames, ms) = videoFrames(cand.info.optString("url")) ?: continue
        return Footage(frames, ms, cand.credit + "（视频片段）")
    }
    return null
}

private fun wikimediaFootage(keywords: String, video: Boolean): Footage? {
    if (video) return wikimediaMotion(keywords)
    for (cand in wikimediaCandidates(keywords, "filetype:bitmap")) {
        val mime = cand.info.optString("mime")
        if (mime != "image/jpeg" && mime != "image/png") continue
        if (cand.info.optInt("width") < 800) continue
        val thumb = cand.info.optString("thumburl").ifEmpty { cand.info.optString("url") }
        val bmp = loadBitmap(thumb) ?: continue
        if (bmp.width >= 640) return Footage(bmp, cand.credit)
    }
    return null
}

private fun openverseResults(keywords: String): org.json.JSONArray? {
    val url = "https://api.openverse.org/v1/images/?q=${enc(keywords)}" +
        "&page_size=8&license=cc0,pdm,by&filter_dead=false&mature=false"
    return (httpJson(url) as? JSONObject)?.optJSONArray("results")
}
private fun openverseCredit(o: JSONObject, keywords: String, lic: String) =
    "Openverse · ${o.optString("title").ifEmpty { keywords }} · " +
        "${o.optString("creator").ifEmpty { "Unknown" }} · CC ${lic.uppercase()} · " +
        o.optString("foreign_landing_url")
private fun openverseFootage(keywords: String): Footage? {
    val results = openverseResults(keywords) ?: return null
    for (i in 0 until results.length()) {
        val o = results.optJSONObject(i) ?: continue
        val lic = o.optString("license")
        if (!licenseOk(if (lic == "by") "cc by" else lic)) continue
        val imgUrl = o.optString("url")
        if (imgUrl.isEmpty() || imgUrl.contains(".gif", true)) continue
        val bmp = loadBitmap(imgUrl) ?: continue
        if (bmp.width < 640) continue
        return Footage(bmp, openverseCredit(o, keywords, lic))
    }
    return null
}
/** Real GIF from Openverse where one matches the line. */
private fun openverseGif(keywords: String): Footage? {
    val results = openverseResults("$keywords gif") ?: return null
    for (i in 0 until results.length()) {
        val o = results.optJSONObject(i) ?: continue
        val lic = o.optString("license")
        if (!licenseOk(if (lic == "by") "cc by" else lic)) continue
        val imgUrl = o.optString("url")
        val isGif = o.optString("filetype").equals("gif", true) ||
            imgUrl.contains(".gif", true)
        if (!isGif || imgUrl.isEmpty()) continue
        val bytes = downloadBytes(imgUrl, 4_000_000L) ?: continue
        val (frames, ms) = gifFrames(bytes) ?: continue
        return Footage(frames, ms, openverseCredit(o, keywords, lic) + "（GIF 动图）")
    }
    return null
}


/** Extra REAL asset sites (no key, free license only, never generated):
 *  NASA Image Library (public domain), Met Museum Open Access (CC0),
 *  Library of Congress photos (unrestricted only). Routed by style:
 *  anime/ink/oil/poster/portrait-art -> Met; vintage/street/portrait -> LOC;
 *  night/space/nature -> NASA; everything else tries all as fallback. */
private fun nasaFootage(keywords: String): Footage? {
    val url = "https://images-api.nasa.gov/search?q=${enc(keywords)}&media_type=image&page_size=6"
    val items = (httpJson(url) as? JSONObject)?.optJSONObject("collection")
        ?.optJSONArray("items") ?: return null
    for (i in 0 until items.length()) {
        val item = items.optJSONObject(i) ?: continue
        val data = item.optJSONArray("data")?.optJSONObject(0)
        val link = item.optJSONArray("links")?.optJSONObject(0)?.optString("href") ?: continue
        val bmp = loadBitmap(link) ?: continue
        if (bmp.width < 480) continue
        return Footage(bmp, "NASA Image Library · ${data?.optString("title") ?: keywords} · " +
            "${data?.optString("center") ?: "NASA"} · Public domain · https://images.nasa.gov")
    }
    return null
}
private fun metFootage(keywords: String): Footage? {
    val search = "https://collectionapi.metmuseum.org/public/collection/v1.1/search" +
        "?hasImages=true&limit=6&q=${enc(keywords)}"
    val ids = (httpJson(search) as? JSONObject)?.optJSONArray("objectIDs") ?: return null
    for (i in 0 until minOf(ids.length(), 6)) {
        val id = ids.optInt(i); if (id <= 0) continue
        val o = httpJson("https://collectionapi.metmuseum.org/public/collection/v1/objects/$id")
            as? JSONObject ?: continue
        if (!o.optBoolean("isPublicDomain")) continue
        val img = o.optString("primaryImageSmall").ifEmpty { o.optString("primaryImage") }
        if (img.isEmpty()) continue
        val bmp = loadBitmap(img) ?: continue
        if (bmp.width < 480) continue
        return Footage(bmp, "Met Museum Open Access · ${o.optString("title")} · " +
            "${o.optString("artistDisplayName").ifEmpty { "Unknown" }} · CC0 · ${o.optString("objectURL")}")
    }
    return null
}
private fun locFootage(keywords: String): Footage? {
    val url = "https://www.loc.gov/photos/?q=${enc(keywords)}&fo=json&c=6"
    val results = (httpJson(url) as? JSONObject)?.optJSONArray("results") ?: return null
    for (i in 0 until results.length()) {
        val o = results.optJSONObject(i) ?: continue
        if (o.optBoolean("access_restricted") && !o.optBoolean("unrestricted")) continue
        val thumb = o.optJSONArray("image_url")?.optString(0) ?: continue
        val large = thumb.substringBefore("#").replace("_150px.jpg", "r.jpg")
        val bmp = loadBitmap(large) ?: continue
        if (bmp.width < 480) continue
        return Footage(bmp, "Library of Congress · ${o.optString("title")} · " +
            "Public domain / unrestricted · ${o.optString("url")}")
    }
    return null
}
private fun extraFootage(keywords: String, styleHint: String): Footage? {
    val st = styleHint + " " + keywords
    val order: List<(String) -> Footage?> = when {
        listOf("动漫","水墨","油画","海报","艺术","anime","ink","painting","poster").any { st.contains(it, true) } ->
            listOf(::metFootage, ::nasaFootage, ::locFootage)
        listOf("复古","胶片","街头","人像","写真","vintage","street","portrait").any { st.contains(it, true) } ->
            listOf(::locFootage, ::metFootage, ::nasaFootage)
        else -> listOf(::nasaFootage, ::metFootage, ::locFootage)
    }
    for (fn in order) try { fn(keywords)?.let { return it } } catch (_: Exception) {}
    return null
}

/** Style preset -> English search keywords (selection) ; grade in Render. */
fun footageStyleKeywords(style: String): String = when {
    style.contains("夜海") -> "deep blue night sea full moon stars paper boat ripples moonlight slow push-in low saturation no people"
    style.contains("夜景") || style.contains("霓虹") -> "neon night city"
    style.contains("海边") || style.contains("日落") -> "ocean sunset beach"
    style.contains("雨") -> "rainy street"
    style.contains("山野") || style.contains("公路") -> "mountain road"
    style.contains("复古") || style.contains("胶片") -> "vintage film street"
    style.contains("黑白") || style.contains("极简") -> "minimal architecture"
    style.contains("森林") || style.contains("晨雾") -> "forest fog"
    style.contains("天台") || style.contains("城市") -> "city skyline rooftop"
    style.contains("人像") || style.contains("写真") || style.contains("肖像") -> "portrait person photography"
    style.contains("动漫") || style.contains("动画") || style.contains("二次元") -> "anime illustration ukiyo-e"
    style.contains("街头") || style.contains("纪实") -> "street photography people"
    style.contains("建筑") || style.contains("空间") -> "architecture building interior"
    style.contains("自然") || style.contains("风光") -> "nature landscape scenery"
    style.contains("抽象") || style.contains("纹理") -> "abstract texture pattern"
    style.contains("赛博") -> "cyberpunk neon futuristic city"
    style.contains("水墨") || style.contains("国风") -> "chinese ink painting landscape"
    style.contains("油画") || style.contains("艺术") -> "oil painting art"
    style.contains("海报") -> "vintage poster art"
    style.contains("星空") || style.contains("宇宙") -> "nebula stars galaxy"
    style.contains("美食") -> "food photography"
    style.contains("动物") || style.contains("猫") -> "animal cat photography"
    style.isNotBlank() && style.all { it.code < 128 } -> style.trim()
    else -> ""
}
/** Local mood/meaning -> scene keywords, used when the AI keyword pass is
 *  unavailable or misses a line. Matches English + Chinese lyric words. */
private fun moodKeywords(line: String, zh: String): String {
    val t = (line + " " + zh).lowercase()
    val table = listOf(
        listOf("night", "midnight", "dark", "moon", "夜", "月亮", "凌晨") to "night city moonlight",
        listOf("rain", "storm", "雨", "雷") to "rainy street window",
        listOf("ocean", "sea", "wave", "beach", "海", "浪", "沙滩") to "ocean waves beach",
        listOf("love", "heart", "kiss", "爱", "心", "吻", "喜欢") to "sunset couple silhouette",
        listOf("dance", "party", "club", "disco", "舞", "派对", "蹦") to "disco party lights",
        listOf("road", "drive", "car", "highway", "路", "开车", "公路") to "road trip highway",
        listOf("sky", "fly", "cloud", "天空", "飞", "云") to "sky clouds aerial",
        listOf("fire", "burn", "flame", "火", "燃烧") to "fire flames night",
        listOf("snow", "winter", "cold", "雪", "冬", "冷") to "snow winter street",
        listOf("summer", "sun", "sunshine", "夏", "太阳", "阳光") to "summer sunshine field",
        listOf("city", "street", "town", "城市", "街道", "街头") to "city street skyline",
        listOf("home", "house", "room", "家", "房间", "屋") to "cozy home window light",
        listOf("dream", "sleep", "梦", "睡") to "dreamy fog landscape",
        listOf("cry", "tear", "sad", "alone", "lonely", "哭", "泪", "孤单", "寂寞") to "lonely rain window",
        listOf("happy", "smile", "laugh", "笑", "快乐", "开心") to "happy sunlight meadow",
        listOf("star", "星") to "starry night sky",
        listOf("flower", "spring", "rose", "花", "春", "玫瑰") to "spring flowers garden",
        listOf("wind", "风") to "wind grass field",
        listOf("river", "lake", "water", "河", "湖", "水") to "river lake reflection",
        listOf("mountain", "hill", "山") to "mountain valley sunrise",
        listOf("neon", "light", "glow", "霓虹", "灯", "光") to "neon lights night",
        listOf("memory", "remember", "yesterday", "回忆", "记得", "昨天") to "vintage film street",
        listOf("time", "forever", "young", "时间", "永远", "年轻") to "golden hour city",
        listOf("gold", "money", "rich", "金", "钱") to "golden city lights",
        listOf("run", "fast", "speed", "跑", "快") to "motion blur city",
        listOf("free", "freedom", "自由") to "open road sky",
        listOf("goodbye", "leave", "gone", "再见", "离开", "走") to "train station farewell",
        listOf("morning", "dawn", "sunrise", "早上", "清晨", "日出") to "sunrise morning fog"
    )
    for ((words, kw) in table) if (words.any { t.contains(it) }) return kw
    val fallback = listOf("night city lights", "ocean sunset waves",
        "rain window street", "mountain road sky", "golden hour field", "forest fog morning")
    return fallback[((t.hashCode() % fallback.size) + fallback.size) % fallback.size]
}

private fun downscaleFootage(bmp: Bitmap): Bitmap {
    if (bmp.width <= 1024) return bmp
    return Bitmap.createScaledBitmap(bmp, 1024, maxOf(8, 1024 * bmp.height / bmp.width), true)
}

/**
 * AI MV evolve: ONE real image per lyric line, chosen by that line's
 * mood/meaning. Repeated lines reuse their image; at most [MAX_LINE_IMAGES]
 * unique lines are fetched (evenly sampled when a song has more, the rest
 * reuse the nearest fetched line) so memory/fetch time stay bounded.
 * Returns a list aligned to song.cues (null only when nothing could be
 * fetched at all). Cache is per line (lyric hash + style) with credits.
 * Motion (real GIF/video frames, looped) is preferred where available for
 * up to 12 unique lines; the rest are real stills. Pictures are always real
 * free-license footage — never generated; AI only
 * writes English search keywords, with a local mood dictionary as fallback.
 */
private const val MAX_LINE_IMAGES = 40
fun realFootageImages(song: Song, cacheDir: File?, ai: AiConfig? = null,
                      styleHint: String = "",
                      onProgress: (String) -> Unit = {},
                      onPartial: (List<Footage?>) -> Unit = {}): List<Footage?> {
    val cues = song.cues
    if (cues.isEmpty()) {
        val kw = moodKeywords(song.title, "")
        val hit = try { wikimediaFootage(kw, video = false) } catch (e: Exception) { null }
            ?: try { openverseFootage(kw) } catch (e: Exception) { null }
            ?: extraFootage(kw, styleHint)
        return listOf(hit?.let { Footage(downscaleFootage(it.bmp), it.credit) })
    }
    fun lineKey(c: Cue) = c.en.trim().lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), "")
        .replace(Regex("\\s+"), " ").ifEmpty { c.zh.trim() }
    val firstIdxByKey = LinkedHashMap<String, Int>()
    cues.forEachIndexed { i, c -> firstIdxByKey.putIfAbsent(lineKey(c), i) }
    val uniqueKeys = firstIdxByKey.keys.toList()
    val fetchKeys = if (uniqueKeys.size <= MAX_LINE_IMAGES) uniqueKeys
        else (0 until MAX_LINE_IMAGES).map { uniqueKeys[it * uniqueKeys.size / MAX_LINE_IMAGES] }.distinct()
    val keyBase = (song.title + "|" + song.artist + "|" + styleHint).hashCode().toUInt().toString(16)
    val dir = cacheDir?.let { File(it, "real-footage").apply { mkdirs() } }
    fun cacheFile(key: String, ext: String) = dir?.let {
        File(it, "$keyBase-L${(key + "|" + styleHint).hashCode().toUInt().toString(16)}.$ext")
    }
    val byKey = java.util.concurrent.ConcurrentHashMap<String, Footage>()
    for (key in fetchKeys) {
        val credit = cacheFile(key, "txt")?.takeIf { it.exists() }?.readText() ?: continue
        val frameMs = cacheFile(key, "meta")?.takeIf { it.exists() }
            ?.readText()?.trim()?.toIntOrNull() ?: 0
        val frames = mutableListOf<Bitmap>()
        if (frameMs > 0) {
            for (fi in 0 until 8) {
                val f = cacheFile(key, "f$fi.jpg")?.takeIf { it.exists() && it.length() > 2048 }
                val bmp = f?.let { BitmapFactory.decodeFile(it.absolutePath) } ?: break
                frames.add(bmp)
            }
        }
        if (frames.size > 1) { byKey[key] = Footage(frames, frameMs, credit); continue }
        val img = cacheFile(key, "jpg")?.takeIf { it.exists() && it.length() > 4096 }
        val bmp = img?.let { BitmapFactory.decodeFile(it.absolutePath) }
        if (bmp != null) byKey[key] = Footage(bmp, credit)
    }
    fun aligned(): List<Footage?> {
        val fetchedIdx = fetchKeys.filter { byKey.containsKey(it) }
            .map { firstIdxByKey[it]!! to byKey[it] }
        if (fetchedIdx.isEmpty()) return List(cues.size) { null }
        return cues.indices.map { i ->
            byKey[lineKey(cues[i])]
                ?: fetchedIdx.minByOrNull { kotlin.math.abs(it.first - i) }!!.second
        }
    }
    val missing = fetchKeys.filter { !byKey.containsKey(it) }
    if (missing.isEmpty()) return aligned()
    onProgress("AI MV：逐句按歌词情绪找实景图（${fetchKeys.size} 句）…")
    // AI keyword pass, chunked; every line keeps its own mood/meaning keywords.
    val aiKw = HashMap<String, String>()
    try {
        for (chunk in missing.chunked(20)) {
            val ask = "Song: ${song.title} by ${song.artist}. Lyric lines:\n" +
                chunk.mapIndexed { j, key ->
                    val c = cues[firstIdxByKey[key]!!]
                    "${j + 1}. ${c.en}" + if (c.zh.isNotBlank()) "（${c.zh}）" else ""
                }.joinToString("\n") +
                (if (styleHint.isNotBlank()) "\nVisual style requirement: $styleHint. Bias every line toward it." else "") +
                "\nFor EACH line, judge its mood and meaning and output ONE numbered line " +
                "'n. keywords' with 2-4 English stock-photo search keywords for a real scene " +
                "that fits that line (scene/mood/light, e.g. 'neon night street'). " +
                "No people names, no song title. Output only the numbered lines."
            for (line in aiText(ai, ask).lines()) {
                val m = Regex("^(\\d+)[.、)]\\s*(.+)$").find(line.trim()) ?: continue
                val n = m.groupValues[1].toIntOrNull() ?: continue
                val kw = m.groupValues[2].replace(Regex("[^A-Za-z ]"), "").trim()
                if (n in 1..chunk.size && kw.length in 3..48) aiKw[chunk[n - 1]] = kw
            }
        }
    } catch (e: Exception) { /* local mood dictionary below covers every line */ }
    val styleKw = footageStyleKeywords(styleHint)
    // Motion budget: at most 12 unique lines get GIF/video frames (memory and
    // fetch time stay bounded); every other line still gets a real still.
    val motionBudget = java.util.concurrent.atomic.AtomicInteger(
        maxOf(0, 12 - byKey.values.count { it.animated }))
    val done = java.util.concurrent.atomic.AtomicInteger(fetchKeys.size - missing.size)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
    try {
        val futures = missing.map { key ->
            pool.submit {
                val c = cues[firstIdxByKey[key]!!]
                val kw = listOfNotNull(aiKw[key] ?: moodKeywords(c.en, c.zh),
                    styleKw.ifEmpty { null }).joinToString(" ")
                val wantMotion = motionBudget.getAndDecrement() > 0
                val hit = (if (wantMotion)
                        try { wikimediaMotion(kw) } catch (e: Exception) { null }
                            ?: try { openverseGif(kw) } catch (e: Exception) { null }
                    else null)
                    ?: try { wikimediaFootage(kw, video = false) } catch (e: Exception) { null }
                    ?: try { openverseFootage(kw) } catch (e: Exception) { null }
                    ?: extraFootage(kw, styleHint)
                    ?: try { wikimediaFootage(moodKeywords(c.en, c.zh), video = false) }
                       catch (e: Exception) { null }
                    ?: extraFootage(moodKeywords(c.en, c.zh), styleHint)
                if (wantMotion && hit?.animated != true) motionBudget.incrementAndGet()
                if (hit != null) {
                    val scaled = if (hit.animated) hit
                        else Footage(downscaleFootage(hit.bmp), hit.credit)
                    byKey[key] = scaled
                    try {
                        cacheFile(key, "jpg")?.let { f ->
                            FileOutputStream(f).use { os ->
                                scaled.bmp.compress(Bitmap.CompressFormat.JPEG, 88, os) }
                        }
                        if (scaled.animated) {
                            scaled.frames.forEachIndexed { fi, fr ->
                                cacheFile(key, "f$fi.jpg")?.let { f ->
                                    FileOutputStream(f).use { os ->
                                        fr.compress(Bitmap.CompressFormat.JPEG, 85, os) }
                                }
                            }
                            cacheFile(key, "meta")?.writeText(scaled.frameMs.toString())
                        }
                        cacheFile(key, "txt")?.writeText(scaled.credit)
                    } catch (e: Exception) { }
                }
                val d = done.incrementAndGet()
                onProgress("逐句实景 $d/${fetchKeys.size}：$kw")
                onPartial(aligned())
            }
        }
        futures.forEach { try { it.get() } catch (e: Exception) { } }
    } finally { pool.shutdown() }
    return aligned()
}

// Draft file JSON (audio excluded, cover by URL)
fun draftToJson(song: Song, st: Style, res: Int, fps: Int, offset: Float, palName: String): String {
    val o = JSONObject()
    o.put("title", song.title); o.put("album", song.album); o.put("artist", song.artist); o.put("coverUrl", song.coverUrl)
    o.put("duration", song.duration); o.put("res", res); o.put("fps", fps); o.put("offset", offset.toDouble())
    o.put("palette", palName)
    o.put("style", JSONObject().apply {
        put("showTrans", st.showTrans); put("showSpectrum", st.showSpectrum); put("showTonearm", st.showTonearm)
        put("showIntroDots", st.showIntroDots)
        put("liquefy", st.liquefy); put("grain", st.grain); put("watermark", st.watermark); put("hook", st.hook)
        put("showIntroCard", st.showIntroCard); put("introCardSec", st.introCardSec.toDouble()); put("introAudio", st.introAudio)
        put("introLabel", st.introLabel); put("introTitle", st.introTitle); put("introArtist", st.introArtist); put("introAlbum", st.introAlbum); put("introGenre", st.introGenre)
        put("blur", st.blur.toDouble()); put("darken", st.darken.toDouble()); put("fontScale", st.fontScale.toDouble())
        put("vertical", st.vertical); put("layout", st.layout); put("serif", st.serif); put("align", st.align)
        put("transFirst", st.transFirst); put("aspect", st.aspect); put("karaoke", st.karaoke)
        put("template", st.template); put("fontFamily", st.fontFamily)
        put("spectrumStyle", st.spectrumStyle); put("footageTransition", st.footageTransition)
        put("footageStyle", st.footageStyle)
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
        showTonearm = s.optBoolean("showTonearm", false), showIntroDots = s.optBoolean("showIntroDots", true),
        liquefy = s.optBoolean("liquefy", false),
        grain = s.optBoolean("grain", false), watermark = s.optString("watermark", "@hANDs_dB"),
        hook = s.optString("hook", ""), blur = s.optDouble("blur", 55.0).toFloat(),
        darken = s.optDouble("darken", 0.45).toFloat(), fontScale = s.optDouble("fontScale", 1.0).toFloat(),
        vertical = s.optBoolean("vertical", false), layout = s.optInt("layout", 0),
        serif = s.optBoolean("serif", false), align = s.optInt("align", 0),
        transFirst = s.optBoolean("transFirst", false), aspect = s.optInt("aspect", 0),
        karaoke = s.optBoolean("karaoke", true),
        template = s.optInt("template", 0).takeIf { it in 0..25 || it in 27..32 } ?: 0,
        spectrumStyle = s.optInt("spectrumStyle", 0).coerceIn(0, 7),
        footageTransition = s.optInt("footageTransition", 0).coerceIn(0, 5),
        footageStyle = s.optString("footageStyle", ""),
        fontFamily = s.optInt("fontFamily", 0),
        showIntroCard = s.optBoolean("showIntroCard", false), introAudio = s.optBoolean("introAudio", false),
        introCardSec = s.optDouble("introCardSec", 3.0).toFloat(),
        introLabel = s.optString("introLabel", ""), introTitle = s.optString("introTitle", ""),
        introArtist = s.optString("introArtist", ""), introAlbum = s.optString("introAlbum", ""),
        introGenre = s.optString("introGenre", ""))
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

/** Search candidate (artist/song picker): ALL iTunes results, not just few. */
data class Candidate(val title: String, val artist: String, val album: String,
                     val coverUrl: String, val duration: Double)
fun searchCandidates(query: String): List<Candidate> {
    val url = "https://itunes.apple.com/search?term=${enc(query)}&entity=song&limit=50&country=US"
    val results = (httpJson(url) as? JSONObject)?.optJSONArray("results") ?: return emptyList()
    val out = mutableListOf<Candidate>()
    for (i in 0 until results.length()) {
        val r = results.optJSONObject(i) ?: continue
        val t = r.optString("trackName"); if (t.isEmpty()) continue
        out.add(Candidate(t, r.optString("artistName"), r.optString("collectionName"),
            r.optString("artworkUrl100").replace("100x100", "3000x3000"),
            r.optLong("trackTimeMillis") / 1000.0))
    }
    return out
}
fun songFromCandidate(c: Candidate): Song {
    val song = Song(title = c.title, artist = c.artist, album = c.album,
        coverUrl = c.coverUrl, duration = c.duration)
    fillLrclib(song)
    if (song.coverUrl.isNotEmpty()) song.cover = loadCover(song.coverUrl)
    if (song.cues.any { it.zh.isEmpty() && !mostlyHan(it.en) }) translateCues(song.cues)
    return song
}


/** Switchable AI video-background provider. Default is the offline
 *  procedural engine; CogVideoX-Flash is optional with the user's own key
 *  (stored locally, never uploaded to the community backend or repo).
 *  Any failure/rate-limit falls back to procedural animation. */
interface VideoBgProvider {
    val label: String
    fun generate(prompt: String, apiKey: String, cancelled: () -> Boolean,
                 onStatus: (String) -> Unit): ByteArray?
}
fun seaBgPrompt(song: Song): String {
    val lines = song.cues.take(6).joinToString(" ") { it.zh.ifEmpty { it.en } }.take(120)
    return ("深蓝夜海，巨大满月，星空，海面纸船与涟漪，冷蓝月光，慢推镜漂移，" +
        "低饱和，高对比，无人物，无文字，无水印，16:9。歌词意境：$lines").take(500)
}
object CogVideoXProvider : VideoBgProvider {
    override val label = "智谱 CogVideoX-Flash"
    private fun http(url: String, key: String, body: JSONObject?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 60000
        c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("Content-Type", "application/json")
        if (body != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
        if (c.responseCode !in 200..299) throw Exception("CogVideoX ${c.responseCode}：${text.take(160)}")
        return text
    }
    override fun generate(prompt: String, apiKey: String, cancelled: () -> Boolean,
                          onStatus: (String) -> Unit): ByteArray? {
        if (apiKey.isBlank()) return null
        onStatus("CogVideoX 提交生成任务…")
        val body = JSONObject().put("model", "cogvideox-flash").put("prompt", prompt.take(500))
            .put("quality", "quality").put("with_audio", false)
            .put("size", "1920x1080").put("fps", 30)
        val task = JSONObject(http("https://open.bigmodel.cn/api/paas/v4/videos/generations", apiKey, body))
        val id = task.optString("id").ifEmpty { throw Exception("CogVideoX 未返回任务 id") }
        val deadline = System.currentTimeMillis() + 10 * 60_000L
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) { onStatus("已取消 AI 背景生成，用程序化动画"); return null }
            Thread.sleep(8000)
            val r = JSONObject(http(
                "https://open.bigmodel.cn/api/paas/v4/async-result/$id", apiKey, null))
            when (r.optString("task_status")) {
                "SUCCESS" -> {
                    val url = r.optJSONArray("video_result")?.optJSONObject(0)?.optString("url") ?: ""
                    if (url.isEmpty()) throw Exception("CogVideoX 成功但无视频地址")
                    onStatus("CogVideoX 生成完成，下载背景片段…")
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 20000; c.readTimeout = 120000
                    return c.inputStream.use { it.readBytes() }
                }
                "FAIL" -> throw Exception("CogVideoX 生成失败")
                else -> onStatus("CogVideoX 排队/生成中…（可取消，失败自动降级程序化动画）")
            }
        }
        throw Exception("CogVideoX 生成超时")
    }
}
