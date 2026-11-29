/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.gridclock

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

interface GridPath {
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun arcTo(
        centerX: Float, centerY: Float, radius: Float, startDegrees: Float, sweepDegrees: Float,
    )
    fun close()
}

object GridDigits {
    const val COLON = ':'

    fun stroke(width: Float, height: Float, weight: Int): Float =
        strokeOf(width.toDouble(), height.toDouble(), weight).toFloat()

    fun gap(width: Float, weight: Int): Float = gapOf(width.toDouble(), weight).toFloat()

    fun colonWidth(width: Float, stroke: Float): Float =
        colonWidthOf(width.toDouble(), stroke.toDouble()).toFloat()

    fun width(text: CharSequence, width: Float, height: Float, weight: Int): Float =
        widthOf(text, width.toDouble(), height.toDouble(), weight).toFloat()

    fun fit(text: CharSequence, available: Float, height: Float, weight: Int): Float {
        if (text.isEmpty()) return 0f
        val room = available.toDouble()
        var width = room / text.length
        repeat(FIT_STEPS) { width *= room / widthOf(text, width, height.toDouble(), weight) }
        return width.toFloat()
    }

    fun nudge(
        text: CharSequence, width: Float, height: Float, weight: Int, square: Boolean,
    ): Float {
        if (text.isEmpty()) return 0f
        val w = width.toDouble()
        val t = strokeOf(w, height.toDouble(), weight)
        val right = bearing(text[text.length - 1], w, t, square, false)
        return ((right - bearing(text[0], w, t, square, true)) / 2).toFloat()
    }

    fun glyph(
        ch: Char, x: Float, y: Float, width: Float, height: Float, stroke: Float, square: Boolean,
        path: GridPath,
    ) {
        val out = Outline(path, x.toDouble(), y.toDouble(), stroke / 2.0)
        if (ch == COLON) {
            colon(out, width.toDouble(), height.toDouble(), stroke.toDouble(), square)
        } else {
            Glyph(out, width.toDouble(), height.toDouble(), stroke.toDouble(), square).draw(ch)
        }
    }

    private fun strokeOf(width: Double, height: Double, weight: Int): Double {
        val above = weight.coerceIn(MIN_WEIGHT, MAX_WEIGHT) - MIN_WEIGHT
        val stroke = width * (LIGHTEST_STROKE + STROKE_RANGE * above / (MAX_WEIGHT - MIN_WEIGHT))
        return min(stroke, height * STROKE_CAP)
    }

    private fun gapOf(width: Double, weight: Int): Double {
        val above = weight.coerceIn(MIN_WEIGHT, MAX_WEIGHT) - MIN_WEIGHT
        return width * (WIDEST_GAP - GAP_RANGE * above / (MAX_WEIGHT - MIN_WEIGHT))
    }

    private fun colonWidthOf(width: Double, stroke: Double): Double =
        max(stroke, width * Colon.DOT) + width * Colon.SIDES

    private fun widthOf(text: CharSequence, width: Double, height: Double, weight: Int): Double {
        val t = strokeOf(width, height, weight)
        val g = gapOf(width, weight)
        var total = 0.0
        for (ch in text) total += (if (ch == COLON) colonWidthOf(width, t) else width) + g
        return total - g
    }

    private fun weightOfStroke(width: Double, stroke: Double): Double =
        ((stroke / width - LIGHTEST_STROKE) / STROKE_RANGE).coerceIn(0.0, 1.0)

    private fun bearing(ch: Char, w: Double, t: Double, square: Boolean, left: Boolean): Double {
        if (ch != '1') return 0.0
        if (square) {
            val center = w * One.SQUARE_STEM
            val half = t / 2 + w * One.SQUARE_HALF_FLAG
            return max(0.0, if (left) center - half else w - center - half)
        }
        val flag = oneFlag(w, t)
        val stem = oneStem(w, t, flag)
        return if (left) stem - flag else w - stem - t
    }

    private fun oneFlag(w: Double, t: Double): Double =
        w * (One.LONGEST_FLAG - One.FLAG_RANGE * weightOfStroke(w, t))

    private fun oneStem(w: Double, t: Double, flag: Double): Double =
        (w - t - flag) / 2 + w * One.SHIFT + flag

    private fun colon(out: Outline, w: Double, hgt: Double, t: Double, square: Boolean) {
        val dot = max(t, w * Colon.DOT)
        val x = colonWidthOf(w, t) / 2
        val r = dot / 2
        for (k in Colon.DOTS) {
            val y = hgt * k
            if (square) {
                val q = dot * Colon.SQUARE_CORNER
                out.moveTo(x - r + q, y - r)
                out.lineTo(x + r - q, y - r)
                out.arcTo(x + r - q, y - r + q, q, -QUARTER_DEGREES, QUARTER_DEGREES)
                out.lineTo(x + r, y + r - q)
                out.arcTo(x + r - q, y + r - q, q, 0.0, QUARTER_DEGREES)
                out.lineTo(x - r + q, y + r)
                out.arcTo(x - r + q, y + r - q, q, QUARTER_DEGREES, QUARTER_DEGREES)
                out.lineTo(x - r, y - r + q)
                out.arcTo(x - r + q, y - r + q, q, 2 * QUARTER_DEGREES, QUARTER_DEGREES)
            } else {
                out.moveTo(x - r, y)
                out.arcTo(x, y, r, 2 * QUARTER_DEGREES, 2 * QUARTER_DEGREES)
                out.arcTo(x, y, r, 0.0, 2 * QUARTER_DEGREES)
            }
            out.close()
        }
    }

    private class Vec(val x: Double, val y: Double)

    private class Point(val x: Double, val y: Double, val rx: Double = 0.0, val ry: Double = 0.0)

    private sealed class Piece {
        abstract val head: Vec
        abstract val tail: Vec
        abstract val headDir: Vec
        abstract val tailDir: Vec
    }

    private class Line(override val head: Vec, override val tail: Vec) : Piece() {
        override val headDir: Vec
        override val tailDir: Vec get() = headDir

        init {
            val x = tail.x - head.x
            val y = tail.y - head.y
            val l = sqrt(x * x + y * y).let { if (it == 0.0) 1.0 else it }
            headDir = Vec(x / l, y / l)
        }
    }

    private class Arc(
        val center: Vec, val rx: Double, val ry: Double, val from: Double, val to: Double,
    ) : Piece() {
        val clockwise = to > from
        override val head = at(from)
        override val tail = at(to)
        override val headDir = dirAt(from)
        override val tailDir = dirAt(to)

        fun at(angle: Double) = Vec(center.x + rx * cos(angle), center.y + ry * sin(angle))

        fun dirAt(angle: Double): Vec {
            val turn = if (clockwise) 1.0 else -1.0
            val x = -rx * sin(angle) * turn
            val y = ry * cos(angle) * turn
            val l = sqrt(x * x + y * y).let { if (it == 0.0) 1.0 else it }
            return Vec(x / l, y / l)
        }
    }

    private class Corner(val start: Vec, val end: Vec, val arc: Arc)

    private class SidePoint(
        val x: Double, val y: Double, val arc: Arc? = null, val radius: Double = 0.0,
    )

    private class Outline(
        private val path: GridPath, private val ox: Double, private val oy: Double,
        private val h: Double,
    ) {
        fun moveTo(x: Double, y: Double) = path.moveTo((x + ox).toFloat(), (y + oy).toFloat())

        fun lineTo(x: Double, y: Double) = path.lineTo((x + ox).toFloat(), (y + oy).toFloat())

        fun arcTo(cx: Double, cy: Double, radius: Double, start: Double, sweep: Double) =
            path.arcTo((cx + ox).toFloat(), (cy + oy).toFloat(), radius.toFloat(), start.toFloat(),
                sweep.toFloat())

        fun close() = path.close()

        fun stroked(points: List<Point>, closed: Boolean) = widen(pieces(points, closed), closed)

        fun polygon(points: List<Vec>) {
            var area = 0.0
            for (i in points.indices) {
                val q = points[(i + 1) % points.size]
                area += points[i].x * q.y - q.x * points[i].y
            }
            val turned = if (area < 0) points.asReversed() else points
            moveTo(turned[0].x, turned[0].y)
            for (i in 1 until turned.size) lineTo(turned[i].x, turned[i].y)
            close()
        }

        fun pieces(points: List<Point>, closed: Boolean): MutableList<Piece> {
            val count = points.size
            val out = ArrayList<Piece>()
            fun p(i: Int) = points[(i + count) % count]
            fun corner(i: Int): Corner? {
                val v = p(i)
                if (!(v.rx > MIN_RADIUS && v.ry > MIN_RADIUS)) return null
                val a = p(i - 1)
                val q = p(i + 1)
                val across = abs(a.y - v.y) < SAME
                val inX = if (across) signOf(v.x - a.x) else 0.0
                val inY = if (across) 0.0 else signOf(v.y - a.y)
                val outX = if (across) 0.0 else signOf(q.x - v.x)
                val outY = if (across) signOf(q.y - v.y) else 0.0
                val start = if (across) Vec(v.x - inX * v.rx, v.y) else Vec(v.x, v.y - inY * v.ry)
                val end = if (across) Vec(v.x, v.y + outY * v.ry) else Vec(v.x + outX * v.rx, v.y)
                val center = if (across) Vec(start.x, end.y) else Vec(end.x, start.y)
                val from = atan2((start.y - center.y) / v.ry, (start.x - center.x) / v.rx)
                val turn = if (inX * outY - inY * outX > 0) 1 else -1
                return Corner(start, end, Arc(center, v.rx, v.ry, from, from + turn * PI / 2))
            }
            var cur = Vec(p(0).x, p(0).y)
            fun to(pt: Vec) {
                if (abs(pt.x - cur.x) + abs(pt.y - cur.y) > SAME) out.add(Line(cur, pt))
                cur = pt
            }
            fun add(i: Int) {
                val c = corner(i)
                if (c != null) {
                    to(c.start)
                    out.add(c.arc)
                    cur = c.end
                } else {
                    to(Vec(p(i).x, p(i).y))
                }
            }
            if (closed) {
                corner(0)?.let { cur = it.end }
                for (i in 1..count) add(i)
            } else {
                for (i in 1 until count - 1) add(i)
                to(Vec(p(count - 1).x, p(count - 1).y))
            }
            return out
        }

        fun widen(pieces: List<Piece>, closed: Boolean) {
            val left = side(pieces, closed, -1.0)
            val right = side(pieces, closed, 1.0)
            val n1 = left.size - 1
            val n2 = right.size - 1
            if (closed) {
                moveTo(left[n1].x, left[n1].y)
                for (i in 0..n1) forward(left[i])
                close()
                moveTo(right[n2].x, right[n2].y)
                for (i in n2 downTo 0) backward(right[i], right[(i + n2) % (n2 + 1)])
                close()
            } else {
                moveTo(left[0].x, left[0].y)
                for (i in 1..n1) forward(left[i])
                lineTo(right[n2].x, right[n2].y)
                for (i in n2 downTo 1) backward(right[i], right[i - 1])
                close()
            }
        }

        private fun forward(pt: SidePoint) {
            val arc = pt.arc
            if (arc == null || pt.radius < MIN_RADIUS) {
                lineTo(pt.x, pt.y)
            } else {
                arcTo(arc.center.x, arc.center.y, pt.radius, degrees(arc.from),
                    degrees(arc.to - arc.from))
            }
        }

        private fun backward(pt: SidePoint, before: SidePoint) {
            val arc = pt.arc
            if (arc == null || pt.radius < MIN_RADIUS) {
                lineTo(before.x, before.y)
            } else {
                arcTo(arc.center.x, arc.center.y, pt.radius, degrees(arc.to),
                    degrees(arc.from - arc.to))
            }
        }

        private fun side(pieces: List<Piece>, closed: Boolean, s: Double): List<SidePoint> {
            val out = ArrayList<SidePoint>()
            fun push(pt: Vec) {
                val last = out.lastOrNull()
                if (last != null && abs(last.x - pt.x) + abs(last.y - pt.y) < MERGE) return
                out.add(SidePoint(pt.x, pt.y))
            }
            val count = pieces.size
            if (!closed) push(off(pieces[0].head, pieces[0].headDir, s))
            for (i in 0 until count) {
                val piece = pieces[i]
                val next = if (closed) pieces[(i + 1) % count] else pieces.getOrNull(i + 1)
                when (piece) {
                    is Line -> {
                        if (next is Arc && inner(next, s) && tight(next)) continue
                        val d = piece.headDir
                        if (next is Line &&
                            abs(d.x * next.headDir.y - d.y * next.headDir.x) > SAME) {
                            push(meet(off(piece.tail, d, s), d, off(next.head, next.headDir, s),
                                next.headDir))
                        } else {
                            push(off(piece.tail, d, s))
                        }
                    }
                    is Arc -> when {
                        inner(piece, s) && tight(piece) -> push(meet(
                            off(piece.head, piece.headDir, s), piece.headDir,
                            off(piece.tail, piece.tailDir, s), piece.tailDir,
                        ))
                        abs(piece.rx - piece.ry) < SAME -> {
                            push(off(piece.head, piece.headDir, s))
                            val end = off(piece.tail, piece.tailDir, s)
                            out.add(SidePoint(end.x, end.y, piece,
                                piece.rx + if (inner(piece, s)) -h else h))
                        }
                        else -> {
                            val steps = max(MIN_STEPS.toDouble(),
                                ceil(abs(piece.to - piece.from) / (PI / 2) * STEPS_PER_QUARTER))
                                .toInt()
                            for (k in 0..steps) {
                                val a = piece.from + (piece.to - piece.from) * k / steps
                                push(off(piece.at(a), piece.dirAt(a), s))
                            }
                        }
                    }
                }
            }
            if (!closed) push(off(pieces[count - 1].tail, pieces[count - 1].tailDir, s))
            return out
        }

        private fun off(pt: Vec, d: Vec, s: Double) = Vec(pt.x - s * h * d.y, pt.y + s * h * d.x)

        private fun inner(arc: Arc, s: Double) = (s > 0) == arc.clockwise

        private fun tight(arc: Arc): Boolean {
            val lo = min(arc.rx, arc.ry)
            return lo * lo / max(arc.rx, arc.ry) < h + MIN_RADIUS
        }

        private fun meet(p1: Vec, d1: Vec, p2: Vec, d2: Vec): Vec {
            val den = d1.x * d2.y - d1.y * d2.x
            if (abs(den) < PARALLEL) return p2
            val u = ((p2.x - p1.x) * d2.y - (p2.y - p1.y) * d2.x) / den
            return Vec(p1.x + u * d1.x, p1.y + u * d1.y)
        }
    }

    private class Glyph(
        private val out: Outline, private val w: Double, private val hgt: Double,
        private val t: Double, private val square: Boolean,
    ) {
        private val h = t / 2
        private val left = h
        private val right = w - h
        private val top = h
        private val bottom = hgt - h
        private val cx = w / 2
        private val full = (w - t) / 2
        private val rx = if (square) {
            min(full, max(w * Square.SMALLEST_CORNER, w * Square.CORNER - h * Square.CORNER_STROKE))
        } else {
            full
        }
        private val span = bottom - top
        private val opening = w * OPENING
        private val heaviness = weightOfStroke(w, t)
        private val stub = TERMINAL * max(0.0, span * MIDDLE - 2 * rx)

        fun draw(ch: Char) {
            when (ch) {
                '0' -> zero()
                '1' -> one()
                '2' -> two()
                '3' -> three()
                '4' -> four()
                '5' -> five()
                '6' -> six(false)
                '7' -> seven()
                '8' -> eight()
                '9' -> six(true)
            }
        }

        private fun ryFor(story: Double) = min(rx, story / 2)

        private fun terminal(story: Double, ry: Double): DoubleArray {
            val room = story - h - opening
            var reach = min(ry + stub, room)
            if (square) {
                reach = max(reach, h)
                val r = min(ry, reach)
                return doubleArrayOf(r, reach - r)
            }
            if (reach >= ry) return doubleArrayOf(ry, reach - ry)
            return doubleArrayOf(max(reach, h + w * SHORT_TERMINAL), 0.0)
        }

        private fun zero() {
            val r = ryFor(span)
            out.stroked(listOf(Point(left, top, rx, r), Point(right, top, rx, r),
                Point(right, bottom, rx, r), Point(left, bottom, rx, r)), true)
        }

        private fun eight() {
            val m = top + span * MIDDLE
            val upper = ryFor(m - top)
            val lower = ryFor(bottom - m)
            out.stroked(listOf(Point(left, top, rx, upper), Point(right, top, rx, upper),
                Point(right, m, rx, upper), Point(left, m, rx, upper)), true)
            out.stroked(listOf(Point(left, m, rx, lower), Point(right, m, rx, lower),
                Point(right, bottom, rx, lower), Point(left, bottom, rx, lower)), true)
        }

        private fun three() {
            val m = top + span * MIDDLE
            val upper = ryFor(m - top)
            val lower = ryFor(bottom - m)
            val tu = terminal(m - top, upper)
            val tl = terminal(bottom - m, lower)
            val bar = cx - (w * Three.BAR - t * Three.BAR_STROKE)
            out.stroked(listOf(Point(left, top + tu[0] + tu[1]), Point(left, top, rx, tu[0]),
                Point(right, top, rx, upper), Point(right, m, rx, upper), Point(bar, m)), false)
            out.stroked(listOf(Point(bar, m), Point(right, m, rx, lower),
                Point(right, bottom, rx, lower), Point(left, bottom, rx, tl[0]),
                Point(left, bottom - tl[0] - tl[1])), false)
        }

        private fun two() {
            val m = top + span * MIDDLE
            val straight = max(0.0, (m - top) - 2 * rx)
            val y2 = top + rx + Two.FILLET_DROP * straight
            var lo = Two.FIRST_ANGLE
            var hi = PI / 2
            var th = 1.0
            repeat(Two.SEARCH_STEPS) {
                th = (lo + hi) / 2
                val miss = (right - rx) + rx * sin(th) -
                    (bottom - y2 - rx * cos(th)) * cos(th) / sin(th) - h / tan(th / 2)
                if (miss > 0) hi = th else lo = th
            }
            val px = right - rx + rx * sin(th)
            val py = y2 + rx * cos(th)
            val xb = h / tan(th / 2)
            val slope = tan(th)
            var ye = min(top + rx + stub, y2 + Two.END_RUN * (w - 2 * t) * slope)
            if (square) {
                ye = max(ye,
                    min(t + w * Two.SQUARE_END, y2 + Two.SQUARE_END_RUN * (w - 2 * t) * slope))
            }
            val pieces = out.pieces(listOf(Point(left, max(ye, top + rx)), Point(left, top, rx, rx),
                Point(right, top, rx, rx), Point(right, y2)), false)
            pieces.add(Arc(Vec(right - rx, y2), rx, rx, 0.0, PI / 2 - th))
            pieces.add(Line(Vec(px, py), Vec(xb, bottom)))
            pieces.add(Line(Vec(xb, bottom), Vec(w, bottom)))
            out.widen(pieces, false)
        }

        private fun five() {
            val m = top + span * Five.BAR
            val lower = ryFor(bottom - m)
            val tl = terminal(bottom - m, lower)
            out.stroked(listOf(Point(w - w * Five.FLAG_INSET, top), Point(left, top),
                Point(left, m), Point(right, m, rx, lower), Point(right, bottom, rx, lower),
                Point(left, bottom, rx, tl[0]), Point(left, bottom - tl[0] - tl[1])), false)
        }

        private fun six(turned: Boolean) {
            val m = top + span * Six.BAR
            val lower = ryFor(bottom - m)
            val upper = ryFor(m - top)
            val tu = terminal(m - top, upper)
            val points = arrayListOf(Point(right, top + tu[0] + tu[1]),
                Point(right, top, rx, tu[0]), Point(left, top, rx, upper),
                Point(left, bottom, rx, lower), Point(right, bottom, rx, lower),
                Point(right, m, rx, lower))
            if (rx > h) {
                points.add(Point(left, m, rx, lower))
                points.add(Point(left, m + lower))
            } else {
                points.add(Point(left, m))
            }
            out.stroked(if (turned) points.map { Point(w - it.x, hgt - it.y, it.rx, it.ry) }
                else points, false)
        }

        private fun seven() {
            var tw = t
            repeat(Seven.FIT_STEPS) {
                val foot = w * Seven.FOOT - tw / 2
                val slope = (hgt - t) / (w - tw - foot)
                tw = t * sqrt(1 + slope * slope) / slope
            }
            val xf = w * Seven.FOOT - tw / 2
            out.stroked(listOf(Point(0.0, top), Point(w, top)), false)
            out.polygon(listOf(Vec(w - tw, top), Vec(w, top), Vec(w, t), Vec(xf + tw, hgt),
                Vec(xf, hgt), Vec(w - tw, t)))
        }

        private fun four() {
            val inset = (w - 2 * t) * Four.STEM_INSET
            val xs = w - inset - h
            val yc = top + span * Four.BAR
            val diagonal = t * (Four.DIAGONAL - Four.DIAGONAL_THINNING * heaviness)
            val slope = (yc - h) / (xs - h)
            val tw = diagonal * sqrt(1 + slope * slope) / slope
            out.stroked(listOf(Point(xs, 0.0), Point(xs, hgt)), false)
            out.stroked(listOf(Point(0.0, yc), Point(w, yc)), false)
            out.polygon(listOf(Vec(xs - h, 0.0), Vec(xs, 0.0), Vec(xs, (tw - h) * slope),
                Vec(xs - h + tw - yc / slope, yc), Vec(0.0, yc), Vec(0.0, yc - h)))
        }

        private fun one() {
            if (square) {
                val xc = w * One.SQUARE_STEM
                val half = h + w * One.SQUARE_HALF_FLAG
                out.stroked(listOf(Point(xc - half, top), Point(xc, top), Point(xc, bottom)), false)
                out.stroked(listOf(Point(max(0.0, xc - half), bottom),
                    Point(min(w, xc + half), bottom)), false)
            } else {
                val flag = oneFlag(w, t)
                val x0 = oneStem(w, t, flag)
                val drop = t * One.FLAG_DEPTH + w * One.FLAG_DEPTH_WIDTH
                val rise = tan(One.FLAG_ANGLE * PI / 180)
                out.stroked(listOf(Point(x0 + h, 0.0), Point(x0 + h, hgt)), false)
                out.polygon(listOf(Vec(x0 + h, 0.0), Vec(x0, 0.0), Vec(x0 - flag, flag * rise),
                    Vec(x0 - flag, flag * rise + drop), Vec(x0, drop), Vec(x0 + h, drop)))
            }
        }
    }

    private object Square {
        const val CORNER = 0.15
        const val CORNER_STROKE = 0.75
        const val SMALLEST_CORNER = 0.012
    }

    private object One {
        const val LONGEST_FLAG = 0.46
        const val FLAG_RANGE = 0.16
        const val SHIFT = 0.03
        const val FLAG_DEPTH = 0.62
        const val FLAG_DEPTH_WIDTH = 0.02
        const val FLAG_ANGLE = 36.0
        const val SQUARE_STEM = 0.53
        const val SQUARE_HALF_FLAG = 0.25
    }

    private object Two {
        const val FILLET_DROP = 0.3
        const val FIRST_ANGLE = 0.2
        const val SEARCH_STEPS = 40
        const val END_RUN = 0.4
        const val SQUARE_END = 0.1
        const val SQUARE_END_RUN = 0.5
    }

    private object Three {
        const val BAR = 0.2
        const val BAR_STROKE = 0.25
    }

    private object Four {
        const val STEM_INSET = 0.2
        const val BAR = 0.7
        const val DIAGONAL = 0.92
        const val DIAGONAL_THINNING = 0.14
    }

    private object Five {
        const val BAR = 0.43
        const val FLAG_INSET = 0.06
    }

    private object Six {
        const val BAR = 0.45
    }

    private object Seven {
        const val FOOT = 0.3
        const val FIT_STEPS = 8
    }

    private object Colon {
        const val DOT = 0.13
        const val SIDES = 0.14
        const val SQUARE_CORNER = 0.2
        val DOTS = doubleArrayOf(0.34, 0.68)
    }

    private const val MIN_WEIGHT = 100
    private const val MAX_WEIGHT = 900
    private const val LIGHTEST_STROKE = 0.05
    private const val STROKE_RANGE = 0.34
    private const val STROKE_CAP = 0.235
    private const val WIDEST_GAP = 0.2
    private const val GAP_RANGE = 0.13
    private const val FIT_STEPS = 6
    private const val TERMINAL = 0.28
    private const val OPENING = 0.12
    private const val SHORT_TERMINAL = 0.02
    private const val MIDDLE = 0.48
    private const val QUARTER_DEGREES = 90.0
    private const val MIN_RADIUS = 0.01
    private const val SAME = 1e-6
    private const val MERGE = 0.004
    private const val PARALLEL = 1e-9
    private const val MIN_STEPS = 3
    private const val STEPS_PER_QUARTER = 18

    private fun signOf(v: Double): Double = if (v > 0) 1.0 else if (v < 0) -1.0 else 0.0

    private fun degrees(radians: Double): Double = radians * 180 / PI
}
