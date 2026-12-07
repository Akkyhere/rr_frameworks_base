/*
 * SPDX-FileCopyrightText: crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.clocks

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Color.colorToHSV
import android.graphics.Color.HSVToColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.fonts.FontFileUtil
import android.graphics.fonts.FontStyle
import android.graphics.fonts.FontVariationAxis
import android.graphics.text.TextRunShaper
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.UserHandle
import android.provider.Settings
import android.text.format.DateFormat
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextClock
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.airbnb.lottie.LottieAnimationView
import com.android.internal.util.catalyxx.GlassClockView
import com.android.systemui.Dependency
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.media.MediaSessionManager
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R
import com.android.systemui.rr.gridclock.GridClock
import com.android.systemui.rr.nightstand.NightstandController
import com.android.systemui.tuner.TunerService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class ClockStyle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : RelativeLayout(context, attrs), TunerService.Tunable {

    private val tunerService: TunerService = Dependency.get(TunerService::class.java)
    private val statusBarStateController: StatusBarStateController =
        Dependency.get(StatusBarStateController::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val random = java.util.Random()

    private var currentClockView: View? = null
    private var clockStub: ViewStub? = null
    private var clockContainer: ViewGroup? = null

    private val textClocks = ArrayList<TextClock>()
    private val styledTextViews = ArrayList<TextView>()
    private val styledShapes = ArrayList<View>()
    private val faceShapes = ArrayList<Pair<View, ColorStateList?>>()
    private val glassClocks = ArrayList<GlassClockView>()
    private val gridClocks = ArrayList<GridClockView>()

    private var clockStyle = DEFAULT_STYLE
    private var faceStyle = DEFAULT_STYLE
    private var aodStyle = DEFAULT_STYLE
    private var nightstandActive = false
    private var alwaysOn = true
    private var pulsed = false
    private var aodPowerSave = false
    private var nightstandFace = -1
    private var colorMode = COLOR_MODE_DEFAULT
    private var customColor = DEFAULT_CUSTOM_COLOR
    private var clockHue = DEFAULT_HUE
    private var hueBrightness = DEFAULT_HUE_BRIGHTNESS
    private var clockOpacity = DEFAULT_OPACITY
    private var clockFrameMarginTop = DEFAULT_MARGIN_TOP
    private var clockSizeScale = DEFAULT_CLOCK_SIZE
    private val giveWayOn = MutableStateFlow(false)
    private val giveWayEnabled get() = giveWayOn.value
    private var giveWaySize = DEFAULT_GIVE_WAY_SIZE
    private var crowded = false
    private var giveWay = 0f
    private val giveWayAnimation = SpringAnimation(this, GIVE_WAY).apply {
        spring = SpringForce(0f)
            .setStiffness(GIVE_WAY_SPRING.stiffness)
            .setDampingRatio(GIVE_WAY_SPRING.dampingRatio)
        setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE)
    }
    private var gridLooks: String? = null
    private var clockFrameMarginStart = DEFAULT_MARGIN_START
    private var clockWeight = 0
    private val weightedTypefaces = HashMap<Typeface?, Typeface>()

    private var infoLine: ClockInfoLine? = null
    private var infoMode = ClockInfoLine.MODE_OFF
    private var infoText: String? = null
    private var infoLabel: String? = null
    private var infoDate: String? = null
    private val hasInfoLine get() = infoMode != ClockInfoLine.MODE_OFF

    private var gradientEnabled = false
    private var gradientColorStart = DEFAULT_GRADIENT_COLOR_START
    private var gradientColorEnd = DEFAULT_GRADIENT_COLOR_END
    private var gradientAnchorY = DEFAULT_GRADIENT_ANCHOR_Y
    private var gradientRadius = DEFAULT_GRADIENT_RADIUS

    private var gradientAngleDeg = 90

    private var aodAnimEnabled = true
    private var faceSpring: SpringAnimation? = null
    private var albumArtColorEnabled = false
    private var currentAlbumColor: Int? = null

    private var lastUpdateTimeMillis = 0L
    private var isDozing = false
    private var callbacksRegistered = false

    private var currentShiftX = 0
    private var currentShiftY = 0

    private var pendingLayoutListener: View.OnLayoutChangeListener? = null
    private var clockSizeListener: View.OnLayoutChangeListener? = null

    /** Detached preview: looks come only from [onTuningChanged] and nothing is written back. */
    var isPreview = false

    private var clockWobbleOnChargeEnabled = true
    private var wobbleAnimator: ObjectAnimator? = null
    private var wobbleGlowAnimator: android.animation.ValueAnimator? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> forceTimeUpdate()
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                DOZE_PULSE_ACTION -> onTimeChanged()
                Intent.ACTION_POWER_CONNECTED -> {
                    if (clockWobbleOnChargeEnabled && !isDozing) {
                        startWobbleAnimation()
                    }
                }
                Intent.ACTION_POWER_DISCONNECTED -> cancelWobbleAnimation()
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> readAodPowerSave()
            }
        }
    }

    private val aodTickRunnable = object : Runnable {
        override fun run() {
            if (!isDozing || clockStyle == 0) return
            forceTimeUpdate()
            val now = System.currentTimeMillis()
            val nextMinute = ((now / AOD_UPDATE_INTERVAL_MILLIS) + 1) * AOD_UPDATE_INTERVAL_MILLIS
            handler.postDelayed(this, nextMinute - now)
        }
    }

    private val statusBarStateListener = object : StatusBarStateController.StateListener {
        override fun onStateChanged(newState: Int) {}

        override fun onDozingChanged(dozing: Boolean) {
            if (isDozing == dozing) return
            applyDozing(dozing)
        }

        override fun onPulsingChanged(pulsing: Boolean) {
            if (!pulsing || !isDozing || pulsed) return
            pulsed = true
            updateShownFace()
        }
    }

    private val mediaDataListener = object : MediaSessionManager.MediaDataListener {
        override fun onPlaybackStateChanged(state: Int) {
            if (state != PlaybackState.STATE_PLAYING) {
                handler.post {
                    currentAlbumColor = null
                    if (albumArtColorEnabled) applyClockColors()
                }
            }
        }

        override fun onMediaColorsChanged(color: Int) {
            handler.post {
                currentAlbumColor = color
                if (albumArtColorEnabled) applyClockColors()
            }
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        clockStub = findViewById(R.id.clock_view_stub)
        updateClockView()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (callbacksRegistered) return

        tunerService.addTunable(this, *TUNABLE_KEYS)
        statusBarStateController.addCallback(statusBarStateListener)
        if (albumArtColorEnabled) {
            MediaSessionManager.get().addListener(mediaDataListener)
        }

        isDozing = statusBarStateController.isDozing
        aodPowerSave = aodPowerSaveOn()
        tunerService.addTunable(
            this, CLOCK_AOD_STYLE_KEY, ALWAYS_ON_KEY, NIGHTSTAND_ACTIVE_KEY, NIGHTSTAND_FACE_KEY
        )
        for (i in glassClocks.indices) {
            glassClocks[i].setDozing(isDozing)
        }
        for (i in gridClocks.indices) {
            gridClocks[i].setDozing(isDozing)
        }
        if (isDozing) {
            applyClockAlpha()
            applyClockColors()
            startAodTick()
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(DOZE_PULSE_ACTION)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        context.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        callbacksRegistered = true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (!callbacksRegistered) return

        statusBarStateController.removeCallback(statusBarStateListener)
        tunerService.removeTunable(this)
        runCatching { MediaSessionManager.get().removeListener(mediaDataListener) }
        handler.removeCallbacks(aodTickRunnable)
        currentClockView?.animate()?.cancel()
        faceSpring?.cancel()
        giveWayAnimation.cancel()
        cancelWobbleAnimation()
        removePendingLayoutListener()
        runCatching { context.unregisterReceiver(screenReceiver) }
        callbacksRegistered = false
    }

    override fun onTuningChanged(key: String?, newValue: String?) {
        when (key) {
            CLOCK_STYLE_KEY -> {
                clockStyle = TunerService.parseInteger(newValue, DEFAULT_STYLE)
                if (clockStyle != 0 && !isPreview) {
                    Settings.Secure.putIntForUser(
                        context.contentResolver,
                        Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_FACE,
                        0,
                        UserHandle.USER_CURRENT,
                    )
                }
                updateClockView()
            }
            CLOCK_AOD_STYLE_KEY -> {
                aodStyle = TunerService.parseInteger(newValue, DEFAULT_STYLE)
                updateShownFace()
            }
            ALWAYS_ON_KEY -> {
                val default = context.resources
                    .getBoolean(com.android.internal.R.bool.config_dozeAlwaysOnEnabled)
                alwaysOn = TunerService.parseInteger(newValue, if (default) 1 else 0) != 0
                updateShownFace()
            }
            NIGHTSTAND_ACTIVE_KEY -> {
                nightstandActive = TunerService.parseInteger(newValue, 0) == 1
                updateShownFace()
            }
            NIGHTSTAND_FACE_KEY -> {
                nightstandFace = TunerService.parseInteger(newValue, -1)
                updateShownFace()
            }
            CLOCK_COLOR_MODE_KEY -> {
                colorMode = newValue ?: COLOR_MODE_DEFAULT
                applyClockColors()
            }
            CLOCK_CUSTOM_COLOR_KEY -> {
                customColor = TunerService.parseInteger(newValue, DEFAULT_CUSTOM_COLOR)
                if (colorMode == COLOR_MODE_CUSTOM) applyClockColors()
            }
            CLOCK_HUE_KEY -> {
                clockHue = TunerService.parseInteger(newValue, DEFAULT_HUE).coerceIn(0, 360)
                if (colorMode == COLOR_MODE_HUE) applyClockColors()
            }
            CLOCK_HUE_BRIGHTNESS_KEY -> {
                hueBrightness = TunerService.parseInteger(newValue, DEFAULT_HUE_BRIGHTNESS)
                    .coerceIn(0, 100)
                if (colorMode == COLOR_MODE_HUE) applyClockColors()
            }
            CLOCK_TEXT_OPACITY_KEY -> {
                clockOpacity = TunerService.parseInteger(newValue, DEFAULT_OPACITY)
                    .coerceIn(0, 100)
                applyClockAlpha()
            }
            CLOCK_FRAME_MARGIN_TOP_KEY -> {
                clockFrameMarginTop = TunerService.parseInteger(newValue, DEFAULT_MARGIN_TOP)
                    .coerceIn(0, 200)
                updateClockFrameMargin()
            }
            CLOCK_SIZE_KEY -> {
                clockSizeScale = TunerService.parseInteger(newValue, DEFAULT_CLOCK_SIZE)
                    .coerceIn(MIN_CLOCK_SIZE, MAX_CLOCK_SIZE)
                applyClockScale()
            }
            CLOCK_GRID_KEY -> {
                gridLooks = newValue
                val animate = isAttachedToWindow && !isDozing && !isPreview
                for (i in gridClocks.indices) {
                    gridClocks[i].setLooks(newValue, animate)
                }
            }
            CLOCK_GIVE_WAY_KEY -> {
                giveWayOn.value = TunerService.parseInteger(newValue, 0) != 0
                updateGiveWay(animate = false)
            }
            CLOCK_GIVE_WAY_SIZE_KEY -> {
                giveWaySize = TunerService.parseInteger(newValue, DEFAULT_GIVE_WAY_SIZE)
                    .coerceIn(MIN_GIVE_WAY_SIZE, MAX_GIVE_WAY_SIZE)
                placeFrame()
            }
            CLOCK_AOD_ANIM_KEY -> {
                aodAnimEnabled = TunerService.parseInteger(newValue, 1) != 0
            }
            CLOCK_ALBUM_ART_COLOR_KEY -> {
                val wasEnabled = albumArtColorEnabled
                albumArtColorEnabled = TunerService.parseInteger(newValue, 0) != 0
                when {
                    albumArtColorEnabled && !wasEnabled && !isPreview ->
                        MediaSessionManager.get().addListener(mediaDataListener)
                    !albumArtColorEnabled && wasEnabled -> {
                        runCatching { MediaSessionManager.get().removeListener(mediaDataListener) }
                        currentAlbumColor = null
                    }
                }
                applyClockColors()
            }
            CLOCK_WOBBLE_ON_CHARGE_KEY -> {
                clockWobbleOnChargeEnabled = TunerService.parseInteger(newValue, 1) != 0
                if (!clockWobbleOnChargeEnabled) cancelWobbleAnimation()
            }
            CLOCK_FRAME_MARGIN_START_KEY -> {
                clockFrameMarginStart = TunerService.parseInteger(newValue, DEFAULT_MARGIN_START)
                    .coerceIn(-200, 200)
                updateClockFrameMargin()
            }
            CLOCK_GRADIENT_ENABLED_KEY -> {
                gradientEnabled = TunerService.parseInteger(newValue, 0) != 0
                applyClockColors()
            }
            CLOCK_GRADIENT_COLOR_START_KEY -> {
                gradientColorStart = TunerService.parseInteger(newValue, DEFAULT_GRADIENT_COLOR_START)
                if (gradientEnabled) applyClockColors()
            }
            CLOCK_GRADIENT_COLOR_END_KEY -> {
                gradientColorEnd = TunerService.parseInteger(newValue, DEFAULT_GRADIENT_COLOR_END)
                if (gradientEnabled) applyClockColors()
            }
            CLOCK_GRADIENT_ANCHOR_Y_KEY -> {
                gradientAnchorY = TunerService.parseInteger(newValue, DEFAULT_GRADIENT_ANCHOR_Y)
                    .coerceIn(0, 100)
                if (gradientEnabled) applyClockColors()
            }
            CLOCK_GRADIENT_RADIUS_KEY -> {
                gradientRadius = TunerService.parseInteger(newValue, DEFAULT_GRADIENT_RADIUS)
                    .coerceIn(MIN_GRADIENT_RADIUS, MAX_GRADIENT_RADIUS)
                if (gradientEnabled) applyClockColors()
            }
            CLOCK_WEIGHT_KEY -> {
                clockWeight = TunerService.parseInteger(newValue, 0)
                    .takeIf { it > 0 }?.coerceIn(MIN_CLOCK_WEIGHT, MAX_CLOCK_WEIGHT) ?: 0
                applyClockWeight()
            }
            CLOCK_INFO_MODE_KEY -> {
                val mode = TunerService.parseInteger(newValue, ClockInfoLine.MODE_OFF)
                    .takeIf { it in ClockInfoLine.MODE_TEXT..ClockInfoLine.MODE_COUNTDOWN }
                    ?: ClockInfoLine.MODE_OFF
                val rebuild = (mode != ClockInfoLine.MODE_OFF) != hasInfoLine
                infoMode = mode
                if (!rebuild || isGridFace(faceStyle)) {
                    showInfo()
                } else {
                    updateClockView()
                    if (!hasInfoLine) {
                        currentClockView?.layoutParams = RelativeLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    }
                }
            }
            CLOCK_INFO_TEXT_KEY -> {
                infoText = newValue
                showInfo()
            }
            CLOCK_INFO_LABEL_KEY -> {
                infoLabel = newValue
                showInfo()
            }
            CLOCK_INFO_DATE_KEY -> {
                infoDate = newValue
                showInfo()
            }
        }
    }

    private fun showInfo() {
        infoLine?.show(infoMode, infoText, infoLabel, infoDate)
        showGridInfo()
    }

    private fun showGridInfo() {
        if (gridClocks.isEmpty()) return
        val line = ClockInfoLine.lineOf(resources, infoMode, infoText, infoLabel, infoDate)
        for (i in gridClocks.indices) {
            gridClocks[i].setInfo(line)
        }
    }

    private fun applyDozing(dozing: Boolean) {
        isDozing = dozing
        pulsed = false
        currentClockView?.let { setDozingOn(it, dozing) }
        for (i in glassClocks.indices) {
            glassClocks[i].setDozing(dozing)
        }
        when {
            shownFace() == faceStyle -> animateAodTransition(dozing)
            dozing -> fadeOutFace()
            else -> fadeInFace()
        }
        updateGiveWay(animate = true, AOD_SPRING)
        applyClockAlpha()
        applyClockColors()
        if (dozing) {
            startAodTick()
        } else {
            stopBurnInProtection()
            stopAodTick()
            forceTimeUpdate()
        }
    }

    fun previewDozing() {
        isDozing = true
        currentClockView?.let { setDozingOn(it, true) }
        for (i in glassClocks.indices) {
            glassClocks[i].setDozing(true)
        }
        applyClockAlpha()
        applyClockColors()
    }

    fun previewGiveWay() {
        crowded = true
        updateGiveWay(animate = false)
    }

    private fun shownFace(): Int = when {
        !isDozing || !(alwaysOn && !aodPowerSave || pulsed) || clockStyle == 0 ||
            aodStyle !in 1 until CLOCK_LAYOUTS.size -> clockStyle
        nightstandActive && nightstandFace > 0 -> clockStyle
        else -> aodStyle
    }

    private fun updateShownFace() {
        if (shownFace() != faceStyle) updateClockView()
    }

    private fun aodPowerSaveOn(): Boolean = context.getSystemService(PowerManager::class.java)
        ?.getPowerSaveState(PowerManager.ServiceType.AOD)?.batterySaverEnabled == true

    private fun readAodPowerSave() {
        val saving = aodPowerSaveOn()
        if (saving == aodPowerSave) return
        aodPowerSave = saving
        updateShownFace()
    }

    private fun fadeOutFace() {
        val view = currentClockView ?: return
        view.animate().cancel()
        faceSpring?.cancel()
        // The face is replaced when this ends, so a spring's long tail would only hold the swap back.
        val fade = view.animate().alpha(0f)
        if (aodAnimEnabled) fade.scaleX(AOD_SCALE_DOWN).scaleY(AOD_SCALE_DOWN)
        fade.setDuration(AOD_ANIM_OUT_MS)
            .setInterpolator(AccelerateInterpolator(1.5f))
            .withEndAction { if (shownFace() != faceStyle) updateClockView() else applyClockAlpha() }
            .start()
    }

    private fun fadeInFace() {
        currentClockView?.animate()?.cancel()
        faceSpring?.cancel()
        updateClockView()
        val view = currentClockView ?: return
        view.alpha = 0f
        val fade = view.animate().alpha(clockOpacity / 100f).setDuration(AOD_ANIM_IN_MS)
        if (aodAnimEnabled) {
            view.scaleX = AOD_SCALE_DOWN
            view.scaleY = AOD_SCALE_DOWN
            fade.scaleX(getScaleFactor()).scaleY(getScaleFactor())
                .setInterpolator(OvershootInterpolator(1.2f))
        }
        fade.start()
    }

    /** Faces that tick on their own slow down on the always-on display. */
    private fun setDozingOn(view: View, dozing: Boolean) {
        if (view is NothingAnalogClockView) view.setDozing(dozing)
        if (view is FlatlineClockView) view.setDozing(dozing)
        if (view is GridClockView) view.setDozing(dozing)
        if (view is LottieAnimationView) {
            if (dozing) view.pauseAnimation() else view.resumeAnimation()
        }
        if (view is TextClock && showsSeconds(view)) {
            view.visibility = if (dozing) View.INVISIBLE else View.VISIBLE
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) setDozingOn(view.getChildAt(i), dozing)
        }
    }

    private fun showsSeconds(clock: TextClock): Boolean =
        DateFormat.hasSeconds(clock.format12Hour) || DateFormat.hasSeconds(clock.format24Hour)

    private fun startAodTick() {
        if (clockStyle == 0) return
        handler.removeCallbacks(aodTickRunnable)
        val now = System.currentTimeMillis()
        val nextMinute = ((now / AOD_UPDATE_INTERVAL_MILLIS) + 1) * AOD_UPDATE_INTERVAL_MILLIS
        handler.postDelayed(aodTickRunnable, nextMinute - now)
    }

    private fun stopAodTick() {
        handler.removeCallbacks(aodTickRunnable)
    }

    fun followDozeTimeTick(tick: Flow<Long>) {
        repeatWhenAttached {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                tick.collect { shiftForBurnIn() }
            }
        }
    }

    fun followCrowding(crowding: Flow<Boolean>) {
        repeatWhenAttached {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                giveWayOn.collectLatest { on ->
                    if (!on) return@collectLatest
                    var settled = false
                    crowding.collect {
                        crowded = it
                        updateGiveWay(animate = settled)
                        settled = true
                    }
                }
            }
        }
    }

    private fun updateGiveWay(animate: Boolean, spring: ClockSpring = GIVE_WAY_SPRING) {
        val givingWay = giveWayEnabled && crowded && !isDozing
        val moving = animate && isAttachedToWindow && !isPreview
        for (i in gridClocks.indices) {
            gridClocks[i].setGivingWay(givingWay, moving)
        }
        val target = if (givingWay && !isGridFace(faceStyle)) 1f else 0f
        if (moving) {
            if (target != giveWay || giveWayAnimation.isRunning) {
                giveWayAnimation.spring
                    .setStiffness(spring.stiffness)
                    .setDampingRatio(spring.dampingRatio)
                giveWayAnimation.animateToFinalPosition(target)
            }
        } else {
            giveWayAnimation.cancel()
            if (target != giveWay) {
                giveWay = target
                placeFrame()
            }
        }
    }

    private fun shiftForBurnIn() {
        if (!isDozing || clockStyle == 0) return
        currentShiftX = random.nextInt(BURN_IN_PROTECTION_MAX_SHIFT * 2) - BURN_IN_PROTECTION_MAX_SHIFT
        currentShiftY = random.nextInt(BURN_IN_PROTECTION_MAX_SHIFT * 2) - BURN_IN_PROTECTION_MAX_SHIFT
        currentClockView?.apply {
            translationX = currentShiftX.toFloat()
            translationY = currentShiftY.toFloat()
        }
    }

    private fun stopBurnInProtection() {
        if (clockStyle == 0) return
        currentClockView?.apply {
            translationX = 0f
            translationY = 0f
        }
    }

    private fun animateAodTransition(toAod: Boolean) {
        val view = currentClockView ?: return
        view.animate().cancel()
        faceSpring?.cancel()
        if (!aodAnimEnabled) return
        if (toAod) {
            if (giveWayEnabled) {
                springFace(view, AOD_SCALE_DOWN, 0f) { applyClockAlpha() }
                return
            }
            view.animate()
                .scaleX(AOD_SCALE_DOWN)
                .scaleY(AOD_SCALE_DOWN)
                .alpha(0f)
                .setDuration(AOD_ANIM_OUT_MS)
                .setInterpolator(AccelerateInterpolator(1.5f))
                .withEndAction {
                    applyClockAlpha()
                    view.scaleX = AOD_SCALE_DOWN
                    view.scaleY = AOD_SCALE_DOWN
                }
                .start()
        } else {
            view.scaleX = AOD_SCALE_DOWN
            view.scaleY = AOD_SCALE_DOWN
            val targetScale = getScaleFactor()
            if (giveWayEnabled) {
                springFace(view, targetScale, clockOpacity / 100f)
                return
            }
            view.animate()
                .scaleX(targetScale)
                .scaleY(targetScale)
                .alpha(clockOpacity / 100f)
                .setDuration(AOD_ANIM_IN_MS)
                .setInterpolator(OvershootInterpolator(1.2f))
                .start()
        }
    }

    private fun springFace(view: View, scale: Float?, alpha: Float, then: (() -> Unit)? = null) {
        val fromScale = view.scaleX
        val fromAlpha = view.alpha
        faceSpring = SpringAnimation(FloatValueHolder(0f)).apply {
            spring = SpringForce(1f)
                .setStiffness(AOD_SPRING.stiffness)
                .setDampingRatio(AOD_SPRING.dampingRatio)
            setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE)
            addUpdateListener { _, progress, _ ->
                if (scale != null) {
                    view.scaleX = fromScale + (scale - fromScale) * progress
                    view.scaleY = view.scaleX
                }
                view.alpha = fromAlpha + (alpha - fromAlpha) * progress
            }
            addEndListener { _, canceled, _, _ ->
                if (!canceled) {
                    if (scale != null) {
                        view.scaleX = scale
                        view.scaleY = scale
                    }
                    view.alpha = alpha
                    then?.invoke()
                }
            }
            start()
        }
    }

    fun onTimeChanged() {
        val now = System.currentTimeMillis()
        if (now - lastUpdateTimeMillis >= UPDATE_INTERVAL_MILLIS) {
            forceTimeUpdate()
        }
    }

    private fun forceTimeUpdate() {
        if (currentClockView == null) return
        for (i in styledTextViews.indices) {
            val tv = styledTextViews[i]
            faceTypeface(tv)?.let { tv.typeface = it }
        }
        for (i in textClocks.indices) {
            textClocks[i].refreshTime()
        }
        for (i in glassClocks.indices) {
            glassClocks[i].refreshTime()
        }
        for (i in gridClocks.indices) {
            gridClocks[i].refreshTime()
        }
        infoLine?.refresh()
        showGridInfo()
        lastUpdateTimeMillis = System.currentTimeMillis()
    }

    private fun applyClockWeight() {
        weightedTypefaces.clear()
        for (i in styledTextViews.indices) {
            val tv = styledTextViews[i]
            tv.typeface = faceTypeface(tv)
        }
        for (i in gridClocks.indices) {
            gridClocks[i].setWeight(clockWeight)
        }
    }

    private fun faceTypeface(tv: TextView): Typeface? {
        val original = tv.getTag(R.id.original_typeface) as? Typeface
        if (clockWeight == 0) return original
        return weightedTypefaces.getOrPut(original) {
            val base = original ?: Typeface.DEFAULT
            val weight = FontVariationAxis("wght", clockWeight.toFloat())
            if (weight.openTypeTagValue in faceFontAxes(base)) {
                Typeface.createFromTypefaceWithVariation(
                    Typeface.create(base, FontStyle.FONT_WEIGHT_NORMAL, base.isItalic),
                    listOf(weight),
                )
            } else {
                Typeface.create(base, clockWeight, base.isItalic)
            }
        }
    }

    private fun faceFontAxes(typeface: Typeface): Set<Int> {
        val paint = Paint()
        paint.typeface = typeface
        val glyphs = TextRunShaper.shapeTextRun(
            WEIGHT_PROBE, 0, WEIGHT_PROBE.length, 0, WEIGHT_PROBE.length, 0f, 0f, false, paint
        )
        if (glyphs.glyphCount() == 0) return emptySet()
        val font = glyphs.getFont(0)
        return FontFileUtil.getSupportedAxes(font.buffer, font.ttcIndex)
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        // The lock screen's scrim follows the dark theme
        for (i in glassClocks.indices) {
            setGlassBackdropDim(glassClocks[i])
        }
    }

    /**
     * The glass clock draws the wallpaper seen through its digits itself, so it lays the lock
     * screen's scrim over it as the scrim lies over the real one: ScrimController keeps 20% of
     * its background color behind the lock screen (KEYGUARD_SCRIM_ALPHA).
     */
    private fun setGlassBackdropDim(glassClock: GlassClockView) {
        glassClock.setBackdropDim(
            context.getColor(R.color.shade_scrim_background_dark),
            KEYGUARD_SCRIM_ALPHA,
        )
    }

    private fun updateClockView() {
        removePendingLayoutListener()
        currentClockView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        currentClockView = null
        textClocks.clear()
        styledTextViews.clear()
        styledShapes.clear()
        faceShapes.clear()
        clockContainer?.translationY = 0f
        setFrameBottomMargin(0)
        glassClocks.clear()
        gridClocks.clear()
        infoLine = null

        faceStyle = shownFace()
        if (faceStyle in 1 until CLOCK_LAYOUTS.size) {
            val stub = clockStub
            val wrapInfo = hasInfoLine && !isGridFace(faceStyle)
            if (stub != null && !wrapInfo) {
                stub.layoutResource = CLOCK_LAYOUTS[faceStyle]
                val inflated = stub.inflate()
                currentClockView = inflated
                clockContainer = inflated.parent as? ViewGroup
                clockStub = null
            } else {
                if (stub != null) {
                    clockContainer = stub.parent as? ViewGroup
                    clockContainer?.removeView(stub)
                    clockStub = null
                }
                clockContainer?.let { container ->
                    val inflated = LayoutInflater.from(context)
                        .inflate(CLOCK_LAYOUTS[faceStyle], container, false)
                    val view = if (wrapInfo) withInfoLine(inflated) else inflated
                    currentClockView = view
                    container.addView(view)
                }
            }

            currentClockView?.let { view ->
                cacheClockViews(view)
                setUpGridClocks()
                updateGiveWay(animate = false)
                disableClippingOnParents(view)

                view.findViewById<ImageView?>(R.id.user_profile_icon)?.setImageDrawable(
                    UserProfileUtils.getUserProfileIcon(context)
                )
                view.findViewById<TextView?>(R.id.user_name)?.text =
                    UserProfileUtils.getUsername(context)
                view.findViewById<TextView?>(R.id.device_name)?.text =
                    UserProfileUtils.getDeviceName()

                updateClockAppearance()
                updateClockFrameMargin()
                attachClockSizeListener(view)
                setDozingOn(view, isDozing)
            }
        }

        forceTimeUpdate()
        visibility = if (clockStyle != 0) View.VISIBLE else View.GONE
        if (isDozing && clockStyle != 0) startAodTick()
    }

    private fun setUpGridClocks() {
        val clock = GRID_FACES[faceStyle] ?: return
        for (i in gridClocks.indices) {
            val grid = gridClocks[i]
            grid.setClock(clock, gridLooks)
            grid.setWeight(clockWeight)
        }
        showGridInfo()
    }

    private fun withInfoLine(face: View): View {
        if (face.id == View.NO_ID) face.id = View.generateViewId()
        (face as? ViewGroup)?.apply {
            clipChildren = false
            clipToPadding = false
        }
        val line = ClockInfoLine(context)
        line.show(infoMode, infoText, infoLabel, infoDate)
        line.follow(face)
        infoLine = line
        return RelativeLayout(context).apply {
            layoutParams = RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(face, RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(line, RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { addRule(RelativeLayout.BELOW, face.id) })
        }
    }

    private fun cacheClockViews(root: View) {
        when (root) {
            is TextClock -> {
                root.setTag(R.id.original_typeface, root.typeface)
                root.setTag(R.id.original_text_color, root.currentTextColor)
                root.setTag(R.id.original_alpha, root.alpha)
                textClocks.add(root)
                styledTextViews.add(root)
            }
            is TextView -> {
                root.setTag(R.id.original_typeface, root.typeface)
                root.setTag(R.id.original_text_color, root.currentTextColor)
                root.setTag(R.id.original_alpha, root.alpha)
                styledTextViews.add(root)
            }
            is GlassClockView -> {
                setGlassBackdropDim(root)
                root.setDozing(isDozing)
                glassClocks.add(root)
            }
            is GridClockView -> gridClocks.add(root)
        }
        val fill = when (val background = root.background) {
            is ColorDrawable -> background.color.takeIf { Color.alpha(it) > 0 }
            is GradientDrawable -> background.color?.defaultColor ?: Color.TRANSPARENT
            else -> null
        }
        when {
            fill == null -> {}
            Color.alpha(fill) > 0 && (fill and 0x00FFFFFF) == 0x00FFFFFF -> styledShapes.add(root)
            else -> faceShapes.add(root to root.backgroundTintList)
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                cacheClockViews(root.getChildAt(i))
            }
        }
    }

    private fun updateClockFrameMargin() {
        val clockFrame = findViewById<View?>(R.id.clock_frame) ?: return
        val params = clockFrame.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val density = resources.displayMetrics.density
        params.topMargin = (clockFrameMarginTop * density).toInt()
        if (!isNoHorizontalMarginClock(faceStyle)) {
            params.marginStart = (clockFrameMarginStart * density).toInt()
        } else {
            params.marginStart = 0
        }
        clockFrame.layoutParams = params
    }

    private fun updateClockAppearance() {
        if (currentClockView == null) return
        applyClockAlpha()
        applyClockColors()
        applyClockScaleAfterLayout(currentClockView!!)
    }

    private fun applyClockAlpha() {
        val view = currentClockView ?: return
        val effective = if (isDozing && clockOpacity > AOD_OPACITY_CAP) AOD_OPACITY_CAP else clockOpacity
        view.alpha = effective / 100f
    }

    private fun resolveClockColor(): Int {
        if (albumArtColorEnabled) {
            currentAlbumColor?.let {
                return boostSaturation(it)
            }
        }
        return when (colorMode) {
            COLOR_MODE_ACCENT -> context.getColor(
                resources.getIdentifier("system_accent1_100", "color", "android")
            )
            COLOR_MODE_CUSTOM -> customColor
            COLOR_MODE_HUE -> hueColor()
            else -> context.getColor(android.R.color.white)
        }
    }

    private fun hueColor(): Int {
        val brightness = hueBrightness / 100f
        return ColorUtils.HSLToColor(
            floatArrayOf(clockHue.toFloat(), 0.7f + 0.3f * brightness, brightness)
        )
    }

    private fun boostSaturation(color: Int, amount: Float = 0.20f): Int {
        val hsv = FloatArray(3)
        colorToHSV(color, hsv)
        hsv[1] = (hsv[1] + amount).coerceAtMost(1.0f)
        return HSVToColor(hsv)
    }

    private fun getOffsetWithinAncestor(view: View, ancestor: View): Pair<Int, Int> {
        var offsetX = 0
        var offsetY = 0
        var current: View = view
        while (current !== ancestor) {
            offsetX += current.left
            offsetY += current.top
            val parent = current.parent as? View ?: break
            current = parent
        }
        return offsetX to offsetY
    }

    private fun buildGradientShader(
        width: Int,
        height: Int,
        offsetX: Int = 0,
        offsetY: Int = 0,
    ): Shader {
        val rad = Math.toRadians(gradientAngleDeg.toDouble())
        val dx = cos(rad).toFloat()
        val dy = sin(rad).toFloat()
        val cx = width / 2f
        val cy = height * (gradientAnchorY / 100f)
        val halfW = width / 2f
        val halfH = height / 2f
        val baseLen = abs(dx * halfW) + abs(dy * halfH)
        val len = baseLen * (gradientRadius / 100f)
        val x0 = cx - dx * len - offsetX
        val y0 = cy - dy * len - offsetY
        val x1 = cx + dx * len - offsetX
        val y1 = cy + dy * len - offsetY
        return LinearGradient(
            x0, y0, x1, y1,
            gradientColorStart, gradientColorEnd,
            Shader.TileMode.CLAMP,
        )
    }

    private fun applyGradientToView(view: TextView) {
        val container = currentClockView ?: return
        if (view.width <= 0 || view.height <= 0) return
        if (container.width <= 0 || container.height <= 0) return
        val (offsetX, offsetY) = getOffsetWithinAncestor(view, container)
        view.paint.shader = buildGradientShader(container.width, container.height, offsetX, offsetY)
        view.invalidate()
    }

    private fun clearGradientFromView(view: TextView) {
        if (view.paint.shader != null) {
            view.paint.shader = null
            view.invalidate()
        }
    }

    private fun attachClockSizeListener(view: View) {
        clockSizeListener?.let { currentClockView?.removeOnLayoutChangeListener(it) }
        val listener = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, oR, ob ->
            if (r - l != oR - ol || b - t != ob - ot) {
                // Gradients span the face and rules are told apart by size.
                applyClockColors()
                // The face grows when weather turns up; the frame follows its real height.
                v.post { applyClockScale() }
            }
        }
        clockSizeListener = listener
        view.addOnLayoutChangeListener(listener)
    }

    private fun applyClockColors() {
        if (isNoColorClock(faceStyle)) return
        applyGridColors()
        if (textClocks.isEmpty()) return
        val whiteColor = context.getColor(android.R.color.white)
        val useGradient = gradientEnabled && !isDozing
        for (i in textClocks.indices) {
            val tc = textClocks[i]
            faceTypeface(tc)?.let { tc.typeface = it }
            val originalColor = tc.getTag(R.id.original_text_color) as? Int ?: tc.currentTextColor
            val isWhiteOriginal = (originalColor and 0x00FFFFFF) == (whiteColor and 0x00FFFFFF)
            when {
                isDozing -> {
                    clearGradientFromView(tc)
                    tc.setTextColor(whiteColor)
                }
                !isWhiteOriginal -> {
                    clearGradientFromView(tc)
                    tc.setTextColor(originalColor)
                }
                useGradient -> {
                    tc.setTextColor(Color.WHITE)
                    applyGradientToView(tc)
                }
                else -> {
                    clearGradientFromView(tc)
                    tc.setTextColor(resolveClockColor())
                }
            }
        }

        for (i in styledTextViews.indices) {
            val tv = styledTextViews[i]
            if (tv is TextClock) continue
            val originalColor = tv.getTag(R.id.original_text_color) as? Int ?: tv.currentTextColor
            val isWhiteOriginal = (originalColor and 0x00FFFFFF) == (whiteColor and 0x00FFFFFF)
            when {
                isDozing -> {
                    clearGradientFromView(tv)
                    tv.setTextColor(whiteColor)
                }
                !isWhiteOriginal -> {
                    clearGradientFromView(tv)
                    tv.setTextColor(originalColor)
                }
                useGradient -> {
                    tv.setTextColor(Color.WHITE)
                    applyGradientToView(tv)
                }
                else -> {
                    clearGradientFromView(tv)
                    tv.setTextColor(resolveClockColor())
                }
            }
        }

        // White boxes and rules follow the clock color like white text; left white they turn grey
        // at any opacity below 100%. Dozing text is all white, so every box clears out of its way
        // and rules stay white with it. Tinting keeps each shape's corners.
        val shapeColor = if (useGradient) gradientColorStart else resolveClockColor()
        val thin = (RULE_MAX_DP * resources.displayMetrics.density).toInt()
        fun isRule(shape: View) = shape.height in 1..thin || shape.width in 1..thin
        for (shape in styledShapes) {
            shape.backgroundTintList = ColorStateList.valueOf(
                when {
                    !isDozing -> shapeColor
                    isRule(shape) -> whiteColor
                    else -> Color.TRANSPARENT
                }
            )
        }
        for ((shape, tint) in faceShapes) {
            shape.backgroundTintList = when {
                !isDozing -> tint
                isRule(shape) -> ColorStateList.valueOf(whiteColor)
                else -> ColorStateList.valueOf(Color.TRANSPARENT)
            }
        }
        currentClockView?.let { setFlatlineColor(it, if (isDozing) whiteColor else shapeColor) }
    }

    private fun applyGridColors() {
        for (i in gridClocks.indices) {
            val grid = gridClocks[i]
            val gradient = gradientEnabled && !isDozing && grid.width > 0 && grid.height > 0
            grid.setColors(
                if (isDozing) context.getColor(android.R.color.white) else resolveClockColor(),
                if (gradient) buildGradientShader(grid.width, grid.height) else null,
            )
        }
    }

    private fun setFlatlineColor(view: View, color: Int) {
        if (view is FlatlineClockView) view.setColor(color)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) setFlatlineColor(view.getChildAt(i), color)
        }
    }

    private fun getScaleFactor(): Float = when {
        isGridFace(faceStyle) -> 1f
        else -> clockSizeScale.coerceIn(MIN_CLOCK_SIZE, MAX_CLOCK_SIZE) / 100f
    }

    private fun applyClockScale() {
        val view = currentClockView ?: return
        val scale = getScaleFactor()
        view.scaleX = scale
        view.scaleY = scale
        view.pivotX = view.width / 2f
        view.pivotY = view.height / 2f
        disableClippingOnParents(view)
        // The face keeps its natural height. Squeezed into a scaled frame it overflowed, and a
        // translucent face draws through a layer clipped to its bounds, which cut off its ends.
        // Instead the frame moves up by what the scale frees above the face and gives back what
        // it frees below; burn-in and the wobble own the face's own translation.
        placeFrame()
    }

    private fun placeFrame() {
        val view = currentClockView ?: return
        val frame = clockContainer ?: return
        val giveWayScale = 1f + (giveWaySize / 100f - 1f) * giveWay
        frame.scaleX = giveWayScale
        frame.scaleY = giveWayScale
        frame.pivotX = view.left + view.width / 2f
        frame.pivotY = view.top + view.height / 2f
        val freed = (1f - getScaleFactor() * giveWayScale) * view.height
        frame.translationY = -freed / 2f
        setFrameBottomMargin(-freed.toInt())
    }

    private fun setFrameBottomMargin(margin: Int) {
        val frame = clockContainer ?: return
        val params = frame.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        if (params.bottomMargin != margin) {
            params.bottomMargin = margin
            frame.layoutParams = params
        }
    }

    private fun applyClockScaleAfterLayout(view: View) {
        if (view.width > 0) {
            applyClockScale()
            return
        }
        removePendingLayoutListener()
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, l: Int, t: Int, r: Int, b: Int,
                ol: Int, ot: Int, oR: Int, ob: Int,
            ) {
                v.removeOnLayoutChangeListener(this)
                if (pendingLayoutListener === this) pendingLayoutListener = null
                applyClockScale()
                if (gradientEnabled) applyClockColors()
            }
        }
        pendingLayoutListener = listener
        view.addOnLayoutChangeListener(listener)
    }

    private fun removePendingLayoutListener() {
        pendingLayoutListener?.let { currentClockView?.removeOnLayoutChangeListener(it) }
        pendingLayoutListener = null
    }

    private fun disableClippingOnParents(view: View) {
        clipChildren = false
        clipToPadding = false
        var current: View? = view
        while (current != null && current !== this) {
            (current as? ViewGroup)?.let {
                it.clipChildren = false
                it.clipToPadding = false
            }
            val parent = current.parent
            if (parent !is View) break
            current = parent
        }
    }

    private fun isNoColorClock(style: Int): Boolean = NO_COLOR_CLOCKS.contains(style)
    private fun isNoHorizontalMarginClock(style: Int): Boolean =
        NO_HORIZONTAL_MARGIN_CLOCKS.contains(style) || isGridFace(style)
    private fun isGridFace(style: Int): Boolean = GRID_FACES.containsKey(style)

    private fun startWobbleAnimation() {
        val view = currentClockView ?: return
        cancelWobbleAnimation()

        val base = getScaleFactor()
        view.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val density = resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        val riseAmp = WOBBLE_RISE_DP * density * base
        val ty0 = Keyframe.ofFloat(0.00f,  0f)
        val ty1 = Keyframe.ofFloat(0.18f, -riseAmp)
        val ty2 = Keyframe.ofFloat(0.36f, -riseAmp * 0.44f)
        val ty3 = Keyframe.ofFloat(0.52f, -riseAmp * 0.21f)
        val ty4 = Keyframe.ofFloat(0.66f, -riseAmp * 0.09f)
        val ty5 = Keyframe.ofFloat(0.78f, -riseAmp * 0.04f)
        val ty6 = Keyframe.ofFloat(1.00f,  0f)   
        val pvhY = PropertyValuesHolder.ofKeyframe("translationY", ty0, ty1, ty2, ty3, ty4, ty5, ty6)

        val sx0 = Keyframe.ofFloat(0.00f, base * 1.000f)
        val sx1 = Keyframe.ofFloat(0.18f, base * 0.940f)
        val sx2 = Keyframe.ofFloat(0.36f, base * 1.018f)
        val sx3 = Keyframe.ofFloat(0.52f, base * 0.968f)
        val sx4 = Keyframe.ofFloat(0.66f, base * 1.008f)
        val sx5 = Keyframe.ofFloat(1.00f, base * 1.000f)
        val pvhSX = PropertyValuesHolder.ofKeyframe("scaleX", sx0, sx1, sx2, sx3, sx4, sx5)

        val sy0 = Keyframe.ofFloat(0.00f, base * 1.000f)
        val sy1 = Keyframe.ofFloat(0.18f, base * 1.038f)
        val sy2 = Keyframe.ofFloat(0.36f, base * 0.984f)
        val sy3 = Keyframe.ofFloat(0.52f, base * 1.018f)
        val sy4 = Keyframe.ofFloat(0.66f, base * 0.994f)
        val sy5 = Keyframe.ofFloat(1.00f, base * 1.000f)
        val pvhSY = PropertyValuesHolder.ofKeyframe("scaleY", sy0, sy1, sy2, sy3, sy4, sy5)

        wobbleAnimator = ObjectAnimator.ofPropertyValuesHolder(view, pvhY, pvhSX, pvhSY).apply {
            duration = WOBBLE_DURATION_MS
            interpolator = null
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    view.translationY = 0f
                    view.scaleX = getScaleFactor()
                    view.scaleY = getScaleFactor()
                    view.setLayerType(View.LAYER_TYPE_NONE, null)
                    clearWobbleGlow()
                    wobbleAnimator = null
                }
                override fun onAnimationCancel(animation: Animator) {
                    view.translationY = 0f
                    view.scaleX = getScaleFactor()
                    view.scaleY = getScaleFactor()
                    view.setLayerType(View.LAYER_TYPE_NONE, null)
                    clearWobbleGlow()
                    wobbleAnimator = null
                }
            })
            start()
        }

        val baseGlowColor = resolveClockColor()
        val baseHsv = FloatArray(3)
        Color.colorToHSV(baseGlowColor, baseHsv)
        val warmS = 1.0f
        val warmV = 1.0f

        val userAlphaNorm = (clockOpacity.coerceIn(0, 100) / 100f)

        wobbleGlowAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = WOBBLE_DURATION_MS
            interpolator = null
            addUpdateListener { anim ->
                val animFrac = anim.animatedFraction
                val currentTY = view.translationY
                val fraction = (-currentTY / riseAmp).coerceIn(0f, 1f)
                val flashAlpha: Float = when {
                    animFrac < 0.06f -> userAlphaNorm + (1f - userAlphaNorm) * (animFrac / 0.06f)
                    animFrac < 0.12f -> 1f - (1f - userAlphaNorm) * ((animFrac - 0.06f) / 0.06f)
                    else -> userAlphaNorm
                }

                val lerpedHsv = floatArrayOf(
                    baseHsv[0],
                    baseHsv[1] + (warmS - baseHsv[1]) * fraction,
                    baseHsv[2] + (warmV - baseHsv[2]) * fraction,
                )

                val shiftedBaseColor = Color.HSVToColor(lerpedHsv)
                val radius = WOBBLE_GLOW_MAX_RADIUS * fraction
                val dy = WOBBLE_GLOW_MAX_DY * (1f - fraction)
                val alpha = (WOBBLE_GLOW_MAX_ALPHA * fraction).toInt().coerceIn(0, 255)
                val currentGlowColor = Color.argb(
                    alpha,
                    Color.red(shiftedBaseColor),
                    Color.green(shiftedBaseColor),
                    Color.blue(shiftedBaseColor),
                )

                for (i in textClocks.indices) {
                    val tc = textClocks[i]
                    val origAlpha = tc.getTag(R.id.original_alpha) as? Float ?: 1f
                    tc.alpha = flashAlpha * origAlpha
                    tc.setShadowLayer(radius, 0f, dy, currentGlowColor)
                }
                for (i in styledTextViews.indices) {
                    val tv = styledTextViews[i]
                    if (tv !is android.widget.TextClock) {
                        val origAlpha = tv.getTag(R.id.original_alpha) as? Float ?: 1f
                        tv.alpha = flashAlpha * origAlpha
                        tv.setShadowLayer(radius, 0f, dy, currentGlowColor)
                    }
                }
            }
            start()
        }
    }

    private fun cancelWobbleAnimation() {
        wobbleAnimator?.cancel()
        wobbleAnimator = null
        wobbleGlowAnimator?.cancel()
        wobbleGlowAnimator = null
        clearWobbleGlow()
    }

    private fun clearWobbleGlow() {
        for (i in textClocks.indices) {
            val tc = textClocks[i]
            val origAlpha = tc.getTag(R.id.original_alpha) as? Float ?: 1f
            tc.alpha = (clockOpacity / 100f) * origAlpha
            tc.setShadowLayer(0f, 0f, 0f, 0)
        }
        for (i in styledTextViews.indices) {
            val tv = styledTextViews[i]
            if (tv !is android.widget.TextClock) {
                val origAlpha = tv.getTag(R.id.original_alpha) as? Float ?: 1f
                tv.alpha = (clockOpacity / 100f) * origAlpha
                tv.setShadowLayer(0f, 0f, 0f, 0)
            }
        }
    }

    companion object {
        private val CLOCK_LAYOUTS = intArrayOf(
            0,
            R.layout.keyguard_clock_oos,            // 1
            R.layout.keyguard_clock_oos2,           // 2
            R.layout.keyguard_clock_center,         // 3
            R.layout.keyguard_clock_simple,         // 4
            R.layout.keyguard_clock_miui,           // 5
            R.layout.keyguard_clock_ide,            // 6
            R.layout.keyguard_clock_moto,           // 7
            R.layout.keyguard_clock_stylish,        // 8
            R.layout.keyguard_clock_stylish2,       // 9
            R.layout.keyguard_clock_stylish3,       // 10
            R.layout.keyguard_clock_stylish4,       // 11
            R.layout.keyguard_clock_stylish5,       // 12
            R.layout.keyguard_clock_stylish6,       // 13
            R.layout.keyguard_clock_stylish7,       // 14
            R.layout.keyguard_clock_stylish8,       // 15
            R.layout.keyguard_clock_stylish9,       // 16
            R.layout.keyguard_clock_stylish10,      // 17
            R.layout.keyguard_clock_word,           // 18
            R.layout.keyguard_clock_life,           // 19
            R.layout.keyguard_clock_a9,             // 20
            R.layout.keyguard_clock_nos1,           // 21
            R.layout.keyguard_clock_nos2,           // 22
            R.layout.keyguard_clock_num,            // 23
            R.layout.keyguard_clock_accent,         // 24
            R.layout.keyguard_clock_analog,         // 25
            R.layout.keyguard_clock_block,          // 26
            R.layout.keyguard_clock_bubble,         // 27
            R.layout.keyguard_clock_label,          // 28
            R.layout.keyguard_clock_ios,            // 29
            R.layout.keyguard_clock_taden,          // 30
            R.layout.keyguard_clock_mont,           // 31
            R.layout.keyguard_clock_encode,         // 32
            R.layout.keyguard_clock_nos3,           // 33
            R.layout.keyguard_anci_clock_outline,   // 34
            R.layout.keyguard_anci_clock_ovalium,   // 35
            R.layout.keyguard_anci_clock_rectangle, // 36
            R.layout.keyguard_anci_clock_wallet,    // 37
            R.layout.keyguard_anci_clockdate_clavicula, // 38
            R.layout.keyguard_anci_clockdate_kln,   // 39
            R.layout.keyguard_anci_clockdate_miring, // 40
            R.layout.keyguard_anci_clockdate_scapula, // 41
            R.layout.keyguard_anci_clockdate_sternum, // 42
            R.layout.keyguard_sparkCircle,          // 43
            R.layout.keyguard_sparkList,            // 44
            R.layout.keyguard_clock_miui2,          // 45
            R.layout.keyguard_clock_ios2,           // 46
            R.layout.keyguard_clock_ios3,           // 47
            R.layout.keyguard_clock_ios4,           // 48
            R.layout.keyguard_clock_ios5,           // 49
            R.layout.keyguard_clock_ios6,           // 50
            R.layout.keyguard_clock_ios7,           // 51
            R.layout.keyguard_clock_ios8,           // 52
            R.layout.keyguard_clock_ios9,           // 53
            R.layout.keyguard_clock_ios10,          // 54
            R.layout.keyguard_clock_ios11,          // 55
            R.layout.keyguard_clock_ios12,          // 56
            R.layout.keyguard_clock_ios13,          // 57
            R.layout.keyguard_clock_ios14,          // 58
            R.layout.keyguard_clock_ios15,          // 59
            R.layout.keyguard_clock_ios16,          // 60
            R.layout.keyguard_clock_ios17,          // 61
            R.layout.keyguard_clock_ios18,          // 62
            R.layout.keyguard_clock_ios19,          // 63
            R.layout.keyguard_clock_big1,           // 64
            R.layout.keyguard_clock_big2,           // 65
            R.layout.keyguard_clock_big3,           // 66
            R.layout.keyguard_clock_big4,           // 67
            R.layout.keyguard_clock_sweet,          // 68
            R.layout.keyguard_clock_pixel,          // 69
            R.layout.keyguard_clock_samurai,        // 70
            R.layout.keyguard_clock_gateway,        // 71
            R.layout.keyguard_clock_tall,           // 72
            R.layout.keyguard_clock_gobold,         // 73
            R.layout.keyguard_clock_gobold2,        // 74
            R.layout.keyguard_clock_delirium,       // 75
            R.layout.keyguard_clock_deliriumdual,   // 76
            R.layout.keyguard_clock_skewrom,        // 77
            R.layout.keyguard_clock_skewrom2,       // 78
            R.layout.keyguard_clock_taller,         // 79
            R.layout.keyguard_clock_taller2,        // 80
            R.layout.keyguard_clock_taller3,        // 81
            R.layout.keyguard_clock_modak,          // 82
            R.layout.keyguard_clock_galada,         // 83
            R.layout.keyguard_clock_cos1,           // 84
            R.layout.keyguard_clock_cos2,           // 85
            R.layout.keyguard_clock_neu,            // 86
            R.layout.keyguard_clock_neu2,           // 87
            R.layout.keyguard_clock_neu3,           // 88
            R.layout.keyguard_clock_badeen,         // 89
            R.layout.keyguard_clock_space_age,      // 90
            R.layout.keyguard_clock_polyline,       // 91
            R.layout.keyguard_clock_oppo,           // 92
            R.layout.keyguard_clock_flatline,       // 93
            R.layout.keyguard_clock_flatline_card,  // 94
            R.layout.keyguard_clock_flatline_signature, // 95
            R.layout.keyguard_clock_glass,          // 96, Catalyxx's Glass clock
            R.layout.keyguard_clock_grid,           // 97, Gala
            R.layout.keyguard_clock_grid,           // 98, Column
            R.layout.keyguard_clock_grid,           // 99, Marquee
            R.layout.keyguard_clock_grid,           // 100, Ledger
            R.layout.keyguard_clock_grid,           // 101, Stack
            R.layout.keyguard_clock_grid,           // 102, Ticker
            R.layout.keyguard_clock_grid,           // 103, Card
            R.layout.keyguard_clock_grid,           // 104, Tower
            R.layout.keyguard_clock_grid,           // 105, Pillar
            R.layout.keyguard_clock_grid,           // 106, Stagger
            R.layout.keyguard_clock_grid,           // 107, Block
        )

        private val GRID_FACES = mapOf(
            97 to GridClock.GALA,
            98 to GridClock.COLUMN,
            99 to GridClock.MARQUEE,
            100 to GridClock.LEDGER,
            101 to GridClock.STACK,
            102 to GridClock.TICKER,
            103 to GridClock.CARD,
            104 to GridClock.TOWER,
            105 to GridClock.PILLAR,
            106 to GridClock.STAGGER,
            107 to GridClock.BLOCK,
        )

        private val NO_COLOR_CLOCKS = hashSetOf(1, 2, 25, 26)
        private val NO_HORIZONTAL_MARGIN_CLOCKS = hashSetOf(45, 73, 74)

        @JvmField val CLOCK_STYLE_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_STYLE
        @JvmField val CLOCK_AOD_STYLE_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_AOD_STYLE
        @JvmField val CLOCK_COLOR_MODE_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_COLOR_MODE
        @JvmField val CLOCK_CUSTOM_COLOR_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_CUSTOM_COLOR
        @JvmField val CLOCK_HUE_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_HUE
        @JvmField val CLOCK_HUE_BRIGHTNESS_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_HUE_BRIGHTNESS
        @JvmField val CLOCK_TEXT_OPACITY_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_OPACITY
        @JvmField val CLOCK_FRAME_MARGIN_TOP_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_MARGIN_TOP
        @JvmField val CLOCK_SIZE_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_SIZE
        @JvmField val CLOCK_GRID_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_GRID
        @JvmField val CLOCK_GIVE_WAY_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_GIVE_WAY
        @JvmField val CLOCK_GIVE_WAY_SIZE_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_GIVE_WAY_SIZE
        @JvmField val CLOCK_AOD_ANIM_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_AOD_ANIM
        @JvmField val CLOCK_ALBUM_ART_COLOR_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_ALBUM_ART_COLOR
        @JvmField val CLOCK_WOBBLE_ON_CHARGE_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_WOBBLE_ON_CHARGE
        @JvmField val CLOCK_FRAME_MARGIN_START_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_MARGIN_START
        @JvmField val CLOCK_GRADIENT_ENABLED_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_GRADIENT_ENABLED
        @JvmField val CLOCK_GRADIENT_COLOR_START_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_GRADIENT_COLOR_START
        @JvmField val CLOCK_GRADIENT_COLOR_END_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_GRADIENT_COLOR_END
        @JvmField val CLOCK_GRADIENT_ANCHOR_Y_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_GRADIENT_ANCHOR_Y
        @JvmField val CLOCK_GRADIENT_RADIUS_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_GRADIENT_RADIUS
        @JvmField val CLOCK_WEIGHT_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_WEIGHT
        @JvmField val CLOCK_INFO_MODE_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_INFO_MODE
        @JvmField val CLOCK_INFO_TEXT_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_INFO_TEXT
        @JvmField val CLOCK_INFO_LABEL_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_INFO_LABEL
        @JvmField val CLOCK_INFO_DATE_KEY: String = Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_INFO_DATE

        /** Every setting the clock follows, the face last so a preview applies it with its look. */
        @JvmField val TUNABLE_KEYS = arrayOf(
            CLOCK_COLOR_MODE_KEY,
            CLOCK_CUSTOM_COLOR_KEY,
            CLOCK_HUE_KEY,
            CLOCK_HUE_BRIGHTNESS_KEY,
            CLOCK_TEXT_OPACITY_KEY,
            CLOCK_FRAME_MARGIN_TOP_KEY,
            CLOCK_SIZE_KEY,
            CLOCK_GRID_KEY,
            CLOCK_GIVE_WAY_KEY,
            CLOCK_GIVE_WAY_SIZE_KEY,
            CLOCK_AOD_ANIM_KEY,
            CLOCK_ALBUM_ART_COLOR_KEY,
            CLOCK_WOBBLE_ON_CHARGE_KEY,
            CLOCK_FRAME_MARGIN_START_KEY,
            CLOCK_GRADIENT_ENABLED_KEY,
            CLOCK_GRADIENT_COLOR_START_KEY,
            CLOCK_GRADIENT_COLOR_END_KEY,
            CLOCK_GRADIENT_ANCHOR_Y_KEY,
            CLOCK_GRADIENT_RADIUS_KEY,
            CLOCK_WEIGHT_KEY,
            CLOCK_INFO_MODE_KEY,
            CLOCK_INFO_TEXT_KEY,
            CLOCK_INFO_LABEL_KEY,
            CLOCK_INFO_DATE_KEY,
            CLOCK_STYLE_KEY,
        )

        const val COLOR_MODE_DEFAULT = "default"
        const val COLOR_MODE_ACCENT = "accent"
        const val COLOR_MODE_CUSTOM = "custom"
        const val COLOR_MODE_HUE = "hue"

        private const val DOZE_PULSE_ACTION = "com.android.systemui.doze.pulse"
        private const val ALWAYS_ON_KEY = Settings.Secure.DOZE_ALWAYS_ON
        private const val NIGHTSTAND_ACTIVE_KEY = "system:" + NightstandController.KEY_ACTIVE
        private const val NIGHTSTAND_FACE_KEY = "system:" + NightstandController.KEY_FACE

        private const val DEFAULT_STYLE = 0
        private const val DEFAULT_OPACITY = 100
        private const val DEFAULT_MARGIN_TOP = 15
        private const val DEFAULT_CUSTOM_COLOR = Color.WHITE
        private const val DEFAULT_HUE = 210
        private const val DEFAULT_HUE_BRIGHTNESS = 50
        private const val AOD_OPACITY_CAP = 70
        // A white shape this thin, in dp, is a rule rather than a box.
        private const val RULE_MAX_DP = 4
        private const val DEFAULT_CLOCK_SIZE = 100
        private const val MIN_CLOCK_SIZE = 50
        private const val MAX_CLOCK_SIZE = 150
        private const val DEFAULT_GIVE_WAY_SIZE = 75
        private const val MIN_GIVE_WAY_SIZE = 50
        private const val MAX_GIVE_WAY_SIZE = 100
        private const val DEFAULT_MARGIN_START = 0
        private const val MIN_CLOCK_WEIGHT = 100
        private const val MAX_CLOCK_WEIGHT = 900
        private const val WEIGHT_PROBE = "0"

        private val DEFAULT_GRADIENT_COLOR_START = 0xFF00E5FF.toInt()
        private val DEFAULT_GRADIENT_COLOR_END = 0xFFFF2DAA.toInt()
        private const val DEFAULT_GRADIENT_ANCHOR_Y = 50
        private const val DEFAULT_GRADIENT_RADIUS = 100
        private const val MIN_GRADIENT_RADIUS = 25
        private const val MAX_GRADIENT_RADIUS = 200

        // ScrimController.KEYGUARD_SCRIM_ALPHA, for the Glass clock
        private const val KEYGUARD_SCRIM_ALPHA = 0.2f

        private const val AOD_UPDATE_INTERVAL_MILLIS = 60_000L
        private const val UPDATE_INTERVAL_MILLIS = 15_000L

        private const val BURN_IN_PROTECTION_MAX_SHIFT = 4

        private const val AOD_SCALE_DOWN = 0.85f
        private const val AOD_ANIM_OUT_MS = 300L
        private const val AOD_ANIM_IN_MS = 400L
        private val AOD_SPRING = ClockSpring.of(0.7f, 0f)

        private val GIVE_WAY_SPRING = ClockSpring.of(0.5f, 0f)
        private val GIVE_WAY = object : FloatPropertyCompat<ClockStyle>("giveWay") {
            override fun getValue(clock: ClockStyle) = clock.giveWay

            override fun setValue(clock: ClockStyle, value: Float) {
                clock.giveWay = value
                clock.placeFrame()
            }
        }

        private const val WOBBLE_RISE_DP = 26f
        private const val WOBBLE_DURATION_MS = 1150L
        private const val WOBBLE_GLOW_MAX_RADIUS = 28f
        private const val WOBBLE_GLOW_MAX_DY = 6f
        private const val WOBBLE_GLOW_MAX_ALPHA = 160
    }
}
