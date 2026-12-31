package com.hands.db.desktop

import java.awt.image.BufferedImage
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.imageio.ImageIO
import kotlin.math.abs

// Desktop port of the Android native Core.kt logic (same endpoints, same
// rules): paste-link generation, synced lyrics + official/machine translation,
// public playlist import, Pollinations copy. Adaptations for JVM: org.json ->
// tiny built-in JSON parser, Bitmap -> BufferedImage. Audio is only ever a
// local file the user picks; audio URLs in API responses are never read.

data class Word(val text: String, val start: Double, val end: Double)
data class Cue(var t: Double, val en: String, var zh: String = "", var words: List<Word> = emptyList())
data class Song(var title: String = "", var artist: String = "", var coverUrl: String = "",
                var cover: BufferedImage? = null, var album: String = "",
                var duration: Double = 0.0, var cues: MutableList<Cue> = mutableListOf(),
                // Same-title different-artist LRCLIB records (ALL, deduped by
                // artist) for the secondary scroll menu; sameNameKey = pick.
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
            refDuration > 0 && c.duration > 0 -> abs(c.duration - refDuration)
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

/** Switch the song to another same-name singer in place (cover/title stay). */
fun applySameNameCandidate(song: Song, c: SameNameCandidate) {
    song.artist = c.artist
    song.album = c.album
    if (c.duration > 0) song.duration = c.duration
    song.cues = cuesFromSameName(c, song.duration)
    song.sameNameKey = normNameKey(c.artist)
}

// ---- minimal JSON parser (objects/arrays/strings/numbers/bool/null) ----
object Json {
    fun parse(text: String): Any? {
        val p = Parser(text.trim()); val v = p.value(); p.ws(); return v
    }
    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            ws(); if (i >= s.length) return null
            return when (s[i]) {
                '{' -> obj(); '[' -> arr(); '"' -> str()
                't' -> { i += 4; true }; 'f' -> { i += 5; false }
                'n' -> { i += 4; null }; else -> num()
            }
        }
        fun obj(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>(); i++; ws()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (i < s.length) {
                ws(); val k = str(); ws()
                if (i < s.length && s[i] == ':') i++
                m[k] = value(); ws()
                if (i < s.length && s[i] == ',') { i++; continue }
                if (i < s.length && s[i] == '}') i++
                break
            }
            return m
        }
        fun arr(): List<Any?> {
            val l = mutableListOf<Any?>(); i++; ws()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (i < s.length) {
                l.add(value()); ws()
                if (i < s.length && s[i] == ',') { i++; continue }
                if (i < s.length && s[i] == ']') i++
                break
            }
            return l
        }
        fun str(): String {
            val sb = StringBuilder(); i++
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> if (i < s.length) when (val e = s[i++]) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                        'u' -> { if (i + 4 <= s.length) { sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: '?'); i += 4 } }
                        else -> sb.append(e)
                    }
                    else -> sb.append(c)
                }
            }
            return sb.toString()
        }
        fun num(): Double {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "-+.eE")) i++
            return s.substring(start, i).toDoubleOrNull() ?: 0.0
        }
    }
}
@Suppress("UNCHECKED_CAST")
fun Any?.asObj(): Map<String, Any?>? = this as? Map<String, Any?>
@Suppress("UNCHECKED_CAST")
fun Any?.asArr(): List<Any?>? = this as? List<Any?>
fun Map<String, Any?>?.optString(k: String): String = (this?.get(k) as? String) ?: ""
fun Map<String, Any?>?.optDouble(k: String, d: Double = 0.0): Double = (this?.get(k) as? Number)?.toDouble() ?: d
fun Map<String, Any?>?.optLong(k: String): Long = (this?.get(k) as? Number)?.toLong() ?: 0L

fun httpText(url: String, timeout: Int = 15000): String {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = timeout; c.readTimeout = timeout
    c.setRequestProperty("User-Agent", "Mozilla/5.0 hANDs-dB-desktop")
    return c.inputStream.bufferedReader(Charsets.UTF_8).readText()
}
fun httpJson(url: String): Any? = Json.parse(httpText(url))
fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
fun loadImage(url: String): BufferedImage? = try {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 15000; c.readTimeout = 15000
    c.setRequestProperty("User-Agent", "Mozilla/5.0")
    c.inputStream.use { ImageIO.read(it) }
} catch (e: Exception) { null }

/** Same hi-res cover candidates as Android: NetEase 2000, QQ 1200, Apple 3000,
 *  Spotify 640 max, YouTube maxres; foreground cover stays sharp. */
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
        url.contains("i.scdn.co") -> out += url.replace("ab67616d00004851", "ab67616d0000b273")
            .replace("ab67616d00001e02", "ab67616d0000b273").replace("ab67616d0000e02e", "ab67616d0000b273")
        url.contains("mzstatic.com") -> {
            out += url.replace(Regex("\\d+x\\d+bb"), "3000x3000bb")
            out += url.replace(Regex("\\d+x\\d+bb"), "1200x1200bb")
        }
        url.contains("ytimg.com") -> out += url.replace("hqdefault", "maxresdefault")
            .replace("mqdefault", "maxresdefault").replace("sddefault", "maxresdefault")
    }
    out += url
    return out.distinct()
}
fun loadCover(url: String): BufferedImage? {
    var best: BufferedImage? = null
    for (u in hiResCoverUrls(url)) {
        val img = loadImage(u) ?: continue
        if (best == null || img.width > best.width) best = img
        if (img.width >= 1000) break
    }
    return best
}

private val han = Regex("[\\u4e00-\\u9fff]")
fun mostlyHan(s: String): Boolean {
    val h = han.findAll(s).count()
    val o = Regex("[A-Za-z\\u3040-\\u30ff\\uac00-\\ud7af]").findAll(s).count()
    return h > 0 && h >= o
}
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
        if (last != null && abs(c.t - last.t) <= 0.05) {
            if (c.en == last.en) { if (last.zh.isEmpty()) last.zh = c.zh; continue }
            if (han.containsMatchIn(c.en) && !han.containsMatchIn(last.en) && last.zh.isEmpty()) { last.zh = c.en; continue }
            if (han.containsMatchIn(last.en) && !han.containsMatchIn(c.en) && c.zh.isEmpty()) { c.zh = last.en; merged[merged.size - 1] = c; continue }
        }
        merged.add(c)
    }
    buildWords(merged)
    return merged
}

fun buildWords(cues: List<Cue>, preserve: Boolean = false) {
    for (i in cues.indices) {
        val c = cues[i]
        if (preserve && c.words.isNotEmpty()) continue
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
            val o = httpJson("https://open.spotify.com/oembed?url=${enc(input)}").asObj()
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
                val r = httpJson("https://itunes.apple.com/lookup?id=$id&country=US").asObj()
                    ?.get("results").asArr()?.firstOrNull().asObj()
                if (r != null) {
                    song.title = r.optString("trackName"); song.artist = r.optString("artistName")
                    song.coverUrl = r.optString("artworkUrl100").replace("100x100", "3000x3000")
                    song.duration = r.optLong("trackTimeMillis") / 1000.0
                }
            }
            fillLrclib(song)
        }
        input.contains("youtube.com") || input.contains("youtu.be") -> {
            val o = httpJson("https://www.youtube.com/oembed?format=json&url=${enc(input)}").asObj()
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
        else -> {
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
    val info = httpJson(meting(server, "song", id)).asArr()?.firstOrNull().asObj()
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
                if (artist.isNotEmpty()) "&artist_name=${enc(artist)}" else "").asArr()
                ?: return emptyList()
            return arr.mapNotNull { item ->
                val r = item.asObj() ?: return@mapNotNull null
                SameNameCandidate(
                    artist = r.optString("artistName"), album = r.optString("albumName"),
                    duration = r.optDouble("duration"),
                    syncedLyrics = r.optString("syncedLyrics"),
                    plainLyrics = r.optString("plainLyrics"))
            }
        }
        // Known artist: exact search first (pick never regresses), then
        // title-only search collects ALL same-name singers for the menu.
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
        val r = httpJson("https://itunes.apple.com/search?term=${enc(term)}&entity=song&limit=5").asObj()
            ?.get("results").asArr()?.firstOrNull().asObj() ?: return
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
        val arr = httpJson(url).asArr() ?: return
        val sb = StringBuilder()
        arr.firstOrNull().asArr()?.forEach { seg -> sb.append(seg.asArr()?.firstOrNull() as? String ?: "") }
        val lines = sb.toString().split("\n")
        if (lines.size == need.size) need.forEachIndexed { i, c -> c.zh = lines[i].trim() }
    } catch (e: Exception) { }
}

fun transCoverage(song: Song): String {
    if (song.cues.isEmpty()) return "无歌词"
    val have = song.cues.count { it.zh.isNotEmpty() }
    return "翻译覆盖 $have/${song.cues.size} 行"
}

fun parseSRT(text: String): MutableList<Cue> {
    val out = mutableListOf<Cue>()
    val re = Regex("(\\d+):(\\d+):(\\d+)[,.](\\d+)\\s*-->")
    for (b in text.split(Regex("\\r?\\n\\s*\\r?\\n"))) {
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

fun importLyrics(text: String, duration: Double): MutableList<Cue> = when {
    text.contains("-->") -> parseSRT(text)
    Regex("\\[\\d+:\\d+").containsMatchIn(text) -> parseLRC(text)
    else -> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val dur = if (duration > 0) duration else 240.0
        val step = maxOf(2.0, (dur - 15) / maxOf(1, lines.size))
        lines.mapIndexed { i, s -> val (en, zh) = splitTrans(s); Cue(5 + i * step, en, zh) }
            .toMutableList().also { buildWords(it) }
    }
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

/** Concise AI copy, same format as Android: one title, two short paragraphs, tags. */
fun pollinationsCopy(song: Song, ai: AiConfig? = null): String {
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

        要求：标题只给一个，钩子诗意但像人话、贴曲风和歌词；简介两段加起来中不溜，不要营销腔；歌手背景不确定的不要编；标签一行 5 到 6 个。
        歌曲：《${song.title}》 歌手：${song.artist} 专辑：${song.album.ifBlank { "未知" }}
        歌词节选：$lyrics
    """.trimIndent()
    val raw = aiText(ai, prompt)
    return raw.lines().map { line ->
        line.trim().removePrefix("```").removePrefix("简介：").removePrefix("简介:")
            .removePrefix("标签：").removePrefix("标签:").trim()
    }.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
}

data class PlaylistTrack(val title: String, val artist: String, val coverUrl: String = "", val duration: Double = 0.0)
fun fetchPlaylist(inputRaw: String): Pair<String, List<PlaylistTrack>> {
    val input = inputRaw.trim()
    val tracks = mutableListOf<PlaylistTrack>()
    var name = "歌单"
    when {
        input.contains("163.com") || input.contains("163cn.tv") -> {
            val id = Regex("(?:playlist\\?id=|playlist/|id=)(\\d{5,})").find(input)?.groupValues?.get(1)
                ?: throw Exception("没识别到网易云歌单 ID")
            val arr = httpJson(meting("netease", "playlist", id)).asArr()
                ?: throw Exception("歌单为空或不公开")
            for (item in arr) {
                val o = item.asObj() ?: continue
                val t = o.optString("name").ifEmpty { o.optString("title") }
                if (t.isNotEmpty()) tracks.add(PlaylistTrack(t, o.optString("artist"), o.optString("pic"), o.optDouble("duration")))
            }
        }
        input.contains("qq.com") -> {
            val id = Regex("(?:dissid=|playlist/|id=)(\\d{5,})").find(input)?.groupValues?.get(1)
                ?: throw Exception("没识别到 QQ 歌单 ID")
            val arr = httpJson(meting("tencent", "playlist", id)).asArr()
                ?: throw Exception("歌单为空或不公开")
            for (item in arr) {
                val o = item.asObj() ?: continue
                val t = o.optString("name").ifEmpty { o.optString("title") }
                if (t.isNotEmpty()) tracks.add(PlaylistTrack(t, o.optString("artist"), o.optString("pic"), o.optDouble("duration")))
            }
        }
        input.contains("open.spotify.com") -> {
            val id = Regex("playlist/([A-Za-z0-9]+)").find(input)?.groupValues?.get(1)
                ?: throw Exception("没识别到 Spotify 歌单 ID")
            try {
                name = httpJson("https://open.spotify.com/oembed?url=${enc(input)}").asObj()
                    .optString("title").ifEmpty { name }
            } catch (e: Exception) { }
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

/** Local audio probe/decode via ffmpeg (desktop only). Returns wav file for
 *  playback + envelope; original file is kept untouched for export. */
object Ffmpeg {
    /** Bundled-first lookup: portable package ships ffmpeg/ next to the exe,
     *  so no system ffmpeg/PATH is needed. Falls back to PATH. */
    fun bin(name: String): String {
        val exe = if (System.getProperty("os.name").lowercase().contains("win")) "$name.exe" else name
        val roots = mutableListOf<File>()
        System.getenv("HANDSDB_FFMPEG_DIR")?.let { roots += File(it) }
        try {
            val loc = File(Ffmpeg::class.java.protectionDomain.codeSource.location.toURI())
            roots += if (loc.isDirectory) loc else loc.parentFile
        } catch (e: Exception) {}
        roots += File(System.getProperty("user.dir"))
        for (r in roots) for (sub in listOf("", "ffmpeg", "bin")) {
            val f = if (sub.isEmpty()) File(r, exe) else File(File(r, sub), exe)
            if (f.isFile) return f.absolutePath
        }
        return name
    }
    fun available(): Boolean = try {
        ProcessBuilder(bin("ffmpeg"), "-version").redirectErrorStream(true).start()
            .also { it.inputStream.readBytes(); it.waitFor() }.exitValue() == 0
    } catch (e: Exception) { false }

    fun durationSec(file: File): Double {
        // ffprobe if present, else parse `ffmpeg -i` stderr (portable bundle
        // ships only ffmpeg.exe to halve size).
        try {
            val p = ProcessBuilder(bin("ffprobe"), "-v", "error", "-show_entries", "format=duration",
                "-of", "csv=p=0", file.absolutePath).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim(); p.waitFor()
            out.toDoubleOrNull()?.let { if (it > 0) return it }
        } catch (e: Exception) {}
        return try {
            val p = ProcessBuilder(bin("ffmpeg"), "-i", file.absolutePath)
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText(); p.waitFor()
            val m = Regex("Duration: (\\d+):(\\d+):([\\d.]+)").find(out)
            if (m == null) 0.0 else m.groupValues[1].toDouble() * 3600 +
                m.groupValues[2].toDouble() * 60 + m.groupValues[3].toDouble()
        } catch (e: Exception) { 0.0 }
    }

    /** Decode to 16-bit PCM wav (44.1k stereo) for javax.sound playback. */
    fun decodeToWav(src: File, dst: File): Boolean {
        return try {
            val p = ProcessBuilder(bin("ffmpeg"), "-y", "-v", "error", "-i", src.absolutePath,
                "-vn", "-ac", "2", "-ar", "44100", "-c:a", "pcm_s16le", dst.absolutePath)
                .redirectErrorStream(true).start()
            p.inputStream.readBytes(); p.waitFor() == 0 && dst.exists()
        } catch (e: Exception) { false }
    }

    /** Extract a mid frame from a video file (real-footage video sources). */
    fun extractFrame(video: File): BufferedImage? {
        val out = File.createTempFile("frame", ".jpg")
        return try {
            val dur = durationSec(video)
            val at = if (dur > 2) dur / 2 else 0.5
            val p = ProcessBuilder(bin("ffmpeg"), "-y", "-v", "error", "-ss", at.toString(),
                "-i", video.absolutePath, "-frames:v", "1", "-vf", "scale=1280:-2",
                out.absolutePath).redirectErrorStream(true).start()
            p.inputStream.readBytes()
            if (p.waitFor() == 0 && out.exists() && out.length() > 0) ImageIO.read(out) else null
        } catch (e: Exception) { null } finally { out.delete() }
    }

    /** Extract a looping frame sequence from a real video file (AI MV
     *  per-line video): [fps] frames/s from 0.5s in, at most [maxFrames],
     *  scaled to [width]. Empty when ffmpeg is unavailable/fails. */
    fun extractFrames(video: File, fps: Int = 6, maxFrames: Int = 18,
                      width: Int = 720): List<BufferedImage> {
        val dir = try {
            java.nio.file.Files.createTempDirectory("handsdb-frames").toFile()
        } catch (e: Exception) { return emptyList() }
        return try {
            val p = ProcessBuilder(bin("ffmpeg"), "-y", "-v", "error",
                "-ss", "0.5", "-i", video.absolutePath,
                "-vf", "fps=$fps,scale=$width:-2", "-frames:v", maxFrames.toString(),
                File(dir, "f-%03d.jpg").absolutePath)
                .redirectErrorStream(true).start()
            p.inputStream.readBytes()
            if (p.waitFor() != 0) return emptyList()
            (dir.listFiles { f -> f.name.endsWith(".jpg") } ?: emptyArray())
                .sortedBy { it.name }
                .mapNotNull { try { ImageIO.read(it) } catch (e: Exception) { null } }
        } catch (e: Exception) { emptyList() }
        finally { dir.listFiles()?.forEach { it.delete() }; dir.delete() }
    }

    /** RMS envelope at 100 Hz from decoded wav bytes (for spectrum bars). */
    fun envelope(wav: File): FloatArray {
        return try {
            val bytes = wav.readBytes()
            // skip WAV header chunks to data
            var off = 12
            while (off + 8 < bytes.size) {
                val id = String(bytes, off, 4, Charsets.US_ASCII)
                val size = (bytes[off + 4].toInt() and 0xff) or ((bytes[off + 5].toInt() and 0xff) shl 8) or
                    ((bytes[off + 6].toInt() and 0xff) shl 16) or ((bytes[off + 7].toInt() and 0xff) shl 24)
                if (id == "data") { off += 8; break }
                off += 8 + size + (size % 2)
            }
            val frames = (bytes.size - off) / 4 // stereo s16
            val per = 441 // 44100/100
            val n = maxOf(1, frames / per)
            FloatArray(n) { i ->
                var sum = 0.0; var cnt = 0
                var f = i * per
                while (f < minOf(frames, (i + 1) * per)) {
                    val idx = off + f * 4
                    val v = ((bytes[idx + 1].toInt() shl 8) or (bytes[idx].toInt() and 0xff)).toShort() / 32768.0
                    sum += v * v; cnt++; f += 7
                }
                kotlin.math.sqrt(sum / maxOf(1, cnt)).toFloat()
            }
        } catch (e: Exception) { FloatArray(0) }
    }
}

/** Search candidate (artist/song picker): ALL iTunes results, not just few. */
data class Candidate(val title: String, val artist: String, val album: String,
                     val coverUrl: String, val duration: Double)
fun searchCandidates(query: String): List<Candidate> {
    val url = "https://itunes.apple.com/search?term=${enc(query)}&entity=song&limit=50&country=US"
    val results = Json.parse(httpText(url)).asObj()?.get("results").asArr() ?: return emptyList()
    val out = mutableListOf<Candidate>()
    for (r in results) {
        val o = r.asObj(); val t = o.optString("trackName")
        if (t.isEmpty()) continue
        out.add(Candidate(t, o.optString("artistName"), o.optString("collectionName"),
            o.optString("artworkUrl100").replace("100x100", "3000x3000"),
            o.optLong("trackTimeMillis") / 1000.0))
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
/** Candidate display: 歌手1,歌手2_《专辑》 */
fun candidateSub(c: Candidate): String =
    c.artist.replace(" & ", ",").replace("、", ",") +
        if (c.album.isNotBlank()) "_《${c.album}》" else ""
