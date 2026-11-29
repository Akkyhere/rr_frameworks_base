/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class WorkbenchLayoutTest : SysuiTestCase() {

    private fun layout(
        apps: Int,
        side: WorkbenchSide,
        focused: Int = WorkbenchLayout.NO_FOCUS,
        insets: WorkbenchInsets = WorkbenchInsets.NONE,
    ): WorkbenchLayout = WorkbenchLayout.of(WIDTH, HEIGHT, insets, apps, side, focused)

    private fun turned(
        side: WorkbenchSide,
        focused: Int = WorkbenchLayout.NO_FOCUS,
        insets: WorkbenchInsets = WorkbenchInsets.NONE,
    ): WorkbenchLayout = WorkbenchLayout.of(HEIGHT, WIDTH, insets, 5, side, focused)

    private fun kinds(apps: Int): List<WorkbenchWindow.Kind> =
        listOf(WorkbenchWindow.Kind.MAIN) + List(apps - 1) { WorkbenchWindow.Kind.SMALL } +
            if (apps < WorkbenchLayout.MAX_APPS) listOf(WorkbenchWindow.Kind.ADD) else emptyList()

    private fun assertPoint(
        name: String, x: Float, y: Float, point: WorkbenchPoint, tolerance: Float = TOLERANCE,
    ) {
        assertEquals("$name x", x, point.x, tolerance)
        assertEquals("$name y", y, point.y, tolerance)
    }

    private fun assertQuad(name: String, expected: FloatArray, quad: WorkbenchQuad) {
        assertPoint("$name LT", expected[0], expected[1], quad.leftTop)
        assertPoint("$name RT", expected[2], expected[3], quad.rightTop)
        assertPoint("$name RB", expected[4], expected[5], quad.rightBottom)
        assertPoint("$name LB", expected[6], expected[7], quad.leftBottom)
    }

    private fun assertRect(
        name: String, x: Float, y: Float, width: Float, height: Float, rect: WorkbenchRect,
    ) {
        assertEquals("$name x", x, rect.left, TOLERANCE)
        assertEquals("$name y", y, rect.top, TOLERANCE)
        assertEquals("$name width", width, rect.width, TOLERANCE)
        assertEquals("$name height", height, rect.height, TOLERANCE)
    }

    @Test
    fun theColumnPutsTwoToFiveAppsWhereOriginOsDoes() {
        val drawn = mapOf(2 to COLUMN_TWO, 3 to COLUMN_THREE, 4 to COLUMN_FOUR, 5 to COLUMN_FOUR)
        for ((apps, quads) in drawn) {
            val layout = layout(apps, WorkbenchSide.LEFT)
            assertEquals(kinds(apps), layout.windows.map { it.kind })
            assertEquals(quads.size, layout.strip.size)
            for ((i, window) in layout.strip.withIndex()) {
                assertEquals(i + 1, window.slot)
                assertQuad("$apps apps, slot ${i + 1}", quads[i], window.quad)
            }
        }
    }

    @Test
    fun theRowPutsTwoToFiveAppsWhereOriginOsDoes() {
        val two = layout(2, WorkbenchSide.TOP)
        assertEquals(kinds(2), two.windows.map { it.kind })
        for ((i, window) in two.strip.withIndex()) {
            assertQuad("2 apps, slot ${i + 1}", ROW_TWO[i], window.quad)
        }
        val three = layout(3, WorkbenchSide.TOP)
        assertEquals(kinds(3), three.windows.map { it.kind })
        for ((i, window) in three.strip.withIndex()) {
            val q = ROW_THREE[i]
            assertPoint("3 apps, slot ${i + 1} LT", q[0], q[1], window.quad.leftTop)
            assertPoint("3 apps, slot ${i + 1} RT", q[2], q[3], window.quad.rightTop)
        }
        for (apps in 4..5) {
            val layout = layout(apps, WorkbenchSide.TOP)
            assertEquals(kinds(apps), layout.windows.map { it.kind })
            for ((i, window) in layout.strip.withIndex()) {
                val x = ROW_FOUR_LEFTS[i]
                assertPoint("$apps apps, slot ${i + 1} LT", x, 50f, window.quad.leftTop)
                assertPoint("$apps apps, slot ${i + 1} RT", x + 74f, 50f, window.quad.rightTop)
            }
            assertPoint("$apps apps, slot 1 LB", 18.3f, 156.9f, layout.strip[0].quad.leftBottom)
            assertPoint("$apps apps, slot 1 RB", 89.4f, 156.9f, layout.strip[0].quad.rightBottom)
            assertPoint("$apps apps, slot 4 LB", 270.3f, 156.9f, layout.strip[3].quad.leftBottom)
            assertPoint("$apps apps, slot 4 RB", 341.4f, 156.9f, layout.strip[3].quad.rightBottom)
        }
    }

    @Test
    fun theThreeAppRowBottomIsOffOnlyByOriginOsPixelTruncation() {
        val three = layout(3, WorkbenchSide.TOP)
        for ((i, window) in three.strip.withIndex()) {
            val q = ROW_THREE[i]
            assertPoint("slot ${i + 1} RB", q[4], q[5], window.quad.rightBottom, TRUNCATED)
            assertPoint("slot ${i + 1} LB", q[6], q[7], window.quad.leftBottom, TRUNCATED)
        }
    }

    @Test
    fun theMainSitsWhereOriginOsPutsIt() {
        for (apps in 2..5) {
            val column = layout(apps, WorkbenchSide.LEFT)
            assertRect("column area", 80f, 50f, 268f, 700f, column.mainArea)
            assertRect("large main", 53.4f, 72.6f, 294.6f, 654.9f, column.main.flat)
            assertEquals(WorkbenchQuad.of(column.main.flat), column.main.quad)
            assertEquals(.8183f, column.main.scaleX, SCALE_TOLERANCE)
            assertEquals(column.main.scaleX, column.main.scaleY, 0f)
            assertEquals(14.7f, column.main.radiusX, RADIUS_TOLERANCE)
            assertEquals(14.6f, column.strip[0].flat.right - column.main.flat.left, TOLERANCE)
            assertTrue(column.strip.all { it.z < column.main.z })
            assertFalse(column.mainSmall)
            assertNull(column.resize)

            val row = layout(apps, WorkbenchSide.TOP)
            assertRect("row area", 12f, 168.9f, 336f, 589.1f, row.mainArea)
            assertRect("row main", 47.4f, 168.9f, 264.9f, 589.1f, row.main.flat)
            assertEquals(.7364f, row.main.scaleX, SCALE_TOLERANCE)
            val resize = row.resize!!
            assertEquals(1436f / REFERENCE_DENSITY, resize.width, TOLERANCE)
            assertEquals(2518f / REFERENCE_DENSITY, resize.height, TOLERANCE)
            val resized = WorkbenchLayout.of(WIDTH, HEIGHT, WorkbenchInsets.NONE, apps,
                WorkbenchSide.TOP, taskWidth = resize.width, taskHeight = resize.height)
            assertRect("resized main", 12f, 168.9f, 335.7f, 589.1f, resized.main.flat)
            assertEquals(.8189f, resized.main.scaleX, SCALE_TOLERANCE)
            assertEquals(14.7f, resized.main.radiusX, RADIUS_TOLERANCE)
            assertEquals(row.strip.map { it.quad }, resized.strip.map { it.quad })
        }
    }

    @Test
    fun smallWindowsCarryOriginOsSizeTiltAndRadius() {
        val column = layout(5, WorkbenchSide.LEFT)
        for (window in column.strip) {
            assertRect("column slot ${window.slot}", 12f, window.flat.top, 56f, 148f, window.flat)
            val inner = window.quad.rightBottom.y - window.quad.rightTop.y
            assertEquals(130.3f, inner, TOLERANCE)
            assertEquals(.8809f, inner / window.flat.height, RATIO_TOLERANCE)
            assertEquals(.156f, window.scaleX, SCALE_TOLERANCE)
            assertEquals(.185f, window.scaleY, SCALE_TOLERANCE)
            assertEquals(7.0f, window.radiusX, RADIUS_TOLERANCE)
            assertEquals(8.3f, window.radiusY, RADIUS_TOLERANCE)
        }
        assertEquals(161f, column.strip[1].flat.top - column.strip[0].flat.top, TOLERANCE)
        assertEquals(84.3f, column.strip[0].flat.top, TOLERANCE)
        assertEquals(631.4f, column.strip[3].flat.bottom - column.strip[0].flat.top, TOLERANCE)

        val row = layout(5, WorkbenchSide.TOP)
        for (window in row.strip) {
            assertRect("row slot ${window.slot}", window.flat.left, 50f, 74f, 106.9f, window.flat)
            val inner = window.quad.rightBottom.x - window.quad.leftBottom.x
            assertEquals(71.3f, inner, TOLERANCE)
            assertEquals(.9638f, inner / window.flat.width, RATIO_TOLERANCE)
        }
    }

    @Test
    fun theAddTileHasEightDpCornersOnScreen() {
        for (side in WorkbenchSide.entries) {
            for (apps in 2..4) {
                val add = layout(apps, side).strip.last()
                assertEquals(WorkbenchWindow.Kind.ADD, add.kind)
                assertEquals(8f, add.radiusX, 0f)
                assertEquals(8f, add.radiusY, 0f)
            }
        }
    }

    @Test
    fun theFlatRectAndTheBoundsFrameTheTiltedQuad() {
        val column = layout(5, WorkbenchSide.LEFT)
        val first = column.strip[0]
        assertEquals(first.flat.top, first.bounds.top, 0f)
        assertEquals(first.quad.rightBottom.y, first.bounds.bottom, 0f)
        assertRect("slot 1 bounds", 12f, 84.3f, 56f, 252.0f - 84.3f, first.bounds)
        val last = column.strip[3]
        assertEquals(last.quad.rightTop.y, last.bounds.top, 0f)
        assertEquals(last.flat.bottom, last.bounds.bottom, 0f)
        assertRect("slot 4 bounds", 12f, 547.7f, 56f, 715.7f - 547.7f, last.bounds)
        for (window in column.windows + layout(5, WorkbenchSide.TOP).windows) {
            assertEquals(window.flat.left, window.quad.leftTop.x, 0f)
            assertEquals(window.flat.top, window.quad.leftTop.y, 0f)
            assertTrue(window.bounds.left <= window.flat.left)
            assertTrue(window.bounds.right >= window.flat.right)
        }
    }

    @Test
    fun aFocusedSmallWindowShrinksTheMainBesideTheColumn() {
        for (apps in 4..5) {
            val rest = layout(apps, WorkbenchSide.LEFT)
            val held = layout(apps, WorkbenchSide.LEFT, focused = 1)
            assertTrue(held.mainSmall)
            assertRect("small main", 80f, 102.3f, 268f, 595.4f, held.main.flat)
            assertEquals(.7444f, held.main.scaleX, SCALE_TOLERANCE)
            assertEquals(13.4f, held.main.radiusX, RADIUS_TOLERANCE)
            assertEquals(12f, held.main.flat.left - held.strip[0].flat.right, TOLERANCE)
            assertPoint("slot 1 RT", 68f, 108.3f, held.strip[0].quad.rightTop)
            assertPoint("slot 1 RB", 68f, 244.9f, held.strip[0].quad.rightBottom)
            assertPoint("slot 4 RT", 68f, 554.6f, held.strip[3].quad.rightTop)
            assertPoint("slot 4 RB", 68f, 691.1f, held.strip[3].quad.rightBottom)
            for ((a, b) in held.strip.zip(rest.strip)) {
                assertEquals(b.quad.leftTop, a.quad.leftTop)
                assertEquals(b.quad.leftBottom, a.quad.leftBottom)
                val inner = a.quad.rightBottom.y - a.quad.rightTop.y
                assertEquals(136.6f, inner, TOLERANCE)
                assertEquals(.9233f, inner / a.flat.height, RATIO_TOLERANCE)
            }
            assertEquals(WorkbenchWindow.FOCUSED_Z, held.strip[0].z)
            assertTrue(held.strip.drop(1).all { it.z < held.strip[0].z })
            assertTrue(held.strip[0].z < held.main.z)
        }
    }

    @Test
    fun focusLeavesThePortraitRowAndItsMainAlone() {
        for (apps in 2..5) {
            val rest = layout(apps, WorkbenchSide.TOP)
            val held = layout(apps, WorkbenchSide.TOP, focused = apps - 1)
            assertFalse(held.mainSmall)
            assertEquals(rest.main.flat, held.main.flat)
            assertEquals(rest.strip.map { it.quad }, held.strip.map { it.quad })
            assertEquals(WorkbenchWindow.FOCUSED_Z, held.strip[apps - 2].z)
        }
    }

    @Test
    fun onlyThePortraitColumnAndTheLandscapeRowShrinkTheMain() {
        assertTrue(WorkbenchFocus.shrinksMain(WorkbenchSide.LEFT, false))
        assertFalse(WorkbenchFocus.shrinksMain(WorkbenchSide.TOP, false))
        assertTrue(WorkbenchFocus.shrinksMain(WorkbenchSide.TOP, true))
        assertFalse(WorkbenchFocus.shrinksMain(WorkbenchSide.LEFT, true))
    }

    @Test
    fun tappingASmallWindowSwapsItWithTheMain() {
        val apps = listOf("main", "a", "b", "c", "d")
        assertEquals(listOf("b", "a", "main", "c", "d"), WorkbenchFocus.swap(apps, 2))
        assertEquals(listOf("d", "a", "b", "c", "main"), WorkbenchFocus.swap(apps, 4))
        assertEquals(listOf("a", "main"), WorkbenchFocus.swap(listOf("main", "a"), 1))
    }

    @Test
    fun theMainStaysSmallUntilEveryHoldIsReleased() {
        val focus = WorkbenchFocus()
        assertEquals(WorkbenchLayout.NO_FOCUS, focus.focused)
        assertTrue(focus.hold(WorkbenchHold.POP_MENU, 2))
        assertFalse(focus.hold(WorkbenchHold.PIN_CONFIRM_DIALOG, 2))
        assertFalse(focus.release(WorkbenchHold.POP_MENU))
        assertEquals(2, focus.focused)
        assertTrue(focus.hold(WorkbenchHold.SLIDE_REMOVE, 3))
        assertEquals(3, focus.focused)
        assertTrue(focus.release(WorkbenchHold.SLIDE_REMOVE))
        assertEquals(2, focus.focused)
        assertTrue(focus.release(WorkbenchHold.PIN_CONFIRM_DIALOG))
        assertEquals(WorkbenchLayout.NO_FOCUS, focus.focused)
        assertFalse(focus.release(WorkbenchHold.DRAG_DROP))
        focus.hold(WorkbenchHold.POP_MENU, 1)
        focus.hold(WorkbenchHold.SORT_ITEM, 2)
        assertTrue(focus.hold(WorkbenchHold.POP_MENU, 3))
        assertEquals(3, focus.focused)
    }

    @Test
    fun barsTheMarginsAlreadyClearChangeNothing() {
        val bars = WorkbenchInsets(0f, 40f, 0f, 24f)
        for (side in WorkbenchSide.entries) {
            for (apps in 2..5) {
                val plain = layout(apps, side)
                val barred = layout(apps, side, insets = bars)
                assertEquals(plain.main.flat, barred.main.flat)
                assertEquals(plain.strip.map { it.quad }, barred.strip.map { it.quad })
            }
        }
        val deep = layout(5, WorkbenchSide.LEFT, insets = WorkbenchInsets(0f, 60f, 0f, 70f))
        assertEquals(60f, deep.mainArea.top, 0f)
        assertEquals(730f, deep.mainArea.bottom, 0f)
        assertRect("deep main", 53.2f, 67.4f, 294.8f, 655.1f, deep.main.flat)
        val column = layout(5, WorkbenchSide.LEFT)
        assertEquals(column.strip.map { it.quad }, deep.strip.map { it.quad })
        val nav = layout(5, WorkbenchSide.TOP, insets = WorkbenchInsets(0f, 0f, 0f, 48f))
        assertEquals(752f, nav.mainArea.bottom, 0f)
        assertEquals(106.2f, nav.strip[0].flat.height, TOLERANCE)
    }

    @Test
    fun aTurnedPhoneUsesTheLandscapeDimens() {
        val column = turned(WorkbenchSide.LEFT)
        assertTrue(column.landscape)
        assertEquals(kinds(5), column.windows.map { it.kind })
        for (window in column.strip) {
            assertRect("column slot ${window.slot}", 50f, window.flat.top, 107.1f, 74f, window.flat)
        }
        assertEquals(12.5f, column.strip[0].flat.top, TOLERANCE)
        assertPoint("column slot 1 RT", 157.1f, 18.6f, column.strip[0].quad.rightTop)
        assertPoint("column slot 1 RB", 157.1f, 89.9f, column.strip[0].quad.rightBottom)
        assertRect("column area", 169.1f, 18f, 588.9f, 324f, column.mainArea)
        assertRect("column main", 169.1f, 47.5f, 588.9f, 265f, column.main.flat)
        val focused = turned(WorkbenchSide.LEFT, focused = 1)
        assertFalse(focused.mainSmall)
        assertEquals(column.main.flat, focused.main.flat)
        val upright = WorkbenchLayout.of(HEIGHT, WIDTH, WorkbenchInsets.NONE, 5, WorkbenchSide.LEFT,
            taskWidth = WIDTH, taskHeight = HEIGHT)
        assertRect("upright main", 169.1f, 18f, 145.8f, 324f, upright.main.flat)
        val cutoutRight = turned(WorkbenchSide.LEFT, insets = WorkbenchInsets(0f, 0f, 30f, 0f))
        assertEquals(42f, cutoutRight.strip[0].flat.left, 0f)
        assertEquals(750f, cutoutRight.mainArea.right, 0f)

        val row = turned(WorkbenchSide.TOP)
        for (window in row.strip) {
            assertRect("row slot ${window.slot}", window.flat.left, 12f, 150.4f, 56f, window.flat)
        }
        assertEquals(79.7f, row.strip[0].flat.left, TOLERANCE)
        assertPoint("row slot 1 LB", 117.9f, 68f, row.strip[0].quad.leftBottom)
        assertPoint("row slot 1 RB", 250.4f, 68f, row.strip[0].quad.rightBottom)
        assertRect("row area", 50f, 80f, 700f, 262f, row.mainArea)
        assertRect("row main", 79.8f, 53.8f, 640.4f, 288.2f, row.main.flat)
        assertNull(row.resize)
        val held = turned(WorkbenchSide.TOP, focused = 1)
        assertTrue(held.mainSmall)
        assertRect("small row main", 108.9f, 80f, 582.2f, 262f, held.main.flat)
        assertPoint("small row slot 1 LB", 104.3f, 68f, held.strip[0].quad.leftBottom)
        assertPoint("small row slot 1 RB", 243.2f, 68f, held.strip[0].quad.rightBottom)
    }

    @Test
    fun springsFollowOriginOsDurationAndBounce() {
        val critical = listOf(.15f to 3652f, .25f to 1315f, .3f to 913f, .4f to 513.6f,
            .5f to 328.7f, .6f to 228.3f)
        for ((duration, stiffness) in critical) {
            val spring = WorkbenchSpring(duration, 0f)
            assertEquals(1f, spring.dampingRatio, 0f)
            assertEquals(stiffness, spring.stiffness, stiffness * 1e-3f)
        }
        for ((duration, stiffness) in listOf(.5f to 323.6f, .6f to 224.7f)) {
            val spring = WorkbenchSpring(duration, .25f)
            assertEquals(.8f, spring.dampingRatio, 1e-6f)
            assertEquals(stiffness, spring.stiffness, stiffness * 1e-3f)
        }
        assertEquals(listOf(0L, 20L, 40L, 50L, 60L), WorkbenchMotion.STAGGER)
        val springs = listOf(WorkbenchMotion.ENTER to .5f, WorkbenchMotion.SWITCH to .5f,
            WorkbenchMotion.MAIN_SIZE to .5f, WorkbenchMotion.RELAYOUT to .5f,
            WorkbenchMotion.EXIT to .5f, WorkbenchMotion.REMOVE to .25f,
            WorkbenchMotion.BACKDROP_IN to .3f, WorkbenchMotion.BACKDROP_OUT to .25f)
        for ((spring, duration) in springs) {
            assertEquals(duration, spring.duration, 0f)
            assertEquals(0f, spring.bounce, 0f)
        }
        assertEquals(.973f, WorkbenchMotion.PRESS_SCALE, 0f)
        assertEquals(.7f, WorkbenchMotion.REMOVE_SCALE, 0f)
    }

    private companion object {
        const val WIDTH = 360f
        const val HEIGHT = 800f
        const val TOLERANCE = .5f
        const val SCALE_TOLERANCE = 1e-3f
        const val RADIUS_TOLERANCE = .05f
        const val RATIO_TOLERANCE = 2e-4f
        const val REFERENCE_DENSITY = 3.5f
        const val TRUNCATED = 3f / REFERENCE_DENSITY

        val COLUMN_TWO = listOf(
            floatArrayOf(12f, 245.4f, 68f, 263.7f, 68f, 394.0f, 12f, 393.4f),
            floatArrayOf(12f, 406.6f, 68f, 405.7f, 68f, 536.0f, 12f, 554.6f),
        )
        val COLUMN_THREE = listOf(
            floatArrayOf(12f, 164.9f, 68f, 192.9f, 68f, 323.1f, 12f, 312.9f),
            floatArrayOf(12f, 326.0f, 68f, 334.6f, 68f, 464.9f, 12f, 474.0f),
            floatArrayOf(12f, 487.1f, 68f, 476.6f, 68f, 606.9f, 12f, 635.1f),
        )
        val COLUMN_FOUR = listOf(
            floatArrayOf(12f, 84.3f, 68f, 121.7f, 68f, 252.0f, 12f, 232.3f),
            floatArrayOf(12f, 245.4f, 68f, 263.7f, 68f, 394.0f, 12f, 393.4f),
            floatArrayOf(12f, 406.6f, 68f, 405.7f, 68f, 536.0f, 12f, 554.6f),
            floatArrayOf(12f, 567.7f, 68f, 547.7f, 68f, 678.0f, 12f, 715.7f),
        )
        val ROW_TWO = listOf(
            floatArrayOf(99.4f, 50f, 173.4f, 50f, 173.4f, 156.9f, 102.3f, 156.9f),
            floatArrayOf(186.6f, 50f, 260.6f, 50f, 257.4f, 156.9f, 186.3f, 156.9f),
        )
        val ROW_THREE = listOf(
            floatArrayOf(55.7f, 50f, 129.7f, 50f, 131.1f, 156.9f, 60.0f, 156.9f),
            floatArrayOf(142.9f, 50f, 216.9f, 50f, 215.1f, 156.9f, 144.0f, 156.9f),
            floatArrayOf(230.0f, 50f, 304.0f, 50f, 299.1f, 156.9f, 228.0f, 156.9f),
        )
        val ROW_FOUR_LEFTS = floatArrayOf(12.3f, 99.4f, 186.6f, 273.7f)
    }
}
