/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.gridclock

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class GridClockTest : SysuiTestCase() {

    private val measurer = GridMeasurer { text, _, _, size, _ ->
        var advance = 0f
        for (ch in text) advance += advanceOf(ch)
        advance * size
    }

    private fun records(kind: String): List<List<String>> =
        GridClockReference.lines.filter { it.startsWith("$kind ") }
            .map { it.substring(2).split(' ') }

    private fun clock(id: String): GridClock = GridClock.entries.first { it.id == id }

    private fun typeface(id: String): GridTypeface = GridTypeface.entries.first { it.id == id }

    private fun sizeId(footprint: Footprint): String = "${footprint.columns}x${footprint.rows}"

    @Test
    fun everyClockHasThePreviewsFootprintsAndDefaults() {
        val defaults = records("D")
        assertEquals(GridClock.entries.map { it.id }, defaults.map { it[0] })
        for (d in defaults) {
            val clock = clock(d[0])
            assertEquals(d[0], d[1], clock.family.name.lowercase())
            assertEquals(d[0], d[2].split(','), clock.footprints.map(::sizeId))
            assertEquals(d[0], d[3], sizeId(clock.footprint))
            assertEquals(d[0], d[4].toInt(), clock.column)
            assertEquals(d[0], d[5], clock.typeface.id)
            assertEquals(d[0], d[6].toInt(), clock.weight)
            assertEquals(d[0], d[7].toInt(), clock.row)
            assertEquals(d[0], d[8].split(','), clock.family.typefaces.map { it.id })
        }
    }

    @Test
    fun everyTypefaceHasThePreviewsMetrics() {
        val faces = records("F")
        assertEquals(GridTypeface.entries.map { it.id }, faces.map { it[0] })
        for (f in faces) {
            val face = typeface(f[0])
            assertEquals(f[0], f[1] == "1", face.capHeight == 0f)
            assertEquals(f[0], f[2].toFloat(), face.capHeight, 0f)
            assertEquals(f[0], f[3].toFloat(), face.tallness, 0f)
            assertEquals(f[0], f[4].toFloat(), face.colonRaise, 0f)
            assertEquals(f[0], f[5].toFloat(), face.pitch, 0f)
            assertEquals(f[0], f[6].toInt(), face.minWeight)
            assertEquals(f[0], f[7].toInt(), face.maxWeight)
            assertEquals(f[0], f[8] == "1", face.tabularLiningFigures)
        }
    }

    @Test
    fun everyFootprintAndColumnLandsOnThePreviewsRect() {
        val rects = records("R")
        val expected = GridClock.entries.sumOf { clock ->
            clock.footprints.sumOf { ClockGrid.COLUMNS - it.columns + 1 }
        }
        assertEquals(expected, rects.size)
        val rect = GridRect()
        for (r in rects) {
            val clock = clock(r[0])
            clock.rect(Footprint.parse(r[1])!!, r[2].toInt(), rect)
            val name = r.take(3).joinToString(" ")
            assertEquals(name, r[3].toFloat(), rect.x, EPSILON)
            assertEquals(name, r[4].toFloat(), rect.y, EPSILON)
            assertEquals(name, r[5].toFloat(), rect.width, EPSILON)
            assertEquals(name, r[6].toFloat(), rect.height, EPSILON)
        }
    }

    @Test
    fun everyFontClockLaysOutItsTextLikeThePreview() {
        val lines = GridClockReference.lines
        val layout = GridClockLayout(measurer)
        val texts = GridTexts()
        val rect = GridRect()
        var cases = 0
        var i = 0
        while (i < lines.size) {
            if (!lines[i].startsWith("L ")) {
                i++
                continue
            }
            val l = lines[i].substring(2).split(' ')
            val expected = ArrayList<List<String>>()
            i++
            while (i < lines.size && lines[i].startsWith("T ")) {
                expected.add(lines[i].substring(2).split('|'))
                i++
            }
            val clock = clock(l[0])
            val time = l[5]
            texts.setTime(time.substring(0, 2), time.substring(2))
            texts.setDate(DATE, DAY, MONTH_DAY)
            texts.setInfo(if (l[6] == "1") INFO else null)
            clock.rect(Footprint.parse(l[1])!!, l[2].toInt(), rect)
            layout.layout(clock, rect, typeface(l[3]), l[4].toInt(), texts)
            val name = l.joinToString(" ")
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
                assertEquals(what, e[4] == "1", run.tabular)
                assertEquals(what, e[5].toFloat(), run.letterSpacing, EPSILON)
                assertEquals(what, e[6] == "1", run.secondary)
                assertEquals(what, e[7].toFloat(), run.x, EPSILON)
                assertEquals(what, e[8].toFloat(), run.baseline, EPSILON)
            }
            cases++
        }
        val fontClocks = GridClock.entries.filter { it.family != GridFamily.STRETCH }
        val expectedCases = fontClocks.sumOf { clock ->
            clock.family.typefaces.size * 2 *
                clock.footprints.sumOf { ClockGrid.COLUMNS - it.columns + 1 }
        }
        assertEquals(expectedCases, cases)
    }

    @Test
    fun weightFollowsThePreviewsClampsAndItsAlwaysOnRule() {
        val weights = records("W")
        assertTrue(weights.isNotEmpty())
        for (w in weights) {
            val face = typeface(w[1])
            val chosen = w[2].toInt()
            val dozing = w[3] == "1"
            assertEquals(w.joinToString(" "), w[4].toInt(),
                face.clampWeight(clock(w[0]).weightFor(chosen, face, dozing)))
        }
    }

    @Test
    fun theSpringFollowsThePreview() {
        val springs = records("S")
        assertTrue(springs.isNotEmpty())
        for (s in springs) {
            assertEquals(s.joinToString(" "), s[2].toFloat(),
                GridSpring.progress(s[1].toFloat(), s[0].toFloat()), 1e-5f)
        }
        assertEquals(0.7f, GridSpring.RESIZE_SECONDS, 0f)
        assertEquals(0.5f, GridSpring.MOVE_SECONDS, 0f)
    }

    @Test
    fun theGridScalesFromThePhoneItWasDrawnFor() {
        val phone = ClockGrid.forWidth(360f)
        assertEquals(82f, cellOf(phone), EPSILON)
        assertEquals(16f, phone.left, EPSILON)
        assertEquals(66f, phone.top, EPSILON)
        val buckets = listOf(Triple(393f, 89.52f, 72.05f), Triple(411f, 93.62f, 75.35f))
        for ((width, cell, top) in buckets) {
            val grid = ClockGrid.forWidth(width)
            assertEquals(cell, cellOf(grid), 0.01f)
            assertEquals(top, grid.top, 0.01f)
            assertEquals(width, grid.left * 2 + ClockGrid.COLUMNS * cellOf(grid), EPSILON)
        }
        val small = ClockGrid.forWidth(320f)
        assertEquals(82f * 320f / 360f, cellOf(small), EPSILON)
    }

    @Test
    fun aWideOrTurnedScreenKeepsThePortraitGridCentred() {
        val turned = ClockGrid.forWidth(891f, 411f)
        assertEquals(cellOf(ClockGrid.forWidth(411f)), cellOf(turned), EPSILON)
        assertEquals((891f - ClockGrid.COLUMNS * cellOf(turned)) / 2f, turned.left, EPSILON)
        val tablet = ClockGrid.forWidth(800f, 1280f)
        val widest = ClockGrid.forWidth(ClockGrid.WIDEST_PORTRAIT_PHONE)
        assertEquals(cellOf(widest), cellOf(tablet), EPSILON)
        assertEquals((800f - ClockGrid.COLUMNS * cellOf(widest)) / 2f, tablet.left, EPSILON)
        assertEquals(widest.top, tablet.top, EPSILON)
    }

    @Test
    fun aMissingOrBrokenLookFallsBackToTheClocksDefaults() {
        for (clock in GridClock.entries) {
            for (bad in listOf(null, "", "x", "4x", "9x9", "1x1", "4x4x4", "ax4")) {
                if (clock.footprints.any { sizeId(it) == bad }) continue
                assertEquals(clock.footprint, clock.footprintOr(bad))
            }
            for (footprint in clock.footprints) {
                assertEquals(footprint, clock.footprintOr(sizeId(footprint)))
                val last = ClockGrid.COLUMNS - footprint.columns
                assertEquals(clock.column.coerceAtMost(last), clock.columnFor(footprint, null))
                assertEquals(0, clock.columnFor(footprint, -3))
                assertEquals(last, clock.columnFor(footprint, 9))
            }
            assertEquals(clock.typeface, clock.typefaceOr(null))
            assertEquals(clock.typeface, clock.typefaceOr("comic"))
            for (face in GridTypeface.entries) {
                val expected = if (face in clock.family.typefaces) face else clock.typeface
                assertEquals(expected, clock.typefaceOr(face.id))
            }
        }
    }

    @Test
    fun givingWayDropsToTheTallestShorterFootprintOfTheSameWidth() {
        assertEquals(Footprint(4, 3), GridClock.TOWER.shorterThan(Footprint(4, 4)))
        assertEquals(Footprint(3, 3), GridClock.BLOCK.shorterThan(Footprint(3, 4)))
        assertEquals(Footprint(2, 5), GridClock.COLUMN.shorterThan(Footprint(2, 6)))
        assertEquals(Footprint(3, 5), GridClock.PILLAR.shorterThan(Footprint(3, 6)))
        assertEquals(Footprint(2, 4), GridClock.STAGGER.shorterThan(Footprint(2, 5)))
        assertEquals(Footprint(4, 5), GridClock.GALA.shorterThan(Footprint(4, 6)))
        assertNull(GridClock.TOWER.shorterThan(Footprint(4, 2)))
        assertNull(GridClock.TOWER.shorterThan(Footprint(3, 2)))
        assertNull(GridClock.PILLAR.shorterThan(Footprint(3, 5)))
        assertNull(GridClock.GALA.shorterThan(Footprint(4, 4)))
        assertNull(GridClock.MARQUEE.shorterThan(Footprint(4, 2)))
    }

    @Test
    fun aClockWithoutAnInfoLineDrawsNone() {
        val layout = GridClockLayout(measurer)
        val texts = GridTexts()
        texts.setTime("10", "08")
        texts.setDate(DATE, DAY, MONTH_DAY)
        val rect = GridRect()
        for (clock in GridClock.entries.filter { it.family != GridFamily.STRETCH }) {
            clock.rect(clock.footprint, clock.column, rect)
            texts.setInfo(null)
            layout.layout(clock, rect, clock.typeface, clock.weight, texts)
            for (n in 0 until layout.count) assertTrue(layout.runs[n].text != INFO)
            assertTrue(texts.setInfo(INFO))
            assertTrue(!texts.setInfo(INFO))
        }
    }

    private fun cellOf(grid: ClockGrid): Float = ClockGrid.CELL * grid.scale

    private fun advanceOf(ch: Char): Float = when {
        ch.isDigit() -> 0.6f
        ch == ':' -> 0.28f
        ch == '/' -> 0.38f
        ch == ' ' -> 0.26f
        ch == ',' -> 0.25f
        else -> 0.52f
    }

    private companion object {
        const val EPSILON = 2e-3f
        const val DATE = "Sat, Nov 28"
        const val DAY = "Sat"
        const val MONTH_DAY = "11/28"
        const val INFO = "12 days to go"
    }
}
