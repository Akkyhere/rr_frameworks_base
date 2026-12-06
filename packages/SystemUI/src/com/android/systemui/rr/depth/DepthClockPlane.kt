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
    private val matrix = Matrix()
    private var root: ViewGroup? = null

    private var tiltX = 0f
    private var tiltY = 0f
    private var riseY = 0f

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

    fun refresh() {
        apply()
    }

    private fun apply() {
        val root = root ?: return
        val x = tiltX
        val y = tiltY + riseY
        for (i in ids.indices) {
            val view = find(root, i) ?: continue
            if (appliedX[i] == x && appliedY[i] == y) continue
            set(view, x, y)
            appliedX[i] = x
            appliedY[i] = y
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
        return found
    }

    private fun release(index: Int) {
        val view = views[index] ?: return
        if (appliedX[index] != 0f || appliedY[index] != 0f) {
            view.animationMatrix = null
        }
        views[index] = null
        appliedX[index] = 0f
        appliedY[index] = 0f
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
