/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth.render

import android.content.Context
import android.graphics.Canvas
import android.text.format.DateFormat
import android.util.AttributeSet
import android.util.TypedValue
import android.widget.TextClock
import java.util.Calendar
import java.util.Locale

class DepthClockView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    TextClock(context, attrs) {

    private var ready = false
    private var patternLocale: Locale? = null
    private var weekdayPattern = ""
    private var monthDayPattern = ""
    private var fullPattern = ""

    val face = DepthClockFace()

    init {
        format12Hour = FORMAT_12
        format24Hour = FORMAT_24
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 1f)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        ready = true
        refresh()
    }

    fun setFraming(framing: Int) {
        if (face.framing == framing) return
        face.framing = framing
        invalidate()
    }

    fun setParts(parts: Int) {
        if (face.parts == parts) return
        face.parts = parts
        invalidate()
    }

    fun setAccent(color: Int) {
        if (face.accent == color) return
        face.accent = color
        invalidate()
    }

    fun setColor(color: Int) {
        if (face.color == color) return
        face.color = color
        invalidate()
    }

    fun setTopInset(px: Float) {
        if (face.topInset == px) return
        face.topInset = px
        invalidate()
    }

    fun setDozeAmount(amount: Float) {
        val value = amount.coerceIn(0f, 1f)
        if (face.dozeAmount == value) return
        face.dozeAmount = value
        invalidate()
    }

    fun drawFace(canvas: Canvas, width: Float, height: Float) {
        face.draw(canvas, width, height)
    }

    override fun onTextChanged(
        text: CharSequence?,
        start: Int,
        lengthBefore: Int,
        lengthAfter: Int,
    ) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (ready) refresh()
    }

    override fun onDraw(canvas: Canvas) {
        face.draw(canvas, width.toFloat(), height.toFloat())
    }

    private fun refresh() {
        val time = text?.toString().orEmpty()
        val colon = time.indexOf(':')
        if (colon > 0) {
            face.setTime(time.substring(0, colon).trim(), time.substring(colon + 1).trim())
        }
        val locale = Locale.getDefault()
        if (locale != patternLocale) {
            patternLocale = locale
            weekdayPattern = DateFormat.getBestDateTimePattern(locale, "EEEE")
            monthDayPattern = DateFormat.getBestDateTimePattern(locale, "MMMMd")
            fullPattern = DateFormat.getBestDateTimePattern(locale, "EEEEMMMMd")
        }
        val calendar = Calendar.getInstance()
        face.setDate(
            DateFormat.format(weekdayPattern, calendar).toString(),
            DateFormat.format(monthDayPattern, calendar).toString(),
            DateFormat.format(fullPattern, calendar).toString(),
        )
        invalidate()
    }

    private companion object {
        const val FORMAT_12 = "hh:mm"
        const val FORMAT_24 = "HH:mm"
    }
}
