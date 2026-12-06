/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.os.UserManager
import android.provider.Settings
import android.util.Log

/**
 * Keeps the subject when the lock wallpaper is swapped for the same picture in other colours
 * (Wallpaper follows accent). A subject is wallpaper pixels x alpha, so a subject cut from the
 * wallpaper [before] is rebuilt as the wallpaper [after] x its own alpha, in the same frame and
 * bounds, and saved under [after]. Anything else (another wallpaper, depth off, a profile, a
 * failure) is left alone, so it stays stale.
 */
object DepthRetint {

    private const val TAG = "DepthRetint"

    /** Call off the main thread, after the wallpaper change has completed. */
    @JvmStatic
    fun onRecolored(context: Context, userId: Int, before: Int, after: Int) {
        if (before < 0 || after <= 0 || before == after) return
        try {
            synchronized(DepthSubjectStore.lock) {
                if (!retint(context, userId, before, after)) return
                DepthSubjectStore.bumpSubjectId(context, userId)
            }
            Log.i(TAG, "Subject of user $userId follows wallpaper $before -> $after")
        } catch (e: Exception) {
            Log.w(TAG, "Subject of user $userId left stale", e)
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Subject of user $userId left stale", e)
        }
    }

    private fun retint(context: Context, userId: Int, before: Int, after: Int): Boolean {
        val resolver = context.contentResolver
        val enabled =
            Settings.System.getIntForUser(
                resolver,
                DepthSettings.ENABLED,
                DepthSettings.DEFAULT_ENABLED,
                userId,
            )
        if (enabled == 0) return false
        val users = context.getSystemService(UserManager::class.java) ?: return false
        if (users.isProfile(userId)) return false
        val meta = DepthSubjectStore.meta(context, userId) ?: return false
        val size = LockWallpaper.displaySize(context)
        if (DepthSubjectStore.isStale(meta, before, size)) return false
        if (LockWallpaper.id(context, userId) != after) return false
        val subject = wallpaperPart(context, userId, meta, size) ?: return false
        try {
            // A change landing during the decode may have handed us its pixels.
            if (LockWallpaper.id(context, userId) != after) return false
            if (!keepAlpha(context, userId, meta, subject)) return false
            DepthSubjectStore.write(
                context,
                userId,
                DepthCut(subject, Rect(meta.bounds), Point(meta.frame)),
                after,
            )
        } finally {
            subject.recycle()
        }
        return true
    }

    /** The lock wallpaper as the lock screen draws it, within the subject's bounds. */
    private fun wallpaperPart(
        context: Context,
        userId: Int,
        meta: DepthSubjectStore.Meta,
        size: Point,
    ): Bitmap? {
        val wallpaper = LockWallpaper.decode(context, userId, size, false) ?: return null
        try {
            val part =
                Bitmap.createBitmap(
                    meta.bounds.width(),
                    meta.bounds.height(),
                    Bitmap.Config.ARGB_8888,
                )
            val matrix =
                Matrix().apply {
                    setScale(meta.frame.x / size.x.toFloat(), meta.frame.y / size.y.toFloat())
                    postTranslate(-meta.bounds.left.toFloat(), -meta.bounds.top.toFloat())
                }
            Canvas(part).drawBitmap(wallpaper, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            return part
        } finally {
            wallpaper.recycle()
        }
    }

    /** Multiplies [part] by the stored subject's alpha. */
    private fun keepAlpha(
        context: Context,
        userId: Int,
        meta: DepthSubjectStore.Meta,
        part: Bitmap,
    ): Boolean {
        val cut = DepthSubjectStore.load(context, userId, meta, meta.frame) ?: return false
        try {
            val paint =
                Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                }
            Canvas(part).drawBitmap(cut.bitmap, null, Rect(0, 0, part.width, part.height), paint)
        } finally {
            cut.recycle()
        }
        return true
    }
}
