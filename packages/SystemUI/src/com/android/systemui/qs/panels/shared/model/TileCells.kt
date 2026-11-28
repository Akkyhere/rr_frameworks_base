/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.shared.model

/** The grid cells a tile takes. */
data class TileCells(val columns: Int, val rows: Int)

data class TileSlot(val column: Int, val row: Int)

/** Where a tile sits in the grid. */
data class TilePlacement(val column: Int, val row: Int, val columns: Int, val rows: Int)

/** Tracks the taken cells of a grid and finds the first free spot for a tile. */
private class CellGrid(private val columns: Int) {
    private val taken = ArrayList<BooleanArray>()

    fun place(tile: TileCells, maxRows: Int): TilePlacement? {
        var row = 0
        while (row + tile.rows <= maxRows) {
            for (column in 0..columns - tile.columns) {
                if (isFree(column, row, tile)) {
                    take(column, row, tile)
                    return TilePlacement(column, row, tile.columns, tile.rows)
                }
            }
            row++
        }
        return null
    }

    private fun isFree(column: Int, row: Int, tile: TileCells): Boolean {
        for (y in row until row + tile.rows) {
            val cells = taken.getOrNull(y) ?: return true
            for (x in column until column + tile.columns) {
                if (cells[x]) return false
            }
        }
        return true
    }

    private fun take(column: Int, row: Int, tile: TileCells) {
        while (taken.size < row + tile.rows) taken.add(BooleanArray(columns))
        for (y in row until row + tile.rows) {
            for (x in column until column + tile.columns) taken[y][x] = true
        }
    }
}

/** Places each tile in the first free spot, so smaller tiles fill the gaps next to bigger ones. */
fun packTiles(tiles: List<TileCells>, columns: Int): List<TilePlacement> {
    val grid = CellGrid(columns)
    return tiles.map { checkNotNull(grid.place(it, Int.MAX_VALUE)) }
}

fun List<TilePlacement>.isBeside(index: Int, other: Int): Boolean {
    val a = getOrNull(minOf(index, other)) ?: return false
    val b = getOrNull(maxOf(index, other)) ?: return false
    return a.row == b.row && a.rows == b.rows && a.column + a.columns == b.column
}

/** Splits [tiles] into pages of [rows] rows. The result holds the tile indexes of each page. */
fun paginateTiles(tiles: List<TileCells>, columns: Int, rows: Int): List<List<Int>> {
    if (tiles.isEmpty()) return emptyList()
    val pages = mutableListOf(mutableListOf<Int>())
    var grid = CellGrid(columns)
    tiles.forEachIndexed { index, tile ->
        val fitted = tile.copy(rows = tile.rows.coerceAtMost(rows))
        if (grid.place(fitted, rows) == null) {
            grid = CellGrid(columns)
            grid.place(fitted, rows)
            pages.add(mutableListOf())
        }
        pages.last().add(index)
    }
    return pages
}

/** The cells of the tile [spec], on a grid of [columns] columns. */
fun QsTweaks.cellsOf(
    spec: String,
    theme: QsStyle,
    isLarge: Boolean,
    largeSpan: Int,
    columns: Int,
): TileCells {
    val shape = shapeFrom ?: theme
    val module = QsModules[spec]
    if (module != null) return module.cellsIn(this, shape, columns)
    val long = TileCells(largeSpan.coerceAtMost(columns), 1)
    val own = tiles[spec]
    val auto =
        when {
            sizing == QsTileSizing.LONG -> long
            sizing == QsTileSizing.ICON -> TileCells(1, 1)
            !shape.uniformTiles && isLarge -> long
            else -> TileCells(1, 1)
        }
    return TileCells(
        (own?.columns ?: auto.columns).coerceIn(1, columns),
        (own?.rows ?: auto.rows).coerceAtLeast(1),
    )
}

/**
 * The tweaks after [spec]'s corner was dragged to [columns] by [rows] cells on a grid of
 * [gridColumns]. The player and the slider tiles keep their named sizes, so the nearest one is picked.
 */
fun QsTweaks.resized(
    spec: String,
    theme: QsStyle,
    columns: Int,
    rows: Int,
    gridColumns: Int,
): QsTweaks {
    val module = QsModules[spec]
    if (module != null) return module.resized(this, shapeFrom ?: theme, columns, rows, gridColumns)
    return withTile(spec) { it.copy(columns = columns, rows = rows.takeIf { r -> r > 1 }) }
}
