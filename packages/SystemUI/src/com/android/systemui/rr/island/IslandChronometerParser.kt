/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.systemui.rr.island

import android.app.Notification
import android.content.Context
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import java.util.Locale

data class IslandChronometerSnapshot(
    val baseElapsedRealtimeMs: Long,
    val isCountDown: Boolean,
    val elapsedText: String,
) {
    /** Converts the Chronometer elapsedRealtime base to wall-clock milliseconds. */
    fun wallBaseMs(): Long =
        if (baseElapsedRealtimeMs > 0L) {
            System.currentTimeMillis() - (SystemClock.elapsedRealtime() - baseElapsedRealtimeMs)
        } else {
            0L
        }
}

/** Extracts RemoteViews Chronometer state and identifies DeskClock / Google Clock stopwatches. */
object IslandChronometerParser {
    @Suppress("DEPRECATION")
    fun isStopwatchCandidate(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        if (n.isGroupSummary || n.isMediaNotification) return false
        if (n.category == Notification.CATEGORY_STOPWATCH) return true
        if (n.category == Notification.CATEGORY_ALARM ||
            n.category == Notification.CATEGORY_CALL ||
            n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)) {
            return false
        }
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val subText = n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val searchText = buildString {
            append(sbn.packageName).append(' ')
            append(n.contentIntent?.creatorPackage.orEmpty()).append(' ')
            append(title).append(' ')
            append(text).append(' ')
            append(subText)
        }.lowercase(Locale.ROOT)

        if (searchText.contains("stopwatch")) return true
        if (n.contentIntent == null || n.contentView == null) return false
        val isClock = searchText.contains("deskclock") ||
            sbn.packageName.contains("clock", ignoreCase = true)
        if (!isClock) return false
        // Exclude timers and alarms that share the clock package.
        if (title.contains("timer", ignoreCase = true) ||
            subText.contains("timer", ignoreCase = true)) {
            return false
        }
        return true
    }

    @Suppress("DEPRECATION")
    fun extractChronometer(context: Context, sbn: StatusBarNotification): IslandChronometerSnapshot? {
        val n = sbn.notification
        val packageContext = runCatching {
            sbn.getPackageContext(context)
        }.getOrElse {
            runCatching {
                context.createPackageContext(sbn.packageName, Context.CONTEXT_RESTRICTED)
            }.getOrDefault(context)
        }
        return sequenceOf(n.contentView, n.bigContentView, n.headsUpContentView)
            .filterNotNull()
            .mapNotNull { remoteViews ->
                val root = runCatching {
                    remoteViews.apply(packageContext, FrameLayout(packageContext))
                }.getOrNull() ?: return@mapNotNull null
                val chrono = root.findChronometer() ?: return@mapNotNull null
                IslandChronometerSnapshot(
                    baseElapsedRealtimeMs = chrono.base,
                    isCountDown = chrono.isCountDown,
                    elapsedText = chrono.text?.toString().orEmpty(),
                )
            }
            .firstOrNull()
    }

    fun isRunning(notification: Notification): Boolean =
        notification.flags and Notification.FLAG_ONGOING_EVENT != 0

    private fun View.findChronometer(): Chronometer? {
        if (this is Chronometer) return this
        if (this is ViewGroup) {
            for (i in 0 until childCount) {
                getChildAt(i).findChronometer()?.let { return it }
            }
        }
        return null
    }
}
