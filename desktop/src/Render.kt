package com.hands.db.desktop

import java.awt.*
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.awt.font.TextLayout
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import kotlin.math.*

/**
 * Desktop AWT renderer — faithful port of the Android native Render.kt
 * (same layout numbers, accent extraction, melted background, balanced
 * wrap, scrolling karaoke lyrics, spectrum shape, grain, cover variants).
 * Templates 0-25 + 26 AI MV real-footage montage + 27-32 originals
 * （波形舞台/圆点星云/镜像剧场/极光幕/拍立得/电台调频）. Flat premium: sharp
 * foreground cover (no gloss), blurred melted background only, every
 * transition eased (nonlinear) from the time parameter.
 *
 * Desktop adaptations: Canvas/Paint -> Graphics2D, Bitmap -> BufferedImage,
 * Android font families -> system families per language id, shadow layers
 * -> offset/glow text passes, spectrum envelope windowed like Android's
 * spectrumAt(). `aspect`/`vertical` only choose the frame size in Main;
 * the renderer keys portrait/landscape off w/h exactly like Android.
 */
data class DStyle(
    var template: Int = 0,
    var layout: Int = 0, // classic only: 0 cover, 1 vinyl, 2 center
    var aspect: Int = 0, // 0=16:9(default) 1=9:16 2=1:1 3=safe 9:16 inset
    var vertical: Boolean = false,
    var align: Int = 0, // 0 left, 1 center, 2 right (classic landscape shift)
    var transFirst: Boolean = false,
    var blur: Float = 55f,
    var darken: Float = 0.45f,
    var fontScale: Float = 1f,
    var showTrans: Boolean = true,
    var karaoke: Boolean = true,
    var showSpectrum: Boolean = true,
    var spectrumStyle: Int = 0, // 0经典柱 1镜像柱 2波形线 3圆点 4阶梯块 5霓虹线 6双色渐变柱 7环形波点
    var showTonearm: Boolean = false,
    var liquefy: Boolean = false,
    var grain: Boolean = false,
    var watermark: String = "@hANDs_dB",
    var hook: String = "",
    var fontFamily: Int = 0, // 0-5 中文, 10-15 English, 20-23 日本語, 30-33 한국어
    var coverLayout: Int = 0,
    var aiBg: BufferedImage? = null,
    var footageImages: List<BufferedImage> = emptyList(),
    var footageCredits: List<String> = emptyList(),
    var footageStyle: String = "",
    var showIntroCard: Boolean = false, var introCardSec: Float = 3f,
    var animEffect: Int = 0, // animation library pick: 0 auto 1 single 2 grid 3 stack
    var footageTransition: Int = 0, // AI MV: 0自动轮换 1淡入淡出 2缩放 3平移 4滑动 5模糊
    var footageSingle: Boolean = false, // AI MV single-image mode
    var showIntroDots: Boolean = true, // 片头倒数点 (first lyric held during intro)
    var footageFrames: List<List<BufferedImage>> = emptyList(), // per-line video/gif frames (loop)
    var footageFrameMs: Int = 167,
    // custom template editor (template 33): normalized block centers
    var customCoverX: Float = 0.27f, var customCoverY: Float = 0.50f,
    var customTitleX: Float = 0.68f, var customTitleY: Float = 0.28f,
    var customLyricX: Float = 0.68f, var customLyricY: Float = 0.62f,
    var customCoverScale: Float = 1f
)

/* ---------------- color helpers (Android rgba/mixWhite/brighten) ---------------- */
private fun rgba(c: Color, a: Double) =
    Color(c.red, c.green, c.blue, (a * 255).roundToInt().coerceIn(0, 255))
private fun mixWhite(c: Color, f: Double) = Color(
    (c.red + (255 - c.red) * f).roundToInt(),
    (c.green + (255 - c.green) * f).roundToInt(),
    (c.blue + (255 - c.blue) * f).roundToInt())
private fun brighten(c: Color): Color {
    val mx = max(c.red, max(c.green, c.blue))
    if (mx >= 170) return c
    val f = 170.0 / max(1, mx)
    return Color(min(255, (c.red * f).roundToInt()),
        min(255, (c.green * f).roundToInt()), min(255, (c.blue * f).roundToInt()))
}
private fun argb(a: Int, r: Int, g: Int, b: Int) = Color(r, g, b, a.coerceIn(0, 255))

/* ---- accent extraction (same buckets/scoring as Android/HTML extractAccent) ---- */
private var accentCacheKey = 0
private var accentCache = Color(225, 29, 72)
private var accent2Cache = Color(79, 70, 229)
private fun accents(cover: BufferedImage?): Pair<Color, Color> {
    if (cover == null) return Color(225, 29, 72) to Color(79, 70, 229)
    val key = System.identityHashCode(cover)
    if (key == accentCacheKey) return accentCache to accent2Cache
    try {
        val small = BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB)
        small.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            val side = min(cover.width, cover.height) // center-crop square, no stretch
            drawImage(cover, 0, 0, 48, 48, (cover.width - side) / 2, (cover.height - side) / 2,
                (cover.width + side) / 2, (cover.height + side) / 2, null); dispose()
        }
        data class Bucket(var n: Int = 0, var r: Int = 0, var g: Int = 0, var b: Int = 0, var sat: Double = 0.0)
        val buckets = HashMap<String, Bucket>()
        var i = 0
        while (i < 48 * 48) {
            val c = small.getRGB(i % 48, i / 48)
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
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
        var best: Color? = null; var bestScore = -1.0
        var second: Color? = null; var secondScore = -1.0
        for (bk in buckets.values) {
            val score = bk.n * (0.35 + bk.sat / bk.n)
            val col = Color(bk.r / bk.n, bk.g / bk.n, bk.b / bk.n)
            if (score > bestScore) { second = best; secondScore = bestScore; best = col; bestScore = score }
            else if (score > secondScore) { second = col; secondScore = score }
        }
        if (best != null) accentCache = brighten(best!!)
        if (second != null) accent2Cache = brighten(second!!)
        accentCacheKey = key
    } catch (e: Exception) { }
    return accentCache to accent2Cache
}

/* ---- blurred melted background, cached (Android buildBg: blur + saturate 1.5 + brightness 1.05) ---- */
/** Draw [img] into rect (x,y,w,h) cover-fit: uniform scale, center-crop, never stretched. */
private fun drawCoverFit(g: Graphics2D, img: BufferedImage, x: Float, y: Float, w: Float, h: Float) {
    val sc = max(w / img.width, h / img.height)
    val dw = img.width * sc; val dh = img.height * sc
    val clip = g.clip
    g.clip = Rectangle2D.Float(x, y, w, h)
    g.drawImage(img, (x + (w - dw) / 2).roundToInt(), (y + (h - dh) / 2).roundToInt(),
        dw.roundToInt(), dh.roundToInt(), null)
    g.clip = clip
}
/** One liquefy slice shifted by [off] px with wrap-around fill: 1:1 pixels, no horizontal stretch. */
private fun drawSliceWrap(g: Graphics2D, img: BufferedImage, off: Int, y: Int, y2: Int, w: Int) {
    val o = off.coerceIn(-(w - 1), w - 1)
    g.drawImage(img, o, y, o + w, y2, 0, y, w, y2, null)
    if (o > 0) g.drawImage(img, 0, y, o, y2, w - o, y, w, y2, null)
    if (o < 0) g.drawImage(img, o + w, y, w, y2, 0, y, -o, y2, null)
}

private var bgCacheKey = ""
private var bgCache: BufferedImage? = null
private fun buildBg(w: Int, h: Int, cover: BufferedImage?, blur: Float,
                    accent: Color, accent2: Color): BufferedImage {
    val blurQ = blur.roundToInt().coerceIn(0, 120)
    val key = "$w,$h,${cover?.let { System.identityHashCode(it) }},$blurQ,${accent.rgb}"
    bgCache?.let { if (key == bgCacheKey) return it }
    val bmp = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = bmp.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    if (cover != null) {
        // downscale-then-upscale = gaussian-ish blur; radius scales with blur like CSS filter
        val div = 2f + blurQ / 7f // continuous live blur
        val sw = max(8, (w / div).roundToInt()); val sh = max(8, (h / div).roundToInt())
        val small = BufferedImage(sw, sh, BufferedImage.TYPE_INT_RGB)
        val sg = small.createGraphics()
        sg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        val s = max(sw.toFloat() / cover.width, sh.toFloat() / cover.height) * 1.25f
        val dw = cover.width * s; val dh = cover.height * s
        sg.drawImage(cover, ((sw - dw) / 2).roundToInt(), ((sh - dh) / 2).roundToInt(),
            dw.roundToInt(), dh.roundToInt(), null)
        sg.dispose()
        // saturation 1.5 + brightness 1.05 per pixel on the small image
        for (y in 0 until sh) for (x in 0 until sw) {
            val c = small.getRGB(x, y)
            var r = ((c shr 16) and 0xFF).toFloat(); var gg = ((c shr 8) and 0xFF).toFloat()
            var b = (c and 0xFF).toFloat()
            val lum = 0.299f * r + 0.587f * gg + 0.114f * b
            r = ((lum + (r - lum) * 1.5f) * 1.05f).coerceIn(0f, 255f)
            gg = ((lum + (gg - lum) * 1.5f) * 1.05f).coerceIn(0f, 255f)
            b = ((lum + (b - lum) * 1.5f) * 1.05f).coerceIn(0f, 255f)
            small.setRGB(x, y, (r.roundToInt() shl 16) or (gg.roundToInt() shl 8) or b.roundToInt())
        }
        drawCoverFit(g, small, 0f, 0f, w.toFloat(), h.toFloat()) // cover-fit upscale, no stretch
    } else {
        g.paint = GradientPaint(0f, 0f, Color(35, 38, 46), w.toFloat(), h.toFloat(), Color(18, 20, 26))
        g.fillRect(0, 0, w, h)
        val rad = w * 0.55f
        g.paint = RadialGradientPaint(Point2D.Float(w * 0.3f, h * 0.4f), rad,
            floatArrayOf(0f, 1f), arrayOf(rgba(accent, 0.35), rgba(accent, 0.0)))
        g.fillRect(0, 0, w, h)
    }
    g.dispose()
    bgCacheKey = key; bgCache = bmp
    return bmp
}

private var bgCompKey = ""
private var bgComp: BufferedImage? = null
private fun buildBgComposite(w: Int, h: Int, st: DStyle, song: Song,
                             accent: Color, accent2: Color): BufferedImage {
    val src = st.aiBg ?: song.cover
    val key = "$w,$h,${src?.let { System.identityHashCode(it) }},${st.blur.roundToInt()},${accent.rgb},${st.darken}"
    bgComp?.let { if (key == bgCompKey) return it }
    val base = buildBg(w, h, src, st.blur, accent, accent2)
    val bmp = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = bmp.createGraphics()
    g.drawImage(base, 0, 0, null)
    g.color = Color(8, 9, 12, (st.darken.coerceIn(0f, 1f) * 255).roundToInt())
    g.fillRect(0, 0, w, h)
    g.dispose()
    bgCompKey = key; bgComp = bmp
    return bmp
}

/** Melted cover background (compat helper): blurred + darkened, cached. */
fun meltedBg(cover: BufferedImage?, w: Int, h: Int): BufferedImage {
    val (accent, accent2) = accents(cover)
    val st = DStyle()
    return buildBgComposite(w, h, st, Song(cover = cover), accent, accent2)
}

private var overlayKey = ""
private var overlayBmp: BufferedImage? = null
private fun overlayCache(w: Int, h: Int): BufferedImage {
    val key = "$w,$h"
    overlayBmp?.let { if (key == overlayKey) return it }
    val bmp = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val g = bmp.createGraphics()
    g.paint = LinearGradientPaint(0f, 0f, 0f, h.toFloat(),
        floatArrayOf(0f, 0.28f, 0.72f, 1f),
        arrayOf(argb(107, 0, 0, 0), argb(0, 0, 0, 0), argb(0, 0, 0, 0), argb(140, 0, 0, 0)))
    g.fillRect(0, 0, w, h)
    // elliptical vignette: radial gradient under a non-uniform scale (Android overlayCache)
    val old = g.transform
    g.translate(w / 2.0, h / 2.0)
    val vs = max(w, h) * 0.78f / (min(w, h) * 0.42f)
    g.scale(vs.toDouble(), vs.toDouble()); g.translate(-w / 2.0, -h / 2.0)
    g.paint = RadialGradientPaint(Point2D.Float(w / 2f, h / 2f), min(w, h) * 0.42f,
        floatArrayOf(0f, 1f), arrayOf(argb(0, 0, 0, 0), argb(128, 0, 0, 0)))
    g.fillRect(0, 0, w, h)
    g.transform = old
    g.dispose()
    overlayKey = key; overlayBmp = bmp
    return bmp
}

private var noiseBmp: BufferedImage? = null
private fun noise(): BufferedImage {
    noiseBmp?.let { return it }
    val bmp = BufferedImage(180, 180, BufferedImage.TYPE_INT_RGB)
    val rnd = java.util.Random(42)
    for (y in 0 until 180) for (x in 0 until 180) {
        val v = rnd.nextInt(256)
        bmp.setRGB(x, y, (v shl 16) or (v shl 8) or v)
    }
    noiseBmp = bmp; return bmp
}
private fun drawGrain(g: Graphics2D, w: Int, h: Int, time: Double) {
    val rnd = java.util.Random((time * 24).toLong())
    val ox = -rnd.nextInt(90).toFloat(); val oy = -rnd.nextInt(90).toFloat()
    val oldPaint = g.paint; val oldComposite = g.composite
    g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 13f / 255f)
    g.paint = TexturePaint(noise(), Rectangle2D.Float(ox, oy, 180f, 180f))
    g.fillRect(0, 0, w, h)
    g.paint = oldPaint; g.composite = oldComposite
}

/* ---------------- fonts: Android ids -> system families/weights ----------------
 * 0-5 中文, 10-15 English, 20-23 日本語, 30-33 한국어.
 * Style index: 0 sans 1 serif 2 mono 3 rounded 4 handwriting 5 condensed.
 * Synthetic shaping (scaleX/skew/tracking) mirrors Android setFont so every
 * choice stays visibly distinct even when the OS falls back to one CJK font. */
fun fontStyleIndex(id: Int): Int = when (id) {
    in 20..23, in 30..33 -> listOf(0, 1, 3, 2)[id % 10]
    else -> (id % 10).coerceIn(0, 5)
}
private val familyCache = HashMap<String, String>()
private fun resolveFamily(id: Int, serif: Boolean): String {
    val style = if (serif) 1 else fontStyleIndex(id)
    val lang = when { id >= 30 -> 3; id >= 20 -> 2; id >= 10 -> 1; else -> 0 }
    val cacheKey = "$lang-$style"
    familyCache[cacheKey]?.let { return it }
    val candidates: List<String> = when (lang) {
        1 -> when (style) { // English
            1 -> listOf("Georgia", "Times New Roman", "Serif")
            2 -> listOf("Consolas", "Menlo", "Courier New", "Monospaced")
            3 -> listOf("Arial Rounded MT Bold", "Verdana", "Segoe UI", "SansSerif")
            4 -> listOf("Segoe Script", "Comic Sans MS", "Bradley Hand", "Serif")
            5 -> listOf("Arial Narrow", "Roboto Condensed", "Helvetica Neue", "SansSerif")
            else -> listOf("Helvetica Neue", "Segoe UI", "Arial", "SansSerif")
        }
        2 -> when (style) { // 日本語
            1 -> listOf("Yu Mincho", "MS Mincho", "Hiragino Mincho ProN", "Noto Serif CJK JP", "Serif")
            2 -> listOf("MS Gothic", "Noto Sans Mono CJK JP", "Monospaced")
            3 -> listOf("Hiragino Maru Gothic ProN", "Yu Gothic", "Meiryo", "Noto Sans CJK JP", "SansSerif")
            else -> listOf("Yu Gothic", "Meiryo", "Hiragino Sans", "Noto Sans CJK JP", "SansSerif")
        }
        3 -> when (style) { // 한국어
            1 -> listOf("Batang", "AppleMyungjo", "Noto Serif CJK KR", "Serif")
            2 -> listOf("GulimChe", "D2Coding", "Noto Sans Mono CJK KR", "Monospaced")
            3 -> listOf("Apple SD Gothic Neo", "Malgun Gothic", "Noto Sans CJK KR", "SansSerif")
            else -> listOf("Malgun Gothic", "Apple SD Gothic Neo", "Noto Sans CJK KR", "SansSerif")
        }
        else -> when (style) { // 中文
            1 -> listOf("Songti SC", "SimSun", "STSong", "Noto Serif CJK SC", "Source Han Serif SC", "Serif")
            2 -> listOf("Noto Sans Mono CJK SC", "Sarasa Mono SC", "Consolas", "Microsoft YaHei", "Monospaced")
            3 -> listOf("YouYuan", "PingFang SC", "Microsoft YaHei UI", "Noto Sans CJK SC", "SansSerif")
            4 -> listOf("KaiTi", "STKaiti", "SimKai", "DFKai-SB", "Serif")
            5 -> listOf("Arial Narrow", "Microsoft YaHei", "PingFang SC", "SansSerif")
            else -> listOf("PingFang SC", "Microsoft YaHei", "Noto Sans CJK SC", "Source Han Sans SC", "SansSerif")
        }
    }
    val available = GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toSet()
    val picked = candidates.firstOrNull { it in available } ?: "SansSerif"
    familyCache[cacheKey] = picked
    return picked
}
/** Resolved system family name for a font id (compat helper). */
fun fontName(family: Int): String = resolveFamily(family, false)

private val fontCache = HashMap<String, Font>()
private fun makeFont(id: Int, serif: Boolean, weight: Int, size: Float): Font {
    val cacheKey = "$id,$serif,$weight,${(size * 2).roundToInt()}"
    fontCache[cacheKey]?.let { return it }
    val font = makeFontUncached(id, serif, weight, size)
    if (fontCache.size > 512) fontCache.clear()
    fontCache[cacheKey] = font
    return font
}
private fun makeFontUncached(id: Int, serif: Boolean, weight: Int, size: Float): Font {
    val style = if (serif) 1 else fontStyleIndex(id)
    val attrs = HashMap<TextAttribute, Any>()
    attrs[TextAttribute.FAMILY] = resolveFamily(id, serif)
    attrs[TextAttribute.SIZE] = max(1f, size)
    attrs[TextAttribute.WEIGHT] = when {
        weight >= 700 -> TextAttribute.WEIGHT_BOLD
        weight >= 600 -> TextAttribute.WEIGHT_SEMIBOLD
        weight >= 500 && style == 3 -> TextAttribute.WEIGHT_BOLD // Android fake-bold rounded
        weight >= 500 -> TextAttribute.WEIGHT_MEDIUM
        else -> TextAttribute.WEIGHT_REGULAR
    }
    // synthetic shaping, same numbers as Android setFont
    val (scaleX, skewX, tracking) = when (style) {
        1 -> Triple(1.02, 0.0, 0.02f)
        2 -> Triple(1.0, 0.0, 0.08f)
        3 -> Triple(1.05, 0.0, 0.01f)
        4 -> Triple(0.97, -0.18, 0.03f)
        5 -> Triple(0.82, 0.0, -0.01f)
        else -> Triple(1.0, 0.0, 0.0f)
    }
    if (scaleX != 1.0 || skewX != 0.0)
        attrs[TextAttribute.TRANSFORM] = AffineTransform(scaleX, 0.0, skewX, 1.0, 0.0, 0.0)
    if (tracking != 0f) attrs[TextAttribute.TRACKING] = tracking
    if (style == 4) attrs[TextAttribute.POSTURE] = TextAttribute.POSTURE_OBLIQUE
    return Font(attrs)
}
private fun fontFor(st: DStyle, serif: Boolean, weight: Int, size: Float) =
    makeFont(st.fontFamily, serif, weight, size)
/** Mono variant of the current language (打字机). */
private fun monoId(st: DStyle): Int {
    val base = (st.fontFamily / 10) * 10
    return base + if (base >= 20) 3 else 2
}
private val metricsCache = HashMap<Font, FontMetrics>()
private val metricsGraphics: Graphics2D =
    BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()
private fun metrics(font: Font): FontMetrics =
    metricsCache.getOrPut(font) {
        if (metricsCache.size > 512) metricsCache.clear()
        metricsGraphics.getFontMetrics(font)
    }
private fun measure(g: Graphics2D, font: Font, text: String): Float =
    metrics(font).stringWidth(text).toFloat()
/** Android Paint.fitFont: shrink by 2 until it fits or hits minSize. */
private fun fitSize(g: Graphics2D, id: Int, serif: Boolean, weight: Int,
                    size: Float, text: String, maxW: Float, minSize: Float): Float {
    var s = size
    while (s > minSize && measure(g, makeFont(id, serif, weight, s), text) > maxW) s -= 2f
    return max(s, minSize)
}

private enum class TAlign { LEFT, CENTER, RIGHT }
/** Android Canvas.drawTextMid: y is the vertical middle of the text.
 *  shadowR>0 with shadowDy=0 is a glow; shadowDy>0 is a drop shadow. */
private fun textMid(g: Graphics2D, text: String, x: Float, y: Float, font: Font, color: Color,
                    align: TAlign = TAlign.CENTER,
                    shadow: Color? = null, shadowR: Float = 0f, shadowDy: Float = 0f) {
    if (text.isEmpty()) return
    val fm = metrics(font)
    val tw = fm.stringWidth(text).toFloat()
    val x0 = when (align) { TAlign.LEFT -> x; TAlign.CENTER -> x - tw / 2f; TAlign.RIGHT -> x - tw }
    val baseline = y + (fm.ascent - fm.descent) / 2f
    g.font = font
    if (shadow != null && shadowR > 0f) {
        if (shadowDy > 0f) {
            g.color = rgba(shadow, shadow.alpha / 255.0 * 0.85)
            g.drawString(text, x0, baseline + shadowDy)
        } else {
            val r = shadowR * 0.30f
            g.color = rgba(shadow, shadow.alpha / 255.0 * 0.22)
            for (k in 0 until 4) {
                val a = k / 4.0 * 2 * PI + PI / 4
                g.drawString(text, x0 + (cos(a) * r).toFloat(), baseline + (sin(a) * r).toFloat())
            }
            g.color = rgba(shadow, shadow.alpha / 255.0 * 0.35)
            g.drawString(text, x0, baseline)
        }
    }
    g.color = color
    g.drawString(text, x0, baseline)
}
private fun fmtTime(s: Double): String {
    val v = max(0, floor(s).toInt()); return "${v / 60}:${(v % 60).toString().padStart(2, '0')}"
}
private fun truncate(g: Graphics2D, font: Font, text: String, maxW: Float): String {
    if (measure(g, font, text) <= maxW) return text
    var t = text
    while (t.length > 1 && measure(g, font, t + "…") > maxW) t = t.dropLast(1)
    return t + "…"
}

/* ---- balanced wrap (Android/HTML wrapLines, verbatim logic) ---- */
private fun wrapLines(g: Graphics2D, font: Font, textIn: String, maxW: Float): List<String> {
    val text = textIn.trim()
    if (text.isEmpty()) return listOf("")
    if (measure(g, font, text) <= maxW) return listOf(text)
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
        val wa = measure(g, font, a); val wb = measure(g, font, b)
        var score = max(wa, wb).toDouble() + (if (wa > maxW || wb > maxW) 100000.0 else 0.0) + abs(wa - wb) * 0.15
        if (a.last() in ",，、;；:：") score -= maxW * 0.04
        if (score < bestScore) { bestScore = score; best = listOf(a, b) }
    }
    if (best != null && measure(g, font, best[0]) <= maxW && measure(g, font, best[1]) <= maxW) return best
    val hasSpace = text.any { it.isWhitespace() }
    val units = if (hasSpace) text.split(Regex("\\s+")) else text.map { it.toString() }
    val sep = if (hasSpace) " " else ""
    val lines = mutableListOf<String>(); var cur = ""
    for (unit in units) {
        val test = if (cur.isEmpty()) unit else cur + sep + unit
        if (measure(g, font, test) > maxW && cur.isNotEmpty() && lines.size < 2) { lines.add(cur); cur = unit }
        else cur = test
    }
    if (cur.isNotEmpty()) lines.add(cur)
    return lines.take(3)
}

private data class CueLayout(val mainLines: List<String>, val subLines: List<String>,
    val mainSize: Float, val subSize: Float, val mainLH: Float, val subLH: Float, val h: Float)
private fun layoutCue(g: Graphics2D, cue: Cue, maxW: Float, u: Float, baseSize: Float,
                      st: DStyle, serif: Boolean): CueLayout {
    var mainText = cue.en
    var subText = if (st.showTrans && cue.zh.isNotEmpty() && cue.zh != cue.en) cue.zh else ""
    if (st.transFirst && subText.isNotEmpty()) { val t = mainText; mainText = subText; subText = t }
    val sizes = listOf(baseSize, baseSize * 0.92f, baseSize * 0.84f, baseSize * 0.76f)
    var mainSize = sizes.last(); var mainLines: List<String> = listOf(mainText)
    for (s in sizes) {
        mainLines = wrapLines(g, fontFor(st, serif, 900, s), mainText, maxW); mainSize = s
        if (mainLines.size <= 2) break
    }
    while (mainLines.size > 2 && mainSize > 18f * u) { // auto-shrink until <=2 lines
        mainSize *= 0.88f
        mainLines = wrapLines(g, fontFor(st, serif, 900, mainSize), mainText, maxW)
    }
    if (mainLines.size > 2) mainLines = listOf(mainLines[0],
        truncate(g, fontFor(st, serif, 900, mainSize), mainLines[1] + "…", maxW))
    var subSize = max(15f * u, mainSize * 0.62f); var subLines: List<String> = emptyList()
    if (subText.isNotEmpty()) {
        subLines = wrapLines(g, fontFor(st, serif, 500, subSize), subText, maxW)
        while (subLines.size > 2 && subSize > 13f * u) { // translation wrap: max 2 lines
            subSize *= 0.88f
            subLines = wrapLines(g, fontFor(st, serif, 500, subSize), subText, maxW)
        }
        if (subLines.size > 2) subLines = listOf(subLines[0],
            truncate(g, fontFor(st, serif, 500, subSize), subLines[1] + "…", maxW))
    }
    val mainLH = mainSize * 1.28f; val subLH = subSize * 1.34f
    val h = mainLines.size * mainLH + (if (subLines.isNotEmpty()) 10f * u + subLines.size * subLH else 0f)
    return CueLayout(mainLines, subLines, mainSize, subSize, mainLH, subLH, h)
}

/* ---- spectrum bars: Android simulated shape, amplitude from envelope window ---- */
private var smoothBars: FloatArray? = null
private fun spectrumBars(n: Int, t: Double, spectrum: FloatArray?): FloatArray {
    val bars = FloatArray(n)
    val amp = if (spectrum != null && spectrum.isNotEmpty())
        (spectrum.average().toFloat() * 2.2f).coerceIn(0.25f, 1.6f) else 1f
    val beat = Math.pow(max(0.0, sin(t * PI * 2 * 1.9)), 3.0)
    for (i in 0 until n) {
        val v = 0.14 + 0.5 * abs(sin(t * 1.7 + i * 0.42)) *
            (0.4 + 0.6 * abs(sin(i * 12.9898 + floor(t * 6) * 78.233)))
        bars[i] = min(1.0, (v + beat * 0.3 * (1 - i.toDouble() / n)) * amp).toFloat()
    }
    val prev = smoothBars
    if (prev == null || prev.size != n) { smoothBars = bars.copyOf(); return bars }
    for (i in 0 until n) prev[i] += (bars[i] - prev[i]) * (if (bars[i] > prev[i]) 0.55f else 0.16f)
    return prev
}
/** Android MainActivity.spectrumAt: 64-sample envelope window around t (100 Hz). */
private fun spectrumAt(env: FloatArray?, t: Double): FloatArray? {
    if (env == null) return null
    val buf = FloatArray(64)
    val c = (t * 100).toInt()
    for (i in 0 until 64) buf[i] = (env.getOrElse(c - 32 + i) { 0f }) * 2.2f
    return buf
}

private var lyricLayoutKey = ""
private var lyricLayoutCache: Pair<List<CueLayout>, FloatArray>? = null
private fun lyricLayouts(g: Graphics2D, song: Song, maxW: Float, u: Float, baseSize: Float,
                         center: Boolean, st: DStyle, serif: Boolean): Pair<List<CueLayout>, FloatArray> {
    val first = song.cues.firstOrNull(); val last = song.cues.lastOrNull()
    val key = "${System.identityHashCode(song.cues)},${song.cues.size},${first?.t},${last?.t}," +
        "${first?.en?.hashCode()},${last?.en?.hashCode()},$maxW,$u,$baseSize,$center," +
        "$serif,${st.fontFamily},${st.showTrans},${st.transFirst},${st.fontScale}"
    lyricLayoutCache?.let { if (key == lyricLayoutKey) return it }
    val layouts = song.cues.map { layoutCue(g, it, maxW, u, baseSize, st, serif) }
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

/* ---- cue timing / nonlinear motion helpers (Android verbatim) ---- */
private fun cueAt(song: Song, t: Double): Int = song.cues.indexOfLast { it.t <= t }
fun currentCue(song: Song, time: Double, offset: Double): Int = cueAt(song, time - offset)
private fun cueProgress(song: Song, idx: Int, t: Double): Double {
    if (idx < 0) return 0.0
    val cue = song.cues[idx]
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
    val nextT = if (idx + 1 < song.cues.size) song.cues[idx + 1].t else dur
    return ((t - cue.t) / max(0.4, nextT - cue.t)).coerceIn(0.0, 1.0)
}
private fun easeOutCubic(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return 1 - (1 - t) * (1 - t) * (1 - t) }
private fun easeInOut(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
/** Smootherstep (quintic) for AI MV crossfades: no visible start/stop. */
private fun smootherStep(x: Double): Double {
    val t = x.coerceIn(0.0, 1.0); return t * t * t * (t * (t * 6 - 15) + 10)
}
/** Beat-aligned transition length: one ~0.5s beat snapped to the cue grid. */
private fun beatTransDur(cueDur: Double): Double {
    val beats = max(1.0, Math.round(cueDur / 0.5).toDouble())
    return (cueDur / beats).coerceIn(0.45, 0.95)
}
/** 0..1 entry progress for the current cue (0.35s ease-out rise/fade). */
private fun cueEnter(song: Song, idx: Int, time: Double): Double =
    if (idx < 0) 1.0
    else easeOutCubic((time - if (idx == 0) min(0.0, song.cues[0].t) else song.cues[idx].t) / 0.35)
/** Main/sub lyric pair honouring showTrans + transFirst. */
private fun mainSub(song: Song, idx: Int, st: DStyle): Pair<String, String> {
    // intro: hold the first lyric line until it starts (countdown dots overlay)
    if (idx < 0 && song.cues.isEmpty()) return song.title to ""
    val cue = song.cues[max(0, idx)]
    var main = cue.en
    var sub = if (st.showTrans && cue.zh.isNotEmpty() && cue.zh != cue.en) cue.zh else ""
    if (st.transFirst && sub.isNotEmpty()) { val t = main; main = sub; sub = t }
    return main to sub
}

/* ---- real-footage color grade (Android footageGrade matrices) ---- */
private val gradeCache = HashMap<String, BufferedImage>()
private fun gradeImage(img: BufferedImage, style: String): BufferedImage {
    val key = "${System.identityHashCode(img)}|$style"
    gradeCache[key]?.let { return it }
    val out = gradeImageUncached(img, style)
    if (gradeCache.size > 160) gradeCache.clear()
    gradeCache[key] = out
    return out
}
private fun gradeImageUncached(img: BufferedImage, style: String): BufferedImage {
    // 3x4 color matrix (r,g,b rows: coefficients + offset), saturation folded in
    fun satMatrix(sat: Float): Array<FloatArray> {
        val inv = 1f - sat
        return arrayOf(
            floatArrayOf(inv * 0.213f + sat, inv * 0.715f, inv * 0.072f, 0f),
            floatArrayOf(inv * 0.213f, inv * 0.715f + sat, inv * 0.072f, 0f),
            floatArrayOf(inv * 0.213f, inv * 0.715f, inv * 0.072f + sat, 0f))
    }
    fun mul(a: Array<FloatArray>, b: Array<FloatArray>): Array<FloatArray> =
        Array(3) { r -> FloatArray(4) { c ->
            if (c < 3) a[r][0] * b[0][c] + a[r][1] * b[1][c] + a[r][2] * b[2][c]
            else a[r][0] * b[0][3] + a[r][1] * b[1][3] + a[r][2] * b[2][3] + a[r][3]
        } }
    val m: Array<FloatArray> = when {
        style.contains("黑白") -> satMatrix(0f)
        style.contains("复古") || style.contains("胶片") -> mul(
            arrayOf(floatArrayOf(1.12f, 0.08f, 0f, 12f), floatArrayOf(0f, 1.02f, 0.04f, 4f),
                floatArrayOf(0f, 0f, 0.82f, -8f)), satMatrix(0.75f))
        style.contains("夜景") || style.contains("霓虹") -> mul(
            arrayOf(floatArrayOf(0.92f, 0f, 0.08f, -6f), floatArrayOf(0f, 1f, 0.04f, 0f),
                floatArrayOf(0.06f, 0f, 1.18f, 10f)), satMatrix(1.25f))
        style.contains("海边") || style.contains("日落") -> mul(
            arrayOf(floatArrayOf(1.1f, 0.04f, 0f, 10f), floatArrayOf(0f, 1.02f, 0f, 2f),
                floatArrayOf(0f, 0f, 0.9f, -6f)), satMatrix(1.18f))
        style.contains("雨") -> satMatrix(0.82f)
        else -> return img
    }
    val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until img.height) for (x in 0 until img.width) {
        val c = img.getRGB(x, y)
        val r = ((c shr 16) and 0xFF).toFloat(); val gg = ((c shr 8) and 0xFF).toFloat()
        val b = (c and 0xFF).toFloat()
        val nr = (m[0][0] * r + m[0][1] * gg + m[0][2] * b + m[0][3]).roundToInt().coerceIn(0, 255)
        val ng = (m[1][0] * r + m[1][1] * gg + m[1][2] * b + m[1][3]).roundToInt().coerceIn(0, 255)
        val nb = (m[2][0] * r + m[2][1] * gg + m[2][2] * b + m[2][3]).roundToInt().coerceIn(0, 255)
        out.setRGB(x, y, (nr shl 16) or (ng shl 8) or nb)
    }
    return out
}
/* ---- blurred variant for the AI MV blur transition (down/upscale, cached) ---- */
private val blurCache = HashMap<Int, BufferedImage>()
private fun blurredImage(img: BufferedImage): BufferedImage {
    val key = System.identityHashCode(img)
    blurCache[key]?.let { return it }
    val sw = max(24, img.width / 14); val sh = max(24, img.height / 14)
    val small = BufferedImage(sw, sh, BufferedImage.TYPE_INT_RGB)
    small.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_INTERPOLATION,
            RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        drawImage(img, 0, 0, sw, sh, null); dispose()
    }
    val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
    out.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_INTERPOLATION,
            RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        drawImage(small, 0, 0, img.width, img.height, null); dispose()
    }
    if (blurCache.size > 64) blurCache.clear()
    blurCache[key] = out
    return out
}
private fun drawFull(g: Graphics2D, img: BufferedImage, w: Int, h: Int,
                     zoom: Float, panX: Float, alpha: Float = 1f) {
    val s = max(w.toFloat() / img.width, h.toFloat() / img.height) * zoom
    val dw = img.width * s; val dh = img.height * s
    val old = g.composite
    if (alpha < 1f) g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha.coerceIn(0f, 1f))
    g.drawImage(img, ((w - dw) / 2 + panX).roundToInt(), ((h - dh) / 2).roundToInt(),
        dw.roundToInt(), dh.roundToInt(), null)
    g.composite = old
}

/* ---- frame globals + auto-layout clamp (set in drawFrame) ----
 * Portrait = Douyin 9:16 safe area: content centered cx=w/2, top>=0.09h,
 * lyrics/title/cover bottom<=0.72h (above the 0.755h watermark/time row,
 * band ~0.73-0.78h, and the bottom progress/spectrum), text width<=0.72w
 * centered (clear of the right action rail x>0.86w), cover size<=0.60w.
 * Landscape/square: top>=36u, block bottom<=h-64u (h-96u over spectrum). */
/** Templates with their own waveform/dial (or none): no bottom spectrum. */
private val noBottomSpectrum = setOf(4, 16, 17, 19, 22, 23, 24, 25, 26, 27, 29, 32, 34, 35, 36)
private var frameW = 0
private var frameH = 0
private var frameU = 1f
private val framePortrait: Boolean get() = frameH > frameW
private fun safeTextW(maxW: Float): Float =
    if (framePortrait) min(maxW, frameW * 0.72f) else maxW
private fun safeTop(u: Float): Float =
    if (framePortrait) max(36f * u, frameH * 0.09f) else 36f * u
private fun safeBottom(u: Float): Float =
    if (framePortrait) min(frameH * 0.72f, frameH - 104f * u) else frameH - 64f * u
/** Clamp a text block (center [cy], height [blockH] incl. translation) into
 *  the safe rect. Portrait: a block intersecting the watermark/time band
 *  [0.73h,0.78h] shifts up to end<=0.72h (the safe bottom) whenever it fits
 *  above it; only a block too tall for the whole safe rect is centered in
 *  the safe rect instead of being pushed below the band into Douyin's
 *  bottom-info area. Returns the adjusted center. */
private fun clampBlockCy(cy: Float, blockH: Float, u: Float): Float {
    if (frameW <= 0 || frameH <= 0) return cy
    val top = safeTop(u); val bottom = safeBottom(u); val half = blockH / 2f
    var c = cy
    if (framePortrait && c + half > frameH * 0.73f && c - half < frameH * 0.78f)
        c = if (blockH <= bottom - top) bottom - half else (top + bottom) / 2f
    return if (blockH <= bottom - top) c.coerceIn(top + half, bottom - half)
           else (top + bottom) / 2f
}
/** Wrap to at most 2 lines, auto-shrinking [size] until it fits [maxW]. */
private fun wrapMax2(g: Graphics2D, st: DStyle, serif: Boolean, weight: Int,
                     sizeIn: Float, text: String, maxW: Float, minSize: Float): Pair<Float, List<String>> {
    var size = sizeIn
    var lines = wrapLines(g, fontFor(st, serif, weight, size), text, maxW)
    while ((lines.size > 2 || lines.any { measure(g, fontFor(st, serif, weight, size), it) > maxW })
           && size > minSize) {
        size = max(minSize, size - 2f)
        lines = wrapLines(g, fontFor(st, serif, weight, size), text, maxW)
    }
    if (lines.size > 2) lines = listOf(lines[0],
        truncate(g, fontFor(st, serif, weight, size), lines[1] + "…", maxW))
    return size to lines
}

/** Centered lyric with entry rise/fade; color-parameterized for light templates.
 *  Returns the block bottom y (after clamping) so callers can stack below it. */
private fun centeredLyric(g: Graphics2D, song: Song, lt: Double, st: DStyle, cx: Float, cy: Float,
                          maxWIn: Float, u: Float, base: Float, color: Color, subColor: Color,
                          serif: Boolean = false): Float {
    val maxW = safeTextW(maxWIn)
    val idx = cueAt(song, lt)
    val (text, zh) = mainSub(song, idx, st)
    val enter = cueEnter(song, idx, lt)
    var size = fitSize(g, st.fontFamily, serif, 900, base * u * st.fontScale, text, maxW, 24f * u)
    var lines = wrapLines(g, fontFor(st, serif, 900, size), text, maxW)
    while (lines.size > 2 && size > 20f * u) { // auto-shrink: main max 2 lines
        size *= 0.88f; lines = wrapLines(g, fontFor(st, serif, 900, size), text, maxW)
    }
    if (lines.size > 2) lines = listOf(lines[0],
        truncate(g, fontFor(st, serif, 900, size), lines[1] + "…", maxW))
    val font = fontFor(st, serif, 900, size)
    val lh = size * 1.24f
    val subSize = max(19f * u, size * 0.34f)
    val (subSz, subLines) = if (zh.isNotEmpty())
        wrapMax2(g, st, serif, 500, subSize, zh, maxW, 14f * u) else subSize to emptyList()
    val subLH = subSz * 1.3f
    val subExtra = if (subLines.isNotEmpty()) 14f * u + subLines.size * subLH else 0f
    val blockH = lines.size * lh + subExtra
    val rise = ((1 - enter) * 18f * u).toFloat()
    // clamp whole block (incl. translation + entry rise) into the safe rect
    // effective interval: animated top (rise) .. settled bottom
    val blockCy = clampBlockCy(cy + subExtra / 2f - rise / 2f, blockH + rise, u) + rise / 2f
    val cyAdj = blockCy - subExtra / 2f
    val mainColor = rgba(color, color.alpha / 255.0 * enter)
    lines.forEachIndexed { i, line ->
        textMid(g, line, cx, cyAdj + rise + (i - (lines.size - 1) / 2f) * lh, font, mainColor)
    }
    if (subLines.isNotEmpty()) {
        val subFont = fontFor(st, serif, 500, subSz)
        val subTop = cyAdj + rise + lines.size * lh / 2f + 14f * u
        subLines.forEachIndexed { i, line ->
            textMid(g, line, cx, subTop + subLH * (i + 0.5f), subFont,
                rgba(subColor, subColor.alpha / 255.0 * enter))
        }
    }
    return cyAdj + lines.size * lh / 2f + subExtra
}

/** Big lyric with karaoke light fill across lines (Android bigLyric).
 *  Returns the block bottom y (after clamping). */
private fun bigLyric(g: Graphics2D, song: Song, lt: Double, st: DStyle, accent: Color,
                     cx: Float, cy: Float, maxWIn: Float, u: Float, base: Float,
                     glow: Boolean = false, serif: Boolean = false): Float {
    val maxW = safeTextW(maxWIn)
    val idx = cueAt(song, lt)
    val (text, zh) = mainSub(song, idx, st)
    var size = fitSize(g, st.fontFamily, serif, 900, base * u * st.fontScale, text, maxW, 26f * u)
    var lines = wrapLines(g, fontFor(st, serif, 900, size), text, maxW)
    while (lines.size > 2 && size > 22f * u) { // auto-shrink: main max 2 lines
        size *= 0.88f; lines = wrapLines(g, fontFor(st, serif, 900, size), text, maxW)
    }
    if (lines.size > 2) lines = listOf(lines[0],
        truncate(g, fontFor(st, serif, 900, size), lines[1] + "…", maxW))
    val font = fontFor(st, serif, 900, size)
    val lh = size * 1.24f
    val subSize = max(20f * u, size * 0.34f)
    val (subSz, subLines) = if (zh.isNotEmpty())
        wrapMax2(g, st, serif, 500, subSize, zh, maxW, 14f * u) else subSize to emptyList()
    val subLH = subSz * 1.3f
    val subExtra = if (subLines.isNotEmpty()) 16f * u + subLines.size * subLH else 0f
    val blockH = lines.size * lh + subExtra
    val rise = ((1 - cueEnter(song, idx, lt)) * 16f * u).toFloat()
    // effective interval: animated top (rise) .. settled bottom
    val blockCy = clampBlockCy(cy + subExtra / 2f - rise / 2f, blockH + rise, u) + rise / 2f
    val cyAdj = blockCy - subExtra / 2f
    val prog = if (st.karaoke) cueProgress(song, idx, lt) else 1.0
    val enter = cueEnter(song, idx, lt)
    lines.forEachIndexed { i, line ->
        val y = cyAdj + rise + (i - (lines.size - 1) / 2f) * lh
        val shadow = if (glow) rgba(accent, 0.85) else argb(170, 0, 0, 0)
        val shadowR = if (glow) 34f * u else 16f * u
        val shadowDy = if (glow) 0f else 3f * u
        textMid(g, line, cx, y, font, argb((120 * enter).roundToInt(), 255, 255, 255),
            shadow = shadow, shadowR = shadowR, shadowDy = shadowDy)
        val lineStart = i.toDouble() / lines.size; val lineEnd = (i + 1).toDouble() / lines.size
        val fill = ((prog - lineStart) / max(0.01, lineEnd - lineStart)).coerceIn(0.0, 1.0)
        if (fill > 0) {
            val tw = measure(g, font, line)
            val clip = g.clip
            g.clip = Rectangle2D.Float(cx - tw / 2 - 4f * u, y - lh / 2,
                (tw * fill).toFloat() + 8f * u, lh)
            textMid(g, line, cx, y, font, if (glow) mixWhite(accent, 0.35) else Color.WHITE)
            g.clip = clip
        }
    }
    if (subLines.isNotEmpty()) {
        val subFont = fontFor(st, serif, 500, subSz)
        val subTop = cyAdj + lines.size * lh / 2f + 16f * u
        subLines.forEachIndexed { i, line ->
            textMid(g, line, cx, subTop + subLH * (i + 0.5f), subFont, argb(205, 255, 255, 255))
        }
    }
    return cyAdj + lines.size * lh / 2f + subExtra
}

/** Song title + artist/album. [y] is the title's vertical center (first
 *  line block center); title wraps to max 2 lines auto-shrinking, sub wraps
 *  to max 2 lines. Whole block is clamped into the safe rect (portrait:
 *  top>=0.09h, bottom<=0.72h, width<=0.72w). Returns block height. */
private fun titleBlock(g: Graphics2D, song: Song, st: DStyle, cx: Float, y: Float,
                       maxWIn: Float, u: Float, alignLeft: Boolean = false, serif: Boolean = false,
                       alignRight: Boolean = false, titleBase: Float = 46f,
                       subBase: Float = 24f): Float {
    val align = when { alignLeft -> TAlign.LEFT; alignRight -> TAlign.RIGHT; else -> TAlign.CENTER }
    var maxW = safeTextW(maxWIn)
    // landscape centered title near the top: keep clear of the top-right watermark
    if (!framePortrait && align == TAlign.CENTER && frameW > 0 && y < 112f * u)
        maxW = min(maxW, frameW * 0.70f)
    // prefer one line (shrink to 34u), then wrap max 2 lines shrinking further
    val ts0 = fitSize(g, st.fontFamily, serif, 900, titleBase * u, song.title, maxW, 34f * u)
    val (ts, titleLines) = if (song.title.isNotEmpty())
        wrapMax2(g, st, serif, 900, ts0, song.title, maxW, 18f * u) else ts0 to emptyList()
    val titleLH = ts * 1.18f
    val titleH = titleLines.size * titleLH
    val sub = listOf(song.artist, if (song.album.isNotEmpty()) "《${song.album}》" else "")
        .filter { it.isNotEmpty() }.joinToString("  ·  ")
    val ss0 = fitSize(g, st.fontFamily, serif, 500, subBase * u, sub, maxW, 18f * u)
    val (ss, subLines) = if (sub.isNotEmpty())
        wrapMax2(g, st, serif, 500, ss0, sub, maxW, 14f * u) else ss0 to emptyList()
    val subLH = ss * 1.3f
    val subH = if (subLines.isNotEmpty()) 8f * u + subLines.size * subLH else 0f
    val blockH = titleH + subH
    if (blockH <= 0f) return 0f
    // y = title block center; clamp whole block, then derive adjusted y
    val blockCy = clampBlockCy(y - titleH / 2f + blockH / 2f, blockH, u)
    val yAdj = blockCy - blockH / 2f + titleH / 2f
    titleLines.forEachIndexed { i, line ->
        textMid(g, line, cx, yAdj + (i - (titleLines.size - 1) / 2f) * titleLH,
            fontFor(st, serif, 900, ts), Color.WHITE,
            align, shadow = argb(166, 0, 0, 0), shadowR = 16f * u, shadowDy = 3f * u)
    }
    subLines.forEachIndexed { i, line ->
        textMid(g, line, cx, yAdj + titleH / 2f + 8f * u + subLH * (i + 0.5f),
            fontFor(st, serif, 500, ss), argb(199, 255, 255, 255), align)
    }
    return blockH
}

/* ---- sharp foreground cover card, cached bitmap (Android drawCoverCard) ---- */
private var coverCardKey = ""
private var coverCardBmp: BufferedImage? = null
private fun drawCoverCard(g: Graphics2D, cx: Float, cy: Float, size: Float, u: Float,
                          song: Song, accent: Color, accent2: Color) {
    val padPx = (70f * u).roundToInt().coerceAtLeast(8)
    val key = "${size.roundToInt()},${song.cover?.let { System.identityHashCode(it) }},${accent.rgb},${accent2.rgb},$padPx"
    var bmp = coverCardBmp
    if (bmp == null || key != coverCardKey) {
        bmp = BufferedImage(size.roundToInt() + padPx * 2, size.roundToInt() + padPx * 2,
            BufferedImage.TYPE_INT_ARGB)
        val bg = bmp.createGraphics()
        bg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        bg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        drawCoverCardRaw(bg, bmp.width / 2f, bmp.height / 2f, size, u, song, accent, accent2)
        bg.dispose()
        coverCardKey = key; coverCardBmp = bmp
    }
    g.drawImage(bmp, (cx - bmp.width / 2f).roundToInt(), (cy - bmp.height / 2f).roundToInt(), null)
}
private fun drawCoverCardRaw(g: Graphics2D, cx: Float, cy: Float, size: Float, u: Float,
                             song: Song, accent: Color, accent2: Color) {
    val x = cx - size / 2; val y = cy - size / 2; val r = 18f * u
    // soft shadow (Android shadow layer 55u, dy 24u, alpha 153): layered offsets
    for (i in 5 downTo 1) {
        val grow = i * 11f * u
        g.color = argb(40, 0, 0, 0)
        g.fill(RoundRectangle2D.Float(x - grow / 2, y + 24f * u * i / 3f - grow / 2,
            size + grow, size + grow, r + grow, r + grow))
    }
    g.color = Color(26, 28, 32)
    g.fill(RoundRectangle2D.Float(x, y, size, size, r, r))
    val clip = g.clip
    g.clip = RoundRectangle2D.Float(x, y, size, size, r, r)
    val cover = song.cover
    if (cover != null) {
        // center-crop to square, drawn sharp at full size (no gloss, no blur)
        val side = min(cover.width, cover.height)
        g.drawImage(cover, x.roundToInt(), y.roundToInt(), (x + size).roundToInt(), (y + size).roundToInt(),
            (cover.width - side) / 2, (cover.height - side) / 2,
            (cover.width + side) / 2, (cover.height + side) / 2, null)
    } else {
        g.paint = GradientPaint(x, y, rgba(accent, 0.75), x + size, y + size, rgba(accent2, 0.75))
        g.fillRect(x.roundToInt(), y.roundToInt(), size.roundToInt(), size.roundToInt())
    }
    // No white gloss over foreground cover: washed out, read as blur. Only background is blurred.
    g.clip = clip
    g.color = argb(56, 255, 255, 255)
    g.stroke = BasicStroke(1.4f * u)
    g.draw(RoundRectangle2D.Float(x, y, size, size, r, r))
}

/* ---- vinyl + tonearm (Android drawVinyl/drawTonearm) ---- */
private var vinylBaseKey = ""
private var vinylBaseBmp: BufferedImage? = null
/** Static vinyl disc (glow/shadow/gradients/grooves/reflection) cached as a
 *  bitmap like Android's cover-card cache; only label/speckles rotate. */
private fun vinylBase(r: Float, u: Float, accent: Color): BufferedImage {
    val pad = (r * 0.52f).roundToInt().coerceAtLeast(8)
    val key = "${r.roundToInt()},$u,${accent.rgb},$pad"
    vinylBaseBmp?.let { if (key == vinylBaseKey) return it }
    val size = (r * 2).roundToInt() + pad * 2
    val bmp = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = bmp.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    val cx = size / 2f; val cy = size / 2f
    g.paint = RadialGradientPaint(Point2D.Float(cx, cy), r * 1.45f,
        floatArrayOf(0.28f, 1f), arrayOf(rgba(accent, 0.30), rgba(accent, 0.0)))
    g.fill(Ellipse2D.Float(cx - r * 1.45f, cy - r * 1.45f, r * 2.9f, r * 2.9f))
    for (i in 3 downTo 1) { // shadow layer 48u dy20u alpha166, layered
        val grow = i * 10f * u
        g.color = argb(48, 0, 0, 0)
        g.fill(Ellipse2D.Float(cx - r - grow / 2, cy - r + 20f * u * i / 3f - grow / 2,
            (r + grow / 2) * 2, (r + grow / 2) * 2))
    }
    g.color = Color(10, 10, 12)
    g.fill(Ellipse2D.Float(cx - r, cy - r, r * 2, r * 2))
    g.paint = RadialGradientPaint(Point2D.Float(cx - r * 0.35f, cy - r * 0.35f), r * 1.35f,
        floatArrayOf(0f, 0.55f, 1f),
        arrayOf(Color(38, 38, 43), Color(19, 19, 22), Color(8, 8, 10)))
    g.fill(Ellipse2D.Float(cx - r, cy - r, r * 2, r * 2))
    for (i in 0 until 26) {
        val rr = r * (0.47f + i * 0.0205f)
        if (rr > r * 0.985f) break
        g.color = argb(if (i % 3 == 0) 19 else 9, 255, 255, 255)
        g.stroke = BasicStroke(max(1f, r * 0.004f))
        g.draw(Ellipse2D.Float(cx - rr, cy - rr, rr * 2, rr * 2))
    }
    for (f in listOf(0.62f, 0.76f, 0.88f)) {
        g.color = argb(33, 255, 255, 255); g.stroke = BasicStroke(r * 0.012f)
        g.draw(Ellipse2D.Float(cx - r * f, cy - r * f, r * f * 2, r * f * 2))
    }
    // fixed light reflection arcs
    for ((start, sweep, alpha) in listOf(Triple(-2.25f, 0.85f, 26), Triple(0.85f, 0.6f, 15))) {
        g.color = argb(alpha, 255, 255, 255)
        g.stroke = BasicStroke(r * 0.09f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Arc2D.Float(cx - r * 0.78f, cy - r * 0.78f, r * 1.56f, r * 1.56f,
            -Math.toDegrees(start.toDouble()).toFloat() - Math.toDegrees(sweep.toDouble()).toFloat(),
            Math.toDegrees(sweep.toDouble()).toFloat(), java.awt.geom.Arc2D.OPEN))
    }
    g.color = argb(51, 255, 255, 255); g.stroke = BasicStroke(1.6f * u)
    g.draw(Ellipse2D.Float(cx - r, cy - r, r * 2, r * 2))
    g.dispose()
    vinylBaseKey = key; vinylBaseBmp = bmp
    return bmp
}
private fun drawVinyl(g: Graphics2D, cx: Float, cy: Float, r: Float, t: Double, u: Float,
                      song: Song, st: DStyle, accent: Color, accent2: Color) {
    val rot = t * (2 * PI / 7.5) // ~7.5s per revolution
    val base = vinylBase(r, u, accent)
    g.drawImage(base, (cx - base.width / 2f).roundToInt(), (cy - base.height / 2f).roundToInt(), null)
    val oldT = g.transform
    g.translate(cx.toDouble(), cy.toDouble()); g.rotate(rot)
    g.color = argb(26, 255, 255, 255)
    for (j in 0 until 40) {
        val a = j / 40.0 * 2 * PI; val rad = r * (0.55f + 0.4f * ((j * 37) % 10) / 10f)
        val d = r * 0.012f
        g.fill(Ellipse2D.Float((cos(a) * rad).toFloat() - d / 2, (sin(a) * rad).toFloat() - d / 2, d, d))
    }
    g.transform = oldT
    // center label = album cover, rotating
    val lr = r * 0.44f
    val oldT2 = g.transform; val clip = g.clip
    g.translate(cx.toDouble(), cy.toDouble()); g.rotate(rot)
    g.clip = Ellipse2D.Float(-lr, -lr, lr * 2, lr * 2)
    val cover = song.cover
    if (cover != null) {
        val side = min(cover.width, cover.height)
        g.drawImage(cover, (-lr).roundToInt(), (-lr).roundToInt(), lr.roundToInt(), lr.roundToInt(),
            (cover.width - side) / 2, (cover.height - side) / 2,
            (cover.width + side) / 2, (cover.height + side) / 2, null)
    } else {
        g.paint = RadialGradientPaint(Point2D.Float(-lr * 0.3f, -lr * 0.3f), lr * 1.3f,
            floatArrayOf(0f, 1f), arrayOf(Color(61, 64, 72), Color(23, 24, 28)))
        g.fillRect((-lr).roundToInt(), (-lr).roundToInt(), (lr * 2).roundToInt(), (lr * 2).roundToInt())
    }
    g.paint = RadialGradientPaint(Point2D.Float(-lr * 0.4f, -lr * 0.4f), lr * 1.4f,
        floatArrayOf(0f, 0.7f, 1f),
        arrayOf(argb(41, 255, 255, 255), argb(0, 255, 255, 255), argb(97, 0, 0, 0)))
    g.fillRect((-lr).roundToInt(), (-lr).roundToInt(), (lr * 2).roundToInt(), (lr * 2).roundToInt())
    g.transform = oldT2; g.clip = clip
    g.color = argb(140, 0, 0, 0); g.stroke = BasicStroke(r * 0.014f)
    g.draw(Ellipse2D.Float(cx - lr, cy - lr, lr * 2, lr * 2))
    g.color = argb(71, 255, 255, 255); g.stroke = BasicStroke(1.2f * u)
    g.draw(Ellipse2D.Float(cx - lr * 0.94f, cy - lr * 0.94f, lr * 1.88f, lr * 1.88f))
    g.color = Color(216, 216, 220)
    g.fill(Ellipse2D.Float(cx - r * 0.045f, cy - r * 0.045f, r * 0.09f, r * 0.09f))
    g.color = Color(58, 58, 64)
    g.fill(Ellipse2D.Float(cx - r * 0.02f, cy - r * 0.02f, r * 0.04f, r * 0.04f))
    // tonearm element removed
}
private fun drawTonearm(g: Graphics2D, cx: Float, cy: Float, r: Float, u: Float, accent: Color) {
    val px = cx + r * 1.10f; val py = cy - r * 1.04f
    val aN = -0.62; val rad = r * 0.93f
    val ex = cx + (cos(aN) * rad).toFloat(); val ey = cy + (sin(aN) * rad).toFloat()
    g.stroke = BasicStroke(r * 0.042f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    g.color = argb(90, 0, 0, 0)
    g.draw(java.awt.geom.Line2D.Float(px, py + 8f * u, ex, ey + 8f * u))
    g.color = Color(201, 204, 212)
    g.draw(java.awt.geom.Line2D.Float(px, py, ex, ey))
    g.stroke = BasicStroke(r * 0.015f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    g.color = argb(217, 255, 255, 255)
    g.draw(java.awt.geom.Line2D.Float(px, py - r * 0.013f, ex, ey - r * 0.013f))
    val oldT = g.transform
    g.translate(ex.toDouble(), ey.toDouble())
    g.rotate(atan2(ey - py, ex - px).toDouble() + Math.toRadians(25.8))
    g.color = Color(28, 29, 33)
    g.fill(RoundRectangle2D.Float(-r * 0.02f, -r * 0.045f, r * 0.17f, r * 0.09f, r * 0.06f, r * 0.06f))
    g.color = argb(89, 255, 255, 255); g.stroke = BasicStroke(1.2f * u)
    g.draw(RoundRectangle2D.Float(-r * 0.02f, -r * 0.045f, r * 0.17f, r * 0.09f, r * 0.06f, r * 0.06f))
    g.color = rgba(accent, 0.95)
    g.fillRect((r * 0.10f).roundToInt(), (-r * 0.045f).roundToInt(),
        (r * 0.035f).roundToInt(), (r * 0.09f).roundToInt())
    g.transform = oldT
    g.paint = RadialGradientPaint(Point2D.Float(px - r * 0.05f, py - r * 0.05f), r * 0.17f,
        floatArrayOf(0f, 0.6f, 1f),
        arrayOf(Color(240, 241, 244), Color(155, 160, 170), Color(85, 91, 102)))
    g.fill(Ellipse2D.Float(px - r * 0.155f, py - r * 0.155f, r * 0.31f, r * 0.31f))
    g.color = Color(34, 36, 42)
    g.fill(Ellipse2D.Float(px - r * 0.09f, py - r * 0.09f, r * 0.18f, r * 0.18f))
    g.color = Color(216, 219, 226)
    g.fill(Ellipse2D.Float(px - r * 0.035f, py - r * 0.035f, r * 0.07f, r * 0.07f))
}
/* ---- spectrum styles (Android parity): 0经典柱 1镜像柱 2波形线 3圆点
 * 4阶梯块 5霓虹线 6双色渐变柱 7环形波点. Every style stays inside the
 * classic envelope, so no layout changes: bottom band [baseY-maxH, baseY]
 * (classic: h-82u..h-46u, lyrics end h-96u), ring reach <= r+68u
 * (layouts reserve 72u). ---- */
private fun mixColor(a: Color, b: Color, f: Float, alpha: Double): Color {
    val t = f.coerceIn(0f, 1f)
    return Color((a.red + (b.red - a.red) * t).roundToInt(),
        (a.green + (b.green - a.green) * t).roundToInt(),
        (a.blue + (b.blue - a.blue) * t).roundToInt(),
        (alpha * 255).roundToInt().coerceIn(0, 255))
}
private fun smooth3(bars: FloatArray, wrap: Boolean): FloatArray {
    val n = bars.size; val out = FloatArray(n)
    for (i in 0 until n) {
        val l = if (i > 0) bars[i - 1] else if (wrap) bars[n - 1] else bars[i]
        val r = if (i < n - 1) bars[i + 1] else if (wrap) bars[0] else bars[i]
        out[i] = (l + bars[i] * 2f + r) / 4f
    }
    return out
}
/** Smooth open path through points (quadratic via midpoints). */
private fun smoothPath(xs: FloatArray, ys: FloatArray): Path2D.Float {
    val p = Path2D.Float(); val n = xs.size
    if (n == 0) return p
    p.moveTo(xs[0], ys[0])
    for (i in 1 until n - 1)
        p.quadTo(xs[i], ys[i], (xs[i] + xs[i + 1]) / 2f, (ys[i] + ys[i + 1]) / 2f)
    if (n > 1) p.lineTo(xs[n - 1], ys[n - 1])
    return p
}
/** Smooth closed path through points. */
private fun smoothClosedPath(xs: FloatArray, ys: FloatArray): Path2D.Float {
    val p = Path2D.Float(); val n = xs.size
    if (n == 0) return p
    p.moveTo((xs[n - 1] + xs[0]) / 2f, (ys[n - 1] + ys[0]) / 2f)
    for (i in 0 until n) {
        val j = (i + 1) % n
        p.quadTo(xs[i], ys[i], (xs[i] + xs[j]) / 2f, (ys[i] + ys[j]) / 2f)
    }
    p.closePath()
    return p
}

/** Spectrum in a horizontal band: x0..x0+width, top=baseY-maxH, bottom=baseY. */
private fun drawSpectrumBand(g: Graphics2D, x0: Float, width: Float, baseY: Float, maxH: Float,
                             bars: FloatArray, u: Float, style: Int,
                             accent: Color, accent2: Color) {
    val n = bars.size; val bw = width / n
    val glowScale = (maxH / (36f * u)).coerceIn(1f, 3f)
    fun colX(i: Int) = x0 + i * bw + bw / 2f
    when (style.coerceIn(0, 7)) {
        1 -> { // 镜像柱: bars mirrored around the band midline
            val midY = baseY - maxH / 2f
            g.color = argb(46, 255, 255, 255)
            g.fillRect(x0.roundToInt(), (midY - 0.75f * u).roundToInt(),
                width.roundToInt(), (1.5f * u).roundToInt().coerceAtLeast(1))
            for (i in 0 until n) {
                val half = max(2f * u, bars[i] * maxH / 2f)
                g.color = if (i % 7 == 0) rgba(accent, 0.9) else argb(140, 255, 255, 255)
                val bwBar = bw * 0.56f
                g.fill(RoundRectangle2D.Float(colX(i) - bwBar / 2f, midY - half,
                    bwBar, half * 2f, 4f * u, 4f * u))
            }
        }
        2, 5 -> { // 波形线 / 霓虹线: smooth wave through bar tops
            val xs = FloatArray(n) { colX(it) }
            val ys = FloatArray(n) { baseY - max(2f * u, bars[it] * maxH) }
            val path = smoothPath(xs, ys)
            if (style == 2) {
                val fill = Path2D.Float(path)
                fill.lineTo(xs[n - 1], baseY); fill.lineTo(xs[0], baseY); fill.closePath()
                g.color = rgba(accent, 0.16); g.fill(fill)
                g.stroke = BasicStroke((maxH * 0.045f).coerceIn(2.5f * u, 7f * u),
                    BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = rgba(mixWhite(accent, 0.25), 0.92); g.draw(path)
            } else {
                for ((wMul, a) in listOf(9f to 0.16, 5.5f to 0.32)) {
                    g.stroke = BasicStroke(wMul * u * glowScale,
                        BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g.color = rgba(accent, a); g.draw(path)
                }
                g.stroke = BasicStroke(2.4f * u * glowScale,
                    BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = rgba(mixWhite(accent, 0.55), 0.97); g.draw(path)
                for (i in 0 until n step 7) { // glow beads on the line
                    val dr = 3.2f * u * glowScale
                    g.color = rgba(accent, 0.35)
                    g.fill(Ellipse2D.Float(xs[i] - dr * 1.8f, ys[i] - dr * 1.8f, dr * 3.6f, dr * 3.6f))
                    g.color = rgba(mixWhite(accent, 0.6), 0.95)
                    g.fill(Ellipse2D.Float(xs[i] - dr / 2f, ys[i] - dr / 2f, dr, dr))
                }
            }
        }
        3 -> { // 圆点: one dot per column at bar height, size/alpha by value
            for (i in 0 until n) {
                val v = bars[i]
                val dr = bw * 0.30f * (0.55f + 0.65f * v)
                val cy = (baseY - max(dr, v * maxH)).coerceAtLeast(baseY - maxH + dr)
                g.color = mixColor(Color.WHITE, accent, v, 0.5 + 0.5 * v)
                g.fill(Ellipse2D.Float(colX(i) - dr, cy - dr, dr * 2f, dr * 2f))
                g.color = argb(56, 255, 255, 255) // faint baseline dot
                val br = max(1.2f * u, bw * 0.07f)
                g.fill(Ellipse2D.Float(colX(i) - br, baseY - br, br * 2f, br * 2f))
            }
        }
        4 -> { // 阶梯块: quantized stacked blocks (LED steps)
            val steps = 6; val segH = maxH / steps
            for (i in 0 until n) {
                val lit = (bars[i] * steps).roundToInt().coerceIn(1, steps)
                val bwBar = bw * 0.62f
                for (s in 0 until lit) {
                    g.color = mixColor(Color.WHITE, accent, s.toFloat() / (steps - 1),
                        if (s == lit - 1) 0.95 else 0.45 + 0.4 * s / steps)
                    g.fill(RoundRectangle2D.Float(colX(i) - bwBar / 2f,
                        baseY - (s + 1) * segH + segH * 0.16f,
                        bwBar, segH * 0.68f, 2.5f * u, 2.5f * u))
                }
            }
        }
        6 -> { // 双色渐变柱: vertical accent2 -> accent gradient bars
            for (i in 0 until n) {
                val bh = max(3f * u, bars[i] * maxH)
                val bwBar = bw * 0.56f; val x = colX(i) - bwBar / 2f
                g.paint = GradientPaint(x, baseY, rgba(accent2, 0.85),
                    x, baseY - bh, rgba(accent, 0.95))
                g.fill(RoundRectangle2D.Float(x, baseY - bh, bwBar, bh, 4f * u, 4f * u))
            }
        }
        7 -> { // 环形波点 (band form): smoothed dual-color dot wave
            val sm = smooth3(smooth3(bars, false), false)
            val xs = FloatArray(n) { colX(it) }
            val ys = FloatArray(n) { baseY - max(3f * u, sm[it] * maxH) }
            g.stroke = BasicStroke(1.6f * u * glowScale,
                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.color = argb(64, 255, 255, 255); g.draw(smoothPath(xs, ys))
            for (i in 0 until n) {
                val dr = (bw * 0.34f * (0.6f + 0.7f * sm[i])).coerceAtMost(maxH * 0.16f)
                val cy = ys[i].coerceIn(baseY - maxH + dr, baseY - dr)
                g.color = mixColor(accent, accent2, i.toFloat() / max(1, n - 1), 0.92)
                g.fill(Ellipse2D.Float(xs[i] - dr, cy - dr, dr * 2f, dr * 2f))
            }
        }
        else -> { // 0 经典柱 (original)
            for (i in 0 until n) {
                val bh = max(3f * u, bars[i] * maxH)
                g.color = if (i % 7 == 0) rgba(accent, 0.9) else argb(128, 255, 255, 255)
                val bwBar = bw * 0.56f
                g.fill(RoundRectangle2D.Float(colX(i) - bwBar / 2f, baseY - bh,
                    bwBar, bh, 4f * u, 4f * u))
            }
        }
    }
}

private fun drawRingSpectrum(g: Graphics2D, cx: Float, cy: Float, r: Float, t: Double, u: Float,
                             style: Int, accent: Color, accent2: Color, spectrum: FloatArray?) {
    val n = 72; val bars = spectrumBars(n, t, spectrum)
    val inner = r + 10f * u
    fun ang(i: Int) = i.toFloat() / n * 2 * PI.toFloat() - (PI / 2).toFloat()
    fun pt(i: Int, rad: Float) = (cx + cos(ang(i)) * rad) to (cy + sin(ang(i)) * rad)
    fun len(i: Int) = (6 + bars[i] * 52) * u
    when (style.coerceIn(0, 7)) {
        1 -> { // 镜像柱: radial bars mirrored around mid radius r+39u
            val midR = r + 39f * u
            g.stroke = BasicStroke(3.2f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            for (i in 0 until n) {
                val half = len(i) / 2f
                val (x1, y1) = pt(i, midR - half); val (x2, y2) = pt(i, midR + half)
                g.color = if (i % 6 == 0) rgba(accent, 0.85) else argb(140, 255, 255, 255)
                g.draw(java.awt.geom.Line2D.Float(x1, y1, x2, y2))
            }
            g.stroke = BasicStroke(1.4f * u)
            g.color = argb(46, 255, 255, 255)
            g.draw(Ellipse2D.Float(cx - midR, cy - midR, midR * 2f, midR * 2f))
        }
        2, 5 -> { // 波形线 / 霓虹线: closed wave ring
            val xs = FloatArray(n); val ys = FloatArray(n)
            for (i in 0 until n) { val (x, y) = pt(i, inner + len(i)); xs[i] = x; ys[i] = y }
            val path = smoothClosedPath(xs, ys)
            if (style == 2) {
                g.stroke = BasicStroke(6f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = rgba(accent, 0.18); g.draw(path)
                g.stroke = BasicStroke(2.8f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = rgba(mixWhite(accent, 0.25), 0.92); g.draw(path)
            } else {
                for ((wMul, a) in listOf(10f to 0.15, 6f to 0.30)) {
                    g.stroke = BasicStroke(wMul * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g.color = rgba(accent, a); g.draw(path)
                }
                g.stroke = BasicStroke(2.6f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = rgba(mixWhite(accent, 0.55), 0.97); g.draw(path)
                for (i in 0 until n step 6) {
                    val dr = 3f * u
                    g.color = rgba(mixWhite(accent, 0.6), 0.95)
                    g.fill(Ellipse2D.Float(xs[i] - dr / 2f, ys[i] - dr / 2f, dr, dr))
                }
            }
        }
        3 -> { // 圆点: dot at each bar tip
            for (i in 0 until n) {
                val dr = (3f + 4f * bars[i]) * u
                val (x, y) = pt(i, inner + len(i) - dr)
                g.color = mixColor(Color.WHITE, accent, bars[i], 0.55 + 0.45 * bars[i])
                g.fill(Ellipse2D.Float(x - dr, y - dr, dr * 2f, dr * 2f))
            }
        }
        4 -> { // 阶梯块: quantized radial segments
            val steps = 5; val step = 58f * u / steps
            g.stroke = BasicStroke(4.5f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            for (i in 0 until n) {
                val lit = (bars[i] * steps).roundToInt().coerceIn(1, steps)
                for (s in 0 until lit) {
                    val r1 = inner + s * step; val r2 = r1 + step * 0.62f
                    val (x1, y1) = pt(i, r1); val (x2, y2) = pt(i, r2)
                    g.color = mixColor(Color.WHITE, accent, s.toFloat() / (steps - 1),
                        if (s == lit - 1) 0.95 else 0.45 + 0.4 * s / steps)
                    g.draw(java.awt.geom.Line2D.Float(x1, y1, x2, y2))
                }
            }
        }
        6 -> { // 双色渐变柱: bars color-lerped accent -> accent2 around the ring
            g.stroke = BasicStroke(3.6f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            for (i in 0 until n) {
                val f = ((1.0 - cos(ang(i).toDouble() + PI / 2)) / 2.0).toFloat()
                val (x1, y1) = pt(i, inner); val (x2, y2) = pt(i, inner + len(i))
                g.color = mixColor(accent, accent2, f, 0.9)
                g.draw(java.awt.geom.Line2D.Float(x1, y1, x2, y2))
            }
        }
        7 -> { // 环形波点: smoothed dot wave around the ring + faint inner dots
            val sm = smooth3(smooth3(bars, true), true)
            for (i in 0 until n step 2) {
                val (x, y) = pt(i, r + 14f * u); val dr = 1.6f * u
                g.color = argb(80, 255, 255, 255)
                g.fill(Ellipse2D.Float(x - dr, y - dr, dr * 2f, dr * 2f))
            }
            for (i in 0 until n) {
                val dr = (2.5f + 4.5f * sm[i]) * u
                val rad = (r + 39f * u + (sm[i] - 0.5f) * 44f * u)
                    .coerceIn(inner + dr, r + 68f * u - dr)
                val (x, y) = pt(i, rad)
                val f = ((1.0 - cos(ang(i).toDouble() + PI / 2)) / 2.0).toFloat()
                g.color = mixColor(accent, accent2, f, 0.92)
                g.fill(Ellipse2D.Float(x - dr, y - dr, dr * 2f, dr * 2f))
            }
        }
        else -> { // 0 经典柱 (original)
            g.stroke = BasicStroke(3.2f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            for (i in 0 until n) {
                val (x1, y1) = pt(i, inner); val (x2, y2) = pt(i, inner + len(i))
                g.color = if (i % 6 == 0) rgba(accent, 0.85) else argb(140, 255, 255, 255)
                g.draw(java.awt.geom.Line2D.Float(x1, y1, x2, y2))
            }
        }
    }
}
private fun drawBottomSpectrum(g: Graphics2D, w: Int, h: Int, t: Double, u: Float, pad: Float,
                               style: Int, accent: Color, accent2: Color, spectrum: FloatArray?) {
    val bars = spectrumBars(56, t, spectrum)
    drawSpectrumBand(g, pad, w - pad * 2, h - 46f * u, 36f * u, bars, u, style, accent, accent2)
}

/* ---- scrolling bilingual lyrics with karaoke word fill (Android drawLyrics) ---- */
private fun drawLyrics(g: Graphics2D, song: Song, t: Double, cx: Float, cyIn: Float, maxWIn: Float,
                       u: Float, alignLeft: Boolean, topBoundIn: Float, bottomBoundIn: Float,
                       st: DStyle, accent: Color, serif: Boolean = false,
                       alignRight: Boolean = false) {
    val align = when { alignLeft -> TAlign.LEFT; alignRight -> TAlign.RIGHT; else -> TAlign.CENTER }
    val maxW = safeTextW(maxWIn)
    // hard bounds: never over cover/title above, never into portrait
    // watermark/time band or bottom progress/spectrum below
    val spectrumBelow = st.showSpectrum && st.template !in noBottomSpectrum &&
        !(st.template == 0 && st.layout != 0)
    val topBound = max(topBoundIn, safeTop(u))
    val bottomBound = min(bottomBoundIn,
        if (framePortrait) safeBottom(u) else frameH - (if (spectrumBelow) 96f else 64f) * u)
    if (song.cues.isEmpty()) {
        val font = fontFor(st, serif, 500, 27f * u)
        textMid(g, truncate(g, font,
            if (song.title.isNotEmpty()) "歌词还没抓到，可在第 2 步手动填" else "", maxW),
            cx, clampBlockCy(cyIn, 36f * u, u), font, argb(140, 255, 255, 255), align)
        return
    }
    val idx = max(0, cueAt(song, t)) // intro holds first lyric
    run {
        val dt = if (lyricLastT >= 0) (t - lyricLastT) * 1000 else 16.7
        if (abs(lyricAnim - idx) > 3 || dt < 0 || dt > 1000) lyricAnim = idx.toDouble()
        val f = 1 - exp(-dt.coerceIn(1.0, 100.0) / 130.0) // exponential ease, no linear scroll
        lyricAnim += (idx - lyricAnim) * f
        if (abs(idx - lyricAnim) < 0.002) lyricAnim = idx.toDouble()
    }
    lyricLastT = t
    val center = st.template == 0 && st.layout == 2
    // auto-scale base size by available height: worst block (2 main + 2 sub
    // lines, ~4.45x base) must fit the column with room to breathe
    val availH = max(60f * u, bottomBound - topBound)
    val baseSize = min((if (center) 42f else 44f) * u * st.fontScale, availH * 0.20f)
        .coerceAtLeast(18f * u)
    val (layouts, centers) = lyricLayouts(g, song, maxW, u, baseSize, center, st, serif)
    // clamp cy so the current block itself sits inside [topBound,bottomBound]
    val curH = (if (idx in layouts.indices) layouts[idx].h else layouts.maxOf { it.h })
    val cy = if (curH <= availH) cyIn.coerceIn(topBound + curH / 2f, bottomBound - curH / 2f)
             else (topBound + bottomBound) / 2f
    val a0 = lyricAnim.coerceIn(0.0, (song.cues.size - 1).toDouble())
    val i0 = floor(a0).toInt(); val frac = (a0 - i0).toFloat()
    val scroll = centers[i0] + if (i0 + 1 < song.cues.size) (centers[i0 + 1] - centers[i0]) * frac else 0f
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4

    // hard clip to the lyric column x [topBound,bottomBound]: scrolling
    // neighbours can never paint over the cover/title above or the
    // watermark/time/progress/spectrum below
    val savedClip = g.clip; val savedTransform = g.transform
    val clipX = when (align) {
        TAlign.LEFT -> cx - 24f * u
        TAlign.RIGHT -> cx - maxW - 8f * u
        TAlign.CENTER -> cx - maxW / 2f - 8f * u
    }
    g.clip(Rectangle2D.Float(clipX, topBound, maxW + 16f * u, max(0f, bottomBound - topBound)))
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
        val oldT = g.transform
        g.translate(cx.toDouble(), y.toDouble()); g.scale(scale.toDouble(), scale.toDouble())
        val top = -lay.h / 2
        if (alignLeft && ad < 0.6) {
            g.color = rgba(accent, 0.95 * (1 - ad / 0.6))
            g.fill(RoundRectangle2D.Float(-20f * u, top + 4f * u, 4.5f * u, lay.h - 8f * u,
                5f * u, 5f * u))
        }
        val mainFont = fontFor(st, serif, if (isCur) 900 else 700, lay.mainSize)
        var prog = 0.0
        if (isCur && st.karaoke) {
            val cue = song.cues[k]
            if (!st.transFirst && cue.words.isNotEmpty()) {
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
        val widths = lay.mainLines.map { measure(g, mainFont, it) }
        var fillW = (prog * widths.sum()).toFloat()
        lay.mainLines.forEachIndexed { li, line ->
            val ly = top + lay.mainLH * (li + 0.5f)
            textMid(g, line, 0f, ly, mainFont, argb((alpha * 255).roundToInt(), 255, 255, 255),
                align, shadow = argb(184, 0, 0, 0),
                shadowR = (if (isCur) 15f else 7f) * u, shadowDy = 2f * u)
            if (isCur && fillW > 0) {
                val lineFill = fillW.coerceIn(0f, widths[li]); fillW -= widths[li]
                if (lineFill > 0) {
                    val clip = g.clip
                    val x0 = when (align) {
                        TAlign.LEFT -> 0f; TAlign.RIGHT -> -widths[li]; TAlign.CENTER -> -widths[li] / 2
                    }
                    g.clip(Rectangle2D.Float(x0 - 2f * u, ly - lay.mainLH / 2,
                        lineFill + 4f * u, lay.mainLH)) // intersect, keep hard clip
                    val fc = mixWhite(accent, 0.42)
                    textMid(g, line, 0f, ly, mainFont,
                        Color(fc.red, fc.green, fc.blue, (alpha * 255).roundToInt()), align,
                        shadow = rgba(accent, 0.55), shadowR = 16f * u, shadowDy = 2f * u)
                    g.clip = clip
                }
            }
        }
        if (lay.subLines.isNotEmpty()) {
            val subFont = fontFor(st, serif, 500, lay.subSize)
            val subTop = top + lay.mainLines.size * lay.mainLH + 10f * u
            lay.subLines.forEachIndexed { li, line ->
                textMid(g, line, 0f, subTop + lay.subLH * (li + 0.5f), subFont,
                    argb((alpha * 0.86 * 255).roundToInt(), 255, 255, 255), align,
                    shadow = argb(179, 0, 0, 0), shadowR = 8f * u, shadowDy = 1.5f * u)
            }
        }
        g.transform = oldT
    }
    g.transform = savedTransform; g.clip = savedClip
}

/* ---- template chrome: watermark / progress / time / bottom spectrum ---- */
private fun drawTemplateChrome(g: Graphics2D, w: Int, h: Int, song: Song, time: Double,
                               st: DStyle, accent: Color, accent2: Color, u: Float, spectrum: FloatArray?) {
    val portrait = h > w; val pad = 52f * u
    val light = st.template in listOf(17, 19, 22) // brat / notes / crayon: dark chrome
    if (st.watermark.isNotBlank()) {
        val font = fontFor(st, false, 500, 22f * u)
        val color = if (light) argb(150, 0, 0, 0) else argb(158, 255, 255, 255)
        if (st.template == 35 || st.template == 36) textMid(g, st.watermark, w / 2f, pad + 10f * u, font, argb(120, 255, 255, 255), TAlign.CENTER)
        else if (portrait) textMid(g, truncate(g, font, st.watermark, w * 0.42f), w - pad, h * 0.755f, font, color, TAlign.RIGHT)
        else textMid(g, st.watermark, w - pad, pad + 16f * u, font, color, TAlign.RIGHT)
    }
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
    val prog = if (dur > 0) min(1.0, time / dur) else 0.0
    g.color = if (light) argb(40, 0, 0, 0) else argb(46, 255, 255, 255)
    g.fillRect(0, (h - 4f * u).roundToInt(), w, (4f * u).roundToInt().coerceAtLeast(1))
    g.color = rgba(accent, 0.95)
    g.fillRect(0, (h - 4f * u).roundToInt(), (w * prog).roundToInt(), (4f * u).roundToInt().coerceAtLeast(1))
    val timeFont = fontFor(st, false, 500, 21f * u)
    val timeColor = if (light) argb(160, 0, 0, 0) else argb(184, 255, 255, 255)
    if (st.template == 34 || st.template == 35 || st.template == 36) { /* 页码/HUD 替代时间行 */ }
    else if (portrait) textMid(g, "${fmtTime(time)} / ${fmtTime(dur)}", pad, h * 0.755f, timeFont, timeColor, TAlign.LEFT)
    else textMid(g, "${fmtTime(time)} / ${fmtTime(dur)}", w - pad, h - 30f * u, timeFont, timeColor, TAlign.RIGHT)
    if (st.showSpectrum && st.template !in noBottomSpectrum)
        drawBottomSpectrum(g, w, h, time, u, pad, st.spectrumStyle, accent, accent2, spectrum)
}



/** 深蓝夜幕 (34) helpers — Android drawNightBg/Disc/Label mirror. */
private fun drawNightBg(g: Graphics2D, w: Int, h: Int, time: Double) {
    g.paint = java.awt.LinearGradientPaint(0f, 0f, 0f, h.toFloat(),
        floatArrayOf(0f, 0.55f, 1f),
        arrayOf(Color(7, 11, 24), Color(10, 18, 38), Color(4, 6, 14)))
    g.fillRect(0, 0, w, h)
    val breathe = 0.85 + 0.15 * sin(time * 0.35)
    g.paint = java.awt.RadialGradientPaint(w * 0.78f, h * 0.42f, max(w, h) * 0.52f,
        floatArrayOf(0f, 1f),
        arrayOf(argb((52 * breathe).roundToInt(), 46, 92, 180), argb(0, 46, 92, 180)))
    g.fillRect(0, 0, w, h)
    g.paint = java.awt.RadialGradientPaint(w * 0.22f, h * 0.62f, max(w, h) * 0.46f,
        floatArrayOf(0f, 1f), arrayOf(argb(30, 30, 58, 120), argb(0, 30, 58, 120)))
    g.fillRect(0, 0, w, h)
}
private fun drawNightDisc(g: Graphics2D, cx: Float, cy: Float, vr: Float, time: Double, u: Float, song: Song) {
    for ((rr, a) in listOf(1.34f to 26, 1.22f to 40, 1.12f to 58)) {
        g.paint = java.awt.RadialGradientPaint(cx, cy, vr * rr,
            floatArrayOf(0.72f, 1f), arrayOf(argb(a, 64, 120, 210), argb(0, 64, 120, 210)))
        g.fill(Ellipse2D.Float(cx - vr * rr, cy - vr * rr, vr * rr * 2, vr * rr * 2))
    }
    g.color = Color(8, 14, 30)
    g.fill(Ellipse2D.Float(cx - vr * 1.045f, cy - vr * 1.045f, vr * 2.09f, vr * 2.09f))
    val clip = g.clip; val oldT = g.transform
    g.clip = Ellipse2D.Float(cx - vr, cy - vr, vr * 2, vr * 2)
    g.rotate(Math.toRadians(time * 6.0 % 360.0), cx.toDouble(), cy.toDouble())
    val cover = song.cover
    if (cover != null) {
        val side = min(cover.width, cover.height)
        g.drawImage(cover, (cx - vr * 1.02f).roundToInt(), (cy - vr * 1.02f).roundToInt(),
            (cx + vr * 1.02f).roundToInt(), (cy + vr * 1.02f).roundToInt(),
            (cover.width - side) / 2, (cover.height - side) / 2,
            (cover.width + side) / 2, (cover.height + side) / 2, null)
    } else {
        g.paint = java.awt.LinearGradientPaint(cx - vr, cy - vr, cx + vr, cy + vr,
            floatArrayOf(0f, 1f), arrayOf(Color(24, 48, 96), Color(8, 16, 40)))
        g.fillRect((cx - vr).roundToInt(), (cy - vr).roundToInt(),
            (vr * 2).roundToInt(), (vr * 2).roundToInt())
    }
    g.transform = oldT; g.clip = clip
    g.paint = java.awt.RadialGradientPaint(cx, cy, vr,
        floatArrayOf(0.55f, 1f), arrayOf(argb(18, 10, 24, 64), argb(96, 4, 8, 24)))
    g.fill(Ellipse2D.Float(cx - vr, cy - vr, vr * 2, vr * 2))
    g.color = argb(120, 140, 180, 240); g.stroke = BasicStroke(1.6f * u)
    g.draw(Ellipse2D.Float(cx - vr, cy - vr, vr * 2, vr * 2))
    g.color = argb(200, 220, 235, 255)
    g.fill(Ellipse2D.Float(cx - 3.2f * u, cy - 3.2f * u, 6.4f * u, 6.4f * u))
}
private fun nightLabel(g: Graphics2D, st: DStyle, text: String, x: Float, y: Float, u: Float,
                       maxW: Float, align: TAlign, alpha: Int = 190) {
    if (text.isBlank()) return
    val font = fontFor(st, false, 500, 17f * u)
        .deriveFont(mapOf(java.awt.font.TextAttribute.TRACKING to 0.32f))
    textMid(g, truncate(g, font, text, maxW), x, y, font, argb(alpha, 168, 196, 235), align)
}


/** 夜海 dB (35) analysis: BPM estimate from lyric phrase grid, energy from
 *  spectrum envelope, mood from current lyric — background animation is
 *  driven by lyric imagery + genre energy, not a fixed picture. */
fun seaEstBpm(song: Song): Int {
    val gaps = song.cues.zipWithNext { a, b -> b.t - a.t }.filter { it in 0.8..8.0 }.sorted()
    if (gaps.isEmpty()) return 128
    val med = gaps[gaps.size / 2]
    var bpm = 60.0 / med * 4 // a lyric phrase ~= 4 beats
    while (bpm < 70) bpm *= 2
    while (bpm > 170) bpm /= 2
    return bpm.roundToInt()
}
private fun seaEnergy(spectrum: FloatArray?, time: Double): Double {
    val amp = if (spectrum != null && spectrum.isNotEmpty())
        (spectrum.average() * 2.2).coerceIn(0.0, 1.4) else 0.55 + 0.25 * sin(time * 0.23)
    return (0.25 + amp * 0.65).coerceIn(0.15, 1.0)
}
private fun seaMood(song: Song, idx: Int): Int { // 0 sea 1 moon/star 2 rain 3 love/warm 4 fire/drive
    val cue = song.cues.getOrNull(max(0, idx)) ?: return 0
    val t = (cue.en + " " + cue.zh).lowercase()
    return when {
        listOf("fire", "burn", "run", "fast", "drive", "火", "跑", "冲").any { t.contains(it) } -> 4
        listOf("love", "heart", "kiss", "爱", "心").any { t.contains(it) } -> 3
        listOf("rain", "tear", "cry", "雨", "泪", "哭").any { t.contains(it) } -> 2
        listOf("moon", "star", "night", "dream", "月", "星", "夜", "梦").any { t.contains(it) } -> 1
        else -> 0
    }
}
/** Procedural night-sea scene: stars, full moon, sea, ripples, paper boat.
 *  Push-in/drift/ripple/glow speed follow energy; tint follows lyric mood. */
/** Scene auto-pick by genre/lyric imagery: 0 night-sea 1 festive 2 black-gold 3 sketch-invert.
 *  Accent colour is taken from the background scene. */
fun seaScene(song: Song): Pair<Int, Color> {
    val t = (song.title + " " + song.artist + " " + song.cues.take(12).joinToString(" ") { it.en + it.zh }).lowercase()
    return when {
        listOf("christmas", "santa", "jingle", "圣诞", "铃铛", "雪人").any { t.contains(it) } ->
            1 to Color(255, 150, 190)
        listOf("gold", "king", "money", "rich", "金", "王", "钱").any { t.contains(it) } ->
            2 to Color(235, 195, 110)
        listOf("dark", "aggressive", "rage", "phonk", "压迫", "狂", "怒").any { t.contains(it) } ->
            3 to Color(90, 220, 210)
        else -> 0 to Color(150, 205, 255)
    }
}
private fun drawSeaBg(g: Graphics2D, w: Int, h: Int, time: Double, energy: Double, mood: Int, u: Float,
                      scene: Int = 0) {
    val tints = listOf(Color(46, 92, 180), Color(90, 140, 220), Color(70, 110, 170),
        Color(120, 110, 190), Color(90, 90, 200))
    val tint = tints[mood.coerceIn(0, 4)]
    g.paint = java.awt.LinearGradientPaint(0f, 0f, 0f, h.toFloat(), floatArrayOf(0f, 0.58f, 1f),
        arrayOf(Color(4, 8, 20), Color(8, 18, 42), Color(3, 6, 16)))
    g.fillRect(0, 0, w, h)
    // stars (deterministic), twinkle faster with energy
    var seed = 1234567
    fun rnd(): Double { seed = (seed * 1103515245 + 12345) and 0x7fffffff; return seed / 2147483647.0 }
    for (i in 0 until 150) {
        val x = rnd() * w; val y = rnd() * h * 0.55
        val tw = 0.35 + 0.65 * abs(sin(time * (0.6 + energy) + i * 1.7))
        g.color = argb((150 * tw).roundToInt(), 200, 225, 255)
        val r = (0.8 + rnd() * 1.6) * u
        g.fill(Ellipse2D.Float((x - r).toFloat(), (y - r).toFloat(), (r * 2).toFloat(), (r * 2).toFloat()))
    }
    // moon with slow push-in (scale breathes with energy)
    val push = 1.0 + 0.05 * energy * sin(time * 0.11) + 0.03 * energy
    val mx = w * 0.70f; val my = h * 0.30f; val mr = (h * 0.148f * push).toFloat()
    g.paint = java.awt.RadialGradientPaint(mx, my, mr * 2.6f, floatArrayOf(0f, 1f),
        arrayOf(argb((70 + 60 * energy).roundToInt(), tint.red, tint.green, tint.blue),
            argb(0, tint.red, tint.green, tint.blue)))
    g.fill(Ellipse2D.Float(mx - mr * 2.6f, my - mr * 2.6f, mr * 5.2f, mr * 5.2f))
    g.paint = java.awt.RadialGradientPaint(mx - mr * 0.3f, my - mr * 0.3f, mr * 1.4f,
        floatArrayOf(0f, 1f), arrayOf(Color(245, 250, 255), Color(178, 205, 238)))
    g.fill(Ellipse2D.Float(mx - mr, my - mr, mr * 2, mr * 2))
    g.color = argb(36, 120, 160, 210)
    for ((dx, dy, rr) in listOf(Triple(-0.3f, -0.1f, 0.16f), Triple(0.25f, 0.3f, 0.12f), Triple(0.05f, -0.45f, 0.09f)))
        g.fill(Ellipse2D.Float(mx + dx * mr - rr * mr, my + dy * mr - rr * mr, rr * mr * 2, rr * mr * 2))
    // sea
    val horizon = h * 0.58f
    g.paint = java.awt.LinearGradientPaint(0f, horizon, 0f, h.toFloat(), floatArrayOf(0f, 1f),
        arrayOf(Color(10, 26, 58), Color(3, 7, 18)))
    g.fillRect(0, horizon.roundToInt(), w, h - horizon.roundToInt())
    // moon reflection shimmer
    for (i in 0 until 26) {
        val yy = horizon + (h - horizon) * i / 26f
        val ww = mr * (0.5f + i * 0.05f) * (0.7f + 0.3f * sin(time * (1 + energy * 2) + i * 1.3).toFloat())
        g.color = argb((70 * (1 - i / 26f) * (0.5 + energy)).roundToInt(), 170, 205, 245)
        g.fillRoundRect((mx - ww / 2).roundToInt(), yy.roundToInt(), ww.roundToInt(),
            max(1, (2.2f * u).roundToInt()), 4, 4)
    }
    // ripples expanding from boat, speed/radius with energy (drop = wider)
    val boatX = w * (0.42f + 0.05f * sin(time * 0.07).toFloat())
    val boatY = h * 0.745f + sin(time * (0.5 + energy * 0.7)).toFloat() * 5f * u
    g.stroke = BasicStroke(1.6f * u)
    for (k in 0 until 4) {
        val ph = ((time * (0.10 + energy * 0.16) + k * 0.25) % 1.0)
        val rw = (30 + ph * (160 + 220 * energy)) * u; val rh = rw * 0.16f
        g.color = argb((110 * (1 - ph)).roundToInt(), 140, 190, 240)
        g.draw(Ellipse2D.Float((boatX - rw).toFloat(), (boatY + 14f * u - rh).toFloat(),
            (rw * 2).toFloat(), (rh * 2).toFloat()))
    }
    // paper boat (simple origami silhouette, drifts + bobs)
    val bs = 46f * u * (1f + 0.1f * energy.toFloat())
    val boat = java.awt.geom.Path2D.Float()
    boat.moveTo(boatX - bs, boatY); boat.lineTo(boatX + bs, boatY)
    boat.lineTo(boatX + bs * 0.45f, boatY + bs * 0.34f); boat.lineTo(boatX - bs * 0.45f, boatY + bs * 0.34f)
    boat.closePath()
    g.color = argb(235, 232, 242, 255); g.fill(boat)
    val sail = java.awt.geom.Path2D.Float()
    sail.moveTo(boatX, boatY - bs * 0.95f); sail.lineTo(boatX + bs * 0.55f, boatY)
    sail.lineTo(boatX - bs * 0.1f, boatY); sail.closePath()
    g.color = argb(210, 205, 228, 252); g.fill(sail)
    val sail2 = java.awt.geom.Path2D.Float()
    sail2.moveTo(boatX - bs * 0.08f, boatY - bs * 0.7f); sail2.lineTo(boatX - bs * 0.55f, boatY)
    sail2.lineTo(boatX - bs * 0.08f, boatY); sail2.closePath()
    g.color = argb(170, 180, 212, 242); g.fill(sail2)
    // fog bands drifting (depth layer), sea sparkle, vignette
    for (k in 0 until 3) {
        val fy = h * (0.52f + k * 0.09f) + sin(time * 0.05 + k * 2.1).toFloat() * 8f * u
        val fx = w * (0.3f + 0.25f * k) + sin(time * (0.02 + energy * 0.03) + k).toFloat() * w * 0.05f
        g.paint = java.awt.RadialGradientPaint(fx, fy, w * 0.34f, floatArrayOf(0f, 1f),
            arrayOf(argb(26, 150, 190, 235), argb(0, 150, 190, 235)))
        g.fill(Ellipse2D.Float(fx - w * 0.34f, fy - h * 0.07f, w * 0.68f, h * 0.14f))
    }
    var seed2 = 987654
    fun rnd2(): Double { seed2 = (seed2 * 1103515245 + 12345) and 0x7fffffff; return seed2 / 2147483647.0 }
    for (i in 0 until 90) {
        val x = rnd2() * w; val y = horizon + rnd2() * (h - horizon) * 0.8
        val tw = abs(sin(time * (0.8 + energy * 1.6) + i * 2.3))
        g.color = argb((90 * tw).roundToInt(), 170, 210, 250)
        val len = (4 + rnd2() * 14) * u
        g.fillRoundRect((x - len / 2).roundToInt(), y.roundToInt(), len.roundToInt(),
            max(1, (1.4f * u).roundToInt()), 3, 3)
    }
    when (scene) {
        1 -> { // festive: pink glow, tree silhouette, bell dots
            g.paint = java.awt.RadialGradientPaint(w * 0.5f, h * 0.42f, w * 0.5f, floatArrayOf(0f, 1f),
                arrayOf(argb(60, 255, 120, 170), argb(0, 255, 120, 170)))
            g.fillRect(0, 0, w, h)
            g.color = argb(200, 10, 24, 20)
            for (k in 0 until 3) {
                val tw2 = w * (0.10f + k * 0.045f); val ty = h * (0.30f + k * 0.13f)
                val tri = java.awt.geom.Path2D.Float()
                tri.moveTo(w * 0.16f, ty - h * 0.16f); tri.lineTo(w * 0.16f + tw2, ty + h * 0.10f)
                tri.lineTo(w * 0.16f - tw2, ty + h * 0.10f); tri.closePath(); g.fill(tri)
            }
            for (i in 0 until 26) {
                val a = i * 2.4 + time * 0.2
                g.color = argb(200, 255, 190, 215)
                g.fill(Ellipse2D.Float(w * 0.16f + cos(a).toFloat() * w * 0.07f - 3f * u,
                    h * (0.30f + (i % 8) * 0.045f) - 3f * u, 6f * u, 6f * u))
            }
        }
        2 -> { // black-gold: gold ring vinyl over moon
            g.color = argb(220, 20, 16, 8)
            g.fill(Ellipse2D.Float(mx - mr * 1.12f, my - mr * 1.12f, mr * 2.24f, mr * 2.24f))
            g.stroke = BasicStroke(2.4f * u); g.color = argb(230, 235, 195, 110)
            for (rr in listOf(1.12f, 0.88f, 0.64f, 0.4f))
                g.draw(Ellipse2D.Float(mx - mr * rr, my - mr * rr, mr * rr * 2, mr * rr * 2))
            g.color = argb(255, 235, 195, 110)
            g.fill(Ellipse2D.Float(mx - 5f * u, my - 5f * u, 10f * u, 10f * u))
        }
        3 -> { // sketch -> drop invert teal + magenta flash on energy peaks
            if (energy > 0.62) {
                g.color = argb((40 + 60 * energy).roundToInt(), 0, 60, 66); g.fillRect(0, 0, w, h)
                if (sin(time * 9.0) > 0.86) { g.color = argb(46, 255, 40, 180); g.fillRect(0, 0, w, h) }
            } else {
                g.color = argb(52, 210, 214, 220); g.fillRect(0, 0, w, h)
                g.stroke = BasicStroke(1.2f * u); g.color = argb(70, 30, 34, 44)
                for (i in 0 until 12) {
                    val y = h * (0.12f + i * 0.06f) + sin(time * 0.3 + i).toFloat() * 6f * u
                    g.drawLine((w * 0.06f).roundToInt(), y.roundToInt(), (w * 0.94f).roundToInt(),
                        (y + sin(i * 1.7).toFloat() * 18f * u).roundToInt())
                }
            }
        }
    }
    g.paint = java.awt.RadialGradientPaint(w / 2f, h / 2f, max(w, h) * 0.72f,
        floatArrayOf(0.62f, 1f), arrayOf(argb(0, 0, 0, 0), argb(120, 0, 2, 10)))
    g.fillRect(0, 0, w, h)
}




/** Animation library entries (self-implemented from permissive-license
 *  algorithm ideas; see research list). Metadata drives cover-fit scoring:
 *  colour harmony, luminance contrast, texture match, complexity clash,
 *  subject occlusion. Sorted by fit for the current cover. */
data class AnimEntry(val id: Int, val name: String, val cat: String, val template: Int,
                     val state: Int, val fitKinds: List<Int>, val lightPref: Double,
                     val satPref: Double, val complexity: Double, val desc: String)
val ANIM_LIBRARY = listOf(
    AnimEntry(1, "紫夜卡片·单卡", "封面卡", 36, 0, listOf(0, 3), 0.25, 0.7, 0.3, "紫色模糊噪点+中央封面卡"),
    AnimEntry(2, "网格墙亮行扫描", "封面卡", 36, 1, listOf(0), 0.2, 0.8, 0.6, "8列封面墙逐行点亮"),
    AnimEntry(3, "叠卡透视", "封面卡", 36, 2, listOf(0, 3), 0.3, 0.6, 0.5, "多卡3D倾斜叠放"),
    AnimEntry(4, "像素针脚扩散", "纹理", 36, 0, listOf(1), 0.85, 0.55, 0.45, "浅底十字绣x针脚满屏扩散"),
    AnimEntry(5, "夜海星空涟漪", "场景", 35, 0, listOf(0, 2), 0.2, 0.5, 0.4, "满月星空纸船涟漪"),
    AnimEntry(6, "深蓝夜幕辉光", "场景", 34, 0, listOf(0, 3), 0.25, 0.45, 0.25, "深蓝晕染+辉光圆封面"),
    AnimEntry(7, "渐变流动", "氛围", 36, 0, listOf(0, 1, 2, 3), 0.5, 0.6, 0.2, "取封面色组渐变平滑流动"),
    AnimEntry(8, "万花筒镜像", "封面卡", 36, 2, listOf(3, 0), 0.45, 0.65, 0.7, "扇区镜像旋转采样"),
    AnimEntry(9, "素描反转", "纹理", 35, 0, listOf(2), 0.55, 0.15, 0.4, "线稿抖动双描+drop反转"),
    AnimEntry(10, "黑金黑胶", "场景", 35, 0, listOf(0), 0.15, 0.5, 0.35, "黑胶旋转+金色辉光"),
    AnimEntry(11, "五彩纸屑", "氛围", 36, 1, listOf(1, 3), 0.8, 0.75, 0.55, "物理纸屑爆发翻转"),
    AnimEntry(12, "故障色散", "纹理", 36, 1, listOf(0, 1), 0.3, 0.8, 0.65, "条带位移+RGB分离扫描线"),
    AnimEntry(13, "封面流体晕染", "氛围", 36, 0, listOf(0, 1, 2, 3), 0.5, 0.55, 0.25, "kawarp式封面色流体晕染通用兜底"),
    AnimEntry(14, "闪烁网格", "纹理", 36, 1, listOf(0, 2), 0.3, 0.4, 0.5, "Flickering Grid 网格明暗闪烁"),
    AnimEntry(15, "取色渐变", "氛围", 36, 0, listOf(0, 1, 3), 0.55, 0.65, 0.2, "Paper Shaders式封面取色渐变"),
    AnimEntry(16, "CRT/VHS叠层", "纹理", 36, 1, listOf(0, 1), 0.35, 0.6, 0.6, "扫描线+色散+噪点叠层"),
    AnimEntry(17, "粒子字片头", "封面卡", 36, 0, listOf(0, 3), 0.3, 0.6, 0.5, "PixelWeave式粒子汇聚标题"),
    AnimEntry(18, "律动弹跳层", "氛围", 36, 0, listOf(0, 1, 3), 0.5, 0.7, 0.4, "FNF bop式随拍弹跳")
)
/** Cover features for fit scoring. */
data class CoverFeatures(val lum: Double, val sat: Double, val edge: Double, val kind: Int)
fun coverFeatures(song: Song, accent: Color): CoverFeatures {
    val cs = coverStyle(song, accent)
    // reuse analysis cache values via style kind; lum/sat approximated by kind
    return when (cs.kind) {
        1 -> CoverFeatures(0.78, 0.55, 0.22, 1)
        3 -> CoverFeatures(0.72, 0.45, 0.08, 3)
        2 -> CoverFeatures(0.42, 0.12, 0.18, 2)
        else -> CoverFeatures(0.30, 0.68, 0.12, 0)
    }
}
fun animFitScore(e: AnimEntry, f: CoverFeatures): Int {
    var score = 42.0
    if (f.kind in e.fitKinds) score += 26 else score -= 8
    score += 14 * (1 - abs(f.lum - e.lightPref))          // luminance contrast
    score += 10 * (1 - abs(f.sat - e.satPref))            // colour harmony
    score += 8 * (1 - abs(f.edge * 2.2 - e.complexity))   // complexity clash
    return score.roundToInt().coerceIn(5, 99)
}
fun animLibraryRanked(song: Song, accent: Color = Color(225, 29, 72)): List<Pair<AnimEntry, Int>> {
    val f = coverFeatures(song, accent)
    return ANIM_LIBRARY.map { it to animFitScore(it, f) }.sortedByDescending { it.second }
}

/** Cover-driven effect mapping: analyse cover luminance/saturation/texture
 *  -> background treatment + accent + text polarity + counter form.
 *  kind: 0 dark cover (purple blur + grid wall), 1 light pixel/cross-stitch
 *  (cream bg + stitch diffusion), 2 sketch (line invert), 3 light photo. */
data class CoverStyle(val kind: Int, val light: Boolean, val accent: Color,
                      val text: Color, val sub: Color)
private var coverStyleKey = 0; private var coverStyleCache: CoverStyle? = null
fun coverStyle(song: Song, accent: Color): CoverStyle {
    val cover = song.cover ?: return CoverStyle(0, false, Color(190, 170, 255), Color.WHITE, Color(220, 210, 255))
    val key = System.identityHashCode(cover)
    coverStyleCache?.let { if (key == coverStyleKey) return it }
    val small = BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB)
    small.createGraphics().apply {
        val side = min(cover.width, cover.height)
        drawImage(cover, 0, 0, 48, 48, (cover.width - side) / 2, (cover.height - side) / 2,
            (cover.width + side) / 2, (cover.height + side) / 2, null); dispose()
    }
    var lumSum = 0.0; var satSum = 0.0; var edge = 0; var sr = 0.0; var sg = 0.0; var sb = 0.0; var sn = 0
    for (y in 0 until 48) for (x in 0 until 48) {
        val c = small.getRGB(x, y)
        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
        val sat = if (mx == 0) 0.0 else (mx - mn).toDouble() / mx
        lumSum += (r + g + b) / 3.0 / 255.0; satSum += sat
        if (sat > 0.35) { sr += r; sg += g; sb += b; sn++ }
        if (x > 0) {
            val pc = small.getRGB(x - 1, y)
            val d = abs(r - ((pc shr 16) and 0xFF)) + abs(g - ((pc shr 8) and 0xFF)) + abs(b - (pc and 0xFF))
            if (d > 90) edge++
        }
    }
    val lum = lumSum / 2304; val sat = satSum / 2304; val edgeRatio = edge / 2304.0
    val acc = if (sn > 40) Color((sr / sn).roundToInt(), (sg / sn).roundToInt(), (sb / sn).roundToInt())
        else accent
    val style = when {
        lum > 0.60 && edgeRatio > 0.10 -> CoverStyle(1, true, acc, Color(58, 32, 96), Color(110, 80, 150))
        lum > 0.60 -> CoverStyle(3, true, acc, Color(40, 34, 60), Color(100, 92, 130))
        sat < 0.16 -> CoverStyle(2, false, Color(90, 220, 210), Color.WHITE, Color(200, 230, 225))
        else -> CoverStyle(0, false, Color(190, 170, 255), Color.WHITE, Color(220, 210, 255))
    }
    coverStyleKey = key; coverStyleCache = style
    return style
}

/** 紫夜卡片 (36) cover-card background, three states by section/energy:
 *  0 single card, 1 cover grid wall with row-scan lighting, 2 tilted stack.
 *  Accent colour comes from the cover. Noise + occasional RGB split. */
private fun drawCoverCardImg(g: Graphics2D, song: Song, cx: Float, cy: Float, size: Float,
                             u: Float, alpha: Float = 1f, border: Color = Color(255, 255, 255, 200)) {
    val x = cx - size / 2; val y = cy - size / 2
    g.color = argb((120 * alpha).roundToInt(), 0, 0, 0)
    g.fillRoundRect((x + 6f * u).roundToInt(), (y + 8f * u).roundToInt(), size.roundToInt(), size.roundToInt(), 10, 10)
    val cover = song.cover
    if (cover != null) {
        val clip = g.clip
        g.clip = java.awt.geom.RoundRectangle2D.Float(x, y, size, size, 10f * u, 10f * u)
        val side = min(cover.width, cover.height)
        val old = g.composite
        g.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, alpha)
        g.drawImage(cover, x.roundToInt(), y.roundToInt(), (x + size).roundToInt(), (y + size).roundToInt(),
            (cover.width - side) / 2, (cover.height - side) / 2,
            (cover.width + side) / 2, (cover.height + side) / 2, null)
        g.composite = old; g.clip = clip
    } else {
        g.color = argb((220 * alpha).roundToInt(), 90, 70, 160)
        g.fillRoundRect(x.roundToInt(), y.roundToInt(), size.roundToInt(), size.roundToInt(), 10, 10)
    }
    g.stroke = BasicStroke(1.4f * u); g.color = border
    g.draw(java.awt.geom.RoundRectangle2D.Float(x, y, size, size, 10f * u, 10f * u))
}
private fun drawCardBg(g: Graphics2D, w: Int, h: Int, song: Song, time: Double,
                       energy: Double, accent: Color, u: Float, state: Int) {
    val lav = Color(190, 170, 255)
    g.paint = java.awt.LinearGradientPaint(0f, 0f, w.toFloat(), h.toFloat(), floatArrayOf(0f, 1f),
        arrayOf(Color(26, 16, 54), Color(8, 6, 24)))
    g.fillRect(0, 0, w, h)
    val cs = coverStyle(song, accent)
    if (cs.light) {
        g.paint = java.awt.LinearGradientPaint(0f, 0f, w.toFloat(), h.toFloat(), floatArrayOf(0f, 1f),
            arrayOf(Color(246, 240, 232), Color(238, 228, 238)))
        g.fillRect(0, 0, w, h)
        if (cs.kind == 1) { // cross-stitch diffusion: x stitches scattered, denser near center
            var seed3 = 424242
            fun rnd3(): Double { seed3 = (seed3 * 1103515245 + 12345) and 0x7fffffff; return seed3 / 2147483647.0 }
            g.stroke = BasicStroke(2.2f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            for (i in 0 until 520) {
                val x = rnd3() * w; val y = rnd3() * h
                val dist = hypot(x - w / 2.0, y - h * 0.42) / (w * 0.55)
                if (rnd3() < dist * 0.75) continue
                val col = if (i % 3 == 0) cs.accent else if (i % 3 == 1) Color(150, 110, 220) else Color(240, 130, 180)
                g.color = argb((120 + 100 * (1 - dist)).roundToInt().coerceIn(40, 230), col.red, col.green, col.blue)
                val r = (5 + rnd3() * 5) * u
                g.drawLine((x - r).roundToInt(), (y - r).roundToInt(), (x + r).roundToInt(), (y + r).roundToInt())
                g.drawLine((x - r).roundToInt(), (y + r).roundToInt(), (x + r).roundToInt(), (y - r).roundToInt())
            }
        }
    }
    g.paint = java.awt.RadialGradientPaint(w * 0.5f, h * 0.42f, max(w, h) * 0.55f, floatArrayOf(0f, 1f),
        arrayOf(argb(if (cs.light) 40 else 90, accent.red, accent.green, accent.blue), argb(0, accent.red, accent.green, accent.blue)))
    g.fillRect(0, 0, w, h)
    when (state) {
        1 -> { // grid wall 8x4, row scan + jumping tiles
            val cols = 8; val rows = 4
            val tw = w / cols.toFloat(); val th = h * 0.72f / rows
            val scanRow = ((time * 0.55) % rows).toInt()
            for (r in 0 until rows) for (c in 0 until cols) {
                val jump = if ((r * cols + c + (time * 2).toInt()) % 17 == 0) 0.25f else 0f
                val bright = when {
                    r == scanRow -> 0.95f
                    (r + c) % 2 == 0 -> 0.42f
                    else -> 0.22f
                } + jump
                drawCoverCardImg(g, song, tw * (c + 0.5f), h * 0.06f + th * (r + 0.5f),
                    min(tw, th) * 0.92f, u, bright.coerceAtMost(1f),
                    argb(90, 255, 255, 255))
            }
            g.color = argb(70, 4, 2, 16); g.fillRect(0, 0, w, h)
        }
        2 -> { // tilted stack, perspective spread
            for (i in -2..2) {
                val oldT = g.transform
                val cx = w * (0.5f + i * 0.16f); val cy = h * (0.38f + abs(i) * 0.02f)
                g.rotate(Math.toRadians(i * 7.0 + sin(time * 0.4 + i) * 1.5), cx.toDouble(), cy.toDouble())
                drawCoverCardImg(g, song, cx, cy, h * (0.46f - abs(i) * 0.045f), u,
                    if (i == 0) 1f else 0.75f)
                g.transform = oldT
            }
            g.color = argb(60, 4, 2, 16); g.fillRect(0, 0, w, h)
        }
        -1 -> { /* intro: bg only, card drawn by template */ }
        else -> { // single card centered upper, blurred/darkened surround
            drawCoverCardImg(g, song, w * 0.5f, h * 0.36f, h * 0.44f, u, 0.96f)
            g.color = argb(46, 10, 6, 30); g.fillRect(0, 0, w, h)
        }
    }
    // film noise + occasional RGB split flash
    var seed = (time * 24).toInt() * 7919 + 13
    fun rnd(): Double { seed = (seed * 1103515245 + 12345) and 0x7fffffff; return seed / 2147483647.0 }
    for (i in 0 until 420) {
        g.color = argb((26 + rnd() * 40).roundToInt(), 255, 255, 255)
        g.fillRect((rnd() * w).roundToInt(), (rnd() * h).roundToInt(), 2, 2)
    }
    if (sin(time * 7.3) > 0.965) {
        g.color = argb(36, 255, 40, 90); g.fillRect(3, 0, w, h)
        g.color = argb(36, 40, 200, 255); g.fillRect(-3, 0, w, h)
    }
    g.paint = java.awt.RadialGradientPaint(w / 2f, h / 2f, max(w, h) * 0.72f,
        floatArrayOf(0.62f, 1f), arrayOf(argb(0, 0, 0, 0), argb(130, 2, 0, 12)))
    g.fillRect(0, 0, w, h)
}
/** Music-structure commentary line from analysis events (not lyrics). */
fun cardCommentary(time: Double, count: Int, energy: Double, dur: Double): Pair<String, String> {
    val frac = if (dur > 0) time / dur else 0.0
    return when {
        time < 3 -> "先听" to "人声和低音先出来"
        count in listOf(23, 57, 95) -> "数着：" to "${count}下了"
        frac > 0.93 -> "注意听最后，" to "连着三下"
        frac > 0.82 -> "人声回来了，" to "贴着鼓一直唱"
        frac > 0.70 -> "人声让开了，" to "只剩鼓和低音"
        frac > 0.58 -> "旋律一下变小了，" to "人声更靠前"
        frac > 0.46 -> "底鼓一拍一下，" to "一小节四下"
        frac > 0.36 -> "砸下来了，" to "一下都没歪"
        frac > 0.27 -> "注意，" to "鼓要来了"
        frac > 0.18 -> "低音突然" to "抽掉了"
        energy > 0.62 -> "低音" to "越来越重"
        else -> "先听人声，" to "低音垫在下面"
    }
}

/** Gear/clock tick rings around a vinyl disc (template 8). */
private fun drawGearRings(g: Graphics2D, vx: Float, vy: Float, vr: Float,
                          time: Double, u: Float, accent: Color) {
    for ((rr, teeth, dir) in listOf(Triple(vr * 1.22f, 36, 1f), Triple(vr * 1.42f, 48, -0.6f))) {
        g.stroke = BasicStroke(5f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (i in 0 until teeth) {
            val a = i.toDouble() / teeth * 2 * PI + time * 0.12 * dir
            val long = i % 6 == 0
            g.color = if (long) rgba(accent, 0.9) else argb(110, 255, 255, 255)
            val r1 = rr - (if (long) 20f else 11f) * u
            g.draw(java.awt.geom.Line2D.Float(
                vx + (cos(a) * r1).toFloat(), vy + (sin(a) * r1).toFloat(),
                vx + (cos(a) * rr).toFloat(), vy + (sin(a) * rr).toFloat()))
        }
    }
}


/** Spectrum-ring cover disc: ring bars + center-cropped cover (no stretch). */
private fun drawDiscRing(g: Graphics2D, cx: Float, vy: Float, vr: Float, time: Double,
                         u: Float, song: Song, st: DStyle, accent: Color, accent2: Color,
                         spectrum: FloatArray?) {
    drawRingSpectrum(g, cx, vy, vr * 1.04f, time, u, st.spectrumStyle, accent, accent2, spectrum)
    val clip = g.clip
    g.clip = Ellipse2D.Float(cx - vr, vy - vr, vr * 2, vr * 2)
    val cover = song.cover
    if (cover != null) {
        val zoom = 1.03f + 0.02f * sin(time * 0.5).toFloat() // breathing, uniform
        val side = min(cover.width, cover.height) // center-crop square, no stretch
        g.drawImage(cover, (cx - vr * zoom).roundToInt(), (vy - vr * zoom).roundToInt(),
            (cx + vr * zoom).roundToInt(), (vy + vr * zoom).roundToInt(),
            (cover.width - side) / 2, (cover.height - side) / 2,
            (cover.width + side) / 2, (cover.height + side) / 2, null)
    } else {
        g.color = rgba(accent, 0.8)
        g.fill(Ellipse2D.Float(cx - vr, vy - vr, vr * 2, vr * 2))
    }
    g.clip = clip
    g.color = argb(90, 255, 255, 255); g.stroke = BasicStroke(2f * u)
    g.draw(Ellipse2D.Float(cx - vr, vy - vr, vr * 2, vr * 2))
}

/* ---- video templates (Android drawTemplate, same layout numbers) ----
 * 0 经典大封面 (drawClassic) 1 经典黑胶 2 经典居中
 * Folia-inspired: 3 浮名 4 流光 5 群唱气泡 6 心象散字 7 云阶 8 时计齿轮
 * 9 凝彩 10 商籁 11 花火 | 12 Apple Music blurred
 * Dynamic type: 13 巨字 14 打字机 15 霓虹 | 16 黑胶频谱
 * 17 Brat 18 文字墙 19 备忘录 20 代码雨 21 粉笔 22 蜡笔
 * 23 频谱环 24 播放器卡 25 Canvas 循环 26 AI MV · 实景混剪
 * 34 深蓝夜幕（深海军蓝/左大标题/右辉光圆封面） 35 夜海 dB（程序化夜海动画+HUD）
 * lt = lyric time (time - offset); time drives motion/progress/spectrum. */
private fun drawTemplate(g: Graphics2D, w: Int, h: Int, song: Song, time: Double, lt: Double,
                         st: DStyle, spectrum: FloatArray?, accent: Color, accent2: Color, u: Float) {
    val portrait = h > w; val pad = 52f * u
    val cx = w / 2f // truly centered in every aspect (portrait was 0.46w)
    val idx = max(0, cueAt(song, lt)) // intro holds first lyric
    val bottomLim = safeBottom(u) // portrait 0.72h, else h-64u
    val lyricBottom = if (portrait) bottomLim else
        h - (if (st.showSpectrum && st.template !in noBottomSpectrum) 96f else 64f) * u
    // title bottom estimate from titleBlock's returned height (y = title center)
    fun titleBottom(titleY: Float, titleH: Float) = titleY + titleH - 18f * u
    when (st.template) {
        1, 16 -> { // 经典黑胶 / 黑胶频谱 (ring spectrum in grooves)
            if (portrait) {
                // ring top >= 0.09h, title below ring, lyrics below title, end <= 0.72h
                val vr = min(min(w, h) * 0.30f, min(w * 0.30f,
                    (bottomLim - safeTop(u) - 72f * u - 104f * u - 110f * u - 28f * u - 150f * u) / 2f))
                    .coerceAtLeast(60f * u)
                val vy = safeTop(u) + 72f * u + vr
                drawVinyl(g, cx, vy, vr, time, u, song, st, accent, accent2)
                if (st.template == 16 || st.showSpectrum)
                    drawRingSpectrum(g, cx, vy, vr * (if (st.template == 16) 0.82f else 1.0f),
                        time, u, st.spectrumStyle, accent, accent2, spectrum)
                val titleY = vy + vr + 104f * u // below ring (ring reaches vr+72u)
                val th = titleBlock(g, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                drawLyrics(g, song, lt, cx, (lyricTop + bottomLim) / 2f, w * 0.72f, u,
                    false, lyricTop, bottomLim, st, accent)
            } else {
                val textX = w * 0.56f; val textW = min(w * 0.40f, w - pad - textX)
                val vr = min(min(w, h) * 0.30f, (textX - 24f * u - pad) / 2f).coerceAtLeast(60f * u)
                val vx = if (w < h * 1.4f) pad + vr else w * 0.30f // square: disc clear of text
                val vy = h * 0.48f
                drawVinyl(g, vx, vy, vr, time, u, song, st, accent, accent2)
                if (st.template == 16 || st.showSpectrum)
                    drawRingSpectrum(g, vx, vy, vr * (if (st.template == 16) 0.82f else 1.0f),
                        time, u, st.spectrumStyle, accent, accent2, spectrum)
                val titleY = h * 0.24f
                val th = titleBlock(g, song, st, textX, titleY, textW, u, alignLeft = true)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                drawLyrics(g, song, lt, textX, (lyricTop + lyricBottom) / 2f, textW, u,
                    true, lyricTop, lyricBottom, st, accent)
            }
        }
        2, 12 -> { // 经典居中 / Apple Music blurred
            if (portrait) { // cover top centered, title below, lyrics below title, end <= 0.72h
                val gap = if (st.template == 2) 76f * u else 72f * u
                val desired = min(w, h) * (if (st.template == 2) 0.56f else 0.62f)
                val size = min(desired, min(w * 0.60f,
                    bottomLim - safeTop(u) - gap - 110f * u - 28f * u - 150f * u))
                    .coerceAtLeast(80f * u)
                val coverCy = safeTop(u) + size / 2f
                drawCoverCard(g, cx, coverCy, size, u, song, accent, accent2)
                val titleY = coverCy + size / 2f + gap
                val th = titleBlock(g, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                drawLyrics(g, song, lt, cx, (lyricTop + bottomLim) / 2f, w * 0.72f, u,
                    false, lyricTop, bottomLim, st, accent)
            } else { // landscape/square: cover left, title+lyrics right of cover
                val textX = w * 0.52f; val textW = w - pad - textX
                val size = min(h * 0.62f, textX - pad - 48f * u).coerceAtLeast(80f * u)
                drawCoverCard(g, pad + size / 2f, h / 2f, size, u, song, accent, accent2)
                val titleY = h * 0.30f
                val th = titleBlock(g, song, st, textX, titleY, textW, u, alignLeft = true)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                drawLyrics(g, song, lt, textX, (lyricTop + lyricBottom) / 2f, textW, u,
                    true, lyricTop, lyricBottom, st, accent)
            }
        }
        3 -> { // 浮名: huge type, word light
            val titleY = h * 0.16f
            val th = titleBlock(g, song, st, cx, titleY, w * 0.8f, u)
            val cy = max(h * 0.52f, titleBottom(titleY, th) + 24f * u + 150f * u)
            bigLyric(g, song, lt, st, accent, cx, cy,
                w * (if (portrait) 0.72f else 0.86f), u, 92f, glow = true)
        }
        4 -> { // 流光: diagonal glow streaks
            val shift = ((time * 60) % (w * 1.6)).toFloat() - w * 0.8f
            for (k in 0 until 5) {
                val x0 = shift + k * w * 0.34f
                val col = if (k % 2 == 0) accent else accent2
                g.paint = LinearGradientPaint(x0, 0f, x0 + w * 0.22f, h.toFloat(),
                    floatArrayOf(0f, 0.5f, 1f),
                    arrayOf(rgba(col, 0.0), rgba(col, 0.34), rgba(col, 0.0)))
                val path = Path2D.Float()
                path.moveTo(x0, h.toFloat()); path.lineTo(x0 + w * 0.30f, 0f)
                path.lineTo(x0 + w * 0.52f, 0f); path.lineTo(x0 + w * 0.22f, h.toFloat()); path.closePath()
                g.fill(path)
            }
            if (portrait) {
                val size = min(min(w, h) * 0.48f, min(w * 0.60f,
                    bottomLim - safeTop(u) - 76f * u - 110f * u - 28f * u - 170f * u))
                    .coerceAtLeast(80f * u)
                val coverCy = safeTop(u) + size / 2f
                drawCoverCard(g, cx, coverCy, size, u, song, accent, accent2)
                val titleY = coverCy + size / 2f + 76f * u
                val th = titleBlock(g, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                bigLyric(g, song, lt, st, accent, cx, (lyricTop + bottomLim) / 2f,
                    w * 0.72f, u, 52f)
            } else {
                val textX = w * 0.54f; val textW = min(w * 0.42f, w - pad - textX)
                val vr = min(min(w, h) * 0.24f, (textX - 24f * u - pad) / 2f).coerceAtLeast(60f * u)
                val vx = if (w < h * 1.4f) pad + vr else w * 0.27f
                drawCoverCard(g, vx, h * 0.46f, vr * 2, u, song, accent, accent2)
                val titleY = h * 0.30f
                val th = titleBlock(g, song, st, textX, titleY, textW, u, alignLeft = true)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                drawLyrics(g, song, lt, textX, (lyricTop + lyricBottom) / 2f, textW, u,
                    true, lyricTop, lyricBottom, st, accent)
            }
        }
        5 -> { // 群唱气泡: chat bubbles, rows inside safe rect, width capped
            val titleY = h * (if (portrait) 0.14f else 0.13f)
            titleBlock(g, song, st, cx, titleY, w * 0.8f, u)
            for (r in 0 until 5) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cue = song.cues[k]; val cur = k == idx
                val leftSide = k % 2 == 0
                val font = fontFor(st, false, if (cur) 900 else 500,
                    (if (cur) 34f else 27f) * u * st.fontScale)
                val text = cue.en
                val maxBubbleW = if (portrait) w * 0.72f else w - pad * 2
                val tw = min(measure(g, font, text), min(w * 0.62f, maxBubbleW - 44f * u))
                val bw = tw + 44f * u; val bh = (if (cur) 72f else 60f) * u
                val bx = if (portrait) (if (leftSide) w * 0.14f else w * 0.86f - bw)
                         else (if (leftSide) pad else w - pad - bw)
                val by = if (portrait) h * 0.28f + r * (h * 0.70f - 72f * u - h * 0.28f) / 4f
                         else h * 0.30f + r * (h * 0.115f)
                val enter = if (cur) cueEnter(song, idx, lt) else 1.0
                val rise = ((1 - enter) * 14f * u).toFloat()
                g.color = if (cur) rgba(accent, 0.92 * enter) else argb(52, 255, 255, 255)
                g.fill(RoundRectangle2D.Float(bx, by + rise, bw, bh, bh, bh))
                val shown = truncate(g, font, text, tw)
                textMid(g, shown, bx + 22f * u, by + rise + bh / 2, font,
                    if (cur) argb((255 * enter).roundToInt(), 255, 255, 255)
                    else argb(215, 255, 255, 255), TAlign.LEFT)
            }
        }
        6 -> { // 心象散字: scattered characters, clamped clear of title/safe edges
            val titleY = h * 0.14f
            val th = titleBlock(g, song, st, cx, titleY, w * 0.8f, u)
            val text = if (idx >= 0) song.cues[idx].en else song.title
            val chars = text.filter { !it.isWhitespace() }.take(28)
            val prog = cueProgress(song, idx, lt)
            val xLo = (if (portrait) w * 0.14f else pad) + 36f * u
            val xHi = (if (portrait) w * 0.86f else w - pad) - 36f * u
            val yLo = titleBottom(titleY, th) + 44f * u
            val yHi = if (portrait) h * 0.62f else h * 0.76f
            chars.forEachIndexed { i, ch ->
                val seed = (i * 2654435761L) % 1000 / 1000.0
                val seed2 = ((i + 7) * 40503L) % 1000 / 1000.0
                val ang = seed * 2 * PI + time * 0.05
                val rad = min(w, h) * (0.16f + 0.30f * seed2.toFloat())
                val x = (cx + (cos(ang) * rad * 1.25).toFloat()).coerceIn(xLo, xHi)
                val y = (h * 0.52f + (sin(ang) * rad * 0.78).toFloat() +
                    (sin(time * 0.8 + i) * 8f * u).toFloat()).coerceIn(yLo, yHi)
                val lit = i.toDouble() / max(1, chars.length) <= prog
                val font = fontFor(st, false, 900, (44f + 30f * seed2.toFloat()) * u * st.fontScale)
                textMid(g, ch.toString(), x, y, font,
                    if (lit) mixWhite(accent, 0.3) else argb(105, 255, 255, 255),
                    shadow = if (lit) rgba(accent, 0.9) else null, shadowR = 26f * u)
            }
            if (idx >= 0 && st.showTrans && song.cues[idx].zh.isNotEmpty()) {
                val font = fontFor(st, false, 500, 26f * u)
                textMid(g, truncate(g, font, song.cues[idx].zh, safeTextW(w * 0.84f)),
                    cx, if (portrait) h * 0.68f else h * 0.84f, font, argb(210, 255, 255, 255))
            }
        }
        7 -> { // 云阶: ascending steps, in bounds, truncated
            titleBlock(g, song, st, cx, h * 0.12f, w * 0.8f, u)
            val rightEdge = if (portrait) w * 0.86f else w - pad
            for (r in 0 until 6) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cur = k == idx
                val x = pad + r * (w - pad * 2) * 0.11f
                val y = if (portrait) h * 0.66f - r * h * 0.075f else h * 0.78f - r * h * 0.095f
                g.color = if (cur) rgba(accent, 0.85) else argb(40, 255, 255, 255)
                g.fill(RoundRectangle2D.Float(x, y + 16f * u,
                    min(w * 0.34f, max(20f * u, rightEdge - x)), 6f * u, 6f * u, 6f * u))
                val font = fontFor(st, false, if (cur) 900 else 500,
                    (if (cur) 38f else 28f) * u * st.fontScale)
                textMid(g, truncate(g, font, song.cues[k].en, max(20f * u, rightEdge - x)), x, y, font,
                    if (cur) Color.WHITE else argb(190, 255, 255, 255), TAlign.LEFT)
            }
        }
        8 -> { // 时计齿轮: gear rings + clock ticks
            if (portrait) {
                // gear top >= 0.09h, title below gear, lyric ~0.66h, end <= 0.72h
                val vr = min(min(w, h) * 0.26f, min(w * 0.30f,
                    (bottomLim - safeTop(u) - 40f * u - 110f * u - 28f * u - 150f * u) / 2.97f))
                    .coerceAtLeast(60f * u)
                val vy = safeTop(u) + vr * 1.42f
                drawGearRings(g, cx, vy, vr, time, u, accent)
                drawVinyl(g, cx, vy, vr, time, u, song, st, accent, accent2)
                val titleY = vy + vr * 1.55f + 40f * u
                val th = titleBlock(g, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                bigLyric(g, song, lt, st, accent, cx, (lyricTop + bottomLim) / 2f,
                    w * 0.72f, u, 46f)
            } else {
                val textX = w * 0.58f; val textW = min(w * 0.38f, w - pad - textX)
                val vr = min(min(w, h) * 0.26f,
                    if (w < h * 1.4f) (textX - 24f * u - pad) / 2.42f
                    else (textX - 24f * u - w * 0.30f) / 1.42f).coerceAtLeast(60f * u)
                val vx = if (w < h * 1.4f) pad + vr else w * 0.30f
                val vy = h * 0.44f
                drawGearRings(g, vx, vy, vr, time, u, accent)
                drawVinyl(g, vx, vy, vr, time, u, song, st, accent, accent2)
                val titleY = h * 0.28f
                val th = titleBlock(g, song, st, textX, titleY, textW, u, alignLeft = true)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                drawLyrics(g, song, lt, textX, (lyricTop + lyricBottom) / 2f, textW, u,
                    true, lyricTop, lyricBottom, st, accent)
            }
        }
        9 -> { // 凝彩: color blobs + glass lyric card (card ends <= 0.70h portrait)
            for (k in 0 until 4) {
                val bx = w * (0.22f + 0.2f * k) + (sin(time * 0.25 + k * 1.7) * 60f * u).toFloat()
                val by = h * (0.28f + 0.16f * (k % 2)) + (cos(time * 0.2 + k) * 46f * u).toFloat()
                val col = if (k % 2 == 0) accent else accent2
                g.paint = RadialGradientPaint(Point2D.Float(bx, by), min(w, h) * 0.34f,
                    floatArrayOf(0f, 1f), arrayOf(rgba(col, 0.5), rgba(col, 0.0)))
                g.fillRect(0, 0, w, h)
            }
            val titleY = h * (if (portrait) 0.15f else 0.16f)
            val th = titleBlock(g, song, st, cx, titleY, w * 0.8f, u)
            val cw = if (portrait) w * 0.72f else w * 0.62f
            val cardTop = max(h * (if (portrait) 0.28f else 0.30f), titleBottom(titleY, th) + 24f * u)
            val cardBottom = if (portrait) h * 0.70f else min(cardTop + h * 0.44f, lyricBottom)
            val chh = max(120f * u, cardBottom - cardTop)
            g.color = argb(72, 255, 255, 255)
            g.fill(RoundRectangle2D.Float(cx - cw / 2, cardTop, cw, chh, 72f * u, 72f * u))
            bigLyric(g, song, lt, st, accent, cx, cardTop + chh / 2, cw - 70f * u, u, 54f)
        }
        10 -> { // 商籁: sonnet, elegant serif
            val titleY = h * (if (portrait) 0.20f else 0.23f)
            g.color = rgba(accent, 0.8)
            g.fillRect((cx - 60f * u).roundToInt(),
                max(safeTop(u) + 4f * u, titleY - 63f * u).roundToInt(),
                (120f * u).roundToInt(), (2.5f * u).roundToInt().coerceAtLeast(1))
            val th = titleBlock(g, song, st, cx, titleY, w * 0.8f, u, serif = true)
            val cy = max(h * (if (portrait) 0.52f else 0.55f),
                titleBottom(titleY, th) + 24f * u + 110f * u)
            val lyricBot = bigLyric(g, song, lt, st, accent, cx, cy,
                w * (if (portrait) 0.72f else 0.72f), u, 58f, serif = true)
            val ruleY = max(lyricBot + 28f * u, min(h * 0.82f, bottomLim - 8f * u))
            if (ruleY <= bottomLim) {
                g.color = rgba(accent, 0.8)
                g.fillRect((cx - 60f * u).roundToInt(), ruleY.roundToInt(),
                    (120f * u).roundToInt(), (2.5f * u).roundToInt().coerceAtLeast(1))
            }
        }
        11 -> { // 花火: fireworks; title above lyric, lyric clear of watermark band
            for (b in 0 until 5) {
                val cycle = 2.6; val bt = ((time + b * 0.83) % cycle) / cycle
                val bx = w * (0.18f + 0.16f * b); val by = h * (0.24f + 0.10f * ((b * 37) % 3))
                val rr = min(w, h) * 0.30f * bt.toFloat()
                val alpha = ((1 - bt) * 230).roundToInt()
                for (i in 0 until 42) {
                    val a = i / 42.0 * 2 * PI + b
                    val x = bx + (cos(a) * rr).toFloat()
                    val y = by + (sin(a) * rr).toFloat() + (bt * bt * 90f * u).toFloat()
                    val col = if (i % 3 == 0) accent2 else accent
                    g.color = Color(col.red, col.green, col.blue, alpha.coerceIn(0, 255))
                    val d = max(3f * u, 9f * u * (1 - bt.toFloat()))
                    g.fill(Ellipse2D.Float(x - d / 2, y - d / 2, d, d))
                }
            }
            val titleY = h * (if (portrait) 0.42f else 0.50f)
            val th = titleBlock(g, song, st, cx, titleY, w * 0.8f, u)
            val lyricTop = titleBottom(titleY, th) + 24f * u
            bigLyric(g, song, lt, st, accent, cx, (lyricTop + lyricBottom) / 2f,
                w * 0.84f, u, 50f, glow = true)
        }
        13 -> { // 巨字: giant word, one word at a time
            val titleY = h * (if (portrait) 0.14f else 0.16f)
            val th = titleBlock(g, song, st, cx, titleY, w * 0.8f, u)
            val cue = if (idx >= 0) song.cues[idx] else null
            val words = cue?.words?.takeIf { it.isNotEmpty() }
                ?: (cue?.en ?: song.title).split(Regex("\\s+")).filter { it.isNotEmpty() }
                    .map { Word(it, cue?.t ?: 0.0, cue?.t ?: 0.0) }
            val prog = cueProgress(song, idx, lt)
            val wi = if (words.isEmpty()) 0 else min(words.size - 1, (prog * words.size).toInt())
            val word = words.getOrNull(wi)?.text ?: song.title
            val wordStart = if (words.isNotEmpty() && cue != null)
                cue.t + (wi.toDouble() / words.size) *
                    max(0.4, ((if (idx + 1 < song.cues.size) song.cues[idx + 1].t else cue.t + 4) - cue.t))
                else lt
            val pop = 0.92 + 0.08 * easeOutCubic((lt - wordStart) / 0.18)
            val cueY = h * (if (portrait) 0.64f else 0.66f)
            var size = fitSize(g, st.fontFamily, false, 900,
                170f * u * st.fontScale * pop.toFloat(), word, safeTextW(w * 0.9f), 40f * u)
            size = min(size, max(40f * u, cueY - titleBottom(titleY, th) - 90f * u))
            val wordCy = (h * (if (portrait) 0.46f else 0.48f))
                .coerceIn(titleBottom(titleY, th) + size / 2f + 16f * u,
                    max(titleBottom(titleY, th) + size / 2f + 16f * u, cueY - size / 2f - 24f * u))
            textMid(g, word, cx, wordCy, fontFor(st, false, 900, size), Color.WHITE,
                shadow = argb(180, 0, 0, 0), shadowR = 30f * u, shadowDy = 6f * u)
            if (cue != null) {
                val f1 = fontFor(st, false, 500, 30f * u)
                textMid(g, truncate(g, f1, cue.en, safeTextW(w * 0.86f)), cx, cueY, f1,
                    argb(190, 255, 255, 255))
                if (st.showTrans && cue.zh.isNotEmpty()) {
                    val f2 = fontFor(st, false, 500, 26f * u)
                    textMid(g, truncate(g, f2, cue.zh, safeTextW(w * 0.86f)), cx,
                        min(cueY + 44f * u, bottomLim - 18f * u), f2, argb(190, 255, 255, 255))
                }
            }
        }
        14 -> { // 打字机: typewriter reveal, mono, max 2 lines auto-shrink
            val mono = monoId(st)
            titleBlock(g, song, st.copy(fontFamily = mono), cx, h * 0.16f, w * 0.8f, u)
            val cue = if (idx >= 0) song.cues[idx] else null
            val full = cue?.en ?: song.title
            val prog = cueProgress(song, idx, lt)
            val shown = full.take(max(1, (full.length * prog).roundToInt()))
            val blink = (time * 2).toInt() % 2 == 0
            var size = 54f * u * st.fontScale
            var lines = wrapLines(g, makeFont(mono, false, 700, size),
                shown + if (blink) "▌" else " ", safeTextW(w * 0.84f))
            while (lines.size > 2 && size > 26f * u) {
                size *= 0.88f
                lines = wrapLines(g, makeFont(mono, false, 700, size),
                    shown + if (blink) "▌" else " ", safeTextW(w * 0.84f))
            }
            if (lines.size > 2) lines = lines.take(2)
            val font = makeFont(mono, false, 700, size)
            val lh = size * 1.34f
            val cy = clampBlockCy(h * 0.48f, lines.size * lh, u)
            lines.forEachIndexed { i, line ->
                textMid(g, line, cx, cy + (i - (lines.size - 1) / 2f) * lh, font, Color.WHITE)
            }
            if (cue != null && st.showTrans && cue.zh.isNotEmpty()) {
                val f2 = makeFont(mono, false, 500, 27f * u)
                textMid(g, truncate(g, f2, cue.zh, safeTextW(w * 0.84f)), cx,
                    min(h * (if (portrait) 0.66f else 0.68f), bottomLim - 18f * u), f2,
                    argb(205, 255, 255, 255))
            }
        }
        15 -> { // 霓虹: neon sign, box ends <= 0.70h portrait
            val flicker = 0.92f + 0.08f * sin(time * 2.1).toFloat() // gentle breathing, no strobe
            val titleY = h * (if (portrait) 0.15f else 0.16f)
            val th = titleBlock(g, song, st, cx, titleY, w * 0.8f, u)
            val bw = if (portrait) w * 0.72f else w * 0.74f
            val boxTop = max(h * 0.26f, titleBottom(titleY, th) + 24f * u)
            val boxBottom = if (portrait) h * 0.70f else min(boxTop + h * 0.52f, lyricBottom)
            val bh = max(120f * u, boxBottom - boxTop)
            val rect = RoundRectangle2D.Float(cx - bw / 2, boxTop, bw, bh, 68f * u, 68f * u)
            for (i in 4 downTo 1) { // glow passes
                g.color = rgba(accent, 0.16 * flicker)
                g.stroke = BasicStroke(3f * u + i * 7f * u)
                g.draw(rect)
            }
            g.color = rgba(accent, 0.75 * flicker)
            g.stroke = BasicStroke(3f * u)
            g.draw(rect)
            bigLyric(g, song, lt, st, accent, cx, boxTop + bh / 2, bw - 80f * u, u, 62f, glow = true)
        }
        17 -> { // Brat: flat green, black lowercase, hard text swap per lyric
            g.color = Color(138, 206, 0); g.fillRect(0, 0, w, h)
            val text = (if (idx >= 0) song.cues[idx].en else song.title).lowercase()
            val enter = cueEnter(song, idx, lt)
            val size0 = fitSize(g, st.fontFamily, false, 500, 64f * u * st.fontScale,
                text, safeTextW(w * 0.78f), 26f * u)
            val (size, lines) = wrapMax2(g, st, false, 500, size0, text, safeTextW(w * 0.78f), 22f * u)
            val font = fontFor(st, false, 500, size)
            val lh = size * 1.18f
            val cy = clampBlockCy(h * (if (portrait) 0.48f else 0.50f), lines.size * lh, u)
            lines.forEachIndexed { i, line ->
                val y = cy + (i - (lines.size - 1) / 2f) * lh
                textMid(g, line, cx + 1.5f * u, y + 1.5f * u, font,
                    argb((70 * enter).roundToInt(), 0, 0, 0))
                textMid(g, line, cx, y, font, argb((235 * enter).roundToInt(), 0, 0, 0))
            }
            val botFont = fontFor(st, false, 500, 22f * u)
            textMid(g, truncate(g, botFont, song.title.lowercase(), safeTextW(w * 0.84f)), cx,
                if (portrait) h * 0.68f else h * 0.88f, botFont, argb(170, 0, 0, 0))
        }
        18 -> { // Wall of text: rows 0.16-0.70h portrait, width capped, title clear
            g.color = Color(10, 10, 12); g.fillRect(0, 0, w, h)
            val titleY = h * (if (portrait) 0.115f else 0.10f)
            val th = titleBlock(g, song, st, cx, titleY, w * 0.8f, u)
            if (song.cues.isNotEmpty()) {
                val rows = 9
                val startY = max(h * 0.16f, titleBottom(titleY, th) + 28f * u)
                val endY = if (portrait) h * 0.68f else h * 0.82f
                val rowH = (endY - startY) / (rows - 1)
                val enter = cueEnter(song, idx, lt)
                val x0 = if (portrait) w * 0.14f else pad
                val wallW = if (portrait) w * 0.72f else w - pad * 2
                for (r in 0 until rows) {
                    val k = idx - 4 + r
                    val cue = song.cues[((k % song.cues.size) + song.cues.size) % song.cues.size]
                    val cur = k == idx
                    val y = startY + r * rowH + ((1 - enter) * rowH * 0.35f).toFloat()
                    val font = fontFor(st, false, if (cur) 900 else 500,
                        (if (cur) 40f else 30f) * u * st.fontScale)
                    val color = if (cur) mixWhite(accent, 0.25)
                        else argb(max(36, 150 - abs(r - 4) * 28), 255, 255, 255)
                    var line = cue.en
                    while (measure(g, font, line) < wallW && line.length < 90) line += "  ·  " + cue.en
                    textMid(g, truncate(g, font, line, wallW), x0, y, font, color, TAlign.LEFT)
                }
            }
        }
        19 -> { // Notes app: cream paper, typed lines, yellow highlight, rows end <= 0.70h portrait
            g.color = Color(250, 248, 243); g.fillRect(0, 0, w, h)
            g.color = Color(255, 204, 0)
            g.fill(RoundRectangle2D.Float(pad, max(safeTop(u), h * 0.07f), 54f * u, 8f * u, 8f * u, 8f * u))
            val textW = if (portrait) w * 0.72f else w - pad * 2
            val titleFont = fontFor(st, false, 900, 40f * u)
            textMid(g, truncate(g, titleFont, song.title.ifEmpty { "歌词" }, textW),
                pad, h * 0.15f, titleFont, Color(28, 28, 30), TAlign.LEFT)
            textMid(g, truncate(g, fontFor(st, false, 500, 22f * u), song.artist, textW),
                pad, h * 0.15f + 40f * u, fontFor(st, false, 500, 22f * u),
                argb(140, 0, 0, 0), TAlign.LEFT)
            val enter = cueEnter(song, idx, lt)
            for (r in 0 until 6) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cur = k == idx
                val y = (if (portrait) h * 0.30f + r * h * 0.075f else h * 0.34f + r * h * 0.095f) +
                    if (cur) ((1 - enter) * 10f * u).toFloat() else 0f
                val font = fontFor(st, false, if (cur) 700 else 500,
                    (if (cur) 34f else 28f) * u * st.fontScale)
                if (cur) {
                    val tw = min(measure(g, font, song.cues[k].en), textW)
                    g.color = argb(110, 255, 214, 64)
                    g.fill(RoundRectangle2D.Float(pad - 8f * u, y - 24f * u,
                        tw + 16f * u, 48f * u, 16f * u, 16f * u))
                }
                textMid(g, truncate(g, font, song.cues[k].en, textW), pad, y, font,
                    if (cur) Color(20, 20, 22) else argb(165, 0, 0, 0), TAlign.LEFT)
            }
        }
        20 -> { // Code rain: falling glyph columns, lyric glow center
            g.color = argb(235, 2, 10, 6); g.fillRect(0, 0, w, h)
            val glyphs = "アイウエオカキクケコサシスセソ0123456789XYZ"
            val colW = 34f * u; val cols = (w / colW).toInt().coerceAtLeast(8)
            val font = fontFor(st, false, 500, 24f * u)
            for (c in 0 until cols) {
                val speed = 60f + (c * 37 % 70)
                val head = ((time * speed + c * 173) % (h + 320f * u)).toFloat() - 160f * u
                for (j in 0 until 9) {
                    val y = head - j * 30f * u
                    if (y < -30f * u || y > h + 30f * u) continue
                    val ch = glyphs[((c * 13 + j * 7 + (time * 3).toInt()) % glyphs.length + glyphs.length) % glyphs.length]
                    textMid(g, ch.toString(), c * colW + colW / 2, y, font,
                        if (j == 0) argb(220, 190, 255, 205)
                        else argb(max(18, 150 - j * 16), 40, 220, 110))
                }
            }
            titleBlock(g, song, st, cx, h * 0.16f, w * 0.8f, u)
            centeredLyric(g, song, lt, st, cx, h * 0.54f, w * 0.84f, u, 58f,
                Color(225, 255, 235), argb(205, 170, 255, 200))
        }
        21 -> { // Chalkboard: dark board, chalk text, scribble underline below lyric
            g.color = Color(24, 38, 34); g.fillRect(0, 0, w, h)
            val rnd = java.util.Random(7)
            g.color = argb(14, 255, 255, 255)
            repeat(90) {
                val d = (2 + rnd.nextFloat() * 4.8f) * u
                g.fill(Ellipse2D.Float(rnd.nextFloat() * w - d / 2, rnd.nextFloat() * h - d / 2, d, d))
            }
            titleBlock(g, song, st, cx, h * 0.16f, w * 0.8f, u)
            val oldT = g.transform
            g.rotate(Math.toRadians(-0.6), cx.toDouble(), (h * 0.52f).toDouble())
            val lyricBot = centeredLyric(g, song, lt, st, cx, h * 0.52f, w * 0.84f, u, 60f,
                argb(242, 245, 248, 244), argb(205, 220, 232, 222))
            g.transform = oldT
            val enter = cueEnter(song, idx, lt)
            g.stroke = BasicStroke(4f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.color = argb((200 * enter).roundToInt(), 255, 235, 160)
            val uw = w * 0.34f * enter.toFloat()
            val uy = min(lyricBot + 28f * u, bottomLim - 8f * u)
            val path = Path2D.Float()
            path.moveTo(cx - uw / 2, uy)
            path.quadTo(cx, uy + 10f * u, cx + uw / 2, uy - 4f * u)
            g.draw(path)
        }
        22 -> { // Crayon: cream paper, waxy color words, wobbly strokes
            g.color = Color(252, 246, 232); g.fillRect(0, 0, w, h)
            val crayons = listOf(Color(230, 70, 80), Color(245, 140, 40),
                Color(40, 150, 220), Color(60, 180, 110), Color(150, 90, 210))
            g.stroke = BasicStroke(7f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            for (i in 0 until 5) {
                val c = crayons[i]
                g.color = Color(c.red, c.green, c.blue, 90)
                val y = h * (0.10f + i * 0.045f)
                val path = Path2D.Float(); path.moveTo(pad, y)
                path.quadTo(w * 0.5f, y + (if (i % 2 == 0) 12f else -12f) * u, w - pad, y)
                g.draw(path)
            }
            val text = if (idx >= 0) song.cues[idx].en else song.title
            val enter = cueEnter(song, idx, lt)
            val size0 = fitSize(g, st.fontFamily, false, 900, 58f * u * st.fontScale,
                text, safeTextW(w * 0.84f), 26f * u)
            val (size, lines) = wrapMax2(g, st, false, 900, size0, text, safeTextW(w * 0.84f), 22f * u)
            val font = fontFor(st, false, 900, size)
            val lh = size * 1.26f
            val cy = clampBlockCy(h * (if (portrait) 0.52f else 0.54f), lines.size * lh, u)
            lines.forEachIndexed { li, line ->
                val y = cy + ((1 - enter) * 14f * u).toFloat() +
                    (li - (lines.size - 1) / 2f) * lh
                val words = line.split(" ")
                val totalW = measure(g, font, line); var x = cx - totalW / 2
                words.forEachIndexed { wi, word ->
                    val c = crayons[(wi + li * 2) % crayons.size]
                    textMid(g, word, x, y + sin(wi * 1.7).toFloat() * 2.5f * u, font,
                        Color(c.red, c.green, c.blue, (240 * enter).roundToInt().coerceIn(0, 255)),
                        TAlign.LEFT)
                    x += measure(g, font, word) + measure(g, font, " ")
                }
            }
            val subFont = fontFor(st, false, 700, 26f * u)
            textMid(g, truncate(g, subFont, "${song.title} · ${song.artist}", safeTextW(w * 0.84f)),
                cx, if (portrait) h * 0.68f else h * 0.88f, subFont, argb(190, 90, 70, 50))
        }
        23 -> { // Spectrum ring: cover disc + ring bars, title + lyric clear of disc
            if (portrait) {
                val vr = min(min(w, h) * 0.27f, min(w * 0.30f,
                    (bottomLim - safeTop(u) - 72f * u - 104f * u - 110f * u - 28f * u - 140f * u) / 2f))
                    .coerceAtLeast(56f * u)
                val vy = safeTop(u) + 72f * u + vr
                drawDiscRing(g, cx, vy, vr, time, u, song, st, accent, accent2, spectrum)
                val titleY = vy + vr + 104f * u // below ring bars (reach vr+72u)
                val th = titleBlock(g, song, st, cx, titleY, w * 0.72f, u)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                centeredLyric(g, song, lt, st, cx, (lyricTop + bottomLim) / 2f,
                    w * 0.72f, u, 40f, Color.WHITE, argb(205, 255, 255, 255))
            } else { // landscape/square: disc left (shrunk), title+lyric right of disc
                val textX = w * 0.54f; val textW = w - pad - textX
                val vr = min(min(w, h) * 0.30f,
                    (textX - 24f * u - pad - 144f * u) / 2f).coerceAtLeast(56f * u)
                val vx = pad + 72f * u + vr
                drawDiscRing(g, vx, h / 2f, vr, time, u, song, st, accent, accent2, spectrum)
                val titleY = h * 0.34f
                val th = titleBlock(g, song, st, textX, titleY, textW, u, alignLeft = true)
                val lyricTop = titleBottom(titleY, th) + 28f * u
                centeredLyric(g, song, lt, st, textX + textW / 2f,
                    (lyricTop + lyricBottom) / 2f, textW, u, 40f,
                    Color.WHITE, argb(205, 255, 255, 255))
            }
        }
        24 -> { // Player card: cover/title never overlap, lyric inside card
            val cardW = if (portrait) w * 0.72f else min(w * 0.86f, 880f * u)
            val cardH = if (portrait) min(h * 0.44f, 560f * u) else min(h * 0.72f, 560f * u)
            val x0 = cx - cardW / 2
            val y0 = if (portrait) (safeTop(u) + h * 0.70f) / 2f - cardH / 2f // ends <= 0.70h
                     else h / 2f - cardH / 2
            val bob = (sin(time * 0.9) * 4f * u).toFloat()
            for (i in 3 downTo 1) { // shadow 60u dy28u alpha150, layered
                val grow = i * 14f * u
                g.color = argb(40, 0, 0, 0)
                g.fill(RoundRectangle2D.Float(x0 - grow / 2, y0 + bob + 28f * u * i / 3f - grow / 2,
                    cardW + grow, cardH + grow, 72f * u + grow, 72f * u + grow))
            }
            g.color = argb(238, 28, 28, 32)
            g.fill(RoundRectangle2D.Float(x0, y0 + bob, cardW, cardH, 72f * u, 72f * u))
            val cov = min(cardW * 0.32f, cardH * 0.52f) // cov <= 0.32 cardW
            val coverCx = x0 + cardW * 0.30f; val coverCy = y0 + bob + cardH * 0.40f
            drawCoverCard(g, coverCx, coverCy, cov, u, song, accent, accent2)
            val titleX = x0 + cardW * 0.52f // right of cover (cover ends at 0.46 cardW)
            val titleY = y0 + bob + cardH * 0.28f
            val th = titleBlock(g, song, st, titleX, titleY, cardW * 0.42f, u, alignLeft = true)
            val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val prog = if (dur > 0) (time / dur).coerceIn(0.0, 1.0) else 0.0
            val bx0 = x0 + 48f * u; val bx1 = x0 + cardW - 48f * u
            val lyricCy = y0 + bob + cardH * 0.79f
            val by = max(y0 + bob + cardH * 0.68f,
                max(coverCy + cov / 2f + 24f * u, titleBottom(titleY, th) + 24f * u))
                .coerceAtMost(lyricCy - 72f * u)
            g.color = argb(52, 255, 255, 255)
            g.fill(RoundRectangle2D.Float(bx0, by, bx1 - bx0, 7f * u, 8f * u, 8f * u))
            g.color = rgba(accent, 0.95)
            g.fill(RoundRectangle2D.Float(bx0, by, ((bx1 - bx0) * prog).toFloat(), 7f * u, 8f * u, 8f * u))
            g.color = Color.WHITE
            val knobX = bx0 + ((bx1 - bx0) * prog).toFloat()
            g.fill(Ellipse2D.Float(knobX - 11f * u, by + 3.5f * u - 11f * u, 22f * u, 22f * u))
            centeredLyric(g, song, lt, st, cx, lyricCy, cardW * 0.86f, u, 32f,
                Color.WHITE, argb(200, 255, 255, 255))
        }
        25 -> { // Spotify Canvas loop: full-bleed cover (cover-fit), 8s ping-pong zoom/pan
            val cover = song.cover
            if (cover != null) {
                val cycle = (time % 16.0) / 8.0
                val ping = if (cycle < 1) easeInOut(cycle) else easeInOut(2 - cycle)
                drawFull(g, cover, w, h, (1.08 + 0.10 * ping).toFloat(),
                    ((ping - 0.5) * 36f * u).toFloat())
                g.paint = LinearGradientPaint(0f, h * 0.55f, 0f, h.toFloat(),
                    floatArrayOf(0f, 1f), arrayOf(argb(0, 0, 0, 0), argb(190, 0, 0, 0)))
                g.fillRect(0, (h * 0.55f).roundToInt(), w, h)
            }
            titleBlock(g, song, st, cx, h * (if (portrait) 0.13f else 0.14f), w * 0.8f, u)
            // portrait: ends <= 0.72h, clear of watermark band; landscape <= h-64u
            centeredLyric(g, song, lt, st, cx, h * (if (portrait) 0.64f else 0.82f),
                w * 0.84f, u, 44f, Color.WHITE, argb(210, 255, 255, 255))
        }
        26 -> { // AI MV: one real image per lyric line (mood/meaning), multi-style transitions
            val imgs = st.footageImages
            if (imgs.isEmpty()) {
                titleBlock(g, song, st, cx, h * 0.16f, w * 0.8f, u)
                bigLyric(g, song, lt, st, accent, cx, h * (if (portrait) 0.52f else 0.56f),
                    w * 0.84f, u, 56f, glow = true)
                textMid(g, "逐句实景素材加载中…", cx, if (portrait) h * 0.68f else h * 0.88f,
                    fontFor(st, false, 500, 22f * u), argb(170, 255, 255, 255))
            } else {
                val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
                val cueIdx = cueAt(song, lt)
                // per-line images when count matches cues; else proportional fallback
                fun imgIndexFor(ci: Int): Int = when {
                    song.cues.isEmpty() -> 0
                    imgs.size >= song.cues.size -> ci.coerceIn(0, imgs.size - 1)
                    else -> (ci.coerceAtLeast(0) * imgs.size / max(1, song.cues.size))
                        .coerceIn(0, imgs.size - 1)
                }
                val cur = imgIndexFor(max(0, cueIdx))
                // real video/gif frames loop within the line (preview + export
                // both render by time, so the loop is frame-exact)
                fun frameFor(imgIdx: Int): BufferedImage {
                    val frames = st.footageFrames.getOrNull(imgIdx)
                    if (frames.isNullOrEmpty()) return imgs[imgIdx]
                    val fi = ((time * 1000.0 / max(40, st.footageFrameMs)).toLong()
                        .mod(frames.size.toLong())).toInt()
                    return frames[fi]
                }
                val cueStart = if (cueIdx >= 0) song.cues[cueIdx].t else 0.0
                val cueEnd = when {
                    cueIdx < 0 -> song.cues.firstOrNull()?.t ?: dur
                    cueIdx + 1 < song.cues.size -> song.cues[cueIdx + 1].t
                    else -> dur
                }
                // Beat-aligned preload crossfade centered on the lyric
                // boundary (50% on the beat), length snapped to the beat
                // grid; next image grade+blur caches warmed 1.6s ahead.
                val transDur = beatTransDur(max(0.4, cueEnd - cueStart))
                val nextStart = song.cues.getOrNull(cueIdx + 1)?.t
                if (nextStart != null && nextStart - lt < 1.6) {
                    val nImg = gradeImage(frameFor(imgIndexFor(cueIdx + 1)), st.footageStyle)
                    blurredImage(nImg) // preload warm
                }
                val targetCue: Int
                val tp: Double
                when {
                    nextStart != null && lt >= nextStart - transDur / 2 -> {
                        targetCue = cueIdx + 1
                        tp = ((lt - (nextStart - transDur / 2)) / transDur).coerceIn(0.0, 1.0)
                    }
                    cueIdx > 0 && lt < cueStart + transDur / 2 -> {
                        targetCue = cueIdx
                        tp = ((lt - (cueStart - transDur / 2)) / transDur).coerceIn(0.0, 1.0)
                    }
                    else -> { targetCue = max(0, cueIdx); tp = 1.0 }
                }
                val target = imgIndexFor(targetCue)
                val targetStart = song.cues.getOrNull(targetCue)?.t ?: cueStart
                val targetEnd = song.cues.getOrNull(targetCue + 1)?.t ?: dur
                val local = ((lt - targetStart) / max(0.5, targetEnd - targetStart)).coerceIn(0.0, 1.0)
                val ken = easeInOut(local)
                val panDir = if (target % 2 == 0) 1f else -1f
                val curZoom = (1.06 + 0.07 * ken).toFloat()
                val curPan = ((ken - 0.5) * 28f * u * panDir).toFloat()
                if (tp < 1.0 && targetCue > 0) {
                    val prev = imgIndexFor(targetCue - 1)
                    val prevStart = song.cues.getOrNull(targetCue - 1)?.t ?: 0.0
                    val prevLocal = ((lt - prevStart) / max(0.4, targetStart - prevStart)).coerceIn(0.0, 1.15)
                    val prevKen = easeInOut(min(1.0, prevLocal))
                    drawFull(g, gradeImage(frameFor(prev), st.footageStyle), w, h,
                        (1.06 + 0.07 * prevKen + 0.02 * tp).toFloat(),
                        ((prevKen - 0.5) * 28f * u * (if (prev % 2 == 0) 1f else -1f)).toFloat())
                    val p = smootherStep(tp)
                    val style = if (st.footageTransition in 1..5) st.footageTransition
                                else 1 + (targetCue % 5)
                    val img = gradeImage(frameFor(target), st.footageStyle)
                    when (style) {
                        2 -> drawFull(g, img, w, h,
                            (1.20 - 0.14 * p).toFloat(), curPan, p.toFloat())
                        3 -> drawFull(g, img, w, h,
                            1.12f, ((1 - p) * 48f * u * panDir + curPan).toFloat(), p.toFloat())
                        4 -> {
                            val savedT = g.transform
                            g.translate((1 - p) * w * 0.30 * panDir, 0.0)
                            drawFull(g, img, w, h, curZoom, curPan, (0.35 + 0.65 * p).toFloat())
                            g.transform = savedT
                        }
                        5 -> {
                            drawFull(g, blurredImage(img), w, h,
                                (1.12 - 0.06 * p).toFloat(), curPan, p.toFloat())
                            drawFull(g, img, w, h, curZoom, curPan,
                                smootherStep(((tp - 0.30) / 0.70).coerceIn(0.0, 1.0)).toFloat())
                        }
                        else -> drawFull(g, img, w, h,
                            curZoom + (0.03 * (1 - p)).toFloat(), curPan, p.toFloat())
                    }
                } else {
                    drawFull(g, gradeImage(frameFor(target), st.footageStyle), w, h, curZoom, curPan)
                }
                g.paint = LinearGradientPaint(0f, h * 0.52f, 0f, h.toFloat(),
                    floatArrayOf(0f, 1f), arrayOf(argb(0, 0, 0, 0), argb(205, 0, 0, 0)))
                g.fillRect(0, (h * 0.52f).roundToInt(), w, h)
                titleBlock(g, song, st, cx, h * (if (portrait) 0.12f else 0.13f), w * 0.8f, u)
                centeredLyric(g, song, lt, st, cx, h * (if (portrait) 0.64f else 0.80f),
                    w * 0.86f, u, 50f, Color.WHITE, argb(215, 255, 255, 255))
                // on-frame credit for the current line's real photo (layout safe:
                // portrait centered in the watermark band clear of time/mark,
                // landscape bottom-left opposite the time readout)
                val credit = st.footageCredits.getOrNull(cur).orEmpty()
                if (credit.isNotEmpty()) {
                    val short = credit.split(" · ").take(4).joinToString(" · ")
                    val cFont = fontFor(st, false, 500, 17f * u)
                    if (portrait) textMid(g, truncate(g, cFont, short, w * 0.50f),
                        cx, h * 0.735f, cFont, argb(150, 255, 255, 255))
                    else textMid(g, truncate(g, cFont, short, w * 0.55f),
                        pad, h - 30f * u, cFont, argb(150, 255, 255, 255), TAlign.LEFT)
                }
            }
        }
        27 -> { // 波形舞台: spotlights + big spectrum band (style-aware) + floor reflection
            val floorY = h * (if (portrait) 0.50f else 0.62f)
            val bandH = h * (if (portrait) 0.16f else 0.30f)
            val bandX = if (portrait) w * 0.08f else pad
            val bandW = if (portrait) w * 0.76f else w - pad * 2
            val sway = (sin(time * 0.55) * 0.05f).toFloat()
            for ((sx, col, dir) in listOf(Triple(w * 0.06f, accent, 1f),
                    Triple(w * 0.94f, accent2, -1f))) {
                val tx = cx + dir * w * 0.16f + sway * w * dir
                val cone = Path2D.Float()
                cone.moveTo(sx, -10f * u); cone.lineTo(tx - bandW * 0.20f, floorY)
                cone.lineTo(tx + bandW * 0.20f, floorY); cone.closePath()
                g.color = rgba(col, 0.10); g.fill(cone)
                g.color = rgba(mixWhite(col, 0.4), 0.85)
                val dr = 7f * u
                g.fill(Ellipse2D.Float(sx - dr, 16f * u - dr, dr * 2f, dr * 2f))
            }
            titleBlock(g, song, st, cx, h * (if (portrait) 0.14f else 0.15f), w * 0.8f, u)
            val bars = spectrumBars(72, time, spectrum)
            val beat = bars.average().toFloat().coerceIn(0f, 1f)
            g.paint = RadialGradientPaint(Point2D.Float(cx, floorY), bandW * 0.52f,
                floatArrayOf(0f, 1f), arrayOf(rgba(accent, 0.20 + 0.22 * beat), rgba(accent, 0.0)))
            g.fill(Ellipse2D.Float(cx - bandW * 0.52f, floorY - 26f * u, bandW * 1.04f, 52f * u))
            drawSpectrumBand(g, bandX, bandW, floorY, bandH, bars, u,
                st.spectrumStyle, accent, accent2)
            // floor reflection: same band flipped, clipped + faded
            val savedClip = g.clip; val savedT = g.transform; val savedComp = g.composite
            g.clip = Rectangle2D.Float(0f, floorY, w.toFloat(), bandH * 0.42f)
            g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.20f)
            g.translate(0.0, floorY * 2.0); g.scale(1.0, -1.0)
            drawSpectrumBand(g, bandX, bandW, floorY, bandH, bars, u,
                st.spectrumStyle, accent, accent2)
            g.transform = savedT; g.clip = savedClip; g.composite = savedComp
            g.stroke = BasicStroke(2.5f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.color = rgba(mixWhite(accent, 0.3), 0.75)
            g.draw(java.awt.geom.Line2D.Float(bandX, floorY, bandX + bandW, floorY))
            centeredLyric(g, song, lt, st, cx, h * (if (portrait) 0.64f else 0.82f),
                w * 0.84f, u, 48f, Color.WHITE, argb(210, 255, 255, 255))
        }
        28 -> { // 圆点星云: twinkling dot nebula orbiting a cover core
            val nebCy = h * (if (portrait) 0.36f else 0.46f)
            val nebR = min(w, h) * (if (portrait) 0.38f else 0.34f)
            fun hash(i: Int, salt: Int): Double {
                val v = sin(i * 12.9898 + salt * 78.233) * 43758.5453
                return v - floor(v)
            }
            for (i in 0 until 280) {
                val rr = sqrt(hash(i, 1)) * nebR
                val a = hash(i, 2) * 2 * PI + time * 0.03 * (1.3 - rr / nebR)
                val x = cx + (cos(a) * rr).toFloat()
                val y = nebCy + (sin(a) * rr * 0.78).toFloat()
                val tw = 0.5 + 0.5 * sin(time * (0.6 + hash(i, 3) * 1.4) + hash(i, 4) * 6.28)
                val dr = ((1.4 + 4.2 * hash(i, 5) * hash(i, 5)) * u * (0.75 + 0.45 * tw)).toFloat()
                val col = when {
                    hash(i, 6) < 0.42 -> accent
                    hash(i, 6) < 0.78 -> accent2
                    else -> Color.WHITE
                }
                g.color = rgba(col, 0.18 + 0.72 * tw)
                g.fill(Ellipse2D.Float(x - dr, y - dr, dr * 2f, dr * 2f))
            }
            val savedT = g.transform
            g.translate(cx.toDouble(), nebCy.toDouble()); g.rotate(-0.30 + sin(time * 0.18) * 0.03)
            g.stroke = BasicStroke(1.6f * u)
            g.color = rgba(mixWhite(accent, 0.3), 0.35)
            g.draw(Ellipse2D.Float(-nebR * 1.02f, -nebR * 0.34f, nebR * 2.04f, nebR * 0.68f))
            g.transform = savedT
            val coreR = nebR * 0.34f
            g.paint = RadialGradientPaint(Point2D.Float(cx, nebCy), coreR * 1.9f,
                floatArrayOf(0f, 1f), arrayOf(rgba(accent, 0.45), rgba(accent, 0.0)))
            g.fill(Ellipse2D.Float(cx - coreR * 1.9f, nebCy - coreR * 1.9f, coreR * 3.8f, coreR * 3.8f))
            val clip = g.clip
            g.clip = Ellipse2D.Float(cx - coreR, nebCy - coreR, coreR * 2f, coreR * 2f)
            val cover = song.cover
            if (cover != null) {
                val side = min(cover.width, cover.height)
                g.drawImage(cover, (cx - coreR).roundToInt(), (nebCy - coreR).roundToInt(),
                    (cx + coreR).roundToInt(), (nebCy + coreR).roundToInt(),
                    (cover.width - side) / 2, (cover.height - side) / 2,
                    (cover.width + side) / 2, (cover.height + side) / 2, null)
            } else {
                g.paint = GradientPaint(cx - coreR, nebCy - coreR, rgba(accent, 0.9),
                    cx + coreR, nebCy + coreR, rgba(accent2, 0.9))
                g.fillRect((cx - coreR).roundToInt(), (nebCy - coreR).roundToInt(),
                    (coreR * 2f).roundToInt(), (coreR * 2f).roundToInt())
            }
            g.clip = clip
            g.color = argb(90, 255, 255, 255); g.stroke = BasicStroke(2f * u)
            g.draw(Ellipse2D.Float(cx - coreR, nebCy - coreR, coreR * 2f, coreR * 2f))
            titleBlock(g, song, st, cx, h * (if (portrait) 0.13f else 0.14f), w * 0.8f, u)
            centeredLyric(g, song, lt, st, cx, h * (if (portrait) 0.66f else 0.79f),
                w * 0.84f, u, 48f, Color.WHITE, argb(210, 255, 255, 255))
        }
        29 -> { // 镜像剧场: proscenium arch, curtains, mirrored spectrum behind lyric
            val archX = pad * 0.7f; val archTop = safeTop(u)
            val archBottom = if (portrait) h * 0.72f else h - 64f * u
            val archW = w - archX * 2; val archH = archBottom - archTop
            val bars = spectrumBars(26, time, spectrum)
            val maxLen = w * (if (portrait) 0.32f else 0.36f)
            for (i in bars.indices) {
                val y = archTop + 132f * u + (archH - 228f * u) * i / max(1, bars.size - 1)
                val len = max(10f * u, bars[i] * maxLen)
                val bh = 9f * u
                g.color = if (i % 5 == 0) rgba(accent, 0.42) else argb(64, 255, 255, 255)
                g.fill(RoundRectangle2D.Float(cx - 10f * u - len, y - bh / 2f, len, bh, bh, bh))
                g.fill(RoundRectangle2D.Float(cx + 10f * u, y - bh / 2f, len, bh, bh, bh))
            }
            g.stroke = BasicStroke(3f * u)
            g.color = rgba(accent, 0.55)
            g.draw(RoundRectangle2D.Float(archX, archTop, archW, archH, 56f * u, 56f * u))
            g.stroke = BasicStroke(1.6f * u)
            g.color = argb(64, 255, 255, 255)
            g.draw(RoundRectangle2D.Float(archX + 14f * u, archTop + 14f * u,
                archW - 28f * u, archH - 28f * u, 44f * u, 44f * u))
            // curtains: folded drapes swaying gently at the hem
            val curtainW = w * (if (portrait) 0.10f else 0.09f)
            for (side in 0..1) {
                val folds = 7
                for (f in 0 until folds) {
                    val fx = if (side == 0) archX + curtainW * f / folds
                             else w - archX - curtainW + curtainW * f / folds
                    val sway = (sin(time * 0.5 + f * 0.7 + side * 2.1) * 5f * u).toFloat()
                    val shade = 0.45 + 0.4 * abs(sin(f * 1.35))
                    g.color = mixColor(accent, Color(8, 6, 10), shade.toFloat(), 0.88)
                    val drape = Path2D.Float()
                    drape.moveTo(fx, archTop)
                    drape.lineTo(fx + curtainW / folds + 1f, archTop)
                    drape.lineTo(fx + curtainW / folds + 1f + sway, archBottom)
                    drape.lineTo(fx + sway, archBottom)
                    drape.closePath(); g.fill(drape)
                }
            }
            for (i in 0 until 9) { // footlights
                val fx = archX + archW * (i + 0.5f) / 9f
                val pulse = 0.55 + 0.45 * sin(time * 2.2 + i * 0.9)
                val dr = 5f * u
                g.color = rgba(accent, 0.22 * pulse)
                g.fill(Ellipse2D.Float(fx - dr * 2.4f, archBottom - 16f * u - dr * 2.4f, dr * 4.8f, dr * 4.8f))
                g.color = rgba(mixWhite(accent, 0.55), 0.9 * pulse)
                g.fill(Ellipse2D.Float(fx - dr / 2f, archBottom - 16f * u - dr / 2f, dr, dr))
            }
            val titleY = archTop + 64f * u
            val th = titleBlock(g, song, st, cx, titleY, w * 0.72f, u)
            val lyricTop = titleBottom(titleY, th) + 24f * u
            bigLyric(g, song, lt, st, accent, cx, (lyricTop + archBottom - 40f * u) / 2f,
                w * 0.72f, u, 54f, glow = true)
        }
        30 -> { // 极光幕: flowing aurora ribbons over stars, lyric below
            fun hash(i: Int, salt: Int): Double {
                val v = sin(i * 12.9898 + salt * 78.233) * 43758.5453
                return v - floor(v)
            }
            for (i in 0 until 130) {
                val x = (hash(i, 11) * w).toFloat(); val y = (hash(i, 12) * h * 0.62).toFloat()
                val tw = 0.5 + 0.5 * sin(time * (0.8 + hash(i, 13)) + hash(i, 14) * 6.28)
                val dr = ((0.9 + 1.8 * hash(i, 15)) * u).toFloat()
                g.color = argb((60 + 150 * tw).roundToInt(), 255, 255, 255)
                g.fill(Ellipse2D.Float(x - dr, y - dr, dr * 2f, dr * 2f))
            }
            val moonX = w * 0.79f; val moonY = h * (if (portrait) 0.15f else 0.17f)
            val moonR = min(w, h) * 0.045f
            g.color = rgba(mixWhite(accent2, 0.72), 0.92)
            g.fill(Ellipse2D.Float(moonX - moonR, moonY - moonR, moonR * 2f, moonR * 2f))
            g.color = argb(210, 10, 12, 18)
            g.fill(Ellipse2D.Float(moonX - moonR * 0.25f, moonY - moonR * 1.05f, moonR * 1.9f, moonR * 1.9f))
            for (k in 0 until 4) {
                val col = if (k % 2 == 0) accent else accent2
                val baseY = h * (0.08f + 0.065f * k)
                val ribbon = Path2D.Float()
                val steps = 48
                for (s in 0..steps) {
                    val fx = s.toFloat() / steps; val x = fx * w
                    val y = baseY + (sin(fx * 5.2 + time * 0.35 + k * 1.4) * 34f * u +
                        sin(fx * 11.0 - time * 0.22 + k) * 13f * u).toFloat()
                    if (s == 0) ribbon.moveTo(x, y) else ribbon.lineTo(x, y)
                }
                for (s in steps downTo 0) {
                    val fx = s.toFloat() / steps; val x = fx * w
                    val y = baseY + h * 0.17f +
                        (sin(fx * 4.4 - time * 0.28 + k * 1.9) * 40f * u).toFloat()
                    ribbon.lineTo(x, y)
                }
                ribbon.closePath()
                g.paint = LinearGradientPaint(0f, baseY, 0f, baseY + h * 0.20f,
                    floatArrayOf(0f, 1f), arrayOf(rgba(col, 0.34), rgba(col, 0.0)))
                g.fill(ribbon)
            }
            g.paint = LinearGradientPaint(0f, h * 0.48f, 0f, h.toFloat(),
                floatArrayOf(0f, 1f), arrayOf(argb(0, 0, 0, 0), argb(170, 0, 0, 0)))
            g.fillRect(0, (h * 0.48f).roundToInt(), w, h)
            val titleY = h * (if (portrait) 0.47f else 0.50f)
            val th = titleBlock(g, song, st, cx, titleY, w * 0.8f, u)
            val lyricTop = titleBottom(titleY, th) + 24f * u
            centeredLyric(g, song, lt, st, cx, (lyricTop + lyricBottom) / 2f,
                w * 0.84f, u, 50f, Color.WHITE, argb(212, 255, 255, 255))
        }
        31 -> { // 拍立得: gently swaying instant-photo card, caption on the strip
            val availH = h * (if (portrait) 0.46f else 0.56f)
            val cardW = min(if (portrait) w * 0.60f else w * 0.30f, availH / 1.17f)
            val cardH = cardW * 1.17f
            val cardTop = (if (portrait) safeTop(u) else 44f * u) + 16f * u
            val cardCy = cardTop + cardH / 2f
            val swayDeg = sin(time * 0.45) * 1.1
            for ((rot, alpha) in listOf(4.5 to 46, -5.5 to 32)) { // ghost cards behind
                val savedT = g.transform
                g.translate(cx.toDouble(), cardCy.toDouble()); g.rotate(Math.toRadians(rot))
                g.color = argb(alpha, 255, 255, 255)
                g.fill(RoundRectangle2D.Float(-cardW / 2f, -cardH / 2f, cardW, cardH, 14f * u, 14f * u))
                g.transform = savedT
            }
            val savedT = g.transform
            g.translate(cx.toDouble(), cardCy.toDouble()); g.rotate(Math.toRadians(swayDeg))
            g.color = argb(120, 0, 0, 0)
            g.fill(RoundRectangle2D.Float(-cardW / 2f + 10f * u, -cardH / 2f + 18f * u,
                cardW, cardH, 14f * u, 14f * u))
            g.color = Color(250, 247, 240)
            g.fill(RoundRectangle2D.Float(-cardW / 2f, -cardH / 2f, cardW, cardH, 14f * u, 14f * u))
            val inset = cardW * 0.07f; val photo = cardW - inset * 2f
            val px = -photo / 2f; val py = -cardH / 2f + inset
            val clip = g.clip
            g.clip = Rectangle2D.Float(px, py, photo, photo)
            val cover = song.cover
            if (cover != null) {
                val zoom = 1.02f + 0.015f * sin(time * 0.4).toFloat()
                val side = min(cover.width, cover.height)
                val dw = photo * zoom
                g.drawImage(cover, (px + (photo - dw) / 2f).roundToInt(),
                    (py + (photo - dw) / 2f).roundToInt(),
                    (px + (photo + dw) / 2f).roundToInt(), (py + (photo + dw) / 2f).roundToInt(),
                    (cover.width - side) / 2, (cover.height - side) / 2,
                    (cover.width + side) / 2, (cover.height + side) / 2, null)
            } else {
                g.paint = GradientPaint(px, py, rgba(accent, 0.85),
                    px + photo, py + photo, rgba(accent2, 0.85))
                g.fillRect(px.roundToInt(), py.roundToInt(), photo.roundToInt(), photo.roundToInt())
                textMid(g, "♪", 0f, py + photo / 2f, fontFor(st, false, 700, photo * 0.30f),
                    argb(220, 255, 255, 255))
            }
            g.clip = clip
            g.color = argb(36, 0, 0, 0); g.stroke = BasicStroke(1.4f * u)
            g.draw(Rectangle2D.Float(px, py, photo, photo))
            // tape strip
            val savedT2 = g.transform
            g.translate(0.0, (-cardH / 2f).toDouble()); g.rotate(Math.toRadians(-3.0))
            g.color = rgba(accent, 0.45)
            g.fill(RoundRectangle2D.Float(-cardW * 0.16f, -13f * u, cardW * 0.32f, 26f * u, 6f * u, 6f * u))
            g.transform = savedT2
            // caption on the white strip (dark ink)
            val stripTop = py + photo
            val titleFont = fontFor(st, false, 700,
                fitSize(g, st.fontFamily, false, 700, cardW * 0.078f, song.title,
                    cardW * 0.84f, cardW * 0.04f))
            textMid(g, truncate(g, titleFont, song.title, cardW * 0.84f), 0f,
                stripTop + cardW * 0.115f, titleFont, Color(38, 36, 40))
            val subFont = fontFor(st, false, 500, cardW * 0.052f)
            textMid(g, truncate(g, subFont, song.artist, cardW * 0.84f), 0f,
                stripTop + cardW * 0.20f, subFont, Color(120, 116, 122))
            g.transform = savedT
            centeredLyric(g, song, lt, st, cx, h * (if (portrait) 0.65f else 0.76f),
                w * 0.84f, u, 48f, Color.WHITE, argb(210, 255, 255, 255))
        }
        32 -> { // 电台调频: FM dial, needle tracks song progress, mini spectrum
            titleBlock(g, song, st, cx, h * (if (portrait) 0.14f else 0.15f), w * 0.8f, u)
            val cardW = w * (if (portrait) 0.72f else 0.68f)
            val cardH = h * (if (portrait) 0.20f else 0.32f)
            val cardX = cx - cardW / 2f; val cardY = h * (if (portrait) 0.29f else 0.28f)
            g.color = argb(158, 10, 10, 16)
            g.fill(RoundRectangle2D.Float(cardX, cardY, cardW, cardH, 30f * u, 30f * u))
            g.color = argb(52, 255, 255, 255); g.stroke = BasicStroke(1.6f * u)
            g.draw(RoundRectangle2D.Float(cardX, cardY, cardW, cardH, 30f * u, 30f * u))
            val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val prog = if (dur > 0) (time / dur).coerceIn(0.0, 1.0) else 0.0
            val sweep = easeOutCubic(min(1.0, time / 1.8))
            val needleF = (prog * sweep + sin(time * 7.0) * 0.0012).coerceIn(0.0, 1.0)
            val freq = 87.5 + needleF * 20.5
            val mono = monoId(st)
            textMid(g, "FM", cardX + 44f * u, cardY + 40f * u,
                fontFor(st.copy(fontFamily = mono), false, 900, 30f * u),
                rgba(accent, 0.95), TAlign.LEFT)
            textMid(g, "%.1f MHz".format(freq), cardX + cardW - 44f * u, cardY + 40f * u,
                fontFor(st.copy(fontFamily = mono), false, 900, 34f * u),
                Color.WHITE, TAlign.RIGHT)
            for (k in 0 until 3) { // signal arcs
                val phase = (time * 0.9 + k * 0.33) % 1.0
                g.stroke = BasicStroke(3f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = rgba(accent, 0.85 * (1.0 - phase))
                val rr = (10f + k * 11f) * u
                g.draw(java.awt.geom.Arc2D.Float(cardX + 96f * u - rr, cardY + 40f * u - rr,
                    rr * 2f, rr * 2f, -50f, 100f, java.awt.geom.Arc2D.OPEN))
            }
            val scaleX0 = cardX + 44f * u; val scaleX1 = cardX + cardW - 44f * u
            val scaleY = cardY + cardH * 0.52f
            g.stroke = BasicStroke(2f * u)
            g.color = argb(90, 255, 255, 255)
            g.draw(java.awt.geom.Line2D.Float(scaleX0, scaleY, scaleX1, scaleY))
            var f = 87.5
            while (f <= 108.01) {
                val fx = scaleX0 + ((f - 87.5) / 20.5).toFloat() * (scaleX1 - scaleX0)
                val major = abs(f - f.roundToInt()) < 0.01 && f.roundToInt() % 2 == 0
                val tickH = (if (major) 20f else 10f) * u
                g.color = if (major) argb(200, 255, 255, 255) else argb(110, 255, 255, 255)
                g.draw(java.awt.geom.Line2D.Float(fx, scaleY - tickH / 2f, fx, scaleY + tickH / 2f))
                if (major && f.roundToInt() % 4 == 0)
                    textMid(g, "${f.roundToInt()}", fx, scaleY + 34f * u,
                        fontFor(st.copy(fontFamily = mono), false, 500, 19f * u),
                        argb(170, 255, 255, 255))
                f += 0.5
            }
            val needleX = scaleX0 + needleF.toFloat() * (scaleX1 - scaleX0)
            g.stroke = BasicStroke(7f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.color = rgba(accent, 0.28)
            g.draw(java.awt.geom.Line2D.Float(needleX, scaleY - 34f * u, needleX, scaleY + 34f * u))
            g.stroke = BasicStroke(3f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.color = rgba(mixWhite(accent, 0.35), 0.98)
            g.draw(java.awt.geom.Line2D.Float(needleX, scaleY - 34f * u, needleX, scaleY + 34f * u))
            val tri = Path2D.Float()
            tri.moveTo(needleX - 9f * u, scaleY - 48f * u)
            tri.lineTo(needleX + 9f * u, scaleY - 48f * u)
            tri.lineTo(needleX, scaleY - 34f * u); tri.closePath()
            g.color = rgba(accent, 0.95); g.fill(tri)
            if (st.showSpectrum) {
                val bars = spectrumBars(44, time, spectrum)
                drawSpectrumBand(g, scaleX0, scaleX1 - scaleX0, cardY + cardH - 20f * u,
                    30f * u, bars, u, st.spectrumStyle, accent, accent2)
            }
            centeredLyric(g, song, lt, st, cx, h * (if (portrait) 0.65f else 0.81f),
                w * 0.84f, u, 48f, Color.WHITE, argb(210, 255, 255, 255))
        }
        33 -> { // 自定义版式: drag-editor block positions, clamped layout-safe
            fun clampX(v: Float) = v.coerceIn(0.10f, 0.90f)
            fun clampY(v: Float) = if (portrait) v.coerceIn(0.14f, 0.68f) else v.coerceIn(0.12f, 0.84f)
            val coverSize = (min(w, h) * 0.44f * st.customCoverScale)
                .coerceIn(80f * u, if (portrait) w * 0.60f else h * 0.72f)
            val coverCx = (clampX(st.customCoverX) * w)
                .coerceIn(coverSize / 2f + 12f * u, w - coverSize / 2f - 12f * u)
            val coverCy = (clampY(st.customCoverY) * h)
                .coerceIn(safeTop(u) + coverSize / 2f,
                    (if (portrait) h * 0.72f else h - 64f * u) - coverSize / 2f)
            drawCoverCard(g, coverCx, coverCy, coverSize, u, song, accent, accent2)
            titleBlock(g, song, st, clampX(st.customTitleX) * w, clampY(st.customTitleY) * h,
                w * (if (portrait) 0.72f else 0.52f), u)
            centeredLyric(g, song, lt, st, clampX(st.customLyricX) * w,
                clampY(st.customLyricY) * h, w * (if (portrait) 0.72f else 0.56f), u, 48f,
                Color.WHITE, argb(212, 255, 255, 255))
        }
        36 -> { // 紫夜卡片: intro card -> skeleton, cover-card bg 3 states
            val bpm = seaEstBpm(song)
            val titleUp = song.title.ifEmpty { "UNTITLED" }.uppercase()
            val cs36 = coverStyle(song, accent)
            val lav = cs36.accent
            val ampC = if (spectrum != null && spectrum.isNotEmpty())
                (spectrum.average() * 2.2).coerceIn(0.0, 1.4) else 0.55 + 0.25 * sin(time * 0.23)
            val energy = (0.25 + ampC * 0.65).coerceIn(0.15, 1.0)
            val durC = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            if (st.showIntroCard && time < st.introCardSec) {
                // 片头: purple blur + noise, center square cover, BPM, title
                drawCardBg(g, w, h, song, time, energy, accent, u, -1)
                g.color = argb(90, 40, 24, 90); g.fillRect(0, 0, w, h)
                val cardSize = h * 0.45f
                val enterI = easeOutCubic((time / 0.7).coerceIn(0.0, 1.0)).toFloat()
                drawCoverCardImg(g, song, w / 2f, h * 0.40f, cardSize * (0.92f + 0.08f * enterI), u, enterI)
                textMid(g, "$bpm BPM", w / 2f, h * 0.40f + cardSize / 2 + 34f * u,
                    fontFor(st, false, 700, 24f * u), lav, TAlign.CENTER)
                val tSizeI = fitSize(g, st.fontFamily, false, 900, 44f * u, titleUp, w * 0.8f, 22f * u)
                textMid(g, titleUp, w / 2f, h * 0.40f + cardSize / 2 + 78f * u,
                    fontFor(st, false, 900, tSizeI), cs36.text, TAlign.CENTER)
                if (song.artist.isNotEmpty())
                    textMid(g, song.artist, w / 2f, h * 0.40f + cardSize / 2 + 112f * u,
                        fontFor(st, false, 500, 20f * u), argb(190, 220, 210, 255), TAlign.CENTER)
            } else {
                val frac = if (durC > 0) time / durC else 0.0
                val state = when {
                    st.animEffect in 1..3 -> st.animEffect - 1
                    energy > 0.72 -> 1
                    frac < 0.34 -> 0
                    frac < 0.67 -> 1
                    else -> 2
                }
                drawCardBg(g, w, h, song, time, energy, accent, u, state)
                val tSize = fitSize(g, st.fontFamily, false, 900, 40f * u, titleUp, w * 0.27f, 20f * u)
                textMid(g, titleUp, pad, pad + 18f * u, fontFor(st, false, 900, tSize),
                    cs36.text, TAlign.LEFT)
                if (song.artist.isNotEmpty())
                    textMid(g, song.artist, pad, pad + 52f * u, fontFor(st, false, 500, 19f * u),
                        argb(200, 220, 210, 255), TAlign.LEFT)
                textMid(g, "$bpm BPM", w - pad, pad + 18f * u,
                    fontFor(st, false, 900, 30f * u), cs36.text, TAlign.RIGHT)
                // cumulative kick counter
                val count = (floor((time - 3.0) * bpm / 60.0).toInt() + 1).coerceAtLeast(1)
                val beatPhase = ((time - 3.0) * bpm / 60.0) % 1.0
                val pulse = 1f + 0.08f * exp(-beatPhase * 6).toFloat()
                val cSize = h * 0.24f * pulse / max(1f, count.toString().length * 0.62f)
                val cFont = fontFor(st, false, 900, cSize)
                textMid(g, count.toString(), w * 0.865f + 3f * u, h * 0.42f + 3f * u, cFont,
                    argb(210, 0, 0, 0), TAlign.CENTER)
                textMid(g, count.toString(), w * 0.865f, h * 0.42f, cFont, cs36.text, TAlign.CENTER)
                textMid(g, "下底鼓", w * 0.865f, h * 0.42f + cSize * 0.62f,
                    fontFor(st, false, 700, 22f * u), lav, TAlign.CENTER)
                // structure commentary subtitle
                val (pre, key) = cardCommentary(time, count, energy, durC)
                val sub = pre + key
                val subY = h * 0.68f
                val sSize = fitSize(g, st.fontFamily, false, 900, h * 0.052f * st.fontScale, sub, w * 0.72f, 22f * u)
                val sFont = fontFor(st, false, 900, sSize)
                val totalW = measure(g, sFont, sub)
                var sx = (w - totalW) / 2f
                for ((part, col) in listOf(pre to cs36.text, key to lav)) {
                    val pw = measure(g, sFont, part)
                    textMid(g, part, sx + pw / 2 + 2.5f * u, subY + 2.5f * u, sFont,
                        argb(210, 2, 0, 16), TAlign.CENTER)
                    textMid(g, part, sx + pw / 2, subY, sFont, col, TAlign.CENTER)
                    sx += pw
                }
                // HUD with rotating labels + waveform backing
                val bars = spectrumBars(72, time, spectrum)
                fun bandDb(from: Int, to: Int): Int {
                    val avg = bars.slice(from until to).average()
                    return (-58 + 55 * avg).roundToInt().coerceIn(-65, -3)
                }
                val labels = if (time < 12) listOf("低音", "人声", "旋律")
                    else listOf("底鼓", "低音", "人声")
                val hudY = h * 0.812f
                labels.forEachIndexed { i, label ->
                    val gx = w * (0.20f + i * 0.30f)
                    val db = bandDb(i * 24, i * 24 + 24)
                    textMid(g, label, gx, hudY, fontFor(st, false, 700, 20f * u),
                        argb(215, 215, 200, 255), TAlign.CENTER)
                    val vFont = fontFor(st, false, 900, 40f * u)
                    val vw = measure(g, vFont, "$db")
                    textMid(g, "$db", gx - 16f * u, hudY + 38f * u, vFont, cs36.text, TAlign.CENTER)
                    textMid(g, "dB", gx - 16f * u + vw / 2 + 20f * u, hudY + 38f * u,
                        fontFor(st, false, 700, 20f * u), lav, TAlign.CENTER)
                }
                val waveY = h * 0.945f
                val wBars = spectrumBars(110, time, spectrum)
                g.stroke = BasicStroke(1.6f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                for (i in wBars.indices) {
                    val x = pad + (w - pad * 2) * i / (wBars.size - 1)
                    val bh = 3f * u + wBars[i] * 15f * u
                    g.color = if (durC > 0 && i.toFloat() / wBars.size <= time / durC) lav
                        else argb(110, 170, 150, 230)
                    g.drawLine(x.roundToInt(), (waveY - bh).roundToInt(), x.roundToInt(), (waveY + bh).roundToInt())
                }
                val nodes = listOf("低音抽" to 0.18, "鼓进" to 0.30, "人声让" to 0.70, "三连" to 0.93, "亮" to 0.98)
                for ((label, f) in nodes) {
                    val x = pad + (w - pad * 2) * f.toFloat()
                    g.color = lav
                    g.fill(Ellipse2D.Float(x - 3f * u, waveY - 3f * u, 6f * u, 6f * u))
                    textMid(g, label, x, waveY - 24f * u, fontFor(st, false, 500, 16f * u),
                        argb(185, 215, 200, 255), TAlign.CENTER)
                }
            }
        }
        35 -> { // 夜海 dB: procedural night-sea animation driven by lyric mood
            // + genre energy; HUD counter / dB meters / waveform timeline.
            val idxS = cueAt(song, lt); val effS = max(0, idxS)
            val energy = seaEnergy(spectrum, time)
            val mood = seaMood(song, effS)
            val (scene, seaAccent) = seaScene(song)
            if (st.footageImages.isNotEmpty()) {
                val fr = st.footageImages[((time * 5).toInt() % st.footageImages.size + st.footageImages.size) % st.footageImages.size]
                drawFull(g, fr, w, h, 1.04f + 0.03f * energy.toFloat(), sin(time * 0.05).toFloat() * 8f * u)
                g.color = argb(70, 6, 16, 40); g.fillRect(0, 0, w, h)
            } else drawSeaBg(g, w, h, time, energy, mood, u, scene)
            val bpm = seaEstBpm(song)
            val beat = time * bpm / 60.0
            val beatPhase = beat - floor(beat)
            val titleUp = song.title.ifEmpty { "UNTITLED" }.uppercase()
            val stackedS = h >= w
            // opening: huge outlined watermark title, retreats by ~5s
            if (time < 6.0) {
                val a = if (time < 3.6) 90 else (90 * (1 - (time - 3.6) / 2.4)).roundToInt()
                if (a > 0) {
                    val ws = fitSize(g, st.fontFamily, false, 900, h * 0.20f, titleUp, w * 0.92f, 30f * u)
                    val wf = fontFor(st, false, 900, ws)
                    g.font = wf; g.color = argb(a, 190, 220, 255)
                    g.stroke = BasicStroke(1.8f * u)
                    val tw = measure(g, wf, titleUp)
                    val outline = wf.createGlyphVector(g.fontRenderContext, titleUp).outline
                    val oldT = g.transform
                    g.translate((w - tw) / 2.0, h * 0.42)
                    g.draw(outline); g.transform = oldT
                }
            }
            // top-left title / top-right BPM
            val tSize = fitSize(g, st.fontFamily, false, 900, 40f * u, titleUp,
                w * (if (stackedS) 0.52f else 0.27f), 20f * u)
            textMid(g, titleUp, pad, pad + 18f * u, fontFor(st, false, 900, tSize),
                argb(245, 245, 250, 255), TAlign.LEFT)
            textMid(g, "≈$bpm BPM", w - pad, pad + 18f * u,
                fontFor(st, false, 900, 30f * u), argb(235, 235, 245, 255), TAlign.RIGHT)
            // big counter right-middle, pulses on the beat
            val count = (floor(beat).toInt() % 8) + 1
            val pulse = 1f + 0.10f * exp(-beatPhase * 6).toFloat()
            val cSize = h * (if (stackedS) 0.13f else 0.24f) * pulse
            val cFont = fontFor(st, false, 900, cSize)
            val cxC = w * (if (stackedS) 0.80f else 0.865f)
            val cyC = h * (if (stackedS) 0.30f else 0.42f)
            textMid(g, count.toString(), cxC + 3f * u, cyC + 3f * u, cFont,
                argb(190, 2, 8, 24), TAlign.CENTER)
            textMid(g, count.toString(), cxC, cyC, cFont, Color.WHITE, TAlign.CENTER)
            textMid(g, "下底鼓", cxC, cyC + cSize * 0.62f, fontFor(st, false, 700, 22f * u),
                argb(220, 190, 220, 250), TAlign.CENTER)
            // Chinese big subtitle at ~62% height, hard cut per cue,
            // karaoke-progress chars highlighted light blue
            val cue = song.cues.getOrNull(effS)
            val sub = when {
                cue == null -> titleUp
                st.showTrans && cue.zh.isNotEmpty() -> cue.zh
                else -> cue.en
            }
            val nextT = song.cues.getOrNull(effS + 1)?.t ?: (cue?.t?.plus(4) ?: 4.0)
            val progCue = if (cue == null) 0.0 else
                ((lt - cue.t) / max(0.5, nextT - cue.t)).coerceIn(0.0, 1.0)
            val subY = h * (if (stackedS) 0.55f else 0.62f)
            val sSize = fitSize(g, st.fontFamily, false, 900, h * 0.052f * st.fontScale,
                sub, w * (if (stackedS) 0.86f else 0.72f), 22f * u)
            val sFont = fontFor(st, false, 900, sSize)
            val hiCount = (sub.length * progCue).roundToInt().coerceIn(0, sub.length)
            val hi = sub.take(hiCount); val rest = sub.drop(hiCount)
            val totalW = measure(g, sFont, sub)
            var sx = (w - totalW) / 2f
            for ((part, col) in listOf(hi to seaAccent, rest to Color.WHITE)) {
                if (part.isEmpty()) continue
                val pw = measure(g, sFont, part)
                textMid(g, part, sx + pw / 2 + 2.5f * u, subY + 2.5f * u, sFont,
                    argb(200, 2, 8, 24), TAlign.CENTER)
                textMid(g, part, sx + pw / 2, subY, sFont, col, TAlign.CENTER)
                sx += pw
            }
            if (cue != null && st.showTrans && cue.zh.isNotEmpty() && cue.en.isNotEmpty())
                textMid(g, truncate(g, fontFor(st, false, 500, 20f * u), cue.en, w * 0.7f),
                    w / 2f, subY + sSize * 0.85f, fontFor(st, false, 500, 20f * u),
                    argb(170, 200, 222, 248), TAlign.CENTER)
            // bottom HUD: three band dB meters from spectrum thirds
            val bars = spectrumBars(72, time, spectrum)
            fun bandDb(from: Int, to: Int): Int {
                val avg = bars.slice(from until to).average()
                return (-44 + 38 * avg).roundToInt().coerceIn(-48, -3)
            }
            val hudY = h * (if (stackedS) 0.655f else 0.812f)
            val groups = listOf(Triple("底鼓", bandDb(0, 12), "▲"),
                Triple("低音", bandDb(12, 36), "●"), Triple("旋律", bandDb(36, 72), "···"))
            groups.forEachIndexed { i, (label, db, icon) ->
                val gx = w * (0.20f + i * 0.30f)
                textMid(g, "$icon $label", gx, hudY, fontFor(st, false, 700, 20f * u),
                    argb(210, 180, 215, 250), TAlign.CENTER)
                val vFont = fontFor(st, false, 900, 40f * u)
                val vText = "$db"
                val vw = measure(g, vFont, vText)
                textMid(g, vText, gx - 16f * u, hudY + 38f * u, vFont, Color.WHITE, TAlign.CENTER)
                textMid(g, "dB", gx - 16f * u + vw / 2 + 20f * u, hudY + 38f * u,
                    fontFor(st, false, 700, 20f * u), seaAccent, TAlign.CENTER)
            }
            // waveform structure timeline with section nodes
            val waveY = h * (if (stackedS) 0.715f else 0.945f)
            val durS = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val wBars = spectrumBars(110, time, spectrum)
            g.stroke = BasicStroke(1.6f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            for (i in wBars.indices) {
                val x = pad + (w - pad * 2) * i / (wBars.size - 1)
                val bh = (3 + wBars[i] * 15f * u)
                val played = durS > 0 && i.toFloat() / wBars.size <= time / durS
                g.color = if (played) seaAccent else argb(110, 120, 170, 225)
                g.drawLine(x.roundToInt(), (waveY - bh).roundToInt(), x.roundToInt(), (waveY + bh).roundToInt())
            }
            val sections = listOf("前奏" to 0.0, "主歌" to 0.22, "副歌" to 0.48, "间奏" to 0.72, "尾声" to 0.92)
            for ((label, frac) in sections) {
                val x = pad + (w - pad * 2) * frac.toFloat()
                g.color = argb(200, 190, 220, 250)
                g.fill(Ellipse2D.Float(x - 3f * u, waveY - 3f * u, 6f * u, 6f * u))
                textMid(g, label, x, waveY - 24f * u, fontFor(st, false, 500, 16f * u),
                    argb(170, 180, 215, 250), TAlign.CENTER)
            }
        }
        34 -> { // 深蓝夜幕: navy radial, left micro-label + huge uppercase title,
            // right glowing rotating disc, restrained lyric, footer + page no.
            val durN = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val label = listOf(song.artist, if (durN > 0) fmtTime(durN) else "")
                .filter { it.isNotEmpty() }.joinToString("  ·  ")
            val titleUp = song.title.ifEmpty { "UNTITLED" }.uppercase()
            val idxN = cueAt(song, lt); val effIdx = max(0, idxN)
            val lyricText = if (song.cues.isNotEmpty()) song.cues[effIdx].en else ""
            val lyricZh = if (song.cues.isNotEmpty() && st.showTrans &&
                song.cues[effIdx].zh.isNotEmpty() && song.cues[effIdx].zh != lyricText)
                song.cues[effIdx].zh else ""
            val nextText = if (effIdx + 1 < song.cues.size) song.cues[effIdx + 1].en else ""
            val enter = cueEnter(song, idxN, lt)
            val rise = ((1 - enter) * 14f * u).toFloat()
            fun lyricBlock(x: Float, topY: Float, maxW: Float, align: TAlign) {
                if (lyricText.isEmpty()) return
                val (ls, lLines) = wrapMax2(g, st, false, 700, 34f * u * st.fontScale, lyricText, maxW, 20f * u)
                val lh = ls * 1.3f
                val font = fontFor(st, false, 700, ls)
                lLines.forEachIndexed { i, line ->
                    textMid(g, line, x, topY + rise + lh * (i + 0.5f), font,
                        argb((242 * enter).roundToInt(), 245, 248, 255), align)
                }
                var y = topY + rise + lLines.size * lh
                if (lyricZh.isNotEmpty()) {
                    val (zs, zLines) = wrapMax2(g, st, false, 500, 21f * u, lyricZh, maxW, 14f * u)
                    val zFont = fontFor(st, false, 500, zs)
                    zLines.forEachIndexed { i, line ->
                        textMid(g, line, x, y + 10f * u + zs * 1.3f * (i + 0.5f), zFont,
                            argb((185 * enter).roundToInt(), 168, 196, 235), align)
                    }
                    y += 10f * u + zLines.size * zs * 1.3f
                }
                if (nextText.isNotEmpty()) {
                    val nFont = fontFor(st, false, 500, 22f * u)
                    textMid(g, truncate(g, nFont, nextText, maxW), x, y + 30f * u, nFont,
                        argb(96, 200, 216, 242), align)
                }
            }
            fun thinSpectrum(x0: Float, x1: Float, y: Float) {
                if (!st.showSpectrum) return
                val bars = spectrumBars(48, time, spectrum)
                val path = Path2D.Float()
                for (i in bars.indices) {
                    val x = x0 + (x1 - x0) * i / (bars.size - 1)
                    val yy = y - bars[i] * 13f * u
                    if (i == 0) path.moveTo(x, yy) else path.lineTo(x, yy)
                }
                g.stroke = BasicStroke(2f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = argb(120, 130, 175, 240); g.draw(path)
            }
            val footer = listOf(song.artist, song.album, song.title)
                .filter { it.isNotEmpty() }.joinToString("  ·  ").uppercase()
            val pageNo = if (song.cues.isEmpty()) "01 / 01" else
                "${(effIdx + 1).toString().padStart(2, '0')} / ${song.cues.size.toString().padStart(2, '0')}"
            val stackedN = h >= w
            if (stackedN) {
                val left = if (portrait) w * 0.14f else 52f * u
                val colW = if (portrait) w * 0.72f else w - 104f * u
                val labelY = (if (portrait) h * 0.09f else 36f * u) + 26f * u
                nightLabel(g, st, label, left, labelY, u, colW, TAlign.LEFT)
                val (ts, tLines) = wrapMax2(g, st, false, 900, 62f * u, titleUp, colW, 30f * u)
                val tFont = fontFor(st, false, 900, ts)
                    .deriveFont(mapOf(java.awt.font.TextAttribute.TRACKING to 0.04f))
                val tLH = ts * 1.14f
                tLines.forEachIndexed { i, line ->
                    textMid(g, line, left, labelY + 30f * u + tLH * (i + 0.5f), tFont,
                        Color(246, 248, 252), TAlign.LEFT)
                }
                val titleBot = labelY + 30f * u + tLines.size * tLH
                val vr = min(w * 0.27f, h * 0.145f)
                val discCy = min(titleBot + vr + 34f * u, h * (if (portrait) 0.47f else 0.50f))
                drawNightDisc(g, cx, discCy, vr, time, u, song)
                lyricBlock(cx, discCy + vr + 40f * u, colW, TAlign.CENTER)
                thinSpectrum(cx - colW * 0.32f, cx + colW * 0.32f,
                    if (portrait) h * 0.695f else h - 86f * u)
                val footY = if (portrait) h * 0.72f else h - 48f * u
                nightLabel(g, st, footer, left, footY, u, colW * 0.78f, TAlign.LEFT, 130)
                nightLabel(g, st, pageNo, left + colW, footY, u, colW * 0.2f, TAlign.RIGHT, 130)
            } else {
                val left = w * 0.055f; val colW = w * 0.54f
                nightLabel(g, st, label, left, h * 0.335f, u, colW, TAlign.LEFT)
                val (ts, tLines) = wrapMax2(g, st, false, 900, 68f * u, titleUp, colW, 32f * u)
                val tFont = fontFor(st, false, 900, ts)
                    .deriveFont(mapOf(java.awt.font.TextAttribute.TRACKING to 0.04f))
                val tLH = ts * 1.14f
                tLines.forEachIndexed { i, line ->
                    textMid(g, line, left, h * 0.335f + 34f * u + tLH * (i + 0.5f), tFont,
                        Color(246, 248, 252), TAlign.LEFT)
                }
                val lyricTop = max(h * 0.56f, h * 0.335f + 34f * u + tLines.size * tLH + 44f * u)
                lyricBlock(left, lyricTop, colW, TAlign.LEFT)
                thinSpectrum(left, left + colW * 0.72f, h * 0.815f)
                drawNightDisc(g, w * 0.795f, h * 0.435f, h * 0.205f, time, u, song)
                nightLabel(g, st, footer, left, h - 44f * u, u, w * 0.62f, TAlign.LEFT, 130)
                nightLabel(g, st, pageNo, w - left, h - 44f * u, u, w * 0.14f, TAlign.RIGHT, 130)
            }
        }
        else -> bigLyric(g, song, lt, st, accent, cx, h * 0.52f, w * 0.84f, u, 64f)
    }
    drawTemplateChrome(g, w, h, song, time, st, accent, accent2, u, spectrum)
}


/* ---- classic template 0 (Android drawFrame body) ---- */
private fun drawClassic(g: Graphics2D, w: Int, h: Int, song: Song, time: Double, lt: Double,
                        st: DStyle, spectrum: FloatArray?, accent: Color, accent2: Color, u: Float) {
    val portrait = h > w
    val pad = 52f * u
    val cx = w / 2f // truly centered (portrait was 0.46w)

    /* hook: top-left, accent bar + bold; portrait clamped into safe top,
       width capped clear of the right action rail */
    var hookBottom = 0f
    if (st.hook.isNotBlank()) {
        val hookTop = if (portrait) safeTop(u) else pad - 2f * u
        val maxHookW = (if (portrait) w * 0.86f else w - pad) - pad - 18f * u
        val hs = fitSize(g, st.fontFamily, false, 900, 30f * u, st.hook, maxHookW, 18f * u)
        g.color = rgba(accent, 0.95)
        g.fillRect(pad.roundToInt(), hookTop.roundToInt(),
            (5f * u).roundToInt().coerceAtLeast(1), (hs * 1.15f).roundToInt())
        textMid(g, truncate(g, fontFor(st, false, 900, hs), st.hook, maxHookW),
            pad + 18f * u, hookTop + hs * 0.57f,
            fontFor(st, false, 900, hs), Color.WHITE, TAlign.LEFT,
            shadow = argb(153, 0, 0, 0), shadowR = 12f * u, shadowDy = 2f * u)
        hookBottom = hookTop + hs * 1.15f
    }
    /* watermark: portrait symmetric with time row (time left pad, mark right w-pad) */
    if (st.watermark.isNotBlank()) {
        val font = fontFor(st, false, 500, 22f * u)
        if (portrait) textMid(g, truncate(g, font, st.watermark, w * 0.42f), w - pad, h * 0.755f, font,
            argb(158, 255, 255, 255), TAlign.RIGHT)
        else textMid(g, st.watermark, w - pad, pad + 16f * u, font,
            argb(158, 255, 255, 255), TAlign.RIGHT)
    }

    /* layout: cover/vinyl never touched by title/lyrics; portrait content
       centered in Douyin safe rect (top>=0.09h, bottom<=0.72h, cover<=0.60w,
       text<=0.72w); landscape/square text column inside the right edge */
    var lyricCX: Float; var lyricW: Float; var lyricCY: Float
    var titleCX: Float; var titleY: Float; var titleW: Float
    var alignLeft = false; var alignRight = false
    var lyricTopBound: Float; var lyricBottomBound: Float
    val bottomLim = safeBottom(u)
    val lyricBottom = if (portrait) bottomLim else
        h - (if (st.showSpectrum && st.layout == 0) 96f else 64f) * u
    when {
        st.layout == 2 -> { // center vinyl, shrunk/repositioned to fit every aspect
            val top = max(if (portrait) safeTop(u) else 48f * u,
                if (hookBottom > 0f) hookBottom + 72f * u + 16f * u else 0f)
            val vr = min(min(w, h) * (if (portrait) 0.30f else 0.255f),
                min(if (portrait) w * 0.30f else w.toFloat(),
                    (lyricBottom - top - 72f * u - 104f * u - 110f * u - 28f * u - 150f * u) / 2f))
                .coerceAtLeast(56f * u)
            val vy = top + 72f * u + vr // ring top clear of safe top / hook
            drawVinyl(g, cx, vy, vr, time, u, song, st, accent, accent2)
            if (st.showSpectrum) drawRingSpectrum(g, cx, vy, vr, time, u, st.spectrumStyle, accent, accent2, spectrum)
            titleCX = cx; titleY = vy + vr + 104f * u // below ring (reaches vr+72u)
            titleW = if (portrait) w * 0.72f else w - pad * 2
            lyricCX = cx; lyricW = if (portrait) w * 0.72f else w - pad * 2.4f
            lyricTopBound = -1f; lyricBottomBound = lyricBottom // top set after title
            lyricCY = 0f
        }
        portrait -> {
            val top = max(safeTop(u), if (hookBottom > 0f) hookBottom + 16f * u else 0f)
            val gap = (if (st.layout == 1) 104f else 56f) * u // vinyl: below ring
            val ringExtra = if (st.layout == 1) 72f * u else 0f
            val size = min(w * 0.60f, min(w * 0.60f,
                bottomLim - top - ringExtra - gap - 110f * u - 28f * u - 170f * u))
                .coerceAtLeast(80f * u)
            val vy = top + ringExtra + size / 2f
            if (st.layout == 1) {
                drawVinyl(g, cx, vy, size / 2f, time, u, song, st, accent, accent2)
                if (st.showSpectrum) drawRingSpectrum(g, cx, vy, size / 2f, time, u, st.spectrumStyle, accent, accent2, spectrum)
            } else drawCoverCard(g, cx, vy, size, u, song, accent, accent2)
            titleCX = cx; titleY = vy + size / 2f + gap; titleW = w * 0.72f
            lyricCX = cx; lyricW = w * 0.72f
            lyricTopBound = -1f; lyricBottomBound = bottomLim
            lyricCY = 0f
        }
        else -> {
            val textX = w * 0.505f
            val colW = min(w * 0.445f, w - pad - textX) // inside right edge
            val vr = min(h * 0.315f, (textX - 24f * u - pad) / 2f).coerceAtLeast(56f * u)
            val vx = if (w < h * 1.4f) pad + vr else w * 0.265f // square: disc clear of text
            val vy = h * 0.50f
            if (st.layout == 1) {
                drawVinyl(g, vx, vy, vr, time, u, song, st, accent, accent2)
                if (st.showSpectrum) drawRingSpectrum(g, vx, vy, vr, time, u, st.spectrumStyle, accent, accent2, spectrum)
            } else drawCoverCard(g, vx, vy, min(vr * 1.72f, (textX - 24f * u - pad)),
                u, song, accent, accent2)
            // align control stays inside the text column / right edge
            when (st.align) {
                1 -> { titleCX = textX + colW / 2f; lyricCX = titleCX }
                2 -> { titleCX = w - pad; lyricCX = w - pad; alignRight = true }
                else -> { titleCX = textX; lyricCX = textX; alignLeft = true }
            }
            titleY = h * 0.235f; titleW = colW; lyricW = colW
            lyricTopBound = -1f; lyricBottomBound = lyricBottom
            lyricCY = 0f
        }
    }

    /* title / artist: wrap max 2 + auto-shrink via titleBlock */
    val titleH = titleBlock(g, song, st, titleCX, titleY, titleW, u,
        alignLeft = alignLeft, alignRight = alignRight,
        titleBase = if (portrait) 46f else 50f, subBase = 25f)
    val titleBottom = titleY + titleH - 18f * u
    if (alignLeft && song.title.isNotEmpty()) {
        g.color = rgba(accent, 0.9)
        g.fillRect(titleCX.roundToInt(), (titleBottom + 10f * u).roundToInt(),
            (44f * u).roundToInt(), (3.5f * u).roundToInt().coerceAtLeast(1))
    }

    lyricTopBound = titleBottom + 28f * u
    lyricCY = (lyricTopBound + lyricBottomBound) / 2f
    drawLyrics(g, song, lt, lyricCX, lyricCY, lyricW, u, alignLeft,
        lyricTopBound, lyricBottomBound, st, accent, alignRight = alignRight)

    if (st.showSpectrum && st.layout == 0 && !portrait)
        drawBottomSpectrum(g, w, h, time, u, pad, st.spectrumStyle, accent, accent2, spectrum)

    /* progress + time */
    val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
    val prog = if (dur > 0) min(1.0, time / dur) else 0.0
    g.color = argb(46, 255, 255, 255)
    g.fillRect(0, (h - 4f * u).roundToInt(), w, (4f * u).roundToInt().coerceAtLeast(1))
    g.color = rgba(accent, 0.95)
    g.fillRect(0, (h - 4f * u).roundToInt(), (w * prog).roundToInt(),
        (4f * u).roundToInt().coerceAtLeast(1))
    val timeFont = fontFor(st, false, 500, 21f * u)
    if (portrait) textMid(g, "${fmtTime(time)} / ${fmtTime(dur)}", pad, h * 0.755f,
        timeFont, argb(184, 255, 255, 255), TAlign.LEFT)
    else textMid(g, "${fmtTime(time)} / ${fmtTime(dur)}", w - pad, h - 30f * u,
        timeFont, argb(184, 255, 255, 255), TAlign.RIGHT)
}


/**
 * Draw one frame. [time] is playback seconds (motion/progress/spectrum),
 * [offset] shifts lyrics (lyric time = time - offset, desktop convention),
 * [env] is the 100 Hz RMS envelope, [fade] is the intro fade 0..1.
 */
/** Intro countdown dots: 4 dots extinguishing one per second in the last
 *  4s before the first lyric (held on screen), animated pulse/bob.
 *  Layout safe: portrait centered in the watermark band (clear of time
 *  left / watermark right), landscape bottom-center below the spectrum. */
private fun drawIntroDots(g: Graphics2D, w: Int, h: Int, song: Song, lt: Double,
                          st: DStyle, accent: Color, u: Float) {
    if (!st.showIntroDots || song.cues.isEmpty()) return
    val firstT = song.cues[0].t
    val remain = firstT - lt
    if (remain <= 0.0 || remain > 4.05 || firstT < 1.2) return
    val filled = ceil(remain).toInt().coerceIn(1, 4)
    val frac = remain - floor(remain) // 1 -> 0 within each second
    val portrait = h > w
    val cy = if (portrait) h * 0.735f else h - 25f * u
    val spacing = 27f * u
    for (i in 0 until 4) {
        val x = w / 2f + (i - 1.5f) * spacing
        val isFilled = i < filled
        val isNext = i == filled - 1 // about to extinguish: pulse + shrink
        val pulse = if (isNext) 0.72f + 0.38f * frac.toFloat() else 1f
        val bob = (sin(lt * 5.2 + i * 0.9) * 2.2f * u).toFloat()
        val dr = 6.2f * u * pulse
        if (isFilled) {
            g.color = rgba(accent, 0.28)
            g.fill(Ellipse2D.Float(x - dr * 1.9f, cy + bob - dr * 1.9f, dr * 3.8f, dr * 3.8f))
            g.color = rgba(mixWhite(accent, 0.25), 0.96)
        } else g.color = argb(72, 255, 255, 255)
        g.fill(Ellipse2D.Float(x - dr, cy + bob - dr, dr * 2f, dr * 2f))
    }
}

fun drawFrame(g0: Graphics2D, w: Int, h: Int, song: Song, time: Double, offset: Double,
              st: DStyle, env: FloatArray? = null, fade: Float = 1f) {
    if (st.aspect == 3) {
        val (accent, accent2) = accents(song.cover)
        g0.color = Color(11, 12, 15); g0.fillRect(0, 0, w, h)
        g0.drawImage(buildBgComposite(w, h, st, song, accent, accent2), 0, 0, null)
        val inner = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val ig = inner.createGraphics()
        drawFrame(ig, w, h, song, time, offset, st.copy(aspect = 1, vertical = true), env, 1f)
        ig.dispose()
        val dx = (w * 0.03f).roundToInt(); val dy = (h * 0.09f).roundToInt()
        val dw = (w * 0.76f).roundToInt(); val dh = (h * 0.59f).roundToInt()
        val oldClip = g0.clip
        g0.clip = java.awt.geom.RoundRectangle2D.Float(dx.toFloat(), dy.toFloat(), dw.toFloat(), dh.toFloat(), w * 0.09f, w * 0.09f)
        g0.drawImage(inner, dx, dy, dw, dh, null)
        g0.clip = oldClip
        if (fade < 1f) { g0.color = argb(((1 - fade) * 255).roundToInt().coerceIn(0,255),0,0,0); g0.fillRect(0,0,w,h) }
        return
    }
    val g = g0
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    val u = min(w, h) / 720f
    frameW = w; frameH = h; frameU = u // auto-layout clamp globals
    val lt = time - offset
    val spectrum = spectrumAt(env, time)
    val (accent, accent2) = accents(song.cover)

    /* background: melted cover + liquefy slices + breathing zoom.
       Opaque flat templates (brat/wall/notes/chalk/crayon) paint over the
       whole frame, so the melted bg would be invisible: skip it. */
    g.color = Color(11, 12, 15); g.fillRect(0, 0, w, h)
    if (st.showIntroCard && st.template != 36 && lt < st.introCardSec) {
        drawTemplate(g, w, h, song, time, lt, st.copy(template = 36), spectrum, accent, accent2, u)
        return
    }
    if (st.template == 34 || st.template == 35 || st.template == 36) { // paints its own bg
        if (st.template == 34) drawNightBg(g, w, h, time)
        g.drawImage(overlayCache(w, h), 0, 0, null)
        drawTemplate(g, w, h, song, time, lt, st, spectrum, accent, accent2, u)
        drawIntroDots(g, w, h, song, lt, st, accent, u)
        if (st.grain) drawGrain(g, w, h, time)
        if (fade < 1f) {
            g.color = argb(((1 - fade) * 255).roundToInt().coerceIn(0, 255), 0, 0, 0)
            g.fillRect(0, 0, w, h)
        }
        return
    }
    if (st.template in listOf(17, 18, 19, 21, 22)) {
        drawTemplate(g, w, h, song, time, lt, st, spectrum, accent, accent2, u)
        drawIntroDots(g, w, h, song, lt, st, accent, u)
        if (st.grain) drawGrain(g, w, h, time)
        if (fade < 1f) {
            g.color = argb(((1 - fade) * 255).roundToInt().coerceIn(0, 255), 0, 0, 0)
            g.fillRect(0, 0, w, h)
        }
        return
    }
    val bg = buildBgComposite(w, h, st, song, accent, accent2)
    val zoom = (1.04 + 0.035 * sin(time * 0.07)).toFloat() // Android wall-clock breathing
    val oldT = g.transform
    g.translate(w / 2.0, h / 2.0); g.scale(zoom.toDouble(), zoom.toDouble())
    g.translate(-w / 2.0, -h / 2.0)
    if (st.liquefy && song.cover != null) {
        val slice = max(4, (7 * u).roundToInt())
        var y = 0
        while (y < h) {
            val off = (sin(y * 0.012 + time * 0.45) * 14 * u +
                sin(y * 0.004 - time * 0.23) * 22 * u).toFloat()
            val y2 = min(h, y + slice)
            drawSliceWrap(g, bg, off.roundToInt(), y, y2, w) // 1:1 wrap, no stretch
            y += slice
        }
    } else g.drawImage(bg, 0, 0, null)
    g.transform = oldT
    g.drawImage(overlayCache(w, h), 0, 0, null)

    if (st.template != 0) drawTemplate(g, w, h, song, time, lt, st, spectrum, accent, accent2, u)
    else drawClassic(g, w, h, song, time, lt, st, spectrum, accent, accent2, u)
    drawIntroDots(g, w, h, song, lt, st, accent, u)

    if (st.grain) drawGrain(g, w, h, time)
    if (fade < 1f) {
        g.color = argb(((1 - fade) * 255).roundToInt().coerceIn(0, 255), 0, 0, 0)
        g.fillRect(0, 0, w, h)
    }
}

/* ================= cover (Android drawCover / HTML drawBiliCover) ================= */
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
    return scored[((offset % scored.size) + scored.size) % scored.size].first
}

/**
 * Cover image: lyric + translation + title + artist (+ sharp cover card,
 * as Android) over aiBg or melted/liquefied cover background.
 * coverLayout variants: 0 text left / cover right, 1 cover left / text
 * right, 2 centered; also picks the ranked lyric. No watermark/hook.
 * Android design canvas is 1280x800 landscape / 1080x1920 portrait;
 * coordinates scale to the requested size.
 */
fun drawCover(song: Song, w: Int, h: Int, st: DStyle): BufferedImage {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    val (accent, accent2) = accents(song.cover)
    val useAi = st.aiBg != null
    val brand = if (useAi) Color(225, 29, 72) else accent
    g.color = Color(11, 12, 15); g.fillRect(0, 0, w, h)
    if (useAi) {
        drawFull(g, st.aiBg!!, w, h, 1f, 0f)
    } else if (song.cover != null) {
        val cover = song.cover!!
        val bgBmp = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val bgx = bgBmp.createGraphics()
        bgx.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        val div = 8
        val small = BufferedImage(max(8, w / div), max(8, h / div), BufferedImage.TYPE_INT_RGB)
        val sg = small.createGraphics()
        sg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        val s = max(small.width.toFloat() / cover.width, small.height.toFloat() / cover.height) * 1.45f
        val dw = cover.width * s; val dh = cover.height * s
        sg.drawImage(cover, ((small.width - dw) / 2).roundToInt(), ((small.height - dh) / 2).roundToInt(),
            dw.roundToInt(), dh.roundToInt(), null)
        sg.dispose()
        for (y in 0 until small.height) for (x in 0 until small.width) { // saturate 1.65, bright 1.04
            val c = small.getRGB(x, y)
            var r = ((c shr 16) and 0xFF).toFloat(); var gg = ((c shr 8) and 0xFF).toFloat()
            var b = (c and 0xFF).toFloat()
            val lum = 0.299f * r + 0.587f * gg + 0.114f * b
            r = ((lum + (r - lum) * 1.65f) * 1.04f).coerceIn(0f, 255f)
            gg = ((lum + (gg - lum) * 1.65f) * 1.04f).coerceIn(0f, 255f)
            b = ((lum + (b - lum) * 1.65f) * 1.04f).coerceIn(0f, 255f)
            small.setRGB(x, y, (r.roundToInt() shl 16) or (gg.roundToInt() shl 8) or b.roundToInt())
        }
        drawCoverFit(bgx, small, 0f, 0f, w.toFloat(), h.toFloat()) // cover-fit, no stretch
        bgx.dispose()
        var y = 0 // static liquefy slices
        while (y < h) {
            val off = (sin(y * 0.016) * 20 + sin(y * 0.005 + 1.3) * 30 + sin(y * 0.045) * 6).toFloat()
            val y2 = min(h, y + 6)
            drawSliceWrap(g, bgBmp, off.roundToInt(), y, y2, w) // 1:1 wrap, no stretch
            y += 6
        }
        g.paint = RadialGradientPaint(Point2D.Float(w * 0.78f, h * 0.3f), w * 0.6f,
            floatArrayOf(0f, 0.55f, 1f),
            arrayOf(argb(51, 225, 29, 72), argb(41, 49, 46, 129), argb(0, 49, 46, 129)))
        g.fillRect(0, 0, w, h)
    } else {
        g.paint = GradientPaint(0f, 0f, Color(38, 42, 51), w.toFloat(), h.toFloat(), Color(16, 18, 24))
        g.fillRect(0, 0, w, h)
        g.paint = RadialGradientPaint(Point2D.Float(w * 0.72f, h * 0.42f), w * 0.55f,
            floatArrayOf(0f, 1f), arrayOf(rgba(accent, 0.42), rgba(accent, 0.0)))
        g.fillRect(0, 0, w, h)
    }
    g.color = if (useAi) argb(77, 0, 0, 0) else argb(107, 7, 8, 11)
    g.fillRect(0, 0, w, h)
    if (useAi) {
        g.paint = LinearGradientPaint(0f, 0f, w * 0.66f, 0f,
            floatArrayOf(0f, 0.62f, 1f),
            arrayOf(argb(199, 0, 0, 0), argb(107, 0, 0, 0), argb(0, 0, 0, 0)))
        g.fillRect(0, 0, w, h)
    }
    g.paint = LinearGradientPaint(0f, 0f, 0f, h.toFloat(),
        floatArrayOf(0f, 0.35f, 0.75f, 1f),
        arrayOf(argb(97, 0, 0, 0), argb(0, 0, 0, 0), argb(0, 0, 0, 0), argb(148, 0, 0, 0)))
    g.fillRect(0, 0, w, h)

    val lyric = rankedCoverLyric(song, st.coverLayout)
    val variant = ((st.coverLayout % 3) + 3) % 3
    val portrait = h > w
    // design-unit scale: Android absolute numbers are for 1280x800 / 1080x1920
    val u = if (portrait) min(w / 1080f, h / 1920f) else min(w / 1280f, h / 800f)

    fun lyricBlock(x: Float, y: Float, maxW: Float, alignCenter: Boolean,
                   maxSize: Float, maxLines: Int, maxHeight: Float = Float.MAX_VALUE): Float {
        if (lyric == null) return y
        val text = lyric.en.trim()
        val hasZh = lyric.zh.isNotBlank() && lyric.zh.trim() != text
        var size = maxSize; var lines: List<String> = listOf(text)
        while (size > 34f * u) {
            lines = wrapLines(g, fontFor(st, false, 900, size), text, maxW)
            val estH = lines.size * size * 1.18f + (if (hasZh) 24f * u + 2 * 42f * u else 0f)
            if (lines.size <= maxLines && estH <= maxHeight &&
                lines.all { measure(g, fontFor(st, false, 900, size), it) <= maxW }) break
            size -= 6f * u
        }
        if (lines.size > maxLines) lines = lines.take(maxLines)
        val font = fontFor(st, false, 900, size)
        val align = if (alignCenter) TAlign.CENTER else TAlign.LEFT
        val lh = size * 1.18f
        val frc = FontRenderContext(null, true, true)
        lines.forEachIndexed { i, line ->
            val ly = y + lh * (i + 0.5f)
            // stroked outline pass (Android Paint.Style.STROKE), then fill
            val layout = TextLayout(line, font, frc)
            val tw = layout.advance
            val x0 = if (alignCenter) x - tw / 2f else x
            val baseline = ly + (layout.ascent - layout.descent) / 2f
            val shape = layout.getOutline(AffineTransform.getTranslateInstance(
                x0.toDouble(), baseline.toDouble()))
            g.color = argb(107, 0, 0, 0)
            g.stroke = BasicStroke(max(6f * u, size * 0.11f),
                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(shape)
            textMid(g, line, x, ly, font,
                if (i == lines.size - 1 && lines.size > 1) mixWhite(brand, 0.48) else Color.WHITE,
                align, shadow = argb(140, 0, 0, 0), shadowR = 18f * u, shadowDy = 5f * u)
        }
        var endY = y + lh * lines.size
        if (lyric.zh.isNotBlank() && lyric.zh.trim() != text) {
            val subFont = fontFor(st, false, 500, 30f * u)
            val zhLines = wrapLines(g, subFont, lyric.zh.trim(), maxW).take(2)
            zhLines.forEachIndexed { i, line ->
                textMid(g, line, x, endY + 30f * u + i * 42f * u, subFont,
                    argb(204, 255, 255, 255), align,
                    shadow = argb(153, 0, 0, 0), shadowR = 12f * u, shadowDy = 2f * u)
            }
            endY += 24f * u + zhLines.size * 42f * u
        }
        return endY
    }
    fun songBlock(x: Float, y: Float, maxW: Float, alignCenter: Boolean): Float {
        val align = if (alignCenter) TAlign.CENTER else TAlign.LEFT
        val titleText = if (song.title.isEmpty()) "hANDs#dB" else "《${song.title}》"
        val ts0 = fitSize(g, st.fontFamily, false, 900, 44f * u, titleText, maxW, 32f * u)
        val (ts, titleLines) = wrapMax2(g, st, false, 900, ts0, titleText, maxW, 24f * u)
        val titleLH = ts * 1.18f
        titleLines.forEachIndexed { i, line ->
            textMid(g, line, x, y + 24f * u + i * titleLH, fontFor(st, false, 900, ts),
                Color.WHITE, align, shadow = argb(166, 0, 0, 0), shadowR = 14f * u, shadowDy = 3f * u)
        }
        var endY = y + 24f * u + (titleLines.size - 1) * titleLH + ts * 0.62f
        if (song.artist.isNotEmpty()) {
            val ss = fitSize(g, st.fontFamily, false, 500, 29f * u, song.artist, maxW, 20f * u)
            textMid(g, truncate(g, fontFor(st, false, 500, ss), song.artist, maxW),
                x, endY + 26f * u, fontFor(st, false, 500, ss), argb(209, 255, 255, 255), align)
            endY += 26f * u + ss * 0.6f
        }
        return endY - y
    }
    fun coverCard(cx: Float, cy: Float, size: Float, rot: Float) {
        val oldT = g.transform
        g.translate(cx.toDouble(), cy.toDouble()); g.rotate(rot.toDouble())
        for (i in 3 downTo 1) {
            val grow = i * 14f * u
            g.color = argb(46, 0, 0, 0)
            g.fill(RoundRectangle2D.Float(-size / 2 - grow / 2, -size / 2 + 26f * u * i / 3f - grow / 2,
                size + grow, size + grow, 52f * u + grow, 52f * u + grow))
        }
        g.color = Color(26, 28, 32)
        g.fill(RoundRectangle2D.Float(-size / 2, -size / 2, size, size, 52f * u, 52f * u))
        val clip = g.clip
        g.clip = RoundRectangle2D.Float(-size / 2, -size / 2, size, size, 52f * u, 52f * u)
        val cover = song.cover
        if (cover != null) {
            val side = min(cover.width, cover.height)
            g.drawImage(cover, (-size / 2).roundToInt(), (-size / 2).roundToInt(),
                (size / 2).roundToInt(), (size / 2).roundToInt(),
                (cover.width - side) / 2, (cover.height - side) / 2,
                (cover.width + side) / 2, (cover.height + side) / 2, null)
        } else {
            g.paint = GradientPaint(-size / 2, -size / 2, rgba(accent, 0.9),
                size / 2, size / 2, rgba(accent2, 0.9))
            g.fillRect((-size / 2).roundToInt(), (-size / 2).roundToInt(),
                size.roundToInt(), size.roundToInt())
            textMid(g, "♪", 0f, 10f * u, fontFor(st, false, 900, size * 0.42f),
                argb(235, 255, 255, 255))
        }
        // No gloss over cover card.
        g.clip = clip
        g.color = argb(71, 255, 255, 255); g.stroke = BasicStroke(2f * u)
        g.draw(RoundRectangle2D.Float(-size / 2, -size / 2, size, size, 52f * u, 52f * u))
        g.transform = oldT
    }

    if (portrait) {
        val cardSize = min(w * 0.60f, h * 0.34f)
        val cardCy = max(h * (if (h >= 1920) 0.24f else 0.27f), h * 0.09f + cardSize / 2f)
        g.paint = RadialGradientPaint(Point2D.Float(w / 2f, cardCy), w * 0.62f,
            floatArrayOf(0f, 1f), arrayOf(rgba(brand, 0.34), rgba(brand, 0.0)))
        g.fill(Ellipse2D.Float(w / 2f - w * 0.62f, cardCy - w * 0.62f, w * 1.24f, w * 1.24f))
        coverCard(w / 2f, cardCy, cardSize, -0.015f)
        g.color = rgba(brand, 0.97)
        g.fillRect((w / 2f - 30f * u).roundToInt(), (cardCy + cardSize / 2 + 44f * u).roundToInt(),
            (60f * u).roundToInt(), (7f * u).roundToInt().coerceAtLeast(1))
        val lyricTop = cardCy + cardSize / 2 + 78f * u
        val hy = lyricBlock(w / 2f, lyricTop, w * 0.72f, true, 72f * u, 3,
            maxHeight = h - 170f * u - lyricTop) // reserve song block below
        val songY = max(hy + 36f * u, h * 0.68f) // below lyric end, never capped into it
        songBlock(w / 2f, songY, w * 0.72f, true)
    } else if (variant == 2) {
        val sy = h / 800f
        coverCard(w / 2f, 252f * sy, 320f * u, -0.02f)
        val hy = lyricBlock(w / 2f, 448f * sy, w - 260f * u, true, 58f * u, 2,
            maxHeight = h - 150f * u - 448f * sy)
        songBlock(w / 2f, max(hy + 22f * u, 640f * sy), w - 260f * u, true)
    } else {
        val sx = w / 1280f; val sy = h / 800f
        val coverCx = (if (variant == 0) 940f else 340f) * sx
        val textX = (if (variant == 0) 72f else 648f) * sx
        val textW = 560f * sx
        g.paint = RadialGradientPaint(Point2D.Float(coverCx, 400f * sy), 420f * u,
            floatArrayOf(0f, 1f), arrayOf(rgba(brand, 0.34), rgba(brand, 0.0)))
        g.fill(Ellipse2D.Float(coverCx - 420f * u, 400f * sy - 420f * u, 840f * u, 840f * u))
        coverCard(coverCx, 400f * sy, 500f * u, if (variant == 0) -0.022f else 0.022f)
        g.color = rgba(brand, 0.97)
        g.fillRect((textX + 2f * u).roundToInt(), (132f * sy).roundToInt(),
            (60f * u).roundToInt(), (7f * u).roundToInt().coerceAtLeast(1))
        val hy = lyricBlock(textX, 168f * sy, textW, false, 80f * u, 3,
            maxHeight = h - 170f * u - 168f * sy)
        songBlock(textX, max(hy + 34f * u, 556f * sy), textW, false)
    }
    g.dispose()
    return img
}
