/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.edgelight

import android.app.Notification
import android.app.NotificationManager
import com.android.systemui.statusbar.NotificationLockscreenUserManager
import com.android.systemui.statusbar.notification.collection.NotifPipeline
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import com.android.systemui.statusbar.notification.collection.notifcollection.UpdateSource
import dagger.Lazy

internal class EdgeMomentAlerts(
    private val pipeline: Lazy<NotifPipeline>,
    private val users: Lazy<NotificationLockscreenUserManager>,
    private val onAlert: (NotificationEntry) -> Unit,
) {
    private val listener = object : NotifCollectionListener {
        override fun onEntryAdded(entry: NotificationEntry) {
            if (alerts(entry, update = false)) onAlert(entry)
        }

        override fun onEntryUpdated(entry: NotificationEntry, source: UpdateSource) {
            if (source == UpdateSource.App && alerts(entry, update = true)) onAlert(entry)
        }
    }

    var listening = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                pipeline.get().addCollectionListener(listener)
            } else {
                pipeline.get().removeCollectionListener(listener)
            }
        }

    fun rings(notification: Notification) =
        notification.fullScreenIntent != null ||
            notification.category == Notification.CATEGORY_CALL ||
            notification.isStyle(Notification.CallStyle::class.java)

    private fun alerts(entry: NotificationEntry, update: Boolean): Boolean {
        val sbn = entry.sbn
        val n = sbn.notification
        if (!users.get().isCurrentProfile(sbn.user.identifier)) return false
        if (System.currentTimeMillis() - sbn.postTime >= FRESH_MS) return false
        if (entry.importance < NotificationManager.IMPORTANCE_DEFAULT) return false
        if (entry.ranking.isSuspended || n.isSilent || rings(n)) return false
        if (sbn.isGroup && n.suppressAlertingDueToGrouping()) return false
        if (n.isGroupSummary && n.groupAlertBehavior != Notification.GROUP_ALERT_SUMMARY) {
            return false
        }
        return !update || (!sbn.isOngoing && n.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0)
    }

    private companion object {
        const val FRESH_MS = 10_000L
    }
}
