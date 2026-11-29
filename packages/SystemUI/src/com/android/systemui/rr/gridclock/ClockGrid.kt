/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.gridclock

class ClockGrid private constructor(val width: Float, val scale: Float) {
    val left: Float get() = (width - COLUMNS * CELL * scale) / 2f
    val top: Float get() = TOP_SPACE * scale

    companion object {
        const val COLUMNS = 4
        const val REFERENCE_WIDTH = 360f
        const val CELL = 82f
        const val SIDE_MARGIN = 16f
        const val TOP_SPACE = 66f
        const val WIDEST_PORTRAIT_PHONE = 480f

        fun forWidth(width: Float, shortSide: Float = width): ClockGrid =
            ClockGrid(width, minOf(width, shortSide, WIDEST_PORTRAIT_PHONE) / REFERENCE_WIDTH)
    }
}

class GridRect {
    var x = 0f
        private set
    var y = 0f
        private set
    var width = 0f
        private set
    var height = 0f
        private set

    val bottom: Float get() = y + height

    fun set(x: Float, y: Float, width: Float, height: Float): GridRect {
        this.x = x
        this.y = y
        this.width = width
        this.height = height
        return this
    }

    fun set(other: GridRect): GridRect = set(other.x, other.y, other.width, other.height)

    fun lerp(from: GridRect, to: GridRect, fraction: Float): GridRect = set(
        from.x + (to.x - from.x) * fraction,
        from.y + (to.y - from.y) * fraction,
        from.width + (to.width - from.width) * fraction,
        from.height + (to.height - from.height) * fraction,
    )
}
