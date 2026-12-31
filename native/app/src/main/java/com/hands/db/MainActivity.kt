package com.hands.db

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.media.MediaPlayer
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Base64
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import kotlin.concurrent.thread
import kotlin.math.*

data class Palette(val name: String, val bg: Int, val card: Int, val accent: Int, val text: Int, val dark: Boolean)
val palettes = listOf(
    Palette("黑玫红", Color.BLACK, Color.rgb(28,28,30), Color.rgb(244,114,144), Color.WHITE, true),
    Palette("纯白", Color.rgb(246,246,248), Color.WHITE, Color.rgb(10,132,255), Color.BLACK, false),
    Palette("深蓝", Color.rgb(17,25,39), Color.rgb(29,41,59), Color.rgb(125,184,255), Color.WHITE, true),
    Palette("薄荷", Color.rgb(19,33,29), Color.rgb(31,49,43), Color.rgb(94,234,190), Color.WHITE, true),
    Palette("葡萄", Color.rgb(31,25,45), Color.rgb(45,37,63), Color.rgb(196,168,255), Color.WHITE, true),
    Palette("暖橙", Color.rgb(35,27,21), Color.rgb(51,41,33), Color.rgb(255,176,102), Color.WHITE, true),
)

class WaveView(ctx: Context) : View(ctx) {
    var env: FloatArray? = null
    var cueTimes: List<Double> = emptyList()
    var duration: Double = 0.0
    var playT: Double = 0.0
    var accent: Int = Color.rgb(255,45,120)
    var fg: Int = Color.WHITE
    var onSeek: ((Double) -> Unit)? = null
    override fun onDraw(cv: Canvas) {
        super.onDraw(cv)
        val e = env ?: run {
            // Preview timeline: scrub by lyric time; with audio uploaded it plays with sound.
            val p = Paint(Paint.ANTI_ALIAS_FLAG); val d = resources.displayMetrics.density
            if (duration <= 0) {
                p.color = Color.argb(120, Color.red(fg), Color.green(fg), Color.blue(fg)); p.textSize = 13f * d
                cv.drawText("生成歌曲后可直接预览，点击进度跳转", 8f, height / 2f + 4f * d, p); return
            }
            val cy = height / 2f; val frac = (playT / duration).toFloat().coerceIn(0f, 1f)
            p.strokeCap = Paint.Cap.ROUND
            p.color = Color.argb(52, Color.red(fg), Color.green(fg), Color.blue(fg)); p.strokeWidth = 4f * d
            cv.drawLine(6f * d, cy, width - 6f * d, cy, p)
            p.color = accent
            cv.drawLine(6f * d, cy, 6f * d + (width - 12f * d) * frac, cy, p)
            p.color = Color.argb(150, Color.red(accent), Color.green(accent), Color.blue(accent)); p.strokeWidth = 1.5f * d
            for (t in cueTimes) { val x = 6f * d + (width - 12f * d) * (t / duration).toFloat(); cv.drawLine(x, cy - 7f * d, x, cy + 7f * d, p) }
            p.style = Paint.Style.FILL; p.color = fg
            cv.drawCircle(6f * d + (width - 12f * d) * frac, cy, 7f * d, p)
            p.color = accent; cv.drawCircle(6f * d + (width - 12f * d) * frac, cy, 3f * d, p)
            return
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val density = resources.displayMetrics.density
        val step = 5f * density; val barW = 3f * density
        val n = (width / step).toInt()
        val playFrac = if (duration > 0) (playT / duration).toFloat() else 0f
        for (i in 0 until n) {
            val idx = (i.toFloat() / n * e.size).toInt().coerceIn(0, e.size - 1)
            val h = max(3f * density, e[idx] * height * 1.55f)
            val x = i * step + (step - barW) / 2
            p.color = if (i.toFloat() / n <= playFrac) accent
                      else Color.argb(105, Color.red(fg), Color.green(fg), Color.blue(fg))
            cv.drawRoundRect(RectF(x, (height - h) / 2, x + barW, (height + h) / 2), barW / 2, barW / 2, p)
        }
        p.color = accent; p.strokeWidth = 2f
        if (duration > 0) for (t in cueTimes) {
            val x = (t / duration * width).toFloat()
            cv.drawLine(x, height * 0.15f, x, height * 0.85f, p)
        }
        if (duration > 0) {
            p.color = fg; p.strokeWidth = 2.5f * resources.displayMetrics.density
            val x = (playT / duration * width).toFloat()
            cv.drawLine(x, 0f, x, height.toFloat(), p)
        }
    }
    private var downX = 0f; private var downY = 0f; private var scrubbing = false
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (duration <= 0) return super.onTouchEvent(ev)
        val slop = 10f * resources.displayMetrics.density
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; scrubbing = false; return true }
            MotionEvent.ACTION_MOVE -> {
                // Only claim the gesture for horizontal scrubbing; vertical
                // movement belongs to the page scroll (no accidental seeks).
                if (!scrubbing && abs(ev.x - downX) > slop && abs(ev.x - downX) > abs(ev.y - downY) * 1.4f) {
                    scrubbing = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                if (scrubbing) onSeek?.invoke((ev.x / width * duration).coerceIn(0.0, duration))
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (scrubbing || (abs(ev.x - downX) <= slop && abs(ev.y - downY) <= slop)) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onSeek?.invoke((ev.x / width * duration).coerceIn(0.0, duration))
                }
                scrubbing = false; return true
            }
            MotionEvent.ACTION_CANCEL -> { scrubbing = false; return true }
        }
        return super.onTouchEvent(ev)
    }
}

class MainActivity : Activity() {
    private var pal = palettes[0]
    private var customBg: Int? = null; private var customCard: Int? = null
    private var customAccent: Int? = null; private var customButton: Int? = null
    // Appearance: 0 follow system, 1 dark (default, pure black), 2 light.
    // Single accent only; everything else black/gray/white iOS 17 tokens.
    private var appearanceMode = 1
    private val systemDark get() =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    private val effectiveDark get() = when (appearanceMode) { 2 -> false; 0 -> systemDark; else -> true }
    private val bg get() = if (effectiveDark) Color.BLACK else Color.rgb(242, 242, 247)
    private val cardC get() = if (effectiveDark) Color.rgb(30, 30, 30) else Color.WHITE
    private val accent get() = if (effectiveDark) Color.WHITE else Color.rgb(28, 28, 30) // flat B/W, screenshot language
    private val buttonC get() = accent
    private val textC get() = if (effectiveDark) Color.rgb(245, 245, 247) else Color.rgb(28, 28, 30)
    private fun luminance(c: Int) = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255
    private fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    private val dark get() = effectiveDark
    // Flat surfaces: solid fill, large radius, no border, no highlight, no shadow.
    private fun glass(fill: Int, radius: Int, fillAlpha: Int = 255) = GlassDrawable(
        alpha(fill, fillAlpha), dp(radius).toFloat(), Color.TRANSPARENT, Color.TRANSPARENT)
    private fun inset(radius: Int = 16) = GlassDrawable(
        alpha(if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242), if (dark) 200 else 235),
        dp(radius).toFloat(), Color.TRANSPARENT, Color.TRANSPARENT)
    private fun input(hintText: String, initial: String = "") = EditText(this).apply {
        hint = hintText; setText(initial); setTextColor(textC); textSize = 15f
        setHintTextColor(alpha(textC, 105)); background = inset(14)
        setPadding(dp(16), dp(12), dp(16), dp(12)); minHeight = dp(48)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        setOnFocusChangeListener { _, has ->
            background = if (has) GlassDrawable(
                if (dark) Color.rgb(52, 52, 52) else Color.rgb(228, 228, 232),
                dp(14).toFloat(), Color.TRANSPARENT, Color.TRANSPARENT) else inset(14)
            if (has) {
                Haptics.tick(this@MainActivity, 0.3f)
                focusHideAtMs = SystemClock.elapsedRealtime()
                setKeyboardOpen(true)
            }
        }
    }
    private fun fieldLabel(t: String) = tv(t.uppercase(), 11f, true, 125).apply {
        letterSpacing = 0.12f
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14); bottomMargin = dp(2) }
    }

    private fun resLabel() = listOf("720p","1080p","2K","4K")[listOf(720,1080,1440,2160).indexOf(res).coerceAtLeast(0)]
    private fun videoBitrateLabel() = listOf("流畅","主流","高码率","极致")[videoBitrateTier.coerceIn(0,3)]
    private fun estVideoMbps(): Double {
        val (w,h) = when (style.aspect) { 1 -> res to (res*16/9); 2 -> (res*2/3) to (res*2/3); else -> (res*16/9) to res }
        val mainstream = (w.toDouble()*h*fps*0.12).coerceIn(2_800_000.0, 60_000_000.0)
        return mainstream * listOf(0.6,1.0,1.6,2.5)[videoBitrateTier.coerceIn(0,3)] / 1_000_000.0
    }
    /** Link input with an in-field clear (✕) button, shown only when non-empty. */
    private fun clearableInput(hintText: String, initial: String, onClear: () -> Unit): Pair<FrameLayout, EditText> {
        val et = input(hintText, initial).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -2)
            setPadding(dp(16), dp(12), dp(52), dp(12))
        }
        val clear = tv("✕", 15f, true, 170).apply {
            gravity = Gravity.CENTER; background = inset(18)
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.END or Gravity.CENTER_VERTICAL)
                .apply { rightMargin = dp(6) }
            visibility = if (initial.isEmpty()) View.GONE else View.VISIBLE
            setOnClickListener { Haptics.tick(this@MainActivity, 0.5f); et.setText(""); onClear(); et.requestFocus() }
        }
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {
                clear.visibility = if (c.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
            override fun afterTextChanged(e: android.text.Editable?) {}
        })
        val wrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
            addView(et); addView(clear)
        }
        return wrap to et
    }
    private var song = Song()
    private var pcm: Pcm? = null
    private var audioName: String = ""
    private var style = Style()
    private var res = 1440; private var fps = 60
    private var videoBitrateTier = 1 // 0 流畅 1 主流(默认) 2 高码率 3 极致
    private var audioBitrateKbps = 320 // mainstream AAC tiers 192/256/320, default 320
    private var accordionExclusive = true // settings toggle, persisted; default on, only 歌曲 open
    private var normalize = true; private var fade = true
    private var fadeInSec = 1f; private var fadeOutSec = 1.5f
    private var expLenSec = 0; private var expStartSec = 0f
    private var offset = 0f
    private var whisperTier = 1 // 0 快速 tiny(内置) 1 准确 base(默认) 2 最准 small
    private var player: MediaPlayer? = null
    private var playTime = 0.0
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var statusTv: TextView
    private var preview: ImageView? = null
    private var previewWrap: FrameLayout? = null
    private var previewProgress: PreviewProgressView? = null
    private var progressScrubbing = false
    private val hideProgressRunnable = Runnable { hidePreviewProgress() }
    /** Tap video: show the embedded progress overlay; idle 2.6s auto-hides. */
    private fun showPreviewProgress() {
        val bar = previewProgress ?: return
        handler.removeCallbacks(hideProgressRunnable)
        bar.animate().cancel()
        if (bar.visibility != View.VISIBLE) {
            bar.visibility = View.VISIBLE; bar.alpha = 0f; bar.translationY = dp(6).toFloat()
        }
        bar.animate().alpha(1f).translationY(0f).setDuration(260)
            .setInterpolator(OvershootInterpolator(0.8f)).start()
        if (!progressScrubbing) handler.postDelayed(hideProgressRunnable, 2600)
    }
    private fun hidePreviewProgress() {
        val bar = previewProgress ?: return
        if (progressScrubbing) return
        bar.animate().cancel()
        bar.animate().alpha(0f).translationY(dp(6).toFloat()).setDuration(240)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction { bar.visibility = View.INVISIBLE }.start()
    }
    private var wave: WaveView? = null
    private var tab = 0
    private var envelope: FloatArray? = null
    private var collapsed = mutableSetOf("s2", "s3", "s4") // accordion: one major section open at a time
    private var tapMode = false; private var tapIdx = 0
    private var coverTitles = ""; private var coverBatch = 0
    private var playlistName = ""; private var playlistTracks: List<PlaylistTrack> = emptyList(); private var playlistLink = ""
    private val playlistThumbs = HashMap<String, Bitmap>()
    private var spotifyClientId = ""
    private var aiBaseUrl = ""; private var aiModel = "" // custom AI (key encrypted separately)
    private var spotifyPlaylists: List<Triple<String, String, String>> = emptyList() // id,name,cover
    private var transSource = "—"
    private var linkText = ""
    private var previewPlaying = false
    private var previewLastMs = 0L
    private var scrollView: ScrollView? = null
    private var playBtn: Button? = null
    private var timeTv: TextView? = null
    private var previewWave: WaveView? = null
    private var settingsPage: String? = null
    private var uiRadius = 20
    private var uiFontScale = 1f
    private var hapticsOn = true
    private var hapticIntensity = 1f
    private var previewAutoplay = true
    private var previewSticky = true
    // Keyboard / bottom nav: nav hides the moment an input gains focus (before
    // the IME resize can push it up) and only returns once the window height /
    // IME inset proves the keyboard is really gone.
    private var navWrapRef: FrameLayout? = null
    private var keyboardOpen = false
    private var focusHideAtMs = 0L
    private var rootFullW = 0; private var rootFullH = 0
    private var currentStickyTopPad = 0
    private fun setKeyboardOpen(open: Boolean) {
        keyboardOpen = open
        if (::content.isInitialized)
            content.setPadding(dp(20), currentStickyTopPad, dp(20), if (open) dp(24) else dp(100))
        val nav = navWrapRef ?: return
        nav.animate().cancel()
        if (open) {
            // Instant GONE: any fade/slide would still ride the IME resize upward.
            nav.visibility = View.GONE; nav.alpha = 1f; nav.translationY = 0f
        } else if (nav.visibility != View.VISIBLE) {
            nav.visibility = View.VISIBLE
            nav.alpha = 0f; nav.translationY = dp(14).toFloat()
            nav.animate().alpha(1f).translationY(0f).setDuration(320)
                .setInterpolator(OvershootInterpolator(0.8f)).start()
        }
    }
    private fun previewDuration(): Double = when {
        pcm != null -> pcm!!.duration
        song.duration > 0 -> song.duration
        song.cues.isNotEmpty() -> song.cues.last().t + 12.0
        else -> 0.0
    }
    private fun fmtTime(t: Double): String {
        val sec = t.toInt().coerceAtLeast(0); return "%d:%02d".format(sec / 60, sec % 60)
    }
    private fun refreshPlayUi() {
        val playing = previewPlaying || (player?.let { try { it.isPlaying } catch (e: Exception) { false } } ?: false)
        playBtn?.text = if (playing) "⏸ 暂停" else "▶ 预览"
        timeTv?.text = "${fmtTime(playTime)} / ${fmtTime(previewDuration())}"
        previewWave?.let { it.playT = playTime; it.duration = previewDuration(); it.invalidate() }
        if (!progressScrubbing) {
            val dur = previewDuration()
            previewProgress?.progress = if (dur > 0) (playTime / dur).toFloat() else 0f
        }
    }

    private fun haptic(kind: Int = HapticFeedbackConstants.KEYBOARD_TAP) {
        when (kind) {
            HapticFeedbackConstants.LONG_PRESS -> Haptics.success(this)
            HapticFeedbackConstants.VIRTUAL_KEY -> Haptics.selection(this)
            else -> Haptics.click(this, 0.55f)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadSettings()
        handleSpotifyCallback(intent)
        buildUi(animate = false)
        ensureFrameLoop()
    }

    // Vsync-driven preview loop (Choreographer): one draw per display frame
    // while playing (~60fps), fully stopped when paused/idle. The old 100ms
    // handler tick capped preview at 10fps. Static layers (background
    // composite, overlay, cover card, lyric layout, typefaces) are cached in
    // Render.kt, so each frame only redraws lyrics/spectrum/progress.
    private var frameLoopRunning = false
    private var lastFrameNs = 0L
    private var frameCount = 0
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val dt = if (lastFrameNs > 0)
                ((frameTimeNanos - lastFrameNs) / 1e9).coerceIn(0.0, 0.1) else 0.0
            lastFrameNs = frameTimeNanos
            val p = player
            val playerPlaying = p != null && try { p.isPlaying } catch (e: Exception) { false }
            if (playerPlaying) {
                playTime = p!!.currentPosition / 1000.0
                updatePreview(); refreshPlayUi()
                if (++frameCount % 6 == 0) wave?.let { it.playT = playTime; it.invalidate() }
            } else if (previewPlaying) {
                val dur = previewDuration()
                if (dur > 0) {
                    playTime += dt
                    if (playTime >= dur) { playTime = dur; previewPlaying = false }
                }
                updatePreview(); refreshPlayUi()
                if (++frameCount % 6 == 0) wave?.let { it.playT = playTime; it.invalidate() }
            }
            previewLastMs = SystemClock.elapsedRealtime()
            if (playerPlaying || previewPlaying) Choreographer.getInstance().postFrameCallback(this)
            else { frameLoopRunning = false; lastFrameNs = 0L }
        }
    }
    private fun ensureFrameLoop() {
        if (frameLoopRunning) return
        val playerPlaying = player?.let { try { it.isPlaying } catch (e: Exception) { false } } ?: false
        if (!previewPlaying && !playerPlaying) return
        frameLoopRunning = true; lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(max(1, dp(1) / 2), stroke)
    }
    private fun ripple(color: Int, radius: Int): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(alpha(accent, 60)), rounded(color, radius), rounded(Color.WHITE, radius))

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(20))
        background = glass(cardC, uiRadius, if (dark) 238 else 248)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
    }
    private fun tv(s: String, size: Float = 15f, bold: Boolean = false, a: Int = 255) = TextView(this).apply {
        text = s; textSize = size * uiFontScale; setTextColor(alpha(textC, a))
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif",
            if (bold) Typeface.BOLD else Typeface.NORMAL)
        letterSpacing = if (size >= 24) -0.02f else -0.005f
        setLineSpacing(0f, 1.22f)
    }
    private fun hairline() = View(this).apply { // no divider lines: spacing only
        layoutParams = LinearLayout.LayoutParams(-1, dp(2)).apply { topMargin = dp(6); bottomMargin = dp(6) }
    }
    private fun pressAnim(v: View) {
        v.setOnTouchListener { view, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.975f).scaleY(0.975f).alpha(0.92f).setDuration(110).setInterpolator(DecelerateInterpolator(1.6f)).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(240).setInterpolator(OvershootInterpolator(1.6f)).start()
            }
            false
        }
    }
    private fun btn(s: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 15.5f; minHeight = dp(52)
        background = if (primary) GlassDrawable(buttonC, dp(25).toFloat(),
            Color.TRANSPARENT, Color.TRANSPARENT) else inset(25)
        setTextColor(if (primary) (if (dark) Color.BLACK else Color.WHITE) else textC)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); letterSpacing = 0.01f
        stateListAnimator = null
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        pressAnim(this)
        setOnClickListener { haptic(); onClick() }
    }
    private fun smallBtn(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 13.5f; minHeight = dp(44); minWidth = dp(44)
        setPadding(dp(14), 0, dp(14), 0)
        background = inset(20)
        setTextColor(textC)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        stateListAnimator = null
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8); topMargin = dp(8) }
        pressAnim(this)
        setOnClickListener { haptic(); onClick() }
    }
    private fun switchRow(parent: LinearLayout, label: String, value: Boolean, onChange: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        row.addView(tv(label, 15f).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        row.addView(IosSwitch(this, value, accent, dark) { v -> onChange(v); updatePreview() })
        parent.addView(row)
        parent.addView(hairline().apply {
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0; bottomMargin = 0; leftMargin = dp(2) }
        })
    }
    /** Picture-element tiles: flat screenshot language (white bold icon + label
     *  on dark gray), sized like the HTML toggle row — small, 3 per row.
     *  On = white tile / black glyph; off = frosted gray tile / gray glyph. */
    private fun elementTiles(parent: LinearLayout, items: List<Triple<String, String, Pair<Boolean, (Boolean) -> Unit>>>) {
        var row: LinearLayout? = null
        items.forEachIndexed { i, (icon, label, state) ->
            if (i % 3 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
                }
                parent.addView(row)
            }
            var on = state.first
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                minimumHeight = dp(64); setPadding(dp(4), dp(10), dp(4), dp(10))
                contentDescription = label
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (i % 3 != 2) rightMargin = dp(8)
                }
            }
            val iconTv = tv(icon, 20f, true).apply { gravity = Gravity.CENTER }
            val labelTv = tv(label, 13f, true).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(5) }
            }
            tile.addView(iconTv); tile.addView(labelTv)
            fun paint() {
                tile.background = if (on) glass(if (dark) Color.WHITE else Color.rgb(28, 28, 30), 18)
                    else glass(if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242), 18, if (dark) 200 else 235)
                val fg = if (on) (if (dark) Color.BLACK else Color.WHITE) else alpha(textC, 165)
                iconTv.setTextColor(fg); labelTv.setTextColor(fg)
            }
            paint(); pressAnim(tile)
            tile.setOnClickListener {
                on = !on
                if (on) Haptics.toggleOn(this) else Haptics.toggleOff(this)
                state.second(on); paint(); saveSettings(); updatePreview()
            }
            row!!.addView(tile)
        }
        // pad last row so tiles keep HTML-row width
        val rem = items.size % 3
        if (rem != 0) repeat(3 - rem) {
            row!!.addView(Space(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f).apply { leftMargin = dp(8) }
            })
        }
    }
    /** Template / font selection: ONE entry row on the page (current value + chevron);
     *  tapping opens a second-level categorized picker sheet. Nothing is flat-tiled
     *  on the page, and selecting never rebuilds the page — the pinned preview keeps
     *  its bitmap and crossfades in place, so switching no longer flashes. */
    private val templateCats = listOf(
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
        "热门" to listOf(Triple("▶", "播放器卡", 24), Triple("∞", "Canvas 循环", 25))
        // AI MV (26) is NOT a template: it has its own bottom tab.
    )
    // Font picker categories by language; ids encode language+style
    // (0-5 中文, 10-15 English, 20-23 日本語, 30-33 한국어), system families only.
    private data class FontOpt(val family: String, val label: String, val id: Int, val sample: String)
    private val fontCats = listOf(
        "中文" to listOf(
            FontOpt("sans-serif", "黑体", 0, "歌词 Aa"), FontOpt("serif", "宋体", 1, "歌词 Aa"),
            FontOpt("monospace", "等宽", 2, "歌词 Aa"), FontOpt("sans-serif-rounded", "圆体", 3, "歌词 Aa"),
            FontOpt("cursive", "手写", 4, "歌词 Aa"), FontOpt("sans-serif-condensed", "窄体", 5, "歌词 Aa")),
        "English" to listOf(
            FontOpt("sans-serif", "Sans", 10, "Lyrics Aa"), FontOpt("serif", "Serif", 11, "Lyrics Aa"),
            FontOpt("monospace", "Mono", 12, "Lyrics Aa"), FontOpt("sans-serif-rounded", "Rounded", 13, "Lyrics Aa"),
            FontOpt("cursive", "Cursive", 14, "Lyrics Aa"), FontOpt("sans-serif-condensed", "Condensed", 15, "Lyrics Aa")),
        "日本語" to listOf(
            FontOpt("sans-serif", "ゴシック", 20, "歌詞あア"), FontOpt("serif", "明朝", 21, "歌詞あア"),
            FontOpt("sans-serif-rounded", "丸ゴシック", 22, "歌詞あア"), FontOpt("monospace", "等幅", 23, "歌詞あア")),
        "한국어" to listOf(
            FontOpt("sans-serif", "고딕", 30, "가사 Aa"), FontOpt("serif", "명조", 31, "가사 Aa"),
            FontOpt("sans-serif-rounded", "둥근고딕", 32, "가사 Aa"), FontOpt("monospace", "고정폭", 33, "가사 Aa"))
    )
    private fun templateName() =
        templateCats.flatMap { it.second }.firstOrNull { it.third == style.template }?.second ?: "大封面"
    private fun fontName() =
        fontCats.flatMap { it.second }.firstOrNull { it.id == style.fontFamily }?.label ?: "黑体"

    /** Single entry row: icon + label + current value + chevron. */
    private fun pickerEntry(parent: LinearLayout, icon: String, label: String, value: String,
                            onOpen: (TextView) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(58); setPadding(dp(2), dp(6), dp(2), dp(6))
            contentDescription = "$label，当前$value"
        }
        row.addView(tv(icon, 15f, true).apply {
            gravity = Gravity.CENTER; background = inset(19)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(14) }
        })
        row.addView(tv(label, 15f).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        val valueTv = tv(value, 14f, a = 140).apply {
            maxLines = 1; layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
        }
        row.addView(valueTv)
        row.addView(tv("›", 22f, a = 120))
        row.setOnClickListener { haptic(); onOpen(valueTv) }
        pressAnim(row); parent.addView(row)
        parent.addView(hairline().apply {
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0; bottomMargin = 0; leftMargin = dp(54) }
        })
    }
    private fun templateEntry(parent: LinearLayout) =
        pickerEntry(parent, "▦", "视频模板", templateName()) { showTemplatePicker(it) }
    private fun fontEntry(parent: LinearLayout) =
        pickerEntry(parent, "Aa", "歌词字体", fontName()) { showFontPicker(it) }

    /** Second-level picker sheet (bottom, floating rounded card). The pinned
     *  preview stays visible above it, so picks preview live. */
    private fun showPickerSheet(title: String, build: (LinearLayout) -> Unit): Dialog {
        lateinit var dialog: Dialog
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(12), dp(22), dp(20))
            background = glass(cardC, uiRadius, if (dark) 238 else 245)
        }
        sheet.addView(View(this).apply {
            background = rounded(alpha(textC, if (dark) 70 else 55), 3)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(12)
            }
        })
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(tv(title, 19f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        head.addView(tv("完成", 14.5f, true).apply {
            gravity = Gravity.CENTER; background = inset(18)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { haptic(); dialog.dismiss() }
        })
        sheet.addView(head)
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        build(inner)
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(-1,
                min(dp(430), (resources.displayMetrics.heightPixels * 0.48f).toInt()))
        }
        scroll.addView(inner); sheet.addView(scroll)
        dialog = Dialog(this).apply {
            setContentView(sheet)
            setCanceledOnTouchOutside(true)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM)
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
                setDimAmount(0.32f)
                attributes = attributes.apply { y = dp(16) }
            }
        }
        sheet.layoutParams = FrameLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16); rightMargin = dp(16)
        }
        dialog.show()
        sheet.alpha = 0f; sheet.translationY = dp(64).toFloat()
        sheet.animate().alpha(1f).translationY(0f).setDuration(340)
            .setInterpolator(OvershootInterpolator(0.55f)).start()
        return dialog
    }

    /** One selectable row inside a picker sheet; returns its repaint lambda so
     *  selection state updates in place (no sheet/page rebuild). */
    private fun pickerRow(parent: LinearLayout, icon: String, label: String,
                          selected: () -> Boolean, sampleFamily: String? = null,
                          sampleText: String = "歌词 Aa",
                          onSelect: () -> Unit): () -> Unit {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48); setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            contentDescription = label
        }
        val iconTv = tv(icon, 16f, true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(34), -2).apply { rightMargin = dp(10) }
        }
        val labelTv = tv(label, 15f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        row.addView(iconTv); row.addView(labelTv)
        val sampleTv = sampleFamily?.let { fam ->
            tv(sampleText, 15f, true).apply {
                typeface = Typeface.create(fam, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10) }
            }.also { row.addView(it) }
        }
        val checkTv = tv("✓", 16f, true).apply {
            gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(dp(24), -2)
        }
        row.addView(checkTv)
        fun paint() {
            val on = selected()
            row.background = if (on) glass(if (dark) Color.WHITE else Color.rgb(28, 28, 30), 18)
                else glass(if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242), 18, if (dark) 200 else 235)
            val fg = if (on) (if (dark) Color.BLACK else Color.WHITE) else alpha(textC, 190)
            iconTv.setTextColor(fg); labelTv.setTextColor(fg); sampleTv?.setTextColor(fg)
            checkTv.setTextColor(fg); checkTv.visibility = if (on) View.VISIBLE else View.INVISIBLE
        }
        paint(); pressAnim(row)
        row.setOnClickListener { onSelect() }
        parent.addView(row)
        return ::paint
    }

    private fun showTemplatePicker(entryValue: TextView) {
        showPickerSheet("视频模板") { box ->
            val paints = mutableListOf<() -> Unit>()
            for ((cat, items) in templateCats) {
                box.addView(fieldLabel(cat))
                for ((icon, label, id) in items) {
                    paints += pickerRow(box, icon, label, { style.template == id }) {
                        if (style.template == id) return@pickerRow
                        Haptics.selection(this@MainActivity)
                        style = style.copy(template = id); saveSettings()
                        entryValue.text = templateName()
                        paints.forEach { it() }
                        transitionPreview()
                    }
                }
            }
        }
    }
    private var footageLoadingKey = ""
    /** AI MV · 实景混剪: real free-license footage per lyric section, cached
     *  once per song, with credit lines kept for 素材来源. */
    private fun ensureRealFootage() {
        if (song.title.isEmpty() || style.footageImages.isNotEmpty()) return
        val key = song.title + "|" + song.artist
        if (footageLoadingKey == key) return
        footageLoadingKey = key
        status("AI MV：按歌词情绪找实景素材…")
        thread {
            val footage = try {
                realFootageImages(song, cacheDir, aiConfig(), style.footageStyle) { msg -> runOnUiThread { status(msg) } }
            } catch (e: Exception) { emptyList() }
            runOnUiThread {
                footageLoadingKey = ""
                if (footage.isNotEmpty()) {
                    style = style.copy(footageImages = footage.map { it.bmp },
                        footageCredits = footage.map { it.credit })
                    status("实景素材就绪（${footage.size} 段，已缓存；来源见导出栏「素材来源」）")
                    transitionPreview()
                } else status("实景素材没找到，先用专辑融化背景")
            }
        }
    }
    private fun clearFootageCache() {
        try {
            val keyBase = (song.title + "|" + song.artist + "|" + style.footageStyle).hashCode().toUInt().toString(16)
            val dir = File(cacheDir, "real-footage")
            for (i in 0 until 4) {
                File(dir, "$keyBase-$i.jpg").delete(); File(dir, "$keyBase-$i.txt").delete()
            }
        } catch (e: Exception) { }
    }
    private fun showFootageCredits() {
        val credits = style.footageCredits
        val text = if (credits.isEmpty()) "还没有实景素材。切到「AI MV · 实景混剪」模板后会自动按歌词找素材。"
            else credits.mapIndexed { i, c -> "${i + 1}. $c" }.joinToString("\n\n") +
                "\n\n素材为真实图片/视频帧，来自 Wikimedia Commons / Openverse 的 CC0、Public domain 或 CC BY 授权；发布时请保留署名。"
        AlertDialog.Builder(this).setTitle("素材来源").setMessage(text)
            .setPositiveButton("复制署名") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("footage credits", text))
                status("署名已复制")
            }
            .setNegativeButton("关闭", null).show()
    }
    /** Footage style preset/custom: biases real-footage search keywords and
     *  the render grade; refetches (cache is per-style). Never generates. */
    private fun applyFootageStyle(newStyle: String) {
        style = style.copy(footageStyle = newStyle,
            footageImages = emptyList(), footageCredits = emptyList())
        saveSettings()
        status(if (newStyle.isEmpty()) "素材风格：按歌词自动" else "素材风格：$newStyle")
        transitionPreview()
        if (song.title.isNotEmpty()) ensureRealFootage()
    }

    /** AI command window: MV production commands ONLY. Local rules first;
     *  a configured custom AI may only map free text onto the same whitelist
     *  of actions. Anything else is refused with examples. */
    private fun runMvCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty()) return
        fun done(msg: String) {
            saveSettings(); resizePreview(); transitionPreview(); status("指令：$msg")
        }
        val presets = listOf("夜景霓虹", "海边日落", "雨天街道", "山野公路",
            "复古胶片", "黑白极简", "森林晨雾", "城市天台")
        when {
            cmd.contains("导出") || cmd.contains("生成视频") -> { status("指令：导出"); exportVideo() }
            cmd.contains("播放") || cmd.contains("暂停") -> { togglePlay(); done("播放/暂停") }
            cmd.contains("换一批") || cmd.contains("换素材") || cmd.contains("重新找") -> {
                clearFootageCache()
                style = style.copy(footageImages = emptyList(), footageCredits = emptyList())
                ensureRealFootage(); done("换一批实景素材")
            }
            cmd.contains("找素材") || cmd.contains("实景") -> { ensureRealFootage(); done("找实景素材") }
            cmd.contains("来源") || cmd.contains("署名") -> showFootageCredits()
            presets.any { cmd.contains(it) || cmd.contains(it.take(2)) } -> {
                val p = presets.first { cmd.contains(it) || cmd.contains(it.take(2)) }
                applyFootageStyle(p)
            }
            cmd.contains("风格") -> {
                val custom = cmd.substringBefore("风格").trim()
                    .removePrefix("换").removePrefix("用").removePrefix("要").trim()
                if (custom.isNotEmpty()) applyFootageStyle(custom)
                else status("指令：说清风格，如「老城区黄昏风格」")
            }
            cmd.contains("字幕大") || cmd.contains("歌词大") || cmd.contains("字大") -> {
                style = style.copy(fontScale = (style.fontScale + 0.1f).coerceAtMost(1.5f)); done("歌词字号加大")
            }
            cmd.contains("字幕小") || cmd.contains("歌词小") || cmd.contains("字小") -> {
                style = style.copy(fontScale = (style.fontScale - 0.1f).coerceAtLeast(0.7f)); done("歌词字号减小")
            }
            cmd.contains("频谱") -> {
                style = style.copy(showSpectrum = !cmd.contains("关")); done("频谱${if (style.showSpectrum) "开" else "关"}")
            }
            cmd.contains("翻译") -> {
                style = style.copy(showTrans = !cmd.contains("关")); done("翻译${if (style.showTrans) "开" else "关"}")
            }
            cmd.contains("逐字") -> {
                style = style.copy(karaoke = !cmd.contains("关")); done("逐字${if (style.karaoke) "开" else "关"}")
            }
            cmd.contains("竖屏") -> {
                style = style.copy(aspect = 1, vertical = true); res = 1080; fps = 60; done("抖音竖屏 1080×1920")
            }
            cmd.contains("横屏") -> {
                style = style.copy(aspect = 0, vertical = false); res = 1440; fps = 60; done("横屏 2K60")
            }
            cmd.contains("水印") -> {
                val wm = cmd.substringAfter("水印").trim().removePrefix("改成").removePrefix("换成").trim()
                style = style.copy(watermark = wm); done("水印 ${wm.ifEmpty { "（关）" }}")
            }
            cmd.contains("提前") -> { offset -= 0.2f; done("歌词提前 0.2s（偏移 ${"%.2f".format(offset)}s）") }
            cmd.contains("延后") || cmd.contains("推迟") -> {
                offset += 0.2f; done("歌词延后 0.2s（偏移 ${"%.2f".format(offset)}s）")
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
                    runOnUiThread {
                        when {
                            action.startsWith("style:") ->
                                applyFootageStyle(action.removePrefix("style:").trim())
                            action == "export" -> exportVideo()
                            action == "play" -> togglePlay()
                            action == "refetch" -> runMvCommand("换一批素材")
                            action == "credits" -> showFootageCredits()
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
    private fun showFontPicker(entryValue: TextView) {
        showPickerSheet("歌词字体") { box ->
            val paints = mutableListOf<() -> Unit>()
            for ((cat, items) in fontCats) {
                box.addView(fieldLabel(cat))
                for (opt in items) {
                    paints += pickerRow(box, "Aa", opt.label, { style.fontFamily == opt.id },
                        sampleFamily = opt.family, sampleText = opt.sample) {
                        if (style.fontFamily == opt.id) return@pickerRow
                        Haptics.selection(this@MainActivity)
                        style = style.copy(fontFamily = opt.id,
                            serif = fontStyleIndex(opt.id) == 1); saveSettings()
                        entryValue.text = fontName()
                        paints.forEach { it() }
                        transitionPreview()
                    }
                }
            }
        }
    }

    private var previewOverlay: ImageView? = null
    /** Template/font switch: keep the same preview view + bitmap, redraw the new
     *  frame into it, and crossfade the old frame out on top (nonlinear
     *  decelerate). No page rebuild, no empty ImageView, no flash. */
    private fun transitionPreview() {
        val pv = preview ?: return
        val parent = pv.parent as? FrameLayout
        if (parent == null) { // non-sticky preview: in-place redraw + spring settle
            updatePreview()
            pv.scaleX = 0.997f; pv.scaleY = 0.997f
            pv.animate().scaleX(1f).scaleY(1f).setDuration(300)
                .setInterpolator(OvershootInterpolator(0.9f)).start()
            return
        }
        previewOverlay?.let {
            it.animate().cancel(); (it.parent as? ViewGroup)?.removeView(it)
        }
        previewOverlay = null
        val old = previewBmp?.takeIf { !it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, false)
        updatePreview() // same bitmap, new template drawn into it
        if (old == null) return
        val lp = pv.layoutParams as? FrameLayout.LayoutParams // position from pv.left/top below
        val overlay = ImageView(this).apply {
            scaleType = pv.scaleType; setImageBitmap(old)
            outlineProvider = pv.outlineProvider; clipToOutline = true
            isClickable = false; isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        previewOverlay = overlay
        parent.addView(overlay, parent.indexOfChild(pv) + 1,
            FrameLayout.LayoutParams(pv.layoutParams.width, pv.layoutParams.height).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                leftMargin = pv.left; topMargin = pv.top
            })
        overlay.animate().alpha(0f).setDuration(300)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .withEndAction {
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                if (previewOverlay === overlay) previewOverlay = null
                old.recycle()
            }.start()
    }
    // iOS segmented control (sliding thumb)
    private fun segmented(parent: LinearLayout, labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
        parent.addView(SegmentedView(this, labels, selected, dark, textC) { i ->
            onPick(i); saveSettings(); resizePreview(); updatePreview()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(2) }
        })
    }
    /** Sliders live behind a tap row (second-level adjustment sheet), never inline:
     *  scrolling the page can no longer drag a slider by accident. The row only
     *  shows label + current value + chevron; tapping opens the sheet. */
    private fun slider(parent: LinearLayout, label: String, value: Float, min: Float, maxV: Float, fmt: (Float) -> String, onChange: (Float) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48); setPadding(dp(2), dp(4), dp(2), dp(4))
        }
        row.addView(tv(label, 15f).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        val valueTv = tv(fmt(value), 14f, a = 140).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
        }
        row.addView(valueTv)
        row.addView(tv("›", 22f, a = 120))
        row.setOnClickListener {
            haptic()
            showSliderSheet(label, value, min, maxV, fmt) { nv ->
                valueTv.text = fmt(nv); onChange(nv); updatePreview()
            }
        }
        pressAnim(row)
        parent.addView(row)
        parent.addView(hairline().apply {
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0; bottomMargin = 0; leftMargin = dp(2) }
        })
    }

    /** Bottom adjustment sheet for one slider: big value, iOS slider with
     *  detent haptics, -/+ steppers, min/max labels, done button.
     *  Preview (sticky top) stays visible and updates live while dragging. */
    private fun showSliderSheet(label: String, value: Float, min: Float, maxV: Float,
                                fmt: (Float) -> String, onChange: (Float) -> Unit) {
        var current = value.coerceIn(min, maxV)
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(20))
            background = glass(cardC, uiRadius, if (dark) 235 else 242)
        }
        // grabber pill
        sheet.addView(View(this).apply {
            background = rounded(alpha(textC, if (dark) 70 else 55), 3)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(14)
            }
        })
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(tv(label, 17f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        val bigValue = tv(fmt(current), 20f, true).apply { setTextColor(accent) }
        head.addView(bigValue)
        sheet.addView(head)
        lateinit var sliderView: IosSlider
        sliderView = IosSlider(this, current, min, maxV, accent, dark, textC, fmt) { nv ->
            current = nv; bigValue.text = fmt(nv); onChange(nv)
        }
        sheet.addView(sliderView.apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        })
        val rangeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rangeRow.addView(tv(fmt(min), 12f, a = 130).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        rangeRow.addView(tv(fmt(maxV), 12f, a = 130))
        sheet.addView(rangeRow)
        // steppers for precise values (offset 0.05s, percent sliders 1%, blur/radius 1)
        val step = when {
            maxV - min >= 10f -> 1f
            maxV - min >= 2f -> 0.05f
            else -> 0.01f
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        actions.addView(smallBtn("−") { sliderView.nudge(-step) })
        actions.addView(smallBtn("+") { sliderView.nudge(step) })
        actions.addView(btn("完成", true) { /* dismissed below via dialog ref */ }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { topMargin = dp(8); leftMargin = dp(4) }
        })
        sheet.addView(actions)

        val dialog = Dialog(this).apply {
            setContentView(sheet)
            setCanceledOnTouchOutside(true)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM)
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
                setDimAmount(0.45f)
                attributes = attributes.apply { y = dp(16) }
            }
            // refresh rows/values (and apply radius/font) once, after adjusting
            setOnDismissListener {
                saveSettings(); updatePreview()
                if (label == "圆角" || label == "界面字号") buildUi()
            }
        }
        // wire the done button (last child of actions) to dismiss
        (actions.getChildAt(2) as Button).setOnClickListener { haptic(); dialog.dismiss() }
        // sheet content insets: side margins so the rounded card floats
        sheet.layoutParams = FrameLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16); rightMargin = dp(16)
        }
        dialog.show()
        sheet.alpha = 0f; sheet.translationY = dp(64).toFloat()
        sheet.animate().alpha(1f).translationY(0f).setDuration(340)
            .setInterpolator(OvershootInterpolator(0.55f)).start()
    }
    private val sectionViews = mutableMapOf<String, Pair<LinearLayout, TextView>>()
    // Live refs to section header summaries so value changes update in place
    // (animated) instead of rebuilding the whole page just to refresh a label.
    private val sectionSummaryViews = mutableMapOf<String, TextView>()
    private fun closeSectionAnimated(key: String) {
        val (box, chev) = sectionViews[key] ?: return
        if (box.visibility != View.VISIBLE) return
        chev.animate().rotation(0f).setDuration(300).setInterpolator(OvershootInterpolator(1.1f)).start()
        val startH = box.height
        val anim = android.animation.ValueAnimator.ofInt(startH, 0)
        anim.duration = 300; anim.interpolator = DecelerateInterpolator(1.6f)
        anim.addUpdateListener {
            box.layoutParams = LinearLayout.LayoutParams(-1, it.animatedValue as Int)
            box.alpha = 1f - it.animatedFraction
        }
        anim.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: android.animation.Animator) {
                box.visibility = View.GONE; box.alpha = 1f
                box.layoutParams = LinearLayout.LayoutParams(-1, -2)
            }
        }); anim.start()
    }
    private fun section(parent: LinearLayout, key: String, title: String, summary: String, body: (LinearLayout) -> Unit) {
        val c = card()
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(44)
        }
        val num = title.substringBefore(" ·").trim()
        val name = title.substringAfter("·", title).trim()
        val icon = when (key) { "s1" -> "♪"; "s2" -> "◎"; "s3" -> "▦"; "s4" -> "⤓"; "cover" -> "▧"; else -> "•" }
        head.addView(tv(icon, 19f, true).apply {
            gravity = Gravity.CENTER; setTextColor(textC)
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(34)).apply { rightMargin = dp(8) }
        })
        if (num.length == 1 && num[0].isDigit()) {
            head.addView(tv(num, 13f, true, 150).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
            })
        }
        head.addView(tv(name, 17f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        if (summary.isNotEmpty()) {
            val summaryTv = tv(summary, 12.5f, a = 150).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
            }
            sectionSummaryViews[key] = summaryTv
            head.addView(summaryTv)
        } else sectionSummaryViews.remove(key)
        val chevron = tv("›", 22f, a = 140).apply {
            rotation = if (key in collapsed) 0f else 90f
        }
        head.addView(chevron)
        pressAnim(head)
        c.addView(head)
        val bodyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bodyBox.addView(hairline()); body(bodyBox)
        if (key in collapsed) bodyBox.visibility = View.GONE
        sectionViews[key] = bodyBox to chevron
        c.addView(bodyBox)
        head.setOnClickListener {
            Haptics.selection(this)
            val opening = key in collapsed
            if (opening) {
                collapsed.remove(key)
                // Accordion (settings toggle): opening one major section closes the others.
                if (accordionExclusive) for (other in listOf("s1", "s2", "s3", "s4")) if (other != key && other !in collapsed) {
                    collapsed.add(other); closeSectionAnimated(other)
                }
            } else collapsed.add(key)
            chevron.animate().rotation(if (opening) 90f else 0f).setDuration(300)
                .setInterpolator(OvershootInterpolator(1.1f)).start()
            // Measure natural height, then spring height+alpha in place:
            // scroll position and pinned preview are untouched, no flicker.
            val widthSpec = View.MeasureSpec.makeMeasureSpec(
                (c.width - c.paddingLeft - c.paddingRight).coerceAtLeast(1), View.MeasureSpec.EXACTLY)
            bodyBox.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val targetH = bodyBox.measuredHeight
            if (opening) {
                bodyBox.visibility = View.VISIBLE; bodyBox.alpha = 0f
                bodyBox.layoutParams = LinearLayout.LayoutParams(-1, 0)
                val anim = android.animation.ValueAnimator.ofInt(0, targetH)
                anim.duration = 360; anim.interpolator = OvershootInterpolator(0.45f)
                anim.addUpdateListener {
                    bodyBox.layoutParams = LinearLayout.LayoutParams(-1, it.animatedValue as Int)
                    bodyBox.alpha = (it.animatedFraction).coerceIn(0f, 1f)
                }
                anim.addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        bodyBox.layoutParams = LinearLayout.LayoutParams(-1, -2); bodyBox.alpha = 1f
                    }
                }); anim.start()
            } else {
                val startH = bodyBox.height
                val anim = android.animation.ValueAnimator.ofInt(startH, 0)
                anim.duration = 300; anim.interpolator = DecelerateInterpolator(1.6f)
                anim.addUpdateListener {
                    bodyBox.layoutParams = LinearLayout.LayoutParams(-1, it.animatedValue as Int)
                    bodyBox.alpha = 1f - it.animatedFraction
                }
                anim.addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        bodyBox.visibility = View.GONE; bodyBox.alpha = 1f
                        bodyBox.layoutParams = LinearLayout.LayoutParams(-1, -2)
                    }
                }); anim.start()
            }
        }
        parent.addView(c)
    }
    private fun status(s: String) { runOnUiThread { if (::statusTv.isInitialized) statusTv.text = s } }
    private val spectrumBuf = FloatArray(64)
    private fun spectrumAt(t: Double): FloatArray? {
        val env = envelope ?: return null
        val c = (t * 100).toInt()
        for (i in 0 until 64) spectrumBuf[i] = (env.getOrElse(c - 32 + i) { 0f }) * 2.2f
        return spectrumBuf
    }
    /** Preview bitmap at full device pixels for the actual view box — never a low-res upscale.
     *  Same size always: pinned to the top while scrolling, it does not shrink. */
    private fun frameSize(): Pair<Int, Int> {
        val availW = (resources.displayMetrics.widthPixels - dp(40)).coerceAtLeast(320)
        val maxH = dp(320)
        val (rw, rh) = when (style.aspect) { 1 -> 9 to 16; 2 -> 1 to 1; else -> 16 to 9 }
        var w = availW; var h = w * rh / rw
        if (h > maxH) { h = maxH; w = h * rw / rh }
        return w to h
    }
    /** Aspect/layout change: resize pinned preview in place (spring settle), no page rebuild. */
    private fun resizePreview() {
        val pv = preview ?: return
        val wrap = previewWrap ?: return
        val (fw, fh) = frameSize()
        if (wrap.layoutParams.width == fw && wrap.layoutParams.height == fh) return
        previewBmp = null
        pv.layoutParams = FrameLayout.LayoutParams(fw, fh)
        wrap.layoutParams = if (previewSticky) FrameLayout.LayoutParams(fw, fh).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; topMargin = dp(12)
        } else LinearLayout.LayoutParams(fw, fh).apply {
            gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16)
        }
        if (previewSticky && ::content.isInitialized) {
            currentStickyTopPad = fh + dp(28)
            content.setPadding(dp(20), currentStickyTopPad, dp(20), content.paddingBottom)
        }
        wrap.scaleX = 0.97f; wrap.scaleY = 0.97f
        wrap.animate().scaleX(1f).scaleY(1f).setDuration(340)
            .setInterpolator(OvershootInterpolator(0.9f)).start()
    }
    private fun togglePlay() {
        if (song.title.isEmpty()) { status("先生成歌曲"); return }
        val p = player
        if (p != null) {
            previewPlaying = false
            if (p.isPlaying) p.pause() else {
                if (playTime >= previewDuration() - 0.1) { p.seekTo(0); playTime = 0.0 }; p.start()
            }
        } else {
            if (!previewPlaying && playTime >= previewDuration() - 0.1) playTime = 0.0
            previewPlaying = !previewPlaying
            previewLastMs = SystemClock.elapsedRealtime()
        }
        refreshPlayUi(); ensureFrameLoop()
    }
    private var previewBmp: Bitmap? = null
    private val previewCanvas = Canvas().apply {
        drawFilter = PaintFlagsDrawFilter(0, Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    }
    /** AI MV is its own bottom tab, not a template: on that tab rendering and
     *  export always use the real-footage montage (26); the 生成 tab keeps
     *  whatever template was picked there. */
    private fun effectiveStyle(): Style =
        if (tab == 3) style.copy(template = 26) else style
    private fun updatePreview() {
        val pv = preview ?: return
        if (pv.parent == null) return
        val (w, h) = frameSize()
        var bmp = previewBmp
        if (bmp == null || bmp.width != w || bmp.height != h) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); previewBmp = bmp
        }
        val cv = previewCanvas.apply { setBitmap(bmp) }
        drawFrame(cv, w, h, song, playTime + offset, effectiveStyle(), spectrumAt(playTime))
        if (pv.drawable == null) pv.setImageBitmap(bmp) else pv.invalidate()
    }

    private fun saveSettings() {
        try { getSharedPreferences("settings", MODE_PRIVATE).edit()
            .putString("pal", pal.name)
            .putInt("customBg", customBg ?: Int.MIN_VALUE).putInt("customCard", customCard ?: Int.MIN_VALUE)
            .putInt("customAccent", customAccent ?: Int.MIN_VALUE).putInt("customButton", customButton ?: Int.MIN_VALUE)
            .putInt("whisperTier", whisperTier)
            .putInt("res", res).putInt("fps", fps).putInt("videoBitrateTier", videoBitrateTier).putInt("audioBitrateKbps", audioBitrateKbps).putBoolean("accordionExclusive", accordionExclusive).putBoolean("normalize", normalize).putBoolean("fade", fade)
            .putInt("uiRadius", uiRadius).putBoolean("uiV6", true).putFloat("uiFontScale", uiFontScale)
            .putBoolean("hapticsOn", hapticsOn).putFloat("hapticIntensity", hapticIntensity)
            .putString("spotifyClientId", spotifyClientId).putString("aiBaseUrl", aiBaseUrl).putString("aiModel", aiModel).putInt("appearanceMode", appearanceMode).putBoolean("karaoke", style.karaoke)
            .putInt("template", style.template).putInt("fontFamily", style.fontFamily).putString("footageStyle", style.footageStyle)
            .putBoolean("previewAutoplay", previewAutoplay).putBoolean("previewSticky", previewSticky)
            .putBoolean("showTrans", style.showTrans).putBoolean("showSpectrum", style.showSpectrum)
            .putBoolean("showTonearm", style.showTonearm).putBoolean("liquefy", style.liquefy)
            .putBoolean("grain", style.grain).putString("watermark", style.watermark).putString("hook", style.hook)
            .putFloat("blur", style.blur).putFloat("darken", style.darken).putFloat("fontScale", style.fontScale)
            .putInt("layout", style.layout).putBoolean("serif", style.serif).putInt("align", style.align)
            .putBoolean("transFirst", style.transFirst).putInt("aspect", style.aspect)
            .apply() } catch (e: Exception) { }
        Haptics.enabled = hapticsOn; Haptics.intensity = hapticIntensity
    }
    private fun loadSettings() {
        try { val sp = getSharedPreferences("settings", MODE_PRIVATE)
            palettes.firstOrNull { it.name == sp.getString("pal", null) }?.let { pal = it }
            fun col(k: String): Int? = sp.getInt(k, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
            customBg = col("customBg"); customCard = col("customCard")
            customAccent = col("customAccent"); customButton = col("customButton")
            whisperTier = sp.getInt("whisperTier", 1).coerceIn(0, 2)
            res = sp.getInt("res", res); fps = sp.getInt("fps", fps)
            videoBitrateTier = sp.getInt("videoBitrateTier", 1).coerceIn(0,3); audioBitrateKbps = sp.getInt("audioBitrateKbps", 320)
            accordionExclusive = sp.getBoolean("accordionExclusive", true)
            normalize = sp.getBoolean("normalize", normalize); fade = sp.getBoolean("fade", fade)
            uiRadius = sp.getInt("uiRadius", uiRadius); if (!sp.getBoolean("uiV6", false)) { if (uiRadius >= 30) uiRadius = 20 }; uiFontScale = sp.getFloat("uiFontScale", uiFontScale)
            appearanceMode = sp.getInt("appearanceMode", 1); spotifyClientId = sp.getString("spotifyClientId", "") ?: ""
            aiBaseUrl = sp.getString("aiBaseUrl", "") ?: ""; aiModel = sp.getString("aiModel", "") ?: ""
            hapticsOn = sp.getBoolean("hapticsOn", true); hapticIntensity = sp.getFloat("hapticIntensity", 1f)
            previewAutoplay = sp.getBoolean("previewAutoplay", true); previewSticky = sp.getBoolean("previewSticky", true)
            style = style.copy(showTrans = sp.getBoolean("showTrans", true),
                showSpectrum = sp.getBoolean("showSpectrum", true), showTonearm = sp.getBoolean("showTonearm", false),
                liquefy = sp.getBoolean("liquefy", false), grain = sp.getBoolean("grain", false),
                watermark = sp.getString("watermark", "@hANDs_dB") ?: "@hANDs_dB",
                hook = sp.getString("hook", "") ?: "", blur = sp.getFloat("blur", 55f),
                darken = sp.getFloat("darken", 0.45f), fontScale = sp.getFloat("fontScale", 1f),
                layout = sp.getInt("layout", 0), serif = sp.getBoolean("serif", false),
                align = sp.getInt("align", 0), transFirst = sp.getBoolean("transFirst", false),
                aspect = sp.getInt("aspect", 0), vertical = sp.getInt("aspect", 0) == 1,
                // 26 (AI MV) is a bottom tab now, not a template: migrate old saves.
                template = sp.getInt("template", 0).takeIf { it in 0..25 } ?: 0,
                fontFamily = sp.getInt("fontFamily", 0), footageStyle = sp.getString("footageStyle", "") ?: "")
        } catch (e: Exception) { }
        Haptics.enabled = hapticsOn; Haptics.intensity = hapticIntensity
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        if (handleSpotifyCallback(intent)) { tab = 1; buildUi(animate = true, preserveScroll = false) }
    }
    private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    // Token storage: AES-GCM with AndroidKeyStore key, ciphertext in prefs. No secret in app.
    private fun secretKey(): javax.crypto.SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("handsdb_spotify", null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder("handsdb_spotify",
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }
    private fun putSecret(k: String, v: String) {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val enc = cipher.doFinal(v.toByteArray(Charsets.UTF_8))
            getSharedPreferences("spotify", MODE_PRIVATE).edit()
                .putString(k, Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                    Base64.encodeToString(enc, Base64.NO_WRAP)).apply()
        } catch (e: Exception) { }
    }
    private fun getSecret(k: String): String {
        return try {
            val raw = getSharedPreferences("spotify", MODE_PRIVATE).getString(k, null) ?: return ""
            val (iv, enc) = raw.split(":", limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(enc, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) { "" }
    }
    /** Custom OpenAI-compatible AI for analysis/copy only. Key is AES-GCM
     *  encrypted with an AndroidKeyStore key; never leaves the device except
     *  to the base URL the user entered. */
    private fun aiConfig() = AiConfig(aiBaseUrl, aiModel, getSecret("ai_api_key"))
    private fun spotifyLoggedIn() = getSecret("refresh").isNotEmpty() || getSecret("access").isNotEmpty()
    private fun startSpotifyLogin() {
        if (spotifyClientId.isBlank()) { status("先填 Spotify Client ID（在 developer.spotify.com 建应用，Redirect URI 填 handsdb://spotify-callback）"); return }
        val verifier = b64url(ByteArray(48).also { SecureRandom().nextBytes(it) })
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val state = b64url(ByteArray(16).also { SecureRandom().nextBytes(it) })
        getSharedPreferences("spotify", MODE_PRIVATE).edit()
            .putString("verifier", verifier).putString("state", state).apply()
        saveSettings()
        val url = "https://accounts.spotify.com/authorize?client_id=${URLEncoder.encode(spotifyClientId, "UTF-8")}" +
            "&response_type=code&redirect_uri=${URLEncoder.encode("handsdb://spotify-callback", "UTF-8")}" +
            "&scope=${URLEncoder.encode("playlist-read-private user-library-read", "UTF-8")}" +
            "&code_challenge_method=S256&code_challenge=$challenge&state=$state"
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
    private fun handleSpotifyCallback(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (data.scheme != "handsdb" || data.host != "spotify-callback") return false
        val code = data.getQueryParameter("code")
        val state = data.getQueryParameter("state")
        val prefs = getSharedPreferences("spotify", MODE_PRIVATE)
        if (code.isNullOrEmpty() || state != prefs.getString("state", null)) {
            status("Spotify 登录失败或已取消"); return true
        }
        status("Spotify 登录中…")
        thread {
            try {
                val body = "grant_type=authorization_code&code=${URLEncoder.encode(code, "UTF-8")}" +
                    "&redirect_uri=${URLEncoder.encode("handsdb://spotify-callback", "UTF-8")}" +
                    "&client_id=${URLEncoder.encode(spotifyClientId, "UTF-8")}" +
                    "&code_verifier=${URLEncoder.encode(prefs.getString("verifier", "") ?: "", "UTF-8")}"
                val o = spotifyToken(body)
                putSecret("access", o.optString("access_token"))
                if (o.optString("refresh_token").isNotEmpty()) putSecret("refresh", o.optString("refresh_token"))
                prefs.edit().putLong("expiry", System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000).apply()
                runOnUiThread { status("Spotify 已登录，点「我的歌单」"); if (tab == 1) buildUi() }
            } catch (e: Exception) {
                runOnUiThread { status("Spotify 登录失败：${e.message}") }
            }
        }
        return true
    }
    private fun spotifyToken(body: String): JSONObject {
        val c = URL("https://accounts.spotify.com/api/token").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.readText() ?: ""
        if (c.responseCode !in 200..299) throw Exception("token ${c.responseCode} $text")
        return JSONObject(text)
    }
    private fun spotifyAccessToken(): String {
        val prefs = getSharedPreferences("spotify", MODE_PRIVATE)
        if (System.currentTimeMillis() < prefs.getLong("expiry", 0) - 60000) return getSecret("access")
        val refresh = getSecret("refresh")
        if (refresh.isEmpty()) return getSecret("access")
        val o = spotifyToken("grant_type=refresh_token&refresh_token=${URLEncoder.encode(refresh, "UTF-8")}" +
            "&client_id=${URLEncoder.encode(spotifyClientId, "UTF-8")}")
        putSecret("access", o.optString("access_token"))
        if (o.optString("refresh_token").isNotEmpty()) putSecret("refresh", o.optString("refresh_token"))
        prefs.edit().putLong("expiry", System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000).apply()
        return o.optString("access_token")
    }
    private fun spotifyGet(path: String): JSONObject {
        val c = URL("https://api.spotify.com/v1$path").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("Authorization", "Bearer ${spotifyAccessToken()}")
        val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.readText() ?: ""
        if (c.responseCode !in 200..299) throw Exception("Spotify API ${c.responseCode}")
        return JSONObject(text)
    }
    private fun loadSpotifyPlaylists() {
        status("读取 Spotify 歌单…")
        thread {
            try {
                val items = spotifyGet("/me/playlists?limit=50").optJSONArray("items")
                val out = mutableListOf<Triple<String, String, String>>()
                if (items != null) for (i in 0 until items.length()) {
                    val o = items.optJSONObject(i) ?: continue
                    val cover = o.optJSONArray("images")?.optJSONObject(0)?.optString("url") ?: ""
                    out.add(Triple(o.optString("id"), o.optString("name"), cover))
                    if (cover.isNotEmpty() && !playlistThumbs.containsKey(cover))
                        loadBitmap(cover)?.let { playlistThumbs[cover] = it }
                }
                runOnUiThread {
                    spotifyPlaylists = out
                    status("Spotify 歌单 ${out.size} 个，点一个看曲目"); buildUi()
                }
            } catch (e: Exception) {
                runOnUiThread { Haptics.error(this@MainActivity); status("读取失败：${e.message}，可能要重新登录") }
            }
        }
    }
    private fun loadSpotifyTracks(id: String, name: String) {
        status("读取曲目…")
        thread {
            try {
                val items = spotifyGet("/playlists/$id/tracks?limit=100").optJSONArray("items")
                val out = mutableListOf<PlaylistTrack>()
                if (items != null) for (i in 0 until items.length()) {
                    val t = items.optJSONObject(i)?.optJSONObject("track") ?: continue
                    val artist = t.optJSONArray("artists")?.let { arr ->
                        (0 until arr.length()).joinToString("/") { arr.optJSONObject(it)?.optString("name") ?: "" }
                    } ?: ""
                    val cover = t.optJSONObject("album")?.optJSONArray("images")
                        ?.optJSONObject(0)?.optString("url") ?: ""
                    out.add(PlaylistTrack(t.optString("name"), artist, cover,
                        t.optLong("duration_ms") / 1000.0))
                    if (cover.isNotEmpty() && !playlistThumbs.containsKey(cover) && out.size <= 60)
                        loadBitmap(cover)?.let { playlistThumbs[cover] = it }
                }
                runOnUiThread {
                    playlistName = name; playlistTracks = out
                    status("$name · ${out.size} 首，点一首生成"); buildUi()
                }
            } catch (e: Exception) {
                runOnUiThread { Haptics.error(this@MainActivity); status("读取曲目失败：${e.message}") }
            }
        }
    }

    private fun buildUi(animate: Boolean = false, preserveScroll: Boolean = true) {
        saveSettings()
        val savedScroll = if (preserveScroll) (scrollView?.scrollY ?: 0) else 0
        window.statusBarColor = bg; window.navigationBarColor = bg
        window.decorView.systemUiVisibility = if (dark) 0 else
            (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
        val root = FrameLayout(this).apply { setBackgroundColor(bg) }
        val bgView = BgView(this, bg, accent, dark)
        root.addView(bgView, FrameLayout.LayoutParams(-1, -1))
        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            scrollView = this
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(104)) }
        scroll.addView(content); main.addView(scroll); root.addView(main)

        // iOS large title per tab
        val titles = listOf("生成", "歌单", "封面", "AI MV", "我的设置")
        content.addView(tv("hANDs#dB", 11.5f, true, 120).apply {
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(-2, -2)
        })
        content.addView(tv(titles[tab], 34f, true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        })
        statusTv = tv(statusText(), 13f, a = 130).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        }
        content.addView(statusTv)
        content.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(24)) })

        var stickyTopPad = dp(18)
        if (tab == 0 || tab == 3) { // pinned preview on 生成 and AI MV tabs; cover tab has none
            // Pinned preview: video at original size fixed to the top while
            // controls scroll underneath. Progress bar is an embedded overlay
            // inside the video: tap video shows it, idle auto-hides, drag seeks.
            val (fw, fh) = frameSize()
            preview = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = glass(cardC, 28, 255)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) =
                        o.setRoundRect(0, 0, v.width, v.height, dp(28).toFloat())
                }
                clipToOutline = true; elevation = 0f
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                contentDescription = "视频预览，点按播放或暂停并显示进度"
                setOnClickListener { Haptics.click(this@MainActivity); togglePlay(); showPreviewProgress() }
            }
            previewProgress = PreviewProgressView(this).apply {
                visibility = View.INVISIBLE; alpha = 0f
                onSeek = { frac ->
                    val dur = previewDuration()
                    if (dur > 0) {
                        playTime = frac * dur
                        player?.seekTo((playTime * 1000).toInt())
                        previewLastMs = SystemClock.elapsedRealtime()
                        updatePreview()
                    }
                }
                onScrub = { scrubbing ->
                    progressScrubbing = scrubbing
                    if (scrubbing) handler.removeCallbacks(hideProgressRunnable)
                    else showPreviewProgress()
                }
            }
            val wrap = FrameLayout(this).apply {
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) =
                        o.setRoundRect(0, 0, v.width, v.height, dp(28).toFloat())
                }
                clipToOutline = true; elevation = 0f
            }
            previewWrap = wrap
            wrap.addView(preview, FrameLayout.LayoutParams(fw, fh))
            wrap.addView(previewProgress, FrameLayout.LayoutParams(-1, dp(28)).apply {
                gravity = Gravity.BOTTOM; leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(6)
            })
            if (previewSticky) {
                root.addView(wrap, FrameLayout.LayoutParams(fw, fh).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = dp(12)
                })
                stickyTopPad = fh + dp(28)
            } else {
                wrap.layoutParams = LinearLayout.LayoutParams(fw, fh).apply {
                    gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16)
                }
                content.addView(wrap)
                stickyTopPad = dp(18)
            }
            content.setPadding(dp(20), stickyTopPad, dp(20), dp(104))
            playBtn = null; timeTv = null; previewWave = null
            if (song.title.isNotEmpty()) wrap.post { showPreviewProgress() }
        } else {
            preview = null; previewWrap = null; previewProgress = null
            playBtn = null; timeTv = null; previewWave = null
        }

        currentStickyTopPad = stickyTopPad
        when (tab) { 0 -> tabGenerate(false); 1 -> tabPlaylist(); 2 -> tabCover(); 3 -> tabGenerate(true); else -> tabSettings() }

        // No sticky action: export lives in-flow at the end of the generate flow (section 4).
        // floating solid bottom nav, fully rounded capsule
        val navWrap = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, dp(66)).apply {
                gravity = Gravity.BOTTOM; leftMargin = dp(34); rightMargin = dp(34); bottomMargin = dp(18)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) =
                    o.setRoundRect(0, 0, v.width, v.height, dp(33).toFloat())
            }
            clipToOutline = true; elevation = 0f
            background = glass(if (dark) Color.rgb(24, 24, 24) else Color.WHITE, 33, if (dark) 222 else 238)
        }
        // Nav material: subtle Gaussian blur (API 31+) over a flat solid backdrop.
        if (Build.VERSION.SDK_INT >= 31) {
            val blurLayer = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(bgView.snapshot(240, 80))
                setRenderEffect(android.graphics.RenderEffect.createBlurEffect(28f, 28f, android.graphics.Shader.TileMode.CLAMP))
                alpha = 0.45f
            }
            navWrap.addView(blurLayer, FrameLayout.LayoutParams(-1, -1))
        }
        val nav = NavView(this, listOf("生成", "歌单", "封面", "AI MV", "我的设置"), tab, accent, textC) { i ->
            if (tab != i) {
                tab = i; if (i != 4) settingsPage = null
                buildUi(animate = true, preserveScroll = false)
                if (i == 3) ensureRealFootage()
            }
        }
        navWrap.addView(nav, FrameLayout.LayoutParams(-1, -1))
        navWrapRef = navWrap
        if (keyboardOpen) navWrap.visibility = View.GONE
        root.addView(navWrap)
        // Keyboard: adjustResize lets content scroll above the IME, but the
        // bottom-anchored nav must never ride that resize up. It is already
        // GONE from input-focus time; insets + root-height shrink only confirm
        // open/close. Close is ignored briefly after a focus-hide so an early
        // "IME not visible yet" inset cannot resurrect the nav mid-animation.
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val imeBottom = if (Build.VERSION.SDK_INT >= 30)
                insets.getInsets(WindowInsets.Type.ime()).bottom
            else @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            val imeVisible = if (Build.VERSION.SDK_INT >= 30)
                insets.isVisible(WindowInsets.Type.ime()) && imeBottom > dp(80)
            else imeBottom > dp(120)
            if (imeVisible) setKeyboardOpen(true)
            else if (SystemClock.elapsedRealtime() - focusHideAtMs > 700) setKeyboardOpen(false)
            insets
        }
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.width != rootFullW) { rootFullW = v.width; rootFullH = v.height }
            else if (v.height > rootFullH) rootFullH = v.height
            val shrink = rootFullH - v.height
            if (shrink > dp(120)) setKeyboardOpen(true)
            else if (shrink < dp(24) &&
                SystemClock.elapsedRealtime() - focusHideAtMs > 700) setKeyboardOpen(false)
        }
        setContentView(root)
        if (animate) {
            content.alpha = 0.25f; content.translationY = dp(10).toFloat()
            content.animate().alpha(1f).translationY(0f).setDuration(300)
                .setInterpolator(DecelerateInterpolator(1.6f)).start()
            preview?.apply {
                alpha = 0.4f; scaleX = 0.985f; scaleY = 0.985f
                animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(360)
                    .setInterpolator(OvershootInterpolator(0.7f)).start()
            }
        }
        updatePreview(); refreshPlayUi(); ensureFrameLoop()
        if (savedScroll > 0) scroll.post { scroll.scrollTo(0, savedScroll) }
    }
    private fun statusText(): String = when {
        song.title.isNotEmpty() -> "${song.title} - ${song.artist} · 歌词 ${song.cues.size} 行 · $transSource"
        tab == 2 -> "先在生成页生成歌曲，这里只做封面与标题"
        tab == 1 -> "粘贴公开歌单链接，点一首直接生成"
        tab == 3 -> "实景混剪：按歌词和曲风找真实素材，不生成图片"
        else -> ""
    }

    private fun tabGenerate(aiMv: Boolean) {
        section(content, "s1", "1 · 歌曲", if (song.title.isEmpty()) "未生成" else song.title) { c ->
            c.addView(tv("支持网易云 QQ Spotify Apple YouTube", 12.5f, a = 160))
            val (linkWrap, linkEt) = clearableInput("", linkText) { linkText = "" }
            c.addView(linkWrap)
            fun applySong(s: Song) {
                song = s; style = style.copy(footageImages = emptyList(), footageCredits = emptyList())
                playTime = max(0.0, (s.cues.firstOrNull()?.t ?: 0.0) - 2.0)
                previewPlaying = previewAutoplay; previewLastMs = SystemClock.elapsedRealtime()
                collapsed.addAll(listOf("s2","s3","s4")); collapsed.remove("s1")
                transSource = transCoverage(s)
                status("已生成：${s.title} - ${s.artist}，歌词 ${s.cues.size} 行 · $transSource")
                buildUi()
                if (aiMv) ensureRealFootage()
            }
            c.addView(btn("♪  生成", true) {
                linkText = linkEt.text.toString().trim()
                val isLink = linkText.contains("http") || linkText.contains(".com") ||
                    linkText.contains("163cn.tv") || linkText.contains("youtu.be")
                status(if (isLink) "生成中…" else "搜索中…")
                thread {
                    try {
                        if (isLink) {
                            val s = fetchSong(linkText)
                            runOnUiThread { applySong(s) }
                        } else {
                            // Search text: show ALL candidates in a secondary
                            // scrolling picker (never flat-tiled, never just a few).
                            val candidates = searchCandidates(linkText)
                            runOnUiThread {
                                if (candidates.size <= 1) {
                                    thread {
                                        try {
                                            val s = if (candidates.size == 1)
                                                songFromCandidate(candidates[0])
                                                else fetchSong(linkText)
                                            runOnUiThread { applySong(s) }
                                        } catch (e: Exception) {
                                            status("生成失败：${e.message}")
                                        }
                                    }
                                } else {
                                    var dlg: Dialog? = null
                                    dlg = showPickerSheet("选择歌曲 · ${candidates.size} 个结果") { box ->
                                        candidates.forEach { cand ->
                                            // Row: album thumbnail + title +
                                            // 歌手1,歌手2_《专辑》
                                            val row = LinearLayout(this@MainActivity).apply {
                                                orientation = LinearLayout.HORIZONTAL
                                                gravity = Gravity.CENTER_VERTICAL
                                                setPadding(dp(12), dp(8), dp(12), dp(8))
                                                layoutParams = LinearLayout.LayoutParams(-1, -2)
                                                    .apply { topMargin = dp(6) }
                                                background = glass(
                                                    if (dark) Color.rgb(38, 38, 38)
                                                    else Color.rgb(240, 240, 242),
                                                    18, if (dark) 200 else 235)
                                                contentDescription = cand.title
                                            }
                                            val thumb = android.widget.ImageView(this@MainActivity).apply {
                                                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                                                    .apply { rightMargin = dp(12) }
                                                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                                                background = inset(10)
                                            }
                                            row.addView(thumb)
                                            if (cand.coverUrl.isNotEmpty()) thread {
                                                val bmp = loadCover(
                                                    cand.coverUrl.replace("3000x3000", "200x200"))
                                                if (bmp != null) runOnUiThread { thumb.setImageBitmap(bmp) }
                                            }
                                            val texts = LinearLayout(this@MainActivity).apply {
                                                orientation = LinearLayout.VERTICAL
                                                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                                            }
                                            texts.addView(tv(cand.title, 15f, true))
                                            val sub = cand.artist.replace(" & ", ",")
                                                .replace("、", ",") +
                                                if (cand.album.isNotBlank()) "_《${cand.album}》" else ""
                                            texts.addView(tv(sub, 12.5f, a = 160))
                                            row.addView(texts)
                                            pressAnim(row)
                                            row.setOnClickListener {
                                                dlg?.dismiss()
                                                status("生成中…")
                                                thread {
                                                    try {
                                                        val s = songFromCandidate(cand)
                                                        runOnUiThread { applySong(s) }
                                                    } catch (e: Exception) {
                                                        status("生成失败：${e.message}")
                                                    }
                                                }
                                            }
                                            box.addView(row)
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) { Haptics.error(this@MainActivity); status("生成失败：${e.message}") }
                }
            })
            if (pcm == null) {
                c.addView(btn("⤒  上传本地音频") {
                    startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { type = "audio/*" }, 1)
                })
            } else {
                val audioRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                }
                val replaceBtn = btn("⤒  替换音频 · ${audioName.ifEmpty { "已载入" }}") {
                    startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { type = "audio/*" }, 1)
                }
                replaceBtn.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                replaceBtn.maxLines = 1
                replaceBtn.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                replaceBtn.setPadding(dp(16), 0, dp(16), 0)
                audioRow.addView(replaceBtn)
                val removeBtn = btn("✕") {
                    player?.release(); player = null
                    pcm = null; envelope = null; audioName = ""
                    previewPlaying = false
                    status("音频已移除")
                    buildUi()
                }
                removeBtn.contentDescription = "移除音频"
                audioRow.addView(removeBtn)
                c.addView(audioRow)
            }
            c.addView(btn("▧  换封面图") {
                startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }, 5)
            })
            c.addView(tv("音频本地上传，不提供在线下载。${transCoverage(song)}", 12f, a = 150))
            if (song.title.isNotEmpty()) {
                c.addView(fieldLabel("歌名 / 歌手 / 专辑"))
                val titleEt = input("歌名", song.title)
                val artistEt = input("歌手", song.artist)
                val albumEt = input("专辑（可空）", song.album)
                c.addView(titleEt); c.addView(artistEt); c.addView(albumEt)
                c.addView(smallBtn("应用歌名歌手专辑") {
                    song = song.copy(title = titleEt.text.toString().trim(),
                        artist = artistEt.text.toString().trim(), album = albumEt.text.toString().trim())
                    buildUi()
                })
            }
        }

        section(content, "s2", "2 · 对齐", if (pcm == null) "未上传音频" else "偏移 ${"%.2f".format(offset)}s") { c ->
            wave = WaveView(this).apply {
                env = envelope; duration = pcm?.duration ?: song.duration
                cueTimes = song.cues.map { it.t + offset }; accent = this@MainActivity.accent; fg = textC
                layoutParams = LinearLayout.LayoutParams(-1, dp(72))
                background = inset(14)
                onSeek = { t -> player?.seekTo((t * 1000).toInt()); playTime = t; updatePreview(); invalidate() }
            }
            c.addView(wave)
            c.addView(fieldLabel("AI 对齐模型"))
            val tierHint = tv("", 12.5f, a = 145)
            fun tierHintText(t: Int): String = when (t) {
                0 -> "内置模型，离线可用，最快"
                2 -> if (Whisper.isCached(this, Whisper.Tier.SMALL)) "small 已下载，离线可用，最准也最慢"
                     else "首次使用下载约 249MB，之后离线；最准也最慢"
                else -> if (Whisper.isCached(this, Whisper.Tier.BASE)) "base 已下载，离线可用"
                        else "首次使用下载约 77MB，之后离线；准确度和速度的平衡点"
            }
            tierHint.text = tierHintText(whisperTier)
            segmented(c, listOf("快速 tiny", "准确 base", "最准 small"), whisperTier) {
                whisperTier = it
                // in-place nonlinear hint swap; segmented thumb already slides
                tierHint.animate().alpha(0f).setDuration(120)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .withEndAction {
                        tierHint.text = tierHintText(it)
                        tierHint.animate().alpha(1f).setDuration(220)
                            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
                    }.start()
            }
            c.addView(tierHint)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(smallBtn("波形对齐") {
                val p = pcm
                if (p == null) status("先上传音频")
                else thread { val msg = alignCues(song.cues, p); runOnUiThread { status(msg); buildUi() } }
            })
            row.addView(smallBtn("AI 自动对齐") {
                val p = pcm
                if (p == null) status("先上传音频")
                else {
                    status("AI 对齐中（Whisper ${listOf("tiny", "base", "small")[whisperTier.coerceIn(0,2)]}，本地运行）…")
                    thread {
                        try {
                            val msg = Whisper.alignWithWhisper(this, song.cues, p, whisperTier) { status(it) }
                            runOnUiThread { haptic(HapticFeedbackConstants.LONG_PRESS); status(msg); buildUi() }
                        } catch (e: Exception) {
                            // fallback to waveform
                            val msg = alignCues(song.cues, p)
                            runOnUiThread { status("AI 对齐失败（${e.message}），已退回波形对齐：$msg"); buildUi() }
                        }
                    }
                }
            })
            row.addView(smallBtn(if (tapMode) "退出点按" else "点按对齐") {
                tapMode = !tapMode; tapIdx = 0; buildUi()
            })
            c.addView(row)
            if (tapMode) {
                val next = song.cues.getOrNull(tapIdx)
                c.addView(tv("点按对齐 ${tapIdx + 1}/${song.cues.size}：${next?.en ?: "完成"}", 14f, true))
                val tapBtn = btn("这一句开始了", true) {
                    haptic(HapticFeedbackConstants.VIRTUAL_KEY)
                    val cue = song.cues.getOrNull(tapIdx)
                    if (cue != null) {
                        cue.t = max(0.0, playTime - 0.12); tapIdx++
                        if (tapIdx >= song.cues.size) {
                            song.cues.sortBy { it.t }; buildWords(song.cues); tapMode = false
                            status("点按对齐完成")
                        }
                        buildUi()
                    }
                }
                tapBtn.layoutParams = LinearLayout.LayoutParams(-1, dp(72)).apply { topMargin = dp(8) }
                c.addView(tapBtn)
                val r2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                r2.addView(smallBtn("跳过") { tapIdx++; buildUi() })
                r2.addView(smallBtn("撤销") { tapIdx = max(0, tapIdx - 1); buildUi() })
                r2.addView(smallBtn("重来") { tapIdx = 0; buildUi() })
                c.addView(r2)
            }
            slider(c, "歌词偏移", offset, -3f, 3f, { "%.2fs".format(it) }) { offset = it }
            val fine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((label, d) in listOf("-0.5" to -0.5f, "-0.1" to -0.1f, "+0.1" to 0.1f, "+0.5" to 0.5f)) {
                fine.addView(smallBtn(label) { offset += d; status("偏移 ${"%.2f".format(offset)}s"); updatePreview() })
            }
            fine.addView(smallBtn("重新自动矫正") {
                val p = pcm
                if (p == null) status("先上传音频")
                else thread { offset = 0f; val msg = alignCues(song.cues, p); runOnUiThread { status(msg); buildUi() } }
            })
            c.addView(fine)
            val transRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            transRow.addView(smallBtn("自动找翻译") {
                status("找翻译中…")
                thread { translateCues(song.cues); runOnUiThread {
                    transSource = transCoverage(song); status(transSource); buildUi() } }
            })
            transRow.addView(smallBtn("重新机翻") {
                status("重新机翻中…")
                thread {
                    song.cues.forEach { if (!mostlyHan(it.en)) it.zh = "" }
                    translateCues(song.cues)
                    runOnUiThread { transSource = transCoverage(song); status(transSource); buildUi() }
                }
            })
            c.addView(transRow)
            c.addView(btn("逐句微调 / 编辑歌词") { showLyricEditor() })
            val imp = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            imp.addView(smallBtn("导入歌词文件") {
                startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { type = "*/*" }, 2)
            })
            imp.addView(smallBtn("导入翻译文件") {
                startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { type = "*/*" }, 3)
            })
            imp.addView(smallBtn("导出 SRT") { saveText(exportSRT(song.cues, offset.toDouble()), "${song.title.ifEmpty { "lyrics" }}.srt") })
            imp.addView(smallBtn("导出 LRC") { saveText(exportLRC(song.cues, offset.toDouble()), "${song.title.ifEmpty { "lyrics" }}.lrc") })
            c.addView(imp)
        }

        section(content, "s3", "3 · 版式", "") { c ->
            c.addView(fieldLabel("一键预设"))
            segmented(c, listOf("横屏 · 2K60", "竖屏 · 抖音"), if (style.aspect == 1) 1 else 0) {
                if (it == 1) { style = style.copy(aspect = 1, vertical = true, layout = 0); res = 1080; fps = 60 }
                else { style = style.copy(aspect = 0, vertical = false, layout = 0); res = 1440; fps = 60 }
                content.post { buildUi() }
            }
            if (aiMv) {
                // AI MV tab: same flow as 生成, but the picture is always the
                // real-footage montage — no template picker here.
                c.addView(fieldLabel("实景素材"))
                c.addView(tv("按歌词情绪和曲风找真实图片/视频素材（Wikimedia Commons / Openverse 免费授权），" +
                    "AI 只负责分析关键词，绝不生成图片。当前 ${style.footageImages.size} 段" +
                    if (style.footageCredits.isNotEmpty()) "，来源已标注。" else "。", 12.5f, a = 150))
                val fRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                fRow.addView(smallBtn("找实景素材") {
                    if (song.title.isEmpty()) status("先在第 1 步生成歌曲") else ensureRealFootage()
                })
                fRow.addView(smallBtn("换一批素材") {
                    if (song.title.isEmpty()) status("先在第 1 步生成歌曲") else {
                        clearFootageCache()
                        style = style.copy(footageImages = emptyList(), footageCredits = emptyList())
                        ensureRealFootage(); transitionPreview()
                    }
                })
                fRow.addView(smallBtn("素材来源") { showFootageCredits() })
                c.addView(fRow)
                c.addView(fieldLabel("素材风格"))
                val presets = listOf("夜景霓虹", "海边日落", "雨天街道", "山野公路",
                    "复古胶片", "黑白极简", "森林晨雾", "城市天台")
                var row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                presets.forEachIndexed { idx, preset ->
                    if (idx == 4) { c.addView(row); row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL } }
                    row.addView(smallBtn(if (style.footageStyle == preset) "✓ $preset" else preset) {
                        applyFootageStyle(preset)
                    })
                }
                c.addView(row)
                val styleEt = input("自定义风格，如：老城区黄昏 / desert road",
                    if (style.footageStyle in presets) "" else style.footageStyle)
                c.addView(styleEt)
                c.addView(smallBtn("应用自定义风格") {
                    applyFootageStyle(styleEt.text.toString().trim())
                })
                c.addView(fieldLabel("AI 指令"))
                val cmdEt = input("只认 MV 制作指令，如：换海边素材 / 字幕大一点 / 导出", "")
                c.addView(cmdEt)
                c.addView(btn("执行指令", true) {
                    runMvCommand(cmdEt.text.toString()); cmdEt.setText("")
                })
                c.addView(tv("可说：换一批素材、夜景风格、复古一点、字幕大一点、关频谱、横屏/竖屏、" +
                    "水印 @xxx、歌词提前、素材来源、播放、导出。其他问题这里不回答。", 12f, a = 145))
            } else {
                c.addView(fieldLabel("版式"))
                segmented(c, listOf("大封面", "黑胶", "居中字幕"), style.layout) { style = style.copy(layout = it) }
                templateEntry(c)
            }
            c.addView(fieldLabel("画幅"))
            segmented(c, listOf("16:9", "抖音 9:16", "1:1"), style.aspect) {
                style = style.copy(aspect = it, vertical = it == 1)
            }
            fontEntry(c)
            c.addView(fieldLabel("对齐 / 翻译"))
            segmented(c, listOf("左对齐", "居中", "右对齐"), style.align) { style = style.copy(align = it) }
            segmented(c, listOf("原文为主", "译文为主"), if (style.transFirst) 1 else 0) { style = style.copy(transFirst = it == 1) }
            slider(c, "背景模糊", style.blur, 0f, 120f, { "%.0f".format(it) }) { style = style.copy(blur = it) }
            slider(c, "背景压暗", style.darken, 0f, 0.9f, { "%.0f%%".format(it * 100) }) { style = style.copy(darken = it) }
            slider(c, "歌词字号", style.fontScale, 0.7f, 1.5f, { "%.0f%%".format(it * 100) }) { style = style.copy(fontScale = it) }
            c.addView(fieldLabel("画面元素"))
            elementTiles(c, listOf(
                Triple("译", "翻译", style.showTrans to { v: Boolean -> style = style.copy(showTrans = v) }),
                Triple("字", "逐字", style.karaoke to { v: Boolean -> style = style.copy(karaoke = v) }),
                Triple("≋", "频谱", style.showSpectrum to { v: Boolean -> style = style.copy(showSpectrum = v) }),
                Triple("◉", "唱臂", style.showTonearm to { v: Boolean -> style = style.copy(showTonearm = v) }),
                Triple("◍", "液化", style.liquefy to { v: Boolean -> style = style.copy(liquefy = v) }),
                Triple("✦", "胶片", style.grain to { v: Boolean -> style = style.copy(grain = v) }),
                Triple("♫", "音量", normalize to { v: Boolean -> normalize = v }),
                Triple("◐", "淡入淡出", fade to { v: Boolean -> fade = v })
            ))
            slider(c, "片头淡入", fadeInSec, 0f, 3f, { "%.1f 秒".format(it) }) { fadeInSec = it }
            slider(c, "片尾淡出", fadeOutSec, 0f, 4f, { "%.1f 秒".format(it) }) { fadeOutSec = it }
            val wmEt = input("水印", style.watermark)
            val hookEt = input("钩子文案", style.hook)
            c.addView(fieldLabel("水印 / 钩子文案")); c.addView(wmEt); c.addView(hookEt)
            c.addView(smallBtn("应用水印与钩子") {
                style = style.copy(watermark = wmEt.text.toString(), hook = hookEt.text.toString()); buildUi()
            })
            val prog = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100; visibility = View.GONE; tag = "exportProg"
                progressTintList = ColorStateList.valueOf(accent)
                progressBackgroundTintList = ColorStateList.valueOf(alpha(textC, 40))
            }
            c.addView(prog)
        }

        section(content, "s4", "4 · 导出", "${resLabel()} ${fps}fps · ${videoBitrateLabel()}码率") { c ->
            c.addView(tv(
                if (song.title.isEmpty()) "先在第 1 步生成歌曲，再回来导出。"
                else if (pcm == null) "还没有音频：可以先导出无声视频，或回第 1 步上传音频再导出带声音的。"
                else "音频已就绪，导出带声音的完整视频。", 13.5f, a = 170))
            // Export spec switching is in-place only: the segmented thumb slides
            // (nonlinear), the header summary pulses, and the estimate numbers
            // roll to the new values. Never rebuild the page for a spec change —
            // that killed the thumb animation and flashed the whole screen.
            var shownMbps = estVideoMbps()
            var shownMbMin = shownMbps * 60 / 8 + audioBitrateKbps * 60 / 8000.0
            var estAnim: ValueAnimator? = null
            fun estText(mbps: Double, mbMin: Double) =
                "当前约 ${"%.1f".format(mbps)} Mbps · 约 ${"%.0f".format(mbMin)} MB/分钟。主流为平台推荐档，默认。"
            val estTv = tv(estText(shownMbps, shownMbMin), 12f, a = 145)
            fun refreshExportSpec() {
                sectionSummaryViews["s4"]?.let { sv ->
                    sv.text = "${resLabel()} ${fps}fps · ${videoBitrateLabel()}码率"
                    sv.animate().cancel(); sv.scaleX = 1f; sv.scaleY = 1f
                    sv.animate().scaleX(1.08f).scaleY(1.08f).setDuration(150)
                        .setInterpolator(DecelerateInterpolator(1.6f))
                        .withEndAction {
                            sv.animate().scaleX(1f).scaleY(1f).setDuration(260)
                                .setInterpolator(OvershootInterpolator(1.6f)).start()
                        }.start()
                }
                val targetMbps = estVideoMbps()
                val targetMbMin = targetMbps * 60 / 8 + audioBitrateKbps * 60 / 8000.0
                estAnim?.cancel()
                val fromMbps = shownMbps; val fromMbMin = shownMbMin
                estAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 380; interpolator = DecelerateInterpolator(1.8f)
                    addUpdateListener {
                        val f = it.animatedValue as Float
                        shownMbps = fromMbps + (targetMbps - fromMbps) * f
                        shownMbMin = fromMbMin + (targetMbMin - fromMbMin) * f
                        estTv.text = estText(shownMbps, shownMbMin)
                    }
                    start()
                }
            }
            c.addView(fieldLabel("画质 / 帧率"))
            segmented(c, listOf("720p", "1080p", "2K", "4K"), listOf(720,1080,1440,2160).indexOf(res).coerceAtLeast(0)) {
                res = listOf(720,1080,1440,2160)[it]; refreshExportSpec()
            }
            segmented(c, listOf("30fps", "60fps"), if (fps == 60) 1 else 0) {
                fps = if (it == 1) 60 else 30; refreshExportSpec()
            }
            c.addView(fieldLabel("视频码率"))
            segmented(c, listOf("流畅", "主流", "高码率", "极致"), videoBitrateTier) {
                videoBitrateTier = it; refreshExportSpec()
            }
            c.addView(estTv)
            c.addView(fieldLabel("音频码率"))
            segmented(c, listOf("192k", "256k", "320k"), listOf(192,256,320).indexOf(audioBitrateKbps).coerceAtLeast(0)) {
                audioBitrateKbps = listOf(192,256,320)[it]; refreshExportSpec()
            }
            c.addView(fieldLabel("生成时长"))
            segmented(c, listOf("全曲", "15 秒", "30 秒", "60 秒"),
                listOf(0, 15, 30, 60).indexOf(expLenSec).coerceAtLeast(0)) {
                expLenSec = listOf(0, 15, 30, 60)[it]
            }
            slider(c, "从第几秒开始", expStartSec, 0f, 180f, { "%.0f 秒".format(it) }) { expStartSec = it }
            c.addView(btn("⤓  生成视频并保存", true) { exportVideo() })
            c.addView(tv("保存到系统「下载」。", 12f, a = 145))
            c.addView(fieldLabel("其他导出"))
            val other = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            other.addView(smallBtn("封面 PNG") {
                saveCover(drawCover(song, 1280, 800, style), "${song.title}-cover.png")
            })
            other.addView(smallBtn("双语 SRT") {
                saveText(exportSRT(song.cues, offset.toDouble()), "${song.title.ifEmpty { "lyrics" }}.srt")
            })
            other.addView(smallBtn("歌词 LRC") {
                saveText(exportLRC(song.cues, offset.toDouble()), "${song.title.ifEmpty { "lyrics" }}.lrc")
            })
            other.addView(smallBtn("素材来源") { showFootageCredits() })
            c.addView(other)
        }
    }

    private fun exportVideo() {
        if (song.title.isEmpty()) { status("先生成歌曲，再导出"); Haptics.error(this); return }
        previewPlaying = false; player?.let { if (it.isPlaying) it.pause() }; refreshPlayUi()
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        // Premium iOS 17 export sheet: cover, ring, percent, ETA, cancel, success actions.
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(12), dp(22), dp(20))
            background = glass(cardC, uiRadius, if (dark) 238 else 245)
        }
        sheet.addView(View(this).apply {
            background = rounded(alpha(textC, if (dark) 70 else 55), 3)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16)
            }
        })
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { rightMargin = dp(14) }
            scaleType = ImageView.ScaleType.CENTER_CROP; background = inset(14)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) =
                    o.setRoundRect(0, 0, v.width, v.height, dp(14).toFloat())
            }
            clipToOutline = true
            song.cover?.let { setImageBitmap(it) }
        })
        val headCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headCol.addView(tv(song.title, 17f, true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        headCol.addView(tv("${song.artist} · ${listOf("720p","1080p","2K","4K")[listOf(720,1080,1440,2160).indexOf(res).coerceAtLeast(0)]} ${fps}fps", 13f, a = 150))
        head.addView(headCol); sheet.addView(head)
        val ringWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) }
        }
        val ring = RingView(this, accent, textC)
        ringWrap.addView(ring, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
        val pctTv = tv("0%", 20f, true).apply { gravity = Gravity.CENTER }
        ringWrap.addView(pctTv, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
        sheet.addView(ringWrap)
        val etaTv = tv("正在生成…", 13f, a = 150).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        sheet.addView(etaTv)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(alpha(textC, 36))
            layoutParams = LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(14) }
        }
        sheet.addView(bar)
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        sheet.addView(actionRow)
        val dialog = Dialog(this).apply {
            setContentView(sheet); setCanceledOnTouchOutside(false)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM)
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
                setDimAmount(0.45f); attributes = attributes.apply { y = dp(16) }
            }
        }
        sheet.layoutParams = FrameLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16); rightMargin = dp(16)
        }
        val cancelBtn = btn("取消") {
            cancelled.set(true); Haptics.thud(this); etaTv.text = "正在取消…"
        }
        actionRow.addView(cancelBtn)
        dialog.show()
        sheet.alpha = 0f; sheet.translationY = dp(64).toFloat()
        sheet.animate().alpha(1f).translationY(0f).setDuration(340)
            .setInterpolator(OvershootInterpolator(0.55f)).start()
        val startedAt = SystemClock.elapsedRealtime()
        thread {
            try {
                val (w, h) = when (style.aspect) {
                    1 -> res to (res * 16 / 9)
                    2 -> (res * 2 / 3) to (res * 2 / 3)
                    else -> (res * 16 / 9) to res
                }
                val tmp = File(cacheDir, "handsdb.mp4")
                val start = expStartSec.toDouble()
                val segPcm = pcm?.let { p ->
                    val from = (start * p.sampleRate * p.channels).toInt().coerceIn(0, p.data.size)
                    val to = if (expLenSec > 0)
                        minOf(p.data.size, from + (expLenSec.toDouble() * p.sampleRate * p.channels).toInt())
                        else p.data.size
                    Pcm(p.sampleRate, p.channels, p.data.copyOfRange(from, maxOf(from, to)), p.sourceBitrate,
                        p.floatData?.copyOfRange(from, maxOf(from, to)))
                }
                val shifted = song.copy(
                    duration = when {
                        segPcm != null -> segPcm.duration
                        expLenSec > 0 -> expLenSec.toDouble()
                        else -> max(0.0, song.duration - start)
                    },
                    cues = song.cues.map { c ->
                        c.copy(t = c.t + offset - start,
                            words = c.words.map { it.copy(start = it.start + offset - start, end = it.end + offset - start) })
                    }.toMutableList())
                exportMp4(tmp, shifted, effectiveStyle(), segPcm, w / 2 * 2, h / 2 * 2, fps, normalize,
                    videoBitrateTier, audioBitrateKbps,
                    if (fade) fadeInSec.toDouble() else 0.0, if (fade) fadeOutSec.toDouble() else 0.0,
                    { t -> spectrumAt(t + start) },
                    { cancelled.get() }) { prog ->
                    runOnUiThread {
                        ring.setProgress(prog)
                        pctTv.text = "${(prog * 100).toInt()}%"
                        bar.progress = (prog * 1000).toInt()
                        val elapsed = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
                        etaTv.text = if (prog > 0.03f) {
                            val remain = (elapsed / prog - elapsed).coerceAtLeast(0.0)
                            "还剩约 ${remain.toInt()} 秒"
                        } else "正在生成…"
                    }
                }
                val uri = saveToDownloads(tmp, "${song.title.ifEmpty { "hands-db" }}.mp4", "video/mp4")
                runOnUiThread {
                    Haptics.success(this); status("已保存到下载")
                    ring.setProgress(1f); pctTv.text = "✓"; bar.progress = 1000
                    etaTv.text = "已保存到「下载」"
                    actionRow.removeAllViews()
                    if (uri != null) actionRow.addView(btn("分享", true) {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "video/mp4"; putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(share, "分享视频"))
                    }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { topMargin = dp(10); rightMargin = dp(8) } })
                    actionRow.addView(btn("完成") { dialog.dismiss() }.apply {
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { topMargin = dp(10) }
                    })
                }
            } catch (e: java.util.concurrent.CancellationException) {
                runOnUiThread { status("已取消导出"); dialog.dismiss() }
            } catch (e: Exception) {
                runOnUiThread {
                    Haptics.error(this@MainActivity); status("导出失败：${e.message}")
                    etaTv.text = "导出失败：${e.message}"
                    actionRow.removeAllViews()
                    actionRow.addView(btn("关闭") { dialog.dismiss() })
                }
            }
        }
    }

    private fun showLyricEditor() {
        if (song.cues.isEmpty()) { status("没有歌词"); return }
        val idx = song.cues.indexOfLast { it.t <= playTime + offset }.coerceAtLeast(0)
        val cue = song.cues[idx]
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), dp(10)) }
        layout.addView(tv("第 ${idx + 1}/${song.cues.size} 句 · ${"%.2f".format(cue.t)}s", 14f, true))
        val enEt = EditText(this).apply { setText(cue.en); hint = "原文" }
        val zhEt = EditText(this).apply { setText(cue.zh); hint = "翻译" }
        layout.addView(enEt); layout.addView(zhEt)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, d) in listOf("-0.5s" to -0.5, "-0.1s" to -0.1, "+0.1s" to 0.1, "+0.5s" to 0.5)) {
            row.addView(Button(this).apply {
                text = label; isAllCaps = false
                setOnClickListener { haptic(); cue.t = max(0.0, cue.t + d); buildWords(song.cues); updatePreview() }
            })
        }
        layout.addView(row)
        AlertDialog.Builder(this).setTitle("逐句微调 / 编辑歌词").setView(layout)
            .setPositiveButton("保存") { _, _ ->
                // Cue.en is val in model; replace cue in list
                song.cues[idx] = Cue(cue.t, enEt.text.toString(), zhEt.text.toString())
                buildWords(song.cues); status("歌词已更新"); buildUi()
            }
            .setNegativeButton("取消", null).show()
    }

    /** Template fallback, same concise format as the AI copy:
     *  one title line, two short paragraphs, one tags line. No labels. */
    private fun defaultTitles(): String {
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
            "「$hook」| ${song.artist}《${song.title}》",
            "",
            "《${song.title}》是 ${song.artist} 的一首歌$albumText。不用想太多，戴上耳机，完整听一遍。",
            "",
            para2,
            "",
            listOf("#$artistTag", "#宝藏歌曲", "#小众音乐", "#深夜歌单", "#单曲循环")
                .filter { it.length > 1 }.joinToString(" ")
        ).joinToString("\n")
    }

    private fun tabPlaylist() {
        // Spotify official OAuth (PKCE, user's own Client ID, no secret)
        val sp = card(); content.addView(sp)
        sp.addView(tv("Spotify", 17f, true))
        sp.addView(tv(if (spotifyLoggedIn()) "已登录，可读取你的歌单。" else
            "官方授权登录。先在 developer.spotify.com 建应用，Redirect URI 填 handsdb://spotify-callback，把 Client ID 填这里。", 13f, a = 150))
        val cidEt = input("Spotify Client ID", spotifyClientId); sp.addView(cidEt)
        sp.addView(btn(if (spotifyLoggedIn()) "重新登录 Spotify" else "登录 Spotify", true) {
            spotifyClientId = cidEt.text.toString().trim(); startSpotifyLogin()
        })
        if (spotifyLoggedIn()) {
            sp.addView(btn("我的歌单") {
                spotifyClientId = cidEt.text.toString().trim(); saveSettings(); loadSpotifyPlaylists()
            })
            spotifyPlaylists.forEach { (id, name, cover) ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(56); setPadding(dp(2), dp(6), dp(2), dp(6))
                }
                row.addView(ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(12) }
                    scaleType = ImageView.ScaleType.CENTER_CROP; background = inset(12)
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: Outline) =
                            o.setRoundRect(0, 0, v.width, v.height, dp(12).toFloat())
                    }
                    clipToOutline = true
                    playlistThumbs[cover]?.let { setImageBitmap(it) }
                })
                row.addView(tv(name, 15.5f).apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                })
                row.addView(tv("›", 22f, a = 120))
                row.setOnClickListener { haptic(); loadSpotifyTracks(id, name) }
                pressAnim(row); sp.addView(row)
            }
        }
        val c = card(); content.addView(c)
        c.addView(tv("导入公开歌单", 17f, true))
        c.addView(tv("网易云 / QQ / Spotify 公开链接，不用登录。点一首直接生成。", 13f, a = 150))
        val (etWrap, et) = clearableInput("歌单链接", playlistLink) { playlistLink = "" }; c.addView(etWrap)
        c.addView(btn("导入歌单", true) {
            playlistLink = et.text.toString().trim(); status("导入歌单中…")
            thread {
                try {
                    val (name, tracks) = fetchPlaylist(playlistLink)
                    // cover thumbs for Spotify-style rows (small, cached)
                    for (tr in tracks.take(60)) {
                        if (tr.coverUrl.isNotEmpty() && !playlistThumbs.containsKey(tr.coverUrl))
                            loadBitmap(tr.coverUrl)?.let { playlistThumbs[tr.coverUrl] = it }
                    }
                    runOnUiThread {
                        playlistName = name; playlistTracks = tracks
                        status("已导入 $name · ${tracks.size} 首，点一首生成"); buildUi()
                    }
                } catch (e: Exception) {
                    runOnUiThread { Haptics.error(this@MainActivity); status("导入失败：${e.message}") }
                }
            }
        })
        if (playlistTracks.isNotEmpty()) {
            // Spotify-style header: big cover + title + count
            val head = card(); content.addView(head)
            val headRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            val headCover = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply { rightMargin = dp(16) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = inset(16)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) =
                        o.setRoundRect(0, 0, v.width, v.height, dp(16).toFloat())
                }
                clipToOutline = true
                playlistTracks.firstOrNull()?.coverUrl?.let { playlistThumbs[it]?.let { b -> setImageBitmap(b) } }
            }
            headRow.addView(headCover)
            val headCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            headCol.addView(tv(playlistName, 22f, true))
            headCol.addView(tv("${playlistTracks.size} 首 · 点一首直接生成", 13f, a = 150))
            headRow.addView(headCol); head.addView(headRow)
            val list = card(); content.addView(list)
            playlistTracks.forEachIndexed { i, tr ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48); setPadding(dp(2), dp(4), dp(2), dp(4))
                }
                row.addView(ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(12) }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = inset(12)
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: Outline) =
                            o.setRoundRect(0, 0, v.width, v.height, dp(12).toFloat())
                    }
                    clipToOutline = true
                    playlistThumbs[tr.coverUrl]?.let { setImageBitmap(it) }
                })
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                col.addView(tv(tr.title, 15.5f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                if (tr.artist.isNotEmpty()) col.addView(tv(tr.artist, 12.5f, a = 145).apply {
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                })
                row.addView(col)
                if (tr.duration > 0) row.addView(tv(fmtTime(tr.duration), 12.5f, a = 140).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) }
                })
                row.setOnClickListener {
                    haptic(); status("生成中：${tr.title}")
                    thread {
                        try {
                            val s = fetchSong("${tr.title} ${tr.artist}".trim())
                            runOnUiThread {
                                song = s; style = style.copy(footageImages = emptyList(), footageCredits = emptyList()); tab = 0
                                playTime = max(0.0, (s.cues.firstOrNull()?.t ?: 0.0) - 2.0)
                                previewPlaying = previewAutoplay; previewLastMs = SystemClock.elapsedRealtime()
                                collapsed.addAll(listOf("s2","s3","s4")); collapsed.remove("s1") // after generate, 歌曲 stays open; transSource = transCoverage(s)
                                status("已生成：${s.title} - ${s.artist}，歌词 ${s.cues.size} 行")
                                buildUi(animate = true, preserveScroll = false)
                            }
                        } catch (e: Exception) {
                            runOnUiThread { Haptics.error(this@MainActivity); status("生成失败：${e.message}") }
                        }
                    }
                }
                pressAnim(row); list.addView(row)
                if (i < playlistTracks.size - 1) list.addView(hairline().apply {
                    (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0; bottomMargin = 0; leftMargin = dp(64) }
                })
            }
        }
    }

    private fun tabCover() {
        section(content, "cover", "封面与标题", "版式 ${style.coverLayout % 3 + 1}") { c ->
            val coverIv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(-1, dp(240)); scaleType = ImageView.ScaleType.FIT_CENTER
                background = glass(cardC, uiRadius, if (dark) 235 else 242)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) =
                        o.setRoundRect(0, 0, v.width, v.height, dp(28).toFloat())
                }
                clipToOutline = true
            }
            if (song.title.isNotEmpty()) coverIv.setImageBitmap(drawCover(song, 1280, 800, style))
            else c.addView(tv("还没有歌曲，先在生成页生成，再回来做封面。", 13.5f, a = 150))
            val titlesTv = tv(coverTitles.ifEmpty { "点生成封面 + 标题" }, 14f)
            c.addView(coverIv)
            c.addView(btn("▧  生成封面 + 标题", true) {
                coverIv.setImageBitmap(drawCover(song, 1280, 800, style))
                coverTitles = defaultTitles(); titlesTv.text = coverTitles
                status("封面与标题已生成（封面只含歌词/翻译/歌名/歌手）")
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(smallBtn("换一批") {
                coverBatch++; style = style.copy(coverLayout = coverBatch % 3)
                coverIv.setImageBitmap(drawCover(song, 1280, 800, style))
                coverTitles = defaultTitles(); titlesTv.text = coverTitles; buildUi()
            })
            row.addView(smallBtn("复制标题") { copyText(coverTitles.lineSequence().firstOrNull() ?: ""); status("标题已复制") })
            row.addView(smallBtn("复制标题+简介") { copyText(coverTitles); status("已复制") })
            c.addView(row)
            c.addView(titlesTv)
            c.addView(hairline())
            c.addView(btn("AI 生成文案 + 背景") {
                status("AI 生成中…")
                thread {
                    try {
                        val copy = pollinationsCopy(song, aiConfig())
                        val bgBmp = pollinationsBg(song)
                        runOnUiThread {
                            coverTitles = copy; titlesTv.text = copy
                            if (bgBmp != null) style = style.copy(aiBg = bgBmp)
                            coverIv.setImageBitmap(drawCover(song, 1280, 800, style))
                            status(if (bgBmp != null) "AI 文案与液态玻璃背景已生成" else "AI 文案已生成，背景失败保留专辑融化")
                            buildUi()
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            coverTitles = defaultTitles(); titlesTv.text = coverTitles
                            status("AI 失败，已用模板文案：${e.message}")
                        }
                    }
                }
            })
            c.addView(btn("只换 AI 背景") {
                status("AI 背景生成中…")
                thread {
                    val bgBmp = pollinationsBg(song)
                    runOnUiThread {
                        if (bgBmp != null) { style = style.copy(aiBg = bgBmp); status("AI 背景已换") }
                        else status("AI 背景失败，保留专辑融化背景")
                        buildUi()
                    }
                }
            })
            if (style.aiBg != null) c.addView(smallBtn("恢复专辑融化背景") {
                style = style.copy(aiBg = null); buildUi()
            })
            c.addView(btn("保存横屏封面 1280×800") { saveCover(drawCover(song, 1280, 800, style), "${song.title}-cover-1280x800.png") })
            c.addView(btn("保存竖屏封面 1080×1440") { saveCover(drawCover(song, 1080, 1440, style.copy(vertical = true)), "${song.title}-cover-1080x1440.png") })
            c.addView(btn("保存竖屏封面 1080×1920") { saveCover(drawCover(song, 1080, 1920, style.copy(vertical = true)), "${song.title}-cover-1080x1920.png") })
        }
    }
    private fun copyText(s: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("hANDs-dB", s))
    }
    private fun saveCover(b: Bitmap, name: String) {
        thread {
            val f = File(cacheDir, "cover.png")
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            saveToDownloads(f, name, "image/png")
            runOnUiThread { haptic(HapticFeedbackConstants.LONG_PRESS); status("封面已保存到下载") }
        }
    }
    private fun saveText(text: String, name: String) {
        thread {
            val f = File(cacheDir, name)
            f.writeText(text)
            saveToDownloads(f, name, "text/plain")
            status("$name 已保存到下载")
        }
    }

    private fun colorPickerRow(c: LinearLayout, label: String, current: Int?, onPick: (Int?) -> Unit) {
        c.addView(fieldLabel(label))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val colors = listOf(Color.rgb(255,45,120), Color.rgb(0,122,255), Color.rgb(52,199,89),
            Color.rgb(255,149,0), Color.rgb(175,82,222), Color.rgb(0,170,85), Color.BLACK, Color.WHITE)
        for (col in colors) {
            row.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(9); topMargin = dp(8); bottomMargin = dp(4) }
                background = GlassDrawable(col, dp(21).toFloat(),
                    if (current == col) accent else alpha(textC, 55), 0)
                pressAnim(this)
                setOnClickListener { haptic(); onPick(col); buildUi() }
            })
        }
        c.addView(row)
        val hexEt = input("#RRGGBB 自定义")
        c.addView(hexEt)
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r.addView(smallBtn("应用颜色") {
            try { onPick(Color.parseColor(hexEt.text.toString().trim())); buildUi() }
            catch (e: Exception) { status("颜色格式不对，用 #RRGGBB") }
        })
        r.addView(smallBtn("恢复默认") { onPick(null); buildUi() })
        c.addView(r)
    }

    private fun settingsRow(parent: LinearLayout, icon: String, label: String, value: String, page: String, last: Boolean = false) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(58); setPadding(dp(2), dp(6), dp(2), dp(6))
        }
        row.addView(tv(icon, 17f).apply {
            gravity = Gravity.CENTER; setTextColor(alpha(textC, 210))
            background = inset(19)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(14) }
        })
        row.addView(tv(label, 16f).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        if (value.isNotEmpty()) row.addView(tv(value, 14f, a = 140).apply {
            maxLines = 1; layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
        })
        row.addView(tv("›", 22f, a = 120))
        row.setOnClickListener { haptic(); settingsPage = page; buildUi(animate = true, preserveScroll = false) }
        pressAnim(row); parent.addView(row)
        if (!last) parent.addView(hairline().apply {
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0; bottomMargin = 0; leftMargin = dp(54) }
        })
    }
    private fun subHeader(title: String) {
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
        }
        head.addView(tv("‹", 24f, true).apply {
            gravity = Gravity.CENTER; background = glass(cardC, 22, 255)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(14) }
            setOnClickListener { haptic(); settingsPage = null; buildUi(animate = true, preserveScroll = false) }
        })
        head.addView(tv(title, 24f, true))
        content.addView(head)
    }
    private fun tabSettings() {
        val page = settingsPage
        if (page == null) {
            val g1 = card(); content.addView(g1)
            settingsRow(g1, "◐", "外观", listOf("跟随系统", "深色", "浅色")[appearanceMode.coerceIn(0,2)], "appearance")
            settingsRow(g1, "⤓", "导出规格", "${resLabel()} ${fps}fps · ${videoBitrateLabel()}", "export", last = true)
            val g2 = card(); content.addView(g2)
            settingsRow(g2, "◉", "震动与预览", if (hapticsOn) "震动开" else "震动关", "haptics")
            settingsRow(g2, "▤", "草稿", if (song.title.isEmpty()) "无" else song.title, "draft")
            settingsRow(g2, "✦", "AI 接口", if (aiConfig().valid) aiModel else "免费接口", "ai")
            settingsRow(g2, "ⓘ", "关于", "0.1.2", "about", last = true)
            return
        }
        when (page) {
            "appearance" -> {
                subHeader("外观")
                val c = card(); content.addView(c)
                c.addView(fieldLabel("外观模式"))
                segmented(c, listOf("跟随系统", "深色", "浅色"), appearanceMode) {
                    appearanceMode = it; saveSettings()
                    content.post { buildUi() }
                }
                c.addView(tv("深色为纯黑底。界面只有黑、白、灰和一个强调色。", 12.5f, a = 145))
                slider(c, "圆角", uiRadius.toFloat(), 12f, 36f, { "%.0f".format(it) }) { uiRadius = it.toInt() }
                slider(c, "界面字号", uiFontScale, 0.85f, 1.2f, { "%.0f%%".format(it * 100) }) { uiFontScale = it }
            }
            "export" -> {
                subHeader("导出规格")
                val c = card(); content.addView(c)
                c.addView(fieldLabel("画幅"))
                segmented(c, listOf("16:9", "抖音 9:16", "1:1"), style.aspect) {
                    style = style.copy(aspect = it, vertical = it == 1)
                }
                c.addView(fieldLabel("分辨率"))
                segmented(c, listOf("720p", "1080p", "2K", "4K"), listOf(720,1080,1440,2160).indexOf(res).coerceAtLeast(0)) {
                    res = listOf(720,1080,1440,2160)[it]
                }
                c.addView(fieldLabel("帧率"))
                segmented(c, listOf("30fps", "60fps"), if (fps == 60) 1 else 0) { fps = if (it == 1) 60 else 30 }
                c.addView(fieldLabel("视频码率"))
                segmented(c, listOf("流畅", "主流", "高码率", "极致"), videoBitrateTier) { videoBitrateTier = it }
                c.addView(fieldLabel("音频码率"))
                segmented(c, listOf("192k", "256k", "320k"), listOf(192,256,320).indexOf(audioBitrateKbps).coerceAtLeast(0)) {
                    audioBitrateKbps = listOf(192,256,320)[it]
                }
                switchRow(c, "音量标准化", normalize) { normalize = it }
                switchRow(c, "片头片尾淡入淡出", fade) { fade = it }
            }
            "haptics" -> {
                subHeader("震动与预览")
                val c = card(); content.addView(c)
                switchRow(c, "震动反馈", hapticsOn) { hapticsOn = it; Haptics.enabled = it }
                slider(c, "震动强度", hapticIntensity, 0.2f, 1.5f, { "%.0f%%".format(it * 100) }) {
                    hapticIntensity = it; Haptics.intensity = it
                }
                c.addView(smallBtn("试震动") { Haptics.success(this) })
                c.addView(hairline())
                switchRow(c, "生成后自动预览", previewAutoplay) { previewAutoplay = it }
                switchRow(c, "预览置顶", previewSticky) { previewSticky = it }
                switchRow(c, "折叠互斥（开一栏关其他）", accordionExclusive) { accordionExclusive = it; saveSettings() }
            }
            "ai" -> {
                subHeader("AI 接口")
                val c = card(); content.addView(c)
                c.addView(tv("自定义 OpenAI 兼容接口，只用于歌词分析（实景素材关键词）和标题文案，" +
                    "绝不生成图片；AI MV 素材永远是真实图片/视频。留空则用免费接口。" +
                    "Key 用 AndroidKeyStore AES-GCM 加密存在本机，只发给你填的地址。", 12.5f, a = 150))
                c.addView(fieldLabel("Base URL"))
                val baseEt = input("https://api.openai.com/v1", aiBaseUrl); c.addView(baseEt)
                c.addView(fieldLabel("模型"))
                val modelEt = input("gpt-4o-mini", aiModel); c.addView(modelEt)
                c.addView(fieldLabel("API Key"))
                val keyEt = input(if (getSecret("ai_api_key").isNotEmpty()) "已保存（输入新 Key 可替换）" else "sk-…", "")
                keyEt.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                c.addView(keyEt)
                fun saveAi() {
                    aiBaseUrl = baseEt.text.toString().trim()
                    aiModel = modelEt.text.toString().trim()
                    val k = keyEt.text.toString().trim()
                    if (k.isNotEmpty()) putSecret("ai_api_key", k)
                    saveSettings()
                }
                c.addView(btn("保存 AI 接口", true) {
                    saveAi(); status(if (aiConfig().valid) "AI 接口已保存：$aiModel" else "已保存（信息不全，仍用免费接口）")
                })
                val aiRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                aiRow.addView(smallBtn("测试连接") {
                    saveAi()
                    if (!aiConfig().valid) status("先填 Base URL、模型和 Key")
                    else {
                        status("AI 接口测试中…")
                        thread {
                            val r = try { aiChat(aiConfig(), "Reply with exactly: ok") }
                                catch (e: Exception) { "失败：${e.message}" }
                            runOnUiThread { status("AI 接口测试：${r ?: "无回复"}") }
                        }
                    }
                })
                aiRow.addView(smallBtn("清除 Key") {
                    putSecret("ai_api_key", ""); keyEt.setText(""); status("AI Key 已清除，回到免费接口")
                })
                c.addView(aiRow)
            }
            "draft" -> {
                subHeader("草稿")
                val c = card(); content.addView(c)
                c.addView(btn("保存草稿文件", true) {
                    saveText(draftToJson(song, style, res, fps, offset, pal.name), "hands-db-draft.json")
                })
                c.addView(btn("导入草稿文件") {
                    startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { type = "*/*" }, 4)
                })
                c.addView(btn("清除草稿 / 恢复默认") {
                    song = Song(); style = Style(); res = 1440; fps = 60; videoBitrateTier = 1; audioBitrateKbps = 320; offset = 0f
                    coverTitles = ""; transSource = "—"; buildUi()
                    status("已恢复默认：2K60 大封面 翻译+频谱 水印 @hANDs_dB")
                })
                c.addView(tv("草稿含歌曲、歌词、对齐、版式、水印、调色盘；不含音频文件。设置会自动保存。", 12f, a = 150))
            }
            else -> {
                subHeader("关于")
                val c = card(); content.addView(c)
                c.addView(tv("hANDs#dB", 20f, true))
                c.addView(tv("版本 0.1.2\nKotlin 原生，Whisper 本地对齐：tiny 内置，base/small 首次下载后离线。\n强制对齐 + 逐词时间戳，歌词语言自动识别。\n音频本地上传，不提供在线下载。\n默认纯黑底 · 2K 60fps · 大封面 · 翻译+频谱 · 水印 @hANDs_dB", 13.5f, a = 170))
            }
        }
    }

    /** Robust audio filename: some providers (WeChat/QQ/MediaStore) return
     *  empty DISPLAY_NAME — fall back to path segment, MIME extension, song. */
    private fun audioDisplayName(uri: Uri): String {
        fun clean(n: String?) = n?.trim()?.substringAfterLast('/')?.substringAfterLast(':')
            ?.let { try { java.net.URLDecoder.decode(it, "UTF-8") } catch (e: Exception) { it } }
            ?.trim().orEmpty()
        val fromProvider = try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null)?.use { cur ->
                if (cur.moveToFirst() && cur.columnCount > 0) clean(cur.getString(0)) else ""
            } ?: ""
        } catch (e: Exception) { "" }
        if (fromProvider.isNotEmpty() && !fromProvider.all { it.isDigit() }) return fromProvider
        val seg = clean(uri.lastPathSegment)
        if (seg.isNotEmpty() && seg.contains('.') && !seg.all { it.isDigit() || it == '.' }) return seg
        val ext = android.webkit.MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(contentResolver.getType(uri) ?: "") ?: "mp3"
        val base = song.title.trim().ifEmpty { "音频文件" }
        return if (base.endsWith(".$ext", true)) base else "$base.$ext"
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (tab == 4 && settingsPage != null) { settingsPage = null; buildUi(animate = true, preserveScroll = false) }
        else super.onBackPressed()
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri: Uri = data?.data ?: return
        when (requestCode) {
            1 -> {
                audioName = audioDisplayName(uri)
                status("解码音频中…")
                thread {
                    val p = decodePcm(this, uri)
                    runOnUiThread {
                        pcm = p
                        if (p != null) {
                            envelope = p.envelope()
                            song = song.copy(duration = p.duration)
                            val wasPlaying = previewPlaying
                            player?.release()
                            player = MediaPlayer().apply {
                                setAudioAttributes(android.media.AudioAttributes.Builder()
                                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                                setDataSource(this@MainActivity, uri); setVolume(1f, 1f); prepare()
                                seekTo((playTime.coerceIn(0.0, p.duration) * 1000).toInt())
                                if (wasPlaying) start()
                            }
                            previewPlaying = false; collapsed.addAll(listOf("s1","s3","s4")); collapsed.remove("s2")
                            status("音频已载入 ${audioName} ${"%.0f".format(p.duration)}s，预览带声音，可在第 2 步对齐")
                            buildUi()
                        } else status("音频解码失败")
                    }
                }
            }
            5 -> thread {
                try {
                    val bmp = contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it)
                    }
                    runOnUiThread {
                        if (bmp != null) { song.cover = bmp; status("封面已更换"); updatePreview() }
                        else status("封面读取失败")
                    }
                } catch (e: Exception) { runOnUiThread { status("封面读取失败") } }
            }
            2, 3, 4 -> thread {
                try {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                    runOnUiThread {
                        when (requestCode) {
                            2 -> {
                                song.cues = importLyrics(text, pcm?.duration ?: song.duration)
                                transSource = "导入歌词 · " + transCoverage(song)
                                status("歌词已导入 ${song.cues.size} 行")
                            }
                            3 -> {
                                val imp = importLyrics(text, pcm?.duration ?: song.duration)
                                val n = mergeTranslation(song.cues, imp)
                                transSource = "导入翻译 · " + transCoverage(song)
                                status("翻译已合并 $n 行 · ${transCoverage(song)}")
                            }
                            else -> thread {
                                try {
                                    val d = draftFromJson(text)
                                    runOnUiThread {
                                        song = d.song; style = d.style; res = d.res; fps = d.fps; offset = d.offset
                                        palettes.firstOrNull { it.name == d.palette }?.let { pal = it }
                                        transSource = transCoverage(song)
                                        status("草稿已导入：${song.title}"); buildUi()
                                    }
                                } catch (e: Exception) { status("草稿导入失败：${e.message}") }
                            }
                        }
                        if (requestCode != 4) buildUi()
                    }
                } catch (e: Exception) { status("导入失败：${e.message}") }
            }
        }
    }

    private fun saveToDownloads(file: File, name: String, mime: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        return uri
    }
}
