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

fun mixColor(a: Int, b: Int, t: Float): Int = Color.rgb(
    (Color.red(a) + (Color.red(b) - Color.red(a)) * t).roundToInt(),
    (Color.green(a) + (Color.green(b) - Color.green(a)) * t).roundToInt(),
    (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).roundToInt())
fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

/** Frosted-glass surface: translucent fill, hairline edge, specular top highlight (lensing feel). */
class GlassDrawable(
    private val fill: Int, private val radiusPx: Float,
    private val stroke: Int, private val highlight: Int,
    private val gradientTo: Int? = null
) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(cv: Canvas) {
        val r = RectF(bounds)
        p.shader = null // solid surface only, gradientTo intentionally ignored
        p.style = Paint.Style.FILL; p.color = fill
        cv.drawRoundRect(r, radiusPx, radiusPx, p)
        p.shader = null
        // Clean solid surface: no specular arc/highlight curve, only a subtle hairline edge.
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1f, radiusPx / 28f)
        val inset = p.strokeWidth / 2
        p.color = stroke
        cv.drawRoundRect(RectF(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset), radiusPx, radiusPx, p)
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Ambient background: deep base, soft accent/indigo halos, faint diagonal sheen. No glow clutter. */
class BgView(ctx: Context, private val bg: Int, private val accent: Int, private val dark: Boolean) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(cv: Canvas) {
        // iOS material backdrop: solid base + one very soft blurred accent
        // halo (gaussian-like radial falloff) so translucent cards/nav/buttons
        // have something to blur over. Content layer stays clear.
        p.shader = null; p.color = bg
        cv.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        val r = max(width, height) * 0.85f
        p.shader = RadialGradient(width * 0.82f, -height * 0.08f, r,
            intArrayOf(withAlpha(accent, if (dark) 34 else 26), Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        p.shader = RadialGradient(width * 0.08f, height * 1.02f, r * 0.8f,
            intArrayOf(withAlpha(if (dark) Color.WHITE else Color.BLACK, if (dark) 14 else 10), Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        p.shader = null
    }
    /** Small bitmap of this ambience, used as the real-blur backdrop for the nav bar. */
    fun snapshot(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(max(2, w), max(2, h), Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val oldW = width; val oldH = height
        measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        layout(0, 0, w, h); draw(cv)
        if (oldW > 0) { measure(MeasureSpec.makeMeasureSpec(oldW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(oldH, MeasureSpec.EXACTLY)); layout(0, 0, oldW, oldH) }
        return bmp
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
        setMeasuredDimension((51 * d).roundToInt(), (48 * d).roundToInt()) // 48dp touch target, 31dp visual
    override fun onDraw(cv: Canvas) {
        val trackW = 51 * d; val trackH = 31 * d
        val top = (height - trackH) / 2f
        val off = if (dark) Color.rgb(57, 57, 61) else Color.rgb(233, 233, 234)
        p.style = Paint.Style.FILL
        p.color = mixColor(off, accent, frac.coerceIn(0f, 1f))
        cv.drawRoundRect(RectF(0f, top, trackW, top + trackH), trackH / 2, trackH / 2, p)
        val thumbD = 27 * d
        val stretchPx = stretch * 7 * d
        val cx = 2 * d + thumbD / 2 + frac.coerceIn(0f, 1f) * (trackW - thumbD - 4 * d)
        val cy = height / 2f
        val tw = thumbD + stretchPx
        val left = (cx - tw / 2).coerceIn(2 * d - stretchPx * frac, trackW - 2 * d - tw + stretchPx * (1 - frac))
        // thumb shadow + body + specular top
        p.setShadowLayer(3.5f * d, 0f, 2f * d, withAlpha(Color.BLACK, 90))
        p.color = Color.WHITE
        cv.drawRoundRect(RectF(left, cy - thumbD / 2, left + tw, cy + thumbD / 2), thumbD / 2, thumbD / 2, p)
        p.clearShadowLayer()
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1f, d * 0.6f); p.color = withAlpha(Color.BLACK, 18)
        cv.drawRoundRect(RectF(left, cy - thumbD / 2, left + tw, cy + thumbD / 2), thumbD / 2, thumbD / 2, p)
        p.style = Paint.Style.FILL
    }
    private fun animateTo(to: Float, spring: Boolean = true) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(frac, to).apply {
            duration = 300
            interpolator = if (spring) OvershootInterpolator(1.15f) else DecelerateInterpolator()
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
                    frac = ((ev.x - 15.5f * d) / (51 * d - 31 * d)).coerceIn(0f, 1f); invalidate()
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
        setMeasuredDimension(MeasureSpec.getSize(wSpec), (58 * d).roundToInt())
    private fun frac() = if (maxV > min) (v - min) / (maxV - min) else 0f
    private fun tickIndex(x: Float): Int {
        val f = if (maxV > min) (x - min) / (maxV - min) else 0f
        return (f * 20).roundToInt() // detent every 5%
    }
    override fun onDraw(cv: Canvas) {
        val pad = 16 * d
        val trackY = height - 20 * d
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
            p.setShadowLayer(6 * d, 0f, 3 * d, withAlpha(Color.BLACK, 80))
            p.color = if (dark) Color.rgb(44, 44, 48) else Color.WHITE
            cv.drawRoundRect(RectF(bx - bw / 2, by, bx + bw / 2, by + bh), 14 * d, 14 * d, p)
            p.clearShadowLayer()
            p.color = accent
            val tri = Path().apply {
                moveTo(tx - 6 * d, by + bh - d); lineTo(tx + 6 * d, by + bh - d); lineTo(tx, by + bh + 6 * d); close()
            }
            p.color = if (dark) Color.rgb(44, 44, 48) else Color.WHITE
            cv.drawPath(tri, p)
            textP.color = fg
            cv.drawText(label, bx, by + bh / 2 - (textP.descent() + textP.ascent()) / 2, textP)
        }
        // thumb: large, soft shadow, specular
        val r = 14 * d * thumbScale
        p.setShadowLayer(5 * d, 0f, 2.5f * d, withAlpha(Color.BLACK, 110))
        p.color = Color.WHITE
        cv.drawCircle(tx, trackY, r, p)
        p.clearShadowLayer()
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1f, d * 0.6f); p.color = withAlpha(Color.BLACK, 22)
        cv.drawCircle(tx, trackY, r - p.strokeWidth / 2, p); p.style = Paint.Style.FILL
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
                    duration = 220; interpolator = OvershootInterpolator(2f)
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
                    private val onPick: (Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var sel = selected
    private var thumbFrac = selected.toFloat()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13.5f * d; textAlign = Paint.Align.CENTER
    }
    init { isClickable = true }
    override fun onMeasure(wSpec: Int, hSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(wSpec), (44 * d).roundToInt())
    override fun onDraw(cv: Canvas) {
        val r = height / 2f
        p.style = Paint.Style.FILL
        p.color = if (dark) Color.rgb(36,36,38) else Color.rgb(233,233,236)
        cv.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1f, d * 0.6f)
        p.color = withAlpha(fg, if (dark) 30 else 22)
        cv.drawRoundRect(RectF(0.5f, 0.5f, width - 0.5f, height - 0.5f), r, r, p)
        p.style = Paint.Style.FILL
        val segW = (width - 6 * d) / labels.size
        val tx = 3 * d + thumbFrac * segW
        p.setShadowLayer(4 * d, 0f, 2 * d, withAlpha(Color.BLACK, if (dark) 120 else 55))
        p.color = if (dark) Color.rgb(58, 58, 62) else Color.WHITE
        cv.drawRoundRect(RectF(tx, 3 * d, tx + segW, height - 3 * d), (height - 6 * d) / 2, (height - 6 * d) / 2, p)
        p.clearShadowLayer()
        p.style = Paint.Style.FILL
        labels.forEachIndexed { i, label ->
            val cx = 3 * d + segW * i + segW / 2
            textP.typeface = Typeface.create(if (i == sel) "sans-serif-medium" else "sans-serif",
                if (i == sel) Typeface.BOLD else Typeface.NORMAL)
            textP.color = if (i == sel) fg else withAlpha(fg, 165)
            cv.drawText(label, cx, height / 2f - (textP.descent() + textP.ascent()) / 2, textP)
            if (i > 0 && i != sel && i - 1 != sel) { // hairline separators between unselected
                p.color = withAlpha(fg, 36)
                val sx = 3 * d + segW * i
                cv.drawRect(sx - d * 0.4f, height * 0.28f, sx + d * 0.4f, height * 0.72f, p)
            }
        }
    }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP) {
            val segW = (width - 6 * d) / labels.size
            val i = ((ev.x - 3 * d) / segW).toInt().coerceIn(0, labels.size - 1)
            if (i != sel) {
                sel = i; Haptics.selection(context)
                ValueAnimator.ofFloat(thumbFrac, i.toFloat()).apply {
                    duration = 320; interpolator = OvershootInterpolator(0.9f)
                    addUpdateListener { thumbFrac = it.animatedValue as Float; invalidate() }; start()
                }
                onPick(i)
            } else Haptics.tick(context, 0.3f)
            return true
        }
        return ev.actionMasked == MotionEvent.ACTION_DOWN || super.onTouchEvent(ev)
    }
}

/** Floating frosted bottom nav: sliding capsule, drawn vector icons (no emoji/glyph icons). */
class NavView(ctx: Context, private val labels: List<String>, selected: Int,
              private val accent: Int, private val fg: Int,
              private val onPick: (Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var sel = selected
    private var capFrac = selected.toFloat()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * d; textAlign = Paint.Align.CENTER }
    init { isClickable = true }
    override fun onMeasure(wSpec: Int, hSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(wSpec), (62 * d).roundToInt())
    override fun onDraw(cv: Canvas) {
        val segW = width.toFloat() / labels.size
        val capW = segW - 14 * d
        val cx = segW * capFrac + segW / 2
        p.style = Paint.Style.FILL
        p.color = withAlpha(fg, 30)
        cv.drawRoundRect(RectF(cx - capW / 2, 7 * d, cx + capW / 2, height - 7 * d), 24 * d, 24 * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1f, d * 0.6f); p.color = withAlpha(fg, 22)
        cv.drawRoundRect(RectF(cx - capW / 2, 7 * d, cx + capW / 2, height - 7 * d), 24 * d, 24 * d, p)
        labels.forEachIndexed { i, label ->
            val ix = segW * i + segW / 2
            val color = if (i == sel) accent else withAlpha(fg, 150)
            drawIcon(cv, i, ix, 24 * d, color)
            textP.typeface = Typeface.create("sans-serif-medium", if (i == sel) Typeface.BOLD else Typeface.NORMAL)
            textP.color = color
            cv.drawText(label, ix, height - 11 * d, textP)
        }
    }
    private fun drawIcon(cv: Canvas, kind: Int, cx: Float, cy: Float, color: Int) {
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.9f * d; p.strokeCap = Paint.Cap.ROUND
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
            else -> { // sliders / settings
                for ((yy, knobX) in listOf(cy - 6 * d to cx + 3 * d, cy to cx - 4 * d, cy + 6 * d to cx + 5 * d)) {
                    cv.drawLine(cx - 9 * d, yy, cx + 9 * d, yy, p)
                    p.style = Paint.Style.FILL; cv.drawCircle(knobX, yy, 2.6f * d, p); p.style = Paint.Style.STROKE
                }
            }
        }
        p.style = Paint.Style.FILL
    }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP) {
            val i = (ev.x / (width.toFloat() / labels.size)).toInt().coerceIn(0, labels.size - 1)
            if (i != sel) {
                sel = i; Haptics.selection(context)
                ValueAnimator.ofFloat(capFrac, i.toFloat()).apply {
                    duration = 340; interpolator = OvershootInterpolator(0.8f)
                    addUpdateListener { capFrac = it.animatedValue as Float; invalidate() }; start()
                }
                onPick(i)
            }
            return true
        }
        return ev.actionMasked == MotionEvent.ACTION_DOWN || super.onTouchEvent(ev)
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
        p.style = Paint.Style.STROKE; p.strokeWidth = 7 * d; p.strokeCap = Paint.Cap.ROUND
        p.color = withAlpha(fg, 34)
        cv.drawCircle(cx, cy, r, p)
        p.color = accent
        cv.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * shown, false, p)
    }
}
