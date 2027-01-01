package com.hands.db

import android.graphics.*
import android.os.Build
import kotlin.math.*

/**
 * 批次C 同类工具效果搬入 (family 51..66, 内置 id 235..298, 每 family 4 变体
 * 与 Effects200 同规则: ParamFx.builtin(id) 自动映射, hotupdate kind=param
 * params="family,seed,hue,density,speed,scale,light" 亦可下发)。
 *
 * 署名/许可证声明 (学逻辑、效果清单与参数思路, 全部自研 Canvas/AGSL 实现,
 * 未复制任何上游源码/素材/文案):
 *  - ClipWeaver (jschm42/clipweaver) — MIT License.
 *    借鉴: 音频反应 shader (level/bass/mids/treble/onset/beat 分频驱动)、
 *    visualizer 形态 (bars/mirrored bars/dots/line/area/ring + peak markers
 *    + bass grow + glow)、文字 rise/zoom/逐词动画思路。
 *  - Glitchframe (OlaProeis/Glitchframe) — MIT License.
 *    借鉴: effects timeline 后期效果清单 (screen shake / chromatic
 *    aberration / colour invert / scanline tear / block glitch / pixel
 *    smear / fade-to-black)、kinetic typography motion presets
 *    (pop-in overshoot / slide / flicker / scale-pulse / beat-shake,
 *    确定性无 RNG 状态)、背景 keyframe + Ken Burns 缓推思路。
 *  - Phrasync (jaydemks/phrasync) — Apache License 2.0 (保留 NOTICE 要求;
 *    本文件即随源码分发的署名声明, 再分发时须保留本段)。
 *    借鉴: FX lanes 节拍触发 (shake / pendulum / flash / zoom drop /
 *    light pulse)、天气氛围层 (rain/snow/fog/storm/leaves + lightning,
 *    intensity/wind/speed 控制)、Spiral Flight / Word Constellation、
 *    黑白/渐变/粒子/音频反应频谱叠层思路。
 *
 * 音频反应说明: ParamFx 绘制路径 (drawParamFx) 当前不带真实频段/beat
 * (Render.kt 不在本批次可改范围), 故 Canvas 版用 seed 派生 BPM 的确定性
 * 节拍脉冲 + 分频伪电平模拟, 预览/导出逐帧一致; ShaderBg AGSL 新
 * mode 6..9 则直接吃真实 u_levels/u_beat uniform (见 ShaderBg.kt)。
 * 闪光类效果 (62/60 雷电) 峰值 alpha 已封顶, 避免强闪烁。
 */

data class SimilarEntry(val family: Int, val name: String, val cat: String,
                        val source: String, val license: String, val desc: String) {
    /** 内置目录 id 起点 (4 变体: 原版/夜色/浅色/高饱和, 同 Effects200)。 */
    val builtinId: Int get() = 31 + family * 4
}

val SIMILAR_FX_CATALOG: List<SimilarEntry> = listOf(
    SimilarEntry(51, "环形频谱脉冲", "音频反应", "ClipWeaver", "MIT", "ring visualizer+peak markers+bass grow"),
    SimilarEntry(52, "镜像频谱柱", "音频反应", "ClipWeaver", "MIT", "mirrored bars LED blocks"),
    SimilarEntry(53, "波形面积海", "音频反应", "ClipWeaver", "MIT", "waveform line/area layers"),
    SimilarEntry(54, "分频呼吸光晕", "音频反应", "ClipWeaver", "MIT", "bass/mids/treble 分频驱动光晕与星尘"),
    SimilarEntry(55, "故障色差切片", "故障", "Glitchframe", "MIT", "block glitch+chromatic aberration+scanline tear"),
    SimilarEntry(56, "像素涂抹", "故障", "Glitchframe", "MIT", "pixel smear 横向拖影"),
    SimilarEntry(57, "反色闪烁带", "故障", "Glitchframe", "MIT", "colour invert bands+fade-to-black"),
    SimilarEntry(58, "动感大字 Kinetic", "动感字", "Glitchframe", "MIT", "pop-in/slide/flicker/scale-pulse/beat-shake"),
    SimilarEntry(59, "封面关键帧漂移", "封面处理", "Glitchframe", "MIT", "background keyframes+Ken Burns 缓推交叉淡化"),
    SimilarEntry(60, "暴雨雷电氛围", "天气氛围", "Phrasync", "Apache-2.0", "rain+fog+lightning atmosphere"),
    SimilarEntry(61, "落叶雾氛围", "天气氛围", "Phrasync", "Apache-2.0", "falling leaves+fog atmosphere"),
    SimilarEntry(62, "节拍闪光缩放", "节拍", "Phrasync", "Apache-2.0", "beat flash+zoom drop+light pulse"),
    SimilarEntry(63, "钟摆摇晃", "节拍", "Phrasync", "Apache-2.0", "pendulum motion+particles"),
    SimilarEntry(64, "螺旋飞行", "动感字", "Phrasync", "Apache-2.0", "Spiral Flight 螺旋粒子隧道"),
    SimilarEntry(65, "词语星座", "动感字", "Phrasync", "Apache-2.0", "Word Constellation 歌名字母星座"),
    SimilarEntry(66, "黑白渐变粒子谱", "音频反应", "Phrasync", "Apache-2.0", "black-and-white gradient+particles+spectrum"),
)

/** hotupdate effects 段 JSON 片段 (id 1201..1216, kind=param):
 *  不改 Render.kt 也能进素材库 — manifest 下发后 animLibraryAll 追加,
 *  drawBgEffectLayer 走 ParamFx.parse(params) -> drawParamFx(family 51..66)。 */
fun similarFxHotEffectsJson(): String = SIMILAR_FX_CATALOG.mapIndexed { i, e ->
    """{"id":${1201 + i},"name":"${e.name}","cat":"${e.cat}","kind":"param",""" +
    """"builtinId":${e.builtinId},"params":"${e.family},${4000 + e.family * 37},0,1,1,1,0",""" +
    """"desc":"${e.desc} (inspired by ${e.source}, ${e.license})","fitKinds":[0,1,2,3],""" +
    """"lightPref":0.4,"satPref":0.6,"complexity":0.45,"version":1}"""
}.joinToString(",\n", "[\n", "\n]")

// ---- 自包含小工具 (不依赖 Effects200 的 private 助手) ----
private class SimRng(var s: Int) {
    fun next(): Double { s = (s * 1103515245 + 12345) and 0x7fffffff; return s / 2147483647.0 }
    fun range(a: Double, b: Double) = a + next() * (b - a)
}
private fun simArgb(c: Int, a: Double) = Color.argb((a * 255).roundToInt().coerceIn(0, 255),
    Color.red(c), Color.green(c), Color.blue(c))
private fun simHash(n: Int): Double {
    var x = n * 1103515245 + 12345; x = x xor (x ushr 13); x *= 1274126177
    return ((x ushr 8) and 0xffff) / 65535.0
}

/** 确定性节拍: seed 派生 BPM 104..139, pulse 在拍点=1 指数衰减;
 *  bass/mid/treble 为分频伪电平 (ClipWeaver 分频驱动思路的 Canvas 模拟)。 */
private class SimBeat(seed: Int, t: Double) {
    val bpm = 104.0 + (seed % 36)
    val phase = (t * bpm / 60.0) % 1.0
    val beatIdx = floor(t * bpm / 60.0).toInt()
    val pulse = exp(-phase * 4.5)
    val bass = (0.35 + 0.65 * pulse).coerceIn(0.0, 1.0)
    val mid = (0.5 + 0.5 * sin(t * 2.3 + seed)).coerceIn(0.0, 1.0)
    val treble = (0.5 + 0.5 * sin(t * 7.1 + seed * 1.7) * sin(t * 3.3)).coerceIn(0.0, 1.0)
}

fun drawSimilarFx(cv: Canvas, w: Int, h: Int, song: Song, time: Double,
                  fx: ParamFx, accent: Int, u: Float,
                  main: Int, second: Int, third: Int) {
    val t = time * fx.speed
    val cols = intArrayOf(main, second, third, Color.WHITE)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val den = fx.density; val sc = fx.scale
    val cx = w / 2f; val cy = h / 2f
    val beat = SimBeat(fx.seed, t)
    when (fx.family) {
        51 -> { // 环形频谱脉冲: ring bars + peak markers + bass grow (ClipWeaver visualizer)
            val n = (72 * den).toInt().coerceIn(24, 144)
            val r0 = min(w, h) * (0.20f + 0.035f * beat.bass.toFloat()) * sc
            cv.save(); cv.translate(cx, cy); cv.rotate((t * 6).toFloat())
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            for (i in 0 until n) {
                val a = i * PI * 2 / n
                val v = 0.18 + 0.82 * abs(sin(t * 2.6 + i * 0.62) * sin(t * 1.1 + i * 0.23)) *
                    (0.55 + 0.45 * beat.bass)
                val r1 = r0 + min(w, h) * 0.24f * v.toFloat()
                p.color = simArgb(cols[i % 3], 0.92); p.strokeWidth = 4.4f * u
                cv.drawLine((cos(a) * r0).toFloat(), (sin(a) * r0).toFloat(),
                    (cos(a) * r1).toFloat(), (sin(a) * r1).toFloat(), p)
                val pk = r1 + (10 + 26 * simHash(i * 7 + beat.beatIdx)).toFloat() * u // peak marker
                p.color = simArgb(Color.WHITE, 0.85); p.strokeWidth = 3f * u
                cv.drawLine((cos(a) * pk).toFloat(), (sin(a) * pk).toFloat(),
                    (cos(a) * (pk + 7 * u)).toFloat(), (sin(a) * (pk + 7 * u)).toFloat(), p)
            }
            cv.restore(); p.style = Paint.Style.FILL
            p.shader = RadialGradient(cx, cy, r0, intArrayOf(
                simArgb(main, 0.30 + 0.35 * beat.pulse), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            cv.drawCircle(cx, cy, r0, p); p.shader = null
        }
        52 -> { // 镜像频谱柱: mirrored bars + LED blocks (ClipWeaver)
            val n = (40 * den).toInt().coerceIn(12, 80); val bw = w.toFloat() / n
            val blocks = 14
            for (i in 0 until n) {
                val v = 0.15 + 0.85 * abs(sin(t * 3.0 + i * 0.5) * cos(t * 0.9 + i * 0.19)) *
                    (0.5 + 0.5 * beat.bass)
                val lit = (v * blocks).toInt().coerceIn(1, blocks)
                for (b in 0 until lit) {
                    val bh = h * 0.028f * sc; val gap = h * 0.008f
                    val yTop = cy - (b + 1) * (bh + gap); val yBot = cy + b * (bh + gap)
                    p.color = simArgb(cols[(b * 3 / blocks) % 3], 0.55 + 0.45 * b / blocks)
                    cv.drawRoundRect(RectF(i * bw + bw * 0.16f, yTop, (i + 1) * bw - bw * 0.16f, yTop + bh), 3f * u, 3f * u, p)
                    cv.drawRoundRect(RectF(i * bw + bw * 0.16f, yBot, (i + 1) * bw - bw * 0.16f, yBot + bh), 3f * u, 3f * u, p)
                }
            }
            p.color = simArgb(Color.WHITE, 0.5 + 0.5 * beat.pulse)
            cv.drawRect(0f, cy - 1.5f * u, w.toFloat(), cy + 1.5f * u, p)
        }
        53 -> { // 波形面积海: waveform area layers (ClipWeaver)
            for (k in 0 until (5 * den).toInt().coerceIn(2, 8)) {
                val path = Path(); val baseY = h * (0.34f + 0.11f * k)
                val amp = h * 0.10f * sc * (0.5f + 0.7f * beat.mid.toFloat())
                path.moveTo(0f, h.toFloat())
                for (x in 0..w step 14) {
                    val y = baseY + sin(x * 0.006 * sc + t * (1.4 + k * 0.35) + k * 1.9) * amp *
                        (0.6 + 0.4 * sin(x * 0.0016 - t * 0.8))
                    path.lineTo(x.toFloat(), y.toFloat())
                }
                path.lineTo(w.toFloat(), h.toFloat()); path.close()
                p.shader = LinearGradient(0f, baseY - amp, 0f, h.toFloat(),
                    intArrayOf(simArgb(cols[k % 3], 0.55), simArgb(cols[k % 3], 0.05)),
                    null, Shader.TileMode.CLAMP)
                cv.drawPath(path, p); p.shader = null
            }
        }
        54 -> { // 分频呼吸光晕: bass 驱动主光晕/缩放, mid 驱动色环, treble 驱动星尘
            val r = min(w, h) * (0.30f + 0.13f * beat.bass.toFloat()) * sc
            p.shader = RadialGradient(cx, cy, r, intArrayOf(
                simArgb(Color.WHITE, 0.55 * beat.bass), simArgb(main, 0.65),
                simArgb(second, 0.25), Color.TRANSPARENT),
                floatArrayOf(0f, 0.35f, 0.7f, 1f), Shader.TileMode.CLAMP)
            cv.drawCircle(cx, cy, r, p); p.shader = null
            p.style = Paint.Style.STROKE
            for (k in 1..3) {
                p.color = simArgb(cols[k % 3], 0.25 + 0.45 * beat.mid); p.strokeWidth = 2.6f * u
                cv.drawCircle(cx, cy, r * (0.55f + 0.3f * k) * (1f + 0.05f * sin(t * 2 + k).toFloat()), p)
            }
            p.style = Paint.Style.FILL
            for (i in 0 until (90 * den).toInt()) { val r2 = SimRng(fx.seed + i * 31)
                val x = r2.next() * w; val y = r2.next() * h
                val tw = beat.treble * abs(sin(t * 3.2 + i * 2.4))
                p.color = simArgb(Color.WHITE, 0.12 + 0.8 * tw)
                cv.drawCircle(x.toFloat(), y.toFloat(), (1.2 + 2.4 * tw).toFloat() * u, p) }
        }
        55 -> { // 故障色差切片: block glitch + RGB split + scanline tear (Glitchframe)
            val cover = song.cover
            val frame = floor(t * 9).toInt()
            val burst = if (simHash(frame * 13 + fx.seed) > 0.55) 1.0 else 0.25 // 间歇爆发
            val bands = (18 * den).toInt().coerceIn(8, 36); val bh = h.toFloat() / bands
            for (i in 0 until bands) {
                val r = SimRng(fx.seed + i * 97 + frame * 131)
                val shift = if (r.next() > 0.62) r.range(-70.0, 70.0) * u * sc * burst
                            else sin(t * 4 + i * 1.7) * 4 * u
                val rgb = (10 * burst + 14 * beat.pulse).toFloat() * u // 色差量随节拍
                if (cover != null) {
                    val srcY = (cover.height * i / bands).coerceIn(0, cover.height - 2)
                    val srcH = max(1, cover.height / bands)
                    val src = Rect(0, srcY, cover.width, srcY + srcH)
                    p.alpha = 110; p.colorFilter = PorterDuffColorFilter(Color.rgb(255, 40, 70), PorterDuff.Mode.MULTIPLY)
                    cv.drawBitmap(cover, src, RectF(shift.toFloat() - rgb, i * bh, w + shift.toFloat() - rgb, (i + 1) * bh), p)
                    p.colorFilter = PorterDuffColorFilter(Color.rgb(40, 220, 255), PorterDuff.Mode.MULTIPLY)
                    cv.drawBitmap(cover, src, RectF(shift.toFloat() + rgb, i * bh, w + shift.toFloat() + rgb, (i + 1) * bh), p)
                    p.colorFilter = null; p.alpha = 225
                    cv.drawBitmap(cover, src, RectF(shift.toFloat(), i * bh, w + shift.toFloat(), (i + 1) * bh), p)
                    p.alpha = 255
                } else {
                    p.color = simArgb(cols[i % 3], 0.5)
                    cv.drawRect(shift.toFloat() - rgb, i * bh, w + shift.toFloat(), (i + 1) * bh - 2 * u, p)
                }
            }
            // scanline tear: 一条亮撕裂线横扫
            val tearY = ((t * 0.45) % 1.15 - 0.07).toFloat() * h
            p.color = simArgb(Color.WHITE, 0.35 * burst)
            cv.drawRect(0f, tearY, w.toFloat(), tearY + 3f * u, p)
            cv.drawColor(simArgb(Color.rgb(6, 6, 14), 0.28))
        }
        56 -> { // 像素涂抹: pixel smear 横向拖影 (Glitchframe)
            val cover = song.cover
            val rows = (42 * den).toInt().coerceIn(16, 80); val rh = h.toFloat() / rows
            val frame = floor(t * 6).toInt()
            for (i in 0 until rows) {
                val r = SimRng(fx.seed + i * 57 + frame * 71)
                val smear = (r.range(0.1, 0.85) * w * sc * (0.4 + 0.6 * beat.mid)).toFloat()
                val x0 = (r.next() * w * 0.5).toFloat()
                if (cover != null) {
                    val srcY = (cover.height * i / rows).coerceIn(0, cover.height - 2)
                    val srcX = (cover.width * (x0 / w)).toInt().coerceIn(0, cover.width - 2)
                    p.alpha = 200
                    cv.drawBitmap(cover, Rect(srcX, srcY, srcX + 2, srcY + max(1, cover.height / rows)),
                        RectF(x0, i * rh, x0 + smear, (i + 1) * rh - 1), p)
                    p.alpha = 255
                } else {
                    p.shader = LinearGradient(x0, 0f, x0 + smear, 0f,
                        intArrayOf(simArgb(cols[i % 3], 0.85), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                    cv.drawRect(x0, i * rh, x0 + smear, (i + 1) * rh - 1, p); p.shader = null
                }
            }
            cv.drawColor(simArgb(Color.rgb(6, 6, 14), 0.22))
        }
        57 -> { // 反色闪烁带: colour invert bands + fade-to-black 脉冲 (Glitchframe)
            val cover = song.cover
            if (cover != null) { p.alpha = 235
                cv.drawBitmap(cover, null, RectF(-w * 0.05f, -h * 0.05f, w * 1.05f, h * 1.05f), p); p.alpha = 255 }
            else for (k in 0 until 6) { p.color = simArgb(cols[k % 3], 0.5)
                cv.drawRect(0f, h * k / 6f, w.toFloat(), h * (k + 1) / 6f, p) }
            val bands = (7 * den).toInt().coerceIn(3, 14)
            for (i in 0 until bands) {
                val ph = (t * 0.35 + i.toDouble() / bands) % 1.0
                val y = (ph * 1.2 - 0.1).toFloat() * h; val bh = h * 0.09f * sc
                if (Build.VERSION.SDK_INT >= 29) {
                    p.blendMode = BlendMode.DIFFERENCE; p.color = Color.WHITE
                    cv.drawRect(0f, y, w.toFloat(), y + bh, p); p.blendMode = null
                } else { p.color = simArgb(Color.WHITE, 0.55); cv.drawRect(0f, y, w.toFloat(), y + bh, p) }
            }
            // fade-to-black: 每 4 拍短暂压暗 (alpha 封顶 0.45)
            if (beat.beatIdx % 4 == 3) cv.drawColor(simArgb(Color.BLACK, 0.45 * beat.pulse))
        }
        58 -> { // 动感大字 Kinetic Type (Glitchframe motion presets, 确定性)
            val words = (song.title + " " + song.artist).split(Regex("\\s+"))
                .filter { it.isNotBlank() }.ifEmpty { listOf("hANDs", "#dB", "MUSIC") }
            val slot = 2.0 // 每 2 拍换词
            val idx = floor(t * beat.bpm / 60.0 / slot).toInt()
            val local = ((t * beat.bpm / 60.0 / slot) % 1.0) // 0..1 词内进度
            fun drawWord(word: String, prog: Double, baseAlpha: Double) {
                val style = ((fx.seed + idx) % 3 + 3) % 3
                val intro = (prog / 0.22).coerceIn(0.0, 1.0)
                val outro = ((1.0 - prog) / 0.18).coerceIn(0.0, 1.0)
                var alpha = baseAlpha * min(intro * 1.6, outro).coerceIn(0.0, 1.0)
                var scale = 1.0; var dx = 0.0; var dy = 0.0
                when (style) {
                    0 -> scale = if (intro < 1.0) 0.2 + 0.95 * (1 - (1 - intro).pow(3)) // pop-in overshoot
                                 else 1.15 - 0.15 * ((prog - 0.22) / 0.2).coerceIn(0.0, 1.0)
                    1 -> { dy = (1 - intro) * 48 * u - (1 - outro) * 24 * u } // slide
                    else -> { // flicker + scale-pulse + beat-shake
                        alpha *= 0.55 + 0.45 * simHash(idx * 31 + floor(t * 24).toInt())
                        scale = 1.0 + 0.10 * beat.pulse
                        dx = (simHash(beat.beatIdx * 7) - 0.5) * 18 * u * beat.pulse
                        dy = (simHash(beat.beatIdx * 11) - 0.5) * 12 * u * beat.pulse
                    }
                }
                p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                p.textAlign = Paint.Align.CENTER
                var ts = min(w, h) * 0.20f * sc
                p.textSize = ts
                val tw = p.measureText(word)
                if (tw > w * 0.88f) { ts *= (w * 0.88f / tw); p.textSize = ts }
                cv.save(); cv.translate(cx + dx.toFloat(), cy + dy.toFloat())
                cv.scale(scale.toFloat(), scale.toFloat())
                p.color = simArgb(main, alpha * 0.55) // 色差影
                cv.drawText(word, 5f * u, ts * 0.36f + 4f * u, p)
                p.color = simArgb(Color.WHITE, alpha)
                cv.drawText(word, 0f, ts * 0.36f, p)
                cv.restore(); p.textAlign = Paint.Align.LEFT
            }
            // 上一词交叉淡出 (line cross-fade 思路)
            if (local < 0.18) drawWord(words[((idx - 1) % words.size + words.size) % words.size],
                0.85 + local, (1 - local / 0.18) * 0.7)
            drawWord(words[idx % words.size], local, 1.0)
            // 节拍点缀: 底部 beat dots
            for (k in 0 until 4) {
                p.color = simArgb(if (k == beat.beatIdx % 4) main else Color.WHITE,
                    if (k == beat.beatIdx % 4) 0.95 else 0.35)
                cv.drawCircle(cx + (k - 1.5f) * 34f * u, h * 0.86f,
                    (5 + if (k == beat.beatIdx % 4) 4 * beat.pulse else 0.0).toFloat() * u, p)
            }
        }
        59 -> { // 封面关键帧漂移: Ken Burns 缓推/平移 + 段落交叉淡化 (Glitchframe)
            val cover = song.cover
            val seg = 8.0 // 约 8 秒一槽 (background keyframes 节奏)
            val idx = floor(t / seg).toInt(); val local = (t % seg) / seg
            fun plate(slot: Int, prog: Double, alpha: Int) {
                val r = SimRng(fx.seed + slot * 101)
                val zoom = (1.08 + 0.22 * prog * sc).toFloat()
                val panX = ((r.next() - 0.5) * w * 0.10 * prog).toFloat()
                val panY = ((r.next() - 0.5) * h * 0.10 * prog).toFloat()
                val dw = w * zoom; val dh = h * zoom
                if (cover != null) { p.alpha = alpha
                    cv.drawBitmap(cover, null, RectF(cx - dw / 2 + panX, cy - dh / 2 + panY,
                        cx + dw / 2 + panX, cy + dh / 2 + panY), p); p.alpha = 255 }
                else { p.color = simArgb(cols[((slot % 3) + 3) % 3], alpha / 255.0 * 0.8)
                    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p) }
            }
            plate(idx, local, 255)
            if (local > 0.88) plate(idx + 1, 0.0, ((local - 0.88) / 0.12 * 255).toInt().coerceIn(0, 255))
            cv.drawColor(simArgb(Color.rgb(8, 8, 18), 0.34 + 0.10 * beat.pulse))
        }
        60 -> { // 暴雨雷电氛围: rain + fog + lightning (Phrasync atmosphere)
            p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
                intArrayOf(Color.rgb(16, 22, 38), Color.rgb(6, 8, 16)), null, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
            // 雷电: 确定性偶发, 峰值 alpha 封顶 0.38 (光敏友好)
            val flashFrame = floor(t * 2).toInt()
            if (simHash(flashFrame * 17 + fx.seed) > 0.86) {
                val fa = 0.38 * (1 - (t * 2 - flashFrame))
                cv.drawColor(simArgb(Color.rgb(200, 215, 255), fa))
                val r = SimRng(fx.seed + flashFrame * 43)
                var x = w * (0.2 + 0.6 * r.next()); var y = 0.0
                p.style = Paint.Style.STROKE; p.strokeWidth = 3f * u; p.strokeCap = Paint.Cap.ROUND
                p.color = simArgb(Color.WHITE, fa * 2.2)
                val path = Path(); path.moveTo(x.toFloat(), 0f)
                while (y < h * 0.55) { y += h * 0.07; x += r.range(-46.0, 46.0) * u
                    path.lineTo(x.toFloat(), y.toFloat()) }
                cv.drawPath(path, p); p.style = Paint.Style.FILL
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f * u // 雨丝 (wind 斜角)
            for (i in 0 until (260 * den).toInt()) { val r = SimRng(fx.seed + i * 13)
                val sp = r.range(0.8, 1.6)
                val x0 = r.next() * (w + 240) - 120
                val y = ((r.next() + t * sp * 0.62) % 1.15 - 0.07) * h
                val len = (30 + 46 * sp) * u * sc
                p.color = simArgb(Color.rgb(170, 195, 230), 0.30 + 0.42 * sp / 1.6)
                cv.drawLine(x0.toFloat(), y.toFloat(), (x0 - len * 0.34).toFloat(), (y + len).toFloat(), p) }
            p.style = Paint.Style.FILL
            for (k in 0 until 3) { // 雾层横移
                val fy = h * (0.55f + 0.16f * k) + sin(t * 0.4 + k * 2.0).toFloat() * 14 * u
                p.shader = LinearGradient(0f, fy - h * 0.10f, 0f, fy + h * 0.10f,
                    intArrayOf(Color.TRANSPARENT, simArgb(Color.rgb(190, 205, 230), 0.20), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP)
                cv.drawRect(0f, fy - h * 0.10f, w.toFloat(), fy + h * 0.10f, p); p.shader = null }
        }
        61 -> { // 落叶雾氛围: falling leaves + fog (Phrasync atmosphere)
            p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
                intArrayOf(simArgb(main, 0.55), Color.rgb(14, 12, 20)), null, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
            for (i in 0 until (70 * den).toInt()) { val r = SimRng(fx.seed + i * 29)
                val sp = r.range(0.20, 0.55)
                val y = ((r.next() + t * sp * 0.16) % 1.12 - 0.06) * h
                val x = r.next() * w + sin(t * r.range(0.7, 1.4) + i * 1.9) * 54 * u * sc // 风摆
                val s = (8 + r.next() * 13).toFloat() * u * sc
                cv.save(); cv.translate(x.toFloat(), y.toFloat())
                cv.rotate(((t * 70 + i * 53) % 360).toFloat())
                p.color = simArgb(cols[i % 3], 0.88)
                val path = Path(); path.moveTo(0f, -s)
                path.quadTo(s * 0.85f, -s * 0.2f, 0f, s)
                path.quadTo(-s * 0.85f, -s * 0.2f, 0f, -s); path.close()
                cv.drawPath(path, p)
                p.style = Paint.Style.STROKE; p.color = simArgb(Color.WHITE, 0.5); p.strokeWidth = 1.6f * u
                cv.drawLine(0f, -s, 0f, s, p); p.style = Paint.Style.FILL
                cv.restore() }
            for (k in 0 until 2) {
                val fy = h * (0.68f + 0.18f * k)
                p.shader = LinearGradient(0f, fy - h * 0.12f, 0f, fy + h * 0.12f,
                    intArrayOf(Color.TRANSPARENT, simArgb(Color.WHITE, 0.16), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP)
                cv.drawRect(0f, fy - h * 0.12f, w.toFloat(), fy + h * 0.12f, p); p.shader = null }
        }
        62 -> { // 节拍闪光缩放: flash + zoom drop + light pulse (Phrasync FX lanes)
            // zoom drop: 同心框随节拍相位向外扩张 (缩放感), flash 封顶 0.30
            val zoom = (0.55 + 0.75 * beat.phase).toFloat() * sc
            p.style = Paint.Style.STROKE
            for (k in 0 until (6 * den).toInt().coerceIn(3, 10)) {
                val f = zoom * (0.35f + 0.16f * k)
                p.color = simArgb(cols[k % 3], (1.0 - beat.phase) * 0.75)
                p.strokeWidth = (2 + 5 * beat.pulse).toFloat() * u
                cv.drawRoundRect(RectF(cx - w * 0.5f * f, cy - h * 0.5f * f,
                    cx + w * 0.5f * f, cy + h * 0.5f * f), 26f * u, 26f * u, p)
            }
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(cx, cy, min(w, h) * (0.22f + 0.30f * beat.pulse.toFloat()) * sc,
                intArrayOf(simArgb(Color.WHITE, 0.30 * beat.pulse), simArgb(main, 0.35 * beat.pulse),
                    Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
            // light pulse 横扫光带
            val sweepX = ((beat.phase * 1.3 - 0.15) * w).toFloat()
            p.shader = LinearGradient(sweepX - w * 0.12f, 0f, sweepX + w * 0.12f, 0f,
                intArrayOf(Color.TRANSPARENT, simArgb(second, 0.28 * beat.pulse), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
        }
        63 -> { // 钟摆摇晃: pendulum sway + particles (Phrasync)
            val ang = sin(t * beat.bpm / 60.0 * PI) * 0.42 // 每拍摆到一侧
            cv.save(); cv.translate(cx, -h * 0.12f); cv.rotate((ang * 57.3).toFloat())
            p.shader = LinearGradient(0f, 0f, 0f, h * 1.15f,
                intArrayOf(Color.TRANSPARENT, simArgb(main, 0.30), simArgb(second, 0.10)),
                null, Shader.TileMode.CLAMP)
            val path = Path(); path.moveTo(0f, 0f)
            path.lineTo(-w * 0.34f * sc, h * 1.15f); path.lineTo(w * 0.34f * sc, h * 1.15f); path.close()
            cv.drawPath(path, p); p.shader = null
            p.style = Paint.Style.STROKE; p.color = simArgb(Color.WHITE, 0.6); p.strokeWidth = 2.4f * u
            cv.drawLine(0f, 0f, 0f, h * 0.78f, p); p.style = Paint.Style.FILL
            val bobR = min(w, h) * 0.085f * sc * (1f + 0.18f * beat.pulse.toFloat())
            p.shader = RadialGradient(0f, h * 0.78f, bobR,
                intArrayOf(simArgb(Color.WHITE, 0.95), simArgb(main, 0.9), simArgb(second, 0.4)),
                null, Shader.TileMode.CLAMP)
            cv.drawCircle(0f, h * 0.78f, bobR, p); p.shader = null
            cv.restore()
            for (i in 0 until (60 * den).toInt()) { val r = SimRng(fx.seed + i * 41)
                val x = r.next() * w + sin(t * 0.9 + i) * 20 * u
                val y = r.next() * h + cos(t * 0.7 + i * 1.6) * 16 * u
                p.color = simArgb(cols[i % 3], 0.35 + 0.5 * abs(sin(t * 1.8 + i * 2.2)))
                cv.drawCircle(x.toFloat(), y.toFloat(), 2.4f * u, p) }
        }
        64 -> { // 螺旋飞行 Spiral Flight: 螺旋粒子隧道 + 中心词 (Phrasync)
            val n = (240 * den).toInt().coerceIn(60, 420)
            for (i in 0 until n) { val r = SimRng(fx.seed + i * 7)
                val ph = (r.next() + t * 0.16 * r.range(0.7, 1.4)) % 1.0
                val a = ph * PI * 5 * sc + r.next() * PI * 2 + t * 0.5
                val d = ph * ph * max(w, h) * 0.72
                val x = cx + cos(a) * d; val y = cy + sin(a) * d * 0.8
                p.color = simArgb(cols[i % 4], 0.15 + 0.85 * ph)
                cv.drawCircle(x.toFloat(), y.toFloat(), ((0.8 + ph * 4.2) * u).toFloat(), p) }
            val word = song.title.split(Regex("\\s+")).firstOrNull { it.isNotBlank() } ?: "hANDs"
            p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            p.textAlign = Paint.Align.CENTER
            var ts = min(w, h) * 0.13f * sc * (1f + 0.08f * beat.pulse.toFloat())
            p.textSize = ts
            val tw = p.measureText(word)
            if (tw > w * 0.8f) { ts *= w * 0.8f / tw; p.textSize = ts }
            p.color = simArgb(Color.WHITE, 0.92)
            cv.drawText(word, cx, cy + ts * 0.36f, p); p.textAlign = Paint.Align.LEFT
        }
        65 -> { // 词语星座 Word Constellation: 歌名字母为星点连线 (Phrasync)
            val text = (song.title.ifBlank { "hANDs dB" }).take(18)
            val pts = ArrayList<Pair<Float, Float>>()
            for (i in text.indices) { val r = SimRng(fx.seed + i * 67)
                val x = (w * (0.10 + 0.80 * r.next()) + sin(t * 0.5 + i * 1.8) * 18 * u).toFloat()
                val y = (h * (0.14 + 0.66 * r.next()) + cos(t * 0.42 + i * 2.3) * 15 * u).toFloat()
                pts.add(x to y) }
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.8f * u
            for (i in 0 until pts.size - 1) {
                p.color = simArgb(second, 0.30 + 0.45 * abs(sin(t * 1.4 + i)))
                cv.drawLine(pts[i].first, pts[i].second, pts[i + 1].first, pts[i + 1].second, p) }
            p.style = Paint.Style.FILL
            p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            p.textAlign = Paint.Align.CENTER; p.textSize = 30f * u * sc
            for (i in text.indices) {
                val tw2 = 0.5 + 0.5 * sin(t * 2.6 + i * 1.9)
                p.shader = RadialGradient(pts[i].first, pts[i].second, 26f * u,
                    intArrayOf(simArgb(main, 0.55 * tw2), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                cv.drawCircle(pts[i].first, pts[i].second, 26f * u, p); p.shader = null
                p.color = simArgb(Color.WHITE, 0.65 + 0.35 * tw2)
                cv.drawText(text[i].toString(), pts[i].first, pts[i].second + 10f * u, p) }
            p.textAlign = Paint.Align.LEFT
            for (i in 0 until (110 * den).toInt()) { val r = SimRng(fx.seed + i * 3)
                p.color = simArgb(Color.WHITE, 0.25 + 0.6 * abs(sin(t * 2.0 + i * 1.3)))
                cv.drawCircle((r.next() * w).toFloat(), (r.next() * h).toFloat(), 1.7f * u, p) }
        }
        66 -> { // 黑白渐变粒子谱: B&W gradient + particles + spectrum line (Phrasync)
            p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(Color.rgb(28, 28, 34), Color.rgb(8, 8, 12), Color.rgb(44, 44, 52)),
                null, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
            for (i in 0 until (130 * den).toInt()) { val r = SimRng(fx.seed + i * 23)
                val sp = r.range(0.15, 0.6)
                val y = (1.06 - ((r.next() + t * sp * 0.10) % 1.12)) * h
                val x = r.next() * w + sin(t + i * 1.4) * 22 * u
                val g = (150 + r.next() * 105).toInt()
                p.color = Color.argb((90 + 140 * abs(sin(t * 1.6 + i))).toInt().coerceIn(0, 255), g, g, g)
                cv.drawCircle(x.toFloat(), y.toFloat(), ((1.4 + r.next() * 3.4) * u * sc).toFloat(), p) }
            // 底部频谱线 (白线 + 主色填充)
            val path = Path(); path.moveTo(0f, h.toFloat())
            for (x in 0..w step 12) {
                val v = abs(sin(x * 0.011 * sc + t * 3.2) * sin(x * 0.004 - t * 1.7)) *
                    (0.45 + 0.55 * beat.bass)
                path.lineTo(x.toFloat(), (h * (0.94 - 0.30 * v)).toFloat())
            }
            path.lineTo(w.toFloat(), h.toFloat()); path.close()
            p.color = simArgb(main, 0.38); cv.drawPath(path, p)
            p.style = Paint.Style.STROKE; p.color = simArgb(Color.WHITE, 0.9); p.strokeWidth = 2.6f * u
            cv.drawPath(path, p); p.style = Paint.Style.FILL
        }
        else -> { // 未知 family 兜底: 分频光晕, 永不黑屏
            drawSimilarFx(cv, w, h, song, time, fx.copy(family = 54), accent, u, main, second, third)
        }
    }
}
