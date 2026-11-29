/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.clocks

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.text.format.DateFormat
import android.util.AttributeSet
import android.util.LongSparseArray
import android.view.View
import android.view.animation.LinearInterpolator
import com.android.systemui.res.R
import com.android.systemui.rr.gridclock.ClockGrid
import com.android.systemui.rr.gridclock.Footprint
import com.android.systemui.rr.gridclock.GridClock
import com.android.systemui.rr.gridclock.GridClockLayout
import com.android.systemui.rr.gridclock.GridDigits
import com.android.systemui.rr.gridclock.GridPath
import com.android.systemui.rr.gridclock.GridRect
import com.android.systemui.rr.gridclock.GridSpring
import com.android.systemui.rr.gridclock.GridTexts
import com.android.systemui.rr.gridclock.GridTypeface
import java.util.Calendar
import java.util.EnumMap
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.json.JSONObject

class GridClockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var clock = GridClock.MARQUEE
    private var chosen = clock.footprint
    private var givingWay = false
    private var footprint = clock.footprint
    private var column = clock.column
    private var face = clock.typeface
    private var chosenWeight = 0
    private var dozing = false
    private var color = Color.WHITE
    private var shader: Shader? = null

    private val texts = GridTexts()
    private val layout = GridClockLayout(::advance)
    private val rect = clock.rect(footprint, column, GridRect())
    private val from = GridRect()
    private val to = GridRect()
    private var mover: ValueAnimator? = null
    private var grid = ClockGrid.forWidth(0f)
    private val density = resources.displayMetrics.density
    private val shaderMatrix = Matrix()

    private val typefaces = EnumMap<GridTypeface, Typeface>(GridTypeface::class.java)
    private val stylePaints = LongSparseArray<Paint>()
    private val runPaints = arrayOfNulls<Paint>(layout.runs.size)
    private val measuredText = arrayOfNulls<String>(MEASURE_CACHE)
    private val measuredStyle = LongArray(MEASURE_CACHE)
    private val measuredSize = FloatArray(MEASURE_CACHE)
    private val measuredAdvance = FloatArray(MEASURE_CACHE)
    private var measuredNext = 0

    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphPaths = Array(layout.glyphs.size) { GlyphPath() }
    private val builtChars = CharArray(layout.glyphs.size)
    private val builtX = FloatArray(layout.glyphs.size)
    private val builtY = FloatArray(layout.glyphs.size)
    private var builtWidth = 0f
    private var builtHeight = 0f
    private var builtStroke = 0f
    private var builtSquare = false

    fun setClock(clock: GridClock, looks: String?) {
        mover?.cancel()
        this.clock = clock
        val look = lookOf(looks)
        chosen = clock.footprintOr(look?.optString(LOOK_SIZE))
        footprint = shownFootprint()
        column = clock.columnFor(footprint, (look?.opt(LOOK_COLUMN) as? Number)?.toInt())
        face = clock.typefaceOr(look?.optString(LOOK_FACE))
        clock.rect(footprint, column, rect)
        relayout()
        requestLayout()
    }

    fun setLooks(looks: String?, animate: Boolean) {
        val look = lookOf(looks)
        chosen = clock.footprintOr(look?.optString(LOOK_SIZE))
        val footprint = shownFootprint()
        val column = clock.columnFor(footprint, (look?.opt(LOOK_COLUMN) as? Number)?.toInt())
        face = clock.typefaceOr(look?.optString(LOOK_FACE))
        if (animate) {
            moveTo(footprint, column)
        } else {
            mover?.cancel()
            this.footprint = footprint
            this.column = column
            clock.rect(footprint, column, rect)
            requestLayout()
        }
        relayout()
    }

    fun moveTo(footprint: Footprint, column: Int) {
        val col = clock.columnFor(footprint, column)
        if (footprint == this.footprint && col == this.column) return
        val seconds =
            if (footprint != this.footprint) GridSpring.RESIZE_SECONDS else GridSpring.MOVE_SECONDS
        this.footprint = footprint
        this.column = col
        from.set(rect)
        clock.rect(footprint, col, to)
        mover?.cancel()
        mover = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (seconds * 1000).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener {
                rect.lerp(from, to, GridSpring.progress(it.animatedFraction * seconds, seconds))
                relayout()
                if (faceHeight() != measuredHeight) requestLayout()
            }
            start()
        }
    }

    fun setGivingWay(givingWay: Boolean, animate: Boolean) {
        if (givingWay == this.givingWay) return
        this.givingWay = givingWay
        val footprint = shownFootprint()
        if (animate) {
            moveTo(footprint, column)
        } else if (footprint != this.footprint) {
            mover?.cancel()
            this.footprint = footprint
            clock.rect(footprint, column, rect)
            relayout()
            requestLayout()
        }
    }

    fun setWeight(weight: Int) {
        if (weight == chosenWeight) return
        chosenWeight = weight
        relayout()
    }

    fun setDozing(dozing: Boolean) {
        if (dozing == this.dozing) return
        this.dozing = dozing
        mover?.end()
        relayout()
    }

    fun setColors(color: Int, shader: Shader?) {
        this.color = color
        this.shader = shader
        shader?.setLocalMatrix(shaderMatrix)
        invalidate()
    }

    fun setInfo(info: String?) {
        if (texts.setInfo(info)) relayout()
    }

    fun refreshTime() {
        val now = Calendar.getInstance()
        val hour = now.get(Calendar.HOUR_OF_DAY)
        val user = ActivityManager.getCurrentUser()
        val shown = if (DateFormat.is24HourFormat(context, user)) hour else (hour + 11) % 12 + 1
        val locale = Locale.getDefault()
        val month = twoDigits(now.get(Calendar.MONTH) + 1)
        val day = twoDigits(now.get(Calendar.DAY_OF_MONTH))
        val monthDay = DateFormat.getBestDateTimePattern(locale, MONTH_DAY_SKELETON)
        val timeChanged = texts.setTime(twoDigits(shown), twoDigits(now.get(Calendar.MINUTE)))
        val dateChanged = texts.setDate(
            DateFormat.format(DateFormat.getBestDateTimePattern(locale, DATE_SKELETON), now)
                .toString(),
            DateFormat.format(DateFormat.getBestDateTimePattern(locale, DAY_SKELETON), now)
                .toString(),
            if (monthDay.indexOf('M') <= monthDay.indexOf('d')) "$month/$day" else "$day/$month",
        )
        if (timeChanged || dateChanged) {
            contentDescription =
                DateFormat.format(DateFormat.getTimeFormatString(context, user), now)
            relayout()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        mover?.end()
    }

    override fun hasOverlappingRendering(): Boolean = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val widthDp = width / density
        if (widthDp != grid.width && widthDp > 0f) {
            grid = ClockGrid.forWidth(
                widthDp, resources.configuration.smallestScreenWidthDp.toFloat()
            )
            shaderMatrix.setTranslate(-originX(), -originY())
            shaderMatrix.postScale(1f / scale(), 1f / scale())
            shader?.setLocalMatrix(shaderMatrix)
        }
        setMeasuredDimension(width, resolveSize(faceHeight(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(originX(), originY())
        canvas.scale(scale(), scale())
        val alpha = Color.alpha(color) * (if (dozing) GridClock.ALWAYS_ON_OPACITY else 1f)
        for (i in 0 until layout.count) {
            val run = layout.runs[i]
            val paint = runPaints[i] ?: continue
            paint.textSize = run.size
            paint.letterSpacing = run.letterSpacing / run.size
            paint.color = color
            paint.alpha =
                (alpha * if (run.secondary) GridClock.SECONDARY_OPACITY else 1f).roundToInt()
            paint.shader = shader
            canvas.drawText(run.text, run.x - run.letterSpacing / 2f, run.baseline, paint)
        }
        for (i in 0 until layout.glyphCount) {
            glyphPaint.color = color
            glyphPaint.alpha = (alpha *
                if (layout.glyphs[i].secondary) GridClock.SECONDARY_OPACITY else 1f).roundToInt()
            glyphPaint.shader = shader
            canvas.drawPath(glyphPaths[i], glyphPaint)
        }
        canvas.restore()
    }

    private fun scale(): Float = grid.scale * density

    private fun originX(): Float = (grid.left - ClockGrid.SIDE_MARGIN * grid.scale) * density

    private fun originY(): Float = -grid.top * density

    private fun faceHeight(): Int =
        ceil(rect.bottom * scale() + originY()).toInt().coerceAtLeast(0)

    private fun relayout() {
        layout.layout(clock, rect, face, clock.weightFor(chosenWeight, face, dozing), texts)
        for (i in 0 until layout.count) {
            val run = layout.runs[i]
            runPaints[i] = paintFor(run.typeface, run.weight, run.size, run.tabular)
        }
        buildGlyphs()
        invalidate()
    }

    private fun buildGlyphs() {
        val square = face == GridTypeface.SQUARE
        val box = layout.glyphWidth != builtWidth || layout.glyphHeight != builtHeight ||
            layout.glyphStroke != builtStroke || square != builtSquare
        builtWidth = layout.glyphWidth
        builtHeight = layout.glyphHeight
        builtStroke = layout.glyphStroke
        builtSquare = square
        for (i in 0 until layout.glyphCount) {
            val glyph = layout.glyphs[i]
            if (box || glyph.char != builtChars[i]) {
                builtChars[i] = glyph.char
                glyphPaths[i].rewind()
                GridDigits.glyph(glyph.char, glyph.x, glyph.y, builtWidth, builtHeight,
                    builtStroke, square, glyphPaths[i])
            } else if (glyph.x != builtX[i] || glyph.y != builtY[i]) {
                glyphPaths[i].offset(glyph.x - builtX[i], glyph.y - builtY[i])
            }
            builtX[i] = glyph.x
            builtY[i] = glyph.y
        }
    }

    private fun advance(
        text: String, typeface: GridTypeface, weight: Int, size: Float, tabular: Boolean,
    ): Float {
        val style = styleOf(typeface, weight, size, tabular)
        for (i in 0 until MEASURE_CACHE) {
            if (measuredText[i] === text && measuredStyle[i] == style && measuredSize[i] == size) {
                return measuredAdvance[i]
            }
        }
        val paint = paintFor(typeface, weight, size, tabular)
        paint.textSize = size
        paint.letterSpacing = 0f
        val advance = paint.measureText(text)
        measuredText[measuredNext] = text
        measuredStyle[measuredNext] = style
        measuredSize[measuredNext] = size
        measuredAdvance[measuredNext] = advance
        measuredNext = (measuredNext + 1) % MEASURE_CACHE
        return advance
    }

    private fun paintFor(
        typeface: GridTypeface, weight: Int, size: Float, tabular: Boolean,
    ): Paint {
        val style = styleOf(typeface, weight, size, tabular)
        stylePaints.get(style)?.let { return it }
        val paint = Paint(TEXT_FLAGS)
        paint.typeface = typefaceOf(typeface)
        paint.fontVariationSettings = when {
            typeface.opticalSize -> VARIATION_FLEX.format(Locale.ROOT, weight,
                if (typeface == GridTypeface.ROUNDED) ROUND_CORNERS else 0, opticalSizeOf(size))
            else -> VARIATION_WEIGHT.format(Locale.ROOT, weight)
        }
        paint.fontFeatureSettings = when {
            typeface.tabularLiningFigures -> FEATURES_LINING
            tabular -> FEATURES_TABULAR
            else -> null
        }
        stylePaints.put(style, paint)
        return paint
    }

    private fun typefaceOf(typeface: GridTypeface): Typeface? {
        if (typefaces.isEmpty()) {
            val flex = Typeface.create(FLEX_FAMILY, Typeface.NORMAL)
            typefaces[GridTypeface.SANS] = flex
            typefaces[GridTypeface.ROUNDED] = flex
            resources.obtainTypedArray(R.array.grid_clock_fonts).use { fonts ->
                for (i in BUNDLED_FACES.indices) {
                    fonts.getFont(i)?.let { typefaces[BUNDLED_FACES[i]] = it }
                }
            }
        }
        return typefaces[typeface]
    }

    private fun styleOf(typeface: GridTypeface, weight: Int, size: Float, tabular: Boolean): Long {
        val opticalSize = if (typeface.opticalSize) opticalSizeOf(size) else 0
        return (typeface.ordinal.toLong() shl 40) or (weight.toLong() shl 20) or
            ((if (tabular) 1L else 0L) shl 16) or opticalSize.toLong()
    }

    private fun shownFootprint(): Footprint =
        if (givingWay) clock.shorterThan(chosen) ?: chosen else chosen

    private fun lookOf(looks: String?): JSONObject? =
        looks?.let { runCatching { JSONObject(it) }.getOrNull() }?.optJSONObject(clock.id)

    private class GlyphPath : Path(), GridPath {
        override fun arcTo(
            centerX: Float, centerY: Float, radius: Float, startDegrees: Float, sweepDegrees: Float,
        ) = arcTo(centerX - radius, centerY - radius, centerX + radius, centerY + radius,
            startDegrees, sweepDegrees, false)
    }

    companion object {
        private const val LOOK_SIZE = "size"
        private const val LOOK_COLUMN = "col"
        private const val LOOK_FACE = "face"

        private const val FLEX_FAMILY = "google-sans-flex"
        private const val VARIATION_FLEX = "'wght' %d, 'ROND' %d, 'opsz' %d"
        private const val VARIATION_WEIGHT = "'wght' %d"
        private const val FEATURES_LINING = "'lnum', 'tnum'"
        private const val FEATURES_TABULAR = "'tnum'"
        private const val ROUND_CORNERS = 100
        private const val MIN_OPTICAL_SIZE = 6f
        private const val MAX_OPTICAL_SIZE = 144f

        private const val DATE_SKELETON = "MMMEd"
        private const val DAY_SKELETON = "EEE"
        private const val MONTH_DAY_SKELETON = "Md"

        private const val MEASURE_CACHE = 16
        private const val TEXT_FLAGS =
            Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG

        private val BUNDLED_FACES = arrayOf(
            GridTypeface.STENCIL,
            GridTypeface.SERIF,
            GridTypeface.SLAB,
            GridTypeface.PLAYFAIR,
            GridTypeface.BODONI,
        )

        private fun opticalSizeOf(size: Float): Int =
            size.coerceIn(MIN_OPTICAL_SIZE, MAX_OPTICAL_SIZE).roundToInt()

        private fun twoDigits(value: Int): String =
            String(charArrayOf('0' + value / 10, '0' + value % 10))
    }
}
