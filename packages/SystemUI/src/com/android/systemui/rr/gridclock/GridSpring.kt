/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.gridclock

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

object GridSpring {
    const val RESIZE_SECONDS = 0.7f
    const val MOVE_SECONDS = 0.5f

    private const val DAMPING_RATIO = 0.8
    private const val DURATION_PER_RESPONSE = 1.4

    fun progress(seconds: Float, duration: Float): Float {
        if (seconds >= duration) return 1f
        val response = duration / DURATION_PER_RESPONSE
        val natural = 2 * PI / response
        val damped = natural * sqrt(1 - DAMPING_RATIO * DAMPING_RATIO)
        val decay = exp(-DAMPING_RATIO * natural * seconds)
        return (1 - decay * (cos(damped * seconds) +
            DAMPING_RATIO * natural / damped * sin(damped * seconds))).toFloat()
    }
}
