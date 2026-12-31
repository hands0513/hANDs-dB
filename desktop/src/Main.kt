package com.hands.db.desktop

import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.*
import java.awt.geom.RoundRectangle2D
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

// hANDs#dB desktop 0.1.6 — Kotlin/JVM + Swing + ONNX Runtime (AI align).
// Full parity with the Android app (same tabs, sections, labels, order and
// defaults), adapted to PC habits: left nav rail, pinned center preview,
// scrolling control column, menu bar, shortcuts, drag & drop, wheel seek,
// right-click preview menu, status bar. Flat premium UI: pure black, dark
// gray large-radius cards, white bold text/icons, no gradients/shadows/
// borders, one rose accent. Every switch animates nonlinearly in place —
// no full-screen refresh. Core logic is reused from Core.kt / AiFootage.kt
// (fetchSong, searchCandidates, fetchPlaylist, importLyrics, exportSRT/LRC,
// translateCues, pollinationsCopy, realFootageImages, Ffmpeg); waveform
// align / merge-translation / draft JSON / default titles / MV commands are
// ported from the Android sources.

private const val VERSION = "0.1.5.9"

// ---------- palette (appearance: 0 follow system, 1 dark, 2 light) ----------
object Pal {
    var appearance = 1 // 1 dark default, pure black (same as Android)
    val dark: Boolean get() = when (appearance) {
        2 -> false
        0 -> {
            val c = UIManager.getColor("Panel.background")
            c == null || (0.299 * c.red + 0.587 * c.green + 0.114 * c.blue) < 128
        }
        else -> true
    }
    val bg get() = if (dark) Color(0, 0, 0) else Color(242, 242, 247)
    val card get() = if (dark) Color(30, 30, 30) else Color(255, 255, 255)
    val inset get() = if (dark) Color(38, 38, 38) else Color(240, 240, 242)
    val insetHover get() = if (dark) Color(52, 52, 52) else Color(228, 228, 232)
    val text get() = if (dark) Color(245, 245, 247) else Color(28, 28, 30)
    val muted get() = if (dark) Color(160, 160, 165) else Color(110, 110, 118)
    // Color schemes: flat pure-black/white base never changes, only the
    // single accent follows the scheme (buttons, sliders, nav, handles).
    val schemeNames = listOf("经典黑白", "玫红", "迪斯科绿", "深蓝", "薄荷",
        "葡萄", "暖橙", "樱花粉", "柠檬黄", "电光青",
        "靛蓝", "孔雀蓝", "珊瑚", "琥珀", "青柠",
        "玫瑰", "天蓝", "紫罗兰", "翡翠", "石墨")
    val darkAccents = listOf(Color(255,255,255), Color(255,90,140),
        Color(30,215,96), Color(125,184,255), Color(94,234,190), Color(196,168,255),
        Color(255,176,102), Color(255,183,197), Color(250,224,90), Color(80,225,255),
        Color(148,163,255), Color(94,200,216), Color(255,150,130), Color(251,191,36),
        Color(190,242,100), Color(253,164,175), Color(125,211,252), Color(216,180,254),
        Color(110,231,183), Color(209,213,219))
    val lightAccents = listOf(Color(28,28,30), Color(225,29,72),
        Color(18,160,70), Color(37,99,235), Color(13,148,120), Color(124,58,237),
        Color(234,88,12), Color(219,39,119), Color(202,138,4), Color(8,145,178),
        Color(79,70,229), Color(14,116,144), Color(234,88,60), Color(180,83,9),
        Color(101,163,13), Color(190,18,60), Color(2,132,199), Color(147,51,234),
        Color(5,150,105), Color(75,85,99))
    var schemeIdx = 0
    val accent get() = (if (dark) darkAccents else lightAccents)[schemeIdx.coerceIn(0, schemeNames.lastIndex)]
    val primary get() = accent
    val onPrimary get() = if ((0.299*accent.red + 0.587*accent.green + 0.114*accent.blue) / 255 > 0.45)
        Color(0, 0, 0) else Color(255, 255, 255)
    val rose get() = if (schemeIdx == 0) Color(255, 45, 120) else accent
    var radius = 20
    var fontScale = 1f
}
fun uiFont(size: Float, bold: Boolean = false): Font =
    Font("SansSerif", if (bold) Font.BOLD else Font.PLAIN, (size * Pal.fontScale).roundToInt().coerceAtLeast(10))
fun lerpColor(a: Color, b: Color, t: Float): Color {
    val f = t.coerceIn(0f, 1f)
    return Color(
        (a.red + (b.red - a.red) * f).roundToInt(),
        (a.green + (b.green - a.green) * f).roundToInt(),
        (a.blue + (b.blue - a.blue) * f).roundToInt(),
        (a.alpha + (b.alpha - a.alpha) * f).roundToInt())
}
fun easeOut(t: Float): Float { val u = 1f - t.coerceIn(0f, 1f); return 1f - u * u * u }
fun easeOvershoot(t: Float): Float {
    val u = t.coerceIn(0f, 1f) - 1f; val s = 1.2f
    return 1f + u * u * ((s + 1f) * u + s)
}
/** Flubber-style damped spring settle (native reimplementation, zero deps). */
fun easeSpring(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return if (x >= 1f) 1f else (1.0 - kotlin.math.exp(-6.5 * x) * kotlin.math.cos(9.0 * x)).toFloat()
}
fun easeSmoother(t: Float): Float {
    val x = t.coerceIn(0f, 1f); return x * x * x * (x * (x * 6f - 15f) + 10f)
}
/** Volume-preserving squash for a travelling capsule: (wScale, hScale). */
fun flubberSquash(velocity: Float): Pair<Float, Float> {
    val v = minOf(kotlin.math.abs(velocity), 3f) / 3f
    val w = 1f + 0.16f * v
    return w to (1f / kotlin.math.sqrt(w))
}
/** Professional color helpers: harmony partners + tonal scale of an accent. */
fun shiftHue(c: Color, deg: Float): Color {
    val hsb = Color.RGBtoHSB(c.red, c.green, c.blue, null)
    return Color.getHSBColor((hsb[0] + deg / 360f + 1f) % 1f, hsb[1], hsb[2])
}
fun harmonyColors(accent: Color): List<Pair<String, Color>> = listOf(
    "邻近" to shiftHue(accent, -32f), "主色" to accent, "邻近" to shiftHue(accent, 32f),
    "互补" to shiftHue(accent, 180f), "三色" to shiftHue(accent, 120f), "三色" to shiftHue(accent, 240f))
fun tonalColors(accent: Color): List<Color> {
    val hsb = Color.RGBtoHSB(accent.red, accent.green, accent.blue, null)
    return listOf(0.45f, 0.7f, 1f, 0.72f, 0.45f).mapIndexed { i, f ->
        when {
            i < 2 -> Color.getHSBColor(hsb[0], hsb[1], (hsb[2] * f).coerceIn(0f, 1f))
            i > 2 -> Color.getHSBColor(hsb[0], (hsb[1] * f).coerceIn(0f, 1f), hsb[2])
            else -> accent
        }
    }
}

/** Nonlinear in-place animation driver (16ms Swing timer). */
class Anim(private val durMs: Int, private val ease: (Float) -> Float = ::easeOut,
           private val done: (() -> Unit)? = null, private val update: (Float) -> Unit) {
    private val start = System.currentTimeMillis()
    private val timer = Timer(16, null)
    init {
        timer.addActionListener {
            val t = ((System.currentTimeMillis() - start).toFloat() / durMs).coerceIn(0f, 1f)
            update(ease(t))
            if (t >= 1f) { timer.stop(); done?.invoke() }
        }
        timer.start()
    }
    fun cancel() = timer.stop()
}

fun Graphics2D.aa() {
    setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
}
fun Graphics2D.roundFill(x: Float, y: Float, w: Float, h: Float, r: Float, c: Color) {
    color = c; fill(RoundRectangle2D.Float(x, y, w, h, r * 2, r * 2))
}

// ---------- flat custom components (hover/press animated) ----------
open class FlatButton(text: String, var primary: Boolean = false, tip: String = "",
                      private val onClick: () -> Unit) : JComponent() {
    var label = text
        set(v) { field = v; repaint() }
    private var hover = 0f; private var press = 0f
    private var hoverAnim: Anim? = null; private var pressAnim: Anim? = null
    init {
        isOpaque = false; toolTipText = tip.ifEmpty { null }
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        font = uiFont(14.5f, true)
        preferredSize = Dimension(max(64, getFontMetrics(font).stringWidth(text) + 36), 46)
        maximumSize = Dimension(Int.MAX_VALUE, 46)
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) = animHover(1f)
            override fun mouseExited(e: MouseEvent) { animHover(0f); animPress(0f) }
            override fun mousePressed(e: MouseEvent) = animPress(1f)
            override fun mouseReleased(e: MouseEvent) {
                animPress(0f)
                if (contains(e.point) && isEnabled) onClick()
            }
        })
    }
    private fun animHover(to: Float) {
        hoverAnim?.cancel(); val from = hover
        hoverAnim = Anim(180) { hover = from + (to - from) * it; repaint() }
    }
    private fun animPress(to: Float) {
        pressAnim?.cancel(); val from = press
        pressAnim = Anim(if (to > press) 110 else 260, if (to > press) ::easeOut else ::easeOvershoot) {
            press = from + (to - from) * it; repaint()
        }
    }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        val shrink = press * 3f
        val base = if (primary) Pal.primary else Pal.inset
        val hov = if (primary) lerpColor(Pal.primary, Pal.rose, 0.14f) else Pal.insetHover
        var fill = lerpColor(base, hov, hover)
        if (!isEnabled) fill = lerpColor(fill, Pal.bg, 0.55f)
        g2.roundFill(shrink, shrink, width - shrink * 2, height - shrink * 2,
            min(Pal.radius, height / 2).toFloat(), fill)
        g2.font = font
        g2.color = if (primary) Pal.onPrimary else Pal.text
        if (!isEnabled) g2.color = Pal.muted
        val fm = g2.fontMetrics
        g2.drawString(label, (width - fm.stringWidth(label)) / 2,
            (height - fm.height) / 2 + fm.ascent)
    }
}

class SmallButton(text: String, tip: String = "", onClick: () -> Unit) :
    FlatButton(text, false, tip, onClick) {
    init {
        font = uiFont(13.5f, true)
        preferredSize = Dimension(max(52, getFontMetrics(font).stringWidth(text) + 30), 40)
        maximumSize = Dimension(Int.MAX_VALUE, 40)
    }
}

fun flatLabel(s: String, size: Float = 14f, bold: Boolean = false, muted: Boolean = false): JLabel =
    JLabel(s).apply {
        font = uiFont(size, bold); foreground = if (muted) Pal.muted else Pal.text
        alignmentX = Component.LEFT_ALIGNMENT
    }
fun fieldLabel(s: String): JLabel = flatLabel(s.uppercase(), 11f, true, true).apply {
    border = EmptyBorder(14, 2, 6, 0)
}
fun wrapLabel(s: String, size: Float = 12.5f, muted: Boolean = true): JLabel =
    JLabel("<html><body style='width:380px'>$s</body></html>").apply {
        font = uiFont(size); foreground = if (muted) Pal.muted else Pal.text
        alignmentX = Component.LEFT_ALIGNMENT
    }

open class CardPanel : JPanel() {
    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
        border = EmptyBorder(20, 20, 20, 20)
        alignmentX = Component.LEFT_ALIGNMENT
    }
    override fun getMaximumSize(): Dimension =
        Dimension(Int.MAX_VALUE, preferredSize.height)
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), Pal.radius.toFloat(), Pal.card)
        super.paintComponent(g)
    }
    fun gap(h: Int = 10) { add(Box.createVerticalStrut(h)) }
}

/** Rounded text field with placeholder; focus lightens in place. */
open class FlatField(placeholder: String, value: String = "") : JTextField(value) {
    var hint = placeholder
    private var focusF = 0f; private var anim: Anim? = null
    init {
        isOpaque = false; border = EmptyBorder(10, 16, 10, 16)
        font = uiFont(15f); foreground = Pal.text; caretColor = Pal.rose
        selectionColor = Pal.rose; selectedTextColor = Color.WHITE
        preferredSize = Dimension(200, 48); maximumSize = Dimension(Int.MAX_VALUE, 48)
        alignmentX = Component.LEFT_ALIGNMENT
        addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = animTo(1f)
            override fun focusLost(e: FocusEvent) = animTo(0f)
        })
    }
    private fun animTo(to: Float) {
        anim?.cancel(); val from = focusF
        anim = Anim(200) { focusF = from + (to - from) * it; repaint() }
    }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 14f,
            lerpColor(Pal.inset, Pal.insetHover, focusF))
        super.paintComponent(g)
        if (text.isEmpty() && hint.isNotEmpty()) {
            g2.font = font; g2.color = Pal.muted
            g2.drawString(hint, 16, (height - g2.fontMetrics.height) / 2 + g2.fontMetrics.ascent)
        }
    }
}
class FlatPassword(placeholder: String, value: String = "") : JPasswordField(value) {
    var hint = placeholder
    init {
        isOpaque = false; border = EmptyBorder(10, 16, 10, 16)
        font = uiFont(15f); foreground = Pal.text; caretColor = Pal.rose
        preferredSize = Dimension(200, 48); maximumSize = Dimension(Int.MAX_VALUE, 48)
        alignmentX = Component.LEFT_ALIGNMENT
    }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 14f, Pal.inset)
        super.paintComponent(g)
        if (password.isEmpty() && hint.isNotEmpty()) {
            g2.font = font; g2.color = Pal.muted
            g2.drawString(hint, 16, (height - g2.fontMetrics.height) / 2 + g2.fontMetrics.ascent)
        }
    }
}

/** Link input with in-field clear (✕), shown only when non-empty (Android parity). */
class ClearableField(placeholder: String, value: String, onClear: () -> Unit) : JPanel(BorderLayout(6, 0)) {
    val field = FlatField(placeholder, value)
    private val clearBtn = SmallButton("✕", "清空") {
        field.text = ""; onClear(); field.requestFocusInWindow(); refresh()
    }
    init {
        isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, 48)
        add(field, BorderLayout.CENTER); add(clearBtn, BorderLayout.EAST)
        field.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent?) = refresh()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent?) = refresh()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent?) = refresh()
        })
        refresh()
    }
    fun refresh() { clearBtn.isVisible = field.text.isNotEmpty(); revalidate(); repaint() }
}

/** iOS-style segmented control: custom-painted sliding thumb, nonlinear. */
class Segmented(labels: List<String>, selected: Int, tip: String = "",
                private val onPick: (Int) -> Unit) : JComponent() {
    var labels = labels
    var selected = selected.coerceIn(0, labels.size - 1); private set
    private var thumbX = selected.toFloat()
    private var anim: Anim? = null
    private var hoverIdx = -1
    private var thumbVel = 0f; private var dragging = false
    private var downX = 0; private var dragMoved = false
    private var lastFrac = selected.toFloat(); private var lastMs = 0L
    init {
        isOpaque = false; toolTipText = tip.ifEmpty { null }
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        font = uiFont(13.5f, true)
        preferredSize = Dimension(320, 42); maximumSize = Dimension(Int.MAX_VALUE, 42)
        alignmentX = Component.LEFT_ALIGNMENT
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                dragging = true; dragMoved = false; downX = e.x
                anim?.cancel(); lastFrac = thumbX; lastMs = System.currentTimeMillis()
            }
            override fun mouseReleased(e: MouseEvent) {
                dragging = false
                val i = if (dragMoved) thumbX.roundToInt().coerceIn(0, labels.size - 1)
                    else (e.x * labels.size / max(1, width)).coerceIn(0, labels.size - 1)
                pick(i, fire = true)
            }
            override fun mouseExited(e: MouseEvent) { hoverIdx = -1; repaint() }
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                hoverIdx = (e.x * labels.size / max(1, width)).coerceIn(0, labels.size - 1); repaint()
            }
            override fun mouseDragged(e: MouseEvent) {
                if (!dragging) return
                if (abs(e.x - downX) > 6) dragMoved = true
                if (dragMoved) {
                    val segW = width.toFloat() / labels.size
                    var f = e.x / segW - 0.5f
                    val maxF = (labels.size - 1).toFloat()
                    if (f < 0f) f *= 0.35f else if (f > maxF) f = maxF + (f - maxF) * 0.35f
                    val now = System.currentTimeMillis()
                    val dt = max(1L, now - lastMs) / 1000f
                    thumbVel = (f - lastFrac) / dt * 0.45f
                    lastFrac = f; lastMs = now
                    thumbX = f; repaint()
                }
            }
        })
    }
    fun pick(i: Int, fire: Boolean) {
        if (i == selected && thumbX == i.toFloat()) { if (fire) onPick(i); return }
        selected = i
        anim?.cancel(); val from = thumbX
        var prev = from; var prevMs = System.currentTimeMillis()
        anim = Anim(380, ::easeSpring, done = { thumbVel = 0f; repaint() }) {
            thumbX = from + (i - from) * it
            val now = System.currentTimeMillis()
            thumbVel = (thumbX - prev) / (max(1L, now - prevMs) / 1000f) * 0.45f
            prev = thumbX; prevMs = now
            repaint()
        }
        if (fire) onPick(i)
    }
    fun setSilently(i: Int) = pick(i, fire = false)
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 21f, Pal.inset)
        val segW = width.toFloat() / labels.size
        val (sqW, sqH) = flubberSquash(thumbVel)
        val tw = (segW - 6f) * sqW; val th = (height - 6f) * sqH
        g2.roundFill(thumbX * segW + segW / 2 - tw / 2, height / 2f - th / 2, tw, th, th / 2, Pal.primary)
        g2.font = font; val fm = g2.fontMetrics
        labels.forEachIndexed { i, s ->
            g2.color = when {
                abs(thumbX - i) < 0.5f -> Pal.onPrimary
                i == hoverIdx -> Pal.text
                else -> Pal.muted
            }
            val tw = fm.stringWidth(s)
            g2.drawString(s, (i * segW + (segW - tw) / 2).toInt(),
                (height - fm.height) / 2 + fm.ascent)
        }
    }
}

/** Animated switch (rose when on). */
class FlatSwitch(initial: Boolean, tip: String = "", private val onChange: (Boolean) -> Unit) : JComponent() {
    var on = initial; private set
    private var f = if (initial) 1f else 0f
    private var anim: Anim? = null
    init {
        isOpaque = false; toolTipText = tip.ifEmpty { null }
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        preferredSize = Dimension(54, 32); maximumSize = Dimension(54, 32)
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = set(!on, fire = true)
        })
    }
    fun set(v: Boolean, fire: Boolean) {
        on = v; anim?.cancel(); val from = f; val to = if (v) 1f else 0f
        anim = Anim(360, ::easeSpring) { f = from + (to - from) * it; repaint() }
        if (fire) onChange(v)
    }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), height / 2f,
            lerpColor(Pal.insetHover, Pal.rose, f.coerceIn(0f, 1f)))
        val d = height - 6f
        val stretch = kotlin.math.sin(f.coerceIn(0f, 1f) * Math.PI).toFloat() * 7f
        val x = 3f + (width - d - 6f) * f.coerceIn(0f, 1f) - stretch * f.coerceIn(0f, 1f)
        g2.color = Color.WHITE
        g2.fill(java.awt.geom.RoundRectangle2D.Float(x, 3f, d + stretch, d, d, d))
    }
}

fun switchRow(label: String, value: Boolean, tip: String = "", onChange: (Boolean) -> Unit): JPanel {
    val row = JPanel(BorderLayout(10, 0)).apply {
        isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, 48); preferredSize = Dimension(320, 48)
    }
    row.add(flatLabel(label, 15f), BorderLayout.CENTER)
    row.add(FlatSwitch(value, tip, onChange), BorderLayout.EAST)
    return row
}

/** Picture-element tile: on = white tile/black glyph, off = gray (Android parity). */
class ElementTile(icon: String, label: String, initial: Boolean,
                  private val onChange: (Boolean) -> Unit) : JComponent() {
    var on = initial; private set
    private var f = if (initial) 1f else 0f
    private var press = 0f
    private var anim: Anim? = null; private var pressAnim: Anim? = null
    private val icon = icon; private val label = label
    init {
        isOpaque = false; toolTipText = label
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        preferredSize = Dimension(96, 68); maximumSize = Dimension(Int.MAX_VALUE, 68)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = animPress(1f)
            override fun mouseReleased(e: MouseEvent) {
                animPress(0f)
                if (contains(e.point)) set(!on, fire = true)
            }
            override fun mouseExited(e: MouseEvent) = animPress(0f)
        })
    }
    private fun animPress(to: Float) {
        pressAnim?.cancel(); val from = press
        pressAnim = Anim(if (to > press) 110 else 260,
            if (to > press) ::easeOut else ::easeOvershoot) { press = from + (to - from) * it; repaint() }
    }
    fun set(v: Boolean, fire: Boolean) {
        on = v; anim?.cancel(); val from = f; val to = if (v) 1f else 0f
        anim = Anim(320, ::easeOvershoot) { f = from + (to - from) * it; repaint() }
        if (fire) onChange(v)
    }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        val shrink = press * 3f
        val fill = lerpColor(Pal.inset, Pal.primary, f.coerceIn(0f, 1f))
        g2.roundFill(shrink, shrink, width - shrink * 2, height - shrink * 2, 18f, fill)
        val fg = lerpColor(Pal.muted, Pal.onPrimary, f.coerceIn(0f, 1f))
        g2.color = fg
        g2.font = uiFont(20f, true)
        var fm = g2.fontMetrics
        g2.drawString(icon, (width - fm.stringWidth(icon)) / 2, height / 2 - 2)
        g2.font = uiFont(13f, true); fm = g2.fontMetrics
        g2.drawString(label, (width - fm.stringWidth(label)) / 2, height / 2 + 22)
    }
}

fun elementTiles(items: List<Triple<String, String, Pair<Boolean, (Boolean) -> Unit>>>): JPanel {
    val grid = JPanel(GridLayout(0, 4, 8, 8)).apply {
        isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
    }
    items.forEach { (icon, label, state) -> grid.add(ElementTile(icon, label, state.first, state.second)) }
    return grid
}

/** Inline animated slider (desktop): label + track + rolling value. */
class SliderRow(label: String, value: Float, private val min: Float, private val maxV: Float,
                private val fmt: (Float) -> String, tip: String = "",
                private val onChange: (Float) -> Unit) : JPanel(BorderLayout(12, 0)) {
    var value = value.coerceIn(min, maxV); private set
    private var shown = this.value
    private var anim: Anim? = null
    private val valueLabel = flatLabel(fmt(this.value), 13.5f, true, true)
    private val track = object : JComponent() {
        init {
            isOpaque = false; cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            preferredSize = Dimension(180, 36)
            val ma = object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) = drag(e)
                override fun mouseDragged(e: MouseEvent) = drag(e)
                fun drag(e: MouseEvent) {
                    val f = ((e.x - 12f) / max(1f, width - 24f)).coerceIn(0f, 1f)
                    setValue(min + f * (maxV - min), fire = true, animate = false)
                }
            }
            addMouseListener(ma); addMouseMotionListener(ma)
        }
        override fun paintComponent(g: Graphics) {
            val g2 = g as Graphics2D; g2.aa()
            val f = ((shown - min) / (maxV - min)).coerceIn(0f, 1f)
            val cy = height / 2f
            g2.roundFill(12f, cy - 3f, width - 24f, 6f, 3f, Pal.insetHover)
            g2.roundFill(12f, cy - 3f, (width - 24f) * f, 6f, 3f, Pal.rose)
            val tx = 12f + (width - 24f) * f
            g2.color = Color.WHITE
            g2.fill(java.awt.geom.Ellipse2D.Float(tx - 11f, cy - 11f, 22f, 22f))
        }
    }
    init {
        isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, 44); toolTipText = tip.ifEmpty { null }
        add(flatLabel(label, 14.5f).apply { preferredSize = Dimension(86, 36) }, BorderLayout.WEST)
        add(track, BorderLayout.CENTER)
        valueLabel.preferredSize = Dimension(64, 36)
        valueLabel.horizontalAlignment = SwingConstants.RIGHT
        add(valueLabel, BorderLayout.EAST)
    }
    fun setValue(v: Float, fire: Boolean, animate: Boolean = true) {
        value = v.coerceIn(min, maxV)
        if (animate) {
            anim?.cancel(); val from = shown
            anim = Anim(300) {
                shown = from + (value - from) * it
                valueLabel.text = fmt(shown); track.repaint()
            }
        } else {
            shown = value; valueLabel.text = fmt(shown); track.repaint()
        }
        if (fire) onChange(value)
    }
}

/** Accordion section card: header + animated expand/collapse in place. */
class Section(val key: String, icon: String, title: String, summary: String,
              startOpen: Boolean, private val onToggle: (Section, Boolean) -> Unit) : CardPanel() {
    val body = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
        alignmentX = Component.LEFT_ALIGNMENT
    }
    var open = startOpen; private set
    private var chevAngle = if (startOpen) 90f else 0f
    private var anim: Anim? = null
    val summaryLabel = flatLabel(summary, 12.5f, false, true)
    private val chevron = object : JComponent() {
        init { isOpaque = false; preferredSize = Dimension(26, 34) }
        override fun paintComponent(g: Graphics) {
            val g2 = g as Graphics2D; g2.aa()
            g2.translate(width / 2.0, height / 2.0)
            g2.rotate(Math.toRadians(chevAngle.toDouble()))
            g2.font = uiFont(22f); g2.color = Pal.muted
            val fm = g2.fontMetrics
            g2.drawString("›", -fm.stringWidth("›") / 2, fm.ascent / 2 - 2)
        }
    }
    init {
        val head = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 44)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            toolTipText = "展开/折叠"
        }
        val left = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply { isOpaque = false }
        left.add(flatLabel(icon, 19f, true))
        val num = title.substringBefore(" ·").trim()
        val name = title.substringAfter("·", title).trim()
        if (num.length == 1 && num[0].isDigit()) left.add(flatLabel(num, 13f, true, true))
        left.add(flatLabel(name, 17f, true))
        head.add(left, BorderLayout.WEST)
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 4)).apply { isOpaque = false }
        right.add(summaryLabel); right.add(chevron)
        head.add(right, BorderLayout.EAST)
        head.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = setOpen(!open, notify = true)
        })
        add(head)
        add(body)
        body.isVisible = startOpen
    }
    fun setSummary(s: String) { summaryLabel.text = s }
    fun setOpen(target: Boolean, notify: Boolean) {
        if (open == target) return
        open = target
        anim?.cancel()
        val fromAngle = chevAngle; val toAngle = if (target) 90f else 0f
        if (target) {
            body.isVisible = true
            body.maximumSize = Dimension(Int.MAX_VALUE, 0)
            body.preferredSize = Dimension(10, 0)
            revalidate()
            val targetH = body.getPreferredSize().height // measured below via layout
            val natural = measureBody()
            anim = Anim(360, ::easeOvershoot) { f ->
                chevAngle = fromAngle + (toAngle - fromAngle) * f; chevron.repaint()
                val h = (natural * f.coerceIn(0f, 1f)).roundToInt()
                body.preferredSize = Dimension(10, h)
                body.maximumSize = Dimension(Int.MAX_VALUE, h)
                revalidate(); repaint()
            }
            // settle to natural size after animation
            Timer(380, null).apply {
                isRepeats = false
                addActionListener {
                    if (open) {
                        body.preferredSize = null
                        body.maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
                        revalidate(); repaint()
                    }
                }
                start()
            }
        } else {
            val startH = body.height.coerceAtLeast(measureBody())
            anim = Anim(300) { f ->
                chevAngle = fromAngle + (toAngle - fromAngle) * f; chevron.repaint()
                val h = (startH * (1f - f.coerceIn(0f, 1f))).roundToInt()
                body.preferredSize = Dimension(10, h)
                body.maximumSize = Dimension(Int.MAX_VALUE, h)
                revalidate(); repaint()
            }
            Timer(320, null).apply {
                isRepeats = false
                addActionListener {
                    if (!open) {
                        body.isVisible = false
                        body.preferredSize = null
                        body.maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
                        revalidate(); repaint()
                    }
                }
                start()
            }
        }
        if (notify) onToggle(this, target)
    }
    private fun measureBody(): Int {
        val w = (width - 40).coerceAtLeast(200)
        body.setSize(w, 10000)
        var h = 0
        for (c in body.components) {
            val ps = c.preferredSize
            h += ps.height
        }
        return h.coerceAtLeast(40)
    }
}

/** Picker entry row: icon + label + current value + chevron (Android parity). */
class PickerEntry(icon: String, label: String, value: String, tip: String = "",
                  private val onOpen: (PickerEntry) -> Unit) : JPanel(BorderLayout(10, 0)) {
    val valueLabel = flatLabel(value, 14f, false, true)
    private var hover = 0f; private var anim: Anim? = null
    init {
        isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, 58); preferredSize = Dimension(320, 58)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        toolTipText = tip.ifEmpty { label }
        val iconLbl = flatLabel(icon, 15f, true).apply {
            horizontalAlignment = SwingConstants.CENTER
            preferredSize = Dimension(38, 38)
        }
        add(iconLbl, BorderLayout.WEST)
        add(flatLabel(label, 15f), BorderLayout.CENTER)
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 8)).apply { isOpaque = false }
        right.add(valueLabel); right.add(flatLabel("›", 22f, false, true))
        add(right, BorderLayout.EAST)
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) = animHover(1f)
            override fun mouseExited(e: MouseEvent) = animHover(0f)
            override fun mouseClicked(e: MouseEvent) = onOpen(this@PickerEntry)
        })
    }
    private fun animHover(to: Float) {
        anim?.cancel(); val from = hover
        anim = Anim(180) { hover = from + (to - from) * it; repaint() }
    }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        if (hover > 0.01f) g2.roundFill(0f, 2f, width.toFloat(), height - 4f, 16f,
            lerpColor(Pal.card, Pal.inset, hover))
        super.paintComponent(g)
    }
}

fun rowOf(vararg comps: Component, gap: Int = 8): JPanel =
    object : JPanel(FlowLayout(FlowLayout.LEFT, gap, 4)) {
        override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)
    }.apply {
        isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
        comps.forEach { add(it) }
    }
fun colOf(vararg comps: Component): JPanel = object : JPanel() {
    override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)
}.apply {
    layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
    alignmentX = Component.LEFT_ALIGNMENT
    comps.forEach { add(it) }
}

/** Scroll content that always tracks viewport width (no right-edge clipping). */
open class ScrollablePanel : JPanel(), Scrollable {
    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(r: Rectangle, o: Int, d: Int) = 22
    override fun getScrollableBlockIncrement(r: Rectangle, o: Int, d: Int) = 220
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
}
fun scrollOf(content: JComponent): JScrollPane = JScrollPane(content).apply {
    border = null; isOpaque = false; viewport.isOpaque = true
    viewport.background = Pal.bg
    horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
    verticalScrollBar.unitIncrement = 22
    verticalScrollBar.preferredSize = Dimension(8, 0)
}

// ---------- Android template / font catalogues (verbatim) ----------
val templateCats = listOf(
    "经典" to listOf(Triple("▧", "大封面", 0), Triple("◉", "黑胶", 1), Triple("◎", "居中", 2)),
    "Folia" to listOf(
        Triple("浮", "浮名", 3), Triple("流", "流光", 4), Triple("泡", "群唱", 5),
        Triple("散", "心象", 6), Triple("阶", "云阶", 7), Triple("齿", "时计", 8),
        Triple("彩", "凝彩", 9), Triple("籁", "商籁", 10), Triple("火", "花火", 11)),
    "Apple Music" to listOf(Triple("▧", "模糊封面", 12)),
    "动态排版" to listOf(
        Triple("巨", "巨字", 13), Triple("⌨", "打字机", 14), Triple("霓", "霓虹", 15),
        Triple("B", "Brat", 17), Triple("墙", "文字墙", 18), Triple("记", "备忘录", 19)),
    "氛围手绘" to listOf(
        Triple("码", "代码雨", 20), Triple("粉", "粉笔", 21), Triple("蜡", "蜡笔", 22)),
    "频谱" to listOf(Triple("≋", "频谱黑胶", 16), Triple("环", "频谱环", 23)),
    "热门" to listOf(Triple("▶", "播放器卡", 24), Triple("∞", "Canvas 循环", 25)),
    "原创" to listOf(
        Triple("舞", "波形舞台", 27), Triple("星", "圆点星云", 28),
        Triple("镜", "镜像剧场", 29), Triple("极", "极光幕", 30),
        Triple("拍", "拍立得", 31), Triple("FM", "电台调频", 32),
        Triple("自", "自定义版式", 33), Triple("夜", "深蓝夜幕", 34), Triple("海", "夜海 dB", 35), Triple("紫", "紫夜卡片", 36))
    // AI MV (26) is NOT a template: it has its own tab.
)
/** Spectrum styles (Android parity): id -> icon/label/sub for the picker. */
val spectrumStyles = listOf(
    Triple("柱", "经典柱", "底部柱 + 环形柱"),
    Triple("镜", "镜像柱", "上下 / 内外镜像"),
    Triple("波", "波形线", "平滑波形 + 填充"),
    Triple("点", "圆点", "柱顶圆点"),
    Triple("阶", "阶梯块", "量化堆叠块"),
    Triple("霓", "霓虹线", "发光波形线"),
    Triple("渐", "双色渐变柱", "封面双色渐变"),
    Triple("环", "环形波点", "波点环 / 点波"))
val footageTransitions = listOf("自动轮换", "淡入淡出", "缩放", "平移", "滑动", "模糊")
data class FontOpt(val label: String, val id: Int, val sample: String)
val fontCats = listOf(
    "中文" to listOf(
        FontOpt("黑体", 0, "歌词 Aa"), FontOpt("宋体", 1, "歌词 Aa"),
        FontOpt("等宽", 2, "歌词 Aa"), FontOpt("圆体", 3, "歌词 Aa"),
        FontOpt("手写", 4, "歌词 Aa"), FontOpt("窄体", 5, "歌词 Aa")),
    "English" to listOf(
        FontOpt("Sans", 10, "Lyrics Aa"), FontOpt("Serif", 11, "Lyrics Aa"),
        FontOpt("Mono", 12, "Lyrics Aa"), FontOpt("Rounded", 13, "Lyrics Aa"),
        FontOpt("Cursive", 14, "Lyrics Aa"), FontOpt("Condensed", 15, "Lyrics Aa")),
    "日本語" to listOf(
        FontOpt("ゴシック", 20, "歌詞あア"), FontOpt("明朝", 21, "歌詞あア"),
        FontOpt("丸ゴシック", 22, "歌詞あア"), FontOpt("等幅", 23, "歌詞あア")),
    "한국어" to listOf(
        FontOpt("고딕", 30, "가사 Aa"), FontOpt("명조", 31, "가사 Aa"),
        FontOpt("둥근고딕", 32, "가사 Aa"), FontOpt("고정폭", 33, "가사 Aa"))
)
val footagePresets = listOf("夜景霓虹", "海边日落", "雨天街道", "山野公路",
    "复古胶片", "黑白极简", "森林晨雾", "城市天台",
    "人像写真", "动漫插画", "街头纪实", "建筑空间",
    "自然风光", "抽象纹理", "赛博朋克", "水墨国风",
    "油画艺术", "星空宇宙")
val tabNames = listOf("生成", "歌单", "AI MV", "封面", "社区", "我的设置")
val tabIcons = listOf("♪", "☰", "▶", "▧", "◎", "⚙")

/** Waveform canvas: envelope bars or lyric timeline, click/drag seek. */
class WaveCanvas(private val app: App) : JComponent() {
    init {
        isOpaque = false; cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        toolTipText = "点击/拖动跳转"
        preferredSize = Dimension(400, 76); maximumSize = Dimension(Int.MAX_VALUE, 76)
        alignmentX = Component.LEFT_ALIGNMENT
        val ma = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = seek(e)
            override fun mouseDragged(e: MouseEvent) = seek(e)
            fun seek(e: MouseEvent) {
                val dur = app.previewDuration()
                if (dur > 0) app.seekTo((e.x.toDouble() / max(1, width) * dur).coerceIn(0.0, dur))
            }
        }
        addMouseListener(ma); addMouseMotionListener(ma)
    }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 14f, Pal.inset)
        val dur = app.previewDuration()
        if (dur <= 0) {
            g2.font = uiFont(13f); g2.color = Pal.muted
            g2.drawString("生成歌曲后可直接预览，点击进度跳转", 16, height / 2 + 5)
            return
        }
        val playT = app.now(); val frac = (playT / dur).coerceIn(0.0, 1.0)
        val tr = app.trimRangeNow()
        if (app.isTrimmed()) { // dim the cut head/tail, rose handles at the cut points
            g2.color = Color(0, 0, 0, 150)
            g2.fillRect(0, 0, (tr.start / dur * width).toInt(), height)
            g2.fillRect((tr.end / dur * width).toInt(), 0, width, height)
            g2.color = Pal.rose
            g2.fillRect((tr.start / dur * width).toInt() - 1, 0, 3, height)
            g2.fillRect((tr.end / dur * width).toInt() - 1, 0, 3, height)
        }
        val env = app.env
        if (env == null || env.isEmpty()) {
            val cy = height / 2f
            g2.roundFill(12f, cy - 2f, width - 24f, 4f, 2f, Pal.insetHover)
            g2.roundFill(12f, cy - 2f, (width - 24f) * frac.toFloat(), 4f, 2f, Pal.rose)
            g2.color = Color(Pal.rose.red, Pal.rose.green, Pal.rose.blue, 150)
            for (c in app.song.cues) {
                val x = 12f + (width - 24f) * ((c.t + app.offset) / dur).toFloat()
                g2.fillRect(x.toInt(), (cy - 8).toInt(), 2, 16)
            }
            val px = 12f + (width - 24f) * frac.toFloat()
            g2.color = Pal.text
            g2.fill(java.awt.geom.Ellipse2D.Float(px - 7f, cy - 7f, 14f, 14f))
            g2.color = Pal.rose
            g2.fill(java.awt.geom.Ellipse2D.Float(px - 3f, cy - 3f, 6f, 6f))
            return
        }
        val step = 6f; val barW = 3.5f
        val n = (width / step).toInt().coerceAtLeast(1)
        for (i in 0 until n) {
            val idx = (i.toFloat() / n * env.size).toInt().coerceIn(0, env.size - 1)
            val h = max(4f, env[idx] * height * 1.7f)
            val x = i * step + (step - barW) / 2
            g2.color = if (i.toFloat() / n <= frac) Pal.rose
                else Color(Pal.text.red, Pal.text.green, Pal.text.blue, 105)
            g2.fill(RoundRectangle2D.Float(x, (height - h) / 2, barW, h, barW, barW))
        }
        g2.color = Color(Pal.rose.red, Pal.rose.green, Pal.rose.blue, 170)
        for (c in app.song.cues) {
            val x = ((c.t + app.offset) / dur * width).toFloat()
            g2.fillRect(x.toInt(), (height * 0.14f).toInt(), 1, (height * 0.72f).toInt())
        }
        val px = (frac * width).toFloat()
        g2.color = Pal.text; g2.fillRect(px.toInt() - 1, 0, 3, height)
    }
}


/** Video-editor trim timeline: waveform/lyric ticks, dimmed cut head/tail,
 *  big draggable handles, selection frame, labels, playhead. Drag handle
 *  to trim, drag middle to move window, click outside to seek. */
class TrimTimeline(private val app: App) : JComponent() {
    private val handleW = 26f
    private var dragMode = 0; private var downX = 0; private var moved = false
    private var downStart = 0.0; private var downEnd = 0.0
    init {
        isOpaque = false
        toolTipText = "拖两端把手剪切 · 拖中间移动 · 点击跳转"
        preferredSize = Dimension(400, 104); maximumSize = Dimension(Int.MAX_VALUE, 104)
        minimumSize = Dimension(200, 104); alignmentX = Component.LEFT_ALIGNMENT
        val ma = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                val dur = app.previewDuration(); if (dur <= 0) return
                val tr = app.trimRangeNow()
                downX = e.x; downStart = tr.start; downEnd = tr.end; moved = false
                dragMode = when {
                    abs(e.x - xOf(tr.start)) <= handleW * 1.15f -> 1
                    abs(e.x - xOf(tr.end)) <= handleW * 1.15f -> 2
                    e.x >= xOf(tr.start) && e.x <= xOf(tr.end) -> 3
                    else -> 0
                }
                cursor = Cursor.getPredefinedCursor(
                    if (dragMode == 1 || dragMode == 2) Cursor.E_RESIZE_CURSOR
                    else if (dragMode == 3) Cursor.MOVE_CURSOR else Cursor.HAND_CURSOR)
            }
            override fun mouseDragged(e: MouseEvent) {
                val dur = app.previewDuration(); if (dur <= 0 || dragMode == 0) return
                if (abs(e.x - downX) > 4) moved = true
                val t = tOf(e.x)
                when (dragMode) {
                    1 -> app.applyTrim(t.coerceIn(0.0, downEnd - 1.0), downEnd)
                    2 -> app.applyTrim(downStart, t.coerceIn(downStart + 1.0, dur))
                    3 -> {
                        val len = downEnd - downStart
                        val ns = (downStart + (t - tOf(downX))).coerceIn(0.0, max(0.0, dur - len))
                        app.applyTrim(ns, ns + len)
                    }
                }
                repaint()
            }
            override fun mouseReleased(e: MouseEvent) {
                if (!moved && app.previewDuration() > 0) app.seekTo(tOf(e.x))
                dragMode = 0; repaint()
            }
            override fun mouseMoved(e: MouseEvent) {
                val dur = app.previewDuration(); if (dur <= 0) return
                val tr = app.trimRangeNow()
                cursor = Cursor.getPredefinedCursor(when {
                    abs(e.x - xOf(tr.start)) <= handleW * 1.15f ||
                        abs(e.x - xOf(tr.end)) <= handleW * 1.15f -> Cursor.E_RESIZE_CURSOR
                    e.x >= xOf(tr.start) && e.x <= xOf(tr.end) -> Cursor.MOVE_CURSOR
                    else -> Cursor.HAND_CURSOR
                })
            }
        }
        addMouseListener(ma); addMouseMotionListener(ma)
    }
    private fun xOf(t: Double): Float {
        val dur = app.previewDuration()
        return handleW + (width - handleW * 2) *
            (if (dur > 0) (t / dur).toFloat().coerceIn(0f, 1f) else 0f)
    }
    private fun tOf(x: Int): Double {
        val dur = app.previewDuration()
        return if (dur > 0) ((x - handleW) / (width - handleW * 2)).coerceIn(0f, 1f) * dur else 0.0
    }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        val trackTop = 14f; val trackBot = height - 22f; val trackH = trackBot - trackTop
        g2.roundFill(handleW, trackTop, width - handleW * 2, trackH, 10f, Pal.inset)
        val dur = app.previewDuration()
        if (dur <= 0) {
            g2.font = uiFont(13f); g2.color = Pal.muted
            g2.drawString("生成歌曲后拖动两端把手剪切", (handleW + 10).toInt(), height / 2 + 4)
            return
        }
        val tr = app.trimRangeNow(); val sx = xOf(tr.start); val ex = xOf(tr.end)
        val env = app.env
        if (env != null && env.isNotEmpty()) {
            val step = 6f; val barW = 3.5f
            val n = ((width - handleW * 2) / step).toInt().coerceAtLeast(1)
            for (i in 0 until n) {
                val idx = (i.toFloat() / n * env.size).toInt().coerceIn(0, env.size - 1)
                val h = max(4f, env[idx] * trackH * 1.6f)
                val x = handleW + i * step + (step - barW) / 2
                g2.color = if (x in sx..ex) Pal.rose
                    else Color(Pal.text.red, Pal.text.green, Pal.text.blue, 80)
                g2.fill(RoundRectangle2D.Float(x, (trackTop + trackBot - h) / 2, barW, h, barW, barW))
            }
        } else {
            val cy = (trackTop + trackBot) / 2
            g2.roundFill(handleW + 4, cy - 2, width - handleW * 2 - 8, 4f, 2f, Pal.insetHover)
            g2.roundFill(sx, cy - 2, max(0f, ex - sx), 4f, 2f, Pal.rose)
            g2.color = Color(Pal.rose.red, Pal.rose.green, Pal.rose.blue, 170)
            for (c in app.song.cues) {
                val x = xOf(c.t + app.offset)
                g2.fillRect(x.toInt(), (cy - 8).toInt(), 2, 16)
            }
        }
        g2.color = Color(0, 0, 0, 150)
        if (sx > handleW) g2.fillRect(handleW.toInt(), trackTop.toInt(), (sx - handleW).toInt(), trackH.toInt())
        if (ex < width - handleW) g2.fillRect(ex.toInt(), trackTop.toInt(), (width - handleW - ex).toInt(), trackH.toInt())
        g2.color = Pal.rose
        g2.fillRect(sx.toInt(), (trackTop - 3).toInt(), max(0, (ex - sx).toInt()), 3)
        g2.fillRect(sx.toInt(), trackBot.toInt(), max(0, (ex - sx).toInt()), 3)
        val px = xOf(app.now())
        g2.color = Pal.text
        g2.fillRect((px - 1).toInt(), (trackTop - 6).toInt(), 2, (trackH + 12).toInt())
        for ((hx, isLeft) in listOf(sx to true, ex to false)) {
            val left = if (isLeft) hx - handleW else hx
            g2.color = Pal.rose
            g2.fill(RoundRectangle2D.Float(left, trackTop - 6, handleW, trackH + 12, 16f, 16f))
            if (isLeft) g2.fillRect((hx - 8).toInt(), (trackTop - 6).toInt(), 8, (trackH + 12).toInt())
            else g2.fillRect(hx.toInt(), (trackTop - 6).toInt(), 8, (trackH + 12).toInt())
            g2.color = Color.WHITE; g2.stroke = BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val gx = left + handleW / 2
            for (off in listOf(-3.5f, 3.5f))
                g2.drawLine((gx + off).toInt(), height / 2 - 11, (gx + off).toInt(), height / 2 + 11)
        }
        g2.font = uiFont(11.5f, true); val fm = g2.fontMetrics
        fun label(text: String, cx: Float, col: Color) {
            g2.color = col
            g2.drawString(text, (cx - fm.stringWidth(text) / 2)
                .coerceIn(handleW, width - handleW - fm.stringWidth(text)).toInt(), height - 6)
        }
        val close = ex - sx < 76f
        label(app.fmtTime(tr.start), if (close) sx - 20f else sx,
            Color(Pal.text.red, Pal.text.green, Pal.text.blue, 200))
        label(app.fmtTime(tr.end), if (close) ex + 20f else ex,
            Color(Pal.text.red, Pal.text.green, Pal.text.blue, 200))
        if (ex - sx > 110) label("保留 ${app.fmtTime(tr.duration)}", (sx + ex) / 2, Pal.rose)
    }
}

/** Pinned center preview: rounded frame, crossfade on template/font switch,
 *  embedded progress overlay, wheel seek, right-click menu, drag & drop. */
class PreviewPanel(private val app: App) : JPanel() {
    private var oldImg: BufferedImage? = null
    private var oldAlpha = 0f
    private var fadeAnim: Anim? = null
    private var progressAlpha = 0f
    private var progressTimer: Timer? = null
    var scrubbing = false
    init {
        isOpaque = false; isFocusable = true
        toolTipText = "点击播放/暂停 · 滚轮快退快进 · 右键菜单 · 拖入音频/歌词/封面"
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                requestFocusInWindow()
                if (SwingUtilities.isLeftMouseButton(e) && !inProgress(e)) app.togglePlay()
                showProgress()
            }
            override fun mousePressed(e: MouseEvent) {
                if (e.isPopupTrigger) popup(e)
                else if (inProgress(e)) { scrubbing = true; scrub(e) }
            }
            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) popup(e)
                if (scrubbing) { scrubbing = false; showProgress() }
            }
            override fun mouseEntered(e: MouseEvent) = showProgress()
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(e: MouseEvent) { if (scrubbing) scrub(e) }
            override fun mouseMoved(e: MouseEvent) = showProgress()
        })
        addMouseWheelListener { e -> app.seekTo(app.now() - e.wheelRotation * 2.0); showProgress() }
        transferHandler = app.fileDropHandler()
    }
    private fun frameRect(): Rectangle {
        val (rw, rh) = when (app.style.aspect) { 1, 3 -> 9 to 16; 2 -> 1 to 1; else -> 16 to 9 }
        val availW = width - 48; val availH = height - 40
        var w = availW; var h = w * rh / rw
        if (h > availH) { h = availH; w = h * rw / rh }
        return Rectangle((width - w) / 2, (height - h) / 2, w.coerceAtLeast(2), h.coerceAtLeast(2))
    }
    private fun inProgress(e: MouseEvent): Boolean {
        val r = frameRect()
        return e.y > r.y + r.height - 34 && e.x in r.x..(r.x + r.width)
    }
    private fun scrub(e: MouseEvent) {
        val r = frameRect(); val tr = app.trimRangeNow()
        if (tr.duration > 0) app.seekTo(tr.start +
            ((e.x - r.x).toDouble() / r.width * tr.duration).coerceIn(0.0, tr.duration))
    }
    fun showProgress() {
        progressTimer?.stop()
        val from = progressAlpha
        Anim(240, ::easeOvershoot) { progressAlpha = from + (1f - from) * it; repaint() }
        progressTimer = Timer(2600, null).apply {
            isRepeats = false
            addActionListener {
                if (!scrubbing) {
                    val f0 = progressAlpha
                    Anim(300) { progressAlpha = f0 * (1f - it); repaint() }
                }
            }
            start()
        }
    }
    /** Crossfade old frame out over the new one — no flash, no rebuild. */
    fun transition() {
        val r = frameRect()
        if (r.width > 4 && r.height > 4) {
            oldImg = renderFrame(r.width, r.height)
            oldAlpha = 1f
            fadeAnim?.cancel()
            // draw new underneath on next paint; fade old out
            repaint()
            fadeAnim = Anim(320) { f ->
                oldAlpha = 1f - f
                if (f >= 1f) oldImg = null
                repaint()
            }
        } else repaint()
    }
    fun renderFrame(w: Int, h: Int): BufferedImage {
        val img = BufferedImage(w.coerceAtLeast(2), h.coerceAtLeast(2), BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        drawFrame(g, img.width, img.height, app.trimmedSongNow(),
            maxOf(0.0, app.now() - app.trimRangeNow().start), 0.0,
            app.effectiveStyle(), app.spectrumAt(app.now()), 1f)
        g.dispose()
        return img
    }
    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val g2 = g as Graphics2D; g2.aa()
        g2.color = Pal.bg; g2.fillRect(0, 0, width, height)
        if (width < 60 || height < 60) return
        val r = frameRect()
        val img = renderFrame(r.width, r.height)
        val clip = g2.clip
        g2.clip = RoundRectangle2D.Float(r.x.toFloat(), r.y.toFloat(),
            r.width.toFloat(), r.height.toFloat(), 28f, 28f)
        g2.drawImage(img, r.x, r.y, null)
        oldImg?.let { old ->
            val oldComp = g2.composite
            g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, oldAlpha.coerceIn(0f, 1f))
            g2.drawImage(old, r.x, r.y, r.width, r.height, null)
            g2.composite = oldComp
        }
        // embedded progress overlay
        if (progressAlpha > 0.02f) {
            val tr = app.trimRangeNow(); val dur = tr.duration
            val frac = if (dur > 0) ((app.now() - tr.start) / dur).coerceIn(0.0, 1.0) else 0.0
            val py = r.y + r.height - 22f
            val px = r.x + 18f; val pw = r.width - 36f
            val a = (progressAlpha * 255).roundToInt().coerceIn(0, 255)
            g2.roundFill(px, py, pw, 5f, 2.5f, Color(255, 255, 255, a * 70 / 255))
            g2.roundFill(px, py, pw * frac.toFloat(), 5f, 2.5f,
                Color(Pal.rose.red, Pal.rose.green, Pal.rose.blue, a))
            val tx = px + pw * frac.toFloat()
            g2.color = Color(255, 255, 255, a)
            g2.fill(java.awt.geom.Ellipse2D.Float(tx - 6f, py - 3.5f, 12f, 12f))
            g2.font = uiFont(12f, true)
            val timeStr = "${app.fmtTime(maxOf(0.0, app.now() - tr.start))} / ${app.fmtTime(dur)}"
            g2.color = Color(255, 255, 255, a)
            g2.drawString(timeStr, px, py - 10f)
        }
        g2.clip = clip
    }
    private fun popup(e: MouseEvent) {
        val menu = JPopupMenu()
        fun item(s: String, action: () -> Unit) =
            JMenuItem(s).apply { addActionListener { action() } }
        menu.add(item("播放/暂停 (空格)") { app.togglePlay() })
        menu.add(item("打开音频 (Ctrl+O)") { app.pickAudio() })
        menu.add(item("换封面图") { app.pickCover() })
        menu.addSeparator()
        menu.add(item("导出视频 (Ctrl+E)") { app.exportVideo() })
        menu.add(item("保存封面 PNG") { app.saveCover(1280, 800, "cover-1280x800") })
        menu.add(item("素材来源") { app.showCredits() })
        menu.show(this, e.x, e.y)
    }
}

/** Left nav rail with sliding selection pill. */
class NavRail(private val app: App) : JPanel() {
    private var pillY = 0f
    private var anim: Anim? = null
    private val items = mutableListOf<JComponent>()
    init {
        layout = null; isOpaque = false
        preferredSize = Dimension(204, 600)
        tabNames.forEachIndexed { i, name ->
            val item = object : JComponent() {
                var hover = 0f
                init {
                    isOpaque = false
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    toolTipText = "$name (Ctrl+${i + 1})"
                    addMouseListener(object : MouseAdapter() {
                        override fun mouseClicked(e: MouseEvent) = app.switchTab(i)
                        override fun mouseEntered(e: MouseEvent) { hover = 1f; repaint() }
                        override fun mouseExited(e: MouseEvent) { hover = 0f; repaint() }
                    })
                }
                override fun paintComponent(g: Graphics) {
                    val g2 = g as Graphics2D; g2.aa()
                    val sel = app.tab == i
                    if (hover > 0f && !sel) g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(),
                        18f, Pal.inset)
                    g2.font = uiFont(19f, true)
                    g2.color = if (sel) Pal.onPrimary else Pal.text
                    g2.drawString(tabIcons[i], 20, height / 2 + 7)
                    g2.font = uiFont(15.5f, true)
                    g2.drawString(name, 56, height / 2 + 6)
                }
            }
            items.add(item); add(item)
        }
    }
    override fun doLayout() {
        val top = 118; val h = 56; val gap = 8
        items.forEachIndexed { i, c -> c.setBounds(16, top + i * (h + gap), width - 32, h) }
        if (anim == null) pillY = (top + app.tab * (h + gap)).toFloat()
    }
    private var pillVel = 0f
    fun animatePill() {
        val top = 118; val h = 56; val gap = 8
        val target = (top + app.tab * (h + gap)).toFloat()
        anim?.cancel(); val from = pillY
        var prev = from; var prevMs = System.currentTimeMillis()
        anim = Anim(440, ::easeSpring, done = { pillVel = 0f; repaint() }) { f ->
            pillY = from + (target - from) * f
            val now = System.currentTimeMillis()
            pillVel = (pillY - prev) / (max(1L, now - prevMs) / 1000f) / 220f
            prev = pillY; prevMs = now
            repaint()
            items.forEach { it.repaint() }
        }
    }
    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val g2 = g as Graphics2D; g2.aa()
        g2.color = Pal.bg; g2.fillRect(0, 0, width, height)
        g2.font = uiFont(15f, true); g2.color = Color(255, 45, 85) // logo: all red, bold
        g2.drawString("hANDs#dB", 24, 40)
        g2.font = uiFont(26f, true); g2.color = Pal.text
        g2.drawString(tabNames[app.tab], 24, 78)
        g2.font = uiFont(12f); g2.color = Pal.muted
        g2.drawString("桌面版 $VERSION", 24, 100)
        // sliding pill behind selected item (flubber squash with velocity)
        val (sqW, sqH) = flubberSquash(pillVel)
        val pw = (width - 32).toFloat() / sqW; val ph = 56f * sqW
        g2.roundFill(width / 2f - pw / 2, pillY + 28f - ph / 2, pw, ph, 18f, Pal.primary)
        // version footer
        g2.font = uiFont(11.5f); g2.color = Pal.muted
        g2.drawString("Ctrl+1..6 切页 · F1 快捷键", 24, height - 24)
    }
}

class App {
    var song = Song()
    var style = DStyle()
    var tab = 0
    var offset = 0.0
    var audioFile: File? = null
    var audioName = ""
    var env: FloatArray? = null
    var res = 1440; var fps = 60
    var videoBitrateTier = 1; var audioBitrateKbps = 320
    var normalize = true; var fade = true
    var fadeInSec = 1f; var fadeOutSec = 1.5f
    // Trim （剪切）: keep [trimStartSec, trimEndSec); trimEndSec<=0 = to end.
    var trimStartSec = 0f; var trimEndSec = 0f
    var trimSummaryLabel: JLabel? = null
    var trimTimelineRef: TrimTimeline? = null
    private var cachedTrimSong: Song? = null; private var cachedTrimKey = ""
    fun trimRangeNow(): TrimRange =
        trimRange(previewDuration(), trimStartSec.toDouble(), trimEndSec.toDouble())
    fun isTrimmed(): Boolean {
        val r = trimRangeNow(); val full = previewDuration()
        return full > 0 && (r.start > 0.05 || r.end < full - 0.05)
    }
    fun trimmedSongNow(): Song {
        val r = trimRangeNow(); val full = previewDuration()
        val key = "${song.title}|${song.cues.size}|${song.cues.firstOrNull()?.t}|" +
            "${song.cues.lastOrNull()?.t}|${song.cues.sumOf { it.t + it.en.length }}|" +
            "$full|${r.start}|${r.end}|$offset"
        if (cachedTrimSong == null || key != cachedTrimKey) {
            cachedTrimSong = trimmedSong(song, r, full, offset); cachedTrimKey = key
        }
        return cachedTrimSong!!
    }
    fun trimSummaryText(): String {
        val full = previewDuration(); val r = trimRangeNow()
        if (full <= 0) return "生成歌曲后可剪切：只保留选中的一段，歌词和时长自动跟随。"
        val kept = trimmedSongNow().cues.size
        return if (!isTrimmed()) "全曲 ${fmtTime(full)} · 歌词 ${song.cues.size} 句"
        else "保留 ${fmtTime(r.start)}–${fmtTime(r.end)} · 共 ${fmtTime(r.duration)}" +
            " · 歌词 $kept/${song.cues.size} 句（剪掉 ${song.cues.size - kept} 句）"
    }
    fun applyTrim(startSec: Double, endSec: Double) {
        val full = previewDuration()
        if (full > 0) {
            val r = trimRange(full, startSec, endSec)
            trimStartSec = r.start.toFloat()
            trimEndSec = if (r.end >= full - 0.05) 0f else r.end.toFloat()
            seekTo(now().coerceIn(r.start, maxOf(r.start, r.end - 0.05)))
        } else { trimStartSec = startSec.toFloat(); trimEndSec = endSec.toFloat() }
        cachedTrimSong = null
        trimSummaryLabel?.text = trimSummaryText()
        saveProps(); refreshPlayUi(); updatePreview(); wave?.repaint(); trimTimelineRef?.repaint()
    }
    fun resetTrim() { trimStartSec = 0f; trimEndSec = 0f; cachedTrimSong = null }
    var accordionExclusive = false
    var previewAutoplay = true
    var linkText = ""
    var transSource = "—"
    var collapsed = mutableSetOf("s1", "s2", "s3", "s4") // first page: all four closed by default
    var tapMode = false; var tapIdx = 0
    var alignTier = 1 // AI align model: 0 快速 tiny, 1 准确 base (default), 2 最准 small
    @Volatile var aiAligning = false
    var coverTitles = ""; var coverBatch = 0
    var playlistName = ""; var playlistTracks: List<PlaylistTrack> = emptyList()
    var playlistLink = ""
    val playlistThumbs = HashMap<String, BufferedImage>()
    var spotifyClientId = ""
    var aiBase = ""; var aiModel = ""; var aiKey = ""; var rememberKey = false; var zhipuKey = ""
    var aiProviderId = "custom"
    var communitySection = 0
    var communityThreadId: String? = null
    var communityApiBase = COMMUNITY_DEFAULT_BASE
    var communityOnline = false
    var communityAssetKind = "全部"
    var communityStoreRef: CommunityStore? = null
    var settingsPage: String? = null

    private var clip: Clip? = null
    var playing = false; private set
    var previewClock = 0.0
    private var lastTick = System.currentTimeMillis()
    @Volatile var exporting = false
    @Volatile private var exportProc: Process? = null
    private var footageLoadingKey = ""

    lateinit var rootPanel: JPanel
    lateinit var nav: NavRail
    lateinit var preview: PreviewPanel
    lateinit var centerHost: JPanel
    lateinit var controlHost: JPanel
    lateinit var statusLabel: JLabel
    var statusBarRef: JPanel? = null
    var playBtn: FlatButton? = null
    var timeLabel: JLabel? = null
    var wave: WaveCanvas? = null
    var linkFieldRef: FlatField? = null
    var sameNameEntryRef: PickerEntry? = null
    var songTitleFieldRef: FlatField? = null
    var songArtistFieldRef: FlatField? = null
    var songAlbumFieldRef: FlatField? = null
    var coverPreviewRef: JComponent? = null
    val sections = mutableMapOf<String, Section>()
    var estimateLabel: JLabel? = null
    var exportProgress: JProgressBar? = null
    var exportBtnRef: FlatButton? = null
    private var shownMbps = 0.0; private var shownMbMin = 0.0
    private var estAnim: Anim? = null

    val propsFile = File(System.getProperty("user.home"), ".hands-db-desktop.properties")
    val cacheDir = File(System.getProperty("user.home"), ".cache/hands-db-desktop")

    fun aiConfig() = AiConfig(aiBase, aiModel, aiKey, aiProviderId)
    val aiMv get() = tab == 2
    fun effectiveStyle(): DStyle {
        if (tab != 2) return style
        if (style.footageSingle) {
            val idx = style.footageImages.indexOfFirst { it != null }
            if (idx >= 0) {
                val n = maxOf(1, song.cues.size)
                return style.copy(template = 26,
                    footageImages = List(n) { style.footageImages[idx] },
                    footageFrames = List(n) { style.footageFrames.getOrNull(idx) ?: emptyList() },
                    footageCredits = List(n) { style.footageCredits.getOrNull(idx) ?: "" })
            }
        }
        return style.copy(template = 35)
    }
    fun templateName() = templateCats.flatMap { it.second }
        .firstOrNull { it.third == style.template }?.second ?: "大封面"
    fun fontName() = fontCats.flatMap { it.second }
        .firstOrNull { it.id == style.fontFamily }?.label ?: "黑体"
    fun spectrumName() = spectrumStyles.getOrNull(style.spectrumStyle)?.second ?: "经典柱"
    fun status(msg: String) {
        SwingUtilities.invokeLater {
            if (!::statusLabel.isInitialized || statusLabel.text == msg) return@invokeLater
            statusLabel.text = msg
            Anim(300, ::easeOut) { f ->
                val a = (70 + 185 * f).roundToInt().coerceIn(0, 255)
                statusLabel.foreground = Color(Pal.muted.red, Pal.muted.green, Pal.muted.blue, a)
            }
        }
    }
    fun previewDuration(): Double = when {
        song.duration > 0 -> song.duration
        song.cues.isNotEmpty() -> song.cues.last().t + 12.0
        else -> 0.0
    }
    fun fmtTime(t: Double): String {
        val sec = t.toInt().coerceAtLeast(0); return "%d:%02d".format(sec / 60, sec % 60)
    }
    fun now(): Double {
        val c = clip
        return if (c != null && (playing || c.microsecondPosition > 0))
            c.microsecondPosition / 1e6 else previewClock
    }
    private val spectrumBuf = FloatArray(64)
    fun spectrumAt(t: Double): FloatArray? {
        val e = env ?: return null
        val c = (t * 100).toInt()
        for (i in 0 until 64) spectrumBuf[i] = (e.getOrElse(c - 32 + i) { 0f }) * 2.2f
        return spectrumBuf
    }
    fun updatePreview() { if (::preview.isInitialized) preview.repaint() }
    fun transitionPreview() { if (::preview.isInitialized) preview.transition() }

    // ---------- persistence (all settings, properties file) ----------
    fun loadProps() {
        if (!propsFile.exists()) return
        try {
            val p = Properties(); propsFile.inputStream().use { p.load(it) }
            fun i(k: String, d: Int) = p.getProperty(k)?.toIntOrNull() ?: d
            fun f(k: String, d: Float) = p.getProperty(k)?.toFloatOrNull() ?: d
            fun b(k: String, d: Boolean) = p.getProperty(k)?.toBooleanStrictOrNull() ?: d
            fun s(k: String, d: String) = p.getProperty(k) ?: d
            Pal.appearance = i("appearanceMode", 1).coerceIn(0, 2)
            Pal.schemeIdx = i("schemeIdx", 0).coerceIn(0, 9)
            Pal.radius = i("uiRadius", 20).coerceIn(12, 36)
            Pal.fontScale = f("uiFontScale", 1f).coerceIn(0.85f, 1.2f)
            res = i("res", 1440); fps = i("fps", 60)
            videoBitrateTier = i("videoBitrateTier", 1).coerceIn(0, 3)
            audioBitrateKbps = i("audioBitrateKbps", 320)
            accordionExclusive = b("accordionExclusive", false)
            normalize = b("normalize", true); fade = b("fade", true)
            fadeInSec = f("fadeInSec", 1f); fadeOutSec = f("fadeOutSec", 1.5f)
            trimStartSec = f("trimStartSec", f("expStartSec", 0f))
            trimEndSec = f("trimEndSec", 0f)
            if (trimEndSec <= 0f && i("expLenSec", 0) > 0) trimEndSec = trimStartSec + i("expLenSec", 0)
            previewAutoplay = b("previewAutoplay", true)
            alignTier = i("alignTier", 1).coerceIn(0, 2)
            spotifyClientId = s("spotifyClientId", "")
            aiBase = s("aiBaseUrl", ""); aiModel = s("aiModel", "")
            aiProviderId = s("aiProvider", "custom")
            communityApiBase = s("communityApiBase", COMMUNITY_DEFAULT_BASE)
            rememberKey = b("rememberKey", false)
            if (rememberKey) { aiKey = s("aiKey", ""); zhipuKey = s("zhipuKey", "") }
            linkText = s("linkText", ""); playlistLink = s("playlistLink", "")
            style = style.copy(
                template = i("template", 0).takeIf { it in 0..25 || it in 27..36 } ?: 0,
                layout = i("layout", 0), aspect = i("aspect", 0),
                vertical = i("aspect", 0) == 1 || i("aspect", 0) == 3,
                align = i("align", 0), transFirst = b("transFirst", false),
                blur = f("blur", 55f), darken = f("darken", 0.45f),
                fontScale = f("fontScale", 1f),
                showTrans = b("showTrans", true), karaoke = b("karaoke", true),
                showSpectrum = b("showSpectrum", true),
                spectrumStyle = i("spectrumStyle", 0).coerceIn(0, 7),
                showIntroDots = b("showIntroDots", true),
                showTonearm = false, showIntroCard = b("showIntroCard", false), introCardSec = f("introCardSec", 3f),
                liquefy = b("liquefy", false), grain = b("grain", false),
                watermark = s("watermark", "@hANDs_dB"), hook = s("hook", ""),
                fontFamily = i("fontFamily", 0), coverLayout = i("coverLayout", 0),
                footageStyle = s("footageStyle", ""),
                footageTransition = i("footageTransition", 0).coerceIn(0, 5), footageSingle = b("footageSingle", false),
                customCoverX = f("customCoverX", 0.27f), customCoverY = f("customCoverY", 0.50f),
                customTitleX = f("customTitleX", 0.68f), customTitleY = f("customTitleY", 0.28f),
                customLyricX = f("customLyricX", 0.68f), customLyricY = f("customLyricY", 0.62f),
                customCoverScale = f("customCoverScale", 1f).coerceIn(0.5f, 1.6f))
            coverBatch = style.coverLayout
        } catch (_: Exception) {}
    }
    fun saveProps() {
        val p = Properties()
        fun put(k: String, v: Any) = p.setProperty(k, v.toString())
        put("appearanceMode", Pal.appearance); put("schemeIdx", Pal.schemeIdx); put("uiRadius", Pal.radius)
        put("uiFontScale", Pal.fontScale)
        put("res", res); put("fps", fps)
        put("videoBitrateTier", videoBitrateTier); put("audioBitrateKbps", audioBitrateKbps)
        put("accordionExclusive", accordionExclusive)
        put("normalize", normalize); put("fade", fade)
        put("fadeInSec", fadeInSec); put("fadeOutSec", fadeOutSec)
        put("trimStartSec", trimStartSec); put("trimEndSec", trimEndSec)
        put("previewAutoplay", previewAutoplay)
        put("alignTier", alignTier)
        put("spotifyClientId", spotifyClientId)
        put("aiBaseUrl", aiBase); put("aiModel", aiModel); put("aiProvider", aiProviderId)
        put("communityApiBase", communityApiBase)
        put("rememberKey", rememberKey)
        if (rememberKey) { put("aiKey", aiKey); put("zhipuKey", zhipuKey) }
        put("linkText", linkText); put("playlistLink", playlistLink)
        put("template", style.template); put("layout", style.layout)
        put("aspect", style.aspect); put("align", style.align)
        put("transFirst", style.transFirst); put("blur", style.blur)
        put("darken", style.darken); put("fontScale", style.fontScale)
        put("showTrans", style.showTrans); put("karaoke", style.karaoke)
        put("showSpectrum", style.showSpectrum); put("spectrumStyle", style.spectrumStyle)
        put("showIntroDots", style.showIntroDots)
        put("showTonearm", false); put("showIntroCard", style.showIntroCard); put("introCardSec", style.introCardSec.toDouble())
        put("liquefy", style.liquefy); put("grain", style.grain)
        put("watermark", style.watermark); put("hook", style.hook)
        put("fontFamily", style.fontFamily); put("coverLayout", style.coverLayout)
        put("footageStyle", style.footageStyle); put("footageTransition", style.footageTransition); put("footageSingle", style.footageSingle)
        put("customCoverX", style.customCoverX); put("customCoverY", style.customCoverY)
        put("customTitleX", style.customTitleX); put("customTitleY", style.customTitleY)
        put("customLyricX", style.customLyricX); put("customLyricY", style.customLyricY)
        put("customCoverScale", style.customCoverScale)
        try { propsFile.outputStream().use { p.store(it, "hANDs#dB desktop $VERSION") } }
        catch (_: Exception) {}
    }

    // ---------- playback ----------
    fun togglePlay() {
        if (song.title.isEmpty()) { status("先生成歌曲"); return }
        val c = clip; val r = trimRangeNow()
        if (c != null) {
            if (playing) { c.stop(); playing = false }
            else {
                if (now() >= r.end - 0.1 || now() < r.start) seekTo(r.start)
                c.start(); playing = true
            }
        } else {
            if (!playing && (previewClock >= r.end - 0.1 || previewClock < r.start))
                previewClock = r.start
            playing = !playing
        }
        refreshPlayUi(); updatePreview()
    }
    fun seekTo(sec: Double) {
        val t = sec.coerceIn(0.0, previewDuration().coerceAtLeast(0.0))
        previewClock = t
        clip?.microsecondPosition = (t * 1e6).toLong()
        refreshPlayUi(); updatePreview(); wave?.repaint()
    }
    fun refreshPlayUi() {
        playBtn?.label = if (playing) "⏸ 暂停" else "▶ 预览"
        timeLabel?.text = "${fmtTime(maxOf(0.0, now() - trimRangeNow().start))} / ${fmtTime(trimRangeNow().duration)}"
    }
    fun fileDropHandler(): TransferHandler = object : TransferHandler() {
        override fun canImport(s: TransferSupport) =
            s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
        override fun importData(s: TransferSupport): Boolean {
            @Suppress("UNCHECKED_CAST")
            val files = s.transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<File>
            files.firstOrNull()?.let { dropFile(it) }
            return true
        }
    }
    fun dropFile(file: File) {
        when (file.extension.lowercase()) {
            "mp3", "wav", "flac", "m4a", "aac", "ogg", "opus" -> openAudio(file)
            "lrc", "srt", "txt" -> importLyricsFile(file, translation = false)
            "jpg", "jpeg", "png", "webp", "bmp" -> thread {
                val img = try { ImageIO.read(file) } catch (e: Exception) { null }
                SwingUtilities.invokeLater {
                    if (img != null) { song.cover = img; status("封面已更换"); transitionPreview() }
                    else status("封面读取失败")
                }
            }
            "json" -> importDraftFile(file)
            else -> status("不支持拖入这种文件：${file.name}")
        }
    }
    fun pickAudio() {
        val chooser = JFileChooser().apply { dialogTitle = "打开本地音频" }
        if (chooser.showOpenDialog(preview) == JFileChooser.APPROVE_OPTION)
            openAudio(chooser.selectedFile)
    }
    fun pickCover() {
        val chooser = JFileChooser().apply { dialogTitle = "换封面图" }
        if (chooser.showOpenDialog(preview) == JFileChooser.APPROVE_OPTION)
            dropFile(chooser.selectedFile)
    }
    fun removeAudio() {
        clip?.close(); clip = null; audioFile = null; audioName = ""
        env = null; playing = false
        status("音频已移除")
        rebuildControl()
    }
    fun openAudio(file: File) {
        audioFile = file; audioName = file.name.ifBlank { song.title.ifBlank { "音频文件" } + "." + file.extension.ifBlank { "mp3" } }
        status("解码音频中…")
        thread {
            val dur = Ffmpeg.durationSec(file)
            val wav = File(cacheDir.apply { mkdirs() }, "preview.wav")
            val ok = Ffmpeg.decodeToWav(file, wav)
            SwingUtilities.invokeLater {
                if (ok) {
                    env = Ffmpeg.envelope(wav)
                    if (dur > 0) song.duration = dur
                    try {
                        clip?.close()
                        clip = AudioSystem.getClip().apply {
                            open(AudioSystem.getAudioInputStream(wav))
                            microsecondPosition = (previewClock.coerceIn(0.0, previewDuration()) * 1e6).toLong()
                        }
                    } catch (e: Exception) { clip = null }
                    status("音频已载入 $audioName ${"%.0f".format(previewDuration())}s，预览带声音，可在第 2 步对齐")
                    rebuildControl()
                } else status("音频解码失败（ffmpeg 没找到，便携包已内置，检查 ffmpeg 文件夹）")
                updatePreview()
            }
        }
    }

    // ---------- hot update （更新） ----------
    var hotVersion = 0
    var hotAnnouncement = ""
    var hotNotes = ""
    var desktopNewVersion = ""
    var desktopNewUrl = ""
    var desktopNewSize = 0L
    var desktopNewSha = ""
    @Volatile var pkgDownloading = false
    @Volatile var pkgCancel = false
    @Volatile var pkgProgressText = ""
    var pkgProgressLabel: JLabel? = null
    var pkgDownloadedFile: File? = null

    fun versionNewer(a: String, b: String): Boolean {
        val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }; val y = pb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun sha256Hex(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(256 * 1024)
            while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Download the desktop portable zip from our own GitHub Release into
     *  the user's Downloads folder, with progress, cancel, Range resume and
     *  size/SHA-256 verification. The running app never replaces itself. */
    fun downloadDesktopPackage() {
        if (pkgDownloading || desktopNewUrl.isEmpty()) return
        val dir = File(System.getProperty("user.home"), "Downloads").apply { mkdirs() }
        val dest = File(dir, "hANDs-dB-desktop-v$desktopNewVersion-portable.zip")
        if (dest.exists() && (desktopNewSize <= 0L || dest.length() == desktopNewSize) &&
            (desktopNewSha.isEmpty() || sha256Hex(dest).equals(desktopNewSha, true))) {
            pkgDownloadedFile = dest
            pkgProgressText = "安装包已在下载文件夹，校验通过"
            status(pkgProgressText); rebuildControl(); return
        }
        pkgDownloading = true; pkgCancel = false
        pkgProgressText = "开始下载…"
        rebuildControl()
        thread {
            var err: String? = null
            try {
                val part = File(dir, dest.name + ".part")
                var attempt = 0
                while (true) {
                    attempt++
                    try {
                        val have = if (part.exists()) part.length() else 0L
                        val conn = (java.net.URL(desktopNewUrl).openConnection()
                            as java.net.HttpURLConnection).apply {
                            connectTimeout = 15000; readTimeout = 30000
                            instanceFollowRedirects = true
                            setRequestProperty("User-Agent", "hANDs-dB-updater")
                            if (have > 0) setRequestProperty("Range", "bytes=$have-")
                        }
                        val code = conn.responseCode
                        val resume = have > 0 && code == 206
                        if (code != 200 && code != 206) {
                            conn.disconnect()
                            if (attempt < 3) { Thread.sleep(1500); continue }
                            err = "下载失败（HTTP $code），稍后再试"; break
                        }
                        val total = when {
                            desktopNewSize > 0 -> desktopNewSize
                            conn.contentLengthLong > 0 ->
                                (if (resume) have else 0L) + conn.contentLengthLong
                            else -> -1L
                        }
                        var done = if (resume) have else 0L
                        conn.inputStream.use { ins ->
                            java.io.FileOutputStream(part, resume).use { out ->
                                val buf = ByteArray(128 * 1024); var lastPct = -1
                                while (true) {
                                    if (pkgCancel) { err = "已取消下载（已下部分保留，下次续传）"; break }
                                    val n = ins.read(buf); if (n < 0) break
                                    out.write(buf, 0, n); done += n
                                    val pct = if (total > 0) (done * 100 / total).toInt() else -1
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        pkgProgressText = if (total > 0)
                                            "下载中 $pct%（${done / 1048576} / ${total / 1048576} MB）"
                                        else "下载中 ${done / 1048576} MB"
                                        SwingUtilities.invokeLater {
                                            pkgProgressLabel?.text = pkgProgressText }
                                    }
                                }
                            }
                        }
                        conn.disconnect()
                        break
                    } catch (e: Exception) {
                        if (pkgCancel) { err = "已取消下载（已下部分保留，下次续传）"; break }
                        if (attempt >= 3) { err = "下载失败（${e.message ?: "网络"}），点重试可断点续传"; break }
                        Thread.sleep(1500)
                    }
                }
                if (err == null) {
                    val part = File(dir, dest.name + ".part")
                    when {
                        desktopNewSize > 0 && part.length() != desktopNewSize ->
                            err = "下载不完整（${part.length()} / $desktopNewSize 字节），点重试续传"
                        desktopNewSha.isNotEmpty() &&
                            !sha256Hex(part).equals(desktopNewSha, true) -> {
                            part.delete(); err = "校验失败（SHA-256 不符），已删除坏包，请重新下载"
                        }
                        else -> {
                            if (dest.exists()) dest.delete()
                            if (!part.renameTo(dest)) { part.copyTo(dest, true); part.delete() }
                            pkgDownloadedFile = dest
                            pkgProgressText = "下载完成，校验通过：${dest.absolutePath}（解压后运行新版 exe）"
                        }
                    }
                }
            } catch (e: Exception) {
                err = "下载失败（${e.message ?: "网络"}）"
            }
            pkgDownloading = false
            if (err != null) pkgProgressText = err!!
            SwingUtilities.invokeLater { status(pkgProgressText); rebuildControl() }
        }
    }
    fun checkHotUpdate(force: Boolean = false) {
        thread {
            try {
                val json = httpText(
                    "https://raw.githubusercontent.com/hands0513/hANDs-dB/main/hotupdate.json?t=" +
                        System.currentTimeMillis() / 60000, 10000)
                val o = Json.parse(json).asObj()
                val v = (o?.get("hotVersion") as? Number)?.toInt() ?: 0
                val ann = o.optString("announcement")
                val notesArr = o?.get("notes") as? List<*>
                val notes = notesArr?.map { it.toString() }?.filter { it.isNotBlank() }?.joinToString("\n") { "· $it" } ?: o.optString("notes")
                val desk = o?.get("desktop").asObj()
                desktopNewVersion = desk.optString("versionName")
                desktopNewUrl = desk.optString("url")
                desktopNewSize = (desk?.get("size") as? Number)?.toLong() ?: 0L
                desktopNewSha = desk.optString("sha256")
                SwingUtilities.invokeLater {
                    val isNew = v > hotVersion
                    hotVersion = maxOf(hotVersion, v); hotAnnouncement = ann; hotNotes = notes
                    if (desktopNewVersion.isNotEmpty() && versionNewer(desktopNewVersion, VERSION))
                        status("有新版 $desktopNewVersion 可更新（设置→关于→更新里下载）")
                    else if (isNew || force) status("更新已应用 v$hotVersion，不用重装" +
                        if (ann.isNotEmpty()) " · $ann" else "")
                    if (settingsPage == "about") rebuildControl()
                }
            } catch (e: Exception) {
                if (force) status("更新检查失败（网络），继续用 v$hotVersion")
            }
        }
    }

    // ---------- generate (link or search candidates) ----------
    fun applySong(s: Song) {
        song = s; resetTrim()
        style = style.copy(footageImages = emptyList(), footageCredits = emptyList(), footageFrames = emptyList())
        previewClock = max(0.0, (s.cues.firstOrNull()?.t ?: 0.0) - 2.0)
        clip?.microsecondPosition = (previewClock * 1e6).toLong()
        playing = previewAutoplay && s.title.isNotEmpty()
        if (playing) clip?.start()
        transSource = transCoverage(s)
        status("已生成：${s.title} - ${s.artist}，歌词 ${s.cues.size} 行 · $transSource" +
            if (s.sameNameCandidates.size > 1) " · 同名歌手 ${s.sameNameCandidates.size} 位，点入口可换" else "")
        rebuildControl(); transitionPreview(); refreshPlayUi()
    }
    fun generate() {
        val input = (linkFieldRef?.text ?: linkText).trim()
        linkText = input; saveProps()
        if (input.isEmpty()) { status("先粘贴歌曲链接，或输入「歌名 歌手」"); return }
        val isLink = input.contains("http") || input.contains(".com") ||
            input.contains("163cn.tv") || input.contains("youtu.be")
        status(if (isLink) "生成中…" else "搜索中…")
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
                                } catch (e: Exception) { status("生成失败：${e.message}") }
                            }
                        } else showCandidatePicker(candidates)
                    }
                }
            } catch (e: Exception) { status("生成失败：${e.message}") }
        }
    }
    /** Secondary picker dialog (non-modal, preview stays live behind it). */
    fun pickerDialog(title: String, build: (JPanel, () -> Unit) -> Unit): JDialog {
        val dlg = JDialog(null as Frame?, title, false)
        val sheet = CardPanel()
        val head = JPanel(BorderLayout()).apply { isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT }
        head.add(flatLabel(title, 18f, true), BorderLayout.WEST)
        head.add(SmallButton("完成", "关闭") { dlg.dispose() }, BorderLayout.EAST)
        sheet.add(head); sheet.gap(8)
        val inner = ScrollablePanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
        }
        build(inner) { dlg.dispose() }
        sheet.add(scrollOf(inner).apply { preferredSize = Dimension(520, 480) })
        val wrap = JPanel(BorderLayout()).apply {
            background = Pal.bg; border = EmptyBorder(14, 14, 14, 14); add(sheet)
        }
        dlg.contentPane = wrap
        dlg.rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "closePicker")
        dlg.rootPane.actionMap.put("closePicker", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) { dlg.dispose() }
        })
        dlg.pack(); dlg.setLocationRelativeTo(preview)
        dlg.isVisible = true
        return dlg
    }
    /** Picker row with animated hover/selected fill; returns repaint lambda. */
    fun pickerRow(parent: JPanel, icon: String, label: String, sub: String = "",
                  thumb: BufferedImage? = null, selected: () -> Boolean,
                  onSelect: () -> Unit): () -> Unit {
        var hover = 0f
        val row = object : JPanel(BorderLayout(12, 0)) {
            override fun paintComponent(g: Graphics) {
                val g2 = g as Graphics2D; g2.aa()
                val fill = when {
                    selected() -> Pal.primary
                    hover > 0.01f -> lerpColor(Pal.inset, Pal.insetHover, hover)
                    else -> Pal.inset
                }
                g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 18f, fill)
                super.paintComponent(g)
            }
        }.apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 64); preferredSize = Dimension(480, 64)
            border = EmptyBorder(8, 14, 8, 14)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        }
        val fg = { if (selected()) Pal.onPrimary else Pal.text }
        if (thumb != null || icon.isEmpty()) {
            val thumbLbl = object : JComponent() {
                var img: BufferedImage? = thumb
                init { preferredSize = Dimension(48, 48); isOpaque = false }
                override fun paintComponent(g: Graphics) {
                    val g2 = g as Graphics2D; g2.aa()
                    g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 10f, Pal.insetHover)
                    img?.let {
                        val clip = g2.clip
                        g2.clip = RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), 10f, 10f)
                        g2.drawImage(it, 0, 0, width, height, null)
                        g2.clip = clip
                    }
                }
            }
            thumbLbl.name = "thumb"
            row.add(thumbLbl, BorderLayout.WEST)
        } else {
            row.add(flatLabel(icon, 16f, true).apply {
                foreground = fg(); preferredSize = Dimension(34, 40)
                horizontalAlignment = SwingConstants.CENTER
            }, BorderLayout.WEST)
        }
        val texts = colOf(
            flatLabel(label, 15f, true).apply { foreground = fg() },
            if (sub.isNotEmpty()) flatLabel(sub, 12.5f, false, true).apply {
                foreground = if (selected()) Pal.onPrimary else Pal.muted
            } else Box.createVerticalStrut(0))
        row.add(texts, BorderLayout.CENTER)
        row.add(flatLabel(if (selected()) "✓" else "", 16f, true).apply {
            foreground = fg(); name = "check"
        }, BorderLayout.EAST)
        var anim: Anim? = null
        row.addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                anim?.cancel(); val from = hover
                anim = Anim(160) { hover = from + (1f - from) * it; row.repaint() }
            }
            override fun mouseExited(e: MouseEvent) {
                anim?.cancel(); val from = hover
                anim = Anim(200) { hover = from * (1f - it); row.repaint() }
            }
            override fun mouseClicked(e: MouseEvent) = onSelect()
        })
        parent.add(row); parent.add(Box.createVerticalStrut(6))
        return {
            // repaint in place: colors + check, no rebuild
            fun recolor(c: Component) {
                if (c is JLabel) c.foreground = fg()
                if (c is Container) c.components.forEach { recolor(it) }
            }
            recolor(row)
            (row.components.firstOrNull { it.name == "check" } as? JLabel)?.text =
                if (selected()) "✓" else ""
            row.repaint()
        }
    }
    fun showCandidatePicker(candidates: List<Candidate>) {
        pickerDialog("选择歌曲 · ${candidates.size} 个结果") { box, close ->
            candidates.forEach { cand ->
                val paints = pickerRow(box, "", cand.title, candidateSub(cand),
                    selected = { false }) {
                    close(); status("生成中…")
                    thread {
                        try {
                            val s = songFromCandidate(cand)
                            SwingUtilities.invokeLater { applySong(s) }
                        } catch (e: Exception) { status("生成失败：${e.message}") }
                    }
                }
                // async cover thumbnail into the row just added
                if (cand.coverUrl.isNotEmpty()) thread {
                    val img = loadImage(cand.coverUrl.replace("3000x3000", "200x200"))
                    if (img != null) SwingUtilities.invokeLater {
                        fun findThumb(c: Component): JComponent? {
                            if (c.name == "thumb") return c as JComponent
                            if (c is Container) for (ch in c.components) findThumb(ch)?.let { return it }
                            return null
                        }
                        // last row added is the second-to-last child (row + strut)
                        val rowComp = box.components.getOrNull(box.componentCount - 2)
                        val thumb = rowComp?.let { findThumb(it) }
                        if (thumb != null) {
                            try {
                                val field = thumb.javaClass.getDeclaredField("img")
                                field.isAccessible = true; field.set(thumb, img)
                            } catch (_: Exception) {}
                            thumb.repaint()
                        }
                        paints()
                    }
                }
            }
        }
    }
    /** Same-name singers secondary menu: ALL candidates, wheel-scrollable,
     *  click to switch in place, Esc / 完成 closes. Entry row stays put. */
    fun buildSameNameRows(box: JPanel, close: () -> Unit) {
        val paints = mutableListOf<() -> Unit>()
        song.sameNameCandidates.forEach { cand ->
            val sub = (if (cand.album.isNotBlank()) "《${cand.album}》" else "专辑未知") +
                (if (cand.duration > 0) " · ${fmtTime(cand.duration)}" else "") +
                " · " + if (cand.synced) "同步歌词" else "纯文本歌词"
            paints += pickerRow(box, "♪", cand.artist, sub,
                selected = { normNameKey(cand.artist) == song.sameNameKey }) {
                if (normNameKey(cand.artist) == song.sameNameKey) { close(); return@pickerRow }
                applySameNameCandidate(song, cand)
                style = style.copy(footageImages = emptyList(),
                    footageCredits = emptyList(), footageFrames = emptyList())
                resetTrim(); cachedTrimSong = null
                previewClock = max(0.0, (song.cues.firstOrNull()?.t ?: 0.0) - 2.0)
                clip?.microsecondPosition = (previewClock * 1e6).toLong()
                songTitleFieldRef?.text = song.title
                songArtistFieldRef?.text = song.artist
                songAlbumFieldRef?.text = song.album
                sameNameEntryRef?.valueLabel?.text = song.artist
                transSource = transCoverage(song)
                status("已换成 ${song.artist} 的《${song.title}》，歌词 ${song.cues.size} 行 · $transSource")
                paints.forEach { it() }
                close()
                transitionPreview(); refreshPlayUi(); wave?.repaint()
                if (song.cues.any { it.zh.isEmpty() && !mostlyHan(it.en) }) {
                    val cuesSnap = song.cues
                    thread {
                        translateCues(cuesSnap)
                        SwingUtilities.invokeLater {
                            if (song.cues === cuesSnap) {
                                transSource = transCoverage(song)
                                status("已换成 ${song.artist} 的《${song.title}》，歌词 ${song.cues.size} 行 · $transSource")
                                transitionPreview()
                            }
                        }
                    }
                }
            }
        }
    }
    fun showSameNamePicker(entry: PickerEntry) {
        sameNameEntryRef = entry
        val n = song.sameNameCandidates.size
        if (n <= 1) return
        pickerDialog("同名歌手 · $n 位") { box, close ->
            box.add(wrapLabel("《${song.title}》有好几位歌手唱过，滚轮上下滑，点一位换成他的歌词。", 12.5f))
            box.add(Box.createVerticalStrut(6))
            buildSameNameRows(box, close)
        }
    }
    fun showTemplatePicker(entry: PickerEntry) {
        pickerDialog("视频模板") { box, _ ->
            val paints = mutableListOf<() -> Unit>()
            for ((cat, items) in templateCats) {
                box.add(fieldLabel(cat))
                for ((icon, label, id) in items) {
                    paints += pickerRow(box, icon, label, selected = { style.template == id }) {
                        if (style.template == id) return@pickerRow
                        style = style.copy(template = id); saveProps()
                        entry.valueLabel.text = templateName()
                        paints.forEach { it() }
                        transitionPreview()
                        status("模板：$label")
                    }
                }
            }
        }
    }
    fun showFontPicker(entry: PickerEntry) {
        pickerDialog("歌词字体") { box, _ ->
            val paints = mutableListOf<() -> Unit>()
            for ((cat, items) in fontCats) {
                box.add(fieldLabel(cat))
                for (opt in items) {
                    paints += pickerRow(box, "Aa", opt.label, opt.sample,
                        selected = { style.fontFamily == opt.id }) {
                        if (style.fontFamily == opt.id) return@pickerRow
                        style = style.copy(fontFamily = opt.id); saveProps()
                        entry.valueLabel.text = fontName()
                        paints.forEach { it() }
                        transitionPreview()
                        status("字体：${opt.label}")
                    }
                }
            }
        }
    }

    /** Custom template editor: drag cover/title/lyric blocks on a canvas
     *  (snap guides, layout-safe clamp), live preview behind, saved to
     *  props + draft and applied as template 33 自定义版式. */
    fun showCustomTemplateEditor() {
        val portrait = style.aspect == 1 || style.aspect == 3
        val canvasW = if (portrait) 360 else 640
        val canvasH = if (portrait) 640 else 360
        data class Block(val label: String, val wFrac: Float, val hFrac: Float,
                         val get: () -> Pair<Float, Float>,
                         val set: (Float, Float) -> Unit)
        val blocks = listOf(
            Block("封面", 0.30f, 0.42f,
                { style.customCoverX to style.customCoverY },
                { x, y -> style = style.copy(customCoverX = x, customCoverY = y) }),
            Block("标题", 0.44f, 0.16f,
                { style.customTitleX to style.customTitleY },
                { x, y -> style = style.copy(customTitleX = x, customTitleY = y) }),
            Block("歌词", 0.48f, 0.24f,
                { style.customLyricX to style.customLyricY },
                { x, y -> style = style.copy(customLyricX = x, customLyricY = y) }))
        var dragIdx = -1; var dragDx = 0f; var dragDy = 0f
        var snapX = false; var snapY = false
        val canvas = object : JPanel() {
            init {
                preferredSize = Dimension(canvasW, canvasH)
                maximumSize = Dimension(canvasW, canvasH)
                alignmentX = Component.LEFT_ALIGNMENT
                isOpaque = false
                cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
                val ma = object : MouseAdapter() {
                    override fun mousePressed(e: MouseEvent) {
                        dragIdx = blocks.indices.lastOrNull { i ->
                            val (cx, cy) = blocks[i].get()
                            abs(e.x.toFloat() / width - cx) < blocks[i].wFrac / 2 &&
                                abs(e.y.toFloat() / height - cy) < blocks[i].hFrac / 2
                        } ?: -1
                        if (dragIdx >= 0) {
                            val (cx, cy) = blocks[dragIdx].get()
                            dragDx = e.x.toFloat() / width - cx
                            dragDy = e.y.toFloat() / height - cy
                        }
                    }
                    override fun mouseDragged(e: MouseEvent) {
                        if (dragIdx < 0) return
                        var nx = e.x.toFloat() / width - dragDx
                        var ny = e.y.toFloat() / height - (dragDy)
                        // snap to center / thirds with guides
                        snapX = false; snapY = false
                        for (g in listOf(0.5f, 1f / 3f, 2f / 3f)) {
                            if (abs(nx - g) < 0.02f) { nx = g; snapX = true }
                            if (abs(ny - g) < 0.02f) { ny = g; snapY = true }
                        }
                        val b = blocks[dragIdx]
                        nx = nx.coerceIn(b.wFrac / 2 + 0.02f, 1f - b.wFrac / 2 - 0.02f)
                        ny = ny.coerceIn(b.hFrac / 2 + 0.03f,
                            (if (portrait) 0.72f else 0.90f) - b.hFrac / 2)
                        b.set(nx, ny)
                        repaint(); updatePreview()
                    }
                    override fun mouseReleased(e: MouseEvent) {
                        if (dragIdx >= 0) { saveProps(); transitionPreview() }
                        dragIdx = -1; snapX = false; snapY = false; repaint()
                    }
                }
                addMouseListener(ma); addMouseMotionListener(ma)
            }
            override fun paintComponent(g: Graphics) {
                val g2 = g as Graphics2D; g2.aa()
                g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 18f, Color(16, 16, 20))
                if (portrait) { // Douyin safe rect
                    g2.color = Color(255, 45, 120, 90); g2.stroke = BasicStroke(1.5f)
                    g2.drawRect((width * 0.07f).toInt(), (height * 0.09f).toInt(),
                        (width * 0.79f).toInt(), (height * 0.63f).toInt())
                    g2.font = uiFont(11f, true); g2.color = Pal.muted
                    g2.drawString("安全区", (width * 0.08f).toInt(), (height * 0.09f).toInt() - 6)
                }
                g2.stroke = BasicStroke(1f)
                g2.color = Color(255, 255, 255, if (snapX) 140 else 36)
                g2.drawLine(width / 2, 0, width / 2, height)
                g2.color = Color(255, 255, 255, if (snapY) 140 else 36)
                g2.drawLine(0, height / 2, width, height / 2)
                blocks.forEachIndexed { i, b ->
                    val (cx, cy) = b.get()
                    val bw = b.wFrac * width; val bh = b.hFrac * height
                    val x = cx * width - bw / 2; val y = cy * height - bh / 2
                    val active = i == dragIdx
                    g2.roundFill(x, y, bw, bh, 16f,
                        if (active) Pal.rose else Color(52, 52, 60, 220))
                    g2.color = Color.WHITE; g2.font = uiFont(15f, true)
                    val fm = g2.fontMetrics
                    g2.drawString(b.label, (cx * width - fm.stringWidth(b.label) / 2).toInt(),
                        (cy * height + fm.ascent / 2 - 2).toInt())
                }
            }
        }
        pickerDialog("自定义模板编辑器 · 拖动排版") { box, close ->
            box.add(wrapLabel("拖动封面 / 标题 / 歌词块排版（吸附中线与三等分线，" +
                "自动夹在安全区内），左边预览实时跟着动。", 13f))
            box.add(Box.createVerticalStrut(10))
            box.add(canvas)
            box.add(Box.createVerticalStrut(10))
            box.add(SliderRow("封面大小", style.customCoverScale, 0.5f, 1.6f,
                { "%.0f%%".format(it * 100) }) { v ->
                style = style.copy(customCoverScale = v); saveProps(); updatePreview()
            })
            box.add(rowOf(
                SmallButton("保存并应用自定义版式") {
                    style = style.copy(template = 33); saveProps()
                    transitionPreview(); status("已应用自定义版式（模板 33）"); close()
                },
                SmallButton("重置位置") {
                    style = style.copy(customCoverX = 0.27f, customCoverY = 0.50f,
                        customTitleX = 0.68f, customTitleY = 0.28f,
                        customLyricX = 0.68f, customLyricY = 0.62f, customCoverScale = 1f)
                    saveProps(); canvas.repaint(); transitionPreview()
                    status("自定义版式位置已重置")
                }))
        }
    }

    fun showSpectrumPicker(entry: PickerEntry) {
        pickerDialog("频谱样式") { box, _ ->
            val paints = mutableListOf<() -> Unit>()
            spectrumStyles.forEachIndexed { id, (icon, label, sub) ->
                paints += pickerRow(box, icon, label, sub,
                    selected = { style.spectrumStyle == id }) {
                    if (style.spectrumStyle == id && style.showSpectrum) return@pickerRow
                    val wasOff = !style.showSpectrum
                    style = style.copy(spectrumStyle = id, showSpectrum = true); saveProps()
                    entry.valueLabel.text = spectrumName()
                    paints.forEach { it() } // animated in place, no rebuild
                    transitionPreview()
                    status("频谱样式：$label" + if (wasOff) "（频谱已开）" else "")
                }
            }
        }
    }

    fun showAiProviderPicker(entry: PickerEntry, onPick: (AiProvider) -> Unit) {
        pickerDialog("AI 服务商") { box, _ ->
            val paints = mutableListOf<() -> Unit>()
            for (prov in aiProviders) {
                val sub = if (prov.id == "custom") "自己填 Base URL / 模型"
                    else prov.baseUrl.removePrefix("https://") + " · " + prov.defaultModel
                paints += pickerRow(box, "✦", prov.label, sub,
                    selected = { aiProviderId == prov.id }) {
                    if (aiProviderId == prov.id) return@pickerRow
                    aiProviderId = prov.id
                    entry.valueLabel.text = prov.label
                    paints.forEach { it() } // animated in place, no rebuild
                    onPick(prov)
                    status("AI 服务商：${prov.label}（填官方 API Key 后保存/测试）")
                }
            }
        }
    }

    // ---------- AI MV real footage ----------
    fun ensureRealFootage() {
        if (song.title.isEmpty() || style.footageImages.isNotEmpty()) return
        val key = song.title + "|" + song.artist + "|" + style.footageStyle
        if (footageLoadingKey == key) return
        footageLoadingKey = key
        if (tab == 2) status("AI MV：逐句按歌词情绪/含义找实景素材…")
        thread {
            val footage = try {
                realFootagePerLine(song, cacheDir, aiConfig(), style.footageStyle) { if (tab == 2) status(it) }
            } catch (e: Exception) { emptyList() }
            SwingUtilities.invokeLater {
                footageLoadingKey = ""
                if (footage.isNotEmpty()) {
                    style = style.copy(footageImages = footage.map { it.img },
                        footageCredits = footage.map { it.credit },
                        footageFrames = footage.map { it.frames })
                    val animated = footage.count { it.frames.isNotEmpty() }
                    if (tab == 2) status("逐句实景素材就绪（${footage.size} 句，其中 $animated 句真实视频/GIF 循环，" +
                        "已缓存；来源见「素材来源」，画面上也有署名）")
                    transitionPreview()
                    if (tab == 2) rebuildControl()
                } else if (tab == 2) status("实景素材没找到，先用专辑融化背景")
            }
        }
    }
    fun clearFootageCache() {
        try {
            val keyBase = (song.title + "|" + song.artist + "|" + style.footageStyle)
                .hashCode().toUInt().toString(16)
            val dir = File(cacheDir, "real-footage")
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith(keyBase)) f.delete()
            }
        } catch (_: Exception) {}
    }
    fun applyFootageStyle(newStyle: String) {
        style = style.copy(footageStyle = newStyle,
            footageImages = emptyList(), footageCredits = emptyList(), footageFrames = emptyList())
        saveProps()
        status((if (newStyle.isEmpty()) "素材风格：按歌词自动" else "素材风格：$newStyle") + "，点「找实景素材」开始")
        transitionPreview()
        if (tab == 2) rebuildControl()
    }
    fun showCredits() {
        val credits = style.footageCredits
        val text = if (credits.isEmpty())
            "还没有实景素材。点「找实景素材」后按歌词找素材。"
        else credits.mapIndexed { i, c ->
            (if (credits.size == song.cues.size && song.cues.isNotEmpty())
                "第 ${i + 1} 句「${song.cues[i].en.ifBlank { song.cues[i].zh }.take(24)}」\n" else "${i + 1}. ") + c
        }.joinToString("\n\n") +
            "\n\n素材为真实图片/视频帧，来自 Wikimedia Commons / Openverse 的 CC0、" +
            "Public domain 或 CC BY 授权；发布时请保留署名。"
        pickerDialog("素材来源") { box, _ ->
            val area = JTextArea(text, 14, 52).apply {
                lineWrap = true; wrapStyleWord = true; isEditable = false
                background = Pal.inset; foreground = Pal.text; font = uiFont(13f)
                border = EmptyBorder(12, 14, 12, 14)
            }
            box.add(scrollOf(area).apply { preferredSize = Dimension(540, 340) })
            box.add(Box.createVerticalStrut(10))
            box.add(FlatButton("复制署名", true) {
                Toolkit.getDefaultToolkit().systemClipboard
                    .setContents(StringSelection(text), null)
                status("署名已复制")
            })
        }
    }
    /** AI command window: MV production commands ONLY (Android whitelist port). */
    fun runMvCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty()) return
        fun done(msg: String) {
            saveProps(); transitionPreview(); status("指令：$msg")
            if (tab == 2) rebuildControl()
        }
        when {
            cmd.contains("导出") || cmd.contains("生成视频") -> { status("指令：导出"); exportVideo() }
            cmd.contains("播放") || cmd.contains("暂停") -> { togglePlay(); done("播放/暂停") }
            cmd.contains("换一批") || cmd.contains("换素材") || cmd.contains("重新找") -> {
                clearFootageCache()
                style = style.copy(footageImages = emptyList(), footageCredits = emptyList(), footageFrames = emptyList())
                ensureRealFootage(); done("换一批实景素材")
            }
            cmd.contains("找素材") || cmd.contains("实景") -> { ensureRealFootage(); done("找实景素材") }
            cmd.contains("来源") || cmd.contains("署名") -> showCredits()
            footagePresets.any { cmd.contains(it) || cmd.contains(it.take(2)) } ->
                applyFootageStyle(footagePresets.first { cmd.contains(it) || cmd.contains(it.take(2)) })
            cmd.contains("风格") -> {
                val custom = cmd.substringBefore("风格").trim()
                    .removePrefix("换").removePrefix("用").removePrefix("要").trim()
                if (custom.isNotEmpty()) applyFootageStyle(custom)
                else status("指令：说清风格，如「老城区黄昏风格」")
            }
            cmd.contains("字幕大") || cmd.contains("歌词大") || cmd.contains("字大") -> {
                style = style.copy(fontScale = (style.fontScale + 0.1f).coerceAtMost(1.5f))
                done("歌词字号加大")
            }
            cmd.contains("字幕小") || cmd.contains("歌词小") || cmd.contains("字小") -> {
                style = style.copy(fontScale = (style.fontScale - 0.1f).coerceAtLeast(0.7f))
                done("歌词字号减小")
            }
            cmd.contains("转场") || footageTransitions.drop(1).any { cmd.contains(it) } -> {
                val id = footageTransitions.indexOfFirst { it.length > 2 && cmd.contains(it) }
                    .takeIf { it > 0 } ?: if (cmd.contains("自动")) 0 else -1
                if (id >= 0) {
                    style = style.copy(footageTransition = id)
                    done("转场：${footageTransitions[id]}")
                } else status("指令：转场可选 自动轮换/淡入淡出/缩放/平移/滑动/模糊")
            }
            cmd.contains("倒数") -> {
                style = style.copy(showIntroDots = !cmd.contains("关"))
                done("片头倒数点${if (style.showIntroDots) "开" else "关"}")
            }
            cmd.contains("频谱") -> {
                style = style.copy(showSpectrum = !cmd.contains("关"))
                done("频谱${if (style.showSpectrum) "开" else "关"}")
            }
            cmd.contains("翻译") -> {
                style = style.copy(showTrans = !cmd.contains("关"))
                done("翻译${if (style.showTrans) "开" else "关"}")
            }
            cmd.contains("逐字") -> {
                style = style.copy(karaoke = !cmd.contains("关"))
                done("逐字${if (style.karaoke) "开" else "关"}")
            }
            cmd.contains("竖屏") -> {
                style = style.copy(aspect = 1, vertical = true); res = 1080; fps = 60
                done("竖屏 1080×1920")
            }
            cmd.contains("横屏") -> {
                style = style.copy(aspect = 0, vertical = false); res = 1440; fps = 60
                done("横屏 2K60")
            }
            cmd.contains("水印") -> {
                val wm = cmd.substringAfter("水印").trim()
                    .removePrefix("改成").removePrefix("换成").trim()
                style = style.copy(watermark = wm); done("水印 ${wm.ifEmpty { "（关）" }}")
            }
            cmd.contains("提前") -> { offset -= 0.2; done("歌词提前 0.2s（偏移 ${"%.2f".format(offset)}s）") }
            cmd.contains("延后") || cmd.contains("推迟") -> {
                offset += 0.2; done("歌词延后 0.2s（偏移 ${"%.2f".format(offset)}s）")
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

    // ---------- align / lyrics (ported from Android Audio.kt / Core.kt) ----------
    /** Waveform align: duration ratio/shift + onset snap on the envelope. */
    fun alignCuesEnv(): String {
        val cues = song.cues
        if (cues.isEmpty()) return "没有歌词"
        val e = env ?: return "先上传音频"
        val audioDur = previewDuration()
        val lastCue = cues.last().t + 4
        var msg = ""
        if (lastCue > 10) {
            val ratio = audioDur / lastCue
            when {
                ratio in 0.97..1.03 -> {}
                ratio in 0.6..1.6 && abs(audioDur - lastCue) > 25 -> {
                    cues.forEach { it.t *= ratio }; msg = "按时长比例缩放"
                }
                abs(audioDur - lastCue) in 1.0..25.0 -> {
                    val shift = (audioDur - lastCue).coerceIn(-12.0, 12.0)
                    if (cues.first().t + shift >= 0) {
                        cues.forEach { it.t += shift }; msg = "整体平移 ${"%.1f".format(shift)}s"
                    }
                }
            }
        }
        var snapped = 0
        for (c in cues) {
            val center = (c.t * 100).toInt()
            var best = -1; var bestScore = 0f
            for (i in max(2, center - 120)..min(e.size - 3, center + 120)) {
                val score = (e[i] + e[i + 1]) - (e[i - 1] + e[i - 2])
                if (score > bestScore) { bestScore = score; best = i }
            }
            if (best >= 0 && bestScore > 0.02f) {
                val delta = (best / 100.0 - c.t).coerceIn(-0.8, 0.8)
                if (abs(delta) > 0.03) { c.t = max(0.0, c.t + delta * 0.7); snapped++ }
            }
        }
        cues.sortBy { it.t }; buildWords(cues)
        return "波形对齐完成${if (msg.isNotEmpty()) "（$msg）" else ""}，吸附 $snapped 句"
    }
    /** AI 自动对齐: Whisper (tiny bundled / base / small download) on a
     *  background thread; any failure falls back to waveform align. */
    fun aiAlign() {
        if (audioFile == null) { status("先上传音频"); return }
        if (song.cues.isEmpty()) { status("没有歌词"); return }
        if (aiAligning) { status("AI 对齐中…"); return }
        aiAligning = true
        status("AI 对齐中（${WhisperAlign.tiers[alignTier].label}，离线）…")
        val src = audioFile!!
        val tier = alignTier
        thread {
            try {
                // 16k mono mid-channel decode for alignment (vocals centered);
                // fall back to parsing the preview wav.
                val alignWav = File(cacheDir.apply { mkdirs() }, "align16k.wav")
                var decoded = try {
                    val p = ProcessBuilder(Ffmpeg.bin("ffmpeg"), "-y", "-v", "error",
                        "-i", src.absolutePath, "-vn",
                        "-af", "pan=mono|c0=0.5*c0+0.5*c1",
                        "-ar", "16000", "-c:a", "pcm_s16le", alignWav.absolutePath)
                        .redirectErrorStream(true).start()
                    p.inputStream.readBytes(); p.waitFor() == 0 && alignWav.exists()
                } catch (e: Exception) { false }
                if (!decoded) decoded = try {
                    val p = ProcessBuilder(Ffmpeg.bin("ffmpeg"), "-y", "-v", "error",
                        "-i", src.absolutePath, "-vn", "-ac", "1",
                        "-ar", "16000", "-c:a", "pcm_s16le", alignWav.absolutePath)
                        .redirectErrorStream(true).start()
                    p.inputStream.readBytes(); p.waitFor() == 0 && alignWav.exists()
                } catch (e: Exception) { false }
                val samples = if (decoded) WhisperAlign.readWav16k(alignWav)
                    else WhisperAlign.readWav16k(File(cacheDir, "preview.wav"))
                val msg = WhisperAlign.align(song.cues, samples, tier, env) { status(it) }
                SwingUtilities.invokeLater {
                    aiAligning = false
                    status(msg); rebuildControl(); updatePreview()
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    aiAligning = false
                    val msg = alignCuesEnv()
                    status("AI 对齐失败（${e.message}），已退回波形对齐：$msg")
                    rebuildControl(); updatePreview()
                }
            }
        }
    }
    fun mergeTranslation(imported: List<Cue>): Int {
        var n = 0
        for (imp in imported) {
            val txt = imp.zh.ifEmpty { imp.en }
            if (txt.isEmpty()) continue
            val near = song.cues.minByOrNull { abs(it.t - imp.t) }
            if (near != null && abs(near.t - imp.t) <= 1.5) { near.zh = txt; n++ }
        }
        if (n == 0 && imported.isNotEmpty()) {
            song.cues.forEachIndexed { i, c ->
                imported.getOrNull(i)?.let { c.zh = it.zh.ifEmpty { it.en }; n++ }
            }
        }
        return n
    }
    fun importLyricsFile(file: File, translation: Boolean) {
        thread {
            try {
                val text = file.readText()
                SwingUtilities.invokeLater {
                    if (translation) {
                        val imp = importLyrics(text, previewDuration())
                        val n = mergeTranslation(imp)
                        transSource = "导入翻译 · " + transCoverage(song)
                        status("翻译已合并 $n 行 · ${transCoverage(song)}")
                    } else {
                        song.cues = importLyrics(text, previewDuration())
                        transSource = "导入歌词 · " + transCoverage(song)
                        status("歌词已导入 ${song.cues.size} 行")
                    }
                    rebuildControl(); updatePreview()
                }
            } catch (e: Exception) { status("导入失败：${e.message}") }
        }
    }
    fun pickLyricsFile(translation: Boolean) {
        val chooser = JFileChooser().apply {
            dialogTitle = if (translation) "导入翻译文件" else "导入歌词文件"
        }
        if (chooser.showOpenDialog(preview) == JFileChooser.APPROVE_OPTION)
            importLyricsFile(chooser.selectedFile, translation)
    }
    fun saveTextFile(text: String, name: String) {
        val chooser = JFileChooser().apply {
            selectedFile = File(name); dialogTitle = "保存 $name"
        }
        if (chooser.showSaveDialog(preview) != JFileChooser.APPROVE_OPTION) return
        thread {
            try {
                chooser.selectedFile.writeText(text)
                status("${chooser.selectedFile.name} 已保存")
            } catch (e: Exception) { status("保存失败：${e.message}") }
        }
    }
    /** Per-cue editor dialog: editable table (time / 原文 / 翻译) + nudge. */
    fun showLyricEditor() {
        if (song.cues.isEmpty()) { status("没有歌词"); return }
        pickerDialog("逐句微调 / 编辑歌词") { box, close ->
            val cols = arrayOf("时间(s)", "原文", "翻译")
            val data = song.cues.map { arrayOf<Any>("%.2f".format(it.t), it.en, it.zh) }
                .toTypedArray()
            val model = object : javax.swing.table.DefaultTableModel(data, cols) {
                override fun isCellEditable(r: Int, c: Int) = true
            }
            val table = JTable(model).apply {
                font = uiFont(13.5f); rowHeight = 30
                background = Pal.inset; foreground = Pal.text
                selectionBackground = Pal.rose; selectionForeground = Color.WHITE
                gridColor = Pal.card
                columnModel.getColumn(0).preferredWidth = 80
                columnModel.getColumn(1).preferredWidth = 260
                columnModel.getColumn(2).preferredWidth = 220
            }
            val idx = song.cues.indexOfLast { it.t <= now() + offset }.coerceAtLeast(0)
            table.setRowSelectionInterval(idx, idx)
            box.add(scrollOf(table).apply { preferredSize = Dimension(580, 380) })
            box.add(Box.createVerticalStrut(10))
            val nudgeRow = rowOf()
            for ((label, d) in listOf("-0.5s" to -0.5, "-0.1s" to -0.1, "+0.1s" to 0.1, "+0.5s" to 0.5)) {
                nudgeRow.add(SmallButton(label) {
                    val r = table.selectedRow
                    if (r >= 0) {
                        val t = (model.getValueAt(r, 0).toString().toDoubleOrNull() ?: 0.0) + d
                        model.setValueAt("%.2f".format(max(0.0, t)), r, 0)
                    }
                })
            }
            box.add(nudgeRow)
            box.add(Box.createVerticalStrut(8))
            box.add(FlatButton("保存歌词", true) {
                if (table.isEditing) table.cellEditor.stopCellEditing()
                val newCues = mutableListOf<Cue>()
                for (r in 0 until model.rowCount) {
                    val t = model.getValueAt(r, 0).toString().toDoubleOrNull() ?: continue
                    newCues.add(Cue(t, model.getValueAt(r, 1).toString(),
                        model.getValueAt(r, 2).toString()))
                }
                newCues.sortBy { it.t }
                song.cues = newCues; buildWords(song.cues)
                transSource = transCoverage(song)
                status("歌词已更新 · $transSource")
                close(); rebuildControl(); updatePreview()
            })
        }
    }

    // ---------- export ----------
    fun resLabel() = listOf("720p", "1080p", "2K", "4K")[
        listOf(720, 1080, 1440, 2160).indexOf(res).coerceAtLeast(0)]
    fun videoBitrateLabel() = listOf("流畅", "主流", "高码率", "极致")[videoBitrateTier.coerceIn(0, 3)]
    fun exportSize(): Pair<Int, Int> = when (style.aspect) {
        1, 3 -> res to (res * 16 / 9) // vertical: res is the short-side tier
        2 -> (res * 2 / 3) to (res * 2 / 3)
        else -> (res * 16 / 9) to res
    }
    fun estVideoMbps(): Double {
        val (w, h) = when (style.aspect) {
            1, 3 -> res to (res * 16 / 9)
            2 -> (res * 2 / 3) to (res * 2 / 3)
            else -> (res * 16 / 9) to res
        }
        val mainstream = (w.toDouble() * h * fps * 0.12).coerceIn(2_800_000.0, 60_000_000.0)
        return mainstream * listOf(0.6, 1.0, 1.6, 2.5)[videoBitrateTier.coerceIn(0, 3)] / 1_000_000.0
    }
    fun estText(mbps: Double, mbMin: Double) =
        "当前约 ${"%.1f".format(mbps)} Mbps · 约 ${"%.0f".format(mbMin)} MB/分钟。主流为平台推荐档，默认。"
    /** Estimate numbers roll to new values in place (nonlinear), no rebuild. */
    fun refreshEstimate() {
        sections["s4"]?.setSummary("${resLabel()} ${fps}fps · ${videoBitrateLabel()}码率")
        val lbl = estimateLabel ?: return
        val targetMbps = estVideoMbps()
        val targetMbMin = targetMbps * 60 / 8 + audioBitrateKbps * 60 / 8000.0
        estAnim?.cancel()
        val fromMbps = shownMbps; val fromMbMin = shownMbMin
        estAnim = Anim(380) { f ->
            shownMbps = fromMbps + (targetMbps - fromMbps) * f
            shownMbMin = fromMbMin + (targetMbMin - fromMbMin) * f
            lbl.text = estText(shownMbps, shownMbMin)
        }
    }
    fun exportVideo() {
        if (exporting) { status("正在导出，先取消再来"); return }
        if (song.title.isEmpty()) { status("先生成歌曲，再导出"); return }
        if (!Ffmpeg.available()) {
            status("没找到 ffmpeg（便携包已内置，检查 ffmpeg 文件夹）"); return
        }
        val chooser = JFileChooser().apply {
            selectedFile = File("${song.artist} - ${song.title}.mp4")
            dialogTitle = "导出视频"
        }
        if (chooser.showSaveDialog(preview) != JFileChooser.APPROVE_OPTION) return
        val out = chooser.selectedFile
        val (w0, h0) = exportSize()
        val w = w0 - w0 % 2; val h = h0 - h0 % 2
        val range = trimRangeNow()
        val start = range.start
        val len = range.duration.coerceAtLeast(0.1)
        val mbps = estVideoMbps()
        val audio = audioFile
        val st = effectiveStyle()
        val songSnap = trimmedSongNow(); val offSnap = 0.0; val envSnap = env
        exporting = true
        playing = false; clip?.stop(); refreshPlayUi()
        SwingUtilities.invokeLater {
            exportProgress?.isVisible = true; exportProgress?.value = 0
            exportBtnRef?.label = "取消导出"
        }
        status("导出中 ${w}×$h ${fps}fps · ${"%.1f".format(mbps)} Mbps" +
            if (audio == null) "（无声）" else "")
        thread {
            try {
                val cmd = mutableListOf(Ffmpeg.bin("ffmpeg"), "-y", "-v", "error",
                    "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", "${w}x$h",
                    "-r", fps.toString(), "-i", "-")
                if (audio != null) {
                    cmd += listOf("-ss", start.toString(), "-i", audio.absolutePath)
                } else {
                    cmd += listOf("-f", "lavfi", "-i", "anullsrc=channel_layout=stereo:sample_rate=44100")
                }
                val af = mutableListOf<String>()
                if (normalize && audio != null) af += "loudnorm=I=-14:TP=-1.5:LRA=11"
                if (fade) {
                    if (fadeInSec > 0) af += "afade=t=in:st=0:d=$fadeInSec"
                    if (fadeOutSec > 0) af += "afade=t=out:st=${max(0.0, len - fadeOutSec)}:d=$fadeOutSec"
                }
                cmd += listOf("-map", "0:v", "-map", "1:a",
                    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-preset", "medium",
                    "-b:v", "${(mbps * 1000).roundToInt()}k",
                    "-maxrate", "${(mbps * 1200).roundToInt()}k",
                    "-bufsize", "${(mbps * 2000).roundToInt()}k",
                    "-c:a", "aac", "-b:a", "${audioBitrateKbps}k")
                if (af.isNotEmpty()) cmd += listOf("-af", af.joinToString(","))
                cmd += listOf("-t", len.toString(), "-movflags", "+faststart", out.absolutePath)
                val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
                exportProc = proc
                thread { // drain stderr so ffmpeg never blocks on a full pipe
                    try { proc.inputStream.readBytes() } catch (_: Exception) {}
                }
                val frame = BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR)
                val total = (len * fps).roundToInt().coerceAtLeast(1)
                proc.outputStream.buffered(1 shl 20).use { os ->
                    for (i in 0 until total) {
                        if (!exporting) break
                        val t = i.toDouble() / fps // trimmed timeline; lyrics already cut/shifted
                        val local = t
                        val fadeAlpha = if (fade) min(
                            if (fadeInSec > 0) local / fadeInSec else 1.0,
                            if (fadeOutSec > 0) (len - local) / fadeOutSec else 1.0)
                            .coerceIn(0.0, 1.0) else 1.0
                        val g = frame.createGraphics()
                        drawFrame(g, w, h, songSnap, t, offSnap, st,
                            spectrumAtExport(envSnap, start + t), fadeAlpha.toFloat())
                        g.dispose()
                        val data = (frame.raster.dataBuffer as java.awt.image.DataBufferByte).data
                        os.write(data)
                        if (i % fps == 0 || i == total - 1) {
                            val pct = (i * 100 / total).coerceIn(0, 100)
                            SwingUtilities.invokeLater {
                                exportProgress?.value = pct
                                status("导出中 $pct% · ${w}×$h ${fps}fps")
                            }
                        }
                    }
                }
                val code = proc.waitFor()
                SwingUtilities.invokeLater {
                    exportProgress?.isVisible = false
                    exportBtnRef?.label = "⤓  生成视频并保存"
                    status(if (code == 0 && out.exists() && exporting)
                        "导出完成：${out.absolutePath}（${out.length() / 1024 / 1024} MB）"
                        else "导出失败或已取消（ffmpeg 退出码 $code）")
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    exportProgress?.isVisible = false
                    exportBtnRef?.label = "⤓  生成视频并保存"
                    status("导出失败：${e.message}")
                }
            } finally { exporting = false; exportProc = null }
        }
    }
    private fun spectrumAtExport(e: FloatArray?, t: Double): FloatArray? {
        if (e == null) return null
        val buf = FloatArray(64); val c = (t * 100).toInt()
        for (i in 0 until 64) buf[i] = (e.getOrElse(c - 32 + i) { 0f }) * 2.2f
        return buf
    }
    fun cancelExport() {
        exporting = false
        exportProc?.destroy()
        exportProgress?.isVisible = false
        exportBtnRef?.label = "⤓  生成视频并保存"
        status("已取消导出")
    }
    fun saveCover(w: Int, h: Int, name: String) {
        if (song.title.isEmpty()) { status("先生成一首歌"); return }
        val chooser = JFileChooser().apply {
            selectedFile = File("${song.title}-$name.png"); dialogTitle = "保存封面"
        }
        if (chooser.showSaveDialog(preview) != JFileChooser.APPROVE_OPTION) return
        val st = if (h > w) style.copy(vertical = true) else style
        thread {
            try {
                ImageIO.write(drawCover(song, w, h, st), "png", chooser.selectedFile)
                status("封面已保存：${chooser.selectedFile.absolutePath}")
            } catch (e: Exception) { status("封面保存失败：${e.message}") }
        }
    }

    // ---------- cover copy (ported from Android) ----------
    fun defaultTitles(): String {
        val cue = song.cues.filter { it.en.isNotBlank() }.maxByOrNull { it.en.length }
        val cueText = cue?.zh?.takeIf { it.isNotBlank() } ?: cue?.en ?: ""
        val hooks = listOf(
            if (cueText.length in 4..28) cueText else "把日子调成静音，只留一首歌的时间",
            "把日子调成静音，只留一首歌的时间",
            "深夜单曲循环，越听越上头",
            "开口就上头，听完这一首")
        val hook = hooks[coverBatch % hooks.size]
        val albumText = if (song.album.isNotBlank()) "，收在专辑《${song.album}》里" else ""
        val artistTag = song.artist.replace(Regex("""[^\p{L}\p{N}]"""), "")
        val para2 = if (cueText.isNotBlank())
            "歌词里那句「$cueText」最抓人。剩下的不用多说，交给旋律自己讲完。"
        else "把日子调成静音，只留一首歌的时间。听完这一遍，再决定要不要单曲循环。"
        return listOf(
            "「$hook」| ${song.artist}《${song.title}》", "",
            "《${song.title}》是 ${song.artist} 的一首歌$albumText。不用想太多，戴上耳机，完整听一遍。", "",
            para2, "",
            listOf("#$artistTag", "#宝藏歌曲", "#小众音乐", "#深夜歌单", "#单曲循环")
                .filter { it.length > 1 }.joinToString(" ")
        ).joinToString("\n")
    }
    fun pollinationsBg(): BufferedImage? {
        val prompt = "minimal liquid glass abstract background, gaussian blur soft color halos, " +
            "pure black base with rose pink and deep indigo glow, translucent glass, generous negative space, " +
            "song mood: ${song.title} ${song.artist}, no text, no letters, no watermark, no people, no clutter, no collage"
        return loadImage("https://image.pollinations.ai/prompt/${enc(prompt)}" +
            "?width=1280&height=800&nologo=true&seed=${(Math.random() * 99999).toInt()}")
    }
    fun copyText(s: String, msg: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(s), null)
        status(msg)
    }

    // ---------- playlist ----------
    fun importPlaylist() {
        val input = playlistLink.trim()
        if (input.isEmpty()) { status("先粘贴公开歌单链接"); return }
        saveProps()
        status("导入歌单中…")
        thread {
            try {
                val (name, tracks) = fetchPlaylist(input)
                for (tr in tracks.take(60)) {
                    if (tr.coverUrl.isNotEmpty() && !playlistThumbs.containsKey(tr.coverUrl))
                        loadImage(tr.coverUrl)?.let { playlistThumbs[tr.coverUrl] = it }
                }
                SwingUtilities.invokeLater {
                    playlistName = name; playlistTracks = tracks
                    status("已导入 $name · ${tracks.size} 首，点一首生成")
                    rebuildAll()
                }
            } catch (e: Exception) { status("导入失败：${e.message}") }
        }
    }
    fun generateFromTrack(tr: PlaylistTrack) {
        status("生成中：${tr.title}")
        thread {
            try {
                val s = fetchSong("${tr.title} ${tr.artist}".trim())
                SwingUtilities.invokeLater {
                    tab = 0; nav.animatePill()
                    applySong(s)
                    rebuildAll()
                }
            } catch (e: Exception) { status("生成失败：${e.message}") }
        }
    }

    // ---------- draft JSON (manual, same shape as Android) ----------
    fun draftToJson(): String {
        val sb = StringBuilder()
        fun q(s: String) = "\"${jsonEsc(s)}\""
        sb.append("{\n")
        sb.append("  \"title\": ${q(song.title)}, \"artist\": ${q(song.artist)}, ")
        sb.append("\"album\": ${q(song.album)}, \"coverUrl\": ${q(song.coverUrl)},\n")
        sb.append("  \"duration\": ${song.duration}, \"res\": $res, \"fps\": $fps, ")
        sb.append("\"offset\": $offset, \"palette\": \"黑玫红\",\n")
        sb.append("  \"style\": {")
        sb.append("\"showTrans\": ${style.showTrans}, \"showSpectrum\": ${style.showSpectrum}, ")
        sb.append("\"spectrumStyle\": ${style.spectrumStyle}, \"footageTransition\": ${style.footageTransition}, ")
        sb.append("\"showIntroDots\": ${style.showIntroDots}, ")
        sb.append("\"customCoverX\": ${style.customCoverX}, \"customCoverY\": ${style.customCoverY}, ")
        sb.append("\"customTitleX\": ${style.customTitleX}, \"customTitleY\": ${style.customTitleY}, ")
        sb.append("\"customLyricX\": ${style.customLyricX}, \"customLyricY\": ${style.customLyricY}, ")
        sb.append("\"customCoverScale\": ${style.customCoverScale}, ")
        sb.append("\"showTonearm\": ${style.showTonearm}, \"liquefy\": ${style.liquefy}, ")
        sb.append("\"grain\": ${style.grain}, \"watermark\": ${q(style.watermark)}, ")
        sb.append("\"hook\": ${q(style.hook)}, \"blur\": ${style.blur}, ")
        sb.append("\"darken\": ${style.darken}, \"fontScale\": ${style.fontScale}, ")
        sb.append("\"vertical\": ${style.vertical}, \"layout\": ${style.layout}, ")
        sb.append("\"align\": ${style.align}, \"transFirst\": ${style.transFirst}, ")
        sb.append("\"aspect\": ${style.aspect}, \"karaoke\": ${style.karaoke}, ")
        sb.append("\"template\": ${style.template}, \"fontFamily\": ${style.fontFamily}},\n")
        sb.append("  \"cues\": [")
        sb.append(song.cues.joinToString(", ") {
            "{\"t\": ${it.t}, \"en\": ${q(it.en)}, \"zh\": ${q(it.zh)}}"
        })
        sb.append("]\n}")
        return sb.toString()
    }
    fun importDraftFile(file: File) {
        thread {
            try {
                val root = Json.parse(file.readText()).asObj()
                    ?: throw Exception("不是草稿 JSON")
                val s = Song(
                    title = root.optString("title"), artist = root.optString("artist"),
                    coverUrl = root.optString("coverUrl"), album = root.optString("album"),
                    duration = root.optDouble("duration"))
                root.get("cues").asArr()?.forEach { item ->
                    val o = item.asObj() ?: return@forEach
                    s.cues.add(Cue(o.optDouble("t"), o.optString("en"), o.optString("zh")))
                }
                buildWords(s.cues)
                if (s.coverUrl.isNotEmpty()) s.cover = loadCover(s.coverUrl)
                val st = root.get("style").asObj()
                SwingUtilities.invokeLater {
                    song = s
                    res = root.optDouble("res", 1440.0).toInt()
                    fps = root.optDouble("fps", 60.0).toInt()
                    offset = root.optDouble("offset")
                    if (st != null) style = style.copy(
                        showTrans = st["showTrans"] as? Boolean ?: true,
                        showSpectrum = st["showSpectrum"] as? Boolean ?: true,
                        spectrumStyle = st.optDouble("spectrumStyle").toInt().coerceIn(0, 7),
                        footageTransition = st.optDouble("footageTransition").toInt().coerceIn(0, 5),
                        showIntroDots = st["showIntroDots"] as? Boolean ?: true,
                        customCoverX = st.optDouble("customCoverX", 0.27).toFloat(),
                        customCoverY = st.optDouble("customCoverY", 0.50).toFloat(),
                        customTitleX = st.optDouble("customTitleX", 0.68).toFloat(),
                        customTitleY = st.optDouble("customTitleY", 0.28).toFloat(),
                        customLyricX = st.optDouble("customLyricX", 0.68).toFloat(),
                        customLyricY = st.optDouble("customLyricY", 0.62).toFloat(),
                        customCoverScale = st.optDouble("customCoverScale", 1.0).toFloat().coerceIn(0.5f, 1.6f),
                        showTonearm = st["showTonearm"] as? Boolean ?: false,
                        liquefy = st["liquefy"] as? Boolean ?: false,
                        grain = st["grain"] as? Boolean ?: false,
                        watermark = st.optString("watermark").ifEmpty { "@hANDs_dB" },
                        hook = st.optString("hook"),
                        blur = st.optDouble("blur", 55.0).toFloat(),
                        darken = st.optDouble("darken", 0.45).toFloat(),
                        fontScale = st.optDouble("fontScale", 1.0).toFloat(),
                        vertical = st["vertical"] as? Boolean ?: false,
                        layout = st.optDouble("layout").toInt(),
                        align = st.optDouble("align").toInt(),
                        transFirst = st["transFirst"] as? Boolean ?: false,
                        aspect = st.optDouble("aspect").toInt(),
                        karaoke = st["karaoke"] as? Boolean ?: false,
                        template = st.optDouble("template").toInt().takeIf { it in 0..25 || it in 27..36 } ?: 0,
                        fontFamily = st.optDouble("fontFamily").toInt())
                    transSource = transCoverage(song)
                    saveProps()
                    status("草稿已导入：${song.title}")
                    rebuildAll(); transitionPreview()
                }
            } catch (e: Exception) { status("草稿导入失败：${e.message}") }
        }
    }
    fun restoreDefaults() {
        song = Song(); style = DStyle(); res = 1440; fps = 60
        videoBitrateTier = 1; audioBitrateKbps = 320; offset = 0.0
        normalize = true; fade = true; fadeInSec = 1f; fadeOutSec = 1.5f
        resetTrim()
        coverTitles = ""; coverBatch = 0; transSource = "—"
        collapsed = mutableSetOf("s1", "s2", "s3", "s4")
        previewClock = 0.0; playing = false
        saveProps()
        status("已恢复默认：2K60 大封面 翻译+频谱 水印 @hANDs_dB")
        rebuildAll(); transitionPreview()
    }

    // ---------- layout ----------
    fun buildRoot(): JPanel {
        loadProps()
        rootPanel = JPanel(BorderLayout()).apply { background = Pal.bg }
        nav = NavRail(this)
        rootPanel.add(nav, BorderLayout.WEST)
        preview = PreviewPanel(this)
        centerHost = JPanel(BorderLayout()).apply { background = Pal.bg }
        controlHost = JPanel(BorderLayout()).apply {
            background = Pal.bg; preferredSize = Dimension(472, 800)
        }
        rootPanel.add(centerHost, BorderLayout.CENTER)
        rootPanel.add(controlHost, BorderLayout.EAST)
        statusLabel = flatLabel(statusText(), 12.5f, false, true)
        val statusBar = JPanel(BorderLayout(12, 0)).apply {
            background = Pal.card; border = EmptyBorder(8, 16, 8, 16)
            add(statusLabel, BorderLayout.CENTER)
            add(flatLabel("Ctrl+O 音频 · Ctrl+E 导出 · Ctrl+L 链接 · 空格播放",
                11.5f, false, true), BorderLayout.EAST)
        }
        statusBarRef = statusBar
        rootPanel.add(statusBar, BorderLayout.SOUTH)
        rootPanel.transferHandler = fileDropHandler()
        installShortcuts(rootPanel)
        rebuildAll(animate = false)
        // playback ticker (~30fps preview while playing)
        Timer(33, null).apply {
            addActionListener {
                val t = System.currentTimeMillis()
                if (playing && clip != null && isTrimmed() && now() >= trimRangeNow().end - 0.03) {
                    clip?.stop(); playing = false; previewClock = trimRangeNow().end
                    refreshPlayUi()
                }
                if (playing && clip == null) {
                    val r = trimRangeNow()
                    if (previewClock < r.start) previewClock = r.start
                    previewClock += (t - lastTick) / 1000.0
                    if (previewClock >= r.end) {
                        previewClock = r.end; playing = false; refreshPlayUi()
                    }
                }
                lastTick = t
                if (playing) {
                    updatePreview(); refreshPlayUi()
                    wave?.repaint()
                }
            }
            start()
        }
        return rootPanel
    }
    fun statusText(): String = when {
        song.title.isNotEmpty() ->
            "${song.title} - ${song.artist} · 歌词 ${song.cues.size} 行 · $transSource"
        tab == 1 -> "粘贴公开歌单链接，点一首直接生成"
        tab == 2 -> "实景混剪：按歌词和曲风找真实素材，不生成图片"
        tab == 3 -> "封面图 + 标题文案，横竖三种尺寸保存"
        tab == 4 -> if (communityOnline) "☁ 已连接" else "☁ 未连接"
        else -> "粘贴链接生成，或拖入音频文件"
    }
    fun installShortcuts(root: JPanel) {
        val im = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
        val am = root.actionMap
        fun bind(key: String, name: String, action: () -> Unit) {
            im.put(KeyStroke.getKeyStroke(key), name)
            am.put(name, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent) = action()
            })
        }
        bind("ctrl O", "open") { pickAudio() }
        bind("ctrl E", "export") { exportVideo() }
        bind("ctrl L", "link") {
            if (tab != 0 && tab != 2) switchTab(0)
            linkFieldRef?.requestFocusInWindow(); linkFieldRef?.selectAll()
        }
        for (i in 0..5) bind("ctrl ${i + 1}", "tab$i") { switchTab(i) }
        bind("F1", "help") { showShortcuts() }
        fun typing(): Boolean {
            val fo = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
            return fo is JTextField || fo is JTextArea || fo is JPasswordField
        }
        bind("SPACE", "play") { if (!typing()) togglePlay() }
        bind("LEFT", "back") { if (!typing()) seekTo(now() - 5) }
        bind("RIGHT", "fwd") { if (!typing()) seekTo(now() + 5) }
        bind("UP", "prevCue") {
            if (!typing()) {
                val prev = song.cues.lastOrNull { it.t + offset < now() - 0.5 }
                if (prev != null) seekTo(prev.t + offset)
            }
        }
        bind("DOWN", "nextCue") {
            if (!typing()) {
                val next = song.cues.firstOrNull { it.t + offset > now() + 0.1 }
                if (next != null) seekTo(next.t + offset)
            }
        }
    }
    fun switchTab(i: Int) {
        if (tab == i) return
        tab = i
        if (i != 5) settingsPage = null
        nav.animatePill()
        rebuildAll(animate = true)
        status(statusText())
    }
    /** Rebuild center+control for current tab with fade/slide; preview pinned. */
    fun rebuildAll(animate: Boolean = true) {
        rootPanel.background = Pal.bg
        centerHost.background = Pal.bg
        controlHost.background = Pal.bg
        statusBarRef?.background = Pal.card
        centerHost.removeAll()
        centerHost.add(buildCenter(), BorderLayout.CENTER)
        rebuildControl(animate)
        centerHost.revalidate(); centerHost.repaint()
        nav.repaint()
        refreshPlayUi()
    }
    private var lastControlTab = -1
    fun rebuildControl(animate: Boolean = true) {
        // Same-tab rebuilds are in-place updates: keep scroll position and
        // skip the slide-in, so nothing flashes or jumps to the top.
        val sameTab = tab == lastControlTab
        val oldScroll = if (controlHost.componentCount > 0) controlHost.getComponent(0) as? JScrollPane else null
        val savedY = if (sameTab) oldScroll?.viewport?.viewPosition?.y ?: 0 else 0
        lastControlTab = tab
        val content = when (tab) {
            0 -> buildFlow(aiMv = false)
            1 -> buildPlaylistControl()
            2 -> buildFlow(aiMv = true)
            3 -> buildCoverControl()
            4 -> buildCommunityControl()
            else -> buildSettingsControl()
        }
        val scroll = scrollOf(content)
        scroll.viewport.background = Pal.bg
        controlHost.removeAll()
        controlHost.add(scroll, BorderLayout.CENTER)
        controlHost.revalidate(); controlHost.repaint()
        if (savedY > 0) SwingUtilities.invokeLater {
            val maxY = max(0, scroll.viewport.view.height - scroll.viewport.height)
            scroll.viewport.viewPosition = Point(0, savedY.coerceIn(0, maxY))
        }
        if (animate && !sameTab) slideIn(content)
        else if (sameTab) {
            val orig = content.border
            Anim(220, ::easeOut) { f ->
                val dy = ((1f - f.coerceIn(0f, 1f)) * 6).roundToInt()
                content.border = EmptyBorder(16 + dy, 16, 24, 16)
                content.revalidate()
            }
            Timer(240, null).apply {
                isRepeats = false
                addActionListener { content.border = orig; content.revalidate() }
                start()
            }
        }
        refreshEstimate()
    }
    /** Tab fade/slide: content slides in from the right, nonlinear. */
    private fun slideIn(content: JComponent) {
        val orig = content.border
        Anim(340, ::easeOvershoot) { f ->
            val dx = ((1f - f.coerceIn(0f, 1f)) * 26).roundToInt()
            content.border = EmptyBorder(16, 16 + dx, 24, 16)
            content.revalidate()
        }
        Timer(360, null).apply {
            isRepeats = false
            addActionListener { content.border = orig; content.revalidate() }
            start()
        }
    }
    fun buildCenter(): JComponent = when (tab) {
        1 -> buildPlaylistCenter()
        3 -> buildCoverCenter()
        4 -> scrollOf(buildCommunityCenter()).apply { viewport.background = Pal.bg }
        else -> {
            // pinned preview + transport
            val wrap = JPanel(BorderLayout()).apply { background = Pal.bg }
            wrap.add(preview, BorderLayout.CENTER)
            playBtn = FlatButton(if (playing) "⏸ 暂停" else "▶ 预览", true, "播放/暂停（空格）") {
                togglePlay()
            }
            timeLabel = flatLabel("${fmtTime(now())} / ${fmtTime(previewDuration())}", 13f, true, true)
            val transport = JPanel(BorderLayout(14, 0)).apply {
                background = Pal.bg; border = EmptyBorder(4, 28, 14, 28)
                add(playBtn, BorderLayout.WEST)
                add(flatLabel("滚轮快退快进 · 点击画面播放/暂停 · 右键菜单", 12f, false, true),
                    BorderLayout.CENTER)
                add(timeLabel, BorderLayout.EAST)
            }
            wrap.add(transport, BorderLayout.SOUTH)
            wrap
        }
    }
    private fun controlColumn(): JPanel = ScrollablePanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS); background = Pal.bg
        border = EmptyBorder(16, 16, 24, 16)
    }
    private fun section(key: String, icon: String, title: String, summary: String,
                        body: (JPanel) -> Unit): Section {
        val sec = Section(key, icon, title, summary, key !in collapsed) { s, opening ->
            if (opening) {
                collapsed.remove(key)
                if (accordionExclusive) for (other in listOf("s1", "s2", "s3", "s4")) {
                    if (other != key && other !in collapsed) {
                        collapsed.add(other)
                        sections[other]?.setOpen(false, notify = false)
                    }
                }
            } else collapsed.add(key)
        }
        sections[key] = sec
        body(sec.body)
        return sec
    }

    // ---------- 生成 / AI MV flow (shared, Android order) ----------
    fun buildFlow(aiMv: Boolean): JPanel {
        val col = controlColumn()
        // 1 · 歌曲
        col.add(section("s1", "♪", "1 · 歌曲",
            if (song.title.isEmpty()) "未生成" else song.title) { c ->
            c.add(flatLabel("支持网易云 QQ Spotify Apple YouTube", 12.5f, false, true))
            c.add(Box.createVerticalStrut(8))
            val clearable = ClearableField("", linkText) { linkText = "" }
            linkFieldRef = clearable.field
            clearable.field.toolTipText = "粘贴链接，或输入「歌名 歌手」搜索（Ctrl+L）"
            clearable.field.addActionListener { generate() }
            c.add(clearable)
            c.add(Box.createVerticalStrut(10))
            c.add(FlatButton("♪  生成", true, "回车") { generate() })
            c.add(Box.createVerticalStrut(8))
            if (song.sameNameCandidates.size > 1) {
                val entry = PickerEntry("♪",
                    "同名歌手 · ${song.sameNameCandidates.size} 位",
                    song.artist.ifEmpty { "选一下歌手" },
                    "全部同名歌手都在二级菜单里，点开可换") { e -> showSameNamePicker(e) }
                sameNameEntryRef = entry
                c.add(entry)
                c.add(Box.createVerticalStrut(8))
            }
            if (audioFile == null) {
                c.add(FlatButton("⤒  上传本地音频", false, "Ctrl+O，也可拖进窗口") { pickAudio() })
            } else {
                val audioRow = JPanel(BorderLayout(8, 0)).apply {
                    isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, 46)
                }
                audioRow.add(FlatButton("⤒  替换音频 · ${audioName.ifEmpty { "已载入" }}",
                    false, "Ctrl+O") { pickAudio() }, BorderLayout.CENTER)
                audioRow.add(FlatButton("✕", false, "移除音频") { removeAudio() },
                    BorderLayout.EAST)
                c.add(audioRow)
            }
            c.add(Box.createVerticalStrut(8))
            c.add(FlatButton("▧  换封面图", false, "也可拖入图片") { pickCover() })
            c.add(Box.createVerticalStrut(8))
            c.add(wrapLabel("音频本地上传，不提供在线下载。${transCoverage(song)}", 12f))
            if (song.title.isNotEmpty()) {
                c.add(fieldLabel("歌名 / 歌手 / 专辑"))
                val titleEt = FlatField("歌名", song.title)
                val artistEt = FlatField("歌手", song.artist)
                val albumEt = FlatField("专辑（可空）", song.album)
                songTitleFieldRef = titleEt; songArtistFieldRef = artistEt
                songAlbumFieldRef = albumEt
                c.add(titleEt); c.add(Box.createVerticalStrut(8))
                c.add(artistEt); c.add(Box.createVerticalStrut(8))
                c.add(albumEt); c.add(Box.createVerticalStrut(8))
                c.add(rowOf(SmallButton("应用歌名歌手专辑") {
                    song.title = titleEt.text.trim()
                    song.artist = artistEt.text.trim()
                    song.album = albumEt.text.trim()
                    status("已更新：${song.title} - ${song.artist}")
                    rebuildControl(); transitionPreview()
                }))
            }
        })
        col.add(Box.createVerticalStrut(14))
        // 2 · 对齐
        col.add(section("s2", "◎", "2 · 对齐",
            if (audioFile == null) "未上传音频" else "偏移 ${"%.2f".format(offset)}s") { c ->
            val w = WaveCanvas(this); wave = w
            c.add(w)
            c.add(Box.createVerticalStrut(8))
            c.add(rowOf(
                SmallButton("波形对齐", "按波形起音吸附每句歌词") {
                    if (audioFile == null) status("先上传音频")
                    else {
                        status(alignCuesEnv())
                        rebuildControl(); updatePreview()
                    }
                },
                SmallButton("AI 自动对齐", "Whisper 识别人声对齐歌词，离线") { aiAlign() },
                SmallButton(if (tapMode) "退出点按" else "点按对齐", "播放时逐句点按") {
                    tapMode = !tapMode; tapIdx = 0; rebuildControl()
                }))
            c.add(fieldLabel("AI 对齐模型"))
            c.add(Segmented(listOf("快速 tiny", "准确 base", "最准 small"), alignTier,
                "准确/最准首次使用需下载模型，之后离线") { i ->
                alignTier = i; saveProps()
                status("AI 对齐模型：${WhisperAlign.tiers[i].label}" +
                    if (i == 0) "（内置，离线）"
                    else "（首次下载约 ${WhisperAlign.tiers[i].downloadMb}MB，之后离线）")
            })
            c.add(Box.createVerticalStrut(6))
            c.add(wrapLabel("快速 tiny 内置离线 · 准确 base 首次下载约 77MB · " +
                "最准 small 约 249MB，下载后离线可用，音频不离开本机。", 12f))
            if (tapMode) {
                val next = song.cues.getOrNull(tapIdx)
                c.add(Box.createVerticalStrut(8))
                c.add(flatLabel("点按对齐 ${tapIdx + 1}/${song.cues.size}：${next?.en ?: "完成"}",
                    14f, true))
                c.add(Box.createVerticalStrut(8))
                c.add(FlatButton("这一句开始了", true, "空格播放，听到这句开头就点") {
                    val cue = song.cues.getOrNull(tapIdx)
                    if (cue != null) {
                        cue.t = max(0.0, now() - 0.12); tapIdx++
                        if (tapIdx >= song.cues.size) {
                            song.cues.sortBy { it.t }; buildWords(song.cues)
                            tapMode = false; status("点按对齐完成")
                        }
                        rebuildControl(); updatePreview()
                    }
                }.apply { preferredSize = Dimension(10, 64); maximumSize = Dimension(Int.MAX_VALUE, 64) })
                c.add(rowOf(
                    SmallButton("跳过") { tapIdx++; rebuildControl() },
                    SmallButton("撤销") { tapIdx = max(0, tapIdx - 1); rebuildControl() },
                    SmallButton("重来") { tapIdx = 0; rebuildControl() }))
            }
            c.add(Box.createVerticalStrut(6))
            val offsetSlider = SliderRow("歌词偏移", offset.toFloat(), -3f, 3f,
                { "%.2fs".format(it) }, "正数延后") { v ->
                offset = v.toDouble(); updatePreview(); wave?.repaint()
                sections["s2"]?.setSummary("偏移 ${"%.2f".format(offset)}s")
            }
            c.add(offsetSlider)
            val fine = rowOf()
            for ((label, d) in listOf("-0.5" to -0.5, "-0.1" to -0.1, "+0.1" to 0.1, "+0.5" to 0.5)) {
                fine.add(SmallButton(label) {
                    offset += d
                    offsetSlider.setValue(offset.toFloat(), fire = false)
                    status("偏移 ${"%.2f".format(offset)}s")
                    sections["s2"]?.setSummary("偏移 ${"%.2f".format(offset)}s")
                    updatePreview(); wave?.repaint()
                })
            }
            fine.add(SmallButton("重新自动矫正") {
                if (audioFile == null) status("先上传音频")
                else {
                    offset = 0.0; status(alignCuesEnv())
                    rebuildControl(); updatePreview()
                }
            })
            c.add(fine)
            c.add(rowOf(
                SmallButton("自动找翻译") {
                    status("找翻译中…")
                    thread {
                        translateCues(song.cues)
                        SwingUtilities.invokeLater {
                            transSource = transCoverage(song); status(transSource)
                            rebuildControl(); updatePreview()
                        }
                    }
                },
                SmallButton("重新机翻") {
                    status("重新机翻中…")
                    thread {
                        song.cues.forEach { if (!mostlyHan(it.en)) it.zh = "" }
                        translateCues(song.cues)
                        SwingUtilities.invokeLater {
                            transSource = transCoverage(song); status(transSource)
                            rebuildControl(); updatePreview()
                        }
                    }
                }))
            c.add(Box.createVerticalStrut(8))
            c.add(FlatButton("逐句微调 / 编辑歌词") { showLyricEditor() })
            c.add(rowOf(
                SmallButton("导入歌词文件", "LRC / SRT / 纯文本，也可拖入") { pickLyricsFile(false) },
                SmallButton("导入翻译文件") { pickLyricsFile(true) },
                SmallButton("导出 SRT") {
                    saveTextFile(exportSRT(trimmedSongNow().cues, 0.0, trimRangeNow().duration),
                        "${song.title.ifEmpty { "lyrics" }}.srt")
                },
                SmallButton("导出 LRC") {
                    saveTextFile(exportLRC(trimmedSongNow().cues, 0.0),
                        "${song.title.ifEmpty { "lyrics" }}.lrc")
                }))
        })
        col.add(Box.createVerticalStrut(14))
        // 3 · 版式
        col.add(section("s3", "▦", "3 · 版式", "") { c ->
            c.add(fieldLabel("一键预设"))
            c.add(Segmented(listOf("横屏 · 2K60", "竖屏 · 9:16", "安全 · 不挡字"),
                when (style.aspect) { 3 -> 2; 1 -> 1; else -> 0 }) { i ->
                if (i == 2) { style = style.copy(aspect = 3, vertical = true, layout = 0); res = 1080; fps = 60 }
                else if (i == 1) { style = style.copy(aspect = 1, vertical = true, layout = 0); res = 1080; fps = 60 }
                else { style = style.copy(aspect = 0, vertical = false, layout = 0); res = 1440; fps = 60 }
                saveProps(); rebuildControl(); transitionPreview(); refreshEstimate()
            })
            if (aiMv) {
                c.add(fieldLabel("夜海 AI 全自动"))
                c.add(wrapLabel("一套固定模板，全自动生成：背景动画按每句歌词意境切场景色调与元素、按曲风能量控制推镜/涟漪/辉光，转场卡底鼓；左上歌名、右上 BPM、右侧计数随拍跳变、中文大字幕逐句卡点高亮、底部三组分频 dB HUD + 波形段落线。离线程序化动画，不用等找图。选歌、传音频，点下面一键生成，预览满意直接导出（默认 2K60）。"))
                c.add(Box.createVerticalStrut(8))
                c.add(FlatButton("✦ 一键全自动生成", true) {
                    if (song.title.isEmpty() && song.cues.isEmpty()) status("先在第 1 步粘链接生成歌曲，再传本地音频")
                    else {
                        val topAnim = animLibraryRanked(song).firstOrNull()
                        style = style.copy(template = topAnim?.first?.template ?: 35,
                            animEffect = (topAnim?.first?.state ?: 0) + 1,
                            aspect = 0, vertical = false,
                            showTrans = true, showSpectrum = true, footageStyle = "夜海 AI 全自动")
                        res = 1440; fps = 60; saveProps(); rebuildControl(); transitionPreview()
                        status("已全自动生成：≈${seaEstBpm(song)} BPM · ${song.cues.size} 句歌词逐句驱动背景 · 预览中，满意点导出")
                    }
                })
                c.add(Box.createVerticalStrut(8))
                c.add(wrapLabel("每首歌变的只有背景动画与数值/字幕内容，版式固定。实景配图已下线。", 12f))
                c.add(fieldLabel("动画素材库（按封面适合度排序）"))
                c.add(wrapLabel("适合度看主色和谐、明暗对比、纹理类型、复杂度不打架、主体不遮挡；换歌换封面自动重排，点一个手动套用，一键全自动用最高分。", 12f))
                val ranked = animLibraryRanked(song)
                ranked.take(6).forEachIndexed { i, (entry, score) ->
                    c.add(rowOf(SmallButton(
                        (if (i == 0) "★推荐 " else "") + "${entry.name} · 适合度 $score") {
                        style = style.copy(template = entry.template, animEffect = entry.state + 1, showIntroCard = entry.template == 36 || style.showIntroCard,
                            aspect = 0, vertical = false, showTrans = true, showSpectrum = true)
                        saveProps(); transitionPreview()
                        status("已套用动画「${entry.name}」（适合度 $score）：${entry.desc}")
                    }))
                }
                var cogCancelled = false
                c.add(rowOf(
                    SmallButton("AI 生成背景（可选）") {
                        if (zhipuKey.isBlank()) status("没填智谱 Key：设置 → AI 接口里填；不填就用程序化动画，照样出片")
                        else if (song.title.isEmpty()) status("先在第 1 步生成歌曲")
                        else {
                            cogCancelled = false
                            status("CogVideoX 生成背景中…进度只在本页，可取消")
                            val songSnap = song; val key = zhipuKey
                            thread {
                                try {
                                    val bytes = CogVideoXProvider.generate(seaBgPrompt(songSnap), key,
                                        { cogCancelled }) { msg -> SwingUtilities.invokeLater { status(msg) } }
                                    if (bytes == null) return@thread
                                    val dir = java.io.File(System.getProperty("user.home"), ".handsdb/cogvideo")
                                    dir.mkdirs()
                                    val mp4 = java.io.File(dir, "bg.mp4"); mp4.writeBytes(bytes)
                                    val frames = mutableListOf<java.awt.image.BufferedImage>()
                                    val ff = listOf("ffmpeg", "ffmpeg.exe").firstOrNull {
                                        try { ProcessBuilder(it, "-version").start().waitFor() == 0 }
                                        catch (e: Exception) { false } }
                                    if (ff != null) {
                                        ProcessBuilder(ff, "-y", "-i", mp4.absolutePath, "-vf", "fps=5,scale=1280:-2",
                                            java.io.File(dir, "f%03d.png").absolutePath)
                                            .redirectErrorStream(true).start().waitFor()
                                        dir.listFiles { f -> f.name.startsWith("f") && f.name.endsWith(".png") }
                                            ?.sortedBy { it.name }?.take(90)?.forEach { f ->
                                                javax.imageio.ImageIO.read(f)?.let { frames.add(it) } }
                                    }
                                    SwingUtilities.invokeLater {
                                        if (frames.isNotEmpty()) {
                                            style = style.copy(template = 35, aspect = 0, vertical = false,
                                                footageImages = frames, footageFrames = listOf(frames))
                                            saveProps(); transitionPreview()
                                            status("AI 背景已生成（${frames.size} 帧循环溶接），预览中，满意点导出")
                                        } else status("AI 背景抽帧失败（需 ffmpeg），已降级程序化动画")
                                    }
                                } catch (e: Exception) {
                                    SwingUtilities.invokeLater {
                                        status("AI 背景生成失败（${e.message}），已降级程序化动画") }
                                }
                            }
                        }
                    },
                    SmallButton("取消生成") { cogCancelled = true; status("正在取消…") }))
            } else {
                c.add(fieldLabel("版式"))
                c.add(Segmented(listOf("大封面", "黑胶", "居中字幕"), style.layout) { i ->
                    style = style.copy(layout = i); saveProps(); transitionPreview()
                })
                c.add(PickerEntry("▦", "视频模板", templateName(), "全部模板") {
                    showTemplatePicker(it)
                })
                c.add(PickerEntry("✥", "自定义模板编辑器", "拖动排版", "拖封面 / 标题 / 歌词块，保存为自定义版式") {
                    showCustomTemplateEditor()
                })
            }
            c.add(fieldLabel("画幅"))
            c.add(Segmented(listOf("16:9", "9:16", "1:1", "安全 9:16"), style.aspect) { i ->
                style = style.copy(aspect = i, vertical = i == 1 || i == 3)
                saveProps(); transitionPreview(); refreshEstimate()
            })
            c.add(PickerEntry("Aa", "歌词字体", fontName(), "中文 / English / 日本語 / 한국어") {
                showFontPicker(it)
            })
            c.add(PickerEntry("≋", "频谱样式", spectrumName(), "经典柱 / 镜像柱 / 波形线 / 圆点…") {
                showSpectrumPicker(it)
            })
            c.add(fieldLabel("对齐 / 翻译"))
            c.add(Segmented(listOf("左对齐", "居中", "右对齐"), style.align) { i ->
                style = style.copy(align = i); saveProps(); transitionPreview()
            })
            c.add(Box.createVerticalStrut(8))
            c.add(Segmented(listOf("原文为主", "译文为主"), if (style.transFirst) 1 else 0) { i ->
                style = style.copy(transFirst = i == 1); saveProps(); transitionPreview()
            })
            c.add(Box.createVerticalStrut(6))
            c.add(SliderRow("背景模糊", style.blur, 0f, 120f, { "%.0f".format(it) }) { v ->
                style = style.copy(blur = kotlin.math.round(v)); saveProps(); updatePreview()
            })
            c.add(SliderRow("背景压暗", style.darken, 0f, 0.9f, { "%.0f%%".format(it * 100) }) { v ->
                style = style.copy(darken = v); saveProps(); updatePreview()
            })
            c.add(SliderRow("歌词字号", style.fontScale, 0.7f, 1.5f, { "%.0f%%".format(it * 100) }) { v ->
                style = style.copy(fontScale = v); saveProps(); updatePreview()
            })
            c.add(fieldLabel("画面元素"))
            c.add(elementTiles(listOf(
                Triple("译", "翻译", style.showTrans to { v: Boolean ->
                    style = style.copy(showTrans = v); saveProps(); updatePreview() }),
                Triple("字", "逐字", style.karaoke to { v: Boolean ->
                    style = style.copy(karaoke = v); saveProps(); updatePreview() }),
                Triple("≋", "频谱", style.showSpectrum to { v: Boolean ->
                    style = style.copy(showSpectrum = v); saveProps(); updatePreview() }),
                Triple("▣", "片头", style.showIntroCard to { v: Boolean ->
                    style = style.copy(showIntroCard = v); saveProps(); updatePreview() }),
                Triple("◍", "液化", style.liquefy to { v: Boolean ->
                    style = style.copy(liquefy = v); saveProps(); updatePreview() }),
                Triple("✦", "胶片", style.grain to { v: Boolean ->
                    style = style.copy(grain = v); saveProps(); updatePreview() }),
                Triple("♫", "音量", normalize to { v: Boolean ->
                    normalize = v; saveProps() }),
                Triple("◐", "淡入淡出", fade to { v: Boolean ->
                    fade = v; saveProps() }),
                Triple("•••", "倒数点", style.showIntroDots to { v: Boolean ->
                    style = style.copy(showIntroDots = v); saveProps(); updatePreview() })
            )))
            c.add(Box.createVerticalStrut(6))
            c.add(SliderRow("片头时长", style.introCardSec, 1f, 6f, { "%.1f 秒".format(it) }) { v ->
                style = style.copy(introCardSec = v); saveProps(); updatePreview()
            })
            c.add(SliderRow("片头淡入", fadeInSec, 0f, 3f, { "%.1f 秒".format(it) }) { v ->
                fadeInSec = v; saveProps()
            })
            c.add(SliderRow("片尾淡出", fadeOutSec, 0f, 4f, { "%.1f 秒".format(it) }) { v ->
                fadeOutSec = v; saveProps()
            })
            c.add(fieldLabel("水印 / 钩子文案"))
            val wmEt = FlatField("水印", style.watermark)
            val hookEt = FlatField("钩子文案", style.hook)
            c.add(wmEt); c.add(Box.createVerticalStrut(8)); c.add(hookEt)
            c.add(rowOf(SmallButton("应用水印与钩子") {
                style = style.copy(watermark = wmEt.text, hook = hookEt.text)
                saveProps(); transitionPreview(); status("水印与钩子已应用")
            }))
        })
        col.add(Box.createVerticalStrut(14))
        // 4 · 导出
        col.add(section("s4", "⤓", "4 · 导出",
            "${resLabel()} ${fps}fps · ${videoBitrateLabel()}码率") { c ->
            c.add(wrapLabel(when {
                song.title.isEmpty() -> "先在第 1 步生成歌曲，再回来导出。"
                audioFile == null -> "还没有音频：可以先导出无声视频，或回第 1 步上传音频再导出带声音的。"
                else -> "音频已就绪，导出带声音的完整视频。"
            }, 13.5f, muted = false))
            c.add(flatLabel("✂ 剪切", 19f, true))
            val trimLbl = wrapLabel(trimSummaryText(), 15f, muted = false)
            trimSummaryLabel = trimLbl; c.add(trimLbl)
            c.add(wrapLabel("拖两端把手剪，拖中间整段移动，点空白处跳转。剪掉的段落不进视频，歌词自动删对应句，预览只播保留段。"))
            c.add(Box.createVerticalStrut(6))
            val tl = TrimTimeline(this); trimTimelineRef = tl; c.add(tl)
            c.add(Box.createVerticalStrut(6))
            c.add(Segmented(listOf("全曲", "15 秒", "30 秒", "60 秒", "自定义"),
                when {
                    !isTrimmed() -> 0
                    kotlin.math.abs(trimRangeNow().duration - 15) < 1 -> 1
                    kotlin.math.abs(trimRangeNow().duration - 30) < 1 -> 2
                    kotlin.math.abs(trimRangeNow().duration - 60) < 1 -> 3
                    else -> 4
                }) { i ->
                val len = listOf(0, 15, 30, 60, -1)[i]
                if (len < 0) status("拖时间轴两端把手自定义剪切")
                else if (len == 0) applyTrim(0.0, 0.0)
                else applyTrim(trimRangeNow().start, trimRangeNow().start + len)
            })
            c.add(rowOf(
                SmallButton("从当前设开始") { applyTrim(now(), trimRangeNow().end) },
                SmallButton("到当前设结束") { applyTrim(trimRangeNow().start, now()) },
                SmallButton("重置全曲") { applyTrim(0.0, 0.0) }))
            c.add(fieldLabel("画质 / 帧率"))
            c.add(Segmented(listOf("720p", "1080p", "2K", "4K"),
                listOf(720, 1080, 1440, 2160).indexOf(res).coerceAtLeast(0)) { i ->
                res = listOf(720, 1080, 1440, 2160)[i]; saveProps(); refreshEstimate()
            })
            c.add(Box.createVerticalStrut(8))
            c.add(Segmented(listOf("30fps", "60fps"), if (fps == 60) 1 else 0) { i ->
                fps = if (i == 1) 60 else 30; saveProps(); refreshEstimate()
            })
            c.add(fieldLabel("视频码率"))
            c.add(Segmented(listOf("流畅", "主流", "高码率", "极致"), videoBitrateTier) { i ->
                videoBitrateTier = i; saveProps(); refreshEstimate()
            })
            c.add(Box.createVerticalStrut(8))
            val est = flatLabel(estText(estVideoMbps(),
                estVideoMbps() * 60 / 8 + audioBitrateKbps * 60 / 8000.0), 12f, false, true)
            estimateLabel = est
            shownMbps = estVideoMbps()
            shownMbMin = shownMbps * 60 / 8 + audioBitrateKbps * 60 / 8000.0
            c.add(est)
            c.add(fieldLabel("音频码率"))
            c.add(Segmented(listOf("192k", "256k", "320k"),
                listOf(192, 256, 320).indexOf(audioBitrateKbps).coerceAtLeast(0)) { i ->
                audioBitrateKbps = listOf(192, 256, 320)[i]; saveProps(); refreshEstimate()
            })
            val prog = JProgressBar(0, 100).apply {
                isVisible = exporting; maximumSize = Dimension(Int.MAX_VALUE, 10)
                alignmentX = Component.LEFT_ALIGNMENT
                foreground = Pal.rose; background = Pal.inset; isBorderPainted = false
            }
            exportProgress = prog
            c.add(prog); c.add(Box.createVerticalStrut(8))
            val expBtn = FlatButton(if (exporting) "取消导出" else "⤓  生成视频并保存",
                true, "Ctrl+E") {
                if (exporting) cancelExport() else exportVideo()
            }
            exportBtnRef = expBtn
            c.add(expBtn)
            c.add(Box.createVerticalStrut(8))
            c.add(flatLabel("保存到你选择的文件夹。", 12f, false, true))
            c.add(fieldLabel("其他导出"))
            c.add(rowOf(
                SmallButton("封面 PNG") { saveCover(1280, 800, "cover") },
                SmallButton("双语 SRT") {
                    saveTextFile(exportSRT(song.cues, offset),
                        "${song.title.ifEmpty { "lyrics" }}.srt")
                },
                SmallButton("歌词 LRC") {
                    saveTextFile(exportLRC(song.cues, offset),
                        "${song.title.ifEmpty { "lyrics" }}.lrc")
                },
                SmallButton("素材来源") { showCredits() }))
        })
        return col
    }

    // ---------- 歌单 ----------
    fun buildPlaylistControl(): JPanel {
        val col = controlColumn()
        val sp = CardPanel()
        sp.add(flatLabel("Spotify", 17f, true)); sp.gap(8)
        sp.add(wrapLabel("官方授权登录需要把回调地址 handsdb://spotify-callback 注册到" +
            "系统里，桌面版还没法接这个回调，所以这里登录不了你的 Spotify 账号——" +
            "先用下面的「导入公开歌单」，公开链接不用登录。Client ID 可以先填好存着，" +
            "在 developer.spotify.com 建应用拿到。"))
        sp.gap(8)
        val cidEt = FlatField("Spotify Client ID", spotifyClientId)
        sp.add(cidEt); sp.gap(8)
        sp.add(rowOf(
            SmallButton("保存 Client ID") {
                spotifyClientId = cidEt.text.trim(); saveProps()
                status(if (spotifyClientId.isEmpty()) "Client ID 已清空"
                    else "Client ID 已保存（桌面版暂不能 OAuth 登录，用公开歌单导入）")
            },
            SmallButton("登录 Spotify") {
                spotifyClientId = cidEt.text.trim(); saveProps()
                status("桌面版暂不能接 Spotify OAuth 回调（handsdb:// 协议未注册），" +
                    "请用公开歌单链接导入")
            }))
        col.add(sp); col.add(Box.createVerticalStrut(14))
        val c = CardPanel()
        c.add(flatLabel("导入公开歌单", 17f, true)); c.gap(8)
        c.add(flatLabel("网易云 / QQ / Spotify 公开链接，不用登录。点一首直接生成。",
            13f, false, true))
        c.gap(8)
        val clearable = ClearableField("歌单链接", playlistLink) { playlistLink = "" }
        clearable.field.addActionListener {
            playlistLink = clearable.field.text.trim(); importPlaylist()
        }
        c.add(clearable); c.gap(10)
        c.add(FlatButton("导入歌单", true, "回车") {
            playlistLink = clearable.field.text.trim(); importPlaylist()
        })
        col.add(c)
        return col
    }
    fun buildPlaylistCenter(): JComponent {
        val col = ScrollablePanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS); background = Pal.bg
            border = EmptyBorder(20, 24, 24, 24)
        }
        if (playlistTracks.isEmpty()) {
            val empty = CardPanel()
            empty.add(flatLabel("还没有歌单", 20f, true)); empty.gap(8)
            empty.add(wrapLabel("在右边粘贴网易云 / QQ / Spotify 公开歌单链接，导入后这里" +
                "会出现封面、歌名和曲目列表，点一首直接生成。"))
            col.add(empty)
        } else {
            val head = CardPanel()
            val headRow = JPanel(BorderLayout(18, 0)).apply {
                isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
            }
            val headCover = playlistTracks.firstOrNull()?.coverUrl
                ?.let { playlistThumbs[it] }
            headRow.add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
                isOpaque = false; add(thumbComponent(headCover, 112))
            }, BorderLayout.WEST)
            val headCol = colOf(
                flatLabel(playlistName, 26f, true),
                Box.createVerticalStrut(6),
                flatLabel("${playlistTracks.size} 首 · 点一首直接生成", 13f, false, true))
            headRow.add(headCol, BorderLayout.CENTER)
            head.add(headRow)
            col.add(head); col.add(Box.createVerticalStrut(14))
            val list = CardPanel()
            playlistTracks.forEachIndexed { i, tr ->
                list.add(trackRow(tr))
                if (i < playlistTracks.size - 1) list.add(Box.createVerticalStrut(4))
            }
            col.add(list)
        }
        return scrollOf(col)
    }
    fun thumbComponent(img: BufferedImage?, size: Int): JComponent =
        object : JComponent() {
            init {
                preferredSize = Dimension(size, size)
                maximumSize = Dimension(size, size); isOpaque = false
            }
            override fun paintComponent(g: Graphics) {
                val g2 = g as Graphics2D; g2.aa()
                g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 14f, Pal.inset)
                img?.let {
                    val clip = g2.clip
                    g2.clip = RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), 14f, 14f)
                    g2.drawImage(it, 0, 0, width, height, null)
                    g2.clip = clip
                }
            }
        }
    fun trackRow(tr: PlaylistTrack): JComponent {
        var hover = 0f; var anim: Anim? = null
        val row = object : JPanel(BorderLayout(14, 0)) {
            override fun paintComponent(g: Graphics) {
                val g2 = g as Graphics2D; g2.aa()
                if (hover > 0.01f) g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(),
                    16f, lerpColor(Pal.card, Pal.inset, hover))
                super.paintComponent(g)
            }
        }.apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 68); preferredSize = Dimension(520, 68)
            border = EmptyBorder(8, 10, 8, 10)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            toolTipText = "生成《${tr.title}》"
        }
        row.add(thumbComponent(playlistThumbs[tr.coverUrl], 52), BorderLayout.WEST)
        row.add(colOf(
            flatLabel(tr.title, 15.5f, true),
            if (tr.artist.isNotEmpty()) flatLabel(tr.artist, 12.5f, false, true)
            else Box.createVerticalStrut(0)), BorderLayout.CENTER)
        if (tr.duration > 0) row.add(flatLabel(fmtTime(tr.duration), 12.5f, false, true),
            BorderLayout.EAST)
        row.addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                anim?.cancel(); val from = hover
                anim = Anim(160) { hover = from + (1f - from) * it; row.repaint() }
            }
            override fun mouseExited(e: MouseEvent) {
                anim?.cancel(); val from = hover
                anim = Anim(200) { hover = from * (1f - it); row.repaint() }
            }
            override fun mouseClicked(e: MouseEvent) = generateFromTrack(tr)
        })
        return row
    }

    // ---------- 封面 ----------
    fun buildCoverCenter(): JComponent {
        val wrap = JPanel(BorderLayout()).apply { background = Pal.bg }
        val coverView = object : JPanel() {
            init {
                isOpaque = false; toolTipText = "封面预览（只含歌词/翻译/歌名/歌手）"
                transferHandler = fileDropHandler()
            }
            override fun paintComponent(g: Graphics) {
                super.paintComponent(g)
                val g2 = g as Graphics2D; g2.aa()
                g2.color = Pal.bg; g2.fillRect(0, 0, width, height)
                if (width < 80 || height < 80) return
                val availW = width - 64; val availH = height - 64
                var w = availW; var h = w * 800 / 1280
                if (h > availH) { h = availH; w = h * 1280 / 800 }
                val x = (width - w) / 2; val y = (height - h) / 2
                val img = drawCover(song, 1280, 800, style)
                val clip = g2.clip
                g2.clip = RoundRectangle2D.Float(x.toFloat(), y.toFloat(),
                    w.toFloat(), h.toFloat(), 24f, 24f)
                g2.drawImage(img, x, y, w, h, null)
                g2.clip = clip
                if (song.title.isEmpty()) {
                    g2.font = uiFont(14f); g2.color = Pal.muted
                    val s = "还没有歌曲，先在生成页生成，再回来做封面。"
                    g2.drawString(s, (width - g2.fontMetrics.stringWidth(s)) / 2, y + h + 30)
                }
            }
        }
        coverPreviewRef = coverView
        wrap.add(coverView, BorderLayout.CENTER)
        return wrap
    }
    fun buildCoverControl(): JPanel {
        val col = controlColumn()
        val sec = Section("cover", "▧", "封面与标题", "版式 ${style.coverLayout % 3 + 1}",
            true) { _, _ -> }
        val c = sec.body
        val titlesArea = JTextArea(coverTitles.ifEmpty { "点生成封面 + 标题" }, 9, 30).apply {
            lineWrap = true; wrapStyleWord = true; isEditable = true
            background = Pal.inset; foreground = Pal.text; font = uiFont(14f)
            border = EmptyBorder(12, 14, 12, 14)
            alignmentX = Component.LEFT_ALIGNMENT
        }
        c.add(FlatButton("▧  生成封面 + 标题", true) {
            coverTitles = defaultTitles(); titlesArea.text = coverTitles
            coverPreviewRef?.repaint()
            status("封面与标题已生成（封面只含歌词/翻译/歌名/歌手）")
        })
        c.add(rowOf(
            SmallButton("换一批") {
                coverBatch++; style = style.copy(coverLayout = coverBatch % 3)
                saveProps()
                coverTitles = defaultTitles(); titlesArea.text = coverTitles
                sec.setSummary("版式 ${style.coverLayout % 3 + 1}")
                coverPreviewRef?.repaint()
            },
            SmallButton("复制标题") {
                copyText(titlesArea.text.lineSequence().firstOrNull() ?: "", "标题已复制")
            },
            SmallButton("复制标题+简介") { copyText(titlesArea.text, "已复制") }))
        c.add(Box.createVerticalStrut(8))
        c.add(scrollOf(titlesArea).apply {
            preferredSize = Dimension(10, 210)
            maximumSize = Dimension(Int.MAX_VALUE, 210)
            alignmentX = Component.LEFT_ALIGNMENT
        })
        c.add(Box.createVerticalStrut(10))
        c.add(FlatButton("AI 生成文案 + 背景", false, "文案带曲风介绍；背景为 AI 生成图") {
            if (song.title.isEmpty()) { status("先生成一首歌"); return@FlatButton }
            status("AI 生成中…")
            thread {
                try {
                    val copy = pollinationsCopy(song, aiConfig())
                    val bgImg = pollinationsBg()
                    SwingUtilities.invokeLater {
                        coverTitles = copy; titlesArea.text = copy
                        if (bgImg != null) style = style.copy(aiBg = bgImg)
                        coverPreviewRef?.repaint(); rebuildControl()
                        status(if (bgImg != null) "AI 文案与液态玻璃背景已生成"
                            else "AI 文案已生成，背景失败保留专辑融化")
                    }
                } catch (e: Exception) {
                    SwingUtilities.invokeLater {
                        coverTitles = defaultTitles(); titlesArea.text = coverTitles
                        status("AI 失败，已用模板文案：${e.message}")
                    }
                }
            }
        })
        c.add(Box.createVerticalStrut(8))
        c.add(FlatButton("只换 AI 背景") {
            if (song.title.isEmpty()) { status("先生成一首歌"); return@FlatButton }
            status("AI 背景生成中…")
            thread {
                val bgImg = pollinationsBg()
                SwingUtilities.invokeLater {
                    if (bgImg != null) {
                        style = style.copy(aiBg = bgImg); status("AI 背景已换")
                    } else status("AI 背景失败，保留专辑融化背景")
                    coverPreviewRef?.repaint(); rebuildControl()
                }
            }
        })
        if (style.aiBg != null) {
            c.add(rowOf(SmallButton("恢复专辑融化背景") {
                style = style.copy(aiBg = null)
                coverPreviewRef?.repaint(); rebuildControl()
            }))
        }
        c.add(Box.createVerticalStrut(10))
        c.add(FlatButton("保存横屏封面 1280×800") { saveCover(1280, 800, "cover-1280x800") })
        c.add(Box.createVerticalStrut(8))
        c.add(FlatButton("保存竖屏封面 1080×1440") { saveCover(1080, 1440, "cover-1080x1440") })
        c.add(Box.createVerticalStrut(8))
        c.add(FlatButton("保存竖屏封面 1080×1920") { saveCover(1080, 1920, "cover-1080x1920") })
        col.add(sec)
        return col
    }

    // ---------- 我的设置 (grouped rows -> subpages, Android structure) ----------
    fun settingsRow(parent: JPanel, icon: String, label: String, value: String,
                    page: String) {
        val entry = PickerEntry(icon, label, value) {
            settingsPage = page; rebuildControl()
        }
        parent.add(entry)
    }
    fun subHeader(col: JPanel, title: String) {
        val head = JPanel(BorderLayout(12, 0)).apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 48)
        }
        head.add(SmallButton("‹", "返回") {
            settingsPage = null; rebuildControl()
        }, BorderLayout.WEST)
        head.add(flatLabel(title, 22f, true), BorderLayout.CENTER)
        col.add(head); col.add(Box.createVerticalStrut(14))
    }
    fun buildSettingsControl(): JPanel {
        val col = controlColumn()
        when (settingsPage) {
            null -> {
                val g1 = CardPanel()
                settingsRow(g1, "◐", "外观",
                    listOf("跟随系统", "深色", "浅色")[Pal.appearance.coerceIn(0, 2)], "appearance")
                settingsRow(g1, "⤓", "导出规格",
                    "${resLabel()} ${fps}fps · ${videoBitrateLabel()}", "export")
                col.add(g1); col.add(Box.createVerticalStrut(14))
                val g2 = CardPanel()
                settingsRow(g2, "◉", "预览与折叠",
                    if (accordionExclusive) "折叠互斥开" else "折叠互斥关", "preview")
                settingsRow(g2, "▤", "草稿", if (song.title.isEmpty()) "无" else song.title, "draft")
                settingsRow(g2, "✦", "AI 接口",
                    if (aiConfig().valid) "${aiProvider(aiProviderId).label} · $aiModel"
                    else "免费接口", "ai")
                settingsRow(g2, "ⓘ", "关于", "$VERSION · 更新", "about")
                col.add(g2)
            }
            "appearance" -> {
                subHeader(col, "外观")
                val c = CardPanel()
                c.add(fieldLabel("外观模式"))
                c.add(Segmented(listOf("跟随系统", "深色", "浅色"), Pal.appearance) { i ->
                    Pal.appearance = i; saveProps()
                    rebuildAll()
                    status("外观：${listOf("跟随系统", "深色", "浅色")[i]}")
                })
                c.gap(8)
                c.add(wrapLabel("深色为纯黑底。底色不变，只换一个强调色：按钮、滑杆、导航、剪切把手都跟随。"))
                c.add(fieldLabel("配色方案"))
                val schemeRow = rowOf()
                Pal.schemeNames.forEachIndexed { i, name ->
                    val dot = object : JComponent() {
                        init {
                            preferredSize = Dimension(40, 40); maximumSize = Dimension(40, 40)
                            minimumSize = Dimension(40, 40); isOpaque = false
                            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                            toolTipText = name
                            addMouseListener(object : MouseAdapter() {
                                override fun mouseClicked(e: MouseEvent) {
                                    if (Pal.schemeIdx != i) {
                                        Pal.schemeIdx = i; saveProps(); rebuildAll(animate = false)
                                        status("配色：$name")
                                    }
                                }
                            })
                        }
                        override fun paintComponent(g: Graphics) {
                            val g2 = g as Graphics2D; g2.aa()
                            val col = (if (Pal.dark) Pal.darkAccents else Pal.lightAccents)[i]
                            g2.color = col
                            g2.fill(java.awt.geom.Ellipse2D.Float(2f, 2f, 36f, 36f))
                            if (Pal.schemeIdx == i) {
                                g2.color = if ((0.299*col.red+0.587*col.green+0.114*col.blue)/255 > 0.45) Color.BLACK else Color.WHITE
                                g2.font = uiFont(16f, true)
                                val fm = g2.fontMetrics
                                g2.drawString("✓", (40 - fm.stringWidth("✓")) / 2, 26)
                            }
                        }
                    }
                    schemeRow.add(dot); schemeRow.add(Box.createHorizontalStrut(8))
                }
                c.add(schemeRow)
                c.add(wrapLabel("当前：${Pal.schemeNames[Pal.schemeIdx]}", 12.5f))
                c.add(fieldLabel("色彩和谐"))
                val harmonyRow = rowOf()
                harmonyColors(Pal.accent).forEach { (label, col) ->
                    val cell = object : JComponent() {
                        init { preferredSize = Dimension(52, 52); maximumSize = Dimension(52, 52); isOpaque = false }
                        override fun paintComponent(g: Graphics) {
                            val g2 = g as Graphics2D; g2.aa()
                            g2.roundFill(9f, 0f, 34f, 34f, 12f, col)
                            g2.font = uiFont(10.5f); g2.color = Pal.muted
                            val fm = g2.fontMetrics
                            g2.drawString(label, (52 - fm.stringWidth(label)) / 2, 48)
                        }
                    }
                    harmonyRow.add(cell)
                }
                c.add(harmonyRow)
                c.add(fieldLabel("色阶"))
                val tonalRow = rowOf()
                tonalColors(Pal.accent).forEach { col ->
                    val cell = object : JComponent() {
                        init { preferredSize = Dimension(56, 26); maximumSize = Dimension(56, 26); isOpaque = false }
                        override fun paintComponent(g: Graphics) {
                            val g2 = g as Graphics2D; g2.aa()
                            g2.roundFill(0f, 0f, 50f, 26f, 9f, col)
                        }
                    }
                    tonalRow.add(cell)
                }
                c.add(tonalRow)
                c.add(SliderRow("圆角", Pal.radius.toFloat(), 12f, 36f,
                    { "%.0f".format(it) }) { v ->
                    Pal.radius = v.roundToInt(); saveProps(); rootPanel.repaint()
                })
                c.add(SliderRow("界面字号", Pal.fontScale, 0.85f, 1.2f,
                    { "%.0f%%".format(it * 100) }) { v ->
                    Pal.fontScale = v; saveProps()
                })
                c.gap(8)
                c.add(rowOf(SmallButton("应用字号") { rebuildAll() }))
                col.add(c)
            }
            "export" -> {
                subHeader(col, "导出规格")
                val c = CardPanel()
                c.add(fieldLabel("画幅"))
                c.add(Segmented(listOf("16:9", "9:16", "1:1", "安全 9:16"), style.aspect) { i ->
                    style = style.copy(aspect = i, vertical = i == 1 || i == 3)
                    saveProps(); transitionPreview(); refreshEstimate()
                })
                c.add(fieldLabel("分辨率"))
                c.add(Segmented(listOf("720p", "1080p", "2K", "4K"),
                    listOf(720, 1080, 1440, 2160).indexOf(res).coerceAtLeast(0)) { i ->
                    res = listOf(720, 1080, 1440, 2160)[i]; saveProps(); refreshEstimate()
                })
                c.add(fieldLabel("帧率"))
                c.add(Segmented(listOf("30fps", "60fps"), if (fps == 60) 1 else 0) { i ->
                    fps = if (i == 1) 60 else 30; saveProps(); refreshEstimate()
                })
                c.add(fieldLabel("视频码率"))
                c.add(Segmented(listOf("流畅", "主流", "高码率", "极致"), videoBitrateTier) { i ->
                    videoBitrateTier = i; saveProps(); refreshEstimate()
                })
                c.add(fieldLabel("音频码率"))
                c.add(Segmented(listOf("192k", "256k", "320k"),
                    listOf(192, 256, 320).indexOf(audioBitrateKbps).coerceAtLeast(0)) { i ->
                    audioBitrateKbps = listOf(192, 256, 320)[i]; saveProps(); refreshEstimate()
                })
                c.gap(6)
                c.add(switchRow("音量标准化", normalize) { v -> normalize = v; saveProps() })
                c.add(switchRow("片头片尾淡入淡出", fade) { v -> fade = v; saveProps() })
                col.add(c)
            }
            "preview" -> {
                subHeader(col, "预览与折叠")
                val c = CardPanel()
                c.add(switchRow("生成后自动预览", previewAutoplay) { v ->
                    previewAutoplay = v; saveProps()
                })
                c.add(switchRow("折叠互斥（开一栏关其他）", accordionExclusive) { v ->
                    accordionExclusive = v; saveProps()
                })
                c.gap(8)
                c.add(wrapLabel("折叠互斥打开时，展开一栏会自动收起其他栏；" +
                    "生成歌曲后「歌曲」栏保持展开。"))
                col.add(c)
            }
            "ai" -> {
                subHeader(col, "AI 接口")
                val c = CardPanel()
                c.add(wrapLabel("选服务商预设（官方 API 地址）或自定义，只用于歌词分析" +
                    "（逐句实景素材关键词）和标题文案，绝不生成图片；AI MV 素材永远是" +
                    "真实图片/视频。API Key 只存本机、只发往所选服务商官方地址；" +
                    "留空则用免费接口。"))
                val baseEt = FlatField("https://api.openai.com/v1", aiBase)
                val modelEt = FlatField("gpt-4o-mini", aiModel)
                val keyEt = FlatPassword(
                    if (aiKey.isNotEmpty()) "已保存（输入新 Key 可替换）" else "sk-…", "")
                val chipsRow = rowOf()
                fun refreshModelChips() {
                    chipsRow.removeAll()
                    for (m in aiProvider(aiProviderId).models) {
                        chipsRow.add(SmallButton(m) { modelEt.text = m })
                    }
                    chipsRow.revalidate(); chipsRow.repaint()
                }
                c.add(fieldLabel("服务商"))
                c.add(PickerEntry("✦", "AI 服务商", aiProvider(aiProviderId).label,
                    "OpenAI / Claude / Gemini / DeepSeek / Qwen / Kimi / GLM / OpenRouter") { entry ->
                    showAiProviderPicker(entry) { prov ->
                        if (prov.id != "custom") {
                            baseEt.text = prov.baseUrl
                            modelEt.text = prov.defaultModel
                            keyEt.hint = if (aiKey.isNotEmpty())
                                "已保存（输入新 Key 可替换）" else prov.keyHint
                        }
                        refreshModelChips(); keyEt.repaint()
                    }
                })
                c.add(fieldLabel("Base URL（官方地址，可改）"))
                c.add(baseEt)
                c.add(fieldLabel("模型（可改）"))
                c.add(modelEt)
                refreshModelChips()
                c.add(chipsRow)
                c.add(fieldLabel("官方 API Key（只存本机）"))
                c.add(keyEt)
                c.gap(8)
                c.add(switchRow("记住 Key（明文存本机配置文件）", rememberKey,
                    "默认不存；勾选后 Key 明文写进 ~/.hands-db-desktop.properties") { v ->
                    rememberKey = v; saveProps()
                    if (v) status("提醒：Key 会明文存本机配置文件，别把这个文件发给别人")
                })
                fun saveAi() {
                    aiBase = baseEt.text.trim(); aiModel = modelEt.text.trim()
                    val k = String(keyEt.password).trim()
                    if (k.isNotEmpty()) aiKey = k
                    saveProps()
                }
                c.gap(8)
                c.add(FlatButton("保存 AI 接口", true) {
                    saveAi()
                    status(if (aiConfig().valid)
                        "AI 接口已保存：${aiProvider(aiProviderId).label} · $aiModel"
                        else "已保存（信息不全，仍用免费接口）")
                })
                c.add(rowOf(
                    SmallButton("测试连接") {
                        saveAi()
                        if (!aiConfig().valid) status("先选服务商并填模型和官方 API Key")
                        else {
                            status("AI 接口测试中（${aiProvider(aiProviderId).label} · $aiModel）…")
                            thread {
                                val r = try { aiChat(aiConfig(), "Reply with exactly: ok") }
                                    catch (e: Exception) { "失败：${e.message}" }
                                status("AI 接口测试（${aiProvider(aiProviderId).label}）：${r ?: "无回复"}")
                            }
                        }
                    },
                    SmallButton("清除 Key") {
                        aiKey = ""; keyEt.text = ""; saveProps()
                        status("AI Key 已清除，回到免费接口")
                    }))
                c.add(fieldLabel("智谱 CogVideoX-Flash（可选，免费生视频）"))
                c.add(wrapLabel("AI MV 夜海全自动默认用离线程序化动画，永远能出片。填自己的智谱 API Key 后，可选让 CogVideoX-Flash 按歌词意境生成背景片段；Key 只存本机（勾选记住 Key 才落盘），不上传社区、不进仓库。申请入口：open.bigmodel.cn（控制台 → API Keys）。免费政策可能变化，失败/限流自动降级程序化动画。"))
                val zhipuEt = FlatPassword(
                    if (zhipuKey.isNotEmpty()) "已保存（输入新 Key 可替换）" else "智谱 API Key", "")
                c.add(zhipuEt); c.gap(8)
                c.add(rowOf(
                    SmallButton("保存智谱 Key") {
                        val k = String(zhipuEt.password).trim()
                        if (k.isNotEmpty()) zhipuKey = k
                        saveProps()
                        status(if (zhipuKey.isNotEmpty()) "智谱 Key 已保存（本机）" else "未填智谱 Key，AI MV 用程序化动画")
                    },
                    SmallButton("打开申请入口") {
                        try { java.awt.Desktop.getDesktop().browse(java.net.URI("https://open.bigmodel.cn/")) }
                        catch (e: Exception) { status("打开失败，请手动访问 open.bigmodel.cn") }
                    },
                    SmallButton("清除") { zhipuKey = ""; saveProps(); status("智谱 Key 已清除") }))
                col.add(c)
            }
            "draft" -> {
                subHeader(col, "草稿")
                val c = CardPanel()
                c.add(FlatButton("保存草稿文件", true) {
                    saveTextFile(draftToJson(), "hands-db-draft.json")
                })
                c.gap(8)
                c.add(FlatButton("导入草稿文件", false, "也可把 .json 拖进窗口") {
                    val chooser = JFileChooser().apply { dialogTitle = "导入草稿文件" }
                    if (chooser.showOpenDialog(preview) == JFileChooser.APPROVE_OPTION)
                        importDraftFile(chooser.selectedFile)
                })
                c.gap(8)
                c.add(FlatButton("清除草稿 / 恢复默认") { restoreDefaults() })
                c.gap(8)
                c.add(wrapLabel("草稿含歌曲、歌词、对齐、版式、水印；不含音频文件。设置会自动保存。"))
                col.add(c)
            }
            else -> {
                subHeader(col, "关于")
                val c = CardPanel()
                c.add(flatLabel("hANDs#dB", 20f, true)); c.gap(8)
                c.add(wrapLabel("版本 $VERSION<br>桌面版与手机版同功能：粘贴链接生成歌词视频，" +
                    "AI MV 逐句配真实图片混剪（绝不生成图片）。<br>音频本地上传，不提供在线下载。<br>" +
                    "默认纯黑底 · 2K 60fps · 大封面 · 翻译+频谱 · 水印 @hANDs_dB", 13.5f, false)); c.gap(14)
                c.add(flatLabel("更新", 17f, true)); c.gap(6)
                c.add(wrapLabel("更新 v$hotVersion · 小组件不用重装：配色、今日挑战题库、公告、功能开关云端下发后原地生效。大版本会在这里提示下载。")); c.gap(8)
                if (hotNotes.isNotEmpty()) {
                    c.add(flatLabel("本次更新内容", 14f, true)); c.gap(4)
                    c.add(wrapLabel(hotNotes.replace("\n", "<br>"))); c.gap(8)
                }
                if (hotAnnouncement.isNotEmpty()) { c.add(wrapLabel(hotAnnouncement)); c.gap(8) }
                c.add(FlatButton("↻  检查更新", primary = true) { checkHotUpdate(force = true) })
                if (desktopNewVersion.isNotEmpty() && versionNewer(desktopNewVersion, VERSION) &&
                    desktopNewUrl.isNotEmpty()) {
                    c.gap(8)
                    c.add(flatLabel("新版 $desktopNewVersion：桌面便携包下载到「下载」文件夹，校验后解压运行新版。", 13.5f, true)); c.gap(6)
                    val lbl = wrapLabel(pkgProgressText)
                    pkgProgressLabel = lbl
                    c.add(FlatButton(
                        if (pkgDownloading) "下载中…" else "⤓  下载并更新 v$desktopNewVersion",
                        primary = true) { downloadDesktopPackage() })
                    if (pkgDownloading) {
                        c.gap(6)
                        c.add(FlatButton("取消下载") { pkgCancel = true })
                    }
                    if (pkgProgressText.isNotEmpty()) { c.gap(6); c.add(lbl) }
                    pkgDownloadedFile?.let { f ->
                        c.gap(6)
                        c.add(FlatButton("打开所在文件夹") {
                            try { Desktop.getDesktop().open(f.parentFile) }
                            catch (e: Exception) { status("打不开文件夹：${f.parentFile.absolutePath}") }
                        })
                    }
                } else if (!pkgDownloading) {
                    c.gap(6); c.add(wrapLabel("安装包已是最新（$VERSION）。"))
                    if (pkgProgressText.isNotEmpty()) { c.gap(4); c.add(wrapLabel(pkgProgressText)) }
                    pkgDownloadedFile?.let { f ->
                        c.gap(6)
                        c.add(FlatButton("打开所在文件夹") {
                            try { Desktop.getDesktop().open(f.parentFile) }
                            catch (e: Exception) { status("打不开文件夹：${f.parentFile.absolutePath}") }
                        })
                    }
                }
                col.add(c)
            }
        }
        return col
    }
    fun showShortcuts() {
        pickerDialog("快捷键") { box, _ ->
            val lines = listOf(
                "Ctrl+O  打开音频", "Ctrl+E  导出视频",
                "Ctrl+L  聚焦链接框（回车生成）", "Ctrl+1..6  切换 生成/歌单/AI MV/封面/社区/我的设置",
                "空格  播放/暂停", "← / →  快退/快进 5 秒",
                "↑ / ↓  上一句/下一句歌词", "滚轮在预览上快退快进",
                "拖放：音频、歌词（.lrc/.srt/.txt）、封面图、草稿 .json 直接拖进窗口",
                "右键预览：播放、打开音频、换封面、导出、素材来源", "F1  本帮助")
            lines.forEach { box.add(flatLabel(it, 14f)); box.add(Box.createVerticalStrut(8)) }
        }
    }
    fun buildMenuBar(frame: JFrame): JMenuBar {
        val bar = JMenuBar().apply {
            background = Pal.card; border = EmptyBorder(2, 6, 2, 6)
        }
        fun item(s: String, key: String? = null, action: () -> Unit) = JMenuItem(s).apply {
            if (key != null) accelerator = KeyStroke.getKeyStroke(key)
            addActionListener { action() }
        }
        bar.add(JMenu("文件").apply {
            add(item("打开音频…", "ctrl O") { pickAudio() })
            add(item("换封面图…") { pickCover() })
            add(item("导入歌词文件…") { pickLyricsFile(false) })
            add(item("导入翻译文件…") { pickLyricsFile(true) })
            addSeparator()
            add(item("导出视频…", "ctrl E") { exportVideo() })
            add(item("保存横屏封面 1280×800") { saveCover(1280, 800, "cover-1280x800") })
            add(item("保存竖屏封面 1080×1440") { saveCover(1080, 1440, "cover-1080x1440") })
            add(item("保存竖屏封面 1080×1920") { saveCover(1080, 1920, "cover-1080x1920") })
            addSeparator()
            add(item("保存草稿文件…") { saveTextFile(draftToJson(), "hands-db-draft.json") })
            add(item("导入草稿文件…") {
                val chooser = JFileChooser().apply { dialogTitle = "导入草稿文件" }
                if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION)
                    importDraftFile(chooser.selectedFile)
            })
            addSeparator()
            add(item("退出") { frame.dispose() })
        })
        bar.add(JMenu("播放").apply {
            add(item("播放/暂停", "SPACE") { togglePlay() })
            add(item("快退 5 秒", "LEFT") { seekTo(now() - 5) })
            add(item("快进 5 秒", "RIGHT") { seekTo(now() + 5) })
            add(item("上一句歌词", "UP") {
                song.cues.lastOrNull { it.t + offset < now() - 0.5 }
                    ?.let { seekTo(it.t + offset) }
            })
            add(item("下一句歌词", "DOWN") {
                song.cues.firstOrNull { it.t + offset > now() + 0.1 }
                    ?.let { seekTo(it.t + offset) }
            })
        })
        bar.add(JMenu("视图").apply {
            tabNames.forEachIndexed { i, name ->
                add(item(name, "ctrl ${i + 1}") { switchTab(i) })
            }
            addSeparator()
            add(item("外观：跟随系统") { Pal.appearance = 0; saveProps(); rebuildAll() })
            add(item("外观：深色") { Pal.appearance = 1; saveProps(); rebuildAll() })
            add(item("外观：浅色") { Pal.appearance = 2; saveProps(); rebuildAll() })
        })
        bar.add(JMenu("帮助").apply {
            add(item("快捷键", "F1") { showShortcuts() })
            add(item("素材来源") { showCredits() })
            add(item("关于 hANDs#dB") {
                tab = 5; settingsPage = "about"; nav.animatePill(); rebuildAll()
            })
        })
        return bar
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
        sameNameKey = normNameKey("ANOTR"),
        sameNameCandidates = listOf(
            SameNameCandidate("ANOTR", "Withness", 214.0, "[00:01.00]Silver lines", ""),
            SameNameCandidate("Maya Chen", "Northern Lights", 198.0, "[00:01.00]Silver lines", ""),
            SameNameCandidate("The Night Drive", "Midnight Radio", 231.0, "[00:01.00]Silver lines", ""),
            SameNameCandidate("Luna Park", "Afterglow", 205.0, "", "Silver lines"),
            SameNameCandidate("KAIRO", "Static Bloom", 187.0, "[00:01.00]Silver lines", ""),
            SameNameCandidate("Velvet Static", "Slow Cinema", 244.0, "[00:01.00]Silver lines", ""),
            SameNameCandidate("June Harbor", "Paper Moon", 176.0, "", "Silver lines"),
            SameNameCandidate("Paper Planes Club", "First Flight", 219.0, "[00:01.00]Silver lines", ""),
            SameNameCandidate("Noah Reyes", "Golden Hour", 202.0, "[00:01.00]Silver lines", "")),
        cues = mutableListOf(
            Cue(0.0, "Silver lines fall from your eyes", "银线从你眼里落下来"),
            Cue(4.0, "Don't run away from me tonight", "今晚别从我身边跑开"),
            Cue(8.0, "We were dancing in the neon light", "我们在霓虹里跳舞"),
            Cue(12.0, "Hold on, hold on to the feeling", "抓住，抓住这种感觉"),
            Cue(16.0, "Silver lines, silver lines", "银线，银线")))
}

fun main(args: Array<String>) {
    if (args.contains("--align-selftest")) {
        System.setProperty("java.awt.headless", "true")
        val wav = args.getOrNull(args.indexOf("--align-selftest") + 1)
            ?.takeIf { !it.startsWith("--") }
        val tier = args.getOrNull(args.indexOf("--tier") + 1)?.toIntOrNull() ?: 0
        WhisperAlign.selfTest(wav, tier)
        kotlin.system.exitProcess(0)
    }
    if (args.contains("--screenshot")) {
        System.setProperty("java.awt.headless", "true")
        val app = App()
        val panel = app.buildRoot()
        app.song = demoSong()
        app.previewClock = 5.0
        app.transSource = transCoverage(app.song)
        app.coverTitles = app.defaultTitles()
        app.playlistName = "深夜迪斯科地下室"
        app.playlistTracks = listOf(
            PlaylistTrack("Silver Lines", "ANOTR", "demo1", 214.0),
            PlaylistTrack("Bye Bye Disco", "张蔷", "demo2", 236.0),
            PlaylistTrack("Blue Monday", "New Order", "demo3", 449.0),
            PlaylistTrack("Midnight City", "M83", "demo4", 244.0))
        app.song.cover?.let { cov ->
            listOf("demo1", "demo2", "demo3", "demo4").forEach {
                app.playlistThumbs[it] = cov
            }
        }
        val outDir = File(args.getOrNull(args.indexOf("--screenshot") + 1) ?: ".")
        outDir.mkdirs()
        fun layoutAll(c: Component) {
            if (c is Container) { c.doLayout(); c.components.forEach { layoutAll(it) } }
        }
        for (i in tabNames.indices) {
            app.tab = i
            if (i != 5) app.settingsPage = null
            app.rebuildAll(animate = false)
            panel.setSize(1440, 900)
            layoutAll(panel)
            val img = BufferedImage(1440, 900, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            panel.paint(g); g.dispose()
            ImageIO.write(img, "png", File(outDir, "desktop-tab-${tabNames[i]}.png"))
            if (i == 0) ImageIO.write(img, "png", File(outDir, "desktop-ui.png"))
        }
        // align section expanded (AI 自动对齐 + model tiers)
        app.tab = 0; app.settingsPage = null
        app.audioFile = File("demo.mp3"); app.audioName = "demo.mp3"
        app.collapsed = mutableSetOf("s1", "s3", "s4")
        app.rebuildAll(animate = false)
        panel.setSize(1440, 900); layoutAll(panel)
        val alignImg = BufferedImage(1440, 900, BufferedImage.TYPE_INT_RGB)
        val ag = alignImg.createGraphics(); panel.paint(ag); ag.dispose()
        ImageIO.write(alignImg, "png", File(outDir, "desktop-align.png"))
        // trim demo: keep 4s..16s, export section open, cut lyrics gone
        app.applyTrim(4.0, 16.0); app.seekTo(8.0)
        app.collapsed = mutableSetOf("s1", "s2", "s3")
        app.rebuildAll(animate = false); panel.setSize(1440, 900); layoutAll(panel)
        val trimImg = BufferedImage(1440, 900, BufferedImage.TYPE_INT_RGB)
        val tg = trimImg.createGraphics(); panel.paint(tg); tg.dispose()
        ImageIO.write(trimImg, "png", File(outDir, "desktop-trim.png"))
        println("trim selftest: range=${app.trimRangeNow()} kept=${app.trimmedSongNow().cues.map { it.t to it.en }}")
        // same-name singer menu (secondary scroll list, all candidates)
        app.tab = 0; app.settingsPage = null; app.collapsed = mutableSetOf()
        app.resetTrim(); app.rebuildAll(animate = false)
        panel.setSize(1440, 900); layoutAll(panel)
        val genImg = BufferedImage(1440, 900, BufferedImage.TYPE_INT_RGB)
        val gg = genImg.createGraphics(); panel.paint(gg); gg.dispose()
        ImageIO.write(genImg, "png", File(outDir, "desktop-samename-entry.png"))
        val menuBox = ScrollablePanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
        }
        menuBox.add(flatLabel("同名歌手 · ${app.song.sameNameCandidates.size} 位", 18f, true))
        menuBox.add(Box.createVerticalStrut(6))
        app.buildSameNameRows(menuBox) {}
        val menuScroll = scrollOf(menuBox).apply { preferredSize = Dimension(540, 560) }
        val menuWrap = JPanel(BorderLayout()).apply {
            background = Pal.bg; border = EmptyBorder(18, 18, 18, 18)
            add(menuScroll)
        }
        menuWrap.setSize(580, 620); layoutAll(menuWrap)
        val menuImg = BufferedImage(580, 620, BufferedImage.TYPE_INT_RGB)
        val mg = menuImg.createGraphics(); menuWrap.paint(mg); mg.dispose()
        ImageIO.write(menuImg, "png", File(outDir, "desktop-samename-menu.png"))
        println("samename selftest: candidates=${app.song.sameNameCandidates.size} " +
            "picked=${app.song.sameNameKey}")
        val frame = BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB)
        val fg = frame.createGraphics()
        drawFrame(fg, 1280, 720, app.trimmedSongNow(), 4.0, 0.0, app.style, null, 1f)
        fg.dispose()
        ImageIO.write(frame, "png", File(outDir, "desktop-frame.png"))
        val night = BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB)
        val ng = night.createGraphics()
        drawFrame(ng, 1920, 1080, app.song, 9.5, 0.0,
            app.style.copy(template = 34), null, 1f)
        ng.dispose()
        ImageIO.write(night, "png", File(outDir, "desktop-frame-night.png"))
        val nightP = BufferedImage(1080, 1920, BufferedImage.TYPE_INT_RGB)
        val npg = nightP.createGraphics()
        drawFrame(npg, 1080, 1920, app.song, 9.5, 0.0,
            app.style.copy(template = 34, vertical = true, aspect = 1), null, 1f)
        npg.dispose()
        ImageIO.write(nightP, "png", File(outDir, "desktop-frame-night-portrait.png"))
        val sea = BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB)
        val sg = sea.createGraphics()
        drawFrame(sg, 1920, 1080, app.song, 9.5, 0.0,
            app.style.copy(template = 35), null, 1f)
        sg.dispose()
        ImageIO.write(sea, "png", File(outDir, "desktop-frame-sea.png"))
        for ((name, tt) in listOf("desktop-frame-card-intro.png" to 1.5, "desktop-frame-card.png" to 20.0)) {
            val img = BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB)
            val gg = img.createGraphics()
            drawFrame(gg, 1920, 1080, app.song, tt, 0.0, app.style.copy(template = 36, showIntroCard = true), null, 1f)
            gg.dispose(); ImageIO.write(img, "png", File(outDir, name))
        }
        println("screenshots written to ${outDir.absolutePath}")
        kotlin.system.exitProcess(0)
    }
    SwingUtilities.invokeLater {
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
        catch (_: Exception) {}
        val app = App()
        val frame = JFrame("hANDs#dB — 歌词视频生成器（桌面版 $VERSION）")
        frame.defaultCloseOperation = JFrame.EXIT_ON_CLOSE
        frame.contentPane = app.buildRoot()
        frame.jMenuBar = app.buildMenuBar(frame)
        frame.setSize(1440, 900)
        frame.minimumSize = Dimension(1080, 680)
        frame.setLocationRelativeTo(null)
        frame.isVisible = true
        app.linkFieldRef?.requestFocusInWindow()
    }
}
