/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.app.ActivityManager
import android.content.Context
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.rr.island.render.IslandTextColors
import com.android.systemui.rr.island.render.IslandLens
import com.android.systemui.rr.island.render.IslandRenderer
import com.android.systemui.rr.island.render.NowPlayingIcons

/** RR Island switches, kept in Settings.System per user and set from Remixer › Status bar › Island. */
class IslandSettings(private val context: Context) {
    var enabled = true
        private set
    /** [LOOK_HALO], [LOOK_GLASS], [LOOK_NEON] or [LOOK_GHOST]. */
    var look = LOOK_HALO
        private set
    /** [RIM_ACTIVITY] to [RIM_PRISM]. */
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
    /** Pill length, 70 to 140. 100 is standard. */
    var pill = SCALE_DEFAULT
        private set
    /** Pill thickness, 50 to 140. Lower makes the island thinner. */
    var thickness = THICKNESS_DEFAULT
        private set
    /** Camera cutout ring, 70 to 140. 100 matches the camera, and it stays covered. */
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
    var stackSwipe = false
        private set
    var keepExpanded = false
        private set
    var pressStretch = true
        private set
    var cardPager = true
        private set
    var sweepGlow = true
        private set
    var musicArtBlur = true
        private set
    var nowPlayingStyle = NowPlayingIcons.PIXEL
        private set
    var nowPlayingFollows = false
        private set
    var cardSwipe = CARD_SWIPE_SMART
        private set
    var sweepColor = SWEEP_COLOR_ACTIVITY
        private set
    var sweepStyle = SWEEP_STYLE_BALANCED
        private set
    var sweepEvents: Set<String> = DEFAULT_SWEEP_EVENTS
        private set
    var surface = SURFACE_GLASS
        private set
    var rimStrength = RIM_STRENGTH_DEFAULT
        private set
    var cardDensity = DENSITY_STANDARD
        private set
    var tapAction = ACTION_OPEN_CARD
        private set
    var holdAction = ACTION_OPEN_APP
        private set
    var cardTimeoutSec = 0
        private set
    var fullscreenMode = FULLSCREEN_HIDE_ALL
        private set
    var offsetY = int(KEY_OFFSET_Y, 3).coerceIn(IslandLens.OFFSET_MIN, IslandLens.OFFSET_MAX)
        private set
    var batteryRing = IslandRenderer.BATTERY_OFF
        private set
    var batteryRingStyle = IslandRenderer.BATTERY_LEVEL
        private set
    var batteryRingWidth = IslandRenderer.BATTERY_WIDTH_DEFAULT
        private set
    var batteryRingGap = IslandRenderer.BATTERY_GAP_DEFAULT
        private set
    /** The bars follow the song instead of a loop. */
    var liveBars = false
        private set
    var spectrumStyle = 0
        private set
    var spectrumColor = 0
        private set
    var cardSpectrum = false
        private set
    var albumTint = false
        private set
    var feel = 0
        private set
    var dismissStyle = 0
        private set
    /** Swiping a card away clears its notification too. */
    var swipeClears = false
        private set
    /** Packages that never show. */
    var blocked: Set<String> = emptySet()
        private set
    var cardApp = true
        private set
    var queue = true
        private set

    val pillScale: Float get() = pill / 100f
    val thicknessScale: Float get() = thickness / 100f
    val lensScale: Float get() = lens / 100f
    val rimStrengthScale: Float get() = rimStrength / 100f

    private var userId = UserHandle.USER_CURRENT
    var textColors = IslandTextColors()
        private set

    init {
        read()
    }

    fun readTextColors(): Boolean {
        val follow = int(KEY_FOLLOW_QS, 0) == 1
        val next = IslandTextColors(
            int(if (follow) QS_PRIMARY else TEXT_PRIMARY, 0),
            int(if (follow) QS_SECONDARY else TEXT_SECONDARY, 0),
            int(TEXT_TIMER, 0),
            int(TEXT_CHARGING, 0),
        )
        if (textColors == next) return false
        textColors = next
        return true
    }

    fun read() {
        userId = ActivityManager.getCurrentUser()
        readTextColors()
        enabled = int(KEY_ENABLED, 1) == 1
        look = int(KEY_LOOK, LOOK_HALO).coerceIn(LOOK_HALO, LOOK_GHOST)
        rim = int(KEY_RIM, RIM_ACTIVITY).coerceIn(RIM_ACTIVITY, RIM_PRISM)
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
        thickness = int(KEY_THICKNESS, THICKNESS_DEFAULT).coerceIn(THICKNESS_MIN, THICKNESS_MAX)
        lens = int(KEY_LENS, SCALE_DEFAULT).coerceIn(SCALE_MIN, SCALE_MAX)
        chargingPersistent = int(KEY_CHARGING_PERSISTENT, 0) == 1
        budsPersistent = int(KEY_BUDS_PERSISTENT, 0) == 1
        allPopups = int(KEY_ALL_POPUPS, 0) == 1
        bubbleSwipe = int(KEY_BUBBLE_SWIPE, BUBBLE_SWIPE_DISMISS)
            .coerceIn(BUBBLE_SWIPE_DISMISS, BUBBLE_SWIPE_SWAP)
        stackSwipe = int(KEY_STACK_SWIPE, 0) == 1
        keepExpanded = int(KEY_KEEP_EXPANDED, 0) == 1
        pressStretch = int(KEY_PRESS_STRETCH, 1) == 1
        cardPager = int(KEY_CARD_PAGER, 1) == 1
        sweepGlow = int(KEY_SWEEP_GLOW, 1) == 1
        musicArtBlur = int(KEY_MUSIC_ART_BLUR, 1) == 1
        nowPlayingStyle = int(NowPlayingIcons.SETTING, NowPlayingIcons.PIXEL)
            .takeIf { it in NowPlayingIcons.PIXEL..NowPlayingIcons.ART } ?: NowPlayingIcons.PIXEL
        nowPlayingFollows = int(NowPlayingIcons.ISLAND_SETTING, 0) != 0
        cardSwipe = int(KEY_CARD_SWIPE, CARD_SWIPE_SMART)
            .coerceIn(CARD_SWIPE_SMART, CARD_SWIPE_PAGER)
        sweepColor = int(KEY_SWEEP_COLOR, SWEEP_COLOR_ACTIVITY)
            .coerceIn(SWEEP_COLOR_ACTIVITY, SWEEP_COLOR_WHITE)
        sweepStyle = int(KEY_SWEEP_STYLE, SWEEP_STYLE_BALANCED)
            .coerceIn(SWEEP_STYLE_CRISP, SWEEP_STYLE_DOUBLE)
        val rawSweepEvents = Settings.System.getStringForUser(
            context.contentResolver, KEY_SWEEP_EVENTS, userId)
        sweepEvents = if (rawSweepEvents == null) {
            DEFAULT_SWEEP_EVENTS
        } else {
            rawSweepEvents.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
        surface = int(KEY_SURFACE, SURFACE_GLASS).coerceIn(SURFACE_GLASS, SURFACE_AMOLED)
        rimStrength = int(KEY_RIM_STRENGTH, RIM_STRENGTH_DEFAULT)
            .coerceIn(RIM_STRENGTH_MIN, RIM_STRENGTH_MAX)
        cardDensity = int(KEY_CARD_DENSITY, DENSITY_STANDARD)
            .coerceIn(DENSITY_COMPACT, DENSITY_ROOMY)
        tapAction = int(KEY_TAP_ACTION, ACTION_OPEN_CARD)
            .coerceIn(ACTION_OPEN_CARD, ACTION_DISMISS)
        holdAction = int(KEY_HOLD_ACTION, ACTION_OPEN_APP)
            .coerceIn(ACTION_OPEN_CARD, ACTION_DISMISS)
        cardTimeoutSec = when (val t = int(KEY_CARD_TIMEOUT, 0)) {
            5, 8, 15 -> t
            else -> 0
        }
        fullscreenMode = int(KEY_FULLSCREEN_MODE, FULLSCREEN_HIDE_ALL)
            .coerceIn(FULLSCREEN_HIDE_ALL, FULLSCREEN_GHOST_RING)
        offsetY = int(KEY_OFFSET_Y, 3).coerceIn(IslandLens.OFFSET_MIN, IslandLens.OFFSET_MAX)
        batteryRing = int(KEY_BATTERY_RING, IslandRenderer.BATTERY_OFF)
            .coerceIn(IslandRenderer.BATTERY_OFF, IslandRenderer.BATTERY_CHARGING)
        batteryRingStyle = int(KEY_BATTERY_RING_STYLE, IslandRenderer.BATTERY_LEVEL)
            .coerceIn(IslandRenderer.BATTERY_LEVEL, IslandRenderer.BATTERY_MONO)
        batteryRingWidth = int(KEY_BATTERY_RING_WIDTH, IslandRenderer.BATTERY_WIDTH_DEFAULT)
            .coerceIn(IslandRenderer.BATTERY_WIDTH_MIN, IslandRenderer.BATTERY_WIDTH_MAX)
        batteryRingGap = int(KEY_BATTERY_RING_GAP, IslandRenderer.BATTERY_GAP_DEFAULT)
            .coerceIn(IslandRenderer.BATTERY_GAP_MIN, IslandRenderer.BATTERY_GAP_MAX)
        liveBars = int(KEY_BARS, 0) == 1
        spectrumStyle = int(KEY_SPECTRUM_STYLE, 0).coerceIn(0, SPECTRUM_STYLES - 1)
        spectrumColor = int(KEY_SPECTRUM_COLOR, 0).coerceIn(0, SPECTRUM_COLORS - 1)
        cardSpectrum = int(KEY_CARD_SPECTRUM, 0) == 1
        albumTint = int(KEY_ALBUM_TINT, 0) == 1
        feel = int(KEY_FEEL, 0).coerceIn(0, FEELS - 1)
        dismissStyle = int(KEY_DISMISS_STYLE, 0).coerceIn(0, DISMISS_STYLES - 1)
        swipeClears = int(KEY_SWIPE_CLEARS, 0) == 1
        blocked = csv(KEY_BLOCKED)
        cardApp = int(KEY_CARD_APP, 1) == 1
        queue = int(KEY_QUEUE, 1) == 1
    }

    /** The island is on and [id] is allowed (opt-in ids default off). */
    fun shows(id: String): Boolean = when {
        !enabled -> false
        id in OPTIN_IDS -> id in optIn
        else -> id !in hidden
    }

    /** Whether EdgeSweep is enabled for [ev] ("alerts", "track", "charge", "card"). */
    fun sweepsOn(ev: String): Boolean = sweepGlow && ev in sweepEvents

    private fun int(key: String, def: Int) =
        Settings.System.getIntForUser(context.contentResolver, key, def, userId)

    private fun csv(key: String): Set<String> =
        Settings.System.getStringForUser(context.contentResolver, key, userId)
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    companion object {
        private const val KEY_FOLLOW_QS = "rr_island_text_follow_qs"
        private const val TEXT_PRIMARY = "rr_island_text_primary"
        private const val TEXT_SECONDARY = "rr_island_text_secondary"
        private const val TEXT_TIMER = "rr_island_text_timer"
        private const val TEXT_CHARGING = "rr_island_text_charging"
        private const val QS_PRIMARY = "rr_qs_text_primary"
        private const val QS_SECONDARY = "rr_qs_text_secondary"
        val TEXT_KEYS = arrayOf(KEY_FOLLOW_QS, TEXT_PRIMARY, TEXT_SECONDARY,
            TEXT_TIMER, TEXT_CHARGING, QS_PRIMARY, QS_SECONDARY)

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
        const val KEY_THICKNESS = "rr_island_thickness"
        const val KEY_LENS = "rr_island_lens"
        const val KEY_CHARGING_PERSISTENT = "rr_island_charging_persistent"
        const val KEY_BUDS_PERSISTENT = "rr_island_buds_persistent"
        const val KEY_ALL_POPUPS = "rr_island_all_popups"
        const val KEY_BUBBLE_SWIPE = "rr_island_bubble_swipe"
        const val KEY_STACK_SWIPE = "rr_island_stack_swipe"
        const val KEY_KEEP_EXPANDED = "rr_island_keep_expanded"
        const val KEY_PRESS_STRETCH = "rr_island_press_stretch"
        const val KEY_CARD_PAGER = "rr_island_card_pager"
        const val KEY_SWEEP_GLOW = "rr_island_sweep_glow"
        const val KEY_MUSIC_ART_BLUR = "rr_island_music_art_blur"
        const val KEY_CARD_SWIPE = "rr_island_card_swipe"
        const val KEY_SWEEP_COLOR = "rr_island_sweep_color"
        const val KEY_SWEEP_STYLE = "rr_island_sweep_style"
        const val KEY_SWEEP_EVENTS = "rr_island_sweep_events"
        const val KEY_SURFACE = "rr_island_surface"
        const val KEY_RIM_STRENGTH = "rr_island_rim_strength"
        const val KEY_CARD_DENSITY = "rr_island_card_density"
        const val KEY_TAP_ACTION = "rr_island_tap_action"
        const val KEY_HOLD_ACTION = "rr_island_hold_action"
        const val KEY_CARD_TIMEOUT = "rr_island_card_timeout"
        const val KEY_FULLSCREEN_MODE = "rr_island_fullscreen_mode"
        const val KEY_OFFSET_Y = "rr_island_offset_y"
        const val KEY_BATTERY_RING = "rr_island_battery_ring"
        const val KEY_BATTERY_RING_STYLE = "rr_island_battery_ring_style"
        const val KEY_BATTERY_RING_WIDTH = "rr_island_battery_ring_width"
        const val KEY_BATTERY_RING_GAP = "rr_island_battery_ring_gap"
        const val KEY_BARS = "rr_island_bars"
        const val KEY_SPECTRUM_STYLE = "rr_island_spectrum_style"
        const val KEY_SPECTRUM_COLOR = "rr_island_spectrum_color"
        const val KEY_CARD_SPECTRUM = "rr_island_card_spectrum"
        const val KEY_ALBUM_TINT = "rr_island_album_tint"
        const val KEY_FEEL = "rr_island_feel"
        const val KEY_DISMISS_STYLE = "rr_island_dismiss_style"
        const val KEY_SWIPE_CLEARS = "rr_island_swipe_clears"
        const val KEY_BLOCKED = "rr_island_blocked"
        const val KEY_CARD_APP = "rr_island_card_app"
        const val KEY_QUEUE = "rr_island_queue"
        const val SCALE_MIN = 70
        const val SCALE_MAX = 140
        const val SCALE_DEFAULT = 100
        const val THICKNESS_MIN = 60
        const val THICKNESS_MAX = 140
        const val THICKNESS_DEFAULT = 100
        const val RIM_STRENGTH_MIN = 40
        const val RIM_STRENGTH_MAX = 160
        const val RIM_STRENGTH_DEFAULT = 100
        /** Written by System UI: the package behind the pill's item, or "". */
        const val KEY_OWNER = "rr_island_owner"
        /** Written by System UI with [KEY_OWNER]: "left,top,right,bottom" in portrait pixels. */
        const val KEY_BOUNDS = "rr_island_bounds"

        /** What the user sets; [KEY_OWNER] and [KEY_BOUNDS] are left out, System UI writes them. */
        val KEYS = arrayOf(
            KEY_ENABLED, KEY_LOOK, KEY_RIM, KEY_MOTION, KEY_DUO, KEY_HIDDEN, KEY_OPTIN,
            KEY_PHOTO_FIRST, KEY_MESSAGES_POPUP, KEY_MESSAGE_PREVIEW, KEY_CALM_BARS,
            KEY_HIDE_FULLSCREEN, KEY_HIDE_LANDSCAPE, KEY_PILL, KEY_THICKNESS, KEY_LENS,
            KEY_CHARGING_PERSISTENT, KEY_BUDS_PERSISTENT, KEY_ALL_POPUPS, KEY_BUBBLE_SWIPE,
            KEY_STACK_SWIPE, KEY_KEEP_EXPANDED, KEY_PRESS_STRETCH, KEY_CARD_PAGER,
            KEY_SWEEP_GLOW, KEY_MUSIC_ART_BLUR, KEY_CARD_SWIPE, KEY_SWEEP_COLOR,
            KEY_SWEEP_STYLE, KEY_SWEEP_EVENTS,
            KEY_SURFACE, KEY_RIM_STRENGTH, KEY_CARD_DENSITY,
            KEY_TAP_ACTION, KEY_HOLD_ACTION, KEY_CARD_TIMEOUT, KEY_FULLSCREEN_MODE, KEY_OFFSET_Y,
            KEY_BATTERY_RING, KEY_BATTERY_RING_STYLE, KEY_BATTERY_RING_WIDTH, KEY_BATTERY_RING_GAP,
            KEY_BARS, KEY_SPECTRUM_STYLE, KEY_SPECTRUM_COLOR, KEY_CARD_SPECTRUM, KEY_ALBUM_TINT,
            KEY_FEEL, KEY_DISMISS_STYLE, KEY_SWIPE_CLEARS, KEY_BLOCKED, KEY_CARD_APP, KEY_QUEUE,
            NowPlayingIcons.SETTING, NowPlayingIcons.ISLAND_SETTING,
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
        const val ID_CAST = "cast"
        const val ID_LOW_BATTERY = "lowbattery"
        const val ID_DND = "dnd"
        const val ID_CLIPBOARD = "clipboard"

        val OPTIN_IDS = setOf(ID_HOTSPOT, ID_VPN, ID_NOW_PLAYING, ID_DND, ID_CLIPBOARD)

        /** Every id in Remixer's order. */
        val IDS = arrayOf(
            ID_MUSIC, ID_MESSAGES, ID_CALLS, ID_TIMERS, ID_STOPWATCH, ID_SCREENRECORD,
            ID_CHARGING, ID_SCORES, ID_NAVIGATION, ID_LIVE, ID_RECORDING, ID_UNLOCK,
            ID_SLIDER, ID_FLASHLIGHT, ID_DOWNLOADS, ID_BUDS, ID_HOTSPOT, ID_VPN,
            ID_NOW_PLAYING, ID_CAST, ID_LOW_BATTERY, ID_DND, ID_CLIPBOARD,
        )

        const val LOOK_HALO = 0
        const val LOOK_GLASS = 1
        const val LOOK_NEON = 2
        const val LOOK_GHOST = 3

        const val RIM_ACTIVITY = 0
        const val RIM_ACCENT = 1
        const val RIM_GREY = 2
        const val RIM_OFF = 3
        const val RIM_PRISM = 4

        const val MOTION_FLY_IN = 0
        const val MOTION_LIFT = 1
        const val MOTION_ABSORB = 2
        const val MOTION_OFF = 3

        const val BUBBLE_SWIPE_DISMISS = 0
        const val BUBBLE_SWIPE_SWAP = 1

        const val CARD_SWIPE_SMART = 0
        const val CARD_SWIPE_DISMISS = 1
        const val CARD_SWIPE_PAGER = 2

        const val SWEEP_COLOR_ACTIVITY = 0
        const val SWEEP_COLOR_ACCENT = 1
        const val SWEEP_COLOR_PRISM = 2
        const val SWEEP_COLOR_WHITE = 3

        const val SWEEP_STYLE_CRISP = 0
        const val SWEEP_STYLE_BALANCED = 1
        const val SWEEP_STYLE_SILKY = 2
        const val SWEEP_STYLE_DOUBLE = 3

        const val SWEEP_EVENT_ALERTS = "alerts"
        const val SWEEP_EVENT_TRACK = "track"
        const val SWEEP_EVENT_CHARGE = "charge"
        const val SWEEP_EVENT_CARD = "card"
        val DEFAULT_SWEEP_EVENTS = setOf(
            SWEEP_EVENT_ALERTS, SWEEP_EVENT_TRACK, SWEEP_EVENT_CHARGE, SWEEP_EVENT_CARD,
        )

        const val SURFACE_GLASS = 0
        const val SURFACE_MONET = 1
        const val SURFACE_AMOLED = 2

        const val DENSITY_COMPACT = 0
        const val DENSITY_STANDARD = 1
        const val DENSITY_ROOMY = 2

        const val ACTION_OPEN_CARD = 0
        const val ACTION_OPEN_APP = 1
        const val ACTION_PRIMARY = 2
        const val ACTION_MINIMIZE = 3
        const val ACTION_DISMISS = 4

        const val FULLSCREEN_HIDE_ALL = 0
        const val FULLSCREEN_CALLS_ALERTS = 1
        const val FULLSCREEN_GHOST_RING = 2

        const val SPECTRUM_STYLES = 12
        const val SPECTRUM_COLORS = 9
        const val FEELS = 4
        const val DISMISS_STYLES = 6
    }
}
