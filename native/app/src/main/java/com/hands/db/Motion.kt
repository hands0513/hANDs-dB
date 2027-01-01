package com.hands.db

import android.content.Context
import android.graphics.Color
import android.view.animation.Interpolator
import android.widget.ScrollView
import kotlin.math.*

/**
 * Lightweight motion + professional color library (zero dependencies).
 *
 * Flubber-style shape morphing, reimplemented natively: instead of tweening
 * a position linearly, moving capsules/thumbs squash-and-stretch with their
 * velocity (volume-preserving: wider while travelling, taller when settled)
 * and settle on a damped spring — the same visual idea as flubber's path
 * interpolation, at a fraction of the cost (a few floats per frame).
 */
object Flubber {
    /** Damped spring settle: fast attack, one soft overshoot, no wobble tail. */
    val spring = Interpolator { t ->
        val x = t.coerceIn(0f, 1f)
        if (x >= 1f) 1f else (1f - exp(-6.5f * x) * cos(9.0f * x)).toFloat()
    }
    /** Smootherstep (quintic): zero velocity + zero acceleration at both ends. */
    val smoother = Interpolator { t ->
        val x = t.coerceIn(0f, 1f); x * x * x * (x * (x * 6f - 15f) + 10f)
    }
    /** Ease-out quint: decisive start, long gentle landing (page entrances). */
    val outQuint = Interpolator { t ->
        val u = 1f - t.coerceIn(0f, 1f); 1f - u * u * u * u * u
    }
    /** Press-in: quick, slightly resistant. */
    val pressIn = Interpolator { t ->
        val x = t.coerceIn(0f, 1f); 1f - (1f - x).pow(2.2f)
    }

    /**
     * Volume-preserving squash for a travelling capsule.
     * @param velocity normalized travel speed (segments/sec-ish, sign = direction)
     * @return (widthScale, heightScale) — wider+shorter while moving fast.
     */
    fun squash(velocity: Float): Pair<Float, Float> {
        val v = min(abs(velocity), 3f) / 3f            // 0..1
        val w = 1f + 0.16f * v                          // stretch along travel
        return w to (1f / sqrt(w))                      // keep area ~constant
    }
}

/**
 * Professional color library: curated accent schemes (dark/light pairs tuned
 * for contrast on pure black / iOS gray), tonal scale generation, harmony
 * derivation (analogous / complementary / triadic) and WCAG contrast checks.
 * Flat design rule kept: base stays pure black/white, one accent only —
 * harmony colors are preview/derivation helpers, not extra UI colors.
 */
object ColorLib {
    data class Scheme(val name: String, val darkAccent: Int, val lightAccent: Int)

    // First ten keep their historical indices (persisted schemeIdx);
    // the rest extend the library with professional hues.
    val schemes = listOf(
        Scheme("黑白灰", Color.rgb(245, 245, 247), Color.rgb(28, 28, 30)),
        Scheme("品牌玫红", Color.rgb(255, 77, 109), Color.rgb(225, 29, 72)),
        Scheme("玫红", Color.rgb(255, 90, 140), Color.rgb(225, 29, 72)),
        Scheme("迪斯科绿", Color.rgb(30, 215, 96), Color.rgb(18, 160, 70)),
        Scheme("深蓝", Color.rgb(125, 184, 255), Color.rgb(37, 99, 235)),
        Scheme("薄荷", Color.rgb(94, 234, 190), Color.rgb(13, 148, 120)),
        Scheme("葡萄", Color.rgb(196, 168, 255), Color.rgb(124, 58, 237)),
        Scheme("暖橙", Color.rgb(255, 176, 102), Color.rgb(234, 88, 12)),
        Scheme("樱花粉", Color.rgb(255, 183, 197), Color.rgb(219, 39, 119)),
        Scheme("柠檬黄", Color.rgb(250, 224, 90), Color.rgb(202, 138, 4)),
        Scheme("电光青", Color.rgb(80, 225, 255), Color.rgb(8, 145, 178)),
        // --- professional library extension ---
        Scheme("靛蓝", Color.rgb(148, 163, 255), Color.rgb(79, 70, 229)),
        Scheme("孔雀蓝", Color.rgb(94, 200, 216), Color.rgb(14, 116, 144)),
        Scheme("珊瑚", Color.rgb(255, 150, 130), Color.rgb(234, 88, 60)),
        Scheme("琥珀", Color.rgb(251, 191, 36), Color.rgb(180, 83, 9)),
        Scheme("青柠", Color.rgb(190, 242, 100), Color.rgb(101, 163, 13)),
        Scheme("玫瑰", Color.rgb(253, 164, 175), Color.rgb(190, 18, 60)),
        Scheme("天蓝", Color.rgb(125, 211, 252), Color.rgb(2, 132, 199)),
        Scheme("紫罗兰", Color.rgb(216, 180, 254), Color.rgb(147, 51, 234)),
        Scheme("翡翠", Color.rgb(110, 231, 183), Color.rgb(5, 150, 105)),
        Scheme("石墨", Color.rgb(209, 213, 219), Color.rgb(75, 85, 99)))

    private fun relLuminance(c: Int): Double {
        fun ch(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }

    /** WCAG contrast ratio 1..21. */
    fun contrast(a: Int, b: Int): Double {
        val la = relLuminance(a); val lb = relLuminance(b)
        val (hi, lo) = if (la >= lb) la to lb else lb to la
        return (hi + 0.05) / (lo + 0.05)
    }

    /** Readable foreground (black/white) on top of [bg], by real contrast. */
    fun onColor(bg: Int): Int =
        if (contrast(bg, Color.BLACK) >= contrast(bg, Color.WHITE)) Color.BLACK else Color.WHITE

    private fun shiftHue(c: Int, deg: Float): Int {
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
        hsv[0] = (hsv[0] + deg + 360f) % 360f
        return Color.HSVToColor(hsv)
    }

    /** Harmony partners of an accent: analogous ±32°, complementary, triadic. */
    fun harmony(accent: Int): List<Pair<String, Int>> = listOf(
        "邻近" to shiftHue(accent, -32f),
        "主色" to accent,
        "邻近" to shiftHue(accent, 32f),
        "互补" to shiftHue(accent, 180f),
        "三色" to shiftHue(accent, 120f),
        "三色" to shiftHue(accent, 240f))

    /** Tonal scale: 5 steps from deep shade to soft tint of the accent. */
    fun tonal(accent: Int): List<Int> {
        val hsv = FloatArray(3); Color.colorToHSV(accent, hsv)
        return listOf(0.45f, 0.7f, 1f, 0.72f, 0.45f).mapIndexed { i, f ->
            val h = hsv.copyOf()
            if (i < 2) h[2] = (h[2] * f).coerceIn(0f, 1f)
            else if (i > 2) h[1] = (h[1] * f).coerceIn(0f, 1f)
            Color.HSVToColor(h)
        }
    }
}

/**
 * Smooth scrolling: capped fling velocity (no runaway), rubber-band
 * overscroll that stretches content a few px and springs back, no glow.
 */
class SmoothScrollView(ctx: Context) : ScrollView(ctx) {
    init {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }
    override fun fling(velocityY: Int) {
        val cap = (resources.displayMetrics.density * 4200).toInt()
        super.fling(velocityY.coerceIn(-cap, cap))
    }
    override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
        val child = getChildAt(0) ?: return
        if (clampedY) {
            // Rubber-band: translate content against the edge, damped.
            val over = if (scrollY <= 0) scrollY else scrollY - (child.height - height).coerceAtLeast(0)
            val damped = (over * 0.35f).coerceIn(-90f, 90f)
            child.translationY = -damped
            child.animate().translationY(0f).setDuration(320)
                .setInterpolator(Flubber.spring).start()
        }
    }
}
