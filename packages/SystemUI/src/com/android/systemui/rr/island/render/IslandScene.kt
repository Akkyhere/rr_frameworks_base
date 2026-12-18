/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * RR Island's motion, shared by the status bar and Remixer's preview: the pill grows out of the
 * lens and shrinks back into it, resizes on a spring, crossfades what it shows, and lets a second
 * activity pinch off into a bubble. The host hands over the lens, the room it has and the faces
 * to show, then calls [draw] from onDraw and schedules the next frame by what it returns.
 * Every time is uptime in ms.
 */
class IslandScene(context: Context, private val invalidate: () -> Unit) {
    val renderer = IslandRenderer(context)

    var lensX = 0f
        private set
    var lensR = 0f
        private set
    private var lensDx = 0f
    private var lensDy = 0f
    private var lensY = 0f
    private var pillY = 0f
    private var laidPill = 0f
    private var laidPillScale = 0f
    private var laidThicknessScale = 0f
    private var laidLensScale = 0f
    private var mode = MODE_CENTER
    private var minX = 0f
    private var maxX = 0f
    private var hardMinX = 0f
    private var hardMaxX = 0f
    private var height = 0f
    var hasGeometry = false
        private set

    /** Draws a stand-in camera; for previews. */
    var drawLens = false

    /** How the pill springs out, in and to a new width: [IslandSpring.animateTo]'s feel. */
    var feel = 0

    /** Shows stacked multi-capsule ears behind the pill when 2+ activities are active. */
    var stackSwipe = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /**
     * Draws real glass in [r], the pill's or with [bubble] the bubble's, at [alpha] and in the
     * cover's [tint], just before that body; every frame it shows, as glass left undrawn for a
     * frame goes.
     */
    fun interface Backdrop {
        fun draw(c: Canvas, r: RectF, bubble: Boolean, alpha: Float, tint: Int)
    }

    /** The host's glass, drawn while the renderer stands on it ([IslandRenderer.onGlass]). */
    var backdrop: Backdrop? = null
    /** Music bars may move: the screen is on. */
    var barsAllowed = true
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    /**
     * The pill is hidden while the app it opened grows out of it; whatever leaves meanwhile goes
     * at once, so nothing shrinks over the app that just opened.
     */
    var launching = false
        set(value) {
            if (field == value) return
            field = value
            if (value) cancelSweep()
            invalidate()
        }

    // A glass card over the pill or the bubble it grew out of shows what's under it: that body
    // is left out, laid out as ever, until the card has nearly folded back into it.
    private var coverPill = false
    private var coverBubble = false

    fun setCovered(pill: Boolean, bubble: Boolean) {
        if (pill == coverPill && bubble == coverBubble) return
        coverPill = pill
        coverBubble = bubble
        invalidate()
    }

    private var visible = false
    private var target: IslandFace? = null
    private var targetBubble: IslandFace? = null
    private var targetMore = false
    private var targetMini = false
    private var targetStackCount = 0
    private var targetStackColor1 = 0
    private var targetStackColor2 = 0
    /** The pill shows minimized, folded into the ring around the lens as Ghost draws it. */
    private var mini = false
    /** A swipe up on the pill, 0 to 1 of the way to minimizing it. */
    private val pinch = IslandSpring(threshold = 0.002f)
    private var landUntil = 0L
    private var landLift = false
    /** How the pill is landing: one of the LAND_ constants, since [landAt]. */
    private var landing = LAND_NONE
    private var landAt = 0L

    // The pill
    private var phase = HIDDEN
    private val appear = IslandSpring(threshold = 0.002f)
    private val width = IslandSpring(threshold = 0.5f)
    private val drag = IslandSpring(threshold = 0.5f)
    private val bubbleDrag = IslandSpring(threshold = 0.5f)
    private val press = IslandSpring(PRESS_STIFFNESS, PRESS_DAMPING, 0.001f)
    private val bubblePress = IslandSpring(PRESS_STIFFNESS, PRESS_DAMPING, 0.001f)
    private val barsRest = IslandSpring(BARS_STIFFNESS, 1f, 0.004f)
    private val barsLoop = IslandSpring(BARS_STIFFNESS, 1f, 0.004f)
    private val tint = IslandTint()
    private var face: IslandFace? = null
    private var last: IslandFace? = null
    private var faceAt = 0L
    private var inAt = NEVER
    private var old: IslandFace? = null
    private var oldAt = 0L
    private var resizeAt = 0L
    private var resizeSpan = 0f
    private var exitAt = 0L
    private var ringFrom = 0f
    private var ringTo = -1f
    private var ringAt = 0L
    private var sweepProgress = 1f
    private var sweepAnimator: ValueAnimator? = null

    val sweeping: Boolean
        get() = sweepProgress >= 0f && sweepProgress < 1f

    // The bubble
    private var bubblePhase = HIDDEN
    private val grow = IslandSpring(IslandSpring.STIFFNESS, 0.62f, 0.002f)
    private val bubbleTint = IslandTint()
    private var bubbleFace: IslandFace? = null
    private var bubbleAt = 0L
    private var bubbleIn = 0L
    private var bubbleOld: IslandFace? = null
    private var bubbleOldAt = 0L
    private var squishAt = NEVER
    private var moonFrom = 0f
    private var moonTo = 0f
    private var moonAt = 0L

    private var batteryWant = false
    private var batteryLevel = -1
    private var batteryPlugged = false
    private var batteryWasPlugged = false
    private var batteryShown = false
    private var batteryFadeFrom = 0f
    private var batteryFadeAt = 0L
    private var batteryFrom = 0f
    private var batteryTo = -1f
    private var batteryAt = 0L
    var batteryRoom = 0f

    private var naturalFace: IslandFace? = null
    private var naturalWidth = 0f
    private var essentialFace: IslandFace? = null
    private var essentialWidth = 0f

    /** The pill and the bubble as last drawn, before any drag. */
    val pill = RectF()
    val bubble = RectF()
    private val full = RectF()
    private val fit = RectF()
    private val decline = RectF()
    private val answer = RectF()

    /** The face the pill shows, once it has grown in. */
    val pillFace: IslandFace?
        get() = if (phase == SHOWN && !launching) face else null
    /** The face the bubble shows, once it is out. */
    val shownBubble: IslandFace?
        get() = if (bubblePhase == SHOWN && grow.value > 0.5f && !launching) bubbleFace else null
    /** Nothing is drawn, nor about to be. */
    val idle: Boolean
        get() = phase == HIDDEN && bubblePhase == HIDDEN

    /** Drawn as Ghost, a ring and a dot: the look, or the pill minimized. */
    val ghost: Boolean
        get() = renderer.look == IslandRenderer.LOOK_GHOST || mini

    /** Ghost once what it's turning into shows: where it will sit and how much room it takes. */
    private val ghostSoon: Boolean
        get() = renderer.look == IslandRenderer.LOOK_GHOST || targetMini

    private fun dp(v: Float) = renderer.dp(v)

    /**
     * Where the lens is and how much room the island has: the hole's centre, round radius (0 for
     * no hole) and the flat extra of a wide ([lensDx]) or tall ([lensDy]) hole, [mode] for where
     * it sits, and the span between the clock and the system icons as they are ([minX] to [maxX]).
     * [hardMinX] to [hardMaxX] is the span once the icons nearest the pill fold into the bar's
     * overflow dots, for what a face can't do without.
     */
    fun setGeometry(
        lensX: Float,
        lensY: Float,
        lensR: Float,
        lensDx: Float,
        lensDy: Float,
        mode: Int,
        minX: Float,
        maxX: Float,
        height: Float,
        hardMinX: Float = minX,
        hardMaxX: Float = maxX,
        pillY: Float = lensY,
    ) {
        val pill = renderer.pillHeight
        val pillScale = renderer.pillScale
        val thicknessScale = renderer.thicknessScale
        val lensScale = renderer.lensScale
        if (hasGeometry && this.lensX == lensX && this.lensY == lensY && this.lensR == lensR &&
            this.lensDx == lensDx && this.lensDy == lensDy && this.mode == mode &&
            this.minX == minX && this.maxX == maxX && this.hardMinX == hardMinX &&
            this.hardMaxX == hardMaxX && this.height == height && this.pillY == pillY && laidPill == pill &&
            laidPillScale == pillScale && laidThicknessScale == thicknessScale &&
            laidLensScale == lensScale) {
            return
        }
        this.lensX = lensX
        this.lensY = lensY
        this.pillY = pillY
        this.lensR = lensR
        this.lensDx = lensDx
        this.lensDy = lensDy
        laidPill = pill
        laidPillScale = pillScale
        laidThicknessScale = thicknessScale
        laidLensScale = lensScale
        this.mode = mode
        this.minX = minX
        this.maxX = maxX
        this.hardMinX = hardMinX
        this.hardMaxX = hardMaxX
        this.height = height
        hasGeometry = true
        naturalFace = null
        essentialFace = null
        invalidate()
    }

    fun setBattery(show: Boolean, level: Int, plugged: Boolean) {
        if (show == batteryWant && level == batteryLevel && plugged == batteryPlugged) return
        val seen = show || batteryWant
        batteryWant = show
        batteryLevel = level
        batteryPlugged = plugged
        if (seen) invalidate()
    }

    fun setVisible(visible: Boolean) {
        if (this.visible == visible) return
        this.visible = visible
        if (!visible) cancelSweep()
        invalidate()
    }

    /** Runs a single 1.2 s perimeter sweep around the pill, stopping at 0 fps when done. */
    fun triggerSweep() {
        if (!visible || ghostSoon || launching) {
            cancelSweep()
            return
        }
        val oldAnim = sweepAnimator
        sweepAnimator = null
        oldAnim?.cancel()
        sweepProgress = 0f
        sweepAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = EdgeSweep.durationFor(renderer.sweepStyle)
            interpolator = null
            addUpdateListener {
                sweepProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (sweepAnimator === animation) {
                        sweepAnimator = null
                        sweepProgress = 1f
                        invalidate()
                    }
                }

                override fun onAnimationCancel(animation: Animator) {
                    if (sweepAnimator === animation) {
                        sweepAnimator = null
                        sweepProgress = 1f
                    }
                }
            })
            start()
        }
        invalidate()
    }

    fun cancelSweep() {
        val anim = sweepAnimator
        val wasSweeping = sweeping
        sweepAnimator = null
        sweepProgress = 1f
        anim?.cancel()
        if (wasSweeping) invalidate()
    }

    /**
     * The pill's face, the bubble's, whether more wait beyond the bubble, and whether the pill is
     * [minimized] into the ring around the lens. A change of form goes through the lens: the pill
     * shrinks into it and comes back out as the ring, or the other way.
     */
    fun setState(primary: IslandFace?, secondary: IslandFace?, more: Boolean, minimized: Boolean = false) {
        if (primary === target && secondary === targetBubble && more == targetMore &&
            minimized == targetMini) {
            return
        }
        target = primary
        targetBubble = secondary
        targetMore = more
        targetMini = minimized
        if (primary == null || minimized) cancelSweep()
        invalidate()
    }

    /** Queued active capsule count and trailing stacked activity tints for the collapsed stack ear. */
    fun setStack(count: Int, color1: Int = 0, color2: Int = 0) {
        val c = count.coerceAtLeast(0)
        if (c == targetStackCount && color1 == targetStackColor1 && color2 == targetStackColor2) {
            return
        }
        targetStackCount = c
        targetStackColor1 = color1
        targetStackColor2 = color2
        invalidate()
    }

    private fun stackLayers(): Int =
        if (!stackSwipe || ghostSoon || target == null) 0 else (targetStackCount - 1).coerceIn(0, 2)

    private fun stackReach(): Float = stackLayers() * renderer.stackPeek

    /** Follows a swipe up on the pill, [k] of the way (0 to 1) to minimizing it: it shrinks toward the lens. */
    fun setPinch(k: Float) {
        pinch.snap(k.coerceIn(0f, 1f))
        invalidate()
    }

    /**
     * The swipe up ended. The pill grows back, or with [minimizing] stays as small as the swipe
     * left it, to carry on into the lens from there.
     */
    fun releasePinch(now: Long, minimizing: Boolean) {
        if (minimizing && phase == SHOWN) {
            appear.snap(appear.value * (1f - PINCH_SHRINK * pinch.value))
            pinch.snap(0f)
        } else {
            pinch.animateTo(0f, now)
        }
        invalidate()
    }

    /**
     * If the pill shows within the next moment, it is there at full size at once: an app's
     * window just flew into its place. It lands with a bulge, or with [lift] a squash and stretch.
     */
    fun land(now: Long, lift: Boolean = false) {
        if (phase == SHOWN) return
        landUntil = now + LAND_WINDOW_MS
        landLift = lift
    }

    /** Follows a sideways swipe; [dx] from where it began, with [bubble] by the bubble alone. */
    fun setDrag(dx: Float, bubble: Boolean = false) {
        (if (bubble) bubbleDrag else drag).snap(dx * 0.5f)
        invalidate()
    }

    fun releaseDrag(now: Long) {
        drag.animateTo(0f, now)
        bubbleDrag.animateTo(0f, now)
        invalidate()
    }

    /** Tactile spring press-stretch on the collapsed pill or [bubble]. */
    fun setPressed(pressed: Boolean, bubble: Boolean = false, now: Long) {
        val wantPill = if (pressed && !bubble) 1f else 0f
        val wantBubble = if (pressed && bubble) 1f else 0f
        if (press.target == wantPill && bubblePress.target == wantBubble) return
        press.animateTo(wantPill, now)
        bubblePress.animateTo(wantBubble, now)
        invalidate()
    }

    /** What is under ([x], [y]): one of the HIT_ constants. */
    fun hit(x: Float, y: Float): Int {
        if (phase != SHOWN || face == null || launching || !hasGeometry) return HIT_NONE
        val slop = dp(8f)
        val top = min(pill.top, bubble.top) - slop * 2f
        val bottom = max(pill.bottom, bubble.bottom) + slop * 2f
        if (y < top || y > bottom) return HIT_NONE
        if (ghost) {
            val r = renderer.ringRadius(lensR) + slop
            val dot = renderer.ghostDotX(lensX, lensR, lensDx, mode == MODE_RIGHT)
            val left = if (mode == MODE_RIGHT) dot - renderer.ghostDot / 2f - slop else lensX - lensDx - r
            val right = if (mode == MODE_RIGHT) lensX + lensDx + r else dot + renderer.ghostDot / 2f + slop
            return if (x >= left && x <= right) HIT_PILL else HIT_NONE
        }
        // Half the slop where the pill and the bubble face each other: the bubble sits right of
        // the pill, or left of it for a right-hand hole.
        val toLeft = mode == MODE_RIGHT
        val half = slop / 2f
        if (bubblePhase == SHOWN && grow.value > 0.5f && x >= bubble.left - (if (toLeft) slop else half) &&
            x <= bubble.right + (if (toLeft) half else slop)) {
            return HIT_BUBBLE
        }
        if (x < pill.left - (if (toLeft) half else slop) || x > pill.right + (if (toLeft) slop else half)) {
            return HIT_NONE
        }
        if (!decline.isEmpty && x >= decline.left - slop / 2f && x <= decline.right + slop / 2f) return HIT_DECLINE
        if (!answer.isEmpty && x >= answer.left - slop / 2f && x <= answer.right + slop) return HIT_ANSWER
        return HIT_PILL
    }

    /**
     * Where the pill will sit, full size, when it shows [f]: for Launcher3 to fly an app into.
     * With [ring], where its ring will, as Ghost and a folded island draw it.
     */
    fun bounds(f: IslandFace, out: RectF, ring: Boolean = ghostSoon) {
        if (ring) {
            val r = renderer.ringRadius(lensR) + renderer.ringStroke
            val dot = renderer.ghostDotX(lensX, lensR, lensDx, mode == MODE_RIGHT)
            val top = lensY - r - lensDy
            val bottom = lensY + r + lensDy
            if (mode == MODE_RIGHT) {
                out.set(dot - renderer.ghostDot / 2f, top, lensX + lensDx + r, bottom)
            } else {
                out.set(lensX - lensDx - r, top, dot + renderer.ghostDot / 2f, bottom)
            }
            return
        }
        fullRect(widthFor(f, fitsBubble(f)), out)
    }

    /** The black ring glass keeps around the camera ([IslandRenderer.drawWell]); empty without a hole. */
    fun well(out: RectF) {
        if (!hasGeometry || lensR <= 0f) {
            out.setEmpty()
            return
        }
        val r = max(renderer.lensHalf(lensR), lensR)
        out.set(lensX - lensDx - r, lensY - r - lensDy, lensX + lensDx + r, lensY + r + lensDy)
    }

    /** Like [bounds], with the bubble and the sliver beside it when they would show; empty for null. */
    fun span(f: IslandFace?, out: RectF) {
        if (f == null || !hasGeometry) {
            out.setEmpty()
            return
        }
        bounds(f, out)
        val r = renderer
        var extra = stackReach()
        if (fitsBubble(f)) {
            extra += r.bubbleGap + r.bubbleSize + if (targetMore) r.moonGap + r.moonWidth else 0f
        }
        if (extra > 0f) {
            if (mode == MODE_RIGHT) out.left -= extra else out.right += extra
        }
    }

    /**
     * Whether a face would be readable: in the pill with the room the bar has now, or with
     * [bubble] in a bubble beside the pill as it is. Ghost shows neither.
     */
    fun hasRoom(bubble: Boolean): Boolean {
        if (!hasGeometry || renderer.look == IslandRenderer.LOOK_GHOST) return false
        if (!bubble) return cap(false) >= minWidth
        return cap(true, more = true, hard = true) >= (target?.let { essential(it) } ?: minWidth)
    }

    /**
     * Draws a frame at [now]. Returns 0 when the next frame should follow at once, a delay in
     * ms when only the music bars move, or -1 when nothing will change by itself.
     */
    fun draw(c: Canvas, now: Long): Long {
        if (!hasGeometry) return -1L
        step(now)
        stepBattery(now)
        if (phase == HIDDEN && bubblePhase == HIDDEN) {
            pill.setEmpty()
            bubble.setEmpty()
            drawBattery(c, now, 0f)
            return if (batteryMoving(now)) 0L else -1L
        }
        val r = renderer
        val cy = pillY
        // A swipe up shrinks the pill toward the lens until it lets go.
        val p = appear.value.coerceAtLeast(0f) * (1f - PINCH_SHRINK * pinch.value)
        fullRect(width.value, full)
        val d = r.dotSize / 2f
        pill.set(lerp(lensX - d - lensDx, full.left, p), lerp(lensY - d - lensDy, full.top, p),
            lerp(lensX + d + lensDx, full.right, p), lerp(lensY + d + lensDy, full.bottom, p))
        landPill(now)
        stretchPill()
        layoutBubble(now, cy)

        c.save()
        c.translate(drag.value, 0f)
        if (!launching) {
            if (ghost) {
                (face ?: old ?: last)?.takeIf { !coverPill }?.let {
                    r.drawGhost(c, lensX, lensY, lensR, lensDx, it, ringValue(now), p, 1f,
                        mode == MODE_RIGHT, lensDy)
                }
            } else {
                if (!coverBubble) {
                    c.translate(bubbleDrag.value, 0f)
                    drawBubble(c, now)
                    c.translate(-bubbleDrag.value, 0f)
                }
                if (!coverPill) drawPill(c, now, cy, p)
            }
            if (drawLens && lensR > 0f) r.drawLens(c, lensX, lensY, lensR, lensDx, lensDy)
        }
        c.restore()
        drawBattery(c, now, if (launching) 0f else p)
        return if (batteryMoving(now)) 0L else nextFrame(now)
    }

    /** The stand-in camera once more, over what a preview drew on top of it. */
    fun redrawLens(c: Canvas) {
        if (lensR > 0f) renderer.drawLens(c, lensX, lensY, lensR, lensDx, lensDy)
    }

    private fun stepBattery(now: Long) {
        val show = batteryWant && batteryLevel >= 0 && lensR > 0f
        if (show != batteryShown) {
            batteryFadeFrom = batteryAlpha(now)
            batteryShown = show
            batteryFadeAt = now
        }
        if (batteryLevel < 0) return
        val to = batteryLevel.coerceIn(0, 100) / 100f
        val plugIn = show && batteryPlugged && !batteryWasPlugged
        if (show) batteryWasPlugged = batteryPlugged
        if (to == batteryTo && !plugIn) return
        batteryFrom = when {
            plugIn -> 0f
            batteryTo < 0f || batteryAlpha(now) <= 0f -> to
            else -> batteryValue(now)
        }
        batteryTo = to
        batteryAt = now
    }

    private fun batteryAlpha(now: Long): Float {
        val k = ((now - batteryFadeAt) / BATTERY_FADE_MS.toFloat()).coerceIn(0f, 1f)
        return lerp(batteryFadeFrom, if (batteryShown) 1f else 0f, k)
    }

    private fun batteryValue(now: Long): Float {
        val k = ((now - batteryAt) / RING_MS.toFloat()).coerceIn(0f, 1f)
        return batteryFrom + (batteryTo - batteryFrom) * (1f - (1f - k) * (1f - k))
    }

    private fun batteryMoving(now: Long): Boolean =
        now - batteryFadeAt < BATTERY_FADE_MS || (batteryFrom != batteryTo && now - batteryAt < RING_MS)

    private fun drawBattery(c: Canvas, now: Long, p: Float) {
        val fade = batteryAlpha(now)
        if (fade <= 0f || lensR <= 0f || batteryTo < 0f) return
        val r = renderer
        val q = p.coerceIn(0f, 1f)
        val f = face
        val alpha = if (ghost || (f != null && f.ring >= 0f)) fade * (1f - q) else fade
        if (alpha <= 0f) return
        var w = r.batteryWidth
        var g = r.batteryGap
        if (g + w > batteryRoom) {
            g = max(0f, batteryRoom - w)
            if (w > batteryRoom) w = max(dp(1f), batteryRoom)
        }
        val value = batteryValue(now)
        r.drawBatteryRing(c, lensX, lensY, lerp(lensR + g + w / 2f, r.pillRingRadius(lensR), q), lensDx,
            lerp(lensDy, r.pillRingDy(lensR, lensDy), q), lerp(w, r.ringStroke, q),
            r.batteryColor(value * 100f, batteryPlugged), value, alpha,
            if (batteryPlugged) (batteryRoom - g - w / 2f) * (1f - q) else 0f)
    }

    /** A landed pill bulges (Fly-in) or squashes and stretches (Lift) for a moment, as on the Motion board. */
    private fun landPill(now: Long) {
        if (landing == LAND_NONE) return
        val t = (now - landAt).toFloat()
        val lift = landing == LAND_LIFT
        if (t >= (if (lift) LIFT_T else FLY_T).last()) {
            landing = LAND_NONE
            return
        }
        val sx = if (lift) keyframe(t, LIFT_T, LIFT_X) else keyframe(t, FLY_T, FLY_S)
        val sy = if (lift) keyframe(t, LIFT_T, LIFT_Y) else sx
        val cx = pill.centerX()
        val cy = pill.centerY()
        val hw = pill.width() / 2f * sx
        val hh = pill.height() / 2f * sy
        pill.set(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    private fun stretchPill() {
        val s = press.value
        if (ghost || s == 0f || pill.isEmpty) return
        val cx = pill.centerX()
        val cy = pill.centerY()
        val hw = pill.width() / 2f * (1f + PRESS_STRETCH_X * s)
        val hh = pill.height() / 2f * (1f + PRESS_STRETCH_Y * s)
        pill.set(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    private fun drawPill(c: Canvas, now: Long, cy: Float, p: Float) {
        if (phase == HIDDEN) return
        val r = renderer
        val f = face
        val o = old
        val inAlpha = contentAlpha(now)
        val outAlpha = oldAlpha(now)
        decline.setEmpty()
        answer.setEmpty()
        val rim = when {
            f != null && o != null -> IslandRenderer.blend(r.rimColor(o), r.rimColor(f), inAlpha)
            f != null -> r.rimColor(f)
            else -> r.rimColor(o ?: last)
        }
        val flashFace = f ?: last
        var flash = 0
        if (flashFace != null && flashFace.flash != 0 && now < flashFace.flashEnd) {
            val k = (flashFace.flashEnd - now) / FLASH_MS.toFloat()
            flash = IslandRenderer.withAlpha(flashFace.flash, if (k > 0.3f) 1f else k / 0.3f)
        }
        val keep = 1f - pinch.value
        val layers = if (ghost) 0 else stackLayers()
        if (layers > 0) {
            r.drawStack(c, pill, layers, targetStackColor1, targetStackColor2,
                mode == MODE_RIGHT, (p * 2f - 0.5f).coerceIn(0f, 1f) * keep)
        }
        if (r.onGlass) backdrop?.draw(c, pill, false, 1f, tint.color)
        r.drawBody(c, pill, rim, flash, (p * 2.5f).coerceAtMost(1f), tint.color)
        // The hole stays put while a swipe slides the pill, so its ring does too, never past
        // the pill's ends: a corner pill's end is only 4 dp past a small hole.
        val wx = lensX - drag.value
        r.drawWell(c, wx, lensY, lensR, lensDx,
            min(min(wx - lensDx - pill.left, pill.right - wx - lensDx), pill.height() / 2f), lensDy)
        // A swipe up fades the content as it shrinks the pill, rather than squeezing it.
        if (o != null && outAlpha * keep > 0f) drawFace(c, o, now, cy, outAlpha * keep, oldRing = true)
        if (f != null && inAlpha * keep > 0f) drawFace(c, f, now, cy, inAlpha * keep, oldRing = false)
        if (sweeping) {
            val sweepColor = (f ?: o ?: last)?.color ?: android.graphics.Color.WHITE
            r.drawSweep(c, pill, sweepProgress, min(pill.width(), pill.height()) / 2f,
                (p * 2.5f).coerceAtMost(1f) * keep, sweepColor)
        }
    }

    private fun drawFace(c: Canvas, f: IslandFace, now: Long, cy: Float, alpha: Float, oldRing: Boolean) {
        val r = renderer
        val half = r.lensHalf(lensR) + lensDx
        val slotW = r.leadSlotWidth(f)
        val leadStart: Float
        val leadLimit: Float
        val trailEnd: Float
        val trailLimit: Float
        when (mode) {
            MODE_LEFT -> {
                leadStart = lensX + half + r.cornerGap
                trailEnd = pill.right - r.trailInset
                leadLimit = trailEnd - r.trailWidth(f) - dp(8f)
                trailLimit = leadStart + slotW + dp(8f)
            }
            MODE_RIGHT -> {
                leadStart = pill.left + r.leadInset
                trailEnd = lensX - half - r.cornerGap
                leadLimit = trailEnd - r.trailWidth(f) - dp(8f)
                trailLimit = leadStart + slotW + dp(8f)
            }
            else -> {
                leadStart = pill.left + r.leadInset
                leadLimit = lensX - half - dp(4f)
                trailEnd = pill.right - r.trailInset
                trailLimit = lensX + half + dp(4f)
            }
        }
        // A pill left narrower than its slots once it has finished resizing leaves out what
        // doesn't fit, rather than drawing it over the lens or cutting it in half. Mid-resize the
        // clip reveals it as before; what fades out keeps all it had.
        var lead = true
        var trail = true
        if (!oldRing) {
            fullRect(width.target, fit)
            val trailW = r.trailWidth(f, essential = true)
            if (mode == MODE_CENTER) {
                lead = fit.left + r.leadInset + slotW <= lensX - half
                trail = fit.right - r.trailInset - trailW >= lensX + half
            } else {
                val start = if (mode == MODE_LEFT) leadStart else fit.left + r.leadInset
                val end = if (mode == MODE_LEFT) fit.right - r.trailInset else trailEnd
                // The trailing slot goes last: a ringing call keeps decline and answer.
                trail = end - trailW >= start
                lead = start + slotW <= if (trail) end - trailW else end
            }
        }
        c.save()
        c.clipRect(pill)
        r.drawContent(c, f, cy, leadStart, leadLimit, trailEnd, trailLimit, alpha, now, now - faceAt, lead, trail)
        c.restore()
        if (!oldRing && trail) r.callButtons(f, trailEnd, cy, decline, answer)
        val ring = if (oldRing) f.ring else ringValue(now)
        if (ring >= 0f) {
            r.drawRing(c, lensX, lensY, r.pillRingRadius(lensR), f.color, ring, alpha,
                lensDx, r.pillRingDy(lensR, lensDy))
        }
    }

    private fun layoutBubble(now: Long, cy: Float) {
        if (bubblePhase == HIDDEN) {
            bubble.setEmpty()
            return
        }
        val r = renderer
        val b = grow.value
        val k = b.coerceIn(0f, 1f)
        val size = lerp(min(dp(18f), r.bubbleSize * 0.6f), r.bubbleSize, b) *
            (1f + PRESS_BUBBLE * bubblePress.value)
        val toLeft = mode == MODE_RIGHT
        val dir = if (toLeft) -1f else 1f
        val end = (if (toLeft) pill.left else pill.right) + dir * stackReach()
        val cx = lerp(end - dir * r.bubbleSize / 2f, end + dir * (r.bubbleGap + r.bubbleSize / 2f), b)
        val stretch = 0.2f * sin(PI.toFloat() * k) + squish(now)
        val w = size * (1f + stretch)
        val h = size * (1f - 0.5f * stretch)
        bubble.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
    }

    private fun drawBubble(c: Canvas, now: Long) {
        val f = bubbleFace ?: return
        if (bubblePhase == HIDDEN) return
        val r = renderer
        val b = grow.value
        val body = (b * 3f).coerceIn(0f, 1f)
        val show = ((b - 0.3f) / 0.5f).coerceIn(0f, 1f)
        if (r.onGlass && body > 0f) {
            // Its glass comes in as it leaves the pill's end: two pieces on top of each other
            // would each draw a rim.
            val overlap = if (mode == MODE_RIGHT) bubble.right - pill.left else pill.right - bubble.left
            val clear = (1f - overlap / bubble.width().coerceAtLeast(1f)).coerceIn(0f, 1f)
            if (clear > 0f) backdrop?.draw(c, bubble, true, body * clear, bubbleTint.color)
        }
        val dye = bubbleTint.color
        val o = bubbleOld
        if (o != null) {
            val out = 1f - ((now - bubbleOldAt) / FADE_OUT.toFloat()).coerceIn(0f, 1f)
            r.drawBubble(c, bubble, o, out * show, body, now, now - bubbleAt, dye)
        }
        val inAlpha = if (now < bubbleIn) 0f else ((now - bubbleIn) / FADE_IN.toFloat()).coerceAtMost(1f)
        // With the old face fading out on top, only the new content is drawn here.
        if (o == null) {
            r.drawBubble(c, bubble, f, inAlpha * show, body, now, now - bubbleAt, dye)
        } else if (inAlpha > 0f) {
            r.drawBubble(c, bubble, f, inAlpha * show, body * inAlpha, now, now - bubbleAt, dye)
        }
        val moon = moonAlpha(now) * body
        if (moon > 0f) {
            val x = if (mode == MODE_RIGHT) bubble.left - r.moonGap - r.moonWidth else bubble.right + r.moonGap
            r.drawMoon(c, x, bubble.centerY(), moon)
        }
    }

    // Reconciling what shows with what should

    private fun step(now: Long) {
        val want = if (visible && hasGeometry) target else null
        // The pill and its ring trade places through the lens: one goes in, then the other comes out.
        val swapping = want != null && targetMini != mini
        when (phase) {
            HIDDEN -> if (want != null) {
                mini = targetMini
                enter(want, now)
            }
            SHOWN -> if (want == null || swapping) exit(now) else if (want !== face) change(want, now)
            EXIT -> if (want != null && !swapping) reenter(want, now)
        }
        // A pill a swipe up left small, that didn't minimize after all, grows back.
        if (phase == SHOWN && appear.target < 1f) appear.animateTo(1f, now, feel)
        val f = face
        if (f != null && now >= resizeAt) {
            val w = targetWidth(f)
            if (w != width.target) width.animateTo(w, now, feel)
        }
        if (phase == EXIT && now >= exitAt && appear.target != 0f) appear.animateTo(0f, now, feel)
        appear.update(now)
        width.update(now)
        drag.update(now)
        bubbleDrag.update(now)
        press.update(now)
        bubblePress.update(now)
        pinch.update(now)
        if (f != null && inAt == NEVER && now >= resizeAt &&
            (!width.running || abs(width.value - width.target) <= max(dp(4f), resizeSpan * 0.25f))) {
            inAt = now
        }
        if (old != null && now - oldAt >= FADE_OUT) old = null
        if (phase == EXIT && appear.target == 0f && appear.value <= 0.001f) {
            phase = HIDDEN
            old = null
            appear.snap(0f)
            // Straight back out of the lens in its other form.
            if (want != null && targetMini != mini) {
                mini = targetMini
                enter(want, now)
            }
        }
        stepBubble(now, want)
        stepBars(now)
        if (phase != HIDDEN) tint.show(renderer.tintOf(face ?: last), now)
        if (bubblePhase != HIDDEN) bubbleTint.show(renderer.tintOf(bubbleFace), now)
        tint.update(now)
        bubbleTint.update(now)
    }

    /** Bars that follow the music: what they hear, and their way to rest or to the loop and back. */
    private fun stepBars(now: Long) {
        val heard = renderer.heard ?: return
        val f = face ?: return
        if (f.trail != IslandFace.TRAIL_BARS) return
        heard.step(now)
        val rest = if (f.playing) 0f else 1f
        val loop = if (f.playing && heard.deaf(now)) 1f else 0f
        if (now == faceAt) {
            barsRest.snap(rest)
            barsLoop.snap(loop)
        } else {
            barsRest.animateTo(rest, now)
            barsLoop.animateTo(loop, now)
        }
        barsRest.update(now)
        barsLoop.update(now)
        renderer.barsRest = barsRest.value
        renderer.barsLoop = barsLoop.value
    }

    private fun barsSettling(now: Long): Boolean {
        val heard = renderer.heard ?: return false
        return barsRest.running || barsLoop.running || heard.moving(now) || !renderer.barsResting
    }

    private fun enter(want: IslandFace, now: Long) {
        phase = SHOWN
        face = want
        last = want
        faceAt = now
        old = null
        tint.show(renderer.tintOf(want), now, atOnce = true)
        width.snap(targetWidth(want))
        resizeAt = now
        resizeSpan = 0f
        startRing(want, now, fresh = true)
        if (now < landUntil) {
            appear.snap(1f)
            inAt = now
            startLanding(now)
        } else {
            appear.snap(0f)
            appear.animateTo(1f, now, feel)
            inAt = now + ENTER_DELAY
        }
        landUntil = 0L
    }

    private fun startLanding(now: Long) {
        landing = if (landLift) LAND_LIFT else LAND_FLY
        landAt = now
    }

    private fun exit(now: Long) {
        if (launching) {
            phase = HIDDEN
            face = null
            old = null
            inAt = NEVER
            appear.snap(0f)
            return
        }
        phase = EXIT
        val alpha = contentAlpha(now)
        if (alpha > 0f) {
            old = face
            oldAt = now - ((1f - alpha) * FADE_OUT).toLong()
        }
        face = null
        inAt = NEVER
        // A ring has no content to fade first: it goes into the lens at once.
        exitAt = if (old != null && !ghost) oldAt + FADE_OUT else now
    }

    private fun change(want: IslandFace, now: Long) {
        val f = face ?: return
        last = want
        if (f.sameLayout(want)) {
            face = want
            startRing(want, now, fresh = false)
            return
        }
        val alpha = contentAlpha(now)
        if (alpha > 0.05f) {
            old = f
            oldAt = now - ((1f - alpha) * FADE_OUT).toLong()
        }
        val fresh = want.key != f.key
        face = want
        if (fresh) faceAt = now
        startRing(want, now, fresh)
        inAt = NEVER
        resizeAt = old?.let { oldAt + FADE_OUT } ?: now
        resizeSpan = abs(targetWidth(want) - width.value)
    }

    private fun reenter(want: IslandFace, now: Long) {
        phase = SHOWN
        val fresh = want.key != last?.key
        face = want
        last = want
        if (fresh) faceAt = now
        startRing(want, now, fresh)
        if (now < landUntil) {
            appear.snap(1f)
            startLanding(now)
        } else {
            appear.animateTo(1f, now, feel)
        }
        landUntil = 0L
        val o = old
        if (o != null && o.key == want.key) {
            // The same activity came straight back: pick its content up where it was.
            inAt = now - (oldAlpha(now) * FADE_IN).toLong()
            old = null
            resizeAt = now
        } else {
            inAt = NEVER
            resizeAt = o?.let { max(now, oldAt + FADE_OUT) } ?: now
        }
        resizeSpan = abs(targetWidth(want) - width.value)
    }

    private fun stepBubble(now: Long, want: IslandFace?) {
        val wantB = if (want != null && phase == SHOWN && fitsBubble(want)) targetBubble else null
        when (bubblePhase) {
            HIDDEN -> if (wantB != null) {
                bubblePhase = SHOWN
                bubbleFace = wantB
                bubbleOld = null
                bubbleAt = now
                bubbleIn = now
                bubbleTint.show(renderer.tintOf(wantB), now, atOnce = true)
                grow.snap(0f)
                grow.animateTo(1f, now)
            }
            SHOWN -> if (wantB == null) {
                bubblePhase = EXIT
                if (launching) grow.snap(0f) else grow.animateTo(0f, now)
            } else if (wantB !== bubbleFace) {
                swapBubble(wantB, now)
            }
            EXIT -> if (wantB != null) {
                bubblePhase = SHOWN
                if (wantB !== bubbleFace) swapBubble(wantB, now)
                grow.animateTo(1f, now)
            }
        }
        grow.update(now)
        if (bubblePhase == EXIT && grow.value <= 0.001f) {
            bubblePhase = HIDDEN
            bubbleFace = null
            bubbleOld = null
            grow.snap(0f)
        }
        if (bubbleOld != null && now - bubbleOldAt >= FADE_OUT) bubbleOld = null
        val m = if (bubblePhase == SHOWN && targetMore) 1f else 0f
        if (m != moonTo) {
            moonFrom = moonAlpha(now)
            moonTo = m
            moonAt = now
        }
    }

    private fun swapBubble(want: IslandFace, now: Long) {
        val b = bubbleFace
        if (b != null && b.sameLayout(want)) {
            bubbleFace = want
            return
        }
        bubbleOld = b
        bubbleOldAt = now
        bubbleFace = want
        bubbleIn = now + FADE_OUT
        if (b == null || b.key != want.key) {
            bubbleAt = now
            squishAt = now
        }
    }

    // Sizes

    /**
     * How far a taller capsule has to stick out past a shorter hole so its round ends still
     * cover the camera. Zero when the pill is no taller than the hole.
     */
    private fun endGrow(): Float {
        val holeH = 2f * (lensR + lensDy)
        // A round hole is covered by the circle. Extra height from that circle must not
        // stretch the island; only the pill slider does.
        val from = if (lensDx <= 0f && lensDy <= 0f) renderer.spanHeight else renderer.pillHeight
        return max(0f, from - holeH) / 2f
    }

    private fun fullRect(w: Float, out: RectF) {
        val h = renderer.pillHeight / 2f
        val cy = pillY
        val grow = endGrow()
        when (mode) {
            MODE_LEFT -> {
                val left = lensX - lensDx - lensR - renderer.cornerInset - grow
                out.set(left, cy - h, left + w, cy + h)
            }
            MODE_RIGHT -> {
                val right = lensX + lensDx + lensR + renderer.cornerInset + grow
                out.set(right - w, cy - h, right, cy + h)
            }
            else -> out.set(lensX - w / 2f, cy - h, lensX + w / 2f, cy + h)
        }
    }

    /** The width [f] asks for: what it shows around the lens, and its own minimum. */
    private fun natural(f: IslandFace): Float {
        if (f === naturalFace) return naturalWidth
        val r = renderer
        naturalFace = f
        naturalWidth = max(around(r.leadWidth(f), r.trailWidth(f)), f.minWidth + 2f * lensDx)
        return naturalWidth
    }

    /**
     * The narrowest [f] shows in without cutting anything off: its slots, and its title and
     * trailing text when they are a short word, like a time or a score; 84 dp at least.
     */
    private fun essential(f: IslandFace): Float {
        if (f === essentialFace) return essentialWidth
        val r = renderer
        essentialFace = f
        essentialWidth = max(around(r.leadWidth(f, essential = true), r.trailWidth(f, essential = true)), minWidth)
        return essentialWidth
    }

    /** The pill's width for a leading slot of [lead] and a trailing one of [trail] around the lens. */
    private fun around(lead: Float, trail: Float): Float {
        val r = renderer
        val ps = r.pillScale
        return if (mode == MODE_CENTER) {
            val side = max(r.leadInset + lead, trail + r.trailInset)
            2f * (r.lensHalf(lensR) + lensDx + r.lensGap + side * ps)
        } else {
            r.cornerInset + lensR + r.lensHalf(lensR) + 2f * lensDx + r.cornerGap + lead * ps +
                (if (lead > 0f && trail > 0f) r.lensGap else 0f) + trail * ps + r.trailInset
        }
    }

    /**
     * The widest the pill may be, 200 dp (168 in a corner) at most: before it reaches the clock
     * or the system icons as they are, or with [hard] once the icons nearest it fold away.
     */
    private fun cap(withBubble: Boolean, more: Boolean = targetMore, hard: Boolean = false): Float {
        val r = renderer
        val extra = stackReach() + if (withBubble) {
            r.bubbleGap + r.bubbleSize + if (more) r.moonGap + r.moonWidth else 0f
        } else {
            0f
        }
        val from = if (hard) hardMinX else minX
        val to = if (hard) hardMaxX else maxX
        val grow = endGrow()
        return when (mode) {
            MODE_LEFT -> min(r.maxCornerWidth + 2f * lensDx,
                to - extra - (lensX - lensDx - lensR - r.cornerInset - grow))
            MODE_RIGHT -> min(r.maxCornerWidth + 2f * lensDx,
                lensX + lensDx + lensR + r.cornerInset + grow - from - extra)
            else -> min(r.maxWidth + 2f * lensDx, 2f * min(lensX - from, to - extra - lensX))
        }
    }

    private val minWidth: Float
        get() = renderer.minWidth + 2f * lensDx

    private fun widthFor(f: IslandFace, withBubble: Boolean): Float {
        val r = renderer
        // Wider by the amount the capsule is taller than the hole, so the round ends still
        // cover a wide camera. A corner pill spends that extra on the outside of the hole.
        val cover = 2f * (lensR + lensDx) + 2f * endGrow() + dp(4f)
        val floor = if (mode == MODE_CENTER) {
            max(2f * (r.lensHalf(lensR) + lensDx) + dp(2f), cover)
        } else {
            max(2f * (lensR + lensDx + r.cornerInset + endGrow()), cover)
        }
        // Text grows into the room the bar has now; what the face can't do without also takes the
        // room of the icons nearest it.
        val room = max(cap(withBubble), min(essential(f), cap(withBubble, hard = true)))
        return max(natural(f), minWidth).coerceAtMost(room).coerceAtLeast(floor)
    }

    /** The bubble fits beside [f]'s pill without cutting anything off it, the icons nearest it folding away. */
    private fun fitsBubble(f: IslandFace): Boolean = targetBubble != null &&
        !ghostSoon && cap(true, hard = true) >= essential(f)

    private fun targetWidth(f: IslandFace) = widthFor(f, fitsBubble(f))

    // Fades and tweens

    private fun contentAlpha(now: Long): Float =
        if (inAt == NEVER || now < inAt) 0f else ((now - inAt) / FADE_IN.toFloat()).coerceAtMost(1f)

    private fun oldAlpha(now: Long): Float =
        if (old == null) 0f else (1f - (now - oldAt) / FADE_OUT.toFloat()).coerceIn(0f, 1f)

    private fun moonAlpha(now: Long): Float {
        val k = ((now - moonAt) / FADE_IN.toFloat()).coerceIn(0f, 1f)
        return moonFrom + (moonTo - moonFrom) * k
    }

    private fun squish(now: Long): Float {
        if (squishAt == NEVER || now - squishAt >= SQUISH_MS) return 0f
        val k = (now - squishAt) / SQUISH_MS.toFloat()
        return 0.16f * sin(2f * PI.toFloat() * k) * (1f - k)
    }

    /** A new activity's ring fills from empty; big jumps glide, small steps just land. */
    private fun startRing(f: IslandFace, now: Long, fresh: Boolean) {
        val value = f.ring
        if (value < 0f) {
            ringTo = -1f
            return
        }
        val shown = ringValue(now)
        if (fresh || shown < 0f) {
            ringFrom = 0f
            ringAt = now
        } else if (abs(value - ringTo) >= 0.1f) {
            ringFrom = shown
            ringAt = now
        } else {
            ringFrom = value
            ringAt = 0L
        }
        ringTo = value
    }

    private fun ringValue(now: Long): Float {
        if (ringTo < 0f) return -1f
        val k = ((now - ringAt) / RING_MS.toFloat()).coerceIn(0f, 1f)
        return ringFrom + (ringTo - ringFrom) * (1f - (1f - k) * (1f - k))
    }

    private fun nextFrame(now: Long): Long {
        val f = face
        val moving = appear.running || width.running || drag.running || bubbleDrag.running || grow.running ||
            press.running || bubblePress.running || pinch.running ||
            phase == EXIT || bubblePhase == EXIT || old != null || bubbleOld != null ||
            (f != null && contentAlpha(now) < 1f) || now < bubbleIn + FADE_IN ||
            (ringTo >= 0f && ringAt != 0L && now - ringAt < RING_MS) ||
            (f != null && f.lead == IslandFace.LEAD_LOCK && now - faceAt < IslandRenderer.UNLOCK_MS) ||
            (f != null && f.flash != 0 && now < f.flashEnd) ||
            (squishAt != NEVER && now - squishAt < SQUISH_MS) || now - moonAt < FADE_IN ||
            landing != LAND_NONE || tint.moving || bubbleTint.moving
        if (moving) return 0L
        val bars = f != null && f.trail == IslandFace.TRAIL_BARS && (f.playing || barsSettling(now)) &&
            !renderer.calmBars && barsAllowed && !launching && !ghost
        return if (bars) BAR_FRAME_MS else -1L
    }

    /** Whether the music bars are what keeps frames coming. */
    fun barsMoving(now: Long): Boolean = nextFrame(now) == BAR_FRAME_MS

    companion object {
        /** Centred on a hole in the middle of the top, or at the top without one. */
        const val MODE_CENTER = 0
        /** Around a hole in the top left corner, growing right. */
        const val MODE_LEFT = 1
        /** Around a hole in the top right corner, growing left. */
        const val MODE_RIGHT = 2

        const val HIT_NONE = 0
        const val HIT_PILL = 1
        const val HIT_BUBBLE = 2
        const val HIT_DECLINE = 3
        const val HIT_ANSWER = 4

        /** The bars' frame interval: 30 fps. */
        const val BAR_FRAME_MS = 33L

        private const val HIDDEN = 0
        private const val SHOWN = 1
        private const val EXIT = 2
        private const val NEVER = Long.MAX_VALUE
        private const val FADE_OUT = 120L
        private const val FADE_IN = 150L
        private const val ENTER_DELAY = 100L
        private const val RING_MS = 600L
        private const val BATTERY_FADE_MS = 200L
        private const val SQUISH_MS = 320L
        private const val FLASH_MS = 1200L
        private const val LAND_WINDOW_MS = 300L
        /** How much smaller a swipe up makes the pill before it lets go. */
        private const val PINCH_SHRINK = 0.3f
        private const val PRESS_STIFFNESS = 520f
        private const val PRESS_DAMPING = 0.6f
        private const val PRESS_STRETCH_X = 0.065f
        private const val PRESS_STRETCH_Y = 0.035f
        private const val PRESS_BUBBLE = 0.08f
        private const val BARS_STIFFNESS = 260f

        private const val LAND_NONE = 0
        private const val LAND_FLY = 1
        private const val LAND_LIFT = 2
        // The Motion board's landings, in ms: Fly-in bulges 7%, Lift squashes to 1.12 x 0.92
        // and stretches back past 1.
        private val FLY_T = floatArrayOf(0f, 77f, 217f)
        private val FLY_S = floatArrayOf(1f, 1.07f, 1f)
        private val LIFT_T = floatArrayOf(0f, 63f, 147f, 252f)
        private val LIFT_X = floatArrayOf(1f, 1.12f, 0.97f, 1f)
        private val LIFT_Y = floatArrayOf(1f, 0.92f, 1.03f, 1f)

        /** [values] at [t] between [times], eased in and out between each pair. */
        private fun keyframe(t: Float, times: FloatArray, values: FloatArray): Float {
            for (i in 1 until times.size) {
                if (t <= times[i]) {
                    val k = ((t - times[i - 1]) / (times[i] - times[i - 1])).coerceIn(0f, 1f)
                    return values[i - 1] + (values[i] - values[i - 1]) * k * k * (3f - 2f * k)
                }
            }
            return values.last()
        }

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}
