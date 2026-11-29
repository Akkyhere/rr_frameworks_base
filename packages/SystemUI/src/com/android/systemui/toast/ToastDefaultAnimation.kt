/*
 * Copyright (C) 2021 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.toast

import android.animation.ObjectAnimator
import android.animation.TimeInterpolator
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.animation.AnimatorSet
import com.android.systemui.rr.qsmotion.QsMotionSpring
import com.android.systemui.rr.qsmotion.QsMotionTwoStageSpring
import kotlin.math.ceil

class ToastDefaultAnimation {
    /**
     * sum of the in and out animation durations cannot exceed
     * [com.android.server.policy.PhoneWindowManager.TOAST_WINDOW_ANIM_BUFFER] to prevent the toast
     * window from being removed before animations are completed
     */
    companion object {
        private const val POP_FROM_X = .7f
        private const val POP_FROM_Y = .5f
        private val POP_X = QsMotionTwoStageSpring(.32f, 1f, .58f, .02f)
        private val POP_Y = QsMotionTwoStageSpring(.15f, 2f, .75f, .8f)
        private val SHRINK = QsMotionSpring.of(.35f, 0f)

        // total duration shouldn't exceed NotificationManagerService's delay for "in" animation
        fun toastIn(view: View, origin: Boolean): AnimatorSet? {
            val icon: View? = view.findViewById(com.android.systemui.res.R.id.icon)
            val text: View? = view.findViewById(com.android.systemui.res.R.id.text)
            if (icon == null || text == null) {
                return null
            }
            val linearInterp = LinearInterpolator()
            val scaleInterp = PathInterpolator(0f, 0f, 0f, 1f)
            val sX = ObjectAnimator.ofFloat(view, "scaleX", 0.9f, 1f).apply {
                interpolator = scaleInterp
                duration = 333
                if (origin) spring(900, POP_FROM_X, 1f) { POP_X.progress(it) }
            }
            val sY = ObjectAnimator.ofFloat(view, "scaleY", 0.9f, 1f).apply {
                interpolator = scaleInterp
                duration = 333
                if (origin) spring(900, POP_FROM_Y, 1f) { POP_Y.progress(it) }
            }
            val vA = ObjectAnimator.ofFloat(view, "alpha", 0f, 1f).apply {
                interpolator = linearInterp
                duration = 66
            }
            text.alpha = 0f // Set now otherwise won't apply until start delay
            val tA = ObjectAnimator.ofFloat(text, "alpha", 0f, 1f).apply {
                interpolator = linearInterp
                duration = 283
                startDelay = 50
            }
            icon.alpha = 0f // Set now otherwise won't apply until start delay
            val iA = ObjectAnimator.ofFloat(icon, "alpha", 0f, 1f).apply {
                interpolator = linearInterp
                duration = 283
                startDelay = 50
            }
            return AnimatorSet().apply {
                playTogether(sX, sY, vA, tA, iA)
            }
        }

        fun toastOut(view: View, origin: Boolean): AnimatorSet? {
            // total duration shouldn't exceed NotificationManagerService's delay for "out" anim
            val icon: View? = view.findViewById(com.android.systemui.res.R.id.icon)
            val text: View? = view.findViewById(com.android.systemui.res.R.id.text)
            if (icon == null || text == null) {
                return null
            }
            val linearInterp = LinearInterpolator()
            val scaleInterp = PathInterpolator(0.3f, 0f, 1f, 1f)
            val viewScaleX = ObjectAnimator.ofFloat(view, "scaleX", 1f, 0.9f).apply {
                interpolator = scaleInterp
                duration = 250
                if (origin) spring(250, POP_FROM_X) { SHRINK.progress(it, 5f) }
            }
            val viewScaleY = ObjectAnimator.ofFloat(view, "scaleY", 1f, 0.9f).apply {
                interpolator = scaleInterp
                duration = 250
                if (origin) spring(250, POP_FROM_Y) { SHRINK.progress(it, 5f) }
            }
            val viewElevation = ObjectAnimator.ofFloat(view, "elevation",
                view.elevation, 0f).apply {
                interpolator = linearInterp
                duration = 40
                startDelay = 150
            }
            val viewAlpha = ObjectAnimator.ofFloat(view, "alpha", 1f, 0f).apply {
                interpolator = linearInterp
                duration = 100
                startDelay = 150
            }
            val textAlpha = ObjectAnimator.ofFloat(text, "alpha", 1f, 0f).apply {
                interpolator = linearInterp
                duration = 166
            }
            val iconAlpha = ObjectAnimator.ofFloat(icon, "alpha", 1f, 0f).apply {
                interpolator = linearInterp
                duration = 166
            }
            return AnimatorSet().apply {
                playTogether(
                    viewScaleX,
                    viewScaleY,
                    viewElevation,
                    viewAlpha,
                    textAlpha,
                    iconAlpha)
            }
        }

        fun makeRoom(view: View, params: WindowManager.LayoutParams) {
            val metrics = view.resources.displayMetrics
            val base = view.resources.getDimension(
                com.android.internal.R.dimen.config_prefDialogWidth).toInt()
            val width = if (base in 1 until metrics.widthPixels) base else metrics.widthPixels
            view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.AT_MOST))
            val shadow = ceil(view.z * 2f).toInt()
            val room = shadow + maxOf(
                overshoot(view.measuredWidth, POP_FROM_X, POP_X),
                overshoot(view.measuredHeight, POP_FROM_Y, POP_Y))
            params.surfaceInsets.set(room, room, room, room)
            params.hasManualSurfaceInsets = true
        }

        private fun overshoot(size: Int, from: Float, spring: QsMotionTwoStageSpring): Int =
            ceil(size * (1f - from) * (spring.progress(spring.peak) - 1f) / 2f).toInt()

        private fun ObjectAnimator.spring(
            ms: Long,
            vararg values: Float,
            curve: (Float) -> Float,
        ) {
            setFloatValues(*values)
            duration = ms
            interpolator = TimeInterpolator { if (it < 1f) curve(it * ms / 1000f) else 1f }
        }
    }
}
