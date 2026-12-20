/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.MetricAffectingSpan
import android.util.AttributeSet
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.Dependency
import com.android.systemui.animation.ActivityTransitionAnimator
import com.android.systemui.animation.TransitionAnimator
import com.android.systemui.plugins.DarkIconDispatcher
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R
import com.android.systemui.rr.island.render.IslandFace
import com.android.systemui.rr.island.render.IslandGlyphs
import com.android.systemui.rr.island.render.IslandLens
import com.android.systemui.rr.island.render.IslandRenderer
import com.android.systemui.rr.island.render.IslandScene
import com.android.systemui.rr.statusbar.DualRowLayout
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.StatusIconDisplayable
import com.android.systemui.statusbar.phone.NotificationIconContainer
import com.android.systemui.statusbar.phone.StatusIconContainer
import com.android.systemui.statusbar.pipeline.shared.ui.view.StatusBarIconColor
import com.android.systemui.statusbar.policy.Clock
import java.io.PrintWriter
import java.util.function.Consumer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.lineageos.internal.statusbar.NetworkTraffic

/**
 * RR Island in the status bar: one drawn view over the whole bar for the pill around the camera
 * and the bubble beside it. A tap on either opens its activity's card and a hold its app, grown
 * out of it; a sideways swipe tucks the touched pill or bubble away. Draws nothing, and asks for
 * no frames, while nothing changes.
 */
class IslandView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs), IslandRepository.Listener, StatusBarStateController.StateListener,
    DarkIconDispatcher.DarkReceiver {

    private var scene = IslandScene(context) { postInvalidateOnAnimation() }
    private val renderer get() = scene.renderer
    private var faces = IslandFaces(context)
    /** The repository's, once active: it reads them again on changes and user switches. */
    private var settings = IslandSettings(context)
    private val main = Handler(Looper.getMainLooper())
    private var touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var density = resources.displayMetrics.density
    private var fontScale = resources.configuration.fontScale

    private var repository: IslandRepository? = null
    private var barController: StatusBarStateController? = null
    private var state = IslandState.EMPTY
    private var barState = StatusBarState.SHADE
    private var expanded = false
    private var landscape = false
    private var active = false
    private var allowed = false
    private var visible = false
    private var updating = false
    private var again = false

    private var primaryItem: IslandItem? = null
    private var primaryFace: IslandFace? = null
    private var secondaryItem: IslandItem? = null
    private var secondaryFace: IslandFace? = null
    private var ticking = false
    private var bars = false
    private var startSide: View? = null
    private var endSide: View? = null
    private var ownerKey: String? = null
    private var lastOwnerLead: IslandItem? = null
    private var lastOwnerFace: IslandFace? = null
    private var mode = IslandScene.MODE_CENTER
    private val sweepSigs = HashMap<String, Any>()
    private var sweepPrimed = false

    // The bar's two halves, start side first. The pill takes the room it needs from them on its
    // side, and what no longer fits there folds into the bar's own overflow dots.
    private val halves = arrayOf(Half(), Half())
    private var pushPending = false
    private var startRow: ViewGroup? = null
    private var notificationIcons: ViewGroup? = null
    private var statusIcons: View? = null
    // As the bar's icon containers read them.
    private var iconFrame = 0
    private var iconSpacing = 0
    private val digit = CharArray(1)

    // Liquid Glass behind the pill and the bubble, while the look is Glass and blur works.
    private var pillGlass: BackgroundBlurDrawable? = null
    private var bubbleGlass: BackgroundBlurDrawable? = null
    /** A glass alpha was set mid-draw: it reaches SurfaceFlinger only with the next frame. */
    private var glassPending = false
    /** The bubble's glass was drawn this frame. */
    private var bubbleGlassDrawn = false
    private var pillTint = 0
    private var bubbleTint = 0
    private val backdrop = IslandScene.Backdrop { c, r, bubble, alpha, tint ->
        val d = (if (bubble) bubbleGlass else pillGlass) ?: return@Backdrop
        if (bubble) bubbleGlassDrawn = true
        val a = (alpha * 255f).roundToInt().coerceIn(0, 255)
        if (d.alpha != a) {
            d.alpha = a
            glassPending = true
        }
        if (tint != if (bubble) bubbleTint else pillTint) {
            if (bubble) bubbleTint = tint else pillTint = tint
            repository?.glass?.dressPill(d, tint)
            glassPending = true
        }
        d.setBounds(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
        d.draw(c)
    }
    private val blurListener = Consumer<Boolean> { enabled ->
        val glass = repository?.glass ?: return@Consumer
        if (glass.blurEnabled == enabled) return@Consumer
        glass.blurEnabled = enabled
        applyStyle()
    }

    private var target = IslandScene.HIT_NONE
    /** The item under the finger when the press began; transients can reorder the pair mid-press. */
    private var pressedKey: String? = null
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var swiping = false
    private var cycleArmed = false
    /** Swiping up on the pill, to fold the island into the camera, from [pinchY]. */
    private var pinching = false
    private var pinchY = 0f
    private var held = false
    private var velocity: VelocityTracker? = null

    private val loc = IntArray(2)
    private val other = IntArray(2)
    /** The lens's centre height, for a card opened before the pill is drawn. */
    private var lensCy = 0f
    private var placed: IslandLens.Placed? = null
    private var cutoutBottom = 0f
    private var batteryTint = IslandRenderer.BAR_TINT
    private var shape: String? = null
    private var sample: IslandFace? = null
    private val endSample = Runnable {
        sample = null
        update()
    }
    private val pillFace: IslandFace? get() = primaryFace ?: sample
    private val box = RectF()
    private val span = RectF()
    private val hole = RectF()
    private val second = Runnable {
        refresh(force = true)
        // A clock that gains a digit widens the pill.
        publishRoom()
        makeRoom()
    }
    private val barFrame = Runnable { invalidate() }
    private val pushLater = Runnable {
        pushPending = false
        makeRoom()
    }
    private val longPress = Runnable { hold() }
    private val endLaunch = Runnable { scene.launching = false }
    private val sideListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGeometry() }
    private val a11y = Accessibility()

    init {
        ViewCompat.setAccessibilityDelegate(this, a11y)
        // The helper makes its host focusable; this one spans the bar, only its nodes should be.
        isFocusable = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        activate()
    }

    private fun activate() {
        if (active || !isAttachedToWindow) return
        // One island, on the built-in display's status bar.
        if ((display?.displayId ?: Display.DEFAULT_DISPLAY) != Display.DEFAULT_DISPLAY) return
        val repo = IslandRepository.instance
        if (repo == null) {
            // Its CoreStartable has not run yet.
            postDelayed({ activate() }, RETRY_MS)
            return
        }
        repository = repo
        active = true
        current = this
        settings = repo.settings
        applyStyle()
        // Called back at once with whether blur works now, then on Battery Saver, heat and the like.
        context.getSystemService(WindowManager::class.java)
            ?.addCrossWindowBlurEnabledListener(context.mainExecutor, blurListener)
        barController = Dependency.get(StatusBarStateController::class.java).also {
            barState = it.state
            expanded = it.isExpanded
            it.addCallback(this)
        }
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        (parent as? View)?.let { bar ->
            startSide = bar.findViewById(R.id.status_bar_start_side_content)
            endSide = bar.findViewById(R.id.status_bar_end_side_content)
            startRow = bar.findViewById(R.id.status_bar_start_side_except_heads_up)
            statusIcons = bar.findViewById(R.id.statusIcons)
        }
        startSide?.addOnLayoutChangeListener(sideListener)
        endSide?.addOnLayoutChangeListener(sideListener)
        repo.addListener(this)
        Dependency.get(DarkIconDispatcher::class.java).addDarkReceiver(this)
        cacheBarDimens()
        sweepPrimed = true
        updateGeometry()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (!active) return
        active = false
        val repo = repository
        repo?.removeListener(this)
        Dependency.get(DarkIconDispatcher::class.java).removeDarkReceiver(this)
        barController?.removeCallback(this)
        context.getSystemService(WindowManager::class.java)
            ?.removeCrossWindowBlurEnabledListener(blurListener)
        setGlass(null)
        startSide?.removeOnLayoutChangeListener(sideListener)
        endSide?.removeOnLayoutChangeListener(sideListener)
        removeCallbacks(pushLater)
        pushPending = false
        for (half in halves) {
            half.restore()
            half.box = null
        }
        startSide = null
        endSide = null
        startRow = null
        notificationIcons = null
        statusIcons = null
        setTicking(false)
        setBars(false)
        repo?.sound?.show(barFrame, false)
        removeCallbacks(barFrame)
        removeCallbacks(longPress)
        removeCallbacks(endLaunch)
        removeCallbacks(endSample)
        sample = null
        shape = null
        recycleVelocity()
        scene.setPressed(false, now = SystemClock.uptimeMillis())
        scene.cancelSweep()
        sweepSigs.clear()
        sweepPrimed = false
        lastOwnerLead = null
        lastOwnerFace = null
        scene.launching = false
        if (current === this) {
            current = null
            repo?.canShowNow = false
            IslandCardWindow.dismiss()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        val rescaled = resources.displayMetrics.density != density ||
            resources.configuration.fontScale != fontScale
        if (rescaled) rescale()
        applyStyle()
        if (rescaled) updateGeometry()
        update()
    }

    private fun rescale() {
        density = resources.displayMetrics.density
        fontScale = resources.configuration.fontScale
        touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val launching = scene.launching
        scene.cancelSweep()
        scene = IslandScene(context) { postInvalidateOnAnimation() }
        scene.launching = launching
        faces = IslandFaces(context)
        cacheBarDimens()
        primaryItem = null
        secondaryItem = null
        lastOwnerLead = null
        lastOwnerFace = null
    }

    private fun cacheBarDimens() {
        iconFrame = resources.getDimensionPixelSize(com.android.internal.R.dimen.status_bar_icon_size_sp)
        iconSpacing = resources.getDimensionPixelSize(R.dimen.status_bar_system_icon_spacing)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateGeometry()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        post { updateGeometry() }
        return super.onApplyWindowInsets(insets)
    }

    // What the island shows

    override fun onIslandChanged(state: IslandState) {
        val old = this.state
        this.state = state
        val p = state.primary
        val prevSig = p?.let { sweepSigs[it.key] }
        val nextSig = p?.let { sweepSig(it) }
        syncSweepSigs(state)
        // Launcher3 flew the app that just went home into the pill: be there as it lands.
        val aside = old.lead?.takeIf { it !== old.primary }?.key
        val landing = p != null && p.key == aside && old.primary?.key != p.key && !landscape &&
            (settings.motion == IslandSettings.MOTION_FLY_IN || settings.motion == IslandSettings.MOTION_LIFT) &&
            SystemClock.elapsedRealtime() - (repository?.recentsEndedAt ?: 0L) < LAND_MS
        if (landing) {
            scene.land(SystemClock.uptimeMillis(), lift = settings.motion == IslandSettings.MOTION_LIFT)
        }
        update()
        if (sweepPrimed && visible && !state.minimized &&
            renderer.look != IslandRenderer.LOOK_GHOST && p != null &&
            settings.sweepsOn(sweepEventFor(p)) && nextSig != prevSig &&
            !landing && repository?.fullscreen != true && repository?.fullscreenQuiet != true &&
            repository?.openCards?.isEmpty() == true) {
            scene.triggerSweep()
        }
        a11y.invalidateRoot()
    }

    private fun syncSweepSigs(state: IslandState) {
        val lead = state.lead
        if (state.items.isEmpty() && lead == null) {
            sweepSigs.clear()
            return
        }
        val keep = HashSet<String>(state.items.size + 1)
        for (it in state.items) {
            keep += it.key
            sweepSigs[it.key] = sweepSig(it)
        }
        if (lead != null) {
            keep += lead.key
            sweepSigs[lead.key] = sweepSig(lead)
        }
        sweepSigs.keys.retainAll(keep)
    }

    private fun sweepEventFor(item: IslandItem): String = when (item.kind) {
        IslandKind.MUSIC, IslandKind.NOW_PLAYING -> IslandSettings.SWEEP_EVENT_TRACK
        IslandKind.CHARGING, IslandKind.LOW_BATTERY -> IslandSettings.SWEEP_EVENT_CHARGE
        else -> IslandSettings.SWEEP_EVENT_ALERTS
    }

    private fun sweepSig(item: IslandItem): Any = when (item.kind) {
        IslandKind.MUSIC, IslandKind.NOW_PLAYING ->
            Triple(item.key, item.title.toString(), item.text?.toString())
        IslandKind.MESSAGE -> Pair(item.key, item.at)
        IslandKind.SCORE -> Pair(item.key, item.goal)
        else -> if (item.kind.transient) Pair(item.key, item.at) else item.key
    }

    override fun onConditionsChanged() {
        val next = "${settings.pill},${settings.thickness},${settings.lens},${settings.offsetY}"
        if (shape != null && shape != next) {
            sample = sample ?: IslandFace(SAMPLE_KEY, renderer.accent, lead = IslandFace.LEAD_GLYPH,
                glyph = IslandGlyphs.NOTE, trail = IslandFace.TRAIL_BARS)
            removeCallbacks(endSample)
            postDelayed(endSample, SAMPLE_MS)
        }
        shape = next
        applyStyle()
        updateGeometry()
        update()
    }

    // A call that starts ringing while unlocked brings its card up by itself: not over the
    // dialer's own screen, and without focus, so typing in an app goes on.
    override fun onRinging(item: IslandItem) {
        if (current !== this || IslandCardWindow.current?.key == item.key) return
        if (item.packageName != null && item.packageName == repository?.topPackage) return
        openCard(item, focusable = false)
    }

    override fun onBatteryChanged() = updateBattery()

    override fun onDarkChanged(areas: ArrayList<Rect>, darkIntensity: Float, tint: Int) {
        val next = StatusBarIconColor.get()
            .tint(StatusBarIconColor.BATTERY, DarkIconDispatcher.getTint(areas, this, tint))
        if (next == batteryTint) return
        batteryTint = next
        renderer.batteryTint = next
        if (settings.batteryRingStyle == IslandRenderer.BATTERY_MONO) invalidate()
    }

    override fun onStateChanged(newState: Int) {
        barState = newState
        update()
    }

    override fun onExpandedChanged(isExpanded: Boolean) {
        expanded = isExpanded
        update()
    }

    override fun onTextColorsChanged() {
        renderer.textColors = settings.textColors
        invalidate()
    }

    private fun applyStyle() {
        if (renderer.textColors != settings.textColors) onTextColorsChanged()
        val accent = context.getColor(android.R.color.system_accent1_400)
        val effectiveLook = if (repository?.fullscreenQuiet == true &&
            settings.fullscreenMode == IslandSettings.FULLSCREEN_GHOST_RING) {
            IslandSettings.LOOK_GHOST
        } else {
            settings.look
        }
        renderer.refreshTheme(context)
        val bands = repository?.takeIf { settings.liveBars && !it.powerSave }?.sound?.bands
        val rimScale = settings.rimStrengthScale
        val glass = repository?.glass
        val glassChanged = glass?.read(effectiveLook, settings.surface, rimScale) == true
        val mode = when {
            glass?.live != true -> IslandRenderer.GLASS_OFF
            glass.rimmed -> IslandRenderer.GLASS_LIQUID
            else -> IslandRenderer.GLASS_FROSTED
        }
        setGlass(glass)
        scene.stackSwipe = settings.stackSwipe
        scene.feel = settings.feel
        if (!settings.sweepGlow || repository?.fullscreen == true) scene.cancelSweep()
        // Sync an open card's glass, surface, rim strength and density.
        if (glass?.live == true) IslandCardWindow.current?.restoreGlass()
        else IslandCardWindow.current?.dropGlass()
        IslandCardWindow.current?.syncTheme()
        if (!glassChanged && renderer.look == effectiveLook && renderer.rimMode == settings.rim &&
            renderer.calmBars == settings.calmBars && renderer.accent == accent &&
            renderer.bands === bands && renderer.spectrumStyle == settings.spectrumStyle &&
            renderer.spectrumColor == settings.spectrumColor &&
            renderer.glass == mode && renderer.surface == settings.surface &&
            renderer.albumTint == settings.albumTint &&
            renderer.rimStrengthScale == rimScale &&
            renderer.sweepColorMode == settings.sweepColor &&
            renderer.sweepStyle == settings.sweepStyle &&
            renderer.batteryStyle == settings.batteryRingStyle &&
            renderer.batteryWidth == renderer.dp(settings.batteryRingWidth.toFloat()) &&
            renderer.batteryGap == renderer.dp(settings.batteryRingGap.toFloat()) &&
            renderer.batteryTint == batteryTint) {
            return
        }
        renderer.look = effectiveLook
        renderer.rimMode = settings.rim
        renderer.calmBars = settings.calmBars
        renderer.bands = bands
        renderer.spectrumStyle = settings.spectrumStyle
        renderer.spectrumColor = settings.spectrumColor
        renderer.accent = accent
        renderer.glass = mode
        renderer.surface = settings.surface
        renderer.albumTint = settings.albumTint
        renderer.rimStrengthScale = rimScale
        renderer.sweepColorMode = settings.sweepColor
        renderer.sweepStyle = settings.sweepStyle
        renderer.batteryStyle = settings.batteryRingStyle
        renderer.batteryWidth = renderer.dp(settings.batteryRingWidth.toFloat())
        renderer.batteryGap = renderer.dp(settings.batteryRingGap.toFloat())
        renderer.batteryTint = batteryTint
        invalidate()
    }

    /**
     * Makes, dresses or drops the glass behind the pill and the bubble. Never from onDraw: all
     * but the bounds reach SurfaceFlinger only with the frame after the one they're set in.
     */
    private fun setGlass(glass: IslandGlass?) {
        val root = viewRootImpl
        if (glass == null || !glass.live || root == null) {
            pillGlass?.setVisible(false, false)
            bubbleGlass?.setVisible(false, false)
            pillGlass = null
            bubbleGlass = null
            scene.backdrop = null
            return
        }
        val pill = pillGlass ?: root.createBackgroundBlurDrawable().also {
            it.setCornerRadius(STADIUM)
            pillGlass = it
        }
        val bubble = bubbleGlass ?: root.createBackgroundBlurDrawable().also {
            it.setCornerRadius(STADIUM)
            bubbleGlass = it
        }
        glass.dressPill(pill, pillTint)
        glass.dressPill(bubble, bubbleTint)
        pill.setVisible(true, false)
        bubble.setVisible(true, false)
        scene.backdrop = backdrop
    }

    private fun update() {
        val repo = repository ?: return
        if (!active) return
        if (updating) {
            again = true
            return
        }
        updating = true
        try {
            do {
                again = false
                allowed = settings.enabled && barState == StatusBarState.SHADE && !expanded &&
                    !(settings.hideLandscape && landscape) && repo.interactive
                if (current === this) repo.canShowNow = allowed && !repo.fullscreen
                // Fullscreen Smart Quiet: hide all, critical calls/alerts only, or ghost camera ring.
                val quietFullscreen = repo.fullscreenQuiet
                visible = allowed && (!repo.fullscreen ||
                    (!settings.hideFullscreen && repo.revealed) ||
                    (quietFullscreen && settings.fullscreenMode != IslandSettings.FULLSCREEN_HIDE_ALL))
                scene.setVisible(visible)
                updateBattery()
                // A glass card shows the pill or bubble it grew out of: leave that one out.
                val covering = repo.covering
                scene.setCovered(pill = covering != null && covering == state.primary?.key,
                    bubble = covering != null && covering == state.secondary?.key)
                // Nothing moves under an open card.
                scene.barsAllowed = repo.interactive && repo.openCards.isEmpty()
                if (!allowed) IslandCardWindow.dismiss()
                refresh(force = false)
                updateOwner()
                publishRoom()
                makeRoom()
            } while (again)
        } finally {
            updating = false
        }
    }

    private fun updateBattery() {
        val repo = repository ?: return
        if (!active) return
        val mode = settings.batteryRing
        scene.setBattery(mode != IslandRenderer.BATTERY_OFF &&
            (mode == IslandRenderer.BATTERY_ALWAYS || repo.batteryPlugged) &&
            barState == StatusBarState.SHADE && !expanded && repo.interactive &&
            (!repo.fullscreen || repo.revealed) && repo.openCards.isEmpty(),
            repo.batteryLevel, repo.batteryPlugged)
    }

    /** New faces for new items, or for every item on the second's tick. */
    private fun refresh(force: Boolean) {
        val now = System.currentTimeMillis()
        val p = state.primary
        val s = state.secondary
        if (force || p !== primaryItem) {
            primaryItem = p
            primaryFace = p?.let { faces.face(it, now) }
        }
        if (force || s !== secondaryItem) {
            secondaryItem = s
            secondaryFace = s?.let { faces.face(it, now) }
        }
        scene.setState(pillFace, secondaryFace, state.more > 0, state.minimized)
        scene.setStack(
            if (sample != null && p == null) 1 else state.items.size,
            state.items.getOrNull(1)?.color ?: 0,
            state.items.getOrNull(2)?.color ?: 0,
        )
        setTicking(visible && (ticks(p) || ticks(s)))
        repository?.sound?.show(barFrame, visible && scene.barsAllowed && !state.minimized &&
            renderer.look != IslandRenderer.LOOK_GHOST && renderer.heard != null &&
            p?.kind == IslandKind.MUSIC && p.playing)
    }

    private fun ticks(item: IslandItem?) = item != null && item.chronometerBase > 0L &&
        (item.kind == IslandKind.CALL || item.kind == IslandKind.TIMER ||
            item.kind == IslandKind.STOPWATCH || item.kind == IslandKind.SCREEN_RECORD ||
            item.kind == IslandKind.RECORDING || item.kind == IslandKind.LIVE)

    private fun setTicking(on: Boolean) {
        if (on == ticking) return
        ticking = on
        val tick = repository?.tick ?: return
        if (on) tick.add(second) else tick.remove(second)
    }

    // Geometry

    /** Finds the lens from the display cutout and the room between the clock and the icons. */
    private fun updateGeometry() {
        if (!active || width == 0 || height == 0) return
        getLocationInWindow(loc)
        getLocationOnScreen(other)
        val winX = other[0] - loc[0]
        val winY = other[1] - loc[1]
        var lensX = width / 2f
        var lensY = 0f
        mode = IslandScene.MODE_CENTER
        var cutout: RectF? = null
        val kind = IslandLens.hole(rootWindowInsets?.displayCutout, winX, winY, hole)
        if (kind != IslandLens.NONE) {
            lensX = hole.centerX() - loc[0]
            lensY = hole.centerY() - loc[1]
            mode = IslandLens.mode(lensX, width.toFloat())
            cutout = hole
        }
        cutoutBottom = if (cutout != null) hole.bottom + winY else 0f
        renderer.pillScale = settings.pillScale
        renderer.thicknessScale = settings.thicknessScale
        renderer.lensScale = settings.lensScale
        val fit = IslandLens.fit(cutout, settings.pillScale,
            renderer.designPillHeight, renderer.dp(6f),
            thicknessScale = settings.thicknessScale,
            edge = if (kind == IslandLens.HOLE) renderer.dp(1f) else 0f)
        renderer.spanHeight = fit.pillHeight
        renderer.pillHeight = fit.pillHeight
        renderer.holdLens(fit.lensR)
        val lensR = fit.lensR
        val lensDx = fit.lensDx
        val lensDy = fit.lensDy
        if (lensR <= 0f) {
            val side = startSide
            lensY = height / 2f
            if (side != null && side.height > 0) {
                side.getLocationInWindow(other)
                lensY = other[1] - loc[1] + side.height / 2f
            }
        }
        val placed = IslandLens.place(lensY, height.toFloat(), settings.offsetY * density,
            renderer.pillHeight, lensR, lensDy, density)
        renderer.pillHeight = placed.pillHeight
        renderer.spanHeight = min(renderer.spanHeight, placed.pillHeight)
        this.placed = placed
        scene.batteryRoom = min(min(placed.lensY, height - placed.lensY) - lensR - lensDy,
            min(lensX, width - lensX) - lensR - lensDx)
        // The clock's half and the icons' half, by where their containers are. The pill grows
        // its text into the room they leave with all they hold (minX to maxX). What it can't do
        // without takes more (hardMin to hardMax): the notification and status icons nearest it
        // fold into their overflow dots, but the clock and the battery stay. A corner pill also
        // pushes its own half along past it, and there the notification icons always fold.
        // Both are measured as the halves would lay out unpadded, so the padding the island adds
        // never feeds back into how wide it gets.
        var minX = 0f
        var maxX = width.toFloat()
        var hardMin = 0f
        var hardMax = width.toFloat()
        val clear = renderer.clearance
        for ((i, side) in arrayOf(startSide, endSide).withIndex()) {
            val half = halves[i]
            half.box = null
            if (side == null) continue
            val box = side.parent as? View ?: side
            box.getLocationInWindow(other)
            val cl = (other[0] - loc[0]).toFloat()
            val cr = cl + box.width
            val onLeft = (cl + cr) / 2f < width / 2f
            val own = mode != IslandScene.MODE_CENTER && (mode == IslandScene.MODE_LEFT) == onLeft
            if (!own && (side.visibility != VISIBLE || side.width == 0 || side.alpha == 0f)) continue
            half.box = box
            // In the middle the pill sits between the halves; in a corner it comes before both.
            half.after = if (mode == IslandScene.MODE_CENTER) !onLeft else mode == IslandScene.MODE_LEFT
            half.left = cl + half.base(box, onLeft = true)
            half.right = cr - half.base(box, onLeft = false)
            val all = natural(side)
            val hard = if (side === startSide) startKeep(side) else endKeep(side, all)
            val soft = if (own && side === startSide) hard else max(all, hard)
            if (half.after) {
                maxX = min(maxX, half.right - soft - clear)
                hardMax = min(hardMax, half.right - hard - clear)
            } else {
                minX = max(minX, half.left + soft + clear)
                hardMin = max(hardMin, half.left + hard + clear)
            }
        }
        lensCy = placed.lensY
        scene.setGeometry(lensX, placed.lensY, lensR, lensDx, lensDy, mode, minX, maxX, height.toFloat(),
            hardMin, hardMax, placed.pillY)
        updateOwner()
        publishRoom()
        makeRoom()
    }

    /**
     * What the start half keeps when the pill needs its room: the clock and whatever sits before
     * the notification icons, then room for their overflow dot. Without notification icons, a chip
     * only measured as laid out (screen recording, cast) gets one icon's room to grow into before
     * the pill backs off, even while it shows nothing, so one that starts beside the pill appears.
     */
    private fun startKeep(side: View): Float {
        val row = startRow ?: return natural(side)
        val rows = row as? DualRowLayout
        val pads = (row.paddingLeft + row.paddingRight).toFloat()
        var above = pads + (rows?.getRowInset(0) ?: 0)
        var keep = pads + (rows?.getRowInset(1) ?: 0)
        var grows = false
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            if (child.id == R.id.start_side_notif_and_chip_container) break
            val w = natural(child) + margins(child)
            if (rows?.getRow(i) == 0) above += w else keep += w
            if (child.visibility != GONE && !child.measurable()) grows = true
        }
        val icons = notificationIcons
            ?: side.findViewById<ViewGroup>(R.id.notificationIcons)?.also { notificationIcons = it }
        keep += when {
            icons != null && icons.isShown && icons.childCount > 0 ->
                icons.paddingLeft + icons.paddingRight + icons.getChildAt(0).width
            grows -> iconFrame
            else -> 0
        }
        return max(keep, above)
    }

    /** Whether [natural] works [this]'s width out rather than taking it as laid out. */
    private fun View.measurable(): Boolean = (layoutParams?.width ?: 0) > 0 ||
        this is NotificationIconContainer || this is StatusIconContainer || this is TextView ||
        this is LinearLayout || this is FrameLayout || this is RelativeLayout

    /**
     * What the end half keeps when the pill needs its room: all it holds ([all]) but its status
     * icons, which fold into their dot.
     */
    private fun endKeep(side: View, all: Float): Float {
        val icons = statusIcons
        if (icons == null || !icons.isShown || !icons.isInside(side)) return all
        // StatusIconContainer's dot takes one icon's frame.
        val own = natural(icons)
        val folded = min(own, (icons.paddingLeft + icons.paddingRight + iconFrame).toFloat())
        val rows = icons.parent as? DualRowLayout
        if (rows == null || rows.getRow(0) < 0) return all - own + folded
        val row = rows.getRow(rows.indexOfChild(icons))
        return all - natural(rows) + max(rowWidth(rows, row) - own + folded, rowWidth(rows, 1 - row))
    }

    private fun View.isInside(ancestor: View): Boolean {
        var v: View? = this
        while (v != null && v !== ancestor) v = v.parent as? View
        return v === ancestor
    }

    private fun margins(v: View): Int = if (v.visibility == GONE) 0 else
        (v.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.leftMargin + it.rightMargin } ?: 0

    /**
     * [v]'s width as it would lay out with room to spare, which the island's padding doesn't
     * change: icons it folded away count again, and text counts with its widest digits, so the
     * clock ticking over doesn't move the pill.
     */
    private fun natural(v: View): Float {
        if (v.visibility == GONE) return 0f
        val fixed = v.layoutParams?.width ?: 0
        if (fixed > 0) return fixed.toFloat()
        val pads = (v.paddingLeft + v.paddingRight).toFloat()
        return when (v) {
            // As its onMeasure adds them up: icons to the limit, and one more for the dot.
            is NotificationIconContainer -> {
                var w = pads
                val limit = v.maxIconsAmount
                val shown = if (limit < v.childCount) limit + 1 else v.childCount
                for (i in 0 until shown) w += v.getChildAt(i).width
                w
            }
            is StatusIconContainer -> pads + statusIconsWidth(v)
            // It draws its readout itself rather than as text.
            is NetworkTraffic -> pads + v.contentWidth
            is Clock -> if (v.isBigDay) v.measuredWidth.toFloat()
                else max(textWidth(v), v.minimumWidth.toFloat())
            is TextView -> max(textWidth(v), v.minimumWidth.toFloat())
            is LinearLayout -> {
                if (v.orientation != LinearLayout.HORIZONTAL) return v.width.toFloat()
                max(rowWidth(v, 0), rowWidth(v, 1))
            }
            is FrameLayout, is RelativeLayout -> {
                val g = v as ViewGroup
                var w = 0f
                for (i in 0 until g.childCount) w = max(w, g.getChildAt(i).let { natural(it) + margins(it) })
                pads + w
            }
            else -> v.width.toFloat()
        }
    }

    /** One of [v]'s rows as [natural] adds it up. Without two rows, the first holds everything. */
    private fun rowWidth(v: LinearLayout, row: Int): Float {
        val rows = v as? DualRowLayout
        var w = (v.paddingLeft + v.paddingRight).toFloat() + (rows?.getRowInset(row) ?: 0)
        for (i in 0 until v.childCount) {
            if (max(rows?.getRow(i) ?: 0, 0) != row) continue
            w += v.getChildAt(i).let { natural(it) + margins(it) }
        }
        return w
    }

    /** StatusIconContainer's icons as its onMeasure adds them up, from the battery end: seven, or six and the dot. */
    private fun statusIconsWidth(v: ViewGroup): Float {
        var count = 0
        for (i in 0 until v.childCount) if (v.getChildAt(i).showsIcon()) count++
        val most = if (count <= MAX_STATUS_ICONS) MAX_STATUS_ICONS else MAX_STATUS_ICONS - 1
        var w = 0f
        var n = 0
        for (i in v.childCount - 1 downTo 0) {
            val c = v.getChildAt(i)
            if (!c.showsIcon()) continue
            if (n == most) {
                w += iconFrame
                break
            }
            w += c.width + c.paddingStart + c.paddingEnd + if (n == count - 1) 0 else iconSpacing
            n++
        }
        return w
    }

    private fun View.showsIcon(): Boolean =
        this is StatusIconDisplayable && isIconVisible && !isIconBlocked &&
            (parent as? StatusIconContainer)?.isSlotIgnored(slot) != true

    private fun textWidth(v: TextView): Float {
        var text: CharSequence = v.text
        if (text.any { Character.isDigit(it) }) {
            // Each digit becomes the widest of its own script's ten. A fresh copy with only the
            // spans that size text: copying the TextView's own text would carry its watchers, and
            // changing the copy would tell the TextView it changed.
            val source = text
            var zero = '\u0000'
            var wide = '0'
            val copy = SpannableString(String(CharArray(source.length) { i ->
                val c = source[i]
                if (!Character.isDigit(c)) {
                    c
                } else {
                    val z = c - Character.digit(c, 10)
                    if (z != zero) {
                        zero = z
                        wide = widestDigit(v.paint, z)
                    }
                    wide
                }
            }))
            if (source is Spanned) {
                TextUtils.copySpansFrom(source, 0, source.length, MetricAffectingSpan::class.java, copy, 0)
            }
            text = copy
        }
        return ceil(Layout.getDesiredWidth(text, v.paint)) + v.compoundPaddingLeft + v.compoundPaddingRight
    }

    /** The widest of the ten digits from [zero] in [p]. */
    private fun widestDigit(p: Paint, zero: Char): Char {
        var widest = zero
        var most = 0f
        for (d in 0..9) {
            digit[0] = zero + d
            val w = p.measureText(digit, 0, 1)
            if (w > most) {
                most = w
                widest = digit[0]
            }
        }
        return widest
    }

    /** Pads each half on the pill's side by as far as the pill, its bubble and the clearance reach in. */
    private fun makeRoom() {
        var spans = false
        if (visible && scene.hasGeometry) {
            scene.span(pillFace, span)
            spans = !span.isEmpty
        }
        // Rounded down: rounding up would take a pixel from icons that just fit, and fold one.
        for (half in halves) {
            val pad = when {
                !spans || half.box == null -> 0
                half.after -> (span.right + renderer.clearance - half.left).toInt()
                else -> (half.right - span.left + renderer.clearance).toInt()
            }
            half.want = pad.coerceAtLeast(0)
        }
        push()
    }

    /** Gives each half the padding it wants, undoing older ones; never mid-layout. */
    private fun push() {
        if (halves.all { it.settled }) return
        if (isInLayout) {
            if (!pushPending) {
                pushPending = true
                post(pushLater)
            }
            return
        }
        for (half in halves) half.apply()
    }

    /** One half of the bar: its container, its inside without the island's padding, and that padding. */
    private class Half {
        var box: View? = null
        /** The pill comes before it, so it is padded on the left; else on the right. */
        var after = false
        var left = 0f
        var right = 0f
        var want = 0
        private var padded: View? = null
        private var padLeft = false
        private var base = 0
        private var pad = 0
        private var clips = true

        val settled: Boolean
            get() = if (want == 0 || box == null) padded == null else padded === box && padLeft == after && pad == want

        /** [v]'s padding on its left, or right, before the island added to it. */
        fun base(v: View, onLeft: Boolean): Int = when {
            padded === v && padLeft == onLeft -> base
            onLeft -> v.paddingLeft
            else -> v.paddingRight
        }

        fun apply() {
            val v = box
            if (padded != null && (padded !== v || padLeft != after || want == 0)) restore()
            if (v == null || want == 0) return
            if (padded == null) {
                padded = v
                padLeft = after
                base = if (after) v.paddingLeft else v.paddingRight
                // Padding would clip what moves past it, like the system event slide; the
                // halves draw unclipped.
                (v as? ViewGroup)?.let {
                    clips = it.clipToPadding
                    it.clipToPadding = false
                }
            }
            if (pad == want) return
            pad = want
            if (padLeft) v.setPadding(base + want, v.paddingTop, v.paddingRight, v.paddingBottom)
            else v.setPadding(v.paddingLeft, v.paddingTop, base + want, v.paddingBottom)
        }

        fun restore() {
            val v = padded ?: return
            if (padLeft) v.setPadding(base, v.paddingTop, v.paddingRight, v.paddingBottom)
            else v.setPadding(v.paddingLeft, v.paddingTop, base, v.paddingBottom)
            (v as? ViewGroup)?.clipToPadding = clips
            padded = null
            pad = 0
        }
    }

    /** Tells the repository whether a message would be readable, before it holds a heads-up back. */
    private fun publishRoom() {
        val repo = repository ?: return
        if (current !== this) return
        repo.pillRoom = scene.hasRoom(bubble = false)
        repo.bubbleRoom = scene.hasRoom(bubble = true)
    }

    /**
     * Tells Launcher3 which app has the pill and where the pill sits, in portrait screen pixels,
     * so going home from that app flies it in. Kept while the island steps aside for the app.
     */
    private fun updateOwner() {
        val repo = repository ?: return
        if (current !== this) return
        val lead = state.lead
        if (lead == null || !settings.enabled) {
            ownerKey = null
            lastOwnerLead = null
            lastOwnerFace = null
            repo.setOwner(null, null)
            return
        }
        if (!scene.hasGeometry || landscape) {
            // No portrait layout to measure: keep what was written for this item, else nothing.
            if (lead.key != ownerKey) {
                ownerKey = null
                lastOwnerLead = null
                lastOwnerFace = null
                repo.setOwner(null, null)
            }
            return
        }
        val face = when {
            lead === primaryItem -> primaryFace ?: faces.face(lead)
            lead === lastOwnerLead && lastOwnerFace != null -> lastOwnerFace!!
            else -> faces.face(lead).also {
                lastOwnerLead = lead
                lastOwnerFace = it
            }
        }
        // A folded island comes back as its ring, even while its item steps aside for its app.
        scene.bounds(face, box, ring = renderer.look == IslandRenderer.LOOK_GHOST || repo.foldsAround(lead))
        getLocationOnScreen(other)
        ownerKey = lead.key
        repo.setOwner(lead.packageName, Rect(
            (box.left + other[0]).roundToInt(), (box.top + other[1]).roundToInt(),
            (box.right + other[0]).roundToInt(), (box.bottom + other[1]).roundToInt()))
    }

    // Drawing

    override fun onDraw(canvas: Canvas) {
        if (!active) return
        bubbleGlassDrawn = false
        val delay = scene.draw(canvas, AnimationUtils.currentAnimationTimeMillis())
        // A bubble that isn't drawn starts its next showing clear, not at the alpha it left with:
        // that would reach SurfaceFlinger before the first frame sets its own.
        bubbleGlass?.takeIf { !bubbleGlassDrawn && it.alpha != 0 }?.alpha = 0
        setBars(delay == IslandScene.BAR_FRAME_MS && !scene.sweeping)
        // One pending bar frame at most: every extra draw would start another chain.
        removeCallbacks(barFrame)
        // A glass alpha set in this frame ships with the next one, so draw it.
        val next = if (glassPending) 0L else delay
        glassPending = false
        if (next == 0L) postInvalidateOnAnimation() else if (next > 0L) postDelayed(barFrame, next)
    }

    /** The bars run at 30 fps; let the display drop its rate while they are all that moves. */
    private fun setBars(on: Boolean) {
        if (on == bars) return
        bars = on
        setRequestedFrameRate(if (on) REQUESTED_FRAME_RATE_CATEGORY_LOW else REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
    }

    // Touch

    private fun trackVelocity(e: MotionEvent) {
        val v = velocity ?: VelocityTracker.obtain().also { velocity = it }
        v.addMovement(e)
    }

    private fun recycleVelocity() {
        velocity?.recycle()
        velocity = null
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                target = scene.hit(e.x, e.y)
                if (target == IslandScene.HIT_NONE) return false
                val pressedItem =
                    if (target == IslandScene.HIT_BUBBLE) state.secondary else state.primary
                pressedKey = pressedItem?.key
                downX = e.x
                downY = e.y
                moved = false
                swiping = false
                cycleArmed = false
                pinching = false
                held = false
                recycleVelocity()
                trackVelocity(e)
                if (settings.pressStretch && !state.minimized) {
                    scene.setPressed(true, bubble = target == IslandScene.HIT_BUBBLE,
                        now = SystemClock.uptimeMillis())
                }
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (target == IslandScene.HIT_NONE) return false
                trackVelocity(e)
                val dx = e.x - downX
                val dy = e.y - downY
                if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    moved = true
                    removeCallbacks(longPress)
                    scene.setPressed(false, now = SystemClock.uptimeMillis())
                    // Sideways dismisses the touched activity, and up folds the island into the camera;
                    // down still pulls the shade, which intercepts.
                    if (!held && abs(dx) > abs(dy)) {
                        swiping = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else if (!held && dy < 0f && target == IslandScene.HIT_PILL &&
                        repository?.canMinimize() == true) {
                        pinching = true
                        pinchY = e.y
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                if (swiping) {
                    scene.setDrag(dx, bubble = target == IslandScene.HIT_BUBBLE)
                    if (target == IslandScene.HIT_PILL && settings.stackSwipe &&
                        state.items.size > 1 && !state.minimized) {
                        val armed = abs(dx) >= touchSlop * CYCLE_SLOP_MULT
                        if (armed != cycleArmed) {
                            cycleArmed = armed
                            if (armed) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                }
                // The pill sits at the top edge, so there's little room to swipe: it folds a few dp up.
                if (pinching) scene.setPinch((pinchY - e.y) / (PINCH_DP * density))
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                scene.setPressed(false, now = SystemClock.uptimeMillis())
                trackVelocity(e)
                velocity?.computeCurrentVelocity(1000)
                val vx = velocity?.xVelocity ?: 0f
                recycleVelocity()
                val hit = target
                val wasArmed = cycleArmed
                cycleArmed = false
                target = IslandScene.HIT_NONE
                if (swiping) {
                    swiping = false
                    val dx = e.x - downX
                    val flung = abs(dx) > FLING_MIN_DP * density &&
                        abs(vx) > FLING_TUCK_DP * density && dx * vx > 0f
                    val cycleable = hit == IslandScene.HIT_PILL && settings.stackSwipe &&
                        state.items.size > 1 && !state.minimized
                    val cycleSlop = touchSlop * CYCLE_SLOP_MULT
                    val cycleFlung = abs(dx) > touchSlop &&
                        abs(vx) > FLING_TUCK_DP * density && dx * vx > 0f
                    when {
                        cycleable -> {
                            if (abs(dx) >= cycleSlop || cycleFlung) {
                                val cycled = repository?.cycle(if (dx < 0f) 1 else -1) == true
                                if (cycled && !wasArmed) {
                                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            }
                        }
                        abs(dx) <= TUCK_DP * density && !flung -> Unit
                        hit == IslandScene.HIT_BUBBLE &&
                            settings.bubbleSwipe == IslandSettings.BUBBLE_SWIPE_SWAP -> {
                            if (pressed(bubble = true) != null) swap()
                        }
                        else -> {
                            val gone = pressed(bubble = hit == IslandScene.HIT_BUBBLE)
                                ?.let { repository?.dismiss(it.key) } == true
                            if (gone) performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                        }
                    }
                    scene.releaseDrag(SystemClock.uptimeMillis())
                } else if (pinching) {
                    pinching = false
                    // Any swipe that is still up when it ends: there's little room above the pill.
                    val folds = downY - e.y >= touchSlop &&
                        pressed(bubble = false)?.let { repository?.minimize(it.key) } == true
                    if (folds) performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                    scene.releasePinch(SystemClock.uptimeMillis(), minimizing = folds)
                } else if (!moved && !held) {
                    tap(hit)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                scene.setPressed(false, now = SystemClock.uptimeMillis())
                recycleVelocity()
                target = IslandScene.HIT_NONE
                cycleArmed = false
                if (swiping) scene.releaseDrag(SystemClock.uptimeMillis())
                if (pinching) scene.releasePinch(SystemClock.uptimeMillis(), minimizing = false)
                swiping = false
                pinching = false
                return true
            }
        }
        return target != IslandScene.HIT_NONE
    }

    /** The pressed item, if it still holds the slot it was pressed in; null if it left or moved. */
    private fun pressed(bubble: Boolean): IslandItem? =
        (if (bubble) state.secondary else state.primary)?.takeIf { it.key == pressedKey }

    private fun tap(hit: Int) {
        pressed(bubble = hit == IslandScene.HIT_BUBBLE)?.let { act(hit, it) }
    }

    /** A tap on [hit], for [item]: the one pressed, or for TalkBack, which presses nothing, the slot's. */
    private fun act(hit: Int, item: IslandItem) {
        val repo = repository ?: return
        when (hit) {
            // A folded island opens back up first.
            IslandScene.HIT_PILL -> if (state.minimized) repo.expand() else runAction(settings.tapAction, item, bubble = false)
            IslandScene.HIT_DECLINE -> repo.decline(item)
            IslandScene.HIT_ANSWER -> repo.answer(item)
            IslandScene.HIT_BUBBLE -> runAction(settings.tapAction, item, bubble = true)
        }
    }

    private fun hold() {
        held = true
        scene.setPressed(false, now = SystemClock.uptimeMillis())
        val hit = target
        if (hit == IslandScene.HIT_NONE) return
        val item = pressed(bubble = hit == IslandScene.HIT_BUBBLE) ?: return
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        when (hit) {
            IslandScene.HIT_BUBBLE -> runAction(settings.holdAction, item, bubble = true)
            IslandScene.HIT_PILL -> runAction(settings.holdAction, item, bubble = false)
            else -> openCard(item)
        }
    }

    private fun runAction(action: Int, item: IslandItem, bubble: Boolean) {
        val repo = repository ?: return
        when (action) {
            IslandSettings.ACTION_OPEN_CARD -> openCard(item, bubble)
            IslandSettings.ACTION_OPEN_APP -> openApp(item, bubble)
            IslandSettings.ACTION_PRIMARY -> {
                if (repo.performPrimaryAction(item)) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                } else {
                    openCard(item, bubble)
                }
            }
            IslandSettings.ACTION_MINIMIZE -> {
                if (!bubble && repo.minimize(item.key)) {
                    performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                } else {
                    openCard(item, bubble)
                }
            }
            IslandSettings.ACTION_DISMISS -> {
                if (repo.dismiss(item.key)) {
                    performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                }
            }
            else -> openCard(item, bubble)
        }
    }

    /** Opens [item]'s app, or its card when it has none; the flashlight turns off instead. */
    private fun openApp(item: IslandItem, bubble: Boolean) {
        val repo = repository ?: return
        when {
            item.kind == IslandKind.FLASHLIGHT -> repo.torchOff()
            !repo.open(item, launchController(if (bubble) scene.bubble else scene.pill)) ->
                openCard(item, bubble)
        }
    }

    private fun swap() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        repository?.swap()
    }

    /** Opens [item]'s card, grown out of the pill or the bubble. */
    fun openCard(item: IslandItem, bubble: Boolean = false, focusable: Boolean = true) {
        val repo = repository ?: return
        val from = RectF(if (bubble) scene.bubble else scene.pill)
        if (from.isEmpty) {
            // Not drawn yet, as when a call rings into an empty island: grow out of the lens.
            val r = 10f * resources.displayMetrics.density
            from.set(scene.lensX - r, lensCy - r, scene.lensX + r, lensCy + r)
        }
        getLocationOnScreen(other)
        from.offset(other[0].toFloat(), other[1].toFloat())
        val well = RectF()
        scene.well(well)
        if (!well.isEmpty) well.offset(other[0].toFloat(), other[1].toFloat())
        IslandCardWindow.open(context, repo, item, from, renderer.rimColor(faces.face(item)), focusable, well,
            cutoutBottom)
    }

    /** Screen bounds of the body [item] folds into, and its rim colour in the current look. */
    internal fun cardAnchor(item: IslandItem, outFrom: RectF): Int {
        val useBubble = state.secondary != null && !scene.bubble.isEmpty &&
            (item.key == state.secondary?.key || item.key != state.primary?.key)
        val src = if (useBubble) scene.bubble else scene.pill
        if (!src.isEmpty) {
            outFrom.set(src)
            getLocationOnScreen(other)
            outFrom.offset(other[0].toFloat(), other[1].toFloat())
        }
        return renderer.rimColor(faces.face(item))
    }

    /**
     * The app grows out of [from], the pill or the bubble, and both hide while it does; Ghost
     * has neither.
     */
    private fun launchController(from: RectF): ActivityTransitionAnimator.Controller? {
        val container = rootView as? ViewGroup ?: return null
        if (from.isEmpty || scene.ghost) return null
        getLocationOnScreen(other)
        val bounds = Rect(
            (from.left + other[0]).roundToInt(), (from.top + other[1]).roundToInt(),
            (from.right + other[0]).roundToInt(), (from.bottom + other[1]).roundToInt())
        val radius = from.height() / 2f
        return object : ActivityTransitionAnimator.Controller {
            override var transitionContainer: ViewGroup = container
            override val isLaunching = true

            override fun createAnimatorState() = TransitionAnimator.State(
                top = bounds.top, bottom = bounds.bottom, left = bounds.left, right = bounds.right,
                topCornerRadius = radius, bottomCornerRadius = radius)

            override fun onIntentStarted(willAnimate: Boolean) {
                if (!willAnimate) endLaunchNow()
            }

            override fun onTransitionAnimationStart(isExpandingFullyAbove: Boolean) {
                removeCallbacks(endLaunch)
                scene.launching = true
            }

            override fun onTransitionAnimationEnd(isExpandingFullyAbove: Boolean) {
                // The app is in front, but the island hears so only when the task stack says:
                // stay hidden until then so the pill doesn't flash back over the app.
                removeCallbacks(endLaunch)
                postDelayed(endLaunch, LAUNCH_HOLD_MS)
            }

            override fun onTransitionAnimationCancelled(newKeyguardOccludedState: Boolean?) {
                endLaunchNow()
            }
        }
    }

    private fun endLaunchNow() {
        removeCallbacks(endLaunch)
        scene.launching = false
    }

    // Accessibility: the pill and the bubble as two nodes.

    // Only the pill and the bubble take hovers, so TalkBack still finds the clock and icons below.
    override fun dispatchHoverEvent(event: MotionEvent): Boolean = a11y.dispatchHoverEvent(event)

    private inner class Accessibility : ExploreByTouchHelper(this@IslandView) {
        override fun getVirtualViewAt(x: Float, y: Float): Int = when (scene.hit(x, y)) {
            IslandScene.HIT_NONE -> ExploreByTouchHelper.INVALID_ID
            IslandScene.HIT_BUBBLE -> ID_BUBBLE
            else -> ID_PILL
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            if (scene.pillFace != null) ids += ID_PILL
            if (scene.shownBubble != null) ids += ID_BUBBLE
        }

        @Suppress("DEPRECATION")
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val pill = id == ID_PILL
            val face = if (pill) scene.pillFace else scene.shownBubble
            // A ring is where Ghost or a folded island draws it, not where the pill would be.
            val r = if (pill && scene.ghost && face != null) RectF().also { scene.bounds(face, it) }
                else if (pill) scene.pill else scene.bubble
            node.contentDescription = face?.description ?: ""
            node.setBoundsInParent(if (r.isEmpty) Rect(0, 0, 1, 1) else
                Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt()))
            val folded = pill && state.minimized
            node.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK,
                context.getString(if (folded) R.string.rr_island_expand else R.string.rr_island_details)))
            val hold = holdLabel(if (pill) state.primary else state.secondary)
            if (hold != 0) {
                node.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK,
                    context.getString(hold)))
            }
            node.addAction(AccessibilityActionCompat(R.id.rr_island_hide,
                context.getString(R.string.rr_island_hide)))
            if (pill) {
                if (repository?.canMinimize() == true) {
                    node.addAction(AccessibilityActionCompat(R.id.rr_island_minimize,
                        context.getString(R.string.rr_island_minimize)))
                }
            } else {
                node.addAction(AccessibilityActionCompat(R.id.rr_island_swap,
                    context.getString(R.string.rr_island_swap)))
            }
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
            val pill = id == ID_PILL
            when (action) {
                AccessibilityNodeInfoCompat.ACTION_CLICK -> {
                    val item = (if (pill) state.primary else state.secondary) ?: return false
                    act(if (pill) IslandScene.HIT_PILL else IslandScene.HIT_BUBBLE, item)
                }
                AccessibilityNodeInfoCompat.ACTION_LONG_CLICK -> {
                    val item = (if (pill) state.primary else state.secondary) ?: return false
                    runAction(settings.holdAction, item, bubble = !pill)
                }
                R.id.rr_island_hide -> {
                    val item = (if (pill) state.primary else state.secondary) ?: return false
                    if (repository?.dismiss(item.key) != true) return false
                }
                R.id.rr_island_minimize ->
                    if (state.primary?.let { repository?.minimize(it.key) } != true) return false
                R.id.rr_island_swap -> swap()
                else -> return false
            }
            return true
        }

        /** The label for a hold on [item]; 0 when it opens the card, as a tap does. */
        private fun holdLabel(item: IslandItem?): Int = when {
            item == null -> 0
            item.kind == IslandKind.FLASHLIGHT -> R.string.now_bar_turn_off
            repository?.opens(item) == true -> R.string.rr_island_open
            else -> 0
        }
    }

    companion object {
        private const val ID_PILL = 1
        private const val ID_BUBBLE = 2
        /** A swipe this long dismisses the touched pill or bubble. */
        private const val TUCK_DP = 40f
        private const val FLING_MIN_DP = 16f
        private const val FLING_TUCK_DP = 500f
        private const val CYCLE_SLOP_MULT = 2.5f
        /** A swipe up this long takes the pill to its smallest before it folds into the camera. */
        private const val PINCH_DP = 12f
        /** A pill showing up this soon after a swipe home is where the app landed. */
        private const val LAND_MS = 700L
        /** How long the pill stays hidden after an app grew out of it. */
        private const val LAUNCH_HOLD_MS = 600L
        private const val SAMPLE_MS = 2500L
        private const val SAMPLE_KEY = "rr_island_sample"
        private const val RETRY_MS = 1000L
        /** StatusIconContainer.MAX_ICONS. */
        private const val MAX_STATUS_ICONS = 7
        /** A corner radius past half of any height: SurfaceFlinger trims it to a pill or a circle. */
        private const val STADIUM = 10000f

        /** The island drawing on the built-in display, the one that sets what it can show. */
        private var current: IslandView? = null

        internal fun anchorFor(item: IslandItem, outFrom: RectF): Int? =
            current?.cardAnchor(item, outFrom)

        internal fun dump(pw: PrintWriter) {
            val v = current ?: return
            pw.println("  geometry: bar=${v.height} hole=${v.hole.toShortString()} lensX=${v.scene.lensX} " +
                "lensR=${v.scene.lensR} placed=${v.placed}")
        }
    }
}
