/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.Bitmap
import android.graphics.drawable.Drawable

/**
 * One activity as RR Island draws it: what sits in the pill's two slots, its colours and the
 * ring around the lens. Plain data, so System UI and Remixer's preview draw from the same thing.
 */
class IslandFace(
    /** Stable for one activity; a new key crossfades the pill's content. */
    val key: String,
    /** The activity colour, opaque. */
    val color: Int,
    /** The rim in the "activity colour" rim mode, alpha included. */
    val rim: Int = IslandRenderer.withAlpha(color, 0.5f),
    /** What the leading slot holds: one of the LEAD_ constants. */
    val lead: Int = LEAD_NONE,
    /** A built-in glyph, one of IslandGlyphs' ids, for [LEAD_GLYPH] and [LEAD_TILE]. */
    val glyph: Int = IslandGlyphs.NONE,
    /** An app icon or crest drawn as is, or a glyph tinted with [color] for [LEAD_GLYPH]. */
    val drawable: Drawable? = null,
    /** Album art, a turn arrow or a photo. */
    val image: Bitmap? = null,
    /** Next to the leading slot: a name, or a team and its score. */
    val title: CharSequence? = null,
    /** What the trailing slot holds: one of the TRAIL_ constants. */
    val trail: Int = TRAIL_NONE,
    val text: CharSequence? = null,
    val textColor: Int = color,
    /** After [text]: the second team's crest. */
    val trailDrawable: Drawable? = null,
    /** [TRAIL_BADGE]'s unread count. */
    val count: Int = 0,
    /** [TRAIL_CALL]'s buttons. */
    val decline: Boolean = false,
    val answer: Boolean = false,
    /** The camera ring, 0 to 1, or -1 for none. */
    val ring: Float = -1f,
    /** [TRAIL_BARS] move. */
    val playing: Boolean = false,
    /** A goal's team colour, flashed as the fill until [flashEnd] (uptime ms). */
    val flash: Int = 0,
    val flashEnd: Long = 0L,
    /** The bubble shows the ring instead of the leading slot: timers, downloads. */
    val bubbleRing: Boolean = false,
    /** The narrowest the pill gets with this face, in px. */
    val minWidth: Float = 0f,
    val description: CharSequence? = null,
    /** [LEAD_TILE]'s fill, or 0 for [color]. */
    val tile: Int = 0,
    /** The album's next colour after [color]. */
    val second: Int = color,
    /** The album's dark tone for the body to take, or 0. */
    val deep: Int = 0,
    val textRole: IslandTextRole = IslandTextRole.PRIMARY,
) {
    /** Faces that only differ in text, count or ring swap in place instead of crossfading. */
    fun sameLayout(other: IslandFace?): Boolean = other != null && key == other.key &&
        lead == other.lead && trail == other.trail && glyph == other.glyph &&
        drawable === other.drawable && image === other.image &&
        title?.toString() == other.title?.toString() && trailDrawable === other.trailDrawable &&
        decline == other.decline && answer == other.answer

    companion object {
        const val LEAD_NONE = 0
        /** [glyph] or [drawable], tinted with [color]. */
        const val LEAD_GLYPH = 1
        /** [image] with 6 dp corners. */
        const val LEAD_ART = 2
        /** [image] in a circle. */
        const val LEAD_PHOTO = 3
        /** [title]'s initials in a circle, for a caller or sender without a photo. */
        const val LEAD_INITIALS = 4
        /** [drawable], an app icon, with 6 dp corners. */
        const val LEAD_APP = 5
        /** [drawable] on a white disc: rides and deliveries. */
        const val LEAD_APP_DISC = 6
        /** [image] or [glyph] in white on a rounded square of [color]: turns, downloads. */
        const val LEAD_TILE = 7
        /** A 10 dp dot of [color]: recording. */
        const val LEAD_DOT = 8
        /** A lock that opens: unlock. */
        const val LEAD_LOCK = 9
        /** [drawable], a team's crest, in a 16 dp circle. */
        const val LEAD_CREST = 10

        const val TRAIL_NONE = 0
        /** [text] in [textColor], tabular figures. */
        const val TRAIL_TEXT = 1
        /** Four music bars in [color]. */
        const val TRAIL_BARS = 2
        /** [count] on a blue pill. */
        const val TRAIL_BADGE = 3
        /** Decline and answer. */
        const val TRAIL_CALL = 4
        /** A green check that draws itself after the lock opens. */
        const val TRAIL_CHECK = 5
    }
}

/** Text only. Never replace the activity tint used by icons, rings or waveforms. */
enum class IslandTextRole { PRIMARY, SECONDARY, TIMER, CHARGING }

data class IslandTextColors(
    val primary: Int = 0,
    val secondary: Int = 0,
    val timer: Int = 0,
    val charging: Int = 0,
) {
    fun resolve(role: IslandTextRole, stock: Int): Int {
        val color = when (role) {
            IslandTextRole.PRIMARY -> primary
            IslandTextRole.SECONDARY -> secondary
            IslandTextRole.TIMER -> timer
            IslandTextRole.CHARGING -> charging
        }
        return if (color == 0) stock else color
    }
}
