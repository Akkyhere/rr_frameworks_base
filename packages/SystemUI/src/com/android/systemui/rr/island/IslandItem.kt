/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.app.PendingIntent
import android.app.RemoteInput
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.session.MediaController
import android.media.session.PlaybackState
import com.android.systemui.rr.island.render.NowPlayingIcons
import com.android.systemui.rr.nowbar.NowBarGoal
import com.android.systemui.rr.nowbar.NowBarItem
import com.android.systemui.rr.nowbar.NowBarLive
import com.android.systemui.rr.nowbar.NowBarScore
import java.util.Locale

/**
 * What RR Island shows, highest priority first: the first item takes the pill, the second the
 * bubble. [id] is the item's id in [IslandSettings.KEY_HIDDEN]; [color] its activity colour.
 */
enum class IslandKind(val id: String, val color: Int) {
    INCOMING_CALL(IslandSettings.ID_CALLS, 0xFF34D399.toInt()),
    CALL(IslandSettings.ID_CALLS, 0xFF34D399.toInt()),
    UNLOCK(IslandSettings.ID_UNLOCK, Color.WHITE),
    SLIDER(IslandSettings.ID_SLIDER, Color.WHITE),
    CHARGING(IslandSettings.ID_CHARGING, 0xFFFF003F.toInt()),
    LOW_BATTERY(IslandSettings.ID_LOW_BATTERY, 0xFFFF453A.toInt()),
    DND(IslandSettings.ID_DND, 0xFFA78BFA.toInt()),
    CLIPBOARD(IslandSettings.ID_CLIPBOARD, 0xFF38BDF8.toInt()),
    NOW_PLAYING(IslandSettings.ID_NOW_PLAYING, NowPlayingIcons.COLOR),
    MESSAGE(IslandSettings.ID_MESSAGES, 0xFF60A5FA.toInt()),
    SCREEN_RECORD(IslandSettings.ID_SCREENRECORD, 0xFFFF453A.toInt()),
    CAST(IslandSettings.ID_CAST, 0xFF38BDF8.toInt()),
    NAVIGATION(IslandSettings.ID_NAVIGATION, 0xFF60A5FA.toInt()),
    TIMER(IslandSettings.ID_TIMERS, 0xFFF5A524.toInt()),
    STOPWATCH(IslandSettings.ID_STOPWATCH, 0xFFF5A524.toInt()),
    RECORDING(IslandSettings.ID_RECORDING, 0xFFFF453A.toInt()),
    LIVE(IslandSettings.ID_LIVE, Color.WHITE),
    SCORE(IslandSettings.ID_SCORES, Color.WHITE),
    MUSIC(IslandSettings.ID_MUSIC, 0xFFFF5C8A.toInt()),
    DOWNLOAD(IslandSettings.ID_DOWNLOADS, 0xFF2DD4BF.toInt()),
    BUDS(IslandSettings.ID_BUDS, 0xFF60A5FA.toInt()),
    FLASHLIGHT(IslandSettings.ID_FLASHLIGHT, 0xFFFDE68A.toInt()),
    HOTSPOT(IslandSettings.ID_HOTSPOT, 0xFF34D399.toInt()),
    VPN(IslandSettings.ID_VPN, 0xFF60A5FA.toInt());

    /** Transient events rank alike; the newest of them leads. */
    val rank: Int
        get() = if (transient) UNLOCK.ordinal else ordinal

    /** Shown for a moment after an event, then folded away. */
    val transient: Boolean
        get() = this == UNLOCK || this == SLIDER || this == CHARGING || this == NOW_PLAYING ||
            this == LOW_BATTERY || this == DND || this == CLIPBOARD
}

/** A button: a notification action, or one of System UI's own. Run it with [IslandRepository.perform]. */
class IslandAction(
    val title: CharSequence,
    val icon: Icon? = null,
    val intent: PendingIntent? = null,
    val run: (() -> Unit)? = null,
)

/** A conversation's reply action. Send with [IslandRepository.sendReply]. */
class IslandReply(
    val intent: PendingIntent,
    /** Every input of the action; the results go to all of them, as the shade does. */
    val remoteInputs: Array<RemoteInput>,
    /** The one taking free text. */
    val input: RemoteInput,
    /** The app's quick replies, else the system's suggestions. */
    val choices: List<CharSequence>,
) {
    /** The box's hint, like "Reply to Alex". */
    val label: CharSequence? get() = input.label
}

/** One message in a conversation, for the card's bubbles. */
class IslandMessage(
    /** Null for the user's own. */
    val sender: CharSequence?,
    val text: CharSequence,
    /** Wall clock time. */
    val time: Long,
) {
    val fromUser: Boolean get() = sender == null
}

/**
 * One activity in RR Island. Immutable, and kept while nothing in it changes: views can compare
 * items by identity. Drawables are the island's own copies, shared by its views: set bounds before
 * every draw, and mutate() or copy one before tinting it or handing it to an ImageView.
 */
class IslandItem(
    val kind: IslandKind,
    /** Stable across updates: the notification key, "media:<package>", "unlock", "slider"... */
    val key: String,
    /** The app behind it, for stepping aside and Launcher3; null for System UI's own items. */
    val packageName: String?,
    /** The activity colour, opaque: [IslandKind.color] or the album's. */
    val color: Int = kind.color,
    /** The album's next colour, opaque; [color] without one. */
    val second: Int = color,
    /** The album's dark tone, opaque, or 0 without a cover. */
    val deep: Int = 0,
    /** A monochrome glyph to tint with [color]: timer, bolt, torch, phone, slider mode, turn. */
    val icon: Drawable? = null,
    /** The app's own icon in full colour. */
    val appIcon: Drawable? = null,
    /** Album art or a turn arrow, square, at most 72 px. */
    val art: Bitmap? = null,
    /** The caller's or sender's photo, square, at most 72 px; null draws [initials]. */
    val photo: Bitmap? = null,
    /** Caller, sender or conversation, track, file, label. */
    val title: CharSequence = "",
    /** Artist, message preview (null with previews off), notification text. */
    val text: CharSequence? = null,
    /** What the pill's right side reads without a chronometer: "78%", "4 min", "300 m", "Silent". */
    val shortText: CharSequence? = null,
    /** New messages since the card last opened. */
    val unread: Int = 0,
    /** Wall clock time a chronometer counts from or to, or 0. A call has none until it connects. */
    val chronometerBase: Long = 0L,
    val countDown: Boolean = false,
    /** A countdown's full length in ms, for the ring; 0 when unknown. */
    val duration: Long = 0L,
    /** 0 to 1, or -1: charging level, download progress. */
    val progress: Float = -1f,
    val playing: Boolean = false,
    val score: NowBarScore? = null,
    /** The last goal seen in [score]'s game; flash its team's colour while it is fresh. */
    val goal: NowBarGoal? = null,
    val live: NowBarLive? = null,
    val contentIntent: PendingIntent? = null,
    val controller: MediaController? = null,
    /** The Now Bar item it came from, if any. */
    val source: NowBarItem? = null,
    /** Lead with [photo] and [title]: a ringing call always, a call or message for its first 3 s. */
    val photoPhase: Boolean = false,
    /** [android.os.SystemClock.elapsedRealtime] when the photo phase ends, or 0. */
    val photoUntil: Long = 0L,
    /** Content hidden while the screen is shared: no photo, name or text, only [appIcon]. */
    val sensitive: Boolean = false,
    val answer: IslandAction? = null,
    val decline: IslandAction? = null,
    val hangUp: IslandAction? = null,
    /** The call's own buttons besides answer, decline and hang up: mute, speaker. */
    val callButtons: List<IslandAction> = emptyList(),
    val video: Boolean = false,
    val reply: IslandReply? = null,
    val markAsRead: IslandAction? = null,
    /** The conversation's last messages, oldest first. */
    val messages: List<IslandMessage> = emptyList(),
    val group: Boolean = false,
    /** Up to three of the notification's own actions. */
    val actions: List<IslandAction> = emptyList(),
    /** Torch strength, 1 to [torchMax]; [torchMax] is 0 without adjustable strength. */
    val torchLevel: Int = 0,
    val torchMax: Int = 0,
    /** [SLIDER_RING], [SLIDER_VIBRATE], [SLIDER_SILENT] or [SLIDER_OTHER]. */
    val sliderMode: Int = SLIDER_OTHER,
    /** Whether the ringer card offers Ring / Vibrate / Silent buttons. */
    val ringerInteractive: Boolean = false,
    /** Screen recording 3-2-1 countdown seconds, or 0 while recording. */
    val screenRecordCountdown: Int = 0,
    /** Stopwatch paused flag when chronometerBase is 0. */
    val stopwatchPaused: Boolean = false,
    /** Connected hotspot client count. */
    val hotspotClients: Int = 0,
    /** Per-bud Fast Pair battery metadata for Bluetooth devices. */
    val budBattery: IslandBudBattery? = null,
    /** Bluetooth MAC address for disconnect actions. */
    val deviceAddress: String? = null,
    /** Expanded BigPictureStyle preview bitmap. */
    val bigPicture: Bitmap? = null,
    /** Media session custom actions (heart, shuffle, etc.). */
    val customActions: List<PlaybackState.CustomAction> = emptyList(),
    /** Active CastDevice id for one-tap stop. */
    val castDeviceId: String? = null,
    /** Battery percentage for low-battery alert cards. */
    val batteryLevel: Int = -1,
    /** Active NotificationManager interruption filter for DND cards. */
    val dndFilter: Int = 0,
    /** True when the copied clipboard content was marked sensitive and redacted. */
    val clipboardSensitive: Boolean = false,
    /** Whether this item behaves as a brief toast (persistent charging/buds clear this). */
    val transient: Boolean = kind.transient,
    /** elapsedRealtime of the event behind it: a message, a plug-in, an unlock. */
    val at: Long = 0L,
) {
    val rank: Int
        get() = when {
            transient -> IslandKind.UNLOCK.ordinal
            kind == IslandKind.CHARGING -> IslandKind.FLASHLIGHT.ordinal
            else -> kind.rank
        }
    val smartReplies: List<CharSequence> get() = reply?.choices ?: emptyList()

    /** Up to two initials of [title], for a call or message without a photo. */
    val initials: String
        get() = title.toString().split(' ', '-').filter { it.firstOrNull()?.isLetter() == true }
            .take(2).joinToString("") { it.substring(0, 1) }.uppercase(Locale.getDefault())

    /** The chronometer's reading in ms at [now], counting down or up; -1 without one. */
    fun chronometer(now: Long = System.currentTimeMillis()): Long = when {
        chronometerBase <= 0L -> -1L
        countDown -> (chronometerBase - now).coerceAtLeast(0L)
        else -> (now - chronometerBase).coerceAtLeast(0L)
    }

    /** How full the camera ring is, 0 to 1, or -1 for no ring. */
    fun ring(now: Long = System.currentTimeMillis()): Float = when (kind) {
        IslandKind.TIMER ->
            if (countDown && duration > 0L) chronometer(now).toFloat() / duration else -1f
        IslandKind.SCREEN_RECORD ->
            if (screenRecordCountdown > 0) screenRecordCountdown / 3f else -1f
        IslandKind.CHARGING, IslandKind.LOW_BATTERY, IslandKind.DOWNLOAD, IslandKind.BUDS -> progress
        IslandKind.FLASHLIGHT -> if (torchMax > 1) torchLevel.toFloat() / torchMax else -1f
        else -> -1f
    }.let { if (it < 0f) -1f else it.coerceIn(0f, 1f) }

    override fun toString() = "$kind:$key"

    companion object {
        const val SLIDER_RING = 0
        const val SLIDER_VIBRATE = 1
        const val SLIDER_SILENT = 2
        const val SLIDER_OTHER = 3

        /** "4:59", "1:02:03". */
        @JvmStatic
        fun formatDuration(ms: Long): String {
            val s = ms.coerceAtLeast(0L) / 1000
            return if (s >= 3600) {
                String.format(Locale.getDefault(), "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
            } else {
                String.format(Locale.getDefault(), "%d:%02d", s / 60, s % 60)
            }
        }
    }
}

/** What the island shows: [primary] in the pill, [secondary] in the bubble, [more] beyond them. */
class IslandState(
    val primary: IslandItem?,
    val secondary: IslandItem?,
    /** Items past the bubble, for the sliver after it. */
    val more: Int,
    /** Every item the island may show, in priority order (after a swap, the pair swapped). */
    val items: List<IslandItem>,
    /**
     * The pill's item, or the one that would have it were the island not stepping aside for the
     * app in front: Launcher3 flies that app into the pill when it goes home.
     */
    val lead: IslandItem? = primary,
    /** Swiped up: the island folds into the ring around the camera, with [primary]'s dot. */
    val minimized: Boolean = false,
) {
    val isEmpty: Boolean get() = primary == null

    override fun toString() =
        "IslandState(primary=$primary secondary=$secondary more=$more minimized=$minimized)"

    companion object {
        @JvmField
        val EMPTY = IslandState(null, null, 0, emptyList())
    }
}
