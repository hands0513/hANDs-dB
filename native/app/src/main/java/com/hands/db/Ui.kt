package com.hands.db

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.*

/** Semantic haptic layer (ideas from haptic_kit / haptick, implemented natively):
 *  toggleOn/toggleOff, selection ticks, detent ticks with hysteresis, thud, success/error. */
object Haptics {
    var enabled = true
    var intensity = 1f
    private fun vibrator(ctx: Context): Vibrator? =
        try { ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator } catch (e: Exception) { null }

    private fun play(ctx: Context, primitivesIn: List<Pair<Int, Float>>, predefined: Int, fallbackMs: Long, fallbackAmp: Int) {
        if (!enabled) return
        val primitives = primitivesIn.map { it.first to (it.second * intensity).coerceIn(0.05f, 1f) }
        val v = vibrator(ctx) ?: return
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val ids = primitives.map { it.first }.toIntArray()
                if (v.arePrimitivesSupported(*ids).all { it }) {
                    val comp = VibrationEffect.startComposition()
                    primitives.forEach { (id, scale) -> comp.addPrimitive(id, scale) }
                    v.vibrate(comp.compose()); return
                }
            }
            if (Build.VERSION.SDK_INT >= 29) { v.vibrate(VibrationEffect.createPredefined(predefined)); return }
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(fallbackMs, fallbackAmp))
            else @Suppress("DEPRECATION") v.vibrate(fallbackMs)
        } catch (e: Exception) { }
    }
    // Composition primitive ids (API 30): CLICK=1, THUD=2, SPIN=3, QUICK_RISE=4, SLOW_RISE=5, QUICK_FALL=6, TICK=7, LOW_TICK=8
    fun tick(ctx: Context, scale: Float = 0.5f) =
        play(ctx, listOf(7 to scale), if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_TICK else 0, 8, 60)
    fun click(ctx: Context, scale: Float = 0.7f) =
        play(ctx, listOf(1 to scale), if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_CLICK else 0, 12, 110)
    fun thud(ctx: Context, scale: Float = 0.9f) =
        play(ctx, listOf(2 to scale), if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_HEAVY_CLICK else 0, 30, 200)
    fun toggleOn(ctx: Context) =   // rising: quick-rise + tick, feels like switching on
        play(ctx, listOf(4 to 0.55f, 7 to 0.8f), if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_CLICK else 0, 14, 130)
    fun toggleOff(ctx: Context) =  // falling: quick-fall + low tick
        play(ctx, listOf(6 to 0.55f, 8 to 0.8f), if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_TICK else 0, 12, 90)
    fun selection(ctx: Context) = tick(ctx, 0.45f)
    fun detent(ctx: Context, heavy: Boolean = false) = if (heavy) click(ctx, 0.85f) else tick(ctx, 0.4f)
    fun success(ctx: Context) =
        play(ctx, listOf(7 to 0.6f, 4 to 0.7f, 1 to 0.9f),
            if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_DOUBLE_CLICK else 0, 45, 160)
    fun error(ctx: Context) =
        play(ctx, listOf(2 to 0.8f, 2 to 0.8f),
            if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_HEAVY_CLICK else 0, 60, 220)
}

fun mixColor(a: Int, b: Int, t: Float): Int = Color.argb(
    (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).roundToInt(),
    (Color.red(a) + (Color.red(b) - Color.red(a)) * t).roundToInt(),
    (Color.green(a) + (Color.green(b) - Color.green(a)) * t).roundToInt(),
    (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).roundToInt())
fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

/** Flat solid surface: one solid color (alpha gives subtle material
 *  translucency on cards/nav), large radius. No gradient, no sheen,
 *  no border, no highlight arc, no shadow. */
class GlassDrawable(
    private val fill: Int, private val radiusPx: Float,
    private val stroke: Int, private val highlight: Int,
    private val gradientTo: Int? = null
) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(cv: Canvas) {
        p.style = Paint.Style.FILL; p.color = fill
        p.shader = gradientTo?.let { LinearGradient(0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(), fill, it, Shader.TileMode.CLAMP) }
        cv.drawRoundRect(RectF(bounds), radiusPx, radiusPx, p)
        p.shader = null
        if (Color.alpha(stroke) > 0) {
            p.style = Paint.Style.STROKE; p.strokeWidth = max(1f, radiusPx * 0.045f); p.color = stroke
            val insetPx = p.strokeWidth / 2
            cv.drawRoundRect(RectF(bounds.left + insetPx, bounds.top + insetPx, bounds.right - insetPx, bounds.bottom - insetPx), radiusPx, radiusPx, p)
            p.style = Paint.Style.FILL
        }
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Background: one flat solid color. No halo, no gradient, no sheen. */
class BgView(ctx: Context, private val bg: Int, private val accent: Int, private val dark: Boolean) : View(ctx) {
    override fun onDraw(cv: Canvas) { cv.drawColor(bg) }
    fun snapshot(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(max(2, w), max(2, h), Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(bg); return bmp
    }
}

/** iOS switch: exact 51×31 proportions, spring thumb with press-stretch, drag + snap, toggle haptics. */
class IosSwitch(ctx: Context, checked: Boolean, private val accent: Int, private val dark: Boolean,
                private val onChange: (Boolean) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var frac = if (checked) 1f else 0f
    private var target = checked
    private var stretch = 0f
    private var anim: ValueAnimator? = null
    private var downX = 0f; private var dragging = false; private var moved = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init {
        isClickable = true
        contentDescription = if (checked) "开" else "关"
        setOnClickListener { }
    }
    override fun onMeasure(wSpec: Int, hSpec: Int) =
        setMeasuredDimension((56 * d).roundToInt(), (48 * d).roundToInt()) // 48dp touch target, iOS 51x31 visual
    override fun onDraw(cv: Canvas) {
        val trackW = 51 * d; val trackH = 31 * d
        val left0 = (width - trackW) / 2f
        val top = (height - trackH) / 2f
        val off = if (dark) Color.rgb(57, 57, 60) else Color.rgb(233, 233, 234)
        p.style = Paint.Style.FILL
        p.color = mixColor(off, accent, frac.coerceIn(0f, 1f))
        cv.drawRoundRect(RectF(left0, top, left0 + trackW, top + trackH), trackH / 2, trackH / 2, p)
val thumbD = 27 * d // iOS flat white thumb, fixed size
        val stretchPx = stretch * 7 * d
        val cx = left0 + 15.5f * d + frac.coerceIn(0f, 1f) * (trackW - 31 * d)
        val cy = height / 2f
        val tw = thumbD + stretchPx
        val left = cx - tw / 2
        // thumb shadow + body + specular top
        p.color = Color.WHITE
        cv.drawRoundRect(RectF(left, cy - thumbD / 2, left + tw, cy + thumbD / 2), thumbD / 2, thumbD / 2, p)
        p.style = Paint.Style.FILL
    }
    private fun animateTo(to: Float, spring: Boolean = true) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(frac, to).apply {
            duration = 300
            interpolator = if (spring) Flubber.spring else Flubber.smoother
            addUpdateListener { frac = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    private fun setStretch(to: Float) {
        ValueAnimator.ofFloat(stretch, to).apply {
            duration = 160; interpolator = DecelerateInterpolator()
            addUpdateListener { stretch = it.animatedValue as Float; invalidate() }; start()
        }
    }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = ev.x; dragging = true; moved = false; setStretch(1f); return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(ev.x - downX) > 4 * d) moved = true
                if (moved) {
                    anim?.cancel()
                    frac = ((ev.x - width / 2f + 10 * d) / (20 * d)).coerceIn(0f, 1f); invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                setStretch(0f)
                val now = if (moved) frac > 0.5f else !target
                if (now != target) {
                    target = now
                    if (now) Haptics.toggleOn(context) else Haptics.toggleOff(context)
                    contentDescription = if (now) "开" else "关"
                    onChange(now)
                } else Haptics.tick(context, 0.35f)
                animateTo(if (target) 1f else 0f)
                dragging = false; return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

/** iOS slider: thick track, accent fill, large shadow thumb, value bubble, detent ticks w/ hysteresis. */
class IosSlider(ctx: Context, value: Float, private val min: Float, private val maxV: Float,
                private val accent: Int, private val dark: Boolean, private val fg: Int,
                private val fmt: (Float) -> String, private val onChange: (Float) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var v = value.coerceIn(min, maxV)
    private var dragging = false
    private var thumbScale = 1f
    private var lastTick = tickIndex(v)
    private var atEdge = 0 // -1 min, 1 max, 0 none
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * d; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textAlign = Paint.Align.CENTER
    }
    init { isClickable = true }
    /** Stepper support for the tap-to-open adjustment sheet. */
    fun nudge(delta: Float) {
        val nv = (v + delta).coerceIn(min, maxV)
        if (nv != v) { v = nv; lastTick = tickIndex(v); onChange(v); invalidate() }
        else Haptics.thud(context, 0.55f)
    }
    override fun onMeasure(wSpec: Int, hSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(wSpec), (64 * d).roundToInt())
    private fun frac() = if (maxV > min) (v - min) / (maxV - min) else 0f
    private fun tickIndex(x: Float): Int {
        val f = if (maxV > min) (x - min) / (maxV - min) else 0f
        return (f * 20).roundToInt() // detent every 5%
    }
    override fun onDraw(cv: Canvas) {
        val pad = 16 * d
        val trackY = height - 24 * d
        val trackH = 6 * d
        val x0 = pad; val x1 = width - pad
        val tx = x0 + frac() * (x1 - x0)
        p.style = Paint.Style.FILL
        p.color = if (dark) Color.rgb(44, 44, 48) else Color.rgb(220, 220, 226)
        cv.drawRoundRect(RectF(x0, trackY - trackH / 2, x1, trackY + trackH / 2), trackH / 2, trackH / 2, p)
        if (tx > x0) {
            p.color = accent
            cv.drawRoundRect(RectF(x0, trackY - trackH / 2, tx, trackY + trackH / 2), trackH / 2, trackH / 2, p)
        }
        // center detent mark when range spans zero
        if (min < 0 && maxV > 0) {
            val cx0 = x0 + (0f - min) / (maxV - min) * (x1 - x0)
            p.color = withAlpha(fg, 90)
            cv.drawRoundRect(RectF(cx0 - d, trackY - 5 * d, cx0 + d, trackY + 5 * d), d, d, p)
        }
        // value bubble while dragging
        if (dragging) {
            val label = fmt(v)
            val bw = max(44 * d, textP.measureText(label) + 22 * d); val bh = 28 * d
            val bx = tx.coerceIn(bw / 2 + 2 * d, width - bw / 2 - 2 * d)
            val by = trackY - 24 * d - bh
            p.color = if (dark) Color.rgb(44, 44, 48) else Color.WHITE
            cv.drawRoundRect(RectF(bx - bw / 2, by, bx + bw / 2, by + bh), 14 * d, 14 * d, p)
            p.color = accent
            val tri = Path().apply {
                moveTo(tx - 6 * d, by + bh - d); lineTo(tx + 6 * d, by + bh - d); lineTo(tx, by + bh + 6 * d); close()
            }
            p.color = if (dark) Color.rgb(44, 44, 48) else Color.WHITE
            cv.drawPath(tri, p)
            textP.color = fg
            cv.drawText(label, bx, by + bh / 2 - (textP.descent() + textP.ascent()) / 2, textP)
        }
        // iOS flat thumb: white circle
        p.color = Color.WHITE
        cv.drawCircle(tx, trackY, 14 * d * thumbScale, p)
    }
    private fun setFromX(x: Float) {
        val pad = 16 * d
        var f = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)
        var nv = min + f * (maxV - min)
        // magnetic center detent (offset sliders): snap to 0 with heavy tick
        if (min < 0 && maxV > 0 && abs(nv) < (maxV - min) * 0.012f) {
            if (v != 0f) Haptics.detent(context, heavy = true)
            nv = 0f; f = (0f - min) / (maxV - min)
        }
        // detent ticks with hysteresis: only fire after crossing well past the boundary
        val idx = tickIndex(nv)
        if (idx != lastTick) {
            val boundaryF = idx / 20f
            if (abs(f - boundaryF) > 0.004f || abs(idx - lastTick) > 1) {
                Haptics.detent(context); lastTick = idx
            }
        }
        val edge = when { f <= 0f -> -1; f >= 1f -> 1; else -> 0 }
        if (edge != 0 && edge != atEdge) Haptics.thud(context, 0.7f)
        atEdge = edge
        if (nv != v) { v = nv; onChange(v) }
        invalidate()
    }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true; lastTick = tickIndex(v); atEdge = 0
                Haptics.tick(context, 0.5f)
                ValueAnimator.ofFloat(thumbScale, 1.18f).apply {
                    duration = 160; interpolator = DecelerateInterpolator(1.6f); addUpdateListener { thumbScale = it.animatedValue as Float; invalidate() }; start()
                }
                setFromX(ev.x); return true
            }
            MotionEvent.ACTION_MOVE -> { setFromX(ev.x); return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                Haptics.tick(context, 0.4f)
                ValueAnimator.ofFloat(thumbScale, 1f).apply {
                    duration = 300; interpolator = Flubber.spring
                    addUpdateListener { thumbScale = it.animatedValue as Float; invalidate() }; start()
                }
                invalidate(); return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

/** iOS segmented control with sliding thumb. */
class SegmentedView(ctx: Context, private val labels: List<String>, selected: Int,
                    private val dark: Boolean, private val fg: Int,
                    private val accent: Int = Color.rgb(255, 45, 85),
                    private val onPick: (Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var sel = selected
    private var thumbFrac = selected.toFloat()
    private var thumbAnim: ValueAnimator? = null
    private var dragging = false; private var downX = 0f; private var dragMoved = false
    private var thumbVel = 0f; private var lastFrac = selected.toFloat(); private var lastMoveMs = 0L
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * d; textAlign = Paint.Align.CENTER
    }
    init { isClickable = true }
    override fun onMeasure(wSpec: Int, hSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(wSpec), (48 * d).roundToInt())
    override fun onDraw(cv: Canvas) {
        val r = height / 2f
        p.style = Paint.Style.FILL
        p.color = if (dark) Color.rgb(38,40,48) else Color.rgb(236,233,226)
        cv.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, p)
        val segW = (width - 6 * d) / labels.size
        // Flubber morph: thumb stretches along travel with velocity,
        // volume-preserving, and relaxes back to a pill when settled.
        val (sqW, sqH) = Flubber.squash(thumbVel)
        val tw = segW * sqW; val th = (height - 6 * d) * sqH
        val tx = 3 * d + thumbFrac * segW + segW / 2 - tw / 2
        val ty = height / 2f - th / 2
        p.color = accent
        cv.drawRoundRect(RectF(tx, ty, tx + tw, ty + th), th / 2, th / 2, p)
        p.style = Paint.Style.FILL
        labels.forEachIndexed { i, label ->
            val cx = 3 * d + segW * i + segW / 2
            textP.typeface = Typeface.create(if (i == sel) "sans-serif-medium" else "sans-serif",
                if (i == sel) Typeface.BOLD else Typeface.NORMAL)
            textP.color = if (i == sel) (if ((0.299*Color.red(accent)+0.587*Color.green(accent)+0.114*Color.blue(accent))/255 > 0.55) Color.BLACK else Color.WHITE) else withAlpha(fg, 190)
            // shrink to fit segment so long labels never overlap neighbours
            textP.textSize = 14f * d
            val tw = textP.measureText(label)
            if (tw > segW - 10 * d && tw > 0) textP.textSize = max(9f * d, 14f * d * (segW - 10 * d) / tw)
            cv.drawText(label, cx, height / 2f - (textP.descent() + textP.ascent()) / 2, textP)
        }
    }
    private fun snapTo(i: Int, fire: Boolean) {
        val changed = i != sel
        sel = i
        thumbAnim?.cancel()
        val from = thumbFrac; var prev = from; var prevMs = android.os.SystemClock.uptimeMillis()
        thumbAnim = ValueAnimator.ofFloat(from, i.toFloat()).apply {
            duration = 380; interpolator = Flubber.spring
            addUpdateListener {
                thumbFrac = it.animatedValue as Float
                val now = android.os.SystemClock.uptimeMillis()
                val dt = max(1L, now - prevMs) / 1000f
                thumbVel = (thumbFrac - prev) / dt * 0.45f
                prev = thumbFrac; prevMs = now
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { thumbVel = 0f; invalidate() }
            })
            start()
        }
        if (fire && changed) { Haptics.selection(context); onPick(i) }
        else if (fire) Haptics.tick(context, 0.3f)
    }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val segW = (width - 6 * d) / labels.size
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true; dragMoved = false; downX = ev.x
                thumbAnim?.cancel(); lastFrac = thumbFrac
                lastMoveMs = android.os.SystemClock.uptimeMillis()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return true
                if (abs(ev.x - downX) > 6 * d) dragMoved = true
                if (dragMoved) {
                    // Thumb follows the finger 1:1 with soft edge resistance.
                    var f = (ev.x - 3 * d) / segW - 0.5f
                    val maxF = (labels.size - 1).toFloat()
                    if (f < 0f) f *= 0.35f else if (f > maxF) f = maxF + (f - maxF) * 0.35f
                    val now = android.os.SystemClock.uptimeMillis()
                    val dt = max(1L, now - lastMoveMs) / 1000f
                    thumbVel = (f - lastFrac) / dt * 0.45f
                    lastFrac = f; lastMoveMs = now
                    thumbFrac = f; invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                val i = if (dragMoved) thumbFrac.roundToInt().coerceIn(0, labels.size - 1)
                    else ((ev.x - 3 * d) / segW).toInt().coerceIn(0, labels.size - 1)
                snapTo(i, fire = ev.actionMasked == MotionEvent.ACTION_UP)
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

/** Floating frosted bottom nav: sliding capsule, drawn vector icons (no emoji/glyph icons). */
class NavView(ctx: Context, private val labels: List<String>, selected: Int,
              private val accent: Int, private val fg: Int, private val badgeIndex: Int = -1, private val icons: List<Int>? = null,
              private val onPick: (Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var sel = selected
    private var capFrac = selected.toFloat()
    private var capAnim: ValueAnimator? = null
    private var capVel = 0f
    private var dragging = false; private var downX = 0f; private var dragMoved = false
    private var pressX = -1f; private var pressA = 0f // liquid-glass press highlight
    private var lastFrac = selected.toFloat(); private var lastMoveMs = 0L
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; textAlign = Paint.Align.CENTER }
    init { isClickable = true }
    override fun onMeasure(wSpec: Int, hSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(wSpec), (80 * d).roundToInt())
    override fun onDraw(cv: Canvas) {
        val segW = width.toFloat() / labels.size
        // Flat liquid-glass lens: full-height capsule springs between tabs,
        // icon + label inside it (slim2 style, no M3 pill).
        val (sqW, sqH) = Flubber.squash(capVel)
        val capW = (segW - 12 * d) * sqW
        val capH = 60 * d * sqH
        val cx = segW * capFrac + segW / 2
        val iconCy = 30 * d
        val labelBaseline = 62 * d
        val lens = RectF(cx - capW / 2, 40 * d - capH / 2, cx + capW / 2, 40 * d + capH / 2)
        p.style = Paint.Style.FILL; p.shader = null
        p.color = withAlpha(fg, 30)
        cv.drawRoundRect(lens, capH / 2, capH / 2, p)
        if (pressA > 0.01f && pressX >= 0f) {
            p.color = withAlpha(accent, (36 * pressA).toInt())
            cv.drawCircle(pressX, iconCy, segW * 0.42f, p)
        }
        labels.forEachIndexed { i, label ->
            val ix = segW * i + segW / 2
            // Colour/weight blend continuously as the lens passes over.
            val focus = TransitionSpec.focus(i - capFrac)
            val color = mixColor(withAlpha(fg, 185), accent, focus)
            cv.save()
            val isc = 1f + 0.10f * focus
            cv.scale(isc, isc, ix, iconCy)
            drawIcon(cv, icons?.getOrNull(i) ?: i, ix, iconCy, color)
            cv.restore()
            textP.typeface = Typeface.create("sans-serif-medium", if (focus > 0.5f) Typeface.BOLD else Typeface.NORMAL)
            textP.color = color
            cv.drawText(label, ix, labelBaseline, textP)
            if (i == badgeIndex) { // unread announcement red dot
                p.style = Paint.Style.FILL; p.color = Color.rgb(255, 59, 48)
                cv.drawCircle(ix + 13 * d, iconCy - 10 * d, 4.5f * d, p)
            }
        }
    }
    private fun drawIcon(cv: Canvas, kind: Int, cx: Float, cy: Float, color: Int) {
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f * d; p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND; p.color = color
        when (kind) {
            0 -> { // music note
                val path = Path().apply {
                    moveTo(cx + 5 * d, cy - 8 * d); lineTo(cx + 5 * d, cy + 5 * d)
                    moveTo(cx + 5 * d, cy - 8 * d); quadTo(cx + 10 * d, cy - 6 * d, cx + 9 * d, cy - 1 * d)
                }
                cv.drawPath(path, p)
                p.style = Paint.Style.FILL
                cv.drawOval(RectF(cx - 6.5f * d, cy + 2.5f * d, cx + 1.5f * d, cy + 8.5f * d), p)
            }
            1 -> { // playlist
                for ((yy, len) in listOf(cy - 6 * d to 13 * d, cy to 13 * d, cy + 6 * d to 9 * d)) {
                    cv.drawLine(cx - 3 * d, yy, cx - 3 * d + len, yy, p)
                    p.style = Paint.Style.FILL; cv.drawCircle(cx - 8 * d, yy, 1.7f * d, p); p.style = Paint.Style.STROKE
                }
            }
            2 -> { // image / cover
                cv.drawRoundRect(RectF(cx - 9 * d, cy - 8 * d, cx + 9 * d, cy + 8 * d), 5.5f * d, 5.5f * d, p)
                p.style = Paint.Style.FILL; cv.drawCircle(cx - 4 * d, cy - 3.5f * d, 1.8f * d, p)
                p.style = Paint.Style.STROKE
                val path = Path().apply {
                    moveTo(cx - 9 * d, cy + 6 * d); lineTo(cx - 2 * d, cy - 1 * d)
                    lineTo(cx + 3 * d, cy + 3.5f * d); lineTo(cx + 6 * d, cy + 1 * d); lineTo(cx + 9 * d, cy + 4 * d)
                }
                cv.drawPath(path, p)
            }
            3 -> { // community: two people, front + back
                // back person (offset right, dimmer by overlap order)
                cv.drawCircle(cx + 5.5f * d, cy - 4.5f * d, 3.4f * d, p)
                val back = Path().apply {
                    moveTo(cx + 0.5f * d, cy + 8 * d)
                    quadTo(cx + 1.5f * d, cy + 1.5f * d, cx + 5.5f * d, cy + 1.5f * d)
                    quadTo(cx + 9.5f * d, cy + 1.5f * d, cx + 10.5f * d, cy + 8 * d)
                }
                cv.drawPath(back, p)
                // front person
                cv.drawCircle(cx - 4.5f * d, cy - 4.5f * d, 3.8f * d, p)
                val front = Path().apply {
                    moveTo(cx - 10.5f * d, cy + 8 * d)
                    quadTo(cx - 9.5f * d, cy + 1 * d, cx - 4.5f * d, cy + 1 * d)
                    quadTo(cx + 0.5f * d, cy + 1 * d, cx + 1.5f * d, cy + 8 * d)
                }
                cv.drawPath(front, p)
            }
            else -> { // sliders / settings
                for ((yy, knobX) in listOf(cy - 6 * d to cx + 3 * d, cy to cx - 4 * d, cy + 6 * d to cx + 5 * d)) {
                    cv.drawLine(cx - 9 * d, yy, cx + 9 * d, yy, p)
                    p.style = Paint.Style.FILL; cv.drawCircle(knobX, yy, 2.6f * d, p); p.style = Paint.Style.STROKE
                }
            }
        }
        p.style = Paint.Style.FILL
    }
    private fun snapTo(i: Int, fire: Boolean) {
        val changed = i != sel
        sel = i
        capAnim?.cancel()
        val from = capFrac; var prev = from; var prevMs = android.os.SystemClock.uptimeMillis()
        capAnim = ValueAnimator.ofFloat(from, i.toFloat()).apply {
            duration = TransitionSpec.LENS_MS; interpolator = Flubber.spring
            addUpdateListener {
                capFrac = it.animatedValue as Float
                val now = android.os.SystemClock.uptimeMillis()
                val dt = max(1L, now - prevMs) / 1000f
                capVel = (capFrac - prev) / dt * 0.45f
                prev = capFrac; prevMs = now
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { capVel = 0f; invalidate() }
            })
            start()
        }
        if (fire && changed) { Haptics.selection(context); onPick(i) }
    }
    private fun animatePress(to: Float) {
        ValueAnimator.ofFloat(pressA, to).apply {
            duration = if (to > pressA) 140 else 320
            interpolator = Flubber.smoother
            addUpdateListener { pressA = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val segW = width.toFloat() / labels.size
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true; dragMoved = false; downX = ev.x
                pressX = ev.x; animatePress(1f)
                capAnim?.cancel(); lastFrac = capFrac
                lastMoveMs = android.os.SystemClock.uptimeMillis()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return true
                if (abs(ev.x - downX) > 8 * d) dragMoved = true
                if (dragMoved) {
                    // Capsule follows the finger across tabs, soft edge resistance.
                    var f = ev.x / segW - 0.5f
                    val maxF = (labels.size - 1).toFloat()
                    if (f < 0f) f *= 0.35f else if (f > maxF) f = maxF + (f - maxF) * 0.35f
                    val now = android.os.SystemClock.uptimeMillis()
                    val dt = max(1L, now - lastMoveMs) / 1000f
                    capVel = (f - lastFrac) / dt * 0.45f
                    lastFrac = f; lastMoveMs = now
                    capFrac = f; pressX = ev.x; invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false; animatePress(0f)
                parent?.requestDisallowInterceptTouchEvent(false)
                val i = if (dragMoved) capFrac.roundToInt().coerceIn(0, labels.size - 1)
                    else (ev.x / segW).toInt().coerceIn(0, labels.size - 1)
                snapTo(i, fire = ev.actionMasked == MotionEvent.ACTION_UP)
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

/** iOS-style progress ring with nonlinear smoothing toward target. */
class RingView(ctx: Context, private val accent: Int, private val fg: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var shown = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun setProgress(target: Float) {
        val t = target.coerceIn(0f, 1f)
        ValueAnimator.ofFloat(shown, t).apply {
            duration = 420; interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }; start()
        }
    }
    override fun onMeasure(wSpec: Int, hSpec: Int) =
        setMeasuredDimension((92 * d).toInt(), (92 * d).toInt())
    override fun onDraw(cv: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = min(cx, cy) - 7 * d
        p.style = Paint.Style.STROKE; p.strokeWidth = 10 * d; p.strokeCap = Paint.Cap.ROUND
        p.color = withAlpha(fg, 34)
        cv.drawCircle(cx, cy, r, p)
        p.color = accent
        cv.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * shown, false, p)
    }
}

/** Minimal flat preview progress overlay: thin track, white fill/thumb,
 *  draggable seek with 5% detent haptic ticks and edge thud. */
class PreviewProgressView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    var progress: Float = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var onSeek: ((Float) -> Unit)? = null
    var onScrub: ((Boolean) -> Unit)? = null
    private var lastTick = -1
    private var atEdge = 0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init { isClickable = true; contentDescription = "预览进度，拖动跳转" }
    override fun onMeasure(wSpec: Int, hSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(wSpec), (28 * d).roundToInt())
    override fun onDraw(cv: Canvas) {
        val pad = 14 * d; val cy = height / 2f; val h = 4 * d
        val x0 = pad; val x1 = width - pad
        val tx = x0 + progress * (x1 - x0)
        p.style = Paint.Style.FILL; p.color = Color.argb(80, 255, 255, 255)
        cv.drawRoundRect(RectF(x0, cy - h / 2, x1, cy + h / 2), h / 2, h / 2, p)
        if (tx > x0) {
            p.color = Color.WHITE
            cv.drawRoundRect(RectF(x0, cy - h / 2, tx, cy + h / 2), h / 2, h / 2, p)
        }
        p.color = Color.WHITE
        cv.drawCircle(tx, cy, 7 * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1 * d
        p.color = Color.argb(90, 0, 0, 0)
        cv.drawCircle(tx, cy, 7 * d, p)
        p.style = Paint.Style.FILL
    }
    private fun seekToX(x: Float) {
        val pad = 14 * d
        val f = ((x - pad) / (width - 2 * pad).coerceAtLeast(1f)).coerceIn(0f, 1f)
        progress = f
        val tick = (f * 20).roundToInt()
        if (tick != lastTick) { if (lastTick >= 0) Haptics.detent(context); lastTick = tick }
        val edge = when { f <= 0f -> -1; f >= 1f -> 1; else -> 0 }
        if (edge != 0 && edge != atEdge) Haptics.thud(context, 0.6f)
        atEdge = edge
        onSeek?.invoke(f)
    }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTick = (progress * 20).roundToInt(); atEdge = 0
                onScrub?.invoke(true); seekToX(ev.x); return true
            }
            MotionEvent.ACTION_MOVE -> { seekToX(ev.x); return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                onScrub?.invoke(false); return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

/**
 * Video-editor trim timeline: waveform (or lyric ticks), dimmed cut
 * head/tail, big draggable handles with grip lines, selection frame,
 * time labels and a playhead. Drag a handle to trim, drag the middle
 * to move the whole window, tap outside to seek. All in place.
 */
class TrimTimelineView(ctx: Context) : View(ctx) {
    var env: FloatArray? = null
    var cueTimes: List<Double> = emptyList()
    var duration: Double = 0.0
    var startSec: Double = 0.0
    var endSec: Double = 0.0 // <=0 or >=duration = to end
    var playT: Double = 0.0
    var accent: Int = Color.rgb(255, 45, 120)
    var fg: Int = Color.WHITE
    var dark: Boolean = true
    var onTrim: ((Double, Double) -> Unit)? = null
    var onSeek: ((Double) -> Unit)? = null
    private val d = resources.displayMetrics.density
    private val handleW = 26f * d
    private var dragMode = 0 // 1 left handle, 2 right handle, 3 move window
    private var downX = 0f; private var downStart = 0.0; private var downEnd = 0.0
    private var moved = false

    private fun endNow() = if (endSec <= 0 || endSec > duration) duration else endSec
    private fun xOf(t: Double) = handleW + (width - handleW * 2) *
        (if (duration > 0) (t / duration).toFloat().coerceIn(0f, 1f) else 0f)
    private fun tOf(x: Float) = if (duration > 0)
        ((x - handleW) / (width - handleW * 2)).coerceIn(0f, 1f) * duration else 0.0
    private fun fmt(t: Double): String {
        val s = t.toInt().coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60)
    }

    override fun onDraw(cv: Canvas) {
        super.onDraw(cv)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val trackTop = 14f * d; val trackBot = height - 22f * d
        val trackH = trackBot - trackTop
        // track background
        p.color = withAlpha(fg, if (dark) 26 else 20)
        cv.drawRoundRect(RectF(handleW, trackTop, width - handleW, trackBot), 10f * d, 10f * d, p)
        if (duration <= 0) {
            p.color = withAlpha(fg, 130); p.textSize = 13f * d
            cv.drawText("生成歌曲后拖动两端把手剪切", handleW + 10f * d, height / 2f + 4f * d, p)
            return
        }
        val sx = xOf(startSec); val ex = xOf(endNow())
        // waveform / lyric ticks
        val e = env
        if (e != null && e.isNotEmpty()) {
            val step = 5f * d; val barW = 3f * d
            val n = ((width - handleW * 2) / step).toInt().coerceAtLeast(1)
            for (i in 0 until n) {
                val idx = (i.toFloat() / n * e.size).toInt().coerceIn(0, e.size - 1)
                val h = max(3f * d, e[idx] * trackH * 1.5f)
                val x = handleW + i * step + (step - barW) / 2
                val inSel = x in sx..ex
                p.color = if (inSel) accent else withAlpha(fg, 70)
                cv.drawRoundRect(RectF(x, (trackTop + trackBot - h) / 2,
                    x + barW, (trackTop + trackBot + h) / 2), barW / 2, barW / 2, p)
            }
        } else {
            val cy = (trackTop + trackBot) / 2
            p.strokeCap = Paint.Cap.ROUND
            p.color = withAlpha(fg, 60); p.strokeWidth = 4f * d
            cv.drawLine(handleW + 4f * d, cy, width - handleW - 4f * d, cy, p)
            p.color = accent
            cv.drawLine(sx, cy, ex, cy, p)
            p.color = withAlpha(accent, 170); p.strokeWidth = 1.5f * d
            for (t in cueTimes) {
                val x = xOf(t)
                cv.drawLine(x, cy - 8f * d, x, cy + 8f * d, p)
            }
        }
        // dim cut regions
        p.style = Paint.Style.FILL; p.color = Color.argb(150, 0, 0, 0)
        if (sx > handleW) cv.drawRect(handleW, trackTop, sx, trackBot, p)
        if (ex < width - handleW) cv.drawRect(ex, trackTop, width - handleW, trackBot, p)
        // selection frame (top/bottom rails)
        p.color = accent
        cv.drawRect(sx, trackTop - 3f * d, ex, trackTop, p)
        cv.drawRect(sx, trackBot, ex, trackBot + 3f * d, p)
        // playhead
        val px = xOf(playT)
        p.color = fg
        cv.drawRect(px - 1f * d, trackTop - 6f * d, px + 1f * d, trackBot + 6f * d, p)
        // handles: big rounded grips like a video editor
        for ((hx, isLeft) in listOf(sx to true, ex to false)) {
            val left = if (isLeft) hx - handleW else hx
            p.color = accent
            val r = 8f * d
            cv.drawRoundRect(RectF(left, trackTop - 6f * d, left + handleW, trackBot + 6f * d), r, r, p)
            // square off the inner edge so it reads as one selection frame
            if (isLeft) cv.drawRect(hx - r, trackTop - 6f * d, hx, trackBot + 6f * d, p)
            else cv.drawRect(hx, trackTop - 6f * d, hx + r, trackBot + 6f * d, p)
            p.color = Color.WHITE; p.strokeWidth = 2.2f * d; p.strokeCap = Paint.Cap.ROUND
            val gx = left + handleW / 2
            for (off in listOf(-3.5f, 3.5f)) {
                cv.drawLine(gx + off * d, height / 2 - 11f * d, gx + off * d, height / 2 + 11f * d, p)
            }
            p.style = Paint.Style.FILL
        }
        // time labels under handles + kept duration centered
        p.color = withAlpha(fg, 190); p.textSize = 11f * d
        p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        val close = ex - sx < 76f * d
        cv.drawText(fmt(startSec),
            (if (close) sx - 20f * d else sx).coerceIn(handleW + 14f * d, width - handleW - 14f * d),
            height - 6f * d, p)
        cv.drawText(fmt(endNow()),
            (if (close) ex + 20f * d else ex).coerceIn(handleW + 14f * d, width - handleW - 14f * d),
            height - 6f * d, p)
        if (ex - sx > 90f * d) {
            p.color = accent
            cv.drawText("保留 ${fmt(endNow() - startSec)}", (sx + ex) / 2, height - 6f * d, p)
        }
        p.textAlign = Paint.Align.LEFT
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (duration <= 0) return super.onTouchEvent(ev)
        val sx = xOf(startSec); val ex = xOf(endNow())
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downStart = startSec; downEnd = endNow(); moved = false
                dragMode = when {
                    abs(ev.x - sx) <= handleW * 1.15f -> 1
                    abs(ev.x - ex) <= handleW * 1.15f -> 2
                    ev.x in sx..ex -> 3
                    else -> 0
                }
                if (dragMode != 0) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragMode == 0) return true
                if (abs(ev.x - downX) > 4f * d) moved = true
                val t = tOf(ev.x)
                when (dragMode) {
                    1 -> onTrim?.invoke(t.coerceIn(0.0, downEnd - 1.0), downEnd)
                    2 -> onTrim?.invoke(downStart, t.coerceIn(downStart + 1.0, duration))
                    3 -> {
                        val len = downEnd - downStart
                        val ns = (downStart + (t - tOf(downX))).coerceIn(0.0, max(0.0, duration - len))
                        onTrim?.invoke(ns, ns + len)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragMode == 0 && !moved) onSeek?.invoke(tOf(ev.x))
                else if (dragMode == 3 && !moved) onSeek?.invoke(tOf(ev.x))
                dragMode = 0
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragMode = 0
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

/** Section header icon: drawn vector line icon, no background block.
 *  kind: 0 song(note) 1 align(crosshair) 2 layout(grid) 3 cover(image) 4 download */
class SectionIconView(ctx: Context, private val kind: Int, private val color: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(cv: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.1f * d
        p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; p.color = color
        when (kind) {
            0 -> { // music note
                val path = Path().apply {
                    moveTo(cx + 5 * d, cy - 9 * d); lineTo(cx + 5 * d, cy + 5 * d)
                    moveTo(cx + 5 * d, cy - 9 * d); quadTo(cx + 10.5f * d, cy - 7 * d, cx + 9.5f * d, cy - 1.5f * d)
                }
                cv.drawPath(path, p)
                p.style = Paint.Style.FILL
                cv.drawOval(RectF(cx - 6.5f * d, cy + 2.5f * d, cx + 1.5f * d, cy + 8.5f * d), p)
            }
            1 -> { // align: crosshair + ticks
                cv.drawCircle(cx, cy, 6.5f * d, p)
                cv.drawLine(cx, cy - 10.5f * d, cx, cy - 4 * d, p)
                cv.drawLine(cx, cy + 4 * d, cx, cy + 10.5f * d, p)
                cv.drawLine(cx - 10.5f * d, cy, cx - 4 * d, cy, p)
                cv.drawLine(cx + 4 * d, cy, cx + 10.5f * d, cy, p)
                p.style = Paint.Style.FILL; cv.drawCircle(cx, cy, 1.9f * d, p)
            }
            2 -> { // layout: grid of panels
                cv.drawRoundRect(RectF(cx - 10 * d, cy - 10 * d, cx - 1.5f * d, cy - 1.5f * d), 2.5f * d, 2.5f * d, p)
                cv.drawRoundRect(RectF(cx + 1.5f * d, cy - 10 * d, cx + 10 * d, cy - 1.5f * d), 2.5f * d, 2.5f * d, p)
                cv.drawRoundRect(RectF(cx - 10 * d, cy + 1.5f * d, cx - 1.5f * d, cy + 10 * d), 2.5f * d, 2.5f * d, p)
                p.style = Paint.Style.FILL
                cv.drawRoundRect(RectF(cx + 1.5f * d, cy + 1.5f * d, cx + 10 * d, cy + 10 * d), 2.5f * d, 2.5f * d, p)
            }
            3 -> { // cover image
                cv.drawRoundRect(RectF(cx - 10 * d, cy - 8.5f * d, cx + 10 * d, cy + 8.5f * d), 4 * d, 4 * d, p)
                p.style = Paint.Style.FILL; cv.drawCircle(cx - 4.5f * d, cy - 3.5f * d, 1.9f * d, p)
                p.style = Paint.Style.STROKE
                val path = Path().apply {
                    moveTo(cx - 10 * d, cy + 6.5f * d); lineTo(cx - 2.5f * d, cy - 1 * d)
                    lineTo(cx + 3 * d, cy + 4 * d); lineTo(cx + 6.5f * d, cy + 1 * d); lineTo(cx + 10 * d, cy + 4.5f * d)
                }
                cv.drawPath(path, p)
            }
            else -> { // download
                cv.drawLine(cx, cy - 10 * d, cx, cy + 4 * d, p)
                val path = Path().apply {
                    moveTo(cx - 5.5f * d, cy - 1 * d); lineTo(cx, cy + 4.5f * d); lineTo(cx + 5.5f * d, cy - 1 * d)
                }
                cv.drawPath(path, p)
                cv.drawLine(cx - 9 * d, cy + 9.5f * d, cx + 9 * d, cy + 9.5f * d, p)
            }
        }
    }
}
