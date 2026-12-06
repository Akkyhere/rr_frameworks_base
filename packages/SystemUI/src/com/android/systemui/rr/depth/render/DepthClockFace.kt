/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.SparseArray
import kotlin.math.roundToInt

class DepthClockFace {

    var framing = FRAMING_STACKED
        set(value) {
            field = value.coerceIn(FRAMING_BEHIND, FRAMING_IN_FRONT)
        }

    var parts = PART_ALL
    var accent = DEFAULT_ACCENT
    var color = DEFAULT_COLOR
    var topInset = 0f

    var dozeAmount = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    private var hours = "00"
    private var minutes = "00"
    private var weekday = ""
    private var monthDay = ""
    private var fullDate = ""

    private val digits = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val date = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG)
    private val digitBounds = Rect()
    private val frameRect = RectF()
    private val typefaces = SparseArray<Typeface>()

    init {
        digits.fontFeatureSettings = "tnum"
        frame.style = Paint.Style.STROKE
    }

    fun setTime(hours: String, minutes: String) {
        this.hours = hours
        this.minutes = minutes
    }

    fun setDate(weekday: String, monthDay: String, fullDate: String) {
        this.weekday = weekday
        this.monthDay = monthDay
        this.fullDate = fullDate
    }

    fun draw(canvas: Canvas, width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        val u = width / DESIGN_WIDTH
        when (framing) {
            FRAMING_STACKED -> drawStacked(canvas, u)
            else -> drawInline(canvas, width, height, u)
        }
    }

    private fun drawStacked(canvas: Canvas, u: Float) {
        val size = STACKED_SIZE * u
        val digitHeight = prepareDigits(size, STACKED_WEIGHT)
        val x = STACKED_X * u
        val capTop = topInset + STACKED_CAP * u
        val hoursBaseline = capTop + digitHeight
        if (parts and PART_TIME != 0) {
            digits.textAlign = Paint.Align.LEFT
            digits.color = color
            canvas.drawText(hours, x, hoursBaseline, digits)
            canvas.drawText(minutes, x, hoursBaseline + STACKED_ROW * u + digitHeight, digits)
        }
        if (parts and PART_DATE != 0) {
            val dateSize = DATE_SIZE * u
            val dateX = x + digits.measureText(hours) + STACKED_DATE_GAP * u
            val first = capTop + STACKED_DATE_TOP * u + dateSize
            date.textAlign = Paint.Align.LEFT
            prepareDate(dateSize, DATE_BOLD_WEIGHT)
            canvas.drawText(weekday, dateX, first, date)
            prepareDate(dateSize, DATE_WEIGHT)
            canvas.drawText(monthDay, dateX, first + dateSize * DATE_LINE, date)
        }
    }

    private fun drawInline(canvas: Canvas, width: Float, height: Float, u: Float) {
        val framed = framing == FRAMING_FRAMED
        val size =
            when (framing) {
                FRAMING_BEHIND -> BEHIND_SIZE
                else -> INLINE_SIZE
            } * u
        val weight =
            when (framing) {
                FRAMING_BEHIND -> BEHIND_WEIGHT
                FRAMING_FRAMED -> FRAMED_WEIGHT
                else -> IN_FRONT_WEIGHT
            }
        val cx = width / 2f
        val capTop = topInset + (if (framing == FRAMING_BEHIND) BEHIND_CAP else INLINE_CAP) * u
        if (parts and PART_TIME != 0) {
            val digitHeight = prepareDigits(size, weight)
            val gap = size * COLON_GAP
            val baseline = capTop + digitHeight
            digits.color = color
            digits.textAlign = Paint.Align.RIGHT
            canvas.drawText(hours, cx - gap, baseline, digits)
            digits.textAlign = Paint.Align.LEFT
            canvas.drawText(minutes, cx + gap, baseline, digits)
            digits.textAlign = Paint.Align.CENTER
            digits.color = accent
            canvas.drawText(":", cx, baseline - size * COLON_LIFT, digits)
        }
        if (parts and PART_DATE != 0) {
            val dateSize = DATE_SIZE * u
            val top = topInset + (if (framing == FRAMING_BEHIND) BEHIND_DATE else INLINE_DATE) * u
            prepareDate(dateSize, DATE_WEIGHT)
            date.textAlign = Paint.Align.CENTER
            canvas.drawText(fullDate, cx, top + dateSize, date)
        }
        if (framed && parts and PART_FRAME != 0) {
            frameRect.set(
                FRAME_SIDE * u,
                topInset + FRAME_TOP * u,
                width - FRAME_SIDE * u,
                height - FRAME_BOTTOM * u,
            )
            if (frameRect.height() > FRAME_RADIUS * u * 2f) {
                frame.color = accent
                frame.alpha = (Color.alpha(accent) * (1f - dozeAmount * FRAME_DOZE_DIM)).roundToInt()
                frame.strokeWidth = FRAME_STROKE * u
                canvas.drawRoundRect(frameRect, FRAME_RADIUS * u, FRAME_RADIUS * u, frame)
            }
        }
    }

    private fun prepareDigits(size: Float, baseWeight: Int): Float {
        val weight = baseWeight + ((DOZE_WEIGHT - baseWeight) * dozeAmount / WEIGHT_STEP).roundToInt() *
            WEIGHT_STEP
        digits.typeface = typeface(weight)
        digits.textSize = size
        digits.getTextBounds("0", 0, 1, digitBounds)
        return digitBounds.height().toFloat()
    }

    private fun prepareDate(size: Float, weight: Int) {
        date.typeface = typeface(weight)
        date.textSize = size
        date.color = color
        date.alpha = (Color.alpha(color) * DATE_ALPHA).roundToInt()
    }

    private fun typeface(weight: Int): Typeface {
        val clamped = weight.coerceIn(1, 1000)
        return typefaces.get(clamped)
            ?: Typeface.create(Typeface.DEFAULT, clamped, false).also { typefaces.put(clamped, it) }
    }

    companion object {
        const val FRAMING_BEHIND = 0
        const val FRAMING_STACKED = 1
        const val FRAMING_FRAMED = 2
        const val FRAMING_IN_FRONT = 3

        const val PART_TIME = 1
        const val PART_FRAME = 2
        const val PART_DATE = 4
        const val PART_ALL = PART_TIME or PART_FRAME or PART_DATE

        const val DEFAULT_ACCENT = 0xFFFF003F.toInt()
        const val DEFAULT_COLOR = 0xFFFFF8F6.toInt()

        private const val DESIGN_WIDTH = 390f
        private const val DOZE_WEIGHT = 300
        private const val WEIGHT_STEP = 50

        private const val STACKED_SIZE = 152f
        private const val STACKED_WEIGHT = 800
        private const val STACKED_X = 14f
        private const val STACKED_CAP = 16f
        private const val STACKED_ROW = 14f
        private const val STACKED_DATE_GAP = 14f
        private const val STACKED_DATE_TOP = 4f

        private const val BEHIND_SIZE = 128f
        private const val BEHIND_WEIGHT = 700
        private const val BEHIND_CAP = 92f
        private const val BEHIND_DATE = 52f

        private const val INLINE_SIZE = 104f
        private const val FRAMED_WEIGHT = 650
        private const val IN_FRONT_WEIGHT = 600
        private const val INLINE_CAP = 88f
        private const val INLINE_DATE = 50f

        private const val COLON_GAP = 0.14f
        private const val COLON_LIFT = 0.04f

        private const val DATE_SIZE = 15f
        private const val DATE_WEIGHT = 600
        private const val DATE_BOLD_WEIGHT = 750
        private const val DATE_LINE = 1.25f
        private const val DATE_ALPHA = 0.94f

        private const val FRAME_SIDE = 26f
        private const val FRAME_TOP = 208f
        private const val FRAME_BOTTOM = 174f
        private const val FRAME_RADIUS = 38f
        private const val FRAME_STROKE = 2f
        private const val FRAME_DOZE_DIM = 0.6f
    }
}
