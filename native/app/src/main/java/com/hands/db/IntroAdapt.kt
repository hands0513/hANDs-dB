package com.hands.db

import kotlin.math.*

/**
 * 片头平移量化 / 全自动适应 (2027-01-02).
 *
 * 每个模板不再手写片头衔接: 先量化成一条 IntroProfile —
 * 封面锚点/尺寸、标题锚点/最大宽/对齐、形状匹配度、密度、明暗 —
 * 全部归一化 (0..1, 尺寸以 min(w,h) 为单位), 片头平移只做
 * smootherstep 插值: 中心、尺寸、字号、字距、透明度同一曲线。
 * 平移距离与缩放比自动决定退出时长 (远/大变 = 慢, 近 = 快),
 * 形状匹配度决定末段是否淡出 (同形卡片不淡, 异形才淡)。
 * 新模板只需归入一个类别 (或给一行 profile), 片头自动适应,
 * 横竖屏由 stacked 变换同一组量化值, 不再逐模板调参。
 *
 * 类别量化表 (coverCx, coverCy, coverSize, titleX, titleY, titleMaxW):
 *  editorial 编辑排版 (报纸/剧本/笔记本/小票): 封面偏右上小卡, 标题左上
 *  ui        界面场景 (LED/聊天/代码/搜索):   封面居中偏上, 标题居中下
 *  art       画面语言 (像素/漫画/赛璐璐):     封面左, 标题右下
 *  audio     音频反应 (频谱/隧道/驻波/拖尾): 封面居中缩小, 标题顶部
 *  glitch    故障:                            封面居中, 标题居中 (抖动由背景承担)
 *  kinetic   动感字:                          封面小居中上, 大字标题居中
 *  weather   天气氛围:                        封面左下, 标题左上
 *  beat      节拍:                            封面居中, 标题底部
 *  cover     封面处理:                        封面大居中, 标题下
 *  generic   其余参数化 family:               封面左, 标题右 (经典位)
 */
data class IntroProfile(
    val coverCx: Float, val coverCy: Float, val coverSize: Float,
    val titleX: Float, val titleY: Float, val titleMaxW: Float,
    val titleAlign: Int,          // 0 left / 1 center / 2 right
    val shapeMatch: Float,        // 1=正片同形卡片(不淡出) 0=异形(末段淡出)
    val density: Float,           // 背景密度 0..1 (密则片头元信息更早退)
    val light: Float              // 背景明度 0..1
) {
    /** 片头起点 (中心大卡) 到目标的归一化平移距离。 */
    val travel: Float get() = hypot(coverCx - 0.5f, coverCy - 0.41f)
    /** 缩放比变化量 (片头卡 ~0.48)。 */
    val scaleDelta: Float get() = abs(coverSize - 0.48f)
    /** 全自动退出时长: 距离+缩放越大越慢, 钳制 0.65..1.25s。 */
    val exitDurSec: Double get() =
        (0.65 + travel * 0.85 + scaleDelta * 0.55).coerceIn(0.65, 1.25)
    /** 元信息 (标识/歌手/专辑/曲风) 退场窗口终点: 背景越密退得越早。 */
    val metaEnd: Double get() = (0.50 - density * 0.22).coerceIn(0.26, 0.50)
    /** 英雄淡出起点: 形状越匹配淡得越晚, 同形不淡 (1.0)。 */
    val heroFadeStart: Double get() =
        if (shapeMatch >= 0.85f) 1.0 else (0.72 + shapeMatch * 0.20).coerceIn(0.72, 0.92)
}

private fun prof(cx: Float, cy: Float, sz: Float, tx: Float, ty: Float,
                 tw: Float, al: Int, shape: Float, den: Float, light: Float) =
    IntroProfile(cx, cy, sz, tx, ty, tw, al, shape, den, light)

/** 背景效果 family (0..82) -> 类别量化 profile。
 *  family 内以确定性微偏移 (±0.03) 区分, 不手调。 */
fun introProfileForFamily(family: Int): IntroProfile {
    val j = ((family * 37) % 7 - 3) * 0.01f   // -0.03..+0.03 确定性抖动
    return when (family) {
        67, 68, 70, 73 -> prof(0.72f + j, 0.34f, 0.34f, 0.08f, 0.20f, 0.50f, 0, 0.55f, 0.85f, 0.9f) // editorial
        69, 71, 72, 74 -> prof(0.50f, 0.36f + j, 0.38f, 0.50f, 0.78f, 0.80f, 1, 0.45f, 0.70f, 0.3f) // ui
        75, 76, 77     -> prof(0.28f + j, 0.46f, 0.42f, 0.56f, 0.80f, 0.40f, 0, 0.50f, 0.55f, 0.45f) // art
        51, 52, 53, 54, 66, 78, 79, 82 ->
                          prof(0.50f, 0.44f + j, 0.36f, 0.50f, 0.14f, 0.84f, 1, 0.35f, 0.60f, 0.2f) // audio
        55, 56, 57     -> prof(0.50f, 0.42f, 0.44f + j, 0.50f, 0.82f, 0.84f, 1, 0.40f, 0.75f, 0.25f) // glitch
        58, 64, 65, 80, 81 ->
                          prof(0.50f, 0.30f + j, 0.30f, 0.50f, 0.58f, 0.90f, 1, 0.30f, 0.45f, 0.2f) // kinetic
        60, 61         -> prof(0.30f + j, 0.62f, 0.38f, 0.08f, 0.18f, 0.55f, 0, 0.50f, 0.65f, 0.3f) // weather
        62, 63         -> prof(0.50f, 0.42f + j, 0.40f, 0.50f, 0.86f, 0.84f, 1, 0.45f, 0.50f, 0.25f) // beat
        59             -> prof(0.50f, 0.40f, 0.52f + j, 0.50f, 0.84f, 0.84f, 1, 0.80f, 0.40f, 0.4f) // cover
        else           -> prof(0.27f + j, 0.48f, 0.48f, 0.52f, 0.26f, 0.42f, 0, 0.65f, 0.50f, 0.35f) // generic
    }
}

/** 当前样式的量化 profile: 模板 id + 背景 family + 布局全自动归类。 */
fun introProfileFor(st: Style): IntroProfile {
    // 背景效果层开启时, 以所选效果 family 的类别为准 (含热更新 param)
    val fam: Int? = when {
        st.shaderChoice >= 1000 -> HotUpdate.current.effects
            .firstOrNull { it.id == st.shaderChoice }
            ?.let { ParamFx.parse(it.params, it.builtinId)?.family }
        st.shaderChoice >= 31 -> (st.shaderChoice - 31) / 4
        else -> null
    }
    if ((st.template == 37 || st.bgShader) && fam != null)
        return introProfileForFamily(fam)
    return when (st.template) {
        0 -> if (st.layout == 0) prof(0.265f, 0.50f, 0.63f, 0.52f, 0.24f, 0.42f, st.align, 1.0f, 0.4f, 0.3f)
             else prof(0.265f, 0.50f, 0.63f, 0.52f, 0.24f, 0.42f, st.align, 0.35f, 0.4f, 0.3f) // 黑胶异形
        1, 16 -> prof(0.30f, 0.48f, 0.60f, 0.56f, 0.22f, 0.40f, 0, 0.6f, 0.45f, 0.3f)
        2 -> prof(0.50f, 0.27f, 0.38f, 0.50f, 0.56f, 0.88f, 1, 0.7f, 0.4f, 0.3f)
        12 -> prof(0.50f, 0.30f, 0.40f, 0.50f, 0.62f, 0.84f, 1, 0.75f, 0.4f, 0.35f)
        34 -> prof(0.795f, 0.435f, 0.41f, 0.06f, 0.36f, 0.42f, 0, 0.5f, 0.7f, 0.3f)
        35, 36, 37 -> fam?.let { introProfileForFamily(it) }
            ?: prof(0.50f, 0.40f, 0.44f, 0.06f, 0.10f, 0.42f, 0, 0.4f, 0.6f, 0.3f)
        44, 57, 58, 59, 61 -> prof(0.28f, 0.44f, 0.50f, 0.54f, 0.22f, 0.42f, 0, 0.7f, 0.55f, 0.3f) // 流体/环形/潮汐: 左封面右栏
        45 -> prof(0.24f, 0.40f, 0.40f, 0.10f, 0.68f, 0.34f, 1, 0.5f, 0.6f, 0.25f) // 已发送
        46, 49 -> prof(0.80f, 0.30f, 0.42f, 0.21f, 0.22f, 0.52f, 0, 0.45f, 0.8f, 0.9f) // 瑞士/报纸 editorial
        47, 48, 52, 56 -> prof(0.50f, 0.40f, 0.48f, 0.50f, 0.72f, 0.80f, 1, 0.75f, 0.5f, 0.35f) // 居中封面
        50, 51, 62 -> prof(0.50f, 0.42f, 0.40f, 0.50f, 0.80f, 0.80f, 1, 0.4f, 0.7f, 0.5f) // 纸面/窗口 ui
        53, 54 -> prof(0.27f, 0.42f, 0.54f, 0.52f, 0.26f, 0.44f, 0, 0.8f, 0.4f, 0.5f) // Retro Flat/Adaptive
        55 -> prof(0.16f, 0.16f, 0.22f, 0.30f, 0.14f, 0.55f, 0, 0.5f, 0.35f, 0.3f) // Tiny
        60 -> prof(0.18f, 0.30f, 0.32f, 0.36f, 0.24f, 0.55f, 0, 0.6f, 0.45f, 0.25f) // 波形脊柱
        else -> prof(0.27f, 0.48f, 0.48f, 0.52f, 0.28f, 0.42f, 0, 0.6f, 0.5f, 0.35f)
    }
}

/** 量化 profile -> 像素目标 (横竖屏同一组数, stacked 时封面/标题上下重排)。 */
fun IntroProfile.toPixels(w: Int, h: Int, stacked: Boolean):
        FloatArray { // coverCx, coverCy, coverSize, titleX, titleY, titleMaxW
    val m = min(w, h).toFloat()
    return if (!stacked) floatArrayOf(
        coverCx * w, coverCy * h, coverSize * m,
        titleX * w, titleY * h, titleMaxW * w)
    else floatArrayOf( // 竖屏: 封面居中上, 标题其下居中 (由同一量化值派生)
        w / 2f, h * (0.16f + coverSize * 0.42f), min(w * 0.62f, coverSize * m * 1.15f),
        w / 2f, h * (0.24f + coverSize * 0.84f), w * 0.86f)
}
