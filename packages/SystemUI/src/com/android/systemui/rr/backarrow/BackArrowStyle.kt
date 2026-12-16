/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.backarrow

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Path

object BackArrowSettings {
    const val STYLE = "rr_back_arrow_style"
    const val TINT = "rr_back_arrow_tint"
    const val SIZE = "rr_back_arrow_size"
    const val LONG_SWIPE_ICON = "rr_back_long_swipe_icon"

    const val DEFAULT_SIZE = 100
    const val MIN_SIZE = 80
    const val MAX_SIZE = 130

    fun size(size: Int): Int = size.coerceIn(MIN_SIZE, MAX_SIZE)
}

enum class BackArrowTint(val id: String) {
    AUTO("auto"),
    THEME("theme"),
    MONO("mono"),
    RR("rr");

    companion object {
        fun of(id: String?): BackArrowTint = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class BackArrowStyle(
    val id: String,
    val tint: BackArrowTint,
    private val readsBackdrop: Boolean = false,
) {
    STOCK("stock", BackArrowTint.THEME),
    CLASSIC("classic", BackArrowTint.MONO),
    RING("ring", BackArrowTint.THEME, true),
    WAVE("wave", BackArrowTint.THEME),
    GLASS("glass", BackArrowTint.MONO, true),
    NEON("neon", BackArrowTint.THEME),
    ARROW("arrow", BackArrowTint.THEME),
    WEDGE("wedge", BackArrowTint.THEME),
    DOTS("dots", BackArrowTint.MONO),
    NONE("none", BackArrowTint.MONO);

    fun tint(picked: BackArrowTint): BackArrowTint =
        if (picked == BackArrowTint.AUTO) tint else picked

    fun stock(picked: BackArrowTint, size: Int): Boolean =
        this == STOCK &&
            tint(picked) == BackArrowTint.THEME &&
            size == BackArrowSettings.DEFAULT_SIZE

    fun needsBackdrop(picked: BackArrowTint): Boolean =
        this != NONE && (readsBackdrop || tint(picked) == BackArrowTint.MONO)

    companion object {
        fun of(id: String?): BackArrowStyle = entries.firstOrNull { it.id == id } ?: STOCK
    }
}

class BackArrowFrame {
    var translation = 0f
    var scale = 1f
    var arrowLength = 0f
    var arrowHeight = 0f
    var arrowAlpha = 0f
    var width = 0f
    var height = 0f
    var edgeRadius = 0f
    var farRadius = 0f
    var alpha = 0f
    var arm = 0f
    var pull = 0f
    var out = 0f
    var room = 105f
    var twin = false
    var badge: Path? = null
    var mirrored = false
}

class BackArrowPalette {
    var bubble = 0
        private set

    var on = 0
        private set

    var line = 0
        private set

    var accent = 0
        private set

    var onAccent = 0
        private set

    var mono = 0
        private set

    var dark = true
        private set

    var tinted = true
        private set

    fun set(context: Context, style: BackArrowStyle, picked: BackArrowTint, backdropDark: Boolean) {
        val tint = style.tint(picked)
        val inverse = if (backdropDark) INK else Color.WHITE
        dark = backdropDark
        mono = if (backdropDark) Color.WHITE else INK
        tinted = tint != BackArrowTint.MONO
        when (tint) {
            BackArrowTint.MONO -> {
                bubble = if (backdropDark) 0xF0FFFFFF.toInt() else 0xEB17121A.toInt()
                on = inverse
                line = mono
                accent = mono
                onAccent = inverse
            }
            BackArrowTint.RR -> {
                bubble = 0xFF840009.toInt()
                on = Color.WHITE
                line = RED
                accent = RED
                onAccent = Color.WHITE
            }
            else -> {
                val night =
                    context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                        Configuration.UI_MODE_NIGHT_YES
                bubble =
                    context.getColor(
                        if (night) {
                            com.android.internal.R.color.materialColorSecondaryContainer
                        } else {
                            com.android.internal.R.color.materialColorSecondaryFixedDim
                        }
                    )
                on =
                    context.getColor(
                        if (night) {
                            com.android.internal.R.color.materialColorOnSecondaryContainer
                        } else {
                            com.android.internal.R.color.materialColorOnSecondaryFixed
                        }
                    )
                accent = context.getColor(com.android.internal.R.color.materialColorPrimary)
                onAccent = context.getColor(com.android.internal.R.color.materialColorOnPrimary)
                line = accent
            }
        }
    }

    companion object {
        const val INK = 0xFF17121A.toInt()
        const val RED = 0xFFFF003F.toInt()
    }
}
