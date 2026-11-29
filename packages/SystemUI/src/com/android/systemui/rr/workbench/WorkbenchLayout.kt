/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench

enum class WorkbenchSide {
    LEFT,
    TOP,
}

class WorkbenchWindow(
    val kind: Kind,
    val slot: Int,
    val quad: WorkbenchQuad,
    val flat: WorkbenchRect,
    val radius: Float,
    val scaleX: Float,
    val scaleY: Float,
    val z: Int,
) {
    val bounds: WorkbenchRect get() = quad.bounds
    val radiusX: Float get() = radius * scaleX
    val radiusY: Float get() = radius * scaleY

    enum class Kind {
        MAIN,
        SMALL,
        ADD,
    }

    companion object {
        const val STRIP_Z = 0
        const val FOCUSED_Z = 1
        const val MAIN_Z = 2
    }
}

class WorkbenchLayout private constructor(
    val side: WorkbenchSide,
    val landscape: Boolean,
    val mainSmall: Boolean,
    val mainArea: WorkbenchRect,
    val resize: WorkbenchRect?,
    val windows: List<WorkbenchWindow>,
) {
    val main: WorkbenchWindow get() = windows[0]
    val strip: List<WorkbenchWindow> get() = windows.subList(1, windows.size)

    companion object {
        const val MIN_APPS = 2
        const val MAX_APPS = 5
        const val NO_FOCUS = -1

        fun of(
            width: Float,
            height: Float,
            insets: WorkbenchInsets,
            apps: Int,
            side: WorkbenchSide,
            focused: Int = NO_FOCUS,
            taskWidth: Float = width,
            taskHeight: Float = height,
        ): WorkbenchLayout {
            require(apps in MIN_APPS..MAX_APPS)
            require(focused == NO_FOCUS || focused in 1 until apps)
            val landscape = width > height
            val column = side == WorkbenchSide.LEFT
            val mainSmall = focused != NO_FOCUS && WorkbenchFocus.shrinksMain(side, landscape)
            val itemWidth: Float
            val itemHeight: Float
            val start: Float
            val perspective: Float
            val area: WorkbenchRect
            val frame: WorkbenchRect
            var resize: WorkbenchRect? = null
            if (!landscape && column) {
                val left = maxOf(VERTICAL_LEFT_MARGIN_PORT_PHONE, insets.left)
                itemWidth = VERTICAL_ITEM_WIDTH_BASIS_PORT_PHONE
                itemHeight = height / VERTICAL_ITEM_HEIGHT_FACTORS_PORT_PHONE
                start = left
                perspective = if (mainSmall) {
                    VERTICAL_PERSPECTIVE_WIDTH_PORT_PHONE_EXPANDED
                } else {
                    VERTICAL_PERSPECTIVE_WIDTH_PORT_PHONE
                }
                area = WorkbenchRect(
                    left + itemWidth + VERTICAL_ITEM_TO_MAIN_LENGTH_PORT_PHONE,
                    maxOf(VERTICAL_MAIN_MARGIN_PORT, insets.top),
                    width - maxOf(VERTICAL_RIGHT_MARGIN_PORT_PHONE, insets.right),
                    height - maxOf(VERTICAL_MAIN_MARGIN_PORT, insets.bottom),
                )
                val fitted = fit(area, taskWidth, taskHeight)
                val enlarge = if (mainSmall) 1f else VERTICAL_MAIN_ENLARGE_FACTOR_PORT_PHONE
                frame = WorkbenchRect(
                    fitted.right - fitted.width * enlarge,
                    fitted.centerY - fitted.height * enlarge / 2f,
                    fitted.right,
                    fitted.centerY + fitted.height * enlarge / 2f,
                )
            } else if (!landscape) {
                val top = maxOf(HORIZONTAL_TOP_MARGIN_PORT_PHONE, insets.top)
                val bottom = maxOf(HORIZONTAL_BOTTOM_MARGIN_PORT_PHONE, insets.bottom)
                itemWidth = HORIZONTAL_ITEM_WIDTH_BASIS_PORT_PHONE
                itemHeight = (height - top - bottom - HORIZONTAL_ITEM_TO_MAIN_LENGTH_PORT_PHONE) /
                    HORIZONTAL_ITEM_HEIGHT_FACTORS_PORT_PHONE
                start = top
                perspective = HORIZONTAL_PERSPECTIVE_HEIGHT_PORT_PHONE
                area = WorkbenchRect(
                    maxOf(HORIZONTAL_LEFT_MARGIN_PORT_PHONE, insets.left),
                    top + itemHeight + HORIZONTAL_ITEM_TO_MAIN_LENGTH_PORT_PHONE,
                    width - maxOf(HORIZONTAL_RIGHT_MARGIN_PORT_PHONE, insets.right),
                    height - bottom,
                )
                frame = fit(area, taskWidth, taskHeight)
                val columnMain = width - maxOf(VERTICAL_LEFT_MARGIN_PORT_PHONE, insets.left) -
                    VERTICAL_ITEM_WIDTH_BASIS_PORT_PHONE - VERTICAL_ITEM_TO_MAIN_LENGTH_PORT_PHONE -
                    maxOf(VERTICAL_RIGHT_MARGIN_PORT_PHONE, insets.right)
                val scale = columnMain * VERTICAL_MAIN_ENLARGE_FACTOR_PORT_PHONE / width
                resize = WorkbenchRect(0f, 0f, area.width / scale, area.height / scale)
            } else if (column) {
                val wide = VERTICAL_LEFT_MARGIN_LAND_PHONE
                val narrow = VERTICAL_RIGHT_MARGIN_LAND_PHONE
                val wideRight = insets.right > insets.left
                val left = maxOf(if (wideRight) narrow else wide, insets.left)
                val right = maxOf(if (wideRight) wide else narrow, insets.right)
                itemWidth = (width - left - VERTICAL_ITEM_TO_MAIN_LENGTH_LAND_PHONE - right) /
                    VERTICAL_ITEM_WIDTH_FACTORS_LAND_PHONE
                itemHeight = VERTICAL_ITEM_HEIGHT_BASIS_LAND_PHONE
                start = left
                perspective = VERTICAL_PERSPECTIVE_WIDTH_LAND_PHONE
                area = WorkbenchRect(
                    left + itemWidth + VERTICAL_ITEM_TO_MAIN_LENGTH_LAND_PHONE,
                    maxOf(VERTICAL_TOP_MARGIN_LAND_PHONE, insets.top),
                    width - right,
                    height - maxOf(VERTICAL_BOTTOM_MARGIN_LAND_PHONE, insets.bottom),
                )
                val fitted = fit(area, taskWidth, taskHeight)
                frame = fitted.copy(left = area.left, right = area.left + fitted.width)
            } else {
                val top = maxOf(HORIZONTAL_TOP_MARGIN_LAND_PHONE, insets.top)
                itemWidth = width / HORIZONTAL_ITEM_WIDTH_FACTORS_LAND_PHONE
                itemHeight = HORIZONTAL_ITEM_HEIGHT_BASIS_LAND_PHONE
                start = top
                perspective = if (mainSmall) {
                    HORIZONTAL_PERSPECTIVE_HEIGHT_LAND_PHONE_EXPANDED
                } else {
                    HORIZONTAL_PERSPECTIVE_HEIGHT_LAND_PHONE
                }
                area = WorkbenchRect(
                    maxOf(HORIZONTAL_MAIN_MARGIN_LAND, insets.left),
                    top + itemHeight + HORIZONTAL_ITEM_TO_MAIN_LENGTH_LAND_PHONE,
                    width - maxOf(HORIZONTAL_MAIN_MARGIN_LAND, insets.right),
                    height - maxOf(HORIZONTAL_BOTTOM_MARGIN_LAND_PHONE, insets.bottom),
                )
                val fitted = fit(area, taskWidth, taskHeight)
                val enlarge = if (mainSmall) 1f else HORIZONTAL_MAIN_ENLARGE_FACTOR_LAND_PHONE
                frame = WorkbenchRect(
                    fitted.centerX - fitted.width * enlarge / 2f,
                    fitted.bottom - fitted.height * enlarge,
                    fitted.centerX + fitted.width * enlarge / 2f,
                    fitted.bottom,
                )
            }
            val windows = ArrayList<WorkbenchWindow>(MAX_APPS)
            val mainScale = frame.width / taskWidth
            windows.add(
                WorkbenchWindow(
                    WorkbenchWindow.Kind.MAIN, 0, WorkbenchQuad.of(frame), frame,
                    CORNER_RADIUS_MAIN_TASK, mainScale, mainScale, WorkbenchWindow.MAIN_Z,
                )
            )
            val small = apps - 1
            val slots = if (small < MAX_APPS - 1) small + 1 else small
            val span = if (column) height else width
            val length = if (column) itemHeight else itemWidth
            val depth = if (column) itemWidth else itemHeight
            val ratio = (perspective - depth) / perspective
            var along = (span - slots * length - (slots - 1) * NORMAL_ITEM_OFFSET_PHONE) / 2f
            for (slot in 1..slots) {
                val inner = along + (span / 2f - along) * (1f - ratio)
                val flat: WorkbenchRect
                val quad: WorkbenchQuad
                if (column) {
                    flat = WorkbenchRect(start, along, start + itemWidth, along + itemHeight)
                    quad = WorkbenchQuad(
                        WorkbenchPoint(flat.left, flat.top),
                        WorkbenchPoint(flat.right, inner),
                        WorkbenchPoint(flat.right, inner + itemHeight * ratio),
                        WorkbenchPoint(flat.left, flat.bottom),
                    )
                } else {
                    flat = WorkbenchRect(along, start, along + itemWidth, start + itemHeight)
                    quad = WorkbenchQuad(
                        WorkbenchPoint(flat.left, flat.top),
                        WorkbenchPoint(flat.right, flat.top),
                        WorkbenchPoint(inner + itemWidth * ratio, flat.bottom),
                        WorkbenchPoint(inner, flat.bottom),
                    )
                }
                val z = if (slot == focused) WorkbenchWindow.FOCUSED_Z else WorkbenchWindow.STRIP_Z
                windows.add(
                    if (slot <= small) {
                        WorkbenchWindow(
                            WorkbenchWindow.Kind.SMALL, slot, quad, flat, CORNER_RADIUS_CHILD_TASK,
                            itemWidth / width, itemHeight / height, z,
                        )
                    } else {
                        WorkbenchWindow(
                            WorkbenchWindow.Kind.ADD, slot, quad, flat,
                            CHILD_TASK_ITEM_RADIUS_SIZE_PHONE, 1f, 1f, z,
                        )
                    }
                )
                along += length + NORMAL_ITEM_OFFSET_PHONE
            }
            return WorkbenchLayout(side, landscape, mainSmall, area, resize, windows)
        }

        private fun fit(area: WorkbenchRect, width: Float, height: Float): WorkbenchRect {
            val scale = if (area.width / area.height >= width / height) {
                area.height / height
            } else {
                area.width / width
            }
            val halfWidth = width * scale / 2f
            val halfHeight = height * scale / 2f
            return WorkbenchRect(
                area.centerX - halfWidth, area.centerY - halfHeight,
                area.centerX + halfWidth, area.centerY + halfHeight,
            )
        }
    }
}

private const val NORMAL_ITEM_OFFSET_PHONE = 13f
private const val CORNER_RADIUS_MAIN_TASK = 18f
private const val CORNER_RADIUS_CHILD_TASK = 45f
private const val CHILD_TASK_ITEM_RADIUS_SIZE_PHONE = 8f

private const val VERTICAL_LEFT_MARGIN_PORT_PHONE = 12f
private const val VERTICAL_RIGHT_MARGIN_PORT_PHONE = 12f
private const val VERTICAL_MAIN_MARGIN_PORT = 50f
private const val VERTICAL_ITEM_WIDTH_BASIS_PORT_PHONE = 56f
private const val VERTICAL_ITEM_TO_MAIN_LENGTH_PORT_PHONE = 12f
private const val VERTICAL_ITEM_HEIGHT_FACTORS_PORT_PHONE = 5.4f
private const val VERTICAL_MAIN_ENLARGE_FACTOR_PORT_PHONE = 1.1f
private const val VERTICAL_PERSPECTIVE_WIDTH_PORT_PHONE = 470f
private const val VERTICAL_PERSPECTIVE_WIDTH_PORT_PHONE_EXPANDED = 730f

private const val VERTICAL_LEFT_MARGIN_LAND_PHONE = 50f
private const val VERTICAL_RIGHT_MARGIN_LAND_PHONE = 42f
private const val VERTICAL_TOP_MARGIN_LAND_PHONE = 18f
private const val VERTICAL_BOTTOM_MARGIN_LAND_PHONE = 18f
private const val VERTICAL_ITEM_HEIGHT_BASIS_LAND_PHONE = 74f
private const val VERTICAL_ITEM_TO_MAIN_LENGTH_LAND_PHONE = 12f
private const val VERTICAL_ITEM_WIDTH_FACTORS_LAND_PHONE = 6.5f
private const val VERTICAL_PERSPECTIVE_WIDTH_LAND_PHONE = 2950f

private const val HORIZONTAL_LEFT_MARGIN_PORT_PHONE = 12f
private const val HORIZONTAL_RIGHT_MARGIN_PORT_PHONE = 12f
private const val HORIZONTAL_TOP_MARGIN_PORT_PHONE = 50f
private const val HORIZONTAL_BOTTOM_MARGIN_PORT_PHONE = 42f
private const val HORIZONTAL_ITEM_WIDTH_BASIS_PORT_PHONE = 74f
private const val HORIZONTAL_ITEM_TO_MAIN_LENGTH_PORT_PHONE = 12f
private const val HORIZONTAL_ITEM_HEIGHT_FACTORS_PORT_PHONE = 6.5f
private const val HORIZONTAL_PERSPECTIVE_HEIGHT_PORT_PHONE = 2950f

private const val HORIZONTAL_MAIN_MARGIN_LAND = 50f
private const val HORIZONTAL_TOP_MARGIN_LAND_PHONE = 12f
private const val HORIZONTAL_BOTTOM_MARGIN_LAND_PHONE = 18f
private const val HORIZONTAL_ITEM_HEIGHT_BASIS_LAND_PHONE = 56f
private const val HORIZONTAL_ITEM_TO_MAIN_LENGTH_LAND_PHONE = 12f
private const val HORIZONTAL_ITEM_WIDTH_FACTORS_LAND_PHONE = 5.32f
private const val HORIZONTAL_MAIN_ENLARGE_FACTOR_LAND_PHONE = 1.1f
private const val HORIZONTAL_PERSPECTIVE_HEIGHT_LAND_PHONE = 470f
private const val HORIZONTAL_PERSPECTIVE_HEIGHT_LAND_PHONE_EXPANDED = 730f
