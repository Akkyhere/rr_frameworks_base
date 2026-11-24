/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import com.android.systemui.res.R
import com.android.systemui.rr.nowbar.NowBarItem
import com.android.systemui.rr.nowbar.NowBarType
import com.android.systemui.statusbar.notification.collection.NotifPipeline
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import com.android.systemui.statusbar.notification.collection.notifcollection.UpdateSource
import com.android.systemui.statusbar.policy.SensitiveNotificationProtectionController
import java.io.PrintWriter
import java.text.NumberFormat
import java.util.concurrent.Executor

/**
 * The island's own reading of the notification pipeline: calls, and downloads with a progress
 * bar. Calls aren't left to the Now Bar, since the in-tree Dialer posts its call without
 * CallStyle. Everything is keyed by notification key; main thread only.
 */
class IslandNotifications(
    private val context: Context,
    private val repo: IslandRepository,
    private val notifPipeline: NotifPipeline,
    private val protection: SensitiveNotificationProtectionController,
    private val photos: IslandPhotos,
    private val bgExecutor: Executor,
    private val handler: Handler,
) {
    private class Call(var entry: NotificationEntry, var ringing: Boolean, var since: Long) {
        /** When the island could first show it since it began or was answered; 0 until then. */
        var shownAt = 0L
        var rang = ringing
    }

    private inner class Download(val key: String, var sbn: StatusBarNotification) {
        /** What the island shows: [sbn], at most once a second. */
        var shown = sbn
        var shownAt = SystemClock.elapsedRealtime()
        val refresh = Runnable {
            shown = this.sbn
            shownAt = SystemClock.elapsedRealtime()
            repo.recompute()
        }
    }

    private class CallActions(
        val answer: IslandAction?,
        val decline: IslandAction?,
        val hangUp: IslandAction?,
        val buttons: List<IslandAction>,
    )

    private val calls = LinkedHashMap<String, Call>()
    private val downloads = LinkedHashMap<String, Download>()
    private var ringingKey: String? = null
    private var dialer: String? = null
    private var dialerReadAt = 0L

    private val listener = object : NotifCollectionListener {
        override fun onEntryAdded(entry: NotificationEntry) =
            update(entry, UpdateSource.App, added = true)

        override fun onEntryUpdated(entry: NotificationEntry, source: UpdateSource) =
            update(entry, source, added = false)

        override fun onEntryRemoved(entry: NotificationEntry, reason: Int) {
            if (forget(entry.key)) repo.onRemoved(entry.key)
        }
    }

    fun start() {
        notifPipeline.addCollectionListener(listener)
        protection.registerSensitiveStateListener {
            if (calls.isNotEmpty()) repo.recompute()
        }
    }

    /** What is posted now, read as the island turns on: none of it is new. */
    fun rescan() {
        clear()
        for (entry in notifPipeline.allNotifs) {
            update(entry, UpdateSource.SystemServer, added = false, publish = false)
        }
    }

    fun clear() {
        downloads.values.forEach { handler.removeCallbacks(it.refresh) }
        calls.clear()
        downloads.clear()
        ringingKey = null
    }

    /** The Now Bar's item for this key steps aside: the island reads calls itself. */
    fun claims(key: String) = key in calls

    fun ringing() = calls.values.any { it.ringing }

    /** The call that just began ringing, once. */
    fun takeRinging(): String? = ringingKey.also { ringingKey = null }

    /** Calls and downloads; [wake] gets the next time one of them changes. */
    fun collect(now: Long, feed: List<NowBarItem>, out: MutableList<IslandItem>, wake: (Long) -> Unit) {
        val settings = repo.settings
        if (settings.shows(IslandSettings.ID_CALLS)) calls.values.mapTo(out) { call(it, now, wake) }
        if (settings.shows(IslandSettings.ID_DOWNLOADS) && downloads.isNotEmpty()) {
            // A Live Update says it better, and the Now Bar's own kinds win their keys.
            val live = feed.filter { it.type == NowBarType.LIVE }.mapNotNullTo(HashSet()) { it.packageName }
            val keys = feed.mapTo(HashSet()) { it.key }
            downloads.values.filter { it.shown.packageName !in live && it.key !in keys }
                .mapTo(out) { download(it) }
        }
    }

    /** The larger photo of [key]'s caller for its card, or null and [onLoaded] later. */
    fun cardPhoto(key: String, onLoaded: (Bitmap?) -> Unit): Bitmap? {
        val c = calls[key] ?: return null
        if (protection.shouldProtectNotification(c.entry)) return null
        val person = c.entry.sbn.notification.extras
            .getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
        return callPhoto(c.entry, person, IslandPhotos.CARD, onLoaded)
    }

    fun dump(pw: PrintWriter) {
        pw.println("  calls=${calls.map { (k, c) -> "$k ringing=${c.ringing} shownAt=${c.shownAt}" }}")
        pw.println("  downloads=${downloads.keys} dialer=$dialer")
    }

    // Classifying

    private fun update(
        entry: NotificationEntry,
        source: UpdateSource,
        added: Boolean,
        publish: Boolean = true,
    ) {
        if (!repo.settings.enabled) return
        val key = entry.key
        val changed = when {
            isCall(entry) -> forget(key, keep = calls) or updateCall(entry)
            // Conversations aren't downloads.
            isConversation(entry) -> forget(key)
            isDownload(entry) -> forget(key, keep = downloads) or updateDownload(entry)
            else -> forget(key)
        }
        if (changed && publish) repo.recompute()
    }

    /** Drops [key] from every map but [keep]; true if it was in one. */
    private fun forget(key: String, keep: Map<String, *>? = null): Boolean {
        var changed = false
        if (keep !== calls) changed = calls.remove(key) != null
        if (keep !== downloads) {
            downloads.remove(key)?.let {
                handler.removeCallbacks(it.refresh)
                changed = true
            }
        }
        return changed
    }

    private fun isCall(entry: NotificationEntry): Boolean {
        val sbn = entry.sbn
        val n = sbn.notification
        if (sbn.packageName == context.packageName || n.isGroupSummary) return false
        val ongoing = n.flags and ONGOING != 0
        if (n.isStyle(Notification.CallStyle::class.java) || n.category == Notification.CATEGORY_CALL) {
            return ongoing || n.fullScreenIntent != null
        }
        // The in-tree Dialer's call under way: no CallStyle, no category, but its chronometer or
        // foreground service and the dialer role.
        return ongoing && (n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) ||
            n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) && sbn.packageName == dialer()
    }

    private fun isRinging(n: Notification): Boolean =
        if (n.isStyle(Notification.CallStyle::class.java)) {
            n.extras.getInt(Notification.EXTRA_CALL_TYPE) == Notification.CallStyle.CALL_TYPE_INCOMING
        } else {
            n.category == Notification.CATEGORY_CALL && n.fullScreenIntent != null &&
                !n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
        }

    private fun isConversation(entry: NotificationEntry): Boolean {
        val sbn = entry.sbn
        val n = sbn.notification
        return (n.isStyle(Notification.MessagingStyle::class.java) || entry.ranking.isConversation) &&
            !n.isGroupSummary && sbn.packageName != context.packageName &&
            n.flags and Notification.FLAG_ONGOING_EVENT == 0 && n.fullScreenIntent == null &&
            n.category != Notification.CATEGORY_CALL
    }

    private fun isDownload(entry: NotificationEntry): Boolean {
        val sbn = entry.sbn
        val n = sbn.notification
        val extras = n.extras
        return n.flags and ONGOING != 0 && !n.isGroupSummary && !n.isMediaNotification &&
            sbn.packageName != context.packageName &&
            extras.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 &&
            !extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
    }

    /** The default dialer, read again now and then: the role rarely moves. */
    private fun dialer(): String? {
        val now = SystemClock.elapsedRealtime()
        if (dialerReadAt == 0L || now - dialerReadAt > DIALER_MS) {
            dialerReadAt = now
            dialer = try {
                context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
            } catch (e: RuntimeException) {
                null
            }
        }
        return dialer
    }

    // Calls

    private fun updateCall(entry: NotificationEntry): Boolean {
        val ringing = isRinging(entry.sbn.notification)
        val now = SystemClock.elapsedRealtime()
        val call = calls[entry.key]
        if (call == null) {
            calls[entry.key] = Call(entry, ringing, now)
            if (ringing) ringingKey = entry.key
            return true
        }
        if (call.ringing && !ringing) {
            // Answered: the photo again for 3 s, from the call's own start.
            call.shownAt = 0L
            call.since = now
        }
        if (ringing && !call.rang) {
            call.rang = true
            ringingKey = entry.key
        }
        call.ringing = ringing
        call.entry = entry
        return true
    }

    private fun call(c: Call, now: Long, wake: (Long) -> Unit): IslandItem {
        val sbn = c.entry.sbn
        val n = sbn.notification
        val extras = n.extras
        val settings = repo.settings
        val sensitive = protection.shouldProtectNotification(c.entry)
        val person = extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
        if (!c.ringing && repo.canShowNow && c.shownAt == 0L) c.shownAt = now
        val photoFirst = settings.photoFirst && !sensitive
        val photoUntil = if (!c.ringing && photoFirst && c.shownAt > 0L) c.shownAt + PHOTO_MS else 0L
        if (photoUntil > now) wake(photoUntil)
        // No timer until the call connects.
        val timed = !c.ringing && extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
            n.`when` > 0L
        val actions = callActions(c, n)
        val name = person?.name ?: extras.getCharSequence(Notification.EXTRA_TITLE)
        return IslandItem(
            kind = if (c.ringing) IslandKind.INCOMING_CALL else IslandKind.CALL,
            key = c.entry.key,
            packageName = sbn.packageName,
            icon = repo.glyph(R.drawable.ic_call),
            appIcon = repo.appIcon(sbn.packageName),
            photo = if (sensitive) null else callPhoto(c.entry, person, IslandPhotos.PILL, repo.onImage),
            title = (if (sensitive) null else name) ?: repo.appLabel(sbn.packageName) ?: "",
            text = if (sensitive) null else extras.getCharSequence(Notification.EXTRA_TEXT),
            chronometerBase = if (timed) n.`when` else 0L,
            contentIntent = n.contentIntent,
            photoPhase = c.ringing || (photoFirst && (c.shownAt == 0L || now < photoUntil)),
            photoUntil = photoUntil,
            sensitive = sensitive,
            answer = actions.answer,
            decline = actions.decline,
            hangUp = actions.hangUp,
            callButtons = actions.buttons,
            video = extras.getBoolean(Notification.EXTRA_CALL_IS_VIDEO),
            at = c.since,
        )
    }

    /**
     * Photo order: the call's Person icon, then the contact's own photo, then the large icon only
     * without a contact (the in-tree Dialer's is a letter tile), else the view's initials.
     */
    private fun callPhoto(
        entry: NotificationEntry,
        person: Person?,
        size: Int,
        onLoaded: (Bitmap?) -> Unit,
    ): Bitmap? {
        val n = entry.sbn.notification
        val uri = person?.uri?.takeIf { it.isNotEmpty() }
            ?: n.extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person::class.java)
                ?.firstOrNull()?.uri?.takeIf { it.isNotEmpty() }
        val icon = person?.icon
        val large = n.getLargeIcon()
        val user = entry.sbn.user
        val id = "call:${entry.key}:${uri ?: person?.key ?: person?.name}:${icon != null}:${large != null}"
        return photos.get(id, size, {
            photos.fromIcon(icon, size)
                ?: uri?.let { photos.fromContact(it, user, size) }
                ?: if (uri == null) photos.fromIcon(large, size) else null
        }, onLoaded)
    }

    @Suppress("DEPRECATION")
    private fun callActions(c: Call, n: Notification): CallActions {
        val extras = n.extras
        val own = n.actions.orEmpty()
            .filter { it.actionIntent != null && it.title != null && it.remoteInputs.isNullOrEmpty() }
        val answerTitle = context.getString(com.android.internal.R.string.call_notification_answer_action)
        val declineTitle = context.getString(com.android.internal.R.string.call_notification_decline_action)
        val hangUpTitle = context.getString(com.android.internal.R.string.call_notification_hang_up_action)
        if (n.isStyle(Notification.CallStyle::class.java)) {
            fun intent(extra: String, title: String) =
                extras.getParcelable(extra, PendingIntent::class.java)?.let { IslandAction(title, intent = it) }
            return CallActions(
                intent(Notification.EXTRA_ANSWER_INTENT, answerTitle),
                intent(Notification.EXTRA_DECLINE_INTENT, declineTitle),
                intent(Notification.EXTRA_HANG_UP_INTENT, hangUpTitle),
                own.take(MAX_ACTIONS).map(::action),
            )
        }
        // Without CallStyle the buttons are told apart by their icons, as the in-tree Dialer draws
        // them; Telecom stands in for the default dialer when one is missing.
        val res = try {
            c.entry.sbn.getPackageContext(context).resources
        } catch (e: RuntimeException) {
            null
        }
        val names = own.associateWith { iconName(it, res) }
        fun find(vararg words: String, unless: String? = null) = own.firstOrNull { a ->
            val name = names[a] ?: ""
            words.any { it in name } && (unless == null || unless !in name)
        }
        val hangUp = find("call_end", "hang")
        val decline = find("close", "decline", "reject", "call_end")
        val answer = if (c.ringing) {
            find("answer", "accept") ?: find("call", unless = "end") ?: find("videocam")
        } else {
            null
        }
        val telecom = if (c.entry.sbn.packageName == dialer()) {
            context.getSystemService(TelecomManager::class.java)
        } else {
            null
        }
        // Telecom ends the foreground call, so it only stands in while there is one call.
        val single = calls.size == 1
        return if (c.ringing) {
            CallActions(
                answer?.let(::action)
                    ?: telecom?.let { IslandAction(answerTitle, run = { it.acceptRingingCall() }) },
                decline?.let(::action)
                    ?: telecom?.takeIf { single }?.let { IslandAction(declineTitle, run = { it.endCall() }) },
                null,
                emptyList(),
            )
        } else {
            CallActions(
                null,
                null,
                hangUp?.let(::action)
                    ?: telecom?.takeIf { single }?.let { IslandAction(hangUpTitle, run = { it.endCall() }) },
                own.filter { it !== hangUp }.take(MAX_ACTIONS).map(::action),
            )
        }
    }

    private fun iconName(action: Notification.Action, res: Resources?): String {
        val icon = action.getIcon() ?: return ""
        if (icon.type != Icon.TYPE_RESOURCE || res == null) return ""
        return try {
            res.getResourceEntryName(icon.resId).lowercase()
        } catch (e: Resources.NotFoundException) {
            ""
        }
    }

    // Downloads

    private fun updateDownload(entry: NotificationEntry): Boolean {
        val d = downloads[entry.key]
        if (d == null) {
            downloads[entry.key] = Download(entry.key, entry.sbn)
            return true
        }
        d.sbn = entry.sbn
        val wait = d.shownAt + DOWNLOAD_MS - SystemClock.elapsedRealtime()
        if (wait <= 0L) {
            handler.removeCallbacks(d.refresh)
            d.shown = d.sbn
            d.shownAt = SystemClock.elapsedRealtime()
            return true
        }
        if (!handler.hasCallbacks(d.refresh)) handler.postDelayed(d.refresh, wait)
        return false
    }

    private fun download(d: Download): IslandItem {
        val sbn = d.shown
        val n = sbn.notification
        val extras = n.extras
        val progress = (extras.getInt(Notification.EXTRA_PROGRESS).toFloat() /
            extras.getInt(Notification.EXTRA_PROGRESS_MAX)).coerceIn(0f, 1f)
        return IslandItem(
            kind = IslandKind.DOWNLOAD,
            key = d.key,
            packageName = sbn.packageName,
            appIcon = repo.appIcon(sbn.packageName),
            title = extras.getCharSequence(Notification.EXTRA_TITLE)
                ?: repo.appLabel(sbn.packageName) ?: "",
            text = extras.getCharSequence(Notification.EXTRA_TEXT),
            shortText = NumberFormat.getPercentInstance().format(progress.toDouble()),
            progress = progress,
            contentIntent = n.contentIntent,
            actions = n.actions.orEmpty()
                .filter { it.actionIntent != null && it.title != null && it.remoteInputs.isNullOrEmpty() }
                .take(MAX_ACTIONS).map(::action),
        )
    }

    private fun action(a: Notification.Action) = IslandAction(a.title, a.getIcon(), a.actionIntent)

    companion object {
        private const val ONGOING =
            Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
        /** A caller's or sender's photo leads for this long. */
        const val PHOTO_MS = 3000L
        private const val DOWNLOAD_MS = 1000L
        private const val DIALER_MS = 30_000L
        private const val MAX_ACTIONS = 3
    }
}
