/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.RectF
import android.graphics.Region
import android.provider.Settings
import android.view.DisplayCutout
import com.android.internal.policy.SystemBarUtils
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

object IslandLens {
    /** A hole this far into either side of the bar is a corner camera. */
    private const val CORNER = 0.3f
    private const val ROUND_SLACK = 2f
    /** Matches the Remixer thickness slider: 50 to 140 percent. */
    private const val THICKNESS_MIN = 0.6f
    private const val THICKNESS_MAX = 1.4f
    private const val MIN_HEIGHT_RATIO = 0.6f
    private const val KEEP = 3f
    private const val BARE = 9f
    private const val SYSTEMUI = "com.android.systemui"
    const val NONE = 0
    const val HOLE = 1
    const val GUESS = 2
    const val OFFSET_MIN = -6
    const val OFFSET_MAX = 6

    fun hole(cutout: DisplayCutout?, winX: Int, winY: Int, out: RectF): Int {
        val top = cutout?.boundingRectTop
        if (cutout == null || top == null || top.isEmpty) return NONE
        out.set(top)
        // The bounding rect is coarse; the cutout's own path gives the real hole, as AOSP's
        // decorations use it. The path is in display coordinates, the rect in the window's.
        cutout.cutoutPath?.let { path ->
            val region = Region()
            val w = top.width()
            val h = top.height()
            val clip = Region(top.left - w + winX, top.top - h / 2 + winY, top.right + w + winX,
                top.bottom + h / 2 + winY)
            if (region.setPath(path, clip)) {
                val b = region.bounds
                out.set((b.left - winX).toFloat(), (b.top - winY).toFloat(),
                    (b.right - winX).toFloat(), (b.bottom - winY).toFloat())
            }
        }
        return if (roundTopBox(out, winY)) GUESS else HOLE
    }

    /**
     * Some trees draw a box from the top edge down past the camera (M -34,0 L -34,100 ...)
     * instead of its outline. Read as a tall hole, the pill grows to the box's whole height, so
     * a tall box that starts at the edge becomes a round hole as wide as the box, at its middle.
     * A real punch hole never touches the edge.
     */
    private fun roundTopBox(hole: RectF, winY: Int): Boolean {
        if (hole.top + winY > 1f || hole.height() - hole.width() <= ROUND_SLACK) return false
        val r = hole.width() / 2f
        val cy = hole.centerY()
        hole.set(hole.left, cy - r, hole.right, cy + r)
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
     * The pill that frames [hole]. A missing hole uses [fallbackR] (0 in the status bar, a
     * stand-in circle in the preview). [thicknessScale] controls vertical height independently of
     * pill length so devices with oversized cutouts can slim the pill down. The camera ring is
     * sized on its own in [IslandRenderer.ringRadius].
     */
    @JvmOverloads
    fun fit(
        hole: RectF?,
        pillScale: Float,
        designHeight: Float,
        pad: Float,
        fallbackR: Float = 0f,
        thicknessScale: Float = 1f,
        edge: Float = 0f,
    ): Fitted {
        val ts = thicknessScale.coerceIn(THICKNESS_MIN, THICKNESS_MAX)
        val has = hole != null && hole.width() > 0f && hole.height() > 0f
        val r = if (has) radius(hole!!) else fallbackR
        val dx = if (has) stretch(hole!!) else 0f
        val dy = if (has) rise(hole!!) else 0f
        val padScale = ((ts - THICKNESS_MIN) / (1f - THICKNESS_MIN)).coerceIn(0f, 1f)
        val ringExtra = if (r > 0f) pad * padScale else 0f
        val holeCover = if (r > 0f) 2f * (r + dy) + ringExtra else 0f
        val base = if (r > 0f) max(designHeight, holeCover) else designHeight
        val minHeight = designHeight * MIN_HEIGHT_RATIO
        val floor = if (has && edge > 0f) min(designHeight, 2f * (r + dy + edge)) else 0f
        return Fitted(r, dx, dy, maxOf(minHeight, base * ts, floor))
    }

    /** [lensR] is the round radius, [lensDx] and [lensDy] the flat extra of a wide or tall hole. */
    data class Fitted(val lensR: Float, val lensDx: Float, val lensDy: Float, val pillHeight: Float)

    fun place(camY: Float, barHeight: Float, offset: Float, pillHeight: Float, lensR: Float, lensDy: Float,
        density: Float): Placed {
        val keep = if (lensR > 0f) lensR + lensDy + KEEP * density else BARE * density
        val cover = if (lensR > 0f) lensR + lensDy + density else BARE * density
        val low = min(OFFSET_MIN * density, keep - camY)
        val high = max(OFFSET_MAX * density, barHeight - keep - camY)
        val lensY = (camY + offset.coerceIn(low, high)).coerceIn(0f, barHeight)
        val room = min(lensY, barHeight - lensY)
        val half = min(pillHeight / 2f, max(room, cover))
        val pillY = when {
            half <= room -> lensY
            2f * half >= barHeight -> barHeight / 2f
            else -> lensY.coerceIn(half, barHeight - half)
        }
        return Placed(lensY, pillY, 2f * half, low, high)
    }

    data class Placed(val lensY: Float, val pillY: Float, val pillHeight: Float, val low: Float, val high: Float)

    @JvmStatic
    fun offsetRange(context: Context): IntArray {
        val res = context.resources
        val density = res.displayMetrics.density
        val cutout = context.display?.cutout
        val bar = SystemBarUtils.getStatusBarHeight(res, cutout).toFloat()
        val hole = RectF()
        val has = hole(cutout, 0, 0, hole) != NONE
        val p = place(if (has) hole.centerY() else (bar + contentTop(context)) / 2f, bar, 0f, 0f,
            if (has) radius(hole) else 0f, if (has) rise(hole) else 0f, density)
        return intArrayOf(max(OFFSET_MIN, ceil(p.low / density).toInt()),
            min(OFFSET_MAX, floor(p.high / density).toInt()))
    }

    @JvmStatic
    fun contentTop(context: Context): Float {
        val extra = Settings.System.getInt(context.contentResolver,
            Settings.System.STATUSBAR_EXTRA_PADDING_TOP, 0)
        val sysui = try {
            context.packageManager.getResourcesForApplication(SYSTEMUI)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
        val id = sysui?.getIdentifier("status_bar_padding_top", "dimen", SYSTEMUI) ?: 0
        val pad = if (sysui != null && id != 0) sysui.getDimensionPixelSize(id) else 0
        return pad + extra * context.resources.displayMetrics.density
    }

    fun mode(x: Float, width: Float): Int = when {
        x < width * CORNER -> IslandScene.MODE_LEFT
        x > width * (1f - CORNER) -> IslandScene.MODE_RIGHT
        else -> IslandScene.MODE_CENTER
    }
}
