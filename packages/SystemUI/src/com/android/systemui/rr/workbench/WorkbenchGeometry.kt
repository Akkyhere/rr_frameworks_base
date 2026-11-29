/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench

data class WorkbenchPoint(val x: Float, val y: Float)

data class WorkbenchRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class WorkbenchQuad(
    val leftTop: WorkbenchPoint,
    val rightTop: WorkbenchPoint,
    val rightBottom: WorkbenchPoint,
    val leftBottom: WorkbenchPoint,
) {
    val bounds = WorkbenchRect(
        minOf(leftTop.x, rightTop.x, rightBottom.x, leftBottom.x),
        minOf(leftTop.y, rightTop.y, rightBottom.y, leftBottom.y),
        maxOf(leftTop.x, rightTop.x, rightBottom.x, leftBottom.x),
        maxOf(leftTop.y, rightTop.y, rightBottom.y, leftBottom.y),
    )

    companion object {
        fun of(rect: WorkbenchRect): WorkbenchQuad = WorkbenchQuad(
            WorkbenchPoint(rect.left, rect.top), WorkbenchPoint(rect.right, rect.top),
            WorkbenchPoint(rect.right, rect.bottom), WorkbenchPoint(rect.left, rect.bottom),
        )
    }
}

data class WorkbenchInsets(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    companion object {
        val NONE = WorkbenchInsets(0f, 0f, 0f, 0f)
    }
}
