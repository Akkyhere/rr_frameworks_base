/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.nowplaying

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import com.android.systemui.rr.island.render.NowPlayingIcons
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.max
import kotlin.math.roundToInt

class NowPlayingCover private constructor(context: Context) {

    fun interface Listener {
        fun onNowPlayingChanged()
    }

    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val bg: Handler by lazy {
        Handler(HandlerThread(TAG, Process.THREAD_PRIORITY_BACKGROUND).apply { start() }.looper)
    }
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val wanted = HashSet<String>()
    private var expandIntent: PendingIntent? = null
    private var expanded = false
    private var generation = 0

    var title: String? = null
        private set
    var artist: String? = null
        private set
    var cover: Bitmap? = null
        private set
    var favorite = false
        private set
    var favoritingIntent: PendingIntent? = null
        private set
    var playIntent: PendingIntent? = null
        private set
    var openIntent: PendingIntent? = null
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_SHOW -> onShow(intent)
                ACTION_EXPAND -> onExpand(intent)
                ACTION_HIDE -> clear()
            }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(ACTION_SHOW)
            addAction(ACTION_EXPAND)
            addAction(ACTION_HIDE)
        }
        this.context.registerReceiverAsUser(receiver, UserHandle.ALL, filter, PERMISSION, main,
            Context.RECEIVER_EXPORTED)
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                expandIfWanted()
                notifyListeners()
            }
        }
        val resolver = this.context.contentResolver
        for (key in arrayOf(NowPlayingIcons.SETTING, NowPlayingIcons.ISLAND_SETTING)) {
            resolver.registerContentObserver(Settings.System.getUriFor(key), false, observer,
                UserHandle.USER_ALL)
        }
    }

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun setWanted(owner: String, want: Boolean) {
        if (Looper.myLooper() != main.looper) {
            main.post { setWanted(owner, want) }
            return
        }
        if (want) {
            if (wanted.add(owner)) expandIfWanted()
        } else {
            wanted.remove(owner)
        }
    }

    fun matches(song: CharSequence?): Boolean = song != null && song.toString().trim() == title

    fun coverFor(song: CharSequence?): Bitmap? = cover?.takeIf { matches(song) }

    fun like() {
        val intent = favoritingIntent ?: return
        try {
            intent.send()
        } catch (e: PendingIntent.CanceledException) {
            return
        }
        favorite = !favorite
        notifyListeners()
    }

    private fun onShow(intent: Intent) {
        val song = intent.text(EXTRA_SONG_TITLE) ?: intent.text(EXTRA_TEXT) ?: return
        val by = intent.text(EXTRA_ARTIST_NAME)
        if (song != title || by != artist) {
            generation++
            title = song
            artist = by
            cover = null
            favorite = false
            playIntent = null
            expanded = false
        }
        intent.pending(EXTRA_FAVORITING_INTENT)?.let { favoritingIntent = it }
        intent.pending(EXTRA_OPEN_INTENT)?.let { openIntent = it }
        intent.pending(EXTRA_EXPAND_INTENT)?.let { expandIntent = it }
        expandIfWanted()
        notifyListeners()
    }

    private fun onExpand(intent: Intent) {
        val song = intent.text(EXTRA_SONG_TITLE)
        if (title == null || song != null && song != title) return
        favorite = intent.getBooleanExtra(EXTRA_IS_FAVORITE, favorite)
        intent.pending(EXTRA_DMP_INTENT)?.let { playIntent = it }
        intent.pending(EXTRA_FAVORITING_INTENT)?.let { favoritingIntent = it }
        val uri = intent.getStringExtra(EXTRA_ALBUM_ART_URI)?.takeIf { it.isNotEmpty() }
        if (uri != null && cover == null) load(Uri.parse(uri), generation)
        notifyListeners()
    }

    private fun load(uri: Uri, gen: Int) {
        bg.post {
            val bitmap = try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) {
                        decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val side = max(info.size.width, info.size.height)
                    if (side > COVER_PX) {
                        val scale = COVER_PX.toFloat() / side
                        decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                            (info.size.height * scale).roundToInt().coerceAtLeast(1))
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cover unreadable: $uri", e)
                null
            }
            if (bitmap != null) {
                main.post {
                    if (gen == generation) {
                        cover = bitmap
                        notifyListeners()
                    }
                }
            }
        }
    }

    private fun expandIfWanted() {
        if (expanded || title == null) return
        if (wanted.isEmpty() && NowPlayingIcons.style(context) != NowPlayingIcons.ART) return
        val intent = expandIntent ?: return
        expanded = true
        try {
            intent.send()
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "Expand intent canceled")
        }
    }

    private fun clear() {
        generation++
        title = null
        artist = null
        cover = null
        favorite = false
        favoritingIntent = null
        playIntent = null
        openIntent = null
        expandIntent = null
        expanded = false
        notifyListeners()
    }

    private fun notifyListeners() {
        listeners.forEach { it.onNowPlayingChanged() }
    }

    private fun Intent.text(key: String): String? =
        getCharSequenceExtra(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    private fun Intent.pending(key: String): PendingIntent? =
        getParcelableExtra(key, PendingIntent::class.java)

    companion object {
        private const val TAG = "RRNowPlayingCover"
        private const val COVER_PX = 192
        private const val ACTION_SHOW =
            "com.google.android.ambientindication.action.AMBIENT_INDICATION_SHOW"
        private const val ACTION_EXPAND =
            "com.google.android.ambientindication.action.AMBIENT_INDICATION_EXPAND"
        private const val ACTION_HIDE =
            "com.google.android.ambientindication.action.AMBIENT_INDICATION_HIDE"
        private const val PERMISSION =
            "com.google.android.ambientindication.permission.AMBIENT_INDICATION"
        private const val EXTRA = "com.google.android.ambientindication.extra."
        private const val EXTRA_TEXT = EXTRA + "TEXT"
        private const val EXTRA_SONG_TITLE = EXTRA + "SONG_TITLE"
        private const val EXTRA_ARTIST_NAME = EXTRA + "ARTIST_NAME"
        private const val EXTRA_OPEN_INTENT = EXTRA + "OPEN_INTENT"
        private const val EXTRA_FAVORITING_INTENT = EXTRA + "FAVORITING_INTENT"
        private const val EXTRA_EXPAND_INTENT = EXTRA + "EXPAND_INTENT"
        private const val EXTRA_ALBUM_ART_URI = EXTRA + "ALBUM_ART_URI"
        private const val EXTRA_IS_FAVORITE = EXTRA + "IS_FAVORITE"
        private const val EXTRA_DMP_INTENT = EXTRA + "DMP_INTENT"

        @Volatile
        private var instance: NowPlayingCover? = null

        @JvmStatic
        fun get(context: Context): NowPlayingCover =
            instance ?: synchronized(this) {
                instance ?: NowPlayingCover(context).also { instance = it }
            }
    }
}
