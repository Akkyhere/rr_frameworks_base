/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.content.Context
import android.graphics.Color
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.internal.util.catalyxx.GlassLook
import com.android.internal.util.catalyxx.GlassSettings
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * RR Island on Liquid Glass: real blur behind the pill, the bubble and the card while the
 * island's look is Glass, glass is on for it (Remixer › Theme › Liquid Glass › Island) and the
 * system can blur. Battery Saver, a hot phone, Reduce blur effects or the Solid material leave
 * the island black instead.
 *
 * It follows Liquid Glass's material, blur strength, tint and smoke, but stays dark over dark
 * content whatever the glass color, and always smokes up over light content: what the island
 * shows is white text and colored glyphs. Frosted is drawn as rimless glass for that smoke.
 */
class IslandGlass(private val context: Context) {
    /** The system blurs windows now; WindowManager says when that changes. */
    var blurEnabled = false

    /** Real glass sits behind the island. */
    var live = false
        private set

    /** The glass has a curved, lit rim of its own (Liquid), so the island draws none. */
    var rimmed = false
        private set

    private var pillLook: GlassLook? = null
    private var cardLook: GlassLook? = null
    private var pillBlur = 0
    private var cardBlur = 0

    /**
     * Reads Liquid Glass again for the island's [look], one of [IslandSettings]' LOOK_ values.
     * Returns whether anything changed.
     */
    fun read(look: Int): Boolean {
        val resolver = context.contentResolver
        val density = context.resources.displayMetrics.density
        val on = look == IslandSettings.LOOK_GLASS && blurEnabled &&
            GlassSettings.isOn(resolver, GlassSettings.PLACE_ISLAND)
        val base = if (on) GlassSettings.readableLook(context, GlassSettings.PLACE_ISLAND, 0) else null
        val nowRimmed = base != null &&
            GlassSettings.style(resolver) != GlassSettings.STYLE_FLAT
        val tint = GlassSettings.getInt(resolver, GlassSettings.TINT, GlassSettings.DEFAULT_TINT)
        val pill = base?.let {
            island(it, if (nowRimmed) PILL_LIQUID else PILL_FROSTED, tint, PILL_RIM_DP * density, shadow = false)
        }
        val card = base?.let {
            island(it, if (nowRimmed) CARD_LIQUID else CARD_FROSTED, tint, it.rimWidth, shadow = true)
        }
        val scale = GlassSettings.blurScale(resolver, GlassSettings.PLACE_ISLAND)
        val pb = GlassSettings.scaleBlurRadius((PILL_BLUR_DP * density).roundToInt(), scale)
        val cb = GlassSettings.scaleBlurRadius((CARD_BLUR_DP * density).roundToInt(), scale)
        val nowLive = base != null
        if (nowLive == live && nowRimmed == rimmed && pill == pillLook && card == cardLook &&
            pb == pillBlur && cb == cardBlur) {
            return false
        }
        live = nowLive
        rimmed = nowRimmed
        pillLook = pill
        cardLook = card
        pillBlur = pb
        cardBlur = cb
        return true
    }

    /** Puts the pill's glass on [d], the pill's or the bubble's. */
    fun dressPill(d: BackgroundBlurDrawable) {
        d.setBlurRadius(pillBlur)
        d.setGlass(pillLook)
        d.setColor(Color.TRANSPARENT)
        // Up for long stretches: the light stays put, so the tilt sensor stays off and tilting
        // the phone never draws the screen again.
        d.setGlassFixedLight(true)
    }

    /**
     * Puts the card's glass on [d], [p] of the way from the pill's (0) to its own (1): the card
     * grows out of the pill and folds back into it, so its rim, shadow, tint and blur go along.
     * Call it before the frame, as from the grow's frame callback.
     */
    fun dressCard(d: BackgroundBlurDrawable, p: Float) {
        val k = p.coerceIn(0f, 1f)
        d.setBlurRadius((pillBlur + (cardBlur - pillBlur) * k).roundToInt())
        d.setGlass(mix(pillLook, cardLook, k))
        d.setColor(Color.TRANSPARENT)
        // As the pill's: the light doesn't jump as it grows, and tilting doesn't redraw it.
        d.setGlassFixedLight(true)
    }

    private fun mix(a: GlassLook?, b: GlassLook?, k: Float): GlassLook? {
        if (a == null || b == null || k >= 1f) return b
        if (k <= 0f) return a
        fun f(x: Float, y: Float) = x + (y - x) * k
        return GlassLook(
            f(a.rimWidth, b.rimWidth),
            f(a.bend, b.bend),
            f(a.frost, b.frost),
            f(a.rimLight, b.rimLight),
            f(a.dispersion, b.dispersion),
            f(a.shadow, b.shadow),
            blend(a.tintOverDark, b.tintOverDark, k),
            blend(a.tintOverLight, b.tintOverLight, k),
            f(a.adaptPoint, b.adaptPoint),
            if (k < 0.5f) a.lensEdge else b.lensEdge,
        )
    }

    private fun blend(x: Int, y: Int, k: Float): Int {
        fun ch(shift: Int): Int {
            val a = (x ushr shift) and 0xFF
            val b = (y ushr shift) and 0xFF
            return (a + (b - a) * k).roundToInt() shl shift
        }
        return ch(24) or ch(16) or ch(8) or ch(0)
    }

    /**
     * [look] for the island: [dark] over dark content, made clearer or more solid by Liquid
     * Glass's tint ([tint]); a rim no wider than [rim]; smoke over light content always; a
     * shadow only where [shadow].
     */
    private fun island(look: GlassLook, dark: Int, tint: Int, rim: Float, shadow: Boolean) =
        GlassLook(
            min(look.rimWidth, rim),
            look.bend,
            look.frost,
            look.rimLight,
            look.dispersion,
            if (shadow) look.shadow else 0f,
            GlassSettings.tintColor(context, GlassSettings.COLOR_ANDROID, tint, dark),
            look.tintOverLight,
            if (look.adaptPoint > 0f) look.adaptPoint else GlassSettings.DEFAULT_SWITCH_POINT / 100f,
            look.lensEdge,
        )

    companion object {
        /** The blur radius at Liquid Glass's default strength: the pill's, and the card's. */
        private const val PILL_BLUR_DP = 15f
        private const val CARD_BLUR_DP = 24f

        /** The widest rim that keeps a 30 dp pill a pill; Liquid Glass's 16 dp would be all lens. */
        private const val PILL_RIM_DP = 5f

        /** Over dark content: clearer for Liquid, more solid for Frosted, which has no rim to show. */
        private const val PILL_LIQUID = 0x52180E12
        private const val PILL_FROSTED = 0x75180E12
        private const val CARD_LIQUID = 0x66180E12
        private const val CARD_FROSTED = 0x80180E12.toInt()
    }
}
