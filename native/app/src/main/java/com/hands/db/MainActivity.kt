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
    Palette("黑白灰", Color.BLACK, Color.rgb(28,28,30), Color.rgb(245,245,247), Color.WHITE, true),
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
    private val bg get() = if (effectiveDark) Color.BLACK else Color.rgb(242, 242, 247) // flat: pure black / iOS gray
    private val cardC get() = if (effectiveDark) Color.rgb(28, 28, 30) else Color.WHITE // flat solid card
    // Color schemes: flat pure-black/white base never changes, only the
    // single accent follows the scheme (buttons, sliders, nav, handles).
    private val schemes get() = ColorLib.schemes + HotUpdate.current.schemes
    private var schemeIdx = 0
    private val accent get() = schemes[schemeIdx.coerceIn(0, schemes.lastIndex)]
        .let { if (effectiveDark) it.darkAccent else it.lightAccent }
    private val buttonC get() = accent
    private val textC get() = if (effectiveDark) Color.WHITE else Color.BLACK
    private fun luminance(c: Int) = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255
    private fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    private val dark get() = effectiveDark
    // Flat surfaces: solid fill, large radius, no border, no highlight, no shadow.
    private fun glass(fill: Int, radius: Int, fillAlpha: Int = 255) = GlassDrawable(
        alpha(fill, fillAlpha), dp(radius).toFloat(),
        Color.TRANSPARENT, Color.TRANSPARENT) // flat: no border
    private fun inset(radius: Int = 20) = GlassDrawable(
        if (dark) Color.rgb(44, 44, 48) else Color.rgb(233, 233, 238),
        dp(radius).toFloat(), Color.TRANSPARENT, Color.TRANSPARENT)
    private fun input(hintText: String, initial: String = "") = EditText(this).apply {
        hint = hintText; setText(initial); setTextColor(textC); textSize = 16f
        setHintTextColor(alpha(textC, 150)); background = inset(20)
        setPadding(dp(20), dp(16), dp(20), dp(16)); minHeight = dp(56)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        setOnFocusChangeListener { _, has ->
            background = if (has) GlassDrawable(
                if (dark) Color.rgb(44, 44, 48) else Color.WHITE,
                dp(20).toFloat(), accent, Color.TRANSPARENT) else inset(20)
            if (has) Haptics.tick(this@MainActivity, 0.3f)
        }
    }
    private fun fieldLabel(t: String) = tv(t.uppercase(), 13f, true, 185).apply {
        letterSpacing = 0.12f
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14); bottomMargin = dp(2) }
    }

    private fun resLabel() = listOf("720p","1080p","2K","4K")[listOf(720,1080,1440,2160).indexOf(res).coerceAtLeast(0)]
    private fun videoBitrateLabel() = listOf("流畅","主流","高码率","极致")[videoBitrateTier.coerceIn(0,3)]
    private fun estVideoMbps(): Double {
        val (w,h) = when (style.aspect) { 1, 3 -> res to (res*16/9); 2 -> (res*2/3) to (res*2/3); else -> (res*16/9) to res }
        val mainstream = (w.toDouble()*h*fps*0.12).coerceIn(2_800_000.0, 60_000_000.0)
        return mainstream * listOf(0.6,1.0,1.6,2.5)[videoBitrateTier.coerceIn(0,3)] / 1_000_000.0
    }
    /** Effective export audio kbps for size estimates (mirrors Export.kt). */
    private fun estAudioKbps(): Int {
        if (audioBitrateKbps in 1..319) return audioBitrateKbps
        val cap = if ((pcm?.channels ?: 2) < 2) 320 else 512
        return maxOf(320, minOf((pcm?.sourceBitrate ?: 0) / 1000, cap)).coerceAtMost(cap)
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
                val show = !c.isNullOrEmpty()
                if (show && clear.visibility != View.VISIBLE) {
                    clear.visibility = View.VISIBLE
                    clear.scaleX = 0.5f; clear.scaleY = 0.5f; clear.alpha = 0f
                    clear.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(240)
                        .setInterpolator(OvershootInterpolator(1.8f)).start()
                } else if (!show && clear.visibility == View.VISIBLE) {
                    clear.animate().scaleX(0.5f).scaleY(0.5f).alpha(0f).setDuration(160)
                        .setInterpolator(DecelerateInterpolator(1.6f))
                        .withEndAction { clear.visibility = View.GONE }.start()
                }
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
    // Same-name singer entry + meta fields, kept as refs so switching singer
    // updates in place (no page rebuild, no flicker).
    private var sameNameEntryValue: TextView? = null
    private var songTitleEt: EditText? = null
    private var songArtistEt: EditText? = null
    private var songAlbumEt: EditText? = null
    private var pcm: Pcm? = null
    private var audioName: String = ""
    private var loadedAudioPath: String = "" // 当前播放器挂的音频文件，重启/换歌时据此去重与自愈
    private var loadedAudioUri: Uri? = null // 上传音频的 Uri（导出 AAC 直通要用源文件）
    private var style = Style()
    private var res = 1440; private var fps = 60
    private var videoBitrateTier = 1 // 0 流畅 1 主流(默认) 2 高码率 3 极致
    private var audioBitrateKbps = 320 // AAC tiers 192/256/320/0=源音质（320起、源更高跟到512), default 320
    private var accordionExclusive = false // default off: features are never hidden behind folds
    private var normalize = true; private var fade = true
    // 批次A整合: 真实频段特征表 (预览/导出同表) + 母带响度档。
    @Volatile private var audioFeatures: AudioFeatures? = null
    private var loudnessTier = LoudnessTier.STREAMING
    private fun onPcmLoaded(p: Pcm) {
        audioFeatures = null
        p.featuresAsync { f -> if (pcm === p) audioFeatures = f }
    }
    private fun setLoudnessTier(t: LoudnessTier) {
        loudnessTier = t; normalize = t != LoudnessTier.OFF; saveSettings()
    }
    private var fadeInSec = 1f; private var fadeOutSec = 1.5f
    // Trim （剪切）: keep [trimStartSec, trimEndSec) of the source; trimEndSec<=0 = to end.
    // Preview/export/subtitles all follow the kept range; cut lyrics disappear.
    private var trimStartSec = 0f; private var trimEndSec = 0f
    private var trimSummaryTv: TextView? = null
    private var trimTimeline: TrimTimelineView? = null
    private var cachedTrimSong: Song? = null; private var cachedTrimKey = ""
    private fun trimRangeNow(): TrimRange =
        trimRange(previewDuration(), trimStartSec.toDouble(), trimEndSec.toDouble())
    private fun isTrimmed(): Boolean {
        val r = trimRangeNow(); val full = previewDuration()
        return full > 0 && (r.start > 0.05 || r.end < full - 0.05)
    }
    private fun trimmedSongNow(): Song {
        val r = trimRangeNow(); val full = previewDuration()
        val key = "${song.title}|${song.cues.size}|${song.cues.firstOrNull()?.t}|" +
            "${song.cues.lastOrNull()?.t}|${song.cues.sumOf { it.t + it.en.length }}|" +
            "$full|${r.start}|${r.end}|$offset|${song.cover?.hashCode()}"
        if (cachedTrimSong == null || key != cachedTrimKey) {
            cachedTrimSong = trimmedSong(song, r, full, offset.toDouble())
            cachedTrimKey = key
        }
        return cachedTrimSong!!
    }
    private fun trimSummaryText(): String {
        val full = previewDuration(); val r = trimRangeNow()
        if (full <= 0) return "生成歌曲后可剪切：只保留选中的一段，歌词和时长自动跟随。"
        val kept = trimmedSongNow().cues.size
        return if (!isTrimmed()) "全曲 ${fmtTime(full)} · 歌词 ${song.cues.size} 句"
        else "保留 ${fmtTime(r.start)}–${fmtTime(r.end)} · 共 ${fmtTime(r.duration)}" +
            " · 歌词 $kept/${song.cues.size} 句（剪掉 ${song.cues.size - kept} 句）"
    }
    private fun refreshTrimSummary() {
        trimSummaryTv?.text = trimSummaryText()
        trimTimeline?.let { tl ->
            val r = trimRangeNow()
            tl.duration = previewDuration(); tl.startSec = r.start; tl.endSec = r.end
            tl.playT = playTime; tl.env = envelope
            tl.cueTimes = song.cues.map { it.t + offset }
            tl.accent = accent
            tl.fg = textC; tl.dark = dark; tl.invalidate()
        }
    }
    /** Apply a new trim range in place (no rebuild): clamp, keep >=1s when possible,
     *  pull the playhead inside the kept range and seek the player there. */
    private fun applyTrim(startSec: Double, endSec: Double) {
        val full = previewDuration()
        if (full > 0) {
            val r = trimRange(full, startSec, endSec)
            trimStartSec = r.start.toFloat()
            trimEndSec = if (r.end >= full - 0.05) 0f else r.end.toFloat()
            playTime = playTime.coerceIn(r.start, maxOf(r.start, r.end - 0.05))
            player?.seekTo((playTime * 1000).toInt())
        } else { trimStartSec = startSec.toFloat(); trimEndSec = endSec.toFloat() }
        cachedTrimSong = null
        refreshTrimSummary(); refreshPlayUi(); updatePreview(); saveSettings()
    }
    private fun resetTrim() { trimStartSec = 0f; trimEndSec = 0f; cachedTrimSong = null; saveSettings() }
    private var offset = 0f
    private var whisperTier = 1 // 0 快速 tiny(内置) 1 准确 base(默认) 2 最准 small
    private var player: MediaPlayer? = null
    private var playTime = 0.0
    // Intro = independent segment before the song: while introActive the
    // intro clock runs, player stays paused at trim start, song time frozen.
    private var introActive = false
    private var introElapsed = 0.0
    private fun introDurPreview(): Double = introDurationSec(trimmedSongNow(), effectiveStyle())
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var statusTv: TextView
    private var preview: ImageView? = null
    private var previewWrap: FrameLayout? = null
    // MeloX-style preview expand: root ref + fullscreen overlay state.
    private var rootRef: FrameLayout? = null
    private var previewOverlayFull: FrameLayout? = null
    private var previewFullImg: ImageView? = null
    private var previewExpandP = 0f // 0 = pinned, 1 = fullscreen
    private var glassMenu: FrameLayout? = null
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
    private var prevTab = 0
    // Five tabs: 生成/歌单/封面/社区/我的设置 (slim2 layout, flat style).
    // Export lives in a bottom sheet opened from the thumb-zone button on
    // the 生成 tab; it is no longer a section in the page.
    private var exportSheet: Dialog? = null
    // Real system-bar insets (edge-to-edge). Defaults are overwritten by the
    // first insets dispatch; status-bar fallback avoids a first-frame jump.
    private var insetTopPx = -1
    private var insetBottomPx = 0
    private fun statusBarFallbackPx(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }
    private fun goPage(i: Int) {
        prevTab = tab; tab = i; if (i != 4) settingsPage = null
        buildUi(animate = true, preserveScroll = false)
    }
    // Community （社区）: local-first frontend, see Community.kt. Section/sort
    // state lives here so switching sub-tabs never rebuilds the whole page.
    private val comm by lazy { CommunityStore(this) }
    private var commSection = -1 // 0广场 1聊天室 2作品 3讨论 4周榜 5编辑器；只显示聊天室/讨论，其余隐藏（代码保留）；-1 = restore
    private var commChatDraft = ""
    // In-place community refresh state: chat box is a fixed-height inner
    // scroll area; sync only appends new bubbles / swaps body children
    // without entrance animation or scroll jumps. No full-screen refresh.
    private var commChatMsgBox: LinearLayout? = null
    private var commChatScroll: ScrollView? = null
    private val commChatShown = mutableListOf<ChatMessage>()
    private var commPaintChips: ((Boolean) -> Unit)? = null
    private var commFillAccount: (() -> Unit)? = null
    private var aiBgMode = 0; private var aiBgTier = 0; private var aiBgCancelled = false; private var coverStyleIdx = 0; private var aiVision = true; private var aiQc = true; private var aiWriteShader = false; private var aiSummary = ""
    private var layoutSubTab = 0 // 3·版式 二级分栏: 0版式 1背景
    private var bgSubTab = 0 // 背景二级内切换: 0效果素材 1AI背景 2取色与参数
    private var bgCatTab = "推荐" // 效果素材分类二级栏: 推荐/精品/复古/场景/氛围/频谱/高级感/纹理/封面处理
    private var commDice: IntArray? = null // template, spectrum, font, aspect
    private val commSyncRunnable = object : Runnable {
        override fun run() {
            if (tab != 3) return
            thread {
                // No change on the server -> touch nothing at all.
                if (comm.syncFromServer() && comm.lastSyncChanged) runOnUiThread {
                    if (tab == 3) refreshCommInPlace()
                }
            }
            handler.postDelayed(this, 12_000)
        }
    }
    private var commPlazaSort = 0 // 0热门 1最新
    private var commBody: LinearLayout? = null
    private val commExpanded = mutableSetOf<String>()
    private var envelope: FloatArray? = null
    private var collapsed = mutableSetOf("s2", "s3") // 歌曲/搜索下载默认展开，版式/对齐折叠
    private var tapMode = false; private var tapIdx = 0
    // 批次B: 逐字打点会话 / 最响10秒预览令牌 / 批量导出取消开关
    private var tapSession: TapSyncSession? = null
    private var loudPreviewToken = 0
    private var batchCancelled: java.util.concurrent.atomic.AtomicBoolean? = null
    private var coverTitles = ""; private var coverBatch = 0
    private var playlistName = ""; private var playlistTracks: List<PlaylistTrack> = emptyList(); private var playlistLink = ""
    private val playlistThumbs = HashMap<String, Bitmap>()
    private var spotifyClientId = ""
    private var aiProviderId = "free"; private var aiBaseUrl = ""; private var aiModel = "" // AI provider (keys encrypted per provider)
    private var spotifyPlaylists: List<Triple<String, String, String>> = emptyList() // id,name,cover
    private var transSource = "—"
    private var linkText = ""
    private var introEntryView: View? = null
    private var commAccountExpanded = false
    private var gestureHintTv: TextView? = null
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
    // Bottom nav: never auto-hides and never moves with the IME.
    private var navWrapRef: FrameLayout? = null
    private var exportFabRef: Button? = null
    private var navHidden = false
    // 底栏隐藏后不自动恢复（无定时器）：只有用户点按一下才恢复，
    // 见 dispatchTouchEvent。动画从当前值续播、无过冲，防跳。
    private fun uxPrefs() = getSharedPreferences("ux_hints", MODE_PRIVATE)
    private fun uxSeen(key: String) = uxPrefs().getBoolean(key, false)
    private fun uxMarkSeen(key: String) { uxPrefs().edit().putBoolean(key, true).apply() }
    private var navHintTv: TextView? = null
    private fun setNavHidden(hidden: Boolean) {
        if (navHidden == hidden) return
        navHidden = hidden
        // 底栏照旧滑动隐藏、点按恢复；导出按钮不消失，收缩为小药丸常驻。
        navWrapRef?.let { v ->
            v.animate().cancel()
            if (!hidden) v.visibility = View.VISIBLE
            v.animate().translationY(if (hidden) dp(110).toFloat() else 0f)
                .alpha(if (hidden) 0f else 1f)
                .setDuration(if (hidden) 300 else 420)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .withEndAction { if (navHidden) v.visibility = View.INVISIBLE }
                .start()
        }
        exportFabRef?.let { fab ->
            fab.visibility = View.VISIBLE
            fab.pivotX = fab.width.toFloat(); fab.pivotY = fab.height.toFloat()
            fab.animate().cancel()
            fab.animate().scaleX(if (hidden) 0.78f else 1f).scaleY(if (hidden) 0.78f else 1f)
                .alpha(1f).translationY(0f)
                .setDuration(320).setInterpolator(DecelerateInterpolator(1.6f)).start()
        }
        if (hidden && !uxSeen("nav_hide_hint")) {
            uxMarkSeen("nav_hide_hint")
            val root = rootRef ?: return
            navHintTv?.let { root.removeView(it) }
            val hint = tv("点按屏幕恢复导航", 13f, true).apply {
                gravity = Gravity.CENTER
                background = glass(if (dark) Color.rgb(44, 44, 48) else Color.WHITE, 20, 235)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                layoutParams = FrameLayout.LayoutParams(-2, -2,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                    .apply { bottomMargin = dp(28) + insetBottomPx }
                alpha = 0f; translationY = dp(12).toFloat()
            }
            navHintTv = hint; root.addView(hint)
            hint.animate().alpha(1f).translationY(0f).setDuration(320)
                .setInterpolator(OvershootInterpolator(0.7f)).start()
            hint.postDelayed({
                hint.animate().alpha(0f).translationY(dp(8).toFloat()).setDuration(300)
                    .withEndAction { root.removeView(hint); if (navHintTv === hint) navHintTv = null }
                    .start()
            }, 2800)
        }
    }
    // 关键状态胶囊：生成中/失败/已生成上浮预览下缘，status 小字保留作日志
    private var capsuleBox: LinearLayout? = null
    private var capsuleTv: TextView? = null
    private var capsuleRetryBtn: TextView? = null
    private var capsuleRetryAction: (() -> Unit)? = null
    private val capsuleHide = Runnable {
        capsuleBox?.animate()?.alpha(0f)?.translationY(dp(8).toFloat())?.setDuration(280)
            ?.withEndAction { capsuleBox?.visibility = View.GONE }?.start()
    }
    private fun showCapsule(text: String, retry: (() -> Unit)? = null, sticky: Boolean = false) {
        runOnUiThread {
            if (tab != 0) return@runOnUiThread
            val root = rootRef ?: return@runOnUiThread
            var box = capsuleBox
            if (box == null || box.parent !== root) {
                box = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = glass(if (dark) Color.rgb(44, 44, 48) else Color.WHITE, 22, 240)
                    setPadding(dp(18), dp(10), dp(10), dp(10))
                    layoutParams = FrameLayout.LayoutParams(-2, -2,
                        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                        .apply { bottomMargin = dp(168) + insetBottomPx }
                    elevation = dp(4).toFloat()
                }
                capsuleTv = tv("", 13.5f, true).apply { maxLines = 2 }
                capsuleRetryBtn = tv("重试", 13.5f, true).apply {
                    background = inset(16); setPadding(dp(14), dp(7), dp(14), dp(7))
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) }
                    setOnClickListener { haptic(); capsuleRetryAction?.invoke() }
                }
                box.addView(capsuleTv); box.addView(capsuleRetryBtn)
                capsuleBox = box; root.addView(box)
            }
            capsuleTv?.text = text
            capsuleRetryAction = retry
            capsuleRetryBtn?.visibility = if (retry != null) View.VISIBLE else View.GONE
            handler.removeCallbacks(capsuleHide)
            box.visibility = View.VISIBLE
            box.animate().cancel()
            box.alpha = 0f; box.translationY = dp(10).toFloat()
            box.animate().alpha(1f).translationY(0f).setDuration(320)
                .setInterpolator(OvershootInterpolator(0.7f)).start()
            if (!sticky) handler.postDelayed(capsuleHide, 3600)
        }
    }
    private fun attachNavAutoHide(sv: ScrollView) {
        sv.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            if (kotlin.math.abs(scrollY - oldScrollY) >= 2) setNavHidden(true)
        }
    }
    private var currentStickyTopPad = 0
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
        val r = trimRangeNow()
        timeTv?.text = if (introActive) "片头 ${fmtTime(introElapsed)} / ${fmtTime(introDurPreview())}"
            else "${fmtTime(maxOf(0.0, playTime - r.start))} / ${fmtTime(r.duration)}"
        previewWave?.let { it.playT = playTime; it.duration = previewDuration(); it.invalidate() }
        trimTimeline?.let { it.playT = playTime; it.invalidate() }
        if (!progressScrubbing) {
            previewProgress?.progress =
                if (r.duration > 0) ((playTime - r.start) / r.duration).toFloat().coerceIn(0f, 1f) else 0f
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
        HotUpdate.loadCached(this)
        loadSettings()
        handleSpotifyCallback(intent)
        buildUi(animate = false)
        showPopupAnnounces()
        // Hot update: small components apply in place, no reinstall.
        thread {
            val before = HotUpdate.current.hotVersion
            val msg = HotUpdate.check(this)
            val m = HotUpdate.current
            runOnUiThread {
                if (m.hotVersion > before) { status(msg); buildUi(preserveScroll = true) }
                if (m.apkVersionCode > HotUpdate.currentVersionCode(this) && m.apkUrl.isNotEmpty())
                    status("有新版 ${m.apkVersionName} 可更新：${m.apkNotes}（设置→关于→更新里下载）")
                else if (m.announcement.isNotEmpty() && m.hotVersion > before)
                    status(m.announcement)
                showPopupAnnounces()
            }
        }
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
            if (introActive && previewPlaying) {
                introElapsed += dt
                if (introElapsed >= introDurPreview()) {
                    // intro exited: only now does the song start
                    introActive = false; introElapsed = 0.0
                    val r = trimRangeNow(); playTime = r.start
                    if (p != null) {
                        val started = try {
                            p.seekTo((r.start * 1000).toInt()); p.start(); true
                        } catch (e: Exception) { false }
                        // Player drives the clock only if it actually
                        // started; otherwise keep the visual preview clock
                        // running instead of freezing on the first frame.
                        previewPlaying = !started
                    }
                }
                updatePreview(); refreshPlayUi()
            } else if (playerPlaying) {
                playTime = p!!.currentPosition / 1000.0
                val r = trimRangeNow()
                if (isTrimmed() && playTime >= r.end - 0.03) {
                    p.pause(); playTime = r.end; previewPlaying = false
                }
                updatePreview(); refreshPlayUi()
                if (++frameCount % 6 == 0) wave?.let { it.playT = playTime; it.invalidate() }
            } else if (previewPlaying) {
                val r = trimRangeNow()
                if (r.duration > 0) {
                    if (playTime < r.start) playTime = r.start
                    playTime += dt
                    if (playTime >= r.end) { playTime = r.end; previewPlaying = false }
                }
                updatePreview(); refreshPlayUi()
                if (++frameCount % 6 == 0) wave?.let { it.playT = playTime; it.invalidate() }
            }
            previewLastMs = SystemClock.elapsedRealtime()
            // Re-query at frame end: intro exit starts the player and
            // clears previewPlaying within this same frame, so the
            // playerPlaying snapshot from frame start is stale — using
            // it stopped the loop and froze the preview at song start
            // while audio kept playing.
            val nowPlaying = player?.let { try { it.isPlaying } catch (e: Exception) { false } } ?: false
            if (nowPlaying || previewPlaying) Choreographer.getInstance().postFrameCallback(this)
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
        orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(24), dp(24), dp(24)) // 8pt grid
        background = glass(cardC, uiRadius, if (dark) 238 else 248)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
    }
    private fun tv(s: String, size: Float = 16f, bold: Boolean = false, a: Int = 255) = TextView(this).apply {
        // Type scale: only 13 / 16 / 20 / 32. Secondary text floored for 4.5:1.
        val snapped = when { size <= 13.5f -> 13f; size <= 17f -> 16f; size <= 23f -> 20f; else -> 32f }
        text = s; textSize = snapped * uiFontScale
        setTextColor(alpha(textC, if (a >= 255) 255 else maxOf(a, 178)))
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif",
            if (bold) Typeface.BOLD else Typeface.NORMAL)
        letterSpacing = if (size >= 24) -0.02f else -0.005f
        setLineSpacing(0f, 1.32f) // generous leading, Airbnb-style
    }
    private fun hairline() = View(this).apply { // no divider lines: spacing only
        layoutParams = LinearLayout.LayoutParams(-1, dp(2)).apply { topMargin = dp(6); bottomMargin = dp(6) }
    }
    private fun pressAnim(v: View) {
        v.setOnTouchListener { view, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().cancel().also {
                    view.animate().scaleX(0.968f).scaleY(0.968f).alpha(0.92f)
                        .setDuration(120).setInterpolator(Flubber.pressIn).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    // Finger slid off: relax back, don't stay squashed.
                    if (ev.x < -dp(12) || ev.y < -dp(12) ||
                        ev.x > view.width + dp(12) || ev.y > view.height + dp(12))
                        view.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(260).setInterpolator(Flubber.smoother).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(380).setInterpolator(Flubber.spring).start()
            }
            false
        }
    }
    /**
     * MeloX-style list swipe actions: drag a row sideways to reveal the
     * action underneath; release past the commit distance fires it,
     * otherwise the row springs back. Vertical movement stays with the
     * scroll container; taps/long-press keep working. Existing actions
     * only — no new functionality.
     */
    private fun swipeWrap(row: View, rightLabel: String, leftLabel: String,
                          onSwipeRight: () -> Unit, onSwipeLeft: () -> Unit): FrameLayout {
        val wrap = FrameLayout(this).apply {
            layoutParams = row.layoutParams
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) =
                    o.setRoundRect(0, 0, v.width, v.height, dp(16).toFloat())
            }
            clipToOutline = true
        }
        row.layoutParams = FrameLayout.LayoutParams(-1, -2)
        val bgRight = tv(rightLabel, 13f, true).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTextColor(Color.WHITE); setPadding(dp(18), 0, 0, 0)
            setBackgroundColor(Color.rgb(30, 160, 90)); alpha = 0f
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        val bgLeft = tv(leftLabel, 13f, true).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setTextColor(Color.WHITE); setPadding(0, 0, dp(18), 0)
            setBackgroundColor(Color.rgb(90, 90, 200)); alpha = 0f
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        wrap.addView(bgRight); wrap.addView(bgLeft); wrap.addView(row)
        var downX = 0f; var downY = 0f; var swiping = false; var fired = false
        row.setOnTouchListener { view, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; swiping = false; fired = false
                    view.animate().cancel()
                    view.animate().scaleX(0.985f).scaleY(0.985f)
                        .setDuration(120).setInterpolator(Flubber.pressIn).start()
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX; val dy = ev.rawY - downY
                    if (!swiping && abs(dx) > dp(14) && abs(dx) > abs(dy) * 1.5f) {
                        swiping = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                        view.animate().cancel(); view.scaleX = 1f; view.scaleY = 1f
                    }
                    if (swiping) {
                        val resist = if (abs(dx) > dp(120)) dp(120) + (abs(dx) - dp(120)) * 0.35f else abs(dx)
                        view.translationX = if (dx >= 0) resist else -resist
                        bgRight.alpha = if (dx > 0) (dx / dp(88)).coerceIn(0f, 1f) else 0f
                        bgLeft.alpha = if (dx < 0) (-dx / dp(88)).coerceIn(0f, 1f) else 0f
                        true
                    } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    view.animate().scaleX(1f).scaleY(1f).setDuration(300)
                        .setInterpolator(Flubber.spring).start()
                    if (swiping) {
                        swiping = false
                        val tx = view.translationX
                        val commit = dp(TransitionSpec.SWIPE_COMMIT_DP).toFloat()
                        if (ev.actionMasked == MotionEvent.ACTION_UP && abs(tx) >= commit && !fired) {
                            fired = true; Haptics.selection(this)
                            if (tx > 0) onSwipeRight() else onSwipeLeft()
                        }
                        view.animate().translationX(0f)
                            .setDuration(TransitionSpec.SWIPE_BACK_MS)
                            .setInterpolator(Flubber.spring).start()
                        bgRight.animate().alpha(0f).setDuration(240).start()
                        bgLeft.animate().alpha(0f).setDuration(240).start()
                        true
                    } else false
                }
                else -> false
            }
        }
        return wrap
    }
    private fun btn(s: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 16f; minHeight = dp(56)
        background = if (primary) GlassDrawable(buttonC, dp(16).toFloat(),
            Color.TRANSPARENT, Color.TRANSPARENT) else inset(16)
        setTextColor(if (primary) (if (luminance(buttonC) > 0.45) Color.BLACK else Color.WHITE) else textC)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); letterSpacing = 0.01f
        stateListAnimator = null
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        pressAnim(this)
        setOnClickListener { haptic(); onClick() }
    }
    private fun smallBtn(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 14f; minHeight = dp(48); minWidth = dp(48) // 48dp touch target
        maxLines = 1; isSingleLine = true
        setPadding(dp(20), 0, dp(20), 0)
        background = inset(14)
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
                tile.background = if (on) glass(accent, 20)
                    else glass(if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242), 18, if (dark) 200 else 235)
                val fg = if (on) ColorLib.onColor(accent) else alpha(textC, 165)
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
        "热门" to listOf(Triple("▶", "播放器卡", 24), Triple("∞", "Canvas 循环", 25)),
        "原创" to listOf(
            Triple("波", "波形舞台", 27), Triple("星", "圆点星云", 28),
            Triple("镜", "镜像剧场", 29), Triple("极", "极光幕", 30),
            Triple("拍", "拍立得", 31), Triple("频", "电台调频", 32), Triple("夜", "深蓝夜幕", 34), Triple("海", "夜海 dB", 35), Triple("紫", "紫夜卡片", 36)),
        "播放器" to listOf(
            Triple("流", "流体歌词", 44), Triple("F", "Retro Fit", 52),
            Triple("▭", "Retro Flat", 53), Triple("◐", "Retro Adaptive", 54),
            Triple("·", "Retro Tiny", 55), Triple("⌒", "Retro Peek", 56),
            Triple("∿", "波形脊柱", 60), Triple("潮", "潮汐播放器", 61),
            Triple("▦", "桌面窗口", 62)),
        "舞台" to listOf(
            Triple("✓", "已发送", 45), Triple("瑞", "瑞士拼贴", 46),
            Triple("暗", "暗房显影", 47), Triple("豆", "拼豆工坊", 48)),
        "文本世界" to listOf(
            Triple("报", "报纸", 49), Triple("票", "小票", 50), Triple("备", "备忘录2", 51)),
        "环形频谱" to listOf(
            Triple("∴", "点阵环", 57), Triple("线", "线条环", 58), Triple("柱", "环柱", 59)),
        "Shader" to listOf(
            Triple("环", "环形脉冲舞台", 38), Triple("故", "故障切片", 39),
            Triple("雨", "暴雨夜", 40), Triple("闪", "节拍闪光", 41),
            Triple("旋", "螺旋星云", 42), Triple("座", "词语星座", 43))
        // AI MV (26) is NOT a template: bottom tab hidden, code retained. 自动 shader (37) is NOT a template either (0.1.5.12): 背景效果层, 见 bgEffectSection.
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
    private fun aiTemplateName() =
        templateCats.flatMap { it.second }.firstOrNull { it.third == style.aiTemplate }?.second ?: "紫夜卡片"
    private fun fontName() =
        fontCats.flatMap { it.second }.firstOrNull { it.id == style.fontFamily }?.label ?: "黑体"
    private val spectrumOpts = listOf(
        Triple("≋", "经典柱", 0), Triple("↕", "镜像柱", 1), Triple("∿", "波形线", 2),
        Triple("●", "圆点", 3), Triple("▤", "阶梯块", 4), Triple("✦", "霓虹线", 5),
        Triple("◐", "双色渐变柱", 6), Triple("◎", "环形波点", 7))
    private fun spectrumName() =
        spectrumOpts.firstOrNull { it.third == style.spectrumStyle }?.second ?: "经典柱"
    private val transitionOpts = listOf(
        Triple("⟳", "自动轮换", 0), Triple("◑", "交叉淡化", 1), Triple("⤢", "缩放推近", 2),
        Triple("⇥", "平移入场", 3), Triple("⇤", "滑动入场", 4), Triple("◍", "模糊溶解", 5))
    private fun transitionName() =
        transitionOpts.firstOrNull { it.third == style.footageTransition }?.second ?: "自动轮换"

    /** Single entry row: icon + label + current value + chevron. */
    private fun pickerEntry(parent: LinearLayout, icon: String, label: String, value: String,
                            onOpen: (TextView) -> Unit): TextView {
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
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
        }
        row.addView(valueTv)
        row.addView(tv("›", 22f, a = 120))
        row.setOnClickListener { haptic(); onOpen(valueTv) }
        pressAnim(row); parent.addView(row)
        parent.addView(hairline().apply {
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0; bottomMargin = 0; leftMargin = dp(54) }
        })
        return valueTv
    }

    /** Same-name singers: ONE compact entry row in the song section; ALL
     *  candidates live in the secondary scrolling sheet. Never auto-pops,
     *  never flat-tiled, entry stays so the singer can be switched anytime. */
    private fun sameNameEntry(parent: LinearLayout) {
        val n = song.sameNameCandidates.size
        sameNameEntryValue = pickerEntry(parent, "♪", "同名歌手 · $n 位",
            song.artist.ifEmpty { "选一下歌手" }) { valueTv ->
            sameNameEntryValue = valueTv
            showSameNameSheet()
        }
    }
    private fun showSameNameSheet() {
        val cands = song.sameNameCandidates
        if (cands.size <= 1) return
        var dlg: Dialog? = null
        dlg = showPickerSheet("同名歌手 · ${cands.size} 位") { box ->
            box.addView(tv("《${song.title}》有好几位歌手唱过，上下滑，点一位换成他的歌词。",
                12.5f, a = 150).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2)
                    .apply { topMargin = dp(2); bottomMargin = dp(4) }
            })
            val paints = mutableListOf<() -> Unit>()
            cands.forEach { cand ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(58); setPadding(dp(14), dp(8), dp(14), dp(8))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
                    contentDescription = cand.artist
                }
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                val artistTv = tv(cand.artist, 15f, true).apply {
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                }
                val sub = (if (cand.album.isNotBlank()) "《${cand.album}》" else "专辑未知") +
                    (if (cand.duration > 0) " · ${fmtTime(cand.duration)}" else "") +
                    " · " + if (cand.synced) "同步歌词" else "纯文本歌词"
                val subTv = tv(sub, 12.5f, a = 160).apply {
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                }
                texts.addView(artistTv); texts.addView(subTv)
                val checkTv = tv("✓", 16f, true).apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(24), -2)
                }
                row.addView(texts); row.addView(checkTv)
                fun paint() {
                    val on = normNameKey(cand.artist) == song.sameNameKey
                    row.background = if (on) glass(accent, 20)
                        else glass(if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242),
                            18, if (dark) 200 else 235)
                    val fg = if (on) ColorLib.onColor(accent) else alpha(textC, 220)
                    artistTv.setTextColor(fg)
                    subTv.setTextColor(alpha(fg, 165))
                    checkTv.setTextColor(fg)
                    checkTv.visibility = if (on) View.VISIBLE else View.INVISIBLE
                }
                paint(); paints += ::paint; pressAnim(row)
                row.setOnClickListener {
                    if (normNameKey(cand.artist) == song.sameNameKey) { dlg?.dismiss(); return@setOnClickListener }
                    Haptics.selection(this@MainActivity)
                    // In place: artist/album/lyrics swap, entry + fields +
                    // preview update with nonlinear transition, no rebuild.
                    applySameNameCandidate(song, cand)
                    style = style.copy(footageImages = emptyList(), footageCredits = emptyList())
                    resetTrim()
                    playTime = max(0.0, (song.cues.firstOrNull()?.t ?: 0.0) - 2.0)
                    previewPlaying = previewAutoplay
                    previewLastMs = SystemClock.elapsedRealtime()
                    songTitleEt?.setText(song.title)
                    songArtistEt?.setText(song.artist)
                    songAlbumEt?.setText(song.album)
                    sameNameEntryValue?.text = song.artist
                    transSource = transCoverage(song)
                    status("已换成 ${song.artist} 的《${song.title}》，歌词 ${song.cues.size} 行 · $transSource")
                    paints.forEach { it() }
                    dlg?.dismiss()
                    wave?.apply {
                        duration = pcm?.duration ?: song.duration
                        cueTimes = song.cues.map { it.t + offset }; invalidate()
                    }
                    transitionPreview(); refreshPlayUi()
                    if (song.cues.any { it.zh.isEmpty() && !mostlyHan(it.en) }) {
                        val cuesSnap = song.cues
                        thread {
                            translateCues(cuesSnap)
                            runOnUiThread {
                                if (song.cues === cuesSnap) {
                                    transSource = transCoverage(song)
                                    status("已换成 ${song.artist} 的《${song.title}》，歌词 ${song.cues.size} 行 · $transSource")
                                    transitionPreview()
                                }
                            }
                        }
                    }
                }
                box.addView(row)
            }
        }
    }
    private fun templateEntry(parent: LinearLayout) =
        pickerEntry(parent, "▦", "视频模板", templateName()) { showTemplatePicker(it, false) }
    private fun aiTemplateEntry(parent: LinearLayout) =
        pickerEntry(parent, "▦", "AI MV 模板", aiTemplateName()) { showTemplatePicker(it, true) }
    private fun fontEntry(parent: LinearLayout) =
        pickerEntry(parent, "Aa", "歌词字体", fontName()) { showFontPicker(it) }
    private fun spectrumEntry(parent: LinearLayout) =
        pickerEntry(parent, "≋", "频谱风格", spectrumName()) { showSpectrumPicker(it) }
    private fun transitionEntry(parent: LinearLayout) =
        pickerEntry(parent, "⟳", "转场风格", transitionName()) { showTransitionPicker(it) }

    /** Bottom edge (screen px) of the pinned preview, or null when no
     *  preview is on screen (other tabs). Every popup sheet caps its height
     *  below this line so it never covers the preview video. */
    private fun previewBottomPx(): Int? {
        val wrap = previewWrap ?: return null
        if (tab != 0 || !wrap.isShown || wrap.height <= 0) return null
        val loc = IntArray(2); wrap.getLocationOnScreen(loc)
        return loc[1] + wrap.height
    }

    /** Max total height for a bottom sheet: from just below the preview
     *  (16dp gap) to 16dp above the screen bottom. Without a preview,
     *  86% of the screen. Content taller than this scrolls inside. */
    private fun sheetMaxHeightPx(): Int {
        val screenH = resources.displayMetrics.heightPixels
        val bottom = previewBottomPx()
        val avail = if (bottom != null) screenH - bottom - dp(16) - dp(16)
            else (screenH * 0.86f).toInt()
        return avail.coerceAtLeast(dp(260))
    }

    /** No dim over the preview: picks must preview live at full brightness.
     *  Dim only on tabs without a preview. */
    private fun sheetDimAmount(default: Float): Float =
        if (previewBottomPx() != null) 0f else default

    /** Second-level picker sheet (bottom, floating rounded card). Height is
     *  capped below the pinned preview; taller content scrolls inside the
     *  sheet instead of flat-tiling over the video.
     *  scrollContent=false: inner gets the full capped height and manages
     *  its own scrolling region (background picker). */
    private fun showPickerSheet(title: String, heightFrac: Float = 0.48f,
                                scrollContent: Boolean = true,
                                build: (LinearLayout) -> Unit): Dialog {
        lateinit var dialog: Dialog
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(24))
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
        // chrome: padding 16+24 + grabber 5+12 + header ~40 = ~97dp
        val contentH = min(
            min(dp(720), (resources.displayMetrics.heightPixels * heightFrac).toInt()),
            sheetMaxHeightPx() - dp(97)).coerceAtLeast(dp(160))
        if (scrollContent) {
            val scroll = SmoothScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                layoutParams = LinearLayout.LayoutParams(-1, contentH)
            }
            scroll.addView(inner); sheet.addView(scroll)
        } else {
            inner.layoutParams = LinearLayout.LayoutParams(-1, contentH)
            sheet.addView(inner)
        }
        dialog = Dialog(this).apply {
            setContentView(sheet)
            setCanceledOnTouchOutside(true)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM)
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
                setDimAmount(sheetDimAmount(0.32f))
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
            row.background = if (on) glass(accent, 20)
                else glass(if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242), 18, if (dark) 200 else 235)
            val fg = if (on) ColorLib.onColor(accent) else alpha(textC, 190)
            iconTv.setTextColor(fg); labelTv.setTextColor(fg); sampleTv?.setTextColor(fg)
            checkTv.setTextColor(fg); checkTv.visibility = if (on) View.VISIBLE else View.INVISIBLE
        }
        paint(); pressAnim(row)
        row.setOnClickListener { onSelect() }
        parent.addView(row)
        return ::paint
    }

    private fun showTemplatePicker(entryValue: TextView, ai: Boolean) {
        showPickerSheet("视频模板") { box ->
            val paints = mutableListOf<() -> Unit>()
            for ((cat, items) in templateCats) {
                box.addView(fieldLabel(cat))
                for ((icon, label, id) in items) {
                    paints += pickerRow(box, icon, label,
                        { (if (ai) style.aiTemplate else style.template) == id }) {
                        if ((if (ai) style.aiTemplate else style.template) == id) return@pickerRow
                        Haptics.selection(this@MainActivity)
                        style = if (ai) style.copy(aiTemplate = id, bgShader = false,
                            showIntroCard = id == 36 || style.showIntroCard)
                            else style.copy(template = id, bgShader = false)
                        saveSettings()
                        entryValue.text = if (ai) aiTemplateName() else templateName()
                        paints.forEach { it() }
                        transitionPreview()
                    }
                }
            }
            // 0.1.5.17: 版式只管骨架模板, 背景项不在版式二级栏里出现;
            // 234 条背景效果只在「3 · 版式 → 背景 → 效果素材」分类二级栏选。
            box.addView(tv("Shader 类是完整模板（效果+版式）；其余背景效果在「3 · 版式 → 背景」里选。", 12.5f, a = 140))
        }
    }
    private var footageLoadingKey = ""
    /** AI MV · 实景混剪: one REAL image per lyric line (mood/meaning of that
     *  line), cached per line with credits. Partial results preview as they
     *  arrive; the renderer falls back to the nearest fetched line. */
    private fun ensureRealFootage() {
        if (song.title.isEmpty()) return
        if (style.footageSingle && style.footageImages.any { it != null }) return
        if (style.footageImages.size == song.cues.size &&
            style.footageImages.any { it != null }) return
        val key = song.title + "|" + song.artist + "|" + style.footageStyle
        if (footageLoadingKey == key) return
        footageLoadingKey = key
        if (tab == 0) status(if (style.footageSingle) "AI MV 单图模式：找一张实景图铺满全曲…" else "AI MV：逐句按歌词情绪找实景图…")
        val songSnap = song; val styleHint = style.footageStyle
        var lastPartialAt = 0L
        thread {
            val footage = try {
                realFootageImages(songSnap, cacheDir, aiConfig(), styleHint,
                    onProgress = { msg -> runOnUiThread { if (tab == 0) status(msg) } },
                    onPartial = { partial ->
                        val now = System.currentTimeMillis()
                        if (now - lastPartialAt > 900) {
                            lastPartialAt = now
                            runOnUiThread {
                                if (song === songSnap && partial.any { it != null }) {
                                    style = style.copy(
                                        footageImages = partial,
                                        footageCredits = partial.map { it?.credit ?: "" })
                                    updatePreview()
                                }
                            }
                        }
                    })
            } catch (e: Exception) { emptyList() }
            runOnUiThread {
                footageLoadingKey = ""
                if (song === songSnap && footage.any { it != null }) {
                    style = style.copy(footageImages = footage,
                        footageCredits = footage.map { it?.credit ?: "" })
                    val lines = footage.count { it != null }
                    if (tab == 0) status("逐句实景就绪（$lines/${songSnap.cues.size} 句，已缓存；来源见「素材来源」）")
                    transitionPreview()
                } else if (tab == 0) status("实景素材没找到，先用专辑融化背景")
            }
        }
    }
    private fun clearFootageCache() {
        try {
            val keyBase = (song.title + "|" + song.artist + "|" + style.footageStyle)
                .hashCode().toUInt().toString(16)
            val dir = File(cacheDir, "real-footage")
            dir.listFiles()?.filter { it.name.startsWith(keyBase) }?.forEach { it.delete() }
        } catch (e: Exception) { }
    }
    private fun showFootageCredits() {
        val credits = style.footageCredits.filter { it.isNotBlank() }.distinct()
        val text = if (credits.isEmpty()) "还没有实景素材。点「找实景素材」后逐句按歌词找实景图。"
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
        status((if (newStyle.isEmpty()) "素材风格：按歌词自动" else "素材风格：$newStyle") + "，点「找实景素材」开始")
        transitionPreview()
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
            "复古胶片", "黑白极简", "森林晨雾", "城市天台",
            "人像写真", "动漫插画", "街头纪实", "建筑空间",
            "自然风光", "抽象纹理", "赛博朋克", "水墨国风",
            "油画艺术", "星空宇宙")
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
            cmd.contains("转场") -> {
                val id = when {
                    cmd.contains("自动") || cmd.contains("轮换") -> 0
                    cmd.contains("淡") || cmd.contains("交叉") -> 1
                    cmd.contains("缩放") || cmd.contains("推近") -> 2
                    cmd.contains("平移") -> 3
                    cmd.contains("滑") -> 4
                    cmd.contains("模糊") || cmd.contains("溶解") -> 5
                    else -> -1
                }
                if (id >= 0) { style = style.copy(footageTransition = id); done("转场：${transitionName()}") }
                else status("指令：转场可选 自动轮换/交叉淡化/缩放推近/平移入场/滑动入场/模糊溶解")
            }
            spectrumOpts.any { cmd.contains(it.second) } -> {
                val opt = spectrumOpts.first { cmd.contains(it.second) }
                style = style.copy(spectrumStyle = opt.third, showSpectrum = true)
                done("频谱风格：${opt.second}")
            }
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
            cmd.contains("前奏点") || cmd.contains("倒数点") -> {
                style = style.copy(showIntroDots = !cmd.contains("关"))
                done("前奏点${if (style.showIntroDots) "开" else "关"}")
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
    private fun showSpectrumPicker(entryValue: TextView) {
        showPickerSheet("频谱风格") { box ->
            box.addView(tv("底部频谱和黑胶 / 频谱环共用同一风格，点选即时预览。" +
                if (style.showSpectrum) "" else "频谱当前关闭，在下方「画面元素」打开后可见。",
                12.5f, a = 150))
            val paints = mutableListOf<() -> Unit>()
            for ((icon, label, id) in spectrumOpts) {
                paints += pickerRow(box, icon, label, { style.spectrumStyle == id }) {
                    if (style.spectrumStyle == id) return@pickerRow
                    Haptics.selection(this@MainActivity)
                    style = style.copy(spectrumStyle = id); saveSettings()
                    entryValue.text = spectrumName()
                    paints.forEach { it() }
                    transitionPreview()
                }
            }
        }
    }
    private fun showTransitionPicker(entryValue: TextView) {
        showPickerSheet("转场风格") { box ->
            box.addView(tv("每句歌词换一张实景图时的转场；自动轮换会逐句轮流用五种。",
                12.5f, a = 150))
            val paints = mutableListOf<() -> Unit>()
            for ((icon, label, id) in transitionOpts) {
                paints += pickerRow(box, icon, label, { style.footageTransition == id }) {
                    if (style.footageTransition == id) return@pickerRow
                    Haptics.selection(this@MainActivity)
                    style = style.copy(footageTransition = id); saveSettings()
                    entryValue.text = transitionName()
                    paints.forEach { it() }
                    transitionPreview()
                }
            }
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
        parent.addView(SegmentedView(this, labels, selected, dark, textC, accent) { i ->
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
                setDimAmount(sheetDimAmount(0.45f))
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
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56)
        }
        val num = title.substringBefore(" ·").trim()
        val name = title.substringAfter("·", title).trim()
        // Drawn vector icon, no white/glass block behind it.
        val iconKind = when (key) { "s1" -> 0; "s2" -> 1; "s3" -> 2; "cover" -> 3; else -> 4 }
        head.addView(SectionIconView(this, iconKind, accent).apply {
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(14) }
        })
        if (num.length == 1 && num[0].isDigit()) {
            head.addView(tv(num, 13f, true, 150).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
            })
        }
        head.addView(tv(name, 20f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        // 首次未读小圆点：版式/对齐默认折叠，新手展开过一次即消失
        val dotView = if ((key == "s3" || key == "s2") && !uxSeen("section_seen_$key")) {
            View(this).apply {
                background = glass(accent, 4)
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(8) }
            }.also { head.addView(it) }
        } else null
        if (key == "s3") {
            // 「改片头」直达：展开版式并滚动到片头设置入口，不用展开后慢慢找
            head.addView(tv("改片头", 13f, true).apply {
                background = inset(16); setPadding(dp(14), dp(7), dp(14), dp(7))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
                contentDescription = "改片头文字，直达片头设置"
                setOnClickListener {
                    haptic()
                    if ("s3" in collapsed) head.performClick()
                    handler.postDelayed({
                        val target = introEntryView ?: return@postDelayed
                        val loc = IntArray(2); target.getLocationOnScreen(loc)
                        val svLoc = IntArray(2); scrollView?.getLocationOnScreen(svLoc)
                        val dy = loc[1] - svLoc[1] - (previewBottomPx()?.let { it - svLoc[1] } ?: dp(120)) - dp(16)
                        scrollView?.smoothScrollBy(0, dy)
                        target.alpha = 0.35f
                        target.animate().alpha(1f).setDuration(520)
                            .setInterpolator(DecelerateInterpolator(1.6f)).start()
                    }, 420)
                }
            })
        }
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
                if (dotView != null) {
                    uxMarkSeen("section_seen_$key")
                    dotView.animate().scaleX(0f).scaleY(0f).alpha(0f).setDuration(260)
                        .withEndAction { dotView.visibility = View.GONE }.start()
                }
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
    private fun status(s: String) { runOnUiThread {
        // 关键状态同步上浮胶囊（失败带重试），status 行保留完整日志
        when {
            s.contains("失败") -> showCapsule(s.take(60), capsuleRetryAction, sticky = true)
            s.contains("生成中") || s.contains("搜索中") || s.contains("下载中") ||
                s.contains("对齐中") -> showCapsule(s.take(40))
            s.startsWith("已生成") || s.startsWith("命中") -> showCapsule(s.take(48))
        }
        if (!::statusTv.isInitialized || statusTv.text.toString() == s) return@runOnUiThread
        statusTv.animate().cancel()
        statusTv.alpha = 0.25f; statusTv.translationY = dp(4).toFloat()
        statusTv.text = s
        statusTv.animate().alpha(1f).translationY(0f).setDuration(280)
            .setInterpolator(OvershootInterpolator(0.7f)).start()
    } }
    private val spectrumBuf = FloatArray(64)
    private fun spectrumAt(t: Double): FloatArray? {
        audioFeatures?.let { return it.bandsAt(t, spectrumBuf) }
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
        val (rw, rh) = when (style.aspect) { 1, 3 -> 9 to 16; 2 -> 1 to 1; else -> 16 to 9 }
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
        wrap.layoutParams = if (previewSticky) {
            FrameLayout.LayoutParams(fw, fh,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = insetTopPx.coerceAtLeast(0) + dp(12)
            }
        } else {
            LinearLayout.LayoutParams(fw, fh).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16)
            }
        }
        if (previewSticky && ::content.isInitialized) {
            currentStickyTopPad = insetTopPx.coerceAtLeast(0) + dp(12) + fh + dp(12)
            content.setPadding(dp(16), currentStickyTopPad, dp(16), content.paddingBottom)
        }
        wrap.scaleX = 0.97f; wrap.scaleY = 0.97f
        wrap.animate().scaleX(1f).scaleY(1f).setDuration(340)
            .setInterpolator(OvershootInterpolator(0.9f)).start()
    }
    private fun togglePlay() {
        if (song.title.isEmpty()) { status("先生成歌曲"); return }
        val p = player
        val r = trimRangeNow()
        if (introActive) {
            // pause/resume the intro itself; song still hasn't started
            previewPlaying = !previewPlaying
            refreshPlayUi(); ensureFrameLoop(); return
        }
        val atStart = playTime <= r.start + 0.05 || playTime >= r.end - 0.1 || playTime < r.start
        val playerPlaying = p != null && try { p.isPlaying } catch (e: Exception) { false }
        if (!playerPlaying && !previewPlaying && atStart && introDurPreview() > 0 && !effectiveStyle().introAudio) {
            // play from the top: intro first, song after it exits
            playTime = r.start
            // pause() throws in Prepared state; keep seek independent.
            p?.let {
                try { it.pause() } catch (e: Exception) { }
                try { it.seekTo((r.start * 1000).toInt()) } catch (e: Exception) { }
            }
            introActive = true; introElapsed = 0.0; previewPlaying = true
            previewLastMs = SystemClock.elapsedRealtime()
            refreshPlayUi(); ensureFrameLoop(); return
        }
        if (p != null) {
            previewPlaying = false
            if (p.isPlaying) p.pause() else {
                if (playTime >= r.end - 0.1 || playTime < r.start) {
                    playTime = r.start; try { p.seekTo((r.start * 1000).toInt()) } catch (e: Exception) { }
                }
                try { p.start() } catch (e: Exception) {
                    // 播放器处在 Error/Completed 等状态 start 会抛：用已载入文件重建
                    val f = File(loadedAudioPath)
                    if (loadedAudioPath.isNotEmpty() && f.exists()) loadMusicFile(f, null, keepCues = true)
                    else previewPlaying = true
                }
            }
        } else {
            // 重启后 player 为空：先按歌名歌手把已下载音频挂回并播放，
            // 而不是只跑无声的视觉预览时钟（退出重开后任何歌都不响的根源）。
            if (!previewPlaying && MusicStore.findByTitleArtist(this, song.title, song.artist) != null) {
                reattachDownloadedAudio(song); return
            }
            if (!previewPlaying && (playTime >= r.end - 0.1 || playTime < r.start)) playTime = r.start
            previewPlaying = !previewPlaying
            previewLastMs = SystemClock.elapsedRealtime()
        }
        refreshPlayUi(); ensureFrameLoop()
    }
    private var previewBmp: Bitmap? = null
    private val previewCanvas = Canvas().apply {
        drawFilter = PaintFlagsDrawFilter(0, Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    }
    /** AI MV bottom tab hidden (code retained); 生成 tab keeps its template. */
    private fun shaderDecisionText(): String {
        val e = animLibraryAll().firstOrNull { it.id == style.shaderChoice }
            ?: animLibraryRanked(song).firstOrNull()?.first
        return "当前背景效果：${e?.name ?: "-"} · 速度 ${"%.1f".format(style.shaderSpeed)} · 颗粒 ${"%.0f%%".format(style.shaderGrain*100)} · 强度 ${"%.0f%%".format(style.shaderIntensity*100)}" +
            if (style.bgShader) "（已开启，叠加在当前模板上）" else "（未开启，打开上面开关生效）"
    }
    private fun applyShaderDecision(d: ShaderDecision) {
        style = style.copy(shaderChoice = d.entryId, shaderSpeed = d.speed.toFloat(),
            shaderGrain = d.grain.toFloat(), shaderIntensity = d.intensity.toFloat(), bgShader = true)
        saveSettings(); transitionPreview()
    }
    /** 效果素材分类二级栏 (0.1.5.17): 234 条按分类切换, 不平铺。
     *  横向可滑 chips (分类+条数), 选中态颜色非线性过渡 + 轻微 overshoot,
     *  切换只换下方列表容器 (原地动画), 不重建整页。 */
    private val bgCatOrder = listOf("推荐", "精品", "复古", "场景", "氛围", "频谱", "高级感", "纹理", "封面处理", "封面卡")
    private fun bgCatChips(parent: LinearLayout, cats: List<Pair<String, Int>>,
                           selected: () -> String, onPick: (String) -> Unit) {
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = mutableListOf<Pair<String, TextView>>()
        fun paintChips(animate: Boolean) {
            for ((cat, chip) in chips) {
                val sel = cat == selected()
                val bgTo = if (sel) accent
                    else (if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242))
                val fgTo = if (sel) ColorLib.onColor(accent) else alpha(textC, 170)
                if (animate) {
                    val bgFrom = if (!sel) accent
                        else (if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242))
                    val fgFrom = if (!sel) ColorLib.onColor(accent) else alpha(textC, 170)
                    ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 300; interpolator = DecelerateInterpolator(1.6f)
                        addUpdateListener {
                            val t = it.animatedValue as Float
                            chip.background = glass(mixColor(bgFrom, bgTo, t), 20)
                            chip.setTextColor(mixColor(fgFrom, fgTo, t))
                        }; start()
                    }
                } else { chip.background = glass(bgTo, 20); chip.setTextColor(fgTo) }
            }
        }
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(4) }
            addView(chipRow)
        }
        for ((cat, count) in cats) {
            val chip = tv("$cat $count", 14f, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(9), dp(16), dp(9))
                contentDescription = "背景分类 $cat"
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
            }
            pressAnim(chip)
            chip.setOnClickListener {
                if (cat == selected()) return@setOnClickListener
                haptic()
                chip.animate().scaleX(1.07f).scaleY(1.07f).setDuration(150)
                    .setInterpolator(OvershootInterpolator(1.6f))
                    .withEndAction {
                        chip.animate().scaleX(1f).scaleY(1f).setDuration(220)
                            .setInterpolator(OvershootInterpolator(1.2f)).start()
                    }.start()
                onPick(cat); paintChips(animate = true)
                scroll.post { scroll.smoothScrollTo(max(0, chip.left - dp(24)), 0) }
            }
            chips.add(cat to chip); chipRow.addView(chip)
        }
        paintChips(animate = false)
        parent.addView(scroll)
        // 恢复上次分类时把选中 chip 滚进可视区
        scroll.post {
            chips.firstOrNull { it.first == selected() }?.second?.let {
                scroll.scrollTo(max(0, it.left - dp(24)), 0)
            }
        }
    }
    /** 背景二级分栏 (0.1.5.14 替换版): 不单开一级分栏, 背景嵌在「3 · 版式」
     *  里作二级切换 (版式 / 背景), 背景内再分 效果素材 / AI 背景 / 取色与参数。
     *  生成页用 tabGenerate(aiMv=false); AI MV 入口已隐藏, 代码保留。 */
    private fun bgSecondarySection(parent: LinearLayout, aiMv: Boolean,
                                   rebuild: (() -> Unit)? = null,
                                   onChanged: ((String) -> Unit)? = null,
                                   fillHeight: Boolean = false) {
        // AI 背景已隐藏（代码保留，bgSubTab==1 分支不再可达）
        if (bgSubTab == 1) bgSubTab = 0
        segmented(parent, listOf("效果素材", "取色与参数"), if (bgSubTab == 2) 1 else 0) {
            val target = if (it == 1) 2 else 0
            if (bgSubTab != target) { bgSubTab = target; rebuild?.invoke() ?: buildUi() }
        }
        // 背景分栏滚动不平铺：分段头固定，下方内容在自己的滚动区里滚，
        // 效果列表不再整页展开压住预览。
        val c: LinearLayout = if (fillHeight) {
            val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val bodyScroll = SmoothScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
                addView(body)
            }
            parent.addView(bodyScroll)
            body
        } else parent
        when (bgSubTab) {
            1 -> {
                c.addView(fieldLabel("AI 选效"))
                val info = tv(shaderDecisionText(), 12.5f, a = 160); c.addView(info)
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(smallBtn("AI 重新分析") {
                    val key = getSecret("zhipu_key")
                    if (key.isBlank()) {
                        val top = animLibraryRanked(song).firstOrNull()?.first
                        if (top != null) style = style.copy(shaderChoice = top.id, bgShader = true)
                        saveSettings(); info.text = shaderDecisionText(); transitionPreview()
                        status("没填智谱 Key，已按本地适合度规则选效")
                    } else { status("AI 看封面选背景效果中…")
                        thread { val d = glmShaderDecision(song, key)
                            runOnUiThread { applyShaderDecision(d); info.text = shaderDecisionText()
                                status(if (d.byAi) "AI 已选效：${d.reason}" else "AI 调用失败，已降级本地规则选效") } } }
                })
                row.addView(smallBtn("换一个") {
                    val ranked = animLibraryRanked(song).map { it.first }
                    val cur = ranked.indexOfFirst { it.id == style.shaderChoice }
                    val next = ranked[(cur + 1).mod(ranked.size)]
                    style = style.copy(shaderChoice = next.id, bgShader = true); saveSettings()
                    info.text = shaderDecisionText(); transitionPreview()
                    status("背景效果：${next.name}")
                })
                c.addView(row)
                if (aiMv) {
                c.addView(fieldLabel("背景生成方式"))
                segmented(c, listOf("程序化", "生图+动效", "AI 视频片段"), aiBgMode) { aiBgMode = it; saveSettings() }
                segmented(c, listOf("极速·1段", "标准·3段", "精细·6段"), aiBgTier) { aiBgTier = it; saveSettings() }
                c.addView(tv("生图/视频走智谱免费接口（CogView/CogVideoX-Flash），需在设置→AI 接口填自己的 Key（本机加密直连官方）；没填自动降级程序化，照样出片。生成中程序化预览先行，可先导出，片段回来自动替换。", 12f, a = 140))
                switchRow(c, "多模型协作·视觉看封面", aiVision) { aiVision = it }
                switchRow(c, "多模型协作·生成质检重生成", aiQc) { aiQc = it }
                switchRow(c, "进阶·AI 写 shader 代码（失败回退素材库）", aiWriteShader) { aiWriteShader = it }
                val summaryTv = tv(aiSummary.ifEmpty { "深度思考总结：点下面按钮，AI 汇总封面+歌词后定情绪/配色/母题/选效" }, 12.5f, a = 170)
                c.addView(summaryTv)
                c.addView(smallBtn("深度思考总结") {
                    val key = getSecret("zhipu_key")
                    status("深度思考中…视觉看封面+文本统筹")
                    thread {
                        val desc = if (key.isNotBlank()) AiBgPipeline.visionDescribeCover(song, key) else ""
                        val s = deepSummary(song, key, desc)
                        var extra = ""
                        if (aiWriteShader && key.isNotBlank()) {
                            // 批次B: 实编译 + 错误回喂修复闭环（最多3轮）
                            val gen = aiShaderCodeChecked(song, key, s, maxRounds = 3) { status(it) }
                            extra = "\n" + gen.summary() +
                                (gen.code?.let { "（${it.length} 字符）" } ?: "") +
                                (gen.lastCheck?.warnings?.takeIf { it.isNotEmpty() }
                                    ?.joinToString("；", prefix = "\n提醒：") ?: "")
                        }
                        runOnUiThread { aiSummary = s + extra; summaryTv.text = aiSummary; status("深度总结完成，可改选效后生成") }
                    }
                })
                c.addView(tv("管线：视觉看封面 → 文本统筹 → CogView 生图 → CogVideoX 图生视频 → 视觉质检；无 Key 全降级本地规则。", 12f, a = 140))
                c.addView(smallBtn("取消 AI 背景生成") { aiBgCancelled = true; status("正在取消…已生成段落保留，其余程序化补") })
                } else {
                    c.addView(tv("这里做 AI 选效，套用在当前模板上。", 12f, a = 140))
                }
            }
            2 -> {
                c.addView(fieldLabel("取色"))
            slider(c, "背景模糊", style.blur, 0f, 120f, { "%.0f".format(it) }) { style = style.copy(blur = it.roundToInt().toFloat()) }
            slider(c, "背景压暗", style.darken, 0f, 0.9f, { "%.0f%%".format(it * 100) }) { style = style.copy(darken = it) }
            switchRow(c, "背景自动取封面主色调", style.autoCoverColor) {
                style = style.copy(autoCoverColor = it); saveSettings() }
            slider(c, "取色强度", style.coverColorStrength, 0f, 1f, { "%.0f%%".format(it * 100) }) {
                style = style.copy(coverColorStrength = it) }
                c.addView(fieldLabel("效果参数"))
                slider(c, "效果速度", style.shaderSpeed, 0.3f, 2f, { "%.1f×".format(it) }) {
                    style = style.copy(shaderSpeed = it) }
                slider(c, "颗粒", style.shaderGrain, 0f, 1f, { "%.0f%%".format(it * 100) }) {
                    style = style.copy(shaderGrain = it) }
                slider(c, "效果强度", style.shaderIntensity, 0.2f, 1f, { "%.0f%%".format(it * 100) }) {
                    style = style.copy(shaderIntensity = it) }
            }
            else -> {
                c.addView(fieldLabel("背景效果（shader / 动画背景）"))
                switchRow(c, "自动 shader 背景", style.bgShader) {
                    style = style.copy(bgShader = it); saveSettings(); transitionPreview()
                    onChanged?.invoke(if (it) (animLibraryAll().firstOrNull { e -> e.id == style.shaderChoice }
                        ?.name?.substringBefore("·") ?: "效果素材") else "模板自带")
                    status(if (it) "背景效果已开启：按封面适合度自动选效，叠加在当前模板上" else "背景效果已关，用模板自带背景")
                }
                val infoTv = tv(shaderDecisionText(), 12.5f, a = 160); c.addView(infoTv)
                // 0.1.5.17: 234 条按分类二级栏切换, 不平铺一长列。
                // 推荐 = 适合度前 30; 其余分类类内按适合度排序。换歌换封面自动重排。
                // 同模板不同配色去重：参数化效果每 family 4 配色只留一条，
                // 配色在模板内可选（下方配色行）。代表条目优先当前选择。
                // Family identity is by NAME, never by id arithmetic: hot-update
                // effects carry ids 1001+/2001+, so (id-31)/4 grouped four
                // unrelated 精品 effects (1023..1026) as one family and all
                // showed 使用中 (2027-01-02 screenshot). Only the four colour
                // variants (·原版/夜色/浅色/高饱和) form a family.
                val variantSuffixes = listOf("原版", "夜色", "浅色", "高饱和")
                fun bgVariant(e: AnimEntry) =
                    e.name.substringAfterLast("·", "").takeIf { it in variantSuffixes }
                fun bgBase(e: AnimEntry) =
                    if (bgVariant(e) != null) e.name.substringBeforeLast("·") else e.name
                fun sameFx(a: AnimEntry, b: AnimEntry) = a.id == b.id || a.name == b.name ||
                    (bgVariant(a) != null && bgVariant(b) != null && bgBase(a) == bgBase(b))
                fun curFxEntry() = animLibraryAll().firstOrNull { it.id == style.shaderChoice }
                val rankedAll = animLibraryRanked(song)
                val ranked = rankedAll.groupBy {
                        if (bgVariant(it.first) != null) bgBase(it.first) else it.first.name }
                    .values.map { group ->
                        val cur = curFxEntry()
                        val repE = group.firstOrNull { cur != null && sameFx(it.first, cur) }
                            ?: group.maxByOrNull { it.second }!!
                        repE.first to group.maxOf { it.second }
                    }.sortedByDescending { it.second }
                val byCat = ranked.groupBy { it.first.cat }
                val cats = bgCatOrder.filter { it == "推荐" || byCat.containsKey(it) } +
                    byCat.keys.filter { it !in bgCatOrder }
                if (bgCatTab !in cats) bgCatTab = "推荐"
                c.addView(fieldLabel("动画素材库（${ranked.size} 个模板 · 分类二级栏）"))
                c.addView(tv("点分类切换，只看这一类；点任意一条套用为背景效果，模板骨架不变。", 12f, a = 140))
                val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                fun fillBgList(animate: Boolean) {
                    listBox.removeAllViews()
                    val items = if (bgCatTab == "推荐") ranked.take(30) else byCat[bgCatTab].orEmpty()
                    listBox.addView(tv(if (bgCatTab == "推荐") "推荐 · 适合度前 ${items.size} 条"
                        else "$bgCatTab · ${items.size} 条（类内按适合度排序）", 12.5f, a = 150))
                    val btns = mutableListOf<Triple<Button, AnimEntry, Int>>()
                    fun inUse(entry: AnimEntry): Boolean {
                        if (!style.bgShader) return false
                        val cur = curFxEntry() ?: return style.shaderChoice == entry.id
                        return sameFx(entry, cur)
                    }
                    fun paintBtns() {
                        for ((b, entry, score) in btns) b.text =
                            (if (ranked.firstOrNull()?.first?.id == entry.id) "★推荐 " else "") +
                            "${bgBase(entry)} · 适合度 $score" +
                            if (inUse(entry)) " · 使用中" else ""
                    }
                    for ((entry, score) in items) {
                        val b = smallBtn("") {
                            if (inUse(entry)) return@smallBtn
                            style = style.copy(shaderChoice = entry.id, bgShader = true)
                            saveSettings(); paintBtns(); infoTv.text = shaderDecisionText()
                            transitionPreview()
                            if (rebuild == null) buildUi() else onChanged?.invoke(bgBase(entry))
                            status("已套用背景「${bgBase(entry)}」（适合度 $score）：${entry.desc}")
                        }
                        b.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
                        btns.add(Triple(b, entry, score)); listBox.addView(b)
                    }
                    paintBtns()
                    if (animate) {
                        listBox.alpha = 0f; listBox.translationY = dp(14).toFloat()
                        listBox.animate().alpha(1f).translationY(0f).setDuration(320)
                            .setInterpolator(DecelerateInterpolator(1.8f)).start()
                    }
                }
                // 配色模板内可选：当前参数化模板的 4 种配色（按名称族查找，
                // 热更新 id 2001+ 用 id 算术会找错族）
                val curFx = curFxEntry()
                if (curFx != null && bgVariant(curFx) != null) {
                    val variants = animLibraryAll()
                        .filter { bgVariant(it) != null && bgBase(it) == bgBase(curFx) }
                        .distinctBy { bgVariant(it) }
                        .sortedBy { variantSuffixes.indexOf(bgVariant(it)) }
                    if (variants.size > 1) {
                        c.addView(fieldLabel("配色 · ${bgBase(curFx)}"))
                        segmented(c, variants.map {
                            it.name.substringAfter("·", "原版") },
                            variants.indexOfFirst { it.id == curFx.id }.coerceAtLeast(0)) { v ->
                            style = style.copy(shaderChoice = variants[v].id, bgShader = true)
                            saveSettings(); infoTv.text = shaderDecisionText()
                            onChanged?.invoke(bgBase(variants[v]))
                            transitionPreview(); fillBgList(animate = false)
                            status("配色：${variants[v].name}")
                        }
                    }
                }
                bgCatChips(c, cats.map { cat ->
                    cat to if (cat == "推荐") min(30, ranked.size) else byCat[cat]?.size ?: 0
                }, { bgCatTab }) { cat ->
                    bgCatTab = cat; saveSettings(); fillBgList(animate = true)
                }
                c.addView(listBox); fillBgList(animate = false)
            }
        }
    }
    private fun startAiBgPipeline() {
        val key = getSecret("zhipu_key")
        if (key.isBlank()) {
            val hasBackup = getSecret("siliconflow_key").isNotBlank() || getSecret("bailian_key").isNotBlank()
            status(if (hasBackup) "生图/生视频只走智谱接口，备用 Key 调不了：设置 → AI 接口填智谱 Key（bigmodel.cn 免费）。AI 生成未启动，程序化动画照常出片"
                   else "没填智谱 Key，AI 生成未启动：设置 → AI 接口填自己的 Key（bigmodel.cn 免费申请）；程序化动画照常出片")
            return
        }
        aiBgCancelled = false
        val songSnap = song; val mode = aiBgMode; val tier = aiBgTier
        status("AI 背景生成中…程序化预览先行，可先导出，进度只在本页")
        thread {
            try {
                val segs = AiBgPipeline.generate(songSnap, key, mode, tier, cacheDir,
                    { aiBgCancelled }, { msg -> runOnUiThread { if (tab == 0) status(msg) } }, aiVision, aiQc)
                runOnUiThread {
                    style = style.copy(footageImages = segs.map { it })
                    saveSettings(); transitionPreview()
                    status("AI 背景已生成（${segs.size} 段，乒乓循环+段落硬切），预览中，满意点导出")
                }
            } catch (e: Exception) {
                runOnUiThread { status("AI 背景生成失败（${e.message}），已降级程序化动画") }
            }
        }
    }
    private fun effectiveStyle(): Style {
        // AI MV 分栏已隐藏：不再按 aiTemplate 覆盖模板，代码保留待恢复。
        return style
    }
    private fun updatePreview() {
        val pv = preview ?: return
        if (pv.parent == null) return
        val (w, h) = frameSize()
        var bmp = previewBmp
        if (bmp == null || bmp.width != w || bmp.height != h) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); previewBmp = bmp
        }
        val cv = previewCanvas.apply { setBitmap(bmp) }
        val songT = maxOf(0.0, playTime - trimRangeNow().start)
        val prepend = if (effectiveStyle().introAudio) 0.0 else introDurPreview()
        if (introActive) drawFrame(cv, w, h, trimmedSongNow(), introElapsed, effectiveStyle(), null)
        else drawFrame(cv, w, h, trimmedSongNow(), prepend + songT, effectiveStyle(), spectrumAt(playTime))
        if (pv.drawable == null) pv.setImageBitmap(bmp) else pv.invalidate()
        previewFullImg?.let { img ->
            if (img.tag !== bmp) { img.setImageBitmap(bmp); img.tag = bmp } else img.invalidate()
        }
    }

    private fun saveSettings() {
        try { getSharedPreferences("settings", MODE_PRIVATE).edit()
            .putString("pal", pal.name)
            .putInt("customBg", customBg ?: Int.MIN_VALUE).putInt("customCard", customCard ?: Int.MIN_VALUE)
            .putInt("customAccent", customAccent ?: Int.MIN_VALUE).putInt("customButton", customButton ?: Int.MIN_VALUE)
            .putInt("whisperTier", whisperTier).putFloat("trimStartSec", trimStartSec).putFloat("trimEndSec", trimEndSec)
            .putInt("res", res).putInt("fps", fps).putInt("videoBitrateTier", videoBitrateTier).putInt("audioBitrateKbps", audioBitrateKbps).putBoolean("accordionExclusive", accordionExclusive).putBoolean("normalize", normalize).putBoolean("fade", fade).putString("loudnessTier", loudnessTier.name)
            .putInt("uiRadius", uiRadius).putBoolean("uiV6", true).putBoolean("uiV7", true).putBoolean("uiV8", true).putFloat("uiFontScale", uiFontScale)
            .putBoolean("hapticsOn", hapticsOn).putFloat("hapticIntensity", hapticIntensity)
            .putString("spotifyClientId", spotifyClientId).putString("aiProvider", aiProviderId).putString("aiBaseUrl", aiBaseUrl).putString("aiModel", aiModel).putInt("appearanceMode", appearanceMode).putInt("schemeIdx", schemeIdx).putBoolean("bwDefaultV1", true).putBoolean("karaoke", style.karaoke)
            .putInt("template", style.template).putInt("aiTemplate", style.aiTemplate)
            .putBoolean("bgShader", style.bgShader).putInt("shaderChoice", style.shaderChoice)
            .putFloat("shaderSpeed", style.shaderSpeed).putFloat("shaderGrain", style.shaderGrain)
            .putFloat("shaderIntensity", style.shaderIntensity)
            .putBoolean("autoCoverColor", style.autoCoverColor).putFloat("coverColorStrength", style.coverColorStrength)
            .putInt("layoutSubTab", layoutSubTab).putInt("bgSubTab", bgSubTab).putString("bgCatTab", bgCatTab).putInt("aiBgMode", aiBgMode).putInt("aiBgTier", aiBgTier).putInt("fontFamily", style.fontFamily).putString("footageStyle", style.footageStyle)
            .putInt("spectrumStyle", style.spectrumStyle).putInt("footageTransition", style.footageTransition).putBoolean("footageSingle", style.footageSingle)
            .putBoolean("previewAutoplay", previewAutoplay).putBoolean("previewSticky", previewSticky)
            .putBoolean("showTrans", style.showTrans).putBoolean("showSpectrum", style.showSpectrum)
            .putBoolean("showIntroDots", style.showIntroDots)
            .putBoolean("showTonearm", false).putBoolean("showIntroCard", style.showIntroCard).putFloat("introCardSec", style.introCardSec).putBoolean("introAudio", style.introAudio).putString("introLabel", style.introLabel).putString("introTitle", style.introTitle).putString("introArtist", style.introArtist).putString("introAlbum", style.introAlbum).putString("introGenre", style.introGenre).putBoolean("liquefy", style.liquefy)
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
            trimStartSec = sp.getFloat("trimStartSec", 0f); trimEndSec = sp.getFloat("trimEndSec", 0f)
            res = sp.getInt("res", res); fps = sp.getInt("fps", fps)
            videoBitrateTier = sp.getInt("videoBitrateTier", 1).coerceIn(0,3); audioBitrateKbps = sp.getInt("audioBitrateKbps", 320)
            accordionExclusive = sp.getBoolean("accordionExclusive", false)
            normalize = sp.getBoolean("normalize", normalize); fade = sp.getBoolean("fade", fade)
            loudnessTier = try { LoudnessTier.valueOf(sp.getString("loudnessTier", "") ?: "") }
                catch (_: Exception) { LoudnessTier.fromNormalize(normalize) }
            normalize = loudnessTier != LoudnessTier.OFF
            uiRadius = sp.getInt("uiRadius", uiRadius); if (!sp.getBoolean("uiV8", false)) { uiRadius = 20 } // flat style restored; uiFontScale = sp.getFloat("uiFontScale", uiFontScale)
            appearanceMode = sp.getInt("appearanceMode", 1); schemeIdx = sp.getInt("schemeIdx", 0).coerceAtLeast(0)
            // 黑白灰置顶后旧 schemeIdx 整体偏移（落到葡萄紫，2027-01-02 截图）：
            // 一次性迁移回默认黑白灰，之后用户再选色正常保存。
            if (!sp.getBoolean("bwDefaultV1", false)) schemeIdx = 0
            spotifyClientId = sp.getString("spotifyClientId", "") ?: ""
            aiBaseUrl = sp.getString("aiBaseUrl", "") ?: ""; aiModel = sp.getString("aiModel", "") ?: ""
            aiProviderId = sp.getString("aiProvider", null)
                ?: if (aiBaseUrl.isBlank()) "free" else "custom" // migrate pre-preset saves
            hapticsOn = sp.getBoolean("hapticsOn", true); hapticIntensity = sp.getFloat("hapticIntensity", 1f)
            previewAutoplay = sp.getBoolean("previewAutoplay", true); previewSticky = sp.getBoolean("previewSticky", true)
            layoutSubTab = sp.getInt("layoutSubTab", HotUpdate.uiInt("defaultLayoutSubTab", 0)).coerceIn(0,1); bgSubTab = sp.getInt("bgSubTab", HotUpdate.uiInt("defaultBgSubTab", 0)).coerceIn(0,2)
            bgCatTab = sp.getString("bgCatTab", null) ?: HotUpdate.uiString("defaultBgCat", "推荐")
            aiBgMode = sp.getInt("aiBgMode", 0).coerceIn(0,2); aiBgTier = sp.getInt("aiBgTier", 0).coerceIn(0,2)
            style = style.copy(showTrans = sp.getBoolean("showTrans", true),
                showSpectrum = sp.getBoolean("showSpectrum", true), showTonearm = false, showIntroCard = sp.getBoolean("showIntroCard", false), introAudio = sp.getBoolean("introAudio", false), introCardSec = sp.getFloat("introCardSec", HotUpdate.uiInt("introCardSec", 3).toFloat()), introLabel = sp.getString("introLabel", "") ?: "", introTitle = sp.getString("introTitle", "") ?: "", introArtist = sp.getString("introArtist", "") ?: "", introAlbum = sp.getString("introAlbum", "") ?: "", introGenre = sp.getString("introGenre", "") ?: "",
                showIntroDots = sp.getBoolean("showIntroDots", true),
                liquefy = sp.getBoolean("liquefy", false), grain = sp.getBoolean("grain", false),
                watermark = sp.getString("watermark", HotUpdate.uiString("watermark", "@hANDs_dB")) ?: "@hANDs_dB",
                hook = sp.getString("hook", "") ?: "", blur = sp.getFloat("blur", 55f),
                darken = sp.getFloat("darken", 0.45f), fontScale = sp.getFloat("fontScale", 1f),
                layout = sp.getInt("layout", 0), serif = sp.getBoolean("serif", false),
                align = sp.getInt("align", 0), transFirst = sp.getBoolean("transFirst", false),
                aspect = 0, vertical = false, // 画幅/安全框已去掉，固定 16:9
                // 26 (AI MV) tab hidden, not a template: migrate old saves.
                // 37 旧「自动 shader 模板」迁移为背景效果层 + 紫夜卡片骨架
                template = sp.getInt("template", 0).let { if (it == 37) 36 else it }
                    .takeIf { it in 0..25 || it in 27..36 || it in 38..43 } ?: 0,
                aiTemplate = sp.getInt("aiTemplate", 36).let { if (it == 37) 36 else it }
                    .takeIf { it in 0..25 || it in 27..36 } ?: 36,
                bgShader = sp.getBoolean("bgShader", HotUpdate.uiBool("bgEffectDefaultOn", false) || sp.getInt("template", 0) == 37 || sp.getInt("aiTemplate", 36) == 37),
                shaderChoice = sp.getInt("shaderChoice", -1),
                shaderSpeed = sp.getFloat("shaderSpeed", 1f),
                shaderGrain = sp.getFloat("shaderGrain", 0.5f),
                shaderIntensity = sp.getFloat("shaderIntensity", 0.75f),
                autoCoverColor = sp.getBoolean("autoCoverColor", true),
                coverColorStrength = sp.getFloat("coverColorStrength", 0.75f),
                spectrumStyle = sp.getInt("spectrumStyle", 0).coerceIn(0, 7),
                footageTransition = sp.getInt("footageTransition", 0).coerceIn(0, 5), footageSingle = sp.getBoolean("footageSingle", false),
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
    /** AI provider for analysis/copy/MV keywords only, never image generation.
     *  Each provider's key is AES-GCM encrypted with an AndroidKeyStore key,
     *  stored only on this device, and sent only to that provider's official
     *  endpoint (or the custom base URL the user entered). No keys in code. */
    private fun aiKeyFor(providerId: String): String {
        val k = getSecret("ai_key_$providerId")
        return if (k.isNotEmpty()) k
            else if (providerId == "custom") getSecret("ai_api_key") else "" // legacy single key
    }
    private fun aiConfig(): AiConfig {
        val p = aiProvider(aiProviderId)
        if (p.id == "free") return AiConfig("", "", "", "free")
        return AiConfig(aiBaseUrl.ifBlank { p.baseUrl }, aiModel, aiKeyFor(p.id), p.id)
    }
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

    // ---- MeloX-style preview: drag to expand fullscreen, drag down to
    // collapse, finger-tracked and reversible mid-gesture. Tap still
    // toggles play; long-press opens the glass menu. Logic only,自研实现。
    private var pvDownX = 0f; private var pvDownY = 0f; private var pvDownMs = 0L
    private var pvDragging = false; private var pvLastY = 0f; private var pvLastMs = 0L
    private var pvVelY = 0f
    private var gestureHintIdx = 0
    private fun refreshGestureHint() {
        val hint = gestureHintTv ?: return
        val items = listOf(
            "gesture_tap" to "点按：播放 / 暂停",
            "gesture_drag" to "下拖：全屏预览",
            "gesture_long" to "长按或点 ⋯：预览菜单"
        ).filter { !uxSeen(it.first) }
        if (items.isEmpty()) {
            hint.animate().alpha(0f).setDuration(260)
                .withEndAction { hint.visibility = View.GONE }.start()
            return
        }
        val item = items[gestureHintIdx % items.size]
        hint.text = item.second
        if (hint.visibility != View.VISIBLE) {
            hint.visibility = View.VISIBLE; hint.alpha = 0f; hint.translationY = dp(8).toFloat()
            hint.animate().alpha(1f).translationY(0f).setDuration(320)
                .setInterpolator(OvershootInterpolator(0.7f)).start()
        }
        handler.postDelayed({
            if (gestureHintTv === hint && hint.visibility == View.VISIBLE) {
                gestureHintIdx++
                hint.animate().alpha(0f).setDuration(220).withEndAction {
                    if (hint.visibility == View.VISIBLE) { refreshGestureHint()
                        hint.animate().alpha(1f).setDuration(280).start() }
                }.start()
            }
        }, 3000)
    }
    private fun onPreviewTouch(v: View, ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pvDownX = ev.rawX; pvDownY = ev.rawY; pvLastY = ev.rawY
                pvDownMs = SystemClock.uptimeMillis(); pvLastMs = pvDownMs
                pvDragging = false; pvVelY = 0f
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = ev.rawY - pvDownY; val dx = ev.rawX - pvDownX
                if (!pvDragging && abs(dy) > dp(18) && abs(dy) > abs(dx) * 1.4f) {
                    pvDragging = true
                    if (!uxSeen("gesture_drag")) { uxMarkSeen("gesture_drag"); refreshGestureHint() }
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    ensurePreviewOverlay()
                }
                if (pvDragging) {
                    val now = SystemClock.uptimeMillis()
                    val dt = max(1L, now - pvLastMs).toFloat()
                    pvVelY = (ev.rawY - pvLastY) / dt
                    pvLastY = ev.rawY; pvLastMs = now
                    val track = (rootRef?.height ?: 1200) * 0.45f
                    applyPreviewExpand((dy / track).coerceIn(0f, 1f))
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.parent?.requestDisallowInterceptTouchEvent(false)
                if (pvDragging) {
                    pvDragging = false
                    val commit = previewExpandP > TransitionSpec.PREVIEW_COMMIT ||
                        pvVelY > TransitionSpec.PREVIEW_FLING
                    animatePreviewExpand(if (commit && ev.actionMasked == MotionEvent.ACTION_UP) 1f else 0f)
                } else if (ev.actionMasked == MotionEvent.ACTION_UP &&
                    SystemClock.uptimeMillis() - pvDownMs < 450) {
                    if (!uxSeen("gesture_tap")) { uxMarkSeen("gesture_tap"); refreshGestureHint() }
                    Haptics.click(this); togglePlay(); showPreviewProgress()
                }
                return true
            }
        }
        return false
    }

    private fun ensurePreviewOverlay(): FrameLayout? {
        previewOverlayFull?.let { return it }
        val root = rootRef ?: return null
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK); alpha = 0f
            isClickable = true
        }
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "全屏预览，下拖收回，点按播放或暂停"
            previewBmp?.let { setImageBitmap(it); tag = it }
        }
        overlay.addView(img, FrameLayout.LayoutParams(-1, -1))
        val hint = tv("下拖收回 · 长按菜单", 12f, a = 170).apply {
            gravity = Gravity.CENTER
            background = glass(if (dark) Color.rgb(36, 36, 36) else Color.WHITE, 18, 210)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { topMargin = dp(42) }
        }
        overlay.addView(hint)
        var dY = 0f; var lastY = 0f; var lastMs = 0L; var vel = 0f; var dragging = false; var downMs = 0L
        overlay.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dY = ev.rawY; lastY = ev.rawY; vel = 0f; dragging = false
                    downMs = SystemClock.uptimeMillis(); lastMs = downMs; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - dY
                    if (!dragging && dy > dp(16)) dragging = true
                    if (dragging) {
                        val now = SystemClock.uptimeMillis()
                        vel = (ev.rawY - lastY) / max(1L, now - lastMs).toFloat()
                        lastY = ev.rawY; lastMs = now
                        val track = (root.height) * 0.45f
                        applyPreviewExpand((1f - dy / track).coerceIn(0f, 1f))
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        val collapse = previewExpandP < 1f - TransitionSpec.PREVIEW_COMMIT ||
                            vel > TransitionSpec.PREVIEW_FLING
                        animatePreviewExpand(if (collapse) 0f else 1f)
                    } else if (ev.actionMasked == MotionEvent.ACTION_UP &&
                        SystemClock.uptimeMillis() - downMs < 450) {
                        Haptics.click(this); togglePlay()
                    }
                    true
                }
                else -> false
            }
        }
        overlay.setOnLongClickListener { showGlassMenu(); true }
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        previewOverlayFull = overlay; previewFullImg = img
        updatePreview()
        return overlay
    }

    /** p: 0 pinned -> 1 fullscreen. Image scales/translates from the
     *  pinned preview rect toward full frame; backdrop dims in sync. */
    private fun applyPreviewExpand(p: Float) {
        previewExpandP = p.coerceIn(0f, 1f)
        val overlay = previewOverlayFull ?: return
        val img = previewFullImg ?: return
        val root = rootRef ?: return
        val e = TransitionSpec.appleEase.getInterpolation(previewExpandP)
        overlay.alpha = e
        val pv = preview
        var scale0 = 0.82f; var ty0 = -root.height * 0.22f
        if (pv != null && root.width > 0) {
            val pl = IntArray(2); val rl = IntArray(2)
            pv.getLocationOnScreen(pl); root.getLocationOnScreen(rl)
            scale0 = (pv.width.toFloat() / root.width).coerceIn(0.3f, 1f)
            ty0 = (pl[1] - rl[1] + pv.height / 2f) - root.height / 2f
        }
        val sc = scale0 + (1f - scale0) * e
        img.scaleX = sc; img.scaleY = sc
        img.translationY = ty0 * (1f - e)
        img.alpha = 0.55f + 0.45f * e
        if (previewExpandP <= 0f) {
            root.removeView(overlay)
            previewOverlayFull = null; previewFullImg = null
        }
    }

    private fun animatePreviewExpand(to: Float) {
        if (to > 0f) ensurePreviewOverlay()
        if (previewOverlayFull == null) return
        val from = previewExpandP
        ValueAnimator.ofFloat(from, to).apply {
            duration = TransitionSpec.PREVIEW_SETTLE_MS
            interpolator = TransitionSpec.appleEase
            addUpdateListener { applyPreviewExpand(it.animatedValue as Float) }
            start()
        }
        if (to >= 1f) Haptics.selection(this)
    }

    /** Liquid-glass menu (long-press preview): same actions as before,
     *  presented as a floating glass card, pop-in with soft overshoot. */
    private fun showGlassMenu() {
        if (glassMenu != null) return
        val root = rootRef ?: return
        Haptics.click(this)
        val scrim = FrameLayout(this).apply {
            // transparent scrim: popup must not dim/cover the preview
            setBackgroundColor(Color.TRANSPARENT); alpha = 0f; isClickable = true
            setOnClickListener { hideGlassMenu() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = glass(if (dark) Color.rgb(34, 34, 34) else Color.WHITE, 26, 235)
            layoutParams = FrameLayout.LayoutParams(dp(248), -2,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(104) + insetBottomPx }
        }
        uxMarkSeen("gesture_long"); refreshGestureHint()
        card.addView(tv("模板：${templateName()}", 13f, true, 160).apply {
            setPadding(dp(16), dp(10), dp(16), dp(2))
        })
        fun item(label: String, act: () -> Unit) {
            card.addView(tv(label, 15f, true).apply {
                setPadding(dp(16), dp(13), dp(16), dp(13))
                background = inset(16)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
                setOnClickListener { hideGlassMenu(); act() }
            })
        }
        item(if (previewPlaying) "暂停" else "播放") { togglePlay(); showPreviewProgress() }
        item(if (previewOverlayFull != null) "收回预览" else "全屏预览") {
            animatePreviewExpand(if (previewOverlayFull != null) 0f else 1f)
        }
        item("显示进度") { showPreviewProgress() }
        scrim.addView(card)
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        glassMenu = scrim
        card.alpha = 0f; card.scaleX = 0.86f; card.scaleY = 0.86f; card.translationY = dp(18).toFloat()
        scrim.animate().alpha(1f).setDuration(TransitionSpec.MENU_IN_MS).start()
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(TransitionSpec.MENU_IN_MS)
            .setInterpolator(TransitionSpec.softOvershoot).start()
    }

    private fun hideGlassMenu() {
        val menu = glassMenu ?: return
        glassMenu = null
        menu.animate().alpha(0f).setDuration(TransitionSpec.MENU_OUT_MS)
            .withEndAction { rootRef?.removeView(menu) }.start()
    }

    private fun buildUi(animate: Boolean = false, preserveScroll: Boolean = true) {
        saveSettings()
        val savedScroll = if (preserveScroll) (scrollView?.scrollY ?: 0) else 0
        // Edge-to-edge: without decorFits=false the decor consumes insets
        // and systemWindowInsetTop arrives as 0 on device (status-bar
        // adaptation silently did nothing). Bars go transparent, app bg
        // shows through, and we pad by the real insets ourselves.
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
        if (!dark) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        if (insetTopPx < 0) insetTopPx = statusBarFallbackPx()
        val root = FrameLayout(this).apply { setBackgroundColor(bg) }
        rootRef = root; previewOverlayFull = null; previewFullImg = null; previewExpandP = 0f; glassMenu = null
        val bgView = BgView(this, bg, accent, dark)
        root.addView(bgView, FrameLayout.LayoutParams(-1, -1))
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        // Apply real insets: preview sits below status bar, nav/export
        // clear the gesture/nav bar, scroll content starts below preview.
        root.setOnApplyWindowInsetsListener { _, insets ->
            insetTopPx = insets.systemWindowInsetTop
            insetBottomPx = insets.systemWindowInsetBottom
            previewWrap?.let { wrap ->
                (wrap.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                    lp.topMargin = insetTopPx + dp(12); wrap.layoutParams = lp
                }
            }
            navWrapRef?.setPadding(0, 0, 0, insetBottomPx)
            exportFabRef?.let { fab ->
                (fab.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                    lp.bottomMargin = dp(97) + insetBottomPx; fab.layoutParams = lp
                }
            }
            if (tab == 0 && previewSticky && ::content.isInitialized) {
                val fh = previewWrap?.layoutParams?.height ?: 0
                if (fh > 0) content.setPadding(dp(16),
                    insetTopPx + dp(12) + fh + dp(12), dp(16), content.paddingBottom)
            } else if (::content.isInitialized) {
                content.setPadding(dp(16), insetTopPx + dp(24), dp(16), content.paddingBottom)
            }
            insets
        }
        // 重建不重置隐藏状态：隐藏中触发的 rebuild 不能把底栏弹回来，
        // 新底栏在创建处按 navHidden 直接落位（无动画、不跳）。
        exportFabRef = null
        val scroll = SmoothScrollView(this).apply {
            scrollView = this
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), insetTopPx + dp(24), dp(16), if (tab == 0) dp(188) else dp(124)) }
        scroll.addView(content); main.addView(scroll); root.addView(main)
        attachNavAutoHide(scroll)

        val pageTitles = listOf("生成", "歌单", "封面", "社区", "我的设置")
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(tv("hANDs#dB", 13f, true).apply {
            setTextColor(accent); letterSpacing = 0.14f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        content.addView(topRow)
        content.addView(tv(pageTitles[tab], 32f, true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        })
        statusTv = tv(statusText(), 13f, a = 130).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        }
        content.addView(statusTv)
        content.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(24)) })

        var stickyTopPad = dp(18)
        if (tab == 0) { // pinned preview on 生成 tab
            // Pinned preview: video at original size fixed to the top while
            // controls scroll underneath. Progress bar is an embedded overlay
            // inside the video: tap video shows it, idle auto-hides, drag seeks.
            val (fw, fh) = frameSize()
            preview = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = null // transparent around video, no black block
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) =
                        o.setRoundRect(0, 0, v.width, v.height, dp(20).toFloat())
                }
                clipToOutline = true; elevation = 0f
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                contentDescription = "视频预览，点按播放或暂停并显示进度"
                setOnTouchListener { v, ev -> onPreviewTouch(v, ev) }
                setOnLongClickListener { showGlassMenu(); true }
            }
            previewProgress = PreviewProgressView(this).apply {
                visibility = View.INVISIBLE; alpha = 0f
                onSeek = { frac ->
                    val r = trimRangeNow()
                    if (r.duration > 0) {
                        playTime = r.start + frac * r.duration
                        if (frac * r.duration < 0.3 && introDurPreview() > 0 &&
                            !effectiveStyle().introAudio) {
                            // scrubbed back to the top: re-arm intro
                            playTime = r.start; introActive = true; introElapsed = 0.0
                            try { player?.pause() } catch (_: Exception) { }
                            player?.seekTo((r.start * 1000).toInt())
                            if (previewPlaying || (player?.let { try { it.isPlaying } catch (_: Exception) { false } } == true))
                                previewPlaying = true
                        } else {
                            introActive = false
                            player?.seekTo((playTime * 1000).toInt())
                        }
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
                setBackgroundColor(Color.TRANSPARENT)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) =
                        o.setRoundRect(0, 0, v.width, v.height, dp(20).toFloat())
                }
                clipToOutline = true; elevation = 0f
            }
            previewWrap = wrap
            wrap.addView(preview, FrameLayout.LayoutParams(fw, fh))
            wrap.addView(previewProgress, FrameLayout.LayoutParams(-1, dp(28)).apply {
                gravity = Gravity.BOTTOM; leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(6)
            })
            // ⋯ 兜底按钮：点按等同长按开玻璃菜单，不会长按也能进
            wrap.addView(tv("⋯", 20f, true).apply {
                gravity = Gravity.CENTER
                background = glass(if (dark) Color.rgb(44, 44, 48) else Color.WHITE, 18, 215)
                contentDescription = "预览菜单"
                layoutParams = FrameLayout.LayoutParams(dp(40), dp(40),
                    Gravity.TOP or Gravity.END).apply { topMargin = dp(10); rightMargin = dp(10) }
                pressAnim(this)
                setOnClickListener { haptic(); uxMarkSeen("gesture_long"); refreshGestureHint(); showGlassMenu() }
            })
            // 首次手势轮换提示：做过对应手势即停该项，全部做过永久消失
            gestureHintTv = tv("", 12.5f, true).apply {
                gravity = Gravity.CENTER
                background = glass(if (dark) Color.rgb(36, 36, 36) else Color.WHITE, 18, 215)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                layoutParams = FrameLayout.LayoutParams(-2, -2,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(42) }
                visibility = View.GONE
            }
            wrap.addView(gestureHintTv)
            if (previewSticky) {
                // Floating overlay pinned below the status bar. The gaps
                // around the video (sides/top/bottom) are transparent:
                // scrolling content shows through them, no black block.
                // Content top padding reserves the preview's space so the
                // title starts below it and only scrolls under on purpose.
                wrap.layoutParams = FrameLayout.LayoutParams(fw, fh,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = insetTopPx + dp(12)
                }
                root.addView(wrap)
                stickyTopPad = insetTopPx + dp(12) + fh + dp(12)
            } else {
                wrap.layoutParams = LinearLayout.LayoutParams(fw, fh).apply {
                    gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16)
                }
                content.addView(wrap)
                stickyTopPad = insetTopPx + dp(18)
            }
            content.setPadding(dp(16), stickyTopPad, dp(16), dp(188)) // clear nav + thumb export button
            playBtn = null; timeTv = null; previewWave = null
            wrap.post { refreshGestureHint() }
            if (song.title.isNotEmpty()) wrap.post { showPreviewProgress() }
        } else {
            preview = null; previewWrap = null; previewProgress = null
            playBtn = null; timeTv = null; previewWave = null
        }

        currentStickyTopPad = stickyTopPad
        when (tab) { 0 -> tabGenerate(false); 1 -> tabPlaylist(); 2 -> tabCover(); 3 -> tabCommunity(); else -> tabSettings() }

        // Five-tab bottom nav (flat solid + hairline, never auto-hides).
        val navWrap = FrameLayout(this).apply {
            setBackgroundColor(bg)
            setPadding(0, 0, 0, insetBottomPx)
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        }
        val navCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        navCol.addView(hairline().apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        })
        val navTabs = listOf(0, 1, 3, 4) // 封面栏隐藏，入口在生成页
        navCol.addView(NavView(this, listOf("生成", "歌单", "社区", "我的"),
            navTabs.indexOf(tab).coerceAtLeast(0),
            accent, textC, badgeIndex = if (hasUnreadAnnounce()) 2 else -1,
            icons = listOf(0, 1, 3, 4)) { i ->
            val target = navTabs[i]
            if (target != tab) goPage(target)
        })
        navWrap.addView(navCol)
        if (navHidden) {
            navWrap.translationY = dp(110).toFloat(); navWrap.alpha = 0f
            navWrap.visibility = View.INVISIBLE
        }
        navWrapRef = navWrap
        root.addView(navWrap)
        // Thumb-zone export button （生成 tab only): floating flat pill in the
        // bottom-right thumb arc, above the nav. Tap pops the original
        // export panel as a bottom sheet.
        if (tab == 0) {
            val exportFab = Button(this).apply {
                text = "⤓ 导出"; isAllCaps = false; textSize = 17f
                minHeight = dp(56); minWidth = dp(132)
                background = GlassDrawable(accent, dp(28).toFloat(),
                    Color.TRANSPARENT, Color.TRANSPARENT)
                setTextColor(ColorLib.onColor(accent))
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                stateListAnimator = null; elevation = 0f
                contentDescription = "导出，打开导出面板"
                layoutParams = FrameLayout.LayoutParams(-2, dp(56),
                    Gravity.BOTTOM or Gravity.END).apply {
                    rightMargin = dp(16); bottomMargin = dp(97) + insetBottomPx
                }
                pressAnim(this)
                setOnClickListener { haptic(); showExportSheet() }
            }
            exportFabRef = exportFab
            root.addView(exportFab)
            if (navHidden) {
                // 底栏隐藏时导出小药丸常驻（收缩态），不随底栏消失
                exportFab.post {
                    exportFab.pivotX = exportFab.width.toFloat()
                    exportFab.pivotY = exportFab.height.toFloat()
                    exportFab.scaleX = 0.78f; exportFab.scaleY = 0.78f
                }
            } else {
                exportFab.alpha = 0f; exportFab.translationY = dp(16).toFloat()
                exportFab.animate().alpha(1f).translationY(0f).setDuration(340)
                    .setInterpolator(DecelerateInterpolator(1.6f)).start()
            }
        }
        // adjustNothing: IME overlays without resizing/moving the bottom nav.
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        setContentView(root)
        root.requestApplyInsets()
        if (animate) {
            // Direction-aware lightweight entrance: slide from the side the
            // tab came from + staggered card rise (first 8 children only,
            // transform/alpha only — no layout, no full-screen refresh).
            val dir = if (tab >= prevTab) 1f else -1f
            content.alpha = 0.35f
            content.translationX = dir * dp(22).toFloat()
            content.translationY = dp(6).toFloat()
            content.animate().alpha(1f).translationX(0f).translationY(0f).setDuration(340)
                .setInterpolator(Flubber.outQuint).start()
            for (ci in 0 until minOf(content.childCount, 10)) {
                val child = content.getChildAt(ci)
                child.alpha = 0f; child.translationY = dp(14).toFloat()
                child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(ci * 26L).setDuration(360)
                    .setInterpolator(Flubber.outQuint).start()
            }
            preview?.apply {
                alpha = 0.4f; scaleX = 0.985f; scaleY = 0.985f
                animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(360)
                    .setInterpolator(OvershootInterpolator(0.7f)).start()
            }
        }
        updatePreview(); refreshPlayUi(); ensureFrameLoop()
        if (savedScroll > 0) {
            // Restore before the first frame is drawn: post{} lands after
            // layout, so the page flashed at the top then jumped down.
            scroll.viewTreeObserver.addOnPreDrawListener(
                object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        scroll.viewTreeObserver.removeOnPreDrawListener(this)
                        scroll.scrollTo(0, savedScroll)
                        return true
                    }
                })
        }
    }
    private fun statusText(): String = when {
        tab == 0 && song.title.isEmpty() -> "粘贴链接、搜索或上传，先选一首歌"
        song.title.isNotEmpty() -> "${song.title} - ${song.artist} · 歌词 ${song.cues.size} 行 · $transSource"
        tab == 1 -> "粘贴公开歌单链接，点一首直接生成"
        tab == 2 -> "封面生成，横竖三种尺寸保存"
        tab == 3 -> "社区 · 聊天室 / 讨论"
        else -> ""
    }

    private fun tabGenerate(aiMv: Boolean) {
        section(content, "s1", "歌曲", if (song.title.isEmpty()) "未生成" else song.title) { c ->
            // 单输入框合并（军团产出方案整合）：歌名/歌手/链接/口令一个框，
            // 芯片显示识别模式可点切换纠正，主按钮随模式变形。
            fun applySong(s: Song) {
                song = s; style = style.copy(footageImages = emptyList(), footageCredits = emptyList())
                resetTrim()
                playTime = max(0.0, (s.cues.firstOrNull()?.t ?: 0.0) - 2.0)
                previewPlaying = previewAutoplay; previewLastMs = SystemClock.elapsedRealtime()
                                transSource = transCoverage(s)
                status("已生成：${s.title} - ${s.artist}，歌词 ${s.cues.size} 行 · $transSource" +
                    if (s.sameNameCandidates.size > 1) " · 同名歌手 ${s.sameNameCandidates.size} 位，点入口可换" else "")
                buildUi()
                reattachDownloadedAudio(s)
            }
            mergedSongInput(c) { s2 -> applySong(s2) }
            if (song.sameNameCandidates.size > 1) sameNameEntry(c)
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
                    pcm = null; envelope = null; audioFeatures = null; audioName = ""; loadedAudioPath = ""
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
            c.addView(tv("音频可本地上传，也可在上面搜到后直接下载载入。${transCoverage(song)}", 12f, a = 150))
            if (song.title.isNotEmpty()) {
                c.addView(fieldLabel("歌名 / 歌手 / 专辑"))
                val titleEt = input("歌名", song.title)
                val artistEt = input("歌手", song.artist)
                val albumEt = input("专辑（可空）", song.album)
                songTitleEt = titleEt; songArtistEt = artistEt; songAlbumEt = albumEt
                c.addView(titleEt); c.addView(artistEt); c.addView(albumEt)
                c.addView(smallBtn("应用歌名歌手专辑") {
                    song = song.copy(title = titleEt.text.toString().trim(),
                        artist = artistEt.text.toString().trim(), album = albumEt.text.toString().trim())
                    buildUi()
                })
            }
        }

        section(content, "s3", "版式",
            "${templateName()} · 片头${if (listOf(style.introLabel, style.introTitle, style.introArtist, style.introAlbum, style.introGenre).any { it.isNotBlank() }) "已设" else "未设"}") { c ->
            if (aiMv) {
                c.addView(fieldLabel("AI 全自动生成"))
                aiTemplateEntry(c)
                c.addView(tv("一套固定模板，全自动生成：背景动画按每句歌词意境切场景色调与元素、按曲风能量控制推镜/涟漪/辉光，转场卡底鼓；左上歌名、右上 BPM、右侧计数随拍跳变、中文大字幕逐句卡点高亮、底部三组分频 dB HUD + 波形段落线。离线程序化动画，不用等找图。选歌、传音频，点下面一键生成，预览满意直接导出（默认 2K60）。", 13.5f, a = 190))
                c.addView(btn("✦ 一键全自动生成", true) {
                    if (song.title.isEmpty() && song.cues.isEmpty())
                        status("先在第 1 步粘链接生成歌曲，再传本地音频")
                    else {
                        val topAnim = animLibraryRanked(song).firstOrNull()
                        style = style.copy(animEffect = (topAnim?.first?.state ?: 0) + 1,
                            aspect = 0, vertical = false,
                            showTrans = true, showSpectrum = true, footageStyle = "AI 全自动")
                        res = 1440; fps = 60; saveSettings(); buildUi(); transitionPreview()
                        status("版式已套用（${aiTemplateName()}）：≈${seaEstBpm(song)} BPM · 预览中" +
                            if (aiBgMode == 0) "，程序化背景，满意点导出" else "，AI 背景生成中…")
                        if (aiBgMode > 0) startAiBgPipeline()
                    }
                })
                c.addView(tv("每首歌变的只有背景动画与数值/字幕内容，版式固定。实景配图已下线。", 12f, a = 140))
            } else {
                c.addView(fieldLabel("版式"))
                segmented(c, listOf("大封面", "黑胶", "居中字幕"), style.layout) { style = style.copy(layout = it) }
                templateEntry(c)
            }
            // 背景与视频模板同级，排在模板下面，点开弹 sheet（同模板款）
            pickerEntry(c, "◍", "背景",
                if (style.bgShader) (animLibraryAll().firstOrNull { it.id == style.shaderChoice }
                    ?.name?.substringBefore("·") ?: "效果素材") else "模板自带") { valueTv ->
                lateinit var refill: () -> Unit
                showPickerSheet("背景", 0.72f, scrollContent = false) { box ->
                    refill = {
                        box.removeAllViews()
                        bgSecondarySection(box, aiMv, rebuild = { refill() },
                            onChanged = { name -> valueTv.text = name },
                            fillHeight = true)
                        box.alpha = 0f; box.translationY = dp(10).toFloat()
                        box.animate().alpha(1f).translationY(0f).setDuration(300)
                            .setInterpolator(DecelerateInterpolator(1.8f)).start()
                    }
                    refill()
                }
            }
            fontEntry(c)
            spectrumEntry(c)
            c.addView(fieldLabel("对齐 / 翻译"))
            segmented(c, listOf("左对齐", "居中", "右对齐"), style.align) { style = style.copy(align = it) }
            segmented(c, listOf("原文为主", "译文为主"), if (style.transFirst) 1 else 0) { style = style.copy(transFirst = it == 1) }
            slider(c, "歌词字号", style.fontScale, 0.7f, 1.5f, { "%.0f%%".format(it * 100) }) { style = style.copy(fontScale = it) }
            c.addView(fieldLabel("画面元素"))
            val introEntryBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (style.showIntroCard) View.VISIBLE else View.GONE
            }
            elementTiles(c, listOf(
                Triple("译", "翻译", style.showTrans to { v: Boolean -> style = style.copy(showTrans = v) }),
                Triple("字", "逐字", style.karaoke to { v: Boolean -> style = style.copy(karaoke = v) }),
                Triple("≋", "频谱", style.showSpectrum to { v: Boolean -> style = style.copy(showSpectrum = v) }),
                Triple("…", "前奏点", style.showIntroDots to { v: Boolean -> style = style.copy(showIntroDots = v) }),
                Triple("▣", "片头", style.showIntroCard to { v: Boolean ->
                    style = style.copy(showIntroCard = v); saveSettings()
                    introEntryBox.visibility = if (v) View.VISIBLE else View.GONE
                    introEntryBox.alpha = 0f; introEntryBox.translationY = dp(10).toFloat()
                    introEntryBox.animate().alpha(1f).translationY(0f).setDuration(300)
                        .setInterpolator(DecelerateInterpolator(1.8f)).start()
                }),
                Triple("◍", "液化", style.liquefy to { v: Boolean -> style = style.copy(liquefy = v) }),
                Triple("✦", "胶片", style.grain to { v: Boolean -> style = style.copy(grain = v) }),
                Triple("♫", "音量", normalize to { v: Boolean -> setLoudnessTier(if (v) LoudnessTier.STREAMING else LoudnessTier.OFF) }),
                Triple("◐", "淡入淡出", fade to { v: Boolean -> fade = v })
            ))
            // 片头设置收进入口，点开弹 sheet，不再平铺；片头开启后才显示
            c.addView(introEntryBox)
            introEntryView = introEntryBox
            pickerEntry(introEntryBox, "▣", "片头设置",
                if (style.showIntroCard) "开 · ${"%.1f".format(style.introCardSec)} 秒" else "关") { valueTv ->
                var dlg: Dialog? = null
                dlg = showPickerSheet("片头设置", 0.72f) { box ->
                    switchRow(box, "片头", style.showIntroCard) { v ->
                        style = style.copy(showIntroCard = v); saveSettings(); updatePreview()
                        valueTv.text = if (v) "开 · ${"%.1f".format(style.introCardSec)} 秒" else "关"
                        introEntryBox.visibility = if (v) View.VISIBLE else View.GONE
                    }
        slider(box, "片头时长", style.introCardSec, 1f, 6f, { "%.1f 秒".format(it) }) { style = style.copy(introCardSec = it) }
        switchRow(box, "片头带音频（关=静音片头后起歌）", style.introAudio) { v ->
            style = style.copy(introAudio = v); saveSettings()
            if (v) { introActive = false; introElapsed = 0.0 }
        }
        // 片头文字可编辑: 留空跟随歌曲 (标识留空=每日推歌), 封面在片头卡片
        val introLabelEt = input("片头标识（留空=每日推歌）", style.introLabel)
        val introTitleEt = input("片头歌名（留空跟随歌曲）", style.introTitle)
        val introArtistEt = input("片头歌手（留空跟随歌曲）", style.introArtist)
        val introAlbumEt = input("片头专辑名（留空跟随歌曲）", style.introAlbum)
        val introGenreEt = input("片头曲风风格（留空不显示，如 日式摇滚）", style.introGenre)
        box.addView(fieldLabel("片头文字（标识 / 歌名 / 歌手 / 专辑 / 曲风）"))
        box.addView(introLabelEt); box.addView(introTitleEt); box.addView(introArtistEt); box.addView(introAlbumEt); box.addView(introGenreEt)
        box.addView(smallBtn("应用片头文字") {
            style = style.copy(introLabel = introLabelEt.text.toString().trim(),
                introTitle = introTitleEt.text.toString().trim(),
                introArtist = introArtistEt.text.toString().trim(),
                introAlbum = introAlbumEt.text.toString().trim(),
                introGenre = introGenreEt.text.toString().trim())
            saveSettings(); updatePreview(); status("片头文字已应用"); dlg?.dismiss()
        })
        slider(box, "片头淡入", fadeInSec, 0f, 3f, { "%.1f 秒".format(it) }) { fadeInSec = it }
        slider(box, "片尾淡出", fadeOutSec, 0f, 4f, { "%.1f 秒".format(it) }) { fadeOutSec = it }
                }
                dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                dlg.setOnDismissListener {
                    valueTv.text = if (style.showIntroCard)
                        "开 · ${"%.1f".format(style.introCardSec)} 秒" else "关"
                    introEntryBox.visibility =
                        if (style.showIntroCard) View.VISIBLE else View.GONE
                }
            }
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

        section(content, "s2", "对齐", if (pcm == null) "未上传音频" else "偏移 ${"%.2f".format(offset)}s · ${listOf("tiny", "base", "small")[whisperTier.coerceIn(0, 2)]}") { c ->
            wave = WaveView(this).apply {
                env = envelope; duration = pcm?.duration ?: song.duration
                cueTimes = song.cues.map { it.t + offset }; accent = this@MainActivity.accent; fg = textC
                layoutParams = LinearLayout.LayoutParams(-1, dp(72))
                background = inset(14)
                onSeek = { t ->
                    val r = trimRangeNow()
                    if (t <= r.start + 0.3 && introDurPreview() > 0 && !effectiveStyle().introAudio) {
                        playTime = r.start; introActive = true; introElapsed = 0.0
                        try { player?.pause() } catch (_: Exception) { }
                        player?.seekTo((r.start * 1000).toInt())
                    } else { introActive = false; player?.seekTo((t * 1000).toInt()); playTime = t }
                    updatePreview(); invalidate() }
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
            // 批次B·逐字打点 + Enhanced LRC 导出（原地更新进度，不整页刷新）
            val wordTapRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            wordTapRow.addView(smallBtn(if (tapSession != null) "退出逐字打点" else "逐字打点") {
                tapSession = if (tapSession != null) null
                    else if (song.cues.isEmpty()) { status("没有歌词"); null }
                    else TapSyncSession(song.cues, TapSyncMode.WORD)
                if (tapSession != null) status("播放后跟着唱，逐字点下面大按钮")
                buildUi()
            })
            wordTapRow.addView(smallBtn("导出逐字 LRC") {
                saveText(exportEnhancedLrc(trimmedSongNow().cues, 0.0, song.title, song.artist),
                    "${song.title.ifEmpty { "lyrics" }}-enhanced.lrc")
            })
            c.addView(wordTapRow)
            tapSession?.let { sess ->
                val progTv = tv(sess.progressText(), 14f, true); c.addView(progTv)
                val tapBtn = btn("这个字开始了", true) {
                    haptic(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (sess.tap(playTime)) {
                        tapSession = null; cachedTrimSong = null
                        status("逐字打点完成，可导出逐字 LRC"); buildUi()
                    } else { progTv.text = sess.progressText(); updatePreview() }
                }
                tapBtn.layoutParams = LinearLayout.LayoutParams(-1, dp(72)).apply { topMargin = dp(8) }
                c.addView(tapBtn)
                val r3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                r3.addView(smallBtn("跳过字") {
                    if (sess.skip()) { tapSession = null; cachedTrimSong = null; status("逐字打点完成"); buildUi() }
                    else progTv.text = sess.progressText()
                })
                r3.addView(smallBtn("撤销") { sess.undo(); progTv.text = sess.progressText(); updatePreview() })
                r3.addView(smallBtn("重来") { sess.reset(); progTv.text = sess.progressText(); updatePreview() })
                c.addView(r3)
            }
            slider(c, "歌词偏移", offset, -3f, 3f, { "%.2fs".format(it) }) { offset = it }
            val fine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((i, pair) in listOf("-0.5" to -0.5f, "-0.1" to -0.1f, "+0.1" to 0.1f, "+0.5" to 0.5f).withIndex()) {
                val (label, d) = pair
                fine.addView(smallBtn(label) {
                    offset += d; status("偏移 ${"%.2f".format(offset)}s"); updatePreview()
                }.apply {
                    setPadding(dp(4), 0, dp(4), 0)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                        topMargin = dp(8); if (i < 3) rightMargin = dp(8)
                    }
                })
            }
            c.addView(fine)
            c.addView(smallBtn("重新自动矫正") {
                val p = pcm
                if (p == null) status("先上传音频")
                else thread { offset = 0f; val msg = alignCues(song.cues, p); runOnUiThread { status(msg); buildUi() } }
            })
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
            imp.addView(smallBtn("导出 SRT") { saveText(exportSRT(trimmedSongNow().cues, 0.0, trimRangeNow().duration), "${song.title.ifEmpty { "lyrics" }}.srt") })
            imp.addView(smallBtn("导出 LRC") { saveText(exportLRC(trimmedSongNow().cues, 0.0), "${song.title.ifEmpty { "lyrics" }}.lrc") })
            c.addView(imp)
        }


    }

    /** Original export panel, now a bottom sheet popped from the thumb-zone
     *  export button. Same controls as before: trim, quality/fps, bitrates,
     *  loudness, loudest-10s, preflight, generate, other exports. */
    private fun showExportSheet() {
        if (exportSheet?.isShowing == true) return
        lateinit var dialog: Dialog
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(24))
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
        head.addView(tv("导出", 19f, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        head.addView(tv("${resLabel()} ${fps}fps · ${videoBitrateLabel()}码率", 13f, a = 150).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10) }
        })
        head.addView(tv("完成", 14.5f, true).apply {
            gravity = Gravity.CENTER; background = inset(18)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { haptic(); dialog.dismiss() }
        })
        sheet.addView(head)
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        exportBody(inner)
        val scroll = SmoothScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            // cap below the preview; export controls scroll inside
            layoutParams = LinearLayout.LayoutParams(-1,
                min((resources.displayMetrics.heightPixels * 0.72f).toInt(),
                    sheetMaxHeightPx() - dp(97)).coerceAtLeast(dp(160)))
        }
        scroll.addView(inner); sheet.addView(scroll)
        dialog = Dialog(this).apply {
            setContentView(sheet)
            setCanceledOnTouchOutside(true)
            setOnDismissListener { if (exportSheet === this) exportSheet = null }
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM)
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
                setDimAmount(sheetDimAmount(0.32f))
                attributes = attributes.apply { y = dp(16) }
            }
        }
        sheet.layoutParams = FrameLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16); rightMargin = dp(16)
        }
        exportSheet = dialog
        dialog.show()
        sheet.alpha = 0f; sheet.translationY = dp(64).toFloat()
        sheet.animate().alpha(1f).translationY(0f).setDuration(340)
            .setInterpolator(OvershootInterpolator(0.55f)).start()
    }

    private fun exportBody(c: LinearLayout) {
            c.addView(tv(
                if (song.title.isEmpty()) "先选一首歌，再回来导出。"
                else if (pcm == null) "还没有音频：可以先导出无声视频，或上传音频再导出带声音的。"
                else "音频已就绪，导出带声音的完整视频。", 13.5f, a = 170))
            // Export spec switching is in-place only: the segmented thumb slides
            // (nonlinear), the header summary pulses, and the estimate numbers
            // roll to the new values. Never rebuild the page for a spec change —
            // that killed the thumb animation and flashed the whole screen.
            var shownMbps = estVideoMbps()
            var shownMbMin = shownMbps * 60 / 8 + estAudioKbps() * 60 / 8000.0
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
                val targetMbMin = targetMbps * 60 / 8 + estAudioKbps() * 60 / 8000.0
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
            // ✂ Trim first and prominent: editor timeline with big handles.
            c.addView(tv("✂ 剪切", 19f, true).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }
            })
            val trimTv = tv(trimSummaryText(), 15f, true)
            trimSummaryTv = trimTv; c.addView(trimTv)
            c.addView(tv("拖两端把手剪，拖中间整段移动，点空白处跳转。剪掉的段落不进视频，歌词自动删对应句，预览只播保留段。",
                12.5f, a = 145))
            val tl = TrimTimelineView(this).apply {
                layoutParams = LinearLayout.LayoutParams(-1, dp(104))
                    .apply { topMargin = dp(10); bottomMargin = dp(4) }
                contentDescription = "剪切时间轴，拖动两端把手"
                onTrim = { a, b -> applyTrim(a, b) }
                onSeek = { t ->
                    playTime = t
                    player?.seekTo((t * 1000).toInt())
                    refreshPlayUi(); updatePreview()
                }
            }
            trimTimeline = tl; c.addView(tl); refreshTrimSummary()
            segmented(c, listOf("全曲", "15 秒", "30 秒", "60 秒", "自定义"),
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
            }
            val trimBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            trimBtns.addView(smallBtn("从当前设开始") { applyTrim(playTime, trimRangeNow().end) })
            trimBtns.addView(smallBtn("到当前设结束") { applyTrim(trimRangeNow().start, playTime) })
            trimBtns.addView(smallBtn("重置全曲") { applyTrim(0.0, 0.0) })
            c.addView(trimBtns)
            c.addView(fieldLabel("画质 / 帧率"))
            segmented(c, listOf("720p", "1080p", "2K", "4K"), listOf(720,1080,1440,2160).indexOf(res).coerceAtLeast(0)) {
                res = listOf(720,1080,1440,2160)[it]; refreshExportSpec()
            }
            segmented(c, listOf("30fps", "60fps", "120fps高帧率"), listOf(30, 60, 120).indexOf(fps).let { if (it < 0) 1 else it }) {
                fps = listOf(30, 60, 120)[it]; refreshExportSpec()
            }
            c.addView(tv("高帧率走硬件编码加速；设备不支持 120fps 时自动降到 60/30，不会导出失败。", 12f, a = 145))
            c.addView(fieldLabel("视频码率"))
            segmented(c, listOf("流畅", "主流", "高码率", "极致"), videoBitrateTier) {
                videoBitrateTier = it; refreshExportSpec()
            }
            c.addView(estTv)
            c.addView(fieldLabel("音频码率"))
            segmented(c, listOf("192k", "256k", "320k", "源音质"), listOf(192,256,320,0).indexOf(audioBitrateKbps).let { if (it < 0) 2 else it }) {
                audioBitrateKbps = listOf(192,256,320,0)[it]; refreshExportSpec()
            }
            c.addView(tv("320k 拉满；源音质更高（如无损）时不降，最高跟到 512k。", 12f, a = 145))
            c.addView(fieldLabel("母带响度 LUFS"))
            segmented(c, listOf("原音量", "-23", "-16", "-14", "-11"), loudnessTier.ordinal) {
                setLoudnessTier(LoudnessTier.values()[it])
            }
            // 批次B·最响10秒快速预览 + 导出预检（结果原地显示）
            val preflightTv = tv("", 12.5f, a = 170)
            val batchBRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            batchBRow.addView(smallBtn("▶ 最响 10 秒") { previewLoudest10s() })
            batchBRow.addView(smallBtn("导出预检") {
                preflightTv.text = currentPreflight().summary()
                preflightTv.alpha = 0f; preflightTv.animate().alpha(1f).setDuration(280)
                    .setInterpolator(DecelerateInterpolator(1.6f)).start()
            })
            c.addView(batchBRow); c.addView(preflightTv)
            c.addView(btn("⤓  生成视频并保存", true) { exportSheet?.dismiss(); exportWithPreflight() })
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

    // ---- 批次B helpers: 预检 / 最响10秒 / 批量导出 ----
    private fun currentPreflight(): PreflightReport {
        val (w, h) = when (style.aspect) {
            1, 3 -> res to (res * 16 / 9); 2 -> (res * 2 / 3) to (res * 2 / 3)
            else -> (res * 16 / 9) to res
        }
        val dur = trimRangeNow().duration +
            introPrependSec(trimmedSongNow(), effectiveStyle())
        return runExportPreflight(this, trimmedSongNow(), effectiveStyle(),
            w / 2 * 2, h / 2 * 2, fps, videoBitrateTier, estAudioKbps(),
            dur, hasAudio = pcm != null)
    }
    private fun exportWithPreflight() {
        if (song.title.isEmpty()) { exportVideo(); return }
        val report = currentPreflight()
        if (report.okToExport) {
            if (report.warnings.isNotEmpty())
                status("预检提醒 ${report.warnings.size} 条：${report.warnings.first().message}")
            exportVideo(); return
        }
        AlertDialog.Builder(this).setTitle("导出预检未通过")
            .setMessage(report.summary())
            .setPositiveButton("仍要导出") { _, _ -> exportVideo() }
            .setNegativeButton("取消", null).show()
    }
    private fun previewLoudest10s() {
        val env = envelope ?: pcm?.envelope()?.also { envelope = it }
        if (env == null) { status("先上传音频，才能找最响段"); return }
        val win = loudestWindow(env, 10.0)?.let {
            snapWindowToCues(it, song.cues.map { c -> Cue(c.t + offset, c.en) })
        } ?: run { status("音频太短"); return }
        val r = trimRangeNow()
        if (isTrimmed() && (win.start < r.start - 0.05 || win.start >= r.end)) {
            status("${win.label()}，在剪切范围外，先重置全曲再预览"); return
        }
        introActive = false; playTime = win.start
        player?.seekTo((win.start * 1000).toInt())
        try { player?.start() } catch (e: Exception) { }
        previewPlaying = true; previewLastMs = SystemClock.elapsedRealtime()
        ensureFrameLoop(); refreshPlayUi(); updatePreview()
        status("▶ ${win.label()}，10 秒后自动停")
        val token = ++loudPreviewToken
        handler.postDelayed({
            if (token == loudPreviewToken) {
                player?.let { if (it.isPlaying) it.pause() }
                previewPlaying = false; refreshPlayUi()
            }
        }, (win.duration * 1000).toLong())
    }
    private fun startBatchExport(progressTv: TextView) {
        if (batchCancelled != null) { status("批量导出进行中"); return }
        if (playlistTracks.isEmpty()) { status("先导入歌单"); return }
        val config = BatchExportConfig(style = effectiveStyle(), res = res, fps = fps,
            videoBitrateTier = videoBitrateTier, audioKbps = estAudioKbps(),
            normalize = normalize,
            fadeInSec = if (fade) fadeInSec.toDouble() else 0.0,
            fadeOutSec = if (fade) fadeOutSec.toDouble() else 0.0)
        val plan = planBatch(this, playlistTracks, config)
        if (plan.withAudio == 0) {
            progressTv.text = plan.summary() + "\n没有一首有本地音频：先去搜索下载下好再批量导出"
            status("批量导出：本地无音频"); return
        }
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        batchCancelled = cancelled
        progressTv.text = plan.summary() + "\n开始批量导出（套当前模板 ${templateName()}）…"
        var lastShown = ""
        thread {
            val result = runBatchExport(this, playlistTracks, config, cancelled,
                save = { f, name -> saveToDownloads(f, name, "video/mp4") }
            ) { i, total, item, frac ->
                val line = "批量导出 ${i + 1}/$total · ${item.track.title} · " +
                    when (item.state) {
                        BatchState.RUNNING -> "${item.message} ${(frac * 100).toInt()}%"
                        BatchState.DONE -> "✓ ${item.message}"
                        BatchState.FAILED -> "✕ ${item.message}"
                        BatchState.SKIPPED -> "跳过：${item.message}"
                        BatchState.QUEUED -> "排队"
                    }
                if (line != lastShown) { lastShown = line
                    runOnUiThread { progressTv.text = line } }
            }
            runOnUiThread {
                batchCancelled = null
                progressTv.text = result.summary() + "\n" + result.items
                    .filter { it.state == BatchState.FAILED }
                    .joinToString("\n") { "✕ ${it.track.title}：${it.message}" }
                status(result.summary())
            }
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
        val stageTv = tv(ExportStage.PREPARE.label, 12f, a = 120).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        }
        sheet.addView(stageTv)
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
                setDimAmount(sheetDimAmount(0.45f)); attributes = attributes.apply { y = dp(16) }
            }
        }
        sheet.layoutParams = FrameLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16); rightMargin = dp(16)
        }
        val cancelBtnRef = arrayOfNulls<View>(1)
        val cancelBtn = btn("取消") {
            // 二次确认原地展开：不遮全屏，工程设置保留
            Haptics.thud(this)
            actionRow.removeAllViews()
            val confirmTv = tv("取消本次导出？已生成的临时文件将删除，工程设置保留。", 13f, a = 170)
            actionRow.addView(confirmTv.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1.6f)
            })
            actionRow.addView(btn("继续导出", true) {
                actionRow.removeAllViews(); actionRow.addView(cancelBtnRef[0]!!)
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
            actionRow.addView(btn("取消导出") {
                cancelled.set(true); etaTv.text = "正在取消…"
                actionRow.removeAllViews()
                actionRow.addView(tv("正在取消…", 13f, a = 150))
            }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
            actionRow.alpha = 0f
            actionRow.animate().alpha(1f).setDuration(220)
                .setInterpolator(DecelerateInterpolator(1.6f)).start()
        }
        cancelBtnRef[0] = cancelBtn
        actionRow.addView(cancelBtn)
        dialog.show()
        sheet.alpha = 0f; sheet.translationY = dp(64).toFloat()
        sheet.animate().alpha(1f).translationY(0f).setDuration(340)
            .setInterpolator(OvershootInterpolator(0.55f)).start()
        val startedAt = SystemClock.elapsedRealtime()
        // 磁盘预检：不够先说清，不让用户白等几分钟
        val estBytes = ((res * 16L / 9) * res * fps * 0.12 / 8 *
            trimRangeNow().duration).toLong()
        exportDiskWarning(cacheDir, estBytes)?.let { warn ->
            etaTv.text = warn
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4201) }
            catch (_: Exception) { }
        }
        ExportService.update(this, "导出《${song.title}》", ExportStage.PREPARE, 0f)
        var lastStage = ExportStage.PREPARE
        var lastNotifPct = -1
        thread {
            try {
                val (w, h) = when (style.aspect) {
                    1, 3 -> res to (res * 16 / 9)
                    2 -> (res * 2 / 3) to (res * 2 / 3)
                    else -> (res * 16 / 9) to res
                }
                val tmp = File(cacheDir, "handsdb.mp4")
                val range = trimRangeNow()
                val start = range.start
                val segPcm = pcm?.let { p ->
                    val from = (start * p.sampleRate * p.channels).toInt().coerceIn(0, p.data.size)
                    val to = minOf(p.data.size,
                        (range.end * p.sampleRate * p.channels).toInt().coerceAtLeast(from))
                    Pcm(p.sampleRate, p.channels, p.data.copyOfRange(from, maxOf(from, to)), p.sourceBitrate,
                        p.floatData?.copyOfRange(from, maxOf(from, to)))
                }
                // Cut lyrics disappear; kept lines/words shift to 0; duration = kept range.
                val shifted = trimmedSong(song, range, previewDuration(), offset.toDouble())
                    .copy(duration = segPcm?.duration ?: range.duration)
                // AAC 直通源：下载文件走路径，上传文件走 fd；裁剪范围一并传
                val srcFd = if (loadedAudioPath.isEmpty() && loadedAudioUri != null)
                    try { contentResolver.openFileDescriptor(loadedAudioUri!!, "r") } catch (_: Exception) { null }
                    else null
                val audioSource = when {
                    loadedAudioPath.isNotEmpty() && File(loadedAudioPath).exists() ->
                        AudioSource(loadedAudioPath, null, start, range.end)
                    srcFd != null -> AudioSource(null, srcFd, start, range.end)
                    else -> null
                }
                val thermal = if (android.os.Build.VERSION.SDK_INT >= 29) try {
                    (getSystemService(POWER_SERVICE) as android.os.PowerManager).currentThermalStatus
                } catch (_: Exception) { 0 } else 0
                try {
                exportMp4(tmp, shifted, effectiveStyle(), segPcm, w / 2 * 2, h / 2 * 2, fps, normalize,
                    videoBitrateTier, audioBitrateKbps,
                    if (fade) fadeInSec.toDouble() else 0.0, if (fade) fadeOutSec.toDouble() else 0.0,
                    { t -> spectrumAt(t + start) },
                    { cancelled.get() }, audioSource, thermal,
                    loudnessTier = loudnessTier,
                    features = (audioFeatures ?: pcm?.let { try { it.features() } catch (_: Exception) { null } })
                        ?.slice(start),
                    stageProgress = { stage ->
                        runOnUiThread {
                            if (stage != lastStage) {
                                lastStage = stage
                                // 阶段文案交叉淡化，不跳变布局
                                stageTv.animate().alpha(0f).setDuration(120)
                                    .withEndAction {
                                        stageTv.text = stage.label
                                        stageTv.animate().alpha(1f).setDuration(160)
                                            .setInterpolator(DecelerateInterpolator(1.6f)).start()
                                    }.start()
                            }
                        }
                    }) { prog ->
                    runOnUiThread {
                        ring.setProgress(prog)
                        pctTv.text = "${(prog * 100).toInt()}%"
                        bar.progress = (prog * 1000).toInt()
                        val elapsed = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
                        etaTv.text = when {
                            lastStage == ExportStage.MUX -> "即将完成"
                            prog > 0.03f -> {
                                val remain = (elapsed / prog - elapsed).coerceAtLeast(0.0)
                                "还剩约 ${remain.toInt()} 秒"
                            }
                            else -> "正在生成…"
                        }
                        val pct = (prog * 100).toInt()
                        if (pct != lastNotifPct) {
                            lastNotifPct = pct
                            ExportService.update(this@MainActivity,
                                "导出《${song.title}》", lastStage, prog)
                        }
                    }
                }
                } finally { try { srcFd?.close() } catch (_: Exception) { } }
                runOnUiThread { stageTv.text = ExportStage.SAVE.label }
                ExportService.update(this, "导出《${song.title}》", ExportStage.SAVE, 0.99f)
                val uri = saveToDownloads(tmp, "${song.title.ifEmpty { "hands-db" }}.mp4", "video/mp4")
                    ?: throw java.io.IOException("保存到下载目录失败，可能是存储空间不足")
                runOnUiThread {
                    Haptics.success(this); status("已保存到下载")
                    ring.setProgress(1f); pctTv.text = "✓"; pctTv.textSize = 32f; bar.progress = 1000
                    etaTv.text = "导出完成 · 已保存到「下载」" + ExportTiming.lastReport.takeIf { it.isNotEmpty() }?.let { "\n$it" }.orEmpty()
                    etaTv.textSize = 16f; etaTv.setTextColor(textC)
                    ringWrap.scaleX = 0.86f; ringWrap.scaleY = 0.86f
                    ringWrap.animate().scaleX(1f).scaleY(1f).setDuration(560)
                        .setInterpolator(OvershootInterpolator(1.4f)).start() // peak moment
                    actionRow.removeAllViews()
                    stageTv.text = ExportStage.DONE.label
                    ExportService.finish(this@MainActivity, "《${song.title}》")
                    if (uri != null) actionRow.addView(btn("预览", true) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "video/mp4")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                        } catch (_: Exception) { status("没有可用的播放器，视频已在「下载」里") }
                    }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { topMargin = dp(10); rightMargin = dp(8) } })
                    if (uri != null) actionRow.addView(btn("分享") {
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
                ExportService.stop(this@MainActivity)
                try { File(cacheDir, "handsdb.mp4").delete() } catch (_: Exception) { }
                runOnUiThread { status("已取消导出，工程设置保留"); dialog.dismiss() }
            } catch (e: Exception) {
                ExportService.stop(this@MainActivity)
                try { File(cacheDir, "handsdb.mp4").delete() } catch (_: Exception) { }
                runOnUiThread {
                    Haptics.error(this@MainActivity)
                    val human = humanExportError(e)
                    status("导出失败")
                    etaTv.text = human
                    stageTv.text = "将重新开始导出"
                    actionRow.removeAllViews()
                    actionRow.addView(btn("重试", true) {
                        dialog.dismiss(); exportVideo()
                    }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) } })
                    actionRow.addView(btn("关闭") { dialog.dismiss() }
                        .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
                    actionRow.alpha = 0f
                    actionRow.animate().alpha(1f).setDuration(220)
                        .setInterpolator(DecelerateInterpolator(1.6f)).start()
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
            // 批次B·歌单批量套当前模板导出（只导本地已有音频的歌）
            val batchCard = card(); content.addView(batchCard)
            batchCard.addView(tv("批量套模板导出", 17f, true))
            val batchPlan = planBatch(this, playlistTracks, BatchExportConfig(
                style = effectiveStyle(), res = res, fps = fps,
                videoBitrateTier = videoBitrateTier, audioKbps = estAudioKbps()))
            val batchTv = tv(batchPlan.summary() +
                "\n套用当前模板「${templateName()}」${resLabel()} ${fps}fps，顺序导出到下载目录。",
                13f, a = 170)
            batchCard.addView(batchTv)
            val batchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            batchRow.addView(smallBtn("批量导出 ${batchPlan.withAudio} 首") { startBatchExport(batchTv) })
            batchRow.addView(smallBtn("取消批量") {
                batchCancelled?.set(true); status("正在取消批量导出…")
            })
            batchCard.addView(batchRow)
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
                                song = s; style = style.copy(footageImages = emptyList(), footageCredits = emptyList()); resetTrim(); tab = 0; collapsed.remove("s3")
                                playTime = max(0.0, (s.cues.firstOrNull()?.t ?: 0.0) - 2.0)
                                previewPlaying = previewAutoplay; previewLastMs = SystemClock.elapsedRealtime()
                                transSource = transCoverage(s)
                                status("已生成：${s.title} - ${s.artist}，歌词 ${s.cues.size} 行")
                                buildUi(animate = true, preserveScroll = false)
                                autoDownloadForSong(s, tr.duration)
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
        section(content, "cover", "封面生成", "版式 ${style.coverLayout % 3 + 1}") { c ->
            val coverIv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(-1, dp(240)); scaleType = ImageView.ScaleType.FIT_CENTER
                background = glass(cardC, uiRadius, if (dark) 235 else 242)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) =
                        o.setRoundRect(0, 0, v.width, v.height, dp(20).toFloat())
                }
                clipToOutline = true
            }
            if (song.title.isNotEmpty()) coverIv.setImageBitmap(drawCover(song, 1280, 800, style))
            else c.addView(tv("还没有歌曲，先在生成页生成，再回来做封面。", 13.5f, a = 150))
            c.addView(coverIv)
            c.addView(btn("▧  生成封面", true) {
                coverIv.setImageBitmap(drawCover(song, 1280, 800, style))
                status("封面已生成")
            })
            c.addView(smallBtn("换一批") {
                coverBatch++; style = style.copy(coverLayout = coverBatch % 3)
                coverIv.setImageBitmap(drawCover(song, 1280, 800, style))
            })
            c.addView(hairline())
            c.addView(fieldLabel("AI 封面风格"))
            segmented(c, COVER_STYLES.map { it.first }, coverStyleIdx) { coverStyleIdx = it }
            c.addView(btn("✦ AI 生成封面图（主流封面风）") {
                val key = getSecret("zhipu_key")
                if (song.title.isEmpty()) status("先在生成页生成歌曲")
                else if (key.isBlank()) status("没填智谱 Key：设置 → AI 接口填（bigmodel.cn 免费）；已保留程序化封面")
                else {
                    status("AI 封面生成中（${COVER_STYLES[coverStyleIdx].first}）…文字由 App 排版，不让 AI 写字")
                    val snap = song; val si = coverStyleIdx
                    thread {
                        try {
                            val bmp = AiBgPipeline.cogView(aiCoverPrompt(snap, si), key)
                            runOnUiThread {
                                style = style.copy(aiBg = bmp)
                                coverIv.setImageBitmap(drawCover(song, 1280, 800, style))
                                status("AI 封面已生成（${COVER_STYLES[si].first}），换一批可再生成")
                            }
                        } catch (e: Exception) {
                            runOnUiThread { status("AI 封面失败（${e.message}），保留程序化封面") }
                        }
                    }
                }
            })
            c.addView(btn("只换 AI 背景（智谱生图）") {
                val key = getSecret("zhipu_key")
                if (song.title.isEmpty()) status("先在生成页生成歌曲")
                else if (key.isBlank()) status("没填智谱 Key，AI 背景未生成：设置 → AI 接口填 Key（bigmodel.cn 免费）；当前保留专辑融化背景")
                else {
                    status("AI 背景生成中（智谱 CogView）…")
                    val snap = song; val si = coverStyleIdx
                    thread {
                        try {
                            val bmp = AiBgPipeline.cogView(aiCoverPrompt(snap, si), key)
                            runOnUiThread {
                                style = style.copy(aiBg = bmp)
                                coverIv.setImageBitmap(drawCover(song, 1280, 800, style))
                                status("AI 背景已换（智谱 CogView）")
                            }
                        } catch (e: Exception) {
                            runOnUiThread { status("AI 背景失败（${e.message}），保留专辑融化背景") }
                        }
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
    // ------------------------------------------------------------ 社区
    // Local-first community frontend: plaza / chatroom / works / discussion /
    // weekly chart / drag template editor. Sample data + the user's own
    // local data only; nothing uploads until an Altare backend exists and
    // the user configures its address. Sub-sections swap in place with
    // nonlinear animation — never a full-page rebuild.

    private fun commTimeAgo(ts: Long): String {
        val diff = (System.currentTimeMillis() - ts).coerceAtLeast(0)
        val min = diff / 60_000
        return when {
            min < 1 -> "刚刚"
            min < 60 -> "${min}分钟前"
            min < 60 * 24 -> "${min / 60}小时前"
            min < 60 * 24 * 7 -> "${min / (60 * 24)}天前"
            else -> "${min / (60 * 24 * 7)}周前"
        }
    }

    private fun commTemplateName(id: Int) =
        templateCats.flatMap { it.second }.firstOrNull { it.third == id }?.second ?: "大封面"
    private fun commSpectrumName(id: Int) =
        spectrumOpts.firstOrNull { it.third == id }?.second ?: "经典柱"
    private fun commAspectName(a: Int) = listOf("16:9", "9:16", "1:1", "安全 9:16")[a.coerceIn(0, 3)]

    private fun commConfigLine(post: CommunityPost): String =
        if (post.isMarketTemplate()) "官方模板 · ${commTemplateName(post.template)} · ${commAspectName(post.aspect)} · 翻译${if (post.showTrans) "开" else "关"} · 细线频谱${if (post.showSpectrum) "开" else "关"} · 点「应用模板」直接套用"
        else if (post.layoutJson.isNotEmpty()) "自定义布局 · ${commAspectName(post.aspect)} · 可在编辑器打开"
        else "${commTemplateName(post.template)} · ${commSpectrumName(post.spectrumStyle)} · " +
            "${commAspectName(post.aspect)} · 翻译${if (post.showTrans) "开" else "关"} · " +
            "频谱${if (post.showSpectrum) "开" else "关"} · 前奏点${if (post.showIntroDots) "开" else "关"}"

    /** Publishing / chatting / sharing need the local community account. */
    private fun commRequireAccount(): Boolean {
        if (comm.loggedIn) return true
        Haptics.error(this)
        commAccountExpanded = true; commFillAccount?.invoke()
        status("先在社区顶部注册/登录账号（只要用户名+密码）")
        scrollView?.post { scrollView?.smoothScrollTo(0, 0) }
        return false
    }


    // ---- 公告栏 (hotupdate announcements, read-state in prefs) ----
    private fun readAnnounceIds(): Set<String> =
        getSharedPreferences("announce", MODE_PRIVATE).getStringSet("read", emptySet()) ?: emptySet()
    private fun hasUnreadAnnounce(): Boolean =
        HotUpdate.current.announcements.any { !it.popup && it.id !in readAnnounceIds() }
    private fun announceCard() {
        val read = readAnnounceIds()
        val list = HotUpdate.current.announcements.filter { !it.popup && it.id !in read }
        if (list.isEmpty()) return
        val c = card(); content.addView(c)
        c.addView(fieldLabel("公告"))
        list.forEach { a ->
            c.addView(tv(a.title + if (a.time.isNotBlank()) "  ·  ${a.time}" else "", 15f, true))
            if (a.body.isNotBlank()) c.addView(tv(a.body, 13.5f, a = 190))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (a.link.isNotBlank()) row.addView(smallBtn("打开链接") {
                try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(a.link))) } catch (e: Exception) { status("链接打不开") }
            })
            row.addView(smallBtn("知道了") {
                getSharedPreferences("announce", MODE_PRIVATE).edit()
                    .putStringSet("read", readAnnounceIds() + a.id).apply()
                buildUi()
            })
            c.addView(row)
        }
    }


    private var popupShowing = false
    /** 弹窗公告: 与 App 同一设计语言 (纯黑/卡片圆角/字体/胶囊按钮),
     *  不用系统 AlertDialog 默认样式; 渐显+微缩放 overshoot 进场,
     *  渐隐+下沉退场, 非线性顺滑。 */
    private fun showPopupAnnounces() {
        if (popupShowing || isFinishing) return
        val read = readAnnounceIds()
        val next = HotUpdate.current.announcements.firstOrNull { it.popup && it.id !in read } ?: return
        popupShowing = true
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(22), dp(24), dp(20))
            background = glass(cardC, uiRadius + 6, if (dark) 242 else 250)
        }
        sheet.addView(fieldLabel("公告"))
        sheet.addView(tv(next.title, 20f, true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) } })
        if (next.body.isNotBlank()) sheet.addView(tv(next.body, 14.5f, a = 200).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) } })
        if (next.time.isNotBlank()) sheet.addView(tv(next.time, 12f, a = 130).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) } })
        val dialog = Dialog(this)
        fun close(openLink: Boolean) {
            getSharedPreferences("announce", MODE_PRIVATE).edit()
                .putStringSet("read", readAnnounceIds() + next.id).apply()
            if (openLink) try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(next.link))) }
                catch (e: Exception) { status("链接打不开") }
            sheet.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).translationY(dp(14).toFloat())
                .setDuration(240).setInterpolator(DecelerateInterpolator(1.8f))
                .withEndAction { dialog.dismiss(); popupShowing = false; showPopupAnnounces() }.start()
        }
        if (next.link.isNotBlank()) sheet.addView(btn("打开链接") { close(true) })
        sheet.addView(btn("知道了", true) { close(false) })
        dialog.setContentView(sheet)
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            // bottom-anchored like every other popup: never covers preview
            setGravity(Gravity.BOTTOM)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(sheetDimAmount(0.55f))
            attributes = attributes.apply { y = dp(16) }
        }
        sheet.layoutParams = FrameLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16); rightMargin = dp(16) }
        dialog.show()
        sheet.alpha = 0f; sheet.scaleX = 0.94f; sheet.scaleY = 0.94f
        sheet.translationY = dp(26).toFloat()
        sheet.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(420).setInterpolator(OvershootInterpolator(0.65f)).start()
    }

    // Foreground poll: every 60s pull manifest (all mirrors, highest
    // hotVersion wins); new announcements/popups show immediately.
    private val hotPollRunnable = object : Runnable {
        override fun run() {
            thread {
                val before = HotUpdate.current.hotVersion
                HotUpdate.check(this@MainActivity, force = true)
                if (HotUpdate.current.hotVersion > before) runOnUiThread {
                    buildUi(preserveScroll = true); showPopupAnnounces()
                } else runOnUiThread { showPopupAnnounces() }
            }
            handler.postDelayed(this, 60_000)
        }
    }
    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(hotPollRunnable)
        handler.postDelayed(hotPollRunnable, 60_000)
    }
    override fun onPause() {
        handler.removeCallbacks(hotPollRunnable)
        if (isFinishing) stopPlayback()
        super.onPause()
    }
    override fun onStop() {
        stopPlayback() // leaving the app stops playback
        super.onStop()
    }
    private fun stopPlayback() {
        previewPlaying = false
        try { if (player?.isPlaying == true) player?.pause() } catch (_: Exception) { }
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        frameLoopRunning = false
        refreshPlayUi()
    }
    override fun onDestroy() {
        // 退出时释放播放器并停帧循环，避免旧实例残留占用/与新实例双播
        try { player?.release() } catch (e: Exception) { }
        player = null; previewPlaying = false; introActive = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        frameLoopRunning = false
        super.onDestroy()
    }

    private fun tabCommunity() {
        if (commSection < 0) commSection = comm.section.takeIf { it == 1 || it == 3 } ?: 1 // 隐藏分区旧存档落回聊天室
        // Auto-sync: pull now, then every 12s while the community tab is open.
        thread {
            if (comm.syncFromServer() && comm.lastSyncChanged) runOnUiThread {
                if (tab == 3) refreshCommInPlace()
            }
        }
        handler.removeCallbacks(commSyncRunnable)
        handler.postDelayed(commSyncRunnable, 12_000)
        announceCard()
        commAccountCard()
        // sub-section chips
        // 只留聊天室和讨论；广场/作品/周榜/编辑器隐藏不删代码
        val labels = listOf(1 to "聊天室", 3 to "讨论")
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = mutableListOf<Pair<Int, TextView>>()
        fun paintChips(animate: Boolean) {
            chips.forEach { (i, chip) ->
                val sel = i == commSection
                val bgTo = if (sel) accent
                    else (if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242))
                val fgTo = if (sel) ColorLib.onColor(accent) else alpha(textC, 170)
                if (animate) {
                    val bgFrom = if (!sel) accent
                        else (if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242))
                    val fgFrom = if (!sel) ColorLib.onColor(accent) else alpha(textC, 170)
                    ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 300; interpolator = DecelerateInterpolator(1.6f)
                        addUpdateListener {
                            val t = it.animatedValue as Float
                            chip.background = glass(mixColor(bgFrom, bgTo, t), 20)
                            chip.setTextColor(mixColor(fgFrom, fgTo, t))
                        }; start()
                    }
                } else {
                    chip.background = glass(bgTo, 20); chip.setTextColor(fgTo)
                }
            }
        }
        labels.forEach { (i, label) ->
            val chip = tv(label, 14f, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(10), dp(18), dp(10))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
            }
            pressAnim(chip)
            chip.setOnClickListener {
                if (commSection == i) return@setOnClickListener
                chip.animate().scaleX(1.07f).scaleY(1.07f).setDuration(150)
                    .setInterpolator(OvershootInterpolator(1.6f))
                    .withEndAction {
                        chip.animate().scaleX(1f).scaleY(1f).setDuration(220)
                            .setInterpolator(OvershootInterpolator(1.2f)).start()
                    }.start()
                commSwitchSection(i)
            }
            chips.add(i to chip); chipRow.addView(chip)
        }
        paintChips(animate = false)
        commPaintChips = { animate -> paintChips(animate) }
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
            addView(chipRow)
        }
        content.addView(chipScroll)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        commBody = body
        content.addView(body)
        fillCommBody()
    }

    /** Account + server card. Honest states only: local account, local data,
     *  optional future backend address. No fake "online". */
    private fun commAccountCard() {
        val c = card(); content.addView(c)
        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(this).apply {
            background = glass(if (comm.serverConfigured) Color.rgb(52, 199, 89)
                else if (dark) Color.rgb(120, 120, 125) else Color.rgb(170, 170, 175), 5)
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(8) }
        }
        headRow.addView(dot)
        val headTitle = tv(
            "☁ 云端社区",
            15f, true)
        headRow.addView(headTitle)
        c.addView(headRow)
        val headDesc = tv(
            if (comm.serverConfigured)
                "☁ 已连接 · 聊天室、讨论自动同步。"
            else
                "☁ 未连接 · 连上后自动同步。",
            12.5f, a = 150).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        }
        c.addView(headDesc)

        // account area (rebuilt in place on login/logout, card stays put)
        val accountBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(accountBox)
        fun fillAccount() {
            accountBox.removeAllViews()
            if (comm.loggedIn) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
                }
                row.addView(AvatarView(this, comm.displayName, dark, comm.avatarBase64).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) }
                })
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                col.addView(tv(comm.displayName, 16f, true))
                col.addView(tv("社区账号 · ☁ 已同步", 12f, a = 140))
                row.addView(col)
                row.addView(smallBtn("退出登录") {
                    comm.logout(); commAccountExpanded = false; Haptics.toggleOff(this)
                    status("已退出社区账号"); fillAccount()
                }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
                accountBox.addView(row)
                accountBox.addView(fieldLabel("自定义 ID"))
                val idEt = input("社区里显示的 ID", comm.customId.ifEmpty { comm.accountUsername })
                accountBox.addView(idEt)
                val idRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                idRow.addView(smallBtn("保存 ID") {
                    comm.customId = idEt.text.toString()
                    status("ID 已改为 ${comm.displayName}"); fillAccount()
                })
                idRow.addView(smallBtn("上传头像") {
                    startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }, 6)
                })
                accountBox.addView(idRow)
                accountBox.addView(tv(
                    if (comm.avatarBase64.isEmpty()) "头像会自动压缩到几 KB 再上传。"
                    else "头像已上传（约 ${comm.avatarBase64.length * 3 / 4096} KB，自动压缩）。",
                    12f, a = 140).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
                })
            } else if (!commAccountExpanded) {
                // 未登录先浏览：账号卡压成一行横条，点横条或发言才展开表单
                val bar = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
                }
                bar.addView(tv("登录后可发言 / 同步", 14f, true).apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                bar.addView(smallBtn("注册登录") {
                    commAccountExpanded = true; fillAccount()
                }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
                accountBox.addView(bar)
            } else {
                accountBox.addView(fieldLabel("社区账号 · 只要用户名 + 密码"))
                val userEt = input("用户名（2–16 个字）", comm.accountUsername)
                val passEt = input("密码（至少 6 位）", "")
                passEt.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                accountBox.addView(userEt); accountBox.addView(passEt)
                val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                btnRow.addView(btn("注册", true) {
                    val err = comm.register(userEt.text.toString(), passEt.text.toString())
                    if (err != null) { Haptics.error(this); status(err) }
                    else {
                        Haptics.success(this)
                        status("注册成功：${comm.accountUsername}")
                        fillAccount()
                    }
                }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) } })
                btnRow.addView(btn("登录") {
                    val err = comm.login(userEt.text.toString(), passEt.text.toString())
                    if (err != null) { Haptics.error(this); status(err) }
                    else {
                        Haptics.success(this)
                        status("欢迎回来，${comm.accountUsername}")
                        fillAccount()
                    }
                }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
                accountBox.addView(btnRow)
                accountBox.addView(tv(
                    "不用邮箱、不用手机号。只要用户名+密码，注册/登录同步到云端。",
                    12f, a = 140).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
                })
            }
            accountBox.alpha = 0f; accountBox.translationY = dp(8).toFloat()
            accountBox.animate().alpha(1f).translationY(0f).setDuration(300)
                .setInterpolator(OvershootInterpolator(0.7f)).start()
        }
        commFillAccount = { fillAccount() }
        fillAccount()

        // future backend address
        c.addView(fieldLabel("☁ 云端"))
        val resultTv = tv("", 12.5f, a = 150).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
        val urlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        urlRow.addView(smallBtn("同步社区") {
            resultTv.text = "同步中…"
            thread {
                val ok = comm.syncFromServer()
                runOnUiThread {
                    resultTv.text = if (ok) "已同步聊天室/讨论" else "同步失败，检查网络"
                    status(resultTv.text.toString())
                    if (ok && comm.lastSyncChanged) refreshCommInPlace()
                }
            }
        })
        urlRow.addView(smallBtn("测试连接") {
            resultTv.text = "连接测试中…"
            val api = comm.api
            thread {
                val msg = try {
                    val r = api.health()
                    "☁ 连接成功"
                } catch (e: Exception) {
                    "连接失败：${e.message}"
                }
                runOnUiThread { resultTv.text = msg; status(msg) }
            }
        })
        c.addView(urlRow)
        c.addView(resultTv)
    }

    private fun fillCommBody(animateEntrance: Boolean = true) {
        val body = commBody ?: return
        body.animate().cancel()
        body.removeAllViews()
        body.alpha = 1f; body.translationY = 0f
        when (commSection) {
            0 -> commPlaza(body)
            1 -> commChat(body)
            2 -> commWorks(body)
            3 -> commDiscussion(body)
            4 -> commWeekly(body)
            else -> commEditor(body)
        }
        if (!animateEntrance) return
        // staggered nonlinear entrance, in place (section switches only;
        // background sync never replays this — that was the full-screen flash)
        for (i in 0 until body.childCount) {
            val child = body.getChildAt(i)
            child.alpha = 0f; child.translationY = dp(16).toFloat()
            child.animate().alpha(1f).translationY(0f)
                .setStartDelay(min(i * 50L, 300L)).setDuration(360)
                .setInterpolator(OvershootInterpolator(0.65f)).start()
        }
    }

    /** Switch community sub-section in place: chips repaint + body crossfade.
     *  Never rebuilds the whole page (account card / nav stay put). */
    private fun commSwitchSection(i: Int) {
        if (i != 1 && i != 3) return // 隐藏分区不进入（代码保留）
        if (commSection == i) { fillCommBody(animateEntrance = false); return }
        Haptics.selection(this)
        commSection = i; comm.section = i
        commPaintChips?.invoke(true)
        val body = commBody ?: return
        body.animate().cancel()
        body.animate().alpha(0f).translationY(dp(10).toFloat()).setDuration(140)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .withEndAction {
                fillCommBody(animateEntrance = true)
                scrollView?.post { scrollView?.smoothScrollTo(0, 0) }
            }.start()
    }

    /** Background-sync refresh: swap only what changed, keep scroll/draft.
     *  Chat appends new bubbles inside its fixed box; editor is never
     *  touched (would eat the draft); typing in a reply box defers. */
    private fun refreshCommInPlace() {
        if (tab != 3 || commBody == null) return
        if (commSection == 5) return
        if (commSection == 1 && commChatMsgBox != null) { refreshChatBox(); return }
        if (currentFocus is EditText) return
        val y = scrollView?.scrollY ?: 0
        fillCommBody(animateEntrance = false)
        scrollView?.post { scrollView?.scrollTo(0, y) }
    }

    /** Diff-append chat bubbles: server copy of my pending message replaces
     *  the local one in the shown list instead of adding a second bubble. */
    private fun refreshChatBox() {
        val box = commChatMsgBox ?: return
        val msgs = comm.messages().takeLast(120)
        val shownIds = commChatShown.map { it.id }.toSet()
        val fresh = mutableListOf<ChatMessage>()
        for (m in msgs) {
            if (m.id in shownIds) continue
            val dupIdx = commChatShown.indexOfFirst { s ->
                s.author == m.author && s.text == m.text &&
                    kotlin.math.abs(s.createdAt - m.createdAt) <= 300_000
            }
            if (dupIdx >= 0) commChatShown[dupIdx] = m else fresh.add(m)
        }
        val removed = commChatShown.any { s -> msgs.none { it.id == s.id } }
        if (fresh.isEmpty() && !removed) return
        if (removed && fresh.isEmpty()) {
            // e.g. cleared: rebuild only the inside of the chat box
            box.removeAllViews(); commChatShown.clear()
            for (m in msgs) { box.addView(commBubble(m)); commChatShown.add(m) }
            return
        }
        val sc = commChatScroll
        val nearBottom = sc == null || sc.getChildAt(0) == null ||
            sc.scrollY + sc.height >= sc.getChildAt(0).height - dp(120)
        for (m in fresh) {
            val bubble = commBubble(m)
            box.addView(bubble); commChatShown.add(m)
            bubble.alpha = 0f; bubble.translationY = dp(12).toFloat()
            bubble.animate().alpha(1f).translationY(0f).setDuration(320)
                .setInterpolator(OvershootInterpolator(0.8f)).start()
        }
        // cap: drop oldest bubbles so the box never grows without bound
        while (commChatShown.size > 120 && box.childCount > 0) {
            box.removeViewAt(0); commChatShown.removeAt(0)
        }
        if (nearBottom) sc?.post { sc.fullScroll(View.FOCUS_DOWN) }
    }

    private fun commSectionHeader(parent: LinearLayout, title: String, actionLabel: String?,
                                  onAction: (() -> Unit)? = null) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        }
        row.addView(tv(title, 19f, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        if (actionLabel != null && onAction != null)
            row.addView(smallBtn(actionLabel) { onAction() }
                .apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
        parent.addView(row)
    }

    private fun commTagChips(parent: LinearLayout, tags: List<String>) {
        if (tags.isEmpty()) return
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        for (tag in tags.take(4)) {
            row.addView(tv("#$tag", 12f, true, 170).apply {
                background = inset(14)
                setPadding(dp(10), dp(5), dp(10), dp(5))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
            })
        }
        parent.addView(row)
    }

    /** Like + reply-count actions shared by every card. All in place. */
    private fun commActions(parent: LinearLayout, post: CommunityPost,
                            repliesBox: LinearLayout?, replyLabel: TextView?,
                            extra: ((LinearLayout) -> Unit)? = null) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        }
        val heart = LikeHeartView(this, comm.isLiked(post.id), textC)
        val countTv = tv("${comm.likeCount(post)}", 14f, true, 190)
        val likeBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            contentDescription = "点赞"
        }
        likeBox.addView(heart); likeBox.addView(countTv)
        likeBox.setOnClickListener {
            val now = comm.toggleLike(post.id)
            heart.liked = now; heart.playPop()
            if (now) Haptics.toggleOn(this) else Haptics.toggleOff(this)
            countTv.text = "${comm.likeCount(post)}"
            countTv.animate().scaleX(1.25f).scaleY(1.25f).setDuration(130)
                .setInterpolator(OvershootInterpolator(1.8f))
                .withEndAction {
                    countTv.animate().scaleX(1f).scaleY(1f).setDuration(200)
                        .setInterpolator(OvershootInterpolator(1.2f)).start()
                }.start()
        }
        row.addView(likeBox)
        if (repliesBox != null && replyLabel != null) {
            val replyBtn = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) }
            }
            replyBtn.addView(tv("◍", 15f, true, 180).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(5) }
            })
            replyBtn.addView(replyLabel)
            pressAnim(replyBtn)
            replyBtn.setOnClickListener {
                Haptics.selection(this)
                commToggleReplies(post, repliesBox)
            }
            row.addView(replyBtn)
        }
        row.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        extra?.invoke(row)
        parent.addView(row)
    }

    private fun commToggleReplies(post: CommunityPost, box: LinearLayout) {
        val opening = box.visibility != View.VISIBLE
        if (opening) commExpanded.add(post.id) else commExpanded.remove(post.id)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(
            (box.parent as? View)?.width?.minus(dp(40))?.coerceAtLeast(1) ?: dp(300),
            View.MeasureSpec.EXACTLY)
        if (opening) {
            box.visibility = View.VISIBLE; box.alpha = 0f
            box.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val targetH = box.measuredHeight
            box.layoutParams = LinearLayout.LayoutParams(-1, 0)
            ValueAnimator.ofInt(0, targetH).apply {
                duration = 340; interpolator = OvershootInterpolator(0.45f)
                addUpdateListener {
                    box.layoutParams = LinearLayout.LayoutParams(-1, it.animatedValue as Int)
                    box.alpha = it.animatedFraction.coerceIn(0f, 1f)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        box.layoutParams = LinearLayout.LayoutParams(-1, -2); box.alpha = 1f
                    }
                }); start()
            }
        } else {
            val startH = box.height
            ValueAnimator.ofInt(startH, 0).apply {
                duration = 280; interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener {
                    box.layoutParams = LinearLayout.LayoutParams(-1, it.animatedValue as Int)
                    box.alpha = 1f - it.animatedFraction
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        box.visibility = View.GONE; box.alpha = 1f
                        box.layoutParams = LinearLayout.LayoutParams(-1, -2)
                    }
                }); start()
            }
        }
    }

    private fun commReplyRow(reply: CommunityReply): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        row.addView(AvatarView(this, reply.author, dark, reply.authorAvatar).apply {
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(10) }
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        col.addView(tv("${reply.author} · ${commTimeAgo(reply.createdAt)}", 12f, true, 150))
        col.addView(tv(reply.text, 14f).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) }
        })
        row.addView(col)
        return row
    }

    /** Replies box: list + inline composer. Returns box; label updated live. */
    private fun commRepliesBox(post: CommunityPost, replyLabel: TextView): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (post.id in commExpanded) View.VISIBLE else View.GONE
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (r in comm.replies(post.id)) listBox.addView(commReplyRow(r))
        if (listBox.childCount == 0)
            listBox.addView(tv("还没有回复，来聊第一句。", 13f, a = 140).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
            })
        box.addView(listBox)
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        val et = input("回复 ${post.author}…", "").apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            minHeight = dp(44)
        }
        inputRow.addView(et)
        inputRow.addView(smallBtn("回复") {
            val text = et.text.toString().trim()
            if (text.isEmpty()) { Haptics.error(this); status("先写点什么"); return@smallBtn }
            if (!commRequireAccount()) return@smallBtn
            val reply = CommunityReply(post.id, comm.displayName, text,
                System.currentTimeMillis(), mine = true)
            comm.addReply(reply)
            if (comm.replyCount(post) == 1) listBox.removeAllViews()
            val rowView = commReplyRow(reply)
            listBox.addView(rowView)
            rowView.alpha = 0f; rowView.translationY = dp(12).toFloat()
            rowView.animate().alpha(1f).translationY(0f).setDuration(320)
                .setInterpolator(OvershootInterpolator(0.8f)).start()
            replyLabel.text = "讨论 ${comm.replyCount(post)}"
            et.setText(""); commChatDraft = ""
            // pull the server copy back so local+server dedupe to one bubble
            handler.postDelayed({
                thread { if (comm.syncFromServer() && comm.lastSyncChanged) runOnUiThread {
                    if (tab == 3) refreshCommInPlace() } }
            }, 1500)
            Haptics.success(this)
            status("回复已存本机")
        }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) } })
        box.addView(inputRow)
        return box
    }

    /** One post card for plaza / works / discussion. */
    private fun commPostCard(post: CommunityPost, showThumb: Boolean,
                             onDeleted: (() -> Unit)? = null): LinearLayout {
        val c = card()
        if (showThumb) {
            c.addView(CommunityThumbView(this, post, dark).apply {
                layoutParams = LinearLayout.LayoutParams(-1, dp(if (post.aspect == 1) 300 else 190))
                    .apply { bottomMargin = dp(14) }
                contentDescription = post.title
            })
        }
        val authorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        authorRow.addView(AvatarView(this, post.author, dark, post.authorAvatar).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(11) }
        })
        val authorCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        authorCol.addView(tv(post.author, 15f, true))
        authorCol.addView(tv(
            "${commTimeAgo(post.createdAt)} · ${if (post.mine) "我的发布" else "社区"}",
            12f, a = 140))
        authorRow.addView(authorCol)
        authorRow.addView(tv(
            when (post.kind) { 0 -> "模板"; 1 -> "作品"; else -> "讨论" },
            12f, true, 180).apply {
            background = inset(14)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        })
        c.addView(authorRow)
        c.addView(tv(post.title, 17.5f, true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        })
        if (post.kind == 1 && post.songTitle.isNotEmpty())
            c.addView(tv("♪ ${post.songTitle}${if (post.songArtist.isNotEmpty()) " · ${post.songArtist}" else ""}",
                13.5f, true, 175).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
            })
        if (post.body.isNotEmpty())
            c.addView(tv(post.body, 14.5f, a = 205).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            })
        if (post.kind != 2)
            c.addView(tv(commConfigLine(post), 12.5f, a = 140).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
            })
        commTagChips(c, post.tags)
        val replyLabel = tv("讨论 ${comm.replyCount(post)}", 14f, true, 180)
        val repliesBox = commRepliesBox(post, replyLabel)
        commActions(c, post, repliesBox, replyLabel) { row ->
            if (post.kind == 0 && (post.layoutJson.isEmpty() || post.isMarketTemplate())) {
                val applyBtn = smallBtn("应用模板") { }
                applyBtn.layoutParams = LinearLayout.LayoutParams(-2, -2)
                applyBtn.setOnClickListener {
                    style = style.copy(
                        template = if (post.template == 37) 36 else post.template,
                        bgShader = post.template == 37 || style.bgShader, spectrumStyle = post.spectrumStyle,
                        fontFamily = post.fontFamily, aspect = post.aspect,
                        vertical = post.aspect == 1 || post.aspect == 3, showTrans = post.showTrans,
                        showSpectrum = post.showSpectrum, showIntroDots = post.showIntroDots)
                    saveSettings(); Haptics.success(this)
                    applyBtn.text = "已应用 ✓"
                    applyBtn.animate().scaleX(1.08f).scaleY(1.08f).setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.8f))
                        .withEndAction {
                            applyBtn.animate().scaleX(1f).scaleY(1f).setDuration(220)
                                .setInterpolator(OvershootInterpolator(1.2f)).start()
                        }.start()
                    status("已应用「${post.title}」，去生成页看预览")
                }
                row.addView(applyBtn)
            } else if (post.kind == 0 && post.layoutJson.isNotEmpty()) {
                row.addView(smallBtn("打开编辑") {
                    try {
                        val t = EditorTemplate.fromJson(org.json.JSONObject(post.layoutJson))
                        comm.saveEditorDraft(t.copy(id = "draft"))
                        status("已载入编辑器：${t.name}")
                        commSwitchSection(5)
                    } catch (e: Exception) { status("布局解析失败") }
                }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
            }
            if (post.mine) {
                row.addView(smallBtn("删除") {
                    comm.deletePost(post.id)
                    Haptics.toggleOff(this)
                    status("已删除（本机）")
                    c.animate().alpha(0f).translationY(dp(10).toFloat()).setDuration(240)
                        .setInterpolator(DecelerateInterpolator(1.6f))
                        .withEndAction {
                            (c.parent as? ViewGroup)?.removeView(c)
                            onDeleted?.invoke()
                        }.start()
                }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) } })
            }
        }
        c.addView(repliesBox)
        return c
    }

    /** Bottom publish sheet shared by plaza / works / discussion / editor share. */
    private fun commPublishSheet(heading: String, initialTitle: String, initialBody: String,
                                 titleHint: String, bodyHint: String,
                                 onPublish: (String, String) -> Unit) {
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(20))
            background = glass(cardC, uiRadius, if (dark) 235 else 242)
        }
        sheet.addView(View(this).apply {
            background = rounded(alpha(textC, if (dark) 70 else 55), 3)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(14)
            }
        })
        sheet.addView(tv(heading, 18f, true))
        sheet.addView(tv("以 ${comm.displayName} 发布 · 同步到云端", 12.5f, a = 145).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        })
        val titleEt = input(titleHint, initialTitle)
        val bodyEt = input(bodyHint, initialBody).apply {
            minHeight = dp(96); gravity = Gravity.TOP
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        sheet.addView(titleEt); sheet.addView(bodyEt)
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
        }
        sheet.addView(btn("发布到本机", true) {
            val t = titleEt.text.toString().trim()
            val b = bodyEt.text.toString().trim()
            if (t.isEmpty()) { Haptics.error(this); status("先起个标题"); return@btn }
            dialog.dismiss()
            onPublish(t, b)
        })
        sheet.layoutParams = FrameLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16); rightMargin = dp(16)
        }
        dialog.show()
        sheet.alpha = 0f; sheet.translationY = dp(64).toFloat()
        sheet.animate().alpha(1f).translationY(0f).setDuration(340)
            .setInterpolator(OvershootInterpolator(0.55f)).start()
    }

    /** Insert a freshly published card at the top of a list, springing in. */
    private fun commInsertCard(listBox: LinearLayout, cardView: View) {
        listBox.addView(cardView, 0)
        cardView.alpha = 0f; cardView.translationY = dp(-14).toFloat()
        cardView.scaleX = 0.97f; cardView.scaleY = 0.97f
        cardView.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(420).setInterpolator(OvershootInterpolator(0.7f)).start()
    }

    private fun commScore(post: CommunityPost): Int =
        comm.likeCount(post) + comm.replyCount(post) * 4

    /** Fun card borrowed from similar tools (Rotor/Kapwing random looks,
     *  music-battle daily themes): a daily challenge theme that rotates by
     *  date + an inspiration dice that rolls template/spectrum/font/aspect
     *  and applies it in place. Everything animates locally, no rebuild. */
    private fun commFunCard(body: LinearLayout) {
        val themes = HotUpdate.current.dailyThemes.ifEmpty { listOf(
            "下雨天一个人听的歌", "凌晨三点的歌", "夏天骑车吹风的歌", "开口第一句就抓人的歌",
            "老歌新听：20 年前的歌", "迪斯科复兴之夜", "失恋但要跳舞的歌", "城市夜景配乐",
            "一首歌讲一个故事", "副歌必须大合唱", "冷门小众宝藏", "电影片尾曲气质",
            "起床第一首提神歌", "只用黑白画面剪一首") }
        val day = System.currentTimeMillis() / 86_400_000L
        val theme = themes[(day % themes.size).toInt()]
        val c = card(); body.addView(c)
        c.addView(tv("今日挑战", 12.5f, true, 150).apply { letterSpacing = 0.1f })
        c.addView(tv(theme, 19f, true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }
        })
        c.addView(tv("剪一首贴题的发到作品页，明天换题。灵感不够就摇骰子，随机配一套版式。",
            12.5f, a = 145).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }
        })
        val diceTv = tv(
            commDice?.let { "⚄ ${commTemplateName(it[0])} · ${commSpectrumName(it[1])} · " +
                "${fontCats.flatMap { f -> f.second }.firstOrNull { f -> f.id == it[2] }?.label ?: "黑体"} · ${commAspectName(it[3])}" }
                ?: "⚄ 还没摇，点下面试试手气",
            14.5f, true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        c.addView(diceTv)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        row.addView(smallBtn("⚄ 摇灵感") {
            Haptics.selection(this)
            val templates = templateCats.flatMap { it.second }.map { it.third }
            val fonts = listOf(0, 1, 2, 3, 4, 5)
            var ticks = 0
            val roll = object : Runnable {
                override fun run() {
                    val t = templates.random(); val sp = (0..7).random()
                    val f = fonts.random(); val a = (0..2).random()
                    diceTv.text = "⚄ ${commTemplateName(t)} · ${commSpectrumName(sp)} · " +
                        "${fontCats.flatMap { it.second }.firstOrNull { it.id == f }?.label ?: "黑体"} · ${commAspectName(a)}"
                    diceTv.translationY = dp(if (ticks % 2 == 0) -2 else 2).toFloat()
                    if (++ticks < 9) handler.postDelayed(this, 55L + ticks * 22L)
                    else {
                        commDice = intArrayOf(t, sp, f, a)
                        diceTv.translationY = 0f
                        diceTv.animate().scaleX(1.06f).scaleY(1.06f).setDuration(150)
                            .setInterpolator(OvershootInterpolator(1.8f))
                            .withEndAction {
                                diceTv.animate().scaleX(1f).scaleY(1f).setDuration(220)
                                    .setInterpolator(OvershootInterpolator(1.2f)).start()
                            }.start()
                        Haptics.success(this@MainActivity)
                    }
                }
            }
            handler.post(roll)
        })
        row.addView(smallBtn("应用去生成") {
            val d = commDice
            if (d == null) { Haptics.error(this); status("先摇一次灵感"); return@smallBtn }
            style = style.copy(template = d[0], spectrumStyle = d[1], showSpectrum = true,
                fontFamily = d[2], aspect = d[3], vertical = d[3] == 1)
            saveSettings(); Haptics.success(this)
            status("灵感已应用：${commTemplateName(d[0])}，去生成页看预览")
            tab = 0; collapsed.remove("s3"); buildUi(animate = true, preserveScroll = false)
        }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) } })
        c.addView(row)
    }

    // ---- 广场 · 模板分享 ----
    private fun commPlaza(body: LinearLayout) {
        commSectionHeader(body, "模板分享广场", "＋ 发布当前模板") {
            if (!commRequireAccount()) return@commSectionHeader
            commPublishSheet(
                "发布模板到广场",
                "${commTemplateName(style.template)} · 我的配法",
                "模板 ${commTemplateName(style.template)}，频谱 ${commSpectrumName(style.spectrumStyle)}，" +
                    "${commAspectName(style.aspect)}。说说它适合什么歌…",
                "模板标题", "介绍一下这个配法适合什么歌") { t, b ->
                val post = CommunityPost(
                    id = "u${System.currentTimeMillis()}", kind = 0,
                    author = comm.displayName, title = t, body = b,
                    createdAt = System.currentTimeMillis(), baseLikes = 0,
                    tags = listOf(commTemplateName(style.template)),
                    template = style.template, spectrumStyle = style.spectrumStyle,
                    fontFamily = style.fontFamily, aspect = style.aspect,
                    showTrans = style.showTrans, showSpectrum = style.showSpectrum,
                    showIntroDots = style.showIntroDots, mine = true)
                comm.addPost(post)
                Haptics.success(this)
                status("模板已发布到广场")
                refreshCommInPlace()
            }
        }
        commFunCard(body)
        // weekly picks strip
        val picks = comm.allPosts().filter { it.kind != 2 }
            .sortedByDescending { commScore(it) }.take(3)
        if (picks.isNotEmpty()) {
            val headRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            }
            headRow.addView(tv("每周精选", 15f, true).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            headRow.addView(tv("查看周榜 ›", 13f, true, 160).apply {
                setPadding(dp(8), dp(6), dp(8), dp(6))
                setOnClickListener {
                    commSwitchSection(4)
                }
            })
            body.addView(headRow)
            val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (post in picks) {
                val mini = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = glass(cardC, uiRadius, if (dark) 238 else 248)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    layoutParams = LinearLayout.LayoutParams(dp(168), -2).apply { rightMargin = dp(12) }
                }
                mini.addView(CommunityThumbView(this, post, dark).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, dp(96)).apply { bottomMargin = dp(10) }
                })
                mini.addView(tv(post.title, 13.5f, true).apply { maxLines = 2 })
                mini.addView(tv("${post.author} · ♥ ${comm.likeCount(post)}", 12f, a = 145).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
                })
                pressAnim(mini)
                mini.setOnClickListener {
                    commSwitchSection(if (post.kind == 1) 2 else 0)
                }
                strip.addView(mini)
            }
            body.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) }
                addView(strip)
            })
        }
        // sort chips + list (sort refills only the list, in place)
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fillList() {
            listBox.removeAllViews()
            // Official market templates pinned first (hotupdate-delivered,
            // builtin fallback offline); server copies of the same market
            // id are deduped so it shows exactly once.
            val official = HotUpdate.current.templates.ifEmpty { listOf(OFFICIAL_CARD_POST, officialSeaTemplatePost(), officialNightTemplatePost()) }
            val officialIds = official.map { it.marketId() }.filter { it.isNotEmpty() }.toSet()
            val rest = comm.posts(0).filter { it.marketId() !in officialIds }.let {
                if (commPlazaSort == 0) it.sortedByDescending { p -> commScore(p) }
                else it.sortedByDescending { p -> p.createdAt }
            }
            val posts = official + rest
            for (post in posts) listBox.addView(commPostCard(post, showThumb = true))
            for (i in 0 until listBox.childCount) {
                val child = listBox.getChildAt(i)
                child.alpha = 0f; child.translationY = dp(14).toFloat()
                child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(min(i * 45L, 270L)).setDuration(340)
                    .setInterpolator(OvershootInterpolator(0.65f)).start()
            }
        }
        val sortRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        }
        val sortChips = mutableListOf<TextView>()
        fun paintSort() {
            sortChips.forEachIndexed { i, chip ->
                val sel = i == commPlazaSort
                chip.background = glass(
                    if (sel) accent
                    else (if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242)), 18)
                chip.setTextColor(
                    if (sel) ColorLib.onColor(accent) else alpha(textC, 170))
            }
        }
        listOf("热门", "最新").forEachIndexed { i, label ->
            val chip = tv(label, 13.5f, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(8))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
            }
            pressAnim(chip)
            chip.setOnClickListener {
                if (commPlazaSort == i) return@setOnClickListener
                Haptics.selection(this); commPlazaSort = i; paintSort(); fillList()
            }
            sortChips.add(chip); sortRow.addView(chip)
        }
        paintSort()
        sortRow.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        sortRow.addView(smallBtn("去编辑器做模板") {
            commSwitchSection(5)
        }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
        body.addView(sortRow)
        body.addView(listBox)
        fillList()
    }

    // ---- 聊天室 ----
    private fun commChat(body: LinearLayout) {
        commSectionHeader(body, "聊天室", "清空我的消息") {
            comm.clearMyMessages()
            Haptics.toggleOff(this)
            status("我的聊天记录已清空")
            refreshChatBox()
        }
        body.addView(tv("真多人聊天室：消息同步到云端，新消息只往聊天框里加，不刷整页。",
            12.5f, a = 145).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        })
        // Fixed-height chat box: messages scroll inside it, the page and
        // the input row never grow with the conversation. Latest 120 shown.
        val allMsgs = comm.messages()
        val shownMsgs = allMsgs.takeLast(120)
        val msgBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(4))
        }
        commChatShown.clear(); commChatShown.addAll(shownMsgs)
        if (allMsgs.size > shownMsgs.size)
            msgBox.addView(tv("只显示最近 ${shownMsgs.size} 条", 11.5f, a = 120).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            })
        if (shownMsgs.isEmpty())
            msgBox.addView(tv("还没有消息，来聊第一句。", 13.5f, a = 140).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) }
            })
        for (msg in shownMsgs) msgBox.addView(commBubble(msg))
        val boxH = min(dp(460), (resources.displayMetrics.heightPixels * 0.52f).toInt())
        val chatScroll = ScrollView(this).apply {
            background = glass(cardC, uiRadius, if (dark) 238 else 248)
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(-1, boxH)
            addView(msgBox)
            // inner box wins touch over the outer page scroll
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                        scrollView?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        scrollView?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
        }
        commChatMsgBox = msgBox; commChatScroll = chatScroll
        body.addView(chatScroll)
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
        }
        val et = input("说点什么…", commChatDraft).apply {
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    commChatDraft = s?.toString() ?: ""
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            minHeight = dp(48)
            maxLines = 3 // input box caps at 3 lines, never expands forever
        }
        inputRow.addView(et)
        val sendBtn = btn("发送", true) { }
        sendBtn.layoutParams = LinearLayout.LayoutParams(-2, -2)
            .apply { leftMargin = dp(8); topMargin = 0 }
        sendBtn.setPadding(dp(22), 0, dp(22), 0)
        sendBtn.setOnClickListener {
            val text = et.text.toString().trim()
            if (text.isEmpty()) { Haptics.error(this); status("先写点什么"); return@setOnClickListener }
            if (!commRequireAccount()) return@setOnClickListener
            val msg = ChatMessage("m${System.currentTimeMillis()}", comm.displayName,
                text, System.currentTimeMillis(), mine = true)
            comm.addMessage(msg)
            if (commChatShown.isEmpty()) msgBox.removeAllViews() // drop empty hint
            val bubble = commBubble(msg)
            msgBox.addView(bubble); commChatShown.add(msg)
            while (commChatShown.size > 120 && msgBox.childCount > 0) {
                msgBox.removeViewAt(0); commChatShown.removeAt(0)
            }
            bubble.alpha = 0f; bubble.translationY = dp(14).toFloat()
            bubble.scaleX = 0.96f; bubble.scaleY = 0.96f
            bubble.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(360).setInterpolator(OvershootInterpolator(0.8f)).start()
            et.setText("")
            Haptics.success(this)
            commChatScroll?.post { commChatScroll?.fullScroll(View.FOCUS_DOWN) }
        }
        inputRow.addView(sendBtn)
        body.addView(inputRow)
    }

    private fun commBubble(msg: ChatMessage): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (msg.mine) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        }
        if (!msg.mine) row.addView(AvatarView(this, msg.author, dark, msg.authorAvatar).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(9) }
        })
        // Spacer with weight pins the bubble column to its side and gives it
        // the full remaining width to measure against; without it the wrap
        // column was measured against the author line and CJK text (break
        // opportunity at every character) collapsed to a few characters wide.
        if (msg.mine) row.addView(Space(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (msg.mine) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(-2, -2)
        }
        col.addView(tv(
            if (msg.mine) "${msg.author} · ${commTimeAgo(msg.createdAt)}"
            else "${msg.author} · ${commTimeAgo(msg.createdAt)}",
            11.5f, true, 140).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(4) }
        })
        col.addView(tv(msg.text, 15f).apply {
            val bubbleBg = if (msg.mine) accent
                else (if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242))
            background = glass(bubbleBg, 20)
            setTextColor(if (msg.mine) ColorLib.onColor(accent) else textC)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(-2, -2)
            minWidth = dp(52)
            maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        })
        row.addView(col)
        if (!msg.mine) row.addView(Space(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        return row
    }

    // ---- 作品 ----
    private fun commWorks(body: LinearLayout) {
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        commSectionHeader(body, "作品", "＋ 发布我的作品") {
            if (!commRequireAccount()) return@commSectionHeader
            val preTitle = if (song.title.isNotEmpty())
                "${song.title}${if (song.artist.isNotEmpty()) " · ${song.artist}" else ""}" else ""
            commPublishSheet(
                "发布作品",
                preTitle,
                if (song.title.isNotEmpty())
                    "用 ${commTemplateName(style.template)} 模板剪的，${commAspectName(style.aspect)} 导出。"
                else "说说这支视频用了什么模板、什么歌…",
                "作品标题（歌名 · 歌手）", "介绍一下这支作品") { t, b ->
                val post = CommunityPost(
                    id = "u${System.currentTimeMillis()}", kind = 1,
                    author = comm.displayName, title = t, body = b,
                    createdAt = System.currentTimeMillis(), baseLikes = 0,
                    tags = listOf(commTemplateName(style.template)),
                    template = style.template, spectrumStyle = style.spectrumStyle,
                    fontFamily = style.fontFamily, aspect = style.aspect,
                    showTrans = style.showTrans, showSpectrum = style.showSpectrum,
                    showIntroDots = style.showIntroDots,
                    songTitle = song.title, songArtist = song.artist, mine = true)
                comm.addPost(post)
                Haptics.success(this)
                status("作品已发布到本机")
                commInsertCard(listBox, commPostCard(post, showThumb = true))
                scrollView?.post { scrollView?.smoothScrollTo(0, 0) }
            }
        }
        body.addView(tv("大家用 hANDs#dB 剪的歌词视频，来自云端社区。",
            12.5f, a = 145).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        })
        body.addView(listBox)
        for (post in comm.posts(1).sortedByDescending { it.createdAt })
            listBox.addView(commPostCard(post, showThumb = true))
    }

    // ---- 讨论 ----
    private fun commDiscussion(body: LinearLayout) {
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        commSectionHeader(body, "讨论", "＋ 发起讨论") {
            if (!commRequireAccount()) return@commSectionHeader
            commPublishSheet("发起讨论", "", "", "讨论标题", "把问题说清楚…") { t, b ->
                val post = CommunityPost(
                    id = "u${System.currentTimeMillis()}", kind = 2,
                    author = comm.displayName, title = t, body = b,
                    createdAt = System.currentTimeMillis(), baseLikes = 0, mine = true)
                comm.addPost(post)
                commExpanded.add(post.id)
                Haptics.success(this)
                status("讨论已发布到本机")
                commInsertCard(listBox, commPostCard(post, showThumb = false))
                scrollView?.post { scrollView?.smoothScrollTo(0, 0) }
            }
        }
        body.addView(listBox)
        for (post in comm.posts(2).sortedByDescending { it.createdAt })
            listBox.addView(commPostCard(post, showThumb = false))
    }

    // ---- 周榜 / 每周精选 ----
    private fun commWeekly(body: LinearLayout) {
        val cal = java.util.Calendar.getInstance()
        val week = cal.get(java.util.Calendar.WEEK_OF_YEAR)
        val year = cal.get(java.util.Calendar.YEAR)
        commSectionHeader(body, "每周精选 · 周榜", null)
        body.addView(tv("$year 年第 $week 周 · 全站按点赞 + 讨论热度排。",
            12.5f, a = 145).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
        })
        val chart = comm.allPosts().filter { it.kind != 2 }
            .sortedByDescending { commScore(it) }
        if (chart.isEmpty()) {
            body.addView(tv("还没有上榜内容，去广场发布第一个模板吧。", 14f, a = 150))
            return
        }
        // hero: this week's pick
        val hero = chart.first()
        val heroCard = card()
        heroCard.addView(tv("★ 本周精选", 12.5f, true, 170).apply {
            letterSpacing = 0.1f
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        })
        heroCard.addView(CommunityThumbView(this, hero, dark).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(210)).apply { bottomMargin = dp(14) }
        })
        heroCard.addView(tv(hero.title, 19f, true))
        heroCard.addView(tv(
            "${hero.author} · ${if (hero.kind == 0) "模板" else "作品"} · ♥ ${comm.likeCount(hero)} · 讨论 ${comm.replyCount(hero)}",
            13f, a = 150).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }
        })
        val heroLabel = tv("讨论 ${comm.replyCount(hero)}", 14f, true, 180)
        val heroReplies = commRepliesBox(hero, heroLabel)
        commActions(heroCard, hero, heroReplies, heroLabel) { row ->
            row.addView(smallBtn(if (hero.kind == 0) "去广场看" else "去作品看") {
                commSwitchSection(if (hero.kind == 0) 0 else 2)
            }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
        }
        heroCard.addView(heroReplies)
        body.addView(heroCard)

        body.addView(tv("本周榜单", 16f, true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        })
        chart.forEachIndexed { index, post ->
            val rowCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = glass(cardC, uiRadius, if (dark) 238 else 248)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
            }
            val rank = index + 1
            rowCard.addView(tv("$rank", if (rank <= 3) 22f else 17f, true,
                if (rank <= 3) 255 else 150).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(36), -2)
            })
            rowCard.addView(CommunityThumbView(this, post, dark).apply {
                layoutParams = LinearLayout.LayoutParams(dp(74), dp(54)).apply {
                    leftMargin = dp(6); rightMargin = dp(12)
                }
            })
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            col.addView(tv(post.title, 15f, true).apply { maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END })
            val delta = when {
                post.weeklyDelta == 99 -> "新上榜"
                post.weeklyDelta > 0 -> "↑ ${post.weeklyDelta}"
                post.weeklyDelta < 0 -> "↓ ${-post.weeklyDelta}"
                else -> "—"
            }
            col.addView(tv(
                "${post.author} · ${if (post.kind == 0) "模板" else "作品"} · $delta",
                12.5f, a = 145).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) }
            })
            rowCard.addView(col)
            val heart = LikeHeartView(this, comm.isLiked(post.id), textC)
            val countTv = tv("${comm.likeCount(post)}", 14f, true, 190)
            val likeBox = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            likeBox.addView(heart); likeBox.addView(countTv)
            likeBox.setOnClickListener {
                val now = comm.toggleLike(post.id)
                heart.liked = now; heart.playPop()
                if (now) Haptics.toggleOn(this) else Haptics.toggleOff(this)
                countTv.text = "${comm.likeCount(post)}"
            }
            rowCard.addView(likeBox)
            pressAnim(rowCard)
            rowCard.setOnClickListener {
                commSwitchSection(if (post.kind == 0) 0 else 2)
            }
            body.addView(rowCard)
        }
    }

    // ---- 编辑器 · 自定义模板（拖拽） ----
    private fun commEditor(body: LinearLayout) {
        commSectionHeader(body, "自定义模板编辑器", null)
        body.addView(tv("拖动封面、歌词、标题、频谱摆位置，吸附中心线会震一下。草稿自动存本机；保存后可分享到广场（本机）。",
            12.5f, a = 145).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        })
        val draft = comm.editorDraft() ?: EditorTemplate.defaultDraft()
        val nameEt = input("模板名字", draft.name)
        body.addView(nameEt)
        // aspect switch: canvas height springs in place
        val canvas = EditorCanvasView(this, dark).apply {
            elements = draft.elements
            contentDescription = "模板画布，拖动元素排版"
        }
        fun canvasHeight(aspect: Int): Int {
            val w = resources.displayMetrics.widthPixels - dp(40)
            return when (aspect) { 1, 3 -> min(w * 16 / 9, dp(520)); 2 -> w; else -> w * 9 / 16 }
        }
        canvas.layoutParams = LinearLayout.LayoutParams(-1, canvasHeight(draft.aspect))
            .apply { topMargin = dp(12) }
        val aspectRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        val aspectChips = mutableListOf<TextView>()
        fun paintAspect() {
            aspectChips.forEachIndexed { i, chip ->
                val sel = i == draft.aspect
                chip.background = glass(
                    if (sel) accent
                    else (if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242)), 18)
                chip.setTextColor(
                    if (sel) ColorLib.onColor(accent) else alpha(textC, 170))
            }
        }
        listOf("16:9 横屏", "9:16 竖屏", "1:1 方形").forEachIndexed { i, label ->
            val chip = tv(label, 13.5f, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(8))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
            }
            pressAnim(chip)
            chip.setOnClickListener {
                if (draft.aspect == i) return@setOnClickListener
                Haptics.selection(this)
                draft.aspect = i; paintAspect()
                val fromH = canvas.height; val toH = canvasHeight(i)
                ValueAnimator.ofInt(fromH, toH).apply {
                    duration = 420; interpolator = OvershootInterpolator(0.55f)
                    addUpdateListener {
                        canvas.layoutParams = LinearLayout.LayoutParams(-1, it.animatedValue as Int)
                            .apply { topMargin = dp(12) }
                    }; start()
                }
                draft.name = nameEt.text.toString().trim().ifEmpty { draft.name }
                comm.saveEditorDraft(draft)
            }
            aspectChips.add(chip); aspectRow.addView(chip)
        }
        paintAspect()
        body.addView(aspectRow)
        body.addView(canvas)

        // selected element controls (refilled in place on selection change)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(controls)
        fun persistDraft() {
            draft.name = nameEt.text.toString().trim().ifEmpty { "我的模板" }
            comm.saveEditorDraft(draft)
        }
        fun fillControls() {
            controls.removeAllViews()
            val el = draft.elements.firstOrNull { it.id == canvas.selectedId }
            if (el == null) {
                controls.addView(tv("点选一个元素可以改大小、文字、层级；点素材库往画布上加。",
                    12.5f, a = 140).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
                })
                return
            }
            controls.addView(tv("已选中：${editorKindLabel(el.kind)}", 14f, true).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
            })
            if (el.kind in listOf("title", "lyric", "sticker")) {
                val textEt = input("元素文字", el.text)
                controls.addView(textEt)
                controls.addView(smallBtn("应用文字") {
                    el.text = textEt.text.toString().trim()
                    canvas.refresh(); persistDraft()
                    Haptics.success(this); status("文字已更新")
                })
            }
            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            btnRow.addView(smallBtn("缩小") {
                el.scale = (el.scale - 0.12f).coerceAtLeast(0.4f)
                canvas.refresh(); persistDraft(); Haptics.detent(this)
            })
            btnRow.addView(smallBtn("放大") {
                el.scale = (el.scale + 0.12f).coerceAtMost(2.4f)
                canvas.refresh(); persistDraft(); Haptics.detent(this)
            })
            btnRow.addView(smallBtn("上移一层") {
                val idx = draft.elements.indexOf(el)
                if (idx >= 0 && idx < draft.elements.lastIndex) {
                    draft.elements.removeAt(idx); draft.elements.add(idx + 1, el)
                    canvas.refresh(); persistDraft(); Haptics.selection(this)
                } else Haptics.thud(this, 0.6f)
            })
            btnRow.addView(smallBtn("删除元素") {
                draft.elements.remove(el)
                canvas.selectedId = null; canvas.refresh(); persistDraft()
                Haptics.toggleOff(this); status("元素已删除")
                fillControls()
            })
            controls.addView(btnRow)
            controls.alpha = 0f; controls.translationY = dp(8).toFloat()
            controls.animate().alpha(1f).translationY(0f).setDuration(280)
                .setInterpolator(OvershootInterpolator(0.7f)).start()
        }
        canvas.onSelect = { fillControls() }
        canvas.onChanged = { persistDraft() }
        fillControls()

        // asset library
        body.addView(tv("素材库", 16f, true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20); bottomMargin = dp(4) }
        })
        for ((cat, assets) in EDITOR_ASSETS) {
            body.addView(fieldLabel(cat))
            val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (asset in assets) {
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = inset(18)
                    setPadding(dp(6), dp(12), dp(6), dp(12))
                    layoutParams = LinearLayout.LayoutParams(dp(76), -2).apply { rightMargin = dp(8) }
                }
                tile.addView(tv(asset.glyph, 20f, true).apply { gravity = Gravity.CENTER })
                tile.addView(tv(asset.label, 12f, true, 175).apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(5) }
                })
                pressAnim(tile)
                tile.setOnClickListener {
                    val el = EditorElement(
                        id = "e${System.currentTimeMillis()}${draft.elements.size}",
                        kind = asset.kind,
                        x = 0.5f, y = 0.5f, scale = 1f,
                        text = asset.defaultText, variant = asset.variant)
                    draft.elements.add(el)
                    canvas.selectedId = el.id
                    canvas.refresh(); canvas.popElement(el)
                    persistDraft(); fillControls()
                    Haptics.toggleOn(this)
                    status("已添加${asset.label}，拖动它摆位置")
                }
                strip.addView(tile)
            }
            body.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
                addView(strip)
            })
        }

        // save / share / reset
        val savedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fillSaved() {
            savedBox.removeAllViews()
            val saved = comm.savedTemplates()
            if (saved.isEmpty()) {
                savedBox.addView(tv("还没有保存的自定义模板。摆好后点「保存模板」。",
                    13f, a = 140).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
                })
                return
            }
            for (t in saved) {
                val rowCard = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = glass(cardC, uiRadius, if (dark) 238 else 248)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                col.addView(tv(t.name, 15f, true))
                col.addView(tv("${commAspectName(t.aspect)} · ${t.elements.size} 个元素 · ${commTimeAgo(t.createdAt)}",
                    12.5f, a = 145).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) }
                })
                rowCard.addView(col)
                rowCard.addView(smallBtn("载入") {
                    comm.saveEditorDraft(t.copy(id = "draft",
                        elements = t.elements.map { it.copy() }.toMutableList()))
                    Haptics.selection(this); status("已载入「${t.name}」")
                    fillCommBody(animateEntrance = false)
                }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
                rowCard.addView(smallBtn("分享到广场") {
                    if (!commRequireAccount()) return@smallBtn
                    val post = CommunityPost(
                        id = "u${System.currentTimeMillis()}", kind = 0,
                        author = comm.displayName, title = t.name,
                        body = "自定义布局模板，${commAspectName(t.aspect)}，${t.elements.size} 个元素。在编辑器里打开就能改。",
                        createdAt = System.currentTimeMillis(), baseLikes = 0,
                        tags = listOf("自定义", commAspectName(t.aspect)),
                        aspect = t.aspect, mine = true, layoutJson = t.layoutJson())
                    comm.addPost(post)
                    Haptics.success(this)
                    status("已分享到广场")
                    commSwitchSection(0)
                }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) } })
                rowCard.addView(smallBtn("删除") {
                    comm.deleteTemplate(t.id)
                    Haptics.toggleOff(this); status("模板已删除")
                    fillSaved()
                }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) } })
                savedBox.addView(rowCard)
            }
        }
        body.addView(btn("保存模板", true) {
            persistDraft()
            val toSave = draft.copy(
                id = "t${System.currentTimeMillis()}",
                elements = draft.elements.map { it.copy() }.toMutableList(),
                createdAt = System.currentTimeMillis())
            comm.saveTemplate(toSave)
            Haptics.success(this)
            status("模板「${toSave.name}」已存本机")
            fillSaved()
        })
        val editorBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        editorBtnRow.addView(smallBtn("分享当前布局到广场") {
            if (!commRequireAccount()) return@smallBtn
            persistDraft()
            val post = CommunityPost(
                id = "u${System.currentTimeMillis()}", kind = 0,
                author = comm.displayName, title = draft.name,
                body = "自定义布局模板，${commAspectName(draft.aspect)}，${draft.elements.size} 个元素。在编辑器里打开就能改。",
                createdAt = System.currentTimeMillis(), baseLikes = 0,
                tags = listOf("自定义", commAspectName(draft.aspect)),
                aspect = draft.aspect, mine = true, layoutJson = draft.layoutJson())
            comm.addPost(post)
            Haptics.success(this)
            status("已分享到广场")
            commSwitchSection(0)
        })
        editorBtnRow.addView(smallBtn("重置画布") {
            comm.saveEditorDraft(EditorTemplate.defaultDraft())
            Haptics.toggleOff(this); status("画布已重置")
            fillCommBody(animateEntrance = false)
        })
        body.addView(editorBtnRow)
        body.addView(tv("我的模板", 16f, true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) }
        })
        body.addView(savedBox)
        fillSaved()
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
            settingsRow(g2, "✦", "AI 接口", if (aiConfig().valid) "${aiProvider(aiProviderId).label} · $aiModel" else "免费接口", "ai")
            settingsRow(g2, "⌕", "搜索设置", if (SpotifyApi.configured(this)) "接口 / 账号 / Spotify 已填" else "接口 / 账号 / Spotify", "search")
            settingsRow(g2, "ⓘ", "关于", "${HotUpdate.currentVersionName(this)} · 更新", "about", last = true)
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
                c.addView(tv("深色为纯黑底。底色不变，只换一个强调色：按钮、滑杆、导航、剪切把手都跟随。", 12.5f, a = 145))
                c.addView(fieldLabel("配色方案"))
                val schemeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val schemeDots = mutableListOf<TextView>()
                fun paintSchemes() {
                    schemeDots.forEachIndexed { i, dot ->
                        val sel = i == schemeIdx
                        val col = if (dark) schemes[i].darkAccent else schemes[i].lightAccent
                        dot.background = glass(col, 22)
                        dot.text = if (sel) "✓" else ""
                        dot.setTextColor(if (luminance(col) > 0.45) Color.BLACK else Color.WHITE)
                        dot.animate().scaleX(if (sel) 1.12f else 1f)
                            .scaleY(if (sel) 1.12f else 1f).setDuration(220)
                            .setInterpolator(OvershootInterpolator(1.4f)).start()
                    }
                }
                schemes.forEachIndexed { i, scheme ->
                    val dot = tv("", 15f, true).apply {
                        gravity = Gravity.CENTER
                        contentDescription = "配色 ${scheme.name}"
                        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                            .apply { rightMargin = dp(8) }
                    }
                    pressAnim(dot)
                    dot.setOnClickListener {
                        if (schemeIdx == i) return@setOnClickListener
                        Haptics.selection(this)
                        schemeIdx = i; saveSettings(); paintSchemes()
                        status("配色：${scheme.name}")
                        // repaint in place: rebuild only this page's colors
                        content.post { buildUi(animate = false, preserveScroll = true) }
                    }
                    schemeDots.add(dot); schemeRow.addView(dot)
                }
                paintSchemes()
                c.addView(HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                    addView(schemeRow)
                })
                c.addView(tv("当前：${schemes[schemeIdx].name} · 与底色对比度 " +
                    "%.1f:1".format(ColorLib.contrast(accent, bg)), 12.5f, a = 150))
                // Professional color library: harmony partners + tonal scale
                // of the current accent (preview only; UI keeps one accent).
                c.addView(fieldLabel("色彩和谐"))
                val harmonyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                ColorLib.harmony(accent).forEach { (label, col) ->
                    harmonyRow.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        addView(View(this@MainActivity).apply {
                            background = glass(col, 14)
                            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                                .apply { bottomMargin = dp(4) }
                        })
                        addView(tv(label, 10.5f, a = 150).apply { gravity = Gravity.CENTER })
                    })
                }
                c.addView(harmonyRow)
                c.addView(fieldLabel("色阶"))
                val tonalRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                ColorLib.tonal(accent).forEach { col ->
                    tonalRow.addView(View(this).apply {
                        background = glass(col, 10)
                        layoutParams = LinearLayout.LayoutParams(0, dp(26), 1f)
                            .apply { rightMargin = dp(6) }
                    })
                }
                c.addView(tonalRow)
                slider(c, "圆角", uiRadius.toFloat(), 12f, 36f, { "%.0f".format(it) }) { uiRadius = it.toInt() }
                slider(c, "界面字号", uiFontScale, 0.85f, 1.2f, { "%.0f%%".format(it * 100) }) { uiFontScale = it }
            }
            "export" -> {
                subHeader("导出规格")
                val c = card(); content.addView(c)
                c.addView(fieldLabel("分辨率"))
                segmented(c, listOf("720p", "1080p", "2K", "4K"), listOf(720,1080,1440,2160).indexOf(res).coerceAtLeast(0)) {
                    res = listOf(720,1080,1440,2160)[it]
                }
                c.addView(fieldLabel("帧率"))
                segmented(c, listOf("30fps", "60fps", "120fps高帧率"), listOf(30, 60, 120).indexOf(fps).let { if (it < 0) 1 else it }) { fps = listOf(30, 60, 120)[it] }
                c.addView(fieldLabel("视频码率"))
                segmented(c, listOf("流畅", "主流", "高码率", "极致"), videoBitrateTier) { videoBitrateTier = it }
                c.addView(fieldLabel("音频码率"))
                segmented(c, listOf("192k", "256k", "320k", "源音质"), listOf(192,256,320,0).indexOf(audioBitrateKbps).let { if (it < 0) 2 else it }) {
                    audioBitrateKbps = listOf(192,256,320,0)[it]
                }
                c.addView(fieldLabel("母带响度 LUFS"))
                segmented(c, listOf("原音量", "-23", "-16", "-14", "-11"), loudnessTier.ordinal) {
                    setLoudnessTier(LoudnessTier.values()[it])
                }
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
            "search" -> {
                subHeader("搜索设置")
                val c = card(); content.addView(c)
                c.addView(tv("搜索接口、音源账号和 Spotify 曲库凭据都在这里填，生成页只留搜索框。", 12.5f, a = 145))
                pickerEntry(c, "⇄", "搜索接口", "自定义接口") { mdlRemoteDialog() }
                pickerEntry(c, "◉", "音源账号", "账号") { mdlAccountDialog() }
                pickerEntry(c, "♫", "Spotify", if (SpotifyApi.configured(this)) "已填凭据" else "未填") { mdlSpotifyDialog() }
            }
            "ai" -> {
                subHeader("AI 接口")
                val c = card(); content.addView(c)
                c.addView(tv("两套接口分工：上面是文本 AI（歌词分析/标题文案/MV 指令，可选免费接口）；" +
                    "下面多 Key 多模型是生成管线（智谱视觉/生图/生视频 + 备用文本）。" +
                    "Key 全部用 AndroidKeyStore AES-GCM 加密只存在本机，只发给服务商官方地址，不内嵌、不上传。", 12.5f, a = 150))
                val baseEt = input("https://api.openai.com/v1", aiBaseUrl)
                val modelEt = input("模型名，可手填", aiModel)
                val keyEt = input("sk-…", "")
                keyEt.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                fun refreshKeyHint() {
                    val p = aiProvider(aiProviderId)
                    keyEt.hint = when {
                        p.id == "free" -> "免费接口不用 Key"
                        aiKeyFor(p.id).isNotEmpty() -> "已保存（输入新 Key 可替换）"
                        else -> p.keyHint
                    }
                    keyEt.setText("")
                }
                pickerEntry(c, "✦", "服务商", aiProvider(aiProviderId).label) { entryValue ->
                    showPickerSheet("AI 服务商") { box ->
                        box.addView(tv("均为官方 API Key 接口；Claude 走 Anthropic 官方 Messages API，" +
                            "其余走各家官方 OpenAI 兼容端点。", 12.5f, a = 150))
                        val paints = mutableListOf<() -> Unit>()
                        for (p in AI_PROVIDERS) {
                            paints += pickerRow(box, "✦", p.label, { aiProviderId == p.id }) {
                                if (aiProviderId == p.id) return@pickerRow
                                Haptics.selection(this@MainActivity)
                                aiProviderId = p.id
                                if (p.baseUrl.isNotEmpty()) baseEt.setText(p.baseUrl)
                                if (p.models.isNotEmpty() && modelEt.text.toString() !in p.models)
                                    modelEt.setText(p.models.first())
                                entryValue.text = p.label
                                refreshKeyHint()
                                paints.forEach { it() }
                            }
                        }
                    }
                }
                c.addView(fieldLabel("Base URL（官方端点，可改）")); c.addView(baseEt)
                c.addView(fieldLabel("模型（可手填）")); c.addView(modelEt)
                val modelRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                modelRow.addView(smallBtn("选择模型") {
                    val p = aiProvider(aiProviderId)
                    if (p.models.isEmpty()) status("免费接口不用选模型")
                    else showPickerSheet("${p.label} 模型") { box ->
                        val paints = mutableListOf<() -> Unit>()
                        for (m in p.models) {
                            paints += pickerRow(box, "Aa", m, { modelEt.text.toString() == m }) {
                                Haptics.selection(this@MainActivity)
                                modelEt.setText(m); paints.forEach { it() }
                            }
                        }
                        box.addView(tv("也可以直接在上方输入框手填任意模型名。", 12.5f, a = 150))
                    }
                })
                modelRow.addView(smallBtn("拉取模型列表") {
                    val p = aiProvider(aiProviderId)
                    val probe = AiConfig(baseEt.text.toString().trim().ifBlank { p.baseUrl },
                        modelEt.text.toString().trim().ifBlank { "probe" },
                        keyEt.text.toString().trim().ifEmpty { aiKeyFor(p.id) }, p.id)
                    if (p.id == "free" || probe.apiKey.isBlank()) status("先填 API Key 再拉取")
                    else {
                        status("拉取 ${p.label} 模型列表…")
                        thread {
                            val models = try { aiListModels(probe) }
                                catch (e: Exception) { runOnUiThread { status("拉取失败：${e.message}") }; emptyList() }
                            if (models.isNotEmpty()) runOnUiThread {
                                showPickerSheet("${p.label} 模型（${models.size}）") { box ->
                                    val paints = mutableListOf<() -> Unit>()
                                    for (m in models.take(80)) {
                                        paints += pickerRow(box, "Aa", m, { modelEt.text.toString() == m }) {
                                            Haptics.selection(this@MainActivity)
                                            modelEt.setText(m); paints.forEach { it() }
                                        }
                                    }
                                }
                            }
                        }
                    }
                })
                c.addView(modelRow)
                c.addView(fieldLabel("API Key（加密存本机）")); c.addView(keyEt)
                refreshKeyHint()
                fun saveAi() {
                    aiBaseUrl = baseEt.text.toString().trim()
                    aiModel = modelEt.text.toString().trim()
                    val k = keyEt.text.toString().trim()
                    if (k.isNotEmpty() && aiProviderId != "free") {
                        putSecret("ai_key_$aiProviderId", k); keyEt.setText(""); refreshKeyHint()
                    }
                    saveSettings()
                }
                c.addView(btn("保存 AI 接口", true) {
                    saveAi()
                    status(if (aiConfig().valid) "AI 接口已保存：${aiProvider(aiProviderId).label} · $aiModel"
                        else "已保存（未填全，仍用免费接口）")
                })
                val aiRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                aiRow.addView(smallBtn("测试连接") {
                    saveAi()
                    if (!aiConfig().valid) status("先选服务商并填模型和 Key")
                    else {
                        status("AI 接口测试中…")
                        val cfg = aiConfig()
                        thread {
                            val r = try { "连接正常：" + aiTestConnection(cfg) }
                                catch (e: Exception) { "连接失败：${e.message}" }
                            runOnUiThread { status(r) }
                        }
                    }
                })
                aiRow.addView(smallBtn("清除 Key") {
                    putSecret("ai_key_$aiProviderId", "")
                    if (aiProviderId == "custom") putSecret("ai_api_key", "")
                    refreshKeyHint(); status("已清除 ${aiProvider(aiProviderId).label} 的 Key")
                })
                c.addView(aiRow)
                // 多 key 多模型: 每 provider 一槽, 逐个保存/测试, 状态逐项显示
                c.addView(fieldLabel("多 Key 多模型（智谱默认，备用自动切换）"))
                c.addView(tv("生成管线走智谱一套（文本/视觉/生图/生视频，bigmodel.cn 免费申请）；备用槽只有文本模型，" +
                    "生图/生视频调不了备用 Key。测试连接会逐个模型发一次真实最小调用，显示可用/不可用+原因+耗时" +
                    "（生视频只提交任务确认受理，不等生成）。粘贴自动去空格。", 12.5f, a = 160))
                for (slot in AI_PROVIDER_SLOTS) {
                    val saved = getSecret(slot.secret)
                    val stateTv = tv("${slot.label}：${if (saved.isBlank()) "未填" else "已保存，点测试连接验证"}", 12.5f, a = 170)
                    c.addView(stateTv)
                    val et = input(if (saved.isNotEmpty()) "已保存（输入新 Key 可替换）" else "${slot.label} API Key", "")
                    c.addView(et)
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    row.addView(smallBtn("保存") {
                        val k = et.text.toString().replace(Regex("\\s+"), "")
                        if (k.isNotEmpty()) { putSecret(slot.secret, k); et.setText("") }
                        stateTv.text = "${slot.label}：${if (getSecret(slot.secret).isBlank()) "未填" else "已保存（本机加密）"}"
                    })
                    row.addView(smallBtn("测试连接") {
                        val k = et.text.toString().replace(Regex("\\s+"), "")
                            .ifEmpty { getSecret(slot.secret) }
                        stateTv.text = "${slot.label}：测试中…逐个模型真实调用（生图/生视频稍慢）"
                        thread { val r = testProviderKey(slot, k)
                            runOnUiThread { stateTv.text = r } }
                    })
                    row.addView(smallBtn("申请入口") {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(slot.applyUrl))) })
                    row.addView(smallBtn("清除") { putSecret(slot.secret, "")
                        stateTv.text = "${slot.label}：未填" })
                    c.addView(row)
                }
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
                    song = Song(); style = Style(); res = 1440; fps = 60; videoBitrateTier = 1; audioBitrateKbps = 320; offset = 0f; resetTrim()
                    coverTitles = ""; transSource = "—"; buildUi()
                    status("已恢复默认：2K60 大封面 翻译+频谱 水印 @hANDs_dB")
                })
                c.addView(tv("草稿含歌曲、歌词、对齐、版式、水印、调色盘；不含音频文件。设置会自动保存。", 12f, a = 150))
            }
            else -> {
                subHeader("关于")
                val c = card(); content.addView(c)
                c.addView(tv("hANDs#dB", 20f, true))
                c.addView(tv("版本 ${HotUpdate.currentVersionName(this)}\nKotlin 原生，Whisper 本地对齐：tiny 内置，base/small 首次下载后离线。\n强制对齐 + 逐词时间戳，歌词语言自动识别。\n音频本地上传，不提供在线下载。\n默认纯黑底 · 2K 60fps · 大封面 · 翻译+频谱 · 水印 @hANDs_dB", 13.5f, a = 170))
                val m = HotUpdate.current
                c.addView(tv("更新", 17f, true).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) }
                })
                c.addView(tv("更新 v${m.hotVersion} · 小组件不用重装：配色、今日挑战题库、公告、功能开关，云端下发后原地生效。大版本（原生代码变化）会在这里提示下载新安装包。", 13f, a = 160))
                if (m.notes.isNotEmpty()) {
                    c.addView(tv("本次更新内容", 14f, true).apply {
                        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
                    })
                    c.addView(tv(m.notes, 13.5f, a = 180))
                }
                if (m.announcement.isNotEmpty())
                    c.addView(tv(m.announcement, 13.5f, true).apply {
                        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
                    })
                val statusHot = tv(HotUpdate.lastStatus, 13f, a = 160)
                c.addView(btn("↻  检查更新", true) {
                    statusHot.text = "检查中…"
                    thread {
                        val msg = HotUpdate.check(this, force = true)
                        runOnUiThread { statusHot.text = msg; status(msg); buildUi(preserveScroll = true); showPopupAnnounces() }
                    }
                })
                c.addView(statusHot)
                if (m.apkVersionCode > HotUpdate.currentVersionCode(this) && m.apkUrl.isNotEmpty()) {
                    c.addView(tv("新版 ${m.apkVersionName}：${m.apkNotes}", 13.5f, true))
                    val dlStatus = tv(
                        if (UpdateInstaller.downloading) UpdateInstaller.progressText else "", 13f, a = 170)
                    val dlBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progress = UpdateInstaller.progressPct.coerceAtLeast(0)
                        visibility = if (UpdateInstaller.downloading) View.VISIBLE else View.GONE
                        layoutParams = LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(8) }
                    }
                    val dest = UpdateInstaller.apkFile(this, m.apkVersionName)
                    val already = UpdateInstaller.verify(dest, m.apkSize, m.apkSha256)
                    lateinit var dlBtn: Button
                    lateinit var cancelBtn: Button
                    fun refreshDlUi() {
                        dlBar.visibility = if (UpdateInstaller.downloading) View.VISIBLE else View.GONE
                        cancelBtn.visibility = if (UpdateInstaller.downloading) View.VISIBLE else View.GONE
                        dlBtn.isEnabled = !UpdateInstaller.downloading
                        dlBtn.text = when {
                            UpdateInstaller.downloading -> "下载中…"
                            UpdateInstaller.verify(dest, m.apkSize, m.apkSha256) ->
                                "⤓  安装 v${m.apkVersionName}（已下载，校验通过）"
                            else -> "⤓  下载并安装 v${m.apkVersionName}"
                        }
                    }
                    dlBtn = btn(if (already) "⤓  安装 v${m.apkVersionName}（已下载，校验通过）"
                                else "⤓  下载并安装 v${m.apkVersionName}", true) {
                        if (UpdateInstaller.verify(dest, m.apkSize, m.apkSha256)) {
                            launchInstaller(dest)
                        } else if (!UpdateInstaller.downloading) {
                            dlStatus.text = "开始下载…"; refreshDlUi()
                            thread {
                                val err = UpdateInstaller.download(m.apkUrl, dest, m.apkSize, m.apkSha256) { pct, text ->
                                    runOnUiThread {
                                        dlBar.progress = pct.coerceAtLeast(0); dlStatus.text = text
                                    }
                                }
                                runOnUiThread {
                                    if (err == null) {
                                        dlStatus.text = "下载完成，校验通过，正在打开安装器…"
                                        status("新版 ${m.apkVersionName} 已下载，确认安装即可覆盖升级")
                                        launchInstaller(dest)
                                    } else {
                                        dlStatus.text = err; status(err)
                                    }
                                    refreshDlUi()
                                }
                            }
                            // reflect the downloading state immediately (in place, no rebuild)
                            dlBar.visibility = View.VISIBLE
                            cancelBtn.visibility = View.VISIBLE
                            dlBtn.isEnabled = false; dlBtn.text = "下载中…"
                        }
                    }
                    cancelBtn = btn("取消下载") {
                        UpdateInstaller.cancelRequested = true
                        dlStatus.text = "正在取消…"
                    }.apply { visibility = View.GONE }
                    c.addView(dlBtn); c.addView(dlBar); c.addView(dlStatus); c.addView(cancelBtn)
                    if (already) dlStatus.text = "安装包已在本机，点上面直接安装。"
                } else c.addView(tv("安装包已是最新（${HotUpdate.currentVersionName(this)}）。", 13f, a = 150))
            }
        }
    }

    /** Hand a verified APK to the system installer (overwrite upgrade). */
    private fun launchInstaller(apk: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            status("先允许 hANDs#dB 安装应用，回来再点安装")
            try {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)) }
                catch (e2: Exception) { status("打不开系统设置，请到 设置→应用→hANDs#dB 里允许安装未知应用") }
            }
            return
        }
        try {
            val uri = Uri.parse("content://com.hands.db.apkprovider/${apk.name}")
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) { status("拉不起安装器：${e.message}") }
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
    private var navTapDownX = 0f; private var navTapDownY = 0f
    private var navTapDownMs = 0L; private var navTapWasHidden = false
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // 底栏隐藏后只有点按一下才恢复：按下只记录，抬起时位移小、
        // 时长短才算点按；滚动拖动不恢复（旧版按下即恢复会与滚动
        // 隐藏打架，来回跳）。触摸照常传递，不吞点击。
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                navTapDownX = ev.x; navTapDownY = ev.y
                navTapDownMs = ev.eventTime; navTapWasHidden = navHidden
            }
            MotionEvent.ACTION_UP -> {
                if (navTapWasHidden && navHidden &&
                    ev.eventTime - navTapDownMs < 350 &&
                    kotlin.math.abs(ev.x - navTapDownX) < dp(12) &&
                    kotlin.math.abs(ev.y - navTapDownY) < dp(12)) {
                    setNavHidden(false)
                }
                navTapWasHidden = false
            }
            MotionEvent.ACTION_CANCEL -> navTapWasHidden = false
        }
        return super.dispatchTouchEvent(ev)
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (glassMenu != null) hideGlassMenu()
        else if (previewOverlayFull != null) animatePreviewExpand(0f)
        else if (tab == 4 && settingsPage != null) { settingsPage = null; buildUi(animate = true, preserveScroll = false) }
        else if (tab != 0) goPage(0) // 其他栏返回生成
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
                    // 本地文件自己也常常带封面（mp3 的 APIC / flac 的 PICTURE / m4a 的 covr）
                    val emb = try {
                        val mmr = android.media.MediaMetadataRetriever()
                        mmr.setDataSource(this, uri)
                        val b = try { mmr.embeddedPicture } finally { mmr.release() }
                        b?.takeIf { it.size > 1024 }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    } catch (e: Exception) { null }
                    runOnUiThread {
                        pcm = p
                        if (p != null) onPcmLoaded(p) else audioFeatures = null
                        loadedAudioUri = if (p != null) uri else null
                        loadedAudioPath = ""
                        if (p != null) {
                            envelope = p.envelope()
                            song = if (song.cover == null && emb != null)
                                song.copy(duration = p.duration, cover = emb)
                            else song.copy(duration = p.duration)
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
                            previewPlaying = false
                            status("音频已载入 ${audioName} ${"%.0f".format(p.duration)}s，预览带声音，可在第 2 步对齐")
                            buildUi()
                        } else status("音频解码失败")
                    }
                }
            }
            6 -> thread {
                try {
                    val bmp = contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it)
                    }
                    runOnUiThread {
                        if (bmp != null) {
                            val bytes = comm.setAvatarFromBitmap(bmp)
                            status("头像已上传（压缩到约 ${bytes / 1024} KB）")
                            if (tab == 3) commFillAccount?.invoke() else buildUi()
                        } else status("头像读取失败")
                    }
                } catch (e: Exception) { runOnUiThread { status("头像读取失败") } }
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
                                val enhanced = isEnhancedLrc(text)
                                song.cues = if (enhanced) parseEnhancedLrc(text)
                                    else importLyrics(text, pcm?.duration ?: song.duration)
                                transSource = "导入歌词 · " + transCoverage(song)
                                status("歌词已导入 ${song.cues.size} 行" +
                                    if (enhanced) "（逐字时间已保留）" else "")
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

    // ==================== 搜索下载（多源搜索 → 断点续传下载 → 载入生成页） ====================
    // 框架照 LenoMusic 的思路搬过来（音源契约、Range 续传、打分匹配、命名模板），
    // 协议实现是本项目自己的，见 MusicSource.kt 顶部注释。

    private var mdlQuery = ""
    private var mdlResults: List<MTrack> = emptyList()
    private var mdlNotes: Map<String, String> = emptyMap()
    private var mdlMsg = ""
    private var mdlSearching = false
    private var mdlLoadAfter = ""
    private var mdlMsgTv: TextView? = null
    private var mdlResultBox: LinearLayout? = null
    private var mdlSrcBtn: Button? = null             // 音源 ↓ 下拉按钮
    private var mdlSrcNoteTv: TextView? = null
    private var songInputLocked: SongInputMode? = null
    private var songInputVerdict = SongInputVerdict(SongInputMode.KEYWORD)
    private var mdlResultScroll: ScrollView? = null   // 结果区固定视高，内部滚，不把整页顶长
    private var mdlSrc = "all"                        // 当前选中的音源：all / netease / tencent / …
    private val mdlCovCache = HashMap<String, Bitmap>()   // 搜索结果封面缓存
    private val mdlCovPool = java.util.concurrent.Executors.newFixedThreadPool(3)
    private var mdlTaskBox: LinearLayout? = null
    private var mdlImportBox: LinearLayout? = null
    private var mdlImportEt: EditText? = null
    private var mdlImportHits: List<ImportHit> = emptyList()
    private var mdlImportProg = 0 to 0
    private val mdlRows = HashMap<String, Array<View>>()
    private val mdlState = HashMap<String, DlState>()


    private fun mdlSummary(): String {
        val tasks = MusicDownload.snapshot()
        val running = tasks.count { it.state == DlState.RUNNING || it.state == DlState.QUEUED }
        val done = tasks.count { it.state == DlState.DONE }
        return when {
            mdlSearching -> "搜索中…"
            running > 0 -> "下载中 $running"
            done > 0 -> "已下 $done"
            mdlResults.isNotEmpty() -> "${mdlResults.size} 条结果"
            else -> "网易云可用"
        }
    }


    /**
     * 单输入框合并（军团联合产出方案整合）：歌名/歌手/链接/口令一个框。
     * 芯片显示识别模式、点按强制切换纠正；主按钮随模式原地变形；
     * 粘贴只识别不自动执行；音源下拉链接态置灰不位移；历史分栏回填。
     * 识别规则见 SongInput.kt（审稿裁决版，禁止域名后缀泛匹配）。
     */
    private fun mergedSongInput(c: LinearLayout, applySong: (Song) -> Unit) {
        c.addView(fieldLabel("搜歌 / 粘链接"))
        val initial = linkText.ifEmpty { mdlQuery }
        val (wrap, et) = clearableInput("歌名 / 歌手 / 音乐链接 / 分享口令", initial) {
            linkText = ""; mdlQuery = ""; songInputLocked = null
        }
        et.setPadding(dp(20), dp(16), dp(150), dp(16))
        et.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        // 模式芯片（框内右侧，清除按钮左侧）
        val chip = tv("关键词", 13f, true).apply {
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-2, dp(36),
                Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(50) }
            setPadding(dp(14), 0, dp(14), 0)
            contentDescription = "输入模式，点按切换"
            pressAnim(this)
        }
        wrap.addView(chip)
        c.addView(wrap)
        c.addView(tv("支持网易云 · QQ · Spotify · Apple · YouTube", 12.5f, a = 160).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        })
        val hintTv = tv("", 12.5f, a = 160).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
            visibility = View.GONE
        }
        c.addView(hintTv)
        // 历史浮层（聚焦且空输入时原地展开，分最近搜索/最近链接）
        val histBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = inset(18); setPadding(dp(16), dp(10), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
        c.addView(histBox)
        lateinit var paintMode: () -> Unit
        lateinit var runAction: () -> Unit
        val mainBtn = btn("⌕  搜索候选", true) { runAction() }
        fun saveHistory(mode: SongInputMode, text: String) {
            val key = if (mode == SongInputMode.KEYWORD) "hist_search" else "hist_link"
            val old = uxPrefs().getString(key, "")!!.split("\n").filter { it.isNotBlank() }
            val next = (listOf(text) + old.filter { it != text }).take(6)
            uxPrefs().edit().putString(key, next.joinToString("\n")).apply()
        }
        fun fillHistory() {
            histBox.removeAllViews()
            var any = false
            for ((title, key, mode) in listOf(
                Triple("最近搜索", "hist_search", SongInputMode.KEYWORD),
                Triple("最近链接", "hist_link", SongInputMode.LINK))) {
                val items = uxPrefs().getString(key, "")!!.split("\n").filter { it.isNotBlank() }
                if (items.isEmpty()) continue
                any = true
                histBox.addView(tv(title, 12f, true, 150).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
                })
                for (item in items) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(-1, -2)
                    }
                    row.addView(tv(item, 14f).apply {
                        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        setPadding(0, dp(9), 0, dp(9))
                        setOnClickListener {
                            haptic(); songInputLocked = mode
                            et.setText(item); et.setSelection(item.length)
                            histBox.visibility = View.GONE; paintMode()
                        }
                    })
                    row.addView(tv("✕", 13f, true, 150).apply {
                        setPadding(dp(12), dp(9), dp(4), dp(9))
                        contentDescription = "删除这条历史"
                        setOnClickListener {
                            val rest = items.filter { it != item }
                            uxPrefs().edit().putString(key, rest.joinToString("\n")).apply()
                            fillHistory()
                        }
                    })
                    histBox.addView(row)
                }
            }
            if (any) histBox.addView(tv("清空历史", 12.5f, true, 150).apply {
                setPadding(0, dp(10), 0, dp(6))
                setOnClickListener {
                    uxPrefs().edit().remove("hist_search").remove("hist_link").apply()
                    histBox.visibility = View.GONE
                }
            })
            histBox.visibility = if (any && et.isFocused && et.text.isEmpty()) View.VISIBLE else View.GONE
            if (histBox.visibility == View.VISIBLE) {
                histBox.alpha = 0f; histBox.translationY = dp(8).toFloat()
                histBox.animate().alpha(1f).translationY(0f).setDuration(300)
                    .setInterpolator(OvershootInterpolator(0.7f)).start()
            }
        }
        paintMode = {
            val v = SongInputClassifier.classify(et.text.toString(), songInputLocked)
            songInputVerdict = v
            val (label, darkChip) = when (v.mode) {
                SongInputMode.KEYWORD -> (if (v.hasLinkHint) "含链接?" else "关键词") to false
                SongInputMode.LINK -> (if (v.extractedUrl != null &&
                    et.text.toString().trim() != v.extractedUrl) "链接·已提取" else "链接") to true
                SongInputMode.CODE -> "口令" to true
            }
            if (chip.text.toString() != label) {
                chip.animate().cancel()
                chip.scaleX = 0.86f; chip.scaleY = 0.86f
                chip.animate().scaleX(1f).scaleY(1f).setDuration(300)
                    .setInterpolator(OvershootInterpolator(1.2f)).start()
            }
            chip.text = label
            chip.background = if (darkChip) glass(accent, 18) else inset(18)
            chip.setTextColor(if (darkChip) ColorLib.onColor(accent) else textC)
            val btnLabel = if (v.mode == SongInputMode.KEYWORD) "⌕  搜索候选" else "♪  解析并生成"
            if (mainBtn.text.toString() != btnLabel) {
                mainBtn.animate().cancel(); mainBtn.alpha = 0.35f
                mainBtn.text = btnLabel
                mainBtn.animate().alpha(1f).setDuration(240)
                    .setInterpolator(DecelerateInterpolator(1.6f)).start()
            }
            hintTv.visibility = if (v.hasLinkHint && v.mode == SongInputMode.KEYWORD) View.VISIBLE else View.GONE
            if (hintTv.visibility == View.VISIBLE)
                hintTv.text = "检测到链接但不是支持的音乐平台，点芯片可强制按链接解析"
            // 音源下拉：仅关键词生效，链接/口令态置灰禁用不位移
            val srcOn = v.mode == SongInputMode.KEYWORD
            mdlSrcBtn?.let { b ->
                b.isEnabled = srcOn
                b.animate().alpha(if (srcOn) 1f else 0.4f).setDuration(260).start()
            }
            mdlSrcNoteTv?.visibility = if (srcOn) View.GONE else View.VISIBLE
        }
        runAction = {
            val text = et.text.toString().trim()
            if (text.isEmpty()) { status("先输入歌名、歌手或粘贴链接") }
            else {
            paintMode()
            val v = songInputVerdict
            linkText = text
            capsuleRetryAction = { runAction() }
            when (v.mode) {
                SongInputMode.KEYWORD -> {
                    if (v.hasLinkHint) {
                        status("含链接但非支持平台：点芯片切到链接，或改搜歌名")
                        showCapsule("含链接 · 点芯片按链接解析", { songInputLocked = SongInputMode.LINK; paintMode(); runAction() }, sticky = true)
                    } else {
                        saveHistory(v.mode, text); mdlDoSearch(text)
                    }
                }
                else -> {
                    saveHistory(v.mode, text)
                    status("生成中…")
                    val input = v.extractedUrl ?: text
                    thread {
                        try {
                            val s = fetchSong(input)
                            runOnUiThread { applySong(s) }
                        } catch (e: Exception) {
                            Haptics.error(this@MainActivity)
                            status("生成失败：${e.message}")
                            showCapsule("生成失败 · 可按关键词搜索",
                                { songInputLocked = SongInputMode.KEYWORD; paintMode(); mdlDoSearch(text) },
                                sticky = true)
                        }
                    }
                }
            }
            }
        }
        chip.setOnClickListener {
            haptic()
            // 一键纠正：关键词→链接→口令→关键词，手动锁定
            songInputLocked = when (songInputVerdict.mode) {
                SongInputMode.KEYWORD -> SongInputMode.LINK
                SongInputMode.LINK -> SongInputMode.CODE
                SongInputMode.CODE -> SongInputMode.KEYWORD
            }
            paintMode()
        }
        var debounce: Runnable? = null
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {
                val t = c?.toString() ?: ""
                linkText = t
                if (t.isEmpty()) { songInputLocked = null; fillHistory() }
                else histBox.visibility = View.GONE
                // 粘贴（一次插入较长文本）解除锁定并立即识别，只切模式不执行
                if (d > 12) { songInputLocked = null; paintMode(); return }
                debounce?.let { handler.removeCallbacks(it) }
                debounce = Runnable { paintMode() }
                handler.postDelayed(debounce!!, 400)
            }
            override fun afterTextChanged(e: android.text.Editable?) {}
        })
        et.setOnFocusChangeListener { _, has ->
            if (has && et.text.isEmpty()) fillHistory() else if (!has) histBox.visibility = View.GONE
        }
        et.setOnEditorActionListener { _, actionId, _ ->
            val go = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            if (go) runAction()
            go
        }
        c.addView(mainBtn)
        musicResultsBody(c)
        paintMode()
    }

    // 搜索结果区（音源下拉/结果列表/下载队列）：单输入框合并后由
    // mergedSongInput 在输入框下方调用，逻辑不变。
    private fun musicResultsBody(c: LinearLayout) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        // 音源集成：↓ 按钮点开音源列表 sheet，不再平铺 chips
        val srcBtn = smallBtn("音源 · 全部 ↓") { showSourceSheet() }
        mdlSrcBtn = srcBtn
        row.addView(srcBtn)
        row.addView(smallBtn("清空") {
            mdlResults = emptyList(); mdlNotes = emptyMap(); mdlSrc = "all"
            mdlMsg = ""; mdlFillChips(); mdlFillResults(); mdlFillMsg()
        })
        c.addView(row)
        mdlSrcNoteTv = tv("链接按原平台解析", 12f, a = 140).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) }
            visibility = View.GONE
        }
        c.addView(mdlSrcNoteTv)

        val msg = tv(mdlMsg, 12.5f, a = 150)
        mdlMsgTv = msg
        c.addView(msg)

        mdlFillChips() // 只刷新 ↓ 按钮上的当前音源名

        val rsv = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            isNestedScrollingEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        val rb = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mdlResultBox = rb
        rsv.addView(rb)
        mdlResultScroll = rsv
        attachNavAutoHide(rsv)
        c.addView(rsv)
        mdlFillResults()

        c.addView(fieldLabel("下载队列"))
        val tb = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mdlTaskBox = tb
        c.addView(tb)
        mdlFillTasks()

        // 歌单导入已隐藏（代码保留：mdlDoImport/mdlQueueGood/mdlFillImport）
        // 引擎的进度回调只更新对应那一行，不整页重建
        MusicDownload.setListener { t -> runOnUiThread { mdlOnTask(t) } }
    }

    private fun mdlFillMsg() {
        mdlMsgTv?.text = mdlMsg
        sectionSummaryViews["mdl"]?.text = mdlSummary()
    }

    private fun mdlDoSearch(kwRaw: String) {
        val kw = kwRaw.trim()
        if (kw.isEmpty()) { status("先输入歌名或歌手"); return }
        mdlQuery = kw
        mdlSearching = true
        mdlMsg = if (mdlSrc == "all") "搜索中…（全部音源）" else "搜索中…（${mdlSrcName(mdlSrc)}）"
        mdlFillMsg()
        val only = if (mdlSrc == "all") null else mdlSrc
        thread {
            // Spotify 不是音源，是「曲库目录」：只出曲目信息，点了再回自家源里找同一首下。
            // 所以选中它时不去跑 searchAll，省得白等 8 个源。
            val pair = if (only == "spotify") emptyList<MTrack>() to emptyMap<String, String>()
            else MusicSources.searchAll(this, kw, 20, only = only)
            var spErr = ""
            val sp: List<MTrack> =
                if (!SpotifyApi.configured(this) || (only != null && only != "spotify")) emptyList()
                else try { SpotifyApi.search(this, kw, 10) } catch (e: Exception) {
                    spErr = (e as? SourceError)?.message ?: (e.message ?: "失败")
                    emptyList()
                }
            runOnUiThread {
                mdlResults = if (only == "spotify") sp else sp + pair.first
                mdlNotes = pair.second.toMutableMap().apply { if (spErr.isNotBlank()) put("spotify", spErr) }
                mdlSearching = false
                val bad = mdlNotes.entries.joinToString("；") { "${mdlSrcName(it.key)}: ${it.value}" }
                mdlMsg = when {
                    mdlResults.isEmpty() && bad.isNotEmpty() -> "没搜到结果（$bad）"
                    mdlResults.isEmpty() -> "没搜到结果，换个关键词或填自定义接口"
                    bad.isNotEmpty() -> "命中 ${mdlResults.size} 首｜部分源不可用：$bad"
                    else -> "命中 ${mdlResults.size} 首，点任意一条直接下载并载入"
                }
                mdlFillChips(); mdlFillResults(); mdlFillMsg()
            }
        }
    }

    private fun mdlFillResults() {
        val box = mdlResultBox ?: return
        box.removeAllViews()
        // 历史只读一次：60 行逐行读盘会把 UI 卡住
        val known = MusicStore.history(this).associateBy { it.key }
        val list = if (mdlSrc == "all") mdlResults else mdlResults.filter { it.src == mdlSrc }
        if (list.isEmpty()) {
            box.addView(tv(
                if (mdlResults.isEmpty()) "还没搜。选一个音源再搜，或切到「全部」一起搜。"
                else "这个源没有结果，切到「全部」或换关键词。",
                12.5f, a = 140).apply { setPadding(dp(4), dp(10), dp(4), dp(10)) })
            fitResultScroll(0)
            return
        }
        var rowCount = 0
        for (t in list) {
            rowCount++
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(12), dp(8))
                background = glass(if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242), 16)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            }
            // 封面（搜索结果自带 pic URL；拿不到就留一块底色占位，行高不跳）
            val cover = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { rightMargin = dp(10) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = glass(if (dark) Color.rgb(28, 28, 28) else Color.rgb(226, 226, 229), 10)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) {
                        o.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat())
                    }
                }
                clipToOutline = true
            }
            row.addView(cover)
            mdlLoadCover(t.pic, cover)
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            texts.addView(tv(t.title, 14.5f, true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val meta = buildString {
                append(t.artist.ifBlank { "未知歌手" })
                if (t.durationSec > 0) append(" · %d:%02d".format(t.durationSec / 60, t.durationSec % 60))
                append(" · ${mdlSrcName(t.src)}")
                if (t.vip) append(" · 会员")
            }
            texts.addView(tv(meta, 11.5f, a = 150))
            row.addView(texts)
            val have = known[t.key]?.let { r -> File(r.path).takeIf { it.exists() && it.length() > 32 * 1024 } }
            val act = tv(if (have != null) "已下 · 载入" else "下载", 12.5f, true, 230).apply {
                setPadding(dp(10), dp(6), dp(4), dp(6))
            }
            row.addView(act)
            row.setOnClickListener { mdlGrab(t, true) }
            row.setOnLongClickListener {
                android.app.AlertDialog.Builder(this)
                    .setTitle(t.display())
                    .setItems(arrayOf("只下载不载入", "复制歌名歌手", "取消")) { _, which ->
                        when (which) {
                            0 -> mdlGrab(t, false)
                            1 -> {
                                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("song", t.display()))
                                status("已复制：${t.display()}")
                            }
                        }
                    }.show()
                true
            }
            // 右滑=下载并载入，左滑=只下载（与点按/长按同一套已有动作）
            box.addView(swipeWrap(row, "下载并载入", "只下载",
                onSwipeRight = { mdlGrab(t, true) },
                onSwipeLeft = { mdlGrab(t, false) }))
        }
        fitResultScroll(rowCount)
    }

    /** 结果区固定视高、容器内上下滚动，不平铺撑满整页。 */
    private fun fitResultScroll(rows: Int) {
        val sv = mdlResultScroll ?: return
        val lp = sv.layoutParams ?: return
        val h = if (rows == 0) LinearLayout.LayoutParams.WRAP_CONTENT else dp(420)
        if (lp.height != h) { lp.height = h; sv.layoutParams = lp }
    }

    private fun mdlSrcName(srcId: String): String =
        if (srcId == "spotify") "Spotify"
        else MusicSources.all(this).firstOrNull { it.id == srcId }?.name ?: srcId

    /**
     * 音源二级栏：和「背景分类」完全同一套 chips —— 圆角玻璃、选中反色、
     * overshoot + 横向滑动。选中一家就只搜这一家，结果区也跟着切过去。
     */
    private fun mdlSourceCats(): List<Triple<String, String, Int>> {
        val counts = mdlResults.groupingBy { it.src }.eachCount()
        val cats = mutableListOf<Triple<String, String, Int>>()
        cats.add(Triple("all", "全部", mdlResults.size))
        for (p in MusicSources.all(this)) {
            val c = counts[p.id] ?: 0
            val shown = if (c == 0 && mdlNotes.containsKey(p.id)) -1 else c
            cats.add(Triple(p.id, p.name, shown))
        }
        if (SpotifyApi.configured(this)) {
            val c = counts["spotify"] ?: 0
            val shown = if (c == 0 && mdlNotes.containsKey("spotify")) -1 else c
            cats.add(Triple("spotify", "Spotify", shown))
        }
        if (mdlSrc != "all" && cats.none { it.first == mdlSrc }) mdlSrc = "all"
        return cats
    }

    private fun mdlFillChips() {
        val cats = mdlSourceCats()
        val cur = cats.firstOrNull { it.first == mdlSrc }
        mdlSrcBtn?.text = "音源 · ${cur?.second ?: "全部"} ↓"
    }

    /** 音源列表 sheet：点 ↓ 弹出，选中只看/只搜这家。 */
    private fun showSourceSheet() {
        var dlg: Dialog? = null
        dlg = showPickerSheet("音源", 0.6f) { box ->
            val cats = mdlSourceCats()
            val paints = mutableListOf<() -> Unit>()
            for ((cid, label, count) in cats) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(56); setPadding(dp(16), dp(8), dp(16), dp(8))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
                    contentDescription = "音源 $label"
                }
                val nameTv = tv(label, 15f, true).apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                val countTv = tv(when {
                    count < 0 -> "不可用"
                    count == 0 -> ""
                    else -> "$count 首"
                }, 13f, a = 150)
                val checkTv = tv("✓", 16f, true).apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(28), -2)
                }
                row.addView(nameTv); row.addView(countTv); row.addView(checkTv)
                fun paint() {
                    val on = cid == mdlSrc
                    row.background = if (on) glass(accent, 20)
                        else glass(if (dark) Color.rgb(38, 38, 38) else Color.rgb(240, 240, 242),
                            18, if (dark) 200 else 235)
                    val fg = if (on) ColorLib.onColor(accent) else alpha(textC, 220)
                    nameTv.setTextColor(fg); countTv.setTextColor(alpha(fg, 165))
                    checkTv.setTextColor(fg)
                    checkTv.visibility = if (on) View.VISIBLE else View.INVISIBLE
                }
                paint(); paints += ::paint; pressAnim(row)
                row.setOnClickListener {
                    if (cid != mdlSrc) {
                        Haptics.selection(this@MainActivity)
                        mdlSrc = cid
                        paints.forEach { it() }
                        mdlFillChips(); mdlFillResults()
                    }
                    dlg?.dismiss()
                }
                box.addView(row)
            }
            box.addView(tv("选中后只看这家的结果，下次搜索也只搜这家；选「全部」恢复全源。", 12f, a = 140).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
            })
        }
    }

    /** 封面懒加载：内存缓存 + 3 线程池，60 行也不会一次开 60 个线程。 */
    private fun mdlLoadCover(url: String, iv: ImageView) {
        if (url.isBlank()) return
        mdlCovCache[url]?.let { iv.setImageBitmap(it); return }
        iv.tag = url
        mdlCovPool.execute {
            val bmp = try { loadBitmap(url) } catch (e: Exception) { null } ?: return@execute
            runOnUiThread {
                if (mdlCovCache.size >= 80) mdlCovCache.clear()
                mdlCovCache[url] = bmp
                if (iv.tag == url) iv.setImageBitmap(bmp)
            }
        }
    }

    /** 点了就下；已下过的直接载入，不重复下（对应 LenoMusic 的历史去重）。 */
    private var mdlLoadKeepCues = false
    private fun mdlGrab(t: MTrack, loadAfter: Boolean, keepCues: Boolean = false) {
        if (loadAfter) mdlLoadKeepCues = keepCues
        // Spotify 条目没有可下的音频（Widevine 加密流），直接走「找同款 → 下别家」
        if (t.src == "spotify") {
            mdlGrabViaAlt(t, loadAfter,
                "Spotify 只提供曲目信息（音频是 Widevine 加密流，本 App 不解 DRM）。\n" +
                    "正在按「歌名 + 歌手 + 时长」回自家 8 个源里找同一首…")
            return
        }
        val have = MusicStore.downloaded(this, t)
        if (have != null) {
            if (loadAfter) loadMusicFile(have, t, keepCues = keepCues) else status("已下载：${have.name}")
            return
        }
        if (!t.vip) {
            if (loadAfter) mdlLoadAfter = t.key
            MusicDownload.submit(this, t, MusicStore.partDir(this))
            mdlFillTasks(); mdlFillMsg()
            return
        }
        // 会员曲：先问一次直链。有账号就直接下，游客就该当场换源，
        // 别让人盯着一个必然失败的进度条等 20 秒。
        status("会员曲，先问 ${mdlSrcName(t.src)} 要一次直链…")
        thread {
            val p = MusicSources.byId(this, t.src)
            val url = try { p?.directUrl(t) } catch (e: Exception) { null }
            if (url != null) {
                runOnUiThread {
                    if (loadAfter) mdlLoadAfter = t.key
                    MusicDownload.submit(this, t, MusicStore.partDir(this))
                    mdlFillTasks(); mdlFillMsg()
                }
                return@thread
            }
            val note = p?.note().orEmpty()
            runOnUiThread {
                mdlGrabViaAlt(t, loadAfter, buildString {
                    append(note.ifBlank { "「${mdlSrcName(t.src)}」这首是会员曲，游客拿不到直链" })
                    append("\n\n正在别家找同一首…")
                })
            }
        }
    }

    /**
     * 换源下载：这家给不了直链（会员曲、或 Spotify 那种只给元数据的目录），
     * 就用「歌名 + 歌手 + 时长」去别家找同款，找到后弹出对比让用户点头再下。
     */
    private fun mdlGrabViaAlt(t: MTrack, loadAfter: Boolean, intro: String) {
        status("正在别的源找同一首…")
        thread {
            val alt = try { MusicSources.findAlternative(this, t) } catch (e: Exception) { null }
            runOnUiThread {
                if (alt == null) {
                    android.app.AlertDialog.Builder(this)
                        .setTitle("找不到同名同款")
                        .setMessage(intro + "\n\n别家最多翻 8 条，这首没比对到 ≥60 分的同款。\n" +
                            "换个关键词（去掉版本后缀）再搜一次，或者手动上传本地音频。")
                        .setPositiveButton("好", null)
                        .show()
                    status("没找到同款：${t.display()}")
                    return@runOnUiThread
                }
                val msg = buildString {
                    append(intro)
                    append("\n\n在「${mdlSrcName(alt.src)}」找到了同一首：\n")
                    append(alt.display())
                    if (alt.durationSec > 0) append(" · ${alt.durationSec / 60}:${"%02d".format(alt.durationSec % 60)}")
                    append("\n\n下这一版？")
                }
                android.app.AlertDialog.Builder(this)
                    .setTitle("换源下载")
                    .setMessage(msg)
                    .setPositiveButton("下这版") { _, _ ->
                        if (loadAfter) mdlLoadAfter = alt.key
                        MusicDownload.submit(this, alt, MusicStore.partDir(this))
                        mdlFillTasks(); mdlFillMsg()
                        status("已换源：${alt.display()}")
                    }
                    .setNegativeButton("算了", null)
                    .show()
            }
        }
    }

    /**
     * 内置 WebView 登录：用户在网页里登自己的号，成功后直接从 CookieManager 读 cookie 存本机。
     * 只为了让会员曲走他自己的会员，App 不代持账号、不往任何服务器发。
     */
    private fun mdlLoginWeb(
        title: String,
        startUrl: String,
        cookieUrl: String,
        need: (String) -> Boolean,
        save: (String) -> Unit
    ) {
        val wv = android.webkit.WebView(this)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = "Mozilla/5.0 (Linux; Android 12; Pixel 5) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        }
        wv.layoutParams = LinearLayout.LayoutParams(-1, dp(470))
        android.webkit.CookieManager.getInstance().setAcceptCookie(true)
        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wv)
            .setPositiveButton("我登录好了", null)
            .setNegativeButton("关闭", null)
            .create()
        fun pick(): Boolean {
            val ck = android.webkit.CookieManager.getInstance().getCookie(cookieUrl).orEmpty()
            if (!need(ck)) return false
            save(ck)
            mdlFillChips()
            status("登录态已存本机，会员曲会走你自己的账号")
            return true
        }
        dlg.setOnShowListener {
            dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (pick()) dlg.dismiss()
                else status("还没登好：没读到关键 cookie，确认已经登录成功再点")
            }
        }
        wv.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageFinished(view: android.webkit.WebView?, u: String?) {
                if (pick()) dlg.dismiss()
            }
        }
        wv.loadUrl(startUrl)
        dlg.show()
    }

    /**
     * Spotify 凭据：只用 Client Credentials 读公开曲目，不需要 Spotify 账号登录。
     * 填了它，二级栏会多一个「Spotify」，搜出来的条目点了会自动换源下载。
     */
    private fun mdlSpotifyDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
        }
        box.addView(tv(
            "Spotify 在这只当「曲库目录」：拿歌名 / 歌手 / 时长 / 封面，" +
                "音频回网易云、QQ、咪咕、酷我、酷狗、5sing、B站、Audius 里去找同一首下。\n" +
                "它的音频本身是 Widevine 加密流，App 不解 DRM，所以不存在「直接从 Spotify 下」这条路。",
            12.5f, a = 160
        ))
        box.addView(tv(
            "填法：developer.spotify.com/dashboard → Create app（免费，名字随便填）→ " +
                "把 Client ID 和 Client Secret 贴下面。不用登录 Spotify 账号，也读不到你的私人数据。",
            12.5f, a = 160
        ).apply { setPadding(dp(2), dp(10), 0, dp(6)) })

        val idEt = input("Client ID", SpotifyApi.clientId(this))
        val secEt = input("Client Secret", SpotifyApi.secret(this))
        secEt.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        box.addView(idEt); box.addView(secEt)

        box.addView(tv(
            if (SpotifyApi.configured(this)) "当前：已配置，二级栏里有 Spotify 这一档"
            else "当前：没配置，二级栏里不显示 Spotify",
            12f, a = 145
        ).apply { setPadding(dp(2), dp(8), 0, dp(4)) })

        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle("Spotify · 曲库目录")
            .setView(box)
            .setPositiveButton("保存并测试", null)
            .setNeutralButton("打开后台", null)
            .setNegativeButton("关闭", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val id = idEt.text.toString().trim()
                val sec = secEt.text.toString().trim()
                if (id.isBlank() || sec.isBlank()) { status("Client ID / Secret 都要填"); return@setOnClickListener }
                SpotifyApi.setCreds(this, id, sec)
                status("授权中…")
                thread {
                    var err = ""
                    val r = try { SpotifyApi.search(this, "周杰伦", 3) } catch (e: Exception) {
                        err = (e as? SourceError)?.message ?: (e.message ?: "失败")
                        null
                    }
                    runOnUiThread {
                        if (r != null && r.isNotEmpty()) {
                            status("Spotify 通了：试搜「周杰伦」拿到 ${r.size} 首")
                            mdlFillChips(); dlg.dismiss()
                        } else if (r != null) {
                            status("授权过了但没搜到东西，检查 secret 有没有多空格")
                        } else {
                            status("没通：$err")
                        }
                    }
                }
            }
            dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developer.spotify.com/dashboard")))
                } catch (e: Exception) { status("打不开浏览器") }
            }
        }
        dlg.show()
    }

    /** 网易云 / QQ 音乐账号：只为了让会员曲走你自己的会员，cookie 存在本机 prefs，不往任何服务器发。 */
    private fun mdlAccountDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
        }
        val ne = MusicSources.neteaseCookie(this).isNotBlank()
        val qq = MusicSources.qqMusicCookie(this).isNotBlank()
        box.addView(tv(
            "会员曲不登录拿不到直链，这是各家自己的限制。登录用你自己的号，" +
                "App 只借它的登录态去要你自己的播放地址，cookie 存本机、不上传。",
            12.5f, a = 160
        ))
        box.addView(tv(
            "网易云：" + (if (ne) "已登录" else "游客") + "　｜　QQ 音乐：" + (if (qq) "已登录" else "游客"),
            12.5f, true, a = 200
        ).apply { setPadding(dp(2), dp(10), 0, dp(6)) })

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(smallBtn("网易云登录") {
            mdlLoginWeb(
                "登录网易云 · 用你自己的账号",
                "https://music.163.com/#/login",
                "https://music.163.com",
                { c -> c.contains("MUSIC_U=") },
                { c -> MusicSources.setNeteaseCookie(this, c) }
            )
        })
        row1.addView(smallBtn("QQ 音乐登录") {
            mdlLoginWeb(
                "登录 QQ 音乐 · 用你自己的账号",
                "https://y.qq.com/",
                "https://y.qq.com",
                { c -> c.contains("qqmusic_key=") || c.contains("qm_keyst=") },
                { c -> MusicSources.setQQCookie(this, c) }
            )
        })
        box.addView(row1)

        box.addView(tv(
            "网页登录不好使，就把浏览器里的 Cookie 整串粘到下面（含 MUSIC_U= 或 qqmusic_key= 就行）。",
            12f, a = 140
        ).apply { setPadding(dp(2), dp(12), 0, dp(4)) })
        val et = input("MUSIC_U=… 或 qqmusic_key=…（整串粘也行）", "")
        box.addView(et)

        android.app.AlertDialog.Builder(this)
            .setTitle("账号")
            .setView(box)
            .setPositiveButton("保存粘贴的") { _, _ ->
                val raw = et.text.toString()
                when {
                    raw.contains("qqmusic_key") || raw.contains("qm_keyst") -> {
                        MusicSources.setQQCookie(this, raw); status("已保存 QQ 音乐登录态")
                    }
                    raw.contains("MUSIC_U") || raw.contains("appver") -> {
                        MusicSources.setNeteaseCookie(this, raw); status("已保存网易云登录态")
                    }
                    raw.isBlank() -> status("没填东西")
                    else -> status("看不出这是哪家的 cookie（要有 MUSIC_U= 或 qqmusic_key=）")
                }
                mdlFillChips()
            }
            .setNeutralButton("全部清空") { _, _ ->
                MusicSources.setNeteaseCookie(this, "")
                MusicSources.setQQCookie(this, "")
                status("已清空，回到游客")
                mdlFillChips()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun mdlFillTasks() {
        val box = mdlTaskBox ?: return
        box.removeAllViews()
        mdlRows.clear()
        val tasks = MusicDownload.snapshot()
        if (tasks.isEmpty()) {
            box.addView(tv("暂无任务", 12.5f, a = 140))
            return
        }
        for (t in tasks) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = inset(16)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(tv(t.track.display(), 13.5f, true).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val stv = tv(t.stateText(), 11.5f, a = 160)
            head.addView(stv)
            row.addView(head)

            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = (t.progress * 1000).toInt()
                layoutParams = LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(6) }
                progressTintList = ColorStateList.valueOf(accent)
                progressBackgroundTintList = ColorStateList.valueOf(alpha(textC, 30))
            }
            row.addView(bar)

            val foot = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            val sz = tv(t.sizeText(), 11.5f, a = 140).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            foot.addView(sz)
            when (t.state) {
                DlState.RUNNING, DlState.QUEUED -> foot.addView(smallBtn("暂停") {
                    MusicDownload.pause(t.key); mdlFillTasks()
                })
                DlState.PAUSED, DlState.FAILED -> foot.addView(smallBtn("继续") {
                    MusicDownload.resume(this, t.key); mdlFillTasks()
                })
                DlState.DONE -> foot.addView(smallBtn("载入") {
                    t.target?.let { f -> loadMusicFile(f, t.track, keepCues = mdlLoadKeepCues) }
                })
                else -> {}
            }
            if (t.state != DlState.DONE && t.state != DlState.CANCELED) foot.addView(smallBtn("取消") {
                MusicDownload.cancel(t.key); mdlFillTasks()
            })
            row.addView(foot)
            box.addView(row)

            mdlRows[t.key] = arrayOf<View>(bar, stv, sz)
            mdlState[t.key] = t.state
        }
    }

    private fun mdlOnTask(t: DlTask) {
        if (mdlState[t.key] != t.state) {
            mdlFillTasks()
            mdlFillMsg()
            if (t.state == DlState.DONE) mdlFillResults()
        } else {
            val v = mdlRows[t.key]
            if (v != null) {
                (v[0] as ProgressBar).progress = (t.progress * 1000).toInt()
                (v[1] as TextView).text = t.stateText()
                (v[2] as TextView).text = t.sizeText()
            }
        }
        if (t.state == DlState.DONE && mdlLoadAfter == t.key) {
            mdlLoadAfter = ""
            t.target?.let { f -> loadMusicFile(f, t.track, keepCues = mdlLoadKeepCues) }
        } else if (t.state == DlState.FAILED) {
            status("下载失败：${t.track.title} · ${t.stateText()}")
        }
    }

    private fun mdlDoImport() {
        val raw = mdlImportEt?.text?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) { status("先粘歌单链接或歌名清单"); return }
        status("解析歌单…")
        thread {
            val queries = try {
                if (raw.startsWith("http")) MusicImport.parsePlaylist(this, raw)
                else MusicImport.parseText(raw)
            } catch (e: Exception) {
                runOnUiThread { status("解析失败：${e.message}") }
                return@thread
            }
            if (queries.isEmpty()) {
                runOnUiThread { status("这歌单没解析出歌") }
                return@thread
            }
            runOnUiThread {
                android.app.AlertDialog.Builder(this)
                    .setTitle("解析到 ${queries.size} 首")
                    .setMessage("逐首搜音源并打分，匹配完列在这里，≥85 分可一键入队。")
                    .setPositiveButton("开始匹配") { _, _ -> mdlResolve(queries) }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }

    private fun mdlResolve(queries: List<ImportQuery>) {
        mdlImportProg = 0 to queries.size
        mdlImportHits = emptyList()
        mdlFillImport()
        thread {
            val hits = MusicImport.resolve(this, queries) { done, total, _ ->
                runOnUiThread { mdlImportProg = done to total; mdlFillImport() }
            }
            runOnUiThread {
                mdlImportHits = hits.sortedByDescending { it.score }
                mdlImportProg = queries.size to queries.size
                mdlFillImport()
                status("匹配完成：${hits.count { it.score >= 85 }} 首 ≥85 分")
            }
        }
    }

    private fun mdlFillImport() {
        val box = mdlImportBox ?: return
        box.removeAllViews()
        val (d, total) = mdlImportProg
        if (total > 0) box.addView(tv("匹配 $d / $total", 12.5f, a = 150))
        for (h in mdlImportHits.take(40)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = inset(14)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }
            }
            row.addView(tv("${h.score}", 12f, true, if (h.score >= 85) 240 else 140).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), -2)
            })
            val tx = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            tx.addView(tv(h.q.title, 13.5f, true).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            tx.addView(tv(h.track?.let { "${it.title} - ${it.artist} · ${it.src}" } ?: h.note.ifBlank { "没搜到" },
                11.5f, a = 140))
            row.addView(tx)
            pressAnim(row)
            row.setOnClickListener {
                val tk = h.track
                if (tk == null) status("这首没匹配到，去上面手动搜") else mdlGrab(tk, false)
            }
            box.addView(row)
        }
    }

    private fun mdlQueueGood() {
        val good = mdlImportHits.filter { it.score >= 85 && it.track != null }
        if (good.isEmpty()) { status("还没有 ≥85 分的匹配结果"); return }
        var n = 0
        for (h in good) {
            val tk = h.track ?: continue
            if (MusicStore.downloaded(this, tk) != null) continue
            MusicDownload.submit(this, tk, MusicStore.partDir(this))
            n++
        }
        mdlFillTasks(); mdlFillMsg()
        status("已入队 $n 首")
    }

    private fun mdlRemoteDialog() {
        val et = input("https://你的接口/?", MusicSources.remoteBase(this))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        box.addView(tv("填一个聚合接口，三个动作走 GET：type=search&kw= / type=url&id= / type=lyric&id=。" +
            "留空则只用内置源。", 12.5f, a = 160))
        box.addView(et)
        android.app.AlertDialog.Builder(this)
            .setTitle("自定义音源接口")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                MusicSources.setRemoteBase(this, et.text.toString())
                status(if (MusicSources.remoteBase(this).isEmpty()) "已清空自定义接口" else "已保存自定义接口")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 下载完成 → 直接进生成流程：解码、算包络、读同名 .lrc、换歌名歌手，和第 1 步上传本地音频等价。 */
    /** 重启后重新生成同一首歌：音频还在下载历史里就自动挂回（去重命中不重下，
     *  但必须重建播放器，否则预览只有画面没声音）。已挂同一文件则跳过。 */
    /** 歌单点歌：生成歌词后自动找源下载音频并载入（已下载直接挂回）。 */
    private fun autoDownloadForSong(s: Song, durationSec: Double) {
        val have = MusicStore.findByTitleArtist(this, s.title, s.artist)
        if (have != null) {
            if (have.absolutePath != loadedAudioPath || player == null)
                loadMusicFile(have, null, keepCues = s.cues.isNotEmpty())
            return
        }
        status("已生成，正在找音源下载音频…")
        thread {
            val q = ImportQuery(s.title, s.artist, durationSec.toInt())
            val hit = try {
                MusicImport.resolve(this, listOf(q)) { _, _, _ -> }.firstOrNull()
            } catch (e: Exception) { null }
            runOnUiThread {
                if (song.title != s.title) return@runOnUiThread // 已换歌，不打扰
                val track = hit?.track
                if (track == null || (hit?.score ?: 0) < 60) {
                    status("已生成歌词；音源没匹配到可下载的音频（可到搜索下载手动找）")
                } else {
                    status("匹配到音源（${hit.score} 分），下载音频中…")
                    mdlGrab(track, loadAfter = true, keepCues = s.cues.isNotEmpty())
                }
            }
        }
    }

    private fun reattachDownloadedAudio(s: Song) {
        val f = MusicStore.findByTitleArtist(this, s.title, s.artist) ?: return
        if (f.absolutePath == loadedAudioPath && player != null) return
        loadMusicFile(f, null, keepCues = s.cues.isNotEmpty())
    }

    private fun loadMusicFile(f: File, t: MTrack?, keepCues: Boolean = false) {
        status("解码音频中…")
        thread {
            val p = try {
                decodePcmFile(f.absolutePath)
            } catch (e: Exception) {
                runOnUiThread { status("解码失败：${e.message}") }; null
            }
            val lrcFile = File(f.parentFile, f.nameWithoutExtension + ".lrc")
            val lrc = if (lrcFile.exists()) lrcFile.readText() else null
            // 封面：旁边的 .cover.jpg → 音频内嵌 → 搜索结果 pic。
            // 必须在 runOnUiThread 之前做完，否则首帧还是会闪一块占位色。
            val cov = try { CoverArt.ensure(this, t, f) } catch (e: Exception) { null }
            runOnUiThread {
                if (p == null) { status("解码失败：${f.name}"); return@runOnUiThread }
                pcm = p
                onPcmLoaded(p)
                envelope = p.envelope()
                audioName = f.name
                resetTrim()
                var s = song.copy(duration = p.duration)
                if (t != null) s = s.copy(title = t.title, artist = t.artist, album = t.album)
                if (cov != null) s = s.copy(cover = cov, coverUrl = t?.pic.orEmpty().ifEmpty { s.coverUrl })
                if (!keepCues && !lrc.isNullOrBlank()) {
                    val cues = parseLRC(lrc)
                    if (cues.isNotEmpty()) s = s.copy(cues = cues)
                }
                song = s
                playTime = max(0.0, (s.cues.firstOrNull()?.t ?: 0.0) - 2.0)
                introActive = false; introElapsed = 0.0
                loadedAudioPath = f.absolutePath
                loadedAudioUri = null
                player?.release()
                try {
                    player = MediaPlayer().apply {
                        setAudioAttributes(android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        setDataSource(f.absolutePath)
                        setVolume(1f, 1f)
                        prepare()
                        seekTo((playTime.coerceIn(0.0, p.duration) * 1000).toInt())
                    }
                } catch (e: Exception) {
                    player = null
                    status("音频已载入，但播放器打不开：${e.message}")
                }
                // 载入即播（遵自动预览开关）：片头开且在开头先走片头，退场起歌；
                // 否则直接 start。旧逻辑只 prepare+seek 从不 start，载入后不播放。
                previewPlaying = false
                if (previewAutoplay && player != null) {
                    val r = trimRangeNow()
                    if (playTime <= r.start + 0.05 && introDurPreview() > 0 && !effectiveStyle().introAudio) {
                        playTime = r.start
                        try { player?.seekTo((r.start * 1000).toInt()) } catch (e: Exception) { }
                        introActive = true; introElapsed = 0.0; previewPlaying = true
                    } else {
                        try { player?.start() } catch (e: Exception) { previewPlaying = true }
                    }
                    previewLastMs = SystemClock.elapsedRealtime()
                }
                status("已载入 ${f.name} · ${"%.0f".format(p.duration)}s · 歌词 ${song.cues.size} 行")
                buildUi(); ensureFrameLoop()
            }
        }
    }
}
