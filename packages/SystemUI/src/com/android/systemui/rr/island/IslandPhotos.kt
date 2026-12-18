/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.content.ContentResolver
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.MediaDescription
import android.net.Uri
import android.os.Handler
import android.os.UserHandle
import android.provider.ContactsContract
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.PhoneLookup
import android.util.Log
import android.util.LruCache
import java.util.concurrent.Executor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Caller and sender photos and album art for the island: decoded on the background executor,
 * cropped square and scaled to [PILL] or [CARD] px, and kept in small LRUs by notification key or
 * shortcut id. Everything but the load functions runs on the main thread.
 */
class IslandPhotos(
    private val context: Context,
    private val launcherApps: LauncherApps,
    private val bgExecutor: Executor,
    private val handler: Handler,
) {
    private val pills = LruCache<String, Bitmap>(PILL_ENTRIES)
    private val cards = LruCache<String, Bitmap>(CARD_ENTRIES)
    private val rows = LruCache<String, Bitmap>(ROW_ENTRIES)
    private val backdrops = LruCache<String, Bitmap>(BACKDROP_ENTRIES)
    private val waiting = HashMap<String, LinkedHashSet<(Bitmap?) -> Unit>>()
    private var generation = 0

    /**
     * The image cached as [id], else null after starting [load] on the background executor;
     * [onLoaded] runs on the main thread once it is in. A load that finds nothing is cached too.
     */
    fun get(id: String, size: Int, load: () -> Bitmap?, onLoaded: (Bitmap?) -> Unit): Bitmap? {
        val key = "$size:$id"
        val cache = when {
            size == BACKDROP -> backdrops
            size == ROW -> rows
            size > PILL -> cards
            else -> pills
        }
        cache.get(key)?.let { return it.takeIf { it !== NONE } }
        waiting[key]?.let {
            it += onLoaded
            return null
        }
        waiting[key] = linkedSetOf(onLoaded)
        val loadGeneration = generation
        bgExecutor.execute {
            val bitmap = try {
                load()
            } catch (e: Exception) {
                Log.w(TAG, "Unable to load island image", e)
                null
            }
            handler.post {
                if (generation != loadGeneration) return@post
                cache.put(key, bitmap ?: NONE)
                waiting.remove(key)?.forEach { it(bitmap) }
            }
        }
        return null
    }

    fun clear() {
        generation++
        waiting.clear()
        pills.evictAll()
        cards.evictAll()
        rows.evictAll()
        backdrops.evictAll()
    }

    val size: Int get() = pills.size() + cards.size() + rows.size() + backdrops.size()

    // Background thread from here on.

    fun fromIcon(icon: Icon?, size: Int): Bitmap? =
        icon?.loadDrawable(context)?.let { square(it, size) }

    /** Decodes an icon or bitmap preserving aspect ratio up to [maxDim] px. */
    fun fromIconFit(icon: Icon?, maxDim: Int): Bitmap? {
        val d = icon?.loadDrawable(context) ?: return null
        if (d is BitmapDrawable) return d.bitmap?.let { fit(it, maxDim) }
        val w = d.intrinsicWidth.takeIf { it > 0 } ?: maxDim
        val h = d.intrinsicHeight.takeIf { it > 0 } ?: maxDim
        val scale = min(1f, maxDim.toFloat() / maxOf(w, h))
        val outW = (w * scale).roundToInt().coerceAtLeast(1)
        val outH = (h * scale).roundToInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, outW, outH)
        d.draw(Canvas(out))
        return out
    }

    fun fit(bitmap: Bitmap, maxDim: Int): Bitmap {
        val source = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return bitmap
        } else {
            bitmap
        }
        val largest = maxOf(source.width, source.height)
        if (largest <= 0 || largest <= maxDim) return source
        val f = maxDim.toFloat() / largest
        val out = Bitmap.createBitmap(source, 0, 0, source.width, source.height,
            Matrix().apply { setScale(f, f) }, true)
        if (source !== bitmap && source !== out) source.recycle()
        return out
    }

    fun fromShortcut(shortcut: ShortcutInfo, size: Int): Bitmap? =
        fromIcon(launcherApps.getShortcutIcon(shortcut), size)

    /** A queued song's cover: the player's bitmap, or the content it points at. Never the network. */
    fun fromSong(song: MediaDescription, user: UserHandle, size: Int): Bitmap? {
        song.iconBitmap?.let { return scaled(it, size) }
        val uri = song.iconUri ?: return null
        if (uri.scheme != ContentResolver.SCHEME_CONTENT &&
            uri.scheme != ContentResolver.SCHEME_ANDROID_RESOURCE) return null
        return decode(userContext(user).contentResolver, uri, size)
    }

    /** The contact's own photo for a content://com.android.contacts or tel: uri, else null. */
    fun fromContact(uri: String, user: UserHandle, size: Int): Bitmap? {
        val parsed = Uri.parse(uri)
        val resolver = userContext(user).contentResolver
        val photo = when (parsed.scheme) {
            ContentResolver.SCHEME_CONTENT ->
                if (parsed.authority == ContactsContract.AUTHORITY) {
                    query(resolver, parsed, Contacts.PHOTO_THUMBNAIL_URI)
                } else {
                    null
                }
            SCHEME_TEL -> parsed.schemeSpecificPart?.takeIf { it.isNotBlank() }?.let {
                query(resolver, Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(it)),
                    PhoneLookup.PHOTO_THUMBNAIL_URI)
            }
            else -> null
        } ?: return null
        return decode(resolver, Uri.parse(photo), size)
    }

    /** [bitmap] cropped to its centre square and scaled down to [size]. */
    fun scaled(bitmap: Bitmap, size: Int): Bitmap {
        val source = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return bitmap
        } else {
            bitmap
        }
        val side = min(source.width, source.height)
        if (side <= 0 || (source.width == source.height && side <= size)) return source
        val f = min(size, side).toFloat() / side
        val out = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2,
            side, side, Matrix().apply { setScale(f, f) }, true)
        if (source !== bitmap && source !== out) source.recycle()
        return out
    }

    fun blurred(bitmap: Bitmap, size: Int): Bitmap {
        val small = scaled(bitmap, size)
        val w = small.width
        val h = small.height
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== bitmap) small.recycle()
        repeat(BLUR_PASSES) {
            boxBlur(px, w, h, rows = true)
            boxBlur(px, w, h, rows = false)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun boxBlur(px: IntArray, w: Int, h: Int, rows: Boolean) {
        val lines = if (rows) h else w
        val length = if (rows) w else h
        val span = 2 * BLUR_RADIUS + 1
        val line = IntArray(length)
        val sum = IntArray(4)
        for (l in 0 until lines) {
            for (i in 0 until length) line[i] = px[if (rows) l * w + i else i * w + l]
            sum.fill(0)
            for (i in -BLUR_RADIUS..BLUR_RADIUS) add(sum, line[i.coerceIn(0, length - 1)], 1)
            for (i in 0 until length) {
                px[if (rows) l * w + i else i * w + l] = ((sum[0] / span) shl 24) or
                    ((sum[1] / span) shl 16) or ((sum[2] / span) shl 8) or (sum[3] / span)
                add(sum, line[(i + BLUR_RADIUS + 1).coerceAtMost(length - 1)], 1)
                add(sum, line[(i - BLUR_RADIUS).coerceAtLeast(0)], -1)
            }
        }
    }

    private fun add(sum: IntArray, c: Int, sign: Int) {
        sum[0] += sign * (c ushr 24)
        sum[1] += sign * (c shr 16 and 0xFF)
        sum[2] += sign * (c shr 8 and 0xFF)
        sum[3] += sign * (c and 0xFF)
    }

    private fun square(drawable: Drawable, size: Int): Bitmap? {
        if (drawable is BitmapDrawable) return drawable.bitmap?.let { scaled(it, size) }
        val w = drawable.intrinsicWidth
        val h = drawable.intrinsicHeight
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        if (w > 0 && h > 0) {
            val f = size.toFloat() / min(w, h)
            val dw = (w * f).roundToInt()
            val dh = (h * f).roundToInt()
            drawable.setBounds((size - dw) / 2, (size - dh) / 2, (size + dw) / 2, (size + dh) / 2)
        } else {
            drawable.setBounds(0, 0, size, size)
        }
        drawable.draw(Canvas(out))
        return out
    }

    private fun query(resolver: ContentResolver, uri: Uri, column: String): String? =
        resolver.query(uri, arrayOf(column), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun decode(resolver: ContentResolver, uri: Uri, size: Int): Bitmap {
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val f = size.toFloat() / min(info.size.width, info.size.height).coerceAtLeast(1)
            if (f < 1f) {
                decoder.setTargetSize((info.size.width * f).roundToInt().coerceAtLeast(1),
                    (info.size.height * f).roundToInt().coerceAtLeast(1))
            }
        }
        val cropped = scaled(decoded, size)
        if (cropped !== decoded) decoded.recycle()
        return cropped
    }

    private fun userContext(user: UserHandle): Context =
        if (user.identifier < 0 || user == context.user) {
            context
        } else {
            try {
                context.createContextAsUser(user, 0)
            } catch (e: RuntimeException) {
                context
            }
        }

    companion object {
        /** The pill's photos and art: 20 dp at up to 3.5x. */
        const val PILL = 72
        /** The cards' 56 dp photos and art. */
        const val CARD = 192
        /** A queued song's 36 dp cover. */
        const val ROW = 128
        /** Blurred music card backdrop size. */
        const val BACKDROP = 96
        /** BigPictureStyle preview max dimension. */
        const val BIG_PICTURE = 480
        private const val PILL_ENTRIES = 16
        private const val CARD_ENTRIES = 4
        private const val ROW_ENTRIES = 8
        private const val BACKDROP_ENTRIES = 4
        private const val BLUR_RADIUS = 1
        private const val BLUR_PASSES = 3
        private const val SCHEME_TEL = "tel"
        private const val TAG = "RRIslandPhotos"
        /** A load that found nothing. */
        private val NONE = Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8)
    }
}
