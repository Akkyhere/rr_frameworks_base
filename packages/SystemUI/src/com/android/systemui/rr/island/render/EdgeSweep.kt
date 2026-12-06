/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.rr.island.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import android.view.animation.PathInterpolator
import kotlin.math.roundToInt

class EdgeSweep @JvmOverloads constructor(density: Float = REF_DENSITY) {
    private val glow = createLayer(GLOW_CURVE, GLOW_CURVE_MIX, GLOW_SPREAD)
    private val line = createLayer(LINE_CURVE, LINE_CURVE_MIX, LINE_SPREAD)
    private var startTurn = 0.25f
    private var scale = (density / REF_DENSITY).coerceAtLeast(0.5f)
    private var style = SWEEP_STYLE_BALANCED
    private var colorR = 1f
    private var colorG = 1f
    private var colorB = 1f
    private var colorA = 1f
    private var prism = 0f

    fun setDensity(density: Float) {
        scale = (density / REF_DENSITY).coerceAtLeast(0.5f)
    }

    fun setStartAngle(turn: Float) {
        startTurn = turn
    }

    fun setStyle(styleMode: Int) {
        style = styleMode.coerceIn(SWEEP_STYLE_CRISP, SWEEP_STYLE_DOUBLE)
    }

    @JvmOverloads
    fun setColor(color: Int, prism: Boolean = false) {
        val c = if (prism) Color.WHITE else vividColor(color)
        colorR = Color.red(c) / 255f
        colorG = Color.green(c) / 255f
        colorB = Color.blue(c) / 255f
        val alphaInt = Color.alpha(color)
        colorA = (if (alphaInt > 0) alphaInt else 255) / 255f
        this.prism = if (prism) 1f else 0f
    }

    @JvmOverloads
    fun setProgress(progress: Float, alpha: Float = 1f) {
        val g = glow ?: return
        val l = line ?: return
        val a = alpha.coerceIn(0f, 1f)
        val s = scale
        val aa = ANTI_ALIAS * s
        val doubleOrbit = style == SWEEP_STYLE_DOUBLE
        val riseEnd = if (doubleOrbit) DOUBLE_RISE_END else RISE_END
        val holdEnd = if (doubleOrbit) DOUBLE_HOLD_END else HOLD_END
        val narrowEnd = if (doubleOrbit) DOUBLE_NARROW_END else NARROW_END
        val travelEnd = if (doubleOrbit) DOUBLE_TRAVEL_END else TRAVEL_END
        val turnSpan = if (doubleOrbit) 2f else (1f - startTurn)
        val turn =
            if (progress < travelEnd) startTurn + turnSpan * ease(progress / travelEnd)
            else startTurn + turnSpan

        val glowBand = GLOW_BAND * s
        val glowLevel =
            when {
                progress < riseEnd -> ease(progress / riseEnd)
                progress < holdEnd -> 1f
                progress < travelEnd -> 1f - ease((progress - holdEnd) / (travelEnd - holdEnd))
                else -> 0f
            } * a
        g.set(
            turn, glowBand, glowBand,
            GLOW_NEAR_ALPHA * glowLevel, GLOW_FAR_ALPHA * glowLevel, aa,
            colorR, colorG, colorB, colorA, prism,
        )

        val lineInset = LINE_INSET * s
        val lineThin = LINE_THIN * s
        val lineGrowth = LINE_GROWTH * s
        val lineLevel =
            when {
                progress < riseEnd -> ease(progress / riseEnd)
                progress < holdEnd -> 1f
                else -> 1f - ease((progress - holdEnd) / (1f - holdEnd))
            } * a
        val lineWidth =
            when {
                progress < riseEnd -> lineThin + ease(progress / riseEnd) * lineGrowth
                progress < holdEnd -> lineThin + lineGrowth
                progress < narrowEnd ->
                    lineThin + lineGrowth -
                        ease((progress - holdEnd) / (narrowEnd - holdEnd)) * lineGrowth
                else -> lineThin
            }
        l.set(
            turn, lineInset, lineWidth,
            lineLevel, lineLevel, aa,
            colorR, colorG, colorB, colorA, prism,
        )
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
            shader.setFloatUniform("uColor", 1f, 1f, 1f, 1f)
            shader.setFloatUniform("uPrism", 0f)
        }

        fun set(
            turn: Float,
            inset: Float,
            width: Float,
            nearAlpha: Float,
            farAlpha: Float,
            aa: Float,
            r: Float,
            g: Float,
            b: Float,
            ca: Float,
            prism: Float,
        ) {
            shader.setFloatUniform("uTurn", turn)
            shader.setFloatUniform("uBands", inset, inset + width, inset, inset + width)
            shader.setFloatUniform(
                "uAlpha",
                nearAlpha.coerceIn(0f, 1f),
                farAlpha.coerceIn(0f, 1f),
            )
            shader.setFloatUniform("uAa", aa)
            shader.setFloatUniform("uColor", r, g, b, ca)
            shader.setFloatUniform("uPrism", prism)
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

        const val SWEEP_COLOR_ACTIVITY = 0
        const val SWEEP_COLOR_ACCENT = 1
        const val SWEEP_COLOR_PRISM = 2
        const val SWEEP_COLOR_WHITE = 3

        const val SWEEP_STYLE_CRISP = 0
        const val SWEEP_STYLE_BALANCED = 1
        const val SWEEP_STYLE_SILKY = 2
        const val SWEEP_STYLE_DOUBLE = 3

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

        @JvmStatic
        fun durationFor(style: Int): Long = when (style) {
            SWEEP_STYLE_CRISP -> 900L
            SWEEP_STYLE_SILKY -> 1800L
            SWEEP_STYLE_DOUBLE -> 1500L
            else -> DURATION_MS
        }

        @JvmStatic
        fun vividColor(color: Int): Int {
            if (color == 0) return Color.WHITE
            val opaque = color or 0xFF000000.toInt()
            if (Color.luminance(opaque) >= 0.12f) return opaque
            val r = (Color.red(opaque) + (255 - Color.red(opaque)) * 0.45f).roundToInt()
            val g = (Color.green(opaque) + (255 - Color.green(opaque)) * 0.45f).roundToInt()
            val b = (Color.blue(opaque) + (255 - Color.blue(opaque)) * 0.45f).roundToInt()
            return Color.rgb(r, g, b)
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

        private const val DOUBLE_RISE_END = 0.10f
        private const val DOUBLE_HOLD_END = 0.72f
        private const val DOUBLE_NARROW_END = 0.84f
        private const val DOUBLE_TRAVEL_END = 0.90f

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
            uniform float4 uColor;
            uniform float uPrism;

            ${LightShaders.ROUNDED_BOX}
            ${LightShaders.CAPSULE}
            ${LightShaders.PERIMETER_LIGHT}
            ${LightShaders.PRISM_SPECTRUM}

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
                float3 spectrum = prismSpectrum(pos, extent, uTurn);
                float3 baseRgb = mix(uColor.rgb, spectrum, clamp(uPrism, 0.0, 1.0));
                float3 litRgb = mix(baseRgb, float3(1.0), 0.22 * light.x);
                float outA = a * uColor.a * shape;
                return half4(half3(litRgb * outA), half(outA));
            }
            """
                .trimIndent()
    }
}
