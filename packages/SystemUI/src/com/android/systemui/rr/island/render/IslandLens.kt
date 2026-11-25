/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.RectF
import android.graphics.Region
import android.view.DisplayCutout
import kotlin.math.min

object IslandLens {
    /** A hole this far into either side of the bar is a corner camera. */
    private const val CORNER = 0.3f
    private const val ROUND_SLACK = 2f

    fun hole(cutout: DisplayCutout?, winX: Int, winY: Int, out: RectF): Boolean {
        val top = cutout?.boundingRectTop
        if (cutout == null || top == null || top.isEmpty) return false
        out.set(top)
        // The bounding rect is coarse; the cutout's own path gives the real hole, as AOSP's
        // decorations use it. The path is in display coordinates, the rect in the window's.
        cutout.cutoutPath?.let { path ->
            val region = Region()
            val clip = Region(top.left + winX, top.top + winY, top.right + winX, top.bottom + winY)
            if (region.setPath(path, clip)) {
                val b = region.bounds
                out.set((b.left - winX).toFloat(), (b.top - winY).toFloat(),
                    (b.right - winX).toFloat(), (b.bottom - winY).toFloat())
            }
        }
        return true
    }

    fun radius(hole: RectF): Float = min(hole.width(), hole.height()) / 2f

    fun stretch(hole: RectF): Float {
        val extra = hole.width() - hole.height()
        return if (extra > ROUND_SLACK) extra / 2f else 0f
    }

    fun mode(x: Float, width: Float): Int = when {
        x < width * CORNER -> IslandScene.MODE_LEFT
        x > width * (1f - CORNER) -> IslandScene.MODE_RIGHT
        else -> IslandScene.MODE_CENTER
    }
}
