package com.hands.db

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 批次B·借鉴点6：歌单批量套模板导出。
 *
 * 把当前 Style（模板/字体/画幅/shader…）当模板，歌单逐首：拉歌词封面 →
 * 找本地已下载音频 → 预检 → exportMp4 → 存下载目录。顺序执行（编码器
 * 和发热都不允许并行），单首失败跳过继续，整批可取消。
 *
 * 音频只用本地已有文件（MusicStore 下载历史）：没有本地音频的歌跳过并
 * 报数，不走任何解析下载。先用 [planBatch] 给用户看能导几首再开跑。
 */

enum class BatchState { QUEUED, RUNNING, DONE, FAILED, SKIPPED }

data class BatchItem(
    val track: PlaylistTrack,
    var state: BatchState = BatchState.QUEUED,
    var message: String = "",
    var outName: String = "",
    var estBytes: Long = 0
)

data class BatchExportConfig(
    val style: Style,
    val res: Int = 1440,
    val fps: Int = 60,
    val videoBitrateTier: Int = 1,
    val audioKbps: Int = 320,
    val normalize: Boolean = true,
    val fadeInSec: Double = 1.0,
    val fadeOutSec: Double = 1.5,
    val maxTracks: Int = 50,
    /** Skip tracks whose output name was already produced in this batch. */
    val dedupeNames: Boolean = true
) {
    fun frameSize(): Pair<Int, Int> {
        val (w, h) = when (style.aspect) {
            1, 3 -> res to (res * 16 / 9)
            2 -> (res * 2 / 3) to (res * 2 / 3)
            else -> (res * 16 / 9) to res
        }
        return (w / 2 * 2) to (h / 2 * 2)
    }
    /** Template for one track: same look, per-song footage cleared. */
    fun styleForTrack(): Style = style.copy(
        footageImages = emptyList(), footageCredits = emptyList(), hook = "")
}

data class BatchPlan(val items: List<BatchItem>, val withAudio: Int,
                     val estTotalBytes: Long) {
    fun summary(): String = "共 ${items.size} 首 · 本地有音频可导 $withAudio 首" +
        " · 无音频跳过 ${items.size - withAudio} 首 · 预计总大小约 ${fmtBytes(estTotalBytes)}"
}

data class BatchResult(val items: List<BatchItem>, val cancelled: Boolean) {
    val done get() = items.count { it.state == BatchState.DONE }
    val failed get() = items.count { it.state == BatchState.FAILED }
    val skipped get() = items.count { it.state == BatchState.SKIPPED }
    fun summary(): String = (if (cancelled) "批量导出已取消：" else "批量导出完成：") +
        "成功 $done · 失败 $failed · 跳过 $skipped / 共 ${items.size} 首"
}

fun batchOutName(index: Int, title: String, artist: String): String {
    fun clean(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .replace(Regex("\\s+"), " ").trim().take(80).ifBlank { "未命名" }
    val stem = if (artist.isBlank()) clean(title) else "${clean(title)} - ${clean(artist)}"
    return "%02d - %s.mp4".format(index + 1, stem)
}

/** Local-audio lookup over one history snapshot (planBatch runs on the UI
 *  thread; MusicStore.findByTitleArtist re-reads the file per call). */
fun localAudioIndex(ctx: Context): (String, String) -> File? {
    fun norm(x: String) = x.lowercase().replace(Regex("[\\s\\p{Punct}]"), "")
    val rows = MusicStore.history(ctx)
    return { title, artist ->
        val nt = norm(title); val na = norm(artist)
        if (nt.isEmpty()) null else {
            val same = rows.filter { norm(it.title) == nt }
            val row = same.lastOrNull {
                na.isEmpty() || norm(it.artist) == na ||
                    norm(it.artist).contains(na) || na.contains(norm(it.artist))
            } ?: same.lastOrNull()
            row?.let { File(it.path) }?.takeIf { it.exists() && it.length() > 32 * 1024 }
        }
    }
}

/** Dry-run: which tracks have local audio, rough total size. No network. */
fun planBatch(ctx: Context, tracks: List<PlaylistTrack>,
              config: BatchExportConfig): BatchPlan {
    val capped = tracks.take(config.maxTracks.coerceAtLeast(1))
    val (w, h) = config.frameSize()
    val findAudio = localAudioIndex(ctx)
    var withAudio = 0; var est = 0L
    val items = capped.mapIndexed { i, tr ->
        val has = findAudio(tr.title, tr.artist) != null
        val dur = if (tr.duration > 0) tr.duration else 240.0
        val bytes = estimateExportBytes(w, h, config.fps, config.videoBitrateTier,
            config.audioKbps, dur + 3)
        if (has) { withAudio++; est += bytes }
        BatchItem(tr, if (has) BatchState.QUEUED else BatchState.SKIPPED,
            if (has) "" else "本地无音频（先在搜索下载里下好）",
            batchOutName(i, tr.title, tr.artist), bytes)
    }
    return BatchPlan(items, withAudio, est)
}

/**
 * Run the batch on the calling thread (call from a worker thread).
 * [save] persists the finished tmp file (MainActivity passes its
 * MediaStore saveToDownloads); returning null counts as failure.
 * [onProgress] fires on state changes and per-track export progress.
 */
fun runBatchExport(
    ctx: Context, tracks: List<PlaylistTrack>, config: BatchExportConfig,
    cancelled: AtomicBoolean = AtomicBoolean(false),
    save: (File, String) -> Uri?,
    onProgress: (index: Int, total: Int, item: BatchItem, frac: Float) -> Unit =
        { _, _, _, _ -> }
): BatchResult {
    val plan = planBatch(ctx, tracks, config)
    val items = plan.items
    val (w, h) = config.frameSize()
    val findAudio = localAudioIndex(ctx)
    val producedNames = HashSet<String>()
    var wasCancelled = false

    for ((i, item) in items.withIndex()) {
        if (cancelled.get()) { wasCancelled = true; break }
        if (item.state == BatchState.SKIPPED) { onProgress(i, items.size, item, 0f); continue }
        if (config.dedupeNames && item.outName in producedNames) {
            item.state = BatchState.SKIPPED; item.message = "同名已导出"
            onProgress(i, items.size, item, 0f); continue
        }
        item.state = BatchState.RUNNING; item.message = "拉歌词封面…"
        onProgress(i, items.size, item, 0f)
        val tmp = File(ctx.cacheDir, "handsdb-batch-$i.mp4")
        try {
            val audioFile = findAudio(item.track.title, item.track.artist)
                ?: throw IllegalStateException("本地音频不见了")
            var song = fetchSong("${item.track.title} ${item.track.artist}".trim())
            if (song.title.isBlank()) song = song.copy(
                title = item.track.title, artist = item.track.artist)
            if (song.cover == null && item.track.coverUrl.isNotEmpty())
                song.cover = loadBitmap(item.track.coverUrl)
            // sidecar lyrics next to the audio win when fetch found none
            if (song.cues.isEmpty()) {
                val lrc = File(audioFile.parentFile,
                    audioFile.nameWithoutExtension + ".lrc")
                if (lrc.exists()) {
                    val text = lrc.readText()
                    song.cues = if (isEnhancedLrc(text)) parseEnhancedLrc(text)
                                else parseLRC(text)
                }
            }
            val pcm = decodePcmFile(audioFile.absolutePath)
                ?: throw IllegalStateException("音频解码失败")
            song = song.copy(duration = pcm.duration)
            val style = config.styleForTrack()
            val report = runExportPreflight(ctx, song, style, w, h, config.fps,
                config.videoBitrateTier, config.audioKbps,
                pcm.duration + introPrependSec(song, style), hasAudio = true)
            if (!report.okToExport)
                throw IllegalStateException("预检未过：" +
                    report.errors.joinToString("；") { it.message })
            val env = pcm.envelope()
            val spectrumBuf = FloatArray(64)
            item.message = "导出中…"; onProgress(i, items.size, item, 0f)
            exportMp4(tmp, song, style, pcm, w, h, config.fps, config.normalize,
                config.videoBitrateTier, config.audioKbps,
                config.fadeInSec, config.fadeOutSec,
                { t ->
                    val c = (t * 100).toInt()
                    for (k in 0 until 64)
                        spectrumBuf[k] = env.getOrElse(c - 32 + k) { 0f } * 2.2f
                    spectrumBuf
                },
                { cancelled.get() },
                AudioSource(audioFile.absolutePath, null, 0.0, pcm.duration),
                thermalStatus = 0
            ) { frac -> onProgress(i, items.size, item, frac) }
            val uri = save(tmp, item.outName)
                ?: throw IllegalStateException("保存到下载目录失败")
            producedNames += item.outName
            item.state = BatchState.DONE
            item.message = "已保存 ${fmtBytes(tmp.length())}" +
                if (report.warnings.isNotEmpty())
                    "（预检提醒 ${report.warnings.size} 条）" else ""
            onProgress(i, items.size, item, 1f)
        } catch (e: CancellationException) {
            item.state = BatchState.SKIPPED; item.message = "已取消"
            wasCancelled = true
            onProgress(i, items.size, item, 0f)
            tmp.delete(); break
        } catch (e: Exception) {
            item.state = BatchState.FAILED
            item.message = e.message?.take(120) ?: "导出失败"
            onProgress(i, items.size, item, 0f)
        } finally {
            tmp.delete()
        }
    }
    if (wasCancelled) items.filter { it.state == BatchState.QUEUED }
        .forEach { it.state = BatchState.SKIPPED; it.message = "已取消" }
    return BatchResult(items, wasCancelled)
}
