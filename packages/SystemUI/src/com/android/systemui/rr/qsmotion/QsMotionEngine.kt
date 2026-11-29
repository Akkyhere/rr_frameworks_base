/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.qsmotion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

class QsMotionTile(
    val key: Any,
    val page: Int,
    val column: Int,
    val row: Int,
    val columns: Int,
    val rows: Int,
)

/**
 * One driver x (0 closed, 1 collapsed panel, 2 full panel), one follower spring per tile, and a
 * motion made of a shape, an order and a feel. Every output is an offset from the laid out tile and
 * is zero at rest.
 */
class QsMotionEngine {
    var spec: QsMotionSpec = QsMotionSpec.STOCK
        private set

    var pages = QsMotionPages.SLIDE
    var touch = QsMotionTouch.STOCK
    var flight = FLIGHT_NONE
    var pull = false
        private set

    var count = 0
        private set

    var x = 0f
        private set

    var v = 0f
        private set

    var sheetScaleY = 1f
        private set

    var awake = false
        private set

    var tx = FloatArray(0)
        private set
    var ty = FloatArray(0)
        private set
    var sx = FloatArray(0)
        private set
    var sy = FloatArray(0)
        private set
    var rx = FloatArray(0)
        private set
    var rz = FloatArray(0)
        private set
    var alpha = FloatArray(0)
        private set
    var glow = FloatArray(0)
        private set
    var lag = FloatArray(0)
        private set
    var layer = BooleanArray(0)
        private set

    private var bounce = .5f
    private var speed = 1f
    private var finger = .5f
    private var primed = false
    private var inB = false
    private var flying = false
    private var time = 0f
    private var page = 0f
    private var stretch = 0f
    private var stretchV = 0f

    private var width = 0f
    private var pitchX = 0f
    private var pitchY = 0f
    private var gapX = 0f
    private var gapY = 0f
    private var unit = 1f
    private var gridColumns = 4
    private var gridRows = 1
    private var sliderY = 0f
    private var sliderH = 0f
    private var hasSlider = false

    private var keys = arrayOfNulls<Any>(0)
    private val index = HashMap<Any, Int>()
    private var tiles: List<QsMotionTile> = emptyList()
    private var qqs: Set<Any> = emptySet()

    private var pageOf = IntArray(0)
    private var rowOf = IntArray(0)
    private var colOf = IntArray(0)
    private var phaseA = BooleanArray(0)
    private var slider = BooleanArray(0)
    private var cn = FloatArray(0)
    private var rn = FloatArray(0)
    private var kn = FloatArray(0)
    private var kp = FloatArray(0)
    private var fd = FloatArray(0)
    private var dx = FloatArray(0)
    private var cx = FloatArray(0)
    private var cy = FloatArray(0)
    private var top = FloatArray(0)
    private var rank = FloatArray(0)
    private var wait = FloatArray(0)
    private var lateX = FloatArray(0)
    private var grow = FloatArray(0)
    private var near = arrayOf<IntArray>()

    private var fx = FloatArray(0)
    private var fv = FloatArray(0)
    private var k = FloatArray(0)
    private var c = FloatArray(0)
    private var d = FloatArray(0)
    private var ps = FloatArray(0)
    private var pv = FloatArray(0)
    private var pt = FloatArray(0)
    private var pk = FloatArray(0)
    private var pc = FloatArray(0)
    private var nx = FloatArray(0)
    private var ny = FloatArray(0)
    private var nvx = FloatArray(0)
    private var nvy = FloatArray(0)
    private var leaning = BooleanArray(0)
    private var lx = FloatArray(0)
    private var ly = FloatArray(0)
    private var lvx = FloatArray(0)
    private var lvy = FloatArray(0)
    private var wx = FloatArray(0)
    private var wy = FloatArray(0)
    private var wvx = FloatArray(0)
    private var wvy = FloatArray(0)
    private var rowPage = FloatArray(0)
    private var rowPageV = FloatArray(0)
    private var spread = 0f
    private var couple = 0f
    private var settleK = 0f
    private var settleC = 0f
    private var leaveK = 0f
    private var leaveC = 0f
    private var leanK = 0f
    private var leanC = 0f
    private var warpK = 0f
    private var warpC = 0f
    private var offset = 0f
    private var heading = 0f
    private var still = 0f

    private val rippleT = FloatArray(MAX_RIPPLES)
    private val rippleX = FloatArray(MAX_RIPPLES)
    private val rippleY = FloatArray(MAX_RIPPLES)
    private val rippleAmp = FloatArray(MAX_RIPPLES)
    private val rippleEnd = FloatArray(MAX_RIPPLES)
    private var ripples = 0
    private var landed = true
    private var lastTarget = -1f

    private val pastX = FloatArray(PAST)
    private val pastDt = FloatArray(PAST)
    private var pastAt = 0

    fun indexOf(key: Any): Int = index[key] ?: -1

    val sliderIndex: Int
        get() = if (hasSlider) count - 1 else -1

    fun pivotX(i: Int): Float = shapeOf(i).pivotX

    fun pivotY(i: Int): Float = shapeOf(i).pivotY

    fun setSpec(spec: QsMotionSpec, bounce: Float = this.bounce, speed: Float = this.speed) {
        this.spec = spec
        this.bounce = bounce.coerceIn(0f, 1f)
        this.speed = speed.coerceIn(.4f, 2f)
        params()
        for (i in 0 until count) {
            fx[i] = x
            fv[i] = 0f
        }
        if (spec.origin) hold()
    }

    fun setPull(pull: Boolean) {
        if (this.pull == pull) return
        this.pull = pull
        params()
    }

    fun setFinger(finger: Float) {
        this.finger = finger.coerceIn(0f, 1f)
        fingerMaps()
        params()
    }

    fun setLayout(tiles: List<QsMotionTile>, gridColumns: Int, qqs: Set<Any>, slider: Boolean) {
        this.tiles = tiles
        this.gridColumns = max(1, gridColumns)
        this.qqs = qqs
        hasSlider = slider
        rebuild()
    }

    fun setMetrics(
        width: Float,
        pitchX: Float,
        pitchY: Float,
        gapX: Float,
        gapY: Float,
        unit: Float,
        sliderY: Float = 0f,
        sliderH: Float = 0f,
    ) {
        this.width = width
        this.pitchX = pitchX
        this.pitchY = pitchY
        this.gapX = gapX
        this.gapY = gapY
        this.unit = unit
        this.sliderY = sliderY
        this.sliderH = sliderH
        positions()
    }

    fun reset(x: Float) {
        this.x = x
        v = 0f
        primed = true
        inB = x > 1f
        stretch = 0f
        stretchV = 0f
        ripples = 0
        landed = true
        offset = 0f
        heading = 0f
        still = 0f
        lastTarget = x
        for (i in 0 until count) {
            fx[i] = x
            fv[i] = 0f
        }
        if (spec.origin) hold()
    }

    fun press(key: Any, down: Boolean) {
        val i = indexOf(key)
        if (i < 0 || (touch == QsMotionTouch.STOCK && !spec.origin)) return
        if (touch == QsMotionTouch.STOCK) {
            liquid(i, down)
            return
        }
        val z = if (down) touch.downZ else touch.upZ
        val r = if (down) touch.downR else touch.upR
        val w = omega(r)
        pk[i] = w * w
        pc[i] = 2f * followerDamping(z) * w
        pt[i] = if (down) 1f else 0f
        if (!down) {
            pv[i] += touch.kick
            if (touch.nudge > 0f) {
                for (j in near[i]) {
                    val ox = cx[j] - cx[i]
                    val oy = cy[j] - cy[i]
                    val l = max(1f, hypot(ox, oy))
                    nvx[j] += ox / l * touch.nudge * unit
                    nvy[j] += oy / l * touch.nudge * unit
                }
            }
        }
        awake = true
    }

    fun lean(key: Any, dx: Float, dy: Float) {
        val i = indexOf(key)
        if (i < 0 || slider[i] || !spec.origin || touch != QsMotionTouch.STOCK) return
        val px = damped(dx)
        val py = damped(dy)
        leaning[i] = true
        lx[i] = sign(dx) * px * LEAN_X * unit
        ly[i] = sign(dy) * py * LEAN_Y * unit
        lvx[i] = 0f
        lvy[i] = 0f
        wx[i] = 1f + LEAN_STRETCH * px
        wy[i] = 1f + LEAN_STRETCH * py
        wvx[i] = 0f
        wvy[i] = 0f
        awake = true
    }

    fun letGo(key: Any) {
        val i = indexOf(key)
        if (i < 0 || !leaning[i]) return
        leaning[i] = false
        awake = true
    }

    fun tuned(spring: QsMotionSpring): QsMotionSpring =
        QsMotionSpring(followerDamping(spring.dampingRatio), spring.frequency * speed)

    fun step(
        dt: Float,
        open: Float,
        expand: Float,
        tracking: Boolean,
        pagePosition: Float = 0f,
        over: Float = 0f,
        immediate: Boolean = false,
    ) {
        val target = open.coerceIn(0f, 1f) + expand.coerceIn(0f, 1f)
        if (!primed || abs(target - lastTarget) > JUMP) reset(target)
        if (expand > 0f) inB = true
        flying = flight != FLIGHT_NONE || (expand > 0f && expand < 1f)
        val through = immediate || (expand > 0f && open < THROUGH)
        val frame = min(dt, MAX_FRAME)
        if (abs(target - lastTarget) > 1e-5f) {
            heading = sign(target - lastTarget)
            still = 0f
            landed = false
        } else {
            still += frame
        }
        page = pagePosition
        val from = lastTarget
        lastTarget = target
        val settle = settleK > 0f && !tracking
        val sk = if (heading < 0f) leaveK else settleK
        val sc = if (heading < 0f) leaveC else settleC
        val stop =
            when {
                !settle || still > STILL || target == 0f || target == 1f || target == 2f -> target
                heading > 0f -> if (!through && target < 1f && expand <= 0f) 1f else 2f
                else -> if (!through && target > 1f) 1f else 0f
            }
        val start = x
        var done = 0f
        while (frame - done > 1e-6f) {
            val h = min(STEP, frame - done)
            done += h
            time += h
            if (settle) {
                v += (sk * (stop - x) - sc * v) * h
                x += v * h
                if (stop == target && abs(x - stop) < REST_X && abs(v) < REST_V) {
                    x = stop
                    v = 0f
                }
                offset = x - target
            } else {
                offset *= exp(-h / CATCH_UP)
                if (abs(offset) < REST_X) offset = 0f
                x = from + (target - from) * (done / frame) + offset
            }
            if (tracking || !spec.stretch) {
                stretch = if (spec.stretch) over else 0f
                stretchV = 0f
            } else {
                stretchV += (STRETCH_K * (over - stretch) - STRETCH_C * stretchV) * h
                stretch += stretchV * h
            }
            for (i in 0 until count) {
                if (k[i] == 0f) {
                    fx[i] = x
                    fv[i] = 0f
                } else {
                    var a = k[i] * (x - fx[i]) - c[i] * fv[i]
                    if (couple > 0f) for (j in near[i]) a += couple * (fx[j] - fx[i])
                    fv[i] += a * h
                }
                pv[i] += (pk[i] * (pt[i] - ps[i]) - pc[i] * pv[i]) * h
                ps[i] += pv[i] * h
                nvx[i] += (-NUDGE_K * nx[i] - NUDGE_C * nvx[i]) * h
                nx[i] += nvx[i] * h
                nvy[i] += (-NUDGE_K * ny[i] - NUDGE_C * nvy[i]) * h
                ny[i] += nvy[i] * h
                if (spec.origin && !leaning[i]) {
                    lvx[i] += (-leanK * lx[i] - leanC * lvx[i]) * h
                    lx[i] += lvx[i] * h
                    lvy[i] += (-leanK * ly[i] - leanC * lvy[i]) * h
                    ly[i] += lvy[i] * h
                    wvx[i] += (warpK * (1f - wx[i]) - warpC * wvx[i]) * h
                    wx[i] += wvx[i] * h
                    wvy[i] += (warpK * (1f - wy[i]) - warpC * wvy[i]) * h
                    wy[i] += wvy[i] * h
                }
            }
            for (i in 0 until count) if (k[i] != 0f) fx[i] += fv[i] * h
            val jelly = pages == QsMotionPages.JELLY
            for (r in rowPage.indices) {
                if (!jelly) {
                    rowPage[r] = page
                    rowPageV[r] = 0f
                } else {
                    val t = if (rowPage.size > 1) r / (rowPage.size - 1f) else 0f
                    val w = omega(lerp(.20f, .40f, t))
                    val damping = 2f * followerDamping(.44f) * w
                    rowPageV[r] += (w * w * (page - rowPage[r]) - damping * rowPageV[r]) * h
                    rowPage[r] += rowPageV[r] * h
                }
            }
        }
        if (!settle && frame > 0f) v = (x - start) / frame
        if (!inB || (expand <= 0f && x <= 1f + REST_X)) inB = expand > 0f
        if (!landed && !tracking && abs(x - target) < .03f && (target == 1f || target == 2f)) {
            landed = true
            if (spec.ripple) {
                val y = if (target == 2f) qqsBottom() else 0f
                ripple(time, finger * width, y, 1f)
                ripple(time + .17f, finger * width, y, .55f)
            }
        }
        while (ripples > 0 && time > rippleEnd[0]) dropRipple()
        if (spec.origin) delays(frame)
        awake = busy(target, over)
        if (!awake) settleAll(over)
        compute()
    }

    private fun settleAll(over: Float) {
        v = 0f
        stretch = if (spec.stretch) over else 0f
        stretchV = 0f
        for (i in 0 until count) {
            fx[i] = x
            fv[i] = 0f
            ps[i] = pt[i]
            pv[i] = 0f
            nx[i] = 0f
            ny[i] = 0f
            nvx[i] = 0f
            nvy[i] = 0f
            if (!leaning[i]) {
                lx[i] = 0f
                ly[i] = 0f
                lvx[i] = 0f
                lvy[i] = 0f
                wx[i] = 1f
                wy[i] = 1f
                wvx[i] = 0f
                wvy[i] = 0f
            }
        }
        for (r in rowPage.indices) {
            rowPage[r] = page
            rowPageV[r] = 0f
        }
        if (spec.origin) hold()
    }

    private fun busy(target: Float, over: Float): Boolean {
        if (x != target || ripples > 0) return true
        if (spec.origin) for (i in 0 until count) if (abs(lateX[i] - x) > REST_X) return true
        val stretched = if (spec.stretch) over else 0f
        if (abs(stretch - stretched) > .001f || abs(stretchV) > .01f) return true
        for (i in 0 until count) {
            if (k[i] != 0f && (abs(fx[i] - x) > REST_X || abs(fv[i]) > REST_V)) return true
            if (abs(ps[i] - pt[i]) > .002f || abs(pv[i]) > .02f) return true
            if (abs(nx[i]) + abs(ny[i]) > .05f || abs(nvx[i]) + abs(nvy[i]) > .5f) return true
            if (spec.origin && swaying(i)) return true
        }
        for (r in rowPage.indices) {
            if (abs(rowPage[r] - page) > REST_PAGE || abs(rowPageV[r]) > REST_PAGE_V) return true
        }
        return false
    }

    private fun swaying(i: Int): Boolean =
        !leaning[i] &&
            (abs(lx[i]) + abs(ly[i]) > .05f ||
                abs(lvx[i]) + abs(lvy[i]) > .5f ||
                abs(wx[i] - 1f) + abs(wy[i] - 1f) > .0005f ||
                abs(wvx[i]) + abs(wvy[i]) > .005f)

    private fun compute() {
        val feel = spec.feel
        val opening = !inB
        val qa = phase(true, x)
        val qb = phase(false, x)
        val wa =
            if (opening || x <= 1.02f) 1f else lerp(1f, -feel.tug, smooth((x - 1.02f) / .25f))
        val wb = if (inB) smooth((x - 1f) / .25f) else 0f
        val span = 1f - spread
        val amp = feel.amp * unit
        val pagePitch = width + PAGE_GAP * unit
        for (i in 0 until count) {
            val a = phaseA[i]
            val q = if (spec.origin) phase(a, lateX[i]) else if (a) qa else qb
            val e = (min((min(q, 1f) - d[i]) / span, 1f) + max(0f, q - 1f)).coerceIn(0f, 1.4f)
            tx[i] = 0f
            ty[i] = 0f
            sx[i] = 1f
            sy[i] = 1f
            rx[i] = 0f
            rz[i] = 0f
            alpha[i] = 1f
            glow[i] = 0f
            lag[i] = 0f
            val shape = shapeOf(i)
            shape(shape, i, e)
            if (k[i] != 0f) {
                val w = (if (a) wa else wb) * smooth(e * 1.6f) * (if (slider[i]) .5f else 1f)
                val dev = (fx[i] - x) * w
                val dv = (fv[i] - v) * w
                lag[i] = dev
                when (shape) {
                    QsMotionShape.RISE -> sy[i] *= (1f + dev * .95f).coerceIn(.55f, 1.3f)
                    QsMotionShape.FLIP -> rx[i] += (dev * 150f).coerceIn(-40f, 40f)
                    QsMotionShape.DEAL -> {
                        rz[i] += (if (i % 2 == 1) 1f else -1f) * dev * 45f
                        ty[i] += dev * amp * .5f
                    }
                    else -> {
                        ty[i] += dev * amp
                        if (feel.squash > 0f) {
                            val st =
                                ((abs(dv) * .028f).coerceIn(0f, .12f) -
                                    (abs(dev) * .35f).coerceIn(0f, .07f)) * feel.squash
                            sy[i] *= 1f + st
                            sx[i] *= 1f - st * .5f
                        }
                    }
                }
                if (dev < 0f) alpha[i] *= (1f + dev * 2.2f).coerceIn(0f, 1f)
            }
            if (!slider[i]) {
                val p = ps[i]
                when (touch) {
                    QsMotionTouch.SINK -> scale(i, 1f - .08f * p)
                    QsMotionTouch.JELLY -> {
                        sx[i] *= 1f + .06f * p
                        sy[i] *= 1f - .10f * p
                    }
                    QsMotionTouch.POP -> scale(i, 1f - .06f * p)
                    else -> if (spec.origin) scale(i, 1f + grow[i] * p)
                }
                if (spec.origin) {
                    tx[i] += lx[i]
                    ty[i] += ly[i]
                    val q = wx[i] / wy[i]
                    sx[i] *= q
                    sy[i] /= q
                }
                val r = rowOf[i]
                if (r < rowPage.size) tx[i] += (page - rowPage[r]) * pagePitch
                tx[i] += nx[i]
                ty[i] += ny[i]
                for (n in 0 until ripples) {
                    val tau =
                        time - rippleT[n] -
                            hypot(cx[i] - rippleX[n], cy[i] - rippleY[n]) / (RIPPLE_SPEED * unit)
                    if (tau > 0f && tau < RIPPLE_LIFE) {
                        val b =
                            rippleAmp[n] * sin(PI.toFloat() * tau / .26f) * exp(-tau / .15f)
                        scale(i, 1f + .075f * b)
                        glow[i] += max(0f, b)
                    }
                }
            }
            layer[i] =
                flight != FLIGHT_ALL && !slider[i] && alpha[i] > 0f && !(a && flying) &&
                    (glow[i] > 0f || alpha[i] < 1f || tx[i] != 0f || ty[i] != 0f ||
                        sx[i] != 1f || sy[i] != 1f || rx[i] != 0f || rz[i] != 0f)
        }
        sheetScaleY = 1f + stretch * .5f
    }

    private fun shape(shape: QsMotionShape, i: Int, e: Float) {
        val e1 = min(e, 1f)
        val u = unit
        when (shape) {
            QsMotionShape.FADE -> alpha[i] = e1
            QsMotionShape.SQUISH -> {
                sy[i] = .1f + .9f * e1
                ty[i] = -(1f - e1) * (max(0f, top[i]) * .9f + 18f * u)
                alpha[i] = (e * 1.5f).coerceIn(0f, 1f)
            }
            QsMotionShape.SLIDE -> {
                ty[i] = -(1f - e) * 30f * u
                sy[i] = .72f + .28f * min(e, 1.25f)
                alpha[i] = (e * 2.6f).coerceIn(0f, 1f)
            }
            QsMotionShape.DROP -> {
                if (pull) tx[i] = (finger * width - cx[i]) * (1f - e1) * .1f
                ty[i] = -(1f - e) * (58f + rn[i] * 26f) * u
                scale(i, .9f + .1f * e1)
                alpha[i] = (e * 3f).coerceIn(0f, 1f)
            }
            QsMotionShape.ZOOM -> {
                if (pull) tx[i] = (finger * width - cx[i]) * (1f - e1) * .18f
                scale(i, .86f + .14f * e)
                ty[i] = -(1f - e) * 16f * u
                alpha[i] = (e * 2.2f).coerceIn(0f, 1f)
            }
            QsMotionShape.UNFOLD -> {
                ty[i] = -(1f - e) * pitchY * .9f
                scale(i, .9f + .1f * min(e, 1.1f))
                alpha[i] = (e * 2f).coerceIn(0f, 1f)
            }
            QsMotionShape.RISE -> {
                sy[i] = max(.12f, if (e > 1f) 1f + (e - 1f) * .35f else e)
                alpha[i] = (e * 3.2f).coerceIn(0f, 1f)
            }
            QsMotionShape.FLIP -> {
                rx[i] = -88f * (1f - e)
                alpha[i] = (e * 7f).coerceIn(0f, 1f)
            }
            QsMotionShape.DEAL -> {
                val t = 1f - (1f - e1).pow(3)
                val away = 1f - t
                val pop = if (e > 1f) (e - 1f) * .35f else 0f
                val deck =
                    if (pull) (finger * width).coerceIn(36f * u, max(36f * u, width - 36f * u))
                    else width / 2f
                tx[i] = (deck - cx[i]) * away
                ty[i] = (-DECK_ABOVE * u - cy[i]) * away
                rz[i] = (if (i % 2 == 1) 10f else -10f) * (1f + (i % 3) * .25f) * away
                scale(i, .5f + .5f * t + pop)
                alpha[i] = (e * 5f).coerceIn(0f, 1f)
            }
            QsMotionShape.ORIGIN -> {
                ty[i] = -(1f - e) * ORIGIN_RISE * u
                scale(i, ORIGIN_SCALE + (1f - ORIGIN_SCALE) * e1)
                alpha[i] = 1f - (1f - e1).pow(3)
            }
        }
    }

    private fun scale(i: Int, s: Float) {
        sx[i] *= s
        sy[i] *= s
    }

    private fun liquid(i: Int, down: Boolean) {
        val spring = if (down) ORIGIN_PRESS else ORIGIN_RELEASE
        val w = spring.frequency * speed
        pk[i] = w * w
        pc[i] = 2f * followerDamping(spring.dampingRatio) * w
        pt[i] = if (down) 1f else 0f
        if (down) pv[i] += ORIGIN_PRESS_SPEED
        awake = true
    }

    private fun phase(a: Boolean, at: Float): Float =
        when {
            a -> if (!inB && at > 1f) min(at, 1.3f) else at.coerceIn(0f, 1f)
            inB -> (at - 1f).coerceIn(0f, if (spec.stretch) 1f else 1.3f)
            else -> 0f
        }

    private fun stagger(i: Int): Float =
        STAGGER * if (heading < 0f) min(rank[i], STAGGER_LEAVING) else rank[i]

    private fun hold() {
        pastX.fill(x)
        pastDt.fill(0f)
        for (i in 0 until count) {
            wait[i] = stagger(i)
            lateX[i] = x
        }
    }

    private fun delays(frame: Float) {
        if (frame > 0f) {
            pastAt = (pastAt + 1) % PAST
            pastX[pastAt] = x
            pastDt[pastAt] = frame
        }
        for (i in 0 until count) {
            wait[i] += (stagger(i) - wait[i]).coerceIn(-frame, frame)
            lateX[i] = ago(wait[i])
        }
    }

    private fun ago(delay: Float): Float {
        if (delay <= 0f) return x
        var j = pastAt
        var back = 0f
        repeat(PAST - 1) {
            val dt = pastDt[j]
            val before = (j + PAST - 1) % PAST
            if (back + dt >= delay) {
                return pastX[j] + (pastX[before] - pastX[j]) * ((delay - back) / dt)
            }
            back += dt
            j = before
        }
        return pastX[j]
    }

    private fun shapeOf(i: Int): QsMotionShape =
        when {
            i < 0 || i >= count -> spec.shape
            slider[i] -> spec.shapeA.flatForSlider
            phaseA[i] -> spec.shapeA
            else -> spec.shape
        }

    private fun ripple(t: Float, x: Float, y: Float, amp: Float) {
        if (ripples == MAX_RIPPLES) dropRipple()
        var far = 0f
        for (i in 0 until count) far = max(far, hypot(cx[i] - x, cy[i] - y))
        rippleT[ripples] = t
        rippleX[ripples] = x
        rippleY[ripples] = y
        rippleAmp[ripples] = amp
        rippleEnd[ripples] = t + far / (RIPPLE_SPEED * max(unit, .01f)) + RIPPLE_LIFE
        ripples++
    }

    private fun dropRipple() {
        for (n in 1 until ripples) {
            rippleT[n - 1] = rippleT[n]
            rippleX[n - 1] = rippleX[n]
            rippleY[n - 1] = rippleY[n]
            rippleAmp[n - 1] = rippleAmp[n]
            rippleEnd[n - 1] = rippleEnd[n]
        }
        ripples--
    }

    private fun qqsBottom(): Float {
        var rows = 0
        for (t in tiles) if (t.page == 0 && t.key in qqs) rows = max(rows, t.row + t.rows)
        return rows * pitchY
    }

    private fun omega(response: Float): Float = 2f * PI.toFloat() / (response / speed)

    private fun followerDamping(z: Float): Float = (z * (1.5f - bounce)).coerceIn(.2f, 1.3f)

    private fun settleDamping(z: Float, w: Float): Float =
        2f * (z * (1.25f - .5f * bounce)).coerceIn(.45f, 1.2f) * w

    private fun rebuild() {
        val n = tiles.size + if (hasSlider) 1 else 0
        val old = HashMap<Any, Float>()
        for (i in 0 until count) keys[i]?.let { old[it] = ps[i] }
        count = n
        keys = arrayOfNulls(n)
        index.clear()
        pageOf = IntArray(n)
        rowOf = IntArray(n)
        colOf = IntArray(n)
        phaseA = BooleanArray(n)
        slider = BooleanArray(n)
        cn = FloatArray(n)
        rn = FloatArray(n)
        kn = FloatArray(n)
        kp = FloatArray(n)
        fd = FloatArray(n)
        dx = FloatArray(n)
        cx = FloatArray(n)
        cy = FloatArray(n)
        top = FloatArray(n)
        rank = FloatArray(n)
        wait = FloatArray(n)
        lateX = FloatArray(n) { x }
        grow = FloatArray(n)
        fx = FloatArray(n) { x }
        fv = FloatArray(n)
        k = FloatArray(n)
        c = FloatArray(n)
        d = FloatArray(n)
        ps = FloatArray(n)
        pv = FloatArray(n)
        pt = FloatArray(n)
        pk = FloatArray(n) { 1000f }
        pc = FloatArray(n) { 60f }
        nx = FloatArray(n)
        ny = FloatArray(n)
        nvx = FloatArray(n)
        nvy = FloatArray(n)
        leaning = BooleanArray(n)
        lx = FloatArray(n)
        ly = FloatArray(n)
        lvx = FloatArray(n)
        lvy = FloatArray(n)
        wx = FloatArray(n) { 1f }
        wy = FloatArray(n) { 1f }
        wvx = FloatArray(n)
        wvy = FloatArray(n)
        tx = FloatArray(n)
        ty = FloatArray(n)
        sx = FloatArray(n) { 1f }
        sy = FloatArray(n) { 1f }
        rx = FloatArray(n)
        rz = FloatArray(n)
        alpha = FloatArray(n) { 1f }
        glow = FloatArray(n)
        lag = FloatArray(n)
        layer = BooleanArray(n)

        gridRows = 1
        for (t in tiles) gridRows = max(gridRows, t.row + t.rows)
        rowPage = FloatArray(gridRows) { page }
        rowPageV = FloatArray(gridRows)

        val firstRow = HashMap<Int, Int>()
        val lastRow = HashMap<Int, Int>()
        tiles.forEachIndexed { i, t ->
            keys[i] = t.key
            index[t.key] = i
            pageOf[i] = t.page
            rowOf[i] = t.row
            grow[i] =
                when {
                    t.columns * t.rows == 1 -> ORIGIN_GROW[0]
                    t.columns * t.rows == 2 -> ORIGIN_GROW[1]
                    t.columns == 2 && t.rows == 2 -> ORIGIN_GROW[2]
                    else -> ORIGIN_GROW[3]
                }
            phaseA[i] = t.page == 0 && t.key in qqs
            val group = t.page * 2 + if (phaseA[i]) 0 else 1
            firstRow[group] = min(firstRow[group] ?: t.row, t.row)
            lastRow[group] = max(lastRow[group] ?: 0, t.row + t.rows)
            colOf[i] =
                (t.column + (t.columns - 1) / 2f - .01f + .5f).toInt().coerceIn(0, gridColumns - 1)
            cn[i] =
                if (gridColumns > 1) (t.column + (t.columns - 1) / 2f) / (gridColumns - 1) else .5f
        }
        val groups = HashMap<Int, MutableList<Int>>()
        tiles.forEachIndexed { i, t ->
            val group = t.page * 2 + if (phaseA[i]) 0 else 1
            val rows = (lastRow[group] ?: 1) - (firstRow[group] ?: 0)
            rn[i] =
                if (rows > 1) {
                    ((t.row - (firstRow[group] ?: 0) + (t.rows - 1) / 2f) / (rows - 1))
                        .coerceIn(0f, 1f)
                } else {
                    0f
                }
            rank[i] = (t.row - (firstRow[group] ?: 0) + 1).toFloat()
            groups.getOrPut(group) { ArrayList() }.add(i)
        }
        for (list in groups.values) {
            list.sortWith(compareBy({ tiles[it].row }, { tiles[it].column }))
            list.forEachIndexed { order, i ->
                kn[i] = if (list.size > 1) order / (list.size - 1f) else 0f
            }
        }
        near =
            Array(n) { i ->
                if (i >= tiles.size) {
                    IntArray(0)
                } else {
                    val a = tiles[i]
                    val out = ArrayList<Int>()
                    tiles.forEachIndexed { j, b ->
                        if (j != i && a.page == b.page) {
                            val ox = abs((a.column + a.columns / 2f) - (b.column + b.columns / 2f))
                            val oy = abs((a.row + a.rows / 2f) - (b.row + b.rows / 2f))
                            if (
                                ox < (a.columns + b.columns) / 2f + .5f &&
                                    oy < (a.rows + b.rows) / 2f + .5f
                            ) {
                                out.add(j)
                            }
                        }
                    }
                    out.toIntArray()
                }
            }
        if (hasSlider) {
            val i = n - 1
            keys[i] = SLIDER
            index[SLIDER] = i
            slider[i] = true
            phaseA[i] = true
            pageOf[i] = -1
            cn[i] = .5f
            colOf[i] = min(1, gridColumns - 1)
        }
        for (i in 0 until n) keys[i]?.let { key -> old[key]?.let { ps[i] = it } }
        for (i in 0 until n) wait[i] = stagger(i)
        positions()
    }

    private fun positions() {
        tiles.forEachIndexed { i, t ->
            cx[i] = t.column * pitchX + (t.columns * pitchX - gapX) / 2f
            cy[i] = t.row * pitchY + (t.rows * pitchY - gapY) / 2f
            top[i] = t.row * pitchY
        }
        if (hasSlider && count > 0) {
            val i = count - 1
            cx[i] = width / 2f
            cy[i] = sliderY + sliderH / 2f
            top[i] = sliderY
        }
        fingerMaps()
        params()
    }

    private fun fingerMaps() {
        val span = max(finger, 1f - finger).let { if (it > 0f) it else 1f }
        var far = 0f
        for (i in 0 until count) {
            dx[i] = abs(cn[i] - finger) / span
            fd[i] = hypot(cn[i] - finger, rn[i] * .8f)
            far = max(far, fd[i])
        }
        for (i in 0 until count) fd[i] = if (far > 0f) fd[i] / far else 0f
        val groups = HashMap<Int, MutableList<Int>>()
        for (i in tiles.indices) {
            groups.getOrPut(pageOf[i] * 2 + if (phaseA[i]) 0 else 1) { ArrayList() }.add(i)
        }
        for (list in groups.values) {
            list.sortBy { rn[it] * 1.3f + dx[it] }
            list.forEachIndexed { order, i ->
                kp[i] = if (list.size > 1) order / (list.size - 1f) else 0f
            }
        }
    }

    private fun params() {
        val feel = spec.feel
        val order = spec.order
        val pulled = pull && !spec.stock
        spread = order.spread
        couple = feel.couple * speed * speed
        if (spec.origin) {
            val w = ORIGIN_OPEN.frequency * speed
            val l = ORIGIN_CLOSE.frequency * speed
            settleK = w * w
            settleC = settleDamping(ORIGIN_OPEN.dampingRatio, w)
            leaveK = l * l
            leaveC = settleDamping(ORIGIN_CLOSE.dampingRatio, l)
            val move = tuned(ORIGIN_LEAN_MOVE)
            val warp = tuned(ORIGIN_LEAN_WARP)
            leanK = move.stiffness
            leanC = move.damping
            warpK = warp.stiffness
            warpC = warp.damping
        } else if (feel.settleR > 0f && !spec.stock) {
            val w = omega(feel.settleR)
            settleK = w * w
            settleC = settleDamping(feel.settleZ, w)
            leaveK = settleK
            leaveC = settleC
        } else {
            settleK = 0f
            settleC = 0f
            leaveK = 0f
            leaveC = 0f
        }
        for (i in 0 until count) {
            d[i] =
                if (slider[i]) {
                    0f
                } else {
                    spread *
                        when (order) {
                            QsMotionOrder.TOGETHER -> 0f
                            QsMotionOrder.ROWS -> if (pulled) rn[i] * .7f + dx[i] * .3f else rn[i]
                            QsMotionOrder.COLS -> if (pulled) dx[i] else cn[i]
                            QsMotionOrder.DIAG -> rn[i] * .6f + (if (pulled) dx[i] else cn[i]) * .4f
                            QsMotionOrder.DEAL -> if (pulled) kp[i] else kn[i]
                            QsMotionOrder.FINGER -> fd[i]
                            QsMotionOrder.BARS -> if (pulled) dx[i] else BAR_ORDER[colOf[i] % 4]
                        }
                }
            val follow = feel.follow
            if (follow == null || spec.stock) {
                k[i] = 0f
                c[i] = 0f
                continue
            }
            val row = if (gridRows > 1) (rowOf[i] / (gridRows - 1f)).coerceIn(0f, 1f) else 0f
            val t =
                when (follow) {
                    QsMotionFollow.ROW -> if (pulled) row * .7f + dx[i] * .3f else row
                    QsMotionFollow.FINGER -> fd[i]
                    else -> 0f
                }
            val response =
                if (follow == QsMotionFollow.COL) {
                    if (pulled) lerp(BAR_FAST, BAR_SLOW, dx[i]) else BAR_RESPONSE[colOf[i] % 4]
                } else {
                    lerp(feel.r0, feel.r1, t)
                }
            val w = omega(response)
            k[i] = w * w
            c[i] = 2f * followerDamping(lerp(feel.z0, feel.z1, t)) * w
        }
    }

    companion object {
        val SLIDER = Any()
        const val FLIGHT_NONE = 0
        const val FLIGHT_SHARED = 1
        const val FLIGHT_ALL = 2

        fun friction(x: Float, limit: Float): Float {
            if (limit == 0f) return 0f
            val t = min(abs(x) / limit, 1f)
            return sign(x) * limit * (t - t * t + t * t * t / 3f)
        }

        fun stretch(pull: Float, height: Float, unit: Float): Float =
            if (height <= 0f) 0f
            else min(MAX_STRETCH, 1.2f * friction(pull, STRETCH_LIMIT * unit) / height)

        fun damped(distance: Float): Float = 1f - exp(-abs(distance) / LIQUID_REACH)

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        private fun smooth(t: Float): Float {
            val u = t.coerceIn(0f, 1f)
            return u * u * (3f - 2f * u)
        }

        private const val STEP = 1f / 240f
        private const val MAX_FRAME = .05f
        private const val REST_X = .002f
        private const val REST_V = .04f
        private const val REST_PAGE = .0005f
        private const val REST_PAGE_V = .012f
        private const val JUMP = .6f
        private const val THROUGH = .98f
        private const val RIPPLE_SPEED = 1500f
        private const val RIPPLE_LIFE = .6f
        private const val MAX_STRETCH = .4f
        private const val STRETCH_LIMIT = 570f
        private const val STILL = .12f
        private const val CATCH_UP = .04f
        private const val NUDGE_K = 900f
        private const val NUDGE_C = 30f
        private const val PAGE_GAP = 16f
        private const val DECK_ABOVE = 86f
        private const val MAX_RIPPLES = 4
        private const val BAR_FAST = .28f
        private const val BAR_SLOW = .46f
        private val BAR_ORDER = floatArrayOf(0f, .7f, .3f, 1f)
        private val BAR_RESPONSE = floatArrayOf(.34f, .46f, .28f, .40f)
        private val STRETCH_K = (2f * PI.toFloat() / .4f).let { it * it }
        private val STRETCH_C = 2f * .7f * (2f * PI.toFloat() / .4f)
        private const val PAST = 96
        private const val STAGGER = .01f
        private const val STAGGER_LEAVING = 8f
        private const val ORIGIN_RISE = 30f
        private const val ORIGIN_SCALE = .75f
        private val ORIGIN_OPEN = QsMotionSpring.of(.6f, .3f)
        private val ORIGIN_CLOSE = QsMotionSpring.of(.5f, 0f)
        private val ORIGIN_PRESS = QsMotionSpring.of(.3f, 0f)
        private val ORIGIN_RELEASE = QsMotionSpring.of(.8f, 1f)
        private const val ORIGIN_PRESS_SPEED = 20f
        private val ORIGIN_GROW = floatArrayOf(.10f, .08f, .05f, .02f)
        private const val LIQUID_REACH = 600f
        private const val LEAN_X = 20f
        private const val LEAN_Y = 18f
        private const val LEAN_STRETCH = .15f
        private val ORIGIN_LEAN_MOVE = QsMotionSpring.of(.5f, .8f)
        private val ORIGIN_LEAN_WARP = QsMotionSpring.of(1f, 1.2f)
    }
}
