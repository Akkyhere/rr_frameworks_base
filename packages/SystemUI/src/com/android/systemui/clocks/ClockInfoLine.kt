/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.clocks

import android.content.Context
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Space
import android.widget.TextView
import com.android.systemui.res.R
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

class ClockInfoLine(context: Context) : TextView(context) {

    private var mode = MODE_OFF
    private var ownText: String? = null
    private var label: String? = null
    private var date: LocalDate? = null
    private val glyphs = Rect()

    init {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextSize(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZE_SP)
        typeface = Typeface.create(Typeface.DEFAULT, TEXT_WEIGHT, false)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER_HORIZONTAL
        visibility = GONE
    }

    fun show(mode: Int, text: String?, label: String?, date: String?) {
        this.mode = mode
        ownText = text?.trim()
        this.label = label?.trim()
        this.date = dateOf(date)
        refresh()
    }

    fun refresh() {
        val line = lineOf(resources, mode, ownText, label, date)
        if (line.isNullOrEmpty()) {
            visibility = GONE
            return
        }
        if (line != text.toString()) text = line
        visibility = VISIBLE
    }

    fun follow(face: View) {
        face.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place(face) }
    }

    private fun place(face: View) {
        val width = (parent as? View)?.width ?: return
        val params = layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val ink = RectF()
        inkOf(face, ink)
        if (!face.matrix.isIdentity) face.matrix.mapRect(ink)
        ink.offset(face.left.toFloat(), face.top.toFloat())
        val density = resources.displayMetrics.density
        val top = max(0, ceil(ink.bottom - face.bottom).toInt()) + (GAP_DP * density).toInt()
        val leftGap = ink.left
        val rightGap = width - ink.right
        val slack = max(width * CENTER_SLACK, SLACK_DP * density)
        var align = Gravity.CENTER_HORIZONTAL
        var padLeft = 0
        var padRight = 0
        if (!ink.isEmpty && abs(leftGap - rightGap) > slack) {
            if (leftGap < rightGap) {
                align = Gravity.LEFT
                padLeft = leftGap.toInt().coerceAtLeast(0)
            } else {
                align = Gravity.RIGHT
                padRight = rightGap.toInt().coerceAtLeast(0)
            }
        }
        if (params.topMargin == top && (gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == align &&
                paddingLeft == padLeft && paddingRight == padRight) {
            return
        }
        val apply = Runnable {
            params.topMargin = top
            layoutParams = params
            gravity = align
            setPadding(padLeft, 0, padRight, 0)
        }
        if (isAttachedToWindow) post(apply) else apply.run()
    }

    private fun inkOf(view: View, out: RectF) {
        if (view.visibility != VISIBLE || view.alpha == 0f) return
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        when (view) {
            is TextView -> {
                if (view.background != null) out.union(0f, 0f, w, h)
                glyphsOf(view, out)
                if (!out.intersect(0f, 0f, w, h)) out.setEmpty()
            }
            is ViewGroup -> {
                if (view.background != null) out.union(0f, 0f, w, h)
                val child = RectF()
                for (i in 0 until view.childCount) {
                    val c = view.getChildAt(i)
                    child.setEmpty()
                    inkOf(c, child)
                    if (child.isEmpty) continue
                    if (!c.matrix.isIdentity) c.matrix.mapRect(child)
                    child.offset(
                        (c.left - view.scrollX).toFloat(), (c.top - view.scrollY).toFloat()
                    )
                    out.union(child)
                }
            }
            is Space -> {}
            is ImageView -> if (view.drawable != null || view.background != null) {
                out.union(0f, 0f, w, h)
            }
            else -> if (view.background != null || view.javaClass != View::class.java) {
                out.union(0f, 0f, w, h)
            }
        }
    }

    private fun glyphsOf(view: TextView, out: RectF) {
        val layout = view.layout ?: return
        val text = layout.text
        val dx = (view.totalPaddingLeft - view.scrollX).toFloat()
        val dy = (view.totalPaddingTop - view.scrollY).toFloat()
        for (line in 0 until layout.lineCount) {
            val start = layout.getLineStart(line)
            val end = layout.getLineVisibleEnd(line)
            if (end <= start) continue
            view.paint.getTextBounds(text, start, end, glyphs)
            if (glyphs.isEmpty) continue
            val baseline = dy + layout.getLineBaseline(line)
            out.union(
                dx + layout.getLineLeft(line), baseline + glyphs.top,
                dx + layout.getLineRight(line), baseline + glyphs.bottom,
            )
        }
    }

    companion object {
        const val MODE_OFF = 0
        const val MODE_TEXT = 1
        const val MODE_COUNTDOWN = 2

        private const val TEXT_SIZE_SP = 15f
        private const val TEXT_WEIGHT = 500
        private const val GAP_DP = 4
        private const val SLACK_DP = 16
        private const val CENTER_SLACK = 0.1f

        fun lineOf(
            resources: Resources, mode: Int, text: String?, label: String?, date: String?,
        ): String? = lineOf(resources, mode, text?.trim(), label?.trim(), dateOf(date))

        private fun dateOf(date: String?): LocalDate? =
            date?.let { runCatching { LocalDate.parse(it.trim()) }.getOrNull() }

        private fun lineOf(
            resources: Resources, mode: Int, text: String?, label: String?, date: LocalDate?,
        ): String? = when (mode) {
            MODE_TEXT -> text
            MODE_COUNTDOWN -> countdown(resources, label, date)
            else -> null
        }

        private fun countdown(resources: Resources, label: String?, date: LocalDate?): String? {
            val target = date ?: return null
            val days = ChronoUnit.DAYS.between(LocalDate.now(), target).toInt()
            val count = when {
                days > 0 -> resources.getQuantityString(R.plurals.clock_info_days_left, days, days)
                days < 0 -> resources.getQuantityString(R.plurals.clock_info_days_ago, -days, -days)
                else -> resources.getString(R.string.clock_info_today)
            }
            return if (label.isNullOrEmpty()) {
                count
            } else {
                resources.getString(R.string.clock_info_countdown, label, count)
            }
        }
    }
}
