/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.rr.island.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import android.view.animation.PathInterpolator

class EdgeSweep @JvmOverloads constructor(density: Float = REF_DENSITY) {
    private val glow = createLayer(GLOW_CURVE, GLOW_CURVE_MIX, GLOW_SPREAD)
    private val line = createLayer(LINE_CURVE, LINE_CURVE_MIX, LINE_SPREAD)
    private var startTurn = 0.25f
    private var scale = (density / REF_DENSITY).coerceAtLeast(0.5f)

    fun setDensity(density: Float) {
        scale = (density / REF_DENSITY).coerceAtLeast(0.5f)
    }

    fun setStartAngle(turn: Float) {
        startTurn = turn
    }

    @JvmOverloads
    fun setProgress(progress: Float, alpha: Float = 1f) {
        val g = glow ?: return
        val l = line ?: return
        val a = alpha.coerceIn(0f, 1f)
        val s = scale
        val aa = ANTI_ALIAS * s
        val turn =
            if (progress < TRAVEL_END) startTurn + (1f - startTurn) * ease(progress / TRAVEL_END)
            else 1f

        val glowBand = GLOW_BAND * s
        val glowLevel =
            when {
                progress < RISE_END -> ease(progress / RISE_END)
                progress < HOLD_END -> 1f
                progress < TRAVEL_END -> 1f - ease((progress - HOLD_END) / (TRAVEL_END - HOLD_END))
                else -> 0f
            } * a
        g.set(turn, glowBand, glowBand, GLOW_NEAR_ALPHA * glowLevel, GLOW_FAR_ALPHA * glowLevel, aa)

        val lineInset = LINE_INSET * s
        val lineThin = LINE_THIN * s
        val lineGrowth = LINE_GROWTH * s
        val lineLevel =
            when {
                progress < RISE_END -> ease(progress / RISE_END)
                progress < HOLD_END -> 1f
                else -> 1f - ease((progress - HOLD_END) / (1f - HOLD_END))
            } * a
        val lineWidth =
            when {
                progress < RISE_END -> lineThin + ease(progress / RISE_END) * lineGrowth
                progress < HOLD_END -> lineThin + lineGrowth
                progress < NARROW_END ->
                    lineThin + lineGrowth -
                        ease((progress - HOLD_END) / (NARROW_END - HOLD_END)) * lineGrowth
                else -> lineThin
            }
        l.set(turn, lineInset, lineWidth, lineLevel, lineLevel, aa)
    }

    fun draw(canvas: Canvas, width: Int, height: Int, cornerRadius: Float, capsule: Boolean) {
        if (!canvas.isHardwareAccelerated || width <= 0 || height <= 0) return
        val g = glow ?: return
        val l = line ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        val r = cornerRadius.coerceIn(0f, minOf(w, h) * 0.5f)
        g.draw(canvas, w, h, r, capsule)
        l.draw(canvas, w, h, r, capsule)
    }

    fun draw(canvas: Canvas, bounds: RectF, cornerRadius: Float, capsule: Boolean) {
        val w = bounds.width()
        val h = bounds.height()
        if (!canvas.isHardwareAccelerated || w <= 0f || h <= 0f) return
        val g = glow ?: return
        val l = line ?: return
        val r = cornerRadius.coerceIn(0f, minOf(w, h) * 0.5f)
        canvas.save()
        canvas.translate(bounds.left, bounds.top)
        g.draw(canvas, w, h, r, capsule)
        l.draw(canvas, w, h, r, capsule)
        canvas.restore()
    }

    private class Layer(curve: Float, curveMix: Float, spread: FloatArray) {
        private val shader = RuntimeShader(SOURCE)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = this@Layer.shader }

        init {
            shader.setFloatUniform("uCurve", curve, curveMix)
            shader.setFloatUniform("uSpread", spread)
        }

        fun set(
            turn: Float,
            inset: Float,
            width: Float,
            nearAlpha: Float,
            farAlpha: Float,
            aa: Float,
        ) {
            shader.setFloatUniform("uTurn", turn)
            shader.setFloatUniform("uBands", inset, inset + width, inset, inset + width)
            shader.setFloatUniform(
                "uAlpha",
                nearAlpha.coerceIn(0f, 1f),
                farAlpha.coerceIn(0f, 1f),
            )
            shader.setFloatUniform("uAa", aa)
        }

        fun draw(canvas: Canvas, width: Float, height: Float, radius: Float, capsule: Boolean) {
            shader.setFloatUniform("uSize", width, height)
            shader.setFloatUniform("uRadius", radius)
            shader.setFloatUniform("uCapsule", if (capsule) 1f else 0f)
            canvas.drawRect(0f, 0f, width, height, paint)
        }
    }

    companion object {
        const val DURATION_MS = 1200L
        private const val TAG = "EdgeSweep"
        private const val REF_DENSITY = 3f
        private var sharedSweep: EdgeSweep? = null

        /** Main-thread reusable shader instance to avoid recompiling AGSL on every card open. */
        @JvmStatic
        @JvmOverloads
        fun shared(density: Float = REF_DENSITY): EdgeSweep {
            val s = sharedSweep ?: EdgeSweep(density).also { sharedSweep = it }
            s.setDensity(density)
            return s
        }

        private val EASE = PathInterpolator(0.33f, 0f, 0.67f, 1f)

        private fun ease(t: Float) = EASE.getInterpolation(t.coerceIn(0f, 1f))

        private fun createLayer(curve: Float, curveMix: Float, spread: FloatArray): Layer? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
            return runCatching { Layer(curve, curveMix, spread) }
                .onFailure { Log.w(TAG, "Unable to compile EdgeSweep shader", it) }
                .getOrNull()
        }

        private const val RISE_END = 0.125f
        private const val HOLD_END = 0.5f
        private const val NARROW_END = 0.683f
        private const val TRAVEL_END = 0.833f

        private const val GLOW_BAND = 60f
        private const val GLOW_NEAR_ALPHA = 0.4f
        private const val GLOW_FAR_ALPHA = 0.5f
        private val GLOW_SPREAD = floatArrayOf(0f, 0.8f, 0f, 0.6f)
        private const val GLOW_CURVE = 4.33f
        private const val GLOW_CURVE_MIX = 0.704f

        private const val LINE_INSET = 1f
        private const val LINE_THIN = 2f
        private const val LINE_GROWTH = 10f
        private val LINE_SPREAD = floatArrayOf(0f, 0.4f, 0f, 0.2f)
        private const val LINE_CURVE = 9.23f
        private const val LINE_CURVE_MIX = 0.678f

        private const val ANTI_ALIAS = 2f

        private val SOURCE =
            """
            uniform float2 uSize;
            uniform float uRadius;
            uniform float uCapsule;
            uniform float uTurn;
            uniform float4 uBands;
            uniform float4 uSpread;
            uniform float2 uAlpha;
            uniform float2 uCurve;
            uniform float uAa;

            ${LightShaders.ROUNDED_BOX}
            ${LightShaders.CAPSULE}
            ${LightShaders.PERIMETER_LIGHT}

            half4 main(float2 xy) {
                float2 extent = uSize * 0.5;
                float2 pos = xy - extent;
                float d = uCapsule > 0.5
                    ? capsule(pos, extent)
                    : roundedBox(pos, extent, clamp(uRadius, 0.0, min(extent.x, extent.y)));
                float shape = smoothstep(0.0, -uAa, d);
                if (shape <= 0.001 || d < -max(uBands.y, uBands.w)) {
                    return half4(0.0);
                }
                float2 light =
                    perimeterLight(pos, extent, d, uTurn, uBands, uSpread, uCurve.x, uCurve.y);
                float a = clamp(uAlpha.x * light.x + uAlpha.y * light.y, 0.0, 1.0);
                return half4(a, a, a, a) * shape;
            }
            """
                .trimIndent()
    }
}
