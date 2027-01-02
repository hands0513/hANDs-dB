package com.hands.db

import android.graphics.*
import android.os.Build
import kotlin.math.*

/**
 * 批次C/D 同类与跨界模板改造 (family 51..82, 内置 id 235..362, 每 family 4 变体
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
 *
 * 批次D (family 67..82, 2027-01-02 跨界模板改造, 不限音乐类):
 *  - IniMotion Lyrics (abdullohazis/inimotion-lyrics) — MIT. 学 Found
 *    Lyrics 逻辑: 歌词在报纸/剧本/LED/笔记本/聊天/代码/小票/搜索页等
 *    真实文本环境里被找到、打字、高亮; 明暗编辑节奏。本文件自研排版,
 *    未复制其世界素材/文案/代码。
 *  - vibe-mv-studio (kkkhs) — MIT. 学像素/黑色漫画/手绘赛璐璐三种
 *    画面语言与一景一句节奏; 角色/场景全部程序化自研。
 *  - Fosfora (kevinraymond/fosfora) — 开源 VJ 引擎, 仅学效果分类思路
 *    (Prism/Tunnel/Cymatics 驻波), 未用其 WGSL/预设。
 *  - karaoke-ass (yuna0x0) — 学双行交替、提前淡入、扫光填充逻辑。
 *  - Versecraft (yigiterenyilmaz) — 学重音词放大强调逻辑 (长/响/拍点/
 *    句尾词加权), 此处以确定性节拍近似, 未用其模板。
 *  - Butterchurn/MilkDrop (jberg/butterchurn) — MIT (引擎). 学反馈
 *    拖尾/预设混合逻辑; 社区预设归原作者, 未打包任何预设。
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
    SimilarEntry(67, "报纸头版", "编辑排版", "IniMotion Lyrics", "MIT", "found lyrics in aged broadsheet, headline highlight"),
    SimilarEntry(68, "剧本页", "编辑排版", "IniMotion Lyrics", "MIT", "screenplay page, dialogue cue highlight"),
    SimilarEntry(69, "LED广告牌", "场景", "IniMotion Lyrics", "MIT", "urban LED billboard dot-matrix marquee"),
    SimilarEntry(70, "手写笔记本", "编辑排版", "IniMotion Lyrics", "MIT", "ruled notebook handwriting lines"),
    SimilarEntry(71, "聊天记录", "场景", "IniMotion Lyrics", "MIT", "chat bubbles typing indicator"),
    SimilarEntry(72, "代码编辑器", "场景", "IniMotion Lyrics", "MIT", "code editor ghost text cursor"),
    SimilarEntry(73, "热敏小票", "编辑排版", "IniMotion Lyrics", "MIT", "thermal receipt print-out"),
    SimilarEntry(74, "搜索骨架屏", "场景", "IniMotion Lyrics", "MIT", "search skeleton shimmer results"),
    SimilarEntry(75, "像素舞台", "场景", "vibe-mv-studio", "MIT", "pixel art stage one line per scene"),
    SimilarEntry(76, "黑色漫画格", "场景", "vibe-mv-studio", "MIT", "noir comic panels halftone"),
    SimilarEntry(77, "赛璐璐天空", "场景", "vibe-mv-studio", "MIT", "hand-drawn cel sky clouds"),
    SimilarEntry(78, "棱镜隧道", "音频反应", "Fosfora", "open-source", "prism tunnel rings beat zoom"),
    SimilarEntry(79, "驻波声纹", "音频反应", "Fosfora", "open-source", "cymatics chladni nodal particles"),
    SimilarEntry(80, "双行扫光", "动感字", "karaoke-ass", "open-source", "two-row karaoke sweep alternate rows"),
    SimilarEntry(81, "重音大字", "动感字", "Versecraft", "open-source", "stressed word emphasis scaling"),
    SimilarEntry(82, "反馈拖尾", "音频反应", "Butterchurn/MilkDrop", "MIT", "feedback trail preset blend logic"),
)

/** hotupdate effects 段 JSON 片段 (id 1201..1232, kind=param):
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

        67 -> { // 报纸头版: 暖纸+栏线+大标题高亮扫过 (Found Lyrics)
            cv.drawColor(Color.rgb(232,223,206))
            p.color=simArgb(Color.rgb(40,36,30),0.9); cv.drawRect(0f,h*0.10f,w.toFloat(),h*0.105f,p)
            cv.drawRect(0f,h*0.16f,w.toFloat(),h*0.165f,p)
            p.typeface=Typeface.create(Typeface.SERIF,Typeface.BOLD); p.textAlign=Paint.Align.CENTER
            p.color=Color.rgb(30,28,24); p.textSize=min(w,h)*0.11f*sc
            cv.drawText(song.title.ifBlank{"hANDs#dB"},cx,h*0.145f,p)
            p.textSize=20f*u; p.typeface=Typeface.SERIF
            cv.drawText(song.artist.ifBlank{"DAILY MUSIC"},cx,h*0.20f,p); p.textAlign=Paint.Align.LEFT
            val colsN=3; val colW=w*0.28f
            for(c in 0 until colsN){ val x=w*0.06f+c*(colW+w*0.04f)
                if(c>0){p.color=simArgb(Color.rgb(90,80,65),0.5);cv.drawRect(x-w*0.02f,h*0.24f,x-w*0.02f+2*u,h*0.92f,p)}
                for(r in 0 until 22){ val rr=SimRng(fx.seed+c*100+r*7)
                    val ww=colW*(0.55+0.45*rr.next()).toFloat()
                    val hot=(r==((t*1.2).toInt()%22)&&c==1)
                    p.color=if(hot) simArgb(main,0.85) else simArgb(Color.rgb(70,62,50),0.55)
                    cv.drawRect(x,h*0.26f+r*h*0.029f,x+ww,h*0.26f+r*h*0.029f+7*u*sc,p)}}
            val sx=((t*0.18)%1.3-0.15).toFloat()*w
            p.shader=LinearGradient(sx-w*0.12f,0f,sx+w*0.12f,0f,intArrayOf(Color.TRANSPARENT,simArgb(Color.WHITE,0.35),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
            cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p);p.shader=null
        }
        68 -> { // 剧本页: 等宽居中对白+场景标头
            cv.drawColor(Color.rgb(246,244,238))
            p.typeface=Typeface.MONOSPACE; p.color=Color.rgb(35,35,38)
            p.textSize=24f*u*sc; cv.drawText("INT. MUSIC - NIGHT",w*0.14f,h*0.18f,p)
            p.textAlign=Paint.Align.CENTER
            val lines=listOf(song.artist.ifBlank{"SINGER"},song.title.ifBlank{"hANDs#dB"},"♪  ♪  ♪")
            for(i in lines.indices){ val hot=i==(floor(t/2.0).toInt()%3)
                p.typeface=Typeface.create(Typeface.MONOSPACE,if(hot)Typeface.BOLD else Typeface.NORMAL)
                p.textSize=(if(hot)40f else 28f)*u*sc; p.color=if(hot)main else Color.rgb(60,60,66)
                cv.drawText(lines[i],cx,h*(0.38f+0.16f*i),p)}
            p.textAlign=Paint.Align.LEFT; p.typeface=Typeface.MONOSPACE; p.textSize=20f*u
            p.color=simArgb(Color.rgb(90,90,96),0.8)
            for(r in 0 until 6) cv.drawText("        . . . . . . . .",w*0.14f,h*(0.78f+0.035f*r),p)
            p.color=simArgb(main,0.9); val cy2=h*(0.36f+0.16f*(floor(t/2.0).toInt()%3))
            cv.drawRect(w*0.10f,cy2-34*u,w*0.10f+5*u,cy2+10*u,p)
        }
        69 -> { // LED广告牌: 点阵屏+跑马灯
            cv.drawColor(Color.rgb(5,6,12))
            val step=16f*u*sc; var yy=step/2
            while(yy<h){ var xx=step/2; while(xx<w){
                val v=abs(sin(xx*0.01+t*3)*sin(yy*0.013-t*2))*(0.4+0.6*beat.bass)
                p.color=simArgb(cols[((xx/step).toInt()+(yy/step).toInt())%3],0.10+0.75*v)
                cv.drawCircle(xx,yy,step*0.30f,p); xx+=step}; yy+=step}
            p.typeface=Typeface.create(Typeface.DEFAULT,Typeface.BOLD); p.textSize=min(w,h)*0.16f*sc
            val txt=(song.title.ifBlank{"hANDs#dB"})+"  ♪  "+song.artist
            val tw=p.measureText(txt); val off=((t*140*u)%(tw+w*0.4f)).toFloat()
            p.color=simArgb(Color.BLACK,0.55); cv.drawRect(0f,cy-p.textSize*0.75f,w.toFloat(),cy+p.textSize*0.55f,p)
            p.color=Color.WHITE; cv.drawText(txt,w-off,cy+p.textSize*0.36f,p)
            p.color=simArgb(main,0.95); cv.drawRect(0f,cy+p.textSize*0.55f,w.toFloat(),cy+p.textSize*0.55f+5*u,p)
        }
        70 -> { // 手写笔记本: 横线+红边线+手写感歌名逐字
            cv.drawColor(Color.rgb(250,247,238))
            p.color=simArgb(Color.rgb(150,180,220),0.8)
            var y=h*0.14f; while(y<h*0.95f){cv.drawRect(0f,y,w.toFloat(),y+2*u,p);y+=h*0.075f}
            p.color=simArgb(Color.rgb(230,120,130),0.9); cv.drawRect(w*0.12f,0f,w*0.12f+3*u,h.toFloat(),p)
            p.typeface=Typeface.create(Typeface.SERIF,Typeface.ITALIC); p.color=Color.rgb(45,50,80)
            p.textSize=min(w,h)*0.10f*sc
            val txt=song.title.ifBlank{"hANDs#dB"}
            val n=((t*3).toInt()%(txt.length+8)).coerceAtMost(txt.length)
            cv.save();cv.translate(w*0.16f,h*0.42f);cv.rotate(-2f)
            cv.drawText(txt.take(n),0f,0f,p)
            if(floor(t*2).toInt()%2==0){val tw=p.measureText(txt.take(n));p.color=main;cv.drawRect(tw+6*u,-p.textSize*0.8f,tw+10*u,8*u,p)}
            cv.restore()
            p.textSize=30f*u; p.color=simArgb(Color.rgb(90,95,130),0.9)
            cv.drawText(song.artist,w*0.16f,h*0.58f,p)
            for(i in 0 until 24){val rr=SimRng(fx.seed+i*19);p.color=simArgb(main,0.5)
                cv.drawCircle((w*0.16f+rr.next()*w*0.7f).toFloat(),(h*0.66f+rr.next()*h*0.24f).toFloat(),3*u,p)}
        }
        71 -> { // 聊天气泡: 左右交替+打字三点
            cv.drawColor(Color.rgb(11,20,26))
            val msgs=listOf(song.title.ifBlank{"hANDs#dB"},"♪♪♪",song.artist.ifBlank{"singer"},"▶ 0:00")
            for(i in msgs.indices){ val right=i%2==1
                val bw=w*0.46f; val bh=h*0.13f
                val x=if(right)w*0.48f else w*0.06f
                val yy=h*0.14f+i*h*0.19f+sin(t*1.5+i*1.7).toFloat()*6*u
                val show=((t*0.7-i*0.5)%4.0+4.0)%4.0
                val a=(show/0.4).coerceIn(0.0,1.0)
                p.color=simArgb(if(right)main else Color.rgb(32,44,52),a)
                cv.drawRoundRect(RectF(x,yy,x+bw,yy+bh),22*u,22*u,p)
                p.typeface=Typeface.DEFAULT; p.textSize=30f*u*sc; p.color=simArgb(Color.WHITE,a)
                cv.drawText(msgs[i].take(18),x+26*u,yy+bh*0.62f,p)}
            for(k in 0 until 3){p.color=simArgb(Color.WHITE,0.4+0.6*abs(sin(t*4-k)))
                cv.drawCircle(w*0.10f+k*26*u,h*0.92f,7*u,p)}
        }
        72 -> { // 代码编辑器: 行号+语法色+幽灵补全
            cv.drawColor(Color.rgb(13,17,23))
            p.color=Color.rgb(22,27,34); cv.drawRect(0f,0f,w.toFloat(),h*0.09f,p)
            for(k in 0 until 3){p.color=cols[k%3];cv.drawCircle(w*0.04f+k*34*u,h*0.045f,9*u,p)}
            p.typeface=Typeface.MONOSPACE; p.textSize=25f*u*sc
            val code=listOf("const song = play()","lyrics.sync(beat)","cover.color -> theme","spectrum.real = true","export(\"2K60\")",song.title.ifBlank{"hANDs#dB"})
            for(i in code.indices){ val yy=h*0.20f+i*h*0.115f
                p.color=simArgb(Color.WHITE,0.35); cv.drawText("${i+1}",w*0.05f,yy,p)
                p.color=cols[i%3]; cv.drawText(code[i].take(30),w*0.13f,yy,p)
                if(i==(floor(t).toInt()%code.size)){p.color=simArgb(Color.WHITE,0.45)
                    cv.drawText("  // ♪",w*0.13f+p.measureText(code[i].take(30)),yy,p)}}
            if(floor(t*2).toInt()%2==0){p.color=main;cv.drawRect(w*0.13f,h*0.86f,w*0.13f+14*u,h*0.86f+30*u,p)}
        }
        73 -> { // 热敏小票: 白票居中打印+锯齿边+条码
            cv.drawColor(Color.rgb(24,24,30))
            val tw2=w*0.52f; val x0=cx-tw2/2
            val prog=((t*0.12)%1.25).coerceAtMost(1.0)
            val ph=(h*0.92f*prog).toFloat()
            p.color=Color.rgb(248,246,240); cv.drawRect(x0,h*0.04f,x0+tw2,h*0.04f+ph,p)
            p.typeface=Typeface.MONOSPACE; p.textAlign=Paint.Align.CENTER; p.color=Color.rgb(40,40,44)
            p.textSize=30f*u*sc; if(ph>h*0.16f)cv.drawText(song.title.ifBlank{"hANDs#dB"}.take(20),cx,h*0.16f,p)
            p.textSize=22f*u; if(ph>h*0.24f)cv.drawText(song.artist,cx,h*0.24f,p)
            p.textAlign=Paint.Align.LEFT
            for(r in 0 until 9){val yy=h*0.32f+r*h*0.055f; if(yy>h*0.04f+ph-20*u)break
                p.color=simArgb(Color.rgb(80,80,86),0.8); cv.drawText("♪ - - - - - - -",x0+30*u,yy,p)
                p.color=main; cv.drawCircle(x0+tw2-44*u,yy-8*u,6*u,p)}
            var bx=x0+40*u; val by=h*0.04f+ph-64*u
            if(ph>h*0.5f)while(bx<x0+tw2-40*u){val bw2=(2+simHash(bx.toInt())*7).toFloat()*u
                p.color=Color.rgb(30,30,34);cv.drawRect(bx,by,bx+bw2,by+44*u,p);bx+=bw2+4*u}
        }
        74 -> { // 搜索骨架屏: 搜索框+结果行 shimmer
            cv.drawColor(Color.rgb(248,249,251))
            p.color=Color.WHITE; cv.drawRoundRect(RectF(w*0.08f,h*0.08f,w*0.92f,h*0.20f),28*u,28*u,p)
            p.style=Paint.Style.STROKE;p.color=simArgb(Color.rgb(160,168,180),0.8);p.strokeWidth=2*u
            cv.drawRoundRect(RectF(w*0.08f,h*0.08f,w*0.92f,h*0.20f),28*u,28*u,p);p.style=Paint.Style.FILL
            p.typeface=Typeface.DEFAULT; p.textSize=30f*u*sc; p.color=Color.rgb(50,55,65)
            cv.drawText("⌕  "+song.title.ifBlank{"hANDs#dB"}.take(24),w*0.12f,h*0.165f,p)
            for(r in 0 until 5){val yy=h*0.27f+r*h*0.14f
                p.color=simArgb(main,0.85); cv.drawRoundRect(RectF(w*0.08f,yy,w*0.20f,yy+h*0.10f),14*u,14*u,p)
                for(k in 0 until 2){val ww=w*(if(k==0)0.52f else 0.36f)
                    val sh=0.5+0.5*sin(t*3-r*0.9-k)
                    p.color=simArgb(Color.rgb(205,212,222),0.55+0.45*sh)
                    cv.drawRoundRect(RectF(w*0.24f,yy+k*h*0.05f,w*0.24f+ww,yy+k*h*0.05f+h*0.032f),10*u,10*u,p)}}
        }
        75 -> { // 像素舞台: 像素山/星/地面+节拍跳跃方块
            cv.drawColor(Color.rgb(18,16,42))
            val px=18f*u*sc
            for(i in 0 until 90){val rr=SimRng(fx.seed+i*11);p.color=simArgb(Color.WHITE,0.4+0.6*abs(sin(t*2+i)))
                cv.drawRect((rr.next()*w).toFloat(),(rr.next()*h*0.5f).toFloat(),px*0.35f,px*0.35f,p)}
            for(x in 0 until (w/px).toInt()){val mh=(sin(x*0.35+t*0.4)*3+5).toInt()
                for(k in 0 until mh){p.color=simArgb(cols[(x+k)%3],0.75)
                    cv.drawRect(x*px,h*0.78f-k*px,(x+1)*px-2,h*0.78f-(k-1)*px-2,p)}}
            p.color=Color.rgb(28,24,58); cv.drawRect(0f,h*0.78f,w.toFloat(),h.toFloat(),p)
            val jump=abs(sin(t*beat.bpm/60*PI)).toFloat()*h*0.16f
            p.color=main; cv.drawRect(cx-px*1.5f,h*0.78f-px*3-jump,cx+px*1.5f,h*0.78f-jump,p)
            p.color=Color.WHITE; cv.drawRect(cx-px*0.8f,h*0.78f-px*2.2f-jump,cx-px*0.2f,h*0.78f-px*1.6f-jump,p)
            cv.drawRect(cx+px*0.3f,h*0.78f-px*2.2f-jump,cx+px*0.9f,h*0.78f-px*1.6f-jump,p)
        }
        76 -> { // 黑色漫画格: 分格+半调+斜切高光
            cv.drawColor(Color.rgb(12,12,16))
            val panels=listOf(RectF(w*0.04f,h*0.06f,w*0.58f,h*0.56f),RectF(w*0.62f,h*0.06f,w*0.96f,h*0.38f),
                RectF(w*0.62f,h*0.42f,w*0.96f,h*0.94f),RectF(w*0.04f,h*0.60f,w*0.58f,h*0.94f))
            for(i in panels.indices){val r=panels[i]
                p.shader=LinearGradient(r.left,r.top,r.right,r.bottom,intArrayOf(simArgb(cols[i%3],0.75),Color.rgb(16,16,24)),null,Shader.TileMode.CLAMP)
                cv.drawRect(r,p);p.shader=null
                p.style=Paint.Style.STROKE;p.color=Color.WHITE;p.strokeWidth=4*u;cv.drawRect(r,p);p.style=Paint.Style.FILL
                var yy=r.top+14*u; while(yy<r.bottom-10*u){var xx=r.left+14*u
                    while(xx<r.right-10*u){p.color=simArgb(Color.WHITE,0.16);cv.drawCircle(xx,yy,3.2f*u,p);xx+=18*u};yy+=18*u}}
            p.typeface=Typeface.create(Typeface.DEFAULT,Typeface.BOLD);p.textSize=min(w,h)*0.09f*sc
            p.color=Color.WHITE; cv.save();cv.translate(w*0.08f,h*0.52f);cv.rotate(-4f)
            cv.drawText(song.title.ifBlank{"NOIR"}.take(16),0f,0f,p);cv.restore()
            val sx=((t*0.22)%1.4-0.2).toFloat()*w
            p.shader=LinearGradient(sx-w*0.08f,0f,sx+w*0.08f,0f,intArrayOf(Color.TRANSPARENT,simArgb(Color.WHITE,0.22),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
            cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p);p.shader=null
        }
        77 -> { // 赛璐璐天空: 平涂渐变+硬边云+远山
            p.shader=LinearGradient(0f,0f,0f,h.toFloat(),intArrayOf(Color.rgb(120,190,235),Color.rgb(220,240,250),Color.rgb(255,225,190)),null,Shader.TileMode.CLAMP)
            cv.drawRect(0f,0f,w.toFloat(),h.toFloat(),p);p.shader=null
            p.color=simArgb(Color.WHITE,0.95)
            for(i in 0 until 7){val rr=SimRng(fx.seed+i*23)
                val x=((rr.next()*1.3+t*0.018*(1+i%3))%1.3-0.15).toFloat()*w
                val y=(h*(0.10f+0.11f*(i%4))).toFloat(); val s=(46+rr.next()*70).toFloat()*u*sc
                cv.drawCircle(x,y,s*0.45f,p);cv.drawCircle(x+s*0.5f,y+s*0.08f,s*0.36f,p);cv.drawCircle(x-s*0.5f,y+s*0.1f,s*0.34f,p)
                cv.drawRect(x-s*0.8f,y,x+s*0.85f,y+s*0.34f,p)}
            val path=Path();path.moveTo(0f,h.toFloat())
            for(x in 0..w step 24)path.lineTo(x.toFloat(),(h*0.82f-sin(x*0.004+t*0.2)*h*0.05f).toFloat())
            path.lineTo(w.toFloat(),h.toFloat());path.close();p.color=simArgb(main,0.75);cv.drawPath(path,p)
            p.color=simArgb(Color.WHITE,0.9);cv.drawCircle(w*0.82f,h*0.18f,min(w,h)*0.07f*(1+0.08f*beat.pulse.toFloat()),p)
        }
        78 -> { // 棱镜隧道: 多边形环向外扩张+色散边
            cv.drawColor(Color.rgb(7,7,14))
            val sides=6
            for(k in 0 until 14){val ph=((k/14.0+t*0.14)%1.0)
                val rad=(ph*ph*max(w,h)*0.72).toFloat()*sc
                val path=Path()
                for(si in 0..sides){val a=si*PI*2/sides+t*0.25
                    val x=cx+cos(a)*rad;val y=cy+sin(a)*rad*0.82
                    if(si==0)path.moveTo(x.toFloat(),y.toFloat()) else path.lineTo(x.toFloat(),y.toFloat())}
                p.style=Paint.Style.STROKE;p.strokeWidth=(2+7*ph).toFloat()*u
                p.color=simArgb(cols[k%3],0.15+0.85*ph);cv.drawPath(path,p)
                p.color=simArgb(Color.WHITE,0.25*ph);p.strokeWidth=1.6f*u;cv.drawPath(path,p)}
            p.style=Paint.Style.FILL
            p.shader=RadialGradient(cx,cy,min(w,h)*0.20f,intArrayOf(simArgb(Color.WHITE,0.5*beat.pulse),Color.TRANSPARENT),null,Shader.TileMode.CLAMP)
            cv.drawCircle(cx,cy,min(w,h)*0.20f,p);p.shader=null
        }
        79 -> { // 驻波声纹: Chladni 节线粒子 (纯函数近似, 无状态模拟)
            cv.drawColor(Color.rgb(10,10,16))
            val m=3.0+floor(t/4.0)%3; val n=2.0+floor(t/6.0)%4
            for(i in 0 until (900*den).toInt().coerceIn(200,1600)){val rr=SimRng(fx.seed+i*7)
                val x=rr.next();val y=rr.next()
                val v=cos(m*PI*x)*cos(n*PI*y)-cos(n*PI*x)*cos(m*PI*y)
                if(abs(v)<0.16){p.color=simArgb(cols[i%3],0.35+0.65*(1-abs(v)/0.16)*(0.6+0.4*beat.bass))
                    cv.drawCircle((x*w).toFloat(),(y*h).toFloat(),(1.6+2.2*beat.pulse).toFloat()*u,p)}}
            p.style=Paint.Style.STROKE;p.color=simArgb(Color.WHITE,0.35);p.strokeWidth=2*u
            cv.drawRect(w*0.06f,h*0.08f,w*0.94f,h*0.92f,p);p.style=Paint.Style.FILL
        }
        80 -> { // 双行扫光: 上下行交替, 扫光填充+提前淡入
            cv.drawColor(Color.rgb(14,14,20))
            val rows=listOf(song.title.ifBlank{"hANDs#dB"},song.artist.ifBlank{"♪ ♪ ♪"})
            for(r in 0 until 2){val yy=h*(0.40f+0.24f*r)
                val active=(floor(t/2.4).toInt()%2)==r
                val prog=if(active)((t%2.4)/2.4) else 0.0
                p.typeface=Typeface.create(Typeface.DEFAULT,Typeface.BOLD)
                p.textSize=min(w,h)*0.11f*sc; p.textAlign=Paint.Align.CENTER
                val txt=rows[r].take(22); val tw=p.measureText(txt)
                p.color=simArgb(Color.WHITE,if(active)0.95 else 0.38); cv.drawText(txt,cx,yy,p)
                if(active){cv.save();cv.clipRect(cx-tw/2,yy-p.textSize,cx-tw/2+(tw*prog).toFloat(),yy+14*u)
                    p.color=main;cv.drawText(txt,cx,yy,p);cv.restore()
                    p.color=simArgb(Color.WHITE,0.9);cv.drawRect(cx-tw/2+(tw*prog).toFloat(),yy-p.textSize*0.85f,cx-tw/2+(tw*prog).toFloat()+4*u,yy+8*u,p)}}
            p.textAlign=Paint.Align.LEFT
            for(k in 0 until 4){p.color=simArgb(if(k==beat.beatIdx%4)main else Color.WHITE,if(k==beat.beatIdx%4)0.95 else 0.3)
                cv.drawCircle(cx+(k-1.5f)*36*u,h*0.84f,7*u,p)}
        }
        81 -> { // 重音大字: 词按重音加权放大, 句尾词最大
            cv.drawColor(Color.rgb(10,10,14))
            val words=(song.title+" "+song.artist).split(Regex("\\s+")).filter{it.isNotBlank()}
                .ifEmpty{listOf("hANDs","#dB")}
            val idx=floor(t*beat.bpm/60/2).toInt()
            val word=words[idx%words.size]
            val stress=0.75+0.45*simHash(idx*13+fx.seed)+(if(idx%words.size==words.size-1)0.35 else 0.0)
            p.typeface=Typeface.create(Typeface.DEFAULT,Typeface.BOLD);p.textAlign=Paint.Align.CENTER
            var ts=min(w,h)*0.20f*sc*stress.toFloat()*(1+0.10f*beat.pulse.toFloat())
            p.textSize=ts; val tw=p.measureText(word)
            if(tw>w*0.9f){ts*=w*0.9f/tw;p.textSize=ts}
            p.color=simArgb(main,0.55);cv.drawText(word,cx+6*u,cy+ts*0.36f+5*u,p)
            p.color=Color.WHITE;cv.drawText(word,cx,cy+ts*0.36f,p)
            p.textSize=22f*u;p.color=simArgb(Color.WHITE,0.55)
            cv.drawText(words.joinToString(" · ").take(42),cx,h*0.86f,p);p.textAlign=Paint.Align.LEFT
        }
        82 -> { // 反馈拖尾: 历史帧以确定性回声环近似 (无状态, 导出一致)
            cv.drawColor(Color.rgb(6,6,12))
            for(k in 12 downTo 0){val ph=k/12.0
                val tt=t-k*0.09
                val rad=min(w,h)*(0.10f+0.30f*ph.toFloat())*sc*(1+0.12f*sin(tt*2.2).toFloat())
                val x=cx+sin(tt*0.9)*w*0.16f; val y=cy+cos(tt*0.7)*h*0.14f
                p.style=Paint.Style.STROKE;p.strokeWidth=(2+9*(1-ph)).toFloat()*u
                p.color=simArgb(cols[k%3],0.08+0.55*(1-ph));cv.drawCircle(x.toFloat(),y.toFloat(),rad,p)
                p.style=Paint.Style.FILL;p.color=simArgb(cols[(k+1)%3],0.05+0.30*(1-ph))
                cv.drawCircle(x.toFloat(),y.toFloat(),rad*0.55f,p)}
            for(i in 0 until (120*den).toInt()){val rr=SimRng(fx.seed+i*17)
                val a=rr.next()*PI*2+t*0.4;val d=(0.15+0.55*rr.next())*min(w,h)*(0.8+0.3*beat.bass)
                p.color=simArgb(cols[i%4],0.7);cv.drawCircle((cx+cos(a)*d).toFloat(),(cy+sin(a)*d*0.8).toFloat(),2.6f*u,p)}
        }
        else -> { // 未知 family 兜底: 分频光晕, 永不黑屏
            drawSimilarFx(cv, w, h, song, time, fx.copy(family = 54), accent, u, main, second, third)
        }
    }
}
