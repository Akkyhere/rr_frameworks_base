/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import com.android.systemui.rr.island.render.IslandTextRole

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.AnimationUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.android.settingslib.media.MediaOutputConstants
import com.android.systemui.res.R
import com.android.systemui.rr.island.render.IslandScene
import com.android.systemui.rr.island.render.IslandSpectrum
import com.android.systemui.rr.island.render.SpectrumBands
import com.android.systemui.rr.island.render.SpectrumPalette
import kotlin.math.abs
import kotlin.math.max

/**
 * Music: the art, title and artist with the output picker, a seek bar, then previous, play or
 * pause and next, all through the session's own controller, and the songs to come folded behind
 * a button. The position moves once a second, and only while the card is open and the music plays.
 */
class MusicCard : IslandCard() {
    private lateinit var backdrop: ImageView
    private lateinit var art: ImageView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var output: CardButton
    private lateinit var position: LinearLayout
    private lateinit var seek: SeekLine
    private lateinit var times: LinearLayout
    private var spectrum: SpectrumView? = null
    private val heard = Runnable { spectrum?.invalidate() }
    private lateinit var elapsed: TextView
    private lateinit var remaining: TextView
    private lateinit var previous: CardButton
    private lateinit var play: CardButton
    private lateinit var next: CardButton
    private lateinit var customRow: LinearLayout
    private var shownCustom: List<Pair<String, Int>>? = null
    private var queue: IslandQueue? = null
    private var upNext: QueueButton? = null
    private var fold: QueueFold? = null
    private val songs = ArrayList<SongRow>()
    private val handler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var playback: PlaybackState? = null
    private var duration = 0L
    private var closed = false

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            playback = state
            bindPlayback()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            bindPlayback()
        }

        override fun onQueueChanged(next: MutableList<MediaSession.QueueItem>?) {
            queue?.changed(next)
        }
    }

    override fun build(item: IslandItem): View {
        val frame = FrameLayout(context)
        backdrop = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.24f
            visibility = View.GONE
        }
        frame.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        val column = column()
        val top = row(12f)
        val style = window.repository.settings.spectrumStyle
        val live = if (window.repository.cardSpectrum) {
            SpectrumView(context, window.repository.sound.bands, style)
        } else {
            null
        }
        val ring = live != null && IslandSpectrum.isRing(style)
        spectrum = live
        if (live != null) {
            column.clipChildren = false
            column.clipToPadding = false
        }
        art = picture(round = ring, corner = 14f)
        if (ring) {
            val cell = FrameLayout(context)
            cell.addView(live, FrameLayout.LayoutParams(dp(RING), dp(RING), Gravity.CENTER))
            cell.addView(art, FrameLayout.LayoutParams(dp(RING_ART), dp(RING_ART), Gravity.CENTER))
            top.clipChildren = false
            top.addView(cell, LinearLayout.LayoutParams(dp(RING), dp(70f)))
        } else {
            top.addView(art, LinearLayout.LayoutParams(dp(56f), dp(56f)))
        }
        val texts = stack()
        title = text(17f, 700)
        artist = text(14f, color = MUTED)
        texts.addView(title)
        texts.addView(artist)
        top.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply {
            if (ring) marginStart = dp(6f)
        })
        output = button(context.getString(R.string.now_bar_output), CardGlyphs.headphones,
            fill = Color.TRANSPARENT) {
            output.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            output()
        }
        top.addView(output, LinearLayout.LayoutParams(actionHeightPx, actionHeightPx))
        top.setOnClickListener { window.openItem() }
        column.addView(top)

        // Time runs left to right whatever the language.
        position = stack()
        position.layoutDirection = View.LAYOUT_DIRECTION_LTR
        if (live != null && !ring) {
            // Stands 5 dp over the middle of the line, and makes the card 24 dp taller.
            position.clipChildren = false
            position.addView(live, LinearLayout.LayoutParams(-1,
                dp(SpectrumView.ABOVE + SpectrumView.TALL + SpectrumView.BELOW)).apply {
                topMargin = dp(29f - SpectrumView.TALL - SpectrumView.ABOVE)
                bottomMargin = dp(-5f - SpectrumView.BELOW)
            })
        }
        seek = SeekLine(context, { tick() }) { fraction -> seekTo(fraction) }
        position.addView(seek, LinearLayout.LayoutParams(-1, dp(20f)))
        times = LinearLayout(context)
        elapsed = text(12.5f, color = MUTED, role = IslandTextRole.TIMER).apply { fontFeatureSettings = "tnum" }
        remaining = text(12.5f, color = MUTED, role = IslandTextRole.TIMER).apply {
            fontFeatureSettings = "tnum"
            textAlignment = View.TEXT_ALIGNMENT_VIEW_END
        }
        times.addView(elapsed, LinearLayout.LayoutParams(0, -2, 1f))
        times.addView(remaining, LinearLayout.LayoutParams(0, -2, 1f))
        position.addView(times, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(1f) })
        column.addView(position, LinearLayout.LayoutParams(-1, -2))

        val controls = LinearLayout(context)
        controls.gravity = android.view.Gravity.CENTER_VERTICAL
        previous = button(context.getString(R.string.now_bar_previous), CardGlyphs.previous,
            fill = Color.TRANSPARENT) {
            previous.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            controller?.transportControls?.skipToPrevious()
        }
        play = button(context.getString(R.string.now_bar_pause), CardGlyphs.pause) {
            play.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            playPause()
        }
        next = button(context.getString(R.string.now_bar_next), CardGlyphs.next,
            fill = Color.TRANSPARENT) {
            next.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            controller?.transportControls?.skipToNext()
        }
        val playH = dp((56f * padScale).coerceIn(48f, 62f))
        controls.addView(previous, LinearLayout.LayoutParams(dp(56f), actionHeightPx))
        controls.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
        controls.addView(play, LinearLayout.LayoutParams(dp(72f), playH))
        controls.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
        controls.addView(next, LinearLayout.LayoutParams(dp(56f), actionHeightPx))
        column.addView(controls, LinearLayout.LayoutParams(-1, -2))

        customRow = row(8f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        column.addView(customRow, LinearLayout.LayoutParams(-1, -2))
        frame.addView(if (window.repository.settings.queue) folding(column) else column,
            FrameLayout.LayoutParams(-1, -2))
        return frame
    }

    /** [column] over what plays next, folded until "Up next" beside the camera opens it. */
    private fun folding(column: View): View {
        // One row where the screen is short.
        val count = if (context.resources.displayMetrics.heightPixels < dp(520f)) 1 else MAX_SONGS
        queue = IslandQueue(window.repository.bgExecutor, handler, count, ::bindNext)
        val button = QueueButton(context)
        val lift = bottomPadPx - dp(GAP * padScale)
        val fold = QueueFold(context, lift, sidePadPx) { button.open = it }
        fold.setPadding(sidePadPx - dp(8f), dp(9f), sidePadPx - dp(8f), dp(11f))
        repeat(count) {
            val row = SongRow()
            songs += row
            fold.addView(row.view, LinearLayout.LayoutParams(-1, max(dp(44f), dp(48f * padScale))))
        }
        button.visibility = View.GONE
        button.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            fold.open = !fold.open
        }
        head().hold(button, dp(QueueButton.PAD + 2f))
        upNext = button
        this.fold = fold
        return stack().apply {
            addView(column, LinearLayout.LayoutParams(-1, -2))
            addView(fold, LinearLayout.LayoutParams(-1, -2).apply { topMargin = -lift })
        }
    }

    private fun bindNext(next: List<IslandSong>) {
        if (closed) return
        upNext?.visibility = if (next.isEmpty()) View.GONE else View.VISIBLE
        // An emptied queue folds away with the songs it had.
        if (next.isEmpty()) fold?.open = false
        else songs.forEachIndexed { i, row -> row.bind(next.getOrNull(i)) }
    }

    /** A song to come; a tap skips to it where the player lets one. */
    private inner class SongRow {
        private val art = picture(round = false, corner = 9f)
        private val title = text(15f, 600)
        private val artist = text(13f, color = MUTED)
        private val length = text(13f, color = MUTED, role = IslandTextRole.TIMER).apply {
            fontFeatureSettings = "tnum"
        }
        private var song: IslandSong? = null
        val view = row(12f)

        init {
            val texts = stack()
            texts.addView(title)
            texts.addView(artist)
            view.setPadding(dp(8f), 0, dp(8f), 0)
            view.addView(art, LinearLayout.LayoutParams(dp(36f), dp(36f)))
            view.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            view.addView(length)
            val mask = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(Color.WHITE)
            }
            view.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, mask)
            view.setOnClickListener {
                val song = song ?: return@setOnClickListener
                it.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
                controller?.transportControls?.skipToQueueItem(song.id)
            }
        }

        fun bind(next: IslandSong?) {
            view.visibility = if (next == null) View.GONE else View.VISIBLE
            song = next ?: return
            title.text = next.title
            artist.text = next.artist
            artist.visibility = if (next.artist.isNullOrEmpty()) View.GONE else View.VISIBLE
            length.text = if (next.length > 0L) IslandItem.formatDuration(next.length) else ""
            length.visibility = if (next.length > 0L) View.VISIBLE else View.GONE
            val cover = controller?.let { player ->
                window.repository.songImage(player, next) {
                    if (it != null && song === next) art.setImageBitmap(it)
                }
            }
            if (cover != null) art.setImageBitmap(cover)
            else art.setImageDrawable(InitialsDrawable("", item.color, CardGlyphs.of(item)))
        }
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        if (old == null || old.controller?.sessionToken != item.controller?.sessionToken) {
            attach(item.controller)
        }
        title.text = item.title
        artist.text = item.text
        artist.visibility = if (item.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (old == null || old.art !== item.art || old.appIcon !== item.appIcon ||
            old.source?.art !== item.source?.art) {
            bindPicture(art, item, person = false)
            bindBackdrop(item)
        } else {
            updateBackdropVisibility(item)
        }
        play.fill = item.color
        play.tint = ink(item.color)
        output.tint = blend(item.color, Color.WHITE, 0.35f)
        seek.color = item.color
        seek.clear = window.tintOf(item) != 0
        upNext?.color = item.color
        spectrum?.let {
            it.palette.set(window.repository.settings.spectrumColor,
                context.getColor(android.R.color.system_accent1_400), item.color, item.second)
            it.invalidate()
        }
        bindPlayback()
    }

    private fun bindBackdrop(item: IslandItem) {
        if (!window.repository.settings.musicArtBlur || onGlass ||
            (item.source?.art == null && item.art == null)) {
            backdrop.setImageDrawable(null)
            backdrop.visibility = View.GONE
            return
        }
        val key = item.key
        val scaled = window.repository.backdropImage(item) { bmp ->
            if (closed || this.item.key != key || onGlass ||
                !window.repository.settings.musicArtBlur) {
                return@backdropImage
            }
            if (bmp != null) {
                backdrop.setImageBitmap(bmp)
                backdrop.visibility = View.VISIBLE
            } else {
                backdrop.setImageDrawable(null)
                backdrop.visibility = View.GONE
            }
        }
        if (scaled != null) {
            backdrop.setImageBitmap(scaled)
            backdrop.visibility = View.VISIBLE
        } else {
            backdrop.visibility = View.GONE
        }
    }

    private fun updateBackdropVisibility(item: IslandItem) {
        val show = window.repository.settings.musicArtBlur && !onGlass &&
            (item.source?.art != null || item.art != null)
        if (!show) {
            backdrop.visibility = View.GONE
        } else if (backdrop.drawable == null) {
            bindBackdrop(item)
        } else {
            backdrop.visibility = View.VISIBLE
        }
    }

    override fun ticks(item: IslandItem) = playing(item) && duration > 0L

    override fun tick() {
        val length = duration
        val at = position()
        val shown = length > 0L && at >= 0L
        // A stream without a length has no line, but still a spectrum.
        val strip = spectrum?.ring == false
        position.visibility = if (shown || strip) View.VISIBLE else View.GONE
        seek.visibility = if (shown) View.VISIBLE else View.GONE
        times.visibility = seek.visibility
        if (!shown) {
            spectrum?.lit = 1f
            return
        }
        val now = if (seek.dragging) (seek.fraction * length).toLong() else at
        if (!seek.dragging) seek.fraction = at.toFloat() / length
        spectrum?.lit = seek.fraction
        elapsed.text = IslandItem.formatDuration(now)
        remaining.text = "-" + IslandItem.formatDuration(length - now)
        seek.stateDescription = context.getString(R.string.rr_island_position,
            IslandItem.formatDuration(now), IslandItem.formatDuration(length))
    }

    override fun onClose() {
        closed = true
        queue?.stop()
        window.repository.sound.show(heard, false)
        backdrop.setImageDrawable(null)
        controller?.unregisterCallback(callback)
        controller = null
    }

    private fun attach(next: MediaController?) {
        controller?.unregisterCallback(callback)
        controller = next
        playback = next?.playbackState
        duration = next?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        next?.registerCallback(callback, handler)
        queue?.follow(next, playback?.activeQueueItemId ?: IslandQueue.UNKNOWN, item.title.toString())
    }

    private fun playing(item: IslandItem): Boolean =
        playback?.isActive ?: item.playing

    /** Where the music is now, from the last state and how fast it plays; -1 when unknown. */
    private fun position(): Long {
        val state = playback ?: return -1L
        if (state.position < 0L) return -1L
        var at = state.position
        if (state.state == PlaybackState.STATE_PLAYING) {
            val since = SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
            at += (since * state.playbackSpeed).toLong()
        }
        return at.coerceIn(0L, max(duration, 0L))
    }

    private fun bindPlayback() {
        if (closed) return
        val playing = playing(item)
        play.set(context.getString(if (playing) R.string.now_bar_pause else R.string.now_bar_play),
            if (playing) CardGlyphs.pause else CardGlyphs.play, false)
        // Apps that publish no actions still take the buttons.
        val actions = playback?.actions?.takeIf { it != 0L } ?: ALL
        previous.isEnabled = actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L
        next.isEnabled = actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L
        seek.seekable = actions and PlaybackState.ACTION_SEEK_TO != 0L
        queue?.at(playback?.activeQueueItemId ?: IslandQueue.UNKNOWN, item.title.toString())
        for (row in songs) row.view.isEnabled = actions and PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM != 0L
        bindCustomActions()
        window.repository.sound.show(heard, playing && spectrum != null)
        tick()
        window.updateTicking()
    }

    private fun bindCustomActions() {
        val list = playback?.customActions?.take(MAX_CUSTOM).orEmpty()
        val clear = window.tintOf(item) != 0
        for (i in 0 until customRow.childCount) (customRow.getChildAt(i) as CardButton).clear = clear
        val sig = list.map { it.action to it.icon }
        if (sig == shownCustom) return
        shownCustom = sig
        customRow.removeAllViews()
        if (list.isEmpty()) {
            customRow.visibility = View.GONE
            return
        }
        val pkg = item.packageName ?: controller?.packageName
        val pkgRes = pkg?.let { runCatching { context.packageManager.getResourcesForApplication(it) }.getOrNull() }
        for (ca in list) {
            val iconDrawable = if (ca.icon != 0 && pkgRes != null) {
                runCatching { pkgRes.getDrawable(ca.icon, null) }.getOrNull()
            } else {
                null
            }
            val btn = button(ca.name, fill = BUTTON, tint = TEXT, showLabel = iconDrawable == null) {
                customRow.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
                controller?.transportControls?.sendCustomAction(ca, ca.extras)
            }
            btn.clear = clear
            iconDrawable?.let { btn.setIcon(it) }
            customRow.addView(btn, LinearLayout.LayoutParams(
                if (iconDrawable != null) dp(44f) else -2, dp(36f)))
        }
        customRow.visibility = View.VISIBLE
    }

    private fun playPause() {
        val controls = controller?.transportControls ?: return
        if (playing(item)) controls.pause() else controls.play()
    }

    private fun seekTo(fraction: Float) {
        if (duration <= 0L) return
        val target = if (fraction >= 0.995f && duration > 1500L) {
            duration - 750L
        } else {
            (fraction * duration).toLong()
        }
        controller?.transportControls?.seekTo(target)
    }

    /** The output picker for this app's session, else the app. */
    private fun output() {
        val pkg = item.packageName ?: controller?.packageName
        if (pkg == null) {
            window.openItem()
            return
        }
        val intent = Intent(MediaOutputConstants.ACTION_LAUNCH_MEDIA_OUTPUT_DIALOG)
            .setPackage(context.packageName)
            .putExtra(MediaOutputConstants.EXTRA_PACKAGE_NAME, pkg)
            .putExtra(MediaOutputConstants.EXTRA_USER_HANDLE, UserHandle.of(ActivityManager.getCurrentUser()))
        controller?.sessionToken?.let { intent.putExtra(MediaOutputConstants.KEY_MEDIA_SESSION_TOKEN, it) }
        window.dismissNow()
        context.sendBroadcast(intent)
    }

    private companion object {
        /** A round spectrum's box, and the cover in it. */
        const val RING = 76f
        const val RING_ART = 46f
        const val MAX_CUSTOM = 3
        const val MAX_SONGS = 3
        const val ALL = PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM
    }
}

/** What plays, on the seek line or round the cover as its style goes; 30 fps while it moves. */
private class SpectrumView(
    context: Context,
    private val bands: SpectrumBands,
    private val style: Int,
) : View(context) {
    val ring = IslandSpectrum.isRing(style)
    val palette = SpectrumPalette()
    private val density = resources.displayMetrics.density
    private val spectrum = IslandSpectrum(density)
    private val frame = Runnable { invalidate() }
    private var moving = false

    /** Where the song is: what's past it waits dimmed. */
    var lit = 1f
        set(value) {
            if (field == value) return
            field = value
            if (!ring) invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val now = AnimationUtils.currentAnimationTimeMillis()
        bands.step(now)
        if (ring) {
            val half = width / 2f
            spectrum.ring(canvas, style, bands, palette, half, half, half, HOLE * density, now)
        } else {
            val w = width - 2f * SIDE * density
            spectrum.line(canvas, style, bands, palette, SIDE * density, ABOVE * density, w,
                TALL * density, now, lit = w * lit)
        }
        val on = bands.moving(now) || (style == IslandSpectrum.PEAKS && !spectrum.resting)
        if (on != moving) {
            moving = on
            setRequestedFrameRate(
                if (on) REQUESTED_FRAME_RATE_CATEGORY_LOW else REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
        }
        removeCallbacks(frame)
        if (on) postDelayed(frame, IslandScene.BAR_FRAME_MS)
    }

    companion object {
        const val TALL = 31f
        /** Room for what a style draws past its own height. */
        const val ABOVE = 6f
        const val BELOW = 4f
        /** As far in as [SeekLine]'s track. */
        private const val SIDE = 7f
        private const val HOLE = 25.5f
    }
}

/** The seek bar: a 6 dp track in the art's colour and a white thumb to drag. */
class SeekLine(
    context: Context,
    private val onDrag: () -> Unit,
    private val onSeek: (Float) -> Unit,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = 7f * density
    private val half = 3f * density
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var preTouchFraction = 0f
    private var aborted = false
    private val holdActivate = Runnable {
        if (!seekable || aborted || dragging) return@Runnable
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        fraction = at(downX)
        onDrag()
    }

    var fraction = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (field == v) return
            field = v
            invalidate()
        }

    var color = Color.WHITE
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** The empty track is see-through, for a body of any colour. */
    var clear = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var seekable = true
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var dragging = false
        private set

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val left = thumb
        val right = width - thumb
        val x = left + (right - left) * fraction
        paint.color = if (clear) IslandCard.TRACK_GLASS else IslandCard.TRACK
        canvas.drawRoundRect(left, cy - half, right, cy + half, half, half, paint)
        paint.color = color
        canvas.drawRoundRect(left, cy - half, max(x, left + 2 * half), cy + half, half, half, paint)
        if (seekable) {
            paint.color = Color.WHITE
            canvas.drawCircle(x, cy, thumb, paint)
        }
    }

    /** True when [localX] lands within the thumb's direct-grab zone. */
    fun isThumbHit(localX: Float): Boolean {
        if (!seekable || width <= 0) return false
        val thumbX = thumb + (width - 2 * thumb) * fraction
        return abs(localX - thumbX) <= THUMB_HIT_DP * density
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(holdActivate)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!seekable) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(holdActivate)
                downX = e.x
                downY = e.y
                downTime = SystemClock.uptimeMillis()
                preTouchFraction = fraction
                aborted = false
                if (isThumbHit(e.x)) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    dragging = true
                    fraction = at(e.x)
                    onDrag()
                } else {
                    dragging = false
                    postDelayed(holdActivate, HOLD_MS)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    if (abs(e.y - downY) > MAX_DRIFT_DP * density) {
                        removeCallbacks(holdActivate)
                        dragging = false
                        aborted = true
                        fraction = preTouchFraction
                        parent?.requestDisallowInterceptTouchEvent(false)
                        onDrag()
                    } else {
                        fraction = at(e.x)
                        onDrag()
                    }
                } else if (!aborted && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) {
                    removeCallbacks(holdActivate)
                    aborted = true
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(holdActivate)
                if (dragging) {
                    val target = at(e.x)
                    fraction = target
                    dragging = false
                    onSeek(target)
                } else if (!aborted && abs(e.x - downX) <= slop && abs(e.y - downY) <= slop) {
                    val target = at(e.x)
                    fraction = target
                    onSeek(target)
                }
                aborted = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(holdActivate)
                dragging = false
                aborted = false
                fraction = preTouchFraction
                onDrag()
            }
        }
        return true
    }

    private fun at(x: Float) = ((x - thumb) / (width - 2 * thumb)).coerceIn(0f, 1f)

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = SeekBar::class.java.name
        if (seekable) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> onSeek((fraction + STEP).coerceAtMost(1f))
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> onSeek((fraction - STEP).coerceAtLeast(0f))
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }

    private companion object {
        const val STEP = 0.05f
        const val THUMB_HIT_DP = 22f
        const val HOLD_MS = 120L
        const val MAX_DRIFT_DP = 24f
    }
}
