/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.charging

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.os.BatteryManager
import android.os.Build
import android.util.Log
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class LightningView(context: Context) : RrChargingView(context) {

    override val durationMs = 5200L
    override val scrimAlpha = 0.72f

    private val battery = context.getSystemService(BatteryManager::class.java)
    private val seed = 1f + Random.nextInt(48)
    private val glow = vivid(context)
    private val hot = context.getColor(android.R.color.system_accent1_10)
    private val arc = blend(glow, hot, 0.4f)
    private val tint = context.getColor(android.R.color.system_accent1_50)
    private val shaderPaint = Paint()
    private val wash = Paint()
    private val halo =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = glow
        }
    private val line =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    private val path = Path()
    private val oval = RectF()
    private var blurred = 0f
    private var current: String? = null
    private var sampledAt = 0f
    private var sampling = false

    private var unit = 0f
    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    private var ax = 0f
    private var ay = 0f
    private var span = 0f
    private var hit = 0f
    private var amp = 0f
    private var head = 0f
    private var power = 0f
    private var fine = 0f
    private var boltCore = 0f
    private var boltSigma = 0f
    private var settled = 0f
    private var ignite = 0f
    private var fill = 0f
    private var crackle = 0f
    private var runner = 0f
    private var ringSigma = 0f
    private var flare = 0f
    private var tinted: RuntimeShader? = null

    override fun drawFrame(canvas: Canvas) {
        unit = u
        if (unit <= 0f) return
        measure()
        if (t >= STRIKE) {
            val flash = FLASH * exp(-(t - STRIKE) / FLASH_MS)
            if (flash > 0.004f) {
                wash.color = tint
                wash.alpha = (255 * flash).roundToInt()
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), wash)
            }
        }
        if (!drawShader(canvas)) drawPaint(canvas)
        drawReadout(canvas)
        if (inProgress) sample()
    }

    private fun measure() {
        cx = width / 2f
        cy = tileTop + 168f * unit
        radius = 46f * unit
        val dx = portXPx - cx
        val dy = portYPx - cy
        val far = max(hypot(dx, dy), 1f)
        ax = -dx / far
        ay = -dy / far
        span = far - radius
        hit = fract(atan2(dy, dx) / TAU + 0.25f)
        amp = min(0.085f * span, 14f * unit)

        val struck = t >= STRIKE
        val strikes =
            when (speed) {
                SPEED_SUPER -> SUPER
                SPEED_FAST -> FAST
                else -> NORMAL
            }
        var last = 0
        power = 0f
        if (struck) {
            for (i in strikes.indices) {
                val since = t - STRIKE - strikes[i]
                if (since < 0f) break
                power = max(power, PEAKS[i] * exp(-since / DECAY_MS))
                last = i
            }
        } else if (t >= LEADER) {
            power = 0.3f + 0.14f * hash(floor(t / 55f) + seed)
        }
        if (span < 8f * unit) power = 0f
        head =
            if (struck) {
                1f
            } else {
                val step = ramp(LEADER, STRIKE) * 10f
                0.93f * (floor(step) + smooth(0.55f, 1f, fract(step))) / 10f
            }
        fine = seed * 3.1f + if (struck) 100f + 13f * last else 7f * floor(t / 70f)
        boltCore = if (struck) unit * (0.5f + 1.4f * power) else 0.5f * unit
        boltSigma = if (struck) unit * (2.2f + 4.2f * power) else 2f * unit
        settled = STRIKE + strikes.last() + DECAY_MS * ln(PEAKS[strikes.size - 1] / FAINT)

        ignite = 1.1f * easeOut(ramp(STRIKE, STRIKE + 300f))
        fill = level.coerceIn(0, 100) / 100f * easeInOut(ramp(FILL_START, FILL_END))
        val calm = 1f - ramp(STRIKE, STRIKE + 2100f)
        crackle = if (struck) max(calm * calm, 0.6f * power) else 0f
        runner = -1f
        if (t >= FILL_END + 200f && t < durationMs - 200f) {
            val phase = (t - FILL_END - 200f) % tempo(1500f, 1100f, 800f)
            if (phase < RUN_MS) runner = phase / RUN_MS * (fill + RUN_TAIL)
        }
        ringSigma = unit * (2.4f + 2.6f * crackle)
        flare = if (t >= FILL_START) 0.9f * (1f - ramp(FILL_END, FILL_END + 340f)) else 0f
    }

    private fun drawShader(canvas: Canvas): Boolean {
        if (shaderFailed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            !canvas.isHardwareAccelerated) {
            return false
        }
        return try {
            val built = compiled ?: RuntimeShader(SHADER).also { compiled = it }
            if (tinted !== built) {
                built.setColorUniform("iColor", glow)
                built.setColorUniform("iHot", hot)
                tinted = built
            }
            shaderPaint.shader = built
            shade(canvas, built)
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Lightning shader failed, drawing with paint", e)
            shaderFailed = true
            compiled = null
            shaderPaint.shader = null
            false
        }
    }

    private fun shade(canvas: Canvas, shader: RuntimeShader) {
        val struck = t >= STRIKE
        if (power >= FAINT) {
            val px = portXPx
            val py = portYPx
            val qx = px + ax * span
            val qy = py + ay * span
            shader.setFloatUniform("iKind", 1f)
            shader.setFloatUniform("iGeo", px, py, qx, qy)
            shader.setFloatUniform("iArgs", head, power, seed, fine)
            shader.setFloatUniform("iLook", boltCore, boltSigma, amp, 1f)
            shader.setFloatUniform("iMore", if (struck) 0f else TIP, 0f, 0f, 0f)
            val pad = 4f * boltSigma
            val side = 1.75f * amp + 0.14f * span + pad
            canvas.drawRect(
                max(min(px, qx) - abs(ax) * pad - abs(ay) * side, 0f),
                max(min(py, qy) - abs(ay) * pad - abs(ax) * side, 0f),
                min(max(px, qx) + abs(ax) * pad + abs(ay) * side, width.toFloat()),
                min(max(py, qy) + abs(ay) * pad + abs(ax) * side, height.toFloat()),
                shaderPaint,
            )
        }
        val bloom = if (struck && power >= FAINT) power else 0f
        val haze = if (struck) 0.25f + 0.75f * exp(-(t - STRIKE) / 420f) else 0f
        shader.setFloatUniform("iKind", 2f)
        shader.setFloatUniform("iGeo", cx, cy, radius, hit)
        shader.setFloatUniform("iArgs", ignite, fill, crackle, runner)
        shader.setFloatUniform("iLook", RING_HALF * unit, ringSigma, 1f + floor(t / 50f), 1f)
        shader.setFloatUniform("iMore", flare, haze, bloom, TRACK * ramp(120f, 480f))
        var reach = 4f * ringSigma + 0.05f * radius
        if (flare > 0f) reach = max(reach, 0.24f * radius)
        if (bloom > 0f) reach = max(reach, 0.9f * radius)
        reach += radius
        canvas.drawRect(cx - reach, cy - reach, cx + reach, cy + reach, shaderPaint)
    }

    private fun drawPaint(canvas: Canvas) {
        if (blurred != unit) {
            blurred = unit
            halo.maskFilter = BlurMaskFilter(4f * unit, BlurMaskFilter.Blur.NORMAL)
        }
        val struck = t >= STRIKE
        if (power >= FAINT) {
            path.rewind()
            for (i in 0..MAIN_STEPS) {
                val s = head * i / MAIN_STEPS
                point(i == 0, s, sway(s))
            }
            stroke(canvas, boltCore, power)
            fork(canvas, 0.33f, 0.5f, 0.27f, 5f)
            fork(canvas, 0.58f, -0.62f, 0.22f, 9f)
            if (struck) {
                halo.strokeWidth = 0.9f * radius
                halo.alpha = (200 * power).roundToInt()
                canvas.drawPoint(portXPx + ax * span, portYPx + ay * span, halo)
            }
        }
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius)
        line.strokeWidth = 2f * RING_HALF * unit
        line.color = glow
        line.alpha = (255 * TRACK * ramp(120f, 480f)).roundToInt()
        canvas.drawOval(oval, line)
        if (ignite > 0f) {
            val sweep = 180f * min(ignite, 1f)
            line.alpha = (255 * (0.2f + 0.7f * crackle)).roundToInt()
            canvas.drawArc(oval, hit * 360f - 90f - sweep, 2f * sweep, false, line)
        }
        if (fill <= 0f) return
        halo.strokeWidth = 2f * RING_HALF * unit + ringSigma
        halo.alpha = 150
        canvas.drawArc(oval, -90f, 360f * fill, false, halo)
        line.color = arc
        canvas.drawArc(oval, -90f, 360f * fill, false, line)
        if (flare > 0f) {
            val turn = fill * TAU
            halo.strokeWidth = 0.24f * radius
            halo.alpha = (255 * flare).roundToInt()
            canvas.drawPoint(cx + radius * sin(turn), cy - radius * cos(turn), halo)
        }
        val from = max(runner - RUN_TAIL, 0f)
        val to = min(runner, fill)
        if (to > from) {
            line.color = hot
            canvas.drawArc(oval, 360f * from - 90f, 360f * (to - from), false, line)
        }
    }

    private fun fork(canvas: Canvas, at: Float, lean: Float, reach: Float, salt: Float) {
        if (head <= at) return
        val end = min(at + reach, head)
        val root = sway(at)
        path.rewind()
        for (i in 0..FORK_STEPS) {
            val s = at + (end - at) * i / FORK_STEPS
            val grown = (s - at) / reach
            val wander = 0.45f * amp * grown * jag(s * 23f + fine + salt)
            point(i == 0, s, root + lean * (s - at) * span + wander)
        }
        stroke(canvas, boltCore * 0.55f, power * 0.5f)
    }

    private fun point(first: Boolean, s: Float, off: Float) {
        val x = portXPx + ax * s * span - ay * off
        val y = portYPx + ay * s * span + ax * off
        if (first) path.moveTo(x, y) else path.lineTo(x, y)
    }

    private fun stroke(canvas: Canvas, half: Float, strength: Float) {
        val a = strength.coerceAtMost(1f)
        halo.strokeWidth = 2f * half + boltSigma
        halo.alpha = (150 * a).roundToInt()
        line.strokeWidth = 2f * half
        line.color = hot
        line.alpha = (255 * a).roundToInt()
        canvas.drawPath(path, halo)
        canvas.drawPath(path, line)
    }

    private fun drawReadout(canvas: Canvas) {
        val pin = ramp(STRIKE + 40f, STRIKE + 340f)
        if (pin > 0f) {
            val scale = 1.14f - 0.14f * easeOut(pin)
            canvas.save()
            canvas.scale(scale, scale, cx, cy)
            drawPercent(canvas, cx, cy + 10.5f * unit, 30f * unit, (fill * 100f).roundToInt(), pin)
            canvas.restore()
        }
        val baseline = cy + radius + 30f * unit
        drawLabel(canvas, cx, baseline, 11.5f * unit, ramp(settled - 60f, settled + 320f))
        val amps = current ?: return
        val shown = ramp(settled + 180f, settled + 560f)
        if (shown <= 0f) return
        labelPaint.textSize = 10f * unit
        labelPaint.alpha = (150 * shown).roundToInt()
        canvas.drawText(amps, cx, baseline + 17f * unit, labelPaint)
    }

    private fun sample() {
        val battery = battery ?: return
        if (sampling || (t >= sampledAt && t - sampledAt < SAMPLE_MS)) return
        sampledAt = t
        sampling = true
        SAMPLER.execute {
            val reading =
                try {
                    read(battery)
                } catch (e: RuntimeException) {
                    null
                }
            post {
                sampling = false
                current = reading
            }
        }
    }

    private fun read(battery: BatteryManager): String? {
        val status = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS)
        if (status != BatteryManager.BATTERY_STATUS_CHARGING) return null
        val raw = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (raw == Int.MIN_VALUE) return null
        val size = abs(raw)
        val milliamps = if (size > MICRO_ABOVE) size / 1000f else size.toFloat()
        return when {
            milliamps < MIN_MA || milliamps > MAX_MA -> null
            milliamps >= 1000f -> String.format(Locale.getDefault(), "%.1f A", milliamps / 1000f)
            else -> String.format(Locale.getDefault(), "%.0f mA", milliamps)
        }
    }

    private fun sway(s: Float): Float {
        val env = smooth(0f, 0.14f, s) * (1f - smooth(0.86f, 1f, s))
        return env * amp * (jag(s * 4.3f + seed) + 0.3f * jag(s * 17f + fine))
    }

    private fun jag(x: Float): Float {
        val cell = floor(x)
        val a = hash(cell) * 2f - 1f
        val b = hash(cell + 1f) * 2f - 1f
        return a + (b - a) * (x - cell)
    }

    private fun hash(n: Float): Float {
        var p = fract(n * 0.1031f)
        p *= p + 33.33f
        p *= p + p
        return fract(p)
    }

    private fun fract(x: Float) = x - floor(x)

    private fun vivid(context: Context): Int {
        val hsv = FloatArray(3)
        var best = Color.WHITE
        var score = -1f
        for (id in SCALE) {
            val color = context.getColor(id)
            Color.colorToHSV(color, hsv)
            val s = hsv[1] * hsv[2] + 0.2f * hsv[2]
            if (s > score) {
                score = s
                best = color
            }
        }
        return best
    }

    private fun blend(a: Int, b: Int, f: Float) =
        Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).roundToInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).roundToInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).roundToInt(),
        )

    private fun smooth(from: Float, to: Float, x: Float): Float {
        val k = ((x - from) / (to - from)).coerceIn(0f, 1f)
        return k * k * (3f - 2f * k)
    }

    private companion object {
        const val TAG = "LightningView"
        const val TAU = 6.2831855f
        const val LEADER = 280f
        const val STRIKE = 760f
        const val FILL_START = 920f
        const val FILL_END = 2320f
        const val DECAY_MS = 140f
        const val FAINT = 0.02f
        const val FLASH = 0.2f
        const val FLASH_MS = 85f
        const val TIP = 0.9f
        const val TRACK = 0.1f
        const val RING_HALF = 1.1f
        const val RUN_MS = 560f
        const val RUN_TAIL = 0.1f
        const val SAMPLE_MS = 600f
        const val MICRO_ABOVE = 20_000
        const val MIN_MA = 50f
        const val MAX_MA = 20_000f
        const val MAIN_STEPS = 56
        const val FORK_STEPS = 10
        val NORMAL = floatArrayOf(0f, 190f)
        val FAST = floatArrayOf(0f, 170f, 350f)
        val SUPER = floatArrayOf(0f, 150f, 310f, 520f)
        val PEAKS = floatArrayOf(1f, 0.7f, 0.55f, 0.45f)
        val SAMPLER = ThreadPoolExecutor(0, 1, 2L, TimeUnit.SECONDS, LinkedBlockingQueue())
        val SCALE =
            intArrayOf(
                android.R.color.system_accent1_100,
                android.R.color.system_accent1_200,
                android.R.color.system_accent1_300,
                android.R.color.system_accent1_400,
                android.R.color.system_accent1_500,
                android.R.color.system_accent1_600,
            )
        var shaderFailed = false
        var compiled: RuntimeShader? = null
        const val SHADER =
            """
            uniform float iKind;
            uniform float4 iGeo;
            uniform float4 iArgs;
            uniform float4 iLook;
            uniform float4 iMore;
            layout(color) uniform half4 iColor;
            layout(color) uniform half4 iHot;

            const float TAU = 6.2831853;

            float hash(float n) {
                float p = fract(n * 0.1031);
                p *= p + 33.33;
                p *= p + p;
                return fract(p);
            }

            float2 jag(float x) {
                float i = floor(x);
                float a = hash(i) * 2.0 - 1.0;
                float b = hash(i + 1.0) * 2.0 - 1.0;
                return float2(mix(a, b, x - i), b - a);
            }

            float bump(float2 p, float reach) {
                float q = max(1.0 - dot(p, p) / (reach * reach), 0.0);
                return q * q;
            }

            float2 channel(float s) {
                float env = smoothstep(0.0, 0.14, s) * (1.0 - smoothstep(0.86, 1.0, s));
                float2 big = jag(s * 4.3 + iArgs.z);
                float2 fine = jag(s * 17.0 + iArgs.w);
                return env * iLook.z * float2(big.x + 0.3 * fine.x, big.y * 4.3 + fine.y * 5.1);
            }

            float2 lit(float d, float g, float core, float weight) {
                float cov = clamp(core - d + 0.5, 0.0, 1.0);
                float glow = exp(-g * g / (2.0 * iLook.y * iLook.y));
                return weight * float2(cov, cov + (1.0 - cov) * 0.6 * glow);
            }

            float2 fork(float raw, float across, float len, float4 limb) {
                float at = limb.x;
                float lean = limb.y;
                float span = limb.z;
                float head = min(iArgs.x, 1.0);
                if (head <= at) {
                    return float2(0.0);
                }
                float s = clamp(raw, at, min(at + span, head));
                float q = (s - at) / span;
                float off = channel(at).x + lean * (s - at) * len +
                        0.45 * iLook.z * q * jag(s * 23.0 + iArgs.w + limb.w).x;
                float d = length(float2((across - off) / sqrt(1.0 + lean * lean), (raw - s) * len));
                return lit(d, d, iLook.x * 0.55, 0.62 * (1.0 - 0.75 * q));
            }

            float4 bolt(float2 xy) {
                float2 axis = iGeo.zw - iGeo.xy;
                float len = max(length(axis), 1.0);
                float2 dir = axis / len;
                float2 rel = xy - iGeo.xy;
                float raw = dot(rel, dir) / len;
                float across = dot(rel, float2(-dir.y, dir.x));
                float head = min(iArgs.x, 1.0);
                float s = clamp(raw, 0.0, head);
                float2 c = channel(s);
                float gap = across - c.x;
                float past = (raw - s) * len;
                float g = length(float2(gap, past));
                float d = length(float2(gap / sqrt(1.0 + c.y * c.y / (len * len)), past));
                float2 v = lit(d, g, iLook.x, 1.0);
                v = max(v, fork(raw, across, len, float4(0.33, 0.5, 0.27, 5.0)));
                v = max(v, fork(raw, across, len, float4(0.58, -0.62, 0.22, 9.0)));
                float behind = (head - s) * len;
                float tip = iMore.x *
                        exp(-(g * g / 18.0 + behind * behind / 32.0) / (iLook.y * iLook.y));
                float a = clamp(iArgs.y * v.y + tip, 0.0, 1.0);
                float hot = clamp(iArgs.y * v.x + tip, 0.0, 1.0);
                return float4(mix(float3(iColor.rgb), float3(iHot.rgb), hot), a);
            }

            float4 ring(float2 xy) {
                float2 v = xy - iGeo.xy;
                float r = length(v);
                float radius = iGeo.z;
                float turn = fract(atan(v.y, v.x) / TAU + 0.25);
                float away = abs(fract(turn - iGeo.w + 0.5) - 0.5) * 2.0;
                float live = 1.0 - smoothstep(iArgs.x - 0.08, iArgs.x, away);
                float cell = turn * 36.0;
                float i = floor(cell);
                float lo = hash(mod(i, 36.0) + iLook.z);
                float hi = hash(mod(i + 1.0, 36.0) + iLook.z);
                float wob = mix(lo, hi, cell - i) - 0.5;
                float d = abs(r - radius - iArgs.z * radius * 0.09 * wob * live);
                float fill = iArgs.y;
                float edge = smoothstep(fill - 0.002, fill + 0.002, turn);
                float arc = step(0.001, fill) * (1.0 - edge);
                float cov = clamp(iLook.x - d + 0.5, 0.0, 1.0);
                float glow = exp(-d * d / (2.0 * iLook.y * iLook.y));
                float track = max(live * (0.2 + 0.7 * iArgs.z), iMore.w);
                float back = iArgs.w - turn;
                float run = (back >= 0.0 && back < 0.1) ? arc * (1.0 - back / 0.1) : 0.0;
                float body = max(track, arc);
                float shine = max(arc * (0.55 + 0.45 * run), track * iArgs.z);
                float a = body * cov + (1.0 - cov) * 0.6 * glow * shine;
                float2 tip = iGeo.xy + radius * float2(sin(fill * TAU), -cos(fill * TAU));
                float2 hit = iGeo.xy + radius * float2(sin(iGeo.w * TAU), -cos(iGeo.w * TAU));
                float flare = iMore.x * bump(xy - tip, 0.24 * radius) * step(0.001, fill);
                float bloom = iMore.z * bump(xy - hit, 0.9 * radius);
                float haze = iMore.y * 0.24 * bump(v, radius);
                float heat = max(arc * (0.35 + 0.65 * run), iArgs.z * live);
                float hot = cov * heat + flare + 0.7 * bloom;
                float extra = clamp(flare + bloom, 0.0, 1.0);
                a = 1.0 - (1.0 - clamp(a, 0.0, 1.0)) * (1.0 - extra) * (1.0 - haze);
                return float4(mix(float3(iColor.rgb), float3(iHot.rgb), clamp(hot, 0.0, 1.0)), a);
            }

            half4 main(float2 xy) {
                float4 c;
                if (iKind > 1.5) {
                    c = ring(xy);
                } else {
                    c = bolt(xy);
                }
                float n = fract(52.9829189 * fract(dot(xy, float2(0.06711056, 0.00583715))));
                float a = clamp(c.a + (n - 0.5) / 255.0, 0.0, 1.0) * step(0.002, c.a) * iLook.w;
                return half4(half3(c.rgb * a), half(a));
            }
        """
    }
}
