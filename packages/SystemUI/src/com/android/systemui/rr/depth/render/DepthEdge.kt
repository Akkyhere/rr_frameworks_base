/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth.render

import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class DepthEdge(
    @JvmField val mask: Bitmap,
    @JvmField val bounds: Rect,
    @JvmField val frame: Point,
) {
    fun toHardware(): DepthEdge {
        val gpu = mask.copy(Bitmap.Config.HARDWARE, false) ?: return this
        mask.recycle()
        return DepthEdge(gpu, bounds, frame)
    }

    fun recycle() {
        mask.recycle()
    }

    companion object {
        private const val INSIDE = 128
        private const val FAR = Int.MAX_VALUE / 2
        private const val STRAIGHT = 3
        private const val DIAGONAL = 4
        private const val HALF_RES_PIXELS = 1_000_000

        @JvmStatic
        fun build(subject: Bitmap, bounds: Rect, frame: Point, widthPx: Float): DepthEdge? {
            val width = subject.width
            val height = subject.height
            if (width <= 0 || height <= 0 || bounds.isEmpty || widthPx <= 0f) return null
            val sample = if (width.toLong() * height > HALF_RES_PIXELS) 2 else 1
            val scale = width / bounds.width().toFloat()
            val radius = widthPx * scale / sample
            val pad = ceil(radius).toInt() + 1
            val gw = (width + sample - 1) / sample
            val gh = (height + sample - 1) / sample
            val w = gw + pad * 2
            val h = gh + pad * 2

            val alpha = IntArray(w * h)
            val row = IntArray(width)
            for (y in 0 until height) {
                subject.getPixels(row, 0, width, 0, y, width, 1)
                val base = (y / sample + pad) * w + pad
                for (x in 0 until width) alpha[base + x / sample] += row[x] ushr 24
            }
            if (sample > 1) {
                for (gy in 0 until gh) {
                    val rows = min(sample, height - gy * sample)
                    val base = (gy + pad) * w + pad
                    for (gx in 0 until gw) {
                        val cols = min(sample, width - gx * sample)
                        alpha[base + gx] /= rows * cols
                    }
                }
            }

            val dist = IntArray(w * h)
            for (i in dist.indices) dist[i] = if (alpha[i] >= INSIDE) 0 else FAR
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val i = y * w + x
                    var d = dist[i]
                    if (d == 0) continue
                    if (x > 0) d = min(d, dist[i - 1] + STRAIGHT)
                    if (y > 0) {
                        d = min(d, dist[i - w] + STRAIGHT)
                        if (x > 0) d = min(d, dist[i - w - 1] + DIAGONAL)
                        if (x < w - 1) d = min(d, dist[i - w + 1] + DIAGONAL)
                    }
                    dist[i] = d
                }
            }
            for (y in h - 1 downTo 0) {
                for (x in w - 1 downTo 0) {
                    val i = y * w + x
                    var d = dist[i]
                    if (d == 0) continue
                    if (x < w - 1) d = min(d, dist[i + 1] + STRAIGHT)
                    if (y < h - 1) {
                        d = min(d, dist[i + w] + STRAIGHT)
                        if (x < w - 1) d = min(d, dist[i + w + 1] + DIAGONAL)
                        if (x > 0) d = min(d, dist[i + w - 1] + DIAGONAL)
                    }
                    dist[i] = d
                }
            }

            val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
            val stride = mask.rowBytes
            val bytes = ByteArray(stride * h)
            var any = false
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val i = y * w + x
                    val a =
                        if (dist[i] == 0) {
                            255 - alpha[i]
                        } else {
                            val px = dist[i] / STRAIGHT.toFloat()
                            ((radius + 0.5f - px).coerceIn(0f, 1f) * 255f).roundToInt()
                        }
                    if (a > 0) {
                        bytes[y * stride + x] = a.toByte()
                        any = true
                    }
                }
            }
            if (!any) {
                mask.recycle()
                return null
            }
            mask.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
            val unit = sample / scale
            val edgeBounds =
                Rect(
                    (bounds.left - pad * unit).roundToInt(),
                    (bounds.top - pad * unit).roundToInt(),
                    (bounds.left + (gw + pad) * unit).roundToInt(),
                    (bounds.top + (gh + pad) * unit).roundToInt(),
                )
            return DepthEdge(mask, edgeBounds, Point(max(1, frame.x), max(1, frame.y)))
        }
    }
}
