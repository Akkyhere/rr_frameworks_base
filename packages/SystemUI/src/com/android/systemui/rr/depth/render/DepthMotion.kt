/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth.render

import android.graphics.Color
import android.graphics.ColorMatrix
import android.view.animation.PathInterpolator

object DepthMotion {

    const val WAKE_SCALE = 1.04f
    const val WAKE_COPY_ALPHA = 0.22f
    const val WAKE_BLUR_DP = 16f
    const val WAKE_LUMA = 0.3f
    const val WAKE_RISE_DP = 28f
    const val LIFT_SCALE = 1.08f
    const val SHADE_GONE = 0.35f
    const val INK_LUMA = 0.08f
    const val INK_SATURATION = 0.4f
    const val FULL_LUMA = 0.32f
    const val HAIRLINE_ALPHA = 0.9f
    const val HAIRLINE_DP = 1.75f
    const val BURN_IN_DP = 4f

    private const val WAKE_MS = 640f
    private const val REDUCED_END = 0.52f
    private const val LIFT_FADE_START_MS = 40f
    private const val LIFT_END_MS = 200f

    private val EMPHASIZED_DECELERATE = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    private val STANDARD = PathInterpolator(0.2f, 0f, 0f, 1f)

    @JvmStatic
    fun segment(t: Float, start: Float, end: Float): Float =
        ((t - start) / (end - start)).coerceIn(0f, 1f)

    @JvmStatic
    fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t

    private fun ms(t: Float, start: Float, end: Float) = segment(t, start / WAKE_MS, end / WAKE_MS)

    @JvmStatic
    fun wakeScale(t: Float, reduced: Boolean): Float =
        if (reduced) 1f else lerp(WAKE_SCALE, 1f, EMPHASIZED_DECELERATE.getInterpolation(t))

    @JvmStatic
    fun wakeCopyAlpha(t: Float, fromInk: Boolean, reduced: Boolean): Float {
        val from = if (fromInk) WAKE_COPY_ALPHA else 0f
        return lerp(from, 1f, if (reduced) segment(t, 0f, REDUCED_END) else ms(t, 40f, 460f))
    }

    @JvmStatic
    fun wakeBlurDp(t: Float, reduced: Boolean): Float =
        if (reduced) 0f else lerp(WAKE_BLUR_DP, 0f, ms(t, 40f, 460f))

    @JvmStatic
    fun wakeLuma(t: Float, reduced: Boolean): Float =
        lerp(WAKE_LUMA, 1f, if (reduced) segment(t, 0f, REDUCED_END) else ms(t, 0f, 360f))

    @JvmStatic
    fun wakeInk(t: Float, reduced: Boolean): Float =
        1f - if (reduced) segment(t, 0f, REDUCED_END) else ms(t, 0f, 380f)

    @JvmStatic
    fun wakeFull(t: Float, reduced: Boolean): Float =
        1f - if (reduced) segment(t, 0f, REDUCED_END) else ms(t, 0f, 460f)

    @JvmStatic
    fun wakeSubjectAlpha(t: Float, fromInk: Boolean, reduced: Boolean): Float =
        when {
            fromInk -> 1f
            reduced -> segment(t, 0f, REDUCED_END)
            else -> ms(t, 0f, 300f)
        }

    @JvmStatic
    fun wakeRiseDp(t: Float, reduced: Boolean): Float =
        if (reduced) 0f
        else WAKE_RISE_DP * (1f - EMPHASIZED_DECELERATE.getInterpolation(ms(t, 80f, 560f)))

    @JvmStatic
    fun wakeSweep(t: Float): Float {
        val start = 120f / WAKE_MS
        val end = 560f / WAKE_MS
        if (t <= start || t >= end) return -1f
        return STANDARD.getInterpolation(segment(t, start, end))
    }

    @JvmStatic
    fun liftScale(ms: Float): Float =
        lerp(1f, LIFT_SCALE, EMPHASIZED_DECELERATE.getInterpolation(segment(ms, 0f, LIFT_END_MS)))

    @JvmStatic
    fun liftAlpha(ms: Float): Float = 1f - segment(ms, LIFT_FADE_START_MS, LIFT_END_MS)

    @JvmStatic
    fun shadeSubjectAlpha(expansion: Float): Float = 1f - segment(expansion, 0f, SHADE_GONE)

    @JvmStatic
    fun subjectMatrix(
        out: ColorMatrix,
        luma: Float,
        saturation: Float,
        tint: Int,
        dim: Float,
    ): Boolean {
        val keep = luma * (1f - dim)
        if (keep == 1f && saturation == 1f) return false
        val grey = 1f - saturation
        val r = 0.213f * grey * keep
        val g = 0.715f * grey * keep
        val b = 0.072f * grey * keep
        val s = saturation * keep
        out.set(
            floatArrayOf(
                r + s, g, b, 0f, Color.red(tint) * dim,
                r, g + s, b, 0f, Color.green(tint) * dim,
                r, g, b + s, 0f, Color.blue(tint) * dim,
                0f, 0f, 0f, 1f, 0f,
            )
        )
        return true
    }
}
