/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.qsmotion

import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.sqrt

class QsMotionSpring(val dampingRatio: Float, val frequency: Float) {
    val stiffness = frequency * frequency
    val damping = 2f * dampingRatio * frequency

    companion object {
        fun of(duration: Float, bounce: Float): QsMotionSpring {
            val ratio = 1f / (1f + bounce)
            val frequency =
                if (ratio >= 1f) {
                    2f * PI.toFloat() / ln(2f) / duration
                } else {
                    ln(ratio / (sqrt(1f - ratio * ratio) * .001f)) / (ratio * duration)
                }
            return QsMotionSpring(ratio, frequency)
        }
    }
}
