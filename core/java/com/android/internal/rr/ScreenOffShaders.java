/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.rr;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Color;
import android.os.UserHandle;
import android.provider.Settings;

public final class ScreenOffShaders {
    public static final String SPEED = "rr_screen_off_speed";
    public static final String SHUFFLE = "rr_screen_off_shuffle";
    public static final String WITH_AOD = "rr_screen_off_aod";

    public static final int SPEED_MIN = 50;
    public static final int SPEED_MAX = 200;

    public static final int FIRST = 100;
    public static final int EMBER = 100;
    public static final int PULSE = 101;
    public static final int GLITCH = 102;
    public static final int MELT = 103;
    public static final int WARP = 104;
    public static final int TILES = 105;
    public static final int EQUALIZER = 106;
    public static final int SCAN = 107;
    public static final int BLINK = 108;
    public static final int DUST = 109;
    public static final int AFTERGLOW = 110;
    public static final int COUNT = 11;

    private static final int[] DURATIONS = {
        560, 480, 440, 540, 480, 520, 620, 440, 520, 600, 520
    };

    public static final String VERTEX = """
            attribute vec2 a_pos;
            attribute vec2 a_uv;
            uniform mat4 u_proj;
            varying vec2 v_uv;
            void main() {
                v_uv = vec2(a_uv.x, 1.0 - a_uv.y);
                gl_Position = u_proj * vec4(a_pos, 0.0, 1.0);
            }
            """;

    private static final String HEAD_EXTERNAL = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform samplerExternalOES u_tex;
            """;

    private static final String HEAD_2D = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform sampler2D u_tex;
            """;

    private static final String COMMON = """
            uniform mat4 u_u2t;
            uniform vec2 u_res;
            uniform float u_t;
            uniform vec2 u_anchor;
            uniform vec3 u_accent;
            uniform float u_seed;
            varying vec2 v_uv;

            float sat(float x) { return clamp(x, 0.0, 1.0); }
            float sq(float x) { return x * x; }
            float ease(float x) { x = sat(x); return x * x * (3.0 - 2.0 * x); }
            float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

            vec3 scrc(vec2 uv) {
                vec2 c = clamp(uv, 0.0, 1.0);
                return texture2D(u_tex, (u_u2t * vec4(c.x, 1.0 - c.y, 0.0, 1.0)).xy).rgb;
            }

            vec3 scr(vec2 uv) {
                vec2 m = step(vec2(0.0), uv) * step(uv, vec2(1.0));
                return scrc(uv) * (m.x * m.y);
            }

            float hash11(float p) {
                p = fract(p * 0.1031);
                p *= p + 33.33;
                p *= p + p;
                return fract(p);
            }

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            vec2 hash22(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.xx + p3.yz) * p3.zy);
            }

            float vnoise(vec2 p) {
                vec2 i = floor(p);
                vec2 f = fract(p);
                f = f * f * (3.0 - 2.0 * f);
                float a = hash12(i);
                float b = hash12(i + vec2(1.0, 0.0));
                float c = hash12(i + vec2(0.0, 1.0));
                float d = hash12(i + vec2(1.0, 1.0));
                return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
            }

            float fbm(vec2 p) {
                float v = 0.5 * vnoise(p);
                v += 0.25 * vnoise(p * 2.03 + 17.1);
                v += 0.125 * vnoise(p * 4.01 + 41.7);
                return v / 0.875;
            }

            float scanlines(float y, float perScreen) {
                float per = max(4.0, floor(u_res.y / perScreen + 0.5));
                return step(per * 0.5, mod(floor(y * u_res.y), per));
            }

            vec2 iso(vec2 uv) { return uv * u_res / min(u_res.x, u_res.y); }

            float reach(vec2 a) {
                vec2 tot = iso(vec2(1.0));
                return length(max(a, tot - a));
            }
            """;

    private static final String MAIN = """
            void main() {
                vec3 c = vec3(0.0);
                if (u_t <= 0.0) {
                    c = scrc(v_uv);
                } else if (u_t < 1.0) {
                    c = clamp(fx(v_uv, u_t), 0.0, 1.0);
                }
                gl_FragColor = vec4(c, 1.0);
            }
            """;

    private static final String EMBER_FX = """
            vec3 fx(vec2 uv, float t) {
                vec2 q = iso(uv);
                vec2 a = iso(u_anchor);
                float d = length(q - a) / reach(a);
                float n = fbm(q * 4.5 + u_seed * 31.0);
                float fine = vnoise(q * 26.0 + u_seed * 7.0);
                float f = d * 0.72 + n * 0.23 + fine * 0.05;
                float k = smoothstep(0.0, 0.10, t);
                float burn = (t * 1.14 - 0.05) - f;

                float heat = smoothstep(-0.10, 0.0, burn) * k;
                vec2 wob = (vec2(vnoise(q * 14.0 + t * 9.0), vnoise(q * 14.0 - t * 9.0 + 5.0))
                        - 0.5);
                vec3 c = scr(uv + wob * 0.012 * heat);

                float charred = smoothstep(-0.12, -0.005, burn) * k;
                c = mix(c, vec3(luma(c)) * vec3(0.20, 0.13, 0.11), charred * 0.92);

                float rim = smoothstep(-0.030, -0.002, burn) * (1.0 - smoothstep(0.0, 0.010, burn));
                float core = smoothstep(-0.010, 0.0, burn) * (1.0 - smoothstep(0.0, 0.006, burn));
                vec3 fire = u_accent * 1.25 + vec3(0.10, 0.04, 0.0);
                c = c * (1.0 - rim * 0.6) + fire * rim * 1.1 + vec3(1.0, 0.92, 0.80) * core * 0.9;
                c += u_accent * exp(-max(-burn, 0.0) * 30.0) * 0.30
                        * smoothstep(-0.20, -0.02, burn) * k;

                float gone = smoothstep(0.0, 0.012, burn);
                vec2 sg = q * 44.0;
                vec2 sid = floor(sg);
                float sh = hash12(sid + floor(u_seed * 97.0));
                float dot2 = 1.0 - smoothstep(0.0, 0.32, length(fract(sg) - 0.5 + (hash22(sid)
                        - 0.5) * 0.45));
                vec3 ash = fire * step(0.86, sh) * dot2 * exp(-max(burn, 0.0) * (7.0 + 26.0
                        * fract(sh * 7.3)));
                c = mix(c, ash, gone);
                return c * (1.0 - smoothstep(0.90, 1.0, t));
            }
            """;

    private static final String PULSE_FX = """
            vec3 fx(vec2 uv, float t) {
                vec2 q = iso(uv);
                vec2 a = iso(u_anchor);
                float span = reach(a);
                vec2 dv = q - a;
                float d = length(dv);
                vec2 dir = dv / max(d, 0.0001);

                const float W = 0.17;
                float k = smoothstep(0.0, 0.10, t);
                float r = mix(-0.06, span + 0.16, pow(t, 0.90));
                float x = (d - r) / W;

                float bump = exp(-x * x * 2.6) * k;
                float disp = bump * 0.085 * sin(clamp(x, -1.6, 1.6) * 2.0);
                vec2 off = dir * disp * min(u_res.x, u_res.y) / u_res;
                vec3 c;
                c.r = scrc(uv + off * 1.25).r;
                c.g = scrc(uv + off).g;
                c.b = scrc(uv + off * 0.75).b;

                c *= 1.0 + 0.55 * exp(-(x - 0.25) * (x - 0.25) * 9.0) * k;
                c *= smoothstep(-0.60, 0.20, x);

                float live = k * (1.0 - smoothstep(0.86, 1.0, t));
                c += u_accent * exp(-(x + 0.02) * (x + 0.02) * 55.0) * 0.75 * live;
                c += u_accent * exp(-(x + 0.55) * (x + 0.55) * 22.0) * 0.16 * live;
                return c;
            }
            """;

    private static final String GLITCH_FX = """
            vec3 fx(vec2 uv, float t) {
                float k = smoothstep(0.0, 0.14, t);
                float fr = floor(t * 13.0) + floor(u_seed * 91.0);

                float bands = mix(7.0, 22.0, hash11(fr * 1.7));
                float band = floor(uv.y * bands);
                float torn = step(1.0 - 0.60 * k, hash12(vec2(band, fr)));
                float dx = (hash12(vec2(band + 7.0, fr)) - 0.5) * 0.42 * k * torn;

                vec2 cell = floor(uv * vec2(6.0, 15.0));
                float blk = step(1.0 - 0.13 * k * k, hash12(cell + fr * 1.7));
                vec2 off = vec2(dx, 0.0) + blk * (hash22(cell + fr) - 0.5) * vec2(0.30, 0.12);

                float sp = (0.006 + 0.035 * hash11(fr + 2.0)) * k;
                vec3 c;
                c.r = scrc(uv + off + vec2(sp, 0.0)).r;
                c.g = scrc(uv + off).g;
                c.b = scrc(uv + off - vec2(sp, 0.0)).b;

                c = mix(c, u_accent * (0.30 + luma(c) * 0.9), blk * 0.55);

                float lines = 0.82 + 0.18 * scanlines(uv.y, 420.0);
                c *= mix(1.0, lines, k);
                c *= 1.0 + (hash11(fr + 5.0) - 0.45) * 0.55 * k;
                float bar = exp(-sq((uv.y - fract(t * 2.3 + u_seed)) * 9.0));
                c += c * bar * 0.5 * k;

                float b2 = floor(uv.y * 34.0);
                float drop = hash12(vec2(b2, floor(u_seed * 53.0) + 4.0));
                float lost = step(drop, smoothstep(0.50, 0.97, t) * 1.02);
                float snow = hash12(floor(uv * u_res / 3.0) + fr) * (1.0
                        - smoothstep(0.80, 0.97, t));
                c = mix(c, vec3(snow * 0.10), lost);
                return c * (1.0 - smoothstep(0.93, 1.0, t));
            }
            """;

    private static final String MELT_FX = """
            vec3 fx(vec2 uv, float t) {
                float n = floor(u_res.x / min(u_res.x, u_res.y) * 96.0);
                float cx = floor(uv.x * n);
                float d = vnoise(vec2(cx * 0.16, u_seed * 40.0)) * 0.88
                        + hash11(cx + floor(u_seed * 40.0)) * 0.12;
                const float D = 0.50;
                float p = max(t * (1.0 + D) - d * D, 0.0);
                float off = p * p * 1.30;

                float y = uv.y - off;
                float stretch = 1.0 + 0.5 * smoothstep(0.0, 0.5, off);
                y = mix(y, (y - 1.0) / stretch + 1.0, step(0.0, y));
                vec3 c = scr(vec2(uv.x, y)) * step(0.0, uv.y - off);

                float rimDist = (uv.y - off) * u_res.y / min(u_res.x, u_res.y);
                float rim = (1.0 - smoothstep(0.0, 0.035, rimDist)) * step(0.0, rimDist)
                        * smoothstep(0.0, 0.03, off);
                c += u_accent * rim * 0.35;
                c *= 1.0 - 0.45 * smoothstep(0.0, 0.8, off);
                return c;
            }
            """;

    private static final String WARP_FX = """
            vec3 fx(vec2 uv, float t) {
                vec2 d = uv - 0.5;
                float k = smoothstep(0.0, 0.70, t);
                float zoom = 1.0 + 0.45 * k * k;
                float jit = hash12(uv * u_res + fract(t * 61.7 + u_seed) * 113.0);
                vec3 acc = vec3(0.0);
                float ws = 0.0;
                for (int i = 0; i < 12; i++) {
                    float f = (float(i) + jit) / 12.0;
                    float s = 1.0 / (zoom * (1.0 + f * k * 1.2));
                    float w = 1.0 - f * 0.55;
                    acc += scrc(0.5 + d * s) * w;
                    ws += w;
                }
                vec3 c = acc / ws;
                c *= 1.0 + 0.35 * k;
                c = mix(c, vec3(luma(c)) * vec3(0.80, 0.90, 1.10), 0.35 * k);

                float r = length(iso(uv) - iso(vec2(0.5)));
                float R = mix(1.75, 0.0, ease((t - 0.42) / 0.50));
                c *= 1.0 - smoothstep(R * 0.45, max(R, 0.0001), r) * smoothstep(0.0, 0.25, t);

                float flash = smoothstep(0.62, 0.90, t) * (1.0 - smoothstep(0.90, 1.0, t));
                c += (vec3(0.9) + u_accent * 0.6) * exp(-r * r * mix(900.0, 90.0, flash)) * flash;
                float streak = exp(-sq((uv.y - 0.5) * u_res.y / min(u_res.x, u_res.y) * 160.0))
                        * exp(-abs(uv.x - 0.5) * 9.0);
                c += (vec3(0.6) + u_accent * 0.5) * streak * flash * 0.8;
                return c;
            }
            """;

    private static final String TILES_FX = """
            vec3 fx(vec2 uv, float t) {
                const float N = 6.0;
                vec2 g = iso(uv) * N;
                vec2 id = floor(g);
                vec2 f = fract(g) - 0.5;

                vec2 a = iso(u_anchor) * N;
                float order = length(id + 0.5 - a) / (reach(iso(u_anchor)) * N);
                order = order * 0.88 + hash12(id + floor(u_seed * 61.0)) * 0.12;

                const float D = 1.00;
                float e = ease(t * (1.0 + D) - order * D);

                float ang = e * 1.5708;
                float sx = max(cos(ang), 0.0005);
                float lx = f.x / sx;
                float persp = 1.0 + lx * sin(ang) * 0.55;
                vec2 l = vec2(lx, f.y * persp);
                float inside = step(abs(l.x), 0.5) * step(abs(l.y), 0.5);

                vec2 src = (id + 0.5 + l) / N * min(u_res.x, u_res.y) / u_res;
                vec3 c = scrc(src);
                c *= 1.0 - 0.85 * e * e;
                c *= 1.0 - 0.35 * sin(ang) * (0.5 - lx);

                float glint = exp(-sq((lx + 0.9 - e * 2.2) * 3.0)) * sin(ang * 2.0);
                c += (vec3(0.30) + u_accent * 0.60) * glint * 0.55;
                return c * inside * step(e, 0.999);
            }
            """;

    private static final String EQUALIZER_FX = """
            float eqEnv(float t) { return 1.0 - smoothstep(0.10, 0.94, t); }
            vec3 fx(vec2 uv, float t) {
                float unit = min(u_res.x, u_res.y);
                float nb = floor(u_res.x / unit * 13.0);
                float bx = uv.x * nb;
                float id = floor(bx);
                float fxr = fract(bx);

                float k = smoothstep(0.0, 0.16, t);
                float ph = hash11(id * 3.7 + floor(u_seed * 71.0));
                float amp = 0.55 + 0.45 * sin(t * 11.0 + id * 1.3 + ph * 4.0);
                float beat = 0.5 + 0.5 * sin(t * 26.0 + ph * 6.2832) * amp;
                float lvl = mix(1.05, eqEnv(t) * (0.48 + 0.52 * beat), k);

                float h = 1.0 - uv.y;
                vec3 c = scr(uv);

                float seg = max(4.0, floor(unit * 0.034));
                float row = fract(h * u_res.y / seg);
                float gapX = smoothstep(0.0, 0.07, fxr) * (1.0 - smoothstep(0.93, 1.0, fxr));
                float gapY = smoothstep(0.0, 0.12, row);
                c *= mix(1.0, gapX * gapY, k);

                float lit = step(h, lvl);
                float top = smoothstep(lvl - 0.12, lvl, h) * lit * k;
                c = mix(c, (vec3(luma(c)) * 0.6 + 0.4) * u_accent * 1.5, top * 0.75);

                float hold = eqEnv(t - 0.07) * (0.48 + 0.52 * (0.5 + 0.5 * abs(amp)));
                float peak = mix(1.05, max(lvl, hold) + 0.018, k);
                float cap = step(peak, h) * step(h, peak + seg / u_res.y * 0.5) * gapX * k;
                return c * lit + (u_accent * 1.2 + 0.15) * cap * (1.0 - smoothstep(0.88, 0.97, t));
            }
            """;

    private static final String SCAN_FX = """
            vec3 fx(vec2 uv, float t) {
                float m = 0.267 * min(u_res.x, u_res.y) / u_res.y;
                float y = mix(-m, 1.04 + m, t * t * (3.0 - 2.0 * t) * 0.5 + t * 0.5);
                float d = uv.y - y;
                float py = d * u_res.y / min(u_res.x, u_res.y);
                vec3 c = scr(uv);

                vec3 col = c * step(0.0, d) * (1.0 + 0.9 * exp(-max(py, 0.0) * 22.0));

                float trail = exp(min(py, 0.0) * 8.5) * step(d, 0.0);
                float lines = 0.55 + 0.45 * scanlines(uv.y, 300.0);
                col += u_accent * (luma(c) * 0.9 + 0.06) * trail * lines;

                col += (u_accent * 1.1 + vec3(0.55)) * exp(-py * py * 9000.0);
                col += u_accent * exp(-abs(py) * 26.0) * 0.40;
                return col * (1.0 - smoothstep(0.86, 1.0, t));
            }
            """;

    private static final String BLINK_FX = """
            vec3 fx(vec2 uv, float t) {
                float e = ease(t);
                float rad = min(u_res.x, u_res.y) * 0.030 * e;
                vec3 acc = vec3(0.0);
                for (int i = 0; i < 12; i++) {
                    float fi = float(i);
                    float a = fi * 2.39996 + u_seed * 6.2832;
                    float rr = sqrt((fi + 0.5) / 12.0);
                    acc += scrc(uv + vec2(cos(a), sin(a)) * rr * rad / u_res);
                }
                vec3 c = acc / 12.0;

                float open = 0.64 - 0.36 * ease(t / 0.34) + 0.06 * ease((t - 0.34) / 0.16)
                        - 0.38 * ease((t - 0.50) / 0.43);
                float curve = 1.05 * smoothstep(0.0, 0.30, t);
                float x = uv.x - 0.5;
                float lid = abs(uv.y - 0.5) - (open - curve * x * x);
                float m = 1.0 - smoothstep(-0.050, 0.006, lid);

                float edge = smoothstep(-0.11, -0.02, lid) * m;
                c = mix(c, c * (0.55 + u_accent * 0.5), edge * 0.6 * smoothstep(0.0, 0.2, t));
                c *= 1.0 - 0.40 * e;
                return c * m;
            }
            """;

    private static final String DUST_FX = """
            vec3 fx(vec2 uv, float t) {
                vec2 q = iso(uv);
                vec2 a = iso(u_anchor);
                float span = reach(a);
                vec2 wind = normalize(iso(vec2(0.5)) - a + vec2(0.0001, -0.12));

                float n = fbm(q * 3.2 + u_seed * 23.0);
                float f = length(q - a) / span * 0.78 + n * 0.22;
                const float W = 0.36;
                float g = sat((mix(-0.03, 1.0 + W + 0.03, t) - f) / W);

                vec2 turb = vec2(vnoise(q * 9.0 + t * 3.0), vnoise(q * 9.0 + 7.0 - t * 3.0)) - 0.5;
                vec2 drift = (wind * (g * g * 0.55) + turb * g * 0.10) * min(u_res.x, u_res.y)
                        / u_res;
                vec2 src = uv - drift;

                float grain = max(2.0, min(u_res.x, u_res.y) / 240.0);
                vec2 cell = floor(src * u_res / grain);
                float alive = step(g, hash12(cell + floor(u_seed * 43.0)) * 0.96 + 0.04);
                vec3 c = scr(src) * alive;

                c += u_accent * alive * smoothstep(0.15, 0.6, g) * (1.0 - g) * 0.5
                        * step(0.90, hash12(cell + 3.0));
                c *= 1.0 - smoothstep(0.30, 1.0, g) * 0.80;
                return c * step(g, 0.999);
            }
            """;

    private static final String AFTERGLOW_FX = """
            vec3 fx(vec2 uv, float t) {
                vec3 c = scr(uv);
                float rad = min(u_res.x, u_res.y) * 0.016 * smoothstep(0.05, 0.7, t);
                vec3 blur = vec3(0.0);
                for (int i = 0; i < 8; i++) {
                    float a = float(i) * 0.7854 + 0.39;
                    blur += scrc(uv + vec2(cos(a), sin(a)) * rad / u_res);
                }
                blur = blur / 8.0;

                float cut = 1.0 - smoothstep(0.0, 0.30, t);
                float l = luma(mix(c, blur, 0.7));
                float hot = smoothstep(0.30, 0.90, l);
                float glow = smoothstep(0.0, 0.22, t) * (1.0 - smoothstep(0.30, 1.0, t));
                float lines = 0.72 + 0.28 * scanlines(uv.y, 400.0);
                vec3 ghost = mix(u_accent, vec3(1.0), hot * 0.35 * (1.0 - t)) * (hot * 0.80 + l
                        * 0.22);
                return c * cut + ghost * glow * lines;
            }
            """;

    private static final String[] BODIES = {
        EMBER_FX, PULSE_FX, GLITCH_FX, MELT_FX, WARP_FX, TILES_FX,
        EQUALIZER_FX, SCAN_FX, BLINK_FX, DUST_FX, AFTERGLOW_FX
    };

    private ScreenOffShaders() {}

    public static boolean isStyle(int style) {
        return style >= FIRST && style < FIRST + COUNT;
    }

    public static int duration(int style) {
        return DURATIONS[style - FIRST];
    }

    public static String fragment(int style, boolean external) {
        return compose(BODIES[style - FIRST], external);
    }

    public static String compose(String fx, boolean external) {
        return (external ? HEAD_EXTERNAL : HEAD_2D) + COMMON + fx + MAIN;
    }

    public static float[] accent(Context context) {
        final float[] hsv = new float[3];
        Color.colorToHSV(context.getColor(android.R.color.system_primary_dark), hsv);
        hsv[1] = hsv[1] < 0.12f ? 0f : Math.max(hsv[1], 0.85f);
        hsv[2] = 1f;
        final int color = Color.HSVToColor(hsv);
        return new float[] {
            Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f
        };
    }

    public static int speed(ContentResolver resolver) {
        return Math.max(SPEED_MIN, Math.min(SPEED_MAX, Settings.System.getIntForUser(
                resolver, SPEED, 100, UserHandle.USER_CURRENT)));
    }

    public static boolean shuffles(ContentResolver resolver) {
        return Settings.System.getIntForUser(resolver, SHUFFLE, 0,
                UserHandle.USER_CURRENT) != 0;
    }

    public static boolean replacesAodAnimation(ContentResolver resolver) {
        if (Settings.System.getIntForUser(resolver, WITH_AOD, 1,
                UserHandle.USER_CURRENT) == 0) {
            return false;
        }
        return shuffles(resolver) || Settings.System.getIntForUser(resolver,
                Settings.System.SCREEN_OFF_ANIMATION, 0, UserHandle.USER_CURRENT) != 0;
    }
}
