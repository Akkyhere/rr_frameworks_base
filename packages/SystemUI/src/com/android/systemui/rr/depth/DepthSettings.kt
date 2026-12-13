/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import com.android.systemui.rr.depth.render.DepthStageDrawer

object DepthSettings {
    const val ENABLED = "rr_depth_enabled"
    const val SUBJECT_ID = "rr_depth_subject_id"
    const val OPACITY = "rr_depth_opacity"
    const val FADE = "rr_depth_fade"
    const val PARALLAX = "rr_depth_parallax"
    const val AOD_REVEAL = "rr_depth_aod_reveal"
    const val AOD_FULLSCREEN = "rr_depth_aod_fullscreen"
    const val UNLOCK_LIFT = "rr_depth_unlock_lift"
    const val FRAMING = "rr_depth_framing"
    const val CLOCK_SIZE = "rr_depth_clock_size"
    const val CLOCK_X = "rr_depth_clock_x"
    const val CLOCK_Y = "rr_depth_clock_y"

    const val DEFAULT_ENABLED = 0
    const val DEFAULT_OPACITY = DepthStageDrawer.DEFAULT_OPACITY
    const val DEFAULT_FADE = DepthStageDrawer.DEFAULT_FADE

    const val PARALLAX_OFF = 0
    const val PARALLAX_SUBTLE = 1
    const val PARALLAX_STRONG = 2
    const val DEFAULT_PARALLAX = PARALLAX_SUBTLE
    private const val PARALLAX_SUBTLE_DP = 6f
    private const val PARALLAX_STRONG_DP = 12f

    const val DEFAULT_AOD_REVEAL = 1
    const val DEFAULT_AOD_FULLSCREEN = 0
    const val DEFAULT_UNLOCK_LIFT = 1

    const val FRAMING_BEHIND = 0
    const val DEFAULT_FRAMING = FRAMING_BEHIND

    @JvmStatic
    fun parallaxDp(parallax: Int): Float =
        when (parallax) {
            PARALLAX_SUBTLE -> PARALLAX_SUBTLE_DP
            PARALLAX_STRONG -> PARALLAX_STRONG_DP
            else -> 0f
        }

    @JvmStatic
    fun fadeHeightPx(fade: Int, height: Int): Int = DepthStageDrawer.fadeHeightPx(fade, height)

    @JvmStatic
    fun fadeInsetPx(fade: Int, height: Int): Int = DepthStageDrawer.fadeInsetPx(fade, height)
}
