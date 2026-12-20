/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.app.ActivityOptions
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.hardware.biometrics.BiometricSourceType
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.projection.StopReason
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.RemoteException
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.service.notification.NotificationStats
import android.util.Log
import android.view.Display
import android.view.WindowInsets
import com.android.internal.statusbar.IStatusBarService
import com.android.internal.statusbar.LetterboxDetails
import com.android.internal.util.catalyxx.GlassSettings
import com.android.internal.view.AppearanceRegion
import com.android.keyguard.KeyguardUpdateMonitor
import com.android.keyguard.KeyguardUpdateMonitorCallback
import com.android.systemui.CoreStartable
import com.android.systemui.animation.ActivityTransitionAnimator
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.res.R
import com.android.systemui.rr.audio.SpectrumTap
import com.android.systemui.rr.island.render.NowPlayingIcons
import com.android.systemui.rr.media.MediaTaskGate
import com.android.systemui.rr.nowbar.NowBarAction
import com.android.systemui.rr.nowbar.NowBarItem
import com.android.systemui.rr.nowbar.NowBarRepository
import com.android.systemui.rr.nowbar.NowBarScore
import com.android.systemui.rr.nowbar.NowBarType
import com.android.systemui.rr.nowplaying.NowPlayingCover
import com.android.systemui.shared.system.ActivityManagerWrapper
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.NotificationClickNotifier
import com.android.systemui.statusbar.NotificationLockscreenUserManager
import com.android.systemui.screenrecord.data.model.ScreenRecordModel.Starting.Companion.toCountdownSeconds
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.chips.call.ui.viewmodel.CallChipViewModel
import com.android.systemui.statusbar.chips.casttootherdevice.ui.viewmodel.CastToOtherDeviceChipViewModel
import com.android.systemui.statusbar.chips.screenrecord.domain.interactor.ScreenRecordChipInteractor
import com.android.systemui.statusbar.chips.screenrecord.domain.model.ScreenRecordChipModel
import com.android.systemui.statusbar.chips.screenrecord.ui.viewmodel.ScreenRecordChipViewModel
import com.android.systemui.statusbar.commandline.Command
import com.android.systemui.statusbar.commandline.CommandRegistry
import com.android.systemui.statusbar.notification.collection.NotifCollection
import com.android.systemui.statusbar.notification.collection.NotifPipeline
import com.android.systemui.statusbar.notification.collection.notifcollection.DismissedByUserStats
import com.android.systemui.statusbar.notification.collection.render.NotificationVisibilityProvider
import com.android.systemui.statusbar.notification.headsup.HeadsUpManager
import com.android.systemui.statusbar.notification.interruption.HeadsUpViewBinder
import com.android.systemui.statusbar.notification.interruption.VisualInterruptionDecisionProvider
import com.android.settingslib.bluetooth.CachedBluetoothDevice
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.BluetoothController
import com.android.systemui.statusbar.policy.CastController
import com.android.systemui.statusbar.policy.CastDevice
import com.android.systemui.statusbar.policy.FlashlightController
import com.android.systemui.statusbar.policy.HotspotController
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.statusbar.policy.SecurityController
import com.android.systemui.statusbar.policy.SensitiveNotificationProtectionController
import java.io.PrintWriter
import java.text.NumberFormat
import java.util.WeakHashMap
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * RR Island's brain. Merges the Now Bar's feed with calls, conversations and downloads from the
 * notification pipeline, biometric unlocks, the alert slider and the torch's strength; ranks them,
 * pairs the first two for the pill and the bubble, and publishes an [IslandState] whenever that
 * changes. Main thread throughout, unless a method says otherwise.
 */
@SysUISingleton
class IslandRepository
@Inject
constructor(
    private val context: Context,
    private val nowBar: NowBarRepository,
    private val notifPipeline: NotifPipeline,
    private val notifCollection: NotifCollection,
    interruptions: VisualInterruptionDecisionProvider,
    headsUpManager: HeadsUpManager,
    headsUpViewBinder: HeadsUpViewBinder,
    power: PowerInteractor,
    protection: SensitiveNotificationProtectionController,
    private val users: NotificationLockscreenUserManager,
    private val clickNotifier: NotificationClickNotifier,
    private val visibilityProvider: NotificationVisibilityProvider,
    private val barService: IStatusBarService,
    private val keyguardUpdateMonitor: KeyguardUpdateMonitor,
    private val keyguardStateController: KeyguardStateController,
    private val batteryController: BatteryController,
    private val bluetoothController: BluetoothController,
    private val castController: CastController,
    private val hotspotController: HotspotController,
    private val securityController: SecurityController,
    private val flashlightController: FlashlightController,
    private val cameraManager: CameraManager,
    launcherApps: LauncherApps,
    private val taskStackChangeListeners: TaskStackChangeListeners,
    private val activityManagerWrapper: ActivityManagerWrapper,
    private val wakefulnessLifecycle: WakefulnessLifecycle,
    private val barStateController: StatusBarStateController,
    private val commandRegistry: CommandRegistry,
    private val activityStarter: ActivityStarter,
    private val commandQueue: CommandQueue,
    @Background internal val bgExecutor: Executor,
    private val players: MediaTaskGate,
    tap: SpectrumTap,
    private val screenRecordChipInteractor: ScreenRecordChipInteractor,
    @Application private val appScope: CoroutineScope,
) : CoreStartable {

    fun interface Listener {
        fun onIslandChanged(state: IslandState)

        /** A call just began ringing while the island can show: its card may open by itself. */
        fun onRinging(item: IslandItem) {}

        /**
         * [fullscreen], [revealed], [interactive], a setting or an open card changed: check
         * whether and how the island shows.
         */
        fun onConditionsChanged() {}

        fun onTextColorsChanged() {}

        fun onBatteryChanged() {}
    }

    private class Slider(
        val mode: Int,
        val icon: Drawable?,
        val label: CharSequence,
        val at: Long,
        val interactive: Boolean = false,
    )

    private class Fake(val build: (now: Long, wake: (Long) -> Unit) -> IslandItem?)

    private class Tuck(val sig: Any, val until: Long)

    private val handler = Handler(Looper.getMainLooper())

    val settings = IslandSettings(context)

    /** Liquid Glass for the Glass look; the island's view keeps it read and tells it when blur works. */
    val glass = IslandGlass(context)

    /** What the island shows now. */
    var state = IslandState.EMPTY
        private set

    /**
     * Set by the island's view: true while it can be seen (unlocked, status bar showing, shade
     * closed, not hidden for landscape or fullscreen). Conversations replace heads-ups only then.
     */
    var canShowNow = false
        set(value) {
            if (field == value) return
            field = value
            recompute()
        }

    /** The one 1 Hz tick for chronometers; it stops while the screen is off. */
    val tick = IslandTicker(handler)

    /** The screen is on. */
    val interactive: Boolean get() = tick.interactive

    val sound = IslandSound(tap, handler)

    /** Battery Saver keeps the music bars on their loop and the spectrum off the card. */
    var powerSave = false
        private set

    val cardSpectrum: Boolean get() = settings.cardSpectrum && !powerSave

    /** The app in front hid the status bar: fullscreen video and games. */
    var fullscreen = false
        private set

    var batteryLevel = -1
        private set
    val batteryPlugged: Boolean get() = plugged == true

    /** A swipe brought the hidden status bar back for a moment. */
    var revealed = false
        private set

    /** True while fullscreen Smart Quiet is active. */
    internal val fullscreenQuiet: Boolean
        get() = fullscreen && !revealed && settings.hideFullscreen

    /**
     * Set by the island's view: a message would be readable in the pill, or in a bubble beside
     * it. Conversations replace heads-ups only where they would be.
     */
    var pillRoom = false
        set(value) {
            if (field == value) return
            field = value
            recompute()
        }
    var bubbleRoom = false
        set(value) {
            if (field == value) return
            field = value
            recompute()
        }

    /** elapsedRealtime when the last recents animation, a swipe home among them, ended. */
    var recentsEndedAt = 0L
        private set

    /** The app in front, which the island steps aside for. */
    internal var topPackage: String? = null
        private set

    /** Keys whose card is open: they stay while it shows. */
    internal val openCards = HashSet<String>()

    /**
     * A glass card still over the pill or bubble it grew out of: glass shows what's under it, so
     * the island leaves that body out until the card has nearly folded back into it.
     */
    var covering: String? = null
        private set

    internal val onImage: (Bitmap?) -> Unit = { recompute() }

    private val photos = IslandPhotos(context, launcherApps, bgExecutor, handler)
    private val notifications = IslandNotifications(context, this, notifPipeline, interruptions,
        headsUpManager, headsUpViewBinder, power, protection, users, photos, bgExecutor, handler)
    private val listeners = ArrayList<Listener>()
    private val recomputeNow = Runnable { recompute() }
    private var feed: List<NowBarItem> = emptyList()
    private var previous = HashMap<String, IslandItem>()
    private val tucked = HashMap<String, Tuck>()
    private var swapped: Pair<String, String>? = null
    private var cycleHeadKey: String? = null
    private var cycleAt = 0L
    // The island folded into the ring around the camera: what each item showed then, so one
    // that comes or shows something new opens it again.
    private var fold: Map<String, Any>? = null
    private val drafts = HashMap<String, CharSequence>()
    private val fakes = LinkedHashMap<String, Fake>()
    private val timerLengths = HashMap<String, Long>()
    private val arts = HashMap<String, Pair<Bitmap, Bitmap>>()
    private val owned = WeakHashMap<Drawable, Drawable>()
    private val glyphs = HashMap<Int, Drawable?>()
    private val appIcons = object : LinkedHashMap<String, Drawable?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Drawable?>) =
            size > APP_ICONS
    }
    private val iconsLoading = HashSet<String>()
    private val appLabels = object : LinkedHashMap<String, CharSequence?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CharSequence?>) =
            size > APP_ICONS
    }
    private val labelsLoading = HashMap<String, ArrayList<() -> Unit>>()
    private var listening = false
    private var btListening = false
    private var hotspotListening = false
    private var vpnListening = false
    private var ambientListening = false
    private var castListening = false
    private var dndListening = false
    private var clipboardListening = false
    private var owner = ""
    private var bounds = ""

    private var plugged: Boolean? = null
    private var plugAt = 0L
    private var lowBatteryLevel = -1
    private var lowBatteryAt = 0L
    private var lowBatteryNotifiedThreshold = Int.MAX_VALUE
    private var castDevice: CastDevice? = null
    private var dndFilter = NotificationManager.INTERRUPTION_FILTER_ALL
    private var dndAt = 0L
    private var clipboardPreview: String? = null
    private var clipboardSensitive = false
    private var clipboardAt = 0L
    private val budsSeen = HashMap<String, Long>()
    private val budsWatched = HashMap<String, CachedBluetoothDevice>()
    private val budsMeta = HashMap<String, IslandBudMeta>()
    private var budsInitialized = false
    private var hotspotEnabled = false
    private var hotspotClients = 0
    private var hotspotOnAt = 0L
    private var vpnEnabled = false
    private var vpnName: String? = null
    private var nowPlayingTitle: String? = null
    private var nowPlayingArtist: String? = null
    private var nowPlayingIntent: PendingIntent? = null
    private var nowPlayingAt = 0L
    private var lastNowPlayingSig: String? = null
    private val nowPlaying by lazy { NowPlayingCover.get(context) }
    private val nowPlayingListener = NowPlayingCover.Listener { recompute() }
    private var nowPlayingGlyph: Pair<Int, Drawable>? = null
    private var unlockPendingAt = 0L
    private var unlockAt = 0L
    private var slider: Slider? = null
    private var lastSliderAt = 0L
    private var lastRingerMode = -1
    private var screenRecordActive = false
    private var screenRecordCountdown = 0
    private var screenRecordStartedAt = 0L
    private var screenRecordAt = 0L
    private var torchOnAt = 0L
    private var torchIgnored = false
    private var torchId: String? = null
    private var torchLevel = 0
    private var torchMax = 0
    private var topPending = false
    private var topDirty = false
    private var computing = false
    private var fakeBitmap: Bitmap? = null

    private val sliderAction = context.getString(R.string.config_alertSliderIntent)

    private val feedListener = NowBarRepository.IslandListener { items ->
        feed = items
        val torchOn = items.any { it.type == NowBarType.FLASHLIGHT }
        if (torchOn && torchOnAt == 0L) {
            torchOnAt = SystemClock.elapsedRealtime()
            // Flash alerts blink the torch while a call rings.
            torchIgnored = notifications.ringing()
        } else if (!torchOn) {
            torchOnAt = 0L
            torchIgnored = false
        }
        recompute()
    }

    private val batteryCallback = object : BatteryController.BatteryStateChangeCallback {
        override fun onBatteryLevelChanged(level: Int, pluggedIn: Boolean, charging: Boolean) {
            val was = plugged
            plugged = pluggedIn
            if (level != batteryLevel || pluggedIn != was) {
                batteryLevel = level
                listeners.toList().forEach { it.onBatteryChanged() }
            }
            var changed = false
            // The first report is how it was, not a plug-in or crossing.
            if (was == false && pluggedIn) {
                plugAt = SystemClock.elapsedRealtime()
                changed = true
            } else if (!pluggedIn && was == true) {
                plugAt = 0L
                changed = true
            }
            if (pluggedIn || level > LOW_BATTERY_RESET) {
                lowBatteryNotifiedThreshold = Int.MAX_VALUE
                if (pluggedIn && lowBatteryAt > 0L) {
                    lowBatteryAt = 0L
                    changed = true
                }
            } else if (!pluggedIn && level in 1..LOW_BATTERY_WARN) {
                val threshold = if (level <= LOW_BATTERY_CRIT) LOW_BATTERY_CRIT else LOW_BATTERY_WARN
                if (was == null) {
                    lowBatteryNotifiedThreshold = threshold
                } else if (threshold < lowBatteryNotifiedThreshold) {
                    lowBatteryNotifiedThreshold = threshold
                    lowBatteryLevel = level
                    lowBatteryAt = SystemClock.elapsedRealtime()
                    changed = true
                } else if (lowBatteryAt > 0L && lowBatteryLevel != level) {
                    lowBatteryLevel = level
                    changed = true
                }
            }
            if (changed) recompute()
        }

        override fun onPowerSaveChanged(isPowerSave: Boolean) {
            if (powerSave == isPowerSave) return
            powerSave = isPowerSave
            syncSound()
            listeners.toList().forEach { it.onConditionsChanged() }
        }
    }

    private val castCallback = CastController.Callback {
        handler.post { syncCastDevice() }
    }

    private val dndReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val filter = nm.currentInterruptionFilter
            if (filter == dndFilter) return
            dndFilter = filter
            dndAt = if (filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN) {
                SystemClock.elapsedRealtime()
            } else {
                0L
            }
            recompute()
        }
    }

    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!clipboardListening || !settings.shows(IslandSettings.ID_CLIPBOARD)) {
            return@OnPrimaryClipChangedListener
        }
        val cm = context.getSystemService(ClipboardManager::class.java)
            ?: return@OnPrimaryClipChangedListener
        val clip = runCatching { cm.primaryClip }.getOrNull()
            ?: return@OnPrimaryClipChangedListener
        val sensitive = clip.description?.extras?.getBoolean(
            ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        val preview = if (sensitive) {
            null
        } else if (clip.itemCount > 0) {
            clip.getItemAt(0)?.text?.toString()?.trim()?.replace('\n', ' ')
                ?.takeIf { it.isNotEmpty() }?.take(CLIPBOARD_PREVIEW_MAX)
        } else {
            null
        }
        clipboardSensitive = sensitive
        clipboardPreview = preview
        clipboardAt = SystemClock.elapsedRealtime()
        recompute()
    }

    private val btMetaListener = BluetoothAdapter.OnMetadataChangedListener { device, key, _ ->
        when (key) {
            BluetoothDevice.METADATA_MAIN_ICON,
            BluetoothDevice.METADATA_UNTETHERED_LEFT_BATTERY,
            BluetoothDevice.METADATA_UNTETHERED_RIGHT_BATTERY,
            BluetoothDevice.METADATA_UNTETHERED_CASE_BATTERY,
            BluetoothDevice.METADATA_UNTETHERED_LEFT_CHARGING,
            BluetoothDevice.METADATA_UNTETHERED_RIGHT_CHARGING,
            BluetoothDevice.METADATA_UNTETHERED_CASE_CHARGING -> {
                val addr = device?.address ?: return@OnMetadataChangedListener
                handler.post {
                    val dev = budsWatched[addr] ?: return@post
                    refreshBluetoothMeta(addr, dev)
                }
            }
        }
    }

    private val bluetoothCallback = object : BluetoothController.Callback {
        override fun onBluetoothStateChange(enabled: Boolean) {
            handler.post { syncBluetoothDevices(enabled) }
        }

        override fun onBluetoothDevicesChanged() {
            handler.post { syncBluetoothDevices(bluetoothController.isBluetoothEnabled) }
        }
    }

    private val hotspotCallback = object : HotspotController.Callback {
        override fun onHotspotChanged(enabled: Boolean, numDevices: Int) {
            handler.post {
                if (hotspotEnabled == enabled && hotspotClients == numDevices) return@post
                if (enabled && !hotspotEnabled) hotspotOnAt = SystemClock.elapsedRealtime()
                else if (!enabled) hotspotOnAt = 0L
                hotspotEnabled = enabled
                hotspotClients = numDevices
                recompute()
            }
        }
    }

    private val securityCallback = SecurityController.SecurityControllerCallback {
        handler.post {
            val on = securityController.isVpnEnabled
            val name = securityController.primaryVpnName ?: securityController.workProfileVpnName
            if (vpnEnabled == on && vpnName == name) return@post
            vpnEnabled = on
            vpnName = name
            recompute()
        }
    }

    private val ambientReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_AMBIENT_INDICATION_HIDE -> {
                    nowPlayingTitle = null
                    nowPlayingArtist = null
                    nowPlayingIntent = null
                    nowPlayingAt = 0L
                    recompute()
                }
                ACTION_AMBIENT_INDICATION_SHOW -> {
                    val song = intent.getCharSequenceExtra(EXTRA_AMBIENT_SONG_TITLE)?.toString()?.trim()
                    val artist = intent.getCharSequenceExtra(EXTRA_AMBIENT_ARTIST_NAME)?.toString()?.trim()
                    val text = intent.getCharSequenceExtra(EXTRA_AMBIENT_TEXT)?.toString()?.trim()
                    val title = song?.takeIf { it.isNotEmpty() } ?: text?.takeIf { it.isNotEmpty() } ?: return
                    onNowPlaying(title, artist?.takeIf { it.isNotEmpty() },
                        intent.getParcelableExtra(EXTRA_AMBIENT_OPEN_INTENT, PendingIntent::class.java))
                }
            }
        }
    }

    private val updateCallback = object : KeyguardUpdateMonitorCallback() {
        override fun onBiometricAuthenticated(
            userId: Int,
            biometricSourceType: BiometricSourceType,
            isStrongBiometric: Boolean,
        ) {
            if (keyguardStateController.isShowing) unlockPendingAt = SystemClock.elapsedRealtime()
        }

        override fun onStartedGoingToSleep(why: Int) {
            unlockPendingAt = 0L
        }

        // The calls whose heads-up the island holds go full screen with CentralSurfaces' heads-ups:
        // as a dream starts, as the keyguard shows and as the screen starts going off.
        override fun onDreamingStateChanged(dreaming: Boolean) {
            if (dreaming) notifications.escalate()
        }
    }

    // Before the keyguard closes the card, which would give the heads-up back.
    private val barStateListener = object : StatusBarStateController.StateListener {
        override fun onStatePreChange(oldState: Int, newState: Int) {
            if (newState == StatusBarState.KEYGUARD) notifications.escalate()
        }
    }

    // Called once the new user's profiles are known, so the rescan keeps only theirs.
    private val userListener = object : NotificationLockscreenUserManager.UserChangedListener {
        override fun onUserChanged(userId: Int) = switchUser()
    }

    // The lock opens in the island once the keyguard is gone, so all of it is seen.
    private val keyguardCallback = object : KeyguardStateController.Callback {
        override fun onKeyguardShowingChanged() {
            if (keyguardStateController.isShowing) return
            val pending = unlockPendingAt
            unlockPendingAt = 0L
            val now = SystemClock.elapsedRealtime()
            if (pending > 0L && now - pending < UNLOCK_PENDING_MS) {
                unlockAt = now
                recompute()
            }
        }
    }

    private val wakefulnessObserver = object : WakefulnessLifecycle.Observer {
        // Before going to sleep closes the card, which would give the heads-up back.
        override fun onStartedGoingToSleep() = notifications.escalate()

        override fun onStartedWakingUp() {
            tick.interactive = true
            syncSound()
            listeners.toList().forEach { it.onConditionsChanged() }
        }

        override fun onFinishedGoingToSleep() {
            tick.interactive = false
            syncSound()
            listeners.toList().forEach { it.onConditionsChanged() }
        }
    }

    private val commandCallbacks = object : CommandQueue.Callbacks {
        override fun onSystemBarAttributesChanged(
            displayId: Int,
            appearance: Int,
            appearanceRegions: Array<AppearanceRegion>?,
            navbarColorManagedByIme: Boolean,
            behavior: Int,
            requestedVisibleTypes: Int,
            packageName: String?,
            letterboxDetails: Array<LetterboxDetails>?,
        ) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val hidden = requestedVisibleTypes and WindowInsets.Type.statusBars() == 0
            if (hidden == fullscreen) return
            fullscreen = hidden
            if (!hidden) revealed = false
            recompute()
            listeners.toList().forEach { it.onConditionsChanged() }
        }

        override fun showTransient(displayId: Int, types: Int, isGestureOnSystemBar: Boolean) =
            transient(displayId, types, shown = true)

        override fun abortTransient(displayId: Int, types: Int) =
            transient(displayId, types, shown = false)

        override fun onRecentsAnimationStateChanged(running: Boolean) {
            if (running) return
            recentsEndedAt = SystemClock.elapsedRealtime()
            // Home is in front once a swipe home ends; the task stack only says so ~100 ms later.
            if (listening) readTopTask()
        }
    }

    private val taskListener = object : TaskStackChangeListener {
        override fun onTaskStackChanged() = readTopTask()
    }

    private val torchCallback = object : CameraManager.TorchCallback() {
        // Called on the background executor.
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            val max = if (enabled) maxTorchLevel(cameraId) else 0
            val level = if (max > 1) torchLevelOf(cameraId) else 0
            handler.post {
                if (!listening) return@post
                if (enabled) {
                    torchId = cameraId
                    torchMax = max
                    torchLevel = level
                } else if (cameraId == torchId) {
                    torchLevel = 0
                }
                recompute()
            }
        }

        override fun onTorchStrengthLevelChanged(cameraId: String, newStrengthLevel: Int) {
            handler.post {
                if (!listening || cameraId != torchId || newStrengthLevel == torchLevel) return@post
                torchLevel = newStrengthLevel
                recompute()
            }
        }
    }

    private val sliderReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val s = sliderOf(intent) ?: return
            lastSliderAt = s.at
            slider = s
            recompute()
        }
    }

    private val ringerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val am = context.getSystemService(AudioManager::class.java) ?: return
            val mode = am.ringerModeInternal
            if (mode == lastRingerMode) return
            lastRingerMode = mode
            val now = SystemClock.elapsedRealtime()
            // Hardware alert slider takes priority when it just fired.
            if (sliderAction.isNotEmpty() && now - lastSliderAt < SLIDER_PRIORITY_MS) return
            slider = ringerOf(mode, now) ?: return
            recompute()
        }
    }

    override fun start() {
        instance = this
        commandRegistry.registerCommand("island") { IslandCommand() }
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = applySettings()
        }
        for (key in IslandSettings.KEYS) {
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(key), false, observer, UserHandle.USER_ALL)
        }
        // Color edits only repaint text. Do not recompute activities or restart animations.
        val textObserver = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                if (settings.readTextColors()) listeners.toList().forEach { it.onTextColorsChanged() }
            }
        }
        for (key in IslandSettings.TEXT_KEYS) {
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(key), false, textObserver, UserHandle.USER_ALL)
        }
        // Liquid Glass's keys too: the Glass look follows its material, blur, tint and smoke.
        val glassObserver = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                if (settings.enabled) applySettings()
            }
        }
        for (key in GlassSettings.KEYS) {
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(key), false, glassObserver, UserHandle.USER_ALL)
        }
        notifications.start()
        nowBar.addIslandListener(feedListener)
        batteryController.addCallback(batteryCallback)
        keyguardUpdateMonitor.registerCallback(updateCallback)
        users.addUserChangedListener(userListener)
        keyguardStateController.addCallback(keyguardCallback)
        wakefulnessLifecycle.addObserver(wakefulnessObserver)
        barStateController.addCallback(barStateListener)
        commandQueue.addCallback(commandCallbacks)
        appScope.launch {
            screenRecordChipInteractor.screenRecordState.collect { sr ->
                handler.post { onScreenRecordState(sr) }
            }
        }
        tick.interactive = wakefulnessLifecycle.wakefulness != WakefulnessLifecycle.WAKEFULNESS_ASLEEP
        syncSound()
        // A System UI that died with the island up left Launcher3 a stale owner.
        bgExecutor.execute { writeOwner("", "") }
        listen(settings.enabled)
        if (settings.enabled) notifications.rescan()
        recompute()
    }

    private fun syncSound() {
        sound.allowed = interactive && !powerSave
    }

    private fun applySettings() {
        val wasOn = settings.enabled
        settings.read()
        listen(settings.enabled)
        updateSourceListeners()
        if (settings.enabled && !wasOn) notifications.rescan()
        if (!settings.enabled && wasOn) {
            notifications.clear()
            photos.clear()
            tucked.clear()
            fakes.clear()
            swapped = null
            cycleHeadKey = null
            cycleAt = 0L
            fold = null
            lowBatteryAt = 0L
            dndAt = 0L
            clipboardPreview = null
            clipboardSensitive = false
            clipboardAt = 0L
            setOwner(null, null)
        }
        recompute()
        listeners.toList().forEach { it.onConditionsChanged() }
    }

    /** Nothing of the last user's stays: their items, photos, drafts and tucks. */
    private fun switchUser() {
        settings.read()
        listen(settings.enabled)
        updateSourceListeners()
        notifications.clear()
        photos.clear()
        drafts.clear()
        tucked.clear()
        fakes.clear()
        swapped = null
        fold = null
        lowBatteryAt = 0L
        dndAt = 0L
        clipboardPreview = null
        clipboardSensitive = false
        clipboardAt = 0L
        // The new user's own owner may be stale from a System UI that died.
        owner = ""
        bounds = ""
        bgExecutor.execute { writeOwner("", "") }
        if (settings.enabled) notifications.rescan()
        recompute()
        listeners.toList().forEach { it.onConditionsChanged() }
    }

    private fun transient(displayId: Int, types: Int, shown: Boolean) {
        if (displayId != Display.DEFAULT_DISPLAY || types and WindowInsets.Type.statusBars() == 0 ||
            revealed == shown) {
            return
        }
        revealed = shown
        recompute()
        listeners.toList().forEach { it.onConditionsChanged() }
    }

    /** The task, torch and slider listeners run only while the island is on. */
    private fun listen(on: Boolean) {
        if (on == listening) return
        listening = on
        if (on) {
            taskStackChangeListeners.registerTaskStackListener(taskListener)
            readTopTask()
            // Connecting to the camera service can block while it starts.
            bgExecutor.execute { cameraManager.registerTorchCallback(bgExecutor, torchCallback) }
            if (sliderAction.isNotEmpty()) {
                context.registerReceiver(sliderReceiver, IntentFilter(sliderAction), null, handler,
                    Context.RECEIVER_NOT_EXPORTED)
            }
            lastRingerMode = context.getSystemService(AudioManager::class.java)?.ringerModeInternal ?: -1
            val ringerFilter = IntentFilter().apply {
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(AudioManager.INTERNAL_RINGER_MODE_CHANGED_ACTION)
            }
            context.registerReceiver(ringerReceiver, ringerFilter, null, handler,
                Context.RECEIVER_EXPORTED)
        } else {
            taskStackChangeListeners.unregisterTaskStackListener(taskListener)
            bgExecutor.execute { cameraManager.unregisterTorchCallback(torchCallback) }
            if (sliderAction.isNotEmpty()) runCatching { context.unregisterReceiver(sliderReceiver) }
            runCatching { context.unregisterReceiver(ringerReceiver) }
            topPackage = null
            torchId = null
        }
        updateSourceListeners()
    }

    /** Registers optional system listeners only while the island and their activity are enabled. */
    private fun updateSourceListeners() {
        val wantBt = listening && settings.shows(IslandSettings.ID_BUDS)
        if (wantBt != btListening) {
            btListening = wantBt
            if (wantBt) {
                bluetoothController.addCallback(bluetoothCallback)
                syncBluetoothDevices(bluetoothController.isBluetoothEnabled, initial = true)
            } else {
                bluetoothController.removeCallback(bluetoothCallback)
                clearBluetoothWatchers()
            }
        }
        val wantHotspot = listening && settings.shows(IslandSettings.ID_HOTSPOT)
        if (wantHotspot != hotspotListening) {
            hotspotListening = wantHotspot
            if (wantHotspot) {
                hotspotController.addCallback(hotspotCallback)
                hotspotEnabled = hotspotController.isHotspotEnabled
                hotspotClients = hotspotController.numConnectedDevices
                hotspotOnAt = if (hotspotEnabled) SystemClock.elapsedRealtime() else 0L
            } else {
                hotspotController.removeCallback(hotspotCallback)
                hotspotEnabled = false
                hotspotClients = 0
                hotspotOnAt = 0L
            }
        }
        val wantVpn = listening && settings.shows(IslandSettings.ID_VPN)
        if (wantVpn != vpnListening) {
            vpnListening = wantVpn
            if (wantVpn) {
                securityController.addCallback(securityCallback)
                vpnEnabled = securityController.isVpnEnabled
                vpnName = securityController.primaryVpnName ?: securityController.workProfileVpnName
            } else {
                securityController.removeCallback(securityCallback)
                vpnEnabled = false
                vpnName = null
            }
        }
        val wantAmbient = listening && settings.shows(IslandSettings.ID_NOW_PLAYING)
        if (wantAmbient != ambientListening) {
            ambientListening = wantAmbient
            nowPlaying.setWanted(KEY_NOW_PLAYING, wantAmbient)
            if (wantAmbient) {
                val ambientFilter = IntentFilter().apply {
                    addAction(ACTION_AMBIENT_INDICATION_SHOW)
                    addAction(ACTION_AMBIENT_INDICATION_HIDE)
                }
                context.registerReceiverAsUser(ambientReceiver, UserHandle.ALL, ambientFilter,
                    PERMISSION_AMBIENT_INDICATION, handler, Context.RECEIVER_EXPORTED)
                nowPlaying.addListener(nowPlayingListener)
            } else {
                runCatching { context.unregisterReceiver(ambientReceiver) }
                nowPlaying.removeListener(nowPlayingListener)
                nowPlayingTitle = null
                nowPlayingArtist = null
                nowPlayingIntent = null
                nowPlayingAt = 0L
            }
        }
        val wantCast = listening && settings.shows(IslandSettings.ID_CAST)
        if (wantCast != castListening) {
            castListening = wantCast
            if (wantCast) {
                castController.addCallback(castCallback)
                syncCastDevice()
            } else {
                castController.removeCallback(castCallback)
                castDevice = null
            }
        }
        val wantDnd = listening && settings.shows(IslandSettings.ID_DND)
        if (wantDnd != dndListening) {
            dndListening = wantDnd
            if (wantDnd) {
                dndFilter = context.getSystemService(NotificationManager::class.java)
                    ?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
                dndAt = 0L
                context.registerReceiver(dndReceiver,
                    IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED),
                    null, handler, Context.RECEIVER_EXPORTED)
            } else {
                runCatching { context.unregisterReceiver(dndReceiver) }
                dndAt = 0L
            }
        }
        val wantClipboard = listening && settings.shows(IslandSettings.ID_CLIPBOARD)
        if (wantClipboard != clipboardListening) {
            clipboardListening = wantClipboard
            val cm = context.getSystemService(ClipboardManager::class.java)
            if (wantClipboard) {
                cm?.addPrimaryClipChangedListener(clipboardListener)
            } else {
                cm?.removePrimaryClipChangedListener(clipboardListener)
                clipboardPreview = null
                clipboardSensitive = false
                clipboardAt = 0L
            }
        }
    }

    // Listeners

    /** [state] now, then each change, on the main thread. */
    fun addListener(listener: Listener) {
        listeners += listener
        listener.onIslandChanged(state)
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    // Gestures and cards

    /**
     * Sends [key] away. Music leaves the island and Quick Settings until it plays again, and pauses
     * if it was playing so it doesn't keep going with no controls. A ringing call stays hidden
     * until it's answered. Anything else stays hidden until what it shows changes or it ends, and
     * its notification is cleared too if the user asked for that.
     */
    fun dismiss(key: String): Boolean {
        val item = state.items.firstOrNull { it.key == key } ?: return false
        if (item.kind == IslandKind.MUSIC) {
            if (item.playing || item.controller?.playbackState?.isActive == true) {
                try {
                    item.controller?.transportControls?.pause()
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Couldn't pause ${item.packageName}", e)
                }
            }
            item.packageName?.let(players::dismiss)
            nowBar.hide(item.key)
            return true
        }
        if (item.kind == IslandKind.INCOMING_CALL) {
            tuck(key)
            return true
        }
        tucked[key] = Tuck(tuckSig(item), Long.MAX_VALUE)
        recompute()
        // Posted, as the collection can't change while it tells its listeners something.
        if (settings.swipeClears && item.kind != IslandKind.CALL) handler.post { clear(key) }
        return true
    }

    /** Clears [key]'s notification the way the shade does. An ongoing one stays. */
    private fun clear(key: String) {
        val entry = notifPipeline.getEntry(key) ?: return
        if (!entry.isClearable || entry.sbn.isNonDismissable) return
        notifCollection.dismissNotification(entry, DismissedByUserStats(
            NotificationStats.DISMISSAL_OTHER, NotificationStats.DISMISS_SENTIMENT_NEUTRAL,
            visibilityProvider.obtain(entry, true)))
    }

    /**
     * Hides [key] for [TUCK_MS], or until what it shows changes or it ends. A ringing call stays
     * hidden until it's answered: its own heads-up is back by then, and both would offer answer.
     */
    fun tuck(key: String) {
        val item = state.items.firstOrNull { it.key == key } ?: return
        val until = if (item.kind == IslandKind.INCOMING_CALL) Long.MAX_VALUE
            else SystemClock.elapsedRealtime() + TUCK_MS
        tucked[key] = Tuck(tuckSig(item), until)
        recompute()
    }

    /**
     * Folds the island into the ring around the camera, until a tap opens it, nothing lasting is
     * left in it, or something new comes: another item, a new message, an answered call, a goal.
     * Music stays folded from track to track, and brief items (unlock, the alert slider,
     * charging) show over it for their moment. Returns whether it folded: not in Ghost, which is
     * a ring already, nor while a call rings, as it needs its buttons.
     */
    fun minimize(key: String): Boolean {
        if (state.primary?.key != key || !canMinimize()) return false
        fold = previous.mapValues { foldSig(it.value) }
        recompute()
        return true
    }

    /** Whether the island can fold now, around the pill's item. */
    fun canMinimize(): Boolean {
        val item = state.primary ?: return false
        return fold == null && settings.look != IslandSettings.LOOK_GHOST && !item.transient &&
            state.items.none { it.kind == IslandKind.INCOMING_CALL }
    }

    /** Opens a folded island. */
    fun expand() {
        if (fold == null) return
        fold = null
        recompute()
    }

    /** Whether [item] shows folded when it holds the pill: the island is, and it isn't brief. */
    fun foldsAround(item: IslandItem): Boolean = fold != null && !item.transient

    /** What has to change for a folded island to open: as a tuck, but music keeps it folded. */
    private fun foldSig(item: IslandItem): Any =
        if (item.kind == IslandKind.MUSIC) item.kind else tuckSig(item)

    /** The bubble's item takes the pill and the pill's the bubble, until the pair changes. */
    fun swap() {
        val primary = state.primary ?: return
        val secondary = state.secondary ?: return
        swapped = secondary.key to primary.key
        recompute()
    }

    /**
     * Cycles the collapsed multi-capsule stack forward ([dir] > 0) or backward ([dir] < 0)
     * across all active items without opening the expanded card pager.
     */
    fun cycle(dir: Int): Boolean {
        if (dir == 0 || state.items.size < 2) return false
        val base = previous.values.filter { shows(it) }.sortedWith(ORDER)
        if (base.size < 2) return false
        val currentKey = state.primary?.key ?: base.first().key
        val curIdx = base.indexOfFirst { it.key == currentKey }.coerceAtLeast(0)
        val step = if (dir > 0) 1 else -1
        val nextIdx = (curIdx + step + base.size) % base.size
        swapped = null
        cycleHeadKey = if (nextIdx == 0) null else base[nextIdx].key
        cycleAt = SystemClock.elapsedRealtime()
        recompute()
        return true
    }

    /** [key]'s card opened: it stays while the card shows, and its unread count clears. */
    fun openedCard(key: String) {
        openCards += key
        notifications.markRead(key)
        recompute()
        listeners.toList().forEach { it.onConditionsChanged() }
    }

    fun shownCard(key: String) {
        if (canShowNow && key in openCards) notifications.holdHeadsUp(key)
    }

    /** [key]'s glass card covers its pill or bubble now, or with [covers] false no longer. */
    fun coverCard(key: String, covers: Boolean) {
        val now = if (covers) key else covering?.takeIf { it != key }
        if (now == covering) return
        covering = now
        listeners.toList().forEach { it.onConditionsChanged() }
    }

    fun closedCard(key: String, acted: Boolean) {
        if (!openCards.remove(key)) return
        recompute()
        notifications.releaseHeadsUp(key, acted)
        listeners.toList().forEach { it.onConditionsChanged() }
    }

    /** The pill can show [key] ringing, with its answer and decline. */
    internal fun pillAnswers(key: String): Boolean {
        val p = state.primary ?: return false
        return canShowNow && settings.look != IslandSettings.LOOK_GHOST && p.key == key &&
            p.kind == IslandKind.INCOMING_CALL && p.answer != null && p.decline != null
    }

    /** The island shows slider moves now, so the device's own slider dialog stays down. */
    fun showsSlider(): Boolean = canShowNow && sliderAction.isNotEmpty() &&
        settings.shows(IslandSettings.ID_SLIDER) && settings.look != IslandSettings.LOOK_GHOST

    /** The half-typed reply kept for [key]'s conversation. */
    fun draft(key: String): CharSequence? = drafts[key]

    fun setDraft(key: String, text: CharSequence?) {
        if (text.isNullOrEmpty()) drafts.remove(key) else drafts[key] = text
    }

    /** The caller's or sender's photo, or album art, at [IslandPhotos.CARD] px; null and [onLoaded] later. */
    fun cardImage(item: IslandItem, onLoaded: (Bitmap?) -> Unit): Bitmap? {
        if (item.kind == IslandKind.NOW_PLAYING) return item.art?.let { nowPlaying.coverFor(item.title) }
        if (item.kind == IslandKind.MUSIC || item.kind == IslandKind.NAVIGATION) {
            val raw = item.source?.art ?: return null
            val id = "card:${item.key}:${raw.generationId}:${raw.width}x${raw.height}"
            return photos.get(id, IslandPhotos.CARD,
                { photos.scaled(raw, IslandPhotos.CARD) }, onLoaded)
        }
        if (item.kind == IslandKind.BUDS) {
            val addr = item.deviceAddress ?: return null
            val uri = budsMeta[addr]?.iconUri ?: return null
            return photos.get("bt_card:$addr:$uri", IslandPhotos.CARD,
                { IslandBluetoothMeta.decodeArtwork(context, uri) }, onLoaded)
        }
        return notifications.cardPhoto(item.key, onLoaded)
    }

    /** A queued song's own cover at [IslandPhotos.ROW] px; null and [onLoaded] later. */
    fun songImage(player: MediaController, song: IslandSong, onLoaded: (Bitmap?) -> Unit): Bitmap? {
        val about = song.about
        if (about.iconBitmap == null && about.iconUri == null) return null
        val user = UserHandle.getUserHandleForUid(player.sessionToken.uid)
        return photos.get("song:${player.packageName}:${song.id}:${song.title}:${about.iconUri}",
            IslandPhotos.ROW, { photos.fromSong(about, user, IslandPhotos.ROW) }, onLoaded)
    }

    /** Downscaled [IslandPhotos.BACKDROP] px album art for MusicCard blur; null and [onLoaded] later. */
    fun backdropImage(item: IslandItem, onLoaded: (Bitmap?) -> Unit): Bitmap? {
        val raw = item.source?.art ?: item.art ?: return null
        val id = "backdrop:${item.key}:${raw.generationId}:${raw.width}x${raw.height}"
        return photos.get(id, IslandPhotos.BACKDROP,
            { photos.blurred(raw, IslandPhotos.BACKDROP) }, onLoaded)
    }

    /**
     * The package behind the pill and its bounds in portrait screen pixels, for Launcher3; null
     * when the island shows nothing. Written off the main thread, only when it changes.
     */
    fun setOwner(packageName: String?, rect: Rect?) {
        val o = packageName ?: ""
        val b = if (packageName != null && rect != null) {
            "${rect.left},${rect.top},${rect.right},${rect.bottom}"
        } else {
            ""
        }
        if (o == owner && b == bounds) return
        owner = o
        bounds = b
        bgExecutor.execute { writeOwner(o, b) }
    }

    // Background thread: bounds first, so Launcher3 finds them with the owner.
    private fun writeOwner(o: String, b: String) {
        val resolver = context.contentResolver
        if (Settings.System.getStringForUser(resolver, IslandSettings.KEY_BOUNDS,
                UserHandle.USER_CURRENT).orEmpty() != b) {
            Settings.System.putStringForUser(resolver, IslandSettings.KEY_BOUNDS, b,
                UserHandle.USER_CURRENT)
        }
        if (Settings.System.getStringForUser(resolver, IslandSettings.KEY_OWNER,
                UserHandle.USER_CURRENT).orEmpty() != o) {
            Settings.System.putStringForUser(resolver, IslandSettings.KEY_OWNER, o,
                UserHandle.USER_CURRENT)
        }
    }

    // Actions

    /** Opens [item]'s app, growing out of the pill or bubble [controller] names; false if it has none. */
    fun open(item: IslandItem, controller: ActivityTransitionAnimator.Controller? = null): Boolean {
        val intent = item.contentIntent
        if (intent != null) {
            activityStarter.postStartActivityDismissingKeyguard(intent, controller)
            reportClick(item.key)
            return true
        }
        val launch = launchIntent(item) ?: return false
        activityStarter.postStartActivityDismissingKeyguard(
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0, controller)
        return true
    }

    /** Whether [open] has an app to open for [item]. */
    fun opens(item: IslandItem): Boolean = item.contentIntent != null || launchIntent(item) != null

    private fun launchIntent(item: IslandItem): Intent? =
        item.packageName?.let { context.packageManager.getLaunchIntentForPackage(it) }

    /** Runs the item's primary action (play/pause, torch off, stop recording, etc.). */
    fun performPrimaryAction(item: IslandItem): Boolean {
        return when (item.kind) {
            IslandKind.MUSIC -> {
                val controls = item.controller?.transportControls ?: return false
                val playing = item.controller.playbackState?.isActive ?: item.playing
                if (playing) controls.pause() else controls.play()
                true
            }
            IslandKind.FLASHLIGHT -> {
                torchOff()
                true
            }
            IslandKind.SCREEN_RECORD -> {
                stopScreenRecording()
                true
            }
            IslandKind.HOTSPOT -> {
                setHotspotEnabled(false)
                true
            }
            IslandKind.VPN -> {
                disconnectVpn()
                true
            }
            IslandKind.CAST -> {
                stopCasting(item.castDeviceId)
                true
            }
            IslandKind.LOW_BATTERY -> {
                setBatterySaverEnabled(true)
                true
            }
            IslandKind.DND -> {
                turnOffDnd()
                true
            }
            IslandKind.INCOMING_CALL -> {
                val a = item.answer ?: return false
                perform(a)
                true
            }
            IslandKind.CALL -> {
                val h = item.hangUp ?: return false
                perform(h)
                true
            }
            IslandKind.MESSAGE -> {
                val m = item.markAsRead
                if (m != null) {
                    markAsRead(item)
                    true
                } else {
                    val first = item.actions.firstOrNull() ?: return false
                    perform(first)
                    true
                }
            }
            else -> {
                val first = item.actions.firstOrNull() ?: return false
                perform(first)
                true
            }
        }
    }

    /** Runs a button: its own code, an activity through the keyguard, or a broadcast. */
    fun perform(action: IslandAction) {
        action.run?.let {
            it()
            return
        }
        val intent = action.intent ?: return
        if (intent.isActivity) {
            activityStarter.postStartActivityDismissingKeyguard(intent)
        } else {
            send(intent, null)
        }
    }

    fun answer(item: IslandItem) {
        item.answer?.let(::perform)
    }

    fun decline(item: IslandItem) {
        item.decline?.let(::perform)
    }

    fun hangUp(item: IslandItem) {
        item.hangUp?.let(::perform)
    }

    fun markAsRead(item: IslandItem) {
        item.markAsRead?.let(::perform)
        notifications.markRead(item.key)
        recompute()
    }

    /**
     * Sends [text] through the conversation's reply action, as the shade's reply box does;
     * [fromChoice] for one of [IslandReply.choices]. False if the app no longer takes it.
     */
    fun sendReply(item: IslandItem, text: CharSequence, fromChoice: Boolean = false): Boolean {
        val reply = item.reply ?: return false
        if (text.isBlank()) return false
        val fillIn = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(reply.remoteInputs, fillIn,
            Bundle().apply { putString(reply.input.resultKey, text.toString()) })
        RemoteInput.setResultsSource(fillIn,
            if (fromChoice) RemoteInput.SOURCE_CHOICE else RemoteInput.SOURCE_FREE_FORM_INPUT)
        if (!send(reply.intent, fillIn)) return false
        if (notifPipeline.getEntry(item.key) != null) {
            bgExecutor.execute {
                try {
                    barService.onNotificationDirectReplied(item.key)
                } catch (e: RemoteException) {
                    // System server went away; nothing to tell.
                }
            }
        }
        drafts.remove(item.key)
        notifications.markRead(item.key)
        recompute()
        return true
    }

    fun stopScreenRecording() {
        screenRecordChipInteractor.stopRecording()
    }

    fun disconnectBluetooth(address: String) {
        bluetoothController.connectedDevices.firstOrNull { it.address == address }?.disconnect()
    }

    fun openBluetoothSettings() {
        activityStarter.postStartActivityDismissingKeyguard(
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0)
    }

    fun setHotspotEnabled(enabled: Boolean) {
        hotspotController.setHotspotEnabled(enabled)
    }

    fun openHotspotSettings() {
        activityStarter.postStartActivityDismissingKeyguard(
            Intent(Settings.ACTION_WIFI_TETHER_SETTING).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0)
    }

    fun disconnectVpn() {
        securityController.disconnectPrimaryVpn()
    }

    fun openVpnSettings() {
        activityStarter.postStartActivityDismissingKeyguard(
            Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0)
    }

    fun stopCasting(deviceId: String? = null) {
        val target = castController.castDevices.firstOrNull {
            it.isCasting && (deviceId == null || it.id == deviceId)
        } ?: castDevice ?: return
        castController.stopCasting(target, StopReason.STOP_QS_TILE)
    }

    fun openCastSettings() {
        activityStarter.postStartActivityDismissingKeyguard(
            Intent(Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0)
    }

    fun isBatterySaverEnabled(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true

    fun setBatterySaverEnabled(enabled: Boolean): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java)?.setPowerSaveModeEnabled(enabled) ?: false
    }.getOrDefault(false)

    fun openBatterySettings() {
        activityStarter.postStartActivityDismissingKeyguard(
            Intent(Intent.ACTION_POWER_USAGE_SUMMARY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0)
    }

    fun turnOffDnd() {
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        }
        dndFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        dndAt = 0L
        recompute()
    }

    fun openDndSettings() {
        activityStarter.postStartActivityDismissingKeyguard(
            Intent(Settings.ACTION_ZEN_MODE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0)
    }

    private fun syncCastDevice() {
        if (!castListening) return
        val devices = castController.castDevices
        val active = devices.firstOrNull { it.state == CastDevice.CastState.Connected }
            ?: devices.firstOrNull { it.isCasting }
        if (active?.id == castDevice?.id && active?.name == castDevice?.name &&
            active?.state == castDevice?.state) {
            return
        }
        castDevice = active
        recompute()
    }

    internal fun onNowPlaying(title: String, artist: String?, intent: PendingIntent?) {
        val sig = "$title|$artist"
        if (sig == lastNowPlayingSig && nowPlayingAt > 0L) return
        lastNowPlayingSig = sig
        nowPlayingTitle = title
        nowPlayingArtist = artist
        nowPlayingIntent = intent
        nowPlayingAt = SystemClock.elapsedRealtime()
        recompute()
    }

    private fun nowPlayingGlyph(style: Int): Drawable {
        nowPlayingGlyph?.takeIf { it.first == style }?.let { return it.second }
        val size = (GLYPH_DP * context.resources.displayMetrics.density).toInt()
        return NowPlayingIcons.glyph(style, size).also { nowPlayingGlyph = style to it }
    }

    private fun nowPlayingActions(song: String): List<IslandAction> {
        if (!nowPlaying.matches(song)) return emptyList()
        val like = nowPlaying.favoritingIntent?.let {
            IslandAction(context.getString(
                if (nowPlaying.favorite) R.string.rr_island_liked else R.string.rr_island_like),
                run = { nowPlaying.like() })
        }
        val play = nowPlaying.playIntent?.let {
            IslandAction(context.getString(R.string.rr_island_play), intent = it)
        }
        return listOfNotNull(like, play)
    }

    private fun syncBluetoothDevices(enabled: Boolean, initial: Boolean = false) {
        if (!btListening || !enabled) {
            clearBluetoothWatchers()
            recompute()
            return
        }
        val connected = bluetoothController.connectedDevices.filter { it.isConnected }
        val activeAddrs = connected.mapTo(HashSet()) { it.address }
        val removed = budsWatched.keys.filter { it !in activeAddrs }
        for (addr in removed) {
            budsWatched.remove(addr)?.let {
                runCatching { bluetoothController.removeOnMetadataChangedListener(it, btMetaListener) }
            }
            budsSeen.remove(addr)
            budsMeta.remove(addr)
        }
        val now = SystemClock.elapsedRealtime()
        for (dev in connected) {
            val addr = dev.address ?: continue
            if (addr !in budsWatched) {
                budsWatched[addr] = dev
                runCatching {
                    bluetoothController.addOnMetadataChangedListener(dev, bgExecutor, btMetaListener)
                }
            } else {
                budsWatched[addr] = dev
            }
            if (addr !in budsSeen) {
                // Existing connections on start do not pop a connect toast.
                budsSeen[addr] = if (initial || !budsInitialized) 0L else now
            }
            refreshBluetoothMeta(addr, dev)
        }
        budsInitialized = true
        recompute()
    }

    private fun refreshBluetoothMeta(addr: String, dev: CachedBluetoothDevice) {
        bgExecutor.execute {
            val meta = IslandBluetoothMeta.readMeta(dev)
            handler.post {
                if (budsWatched[addr] !== dev) return@post
                if (budsMeta[addr] == meta) return@post
                budsMeta[addr] = meta
                recompute()
            }
        }
    }

    private fun clearBluetoothWatchers() {
        for (dev in budsWatched.values) {
            runCatching { bluetoothController.removeOnMetadataChangedListener(dev, btMetaListener) }
        }
        budsWatched.clear()
        budsSeen.clear()
        budsMeta.clear()
        budsInitialized = false
    }

    fun setRingerMode(sliderMode: Int) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val target = when (sliderMode) {
            IslandItem.SLIDER_RING -> AudioManager.RINGER_MODE_NORMAL
            IslandItem.SLIDER_VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
            IslandItem.SLIDER_SILENT -> AudioManager.RINGER_MODE_SILENT
            else -> return
        }
        am.ringerModeInternal = target
        lastRingerMode = target
        slider = ringerOf(target, SystemClock.elapsedRealtime())
        recompute()
    }

    private fun onScreenRecordState(sr: ScreenRecordChipModel) {
        when (sr) {
            is ScreenRecordChipModel.DoingNothing -> {
                if (!screenRecordActive) return
                screenRecordActive = false
                screenRecordCountdown = 0
                screenRecordStartedAt = 0L
            }
            is ScreenRecordChipModel.Starting -> {
                screenRecordActive = true
                screenRecordCountdown = sr.millisUntilStarted.toCountdownSeconds().toInt().coerceIn(1, 3)
                screenRecordStartedAt = 0L
                screenRecordAt = SystemClock.elapsedRealtime()
            }
            is ScreenRecordChipModel.Recording -> {
                screenRecordActive = true
                screenRecordCountdown = 0
                if (screenRecordStartedAt == 0L) screenRecordStartedAt = System.currentTimeMillis()
                screenRecordAt = SystemClock.elapsedRealtime()
            }
        }
        recompute()
    }

    fun torchOn() = flashlightController.setFlashlight(true)

    fun torchOff() = flashlightController.setFlashlight(false)

    /** Sets the torch's strength, 1 to [IslandItem.torchMax]; the torch turns on at it. */
    fun setTorchLevel(level: Int) {
        val id = torchId ?: return
        val max = torchMax
        if (max <= 1) return
        val value = level.coerceIn(1, max)
        if (value != torchLevel) {
            torchLevel = value
            recompute()
        }
        bgExecutor.execute {
            try {
                cameraManager.turnOnTorchWithStrengthLevel(id, value)
            } catch (e: Exception) {
                Log.w(TAG, "Torch strength not set", e)
            }
        }
    }

    /**
     * Tells the notification manager the way a tap in the shade does, so auto-cancel and the
     * ranking follow. Only for items that are notifications.
     */
    private fun reportClick(key: String) {
        val entry = notifPipeline.getEntry(key) ?: return
        val visibility = visibilityProvider.obtain(entry, true)
        bgExecutor.execute { clickNotifier.onNotificationClick(key, visibility) }
    }

    private fun send(intent: PendingIntent, fillIn: Intent?): Boolean {
        val options = ActivityOptions.makeBasic()
        options.setPendingIntentBackgroundActivityStartMode(
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        return try {
            intent.send(context, 0, fillIn, null, null, null, options.toBundle())
            true
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "Action gone", e)
            false
        }
    }

    // Shared with IslandNotifications

    internal fun onRemoved(key: String) {
        drafts.remove(key)
        recompute()
    }

    internal fun glyph(res: Int): Drawable? = glyphs.getOrPut(res) { context.getDrawable(res) }

    /** The app's icon, or null while it loads on the background executor. */
    internal fun appIcon(packageName: String?): Drawable? {
        packageName ?: return null
        if (appIcons.containsKey(packageName)) return appIcons[packageName]
        if (iconsLoading.add(packageName)) {
            bgExecutor.execute {
                val icon = try {
                    context.packageManager.getApplicationIcon(packageName)
                } catch (e: PackageManager.NameNotFoundException) {
                    null
                }
                handler.post {
                    iconsLoading.remove(packageName)
                    appIcons[packageName] = icon
                    recompute()
                }
            }
        }
        return null
    }

    /** The app's label, or null and [onLoaded] later while it loads on the background executor. */
    internal fun appLabel(packageName: String?, onLoaded: (() -> Unit)? = null): CharSequence? {
        packageName ?: return null
        if (appLabels.containsKey(packageName)) return appLabels[packageName]
        val loading = labelsLoading[packageName]
        val waiting = loading ?: ArrayList<() -> Unit>().also { labelsLoading[packageName] = it }
        if (onLoaded != null) waiting += onLoaded
        if (loading == null) {
            bgExecutor.execute {
                val label = try {
                    context.packageManager.getApplicationLabel(
                        context.packageManager.getApplicationInfo(packageName, 0))
                } catch (e: PackageManager.NameNotFoundException) {
                    null
                }
                handler.post {
                    labelsLoading.remove(packageName)
                    appLabels[packageName] = label
                    recompute()
                    waiting.forEach { it() }
                }
            }
        }
        return null
    }

    // Merging

    internal fun recompute() {
        handler.removeCallbacks(recomputeNow)
        // A listener that taps back in (canShowNow, tuck, swap) gets the next pass.
        if (computing) {
            handler.post(recomputeNow)
            return
        }
        computing = true
        try {
            merge()
        } finally {
            computing = false
        }
    }

    private fun merge() {
        val now = SystemClock.elapsedRealtime()
        var next = Long.MAX_VALUE
        val wake = { at: Long -> if (at > now && at < next) next = at }
        val all = ArrayList<IslandItem>()
        if (settings.enabled) {
            notifications.collect(now, feed, all, wake)
            for (item in feed) fromFeed(item, now, wake)?.let(all::add)
            transients(now, all, wake)
            val it = fakes.values.iterator()
            while (it.hasNext()) {
                val item = it.next().build(now, wake)
                if (item == null) it.remove() else all += item
            }
        }
        // An item that didn't change keeps its instance, so views can compare by identity.
        val items = all.map { item -> previous[item.key]?.takeIf { same(it, item) } ?: item }
        previous = items.associateByTo(HashMap()) { it.key }
        tucked.keys.retainAll(previous.keys)
        tucked.values.removeAll { it.until <= now }
        tucked.values.forEach { wake(it.until) }
        arts.keys.retainAll(previous.keys)
        timerLengths.keys.retainAll(previous.keys)
        val ranked = swapIn(rotateIn(items.filter { shows(it) }.sortedWith(ORDER)))
        settleFold()
        val folded = fold != null
        // Folded, the island is the ring around the camera with no bubble, and a brief item
        // shows over it for its moment, whatever it ranks.
        val primary = (if (folded) ranked.firstOrNull { it.transient } else null) ?: ranked.firstOrNull()
        val minimized = primary != null && folded && !primary.transient
        val secondary = if (settings.duo && !folded) ranked.getOrNull(1) else null
        val more = if (secondary != null) {
            (ranked.size - 2).coerceAtLeast(0)
        } else if (primary != null && !folded) {
            (ranked.size - 1).coerceAtLeast(0)
        } else {
            0
        }
        val lead = if (topPackage == null) primary else leadOf(items)
        if (primary !== state.primary || secondary !== state.secondary || more != state.more ||
            lead !== state.lead || minimized != state.minimized || !sameList(ranked, state.items)) {
            state = IslandState(primary, secondary, more, ranked, lead, minimized)
            listeners.toList().forEach { it.onIslandChanged(state) }
        }
        claimChips()
        // A message's photo leads from when it first shows in the pill.
        if (canShowNow && primary?.kind == IslandKind.MESSAGE && notifications.tookPill(primary.key, now)) {
            handler.post(recomputeNow)
        }
        // Don't consume the ring while the island can't show: a call at the ear would otherwise
        // never open its card. An answered call is no longer incoming, so it doesn't open later.
        notifications.pendingRing()?.let { key ->
            val item = ranked.firstOrNull { it.key == key } ?: return@let
            if (item.kind != IslandKind.INCOMING_CALL) {
                notifications.consumeRinging(key)
                return@let
            }
            if (canShowNow) {
                notifications.consumeRinging(key)
                listeners.toList().forEach { it.onRinging(item) }
            }
        }
        // A call parked in the pill gets its heads-up back once the pill can't answer it.
        notifications.settle()
        if (next != Long.MAX_VALUE) {
            handler.postAtTime(recomputeNow, SystemClock.uptimeMillis() + (next - now))
        }
    }

    /**
     * A folded island opens once nothing lasting is left in it, or an item comes or changes: one
     * that wasn't there, a new message, an answered call, a goal. Brief items don't count, nor do
     * kinds and apps the island doesn't show. Items stepping aside for the app in front still do,
     * so they don't open it as they come back.
     */
    private fun settleFold() {
        val record = fold ?: return
        val lasting = previous.values.filter { !it.transient && wanted(it) }
        if (lasting.isEmpty() || lasting.any { record[it.key] != foldSig(it) }) {
            fold = null
            return
        }
        // What ended is forgotten, so it counts as new if it comes back.
        if (record.keys.any { it !in previous }) fold = record.filterKeys { it in previous }
    }

    /**
     * The status bar call chip, and that call's icon, step aside while the island has the call.
     * A folded island is only the ring, and Ghost is only the ring: both still stand in for the
     * call, so the chip does not come back beside them.
     */
    private fun claimChips() {
        val keys = if (!canShowNow || !settings.shows(IslandSettings.ID_CALLS)) {
            emptySet<String>()
        } else {
            state.items.filter { it.kind == IslandKind.CALL || it.kind == IslandKind.INCOMING_CALL }
                .mapTo(HashSet()) { it.key }
        }
        val chipKeys = keys.mapTo(HashSet()) { CallChipViewModel.KEY_PREFIX + it }
        if (canShowNow && settings.shows(IslandSettings.ID_SCREENRECORD) &&
            state.items.any { it.kind == IslandKind.SCREEN_RECORD }) {
            chipKeys += ScreenRecordChipViewModel.KEY
        }
        if (canShowNow && settings.shows(IslandSettings.ID_CAST) &&
            state.items.any { it.kind == IslandKind.CAST }) {
            chipKeys += CastToOtherDeviceChipViewModel.KEY
        }
        if (chipKeys != chips.value) chips.value = chipKeys
        if (keys != notifKeys.value) notifKeys.value = keys
    }

    private fun wanted(item: IslandItem) =
        settings.shows(item.kind.id) && item.packageName !in settings.blocked

    private fun shows(item: IslandItem, aside: Boolean = true): Boolean {
        if (!wanted(item)) return false
        if (fullscreenQuiet && settings.fullscreenMode == IslandSettings.FULLSCREEN_CALLS_ALERTS &&
            item.kind != IslandKind.INCOMING_CALL && item.kind != IslandKind.CALL &&
            item.kind != IslandKind.LOW_BATTERY) {
            return false
        }
        // Inside its own app the island steps aside, except for a ringing call.
        if (aside && item.kind != IslandKind.INCOMING_CALL && item.packageName != null &&
            item.packageName == topPackage) {
            return false
        }
        val tuck = tucked[item.key] ?: return true
        if (tuck.sig == tuckSig(item)) return false
        tucked.remove(item.key)
        return true
    }

    /** What has to change for a tucked item to come back. */
    private fun tuckSig(item: IslandItem): Any = when (item.kind) {
        IslandKind.MUSIC -> listOf(item.title.toString(), item.text?.toString())
        IslandKind.TIMER -> item.chronometerBase
        IslandKind.SCORE -> listOf(item.score?.score1?.toString(), item.score?.score2?.toString())
        IslandKind.MESSAGE, IslandKind.UNLOCK, IslandKind.SLIDER, IslandKind.CHARGING,
            IslandKind.NOW_PLAYING, IslandKind.LOW_BATTERY, IslandKind.DND,
            IslandKind.CLIPBOARD -> item.at
        // A call that is answered comes back.
        else -> item.kind
    }

    /** The pill's item as if nothing were in front, so Launcher3 knows where an app goes home to. */
    private fun leadOf(items: List<IslandItem>): IslandItem? {
        val all = rotateIn(items.filter { shows(it, aside = false) }.sortedWith(ORDER))
        val pair = swapped
        if (pair != null && all.size >= 2 && setOf(all[0].key, all[1].key) == setOf(pair.first, pair.second)) {
            return if (all[0].key == pair.first) all[0] else all[1]
        }
        return all.firstOrNull()
    }

    private fun rotateIn(base: List<IslandItem>): List<IslandItem> {
        val head = cycleHeadKey ?: return base
        if (base.size < 2) {
            cycleHeadKey = null
            return base
        }
        val first = base.first()
        if (first.kind == IslandKind.INCOMING_CALL) {
            cycleHeadKey = null
            return base
        }
        if (first.transient && first.at > cycleAt) {
            return base
        }
        val idx = base.indexOfFirst { it.key == head }
        if (idx < 0) {
            cycleHeadKey = null
            return base
        }
        if (idx == 0) return base
        return base.subList(idx, base.size) + base.subList(0, idx)
    }

    private fun swapIn(ranked: List<IslandItem>): List<IslandItem> {
        val pair = swapped ?: return ranked
        if (ranked.size < 2 || setOf(ranked[0].key, ranked[1].key) != setOf(pair.first, pair.second)) {
            swapped = null
            return ranked
        }
        return if (ranked[0].key == pair.first) ranked else listOf(ranked[1], ranked[0]) + ranked.drop(2)
    }

    private fun sameList(a: List<IslandItem>, b: List<IslandItem>) =
        a.size == b.size && a.indices.all { a[it] === b[it] }

    /** Everything a view or card draws, compared; drawables and bitmaps by identity. */
    private fun same(a: IslandItem, b: IslandItem): Boolean =
        a.kind == b.kind && a.packageName == b.packageName && a.color == b.color &&
            a.second == b.second && a.deep == b.deep &&
            a.icon === b.icon && a.appIcon === b.appIcon && a.art === b.art && a.photo === b.photo &&
            a.title.toString() == b.title.toString() && a.text?.toString() == b.text?.toString() &&
            a.shortText?.toString() == b.shortText?.toString() && a.unread == b.unread &&
            a.chronometerBase == b.chronometerBase && a.countDown == b.countDown &&
            a.duration == b.duration && a.progress == b.progress && a.playing == b.playing &&
            a.photoPhase == b.photoPhase && a.photoUntil == b.photoUntil &&
            a.sensitive == b.sensitive && a.torchLevel == b.torchLevel && a.torchMax == b.torchMax &&
            a.sliderMode == b.sliderMode && a.ringerInteractive == b.ringerInteractive &&
            a.screenRecordCountdown == b.screenRecordCountdown &&
            a.stopwatchPaused == b.stopwatchPaused && a.hotspotClients == b.hotspotClients &&
            a.budBattery == b.budBattery && a.deviceAddress == b.deviceAddress &&
            a.bigPicture === b.bigPicture && a.transient == b.transient &&
            a.castDeviceId == b.castDeviceId && a.batteryLevel == b.batteryLevel &&
            a.dndFilter == b.dndFilter && a.clipboardSensitive == b.clipboardSensitive &&
            sameCustomActions(a.customActions, b.customActions) &&
            a.at == b.at && a.video == b.video &&
            a.group == b.group && a.goal === b.goal && a.controller === b.controller &&
            a.contentIntent == b.contentIntent && sameScore(a.score, b.score) &&
            a.live?.shortText == b.live?.shortText && a.live?.progress == b.live?.progress &&
            (a.answer != null) == (b.answer != null) && (a.decline != null) == (b.decline != null) &&
            (a.hangUp != null) == (b.hangUp != null) && sameActions(a.callButtons, b.callButtons) &&
            sameActions(a.actions, b.actions) && (a.markAsRead != null) == (b.markAsRead != null) &&
            a.reply?.intent == b.reply?.intent &&
            sameChoices(a.reply?.choices, b.reply?.choices) &&
            sameMessages(a.messages, b.messages)

    private fun sameScore(a: NowBarScore?, b: NowBarScore?) = a === b || (a != null && b != null &&
        a.score1.toString() == b.score1.toString() && a.score2.toString() == b.score2.toString() &&
        a.team1.toString() == b.team1.toString() && a.team2.toString() == b.team2.toString() &&
        a.status?.toString() == b.status?.toString() && a.logo1 === b.logo1 && a.logo2 === b.logo2)

    private fun sameCustomActions(
        a: List<PlaybackState.CustomAction>,
        b: List<PlaybackState.CustomAction>,
    ): Boolean {
        if (a === b) return true
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].action != b[i].action) return false
        }
        return true
    }

    private fun sameActions(a: List<IslandAction>, b: List<IslandAction>): Boolean {
        if (a === b) return true
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].title.toString() != b[i].title.toString()) return false
        }
        return true
    }

    private fun sameChoices(a: List<CharSequence>?, b: List<CharSequence>?): Boolean {
        if (a === b) return true
        if (a == null || b == null || a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].toString() != b[i].toString()) return false
        }
        return true
    }

    private fun sameMessages(a: List<IslandMessage>, b: List<IslandMessage>): Boolean {
        if (a === b) return true
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].time != b[i].time || a[i].text.toString() != b[i].text.toString()) return false
        }
        return true
    }

    // The Now Bar's items

    private fun tone(item: NowBarItem, i: Int): Int? = item.artColors?.getOrNull(i)?.let { it or OPAQUE }

    private fun fromFeed(item: NowBarItem, now: Long, wake: (Long) -> Unit): IslandItem? {
        if (notifications.claims(item.key)) return null
        val actions = item.actions.map(::action)
        return when (item.type) {
            NowBarType.MUSIC -> IslandItem(
                kind = IslandKind.MUSIC,
                key = item.key,
                packageName = item.packageName,
                color = tone(item, 1) ?: IslandKind.MUSIC.color,
                second = tone(item, 2) ?: tone(item, 1) ?: IslandKind.MUSIC.color,
                deep = tone(item, 4) ?: 0,
                // The Now Bar loads the icon again on every playback change; ours is kept.
                appIcon = appIcon(item.packageName),
                art = smallArt(item.key, item.art),
                title = item.title,
                text = item.text,
                playing = item.playing,
                contentIntent = item.contentIntent,
                controller = item.controller,
                customActions = item.controller?.playbackState?.customActions.orEmpty(),
                actions = actions,
                source = item,
            )
            NowBarType.TIMER -> IslandItem(
                kind = IslandKind.TIMER,
                key = item.key,
                packageName = item.packageName,
                icon = glyph(R.drawable.rr_ql_timer),
                appIcon = appIcon(item.packageName),
                title = item.title,
                text = item.text,
                chronometerBase = item.chronometerBase,
                countDown = item.countDown,
                duration = timerLength(item),
                progress = item.progress,
                contentIntent = item.contentIntent,
                actions = actions,
                source = item,
            )
            NowBarType.NAVIGATION -> IslandItem(
                kind = IslandKind.NAVIGATION,
                key = item.key,
                packageName = item.packageName,
                icon = own(item.icon),
                appIcon = appIcon(item.packageName),
                art = smallArt(item.key, item.art),
                title = item.title,
                text = item.text,
                shortText = item.live?.shortText ?: item.title,
                progress = item.progress,
                live = item.live,
                contentIntent = item.contentIntent,
                actions = actions,
                source = item,
            )
            NowBarType.RECORDING -> if (item.packageName == context.packageName &&
                settings.shows(IslandSettings.ID_SCREENRECORD)) {
                null
            } else IslandItem(
                kind = IslandKind.RECORDING,
                key = item.key,
                packageName = item.packageName,
                appIcon = appIcon(item.packageName),
                title = item.title,
                text = item.text,
                chronometerBase = item.chronometerBase,
                contentIntent = item.contentIntent,
                actions = actions,
                source = item,
            )
            NowBarType.LIVE -> IslandItem(
                kind = IslandKind.LIVE,
                key = item.key,
                packageName = item.packageName,
                icon = own(item.icon),
                appIcon = appIcon(item.packageName),
                title = item.title,
                text = item.text,
                shortText = item.live?.shortText ?: item.title,
                chronometerBase = item.chronometerBase,
                countDown = item.countDown,
                progress = item.live?.progress ?: item.progress,
                live = item.live,
                contentIntent = item.contentIntent,
                actions = actions,
                source = item,
            )
            NowBarType.SPORTS -> {
                // Only a game under way: before kick-off there is no score to show.
                val score = item.score?.takeIf { it.score1.isNotEmpty() } ?: return null
                IslandItem(
                    kind = IslandKind.SCORE,
                    key = item.key,
                    packageName = null,
                    icon = glyph(R.drawable.rr_nowbar_sports),
                    title = item.title,
                    text = item.text,
                    score = NowBarScore(score.team1, score.team2, score.score1, score.score2,
                        own(score.logo1), own(score.logo2), score.status, score.league,
                        score.color1, score.color2),
                    goal = nowBar.goalFor(item.key),
                    contentIntent = item.contentIntent,
                    source = item,
                )
            }
            NowBarType.CHARGING -> {
                val toast = plugAt > 0L && now < plugAt + CHARGING_MS
                if (!toast && !settings.chargingPersistent && item.key !in openCards) {
                    return null
                }
                if (toast) wake(plugAt + CHARGING_MS)
                IslandItem(
                    kind = IslandKind.CHARGING,
                    key = item.key,
                    packageName = null,
                    icon = glyph(R.drawable.rr_nowbar_bolt),
                    title = item.title,
                    text = item.text,
                    shortText = percent(item.progress),
                    progress = item.progress,
                    transient = toast,
                    at = plugAt,
                    source = item,
                )
            }
            NowBarType.FLASHLIGHT -> {
                if (torchIgnored || notifications.ringing()) return null
                // A torch that stays on, not one blinking for a notification.
                if (now < torchOnAt + TORCH_SETTLE_MS) {
                    wake(torchOnAt + TORCH_SETTLE_MS)
                    return null
                }
                val max = torchMax
                IslandItem(
                    kind = IslandKind.FLASHLIGHT,
                    key = item.key,
                    packageName = null,
                    icon = glyph(R.drawable.rr_ql_flashlight),
                    title = item.title,
                    shortText = if (max > 1) percent(torchLevel.toFloat() / max) else null,
                    torchLevel = torchLevel,
                    torchMax = max,
                    actions = actions,
                    at = torchOnAt,
                    source = item,
                )
            }
            NowBarType.CALL, NowBarType.BUDS, NowBarType.MODE -> null
        }
    }

    private fun action(a: NowBarAction) = IslandAction(a.title,
        a.iconRes.takeIf { it != 0 }?.let { Icon.createWithResource(context, it) },
        a.intent, a.run)

    /** The island's own copy of a Now Bar drawable, kept per source, so bounds stay its own. */
    private fun own(drawable: Drawable?): Drawable? {
        drawable ?: return null
        // Without a constant state there is no copy, and a weak key mapped to itself never goes.
        val state = drawable.constantState ?: return drawable
        return owned.getOrPut(drawable) { state.newDrawable(context.resources) }
    }

    /** [raw] at the pill's size, scaled on the background executor; the last art until then. */
    private fun smallArt(key: String, raw: Bitmap?): Bitmap? {
        raw ?: return null
        val last = arts[key]
        if (last != null && alike(last.first, raw)) return last.second
        val id = "art:$key:${raw.generationId}:${raw.width}x${raw.height}"
        val small = photos.get(id, IslandPhotos.PILL,
            { photos.scaled(raw, IslandPhotos.PILL) }, onImage)
        if (small != null) arts[key] = raw to small
        return small ?: last?.second
    }

    private fun alike(a: Bitmap, b: Bitmap) =
        a === b || (a.generationId == b.generationId && a.width == b.width && a.height == b.height)

    /** A countdown's full length: the longest left seen since it began. */
    private fun timerLength(item: NowBarItem): Long {
        if (!item.countDown || item.chronometerBase <= 0L) return timerLengths[item.key] ?: 0L
        val left = item.chronometerBase - System.currentTimeMillis()
        val length = maxOf(timerLengths[item.key] ?: 0L, left)
        timerLengths[item.key] = length
        return length
    }

    private fun percent(fraction: Float): String =
        NumberFormat.getPercentInstance().format(fraction.coerceIn(0f, 1f).toDouble())

    // Unlock and the alert slider

    private fun transients(now: Long, out: MutableList<IslandItem>, wake: (Long) -> Unit) {
        if (screenRecordActive && settings.shows(IslandSettings.ID_SCREENRECORD)) {
            val counting = screenRecordCountdown > 0
            out += IslandItem(
                kind = IslandKind.SCREEN_RECORD,
                key = KEY_SCREEN_RECORD,
                packageName = null,
                title = context.getString(
                    if (counting) R.string.rr_island_screen_record_starting
                    else R.string.rr_island_screen_recording),
                shortText = if (counting) screenRecordCountdown.toString() else null,
                chronometerBase = if (counting) 0L else screenRecordStartedAt,
                screenRecordCountdown = screenRecordCountdown,
                actions = listOf(IslandAction(context.getString(R.string.rr_island_stop),
                    run = { stopScreenRecording() })),
                at = screenRecordAt,
            )
        }
        if (settings.shows(IslandSettings.ID_BUDS) && budsWatched.isNotEmpty()) {
            for ((addr, dev) in budsWatched) {
                if (!dev.isConnected) continue
                val key = "buds:$addr"
                val seenAt = budsSeen[addr] ?: 0L
                val toast = seenAt > 0L && now < seenAt + BUDS_MS
                if (!toast && !settings.budsPersistent && key !in openCards) continue
                if (toast) wake(seenAt + BUDS_MS)
                val meta = budsMeta[addr]
                val bud = meta?.battery
                val summary = bud?.summaryLevel()
                val uri = meta?.iconUri
                val pillArt = uri?.let { u ->
                    photos.get("bt_pill:$addr:$u", IslandPhotos.PILL, {
                        IslandBluetoothMeta.decodeArtwork(context, u)?.let { raw ->
                            val small = photos.scaled(raw, IslandPhotos.PILL)
                            if (small !== raw) raw.recycle()
                            small
                        }
                    }, onImage)
                }
                out += IslandItem(
                    kind = IslandKind.BUDS,
                    key = key,
                    packageName = null,
                    icon = glyph(R.drawable.ic_headset),
                    art = pillArt,
                    title = dev.name ?: context.getString(R.string.now_bar_buds),
                    text = context.getString(R.string.rr_island_bt_connected),
                    shortText = summary?.let { "$it%" },
                    progress = summary?.let { it / 100f } ?: -1f,
                    budBattery = bud,
                    deviceAddress = addr,
                    transient = toast,
                    at = seenAt,
                )
            }
        }
        if (hotspotEnabled && settings.shows(IslandSettings.ID_HOTSPOT)) {
            val clients = hotspotClients
            val subtitle = when (clients) {
                0 -> context.getString(R.string.rr_island_hotspot_none)
                1 -> context.getString(R.string.rr_island_hotspot_one)
                else -> context.getString(R.string.rr_island_hotspot_many, clients)
            }
            out += IslandItem(
                kind = IslandKind.HOTSPOT,
                key = KEY_HOTSPOT,
                packageName = null,
                title = context.getString(R.string.rr_island_hotspot),
                text = subtitle,
                shortText = if (clients > 0) clients.toString() else context.getString(R.string.rr_island_hotspot_on),
                hotspotClients = clients,
                at = hotspotOnAt,
            )
        }
        if (vpnEnabled && settings.shows(IslandSettings.ID_VPN)) {
            out += IslandItem(
                kind = IslandKind.VPN,
                key = KEY_VPN,
                packageName = null,
                title = vpnName ?: context.getString(R.string.rr_island_vpn),
                text = context.getString(R.string.rr_island_vpn_active),
                shortText = context.getString(R.string.rr_island_vpn),
            )
        }
        val cast = castDevice
        if (cast != null && settings.shows(IslandSettings.ID_CAST)) {
            val name = cast.name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.rr_island_cast)
            out += IslandItem(
                kind = IslandKind.CAST,
                key = KEY_CAST,
                packageName = null,
                title = name,
                text = context.getString(R.string.rr_island_cast_connected),
                shortText = name,
                castDeviceId = cast.id,
                transient = false,
            )
        }
        if (lowBatteryAt > 0L && lowBatteryLevel in 1..100 &&
            settings.shows(IslandSettings.ID_LOW_BATTERY)) {
            if (now < lowBatteryAt + LOW_BATTERY_MS || KEY_LOW_BATTERY in openCards) {
                if (now < lowBatteryAt + LOW_BATTERY_MS) wake(lowBatteryAt + LOW_BATTERY_MS)
                out += IslandItem(
                    kind = IslandKind.LOW_BATTERY,
                    key = KEY_LOW_BATTERY,
                    packageName = null,
                    title = context.getString(R.string.rr_island_low_battery),
                    text = context.getString(R.string.rr_island_low_battery_desc, lowBatteryLevel),
                    shortText = "$lowBatteryLevel%",
                    progress = lowBatteryLevel / 100f,
                    batteryLevel = lowBatteryLevel,
                    at = lowBatteryAt,
                )
            } else {
                lowBatteryAt = 0L
            }
        }
        if (dndAt > 0L && dndFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            settings.shows(IslandSettings.ID_DND)) {
            if (now < dndAt + DND_MS || KEY_DND in openCards) {
                if (now < dndAt + DND_MS) wake(dndAt + DND_MS)
                out += IslandItem(
                    kind = IslandKind.DND,
                    key = KEY_DND,
                    packageName = null,
                    title = context.getString(R.string.rr_island_dnd),
                    text = dndFilterLabel(dndFilter),
                    shortText = context.getString(R.string.rr_island_dnd_short),
                    dndFilter = dndFilter,
                    at = dndAt,
                )
            } else {
                dndAt = 0L
            }
        }
        if (clipboardAt > 0L && settings.shows(IslandSettings.ID_CLIPBOARD)) {
            if (now < clipboardAt + CLIPBOARD_MS || KEY_CLIPBOARD in openCards) {
                if (now < clipboardAt + CLIPBOARD_MS) wake(clipboardAt + CLIPBOARD_MS)
                val title = context.getString(R.string.rr_island_clipboard)
                val subtitle = if (clipboardSensitive) {
                    context.getString(R.string.rr_island_clipboard_sensitive)
                } else {
                    clipboardPreview
                }
                val short = if (clipboardSensitive) title else (clipboardPreview?.take(18) ?: title)
                out += IslandItem(
                    kind = IslandKind.CLIPBOARD,
                    key = KEY_CLIPBOARD,
                    packageName = null,
                    title = title,
                    text = subtitle,
                    shortText = short,
                    clipboardSensitive = clipboardSensitive,
                    at = clipboardAt,
                )
            } else {
                clipboardPreview = null
                clipboardSensitive = false
                clipboardAt = 0L
            }
        }
        val npTitle = nowPlayingTitle
        if (npTitle != null && settings.shows(IslandSettings.ID_NOW_PLAYING)) {
            if (now < nowPlayingAt + NOW_PLAYING_MS || KEY_NOW_PLAYING in openCards) {
                if (now < nowPlayingAt + NOW_PLAYING_MS) wake(nowPlayingAt + NOW_PLAYING_MS)
                val follows = settings.nowPlayingFollows
                val style = settings.nowPlayingStyle
                val cover = nowPlaying.coverFor(npTitle)
                    ?.takeIf { !follows || style == NowPlayingIcons.ART }
                val art = smallArt(KEY_NOW_PLAYING, cover)
                out += IslandItem(
                    kind = IslandKind.NOW_PLAYING,
                    key = KEY_NOW_PLAYING,
                    packageName = null,
                    icon = if (follows && art == null) nowPlayingGlyph(style) else null,
                    art = art,
                    title = npTitle,
                    text = nowPlayingArtist ?: context.getString(R.string.rr_island_now_playing),
                    shortText = npTitle,
                    contentIntent = nowPlayingIntent,
                    actions = nowPlayingActions(npTitle),
                    at = nowPlayingAt,
                )
            } else {
                nowPlayingTitle = null
                nowPlayingArtist = null
                nowPlayingIntent = null
                nowPlayingAt = 0L
            }
        }
        if (unlockAt > 0L && (now < unlockAt + UNLOCK_MS || KEY_UNLOCK in openCards)) {
            wake(unlockAt + UNLOCK_MS)
            out += IslandItem(IslandKind.UNLOCK, KEY_UNLOCK, null, at = unlockAt)
        }
        val s = slider ?: return
        if (now >= s.at + SLIDER_MS && KEY_SLIDER !in openCards) {
            slider = null
            return
        }
        if (now < s.at + SLIDER_MS) wake(s.at + SLIDER_MS)
        out += IslandItem(IslandKind.SLIDER, KEY_SLIDER, null, icon = s.icon, title = s.label,
            shortText = s.label, sliderMode = s.mode, ringerInteractive = s.interactive, at = s.at)
    }

    private fun dndFilterLabel(filter: Int): String = context.getString(when (filter) {
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> R.string.rr_island_dnd_priority
        NotificationManager.INTERRUPTION_FILTER_ALARMS -> R.string.rr_island_dnd_alarms
        NotificationManager.INTERRUPTION_FILTER_NONE -> R.string.rr_island_dnd_total
        else -> R.string.rr_island_dnd_off
    })

    private fun ringerOf(mode: Int, now: Long): Slider? = when (mode) {
        AudioManager.RINGER_MODE_NORMAL -> Slider(IslandItem.SLIDER_RING,
            glyph(R.drawable.ic_volume_ringer),
            context.getString(R.string.rr_island_ringer_ring), now, interactive = true)
        AudioManager.RINGER_MODE_VIBRATE -> Slider(IslandItem.SLIDER_VIBRATE,
            glyph(R.drawable.ic_volume_ringer_vibrate),
            context.getString(R.string.rr_island_ringer_vibrate), now, interactive = true)
        AudioManager.RINGER_MODE_SILENT -> Slider(IslandItem.SLIDER_SILENT,
            glyph(R.drawable.ic_volume_ringer_mute),
            context.getString(R.string.rr_island_silent), now, interactive = true)
        else -> null
    }

    /** The device's slider broadcast, read the way TriStateUiControllerImpl reads it. */
    private fun sliderOf(intent: Intent): Slider? {
        val value = intent.getIntExtra(EXTRA_SLIDER_POSITION_VALUE, -1)
        val now = SystemClock.elapsedRealtime()
        fun of(mode: Int, icon: Int, label: Int) =
            Slider(mode, glyph(icon), context.getString(label), now,
                interactive = mode != IslandItem.SLIDER_OTHER)
        return when (value) {
            MODE_RING, MODE_NONE ->
                of(IslandItem.SLIDER_RING, R.drawable.ic_volume_ringer, R.string.volume_ringer_status_normal)
            MODE_VIBRATE -> of(IslandItem.SLIDER_VIBRATE, R.drawable.ic_volume_ringer_vibrate,
                R.string.volume_ringer_status_vibrate)
            MODE_SILENT -> of(IslandItem.SLIDER_SILENT, R.drawable.ic_volume_ringer_mute,
                R.string.rr_island_silent)
            MODE_PRIORITY_ONLY ->
                of(IslandItem.SLIDER_OTHER, R.drawable.ic_qs_dnd_on, R.string.volume_ringer_priority_only)
            MODE_ALARMS_ONLY ->
                of(IslandItem.SLIDER_OTHER, R.drawable.ic_qs_dnd_on, R.string.volume_ringer_alarms_only)
            MODE_TOTAL_SILENCE ->
                of(IslandItem.SLIDER_OTHER, R.drawable.ic_qs_dnd_on, R.string.volume_ringer_dnd)
            MODE_FLASHLIGHT_ON, MODE_FLASHLIGHT_BLINK -> of(IslandItem.SLIDER_OTHER,
                R.drawable.ic_tristate_flashlight,
                if (value == MODE_FLASHLIGHT_ON) R.string.tristate_flashlight_on
                else R.string.tristate_flashlight_blink)
            MODE_FLASHLIGHT_OFF -> of(IslandItem.SLIDER_OTHER, R.drawable.ic_tristate_flashlight_off,
                R.string.tristate_flashlight_off)
            MODE_BRIGHTNESS_BRIGHT -> of(IslandItem.SLIDER_OTHER,
                R.drawable.ic_tristate_brightness_bright, R.string.tristate_brightness_bright)
            MODE_BRIGHTNESS_DARK -> of(IslandItem.SLIDER_OTHER, R.drawable.ic_tristate_brightness_dark,
                R.string.tristate_brightness_dark)
            MODE_BRIGHTNESS_AUTO -> of(IslandItem.SLIDER_OTHER, R.drawable.ic_tristate_brightness_auto,
                R.string.tristate_brightness_auto)
            MODE_ROTATION_AUTO -> of(IslandItem.SLIDER_OTHER, R.drawable.ic_tristate_rotate_auto,
                R.string.tristate_rotation_auto)
            MODE_ROTATION_0 -> of(IslandItem.SLIDER_OTHER, R.drawable.ic_tristate_rotate_portrait,
                R.string.tristate_rotation_0)
            MODE_ROTATION_90, MODE_ROTATION_270 -> of(IslandItem.SLIDER_OTHER,
                R.drawable.ic_tristate_rotate_landscape,
                if (value == MODE_ROTATION_90) R.string.tristate_rotation_90
                else R.string.tristate_rotation_270)
            MODE_APP_LAUNCH -> {
                val pkg = intent.getStringExtra(EXTRA_SLIDER_PACKAGE)
                Slider(IslandItem.SLIDER_OTHER, pkg?.let(::appIcon) ?: glyph(R.drawable.ic_tristate_flashlight),
                    appLabel(pkg) ?: context.getString(R.string.tristate_app_launch), now)
            }
            MODE_LABEL -> {
                val label = intent.getCharSequenceExtra(EXTRA_SLIDER_LABEL) ?: return null
                val icon = intent.getParcelableExtra(EXTRA_SLIDER_ICON, Icon::class.java)
                Slider(IslandItem.SLIDER_OTHER, icon?.loadDrawable(context), label, now)
            }
            else -> null
        }
    }

    // The app in front and the torch

    private fun readTopTask() {
        if (topPending) {
            topDirty = true
            return
        }
        topPending = true
        bgExecutor.execute {
            val task = activityManagerWrapper.runningTask
            val pkg = task?.topActivity?.packageName ?: task?.baseActivity?.packageName
            handler.post {
                topPending = false
                if (topDirty) {
                    topDirty = false
                    readTopTask()
                }
                if (!listening || pkg == topPackage) return@post
                topPackage = pkg
                recompute()
            }
        }
    }

    // Background thread.
    private fun maxTorchLevel(cameraId: String): Int = try {
        cameraManager.getCameraCharacteristics(cameraId)
            .get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
    } catch (e: Exception) {
        1
    }

    // Background thread.
    private fun torchLevelOf(cameraId: String): Int = try {
        cameraManager.getTorchStrengthLevel(cameraId)
    } catch (e: Exception) {
        0
    }

    // Test items and dump

    private fun fake(what: String): Boolean {
        val start = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val key = "fake:$what"
        val name = "Alex"
        val build: (Long, (Long) -> Unit) -> IslandItem? = when (what) {
            "message" -> {
                // A reply that goes nowhere and a Mark as read, so the card shows all it can.
                val reply = fakeReply(name)
                val read = IslandAction("Mark as read", run = {})
                val message: (Long, (Long) -> Unit) -> IslandItem? = { now, wake ->
                    if (now < start + IslandNotifications.MESSAGE_MS || key in openCards) {
                        wake(start + IslandNotifications.PHOTO_MS)
                        wake(start + IslandNotifications.MESSAGE_MS)
                        IslandItem(IslandKind.MESSAGE, key, null, photo = fakePhoto(name), title = name,
                            text = "On my way", unread = 2,
                            photoPhase = settings.photoFirst && now < start + IslandNotifications.PHOTO_MS,
                            photoUntil = if (settings.photoFirst) start + IslandNotifications.PHOTO_MS else 0L,
                            reply = reply, markAsRead = read,
                            messages = listOf(IslandMessage(name, "Leaving work now", wall - 60_000L),
                                IslandMessage(name, "On my way", wall)),
                            at = start)
                    } else {
                        null
                    }
                }
                message
            }
            "call", "incoming" -> fakeCall(key, name, ringing = what == "incoming", start)
            "timer" -> {
                // A clock app's buttons, for the card.
                val buttons = listOf(IslandAction("Pause", run = {}), IslandAction("+1 min", run = {}))
                val timer: (Long, (Long) -> Unit) -> IslandItem? = { now, wake ->
                    val end = start + 299_000L
                    wake(end)
                    if (now < end) {
                        IslandItem(IslandKind.TIMER, key, null, icon = glyph(R.drawable.rr_ql_timer),
                            title = "Timer", chronometerBase = wall + 299_000L, countDown = true,
                            duration = 300_000L, actions = buttons)
                    } else {
                        null
                    }
                }
                timer
            }
            "charging" -> transientFake(IslandKind.CHARGING, key, start, CHARGING_MS) {
                IslandItem(IslandKind.CHARGING, key, null, icon = glyph(R.drawable.rr_nowbar_bolt),
                    title = "Charging", shortText = percent(0.78f), progress = 0.78f, at = start)
            }
            "unlock" -> transientFake(IslandKind.UNLOCK, key, start, UNLOCK_MS) {
                IslandItem(IslandKind.UNLOCK, key, null, at = start)
            }
            "slider" -> transientFake(IslandKind.SLIDER, key, start, SLIDER_MS) {
                val label = context.getString(R.string.rr_island_silent)
                IslandItem(IslandKind.SLIDER, key, null, icon = glyph(R.drawable.ic_volume_ringer_mute),
                    title = label, shortText = label, sliderMode = IslandItem.SLIDER_SILENT, at = start)
            }
            "download" -> { now, wake ->
                // 5% a second, gone a second after it finishes.
                val progress = ((now - start) / 20_000f).coerceAtMost(1f)
                if (now < start + 21_000L) {
                    wake(now + 1000L - (now - start) % 1000L)
                    IslandItem(IslandKind.DOWNLOAD, key, null,
                        appIcon = context.packageManager.defaultActivityIcon, title = "island.zip",
                        shortText = percent(((progress * 20).toInt() / 20f)),
                        progress = (progress * 20).toInt() / 20f)
                } else {
                    null
                }
            }
            "screenrecord" -> { _, _ ->
                IslandItem(IslandKind.SCREEN_RECORD, key, null,
                    title = context.getString(R.string.rr_island_screen_recording),
                    chronometerBase = wall, at = start)
            }
            "stopwatch" -> { _, _ ->
                IslandItem(IslandKind.STOPWATCH, key, null,
                    title = context.getString(R.string.rr_island_stopwatch),
                    chronometerBase = wall - 12_000L,
                    actions = listOf(IslandAction("Pause", run = {}), IslandAction("Lap", run = {})),
                    at = start)
            }
            "buds" -> { _, _ ->
                val bud = IslandBudBattery(90, 85, 60, false, true, false, 88)
                IslandItem(IslandKind.BUDS, key, null, icon = glyph(R.drawable.ic_headset),
                    title = "Pixel Buds", shortText = "87%", progress = 0.87f,
                    budBattery = bud, transient = false, at = start)
            }
            "hotspot" -> { _, _ ->
                IslandItem(IslandKind.HOTSPOT, key, null,
                    title = context.getString(R.string.rr_island_hotspot),
                    text = context.getString(R.string.rr_island_hotspot_many, 2),
                    shortText = "2", hotspotClients = 2, at = start)
            }
            "vpn" -> { _, _ ->
                IslandItem(IslandKind.VPN, key, null,
                    title = "WireGuard", text = context.getString(R.string.rr_island_vpn_active),
                    shortText = context.getString(R.string.rr_island_vpn), at = start)
            }
            "nowplaying" -> transientFake(IslandKind.NOW_PLAYING, key, start, NOW_PLAYING_MS) {
                IslandItem(IslandKind.NOW_PLAYING, key, null,
                    title = "Midnight City", text = "M83", shortText = "Midnight City", at = start)
            }
            "cast" -> { _, _ ->
                IslandItem(IslandKind.CAST, key, null,
                    title = "Living Room TV", text = context.getString(R.string.rr_island_cast_connected),
                    shortText = "Living Room TV", transient = false, at = start)
            }
            "lowbattery" -> transientFake(IslandKind.LOW_BATTERY, key, start, LOW_BATTERY_MS) {
                IslandItem(IslandKind.LOW_BATTERY, key, null,
                    title = context.getString(R.string.rr_island_low_battery),
                    text = context.getString(R.string.rr_island_low_battery_desc, 15),
                    shortText = "15%", progress = 0.15f, batteryLevel = 15, at = start)
            }
            "dnd" -> transientFake(IslandKind.DND, key, start, DND_MS) {
                IslandItem(IslandKind.DND, key, null,
                    title = context.getString(R.string.rr_island_dnd),
                    text = context.getString(R.string.rr_island_dnd_priority),
                    shortText = context.getString(R.string.rr_island_dnd_short),
                    dndFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY, at = start)
            }
            "clipboard" -> transientFake(IslandKind.CLIPBOARD, key, start, CLIPBOARD_MS) {
                IslandItem(IslandKind.CLIPBOARD, key, null,
                    title = context.getString(R.string.rr_island_clipboard),
                    text = "RR Island v2", shortText = "RR Island v2", at = start)
            }
            else -> return false
        }
        fakes[key] = Fake(build)
        return true
    }

    private fun fakeCall(key: String, name: String, ringing: Boolean, start: Long):
        (Long, (Long) -> Unit) -> IslandItem? {
        val wall = System.currentTimeMillis()
        val hangUp = IslandAction(context.getString(
            if (ringing) com.android.internal.R.string.call_notification_decline_action
            else com.android.internal.R.string.call_notification_hang_up_action), run = {
            fakes.remove(key)
            recompute()
        })
        if (ringing) {
            if (canShowNow) handler.post { state.items.firstOrNull { it.key == key }?.let { item ->
                listeners.toList().forEach { it.onRinging(item) }
            } }
            val answer = IslandAction(
                context.getString(com.android.internal.R.string.call_notification_answer_action), run = {
                fakes[key] = Fake(fakeCall(key, name, ringing = false, SystemClock.elapsedRealtime()))
                recompute()
            })
            return { _, _ ->
                IslandItem(IslandKind.INCOMING_CALL, key, null, icon = glyph(R.drawable.ic_call),
                    photo = fakePhoto(name), title = name, text = "Mobile", photoPhase = true,
                    answer = answer, decline = hangUp, at = start)
            }
        }
        // Buttons like a dialer's, for the card.
        val buttons = listOf(
            IslandAction("Mute", Icon.createWithResource(context, R.drawable.ic_mic_off), run = {}),
            IslandAction("Speaker", Icon.createWithResource(context, R.drawable.ic_speaker_on), run = {}))
        return { now, wake ->
            val until = if (settings.photoFirst) start + IslandNotifications.PHOTO_MS else 0L
            wake(until)
            IslandItem(IslandKind.CALL, key, null, icon = glyph(R.drawable.ic_call),
                photo = fakePhoto(name), title = name, text = "Mobile",
                chronometerBase = wall - 134_000L, photoPhase = now < until, photoUntil = until,
                hangUp = hangUp, callButtons = buttons, at = start)
        }
    }

    /** A reply action that goes nowhere, with the board's quick replies. */
    private fun fakeReply(name: String): IslandReply {
        val input = RemoteInput.Builder(FAKE_REPLY).setLabel("Reply to $name")
            .setChoices(arrayOf("See you soon", "Thanks!", "Drive safe")).build()
        val intent = PendingIntent.getBroadcast(context, 0,
            Intent(FAKE_REPLY).setPackage(context.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return IslandReply(intent, arrayOf(input), input, input.choices.toList())
    }

    private fun transientFake(kind: IslandKind, key: String, start: Long, length: Long,
        item: () -> IslandItem): (Long, (Long) -> Unit) -> IslandItem? = { now, wake ->
        if (now < start + length || key in openCards) {
            wake(start + length)
            item()
        } else {
            null
        }
    }

    /** An initial on a coloured square, for the made-up caller and sender. */
    private fun fakePhoto(name: String): Bitmap = fakeBitmap ?: Bitmap.createBitmap(
        IslandPhotos.PILL, IslandPhotos.PILL, Bitmap.Config.ARGB_8888).also { bitmap ->
        val size = IslandPhotos.PILL.toFloat()
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF7C5CFF.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = size * 0.5f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(name.take(1), size / 2, size / 2 - (paint.descent() + paint.ascent()) / 2, paint)
        fakeBitmap = bitmap
    }

    private inner class IslandCommand : Command {
        override fun execute(pw: PrintWriter, args: List<String>) {
            val what = args.firstOrNull() ?: return help(pw)
            if (what == "clear") fakes.clear() else if (!fake(what)) return help(pw)
            recompute()
            if (!settings.enabled) pw.println("The island is off: adb shell settings put system rr_island 1")
            if (what != "clear" && fakeHidden(what)) pw.println("Hidden by rr_island_hidden")
            pw.println(state)
        }

        override fun help(pw: PrintWriter) {
            pw.println("Usage: adb shell cmd statusbar island " +
                "<message|call|incoming|timer|stopwatch|screenrecord|charging|buds|hotspot|vpn|nowplaying|cast|lowbattery|dnd|clipboard|unlock|slider|download|clear>")
            pw.println("Shows a made-up item in RR Island; clear takes them away.")
        }
    }

    private fun fakeHidden(what: String): Boolean {
        val id = when (what) {
            "message" -> IslandSettings.ID_MESSAGES
            "call", "incoming" -> IslandSettings.ID_CALLS
            "timer" -> IslandSettings.ID_TIMERS
            "stopwatch" -> IslandSettings.ID_STOPWATCH
            "screenrecord" -> IslandSettings.ID_SCREENRECORD
            "charging" -> IslandSettings.ID_CHARGING
            "buds" -> IslandSettings.ID_BUDS
            "hotspot" -> IslandSettings.ID_HOTSPOT
            "vpn" -> IslandSettings.ID_VPN
            "nowplaying" -> IslandSettings.ID_NOW_PLAYING
            "cast" -> IslandSettings.ID_CAST
            "lowbattery" -> IslandSettings.ID_LOW_BATTERY
            "dnd" -> IslandSettings.ID_DND
            "clipboard" -> IslandSettings.ID_CLIPBOARD
            "unlock" -> IslandSettings.ID_UNLOCK
            "slider" -> IslandSettings.ID_SLIDER
            else -> IslandSettings.ID_DOWNLOADS
        }
        return !settings.shows(id)
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("RRIsland: enabled=${settings.enabled} hidden=${settings.hidden} duo=${settings.duo} " +
            "look=${settings.look} pill=${settings.pill} lens=${settings.lens} " +
            "canShowNow=$canShowNow top=$topPackage")
        pw.println("  primary=${state.primary} secondary=${state.secondary} more=${state.more} " +
            "lead=${state.lead} fullscreen=$fullscreen interactive=$interactive")
        pw.println("  items=${state.items} all=${previous.keys}")
        pw.println("  feed=${feed.map { "${it.type}:${it.key}" }}")
        notifications.dump(pw)
        pw.println("  torch=$torchId level=$torchLevel/$torchMax onAt=$torchOnAt ignored=$torchIgnored " +
            "plugAt=$plugAt unlockAt=$unlockAt slider=${slider?.label}")
        pw.println("  tucked=${tucked.keys} folded=${fold?.keys} swapped=$swapped cards=$openCards " +
            "drafts=${drafts.keys} fakes=${fakes.keys} ticks=${tick.size} photos=${photos.size}")
        pw.println("  owner=$owner bounds=$bounds listeners=${listeners.size} revealed=$revealed " +
            "pillRoom=$pillRoom bubbleRoom=$bubbleRoom chips=${chips.value}")
        pw.println("  sound: $sound saver=$powerSave")
        IslandView.dump(pw)
    }

    companion object {
        /** For views inflated outside Dagger, like the status bar's pill. */
        @Volatile
        var instance: IslandRepository? = null
            private set

        private val chips = MutableStateFlow<Set<String>>(emptySet())
        private val notifKeys = MutableStateFlow<Set<String>>(emptySet())

        /** Keys of AOSP status bar chips the island shows instead; HomeStatusBarViewModel drops them. */
        @JvmStatic
        val claimedChips: StateFlow<Set<String>> = chips

        /** Notification keys of those calls. The status bar drops their icons too. */
        @JvmStatic
        val claimedNotificationKeys: StateFlow<Set<String>> = notifKeys

        private const val TAG = "RRIsland"
        private const val KEY_UNLOCK = "unlock"
        private const val KEY_SLIDER = "slider"
        private const val KEY_SCREEN_RECORD = "screenrecord"
        private const val KEY_HOTSPOT = "hotspot"
        private const val KEY_VPN = "vpn"
        private const val KEY_NOW_PLAYING = "nowplaying"
        private const val KEY_CAST = "cast"
        private const val KEY_LOW_BATTERY = "lowbattery"
        private const val KEY_DND = "dnd"
        private const val KEY_CLIPBOARD = "clipboard"
        private const val SLIDER_PRIORITY_MS = 1000L
        private const val LOW_BATTERY_WARN = 15
        private const val LOW_BATTERY_CRIT = 5
        private const val LOW_BATTERY_RESET = 20
        private const val CLIPBOARD_PREVIEW_MAX = 48
        const val NOW_PLAYING_MS = 4000L
        const val LOW_BATTERY_MS = 4000L
        const val DND_MS = 3500L
        const val CLIPBOARD_MS = 2500L
        private const val ACTION_AMBIENT_INDICATION_SHOW =
            "com.google.android.ambientindication.action.AMBIENT_INDICATION_SHOW"
        private const val ACTION_AMBIENT_INDICATION_HIDE =
            "com.google.android.ambientindication.action.AMBIENT_INDICATION_HIDE"
        private const val PERMISSION_AMBIENT_INDICATION =
            "com.google.android.ambientindication.permission.AMBIENT_INDICATION"
        private const val EXTRA_AMBIENT_TEXT =
            "com.google.android.ambientindication.extra.TEXT"
        private const val EXTRA_AMBIENT_SONG_TITLE =
            "com.google.android.ambientindication.extra.SONG_TITLE"
        private const val EXTRA_AMBIENT_ARTIST_NAME =
            "com.google.android.ambientindication.extra.ARTIST_NAME"
        private const val EXTRA_AMBIENT_OPEN_INTENT =
            "com.google.android.ambientindication.extra.OPEN_INTENT"
        private const val GLYPH_DP = 24f
        private const val OPAQUE = 0xFF000000.toInt()
        private const val APP_ICONS = 32
        const val CHARGING_MS = 3000L
        const val BUDS_MS = 4000L
        const val UNLOCK_MS = 1200L
        const val SLIDER_MS = 2000L
        private const val TUCK_MS = 30_000L
        /** Flash alerts blink for 700 ms at most; a torch on longer is the user's. */
        private const val TORCH_SETTLE_MS = 800L
        /** A biometric unlock that waits longer than this on the lock screen isn't shown. */
        private const val UNLOCK_PENDING_MS = 10_000L
        /** The made-up conversation's reply, sent to no one. */
        private const val FAKE_REPLY = "com.android.systemui.rr.island.FAKE_REPLY"

        // The device's slider broadcast, as TriStateUiControllerImpl reads it.
        private const val EXTRA_SLIDER_POSITION_VALUE = "position_value"
        private const val EXTRA_SLIDER_PACKAGE = "package"
        private const val EXTRA_SLIDER_LABEL = "label"
        private const val EXTRA_SLIDER_ICON = "icon"
        private const val MODE_TOTAL_SILENCE = 600
        private const val MODE_ALARMS_ONLY = 601
        private const val MODE_PRIORITY_ONLY = 602
        private const val MODE_NONE = 603
        private const val MODE_VIBRATE = 604
        private const val MODE_RING = 605
        private const val MODE_SILENT = 620
        private const val MODE_FLASHLIGHT_ON = 621
        private const val MODE_FLASHLIGHT_OFF = 622
        private const val MODE_FLASHLIGHT_BLINK = 623
        private const val MODE_BRIGHTNESS_BRIGHT = 630
        private const val MODE_BRIGHTNESS_DARK = 631
        private const val MODE_BRIGHTNESS_AUTO = 632
        private const val MODE_ROTATION_AUTO = 640
        private const val MODE_ROTATION_0 = 641
        private const val MODE_ROTATION_90 = 642
        private const val MODE_ROTATION_270 = 643
        private const val MODE_APP_LAUNCH = 650
        private const val MODE_LABEL = 660

        /** Rank, then the newest event first; the Now Bar's order breaks ties. */
        private val ORDER = compareBy<IslandItem>({ it.rank }, { -it.at })
    }
}
