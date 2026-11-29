/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.gridclock

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class GridDigitsTest : SysuiTestCase() {

    private val measurer = GridMeasurer { text, _, _, size, _ ->
        var advance = 0f
        for (ch in text) advance += advanceOf(ch)
        advance * size
    }

    @Test
    fun weightSetsTheStrokeAndTheSpacingAsThePreviewDoes() {
        val rules = GridDigitsReference.layouts.filter { it.startsWith("N ") }
            .map { it.substring(2).split(' ') }
        assertTrue(rules.isNotEmpty())
        for (r in rules) {
            val w = r[0].toFloat()
            val h = r[1].toFloat()
            val weight = r[2].toInt()
            val name = r.take(3).joinToString(" ")
            val stroke = GridDigits.stroke(w, h, weight)
            assertEquals(name, r[3].toFloat(), stroke, EPSILON)
            assertEquals(name, r[4].toFloat(), GridDigits.gap(w, weight), EPSILON)
            assertEquals(name, r[5].toFloat(), GridDigits.colonWidth(w, stroke), EPSILON)
            assertEquals(name, r[6].toFloat(), GridDigits.width("10:08", w, h, weight), EPSILON)
            assertEquals(name, r[7].toFloat(), GridDigits.width("1008", w, h, weight), EPSILON)
            assertEquals(name, r[8].toFloat(), GridDigits.fit("10:08", 304f, h, weight), EPSILON)
            assertEquals(name, r[9].toFloat(), GridDigits.fit("1008", 222f, h, weight), EPSILON)
            assertEquals(name, r[10].toFloat(), GridDigits.nudge("10:01", w, h, weight, false),
                EPSILON)
            assertEquals(name, r[11].toFloat(), GridDigits.nudge("10:01", w, h, weight, true),
                EPSILON)
            assertEquals(name, r[12].toFloat(), GridDigits.nudge("2341", w, h, weight, false),
                EPSILON)
            assertEquals(name, r[13].toFloat(), GridDigits.nudge("1234", w, h, weight, true),
                EPSILON)
        }
    }

    @Test
    fun everyDigitAndTheColonHaveThePreviewsOutline() {
        var box = emptyList<String>()
        var outlines = 0
        for (line in GridDigitsReference.outlines) {
            if (line.startsWith("O ")) {
                box = line.substring(2).split(' ')
                continue
            }
            val ch = line[2]
            val recorder = Recorder()
            GridDigits.glyph(ch, 0f, 0f, box[0].toFloat(), box[1].toFloat(), box[2].toFloat(),
                box[3] == "1", recorder)
            val expected = parse(line.substring(4))
            val name = "'$ch' in ${box.joinToString(" ")}"
            assertEquals(name, expected.map { it.type }, recorder.commands.map { it.type })
            for ((n, pair) in expected.zip(recorder.commands).withIndex()) {
                val (e, a) = pair
                val what = "$name: command $n ${e.type}"
                assertEquals(what, e.x, a.x, OUTLINE_EPSILON)
                assertEquals(what, e.y, a.y, OUTLINE_EPSILON)
                if (e.type != 'A') continue
                assertEquals(what, e.radius, a.radius, OUTLINE_EPSILON)
                assertEquals(what, e.clockwise, a.clockwise)
                assertEquals(what, e.fromX, a.fromX, OUTLINE_EPSILON)
                assertEquals(what, e.fromY, a.fromY, OUTLINE_EPSILON)
                if (abs(abs(a.sweep) - HALF_TURN) > 0.01f) {
                    assertEquals(what, e.large, abs(a.sweep) > HALF_TURN)
                }
            }
            outlines++
        }
        assertEquals(GLYPHS.length * 3 * 2 * 2, outlines)
    }

    @Test
    fun aTallerBoxOnlyLengthensTheStems() {
        for (square in listOf(false, true)) {
            for (ch in GLYPHS) {
                val shorter = Recorder()
                val taller = Recorder()
                GridDigits.glyph(ch, 0f, 0f, 63f, 276f, 23f, square, shorter)
                GridDigits.glyph(ch, 0f, 0f, 63f, 440f, 23f, square, taller)
                val name = "'$ch' square=$square"
                assertEquals(name, shorter.commands.map { it.type },
                    taller.commands.map { it.type })
                for ((a, b) in shorter.commands.zip(taller.commands)) {
                    assertEquals(name, a.radius, b.radius, OUTLINE_EPSILON)
                }
            }
        }
    }

    @Test
    fun theDrawnClocksLayOutLikeThePreview() {
        val lines = GridDigitsReference.layouts
        val layout = GridClockLayout(measurer)
        val texts = GridTexts()
        val rect = GridRect()
        var cases = 0
        var i = 0
        while (i < lines.size) {
            if (!lines[i].startsWith("C ")) {
                i++
                continue
            }
            val c = lines[i].substring(2).split(' ')
            val box = lines[i + 1].substring(2).split(' ')
            i += 2
            val glyphs = ArrayList<List<String>>()
            while (i < lines.size && lines[i].startsWith("g ")) {
                glyphs.add(lines[i].substring(2).split(' '))
                i++
            }
            val expected = ArrayList<List<String>>()
            while (i < lines.size && lines[i].startsWith("T ")) {
                expected.add(lines[i].substring(2).split('|'))
                i++
            }
            val clock = GridClock.entries.first { it.id == c[0] }
            texts.setTime(c[5].substring(0, 2), c[5].substring(2))
            texts.setDate(DATE, DAY, MONTH_DAY)
            texts.setInfo(if (c[6] == "1") INFO else null)
            clock.rect(Footprint.parse(c[1])!!, c[2].toInt(), rect)
            layout.layout(clock, rect, typeface(c[3]), c[4].toInt(), texts)
            val name = c.joinToString(" ")
            assertEquals(name, box[0].toFloat(), layout.glyphWidth, EPSILON)
            assertEquals(name, box[1].toFloat(), layout.glyphHeight, EPSILON)
            assertEquals(name, box[2].toFloat(), layout.glyphStroke, EPSILON)
            assertEquals(name, glyphs.size, layout.glyphCount)
            for ((n, g) in glyphs.withIndex()) {
                val glyph = layout.glyphs[n]
                val what = "$name: glyph $n"
                assertEquals(what, g[0][0], glyph.char)
                assertEquals(what, g[1].toFloat(), glyph.x, EPSILON)
                assertEquals(what, g[2].toFloat(), glyph.y, EPSILON)
                assertEquals(what, g[3] == "1", glyph.secondary)
            }
            val actual = layout.runs.take(layout.count)
                .sortedWith(compareBy({ it.baseline }, { it.x }))
            val sorted = expected.sortedWith(compareBy({ it[8].toFloat() }, { it[7].toFloat() }))
            assertEquals(name, sorted.size, actual.size)
            for ((e, run) in sorted.zip(actual)) {
                val what = "$name: ${e[0]}"
                assertEquals(what, e[0], run.text)
                assertEquals(what, e[1], run.typeface.id)
                assertEquals(what, e[2].toInt(), run.weight)
                assertEquals(what, e[3].toFloat(), run.size, EPSILON)
                assertEquals(what, e[6] == "1", run.secondary)
                assertEquals(what, e[7].toFloat(), run.x, EPSILON)
                assertEquals(what, e[8].toFloat(), run.baseline, EPSILON)
            }
            cases++
        }
        val drawn = GridClock.entries.filter { it.family == GridFamily.STRETCH }
        val expectedCases = drawn.sumOf { clock ->
            3 * clock.footprints.sumOf { ClockGrid.COLUMNS - it.columns + 1 }
        }
        assertEquals(expectedCases, cases)
    }

    @Test
    fun aDrawnClockLaysOutBeforeItHasATime() {
        val layout = GridClockLayout(measurer)
        val rect = GridRect()
        for (clock in GridClock.entries.filter { it.family == GridFamily.STRETCH }) {
            clock.rect(clock.footprint, clock.column, rect)
            layout.layout(clock, rect, clock.typeface, clock.weight, GridTexts())
            assertEquals(clock.id, 0, layout.glyphCount)
        }
    }

    private fun typeface(id: String): GridTypeface = GridTypeface.entries.first { it.id == id }

    private fun parse(data: String): List<Command> {
        val tokens = Regex("[MLAHVZ]|-?[0-9]*\\.?[0-9]+(?:e[-+]?[0-9]+)?").findAll(data)
            .map { it.value }.toList()
        val out = ArrayList<Command>()
        var x = 0f
        var y = 0f
        var i = 0
        fun number() = tokens[i++].toFloat()
        while (i < tokens.size) {
            when (val op = tokens[i++][0]) {
                'M', 'L' -> {
                    x = number()
                    y = number()
                    out.add(Command(op, x, y))
                }
                'H' -> {
                    x = number()
                    out.add(Command('L', x, y))
                }
                'V' -> {
                    y = number()
                    out.add(Command('L', x, y))
                }
                'A' -> {
                    val radius = number()
                    number()
                    number()
                    val large = number() == 1f
                    val clockwise = number() == 1f
                    val fromX = x
                    val fromY = y
                    x = number()
                    y = number()
                    out.add(Command('A', x, y, radius, clockwise, fromX, fromY, large = large))
                }
                else -> out.add(Command('Z', 0f, 0f))
            }
        }
        return out
    }

    private fun advanceOf(ch: Char): Float = when {
        ch.isDigit() -> 0.6f
        ch == ':' -> 0.28f
        ch == '/' -> 0.38f
        ch == ' ' -> 0.26f
        ch == ',' -> 0.25f
        else -> 0.52f
    }

    private class Command(
        val type: Char,
        val x: Float,
        val y: Float,
        val radius: Float = 0f,
        val clockwise: Boolean = false,
        val fromX: Float = 0f,
        val fromY: Float = 0f,
        val sweep: Float = 0f,
        val large: Boolean = false,
    )

    private class Recorder : GridPath {
        val commands = ArrayList<Command>()

        override fun moveTo(x: Float, y: Float) {
            commands.add(Command('M', x, y))
        }

        override fun lineTo(x: Float, y: Float) {
            commands.add(Command('L', x, y))
        }

        override fun arcTo(
            centerX: Float, centerY: Float, radius: Float, startDegrees: Float, sweepDegrees: Float,
        ) {
            val start = startDegrees * PI / 180
            val end = (startDegrees + sweepDegrees) * PI / 180
            commands.add(Command('A',
                (centerX + radius * cos(end)).toFloat(), (centerY + radius * sin(end)).toFloat(),
                radius, sweepDegrees > 0,
                (centerX + radius * cos(start)).toFloat(),
                (centerY + radius * sin(start)).toFloat(), sweepDegrees))
        }

        override fun close() {
            commands.add(Command('Z', 0f, 0f))
        }
    }

    private companion object {
        const val EPSILON = 2e-3f
        const val OUTLINE_EPSILON = 6e-3f
        const val HALF_TURN = 180f
        const val GLYPHS = "0123456789:"
        const val DATE = "Sat, Nov 28"
        const val DAY = "Sat"
        const val MONTH_DAY = "11/28"
        const val INFO = "12 days to go"
    }
}
