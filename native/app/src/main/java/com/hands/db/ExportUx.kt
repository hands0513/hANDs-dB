package com.hands.db

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.StatFs
import java.io.File
import java.io.IOException

// P0 导出体验闭环：分阶段进度文案、前台服务后台保活、失败人话提示。
// 阶段名固定槽位，UI 侧交叉淡化切换，不跳变布局。

enum class ExportStage(val label: String) {
    PREPARE("准备素材…"),
    RENDER("渲染编码中…"),
    MUX("封装收尾…"),
    SAVE("保存到下载…"),
    DONE("导出完成"),
}

/** 导出失败 → 人话。原始异常只进日志文案尾部，方便用户截图反馈。 */
fun humanExportError(e: Throwable): String {
    val msg = (e.message ?: "").lowercase()
    val cause = generateSequence(e) { it.cause }.toList()
    return when {
        cause.any { it is OutOfMemoryError } ->
            "内存不够了。关掉后台应用，或把画质降一档再重试。"
        msg.contains("no space") || msg.contains("enospc") || msg.contains("disk full") ->
            "存储空间不足。清出一些空间后点重试，工程设置都还在。"
        msg.contains("permission") || msg.contains("eperm") || msg.contains("eacces") ->
            "没有写入权限。检查存储权限后重试。"
        cause.any { it.javaClass.name.contains("CodecException") } ||
            msg.contains("codec") || msg.contains("encoder") ->
            "编码器忙或不支持当前规格。稍等几秒重试，或降一档帧率/画质。"
        cause.any { it is IOException } ->
            "文件读写中断，可能是存储空间不足或文件被占用。清理后重试。"
        else -> "导出中断了，工程设置都还在，点重试即可。" +
            (e.message?.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: "")
    }
}

/** 导出前磁盘预检：粗估成片大小（码率×时长）+ 临时分段余量。返回 null=够用。 */
fun exportDiskWarning(dir: File, estBytes: Long): String? {
    return try {
        val free = StatFs(dir.absolutePath).availableBytes
        val need = (estBytes * 2.2).toLong() + 64L * 1024 * 1024
        if (free >= need) null
        else "存储空间可能不够：预计需要约 ${need / 1024 / 1024}MB，当前可用 ${free / 1024 / 1024}MB。清理后再导出更稳妥。"
    } catch (_: Exception) { null }
}

/**
 * 导出前台服务：切后台/锁屏时保活 + 常驻进度通知。
 * dataSync 类型（6 小时上限，导出远用不到）；通知与应用内进度同源，
 * 完成时替换为完成通知，不叠加多条。
 */
class ExportService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "正在导出视频"
        val stage = intent?.getStringExtra(EXTRA_STAGE) ?: ExportStage.RENDER.label
        val pct = intent?.getIntExtra(EXTRA_PCT, 0) ?: 0
        val done = intent?.getBooleanExtra(EXTRA_DONE, false) ?: false
        val notif = buildNotification(title, stage, pct, done)
        if (done) {
            // 完成：先发完成通知再停服务，通知留在栏里可点开回应用
            notificationManager().notify(NOTIF_ID, notif)
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        } else {
            try {
                if (Build.VERSION.SDK_INT >= 29)
                    startForeground(NOTIF_ID, notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else startForeground(NOTIF_ID, notif)
            } catch (_: Exception) {
                // 后台启动限制等异常时降级：只发普通通知，不拖垮导出本身
                try { notificationManager().notify(NOTIF_ID, notif) } catch (_: Exception) { }
            }
        }
        return START_NOT_STICKY
    }

    private fun notificationManager() =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun buildNotification(title: String, stage: String, pct: Int, done: Boolean): Notification {
        val nm = notificationManager()
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(
                CHANNEL, "导出进度", NotificationManager.IMPORTANCE_LOW).apply {
                description = "视频导出时显示进度，切后台也不会中断"
                setShowBadge(false)
            })
        }
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        b.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(if (done) "导出完成 · 已保存到「下载」" else "$stage $pct%")
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(!done)
            .setAutoCancel(done)
        if (!done) b.setProgress(100, pct.coerceIn(0, 100), pct <= 0)
        return b.build()
    }

    companion object {
        private const val CHANNEL = "export_progress"
        private const val NOTIF_ID = 4201
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_STAGE = "stage"
        private const val EXTRA_PCT = "pct"
        private const val EXTRA_DONE = "done"

        fun update(ctx: Context, title: String, stage: ExportStage, frac: Float) {
            val i = Intent(ctx, ExportService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_STAGE, stage.label)
                putExtra(EXTRA_PCT, (frac.coerceIn(0f, 1f) * 100).toInt())
            }
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i)
                else ctx.startService(i)
            } catch (_: Exception) { /* 保活失败不影响导出本身 */ }
        }

        fun finish(ctx: Context, title: String) {
            val i = Intent(ctx, ExportService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DONE, true)
            }
            try { ctx.startService(i) } catch (_: Exception) { }
        }

        fun stop(ctx: Context) {
            try { ctx.stopService(Intent(ctx, ExportService::class.java)) } catch (_: Exception) { }
            try {
                (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .cancel(NOTIF_ID)
            } catch (_: Exception) { }
        }
    }
}
