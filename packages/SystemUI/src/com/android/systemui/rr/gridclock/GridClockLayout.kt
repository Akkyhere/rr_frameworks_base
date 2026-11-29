/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.gridclock

fun interface GridMeasurer {
    fun advance(
        text: String, typeface: GridTypeface, weight: Int, size: Float, tabular: Boolean,
    ): Float
}

class GridTexts {
    var hours = ""
        private set
    var minutes = ""
        private set
    var time = ""
        private set
    var fourDigits = ""
        private set
    var digits = arrayOf("", "", "", "")
        private set
    var date = ""
        private set
    var day = ""
        private set
    var monthDay = ""
        private set
    var monthDayAndDay = ""
        private set
    var info = ""
        private set

    fun setTime(hours: String, minutes: String): Boolean {
        if (hours == this.hours && minutes == this.minutes) return false
        this.hours = hours
        this.minutes = minutes
        time = "$hours:$minutes"
        fourDigits = hours + minutes
        digits = arrayOf(hours.substring(0, 1), hours.substring(1), minutes.substring(0, 1),
            minutes.substring(1))
        return true
    }

    fun setDate(date: String, day: String, monthDay: String): Boolean {
        if (date == this.date && day == this.day && monthDay == this.monthDay) return false
        this.date = date
        this.day = day
        this.monthDay = monthDay
        monthDayAndDay = "$monthDay $day"
        return true
    }

    fun setInfo(info: String?): Boolean {
        val line = info.orEmpty()
        if (line == this.info) return false
        this.info = line
        return true
    }
}

class GridText {
    var text = ""
    var typeface = GridTypeface.SANS
    var weight = 0
    var size = 0f
    var tabular = false
    var letterSpacing = 0f
    var secondary = false
    var x = 0f
    var baseline = 0f
    var advance = 0f
}

class GridGlyph {
    var char = '0'
    var x = 0f
    var y = 0f
    var secondary = false
}

class GridClockLayout(private val measurer: GridMeasurer) {
    val runs = Array(MAX_RUNS) { GridText() }
    var count = 0
        private set
    val glyphs = Array(MAX_GLYPHS) { GridGlyph() }
    var glyphCount = 0
        private set
    var glyphWidth = 0f
        private set
    var glyphHeight = 0f
        private set
    var glyphStroke = 0f
        private set

    private var rectX = 0f
    private var rectWidth = 0f
    private var align = 0f

    fun layout(
        clock: GridClock, rect: GridRect, typeface: GridTypeface, weight: Int, texts: GridTexts,
    ) {
        count = 0
        glyphCount = 0
        rectX = rect.x
        rectWidth = rect.width
        val slack = ClockGrid.COLUMNS * ClockGrid.CELL - rect.width
        align = if (slack > 1f) {
            ((rect.x - ClockGrid.SIDE_MARGIN) / slack).coerceIn(0f, 1f)
        } else {
            CENTERED
        }
        val y = rect.y
        val h = rect.height
        val cx = rect.x + rect.width / 2f
        val info = texts.info
        val hasInfo = info.isNotEmpty()
        when (clock) {
            GridClock.MARQUEE -> {
                dateLine(cx, y + Marquee.DATE_BASELINE, Marquee.DATE_SIZE, Marquee.DATE_WEIGHT,
                    texts.date, info, Marquee.INFO_GAP)
                val first = count
                val width = time(texts, typeface, weight, Marquee.TIME_CAP, y + Marquee.TIME_CENTER)
                shift(first, cx - width / 2f)
            }
            GridClock.LEDGER -> {
                edgeText(texts.date, Ledger.EDGE, y + Ledger.DATE_BASELINE, Ledger.TEXT_SIZE,
                    Ledger.TEXT_WEIGHT, false)
                if (hasInfo) {
                    edgeText(info, Ledger.EDGE, y + Ledger.INFO_BASELINE, Ledger.TEXT_SIZE,
                        Ledger.TEXT_WEIGHT, true)
                }
                val center = if (hasInfo) Ledger.TIME_CENTER else Ledger.TIME_CENTER_ALONE
                val first = count
                val width = time(texts, typeface, weight, Ledger.TIME_CAP, y + center)
                shift(first, edge(Ledger.TIME_EDGE, width))
            }
            GridClock.STACK -> {
                edgeText(texts.date, Stack.EDGE, y + Stack.DATE_BASELINE, Stack.TEXT_SIZE,
                    Stack.TEXT_WEIGHT, false)
                if (hasInfo) {
                    edgeText(info, Stack.EDGE, y + Stack.INFO_BASELINE, Stack.TEXT_SIZE,
                        Stack.TEXT_WEIGHT, true)
                }
                val hourCenter = if (hasInfo) Stack.HOUR_CENTER else Stack.HOUR_CENTER_ALONE
                val minuteCenter = if (hasInfo) Stack.MINUTE_CENTER else Stack.MINUTE_CENTER_ALONE
                val hoursFirst = count
                val hoursWidth = digits(texts.hours, typeface, weight, Stack.TIME_CAP,
                    y + hourCenter, true, false)
                shift(hoursFirst, edge(Stack.TIME_EDGE, hoursWidth))
                val minutesFirst = count
                val minutesWidth = digits(texts.minutes, typeface, weight, Stack.TIME_CAP,
                    y + minuteCenter, true, false)
                shift(minutesFirst, edge(Stack.TIME_EDGE, minutesWidth))
            }
            GridClock.TICKER -> {
                val timeStart = rect.x + Ticker.EDGE
                val first = count
                val timeWidth =
                    time(texts, typeface, weight, Ticker.TIME_CAP, y + Ticker.CENTER_LINE)
                shift(first, timeStart)
                val dateFirst = count
                val dateWidth = digits(texts.monthDay, GridTypeface.SANS, Ticker.DATE_WEIGHT,
                    Ticker.DATE_CAP, y + Ticker.CENTER_LINE, false, false)
                val dateStart = rect.x + rect.width - Ticker.EDGE - dateWidth
                shift(dateFirst, dateStart)
                val middle = (timeStart + timeWidth + dateStart) / 2f
                centeredText(texts.day, middle, y + Ticker.DAY_BASELINE, Ticker.TEXT_SIZE,
                    Ticker.DAY_WEIGHT, false, 0f)
                if (hasInfo) {
                    centeredText(info, middle, y + Ticker.INFO_BASELINE, Ticker.TEXT_SIZE,
                        Ticker.INFO_WEIGHT, true, 0f)
                }
            }
            GridClock.CARD -> {
                val first = count
                var width = text(texts.day, Card.TEXT_SIZE, Card.DAY_WEIGHT, false, 0f)
                if (hasInfo) {
                    val infoFirst = count
                    val infoWidth = text(info, Card.TEXT_SIZE, Card.INFO_WEIGHT, true, 0f)
                    shift(infoFirst, width + Card.INFO_GAP)
                    width += Card.INFO_GAP + infoWidth
                }
                place(first, edge(Card.TEXT_EDGE, width), y + Card.TEXT_BASELINE)
                val timeFirst = count
                val timeWidth = time(texts, typeface, weight, Card.TIME_CAP, y + Card.TIME_CENTER)
                shift(timeFirst, edge(Card.TIME_EDGE, timeWidth))
                val dateFirst = count
                val dateWidth = digits(texts.monthDay, typeface, weight, Card.DATE_CAP,
                    y + Card.DATE_CENTER, false, true)
                shift(dateFirst, edge(Card.TIME_EDGE, dateWidth))
            }
            GridClock.GALA -> {
                dateLine(cx, y + piecewise(h, Gala.HEIGHTS, Gala.DATE_BASELINES), Gala.DATE_SIZE,
                    Gala.DATE_WEIGHT, texts.date, info, Gala.INFO_GAP)
                val cap = piecewise(h, Gala.HEIGHTS, Gala.CAPS)
                val hourCenter = y + piecewise(h, Gala.HEIGHTS, Gala.HOUR_CENTERS)
                val minuteCenter = y + piecewise(h, Gala.HEIGHTS, Gala.MINUTE_CENTERS)
                val half = cap * typeface.pitch / 2f
                for (i in 0 until texts.digits.size) {
                    val first = count
                    val width = digits(texts.digits[i], typeface, weight, cap,
                        if (i < 2) hourCenter else minuteCenter, false, false)
                    shift(first, cx + (if (i % 2 == 0) -half else half) - width / 2f)
                }
            }
            GridClock.COLUMN -> {
                val cap = piecewise(h, Column.HEIGHTS, Column.CAPS)
                for (i in 0 until texts.digits.size) {
                    val first = count
                    val width = digits(texts.digits[i], typeface, weight, cap,
                        y + piecewise(h, Column.HEIGHTS, Column.DIGIT_CENTERS[i]), false, false)
                    shift(first, cx - width / 2f)
                }
                centeredText(texts.monthDayAndDay, cx + Column.DATE_SPACING / 2f,
                    y + piecewise(h, Column.HEIGHTS, Column.DATE_BASELINES),
                    piecewise(h, Column.HEIGHTS, Column.DATE_SIZES), Column.DATE_WEIGHT, true,
                    Column.DATE_SPACING)
            }
            GridClock.TOWER, GridClock.BLOCK -> {
                val w = rect.width
                dateLine(cx, y + piecewise(w, Tower.WIDTHS, Tower.DATE_BASELINES),
                    piecewise(w, Tower.WIDTHS, Tower.DATE_SIZES), Tower.DATE_WEIGHT, texts.date,
                    info, piecewise(w, Tower.WIDTHS, Tower.INFO_GAPS))
                val line = if (clock == GridClock.TOWER) texts.time else texts.fourDigits
                val top = piecewise(w, Tower.WIDTHS, Tower.TOPS)
                val height = maxOf(MIN_BOX_HEIGHT, h - Tower.BOTTOM - top)
                box(GridDigits.fit(line, w - 2f * Tower.EDGE, height, weight), height, weight)
                val nudge = GridDigits.nudge(line, glyphWidth, glyphHeight, weight,
                    typeface == GridTypeface.SQUARE)
                glyphRun(line, rect.x + Tower.EDGE + nudge, y + top, weight, false)
            }
            GridClock.PILLAR -> {
                val w = rect.width
                dateLine(cx, y + piecewise(w, Pillar.WIDTHS, Pillar.DATE_BASELINES),
                    piecewise(w, Pillar.WIDTHS, Pillar.DATE_SIZES), Pillar.DATE_WEIGHT, texts.date,
                    "", 0f)
                val pitch = (h - Pillar.INSET) / 2f
                box(piecewise(w, Pillar.WIDTHS, Pillar.BOX_WIDTHS),
                    maxOf(MIN_BOX_HEIGHT, pitch - Pillar.ROW_GAP), weight)
                val start = cx - GridDigits.width(texts.hours, glyphWidth, glyphHeight, weight) / 2f
                glyphRun(texts.hours, start, y + Pillar.TOP, weight, false)
                glyphRun(texts.minutes, start, y + Pillar.TOP + pitch, weight, true)
            }
            GridClock.STAGGER -> {
                val w = rect.width
                val row = (h - Stagger.INSET) / 2f
                box(piecewise(w, Stagger.WIDTHS, Stagger.BOX_WIDTHS),
                    maxOf(MIN_BOX_HEIGHT, row - Stagger.ROW_GAP), weight)
                val low = y + Stagger.TOP
                val high = low - Stagger.RAISE
                val gap = GridDigits.gap(glyphWidth, weight) * Stagger.GAP_SCALE
                val start = cx - (2f * glyphWidth + gap) / 2f
                val size = piecewise(w, Stagger.WIDTHS, Stagger.DATE_SIZES)
                centeredText(texts.monthDay, start + glyphWidth / 2f, y + Stagger.DATE_BASELINE,
                    size, Stagger.DATE_WEIGHT, false, 0f)
                centeredText(texts.day, start + glyphWidth / 2f,
                    y + Stagger.DATE_BASELINE + size * Stagger.DAY_LINE, size, Stagger.DATE_WEIGHT,
                    true, 0f)
                glyphRun(texts.digits[0], start, low, weight, false)
                glyphRun(texts.digits[1], start + glyphWidth + gap, high, weight, false)
                glyphRun(texts.digits[2], start, low + row, weight, true)
                glyphRun(texts.digits[3], start + glyphWidth + gap, high + row, weight, true)
            }
        }
    }

    private fun box(width: Float, height: Float, weight: Int) {
        glyphWidth = width
        glyphHeight = height
        glyphStroke = GridDigits.stroke(width, height, weight)
    }

    private fun glyphRun(text: String, x: Float, y: Float, weight: Int, secondary: Boolean) {
        val gap = GridDigits.gap(glyphWidth, weight)
        var left = x
        for (ch in text) {
            glyph(ch, left, y, secondary)
            val width = if (ch == GridDigits.COLON) {
                GridDigits.colonWidth(glyphWidth, glyphStroke)
            } else {
                glyphWidth
            }
            left += width + gap
        }
    }

    private fun glyph(ch: Char, x: Float, y: Float, secondary: Boolean) {
        val glyph = glyphs[glyphCount++]
        glyph.char = ch
        glyph.x = x
        glyph.y = y
        glyph.secondary = secondary
    }

    private fun edge(pad: Float, width: Float): Float =
        rectX + pad + align * (rectWidth - 2f * pad - width)

    private fun edgeText(
        text: String, pad: Float, baseline: Float, size: Float, weight: Int, secondary: Boolean,
    ) {
        val first = count
        val width = text(text, size, weight, secondary, 0f)
        place(first, edge(pad, width), baseline)
    }

    private fun centeredText(
        text: String, x: Float, baseline: Float, size: Float, weight: Int, secondary: Boolean,
        letterSpacing: Float,
    ) {
        val first = count
        val width = text(text, size, weight, secondary, letterSpacing)
        place(first, x - width / 2f, baseline)
    }

    private fun dateLine(
        cx: Float, baseline: Float, size: Float, weight: Int, date: String, info: String,
        gap: Float,
    ) {
        val first = count
        var width = text(date, size, weight, false, 0f)
        if (info.isNotEmpty()) {
            val infoFirst = count
            val infoWidth = text(info, size, weight, true, 0f)
            shift(infoFirst, width + gap)
            width += gap + infoWidth
        }
        place(first, cx - width / 2f, baseline)
    }

    private fun text(
        text: String, size: Float, weight: Int, secondary: Boolean, letterSpacing: Float,
    ): Float {
        val run = next()
        run.text = text
        run.typeface = GridTypeface.SANS
        run.weight = weight
        run.size = size
        run.tabular = false
        run.letterSpacing = letterSpacing
        run.secondary = secondary
        run.x = 0f
        run.baseline = 0f
        run.advance = measurer.advance(text, GridTypeface.SANS, weight, size, false) +
            letterSpacing * text.length
        return run.advance
    }

    private fun time(
        texts: GridTexts, typeface: GridTypeface, weight: Int, cap: Float, center: Float,
    ): Float {
        var width = digits(texts.hours, typeface, weight, cap, center, false, false)
        val colon = count
        val colonWidth = digits(COLON, typeface, weight, cap, center, false, false)
        runs[colon].baseline -= typeface.colonRaise * runs[colon].size
        shift(colon, width)
        width += colonWidth
        val minutes = count
        val minutesWidth = digits(texts.minutes, typeface, weight, cap, center, false, false)
        shift(minutes, width)
        return width + minutesWidth
    }

    private fun digits(
        text: String, typeface: GridTypeface, weight: Int, cap: Float, center: Float,
        tabular: Boolean, secondary: Boolean,
    ): Float {
        val height = cap * typeface.tallness
        val run = next()
        run.text = text
        run.typeface = typeface
        run.weight = typeface.clampWeight(weight)
        run.size = height / typeface.capHeight
        run.tabular = tabular
        run.letterSpacing = 0f
        run.secondary = secondary
        run.x = 0f
        run.baseline = center + height / 2f
        run.advance = measurer.advance(text, typeface, run.weight, run.size, tabular)
        return run.advance
    }

    private fun shift(from: Int, dx: Float) {
        for (i in from until count) runs[i].x += dx
    }

    private fun place(from: Int, x: Float, baseline: Float) {
        for (i in from until count) {
            runs[i].x += x
            runs[i].baseline = baseline
        }
    }

    private fun next(): GridText = runs[count++]

    private object Marquee {
        const val DATE_BASELINE = 39f
        const val DATE_SIZE = 18f
        const val DATE_WEIGHT = 500
        const val INFO_GAP = 8f
        const val TIME_CAP = 61.5f
        const val TIME_CENTER = 93f
    }

    private object Ledger {
        const val EDGE = 16f
        const val TEXT_SIZE = 15f
        const val TEXT_WEIGHT = 500
        const val DATE_BASELINE = 24f
        const val INFO_BASELINE = 44f
        const val TIME_EDGE = 12f
        const val TIME_CAP = 54.3f
        const val TIME_CENTER = 91.5f
        const val TIME_CENTER_ALONE = 69.5f
    }

    private object Stack {
        const val EDGE = 16f
        const val TEXT_SIZE = 15f
        const val TEXT_WEIGHT = 500
        const val DATE_BASELINE = 24f
        const val INFO_BASELINE = 46f
        const val TIME_EDGE = 12f
        const val TIME_CAP = 68.6f
        const val HOUR_CENTER = 102f
        const val MINUTE_CENTER = 192f
        const val HOUR_CENTER_ALONE = 76f
        const val MINUTE_CENTER_ALONE = 165f
    }

    private object Ticker {
        const val EDGE = 12f
        const val TIME_CAP = 34.3f
        const val CENTER_LINE = 41f
        const val DATE_CAP = 30f
        const val DATE_WEIGHT = 200
        const val TEXT_SIZE = 12f
        const val DAY_WEIGHT = 600
        const val INFO_WEIGHT = 500
        const val DAY_BASELINE = 37.5f
        const val INFO_BASELINE = 53.5f
    }

    private object Card {
        const val TEXT_EDGE = 14f
        const val TEXT_SIZE = 14f
        const val DAY_WEIGHT = 600
        const val INFO_WEIGHT = 500
        const val INFO_GAP = 5f
        const val TEXT_BASELINE = 31f
        const val TIME_EDGE = 13f
        const val TIME_CAP = 35.75f
        const val TIME_CENTER = 66f
        const val DATE_CAP = 28.6f
        const val DATE_CENTER = 114.5f
    }

    private object Gala {
        val HEIGHTS = floatArrayOf(328f, 410f, 492f)
        val DATE_BASELINES = floatArrayOf(36f, 44f, 60f)
        const val DATE_SIZE = 15f
        const val DATE_WEIGHT = 600
        const val INFO_GAP = 8f
        val CAPS = floatArrayOf(100f, 124.7f, 131.6f)
        val HOUR_CENTERS = floatArrayOf(111f, 135f, 156.8f)
        val MINUTE_CENTERS = floatArrayOf(240f, 298f, 331.8f)
    }

    private object Column {
        val HEIGHTS = floatArrayOf(328f, 410f, 492f)
        val CAPS = floatArrayOf(56f, 71.2f, 87.7f)
        val DIGIT_CENTERS = arrayOf(
            floatArrayOf(44f, 53.1f, 65.2f),
            floatArrayOf(116f, 145.1f, 175.2f),
            floatArrayOf(212f, 265.1f, 317.2f),
            floatArrayOf(284f, 357.1f, 427.2f),
        )
        val DATE_SIZES = floatArrayOf(12f, 14f, 14f)
        val DATE_BASELINES = floatArrayOf(168.3f, 210f, 251f)
        const val DATE_WEIGHT = 600
        const val DATE_SPACING = 2f
    }

    private object Tower {
        val WIDTHS = floatArrayOf(246f, 328f)
        val DATE_SIZES = floatArrayOf(12f, 15f)
        val DATE_BASELINES = floatArrayOf(21f, 24f)
        val INFO_GAPS = floatArrayOf(6f, 8f)
        const val DATE_WEIGHT = 600
        val TOPS = floatArrayOf(36f, 42f)
        const val BOTTOM = 10f
        const val EDGE = 12f
    }

    private object Pillar {
        val WIDTHS = floatArrayOf(164f, 246f, 328f)
        val DATE_SIZES = floatArrayOf(15f, 12f, 13f)
        val DATE_BASELINES = floatArrayOf(24f, 19f, 19f)
        const val DATE_WEIGHT = 600
        val BOX_WIDTHS = floatArrayOf(62f, 78f, 90f)
        const val INSET = 48f
        const val ROW_GAP = 14f
        const val TOP = 44f
    }

    private object Stagger {
        val WIDTHS = floatArrayOf(164f, 246f, 328f)
        val BOX_WIDTHS = floatArrayOf(62f, 78f, 86f)
        const val INSET = 62f
        const val ROW_GAP = 12f
        const val TOP = 64f
        const val RAISE = 46f
        const val GAP_SCALE = 1.5f
        val DATE_SIZES = floatArrayOf(15f, 12f, 13f)
        const val DATE_BASELINE = 27f
        const val DAY_LINE = 1.25f
        const val DATE_WEIGHT = 600
    }

    companion object {
        private const val MAX_RUNS = 8
        private const val MAX_GLYPHS = 5
        private const val MIN_BOX_HEIGHT = 40f
        private const val COLON = ":"
        private const val CENTERED = 0.5f

        private fun piecewise(x: Float, xs: FloatArray, ys: FloatArray): Float {
            if (x <= xs[0]) return ys[0]
            for (i in 1 until xs.size) {
                if (x <= xs[i]) {
                    return ys[i - 1] + (ys[i] - ys[i - 1]) * (x - xs[i - 1]) / (xs[i] - xs[i - 1])
                }
            }
            return ys[ys.size - 1]
        }
    }
}
