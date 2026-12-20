/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import com.android.internal.policy.SystemBarUtils
import java.lang.ref.WeakReference
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Remixer's stage for RR Island: a mock status bar with a stand-in camera, and the island looping
 * through sample activities with the real renderer and springs, or the card one opens into. It
 * only runs while shown.
 */
class IslandPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    fun interface OnSampleChangeListener {
        fun onSampleChanged(sample: Int)
    }

    interface OnCardChangeListener {
        /** A card is [open], or the stage has none; with one it needs [height] px. */
        fun onCardChanged(open: Boolean, height: Int)

        /** Another song is on, or this one stopped or went on. */
        fun onSongChanged()
    }

    private val scene = IslandScene(context) { postInvalidateOnAnimation() }
    private val renderer = scene.renderer
    private val density = resources.displayMetrics.density

    private var fixed = SAMPLE_LOOP
    private var showing = SAMPLE_MUSIC
    private var sampleStart = 0L
    private var duo = true
    private var photoFirst = true
    private var statusBar = true
    private var sweepGlow = true
    private var keepExpanded = false
    private var pressStretch = true
    private var running = false
    private var listener: OnSampleChangeListener? = null
    private val next = Runnable { advance() }
    private val barFrame = Runnable { invalidate() }
    private var clockText = ""
    private var clockMinute = -1L

    /** The music on the stage, for tiles to play along to. */
    val beat = SampleBeat()
    private val songs = SampleSongs(beat)
    private var card: SampleCard? = null
    private var cardListener: OnCardChangeListener? = null
    private var cardHeight = 0
    private var shownSong = songs.song
    private var songPlays = true
    private var onPill = false

    private val photo = makePhoto()
    private val messages: Drawable = BitmapDrawable(resources, makeAppIcon())
    private val crest1: Drawable = BitmapDrawable(resources, makeCrest(home = true))
    private val crest2: Drawable = BitmapDrawable(resources, makeCrest(home = false))

    private val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = BAR_TEXT
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        fontFeatureSettings = "tnum"
    }
    private val battery = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val hole = RectF()
    private val span = RectF()
    private var mode = IslandScene.MODE_CENTER
    private var face: IslandFace? = null
    private var held: IslandFace? = null
    private var clockLeft = 0f
    private var clockRight = 0f
    private var batteryLeft = 0f
    private var barCy = 0f
    private var offset = 0
    private val contentTop by lazy { IslandLens.contentTop(context) }
    private var camera = false
    private var batteryMode = IslandRenderer.BATTERY_OFF
    private var batteryLevel = 75
    private var batteryPlugged = false

    init {
        scene.drawLens = true
        renderer.refreshTheme(context)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        renderer.refreshTheme(context)
        card?.content?.refreshTheme()
        invalidate()
    }

    /** IslandRenderer.LOOK_HALO, LOOK_GLASS, LOOK_NEON or LOOK_GHOST. */
    fun setLook(look: Int) {
        renderer.look = look
        invalidate()
    }

    /** IslandRenderer.RIM_ACTIVITY, RIM_ACCENT, RIM_GREY, RIM_OFF or RIM_PRISM. */
    fun setRim(rim: Int) {
        renderer.rimMode = rim
        invalidate()
    }

    fun setAccent(color: Int) {
        renderer.accent = color
        invalidate()
    }

    fun setDuo(duo: Boolean) {
        if (this.duo == duo) return
        this.duo = duo
        restartSample()
    }

    fun setStackSwipe(enabled: Boolean) {
        if (scene.stackSwipe == enabled) return
        scene.stackSwipe = enabled
        invalidate()
    }

    fun setKeepExpanded(enabled: Boolean) {
        keepExpanded = enabled
    }

    fun setPressStretch(enabled: Boolean) {
        if (pressStretch == enabled) return
        pressStretch = enabled
        if (!enabled) scene.setPressed(false, now = SystemClock.uptimeMillis())
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!running) return super.onTouchEvent(event)
        val now = SystemClock.uptimeMillis()
        if (card?.touch(event, now) == true) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = scene.hit(event.x, event.y)
                onPill = hit != IslandScene.HIT_NONE && (pressStretch || card != null)
                if (onPill) {
                    if (pressStretch) scene.setPressed(true, bubble = hit == IslandScene.HIT_BUBBLE, now = now)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (onPill) {
                onPill = false
                scene.setPressed(false, now = now)
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    performClick()
                    if (scene.hit(event.x, event.y) != IslandScene.HIT_NONE) openCard()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    fun setCalmBars(calm: Boolean) {
        renderer.calmBars = calm
        invalidate()
    }

    /** The pill's bars follow the stage's music instead of looping. */
    fun setLiveBars(live: Boolean) {
        renderer.bands = if (live) beat.bands else null
        invalidate()
    }

    /** One of [IslandSpectrum]'s styles in one of [SpectrumPalette]'s colours. */
    fun setSpectrum(style: Int, color: Int) {
        renderer.spectrumStyle = style.coerceIn(IslandSpectrum.BARS, IslandSpectrum.MATRIX)
        renderer.spectrumColor = color.coerceIn(SpectrumPalette.ALBUM, SpectrumPalette.RAINBOW)
        settleCard()
    }

    fun setAlbumTint(tint: Boolean) {
        renderer.albumTint = tint
        invalidate()
    }

    fun setTextColors(primary: Int, secondary: Int, timer: Int, charging: Int) {
        val next = IslandTextColors(primary, secondary, timer, charging)
        if (renderer.textColors == next) return
        renderer.textColors = next
        invalidate()
    }

    /** How the springs feel: 0 for RR's, then [IslandSpring]'s Bouncy, Smooth and Snappy. */
    fun setFeel(feel: Int) {
        scene.feel = feel
    }

    /** One of [IslandDismiss]'s styles. */
    fun setDismissStyle(style: Int) {
        card?.style = style.coerceIn(IslandDismiss.THROW, IslandDismiss.BOUNCE)
    }

    /** What the music and the message card show: the [spectrum], the app's name and the queue. */
    fun setCardParts(spectrum: Boolean, appName: Boolean, upNext: Boolean) {
        val content = card?.content ?: return
        content.spectrumOn = spectrum
        content.appName = appName
        content.upNext = upNext
        settleCard()
    }

    /** The card's own words, in the phone's language. */
    fun setCardWords(music: String, messages: String, now: String, unread: String, upNext: String,
        reply: String) {
        card?.content?.words = SampleContent.Words(music, messages, now, unread, upNext, reply)
        invalidate()
    }

    /** With a [listener] a tap on the pill opens its card; without one the stage has none. */
    fun setOnCardChangeListener(listener: OnCardChangeListener?) {
        cardListener = listener
        if (listener == null || card != null) return
        val content = SampleContent(context, renderer, songs, beat, photo)
        card = SampleCard(this, scene, songs, beat, content, ::fillCard, ::onCardMoved)
        content.settle(0L, atOnce = true)
        updateGeometry()
    }

    val isCardOpen: Boolean get() = card?.wanted == true

    /** Opens the message's card while that's on the stage, else the music's. */
    fun openCard() {
        if (running && held == null && !isCardOpen) card?.open(SystemClock.uptimeMillis())
    }

    private fun fillCard() {
        val card = card ?: return
        card.content.message = showing == SAMPLE_MESSAGE
        if (showing != SAMPLE_MESSAGE && showing != SAMPLE_MUSIC) show(SAMPLE_MUSIC)
        card.content.rows = SONGS
        card.content.settle(0L, atOnce = true)
        val queue = if (card.content.queueOpen) 0f else dp(card.content.queueHeight)
        val room = resources.displayMetrics.heightPixels * CARD_SHARE
        if (card.bottom + queue + dp(UNDER_CARD) > room) card.content.rows = 1
    }

    fun closeCard() {
        card?.close(SystemClock.uptimeMillis())
    }

    /** Folds an open card and opens it again, to show how that feels. */
    fun replayFeel() {
        card?.replay(SystemClock.uptimeMillis())
    }

    /** Sends an open card off and brings it back, to show how it leaves. */
    fun replayDismiss() {
        card?.send(1f, 0f, back = true, SystemClock.uptimeMillis())
    }

    /** Brings the loop round to the song, and plays on if it was paused. */
    fun play() {
        if (fixed == SAMPLE_LOOP && !isCardOpen) show(SAMPLE_MUSIC)
        if (beat.playing) return
        songs.play(true, SystemClock.uptimeMillis())
        tellSong()
    }

    /** The cover of the song on the stage. */
    val cover: Bitmap get() = songs.song.cover

    /** Gives [palette] the stage's colours in [mode], one of [SpectrumPalette]'s. */
    fun setPalette(palette: SpectrumPalette, mode: Int) =
        palette.set(mode, renderer.accent, songs.song.color, songs.song.second)

    private fun settleCard() {
        card?.let { it.content.settle(SystemClock.uptimeMillis(), atOnce = !it.covers) }
        tellCard()
        invalidate()
    }

    private fun onCardMoved() {
        sampleStart = SystemClock.uptimeMillis()
        tellSong()
        tellCard()
        advance()
        postInvalidateOnAnimation()
    }

    private fun tellCard() {
        val card = card ?: return
        val height = if (card.wanted) (card.bottom + dp(UNDER_CARD)).toInt() else 0
        if (height == cardHeight) return
        cardHeight = height
        cardListener?.onCardChanged(height > 0, height)
    }

    private fun tellSong() {
        if (songs.song === shownSong && beat.playing == songPlays) return
        shownSong = songs.song
        songPlays = beat.playing
        advance()
        cardListener?.onSongChanged()
    }

    fun setSweepGlow(enabled: Boolean) {
        sweepGlow = enabled
        if (!enabled) scene.cancelSweep()
    }

    fun setSweepColor(colorMode: Int) {
        val next = colorMode.coerceIn(EdgeSweep.SWEEP_COLOR_ACTIVITY, EdgeSweep.SWEEP_COLOR_WHITE)
        if (renderer.sweepColorMode == next) return
        renderer.sweepColorMode = next
        if (scene.sweeping) invalidate()
    }

    fun setSweepStyle(styleMode: Int) {
        val next = styleMode.coerceIn(EdgeSweep.SWEEP_STYLE_CRISP, EdgeSweep.SWEEP_STYLE_DOUBLE)
        if (renderer.sweepStyle == next) return
        renderer.sweepStyle = next
        if (scene.sweeping) invalidate()
    }

    fun setSurface(surfaceMode: Int) {
        val next = surfaceMode.coerceIn(IslandRenderer.SURFACE_GLASS, IslandRenderer.SURFACE_AMOLED)
        if (renderer.surface == next) return
        renderer.surface = next
        invalidate()
    }

    fun setRimStrength(percent: Int) {
        val next = percent.coerceIn(40, 160) / 100f
        if (renderer.rimStrengthScale == next) return
        renderer.rimStrengthScale = next
        invalidate()
    }

    fun setGlassOptics(refractionPercent: Int, dispersionPercent: Int, rimWidthDp: Int) {
        val refraction = refractionPercent.coerceIn(0, 100) / 100f
        val dispersion = dispersionPercent.coerceIn(0, 100) / 100f
        val rimWidth = rimWidthDp.coerceIn(4, 32).toFloat()
        if (renderer.glassRefraction == refraction && renderer.glassDispersion == dispersion &&
            renderer.glassRimWidthDp == rimWidth) return
        renderer.glassRefraction = refraction
        renderer.glassDispersion = dispersion
        renderer.glassRimWidthDp = rimWidth
        invalidate()
    }

    /** Plays a single edge light sweep on the stage pill. */
    fun triggerSweep() {
        if (!running || renderer.look == IslandRenderer.LOOK_GHOST) return
        if (face == null) restartSample()
        scene.triggerSweep()
    }

    /** [pill] and [lens] are the slider percents, 100 for the cutout. */
    fun setSize(pill: Int, lens: Int) {
        val nextPill = (pill / 100f).coerceIn(0.7f, 1.4f)
        val nextLens = (lens / 100f).coerceIn(0.7f, 1.4f)
        if (renderer.pillScale == nextPill && renderer.lensScale == nextLens) return
        renderer.pillScale = nextPill
        renderer.lensScale = nextLens
        updateGeometry()
        invalidate()
    }

    /** [thickness] is the slider percent, 50 to 140; lower makes the pill thinner. */
    fun setThickness(thickness: Int) {
        val next = (thickness / 100f).coerceIn(0.5f, 1.4f)
        if (renderer.thicknessScale == next) return
        renderer.thicknessScale = next
        updateGeometry()
        invalidate()
    }

    fun setOffset(dp: Int) {
        val next = dp.coerceIn(IslandLens.OFFSET_MIN, IslandLens.OFFSET_MAX)
        if (offset == next) return
        offset = next
        updateGeometry()
        invalidate()
    }

    fun setBatteryRing(mode: Int, style: Int, width: Int, gap: Int) {
        val nextMode = mode.coerceIn(IslandRenderer.BATTERY_OFF, IslandRenderer.BATTERY_CHARGING)
        val nextStyle = style.coerceIn(IslandRenderer.BATTERY_LEVEL, IslandRenderer.BATTERY_MONO)
        val nextWidth =
            dp(width.coerceIn(IslandRenderer.BATTERY_WIDTH_MIN, IslandRenderer.BATTERY_WIDTH_MAX).toFloat())
        val nextGap = dp(gap.coerceIn(IslandRenderer.BATTERY_GAP_MIN, IslandRenderer.BATTERY_GAP_MAX).toFloat())
        if (nextMode == batteryMode && nextStyle == renderer.batteryStyle &&
            nextWidth == renderer.batteryWidth && nextGap == renderer.batteryGap) {
            return
        }
        batteryMode = nextMode
        renderer.batteryStyle = nextStyle
        renderer.batteryWidth = nextWidth
        renderer.batteryGap = nextGap
        readBattery()
        applyBattery()
        invalidate()
    }

    private fun readBattery() {
        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level >= 0 && scale > 0) batteryLevel = level * 100 / scale
        batteryPlugged = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private fun applyBattery() {
        scene.setBattery(batteryMode != IslandRenderer.BATTERY_OFF && camera, batteryLevel,
            batteryPlugged || batteryMode == IslandRenderer.BATTERY_CHARGING)
    }

    fun setPhotoFirst(photoFirst: Boolean) {
        if (this.photoFirst == photoFirst) return
        this.photoFirst = photoFirst
        restartSample()
    }

    /** Draws a clock and a battery around the island, as the status bar has. */
    fun setStatusBar(shown: Boolean) {
        statusBar = shown
        requestLayout()
        invalidate()
    }

    /**
     * Holds the stage on one of the SAMPLE_ constants, or loops through all with [SAMPLE_LOOP].
     * An open card makes way for the sample's own, if it has one.
     */
    fun setSample(sample: Int) {
        fixed = if (sample in 0 until SAMPLE_COUNT) sample else SAMPLE_LOOP
        when (fixed) {
            showing -> {}
            SAMPLE_MUSIC, SAMPLE_MESSAGE -> replayFeel()
            else -> closeCard()
        }
        show(if (fixed == SAMPLE_LOOP) showing else fixed)
    }

    fun setFace(face: IslandFace?) {
        held = face
        if (running) {
            removeCallbacks(next)
            advance()
        }
    }

    /** The sample on stage now. */
    fun getSample(): Int = showing

    fun getSampleCount(): Int = SAMPLE_COUNT

    /** English names for logs; Remixer labels the samples with its own strings. */
    fun sampleName(sample: Int): String = NAMES.getOrElse(sample) { "" }

    fun setOnSampleChangeListener(listener: OnSampleChangeListener?) {
        this.listener = listener
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateRunning()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        updateRunning()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        updateRunning()
    }

    private fun updateRunning() {
        val run = isAttachedToWindow && isShown && windowVisibility == VISIBLE
        if (run == running) return
        running = run
        removeCallbacks(next)
        removeCallbacks(barFrame)
        scene.setVisible(run)
        if (!run) card?.rest()
        tellCard()
        if (run) {
            activePreview = WeakReference(this)
            if (batteryMode != IslandRenderer.BATTERY_OFF) {
                readBattery()
                applyBattery()
            }
            sampleStart = SystemClock.uptimeMillis()
            advance()
        } else if (activePreview?.get() === this) {
            activePreview = null
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateGeometry()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        post { updateGeometry() }
        return super.onApplyWindowInsets(insets)
    }

    private fun updateGeometry() {
        if (width == 0) return
        val w = width.toFloat()
        val bar = SystemBarUtils.getStatusBarHeight(resources, display?.cutout).toFloat()
        var camY = (bar + contentTop) / 2f
        barCy = paddingTop + camY
        var lensX = w / 2f
        mode = IslandScene.MODE_CENTER
        var cutout: RectF? = null
        val screen = context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds
        val kind = if (screen != null && screen.width() > 0) {
            IslandLens.hole(display?.cutout, 0, 0, hole)
        } else {
            IslandLens.NONE
        }
        if (screen != null && kind != IslandLens.NONE) {
            val x = hole.centerX() - screen.left
            lensX = paddingLeft + x / screen.width() * (w - paddingLeft - paddingRight)
            camY = hole.centerY() - screen.top
            mode = IslandLens.mode(x, screen.width().toFloat())
            cutout = hole
        }
        val fit = IslandLens.fit(cutout, renderer.pillScale,
            renderer.designPillHeight, renderer.dp(6f),
            if (cutout == null) dp(LENS_RADIUS) else 0f, renderer.thicknessScale,
            if (kind == IslandLens.HOLE) dp(1f) else 0f)
        renderer.spanHeight = fit.pillHeight
        renderer.pillHeight = fit.pillHeight
        renderer.holdLens(fit.lensR)
        val lensR = fit.lensR
        val lensDx = fit.lensDx
        val lensDy = fit.lensDy
        val placed = IslandLens.place(camY, bar, offset * density, renderer.pillHeight,
            if (cutout != null) lensR else 0f, if (cutout != null) lensDy else 0f, density)
        renderer.pillHeight = placed.pillHeight
        renderer.spanHeight = min(renderer.spanHeight, placed.pillHeight)
        camera = cutout != null
        scene.batteryRoom = min(min(placed.lensY, bar - placed.lensY) - lensR - lensDy,
            min(lensX - paddingLeft, w - paddingRight - lensX) - lensR - lensDx)
        applyBattery()
        // At rest they stay clear of a corner hole, as the status bar's cutout insets keep them.
        val clear = lensDx + lensR + renderer.clearance
        clockLeft = paddingLeft + dp(24f)
        if (mode == IslandScene.MODE_LEFT) clockLeft = max(clockLeft, lensX + clear)
        clockRight = clockLeft + clockPaint.measureText("12:00")
        batteryLeft = w - paddingRight - dp(44f)
        if (mode == IslandScene.MODE_RIGHT) batteryLeft = min(batteryLeft, lensX - clear - dp(BATTERY_WIDTH))
        var minX = if (statusBar) clockRight + renderer.clearance else paddingLeft + renderer.clearance
        var maxX = if (statusBar) batteryLeft - renderer.clearance else w - paddingRight - renderer.clearance
        if (statusBar && mode == IslandScene.MODE_LEFT) maxX -= clockRight - clockLeft + renderer.clearance
        if (statusBar && mode == IslandScene.MODE_RIGHT) minX += dp(BATTERY_WIDTH) + renderer.clearance
        scene.setGeometry(lensX, paddingTop + placed.lensY, lensR, lensDx, lensDy, mode, minX, maxX,
            height.toFloat(), pillY = paddingTop + placed.pillY)
        card?.place(paddingLeft + dp(10f), paddingTop + dp(6f),
            w - paddingLeft - paddingRight - dp(20f), hole = camera)
        if (isCardOpen) post { tellCard() }
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val card = card
        beat.step(now)
        if (songs.step(now)) tellSong()
        card?.step(now)
        val covers = card?.covers == true
        scene.setCovered(covers, covers)
        scene.barsAllowed = !covers
        // Only a real camera stays where it is under a card.
        scene.drawLens = camera || !covers
        if (statusBar) drawStatusBar(canvas, card?.barAlpha(now) ?: 1f)
        var delay = scene.draw(canvas, now)
        if (card != null) {
            card.draw(canvas, face, now)
            if (camera && card.drawn) scene.redrawLens(canvas)
            val own = card.wait(now)
            if (own in 0L until delay || delay < 0L) delay = own
        }
        // One pending bar frame at most: every extra draw would start another chain.
        removeCallbacks(barFrame)
        if (!running) return
        if (delay == 0L) postInvalidateOnAnimation() else if (delay > 0L) postDelayed(barFrame, delay)
    }

    private fun drawStatusBar(c: Canvas, alpha: Float) {
        if (alpha <= 0f) return
        clockPaint.color = IslandRenderer.withAlpha(BAR_TEXT, alpha)
        val cy = barCy
        val now = System.currentTimeMillis()
        if (now / MINUTE_MS != clockMinute) {
            clockMinute = now / MINUTE_MS
            clockText = DateFormat.format(if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm",
                now).toString()
        }
        var clockX = clockLeft
        var left = batteryLeft
        if (mode != IslandScene.MODE_CENTER) {
            scene.span(face, span)
            if (!span.isEmpty && mode == IslandScene.MODE_LEFT) clockX = max(clockX, span.right + renderer.clearance)
            if (!span.isEmpty && mode == IslandScene.MODE_RIGHT) {
                left = min(left, span.left - renderer.clearance - dp(BATTERY_WIDTH))
            }
        }
        c.drawText(clockText, clockX, cy - (clockPaint.ascent() + clockPaint.descent()) / 2f, clockPaint)
        box.set(left, cy - dp(5.5f), left + dp(BATTERY_WIDTH), cy + dp(5.5f))
        battery.style = Paint.Style.STROKE
        battery.strokeWidth = dp(1.5f)
        battery.color = IslandRenderer.withAlpha(BATTERY, alpha)
        c.drawRoundRect(box, dp(3f), dp(3f), battery)
        battery.style = Paint.Style.FILL
        box.set(left + dp(2.5f), cy - dp(3f), left + dp(2.5f) + dp(17f) * 0.68f, cy + dp(3f))
        c.drawRoundRect(box, dp(1f), dp(1f), battery)
    }

    // The loop

    private fun restartSample() {
        show(showing)
    }

    private fun show(sample: Int) {
        val changed = sample != showing
        showing = sample
        sampleStart = SystemClock.uptimeMillis()
        if (changed) listener?.onSampleChanged(sample)
        if (running) {
            removeCallbacks(next)
            advance()
        }
    }

    private fun advance() {
        if (!running) return
        held?.let {
            face = it
            scene.setState(it, null, false)
            return
        }
        if (card?.wanted == true || card?.away == true) {
            removeCallbacks(next)
            face = if (showing == SAMPLE_MESSAGE) messageIcon() else music()
            scene.setState(if (card?.away == true) null else face, null, false)
            scene.setStack(0)
            return
        }
        var now = SystemClock.uptimeMillis()
        if (now - sampleStart >= duration(showing)) {
            val upcoming = if (fixed == SAMPLE_LOOP) (showing + 1) % SAMPLE_COUNT else fixed
            val changed = upcoming != showing
            showing = upcoming
            sampleStart = now
            if (changed) listener?.onSampleChanged(upcoming)
            now = sampleStart
        }
        val t = now - sampleStart
        var primary: IslandFace? = null
        var secondary: IslandFace? = null
        // When the faces next change: phase ends, the next second for clocks, the sample's end.
        var due = duration(showing)
        when (showing) {
            SAMPLE_MUSIC -> primary = music()
            SAMPLE_MESSAGE -> {
                primary = if (photoFirst && t < PHOTO_MS) messagePhoto() else messageIcon()
                if (photoFirst && t < PHOTO_MS) due = PHOTO_MS
            }
            SAMPLE_TIMER -> {
                primary = timer(t)
                due = (t / 1000 + 1) * 1000
            }
            SAMPLE_CALL -> {
                val photoPhase = photoFirst && t < PHOTO_MS
                primary = call(t, photoPhase)
                due = (t / 1000 + 1) * 1000
            }
            SAMPLE_CHARGING -> primary = charging()
            SAMPLE_SCORE -> {
                primary = score(t >= GOAL_AT)
                if (t < GOAL_AT) due = GOAL_AT
            }
            SAMPLE_UNLOCK -> if (t < UNLOCK_SHOWN) {
                primary = unlock()
                due = UNLOCK_SHOWN
            }
            SAMPLE_DUO -> {
                val swapped = t >= SWAP_AT
                primary = if (swapped) timer(t) else music()
                secondary = if (swapped) music() else timer(t)
                due = (t / 1000 + 1) * 1000
            }
        }
        face = primary
        scene.setState(primary, if (duo) secondary else null, false)
        scene.setStack(if (secondary != null) 2 else if (primary != null) 1 else 0,
            secondary?.color ?: 0, 0)
        removeCallbacks(next)
        postDelayed(next, (due.coerceAtMost(duration(showing)) - t).coerceAtLeast(16L))
    }

    private fun duration(sample: Int): Long = when (sample) {
        SAMPLE_MESSAGE, SAMPLE_CALL -> if (photoFirst) 6000L else 3000L
        SAMPLE_SCORE -> 4000L
        SAMPLE_UNLOCK -> 2600L
        SAMPLE_DUO -> if (duo) 7000L else 3000L
        else -> 3000L
    }

    // Sample faces

    /** The song on the stage, as the pill shows it. */
    fun music(): IslandFace = with(songs.song) {
        IslandFace("music", color, lead = IslandFace.LEAD_ART, image = small,
            trail = IslandFace.TRAIL_BARS, playing = beat.playing, minWidth = dp(140f),
            description = "$title, $artist", second = second, deep = deep)
    }

    private fun timer(t: Long): IslandFace {
        val left = (299L - t / 1000L).coerceAtLeast(0L)
        return IslandFace("timer", AMBER, lead = IslandFace.LEAD_GLYPH, glyph = IslandGlyphs.TIMER,
            trail = IslandFace.TRAIL_TEXT, text = clock(left), ring = left / 300f, bubbleRing = true)
    }

    private fun messagePhoto() = IslandFace("message", BLUE, lead = IslandFace.LEAD_PHOTO,
        image = photo, title = "Alex", trail = IslandFace.TRAIL_TEXT, text = "On my way",
        textColor = BLUE_TEXT)

    private fun messageIcon() = IslandFace("message", BLUE, lead = IslandFace.LEAD_APP,
        drawable = messages, trail = IslandFace.TRAIL_BADGE, count = 2)

    private fun call(t: Long, photoPhase: Boolean): IslandFace {
        val text = clock(42L + t / 1000L)
        return if (photoPhase) {
            IslandFace("call", GREEN, lead = IslandFace.LEAD_PHOTO, image = photo, title = "Alex",
                trail = IslandFace.TRAIL_TEXT, text = text)
        } else {
            IslandFace("call", GREEN, lead = IslandFace.LEAD_GLYPH, glyph = IslandGlyphs.PHONE,
                trail = IslandFace.TRAIL_TEXT, text = text)
        }
    }

    private fun charging() = IslandFace("charging", RED, lead = IslandFace.LEAD_GLYPH,
        glyph = IslandGlyphs.BOLT, trail = IslandFace.TRAIL_TEXT, text = "78%", ring = 0.78f)

    private fun score(goal: Boolean) = IslandFace("score", Color.WHITE,
        rim = IslandRenderer.withAlpha(Color.WHITE, 0.28f), lead = IslandFace.LEAD_CREST,
        drawable = crest1, title = if (goal) "MEX 2" else "MEX 1", trail = IslandFace.TRAIL_TEXT,
        text = "0 JAM", textColor = Color.WHITE, trailDrawable = crest2,
        flash = if (goal) MEX_GREEN else 0, flashEnd = if (goal) sampleStart + GOAL_AT + 1200L else 0L)

    private fun unlock() = IslandFace("unlock", Color.WHITE, lead = IslandFace.LEAD_LOCK,
        trail = IslandFace.TRAIL_CHECK)

    private fun clock(seconds: Long) =
        String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60)

    // Sample pictures, drawn so the preview needs no resources

    private fun makePhoto(): Bitmap = square { c, s ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, s, s * 0.8f, 0xFFF5A25D.toInt(), 0xFFE0605B.toInt(),
            Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, s, s, p)
        p.shader = null
        p.color = 0xFF2F4F86.toInt()
        c.drawOval(s * 0.05f, s * 0.67f, s * 0.95f, s * 1.37f, p)
        p.color = 0xFFF2CFAE.toInt()
        c.drawCircle(s * 0.5f, s * 0.38f, s * 0.23f, p)
    }

    private fun makeAppIcon(): Bitmap = square { c, s ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = BADGE_BLUE
        c.drawRect(0f, 0f, s, s, p)
        p.color = Color.WHITE
        IslandGlyphs.draw(c, IslandGlyphs.MESSAGE, s / 2f, s / 2f, s * 0.62f, p)
    }

    private fun makeCrest(home: Boolean): Bitmap = square { c, s ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (home) {
            p.color = 0xFF0B7A3B.toInt()
            c.drawRect(0f, 0f, s / 3f, s, p)
            p.color = 0xFFF1F1F1.toInt()
            c.drawRect(s / 3f, 0f, s * 2f / 3f, s, p)
            p.color = 0xFFCE1126.toInt()
            c.drawRect(s * 2f / 3f, 0f, s, s, p)
        } else {
            p.color = 0xFF009B3A.toInt()
            c.drawRect(0f, 0f, s, s, p)
            p.color = Color.BLACK
            val side = Path()
            side.moveTo(0f, 0f)
            side.lineTo(s / 2f, s / 2f)
            side.lineTo(0f, s)
            side.close()
            side.moveTo(s, 0f)
            side.lineTo(s / 2f, s / 2f)
            side.lineTo(s, s)
            side.close()
            c.drawPath(side, p)
            p.color = 0xFFFED100.toInt()
            p.strokeWidth = s * 0.14f
            c.drawLine(0f, 0f, s, s, p)
            c.drawLine(s, 0f, 0f, s, p)
        }
    }

    private fun square(draw: (Canvas, Float) -> Unit): Bitmap {
        val b = Bitmap.createBitmap(ASSET_PX, ASSET_PX, Bitmap.Config.ARGB_8888)
        draw(Canvas(b), ASSET_PX.toFloat())
        return b
    }

    private fun dp(v: Float) = v * density

    companion object {
        private var activePreview: WeakReference<IslandPreviewView>? = null

        @JvmStatic
        fun active(): IslandPreviewView? = activePreview?.get()

        @JvmStatic
        fun triggerActiveSweep(): Boolean {
            val view = activePreview?.get()?.takeIf { it.running } ?: return false
            view.triggerSweep()
            return true
        }

        /** Loop through every sample. */
        const val SAMPLE_LOOP = -1
        const val SAMPLE_MUSIC = 0
        /** The sender's photo first, then the app and how many are new. */
        const val SAMPLE_MESSAGE = 1
        const val SAMPLE_TIMER = 2
        /** The caller's photo first, then the phone and the call's time. */
        const val SAMPLE_CALL = 3
        const val SAMPLE_CHARGING = 4
        const val SAMPLE_SCORE = 5
        const val SAMPLE_UNLOCK = 6
        /** Music and a timer as the pill and the bubble, swapping halfway. */
        const val SAMPLE_DUO = 7
        const val SAMPLE_COUNT = 8

        private val NAMES = arrayOf("Music", "Message", "Timer", "Call", "Charging", "Score", "Unlock", "Duo")

        private const val PHOTO_MS = 3000L
        private const val GOAL_AT = 1500L
        private const val UNLOCK_SHOWN = 1200L
        private const val SWAP_AT = 3500L
        private const val LENS_RADIUS = 6f
        private const val BATTERY_WIDTH = 22f
        private const val MINUTE_MS = 60_000L
        private const val ASSET_PX = 72
        private const val SONGS = 3
        /** Room for the page's buttons under an open card, and how much of the window it may take. */
        private const val UNDER_CARD = 72f
        private const val CARD_SHARE = 0.6f

        private const val BLUE = 0xFF60A5FA.toInt()
        private const val BLUE_TEXT = 0xFFBFDBFE.toInt()
        private const val AMBER = 0xFFF5A524.toInt()
        private const val GREEN = 0xFF34D399.toInt()
        private const val RED = 0xFFFF003F.toInt()
        private const val MEX_GREEN = 0xFF0B7A3B.toInt()
        private const val BADGE_BLUE = 0xFF1A73E8.toInt()
        private const val BAR_TEXT = 0xFFF0DEE0.toInt()
        private const val BATTERY = 0xFFD9C4C7.toInt()
    }
}
