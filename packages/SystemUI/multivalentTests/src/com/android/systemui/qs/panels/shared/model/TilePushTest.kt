/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.shared.model

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class TilePushTest : SysuiTestCase() {
    private val metrics = TileMetrics(cellWidth = 100f, cellHeight = 100f, gapX = 20f, gapY = 20f)

    @Test
    fun snap_slotTheGhostMostlyCovers() {
        val layout = mapOf("a" to at(0, 0), "b" to at(1, 0), "c" to at(0, 1))

        val target = metrics.snapTile(layout, ghost(130f, 125f), TileCells(1, 1), 4, 4)

        assertThat(target).isEqualTo(at(1, 1))
    }

    @Test
    fun snap_twoSlotsOverHalf_mostCoveredWins() {
        val layout = mapOf("a" to at(0, 0))

        val target = metrics.snapTile(layout, ghost(170f, 0f, 2), TileCells(2, 1), 4, 4)

        assertThat(target).isEqualTo(at(1, 0, columns = 2))
    }

    @Test
    fun snap_noSlotHalfCovered_nearestEdge() {
        val layout = mapOf("a" to at(0, 0))
        val tile = TileCells(1, 1)

        assertThat(metrics.snapTile(layout, ghost(-300f, -500f), tile, 4, 4)).isEqualTo(at(0, 0))
        assertThat(metrics.snapTile(layout, ghost(900f, 10f), tile, 4, 4)).isEqualTo(at(3, 0))
    }

    @Test
    fun snap_underTheTiles_doesNotFloat() {
        val layout = mapOf("a" to at(0, 0), "b" to at(0, 1))

        val target = metrics.snapTile(layout, ghost(0f, 365f), TileCells(1, 1), 4, Int.MAX_VALUE)

        assertThat(target).isEqualTo(at(0, 2))
    }

    @Test
    fun snap_staysOnThePage() {
        val layout = mapOf("a" to at(0, 0), "b" to at(1, 1))

        val target = metrics.snapTile(layout, ghost(0f, 365f), TileCells(1, 1), 4, 2)

        assertThat(target).isEqualTo(at(0, 1))
    }

    @Test
    fun push_right() {
        val pushed = pushTiles(mapOf("a" to at(1, 0)), at(1, 0), PushDirection.RIGHT, 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(2, 0)))
    }

    @Test
    fun push_left() {
        val pushed = pushTiles(mapOf("a" to at(2, 0)), at(1, 0, 2), PushDirection.LEFT, 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(0, 0)))
    }

    @Test
    fun push_down() {
        val pushed = pushTiles(mapOf("a" to at(0, 0, 2)), at(1, 0), PushDirection.DOWN, 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(0, 1, 2)))
    }

    @Test
    fun push_up() {
        val pushed = pushTiles(mapOf("a" to at(0, 1)), at(0, 1), PushDirection.UP, 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(0, 0)))
    }

    @Test
    fun push_movesJustClearOfTheTile() {
        val pushed = pushTiles(mapOf("a" to at(0, 0, 2)), at(0, 0), PushDirection.RIGHT, 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(1, 0, 2)))
    }

    @Test
    fun push_twoNeighbours_stayInOrder() {
        val layout = mapOf("a" to at(1, 0), "b" to at(2, 0))

        val pushed = pushTiles(layout, at(1, 0, 2), PushDirection.RIGHT, 5, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(3, 0), "b" to at(4, 0)))
    }

    @Test
    fun push_chain() {
        val layout = mapOf("a" to at(0, 0), "b" to at(1, 0), "c" to at(2, 0))

        val pushed = pushTiles(layout, at(0, 0), PushDirection.RIGHT, 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(1, 0), "b" to at(2, 0), "c" to at(3, 0)))
    }

    @Test
    fun push_chain_takesTilesInThePathToo() {
        val layout = mapOf("tall" to at(0, 0, rows = 2), "a" to at(1, 1))

        val pushed = pushTiles(layout, at(0, 0, 3), PushDirection.RIGHT, 5, 4)

        assertThat(pushed).isEqualTo(mapOf("tall" to at(3, 0, rows = 2), "a" to at(4, 1)))
    }

    @Test
    fun push_chainOfFifty_moves_chainOfFiftyOne_isBlocked() {
        fun stack(count: Int) = (0 until count).associate { "t$it" to at(0, it) }

        val fifty = pushTiles(stack(50), at(0, 0), PushDirection.DOWN, 1, Int.MAX_VALUE)
        val fiftyOne = pushTiles(stack(51), at(0, 0), PushDirection.DOWN, 1, Int.MAX_VALUE)

        assertThat(fifty).isEqualTo((0 until 50).associate { "t$it" to at(0, it + 1) })
        assertThat(fiftyOne).isNull()
    }

    @Test
    fun push_sidewaysBlocked_triesUpBeforeDown() {
        val row = mapOf("a" to at(0, 1), "b" to at(1, 1), "c" to at(2, 1), "d" to at(3, 1))

        val pushed = pushTiles(row, at(0, 1), PushDirection.RIGHT, 4, 3)

        assertThat(pushed).isEqualTo(row + ("a" to at(0, 0)))
    }

    @Test
    fun push_verticalBlocked_doesNotTrySideways() {
        val layout = mapOf("a" to at(0, 0), "b" to at(0, 1))

        assertThat(pushTiles(layout, at(0, 0), PushDirection.DOWN, 4, 2)).isNull()
    }

    @Test
    fun push_noRoom_isBlocked() {
        val row = mapOf("a" to at(0, 0), "b" to at(1, 0), "c" to at(2, 0), "d" to at(3, 0))

        assertThat(pushTiles(row, at(1, 0), PushDirection.RIGHT, 4, 1)).isNull()
        assertThat(pushTiles(row, at(3, 0, 2), PushDirection.RIGHT, 4, 4)).isNull()
    }

    @Test
    fun push_nothingInTheWay_keepsTheLayout() {
        val layout = mapOf("a" to at(0, 0))

        assertThat(pushTiles(layout, at(2, 0), PushDirection.LEFT, 4, 4)).isEqualTo(layout)
    }

    @Test
    fun drag_neighbourAheadOfTheFinger_isPushedOn() {
        val layout = mapOf("a" to at(1, 0))

        val pushed = metrics.dragTile(layout, at(0, 0), at(1, 0), ghost(110f, 0f), 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(2, 0)))
    }

    @Test
    fun drag_neighbourBehindTheFinger_flipsSideways() {
        val layout = mapOf("a" to at(1, 0))

        val pushed = metrics.dragTile(layout, at(0, 0), at(1, 0), ghost(130f, 0f), 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(0, 0)))
    }

    @Test
    fun drag_neighbourBehindTheFinger_flipsUpright() {
        val layout = mapOf("a" to at(0, 1))

        val pushed = metrics.dragTile(layout, at(0, 0), at(0, 1), ghost(0f, 130f), 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(0, 0)))
    }

    @Test
    fun drag_moveAngle_picksTheDirection() {
        val below = mapOf("a" to at(1, 2))
        val beside = mapOf("a" to at(2, 1))

        val steep = metrics.dragTile(below, at(0, 0), at(1, 2), ghost(120f, 230f), 4, 4)
        val flat = metrics.dragTile(beside, at(0, 0), at(2, 1), ghost(230f, 120f), 4, 4)

        assertThat(steep).isEqualTo(mapOf("a" to at(1, 3)))
        assertThat(flat).isEqualTo(mapOf("a" to at(3, 1)))
    }

    @Test
    fun drag_fromAnotherPage_pushesAwayFromTheFinger() {
        val layout = mapOf("a" to at(1, 1))

        val pushed = metrics.dragTile(layout, null, at(1, 1), ghost(120f, 100f), 4, 4)

        assertThat(pushed).isEqualTo(mapOf("a" to at(1, 2)))
    }

    @Test
    fun drop_closesEmptiedRows_keepsHoles() {
        val places = mapOf("a" to at(0, 0), "b" to at(1, 0), "m" to at(0, 1), "c" to at(0, 2))
        val page = listOf("a", "b", "m")

        val dropped = placePage(places, page, pageLayout(places, page) + ("m" to at(3, 0)))

        assertThat(dropped)
            .isEqualTo(mapOf("a" to at(0, 0), "b" to at(1, 0), "m" to at(3, 0), "c" to at(0, 1)))
    }

    @Test
    fun drop_growingPage_movesLaterPagesDown() {
        val places = mapOf("a" to at(0, 0), "b" to at(0, 1), "c" to at(0, 2), "m" to at(1, 2))
        val layout = mapOf("a" to at(0, 0), "m" to at(0, 1), "b" to at(0, 2))

        val dropped = placePage(places, listOf("a", "b"), layout)

        assertThat(pageLayout(places, listOf("c", "m")))
            .isEqualTo(mapOf("c" to at(0, 0), "m" to at(1, 0)))
        assertThat(dropped)
            .isEqualTo(mapOf("a" to at(0, 0), "m" to at(0, 1), "b" to at(0, 2), "c" to at(0, 3)))
    }

    @Test
    fun resize_wider_pushesNeighbours() {
        val layout = mapOf("a" to at(0, 0), "b" to at(1, 0))

        val resized = resizeTile(layout, "a", TileCells(2, 1), 4, 4)

        assertThat(resized).isEqualTo(mapOf("a" to at(0, 0, 2), "b" to at(2, 0)))
    }

    @Test
    fun resize_taller_pushesNeighboursDown() {
        val layout = mapOf("a" to at(0, 0), "b" to at(0, 1), "c" to at(1, 1))

        val resized = resizeTile(layout, "a", TileCells(1, 2), 4, 4)

        assertThat(resized)
            .isEqualTo(mapOf("a" to at(0, 0, rows = 2), "b" to at(0, 2), "c" to at(1, 1)))
    }

    @Test
    fun resize_noRoom_isRefused() {
        val row = mapOf("a" to at(0, 0), "b" to at(1, 0), "c" to at(2, 0), "d" to at(3, 0))

        assertThat(resizeTile(row, "a", TileCells(2, 1), 4, 1)).isNull()
        assertThat(resizeTile(mapOf("a" to at(3, 0)), "a", TileCells(2, 1), 4, 4)).isNull()
    }

    @Test
    fun resize_smaller_closesFreedRows() {
        val layout = mapOf("a" to at(0, 0, rows = 2), "b" to at(0, 2))

        val resized = resizeTile(layout, "a", TileCells(1, 1), 4, 4)

        assertThat(resized).isEqualTo(mapOf("a" to at(0, 0), "b" to at(0, 1)))
    }

    @Test
    fun landscape_packsInTileOrderOnEveryColumn() {
        val cells = List(8) { TileCells(1, 1) }
        val slots = List(8) { TileSlot(it % 2, it / 2) }

        val bySlots = placeTiles(cells, slots, 8)
        val packed = paginateTiles(cells, 8, 2).map { page -> packTiles(page.map { cells[it] }, 8) }

        assertThat(bySlots.maxOf { it.column }).isEqualTo(1)
        assertThat(packed).isEqualTo(listOf(List(8) { at(it, 0) }))
    }

    @Test
    fun landscape_reorder_keepsThePortraitLayout() {
        val slots =
            mapOf(
                "a" to TileSlot(0, 0),
                "b" to TileSlot(2, 0),
                "c" to TileSlot(0, 1),
                "d" to TileSlot(3, 1),
                "e" to TileSlot(1, 2),
            )
        val cells = mapOf("a" to TileCells(2, 1))

        val before = layout(listOf("a", "b", "c", "d", "e"), slots, cells)
        val after = layout(listOf("e", "c", "a", "d", "b"), slots, cells)

        assertThat(before["a"]).isEqualTo(at(0, 0, 2))
        assertThat(after).isEqualTo(before)
    }

    @Test
    fun landscape_newTile_takesTheFirstFreeCellInPortrait() {
        val slots = mapOf("a" to TileSlot(0, 0), "b" to TileSlot(2, 0), "c" to TileSlot(0, 1))
        val cells = mapOf("c" to TileCells(2, 1))

        val before = layout(listOf("a", "b", "c"), slots, cells)
        val after = layout(listOf("a", "b", "c", "n"), slots, cells)

        assertThat(after).isEqualTo(before + ("n" to at(1, 0)))
    }

    @Test
    fun landscape_reAddedTile_goesBackToItsCell() {
        val slots = mapOf("a" to TileSlot(0, 0), "b" to TileSlot(1, 0), "x" to TileSlot(3, 1))

        val removed = layout(listOf("a", "b"), slots)
        val back = layout(listOf("a", "b", "x"), slots)

        assertThat(removed).isEqualTo(mapOf("a" to at(0, 0), "b" to at(1, 0)))
        assertThat(back).isEqualTo(removed + ("x" to at(3, 1)))
    }

    @Test
    fun landscape_reAddedTile_onTakenCells_takesTheFirstFreeCell() {
        val slots =
            mapOf(
                "a" to TileSlot(0, 0),
                "b" to TileSlot(1, 0),
                "n" to TileSlot(3, 1),
                "x" to TileSlot(3, 1),
            )

        val back = layout(listOf("a", "b", "n", "x"), slots)

        assertThat(back)
            .isEqualTo(mapOf("a" to at(0, 0), "b" to at(1, 0), "n" to at(3, 1), "x" to at(2, 0)))
    }

    @Test
    fun landscape_removedTile_closesItsRow_undoRestoresIt() {
        val slots =
            mapOf(
                "a" to TileSlot(0, 0),
                "b" to TileSlot(1, 0),
                "c" to TileSlot(0, 1),
                "d" to TileSlot(2, 2),
            )

        val removed = layout(listOf("a", "b", "d"), slots)
        val undone = layout(listOf("a", "b", "c", "d"), slots)

        assertThat(removed).isEqualTo(mapOf("a" to at(0, 0), "b" to at(1, 0), "d" to at(2, 1)))
        assertThat(undone)
            .isEqualTo(mapOf("a" to at(0, 0), "b" to at(1, 0), "c" to at(0, 1), "d" to at(2, 2)))
    }

    @Test
    fun landscape_resize_keepsEverySlot() {
        val tweaks =
            QsTweaks(freePlacement = true)
                .withSlots(mapOf("a" to TileSlot(0, 0), "b" to TileSlot(1, 0)))

        val wider = tweaks.withTile("a") { it.copy(columns = 2) }
        val shown = layout(listOf("a", "b"), slotsOf(wider), mapOf("a" to TileCells(2, 1)))

        assertThat(slotsOf(wider)).isEqualTo(slotsOf(tweaks))
        assertThat(shown).isEqualTo(mapOf("a" to at(0, 0, 2), "b" to at(2, 0)))
    }

    @Test
    fun landscape_switchOn_portraitPacksInTileOrder() {
        val cells = listOf(TileCells(2, 2), TileCells(1, 1), TileCells(4, 1), TileCells(1, 1))

        val shown = placeTiles(cells, cells.map { null }, 4)

        assertThat(shown).isEqualTo(packTiles(cells, 4))
    }

    @Test
    fun portrait_fewerColumns_stillClampsTheSlots() {
        val slots = mapOf("a" to TileSlot(3, 0), "b" to TileSlot(0, 0))

        val shown = layout(listOf("a", "b"), slots, columns = 3)

        assertThat(shown).isEqualTo(mapOf("a" to at(2, 0), "b" to at(0, 0)))
    }

    private fun layout(
        order: List<String>,
        slots: Map<String, TileSlot>,
        cells: Map<String, TileCells> = emptyMap(),
        columns: Int = 4,
    ): Map<String, TilePlacement> {
        val places =
            placeTiles(order.map { cells[it] ?: TileCells(1, 1) }, order.map { slots[it] }, columns)
        return order.zip(places).toMap()
    }

    private fun slotsOf(tweaks: QsTweaks): Map<String, TileSlot> =
        tweaks.tiles.mapNotNull { (spec, tile) -> tile.slot?.let { spec to it } }.toMap()

    private fun at(column: Int, row: Int, columns: Int = 1, rows: Int = 1) =
        TilePlacement(column, row, columns, rows)

    private fun ghost(left: Float, top: Float, columns: Int = 1, rows: Int = 1) =
        TileGhost(left, top, left + columns * 120f - 20f, top + rows * 120f - 20f)
}
