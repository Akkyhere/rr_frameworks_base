/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import android.app.WallpaperManager
import android.app.WallpaperManager.FLAG_LOCK
import android.app.WallpaperManager.FLAG_SYSTEM
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import android.os.UserHandle
import android.text.TextUtils
import android.view.View
import android.view.WindowManager
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

object LockWallpaper {

    @JvmStatic
    fun id(context: Context, userId: Int): Int {
        val wm = manager(context, userId)
        return wm.getWallpaperIdForUser(which(wm, userId), userId)
    }

    @JvmStatic
    fun isImage(context: Context, userId: Int): Boolean {
        val wm = manager(context, userId)
        return wm.getWallpaperInfo(which(wm, userId), userId) == null
    }

    @JvmStatic
    fun displaySize(context: Context): Point {
        val bounds =
            context.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        return Point(min(bounds.width(), bounds.height()), max(bounds.width(), bounds.height()))
    }

    @JvmStatic
    fun restingZoom(context: Context): Float {
        val zoom = context.resources.getFloat(com.android.internal.R.dimen.config_wallpaperMaxScale)
        return if (zoom > 0f) zoom else 1f
    }

    @JvmStatic
    fun isRtl(): Boolean =
        TextUtils.getLayoutDirectionFromLocale(Locale.getDefault()) == View.LAYOUT_DIRECTION_RTL

    @JvmStatic
    fun decode(context: Context, userId: Int, size: Point, hardware: Boolean): Bitmap? {
        val wm = manager(context, userId)
        val which = which(wm, userId)
        if (wm.getWallpaperInfo(which, userId) != null) return null
        val crop = wm.getBitmapCrops(listOf(size), which, false).firstOrNull() ?: return null
        if (crop.isEmpty) return null
        val visible = visibleRegion(context, crop, size)
        val stream =
            wm.getWallpaperFile(which, userId)?.let { ParcelFileDescriptor.AutoCloseInputStream(it) }
                ?: WallpaperManager.openDefaultWallpaper(context, which)
                ?: return null
        val decoder = stream.use { BitmapRegionDecoder.newInstance(it) } ?: return null
        try {
            val region =
                Rect(
                    floor(visible.left).toInt(),
                    floor(visible.top).toInt(),
                    ceil(visible.right).toInt(),
                    ceil(visible.bottom).toInt(),
                )
            if (!region.intersect(0, 0, decoder.width, decoder.height)) return null
            val options =
                BitmapFactory.Options().apply {
                    inSampleSize = DepthSubject.sampleSize(region.width(), region.height(), size)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            val part = decoder.decodeRegion(region, options) ?: return null
            val out = Bitmap.createBitmap(size.x, size.y, Bitmap.Config.ARGB_8888)
            val matrix =
                Matrix().apply {
                    setScale(
                        region.width() / part.width.toFloat(),
                        region.height() / part.height.toFloat(),
                    )
                    postTranslate(region.left - visible.left, region.top - visible.top)
                    postScale(size.x / visible.width(), size.y / visible.height())
                }
            Canvas(out).drawBitmap(part, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            part.recycle()
            if (!hardware) return out
            val gpu = out.copy(Bitmap.Config.HARDWARE, false)
            out.recycle()
            return gpu
        } finally {
            decoder.recycle()
        }
    }

    private fun visibleRegion(context: Context, crop: Rect, size: Point): RectF {
        val screenRatio = size.x.toFloat() / size.y
        val rtl = isRtl()
        val frame =
            if (crop.width().toFloat() / crop.height() >= screenRatio) {
                val width = crop.height() * screenRatio
                val left = crop.left + (crop.width() - width) * (if (rtl) 1f else 0f)
                RectF(left, crop.top.toFloat(), left + width, crop.bottom.toFloat())
            } else {
                val height = crop.width() / screenRatio
                val top = crop.top + (crop.height() - height) / 2f
                RectF(crop.left.toFloat(), top, crop.right.toFloat(), top + height)
            }
        val zoom = restingZoom(context)
        val halfWidth = frame.width() / zoom / 2f
        val halfHeight = frame.height() / zoom / 2f
        return RectF(
            frame.centerX() - halfWidth,
            frame.centerY() - halfHeight,
            frame.centerX() + halfWidth,
            frame.centerY() + halfHeight,
        )
    }

    private fun which(wm: WallpaperManager, userId: Int): Int =
        if (wm.getWallpaperIdForUser(FLAG_LOCK, userId) < 0) FLAG_SYSTEM else FLAG_LOCK

    private fun manager(context: Context, userId: Int): WallpaperManager =
        context
            .createContextAsUser(UserHandle.of(userId), 0)
            .getSystemService(WallpaperManager::class.java)!!
}
