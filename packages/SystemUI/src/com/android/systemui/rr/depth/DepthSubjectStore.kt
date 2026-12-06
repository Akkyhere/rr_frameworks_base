/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.graphics.Rect
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.util.Properties
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object DepthSubjectStore {

    private const val SUBJECT = "subject.png"
    private const val META = "subject.meta"

    class Meta(
        @JvmField val wallpaperId: Int,
        @JvmField val bounds: Rect,
        @JvmField val frame: Point,
    )

    @JvmStatic
    fun dir(context: Context, userId: Int): File =
        File(context.createDeviceProtectedStorageContext().filesDir, "depth/$userId")

    @JvmStatic
    fun meta(context: Context, userId: Int): Meta? {
        val props = Properties()
        try {
            AtomicFile(File(dir(context, userId), META)).openRead().use { props.load(it) }
        } catch (e: IOException) {
            return null
        }
        fun int(key: String): Int? = props.getProperty(key)?.toIntOrNull()
        val bounds =
            Rect(
                int("left") ?: return null,
                int("top") ?: return null,
                int("right") ?: return null,
                int("bottom") ?: return null,
            )
        val frame = Point(int("width") ?: return null, int("height") ?: return null)
        if (bounds.isEmpty || frame.x <= 0 || frame.y <= 0) return null
        return Meta(int("wallpaper_id") ?: return null, bounds, frame)
    }

    @JvmStatic
    fun isStale(meta: Meta, wallpaperId: Int, size: Point): Boolean =
        meta.wallpaperId != wallpaperId ||
            abs(meta.frame.x.toFloat() / meta.frame.y - size.x.toFloat() / size.y) > 0.01f

    @JvmStatic
    fun load(context: Context, userId: Int, meta: Meta, size: Point): DepthCut? {
        val file = File(dir(context, userId), SUBJECT)
        val scale = size.x.toFloat() / meta.frame.x
        val target =
            Point(
                max(1, (meta.bounds.width() * scale).roundToInt()),
                max(1, (meta.bounds.height() * scale).roundToInt()),
            )
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options =
            BitmapFactory.Options().apply {
                inSampleSize = DepthSubject.sampleSize(bounds.outWidth, bounds.outHeight, target)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
        return DepthCut(bitmap, Rect(meta.bounds), Point(meta.frame))
    }
}
