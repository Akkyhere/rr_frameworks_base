/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench

import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.sqrt

class WorkbenchSpring(val duration: Float, val bounce: Float) {
    val dampingRatio = 1f / (1f + bounce)
    val stiffness: Float

    init {
        val frequency = if (dampingRatio >= 1f) {
            CRITICALLY_DAMPED_NATURAL_FREQ_FACTOR / duration
        } else {
            ln(dampingRatio / (sqrt(1f - dampingRatio * dampingRatio) * SETTLED)) /
                (dampingRatio * duration)
        }
        stiffness = frequency * frequency
    }

    private companion object {
        val CRITICALLY_DAMPED_NATURAL_FREQ_FACTOR = 2f * PI.toFloat() / ln(2f)
        const val SETTLED = .001f
    }
}

object WorkbenchMotion {
    val STAGGER = listOf(0L, 20L, 40L, 50L, 60L)

    val ENTER = WorkbenchSpring(.5f, 0f)
    val SWITCH = WorkbenchSpring(.5f, 0f)
    val MAIN_SIZE = WorkbenchSpring(.5f, 0f)
    val RELAYOUT = WorkbenchSpring(.5f, 0f)
    val EXIT = WorkbenchSpring(.5f, 0f)
    val REMOVE = WorkbenchSpring(.25f, 0f)
    val BACKDROP_IN = WorkbenchSpring(.3f, 0f)
    val BACKDROP_OUT = WorkbenchSpring(.25f, 0f)

    const val PRESS_SCALE = .973f
    const val REMOVE_SCALE = .7f
}
