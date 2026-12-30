package com.hands.db.desktop

import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.*
import java.awt.image.BufferedImage
import java.io.File
import java.util.Properties
import javax.imageio.ImageIO
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.swing.*
import javax.swing.border.EmptyBorder
import kotlin.concurrent.thread
import kotlin.math.*

// hANDs#dB desktop 0.1.0 — Kotlin/JVM + Swing, zero dependencies.
// PC habits: menu bar, shortcuts (Ctrl+O/E/L, Space, arrows), drag & drop,
// mouse-wheel seek, right-click preview menu, resizable split, status bar.

private val BG = Color(0, 0, 0)
private val CARD = Color(28, 28, 30)
private val FIELD = Color(44, 44, 46)
private val TXT = Color(245, 245, 247)
private val MUTED = Color(160, 160, 165)
private val ACCENT = Color(255, 45, 120)

class App {
    var song = Song()
    var style = DStyle()
    var aiMv = false
    var offset = 0.0
    var audioFile: File? = null
    var env: FloatArray? = null
    var res = 1440; var fps = 60
    var vTier = 1; var aKbps = 320
    var aiBase = ""; var aiModel = ""; var aiKey = ""; var rememberKey = false

    private var clip: Clip? = null
    private var playing = false
    var previewClock = 0.0
    private var lastTick = System.currentTimeMillis()
    @Volatile private var exporting = false
    @Volatile private var exportProc: Process? = null
    private var shownMbps = 0.0; private var shownMbMin = 0.0

    lateinit var statusLabel: JLabel
    lateinit var preview: JPanel
    lateinit var seek: JSlider
    lateinit var timeLabel: JLabel
    lateinit var linkField: JTextField
    lateinit var estimateLabel: JLabel
    lateinit var progress: JProgressBar
    lateinit var templateCombo: JComboBox<String>
    lateinit var footagePanel: JPanel
    lateinit var copyArea: JTextArea
    lateinit var audioBtn: JButton
    lateinit var removeAudioBtn: JButton
    val propsFile = File(System.getProperty("user.home"), ".hands-db-desktop.properties")
    val cacheDir = File(System.getProperty("user.home"), ".cache/hands-db-desktop")

    fun aiConfig() = AiConfig(aiBase, aiModel, aiKey)
    fun effectiveStyle() = if (aiMv) style.copy(template = 26) else style
    fun status(msg: String) { SwingUtilities.invokeLater { statusLabel.text = msg } }
    fun duration() = if (song.duration > 0) song.duration
        else (song.cues.lastOrNull()?.t ?: 0.0) + 4
    fun now(): Double {
        val c = clip
        return if (c != null && (playing || c.microsecondPosition > 0))
            c.microsecondPosition / 1e6 else previewClock
    }

    // ---------- persistence ----------
    fun loadProps() {
        if (!propsFile.exists()) return
        val p = Properties(); propsFile.inputStream().use { p.load(it) }
        style.template = p.getProperty("template", "0").toIntOrNull() ?: 0
        style.vertical = p.getProperty("vertical", "false").toBoolean()
        style.showTrans = p.getProperty("showTrans", "true").toBoolean()
        style.showSpectrum = p.getProperty("showSpectrum", "true").toBoolean()
        style.karaoke = p.getProperty("karaoke", "false").toBoolean()
        style.watermark = p.getProperty("watermark", "@hANDs_dB")
        style.fontFamily = p.getProperty("fontFamily", "0").toIntOrNull() ?: 0
        style.footageStyle = p.getProperty("footageStyle", "")
        res = p.getProperty("res", "1440").toIntOrNull() ?: 1440
        fps = p.getProperty("fps", "60").toIntOrNull() ?: 60
        vTier = p.getProperty("vTier", "1").toIntOrNull() ?: 1
        aKbps = p.getProperty("aKbps", "320").toIntOrNull() ?: 320
        aiBase = p.getProperty("aiBase", ""); aiModel = p.getProperty("aiModel", "")
        rememberKey = p.getProperty("rememberKey", "false").toBoolean()
        if (rememberKey) aiKey = p.getProperty("aiKey", "")
    }
    fun saveProps() {
        val p = Properties()
        p.setProperty("template", style.template.toString())
        p.setProperty("vertical", style.vertical.toString())
        p.setProperty("showTrans", style.showTrans.toString())
        p.setProperty("showSpectrum", style.showSpectrum.toString())
        p.setProperty("karaoke", style.karaoke.toString())
        p.setProperty("watermark", style.watermark)
        p.setProperty("fontFamily", style.fontFamily.toString())
        p.setProperty("footageStyle", style.footageStyle)
        p.setProperty("res", res.toString()); p.setProperty("fps", fps.toString())
        p.setProperty("vTier", vTier.toString()); p.setProperty("aKbps", aKbps.toString())
        p.setProperty("aiBase", aiBase); p.setProperty("aiModel", aiModel)
        p.setProperty("rememberKey", rememberKey.toString())
        if (rememberKey) p.setProperty("aiKey", aiKey)
        try { propsFile.outputStream().use { p.store(it, "hANDs#dB desktop") } } catch (_: Exception) {}
    }

    // ---------- small UI helpers ----------
    private fun label(s: String, bold: Boolean = false, size: Int = 13): JLabel =
        JLabel(s).apply {
            foreground = if (bold) TXT else MUTED
            font = Font("SansSerif", if (bold) Font.BOLD else Font.PLAIN, size)
            alignmentX = Component.LEFT_ALIGNMENT
        }
    private fun field(hint: String, value: String = ""): JTextField =
        JTextField(value).apply {
            background = FIELD; foreground = TXT; caretColor = TXT
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Color(60, 60, 64)),
                EmptyBorder(7, 10, 7, 10))
            toolTipText = hint; maximumSize = Dimension(Int.MAX_VALUE, 38)
            alignmentX = Component.LEFT_ALIGNMENT
        }
    private fun button(s: String, primary: Boolean = false, tip: String = "",
                       action: () -> Unit): JButton =
        JButton(s).apply {
            background = if (primary) ACCENT else FIELD
            foreground = Color.WHITE; isFocusPainted = true
            border = EmptyBorder(8, 14, 8, 14); toolTipText = tip
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addActionListener { action() }
        }
    private fun combo(items: Array<String>, sel: Int, action: (Int) -> Unit): JComboBox<String> =
        JComboBox(items).apply {
            selectedIndex = sel; background = FIELD; foreground = TXT
            preferredSize = Dimension(176, 36)
            maximumSize = Dimension(Int.MAX_VALUE, 36)
            alignmentX = Component.LEFT_ALIGNMENT
            addActionListener { action(selectedIndex) }
        }
    private fun check(s: String, sel: Boolean, action: (Boolean) -> Unit): JCheckBox =
        JCheckBox(s, sel).apply {
            foreground = TXT; background = CARD; isFocusPainted = true
            addActionListener { action(isSelected) }
        }
    private fun card(title: String): JPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        background = CARD; border = EmptyBorder(14, 14, 14, 14)
        alignmentX = Component.LEFT_ALIGNMENT
        add(label(title, bold = true, size = 15)); add(Box.createVerticalStrut(10))
    }
    private fun row(vararg comps: Component): JPanel = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
        background = CARD; alignmentX = Component.LEFT_ALIGNMENT
        comps.forEach { add(it) }
    }

    fun estimateMbps(): Double {
        val (w, h) = exportSize()
        val tierMul = doubleArrayOf(0.55, 1.0, 1.5, 2.2)[vTier]
        return w.toDouble() * h * fps * 0.12 / 1e6 * tierMul
    }
    fun exportSize(): Pair<Int, Int> = if (style.vertical)
        (res * 9 / 16) to res else (res * 16 / 9) to res

    /** In-place animated estimate roll (nonlinear ease-out), no UI rebuild. */
    fun refreshEstimate() {
        val targetMbps = estimateMbps()
        val targetMbMin = (targetMbps + aKbps / 1000.0) * 60 / 8
        val fromMbps = shownMbps; val fromMbMin = shownMbMin
        val start = System.currentTimeMillis()
        Timer(16, null).apply {
            addActionListener {
                val t = ((System.currentTimeMillis() - start) / 380.0).coerceIn(0.0, 1.0)
                val e = 1 - (1 - t).pow(3)
                shownMbps = fromMbps + (targetMbps - fromMbps) * e
                shownMbMin = fromMbMin + (targetMbMin - fromMbMin) * e
                estimateLabel.text = "预计 %.1f Mbps · 约 %.0f MB/分钟".format(shownMbps, shownMbMin)
                if (t >= 1.0) stop()
            }
            start()
        }
    }

    // ---------- actions ----------
    fun applySong(s: Song) {
        song = s; previewClock = 0.0
        style.footageImages = emptyList(); style.footageCredits = emptyList()
        status("已生成：${s.artist}《${s.title}》· ${s.cues.size} 行歌词" +
            if (s.cues.any { it.zh.isNotBlank() }) " · 带翻译" else "")
        preview.repaint()
        if (aiMv) ensureFootage()
    }
    fun generate() {
        val input = linkField.text.trim()
        if (input.isEmpty()) { status("先粘贴歌曲链接，或输入「歌名 歌手」"); return }
        val isLink = input.contains("http") || input.contains(".com") ||
            input.contains("163cn.tv") || input.contains("youtu.be")
        status(if (isLink) "解析中…" else "搜索中…")
        thread {
            try {
                if (isLink) {
                    val s = fetchSong(input)
                    SwingUtilities.invokeLater { applySong(s) }
                } else {
                    val candidates = searchCandidates(input)
                    SwingUtilities.invokeLater {
                        if (candidates.size <= 1) {
                            thread {
                                try {
                                    val s = if (candidates.size == 1)
                                        songFromCandidate(candidates[0]) else fetchSong(input)
                                    SwingUtilities.invokeLater { applySong(s) }
                                } catch (e: Exception) { status("解析失败：${e.message}") }
                            }
                        } else showCandidatePicker(candidates)
                    }
                }
            } catch (e: Exception) { status("解析失败：${e.message}") }
        }
    }
    /** All search candidates in a scrolling picker: cover thumbnail +
     *  title + 歌手1,歌手2_《专辑》. */
    fun showCandidatePicker(candidates: List<Candidate>) {
        val icons = HashMap<Int, ImageIcon>()
        val list = JList(candidates.toTypedArray())
        list.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                l: JList<*>, value: Any, index: Int, sel: Boolean, focus: Boolean
            ): Component {
                val c = value as Candidate
                val lbl = super.getListCellRendererComponent(l, value, index, sel, focus) as JLabel
                lbl.text = "<html><b>${c.title}</b><br><font color='#a0a0a5'>${candidateSub(c)}</font></html>"
                lbl.border = EmptyBorder(6, 8, 6, 8)
                val icon = icons[index]
                if (icon != null) lbl.icon = icon
                else if (c.coverUrl.isNotEmpty()) {
                    icons[index] = ImageIcon(BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB))
                    thread {
                        val img = loadImage(c.coverUrl.replace("3000x3000", "200x200"))
                        if (img != null) SwingUtilities.invokeLater {
                            icons[index] = ImageIcon(img.getScaledInstance(48, 48, Image.SCALE_SMOOTH))
                            list.repaint()
                        }
                    }
                }
                return lbl
            }
        }
        val dlg = JDialog(null as Frame?, "选择歌曲 · ${candidates.size} 个结果", true)
        dlg.layout = BorderLayout()
        dlg.add(JScrollPane(list), BorderLayout.CENTER)
        fun pick() {
            val c = list.selectedValue ?: return
            dlg.dispose(); status("生成中…")
            thread {
                try {
                    val s = songFromCandidate(c)
                    SwingUtilities.invokeLater { applySong(s) }
                } catch (e: Exception) { status("解析失败：${e.message}") }
            }
        }
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) { if (e.clickCount == 2) pick() }
        })
        dlg.add(button("生成选中歌曲", primary = true) { pick() }, BorderLayout.SOUTH)
        dlg.setSize(560, 560); dlg.setLocationRelativeTo(preview); dlg.isVisible = true
    }
    fun removeAudio() {
        clip?.close(); clip = null; audioFile = null; env = null; playing = false
        audioBtn.text = "打开音频"; removeAudioBtn.isVisible = false
        status("音频已移除"); preview.repaint()
    }
    fun openAudio(file: File) {
        audioFile = file
        SwingUtilities.invokeLater {
            audioBtn.text = "替换音频 · ${file.name}"
            removeAudioBtn.isVisible = true
        }
        status("音频：${file.name}（解码中…）")
        thread {
            val dur = Ffmpeg.durationSec(file)
            val wav = File(cacheDir.apply { mkdirs() }, "preview.wav")
            val ok = Ffmpeg.decodeToWav(file, wav)
            SwingUtilities.invokeLater {
                if (dur > 0) song.duration = dur
                if (ok) {
                    env = Ffmpeg.envelope(wav)
                    try {
                        clip?.close()
                        clip = AudioSystem.getClip().apply {
                            open(AudioSystem.getAudioInputStream(wav))
                        }
                    } catch (e: Exception) { clip = null }
                    status("音频已载入：${file.name} · ${"%.0f".format(duration())}s")
                } else status("音频解码失败（ffmpeg 没找到（便携包已内置，检查 ffmpeg 文件夹））：${file.name}")
                preview.repaint()
            }
        }
    }
    fun togglePlay() {
        val c = clip
        if (c != null) {
            if (playing) { c.stop(); playing = false }
            else {
                if (c.microsecondPosition >= c.microsecondLength - 100_000) c.microsecondPosition = 0
                c.start(); playing = true
            }
        } else playing = !playing
        status(if (playing) "播放中（空格暂停，←/→ 快退快进）" else "已暂停")
    }
    fun seekTo(sec: Double) {
        val t = sec.coerceIn(0.0, duration())
        previewClock = t
        clip?.microsecondPosition = (t * 1e6).toLong()
        preview.repaint()
    }
    fun ensureFootage() {
        if (song.title.isEmpty()) { status("先生成一首歌"); return }
        if (style.footageImages.isNotEmpty()) return
        status("找实景素材中…")
        thread {
            val list = realFootageImages(song, cacheDir, aiConfig(), style.footageStyle) {
                status(it)
            }
            SwingUtilities.invokeLater {
                style.footageImages = list.map { it.img }
                style.footageCredits = list.map { it.credit }
                status(if (list.isEmpty()) "实景素材没找到，换个风格或稍后再试"
                    else "实景素材 ${list.size} 段已就绪，来源见「素材来源」")
                preview.repaint()
            }
        }
    }
    fun applyFootageStyle(newStyle: String) {
        style.footageStyle = newStyle
        style.footageImages = emptyList(); style.footageCredits = emptyList()
        saveProps()
        status(if (newStyle.isEmpty()) "素材风格：按歌词自动" else "素材风格：$newStyle")
        preview.repaint()
        if (song.title.isNotEmpty()) ensureFootage()
    }
    fun showCredits() {
        val text = if (style.footageCredits.isEmpty()) "还没有素材，先找实景素材"
            else style.footageCredits.joinToString("\n\n") +
                "\n\n发布时请保留署名（CC BY 要求）。"
        val area = JTextArea(text, 12, 60).apply { lineWrap = true; wrapStyleWord = true }
        val copy = button("复制署名") {
            Toolkit.getDefaultToolkit().systemClipboard
                .setContents(StringSelection(text), null)
            status("署名已复制")
        }
        val panel = JPanel(BorderLayout(0, 8)).apply {
            add(JScrollPane(area), BorderLayout.CENTER); add(copy, BorderLayout.SOUTH)
        }
        JOptionPane.showMessageDialog(preview, panel, "素材来源", JOptionPane.PLAIN_MESSAGE)
    }

    /** AI command window: MV production commands only (same whitelist as Android). */
    fun runMvCommand(raw: String) {
        val cmd = raw.trim(); if (cmd.isEmpty()) return
        val presets = listOf("夜景霓虹", "海边日落", "雨天街道", "山野公路",
            "复古胶片", "黑白极简", "森林晨雾", "城市天台")
        when {
            cmd.contains("导出") || cmd.contains("生成视频") -> exportVideo()
            cmd.contains("播放") || cmd.contains("暂停") -> togglePlay()
            cmd.contains("换一批") || cmd.contains("换素材") || cmd.contains("重新找") -> {
                style.footageImages = emptyList(); style.footageCredits = emptyList()
                ensureFootage(); status("指令：换一批实景素材")
            }
            cmd.contains("找素材") || cmd.contains("实景") -> ensureFootage()
            cmd.contains("来源") || cmd.contains("署名") -> showCredits()
            presets.any { cmd.contains(it) || cmd.contains(it.take(2)) } ->
                applyFootageStyle(presets.first { cmd.contains(it) || cmd.contains(it.take(2)) })
            cmd.contains("风格") -> {
                val custom = cmd.substringBefore("风格").trim()
                    .removePrefix("换").removePrefix("用").removePrefix("要").trim()
                if (custom.isNotEmpty()) applyFootageStyle(custom)
                else status("指令：说清风格，如「老城区黄昏风格」")
            }
            cmd.contains("字幕大") || cmd.contains("歌词大") || cmd.contains("字大") -> {
                style.fontScale = (style.fontScale + 0.1f).coerceAtMost(1.5f)
                preview.repaint(); status("指令：歌词字号加大")
            }
            cmd.contains("字幕小") || cmd.contains("歌词小") || cmd.contains("字小") -> {
                style.fontScale = (style.fontScale - 0.1f).coerceAtLeast(0.7f)
                preview.repaint(); status("指令：歌词字号减小")
            }
            cmd.contains("频谱") -> {
                style.showSpectrum = !cmd.contains("关"); saveProps(); preview.repaint()
                status("指令：频谱${if (style.showSpectrum) "开" else "关"}")
            }
            cmd.contains("翻译") -> {
                style.showTrans = !cmd.contains("关"); saveProps(); preview.repaint()
                status("指令：翻译${if (style.showTrans) "开" else "关"}")
            }
            cmd.contains("逐字") -> {
                style.karaoke = !cmd.contains("关"); saveProps(); preview.repaint()
                status("指令：逐字${if (style.karaoke) "开" else "关"}")
            }
            cmd.contains("竖屏") -> {
                style.vertical = true; res = 1920; fps = 60; saveProps()
                refreshEstimate(); preview.repaint(); status("指令：竖屏 9:16")
            }
            cmd.contains("横屏") -> {
                style.vertical = false; res = 1440; fps = 60; saveProps()
                refreshEstimate(); preview.repaint(); status("指令：横屏 2K60")
            }
            cmd.contains("水印") -> {
                style.watermark = cmd.substringAfter("水印").trim()
                    .removePrefix("改成").removePrefix("换成").trim()
                saveProps(); preview.repaint(); status("指令：水印 ${style.watermark}")
            }
            cmd.contains("提前") -> { offset -= 0.2; preview.repaint(); status("指令：歌词提前 0.2s") }
            cmd.contains("延后") || cmd.contains("推迟") -> {
                offset += 0.2; preview.repaint(); status("指令：歌词延后 0.2s")
            }
            aiConfig().valid -> {
                status("指令理解中…")
                thread {
                    val action = try {
                        aiChat(aiConfig(),
                            "Map this MV production command to exactly ONE token from: " +
                            "export, play, refetch, credits, bigger-lyrics, smaller-lyrics, " +
                            "spectrum-on, spectrum-off, portrait, landscape, style:<custom style words>, none. " +
                            "Command: $cmd\nOutput only the token.")?.trim() ?: "none"
                    } catch (e: Exception) { "none" }
                    SwingUtilities.invokeLater {
                        when {
                            action.startsWith("style:") ->
                                applyFootageStyle(action.removePrefix("style:").trim())
                            action == "export" -> exportVideo()
                            action == "play" -> togglePlay()
                            action == "refetch" -> runMvCommand("换一批素材")
                            action == "credits" -> showCredits()
                            action == "bigger-lyrics" -> runMvCommand("字幕大一点")
                            action == "smaller-lyrics" -> runMvCommand("字幕小一点")
                            action == "spectrum-on" -> runMvCommand("开频谱")
                            action == "spectrum-off" -> runMvCommand("关频谱")
                            action == "portrait" -> runMvCommand("竖屏")
                            action == "landscape" -> runMvCommand("横屏")
                            else -> status("只支持 MV 制作指令：换素材、夜景风格、字幕大一点、横屏、导出…")
                        }
                    }
                }
            }
            else -> status("只支持 MV 制作指令：换素材、夜景风格、字幕大一点、横屏、导出…")
        }
    }

    fun exportVideo() {
        if (exporting) { status("正在导出，先取消再来"); return }
        if (song.title.isEmpty()) { status("先生成一首歌"); return }
        val audio = audioFile
        if (audio == null) { status("先打开本地音频（Ctrl+O 或拖进来），链接只生成画面和歌词"); return }
        if (!Ffmpeg.available()) { status("没找到 ffmpeg（便携包已内置，检查 ffmpeg 文件夹）"); return }
        val chooser = JFileChooser().apply {
            selectedFile = File("${song.artist} - ${song.title}.mp4")
            dialogTitle = "导出视频"
        }
        if (chooser.showSaveDialog(preview) != JFileChooser.APPROVE_OPTION) return
        val out = chooser.selectedFile
        val (w, h) = exportSize()
        val dur = duration()
        val mbps = estimateMbps()
        exporting = true
        progress.isVisible = true; progress.value = 0
        status("导出中 ${w}×$h ${fps}fps · ${"%.1f".format(mbps)} Mbps…")
        thread {
            try {
                val cmd = listOf(Ffmpeg.bin("ffmpeg"), "-y", "-v", "error",
                    "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", "${w}x$h", "-r", fps.toString(),
                    "-i", "-",
                    "-i", audio.absolutePath,
                    "-map", "0:v", "-map", "1:a",
                    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-preset", "medium",
                    "-b:v", "${(mbps * 1000).roundToInt()}k",
                    "-maxrate", "${(mbps * 1200).roundToInt()}k",
                    "-bufsize", "${(mbps * 2000).roundToInt()}k",
                    "-c:a", "aac", "-b:a", "${aKbps}k",
                    "-af", "afade=t=in:st=0:d=0.8,afade=t=out:st=${max(0.0, dur - 1.2)}:d=1.2",
                    "-t", dur.toString(), "-movflags", "+faststart",
                    out.absolutePath)
                val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
                exportProc = proc
                val frame = BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR)
                val total = (dur * fps).roundToInt()
                val bytes = ByteArray(w * h * 3)
                proc.outputStream.buffered(1 shl 20).use { os ->
                    for (i in 0 until total) {
                        if (!exporting) break
                        val t = i.toDouble() / fps
                        val g = frame.createGraphics()
                        val fade = min(1.0, min(t / 0.8, (dur - t) / 1.2)).coerceIn(0.0, 1.0)
                        drawFrame(g, w, h, song, t, offset, effectiveStyle(), env, fade.toFloat())
                        g.dispose()
                        val data = (frame.raster.dataBuffer as java.awt.image.DataBufferByte).data
                        System.arraycopy(data, 0, bytes, 0, bytes.size)
                        os.write(bytes)
                        if (i % fps == 0) SwingUtilities.invokeLater {
                            progress.value = (i * 100 / max(1, total))
                            status("导出中 ${i * 100 / max(1, total)}% · ${w}×$h ${fps}fps")
                        }
                    }
                }
                val code = proc.waitFor()
                SwingUtilities.invokeLater {
                    progress.isVisible = false
                    status(if (code == 0 && out.exists())
                        "导出完成：${out.absolutePath}（${out.length() / 1024 / 1024} MB）"
                        else "导出失败或已取消（ffmpeg 退出码 $code）")
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    progress.isVisible = false; status("导出失败：${e.message}")
                }
            } finally { exporting = false; exportProc = null }
        }
    }
    fun cancelExport() {
        exporting = false
        exportProc?.destroy()
        status("已取消导出")
    }
    fun saveCover(w: Int, h: Int, name: String) {
        if (song.title.isEmpty()) { status("先生成一首歌"); return }
        val chooser = JFileChooser().apply {
            selectedFile = File("${song.title}-$name.png"); dialogTitle = "保存封面"
        }
        if (chooser.showSaveDialog(preview) != JFileChooser.APPROVE_OPTION) return
        thread {
            ImageIO.write(drawCover(song, w, h, style), "png", chooser.selectedFile)
            status("封面已保存：${chooser.selectedFile.absolutePath}")
        }
    }
    fun aiCopy() {
        if (song.title.isEmpty()) { status("先生成一首歌"); return }
        status("AI 文案生成中…")
        thread {
            try {
                val copy = pollinationsCopy(song, aiConfig())
                SwingUtilities.invokeLater {
                    copyArea.text = copy; status("文案已生成（带曲风介绍）")
                }
            } catch (e: Exception) { status("文案失败：${e.message}") }
        }
    }
    fun importPlaylist() {
        val input = JOptionPane.showInputDialog(preview,
            "粘贴公开歌单链接（网易云 / QQ / Spotify）", "导入歌单", JOptionPane.PLAIN_MESSAGE)
            ?: return
        status("歌单导入中…")
        thread {
            try {
                val (name, tracks) = fetchPlaylist(input)
                SwingUtilities.invokeLater {
                    val list = JList(tracks.map { "${it.title} — ${it.artist}" }.toTypedArray())
                    val dlg = JDialog(null as Frame?, "歌单：$name（${tracks.size} 首）", true)
                    dlg.layout = BorderLayout()
                    dlg.add(JScrollPane(list), BorderLayout.CENTER)
                    dlg.add(button("生成选中歌曲", primary = true) {
                        val i = list.selectedIndex
                        if (i >= 0) {
                            linkField.text = "${tracks[i].title} ${tracks[i].artist}"
                            dlg.dispose(); generate()
                        }
                    }, BorderLayout.SOUTH)
                    dlg.setSize(520, 480); dlg.setLocationRelativeTo(preview); dlg.isVisible = true
                }
            } catch (e: Exception) { status("歌单导入失败：${e.message}") }
        }
    }
    fun aiSettings() {
        val baseF = field("https://api.openai.com/v1", aiBase)
        val modelF = field("gpt-4o-mini", aiModel)
        val keyF = JPasswordField(aiKey).apply {
            background = FIELD; foreground = TXT
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Color(60, 60, 64)), EmptyBorder(7, 10, 7, 10))
        }
        val remember = JCheckBox("记住 Key（明文存本机配置文件，默认不存）", rememberKey)
            .apply { foreground = TXT; background = CARD }
        val panel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS); background = CARD
            border = EmptyBorder(12, 12, 12, 12)
            add(label("自定义 OpenAI 兼容接口，只用于歌词分析与文案，绝不生成图片。留空用免费接口。"))
            add(Box.createVerticalStrut(8)); add(label("Base URL", bold = true)); add(baseF)
            add(Box.createVerticalStrut(6)); add(label("模型", bold = true)); add(modelF)
            add(Box.createVerticalStrut(6)); add(label("API Key", bold = true)); add(keyF)
            add(Box.createVerticalStrut(6)); add(remember)
        }
        val r = JOptionPane.showConfirmDialog(preview, panel, "AI 接口设置",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
        if (r == JOptionPane.OK_OPTION) {
            aiBase = baseF.text.trim(); aiModel = modelF.text.trim()
            aiKey = String(keyF.password).trim(); rememberKey = remember.isSelected
            saveProps()
            status(if (aiConfig().valid) "AI 接口已保存：$aiModel" else "AI 接口未填全，仍用免费接口")
        }
    }

    // ---------- layout ----------
    fun buildMainPanel(): JPanel {
        loadProps()
        val root = JPanel(BorderLayout())
        root.background = BG

        // preview (center)
        preview = object : JPanel() {
            override fun paintComponent(g: Graphics) {
                super.paintComponent(g)
                val g2 = g as Graphics2D
                g2.color = BG; g2.fillRect(0, 0, width, height)
                val (ew, eh) = exportSize()
                val scale = min(width.toDouble() / ew, height.toDouble() / eh)
                val pw = (ew * scale).roundToInt(); val ph = (eh * scale).roundToInt()
                val x = (width - pw) / 2; val y = (height - ph) / 2
                val img = BufferedImage(pw.coerceAtLeast(2), ph.coerceAtLeast(2),
                    BufferedImage.TYPE_INT_RGB)
                val ig = img.createGraphics()
                drawFrame(ig, img.width, img.height, song, now(), offset, effectiveStyle(), env)
                ig.dispose()
                g2.drawImage(img, x, y, null)
            }
        }.apply {
            background = BG; isFocusable = true
            toolTipText = "点击播放/暂停 · 滚轮快退快进 · 右键菜单 · 拖入音频/歌词文件"
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    requestFocusInWindow()
                    if (SwingUtilities.isLeftMouseButton(e)) togglePlay()
                }
                override fun mousePressed(e: MouseEvent) { if (e.isPopupTrigger) popup(e) }
                override fun mouseReleased(e: MouseEvent) { if (e.isPopupTrigger) popup(e) }
                fun popup(e: MouseEvent) {
                    JPopupMenu().apply {
                        add(JMenuItem("播放/暂停 (空格)").apply { addActionListener { togglePlay() } })
                        add(JMenuItem("打开音频 (Ctrl+O)").apply { addActionListener { pickAudio() } })
                        add(JMenuItem("导出视频 (Ctrl+E)").apply { addActionListener { exportVideo() } })
                        add(JMenuItem("素材来源").apply { addActionListener { showCredits() } })
                        show(e.component, e.x, e.y)
                    }
                }
            })
            addMouseWheelListener { e -> seekTo(now() - e.wheelRotation * 2.0) }
            transferHandler = object : TransferHandler() {
                override fun canImport(s: TransferSupport) =
                    s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
                override fun importData(s: TransferSupport): Boolean {
                    @Suppress("UNCHECKED_CAST")
                    val files = s.transferable.getTransferData(DataFlavor.javaFileListFlavor)
                        as List<File>
                    files.firstOrNull()?.let { dropFile(it) }
                    return true
                }
            }
        }
        seek = JSlider(0, 1000, 0).apply {
            background = BG; toolTipText = "拖动进度"
            addChangeListener {
                if (valueIsAdjusting) seekTo(duration() * value / 1000.0)
            }
        }
        timeLabel = label("0:00 / 0:00")
        val transport = JPanel(BorderLayout(10, 0)).apply {
            background = BG; border = EmptyBorder(6, 12, 6, 12)
            add(button("▶ / ❚❚", tip = "播放/暂停（空格）") { togglePlay() }, BorderLayout.WEST)
            add(seek, BorderLayout.CENTER); add(timeLabel, BorderLayout.EAST)
        }
        val center = JPanel(BorderLayout()).apply {
            background = BG; add(preview, BorderLayout.CENTER)
            add(transport, BorderLayout.SOUTH)
        }

        // controls (left)
        val controls = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS); background = BG
            border = EmptyBorder(12, 12, 12, 12)
        }
        val titleRow = row(
            JLabel("hANDs#dB").apply {
                foreground = TXT; font = Font("SansSerif", Font.BOLD, 24)
            },
            label("桌面版 0.1.0"))
        titleRow.background = BG
        controls.add(titleRow); controls.add(Box.createVerticalStrut(8))

        val modeRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply { background = BG }
        val genBtn = button("生成", primary = true) { setMode(false) }
        val mvBtn = button("AI MV") { setMode(true) }
        modeRow.add(genBtn); modeRow.add(mvBtn)
        modeRow.alignmentX = Component.LEFT_ALIGNMENT
        controls.add(modeRow); controls.add(Box.createVerticalStrut(10))
        // keep references for mode styling
        modeButtons = genBtn to mvBtn

        val songCard = card("歌曲")
        songCard.add(label("支持网易云 QQ Spotify Apple YouTube"))
        linkField = field("粘贴网易云/QQ/Spotify/Apple/YouTube 链接，或输入「歌名 歌手」后回车")
        linkField.addActionListener { generate() }
        songCard.add(linkField); songCard.add(Box.createVerticalStrut(8))
        audioBtn = button("打开音频", tip = "Ctrl+O，也可拖进窗口") { pickAudio() }
        removeAudioBtn = button("✕", tip = "移除音频") { removeAudio() }
        removeAudioBtn.isVisible = false
        songCard.add(row(
            button("生成", primary = true, tip = "回车") { generate() },
            button("清空") { linkField.text = "" },
            audioBtn, removeAudioBtn,
            button("导入歌单") { importPlaylist() }))
        controls.add(songCard); controls.add(Box.createVerticalStrut(10))

        val layoutCard = card("版式与画面")
        templateCombo = combo(arrayOf("经典大封面", "黑胶", "居中", "Apple Music"),
            listOf(0, 1, 2, 12).indexOf(style.template).coerceAtLeast(0)) { i ->
            style.template = listOf(0, 1, 2, 12)[i]; saveProps(); preview.repaint()
        }
        layoutCard.add(label("模板")); layoutCard.add(templateCombo)
        layoutCard.add(Box.createVerticalStrut(6))
        layoutCard.add(row(
            button("横屏 · 2K60") {
                style.vertical = false; res = 1440; fps = 60; saveProps()
                refreshEstimate(); preview.repaint()
            },
            button("竖屏 · 9:16") {
                style.vertical = true; res = 1920; fps = 60; saveProps()
                refreshEstimate(); preview.repaint()
            }))
        layoutCard.add(row(
            check("翻译", style.showTrans) { style.showTrans = it; saveProps(); preview.repaint() },
            check("频谱", style.showSpectrum) { style.showSpectrum = it; saveProps(); preview.repaint() },
            check("逐字", style.karaoke) { style.karaoke = it; saveProps(); preview.repaint() }))
        layoutCard.add(label("歌词字体"))
        layoutCard.add(combo(arrayOf("黑体", "宋体", "等宽", "圆体"), style.fontFamily) {
            style.fontFamily = it; saveProps(); preview.repaint()
        })
        layoutCard.add(Box.createVerticalStrut(6))
        layoutCard.add(label("水印 / 钩子文案"))
        val wmField = field("水印", style.watermark)
        wmField.addActionListener { style.watermark = wmField.text; saveProps(); preview.repaint() }
        layoutCard.add(wmField)
        val hookField = field("钩子文案（可空）", style.hook)
        hookField.addActionListener { style.hook = hookField.text; saveProps(); preview.repaint() }
        layoutCard.add(hookField)
        layoutCard.add(Box.createVerticalStrut(6))
        layoutCard.add(label("歌词偏移（秒，正数延后）"))
        val offSpinner = JSpinner(SpinnerNumberModel(0.0, -5.0, 5.0, 0.1)).apply {
            maximumSize = Dimension(140, 36); alignmentX = Component.LEFT_ALIGNMENT
            addChangeListener { offset = (value as Number).toDouble(); preview.repaint() }
        }
        layoutCard.add(offSpinner)
        controls.add(layoutCard); controls.add(Box.createVerticalStrut(10))

        footagePanel = card("AI MV · 实景素材")
        footagePanel.add(label("真实图片/视频混剪，按歌词和曲风找素材，绝不生成图片"))
        val presets = arrayOf("按歌词自动", "夜景霓虹", "海边日落", "雨天街道",
            "山野公路", "复古胶片", "黑白极简", "森林晨雾", "城市天台")
        footagePanel.add(combo(presets,
            presets.indexOf(style.footageStyle).coerceAtLeast(0)) { i ->
            applyFootageStyle(if (i == 0) "" else presets[i])
        })
        val styleField = field("自定义风格，如：老城区黄昏 / desert road")
        footagePanel.add(styleField)
        footagePanel.add(row(
            button("应用自定义风格") { applyFootageStyle(styleField.text.trim()) },
            button("找实景素材") { ensureFootage() },
            button("换一批") {
                style.footageImages = emptyList(); style.footageCredits = emptyList()
                ensureFootage()
            },
            button("素材来源") { showCredits() }))
        footagePanel.add(Box.createVerticalStrut(6))
        footagePanel.add(label("AI 指令（只认 MV 制作指令）", bold = true))
        val cmdField = field("如：换海边素材 / 字幕大一点 / 横屏 / 导出")
        cmdField.addActionListener { runMvCommand(cmdField.text); cmdField.text = "" }
        footagePanel.add(cmdField)
        footagePanel.add(row(button("执行指令", primary = true) {
            runMvCommand(cmdField.text); cmdField.text = ""
        }))
        footagePanel.add(label("可说：换一批素材、夜景风格、复古一点、字幕大一点、关频谱、" +
            "横屏/竖屏、水印 @xxx、歌词提前、素材来源、播放、导出"))
        footagePanel.isVisible = false
        controls.add(footagePanel); controls.add(Box.createVerticalStrut(10))

        val exportCard = card("导出")
        exportCard.add(label("画质 / 帧率"))
        exportCard.add(row(
            combo(arrayOf("720p", "1080p", "2K", "4K"),
                listOf(720, 1080, 1440, 2160).indexOf(res).coerceAtLeast(0)) { i ->
                res = listOf(720, 1080, 1440, 2160)[i]; saveProps(); refreshEstimate()
            },
            combo(arrayOf("30 fps", "60 fps"), if (fps == 60) 1 else 0) { i ->
                fps = if (i == 1) 60 else 30; saveProps(); refreshEstimate()
            }))
        exportCard.add(label("视频码率 / 音频码率"))
        exportCard.add(row(
            combo(arrayOf("流畅", "主流", "高码率", "极致"), vTier) {
                vTier = it; saveProps(); refreshEstimate()
            },
            combo(arrayOf("192k", "256k", "320k"),
                listOf(192, 256, 320).indexOf(aKbps).coerceAtLeast(0)) { i ->
                aKbps = listOf(192, 256, 320)[i]; saveProps(); refreshEstimate()
            }))
        estimateLabel = label("预计 — Mbps")
        exportCard.add(estimateLabel)
        progress = JProgressBar(0, 100).apply {
            isVisible = false; maximumSize = Dimension(Int.MAX_VALUE, 14)
            alignmentX = Component.LEFT_ALIGNMENT
        }
        exportCard.add(progress)
        exportCard.add(row(
            button("导出视频", primary = true, tip = "Ctrl+E") { exportVideo() },
            button("取消") { cancelExport() }))
        controls.add(exportCard); controls.add(Box.createVerticalStrut(10))

        val coverCard = card("封面与文案")
        coverCard.add(row(
            button("保存横屏封面 1280×800") { saveCover(1280, 800, "cover-1280x800") },
            button("保存竖屏封面 1080×1440") { saveCover(1080, 1440, "cover-1080x1440") },
            button("保存竖屏封面 1080×1920") { saveCover(1080, 1920, "cover-1080x1920") }))
        coverCard.add(row(
            button("AI 生成文案（带曲风介绍）") { aiCopy() },
            button("复制文案") {
                Toolkit.getDefaultToolkit().systemClipboard
                    .setContents(StringSelection(copyArea.text), null)
                status("文案已复制")
            },
            button("AI 接口设置") { aiSettings() }))
        copyArea = JTextArea(8, 30).apply {
            background = FIELD; foreground = TXT; lineWrap = true; wrapStyleWord = true
            border = EmptyBorder(8, 10, 8, 10)
        }
        coverCard.add(JScrollPane(copyArea).apply {
            maximumSize = Dimension(Int.MAX_VALUE, 190)
            alignmentX = Component.LEFT_ALIGNMENT
        })
        controls.add(coverCard)

        val scroll = JScrollPane(controls).apply {
            border = null; background = BG
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            verticalScrollBar.unitIncrement = 18
            preferredSize = Dimension(430, 800)
        }
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, scroll, center).apply {
            dividerLocation = 440; background = BG; border = null
        }
        root.add(split, BorderLayout.CENTER)

        statusLabel = label("粘贴链接生成，或拖入音频文件。快捷键：Ctrl+O 打开音频 · Ctrl+E 导出 · Ctrl+L 链接框 · 空格播放 · ←/→ 快退快进")
        val statusBar = JPanel(BorderLayout()).apply {
            background = CARD; border = EmptyBorder(6, 12, 6, 12)
            add(statusLabel, BorderLayout.CENTER)
        }
        root.add(statusBar, BorderLayout.SOUTH)

        // shortcuts (window-wide, but Space/arrows only when not typing)
        val im = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
        val am = root.actionMap
        fun bind(key: String, name: String, action: () -> Unit) {
            im.put(KeyStroke.getKeyStroke(key), name)
            am.put(name, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent) { action() }
            })
        }
        bind("ctrl O", "open") { pickAudio() }
        bind("ctrl E", "export") { exportVideo() }
        bind("ctrl L", "link") { linkField.requestFocusInWindow(); linkField.selectAll() }
        bind("F1", "help") { showShortcuts() }
        fun typing() = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            .focusOwner is JTextField || KeyboardFocusManager
            .getCurrentKeyboardFocusManager().focusOwner is JTextArea
        bind("SPACE", "play") { if (!typing()) togglePlay() }
        bind("LEFT", "back") { if (!typing()) seekTo(now() - 5) }
        bind("RIGHT", "fwd") { if (!typing()) seekTo(now() + 5) }

        // playback ticker
        Timer(33, null).apply {
            addActionListener {
                val t = System.currentTimeMillis()
                if (playing && clip == null) {
                    previewClock += (t - lastTick) / 1000.0
                    if (previewClock >= duration()) { previewClock = duration(); playing = false }
                }
                lastTick = t
                val cur = now(); val dur = duration()
                if (!seek.valueIsAdjusting && dur > 0)
                    seek.value = (cur / dur * 1000).roundToInt().coerceIn(0, 1000)
                timeLabel.text = "${fmt(cur)} / ${fmt(dur)}"
                if (playing) preview.repaint()
            }
            start()
        }
        refreshEstimate()
        return root
    }
    private var modeButtons: Pair<JButton, JButton>? = null
    fun setMode(mv: Boolean) {
        aiMv = mv
        footagePanel.isVisible = mv
        templateCombo.isEnabled = !mv
        modeButtons?.let { (g, m) ->
            g.background = if (mv) FIELD else ACCENT
            m.background = if (mv) ACCENT else FIELD
        }
        status(if (mv) "AI MV：实景混剪，按歌词和曲风找真实素材，不生成图片"
            else "生成：粘贴链接一键生成歌词视频")
        preview.repaint()
        if (mv && song.title.isNotEmpty()) ensureFootage()
    }
    fun pickAudio() {
        val chooser = JFileChooser().apply { dialogTitle = "打开本地音频" }
        if (chooser.showOpenDialog(preview) == JFileChooser.APPROVE_OPTION)
            openAudio(chooser.selectedFile)
    }
    fun dropFile(file: File) {
        when (file.extension.lowercase()) {
            "mp3", "wav", "flac", "m4a", "aac", "ogg", "opus" -> openAudio(file)
            "lrc", "srt", "txt" -> thread {
                try {
                    val cues = importLyrics(file.readText(), duration())
                    SwingUtilities.invokeLater {
                        song.cues = cues.toMutableList()
                        status("歌词已导入：${file.name} · ${cues.size} 行")
                        preview.repaint()
                    }
                } catch (e: Exception) { status("歌词导入失败：${e.message}") }
            }
            "jpg", "jpeg", "png", "webp" -> thread {
                val img = try { ImageIO.read(file) } catch (e: Exception) { null }
                SwingUtilities.invokeLater {
                    if (img != null) { song.cover = img; status("封面已载入：${file.name}") }
                    preview.repaint()
                }
            }
            else -> status("不支持拖入这种文件：${file.name}")
        }
    }
    fun showShortcuts() {
        JOptionPane.showMessageDialog(preview,
            "Ctrl+O 打开音频\nCtrl+E 导出视频\nCtrl+L 聚焦链接框（回车生成）\n" +
            "空格 播放/暂停\n← / → 快退/快进 5 秒\n滚轮在预览上快退快进\n" +
            "拖放：音频、歌词（.lrc/.srt/.txt）、封面图直接拖进预览\nF1 本帮助",
            "快捷键", JOptionPane.PLAIN_MESSAGE)
    }
    private fun fmt(sec: Double): String {
        val s = sec.roundToInt().coerceAtLeast(0)
        return "${s / 60}:${"%02d".format(s % 60)}"
    }
}

fun demoSong(): Song {
    val cover = BufferedImage(800, 800, BufferedImage.TYPE_INT_RGB)
    val g = cover.createGraphics()
    g.paint = GradientPaint(0f, 0f, Color(255, 45, 120), 800f, 800f, Color(40, 20, 90))
    g.fillRect(0, 0, 800, 800)
    g.color = Color(255, 255, 255, 60)
    for (i in 0..7) g.fillOval(90 + i * 85, 560 - i * 55, 130, 130)
    g.color = Color.WHITE; g.font = Font("SansSerif", Font.BOLD, 92)
    g.drawString("Silver", 70, 250); g.drawString("Lines", 70, 355)
    g.dispose()
    return Song(
        title = "Silver Lines", artist = "ANOTR", album = "Withness",
        cover = cover, duration = 214.0,
        cues = mutableListOf(
            Cue(0.0, "Silver lines fall from your eyes", "银线从你眼里落下来"),
            Cue(4.0, "Don't run away from me tonight", "今晚别从我身边跑开"),
            Cue(8.0, "We were dancing in the neon light", "我们在霓虹里跳舞"),
            Cue(12.0, "Hold on, hold on to the feeling", "抓住，抓住这种感觉"),
            Cue(16.0, "Silver lines, silver lines", "银线，银线")))
}

fun main(args: Array<String>) {
    if (args.contains("--screenshot")) {
        System.setProperty("java.awt.headless", "true")
        val app = App()
        val panel = app.buildMainPanel()
        app.song = demoSong()
        app.previewClock = 5.0
        panel.setSize(1360, 860)
        panel.doLayout()
        // deep layout so children get real bounds
        fun layoutAll(c: Component) {
            if (c is Container) { c.doLayout(); c.components.forEach { layoutAll(it) } }
        }
        layoutAll(panel)
        val img = BufferedImage(1360, 860, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        panel.paint(g); g.dispose()
        val outDir = File(args.getOrNull(args.indexOf("--screenshot") + 1) ?: ".")
        outDir.mkdirs()
        ImageIO.write(img, "png", File(outDir, "desktop-ui.png"))
        val frame = BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB)
        val fg = frame.createGraphics()
        drawFrame(fg, 1280, 720, app.song, 5.0, 0.0, app.style, null)
        fg.dispose()
        ImageIO.write(frame, "png", File(outDir, "desktop-frame.png"))
        println("screenshots written to ${outDir.absolutePath}")
        kotlin.system.exitProcess(0)
    }
    SwingUtilities.invokeLater {
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
        catch (_: Exception) {}
        val app = App()
        val frame = JFrame("hANDs#dB — 歌词视频生成器（桌面版 0.1.0）")
        frame.defaultCloseOperation = JFrame.EXIT_ON_CLOSE
        frame.contentPane = app.buildMainPanel()
        frame.jMenuBar = JMenuBar().apply {
            add(JMenu("文件").apply {
                add(JMenuItem("打开音频…").apply {
                    accelerator = KeyStroke.getKeyStroke("ctrl O")
                    addActionListener { app.pickAudio() }
                })
                add(JMenuItem("导入歌单…").apply { addActionListener { app.importPlaylist() } })
                addSeparator()
                add(JMenuItem("导出视频…").apply {
                    accelerator = KeyStroke.getKeyStroke("ctrl E")
                    addActionListener { app.exportVideo() }
                })
                add(JMenuItem("保存横屏封面").apply {
                    addActionListener { app.saveCover(1280, 800, "cover-1280x800") }
                })
                add(JMenuItem("保存竖屏封面").apply {
                    addActionListener { app.saveCover(1080, 1440, "cover-1080x1440") }
                })
                addSeparator()
                add(JMenuItem("退出").apply { addActionListener { frame.dispose() } })
            })
            add(JMenu("视图").apply {
                add(JMenuItem("生成模式").apply { addActionListener { app.setMode(false) } })
                add(JMenuItem("AI MV 模式").apply { addActionListener { app.setMode(true) } })
            })
            add(JMenu("设置").apply {
                add(JMenuItem("AI 接口…").apply { addActionListener { app.aiSettings() } })
            })
            add(JMenu("帮助").apply {
                add(JMenuItem("快捷键").apply {
                    accelerator = KeyStroke.getKeyStroke("F1")
                    addActionListener { app.showShortcuts() }
                })
                add(JMenuItem("关于").apply {
                    addActionListener {
                        JOptionPane.showMessageDialog(frame,
                            "hANDs#dB 桌面版 0.1.0\n粘贴歌曲链接，一键生成歌词视频。\n" +
                            "AI MV 用真实图片/视频混剪，绝不生成图片。\n" +
                            "导出ffmpeg 没找到（便携包已内置，检查 ffmpeg 文件夹）。",
                            "关于", JOptionPane.PLAIN_MESSAGE)
                    }
                })
            })
        }
        frame.setSize(1360, 860)
        frame.setLocationRelativeTo(null)
        frame.isVisible = true
        app.linkField.requestFocusInWindow()
    }
}
