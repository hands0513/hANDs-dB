package com.hands.db

import android.view.animation.Interpolator
import kotlin.math.pow

/**
 * MeloX-inspired UI motion logic, reimplemented from scratch for hANDs#dB
 * (interaction ideas only — no GPL code or assets).
 *
 * All shared-element / lens / lyric-focus timings live here so every
 * transition can be tuned in one place, mirroring the "central
 * TransitionSpec" idea: nonlinear, in-place, interruptible.
 */
object TransitionSpec {
    /** Preview expand/collapse settle after a finger drag. */
    const val PREVIEW_SETTLE_MS = 380L
    /** Fraction of the drag track that commits expand/collapse on release. */
    const val PREVIEW_COMMIT = 0.32f
    /** Release velocity (px/ms) that commits regardless of position. */
    const val PREVIEW_FLING = 0.55f
    /** Bottom-nav lens travel. */
    const val LENS_MS = 420L
    /** Glass menu pop in/out. */
    const val MENU_IN_MS = 300L
    const val MENU_OUT_MS = 200L
    /** List row swipe spring-back. */
    const val SWIPE_BACK_MS = 320L
    /** Horizontal travel (dp) that commits a list swipe action. */
    const val SWIPE_COMMIT_DP = 88

    /** Apple-style ease: decisive start, long soft landing, no bounce tail. */
    val appleEase = Interpolator { t ->
        val x = t.coerceIn(0f, 1f)
        1f - (1f - x).pow(4.2f)
    }
    /** Controlled overshoot for pop-in surfaces (glass menu, lens settle). */
    val softOvershoot = Interpolator { t ->
        val x = t.coerceIn(0f, 1f) - 1f
        1f + x * x * (2.2f * x + 1.2f)
    }

    /** Smootherstep focus falloff: 1 at centre, 0 at |dist| >= 1. */
    fun focus(dist: Float): Float {
        val x = (1f - kotlin.math.abs(dist)).coerceIn(0f, 1f)
        return x * x * x * (x * (x * 6f - 15f) + 10f)
    }
}
