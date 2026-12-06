/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import java.io.File
import kotlin.math.max
import kotlin.math.min

class DepthCut(
    @JvmField val bitmap: Bitmap,
    @JvmField val bounds: Rect,
    @JvmField val frame: Point,
) {
    fun toHardware(): DepthCut {
        val gpu = bitmap.copy(Bitmap.Config.HARDWARE, false) ?: return this
        bitmap.recycle()
        return DepthCut(gpu, bounds, frame)
    }

    fun recycle() {
        bitmap.recycle()
    }
}

object DepthSubject {

    private const val ALPHA_MIN = 4

    @JvmStatic
    fun decode(file: File, size: Point): DepthCut? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, size)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        val source = BitmapFactory.decodeFile(file.path, options) ?: return null
        return cut(source, size)
    }

    @JvmStatic
    fun cut(source: Bitmap, size: Point): DepthCut? {
        val frame = toFrame(source, size)
        val bounds = alphaBounds(frame)
        if (bounds == null) {
            frame.recycle()
            return null
        }
        if (bounds.width() == frame.width && bounds.height() == frame.height) {
            return DepthCut(frame, bounds, Point(size))
        }
        val cropped =
            Bitmap.createBitmap(frame, bounds.left, bounds.top, bounds.width(), bounds.height())
        frame.recycle()
        return DepthCut(cropped, bounds, Point(size))
    }

    @JvmStatic
    fun sampleSize(width: Int, height: Int, size: Point): Int {
        var sample = 1
        while (width / (sample * 2) >= size.x && height / (sample * 2) >= size.y) {
            sample *= 2
        }
        return sample
    }

    private fun toFrame(source: Bitmap, size: Point): Bitmap {
        if (source.width == size.x && source.height == size.y &&
            source.config == Bitmap.Config.ARGB_8888) {
            return source
        }
        val scale = max(size.x / source.width.toFloat(), size.y / source.height.toFloat())
        val matrix =
            Matrix().apply {
                setScale(scale, scale)
                postTranslate(
                    (size.x - source.width * scale) / 2f,
                    (size.y - source.height * scale) / 2f,
                )
            }
        val frame = Bitmap.createBitmap(size.x, size.y, Bitmap.Config.ARGB_8888)
        Canvas(frame).drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        source.recycle()
        return frame
    }

    private fun alphaBounds(bitmap: Bitmap): Rect? {
        val width = bitmap.width
        val row = IntArray(width)
        var left = width
        var right = -1
        var top = -1
        var bottom = -1
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            var first = -1
            for (x in 0 until width) {
                if (row[x] ushr 24 >= ALPHA_MIN) {
                    first = x
                    break
                }
            }
            if (first < 0) continue
            var last = first
            for (x in width - 1 downTo first) {
                if (row[x] ushr 24 >= ALPHA_MIN) {
                    last = x
                    break
                }
            }
            if (top < 0) top = y
            bottom = y
            left = min(left, first)
            right = max(right, last)
        }
        return if (top < 0) null else Rect(left, top, right + 1, bottom + 1)
    }
}
