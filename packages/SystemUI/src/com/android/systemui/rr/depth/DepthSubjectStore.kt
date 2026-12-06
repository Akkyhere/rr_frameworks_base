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
import android.provider.Settings
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Properties
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object DepthSubjectStore {

    private const val SUBJECT = "subject.png"
    private const val META = "subject.meta"

    /** Serialises subject writes within System UI. */
    val lock = Any()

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
        val dir = dir(context, userId)
        if (!AtomicFile(File(dir, SUBJECT)).exists()) return null
        val props = Properties()
        try {
            AtomicFile(File(dir, META)).openRead().use { props.load(it) }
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

    @JvmStatic
    @Throws(IOException::class)
    fun write(context: Context, userId: Int, cut: DepthCut, wallpaperId: Int) {
        val dir = dir(context, userId)
        dir.mkdirs()
        writeAtomic(File(dir, SUBJECT)) {
            if (!cut.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException()
        }
        val props =
            Properties().apply {
                setProperty("wallpaper_id", wallpaperId.toString())
                setProperty("left", cut.bounds.left.toString())
                setProperty("top", cut.bounds.top.toString())
                setProperty("right", cut.bounds.right.toString())
                setProperty("bottom", cut.bounds.bottom.toString())
                setProperty("width", cut.frame.x.toString())
                setProperty("height", cut.frame.y.toString())
            }
        writeAtomic(File(dir, META)) { props.store(it, null) }
    }

    @JvmStatic
    fun clear(context: Context, userId: Int) {
        val dir = dir(context, userId)
        AtomicFile(File(dir, SUBJECT)).delete()
        AtomicFile(File(dir, META)).delete()
    }

    @JvmStatic
    fun bumpSubjectId(context: Context, userId: Int) {
        val resolver = context.contentResolver
        val id = Settings.System.getIntForUser(resolver, DepthSettings.SUBJECT_ID, 0, userId)
        Settings.System.putIntForUser(resolver, DepthSettings.SUBJECT_ID, id + 1, userId)
    }

    private inline fun writeAtomic(file: File, write: (FileOutputStream) -> Unit) {
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            write(out)
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
    }
}
