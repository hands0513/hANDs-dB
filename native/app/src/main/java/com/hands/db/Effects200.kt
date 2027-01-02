package com.hands.db

import android.graphics.*
import kotlin.math.*

/** 参数化背景效果引擎 (0.1.5.15): 51 个独立渲染家族 × 参数变体。
 *  思路源自 hands-db-animation-library/research*.md 的 220 仓库清单,
 *  全部自研 Canvas 实现不抄代码; 预览/导出同路径, 软件画布不黑屏。
 *  参数可由 hotupdate effects 段 kind=param 下发 (params 字段),
 *  内置目录 (id 31..234) 兜底。批次C/D: family 51..82 (id 235..362)
 *  同类工具效果见 SimilarFx.kt (ClipWeaver/Glitchframe MIT,
 *  Phrasync Apache-2.0, 学逻辑自研实现, 署名在该文件头)。 */
data class ParamFx(val family: Int, val seed: Int, val hue: Float,
                   val density: Float, val speed: Float, val scale: Float, val light: Float) {
    companion object {
        fun parse(s: String, fallbackFamily: Int): ParamFx? {
            val p = s.split(",").mapNotNull { it.trim().toFloatOrNull() }
            if (p.size < 7) return null
            return ParamFx(p[0].toInt().coerceIn(0, 82), p[1].toInt(), p[2],
                p[3].coerceIn(0.2f, 3f), p[4].coerceIn(0.1f, 3f),
                p[5].coerceIn(0.3f, 3f), p[6].coerceIn(-0.6f, 0.8f))
        }
        fun builtin(id: Int): ParamFx {
            val i = (id - 31).coerceAtLeast(0); val fam = i / 4; val v = i % 4
            val hues = floatArrayOf(0f, 40f, 90f, 160f)
            val dens = floatArrayOf(1f, 0.8f, 0.7f, 1.4f)
            val spds = floatArrayOf(1f, 0.7f, 1.2f, 1.1f)
            val scls = floatArrayOf(1f, 1.3f, 0.8f, 1.1f)
            val lgts = floatArrayOf(0f, -0.25f, 0.45f, 0.1f)
            return ParamFx(fam, 1000 + fam * 37 + v * 101, hues[v], dens[v], spds[v], scls[v], lgts[v])
        }
    }
}

private class Rng(var s: Int) {
    fun next(): Double { s = (s * 1103515245 + 12345) and 0x7fffffff; return s / 2147483647.0 }
    fun range(a: Double, b: Double) = a + next() * (b - a)
}
private fun argb(c: Int, a: Double) = Color.argb((a * 255).roundToInt().coerceIn(0, 255),
    Color.red(c), Color.green(c), Color.blue(c))
private fun hueShift(c: Int, deg: Float, light: Float): Int {
    val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
    hsv[0] = (hsv[0] + deg + 360f) % 360f
    hsv[1] = (hsv[1] * 1.15f).coerceIn(0.25f, 1f)
    hsv[2] = (hsv[2] + light).coerceIn(0.12f, 1f)
    return Color.HSVToColor(hsv)
}
private fun coverPx(song: Song, fx: Double, fy: Double): Int? {
    val b = song.cover ?: return null
    val x = (fx * (b.width - 1)).toInt().coerceIn(0, b.width - 1)
    val y = (fy * (b.height - 1)).toInt().coerceIn(0, b.height - 1)
    return try { b.getPixel(x, y) } catch (e: Exception) { null }
}

fun drawParamFx(cv: Canvas, w: Int, h: Int, song: Song, time: Double,
                fx: ParamFx, accent: Int, u: Float) {
    val t = time * fx.speed
    val main = hueShift(accent, fx.hue, fx.light * 0.4f)
    val second = hueShift(accent, fx.hue + 70f, fx.light * 0.4f)
    val third = hueShift(accent, fx.hue + 150f, fx.light * 0.4f)
    val cols = intArrayOf(main, second, third, Color.WHITE)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val bg = if (fx.light > 0.3f) Color.rgb(238, 236, 242) else Color.rgb(12, 12, 22)
    cv.drawColor(bg)
    val rng = Rng(fx.seed)
    val den = fx.density; val sc = fx.scale
    val cx = w / 2f; val cy = h / 2f
    when (fx.family) {
        0 -> { // 合成波落日: 条纹太阳 + 透视网格地面
            val sr = min(w, h) * 0.30f * sc
            p.shader = LinearGradient(0f, cy - sr, 0f, cy + sr,
                intArrayOf(Color.rgb(255, 210, 90), main), null, Shader.TileMode.CLAMP)
            cv.drawCircle(cx, cy - h * 0.06f, sr, p); p.shader = null
            p.color = bg
            for (i in 0..5) { val y = cy - h * 0.06f + sr * (0.1f + i * 0.16f)
                cv.drawRect(cx - sr, y, cx + sr, y + sr * 0.05f * (i + 1), p) }
            p.color = argb(second, 0.85); p.strokeWidth = 2f * u; p.style = Paint.Style.STROKE
            val horizon = h * 0.62f
            for (i in -10..10) cv.drawLine(cx + i * w * 0.04f, horizon, cx + i * w * 0.22f, h.toFloat(), p)
            for (i in 0..8) { val f = ((i + (t * 0.7) % 1.0) / 8.0); val y = horizon + (h - horizon) * (f * f).toFloat()
                cv.drawLine(0f, y, w.toFloat(), y, p) }
            p.style = Paint.Style.FILL
        }
        1 -> { // 数字雨
            p.typeface = Typeface.MONOSPACE; p.textSize = 22f * u * sc
            val chars = "アイウエオカキクケコサシスセソ0123456789ABCDEF"
            val colW = 26f * u * sc; val n = (w / colW).toInt()
            for (i in 0 until n) { val r = Rng(fx.seed + i * 131)
                val speed = r.range(0.5, 1.4); val off = r.next()
                val head = (((t * speed * 0.25 + off) % 1.3) - 0.15) * h
                for (k in 0 until (14 * den).toInt()) {
                    val y = head - k * 24f * u * sc; if (y < -30 || y > h + 30) continue
                    p.color = argb(if (k == 0) Color.WHITE else main, max(0.05, 1.0 - k / 14.0))
                    cv.drawText(chars[((r.next() * chars.length).toInt())].toString(), i * colW, y.toFloat(), p)
                } }
        }
        2 -> { // 超空间星流
            p.style = Paint.Style.STROKE
            for (i in 0 until (160 * den).toInt()) { val r = Rng(fx.seed + i * 17)
                val ang = r.next() * PI * 2; val ph = (r.next() + t * 0.22 * r.range(0.6, 1.6)) % 1.0
                val d0 = ph * ph * max(w, h) * 0.75; val d1 = d0 + 14 * u + ph * 90 * u * sc
                p.color = argb(cols[i % 3], 0.25 + ph * 0.75); p.strokeWidth = (1 + ph * 3).toFloat() * u
                cv.drawLine(cx + (cos(ang) * d0).toFloat(), cy + (sin(ang) * d0).toFloat(),
                    cx + (cos(ang) * d1).toFloat(), cy + (sin(ang) * d1).toFloat(), p) }
            p.style = Paint.Style.FILL
        }
        3 -> { // 萤火粒子
            for (i in 0 until (90 * den).toInt()) { val r = Rng(fx.seed + i * 29)
                val x = (r.next() * w + sin(t * r.range(0.3, 0.9) + i) * 40 * u * sc).toFloat()
                val y = (r.next() * h + cos(t * r.range(0.2, 0.7) + i * 1.7) * 34 * u * sc).toFloat()
                val tw = 0.35 + 0.65 * abs(sin(t * 1.3 + i * 2.1))
                p.shader = RadialGradient(x, y, 16f * u * sc, intArrayOf(argb(main, 0.55 * tw), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                cv.drawCircle(x, y, 16f * u * sc, p); p.shader = null
                p.color = argb(Color.WHITE, tw); cv.drawCircle(x, y, 2.2f * u, p) }
        }
        4 -> { // 夜雨斜线
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f * u
            for (i in 0 until (220 * den).toInt()) { val r = Rng(fx.seed + i * 13)
                val x0 = r.next() * (w + 200) - 100; val sp = r.range(0.7, 1.5)
                val y = ((r.next() + t * sp * 0.55) % 1.15 - 0.07) * h
                val len = (26 + 40 * sp) * u * sc
                p.color = argb(second, 0.35 + 0.4 * sp / 1.5)
                cv.drawLine(x0.toFloat(), y.toFloat(), (x0 - len * 0.28).toFloat(), (y + len).toFloat(), p) }
            p.style = Paint.Style.FILL
        }
        5 -> { // 飘雪
            for (i in 0 until (180 * den).toInt()) { val r = Rng(fx.seed + i * 19)
                val sp = r.range(0.25, 0.8); val y = ((r.next() + t * sp * 0.16) % 1.1 - 0.05) * h
                val x = r.next() * w + sin(t * 0.8 + i * 1.3) * 26 * u * sc
                p.color = argb(Color.WHITE, 0.35 + sp * 0.7)
                cv.drawCircle(x.toFloat(), y.toFloat(), (1.6 + sp * 4.4).toFloat() * u * sc, p) }
        }
        6 -> { // 气泡上浮
            p.style = Paint.Style.STROKE
            for (i in 0 until (70 * den).toInt()) { val r = Rng(fx.seed + i * 23)
                val sp = r.range(0.3, 1.0); val y = (1.08 - ((r.next() + t * sp * 0.14) % 1.16)) * h
                val x = r.next() * w + sin(t + i) * 18 * u
                val rad = (6 + r.next() * 30 * sc).toFloat() * u
                p.color = argb(cols[i % 3], 0.55); p.strokeWidth = 2f * u
                cv.drawCircle(x.toFloat(), y.toFloat(), rad, p)
                p.color = argb(Color.WHITE, 0.7)
                cv.drawCircle((x - rad * 0.35).toFloat(), (y - rad * 0.35).toFloat(), rad * 0.16f, p) }
            p.style = Paint.Style.FILL
        }
        7 -> { // 纸屑雨
            for (i in 0 until (130 * den).toInt()) { val r = Rng(fx.seed + i * 31)
                val sp = r.range(0.35, 0.95); val y = ((r.next() + t * sp * 0.22) % 1.12 - 0.06) * h
                val x = r.next() * w + sin(t * 2 + i) * 30 * u
                val s = (7 + r.next() * 10).toFloat() * u * sc
                cv.save(); cv.translate(x.toFloat(), y.toFloat()); cv.rotate(((t * 160 + i * 47) % 360).toFloat())
                p.color = argb(cols[i % 3], 0.9)
                if (i % 3 == 0) cv.drawCircle(0f, 0f, s / 2, p) else cv.drawRect(-s / 2, -s / 4, s / 2, s / 4, p)
                cv.restore() }
        }
        8 -> { // 频谱柱阵
            val n = (36 * den).toInt().coerceAtLeast(8); val bw = w.toFloat() / n
            for (i in 0 until n) {
                val v = 0.25 + 0.75 * abs(sin(t * 2.2 + i * 0.55) * sin(t * 0.9 + i * 0.21))
                val bh = (h * 0.55 * v * sc).toFloat()
                p.shader = LinearGradient(0f, h - bh, 0f, h.toFloat(),
                    intArrayOf(main, second), null, Shader.TileMode.CLAMP)
                cv.drawRoundRect(RectF(i * bw + bw * 0.18f, h - bh, (i + 1) * bw - bw * 0.18f, h.toFloat()), bw * 0.2f, bw * 0.2f, p)
                p.shader = null }
        }
        9 -> { // 波形线群
            p.style = Paint.Style.STROKE
            for (k in 0 until (9 * den).toInt().coerceAtLeast(3)) {
                val path = Path(); val baseY = h * (0.2f + 0.075f * k)
                for (x in 0..w step 16) { val y = baseY + sin(x * 0.008 * sc + t * 1.6 + k * 0.8) * h * 0.045 * sin(k + t * 0.5)
                    if (x == 0) path.moveTo(0f, y.toFloat()) else path.lineTo(x.toFloat(), y.toFloat()) }
                p.color = argb(cols[k % 3], 0.75); p.strokeWidth = 2.6f * u; cv.drawPath(path, p) }
            p.style = Paint.Style.FILL
        }
        10 -> { // 涟漪同心圆
            p.style = Paint.Style.STROKE
            for (i in 0 until (12 * den).toInt().coerceAtLeast(4)) {
                val ph = (i / 12.0 + t * 0.14) % 1.0
                p.color = argb(cols[i % 3], (1 - ph) * 0.85); p.strokeWidth = (2 + 5 * (1 - ph)).toFloat() * u
                cv.drawCircle(cx, cy, (ph * max(w, h) * 0.62 * sc).toFloat(), p) }
            p.style = Paint.Style.FILL
        }
        11 -> { // 旋涡星系
            for (i in 0 until (420 * den).toInt()) { val r = Rng(fx.seed + i * 7)
                val arm = i % 3; val d = Math.pow(r.next(), 0.65) * min(w, h) * 0.52 * sc
                val ang = arm * PI * 2 / 3 + d * 0.011 + t * 0.14 + r.range(-0.16, 0.16)
                val x = cx + cos(ang) * d; val y = cy + sin(ang) * d * 0.72
                p.color = argb(cols[i % 4], 0.3 + 0.7 * (1 - d / (min(w, h) * 0.55)))
                cv.drawCircle(x.toFloat(), y.toFloat(), ((1.2 + r.next() * 2.6) * u).toFloat(), p) }
            p.shader = RadialGradient(cx, cy, min(w, h) * 0.2f, intArrayOf(argb(Color.WHITE, 0.8), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            cv.drawCircle(cx, cy, min(w, h) * 0.2f, p); p.shader = null
        }
        12 -> { // 漩涡弧线
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            for (i in 0 until (26 * den).toInt().coerceAtLeast(8)) {
                val rad = (i + 1) * min(w, h) * 0.021f * sc
                val start = ((t * (40 + i * 3) + i * 37) % 360).toFloat()
                p.color = argb(cols[i % 3], 0.8 - i * 0.02); p.strokeWidth = 5f * u
                cv.drawArc(RectF(cx - rad, cy - rad, cx + rad, cy + rad), start, 120f + i * 4, false, p) }
            p.style = Paint.Style.FILL
        }
        13, 41, 42, 50 -> { // 等离子/星云/网格渐变/流体色团: 漂移色团 (密度/半径/混合各异)
            val n = when (fx.family) { 41 -> 7; 42 -> 5; 50 -> 9; else -> 6 }
            for (k in 0 until (n * den).toInt().coerceAtLeast(3)) { val r = Rng(fx.seed + k * 41)
                val bx = w * (0.15 + 0.7 * r.next()) + sin(t * r.range(0.14, 0.4) + k * 2.1) * w * 0.13
                val by = h * (0.15 + 0.7 * r.next()) + cos(t * r.range(0.12, 0.34) + k * 1.6) * h * 0.15
                val rad = max(w, h) * (0.22 + r.next() * 0.3) * sc
                p.shader = RadialGradient(bx.toFloat(), by.toFloat(), rad.toFloat(),
                    intArrayOf(argb(cols[k % 3], if (fx.family == 42) 0.5 else 0.62), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null }
            if (fx.family == 41) for (i in 0 until (160 * den).toInt()) { val r = Rng(fx.seed + i * 3)
                p.color = argb(Color.WHITE, 0.3 + 0.7 * abs(sin(t * 1.8 + i)))
                cv.drawCircle((r.next() * w).toFloat(), (r.next() * h).toFloat(), (1 + r.next() * 2).toFloat() * u, p) }
        }
        14 -> { // 极光帘
            for (k in 0 until (6 * den).toInt().coerceAtLeast(3)) {
                val path = Path(); val baseY = h * (0.12f + 0.09f * k)
                path.moveTo(0f, baseY)
                for (x in 0..w step 32) path.lineTo(x.toFloat(),
                    (baseY + sin(x * 0.004 * sc + t * 0.7 + k * 1.7) * h * 0.07).toFloat())
                path.lineTo(w.toFloat(), h.toFloat()); path.lineTo(0f, h.toFloat()); path.close()
                p.shader = LinearGradient(0f, baseY, 0f, h.toFloat(),
                    intArrayOf(argb(cols[k % 3], 0.42), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                cv.drawPath(path, p); p.shader = null }
        }
        15 -> { // 丝绸光带
            for (i in -3 until (13 * den).toInt().coerceAtLeast(6)) {
                val x = w * i / 10f + sin(t * 0.6 + i * 0.8).toFloat() * 46 * u * sc
                p.shader = LinearGradient(x, 0f, x + w * 0.17f, h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, argb(cols[((i % 3) + 3) % 3], 0.34), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(x - w * 0.1f, 0f, x + w * 0.3f, h.toFloat(), p); p.shader = null }
        }
        16 -> { // 蜂窝脉冲
            val s = 44f * u * sc; val hh = s * 0.866f
            var row = 0; var y = 0f
            while (y < h + s) { var x = if (row % 2 == 0) 0f else s * 0.75f
                while (x < w + s) {
                    val d = hypot((x - cx).toDouble(), (y - cy).toDouble())
                    val pulse = 0.5 + 0.5 * sin(d * 0.012 - t * 2.4)
                    p.color = argb(cols[(row + (x / s).toInt()) % 3], 0.10 + 0.5 * pulse * den.coerceAtMost(1.4f) / 1.4)
                    val path = Path()
                    for (k in 0..5) { val a = PI / 3 * k
                        val px = x + cos(a) * s * 0.46; val py = y + sin(a) * s * 0.46
                        if (k == 0) path.moveTo(px.toFloat(), py.toFloat()) else path.lineTo(px.toFloat(), py.toFloat()) }
                    path.close(); cv.drawPath(path, p); x += s * 1.5f }
                y += hh; row++ }
        }
        17 -> { // 三角马赛克
            val s = 64f * u * sc; var row = 0; var y = 0f
            while (y < h + s) { var x = 0f; var col = 0
                while (x < w + s) { val r = Rng(fx.seed + row * 97 + col * 13)
                    val tw = 0.5 + 0.5 * sin(t * 1.4 + r.next() * 6.28)
                    p.color = argb(cols[(row + col) % 3], 0.14 + 0.55 * tw)
                    val path = Path()
                    if ((row + col) % 2 == 0) { path.moveTo(x, y + s); path.lineTo(x + s / 2, y); path.lineTo(x + s, y + s) }
                    else { path.moveTo(x, y); path.lineTo(x + s, y); path.lineTo(x + s / 2, y + s) }
                    path.close(); cv.drawPath(path, p); x += s; col++ }
                y += s * 0.86f; row++ }
        }
        18 -> { // 棋盘波浪
            val s = 56f * u * sc; var row = 0; var y = 0f
            while (y < h + s) { var x = 0f; var col = 0
                while (x < w + s) { if ((row + col) % 2 == 0) {
                    val lift = sin(x * 0.01 + y * 0.008 + t * 2.0) * 8 * u
                    p.color = argb(cols[(row * 3 + col) % 3], 0.5)
                    cv.drawRect(x, (y + lift).toFloat(), x + s, (y + s + lift).toFloat(), p) }
                    x += s; col++ }
                y += s; row++ }
        }
        19 -> { // 斜纹流光
            cv.save(); cv.rotate(-24f, cx, cy)
            val s = 54f * u * sc; var i = -20
            while (i < 40) { val x = i * s + ((t * 60 * u) % (s * 3)).toFloat()
                p.color = argb(cols[((i % 3) + 3) % 3], if (i % 3 == 0) 0.65 else 0.28)
                cv.drawRect(x, -h.toFloat(), x + s * 0.55f, h * 2f, p); i++ }
            cv.restore()
        }
        20 -> { // 点阵波浪
            val s = 42f * u * sc / den.coerceAtLeast(0.5f); var y = s / 2
            while (y < h) { var x = s / 2
                while (x < w) { val v = sin(x * 0.008 + t * 2.2) * cos(y * 0.008 - t * 1.7)
                    p.color = argb(cols[((x / s).toInt() + (y / s).toInt()) % 3], 0.25 + 0.65 * abs(v))
                    cv.drawCircle(x, y, (2 + 9 * abs(v)).toFloat() * u * sc, p); x += s }
                y += s }
        }
        21 -> { // 等高线地形
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f * u
            for (k in 0 until (16 * den).toInt().coerceAtLeast(6)) {
                val path = Path(); val baseY = h * k / 15f
                for (x in 0..w step 20) { val y = baseY + sin(x * 0.006 * sc + k * 0.9 + t * 0.5) * h * 0.035 +
                    sin(x * 0.017 + k * 2.0) * h * 0.014
                    if (x == 0) path.moveTo(0f, y.toFloat()) else path.lineTo(x.toFloat(), y.toFloat()) }
                p.color = argb(cols[k % 3], 0.55); cv.drawPath(path, p) }
            p.style = Paint.Style.FILL
        }
        22 -> { // 细胞拼贴
            for (i in 0 until (46 * den).toInt().coerceAtLeast(14)) { val r = Rng(fx.seed + i * 37)
                val x = (r.next() * w + sin(t * 0.4 + i) * 16 * u).toFloat()
                val y = (r.next() * h + cos(t * 0.33 + i * 1.4) * 16 * u).toFloat()
                val rad = (36 + r.next() * 90).toFloat() * u * sc
                p.color = argb(cols[i % 3], 0.30); cv.drawCircle(x, y, rad, p)
                p.style = Paint.Style.STROKE; p.color = argb(cols[i % 3], 0.75); p.strokeWidth = 2.4f * u
                cv.drawCircle(x, y, rad, p); p.style = Paint.Style.FILL }
        }
        23 -> { // 散景光斑
            for (i in 0 until (42 * den).toInt().coerceAtLeast(12)) { val r = Rng(fx.seed + i * 43)
                val x = (r.next() * w + sin(t * r.range(0.1, 0.4) + i) * 50 * u).toFloat()
                val y = (r.next() * h + cos(t * r.range(0.1, 0.35) + i) * 40 * u).toFloat()
                val rad = (18 + r.next() * 74).toFloat() * u * sc
                p.shader = RadialGradient(x, y, rad, intArrayOf(argb(cols[i % 3], 0.40), argb(cols[i % 3], 0.05), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.75f, 1f), Shader.TileMode.CLAMP)
                cv.drawCircle(x, y, rad, p); p.shader = null }
        }
        24 -> { // 镜头光晕
            val lx = cx + sin(t * 0.45).toFloat() * w * 0.28f
            val ly = cy + cos(t * 0.38).toFloat() * h * 0.22f
            p.shader = RadialGradient(lx, ly, min(w, h) * 0.34f * sc,
                intArrayOf(argb(Color.WHITE, 0.95), argb(main, 0.45), Color.TRANSPARENT),
                floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP)
            cv.drawCircle(lx, ly, min(w, h) * 0.34f * sc, p); p.shader = null
            p.style = Paint.Style.STROKE
            for (k in 1..5) { val f = k * 0.22f
                val gx = lx + (cx - lx) * f * 1.6f; val gy = ly + (cy - ly) * f * 1.6f
                p.color = argb(cols[k % 3], 0.5); p.strokeWidth = 2.4f * u
                cv.drawCircle(gx, gy, (14 + k * 17).toFloat() * u * sc, p) }
            p.style = Paint.Style.FILL
        }
        25 -> { // 放射光芒
            cv.save(); cv.translate(cx, cy); cv.rotate((t * 9).toFloat())
            val R = max(w, h) * 0.85f
            for (i in 0 until (24 * den).toInt().coerceAtLeast(8)) {
                val a0 = i * PI * 2 / 24; val a1 = a0 + PI / 24
                val path = Path(); path.moveTo(0f, 0f)
                path.lineTo((cos(a0) * R).toFloat(), (sin(a0) * R).toFloat())
                path.lineTo((cos(a1) * R).toFloat(), (sin(a1) * R).toFloat()); path.close()
                p.color = argb(cols[i % 3], if (i % 2 == 0) 0.42 else 0.14); cv.drawPath(path, p) }
            cv.restore()
        }
        26 -> { // 山峦视差
            for (k in 0 until 4) { val path = Path(); val baseY = h * (0.42f + 0.15f * k)
                path.moveTo(0f, h.toFloat())
                for (x in 0..w step 28) { val y = baseY - abs(sin(x * 0.004 * (k + 1) * sc + k * 2.4 + t * 0.12 * (k + 1))) * h * 0.20
                    path.lineTo(x.toFloat(), y.toFloat()) }
                path.lineTo(w.toFloat(), h.toFloat()); path.close()
                p.color = argb(cols[k % 3], 0.34 + k * 0.19); cv.drawPath(path, p) }
        }
        27 -> { // 城市夜窗
            val bw = 74f * u * sc; var x = 0f; var i = 0
            while (x < w) { val r = Rng(fx.seed + i * 53)
                val bh = h * (0.34 + r.next() * 0.5).toFloat()
                p.color = Color.argb(235, 16, 18, 34); cv.drawRect(x, h - bh, x + bw - 6 * u, h.toFloat(), p)
                var wy = h - bh + 16 * u
                while (wy < h - 18 * u) { var wx = x + 10 * u
                    while (wx < x + bw - 20 * u) { val wr = Rng(fx.seed + (wx * 7 + wy * 13).toInt())
                        val on = wr.next() > 0.42 && sin(t * 0.7 + wr.next() * 40) > -0.85
                        p.color = argb(if (wr.next() > 0.8) main else Color.rgb(255, 214, 130), if (on) 0.92 else 0.10)
                        cv.drawRect(wx, wy, wx + 11 * u, wy + 14 * u, p); wx += 20 * u }
                    wy += 26 * u }
                x += bw; i++ }
        }
        28 -> { // 烟花绽放
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            for (f in 0 until (5 * den).toInt().coerceAtLeast(2)) { val r = Rng(fx.seed + f * 61)
                val fx0 = w * (0.14 + 0.72 * r.next()); val fy0 = h * (0.16 + 0.42 * r.next())
                val ph = (t * 0.32 + r.next()) % 1.0
                val rad = ph * min(w, h) * 0.30 * sc
                for (i in 0 until 36) { val a = i * PI * 2 / 36
                    val x1 = fx0 + cos(a) * rad * 0.72; val y1 = fy0 + sin(a) * rad * 0.72 + ph * ph * 60 * u
                    val x2 = fx0 + cos(a) * rad; val y2 = fy0 + sin(a) * rad + ph * ph * 60 * u
                    p.color = argb(cols[(f + i) % 3], (1 - ph) * 0.95); p.strokeWidth = 3.2f * u
                    cv.drawLine(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), p) } }
            p.style = Paint.Style.FILL
        }
        29 -> { // 流星雨
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            for (i in 0 until (16 * den).toInt().coerceAtLeast(5)) { val r = Rng(fx.seed + i * 67)
                val ph = (t * r.range(0.24, 0.5) + r.next()) % 1.25 - 0.12
                val x = w * (0.15 + r.next() * 0.95) - ph * w * 0.55
                val y = h * r.next() * 0.5 + ph * h * 0.62
                val len = (70 + r.next() * 130) * u * sc
                p.shader = LinearGradient(x.toFloat(), y.toFloat(), (x + len * 0.72).toFloat(), (y - len * 0.7).toFloat(),
                    intArrayOf(argb(Color.WHITE, 0.95), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                p.strokeWidth = 3.4f * u
                cv.drawLine(x.toFloat(), y.toFloat(), (x + len * 0.72).toFloat(), (y - len * 0.7).toFloat(), p)
                p.shader = null }
            p.style = Paint.Style.FILL
        }
        30 -> { // 轨道行星
            p.style = Paint.Style.STROKE
            for (k in 0 until (6 * den).toInt().coerceAtLeast(3)) {
                val rad = min(w, h) * (0.12f + 0.075f * k) * sc
                p.color = argb(cols[k % 3], 0.4); p.strokeWidth = 1.8f * u
                cv.drawOval(RectF(cx - rad, cy - rad * 0.62f, cx + rad, cy + rad * 0.62f), p)
                val a = t * (0.9 - k * 0.1) + k * 1.9
                val px = cx + cos(a) * rad; val py = cy + sin(a) * rad * 0.62
                p.style = Paint.Style.FILL; p.color = cols[k % 3]
                cv.drawCircle(px.toFloat(), py.toFloat(), (7 + k * 2.4).toFloat() * u, p)
                p.style = Paint.Style.STROKE }
            p.style = Paint.Style.FILL; p.color = Color.rgb(255, 216, 130)
            cv.drawCircle(cx, cy, 20f * u * sc, p)
        }
        31 -> { // 双螺旋
            for (i in 0 until (64 * den).toInt().coerceAtLeast(20)) {
                val f = i / 63.0; val y = h * (0.06 + 0.88 * f)
                val ph = f * PI * 5 * sc + t * 1.7
                val x1 = cx + sin(ph) * w * 0.20; val x2 = cx - sin(ph) * w * 0.20
                p.color = argb(cols[i % 3], 0.35); p.strokeWidth = 2.2f * u; p.style = Paint.Style.STROKE
                cv.drawLine(x1.toFloat(), y.toFloat(), x2.toFloat(), y.toFloat(), p)
                p.style = Paint.Style.FILL
                p.color = main; cv.drawCircle(x1.toFloat(), y.toFloat(), 6.5f * u, p)
                p.color = second; cv.drawCircle(x2.toFloat(), y.toFloat(), 6.5f * u, p) }
        }
        32 -> { // 心电波形
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            for (k in 0 until (3 * den).toInt().coerceAtLeast(1)) {
                val path = Path(); val baseY = h * (0.32f + 0.18f * k)
                var x = 0f
                while (x <= w) { val ph = ((x / w) * 4 * sc + t * 0.85 + k * 0.33) % 1.0
                    val spike = when { ph < 0.42 -> 0.0; ph < 0.47 -> -0.25; ph < 0.52 -> 1.0; ph < 0.57 -> -0.45; ph < 0.66 -> 0.18; else -> 0.0 }
                    val y = baseY - spike * h * 0.13
                    if (x == 0f) path.moveTo(x, y.toFloat()) else path.lineTo(x, y.toFloat())
                    x += 7f * u }
                p.color = argb(cols[k % 3], 0.92); p.strokeWidth = 3.6f * u; cv.drawPath(path, p) }
            p.style = Paint.Style.FILL
        }
        33 -> { // 等距方块
            val s = 58f * u * sc; var row = 0; var y = 0f
            while (y < h + s) { var x = if (row % 2 == 0) 0f else s; var col = 0
                while (x < w + s * 2) { val lift = (0.5 + 0.5 * sin(t * 1.8 + (row + col) * 0.7)) * 14 * u
                    val top = Path(); top.moveTo(x, y - lift.toFloat() + s * 0.5f)
                    top.lineTo(x + s, y - lift.toFloat()); top.lineTo(x + s * 2, y - lift.toFloat() + s * 0.5f)
                    top.lineTo(x + s, y - lift.toFloat() + s); top.close()
                    p.color = argb(cols[(row + col) % 3], 0.78); cv.drawPath(top, p)
                    p.color = argb(cols[(row + col + 1) % 3], 0.5)
                    cv.drawRect(x, y - lift.toFloat() + s * 0.5f, x + s, y + s * 1.4f, p)
                    x += s * 2; col++ }
                y += s; row++ }
        }
        34 -> { // 花瓣万花筒
            cv.save(); cv.translate(cx, cy); cv.rotate((t * 11).toFloat())
            val petals = (12 * den).toInt().coerceAtLeast(6)
            for (i in 0 until petals) { cv.save(); cv.rotate(i * 360f / petals)
                val len = min(w, h) * 0.44f * sc
                val path = Path(); path.moveTo(0f, 0f)
                path.quadTo(len * 0.34f, -len * 0.20f, len, 0f)
                path.quadTo(len * 0.34f, len * 0.20f, 0f, 0f)
                p.color = argb(cols[i % 3], 0.52); cv.drawPath(path, p); cv.restore() }
            cv.restore()
        }
        35, 36, 47, 48, 49 -> { // 封面处理: 像素画/半调/抖动/色阶/亮点阵
            val colsN = when (fx.family) { 35 -> 34; 36 -> 46; 47 -> 64; 48 -> 30; else -> 52 }
            val n = (colsN * den).toInt().coerceIn(12, 90)
            val cw = w.toFloat() / n; val rows = max(1, (h / cw).toInt()); val ch = h.toFloat() / rows
            for (ry in 0 until rows) for (rx in 0 until n) {
                val src = coverPx(song, (rx + 0.5) / n, (ry + 0.5) / rows) ?: cols[(rx + ry) % 3]
                val lum = (Color.red(src) * 0.3 + Color.green(src) * 0.59 + Color.blue(src) * 0.11) / 255.0
                val wave = 0.60 + 0.40 * (0.5 + 0.5 * sin(t * 1.6 + (rx + ry) * 0.32))
                when (fx.family) {
                    35 -> { p.color = argb(hueShift(src, fx.hue, fx.light * 0.3f), wave)
                        val inset = 1f + (0.5f + 0.5f * sin(t * 1.6 + (rx + ry) * 0.32).toFloat()) * cw * 0.16f
                        cv.drawRect(rx * cw + inset, ry * ch + inset, (rx + 1) * cw - inset, (ry + 1) * ch - inset, p) }
                    36 -> { p.color = argb(hueShift(src, fx.hue, 0f), 0.92)
                        cv.drawCircle((rx + 0.5f) * cw, (ry + 0.5f) * ch, (cw * 0.52 * (0.25 + lum) * wave).toFloat(), p) }
                    47 -> { val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
                        val th = bayer[(ry % 4) * 4 + rx % 4] / 16.0
                        p.color = if (lum > th) argb(hueShift(src, fx.hue, 0.15f), wave) else argb(bg, 1.0)
                        cv.drawRect(rx * cw, ry * ch, (rx + 1) * cw, (ry + 1) * ch, p) }
                    48 -> { val band = (lum * 5).toInt().coerceIn(0, 4)
                        p.color = argb(hueShift(cols[band % 3], fx.hue, (band - 2) * 0.09f), wave)
                        cv.drawRect(rx * cw, ry * ch, (rx + 1) * cw + 1, (ry + 1) * ch + 1, p) }
                    else -> { if (lum > 0.34) { p.color = argb(hueShift(src, fx.hue, 0.2f), lum * wave)
                        cv.drawCircle((rx + 0.5f) * cw, (ry + 0.5f) * ch, (1.5 + lum * cw * 0.3).toFloat(), p) } }
                } }
        }
        37 -> { // 封面故障切片
            val cover = song.cover
            if (cover != null) { val bands = (22 * den).toInt().coerceAtLeast(8); val bh = h.toFloat() / bands
                for (i in 0 until bands) { val r = Rng(fx.seed + i * 71 + (t * 2.2).toInt() * 131)
                    val shift = if (r.next() > 0.72) r.range(-46.0, 46.0) * u * sc else sin(t * 3 + i) * 5 * u
                    val srcY = (cover.height * i / bands).coerceIn(0, cover.height - 2)
                    val srcH = max(1, cover.height / bands)
                    p.alpha = 120; p.colorFilter = PorterDuffColorFilter(main, PorterDuff.Mode.MULTIPLY)
                    cv.drawBitmap(cover, Rect(0, srcY, cover.width, srcY + srcH),
                        RectF(shift.toFloat() - 8 * u, i * bh, w + shift.toFloat(), (i + 1) * bh), p)
                    p.colorFilter = null; p.alpha = 235
                    cv.drawBitmap(cover, Rect(0, srcY, cover.width, srcY + srcH),
                        RectF(-shift.toFloat() * 0.6f, i * bh, w - shift.toFloat() * 0.6f, (i + 1) * bh), p)
                    p.alpha = 255 } }
            else drawParamFx(cv, w, h, song, time, fx.copy(family = 13), accent, u)
        }
        38 -> { // 封面扫描线
            song.cover?.let { p.alpha = 215
                cv.drawBitmap(it, null, RectF(-w * 0.06f, -h * 0.06f, w * 1.06f, h * 1.06f), p); p.alpha = 255 }
            p.color = argb(Color.BLACK, 0.34)
            var y = ((t * 46 * u) % (7 * u)).toFloat()
            while (y < h) { cv.drawRect(0f, y, w.toFloat(), y + 2.6f * u * sc, p); y += 7f * u }
            val bandY = ((t * 0.16) % 1.2 - 0.1).toFloat() * h
            p.shader = LinearGradient(0f, bandY, 0f, bandY + h * 0.16f,
                intArrayOf(Color.TRANSPARENT, argb(main, 0.30), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            cv.drawRect(0f, bandY, w.toFloat(), bandY + h * 0.16f, p); p.shader = null
        }
        39 -> { // 水墨团晕
            cv.drawColor(Color.rgb(244, 241, 234))
            for (i in 0 until (9 * den).toInt().coerceAtLeast(4)) { val r = Rng(fx.seed + i * 79)
                val x = (w * (0.12 + 0.76 * r.next()) + sin(t * 0.3 + i * 2.0) * 26 * u).toFloat()
                val y = (h * (0.12 + 0.76 * r.next()) + cos(t * 0.24 + i) * 22 * u).toFloat()
                val rad = (46 + r.next() * 130).toFloat() * u * sc
                p.shader = RadialGradient(x, y, rad,
                    intArrayOf(argb(hueShift(Color.rgb(34, 36, 48), fx.hue, 0f), 0.62), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP)
                cv.drawCircle(x, y, rad, p); p.shader = null }
        }
        40 -> { // 焦散光网
            p.style = Paint.Style.STROKE
            for (k in 0 until (18 * den).toInt().coerceAtLeast(7)) {
                val path = Path(); val baseY = h * k / 17f
                for (x in 0..w step 18) { val y = baseY + sin(x * 0.014 * sc + t * 1.9 + k * 1.3) * 13 * u +
                    sin(x * 0.032 - t * 1.2 + k) * 6 * u
                    if (x == 0) path.moveTo(0f, y.toFloat()) else path.lineTo(x.toFloat(), y.toFloat()) }
                p.color = argb(cols[k % 3], 0.5); p.strokeWidth = 2.2f * u; cv.drawPath(path, p) }
            p.style = Paint.Style.FILL
        }
        43 -> { // 玻璃竖条
            val cover = song.cover; val strips = (34 * den).toInt().coerceAtLeast(12)
            val sw = w.toFloat() / strips
            for (i in 0 until strips) {
                val off = (sin(i * 0.85 + t * 0.9) * 13 * u * sc).toFloat()
                if (cover != null) { val srcX = (cover.width * i / strips).coerceIn(0, cover.width - 2)
                    cv.drawBitmap(cover, Rect(srcX, 0, srcX + max(1, cover.width / strips), cover.height),
                        RectF(i * sw + off - 14 * u, 0f, (i + 1) * sw + off + 14 * u, h.toFloat()), p) }
                else { p.color = argb(cols[i % 3], 0.55); cv.drawRect(i * sw + off, 0f, (i + 1) * sw + off, h.toFloat(), p) }
                p.color = argb(Color.WHITE, if (i % 2 == 0) 0.13 else 0.04)
                cv.drawRect(i * sw, 0f, (i + 1) * sw, h.toFloat(), p) }
            cv.drawColor(argb(Color.rgb(8, 8, 16), 0.30))
        }
        44 -> { // 黑胶纹路
            val rad = min(w, h) * 0.46f * sc
            p.color = Color.rgb(14, 14, 18); cv.drawCircle(cx, cy, rad, p)
            p.style = Paint.Style.STROKE
            for (i in 1..26) { val rr = rad * i / 27f
                p.color = argb(cols[i % 3], 0.16 + 0.3 * abs(sin(i * 1.3 + t * 2.0)))
                p.strokeWidth = 2f * u; cv.drawCircle(cx, cy, rr, p) }
            p.style = Paint.Style.FILL; p.color = main; cv.drawCircle(cx, cy, rad * 0.30f, p)
            p.color = Color.WHITE; cv.drawCircle(cx, cy, 5f * u, p)
            val a = t * 1.9
            p.color = argb(Color.WHITE, 0.85)
            cv.drawCircle((cx + cos(a) * rad * 0.82).toFloat(), (cy + sin(a) * rad * 0.82).toFloat(), 6f * u, p)
        }
        45 -> { // 磁带双轮
            val cw2 = min(w, h) * 0.78f * sc; val ch2 = cw2 * 0.62f
            p.color = argb(main, 0.92)
            cv.drawRoundRect(RectF(cx - cw2 / 2, cy - ch2 / 2, cx + cw2 / 2, cy + ch2 / 2), 22f * u, 22f * u, p)
            p.color = Color.rgb(244, 240, 230)
            cv.drawRoundRect(RectF(cx - cw2 * 0.42f, cy - ch2 * 0.38f, cx + cw2 * 0.42f, cy + ch2 * 0.10f), 14f * u, 14f * u, p)
            for (s in intArrayOf(-1, 1)) { val rx = cx + s * cw2 * 0.24f; val ry = cy - ch2 * 0.14f
                p.color = Color.rgb(30, 30, 38); cv.drawCircle(rx, ry, ch2 * 0.17f, p)
                p.color = Color.WHITE
                for (k in 0 until 6) { val a = t * 2.4 * s + k * PI / 3
                    cv.drawCircle((rx + cos(a) * ch2 * 0.10).toFloat(), (ry + sin(a) * ch2 * 0.10).toFloat(), 5f * u, p) } }
            p.color = argb(Color.rgb(30, 30, 38), 0.9); p.strokeWidth = 5f * u; p.style = Paint.Style.STROKE
            cv.drawLine(cx - cw2 * 0.24f, cy + ch2 * 0.30f, cx + cw2 * 0.24f, cy + ch2 * 0.30f, p)
            p.style = Paint.Style.FILL
        }
        46 -> { // 电视雪花
            val cell = 7f * u * sc; val frame = (t * 14).toInt()
            var y = 0f; var ry = 0
            while (y < h) { var x = 0f; var rx = 0
                while (x < w) { val r = Rng(fx.seed + frame * 100003 + ry * 131 + rx * 17)
                    val v = r.next()
                    p.color = if (v > 0.93) argb(cols[rx % 3], 0.9)
                        else argb(Color.WHITE, v * 0.62 * den.coerceAtMost(1.5f) / 1.5)
                    cv.drawRect(x, y, x + cell, y + cell, p); x += cell; rx++ }
                y += cell; ry++ }
        }
        in 51..82 -> drawSimilarFx(cv, w, h, song, time, fx, accent, u, main, second, third)
        else -> drawParamFx(cv, w, h, song, time, fx.copy(family = 13), accent, u)
    }
    // 暗角收尾, 保证歌词可读
    p.shader = RadialGradient(cx, cy, max(w, h) * 0.74f,
        intArrayOf(Color.TRANSPARENT, argb(Color.BLACK, if (fx.light > 0.3f) 0.16 else 0.44)),
        null, Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
}
