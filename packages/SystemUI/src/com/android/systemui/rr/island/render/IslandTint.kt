/*
 * SPDX-FileCopyrightText: eddro22
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.Color

/**
 * The cover's colour in the pill, the bubble or the card. Its alpha is how much of it shows, and
 * a new one comes in on a spring of its own, once a track.
 */
class IslandTint {
    private val way = IslandSpring(200f, 1f, 0.004f)
    private var from = 0
    private var to = 0

    val color: Int get() = if (way.running) mix(from, to, way.value) else to
    val moving: Boolean get() = way.running

    /**
     * Heads for [tint], 0 for none, or with [atOnce] is there already, for a body that only just
     * comes out. True if that's somewhere new.
     */
    fun show(tint: Int, now: Long, atOnce: Boolean = false): Boolean {
        if (tint == to && !(atOnce && way.running)) return false
        from = color
        to = tint
        way.snap(0f)
        if (!atOnce) way.animateTo(1f, now)
        return true
    }

    fun update(now: Long): Boolean = way.update(now)

    companion object {
        /** How far each surface goes to a tint that shows in full. */
        const val GLASS = 0.72f
        const val SMOKE = 0.5f
        const val SOLID = 0.62f
        /** Tinted glass is this much less clear; over light content more, for the text on it. */
        const val GLASS_ALPHA = 0.06f
        const val SMOKE_ALPHA = 0.12f

        /** [base] moved up to [share] of the way to [tint]; its alpha grows by up to [more]. */
        fun over(base: Int, tint: Int, share: Float, more: Float = 0f): Int {
            val t = Color.alpha(tint) / 255f
            if (t == 0f) return base
            val c = IslandRenderer.blend(base or OPAQUE, tint or OPAQUE, share * t)
            return IslandRenderer.withAlpha(c, Color.alpha(base) / 255f + more * t)
        }

        /** [k] of the way from [a] to [b], where 0 is the other one with nothing of it showing. */
        fun mix(a: Int, b: Int, k: Float): Int = IslandRenderer.blend(
            if (Color.alpha(a) == 0) b and 0xFFFFFF else a,
            if (Color.alpha(b) == 0) a and 0xFFFFFF else b, k)

        private const val OPAQUE = 0xFF000000.toInt()
    }
}
