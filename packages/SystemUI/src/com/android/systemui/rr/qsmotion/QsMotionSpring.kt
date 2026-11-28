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
            val ratio = ratio(bounce)
            val frequency =
                if (ratio >= 1f) {
                    2f * PI.toFloat() / ln(2f) / duration
                } else {
                    ln(ratio / (sqrt(1f - ratio * ratio) * .001f)) / (ratio * duration)
                }
            return QsMotionSpring(ratio, frequency)
        }

        fun ratio(bounce: Float): Float = 1f / (1f + bounce)
    }
}

class QsMotionTwoStageSpring(
    firstDuration: Float,
    firstBounce: Float,
    secondDuration: Float,
    secondBounce: Float,
) {
    val peak = firstDuration
    val first: QsMotionSpring
    val second: QsMotionSpring

    init {
        require(firstBounce > 0f && secondBounce > 0f)
        val a = QsMotionSpring.ratio(firstBounce)
        val b = QsMotionSpring.ratio(secondBounce)
        first = QsMotionSpring(a, PI.toFloat() / (firstDuration * sqrt(1f - a * a)))
        second = QsMotionSpring(b, ln(1000f / sqrt(1f - b * b)) / (b * secondDuration))
    }

    fun at(time: Float): QsMotionSpring = if (time < peak) first else second
}
