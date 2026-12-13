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
import com.android.systemui.rr.depth.render.DepthClockAdjust
import com.android.systemui.shared.R as sharedR

class DepthClockPlane {

    /** What a view was last given, so a frame that changes nothing sets nothing. */
    private class Placed {
        var matrix = false
        var scale = 1f
        var pivotX = 0f
        var pivotY = 0f
        var x = 0f
        var y = 0f
        var hidden = false

        fun reset() {
            matrix = false
            scale = 1f
            pivotX = 0f
            pivotY = 0f
            x = 0f
            y = 0f
            hidden = false
        }
    }

    private val ids =
        intArrayOf(
            R.id.clock_ls,
            ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL,
            ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE,
            sharedR.id.date_smartspace_view_large,
        )
    private val views = arrayOfNulls<View>(ids.size)
    private val placed = Array(ids.size) { Placed() }
    private val matrix = Matrix()
    private val offset = FloatArray(2)
    private var root: ViewGroup? = null
    private var own: Array<out View> = emptyArray()
    private var ownPlaced: Array<Placed> = emptyArray()

    private var tiltX = 0f
    private var tiltY = 0f
    private var riseY = 0f
    private var burnInX = 0f
    private var burnInY = 0f
    private var userHidden = false
    private var size = DepthClockAdjust.DEFAULT_SIZE
    private var adjustX = 0
    private var adjustY = 0

    // The size is about a point on screen, so a clock that moves needs its matrix again.
    private val relayout =
        View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight,
            oldBottom ->
            if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
                apply()
            }
        }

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
        ownPlaced = Array(views.size) { Placed() }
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

    /** The user's size and place for the clock; see [DepthClockAdjust]. */
    fun setAdjust(size: Int, x: Int, y: Int) {
        if (size == this.size && x == adjustX && y == adjustY) return
        this.size = size
        adjustX = x
        adjustY = y
        apply()
    }

    fun refresh() {
        apply()
    }

    private fun apply() {
        val root = root ?: return
        val width = root.width.toFloat()
        val scale = size / 100f
        val x = adjustX * width / 1000f + tiltX
        val y = adjustY * width / 1000f + tiltY + riseY
        for (i in ids.indices) {
            val view = find(root, i) ?: continue
            val state = placed[i]
            if (state.hidden != userHidden) {
                view.transitionAlpha = if (userHidden) 0f else 1f
                state.hidden = userHidden
            }
            place(view, state, root, width, scale, x, y)
        }
        for (i in own.indices) {
            place(own[i], ownPlaced[i], root, width, scale, x + burnInX, y + burnInY)
        }
    }

    private fun place(
        view: View,
        state: Placed,
        root: ViewGroup,
        width: Float,
        scale: Float,
        x: Float,
        y: Float,
    ) {
        var pivotX = 0f
        var pivotY = 0f
        if (scale != 1f) {
            // The top centre of the screen, in the view's own space.
            offsetIn(view, root)
            pivotX = width / 2f - offset[0]
            pivotY = -offset[1]
        }
        val identity = scale == 1f && x == 0f && y == 0f
        if (identity && !state.matrix) return
        if (state.matrix && state.scale == scale && state.pivotX == pivotX &&
                state.pivotY == pivotY && state.x == x && state.y == y) {
            return
        }
        if (identity) {
            view.animationMatrix = null
        } else {
            matrix.setScale(scale, scale, pivotX, pivotY)
            matrix.postTranslate(x, y)
            view.animationMatrix = matrix
        }
        state.matrix = !identity
        state.scale = scale
        state.pivotX = pivotX
        state.pivotY = pivotY
        state.x = x
        state.y = y
    }

    /** Where [view]'s own space starts in [root]'s. */
    private fun offsetIn(view: View, root: ViewGroup) {
        var x = 0f
        var y = 0f
        var current = view
        while (current !== root) {
            x += current.left
            y += current.top
            val parent = current.parent as? View ?: break
            x -= parent.scrollX
            y -= parent.scrollY
            current = parent
        }
        offset[0] = x
        offset[1] = y
    }

    private fun find(root: ViewGroup, index: Int): View? {
        val cached = views[index]
        if (cached != null && cached.parent === root && cached.id == ids[index]) return cached
        release(index)
        val found = root.findViewById<View>(ids[index]) ?: return null
        views[index] = found
        placed[index].reset()
        found.addOnLayoutChangeListener(relayout)
        return found
    }

    private fun release(index: Int) {
        val view = views[index] ?: return
        val state = placed[index]
        view.removeOnLayoutChangeListener(relayout)
        if (state.matrix) {
            view.animationMatrix = null
        }
        if (state.hidden) {
            view.transitionAlpha = 1f
        }
        views[index] = null
        state.reset()
    }
}
