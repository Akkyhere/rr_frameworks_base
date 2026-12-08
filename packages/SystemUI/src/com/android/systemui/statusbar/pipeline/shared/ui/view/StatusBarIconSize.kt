/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.shared.ui.view

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** User sizes of the status bar signal, Wi-Fi and battery icons, as a factor of the stock size. */
object StatusBarIconSize {
    const val SIGNAL = Settings.System.STATUS_BAR_SIGNAL_ICON_SIZE
    const val WIFI = Settings.System.STATUS_BAR_WIFI_ICON_SIZE
    const val BATTERY = Settings.System.STATUS_BAR_BATTERY_ICON_SIZE

    private const val MIN_PERCENT = 50
    private const val MAX_PERCENT = 200

    @JvmStatic
    fun scale(context: Context, key: String): Float {
        val percent =
            Settings.System.getIntForUser(
                context.contentResolver,
                key,
                0,
                UserHandle.USER_CURRENT,
            )
        return if (percent <= 0) 1f else percent.coerceIn(MIN_PERCENT, MAX_PERCENT) / 100f
    }

    /**
     * Runs [onChanged] whenever [view] attaches and whenever [key] changes while attached, then
     * lays [view] out again with the new sizes.
     */
    @JvmStatic
    fun observe(view: View, key: String, onChanged: () -> Unit) {
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    onChanged()
                    relayout(view)
                }
            }
        view.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.context.contentResolver.registerContentObserver(
                        Settings.System.getUriFor(key),
                        false,
                        observer,
                        UserHandle.USER_ALL,
                    )
                    onChanged()
                    relayout(v)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    v.context.contentResolver.unregisterContentObserver(observer)
                }
            }
        )
    }

    /**
     * requestLayout() on [view] alone keeps its children's cached measures, so an icon whose
     * layout params changed would keep its old size until SystemUI restarts. Mark every child too.
     */
    private fun relayout(view: View) {
        fun mark(v: View) {
            v.forceLayout()
            if (v is ViewGroup) for (i in 0 until v.childCount) mark(v.getChildAt(i))
        }
        mark(view)
        view.requestLayout()
    }

    @Composable
    fun rememberScale(key: String): Float {
        val context = LocalContext.current
        val initial = remember(key) { scale(context, key) }
        return produceState(initial, key) {
                val resolver = context.contentResolver
                val observer =
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean) {
                            value = scale(context, key)
                        }
                    }
                resolver.registerContentObserver(
                    Settings.System.getUriFor(key),
                    false,
                    observer,
                    UserHandle.USER_ALL,
                )
                awaitDispose { resolver.unregisterContentObserver(observer) }
            }
            .value
    }
}
