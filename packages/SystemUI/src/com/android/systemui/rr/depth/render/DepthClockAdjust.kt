/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth.render

import android.graphics.Matrix

/**
 * Where the user put the lock screen clock over a depth wallpaper. The size scales the clock
 * about the top centre of the screen, then x and y move it. Both are in thousandths of the
 * screen's width, so the lock screen and Remixer's small stage agree.
 */
object DepthClockAdjust {
    const val MIN_SIZE = 60
    const val MAX_SIZE = 160
    const val DEFAULT_SIZE = 100
    const val MAX_X = 450
    const val MIN_Y = -250
    const val MAX_Y = 950

    @JvmStatic fun clampSize(size: Int): Int = size.coerceIn(MIN_SIZE, MAX_SIZE)

    @JvmStatic fun clampX(x: Int): Int = x.coerceIn(-MAX_X, MAX_X)

    @JvmStatic fun clampY(y: Int): Int = y.coerceIn(MIN_Y, MAX_Y)

    @JvmStatic
    fun isIdentity(size: Int, x: Int, y: Int): Boolean = size == DEFAULT_SIZE && x == 0 && y == 0

    /** The adjustment on a frame [width] wide, in the frame's coordinates. */
    @JvmStatic
    fun matrix(size: Int, x: Int, y: Int, width: Float, out: Matrix): Matrix {
        val scale = size / 100f
        out.setScale(scale, scale, width / 2f, 0f)
        out.postTranslate(x * width / 1000f, y * width / 1000f)
        return out
    }
}
