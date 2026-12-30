package com.hands.db.desktop

import java.awt.*
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import java.awt.image.RescaleOp
import kotlin.math.*

// Desktop AWT renderer: same visual language as Android (melted blurred
// cover background, sharp foreground cover, scrolling bilingual lyrics,
// spectrum, watermark). Template subset: 0 classic large cover, 1 vinyl,
// 2 centered, 12 Apple Music-ish, 26 AI MV real-footage montage.

data class DStyle(
    var template: Int = 0,
    var vertical: Boolean = false,
    var showTrans: Boolean = true,
    var showSpectrum: Boolean = true,
    var karaoke: Boolean = false,
    var watermark: String = "@hANDs_dB",
    var hook: String = "",
    var fontFamily: Int = 0, // 0 sans 1 serif 2 mono 3 rounded
    var fontScale: Float = 1f,
    var footageImages: List<BufferedImage> = emptyList(),
    var footageCredits: List<String> = emptyList(),
    var footageStyle: String = ""
)

fun fontName(family: Int): String = when (family) {
    1 -> listOf("Songti SC", "SimSun", "Noto Serif CJK SC", "Serif")
    2 -> listOf("Consolas", "Menlo", "DejaVu Sans Mono", "Monospaced")
    3 -> listOf("PingFang SC", "Microsoft YaHei", "Noto Sans CJK SC", "SansSerif")
    else -> listOf("PingFang SC", "Microsoft YaHei", "Noto Sans CJK SC", "SansSerif")
}.firstOrNull { name ->
    GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.contains(name)
} ?: "SansSerif"

private var bgCacheKey: String = ""
private var bgCache: BufferedImage? = null

/** Melted cover background: tiny downscale + blur + darken, cached. */
fun meltedBg(cover: BufferedImage?, w: Int, h: Int): BufferedImage {
    val key = "${System.identityHashCode(cover)}-${w}x$h"
    bgCache?.let { if (key == bgCacheKey) return it }
    val small = BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB)
    val sg = small.createGraphics()
    if (cover != null) {
        val s = max(48f / cover.width, 48f / cover.height)
        sg.drawImage(cover, ((48 - cover.width * s) / 2).toInt(),
            ((48 - cover.height * s) / 2).toInt(),
            (cover.width * s).toInt(), (cover.height * s).toInt(), null)
    } else { sg.color = Color(24, 24, 28); sg.fillRect(0, 0, 48, 48) }
    sg.dispose()
    val k = floatArrayOf(1f, 2f, 1f, 2f, 4f, 2f, 1f, 2f, 1f).map { it / 16f }.toFloatArray()
    var img = small
    repeat(3) { img = ConvolveOp(Kernel(3, 3, k), ConvolveOp.EDGE_NO_OP, null).filter(img, null) }
    val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    val s = max(w.toFloat() / img.width, h.toFloat() / img.height) * 1.15f
    g.drawImage(img, ((w - img.width * s) / 2).toInt(), ((h - img.height * s) / 2).toInt(),
        (img.width * s).toInt(), (img.height * s).toInt(), null)
    g.color = Color(0, 0, 0, 105); g.fillRect(0, 0, w, h)
    g.dispose()
    bgCacheKey = key; bgCache = out
    return out
}

private fun Graphics2D.text(s: String, cx: Float, y: Float, font: Font, color: Color,
                            alignCenter: Boolean = true, alpha: Float = 1f) {
    this.font = font; this.color = color
    val old = composite
    composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha.coerceIn(0f, 1f))
    val w = fontMetrics.stringWidth(s)
    drawString(s, if (alignCenter) cx - w / 2f else cx - w, y) // else = right-aligned at cx
    composite = old
}
private fun fitFont(g: Graphics2D, s: String, family: String, style: Int,
                    startPx: Float, maxW: Float): Font {
    var px = startPx
    while (px > 10f) {
        val f = Font(family, style, px.roundToInt())
        if (g.getFontMetrics(f).stringWidth(s) <= maxW) return f
        px *= 0.92f
    }
    return Font(family, style, 10)
}
private fun wrap(g: Graphics2D, s: String, font: Font, maxW: Float): List<String> {
    val fm = g.getFontMetrics(font)
    if (fm.stringWidth(s) <= maxW) return listOf(s)
    val lines = mutableListOf<String>(); var cur = ""
    for (ch in s) {
        if (fm.stringWidth(cur + ch) > maxW && cur.isNotEmpty()) { lines.add(cur); cur = "$ch" }
        else cur += ch
    }
    if (cur.isNotEmpty()) lines.add(cur)
    return lines.take(3)
}

fun currentCue(song: Song, time: Double, offset: Double): Int {
    val t = time - offset
    var idx = -1
    for (i in song.cues.indices) if (song.cues[i].t <= t) idx = i else break
    return idx
}

/** Scrolling bilingual lyrics centered at (cx, cy); current line big. */
private fun lyricBlock(g: Graphics2D, w: Int, song: Song, time: Double, offset: Double,
                       st: DStyle, cx: Float, cy: Float, maxW: Float, u: Float) {
    val fam = fontName(st.fontFamily)
    val idx = currentCue(song, time, offset)
    if (song.cues.isEmpty()) {
        g.text("粘贴链接生成歌词", cx, cy, Font(fam, Font.PLAIN, (26 * u).roundToInt()),
            Color(255, 255, 255, 170))
        return
    }
    val lineH = 82f * u * st.fontScale
    for (d in -2..2) {
        val i = idx + d
        if (i < 0 || i >= song.cues.size) continue
        val cue = song.cues[i]
        val cur = d == 0
        val y = cy + d * lineH
        val alpha = when (abs(d)) { 0 -> 1f; 1 -> 0.55f; else -> 0.28f }
        val size = (if (cur) 40f else 30f) * u * st.fontScale
        val font = fitFont(g, cue.en, fam, if (cur) Font.BOLD else Font.PLAIN, size, maxW)
        if (cur && st.karaoke && cue.words.isNotEmpty()) {
            val t = time - offset
            val totalW = g.getFontMetrics(font).stringWidth(cue.en).toFloat()
            var x = cx - totalW / 2f
            g.font = font
            for (word in cue.words) {
                val ww = g.fontMetrics.stringWidth(word.text + " ").toFloat()
                val prog = ((t - word.start) / max(0.01, word.end - word.start)).coerceIn(0.0, 1.0)
                g.color = Color(255, 255, 255, 110)
                g.drawString(word.text, x, y)
                if (prog > 0) {
                    val clip = g.clip
                    g.setClip(x.toInt(), (y - size).toInt(), (ww * prog).toInt(), (size * 1.6f).toInt())
                    g.color = Color.WHITE; g.drawString(word.text, x, y)
                    g.clip = clip
                }
                x += ww
            }
        } else {
            g.text(cue.en, cx, y, font, Color.WHITE, alpha = alpha)
        }
        if (cur && st.showTrans && cue.zh.isNotBlank()) {
            val zf = fitFont(g, cue.zh, fam, Font.PLAIN, 26f * u * st.fontScale, maxW)
            g.text(cue.zh, cx, y + 38f * u * st.fontScale, zf,
                Color(255, 255, 255, 220), alpha = 0.95f)
        }
    }
}

private fun titleBlock(g: Graphics2D, song: Song, st: DStyle, cx: Float, y: Float,
                       maxW: Float, u: Float) {
    val fam = fontName(st.fontFamily)
    if (st.hook.isNotBlank())
        g.text(st.hook, cx, y, fitFont(g, st.hook, fam, Font.PLAIN, 26f * u, maxW),
            Color(255, 255, 255, 210))
    val ty = y + if (st.hook.isNotBlank()) 52f * u else 0f
    g.text(song.title.ifEmpty { "hANDs#dB" }, cx, ty,
        fitFont(g, song.title.ifEmpty { "hANDs#dB" }, fam, Font.BOLD, 46f * u, maxW), Color.WHITE)
    if (song.artist.isNotBlank())
        g.text(song.artist, cx, ty + 40f * u,
            fitFont(g, song.artist, fam, Font.PLAIN, 28f * u, maxW), Color(255, 255, 255, 200))
}

private fun spectrum(g: Graphics2D, w: Int, h: Int, env: FloatArray?, time: Double, u: Float) {
    val bars = 48
    val bw = w * 0.72f / bars
    val baseY = h - 56f * u
    for (i in 0 until bars) {
        val v = if (env != null && env.isNotEmpty()) {
            val idx = ((time * 100).toInt() + i * 2).coerceIn(0, env.size - 1)
            env[idx].coerceIn(0f, 1f)
        } else (0.25f + 0.2f * sin(time * 3 + i * 0.7).toFloat())
        val bh = (14f + v * 90f) * u
        val x = w * 0.14f + i * bw
        g.color = Color(255, 255, 255, 165)
        g.fill(RoundRectangle2D.Float(x, baseY - bh, bw * 0.55f, bh, bw * 0.5f, bw * 0.5f))
    }
}

private val gradeCache = HashMap<String, BufferedImage>()
/** Color grade for real-footage style presets (mirrors Android), cached. */
private fun gradeImage(img: BufferedImage, style: String): BufferedImage {
    val key = "${System.identityHashCode(img)}|$style"
    gradeCache[key]?.let { return it }
    val out = gradeImageUncached(img, style)
    if (gradeCache.size > 24) gradeCache.clear()
    gradeCache[key] = out
    return out
}
private fun gradeImageUncached(img: BufferedImage, style: String): BufferedImage {
    val (r, gg, b) = when {
        style.contains("黑白") -> return run {
            val gray = BufferedImage(img.width, img.height, BufferedImage.TYPE_BYTE_GRAY)
            gray.createGraphics().apply { drawImage(img, 0, 0, null); dispose() }
            val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
            out.createGraphics().apply { drawImage(gray, 0, 0, null); dispose() }
            out
        }
        style.contains("复古") || style.contains("胶片") -> Triple(1.12f, 1.02f, 0.82f)
        style.contains("夜景") || style.contains("霓虹") -> Triple(0.92f, 1.0f, 1.18f)
        style.contains("海边") || style.contains("日落") -> Triple(1.1f, 1.02f, 0.9f)
        style.contains("雨") -> Triple(0.94f, 0.98f, 1.05f)
        else -> return img
    }
    val op = RescaleOp(floatArrayOf(r, gg, b), floatArrayOf(0f, 0f, 0f), null)
    val rgb = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
    rgb.createGraphics().apply { drawImage(img, 0, 0, null); dispose() }
    return op.filter(rgb, null)
}

private fun drawFull(g: Graphics2D, img: BufferedImage, w: Int, h: Int,
                     zoom: Float, panX: Float, alpha: Float) {
    val s = max(w.toFloat() / img.width, h.toFloat() / img.height) * zoom
    val dw = img.width * s; val dh = img.height * s
    val old = g.composite
    g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha.coerceIn(0f, 1f))
    g.drawImage(img, ((w - dw) / 2 + panX).toInt(), ((h - dh) / 2).toInt(),
        dw.roundToInt(), dh.roundToInt(), null)
    g.composite = old
}

fun drawFrame(g0: Graphics2D, w: Int, h: Int, song: Song, time: Double, offset: Double,
              st: DStyle, env: FloatArray? = null, fadeAlpha: Float = 1f) {
    val g = g0
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    val u = min(w, h) / 720f
    val cx = w / 2f
    val portrait = h > w

    if (st.template == 26 && st.footageImages.isNotEmpty()) {
        val imgs = st.footageImages
        val dur = if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 0.0) + 4
        val bounds = (1 until imgs.size).map { s ->
            val target = dur * s / imgs.size
            song.cues.minByOrNull { abs(it.t - target) }?.t ?: target
        }
        var sec = bounds.count { time >= it }.coerceIn(0, imgs.size - 1)
        val secStart = if (sec == 0) 0.0 else bounds[sec - 1]
        val secEnd = if (sec < bounds.size) bounds[sec] else dur
        val local = ((time - secStart) / max(0.5, secEnd - secStart)).coerceIn(0.0, 1.0)
        val ken = local * local * (3 - 2 * local)
        drawFull(g, gradeImage(imgs[sec], st.footageStyle), w, h,
            (1.06 + 0.09 * ken).toFloat(), ((ken - 0.5) * 30f * u).toFloat(), 1f)
        val remain = secEnd - time
        if (sec < imgs.size - 1 && remain < 0.55) {
            val a = (1 - remain / 0.55).let { it * it * (3 - 2 * it) }
            drawFull(g, gradeImage(imgs[sec + 1], st.footageStyle), w, h, 1.06f, 0f, a.toFloat())
        }
        g.paint = GradientPaint(0f, h * 0.52f, Color(0, 0, 0, 0), 0f, h.toFloat(), Color(0, 0, 0, 205))
        g.fillRect(0, (h * 0.52f).toInt(), w, h)
        titleBlock(g, song, st, cx, h * 0.13f, w * 0.8f, u)
        lyricBlock(g, w, song, time, offset, st, cx, h * 0.82f, w * 0.86f, u)
    } else {
        g.drawImage(meltedBg(song.cover, w, h), 0, 0, null)
        when (st.template) {
            1 -> { // vinyl
                val d = min(w, h) * if (portrait) 0.62f else 0.52f
                val vx = if (portrait) cx else w * 0.30f
                val vy = if (portrait) h * 0.30f else h * 0.46f
                g.color = Color(12, 12, 14)
                g.fillOval((vx - d / 2).toInt(), (vy - d / 2).toInt(), d.toInt(), d.toInt())
                g.color = Color(255, 255, 255, 28)
                for (r in 1..5) {
                    val rr = d * (0.16f + r * 0.065f)
                    g.drawOval((vx - rr).toInt(), (vy - rr).toInt(), (rr * 2).toInt(), (rr * 2).toInt())
                }
                song.cover?.let { cov ->
                    val cd = d * 0.38f
                    val clip = g.clip
                    g.clip = java.awt.geom.Ellipse2D.Float(vx - cd / 2, vy - cd / 2, cd, cd)
                    g.drawImage(cov, (vx - cd / 2).toInt(), (vy - cd / 2).toInt(),
                        cd.toInt(), cd.toInt(), null)
                    g.clip = clip
                }
                g.color = Color.WHITE
                g.fillOval((vx - 5 * u).toInt(), (vy - 5 * u).toInt(), (10 * u).toInt(), (10 * u).toInt())
                if (portrait) {
                    titleBlock(g, song, st, cx, h * 0.62f, w * 0.86f, u)
                    lyricBlock(g, w, song, time, offset, st, cx, h * 0.80f, w * 0.88f, u)
                } else {
                    titleBlock(g, song, st, w * 0.72f, h * 0.24f, w * 0.48f, u)
                    lyricBlock(g, w, song, time, offset, st, w * 0.72f, h * 0.58f, w * 0.50f, u)
                }
            }
            2 -> { // centered
                song.cover?.let { cov ->
                    val cs = min(w, h) * 0.34f
                    val x = cx - cs / 2; val y = h * if (portrait) 0.10f else 0.08f
                    val clip = g.clip
                    g.clip = RoundRectangle2D.Float(x, y, cs, cs, 28f * u, 28f * u)
                    g.drawImage(cov, x.toInt(), y.toInt(), cs.toInt(), cs.toInt(), null)
                    g.clip = clip
                }
                titleBlock(g, song, st, cx, h * if (portrait) 0.52f else 0.56f, w * 0.86f, u)
                lyricBlock(g, w, song, time, offset, st, cx, h * 0.78f, w * 0.88f, u)
            }
            12 -> { // Apple Music-ish: big cover left, lyrics right
                if (portrait) {
                    song.cover?.let { cov ->
                        val cs = w * 0.78f; val x = cx - cs / 2
                        val clip = g.clip
                        g.clip = RoundRectangle2D.Float(x, h * 0.08f, cs, cs, 30f * u, 30f * u)
                        g.drawImage(cov, x.toInt(), (h * 0.08f).toInt(), cs.toInt(), cs.toInt(), null)
                        g.clip = clip
                    }
                    titleBlock(g, song, st, cx, h * 0.60f, w * 0.86f, u)
                    lyricBlock(g, w, song, time, offset, st, cx, h * 0.80f, w * 0.88f, u)
                } else {
                    song.cover?.let { cov ->
                        val cs = h * 0.62f; val x = w * 0.08f; val y = h * 0.19f
                        val clip = g.clip
                        g.clip = RoundRectangle2D.Float(x, y, cs, cs, 30f * u, 30f * u)
                        g.drawImage(cov, x.toInt(), y.toInt(), cs.toInt(), cs.toInt(), null)
                        g.clip = clip
                    }
                    titleBlock(g, song, st, w * 0.68f, h * 0.22f, w * 0.54f, u)
                    lyricBlock(g, w, song, time, offset, st, w * 0.68f, h * 0.58f, w * 0.56f, u)
                }
            }
            else -> { // 0 classic large cover (default, same as Android)
                if (portrait) {
                    song.cover?.let { cov ->
                        val cs = w * 0.82f; val x = cx - cs / 2
                        val clip = g.clip
                        g.clip = RoundRectangle2D.Float(x, h * 0.07f, cs, cs, 32f * u, 32f * u)
                        g.drawImage(cov, x.toInt(), (h * 0.07f).toInt(), cs.toInt(), cs.toInt(), null)
                        g.clip = clip
                    }
                    titleBlock(g, song, st, cx, h * 0.60f, w * 0.88f, u)
                    lyricBlock(g, w, song, time, offset, st, cx, h * 0.80f, w * 0.90f, u)
                } else {
                    song.cover?.let { cov ->
                        val cs = h * 0.68f; val x = w * 0.07f; val y = (h - cs) / 2
                        val clip = g.clip
                        g.clip = RoundRectangle2D.Float(x, y, cs, cs, 32f * u, 32f * u)
                        g.drawImage(cov, x.toInt(), y.toInt(), cs.toInt(), cs.toInt(), null)
                        g.clip = clip
                    }
                    titleBlock(g, song, st, w * 0.69f, h * 0.22f, w * 0.54f, u)
                    lyricBlock(g, w, song, time, offset, st, w * 0.69f, h * 0.58f, w * 0.56f, u)
                }
            }
        }
        if (st.template == 26)
            g.text("实景素材加载中…", cx, h * 0.92f,
                Font(fontName(st.fontFamily), Font.PLAIN, (22 * u).roundToInt()),
                Color(255, 255, 255, 170))
    }
    if (st.showSpectrum && st.template != 26) spectrum(g, w, h, env, time, u)
    // progress hairline + watermark
    val dur = if (song.duration > 0) song.duration else 1.0
    g.color = Color(255, 255, 255, 60); g.fillRect(0, h - max(2, (3 * u).toInt()), w, max(2, (3 * u).toInt()))
    g.color = Color(255, 45, 120, 235)
    g.fillRect(0, h - max(2, (3 * u).toInt()), (w * (time / dur).coerceIn(0.0, 1.0)).toInt(),
        max(2, (3 * u).toInt()))
    if (st.watermark.isNotBlank())
        g.text(st.watermark, w - 26f * u, h - 26f * u,
            Font(fontName(st.fontFamily), Font.PLAIN, (22 * u).roundToInt()),
            Color(255, 255, 255, 190), alignCenter = false)
    if (fadeAlpha < 1f) {
        g.color = Color(0, 0, 0, ((1f - fadeAlpha) * 255).roundToInt().coerceIn(0, 255))
        g.fillRect(0, 0, w, h)
    }
}

/** Cover image: only lyric + translation + title + artist over melted cover. */
fun drawCover(song: Song, w: Int, h: Int, st: DStyle): BufferedImage {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.drawImage(meltedBg(song.cover, w, h), 0, 0, null)
    val u = min(w, h) / 720f
    val fam = fontName(st.fontFamily)
    val cue = song.cues.filter { it.en.isNotBlank() }.maxByOrNull { it.en.length }
    val cx = w / 2f
    var y = h * 0.34f
    if (cue != null) {
        val lf = fitFont(g, cue.en, fam, Font.BOLD, 54f * u, w * 0.86f)
        for (line in wrap(g, cue.en, lf, w * 0.86f)) {
            g.text(line, cx, y, lf, Color.WHITE); y += 66f * u
        }
        if (cue.zh.isNotBlank()) {
            y += 8f * u
            g.text(cue.zh, cx, y, fitFont(g, cue.zh, fam, Font.PLAIN, 32f * u, w * 0.86f),
                Color(255, 255, 255, 225)); y += 40f * u
        }
    }
    titleBlock(g, song, st.copy(hook = ""), cx, h * 0.80f, w * 0.86f, u)
    g.dispose()
    return img
}
