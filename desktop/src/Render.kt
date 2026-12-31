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
 * Templates 0-25 + 26 AI MV real-footage montage. Flat premium: sharp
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
    var aspect: Int = 0, // 0=16:9, 1=9:16, 2=1:1 (frame size chosen by Main)
    var vertical: Boolean = false,
    var align: Int = 0, // 0 left, 1 center, 2 right (classic landscape shift)
    var transFirst: Boolean = false,
    var blur: Float = 55f,
    var darken: Float = 0.45f,
    var fontScale: Float = 1f,
    var showTrans: Boolean = true,
    var karaoke: Boolean = true,
    var showSpectrum: Boolean = true,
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
    var footageStyle: String = ""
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
            drawImage(cover, 0, 0, 48, 48, null); dispose()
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
private var bgCacheKey = ""
private var bgCache: BufferedImage? = null
private fun buildBg(w: Int, h: Int, cover: BufferedImage?, blur: Float,
                    accent: Color, accent2: Color): BufferedImage {
    val key = "$w,$h,${cover?.let { System.identityHashCode(it) }},$blur,${accent.rgb}"
    bgCache?.let { if (key == bgCacheKey) return it }
    val bmp = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = bmp.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    if (cover != null) {
        // downscale-then-upscale = gaussian-ish blur; radius scales with blur like CSS filter
        val div = (2 + blur / 9f).roundToInt().coerceIn(2, 16)
        val sw = max(8, w / div); val sh = max(8, h / div)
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
        g.drawImage(small, 0, 0, w, h, null)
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
    val key = "$w,$h,${src?.let { System.identityHashCode(it) }},${st.blur},${accent.rgb},${st.darken}"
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
    var subSize = max(15f * u, mainSize * 0.62f); var subLines: List<String> = emptyList()
    if (subText.isNotEmpty()) {
        subLines = wrapLines(g, fontFor(st, serif, 500, subSize), subText, maxW)
        if (subLines.size > 2) {
            subSize *= 0.88f
            subLines = wrapLines(g, fontFor(st, serif, 500, subSize), subText, maxW)
        }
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
/** 0..1 entry progress for the current cue (0.35s ease-out rise/fade). */
private fun cueEnter(song: Song, idx: Int, time: Double): Double =
    if (idx < 0) 1.0 else easeOutCubic((time - song.cues[idx].t) / 0.35)
/** Main/sub lyric pair honouring showTrans + transFirst. */
private fun mainSub(song: Song, idx: Int, st: DStyle): Pair<String, String> {
    if (idx < 0) return song.title to ""
    val cue = song.cues[idx]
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
    if (gradeCache.size > 24) gradeCache.clear()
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

/** Centered lyric with entry rise/fade; color-parameterized for light templates. */
private fun centeredLyric(g: Graphics2D, song: Song, lt: Double, st: DStyle, cx: Float, cy: Float,
                          maxW: Float, u: Float, base: Float, color: Color, subColor: Color,
                          serif: Boolean = false) {
    val idx = cueAt(song, lt)
    val (text, zh) = mainSub(song, idx, st)
    val enter = cueEnter(song, idx, lt)
    val size = fitSize(g, st.fontFamily, serif, 900, base * u * st.fontScale, text, maxW, 24f * u)
    val font = fontFor(st, serif, 900, size)
    val lines = wrapLines(g, font, text, maxW); val lh = size * 1.24f
    val rise = ((1 - enter) * 18f * u).toFloat()
    val mainColor = rgba(color, color.alpha / 255.0 * enter)
    lines.forEachIndexed { i, line ->
        textMid(g, line, cx, cy + rise + (i - (lines.size - 1) / 2f) * lh, font, mainColor)
    }
    if (zh.isNotEmpty()) {
        val subFont = fontFor(st, serif, 500, max(19f * u, size * 0.34f))
        textMid(g, truncate(g, subFont, zh, maxW), cx,
            cy + rise + lines.size * lh / 2 + 32f * u, subFont,
            rgba(subColor, subColor.alpha / 255.0 * enter))
    }
}

/** Big lyric with karaoke light fill across lines (Android bigLyric). */
private fun bigLyric(g: Graphics2D, song: Song, lt: Double, st: DStyle, accent: Color,
                     cx: Float, cy: Float, maxW: Float, u: Float, base: Float,
                     glow: Boolean = false, serif: Boolean = false) {
    val idx = cueAt(song, lt)
    val (text, zh) = mainSub(song, idx, st)
    val size = fitSize(g, st.fontFamily, serif, 900, base * u * st.fontScale, text, maxW, 26f * u)
    val font = fontFor(st, serif, 900, size)
    val lines = wrapLines(g, font, text, maxW)
    val lh = size * 1.24f
    val prog = if (st.karaoke) cueProgress(song, idx, lt) else 1.0
    val enter = cueEnter(song, idx, lt)
    lines.forEachIndexed { i, line ->
        val y = cy + ((1 - enter) * 16f * u).toFloat() + (i - (lines.size - 1) / 2f) * lh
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
    if (zh.isNotEmpty()) {
        val subFont = fontFor(st, serif, 500, max(20f * u, size * 0.34f))
        textMid(g, truncate(g, subFont, zh, maxW), cx,
            cy + lines.size * lh / 2 + 34f * u, subFont, argb(205, 255, 255, 255))
    }
}

private fun titleBlock(g: Graphics2D, song: Song, st: DStyle, cx: Float, y: Float,
                       maxW: Float, u: Float, alignLeft: Boolean = false, serif: Boolean = false) {
    val align = if (alignLeft) TAlign.LEFT else TAlign.CENTER
    val ts = fitSize(g, st.fontFamily, serif, 900, 46f * u, song.title, maxW, 24f * u)
    if (song.title.isNotEmpty())
        textMid(g, song.title, cx, y, fontFor(st, serif, 900, ts), Color.WHITE,
            align, shadow = argb(166, 0, 0, 0), shadowR = 16f * u, shadowDy = 3f * u)
    val sub = listOf(song.artist, if (song.album.isNotEmpty()) "《${song.album}》" else "")
        .filter { it.isNotEmpty() }.joinToString("  ·  ")
    if (sub.isNotEmpty()) {
        val ss = fitSize(g, st.fontFamily, serif, 500, 24f * u, sub, maxW, 15f * u)
        textMid(g, sub, cx, y + ts * 0.72f + 16f * u, fontFor(st, serif, 500, ss),
            argb(199, 255, 255, 255), align)
    }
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
    if (st.showTonearm) drawTonearm(g, cx, cy, r, u, accent)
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
private fun drawRingSpectrum(g: Graphics2D, cx: Float, cy: Float, r: Float, t: Double, u: Float,
                             accent: Color, spectrum: FloatArray?) {
    val n = 72; val bars = spectrumBars(n, t, spectrum)
    g.stroke = BasicStroke(3.2f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    for (i in 0 until n) {
        val a = i.toFloat() / n * 2 * PI.toFloat() - (PI / 2).toFloat()
        val len = (6 + bars[i] * 52) * u
        g.color = if (i % 6 == 0) rgba(accent, 0.85) else argb(140, 255, 255, 255)
        g.draw(java.awt.geom.Line2D.Float(
            cx + cos(a) * (r + 10f * u), cy + sin(a) * (r + 10f * u),
            cx + cos(a) * (r + 10f * u + len), cy + sin(a) * (r + 10f * u + len)))
    }
}
private fun drawBottomSpectrum(g: Graphics2D, w: Int, h: Int, t: Double, u: Float, pad: Float,
                               accent: Color, spectrum: FloatArray?) {
    val n = 56; val bars = spectrumBars(n, t, spectrum)
    val bw = (w - pad * 2) / n; val baseY = h - 46f * u; val maxH = 36f * u
    for (i in 0 until n) {
        val bh = max(3f * u, bars[i] * maxH)
        g.color = if (i % 7 == 0) rgba(accent, 0.9) else argb(128, 255, 255, 255)
        val x = pad + i * bw + bw * 0.22f
        g.fill(RoundRectangle2D.Float(x, baseY - bh, bw * 0.56f, bh, 4f * u, 4f * u))
    }
}

/* ---- scrolling bilingual lyrics with karaoke word fill (Android drawLyrics) ---- */
private fun drawLyrics(g: Graphics2D, song: Song, t: Double, cx: Float, cy: Float, maxW: Float,
                       u: Float, alignLeft: Boolean, topBound: Float, bottomBound: Float,
                       st: DStyle, accent: Color, serif: Boolean = false) {
    val align = if (alignLeft) TAlign.LEFT else TAlign.CENTER
    if (song.cues.isEmpty()) {
        textMid(g, if (song.title.isNotEmpty()) "歌词还没抓到，可在第 2 步手动填" else "",
            cx, cy, fontFor(st, serif, 500, 27f * u), argb(140, 255, 255, 255), align)
        return
    }
    val idx = cueAt(song, t)
    if (idx >= 0) {
        val dt = if (lyricLastT >= 0) (t - lyricLastT) * 1000 else 16.7
        if (abs(lyricAnim - idx) > 3 || dt < 0 || dt > 1000) lyricAnim = idx.toDouble()
        val f = 1 - exp(-dt.coerceIn(1.0, 100.0) / 130.0) // exponential ease, no linear scroll
        lyricAnim += (idx - lyricAnim) * f
        if (abs(idx - lyricAnim) < 0.002) lyricAnim = idx.toDouble()
    }
    lyricLastT = t
    val center = st.template == 0 && st.layout == 2
    val baseSize = (if (center) 42f else 44f) * u * st.fontScale
    val (layouts, centers) = lyricLayouts(g, song, maxW, u, baseSize, center, st, serif)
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
                    val x0 = if (alignLeft) 0f else -widths[li] / 2
                    g.clip = Rectangle2D.Float(x0 - 2f * u, ly - lay.mainLH / 2,
                        lineFill + 4f * u, lay.mainLH)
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
}

/* ---- template chrome: watermark / progress / time / bottom spectrum ---- */
private fun drawTemplateChrome(g: Graphics2D, w: Int, h: Int, song: Song, time: Double,
                               st: DStyle, accent: Color, u: Float, spectrum: FloatArray?) {
    val portrait = h > w; val pad = 52f * u
    val light = st.template in listOf(17, 19, 22) // brat / notes / crayon: dark chrome
    if (st.watermark.isNotBlank()) {
        val font = fontFor(st, false, 500, 22f * u)
        val color = if (light) argb(150, 0, 0, 0) else argb(158, 255, 255, 255)
        if (portrait) textMid(g, st.watermark, w * 0.80f, h * 0.755f, font, color, TAlign.RIGHT)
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
    if (portrait) textMid(g, "${fmtTime(time)} / ${fmtTime(dur)}", pad, h * 0.755f, timeFont, timeColor, TAlign.LEFT)
    else textMid(g, "${fmtTime(time)} / ${fmtTime(dur)}", w - pad, h - 30f * u, timeFont, timeColor, TAlign.RIGHT)
    if (st.showSpectrum && st.template !in listOf(4, 16, 17, 19, 22, 23, 24, 25, 26))
        drawBottomSpectrum(g, w, h, time, u, pad, accent, spectrum)
}

/* ---- video templates (Android drawTemplate, same layout numbers) ----
 * 0 经典大封面 (drawClassic) 1 经典黑胶 2 经典居中
 * Folia-inspired: 3 浮名 4 流光 5 群唱气泡 6 心象散字 7 云阶 8 时计齿轮
 * 9 凝彩 10 商籁 11 花火 | 12 Apple Music blurred
 * Dynamic type: 13 巨字 14 打字机 15 霓虹 | 16 黑胶频谱
 * 17 Brat 18 文字墙 19 备忘录 20 代码雨 21 粉笔 22 蜡笔
 * 23 频谱环 24 播放器卡 25 Canvas 循环 26 AI MV · 实景混剪
 * lt = lyric time (time - offset); time drives motion/progress/spectrum. */
private fun drawTemplate(g: Graphics2D, w: Int, h: Int, song: Song, time: Double, lt: Double,
                         st: DStyle, spectrum: FloatArray?, accent: Color, accent2: Color, u: Float) {
    val portrait = h > w; val pad = 52f * u
    val cx = if (portrait) w * 0.46f else w / 2f
    val idx = cueAt(song, lt)
    when (st.template) {
        1, 16 -> { // 经典黑胶 / 黑胶频谱 (ring spectrum in grooves)
            val vr = min(w, h) * 0.30f
            val vx = if (portrait) w * 0.46f else w * 0.30f
            val vy = if (portrait) h * 0.26f else h * 0.48f
            drawVinyl(g, vx, vy, vr, time, u, song, st, accent, accent2)
            if (st.template == 16 || st.showSpectrum)
                drawRingSpectrum(g, vx, vy, vr * (if (st.template == 16) 0.82f else 1.0f),
                    time, u, accent, spectrum)
            if (portrait) {
                titleBlock(g, song, st, vx, vy + vr + 92f * u, w * 0.76f, u)
                drawLyrics(g, song, lt, vx, h * 0.68f, w * 0.76f, u, false, h * 0.52f, h * 0.76f, st, accent)
            } else {
                titleBlock(g, song, st, w * 0.56f, h * 0.24f, w * 0.40f, u, alignLeft = true)
                drawLyrics(g, song, lt, w * 0.56f, h * 0.62f, w * 0.40f, u, true, h * 0.36f, h - 52f * u, st, accent)
            }
        }
        2 -> { // 经典居中
            val vr = min(w, h) * (if (portrait) 0.28f else 0.24f)
            drawCoverCard(g, cx, h * (if (portrait) 0.24f else 0.32f), vr * 2, u, song, accent, accent2)
            titleBlock(g, song, st, cx, h * (if (portrait) 0.24f else 0.32f) + vr + 76f * u, w - pad * 2, u)
            drawLyrics(g, song, lt, cx, h * (if (portrait) 0.68f else 0.82f),
                if (portrait) w * 0.76f else w - pad * 2.4f, u, false, h * 0.55f,
                if (portrait) h * 0.76f else h - 52f * u, st, accent)
        }
        3 -> { // 浮名: huge type, word light
            titleBlock(g, song, st, cx, h * 0.16f, w * 0.8f, u)
            bigLyric(g, song, lt, st, accent, cx, h * 0.52f,
                w * (if (portrait) 0.82f else 0.86f), u, 92f, glow = true)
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
            val vr = min(w, h) * 0.24f
            drawCoverCard(g, if (portrait) cx else w * 0.27f,
                if (portrait) h * 0.26f else h * 0.46f, vr * 2, u, song, accent, accent2)
            if (portrait) {
                titleBlock(g, song, st, cx, h * 0.26f + vr + 76f * u, w * 0.76f, u)
                bigLyric(g, song, lt, st, accent, cx, h * 0.70f, w * 0.80f, u, 52f)
            } else {
                titleBlock(g, song, st, w * 0.54f, h * 0.30f, w * 0.42f, u, alignLeft = true)
                drawLyrics(g, song, lt, w * 0.54f, h * 0.64f, w * 0.42f, u, true, h * 0.42f, h - 52f * u, st, accent)
            }
        }
        5 -> { // 群唱气泡: chat bubbles
            titleBlock(g, song, st, cx, h * 0.13f, w * 0.8f, u)
            for (r in 0 until 5) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cue = song.cues[k]; val cur = k == idx
                val leftSide = k % 2 == 0
                val font = fontFor(st, false, if (cur) 900 else 500,
                    (if (cur) 34f else 27f) * u * st.fontScale)
                val text = cue.en
                val tw = min(measure(g, font, text), w * 0.62f)
                val bw = tw + 44f * u; val bh = (if (cur) 72f else 60f) * u
                val bx = if (leftSide) pad else w - pad - bw
                val by = h * 0.30f + r * (h * 0.115f)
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
        6 -> { // 心象散字: scattered characters
            titleBlock(g, song, st, cx, h * 0.14f, w * 0.8f, u)
            val text = if (idx >= 0) song.cues[idx].en else song.title
            val chars = text.filter { !it.isWhitespace() }.take(28)
            val prog = cueProgress(song, idx, lt)
            chars.forEachIndexed { i, ch ->
                val seed = (i * 2654435761L) % 1000 / 1000.0
                val seed2 = ((i + 7) * 40503L) % 1000 / 1000.0
                val ang = seed * 2 * PI + time * 0.05
                val rad = min(w, h) * (0.16f + 0.30f * seed2.toFloat())
                val x = cx + (cos(ang) * rad * 1.25).toFloat()
                val y = h * 0.52f + (sin(ang) * rad * 0.78).toFloat() +
                    (sin(time * 0.8 + i) * 8f * u).toFloat()
                val lit = i.toDouble() / max(1, chars.length) <= prog
                val font = fontFor(st, false, 900, (44f + 30f * seed2.toFloat()) * u * st.fontScale)
                textMid(g, ch.toString(), x, y, font,
                    if (lit) mixWhite(accent, 0.3) else argb(105, 255, 255, 255),
                    shadow = if (lit) rgba(accent, 0.9) else null, shadowR = 26f * u)
            }
            if (idx >= 0 && st.showTrans && song.cues[idx].zh.isNotEmpty()) {
                val font = fontFor(st, false, 500, 26f * u)
                textMid(g, truncate(g, font, song.cues[idx].zh, w * 0.84f),
                    cx, h * 0.86f, font, argb(210, 255, 255, 255))
            }
        }
        7 -> { // 云阶: ascending steps
            titleBlock(g, song, st, cx, h * 0.12f, w * 0.8f, u)
            for (r in 0 until 6) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cur = k == idx
                val x = pad + r * (w - pad * 2) * 0.11f
                val y = h * 0.78f - r * h * 0.095f
                g.color = if (cur) rgba(accent, 0.85) else argb(40, 255, 255, 255)
                g.fill(RoundRectangle2D.Float(x, y + 16f * u, w * 0.34f, 6f * u, 6f * u, 6f * u))
                val font = fontFor(st, false, if (cur) 900 else 500,
                    (if (cur) 38f else 28f) * u * st.fontScale)
                textMid(g, truncate(g, font, song.cues[k].en, w - pad - x), x, y, font,
                    if (cur) Color.WHITE else argb(190, 255, 255, 255), TAlign.LEFT)
            }
        }
        8 -> { // 时计齿轮: gear rings + clock ticks
            val vr = min(w, h) * 0.26f; val vy = h * (if (portrait) 0.30f else 0.44f)
            val vx = if (portrait) cx else w * 0.30f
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
            drawVinyl(g, vx, vy, vr, time, u, song, st, accent, accent2)
            if (portrait) {
                titleBlock(g, song, st, cx, vy + vr * 1.55f + 40f * u, w * 0.76f, u)
                bigLyric(g, song, lt, st, accent, cx, h * 0.76f, w * 0.80f, u, 46f)
            } else {
                titleBlock(g, song, st, w * 0.58f, h * 0.28f, w * 0.38f, u, alignLeft = true)
                drawLyrics(g, song, lt, w * 0.58f, h * 0.64f, w * 0.38f, u, true, h * 0.40f, h - 52f * u, st, accent)
            }
        }
        9 -> { // 凝彩: color blobs + glass lyric card
            for (k in 0 until 4) {
                val bx = w * (0.22f + 0.2f * k) + (sin(time * 0.25 + k * 1.7) * 60f * u).toFloat()
                val by = h * (0.28f + 0.16f * (k % 2)) + (cos(time * 0.2 + k) * 46f * u).toFloat()
                val col = if (k % 2 == 0) accent else accent2
                g.paint = RadialGradientPaint(Point2D.Float(bx, by), min(w, h) * 0.34f,
                    floatArrayOf(0f, 1f), arrayOf(rgba(col, 0.5), rgba(col, 0.0)))
                g.fillRect(0, 0, w, h)
            }
            val cw = w * (if (portrait) 0.84f else 0.62f); val chh = h * 0.44f
            g.color = argb(72, 255, 255, 255)
            g.fill(RoundRectangle2D.Float(cx - cw / 2, h * 0.30f, cw, chh, 72f * u, 72f * u))
            titleBlock(g, song, st, cx, h * 0.18f, w * 0.8f, u)
            bigLyric(g, song, lt, st, accent, cx, h * 0.30f + chh / 2, cw - 70f * u, u, 54f)
        }
        10 -> { // 商籁: sonnet, elegant serif
            g.color = rgba(accent, 0.8)
            g.fillRect((cx - 60f * u).roundToInt(), (h * 0.16f).roundToInt(),
                (120f * u).roundToInt(), (2.5f * u).roundToInt().coerceAtLeast(1))
            titleBlock(g, song, st, cx, h * 0.23f, w * 0.8f, u, serif = true)
            bigLyric(g, song, lt, st, accent, cx, h * 0.55f,
                w * (if (portrait) 0.80f else 0.72f), u, 58f, serif = true)
            g.color = rgba(accent, 0.8)
            g.fillRect((cx - 60f * u).roundToInt(), (h * 0.82f).roundToInt(),
                (120f * u).roundToInt(), (2.5f * u).roundToInt().coerceAtLeast(1))
        }
        11 -> { // 花火: fireworks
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
            titleBlock(g, song, st, cx, h * 0.58f, w * 0.8f, u)
            bigLyric(g, song, lt, st, accent, cx, h * 0.76f, w * 0.84f, u, 50f, glow = true)
        }
        12 -> { // Apple Music blurred
            val size = min(w, h) * (if (portrait) 0.62f else 0.52f)
            drawCoverCard(g, cx, h * (if (portrait) 0.30f else 0.38f), size, u, song, accent, accent2)
            titleBlock(g, song, st, cx, h * (if (portrait) 0.30f else 0.38f) + size / 2 + 72f * u, w * 0.84f, u)
            drawLyrics(g, song, lt, cx, h * (if (portrait) 0.74f else 0.84f),
                w * (if (portrait) 0.80f else 0.70f), u, false, h * 0.60f,
                if (portrait) h * 0.76f else h - 52f * u, st, accent)
        }
        13 -> { // 巨字: giant word, one word at a time
            val cue = if (idx >= 0) song.cues[idx] else null
            val words = cue?.words?.takeIf { it.isNotEmpty() }
                ?: (cue?.en ?: song.title).split(Regex("\\s+")).filter { it.isNotEmpty() }
                    .map { Word(it, cue?.t ?: 0.0, cue?.t ?: 0.0) }
            val prog = cueProgress(song, idx, lt)
            val wi = if (words.isEmpty()) 0 else min(words.size - 1, (prog * words.size).toInt())
            val word = words.getOrNull(wi)?.text ?: song.title
            // nonlinear pop per word: ease-out scale from word start
            val wordStart = if (words.isNotEmpty() && cue != null)
                cue.t + (cueProgress(song, idx, lt) * 0 + wi.toDouble() / words.size) *
                    max(0.4, ((if (idx + 1 < song.cues.size) song.cues[idx + 1].t else cue.t + 4) - cue.t))
                else lt
            val pop = 0.92 + 0.08 * easeOutCubic((lt - wordStart) / 0.18)
            val size = fitSize(g, st.fontFamily, false, 900,
                170f * u * st.fontScale * pop.toFloat(), word, w * 0.9f, 40f * u)
            textMid(g, word, cx, h * 0.48f, fontFor(st, false, 900, size), Color.WHITE,
                shadow = argb(180, 0, 0, 0), shadowR = 30f * u, shadowDy = 6f * u)
            if (cue != null) {
                val f1 = fontFor(st, false, 500, 30f * u)
                textMid(g, truncate(g, f1, cue.en, w * 0.86f), cx, h * 0.66f, f1,
                    argb(190, 255, 255, 255))
                if (st.showTrans && cue.zh.isNotEmpty()) {
                    val f2 = fontFor(st, false, 500, 26f * u)
                    textMid(g, truncate(g, f2, cue.zh, w * 0.86f), cx, h * 0.66f + 44f * u, f2,
                        argb(190, 255, 255, 255))
                }
            }
            titleBlock(g, song, st, cx, h * 0.16f, w * 0.8f, u)
        }
        14 -> { // 打字机: typewriter reveal, mono
            val mono = monoId(st)
            titleBlock(g, song, st.copy(fontFamily = mono), cx, h * 0.16f, w * 0.8f, u)
            val cue = if (idx >= 0) song.cues[idx] else null
            val full = cue?.en ?: song.title
            val prog = cueProgress(song, idx, lt)
            val shown = full.take(max(1, (full.length * prog).roundToInt()))
            val blink = (time * 2).toInt() % 2 == 0
            val font = makeFont(mono, false, 700, 54f * u * st.fontScale)
            val lines = wrapLines(g, font, shown + if (blink) "▌" else " ", w * 0.84f)
            lines.forEachIndexed { i, line ->
                textMid(g, line, cx, h * 0.48f + (i - (lines.size - 1) / 2f) * 72f * u, font, Color.WHITE)
            }
            if (cue != null && st.showTrans && cue.zh.isNotEmpty()) {
                val f2 = makeFont(mono, false, 500, 27f * u)
                textMid(g, truncate(g, f2, cue.zh, w * 0.84f), cx, h * 0.68f, f2,
                    argb(205, 255, 255, 255))
            }
        }
        15 -> { // 霓虹: neon sign
            val flicker = 0.92f + 0.08f * sin(time * 2.1).toFloat() // gentle breathing, no strobe
            val bw = w * (if (portrait) 0.86f else 0.74f); val bh = h * 0.52f
            val rect = RoundRectangle2D.Float(cx - bw / 2, h * 0.26f, bw, bh, 68f * u, 68f * u)
            for (i in 4 downTo 1) { // glow passes
                g.color = rgba(accent, 0.16 * flicker)
                g.stroke = BasicStroke(3f * u + i * 7f * u)
                g.draw(rect)
            }
            g.color = rgba(accent, 0.75 * flicker)
            g.stroke = BasicStroke(3f * u)
            g.draw(rect)
            titleBlock(g, song, st, cx, h * 0.16f, w * 0.8f, u)
            bigLyric(g, song, lt, st, accent, cx, h * 0.26f + bh / 2, bw - 80f * u, u, 62f, glow = true)
        }
        17 -> { // Brat: flat green, black lowercase, hard text swap per lyric
            g.color = Color(138, 206, 0); g.fillRect(0, 0, w, h)
            val text = (if (idx >= 0) song.cues[idx].en else song.title).lowercase()
            val enter = cueEnter(song, idx, lt)
            val size = fitSize(g, st.fontFamily, false, 500, 64f * u * st.fontScale, text, w * 0.78f, 26f * u)
            val font = fontFor(st, false, 500, size)
            val lines = wrapLines(g, font, text, w * 0.78f); val lh = size * 1.18f
            // slight low-res softness like the reference: faint offset ghost
            lines.forEachIndexed { i, line ->
                val y = h * 0.50f + (i - (lines.size - 1) / 2f) * lh
                textMid(g, line, cx + 1.5f * u, y + 1.5f * u, font,
                    argb((70 * enter).roundToInt(), 0, 0, 0))
                textMid(g, line, cx, y, font, argb((235 * enter).roundToInt(), 0, 0, 0))
            }
            textMid(g, song.title.lowercase(), cx, h * 0.90f,
                fontFor(st, false, 500, 22f * u), argb(170, 0, 0, 0))
        }
        18 -> { // Wall of text: lyric wall, current line lit, smooth scroll
            g.color = Color(10, 10, 12); g.fillRect(0, 0, w, h)
            if (song.cues.isNotEmpty()) {
                val rows = 9; val rowH = h * 0.088f
                val enter = cueEnter(song, idx, lt)
                for (r in 0 until rows) {
                    val k = idx - 4 + r
                    val cue = song.cues[((k % song.cues.size) + song.cues.size) % song.cues.size]
                    val cur = k == idx
                    val y = h * 0.16f + r * rowH + ((1 - enter) * rowH * 0.35f).toFloat()
                    val font = fontFor(st, false, if (cur) 900 else 500,
                        (if (cur) 40f else 30f) * u * st.fontScale)
                    val color = if (cur) mixWhite(accent, 0.25)
                        else argb(max(36, 150 - abs(r - 4) * 28), 255, 255, 255)
                    // repeat short lines to fill the wall width
                    var line = cue.en
                    while (measure(g, font, line) < w * 0.92f && line.length < 90) line += "  ·  " + cue.en
                    textMid(g, line, pad, y, font, color, TAlign.LEFT)
                }
            }
            titleBlock(g, song, st, cx, h * 0.08f, w * 0.8f, u)
        }
        19 -> { // Notes app: cream paper, typed lines, yellow highlight
            g.color = Color(250, 248, 243); g.fillRect(0, 0, w, h)
            g.color = Color(255, 204, 0)
            g.fill(RoundRectangle2D.Float(pad, h * 0.07f, 54f * u, 8f * u, 8f * u, 8f * u))
            val titleFont = fontFor(st, false, 900, 40f * u)
            textMid(g, truncate(g, titleFont, song.title.ifEmpty { "歌词" }, w - pad * 2),
                pad, h * 0.15f, titleFont, Color(28, 28, 30), TAlign.LEFT)
            textMid(g, song.artist, pad, h * 0.15f + 40f * u,
                fontFor(st, false, 500, 22f * u), argb(140, 0, 0, 0), TAlign.LEFT)
            val enter = cueEnter(song, idx, lt)
            for (r in 0 until 6) {
                val k = idx - 2 + r
                if (k !in song.cues.indices) continue
                val cur = k == idx
                val y = h * 0.34f + r * h * 0.095f +
                    if (cur) ((1 - enter) * 10f * u).toFloat() else 0f
                val font = fontFor(st, false, if (cur) 700 else 500,
                    (if (cur) 34f else 28f) * u * st.fontScale)
                if (cur) {
                    val tw = min(measure(g, font, song.cues[k].en), w - pad * 2)
                    g.color = argb(110, 255, 214, 64)
                    g.fill(RoundRectangle2D.Float(pad - 8f * u, y - 24f * u,
                        tw + 16f * u, 48f * u, 16f * u, 16f * u))
                }
                textMid(g, truncate(g, font, song.cues[k].en, w - pad * 2), pad, y, font,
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
        21 -> { // Chalkboard: dark board, chalk text, scribble underline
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
            centeredLyric(g, song, lt, st, cx, h * 0.52f, w * 0.84f, u, 60f,
                argb(242, 245, 248, 244), argb(205, 220, 232, 222))
            g.transform = oldT
            val enter = cueEnter(song, idx, lt)
            g.stroke = BasicStroke(4f * u, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.color = argb((200 * enter).roundToInt(), 255, 235, 160)
            val uw = w * 0.34f * enter.toFloat()
            val path = Path2D.Float()
            path.moveTo(cx - uw / 2, h * 0.66f)
            path.quadTo(cx, h * 0.66f + 10f * u, cx + uw / 2, h * 0.66f - 4f * u)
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
            val size = fitSize(g, st.fontFamily, false, 900, 58f * u * st.fontScale, text, w * 0.84f, 26f * u)
            val font = fontFor(st, false, 900, size)
            val lines = wrapLines(g, font, text, w * 0.84f); val lh = size * 1.26f
            lines.forEachIndexed { li, line ->
                val y = h * 0.54f + ((1 - enter) * 14f * u).toFloat() +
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
            textMid(g, truncate(g, subFont, "${song.title} · ${song.artist}", w * 0.84f),
                cx, h * 0.88f, subFont, argb(190, 90, 70, 50))
        }
        23 -> { // Spectrum ring: cover disc + ring bars, lyric below
            val vr = min(w, h) * (if (portrait) 0.27f else 0.30f)
            val vy = h * (if (portrait) 0.30f else 0.44f)
            drawRingSpectrum(g, cx, vy, vr * 1.04f, time, u, accent, spectrum)
            val clip = g.clip
            g.clip = Ellipse2D.Float(cx - vr, vy - vr, vr * 2, vr * 2)
            val cover = song.cover
            if (cover != null) {
                val zoom = 1.03f + 0.02f * sin(time * 0.5).toFloat() // breathing
                val side = min(cover.width, cover.height)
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
            titleBlock(g, song, st, cx, vy + vr + 84f * u, w * 0.8f, u)
            centeredLyric(g, song, lt, st, cx, h * (if (portrait) 0.80f else 0.86f),
                w * 0.84f, u, 40f, Color.WHITE, argb(205, 255, 255, 255))
        }
        24 -> { // Player card: now-playing card, cover + progress + lyric
            val cardW = min(w * 0.86f, 880f * u); val cardH = min(h * 0.72f, 560f * u)
            val x0 = cx - cardW / 2; val y0 = h / 2f - cardH / 2
            val bob = (sin(time * 0.9) * 4f * u).toFloat()
            for (i in 3 downTo 1) { // shadow 60u dy28u alpha150, layered
                val grow = i * 14f * u
                g.color = argb(40, 0, 0, 0)
                g.fill(RoundRectangle2D.Float(x0 - grow / 2, y0 + bob + 28f * u * i / 3f - grow / 2,
                    cardW + grow, cardH + grow, 72f * u + grow, 72f * u + grow))
            }
            g.color = argb(238, 28, 28, 32)
            g.fill(RoundRectangle2D.Float(x0, y0 + bob, cardW, cardH, 72f * u, 72f * u))
            val cov = cardH * 0.52f
            drawCoverCard(g, x0 + cardW * 0.30f, y0 + bob + cardH * 0.40f, cov, u, song, accent, accent2)
            titleBlock(g, song, st, x0 + cardW * 0.56f, y0 + bob + cardH * 0.30f, cardW * 0.40f, u, alignLeft = true)
            val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
            val prog = if (dur > 0) (time / dur).coerceIn(0.0, 1.0) else 0.0
            val bx0 = x0 + 48f * u; val bx1 = x0 + cardW - 48f * u; val by = y0 + bob + cardH * 0.74f
            g.color = argb(52, 255, 255, 255)
            g.fill(RoundRectangle2D.Float(bx0, by, bx1 - bx0, 7f * u, 8f * u, 8f * u))
            g.color = rgba(accent, 0.95)
            g.fill(RoundRectangle2D.Float(bx0, by, ((bx1 - bx0) * prog).toFloat(), 7f * u, 8f * u, 8f * u))
            g.color = Color.WHITE
            val knobX = bx0 + ((bx1 - bx0) * prog).toFloat()
            g.fill(Ellipse2D.Float(knobX - 11f * u, by + 3.5f * u - 11f * u, 22f * u, 22f * u))
            centeredLyric(g, song, lt, st, cx, y0 + bob + cardH * 0.88f, cardW * 0.86f, u, 34f,
                Color.WHITE, argb(200, 255, 255, 255))
        }
        25 -> { // Spotify Canvas loop: full-bleed cover, 8s ping-pong zoom/pan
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
            titleBlock(g, song, st, cx, h * 0.14f, w * 0.8f, u)
            centeredLyric(g, song, lt, st, cx, h * 0.84f, w * 0.84f, u, 44f,
                Color.WHITE, argb(210, 255, 255, 255))
        }
        26 -> { // AI MV real-footage montage: section images, lyric-boundary cuts, cover-melt fallback
            val imgs = st.footageImages
            if (imgs.isEmpty()) {
                titleBlock(g, song, st, cx, h * 0.16f, w * 0.8f, u)
                bigLyric(g, song, lt, st, accent, cx, h * 0.56f, w * 0.84f, u, 56f, glow = true)
                textMid(g, "实景素材加载中…", cx, h * 0.88f,
                    fontFor(st, false, 500, 22f * u), argb(170, 255, 255, 255))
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
                val ken = easeInOut(local) // Ken Burns, nonlinear
                drawFull(g, gradeImage(imgs[sec], st.footageStyle), w, h,
                    (1.06 + 0.09 * ken).toFloat(), ((ken - 0.5) * 30f * u).toFloat())
                // crossfade into next section over the last 0.55s (beat/lyric cut, eased)
                val remain = secEnd - time
                if (sec < imgs.size - 1 && remain < 0.55) {
                    val a = easeInOut(1 - remain / 0.55)
                    drawFull(g, gradeImage(imgs[sec + 1], st.footageStyle), w, h,
                        1.06f, 0f, a.toFloat())
                }
                g.paint = LinearGradientPaint(0f, h * 0.52f, 0f, h.toFloat(),
                    floatArrayOf(0f, 1f), arrayOf(argb(0, 0, 0, 0), argb(205, 0, 0, 0)))
                g.fillRect(0, (h * 0.52f).roundToInt(), w, h)
                titleBlock(g, song, st, cx, h * 0.13f, w * 0.8f, u)
                centeredLyric(g, song, lt, st, cx, h * 0.82f, w * 0.86f, u, 50f,
                    Color.WHITE, argb(215, 255, 255, 255))
            }
        }
        else -> bigLyric(g, song, lt, st, accent, cx, h * 0.52f, w * 0.84f, u, 64f)
    }
    drawTemplateChrome(g, w, h, song, time, st, accent, u, spectrum)
}

/* ---- classic template 0 (Android drawFrame body) ---- */
private fun drawClassic(g: Graphics2D, w: Int, h: Int, song: Song, time: Double, lt: Double,
                        st: DStyle, spectrum: FloatArray?, accent: Color, accent2: Color, u: Float) {
    val portrait = h > w
    val pad = 52f * u
    val title = song.title; val artist = song.artist; val album = song.album

    /* hook: top-left, accent bar + bold */
    if (st.hook.isNotBlank()) {
        val hs = fitSize(g, st.fontFamily, false, 900, 30f * u, st.hook, w * 0.62f, 18f * u)
        g.color = rgba(accent, 0.95)
        g.fillRect(pad.roundToInt(), (pad - 2f * u).roundToInt(),
            (5f * u).roundToInt().coerceAtLeast(1), (hs * 1.15f).roundToInt())
        textMid(g, st.hook, pad + 18f * u, pad + hs * 0.55f,
            fontFor(st, false, 900, hs), Color.WHITE, TAlign.LEFT,
            shadow = argb(153, 0, 0, 0), shadowR = 12f * u, shadowDy = 2f * u)
    }
    /* watermark */
    if (st.watermark.isNotBlank()) {
        val font = fontFor(st, false, 500, 22f * u)
        if (portrait) textMid(g, st.watermark, w * 0.80f, h * 0.755f, font,
            argb(158, 255, 255, 255), TAlign.RIGHT)
        else textMid(g, st.watermark, w - pad, pad + 16f * u, font,
            argb(158, 255, 255, 255), TAlign.RIGHT)
    }

    /* layout (HTML numbers) */
    var lyricCX: Float; var lyricW: Float; var lyricCY: Float
    var titleCX: Float; var titleY: Float; var alignLeft = false
    when {
        st.layout == 2 -> {
            val vr = min(w, h) * (if (portrait) 0.30f else 0.255f)
            val vx = if (portrait) w * 0.46f else w / 2f; val vy = h * (if (portrait) 0.23f else 0.36f)
            drawVinyl(g, vx, vy, vr, time, u, song, st, accent, accent2)
            if (st.showSpectrum) drawRingSpectrum(g, vx, vy, vr, time, u, accent, spectrum)
            titleCX = vx; titleY = vy + vr + 88f * u
            lyricCX = vx; lyricW = if (portrait) w * 0.76f else w - pad * 2.4f
            lyricCY = h * (if (portrait) 0.65f else 0.865f)
        }
        portrait -> {
            val vr = w * 0.30f; val vx = w * 0.46f; val vy = h * 0.235f
            if (st.layout == 1) {
                drawVinyl(g, vx, vy, vr, time, u, song, st, accent, accent2)
                if (st.showSpectrum) drawRingSpectrum(g, vx, vy, vr, time, u, accent, spectrum)
            } else drawCoverCard(g, vx, vy, vr * 2, u, song, accent, accent2)
            titleCX = vx; titleY = vy + vr + (if (st.layout == 1) 92f else 56f) * u
            lyricCX = vx; lyricW = w * 0.76f; lyricCY = h * 0.645f
        }
        else -> {
            val vr = h * 0.315f; val vx = w * 0.265f; val vy = h * 0.50f
            if (st.layout == 1) {
                drawVinyl(g, vx, vy, vr, time, u, song, st, accent, accent2)
                if (st.showSpectrum) drawRingSpectrum(g, vx, vy, vr, time, u, accent, spectrum)
            } else drawCoverCard(g, vx, vy, vr * 1.72f, u, song, accent, accent2)
            alignLeft = true
            titleCX = w * 0.505f; titleY = h * 0.235f
            lyricCX = w * 0.505f; lyricW = w * 0.445f; lyricCY = h * 0.615f
        }
    }
    // align control: shift text block in landscape
    if (!portrait && st.layout != 2 && st.align != 0) {
        val shift = if (st.align == 1) lyricW * 0.18f else lyricW * 0.36f
        titleCX += shift; lyricCX += shift
    }

    /* title / artist */
    val align = if (alignLeft) TAlign.LEFT else TAlign.CENTER
    val tSize = fitSize(g, st.fontFamily, false, 900, (if (portrait) 46f else 50f) * u, title,
        if (alignLeft) lyricW else w - pad * 2, 24f * u)
    if (title.isNotEmpty())
        textMid(g, title, titleCX, titleY, fontFor(st, false, 900, tSize), Color.WHITE, align,
            shadow = argb(166, 0, 0, 0), shadowR = 16f * u, shadowDy = 3f * u)
    val sub = listOf(artist, if (album.isNotEmpty()) "《$album》" else "")
        .filter { it.isNotEmpty() }.joinToString("  ·  ")
    if (sub.isNotEmpty()) {
        val ss = fitSize(g, st.fontFamily, false, 500, 25f * u, sub,
            if (alignLeft) lyricW else w - pad * 2, 15f * u)
        textMid(g, sub, titleCX, titleY + tSize * 0.72f + 18f * u,
            fontFor(st, false, 500, ss), argb(199, 255, 255, 255), align)
    }
    if (alignLeft && title.isNotEmpty()) {
        g.color = rgba(accent, 0.9)
        g.fillRect(titleCX.roundToInt(), (titleY + tSize * 0.72f + 44f * u).roundToInt(),
            (44f * u).roundToInt(), (3.5f * u).roundToInt().coerceAtLeast(1))
    }

    val lyricTop = titleY + tSize * 0.72f + (if (sub.isNotEmpty()) 58f else 26f) * u
    drawLyrics(g, song, lt, lyricCX, lyricCY, lyricW, u, alignLeft,
        lyricTop, if (portrait) h * 0.76f else h - 52f * u, st, accent)

    if (st.showSpectrum && st.layout == 0 && !portrait)
        drawBottomSpectrum(g, w, h, time, u, pad, accent, spectrum)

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
fun drawFrame(g0: Graphics2D, w: Int, h: Int, song: Song, time: Double, offset: Double,
              st: DStyle, env: FloatArray? = null, fade: Float = 1f) {
    val g = g0
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    val u = min(w, h) / 720f
    val lt = time - offset
    val spectrum = spectrumAt(env, time)
    val (accent, accent2) = accents(song.cover)

    /* background: melted cover + liquefy slices + breathing zoom.
       Opaque flat templates (brat/wall/notes/chalk/crayon) paint over the
       whole frame, so the melted bg would be invisible: skip it. */
    g.color = Color(11, 12, 15); g.fillRect(0, 0, w, h)
    if (st.template in listOf(17, 18, 19, 21, 22)) {
        drawTemplate(g, w, h, song, time, lt, st, spectrum, accent, accent2, u)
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
            g.drawImage(bg, off.roundToInt() - 40, y, off.roundToInt() + w + 40, y2, 0, y, w, y2, null)
            y += slice
        }
    } else g.drawImage(bg, 0, 0, null)
    g.transform = oldT
    g.drawImage(overlayCache(w, h), 0, 0, null)

    if (st.template != 0) drawTemplate(g, w, h, song, time, lt, st, spectrum, accent, accent2, u)
    else drawClassic(g, w, h, song, time, lt, st, spectrum, accent, accent2, u)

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
        bgx.drawImage(small, 0, 0, w, h, null)
        bgx.dispose()
        var y = 0 // static liquefy slices
        while (y < h) {
            val off = (sin(y * 0.016) * 20 + sin(y * 0.005 + 1.3) * 30 + sin(y * 0.045) * 6).toFloat()
            val y2 = min(h, y + 6)
            g.drawImage(bgBmp, off.roundToInt() - 72, y, off.roundToInt() + w + 72, y2, 0, y, w, y2, null)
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
                   maxSize: Float, maxLines: Int): Float {
        if (lyric == null) return y
        val text = lyric.en.trim()
        var size = maxSize; var lines: List<String> = listOf(text)
        while (size > 40f * u) {
            lines = wrapLines(g, fontFor(st, false, 900, size), text, maxW)
            if (lines.size <= maxLines &&
                lines.all { measure(g, fontFor(st, false, 900, size), it) <= maxW }) break
            size -= 6f * u
        }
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
    fun songBlock(x: Float, y: Float, maxW: Float, alignCenter: Boolean) {
        val align = if (alignCenter) TAlign.CENTER else TAlign.LEFT
        val titleText = if (song.title.isEmpty()) "hANDs#dB" else "《${song.title}》"
        val ts = fitSize(g, st.fontFamily, false, 900, 44f * u, titleText, maxW, 28f * u)
        textMid(g, titleText, x, y + 24f * u, fontFor(st, false, 900, ts), Color.WHITE, align,
            shadow = argb(166, 0, 0, 0), shadowR = 14f * u, shadowDy = 3f * u)
        if (song.artist.isNotEmpty()) {
            val ss = fitSize(g, st.fontFamily, false, 500, 29f * u, song.artist, maxW, 20f * u)
            textMid(g, song.artist, x, y + 24f * u + ts * 0.62f + 26f * u,
                fontFor(st, false, 500, ss), argb(209, 255, 255, 255), align)
        }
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
        val cardSize = min(w * 0.64f, h * 0.34f)
        val cardCy = h * (if (h >= 1920) 0.24f else 0.27f)
        g.paint = RadialGradientPaint(Point2D.Float(w / 2f, cardCy), w * 0.62f,
            floatArrayOf(0f, 1f), arrayOf(rgba(brand, 0.34), rgba(brand, 0.0)))
        g.fill(Ellipse2D.Float(w / 2f - w * 0.62f, cardCy - w * 0.62f, w * 1.24f, w * 1.24f))
        coverCard(w / 2f, cardCy, cardSize, -0.015f)
        g.color = rgba(brand, 0.97)
        g.fillRect((w / 2f - 30f * u).roundToInt(), (cardCy + cardSize / 2 + 44f * u).roundToInt(),
            (60f * u).roundToInt(), (7f * u).roundToInt().coerceAtLeast(1))
        val hy = lyricBlock(w / 2f, cardCy + cardSize / 2 + 78f * u, w - 180f * u, true, 72f * u, 3)
        val songY = min(max(hy + 36f * u, h * 0.68f), h * 0.80f)
        songBlock(w / 2f, songY, w - 180f * u, true)
    } else if (variant == 2) {
        val sy = h / 800f
        coverCard(w / 2f, 252f * sy, 320f * u, -0.02f)
        val hy = lyricBlock(w / 2f, 448f * sy, w - 260f * u, true, 58f * u, 2)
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
        val hy = lyricBlock(textX, 168f * sy, textW, false, 80f * u, 3)
        songBlock(textX, max(hy + 34f * u, 556f * sy), textW, false)
    }
    g.dispose()
    return img
}
