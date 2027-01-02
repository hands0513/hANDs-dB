package com.hands.db

import android.graphics.*
import android.os.Build
import kotlin.math.*

/** Per-thread render state. drawFrame used to keep every cache and
 *  per-frame flag in process globals, which forced segmented export to
 *  serialize all drawing on one lock (encoders parallel, drawing not).
 *  Thread-isolating the state lets each export segment draw on its own
 *  core with identical pixels: every value below is either a pure cache
 *  keyed by its inputs or per-frame state drawFrame sets before use.
 *  Preview (UI thread) and export segments no longer race either. */
class RenderThreadLocal<T>(private val init: () -> T) {
    private val tl = ThreadLocal<T>()
    operator fun getValue(thisRef: Any?, prop: kotlin.reflect.KProperty<*>): T {
        var v = tl.get()
        if (v == null) { v = init(); if (v != null) tl.set(v) }
        @Suppress("UNCHECKED_CAST") return v as T
    }
    operator fun setValue(thisRef: Any?, prop: kotlin.reflect.KProperty<*>, value: T) { tl.set(value) }
}
private fun <T> renderTl(init: () -> T) = RenderThreadLocal(init)

/**
 * Video/cover rendering ported 1:1 from the HTML version's draw() / drawLyrics() /
 * drawVinyl() / drawCoverCard() / drawBiliCover() (hands-db-repo/index.html).
 * Same layout numbers, accent extraction, wrap, karaoke fill, spectrum, grain.
 */
data class Style(
    var showTrans: Boolean = true, var showSpectrum: Boolean = true,
    var showTonearm: Boolean = false, var liquefy: Boolean = false, var grain: Boolean = false,
    var showIntroDots: Boolean = true, // animated countdown dots during the intro
    var watermark: String = "@hANDs_dB", var hook: String = "",
    var blur: Float = 55f, var darken: Float = 0.45f, var fontScale: Float = 1f,
    var vertical: Boolean = false,
    var layout: Int = 0, // 0 cover, 1 vinyl, 2 center
    var serif: Boolean = false, var align: Int = 0,
    var transFirst: Boolean = false, var aspect: Int = 0, // 0 16:9(default) 1 9:16 2 1:1 3 safe 9:16 inset
    var coverLayout: Int = 0, var aiBg: Bitmap? = null, var karaoke: Boolean = true,
    var footageImages: List<Footage?> = emptyList(), // AI MV real footage (still/GIF/video frames), one per lyric line
    var footageCredits: List<String> = emptyList(), // credit line per lyric line image
    var footageStyle: String = "", // real-footage style preset/custom (selection + grade)
    var footageTransition: Int = 0, // AI MV line transition: 0 auto-rotate 1 crossfade 2 zoom 3 pan 4 slide 5 blur dissolve
    var footageSingle: Boolean = false, // AI MV single-image mode: one real image for the whole song
    var template: Int = 0, // see drawTemplate list; 0 = classic large cover (default)
    var fontFamily: Int = 0, // 0 sans 1 serif 2 mono 3 rounded 4 handwriting 5 condensed
    var showIntroCard: Boolean = false, var introCardSec: Float = 3f,
    var introAudio: Boolean = false, // 片头带音频: song plays under intro (no silent prepend)
    // Intro text overrides (blank = follow song / 每日推歌 default)
    var introLabel: String = "", var introTitle: String = "",
    var introArtist: String = "", var introAlbum: String = "",
    var introGenre: String = "", // 曲风风格 (blank = hidden)
    var animEffect: Int = 0, // animation library: 0 auto 1 single 2 grid 3 stack
    var autoCoverColor: Boolean = true, var coverColorStrength: Float = 0.75f,
    var aiTemplate: Int = 36, // AI MV template (default 紫夜卡片), user-switchable
    var bgShader: Boolean = false, // 背景效果层(独立于模板): 自动 shader 背景开关
    var shaderChoice: Int = -1, var shaderSpeed: Float = 1f, var shaderGrain: Float = 0.5f, var shaderIntensity: Float = 0.75f,
    var spectrumStyle: Int = 0 // 0经典柱 1镜像柱 2波形线 3圆点 4阶梯块 5霓虹线 6双色渐变柱 7环形波点
)

private fun rgba(c: Int, a: Double) = Color.argb((a * 255).roundToInt().coerceIn(0, 255),
    Color.red(c), Color.green(c), Color.blue(c))
private fun mixWhite(c: Int, f: Double) = Color.rgb(
    (Color.red(c) + (255 - Color.red(c)) * f).roundToInt(),
    (Color.green(c) + (255 - Color.green(c)) * f).roundToInt(),
    (Color.blue(c) + (255 - Color.blue(c)) * f).roundToInt())
private fun mixColor(c1: Int, c2: Int, f: Double, a: Double = 1.0) = Color.argb(
    (a * 255).roundToInt().coerceIn(0, 255),
    (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f).roundToInt(),
    (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f).roundToInt(),
    (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f).roundToInt())
private fun brighten(c: Int): Int {
    val mx = max(Color.red(c), max(Color.green(c), Color.blue(c)))
    if (mx >= 170) return c
    val f = 170.0 / max(1, mx)
    return Color.rgb(min(255, (Color.red(c) * f).roundToInt()),
        min(255, (Color.green(c) * f).roundToInt()), min(255, (Color.blue(c) * f).roundToInt()))
}

/* ---- accent extraction (same buckets/scoring as HTML extractAccent) ---- */
private var accentCacheKey by renderTl { 0 }
private var accentCache by renderTl { Color.rgb(225, 29, 72) }
private var accent2Cache by renderTl { Color.rgb(79, 70, 229) }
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


/* ---- cover main-color palette: ALL templates take bg tone from cover ---- */
data class CoverPalette(val main: Int, val second: Int, val lum: Double)
private var palCacheKey by renderTl { 0 }; private var palCache: CoverPalette? by renderTl { null }
fun coverPalette(cover: Bitmap?): CoverPalette? {
    if (cover == null) return null
    val key = System.identityHashCode(cover)
    palCache?.let { if (key == palCacheKey) return it }
    return try {
        val small = Bitmap.createScaledBitmap(cover, 48, 48, true)
        val px = IntArray(48*48); small.getPixels(px,0,48,0,0,48,48)
        var wr=0.0; var wg=0.0; var wb=0.0; var wsum=0.0; var lumSum=0.0
        val buckets = HashMap<Int, DoubleArray>()
        for (c in px) {
            val r=Color.red(c); val g=Color.green(c); val b=Color.blue(c)
            val mx=max(r,max(g,b)); val mn=min(r,min(g,b))
            val sat=if(mx==0)0.0 else (mx-mn).toDouble()/mx
            val lum=(0.2126*r+0.7152*g+0.0722*b)/255.0; lumSum+=lum
            val wgt=0.35+sat*1.6 // saturation-weighted main color
            wr+=r*wgt; wg+=g*wgt; wb+=b*wgt; wsum+=wgt
            val bk=buckets.getOrPut((r shr 5)*64+(g shr 5)*8+(b shr 5)){DoubleArray(4)}
            bk[0]+=wgt; bk[1]+=r*wgt; bk[2]+=g*wgt; bk[3]+=b*wgt
        }
        val main=Color.rgb((wr/wsum).roundToInt(),(wg/wsum).roundToInt(),(wb/wsum).roundToInt())
        val mh=FloatArray(3); Color.colorToHSV(main,mh)
        var second=accents(cover).second; var bestScore=-1.0
        for (bk in buckets.values) {
            if (bk[0]<=0) continue
            val col=Color.rgb((bk[1]/bk[0]).roundToInt(),(bk[2]/bk[0]).roundToInt(),(bk[3]/bk[0]).roundToInt())
            val ch=FloatArray(3); Color.colorToHSV(col,ch)
            var dh=abs(ch[0]-mh[0]); if(dh>180)dh=360-dh
            val score=bk[0]*(0.4+dh/180.0)*(0.4+ch[1])
            if(score>bestScore){bestScore=score;second=col}
        }
        CoverPalette(main,second,lumSum/px.size).also{palCacheKey=key;palCache=it}
    } catch(e:Exception){ null }
}
private var curPal: CoverPalette? by renderTl { null }
private var curPalStrength by renderTl { 0.75 }
private fun setCoverPalette(song: Song, st: Style) {
    curPal = if (st.autoCoverColor) coverPalette(song.cover) else null
    curPalStrength = st.coverColorStrength.toDouble().coerceIn(0.0,1.0)
}
private fun lumOf(c:Int)=(0.2126*Color.red(c)+0.7152*Color.green(c)+0.0722*Color.blue(c))/255.0
private fun toneTo(c:Int, targetLum:Double):Int {
    val hsv=FloatArray(3); Color.colorToHSV(c,hsv)
    hsv[1]=(hsv[1]*1.15f).coerceIn(0.12f,0.92f)
    var lo=0f; var hi=1f
    repeat(18){ val mid=(lo+hi)/2; hsv[2]=mid
        if(lumOf(Color.HSVToColor(hsv))<targetLum) lo=mid else hi=mid }
    hsv[2]=(lo+hi)/2; return Color.HSVToColor(hsv)
}
/** Background tone from cover main color, keeping the template's light/dark
 *  character so text contrast survives; strength blends toward default. */
private val coverBgCache by renderTl { HashMap<Long, Int>() }
private var coverBgPalKey by renderTl { Long.MIN_VALUE }
fun coverBg(default: Int): Int {
    val pal=curPal ?: return default
    val palKey = (pal.main.toLong() shl 20) or (curPalStrength * 1000).toLong()
    if (palKey != coverBgPalKey) { coverBgCache.clear(); coverBgPalKey = palKey }
    val cKey = default.toLong() and 0xffffffffL
    coverBgCache[cKey]?.let { return it }
    val dl=lumOf(default)
    val derived=when{
        dl>0.62 -> mixColor(toneTo(pal.main,0.86), Color.WHITE, 0.35)
        dl>0.30 -> toneTo(pal.main,0.52) // saturated mid templates (brat)
        else -> toneTo(pal.main, max(0.045, dl*0.9))
    }
    return mixColor(default, derived, curPalStrength, Color.alpha(default)/255.0)
        .also { if (coverBgCache.size > 256) coverBgCache.clear(); coverBgCache[cKey] = it }
}
fun coverGlow(default:Int):Int {
    val pal=curPal ?: return default
    return mixColor(default, toneTo(pal.second,0.55), curPalStrength*0.8, Color.alpha(default)/255.0)
}

/* ---- blurred melted background, cached (HTML buildBg: blur + saturate 1.5 + brightness 1.05) ---- */
private var bgCacheKey by renderTl { "" }
private var bgCache: Bitmap? by renderTl { null }
private fun buildBg(w: Int, h: Int, cover: Bitmap?, blur: Float, accent: Int, accent2: Int): Bitmap {
    val blurQ = blur.roundToInt().coerceIn(0, 120)
    val key = "$w,$h,${cover?.let { System.identityHashCode(it) }},$blurQ,$accent"
    bgCache?.let { if (key == bgCacheKey) return it }
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val g = Canvas(bmp)
    if (cover != null) {
        // downscale-then-upscale = gaussian-ish blur; radius scales with blur like CSS filter
        val div = 2f + blurQ / 7f // continuous: every slider step changes the backdrop live
        val sw = max(8, (w / div).roundToInt()); val sh = max(8, (h / div).roundToInt())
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
        drawBitmapCover(g, small, fullRect(w, h), Paint(Paint.FILTER_BITMAP_FLAG))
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

private var bgCompKey by renderTl { "" }
private var bgComp: Bitmap? by renderTl { null }
private fun buildBgComposite(w: Int, h: Int, st: Style, song: Song, accent: Int, accent2: Int): Bitmap {
    val src = st.aiBg ?: song.cover
    // Blurred backdrop is soft by construction: cache it at half res and
    // upscale on draw (4x fewer pixels per frame, visually identical at
    // blur>=20). Liquefy slices index the bitmap directly, so it and
    // low-blur keep full res.
    val half = false // full-res backdrop: half-res upscale lowered quality
    val bw = if (half) w / 2 else w; val bh = if (half) h / 2 else h
    val key = "$bw,$bh,${src?.let { System.identityHashCode(it) }},${st.blur.roundToInt()},$accent,${st.darken},${st.autoCoverColor},${st.coverColorStrength},${curPal?.main}"
    bgComp?.let { if (key == bgCompKey) return it }
    val base = buildBg(bw, bh, src, st.blur, accent, accent2)
    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    val g = Canvas(bmp)
    g.drawBitmap(base, 0f, 0f, null)
    curPal?.let { pal -> // main-color wash over melted cover
        g.drawColor(rgba(toneTo(pal.main, 0.16), 0.38 * curPalStrength))
        val p2 = Paint()
        p2.shader = RadialGradient(bw*0.28f, bh*0.36f, max(bw,bh)*0.62f,
            intArrayOf(rgba(pal.main, 0.30*curPalStrength), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        g.drawRect(0f,0f,bw.toFloat(),bh.toFloat(),p2)
        p2.shader = RadialGradient(bw*0.80f, bh*0.78f, max(bw,bh)*0.55f,
            intArrayOf(rgba(pal.second, 0.22*curPalStrength), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        g.drawRect(0f,0f,bw.toFloat(),bh.toFloat(),p2)
    }
    val dk = coverBg(Color.rgb(8,9,12))
    g.drawColor(Color.argb((st.darken * 255).roundToInt(), Color.red(dk), Color.green(dk), Color.blue(dk)))
    bgCompKey = key; bgComp = bmp
    return bmp
}
private var overlayKey by renderTl { "" }
private var overlayBmp: Bitmap? by renderTl { null }
private fun overlayCache(wIn: Int, hIn: Int): Bitmap {
    // Vignette gradient: half res upscaled is indistinguishable, 4x cheaper.
    val w = wIn; val h = hIn // full-res overlay (quality restore)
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
    setCoverPalette(song, st)
    val (accent, accent2) = accents(song.cover)
    buildBgComposite(w, h, st, song, accent, accent2)
    overlayCache(w, h)
    if (st.grain) noise()
}
private var noiseBmp: Bitmap? by renderTl { null }
private fun noise(): Bitmap {
    noiseBmp?.let { return it }
    val bmp = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888)
    val px = IntArray(180 * 180); val rnd = java.util.Random(42)
    for (i in px.indices) { val v = rnd.nextInt(256); px[i] = Color.rgb(v, v, v) }
    bmp.setPixels(px, 0, 180, 0, 0, 180, 180)
    noiseBmp = bmp; return bmp
}

private val typefaceCache by renderTl { HashMap<Int, Typeface>() }
var currentFontFamily: Int by renderTl { 0 } // set by drawFrame/drawCover per thread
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
private var frameW by renderTl { 0 }
private var aspectInnerBmp: Bitmap? by renderTl { null } // aspect==3 scratch, reused per thread
private var frameH by renderTl { 0 }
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
private var smoothBars: FloatArray? by renderTl { null }
private var smoothBarsT by renderTl { -1.0 }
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
    // Segmented parallel export draws interleaved segment times; a
    // non-monotonic / large time jump must not smooth toward the other
    // segment's bars (that froze the spectrum at a constant mean).
    if (prev == null || prev.size != n || t < smoothBarsT || t - smoothBarsT > 0.12) {
        smoothBars = bars.copyOf(); smoothBarsT = t; return bars }
    smoothBarsT = t
    for (i in 0 until n) prev[i] += (bars[i] - prev[i]) * (if (bars[i] > prev[i]) 0.55f else 0.16f)
    return prev
}

private var lyricLayoutKey by renderTl { "" }
private var lyricLayoutCache: Pair<List<CueLayout>, FloatArray>? by renderTl { null }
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
/**
 * Lyric scroll position (in cue-index units) as a PURE function of frame
 * time t — no carried state. The old implementation kept a global
 * lyricAnim/lyricLastT exponential smoother advanced per drawLyrics call;
 * preview calls it monotonically so it glided, but segmented parallel
 * export interleaves segment times (t=0, 60, 120, 0.016, ...) under
 * drawFrameLock, so every call saw dt<0 or dt>1s (or |anim-idx|>3) and
 * snapped lyricAnim straight to idx: exported lyrics jump-cut line to
 * line with no scroll animation (user-reported). Same bug class as the
 * spectrumBars segmented freeze, fixed there by reset; here the exact
 * closed form of the same exponential approach (tau=130ms toward the
 * current cue, starting from wherever the previous cue's approach had
 * reached) makes preview and export identical at the same t, whatever
 * the call order, seek, or segment interleaving.
 */
private fun lyricScrollPos(song: Song, idx: Int, t: Double): Double {
    if (idx <= 0) return 0.0 // intro / first line held at center
    val tau = 0.130
    // Walk back to a cue preceded by a settling gap (>=1.2s => previous
    // approach done to <0.05%) or the first cue; cap the walk so dense
    // cue sheets stay O(1)-ish per frame (error decays exp over the walk).
    var start = idx
    while (start > 0 && idx - start < 128 &&
        song.cues[start].t - song.cues[start - 1].t < 1.2) start--
    // animStart = scroll position at the instant cue `start` becomes current
    var animStart = if (start == 0) 0.0 else (start - 1).toDouble()
    for (k in start + 1..idx) {
        val gap = max(0.0, song.cues[k].t - song.cues[k - 1].t)
        animStart = (k - 1) - ((k - 1) - animStart) * exp(-gap / tau)
    }
    val pos = idx - (idx - animStart) * exp(-max(0.0, t - song.cues[idx].t) / tau)
    return if (abs(idx - pos) < 0.002) idx.toDouble() else pos
}


/* ---- video templates (ideas only, original implementations) ----
 * 0 经典大封面(default, handled by drawFrame) 1 经典黑胶 2 经典居中
 * Folia-inspired: 3 浮名 4 流光 5 群唱气泡 6 心象散字 7 云阶 8 时计齿轮
 * 9 凝彩 10 商籁 11 花火 | 12 Apple Music blurred
 * Versecraft-inspired dynamic type: 13 巨字 14 打字机 15 霓虹
 * coverbeat-inspired: 16 黑胶频谱
 * Web-popular: 17 Brat 18 文字墙 19 备忘录 20 代码雨 21 粉笔 22 蜡笔
 * 23 频谱环 24 播放器卡 25 Canvas 循环 26 AI MV · 实景混剪
 * 27-32 原创 33 自定义版式（桌面） 34 深蓝夜幕（深海军蓝/左大标题/右辉光圆封面）
 * Picker categories in MainActivity.templateCats must list every id 0..26. */
private fun cueAt(song: Song, t: Double): Int {
    var lo = 0; var hi = song.cues.size - 1; var ans = -1
    while (lo <= hi) { val mid = (lo + hi) ushr 1
        if (song.cues[mid].t <= t) { ans = mid; lo = mid + 1 } else hi = mid - 1 }
    return ans
}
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
/** easeOutExpo: fast launch, long soft landing (片头衔接主曲线). */
private fun easeOutExpo(x: Double): Double { val t = x.coerceIn(0.0, 1.0)
    return if (t >= 1.0) 1.0 else 1 - Math.pow(2.0, -10 * t) }
/** Mild spring overshoot (easeOutBack s=1.15): element lands, breathes back
 *  a hair, settles — physical, not robotic. f(0)=0, f(1)=1 exactly. */
private fun easeOutBackSoft(x: Double): Double { val t = x.coerceIn(0.0, 1.0); val s = 1.15
    val u = t - 1; return 1 + (s + 1) * u * u * u + s * u * u }
/** Stagger window: remap global progress into [start,end] for one element. */
private fun stage(x: Double, start: Double, end: Double): Double =
    ((x - start) / (end - start)).coerceIn(0.0, 1.0)
/** Smootherstep (quintic): zero velocity+acceleration at both ends — AI MV
 *  crossfades glide in/out with no visible start/stop. */
private fun smootherStep(x: Double): Double {
    val t = x.coerceIn(0.0, 1.0); return t * t * t * (t * (t * 6 - 15) + 10)
}
/** Beat-aligned transition length: snap the cue duration to ~0.5s beats
 *  (120bpm grid) and take one beat, clamped for very short/long lines. */
private fun beatTransDur(cueDur: Double): Double {
    val beats = max(1.0, Math.round(cueDur / 0.5).toDouble())
    return (cueDur / beats).coerceIn(0.45, 0.95)
}
/** 0..1 entry progress for the current cue (0.35s ease-out rise/fade). */
private fun cueEnter(song: Song, idx: Int, time: Double): Double =
    if (idx < 0) 1.0 else easeOutCubic((time - song.cues[idx].t) / 0.35)
/** Intro = before the first cue. The first lyric line is held on screen for
 *  the whole intro (never title/blank); dots count down to its start. */
private fun isIntro(song: Song, time: Double): Boolean =
    song.cues.isNotEmpty() && time < song.cues.first().t
private fun firstLineText(song: Song): String =
    song.cues.firstOrNull()?.en ?: song.title
/**
 * Animated intro countdown dots: one dot per ~second of intro (3..8), each
 * filling in turn as the first lyric approaches, current dot pulsing.
 * Layout-safe strip only: portrait y=0.735h (below lyric safe bottom 0.72h,
 * above watermark/time row 0.755h); landscape/square y=h-58u (below lyric
 * bottom h-70u, above time h-30u/progress; bottom spectrum is suppressed
 * during intro so they never collide). Centered horizontally.
 */
private fun drawIntroDots(cv: Canvas, w: Int, h: Int, song: Song, time: Double,
                          st: Style, accent: Int, u: Float) {
    if (!st.showIntroDots || !isIntro(song, time)) return
    val firstT = song.cues.first().t
    if (firstT <= 1.2) return // short intro: just hold the first line
    val n = ceil(firstT).toInt().coerceIn(3, 8)
    val progress = (time / firstT).coerceIn(0.0, 1.0)
    val portrait = h > w
    val cy = if (portrait) h * 0.735f else h - 58f * u
    val gap = 30f * u; val rDot = 6f * u
    val x0 = w / 2f - gap * (n - 1) / 2
    val fade = min(1.0, (firstT - time) / 0.25).coerceIn(0.25, 1.0)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    for (i in 0 until n) {
        val fill = easeInOut((progress * n - i).coerceIn(0.0, 1.0))
        val x = x0 + i * gap
        val pulse = if (fill in 0.01..0.99) 1f + 0.22f * sin(time * 6).toFloat() else 1f
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.8f * u
        p.color = Color.argb((120 * fade).roundToInt(), 255, 255, 255)
        cv.drawCircle(x, cy, rDot * pulse, p)
        if (fill > 0) {
            p.style = Paint.Style.FILL
            p.color = rgba(accent, 0.95 * fade)
            cv.drawCircle(x, cy, rDot * pulse * fill.toFloat(), p)
        }
    }
    p.style = Paint.Style.FILL
}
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
private var blurCacheKey by renderTl { 0 }
private var blurCacheBmp: Bitmap? by renderTl { null }
/** Soft-blurred copy of a real footage frame for the blur-dissolve transition. */
private fun blurredFootage(bmp: Bitmap): Bitmap {
    val key = System.identityHashCode(bmp)
    blurCacheBmp?.let { if (key == blurCacheKey && !it.isRecycled) return it }
    val small = Bitmap.createScaledBitmap(bmp, 40, max(8, 40 * bmp.height / max(1, bmp.width)), true)
    blurCacheKey = key; blurCacheBmp = small
    return small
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
    val effIdx = max(0, idx) // intro: hold the first lyric line
    val text = if (song.cues.isNotEmpty()) song.cues[effIdx].en else song.title
    val zh = if (song.cues.isNotEmpty() && st.showTrans && song.cues[effIdx].zh != text)
        song.cues[effIdx].zh else ""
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
private fun drawTemplateChrome(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style, accent: Int, accent2: Int, u: Float) {
    currentFontFamily = st.fontFamily
    val p = Paint(Paint.ANTI_ALIAS_FLAG); val portrait = h > w; val pad = 52f * u
    val light = st.template in listOf(17, 19, 22, 46, 49, 50, 53) // brat / notes / crayon: dark chrome
    if (st.watermark.isNotBlank()) {
        p.setFont(st.serif, 500, 22f * u); p.textAlign = Paint.Align.RIGHT
        p.color = if (light) Color.argb(150, 0, 0, 0) else Color.argb(158, 255, 255, 255)
        if (st.template == 35 || st.template == 36) { p.textAlign = Paint.Align.CENTER; p.color = Color.argb(120, 255, 255, 255)
            cv.drawTextMid(st.watermark, w / 2f, pad + 10f * u, p) }
        else if (portrait) cv.drawTextMid(st.watermark, w - pad, h * 0.755f, p)
        else cv.drawTextMid(st.watermark, w - pad, pad + 16f * u, p)
    }
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
    val prog = if (dur > 0) min(1.0, time / dur) else 0.0
    p.color = if (light) Color.argb(40, 0, 0, 0) else Color.argb(46, 255, 255, 255)
    cv.drawRect(0f, h - 4f * u, w.toFloat(), h.toFloat(), p)
    p.color = rgba(accent, 0.95); cv.drawRect(0f, h - 4f * u, (w * prog).toFloat(), h.toFloat(), p)
    p.setFont(st.serif, 500, 21f * u)
    p.color = if (light) Color.argb(160, 0, 0, 0) else Color.argb(184, 255, 255, 255)
    if (st.template == 34 || st.template == 35 || st.template == 36) { /* 页码/HUD 替代时间行 */ }
    else if (portrait) { p.textAlign = Paint.Align.LEFT; cv.drawTextMid("${fmtTime(time)} / ${fmtTime(dur)}", pad, h * 0.755f, p) }
    else { p.textAlign = Paint.Align.RIGHT; cv.drawTextMid("${fmtTime(time)} / ${fmtTime(dur)}", w - pad, h - 30f * u, p) }
    // Templates with their own spectrum/dial/card (27/28/29/31/32) skip the
    // bottom spectrum so it never collides with their foreground.
    val intro = isIntro(song, time)
    if (st.showSpectrum && !(intro && !portrait && st.showIntroDots) &&
        st.template !in listOf(4, 16, 17, 19, 22, 23, 24, 25, 26, 27, 28, 29, 31, 32, 34, 35, 36) && st.template !in 44..62)
        drawBottomSpectrum(cv, w, h, time, u, pad, accent, accent2, null, st.spectrumStyle)
    drawIntroDots(cv, w, h, song, time, st, accent, u)
}
private fun bigLyric(cv: Canvas, song: Song, time: Double, st: Style, accent: Int,
                     cxIn: Float, cyIn: Float, maxWIn: Float, u: Float, base: Float, glow: Boolean = false) {
    val cx = safeCx(cxIn); val maxW = safeMaxW(maxWIn)
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.textAlign = Paint.Align.CENTER
    val idx = cueAt(song, time)
    val effIdx = max(0, idx) // intro: hold the first lyric line
    val text = if (song.cues.isNotEmpty()) song.cues[effIdx].en else song.title
    val zh = if (song.cues.isNotEmpty() && st.showTrans && song.cues[effIdx].zh != text)
        song.cues[effIdx].zh else ""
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
        p.color = Color.argb(((if (idx < 0) 235 else 120) * enter).roundToInt(), 255, 255, 255)
        cv.drawTextMid(line, cx, y, p)
        val lineStart = i.toDouble() / lines.size; val lineEnd = (i + 1).toDouble() / lines.size
        val fill = ((prog - lineStart) / max(0.01, lineEnd - lineStart)).coerceIn(0.0, 1.0)
        if (fill > 0) {
            val tw = p.cachedMeasure(line)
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
    if (!suppressHeroes) {
        p.setFont(st.serif, 900, ts)
        p.setShadowLayer(16f * u, 0f, 3f * u, Color.argb(166, 0, 0, 0)); p.color = Color.WHITE
        titleLines.forEachIndexed { i, line -> cv.drawTextMid(line, cx, y + dy + i * titleLH, p) }
        p.clearShadowLayer()
    }
    if (subLines.isNotEmpty()) {
        p.setFont(st.serif, 500, subSize)
        p.color = Color.argb(199, 255, 255, 255)
        subLines.forEachIndexed { i, line -> cv.drawTextMid(line, cx, y + dy + subFirstOff + i * subLH, p) }
    }
    return blockH
}

/** AI generated background segments: section hard-cut by song progress,
 *  ping-pong frames inside a segment. Returns true if painted. */
private var aiSegsKey by renderTl { 0 }
private var aiSegsCache: List<*> by renderTl { emptyList<Any>() }
private fun drawAiBg(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style, u: Float): Boolean {
    // filterNotNull allocated a fresh list every frame; cache by identity
    val segsKey = System.identityHashCode(st.footageImages)
    @Suppress("UNCHECKED_CAST")
    val segs = if (segsKey == aiSegsKey) aiSegsCache as List<Footage>
        else st.footageImages.filterNotNull().also { aiSegsKey = segsKey; aiSegsCache = it }
    if (segs.isEmpty()) return false
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
    val frac = if (dur > 0) (time / dur).coerceIn(0.0, 0.999) else 0.0
    val seg = segs[(frac * segs.size).toInt().coerceIn(0, segs.lastIndex)]
    if (seg.frames.isEmpty()) return false
    val idx = ((time * 5).toInt() % seg.frames.size + seg.frames.size) % seg.frames.size
    drawFullImage(cv, seg.frames[idx], w, h, 1.05f, sin(time * 0.05).toFloat() * 8f * u)
    val p = Paint(); p.color = rgba(coverBg(Color.rgb(6,16,40)), 70/255.0)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    return true
}


/** Shared main-video background layer: intro and main video paint the
 *  exact same background (same effect, cover palette, time phase), so
 *  the intro crossfade never jumps. Preview and export share drawFrame,
 *  hence this path too. */
/** Intro is an independent frame segment prepended to the song timeline:
 *  video time [0, introDurationSec) is intro only (no song audio, song
 *  clock frozen at 0); song time starts after it. 0 when intro is off. */
fun introDurationSec(song: Song, st: Style): Double {
    if (!st.showIntroCard) return 0.0
    val beatSec = 60.0 / seaEstBpm(song)
    return (kotlin.math.round(st.introCardSec / beatSec) * beatSec).coerceAtLeast(1.2)
}
/** Silent time prepended before the song. With 片头带音频 the song
 *  starts at t=0 under the intro overlay, so nothing is prepended. */
fun introPrependSec(song: Song, st: Style): Double =
    if (st.introAudio) 0.0 else introDurationSec(song, st)
/** Background animation phase override: during/after the intro the
 *  background keeps animating on video time while the song clock is
 *  offset, so the background never jumps at intro exit. */
private var bgPhaseOverride: Double? by renderTl { null }
private val filterPaint by renderTl { Paint(Paint.FILTER_BITMAP_FLAG) }
// P0 预览帧率：逐帧分配归零。scratch 对象线程隔离、即用即弃，
// 调用方必须在下一次取用前消费完（drawBitmap 同步消费，安全）。
private val scratchRect by renderTl { RectF() }
private fun fullRect(w: Int, h: Int): RectF =
    scratchRect.apply { set(0f, 0f, w.toFloat(), h.toFloat()) }
// 文本宽度缓存：标题/歌词行每帧重复 measureText 是纯 CPU 浪费。
// key 含字号/字体/字距，任一变化自动失效；上限防膨胀。
private val measureCache by renderTl { HashMap<String, Float>() }
private fun Paint.cachedMeasure(text: String): Float {
    val key = text.length.toString() + '|' + text.hashCode() + '|' + textSize +
        '|' + System.identityHashCode(typeface) + '|' + letterSpacing + '|' + text
    measureCache[key]?.let { return it }
    val v = measureText(text)
    if (measureCache.size > 512) measureCache.clear()
    measureCache[key] = v
    return v
}

private fun drawMainBackground(cv: Canvas, w: Int, h: Int, song: Song, time: Double,
                               st: Style, spectrum: FloatArray?, accent: Int, accent2: Int, u: Float) {
    val phase = bgPhaseOverride ?: time
    // No unconditional full-screen drawColor: every branch below paints an
    // opaque full-frame background, so it was a wasted 2K pass per frame.
    // Only liquefy slices can expose edges, handled in that branch.
    if (st.template == 34 || st.template == 35 || st.template == 36) {
        if (st.bgShader) drawBgEffectLayer(cv, w, h, song, phase, st, accent, u, spectrum)
        else when (st.template) {
            34 -> if (!drawAiBg(cv, w, h, song, phase, st, u)) drawNightBg(cv, w, h, phase)
            35 -> {
                val ampS = if (spectrum != null && spectrum.isNotEmpty())
                    (spectrum.average() * 2.2).coerceIn(0.0, 1.4) else 0.55 + 0.25 * sin(phase * 0.23)
                val energy = (0.25 + ampS * 0.65).coerceIn(0.15, 1.0)
                val mood = seaMood(song, max(0, cueAt(song, time)))
                if (!drawAiBg(cv, w, h, song, phase, st, u))
                    drawSeaBg(cv, w, h, phase, energy, mood, u, seaScene(song).first)
            }
            else -> { // 36
                val dur36 = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
                val ampC = if (spectrum != null && spectrum.isNotEmpty())
                    (spectrum.average() * 2.2).coerceIn(0.0, 1.4) else 0.55 + 0.25 * sin(phase * 0.23)
                val energy = (0.25 + ampC * 0.65).coerceIn(0.15, 1.0)
                val frac = if (dur36 > 0) time / dur36 else 0.0
                val state = when {
                    st.animEffect in 1..3 -> st.animEffect - 1
                    energy > 0.72 -> 1
                    frac < 0.34 -> 0
                    frac < 0.67 -> 1
                    else -> 2
                }
                if (!drawAiBg(cv, w, h, song, phase, st, u))
                    drawCardBg(cv, w, h, song, phase, energy, accent, u, state)
            }
        }
        cv.drawBitmap(overlayCache(w, h), null, fullRect(w, h), filterPaint)
        return
    }
    if (st.bgShader && st.template != 37) drawBgEffectLayer(cv, w, h, song, phase, st, accent, u, spectrum)
    val bg = if (st.bgShader) null else buildBgComposite(w, h, st, song, accent, accent2)
    val wall = phase * 1000.0
    val zoom = (1.04 + 0.035 * sin(wall * 0.00007)).toFloat()
    cv.save()
    cv.translate(w / 2f, h / 2f); cv.scale(zoom, zoom); cv.translate(-w / 2f, -h / 2f)
    if (st.liquefy && song.cover != null && bg != null) {
        cv.drawColor(coverBg(Color.rgb(11, 12, 15))) // slice offsets expose edges
        val slice = max(4, (7 * u).roundToInt())
        var y = 0
        while (y < h) {
            val off = (sin(y * 0.012 + wall * 0.00045) * 14 * u + sin(y * 0.004 - wall * 0.00023) * 22 * u).toFloat()
            cv.drawBitmap(bg, Rect(0, y, w, min(h, y + slice)),
                RectF(off, y.toFloat(), off + w, min(h, y + slice).toFloat()), null)
            y += slice
        }
    } else if (bg != null) cv.drawBitmap(bg, null, fullRect(w, h), filterPaint)
    cv.restore()
    cv.drawBitmap(overlayCache(w, h), null, fullRect(w, h), filterPaint)
    if (st.template == 37) drawBgEffectLayer(cv, w, h, song, phase, st, accent, u, spectrum)
}

/** Approx main-video cover/disc diameter for the current template/layout,
 *  used only as the intro cover's in-place size target during exit. */
private fun mainCoverApproxSize(w: Int, h: Int, st: Style): Float {
    val stacked = h >= w
    return when {
        st.template == 34 -> if (stacked) min(w * 0.54f, h * 0.29f) else h * 0.41f
        st.template == 35 || st.template == 36 || st.template == 37 ->
            min(w, h) * 0.44f // no cover card in main: gentle shrink-dissolve
        st.template == 0 && !stacked ->
            if (st.layout == 1) h * 0.63f else if (st.layout == 2) h * 0.38f else h * 0.54f
        st.template == 0 -> min(w * 0.56f, h * 0.34f)
        stacked -> min(w * 0.52f, h * 0.32f)
        else -> h * 0.48f
    }
}

/** Intro exit window length: long enough for the cover/title translation
 *  to read as one smooth glide (样片 ~0.9s), never eating the whole intro. */
fun introExitDurSec(song: Song, st: Style): Double {
    val d = introDurationSec(song, st)
    if (d <= 0) return 0.0
    // 全自动: 量化 profile 的平移距离+缩放决定时长, 不超过片头 55%
    return min(introProfileFor(st).exitDurSec, max(0.55, d * 0.55))
}

/** Main-video geometry the intro cover/title translate to: cover center+size,
 *  title anchor (x per align: 0 left / 1 center / 2 right), title mid-Y, max width. */
private data class IntroTarget(val coverCx: Float, val coverCy: Float, val coverSize: Float,
                               val titleX: Float, val titleY: Float, val titleMaxW: Float,
                               val titleAlign: Int)

private fun introTarget(w: Int, h: Int, st: Style, u: Float): IntroTarget {
    val portrait = h > w; val stacked = h >= w
    val pad = 52f * u
    val contentTop = if (portrait) h * 0.09f else 36f * u
    fun centerCover(cy: Float, size: Float, titleGap: Float = 52f * u) =
        IntroTarget(w / 2f, cy, size, w / 2f, cy + size / 2 + titleGap, w * 0.72f, 1)
    return when {
        st.template == 0 && stacked && st.layout == 0 -> {
            val vr = min(w * 0.28f, h * 0.17f)
            centerCover(contentTop + vr, vr * 2)
        }
        st.template == 0 && stacked -> {
            val vr = min(w * 0.26f, h * 0.17f)
            centerCover(contentTop + vr + 68f * u, vr * 2, 104f * u)
        }
        st.template == 0 && st.layout == 2 -> {
            val vr = min(w, h) * 0.19f
            IntroTarget(w / 2f, h * 0.26f, vr * 2, w / 2f, h * 0.26f + vr + 104f * u, w - pad * 2.4f, 1)
        }
        st.template == 0 -> { // classic landscape: cover left, title right column
            val vr = h * 0.315f; val vx = w * 0.265f
            val coverRight = vx + if (st.layout == 1) vr + 68f * u else vr * 0.86f
            val x0 = max(w * 0.505f, coverRight + 36f * u)
            val colW = w - pad - x0
            val (tx, al) = when (st.align) {
                1 -> (x0 + colW / 2) to 1
                2 -> (w - pad) to 2
                else -> x0 to 0
            }
            IntroTarget(vx, h * 0.50f, if (st.layout == 1) vr * 2 else vr * 1.72f,
                tx, h * 0.235f, colW, al)
        }
        (st.template == 1 || st.template == 16) && stacked -> {
            val vr = min(w * 0.26f, h * 0.17f)
            centerCover(contentTop + vr + 68f * u, vr * 2, 104f * u)
        }
        st.template == 1 || st.template == 16 -> {
            val vr = min(w, h) * 0.30f; val vx = w * 0.30f
            val x0 = max(w * 0.54f, vx + vr + 84f * u)
            IntroTarget(vx, h * 0.48f, vr * 2, x0, h * 0.22f, w - pad - x0, 0)
        }
        st.template == 2 && stacked -> {
            val vr = min(w * 0.26f, h * 0.16f); centerCover(contentTop + vr, vr * 2)
        }
        st.template == 2 -> {
            val vr = min(w, h) * 0.19f
            IntroTarget(w / 2f, h * 0.27f, vr * 2, w / 2f, h * 0.27f + vr + 52f * u, w - pad * 2, 1)
        }
        st.template == 12 && stacked -> {
            val size = min(w * 0.54f, h * 0.34f); centerCover(contentTop + size / 2, size)
        }
        st.template == 12 -> {
            val size = min(w, h) * 0.40f
            IntroTarget(w / 2f, h * 0.30f, size, w / 2f, h * 0.30f + size / 2 + 52f * u, w * 0.84f, 1)
        }
        st.template == 34 && !stacked ->
            IntroTarget(w * 0.795f, h * 0.435f, h * 0.41f, pad, h * 0.335f + 34f * u, w * 0.42f, 0)
        else -> {
            // 量化全自动适应 (IntroAdapt): 每模板/每背景 family 一条
            // profile, 横竖屏同数派生, 新模板归类即自动平移衔接。
            val prof = introProfileFor(st)
            val px = prof.toPixels(w, h, stacked)
            IntroTarget(px[0], px[1], px[2], px[3], px[4], px[5],
                if (stacked) 1 else prof.titleAlign)
        }
    }
}

private fun drawIntroCardOverlay(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style,
                                 spectrum: FloatArray?, accent: Int, accent2: Int, u: Float) {
    // 片头衔接 (样片定版 2027-01-02): 平移 morph, 不是原地溶解 —
    //  - 封面从片头中心平移+缩放至正片封面位置/尺寸 (smootherstep 非线性)
    //  - 歌名平移至正片标题位置, 字号/字距同步收向正片规格
    //  - 标识/歌手/专辑/曲风先行错峰淡出上移
    //  - 正片在底层后段才淡入 (drawFrame 控制 alpha), 封面/歌名到位后
    //    与正片同位置同尺寸交叉, 无半透明重叠、无跳变
    val introEnd = introDurationSec(song, st)
    val exitDur = introExitDurSec(song, st)
    val q0 = if (exitDur > 0) ((time - (introEnd - exitDur)) / exitDur).coerceIn(0.0, 1.0) else 0.0
    val enter = smootherStep(time / 0.6)
    if (enter <= 0.0) return
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val exitE = smootherStep(q0).toFloat()                 // 主曲线: 起收无感
    val profA = introProfileFor(st)
    val metaFade = 1.0 - smootherStep(stage(q0, 0.0, profA.metaEnd)) // 密度量化退场
    // Main heroes underneath are suppressed during the glide, so the
    // intro heroes are the ONLY set: card-shaped main cover (classic
    // layout 0) stays fully opaque right up to arrival, then the main
    // card takes over at the identical geometry — no crossfade, no
    // double. Vinyl/disc/no-cover templates change shape at arrival,
    // so those keep the late fade-out.
    val cardMatch = st.template == 0 && st.layout == 0
    val titleMatch = st.template != 34 && st.template != 35 &&
        st.template != 36 && st.template != 37
    val heroFade = if (cardMatch) 1.0
        else 1.0 - smootherStep(stage(q0, profA.heroFadeStart, 1.0)) // 形状匹配量化淡出
    val metaAlpha = (255 * enter * metaFade).roundToInt().coerceIn(0, 255)
    val heroAlpha = (255 * enter * heroFade).roundToInt().coerceIn(0, 255)
    val portrait = h > w
    val cardSize = min(h * (if (portrait) 0.40f else 0.48f), w * 0.60f)
    val cardCx = w / 2f
    val cardCy = h * (if (portrait) 0.37f else 0.41f)
    val rise = ((1.0 - enter) * 26f * u).toFloat()         // 入场轻微上浮
    val metaRise = rise + (smootherStep(stage(q0, 0.0, profA.metaEnd)) * 18f * u).toFloat()
    val tgt = introTarget(w, h, st, u)
    fun lerp(a: Float, b: Float) = a + (b - a) * exitE
    // 每日推歌标识: small letter-spaced label with blood-red dot above card
    if (metaAlpha > 0) {
        val labelY = cardCy - cardSize / 2 - 40f * u + metaRise
        p.setFont(false, 700, 24f * u)
        p.letterSpacing = 0.42f
        p.textAlign = Paint.Align.CENTER
        val label = st.introLabel.ifBlank { "每日推歌" }
        val labelW = p.cachedMeasure(label)
        p.color = Color.argb(metaAlpha, 225, 29, 72)
        cv.drawCircle(w / 2f - labelW / 2 - 22f * u, labelY - 8f * u, 6f * u, p)
        p.color = Color.argb(235 * metaAlpha / 255, 255, 255, 255)
        cv.drawTextMid(label, w / 2f + 12f * u, labelY, p)
        p.letterSpacing = 0f
    }
    // 封面平移至正片位置 (中心插值 + 尺寸插值, 同一非线性曲线)
    if (heroAlpha > 0) {
        // Border alpha eases 120 -> 56 (main card stroke) when the main
        // hero is the same card, so arrival has no visible pop.
        val borderA = if (cardMatch) (120f + (56f - 120f) * exitE).roundToInt() else 120
        drawCoverCardImg(cv, song,
            lerp(cardCx, tgt.coverCx),
            lerp(cardCy + rise, tgt.coverCy),
            lerp(cardSize, tgt.coverSize), heroAlpha,
            Color.argb(borderA * heroAlpha / 255, 255, 255, 255), u,
            softShadow = true)
    }
    val titleUp = st.introTitle.ifBlank { song.title }.ifEmpty { "UNTITLED" }.uppercase()
    val (tsI, _) = shrinkWrap(p, false, 900, 48f * u, 26f * u, titleUp, w * 0.82f)
    val titleY = cardCy + cardSize / 2 + 52f * u
    if (heroAlpha > 0) {
        // 歌名平移至正片标题中心: 目标字号按正片规格 shrinkWrap,
        // 锚点按正片对齐方式换算成文本中心再插值.
        // Title-block templates: the intro uppercase title crossfades
        // IN PLACE (same center/size) into the main title's exact text,
        // case, font and line wrap as it glides — at arrival it IS the
        // main title, so the suppressed main title taking over is
        // invisible. (Before: uppercase intro + original-case main both
        // painted, offset = 双层歌名.)
        val titleOrig = song.title.ifEmpty { titleUp }
        val (tsT, titleLines) = shrinkWrap(p, st.serif, 900, 46f * u, 24f * u,
            titleOrig, tgt.titleMaxW)
        p.setFont(st.serif, 900, tsT)
        val twT = titleLines.maxOfOrNull { p.cachedMeasure(it) } ?: p.cachedMeasure(titleOrig)
        val tgtCx = when (tgt.titleAlign) {
            0 -> tgt.titleX + twT / 2
            2 -> tgt.titleX - twT / 2
            else -> tgt.titleX
        }
        val tsNow = tsI + (tsT - tsI) * exitE
        val cxNow = lerp(w / 2f, tgtCx)
        val yNow = lerp(titleY + rise, tgt.titleY)
        p.textAlign = Paint.Align.CENTER
        p.setShadowLayer(16f * u * exitE, 0f, 3f * u * exitE,
            Color.argb((166 * exitE).roundToInt(), 0, 0, 0))
        if (titleMatch) {
            val upAlpha = (255 * enter * (1.0 - exitE)).roundToInt().coerceIn(0, 255)
            if (upAlpha > 0) {
                p.setFont(false, 900, tsNow)
                p.letterSpacing = (0.06 * (1.0 - exitE)).toFloat()
                p.color = Color.argb(upAlpha, 255, 255, 255)
                cv.drawTextMid(titleUp, cxNow, yNow, p)
                p.letterSpacing = 0f
            }
            val origAlpha = (255 * enter * exitE).roundToInt().coerceIn(0, 255)
            if (origAlpha > 0) {
                p.setFont(st.serif, 900, tsNow)
                p.color = Color.argb(origAlpha, 255, 255, 255)
                val twNow = twT * tsNow / tsT
                titleLines.forEachIndexed { i, line ->
                    val lw = p.cachedMeasure(line)
                    val lx = when (tgt.titleAlign) {
                        0 -> cxNow - twNow / 2 + lw / 2
                        2 -> cxNow + twNow / 2 - lw / 2
                        else -> cxNow
                    }
                    cv.drawTextMid(line, lx, yNow + i * tsNow * 1.18f, p)
                }
            }
        } else {
            p.setFont(false, 900, tsNow)
            p.letterSpacing = (0.06 * (1.0 - exitE)).toFloat()
            p.color = Color.argb(heroAlpha, 255, 255, 255)
            cv.drawTextMid(titleUp, cxNow, yNow, p)
            p.letterSpacing = 0f
        }
        p.clearShadowLayer()
    }
    // 片头不显示 BPM: 歌手在歌名下, 专辑名再下一行 (更小更淡), 曲风最后
    if (metaAlpha > 0) {
        var metaY = titleY + metaRise
        val introArtist = st.introArtist.ifBlank { song.artist }
        val introAlbum = st.introAlbum.ifBlank { song.album }
        if (introArtist.isNotEmpty()) {
            metaY += 42f * u
            p.setFont(false, 600, 27f * u)
            p.letterSpacing = 0.08f
            p.color = Color.argb(215 * metaAlpha / 255, 255, 255, 255)
            cv.drawTextMid(ellipsize(p, introArtist.uppercase(), w * 0.82f), w / 2f, metaY, p)
            p.letterSpacing = 0f
        }
        if (introAlbum.isNotEmpty()) {
            metaY += 36f * u
            p.setFont(false, 500, 22f * u)
            p.letterSpacing = 0.04f
            p.color = Color.argb(150 * metaAlpha / 255, 255, 255, 255)
            cv.drawTextMid(ellipsize(p, "《" + introAlbum + "》", w * 0.82f), w / 2f, metaY, p)
            p.letterSpacing = 0f
        }
        if (st.introGenre.isNotBlank()) {
            metaY += 38f * u
            p.setFont(false, 700, 20f * u)
            p.letterSpacing = 0.30f
            p.color = Color.argb(190 * metaAlpha / 255, 225, 29, 72)
            cv.drawTextMid(ellipsize(p, st.introGenre.trim().uppercase(), w * 0.82f), w / 2f, metaY, p)
            p.letterSpacing = 0f
        }
    }
}

/* ---- premium shader backgrounds (自研 Canvas 近似, 思路见 research-premium) ---- */
private var premiumBgActive by renderTl { false }
/** True while drawFrame already painted the shared background layer;
 *  template-internal background (35/36/37) must not repaint it. */
private var suppressTemplateBg by renderTl { false }
/** True while drawing the frozen main frame underneath the intro exit:
 *  its cover/vinyl/title heroes must NOT paint — the travelling intro
 *  heroes are the only set on screen (双层重叠 bug 2027-01-02). Lyrics,
 *  sub-line, spectrum etc. still fade in underneath. */
private var suppressHeroes by renderTl { false }
private var curShaderGrain by renderTl { 0.5 }
private var frostedKey by renderTl { 0 }
private var frostedBmp: Bitmap? by renderTl { null }
private fun drawPremiumBg(cv: Canvas, w: Int, h: Int, song: Song, time: Double, mode: Int, u: Float) {
    val pal = curPal; val main = pal?.main ?: Color.rgb(70,60,140)
    val second = pal?.second ?: Color.rgb(40,90,160)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    cv.drawColor(coverBg(Color.rgb(14,14,22)))
    when (mode) {
        1 -> { // Fluted Glass 长虹玻璃: vertical strips of cover, sine offset
            val cover = song.cover
            if (cover != null) {
                val strips = 42; val sw = w.toFloat()/strips
                for (i in 0 until strips) {
                    val off = (sin(i*0.9 + time*0.25)*10*u).toFloat()
                    val srcX = (cover.width * i / strips).coerceIn(0, cover.width-2)
                    // widen by the max sine offset so shifted strips never
                    // leave unpainted seams at the edges
                    cv.drawBitmap(cover, Rect(srcX,0,srcX+max(1,cover.width/strips),cover.height),
                        RectF(i*sw+off-12*u,0f,(i+1)*sw+off+12*u,h.toFloat()), p)
                    p.color = Color.argb(if(i%2==0) 26 else 8,255,255,255)
                    cv.drawRect(i*sw,0f,(i+1)*sw,h.toFloat(),p)
                }
                cv.drawColor(Color.argb(70,8,8,16))
            }
        }
        2 -> { // aurora / backlit fog
            for (k in 0..3) {
                val path = Path(); val baseY = h*(0.25f+0.16f*k)
                path.moveTo(0f, baseY)
                for (x in 0..w step 48) path.lineTo(x.toFloat(),
                    baseY + (sin(x*0.004+time*0.3+k*1.7)*h*0.05).toFloat())
                path.lineTo(w.toFloat(), h.toFloat()); path.lineTo(0f,h.toFloat()); path.close()
                p.shader = LinearGradient(0f,baseY-h*0.1f,0f,h.toFloat(),
                    intArrayOf(rgba(if(k%2==0) main else second,0.34),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
                cv.drawPath(path,p); p.shader=null
            }
        }
        3 -> { // frosted transmission
            song.cover?.let { // cache the 24x24 frost source; recreating it
                // every exported frame churned GC at 2K60
                val key = System.identityHashCode(it)
                if (key != frostedKey || frostedBmp == null) {
                    frostedBmp = Bitmap.createScaledBitmap(it, 24, 24, true); frostedKey = key }
                p.isFilterBitmap = true
                cv.drawBitmap(frostedBmp!!, null, RectF(-w*0.1f,-h*0.1f,w*1.1f,h*1.1f), p) }
            cv.drawColor(Color.argb(120,240,242,248))
            cv.drawColor(rgba(main,0.18))
        }
        4 -> { // pearl iridescence: thin-film hue bands
            for (i in 0 until 26) {
                val hsv = floatArrayOf(((i*14 + time*6) % 360).toFloat(), 0.28f, 0.92f)
                p.color = rgba(Color.HSVToColor(hsv), 0.16)
                val y = h*i/26f + (sin(time*0.2+i)*8*u).toFloat()
                cv.drawRect(0f,y,w.toFloat(),y+h/26f+2,p)
            }
            cv.drawColor(rgba(main,0.22))
        }
        5 -> { // silk sheen diagonal bands
            for (i in -4 until 14) {
                val x = w*i/10f + (sin(time*0.25+i*0.8)*30*u).toFloat()
                p.shader = LinearGradient(x,0f,x+w*0.16f,h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, rgba(brighten(main),0.30), Color.TRANSPARENT),
                    floatArrayOf(0f,0.5f,1f), Shader.TileMode.CLAMP)
                cv.drawRect(x-w*0.1f,0f,x+w*0.3f,h.toFloat(),p); p.shader=null
            }
        }
        else -> { // Mesh/Grain gradient: cover three-color blobs
            val cols = listOf(main, second, mixColor(main,second,0.5))
            for (k in cols.indices) {
                val cx = w*(0.25f+0.25f*k) + (sin(time*0.18+k*2.1)*w*0.06).toFloat()
                val cy = h*(0.35f+0.15f*k) + (cos(time*0.14+k*1.6)*h*0.08).toFloat()
                p.shader = RadialGradient(cx,cy,max(w,h)*0.55f,
                    intArrayOf(rgba(cols[k],0.55),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
                cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader=null
            }
        }
    }
    // fine grain finishing (deterministic)
    var seed = 1234567
    p.color = Color.argb((32 * curShaderGrain).toInt().coerceIn(0,40),255,255,255)
    repeat(900) { seed = seed*1103515245+12345; val gx = ((seed ushr 8) % max(1,w)).toFloat()
        seed = seed*1103515245+12345; val gy = ((seed ushr 8) % max(1,h)).toFloat()
        cv.drawRect(gx,gy,gx+1.6f*u,gy+1.6f*u,p) }
    // vignette for text
    p.shader = RadialGradient(w/2f,h/2f,max(w,h)*0.72f,
        intArrayOf(Color.TRANSPARENT, Color.argb(120,0,0,0)),null,Shader.TileMode.CLAMP)
    cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader=null
}


/** 素材库每条独立渲染 (0.1.5.14 精品30): 纯 Canvas 动态, 预览/导出同路径不黑屏。
 *  思路来源见 research*.md; 宽松许可移植思路, 只借思路者自研实现不抄代码。 */
private fun drawAnimDistinct(cv: Canvas, w: Int, h: Int, song: Song, time: Double,
                             id: Int, accent: Int, u: Float) {
    val pal = curPal; val main = pal?.main ?: accent
    val second = pal?.second ?: mixWhite(accent, 0.4)
    val cs = coverStyle(song)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun base(dark: Int, light: Int) {
        p.shader = LinearGradient(0f,0f,w.toFloat(),h.toFloat(),
            coverBg(if (cs.light) light else dark),
            coverBg(if (cs.light) mixWhite(light,0.4) else mixColor(dark,main,0.35)),
            Shader.TileMode.CLAMP)
        cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader = null
    }
    fun grain(n: Int, alpha: Int) {
        var seed = 7654321
        p.color = Color.argb(alpha,255,255,255)
        repeat(n) { seed = seed*1103515245+12345; val gx = ((seed ushr 8) % max(1,w)).toFloat()
            seed = seed*1103515245+12345; val gy = ((seed ushr 8) % max(1,h)).toFloat()
            cv.drawRect(gx,gy,gx+1.5f*u,gy+1.5f*u,p) }
    }
    when (id) {
        4 -> { // 像素针脚扩散: light base + x stitches spreading from center
            base(Color.rgb(30,24,60), Color.rgb(246,240,232))
            var seed = 424242
            fun rnd(): Double { seed = (seed*1103515245+12345) and 0x7fffffff; return seed/2147483647.0 }
            val spread = 0.35 + 0.65 * ((time*0.12) % 1.0)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f*u; p.strokeCap = Paint.Cap.ROUND
            for (i in 0 until 620) {
                val x = rnd()*w; val y = rnd()*h
                val dist = hypot(x-w/2.0, y-h*0.42)/(w*0.55)
                if (dist > spread || rnd() < dist*0.6) continue
                val col = when (i%3) { 0 -> cs.accent; 1 -> Color.rgb(150,110,220); else -> Color.rgb(240,130,180) }
                p.color = rgba(col, 0.85)
                val r = ((5+rnd()*5)*u).toFloat()
                cv.drawLine((x-r).toFloat(),(y-r).toFloat(),(x+r).toFloat(),(y+r).toFloat(),p)
                cv.drawLine((x-r).toFloat(),(y+r).toFloat(),(x+r).toFloat(),(y-r).toFloat(),p)
            }
            p.style = Paint.Style.FILL
        }
        7 -> { // 渐变流动: rotating cover-color gradient bands
            base(Color.rgb(16,14,34), Color.rgb(240,238,246))
            for (k in 0 until 4) {
                val cx = w*(0.2f+0.2f*k) + (sin(time*0.22+k*1.9)*w*0.10).toFloat()
                val cy = h*(0.3f+0.14f*k) + (cos(time*0.17+k*1.3)*h*0.10).toFloat()
                p.shader = RadialGradient(cx,cy,max(w,h)*0.5f,
                    intArrayOf(rgba(if(k%2==0) main else second,0.5),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
                cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader=null
            }
            grain(500, 26)
        }
        8 -> { // 万花筒镜像: rotating cover sectors
            base(Color.rgb(12,10,28), Color.rgb(238,236,244))
            val cover = song.cover
            if (cover != null) {
                val cx = w/2f; val cy = h*0.44f; val r = max(w,h)*0.62f
                for (k in 0 until 12) {
                    cv.save(); cv.rotate((k*30 + time*4).toFloat(), cx, cy)
                    if (k % 2 == 1) cv.scale(-1f, 1f, cx, cy)
                    val path = Path().apply { moveTo(cx,cy)
                        lineTo(cx+r, cy-r*0.27f); lineTo(cx+r, cy+r*0.27f); close() }
                    cv.clipPath(path)
                    p.alpha = 150
                    cv.drawBitmap(cover, null, RectF(cx,cy-r,cx+r,cy+r), p); p.alpha = 255
                    cv.restore()
                }
                cv.drawColor(Color.argb(70,8,6,20))
            } else grain(900, 40)
        }
        9 -> { // 素描反转: paper + sketch lines, periodic invert flash
            val inv = (time % 8.0) > 7.4
            cv.drawColor(if (inv) Color.rgb(24,24,30) else Color.rgb(242,240,236))
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            for (i in 0 until 46) {
                val y = h*(0.08f+i*0.019f) + (sin(time*0.3+i*1.3)*6*u).toFloat()
                p.strokeWidth = (1.2f + (i%4)*0.7f)*u
                p.color = if (inv) Color.argb(120,230,230,238) else Color.argb(110,40,40,52)
                val path = Path(); path.moveTo(w*0.05f, y)
                for (x in 0..10) path.lineTo(w*(0.05f+x*0.09f),
                    y + (sin(x*1.4+i+time*0.4)*10*u).toFloat())
                cv.drawPath(path, p)
            }
            p.style = Paint.Style.FILL
            song.cover?.let { p.alpha = 90
                cv.drawBitmap(it, null, RectF(w*0.62f,h*0.10f,w*0.94f,h*0.10f+w*0.32f), p); p.alpha = 255 }
        }
        10 -> { // 黑金黑胶: rotating grooves + gold glow
            cv.drawColor(coverBg(Color.rgb(8,7,10)))
            val cx = w*0.68f; val cy = h*0.42f; val r = min(w,h)*0.42f
            p.shader = RadialGradient(cx,cy,r*1.5f,
                intArrayOf(Color.argb(80,235,195,110),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
            cv.drawCircle(cx,cy,r*1.5f,p); p.shader=null
            p.color = Color.rgb(16,15,18); cv.drawCircle(cx,cy,r,p)
            p.style = Paint.Style.STROKE
            for (k in 0 until 22) {
                p.strokeWidth = 1.4f*u
                p.color = Color.argb(40+((k*37)%60),235,195,110)
                cv.drawCircle(cx,cy,r*(0.30f+k*0.032f),p)
            }
            val a = time*0.9
            p.strokeWidth = 3f*u; p.color = Color.argb(160,255,220,150)
            cv.drawArc(RectF(cx-r*0.92f,cy-r*0.92f,cx+r*0.92f,cy+r*0.92f),
                (a*57.3).toFloat(), 42f, false, p)
            p.style = Paint.Style.FILL
            song.cover?.let { cv.save(); val cp = Path(); cp.addCircle(cx,cy,r*0.30f,Path.Direction.CW)
                cv.clipPath(cp); cv.drawBitmap(it,null,RectF(cx-r*0.3f,cy-r*0.3f,cx+r*0.3f,cy+r*0.3f),p); cv.restore() }
            p.color = Color.rgb(235,195,110); cv.drawCircle(cx,cy,4f*u,p)
        }
        11 -> { // 五彩纸屑: deterministic falling confetti
            base(Color.rgb(24,18,44), Color.rgb(248,244,238))
            val cols = listOf(main, second, Color.rgb(240,130,180), Color.rgb(110,200,240), Color.rgb(250,210,110))
            var seed = 13579
            fun rnd(): Double { seed = (seed*1103515245+12345) and 0x7fffffff; return seed/2147483647.0 }
            for (i in 0 until 170) {
                val sx = rnd(); val sp = 0.05+rnd()*0.10; val ph = rnd()
                val y = (((ph + time*sp) % 1.0) * h).toFloat()
                val x = (sx*w + sin(time*1.2+i)*18*u).toFloat()
                cv.save(); cv.rotate(((time*90+i*47)%360).toFloat(), x, y)
                p.color = rgba(cols[i%cols.size], 0.85)
                cv.drawRect(x-5*u,y-2.5f*u,x+5*u,y+2.5f*u,p); cv.restore()
            }
        }
        12 -> { // 故障色散: sliced cover bands + RGB fringe
            base(Color.rgb(10,10,20), Color.rgb(240,238,244))
            val cover = song.cover
            if (cover != null) {
                val bands = 18; val bh = h.toFloat()/bands
                for (b in 0 until bands) {
                    val glitch = if ((b*7 + (time*3).toInt()) % 9 == 0) ((b%5)-2)*14f*u else 0f
                    val srcY = cover.height*b/bands
                    p.alpha = 200
                    cv.drawBitmap(cover, Rect(0,srcY,cover.width,srcY+cover.height/bands+1),
                        RectF(glitch,b*bh,w+glitch,(b+1)*bh), p); p.alpha = 255
                }
                cv.drawColor(Color.argb(90,6,6,16))
                p.color = Color.argb(50,255,40,90); cv.drawRect(4f*u,0f,w.toFloat(),h.toFloat(),p)
                p.color = Color.argb(50,40,200,255); cv.drawRect(0f,0f,w-4f*u,h.toFloat(),p)
            } else grain(1200, 46)
        }
        13 -> { // 封面流体晕染: kawarp-like blurred cover blobs drifting
            base(Color.rgb(14,12,30), Color.rgb(242,240,246))
            val cover = song.cover
            if (cover != null) {
                for (k in 0 until 3) {
                    val cx = w*(0.28f+0.22f*k) + (sin(time*0.16+k*2.2)*w*0.08).toFloat()
                    val cy = h*(0.36f+0.12f*k) + (cos(time*0.13+k*1.7)*h*0.08).toFloat()
                    val r = max(w,h)*(0.42f-0.06f*k)
                    cv.save(); val cp = Path(); cp.addCircle(cx,cy,r,Path.Direction.CW); cv.clipPath(cp)
                    p.alpha = 120-20*k; p.isFilterBitmap = true
                    cv.drawBitmap(cover, null, RectF(cx-r,cy-r,cx+r,cy+r), p); p.alpha = 255
                    cv.restore()
                }
                cv.drawColor(Color.argb(80,10,8,24))
            }
            grain(600, 30)
        }
        14 -> { // 闪烁网格: flickering dot grid
            base(Color.rgb(10,12,24), Color.rgb(244,244,248))
            val cols = 36; val rows = 20
            for (r in 0 until rows) for (c in 0 until cols) {
                val tw = 0.5+0.5*sin(time*2.2 + c*0.7 + r*1.1)
                val x = w*(c+0.5f)/cols; val y = h*(r+0.5f)/rows
                p.color = rgba(if ((c+r)%5==0) main else second, 0.12+0.55*tw*tw)
                cv.drawCircle(x,y,(1.6f+2.2f*tw.toFloat())*u,p)
            }
        }
        15 -> { // 取色渐变: cover palette diagonal gradient sweeping
            val cols = intArrayOf(coverBg(mixColor(main,Color.BLACK,0.55)),
                rgba(main,1.0), rgba(second,1.0), coverBg(mixColor(second,Color.BLACK,0.4)))
            val shift = ((time*0.05)%1.0).toFloat()
            p.shader = LinearGradient(-w*shift,0f,w*(1.4f-shift),h.toFloat(),cols,
                floatArrayOf(0f,0.38f,0.68f,1f),Shader.TileMode.CLAMP)
            cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader=null
            cv.drawColor(Color.argb(56,6,6,14)); grain(500, 24)
        }
        16 -> { // CRT/VHS: scanlines + tracking band + noise
            base(Color.rgb(12,12,26), Color.rgb(238,238,242))
            song.cover?.let { p.alpha = 130; cv.drawBitmap(it,null,RectF(0f,0f,w.toFloat(),h.toFloat()),p); p.alpha = 255 }
            cv.drawColor(Color.argb(90,8,8,20))
            p.color = Color.argb(52,0,0,0)
            var y = 0f; while (y < h) { cv.drawRect(0f,y,w.toFloat(),y+2f*u,p); y += 5f*u }
            val ty = ((time*0.11)%1.0).toFloat()*h
            p.color = Color.argb(64,255,255,255); cv.drawRect(0f,ty,w.toFloat(),ty+h*0.05f,p)
            p.color = Color.argb(36,255,40,90); cv.drawRect(3f*u,0f,w.toFloat(),h.toFloat(),p)
            grain(1100, 40)
        }
        17 -> { // 粒子字: particles converging to title band
            base(Color.rgb(12,10,30), Color.rgb(244,242,248))
            var seed = 24680
            fun rnd(): Double { seed = (seed*1103515245+12345) and 0x7fffffff; return seed/2147483647.0 }
            val prog = 0.5+0.5*sin(time*0.35)
            for (i in 0 until 420) {
                val sx = rnd()*w; val sy = rnd()*h
                val tx = w*(0.12f+0.76f*rnd().toFloat())
                val ty = h*0.40f + (rnd()-0.5)*h*0.10
                val x = sx+(tx-sx)*prog; val y = sy+(ty-sy)*prog
                p.color = rgba(if (i%4==0) second else main, 0.35+0.6*prog)
                cv.drawCircle(x.toFloat(),y.toFloat(),(1.4f+1.6f*prog.toFloat())*u,p)
            }
        }
        18 -> { // 律动弹跳: beat-bouncing cover + rings
            base(Color.rgb(16,12,36), Color.rgb(244,242,248))
            val beat = abs(sin(time*3.6))
            val cx = w/2f; val cy = h*0.42f - (beat*h*0.03).toFloat()
            p.style = Paint.Style.STROKE
            for (k in 0 until 3) {
                val ph = ((time*0.9+k*0.33)%1.0)
                p.strokeWidth = 2.4f*u; p.color = rgba(main, 0.55*(1-ph))
                cv.drawCircle(cx,cy,(min(w,h)*(0.20f+0.34f*ph.toFloat())),p)
            }
            p.style = Paint.Style.FILL
            val size = min(w,h)*(0.40f+0.05f*beat.toFloat())
            drawCoverCardImg(cv, song, cx, cy, size, 240, rgba(main,0.9), u,
                rot = (sin(time*3.6)*3).toFloat())
        }
        25 -> { // 液态玻璃: glass slabs refracting cover colors
            base(Color.rgb(14,16,30), Color.rgb(242,244,248))
            for (k in 0 until 5) {
                val x = w*(0.08f+k*0.18f) + (sin(time*0.2+k*1.4)*16*u).toFloat()
                val ww = w*0.15f; val top = h*(0.10f+0.05f*(k%2)); val bot = h*0.92f
                p.shader = LinearGradient(x,top,x+ww,bot,
                    intArrayOf(rgba(if(k%2==0) main else second,0.42),
                        Color.argb(30,255,255,255), rgba(second,0.30)),
                    floatArrayOf(0f,0.5f,1f),Shader.TileMode.CLAMP)
                cv.drawRoundRect(RectF(x,top,x+ww,bot), 28f*u,28f*u,p); p.shader=null
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f*u
                p.color = Color.argb(110,255,255,255)
                cv.drawRoundRect(RectF(x,top,x+ww,bot), 28f*u,28f*u,p); p.style = Paint.Style.FILL
                p.color = Color.argb(70,255,255,255)
                cv.drawRoundRect(RectF(x+6f*u,top+10f*u,x+14f*u,bot-10f*u), 6f*u,6f*u,p)
            }
            grain(400, 20)
        }
        26 -> { // 钛干涉: anodized titanium hue sweep
            for (i in 0 until 40) {
                val hue = ((i*9 + time*10) % 360).toFloat()
                val hsv = floatArrayOf(hue, 0.42f, if (cs.light) 0.88f else 0.55f)
                p.color = rgba(Color.HSVToColor(hsv), 0.85)
                val x = w*i/40f + (sin(time*0.24+i*0.5)*10*u).toFloat()
                cv.drawRect(x,0f,x+w/40f+2,h.toFloat(),p)
            }
            cv.drawColor(rgba(main,0.20)); grain(500, 24)
        }
        27 -> { // 水墨晕染: ink washes on paper
            cv.drawColor(Color.rgb(246,243,238))
            for (k in 0 until 6) {
                val cx = w*(0.18f+0.14f*k) + (sin(time*0.10+k*1.8)*w*0.05).toFloat()
                val cy = h*(0.30f+0.09f*(k%3)) + (cos(time*0.08+k)*h*0.05).toFloat()
                val r = max(w,h)*(0.16f+0.035f*k)
                val ink = if (k%3==2) main else Color.rgb(38,40,48)
                p.shader = RadialGradient(cx,cy,r,
                    intArrayOf(rgba(ink,0.34-0.03*k),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
                cv.drawCircle(cx,cy,r,p); p.shader=null
            }
            grain(700, 18)
        }
        28 -> { // 星云深空: nebula blobs + aurora curtain + stars
            cv.drawColor(coverBg(Color.rgb(5,6,18)))
            for (k in 0 until 4) {
                val cx = w*(0.22f+0.19f*k) + (sin(time*0.07+k*2.0)*w*0.06).toFloat()
                val cy = h*(0.30f+0.11f*k)
                p.shader = RadialGradient(cx,cy,max(w,h)*0.42f,
                    intArrayOf(rgba(if(k%2==0) main else second,0.38),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
                cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader=null
            }
            for (i in 0 until 60) {
                val x = w*i/60f
                val len = h*(0.22f+0.16f*(0.5+0.5*sin(time*0.4+i*0.55)).toFloat())
                p.shader = LinearGradient(0f,h*0.06f,0f,h*0.06f+len,
                    intArrayOf(rgba(second,0.30),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
                cv.drawRect(x,h*0.06f,x+w/90f,h*0.06f+len,p); p.shader=null
            }
            var seed = 112233
            fun rnd(): Double { seed = (seed*1103515245+12345) and 0x7fffffff; return seed/2147483647.0 }
            for (i in 0 until 240) {
                val tw = 0.4+0.6*abs(sin(time*1.4+i*2.1))
                p.color = Color.argb((170*tw).roundToInt(),225,235,255)
                cv.drawCircle((rnd()*w).toFloat(),(rnd()*h).toFloat(),((0.8+rnd()*1.5)*u).toFloat(),p)
            }
        }
        29 -> { // 半调网点: halftone dots sized by cover luminance field
            base(Color.rgb(18,16,30), Color.rgb(248,246,242))
            val cols = 44; val rows = 25
            for (r in 0 until rows) for (c in 0 until cols) {
                val nx = c.toFloat()/cols; val ny = r.toFloat()/rows
                val field = 0.5+0.5*sin(nx*9.0+time*0.6)*cos(ny*7.0-time*0.45)
                val dist = hypot(nx-0.5, ny-0.44)
                val rad = ((0.25+field*0.9)*(1.15-dist)).coerceIn(0.05,1.2)
                p.color = rgba(if ((c+r)%6==0) second else main, 0.75)
                cv.drawCircle(w*(c+0.5f)/cols, h*(r+0.5f)/rows, (rad*7*u).toFloat(), p)
            }
        }
        30 -> { // 焦散水光: caustic light web
            base(Color.rgb(6,18,34), Color.rgb(226,240,248))
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            for (k in 0 until 26) {
                p.strokeWidth = (1.2f+(k%3))*u
                p.color = rgba(if (k%4==0) second else Color.rgb(170,225,255), 0.34)
                val path = Path()
                val baseY = h*(k/26f)
                path.moveTo(0f, baseY)
                for (x in 0..12) path.lineTo(w*x/12f,
                    baseY + (sin(x*1.5+k*1.7+time*1.1)*14*u).toFloat())
                cv.drawPath(path,p)
            }
            for (k in 0 until 18) {
                p.strokeWidth = 1.2f*u; p.color = rgba(main,0.22)
                val path = Path(); val baseX = w*(k/18f)
                path.moveTo(baseX, 0f)
                for (y in 0..10) path.lineTo(baseX + (sin(y*1.6+k+time*0.9)*12*u).toFloat(), h*y/10f)
                cv.drawPath(path,p)
            }
            p.style = Paint.Style.FILL; grain(400, 20)
        }
        else -> drawPremiumBg(cv, w, h, song, time, 0, u)
    }
    // vignette keeps foreground text readable on every effect
    p.shader = RadialGradient(w/2f,h/2f,max(w,h)*0.74f,
        intArrayOf(Color.TRANSPARENT, Color.argb(96,0,0,0)),null,Shader.TileMode.CLAMP)
    cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader=null
}

/** 背景效果层 (0.1.5.12): shader/动画背景独立于模板, 任意模板可叠加。
 *  画完置 premiumBgActive 让模板自带背景让位。 */
private fun drawBgEffectLayer(cv: Canvas, w: Int, h: Int, song: Song, time: Double,
                              st: Style, accent: Int, u: Float, spectrum: FloatArray? = null) {
    val top = animLibraryAll().firstOrNull { it.id == st.shaderChoice }
        ?: animLibraryRanked(song).firstOrNull()?.first
    curShaderGrain = st.shaderGrain.toDouble()
    val t = time * (if (st.shaderSpeed > 0.05f) st.shaderSpeed else 1f)
    // The effect layer paints its own background: clear the suppression
    // flag first, otherwise a stale true from a previous frame (classic
    // template / intro paths never reset it) makes drawCardBg return
    // immediately and the whole background renders black.
    premiumBgActive = false
    when {
        top == null -> drawPremiumBg(cv, w, h, song, t, 0, u)
        top.id >= 1000 -> {
            val hot = HotUpdate.current.effects.firstOrNull { it.id == top.id }
            val shaderOk = hot != null && hot.kind == "shader" && hot.shader.isNotBlank() &&
                ShaderBg.drawCustom(cv, w, h, hot.shader, t, accent)
            val paramFx = if (hot != null && hot.kind == "param")
                ParamFx.parse(hot.params, hot.builtinId) else null
            if (paramFx != null) drawParamFx(cv, w, h, song, t, paramFx, accent, u)
            else if (!shaderOk) { // invalid shader / export software canvas: Canvas fallback, never black
                val fb = hot?.builtinId ?: 19
                when {
                    fb in 19..24 -> drawPremiumBg(cv, w, h, song, t, fb - 19, u)
                    fb == 5 -> drawSeaBg(cv, w, h, t, 0.5, 0, u, seaScene(song).first)
                    fb == 6 -> drawNightBg(cv, w, h, t)
                    fb in 1..3 -> drawCardBg(cv, w, h, song, t, 0.5, accent, u, fb - 1)
                    else -> drawAnimDistinct(cv, w, h, song, t, fb, accent, u)
                }
            }
        }
        top.id in 19..24 -> drawPremiumBg(cv, w, h, song, t, top.state, u)
        top.id >= 31 -> {
            // 批次C ShaderBg mode 6..9 接线: family 55/51/60/62 先试 AGSL
            // (真实频段 levels+beat), 软件画布(预览Bitmap/导出)自动回退
            // Canvas 等价版 drawParamFx, 预览=导出不黑屏、不分叉。
            val shaderMode = when ((top.id - 31) / 4) { 55 -> 6; 51 -> 7; 60 -> 8; 62 -> 9; else -> -1 }
            val levels = if (spectrum != null && spectrum.isNotEmpty()) floatArrayOf(
                spectrum.take(8).average().toFloat().coerceIn(0f, 1f),
                spectrum.take(16).average().toFloat().coerceIn(0f, 1f),
                spectrum.drop(16).take(24).average().toFloat().coerceIn(0f, 1f),
                (if (spectrum.size > 40) spectrum.drop(40).average() else 0.5).toFloat().coerceIn(0f, 1f))
                else floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f)
            val shaderOk = shaderMode >= 6 && ShaderBg.draw(cv, w, h, shaderMode, t, accent,
                levels, levels[0].toDouble())
            if (!shaderOk) drawParamFx(cv, w, h, song, t, ParamFx.builtin(top.id), accent, u)
        }
        top.id == 5 -> drawSeaBg(cv, w, h, t, 0.5, 0, u, seaScene(song).first)
        top.id == 6 -> drawNightBg(cv, w, h, t)
        top.id in 1..3 -> drawCardBg(cv, w, h, song, t, 0.5, accent, u, top.state)
        else -> drawAnimDistinct(cv, w, h, song, t, top.id, accent, u)
    }
    // intensity: dim the effect layer toward template readability
    if (st.shaderIntensity < 0.98f)
        cv.drawColor(Color.argb(((1 - st.shaderIntensity) * 140).roundToInt().coerceIn(0,140), 6, 6, 12))
    premiumBgActive = true
}


/* ==== Top8 播放器模板族 (44..62, 2027-01-02) ====
 * 来源与许可证见仓库 THIRD_PARTY_LICENSES.md:
 * 44 AMLL(AGPL) 45-48 LIZI Air(AGPL) 49-51 IniMotion(MIT)
 * 52-56 Retro Music Player(GPL) 57-59 ClipWeaver(MIT)
 * 60 wavesurfer.js(BSD-3) 61 Sonora(MIT) 62 Webamp(MIT,原创皮肤)
 * 绘制为 Canvas 适配实现, 动画全部是 time 的纯函数, 预览=导出。 */
private fun t8Dur(song: Song) = if (song.duration > 0) song.duration
    else (song.cues.lastOrNull()?.t ?: 0.0) + 4
private fun t8Prog(song: Song, time: Double) = (time / max(1.0, t8Dur(song))).coerceIn(0.0, 1.0)
private fun t8Hash(s: String, i: Int): Double {
    var x = (s.hashCode().toLong() * 2654435761L + i * 40503L) and 0xffffff
    x = (x xor (x shr 13)) * 1274126177L and 0xffffff
    return (x % 1000) / 1000.0
}
private fun t8Text(cv: Canvas, p: Paint, text: String, x: Float, y: Float,
                   size: Float, color: Int, weight: Int = 700, align: Paint.Align = Paint.Align.CENTER,
                   serif: Boolean = false, maxW: Float = 0f) {
    p.textAlign = align; p.setFont(serif, weight, size); p.color = color
    val t = if (maxW > 0) ellipsize(p, text, maxW) else text
    cv.drawTextMid(t, x, y, p)
}
private fun t8Controls(cv: Canvas, cx: Float, cy: Float, u: Float, color: Int, accent: Int) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.color = color
    // prev / next triangles + bars
    for (dir in intArrayOf(-1, 1)) {
        val x = cx + dir * 92f * u
        val path = Path().apply {
            moveTo(x + dir * 16f * u, cy); lineTo(x - dir * 12f * u, cy - 16f * u)
            lineTo(x - dir * 12f * u, cy + 16f * u); close() }
        cv.drawPath(path, p)
        cv.drawRect(x + dir * 20f * u - 3f * u, cy - 16f * u, x + dir * 20f * u + 3f * u, cy + 16f * u, p)
    }
    p.color = accent; cv.drawCircle(cx, cy, 34f * u, p)
    p.color = Color.WHITE
    val play = Path().apply {
        moveTo(cx - 10f * u, cy - 15f * u); lineTo(cx + 16f * u, cy); lineTo(cx - 10f * u, cy + 15f * u); close() }
    cv.drawPath(play, p)
}
private fun t8Progress(cv: Canvas, song: Song, time: Double, x0: Float, x1: Float,
                       y: Float, u: Float, track: Int, fill: Int, label: Int, serif: Boolean = false) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = track; cv.drawRoundRect(RectF(x0, y - 3f * u, x1, y + 3f * u), 3f * u, 3f * u, p)
    val fx = x0 + (x1 - x0) * t8Prog(song, time).toFloat()
    p.color = fill; cv.drawRoundRect(RectF(x0, y - 3f * u, max(x0 + 6f * u, fx), y + 3f * u), 3f * u, 3f * u, p)
    cv.drawCircle(fx, y, 9f * u, p)
    t8Text(cv, p, fmtTime(time), x0, y + 30f * u, 20f * u, label, 500, Paint.Align.LEFT, serif)
    t8Text(cv, p, fmtTime(t8Dur(song)), x1, y + 30f * u, 20f * u, label, 500, Paint.Align.RIGHT, serif)
}
private fun t8CueText(song: Song, time: Double, off: Int): String {
    if (song.cues.isEmpty()) return if (off == 0) song.title else ""
    val i = (max(0, cueAt(song, time)) + off).coerceIn(0, song.cues.size - 1)
    return song.cues[i].en
}
private fun t8FluidBg(cv: Canvas, w: Int, h: Int, song: Song, time: Double,
                      accent: Int, accent2: Int, u: Float) {
    cv.drawColor(coverBg(Color.rgb(14, 14, 22)))
    song.cover?.let { cv.drawBitmap(blurredFootage(it), null, RectF(0f, 0f, w.toFloat(), h.toFloat()),
        Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 150 }) }
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    for (k in 0 until 4) {
        val cx = w * (0.22f + 0.2f * k) + sin(time * 0.23 + k * 1.7).toFloat() * w * 0.07f
        val cy = h * (0.3f + 0.16f * (k % 2)) + cos(time * 0.19 + k * 2.3).toFloat() * h * 0.09f
        val r = min(w, h) * (0.34f + 0.05f * sin(time * 0.31 + k).toFloat())
        val col = if (k % 2 == 0) accent else accent2
        p.shader = RadialGradient(cx, cy, r, intArrayOf(rgba(col, 0.5), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP)
        cv.drawCircle(cx, cy, r, p)
    }
    p.shader = null; p.color = Color.argb(70, 0, 0, 0)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
}
private fun drawTop8(cv: Canvas, w: Int, h: Int, song: Song, time: Double, st: Style,
                     spectrum: FloatArray?, accent: Int, accent2: Int, u: Float,
                     portrait: Boolean, stacked: Boolean, pad: Float,
                     lyricBottom: Float, contentTop: Float) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val cx = w / 2f
    val idx = max(0, cueAt(song, time))
    val prog = t8Prog(song, time)
    when (st.template) {
        44 -> { // AMLL 流体歌词: 流体背景+左封面+右逐词歌词(卡拉OK扫光)+焦点
            t8FluidBg(cv, w, h, song, time, accent, accent2, u)
            if (stacked) {
                val vr = min(w * 0.24f, h * 0.14f); val vy = contentTop + vr
                drawCoverCard(cv, cx, vy, vr * 2, u, song, accent, accent2)
                val th = titleBlock(cv, song, st, cx, vy + vr + 50f * u, w * 0.78f, u)
                drawLyrics(cv, song, time, cx, (vy + vr + 50f * u + th + lyricBottom) / 2,
                    w * 0.78f, u, false, vy + vr + 50f * u + th, lyricBottom, st, accent)
            } else {
                val vr = min(w, h) * 0.27f; val vx = w * 0.26f; val vy = h * 0.44f
                val breathe = 1f + 0.012f * sin(time * 1.4).toFloat()
                drawCoverCard(cv, vx, vy, vr * 2 * breathe, u, song, accent, accent2)
                t8Progress(cv, song, time, vx - vr, vx + vr, vy + vr + 56f * u, u,
                    Color.argb(70, 255, 255, 255), Color.WHITE, Color.argb(190, 255, 255, 255))
                val x0 = w * 0.52f; val colW = w - pad - x0
                val th = titleBlock(cv, song, st, x0, h * 0.20f, colW, u, alignLeft = true)
                drawLyrics(cv, song, time, x0, (h * 0.20f + th + lyricBottom) / 2,
                    colW, u, true, h * 0.20f + th, lyricBottom, st, accent)
            }
        }
        45 -> { // LIZI 已发送: 手机聊天, 歌词变消息气泡逐条发送
            cv.drawColor(coverBg(Color.rgb(18, 20, 26)))
            val pw = min(w * 0.44f, h * 0.62f); val ph = min(h * 0.86f, pw * 1.9f)
            val px = if (stacked) cx - pw / 2 else w * 0.60f - pw / 2; val py = (h - ph) / 2
            p.color = Color.rgb(38, 40, 48)
            cv.drawRoundRect(RectF(px, py, px + pw, py + ph), 42f * u, 42f * u, p)
            p.color = Color.rgb(10, 10, 14)
            cv.drawRoundRect(RectF(px + 10f * u, py + 10f * u, px + pw - 10f * u, py + ph - 10f * u), 34f * u, 34f * u, p)
            t8Text(cv, p, song.artist.ifEmpty { "hANDs#dB" }, px + pw / 2, py + 52f * u, 24f * u,
                Color.WHITE, 700, maxW = pw * 0.8f)
            p.color = Color.argb(60, 255, 255, 255)
            cv.drawRect(px + 24f * u, py + 76f * u, px + pw - 24f * u, py + 77f * u, p)
            var by = py + 128f * u
            for (off in -2..1) {
                val txt = t8CueText(song, time, off); if (txt.isEmpty()) continue
                val cur = off == 0
                val enter = if (cur) cueEnter(song, cueAt(song, time), time) else 1.0
                p.setFont(false, 600, 25f * u)
                val tw = min(pw * 0.72f, p.measureText(txt) + 44f * u)
                val bx = px + pw - 28f * u - tw
                val bh = 62f * u
                if (by + bh > py + ph - 90f * u) break
                p.color = if (cur) accent else Color.rgb(44, 48, 58)
                p.alpha = (enter * 255).roundToInt()
                cv.drawRoundRect(RectF(bx, by + ((1 - enter) * 16f * u).toFloat(), bx + tw, by + bh), 20f * u, 20f * u, p)
                p.alpha = 255
                t8Text(cv, p, txt, bx + tw / 2, by + bh / 2, 25f * u,
                    if (cur) Color.WHITE else Color.argb(210, 255, 255, 255), 600, maxW = tw - 30f * u)
                if (cur) t8Text(cv, p, "已发送 ✓✓", bx + tw, by + bh + 24f * u, 18f * u,
                    Color.argb(170, 255, 255, 255), 500, Paint.Align.RIGHT)
                by += bh + 34f * u
            }
            if (!stacked) {
                val vr = min(w, h) * 0.20f
                drawCoverCard(cv, w * 0.24f, h * 0.40f, vr * 2, u, song, accent, accent2)
                titleBlock(cv, song, st, w * 0.24f, h * 0.40f + vr + 56f * u, w * 0.36f, u)
            }
        }
        46 -> { // LIZI 瑞士拼贴: 米白+红黑块+网格+大标题
            cv.drawColor(Color.rgb(242, 239, 233))
            p.color = Color.rgb(220, 38, 38); cv.drawRect(0f, 0f, w * 0.16f, h.toFloat(), p)
            p.color = Color.rgb(18, 18, 18); cv.drawRect(w * 0.16f, h * 0.78f, w.toFloat(), h * 0.82f, p)
            p.color = Color.argb(36, 0, 0, 0)
            for (i in 1..7) cv.drawRect(w * i / 8f, 0f, w * i / 8f + 1.5f * u, h.toFloat(), p)
            val vr = min(w, h) * 0.21f
            drawCoverCard(cv, w * 0.80f, h * 0.30f, vr * 2, u, song, accent, accent2)
            p.textAlign = Paint.Align.LEFT
            val (ts, lines) = shrinkWrap(p, false, 900, 84f * u, 34f * u, song.title, w * 0.52f)
            p.setFont(false, 900, ts); p.color = Color.rgb(18, 18, 18)
            lines.forEachIndexed { i, line -> cv.drawTextMid(line, w * 0.21f, h * 0.22f + i * ts * 1.08f, p) }
            t8Text(cv, p, song.artist.uppercase(), w * 0.21f, h * 0.22f + lines.size * ts * 1.08f + 36f * u,
                26f * u, Color.rgb(220, 38, 38), 800, Paint.Align.LEFT, maxW = w * 0.5f)
            centeredLyric(cv, song, time, st, w * 0.52f, h * 0.64f, w * 0.62f, u, 54f,
                Color.rgb(18, 18, 18), Color.argb(170, 0, 0, 0))
            t8Text(cv, p, "SWISS / ${fmtTime(time)}", w * 0.21f, h * 0.90f, 22f * u,
                Color.rgb(18, 18, 18), 700, Paint.Align.LEFT)
        }
        47 -> { // LIZI 暗房显影: 红光暗房, 相纸封面随歌词逐行显影
            cv.drawColor(Color.rgb(26, 6, 8))
            p.shader = RadialGradient(cx, h * 0.42f, max(w, h) * 0.75f,
                intArrayOf(Color.argb(120, 190, 30, 40), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
            val dev = 0.35 + 0.65 * cueProgress(song, idx, time)
            val pw2 = min(w * 0.40f, h * 0.62f); val px = cx - pw2 / 2; val py = h * 0.10f
            p.color = Color.rgb(238, 232, 222)
            cv.save(); cv.rotate(-1.2f, cx, py + pw2 / 2)
            cv.drawRect(px - 18f * u, py - 18f * u, px + pw2 + 18f * u, py + pw2 + 74f * u, p)
            song.cover?.let { cv.drawBitmap(blurredFootage(it), null, RectF(px, py, px + pw2, py + pw2),
                Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (dev * 255).roundToInt() }) }
            if (song.cover == null) { p.color = rgba(accent, dev); cv.drawRect(px, py, px + pw2, py + pw2, p) }
            t8Text(cv, p, song.title, cx, py + pw2 + 40f * u, 26f * u, Color.rgb(40, 30, 30), 700,
                serif = true, maxW = pw2)
            cv.restore()
            centeredLyric(cv, song, time, st, cx, h * 0.86f, w * 0.8f, u, 46f,
                Color.rgb(255, 214, 214), Color.argb(180, 255, 180, 180))
        }
        48 -> { // LIZI 拼豆工坊: 封面色拼豆像素格+封面卡
            cv.drawColor(coverBg(Color.rgb(24, 22, 30)))
            val cols = 36; val rows = 20; val cell = w / cols.toFloat()
            val pal = coverPalette(song.cover)
            val colsArr = intArrayOf(accent, accent2, pal?.main ?: accent, pal?.second ?: accent2,
                Color.rgb(240, 240, 245), Color.rgb(40, 40, 52))
            for (gy in 0 until rows) for (gx in 0 until cols) {
                val v = t8Hash(song.title, gx * 31 + gy * 57)
                val pulse = 0.75 + 0.25 * sin(time * 2 + (gx + gy) * 0.35)
                p.color = rgba(colsArr[(v * colsArr.size).toInt().coerceIn(0, colsArr.size - 1)], 0.20 * pulse)
                cv.drawCircle((gx + 0.5f) * cell, (gy + 0.5f) * h / rows, cell * 0.34f, p)
            }
            val vr = min(w, h) * 0.24f
            drawCoverCard(cv, cx, h * 0.40f, vr * 2, u, song, accent, accent2)
            val th = titleBlock(cv, song, st, cx, h * 0.40f + vr + 54f * u, w * 0.78f, u)
            drawLyrics(cv, song, time, cx, (h * 0.40f + vr + 54f * u + th + lyricBottom) / 2,
                w * 0.78f, u, false, h * 0.40f + vr + 54f * u + th, lyricBottom, st, accent)
        }
        49 -> { // IniMotion 报纸: 版面栏线+荧光笔划出当前句
            cv.drawColor(Color.rgb(243, 238, 226))
            p.color = Color.argb(50, 0, 0, 0)
            for (i in 1..3) cv.drawRect(w * i / 4f, 0f, w * i / 4f + 1.5f * u, h.toFloat(), p)
            t8Text(cv, p, "THE DAILY LYRIC", cx, h * 0.10f, 54f * u, Color.rgb(20, 20, 20), 900, serif = true)
            p.color = Color.rgb(20, 20, 20); cv.drawRect(pad, h * 0.145f, w - pad, h * 0.145f + 4f * u, p)
            t8Text(cv, p, song.title, cx, h * 0.23f, 44f * u, Color.rgb(20, 20, 20), 900,
                serif = true, maxW = w * 0.84f)
            t8Text(cv, p, song.artist, cx, h * 0.29f, 24f * u, Color.argb(170, 0, 0, 0), 600, serif = true)
            // fake column text
            p.color = Color.argb(70, 0, 0, 0)
            for (col in 0..3) for (row in 0 until 9) {
                val x = pad + col * (w - pad * 2) / 4f; val y = h * 0.38f + row * 30f * u
                if (row == 4 && col in 1..2) continue
                cv.drawRect(x, y, x + (w - pad * 2) / 4f - 36f * u * (0.3f + t8Hash(song.title, col * 9 + row).toFloat() * 0.7f),
                    y + 7f * u, p)
            }
            // highlighter swipe over current lyric
            val hy = h * 0.38f + 4 * 30f * u
            val swipe = easeOutCubic(cueProgress(song, idx, time) * 1.6)
            p.color = Color.argb(150, 255, 220, 60)
            cv.drawRect(w * 0.27f, hy - 26f * u, w * 0.27f + (w * 0.46f * swipe).toFloat(), hy + 30f * u, p)
            centeredLyric(cv, song, time, st, cx, hy + 2f * u, w * 0.52f, u, 40f,
                Color.rgb(20, 20, 20), Color.argb(180, 0, 0, 0))
            val vr = min(w, h) * 0.11f
            drawCoverCard(cv, w * 0.875f, h * 0.52f, vr * 2, u, song, accent, accent2)
        }
        50 -> { // IniMotion 小票: 热敏纸逐行打印歌词+条码
            cv.drawColor(coverBg(Color.rgb(30, 30, 36)))
            val rw = min(w * 0.42f, h * 0.66f); val rx = cx - rw / 2; val ry = h * 0.06f; val rh = h * 0.88f
            p.color = Color.rgb(250, 248, 242); cv.drawRect(rx, ry, rx + rw, ry + rh, p)
            // torn edge
            val tear = Path().apply { moveTo(rx, ry + rh)
                var x = rx; var up = true
                while (x < rx + rw) { x += 18f * u; lineTo(min(x, rx + rw), ry + rh + if (up) 10f * u else 0f); up = !up }
                lineTo(rx + rw, ry + rh); close() }
            cv.drawPath(tear, p)
            t8Text(cv, p, "hANDs#dB STORE", cx, ry + 48f * u, 30f * u, Color.rgb(30, 30, 30), 900)
            t8Text(cv, p, song.title, cx, ry + 92f * u, 26f * u, Color.rgb(30, 30, 30), 700, maxW = rw * 0.86f)
            t8Text(cv, p, song.artist, cx, ry + 126f * u, 22f * u, Color.argb(170, 0, 0, 0), 500, maxW = rw * 0.86f)
            p.color = Color.argb(120, 0, 0, 0)
            var dy = ry + 156f * u
            while (dy < ry + 158f * u) { cv.drawRect(rx + 28f * u, dy, rx + rw - 28f * u, dy + 2f * u, p); dy += 4f * u }
            var ly = ry + 200f * u
            for (off in -3..2) {
                val txt = t8CueText(song, time, off); if (txt.isEmpty()) continue
                val cur = off == 0
                if (cur) { p.color = Color.argb(60, 255, 200, 40)
                    cv.drawRect(rx + 18f * u, ly - 24f * u, rx + rw - 18f * u, ly + 24f * u, p) }
                t8Text(cv, p, txt, rx + 34f * u, ly, if (cur) 27f * u else 23f * u,
                    if (cur) Color.rgb(20, 20, 20) else Color.argb(150, 0, 0, 0),
                    if (cur) 800 else 500, Paint.Align.LEFT, maxW = rw * 0.72f)
                t8Text(cv, p, fmtTime(max(0.0, (song.cues.getOrNull(idx + off)?.t ?: 0.0))),
                    rx + rw - 34f * u, ly, 20f * u, Color.argb(160, 0, 0, 0), 500, Paint.Align.RIGHT)
                ly += 54f * u
            }
            // barcode
            var bx = cx - rw * 0.30f; val byy = ry + rh - 92f * u
            p.color = Color.rgb(25, 25, 25)
            for (i in 0 until 42) {
                val bw2 = (2 + t8Hash(song.title, i) * 6).toFloat() * u
                if (i % 2 == 0) cv.drawRect(bx, byy, bx + bw2, byy + 52f * u, p)
                bx += bw2 + 3f * u
            }
            t8Text(cv, p, "THANK YOU · ${fmtTime(time)} / ${fmtTime(t8Dur(song))}", cx, ry + rh - 18f * u,
                19f * u, Color.argb(170, 0, 0, 0), 500)
        }
        51 -> { // IniMotion 备忘录: 深色备忘录+黄色高亮当前句
            cv.drawColor(Color.rgb(22, 22, 26))
            val mw = min(w * 0.62f, h * 1.05f); val mx = cx - mw / 2; val my = h * 0.07f; val mh = h * 0.86f
            p.color = Color.rgb(36, 36, 42)
            cv.drawRoundRect(RectF(mx, my, mx + mw, my + mh), 28f * u, 28f * u, p)
            t8Text(cv, p, "备忘录", mx + 40f * u, my + 54f * u, 30f * u, Color.rgb(255, 204, 0), 800, Paint.Align.LEFT)
            t8Text(cv, p, fmtTime(time), mx + mw - 40f * u, my + 54f * u, 22f * u,
                Color.argb(150, 255, 255, 255), 500, Paint.Align.RIGHT)
            t8Text(cv, p, song.title, mx + 40f * u, my + 116f * u, 40f * u, Color.WHITE, 900,
                Paint.Align.LEFT, maxW = mw * 0.84f)
            t8Text(cv, p, song.artist, mx + 40f * u, my + 158f * u, 24f * u,
                Color.argb(170, 255, 255, 255), 500, Paint.Align.LEFT, maxW = mw * 0.84f)
            var ly = my + 240f * u
            for (off in -2..3) {
                val txt = t8CueText(song, time, off); if (txt.isEmpty()) continue
                val cur = off == 0
                if (ly > my + mh - 60f * u) break
                if (cur) { p.color = Color.argb(200, 255, 204, 0)
                    cv.drawRoundRect(RectF(mx + 28f * u, ly - 28f * u, mx + mw - 28f * u, ly + 28f * u), 12f * u, 12f * u, p) }
                t8Text(cv, p, txt, mx + 44f * u, ly, if (cur) 30f * u else 26f * u,
                    if (cur) Color.rgb(25, 22, 10) else Color.argb(200, 255, 255, 255),
                    if (cur) 800 else 500, Paint.Align.LEFT, maxW = mw * 0.84f)
                ly += 68f * u
            }
        }
        in 52..56 -> { // Retro Now Playing 族: Fit/Flat/Adaptive/Tiny/Peek
            val variant = st.template - 52
            val bg = when (variant) {
                1 -> Color.rgb(245, 245, 247)
                2 -> coverBg(Color.rgb(24, 24, 32))
                else -> coverBg(Color.rgb(16, 16, 20))
            }
            cv.drawColor(bg)
            val dark = variant != 1
            val fg = if (dark) Color.WHITE else Color.rgb(22, 22, 26)
            val sub = if (dark) Color.argb(180, 255, 255, 255) else Color.argb(160, 0, 0, 0)
            when (variant) {
                0 -> { // Fit: 大封面贴顶
                    val size = min(w * 0.52f, h * 0.58f)
                    drawCoverCard(cv, cx, h * 0.06f + size / 2, size, u, song, accent, accent2)
                    t8Text(cv, p, song.title, cx, h * 0.70f, 40f * u, fg, 900, maxW = w * 0.8f)
                    t8Text(cv, p, song.artist, cx, h * 0.755f, 25f * u, sub, 500, maxW = w * 0.8f)
                    centeredLyric(cv, song, time, st, cx, h * 0.845f, w * 0.8f, u, 36f, fg, sub)
                }
                1, 2 -> { // Flat / Adaptive: 左封面右信息+控件
                    val vr = min(w, h) * 0.27f; val vx = w * 0.27f; val vy = h * 0.42f
                    drawCoverCard(cv, vx, vy, vr * 2, u, song, accent, accent2)
                    val x0 = w * 0.52f; val colW = w - pad - x0
                    t8Text(cv, p, song.title, x0, h * 0.26f, 44f * u, fg, 900, Paint.Align.LEFT, maxW = colW)
                    t8Text(cv, p, song.artist, x0, h * 0.33f, 26f * u, sub, 500, Paint.Align.LEFT, maxW = colW)
                    drawLyrics(cv, song, time, x0, h * 0.52f, colW, u, true, h * 0.38f, h * 0.68f, st, accent)
                    t8Progress(cv, song, time, x0, x0 + colW, h * 0.76f, u,
                        if (dark) Color.argb(70, 255, 255, 255) else Color.argb(50, 0, 0, 0), accent, sub)
                    t8Controls(cv, x0 + colW / 2, h * 0.88f, u, fg, accent)
                }
                3 -> { // Tiny: 小封面+大歌词
                    val vr = min(w, h) * 0.11f
                    drawCoverCard(cv, pad + vr, pad + vr, vr * 2, u, song, accent, accent2)
                    t8Text(cv, p, song.title, pad + vr * 2 + 30f * u, pad + vr - 14f * u, 34f * u, fg, 900,
                        Paint.Align.LEFT, maxW = w * 0.6f)
                    t8Text(cv, p, song.artist, pad + vr * 2 + 30f * u, pad + vr + 28f * u, 23f * u, sub, 500,
                        Paint.Align.LEFT, maxW = w * 0.6f)
                    bigLyric(cv, song, time, st, accent, cx, h * 0.55f, w * 0.86f, u, 72f, glow = true)
                    t8Progress(cv, song, time, pad, w - pad, h * 0.86f, u,
                        Color.argb(70, 255, 255, 255), accent, sub)
                }
                else -> { // Peek: 封面从底部探出+歌词上部
                    val size = min(w * 0.56f, h * 0.95f)
                    val peek = size * 0.42f * (0.9f + 0.1f * sin(time * 0.8).toFloat())
                    drawCoverCard(cv, cx, h - peek + size / 2, size, u, song, accent, accent2)
                    val th = titleBlock(cv, song, st, cx, h * 0.16f, w * 0.8f, u)
                    drawLyrics(cv, song, time, cx, (h * 0.16f + th + h * 0.56f) / 2,
                        w * 0.8f, u, false, h * 0.16f + th, h * 0.56f, st, accent)
                }
            }
        }
        in 57..59 -> { // ClipWeaver 环形频谱: 点阵/线条/环柱绕封面
            t8FluidBg(cv, w, h, song, time, accent, accent2, u)
            val vr = min(w, h) * 0.24f; val vx = if (stacked) cx else w * 0.30f; val vy = h * 0.46f
            val bars = spectrumBars(72, time, spectrum)
            val ringR = vr * 1.28f
            for (i in bars.indices) {
                val ang = i * 2 * PI / bars.size - PI / 2 + time * 0.05
                val v = bars[i]
                val x1 = vx + cos(ang).toFloat() * ringR; val y1 = vy + sin(ang).toFloat() * ringR
                val len = (14f + v * 74f) * u
                val x2 = vx + cos(ang).toFloat() * (ringR + len); val y2 = vy + sin(ang).toFloat() * (ringR + len)
                p.color = rgba(if (i % 2 == 0) accent else accent2, 0.9)
                when (st.template) {
                    57 -> cv.drawCircle(x2, y2, (3f + v * 7f) * u, p)
                    58 -> { p.style = Paint.Style.STROKE; p.strokeWidth = 2.4f * u
                        cv.drawLine(x1, y1, x2, y2, p); p.style = Paint.Style.FILL }
                    else -> { p.style = Paint.Style.STROKE; p.strokeWidth = 7f * u; p.strokeCap = Paint.Cap.ROUND
                        cv.drawLine(x1, y1, x2, y2, p); p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.BUTT }
                }
            }
            drawCoverCard(cv, vx, vy, vr * 2, u, song, accent, accent2)
            if (stacked) {
                val th = titleBlock(cv, song, st, cx, vy + ringR + 110f * u, w * 0.78f, u)
                drawLyrics(cv, song, time, cx, (vy + ringR + 110f * u + th + lyricBottom) / 2,
                    w * 0.78f, u, false, vy + ringR + 110f * u + th, lyricBottom, st, accent)
            } else {
                val x0 = w * 0.56f; val colW = w - pad - x0
                val th = titleBlock(cv, song, st, x0, h * 0.24f, colW, u, alignLeft = true)
                drawLyrics(cv, song, time, x0, (h * 0.24f + th + lyricBottom) / 2,
                    colW, u, true, h * 0.24f + th, lyricBottom, st, accent)
            }
        }
        60 -> { // wavesurfer 波形脊柱: 全曲波形作进度(确定性峰值, 同 t 同形)
            cv.drawColor(coverBg(Color.rgb(15, 17, 23)))
            val vr = min(w, h) * 0.16f
            drawCoverCard(cv, pad + vr, h * 0.30f, vr * 2, u, song, accent, accent2)
            val tx = pad + vr * 2 + 44f * u
            t8Text(cv, p, song.title, tx, h * 0.24f, 46f * u, Color.WHITE, 900, Paint.Align.LEFT, maxW = w - tx - pad)
            t8Text(cv, p, song.artist, tx, h * 0.315f, 26f * u, Color.argb(185, 255, 255, 255), 500,
                Paint.Align.LEFT, maxW = w - tx - pad)
            val x0 = pad; val x1 = w - pad; val wy = h * 0.58f; val n = 140
            val bw3 = (x1 - x0) / n
            for (i in 0 until n) {
                val frac = i.toDouble() / n
                val peak = 0.18 + 0.82 * abs(sin(i * 0.55) * 0.5 + (t8Hash(song.title, i) - 0.5))
                val bh = (peak * h * 0.16).toFloat()
                p.color = if (frac <= prog) accent else Color.argb(90, 255, 255, 255)
                cv.drawRoundRect(RectF(x0 + i * bw3 + 1f * u, wy - bh / 2, x0 + (i + 1) * bw3 - 1f * u, wy + bh / 2),
                    2f * u, 2f * u, p)
            }
            val px2 = x0 + (x1 - x0) * prog.toFloat()
            p.color = Color.WHITE; cv.drawRect(px2 - 1.5f * u, wy - h * 0.11f, px2 + 1.5f * u, wy + h * 0.11f, p)
            t8Text(cv, p, fmtTime(time), x0, wy + h * 0.15f, 22f * u, Color.argb(190, 255, 255, 255), 500, Paint.Align.LEFT)
            t8Text(cv, p, fmtTime(t8Dur(song)), x1, wy + h * 0.15f, 22f * u, Color.argb(190, 255, 255, 255), 500, Paint.Align.RIGHT)
            centeredLyric(cv, song, time, st, cx, h * 0.86f, w * 0.82f, u, 44f,
                Color.WHITE, Color.argb(190, 255, 255, 255))
        }
        61 -> { // Sonora 潮汐播放器: 进度潮汐+格式徽章 HUD
            cv.drawColor(coverBg(Color.rgb(12, 18, 28)))
            // tide layers fill by progress
            for (layer in 0..2) {
                val baseY = h * (0.98f - 0.30f * prog.toFloat()) + layer * 26f * u
                val path = Path().apply { moveTo(0f, h.toFloat())
                    var x = 0f
                    while (x <= w) {
                        lineTo(x, baseY + sin(x / w * 6.28 + time * (0.7 + layer * 0.23) + layer * 1.9).toFloat() * 22f * u)
                        x += w / 36f
                    }
                    lineTo(w.toFloat(), h.toFloat()); close() }
                p.color = rgba(if (layer % 2 == 0) accent else accent2, 0.30 - layer * 0.07)
                cv.drawPath(path, p)
            }
            val vr = min(w, h) * 0.23f; val vx = if (stacked) cx else w * 0.28f; val vy = h * 0.40f
            drawCoverCard(cv, vx, vy, vr * 2, u, song, accent, accent2)
            // HUD badges
            val badges = listOf("16:9", "dB", fmtTime(t8Dur(song)))
            var bx2 = vx - vr
            for (b in badges) {
                p.setFont(false, 700, 20f * u)
                val bw4 = p.measureText(b) + 30f * u
                p.color = Color.argb(46, 255, 255, 255)
                cv.drawRoundRect(RectF(bx2, vy + vr + 30f * u, bx2 + bw4, vy + vr + 72f * u), 21f * u, 21f * u, p)
                t8Text(cv, p, b, bx2 + bw4 / 2, vy + vr + 51f * u, 20f * u, Color.WHITE, 700)
                bx2 += bw4 + 14f * u
            }
            if (stacked) {
                val th = titleBlock(cv, song, st, cx, vy + vr + 120f * u, w * 0.78f, u)
                drawLyrics(cv, song, time, cx, (vy + vr + 120f * u + th + lyricBottom) / 2,
                    w * 0.78f, u, false, vy + vr + 120f * u + th, lyricBottom, st, accent)
            } else {
                val x0 = w * 0.54f; val colW = w - pad - x0
                val th = titleBlock(cv, song, st, x0, h * 0.22f, colW, u, alignLeft = true)
                drawLyrics(cv, song, time, x0, (h * 0.22f + th + h * 0.72f) / 2,
                    colW, u, true, h * 0.22f + th, h * 0.72f, st, accent)
                t8Controls(cv, x0 + colW / 2, h * 0.84f, u, Color.WHITE, accent)
            }
        }
        62 -> { // Webamp 经典桌面窗口(原创皮肤): 窗口+EQ+播放列表
            cv.drawColor(Color.rgb(0, 110, 110))
            val ww = min(w * 0.86f, h * 1.55f); val wh = min(h * 0.88f, ww * 0.72f)
            val wx = cx - ww / 2; val wy = (h - wh) / 2
            p.color = Color.rgb(192, 192, 192); cv.drawRect(wx, wy, wx + ww, wy + wh, p)
            p.color = Color.rgb(24, 24, 120); cv.drawRect(wx, wy, wx + ww, wy + 40f * u, p)
            t8Text(cv, p, "hANDs#dB Player", wx + 18f * u, wy + 21f * u, 22f * u, Color.WHITE, 800, Paint.Align.LEFT)
            for (i in 0..2) {
                p.color = Color.rgb(220, 220, 220)
                cv.drawRect(wx + ww - (3 - i) * 38f * u, wy + 8f * u, wx + ww - (3 - i) * 38f * u + 28f * u, wy + 32f * u, p)
            }
            // LCD
            val lx = wx + 22f * u; val ly = wy + 60f * u; val lw = ww * 0.52f; val lh = wh * 0.34f
            p.color = Color.rgb(10, 26, 12); cv.drawRect(lx, ly, lx + lw, ly + lh, p)
            val lcd = Color.rgb(70, 255, 110)
            t8Text(cv, p, fmtTime(time), lx + 20f * u, ly + lh * 0.42f, 54f * u, lcd, 800, Paint.Align.LEFT)
            t8Text(cv, p, song.title, lx + 20f * u, ly + lh * 0.78f, 24f * u, lcd, 700, Paint.Align.LEFT, maxW = lw * 0.9f)
            // EQ bars
            val bars = spectrumBars(18, time, spectrum)
            val ex = lx + lw + 30f * u; val ew = ww - lw - 74f * u
            for (i in bars.indices) {
                val bw5 = ew / bars.size
                val bh = bars[i] * lh * 0.92f
                p.color = Color.rgb(40, 200, 80)
                cv.drawRect(ex + i * bw5 + 2f * u, ly + lh - bh, ex + (i + 1) * bw5 - 2f * u, ly + lh, p)
                p.color = Color.rgb(230, 200, 40)
                cv.drawRect(ex + i * bw5 + 2f * u, ly + lh - bh, ex + (i + 1) * bw5 - 2f * u, ly + lh - bh + 6f * u, p)
            }
            // playlist = lyric lines
            val py2 = ly + lh + 26f * u
            p.color = Color.rgb(16, 16, 20); cv.drawRect(wx + 22f * u, py2, wx + ww - 22f * u, wy + wh - 96f * u, p)
            var rowY = py2 + 34f * u
            for (off in -2..3) {
                val txt = t8CueText(song, time, off); if (txt.isEmpty()) continue
                if (rowY > wy + wh - 116f * u) break
                val cur = off == 0
                if (cur) { p.color = Color.rgb(24, 24, 120)
                    cv.drawRect(wx + 26f * u, rowY - 22f * u, wx + ww - 26f * u, rowY + 22f * u, p) }
                t8Text(cv, p, "${idx + off + 1}. $txt", wx + 44f * u, rowY, 24f * u,
                    if (cur) Color.WHITE else lcd, if (cur) 800 else 500, Paint.Align.LEFT, maxW = ww * 0.78f)
                rowY += 48f * u
            }
            t8Progress(cv, song, time, wx + 30f * u, wx + ww - 30f * u, wy + wh - 62f * u, u,
                Color.argb(90, 0, 0, 0), Color.rgb(24, 24, 120), Color.rgb(40, 40, 40))
            t8Controls(cv, cx, wy + wh - 30f * u, u * 0.55f, Color.rgb(40, 40, 40), Color.rgb(24, 24, 120))
        }
        else -> bigLyric(cv, song, time, st, accent, cx, h * 0.52f, w * 0.84f, u, 64f)
    }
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
    if (st.template == 37) { // legacy 自动 shader 模板 (0.1.5.12 起是背景效果层): 兼容旧存档/市场帖
        if (!suppressTemplateBg) drawBgEffectLayer(cv, w, h, song, time, st, accent, u, spectrum)
        drawTemplate(cv, w, h, song, time, st.copy(template = 36, bgShader = false),
            spectrum, accent, accent2, u)
        premiumBgActive = false
        return
    }
    when (st.template) {
        1, 16 -> { // 经典黑胶 / 黑胶频谱 (ring spectrum in grooves)
            if (stacked) {
                val vr = min(w * 0.26f, h * 0.17f) // disc <= 0.52w portrait
                val vy = contentTop + vr + 68f * u // ring spectrum top inside safe rect
                drawVinyl(cv, cx, vy, vr, time, u, song, st, accent, accent2)
                drawRingSpectrum(cv, cx, vy, vr * (if (st.template == 16) 0.82f else 1.0f), time, u, accent, accent2, spectrum, st.spectrumStyle)
                val titleY = vy + vr + 104f * u // clear of ring bars (vr+68u)
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                drawLyrics(cv, song, time, cx, (lyricTop + lyricBottom) / 2, w * 0.72f, u, false, lyricTop, lyricBottom, st, accent)
            } else {
                val vr = min(w, h) * 0.30f; val vx = w * 0.30f; val vy = h * 0.48f
                drawVinyl(cv, vx, vy, vr, time, u, song, st, accent, accent2)
                drawRingSpectrum(cv, vx, vy, vr * (if (st.template == 16) 0.82f else 1.0f), time, u, accent, accent2, spectrum, st.spectrumStyle)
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
                val tw = min(p.cachedMeasure(cue.en), maxBw - 44f * u)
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
            val text = if (song.cues.isNotEmpty()) song.cues[max(0, idx)].en else song.title
            val chars = text.filter { !it.isWhitespace() }.take(28)
            val prog = if (idx < 0) 1.0 else cueProgress(song, idx, time)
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
            val cue = song.cues.getOrNull(max(0, idx))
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
            val cue = song.cues.getOrNull(max(0, idx))
            val full = cue?.en ?: song.title
            val prog = cueProgress(song, idx, time)
            val shown = if (idx < 0) full
                else full.take(max(1, (full.length * prog).roundToInt()))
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
            cv.drawColor(coverBg(Color.rgb(138, 206, 0)))
            val text = (if (song.cues.isNotEmpty()) song.cues[max(0, idx)].en else song.title).lowercase()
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
            cv.drawColor(coverBg(Color.rgb(10, 10, 12)))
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
            cv.drawColor(coverBg(Color.rgb(250, 248, 243)))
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
            cv.drawColor(coverBg(Color.argb(235, 2, 10, 6)))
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
            cv.drawColor(coverBg(Color.rgb(24, 38, 34)))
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
            cv.drawColor(coverBg(Color.rgb(252, 246, 232)))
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
            val text = if (song.cues.isNotEmpty()) song.cues[max(0, idx)].en else song.title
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
                drawRingSpectrum(cv, cx, vy, vr * 1.04f, time, u, accent, accent2, spectrum, st.spectrumStyle)
                drawDiscCover(cv, cx, vy, vr, time, u, song, accent, p)
                val titleY = vy + vr * 1.04f + 96f * u // clear of ring bars
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                centeredLyric(cv, song, time, st, cx, (lyricTop + lyricBottom) / 2,
                    w * 0.72f, u, 40f, Color.WHITE, Color.argb(205, 255, 255, 255))
            } else {
                val vr = min(w, h) * 0.21f; val vy = h * 0.32f // shrunk so title+lyric fit above time row
                drawRingSpectrum(cv, cx, vy, vr * 1.04f, time, u, accent, accent2, spectrum, st.spectrumStyle)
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
        26 -> { // AI MV: one REAL image per lyric line (never generated), line transitions
            val imgs = st.footageImages
            val grade = footageGrade(st.footageStyle)
            fun imgAt(i: Int): Footage? {
                if (imgs.isEmpty()) return null
                imgs.getOrNull(i)?.let { return it }
                for (d in 1..imgs.size) {
                    imgs.getOrNull(i - d)?.let { return it }
                    imgs.getOrNull(i + d)?.let { return it }
                }
                return imgs.firstOrNull { it != null }
            }
            // GIF/video footage loops its real frames by wall time (preview+export)
            fun frameOf(f: Footage): Bitmap =
                if (f.frames.size <= 1) f.bmp
                else f.frames[((time * 1000 / max(40, f.frameMs)).toLong()
                    .mod(f.frames.size.toLong())).toInt()]
            val curF = imgAt(max(0, idx))
            val cur = curF?.let { frameOf(it) }
            if (cur == null) {
                titleBlock(cv, song, st, cx, max(contentTop + 40f * u, h * 0.16f), w * 0.72f, u)
                bigLyric(cv, song, time, st, accent, cx, if (portrait) h * 0.44f else h * 0.52f,
                    w * 0.84f, u, 56f, glow = true)
                p.setFont(st.serif, 500, 22f * u); p.textAlign = Paint.Align.CENTER
                p.color = Color.argb(170, 255, 255, 255)
                val ly = clampBlockCy(if (portrait) h * 0.68f else h * 0.86f, 30f * u, u)
                cv.drawTextMid("逐句实景素材加载中…", cx, ly, p)
            } else {
                val cueStart = if (idx >= 0) song.cues[idx].t else 0.0
                val cueEnd = song.cues.getOrNull(idx + 1)?.t
                    ?: if (song.duration > 0) song.duration else cueStart + 4
                val cueDur = max(0.4, cueEnd - cueStart)
                // Beat-aligned preload crossfade: the transition is centered
                // on the lyric boundary (starts half a beat before the line,
                // 50% exactly on the beat/line change, settles half a beat
                // after), length snapped to the ~0.5s beat grid. Next image
                // is preloaded (blur cache warmed) 1.6s ahead so the fade
                // never waits on decode/blur work.
                val transDur = beatTransDur(cueDur)
                val nextStart = song.cues.getOrNull(idx + 1)?.t
                if (nextStart != null && nextStart - time < 1.6) {
                    imgAt(idx + 1)?.let { blurredFootage(frameOf(it)) } // preload warm
                }
                val targetIdx: Int
                val tp: Double
                when {
                    nextStart != null && time >= nextStart - transDur / 2 -> {
                        targetIdx = idx + 1
                        tp = ((time - (nextStart - transDur / 2)) / transDur).coerceIn(0.0, 1.0)
                    }
                    idx > 0 && time < cueStart + transDur / 2 -> {
                        targetIdx = idx
                        tp = ((time - (cueStart - transDur / 2)) / transDur).coerceIn(0.0, 1.0)
                    }
                    else -> { targetIdx = max(0, idx); tp = 1.0 }
                }
                val targetF = imgAt(targetIdx) ?: curF
                val target = targetF?.let { frameOf(it) } ?: cur
                val targetStart = song.cues.getOrNull(targetIdx)?.t ?: cueStart
                val targetEnd = song.cues.getOrNull(targetIdx + 1)?.t
                    ?: if (song.duration > 0) song.duration else targetStart + 4
                val local = ((time - targetStart) / max(0.4, targetEnd - targetStart)).coerceIn(0.0, 1.0)
                val ken = easeInOut(local)
                val dir = if (targetIdx % 2 == 0) 1f else -1f
                val kenZoom = (1.07 + 0.05 * ken).toFloat()
                val kenPan = ((ken - 0.5) * 24f * u * dir).toFloat()
                val prevF = if (targetIdx > 0) imgAt(targetIdx - 1) else null
                val prev = prevF?.let { frameOf(it) }
                if (tp < 1.0 && prev != null && prevF !== targetF) {
                    // outgoing image keeps drifting (no freeze) while fading
                    val prevStart = song.cues.getOrNull(targetIdx - 1)?.t ?: 0.0
                    val prevLocal = ((time - prevStart) / max(0.4, targetStart - prevStart)).coerceIn(0.0, 1.15)
                    val prevKen = easeInOut(min(1.0, prevLocal))
                    drawFullImage(cv, prev, w, h,
                        (1.07 + 0.05 * prevKen + 0.02 * tp).toFloat(),
                        ((prevKen - 0.5) * 24f * u * -dir).toFloat(), grade = grade)
                    val e = smootherStep(tp)
                    val styleId = if (st.footageTransition in 1..5) st.footageTransition
                        else (targetIdx % 5) + 1 // auto-rotate through all five
                    when (styleId) {
                        2 -> drawFullImage(cv, target, w, h,
                            (1.20 - 0.13 * smootherStep(tp)).toFloat(), kenPan,
                            (255 * e).roundToInt(), grade) // zoom settle
                        3 -> drawFullImage(cv, target, w, h,
                            (1.12 - 0.05 * e).toFloat(),
                            kenPan + ((1 - e) * 48f * u * dir).toFloat(),
                            (255 * e).roundToInt(), grade) // pan in
                        4 -> { // slide in, crossfaded so the edge never hard-cuts
                            val off = ((1 - e) * w * 0.30f * dir).toFloat()
                            drawFullImage(cv, target, w, h, 1.08f, off,
                                (255 * (0.35 + 0.65 * e)).roundToInt(), grade)
                        }
                        5 -> { // blur dissolve: blurred incoming first, sharp resolves late
                            drawFullImage(cv, blurredFootage(target), w, h, 1.10f, kenPan,
                                (255 * e).roundToInt(), grade)
                            val sharp = smootherStep(((tp - 0.30) / 0.70).coerceIn(0.0, 1.0))
                            if (sharp > 0) drawFullImage(cv, target, w, h, kenZoom, kenPan,
                                (255 * sharp).roundToInt(), grade)
                        }
                        else -> drawFullImage(cv, target, w, h,
                            kenZoom + (0.03 * (1 - e)).toFloat(), kenPan,
                            (255 * e).roundToInt(), grade) // preload crossfade
                    }
                } else if (prev != null && prevF === targetF) {
                    // repeated line reuses its image: continuous slow drift, no jump
                    drawFullImage(cv, target, w, h,
                        (1.08 + 0.03 * sin(time * 0.15)).toFloat(),
                        (sin(time * 0.11) * 16f * u).toFloat(), grade = grade)
                } else {
                    drawFullImage(cv, target, w, h, kenZoom, kenPan, grade = grade)
                }
                // readability gradients; lyrics/title drawn after, never covered
                p.shader = LinearGradient(0f, 0f, 0f, h * 0.30f,
                    intArrayOf(Color.argb(125, 0, 0, 0), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(0f, 0f, w.toFloat(), h * 0.30f, p)
                p.shader = LinearGradient(0f, h * 0.38f, 0f, h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, Color.argb(205, 0, 0, 0)),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(0f, h * 0.38f, w.toFloat(), h.toFloat(), p); p.shader = null
                titleBlock(cv, song, st, cx, max(contentTop + 40f * u, h * 0.13f), w * 0.72f, u)
                centeredLyric(cv, song, time, st, cx, if (portrait) h * 0.62f else h * 0.80f, w * 0.86f, u, 50f,
                    Color.WHITE, Color.argb(215, 255, 255, 255))
            }
        }
        27 -> { // 波形舞台: stage beams + layered waveform ribbon under the lyric
            val waveLeft = if (portrait) w * 0.14f else pad
            val waveRight = if (portrait) w * 0.86f else w - pad
            val waveCy = if (stacked) lyricBottom - 46f * u else h - 112f * u
            val waveAmp = if (stacked) 34f * u else 30f * u
            // beams first (background only, foreground drawn over them)
            for (k in 0..1) {
                val sway = (sin(time * 0.7 + k * PI) * 18f * u).toFloat()
                val topX = if (k == 0) w * 0.10f else w * 0.90f
                val botX = (if (k == 0) w * 0.30f else w * 0.70f) + sway
                p.shader = LinearGradient(topX, contentTop, botX, waveCy,
                    intArrayOf(rgba(if (k == 0) accent else accent2, 0.30), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                val beam = Path().apply {
                    moveTo(topX - 24f * u, contentTop); lineTo(topX + 24f * u, contentTop)
                    lineTo(botX + waveAmp * 2.2f, waveCy); lineTo(botX - waveAmp * 2.2f, waveCy); close()
                }
                cv.drawPath(beam, p)
            }
            p.shader = null
            if (stacked) {
                val vr = min(w * 0.20f, h * 0.13f); val vy = contentTop + vr
                drawCoverCard(cv, cx, vy, vr * 2, u, song, accent, accent2)
                val titleY = vy + vr + 48f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                centeredLyric(cv, song, time, st, cx, (lyricTop + waveCy - waveAmp - 18f * u) / 2,
                    w * 0.72f, u, 42f, Color.WHITE, Color.argb(205, 255, 255, 255))
            } else {
                val vr = min(w, h) * 0.24f; val vx = w * 0.27f; val vy = h * 0.42f
                drawCoverCard(cv, vx, vy, vr * 2, u, song, accent, accent2)
                val x0 = max(w * 0.46f, vx + vr + 64f * u); val colW = w - pad - x0
                val titleY = h * 0.24f
                val th = titleBlock(cv, song, st, x0, titleY, colW, u, alignLeft = true)
                val lyricTop = titleY + th + 16f * u
                drawLyrics(cv, song, time, x0, (lyricTop + waveCy - waveAmp - 16f * u) / 2, colW, u, true,
                    lyricTop, waveCy - waveAmp - 16f * u, st, accent)
            }
            // stage floor glow + waveform ribbon (own band, clear of lyric/progress)
            p.color = rgba(accent, 0.14)
            cv.drawOval(RectF(waveLeft, waveCy + waveAmp - 8f * u, waveRight, waveCy + waveAmp + 8f * u), p)
            val bars = spectrumBars(64, time, spectrum)
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            for (layer in 0..2) {
                val path = Path()
                for (i in 0 until 64) {
                    val x = waveLeft + (waveRight - waveLeft) * i / 63f
                    val y = waveCy + (sin(i * 0.55 - time * 3.2 + layer * 1.3) *
                        waveAmp * (0.25 + 0.75 * bars[i]) * (1f - layer * 0.22f)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                when (layer) {
                    0 -> { p.strokeWidth = 3f * u; p.color = rgba(accent, 0.92) }
                    1 -> { p.strokeWidth = 2f * u; p.color = rgba(accent2, 0.55) }
                    else -> { p.strokeWidth = 1.1f * u; p.color = Color.argb(200, 255, 255, 255) }
                }
                cv.drawPath(path, p)
            }
            p.style = Paint.Style.FILL
        }
        28 -> { // 圆点星云: nebula dots + constellation lines, orbiting dot ring around disc
            fun dotPos(i: Int): Pair<Float, Float> {
                val s1 = ((i * 2654435761L) % 1000 + 1000) % 1000 / 1000f
                val s2 = ((i * 40503L + 7919) % 1000 + 1000) % 1000 / 1000f
                val x = if (portrait) w * (0.08f + 0.84f * s1) else pad + (w - pad * 2) * s1
                val y = contentTop + (lyricBottom - contentTop) * s2
                return x to y
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = 1f * u
            p.color = Color.argb(30, 255, 255, 255)
            for (i in 0 until 110 step 9) {
                val (x1, y1) = dotPos(i); val (x2, y2) = dotPos(i + 3)
                cv.drawLine(x1, y1, x2, y2, p)
            }
            p.style = Paint.Style.FILL
            for (i in 0 until 110) {
                val (x, y) = dotPos(i)
                val tw = 0.75f + 0.45f * sin(time * 1.3 + i * 1.7).toFloat()
                val rr = (1.4f + (i % 5) * 0.8f) * u * tw
                p.color = when (i % 3) {
                    0 -> rgba(accent, 0.38); 1 -> rgba(accent2, 0.34)
                    else -> Color.argb(80, 255, 255, 255)
                }
                cv.drawCircle(x, y, rr, p)
            }
            fun orbit(vx: Float, vy: Float, vr: Float) {
                for (i in 0 until 36) {
                    val a = i / 36.0 * 2 * PI + time * 0.35
                    val rad = vr + 28f * u + (sin(time * 2 + i) * 4f * u).toFloat()
                    val dot = (2.2f + (i % 5) * 0.55f) * u *
                        (0.85f + 0.3f * sin(time * 2.4 + i * 0.9).toFloat())
                    p.color = mixColor(accent, accent2, i / 36.0, 0.85)
                    cv.drawCircle(vx + (cos(a) * rad).toFloat(), vy + (sin(a) * rad).toFloat(), dot, p)
                }
            }
            if (stacked) {
                val vr = min(w * 0.22f, h * 0.14f); val vy = contentTop + vr + 44f * u
                drawDiscCover(cv, cx, vy, vr, time, u, song, accent, p)
                orbit(cx, vy, vr)
                val titleY = vy + vr + 64f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                centeredLyric(cv, song, time, st, cx, (lyricTop + lyricBottom) / 2,
                    w * 0.72f, u, 42f, Color.WHITE, Color.argb(205, 255, 255, 255))
            } else {
                val vr = min(w, h) * 0.24f; val vx = w * 0.28f; val vy = h * 0.46f
                drawDiscCover(cv, vx, vy, vr, time, u, song, accent, p)
                orbit(vx, vy, vr)
                val x0 = max(w * 0.52f, vx + vr + 64f * u); val colW = w - pad - x0
                val titleY = h * 0.26f
                val th = titleBlock(cv, song, st, x0, titleY, colW, u, alignLeft = true)
                val lyricTop = titleY + th + 16f * u
                drawLyrics(cv, song, time, x0, (lyricTop + lyricBottom) / 2, colW, u, true,
                    lyricTop, lyricBottom, st, accent)
            }
        }
        29 -> { // 镜像剧场: proscenium arch + curtains, lyric mirrored on the stage floor
            val archLeft = if (portrait) w * 0.11f else pad
            val archRight = if (portrait) w * 0.89f else w - pad
            val archTop = contentTop; val archBot = lyricBottom
            val stripW = if (portrait) w * 0.055f else 64f * u
            cv.save()
            val archClip = Path().apply {
                addRoundRect(RectF(archLeft, archTop, archRight, archBot), 36f * u, 36f * u, Path.Direction.CW)
            }
            cv.clipPath(archClip)
            for (side in 0..1) {
                val x0 = if (side == 0) archLeft else archRight - stripW
                p.shader = LinearGradient(x0, 0f, x0 + stripW, 0f,
                    intArrayOf(rgba(accent, if (side == 0) 0.42 else 0.06),
                        rgba(accent, if (side == 0) 0.06 else 0.42)),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(x0, archTop, x0 + stripW, archBot, p)
            }
            p.shader = null
            p.color = rgba(accent2, 0.30) // valance scallops along the arch top
            var vx = archLeft + stripW * 0.6f
            while (vx < archRight) {
                cv.drawCircle(vx, archTop + 4f * u, stripW * 0.55f, p)
                vx += stripW * 1.05f
            }
            cv.restore()
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f * u; p.color = rgba(accent, 0.55)
            cv.drawRoundRect(RectF(archLeft, archTop, archRight, archBot), 36f * u, 36f * u, p)
            p.style = Paint.Style.FILL
            val vr = min(w * 0.16f, h * 0.10f); val vy = archTop + vr + 22f * u
            drawDiscCover(cv, cx, vy, vr, time, u, song, accent, p)
            val titleY = vy + vr + 44f * u
            val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
            val text = if (song.cues.isNotEmpty()) song.cues[max(0, idx)].en else song.title
            val zh = if (song.cues.isNotEmpty() && st.showTrans &&
                song.cues[max(0, idx)].zh.isNotEmpty() &&
                song.cues[max(0, idx)].zh != text) song.cues[max(0, idx)].zh else ""
            val enter = cueEnter(song, idx, time)
            p.textAlign = Paint.Align.CENTER
            val (size, lines) = shrinkWrap(p, st.serif, 900, 54f * u * st.fontScale, 26f * u,
                text, safeMaxW(w * 0.72f))
            val lh = size * 1.24f
            var zhSize = 26f * u; var zhLines: List<String> = emptyList()
            if (zh.isNotEmpty()) {
                val r = shrinkWrap(p, st.serif, 500, zhSize, 16f * u, zh, safeMaxW(w * 0.72f))
                zhSize = r.first; zhLines = r.second
            }
            val zhLH = zhSize * 1.3f
            val blockH = lines.size * lh + if (zhLines.isNotEmpty()) 14f * u + zhLines.size * zhLH else 0f
            val cyMin = titleY + th + 12f * u + blockH / 2
            val cyMax = max(cyMin, archBot - blockH / 2 - 34f * u)
            val cy2 = (if (portrait) h * 0.54f else h * 0.62f).coerceIn(cyMin, cyMax)
            val top = cy2 - blockH / 2 + ((1 - enter) * 16f * u).toFloat()
            fun drawBlock(alphaScale: Double) {
                p.setFont(st.serif, 900, size)
                p.color = Color.argb((255 * enter * alphaScale).roundToInt(), 255, 255, 255)
                lines.forEachIndexed { i, line -> cv.drawTextMid(line, cx, top + lh * (i + 0.5f), p) }
                if (zhLines.isNotEmpty()) {
                    p.setFont(st.serif, 500, zhSize)
                    p.color = Color.argb((205 * enter * alphaScale).roundToInt(), 255, 255, 255)
                    val zhTop = top + lines.size * lh + 14f * u
                    zhLines.forEachIndexed { i, line ->
                        cv.drawTextMid(line, cx, zhTop + zhLH * (i + 0.5f), p)
                    }
                }
            }
            drawBlock(1.0)
            val mirrorY = top + blockH + 14f * u
            if (mirrorY < archBot - 16f * u) {
                p.shader = LinearGradient(cx - w * 0.30f, 0f, cx + w * 0.30f, 0f,
                    intArrayOf(Color.TRANSPARENT, rgba(accent, 0.65), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(cx - w * 0.30f, mirrorY, cx + w * 0.30f, mirrorY + 2f * u, p)
                p.shader = null
                cv.save()
                cv.clipRect(RectF(archLeft + stripW, mirrorY + 4f * u, archRight - stripW, archBot - 10f * u))
                cv.translate(0f, 2f * (mirrorY + 4f * u)); cv.scale(1f, -0.88f)
                drawBlock(0.26)
                cv.restore()
            }
        }
        30 -> { // 极光幕: aurora ribbons + stars behind cover/title/lyric
            for (i in 0 until 60) {
                val s1 = ((i * 2246822519L) % 1000 + 1000) % 1000 / 1000f
                val s2 = ((i * 3266489917L) % 1000 + 1000) % 1000 / 1000f
                val tw = 0.6f + 0.6f * sin(time * 1.6 + i * 2.1).toFloat()
                p.color = Color.argb((110 * tw).roundToInt().coerceIn(0, 255), 255, 255, 255)
                cv.drawCircle(w * s1, contentTop + h * 0.34f * s2, 1.6f * u * tw, p)
            }
            val bandH = if (portrait) 120f * u else 84f * u
            val auroraCols = listOf(accent, accent2, mixWhite(accent, 0.3))
            for (k in 0..2) {
                val baseY = contentTop - 26f * u + k * 30f * u
                val path = Path()
                for (i in 0..48) {
                    val x = w * i / 48f
                    val y = baseY + (sin(x / (150f * u) + time * (0.5 + 0.16 * k) + k * 1.7) * 22f * u).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                for (i in 48 downTo 0) {
                    val x = w * i / 48f
                    val y = baseY + bandH +
                        (sin(x / (170f * u) + time * (0.42 + 0.13 * k) + k * 2.3) * 30f * u).toFloat()
                    path.lineTo(x, y)
                }
                path.close()
                p.shader = LinearGradient(0f, baseY - 24f * u, 0f, baseY + bandH + 32f * u,
                    intArrayOf(rgba(auroraCols[k], 0.40), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                cv.drawPath(path, p)
            }
            p.shader = null
            if (stacked) {
                val size = min(w * 0.50f, h * 0.30f); val vy = contentTop + size / 2 + 10f * u
                drawCoverCard(cv, cx, vy, size, u, song, accent, accent2)
                val titleY = vy + size / 2 + 52f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                centeredLyric(cv, song, time, st, cx, (lyricTop + lyricBottom) / 2,
                    w * 0.72f, u, 44f, Color.WHITE, Color.argb(205, 255, 255, 255))
            } else {
                val vr = min(w, h) * 0.24f; val vx = w * 0.27f; val vy = h * 0.48f
                drawCoverCard(cv, vx, vy, vr * 2, u, song, accent, accent2)
                val x0 = max(w * 0.46f, vx + vr + 64f * u); val colW = w - pad - x0
                val titleY = h * 0.28f
                val th = titleBlock(cv, song, st, x0, titleY, colW, u, alignLeft = true)
                val lyricTop = titleY + th + 16f * u
                drawLyrics(cv, song, time, x0, (lyricTop + lyricBottom) / 2, colW, u, true,
                    lyricTop, lyricBottom, st, accent)
            }
        }
        31 -> { // 拍立得: tilted white instant-photo card, handwritten caption, lyric clear of card
            val cardH = if (stacked) min((lyricBottom - contentTop) * 0.68f, w * 0.64f * 1.18f)
                else min(h * 0.72f, 520f * u)
            val cardW = cardH / 1.18f
            val cardCx = if (stacked) cx else pad + cardW / 2 + 20f * u
            val cardCy = if (stacked) contentTop + 20f * u + cardH / 2 else h * 0.46f
            val tilt = -2f + (sin(time * 0.6) * 0.6f).toFloat()
            cv.save(); cv.rotate(tilt, cardCx, cardCy)
            val x0 = cardCx - cardW / 2; val y0 = cardCy - cardH / 2
            p.setShadowLayer(46f * u, 0f, 22f * u, Color.argb(150, 0, 0, 0))
            p.color = Color.rgb(250, 249, 246)
            cv.drawRoundRect(RectF(x0, y0, x0 + cardW, y0 + cardH), 10f * u, 10f * u, p)
            p.clearShadowLayer()
            val cov = cardW - 36f * u
            cv.save()
            val covClip = Path().apply {
                addRect(RectF(x0 + 18f * u, y0 + 18f * u, x0 + 18f * u + cov, y0 + 18f * u + cov),
                    Path.Direction.CW)
            }
            cv.clipPath(covClip)
            if (song.cover != null) drawBitmapCover(cv, song.cover!!,
                RectF(x0 + 18f * u, y0 + 18f * u, x0 + 18f * u + cov, y0 + 18f * u + cov),
                Paint(Paint.FILTER_BITMAP_FLAG))
            else {
                p.shader = LinearGradient(x0, y0, x0 + cardW, y0 + cardH,
                    rgba(accent, 0.8), rgba(accent2, 0.8), Shader.TileMode.CLAMP)
                cv.drawRect(x0 + 18f * u, y0 + 18f * u, x0 + 18f * u + cov, y0 + 18f * u + cov, p)
                p.shader = null
            }
            cv.restore()
            // tape strip over the top edge (inside the tilt transform)
            p.color = rgba(accent, 0.55)
            cv.drawRoundRect(RectF(cardCx - cardW * 0.18f, y0 - 12f * u,
                cardCx + cardW * 0.18f, y0 + 14f * u), 6f * u, 6f * u, p)
            // handwritten caption in the white chin of the card
            currentFontFamily = 4
            p.textAlign = Paint.Align.CENTER
            val capY = y0 + 18f * u + cov
            val chinH = cardH - 18f * u - cov
            val (capSize, capLines) = shrinkWrap(p, false, 700, 30f * u, 18f * u,
                song.title.ifEmpty { "untitled" }, cardW - 48f * u, maxLines = 1)
            p.setFont(false, 700, capSize); p.color = Color.rgb(38, 38, 42)
            capLines.forEach { cv.drawTextMid(it, cardCx, capY + chinH * 0.36f, p) }
            p.setFont(false, 500, 22f * u); p.color = Color.argb(150, 40, 40, 46)
            cv.drawTextMid(ellipsize(p, song.artist, cardW - 48f * u), cardCx, capY + chinH * 0.74f, p)
            currentFontFamily = st.fontFamily
            cv.restore()
            if (stacked) {
                val lyricTop = cardCy + cardH / 2 + 26f * u
                centeredLyric(cv, song, time, st, cx, (lyricTop + lyricBottom) / 2,
                    w * 0.72f, u, 44f, Color.WHITE, Color.argb(205, 255, 255, 255))
            } else {
                val x0t = cardCx + cardW / 2 + 56f * u; val colW = w - pad - x0t
                val titleY = h * 0.28f
                val th = titleBlock(cv, song, st, x0t, titleY, colW, u, alignLeft = true)
                val lyricTop = titleY + th + 16f * u
                drawLyrics(cv, song, time, x0t, (lyricTop + lyricBottom) / 2, colW, u, true,
                    lyricTop, lyricBottom, st, accent)
            }
        }
        32 -> { // 电台调频: FM dial ruler + needle by progress, lyric clear of the dial band
            val dialLeft = if (portrait) w * 0.14f else pad
            val dialRight = if (portrait) w * 0.86f else w - pad
            val dialCy = if (stacked) lyricBottom - 42f * u else h - 112f * u
            val dialH = 76f * u
            if (stacked) {
                val vr = min(w * 0.20f, h * 0.13f); val vy = contentTop + vr
                drawDiscCover(cv, cx, vy, vr, time, u, song, accent, p)
                val titleY = vy + vr + 48f * u
                val th = titleBlock(cv, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleY + th
                centeredLyric(cv, song, time, st, cx, (lyricTop + dialCy - dialH / 2 - 14f * u) / 2,
                    w * 0.72f, u, 42f, Color.WHITE, Color.argb(205, 255, 255, 255))
            } else {
                val vr = min(w, h) * 0.23f; val vx = w * 0.26f; val vy = h * 0.40f
                drawDiscCover(cv, vx, vy, vr, time, u, song, accent, p)
                val x0 = max(w * 0.44f, vx + vr + 60f * u); val colW = w - pad - x0
                val titleY = h * 0.22f
                val th = titleBlock(cv, song, st, x0, titleY, colW, u, alignLeft = true)
                val lyricTop = titleY + th + 16f * u
                drawLyrics(cv, song, time, x0, (lyricTop + dialCy - dialH / 2 - 14f * u) / 2, colW, u, true,
                    lyricTop, dialCy - dialH / 2 - 14f * u, st, accent)
            }
            // dial band (own strip below lyric, above watermark/time/progress)
            val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val prog = if (dur > 0) (time / dur).coerceIn(0.0, 1.0) else 0.0
            p.color = Color.argb(150, 16, 17, 22)
            cv.drawRoundRect(RectF(dialLeft, dialCy - dialH / 2, dialRight, dialCy + dialH / 2),
                20f * u, 20f * u, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.4f * u
            p.color = Color.argb(70, 255, 255, 255)
            cv.drawRoundRect(RectF(dialLeft, dialCy - dialH / 2, dialRight, dialCy + dialH / 2),
                20f * u, 20f * u, p)
            p.style = Paint.Style.FILL
            val rulerL = dialLeft + 26f * u; val rulerR = dialRight - 26f * u
            p.textAlign = Paint.Align.CENTER
            for (f in 88..108 step 2) {
                val x = rulerL + (rulerR - rulerL) * (f - 88) / 20f
                val major = f % 4 == 0
                p.color = Color.argb(if (major) 190 else 100, 255, 255, 255)
                cv.drawRect(x - 1f * u, dialCy + (if (major) 2f else 10f) * u,
                    x + 1f * u, dialCy + 22f * u, p)
                if (major) {
                    p.setFont(st.serif, 500, 17f * u)
                    p.color = Color.argb(170, 255, 255, 255)
                    cv.drawTextMid(f.toString(), x, dialCy + 34f * u, p)
                }
            }
            val freq = 88.0 + prog * 20.0
            p.textAlign = Paint.Align.LEFT
            p.setFont(st.serif, 900, 30f * u); p.color = rgba(accent, 0.95)
            cv.drawTextMid("FM ${"%.1f".format(freq)}", dialLeft + 26f * u, dialCy - 20f * u, p)
            if (st.showSpectrum) { // signal meter, inside the band's top-right
                val mb = spectrumBars(12, time, spectrum)
                val mw = 9f * u
                for (i in 0 until 12) {
                    val bh = max(3f * u, mb[i] * 24f * u)
                    val x = dialRight - 26f * u - (12 - i) * mw
                    p.color = if (i % 4 == 3) rgba(accent, 0.9) else Color.argb(150, 255, 255, 255)
                    cv.drawRoundRect(RectF(x, dialCy - 8f * u - bh, x + mw * 0.55f, dialCy - 8f * u),
                        2f * u, 2f * u, p)
                }
            }
            val needleX = rulerL + ((rulerR - rulerL) * prog).toFloat() +
                (sin(time * 7) * 1.2f * u).toFloat()
            p.color = rgba(accent, 0.35)
            cv.drawRect(needleX - 5f * u, dialCy - dialH / 2 + 8f * u,
                needleX + 5f * u, dialCy + dialH / 2 - 8f * u, p)
            p.color = rgba(accent, 0.98)
            cv.drawRect(needleX - 1.6f * u, dialCy - dialH / 2 + 8f * u,
                needleX + 1.6f * u, dialCy + dialH / 2 - 8f * u, p)
            cv.drawCircle(needleX, dialCy - dialH / 2 + 14f * u, 5f * u, p)
        }
        35 -> { // 夜海 dB: procedural bg by lyric mood + energy, HUD template
            val effS = max(0, idx)
            val ampS = if (spectrum != null && spectrum.isNotEmpty())
                (spectrum.average() * 2.2).coerceIn(0.0, 1.4) else 0.55 + 0.25 * sin(time * 0.23)
            val energy = (0.25 + ampS * 0.65).coerceIn(0.15, 1.0)
            val cueS = song.cues.getOrNull(effS)
            val moodT = ((cueS?.en ?: "") + " " + (cueS?.zh ?: "")).lowercase()
            val mood = when {
                listOf("fire", "burn", "run", "fast", "drive", "火", "跑", "冲").any { moodT.contains(it) } -> 4
                listOf("love", "heart", "kiss", "爱", "心").any { moodT.contains(it) } -> 3
                listOf("rain", "tear", "cry", "雨", "泪", "哭").any { moodT.contains(it) } -> 2
                listOf("moon", "star", "night", "dream", "月", "星", "夜", "梦").any { moodT.contains(it) } -> 1
                else -> 0
            }
            val (scene, seaAccent) = seaScene(song)
            if (!suppressTemplateBg && !drawAiBg(cv, w, h, song, time, st, u))
                drawSeaBg(cv, w, h, time, energy, mood, u, scene)
            val bpm = seaEstBpm(song)
            val beat = time * bpm / 60.0
            val beatPhase = beat - floor(beat)
            val titleUp = song.title.ifEmpty { "UNTITLED" }.uppercase()
            if (!suppressHeroes && time < 6.0) {
                val a = if (time < 3.6) 90 else (90 * (1 - (time - 3.6) / 2.4)).roundToInt()
                if (a > 0) {
                    val (ws, _) = shrinkWrap(p, st.serif, 900, h * 0.20f, 30f * u, titleUp, w * 0.92f, 1)
                    p.setFont(st.serif, 900, ws); p.textAlign = Paint.Align.CENTER
                    p.style = Paint.Style.STROKE; p.strokeWidth = 1.8f * u
                    p.color = Color.argb(a, 190, 220, 255)
                    cv.drawTextMid(titleUp, w / 2f, h * 0.42f, p)
                    p.style = Paint.Style.FILL
                }
            }
            val (tSize, _) = shrinkWrap(p, st.serif, 900, 40f * u, 20f * u, titleUp,
                w * (if (stacked) 0.52f else 0.27f), 1)
            p.setFont(st.serif, 900, tSize); p.textAlign = Paint.Align.LEFT; p.letterSpacing = 0f
            p.color = Color.argb(245, 245, 250, 255)
            if (!suppressHeroes) cv.drawTextMid(titleUp, pad, pad + 18f * u, p)
            p.setFont(st.serif, 900, 30f * u); p.textAlign = Paint.Align.RIGHT
            p.color = Color.argb(235, 235, 245, 255)
            cv.drawTextMid("≈$bpm BPM", w - pad, pad + 18f * u, p)
            val count = (floor(beat).toInt() % 8) + 1
            val pulse = 1f + 0.10f * exp(-beatPhase * 6).toFloat()
            val cSize = h * (if (stacked) 0.13f else 0.24f) * pulse
            p.setFont(st.serif, 900, cSize); p.textAlign = Paint.Align.CENTER
            val cxC = w * (if (stacked) 0.80f else 0.865f)
            val cyC = h * (if (stacked) 0.30f else 0.42f)
            p.color = Color.argb(190, 2, 8, 24)
            cv.drawTextMid(count.toString(), cxC + 3f * u, cyC + 3f * u, p)
            p.color = Color.WHITE
            cv.drawTextMid(count.toString(), cxC, cyC, p)
            p.setFont(st.serif, 700, 22f * u); p.color = Color.argb(220, 190, 220, 250)
            cv.drawTextMid("下底鼓", cxC, cyC + cSize * 0.62f, p)
            val sub = when {
                cueS == null -> titleUp
                st.showTrans && cueS.zh.isNotEmpty() -> cueS.zh
                else -> cueS.en
            }
            val nextT = song.cues.getOrNull(effS + 1)?.t ?: (cueS?.t?.plus(4) ?: 4.0)
            val progCue = if (cueS == null) 0.0 else
                ((time - cueS.t) / max(0.5, nextT - cueS.t)).coerceIn(0.0, 1.0)
            val subY = h * (if (stacked) 0.55f else 0.62f)
            val (sSize, _) = shrinkWrap(p, st.serif, 900, h * 0.052f * st.fontScale,
                22f * u, sub, w * (if (stacked) 0.86f else 0.72f), 1)
            p.setFont(st.serif, 900, sSize)
            val hiCount = (sub.length * progCue).roundToInt().coerceIn(0, sub.length)
            val hi = sub.take(hiCount); val rest = sub.drop(hiCount)
            val totalW = p.measureText(sub)
            var sx = (w - totalW) / 2f
            p.textAlign = Paint.Align.CENTER
            for ((part, col) in listOf(hi to seaAccent, rest to Color.WHITE)) {
                if (part.isEmpty()) continue
                val pw = p.measureText(part)
                p.color = Color.argb(200, 2, 8, 24)
                cv.drawTextMid(part, sx + pw / 2 + 2.5f * u, subY + 2.5f * u, p)
                p.color = col
                cv.drawTextMid(part, sx + pw / 2, subY, p)
                sx += pw
            }
            if (cueS != null && st.showTrans && cueS.zh.isNotEmpty() && cueS.en.isNotEmpty()) {
                p.setFont(st.serif, 500, 20f * u); p.color = Color.argb(170, 200, 222, 248)
                cv.drawTextMid(ellipsize(p, cueS.en, w * 0.7f), w / 2f, subY + sSize * 0.85f, p)
            }
            val bars = spectrumBars(72, time, spectrum)
            fun bandDb(from: Int, to: Int): Int {
                val avg = bars.slice(from until to).average()
                return (-44 + 38 * avg).roundToInt().coerceIn(-48, -3)
            }
            val hudY = h * (if (stacked) 0.655f else 0.812f)
            val groups = listOf(Triple("底鼓", bandDb(0, 12), "▲"),
                Triple("低音", bandDb(12, 36), "●"), Triple("旋律", bandDb(36, 72), "···"))
            groups.forEachIndexed { i, (label, db, icon) ->
                val gx = w * (0.20f + i * 0.30f)
                p.setFont(st.serif, 700, 20f * u); p.textAlign = Paint.Align.CENTER
                p.color = Color.argb(210, 180, 215, 250)
                cv.drawTextMid("$icon $label", gx, hudY, p)
                p.setFont(st.serif, 900, 40f * u)
                val vText = "$db"; val vw = p.measureText(vText)
                p.color = Color.WHITE
                cv.drawTextMid(vText, gx - 16f * u, hudY + 38f * u, p)
                p.setFont(st.serif, 700, 20f * u); p.color = seaAccent
                cv.drawTextMid("dB", gx - 16f * u + vw / 2 + 20f * u, hudY + 38f * u, p)
            }
            val waveY = h * (if (stacked) 0.715f else 0.945f)
            val durS = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val wBars = spectrumBars(110, time, spectrum)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * u; p.strokeCap = Paint.Cap.ROUND
            for (i in wBars.indices) {
                val x = pad + (w - pad * 2) * i / (wBars.size - 1)
                val bh = 3f * u + wBars[i] * 15f * u
                val played = durS > 0 && i.toFloat() / wBars.size <= time / durS
                p.color = if (played) seaAccent else Color.argb(110, 120, 170, 225)
                cv.drawLine(x, waveY - bh, x, waveY + bh, p)
            }
            p.style = Paint.Style.FILL
            val sections = listOf("前奏" to 0.0, "主歌" to 0.22, "副歌" to 0.48, "间奏" to 0.72, "尾声" to 0.92)
            for ((label, frac) in sections) {
                val x = pad + (w - pad * 2) * frac.toFloat()
                p.color = Color.argb(200, 190, 220, 250)
                cv.drawCircle(x, waveY, 3f * u, p)
                p.setFont(st.serif, 500, 16f * u); p.textAlign = Paint.Align.CENTER
                p.color = Color.argb(170, 180, 215, 250)
                cv.drawTextMid(label, x, waveY - 24f * u, p)
            }
        }
        34 -> { // 深蓝夜幕: navy radial, left micro-label + huge uppercase title,
            // right glowing rotating disc, restrained lyric, footer micro-type + page no.
            val durN = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val label = listOf(song.artist, if (durN > 0) fmtTime(durN) else "")
                .filter { it.isNotEmpty() }.joinToString("  ·  ")
            val titleUp = song.title.ifEmpty { "UNTITLED" }.uppercase()
            val effIdx = max(0, idx)
            val lyricText = if (song.cues.isNotEmpty()) song.cues[effIdx].en else ""
            val lyricZh = if (song.cues.isNotEmpty() && st.showTrans &&
                song.cues[effIdx].zh.isNotEmpty() && song.cues[effIdx].zh != lyricText)
                song.cues[effIdx].zh else ""
            val nextText = if (effIdx + 1 < song.cues.size) song.cues[effIdx + 1].en else ""
            val enter = cueEnter(song, idx, time)
            val rise = ((1 - enter) * 14f * u).toFloat()
            fun lyricBlock(x: Float, topY: Float, maxW: Float, align: Paint.Align) {
                if (lyricText.isEmpty()) return
                p.textAlign = align; p.letterSpacing = 0f
                val (ls, lLines) = shrinkWrap(p, st.serif, 700, 34f * u * st.fontScale, 20f * u, lyricText, maxW)
                val lh = ls * 1.3f
                p.setFont(st.serif, 700, ls)
                p.color = Color.argb((242 * enter).roundToInt(), 245, 248, 255)
                lLines.forEachIndexed { i, line -> cv.drawTextMid(line, x, topY + rise + lh * (i + 0.5f), p) }
                var y = topY + rise + lLines.size * lh
                if (lyricZh.isNotEmpty()) {
                    val (zs, zLines) = shrinkWrap(p, st.serif, 500, 21f * u, 14f * u, lyricZh, maxW)
                    p.setFont(st.serif, 500, zs)
                    p.color = Color.argb((185 * enter).roundToInt(), 168, 196, 235)
                    zLines.forEachIndexed { i, line ->
                        cv.drawTextMid(line, x, y + 10f * u + zs * 1.3f * (i + 0.5f), p)
                    }
                    y += 10f * u + zLines.size * zs * 1.3f
                }
                if (nextText.isNotEmpty()) {
                    p.setFont(st.serif, 500, 22f * u)
                    p.color = Color.argb(96, 200, 216, 242)
                    cv.drawTextMid(ellipsize(p, nextText, maxW), x, y + 30f * u, p)
                }
            }
            fun thinSpectrum(x0: Float, x1: Float, y: Float) {
                if (!st.showSpectrum) return
                val bars = spectrumBars(48, time, spectrum)
                val path = Path()
                for (i in bars.indices) {
                    val x = x0 + (x1 - x0) * i / (bars.size - 1)
                    val yy = y - bars[i] * 13f * u
                    if (i == 0) path.moveTo(x, yy) else path.lineTo(x, yy)
                }
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f * u
                p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
                p.color = Color.argb(120, 130, 175, 240)
                cv.drawPath(path, p); p.style = Paint.Style.FILL
            }
            val footer = listOf(song.artist, song.album, song.title)
                .filter { it.isNotEmpty() }.joinToString("  ·  ").uppercase()
            val pageNo = if (song.cues.isEmpty()) "01 / 01" else
                "${(effIdx + 1).toString().padStart(2, '0')} / ${song.cues.size.toString().padStart(2, '0')}"
            if (stacked) {
                val left = if (portrait) w * 0.14f else pad
                val colW = (if (portrait) w * 0.72f else w - pad * 2)
                val labelY = contentTop + 26f * u
                nightLabel(cv, label, left, labelY, u, colW, Paint.Align.LEFT)
                p.textAlign = Paint.Align.LEFT; p.letterSpacing = 0.04f
                val (ts, tLines) = shrinkWrap(p, false, 900, 62f * u, 30f * u, titleUp, colW)
                p.setFont(false, 900, ts); p.color = Color.rgb(246, 248, 252)
                val tLH = ts * 1.14f
                if (!suppressHeroes) tLines.forEachIndexed { i, line ->
                    cv.drawTextMid(line, left, labelY + 30f * u + tLH * (i + 0.5f), p)
                }
                p.letterSpacing = 0f
                val titleBot = labelY + 30f * u + tLines.size * tLH
                val vr = min(w * 0.27f, h * 0.145f)
                val discCy = min(titleBot + vr + 34f * u, h * (if (portrait) 0.47f else 0.50f))
                drawNightDisc(cv, cx, discCy, vr, time, u, song)
                val lyricTop = discCy + vr + 40f * u
                lyricBlock(cx, lyricTop, colW, Paint.Align.CENTER)
                thinSpectrum(cx - colW * 0.32f, cx + colW * 0.32f,
                    if (portrait) h * 0.695f else h - 86f * u)
                val footY = if (portrait) h * 0.72f else h - 48f * u
                nightLabel(cv, footer, left, footY, u, colW * 0.78f, Paint.Align.LEFT, 130)
                nightLabel(cv, pageNo, left + colW, footY, u, colW * 0.2f, Paint.Align.RIGHT, 130)
            } else {
                val left = w * 0.055f; val colW = w * 0.54f
                nightLabel(cv, label, left, h * 0.335f, u, colW, Paint.Align.LEFT)
                p.textAlign = Paint.Align.LEFT; p.letterSpacing = 0.04f
                val (ts, tLines) = shrinkWrap(p, false, 900, 68f * u, 32f * u, titleUp, colW)
                p.setFont(false, 900, ts); p.color = Color.rgb(246, 248, 252)
                val tLH = ts * 1.14f
                if (!suppressHeroes) tLines.forEachIndexed { i, line ->
                    cv.drawTextMid(line, left, h * 0.335f + 34f * u + tLH * (i + 0.5f), p)
                }
                p.letterSpacing = 0f
                val lyricTop = max(h * 0.56f, h * 0.335f + 34f * u + tLines.size * tLH + 44f * u)
                lyricBlock(left, lyricTop, colW, Paint.Align.LEFT)
                thinSpectrum(left, left + colW * 0.72f, h * 0.815f)
                drawNightDisc(cv, w * 0.795f, h * 0.435f, h * 0.205f, time, u, song)
                nightLabel(cv, footer, left, h - 44f * u, u, w * 0.62f, Paint.Align.LEFT, 130)
                nightLabel(cv, pageNo, w - left, h - 44f * u, u, w * 0.14f, Paint.Align.RIGHT, 130)
            }
        }

        36 -> { // 紫夜卡片: intro card + skeleton, cover-driven bg three states
            val bpm = seaEstBpm(song)
            val dur36 = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val ampC = if (spectrum != null && spectrum.isNotEmpty())
                (spectrum.average() * 2.2).coerceIn(0.0, 1.4) else 0.55 + 0.25 * sin(time * 0.23)
            val energy = (0.25 + ampC * 0.65).coerceIn(0.15, 1.0)
            val cs36 = coverStyle(song); val lav = cs36.accent
            val titleUp = song.title.ifEmpty { "UNTITLED" }.uppercase()
            val pad36 = 52f * u
            if (false && st.showIntroCard && time < st.introCardSec) {
                drawCardBg(cv, w, h, song, time, energy, accent, u, -1)
                if (!cs36.light) { p.color = Color.argb(90,40,24,90); cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p) }
                val enter = (time / 0.6).coerceIn(0.0, 1.0)
                val cardSize = h * 0.45f * (0.94f + 0.06f * enter.toFloat())
                drawCoverCardImg(cv, song, w/2f, h*0.40f, cardSize, (255*enter).roundToInt(),
                    Color.argb(180,255,255,255), u)
                p.textAlign = Paint.Align.CENTER
                p.setFont(false, 700, 30f*u); p.color = lav
                cv.drawTextMid("$bpm BPM", w/2f, h*0.40f + cardSize/2 + 36f*u, p)
                val (tsI, _) = shrinkWrap(p, false, 900, 52f*u, 28f*u, titleUp, w*0.8f)
                p.setFont(false, 900, tsI); p.color = cs36.text
                cv.drawTextMid(titleUp, w/2f, h*0.40f + cardSize/2 + 78f*u, p)
                if (song.artist.isNotEmpty()) {
                    p.setFont(false, 500, 22f*u); p.color = cs36.sub
                    cv.drawTextMid(song.artist.uppercase(), w/2f, h*0.40f + cardSize/2 + 112f*u, p)
                }
            } else {
                val frac = if (dur36 > 0) time/dur36 else 0.0
                val state = when {
                    st.animEffect in 1..3 -> st.animEffect - 1
                    energy > 0.72 -> 1
                    frac < 0.34 -> 0
                    frac < 0.67 -> 1
                    else -> 2
                }
                if (!suppressTemplateBg && !drawAiBg(cv, w, h, song, time, st, u)) drawCardBg(cv, w, h, song, time, energy, accent, u, state)
                p.textAlign = Paint.Align.LEFT
                val (ts, _) = shrinkWrap(p, false, 900, 40f*u, 24f*u, titleUp, w*0.42f)
                p.setFont(false, 900, ts); p.color = cs36.text
                if (!suppressHeroes) cv.drawTextMid(titleUp, pad36, pad36 + 18f*u, p)
                if (!suppressHeroes && song.artist.isNotEmpty()) {
                    p.setFont(false, 500, 20f*u); p.color = cs36.sub
                    cv.drawTextMid(song.artist.uppercase(), pad36, pad36 + 52f*u, p)
                }
                p.textAlign = Paint.Align.RIGHT; p.setFont(false, 900, 30f*u); p.color = cs36.text
                cv.drawTextMid("$bpm BPM", w - pad36, pad36 + 18f*u, p)
                val beats = (time - 3.0) * bpm / 60.0
                val count = max(1, beats.toInt() + 1)
                val pulse = 1.0 + 0.06 * max(0.0, 1.0 - (beats - beats.toInt()) * 3)
                p.textAlign = Paint.Align.CENTER
                p.setFont(false, 900, (150f*u*pulse).toFloat())
                p.color = Color.argb(200,0,0,0)
                cv.drawTextMid(count.toString(), w*0.865f + 3f*u, h*0.42f + 3f*u, p)
                p.color = cs36.text
                cv.drawTextMid(count.toString(), w*0.865f, h*0.42f, p)
                p.setFont(false, 700, 24f*u); p.color = lav
                cv.drawTextMid("下底鼓", w*0.865f, h*0.42f + 92f*u, p)
                val (pre, key) = cardCommentary(time, count, energy, dur36)
                p.setFont(false, 900, 44f*u)
                val preW = if (pre.isEmpty()) 0f else p.measureText(pre)
                val keyW = p.measureText(key)
                var sx = w/2f - (preW + keyW)/2
                p.textAlign = Paint.Align.LEFT
                for ((part, col) in listOf(pre to cs36.text, key to lav)) {
                    if (part.isEmpty()) continue
                    p.color = Color.argb(190,0,0,0); cv.drawTextMid(part, sx + 2f*u, h*0.68f + 2f*u, p)
                    p.color = col; cv.drawTextMid(part, sx, h*0.68f, p)
                    sx += p.measureText(part)
                }
                val bars = spectrumBars(72, time, spectrum)
                fun dbOf(from: Int, to: Int): Int {
                    var sum = 0.0; for (i in from until to) sum += bars[i]
                    val avg = sum / (to - from)
                    return (-58 + 55 * avg).roundToInt().coerceIn(-65, -3)
                }
                val labels = if (time < 12) listOf("低音","人声","旋律") else listOf("底鼓","低音","人声")
                val dbs = listOf(dbOf(0,24), dbOf(24,48), dbOf(48,72))
                val hudY = h - 150f*u
                for (i in 0 until 3) {
                    val gx = w * (0.20f + i * 0.30f)
                    p.textAlign = Paint.Align.CENTER
                    p.setFont(false, 700, 22f*u); p.color = lav
                    cv.drawTextMid(labels[i], gx, hudY, p)
                    p.setFont(false, 900, 44f*u); p.color = cs36.text
                    cv.drawTextMid("${dbs[i]}", gx - 16f*u, hudY + 38f*u, p)
                    p.textAlign = Paint.Align.LEFT; p.setFont(false, 700, 22f*u); p.color = lav
                    cv.drawTextMid("dB", gx + 34f*u, hudY + 38f*u, p)
                }
                val tlY = h - 52f*u; val tlL = pad36; val tlR = w - pad36
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f*u; p.color = rgba(lav, 0.55)
                val path = Path()
                for (i in bars.indices) {
                    val x = tlL + (tlR - tlL) * i / (bars.size - 1)
                    val yy = tlY - bars[i] * 16f*u
                    if (i == 0) path.moveTo(x, yy) else path.lineTo(x, yy)
                }
                cv.drawPath(path, p); p.style = Paint.Style.FILL
                val nodes = listOf(0.0 to "前奏", 0.22 to "主歌", 0.48 to "副歌", 0.72 to "间奏", 0.92 to "尾奏")
                p.textAlign = Paint.Align.CENTER; p.setFont(false, 500, 17f*u); p.color = cs36.sub
                for ((f, label) in nodes) {
                    val x = tlL + (tlR - tlL) * f.toFloat()
                    cv.drawCircle(x, tlY, 3.5f*u, p)
                    cv.drawTextMid(label, x, tlY - 26f*u, p)
                }
            }
        }
        in 38..43 -> { // Shader 完整模板: 新效果组合成完整视频模板 (效果背景+版式+歌词)
            val entryId = when (st.template) {
                38 -> 235; 39 -> 251; 40 -> 271; 41 -> 279; 42 -> 287; else -> 291 }
            // 模板自带 shader 背景 (不受背景开关影响); 用户另开背景效果时
            // drawFrame 已叠加其选择, 这里仍以模板效果为底保证模板完整性。
            if (!suppressTemplateBg && !st.bgShader)
                drawBgEffectLayer(cv, w, h, song, time,
                    st.copy(shaderChoice = entryId, bgShader = true,
                        shaderIntensity = max(st.shaderIntensity, 0.82f)),
                    accent, u, spectrum)
            premiumBgActive = false
            // readability veil
            p.shader = RadialGradient(cx, h * 0.5f, max(w, h) * 0.72f,
                intArrayOf(Color.TRANSPARENT, Color.argb(110, 0, 0, 0)), null, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
            when (st.template) {
                38, 43 -> { // 居中封面卡 + 标题 + 歌词
                    val vr = min(w, h) * 0.20f; val vy = h * 0.30f
                    drawCoverCard(cv, cx, vy, vr * 2, u, song, accent, accent2)
                    val titleY = vy + vr + 54f * u
                    val th = titleBlock(cv, song, st, cx, titleY, w * 0.78f, u)
                    drawLyrics(cv, song, time, cx, (titleY + th + lyricBottom) / 2,
                        w * 0.78f, u, false, titleY + th, lyricBottom, st, accent)
                }
                40, 42 -> { // 大字歌词主导
                    val th = titleBlock(cv, song, st, cx, max(contentTop + 36f * u, h * 0.15f), w * 0.78f, u)
                    bigLyric(cv, song, time, st, accent, cx, h * 0.56f, w * 0.86f, u, 76f, glow = true)
                }
                else -> { // 39/41 左封面右栏
                    val vr = min(w, h) * 0.25f; val vx = w * 0.27f; val vy = h * 0.47f
                    drawCoverCard(cv, vx, vy, vr * 2, u, song, accent, accent2)
                    val x0 = max(w * 0.47f, vx + vr + 64f * u); val colW = w - pad - x0
                    val titleY = h * 0.27f
                    val th = titleBlock(cv, song, st, x0, titleY, colW, u, alignLeft = true)
                    drawLyrics(cv, song, time, x0, (titleY + th + lyricBottom) / 2,
                        colW, u, true, titleY + th, lyricBottom, st, accent)
                }
            }
        }
        in 44..62 -> drawTop8(cv, w, h, song, time, st, spectrum, accent, accent2, u,
            portrait, stacked, pad, lyricBottom, contentTop)
        else -> bigLyric(cv, song, time, st, accent, cx, if (portrait) h * 0.44f else h * 0.52f, w * 0.84f, u, 64f)
    }
    drawTemplateChrome(cv, w, h, song, time, st, accent, accent2, u)
}




/** Cover-driven effect mapping + animation library (shared rules with desktop/web).
 *  kind: 0 dark, 1 light pixel/cross-stitch, 2 sketch, 3 light photo. */
data class CoverStyle(val kind: Int, val light: Boolean, val accent: Int, val text: Int, val sub: Int)
private var coverStyleKey by renderTl { 0 }; private var coverStyleCache: CoverStyle? by renderTl { null }
fun coverStyle(song: Song): CoverStyle {
    val cover = song.cover ?: return CoverStyle(0, false, Color.rgb(190,170,255), Color.WHITE, Color.rgb(220,210,255))
    val key = System.identityHashCode(cover)
    coverStyleCache?.let { if (key == coverStyleKey) return it }
    val small = Bitmap.createScaledBitmap(cover, 48, 48, true)
    var lumSum = 0.0; var satSum = 0.0; var edge = 0
    var sr = 0.0; var sg = 0.0; var sb = 0.0; var sn = 0
    for (y in 0 until 48) for (x in 0 until 48) {
        val c = small.getPixel(x, y)
        val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
        val sat = if (mx == 0) 0.0 else (mx - mn).toDouble() / mx
        lumSum += (r + g + b) / 3.0 / 255.0; satSum += sat
        if (sat > 0.35) { sr += r; sg += g; sb += b; sn++ }
        if (x > 0) { val pc = small.getPixel(x - 1, y)
            if (abs(r - Color.red(pc)) + abs(g - Color.green(pc)) + abs(b - Color.blue(pc)) > 90) edge++ }
    }
    val lum = lumSum / 2304; val sat = satSum / 2304; val edgeRatio = edge / 2304.0
    val acc = if (sn > 40) Color.rgb((sr/sn).roundToInt(), (sg/sn).roundToInt(), (sb/sn).roundToInt())
        else Color.rgb(225, 29, 72)
    val style = when {
        lum > 0.60 && edgeRatio > 0.10 -> CoverStyle(1, true, acc, Color.rgb(58,32,96), Color.rgb(110,80,150))
        lum > 0.60 -> CoverStyle(3, true, acc, Color.rgb(40,34,60), Color.rgb(100,92,130))
        sat < 0.16 -> CoverStyle(2, false, Color.rgb(90,220,210), Color.WHITE, Color.rgb(200,230,225))
        else -> CoverStyle(0, false, brighten(acc), Color.WHITE, mixWhite(brighten(acc),0.55))
    }
    coverStyleKey = key; coverStyleCache = style; return style
}
data class AnimEntry(val id: Int, val name: String, val cat: String, val template: Int,
                     val state: Int, val fitKinds: List<Int>, val lightPref: Double,
                     val satPref: Double, val complexity: Double, val desc: String)
val ANIM_LIBRARY = listOf(
    AnimEntry(1,"紫夜卡片·单卡","封面卡",36,0,listOf(0,3),0.25,0.7,0.3,"紫色模糊噪点+中央封面卡"),
    AnimEntry(2,"网格墙亮行扫描","封面卡",36,1,listOf(0),0.2,0.8,0.6,"8列封面墙逐行点亮"),
    AnimEntry(3,"叠卡透视","封面卡",36,2,listOf(0,3),0.3,0.6,0.5,"多卡3D倾斜叠放"),
    AnimEntry(4,"像素针脚扩散","纹理",36,0,listOf(1),0.85,0.55,0.45,"浅底十字绣x针脚扩散"),
    AnimEntry(5,"夜海星空涟漪","场景",35,0,listOf(0,2),0.2,0.5,0.4,"满月星空纸船涟漪"),
    AnimEntry(6,"深蓝夜幕辉光","场景",34,0,listOf(0,3),0.25,0.45,0.25,"深蓝晕染+辉光圆封面"),
    AnimEntry(7,"渐变流动","氛围",36,0,listOf(0,1,2,3),0.5,0.6,0.2,"取封面色组渐变流动"),
    AnimEntry(8,"万花筒镜像","封面卡",36,2,listOf(3,0),0.45,0.65,0.7,"扇区镜像旋转采样"),
    AnimEntry(9,"素描反转","纹理",35,0,listOf(2),0.55,0.15,0.4,"线稿双描+drop反转"),
    AnimEntry(10,"黑金黑胶","场景",35,0,listOf(0),0.15,0.5,0.35,"黑胶旋转+金色辉光"),
    AnimEntry(11,"五彩纸屑","氛围",36,1,listOf(1,3),0.8,0.75,0.55,"物理纸屑爆发"),
    AnimEntry(12,"故障色散","纹理",36,1,listOf(0,1),0.3,0.8,0.65,"条带位移+RGB分离"),
    AnimEntry(13,"封面流体晕染","氛围",36,0,listOf(0,1,2,3),0.5,0.55,0.25,"kawarp式封面色流体晕染通用兜底"),
    AnimEntry(14,"闪烁网格","纹理",36,1,listOf(0,2),0.3,0.4,0.5,"Flickering Grid 网格明暗闪烁"),
    AnimEntry(15,"取色渐变","氛围",36,0,listOf(0,1,3),0.55,0.65,0.2,"Paper Shaders式封面取色渐变"),
    AnimEntry(16,"CRT/VHS叠层","纹理",36,1,listOf(0,1),0.35,0.6,0.6,"扫描线+色散+噪点叠层"),
    AnimEntry(17,"粒子字片头","封面卡",36,0,listOf(0,3),0.3,0.6,0.5,"PixelWeave式粒子汇聚标题"),
    AnimEntry(18,"律动弹跳层","氛围",36,0,listOf(0,1,3),0.5,0.7,0.4,"FNF bop式随拍弹跳"),
    AnimEntry(19,"Mesh/Grain 渐变","高级感",37,0,listOf(0,1,2,3),0.45,0.55,0.25,"取封面三色细腻渐变+颗粒"),
    AnimEntry(20,"长虹玻璃","高级感",37,1,listOf(0,3),0.4,0.5,0.4,"封面竖条折射,比模糊高级一档"),
    AnimEntry(21,"极光幕/逆光雾","高级感",37,2,listOf(0,1,3),0.55,0.45,0.2,"留白雾光,浅色封面救星"),
    AnimEntry(22,"磨砂透射","高级感",37,3,listOf(1,3),0.8,0.4,0.2,"磨砂玻璃透出封面色"),
    AnimEntry(23,"珍珠虹彩","高级感",37,4,listOf(0,1,3),0.6,0.35,0.3,"薄膜干涉虹彩带"),
    AnimEntry(24,"丝绸 sheen","高级感",37,5,listOf(0,2),0.3,0.45,0.3,"斜向丝绸光泽带"),
    AnimEntry(25,"液态玻璃折射","高级感",37,6,listOf(0,1,3),0.55,0.45,0.35,"liquidGL式玻璃板折射封面色"),
    AnimEntry(26,"钛干涉色","高级感",37,7,listOf(0,2,3),0.35,0.5,0.3,"阳极氧化钛薄膜干涉渐变"),
    AnimEntry(27,"水墨晕染","高级感",37,8,listOf(1,2,3),0.75,0.25,0.25,"一色多阶水墨渗化+纸白留白"),
    AnimEntry(28,"星云深空","高级感",37,9,listOf(0,2),0.18,0.55,0.35,"域扭曲星云+极光帘+星点"),
    AnimEntry(29,"半调网点","纹理",37,10,listOf(1,3),0.7,0.5,0.5,"Paper halftone式网点疏密成像"),
    AnimEntry(30,"焦散水光","高级感",37,11,listOf(0,1,3),0.5,0.5,0.4,"水面焦散光纹流动"),
    AnimEntry(31,"合成波落日·原版","复古",37,0,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=0 seed=1000"),
    AnimEntry(32,"合成波落日·夜色","复古",37,0,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=0 seed=1101"),
    AnimEntry(33,"合成波落日·浅色","复古",37,0,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=0 seed=1202"),
    AnimEntry(34,"合成波落日·高饱和","复古",37,0,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=0 seed=1303"),
    AnimEntry(35,"数字雨·原版","复古",37,1,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=1 seed=1037"),
    AnimEntry(36,"数字雨·夜色","复古",37,1,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=1 seed=1138"),
    AnimEntry(37,"数字雨·浅色","复古",37,1,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=1 seed=1239"),
    AnimEntry(38,"数字雨·高饱和","复古",37,1,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=1 seed=1340"),
    AnimEntry(39,"超空间星流·原版","场景",37,2,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=2 seed=1074"),
    AnimEntry(40,"超空间星流·夜色","场景",37,2,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=2 seed=1175"),
    AnimEntry(41,"超空间星流·浅色","场景",37,2,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=2 seed=1276"),
    AnimEntry(42,"超空间星流·高饱和","场景",37,2,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=2 seed=1377"),
    AnimEntry(43,"萤火粒子·原版","氛围",37,3,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=3 seed=1111"),
    AnimEntry(44,"萤火粒子·夜色","氛围",37,3,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=3 seed=1212"),
    AnimEntry(45,"萤火粒子·浅色","氛围",37,3,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=3 seed=1313"),
    AnimEntry(46,"萤火粒子·高饱和","氛围",37,3,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=3 seed=1414"),
    AnimEntry(47,"夜雨斜线·原版","场景",37,4,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=4 seed=1148"),
    AnimEntry(48,"夜雨斜线·夜色","场景",37,4,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=4 seed=1249"),
    AnimEntry(49,"夜雨斜线·浅色","场景",37,4,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=4 seed=1350"),
    AnimEntry(50,"夜雨斜线·高饱和","场景",37,4,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=4 seed=1451"),
    AnimEntry(51,"飘雪·原版","场景",37,5,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=5 seed=1185"),
    AnimEntry(52,"飘雪·夜色","场景",37,5,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=5 seed=1286"),
    AnimEntry(53,"飘雪·浅色","场景",37,5,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=5 seed=1387"),
    AnimEntry(54,"飘雪·高饱和","场景",37,5,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=5 seed=1488"),
    AnimEntry(55,"气泡上浮·原版","氛围",37,6,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=6 seed=1222"),
    AnimEntry(56,"气泡上浮·夜色","氛围",37,6,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=6 seed=1323"),
    AnimEntry(57,"气泡上浮·浅色","氛围",37,6,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=6 seed=1424"),
    AnimEntry(58,"气泡上浮·高饱和","氛围",37,6,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=6 seed=1525"),
    AnimEntry(59,"纸屑雨·原版","氛围",37,7,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=7 seed=1259"),
    AnimEntry(60,"纸屑雨·夜色","氛围",37,7,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=7 seed=1360"),
    AnimEntry(61,"纸屑雨·浅色","氛围",37,7,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=7 seed=1461"),
    AnimEntry(62,"纸屑雨·高饱和","氛围",37,7,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=7 seed=1562"),
    AnimEntry(63,"频谱柱阵·原版","频谱",37,8,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=8 seed=1296"),
    AnimEntry(64,"频谱柱阵·夜色","频谱",37,8,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=8 seed=1397"),
    AnimEntry(65,"频谱柱阵·浅色","频谱",37,8,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=8 seed=1498"),
    AnimEntry(66,"频谱柱阵·高饱和","频谱",37,8,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=8 seed=1599"),
    AnimEntry(67,"波形线群·原版","频谱",37,9,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=9 seed=1333"),
    AnimEntry(68,"波形线群·夜色","频谱",37,9,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=9 seed=1434"),
    AnimEntry(69,"波形线群·浅色","频谱",37,9,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=9 seed=1535"),
    AnimEntry(70,"波形线群·高饱和","频谱",37,9,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=9 seed=1636"),
    AnimEntry(71,"涟漪同心圆·原版","氛围",37,10,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=10 seed=1370"),
    AnimEntry(72,"涟漪同心圆·夜色","氛围",37,10,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=10 seed=1471"),
    AnimEntry(73,"涟漪同心圆·浅色","氛围",37,10,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=10 seed=1572"),
    AnimEntry(74,"涟漪同心圆·高饱和","氛围",37,10,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=10 seed=1673"),
    AnimEntry(75,"旋涡星系·原版","场景",37,11,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=11 seed=1407"),
    AnimEntry(76,"旋涡星系·夜色","场景",37,11,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=11 seed=1508"),
    AnimEntry(77,"旋涡星系·浅色","场景",37,11,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=11 seed=1609"),
    AnimEntry(78,"旋涡星系·高饱和","场景",37,11,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=11 seed=1710"),
    AnimEntry(79,"漩涡弧线·原版","氛围",37,12,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=12 seed=1444"),
    AnimEntry(80,"漩涡弧线·夜色","氛围",37,12,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=12 seed=1545"),
    AnimEntry(81,"漩涡弧线·浅色","氛围",37,12,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=12 seed=1646"),
    AnimEntry(82,"漩涡弧线·高饱和","氛围",37,12,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=12 seed=1747"),
    AnimEntry(83,"等离子团·原版","高级感",37,13,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=13 seed=1481"),
    AnimEntry(84,"等离子团·夜色","高级感",37,13,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=13 seed=1582"),
    AnimEntry(85,"等离子团·浅色","高级感",37,13,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=13 seed=1683"),
    AnimEntry(86,"等离子团·高饱和","高级感",37,13,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=13 seed=1784"),
    AnimEntry(87,"极光帘·原版","高级感",37,14,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=14 seed=1518"),
    AnimEntry(88,"极光帘·夜色","高级感",37,14,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=14 seed=1619"),
    AnimEntry(89,"极光帘·浅色","高级感",37,14,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=14 seed=1720"),
    AnimEntry(90,"极光帘·高饱和","高级感",37,14,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=14 seed=1821"),
    AnimEntry(91,"丝绸光带·原版","高级感",37,15,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=15 seed=1555"),
    AnimEntry(92,"丝绸光带·夜色","高级感",37,15,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=15 seed=1656"),
    AnimEntry(93,"丝绸光带·浅色","高级感",37,15,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=15 seed=1757"),
    AnimEntry(94,"丝绸光带·高饱和","高级感",37,15,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=15 seed=1858"),
    AnimEntry(95,"蜂窝脉冲·原版","纹理",37,16,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=16 seed=1592"),
    AnimEntry(96,"蜂窝脉冲·夜色","纹理",37,16,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=16 seed=1693"),
    AnimEntry(97,"蜂窝脉冲·浅色","纹理",37,16,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=16 seed=1794"),
    AnimEntry(98,"蜂窝脉冲·高饱和","纹理",37,16,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=16 seed=1895"),
    AnimEntry(99,"三角马赛克·原版","纹理",37,17,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=17 seed=1629"),
    AnimEntry(100,"三角马赛克·夜色","纹理",37,17,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=17 seed=1730"),
    AnimEntry(101,"三角马赛克·浅色","纹理",37,17,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=17 seed=1831"),
    AnimEntry(102,"三角马赛克·高饱和","纹理",37,17,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=17 seed=1932"),
    AnimEntry(103,"棋盘波浪·原版","纹理",37,18,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=18 seed=1666"),
    AnimEntry(104,"棋盘波浪·夜色","纹理",37,18,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=18 seed=1767"),
    AnimEntry(105,"棋盘波浪·浅色","纹理",37,18,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=18 seed=1868"),
    AnimEntry(106,"棋盘波浪·高饱和","纹理",37,18,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=18 seed=1969"),
    AnimEntry(107,"斜纹流光·原版","纹理",37,19,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=19 seed=1703"),
    AnimEntry(108,"斜纹流光·夜色","纹理",37,19,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=19 seed=1804"),
    AnimEntry(109,"斜纹流光·浅色","纹理",37,19,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=19 seed=1905"),
    AnimEntry(110,"斜纹流光·高饱和","纹理",37,19,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=19 seed=2006"),
    AnimEntry(111,"点阵波浪·原版","纹理",37,20,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=20 seed=1740"),
    AnimEntry(112,"点阵波浪·夜色","纹理",37,20,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=20 seed=1841"),
    AnimEntry(113,"点阵波浪·浅色","纹理",37,20,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=20 seed=1942"),
    AnimEntry(114,"点阵波浪·高饱和","纹理",37,20,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=20 seed=2043"),
    AnimEntry(115,"等高线地形·原版","纹理",37,21,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=21 seed=1777"),
    AnimEntry(116,"等高线地形·夜色","纹理",37,21,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=21 seed=1878"),
    AnimEntry(117,"等高线地形·浅色","纹理",37,21,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=21 seed=1979"),
    AnimEntry(118,"等高线地形·高饱和","纹理",37,21,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=21 seed=2080"),
    AnimEntry(119,"细胞拼贴·原版","纹理",37,22,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=22 seed=1814"),
    AnimEntry(120,"细胞拼贴·夜色","纹理",37,22,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=22 seed=1915"),
    AnimEntry(121,"细胞拼贴·浅色","纹理",37,22,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=22 seed=2016"),
    AnimEntry(122,"细胞拼贴·高饱和","纹理",37,22,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=22 seed=2117"),
    AnimEntry(123,"散景光斑·原版","氛围",37,23,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=23 seed=1851"),
    AnimEntry(124,"散景光斑·夜色","氛围",37,23,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=23 seed=1952"),
    AnimEntry(125,"散景光斑·浅色","氛围",37,23,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=23 seed=2053"),
    AnimEntry(126,"散景光斑·高饱和","氛围",37,23,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=23 seed=2154"),
    AnimEntry(127,"镜头光晕·原版","氛围",37,24,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=24 seed=1888"),
    AnimEntry(128,"镜头光晕·夜色","氛围",37,24,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=24 seed=1989"),
    AnimEntry(129,"镜头光晕·浅色","氛围",37,24,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=24 seed=2090"),
    AnimEntry(130,"镜头光晕·高饱和","氛围",37,24,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=24 seed=2191"),
    AnimEntry(131,"放射光芒·原版","氛围",37,25,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=25 seed=1925"),
    AnimEntry(132,"放射光芒·夜色","氛围",37,25,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=25 seed=2026"),
    AnimEntry(133,"放射光芒·浅色","氛围",37,25,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=25 seed=2127"),
    AnimEntry(134,"放射光芒·高饱和","氛围",37,25,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=25 seed=2228"),
    AnimEntry(135,"山峦视差·原版","场景",37,26,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=26 seed=1962"),
    AnimEntry(136,"山峦视差·夜色","场景",37,26,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=26 seed=2063"),
    AnimEntry(137,"山峦视差·浅色","场景",37,26,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=26 seed=2164"),
    AnimEntry(138,"山峦视差·高饱和","场景",37,26,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=26 seed=2265"),
    AnimEntry(139,"城市夜窗·原版","场景",37,27,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=27 seed=1999"),
    AnimEntry(140,"城市夜窗·夜色","场景",37,27,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=27 seed=2100"),
    AnimEntry(141,"城市夜窗·浅色","场景",37,27,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=27 seed=2201"),
    AnimEntry(142,"城市夜窗·高饱和","场景",37,27,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=27 seed=2302"),
    AnimEntry(143,"烟花绽放·原版","场景",37,28,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=28 seed=2036"),
    AnimEntry(144,"烟花绽放·夜色","场景",37,28,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=28 seed=2137"),
    AnimEntry(145,"烟花绽放·浅色","场景",37,28,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=28 seed=2238"),
    AnimEntry(146,"烟花绽放·高饱和","场景",37,28,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=28 seed=2339"),
    AnimEntry(147,"流星雨·原版","场景",37,29,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=29 seed=2073"),
    AnimEntry(148,"流星雨·夜色","场景",37,29,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=29 seed=2174"),
    AnimEntry(149,"流星雨·浅色","场景",37,29,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=29 seed=2275"),
    AnimEntry(150,"流星雨·高饱和","场景",37,29,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=29 seed=2376"),
    AnimEntry(151,"轨道行星·原版","场景",37,30,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=30 seed=2110"),
    AnimEntry(152,"轨道行星·夜色","场景",37,30,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=30 seed=2211"),
    AnimEntry(153,"轨道行星·浅色","场景",37,30,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=30 seed=2312"),
    AnimEntry(154,"轨道行星·高饱和","场景",37,30,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=30 seed=2413"),
    AnimEntry(155,"双螺旋·原版","纹理",37,31,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=31 seed=2147"),
    AnimEntry(156,"双螺旋·夜色","纹理",37,31,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=31 seed=2248"),
    AnimEntry(157,"双螺旋·浅色","纹理",37,31,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=31 seed=2349"),
    AnimEntry(158,"双螺旋·高饱和","纹理",37,31,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=31 seed=2450"),
    AnimEntry(159,"心电波形·原版","频谱",37,32,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=32 seed=2184"),
    AnimEntry(160,"心电波形·夜色","频谱",37,32,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=32 seed=2285"),
    AnimEntry(161,"心电波形·浅色","频谱",37,32,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=32 seed=2386"),
    AnimEntry(162,"心电波形·高饱和","频谱",37,32,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=32 seed=2487"),
    AnimEntry(163,"等距方块·原版","纹理",37,33,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=33 seed=2221"),
    AnimEntry(164,"等距方块·夜色","纹理",37,33,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=33 seed=2322"),
    AnimEntry(165,"等距方块·浅色","纹理",37,33,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=33 seed=2423"),
    AnimEntry(166,"等距方块·高饱和","纹理",37,33,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=33 seed=2524"),
    AnimEntry(167,"花瓣万花筒·原版","氛围",37,34,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=34 seed=2258"),
    AnimEntry(168,"花瓣万花筒·夜色","氛围",37,34,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=34 seed=2359"),
    AnimEntry(169,"花瓣万花筒·浅色","氛围",37,34,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=34 seed=2460"),
    AnimEntry(170,"花瓣万花筒·高饱和","氛围",37,34,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=34 seed=2561"),
    AnimEntry(171,"封面像素画·原版","封面处理",37,35,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=35 seed=2295"),
    AnimEntry(172,"封面像素画·夜色","封面处理",37,35,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=35 seed=2396"),
    AnimEntry(173,"封面像素画·浅色","封面处理",37,35,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=35 seed=2497"),
    AnimEntry(174,"封面像素画·高饱和","封面处理",37,35,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=35 seed=2598"),
    AnimEntry(175,"封面半调·原版","封面处理",37,36,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=36 seed=2332"),
    AnimEntry(176,"封面半调·夜色","封面处理",37,36,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=36 seed=2433"),
    AnimEntry(177,"封面半调·浅色","封面处理",37,36,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=36 seed=2534"),
    AnimEntry(178,"封面半调·高饱和","封面处理",37,36,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=36 seed=2635"),
    AnimEntry(179,"封面故障切片·原版","封面处理",37,37,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=37 seed=2369"),
    AnimEntry(180,"封面故障切片·夜色","封面处理",37,37,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=37 seed=2470"),
    AnimEntry(181,"封面故障切片·浅色","封面处理",37,37,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=37 seed=2571"),
    AnimEntry(182,"封面故障切片·高饱和","封面处理",37,37,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=37 seed=2672"),
    AnimEntry(183,"封面扫描线·原版","封面处理",37,38,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=38 seed=2406"),
    AnimEntry(184,"封面扫描线·夜色","封面处理",37,38,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=38 seed=2507"),
    AnimEntry(185,"封面扫描线·浅色","封面处理",37,38,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=38 seed=2608"),
    AnimEntry(186,"封面扫描线·高饱和","封面处理",37,38,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=38 seed=2709"),
    AnimEntry(187,"水墨团晕·原版","高级感",37,39,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=39 seed=2443"),
    AnimEntry(188,"水墨团晕·夜色","高级感",37,39,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=39 seed=2544"),
    AnimEntry(189,"水墨团晕·浅色","高级感",37,39,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=39 seed=2645"),
    AnimEntry(190,"水墨团晕·高饱和","高级感",37,39,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=39 seed=2746"),
    AnimEntry(191,"焦散光网·原版","高级感",37,40,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=40 seed=2480"),
    AnimEntry(192,"焦散光网·夜色","高级感",37,40,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=40 seed=2581"),
    AnimEntry(193,"焦散光网·浅色","高级感",37,40,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=40 seed=2682"),
    AnimEntry(194,"焦散光网·高饱和","高级感",37,40,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=40 seed=2783"),
    AnimEntry(195,"星云团·原版","场景",37,41,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=41 seed=2517"),
    AnimEntry(196,"星云团·夜色","场景",37,41,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=41 seed=2618"),
    AnimEntry(197,"星云团·浅色","场景",37,41,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=41 seed=2719"),
    AnimEntry(198,"星云团·高饱和","场景",37,41,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=41 seed=2820"),
    AnimEntry(199,"网格渐变团·原版","高级感",37,42,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=42 seed=2554"),
    AnimEntry(200,"网格渐变团·夜色","高级感",37,42,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=42 seed=2655"),
    AnimEntry(201,"网格渐变团·浅色","高级感",37,42,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=42 seed=2756"),
    AnimEntry(202,"网格渐变团·高饱和","高级感",37,42,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=42 seed=2857"),
    AnimEntry(203,"玻璃竖条·原版","高级感",37,43,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=43 seed=2591"),
    AnimEntry(204,"玻璃竖条·夜色","高级感",37,43,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=43 seed=2692"),
    AnimEntry(205,"玻璃竖条·浅色","高级感",37,43,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=43 seed=2793"),
    AnimEntry(206,"玻璃竖条·高饱和","高级感",37,43,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=43 seed=2894"),
    AnimEntry(207,"黑胶纹路·原版","场景",37,44,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=44 seed=2628"),
    AnimEntry(208,"黑胶纹路·夜色","场景",37,44,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=44 seed=2729"),
    AnimEntry(209,"黑胶纹路·浅色","场景",37,44,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=44 seed=2830"),
    AnimEntry(210,"黑胶纹路·高饱和","场景",37,44,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=44 seed=2931"),
    AnimEntry(211,"磁带双轮·原版","复古",37,45,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=45 seed=2665"),
    AnimEntry(212,"磁带双轮·夜色","复古",37,45,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=45 seed=2766"),
    AnimEntry(213,"磁带双轮·浅色","复古",37,45,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=45 seed=2867"),
    AnimEntry(214,"磁带双轮·高饱和","复古",37,45,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=45 seed=2968"),
    AnimEntry(215,"电视雪花·原版","复古",37,46,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=46 seed=2702"),
    AnimEntry(216,"电视雪花·夜色","复古",37,46,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=46 seed=2803"),
    AnimEntry(217,"电视雪花·浅色","复古",37,46,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=46 seed=2904"),
    AnimEntry(218,"电视雪花·高饱和","复古",37,46,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=46 seed=3005"),
    AnimEntry(219,"封面抖动点·原版","封面处理",37,47,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=47 seed=2739"),
    AnimEntry(220,"封面抖动点·夜色","封面处理",37,47,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=47 seed=2840"),
    AnimEntry(221,"封面抖动点·浅色","封面处理",37,47,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=47 seed=2941"),
    AnimEntry(222,"封面抖动点·高饱和","封面处理",37,47,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=47 seed=3042"),
    AnimEntry(223,"封面色阶带·原版","封面处理",37,48,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=48 seed=2776"),
    AnimEntry(224,"封面色阶带·夜色","封面处理",37,48,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=48 seed=2877"),
    AnimEntry(225,"封面色阶带·浅色","封面处理",37,48,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=48 seed=2978"),
    AnimEntry(226,"封面色阶带·高饱和","封面处理",37,48,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=48 seed=3079"),
    AnimEntry(227,"封面亮点阵·原版","封面处理",37,49,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=49 seed=2813"),
    AnimEntry(228,"封面亮点阵·夜色","封面处理",37,49,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=49 seed=2914"),
    AnimEntry(229,"封面亮点阵·浅色","封面处理",37,49,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=49 seed=3015"),
    AnimEntry(230,"封面亮点阵·高饱和","封面处理",37,49,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=49 seed=3116"),
    AnimEntry(231,"流体色团·原版","高级感",37,50,listOf(0,1,2,3),0.50,0.6,0.4,"参数化效果 family=50 seed=2850"),
    AnimEntry(232,"流体色团·夜色","高级感",37,50,listOf(0,1,2,3),0.25,0.6,0.4,"参数化效果 family=50 seed=2951"),
    AnimEntry(233,"流体色团·浅色","高级感",37,50,listOf(0,1,2,3),0.95,0.6,0.4,"参数化效果 family=50 seed=3052"),
    AnimEntry(234,"流体色团·高饱和","高级感",37,50,listOf(0,1,2,3),0.60,0.6,0.4,"参数化效果 family=50 seed=3153"),
) + SIMILAR_FX_CATALOG.flatMap { e ->
    // 批次C id 235..298: family 51..66 x 4 变体 (原版/夜色/浅色/高饱和),
    // ParamFx.builtin(id) 自动映射 family=(id-31)/4, 与 Effects200 同规则。
    listOf("原版" to 0.50, "夜色" to 0.25, "浅色" to 0.95, "高饱和" to 0.60)
        .mapIndexed { v, (suffix, light) ->
            AnimEntry(e.builtinId + v, "${e.name}·$suffix", e.cat, 37, e.family,
                listOf(0, 1, 2, 3), light, 0.6, 0.45,
                "${e.desc} (inspired by ${e.source}, ${e.license})")
        }
}
/** Built-in 30 + hot-delivered effects (manifest effects segment). */
private var animLibKey by renderTl { 0 }
private var animLibCache: List<AnimEntry>? by renderTl { null }
fun animLibraryAll(): List<AnimEntry> {
    // Called every frame by drawBgEffectLayer: rebuilding a 298-entry map
    // per frame was pure allocation churn during export. Cache until the
    // hotupdate effects list identity changes.
    val key = System.identityHashCode(HotUpdate.current.effects)
    animLibCache?.let { if (key == animLibKey) return it }
    // 内置目录兜底; hotupdate effects 同名覆盖 (参数/分类热更新), 新名追加。不走社区。
    val byName = LinkedHashMap<String, AnimEntry>()
    ANIM_LIBRARY.forEach { byName[it.name] = it }
    HotUpdate.current.effects.forEach { e ->
        byName[e.name] = AnimEntry(e.id, e.name, e.cat, 37, e.builtinId, e.fitKinds,
            e.lightPref, e.satPref, e.complexity, e.desc)
    }
    return byName.values.toList().also { animLibKey = key; animLibCache = it }
}
private var rankedKey by renderTl { 0 }
private var rankedCache: List<Pair<AnimEntry, Int>>? by renderTl { null }
fun animLibraryRanked(song: Song): List<Pair<AnimEntry, Int>> {
    val rKey = System.identityHashCode(song.cover) * 31 + System.identityHashCode(HotUpdate.current.effects)
    rankedCache?.let { if (rKey == rankedKey) return it }
    val cs = coverStyle(song)
    val (lum, sat, edge) = when (cs.kind) {
        1 -> Triple(0.78, 0.55, 0.22); 3 -> Triple(0.72, 0.45, 0.08)
        2 -> Triple(0.42, 0.12, 0.18); else -> Triple(0.30, 0.68, 0.12)
    }
    return animLibraryAll().map { e ->
        var score = 42.0
        score += if (cs.kind in e.fitKinds) 26 else -8
        score += 14 * (1 - abs(lum - e.lightPref))
        score += 10 * (1 - abs(sat - e.satPref))
        score += 8 * (1 - abs(edge * 2.2 - e.complexity))
        e to score.roundToInt().coerceIn(5, 99)
    }.sortedByDescending { it.second }.also { rankedKey = rKey; rankedCache = it }
}
private fun drawCoverCardImg(cv: Canvas, song: Song, cx: Float, cy: Float, size: Float,
                             alpha: Int, border: Int, u: Float, rot: Float = 0f,
                             softShadow: Boolean = false) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG or
        if (softShadow) Paint.FILTER_BITMAP_FLAG else 0)
    cv.save(); cv.rotate(rot, cx, cy)
    val rect = RectF(cx - size/2, cy - size/2, cx + size/2, cy + size/2)
    // 片头 (softShadow): same blurred shadow + 18u radius as the main
    // cover card (drawCoverCardRaw) — the old flat offset rect read as
    // a hard grey strip on the right/bottom edge (2027-01-02 视频证据)
    // and popped at morph arrival. Collage callers keep the cheap flat
    // shadow (many covers/frame, blur would cost).
    val radius = if (softShadow) 18f * u else 10f * u
    if (softShadow) {
        p.setShadowLayer(55f * u, 0f, 24f * u,
            Color.argb(alpha * 153 / 255, 0, 0, 0))
        p.color = Color.argb(alpha, 26, 28, 32)
        cv.drawRoundRect(rect, radius, radius, p)
        p.clearShadowLayer()
    } else {
        p.color = Color.argb(alpha/3, 0, 0, 0)
        cv.drawRoundRect(RectF(rect.left+8*u, rect.top+12*u, rect.right+8*u, rect.bottom+12*u), radius, radius, p)
    }
    val cover = song.cover
    if (cover != null) {
        cv.save()
        val path = Path(); path.addRoundRect(rect, radius, radius, Path.Direction.CW); cv.clipPath(path)
        p.alpha = alpha
        val side = min(cover.width, cover.height)
        cv.drawBitmap(cover, Rect((cover.width-side)/2,(cover.height-side)/2,(cover.width+side)/2,(cover.height+side)/2), rect, p)
        p.alpha = 255; cv.restore()
    } else { p.color = Color.argb(alpha, 90, 60, 160); cv.drawRoundRect(rect, radius, radius, p) }
    // softShadow border matches main card exactly (1.4u) so morph
    // arrival has no stroke pop either.
    p.style = Paint.Style.STROKE
    p.strokeWidth = if (softShadow) 1.4f * u else 2f * u; p.color = border
    cv.drawRoundRect(rect, radius, radius, p); p.style = Paint.Style.FILL
    cv.restore()
}
private fun drawCardBg(cv: Canvas, w: Int, h: Int, song: Song, time: Double, energy: Double,
                       accent: Int, u: Float, state: Int) {
    if (premiumBgActive) return
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val cs = coverStyle(song)
    val shaderMode = if (cs.light) 1 else if (state == 1) 0 else 3
    val shaderOk = ShaderBg.draw(cv, w, h, shaderMode, time, cs.accent,
        floatArrayOf(energy.toFloat(), energy.toFloat(), 0.5f, 0.5f), energy)
    if (shaderOk) {
        // shader painted base; skip canvas base, still draw card states below
    } else if (cs.light) {
        p.shader = LinearGradient(0f,0f,w.toFloat(),h.toFloat(),coverBg(Color.rgb(246,240,232)),coverBg(Color.rgb(238,228,238)),Shader.TileMode.CLAMP)
        cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader = null
        if (cs.kind == 1) {
            var seed = 424242
            fun rnd(): Double { seed = (seed * 1103515245 + 12345) and 0x7fffffff; return seed / 2147483647.0 }
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f*u; p.strokeCap = Paint.Cap.ROUND
            for (i in 0 until 520) {
                val x = rnd()*w; val y = rnd()*h
                val dist = hypot(x-w/2.0, y-h*0.42)/(w*0.55)
                if (rnd() < dist*0.75) continue
                val col = when (i%3) { 0 -> cs.accent; 1 -> Color.rgb(150,110,220); else -> Color.rgb(240,130,180) }
                p.color = rgba(col, ((120+100*(1-dist))/255.0).coerceIn(0.15,0.9))
                val r = ((5+rnd()*5)*u).toFloat()
                cv.drawLine((x-r).toFloat(),(y-r).toFloat(),(x+r).toFloat(),(y+r).toFloat(),p)
                cv.drawLine((x-r).toFloat(),(y+r).toFloat(),(x+r).toFloat(),(y-r).toFloat(),p)
            }
            p.style = Paint.Style.FILL
        }
    } else {
        p.shader = LinearGradient(0f,0f,w.toFloat(),h.toFloat(),coverBg(Color.rgb(38,24,74)),coverBg(Color.rgb(16,10,38)),Shader.TileMode.CLAMP)
        cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader = null
        p.shader = RadialGradient(w*0.5f,h*0.42f,max(w,h)*0.55f,rgba(accent,0.35),rgba(accent,0.0),Shader.TileMode.CLAMP)
        cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader = null
        // Canvas equivalent of the AGSL base (export software canvas):
        // drifting accent glow + scanning band so frames keep moving and
        // match the preview instead of freezing on a static gradient.
        val gx = w * (0.5f + 0.22f * sin(time * 0.23).toFloat())
        val gy = h * (0.42f + 0.14f * cos(time * 0.19).toFloat())
        p.shader = RadialGradient(gx, gy, max(w,h)*0.42f, rgba(accent,0.30), rgba(accent,0.0), Shader.TileMode.CLAMP)
        cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader = null
        val scanY = ((time * 0.14) % 1.0).toFloat() * h
        p.shader = LinearGradient(0f, scanY - h*0.09f, 0f, scanY + h*0.09f,
            intArrayOf(Color.TRANSPARENT, rgba(accent,0.16), Color.TRANSPARENT),
            floatArrayOf(0f,0.5f,1f), Shader.TileMode.CLAMP)
        cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p); p.shader = null
    }
    when (state) {
        -1 -> {}
        1 -> {
            val cols = 8; val rows = 4
            val cw = w.toFloat()/cols; val ch = h.toFloat()/rows
            val scanRow = ((time*1.4).toInt() % rows + rows) % rows
            for (r in 0 until rows) for (c in 0 until cols) {
                val jump = if ((r*cols+c) == ((time*7).toInt() % (cols*rows))) -8f*u else 0f
                val bright = r == scanRow || (r+c)%2==0
                drawCoverCardImg(cv, song, cw*(c+0.5f), ch*(r+0.5f)+jump, min(cw,ch)*0.86f,
                    if (bright) 235 else 90, Color.argb(90,255,255,255), u)
            }
            p.color = if (cs.light) rgba(coverBg(Color.rgb(246,240,232)),70/255.0) else rgba(coverBg(Color.rgb(20,12,44)),120/255.0)
            cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p)
        }
        2 -> {
            for (i in 0 until 5) {
                val fx = 0.16f + i*0.17f
                drawCoverCardImg(cv, song, w*fx, h*(0.40f + (i%2)*0.05f), h*0.42f, 240,
                    Color.argb(200,255,255,255), u, rot = -14f + i*7f)
            }
            p.color = if (cs.light) rgba(coverBg(Color.rgb(246,240,232)),60/255.0) else rgba(coverBg(Color.rgb(20,12,44)),90/255.0)
            cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p)
        }
        else -> {
            drawCoverCardImg(cv, song, w/2f, h*0.40f, h*0.46f, 200, Color.argb(70,255,255,255), u)
            p.color = if (cs.light) rgba(coverBg(Color.rgb(246,240,232)),80/255.0) else rgba(coverBg(Color.rgb(20,12,44)),130/255.0)
            cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p)
        }
    }
    var seed2 = 987654
    fun rnd2(): Double { seed2 = (seed2 * 1103515245 + 12345) and 0x7fffffff; return seed2 / 2147483647.0 }
    for (i in 0 until 420) {
        p.color = if (cs.light) Color.argb(28,60,40,90) else Color.argb(36,255,255,255)
        cv.drawCircle((rnd2()*w).toFloat(), (rnd2()*h).toFloat(), 1.1f*u, p)
    }
    if ((time*2).toInt() % 17 == 0) {
        p.color = Color.argb(46,255,60,120); cv.drawRect(3f*u,0f,w.toFloat(),h.toFloat(),p)
        p.color = Color.argb(46,60,200,255); cv.drawRect(0f,0f,w-3f*u,h.toFloat(),p)
    }
}
private fun cardCommentary(time: Double, count: Int, energy: Double, dur: Double): Pair<String,String> {
    // 只保留报数/段落类文案 (0.1.5.12 清理矫情解说句)
    val frac = if (dur > 0) time/dur else 0.0
    return when {
        count in 23..25 || count in 57..59 || count in 95..97 -> "数着：" to "${count}下了"
        time < 6 -> "前奏" to " · 第 ${count} 下"
        frac < 0.22 -> "主歌" to " · 第 ${count} 下"
        frac < 0.48 -> "副歌" to " · 第 ${count} 下"
        frac < 0.72 -> "间奏" to " · 第 ${count} 下"
        frac < 0.92 -> "副歌" to " · 第 ${count} 下"
        else -> "尾奏" to " · 第 ${count} 下"
    }
}

/** 夜海 dB (35): BPM/energy/mood/scene analysis + procedural night-sea bg.
 *  Background animation follows lyric imagery + genre energy. */
private var bpmKey by renderTl { 0 }; private var bpmCache by renderTl { 128 }
fun seaEstBpm(song: Song): Int {
    // Was zip+sort allocation every frame (drawFrame intro math + templates)
    val key = System.identityHashCode(song.cues) * 31 + song.cues.size
    if (key == bpmKey) return bpmCache
    val gaps = song.cues.zipWithNext { a, b -> b.t - a.t }.filter { it in 0.8..8.0 }.sorted()
    if (gaps.isEmpty()) { bpmKey = key; bpmCache = 128; return 128 }
    var bpm = 60.0 / gaps[gaps.size / 2] * 4
    while (bpm < 70) bpm *= 2
    while (bpm > 170) bpm /= 2
    return bpm.roundToInt().also { bpmKey = key; bpmCache = it }
}
private var moodKey by renderTl { Long.MIN_VALUE }; private var moodCache by renderTl { 0 }
private fun seaMood(song: Song, cueIdx: Int): Int {
    val key = System.identityHashCode(song.cues).toLong() * 100000L + cueIdx
    if (key == moodKey) return moodCache
    val cueS = song.cues.getOrNull(cueIdx)
    val moodT = ((cueS?.en ?: "") + " " + (cueS?.zh ?: "")).lowercase()
    val mood = when {
        listOf("fire", "burn", "run", "fast", "drive", "火", "跑", "冲").any { moodT.contains(it) } -> 4
        listOf("love", "heart", "kiss", "爱", "心").any { moodT.contains(it) } -> 3
        listOf("rain", "tear", "cry", "雨", "泪", "哭").any { moodT.contains(it) } -> 2
        listOf("moon", "star", "night", "dream", "月", "星", "夜", "梦").any { moodT.contains(it) } -> 1
        else -> 0
    }
    moodKey = key; moodCache = mood; return mood
}
fun seaScene(song: Song): Pair<Int, Int> {
    val t = (song.title + " " + song.artist + " " +
        song.cues.take(12).joinToString(" ") { it.en + it.zh }).lowercase()
    return when {
        listOf("christmas", "santa", "jingle", "圣诞", "铃铛", "雪人").any { t.contains(it) } ->
            1 to Color.rgb(255, 150, 190)
        listOf("gold", "king", "money", "rich", "金", "王", "钱").any { t.contains(it) } ->
            2 to Color.rgb(235, 195, 110)
        listOf("dark", "aggressive", "rage", "phonk", "压迫", "狂", "怒").any { t.contains(it) } ->
            3 to Color.rgb(90, 220, 210)
        else -> 0 to Color.rgb(150, 205, 255)
    }
}
private fun drawSeaBg(cv: Canvas, w: Int, h: Int, time: Double, energy: Double,
                      mood: Int, u: Float, scene: Int) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val tints = listOf(Color.rgb(46, 92, 180), Color.rgb(90, 140, 220), Color.rgb(70, 110, 170),
        Color.rgb(120, 110, 190), Color.rgb(90, 90, 200))
    val tint = coverGlow(tints[mood.coerceIn(0, 4)])
    p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
        intArrayOf(coverBg(Color.rgb(4, 8, 20)), coverBg(Color.rgb(8, 18, 42)), coverBg(Color.rgb(3, 6, 16))),
        floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
    var seed = 1234567
    fun rnd(): Double { seed = (seed * 1103515245 + 12345) and 0x7fffffff; return seed / 2147483647.0 }
    for (i in 0 until 150) {
        val x = rnd() * w; val y = rnd() * h * 0.55
        val tw = 0.35 + 0.65 * abs(sin(time * (0.6 + energy) + i * 1.7))
        p.color = Color.argb((150 * tw).roundToInt(), 200, 225, 255)
        cv.drawCircle(x.toFloat(), y.toFloat(), ((0.8 + rnd() * 1.6) * u).toFloat(), p)
    }
    val push = 1.0 + 0.05 * energy * sin(time * 0.11) + 0.03 * energy
    val mx = w * 0.70f; val my = h * 0.30f; val mr = (h * 0.148f * push).toFloat()
    p.shader = RadialGradient(mx, my, mr * 2.6f,
        intArrayOf(Color.argb((70 + 60 * energy).roundToInt(), Color.red(tint), Color.green(tint), Color.blue(tint)),
            Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
    cv.drawCircle(mx, my, mr * 2.6f, p); p.shader = null
    p.shader = RadialGradient(mx - mr * 0.3f, my - mr * 0.3f, mr * 1.4f,
        intArrayOf(Color.rgb(245, 250, 255), Color.rgb(178, 205, 238)),
        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
    cv.drawCircle(mx, my, mr, p); p.shader = null
    p.color = Color.argb(36, 120, 160, 210)
    for ((dx, dy, rr) in listOf(Triple(-0.3f, -0.1f, 0.16f), Triple(0.25f, 0.3f, 0.12f), Triple(0.05f, -0.45f, 0.09f)))
        cv.drawCircle(mx + dx * mr, my + dy * mr, rr * mr, p)
    val horizon = h * 0.58f
    p.shader = LinearGradient(0f, horizon, 0f, h.toFloat(),
        intArrayOf(coverBg(Color.rgb(10, 26, 58)), coverBg(Color.rgb(3, 7, 18))), null, Shader.TileMode.CLAMP)
    cv.drawRect(0f, horizon, w.toFloat(), h.toFloat(), p); p.shader = null
    for (i in 0 until 26) {
        val yy = horizon + (h - horizon) * i / 26f
        val ww = mr * (0.5f + i * 0.05f) * (0.7f + 0.3f * sin(time * (1 + energy * 2) + i * 1.3).toFloat())
        p.color = Color.argb((70 * (1 - i / 26f) * (0.5 + energy)).roundToInt(), 170, 205, 245)
        cv.drawRoundRect(RectF(mx - ww / 2, yy, mx + ww / 2, yy + 2.2f * u), 2f * u, 2f * u, p)
    }
    val boatX = w * (0.42f + 0.05f * sin(time * 0.07).toFloat())
    val boatY = h * 0.745f + sin(time * (0.5 + energy * 0.7)).toFloat() * 5f * u
    p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * u
    for (k in 0 until 4) {
        val ph = ((time * (0.10 + energy * 0.16) + k * 0.25) % 1.0)
        val rw = ((30 + ph * (160 + 220 * energy)) * u).toFloat(); val rh = rw * 0.16f
        p.color = Color.argb((110 * (1 - ph)).roundToInt(), 140, 190, 240)
        cv.drawOval(RectF(boatX - rw, boatY + 14f * u - rh, boatX + rw, boatY + 14f * u + rh), p)
    }
    p.style = Paint.Style.FILL
    val bs = 46f * u * (1f + 0.1f * energy.toFloat())
    val boat = Path().apply {
        moveTo(boatX - bs, boatY); lineTo(boatX + bs, boatY)
        lineTo(boatX + bs * 0.45f, boatY + bs * 0.34f); lineTo(boatX - bs * 0.45f, boatY + bs * 0.34f); close() }
    p.color = Color.argb(235, 232, 242, 255); cv.drawPath(boat, p)
    val sail = Path().apply {
        moveTo(boatX, boatY - bs * 0.95f); lineTo(boatX + bs * 0.55f, boatY)
        lineTo(boatX - bs * 0.1f, boatY); close() }
    p.color = Color.argb(210, 205, 228, 252); cv.drawPath(sail, p)
    val sail2 = Path().apply {
        moveTo(boatX - bs * 0.08f, boatY - bs * 0.7f); lineTo(boatX - bs * 0.55f, boatY)
        lineTo(boatX - bs * 0.08f, boatY); close() }
    p.color = Color.argb(170, 180, 212, 242); cv.drawPath(sail2, p)
    for (k in 0 until 3) {
        val fy = h * (0.52f + k * 0.09f) + sin(time * 0.05 + k * 2.1).toFloat() * 8f * u
        val fx = w * (0.3f + 0.25f * k) + sin(time * (0.02 + energy * 0.03) + k).toFloat() * w * 0.05f
        p.shader = RadialGradient(fx, fy, w * 0.34f,
            intArrayOf(Color.argb(26, 150, 190, 235), Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        cv.drawOval(RectF(fx - w * 0.34f, fy - h * 0.07f, fx + w * 0.34f, fy + h * 0.07f), p)
        p.shader = null
    }
    var seed2 = 987654
    fun rnd2(): Double { seed2 = (seed2 * 1103515245 + 12345) and 0x7fffffff; return seed2 / 2147483647.0 }
    for (i in 0 until 90) {
        val x = rnd2() * w; val y = horizon + rnd2() * (h - horizon) * 0.8
        val tw = abs(sin(time * (0.8 + energy * 1.6) + i * 2.3))
        p.color = Color.argb((90 * tw).roundToInt(), 170, 210, 250)
        val len = ((4 + rnd2() * 14) * u).toFloat()
        cv.drawRoundRect(RectF((x - len / 2).toFloat(), y.toFloat(), (x + len / 2).toFloat(),
            y.toFloat() + 1.4f * u), 2f * u, 2f * u, p)
    }
    when (scene) {
        1 -> {
            p.shader = RadialGradient(w * 0.5f, h * 0.42f, w * 0.5f,
                intArrayOf(Color.argb(60, 255, 120, 170), Color.TRANSPARENT),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
            p.color = Color.argb(200, 10, 24, 20)
            for (k in 0 until 3) {
                val tw2 = w * (0.10f + k * 0.045f); val ty = h * (0.30f + k * 0.13f)
                val tri = Path().apply {
                    moveTo(w * 0.16f, ty - h * 0.16f); lineTo(w * 0.16f + tw2, ty + h * 0.10f)
                    lineTo(w * 0.16f - tw2, ty + h * 0.10f); close() }
                cv.drawPath(tri, p)
            }
            p.color = Color.argb(200, 255, 190, 215)
            for (i in 0 until 26) {
                val a = i * 2.4 + time * 0.2
                cv.drawCircle(w * 0.16f + cos(a).toFloat() * w * 0.07f,
                    h * (0.30f + (i % 8) * 0.045f), 3f * u, p)
            }
        }
        2 -> {
            p.color = Color.argb(220, 20, 16, 8); cv.drawCircle(mx, my, mr * 1.12f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.4f * u
            p.color = Color.argb(230, 235, 195, 110)
            for (rr in listOf(1.12f, 0.88f, 0.64f, 0.4f)) cv.drawCircle(mx, my, mr * rr, p)
            p.style = Paint.Style.FILL; cv.drawCircle(mx, my, 5f * u, p)
        }
        3 -> {
            if (energy > 0.62) {
                p.color = Color.argb((40 + 60 * energy).roundToInt(), 0, 60, 66)
                cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                if (sin(time * 9.0) > 0.86) {
                    p.color = Color.argb(46, 255, 40, 180)
                    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                }
            } else {
                p.color = Color.argb(52, 210, 214, 220)
                cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * u
                p.color = Color.argb(70, 30, 34, 44)
                for (i in 0 until 12) {
                    val y = h * (0.12f + i * 0.06f) + sin(time * 0.3 + i).toFloat() * 6f * u
                    cv.drawLine(w * 0.06f, y, w * 0.94f, y + sin(i * 1.7).toFloat() * 18f * u, p)
                }
                p.style = Paint.Style.FILL
            }
        }
    }
    p.shader = RadialGradient(w / 2f, h / 2f, max(w, h) * 0.72f,
        intArrayOf(Color.TRANSPARENT, Color.argb(120, 0, 2, 10)),
        floatArrayOf(0.62f, 1f), Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
}

/** 深蓝夜幕 (34) helpers: navy radial bg, glowing rotating disc, spaced micro-type. */
private fun drawNightBg(cv: Canvas, w: Int, h: Int, time: Double) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
        intArrayOf(coverBg(Color.rgb(7, 11, 24)), coverBg(Color.rgb(10, 18, 38)), coverBg(Color.rgb(4, 6, 14))),
        floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    val breathe = 0.85 + 0.15 * sin(time * 0.35)
    p.shader = RadialGradient(w * 0.78f, h * 0.42f, max(w, h) * 0.52f,
        intArrayOf(rgba(coverGlow(Color.rgb(46,92,180)), 52*breathe/255.0), Color.TRANSPARENT),
        null, Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    p.shader = RadialGradient(w * 0.22f, h * 0.62f, max(w, h) * 0.46f,
        intArrayOf(rgba(coverGlow(Color.rgb(30,58,120)), 30/255.0), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    p.shader = null
}
private fun drawNightDisc(cv: Canvas, cx: Float, cy: Float, vr: Float, time: Double, u: Float, song: Song) {
    if (suppressHeroes) return
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    // soft blue halo, layered radial falloff
    for ((rr, a) in listOf(1.34f to 26, 1.22f to 40, 1.12f to 58)) {
        p.shader = RadialGradient(cx, cy, vr * rr,
            intArrayOf(rgba(coverGlow(Color.rgb(64,120,210)), a/255.0), Color.TRANSPARENT),
            floatArrayOf(0.72f, 1f), Shader.TileMode.CLAMP)
        cv.drawCircle(cx, cy, vr * rr, p)
    }
    p.shader = null
    p.color = coverBg(Color.rgb(8, 14, 30)); cv.drawCircle(cx, cy, vr * 1.045f, p)
    cv.save()
    val clip = Path(); clip.addCircle(cx, cy, vr, Path.Direction.CW); cv.clipPath(clip)
    cv.rotate((time * 6.0 % 360.0).toFloat(), cx, cy) // slow spin, 60s/rev
    if (song.cover != null) drawBitmapCover(cv, song.cover!!,
        RectF(cx - vr * 1.02f, cy - vr * 1.02f, cx + vr * 1.02f, cy + vr * 1.02f),
        Paint(Paint.FILTER_BITMAP_FLAG))
    else {
        p.shader = LinearGradient(cx - vr, cy - vr, cx + vr, cy + vr,
            Color.rgb(24, 48, 96), Color.rgb(8, 16, 40), Shader.TileMode.CLAMP)
        cv.drawRect(cx - vr, cy - vr, cx + vr, cy + vr, p); p.shader = null
    }
    cv.restore()
    // navy grade so any cover sits in the night palette + inner shading
    p.shader = RadialGradient(cx, cy, vr,
        intArrayOf(Color.argb(18, 10, 24, 64), Color.argb(96, 4, 8, 24)),
        floatArrayOf(0.55f, 1f), Shader.TileMode.CLAMP)
    cv.drawCircle(cx, cy, vr, p); p.shader = null
    p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * u
    p.color = Color.argb(120, 140, 180, 240); cv.drawCircle(cx, cy, vr, p)
    p.style = Paint.Style.FILL
    p.color = Color.argb(200, 220, 235, 255); cv.drawCircle(cx, cy, 3.2f * u, p)
}
/** Letter-spaced micro label (screenshot's tiny tracked-out type). */
private fun nightLabel(cv: Canvas, text: String, x: Float, y: Float, u: Float,
                       maxW: Float, align: Paint.Align, alpha: Int = 190) {
    if (text.isBlank()) return
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.setFont(false, 500, 17f * u); p.letterSpacing = 0.32f; p.textAlign = align
    p.color = Color.argb(alpha, 168, 196, 235)
    cv.drawTextMid(ellipsize(p, text, maxW), x, y, p)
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
    premiumBgActive = false // per-frame state; never leak across frames/templates
    suppressTemplateBg = false
    setCoverPalette(song, st)
    if (st.aspect == 3) {
        // Safe preset: whole composition inset clear of right rail + bottom
        // caption area. Default aspect is untouched; only this preset insets.
        val (accent, accent2) = accents(song.cover)
        cv.drawColor(coverBg(Color.rgb(11, 12, 15)))
        cv.drawBitmap(buildBgComposite(w, h, st, song, accent, accent2), null, fullRect(w, h), filterPaint)
        // Reused scratch (was a fresh full-frame alloc every frame).
        var inner = aspectInnerBmp
        if (inner == null || inner.width != w || inner.height != h) {
            inner = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); aspectInnerBmp = inner
        }
        drawFrame(Canvas(inner), w, h, song, time, st.copy(aspect = 1, vertical = true), spectrum, 1f)
        val dst = RectF(w * 0.03f, h * 0.09f, w * 0.79f, h * 0.68f)
        val path = Path().apply { addRoundRect(dst, w * 0.045f, w * 0.045f, Path.Direction.CW) }
        cv.save(); cv.clipPath(path)
        cv.drawBitmap(inner, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        cv.restore()
        if (fadeAlpha < 1f) cv.drawColor(Color.argb(((1 - fadeAlpha) * 255).roundToInt(), 0, 0, 0))
        return
    }
    frameW = w; frameH = h
    val portrait = h > w
    val stacked = h >= w
    val u = min(w, h) / 720f
    val wall = time * 1000.0
    val (accent, accent2) = accents(song.cover)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)

    /* Intro = independent frame segment prepended to the song timeline:
       video time [0, introDur) is intro only — song clock frozen at 0,
       no spectrum, audio silent (export/preview delay playback by the
       same introDur). Song time = video time - introDur afterwards.
       Background phase runs on video time throughout, never jumps. */
    val introDur = introDurationSec(song, st)
    if (introDur > 0 && st.introAudio) {
        // 片头带音频: song clock runs from t=0 under the intro overlay;
        // exit glide lands on the live main frame (not frozen at 0).
        if (time < introDur) {
            bgPhaseOverride = time
            val exitDur = introExitDurSec(song, st)
            if (time > introDur - exitDur) {
                drawMainBackground(cv, w, h, song, time, st, spectrum, accent, accent2, u)
                val q = ((time - (introDur - exitDur)) / exitDur).coerceIn(0.0, 1.0)
                val mainAlpha = (255 * smootherStep(stage(q, 0.38, 0.94))).roundToInt().coerceIn(0, 255)
                if (mainAlpha > 0) {
                    val saved = cv.saveLayerAlpha(null, mainAlpha)
                    suppressHeroes = true
                    drawFrame(cv, w, h, song, time, st.copy(showIntroCard = false), spectrum, 1f)
                    suppressHeroes = false
                    cv.restoreToCount(saved)
                }
            } else
                drawMainBackground(cv, w, h, song, time, st, spectrum, accent, accent2, u)
            drawIntroCardOverlay(cv, w, h, song, time, st, spectrum, accent, accent2, u)
            bgPhaseOverride = null
            if (fadeAlpha < 1f) cv.drawColor(Color.argb(((1 - fadeAlpha) * 255).roundToInt(), 0, 0, 0))
            return
        }
        drawFrame(cv, w, h, song, time, st.copy(showIntroCard = false), spectrum, fadeAlpha)
        return
    }
    if (introDur > 0) {
        if (time < introDur) {
            bgPhaseOverride = time
            // Underneath: main background before the crossfade window,
            // main frame frozen at song time 0 during it (not advancing).
            val exitDur = introExitDurSec(song, st)
            if (time > introDur - exitDur) {
                // Background first (opaque, same phase), then the frozen
                // main frame fading in over the late exit stage only —
                // lyrics never sit translucent under the travelling
                // cover/title. Alpha reaches 1 before the intro heroes
                // finish their crossfade at the same position.
                drawMainBackground(cv, w, h, song, 0.0, st, null, accent, accent2, u)
                val q = ((time - (introDur - exitDur)) / exitDur).coerceIn(0.0, 1.0)
                val mainAlpha = (255 * smootherStep(stage(q, 0.38, 0.94))).roundToInt().coerceIn(0, 255)
                if (mainAlpha > 0) {
                    // Only ONE hero set during the glide: the travelling
                    // intro cover/title. The main frame underneath fades
                    // in lyrics/sub/spectrum only — its own cover/title
                    // are suppressed, else both sets paint offset from
                    // each other (双层封面/双层歌名).
                    val saved = cv.saveLayerAlpha(null, mainAlpha)
                    suppressHeroes = true
                    drawFrame(cv, w, h, song, 0.0, st.copy(showIntroCard = false), null, 1f)
                    suppressHeroes = false
                    cv.restoreToCount(saved)
                }
            } else
                drawMainBackground(cv, w, h, song, 0.0, st, null, accent, accent2, u)
            drawIntroCardOverlay(cv, w, h, song, time, st, null, accent, accent2, u)
            bgPhaseOverride = null
            if (fadeAlpha < 1f) cv.drawColor(Color.argb(((1 - fadeAlpha) * 255).roundToInt(), 0, 0, 0))
            return
        }
        bgPhaseOverride = time
        drawFrame(cv, w, h, song, time - introDur, st.copy(showIntroCard = false), spectrum, fadeAlpha)
        bgPhaseOverride = null
        return
    }
    if (st.template == 34 || st.template == 35 || st.template == 36) {
        drawMainBackground(cv, w, h, song, time, st, spectrum, accent, accent2, u)
        currentFontFamily = st.fontFamily
        suppressTemplateBg = true
        drawTemplate(cv, w, h, song, time, st, spectrum, accent, accent2, u)
        suppressTemplateBg = false
        premiumBgActive = false
        if (fadeAlpha < 1f) cv.drawColor(Color.argb(((1 - fadeAlpha) * 255).roundToInt(), 0, 0, 0))
        return
    }
    drawMainBackground(cv, w, h, song, time, st, spectrum, accent, accent2, u)
    currentFontFamily = st.fontFamily
    if (st.template != 0) {
        suppressTemplateBg = true
        drawTemplate(cv, w, h, song, time, st, spectrum, accent, accent2, u)
        suppressTemplateBg = false
        if (st.grain) {
            val rnd = java.util.Random((time * 24).toLong())
            val pp = Paint(); pp.alpha = 13
            val shader = BitmapShader(noise(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            val m = Matrix(); m.setTranslate(-rnd.nextInt(90).toFloat(), -rnd.nextInt(90).toFloat())
            shader.setLocalMatrix(m); pp.shader = shader
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), pp)
        }
        premiumBgActive = false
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
        if (st.template == 35 || st.template == 36) { p.textAlign = Paint.Align.CENTER; p.color = Color.argb(120, 255, 255, 255)
            cv.drawTextMid(st.watermark, w / 2f, pad + 10f * u, p) }
        else if (portrait) cv.drawTextMid(st.watermark, w - pad, h * 0.755f, p)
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
            if (st.showSpectrum) drawRingSpectrum(cv, w / 2f, vy, vr, time, u, accent, accent2, spectrum, st.spectrumStyle)
            titleCX = w / 2f; titleY = vy + vr + 104f * u
            lyricCX = w / 2f; lyricW = w * 0.72f
        }
        st.layout == 2 -> {
            val vr = min(w, h) * 0.19f; val vy = h * 0.26f // shrunk so title+lyrics fit above time row
            drawVinyl(cv, w / 2f, vy, vr, time, u, song, st, accent, accent2)
            if (st.showSpectrum) drawRingSpectrum(cv, w / 2f, vy, vr, time, u, accent, accent2, spectrum, st.spectrumStyle)
            titleCX = w / 2f; titleY = vy + vr + 104f * u
            lyricCX = w / 2f; lyricW = w - pad * 2.4f
        }
        stacked -> {
            if (st.layout == 1) {
                val vr = min(w * 0.26f, h * 0.17f)
                val vy = contentTop + vr + 68f * u
                drawVinyl(cv, w / 2f, vy, vr, time, u, song, st, accent, accent2)
                if (st.showSpectrum) drawRingSpectrum(cv, w / 2f, vy, vr, time, u, accent, accent2, spectrum, st.spectrumStyle)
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
                if (st.showSpectrum) drawRingSpectrum(cv, vx, vy, vr, time, u, accent, accent2, spectrum, st.spectrumStyle)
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

    if (st.showSpectrum && st.layout == 0 && !portrait &&
        !(isIntro(song, time) && st.showIntroDots))
        drawBottomSpectrum(cv, w, h, time, u, pad, accent, accent2, spectrum, st.spectrumStyle)
    drawIntroDots(cv, w, h, song, time, st, accent, u)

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
    val idx = cueAt(song, t)
    // Pure function of t (see lyricScrollPos): preview, legacy export and
    // interleaved segmented export all glide identically; no global state.
    val lyricAnim = lyricScrollPos(song, idx, t)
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
        // MeloX-style lyric focus: current line swells gently and stays
        // fully bright from the first syllable (no dim-then-bright flash);
        // neighbours fall off on a smootherstep curve.
        val focus = TransitionSpec.focus(dist.toFloat())
        val scale = ((1 - 0.16 * min(ad, 2.0)) * (1 + 0.045 * focus)).toFloat()
        var alpha = max(0.14, 1 - 0.40 * ad)
        if (k == idx || (idx < 0 && k == 0)) alpha = max(alpha, 0.94)
        val fadeZone = 54f * u
        if (y < topBound + fadeZone) alpha *= max(0f, (y - topBound) / fadeZone).toDouble()
        if (y > bottomBound - fadeZone) alpha *= max(0f, (bottomBound - y) / fadeZone).toDouble()
        if (alpha <= 0.01) continue
        val isCur = k == idx || (idx < 0 && k == 0)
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
            // Software shadow blur is a top per-frame cost: current line
            // keeps it, dim neighbours (alpha<=0.6) skip it invisibly.
            if (isCur) p.setShadowLayer(15f * u, 0f, 2f * u, Color.argb(184, 0, 0, 0))
            else p.clearShadowLayer()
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
                    // Soft leading edge: a brighter narrow band rides the
                    // karaoke fill front so逐字点亮 reads as light sweeping.
                    if (lineFill < widths[li] - 2f * u) {
                        cv.save()
                        val ex = x0 + lineFill
                        cv.clipRect(RectF(ex - 14f * u, ly - lay.mainLH / 2, ex + 3f * u, ly + lay.mainLH / 2))
                        p.setShadowLayer(20f * u, 0f, 0f, rgba(accent, 0.8))
                        p.color = Color.argb((alpha * 255).roundToInt(), 255, 255, 255)
                        cv.drawTextMid(line, 0f, ly, p)
                        cv.restore()
                    }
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
        // Interlude dots: long gap before the next line -> three dots
        // brighten in sequence above the current line (breathing, calm).
        if (isCur && k + 1 < song.cues.size) {
            val gapStart = song.cues[k].t; val gapEnd = song.cues[k + 1].t
            val remain = gapEnd - t
            if (gapEnd - gapStart > 9 && remain > 3.2 && t - gapStart > 2.5) {
                val phase = ((t - gapStart) % 1.8) / 1.8
                for (di in 0..2) {
                    val lit = TransitionSpec.focus(((phase * 3 - di) % 3).toFloat())
                        .coerceIn(0f, 1f)
                    val da = (0.22 + 0.78 * max(0f, 1f - abs(phase.toFloat() * 3 - di - 0.5f))).toFloat()
                    p.color = Color.argb((alpha * da * 255).roundToInt(), 255, 255, 255)
                    val dx = (di - 1) * 26f * u
                    val ddx = when { alignLeft -> dx + 26f * u; alignRight -> dx - 26f * u; else -> dx }
                    cv.drawCircle(ddx, top - 24f * u, (4.2f + 1.6f * lit) * u, p)
                }
            }
        }
        p.clearShadowLayer()
        cv.restore()
    }
    cv.restore() // lyric column clip
}

private var coverCardKey by renderTl { "" }
private var coverCardBmp: Bitmap? by renderTl { null }
private fun drawCoverCard(cv: Canvas, cx: Float, cy: Float, size: Float, u: Float,
                          song: Song, accent: Int, accent2: Int) {
    if (suppressHeroes) return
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
    if (suppressHeroes) return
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
    // tonearm element removed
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

/**
 * Ring spectrum, 8 styles (Style.spectrumStyle). Hard bound for every style:
 * nothing paints inside r+10u (cover/vinyl edge) or outside r+68u (the ring
 * allowance every layout reserves), so no style can touch cover/title/lyrics.
 */
private fun drawRingSpectrum(cv: Canvas, cx: Float, cy: Float, r: Float, t: Double, u: Float,
                             accent: Int, accent2: Int, spectrum: FloatArray?, style: Int) {
    if (suppressHeroes) return
    val n = 72; val bars = spectrumBars(n, t, spectrum)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun ang(i: Int) = i.toFloat() / n * 2 * PI.toFloat() - (PI / 2).toFloat()
    fun pt(a: Float, rad: Float) = (cx + cos(a) * rad) to (cy + sin(a) * rad)
    fun barColor(i: Int) = if (i % 6 == 0) rgba(accent, 0.85) else Color.argb(140, 255, 255, 255)
    when (style.coerceIn(0, 7)) {
        1 -> { // 镜像柱: bars mirrored around the mid radius r+39u
            p.strokeCap = Paint.Cap.ROUND; p.style = Paint.Style.STROKE; p.strokeWidth = 3.2f * u
            for (i in 0 until n) {
                val half = (3f + bars[i] * 24.4f) * u // +cap 1.6u => outer <= r+68u
                val a = ang(i); val (x1, y1) = pt(a, r + 39f * u - half); val (x2, y2) = pt(a, r + 39f * u + half)
                p.color = barColor(i); cv.drawLine(x1, y1, x2, y2, p)
            }
        }
        2, 5 -> { // 波形线 / 霓虹线: closed waveform ring (neon = layered glow strokes)
            val neon = style == 5
            val base = r + (if (neon) 17f else 14f) * u
            val amp = (if (neon) 42f else 50f) * u
            val path = Path()
            for (i in 0..n) {
                val a = ang(i % n); val (x, y) = pt(a, base + bars[i % n] * amp)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            if (neon) {
                p.strokeWidth = 8f * u; p.color = rgba(accent, 0.26); cv.drawPath(path, p)
                p.strokeWidth = 4f * u; p.color = rgba(accent, 0.72); cv.drawPath(path, p)
                p.strokeWidth = 1.8f * u; p.color = mixWhite(accent, 0.55); cv.drawPath(path, p)
            } else {
                p.strokeWidth = 2.6f * u; p.color = rgba(accent, 0.9); cv.drawPath(path, p)
                p.strokeWidth = 1.1f * u; p.color = Color.argb(190, 255, 255, 255); cv.drawPath(path, p)
            }
            p.style = Paint.Style.FILL
        }
        3 -> { // 圆点: one dot per angle, radius rides the amplitude
            p.style = Paint.Style.FILL
            for (i in 0 until n) {
                val (x, y) = pt(ang(i), r + 15f * u + bars[i] * 46f * u)
                p.color = if (i % 6 == 0) rgba(accent, 0.92) else Color.argb(165, 255, 255, 255)
                cv.drawCircle(x, y, (2f + bars[i] * 3f) * u, p) // outer <= r+66u
            }
        }
        4 -> { // 阶梯块: 5 radial segments per bar, lit by level (butt caps stay in bound)
            p.strokeCap = Paint.Cap.BUTT; p.style = Paint.Style.STROKE; p.strokeWidth = 3.2f * u
            val segLen = 10f * u; val gap = 2f * u
            for (i in 0 until n) {
                val lit = ceil(bars[i] * 5).toInt().coerceIn(1, 5); val a = ang(i)
                for (k in 0 until lit) {
                    val r1 = r + 10f * u + k * (segLen + gap)
                    val (x1, y1) = pt(a, r1); val (x2, y2) = pt(a, r1 + segLen)
                    p.color = if (k == lit - 1) rgba(accent, 0.92)
                        else Color.argb(70 + k * 32, 255, 255, 255)
                    cv.drawLine(x1, y1, x2, y2, p)
                }
            }
        }
        6 -> { // 双色渐变柱: classic geometry, accent2 at root -> accent at tip
            p.strokeCap = Paint.Cap.ROUND; p.style = Paint.Style.STROKE; p.strokeWidth = 3.2f * u
            for (i in 0 until n) {
                val a = ang(i); val len = (6 + bars[i] * 52) * u
                val (x1, y1) = pt(a, r + 10f * u); val (x2, y2) = pt(a, r + 10f * u + len)
                p.shader = LinearGradient(x1, y1, x2, y2, rgba(accent2, 0.85), rgba(accent, 0.95),
                    Shader.TileMode.CLAMP)
                cv.drawLine(x1, y1, x2, y2, p)
            }
            p.shader = null
        }
        7 -> { // 环形波点: dotted radial trails (main dot + fading inner echoes)
            p.style = Paint.Style.FILL
            for (i in 0 until n) {
                val a = ang(i)
                val mainR = r + 16f * u + bars[i] * 44f * u
                val mainDot = (2.4f + bars[i] * 2.6f) * u // outer <= r+65u
                for (k in 0..2) {
                    val rad = mainR - k * 10f * u; val dot = mainDot * (1f - k * 0.26f)
                    if (rad - dot < r + 11f * u) continue
                    val (x, y) = pt(a, rad)
                    p.color = mixColor(accent, accent2, i.toDouble() / n, 0.92 - k * 0.3)
                    cv.drawCircle(x, y, dot, p)
                }
            }
        }
        else -> { // 0 经典柱 (unchanged original)
            p.strokeCap = Paint.Cap.ROUND; p.style = Paint.Style.STROKE; p.strokeWidth = 3.2f * u
            for (i in 0 until n) {
                val a = ang(i); val len = (6 + bars[i] * 52) * u
                p.color = barColor(i)
                cv.drawLine(cx + cos(a) * (r + 10f * u), cy + sin(a) * (r + 10f * u),
                    cx + cos(a) * (r + 10f * u + len), cy + sin(a) * (r + 10f * u + len), p)
            }
        }
    }
}
/**
 * Bottom spectrum, 8 styles. Hard bound for every style: x in [pad, w-pad],
 * y in [baseY-maxH, baseY] (baseY = h-46u, maxH = 36u) — the exact strip the
 * classic bars used, clear of lyrics (<= h-70u landscape / 0.72h portrait),
 * watermark, time row (h-30u) and progress (h-4u).
 */
private fun drawBottomSpectrum(cv: Canvas, w: Int, h: Int, t: Double, u: Float, pad: Float,
                               accent: Int, accent2: Int, spectrum: FloatArray?, style: Int) {
    val n = 56; val bars = spectrumBars(n, t, spectrum)
    val bw = (w - pad * 2) / n; val baseY = h - 46f * u; val maxH = 36f * u
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun cxOf(i: Int) = pad + (i + 0.5f) * bw
    fun barColor(i: Int) = if (i % 7 == 0) rgba(accent, 0.9) else Color.argb(128, 255, 255, 255)
    when (style.coerceIn(0, 7)) {
        1 -> { // 镜像柱: symmetric around the strip center line
            val midY = baseY - maxH / 2
            for (i in 0 until n) {
                val bh = max(3f * u, bars[i] * maxH)
                p.color = barColor(i)
                val x = pad + i * bw + bw * 0.22f
                cv.drawRoundRect(RectF(x, midY - bh / 2, x + bw * 0.56f, midY + bh / 2), 2f * u, 2f * u, p)
            }
        }
        2, 5 -> { // 波形线 / 霓虹线
            val neon = style == 5
            val inset = if (neon) 5f * u else 2f * u
            val path = Path()
            for (i in 0 until n) {
                val x = cxOf(i); val y = baseY - inset - bars[i] * (maxH - inset * 2)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            if (neon) {
                p.strokeWidth = 8f * u; p.color = rgba(accent, 0.26); cv.drawPath(path, p)
                p.strokeWidth = 4f * u; p.color = rgba(accent, 0.75); cv.drawPath(path, p)
                p.strokeWidth = 1.8f * u; p.color = mixWhite(accent, 0.55); cv.drawPath(path, p)
            } else {
                val fill = Path(path).apply {
                    lineTo(cxOf(n - 1), baseY); lineTo(cxOf(0), baseY); close()
                }
                p.style = Paint.Style.FILL; p.color = rgba(accent, 0.16); cv.drawPath(fill, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2.6f * u; p.color = rgba(accent, 0.92); cv.drawPath(path, p)
                p.strokeWidth = 1.1f * u; p.color = Color.argb(190, 255, 255, 255); cv.drawPath(path, p)
            }
            p.style = Paint.Style.FILL
        }
        3 -> { // 圆点
            for (i in 0 until n) {
                val rDot = (2.2f + bars[i] * 2.6f) * u
                val y = baseY - rDot - bars[i] * (maxH - rDot * 2)
                p.color = if (i % 7 == 0) rgba(accent, 0.92) else Color.argb(165, 255, 255, 255)
                cv.drawCircle(cxOf(i), y, rDot, p)
            }
        }
        4 -> { // 阶梯块: 6 stacked blocks per column, lit by level
            val seg = 6; val gap = 1.6f * u; val bh = (maxH - (seg - 1) * gap) / seg
            for (i in 0 until n) {
                val lit = ceil(bars[i] * seg).toInt().coerceIn(1, seg)
                val x = pad + i * bw + bw * 0.22f
                for (k in 0 until lit) {
                    val yBot = baseY - k * (bh + gap)
                    p.color = if (k == lit - 1) rgba(accent, 0.92)
                        else Color.argb(64 + k * 30, 255, 255, 255)
                    cv.drawRoundRect(RectF(x, yBot - bh, x + bw * 0.56f, yBot), 1.5f * u, 1.5f * u, p)
                }
            }
        }
        6 -> { // 双色渐变柱: accent tip -> accent2 root, per bar
            for (i in 0 until n) {
                val bh = max(3f * u, bars[i] * maxH)
                val x = pad + i * bw + bw * 0.22f
                p.shader = LinearGradient(x, baseY - bh, x, baseY, rgba(accent, 0.95),
                    rgba(accent2, 0.9), Shader.TileMode.CLAMP)
                cv.drawRoundRect(RectF(x, baseY - bh, x + bw * 0.56f, baseY), 2f * u, 2f * u, p)
            }
            p.shader = null
        }
        7 -> { // 环形波点 (bottom): dots riding a shallow arc, accent->accent2 across
            val guide = Path()
            val pts = (0 until n).map { i ->
                val rDot = (2f + bars[i] * 2.4f) * u
                val v = (sin(PI * i / (n - 1)) * 0.45 + bars[i] * 0.55).coerceIn(0.0, 1.0).toFloat()
                val y = baseY - 1f * u - rDot - v * (maxH - rDot * 2 - 2f * u)
                Triple(cxOf(i), y, rDot)
            }
            pts.forEachIndexed { i, (x, y, _) -> if (i == 0) guide.moveTo(x, y) else guide.lineTo(x, y) }
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            p.strokeWidth = 1.4f * u; p.color = Color.argb(70, 255, 255, 255); cv.drawPath(guide, p)
            p.style = Paint.Style.FILL
            pts.forEachIndexed { i, (x, y, rDot) ->
                p.color = mixColor(accent, accent2, i.toDouble() / (n - 1), 0.92)
                cv.drawCircle(x, y, rDot, p)
            }
        }
        else -> { // 0 经典柱 (unchanged original)
            for (i in 0 until n) {
                val bh = max(3f * u, bars[i] * maxH)
                p.color = barColor(i)
                val x = pad + i * bw + bw * 0.22f
                cv.drawRoundRect(RectF(x, baseY - bh, x + bw * 0.56f, baseY), 2f * u, 2f * u, p)
            }
        }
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
    setCoverPalette(song, st)
    frameW = w; frameH = h
    currentFontFamily = st.fontFamily
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val g = Canvas(bmp)
    val (accent, accent2) = accents(song.cover)
    val useAi = st.aiBg != null
    val brand = if (useAi) Color.rgb(225, 29, 72) else accent
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    g.drawColor(coverBg(Color.rgb(11, 12, 15)))
    if (useAi) {
        val ab = st.aiBg!!
        drawBitmapCover(g, ab, fullRect(w, h), Paint(Paint.FILTER_BITMAP_FLAG))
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
        drawBitmapCover(bgx, small, fullRect(w, h), Paint(Paint.FILTER_BITMAP_FLAG))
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
