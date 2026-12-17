/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.edgelight

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.util.Log
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import com.android.internal.graphics.ColorUtils
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Draws one edge light moment: a pulse, a run up both sides, a double flash, a sweep or a lap. */
class EdgeMomentView(context: Context) : View(context) {

    enum class Kind { PULSE, RUN_UP, DOUBLE, SWEEP, LAP }

    var strokeWidthDp = 8
        set(value) {
            val clamped = value.coerceIn(2, 32)
            if (field == clamped) return
            field = clamped
            if (animator != null) invalidate()
        }

    private var kind = Kind.PULSE
    private var color = Color.WHITE
    private var prism = false
    private var progress = 0f
    private var animator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private val cornerRadius = try {
        resources.getDimension(
            resources.getIdentifier("rounded_corner_radius", "dimen", "android")
        )
    } catch (e: Exception) {
        32f * density
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val shaderPaint = Paint()
    private val path = Path()
    private val segment = Path()
    private val measure = PathMeasure()
    private val rect = RectF()
    private val inner = RectF()
    private val matrix = Matrix()
    private val point = FloatArray(2)
    private val hsv = floatArrayOf(0f, 1f, 1f)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val isPlaying: Boolean
        get() = animator?.isRunning == true

    /**
     * Plays [kind] in [color], or in the spectrum along the edge with [prism]. A pulse repeats
     * until [stop], or [pulses] times when that is set; the others end on their own.
     */
    fun play(
        kind: Kind,
        color: Int,
        prism: Boolean = false,
        pulses: Int = 0,
        onDone: () -> Unit,
    ) {
        animator?.cancel()
        setRequestedFrameRate(
            if (kind == Kind.PULSE) REQUESTED_FRAME_RATE_CATEGORY_LOW
            else REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        )
        this.kind = kind
        this.color = color or 0xFF000000.toInt()
        this.prism = prism
        progress = 0f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = when (kind) {
                Kind.PULSE -> PULSE_MS
                Kind.RUN_UP -> RUN_UP_MS
                Kind.DOUBLE -> DOUBLE_MS
                Kind.SWEEP -> SWEEP_MS
                Kind.LAP -> LAP_MS
            }
            interpolator = LinearInterpolator()
            if (kind == Kind.PULSE) {
                repeatCount = if (pulses > 0) pulses - 1 else ValueAnimator.INFINITE
            }
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) animator = null
                    if (!cancelled) onDone()
                }
            })
            start()
        }
    }

    fun stop() {
        val wasPlaying = animator != null || progress != 0f
        animator?.cancel()
        animator = null
        progress = 0f
        if (wasPlaying) invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }

    override fun onDraw(canvas: Canvas) {
        if (animator == null) return
        val stroke = strokeWidthDp * density
        if (drawShader(canvas, stroke)) return
        if (strokePaint.strokeWidth != stroke) {
            strokePaint.strokeWidth = stroke
            glowPaint.strokeWidth = stroke * 2f
            glowPaint.maskFilter = BlurMaskFilter(stroke * 2.5f, BlurMaskFilter.Blur.NORMAL)
        }
        val half = stroke / 2f
        rect.set(half, half, width - half, height - half)
        path.reset()
        path.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
        when (kind) {
            Kind.PULSE -> drawOutline(canvas, PULSE_MIN + (1f - PULSE_MIN) * wave(progress))
            Kind.DOUBLE -> drawOutline(canvas, doubleFlash(progress))
            Kind.SWEEP -> drawSweep(canvas)
            Kind.RUN_UP -> drawRunUp(canvas, half)
            Kind.LAP -> drawLap(canvas)
        }
    }

    private fun drawShader(canvas: Canvas, stroke: Float): Boolean {
        if (shaderFailed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            !canvas.isHardwareAccelerated) {
            return false
        }
        return try {
            val built = compiledShader ?: RuntimeShader(EdgeMomentShader.SOURCE).also {
                compiledShader = it
            }
            if (shaderPaint.shader !== built) {
                shaderPaint.shader = built
            }
            shade(canvas, built, stroke)
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Edge shader failed, drawing with paint", e)
            shaderFailed = true
            compiledShader = null
            shaderPaint.shader = null
            false
        }
    }

    private fun shade(canvas: Canvas, shader: RuntimeShader, stroke: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val half = stroke / 2f
        val sigma = stroke * GLOW_SIGMA
        val reach = half + sigma * GLOW_REACH
        var mode = EdgeMomentShader.OUTLINE
        var alpha = 1f
        var glow = GLOW_PEAK
        var hot = 0f
        var first = 0f
        var second = 0f
        var third = 0f
        when (kind) {
            Kind.PULSE -> alpha = PULSE_MIN + (1f - PULSE_MIN) * wave(progress)
            Kind.DOUBLE -> alpha = doubleFlash(progress)
            Kind.SWEEP -> {
                mode = EdgeMomentShader.SWEEP
                alpha = fadeAfter(SWEEP_TURN)
                first = 0.25f + EASE.getInterpolation((progress / SWEEP_TURN).coerceAtMost(1f))
            }
            Kind.RUN_UP -> {
                mode = EdgeMomentShader.RUN_UP
                alpha = fadeAfter(RUN_UP_GROW)
                first = h - h * RUN_UP_LENGTH *
                    EASE.getInterpolation((progress / RUN_UP_GROW).coerceAtMost(1f))
                second = RUN_UP_BASE / 255f
                if (first >= h) return
            }
            Kind.LAP -> {
                mode = EdgeMomentShader.LAP
                alpha = (progress / LAP_IN).coerceAtMost(1f)
                glow = LAP_GLOW
                hot = LAP_HOT
                first = lapHead(progress)
                second = LAP_TAIL
                third = LAP_LEAD
            }
        }
        if (alpha <= 0f) return
        shader.setFloatUniform("iSize", w, h)
        shader.setFloatUniform("iInset", half)
        shader.setFloatUniform("iRadius", cornerRadius)
        shader.setFloatUniform("iCore", half)
        shader.setFloatUniform("iSigma", sigma)
        shader.setFloatUniform("iGlow", glow)
        shader.setFloatUniform("iHot", hot)
        shader.setFloatUniform("iKind", mode)
        shader.setFloatUniform("iArgs", first, second, third, 0f)
        shader.setFloatUniform("iAlpha", alpha)
        shader.setFloatUniform("iPrism", if (prism) 1f else 0f)
        shader.setFloatUniform("iPhase", progress)
        shader.setColorUniform("iColor", color)
        if (kind == Kind.RUN_UP) {
            val top = max(first - reach, 0f)
            canvas.drawRect(0f, top, reach, h, shaderPaint)
            canvas.drawRect(w - reach, top, w, h, shaderPaint)
            return
        }
        rect.set(0f, 0f, w, h)
        inner.set(reach, reach, w - reach, h - reach)
        if (inner.isEmpty) {
            canvas.drawRect(rect, shaderPaint)
        } else {
            val radius = max(cornerRadius - sigma * GLOW_REACH, 0f)
            canvas.drawDoubleRoundRect(rect, 0f, 0f, inner, radius, radius, shaderPaint)
        }
    }

    private fun fadeAfter(start: Float) =
        if (progress <= start) 1f else 1f - (progress - start) / (1f - start)

    private fun lapHead(t: Float): Float {
        val smooth = t * t * (3f - 2f * t)
        return (1f + LAP_TAIL) * (t + (smooth - t) * LAP_EASE)
    }

    private fun spectral(position: Float): Int {
        val turns = position * PRISM_TURNS + progress
        hsv[0] = (turns - floor(turns)) * 360f
        return Color.HSVToColor(hsv)
    }

    private fun tint(position: Float) = if (prism) spectral(position) else color

    private fun drawOutline(canvas: Canvas, alpha: Float) {
        val shader = if (prism) {
            SweepGradient(
                width / 2f, height / 2f,
                IntArray(PRISM_STOPS + 1) { spectral(it / PRISM_STOPS.toFloat()) }, null,
            ).also {
                matrix.setRotate(-90f, width / 2f, height / 2f)
                it.setLocalMatrix(matrix)
            }
        } else {
            null
        }
        strokePaint.shader = shader
        glowPaint.shader = shader
        glowPaint.color = color
        glowPaint.alpha = (GLOW_ALPHA * alpha).toInt()
        strokePaint.color = color
        strokePaint.alpha = (255 * alpha).toInt()
        canvas.drawPath(path, glowPaint)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawSweep(canvas: Canvas) {
        // One turn starting at the bottom, then a quick fade.
        val turn = (progress / SWEEP_TURN).coerceAtMost(1f)
        val fade = fadeAfter(SWEEP_TURN)
        val angle = 90f + 360f * EASE.getInterpolation(turn)
        val shader = SweepGradient(
            width / 2f, height / 2f,
            intArrayOf(
                Color.TRANSPARENT, Color.TRANSPARENT, tint(angle / 360f + 0.17f), Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.7f, 0.92f, 1f),
        )
        matrix.setRotate(angle, width / 2f, height / 2f)
        shader.setLocalMatrix(matrix)
        strokePaint.shader = shader
        glowPaint.shader = shader
        strokePaint.alpha = (255 * fade).toInt()
        glowPaint.alpha = (GLOW_ALPHA * fade).toInt()
        canvas.drawPath(path, glowPaint)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawRunUp(canvas: Canvas, half: Float) {
        val grow = EASE.getInterpolation((progress / RUN_UP_GROW).coerceAtMost(1f))
        val fade = fadeAfter(RUN_UP_GROW)
        val bottom = height.toFloat()
        val tip = bottom - bottom * RUN_UP_LENGTH * grow
        if (tip >= bottom) return
        val shader = if (prism) {
            LinearGradient(
                0f, bottom, 0f, tip,
                IntArray(PRISM_STOPS + 1) {
                    val rise = it / PRISM_STOPS.toFloat()
                    ColorUtils.setAlphaComponent(
                        spectral(rise / PRISM_TURNS),
                        (RUN_UP_BASE + (255 - RUN_UP_BASE) * rise).toInt(),
                    )
                },
                null, Shader.TileMode.CLAMP,
            )
        } else {
            LinearGradient(
                0f, bottom, 0f, tip,
                ColorUtils.setAlphaComponent(color, RUN_UP_BASE), color, Shader.TileMode.CLAMP,
            )
        }
        strokePaint.shader = shader
        glowPaint.shader = shader
        strokePaint.alpha = (255 * fade).toInt()
        glowPaint.alpha = (GLOW_ALPHA * fade).toInt()
        for (x in floatArrayOf(half, width - half)) {
            canvas.drawLine(x, bottom, x, tip, glowPaint)
            canvas.drawLine(x, bottom, x, tip, strokePaint)
        }
    }

    private fun drawLap(canvas: Canvas) {
        val radius = min(cornerRadius, min(rect.width(), rect.height()) / 2f)
        val across = radius * 2f
        path.rewind()
        path.moveTo(rect.centerX(), rect.top)
        path.arcTo(rect.right - across, rect.top, rect.right, rect.top + across, -90f, 90f, false)
        path.arcTo(rect.right - across, rect.bottom - across, rect.right, rect.bottom, 0f, 90f, false)
        path.arcTo(rect.left, rect.bottom - across, rect.left + across, rect.bottom, 90f, 90f, false)
        path.arcTo(rect.left, rect.top, rect.left + across, rect.top + across, 180f, 90f, false)
        path.lineTo(rect.centerX(), rect.top)
        measure.setPath(path, false)
        val length = measure.length
        val head = lapHead(progress)
        val from = max(head - LAP_TAIL, 0f) * length
        val to = min(head, 1f) * length
        if (length <= 0f || to <= from) return
        segment.rewind()
        measure.getSegment(from, to, segment, true)
        val start = angleAt(from)
        val span = (((angleAt(to) - start) % 360f + 360f) % 360f / 360f).coerceIn(0.002f, 0.99f)
        val shader = SweepGradient(
            width / 2f, height / 2f,
            intArrayOf(
                Color.TRANSPARENT, tint(min(head, 1f)), Color.TRANSPARENT, Color.TRANSPARENT,
            ),
            floatArrayOf(0f, span, min(span + 0.004f, 1f), 1f),
        )
        matrix.setRotate(start, width / 2f, height / 2f)
        shader.setLocalMatrix(matrix)
        val fade = (progress / LAP_IN).coerceAtMost(1f)
        strokePaint.shader = shader
        glowPaint.shader = shader
        strokePaint.alpha = (255 * fade).toInt()
        glowPaint.alpha = (GLOW_ALPHA * fade).toInt()
        canvas.drawPath(segment, glowPaint)
        canvas.drawPath(segment, strokePaint)
    }

    private fun angleAt(distance: Float): Float {
        measure.getPosTan(distance, point, null)
        return Math.toDegrees(
            atan2((point[1] - height / 2f).toDouble(), (point[0] - width / 2f).toDouble())
        ).toFloat()
    }

    /** 0 to 1 and back once per cycle. */
    private fun wave(t: Float) = (1f - kotlin.math.cos(t * 2f * Math.PI.toFloat())) / 2f

    /** Two flashes in the first 60% of the run. */
    private fun doubleFlash(t: Float): Float {
        fun flash(start: Float): Float {
            val u = (t - start) / 0.2f
            return if (u < 0f || u > 1f) 0f else if (u < 0.5f) u * 2f else (1f - u) * 2f
        }
        return maxOf(flash(0f), flash(0.3f))
    }

    companion object {
        private const val TAG = "EdgeMomentView"
        private const val PULSE_MS = 1200L
        private const val PULSE_MIN = 0.25f
        private const val DOUBLE_MS = 2400L
        private const val SWEEP_MS = 1600L
        private const val SWEEP_TURN = 0.8f
        private const val RUN_UP_MS = 2400L
        private const val RUN_UP_GROW = 0.7f
        private const val RUN_UP_LENGTH = 0.92f
        private const val RUN_UP_BASE = 50
        private const val LAP_MS = 1200L
        private const val LAP_IN = 0.06f
        private const val LAP_TAIL = 0.34f
        private const val LAP_LEAD = 0.012f
        private const val LAP_EASE = 0.35f
        private const val LAP_GLOW = 0.5f
        private const val LAP_HOT = 0.6f
        private const val GLOW_ALPHA = 170
        private const val GLOW_SIGMA = 1.555f
        private const val GLOW_PEAK = 0.341f
        private const val GLOW_REACH = 3.2f
        private const val PRISM_TURNS = 2f
        private const val PRISM_STOPS = 12
        private val EASE = PathInterpolator(0.2f, 0.7f, 0.2f, 1f)
        private var shaderFailed = false
        private var compiledShader: RuntimeShader? = null
    }
}
