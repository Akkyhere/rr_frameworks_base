/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.RectF
import android.graphics.Region
import android.view.DisplayCutout
import kotlin.math.max
import kotlin.math.min

object IslandLens {
    /** A hole this far into either side of the bar is a corner camera. */
    private const val CORNER = 0.3f
    private const val ROUND_SLACK = 2f
    /** Matches the Remixer sliders: 70 to 140 percent. */
    private const val SCALE_MIN = 0.7f
    private const val SCALE_MAX = 1.4f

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

    /** How far a tall hole rises past its round radius. 0 when the hole is round or wider. */
    fun rise(hole: RectF): Float {
        val extra = hole.height() - hole.width()
        return if (extra > ROUND_SLACK) extra / 2f else 0f
    }

    /**
     * The lens and the pill that cover [hole]. A missing hole uses [fallbackR] (0 in the status
     * bar, a stand-in circle in the preview). [lensScale] and [pillScale] are 1 for the real
     * cutout; the pill never shrinks inside the hole, so a round, wide, tall, or corner camera
     * stays covered. The circle itself may grow past the hole.
     */
    fun fit(
        hole: RectF?,
        lensScale: Float,
        pillScale: Float,
        designHeight: Float,
        pad: Float,
        fallbackR: Float = 0f,
    ): Fitted {
        val ls = lensScale.coerceIn(SCALE_MIN, SCALE_MAX)
        val ps = pillScale.coerceIn(SCALE_MIN, SCALE_MAX)
        val has = hole != null && hole.width() > 0f && hole.height() > 0f
        val r = if (has) radius(hole!!) else fallbackR
        val dx = if (has) stretch(hole!!) else 0f
        val dy = if (has) rise(hole!!) else 0f
        val ringExtra = if (r > 0f) pad else 0f
        val physicalH = 2f * (r + dy)
        // The round slider grows the circle, including a tall hole's flat middle.
        // Below 1 the circle stays on the camera.
        val grownH = 2f * (r * ls + dy) + ringExtra
        val cover = max(physicalH + ringExtra, grownH)
        val base = if (r > 0f) max(designHeight, physicalH + ringExtra) else designHeight
        return Fitted(r, dx, dy, max(cover, base * ps))
    }

    /** [lensR] is the round radius, [lensDx] and [lensDy] the flat extra of a wide or tall hole. */
    data class Fitted(val lensR: Float, val lensDx: Float, val lensDy: Float, val pillHeight: Float)

    fun mode(x: Float, width: Float): Int = when {
        x < width * CORNER -> IslandScene.MODE_LEFT
        x > width * (1f - CORNER) -> IslandScene.MODE_RIGHT
        else -> IslandScene.MODE_CENTER
    }
}
