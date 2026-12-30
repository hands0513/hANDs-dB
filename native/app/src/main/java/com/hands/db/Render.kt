package com.hands.db

import android.graphics.*
import android.os.Build
import kotlin.math.*

/**
 * Video/cover rendering ported 1:1 from the HTML version's draw() / drawLyrics() /
 * drawVinyl() / drawCoverCard() / drawBiliCover() (hands-db-repo/index.html).
 * Same layout numbers, accent extraction, wrap, karaoke fill, spectrum, grain.
 */
data class Style(
    var showTrans: Boolean = true, var showSpectrum: Boolean = true,
    var showTonearm: Boolean = false, var liquefy: Boolean = false, var grain: Boolean = false,
    var watermark: String = "@hANDs_dB", var hook: String = "",
    var blur: Float = 55f, var darken: Float = 0.45f, var fontScale: Float = 1f,
    var vertical: Boolean = false,
    var layout: Int = 0, // 0 cover, 1 vinyl, 2 center
    var serif: Boolean = false, var align: Int = 0,
    var transFirst: Boolean = false, var aspect: Int = 0,
    var coverLayout: Int = 0, var aiBg: Bitmap? = null, var karaoke: Boolean = true,
    var footageImages: List<Bitmap> = emptyList(), // AI MV real-footage section images (cached)
    var footageCredits: List<String> = emptyList(), // credit line per footage image
    var footageStyle: String = "", // real-footage style preset/custom (selection + grade)
    var template: Int = 0, // see drawTemplate list; 0 = classic large cover (default)
    var fontFamily: Int = 0 // 0 sans 1 serif 2 mono 3 rounded 4 handwriting 5 condensed
)

private fun rgba(c: Int, a: Double) = Color.argb((a * 255).roundToInt().coerceIn(0, 255),
    Color.red(c), Color.green(c), Color.blue(c))
private fun mixWhite(c: Int, f: Double) = Color.rgb(
    (Color.red(c) + (255 - Color.red(c)) * f).roundToInt(),
    (Color.green(c) + (255 - Color.green(c)) * f).roundToInt(),
    (Color.blue(c) + (255 - Color.blue(c)) * f).roundToInt())
private fun brighten(c: Int): Int {
    val mx = max(Color.red(c), max(Color.green(c), Color.blue(c)))
    if (mx >= 170) return c
    val f = 170.0 / max(1, mx)
    return Color.rgb(min(255, (Color.red(c) * f).roundToInt()),
        min(255, (Color.green(c) * f).roundToInt()), min(255, (Color.blue(c) * f).roundToInt()))
}

/* ---- accent extraction (same buckets/scoring as HTML extractAccent) ---- */
private var accentCacheKey = 0
private var accentCache = Color.rgb(225, 29, 72)
private var accent2Cache = Color.rgb(79, 70, 229)
private fun accents(cover: Bitmap?): Pair<Int, Int> {
    if (cover == null) return Color.rgb(225, 29, 72) to Color.rgb(79, 70, 229)
    val key = System.identityHashCode(cover)
    if (key == accentCacheKey) return accentCache to accent2Cache
    try {
        val small = Bitmap.createScaledBitmap(cover, 48, 48, true)
        val px = IntArray(48 * 48); small.getPixels(px, 0, 48, 0, 0, 48, 48)
        data class Bucket(var n: Int = 0, var r: Int = 0, var g: Int = 0, var b: Int = 0, var sat: Double = 0.0)
        val buckets = HashMap<String, Bucket>()
        var i = 0
        while (i < px.size) {
            val c = px[i]; val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            val sat = if (mx == 0) 0.0 else (mx - mn).toDouble() / mx
            val lum = (r + g + b) / 3.0
            if (lum >= 28 && lum <= 235) {
                val k = "${r shr 5}-${g shr 5}-${b shr 5}"
                val bk = buckets.getOrPut(k) { Bucket() }
                bk.n++; bk.r += r; bk.g += g; bk.b += b; bk.sat += sat
            }
            i += 4
        }
        var best: Int? = null; var bestScore = -1.0; var second: Int? = null; var secondScore = -1.0
        for (bk in buckets.values) {
            val score = bk.n * (0.35 + bk.sat / bk.n)
            val col = Color.rgb(bk.r / bk.n, bk.g / bk.n, bk.b / bk.n)
            if (score > bestScore) { second = best; secondScore = bestScore; best = col; bestScore = score }
            else if (score > secondScore) { second = col; secondScore = score }
        }
        if (best != null) accentCache = brighten(best!!)
        if (second != null) accent2Cache = brighten(second!!)
        accentCacheKey = key
    } catch (e: Exception) { }
    return accentCache to accent2Cache
}

/* ---- blurred melted background, cached (HTML buildBg: blur + saturate 1.5 + brightness 1.05) ---- */
private var bgCacheKey = ""
private var bgCache: Bitmap? = null
private fun buildBg(w: Int, h: Int, cover: Bitmap?, blur: Float, accent: Int, accent2: Int): Bitmap {
    val key = "$w,$h,${cover?.let { System.identityHashCode(it) }},$blur,$accent"
    bgCache?.let { if (key == bgCacheKey) return it }
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val g = Canvas(bmp)
    if (cover != null) {
        // downscale-then-upscale = gaussian-ish blur; radius scales with blur like CSS filter
        val div = (2 + blur / 9f).roundToInt().coerceIn(2, 16)
        val sw = max(8, w / div); val sh = max(8, h / div)
        val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val sg = Canvas(small)
        val s = max(sw.toFloat() / cover.width, sh.toFloat() / cover.height) * 1.25f
        val dw = cover.width * s; val dh = cover.height * s
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        val cm = ColorMatrix(); cm.setSaturation(1.5f)
        val bright = ColorMatrix(floatArrayOf(1.05f,0f,0f,0f,0f, 0f,1.05f,0f,0f,0f, 0f,0f,1.05f,0f,0f, 0f,0f,0f,1f,0f))
        cm.postConcat(bright)
        p.colorFilter = ColorMatrixColorFilter(cm)
        sg.drawBitmap(cover, null, RectF((sw - dw) / 2, (sh - dh) / 2, (sw + dw) / 2, (sh + dh) / 2), p)
        g.drawBitmap(small, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
    } else {
        val p = Paint()
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
            Color.rgb(35, 38, 46), Color.rgb(18, 20, 26), Shader.TileMode.CLAMP)
        g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = RadialGradient(w * 0.3f, h * 0.4f, w * 0.55f,
            intArrayOf(rgba(accent, 0.35), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    }
    bgCacheKey = key; bgCache = bmp
    return bmp
}

private var bgCompKey = ""
private var bgComp: Bitmap? = null
private fun buildBgComposite(w: Int, h: Int, st: Style, song: Song, accent: Int, accent2: Int): Bitmap {
    val src = st.aiBg ?: song.cover
    val key = "$w,$h,${src?.let { System.identityHashCode(it) }},${st.blur},$accent,${st.darken}"
    bgComp?.let { if (key == bgCompKey) return it }
    val base = buildBg(w, h, src, st.blur, accent, accent2)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val g = Canvas(bmp)
    g.drawBitmap(base, 0f, 0f, null)
    g.drawColor(Color.argb((st.darken * 255).roundToInt(), 8, 9, 12))
    bgCompKey = key; bgComp = bmp
    return bmp
}
private var overlayKey = ""
private var overlayBmp: Bitmap? = null
private fun overlayCache(w: Int, h: Int): Bitmap {
    val key = "$w,$h"
    overlayBmp?.let { if (key == overlayKey) return it }
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val g = Canvas(bmp); val p = Paint()
    p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
        intArrayOf(Color.argb(107, 0, 0, 0), Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(140, 0, 0, 0)),
        floatArrayOf(0f, 0.28f, 0.72f, 1f), Shader.TileMode.CLAMP)
    g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    p.shader = RadialGradient(w / 2f, h / 2f, min(w, h) * 0.42f,
        intArrayOf(Color.TRANSPARENT, Color.argb(128, 0, 0, 0)), null, Shader.TileMode.CLAMP)
    g.save(); g.translate(w / 2f, h / 2f)
    val vs = max(w, h) * 0.78f / (min(w, h) * 0.42f)
    g.scale(vs, vs); g.translate(-w / 2f, -h / 2f)
    g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); g.restore()
    overlayKey = key; overlayBmp = bmp
    return bmp
}
/** Warm every per-frame cache before encoding so frame 1 pays no setup cost. */
fun warmRenderCaches(w: Int, h: Int, song: Song, st: Style) {
    val (accent, accent2) = accents(song.cover)
    buildBgComposite(w, h, st, song, accent, accent2)
    overlayCache(w, h)
    if (st.grain) noise()
}
private var noiseBmp: Bitmap? = null
private fun noise(): Bitmap {
    noiseBmp?.let { return it }
    val bmp = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888)
    val px = IntArray(180 * 180); val rnd = java.util.Random(42)
    for (i in px.indices) { val v = rnd.nextInt(256); px[i] = Color.rgb(v, v, v) }
    bmp.setPixels(px, 0, 180, 0, 0, 180, 180)
    noiseBmp = bmp; return bmp
}

private val typefaceCache = HashMap<Int, Typeface>()
var currentFontFamily = 0 // set by drawFrame/drawCover; render is single-threaded per frame
/** Font ids: 0-5 中文, 10-15 English, 20-23 日本語, 30-33 한국어.
 *  Style index: 0 sans 1 serif 2 mono 3 rounded 4 handwriting 5 condensed. */
fun fontStyleIndex(id: Int): Int = when (id) {
    in 20..23, in 30..33 -> listOf(0, 1, 3, 2)[id % 10]
    else -> id % 10
}
private fun typeface(serif: Boolean, weight: Int): Typeface {
    val fam = if (serif) 1 else fontStyleIndex(currentFontFamily)
    val key = fam * 10000 + weight
    typefaceCache[key]?.let { return it }
    val family = when (fam) {
        1 -> "serif"; 2 -> "monospace"; 3 -> "sans-serif-rounded"
        4 -> "cursive"; 5 -> "sans-serif-condensed"; else -> "sans-serif"
    }
    val tf = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.create(family, Typeface.NORMAL), weight, false)
           else Typeface.create(family, if (weight >= 700) Typeface.BOLD else Typeface.NORMAL)
    typefaceCache[key] = tf; return tf
}
private fun Paint.setFont(serif: Boolean, weight: Int, size: Float) {
    typeface = typeface(serif, weight); textSize = size
    // Many OEM builds fall back to ONE CJK font for every family name, so
    // Chinese/Japanese/Korean lyrics looked identical when switching.
    // Synthetic per-style shaping keeps every choice visibly distinct in
    // preview and export, on top of the real family for Latin glyphs.
    val fam = if (serif) 1 else fontStyleIndex(currentFontFamily)
    when (fam) {
        1 -> { textScaleX = 1.02f; textSkewX = 0f; letterSpacing = 0.02f; isFakeBoldText = false }
        2 -> { textScaleX = 1f; textSkewX = 0f; letterSpacing = 0.08f; isFakeBoldText = false }
        3 -> { textScaleX = 1.05f; textSkewX = 0f; letterSpacing = 0.01f; isFakeBoldText = weight < 700 }
        4 -> { textScaleX = 0.97f; textSkewX = -0.18f; letterSpacing = 0.03f; isFakeBoldText = false }
        5 -> { textScaleX = 0.82f; textSkewX = 0f; letterSpacing = -0.01f; isFakeBoldText = false }
        else -> { textScaleX = 1f; textSkewX = 0f; letterSpacing = 0f; isFakeBoldText = false }
    }
}
private fun Paint.fitFont(serif: Boolean, weight: Int, size: Float, text: String, maxW: Float, minSize: Float): Float {
    var s = size; setFont(serif, weight, s)
    while (measureText(text) > maxW && s > minSize) { s -= 2; setFont(serif, weight, s) }
    return s
}
private fun Canvas.drawTextMid(text: String, x: Float, yMid: Float, p: Paint) =
    drawText(text, x, yMid - (p.descent() + p.ascent()) / 2, p)
private fun fmtTime(s: Double): String {
    val v = max(0, floor(s).toInt()); return "${v / 60}:${(v % 60).toString().padStart(2, '0')}"
}

/* ---- balanced wrap (HTML wrapLines) ---- */
private fun wrapLines(p: Paint, textIn: String, maxW: Float): List<String> {
    val text = textIn.trim()
    if (text.isEmpty()) return listOf("")
    if (p.measureText(text) <= maxW) return listOf(text)
    val closing = "，。、！？；：）】」』,.!?;:%)"
    val opening = "（【「『("
    var best: List<String>? = null; var bestScore = 1e18
    for (i in 2 until text.length - 1) {
        val ch = text[i]; val prev = text[i - 1]
        val cjk = prev.code in 0x4e00..0x9fff || prev.code in 0x3040..0x30ff || prev.code in 0xac00..0xd7af ||
                  ch.code in 0x4e00..0x9fff || ch.code in 0x3040..0x30ff || ch.code in 0xac00..0xd7af
        if (prev != ' ' && !cjk) continue
        if (closing.contains(ch) || opening.contains(prev)) continue
        val a = text.substring(0, i).trim(); val b = text.substring(i).trim()
        if (a.isEmpty() || b.isEmpty()) continue
        val wa = p.measureText(a); val wb = p.measureText(b)
        var score = max(wa, wb).toDouble() + (if (wa > maxW || wb > maxW) 100000.0 else 0.0) + abs(wa - wb) * 0.15
        if (a.last() in ",，、;；:：") score -= maxW * 0.04
        if (score < bestScore) { bestScore = score; best = listOf(a, b) }
    }
    if (best != null && p.measureText(best[0]) <= maxW && p.measureText(best[1]) <= maxW) return best
    val hasSpace = text.any { it.isWhitespace() }
    val units = if (hasSpace) text.split(Regex("\\s+")) else text.map { it.toString() }
    val sep = if (hasSpace) " " else ""
    val lines = mutableListOf<String>(); var cur = ""
    for (unit in units) {
        val test = if (cur.isEmpty()) unit else cur + sep + unit
        if (p.measureText(test) > maxW && cur.isNotEmpty() && lines.size < 2) { lines.add(cur); cur = unit }
        else cur = test
    }
    if (cur.isNotEmpty()) lines.add(cur)
    return lines.take(3)
}

private data class CueLayout(val mainLines: List<String>, val subLines: List<String>,
    val mainSize: Float, val subSize: Float, val mainLH: Float, val subLH: Float, val h: Float)
private fun layoutCue(p: Paint, cue: Cue, maxW: Float, u: Float, baseSize: Float, st: Style): CueLayout {
    var mainText = cue.en
    var subText = if (st.showTrans && cue.zh.isNotEmpty() && cue.zh != cue.en) cue.zh else ""
    if (st.transFirst && subText.isNotEmpty()) { val t = mainText; mainText = subText; subText = t }
    val sizes = listOf(baseSize, baseSize * 0.92f, baseSize * 0.84f, baseSize * 0.76f)
    var mainSize = sizes.last(); var mainLines: List<String> = listOf(mainText)
    for (s in sizes) {
        p.setFont(st.serif, 900, s); mainLines = wrapLines(p, mainText, maxW); mainSize = s
        if (mainLines.size <= 2) break
    }
    var subSize = max(15f * u, mainSize * 0.62f); var subLines: List<String> = emptyList()
    if (subText.isNotEmpty()) {
        p.setFont(st.serif, 500, subSize); subLines = wrapLines(p, subText, maxW)
        if (subLines.size > 2) { subSize *= 0.88f; p.setFont(st.serif, 500, subSize); subLines = wrapLines(p, subText, maxW) }
    }
    val mainLH = mainSize * 1.28f; val subLH = subSize * 1.34f
    val h = mainLines.size * mainLH + (if (subLines.isNotEmpty()) 10f * u + subLines.size * subLH else 0f)
    return CueLayout(mainLines, subLines, mainSize, subSize, mainLH, subLH, h)
}

/* ---- spectrum bars: HTML simulated shape, amplitude from native envelope when present ---- */
private var smoothBars: FloatArray? = null
private fun spectrumBars(n: Int, t: Double, spectrum: FloatArray?): FloatArray {
    val bars = FloatArray(n)
    val amp = if (spectrum != null && spectrum.isNotEmpty())
        (spectrum.average().toFloat() * 2.2f).coerceIn(0.25f, 1.6f) else 1f
    val beat = Math.pow(max(0.0, sin(t * PI * 2 * 1.9)), 3.0)
    for (i in 0 until n) {
        var v = 0.14 + 0.5 * abs(sin(t * 1.7 + i * 0.42)) *
            (0.4 + 0.6 * abs(sin(i * 12.9898 + floor(t * 6) * 78.233)))
        bars[i] = min(1.0, (v + beat * 0.3 * (1 - i.toDouble() / n)) * amp).toFloat()
    }
    val prev = smoothBars
    if (prev == null || prev.size != n) { smoothBars = bars.copyOf(); return bars }
    for (i in 0 until n) prev[i] += (bars[i] - prev[i]) * (if (bars[i] > prev[i]) 0.55f else 0.16f)
    return prev
}

private var lyricLayoutKey = ""
private var lyricLayoutCache: Pair<List<CueLayout>, FloatArray>? = null
private fun lyricLayouts(p: Paint, song: Song, maxW: Float, u: Float, baseSize: Float,
                         center: Boolean, st: Style): Pair<List<CueLayout>, FloatArray> {
    val first = song.cues.firstOrNull(); val last = song.cues.lastOrNull()
    val key = "${System.identityHashCode(song.cues)},${song.cues.size},${first?.t},${last?.t}," +
        "${first?.en?.hashCode()},${last?.en?.hashCode()},$maxW,$u,$baseSize,$center," +
        "${st.serif},${st.fontFamily},${st.showTrans},${st.transFirst},${st.fontScale}"
    lyricLayoutCache?.let { if (key == lyricLayoutKey) return it }
    val layouts = song.cues.map { layoutCue(p, it, maxW, u, baseSize, st) }
    val gap = (if (center) 34f else 30f) * u * st.fontScale
    val centers = FloatArray(song.cues.size)
    for (i in 1 until song.cues.size)
        centers[i] = centers[i - 1] + layouts[i - 1].h / 2 + gap + layouts[i].h / 2
    val out = layouts to centers
    lyricLayoutKey = key; lyricLayoutCache = out
    return out
}
private var lyricAnim = 0.0
private var lyricLastT = -1.0


/* ---- video templates (ideas only, original implementations) ----
 * 0 经典大封面(default, handled by drawFrame) 1 经典黑胶 2 经典居中
 * Folia-inspired: 3 浮名 4 流光 5 群唱气泡 6 心象散字 7 云阶 8 时计齿轮
 * 9 凝彩 10 商籁 11 花火 | 12 Apple Music blurred
 * Versecraft-inspired dynamic type: 13 巨字 14 打字机 15 霓虹
 * coverbeat-inspired: 16 黑胶频谱
 * Web-popular: 17 Brat 18 文字墙 19 备忘录 20 代码雨 21 粉笔 22 蜡笔
 * 23 频谱环 24 播放器卡 25 Canvas 循环 26 AI MV · 实景混剪
 * Picker categories in MainActivity.templateCats must list every id 0..26. */
private fun cueAt(song: Song, t: Double): Int = song.cues.indexOfLast { it.t <= t }
private fun cueProgress(song: Song, idx: Int, t: Double): Double {
    if (idx < 0) return 0.0
    val cue = song.cues[idx]
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
    val nextT = if (idx + 1 < song.cues.size) song.cues[idx + 1].t else dur
    return ((t - cue.t) / max(0.4, nextT - cue.t)).coerceIn(0.0, 1.0)
}

/* Nonlinear motion helpers: every template transition eases, nothing pops. */
private fun easeOutCubic(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return 1 - (1 - t) * (1 - t) * (1 - t) }
private fun easeInOut(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
/** 0..1 entry progress for the current cue (0.35s ease-out rise/fade). */
private fun cueEnter(song: Song, idx: Int, time: Double): Double =
    if (idx < 0) 1.0 else easeOutCubic((time - song.cues[idx].t) / 0.35)
/** Color grade for real-footage style presets (selection keywords live in Core). */
private fun footageGrade(style: String): android.graphics.ColorFilter? {
    val m = android.graphics.ColorMatrix()
    when {
        style.contains("黑白") -> m.setSaturation(0f)
        style.contains("复古") || style.contains("胶片") -> {
            m.setSaturation(0.75f)
            m.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                1.12f, 0.08f, 0f, 0f, 12f, 0f, 1.02f, 0.04f, 0f, 4f,
                0f, 0f, 0.82f, 0f, -8f, 0f, 0f, 0f, 1f, 0f)))
        }
        style.contains("夜景") || style.contains("霓虹") -> {
            m.setSaturation(1.25f)
            m.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                0.92f, 0f, 0.08f, 0f, -6f, 0f, 1f, 0.04f, 0f, 0f,
                0.06f, 0f, 1.18f, 0f, 10f, 0f, 0f, 0f, 1f, 0f)))
        }
        style.contains("海边") || style.contains("日落") -> {
            m.setSaturation(1.18f)
            m.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                1.1f, 0.04f, 0f, 0f, 10f, 0f, 1.02f, 0f, 0f, 2f,
                0f, 0f, 0.9f, 0f, -6f, 0f, 0f, 0f, 1f, 0f)))
        }
        style.contains("雨") -> m.setSaturation(0.82f)
        else -> return null
    }
    return android.graphics.ColorMatrixColorFilter(m)
}
private fun drawFullImage(cv: Canvas, bmp: Bitmap, w: Int, h: Int, zoom: Float, panX: Float,
                          alpha: Int = 255, grade: android.graphics.ColorFilter? = null) {
    val s = max(w.toFloat() / bmp.width, h.toFloat() / bmp.height) * zoom
    val dw = bmp.width * s; val dh = bmp.height * s
    val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha; colorFilter = grade }
    cv.drawBitmap(bmp, null, RectF((w - dw) / 2 + panX, (h - dh) / 2, (w + dw) / 2 + panX, (h + dh) / 2), p)
}
/** Centered lyric with entry rise/fade; color-parameterized for light templates. */
private fun centeredLyric(cv: Canvas, song: Song, time: Double, st: Style, cx: Float, cy: Float,
                          maxW: Float, u: Float, base: Float, color: Int, subColor: Int) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.textAlign = Paint.Align.CENTER
    val idx = cueAt(song, time)
    val text = if (idx >= 0) song.cues[idx].en else song.title
    val zh = if (idx >= 0 && st.showTrans) song.cues[idx].zh else ""
    val enter = cueEnter(song, idx, time)
    val size = p.fitFont(st.serif, 900, base * u * st.fontScale, text, maxW, 24f * u)
    val lines = wrapLines(p, text, maxW); val lh = size * 1.24f
    val rise = ((1 - enter) * 18f * u).toFloat()
    p.color = Color.argb((Color.alpha(color) * enter).roundToInt(),
        Color.red(color), Color.green(color), Color.blue(color))
    lines.forEachIndexed { i, line ->
        cv.drawTextMid(line, cx, cy + rise + (i - (lines.size - 1) / 2f) * lh, p)
    }
    if (zh.isNotEmpty() && zh != text) {
        p.setFont(st.serif, 500, max(19f * u, size * 0.34f))
        p.color = Color.argb((Color.alpha(subColor) * enter).roundToInt(),
            Color.red(subColor), Color.green(subColor), Color.blue(subColor))
        cv.drawTextMid(zh, cx, cy + rise + lines.size * lh / 2 + 32f * u, p)
    }
}
private fun drawTemplateChrome(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style, accent: Int, u: Float) {
    currentFontFamily = st.fontFamily
    val p = Paint(Paint.ANTI_ALIAS_FLAG); val portrait = h > w; val pad = 52f * u
    val light = st.template in listOf(17, 19, 22) // brat / notes / crayon: dark chrome
    if (st.watermark.isNotBlank()) {
        p.setFont(st.serif, 500, 22f * u); p.textAlign = Paint.Align.RIGHT
        p.color = if (light) Color.argb(150, 0, 0, 0) else Color.argb(158, 255, 255, 255)
        if (portrait) cv.drawTextMid(st.watermark, w * 0.80f, h * 0.755f, p)
        else cv.drawTextMid(st.watermark, w - pad, pad + 16f * u, p)
    }
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
    val prog = if (dur > 0) min(1.0, time / dur) else 0.0
    p.color = if (light) Color.argb(40, 0, 0, 0) else Color.argb(46, 255, 255, 255)
    cv.drawRect(0f, h - 4f * u, w.toFloat(), h.toFloat(), p)
    p.color = rgba(accent, 0.95); cv.drawRect(0f, h - 4f * u, (w * prog).toFloat(), h.toFloat(), p)
    p.setFont(st.serif, 500, 21f * u)
    p.color = if (light) Color.argb(160, 0, 0, 0) else Color.argb(184, 255, 255, 255)
    if (portrait) { p.textAlign = Paint.Align.LEFT; cv.drawTextMid("${fmtTime(time)} / ${fmtTime(dur)}", pad, h * 0.755f, p) }
    else { p.textAlign = Paint.Align.RIGHT; cv.drawTextMid("${fmtTime(time)} / ${fmtTime(dur)}", w - pad, h - 30f * u, p) }
    if (st.showSpectrum && st.template !in listOf(4, 16, 17, 19, 22, 23, 24, 25, 26))
        drawBottomSpectrum(cv, w, h, time, u, pad, accent, null)
}
private fun bigLyric(cv: Canvas, song: Song, time: Double, st: Style, accent: Int,
                     cx: Float, cy: Float, maxW: Float, u: Float, base: Float, glow: Boolean = false) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.textAlign = Paint.Align.CENTER
    val idx = cueAt(song, time)
    val text = if (idx >= 0) song.cues[idx].en else song.title
    val zh = if (idx >= 0 && st.showTrans) song.cues[idx].zh else ""
    val size = p.fitFont(st.serif, 900, base * u * st.fontScale, text, maxW, 26f * u)
    val lines = wrapLines(p, text, maxW)
    val lh = size * 1.24f
    val prog = cueProgress(song, idx, time)
    val enter = cueEnter(song, idx, time)
    lines.forEachIndexed { i, line ->
        val y = cy + ((1 - enter) * 16f * u).toFloat() + (i - (lines.size - 1) / 2f) * lh
        if (glow) p.setShadowLayer(34f * u, 0f, 0f, rgba(accent, 0.85))
        else p.setShadowLayer(16f * u, 0f, 3f * u, Color.argb(170, 0, 0, 0))
        p.color = Color.argb((120 * enter).roundToInt(), 255, 255, 255)
        cv.drawTextMid(line, cx, y, p)
        // karaoke light fill across lines
        val lineStart = i.toDouble() / lines.size; val lineEnd = (i + 1).toDouble() / lines.size
        val fill = ((prog - lineStart) / max(0.01, lineEnd - lineStart)).coerceIn(0.0, 1.0)
        if (fill > 0) {
            val tw = p.measureText(line)
            cv.save(); cv.clipRect(RectF(cx - tw / 2 - 4f * u, y - lh / 2, cx - tw / 2 + (tw * fill).toFloat() + 4f * u, y + lh / 2))
            p.color = if (glow) mixWhite(accent, 0.35) else Color.WHITE
            cv.drawTextMid(line, cx, y, p); cv.restore()
        }
    }
    p.clearShadowLayer()
    if (zh.isNotEmpty() && zh != text) {
        p.setFont(st.serif, 500, max(20f * u, size * 0.34f)); p.color = Color.argb(205, 255, 255, 255)
        cv.drawTextMid(zh, cx, cy + lines.size * lh / 2 + 34f * u, p)
    }
}
private fun titleBlock(cv: Canvas, song: Song, st: Style, cx: Float, y: Float, maxW: Float, u: Float, alignLeft: Boolean = false) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.textAlign = if (alignLeft) Paint.Align.LEFT else Paint.Align.CENTER
    val ts = p.fitFont(st.serif, 900, 46f * u, song.title, maxW, 24f * u)
    p.setShadowLayer(16f * u, 0f, 3f * u, Color.argb(166, 0, 0, 0)); p.color = Color.WHITE
    if (song.title.isNotEmpty()) cv.drawTextMid(song.title, cx, y, p)
    p.clearShadowLayer()
    val sub = listOf(song.artist, if (song.album.isNotEmpty()) "《${song.album}》" else "")
        .filter { it.isNotEmpty() }.joinToString("  ·  ")
    if (sub.isNotEmpty()) {
        p.fitFont(st.serif, 500, 24f * u, sub, maxW, 15f * u)
        p.color = Color.argb(199, 255, 255, 255)
        cv.drawTextMid(sub, cx, y + ts * 0.72f + 16f * u, p)
    }
}
private fun drawTemplate(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style,
                         spectrum: FloatArray?, accent: Int, accent2: Int, u: Float) {
    val portrait = h > w; val pad = 52f * u
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val cx = if (portrait) w * 0.46f else w / 2f
    val idx = cueAt(song, time)
    when (st.template) {
        1, 16 -> { // 经典黑胶 / 黑胶频谱 (coverbeat-inspired ring spectrum in grooves)
            val vr = min(w, h) * (if (portrait) 0.30f else 0.30f)
            val vx = if (portrait) w * 0.46f else w * 0.30f; val vy = if (portrait) h * 0.26f else h * 0.48f
            drawVinyl(cv, vx, vy, vr, time, u, song, st, accent, accent2)
            drawRingSpectrum(cv, vx, vy, vr * (if (st.template == 16) 0.82f else 1.0f), time, u, accent, spectrum)
            if (portrait) {
                titleBlock(cv, song, st, vx, vy + vr + 92f * u, w * 0.76f, u)
                drawLyrics(cv, song, time, vx, h * 0.68f, w * 0.76f, u, false, h * 0.52f, h * 0.76f, st, accent)
            } else {
                titleBlock(cv, song, st, w * 0.56f, h * 0.24f, w * 0.40f, u, alignLeft = true)
                drawLyrics(cv, song, time, w * 0.56f, h * 0.62f, w * 0.40f, u, true, h * 0.36f, h - 52f * u, st, accent)
            }
        }
        2 -> { // 经典居中
            val vr = min(w, h) * (if (portrait) 0.28f else 0.24f)
            drawCoverCard(cv, cx, h * (if (portrait) 0.24f else 0.32f), vr * 2, u, song, accent, accent2)
            titleBlock(cv, song, st, cx, h * (if (portrait) 0.24f else 0.32f) + vr + 76f * u, w - pad * 2, u)
            drawLyrics(cv, song, time, cx, h * (if (portrait) 0.68f else 0.82f),
                if (portrait) w * 0.76f else w - pad * 2.4f, u, false, h * 0.55f, if (portrait) h * 0.76f else h - 52f * u, st, accent)
        }
        3 -> { // 浮名: huge type, word light
            titleBlock(cv, song, st, cx, h * 0.16f, w * 0.8f, u)
            bigLyric(cv, song, time, st, accent, cx, h * 0.52f, w * (if (portrait) 0.82f else 0.86f), u, 92f, glow = true)
        }
        4 -> { // 流光: diagonal glow streaks
            val shift = ((time * 60) % (w * 1.6)).toFloat() - w * 0.8f
            for (k in 0 until 5) {
                val x0 = shift + k * w * 0.34f
                p.shader = LinearGradient(x0, 0f, x0 + w * 0.22f, h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, rgba(if (k % 2 == 0) accent else accent2, 0.34), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                val path = Path().apply {
                    moveTo(x0, h.toFloat()); lineTo(x0 + w * 0.30f, 0f)
                    lineTo(x0 + w * 0.52f, 0f); lineTo(x0 + w * 0.22f, h.toFloat()); close()
                }
                cv.drawPath(path, p)
            }
            p.shader = null
            val vr = min(w, h) * 0.24f
            drawCoverCard(cv, if (portrait) cx else w * 0.27f, if (portrait) h * 0.26f else h * 0.46f, vr * 2, u, song, accent, accent2)
            if (portrait) {
                titleBlock(cv, song, st, cx, h * 0.26f + vr + 76f * u, w * 0.76f, u)
                bigLyric(cv, song, time, st, accent, cx, h * 0.70f, w * 0.80f, u, 52f)
            } else {
                titleBlock(cv, song, st, w * 0.54f, h * 0.30f, w * 0.42f, u, alignLeft = true)
                drawLyrics(cv, song, time, w * 0.54f, h * 0.64f, w * 0.42f, u, true, h * 0.42f, h - 52f * u, st, accent)
            }
        }
        5 -> { // 群唱气泡: chat bubbles
            titleBlock(cv, song, st, cx, h * 0.13f, w * 0.8f, u)
            val rows = 5
            for (r in 0 until rows) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cue = song.cues[k]; val cur = k == idx
                val leftSide = k % 2 == 0
                p.setFont(st.serif, if (cur) 900 else 500, (if (cur) 34f else 27f) * u * st.fontScale)
                val text = cue.en
                val tw = min(p.measureText(text), w * 0.62f)
                val bw = tw + 44f * u; val bh = (if (cur) 72f else 60f) * u
                val bx = if (leftSide) pad else w - pad - bw
                val by = h * 0.30f + r * (h * 0.115f)
                p.color = if (cur) rgba(accent, 0.92) else Color.argb(52, 255, 255, 255)
                cv.drawRoundRect(RectF(bx, by, bx + bw, by + bh), bh / 2, bh / 2, p)
                p.textAlign = Paint.Align.LEFT
                p.color = if (cur) Color.WHITE else Color.argb(215, 255, 255, 255)
                val shown = if (p.measureText(text) > tw) text.take(max(4, (tw / p.measureText("字")).toInt())) + "…" else text
                cv.drawTextMid(shown, bx + 22f * u, by + bh / 2, p)
            }
        }
        6 -> { // 心象散字: scattered characters
            titleBlock(cv, song, st, cx, h * 0.14f, w * 0.8f, u)
            val text = if (idx >= 0) song.cues[idx].en else song.title
            val chars = text.filter { !it.isWhitespace() }.take(28)
            val prog = cueProgress(song, idx, time)
            chars.forEachIndexed { i, ch ->
                val seed = (i * 2654435761L) % 1000 / 1000.0
                val seed2 = ((i + 7) * 40503L) % 1000 / 1000.0
                val ang = seed * 2 * PI + time * 0.05
                val rad = min(w, h) * (0.16f + 0.30f * seed2.toFloat())
                val x = cx + (cos(ang) * rad * 1.25).toFloat()
                val y = h * 0.52f + (sin(ang) * rad * 0.78).toFloat() + (sin(time * 0.8 + i) * 8f * u).toFloat()
                val lit = i.toDouble() / max(1, chars.length) <= prog
                p.setFont(st.serif, 900, (44f + 30f * seed2.toFloat()) * u * st.fontScale)
                p.textAlign = Paint.Align.CENTER
                if (lit) p.setShadowLayer(26f * u, 0f, 0f, rgba(accent, 0.9)) else p.clearShadowLayer()
                p.color = if (lit) mixWhite(accent, 0.3) else Color.argb(105, 255, 255, 255)
                cv.drawTextMid(ch.toString(), x, y, p)
            }
            p.clearShadowLayer()
            if (idx >= 0 && st.showTrans && song.cues[idx].zh.isNotEmpty()) {
                p.setFont(st.serif, 500, 26f * u); p.textAlign = Paint.Align.CENTER
                p.color = Color.argb(210, 255, 255, 255)
                cv.drawTextMid(song.cues[idx].zh, cx, h * 0.86f, p)
            }
        }
        7 -> { // 云阶: ascending steps
            titleBlock(cv, song, st, cx, h * 0.12f, w * 0.8f, u)
            for (r in 0 until 6) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cur = k == idx
                val x = pad + r * (w - pad * 2) * 0.11f
                val y = h * 0.78f - r * h * 0.095f
                p.color = if (cur) rgba(accent, 0.85) else Color.argb(40, 255, 255, 255)
                cv.drawRoundRect(RectF(x, y + 16f * u, x + w * 0.34f, y + 22f * u), 3f * u, 3f * u, p)
                p.setFont(st.serif, if (cur) 900 else 500, (if (cur) 38f else 28f) * u * st.fontScale)
                p.textAlign = Paint.Align.LEFT
                p.color = if (cur) Color.WHITE else Color.argb(190, 255, 255, 255)
                cv.drawTextMid(song.cues[k].en, x, y, p)
            }
        }
        8 -> { // 时计齿轮: gear rings + clock ticks
            val vr = min(w, h) * 0.26f; val vy = h * (if (portrait) 0.30f else 0.44f)
            val vx = if (portrait) cx else w * 0.30f
            for ((rr, teeth, dir) in listOf(Triple(vr * 1.22f, 36, 1f), Triple(vr * 1.42f, 48, -0.6f))) {
                p.style = Paint.Style.STROKE; p.strokeWidth = 5f * u; p.strokeCap = Paint.Cap.ROUND
                for (i in 0 until teeth) {
                    val a = i.toDouble() / teeth * 2 * PI + time * 0.12 * dir
                    val long = i % 6 == 0
                    p.color = if (long) rgba(accent, 0.9) else Color.argb(110, 255, 255, 255)
                    val r1 = rr - (if (long) 20f else 11f) * u
                    cv.drawLine(vx + (cos(a) * r1).toFloat(), vy + (sin(a) * r1).toFloat(),
                        vx + (cos(a) * rr).toFloat(), vy + (sin(a) * rr).toFloat(), p)
                }
            }
            p.style = Paint.Style.FILL
            drawVinyl(cv, vx, vy, vr, time, u, song, st, accent, accent2)
            if (portrait) {
                titleBlock(cv, song, st, cx, vy + vr * 1.55f + 40f * u, w * 0.76f, u)
                bigLyric(cv, song, time, st, accent, cx, h * 0.76f, w * 0.80f, u, 46f)
            } else {
                titleBlock(cv, song, st, w * 0.58f, h * 0.28f, w * 0.38f, u, alignLeft = true)
                drawLyrics(cv, song, time, w * 0.58f, h * 0.64f, w * 0.38f, u, true, h * 0.40f, h - 52f * u, st, accent)
            }
        }
        9 -> { // 凝彩: color blobs + glass lyric card
            for (k in 0 until 4) {
                val bx = w * (0.22f + 0.2f * k) + (sin(time * 0.25 + k * 1.7) * 60f * u).toFloat()
                val by = h * (0.28f + 0.16f * (k % 2)) + (cos(time * 0.2 + k) * 46f * u).toFloat()
                p.shader = RadialGradient(bx, by, min(w, h) * 0.34f,
                    intArrayOf(rgba(if (k % 2 == 0) accent else accent2, 0.5), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP)
                cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            }
            p.shader = null
            val cw = w * (if (portrait) 0.84f else 0.62f); val chh = h * 0.44f
            p.color = Color.argb(72, 255, 255, 255)
            cv.drawRoundRect(RectF(cx - cw / 2, h * 0.30f, cx + cw / 2, h * 0.30f + chh), 36f * u, 36f * u, p)
            titleBlock(cv, song, st, cx, h * 0.18f, w * 0.8f, u)
            bigLyric(cv, song, time, st, accent, cx, h * 0.30f + chh / 2, cw - 70f * u, u, 54f)
        }
        10 -> { // 商籁: sonnet, elegant serif
            val serifSt = st.copy(serif = true)
            p.color = rgba(accent, 0.8)
            cv.drawRect(cx - 60f * u, h * 0.16f, cx + 60f * u, h * 0.16f + 2.5f * u, p)
            titleBlock(cv, song, serifSt, cx, h * 0.23f, w * 0.8f, u)
            bigLyric(cv, song, time, serifSt, accent, cx, h * 0.55f, w * (if (portrait) 0.80f else 0.72f), u, 58f)
            p.color = rgba(accent, 0.8)
            cv.drawRect(cx - 60f * u, h * 0.82f, cx + 60f * u, h * 0.82f + 2.5f * u, p)
        }
        11 -> { // 花火: fireworks
            val bursts = 5
            for (b in 0 until bursts) {
                val cycle = 2.6; val bt = ((time + b * 0.83) % cycle) / cycle
                val bx = w * (0.18f + 0.16f * b); val by = h * (0.24f + 0.10f * ((b * 37) % 3))
                val rr = min(w, h) * 0.30f * bt.toFloat()
                val alpha = ((1 - bt) * 230).roundToInt()
                p.style = Paint.Style.FILL
                for (i in 0 until 42) {
                    val a = i / 42.0 * 2 * PI + b
                    val x = bx + (cos(a) * rr).toFloat()
                    val y = by + (sin(a) * rr).toFloat() + (bt * bt * 90f * u).toFloat()
                    p.color = Color.argb(alpha, Color.red(if (i % 3 == 0) accent2 else accent),
                        Color.green(if (i % 3 == 0) accent2 else accent), Color.blue(if (i % 3 == 0) accent2 else accent))
                    cv.drawCircle(x, y, max(1.5f * u, 4.5f * u * (1 - bt.toFloat())), p)
                }
            }
            titleBlock(cv, song, st, cx, h * 0.58f, w * 0.8f, u)
            bigLyric(cv, song, time, st, accent, cx, h * 0.76f, w * 0.84f, u, 50f, glow = true)
        }
        12 -> { // Apple Music blurred
            val size = min(w, h) * (if (portrait) 0.62f else 0.52f)
            drawCoverCard(cv, cx, h * (if (portrait) 0.30f else 0.38f), size, u, song, accent, accent2)
            titleBlock(cv, song, st, cx, h * (if (portrait) 0.30f else 0.38f) + size / 2 + 72f * u, w * 0.84f, u)
            drawLyrics(cv, song, time, cx, h * (if (portrait) 0.74f else 0.84f),
                w * (if (portrait) 0.80f else 0.70f), u, false, h * 0.60f, if (portrait) h * 0.76f else h - 52f * u, st, accent)
        }
        13 -> { // 巨字: giant word, one word at a time
            val cue = if (idx >= 0) song.cues[idx] else null
            val words = cue?.words?.takeIf { it.isNotEmpty() }
                ?: (cue?.en ?: song.title).split(Regex("\\s+")).filter { it.isNotEmpty() }
                    .map { Word(it, cue?.t ?: 0.0, cue?.t ?: 0.0) }
            val prog = cueProgress(song, idx, time)
            val wi = if (words.isEmpty()) 0 else min(words.size - 1, (prog * words.size).toInt())
            val word = words.getOrNull(wi)?.text ?: song.title
            p.textAlign = Paint.Align.CENTER
            val size = p.fitFont(st.serif, 900, 170f * u * st.fontScale, word, w * 0.9f, 40f * u)
            p.setShadowLayer(30f * u, 0f, 6f * u, Color.argb(180, 0, 0, 0))
            p.color = Color.WHITE
            cv.drawTextMid(word, cx, h * 0.48f, p)
            p.clearShadowLayer()
            if (cue != null) {
                p.setFont(st.serif, 500, 30f * u); p.color = Color.argb(190, 255, 255, 255)
                cv.drawTextMid(cue.en, cx, h * 0.66f, p)
                if (st.showTrans && cue.zh.isNotEmpty()) {
                    p.setFont(st.serif, 500, 26f * u)
                    cv.drawTextMid(cue.zh, cx, h * 0.66f + 44f * u, p)
                }
            }
            titleBlock(cv, song, st, cx, h * 0.16f, w * 0.8f, u)
        }
        14 -> { // 打字机: typewriter reveal, mono
            currentFontFamily = 2
            val monoSt = st.copy(fontFamily = 2)
            titleBlock(cv, song, monoSt, cx, h * 0.16f, w * 0.8f, u)
            val cue = if (idx >= 0) song.cues[idx] else null
            val full = cue?.en ?: song.title
            val prog = cueProgress(song, idx, time)
            val shown = full.take(max(1, (full.length * prog).roundToInt()))
            val blink = (time * 2).toInt() % 2 == 0
            p.textAlign = Paint.Align.CENTER
            p.setFont(false, 700, 54f * u * st.fontScale)
            val lines = wrapLines(p, shown + if (blink) "▌" else " ", w * 0.84f)
            lines.forEachIndexed { i, line ->
                p.color = Color.WHITE
                cv.drawTextMid(line, cx, h * 0.48f + (i - (lines.size - 1) / 2f) * 72f * u, p)
            }
            if (cue != null && st.showTrans && cue.zh.isNotEmpty()) {
                p.setFont(false, 500, 27f * u); p.color = Color.argb(205, 255, 255, 255)
                cv.drawTextMid(cue.zh, cx, h * 0.68f, p)
            }
        }
        15 -> { // 霓虹: neon sign
            val flicker = 0.92f + 0.08f * sin(time * 2.1).toFloat() // gentle breathing, no strobe flicker
            p.style = Paint.Style.STROKE; p.strokeWidth = 3f * u
            p.color = rgba(accent, 0.75 * flicker)
            val bw = w * (if (portrait) 0.86f else 0.74f); val bh = h * 0.52f
            p.setShadowLayer(28f * u, 0f, 0f, rgba(accent, 0.9 * flicker))
            cv.drawRoundRect(RectF(cx - bw / 2, h * 0.26f, cx + bw / 2, h * 0.26f + bh), 34f * u, 34f * u, p)
            p.clearShadowLayer(); p.style = Paint.Style.FILL
            titleBlock(cv, song, st, cx, h * 0.16f, w * 0.8f, u)
            bigLyric(cv, song, time, st, accent, cx, h * 0.26f + bh / 2, bw - 80f * u, u, 62f, glow = true)
        }

        17 -> { // Brat: flat green, black lowercase, hard text swap per lyric
            cv.drawColor(Color.rgb(138, 206, 0))
            val text = (if (idx >= 0) song.cues[idx].en else song.title).lowercase()
            val enter = cueEnter(song, idx, time)
            p.textAlign = Paint.Align.CENTER
            val size = p.fitFont(false, 500, 64f * u * st.fontScale, text, w * 0.78f, 26f * u)
            val lines = wrapLines(p, text, w * 0.78f); val lh = size * 1.18f
            // slight low-res softness like the reference: faint offset ghost
            lines.forEachIndexed { i, line ->
                val y = h * 0.50f + (i - (lines.size - 1) / 2f) * lh
                p.color = Color.argb((70 * enter).roundToInt(), 0, 0, 0)
                cv.drawTextMid(line, cx + 1.5f * u, y + 1.5f * u, p)
                p.color = Color.argb((235 * enter).roundToInt(), 0, 0, 0)
                cv.drawTextMid(line, cx, y, p)
            }
            p.setFont(false, 500, 22f * u); p.color = Color.argb(170, 0, 0, 0)
            cv.drawTextMid(song.title.lowercase(), cx, h * 0.90f, p)
        }
        18 -> { // Wall of text: lyric wall, current line lit, smooth scroll
            cv.drawColor(Color.rgb(10, 10, 12))
            if (song.cues.isNotEmpty()) {
                val rows = 9; val rowH = h * 0.088f
                val scrollFrac = easeInOut(cueProgress(song, idx, time)) * 0.0 // rows step on cue, entry eases below
                val enter = cueEnter(song, idx, time)
                for (r in 0 until rows) {
                    val k = idx - 4 + r
                    val cue = song.cues[((k % song.cues.size) + song.cues.size) % song.cues.size]
                    val cur = k == idx
                    val y = h * 0.16f + r * rowH + ((1 - enter) * rowH * 0.35f).toFloat()
                    p.setFont(st.serif, if (cur) 900 else 500, (if (cur) 40f else 30f) * u * st.fontScale)
                    p.textAlign = Paint.Align.LEFT
                    p.color = if (cur) mixWhite(accent, 0.25)
                        else Color.argb(max(36, 150 - abs(r - 4) * 28), 255, 255, 255)
                    // repeat short lines to fill the wall width
                    var line = cue.en
                    while (p.measureText(line) < w * 0.92f && line.length < 90) line += "  ·  " + cue.en
                    cv.drawTextMid(line, pad, y, p)
                }
            }
            titleBlock(cv, song, st, cx, h * 0.08f, w * 0.8f, u)
        }
        19 -> { // Notes app: cream paper, typed lines, yellow highlight
            cv.drawColor(Color.rgb(250, 248, 243))
            p.color = Color.rgb(255, 204, 0)
            cv.drawRoundRect(RectF(pad, h * 0.07f, pad + 54f * u, h * 0.07f + 8f * u), 4f * u, 4f * u, p)
            p.setFont(false, 900, 40f * u); p.textAlign = Paint.Align.LEFT; p.color = Color.rgb(28, 28, 30)
            cv.drawTextMid(song.title.ifEmpty { "歌词" }, pad, h * 0.15f, p)
            p.setFont(false, 500, 22f * u); p.color = Color.argb(140, 0, 0, 0)
            cv.drawTextMid(song.artist, pad, h * 0.15f + 40f * u, p)
            val enter = cueEnter(song, idx, time)
            for (r in 0 until 6) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cur = k == idx
                val y = h * 0.34f + r * h * 0.095f + if (cur) ((1 - enter) * 10f * u).toFloat() else 0f
                p.setFont(false, if (cur) 700 else 500, (if (cur) 34f else 28f) * u * st.fontScale)
                if (cur) {
                    val tw = min(p.measureText(song.cues[k].en), w - pad * 2)
                    p.color = Color.argb(110, 255, 214, 64)
                    cv.drawRoundRect(RectF(pad - 8f * u, y - 24f * u, pad + tw + 8f * u, y + 24f * u), 8f * u, 8f * u, p)
                }
                p.color = if (cur) Color.rgb(20, 20, 22) else Color.argb(165, 0, 0, 0)
                cv.drawTextMid(song.cues[k].en, pad, y, p)
            }
        }
        20 -> { // Code rain: falling glyph columns, lyric glow center
            cv.drawColor(Color.argb(235, 2, 10, 6))
            val glyphs = "アイウエオカキクケコサシスセソ0123456789XYZ"
            val colW = 34f * u; val cols = (w / colW).toInt().coerceAtLeast(8)
            p.setFont(false, 500, 24f * u); p.textAlign = Paint.Align.CENTER
            for (c in 0 until cols) {
                val speed = 60f + (c * 37 % 70)
                val head = ((time * speed + c * 173) % (h + 320f * u)).toFloat() - 160f * u
                for (j in 0 until 9) {
                    val y = head - j * 30f * u
                    if (y < -30f * u || y > h + 30f * u) continue
                    val ch = glyphs[((c * 13 + j * 7 + (time * 3).toInt()) % glyphs.length + glyphs.length) % glyphs.length]
                    p.color = if (j == 0) Color.argb(220, 190, 255, 205)
                        else Color.argb(max(18, 150 - j * 16), 40, 220, 110)
                    cv.drawTextMid(ch.toString(), c * colW + colW / 2, y, p)
                }
            }
            titleBlock(cv, song, st, cx, h * 0.16f, w * 0.8f, u)
            centeredLyric(cv, song, time, st, cx, h * 0.54f, w * 0.84f, u, 58f,
                Color.rgb(225, 255, 235), Color.argb(205, 170, 255, 200))
        }
        21 -> { // Chalkboard: dark board, chalk text, scribble underline
            cv.drawColor(Color.rgb(24, 38, 34))
            val rnd = java.util.Random(7)
            p.color = Color.argb(14, 255, 255, 255)
            repeat(90) { cv.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h, (1 + rnd.nextFloat() * 2.4f) * u, p) }
            titleBlock(cv, song, st, cx, h * 0.16f, w * 0.8f, u)
            cv.save(); cv.rotate(-0.6f, cx, h * 0.52f)
            centeredLyric(cv, song, time, st, cx, h * 0.52f, w * 0.84f, u, 60f,
                Color.argb(242, 245, 248, 244), Color.argb(205, 220, 232, 222))
            cv.restore()
            val enter = cueEnter(song, idx, time)
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            p.color = Color.argb((200 * enter).roundToInt(), 255, 235, 160); p.strokeWidth = 4f * u
            val uw = w * 0.34f * enter.toFloat()
            val path = Path()
            path.moveTo(cx - uw / 2, h * 0.66f)
            path.quadTo(cx, h * 0.66f + 10f * u, cx + uw / 2, h * 0.66f - 4f * u)
            cv.drawPath(path, p); p.style = Paint.Style.FILL
        }
        22 -> { // Crayon: cream paper, waxy color words, wobbly strokes
            cv.drawColor(Color.rgb(252, 246, 232))
            val crayons = listOf(Color.rgb(230, 70, 80), Color.rgb(245, 140, 40),
                Color.rgb(40, 150, 220), Color.rgb(60, 180, 110), Color.rgb(150, 90, 210))
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            for (i in 0 until 5) {
                p.color = Color.argb(90, Color.red(crayons[i]), Color.green(crayons[i]), Color.blue(crayons[i]))
                p.strokeWidth = 7f * u
                val y = h * (0.10f + i * 0.045f)
                val path = Path(); path.moveTo(pad, y)
                path.quadTo(w * 0.5f, y + (if (i % 2 == 0) 12f else -12f) * u, w - pad, y)
                cv.drawPath(path, p)
            }
            p.style = Paint.Style.FILL
            val text = if (idx >= 0) song.cues[idx].en else song.title
            val enter = cueEnter(song, idx, time)
            p.textAlign = Paint.Align.CENTER
            val size = p.fitFont(st.serif, 900, 58f * u * st.fontScale, text, w * 0.84f, 26f * u)
            val lines = wrapLines(p, text, w * 0.84f); val lh = size * 1.26f
            lines.forEachIndexed { li, line ->
                val y = h * 0.54f + ((1 - enter) * 14f * u).toFloat() + (li - (lines.size - 1) / 2f) * lh
                val words = line.split(" ")
                val totalW = p.measureText(line); var x = cx - totalW / 2
                p.textAlign = Paint.Align.LEFT
                words.forEachIndexed { wi, word ->
                    val c = crayons[(wi + li * 2) % crayons.size]
                    p.color = Color.argb((240 * enter).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))
                    cv.drawTextMid(word, x, y + sin(wi * 1.7) .toFloat() * 2.5f * u, p)
                    x += p.measureText(word) + p.measureText(" ")
                }
                p.textAlign = Paint.Align.CENTER
            }
            p.setFont(st.serif, 700, 26f * u); p.color = Color.argb(190, 90, 70, 50)
            cv.drawTextMid("${song.title} · ${song.artist}", cx, h * 0.88f, p)
        }
        23 -> { // Spectrum ring: cover disc + ring bars, lyric below
            val vr = min(w, h) * (if (portrait) 0.27f else 0.30f)
            val vy = h * (if (portrait) 0.30f else 0.44f)
            drawRingSpectrum(cv, cx, vy, vr * 1.04f, time, u, accent, spectrum)
            cv.save()
            val clip = Path(); clip.addCircle(cx, vy, vr, Path.Direction.CW); cv.clipPath(clip)
            if (song.cover != null) {
                val zoom = 1.03f + 0.02f * sin(time * 0.5).toFloat()
                cv.drawBitmap(song.cover!!, null,
                    RectF(cx - vr * zoom, vy - vr * zoom, cx + vr * zoom, vy + vr * zoom),
                    Paint(Paint.FILTER_BITMAP_FLAG))
            } else { p.color = rgba(accent, 0.8); cv.drawCircle(cx, vy, vr, p) }
            cv.restore()
            p.style = Paint.Style.STROKE; p.color = Color.argb(90, 255, 255, 255); p.strokeWidth = 2f * u
            cv.drawCircle(cx, vy, vr, p); p.style = Paint.Style.FILL
            titleBlock(cv, song, st, cx, vy + vr + 84f * u, w * 0.8f, u)
            centeredLyric(cv, song, time, st, cx, h * (if (portrait) 0.80f else 0.86f),
                w * 0.84f, u, 40f, Color.WHITE, Color.argb(205, 255, 255, 255))
        }
        24 -> { // Player card: now-playing card, cover + progress + lyric
            val cardW = min(w * 0.86f, 880f * u); val cardH = min(h * 0.72f, 560f * u)
            val x0 = cx - cardW / 2; val y0 = h / 2f - cardH / 2
            val bob = (sin(time * 0.9) * 4f * u).toFloat()
            p.setShadowLayer(60f * u, 0f, 28f * u, Color.argb(150, 0, 0, 0))
            p.color = Color.argb(238, 28, 28, 32)
            cv.drawRoundRect(RectF(x0, y0 + bob, x0 + cardW, y0 + cardH + bob), 36f * u, 36f * u, p)
            p.clearShadowLayer()
            val cov = cardH * 0.52f
            drawCoverCard(cv, x0 + cardW * 0.30f, y0 + bob + cardH * 0.40f, cov, u, song, accent, accent2)
            titleBlock(cv, song, st, x0 + cardW * 0.62f, y0 + bob + cardH * 0.30f, cardW * 0.42f, u)
            val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val prog = if (dur > 0) (time / dur).coerceIn(0.0, 1.0) else 0.0
            val bx0 = x0 + 48f * u; val bx1 = x0 + cardW - 48f * u; val by = y0 + bob + cardH * 0.74f
            p.color = Color.argb(52, 255, 255, 255)
            cv.drawRoundRect(RectF(bx0, by, bx1, by + 7f * u), 4f * u, 4f * u, p)
            p.color = rgba(accent, 0.95)
            cv.drawRoundRect(RectF(bx0, by, bx0 + ((bx1 - bx0) * prog).toFloat(), by + 7f * u), 4f * u, 4f * u, p)
            p.color = Color.WHITE
            cv.drawCircle(bx0 + ((bx1 - bx0) * prog).toFloat(), by + 3.5f * u, 11f * u, p)
            centeredLyric(cv, song, time, st, cx, y0 + bob + cardH * 0.88f, cardW * 0.86f, u, 34f,
                Color.WHITE, Color.argb(200, 255, 255, 255))
        }
        25 -> { // Spotify Canvas loop: full-bleed cover, 8s ping-pong zoom/pan
            val cover = song.cover
            if (cover != null) {
                val cycle = (time % 16.0) / 8.0
                val ping = if (cycle < 1) easeInOut(cycle) else easeInOut(2 - cycle)
                drawFullImage(cv, cover, w, h, (1.08 + 0.10 * ping).toFloat(),
                    ((ping - 0.5) * 36f * u).toFloat())
                p.shader = LinearGradient(0f, h * 0.55f, 0f, h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, Color.argb(190, 0, 0, 0)),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(0f, h * 0.55f, w.toFloat(), h.toFloat(), p); p.shader = null
            }
            titleBlock(cv, song, st, cx, h * 0.14f, w * 0.8f, u)
            centeredLyric(cv, song, time, st, cx, h * 0.84f, w * 0.84f, u, 44f,
                Color.WHITE, Color.argb(210, 255, 255, 255))
        }
        26 -> { // AI MV real-footage montage: section images, lyric-boundary cuts, cover-melt fallback
            val imgs = st.footageImages
            if (imgs.isEmpty()) {
                titleBlock(cv, song, st, cx, h * 0.16f, w * 0.8f, u)
                bigLyric(cv, song, time, st, accent, cx, h * 0.56f, w * 0.84f, u, 56f, glow = true)
                p.setFont(st.serif, 500, 22f * u); p.textAlign = Paint.Align.CENTER
                p.color = Color.argb(170, 255, 255, 255)
                cv.drawTextMid("实景素材加载中…", cx, h * 0.88f, p)
            } else {
                val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
                // Section boundaries snapped to nearest cue starts (lyric cuts)
                val bounds = (1 until imgs.size).map { s ->
                    val target = dur * s / imgs.size
                    song.cues.minByOrNull { abs(it.t - target) }?.t ?: target
                }
                var sec = bounds.count { time >= it }
                sec = sec.coerceIn(0, imgs.size - 1)
                val secStart = if (sec == 0) 0.0 else bounds[sec - 1]
                val secEnd = if (sec < bounds.size) bounds[sec] else dur
                val local = ((time - secStart) / max(0.5, secEnd - secStart)).coerceIn(0.0, 1.0)
                val ken = easeInOut(local)
                drawFullImage(cv, imgs[sec], w, h, (1.06 + 0.09 * ken).toFloat(),
                    ((ken - 0.5) * 30f * u).toFloat(), grade = footageGrade(st.footageStyle))
                // crossfade into next section over the last 0.55s (beat/lyric cut, eased)
                val remain = secEnd - time
                if (sec < imgs.size - 1 && remain < 0.55) {
                    val a = easeInOut(1 - remain / 0.55)
                    drawFullImage(cv, imgs[sec + 1], w, h, 1.06f, 0f, (255 * a).roundToInt(), footageGrade(st.footageStyle))
                }
                p.shader = LinearGradient(0f, h * 0.52f, 0f, h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, Color.argb(205, 0, 0, 0)),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(0f, h * 0.52f, w.toFloat(), h.toFloat(), p); p.shader = null
                titleBlock(cv, song, st, cx, h * 0.13f, w * 0.8f, u)
                centeredLyric(cv, song, time, st, cx, h * 0.82f, w * 0.86f, u, 50f,
                    Color.WHITE, Color.argb(215, 255, 255, 255))
            }
        }
        else -> bigLyric(cv, song, time, st, accent, cx, h * 0.52f, w * 0.84f, u, 64f)
    }
    drawTemplateChrome(cv, w, h, song, time, st, accent, u)
}

fun drawFrame(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style,
              spectrum: FloatArray? = null, fadeAlpha: Float = 1f) {
    val portrait = h > w
    val u = min(w, h) / 720f
    val wall = time * 1000.0
    val (accent, accent2) = accents(song.cover)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)

    /* background: melted cover + liquefy slices + breathing zoom */
    cv.drawColor(Color.rgb(11, 12, 15))
    val bg = buildBgComposite(w, h, st, song, accent, accent2)
    val zoom = (1.04 + 0.035 * sin(wall * 0.00007)).toFloat()
    cv.save()
    cv.translate(w / 2f, h / 2f); cv.scale(zoom, zoom); cv.translate(-w / 2f, -h / 2f)
    if (st.liquefy && song.cover != null) {
        val slice = max(4, (7 * u).roundToInt())
        var y = 0
        while (y < h) {
            val off = (sin(y * 0.012 + wall * 0.00045) * 14 * u + sin(y * 0.004 - wall * 0.00023) * 22 * u).toFloat()
            cv.drawBitmap(bg, Rect(0, y, w, min(h, y + slice)),
                RectF(off, y.toFloat(), off + w, min(h, y + slice).toFloat()), null)
            y += slice
        }
    } else cv.drawBitmap(bg, 0f, 0f, null)
    cv.restore()
    cv.drawBitmap(overlayCache(w, h), 0f, 0f, null)
    currentFontFamily = st.fontFamily
    if (st.template != 0) {
        drawTemplate(cv, w, h, song, time, st, spectrum, accent, accent2, u)
        if (st.grain) {
            val rnd = java.util.Random((time * 24).toLong())
            val pp = Paint(); pp.alpha = 13
            val shader = BitmapShader(noise(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            val m = Matrix(); m.setTranslate(-rnd.nextInt(90).toFloat(), -rnd.nextInt(90).toFloat())
            shader.setLocalMatrix(m); pp.shader = shader
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), pp)
        }
        if (fadeAlpha < 1f) cv.drawColor(Color.argb(((1 - fadeAlpha) * 255).roundToInt(), 0, 0, 0))
        return
    }

    val pad = 52f * u
    val title = song.title; val artist = song.artist; val album = song.album

    /* hook: top-left, accent bar + bold */
    if (st.hook.isNotBlank()) {
        p.textAlign = Paint.Align.LEFT
        val hs = p.fitFont(st.serif, 900, 30f * u, st.hook, w * 0.62f, 18f * u)
        p.color = rgba(accent, 0.95)
        cv.drawRect(pad, pad - 2f * u, pad + 5f * u, pad - 2f * u + hs * 1.15f, p)
        p.setShadowLayer(12f * u, 0f, 2f * u, Color.argb(153, 0, 0, 0))
        p.color = Color.WHITE
        cv.drawTextMid(st.hook, pad + 18f * u, pad + hs * 0.55f, p)
        p.clearShadowLayer()
    }
    /* watermark */
    if (st.watermark.isNotBlank()) {
        p.setFont(st.serif, 500, 22f * u); p.textAlign = Paint.Align.RIGHT
        p.color = Color.argb(158, 255, 255, 255)
        if (portrait) cv.drawTextMid(st.watermark, w * 0.80f, h * 0.755f, p)
        else cv.drawTextMid(st.watermark, w - pad, pad + 16f * u, p)
    }

    /* layout (HTML numbers) */
    var lyricCX: Float; var lyricW: Float; var lyricCY: Float
    var titleCX: Float; var titleY: Float; var alignLeft = false
    when {
        st.layout == 2 -> {
            val vr = min(w, h) * (if (portrait) 0.30f else 0.255f)
            val vx = if (portrait) w * 0.46f else w / 2f; val vy = h * (if (portrait) 0.23f else 0.36f)
            drawVinyl(cv, vx, vy, vr, time, u, song, st, accent, accent2)
            if (st.showSpectrum) drawRingSpectrum(cv, vx, vy, vr, time, u, accent, spectrum)
            titleCX = vx; titleY = vy + vr + 88f * u
            lyricCX = vx; lyricW = if (portrait) w * 0.76f else w - pad * 2.4f
            lyricCY = h * (if (portrait) 0.65f else 0.865f)
        }
        portrait -> {
            val vr = w * 0.30f; val vx = w * 0.46f; val vy = h * 0.235f
            if (st.layout == 1) {
                drawVinyl(cv, vx, vy, vr, time, u, song, st, accent, accent2)
                if (st.showSpectrum) drawRingSpectrum(cv, vx, vy, vr, time, u, accent, spectrum)
            } else drawCoverCard(cv, vx, vy, vr * 2, u, song, accent, accent2)
            titleCX = vx; titleY = vy + vr + (if (st.layout == 1) 92f else 56f) * u
            lyricCX = vx; lyricW = w * 0.76f; lyricCY = h * 0.645f
        }
        else -> {
            val vr = h * 0.315f; val vx = w * 0.265f; val vy = h * 0.50f
            if (st.layout == 1) {
                drawVinyl(cv, vx, vy, vr, time, u, song, st, accent, accent2)
                if (st.showSpectrum) drawRingSpectrum(cv, vx, vy, vr, time, u, accent, spectrum)
            } else drawCoverCard(cv, vx, vy, vr * 1.72f, u, song, accent, accent2)
            alignLeft = true
            titleCX = w * 0.505f; titleY = h * 0.235f
            lyricCX = w * 0.505f; lyricW = w * 0.445f; lyricCY = h * 0.615f
        }
    }
    // native align control (extra vs HTML): shift text block in landscape
    if (!portrait && st.layout != 2 && st.align != 0) {
        val shift = if (st.align == 1) lyricW * 0.18f else lyricW * 0.36f
        titleCX += shift; lyricCX += shift
    }

    /* title / artist */
    p.textAlign = if (alignLeft) Paint.Align.LEFT else Paint.Align.CENTER
    val tSize = p.fitFont(st.serif, 900, (if (portrait) 46f else 50f) * u, title,
        if (alignLeft) lyricW else w - pad * 2, 24f * u)
    p.setShadowLayer(16f * u, 0f, 3f * u, Color.argb(166, 0, 0, 0))
    p.color = Color.WHITE
    if (title.isNotEmpty()) cv.drawTextMid(title, titleCX, titleY, p)
    p.clearShadowLayer()
    val sub = listOf(artist, if (album.isNotEmpty()) "《$album》" else "").filter { it.isNotEmpty() }.joinToString("  ·  ")
    if (sub.isNotEmpty()) {
        p.fitFont(st.serif, 500, 25f * u, sub, if (alignLeft) lyricW else w - pad * 2, 15f * u)
        p.color = Color.argb(199, 255, 255, 255)
        cv.drawTextMid(sub, titleCX, titleY + tSize * 0.72f + 18f * u, p)
    }
    if (alignLeft && title.isNotEmpty()) {
        p.color = rgba(accent, 0.9)
        cv.drawRect(titleCX, titleY + tSize * 0.72f + 44f * u,
            titleCX + 44f * u, titleY + tSize * 0.72f + 44f * u + 3.5f * u, p)
    }

    val lyricTop = titleY + tSize * 0.72f + (if (sub.isNotEmpty()) 58f else 26f) * u
    drawLyrics(cv, song, time, lyricCX, lyricCY, lyricW, u, alignLeft,
        lyricTop, if (portrait) h * 0.76f else h - 52f * u, st, accent)

    if (st.showSpectrum && st.layout == 0 && !portrait)
        drawBottomSpectrum(cv, w, h, time, u, pad, accent, spectrum)

    if (st.grain) {
        val rnd = java.util.Random((time * 24).toLong())
        val ox = -rnd.nextInt(90).toFloat(); val oy = -rnd.nextInt(90).toFloat()
        p.alpha = 13
        val tile = noise(); val shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        val m = Matrix(); m.setTranslate(ox, oy); shader.setLocalMatrix(m)
        p.shader = shader
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null; p.alpha = 255
    }

    /* progress + time */
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
    val prog = if (dur > 0) min(1.0, time / dur) else 0.0
    p.color = Color.argb(46, 255, 255, 255)
    cv.drawRect(0f, h - 4f * u, w.toFloat(), h.toFloat(), p)
    p.color = rgba(accent, 0.95)
    cv.drawRect(0f, h - 4f * u, (w * prog).toFloat(), h.toFloat(), p)
    p.setFont(st.serif, 500, 21f * u)
    p.color = Color.argb(184, 255, 255, 255)
    if (portrait) { p.textAlign = Paint.Align.LEFT; cv.drawTextMid("${fmtTime(time)} / ${fmtTime(dur)}", pad, h * 0.755f, p) }
    else { p.textAlign = Paint.Align.RIGHT; cv.drawTextMid("${fmtTime(time)} / ${fmtTime(dur)}", w - pad, h - 30f * u, p) }

    if (fadeAlpha < 1f) cv.drawColor(Color.argb(((1 - fadeAlpha) * 255).roundToInt(), 0, 0, 0))
}

private fun drawLyrics(cv: Canvas, song: Song, t: Double, cx: Float, cy: Float, maxW: Float, u: Float,
                       alignLeft: Boolean, topBound: Float, bottomBound: Float, st: Style, accent: Int) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.textAlign = if (alignLeft) Paint.Align.LEFT else Paint.Align.CENTER
    if (song.cues.isEmpty()) {
        p.setFont(st.serif, 500, 27f * u); p.color = Color.argb(140, 255, 255, 255)
        cv.drawTextMid(if (song.title.isNotEmpty()) "歌词还没抓到，可在第 2 步手动填"
                       else "", cx, cy, p)
        return
    }
    val idx = song.cues.indexOfLast { it.t <= t }
    if (idx >= 0) {
        val dt = if (lyricLastT >= 0) (t - lyricLastT) * 1000 else 16.7
        if (abs(lyricAnim - idx) > 3 || dt < 0 || dt > 1000) lyricAnim = idx.toDouble()
        val f = 1 - exp(-dt.coerceIn(1.0, 100.0) / 130.0)
        lyricAnim += (idx - lyricAnim) * f
        if (abs(idx - lyricAnim) < 0.002) lyricAnim = idx.toDouble()
    }
    lyricLastT = t
    val center = st.layout == 2
    val baseSize = (if (center) 42f else 44f) * u * st.fontScale
    val (layouts, centers) = lyricLayouts(p, song, maxW, u, baseSize, center, st)
    val a0 = lyricAnim.coerceIn(0.0, (song.cues.size - 1).toDouble())
    val i0 = floor(a0).toInt(); val frac = (a0 - i0).toFloat()
    val scroll = centers[i0] + if (i0 + 1 < song.cues.size) (centers[i0 + 1] - centers[i0]) * frac else 0f
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4

    for (k in song.cues.indices) {
        val dist = k - lyricAnim; val ad = abs(dist)
        if (ad > 2.6) continue
        if (center && dist < -0.45) continue
        val y = cy + (centers[k] - scroll)
        val lay = layouts[k]
        val scale = (1 - 0.16 * min(ad, 2.0)).toFloat()
        var alpha = max(0.14, 1 - 0.40 * ad)
        val fadeZone = 54f * u
        if (y < topBound + fadeZone) alpha *= max(0f, (y - topBound) / fadeZone).toDouble()
        if (y > bottomBound - fadeZone) alpha *= max(0f, (bottomBound - y) / fadeZone).toDouble()
        if (alpha <= 0.01) continue
        val isCur = k == idx
        cv.save()
        cv.translate(cx, y); cv.scale(scale, scale)
        val top = -lay.h / 2
        if (alignLeft && ad < 0.6) {
            p.color = rgba(accent, 0.95 * (1 - ad / 0.6))
            cv.drawRoundRect(RectF(-20f * u, top + 4f * u, -20f * u + 4.5f * u, top + 4f * u + lay.h - 8f * u),
                2.5f * u, 2.5f * u, p)
        }
        p.setFont(st.serif, if (isCur) 900 else 700, lay.mainSize)
        var prog = 0.0
        if (isCur) {
            val cue = song.cues[k]
            if (st.karaoke && !st.transFirst && cue.words.isNotEmpty()) {
                // Word-by-word karaoke: fill advances per word (Whisper word
                // timestamps when present, otherwise interpolated), smooth
                // within each word, weighted by word length.
                val total = cue.words.sumOf { it.text.length.coerceAtLeast(1) }.toDouble()
                var filled = 0.0
                for (w in cue.words) {
                    val len = w.text.length.coerceAtLeast(1).toDouble()
                    filled += when {
                        t >= w.end -> len
                        t <= w.start -> 0.0
                        else -> len * ((t - w.start) / max(0.05, w.end - w.start)).coerceIn(0.0, 1.0)
                    }
                }
                prog = (filled / max(1.0, total)).coerceIn(0.0, 1.0)
            } else {
                val nextT = if (k + 1 < song.cues.size) song.cues[k + 1].t else dur
                prog = ((t - cue.t) / max(0.4, nextT - cue.t)).coerceIn(0.0, 1.0)
            }
        }
        val widths = lay.mainLines.map { p.measureText(it) }
        var fillW = (prog * widths.sum()).toFloat()
        lay.mainLines.forEachIndexed { li, line ->
            val ly = top + lay.mainLH * (li + 0.5f)
            p.setShadowLayer((if (isCur) 15f else 7f) * u, 0f, 2f * u, Color.argb(184, 0, 0, 0))
            p.color = Color.argb((alpha * 255).roundToInt(), 255, 255, 255)
            cv.drawTextMid(line, 0f, ly, p)
            if (isCur && fillW > 0) {
                val lineFill = fillW.coerceIn(0f, widths[li]); fillW -= widths[li]
                if (lineFill > 0) {
                    cv.save()
                    val x0 = if (alignLeft) 0f else -widths[li] / 2
                    cv.clipRect(RectF(x0 - 2f * u, ly - lay.mainLH / 2, x0 + lineFill + 2f * u, ly + lay.mainLH / 2))
                    p.setShadowLayer(16f * u, 0f, 2f * u, rgba(accent, 0.55))
                    val fc = mixWhite(accent, 0.42)
                    p.color = Color.argb((alpha * 255).roundToInt(), Color.red(fc), Color.green(fc), Color.blue(fc))
                    cv.drawTextMid(line, 0f, ly, p)
                    cv.restore()
                }
            }
        }
        if (lay.subLines.isNotEmpty()) {
            p.setFont(st.serif, 500, lay.subSize)
            p.setShadowLayer(8f * u, 0f, 1.5f * u, Color.argb(179, 0, 0, 0))
            p.color = Color.argb((alpha * 0.86 * 255).roundToInt(), 255, 255, 255)
            val subTop = top + lay.mainLines.size * lay.mainLH + 10f * u
            lay.subLines.forEachIndexed { li, line ->
                cv.drawTextMid(line, 0f, subTop + lay.subLH * (li + 0.5f), p)
            }
        }
        p.clearShadowLayer()
        cv.restore()
    }
}

private var coverCardKey = ""
private var coverCardBmp: Bitmap? = null
private fun drawCoverCard(cv: Canvas, cx: Float, cy: Float, size: Float, u: Float,
                          song: Song, accent: Int, accent2: Int) {
    val padPx = (70f * u).roundToInt().coerceAtLeast(8)
    val key = "${size.roundToInt()},${song.cover?.let { System.identityHashCode(it) }},$accent,$accent2,$padPx"
    var bmp = coverCardBmp
    if (bmp == null || key != coverCardKey) {
        bmp = Bitmap.createBitmap(size.roundToInt() + padPx * 2, size.roundToInt() + padPx * 2, Bitmap.Config.ARGB_8888)
        drawCoverCardRaw(Canvas(bmp), bmp.width / 2f, bmp.height / 2f, size, u, song, accent, accent2)
        coverCardKey = key; coverCardBmp = bmp
    }
    cv.drawBitmap(bmp, cx - bmp.width / 2f, cy - bmp.height / 2f, null)
}
private fun drawCoverCardRaw(cv: Canvas, cx: Float, cy: Float, size: Float, u: Float,
                          song: Song, accent: Int, accent2: Int) {
    val x = cx - size / 2; val y = cy - size / 2; val r = 18f * u
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.setShadowLayer(55f * u, 0f, 24f * u, Color.argb(153, 0, 0, 0))
    p.color = Color.rgb(26, 28, 32)
    cv.drawRoundRect(RectF(x, y, x + size, y + size), r, r, p)
    p.clearShadowLayer()
    cv.save()
    val clip = Path(); clip.addRoundRect(RectF(x, y, x + size, y + size), r, r, Path.Direction.CW)
    cv.clipPath(clip)
    if (song.cover != null) cv.drawBitmap(song.cover!!, null, RectF(x, y, x + size, y + size), Paint(Paint.FILTER_BITMAP_FLAG))
    else {
        p.shader = LinearGradient(x, y, x + size, y + size, rgba(accent, 0.75), rgba(accent2, 0.75), Shader.TileMode.CLAMP)
        cv.drawRect(x, y, x + size, y + size, p); p.shader = null
    }
    // No white gloss over foreground cover (0.0.9): washed out, read as blur. Only background is blurred.
    cv.restore()
    p.style = Paint.Style.STROKE; p.strokeWidth = 1.4f * u; p.color = Color.argb(56, 255, 255, 255)
    cv.drawRoundRect(RectF(x, y, x + size, y + size), r, r, p)
}

private fun drawVinyl(cv: Canvas, cx: Float, cy: Float, r: Float, t: Double, u: Float,
                      song: Song, st: Style, accent: Int, accent2: Int) {
    val rot = (t * (2 * PI / 7.5)).toFloat() // ~7.5s per revolution
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader = RadialGradient(cx, cy, r * 1.45f,
        intArrayOf(rgba(accent, 0.30), Color.TRANSPARENT),
        floatArrayOf(0.28f, 1f), Shader.TileMode.CLAMP)
    cv.drawCircle(cx, cy, r * 1.45f, p); p.shader = null
    p.setShadowLayer(48f * u, 0f, 20f * u, Color.argb(166, 0, 0, 0))
    p.color = Color.rgb(10, 10, 12); cv.drawCircle(cx, cy, r, p)
    p.clearShadowLayer()
    p.shader = RadialGradient(cx - r * 0.35f, cy - r * 0.35f, r * 1.35f,
        intArrayOf(Color.rgb(38, 38, 43), Color.rgb(19, 19, 22), Color.rgb(8, 8, 10)),
        floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    cv.drawCircle(cx, cy, r, p); p.shader = null
    p.style = Paint.Style.STROKE
    for (i in 0 until 26) {
        val rr = r * (0.47f + i * 0.0205f)
        if (rr > r * 0.985f) break
        p.color = Color.argb(if (i % 3 == 0) 19 else 9, 255, 255, 255)
        p.strokeWidth = max(1f, r * 0.004f)
        cv.drawCircle(cx, cy, rr, p)
    }
    for (f in listOf(0.62f, 0.76f, 0.88f)) {
        p.color = Color.argb(33, 255, 255, 255); p.strokeWidth = r * 0.012f
        cv.drawCircle(cx, cy, r * f, p)
    }
    cv.save(); cv.translate(cx, cy); cv.rotate(Math.toDegrees(rot.toDouble()).toFloat())
    p.style = Paint.Style.FILL; p.color = Color.argb(26, 255, 255, 255)
    for (j in 0 until 40) {
        val a = j / 40.0 * 2 * PI; val rad = r * (0.55f + 0.4f * ((j * 37) % 10) / 10f)
        cv.drawCircle((cos(a) * rad).toFloat(), (sin(a) * rad).toFloat(), r * 0.006f, p)
    }
    cv.restore()
    // fixed light reflection arcs
    p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
    for ((start, sweep, alpha) in listOf(Triple(-2.25f, 0.85f, 26), Triple(0.85f, 0.6f, 15))) {
        p.color = Color.argb(alpha, 255, 255, 255); p.strokeWidth = r * 0.09f
        cv.drawArc(RectF(cx - r * 0.78f, cy - r * 0.78f, cx + r * 0.78f, cy + r * 0.78f),
            Math.toDegrees(start.toDouble()).toFloat(), Math.toDegrees(sweep.toDouble()).toFloat(), false, p)
    }
    p.color = Color.argb(51, 255, 255, 255); p.strokeWidth = 1.6f * u
    cv.drawCircle(cx, cy, r, p)
    // center label = album cover, rotating
    val lr = r * 0.44f
    cv.save(); cv.translate(cx, cy); cv.rotate(Math.toDegrees(rot.toDouble()).toFloat())
    val clip = Path(); clip.addCircle(0f, 0f, lr, Path.Direction.CW); cv.clipPath(clip)
    if (song.cover != null)
        cv.drawBitmap(song.cover!!, null, RectF(-lr, -lr, lr, lr), Paint(Paint.FILTER_BITMAP_FLAG))
    else {
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(-lr * 0.3f, -lr * 0.3f, lr * 1.3f,
            intArrayOf(Color.rgb(61, 64, 72), Color.rgb(23, 24, 28)), null, Shader.TileMode.CLAMP)
        cv.drawRect(-lr, -lr, lr, lr, p); p.shader = null
    }
    p.style = Paint.Style.FILL
    p.shader = RadialGradient(-lr * 0.4f, -lr * 0.4f, lr * 1.4f,
        intArrayOf(Color.argb(41, 255, 255, 255), Color.TRANSPARENT, Color.argb(97, 0, 0, 0)),
        floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP)
    cv.drawRect(-lr, -lr, lr, lr, p); p.shader = null
    cv.restore()
    p.style = Paint.Style.STROKE
    p.color = Color.argb(140, 0, 0, 0); p.strokeWidth = r * 0.014f; cv.drawCircle(cx, cy, lr, p)
    p.color = Color.argb(71, 255, 255, 255); p.strokeWidth = 1.2f * u; cv.drawCircle(cx, cy, lr * 0.94f, p)
    p.style = Paint.Style.FILL
    p.color = Color.rgb(216, 216, 220); cv.drawCircle(cx, cy, r * 0.045f, p)
    p.color = Color.rgb(58, 58, 64); cv.drawCircle(cx, cy, r * 0.02f, p)
    if (st.showTonearm) drawTonearm(cv, cx, cy, r, u, accent)
}

private fun drawTonearm(cv: Canvas, cx: Float, cy: Float, r: Float, u: Float, accent: Int) {
    val px = cx + r * 1.10f; val py = cy - r * 1.04f
    val aN = -0.62; val rad = r * 0.93f
    val ex = cx + (cos(aN) * rad).toFloat(); val ey = cy + (sin(aN) * rad).toFloat()
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.strokeCap = Paint.Cap.ROUND; p.style = Paint.Style.STROKE
    p.setShadowLayer(16f * u, 0f, 8f * u, Color.argb(140, 0, 0, 0))
    p.color = Color.rgb(201, 204, 212); p.strokeWidth = r * 0.042f
    cv.drawLine(px, py, ex, ey, p)
    p.clearShadowLayer()
    p.color = Color.argb(217, 255, 255, 255); p.strokeWidth = r * 0.015f
    cv.drawLine(px, py - r * 0.013f, ex, ey - r * 0.013f, p)
    cv.save(); cv.translate(ex, ey)
    cv.rotate(Math.toDegrees(atan2(ey - py, ex - px).toDouble()).toFloat() + 25.8f)
    p.style = Paint.Style.FILL; p.color = Color.rgb(28, 29, 33)
    cv.drawRoundRect(RectF(-r * 0.02f, -r * 0.045f, r * 0.15f, r * 0.045f), r * 0.03f, r * 0.03f, p)
    p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * u; p.color = Color.argb(89, 255, 255, 255)
    cv.drawRoundRect(RectF(-r * 0.02f, -r * 0.045f, r * 0.15f, r * 0.045f), r * 0.03f, r * 0.03f, p)
    p.style = Paint.Style.FILL; p.color = rgba(accent, 0.95)
    cv.drawRect(r * 0.10f, -r * 0.045f, r * 0.135f, r * 0.045f, p)
    cv.restore()
    p.shader = RadialGradient(px - r * 0.05f, py - r * 0.05f, r * 0.17f,
        intArrayOf(Color.rgb(240, 241, 244), Color.rgb(155, 160, 170), Color.rgb(85, 91, 102)),
        floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
    cv.drawCircle(px, py, r * 0.155f, p); p.shader = null
    p.color = Color.rgb(34, 36, 42); cv.drawCircle(px, py, r * 0.09f, p)
    p.color = Color.rgb(216, 219, 226); cv.drawCircle(px, py, r * 0.035f, p)
}

private fun drawRingSpectrum(cv: Canvas, cx: Float, cy: Float, r: Float, t: Double, u: Float,
                             accent: Int, spectrum: FloatArray?) {
    val n = 72; val bars = spectrumBars(n, t, spectrum)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.strokeCap = Paint.Cap.ROUND; p.style = Paint.Style.STROKE; p.strokeWidth = 3.2f * u
    for (i in 0 until n) {
        val a = i.toFloat() / n * 2 * PI.toFloat() - (PI / 2).toFloat()
        val len = (6 + bars[i] * 52) * u
        p.color = if (i % 6 == 0) rgba(accent, 0.85) else Color.argb(140, 255, 255, 255)
        cv.drawLine(cx + cos(a) * (r + 10f * u), cy + sin(a) * (r + 10f * u),
            cx + cos(a) * (r + 10f * u + len), cy + sin(a) * (r + 10f * u + len), p)
    }
}
private fun drawBottomSpectrum(cv: Canvas, w: Int, h: Int, t: Double, u: Float, pad: Float,
                               accent: Int, spectrum: FloatArray?) {
    val n = 56; val bars = spectrumBars(n, t, spectrum)
    val bw = (w - pad * 2) / n; val baseY = h - 46f * u; val maxH = 36f * u
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    for (i in 0 until n) {
        val bh = max(3f * u, bars[i] * maxH)
        p.color = if (i % 7 == 0) rgba(accent, 0.9) else Color.argb(128, 255, 255, 255)
        val x = pad + i * bw + bw * 0.22f
        cv.drawRoundRect(RectF(x, baseY - bh, x + bw * 0.56f, baseY), 2f * u, 2f * u, p)
    }
}

/* ================= cover (HTML drawBiliCover) ================= */
private fun rankedCoverLyric(song: Song, offset: Int): Cue? {
    val counts = HashMap<String, Int>(); val first = HashMap<String, Int>()
    song.cues.forEachIndexed { i, c ->
        val k = c.en.trim().lowercase()
        if (k.isNotEmpty()) { counts[k] = (counts[k] ?: 0) + 1; if (k !in first) first[k] = i }
    }
    if (counts.isEmpty()) return null
    val scored = counts.keys.map { k ->
        val c = song.cues[first[k]!!]; val len = c.en.trim().length; var score = 0.0
        score += min(counts[k]!! - 1, 4) * 3
        score += when { len in 10..46 -> 4.0; len in 6..60 -> 1.5; else -> -3.0 }
        if (c.zh.isNotEmpty() && c.zh != c.en) score += 2
        val pos = if (song.cues.isNotEmpty()) first[k]!!.toDouble() / song.cues.size else 0.0
        if (pos > 0.18 && pos < 0.85) score += 1.5
        if (Regex("^(oh|yeah|la|na|hey|woo|ah)[\\s,!.]*$", RegexOption.IGNORE_CASE).matches(c.en.trim())) score -= 6
        c to score
    }.sortedByDescending { it.second }
    return scored[offset % scored.size].first
}

fun drawCover(song: Song, w: Int, h: Int, st: Style): Bitmap {
    currentFontFamily = st.fontFamily
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val g = Canvas(bmp)
    val (accent, accent2) = accents(song.cover)
    val useAi = st.aiBg != null
    val brand = if (useAi) Color.rgb(225, 29, 72) else accent
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    g.drawColor(Color.rgb(11, 12, 15))
    if (useAi) {
        val ab = st.aiBg!!
        val s = max(w.toFloat() / ab.width, h.toFloat() / ab.height)
        val dw = ab.width * s; val dh = ab.height * s
        g.drawBitmap(ab, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2),
            Paint(Paint.FILTER_BITMAP_FLAG))
    } else if (song.cover != null) {
        val img = song.cover!!
        val bgBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val bgx = Canvas(bgBmp)
        val div = 8
        val small = Bitmap.createBitmap(max(8, w / div), max(8, h / div), Bitmap.Config.ARGB_8888)
        val sg = Canvas(small)
        val s = max(small.width.toFloat() / img.width, small.height.toFloat() / img.height) * 1.45f
        val dw = img.width * s; val dh = img.height * s
        val bp = Paint(Paint.FILTER_BITMAP_FLAG)
        val cm = ColorMatrix(); cm.setSaturation(1.65f)
        cm.postConcat(ColorMatrix(floatArrayOf(1.04f,0f,0f,0f,0f, 0f,1.04f,0f,0f,0f, 0f,0f,1.04f,0f,0f, 0f,0f,0f,1f,0f)))
        bp.colorFilter = ColorMatrixColorFilter(cm)
        sg.drawBitmap(img, null, RectF((small.width - dw) / 2, (small.height - dh) / 2,
            (small.width + dw) / 2, (small.height + dh) / 2), bp)
        bgx.drawBitmap(small, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        var y = 0
        while (y < h) {
            val off = (sin(y * 0.016) * 20 + sin(y * 0.005 + 1.3) * 30 + sin(y * 0.045) * 6).toFloat()
            g.drawBitmap(bgBmp, Rect(0, y, w, min(h, y + 6)), RectF(off, y.toFloat(), off + w, min(h, y + 6).toFloat()), null)
            y += 6
        }
        p.shader = RadialGradient(w * 0.78f, h * 0.3f, w * 0.6f,
            intArrayOf(Color.argb(51, 225, 29, 72), Color.argb(41, 49, 46, 129), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
    } else {
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
            Color.rgb(38, 42, 51), Color.rgb(16, 18, 24), Shader.TileMode.CLAMP)
        g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = RadialGradient(w * 0.72f, h * 0.42f, w * 0.55f,
            intArrayOf(rgba(accent, 0.42), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
    }
    g.drawColor(if (useAi) Color.argb(77, 0, 0, 0) else Color.argb(107, 7, 8, 11))
    if (useAi) {
        p.shader = LinearGradient(0f, 0f, w * 0.66f, 0f,
            intArrayOf(Color.argb(199, 0, 0, 0), Color.argb(107, 0, 0, 0), Color.TRANSPARENT),
            floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP)
        g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
    }
    p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
        intArrayOf(Color.argb(97, 0, 0, 0), Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(148, 0, 0, 0)),
        floatArrayOf(0f, 0.35f, 0.75f, 1f), Shader.TileMode.CLAMP)
    g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null

    val lyric = rankedCoverLyric(song, st.coverLayout)
    val variant = ((st.coverLayout % 3) + 3) % 3

    fun lyricBlock(x: Float, y: Float, maxW: Float, alignCenter: Boolean, maxSize: Float, maxLines: Int): Float {
        if (lyric == null) return y
        val text = lyric.en.trim()
        var size = maxSize; var lines: List<String> = listOf(text)
        while (size > 40) {
            p.setFont(false, 900, size); lines = wrapLines(p, text, maxW)
            if (lines.size <= maxLines) break
            size -= 6
        }
        p.setFont(false, 900, size)
        p.textAlign = if (alignCenter) Paint.Align.CENTER else Paint.Align.LEFT
        val lh = size * 1.18f
        lines.forEachIndexed { i, line ->
            val ly = y + lh * (i + 0.5f)
            p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND
            p.strokeWidth = max(6f, size * 0.11f); p.color = Color.argb(107, 0, 0, 0)
            p.setShadowLayer(18f, 0f, 5f, Color.argb(140, 0, 0, 0))
            g.drawTextMid(line, x, ly, p)
            p.style = Paint.Style.FILL
            p.color = if (i == lines.size - 1 && lines.size > 1) mixWhite(brand, 0.48) else Color.WHITE
            g.drawTextMid(line, x, ly, p)
        }
        p.clearShadowLayer()
        var endY = y + lh * lines.size
        if (lyric.zh.isNotBlank() && lyric.zh.trim() != text) {
            p.setFont(false, 500, 30f)
            val zhLines = wrapLines(p, lyric.zh.trim(), maxW).take(2)
            p.color = Color.argb(204, 255, 255, 255)
            p.setShadowLayer(12f, 0f, 2f, Color.argb(153, 0, 0, 0))
            zhLines.forEachIndexed { i, line -> g.drawTextMid(line, x, endY + 30f + i * 42f, p) }
            p.clearShadowLayer()
            endY += 24f + zhLines.size * 42f
        }
        return endY
    }
    fun songBlock(x: Float, y: Float, maxW: Float, alignCenter: Boolean) {
        p.textAlign = if (alignCenter) Paint.Align.CENTER else Paint.Align.LEFT
        val titleText = if (song.title.isEmpty()) "hANDs#dB" else "《${song.title}》"
        val ts = p.fitFont(false, 900, 44f, titleText, maxW, 28f)
        p.setShadowLayer(14f, 0f, 3f, Color.argb(166, 0, 0, 0))
        p.color = Color.WHITE; g.drawTextMid(titleText, x, y + 24f, p)
        if (song.artist.isNotEmpty()) {
            p.fitFont(false, 500, 29f, song.artist, maxW, 20f)
            p.color = Color.argb(209, 255, 255, 255)
            g.drawTextMid(song.artist, x, y + 24f + ts * 0.62f + 26f, p)
        }
        p.clearShadowLayer()
    }
    fun coverCard(cx: Float, cy: Float, size: Float, rot: Float) {
        g.save(); g.translate(cx, cy); g.rotate(Math.toDegrees(rot.toDouble()).toFloat())
        p.setShadowLayer(60f, 0f, 26f, Color.argb(166, 0, 0, 0))
        p.color = Color.rgb(26, 28, 32)
        g.drawRoundRect(RectF(-size / 2, -size / 2, size / 2, size / 2), 26f, 26f, p)
        p.clearShadowLayer()
        g.save()
        val clip = Path()
        clip.addRoundRect(RectF(-size / 2, -size / 2, size / 2, size / 2), 26f, 26f, Path.Direction.CW)
        g.clipPath(clip)
        if (song.cover != null) {
            val img = song.cover!!
            val side = min(img.width, img.height)
            g.drawBitmap(img, Rect((img.width - side) / 2, (img.height - side) / 2,
                (img.width + side) / 2, (img.height + side) / 2),
                RectF(-size / 2, -size / 2, size / 2, size / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            p.shader = LinearGradient(-size / 2, -size / 2, size / 2, size / 2,
                rgba(accent, 0.9), rgba(accent2, 0.9), Shader.TileMode.CLAMP)
            g.drawRect(-size / 2, -size / 2, size / 2, size / 2, p); p.shader = null
            p.setFont(false, 900, size * 0.42f); p.textAlign = Paint.Align.CENTER
            p.color = Color.argb(235, 255, 255, 255)
            g.drawTextMid("♪", 0f, 10f, p)
        }
        // No gloss over cover card (0.0.9).
        g.restore()
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = Color.argb(71, 255, 255, 255)
        g.drawRoundRect(RectF(-size / 2, -size / 2, size / 2, size / 2), 26f, 26f, p)
        p.style = Paint.Style.FILL
        g.restore()
    }

    if (h > w) {
        val cardSize = min(w * 0.64f, h * 0.34f)
        val cardCy = h * (if (h >= 1920) 0.24f else 0.27f)
        p.shader = RadialGradient(w / 2f, cardCy, w * 0.62f,
            intArrayOf(rgba(brand, 0.34), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        g.drawCircle(w / 2f, cardCy, w * 0.62f, p); p.shader = null
        coverCard(w / 2f, cardCy, cardSize, -0.015f)
        p.color = rgba(brand, 0.97)
        g.drawRect(w / 2f - 30f, cardCy + cardSize / 2 + 44f, w / 2f + 30f, cardCy + cardSize / 2 + 51f, p)
        val hy = lyricBlock(w / 2f, cardCy + cardSize / 2 + 78f, w - 180f, true, 72f, 3)
        val songY = min(max(hy + 36f, h * 0.68f), h * 0.80f)
        songBlock(w / 2f, songY, w - 180f, true)
    } else if (variant == 2) {
        coverCard(w / 2f, 252f, 320f, -0.02f)
        val hy = lyricBlock(w / 2f, 448f, w - 260f, true, 58f, 2)
        songBlock(w / 2f, max(hy + 22f, 640f), w - 260f, true)
    } else {
        val coverCx = if (variant == 0) 940f else 340f
        val textX = if (variant == 0) 72f else 648f
        val textW = 560f
        p.shader = RadialGradient(coverCx, 400f, 420f,
            intArrayOf(rgba(brand, 0.34), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        g.drawCircle(coverCx, 400f, 420f, p); p.shader = null
        coverCard(coverCx, 400f, 500f, if (variant == 0) -0.022f else 0.022f)
        p.color = rgba(brand, 0.97)
        g.drawRect(textX + 2f, 132f, textX + 62f, 139f, p)
        val hy = lyricBlock(textX, 168f, textW, false, 80f, 3)
        songBlock(textX, max(hy + 34f, 556f), textW, false)
    }
    return bmp
}
