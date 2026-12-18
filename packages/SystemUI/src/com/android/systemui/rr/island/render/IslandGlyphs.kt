/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.PathParser

/**
 * The island's glyphs as paths on a 24 unit grid, stroked 2.2 units wide with round ends, so
 * they need no resources and look the same in System UI and in Remixer's preview.
 */
object IslandGlyphs {
    const val NONE = 0
    const val TIMER = 1
    const val BOLT = 2
    const val PHONE = 3
    const val TORCH = 4
    const val BELL = 5
    const val VIBRATE = 6
    const val BELL_OFF = 7
    const val CHECK = 8
    const val CLOSE = 9
    const val DOWNLOAD = 10
    const val TURN = 11
    const val MESSAGE = 12
    const val NOTE = 13
    const val HANG_UP = 14
    const val LOCK_BODY = 15
    const val LOCK_SHACKLE = 16
    const val STOPWATCH = 17
    const val SCREEN_RECORD = 18
    const val BUDS = 19
    const val HOTSPOT = 20
    const val VPN = 21
    const val NOW_PLAYING = 22
    const val CAST = 23
    const val LOW_BATTERY = 24
    const val DND = 25
    const val CLIPBOARD = 26
    const val PREVIOUS = 27
    const val NEXT = 28
    const val PLAY = 29
    const val PAUSE = 30
    const val SEND = 31
    const val CHEVRON = 32
    const val HEADPHONES = 33

    private const val STROKE = 2.2f

    private val DATA = arrayOf(
        "",
        "M10 2.5h4M12 2.5v3M12 21.5a8 8 0 1 0 0-16 8 8 0 0 0 0 16zM12 9.5v4l2.5 2",
        "M13.5 2 5 13.5h6L10 22l9-11.5h-6z",
        "M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2",
        "M7 2.5h10v3.5l-3 4v11.5h-4V10L7 6zM7 6h10M12 13.5v2.5",
        "M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 1.5h-15zM10 20.5a2 2 0 0 0 4 0",
        "M8.5 3.5h7A1.5 1.5 0 0 1 17 5v14a1.5 1.5 0 0 1-1.5 1.5h-7A1.5 1.5 0 0 1 7 19V5a1.5 1.5 0 0 1 1.5-1.5zM3.5 9v6M20.5 9v6",
        "M8.5 5.5A6 6 0 0 1 18 11v4M6 11v5.5L4.5 18H17M10 20.5a2 2 0 0 0 4 0M3 3l18 18",
        "M5 12.5l4.5 4.5L19 7.5",
        "M7 7l10 10M17 7 7 17",
        "M12 4v11M7 10l5 5 5-5M5 20h14",
        "M8 20v-6a4 4 0 0 1 4-4h7M15 6l4 4-4 4",
        "M4 5h16a1.5 1.5 0 0 1 1.5 1.5v9A1.5 1.5 0 0 1 20 17H9l-5 4v-4a1.5 1.5 0 0 1-1.5-1.5v-9A1.5 1.5 0 0 1 4 5z",
        "M9 18V5l12-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM21 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z",
        "M3 14c5-5 13-5 18 0l-2 3-4-1v-3a10 10 0 0 0-6 0v3l-4 1z",
        "M7 11h10a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-6a2 2 0 0 1 2-2z",
        "M8 11V7.5a4 4 0 0 1 8 0V11",
        "M9.5 2.5h5M12 2.5v2.5M18 6l1.8 1.8M12 21a7.5 7.5 0 1 0 0-15 7.5 7.5 0 0 0 0 15zM12 13.5V9.5",
        "M12 20a8 8 0 1 0 0-16 8 8 0 0 0 0 16zM12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
        "M4 14v-2a8 8 0 0 1 16 0v2M5 14h1.5a1.5 1.5 0 0 1 1.5 1.5v3A1.5 1.5 0 0 1 6.5 20H5a1.5 1.5 0 0 1-1.5-1.5v-3A1.5 1.5 0 0 1 5 14zM17.5 14H19a1.5 1.5 0 0 1 1.5 1.5v3A1.5 1.5 0 0 1 19 20h-1.5a1.5 1.5 0 0 1-1.5-1.5v-3a1.5 1.5 0 0 1 1.5-1.5z",
        "M12 13a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM8.5 15.2a5 5 0 0 1 0-7.4M15.5 7.8a5 5 0 0 1 0 7.4M5.8 18a8.8 8.8 0 0 1 0-13M18.2 5a8.8 8.8 0 0 1 0 13",
        "M12 3l7 3v5c0 4.5-3 8.4-7 10-4-1.6-7-5.5-7-10V6l7-3zM12 11a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM12 11v4",
        "M9 17.5V6l10-2v11.5M9 17.5a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0zM19 15.5a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0zM4 8.5v-3M6.5 7h-5",
        "M3 19a2 2 0 0 1 2 2M3 15a6 6 0 0 1 6 6M3 11a10 10 0 0 1 10 10M3 7V5.5A1.5 1.5 0 0 1 4.5 4h15A1.5 1.5 0 0 1 21 5.5v13a1.5 1.5 0 0 1-1.5 1.5H16",
        "M3 8.5A1.5 1.5 0 0 1 4.5 7h13A1.5 1.5 0 0 1 19 8.5v7a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 3 15.5zM21.5 10.5v3M11 10v2.5M11 14.8v.2",
        "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM8 12h8",
        "M9 4.5h6a1 1 0 0 1 1 1v1H8v-1a1 1 0 0 1 1-1zM8 5.5H6a1.5 1.5 0 0 0-1.5 1.5v12.5A1.5 1.5 0 0 0 6 21h12a1.5 1.5 0 0 0 1.5-1.5V7A1.5 1.5 0 0 0 18 5.5h-2M8.5 11.5h7M8.5 15.5h5",
        "M18 6 9 12l9 6zM6 6v12",
        "M6 6l9 6-9 6zM18 6v12",
        "M8 5.5v13l10.5-6.5z",
        "M9 6v12M15 6v12",
        "M4 12l16-8-6 16-2-7z",
        "M7 10l5 5 5-5",
        "M4 15v-3a8 8 0 0 1 16 0v3M4.5 14h1A1.5 1.5 0 0 1 7 15.5v4A1.5 1.5 0 0 1 5.5 21h-1A1.5 1.5 0 0 1 3 19.5v-4A1.5 1.5 0 0 1 4.5 14zM18.5 14h1A1.5 1.5 0 0 1 21 15.5v4A1.5 1.5 0 0 1 19.5 21h-1A1.5 1.5 0 0 1 17 19.5v-4A1.5 1.5 0 0 1 18.5 14z",
    )

    private val paths = arrayOfNulls<Path>(DATA.size)

    fun path(id: Int): Path? {
        if (id <= NONE || id >= DATA.size) return null
        return paths[id] ?: PathParser.createPathFromPathData(DATA[id]).also { paths[id] = it }
    }

    /** Draws glyph [id] [size] px wide around ([cx], [cy]) with [paint]'s colour and alpha. */
    @JvmOverloads
    fun draw(canvas: Canvas, id: Int, cx: Float, cy: Float, size: Float, paint: Paint,
        stroke: Float = STROKE) {
        val path = path(id) ?: return
        val filled = id == BOLT
        paint.style = if (filled) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val s = size / 24f
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(s, s)
        canvas.drawPath(path, paint)
        canvas.restore()
    }
}
