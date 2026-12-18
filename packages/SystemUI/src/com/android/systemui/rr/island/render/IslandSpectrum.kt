/*
 * SPDX-FileCopyrightText: eddro22
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 64 log-spaced bands of what's playing, 0 to 1. */
class SpectrumBands {
    val value = FloatArray(COUNT)

    private fun edge(b: Int, n: Int) = n.toDouble().pow(b.toDouble() / COUNT).toInt().coerceIn(1, n)

    fun hear(fft: ByteArray) {
        val n = fft.size / 2
        if (n < 2) return
        val mags = FloatArray(n)
        mags[0] = abs(fft[0].toFloat())
        for (k in 1 until n) {
            val re = fft[2 * k].toFloat()
            val im = fft[2 * k + 1].toFloat()
            mags[k] = sqrt(re * re + im * im)
        }
        val out = FloatArray(COUNT)
        for (b in 0 until COUNT) {
            val lo = edge(b, n)
            val hi = max(lo + 1, edge(b + 1, n)).coerceAtMost(n)
            var m = 0f
            for (k in lo until hi) m = max(m, mags[k])
            val db = 20f * log10(m + 1f)
            val tilt = 1f + 0.6f * b / COUNT
            out[b] = (((db - 6f) / 36f) * tilt).coerceIn(0f, 1f)
        }
        smooth(out)
    }

    private fun smooth(target: FloatArray) {
        for (i in 0 until COUNT) {
            value[i] = if (target[i] > value[i]) value[i] * 0.35f + target[i] * 0.65f
                else value[i] * 0.82f + target[i] * 0.18f
        }
    }

    /** The loudest band in group [i] of [n]. */
    fun loudest(i: Int, n: Int): Float {
        val lo = (i * COUNT / n).coerceIn(0, COUNT - 1)
        val hi = max(lo + 1, (i + 1) * COUNT / n).coerceAtMost(COUNT)
        var m = 0f
        for (k in lo until hi) m = max(m, value[k])
        return m
    }

    companion object {
        const val COUNT = 64
    }
}

/** The colour of each band in one of eight modes. */
class SpectrumPalette(
    private val mode: Int,
    private val accent: Int,
    private val album: Int,
    private val second: Int,
) {
    private fun ramp(colors: IntArray, t: Float): Int {
        val scaled = t.coerceIn(0f, 1f) * (colors.size - 1)
        val i = scaled.toInt().coerceIn(0, colors.size - 2)
        return IslandRenderer.blend(colors[i], colors[i + 1], scaled - i)
    }

    private fun hsv(hue: Float) = Color.HSVToColor(floatArrayOf((hue % 360f + 360f) % 360f, 0.72f, 1f))

    fun at(i: Int, n: Int, phase: Float): Int {
        val t = if (n > 1) i / (n - 1f) else 0f
        return when (mode) {
            ACCENT -> accent
            MONET -> IslandRenderer.blend(accent, second, t)
            CYBER -> ramp(CYBER_RAMP, t)
            AURORA -> ramp(AURORA_RAMP, t)
            SOLAR -> ramp(SOLAR_RAMP, t)
            PRISM -> hsv(t * 240f + phase * 55f)
            RAINBOW -> hsv(i * 360f / n)
            else -> album
        }
    }

    companion object {
        const val ALBUM = 0
        const val ACCENT = 1
        /** The accent into a second colour. */
        const val MONET = 2
        const val CYBER = 4
        const val AURORA = 5
        const val SOLAR = 6
        /** A hue range that drifts. */
        const val PRISM = 7
        const val RAINBOW = 8

        private val CYBER_RAMP =
            intArrayOf(0xFF00F0FF.toInt(), 0xFF8B5CF6.toInt(), 0xFFFF2E93.toInt())
        private val AURORA_RAMP =
            intArrayOf(0xFF00F5A0.toInt(), 0xFF00D9F5.toInt(), 0xFF7B61FF.toInt())
        private val SOLAR_RAMP =
            intArrayOf(0xFFFFE066.toInt(), 0xFFFF7B00.toInt(), 0xFFFF1E56.toInt())
    }
}

/** Draws a spectrum in twelve styles. */
class IslandSpectrum {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val peaks = FloatArray(SpectrumBands.COUNT)
    private var width = 0f
    private var height = 0f

    fun draw(c: Canvas, style: Int, bands: SpectrumBands, count: Int, width: Float, height: Float,
        phase: Float, compact: Boolean, palette: SpectrumPalette) {
        this.width = width
        this.height = height
        val n = count.coerceIn(3, SpectrumBands.COUNT)
        val color = { i: Int -> palette.at(i, n, phase) }
        val v = FloatArray(n) { bands.loudest(it, n) }
        for (i in 0 until n) peaks[i] = max(v[i], (peaks[i] - 0.018f).coerceAtLeast(0f))
        when (style) {
            BARS -> drawBars(c, v, color, centered = compact)
            MIRROR -> drawMirror(c, v, color)
            PEAKS -> drawPeaks(c, v, color, compact)
            WAVE -> drawWave(c, v, color)
            AURORA -> drawAurora(c, v, color, phase)
            PULSE -> drawPulse(c, v, color)
            HELIX -> drawHelix(c, v, color, phase)
            RADIAL -> drawRadial(c, v, color)
            ORBIT -> drawOrbit(c, v, color, phase)
            BLOB -> drawBlob(c, v, color(0), color(n - 1))
            DOTS -> drawDots(c, v, color, rows = if (compact) 4 else 10)
            MATRIX -> drawMatrix(c, v, color, rows = if (compact) 4 else 12)
        }
    }

    private fun alpha(color: Int, a: Float) = IslandRenderer.withAlpha(color, a)

    private fun roundRect(c: Canvas, color: Int, x: Float, y: Float, w: Float, h: Float, r: Float) {
        fill.shader = null
        fill.color = color
        c.drawRoundRect(x, y, x + w, y + h, r, r, fill)
    }

    private fun circle(c: Canvas, color: Int, x: Float, y: Float, r: Float) {
        fill.shader = null
        fill.color = color
        c.drawCircle(x, y, r, fill)
    }

    private fun line(c: Canvas, color: Int, x0: Float, y0: Float, x1: Float, y1: Float, w: Float) {
        stroke.shader = null
        stroke.color = color
        stroke.strokeWidth = w
        c.drawLine(x0, y0, x1, y1, stroke)
    }

    private fun across(n: Int, color: (Int) -> Int) = LinearGradient(0f, 0f, width, 0f,
        IntArray(n) { color(it) }, null, Shader.TileMode.CLAMP)

    private fun fillPath(c: Canvas, p: Path, brush: Shader, a: Float) {
        fill.shader = brush
        fill.alpha = (255 * a).roundToInt()
        c.drawPath(p, fill)
    }

    private fun strokePath(c: Canvas, p: Path, brush: Shader, a: Float, w: Float) {
        stroke.shader = brush
        stroke.alpha = (255 * a).roundToInt()
        stroke.strokeWidth = w
        c.drawPath(p, stroke)
    }

    private fun drawBars(c: Canvas, v: FloatArray, color: (Int) -> Int, centered: Boolean) {
        val n = v.size
        val slot = width / n
        val bw = slot * 0.62f
        for (i in 0 until n) {
            val h = max(bw, v[i] * height)
            val top = if (centered) (height - h) / 2f else height - h
            roundRect(c, color(i), i * slot + (slot - bw) / 2f, top, bw, h, bw / 2f)
        }
    }

    private fun drawMirror(c: Canvas, v: FloatArray, color: (Int) -> Int) {
        val n = v.size
        val slot = width / n
        val bw = slot * 0.58f
        val cy = height / 2f
        for (i in 0 until n) {
            val h = max(bw / 2f, v[i] * cy)
            val x = i * slot + (slot - bw) / 2f
            roundRect(c, color(i), x, cy - h, bw, h, bw / 2f)
            roundRect(c, alpha(color(i), 0.4f), x, cy, bw, h * 0.8f, bw / 2f)
        }
    }

    private fun drawPeaks(c: Canvas, v: FloatArray, color: (Int) -> Int, compact: Boolean) {
        val n = v.size
        val slot = width / n
        val bw = slot * 0.6f
        val cap = max(2f, min(5f, height * 0.08f))
        val usable = height - cap * 1.5f
        for (i in 0 until n) {
            val tint = color(i)
            val x = i * slot + (slot - bw) / 2f
            val h = max(bw * 0.6f, v[i] * usable)
            val top = height - h
            fill.shader = LinearGradient(0f, top, 0f, height, tint, alpha(tint, 0.35f), Shader.TileMode.CLAMP)
            fill.alpha = 255
            c.drawRoundRect(x, top, x + bw, height, bw / 2f, bw / 2f, fill)
            if (!compact) {
                val y = (height - max(h, peaks[i] * usable) - cap * 1.4f).coerceAtLeast(0f)
                roundRect(c, alpha(Color.WHITE, 0.92f), x, y, bw, cap, cap / 2f)
                roundRect(c, alpha(tint, 0.45f), x - 1f, y - 1f, bw + 2f, cap + 2f, cap)
            }
        }
    }

    private fun Path.smoothThrough(pts: List<PointF>) {
        if (pts.isEmpty()) return
        moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size) {
            val p = pts[i - 1]
            val q = pts[i]
            quadTo(p.x, p.y, (p.x + q.x) / 2f, (p.y + q.y) / 2f)
        }
        lineTo(pts.last().x, pts.last().y)
    }

    private fun drawWave(c: Canvas, v: FloatArray, color: (Int) -> Int) {
        val n = v.size
        val cy = height / 2f
        val step = width / (n - 1).coerceAtLeast(1)
        val top = List(n) { PointF(it * step, cy - v[it] * cy * 0.95f) }
        val bottom = List(n) { PointF(it * step, cy + v[it] * cy * 0.6f) }
        val brush = across(n, color)
        val body = Path().apply {
            smoothThrough(top)
            bottom.reversed().forEach { lineTo(it.x, it.y) }
            close()
        }
        fillPath(c, body, brush, 0.35f)
        strokePath(c, Path().apply { smoothThrough(top) }, brush, 1f, max(2f, height / 30f))
        strokePath(c, Path().apply { smoothThrough(bottom) }, brush, 0.5f, max(1.5f, height / 45f))
    }

    private fun drawAurora(c: Canvas, v: FloatArray, color: (Int) -> Int, phase: Float) {
        val n = v.size
        val step = width / (n - 1).coerceAtLeast(1)
        val brush = across(n, color)
        for (r in 0 until 3) {
            val drift = phase * (1.1f + r * 0.45f) + r * 1.8f
            val scale = 0.85f - r * 0.16f
            val y0 = height * (0.58f + r * 0.1f)
            val pts = List(n) { i ->
                val wave = sin(i * 0.45f + drift) * 0.12f
                val amp = (v[i] + wave).coerceIn(0f, 1f) * height * 0.52f * scale
                PointF(i * step, (y0 - amp).coerceIn(2f, height - 2f))
            }
            val body = Path().apply {
                smoothThrough(pts)
                lineTo(width, height)
                lineTo(0f, height)
                close()
            }
            fillPath(c, body, brush, 0.24f - r * 0.05f)
            strokePath(c, Path().apply { smoothThrough(pts) }, brush, 0.9f - r * 0.22f,
                max(1.8f, height / (24f + r * 8f)))
        }
    }

    private fun drawPulse(c: Canvas, v: FloatArray, color: (Int) -> Int) {
        val n = v.size
        val cy = height / 2f
        val step = width / (n - 1).coerceAtLeast(1)
        val brush = across(n, color)
        line(c, alpha(color(0), 0.2f), 0f, cy, width, cy, 1f)
        val trace = Path().apply {
            smoothThrough(List(n) { i ->
                PointF(i * step, cy + v[i] * cy * 0.9f * if (i % 2 == 0) -1f else 1f)
            })
        }
        strokePath(c, trace, brush, 0.3f, max(5f, height / 14f))
        strokePath(c, trace, brush, 0.95f, max(2f, height / 36f))
        stroke.shader = null
        stroke.color = alpha(Color.WHITE, 0.55f)
        stroke.strokeWidth = max(1f, height / 64f)
        c.drawPath(trace, stroke)
    }

    private fun drawHelix(c: Canvas, v: FloatArray, color: (Int) -> Int, phase: Float) {
        val n = v.size
        val cy = height / 2f
        val step = width / (n - 1).coerceAtLeast(1)
        val a = ArrayList<PointF>(n)
        val b = ArrayList<PointF>(n)
        for (i in 0 until n) {
            val x = i * step
            val swing = sin(i * 0.55f + phase * 2.2f) * (0.24f + v[i] * 0.68f) * cy
            a.add(PointF(x, cy + swing))
            b.add(PointF(x, cy - swing))
            line(c, alpha(color(i), (0.25f + v[i] * 0.55f).coerceIn(0f, 0.85f)),
                x, cy + swing, x, cy - swing, max(1.2f, step * 0.16f))
        }
        val brush = across(n, color)
        val sw = max(2f, height / 30f)
        strokePath(c, Path().apply { smoothThrough(a) }, brush, 1f, sw)
        strokePath(c, Path().apply { smoothThrough(b) }, brush, 0.65f, sw * 0.85f)
        val node = max(1.6f, min(4.2f, step * 0.24f))
        for (i in 0 until n) {
            if (v[i] > 0.35f) {
                circle(c, color(i), a[i].x, a[i].y, node)
                circle(c, alpha(Color.WHITE, 0.7f), a[i].x, a[i].y, node * 0.5f)
            }
        }
    }

    private fun drawRadial(c: Canvas, v: FloatArray, color: (Int) -> Int) {
        val n = v.size
        val cx = width / 2f
        val cy = height / 2f
        val m = min(width, height) / 2f
        val r0 = m * 0.48f
        stroke.shader = null
        stroke.color = alpha(color(0), 0.25f)
        stroke.strokeWidth = max(1.5f, m / 25f)
        c.drawCircle(cx, cy, r0 * (0.85f + 0.25f * v.average().toFloat()), stroke)
        val sw = max(1.5f, 2f * PI.toFloat() * r0 / n * 0.55f)
        for (i in 0 until n) {
            val an = (2 * PI * i / n - PI / 2).toFloat()
            val len = max(sw, v[i] * m * 0.5f)
            line(c, color(i), cx + cos(an) * r0, cy + sin(an) * r0,
                cx + cos(an) * (r0 + len), cy + sin(an) * (r0 + len), sw)
        }
    }

    private fun drawOrbit(c: Canvas, v: FloatArray, color: (Int) -> Int, phase: Float) {
        val n = v.size
        val cx = width / 2f
        val cy = height / 2f
        val m = min(width, height) / 2f
        val third = (n / 3).coerceAtLeast(1)
        val low = v.take(third).average().toFloat()
        val energies = listOf(low, v.drop(n / 3).take(third).average().toFloat(),
            v.takeLast(third).average().toFloat())
        val core = m * (0.18f + 0.14f * low)
        fill.shader = RadialGradient(cx, cy, core * 1.9f, color(0), alpha(color(0), 0f), Shader.TileMode.CLAMP)
        fill.alpha = 255
        c.drawCircle(cx, cy, core * 1.9f, fill)
        circle(c, color(0), cx, cy, core)
        energies.forEachIndexed { k, energy ->
            val r = m * (0.42f + k * 0.22f + energy * 0.08f)
            val tint = color((k * (n - 1) / 2).coerceIn(0, n - 1))
            stroke.shader = null
            stroke.color = alpha(tint, 0.28f + energy * 0.5f)
            stroke.strokeWidth = max(1.4f, m * (0.025f + energy * 0.03f))
            c.drawCircle(cx, cy, r, stroke)
            val nodes = 2 + k
            val dir = if (k % 2 == 0) 1f else -1f
            for (j in 0 until nodes) {
                val an = phase * (0.9f + k * 0.45f) * dir + 2f * PI.toFloat() * j / nodes
                val x = cx + cos(an) * r
                val y = cy + sin(an) * r
                val dot = max(2.2f, m * (0.045f + energy * 0.055f))
                circle(c, alpha(tint, 0.35f), x, y, dot * 1.9f)
                circle(c, alpha(Color.WHITE, 0.92f), x, y, dot * 0.65f)
            }
        }
    }

    private fun drawBlob(c: Canvas, v: FloatArray, inner: Int, outer: Int) {
        val n = v.size
        val cx = width / 2f
        val cy = height / 2f
        val m = min(width, height) / 2f
        fun blob(scale: Float, rot: Float) = Path().apply {
            smoothThrough(List(n + 3) { k ->
                val an = (2 * PI * k / n + rot).toFloat()
                val r = m * scale * (0.55f + 0.42f * v[k % n])
                PointF(cx + cos(an) * r, cy + sin(an) * r)
            })
            close()
        }
        fillPath(c, blob(0.95f, 0.4f), RadialGradient(cx, cy, m, alpha(outer, 0.55f), alpha(outer, 0f),
            Shader.TileMode.CLAMP), 0.8f)
        fillPath(c, blob(0.8f, 0f), RadialGradient(cx, cy, m, inner, alpha(inner, 0.35f),
            Shader.TileMode.CLAMP), 1f)
    }

    private fun drawDots(c: Canvas, v: FloatArray, color: (Int) -> Int, rows: Int) {
        val n = v.size
        val slotX = width / n
        val slotY = height / rows
        val r = min(slotX, slotY) * 0.32f
        for (i in 0 until n) {
            val lit = (v[i] * rows).roundToInt()
            for (row in 0 until rows) {
                circle(c, alpha(color(i), if (row < lit) 1f else 0.12f), i * slotX + slotX / 2f,
                    height - row * slotY - slotY / 2f, r)
            }
        }
    }

    private fun drawMatrix(c: Canvas, v: FloatArray, color: (Int) -> Int, rows: Int) {
        val n = v.size
        val slotX = width / n
        val slotY = height / rows
        val w = slotX * 0.7f
        val h = slotY * 0.58f
        val r = min(w, h) * 0.25f
        for (i in 0 until n) {
            val lit = (v[i] * rows).roundToInt()
            val base = color(i)
            for (row in 0 until rows) {
                val tint = when {
                    row == lit - 1 -> IslandRenderer.blend(base, Color.WHITE, 0.65f)
                    row < lit -> alpha(base, 0.42f + 0.58f * ((row + 1f) / rows))
                    else -> alpha(base, 0.08f)
                }
                roundRect(c, tint, i * slotX + (slotX - w) / 2f,
                    height - (row + 1) * slotY + (slotY - h) / 2f, w, h, r)
            }
        }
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
    }
}
