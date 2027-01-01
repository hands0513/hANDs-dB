package com.hands.db

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Environment
import android.os.StatFs
import java.io.File
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 批次B·借鉴点5：十秒最响段快速预览 + 导出预检。
 *
 * - [loudestWindow]：在 100bin/s 包络上滑动找能量最高的 10 秒（副歌段），
 *   给「先听最响 10 秒再决定导不导」用；可吸附到句首避免切半句。
 * - [runExportPreflight]：导出前一次性查字体缺字（Paint.hasGlyph）、
 *   存储空间（缓存临时文件 + 下载成品两处）、歌词/时长/音频完整性，
 *   分 ERROR（拦）/ WARN（提醒）/ INFO，附修复建议。纯检查不改状态。
 */

// ---------------------------------------------------------------- loudest window

data class LoudWindow(val start: Double, val end: Double,
                      val meanRms: Double, val peakRms: Double) {
    val duration: Double get() = end - start
    val meanDb: Double get() = 20 * log10(meanRms + 1e-9)
    fun label(): String = "最响 ${"%.0f".format(duration)} 秒 ${fmtClock(start)}–${fmtClock(end)}" +
        "（均值 ${"%.1f".format(meanDb)}dB）"
}

fun fmtClock(t: Double): String {
    val s = t.toInt().coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/** Highest-energy [windowSec] window over a mono RMS envelope
 *  ([binsPerSec]=100 for Pcm.envelope()). Ties keep the earlier window. */
fun loudestWindow(env: FloatArray, windowSec: Double = 10.0,
                  binsPerSec: Int = 100): LoudWindow? {
    if (env.isEmpty()) return null
    val totalSec = env.size.toDouble() / binsPerSec
    val win = min(env.size, max(1, (windowSec * binsPerSec).toInt()))
    // prefix sums of squares for O(n) sliding energy
    val prefix = DoubleArray(env.size + 1)
    for (i in env.indices) prefix[i + 1] = prefix[i] + env[i].toDouble() * env[i]
    var bestStart = 0; var bestEnergy = -1.0
    for (s in 0..env.size - win) {
        val e = prefix[s + win] - prefix[s]
        if (e > bestEnergy) { bestEnergy = e; bestStart = s }
    }
    var peak = 0f
    for (i in bestStart until bestStart + win) if (env[i] > peak) peak = env[i]
    return LoudWindow(bestStart.toDouble() / binsPerSec,
        min(totalSec, (bestStart + win).toDouble() / binsPerSec),
        sqrt(bestEnergy / win), peak.toDouble())
}

fun loudestWindow(pcm: Pcm, windowSec: Double = 10.0): LoudWindow? =
    loudestWindow(pcm.envelope(), windowSec)

/** Top-[n] non-overlapping loud windows, loudest first (UI alternatives). */
fun loudWindows(env: FloatArray, windowSec: Double = 10.0, n: Int = 3,
                binsPerSec: Int = 100): List<LoudWindow> {
    if (env.isEmpty() || n <= 0) return emptyList()
    val win = min(env.size, max(1, (windowSec * binsPerSec).toInt()))
    val prefix = DoubleArray(env.size + 1)
    for (i in env.indices) prefix[i + 1] = prefix[i] + env[i].toDouble() * env[i]
    val scored = (0..env.size - win step max(1, binsPerSec / 2))
        .map { it to (prefix[it + win] - prefix[it]) }
        .sortedByDescending { it.second }
    val picked = mutableListOf<LoudWindow>()
    for ((s, e) in scored) {
        val start = s.toDouble() / binsPerSec
        if (picked.any { start < it.end && start + windowSec > it.start }) continue
        var peak = 0f
        for (i in s until s + win) if (env[i] > peak) peak = env[i]
        picked += LoudWindow(start, start + win.toDouble() / binsPerSec,
            sqrt(e / win), peak.toDouble())
        if (picked.size >= n) break
    }
    return picked
}

/** Snap window start back to the nearest cue start within [maxBackSec]
 *  so the preview doesn't begin mid-line; length is preserved. */
fun snapWindowToCues(w: LoudWindow, cues: List<Cue>, maxBackSec: Double = 1.5): LoudWindow {
    val cue = cues.filter { it.t <= w.start + 0.05 && w.start - it.t <= maxBackSec }
        .maxByOrNull { it.t } ?: return w
    if (cue.t >= w.start - 0.05) return w
    return w.copy(start = cue.t, end = cue.t + w.duration)
}

// ---------------------------------------------------------------- preflight

enum class PreflightLevel { ERROR, WARN, INFO }
data class PreflightIssue(val level: PreflightLevel, val code: String,
                          val message: String, val fixHint: String = "")

data class PreflightReport(
    val issues: List<PreflightIssue>,
    val estBytes: Long,
    val cacheFreeBytes: Long,
    val downloadFreeBytes: Long,
    val missingGlyphs: List<String>
) {
    val errors get() = issues.filter { it.level == PreflightLevel.ERROR }
    val warnings get() = issues.filter { it.level == PreflightLevel.WARN }
    val okToExport: Boolean get() = errors.isEmpty()
    fun summary(): String {
        val head = "预检${if (okToExport) "通过" else "未通过"} · 预计 ${fmtBytes(estBytes)}" +
            " · 下载目录可用 ${fmtBytes(downloadFreeBytes)}"
        if (issues.isEmpty()) return "$head · 无问题"
        return head + "\n" + issues.joinToString("\n") {
            val tag = when (it.level) {
                PreflightLevel.ERROR -> "✕"; PreflightLevel.WARN -> "!"; PreflightLevel.INFO -> "·"
            }
            "$tag ${it.message}" + if (it.fixHint.isNotEmpty()) "（${it.fixHint}）" else ""
        }
    }
}

fun fmtBytes(b: Long): String = when {
    b < 0 -> "未知"
    b >= 1_000_000_000 -> "%.1fGB".format(b / 1e9)
    b >= 1_000_000 -> "%.0fMB".format(b / 1e6)
    b >= 1_000 -> "%.0fKB".format(b / 1e3)
    else -> "${b}B"
}

/** Mirrors Export.kt's bitrate choice so the estimate matches the file. */
fun estimateExportBytes(width: Int, height: Int, fps: Int, videoBitrateTier: Int,
                        audioKbps: Int, durationSec: Double): Long {
    val mainstream = (width.toDouble() * height * fps * 0.12).coerceIn(2_800_000.0, 60_000_000.0)
    val videoBps = (mainstream * listOf(0.6, 1.0, 1.6, 2.5)[videoBitrateTier.coerceIn(0, 3)])
        .coerceIn(1_500_000.0, 100_000_000.0)
    val totalBps = videoBps + audioKbps.coerceIn(0, 512) * 1000.0
    return (totalBps / 8 * max(0.0, durationSec) * 1.03).toLong() // +3% container
}

fun freeSpaceBytes(dir: File?): Long = try {
    if (dir == null) -1 else StatFs(dir.absolutePath).availableBytes
} catch (e: Exception) { -1 }

/** Typeface Render.kt will use for a Style.fontFamily id (same mapping). */
fun preflightTypeface(fontFamily: Int, serif: Boolean): Typeface {
    val fam = if (serif) 1 else fontStyleIndex(fontFamily)
    val family = when (fam) {
        1 -> "serif"; 2 -> "monospace"; 3 -> "sans-serif-rounded"
        4 -> "cursive"; 5 -> "sans-serif-condensed"; else -> "sans-serif"
    }
    return Typeface.create(family, Typeface.NORMAL)
}

/** Characters in [texts] the chosen font has no glyph for (tofu □ risk).
 *  System fallback may still rescue some on Canvas, hence WARN not ERROR. */
fun missingGlyphs(texts: Collection<String>, fontFamily: Int, serif: Boolean): List<String> {
    val paint = Paint().apply { typeface = preflightTypeface(fontFamily, serif) }
    val seen = LinkedHashSet<String>()
    val missing = mutableListOf<String>()
    for (text in texts) {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val ch = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (cp <= 0x20 || !seen.add(ch)) continue
            val ok = try { paint.hasGlyph(ch) } catch (e: Exception) { true }
            if (!ok) missing += ch
        }
    }
    return missing
}

/**
 * Full export preflight. [durationSec] = kept (trimmed) duration incl.
 * intro prepend; [width]/[height] = final even-dimensioned frame size.
 */
fun runExportPreflight(
    ctx: Context, song: Song, style: Style,
    width: Int, height: Int, fps: Int, videoBitrateTier: Int, audioKbps: Int,
    durationSec: Double, hasAudio: Boolean
): PreflightReport {
    val issues = mutableListOf<PreflightIssue>()
    fun err(code: String, msg: String, hint: String = "") {
        issues += PreflightIssue(PreflightLevel.ERROR, code, msg, hint)
    }
    fun warn(code: String, msg: String, hint: String = "") {
        issues += PreflightIssue(PreflightLevel.WARN, code, msg, hint)
    }
    fun info(code: String, msg: String) {
        issues += PreflightIssue(PreflightLevel.INFO, code, msg)
    }

    if (song.title.isBlank()) warn("no-title", "歌名为空，文件名和片头会缺标题", "第 1 步补歌名")
    if (durationSec <= 0.5) err("no-duration", "导出时长为 0", "先生成歌曲并传音频")
    if (width < 16 || height < 16 || fps <= 0) err("bad-spec", "分辨率/帧率不合法 ${width}x$height ${fps}fps")
    if (!hasAudio) warn("no-audio", "没有音频，将导出无声视频", "第 1 步上传本地音频")
    if (song.cover == null) warn("no-cover", "没有封面，背景将用纯色/程序化", "换一张封面更好看")
    if (song.cues.isEmpty()) warn("no-lyrics", "没有歌词，画面只有封面和频谱", "导入 LRC 或重新生成")
    else {
        val beyond = song.cues.count { it.t > durationSec + 1 }
        if (beyond > 0) warn("cues-beyond", "$beyond 句歌词超出导出时长，不会出现在视频里",
            "检查剪切范围/歌词偏移")
        val dup = song.cues.zipWithNext().count { (a, b) -> b.t < a.t - 0.001 }
        if (dup > 0) warn("cues-order", "歌词时间有 $dup 处倒序，逐字高亮可能跳", "重新对齐")
        wordTimingIssues(song.cues).take(3).forEach { warn("word-timing", it, "逐字打点或重新对齐") }
        if (style.showTrans && song.cues.none { it.zh.isNotBlank() } &&
            song.cues.any { !mostlyHan(it.en) })
            info("no-trans", "开了翻译显示但没有译文")
    }

    // ---- font missing glyphs ----
    val texts = mutableListOf(song.title, song.artist, song.album,
        style.watermark, style.hook, style.introLabel, style.introTitle,
        style.introArtist, style.introAlbum, style.introGenre)
    song.cues.forEach { texts += it.en; texts += it.zh }
    val missing = missingGlyphs(texts, style.fontFamily, style.serif)
    if (missing.isNotEmpty())
        warn("missing-glyphs",
            "当前字体缺 ${missing.size} 个字：${missing.take(16).joinToString("")}" +
                if (missing.size > 16) "…" else "",
            "换字体，或这些字会显示成方框/回退字体")

    // ---- storage: cache holds segments+audio tmp+final tmp (~2.2x),
    //      Downloads holds the finished file (1x). Both must fit. ----
    val est = estimateExportBytes(width, height, fps, videoBitrateTier, audioKbps, durationSec)
    val cacheFree = freeSpaceBytes(ctx.cacheDir)
    val dlDir = try {
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    } catch (e: Exception) { null }
    val dlFree = freeSpaceBytes(dlDir)
    val cacheNeed = (est * 2.2).toLong() + 64_000_000
    if (cacheFree in 0 until cacheNeed)
        err("cache-space", "缓存空间不足：需约 ${fmtBytes(cacheNeed)}，可用 ${fmtBytes(cacheFree)}",
            "清缓存或降分辨率/码率")
    else if (cacheFree in cacheNeed until cacheNeed * 3 / 2)
        warn("cache-space-tight", "缓存空间偏紧：需约 ${fmtBytes(cacheNeed)}，可用 ${fmtBytes(cacheFree)}")
    if (dlFree in 0 until est)
        err("download-space", "下载目录空间不足：成品约 ${fmtBytes(est)}，可用 ${fmtBytes(dlFree)}",
            "删旧视频或降画质")
    else if (dlFree in est until est * 3 / 2)
        warn("download-space-tight", "下载目录空间偏紧：成品约 ${fmtBytes(est)}，可用 ${fmtBytes(dlFree)}")
    if (est > 500_000_000) info("big-file", "成品约 ${fmtBytes(est)}，平台上传可能很慢")

    return PreflightReport(issues, est, cacheFree, dlFree, missing)
}
