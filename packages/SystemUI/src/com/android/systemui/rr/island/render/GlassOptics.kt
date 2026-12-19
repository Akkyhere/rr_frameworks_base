/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.rr.island.render

import android.app.ActivityManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.os.Build

internal class GlassOptics {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(
        c: Canvas,
        r: RectF,
        radius: Float,
        rimWidth: Float,
        refraction: Float,
        dispersion: Float,
        alpha: Float,
    ): Boolean {
        if (!c.isHardwareAccelerated) return false
        val s = sharedShader() ?: return false
        s.setFloatUniform("uCenter", r.centerX(), r.centerY())
        s.setFloatUniform("uExtent", r.width() / 2f, r.height() / 2f)
        s.setFloatUniform("uRadius", radius)
        s.setFloatUniform("uBand", rimWidth.coerceIn(1f, radius.coerceAtLeast(1f)))
        s.setFloatUniform("uRefraction", refraction.coerceIn(0f, 1f))
        s.setFloatUniform("uDispersion", dispersion.coerceIn(0f, 1f))
        s.setFloatUniform("uAlpha", alpha.coerceIn(0f, 1f))
        paint.shader = s
        c.drawRoundRect(r, radius, radius, paint)
        return true
    }

    private companion object {
        private var compiled: RuntimeShader? = null
        private var failed = false
        private val highEndGfx = ActivityManager.isHighEndGfx()

        fun sharedShader(): RuntimeShader? {
            if (failed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                !highEndGfx) {
                return null
            }
            return compiled ?: runCatching { RuntimeShader(SOURCE) }
                .onFailure { failed = true }
                .getOrNull()
                ?.also { compiled = it }
        }

        val SOURCE =
            """
            uniform float2 uCenter;
            uniform float2 uExtent;
            uniform float uRadius;
            uniform float uBand;
            uniform float uRefraction;
            uniform float uDispersion;
            uniform float uAlpha;

            ${LightShaders.ROUNDED_BOX}
            ${LightShaders.PRISM_SPECTRUM}

            half4 main(float2 xy) {
                float2 p = xy - uCenter;
                float d = roundedBox(p, uExtent, clamp(uRadius, 0.0, min(uExtent.x, uExtent.y)));
                if (d > 0.0) {
                    return half4(0.0);
                }
                float2 a = clamp(abs(p) / max(uExtent, float2(1.0)), float2(0.0), float2(1.0));
                float2 n = normalize(sign(p) * pow(a, float2(6.0)) + float2(0.00001));
                float light = dot(n, float2(-0.5, -0.866));
                float edge = 1.0 - clamp(-d / uBand, 0.0, 1.0);
                float line = 1.0 - smoothstep(0.0, 1.0 + 0.12 * uBand, -d);
                float lit =
                    line * (0.08 + 0.5 * max(light, 0.0) + 0.18 * max(-light, 0.0)) *
                        (0.5 + 0.5 * uRefraction) +
                    edge * edge * edge * (0.04 + 0.1 * max(light, 0.0)) * (0.4 + 1.2 * uRefraction);
                float3 rgb =
                    mix(float3(1.0), prismSpectrum(p, uExtent, 0.0), 0.8 * uDispersion * line);
                float outA = clamp(lit, 0.0, 1.0) * uAlpha;
                return half4(half3(rgb * outA), half(outA));
            }
            """
                .trimIndent()
    }
}
