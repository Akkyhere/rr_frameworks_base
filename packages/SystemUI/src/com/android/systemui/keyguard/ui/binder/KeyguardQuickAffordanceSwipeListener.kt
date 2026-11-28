/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.keyguard.ui.binder

import android.annotation.SuppressLint
import android.graphics.PointF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import com.android.systemui.animation.Expandable
import com.android.systemui.keyguard.ui.viewmodel.KeyguardQuickAffordanceHapticViewModel
import com.android.systemui.keyguard.ui.viewmodel.KeyguardQuickAffordanceViewModel
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.res.R
import kotlin.math.abs
import kotlin.math.max

class KeyguardQuickAffordanceSwipeListener(
    private val view: View,
    private val viewModel: KeyguardQuickAffordanceViewModel,
    private val hapticsViewModel: KeyguardQuickAffordanceHapticViewModel,
    private val touchListener: KeyguardQuickAffordanceOnTouchListener,
    private val longClickListener: View.OnLongClickListener,
    private val falsingManager: FalsingManager?,
) : View.OnTouchListener, View.OnLongClickListener {

    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop
    private val travel = view.resources.getDimension(R.dimen.keyguard_affordance_fixed_height)
    private val springBack by lazy {
        SpringAnimation(view, DynamicAnimation.TRANSLATION_Y, 0f).apply {
            spring.dampingRatio = DAMPING_RATIO
            spring.stiffness = STIFFNESS
        }
    }
    private val down = PointF()
    private var armed = false
    private var swiping = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down.set(event.rawX, event.rawY)
                swiping = false
                claim(true)
            }
            MotionEvent.ACTION_MOVE -> if (armed) onMove(event)
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> release(swiped = false)
        }
        return swiping || touchListener.onTouch(v, event)
    }

    override fun onLongClick(v: View): Boolean {
        claim(false)
        return longClickListener.onLongClick(v)
    }

    override fun onLongClickUseDefaultHapticFeedback(v: View): Boolean =
        longClickListener.onLongClickUseDefaultHapticFeedback(v)

    private fun onMove(event: MotionEvent) {
        val rise = down.y - event.rawY
        val drift = abs(event.rawX - down.x)
        if (!swiping && rise > touchSlop && rise > drift) {
            swiping = true
            touchListener.cancel()
            view.cancelLongPress()
            view.isPressed = false
            springBack.cancel()
        } else if (!swiping && max(-rise, drift) > touchSlop) {
            claim(false)
        }
        if (swiping) {
            val offset = (rise - touchSlop).coerceIn(0f, travel)
            view.translationY = -offset
            if (!view.isShown) {
                release(swiped = false)
            } else if (offset == travel) {
                release(swiped = true)
            }
        }
    }

    private fun claim(claimed: Boolean) {
        armed = claimed
        view.parent?.requestDisallowInterceptTouchEvent(claimed)
    }

    private fun release(swiped: Boolean) {
        armed = false
        if (swiped && falsingManager?.isProximityNear != true && viewModel.configKey != null) {
            hapticsViewModel.onQuickAffordanceLongPress(viewModel.isActivated)
            viewModel.onClicked(
                KeyguardQuickAffordanceViewModel.OnClickedParameters(
                    configKey = viewModel.configKey,
                    expandable = Expandable.fromView(view),
                    slotId = viewModel.slotId,
                )
            )
        }
        if (view.translationY != 0f) {
            springBack.start()
        }
    }

    companion object {
        const val SETTING = "rr_lockscreen_shortcut_swipe"
        private const val DAMPING_RATIO = 0.7f
        private const val STIFFNESS = 650f
    }
}
