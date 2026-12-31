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
        drawBitmapCover(g, small, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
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

/* ---- auto-layout frame state: set by drawFrame/drawCover each frame ---- */
private var frameW = 0
private var frameH = 0
/** Ellipsize [text] so it never paints wider than [maxW] at the paint's current font. */
private fun ellipsize(p: Paint, text: String, maxW: Float): String {
    if (maxW <= 0f || p.measureText(text) <= maxW) return text
    var t = text
    while (t.isNotEmpty() && p.measureText(t + "…") > maxW) t = t.dropLast(1)
    return t.trimEnd() + "…"
}
/**
 * Clamp a centered text block (center [cy], height [blockH]) inside the frame:
 * Portrait (Douyin safe rect): top >= 0.09h, bottom <= 0.72h, so no lyric/
 * title block ever reaches the watermark/time row (0.755h), bottom info,
 * spectrum or progress. Landscape+square: top >= 36u, bottom <= h-70u.
 */
private fun clampBlockCy(cy: Float, blockH: Float, u: Float): Float {
    if (frameW <= 0 || frameH <= 0) return cy
    val portrait = frameH > frameW
    // Douyin 9:16 safe rect: content top >= 0.09h, bottom <= 0.72h (above the
    // bottom info area and the watermark/time row at 0.755h).
    val topMin = if (portrait) max(36f * u, frameH * 0.09f) else 36f * u
    val bottomMax = if (portrait) frameH * 0.72f else frameH - 70f * u
    var c = cy
    val lo = topMin + blockH / 2
    val hi = max(lo, bottomMax - blockH / 2)
    return c.coerceIn(lo, hi)
}
/** Portrait centered text: cx = w/2, width <= 0.72w (clear of right action rail x>0.86w). */
private fun safeCx(cx: Float): Float = if (frameH > frameW && frameW > 0) frameW / 2f else cx
private fun safeMaxW(maxW: Float): Float =
    if (frameH > frameW && frameW > 0) min(maxW, frameW * 0.72f) else maxW
/** Center-crop cover-fit bitmap into [dst] preserving aspect; never stretches. */
private fun drawBitmapCover(cv: Canvas, bmp: Bitmap, dst: RectF, paint: Paint? = null) {
    val dstAspect = dst.width() / max(1f, dst.height())
    val srcAspect = bmp.width.toFloat() / max(1, bmp.height)
    val src = if (srcAspect > dstAspect) {
        val sw = (bmp.height * dstAspect).roundToInt().coerceIn(1, bmp.width)
        Rect((bmp.width - sw) / 2, 0, (bmp.width + sw) / 2, bmp.height)
    } else {
        val sh = (bmp.width / dstAspect).roundToInt().coerceIn(1, bmp.height)
        Rect(0, (bmp.height - sh) / 2, bmp.width, (bmp.height + sh) / 2)
    }
    cv.drawBitmap(bmp, src, dst, paint)
}
/** Shrink font stepwise until [text] wraps to <= [maxLines] lines within [maxW]. */
private fun shrinkWrap(p: Paint, serif: Boolean, weight: Int, baseSize: Float,
                       minSize: Float, text: String, maxW: Float, maxLines: Int = 2): Pair<Float, List<String>> {
    var size = baseSize
    p.setFont(serif, weight, size)
    var lines = wrapLines(p, text, maxW)
    var guard = 0
    while (lines.size > maxLines && size > minSize && guard++ < 12) {
        size = max(minSize, size * 0.92f)
        p.setFont(serif, weight, size)
        lines = wrapLines(p, text, maxW)
    }
    p.setFont(serif, weight, size)
    return size to lines.take(maxLines).map { ellipsize(p, it, maxW) }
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
        var guard = 0
        while (subLines.size > 2 && subSize > 14f * u && guard++ < 4) {
            subSize *= 0.88f; p.setFont(st.serif, 500, subSize); subLines = wrapLines(p, subText, maxW)
        }
        p.setFont(st.serif, 500, subSize)
        subLines = subLines.take(2).map { ellipsize(p, it, maxW) }
    }
    p.setFont(st.serif, 900, mainSize)
    mainLines = mainLines.take(3).map { ellipsize(p, it, maxW) }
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
    // cover-fit center crop (zoom widens the crop window, pan shifts it); aspect preserved
    val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha; colorFilter = grade }
    val dw = w * zoom; val dh = h * zoom
    drawBitmapCover(cv, bmp, RectF((w - dw) / 2 + panX, (h - dh) / 2, (w + dw) / 2 + panX, (h + dh) / 2), p)
}
/** Centered lyric with entry rise/fade; color-parameterized for light templates. */
private fun centeredLyric(cv: Canvas, song: Song, time: Double, st: Style, cxIn: Float, cyIn: Float,
                          maxWIn: Float, u: Float, base: Float, color: Int, subColor: Int) {
    val cx = safeCx(cxIn); val maxW = safeMaxW(maxWIn)
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.textAlign = Paint.Align.CENTER
    val idx = cueAt(song, time)
    val text = if (idx >= 0) song.cues[idx].en else song.title
    val zh = if (idx >= 0 && st.showTrans && song.cues[idx].zh != text) song.cues[idx].zh else ""
    val enter = cueEnter(song, idx, time)
    val (size, lines) = shrinkWrap(p, st.serif, 900, base * u * st.fontScale, 24f * u, text, maxW)
    val lh = size * 1.24f
    var zhSize = max(19f * u, size * 0.34f); var zhLines: List<String> = emptyList()
    if (zh.isNotEmpty()) {
        val r = shrinkWrap(p, st.serif, 500, zhSize, 15f * u, zh, maxW)
        zhSize = r.first; zhLines = r.second
    }
    val zhLH = zhSize * 1.3f
    val blockH = lines.size * lh + if (zhLines.isNotEmpty()) 14f * u + zhLines.size * zhLH else 0f
    val cy = clampBlockCy(cyIn, blockH, u)
    val rise = ((1 - enter) * 18f * u).toFloat()
    val top = cy - blockH / 2 + rise
    p.setFont(st.serif, 900, size)
    p.color = Color.argb((Color.alpha(color) * enter).roundToInt(),
        Color.red(color), Color.green(color), Color.blue(color))
    lines.forEachIndexed { i, line -> cv.drawTextMid(line, cx, top + lh * (i + 0.5f), p) }
    if (zhLines.isNotEmpty()) {
        p.setFont(st.serif, 500, zhSize)
        p.color = Color.argb((Color.alpha(subColor) * enter).roundToInt(),
            Color.red(subColor), Color.green(subColor), Color.blue(subColor))
        val zhTop = top + lines.size * lh + 14f * u
        zhLines.forEachIndexed { i, line -> cv.drawTextMid(line, cx, zhTop + zhLH * (i + 0.5f), p) }
    }
}
private fun drawTemplateChrome(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style, accent: Int, u: Float) {
    currentFontFamily = st.fontFamily
    val p = Paint(Paint.ANTI_ALIAS_FLAG); val portrait = h > w; val pad = 52f * u
    val light = st.template in listOf(17, 19, 22) // brat / notes / crayon: dark chrome
    if (st.watermark.isNotBlank()) {
        p.setFont(st.serif, 500, 22f * u); p.textAlign = Paint.Align.RIGHT
        p.color = if (light) Color.argb(150, 0, 0, 0) else Color.argb(158, 255, 255, 255)
        if (portrait) cv.drawTextMid(st.watermark, w - pad, h * 0.755f, p)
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
                     cxIn: Float, cyIn: Float, maxWIn: Float, u: Float, base: Float, glow: Boolean = false) {
    val cx = safeCx(cxIn); val maxW = safeMaxW(maxWIn)
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.textAlign = Paint.Align.CENTER
    val idx = cueAt(song, time)
    val text = if (idx >= 0) song.cues[idx].en else song.title
    val zh = if (idx >= 0 && st.showTrans && song.cues[idx].zh != text) song.cues[idx].zh else ""
    val (size, lines) = shrinkWrap(p, st.serif, 900, base * u * st.fontScale, 26f * u, text, maxW)
    val lh = size * 1.24f
    var zhSize = max(20f * u, size * 0.34f); var zhLines: List<String> = emptyList()
    if (zh.isNotEmpty()) {
        val r = shrinkWrap(p, st.serif, 500, zhSize, 15f * u, zh, maxW)
        zhSize = r.first; zhLines = r.second
    }
    val zhLH = zhSize * 1.3f
    val blockH = lines.size * lh + if (zhLines.isNotEmpty()) 16f * u + zhLines.size * zhLH else 0f
    val cy = clampBlockCy(cyIn, blockH, u)
    val prog = cueProgress(song, idx, time)
    val enter = cueEnter(song, idx, time)
    val top = cy - blockH / 2 + ((1 - enter) * 16f * u).toFloat()
    p.setFont(st.serif, 900, size)
    lines.forEachIndexed { i, line ->
        val y = top + lh * (i + 0.5f)
        if (glow) p.setShadowLayer(34f * u, 0f, 0f, rgba(accent, 0.85))
        else p.setShadowLayer(16f * u, 0f, 3f * u, Color.argb(170, 0, 0, 0))
        p.color = Color.argb((120 * enter).roundToInt(), 255, 255, 255)
        cv.drawTextMid(line, cx, y, p)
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
    if (zhLines.isNotEmpty()) {
        p.setFont(st.serif, 500, zhSize); p.color = Color.argb(205, 255, 255, 255)
        val zhTop = top + lines.size * lh + 16f * u
        zhLines.forEachIndexed { i, line -> cv.drawTextMid(line, cx, zhTop + zhLH * (i + 0.5f), p) }
    }
}
/**
 * Song title (<=2 lines, auto-shrink) + artist·《album》 (<=2 lines).
 * [y] = center of first title line. Returns full block height; block bottom
 * is approx y - 28u + height, so lyrics can start at y + height (28u gap).
 */
private fun titleBlock(cv: Canvas, song: Song, st: Style, cxIn: Float, y: Float, maxWIn: Float, u: Float,
                       alignLeft: Boolean = false, alignRight: Boolean = false): Float {
    val centered = !alignLeft && !alignRight
    val cx = if (centered) safeCx(cxIn) else cxIn
    val maxW = if (centered) safeMaxW(maxWIn) else maxWIn
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.textAlign = when { alignLeft -> Paint.Align.LEFT; alignRight -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
    val (ts, titleLines) = if (song.title.isNotEmpty())
        shrinkWrap(p, st.serif, 900, 46f * u, 24f * u, song.title, maxW) else 46f * u to emptyList()
    val titleLH = ts * 1.18f
    val sub = listOf(song.artist, if (song.album.isNotEmpty()) "《${song.album}》" else "")
        .filter { it.isNotEmpty() }.joinToString("  ·  ")
    var subSize = 24f * u; var subLines: List<String> = emptyList()
    if (sub.isNotEmpty()) {
        val r = shrinkWrap(p, st.serif, 500, 24f * u, 15f * u, sub, maxW)
        subSize = r.first; subLines = r.second
    }
    val subLH = subSize * 1.3f
    val titleSpan = if (titleLines.isEmpty()) 0f else (titleLines.size - 1) * titleLH
    val subFirstOff = titleSpan + ts * 0.72f + 16f * u
    val bottomOff = when {
        subLines.isNotEmpty() -> subFirstOff + (subLines.size - 1) * subLH + subSize * 0.62f
        titleLines.isNotEmpty() -> titleSpan + ts * 0.62f
        else -> 0f
    }
    val blockH = bottomOff + ts * 0.62f
    val dy = clampBlockCy(y - ts * 0.62f + blockH / 2, blockH, u) - (y - ts * 0.62f + blockH / 2)
    p.setFont(st.serif, 900, ts)
    p.setShadowLayer(16f * u, 0f, 3f * u, Color.argb(166, 0, 0, 0)); p.color = Color.WHITE
    titleLines.forEachIndexed { i, line -> cv.drawTextMid(line, cx, y + dy + i * titleLH, p) }
    p.clearShadowLayer()
    if (subLines.isNotEmpty()) {
        p.setFont(st.serif, 500, subSize)
        p.color = Color.argb(199, 255, 255, 255)
        subLines.forEachIndexed { i, line -> cv.drawTextMid(line, cx, y + dy + subFirstOff + i * subLH, p) }
    }
    return blockH
}
private fun drawTemplate(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style,
                         spectrum: FloatArray?, accent: Int, accent2: Int, u: Float) {
    val portrait = h > w
    val stacked = h >= w // square stacks like portrait (side-by-side would touch the cover)
    val pad = 52f * u
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val cx = w / 2f // truly centered in every aspect
    val idx = cueAt(song, time)
    // Douyin safe rect (portrait): content top >= 0.09h, bottom <= 0.72h.
    val lyricBottom = if (portrait) h * 0.72f else h - 70f * u
    val contentTop = if (portrait) h * 0.09f else 36f * u
    when (st.template) {
        1, 16 -> { // 经典黑胶 / 黑胶频谱 (ring spectrum in grooves)
            if (stacked) {
                val vr = min(w * 0.26f, h * 0.17f) // disc <= 0.52w portrait
                val vy = contentTop + vr + 68f * u // ring spectrum top inside safe rect
                drawVinyl(cv, cx, vy, vr, time, u, song, st, accent, accent2)
                drawRingSpectrum(cv, cx, vy, vr * (if (st.template == 16) 0.82f else 1.0f), time, u, accent, spectrum)
                val titleY = vy + vr + 104f * u // clear of ring bars (vr+68u)
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                drawLyrics(cv, song, time, cx, (lyricTop + lyricBottom) / 2, w * 0.72f, u, false, lyricTop, lyricBottom, st, accent)
            } else {
                val vr = min(w, h) * 0.30f; val vx = w * 0.30f; val vy = h * 0.48f
                drawVinyl(cv, vx, vy, vr, time, u, song, st, accent, accent2)
                drawRingSpectrum(cv, vx, vy, vr * (if (st.template == 16) 0.82f else 1.0f), time, u, accent, spectrum)
                val x0 = max(w * 0.54f, vx + vr + 84f * u); val colW = w - pad - x0
                val titleY = h * 0.22f
                val th = titleBlock(cv, song, st, x0, titleY, colW, u, alignLeft = true)
                val lyricTop = titleY + th + 16f * u
                drawLyrics(cv, song, time, x0, (lyricTop + lyricBottom) / 2, colW, u, true, lyricTop, lyricBottom, st, accent)
            }
        }
        2 -> { // 经典居中
            if (stacked) {
                val vr = min(w * 0.26f, h * 0.16f); val vy = contentTop + vr
                drawCoverCard(cv, cx, vy, vr * 2, u, song, accent, accent2)
                val titleY = vy + vr + 52f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                drawLyrics(cv, song, time, cx, (lyricTop + lyricBottom) / 2, w * 0.72f, u, false, lyricTop, lyricBottom, st, accent)
            } else {
                val vr = min(w, h) * 0.19f; val vy = h * 0.27f
                drawCoverCard(cv, cx, vy, vr * 2, u, song, accent, accent2)
                val titleY = vy + vr + 52f * u
                val th = titleBlock(cv, song, st, cx, titleY, w - pad * 2, u)
                val lyricTop = titleY + th
                drawLyrics(cv, song, time, cx, (lyricTop + lyricBottom) / 2, w - pad * 2.4f, u, false, lyricTop, lyricBottom, st, accent)
            }
        }
        3 -> { // 浮名: huge type, word light
            val th = titleBlock(cv, song, st, cx, max(contentTop + 40f * u, h * 0.16f), w * 0.72f, u)
            bigLyric(cv, song, time, st, accent, cx, if (portrait) h * 0.50f else h * 0.54f,
                w * (if (portrait) 0.72f else 0.86f), u, 92f, glow = true)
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
            if (stacked) {
                val vr = min(w * 0.24f, h * 0.15f); val vy = contentTop + vr
                drawCoverCard(cv, cx, vy, vr * 2, u, song, accent, accent2)
                val titleY = vy + vr + 52f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                bigLyric(cv, song, time, st, accent, cx, (lyricTop + lyricBottom) / 2, w * 0.72f, u, 52f)
            } else {
                val vr = min(w, h) * 0.24f; val vx = w * 0.27f; val vy = h * 0.46f
                drawCoverCard(cv, vx, vy, vr * 2, u, song, accent, accent2)
                val x0 = max(w * 0.46f, vx + vr + 64f * u); val colW = w - pad - x0
                val titleY = h * 0.28f
                val th = titleBlock(cv, song, st, x0, titleY, colW, u, alignLeft = true)
                val lyricTop = titleY + th + 16f * u
                drawLyrics(cv, song, time, x0, (lyricTop + lyricBottom) / 2, colW, u, true, lyricTop, lyricBottom, st, accent)
            }
        }
        5 -> { // 群唱气泡: chat bubbles, rows inside safe rect
            val titleY = max(contentTop + 40f * u, h * 0.13f)
            val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
            val rows = 5
            val areaTop = titleY + th + 12f * u
            val areaBot = if (portrait) h * 0.70f else h - 90f * u
            val spacing = (areaBot - areaTop) / rows
            val leftX = if (portrait) w * 0.14f else pad
            val rightX = if (portrait) w * 0.86f else w - pad
            for (r in 0 until rows) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cue = song.cues[k]; val cur = k == idx
                val leftSide = k % 2 == 0
                p.setFont(st.serif, if (cur) 900 else 500, (if (cur) 34f else 27f) * u * st.fontScale)
                val maxBw = min(rightX - leftX, if (portrait) w * 0.72f else w * 0.66f)
                val tw = min(p.measureText(cue.en), maxBw - 44f * u)
                val bw = tw + 44f * u; val bh = min((if (cur) 72f else 60f) * u, spacing - 10f * u)
                val bx = if (leftSide) leftX else rightX - bw
                val by = areaTop + r * spacing + (spacing - bh) / 2
                p.color = if (cur) rgba(accent, 0.92) else Color.argb(52, 255, 255, 255)
                cv.drawRoundRect(RectF(bx, by, bx + bw, by + bh), bh / 2, bh / 2, p)
                p.textAlign = Paint.Align.LEFT
                p.color = if (cur) Color.WHITE else Color.argb(215, 255, 255, 255)
                cv.drawTextMid(ellipsize(p, cue.en, tw), bx + 22f * u, by + bh / 2, p)
            }
        }
        6 -> { // 心象散字: scattered characters clear of title + safe rect
            val titleY = max(contentTop + 40f * u, h * 0.14f)
            val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
            val text = if (idx >= 0) song.cues[idx].en else song.title
            val chars = text.filter { !it.isWhitespace() }.take(28)
            val prog = cueProgress(song, idx, time)
            val zoneTop = titleY + th + 24f * u
            val zoneBot = if (portrait) h * 0.62f else h * 0.78f
            val zoneCy = (zoneTop + zoneBot) / 2
            chars.forEachIndexed { i, ch ->
                val seed = (i * 2654435761L) % 1000 / 1000.0
                val seed2 = ((i + 7) * 40503L) % 1000 / 1000.0
                val ang = seed * 2 * PI + time * 0.05
                val rad = min(w, h) * (0.13f + 0.22f * seed2.toFloat())
                val x = (cx + (cos(ang) * rad * 1.15).toFloat())
                    .coerceIn(if (portrait) w * 0.16f else pad, if (portrait) w * 0.84f else w - pad)
                val y = (zoneCy + (sin(ang) * rad * 0.72).toFloat() + (sin(time * 0.8 + i) * 8f * u).toFloat())
                    .coerceIn(zoneTop + 30f * u, zoneBot)
                val lit = i.toDouble() / max(1, chars.length) <= prog
                p.setFont(st.serif, 900, (44f + 30f * seed2.toFloat()) * u * st.fontScale)
                p.textAlign = Paint.Align.CENTER
                if (lit) p.setShadowLayer(26f * u, 0f, 0f, rgba(accent, 0.9)) else p.clearShadowLayer()
                p.color = if (lit) mixWhite(accent, 0.3) else Color.argb(105, 255, 255, 255)
                cv.drawTextMid(ch.toString(), x, y, p)
            }
            p.clearShadowLayer()
            if (idx >= 0 && st.showTrans && song.cues[idx].zh.isNotEmpty() && song.cues[idx].zh != text) {
                val (zs, zlines) = shrinkWrap(p, st.serif, 500, 26f * u, 16f * u, song.cues[idx].zh, safeMaxW(w * 0.8f))
                val zlh = zs * 1.3f; val blockH = zlines.size * zlh
                val zcy = clampBlockCy(if (portrait) h * 0.68f else h * 0.86f, blockH, u)
                p.setFont(st.serif, 500, zs); p.textAlign = Paint.Align.CENTER
                p.color = Color.argb(210, 255, 255, 255)
                zlines.forEachIndexed { i, line ->
                    cv.drawTextMid(line, cx, zcy - blockH / 2 + zlh * (i + 0.5f), p)
                }
            }
        }
        7 -> { // 云阶: ascending steps inside bounds, text truncated to remaining width
            val titleY = max(contentTop + 40f * u, h * 0.12f)
            val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
            val areaTop = titleY + th + 20f * u
            val areaBot = if (portrait) h * 0.70f else h - 90f * u
            val rows = 6; val spacing = (areaBot - areaTop) / rows
            val leftX = if (portrait) w * 0.14f else pad
            val rightX = if (portrait) w * 0.86f else w - pad
            for (r in 0 until rows) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cur = k == idx
                val x = leftX + r * (rightX - leftX) * 0.09f
                val y = areaBot - (r + 0.5f) * spacing
                p.color = if (cur) rgba(accent, 0.85) else Color.argb(40, 255, 255, 255)
                cv.drawRoundRect(RectF(x, y + 16f * u, min(x + w * 0.34f, rightX), y + 22f * u), 3f * u, 3f * u, p)
                p.setFont(st.serif, if (cur) 900 else 500, (if (cur) 38f else 28f) * u * st.fontScale)
                p.textAlign = Paint.Align.LEFT
                p.color = if (cur) Color.WHITE else Color.argb(190, 255, 255, 255)
                cv.drawTextMid(ellipsize(p, song.cues[k].en, rightX - x), x, y, p)
            }
        }
        8 -> { // 时计齿轮: gear rings + clock ticks
            if (stacked) {
                val vr = min(w * 0.21f, h * 0.135f) // gear outer diameter <= 0.60w
                val vy = contentTop + vr * 1.42f
                drawGearRings(cv, cx, vy, vr, time, u, accent)
                drawVinyl(cv, cx, vy, vr, time, u, song, st, accent, accent2)
                val titleY = vy + vr * 1.42f + 52f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                bigLyric(cv, song, time, st, accent, cx,
                    if (portrait) max(h * 0.66f, (lyricTop + lyricBottom) / 2) else (lyricTop + lyricBottom) / 2,
                    w * 0.72f, u, 46f)
            } else {
                val vr = min(w, h) * 0.26f; val vy = h * 0.44f; val vx = w * 0.30f
                drawGearRings(cv, vx, vy, vr, time, u, accent)
                drawVinyl(cv, vx, vy, vr, time, u, song, st, accent, accent2)
                val x0 = max(w * 0.56f, vx + vr * 1.42f + 48f * u); val colW = w - pad - x0
                val titleY = h * 0.26f
                val th = titleBlock(cv, song, st, x0, titleY, colW, u, alignLeft = true)
                val lyricTop = titleY + th + 16f * u
                drawLyrics(cv, song, time, x0, (lyricTop + lyricBottom) / 2, colW, u, true, lyricTop, lyricBottom, st, accent)
            }
        }
        9 -> { // 凝彩: color blobs + glass lyric card ending <= 0.70h portrait
            for (k in 0 until 4) {
                val bx = w * (0.22f + 0.2f * k) + (sin(time * 0.25 + k * 1.7) * 60f * u).toFloat()
                val by = h * (0.28f + 0.16f * (k % 2)) + (cos(time * 0.2 + k) * 46f * u).toFloat()
                p.shader = RadialGradient(bx, by, min(w, h) * 0.34f,
                    intArrayOf(rgba(if (k % 2 == 0) accent else accent2, 0.5), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP)
                cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            }
            p.shader = null
            val titleY = max(contentTop + 40f * u, h * 0.17f)
            val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
            val cardTop = max(h * 0.28f, titleY + th + 16f * u)
            val cardBot = if (portrait) h * 0.70f else min(cardTop + h * 0.44f, h - 90f * u)
            val cw = w * (if (portrait) 0.84f else 0.62f)
            p.color = Color.argb(72, 255, 255, 255)
            cv.drawRoundRect(RectF(cx - cw / 2, cardTop, cx + cw / 2, cardBot), 36f * u, 36f * u, p)
            bigLyric(cv, song, time, st, accent, cx, (cardTop + cardBot) / 2, cw - 70f * u, u, 54f)
        }
        10 -> { // 商籁: sonnet, elegant serif
            val serifSt = st.copy(serif = true)
            val ruleTop = max(contentTop + 10f * u, h * 0.16f)
            p.color = rgba(accent, 0.8)
            cv.drawRect(cx - 60f * u, ruleTop, cx + 60f * u, ruleTop + 2.5f * u, p)
            titleBlock(cv, song, serifSt, cx, ruleTop + 56f * u, w * 0.72f, u)
            bigLyric(cv, song, time, serifSt, accent, cx, if (portrait) h * 0.50f else h * 0.55f,
                w * (if (portrait) 0.72f else 0.72f), u, 58f)
            val ruleBot = if (portrait) h * 0.68f else h * 0.82f
            p.color = rgba(accent, 0.8)
            cv.drawRect(cx - 60f * u, ruleBot, cx + 60f * u, ruleBot + 2.5f * u, p)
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
            if (portrait) {
                val th = titleBlock(cv, song, st, cx, h * 0.48f, w * 0.72f, u)
                bigLyric(cv, song, time, st, accent, cx, h * 0.67f, w * 0.72f, u, 50f, glow = true)
            } else {
                titleBlock(cv, song, st, cx, h * 0.56f, w * 0.8f, u)
                bigLyric(cv, song, time, st, accent, cx, h * 0.76f, w * 0.84f, u, 50f, glow = true)
            }
        }
        12 -> { // Apple Music blurred
            if (stacked) {
                val size = min(w * 0.54f, h * 0.34f); val vy = contentTop + size / 2
                drawCoverCard(cv, cx, vy, size, u, song, accent, accent2)
                val titleY = vy + size / 2 + 52f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                drawLyrics(cv, song, time, cx, (lyricTop + lyricBottom) / 2, w * 0.72f, u, false, lyricTop, lyricBottom, st, accent)
            } else {
                val size = min(w, h) * 0.40f; val vy = h * 0.30f
                drawCoverCard(cv, cx, vy, size, u, song, accent, accent2)
                val titleY = vy + size / 2 + 52f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.84f, u)
                val lyricTop = titleY + th
                drawLyrics(cv, song, time, cx, (lyricTop + lyricBottom) / 2, w * 0.70f, u, false, lyricTop, lyricBottom, st, accent)
            }
        }
        13 -> { // 巨字: giant word, one word at a time
            val cue = if (idx >= 0) song.cues[idx] else null
            val words = cue?.words?.takeIf { it.isNotEmpty() }
                ?: (cue?.en ?: song.title).split(Regex("\\s+")).filter { it.isNotEmpty() }
                    .map { Word(it, cue?.t ?: 0.0, cue?.t ?: 0.0) }
            val prog = cueProgress(song, idx, time)
            val wi = if (words.isEmpty()) 0 else min(words.size - 1, (prog * words.size).toInt())
            val word = words.getOrNull(wi)?.text ?: song.title
            titleBlock(cv, song, st, cx, max(contentTop + 40f * u, h * 0.16f), w * 0.72f, u)
            p.textAlign = Paint.Align.CENTER
            val size = p.fitFont(st.serif, 900, 170f * u * st.fontScale, word, safeMaxW(w * 0.9f), 40f * u)
            val wordCy = clampBlockCy(if (portrait) h * 0.42f else h * 0.46f, size * 1.24f, u)
            p.setShadowLayer(30f * u, 0f, 6f * u, Color.argb(180, 0, 0, 0))
            p.color = Color.WHITE
            cv.drawTextMid(ellipsize(p, word, safeMaxW(w * 0.9f)), cx, wordCy, p)
            p.clearShadowLayer()
            if (cue != null) {
                val (es, elines) = shrinkWrap(p, st.serif, 500, 30f * u, 18f * u, cue.en, safeMaxW(w * 0.84f))
                var zs = 26f * u; var zlines: List<String> = emptyList()
                if (st.showTrans && cue.zh.isNotEmpty() && cue.zh != cue.en) {
                    val r = shrinkWrap(p, st.serif, 500, 26f * u, 16f * u, cue.zh, safeMaxW(w * 0.84f))
                    zs = r.first; zlines = r.second
                }
                val elh = es * 1.3f; val zlh = zs * 1.3f
                val blockH = elines.size * elh + if (zlines.isNotEmpty()) 10f * u + zlines.size * zlh else 0f
                val blockCy = clampBlockCy(if (portrait) h * 0.63f else h * 0.68f, blockH, u)
                var y = blockCy - blockH / 2
                p.setFont(st.serif, 500, es); p.color = Color.argb(190, 255, 255, 255)
                elines.forEach { line -> cv.drawTextMid(line, cx, y + elh / 2, p); y += elh }
                if (zlines.isNotEmpty()) {
                    y += 10f * u
                    p.setFont(st.serif, 500, zs)
                    zlines.forEach { line -> cv.drawTextMid(line, cx, y + zlh / 2, p); y += zlh }
                }
            }
        }
        14 -> { // 打字机: typewriter reveal, mono
            currentFontFamily = 2
            val monoSt = st.copy(fontFamily = 2)
            titleBlock(cv, song, monoSt, cx, max(contentTop + 40f * u, h * 0.16f), w * 0.72f, u)
            val cue = if (idx >= 0) song.cues[idx] else null
            val full = cue?.en ?: song.title
            val prog = cueProgress(song, idx, time)
            val shown = full.take(max(1, (full.length * prog).roundToInt()))
            val blink = (time * 2).toInt() % 2 == 0
            p.textAlign = Paint.Align.CENTER
            val (ts2, lines) = shrinkWrap(p, false, 700, 54f * u * st.fontScale, 26f * u,
                shown + if (blink) "▌" else " ", safeMaxW(w * 0.84f), maxLines = 3)
            val lh = ts2 * 1.33f; val blockH = lines.size * lh
            val cy2 = clampBlockCy(if (portrait) h * 0.44f else h * 0.48f, blockH, u)
            p.setFont(false, 700, ts2); p.color = Color.WHITE
            lines.forEachIndexed { i, line ->
                cv.drawTextMid(line, cx, cy2 - blockH / 2 + lh * (i + 0.5f), p)
            }
            if (cue != null && st.showTrans && cue.zh.isNotEmpty() && cue.zh != full) {
                val (zs, zlines) = shrinkWrap(p, false, 500, 27f * u, 16f * u, cue.zh, safeMaxW(w * 0.84f))
                val zlh = zs * 1.3f; val zhH = zlines.size * zlh
                val zcy = clampBlockCy(if (portrait) h * 0.64f else h * 0.68f, zhH, u)
                p.setFont(false, 500, zs); p.color = Color.argb(205, 255, 255, 255)
                zlines.forEachIndexed { i, line ->
                    cv.drawTextMid(line, cx, zcy - zhH / 2 + zlh * (i + 0.5f), p)
                }
            }
        }
        15 -> { // 霓虹: neon sign, box ends <= 0.70h portrait
            val flicker = 0.92f + 0.08f * sin(time * 2.1).toFloat()
            val titleY = max(contentTop + 40f * u, h * 0.15f)
            val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
            val boxTop = max(h * 0.26f, titleY + th + 14f * u)
            val boxBot = if (portrait) h * 0.70f else min(boxTop + h * 0.52f, h - 90f * u)
            val bw = w * (if (portrait) 0.84f else 0.74f)
            p.style = Paint.Style.STROKE; p.strokeWidth = 3f * u
            p.color = rgba(accent, 0.75 * flicker)
            p.setShadowLayer(28f * u, 0f, 0f, rgba(accent, 0.9 * flicker))
            cv.drawRoundRect(RectF(cx - bw / 2, boxTop, cx + bw / 2, boxBot), 34f * u, 34f * u, p)
            p.clearShadowLayer(); p.style = Paint.Style.FILL
            bigLyric(cv, song, time, st, accent, cx, (boxTop + boxBot) / 2, bw - 80f * u, u, 62f, glow = true)
        }
        17 -> { // Brat: flat green, black lowercase
            cv.drawColor(Color.rgb(138, 206, 0))
            val text = (if (idx >= 0) song.cues[idx].en else song.title).lowercase()
            val enter = cueEnter(song, idx, time)
            p.textAlign = Paint.Align.CENTER
            val (size, lines) = shrinkWrap(p, false, 500, 64f * u * st.fontScale, 26f * u, text, safeMaxW(w * 0.78f))
            val lh = size * 1.18f; val blockH = lines.size * lh
            val cy2 = clampBlockCy(if (portrait) h * 0.42f else h * 0.48f, blockH, u)
            p.setFont(false, 500, size)
            lines.forEachIndexed { i, line ->
                val y = cy2 - blockH / 2 + lh * (i + 0.5f)
                p.color = Color.argb((70 * enter).roundToInt(), 0, 0, 0)
                cv.drawTextMid(line, cx + 1.5f * u, y + 1.5f * u, p)
                p.color = Color.argb((235 * enter).roundToInt(), 0, 0, 0)
                cv.drawTextMid(line, cx, y, p)
            }
            val (bs, blines) = shrinkWrap(p, false, 500, 22f * u, 15f * u, song.title.lowercase(), safeMaxW(w * 0.8f), maxLines = 1)
            val bcy = clampBlockCy(if (portrait) h * 0.68f else h - 70f * u, bs * 1.3f, u)
            p.setFont(false, 500, bs); p.color = Color.argb(170, 0, 0, 0)
            blines.forEach { cv.drawTextMid(it, cx, bcy, p) }
        }
        18 -> { // Wall of text: rows inside safe rect, title above rows
            cv.drawColor(Color.rgb(10, 10, 12))
            val titleY = max(contentTop + 40f * u, h * 0.12f)
            val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
            if (song.cues.isNotEmpty()) {
                val rows = 9
                val areaTop = max(if (portrait) h * 0.24f else h * 0.20f, titleY + th + 16f * u)
                val areaBot = if (portrait) h * 0.70f else h - 90f * u
                val rowH = (areaBot - areaTop) / rows
                val enter = cueEnter(song, idx, time)
                val leftX = if (portrait) w * 0.14f else pad
                val rightX = if (portrait) w * 0.86f else w - pad
                cv.save(); cv.clipRect(RectF(leftX, areaTop, rightX, areaBot))
                for (r in 0 until rows) {
                    val k = idx - 4 + r
                    val cue = song.cues[((k % song.cues.size) + song.cues.size) % song.cues.size]
                    val cur = k == idx
                    val y = areaTop + (r + 0.5f) * rowH + ((1 - enter) * rowH * 0.2f).toFloat()
                    val fs = min((if (cur) 40f else 30f) * u * st.fontScale, rowH * 0.62f)
                    p.setFont(st.serif, if (cur) 900 else 500, fs)
                    p.textAlign = Paint.Align.LEFT
                    p.color = if (cur) mixWhite(accent, 0.25)
                        else Color.argb(max(36, 150 - abs(r - 4) * 28), 255, 255, 255)
                    var line = cue.en
                    while (p.measureText(line) < (rightX - leftX) && line.length < 90) line += "  ·  " + cue.en
                    cv.drawTextMid(ellipsize(p, line, rightX - leftX), leftX, y, p)
                }
                cv.restore()
            }
        }
        19 -> { // Notes app: cream paper, typed lines, yellow highlight
            cv.drawColor(Color.rgb(250, 248, 243))
            val leftX = if (portrait) w * 0.14f else pad
            val rightX = if (portrait) w * 0.86f else w - pad
            val topY = max(contentTop + 20f * u, h * 0.12f)
            p.color = Color.rgb(255, 204, 0)
            cv.drawRoundRect(RectF(leftX, topY, leftX + 54f * u, topY + 8f * u), 4f * u, 4f * u, p)
            p.textAlign = Paint.Align.LEFT; p.color = Color.rgb(28, 28, 30)
            val (ns, nlines) = shrinkWrap(p, false, 900, 40f * u, 24f * u,
                song.title.ifEmpty { "歌词" }, rightX - leftX, maxLines = 2)
            p.setFont(false, 900, ns)
            nlines.forEachIndexed { i, line -> cv.drawTextMid(line, leftX, topY + 52f * u + i * ns * 1.2f, p) }
            val artistY = topY + 52f * u + nlines.size * ns * 1.2f + 18f * u
            p.setFont(false, 500, 22f * u); p.color = Color.argb(140, 0, 0, 0)
            cv.drawTextMid(ellipsize(p, song.artist, rightX - leftX), leftX, artistY, p)
            val enter = cueEnter(song, idx, time)
            val areaTop = artistY + 44f * u
            val areaBot = if (portrait) h * 0.70f else h - 90f * u
            val rows = 6; val spacing = (areaBot - areaTop) / rows
            for (r in 0 until rows) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cur = k == idx
                val y = areaTop + (r + 0.5f) * spacing + if (cur) ((1 - enter) * 10f * u).toFloat() else 0f
                p.setFont(false, if (cur) 700 else 500, (if (cur) 34f else 28f) * u * st.fontScale)
                val shown = ellipsize(p, song.cues[k].en, rightX - leftX)
                if (cur) {
                    val tw = p.measureText(shown)
                    p.color = Color.argb(110, 255, 214, 64)
                    cv.drawRoundRect(RectF(leftX - 8f * u, y - 24f * u, leftX + tw + 8f * u, y + 24f * u), 8f * u, 8f * u, p)
                }
                p.color = if (cur) Color.rgb(20, 20, 22) else Color.argb(165, 0, 0, 0)
                cv.drawTextMid(shown, leftX, y, p)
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
            titleBlock(cv, song, st, cx, max(contentTop + 40f * u, h * 0.16f), w * 0.72f, u)
            centeredLyric(cv, song, time, st, cx, if (portrait) h * 0.48f else h * 0.54f, w * 0.84f, u, 58f,
                Color.rgb(225, 255, 235), Color.argb(205, 170, 255, 200))
        }
        21 -> { // Chalkboard: dark board, chalk text, scribble underline
            cv.drawColor(Color.rgb(24, 38, 34))
            val rnd = java.util.Random(7)
            p.color = Color.argb(14, 255, 255, 255)
            repeat(90) { cv.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h, (1 + rnd.nextFloat() * 2.4f) * u, p) }
            titleBlock(cv, song, st, cx, max(contentTop + 40f * u, h * 0.16f), w * 0.72f, u)
            val lyricCy = if (portrait) h * 0.46f else h * 0.52f
            cv.save(); cv.rotate(-0.6f, cx, lyricCy)
            centeredLyric(cv, song, time, st, cx, lyricCy, w * 0.84f, u, 60f,
                Color.argb(242, 245, 248, 244), Color.argb(205, 220, 232, 222))
            cv.restore()
            val enter = cueEnter(song, idx, time)
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            p.color = Color.argb((200 * enter).roundToInt(), 255, 235, 160); p.strokeWidth = 4f * u
            val uw = w * 0.34f * enter.toFloat()
            val uy = if (portrait) h * 0.62f else h * 0.66f
            val path = Path()
            path.moveTo(cx - uw / 2, uy)
            path.quadTo(cx, uy + 10f * u, cx + uw / 2, uy - 4f * u)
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
                val y = max(contentTop + 16f * u, h * 0.10f) + i * h * 0.04f
                val path = Path(); path.moveTo(if (portrait) w * 0.14f else pad, y)
                path.quadTo(w * 0.5f, y + (if (i % 2 == 0) 12f else -12f) * u, if (portrait) w * 0.86f else w - pad, y)
                cv.drawPath(path, p)
            }
            p.style = Paint.Style.FILL
            val text = if (idx >= 0) song.cues[idx].en else song.title
            val enter = cueEnter(song, idx, time)
            p.textAlign = Paint.Align.CENTER
            val (size, lines) = shrinkWrap(p, st.serif, 900, 58f * u * st.fontScale, 26f * u, text, safeMaxW(w * 0.84f))
            val lh = size * 1.26f; val blockH = lines.size * lh
            val cy2 = clampBlockCy(if (portrait) h * 0.48f else h * 0.54f, blockH, u)
            p.setFont(st.serif, 900, size)
            lines.forEachIndexed { li, line ->
                val y = cy2 - blockH / 2 + lh * (li + 0.5f) + ((1 - enter) * 14f * u).toFloat()
                val words = line.split(" ")
                val totalW = p.measureText(line); var x = cx - totalW / 2
                p.textAlign = Paint.Align.LEFT
                words.forEachIndexed { wi, word ->
                    val c = crayons[(wi + li * 2) % crayons.size]
                    p.color = Color.argb((240 * enter).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))
                    cv.drawTextMid(word, x, y + sin(wi * 1.7).toFloat() * 2.5f * u, p)
                    x += p.measureText(word) + p.measureText(" ")
                }
                p.textAlign = Paint.Align.CENTER
            }
            val (bs, blines) = shrinkWrap(p, st.serif, 700, 26f * u, 16f * u,
                "${song.title} · ${song.artist}", safeMaxW(w * 0.84f), maxLines = 1)
            val bcy = clampBlockCy(if (portrait) h * 0.68f else h - 70f * u, bs * 1.3f, u)
            p.setFont(st.serif, 700, bs); p.color = Color.argb(190, 90, 70, 50)
            blines.forEach { cv.drawTextMid(it, cx, bcy, p) }
        }
        23 -> { // Spectrum ring: cover disc + ring bars, lyric below
            if (stacked) {
                val vr = min(w * 0.24f, h * 0.15f)
                val vy = contentTop + vr * 1.04f + 68f * u // ring bars top inside safe rect
                drawRingSpectrum(cv, cx, vy, vr * 1.04f, time, u, accent, spectrum)
                drawDiscCover(cv, cx, vy, vr, time, u, song, accent, p)
                val titleY = vy + vr * 1.04f + 96f * u // clear of ring bars
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                centeredLyric(cv, song, time, st, cx, (lyricTop + lyricBottom) / 2,
                    w * 0.72f, u, 40f, Color.WHITE, Color.argb(205, 255, 255, 255))
            } else {
                val vr = min(w, h) * 0.21f; val vy = h * 0.32f // shrunk so title+lyric fit above time row
                drawRingSpectrum(cv, cx, vy, vr * 1.04f, time, u, accent, spectrum)
                drawDiscCover(cv, cx, vy, vr, time, u, song, accent, p)
                val titleY = vy + vr * 1.04f + 96f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.8f, u)
                val lyricTop = titleY + th
                centeredLyric(cv, song, time, st, cx, (lyricTop + lyricBottom) / 2,
                    w * 0.84f, u, 36f, Color.WHITE, Color.argb(205, 255, 255, 255))
            }
        }
        24 -> { // Player card: cover and title side-by-side, no overlap; card inside safe rect
            val cardW = min(if (portrait) w * 0.84f else w * 0.86f, 880f * u)
            val cardH = if (portrait) min(h * 0.56f, 600f * u) else min(h * 0.72f, 560f * u)
            val x0 = cx - cardW / 2
            val y0 = if (portrait) h * 0.10f else h / 2f - cardH / 2
            val bob = (sin(time * 0.9) * 4f * u).toFloat()
            val cardTop = y0 + bob; val cardBot = cardTop + cardH
            p.setShadowLayer(60f * u, 0f, 28f * u, Color.argb(150, 0, 0, 0))
            p.color = Color.argb(238, 28, 28, 32)
            cv.drawRoundRect(RectF(x0, cardTop, x0 + cardW, cardBot), 36f * u, 36f * u, p)
            p.clearShadowLayer()
            val cov = min(cardW * 0.32f, cardH * 0.42f)
            val covCx = x0 + 40f * u + cov / 2; val covCy = cardTop + 40f * u + cov / 2
            drawCoverCard(cv, covCx, covCy, cov, u, song, accent, accent2)
            val titleX = covCx + cov / 2 + 32f * u
            val titleW = x0 + cardW - 40f * u - titleX
            titleBlock(cv, song, st, titleX, covCy - 24f * u, titleW, u, alignLeft = true)
            val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val prog = if (dur > 0) (time / dur).coerceIn(0.0, 1.0) else 0.0
            val bx0 = x0 + 48f * u; val bx1 = x0 + cardW - 48f * u
            val by = covCy + cov / 2 + 48f * u
            p.color = Color.argb(52, 255, 255, 255)
            cv.drawRoundRect(RectF(bx0, by, bx1, by + 7f * u), 4f * u, 4f * u, p)
            p.color = rgba(accent, 0.95)
            cv.drawRoundRect(RectF(bx0, by, bx0 + ((bx1 - bx0) * prog).toFloat(), by + 7f * u), 4f * u, 4f * u, p)
            p.color = Color.WHITE
            cv.drawCircle(bx0 + ((bx1 - bx0) * prog).toFloat(), by + 3.5f * u, 11f * u, p)
            // lyric inside card, above card bottom (incl. translation via clamp in centeredLyric,
            // but card bottom is the tighter bound in landscape/square: cy is card midpoint)
            centeredLyric(cv, song, time, st, cx, (by + 28f * u + cardBot - 24f * u) / 2,
                cardW * 0.86f, u, 34f, Color.WHITE, Color.argb(200, 255, 255, 255))
        }
        25 -> { // Spotify Canvas loop: full-bleed cover (background), lyric inside safe rect
            val cover = song.cover
            if (cover != null) {
                val cycle = (time % 16.0) / 8.0
                val ping = if (cycle < 1) easeInOut(cycle) else easeInOut(2 - cycle)
                drawFullImage(cv, cover, w, h, (1.08 + 0.10 * ping).toFloat(),
                    ((ping - 0.5) * 36f * u).toFloat())
                p.shader = LinearGradient(0f, h * 0.40f, 0f, h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, Color.argb(190, 0, 0, 0)),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(0f, h * 0.40f, w.toFloat(), h.toFloat(), p); p.shader = null
            }
            titleBlock(cv, song, st, cx, max(contentTop + 40f * u, h * 0.14f), w * 0.72f, u)
            centeredLyric(cv, song, time, st, cx, if (portrait) h * 0.62f else h * 0.80f, w * 0.84f, u, 44f,
                Color.WHITE, Color.argb(210, 255, 255, 255))
        }
        26 -> { // AI MV real-footage montage (background), lyric inside safe rect
            val imgs = st.footageImages
            if (imgs.isEmpty()) {
                titleBlock(cv, song, st, cx, max(contentTop + 40f * u, h * 0.16f), w * 0.72f, u)
                bigLyric(cv, song, time, st, accent, cx, if (portrait) h * 0.44f else h * 0.52f,
                    w * 0.84f, u, 56f, glow = true)
                p.setFont(st.serif, 500, 22f * u); p.textAlign = Paint.Align.CENTER
                p.color = Color.argb(170, 255, 255, 255)
                val ly = clampBlockCy(if (portrait) h * 0.68f else h * 0.86f, 30f * u, u)
                cv.drawTextMid("实景素材加载中…", cx, ly, p)
            } else {
                val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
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
                val remain = secEnd - time
                if (sec < imgs.size - 1 && remain < 0.55) {
                    val a = easeInOut(1 - remain / 0.55)
                    drawFullImage(cv, imgs[sec + 1], w, h, 1.06f, 0f, (255 * a).roundToInt(), footageGrade(st.footageStyle))
                }
                p.shader = LinearGradient(0f, h * 0.38f, 0f, h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, Color.argb(205, 0, 0, 0)),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(0f, h * 0.38f, w.toFloat(), h.toFloat(), p); p.shader = null
                titleBlock(cv, song, st, cx, max(contentTop + 40f * u, h * 0.13f), w * 0.72f, u)
                centeredLyric(cv, song, time, st, cx, if (portrait) h * 0.62f else h * 0.80f, w * 0.86f, u, 50f,
                    Color.WHITE, Color.argb(215, 255, 255, 255))
            }
        }
        else -> bigLyric(cv, song, time, st, accent, cx, if (portrait) h * 0.44f else h * 0.52f, w * 0.84f, u, 64f)
    }
    drawTemplateChrome(cv, w, h, song, time, st, accent, u)
}

/** Gear tick rings for template 8 (outer radius vr*1.42). */
private fun drawGearRings(cv: Canvas, vx: Float, vy: Float, vr: Float, time: Double, u: Float, accent: Int) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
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
}
/** Circular cover disc for template 23: center-crop, never stretched. */
private fun drawDiscCover(cv: Canvas, cx: Float, vy: Float, vr: Float, time: Double, u: Float,
                          song: Song, accent: Int, p: Paint) {
    cv.save()
    val clip = Path(); clip.addCircle(cx, vy, vr, Path.Direction.CW); cv.clipPath(clip)
    if (song.cover != null) {
        val zoom = 1.03f + 0.02f * sin(time * 0.5).toFloat()
        drawBitmapCover(cv, song.cover!!,
            RectF(cx - vr * zoom, vy - vr * zoom, cx + vr * zoom, vy + vr * zoom),
            Paint(Paint.FILTER_BITMAP_FLAG))
    } else { p.color = rgba(accent, 0.8); cv.drawCircle(cx, vy, vr, p) }
    cv.restore()
    p.style = Paint.Style.STROKE; p.color = Color.argb(90, 255, 255, 255); p.strokeWidth = 2f * u
    cv.drawCircle(cx, vy, vr, p); p.style = Paint.Style.FILL
}

fun drawFrame(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style,
              spectrum: FloatArray? = null, fadeAlpha: Float = 1f) {
    frameW = w; frameH = h
    val portrait = h > w
    val stacked = h >= w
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
        val hookY = if (portrait) h * 0.09f + 4f * u else pad
        // portrait: hook stays left of the centered cover (cover left >= 0.20w)
        val hookMaxW = if (stacked) max(70f * u, w * 0.20f - pad - 18f * u) else w * 0.62f
        val hs = p.fitFont(st.serif, 900, 30f * u, st.hook, hookMaxW, 18f * u)
        p.color = rgba(accent, 0.95)
        cv.drawRect(pad, hookY - 2f * u, pad + 5f * u, hookY - 2f * u + hs * 1.15f, p)
        p.setShadowLayer(12f * u, 0f, 2f * u, Color.argb(153, 0, 0, 0))
        p.color = Color.WHITE
        cv.drawTextMid(ellipsize(p, st.hook, hookMaxW), pad + 18f * u, hookY + hs * 0.55f, p)
        p.clearShadowLayer()
    }
    /* watermark */
    if (st.watermark.isNotBlank()) {
        p.setFont(st.serif, 500, 22f * u); p.textAlign = Paint.Align.RIGHT
        p.color = Color.argb(158, 255, 255, 255)
        if (portrait) cv.drawTextMid(st.watermark, w - pad, h * 0.755f, p)
        else cv.drawTextMid(st.watermark, w - pad, pad + 16f * u, p)
    }

    /* layout: portrait/square stacked + truly centered (cx=w/2, cover <=0.60w,
       content inside Douyin safe rect); landscape cover left, text column right */
    val lyricBottom = if (portrait) h * 0.72f else h - 70f * u
    val contentTop = if (portrait) h * 0.09f else 36f * u
    var lyricCX: Float; var lyricW: Float
    var titleCX: Float; var titleY: Float
    var alignLeft = false; var alignRight = false
    when {
        st.layout == 2 && stacked -> {
            val vr = min(w * 0.26f, h * 0.17f)
            val vy = contentTop + vr + 68f * u // ring spectrum top inside safe rect
            drawVinyl(cv, w / 2f, vy, vr, time, u, song, st, accent, accent2)
            if (st.showSpectrum) drawRingSpectrum(cv, w / 2f, vy, vr, time, u, accent, spectrum)
            titleCX = w / 2f; titleY = vy + vr + 104f * u
            lyricCX = w / 2f; lyricW = w * 0.72f
        }
        st.layout == 2 -> {
            val vr = min(w, h) * 0.19f; val vy = h * 0.26f // shrunk so title+lyrics fit above time row
            drawVinyl(cv, w / 2f, vy, vr, time, u, song, st, accent, accent2)
            if (st.showSpectrum) drawRingSpectrum(cv, w / 2f, vy, vr, time, u, accent, spectrum)
            titleCX = w / 2f; titleY = vy + vr + 104f * u
            lyricCX = w / 2f; lyricW = w - pad * 2.4f
        }
        stacked -> {
            if (st.layout == 1) {
                val vr = min(w * 0.26f, h * 0.17f)
                val vy = contentTop + vr + 68f * u
                drawVinyl(cv, w / 2f, vy, vr, time, u, song, st, accent, accent2)
                if (st.showSpectrum) drawRingSpectrum(cv, w / 2f, vy, vr, time, u, accent, spectrum)
                titleY = vy + vr + 104f * u // clear of ring bars
            } else {
                val vr = min(w * 0.28f, h * 0.17f) // cover card <= 0.56w
                val vy = contentTop + vr
                drawCoverCard(cv, w / 2f, vy, vr * 2, u, song, accent, accent2)
                titleY = vy + vr + 52f * u
            }
            titleCX = w / 2f
            lyricCX = w / 2f; lyricW = w * 0.72f
        }
        else -> {
            val vr = h * 0.315f; val vx = w * 0.265f; val vy = h * 0.50f
            if (st.layout == 1) {
                drawVinyl(cv, vx, vy, vr, time, u, song, st, accent, accent2)
                if (st.showSpectrum) drawRingSpectrum(cv, vx, vy, vr, time, u, accent, spectrum)
            } else drawCoverCard(cv, vx, vy, vr * 1.72f, u, song, accent, accent2)
            // text column right of cover/vinyl+ring, with gap; align stays inside column
            val coverRight = vx + if (st.layout == 1) vr + 68f * u else vr * 0.86f
            val x0 = max(w * 0.505f, coverRight + 36f * u)
            lyricW = w - pad - x0
            titleY = h * 0.235f
            when (st.align) {
                1 -> { titleCX = x0 + lyricW / 2; lyricCX = x0 + lyricW / 2 }
                2 -> { alignRight = true; titleCX = w - pad; lyricCX = w - pad }
                else -> { alignLeft = true; titleCX = x0; lyricCX = x0 }
            }
        }
    }

    /* title / artist (wrap <=2+2 lines, auto-shrink, clamped to safe rect) */
    val titleH = titleBlock(cv, song, st, titleCX, titleY,
        if (stacked) w * 0.72f else lyricW, u, alignLeft = alignLeft, alignRight = alignRight)
    if (alignLeft && title.isNotEmpty()) {
        p.color = rgba(accent, 0.9)
        val barY = titleY + titleH + 2f * u
        cv.drawRect(titleCX, barY, titleCX + 44f * u, barY + 3.5f * u, p)
    }
    val lyricTop = titleY + titleH + if (alignLeft) 22f * u else 0f
    drawLyrics(cv, song, time, lyricCX, (lyricTop + lyricBottom) / 2, lyricW, u, alignLeft,
        lyricTop, lyricBottom, st, accent, alignRight = alignRight)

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

private fun drawLyrics(cv: Canvas, song: Song, t: Double, cxIn: Float, cyIn: Float, maxWIn: Float, u: Float,
                       alignLeft: Boolean, topBoundIn: Float, bottomBoundIn: Float, st: Style, accent: Int,
                       alignRight: Boolean = false) {
    val centered = !alignLeft && !alignRight
    val cx = if (centered) safeCx(cxIn) else cxIn
    val maxW = if (centered) safeMaxW(maxWIn) else maxWIn
    val portrait = frameH > frameW && frameW > 0
    // hard bounds: Douyin safe rect portrait; never paint over cover/title/watermark/progress
    var topBound = max(topBoundIn, if (portrait) frameH * 0.09f else 36f * u)
    var bottomBound = min(bottomBoundIn, if (portrait) frameH * 0.72f else frameH - 70f * u)
    if (bottomBound < topBound + 40f * u) bottomBound = topBound + 40f * u
    val clipLeft = when { alignLeft -> cx - 24f * u; alignRight -> cx - maxW - 8f * u; else -> cx - maxW / 2 - 8f * u }
    val clipRight = when { alignLeft -> cx + maxW + 8f * u; alignRight -> cx + 8f * u; else -> cx + maxW / 2 + 8f * u }
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.textAlign = when { alignLeft -> Paint.Align.LEFT; alignRight -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
    if (song.cues.isEmpty()) {
        val (es, elines) = shrinkWrap(p, st.serif, 500, 27f * u, 16f * u,
            if (song.title.isNotEmpty()) "歌词还没抓到，可在第 2 步手动填" else "", maxW)
        val elh = es * 1.3f; val blockH = elines.size * elh
        val ecy = clampBlockCy((topBound + bottomBound) / 2, blockH, u)
            .coerceIn(topBound + blockH / 2, max(topBound + blockH / 2, bottomBound - blockH / 2))
        cv.save(); cv.clipRect(RectF(clipLeft, topBound, clipRight, bottomBound))
        p.setFont(st.serif, 500, es); p.color = Color.argb(140, 255, 255, 255)
        elines.forEachIndexed { i, line ->
            cv.drawTextMid(line, cx, ecy - blockH / 2 + elh * (i + 0.5f), p)
        }
        cv.restore()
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
    // auto-scale by available height so the current block fits its column
    val avail = bottomBound - topBound
    val heightScale = (avail / (300f * u)).coerceIn(0.62f, 1f)
    val baseSize = (if (center) 42f else 44f) * u * st.fontScale * heightScale
    val cy = cyIn.coerceIn(topBound + 30f * u, max(topBound + 30f * u, bottomBound - 30f * u))
    val (layouts, centers) = lyricLayouts(p, song, maxW, u, baseSize, center, st)
    val a0 = lyricAnim.coerceIn(0.0, (song.cues.size - 1).toDouble())
    val i0 = floor(a0).toInt(); val frac = (a0 - i0).toFloat()
    val scroll = centers[i0] + if (i0 + 1 < song.cues.size) (centers[i0 + 1] - centers[i0]) * frac else 0f
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4

    cv.save(); cv.clipRect(RectF(clipLeft, topBound, clipRight, bottomBound))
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
                    val x0 = when { alignLeft -> 0f; alignRight -> -widths[li]; else -> -widths[li] / 2 }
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
    cv.restore() // lyric column clip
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
    if (song.cover != null) drawBitmapCover(cv, song.cover!!, RectF(x, y, x + size, y + size), Paint(Paint.FILTER_BITMAP_FLAG))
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
        drawBitmapCover(cv, song.cover!!, RectF(-lr, -lr, lr, lr), Paint(Paint.FILTER_BITMAP_FLAG))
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
    frameW = w; frameH = h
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
        drawBitmapCover(g, ab, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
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
        drawBitmapCover(bgx, small, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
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

    fun lyricBlock(x: Float, y: Float, maxW: Float, alignCenter: Boolean, maxSize: Float, maxLines: Int,
                   maxEndY: Float = h.toFloat()): Float {
        if (lyric == null) return y
        val text = lyric.en.trim()
        val hasZh = lyric.zh.isNotBlank() && lyric.zh.trim() != text
        var size = maxSize; var lines: List<String> = listOf(text)
        while (size > 36) {
            p.setFont(false, 900, size); lines = wrapLines(p, text, maxW)
            val estH = lines.size * size * 1.18f + if (hasZh) 108f else 0f
            if (lines.size <= maxLines && y + estH <= maxEndY) break
            size -= 6
        }
        p.setFont(false, 900, size)
        lines = lines.take(maxLines).map { ellipsize(p, it, maxW) }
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
        if (hasZh) {
            val (zs, zhLines) = shrinkWrap(p, false, 500, 30f, 20f, lyric.zh.trim(), maxW)
            p.setFont(false, 500, zs)
            p.color = Color.argb(204, 255, 255, 255)
            p.setShadowLayer(12f, 0f, 2f, Color.argb(153, 0, 0, 0))
            zhLines.forEachIndexed { i, line -> g.drawTextMid(line, x, endY + 30f + i * 42f, p) }
            p.clearShadowLayer()
            endY += 24f + zhLines.size * 42f
        }
        return endY
    }
    fun songBlock(x: Float, y: Float, maxW: Float, alignCenter: Boolean): Float {
        p.textAlign = if (alignCenter) Paint.Align.CENTER else Paint.Align.LEFT
        val titleText = if (song.title.isEmpty()) "hANDs#dB" else "《${song.title}》"
        val (ts, tlines) = shrinkWrap(p, false, 900, 44f, 26f, titleText, maxW)
        p.setFont(false, 900, ts)
        p.setShadowLayer(14f, 0f, 3f, Color.argb(166, 0, 0, 0))
        p.color = Color.WHITE
        tlines.forEachIndexed { i, line -> g.drawTextMid(line, x, y + 24f + i * ts * 1.18f, p) }
        var endY = y + 24f + (tlines.size - 1) * ts * 1.18f + ts * 0.62f
        if (song.artist.isNotEmpty()) {
            val (ars, alines) = shrinkWrap(p, false, 500, 29f, 19f, song.artist, maxW)
            p.setFont(false, 500, ars)
            p.color = Color.argb(209, 255, 255, 255)
            val ay = endY + 34f
            alines.forEachIndexed { i, line -> g.drawTextMid(line, x, ay + i * ars * 1.3f, p) }
            endY = ay + (alines.size - 1) * ars * 1.3f + ars * 0.62f
        }
        p.clearShadowLayer()
        return endY - y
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
        val cardSize = min(w * 0.60f, h * 0.34f) // foreground cover <= 0.60w, centered
        val cardCy = max(h * 0.09f + cardSize / 2, h * (if (h >= 1920) 0.24f else 0.27f))
        p.shader = RadialGradient(w / 2f, cardCy, w * 0.62f,
            intArrayOf(rgba(brand, 0.34), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        g.drawCircle(w / 2f, cardCy, w * 0.62f, p); p.shader = null
        coverCard(w / 2f, cardCy, cardSize, -0.015f)
        p.color = rgba(brand, 0.97)
        g.drawRect(w / 2f - 30f, cardCy + cardSize / 2 + 44f, w / 2f + 30f, cardCy + cardSize / 2 + 51f, p)
        val textW = min(w - 180f, w * 0.72f)
        val hy = lyricBlock(w / 2f, cardCy + cardSize / 2 + 78f, textW, true, 72f, 3,
            maxEndY = h * 0.72f - 150f)
        // song block below lyric end, whole block inside safe rect bottom 0.72h
        val songY = min(max(hy + 36f, h * 0.60f), h * 0.72f - 140f)
        songBlock(w / 2f, max(songY, hy + 24f), textW, true)
    } else if (variant == 2) {
        coverCard(w / 2f, 252f, 320f, -0.02f)
        val hy = lyricBlock(w / 2f, 448f, w - 260f, true, 58f, 2, maxEndY = h - 190f)
        songBlock(w / 2f, min(max(hy + 22f, 640f), h - 160f), w - 260f, true)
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
        val hy = lyricBlock(textX, 168f, textW, false, 80f, 3, maxEndY = h - 210f)
        songBlock(textX, min(max(hy + 34f, 556f), h - 170f), textW, false)
    }
    return bmp
}
