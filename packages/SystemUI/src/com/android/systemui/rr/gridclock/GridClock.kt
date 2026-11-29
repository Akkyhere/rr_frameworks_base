/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.gridclock

enum class GridTypeface(
    val id: String,
    val capHeight: Float = 0f,
    val tallness: Float = 1f,
    val colonRaise: Float = 0f,
    val pitch: Float = 0f,
    val minWeight: Int = 100,
    val maxWeight: Int = 900,
    val tabularLiningFigures: Boolean = false,
    val opticalSize: Boolean = false,
) {
    SANS("sans", capHeight = 0.725f, colonRaise = 0.07f, opticalSize = true),
    ROUNDED("rounded", capHeight = 0.725f, colonRaise = 0.07f, opticalSize = true),
    STENCIL("stencil", capHeight = 0.8f, tallness = 1.2f, colonRaise = 0.03f),
    SERIF("serif", capHeight = 0.72f, colonRaise = 0.1f),
    SLAB("slab", capHeight = 0.72f, colonRaise = 0.08f),
    PLAYFAIR(
        "playfair", capHeight = 0.585f, colonRaise = 0.04f, pitch = 0.99f, minWeight = 300,
        tabularLiningFigures = true,
    ),
    BODONI(
        "bodoni", capHeight = 0.765f, colonRaise = 0.04f, pitch = 0.91f, minWeight = 400,
        tabularLiningFigures = true,
    ),
    ROUND("round"),
    SQUARE("square");

    fun clampWeight(weight: Int): Int = weight.coerceIn(minWeight, maxWeight)
}

enum class GridFamily(val typefaces: List<GridTypeface>) {
    STRETCH(listOf(GridTypeface.ROUND, GridTypeface.SQUARE)),
    CLASSIC(
        listOf(
            GridTypeface.SANS, GridTypeface.ROUNDED, GridTypeface.STENCIL, GridTypeface.SERIF,
            GridTypeface.SLAB,
        )
    ),
    CONTRAST(listOf(GridTypeface.PLAYFAIR, GridTypeface.BODONI)),
}

data class Footprint(val columns: Int, val rows: Int) {
    companion object {
        fun parse(id: String?): Footprint? {
            val parts = id?.split('x') ?: return null
            if (parts.size != 2) return null
            val columns = parts[0].toIntOrNull() ?: return null
            val rows = parts[1].toIntOrNull() ?: return null
            return Footprint(columns, rows)
        }
    }
}

enum class GridClock(
    val id: String,
    val family: GridFamily,
    sizes: String,
    defaultSize: String,
    val typeface: GridTypeface,
    val weight: Int,
    val row: Int = 0,
    val column: Int = 0,
) {
    TOWER("tower", GridFamily.STRETCH, STRETCH_WIDE, "4x4", GridTypeface.ROUND, 850),
    PILLAR("pillar", GridFamily.STRETCH, STRETCH_TALL, "2x4", GridTypeface.ROUND, 850),
    STAGGER("stagger", GridFamily.STRETCH, STRETCH_TALL, "2x5", GridTypeface.ROUND, 850),
    BLOCK("block", GridFamily.STRETCH, STRETCH_WIDE, "4x4", GridTypeface.SQUARE, 850),
    MARQUEE("marquee", GridFamily.CLASSIC, "4x2", "4x2", GridTypeface.SANS, 600),
    LEDGER("ledger", GridFamily.CLASSIC, "3x2", "3x2", GridTypeface.SANS, 500),
    STACK("stack", GridFamily.CLASSIC, "2x3", "2x3", GridTypeface.SANS, 500),
    TICKER("ticker", GridFamily.CLASSIC, "4x1", "4x1", GridTypeface.STENCIL, 500),
    CARD("card", GridFamily.CLASSIC, "2x2", "2x2", GridTypeface.STENCIL, 500),
    GALA("gala", GridFamily.CONTRAST, "4x4 4x5 4x6", "4x4", GridTypeface.PLAYFAIR, 850, row = 1),
    COLUMN(
        "column", GridFamily.CONTRAST, "2x4 2x5 2x6", "2x6", GridTypeface.PLAYFAIR, 850,
        column = 1,
    );

    val footprints: List<Footprint> = sizes.split(' ').map { Footprint.parse(it)!! }
    val footprint: Footprint = Footprint.parse(defaultSize)!!

    fun footprintOr(id: String?): Footprint =
        Footprint.parse(id)?.takeIf { it in footprints } ?: footprint

    fun shorterThan(footprint: Footprint): Footprint? =
        footprints.filter { it.columns == footprint.columns && it.rows < footprint.rows }
            .maxByOrNull { it.rows }

    fun columnFor(footprint: Footprint, column: Int?): Int =
        (column ?: this.column).coerceIn(0, ClockGrid.COLUMNS - footprint.columns)

    fun typefaceOr(id: String?): GridTypeface =
        family.typefaces.firstOrNull { it.id == id } ?: typeface

    fun weightFor(chosen: Int, typeface: GridTypeface, dozing: Boolean): Int {
        val weight = typeface.clampWeight(if (chosen > 0) chosen else weight)
        return if (dozing) maxOf(MIN_WEIGHT, weight - ALWAYS_ON_THINNER) else weight
    }

    fun rect(footprint: Footprint, column: Int, out: GridRect): GridRect {
        val col = column.coerceIn(0, ClockGrid.COLUMNS - footprint.columns)
        return out.set(
            ClockGrid.SIDE_MARGIN + col * ClockGrid.CELL,
            ClockGrid.TOP_SPACE + row * ClockGrid.CELL,
            footprint.columns * ClockGrid.CELL,
            footprint.rows * ClockGrid.CELL,
        )
    }

    companion object {
        const val MIN_WEIGHT = 100
        const val ALWAYS_ON_THINNER = 200
        const val ALWAYS_ON_OPACITY = 0.7f
        const val SECONDARY_OPACITY = 0.64f
    }
}

private const val STRETCH_WIDE = "4x2 4x3 4x4 4x5 4x6 3x2 3x3 3x4"
private const val STRETCH_TALL = "2x4 2x5 2x6 3x5 3x6 4x5 4x6"
