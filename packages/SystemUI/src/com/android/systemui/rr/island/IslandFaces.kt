/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import com.android.systemui.rr.island.render.IslandFace
import com.android.systemui.rr.island.render.IslandGlyphs
import com.android.systemui.rr.island.render.IslandRenderer

/** What each island item looks like in the pill and the bubble. */
class IslandFaces(context: Context) {
    private val density = context.resources.displayMetrics.density

    /** [item]'s face at wall time [now], which its chronometer reads. */
    fun face(item: IslandItem, now: Long = System.currentTimeMillis()): IslandFace {
        val key = item.key
        val color = item.color
        val clock = item.chronometer(now).takeIf { it >= 0L }?.let { IslandItem.formatDuration(it) }
        val description = listOfNotNull(item.title.takeIf { it.isNotEmpty() }, clock ?: item.text ?: item.shortText)
            .joinToString(", ")
        return when (item.kind) {
            IslandKind.MUSIC -> IslandFace(key, color, lead = when {
                item.art != null -> IslandFace.LEAD_ART
                item.appIcon != null -> IslandFace.LEAD_APP
                else -> IslandFace.LEAD_GLYPH
            }, glyph = IslandGlyphs.NOTE, image = item.art, drawable = if (item.art == null) item.appIcon else null,
                trail = IslandFace.TRAIL_BARS, playing = item.playing, minWidth = MUSIC_WIDTH * density,
                description = description)
            IslandKind.MESSAGE -> message(item, description)
            IslandKind.INCOMING_CALL -> IslandFace(key, color, lead = photoLead(item), image = item.photo,
                title = item.title, trail = IslandFace.TRAIL_CALL, decline = item.decline != null,
                answer = item.answer != null, description = description)
            IslandKind.CALL -> if (item.photoPhase && !item.sensitive) {
                IslandFace(key, color, lead = photoLead(item), image = item.photo, title = item.title,
                    trail = text(clock), text = clock, description = description)
            } else {
                IslandFace(key, color, lead = IslandFace.LEAD_GLYPH, glyph = IslandGlyphs.PHONE,
                    trail = text(clock), text = clock, description = description)
            }
            IslandKind.TIMER -> IslandFace(key, color, lead = IslandFace.LEAD_GLYPH,
                glyph = IslandGlyphs.TIMER, trail = text(clock), text = clock, ring = item.ring(now),
                bubbleRing = true, description = description)
            IslandKind.CHARGING -> IslandFace(key, color, lead = IslandFace.LEAD_GLYPH,
                glyph = IslandGlyphs.BOLT, trail = text(item.shortText), text = item.shortText,
                ring = item.ring(now), description = description)
            IslandKind.SCORE -> score(item, description)
            IslandKind.NAVIGATION -> IslandFace(key, color, lead = when {
                item.art != null -> IslandFace.LEAD_TILE
                item.appIcon != null -> IslandFace.LEAD_APP
                else -> IslandFace.LEAD_TILE
            }, glyph = IslandGlyphs.TURN, image = item.art, drawable = if (item.art == null) item.appIcon else null,
                trail = text(item.shortText), text = item.shortText, description = description)
            IslandKind.LIVE -> {
                val short = clock ?: item.shortText ?: item.title
                IslandFace(key, color, lead = if (item.appIcon != null) IslandFace.LEAD_APP_DISC else IslandFace.LEAD_GLYPH,
                    drawable = item.appIcon ?: item.icon, trail = text(short), text = short,
                    description = description)
            }
            IslandKind.RECORDING -> IslandFace(key, color, lead = IslandFace.LEAD_DOT,
                trail = text(clock), text = clock, description = description)
            IslandKind.UNLOCK -> IslandFace(key, color, lead = IslandFace.LEAD_LOCK,
                trail = IslandFace.TRAIL_CHECK, description = description)
            IslandKind.SLIDER -> {
                val glyph = when (item.sliderMode) {
                    IslandItem.SLIDER_RING -> IslandGlyphs.BELL
                    IslandItem.SLIDER_VIBRATE -> IslandGlyphs.VIBRATE
                    IslandItem.SLIDER_SILENT -> IslandGlyphs.BELL_OFF
                    else -> IslandGlyphs.NONE
                }
                IslandFace(key, color, lead = IslandFace.LEAD_GLYPH, glyph = glyph,
                    drawable = if (glyph == IslandGlyphs.NONE) item.icon else null,
                    trail = text(item.shortText), text = item.shortText, description = description)
            }
            IslandKind.FLASHLIGHT -> IslandFace(key, color, lead = IslandFace.LEAD_GLYPH,
                glyph = IslandGlyphs.TORCH, trail = text(item.shortText), text = item.shortText,
                ring = item.ring(now), description = description)
            IslandKind.DOWNLOAD -> IslandFace(key, color,
                lead = if (item.appIcon != null) IslandFace.LEAD_APP else IslandFace.LEAD_TILE,
                glyph = IslandGlyphs.DOWNLOAD, drawable = item.appIcon, trail = text(item.shortText),
                text = item.shortText, ring = item.ring(now), bubbleRing = true,
                description = description)
        }
    }

    /** The sender and the preview first, then the app and how many are new. */
    private fun message(item: IslandItem, description: String): IslandFace {
        val color = item.color
        if (item.photoPhase && !item.sensitive) {
            return IslandFace(item.key, color, lead = photoLead(item), image = item.photo,
                title = item.title, trail = text(item.text), text = item.text,
                textColor = IslandRenderer.blend(color, Color.WHITE, 0.55f), description = description)
        }
        return IslandFace(item.key, color,
            lead = if (item.appIcon != null) IslandFace.LEAD_APP else IslandFace.LEAD_TILE,
            glyph = IslandGlyphs.MESSAGE, drawable = item.appIcon,
            trail = if (item.unread > 0) IslandFace.TRAIL_BADGE else IslandFace.TRAIL_NONE,
            count = item.unread, description = if (item.sensitive) "" else description)
    }

    /** Crest, team and score on each side of the lens; a goal floods the pill in its team's colour. */
    private fun score(item: IslandItem, description: String): IslandFace {
        val score = item.score ?: return IslandFace(item.key, item.color,
            rim = IslandRenderer.withAlpha(Color.WHITE, SCORE_RIM), lead = IslandFace.LEAD_GLYPH,
            drawable = item.icon, trail = text(item.shortText), text = item.shortText,
            description = description)
        val goal = item.goal
        var flash = 0
        var flashEnd = 0L
        if (goal != null) {
            val age = SystemClock.elapsedRealtime() - goal.at
            val team = if (goal.team == 2) score.color2 else score.color1
            if (goal.team != 0 && team != null && age in 0 until FLASH_MS) {
                flash = team or 0xFF000000.toInt()
                flashEnd = SystemClock.uptimeMillis() + (FLASH_MS - age)
            }
        }
        return IslandFace(item.key, Color.WHITE, rim = IslandRenderer.withAlpha(Color.WHITE, SCORE_RIM),
            lead = IslandFace.LEAD_CREST, drawable = score.logo1, title = "${score.team1} ${score.score1}",
            trail = IslandFace.TRAIL_TEXT, text = "${score.score2} ${score.team2}",
            textColor = Color.WHITE, trailDrawable = score.logo2, flash = flash, flashEnd = flashEnd,
            description = "${score.team1} ${score.score1}, ${score.team2} ${score.score2}")
    }

    private fun photoLead(item: IslandItem) =
        if (item.photo != null && !item.sensitive) IslandFace.LEAD_PHOTO else IslandFace.LEAD_INITIALS

    private fun text(t: CharSequence?) =
        if (t.isNullOrEmpty()) IslandFace.TRAIL_NONE else IslandFace.TRAIL_TEXT

    companion object {
        /** Music keeps room for its art and bars, as approved. */
        private const val MUSIC_WIDTH = 140f
        private const val SCORE_RIM = 0.28f
        private const val FLASH_MS = 1200L
    }
}
