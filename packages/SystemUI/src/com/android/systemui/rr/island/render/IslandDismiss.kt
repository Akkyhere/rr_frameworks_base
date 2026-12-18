/*
 * SPDX-FileCopyrightText: eddro22
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * How a card looks as it's sent off: pulled into the camera, flipped, spun, burnt away or bounced
 * off. [drag] follows the finger; [send], then [step], runs the rest. Offsets are in pixels.
 */
class IslandDismiss(private val density: Float) {
    private val pose = REST.clone()
    private val from = REST.clone()
    private val to = REST.clone()
    private var width = 0f
    private var fade = 1f
    private var leaning = false

    var style = THROW
        private set
    /** Where it's heading: -1 left, 1 right. */
    var dir = 1f
        private set
    /** 0..1 of the way through [step]'s run. */
    var progress = 0f
        private set
    var alpha = 1f
        private set
    /** How much of what's inside the card still shows. */
    var inner = 1f
        private set

    val dx get() = pose[DX]
    val dy get() = pose[DY]
    val scaleX get() = pose[SX]
    val scaleY get() = pose[SY]
    /** Degrees about the middle, and about the upright axis. */
    val turn get() = pose[TURN]
    val flip get() = pose[FLIP_BY]
    /** How much has burnt away. */
    val gone get() = pose[GONE]

    val resting get() = pose.contentEquals(REST)
    /** How long [step] runs, in ms. */
    val duration get() = MS[style]

    fun rest() {
        REST.copyInto(pose)
        alpha = 1f
        inner = 1f
        progress = 0f
    }

    /**
     * The card is [dx] from its place, under a finger or on its way back. A throw leans [tilt], and
     * fades out once it's [thrown].
     */
    fun drag(style: Int, dx: Float, width: Float, tilt: Float, thrown: Boolean = false) {
        rest()
        this.style = style
        this.width = max(1f, width)
        val f = (dx / this.width).coerceIn(-1f, 1f)
        val far = abs(f)
        dir = if (dx < 0f) -1f else 1f
        pose[DX] = dx
        when (style) {
            THROW -> pose[TURN] = tilt * f
            CAMERA -> scale(max(0.82f, 1f - 0.16f * far))
            FLIP -> pose[FLIP_BY] = 26f * f
            VORTEX -> pose[TURN] = 10f * f
            VAPOR -> {
                scale(1f + 0.03f * far, 1f - 0.1f * far)
                pose[GONE] = 0.42f * far
            }
        }
        alpha = if (thrown) 1f - 0.92f * min(1f, far / 0.95f) else (1f - 0.55f * far).coerceIn(0.25f, 1f)
    }

    /** Lets go towards [dir] from wherever it is; Vortex ends [spin] degrees round. */
    fun send(style: Int, dir: Float, spin: Float) {
        this.style = style
        this.dir = dir
        pose.copyInto(from)
        REST.copyInto(to)
        fade = alpha
        leaning = style == BOUNCE
        val x = from[DX]
        when (style) {
            CAMERA -> {
                from.copyInto(to)
                to[DX] = 0f
            }
            FLIP -> aim(x + dir * 130f * density, 0f, 0.84f, 0.84f).also { to[FLIP_BY] = dir * 86f }
            VORTEX -> aim(x + dir * 165f * density, -34f * density, 0.12f, 0.12f)
                .also { to[TURN] = dir * spin }
            VAPOR -> aim(x + dir * 56f * density, -22f * density, 1.03f, 0.72f).also { to[GONE] = 1f }
            BOUNCE -> aim(x - dir * 20f * density, 0f, 1.035f, 1.035f)
        }
        step(0f)
    }

    /** Moves on to [t] ms after [send]. */
    fun step(t: Float) {
        val k = (t / duration).coerceIn(0f, 1f)
        progress = k
        if (leaning && t >= LEAN_MS) {
            leaning = false
            to.copyInto(from)
            aim(dir * (width + 96f * density), 0f, 0.84f, 0.9f)
        }
        val e = when (style) {
            FLIP -> LEAVE.getInterpolation(k)
            VAPOR -> k
            BOUNCE -> if (leaning) {
                EASE.getInterpolation(t / LEAN_MS)
            } else {
                LEAVE.getInterpolation(((t - LEAN_MS) / (duration - LEAN_MS)).coerceIn(0f, 1f))
            }
            else -> EASE.getInterpolation(k)
        }
        for (i in pose.indices) pose[i] = from[i] + (to[i] - from[i]) * e
        if (style == CAMERA) {
            pose[NARROW] = smooth(0f, 0.82f, k)
            pose[LIFT] = smooth(0.12f, 1f, k)
            alpha = (fade + (1f - fade) * smooth(0f, 0.2f, k)) * (1f - smooth(0.82f, 1f, k))
            inner = 1f - smooth(0.05f, 0.55f, k)
        } else {
            alpha = fade * (1f - smooth(0f, 1f, (t - FADE_AT[style]) / FADE_MS[style]))
        }
    }

    /** A card that really burns holds its colour until it's nearly gone. */
    fun solidAlpha(): Float = if (gone > 0f) 1f - smooth(0.75f, 1f, gone) else alpha

    /**
     * Squeezes [box], a card with [corner], into the upright outline it has now, leaving [dx] and
     * [dy] out. [lens] is the camera, in the same place. Returns its corner.
     */
    fun outline(box: RectF, corner: Float, lens: RectF): Float {
        var bw = box.width() * scaleX
        var bh = box.height() * scaleY
        var top = box.top + (box.height() - bh) * PIVOT_Y
        var middle = box.centerX()
        var r = corner * min(1f, min(scaleX, scaleY))
        if (turn != 0f && style != THROW) r += (min(bw, bh) / 2f - r) * shrunk()
        bw *= cos(flip * PI.toFloat() / 180f)
        val narrow = pose[NARROW]
        val lift = pose[LIFT]
        if (narrow > 0f || lift > 0f) {
            middle += (lens.centerX() - middle) * narrow
            bw += (lens.width() - bw) * narrow
            bh += (lens.height() - bh) * lift
            top += (lens.top - top) * lift
            r += (lens.height() / 2f - r) * narrow
        }
        box.set(middle - bw / 2f, top, middle + bw / 2f, top + bh)
        return min(r, min(bw, bh) / 2f)
    }

    /** The corner of a card that really turns: [box] rounds off to a disc as it shrinks. */
    fun corner(box: RectF, corner: Float): Float =
        if (style == THROW) corner else corner + (min(box.width(), box.height()) / 2f - corner) * shrunk()

    /** Eats [gone] of what [c]'s layer holds inside [r], from the side it leaves behind. */
    fun burn(c: Canvas, r: RectF) {
        val s = Burn.shader
        s.setFloatUniform("at", r.left, r.top)
        s.setFloatUniform("span", max(1f, r.width()))
        s.setFloatUniform("side", dir)
        s.setFloatUniform("gone", gone)
        Burn.paint.shader = s
        c.drawRect(r, Burn.paint)
    }

    private fun shrunk(): Float = smooth(0.1f, 0.75f, 1f - min(scaleX, scaleY))

    private fun scale(x: Float, y: Float = x) {
        pose[SX] = x
        pose[SY] = y
    }

    private fun aim(x: Float, y: Float, sx: Float, sy: Float) {
        REST.copyInto(to)
        to[DX] = x
        to[DY] = y
        to[SX] = sx
        to[SY] = sy
    }

    private object Burn {
        val shader by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(SOURCE) }
        val paint = Paint().apply { blendMode = BlendMode.DST_IN }

        private const val SOURCE =
            """
            uniform float2 at;
            uniform float span;
            uniform float side;
            uniform float gone;

            float hash(float2 p) {
                float3 q = fract(p.xyx * 0.1031);
                q += dot(q, q.yzx + 33.33);
                return fract((q.x + q.y) * q.z);
            }

            float noise(float2 p) {
                float2 i = floor(p);
                float2 f = p - i;
                f = f * f * (3.0 - 2.0 * f);
                return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x),
                    mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), f.x), f.y);
            }

            half4 main(float2 p) {
                float2 u = (p - at) / span;
                float n = 0.55 * noise(u * 7.0) + 0.28 * noise(u * 15.0 + 40.0) +
                    0.17 * noise(u * 32.0 + 90.0);
                n = clamp((n - 0.17) / 0.72, 0.0, 1.0);
                float behind = side > 0.0 ? u.x : 1.0 - u.x;
                float edge = gone * 1.22;
                return half4(smoothstep(edge - 0.2, edge, n * 0.62 + behind * 0.38));
            }
            """
    }

    companion object {
        const val THROW = 0
        const val CAMERA = 1
        const val FLIP = 2
        const val VORTEX = 3
        const val VAPOR = 4
        const val BOUNCE = 5

        /** A card that really turns does so a quarter of the way down, this far from the eye. */
        const val PIVOT_Y = 0.25f
        const val EYE_DP = 900f

        const val GULP_MS = 340f

        private const val DX = 0
        private const val DY = 1
        private const val SX = 2
        private const val SY = 3
        private const val TURN = 4
        private const val FLIP_BY = 5
        private const val GONE = 6
        private const val NARROW = 7
        private const val LIFT = 8
        private val REST = floatArrayOf(0f, 0f, 1f, 1f, 0f, 0f, 0f, 0f, 0f)

        private val MS = floatArrayOf(280f, 320f, 250f, 270f, 420f, 270f)
        private val FADE_AT = floatArrayOf(0f, 60f, 40f, 60f, 140f, 110f)
        private val FADE_MS = floatArrayOf(280f, 250f, 210f, 210f, 280f, 160f)
        /** Bounce leans back this long before it goes. */
        private const val LEAN_MS = 90f

        private val EASE = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        private val LEAVE = PathInterpolator(0.4f, 0f, 1f, 1f)

        private fun smooth(a: Float, b: Float, x: Float): Float {
            val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /** The camera closing behind a card it took, [g] of the way: a ring off [lens] in [color]. */
        fun gulp(c: Canvas, lens: RectF, g: Float, color: Int, density: Float, paint: Paint) {
            val out = (9f * sin(PI.toFloat() * min(1f, 1.15f * g)) * (1f - 0.4f * g) - 2f) * density
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.4f * (1f - 0.6f * g) * density
            paint.color = IslandRenderer.withAlpha(color, 0.9f * (1f - g))
            val r = lens.height() / 2f + out
            c.drawRoundRect(lens.left - out, lens.top - out, lens.right + out, lens.bottom + out, r, r,
                paint)
        }
    }
}
