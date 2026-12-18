/*
 * SPDX-FileCopyrightText: eddro22
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 64 log-spaced bands of what's playing, 0 to 1, eased from one spectrum to the next: they come
 * at 20 a second and the island draws 30. Main thread, but for [hear]. Times are uptime in ms.
 */
class SpectrumBands {
    private val heard = FloatArray(COUNT)
    private var heardAt = 0L
    private var soundAt = 0L
    private var mags = FloatArray(0)
    private var edges = FloatArray(0)
    private val value = FloatArray(COUNT)
    private var at = 0L

    /** Where the drifting colours and shapes are; it stands still with the music. */
    var phase = 0f
        private set
    /** Every band has come to rest. */
    var quiet = true
        private set
    var playing = false

    /** Music plays, but none of it has come through yet, or for a while. */
    fun deaf(now: Long): Boolean = playing && synchronized(heard) { now - soundAt > DEAF_MS }

    /** The bands move by themselves. */
    fun moving(now: Long): Boolean = !quiet || (playing && !deaf(now))

    /** Takes a Visualizer's spectrum, on any thread. Whether it's the first sound after none. */
    fun hear(fft: ByteArray, now: Long): Boolean {
        val bins = fft.size / 2
        if (bins < 4) return false
        if (mags.size != bins) {
            mags = FloatArray(bins)
            val top = bins * 2 / 3f
            edges = FloatArray(COUNT + 1) { top.pow(it / COUNT.toFloat()) }
        }
        var loudest = 0f
        for (k in 1 until bins) {
            mags[k] = hypot(fft[2 * k].toFloat(), fft[2 * k + 1].toFloat())
            loudest = max(loudest, mags[k])
        }
        synchronized(heard) {
            for (b in 0 until COUNT) {
                val m = magnitude(edges[b], edges[b + 1]) * (1f + TILT * b / COUNT)
                heard[b] = (m / FULL).pow(CURVE).coerceAtMost(1f)
            }
            heardAt = now
            if (loudest <= SILENT) return false
            val first = now - soundAt > DEAF_MS
            soundAt = now
            return first
        }
    }

    /** Takes [COUNT] bands as they are, for a made-up beat. */
    fun hear(bands: FloatArray, now: Long) = synchronized(heard) {
        bands.copyInto(heard)
        heardAt = now
        soundAt = now
    }

    /** The loudest bin from [lo] to [hi], or between two bins where the low bands share one. */
    private fun magnitude(lo: Float, hi: Float): Float {
        if (hi - lo < 1f) {
            val mid = (lo + hi) / 2f
            val k = mid.toInt()
            return mags[k] + (mags[k + 1] - mags[k]) * (mid - k)
        }
        var m = 0f
        for (k in ceil(lo).toInt() until max(ceil(hi), ceil(lo) + 1f).toInt()) m = max(m, mags[k])
        return m
    }

    /** Moves the bands on to [now], once for everything drawn in a frame. */
    fun step(now: Long) {
        val since = now - at
        if (since < MIN_STEP_MS) return
        at = now
        val dt = if (since > GAP_MS) STEP_MS else since.toFloat()
        val steps = dt / STEP_MS
        val rise = 1f - (1f - RISE).pow(steps)
        val fall = 1f - (1f - if (playing) FALL else REST).pow(steps)
        if (playing) phase += dt / 1000f * PHASE_PER_S
        var still = true
        synchronized(heard) {
            val on = playing && now - heardAt < STALE_MS
            for (b in 0 until COUNT) {
                val want = if (on) heard[b] else 0f
                val v = value[b] + (want - value[b]) * if (want > value[b]) rise else fall
                value[b] = if (v < FLOOR) 0f else v
                if (value[b] > 0f) still = false
            }
        }
        quiet = still
    }

    /** The loudest band in group [i] of [n]. */
    fun loudest(i: Int, n: Int): Float {
        val lo = i * COUNT / n
        val hi = max(lo + 1, (i + 1) * COUNT / n).coerceAtMost(COUNT)
        var m = 0f
        for (k in lo until hi) m = max(m, value[k])
        return m
    }

    companion object {
        const val COUNT = 64
        private const val STEP_MS = 33f
        private const val MIN_STEP_MS = 15L
        private const val GAP_MS = 400L
        private const val STALE_MS = 400L
        private const val DEAF_MS = 2500L
        private const val SILENT = 2f
        /** A bin this strong fills its band; the treble gets a lift. */
        private const val FULL = 110f
        private const val CURVE = 0.8f
        private const val TILT = 1.2f
        // Per step of 33 ms.
        private const val RISE = 0.65f
        private const val FALL = 0.18f
        private const val REST = 0.3f
        private const val FLOOR = 0.004f
        private const val PHASE_PER_S = 1.6f
    }
}

/** The colours along a spectrum, from its lowest band at 0 to its highest at 1. */
class SpectrumPalette {
    private var mode = -1
    private var accent = 0
    private var album = 0
    private var second = 0
    private var stops = WHEEL
    /** How much of the stops a spectrum covers, how far they run with the phase, and where they are. */
    private var span = 1f
    private var drift = 0f
    private var shift = 0f
    private val wheel: Boolean get() = stops === WHEEL

    private var ramp: LinearGradient? = null
    private var rampWidth = 0f
    private var rampShift = 0f
    private val matrix = Matrix()

    fun set(mode: Int, accent: Int, album: Int, second: Int) {
        if (mode == this.mode && accent == this.accent && album == this.album && second == this.second) return
        this.mode = mode
        this.accent = accent
        this.album = album
        this.second = second
        stops = when (mode) {
            ACCENT -> intArrayOf(accent, accent)
            MONET -> intArrayOf(accent, neighbour(accent))
            CRIMSON -> CRIMSON_RAMP
            CYBER -> CYBER_RAMP
            AURORA -> AURORA_RAMP
            SOLAR -> SOLAR_RAMP
            PRISM, RAINBOW -> WHEEL
            else -> intArrayOf(album, second)
        }
        span = if (mode == PRISM) 240f / 360f else 1f
        drift = if (mode == PRISM) 55f / 360f else 0f
        ramp = null
    }

    fun drift(phase: Float) {
        shift = (drift * phase).let { it - floor(it) }
    }

    fun at(t: Float): Int {
        var f = t.coerceIn(0f, 1f) * span + shift
        if (wheel) f -= floor(f)
        f *= stops.size - 1
        val i = f.toInt().coerceAtMost(stops.size - 2)
        return IslandRenderer.blend(stops[i], stops[i + 1], f - i)
    }

    /** The same colours across [width] px. */
    fun across(width: Float): Shader {
        val fresh = ramp == null
        val shader = ramp ?: LinearGradient(0f, 0f, 1f, 0f, stops, null,
            if (wheel) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP).also { ramp = it }
        if (fresh || rampWidth != width || rampShift != shift) {
            rampWidth = width
            rampShift = shift
            matrix.setTranslate(-shift, 0f)
            matrix.postScale(width / span, 1f)
            shader.setLocalMatrix(matrix)
        }
        return shader
    }

    private fun neighbour(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + 42f) % 360f
        hsv[1] = 0.5f
        hsv[2] = 1f
        return IslandRenderer.blend(Color.HSVToColor(hsv), Color.WHITE, 0.12f)
    }

    companion object {
        const val ALBUM = 0
        const val ACCENT = 1
        /** The accent into its neighbour. */
        const val MONET = 2
        const val CRIMSON = 3
        const val CYBER = 4
        const val AURORA = 5
        const val SOLAR = 6
        /** A hue range that drifts. */
        const val PRISM = 7
        const val RAINBOW = 8

        private val CRIMSON_RAMP = intArrayOf(0xFFFF003F.toInt(), 0xFFFF8FA6.toInt())
        private val CYBER_RAMP =
            intArrayOf(0xFF00F0FF.toInt(), 0xFF8B5CF6.toInt(), 0xFFFF2E93.toInt())
        private val AURORA_RAMP =
            intArrayOf(0xFF00F5A0.toInt(), 0xFF00D9F5.toInt(), 0xFF7B61FF.toInt())
        private val SOLAR_RAMP =
            intArrayOf(0xFFFFE066.toInt(), 0xFFFF7B00.toInt(), 0xFFFF1E56.toInt())
        /** Every hue at 72%, 60 degrees apart: what lies between two of them is a straight blend. */
        private val WHEEL = intArrayOf(0xFFFF4747.toInt(), 0xFFFFFF47.toInt(), 0xFF47FF47.toInt(),
            0xFF47FFFF.toInt(), 0xFF4747FF.toInt(), 0xFFFF47FF.toInt(), 0xFFFF4747.toInt())
    }
}

/**
 * Draws a spectrum in twelve styles: in the pill, on the music card's seek line or round its
 * cover. What it draws with is made once and kept.
 */
class IslandSpectrum(private val density: Float) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val v = FloatArray(SpectrumBands.COUNT)
    private val peaks = FloatArray(SpectrumBands.COUNT)
    private var takenAt = 0L
    private val a = FloatArray(SpectrumBands.COUNT)
    private val b = FloatArray(SpectrumBands.COUNT)
    private val edge = Path()
    private val body = Path()
    private var fade = 1f
    private var from = 0f
    private var to = 0f

    private var bars: ComposeShader? = null
    private var barsRamp: Shader? = null
    private var barsHeight = 0f
    private var halo: RadialGradient? = null
    private var core: LinearGradient? = null
    private var blobOuter = 0
    private var blobInner = 0
    private var blobMiddle = 0
    private var blobSize = 0f

    private fun dp(v: Float) = v * density

    /** The caps over [PEAKS] have all come down. */
    val resting: Boolean
        get() {
            for (p in peaks) if (p > 0.002f) return false
            return true
        }

    private fun take(bands: SpectrumBands, n: Int, now: Long) {
        val steps = if (takenAt == 0L) 1f else ((now - takenAt) / 33f).coerceIn(0f, 4f)
        takenAt = now
        for (i in 0 until n) {
            v[i] = bands.loudest(i, n)
            peaks[i] = max(v[i], peaks[i] - 0.018f * steps)
        }
        peaks.fill(0f, n)
    }

    /**
     * Draws [style] with [n] bands in [w] by [h] px from ([x], [y]). What is past [lit], where
     * the song is, waits dimmed. [compact] suits the pill.
     */
    fun line(
        c: Canvas, style: Int, bands: SpectrumBands, palette: SpectrumPalette,
        x: Float, y: Float, w: Float, h: Float, now: Long,
        n: Int = BANDS[style], alpha: Float = 1f, lit: Float = w, compact: Boolean = false,
    ) {
        if (alpha <= 0f || w <= 0f || h <= 0f) return
        take(bands, n, now)
        palette.drift(bands.phase)
        c.save()
        c.translate(x, y)
        if (lit >= w) {
            from = -w
            to = 2f * w
            fade = alpha
            draw(c, style, n, w, h, palette, bands.phase, compact)
        } else {
            part(c, -dp(8f), lit, alpha, style, n, w, h, palette, bands.phase)
            part(c, lit, w + dp(8f), alpha * WAITING, style, n, w, h, palette, bands.phase)
        }
        c.restore()
    }

    private fun part(c: Canvas, from: Float, to: Float, alpha: Float, style: Int, n: Int, w: Float,
        h: Float, p: SpectrumPalette, phase: Float) {
        if (to <= from) return
        this.from = from
        this.to = to
        fade = alpha
        c.save()
        c.clipRect(from, -dp(6f), to, h + dp(4f))
        draw(c, style, n, w, h, p, phase, compact = false)
        c.restore()
    }

    private fun draw(c: Canvas, style: Int, n: Int, w: Float, h: Float, p: SpectrumPalette,
        phase: Float, compact: Boolean) {
        when (style) {
            MIRROR -> drawMirror(c, n, w, h, p)
            PEAKS -> drawPeaks(c, n, w, h, p, compact)
            WAVE -> drawWave(c, n, w, h, p)
            AURORA -> drawAurora(c, n, w, h, p, phase)
            PULSE -> drawPulse(c, n, w, h, p, compact)
            HELIX -> drawHelix(c, n, w, h, p, phase)
            DOTS -> drawDots(c, n, w, h, p, compact)
            MATRIX -> drawMatrix(c, n, w, h, p, compact)
            else -> drawBars(c, n, w, h, p, compact)
        }
    }

    /** Draws a round [style] around ([cx], [cy]), from a cover of radius [inner] out to [outer]. */
    fun ring(
        c: Canvas, style: Int, bands: SpectrumBands, palette: SpectrumPalette,
        cx: Float, cy: Float, outer: Float, inner: Float, now: Long, alpha: Float = 1f,
    ) {
        if (alpha <= 0f || outer <= inner) return
        val n = BANDS[style]
        take(bands, n, now)
        palette.drift(bands.phase)
        fade = alpha
        c.save()
        c.translate(cx, cy)
        when (style) {
            ORBIT -> drawOrbit(c, n, outer, inner, palette, bands.phase)
            BLOB -> drawBlob(c, n, outer, inner, palette, bands.phase)
            else -> drawRadial(c, n, outer, inner, palette)
        }
        c.restore()
    }

    private fun tint(color: Int, alpha: Float = 1f) = IslandRenderer.withAlpha(color, alpha * fade)

    private fun box(c: Canvas, color: Int, x: Float, y: Float, w: Float, h: Float, r: Float) {
        fill.shader = null
        fill.color = color
        c.drawRoundRect(x, y, x + w, y + h, r, r, fill)
    }

    private fun dot(c: Canvas, color: Int, x: Float, y: Float, r: Float) {
        fill.shader = null
        fill.color = color
        c.drawCircle(x, y, r, fill)
    }

    private fun pen(color: Int, width: Float): Paint {
        stroke.shader = null
        stroke.color = color
        stroke.strokeWidth = width
        return stroke
    }

    private fun pen(shader: Shader, alpha: Float, width: Float): Paint {
        stroke.shader = shader
        stroke.alpha = (255 * alpha * fade).roundToInt()
        stroke.strokeWidth = width
        return stroke
    }

    private fun wash(shader: Shader, alpha: Float): Paint {
        fill.shader = shader
        fill.alpha = (255 * alpha * fade).roundToInt()
        return fill
    }

    /** A smooth line through [n] points [step] apart, at heights [y]. */
    private fun Path.through(y: FloatArray, n: Int, step: Float) {
        rewind()
        moveTo(0f, y[0])
        for (i in 1 until n) {
            val x = (i - 1) * step
            quadTo(x, y[i - 1], x + step / 2f, (y[i - 1] + y[i]) / 2f)
        }
        lineTo((n - 1) * step, y[n - 1])
    }

    private fun drawBars(c: Canvas, n: Int, w: Float, h: Float, p: SpectrumPalette, compact: Boolean) {
        val slot = w / n
        val bw = slot * 0.62f
        for (i in 0 until n) {
            val x = i * slot + (slot - bw) / 2f
            if (x + bw < from || x > to) continue
            val tall = max(bw, v[i] * h)
            box(c, tint(p.at(i / (n - 1f))), x, if (compact) (h - tall) / 2f else h - tall, bw, tall, bw / 2f)
        }
    }

    private fun drawMirror(c: Canvas, n: Int, w: Float, h: Float, p: SpectrumPalette) {
        val slot = w / n
        val bw = slot * 0.58f
        val cy = h / 2f
        for (i in 0 until n) {
            val x = i * slot + (slot - bw) / 2f
            if (x + bw < from || x > to) continue
            val tall = max(bw / 2f, v[i] * cy)
            val color = p.at(i / (n - 1f))
            box(c, tint(color), x, cy - tall, bw, tall, bw / 2f)
            box(c, tint(color, 0.4f), x, cy + dp(1f), bw, tall * 0.8f, bw / 2f)
        }
    }

    private fun drawPeaks(c: Canvas, n: Int, w: Float, h: Float, p: SpectrumPalette, compact: Boolean) {
        val slot = w / n
        val bw = slot * 0.6f
        val cap = (0.08f * h).coerceIn(dp(if (compact) 1.4f else 2f), dp(5f))
        val room = h - cap * 1.5f
        val ramp = p.across(w - slot)
        val shader = bars?.takeIf { barsRamp === ramp && barsHeight == h } ?: ComposeShader(ramp,
            LinearGradient(0f, 0f, 0f, h, Color.BLACK, 0x59000000, Shader.TileMode.CLAMP),
            BlendMode.DST_IN).also {
            bars = it
            barsRamp = ramp
            barsHeight = h
        }
        for (i in 0 until n) {
            val x = i * slot + (slot - bw) / 2f
            if (x + bw < from || x > to) continue
            val tall = max(bw * 0.6f, v[i] * room)
            c.save()
            c.translate(slot / 2f, h - tall)
            c.scale(1f, tall / h)
            c.drawRoundRect(x - slot / 2f, 0f, x - slot / 2f + bw, h, bw / 3f, bw / 3f * h / tall,
                wash(shader, 1f))
            c.restore()
            val y = h - max(tall, peaks[i] * room) - cap * 1.4f
            if (!compact) {
                val rim = dp(1f)
                box(c, tint(p.at(i / (n - 1f)), 0.45f), x - rim, y - rim, bw + 2f * rim, cap + 2f * rim, cap)
            }
            box(c, tint(Color.WHITE, 0.92f), x, y, bw, cap, cap / 2f)
        }
    }

    private fun drawWave(c: Canvas, n: Int, w: Float, h: Float, p: SpectrumPalette) {
        val cy = h * 0.55f
        val step = w / (n - 1)
        for (i in 0 until n) {
            a[i] = cy - v[i] * cy * 0.95f
            b[i] = cy + v[i] * cy * 0.6f
        }
        val ramp = p.across(w)
        edge.through(a, n, step)
        body.set(edge)
        for (i in n - 1 downTo 0) body.lineTo(i * step, b[i])
        body.close()
        c.drawPath(body, wash(ramp, 0.35f))
        c.drawPath(edge, pen(ramp, 1f, max(dp(1.6f), h / 30f)))
        edge.through(b, n, step)
        c.drawPath(edge, pen(ramp, 0.5f, max(dp(1.2f), h / 45f)))
    }

    private fun drawAurora(c: Canvas, n: Int, w: Float, h: Float, p: SpectrumPalette, phase: Float) {
        val step = w / (n - 1)
        val ramp = p.across(w)
        for (r in 0 until 3) {
            val drift = phase * (1.1f + 0.45f * r) + 1.8f * r
            val scale = h * 0.62f * (0.85f - 0.16f * r)
            val y0 = h * (0.62f + 0.1f * r)
            for (i in 0 until n) {
                val amp = (v[i] + sin(0.45f * i + drift) * 0.12f).coerceIn(0f, 1f) * scale
                a[i] = (y0 - amp).coerceIn(dp(1.5f), h - dp(1.5f))
            }
            edge.through(a, n, step)
            body.set(edge)
            body.lineTo(w, h)
            body.lineTo(0f, h)
            body.close()
            c.drawPath(body, wash(ramp, 0.26f - 0.05f * r))
            c.drawPath(edge, pen(ramp, 0.9f - 0.22f * r, max(dp(1.4f), h / (24f + 8f * r))))
        }
    }

    private fun drawPulse(c: Canvas, n: Int, w: Float, h: Float, p: SpectrumPalette, compact: Boolean) {
        val cy = h / 2f
        val ramp = p.across(w)
        c.drawLine(0f, cy, w, cy, pen(ramp, 0.2f, dp(1f)))
        edge.rewind()
        edge.moveTo(0f, cy)
        for (i in 0 until n) {
            edge.lineTo(w * (i + 0.5f) / n, cy + (if (i % 2 == 0) -1f else 1f) * v[i] * cy * 0.9f)
        }
        edge.lineTo(w, cy)
        c.drawPath(edge, pen(ramp, 0.3f, if (compact) dp(3f) else max(dp(3.6f), h / 14f)))
        c.drawPath(edge, pen(ramp, 0.95f, if (compact) dp(1.3f) else max(dp(1.6f), h / 36f)))
        c.drawPath(edge, pen(tint(Color.WHITE, 0.55f), if (compact) dp(0.5f) else max(dp(0.7f), h / 64f)))
    }

    private fun drawHelix(c: Canvas, n: Int, w: Float, h: Float, p: SpectrumPalette, phase: Float) {
        val cy = h / 2f
        val step = w / (n - 1)
        for (i in 0 until n) {
            val swing = sin(0.55f * i + 2.2f * phase) * (0.24f + 0.68f * v[i]) * cy
            a[i] = cy + swing
            b[i] = cy - swing
            val x = i * step
            if (x < from - step || x > to + step) continue
            c.drawLine(x, a[i], x, b[i], pen(tint(p.at(i / (n - 1f)),
                (0.25f + 0.55f * v[i]).coerceAtMost(0.85f)), max(dp(1f), 0.12f * step)))
        }
        val ramp = p.across(w)
        val strand = max(dp(1.5f), h / 30f)
        edge.through(a, n, step)
        c.drawPath(edge, pen(ramp, 1f, strand))
        edge.through(b, n, step)
        c.drawPath(edge, pen(ramp, 0.65f, strand * 0.85f))
        val node = (0.2f * step).coerceIn(dp(1.4f), dp(2.8f))
        for (i in 0 until n) {
            val x = i * step
            if (v[i] <= 0.35f || x < from - node || x > to + node) continue
            val color = tint(p.at(i / (n - 1f)))
            dot(c, color, x, a[i], node)
            dot(c, color, x, b[i], node)
            dot(c, tint(Color.WHITE, 0.7f), x, a[i], node / 2f)
            dot(c, tint(Color.WHITE, 0.7f), x, b[i], node / 2f)
        }
    }

    private fun drawDots(c: Canvas, n: Int, w: Float, h: Float, p: SpectrumPalette, compact: Boolean) {
        val sx = w / n
        val rows = if (compact) 4 else max(4, (h / sx * 0.95f).roundToInt())
        val sy = h / rows
        val r = 0.34f * min(sx, sy)
        for (i in 0 until n) {
            val x = (i + 0.5f) * sx
            if (x + r < from || x - r > to) continue
            val lit = (v[i] * rows).roundToInt()
            val color = p.at(i / (n - 1f))
            for (k in 0 until rows) dot(c, tint(color, if (k < lit) 1f else 0.13f), x, h - (k + 0.5f) * sy, r)
        }
    }

    private fun drawMatrix(c: Canvas, n: Int, w: Float, h: Float, p: SpectrumPalette, compact: Boolean) {
        val sx = w / n
        val rows = if (compact) 4 else max(5, (h / sx * 1.45f).roundToInt())
        val sy = h / rows
        val bw = sx * 0.72f
        val bh = sy * 0.6f
        val r = 0.25f * min(bw, bh)
        for (i in 0 until n) {
            val x = i * sx + (sx - bw) / 2f
            if (x + bw < from || x > to) continue
            val lit = (v[i] * rows).roundToInt()
            val color = p.at(i / (n - 1f))
            for (k in 0 until rows) {
                val cell = if (k == lit - 1) IslandRenderer.blend(color, Color.WHITE, 0.65f) else color
                box(c, tint(cell, if (k < lit) 0.42f + 0.58f * (k + 1) / rows else 0.09f),
                    x, h - (k + 1) * sy + (sy - bh) / 2f, bw, bh, r)
            }
        }
    }

    /** The bands run up one side of the cover and down the other, so the ends meet. */
    private fun drawRadial(c: Canvas, n: Int, outer: Float, inner: Float, p: SpectrumPalette) {
        val sw = max(dp(1.2f), TAU * inner / n * 0.55f)
        for (i in 0 until n) {
            val j = if (i < n / 2) i * 2 else (n - 1 - i) * 2 + 1
            val an = TAU * i / n - TAU / 4f
            val end = inner + max(sw * 0.5f, v[j] * (outer - inner))
            c.drawLine(cos(an) * inner, sin(an) * inner, cos(an) * end, sin(an) * end,
                pen(tint(p.at(j / (n - 1f))), sw))
        }
    }

    private fun drawOrbit(c: Canvas, n: Int, outer: Float, inner: Float, p: SpectrumPalette, phase: Float) {
        val third = n / 3
        for (k in 0 until 3) {
            var energy = 0f
            for (i in k * third until (k + 1) * third) energy += v[i] / third
            val r = inner + (outer - inner) * (0.2f + 0.31f * k + 0.12f * energy)
            val color = p.at(k / 2f)
            c.drawCircle(0f, 0f, r,
                pen(tint(color, 0.28f + 0.5f * energy), max(dp(1f), outer * (0.025f + 0.03f * energy))))
            val nodes = 2 + k
            val size = max(dp(1.5f), outer * (0.045f + 0.055f * energy))
            for (j in 0 until nodes) {
                val an = phase * (0.9f + 0.45f * k) * (if (k == 1) -1f else 1f) + TAU * j / nodes
                val x = cos(an) * r
                val y = sin(an) * r
                dot(c, tint(color, 0.35f), x, y, size * 1.9f)
                dot(c, tint(color), x, y, size)
                dot(c, tint(Color.WHITE, 0.92f), x, y, size * 0.65f)
            }
        }
    }

    private fun drawBlob(c: Canvas, n: Int, outer: Float, inner: Float, p: SpectrumPalette, phase: Float) {
        val high = p.at(1f)
        val low = p.at(0f)
        val middle = p.at(0.5f)
        if (halo == null || blobSize != outer || blobOuter != high || blobInner != low || blobMiddle != middle) {
            blobSize = outer
            blobOuter = high
            blobInner = low
            blobMiddle = middle
            halo = RadialGradient(0f, 0f, outer, IslandRenderer.withAlpha(high, 0.6f),
                IslandRenderer.withAlpha(high, 0.28f), Shader.TileMode.CLAMP)
            core = LinearGradient(-outer, -outer, outer, outer, low,
                IslandRenderer.withAlpha(middle, 0.75f), Shader.TileMode.CLAMP)
        }
        shape(n, outer, inner, 0.95f, 0.4f + phase * 0.25f)
        c.drawPath(body, wash(halo!!, 1f))
        shape(n, outer, inner, 0.8f, 0f)
        c.drawPath(body, wash(core!!, 1f))
    }

    private fun shape(n: Int, outer: Float, inner: Float, scale: Float, turn: Float) {
        for (i in 0 until n) {
            val an = TAU * i / n + turn
            val r = inner + (outer - inner) * (0.16f + 0.8f * v[i]) * scale
            a[i] = cos(an) * r
            b[i] = sin(an) * r
        }
        body.rewind()
        body.moveTo((a[0] + a[1]) / 2f, (b[0] + b[1]) / 2f)
        for (i in 1..n) {
            val j = i % n
            val k = (i + 1) % n
            body.quadTo(a[j], b[j], (a[j] + a[k]) / 2f, (b[j] + b[k]) / 2f)
        }
        body.close()
    }

    companion object {
        const val BARS = 0
        const val MIRROR = 1
        const val PEAKS = 2
        const val WAVE = 3
        const val AURORA = 4
        const val PULSE = 5
        const val HELIX = 6
        /** Round styles, like the two after it. */
        const val RADIAL = 7
        const val ORBIT = 8
        const val BLOB = 9
        const val DOTS = 10
        const val MATRIX = 11

        private val BANDS = intArrayOf(34, 34, 28, 22, 24, 44, 26, 40, 24, 14, 34, 34)
        private const val WAITING = 0.34f
        private const val TAU = 2f * PI.toFloat()

        /** Goes round the cover rather than along a line. */
        fun isRing(style: Int) = style in RADIAL..BLOB

        /** The bands [style] has in the pill; 0 when it needs more room. */
        fun pillBands(style: Int) = when (style) {
            MIRROR, DOTS, MATRIX -> 6
            PEAKS -> 5
            PULSE -> 12
            else -> 0
        }
    }
}
