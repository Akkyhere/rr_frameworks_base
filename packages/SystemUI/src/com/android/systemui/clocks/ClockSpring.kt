/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.clocks

import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.sqrt

class ClockSpring(val dampingRatio: Float, val frequency: Float) {
    val stiffness = frequency * frequency

    companion object {
        fun of(duration: Float, bounce: Float): ClockSpring {
            val ratio = 1f / (1f + bounce)
            val frequency =
                if (ratio >= 1f) {
                    2f * PI.toFloat() / ln(2f) / duration
                } else {
                    ln(ratio / (sqrt(1f - ratio * ratio) * .001f)) / (ratio * duration)
                }
            return ClockSpring(ratio, frequency)
        }
    }
}
