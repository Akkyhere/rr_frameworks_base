/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.Settings
import java.io.BufferedOutputStream
import java.io.IOException
import kotlin.math.roundToInt

class DepthSubjectProvider : ContentProvider() {

    private val lock = Any()

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val context = context ?: return null
        context.enforceCallingOrSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS, TAG)
        val userId = Binder.getCallingUserHandle().identifier
        val token = Binder.clearCallingIdentity()
        try {
            return when (method) {
                METHOD_WALLPAPER -> wallpaper(context, userId, extras)
                METHOD_SUBJECT -> subject(context, userId, extras)
                METHOD_SET_SUBJECT -> setSubject(context, userId, extras)
                METHOD_CLEAR -> clear(context, userId)
                METHOD_STATE -> state(context, userId, null)
                else -> null
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun wallpaper(context: Context, userId: Int, extras: Bundle?): Bundle? {
        val fd = extras?.getParcelable(EXTRA_FD, ParcelFileDescriptor::class.java) ?: return null
        ParcelFileDescriptor.AutoCloseOutputStream(fd).use { stream ->
            val size = LockWallpaper.displaySize(context)
            val wallpaperId = LockWallpaper.id(context, userId)
            val bitmap =
                try {
                    LockWallpaper.decode(context, userId, size, false)
                } catch (e: Exception) {
                    null
                } catch (e: OutOfMemoryError) {
                    null
                } ?: return null
            try {
                val out = BufferedOutputStream(stream, 1 shl 16)
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
                out.flush()
            } catch (e: IOException) {
                return null
            } finally {
                bitmap.recycle()
            }
            return Bundle().apply {
                putInt(EXTRA_WIDTH, size.x)
                putInt(EXTRA_HEIGHT, size.y)
                putInt(EXTRA_WALLPAPER_ID, wallpaperId)
            }
        }
    }

    private fun subject(context: Context, userId: Int, extras: Bundle?): Bundle? {
        val fd = extras?.getParcelable(EXTRA_FD, ParcelFileDescriptor::class.java) ?: return null
        ParcelFileDescriptor.AutoCloseOutputStream(fd).use { stream ->
            val size = LockWallpaper.displaySize(context)
            val frame =
                try {
                    synchronized(lock) {
                        val meta = DepthSubjectStore.meta(context, userId) ?: return null
                        val cut = DepthSubjectStore.load(context, userId, meta, size) ?: return null
                        try {
                            val sx = size.x.toFloat() / cut.frame.x
                            val sy = size.y.toFloat() / cut.frame.y
                            Bitmap.createBitmap(size.x, size.y, Bitmap.Config.ARGB_8888).also {
                                Canvas(it)
                                    .drawBitmap(
                                        cut.bitmap,
                                        null,
                                        RectF(
                                            cut.bounds.left * sx,
                                            cut.bounds.top * sy,
                                            cut.bounds.right * sx,
                                            cut.bounds.bottom * sy,
                                        ),
                                        Paint(Paint.FILTER_BITMAP_FLAG),
                                    )
                            }
                        } finally {
                            cut.recycle()
                        }
                    }
                } catch (e: Exception) {
                    return null
                } catch (e: OutOfMemoryError) {
                    return null
                }
            try {
                val out = BufferedOutputStream(stream, 1 shl 16)
                if (!frame.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
                out.flush()
            } catch (e: IOException) {
                return null
            } finally {
                frame.recycle()
            }
        }
        return state(context, userId, null)
    }

    private fun setSubject(context: Context, userId: Int, extras: Bundle?): Bundle {
        if (extras == null) return state(context, userId, ERROR_INVALID)
        val fd =
            extras.getParcelable(EXTRA_FD, ParcelFileDescriptor::class.java)
                ?: return state(context, userId, ERROR_INVALID)
        val bytes =
            try {
                ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readNBytes(MAX_BYTES + 1) }
            } catch (e: IOException) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        if (bytes == null || bytes.isEmpty() || bytes.size > MAX_BYTES) {
            return state(context, userId, ERROR_INVALID)
        }
        if (!LockWallpaper.isImage(context, userId)) {
            return state(context, userId, ERROR_UNSUPPORTED)
        }
        val wallpaperId = LockWallpaper.id(context, userId)
        if (extras.getInt(EXTRA_WALLPAPER_ID, wallpaperId) != wallpaperId) {
            return state(context, userId, ERROR_STALE)
        }
        val size = LockWallpaper.displaySize(context)
        val cut =
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    return state(context, userId, ERROR_INVALID)
                }
                val options =
                    BitmapFactory.Options().apply {
                        inSampleSize =
                            DepthSubject.sampleSize(bounds.outWidth, bounds.outHeight, size)
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                val source =
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        ?: return state(context, userId, ERROR_INVALID)
                DepthSubject.cut(source, size)
            } catch (e: OutOfMemoryError) {
                return state(context, userId, ERROR_INVALID)
            } ?: return state(context, userId, ERROR_EMPTY)
        try {
            synchronized(lock) {
                DepthSubjectStore.write(context, userId, cut, wallpaperId)
                bumpSubjectId(context, userId)
            }
        } catch (e: IOException) {
            return state(context, userId, ERROR_INVALID)
        } finally {
            cut.recycle()
        }
        return state(context, userId, null)
    }

    private fun clear(context: Context, userId: Int): Bundle {
        synchronized(lock) {
            DepthSubjectStore.clear(context, userId)
            bumpSubjectId(context, userId)
        }
        return state(context, userId, null)
    }

    private fun state(context: Context, userId: Int, error: String?): Bundle {
        val size = LockWallpaper.displaySize(context)
        val wallpaperId = LockWallpaper.id(context, userId)
        val meta = DepthSubjectStore.meta(context, userId)
        return Bundle().apply {
            putBoolean(EXTRA_SUPPORTED, LockWallpaper.isImage(context, userId))
            putInt(EXTRA_WALLPAPER_ID, wallpaperId)
            putInt(EXTRA_WIDTH, size.x)
            putInt(EXTRA_HEIGHT, size.y)
            putInt(
                EXTRA_SUBJECT_ID,
                Settings.System.getIntForUser(
                    context.contentResolver,
                    DepthSettings.SUBJECT_ID,
                    0,
                    userId,
                ),
            )
            putBoolean(EXTRA_HAS_SUBJECT, meta != null)
            putBoolean(
                EXTRA_STALE,
                meta != null && DepthSubjectStore.isStale(meta, wallpaperId, size),
            )
            if (meta != null) {
                val sx = size.x.toFloat() / meta.frame.x
                val sy = size.y.toFloat() / meta.frame.y
                putInt(EXTRA_SUBJECT_WALLPAPER_ID, meta.wallpaperId)
                putParcelable(
                    EXTRA_BOUNDS,
                    Rect(
                        (meta.bounds.left * sx).roundToInt(),
                        (meta.bounds.top * sy).roundToInt(),
                        (meta.bounds.right * sx).roundToInt(),
                        (meta.bounds.bottom * sy).roundToInt(),
                    ),
                )
            }
            if (error != null) putString(EXTRA_ERROR, error)
        }
    }

    private fun bumpSubjectId(context: Context, userId: Int) {
        val resolver = context.contentResolver
        val id = Settings.System.getIntForUser(resolver, DepthSettings.SUBJECT_ID, 0, userId)
        Settings.System.putIntForUser(resolver, DepthSettings.SUBJECT_ID, id + 1, userId)
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ) = 0

    companion object {
        private const val TAG = "DepthSubjectProvider"
        private const val MAX_BYTES = 64 shl 20

        const val AUTHORITY = "com.android.systemui.depth"

        const val METHOD_WALLPAPER = "wallpaper"
        const val METHOD_SUBJECT = "subject"
        const val METHOD_SET_SUBJECT = "setSubject"
        const val METHOD_CLEAR = "clear"
        const val METHOD_STATE = "state"

        const val EXTRA_FD = "fd"
        const val EXTRA_WIDTH = "width"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_WALLPAPER_ID = "wallpaper_id"
        const val EXTRA_SUPPORTED = "supported"
        const val EXTRA_HAS_SUBJECT = "has_subject"
        const val EXTRA_STALE = "stale"
        const val EXTRA_SUBJECT_WALLPAPER_ID = "subject_wallpaper_id"
        const val EXTRA_BOUNDS = "bounds"
        const val EXTRA_SUBJECT_ID = "subject_id"
        const val EXTRA_ERROR = "error"

        const val ERROR_INVALID = "invalid"
        const val ERROR_EMPTY = "empty"
        const val ERROR_STALE = "stale"
        const val ERROR_UNSUPPORTED = "unsupported"
    }
}
