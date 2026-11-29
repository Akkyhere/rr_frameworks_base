/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.qsmotion

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

class QsMotionSpring(val dampingRatio: Float, val frequency: Float) {
    val stiffness = frequency * frequency
    val damping = 2f * dampingRatio * frequency

    fun progress(time: Float, velocity: Float = 0f): Float {
        if (dampingRatio >= 1f) {
            return 1f - exp(-frequency * time) * (1f + (frequency - velocity) * time)
        }
        val damped = frequency * sqrt(1f - dampingRatio * dampingRatio)
        val decay = exp(-dampingRatio * frequency * time)
        val swing = (dampingRatio * frequency - velocity) / damped
        return 1f - decay * (cos(damped * time) + swing * sin(damped * time))
    }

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

    fun progress(time: Float): Float =
        if (time < peak) {
            first.progress(time)
        } else {
            1f - (1f - first.progress(peak)) * (1f - second.progress(time - peak))
        }
}
