package com.hands.db

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.Executors

/**
 * 下载引擎 —— 移植 LenoMusic dl_engine 的做法，协议换成本项目的 MusicProvider：
 *   · Range 分片 + 断点续传（.part 文件长度即已有偏移，接着往后要）
 *   · 服务器不认 Range（回 200）就截断重下，不会把 200 的整包追加到半截文件后面
 *   · 暂停 / 继续 / 取消，取消是一次性的（AtomicBoolean 语义用 @Volatile 够用）
 *   · 多首并行（固定 3 路），逐首进度回调到主线程
 *   · 落盘前验货：头部魔数必须是音频，否则删 .part 报"拿到的不是音频"
 *     （酷我一类是拿提示音/降档冒充无损，这条是防它的）
 *   · 完成才改名（.part → 真名.ext），中途失败不留半截文件在正式目录
 */

enum class DlState { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELED }

class DlTask(
    val track: MTrack,
    val part: File
) {
    val key: String get() = track.key
    @Volatile var state: DlState = DlState.QUEUED
    @Volatile var bytes: Long = 0
    @Volatile var total: Long = 0
    @Volatile var speedBps: Long = 0
    @Volatile var msg: String = ""
    @Volatile var target: File? = null
    @Volatile var wantPause: Boolean = false
    @Volatile var wantCancel: Boolean = false

    val progress: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f

    fun sizeText(): String {
        fun fmt(b: Long): String = when {
            b >= 1024L * 1024 -> "%.1f MB".format(b / 1024.0 / 1024.0)
            b >= 1024L -> "%.0f KB".format(b / 1024.0)
            else -> "$b B"
        }
        return when (state) {
            DlState.DONE -> fmt(target?.length() ?: bytes)
            DlState.RUNNING, DlState.PAUSED, DlState.QUEUED ->
                if (total > 0) "${fmt(bytes)} / ${fmt(total)}" else fmt(bytes)
            else -> if (total > 0) fmt(total) else fmt(bytes)
        }
    }

    fun stateText(): String = when (state) {
        DlState.QUEUED -> "排队中"
        DlState.RUNNING -> if (speedBps > 0) "下载中 %.1f MB/s".format(speedBps / 1024.0 / 1024.0) else "下载中…"
        DlState.PAUSED -> "已暂停"
        DlState.DONE -> "已完成"
        DlState.FAILED -> if (msg.isNotEmpty()) msg else "失败"
        DlState.CANCELED -> "已取消"
    }
}

object MusicDownload {
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val tasks = LinkedHashMap<String, DlTask>()

    /** 主线程回调：进度、状态变化都走这里，UI 只更新对应那一条，别整页重建。 */
    @Volatile private var listenerCb: ((DlTask) -> Unit)? = null

    fun setListener(l: ((DlTask) -> Unit)?) { listenerCb = l }

    fun snapshot(): List<DlTask> = synchronized(tasks) { tasks.values.toList() }

    fun get(key: String): DlTask? = synchronized(tasks) { tasks[key] }

    fun isActive(t: DlTask): Boolean =
        t.state == DlState.QUEUED || t.state == DlState.RUNNING || t.state == DlState.PAUSED

    private fun notify(t: DlTask) {
        val l = listenerCb ?: return
        main.post { l(t) }
    }

    /** 入队；同一首已在队列里就返回原来那条（不重复下）。 */
    fun submit(ctx: Context, track: MTrack, partDir: File): DlTask {
        synchronized(tasks) {
            tasks[track.key]?.let { existing ->
                if (isActive(existing)) return existing
            }
            partDir.mkdirs()
            val part = File(partDir, safeName(track.key) + ".part")
            val t = DlTask(track, part)
            // 已有半截文件：先把进度显示出来，续传时再接着算
            if (part.exists() && part.length() > 0) t.bytes = part.length()
            tasks[track.key] = t
            pool.execute { runTask(ctx.applicationContext, t) }
            notify(t)
            return t
        }
    }

    fun pause(key: String) {
        val t = get(key) ?: return
        if (t.state == DlState.RUNNING || t.state == DlState.QUEUED) {
            t.wantPause = true
            if (t.state == DlState.QUEUED) { t.state = DlState.PAUSED; notify(t) }
        }
    }

    fun resume(ctx: Context, key: String) {
        val t = get(key) ?: return
        if (t.state != DlState.PAUSED && t.state != DlState.FAILED) return
        t.wantPause = false
        t.wantCancel = false
        t.msg = ""
        t.state = DlState.QUEUED
        notify(t)
        pool.execute { runTask(ctx.applicationContext, t) }
    }

    fun cancel(key: String) {
        val t = get(key) ?: return
        t.wantCancel = true
        t.wantPause = false
        if (t.state == DlState.QUEUED || t.state == DlState.PAUSED) {
            t.state = DlState.CANCELED
            t.part.delete()
            notify(t)
        }
    }

    /** 清掉已完成/失败/取消的记录（不动正在下的）。 */
    fun clearFinished() {
        synchronized(tasks) {
            val it = tasks.entries.iterator()
            while (it.hasNext()) {
                val s = it.next().value.state
                if (s == DlState.DONE || s == DlState.FAILED || s == DlState.CANCELED) it.remove()
            }
        }
    }

    private fun runTask(ctx: Context, t: DlTask) {
        if (t.wantCancel) { t.state = DlState.CANCELED; notify(t); return }
        if (t.wantPause) { t.state = DlState.PAUSED; notify(t); return }
        t.state = DlState.RUNNING
        t.msg = ""
        notify(t)

        val provider = MusicSources.byId(ctx, t.track.src)
        if (provider == null) {
            fail(t, "音源 ${t.track.src} 不在当前配置里")
            return
        }

        var connToClose: java.net.HttpURLConnection? = null
        try {
            val url = provider.directUrl(t.track)
            if (url.isNullOrBlank()) {
                fail(t, provider.note().ifBlank { "拿不到直链" })
                return
            }
            val headers = provider.headers(t.track)
            var start = if (t.part.exists()) t.part.length() else 0L

            var c: java.net.HttpURLConnection =
                mConn(url, headers, range = if (start > 0) "bytes=$start-" else null, timeout = 25000)
            connToClose = c
            var code = c.responseCode
            // 200 = 服务器不认 Range（或这是一条一次性直链），必须从头写，不能追加
            if (code == 200 && start > 0) {
                c.disconnect(); t.part.delete(); start = 0
                c = mConn(url, headers, timeout = 25000)
                connToClose = c
                code = c.responseCode
            }
            if (code !in 200..299) {
                val hint = if (code == 416) "分段越界，重新开始" else "HTTP $code"
                c.disconnect()
                if (code == 416) { t.part.delete(); t.bytes = 0 }
                fail(t, hint)
                return
            }

            val cr = c.getHeaderField("Content-Range")
            val crTotal = cr?.substringAfterLast('/')?.toLongOrNull() ?: 0L
            val len = c.getHeaderField("Content-Length")?.toLongOrNull() ?: 0L
            t.total = when {
                crTotal > 0 -> crTotal
                len > 0 -> len + start
                else -> 0
            }
            t.bytes = start
            notify(t)

            FileOutputStream(t.part, start > 0).use { out ->
                val buf = ByteArray(64 * 1024)
                var lastTick = System.currentTimeMillis()
                var lastBytes = start
                c.inputStream.use { input ->
                    while (true) {
                        if (t.wantCancel) throw CanceledException()
                        if (t.wantPause) {
                            out.flush()
                            t.state = DlState.PAUSED
                            t.bytes = t.part.length()
                            notify(t)
                            return
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        t.bytes += n
                        val now = System.currentTimeMillis()
                        if (now - lastTick >= 400) {
                            t.speedBps = (t.bytes - lastBytes) * 1000 / (now - lastTick)
                            lastBytes = t.bytes; lastTick = now
                            notify(t)
                        }
                    }
                }
            }
            c.disconnect(); connToClose = null

            // ==== 验货 ====
            if (!t.part.exists() || t.part.length() < 32 * 1024) {
                fail(t, "文件过小（${t.part.length()} B），大概率是提示音", delete = true)
                return
            }
            val head = ByteArray(16)
            RandomAccessFile(t.part, "r").use { it.readFully(head) }
            val kind = sniffAudio(head)
            if (kind.isEmpty()) {
                fail(t, "拿到的不是音频（可能是网页/错误页）", delete = true)
                return
            }
            if (t.total > 0 && t.part.length() < t.total - 1024) {
                // 服务端提前断流：留着 .part，让用户点继续
                t.state = DlState.PAUSED
                t.msg = "未下完（${t.part.length()}/${t.total}），点继续续传"
                notify(t)
                return
            }

            val finalFile = MusicStore.finalFile(ctx, t.track, kind)
            finalFile.parentFile?.mkdirs()
            if (finalFile.exists()) finalFile.delete()
            if (!t.part.renameTo(finalFile)) {
                t.part.copyTo(finalFile, overwrite = true)
                t.part.delete()
            }
            t.target = finalFile
            t.bytes = finalFile.length()
            t.total = finalFile.length()
            t.speedBps = 0
            t.state = DlState.DONE

            // 歌词与音频成败无关：直链失效时歌词往往还拿得到（LenoMusic 同款处理）
            val lrc = try { provider.lyric(t.track) } catch (e: Exception) { null }
            if (!lrc.isNullOrBlank()) {
                try {
                    File(finalFile.parentFile, finalFile.nameWithoutExtension + ".lrc")
                        .writeText(mergeTranslation(lrc, ""), Charsets.UTF_8)
                } catch (e: Exception) { }
            }
            MusicStore.addHistory(ctx, t.track, finalFile, lrc != null)

            // 封面跟音频一起留：存成 <同名>.cover.jpg，以后点历史/换网都还在，
            // 歌词视频、封面版式、取色都直接吃这张图。失败不影响下载结果。
            try { CoverArt.ensure(ctx, t.track, finalFile) } catch (e: Exception) { }

            notify(t)
        } catch (e: CanceledException) {
            t.state = DlState.CANCELED
            t.part.delete()
            notify(t)
        } catch (e: Exception) {
            try { connToClose?.disconnect() } catch (x: Exception) { }
            if (t.wantPause) {
                t.state = DlState.PAUSED
                notify(t)
            } else if (t.wantCancel) {
                t.state = DlState.CANCELED
                t.part.delete()
                notify(t)
            } else {
                fail(t, (e as? SourceError)?.message ?: (e.message ?: "网络错误"))
            }
        }
    }

    private fun fail(t: DlTask, why: String, delete: Boolean = false) {
        if (delete) t.part.delete()
        t.state = DlState.FAILED
        t.msg = why
        t.speedBps = 0
        notify(t)
    }

    private class CanceledException : Exception()

    private fun safeName(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\s]"), "_").take(80)
}
