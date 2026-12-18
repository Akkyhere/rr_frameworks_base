/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.SystemClock
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.res.R
import com.android.systemui.rr.nowbar.NowBarItem
import com.android.systemui.rr.nowbar.NowBarType
import com.android.systemui.statusbar.NotificationLockscreenUserManager
import com.android.systemui.statusbar.notification.collection.NotifPipeline
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import com.android.systemui.statusbar.notification.collection.notifcollection.UpdateSource
import com.android.systemui.statusbar.notification.headsup.HeadsUpManager
import com.android.systemui.statusbar.notification.headsup.OnHeadsUpChangedListener
import com.android.systemui.statusbar.notification.interruption.HeadsUpViewBinder
import com.android.systemui.statusbar.notification.interruption.VisualInterruptionDecisionProvider
import com.android.systemui.statusbar.notification.interruption.VisualInterruptionFilter
import com.android.systemui.statusbar.notification.interruption.VisualInterruptionType
import com.android.systemui.statusbar.policy.SensitiveNotificationProtectionController
import java.io.PrintWriter
import java.text.NumberFormat
import java.util.concurrent.Executor

/**
 * The island's own reading of the notification pipeline: calls, conversations as they come in,
 * and downloads with a progress bar. Calls aren't left to the Now Bar, since the in-tree Dialer
 * posts its call without CallStyle. Everything is keyed by notification key; main thread only.
 */
class IslandNotifications(
    private val context: Context,
    private val repo: IslandRepository,
    private val notifPipeline: NotifPipeline,
    private val interruptions: VisualInterruptionDecisionProvider,
    private val headsUpManager: HeadsUpManager,
    private val headsUpViewBinder: HeadsUpViewBinder,
    private val power: PowerInteractor,
    private val protection: SensitiveNotificationProtectionController,
    private val users: NotificationLockscreenUserManager,
    private val photos: IslandPhotos,
    private val bgExecutor: Executor,
    private val handler: Handler,
) {
    private class Call(var entry: NotificationEntry, var ringing: Boolean, var since: Long) {
        /** When the island could first show it since it began or was answered; 0 until then. */
        var shownAt = 0L
        var rang = ringing
    }

    private class Conversation(var entry: NotificationEntry, var unread: Int) {
        /** The last notification seen, to tell a new message from a re-post. */
        var notification: Notification = entry.sbn.notification
        /** When the last new message came in, or 0. */
        var freshAt = 0L
        /** When it last took the pill where it could be seen; its photo leads from then. */
        var pillAt = 0L
        /** When it was last posted or updated. */
        var seenAt = 0L
        /** Bumped as the card clears [unread], so a count still on its way is dropped. */
        var reads = 0
    }

    private class Stopwatch(
        var entry: NotificationEntry,
        var snapshot: IslandChronometerSnapshot?,
        var running: Boolean,
        var since: Long,
    )

    private class StopwatchMatch(val snapshot: IslandChronometerSnapshot?)

    private class Popup(var entry: NotificationEntry) {
        var freshAt = 0L
        var pillAt = 0L
        var seenAt = 0L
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

    private class TelegramCall(
        val incoming: Boolean,
        val answer: PendingIntent?,
        val decline: PendingIntent?,
        val hangUp: PendingIntent?,
    )

    private val calls = LinkedHashMap<String, Call>()
    private val stopwatches = LinkedHashMap<String, Stopwatch>()
    private val conversations = LinkedHashMap<String, Conversation>()
    private val popups = LinkedHashMap<String, Popup>()
    private val downloads = LinkedHashMap<String, Download>()
    private var ringingKey: String? = null
    /** The ringing call whose card is on screen. */
    private var held: String? = null
    /** Calls whose heads-up the island took down and still owes: under the card, or in the pill. */
    private val taken = LinkedHashSet<String>()
    /** Calls whose heads-up is on its way back. */
    private val returning = HashSet<String>()
    /** Our own heads-up question must not be answered by our own filter. */
    private var deciding = false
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

        // HeadsUpCoordinator asks again for posts under 2 s old that never popped up: one that
        // would now, and that our filter keeps down, is the island's to show.
        override fun onRankingApplied() {
            if (!repo.settings.enabled) return
            val now = SystemClock.elapsedRealtime()
            var changed = false
            for (c in conversations.values) {
                val entry = c.entry
                if (c.freshAt >= c.seenAt || now - c.seenAt > RANKING_MS || entry.hasInterrupted() ||
                    !wouldShow(entry)) {
                    continue
                }
                c.freshAt = now
                if (replacesHeadsUp(entry)) entry.setInterruption()
                changed = true
            }
            if (repo.settings.allPopups) {
                for (p in popups.values) {
                    val entry = p.entry
                    if (p.freshAt >= p.seenAt || now - p.seenAt > RANKING_MS ||
                        entry.hasInterrupted() || !wouldShowPopup(entry)) {
                        continue
                    }
                    p.freshAt = now
                    if (replacesPopupHeadsUp(entry)) entry.setInterruption()
                    changed = true
                }
            }
            if (changed) repo.recompute()
        }
    }

    /** Keeps a conversation's heads-up down while the island shows it instead. */
    private val filter =
        object : VisualInterruptionFilter(setOf(VisualInterruptionType.PEEK), "shown in RR Island") {
            override fun shouldSuppress(entry: NotificationEntry) =
                !deciding && (replacesHeadsUp(entry) || replacesPopupHeadsUp(entry))
        }

    private val headsUpListener = object : OnHeadsUpChangedListener {
        override fun onHeadsUpStateChanged(entry: NotificationEntry, isHeadsUp: Boolean) {
            if (!isHeadsUp) return
            returning -= entry.key
            // Not inside HeadsUpManager's own listener loop.
            if (entry.key == held) handler.post { takeDown(entry.key) }
        }
    }

    fun start() {
        notifPipeline.addCollectionListener(listener)
        interruptions.addFilter(filter)
        headsUpManager.addListener(headsUpListener)
        protection.registerSensitiveStateListener {
            if (calls.isNotEmpty() || conversations.isNotEmpty() || popups.isNotEmpty()) repo.recompute()
        }
        // A work profile locking or unlocking redacts its entries or shows them again.
        users.addNotificationStateChangedListener {
            if (calls.isNotEmpty() || conversations.isNotEmpty() || popups.isNotEmpty()) repo.recompute()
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
        stopwatches.clear()
        conversations.clear()
        popups.clear()
        downloads.clear()
        ringingKey = null
    }

    /** The Now Bar's item for this key steps aside: the island reads calls and stopwatches itself. */
    fun claims(key: String) = key in calls || key in stopwatches

    fun ringing() = calls.values.any { it.ringing }

    /** A call that began ringing and has not been shown yet. Kept until the island can show it. */
    fun pendingRing(): String? = ringingKey

    /** [key]'s ring was shown, or it is no longer an incoming call. */
    fun consumeRinging(key: String) {
        if (ringingKey == key) ringingKey = null
    }

    /**
     * [key]'s card is on screen: its heads-up goes. Only a call with a full-screen intent, whose
     * heads-up stays up for good, so it comes back as it went and goes full screen as stock's does.
     */
    fun holdHeadsUp(key: String) {
        val call = calls[key] ?: return
        if (!call.ringing || call.entry.sbn.notification.fullScreenIntent == null) return
        held = key
        takeDown(key)
    }

    /**
     * [key]'s card closed. A button or a tap in it ends the hold; otherwise the pill keeps the call
     * while it can answer it, or the heads-up comes back.
     */
    fun releaseHeadsUp(key: String, acted: Boolean) {
        if (key != held) return
        held = null
        if (acted) taken -= key
        settle()
    }

    /** Gives back each heads-up taken that neither its card nor the pill stands in for now. */
    fun settle() {
        if (taken.isEmpty()) return
        for (key in taken.filter { it != held && !repo.pillAnswers(it) }) {
            taken -= key
            giveBack(key)
        }
    }

    /**
     * The screen starts going off, a dream starts or the keyguard shows: CentralSurfaces sends the
     * full-screen intent of each heads-up up then, and drops them all. The calls whose heads-up the
     * island holds go the same way, and nothing comes back on top.
     */
    fun escalate() {
        val keys = taken + returning
        held = null
        taken.clear()
        returning.clear()
        for (key in keys) {
            val entry = notifPipeline.getEntry(key) ?: continue
            val n = entry.sbn.notification
            val intent = n.fullScreenIntent ?: continue
            // One whose heads-up is up again is CentralSurfaces' to send, or it just sent it.
            if (!isRinging(entry.sbn) || headsUpManager.isHeadsUpEntry(key) ||
                entry.hasJustLaunchedFullScreenIntent()) {
                continue
            }
            power.wakeUpForFullScreenIntent()
            try {
                intent.send(ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle())
                entry.notifyFullScreenIntentLaunched()
            } catch (e: PendingIntent.CanceledException) {
                // The app took it back.
            }
        }
    }

    private fun takeDown(key: String) {
        if (key != held || calls[key]?.ringing != true) return
        if (!headsUpManager.isHeadsUpEntry(key)) return
        taken += key
        headsUpManager.removeNotification(key, releaseImmediately = true,
            reason = "RR Island's ringing card")
    }

    /** Shows [key]'s heads-up again the way HeadsUpCoordinator does: bound, then system-pinned. */
    private fun giveBack(key: String) {
        returning += key
        // Posted, so it runs after the unbind HeadsUpCoordinator queues when a heads-up ends,
        // which would cancel this bind.
        handler.post {
            if (key !in returning) return@post
            val entry = notifPipeline.getEntry(key)
            if (entry == null || !isRinging(entry.sbn) ||
                headsUpManager.isHeadsUpEntry(key)) {
                returning -= key
                return@post
            }
            headsUpViewBinder.bindHeadsUpView(entry, false) { bound, _ ->
                val wanted = returning.remove(key)
                if (headsUpManager.isHeadsUpEntry(key)) return@bindHeadsUpView
                if (wanted && notifPipeline.getEntry(key) === bound &&
                    isRinging(bound.sbn)) {
                    headsUpManager.showNotification(bound)
                } else {
                    headsUpViewBinder.unbindHeadsUpView(bound)
                }
            }
        }
    }

    /** [key] stopped ringing or went: nothing of it is held or owed. */
    private fun drop(key: String) {
        if (held == key) held = null
        taken -= key
        returning -= key
        if (ringingKey == key) ringingKey = null
    }

    /** The card opened: its count starts again. */
    fun markRead(key: String) {
        val c = conversations[key] ?: return
        c.unread = 0
        c.reads++
    }

    /** Calls, fresh conversations and downloads; [wake] gets the next time one of them changes. */
    fun collect(now: Long, feed: List<NowBarItem>, out: MutableList<IslandItem>, wake: (Long) -> Unit) {
        val settings = repo.settings
        if (settings.shows(IslandSettings.ID_CALLS)) calls.values.mapTo(out) { call(it, now, wake) }
        if (settings.shows(IslandSettings.ID_STOPWATCH)) {
            stopwatches.values.mapTo(out) { stopwatch(it) }
        }
        if (settings.shows(IslandSettings.ID_MESSAGES)) {
            conversations.values.mapNotNullTo(out) { message(it, now, wake) }
            if (settings.allPopups) {
                popups.values.mapNotNullTo(out) { popup(it, now, wake) }
            }
        }
        if (settings.shows(IslandSettings.ID_DOWNLOADS) && downloads.isNotEmpty()) {
            // A Live Update says it better, and the Now Bar's own kinds win their keys.
            val live = feed.filter { it.type == NowBarType.LIVE }.mapNotNullTo(HashSet()) { it.packageName }
            val keys = feed.mapTo(HashSet()) { it.key }
            downloads.values.filter { it.shown.packageName !in live && it.key !in keys }
                .mapTo(out) { download(it) }
        }
    }

    /** The larger photo of [key]'s caller or sender for its card, or null and [onLoaded] later. */
    fun cardPhoto(key: String, onLoaded: (Bitmap?) -> Unit): Bitmap? {
        calls[key]?.let { c ->
            if (sensitive(c.entry)) return null
            val person = c.entry.sbn.notification.extras
                .getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
            return callPhoto(c.entry, person, IslandPhotos.CARD, onLoaded)
        }
        val c = conversations[key] ?: return null
        if (sensitive(c.entry)) return null
        val n = c.entry.sbn.notification
        return senderPhoto(c.entry, newestFromOthers(n)?.senderPerson, IslandPhotos.CARD, onLoaded)
    }

    /**
     * True while the island shows [entry] instead of its heads-up. No side effects: it also runs
     * for bubble and full-screen intent decisions.
     */
    fun replacesHeadsUp(entry: NotificationEntry): Boolean {
        val settings = repo.settings
        if (!settings.messagesPopup || !settings.shows(IslandSettings.ID_MESSAGES) ||
            !repo.canShowNow) {
            return false
        }
        if (!isConversation(entry) || leaves(entry)) return false
        if (System.currentTimeMillis() - entry.sbn.postTime >= FRESH_POST_MS) return false
        if (newestIsFromUser(entry.sbn.notification)) return false
        // Only for a slot it can be read in: the pill, or the bubble behind one call or transient.
        return hasMessageSlot(entry.key)
    }

    /** True while the island shows a general pop-up notification instead of its heads-up. */
    fun replacesPopupHeadsUp(entry: NotificationEntry): Boolean {
        val settings = repo.settings
        if (!settings.allPopups || !settings.shows(IslandSettings.ID_MESSAGES) || !repo.canShowNow) {
            return false
        }
        if (!isPopupCandidate(entry) || leaves(entry)) return false
        if (System.currentTimeMillis() - entry.sbn.postTime >= FRESH_POST_MS) return false
        return hasMessageSlot(entry.key)
    }

    /** Left to its own heads-up: the app in front, and apps picked to stay off the island. */
    private fun leaves(entry: NotificationEntry): Boolean {
        val app = entry.sbn.packageName
        return app == repo.topPackage || app in repo.settings.blocked
    }

    private fun hasMessageSlot(key: String): Boolean {
        val above = repo.state.items.count { it.rank < IslandKind.MESSAGE.rank && it.key != key }
        return when (above) {
            0 -> repo.pillRoom
            1 -> repo.settings.duo && repo.bubbleRoom
            else -> false
        }
    }

    /** [key] holds the pill where it can be seen: a new message's photo leads from now. */
    fun tookPill(key: String, now: Long): Boolean {
        conversations[key]?.let { c ->
            if (c.freshAt == 0L || c.pillAt >= c.freshAt) return false
            c.pillAt = now
            return true
        }
        val p = popups[key] ?: return false
        if (p.freshAt == 0L || p.pillAt >= p.freshAt) return false
        p.pillAt = now
        return true
    }

    fun dump(pw: PrintWriter) {
        pw.println("  calls=${calls.map { (k, c) -> "$k ringing=${c.ringing} shownAt=${c.shownAt}" }}")
        pw.println("  conversations=${conversations.map { (k, c) ->
            "$k unread=${c.unread} freshAt=${c.freshAt} pillAt=${c.pillAt}"
        }}")
        pw.println("  stopwatches=${stopwatches.keys} downloads=${downloads.keys} dialer=$dialer")
        pw.println("  heldHeadsUp=$held taken=$taken returning=$returning")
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
        // Another user's, or a profile not running beside this one: never shown.
        if (!users.isCurrentProfile(entry.sbn.user.identifier)) {
            if (forget(key) && publish) repo.recompute()
            return
        }
        if (isNowPlayingNotification(entry.sbn)) {
            if (publish) reportNowPlaying(entry.sbn)
            if (forget(key) && publish) repo.recompute()
            return
        }
        val changed = when {
            isCall(entry) -> forget(key, keep = calls) or updateCall(entry)
            else -> {
                val sw = matchStopwatch(entry)
                when {
                    sw != null -> forget(key, keep = stopwatches) or updateStopwatch(entry, sw.snapshot)
                    isConversation(entry) -> forget(key, keep = conversations) or
                        updateConversation(entry, source, added, scan = !publish)
                    isDownload(entry) -> forget(key, keep = downloads) or updateDownload(entry)
                    repo.settings.allPopups && isPopupCandidate(entry) ->
                        forget(key, keep = popups) or updatePopup(entry, added, scan = !publish)
                    else -> forget(key)
                }
            }
        }
        if (changed && publish) repo.recompute()
    }

    /** Drops [key] from every map but [keep]; true if it was in one. */
    private fun forget(key: String, keep: Map<String, *>? = null): Boolean {
        var changed = false
        if (keep !== calls && calls.remove(key) != null) {
            drop(key)
            changed = true
        }
        if (keep !== stopwatches) changed = stopwatches.remove(key) != null || changed
        if (keep !== conversations) changed = conversations.remove(key) != null || changed
        if (keep !== popups) changed = popups.remove(key) != null || changed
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
        if (telegramCall(sbn) != null) return true
        // The in-tree Dialer's call under way: no CallStyle, no category, but its chronometer or
        // foreground service and the dialer role.
        return ongoing && (n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) ||
            n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) && sbn.packageName == dialer()
    }

    private fun telegramCall(sbn: StatusBarNotification): TelegramCall? {
        val n = sbn.notification
        if (n.category != Notification.CATEGORY_CALL && !sbn.isOngoing) return null
        val pkg = sbn.packageName
        var answer: PendingIntent? = null
        var decline: PendingIntent? = null
        var hangUp: PendingIntent? = null
        for (a in n.actions.orEmpty()) {
            if (!a.remoteInputs.isNullOrEmpty()) continue
            val pi = a.actionIntent ?: continue
            val intent = runCatching { pi.intent }.getOrNull() ?: continue
            val component = intent.component ?: continue
            if (pi.creatorPackage != pkg || component.packageName != pkg ||
                component.className != TELEGRAM_CALL_RECEIVER) {
                continue
            }
            when (intent.action) {
                "$pkg.ANSWER_CALL" -> answer = pi
                "$pkg.DECLINE_CALL" -> decline = pi
                "$pkg.END_CALL" -> hangUp = pi
            }
        }
        val incoming = n.category == Notification.CATEGORY_CALL && answer != null && decline != null
        val active = sbn.isOngoing && hangUp != null &&
            runCatching { n.contentIntent?.intent?.action }.getOrNull() == "voip"
        if (!incoming && !active) return null
        return TelegramCall(incoming, answer, decline, hangUp)
    }

    private fun isRinging(sbn: StatusBarNotification): Boolean {
        telegramCall(sbn)?.let { return it.incoming }
        val n = sbn.notification
        return if (n.isStyle(Notification.CallStyle::class.java)) {
            n.extras.getInt(Notification.EXTRA_CALL_TYPE) == Notification.CallStyle.CALL_TYPE_INCOMING
        } else {
            n.category == Notification.CATEGORY_CALL && n.fullScreenIntent != null &&
                !n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
        }
    }

    /** Connected, not a ringing call shown quietly for a moment. */
    private fun isUnderWay(sbn: StatusBarNotification): Boolean {
        telegramCall(sbn)?.let { return !it.incoming }
        val n = sbn.notification
        return if (n.isStyle(Notification.CallStyle::class.java)) {
            n.extras.getInt(Notification.EXTRA_CALL_TYPE) == Notification.CallStyle.CALL_TYPE_ONGOING
        } else {
            n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
        }
    }

    private fun matchStopwatch(entry: NotificationEntry): StopwatchMatch? {
        if (entry.sbn.packageName == context.packageName) return null
        if (!IslandChronometerParser.isStopwatchCandidate(entry.sbn)) return null
        val snap = IslandChronometerParser.extractChronometer(context, entry.sbn)
        if (snap != null && snap.isCountDown) return null
        if (entry.sbn.notification.category != Notification.CATEGORY_STOPWATCH && snap == null) return null
        return StopwatchMatch(snap)
    }

    private fun updateStopwatch(entry: NotificationEntry, snap: IslandChronometerSnapshot?): Boolean {
        val running = IslandChronometerParser.isRunning(entry.sbn.notification)
        val existing = stopwatches[entry.key]
        if (existing == null) {
            stopwatches[entry.key] = Stopwatch(entry, snap, running, SystemClock.elapsedRealtime())
        } else {
            existing.entry = entry
            existing.snapshot = snap
            existing.running = running
        }
        return true
    }

    private fun stopwatch(sw: Stopwatch): IslandItem {
        val sbn = sw.entry.sbn
        val n = sbn.notification
        val extras = n.extras
        val snap = sw.snapshot
        val wallBase = if (sw.running) {
            snap?.wallBaseMs()?.takeIf { it > 0L }
                ?: n.`when`.takeIf { it > 0L && extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) }
                ?: 0L
        } else {
            0L
        }
        val pausedText = snap?.elapsedText?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
            ?: "0:00"
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.rr_island_stopwatch)
        val actions = n.actions.orEmpty()
            .filter { it.actionIntent != null && it.title != null && it.remoteInputs.isNullOrEmpty() }
            .take(MAX_ACTIONS)
            .map(::action)
        return IslandItem(
            kind = IslandKind.STOPWATCH,
            key = sw.entry.key,
            packageName = sbn.packageName,
            appIcon = repo.appIcon(sbn.packageName),
            title = title,
            text = extras.getCharSequence(Notification.EXTRA_TEXT),
            shortText = if (sw.running && wallBase > 0L) null else pausedText,
            chronometerBase = wallBase,
            stopwatchPaused = !sw.running,
            contentIntent = n.contentIntent,
            actions = actions,
            at = sw.since,
        )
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
        val ringing = isRinging(entry.sbn)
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
            drop(entry.key)
        }
        // A dialer keeps one notification for every call it has: once this one is under way, a
        // ring is another call waiting.
        if (!ringing && isUnderWay(entry.sbn)) call.rang = false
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
        val sensitive = sensitive(c.entry)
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
        telegramCall(c.entry.sbn)?.let { tg ->
            return if (tg.incoming) {
                CallActions(
                    tg.answer?.let { IslandAction(answerTitle, intent = it) },
                    tg.decline?.let { IslandAction(declineTitle, intent = it) },
                    null,
                    emptyList(),
                )
            } else {
                val skip = setOfNotNull(tg.answer, tg.decline, tg.hangUp)
                CallActions(
                    null,
                    null,
                    tg.hangUp?.let { IslandAction(hangUpTitle, intent = it) },
                    own.filter { it.actionIntent !in skip }.take(MAX_ACTIONS).map(::action),
                )
            }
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

    // Conversations

    private fun updateConversation(
        entry: NotificationEntry,
        source: UpdateSource,
        added: Boolean,
        scan: Boolean,
    ): Boolean {
        val n = entry.sbn.notification
        val incoming = !newestIsFromUser(n)
        // New when it would pop up again as HeadsUpCoordinator.shouldHunAgain says, whoever
        // posted the update; not when read back at start.
        val fresh = !scan && (added || !entry.hasInterrupted() ||
            n.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0) && wouldShow(entry)
        val now = SystemClock.elapsedRealtime()
        val c = conversations[entry.key]
        if (c == null) {
            conversations[entry.key] =
                Conversation(entry, if (incoming) n.number.coerceAtLeast(1) else 0).also {
                    it.seenAt = now
                    if (fresh) it.freshAt = now
                }
        } else {
            val old = c.notification
            c.entry = entry
            c.notification = n
            c.seenAt = now
            if (fresh) c.freshAt = now
            if (source == UpdateSource.App && incoming &&
                n.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0) {
                count(c, old, n)
            }
        }
        // Standing in for the heads-up, it counts as one, so alert-once updates stay quiet.
        if (fresh && replacesHeadsUp(entry)) entry.setInterruption()
        return true
    }

    /**
     * Someone else's message, posted just now (not read back after a restart), that would have
     * popped up: silent, Do Not Disturb, snoozed and alert-once stay quiet.
     */
    private fun wouldShow(entry: NotificationEntry): Boolean =
        !newestIsFromUser(entry.sbn.notification) &&
            System.currentTimeMillis() - entry.sbn.postTime < FRESH_POST_MS && wouldPopUp(entry)

    /** Kept from view: shared screens, and a locked work profile that redacts its notifications. */
    private fun sensitive(entry: NotificationEntry): Boolean {
        if (protection.shouldProtectNotification(entry)) return true
        val user = entry.sbn.user.identifier
        return user != UserHandle.USER_ALL && user != users.currentUserId &&
            users.isLockscreenPublicMode(user) &&
            users.getRedactionType(entry) != NotificationLockscreenUserManager.REDACTION_TYPE_NONE
    }

    private fun wouldPopUp(entry: NotificationEntry): Boolean {
        deciding = true
        return try {
            interruptions.makeUnloggedHeadsUpDecision(entry).shouldInterrupt
        } catch (e: IllegalStateException) {
            // Not started yet.
            false
        } finally {
            deciding = false
        }
    }

    /** One more unread when the update shows something new, as the shade counts them. */
    private fun count(c: Conversation, old: Notification, new: Notification) {
        val reads = c.reads
        val key = c.entry.key
        bgExecutor.execute {
            val different = try {
                Notification.areStyledNotificationsVisiblyDifferent(
                    Notification.Builder.recoverBuilder(context, old),
                    Notification.Builder.recoverBuilder(context, new))
            } catch (e: RuntimeException) {
                true
            }
            if (!different) return@execute
            handler.post {
                // An open card is being read.
                if (conversations[key] !== c || c.reads != reads || key in repo.openCards) return@post
                c.unread++
                repo.recompute()
            }
        }
    }

    private fun message(c: Conversation, now: Long, wake: (Long) -> Unit): IslandItem? {
        val key = c.entry.key
        // A message that waited behind a call or a transient gets its full time once it leads.
        val shown = c.freshAt > 0L && c.pillAt >= c.freshAt
        val foldAt = (if (shown) c.pillAt else c.freshAt) + MESSAGE_MS
        val fresh = c.freshAt > 0L && now < foldAt
        if (!fresh && key !in repo.openCards) return null
        if (fresh) wake(foldAt)
        val entry = c.entry
        val sbn = entry.sbn
        val n = sbn.notification
        val extras = n.extras
        val settings = repo.settings
        val sensitive = sensitive(entry)
        val user = user(n)
        val all = messages(n)
        val newest = all.filter { !fromUser(it, user) }.maxByOrNull { it.timestamp }
        val sender = newest?.senderPerson
        val group = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        val conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
        val name = (if (group) conversation ?: sender?.name else sender?.name ?: conversation)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)
        val said = newest?.text ?: extras.getCharSequence(Notification.EXTRA_TEXT)
        val preview = if (group && sender?.name != null && said != null) "${sender.name}: $said" else said
        val photoFirst = settings.photoFirst && !sensitive && fresh
        val photoUntil = if (photoFirst && shown) c.pillAt + PHOTO_MS else 0L
        if (photoUntil > now) wake(photoUntil)
        val actions = n.actions.orEmpty()
        val read = actions.firstOrNull {
            it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ && it.actionIntent != null
        }
        return IslandItem(
            kind = IslandKind.MESSAGE,
            key = key,
            packageName = sbn.packageName,
            appIcon = repo.appIcon(sbn.packageName),
            photo = if (sensitive) null else senderPhoto(entry, sender, IslandPhotos.PILL, repo.onImage),
            title = (if (sensitive) null else name) ?: repo.appLabel(sbn.packageName) ?: "",
            text = if (sensitive || !settings.messagePreview) null else preview,
            unread = c.unread,
            contentIntent = n.contentIntent,
            photoPhase = photoFirst && (!shown || now < photoUntil),
            photoUntil = photoUntil,
            sensitive = sensitive,
            reply = if (sensitive) null else replyOf(entry),
            markAsRead = read?.let(::action),
            messages = if (sensitive) emptyList() else cardMessages(all, user),
            group = group,
            bigPicture = if (sensitive) null else bigPictureOf(entry),
            actions = if (sensitive) {
                emptyList()
            } else {
                actions.filter {
                    it !== read && it.actionIntent != null && it.title != null &&
                        it.remoteInputs.isNullOrEmpty() && !it.isContextual
                }.take(MAX_ACTIONS).map(::action)
            },
            at = c.freshAt,
        )
    }

    /** Photo order: the conversation's shortcut, the sender's Person icon, the large icon. */
    private fun senderPhoto(
        entry: NotificationEntry,
        sender: Person?,
        size: Int,
        onLoaded: (Bitmap?) -> Unit,
    ): Bitmap? {
        val shortcut = entry.ranking.conversationShortcutInfo
        val icon = sender?.icon
        val large = entry.sbn.notification.getLargeIcon()
        val id = if (shortcut != null) {
            "shortcut:${shortcut.userId}:${shortcut.`package`}:${shortcut.id}"
        } else {
            "message:${entry.key}:${sender?.key ?: sender?.name}:${icon != null}:${large != null}"
        }
        return photos.get(id, size, {
            shortcut?.let { photos.fromShortcut(it, size) }
                ?: photos.fromIcon(icon, size)
                ?: photos.fromIcon(large, size)
        }, onLoaded)
    }

    private fun replyOf(entry: NotificationEntry): IslandReply? {
        val n = entry.sbn.notification
        val candidates = n.actions.orEmpty().filter { a ->
            a.actionIntent != null && a.remoteInputs?.any { it.allowFreeFormInput } == true
        }
        val action = candidates.firstOrNull {
            it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY
        } ?: candidates.firstOrNull() ?: return null
        val inputs = action.remoteInputs
        val input = inputs.first { it.allowFreeFormInput }
        val choices = input.choices?.toList()?.takeIf { it.isNotEmpty() }
            ?: entry.ranking.smartReplies.takeIf {
                action.allowGeneratedReplies && n.allowSystemGeneratedContextualActions
            }.orEmpty()
        return IslandReply(action.actionIntent, inputs, input, choices.take(MAX_CHOICES))
    }

    private fun messages(n: Notification): List<Notification.MessagingStyle.Message> =
        if (n.isStyle(Notification.MessagingStyle::class.java)) {
            Notification.MessagingStyle.Message.getMessagesFromBundleArray(
                n.extras.getParcelableArray(Notification.EXTRA_MESSAGES))
        } else {
            emptyList()
        }

    private fun user(n: Notification) =
        n.extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, Person::class.java)

    private fun fromUser(m: Notification.MessagingStyle.Message, user: Person?): Boolean {
        val sender = m.senderPerson ?: return true
        return user != null && (sender == user || (sender.key != null && sender.key == user.key))
    }

    private fun newestFromOthers(n: Notification): Notification.MessagingStyle.Message? {
        val user = user(n)
        return messages(n).filter { !fromUser(it, user) }.maxByOrNull { it.timestamp }
    }

    /** The user's own reply posted back: nothing new to show. */
    private fun newestIsFromUser(n: Notification): Boolean {
        val newest = messages(n).maxByOrNull { it.timestamp } ?: return false
        return fromUser(newest, user(n))
    }

    private fun cardMessages(all: List<Notification.MessagingStyle.Message>, user: Person?) =
        all.filter { it.text != null }.sortedBy { it.timestamp }.takeLast(CARD_MESSAGES).map {
            IslandMessage(if (fromUser(it, user)) null else it.senderPerson?.name ?: "",
                it.text!!, it.timestamp)
        }

    // General pop-up notifications (allPopups opt-in) & BigPicture

    private fun isPopupCandidate(entry: NotificationEntry): Boolean {
        val sbn = entry.sbn
        val n = sbn.notification
        if (n.isGroupSummary || n.isMediaNotification || sbn.packageName == context.packageName) {
            return false
        }
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0 || n.fullScreenIntent != null) {
            return false
        }
        if (n.category == Notification.CATEGORY_CALL || isConversation(entry) ||
            isNowPlayingNotification(sbn)) {
            return false
        }
        return true
    }

    private fun updatePopup(entry: NotificationEntry, added: Boolean, scan: Boolean): Boolean {
        val n = entry.sbn.notification
        val fresh = !scan && (added || !entry.hasInterrupted() ||
            n.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0) && wouldShowPopup(entry)
        val now = SystemClock.elapsedRealtime()
        val p = popups[entry.key]
        if (p == null) {
            popups[entry.key] = Popup(entry).also {
                it.seenAt = now
                if (fresh) it.freshAt = now
            }
        } else {
            p.entry = entry
            p.seenAt = now
            if (fresh) p.freshAt = now
        }
        if (fresh && replacesPopupHeadsUp(entry)) entry.setInterruption()
        return true
    }

    private fun wouldShowPopup(entry: NotificationEntry): Boolean =
        System.currentTimeMillis() - entry.sbn.postTime < FRESH_POST_MS && wouldPopUp(entry)

    private fun popup(p: Popup, now: Long, wake: (Long) -> Unit): IslandItem? {
        val key = p.entry.key
        val shown = p.freshAt > 0L && p.pillAt >= p.freshAt
        val foldAt = (if (shown) p.pillAt else p.freshAt) + MESSAGE_MS
        val fresh = p.freshAt > 0L && now < foldAt
        if (!fresh && key !in repo.openCards) return null
        if (fresh) wake(foldAt)
        val entry = p.entry
        val sbn = entry.sbn
        val n = sbn.notification
        val extras = n.extras
        val settings = repo.settings
        val sensitive = sensitive(entry)
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)
            ?: repo.appLabel(sbn.packageName) ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)
        val photoFirst = settings.photoFirst && !sensitive && fresh
        val photoUntil = if (photoFirst && shown) p.pillAt + PHOTO_MS else 0L
        if (photoUntil > now) wake(photoUntil)
        return IslandItem(
            kind = IslandKind.MESSAGE,
            key = key,
            packageName = sbn.packageName,
            appIcon = repo.appIcon(sbn.packageName),
            photo = if (sensitive) null else senderPhoto(entry, null, IslandPhotos.PILL, repo.onImage),
            title = if (sensitive) repo.appLabel(sbn.packageName) ?: "" else title,
            text = if (sensitive || !settings.messagePreview) null else text,
            unread = 1,
            contentIntent = n.contentIntent,
            photoPhase = photoFirst && (!shown || now < photoUntil),
            photoUntil = photoUntil,
            sensitive = sensitive,
            bigPicture = if (sensitive) null else bigPictureOf(entry),
            actions = if (sensitive) {
                emptyList()
            } else {
                n.actions.orEmpty()
                    .filter { it.actionIntent != null && it.title != null && it.remoteInputs.isNullOrEmpty() }
                    .take(MAX_ACTIONS).map(::action)
            },
            at = p.freshAt,
        )
    }

    @Suppress("DEPRECATION")
    private fun bigPictureOf(entry: NotificationEntry): Bitmap? {
        val n = entry.sbn.notification
        if (!n.isStyle(Notification.BigPictureStyle::class.java)) return null
        val extras = n.extras
        val icon = extras.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon::class.java)
        val bmp = extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap::class.java)
        if (icon == null && bmp == null) return null
        val id = "bigpic:${entry.key}:${entry.sbn.postTime}:${icon != null}:${bmp != null}"
        return photos.get(id, IslandPhotos.BIG_PICTURE, {
            photos.fromIconFit(icon, IslandPhotos.BIG_PICTURE)
                ?: bmp?.let { photos.fit(it, IslandPhotos.BIG_PICTURE) }
        }, repo.onImage)
    }

    // Built-in ambient Now Playing notifications (ASI / Pixel Now Playing)

    private fun isNowPlayingNotification(sbn: StatusBarNotification): Boolean {
        val pkg = sbn.packageName ?: return false
        if (pkg == PKG_NOW_PLAYING) return true
        if (pkg == PKG_ASI) {
            val ch = sbn.notification.channelId?.lowercase() ?: return false
            return "ambientmusic" in ch || "musicnotification" in ch || "now_playing" in ch
        }
        return false
    }

    private fun reportNowPlaying(sbn: StatusBarNotification) {
        val n = sbn.notification
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
        if (title.isNullOrEmpty()) return
        repo.onNowPlaying(title, text?.takeIf { it.isNotEmpty() }, n.contentIntent)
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
        private const val TELEGRAM_CALL_RECEIVER = "org.telegram.messenger.voip.VoIPActionsReceiver"
        private const val PKG_ASI = "com.google.android.as"
        private const val PKG_NOW_PLAYING = "com.google.android.apps.pixel.nowplaying"
        /** A caller's or sender's photo leads for this long. */
        const val PHOTO_MS = 3000L
        /** A conversation folds away this long after its last new message. */
        const val MESSAGE_MS = 6000L
        /** Older posts are read back, not new: at start, or after System UI restarts. */
        private const val FRESH_POST_MS = 10_000L
        /** HeadsUpCoordinator's window for a ranking update to make a post pop up. */
        private const val RANKING_MS = 2000L
        private const val DOWNLOAD_MS = 1000L
        private const val DIALER_MS = 30_000L
        private const val MAX_ACTIONS = 3
        private const val MAX_CHOICES = 3
        private const val CARD_MESSAGES = 3
    }
}
