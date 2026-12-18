/*
 * SPDX-FileCopyrightText: eddro22
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import com.android.systemui.res.R
import com.android.systemui.rr.island.render.IslandGlyphs
import com.android.systemui.rr.island.render.IslandRenderer
import com.android.systemui.rr.island.render.IslandSpring
import java.util.concurrent.Executor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A song the player says comes later. */
class IslandSong(
    val id: Long,
    val title: CharSequence,
    val artist: CharSequence?,
    /** 0 when the player doesn't say. */
    val length: Long,
    val about: MediaDescription,
)

/**
 * What comes next in the player's own queue: read on the background executor once followed, then
 * only as the queue or the song changes.
 */
class IslandQueue(
    private val background: Executor,
    private val handler: Handler,
    private val count: Int,
    private val onNext: (List<IslandSong>) -> Unit,
) {
    private var id = UNKNOWN
    private var title: String? = null
    private var pass = 0

    /** On the background executor only. */
    private var items: List<MediaSession.QueueItem> = emptyList()

    fun follow(controller: MediaController?, id: Long, title: String?) {
        this.id = id
        this.title = title
        read { controller?.queue }
    }

    fun changed(queue: List<MediaSession.QueueItem>?) = read { queue }

    /** The song that plays now: its place in the queue, or its name for players that give none. */
    fun at(id: Long, title: String?) {
        if (this.id == id && this.title == title) return
        this.id = id
        this.title = title
        read(null)
    }

    fun stop() {
        pass++
    }

    private fun read(queue: (() -> List<MediaSession.QueueItem>?)?) {
        val mine = ++pass
        val id = id
        val title = title
        background.execute {
            if (queue != null) items = runCatching(queue).getOrNull().orEmpty()
            val next = after(id, title)
            handler.post { if (mine == pass) onNext(next) }
        }
    }

    private fun after(id: Long, title: String?): List<IslandSong> {
        var at = if (id == UNKNOWN) -1 else items.indexOfFirst { it.queueId == id }
        if (at < 0) at = items.indexOfFirst { it.description.title?.toString() == title }
        return items.asSequence().drop(at + 1).mapNotNull(::song).take(count).toList()
    }

    private fun song(item: MediaSession.QueueItem): IslandSong? {
        val about = item.description
        val title = about.title?.takeIf { it.isNotBlank() } ?: return null
        val length = runCatching { about.extras?.getLong(MediaMetadata.METADATA_KEY_DURATION) }.getOrNull()
        return IslandSong(item.queueId, title, about.subtitle, max(0L, length ?: 0L), about)
    }

    companion object {
        const val UNKNOWN = MediaSession.QueueItem.UNKNOWN_ID.toLong()
    }
}

/** "Up next" beside the camera: a small pill in a touch area of its own. */
class QueueButton(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val label = context.getString(R.string.rr_island_up_next)
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val type = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }

    /** The song's colour, worn while the queue is open. */
    var color = Color.WHITE
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 0 folded to 1 open. */
    var open = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = label
        val mask = GradientDrawable().apply {
            cornerRadius = 1000f
            setColor(Color.WHITE)
        }
        val side = (PAD * density).roundToInt()
        val top = ((TOUCH - PILL) / 2f * density).roundToInt()
        foreground = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null,
            InsetDrawable(mask, side, top, side, top))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (2 * PAD + START + GAP + CHEVRON + END) * density + type.measureText(label)
        setMeasuredDimension(resolveSize(w.roundToInt(), widthMeasureSpec),
            resolveSize((TOUCH * density).roundToInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val half = PILL / 2f * density
        val k = open.coerceIn(0f, 1f)
        body.color = IslandCard.blend(if (IslandCard.onGlass) IDLE_GLASS else IDLE,
            IslandRenderer.withAlpha(color, 0.2f), k)
        canvas.drawRoundRect(PAD * density, cy - half, width - PAD * density, cy + half, half, half, body)
        val tint = IslandCard.blend(IslandCard.TEXT, IslandCard.blend(color, Color.WHITE, 0.45f), k)
        val size = CHEVRON * density
        val glyphX = at(width - (PAD + END) * density - size, size)
        line.color = tint
        canvas.save()
        canvas.rotate(180f * open, glyphX + size / 2f, cy)
        IslandGlyphs.draw(canvas, IslandGlyphs.CHEVRON, glyphX + size / 2f, cy, size, line, 2.6f)
        canvas.restore()
        val room = width - (2 * PAD + START + GAP + END) * density - size
        val text = TextUtils.ellipsize(label, type, max(0f, room + 1f), TextUtils.TruncateAt.END)
        val x = at((PAD + START) * density, type.measureText(text, 0, text.length))
        type.color = tint
        canvas.drawText(text, 0, text.length, x, cy - (type.descent() + type.ascent()) / 2f, type)
    }

    private fun at(x: Float, w: Float) = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - x - w else x

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(if (open > 0.5f) AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
            else AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_EXPAND, AccessibilityNodeInfo.ACTION_COLLAPSE -> performClick()
        else -> super.performAccessibilityAction(action, arguments)
    }

    companion object {
        /** What its touch area has on either side of the pill. */
        const val PAD = 12f
        private const val TOUCH = 37f
        private const val PILL = 28f
        private const val START = 11f
        private const val GAP = 9.5f
        private const val CHEVRON = 15f
        private const val END = 5.5f
        private const val IDLE = 0x14FFFFFF
        private const val IDLE_GLASS = 0x1AFFFFFF
    }
}

/**
 * What folds out under the controls: a hairline and the songs, rising as they fade in. [lift] is
 * how far the line stands into the padding above.
 */
class QueueFold(
    context: Context,
    private val lift: Int,
    private val side: Int,
    private val onStep: (Float) -> Unit,
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val spring = IslandSpring(300f, 0.86f, 0.003f)
    private val line = Paint().apply { color = 0x1AFFFFFF }
    private val frame = Runnable { step() }

    var open = false
        set(value) {
            if (field == value) return
            field = value
            if (value) visibility = VISIBLE
            spring.animateTo(if (value) 1f else 0f, SystemClock.uptimeMillis())
            removeCallbacks(frame)
            step()
        }

    init {
        orientation = VERTICAL
        visibility = GONE
        setWillNotDraw(false)
    }

    private fun step() {
        val moving = spring.update(SystemClock.uptimeMillis())
        val k = spring.value
        alpha = (1.6f * k - 0.6f).coerceIn(0f, 1f)
        for (i in 0 until childCount) getChildAt(i).translationY = (1f - k) * RISE * density
        if (!moving && !open) visibility = GONE
        requestLayout()
        onStep(k)
        if (moving) postOnAnimation(frame)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth,
            lift + ((measuredHeight - lift) * min(spring.value, 1.1f)).roundToInt().coerceAtLeast(0))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(side.toFloat(), 0f, (width - side).toFloat(), max(1f, density), line)
    }

    override fun hasOverlappingRendering() = false

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(frame)
    }

    private companion object {
        const val RISE = 10f
    }
}
