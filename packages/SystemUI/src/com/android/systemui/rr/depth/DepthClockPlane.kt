/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import android.graphics.Matrix
import android.view.View
import android.view.ViewGroup
import com.android.systemui.plugins.keyguard.ui.clocks.ClockViewIds
import com.android.systemui.res.R

class DepthClockPlane {

    private val ids =
        intArrayOf(
            R.id.clock_ls,
            ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL,
            ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE,
        )
    private val views = arrayOfNulls<View>(ids.size)
    private val appliedX = FloatArray(ids.size)
    private val appliedY = FloatArray(ids.size)
    private val appliedHidden = BooleanArray(ids.size)
    private val matrix = Matrix()
    private var root: ViewGroup? = null
    private var own: Array<out View> = emptyArray()
    private var ownX = 0f
    private var ownY = 0f

    private var tiltX = 0f
    private var tiltY = 0f
    private var riseY = 0f
    private var burnInX = 0f
    private var burnInY = 0f
    private var userHidden = false

    fun attach(root: ViewGroup) {
        if (this.root === root) return
        detach()
        this.root = root
        apply()
    }

    fun detach() {
        for (i in views.indices) release(i)
        root = null
    }

    fun setOwnViews(vararg views: View) {
        own = views
        ownX = Float.NaN
        apply()
    }

    fun setTilt(x: Float, y: Float) {
        if (x == tiltX && y == tiltY) return
        tiltX = x
        tiltY = y
        apply()
    }

    fun setRise(y: Float) {
        if (y == riseY) return
        riseY = y
        apply()
    }

    fun setBurnIn(x: Float, y: Float) {
        if (x == burnInX && y == burnInY) return
        burnInX = x
        burnInY = y
        apply()
    }

    fun setUserClockHidden(hidden: Boolean) {
        if (hidden == userHidden) return
        userHidden = hidden
        apply()
    }

    fun refresh() {
        apply()
    }

    private fun apply() {
        val root = root ?: return
        val x = tiltX
        val y = tiltY + riseY
        for (i in ids.indices) {
            val view = find(root, i) ?: continue
            if (appliedHidden[i] != userHidden) {
                view.transitionAlpha = if (userHidden) 0f else 1f
                appliedHidden[i] = userHidden
            }
            if (appliedX[i] == x && appliedY[i] == y) continue
            set(view, x, y)
            appliedX[i] = x
            appliedY[i] = y
        }
        val ox = x + burnInX
        val oy = y + burnInY
        if (ox != ownX || oy != ownY) {
            for (view in own) set(view, ox, oy)
            ownX = ox
            ownY = oy
        }
    }

    private fun find(root: ViewGroup, index: Int): View? {
        val cached = views[index]
        if (cached != null && cached.parent === root && cached.id == ids[index]) return cached
        release(index)
        val found = root.findViewById<View>(ids[index]) ?: return null
        views[index] = found
        appliedX[index] = 0f
        appliedY[index] = 0f
        appliedHidden[index] = false
        return found
    }

    private fun release(index: Int) {
        val view = views[index] ?: return
        if (appliedX[index] != 0f || appliedY[index] != 0f) {
            view.animationMatrix = null
        }
        if (appliedHidden[index]) {
            view.transitionAlpha = 1f
        }
        views[index] = null
        appliedX[index] = 0f
        appliedY[index] = 0f
        appliedHidden[index] = false
    }

    private fun set(view: View, x: Float, y: Float) {
        if (x == 0f && y == 0f) {
            view.animationMatrix = null
        } else {
            matrix.setTranslate(x, y)
            view.animationMatrix = matrix
        }
    }
}
