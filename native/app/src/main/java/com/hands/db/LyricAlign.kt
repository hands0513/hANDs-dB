package com.hands.db

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 批次B·借鉴点3：歌词逐字对齐编辑。
 *
 * 1) Tap sync：播放时逐句 / 逐字点按打点（[TapSyncSession]，带撤销栈与
 *    反应时间补偿；未打到的字在已打锚点之间按字长插值）。
 * 2) Enhanced LRC（A2 扩展）导入/导出：行首 `[mm:ss.xx]` + 逐字
 *    `<mm:ss.xx>字` 标签，与 Word 模型无损互转；普通 LRC 仍走 Core.parseLRC。
 *
 * 纯逻辑层，不碰 UI / Render；MainActivity 只做按钮接入。
 */

// ---------------------------------------------------------------- tokens

/** Split a lyric line into tap/karaoke tokens: CJK/kana/hangul lines go
 *  per-character, spaced lines per-word. Mirrors buildWords() but also
 *  handles Japanese/Korean lines that mostlyHan() would leave whole. */
fun lyricTokens(text: String): List<String> {
    val t = text.trim()
    if (t.isEmpty()) return emptyList()
    val spaced = t.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (spaced.size > 1) return spaced
    val cjk = t.count { isCjk(it) || it.code in 0x3040..0x30FF || it.code in 0xAC00..0xD7AF }
    return if (cjk >= max(2, t.length / 2)) t.filter { !it.isWhitespace() }.map { it.toString() }
           else spaced
}

// ---------------------------------------------------------------- tap sync

enum class TapSyncMode { LINE, WORD }

/**
 * Sequential tap-sync state machine over [cues] (mutated in place).
 *
 * LINE: each tap stamps the current cue's start. WORD: each tap stamps the
 * current token; the first token of a cue also stamps cue.t, and tokens the
 * user skips are interpolated between tapped anchors when the cue closes.
 * [reactionSec] is subtracted from every tap (human reaction lag, same
 * 0.12s the old line-tap UI used). Undo restores the exact pre-tap state.
 */
class TapSyncSession(
    val cues: MutableList<Cue>,
    val mode: TapSyncMode = TapSyncMode.WORD,
    val reactionSec: Double = 0.12
) {
    var cueIdx = 0; private set
    var wordIdx = 0; private set
    val done: Boolean get() = cueIdx >= cues.size
    val totalTaps: Int get() =
        if (mode == TapSyncMode.LINE) cues.size else cues.sumOf { lyricTokens(it.en).size }
    var tapsDone = 0; private set

    // anchors[cueIdx][wordIdx] = tapped start time (WORD mode)
    private val anchors = HashMap<Int, MutableMap<Int, Double>>()
    private data class Snapshot(val cueIdx: Int, val wordIdx: Int, val tapsDone: Int,
                                val times: List<Double>, val words: List<List<Word>>,
                                val anchors: Map<Int, Map<Int, Double>>)
    private val undoStack = ArrayDeque<Snapshot>()

    fun currentCue(): Cue? = cues.getOrNull(cueIdx)
    fun currentToken(): String? =
        if (mode == TapSyncMode.WORD) currentCue()?.let { lyricTokens(it.en).getOrNull(wordIdx) } else null

    /** "第 3/40 句 · 第 2/7 字「x」" style progress for the tap button. */
    fun progressText(): String {
        val cue = currentCue() ?: return "点按对齐完成 · 共 $tapsDone 次打点"
        return if (mode == TapSyncMode.LINE) "逐句打点 ${cueIdx + 1}/${cues.size}：${cue.en}"
        else {
            val toks = lyricTokens(cue.en)
            "逐字打点 ${cueIdx + 1}/${cues.size} 句 · ${wordIdx + 1}/${toks.size} 字" +
                "「${toks.getOrNull(wordIdx) ?: ""}」 ${cue.en}"
        }
    }

    private fun snapshot() = Snapshot(cueIdx, wordIdx, tapsDone,
        cues.map { it.t }, cues.map { it.words },
        anchors.mapValues { it.value.toMap() })

    /** Stamp the current line/token at playback time [nowSec].
     *  Returns true when the whole song is finished. */
    fun tap(nowSec: Double): Boolean {
        val cue = currentCue() ?: return true
        undoStack.addLast(snapshot())
        val t = max(0.0, nowSec - reactionSec)
        tapsDone++
        if (mode == TapSyncMode.LINE) {
            cue.t = t; cueIdx++
        } else {
            val toks = lyricTokens(cue.en)
            if (toks.isEmpty()) { cue.t = t; cueIdx++; wordIdx = 0; return finishIfDone() }
            anchors.getOrPut(cueIdx) { HashMap() }[wordIdx] = t
            if (wordIdx == 0) cue.t = t
            wordIdx++
            if (wordIdx >= toks.size) { materialize(cueIdx); cueIdx++; wordIdx = 0 }
        }
        return finishIfDone()
    }

    /** Skip current line/token without stamping (token gets interpolated). */
    fun skip(): Boolean {
        if (done) return true
        undoStack.addLast(snapshot())
        if (mode == TapSyncMode.LINE) cueIdx++
        else {
            val toks = lyricTokens(currentCue()!!.en)
            wordIdx++
            if (wordIdx >= toks.size) { materialize(cueIdx); cueIdx++; wordIdx = 0 }
        }
        return finishIfDone()
    }

    fun undo(): Boolean {
        val s = undoStack.removeLastOrNull() ?: return false
        cueIdx = s.cueIdx; wordIdx = s.wordIdx; tapsDone = s.tapsDone
        cues.forEachIndexed { i, c -> c.t = s.times[i]; c.words = s.words[i] }
        anchors.clear(); s.anchors.forEach { (k, v) -> anchors[k] = v.toMutableMap() }
        return true
    }

    fun reset() {
        while (undo()) { /* unwind to the original timing */ }
        cueIdx = 0; wordIdx = 0; tapsDone = 0; anchors.clear()
    }

    private fun finishIfDone(): Boolean {
        if (!done) return false
        if (mode == TapSyncMode.WORD) cues.indices.forEach { materialize(it) }
        // Keep cue order (user tapped in order) but enforce monotonic starts.
        var prev = 0.0
        for (c in cues) { if (c.t < prev) c.t = prev; prev = c.t + 0.05 }
        if (mode == TapSyncMode.LINE) buildWords(cues)
        else cues.forEach { c -> // word ends follow the next word / cue
            c.words = c.words.mapIndexed { i, w ->
                val next = c.words.getOrNull(i + 1)?.start
                Word(w.text, w.start, max(w.start + 0.03, next ?: w.end))
            }
        }
        return true
    }

    /** Turn tapped anchors of one cue into full word timings. Untapped
     *  tokens interpolate by token length between anchors; head/tail
     *  extrapolate at the cue's average token pace. */
    private fun materialize(ci: Int) {
        val cue = cues.getOrNull(ci) ?: return
        val toks = lyricTokens(cue.en)
        if (toks.isEmpty()) { cue.words = emptyList(); return }
        val a = anchors[ci].orEmpty()
        if (a.isEmpty()) return // untouched cue: keep existing words
        val cueEnd = cues.getOrNull(ci + 1)?.t?.takeIf { it > cue.t } ?: (cue.t + 4.0)
        val starts = DoubleArray(toks.size) { Double.NaN }
        a.forEach { (wi, t) -> if (wi in toks.indices) starts[wi] = t }
        val known = toks.indices.filter { !starts[it].isNaN() }
        // head: walk back from first anchor
        val first = known.first()
        if (first > 0) {
            val pace = tokenPace(toks, starts, known, cueEnd)
            var t = starts[first]
            for (i in first - 1 downTo 0) { t -= pace * toks[i].length.coerceAtLeast(1); starts[i] = t }
            cue.t = max(0.0, starts[0])
        }
        // gaps between anchors: length-weighted interpolation
        for (k in 0 until known.size - 1) {
            val i0 = known[k]; val i1 = known[k + 1]
            if (i1 - i0 <= 1) continue
            val total = (i0 until i1).sumOf { toks[it].length.coerceAtLeast(1) }.toDouble()
            var acc = starts[i0]
            for (i in i0 + 1 until i1) {
                acc += (starts[i1] - starts[i0]) * toks[i].length.coerceAtLeast(1) / total
                starts[i] = acc
            }
        }
        // tail: spread to cue end, but never slower than 0.6s/token
        val last = known.last()
        if (last < toks.size - 1) {
            val span = min(cueEnd - starts[last], 0.6 * (toks.size - last))
                .coerceAtLeast(0.15 * (toks.size - last))
            val total = (last until toks.size).sumOf { toks[it].length.coerceAtLeast(1) }.toDouble()
            var acc = starts[last]
            for (i in last + 1 until toks.size) {
                acc += span * toks[i].length.coerceAtLeast(1) / total
                starts[i] = acc
            }
        }
        // monotonic, min gap
        for (i in 1 until starts.size) if (starts[i] < starts[i - 1] + 0.03) starts[i] = starts[i - 1] + 0.03
        cue.words = toks.mapIndexed { i, tok ->
            Word(tok, starts[i], if (i + 1 < toks.size) starts[i + 1] else max(starts[i] + 0.2, min(cueEnd, starts[i] + 1.2)))
        }
        cue.t = starts[0]
    }

    private fun tokenPace(toks: List<String>, starts: DoubleArray,
                          known: List<Int>, cueEnd: Double): Double {
        if (known.size >= 2) {
            val i0 = known.first(); val i1 = known.last()
            val chars = (i0 until i1).sumOf { toks[it].length.coerceAtLeast(1) }
            if (chars > 0 && starts[i1] > starts[i0]) return (starts[i1] - starts[i0]) / chars
        }
        val total = toks.sumOf { it.length.coerceAtLeast(1) }.coerceAtLeast(1)
        return ((cueEnd - starts[known.first()]).coerceIn(0.5, 8.0)) / total
    }
}

/** Sanity issues in existing word timings (for export preflight / editor). */
fun wordTimingIssues(cues: List<Cue>): List<String> {
    val out = mutableListOf<String>()
    cues.forEachIndexed { i, c ->
        if (c.words.isEmpty()) return@forEachIndexed
        if (c.words.any { it.end < it.start }) out += "第 ${i + 1} 句有字结束早于开始"
        if (c.words.zipWithNext().any { (a, b) -> b.start < a.start - 0.001 })
            out += "第 ${i + 1} 句逐字时间倒序"
        if (abs(c.words.first().start - c.t) > 1.0)
            out += "第 ${i + 1} 句首字与句首差 ${"%.1f".format(abs(c.words.first().start - c.t))}s"
    }
    return out
}

// ---------------------------------------------------------------- Enhanced LRC

private val lrcTagRe = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\]")
private val wordTagRe = Regex("<(\\d+):(\\d+(?:\\.\\d+)?)>")
private val metaRe = Regex("^\\[(ti|ar|al|by|offset):([^\\]]*)\\]\\s*$", RegexOption.IGNORE_CASE)

fun isEnhancedLrc(text: String): Boolean = wordTagRe.containsMatchIn(text)

private fun tagSec(m: MatchResult) = m.groupValues[1].toInt() * 60 + m.groupValues[2].toDouble()

/**
 * Parse Enhanced LRC (A2): `[mm:ss.xx]<mm:ss.xx>word <mm:ss.xx>word…`.
 * Also tolerates plain lines mixed in (word timings interpolated later by
 * buildWords(preserve=true)), `[offset:±ms]` (positive = lyrics earlier,
 * per LRC spec), and a translation line sharing the timestamp.
 * Returns cues with real per-word starts preserved.
 */
fun parseEnhancedLrc(text: String): MutableList<Cue> {
    var offsetMs = 0.0
    val out = mutableListOf<Cue>()
    for (raw in text.split(Regex("\\r?\\n"))) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        metaRe.find(line)?.let { m ->
            if (m.groupValues[1].equals("offset", true))
                offsetMs = m.groupValues[2].trim().toDoubleOrNull() ?: 0.0
            return@let
        }
        val lineTags = lrcTagRe.findAll(line).toList()
        if (lineTags.isEmpty()) continue
        val body = line.substring(lineTags.last().range.last + 1)
        val wordTags = wordTagRe.findAll(body).toList()
        for (lt in lineTags) {
            val t0 = max(0.0, tagSec(lt) - offsetMs / 1000.0)
            // repeated line (multiple line tags): shift word tags along
            val shift = tagSec(lt) - tagSec(lineTags.first())
            if (wordTags.isEmpty()) {
                val txt = body.trim()
                if (txt.isEmpty()) continue
                val (en, zh) = splitTrans(txt)
                out += Cue(t0, en, zh)
            } else {
                val words = mutableListOf<Word>()
                val sb = StringBuilder()
                var prevTrailingSpace = false
                wordTags.forEachIndexed { i, wt ->
                    val segEnd = wordTags.getOrNull(i + 1)?.range?.first ?: body.length
                    val seg = body.substring(wt.range.last + 1, segEnd)
                    val tok = seg.trim()
                    if (tok.isNotEmpty()) {
                        if (sb.isNotEmpty() && (prevTrailingSpace ||
                                seg.firstOrNull()?.isWhitespace() == true)) sb.append(' ')
                        sb.append(tok)
                        prevTrailingSpace = seg.lastOrNull()?.isWhitespace() == true
                        words += Word(tok, max(0.0, tagSec(wt) + shift - offsetMs / 1000.0), 0.0)
                    }
                }
                // text before the first word tag (rare) joins the first token
                val head = body.substring(0, wordTags.first().range.first).trim()
                val en = (if (head.isNotEmpty()) "$head " else "") + sb.toString()
                if (en.isBlank()) continue
                val (enClean, zh) = splitTrans(en)
                out += Cue(words.firstOrNull()?.start ?: t0, enClean, zh, words)
            }
        }
    }
    out.sortBy { it.t }
    // merge same-timestamp translation lines (same rule as parseLRC)
    val merged = mutableListOf<Cue>()
    for (c in out) {
        val last = merged.lastOrNull()
        if (last != null && abs(c.t - last.t) <= 0.05 && c.words.isEmpty()) {
            if (c.en == last.en) { if (last.zh.isEmpty()) last.zh = c.zh; continue }
            if (last.zh.isEmpty() && mostlyHan(c.en) && !mostlyHan(last.en)) { last.zh = c.en; continue }
        }
        merged += c
    }
    // word ends: next word start; last word ends at next cue (capped)
    merged.forEachIndexed { i, c ->
        if (c.words.isEmpty()) return@forEachIndexed
        val cueEnd = merged.getOrNull(i + 1)?.t ?: (c.t + 4.0)
        c.words = c.words.mapIndexed { wi, w ->
            val end = c.words.getOrNull(wi + 1)?.start
                ?: min(max(w.start + 0.2, cueEnd), w.start + 2.0)
            Word(w.text, w.start, max(w.start + 0.03, end))
        }
    }
    buildWords(merged, preserve = true) // only fills lines lacking word tags
    return merged
}

private fun fmtLrcTag(t: Double, open: Char, close: Char): String {
    val ms = (max(0.0, t) * 1000).toLong()
    return "%c%02d:%02d.%02d%c".format(open, ms / 60000, ms % 60000 / 1000, ms % 1000 / 10, close)
}

/** Export Enhanced LRC: metadata + per-word `<mm:ss.xx>` tags; translation
 *  as a second plain line at the same timestamp (re-importable above). */
fun exportEnhancedLrc(cues: List<Cue>, offset: Double,
                      title: String = "", artist: String = ""): String {
    val sb = StringBuilder()
    if (title.isNotBlank()) sb.append("[ti:$title]\n")
    if (artist.isNotBlank()) sb.append("[ar:$artist]\n")
    sb.append("[by:hANDs#dB]\n")
    for (c in cues) {
        sb.append(fmtLrcTag(c.t + offset, '[', ']'))
        if (c.words.isNotEmpty()) {
            c.words.forEachIndexed { i, w ->
                if (i > 0 && needsSpace(c.words[i - 1].text, w.text)) sb.append(' ')
                sb.append(fmtLrcTag(w.start + offset, '<', '>')).append(w.text)
            }
        } else sb.append(c.en)
        sb.append('\n')
        if (c.zh.isNotBlank()) sb.append(fmtLrcTag(c.t + offset, '[', ']')).append(c.zh).append('\n')
    }
    return sb.toString()
}

private fun needsSpace(a: String, b: String): Boolean {
    val la = a.lastOrNull() ?: return false
    val fb = b.firstOrNull() ?: return false
    fun cjk(ch: Char) = isCjk(ch) || ch.code in 0x3040..0x30FF || ch.code in 0xAC00..0xD7AF
    return !cjk(la) && !cjk(fb) && fb !in ".,!?;:)]}%'\"’”、。！？；："
}
