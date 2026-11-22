/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.wallpaper

import android.graphics.Bitmap
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

object AccentRecolor {
    private const val VIVID = 0.12
    private const val NEUTRAL = 0.10
    private const val COLOURED = 0.04
    private const val ONE_HUE = 0.97
    private const val SAMPLE = 11
    private const val BAND = 64
    private const val CACHE_BITS = 19
    private const val CACHE = 1 shl CACHE_BITS

    private val linear = DoubleArray(256) {
        val c = it / 255.0
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun recolor(bitmap: Bitmap, seed: Int): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        val rows = min(BAND, height)
        val buf = IntArray(width * rows)
        val from = cusp(hue(bitmap, buf, rows) ?: return false)
        val target = lab(seed)
        val hue = atan2(target[2], target[1])
        val k = min(1.0, hypot(target[1], target[2]) / VIVID)
        val to = cusp(hue)
        val keys = IntArray(CACHE)
        val values = IntArray(CACHE)
        val used = BooleanArray(CACHE)
        var size = 0
        var y = 0
        while (y < height) {
            val n = min(rows, height - y)
            if (size > CACHE / 2) {
                used.fill(false)
                size = 0
            }
            bitmap.getPixels(buf, 0, width, 0, y, width, n)
            for (i in 0 until width * n) {
                val c = buf[i]
                var slot = (c * -0x61c88647) ushr (32 - CACHE_BITS)
                while (used[slot] && keys[slot] != c) slot = (slot + 1) and (CACHE - 1)
                if (!used[slot]) {
                    used[slot] = true
                    keys[slot] = c
                    values[slot] = map(c, k, hue, from, to)
                    size++
                }
                buf[i] = values[slot]
            }
            bitmap.setPixels(buf, 0, width, 0, y, width, n)
            y += n
        }
        return true
    }

    private fun hue(bitmap: Bitmap, buf: IntArray, rows: Int): Double? {
        val width = bitmap.width
        var a = 0.0
        var b = 0.0
        var sum = 0.0
        var y = 0
        while (y < bitmap.height) {
            val n = min(rows, bitmap.height - y)
            bitmap.getPixels(buf, 0, width, 0, y, width, n)
            var i = 0
            while (i < width * n) {
                val lab = lab(buf[i])
                val c = hypot(lab[1], lab[2])
                if (c >= COLOURED) {
                    a += lab[1]
                    b += lab[2]
                    sum += c
                }
                i += SAMPLE
            }
            y += n
        }
        return if (sum > 0 && hypot(a, b) / sum >= ONE_HUE) atan2(b, a) else null
    }

    private fun map(argb: Int, k: Double, hue: Double, from: Double, to: Double): Int {
        val lab = lab(argb)
        val l = lab[0]
        val c = hypot(lab[1], lab[2])
        val m = if (l <= from) l * to / from else to + (l - from) * (1 - to) / (1 - from)
        val w = k * min(1.0, c / NEUTRAL)
        return (argb and -0x1000000) or rgb(l + (m - l) * w, c * k, hue)
    }

    private fun cusp(hue: Double): Double {
        val ca = cos(hue)
        val sa = sin(hue)
        val out = DoubleArray(3)
        var best = -1.0
        var at = 0.5
        for (step in 5..99) {
            val l = step / 100.0
            var lo = 0.0
            var hi = 0.4
            repeat(16) {
                val mid = (lo + hi) / 2
                toLinear(l, mid * ca, mid * sa, out)
                if (inGamut(out)) lo = mid else hi = mid
            }
            if (lo >= best) {
                best = lo
                at = l
            }
        }
        return at
    }

    private fun lab(argb: Int): DoubleArray {
        val r = linear[argb shr 16 and 0xFF]
        val g = linear[argb shr 8 and 0xFF]
        val b = linear[argb and 0xFF]
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return doubleArrayOf(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }

    private fun rgb(l: Double, chroma: Double, hue: Double): Int {
        val ca = cos(hue)
        val sa = sin(hue)
        val out = DoubleArray(3)
        toLinear(l, chroma * ca, chroma * sa, out)
        if (!inGamut(out)) {
            var lo = 0.0
            var hi = chroma
            repeat(14) {
                val mid = (lo + hi) / 2
                toLinear(l, mid * ca, mid * sa, out)
                if (inGamut(out)) lo = mid else hi = mid
            }
            toLinear(l, lo * ca, lo * sa, out)
        }
        return (srgb(out[0]) shl 16) or (srgb(out[1]) shl 8) or srgb(out[2])
    }

    private fun toLinear(l: Double, a: Double, b: Double, out: DoubleArray) {
        val l1 = l + 0.3963377774 * a + 0.2158037573 * b
        val m1 = l - 0.1055613458 * a - 0.0638541728 * b
        val s1 = l - 0.0894841775 * a - 1.2914855480 * b
        val l3 = l1 * l1 * l1
        val m3 = m1 * m1 * m1
        val s3 = s1 * s1 * s1
        out[0] = 4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3
        out[1] = -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3
        out[2] = -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3
    }

    private fun inGamut(rgb: DoubleArray) = rgb.all { it >= -1e-4 && it <= 1 + 1e-4 }

    private fun srgb(v: Double): Int {
        val c = v.coerceIn(0.0, 1.0)
        val s = if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1 / 2.4) - 0.055
        return (s * 255).roundToInt().coerceIn(0, 255)
    }
}
