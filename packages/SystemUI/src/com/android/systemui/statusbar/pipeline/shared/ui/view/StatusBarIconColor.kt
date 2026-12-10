/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.shared.ui.view

import android.animation.ArgbEvaluator
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import com.android.internal.graphics.cam.Cam
import com.android.internal.graphics.cam.CamUtils
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Status bar icons in the accent or a custom color. Each color comes as a pair: raised to 3:1
 * against tone 25 for dark bars and lowered to 4.5:1 against tone 95 for light ones, hue and
 * chroma kept. Remixer's Icon colors page draws its preview with the same [pair].
 */
object StatusBarIconColor {
    /** 0 stock, 1 the accent, 2 [COLOR]. */
    const val MODE = "status_bar_icon_color_mode"
    const val COLOR = "status_bar_icon_color"
    /** Bits of the Remixer controls turned off, [CLOCK] to [WARNINGS]. */
    const val OFF = "status_bar_icon_color_off"

    const val CLOCK = 1
    const val NOTIFICATIONS = 1 shl 1
    const val SIGNAL = 1 shl 2
    const val WIFI = 1 shl 3
    const val BATTERY = 1 shl 4
    const val OTHER = 1 shl 5
    const val TRAFFIC = 1 shl 6
    const val LOCK_SCREEN = 1 shl 7
    const val SHADE_HEADER = 1 shl 8
    /** Off: the battery's charging, low and saver colors give way too. */
    const val WARNINGS = 1 shl 9

    private const val ACCENT = 1
    private const val CUSTOM = 2

    data class Colors(val mode: Int, val off: Int, val onDark: Int, val onLight: Int) {
        /**
         * Whether [what] takes the color: elements, or'd with [LOCK_SCREEN] or [SHADE_HEADER]
         * away from the status bar.
         */
        fun colors(what: Int) = mode != 0 && what and off == 0

        fun color(dark: Boolean) = if (dark) onDark else onLight

        /** The color for [what] on a dark or light background, else [stock]. */
        fun color(what: Int, dark: Boolean, stock: Int) = if (colors(what)) color(dark) else stock

        /** [tint], a status bar tint from white to black, in the color for [what]. */
        fun tint(what: Int, tint: Int): Int {
            if (!colors(what)) return tint
            val color = ArgbEvaluator.getInstance().evaluate(1f - Color.luminance(tint), onDark,
                onLight) as Int
            return color and 0xFFFFFF or (tint and OPAQUE)
        }

        val stateColors
            get() = off and WARNINGS == 0
    }

    private const val OPAQUE = 0xFF000000.toInt()

    private val state = MutableStateFlow(Colors(0, 0, Color.WHITE, Color.BLACK))
    private val listeners = CopyOnWriteArrayList<Runnable>()
    private var context: Context? = null

    @JvmStatic val colors: StateFlow<Colors> = state.asStateFlow()

    @JvmStatic fun get(): Colors = state.value

    /** Reads the settings and the theme from now on; later calls do nothing. */
    @JvmStatic
    fun init(context: Context) {
        if (this.context != null) return
        val app = context.applicationContext
        this.context = app
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = reload()
            }
        for (key in arrayOf(MODE, COLOR, OFF)) {
            app.contentResolver.registerContentObserver(
                Settings.System.getUriFor(key),
                false,
                observer,
                UserHandle.USER_ALL,
            )
        }
        app.registerComponentCallbacks(
            object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) = reload()

                @Deprecated("Deprecated in Java") override fun onLowMemory() {}
            }
        )
        reload()
    }

    /** Runs [listener] on the main thread after the colors change. */
    @JvmStatic fun addListener(listener: Runnable) = listeners.add(listener)

    @JvmStatic fun removeListener(listener: Runnable) = listeners.remove(listener)

    /** The element whose color the icon in [slot] takes. */
    @JvmStatic
    fun forSlot(context: Context, slot: String?): Int =
        when (slot) {
            context.getString(com.android.internal.R.string.status_bar_wifi) -> WIFI
            context.getString(com.android.internal.R.string.status_bar_mobile),
            context.getString(com.android.internal.R.string.status_bar_stacked_mobile),
            context.getString(com.android.internal.R.string.status_bar_oem_satellite) -> SIGNAL
            else -> OTHER
        }

    private fun reload() {
        val context = context ?: return
        val resolver = context.contentResolver
        val user = UserHandle.USER_CURRENT
        val mode = Settings.System.getIntForUser(resolver, MODE, 0, user)
        val accent = context.getColor(android.R.color.system_palette_key_color_primary_dark)
        val pair =
            pair(if (mode == CUSTOM) Settings.System.getIntForUser(resolver, COLOR, accent, user)
                else accent)
        val next =
            Colors(
                if (mode == ACCENT || mode == CUSTOM) mode else 0,
                Settings.System.getIntForUser(resolver, OFF, 0, user),
                pair[0],
                pair[1],
            )
        if (next == state.value) return
        state.value = next
        listeners.forEach { it.run() }
    }

    /** [argb] for dark bars and for light bars. */
    @JvmStatic
    fun pair(argb: Int): IntArray {
        val cam = Cam.fromInt(argb)
        val tone = CamUtils.lstarFromInt(argb).toDouble()
        var dark = tone
        while (dark < 100 && ratio(dark, 25.0) < 3.0) dark += 0.5
        var light = tone
        while (light > 0 && ratio(light, 95.0) < 4.5) light -= 0.5
        fun at(t: Double) =
            if (t == tone) argb or OPAQUE else Cam.getInt(cam.hue, cam.chroma, t.toFloat())
        return intArrayOf(at(dark), at(light))
    }

    private fun ratio(a: Double, b: Double): Double {
        val ya = CamUtils.yFromLstar(a)
        val yb = CamUtils.yFromLstar(b)
        return (maxOf(ya, yb) + 5) / (minOf(ya, yb) + 5)
    }
}
