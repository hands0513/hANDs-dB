package com.hands.db

import kotlin.math.*

// Pure (no Android / ONNX) lyric-alignment core: GPT-2 BPE encoding of the
// known lyrics, language-token choice, VAD region/window planning, and the
// monotonic DTW/sequence alignment between the free transcript and the cue
// words. Kept dependency-free so it can be unit-tested on a plain JVM.

// ---------------------------------------------------------------- BPE ------
/** GPT-2 byte-level BPE encoder (Whisper tokenizer: same vocab + merges). */
class BpeEncoder(
    private val vocab: Map<String, Int>,
    merges: List<Pair<String, String>>
) {
    private val ranks: Map<Pair<String, String>, Int> =
        merges.mapIndexed { i, p -> p to i }.toMap()
    private val cache = HashMap<String, List<Int>>()

    companion object {
        // byte -> unicode codepoint (GPT-2 bytes_to_unicode)
        val byteToChar: CharArray = run {
            val bs = mutableListOf<Int>()
            for (b in 33..126) bs.add(b)
            for (b in 161..172) bs.add(b)
            for (b in 174..255) bs.add(b)
            val cs = bs.toMutableList(); var n = 0
            for (b in 0..255) if (b !in bs) { bs.add(b); cs.add(256 + n); n++ }
            val out = CharArray(256)
            for (i in bs.indices) out[bs[i]] = cs[i].toChar()
            out
        }
        val charToByte: Map<Char, Int> =
            byteToChar.indices.associate { byteToChar[it] to it }

        // GPT-2 pre-tokenization pattern (as used by Whisper's tokenizer).
        val preToken = Regex(
            "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+"
        )

        fun parseMerges(text: String): List<Pair<String, String>> =
            text.lineSequence()
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .mapNotNull {
                    val parts = it.trim().split(Regex("\\s+"))
                    if (parts.size == 2) parts[0] to parts[1] else null
                }.toList()
    }

    fun encode(text: String): List<Int> {
        if (text.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        for (m in preToken.findAll(text)) {
            val piece = m.value
            val cached = cache[piece]
            if (cached != null) { out.addAll(cached); continue }
            val byteStr = buildString {
                for (b in piece.toByteArray(Charsets.UTF_8)) append(byteToChar[b.toInt() and 0xFF])
            }
            var symbols = byteStr.map { it.toString() }
            while (symbols.size > 1) {
                var bestRank = Int.MAX_VALUE; var bestPair: Pair<String, String>? = null
                for (i in 0 until symbols.size - 1) {
                    val r = ranks[symbols[i] to symbols[i + 1]] ?: continue
                    if (r < bestRank) { bestRank = r; bestPair = symbols[i] to symbols[i + 1] }
                }
                val pair = bestPair ?: break
                val merged = mutableListOf<String>(); var i = 0
                while (i < symbols.size) {
                    if (i < symbols.size - 1 && symbols[i] == pair.first && symbols[i + 1] == pair.second) {
                        merged.add(pair.first + pair.second); i += 2
                    } else { merged.add(symbols[i]); i++ }
                }
                symbols = merged
            }
            val ids = symbols.mapNotNull { vocab[it] }
            cache[piece] = ids
            out.addAll(ids)
        }
        return out
    }

    fun decode(ids: List<Int>, idToToken: Map<Int, String>): String {
        val bytes = mutableListOf<Byte>()
        for (id in ids) {
            if (id >= 50257) continue // special / timestamp tokens
            val tok = idToToken[id] ?: continue
            for (ch in tok) charToByte[ch]?.let { bytes.add(it.toByte()) }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}

// ------------------------------------------------------------ language -----
/**
 * Whisper language token from the lyric script.
 * Order in the multilingual vocab: en 50259, zh 50260, de 50261, es 50262,
 * ru 50263, ko 50264, fr 50265, ja 50266.
 */
fun langTokenFor(text: String): Int {
    var han = 0; var kana = 0; var hangul = 0
    for (ch in text) {
        when (ch.code) {
            in 0x4E00..0x9FFF, in 0x3400..0x4DBF -> han++
            in 0x3040..0x30FF, in 0x31F0..0x31FF -> kana++
            in 0xAC00..0xD7AF, in 0x1100..0x11FF -> hangul++
        }
    }
    return when {
        // Kana present in any real amount => Japanese (kanji would inflate han).
        kana >= 3 && kana * 4 >= han -> 50266 // ja
        hangul >= 3 && hangul >= han -> 50264 // ko
        han > 0 -> 50260 // zh
        kana > 0 -> 50266
        hangul > 0 -> 50264
        else -> 50259 // en
    }
}

fun isCjk(ch: Char): Boolean = ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF ||
    ch.code in 0x3040..0x30FF || ch.code in 0x31F0..0x31FF ||
    ch.code in 0xAC00..0xD7AF || ch.code in 0x1100..0x11FF

// ------------------------------------------------------- lyric units -------
/** One alignable unit: a CJK character, or a latin word. */
data class AlignUnit(
    val norm: String,          // normalized form used for matching
    val cueIdx: Int = -1,      // lyric side only
    val time: Double = 0.0,    // transcript side only (seconds)
    val conf: Double = 1.0     // transcript segment confidence 0..1
)

/** A display word of a cue (karaoke unit) and the align units it contains. */
data class DisplayWord(val text: String, val cueIdx: Int, val unitIdx: List<Int>)

fun normalizeUnit(s: String): String =
    s.lowercase().replace(Regex("[^a-z0-9\\u3400-\\u9fff\\u3040-\\u30ff\\uac00-\\ud7af]"), "")

/**
 * Split cue texts into display words + align units.
 * CJK-dominant cues: one display word per character (existing karaoke style).
 * Otherwise: whitespace words; hyphenated / slashed parts become separate units.
 */
fun lyricUnits(cueTexts: List<String>): Pair<List<AlignUnit>, List<DisplayWord>> {
    val units = mutableListOf<AlignUnit>()
    val words = mutableListOf<DisplayWord>()
    cueTexts.forEachIndexed { ci, text ->
        val cjk = text.count { isCjk(it) }
        val latin = text.count { it.isLetter() && !isCjk(it) }
        if (cjk > 0 && cjk >= latin) {
            for (ch in text) {
                if (ch.isWhitespace()) continue
                val idx = mutableListOf<Int>()
                if (isCjk(ch) || ch.isLetterOrDigit()) {
                    idx.add(units.size)
                    units.add(AlignUnit(normalizeUnit(ch.toString()), cueIdx = ci))
                }
                words.add(DisplayWord(ch.toString(), ci, idx))
            }
        } else {
            for (w in text.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
                val idx = mutableListOf<Int>()
                // split mixed word into CJK chars + latin runs
                var run = StringBuilder()
                fun flushRun() {
                    val n = normalizeUnit(run.toString())
                    if (n.isNotEmpty()) { idx.add(units.size); units.add(AlignUnit(n, cueIdx = ci)) }
                    run = StringBuilder()
                }
                for (ch in w) {
                    if (isCjk(ch)) { flushRun(); idx.add(units.size); units.add(AlignUnit(ch.toString(), cueIdx = ci)) }
                    else if (ch == '-' || ch == '/' || ch == '·') flushRun()
                    else run.append(ch)
                }
                flushRun()
                words.add(DisplayWord(w, ci, idx))
            }
        }
    }
    return units to words
}

/** Transcript text -> align units with proportional times inside the segment. */
fun transcriptUnits(text: String, start: Double, end: Double, conf: Double): List<AlignUnit> {
    val toks = mutableListOf<String>()
    var run = StringBuilder()
    fun flush() { if (run.isNotEmpty()) { toks.add(run.toString()); run = StringBuilder() } }
    for (ch in text) {
        when {
            isCjk(ch) -> { flush(); toks.add(ch.toString()) }
            ch.isLetterOrDigit() || ch == '\'' -> run.append(ch)
            else -> flush()
        }
    }
    flush()
    val norms = toks.map { normalizeUnit(it) }.filter { it.isNotEmpty() }
    if (norms.isEmpty()) return emptyList()
    val span = max(0.05, end - start)
    val total = norms.sumOf { max(1, it.length) }.toDouble()
    var acc = start
    return norms.map { n ->
        val d = span * max(1, n.length) / total
        // unit time = its start (cue/word starts are what we align)
        AlignUnit(n, time = acc, conf = conf).also { acc += d }
    }
}

// ----------------------------------------------------------------- DTW -----
fun editSimilarity(a: String, b: String): Double {
    if (a == b) return 1.0
    if (a.isEmpty() || b.isEmpty()) return 0.0
    // CJK single chars: exact or nothing (edit distance is meaningless).
    if (a.length == 1 && b.length == 1) return 0.0
    val prev = IntArray(b.length + 1) { it }
    val cur = IntArray(b.length + 1)
    for (i in 1..a.length) {
        cur[0] = i
        for (j in 1..b.length) {
            cur[j] = min(
                min(prev[j] + 1, cur[j - 1] + 1),
                prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
            )
        }
        cur.copyInto(prev)
    }
    return 1.0 - prev[b.length].toDouble() / max(a.length, b.length)
}

data class DtwResult(
    val unitTimes: DoubleArray,   // per lyric unit (matched or interpolated)
    val unitConf: DoubleArray,    // 0..1, 0 = interpolated/unmatched
    val matched: BooleanArray,
    val cueTimes: DoubleArray,    // per cue start
    val cueConf: DoubleArray      // per cue 0..1
)

/**
 * Global monotonic alignment (Needleman-Wunsch) of lyric units against
 * transcript units. Match reward from edit similarity, weak time prior from
 * the original cue times (disambiguates repeated choruses without forcing
 * badly-wrong original times), gaps allowed on both sides (ad-libs in the
 * transcript, unsung / unrecognized lyric words).
 */
fun dtwAlign(
    lyric: List<AlignUnit>,
    transcript: List<AlignUnit>,
    cueCount: Int,
    originalCueTimes: DoubleArray
): DtwResult {
    val n = lyric.size; val m = transcript.size
    val unitTimes = DoubleArray(n) { originalCueTimes.getOrElse(lyric[it].cueIdx) { 0.0 } }
    val unitConf = DoubleArray(n)
    val matched = BooleanArray(n)
    if (n == 0 || m == 0) {
        return DtwResult(unitTimes, unitConf, matched,
            DoubleArray(cueCount) { originalCueTimes.getOrElse(it) { 0.0 } }, DoubleArray(cueCount))
    }
    val gap = -0.72
    val cols = m + 1
    val score = FloatArray((n + 1) * cols)
    val back = ByteArray((n + 1) * cols) // 1=diag 2=up(lyric gap) 3=left(transcript gap)
    for (i in 1..n) { score[i * cols] = (i * gap).toFloat(); back[i * cols] = 2 }
    for (j in 1..m) { score[j] = (j * gap).toFloat(); back[j] = 3 }
    for (i in 1..n) {
        val lu = lyric[i - 1]
        val origT = originalCueTimes.getOrElse(lu.cueIdx) { 0.0 }
        val rowBase = i * cols; val prevBase = (i - 1) * cols
        for (j in 1..m) {
            val tu = transcript[j - 1]
            val sim = editSimilarity(lu.norm, tu.norm)
            val matchScore = if (sim >= 0.55) {
                // reward scaled by similarity + transcript confidence,
                // minus a weak prior for drifting far from the original time
                (2.0 * sim - 0.25) * (0.55 + 0.45 * tu.conf) -
                    0.02 * min(30.0, abs(tu.time - origT))
            } else -1.15 // substitution of unrelated words: worse than a gap pair-ish
            val diag = score[prevBase + j - 1] + matchScore
            val up = score[prevBase + j] + gap
            val left = score[rowBase + j - 1] + gap
            when {
                diag >= up && diag >= left -> { score[rowBase + j] = diag.toFloat(); back[rowBase + j] = 1 }
                up >= left -> { score[rowBase + j] = up.toFloat(); back[rowBase + j] = 2 }
                else -> { score[rowBase + j] = left.toFloat(); back[rowBase + j] = 3 }
            }
        }
    }
    var i = n; var j = m
    while (i > 0 && j > 0) {
        when (back[i * cols + j].toInt()) {
            1 -> {
                val sim = editSimilarity(lyric[i - 1].norm, transcript[j - 1].norm)
                if (sim >= 0.55) {
                    matched[i - 1] = true
                    unitTimes[i - 1] = transcript[j - 1].time
                    unitConf[i - 1] = sim * (0.5 + 0.5 * transcript[j - 1].conf)
                }
                i--; j--
            }
            2 -> i--
            else -> j--
        }
    }
    // Interpolate unmatched units between matched anchors; extrapolate the
    // ends keeping the original relative offsets from the nearest anchor.
    val anchors = (0 until n).filter { matched[it] }
    if (anchors.isNotEmpty()) {
        val first = anchors.first(); val last = anchors.last()
        val shiftFirst = unitTimes[first] - originalCueTimes.getOrElse(lyric[first].cueIdx) { 0.0 }
        val shiftLast = unitTimes[last] - originalCueTimes.getOrElse(lyric[last].cueIdx) { 0.0 }
        for (k in 0 until first) {
            // original time + shift, but never past the anchor
            val orig = originalCueTimes.getOrElse(lyric[k].cueIdx) { 0.0 }
            unitTimes[k] = min(unitTimes[first] - 0.05 * (first - k), orig + shiftFirst)
        }
        for (k in last + 1 until n) {
            val orig = originalCueTimes.getOrElse(lyric[k].cueIdx) { 0.0 }
            unitTimes[k] = max(unitTimes[last] + 0.05 * (k - last), orig + shiftLast)
        }
        var a = 0
        while (a < anchors.size - 1) {
            val s = anchors[a]; val e = anchors[a + 1]
            for (k in s + 1 until e) {
                val f = (k - s).toDouble() / (e - s)
                unitTimes[k] = unitTimes[s] + (unitTimes[e] - unitTimes[s]) * f
            }
            a++
        }
    }
    // Monotonic clamp on unit times.
    for (k in 1 until n) if (unitTimes[k] < unitTimes[k - 1] + 0.02) unitTimes[k] = unitTimes[k - 1] + 0.02
    if (n > 0 && unitTimes[0] < 0) unitTimes[0] = 0.0

    val cueTimes = DoubleArray(cueCount) { originalCueTimes.getOrElse(it) { 0.0 } }
    val cueConf = DoubleArray(cueCount)
    val cueUnitCount = IntArray(cueCount); val cueConfSum = DoubleArray(cueCount)
    val cueFirstUnit = IntArray(cueCount) { -1 }
    lyric.forEachIndexed { idx, u ->
        if (u.cueIdx in 0 until cueCount) {
            cueUnitCount[u.cueIdx]++; cueConfSum[u.cueIdx] += unitConf[idx]
            if (cueFirstUnit[u.cueIdx] < 0) cueFirstUnit[u.cueIdx] = idx
        }
    }
    for (c in 0 until cueCount) {
        if (cueFirstUnit[c] >= 0) {
            cueTimes[c] = unitTimes[cueFirstUnit[c]]
            cueConf[c] = if (cueUnitCount[c] > 0) cueConfSum[c] / cueUnitCount[c] else 0.0
        }
    }
    // Cues with no units (punctuation only): interpolate between neighbours.
    for (c in 0 until cueCount) {
        if (cueFirstUnit[c] >= 0) continue
        val prevC = (c - 1 downTo 0).firstOrNull { cueFirstUnit[it] >= 0 }
        val nextC = (c + 1 until cueCount).firstOrNull { cueFirstUnit[it] >= 0 }
        cueTimes[c] = when {
            prevC != null && nextC != null -> (cueTimes[prevC] + cueTimes[nextC]) / 2
            prevC != null -> cueTimes[prevC] + 2.0
            nextC != null -> max(0.0, cueTimes[nextC] - 2.0)
            else -> cueTimes[c]
        }
    }
    return DtwResult(unitTimes, unitConf, matched, cueTimes, cueConf)
}

// ----------------------------------------------------------------- VAD -----
data class Region(val start: Double, val end: Double)

/** RBJ biquad (used as a simple bandpass: highpass 180Hz + lowpass 4200Hz). */
private class Biquad(private val b0: Double, private val b1: Double, private val b2: Double,
                     private val a1: Double, private val a2: Double) {
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }
    companion object {
        fun highpass(freq: Double, sr: Int, q: Double = 0.707): Biquad {
            val w = 2 * PI * freq / sr; val alpha = sin(w) / (2 * q); val c = cos(w)
            val a0 = 1 + alpha
            return Biquad(((1 + c) / 2) / a0, (-(1 + c)) / a0, ((1 + c) / 2) / a0,
                (-2 * c) / a0, (1 - alpha) / a0)
        }
        fun lowpass(freq: Double, sr: Int, q: Double = 0.707): Biquad {
            val w = 2 * PI * freq / sr; val alpha = sin(w) / (2 * q); val c = cos(w)
            val a0 = 1 + alpha
            return Biquad(((1 - c) / 2) / a0, (1 - c) / a0, ((1 - c) / 2) / a0,
                (-2 * c) / a0, (1 - alpha) / a0)
        }
    }
}

/**
 * Energy VAD on 16k mono (already center-emphasized by the caller):
 * bandpass -> 20ms frame RMS -> adaptive threshold from the noise percentile
 * -> hangover merge of gaps < 0.7s -> 0.25s padding.
 * On a full mix this mostly finds silence (intro / breaks / outro), which is
 * exactly what we want to skip; it never invents speech inside silence.
 */
fun vadRegions(samples16k: FloatArray): List<Region> {
    val sr = 16000; val frame = sr / 50 // 20ms
    val nFrames = samples16k.size / frame
    if (nFrames < 10) return if (samples16k.isEmpty()) emptyList()
        else listOf(Region(0.0, samples16k.size.toDouble() / sr))
    val hp = Biquad.highpass(180.0, sr); val lp = Biquad.lowpass(4200.0, sr)
    val rms = FloatArray(nFrames)
    var idx = 0
    for (f in 0 until nFrames) {
        var sum = 0.0
        for (k in 0 until frame) {
            val y = lp.process(hp.process(samples16k[idx++].toDouble()))
            sum += y * y
        }
        rms[f] = sqrt(sum / frame).toFloat()
    }
    val sorted = rms.sortedArray()
    val noise = sorted[(nFrames * 0.20).toInt().coerceIn(0, nFrames - 1)].toDouble()
    val peak = sorted[(nFrames * 0.98).toInt().coerceIn(0, nFrames - 1)].toDouble()
    if (peak < 1e-4) return emptyList() // digital silence
    val thr = max(noise * 2.8, peak * 0.035)
    val active = BooleanArray(nFrames) { rms[it] > thr }
    // raw regions
    val raw = mutableListOf<Region>()
    var f = 0
    while (f < nFrames) {
        if (!active[f]) { f++; continue }
        var e = f
        while (e < nFrames && active[e]) e++
        raw.add(Region(f * 0.02, e * 0.02)); f = e
    }
    if (raw.isEmpty()) return listOf(Region(0.0, samples16k.size.toDouble() / sr))
    // hangover: merge gaps < 0.7s, drop blips < 0.25s (unless everything is blips)
    val merged = mutableListOf<Region>()
    for (r in raw) {
        val last = merged.lastOrNull()
        if (last != null && r.start - last.end < 0.7) merged[merged.size - 1] = Region(last.start, r.end)
        else merged.add(r)
    }
    val kept = merged.filter { it.end - it.start >= 0.25 }.ifEmpty { merged }
    val dur = samples16k.size.toDouble() / sr
    return kept.map { Region(max(0.0, it.start - 0.25), min(dur, it.end + 0.25)) }
}

/**
 * Decode windows: 30s long, 26s stride (4s overlap), starting at speech
 * regions so pure-silence / intro stretches are never decoded.
 */
fun planWindows(regions: List<Region>, duration: Double): List<Region> {
    if (duration <= 0) return emptyList()
    if (regions.isEmpty()) return listOf(Region(0.0, min(30.0, duration)))
    val starts = mutableListOf<Double>()
    for (r in regions) {
        var s = r.start
        // a window starting at s covers [s, s+30]; step by stride inside region
        while (s < r.end - 0.5) {
            starts.add(s)
            if (s + 30.0 >= r.end) break
            s += 26.0
        }
        if (starts.isEmpty() || starts.last() < r.start) starts.add(r.start)
    }
    val dedup = mutableListOf<Double>()
    for (s in starts.sorted()) {
        if (dedup.isEmpty() || s - dedup.last() >= 3.0) dedup.add(s)
        // if the previous window does not reach this region, keep both even if close
        else if (dedup.last() + 30.0 < s) dedup.add(s)
    }
    // make sure the tail is covered
    val lastRegionEnd = regions.maxOf { it.end }
    if (dedup.isNotEmpty() && dedup.last() + 30.0 < lastRegionEnd - 0.5) {
        dedup.add(max(0.0, lastRegionEnd - 30.0))
    }
    return dedup.map { Region(it, min(duration, it + 30.0)) }
}

// ------------------------------------------------------------- segments ----
data class SegInfo(
    val start: Double, val end: Double, val text: String,
    val avgLogprob: Double, val noSpeechProb: Double
) {
    /** 0..1 confidence used to weight DTW matches. */
    val conf: Double get() =
        ((avgLogprob + 2.0) / 2.0).coerceIn(0.05, 1.0) * (1.0 - 0.7 * noSpeechProb.coerceIn(0.0, 1.0))
}

/** Drop overlap duplicates (same span, similar text), keep higher confidence. */
fun dedupeSegments(segs: List<SegInfo>): List<SegInfo> {
    val sorted = segs.sortedWith(compareBy({ it.start }, { -it.avgLogprob }))
    val out = mutableListOf<SegInfo>()
    for (s in sorted) {
        val dupIdx = out.indexOfFirst { o ->
            val overlap = min(o.end, s.end) - max(o.start, s.start)
            val shorter = min(o.end - o.start, s.end - s.start)
            overlap > 0.5 * max(0.1, shorter) &&
                textSimilarity(o.text, s.text) > 0.55
        }
        if (dupIdx >= 0) {
            if (s.avgLogprob > out[dupIdx].avgLogprob) out[dupIdx] = s
        } else out.add(s)
    }
    return out.sortedBy { it.start }
}

fun textSimilarity(a: String, b: String): Double {
    val ua = transcriptUnits(a, 0.0, 1.0, 1.0).map { it.norm }.toSet()
    val ub = transcriptUnits(b, 0.0, 1.0, 1.0).map { it.norm }.toSet()
    if (ua.isEmpty() || ub.isEmpty()) return 0.0
    return ua.intersect(ub).size.toDouble() / max(ua.size, ub.size)
}

/** Fraction of tokens that are repeats of an earlier bigram (hallucination loop). */
fun repetitionRatio(tokens: List<Int>): Double {
    if (tokens.size < 8) return 0.0
    val seen = HashSet<Long>(); var rep = 0
    for (i in 0 until tokens.size - 1) {
        val key = tokens[i].toLong() * 100000L + tokens[i + 1]
        if (!seen.add(key)) rep++
    }
    return rep.toDouble() / (tokens.size - 1)
}

// --------------------------------------------------------- final polish ----
/** Snap a cue start to the strongest envelope rising edge within ±0.35s, damped. */
fun onsetSnap(t: Double, envelope: FloatArray, window: Double = 0.35, damping: Double = 0.6): Double {
    if (envelope.isEmpty()) return t
    val center = (t * 100).toInt()
    val rad = (window * 100).toInt()
    var best = -1; var bestScore = 0f
    for (i in max(2, center - rad)..min(envelope.size - 3, center + rad)) {
        val score = (envelope[i] + envelope[i + 1]) - (envelope[i - 1] + envelope[i - 2])
        if (score > bestScore) { bestScore = score; best = i }
    }
    if (best < 0 || bestScore < 0.015f) return t
    val target = best / 100.0
    return t + (target - t) * damping
}

/** Move a word boundary toward the local energy valley within ±0.12s (half-way). */
fun valleySnap(t: Double, envelope: FloatArray): Double {
    if (envelope.isEmpty()) return t
    val center = (t * 100).toInt()
    var best = center; var bestV = Float.MAX_VALUE
    for (i in max(0, center - 12)..min(envelope.size - 1, center + 12)) {
        if (envelope[i] < bestV) { bestV = envelope[i]; best = i }
    }
    val target = best / 100.0
    return t + (target - t) * 0.5
}

/** Enforce strictly increasing times with a minimum gap, in place. */
fun monotonicClamp(times: DoubleArray, minGap: Double = 0.05) {
    if (times.isEmpty()) return
    if (times[0] < 0) times[0] = 0.0
    for (i in 1 until times.size) {
        if (times[i] < times[i - 1] + minGap) times[i] = times[i - 1] + minGap
    }
}
