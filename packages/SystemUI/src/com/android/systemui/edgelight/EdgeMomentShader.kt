/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.edgelight

internal object EdgeMomentShader {
    const val OUTLINE = 0f
    const val SWEEP = 1f
    const val RUN_UP = 2f
    const val LAP = 3f

    const val SOURCE = """
        uniform float2 iSize;
        uniform float iInset;
        uniform float iRadius;
        uniform float iCore;
        uniform float iSigma;
        uniform float iGlow;
        uniform float iHot;
        uniform float iKind;
        uniform float4 iArgs;
        uniform float iAlpha;
        uniform float iPrism;
        uniform float iPhase;
        layout(color) uniform half4 iColor;

        const float PI = 3.14159265;

        float3 spectrum(float h) {
            float3 c = clamp(abs(mod(h * 6.0 + float3(0.0, 4.0, 2.0), 6.0) - 3.0) - 1.0, 0.0, 1.0);
            return c * c * (3.0 - 2.0 * c);
        }

        half4 main(float2 xy) {
            float2 b = iSize * 0.5 - iInset;
            float2 p = xy - iSize * 0.5;
            float r = min(iRadius, min(b.x, b.y));
            float2 c = b - r;
            float2 q = abs(p);
            float2 e = q - c;
            float d;
            float sq;
            if (e.x > 0.0 && e.y > 0.0) {
                d = abs(length(e) - r);
                sq = c.x + r * (PI * 0.5 - atan(e.y, e.x));
            } else if (e.x > e.y) {
                d = abs(e.x - r);
                sq = c.x + r * PI * 0.5 + c.y - q.y;
            } else {
                d = abs(e.y - r);
                sq = q.x;
            }
            float quarter = c.x + c.y + r * PI * 0.5;
            float s = p.x >= 0.0
                ? (p.y < 0.0 ? sq : 2.0 * quarter - sq)
                : (p.y >= 0.0 ? 2.0 * quarter + sq : 4.0 * quarter - sq);
            float u = s / (4.0 * quarter);
            float hue = u;
            float m = 1.0;
            if (iKind > 2.5) {
                float behind = iArgs.x - u;
                float tail = clamp(1.0 - behind / iArgs.y, 0.0, 1.0);
                float front = clamp(1.0 + behind / iArgs.z, 0.0, 1.0);
                m = behind >= 0.0 ? tail * tail : front;
            } else if (iKind > 1.5) {
                float dx = min(abs(xy.x - iInset), abs(xy.x - iSize.x + iInset));
                d = length(float2(dx, max(iArgs.x - xy.y, 0.0)));
                float g = clamp((iSize.y - xy.y) / max(iSize.y - iArgs.x, 1.0), 0.0, 1.0);
                m = mix(iArgs.y, 1.0, g);
                hue = g * 0.5;
            } else if (iKind > 0.5) {
                float t = fract(atan(p.y, p.x) / (2.0 * PI) - iArgs.x);
                m = t < 0.7 ? 0.0 : (t < 0.92 ? (t - 0.7) / 0.22 : (1.0 - t) / 0.08);
            }
            float cov = clamp(iCore - d + 0.5, 0.0, 1.0);
            float glow = iGlow * exp(-d * d / (2.0 * iSigma * iSigma));
            float a = 1.0 - (1.0 - cov * m * iAlpha) * (1.0 - glow * m * iAlpha);
            float n = fract(52.9829189 * fract(dot(xy, float2(0.06711056, 0.00583715))));
            a = clamp(a + (n - 0.5) / 255.0, 0.0, 1.0) * step(0.002, a);
            float3 rgb = iPrism > 0.5 ? spectrum(fract(hue * 2.0 + iPhase)) : float3(iColor.rgb);
            rgb = mix(rgb, float3(1.0), iHot * cov * m * m * m);
            return half4(half3(rgb * a), half(a));
        }
    """
}
