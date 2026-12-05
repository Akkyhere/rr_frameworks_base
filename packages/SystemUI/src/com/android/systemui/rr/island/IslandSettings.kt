/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.content.Context
import android.os.UserHandle
import android.provider.Settings

/** RR Island switches, kept in Settings.System per user and set from Remixer › Status bar › Island. */
class IslandSettings(private val context: Context) {
    var enabled = true
        private set
    /** [LOOK_HALO], [LOOK_GLASS], [LOOK_NEON] or [LOOK_GHOST]. */
    var look = LOOK_HALO
        private set
    /** [RIM_ACTIVITY], [RIM_ACCENT], [RIM_GREY] or [RIM_OFF]. */
    var rim = RIM_ACTIVITY
        private set
    /** How Launcher3 sends an app into the island: [MOTION_FLY_IN] to [MOTION_OFF]. */
    var motion = MOTION_FLY_IN
        private set
    /** A second activity shows as a bubble beside the pill. */
    var duo = true
        private set
    /** Item ids from [IDS] the user turned off. */
    var hidden: Set<String> = emptySet()
        private set
    /** Opt-in item ids from [OPTIN_IDS] the user turned on. */
    var optIn: Set<String> = emptySet()
        private set
    var photoFirst = true
        private set
    /** Conversations show in the island instead of a heads-up. */
    var messagesPopup = true
        private set
    var messagePreview = true
        private set
    var calmBars = false
        private set
    var hideFullscreen = true
        private set
    var hideLandscape = true
        private set
    /** Pill size, 70 to 140. 100 fills the camera. */
    var pill = SCALE_DEFAULT
        private set
    /** Round part, 70 to 140. 100 matches the camera, and it never shrinks inside the hole. */
    var lens = SCALE_DEFAULT
        private set
    var chargingPersistent = false
        private set
    var budsPersistent = false
        private set
    var allPopups = false
        private set
    var bubbleSwipe = BUBBLE_SWIPE_DISMISS
        private set
    var cardPager = true
        private set
    var sweepGlow = true
        private set
    var musicArtBlur = true
        private set

    val pillScale: Float get() = pill / 100f
    val lensScale: Float get() = lens / 100f

    init {
        read()
    }

    fun read() {
        enabled = int(KEY_ENABLED, 1) == 1
        look = int(KEY_LOOK, LOOK_HALO).coerceIn(LOOK_HALO, LOOK_GHOST)
        rim = int(KEY_RIM, RIM_ACTIVITY).coerceIn(RIM_ACTIVITY, RIM_OFF)
        motion = int(KEY_MOTION, MOTION_FLY_IN).coerceIn(MOTION_FLY_IN, MOTION_OFF)
        duo = int(KEY_DUO, 1) == 1
        hidden = csv(KEY_HIDDEN)
        optIn = csv(KEY_OPTIN)
        photoFirst = int(KEY_PHOTO_FIRST, 1) == 1
        messagesPopup = int(KEY_MESSAGES_POPUP, 1) == 1
        messagePreview = int(KEY_MESSAGE_PREVIEW, 1) == 1
        calmBars = int(KEY_CALM_BARS, 0) == 1
        hideFullscreen = int(KEY_HIDE_FULLSCREEN, 1) == 1
        hideLandscape = int(KEY_HIDE_LANDSCAPE, 1) == 1
        pill = int(KEY_PILL, SCALE_DEFAULT).coerceIn(SCALE_MIN, SCALE_MAX)
        lens = int(KEY_LENS, SCALE_DEFAULT).coerceIn(SCALE_MIN, SCALE_MAX)
        chargingPersistent = int(KEY_CHARGING_PERSISTENT, 0) == 1
        budsPersistent = int(KEY_BUDS_PERSISTENT, 0) == 1
        allPopups = int(KEY_ALL_POPUPS, 0) == 1
        bubbleSwipe = int(KEY_BUBBLE_SWIPE, BUBBLE_SWIPE_DISMISS)
            .coerceIn(BUBBLE_SWIPE_DISMISS, BUBBLE_SWIPE_SWAP)
        cardPager = int(KEY_CARD_PAGER, 1) == 1
        sweepGlow = int(KEY_SWEEP_GLOW, 1) == 1
        musicArtBlur = int(KEY_MUSIC_ART_BLUR, 1) == 1
    }

    /** The island is on and [id] is allowed (opt-in ids default off). */
    fun shows(id: String): Boolean = enabled && (if (id in OPTIN_IDS) id in optIn else id !in hidden)

    private fun int(key: String, def: Int) =
        Settings.System.getIntForUser(context.contentResolver, key, def, UserHandle.USER_CURRENT)

    private fun csv(key: String): Set<String> =
        Settings.System.getStringForUser(context.contentResolver, key, UserHandle.USER_CURRENT)
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    companion object {
        const val KEY_ENABLED = "rr_island"
        const val KEY_LOOK = "rr_island_look"
        const val KEY_RIM = "rr_island_rim"
        const val KEY_MOTION = "rr_island_motion"
        const val KEY_DUO = "rr_island_duo"
        const val KEY_HIDDEN = "rr_island_hidden"
        const val KEY_OPTIN = "rr_island_optin"
        const val KEY_PHOTO_FIRST = "rr_island_photo_first"
        const val KEY_MESSAGES_POPUP = "rr_island_messages_popup"
        const val KEY_MESSAGE_PREVIEW = "rr_island_message_preview"
        const val KEY_CALM_BARS = "rr_island_calm_bars"
        const val KEY_HIDE_FULLSCREEN = "rr_island_hide_fullscreen"
        const val KEY_HIDE_LANDSCAPE = "rr_island_hide_landscape"
        const val KEY_PILL = "rr_island_pill"
        const val KEY_LENS = "rr_island_lens"
        const val KEY_CHARGING_PERSISTENT = "rr_island_charging_persistent"
        const val KEY_BUDS_PERSISTENT = "rr_island_buds_persistent"
        const val KEY_ALL_POPUPS = "rr_island_all_popups"
        const val KEY_BUBBLE_SWIPE = "rr_island_bubble_swipe"
        const val KEY_CARD_PAGER = "rr_island_card_pager"
        const val KEY_SWEEP_GLOW = "rr_island_sweep_glow"
        const val KEY_MUSIC_ART_BLUR = "rr_island_music_art_blur"
        const val SCALE_MIN = 70
        const val SCALE_MAX = 140
        const val SCALE_DEFAULT = 100
        /** Written by System UI: the package behind the pill's item, or "". */
        const val KEY_OWNER = "rr_island_owner"
        /** Written by System UI with [KEY_OWNER]: "left,top,right,bottom" in portrait pixels. */
        const val KEY_BOUNDS = "rr_island_bounds"

        /** What the user sets; [KEY_OWNER] and [KEY_BOUNDS] are left out, System UI writes them. */
        val KEYS = arrayOf(
            KEY_ENABLED, KEY_LOOK, KEY_RIM, KEY_MOTION, KEY_DUO, KEY_HIDDEN, KEY_OPTIN,
            KEY_PHOTO_FIRST, KEY_MESSAGES_POPUP, KEY_MESSAGE_PREVIEW, KEY_CALM_BARS,
            KEY_HIDE_FULLSCREEN, KEY_HIDE_LANDSCAPE, KEY_PILL, KEY_LENS,
            KEY_CHARGING_PERSISTENT, KEY_BUDS_PERSISTENT, KEY_ALL_POPUPS, KEY_BUBBLE_SWIPE,
            KEY_CARD_PAGER, KEY_SWEEP_GLOW, KEY_MUSIC_ART_BLUR,
        )

        const val ID_MUSIC = "music"
        const val ID_MESSAGES = "messages"
        const val ID_CALLS = "calls"
        const val ID_TIMERS = "timers"
        const val ID_STOPWATCH = "stopwatch"
        const val ID_SCREENRECORD = "screenrecord"
        const val ID_CHARGING = "charging"
        const val ID_SCORES = "scores"
        const val ID_NAVIGATION = "navigation"
        const val ID_LIVE = "live"
        const val ID_RECORDING = "recording"
        const val ID_UNLOCK = "unlock"
        const val ID_SLIDER = "slider"
        const val ID_FLASHLIGHT = "flashlight"
        const val ID_DOWNLOADS = "downloads"
        const val ID_BUDS = "buds"
        const val ID_HOTSPOT = "hotspot"
        const val ID_VPN = "vpn"
        const val ID_NOW_PLAYING = "nowplaying"

        val OPTIN_IDS = setOf(ID_HOTSPOT, ID_VPN, ID_NOW_PLAYING)

        /** Every id in Remixer's order. */
        val IDS = arrayOf(
            ID_MUSIC, ID_MESSAGES, ID_CALLS, ID_TIMERS, ID_STOPWATCH, ID_SCREENRECORD,
            ID_CHARGING, ID_SCORES, ID_NAVIGATION, ID_LIVE, ID_RECORDING, ID_UNLOCK,
            ID_SLIDER, ID_FLASHLIGHT, ID_DOWNLOADS, ID_BUDS, ID_HOTSPOT, ID_VPN,
            ID_NOW_PLAYING,
        )

        const val LOOK_HALO = 0
        const val LOOK_GLASS = 1
        const val LOOK_NEON = 2
        const val LOOK_GHOST = 3

        const val RIM_ACTIVITY = 0
        const val RIM_ACCENT = 1
        const val RIM_GREY = 2
        const val RIM_OFF = 3

        const val MOTION_FLY_IN = 0
        const val MOTION_LIFT = 1
        const val MOTION_ABSORB = 2
        const val MOTION_OFF = 3

        const val BUBBLE_SWIPE_DISMISS = 0
        const val BUBBLE_SWIPE_SWAP = 1
    }
}
