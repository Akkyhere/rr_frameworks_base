/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import kotlin.math.roundToInt

object DepthSettings {
    const val ENABLED = "rr_depth_enabled"
    const val SUBJECT_ID = "rr_depth_subject_id"
    const val OPACITY = "rr_depth_opacity"
    const val FADE = "rr_depth_fade"
    const val PARALLAX = "rr_depth_parallax"
    const val AOD_REVEAL = "rr_depth_aod_reveal"
    const val UNLOCK_LIFT = "rr_depth_unlock_lift"
    const val FRAMING = "rr_depth_framing"

    const val DEFAULT_ENABLED = 0
    const val DEFAULT_OPACITY = 100
    const val DEFAULT_FADE = 30

    const val PARALLAX_OFF = 0
    const val PARALLAX_SUBTLE = 1
    const val PARALLAX_STRONG = 2
    const val DEFAULT_PARALLAX = PARALLAX_SUBTLE

    const val DEFAULT_AOD_REVEAL = 1
    const val DEFAULT_UNLOCK_LIFT = 1

    const val FRAMING_BEHIND = 0
    const val DEFAULT_FRAMING = FRAMING_BEHIND

    private const val FADE_SPAN = 4.6f / 844f
    private const val FADE_INSET = 54f / 844f

    @JvmStatic
    fun fadeHeightPx(fade: Int, height: Int): Int =
        (height * fade.coerceIn(0, 100) * FADE_SPAN).roundToInt()

    @JvmStatic
    fun fadeInsetPx(fade: Int, height: Int): Int =
        if (fade > 0) (height * FADE_INSET).roundToInt() else 0
}
