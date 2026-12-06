/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth.render

import android.view.animation.PathInterpolator

object DepthMotion {

    const val WAKE_SCALE = 1.04f
    const val WAKE_COPY_ALPHA = 0.22f
    const val WAKE_BLUR_DP = 16f
    const val WAKE_LUMA = 0.3f
    const val WAKE_RISE_DP = 28f

    private const val WAKE_MS = 640f
    private const val REDUCED_END = 0.52f

    private val EMPHASIZED_DECELERATE = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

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
}
