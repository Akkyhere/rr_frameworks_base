/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * What's on Remixer's sample card: a song with its spectrum and the ones after it, or a message,
 * laid out as the real cards are. Everything here is in dp, from the card's corner.
 */
internal class SampleContent(
    private val context: Context,
    private val renderer: IslandRenderer,
    private val songs: SampleSongs,
    private val beat: SampleBeat,
    private val photo: Bitmap,
) {
    /** The card's own words, in the phone's language. */
    class Words(
        val music: String = "Music",
        val messages: String = "Messages",
        val now: String = "now",
        val unread: String = "2 new",
        val upNext: String = "Up next",
        val reply: String = "Reply",
    )

    var words = Words()
        set(value) {
            field = value
            upNextWidth = small.measureText(value.upNext) + 38.4f
        }
    /** The message instead of the song. */
    var message = false
    var spectrumOn = false
    var appName = true
    var upNext = true
        set(value) {
            field = value
            if (!value) queueOpen = false
        }
    var queueOpen = false
    /** How many songs the queue shows. */
    var rows = 3
    /** What's under a finger, one of the hits, and where the thumb is held, or -1. */
    var pressed = NONE
    var held = -1f
    /** The body has the cover's colour. */
    var tinted = false

    /** The ring around the camera, empty without one. */
    val hole = RectF()
    private var width = 0f
    var height = 0f
        private set
    private var top = 0f
    private var round = 0f
    private var seek = 0f
    private var controls = 0f
    private var queueTop = 0f

    private val density = context.resources.displayMetrics.density
    private val line = IslandSpring(320f, 0.86f, 0.004f)
    private val ring = IslandSpring(320f, 0.86f, 0.004f)
    private val head = IslandSpring(320f, 0.9f, 0.004f)
    private val queue = IslandSpring(300f, 0.86f, 0.003f)

    private val title = type(17f, 700)
    private val below = type(14f, 500)
    private val small = type(13f, 600)
    private val aside = type(13f, 500)
    private val times = type(12.5f, 500)
    private val row = type(15f, 600)
    private val chat = type(15f, 500)
    private val chip = type(13.5f, 600)
    private var upNextWidth = small.measureText(words.upNext) + 38.4f

    private val spectrum = IslandSpectrum(1f)
    private val palette = SpectrumPalette()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
    }
    private val bubble = Path()
    private var monetButton = 0
    private var monetTrack = 0
    private var second = -1L
    private var length = -1L
    private var elapsed = ""
    private var remaining = ""

    init {
        refreshTheme()
    }

    fun refreshTheme() {
        val base = IslandRenderer.resolveMonetSurface(context)
        monetButton = IslandRenderer.blend(IslandRenderer.blend(base, Color.WHITE, 0.08f),
            context.getColor(android.R.color.system_accent1_800), 0.16f)
        monetTrack = IslandRenderer.blend(monetButton, Color.WHITE, 0.09f)
    }

    private fun type(size: Float, weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG or
        Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        val metrics = context.resources.displayMetrics
        textSize = min(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, metrics) /
            metrics.density, size * MAX_FONT_SCALE)
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
        fontFeatureSettings = "tnum"
    }

    /** Sends every part where the settings have it, [atOnce] while nobody sees them. */
    fun settle(now: Long, atOnce: Boolean) {
        line.goTo(if (spectrumOn) 1f else 0f, now, atOnce)
        ring.goTo(if (IslandSpectrum.isRing(renderer.spectrumStyle)) 1f else 0f, now, atOnce)
        head.goTo(if (appName) 1f else 0f, now, atOnce)
        queue.goTo(if (queueOpen) 1f else 0f, now, atOnce)
    }

    private fun IslandSpring.goTo(to: Float, now: Long, atOnce: Boolean) {
        if (atOnce) snap(to) else animateTo(to, now)
    }

    fun step(now: Long) {
        line.update(now)
        ring.update(now)
        head.update(now)
        queue.update(now)
    }

    /** Lays out a card [w] wide. */
    fun lay(w: Float) {
        width = w
        top = max(TOP, hole.bottom + 10f)
        round = line.value * ring.value
        seek = top + 72f + 14f * round + 24f * line.value * (1f - ring.value)
        controls = seek + 53f
        queueTop = controls + 72f
        height = if (message) top + MESSAGE else controls + 76f + queue.value * queueHeight
    }

    /** How tall the card gets with everything where [settle] sends it. */
    val fullHeight: Float
        get() = if (message) top + MESSAGE else top + 201f + queue.target * queueHeight +
            line.target * if (ring.target == 1f) 14f else 24f

    val queueHeight: Float get() = 16f + ROW * rows

    private val glassy: Boolean get() = renderer.surface == IslandRenderer.SURFACE_GLASS

    private val button: Int
        get() = when {
            glassy || tinted -> 0x1FFFFFFF
            renderer.surface == IslandRenderer.SURFACE_MONET -> monetButton
            else -> 0xFF1A1A1C.toInt()
        }

    private val track: Int
        get() = when {
            glassy || tinted -> 0x33FFFFFF
            renderer.surface == IslandRenderer.SURFACE_MONET -> monetTrack
            else -> 0xFF28282C.toInt()
        }

    /** How long this can go without a frame: 0 for not at all, -1 for as long as nothing happens. */
    fun wait(now: Long): Long = when {
        line.running || ring.running || head.running || queue.running || held >= 0f -> 0L
        message -> -1L
        songs.swap(now) < 1f -> 0L
        spectrumOn && (beat.bands.moving(now) ||
            renderer.spectrumStyle == IslandSpectrum.PEAKS && !spectrum.resting) -> IslandScene.BAR_FRAME_MS
        beat.playing -> SECOND - songs.position(now) % SECOND
        else -> -1L
    }

    /** What's at ([x], [y]). */
    fun hit(x: Float, y: Float): Int {
        if (message) return NONE
        if (upNext && y < TOP && x > upNextEnd - upNextWidth - 12f && x < upNextEnd + 12f) return UP_NEXT
        if (abs(x - thumb) <= 22f && y > seek - 8f && y < seek + 28f) return SEEK
        if (y >= controls && y < controls + 56f) {
            if (x >= 20f && x < 76f) return PREVIOUS
            if (x >= width - 76f && x < width - 20f) return NEXT
            if (abs(x - width / 2f) <= 36f) return PLAY
        }
        val i = ((y - queueTop - 9f) / ROW).toInt()
        return if (queueOpen && y > queueTop + 9f && i < rows) SONG + i else NONE
    }

    /** How far along the seek line [x] is. */
    fun along(x: Float): Float = ((x - 20f) / (width - 40f)).coerceIn(0f, 1f)

    private var thumb = 0f

    private val upNextEnd: Float
        get() = if (hole.centerX() > width * (1f - CORNER)) min(width - 20f, hole.left - 4f) else width - 20f

    /** Where the strip beside the camera has its middle. */
    private val headY: Float get() = if (hole.isEmpty) TOP / 2f else hole.centerY()

    fun draw(c: Canvas, now: Long) {
        if (message) drawMessage(c) else drawMusic(c, now)
    }

    private fun drawMusic(c: Canvas, now: Long) {
        val song = songs.song
        val color = songs.color(now)
        val style = renderer.spectrumStyle
        val shown = line.value.coerceIn(0f, 1f)
        val ringed = ring.value.coerceIn(0f, 1f)
        val rings = IslandSpectrum.isRing(style)
        palette.set(renderer.spectrumColor, renderer.accent, color, songs.second(now))

        drawHead(c, IslandGlyphs.NOTE, MUSIC_RED, words.music, null)
        if (upNext) drawUpNext(c, color)

        val cx = 48f + 10f * round
        val cy = top + 28f + 7f * round
        val size = 56f - 10f * round
        if (rings) {
            spectrum.ring(c, style, beat.bands, palette, cx, cy, 38f, size / 2f + 2.5f, now,
                shown * ringed)
        }
        val swap = songs.swap(now)
        val corner = 14f + 9f * round
        if (swap < 1f) renderer.drawRound(c, songs.last.cover, cx, cy, size, corner, 1f)
        renderer.drawRound(c, song.cover, cx, cy, size, corner, swap)
        val x = 88f + 26f * round
        write(c, title, song.title, x, cy - 11f, IslandRenderer.TITLE, width - 72f - x, alpha = swap)
        write(c, below, song.artist, x, cy + 11.5f, MUTED, width - 72f - x, alpha = swap)
        glyph(c, IslandGlyphs.HEADPHONES, width - 42f, cy, IslandRenderer.blend(color, Color.WHITE, 0.35f))

        val y = seek + 10f
        val at = if (held >= 0f) (held * song.length).toLong() else songs.position(now)
        thumb = 20f + (width - 40f) * at / song.length
        if (!rings) {
            spectrum.line(c, style, beat.bands, palette, 20f, y - 36f, width - 40f, 31f, now,
                alpha = shown * (1f - ringed), lit = thumb - 20f)
        }
        box(c, track, 20f, y - 3f, width - 20f, y + 3f, 3f)
        box(c, color, 20f, y - 3f, max(26f, thumb), y + 3f, 3f)
        fill.color = Color.WHITE
        c.drawCircle(thumb, y, if (held >= 0f) 9f else 7f, fill)
        tell(at, song.length)
        write(c, times, elapsed, 20f, seek + 30f, MUTED, role = IslandTextRole.TIMER)
        write(c, times, remaining, width - 20f, seek + 30f, MUTED, end = true, role = IslandTextRole.TIMER)

        val middle = controls + 28f
        key(c, PREVIOUS, 48f, middle) { glyph(c, IslandGlyphs.PREVIOUS, 48f, middle, TEXT) }
        key(c, NEXT, width - 48f, middle) { glyph(c, IslandGlyphs.NEXT, width - 48f, middle, TEXT) }
        key(c, PLAY, width / 2f, middle) {
            box(c, color, width / 2f - 36f, controls, width / 2f + 36f, controls + 56f, 28f)
            glyph(c, if (beat.playing) IslandGlyphs.PAUSE else IslandGlyphs.PLAY, width / 2f, middle,
                ink(color))
        }
        if (queue.value > 0.01f) drawQueue(c)
    }

    private fun drawQueue(c: Canvas) {
        val q = queue.value
        val alpha = (1.6f * q - 0.6f).coerceIn(0f, 1f)
        box(c, IslandRenderer.withAlpha(Color.WHITE, 0.1f * alpha), 20f, queueTop, width - 20f,
            queueTop + 1f, 0f)
        for (i in 0 until rows) {
            val song = songs.next(i + 1)
            val y = queueTop + 33f + ROW * i + 10f * (1f - q)
            key(c, SONG + i, width / 2f, y) {
                renderer.drawRound(c, song.cover, 38f, y, 36f, 9f, alpha)
                val length = clock(song.length / SECOND)
                write(c, aside, length, width - 20f, y, MUTED, alpha = alpha, end = true,
                    role = IslandTextRole.TIMER)
                val room = width - 100f - aside.measureText(length)
                write(c, row, song.title, 68f, y - 8.5f, TEXT, room, alpha)
                write(c, aside, song.artist, 68f, y + 10f, MUTED, room, alpha)
            }
        }
    }

    private fun drawMessage(c: Canvas) {
        drawHead(c, IslandGlyphs.MESSAGE, IslandRenderer.BADGE_BLUE, words.messages, words.now)
        renderer.drawRound(c, photo, 42f, top + 22f, 44f, 22f, 1f)
        write(c, title, SENDER, 76f, top + 11.6f, IslandRenderer.TITLE)
        write(c, below, words.unread, 76f, top + 33.6f, MUTED)
        val beside = 1f - head.value.coerceIn(0f, 1f)
        if (beside > 0.01f) {
            val said = write(c, aside, "${words.messages} · ${words.now}", width - 20f, top + 22f, SOFT,
                width / 2f - 20f, beside, end = true)
            tile(c, IslandGlyphs.MESSAGE, IslandRenderer.BADGE_BLUE, width - 35f - said, top + 22f, beside)
        }
        var y = top + 56f
        for (i in CHAT.indices) {
            val w = min(chat.measureText(CHAT[i]) + 28f, width - 40f)
            bubble.rewind()
            bubble.addRoundRect(20f, y, 20f + w, y + 38f, BUBBLE, Path.Direction.CW)
            fill.color = button
            c.drawPath(bubble, fill)
            write(c, chat, CHAT[i], 34f, y + 19f, if (i == CHAT.lastIndex) TEXT else SOFT, w - 28f,
                role = IslandTextRole.SECONDARY)
            y += 50f
        }
        var x = 20f
        edge.color = 0x33FFFFFF
        for (reply in REPLIES) {
            val w = chip.measureText(reply) + 28f
            if (x + w > width - 20f) break
            c.drawRoundRect(x + 0.6f, y + 0.6f, x + w - 0.6f, y + 35.4f, 17.4f, 17.4f, edge)
            write(c, chip, reply, x + 14f, y + 18f, TEXT)
            x += w + 8f
        }
        y += 48f
        box(c, button, 20f, y, width - 74f, y + 44f, 22f)
        write(c, chat, words.reply, 38f, y + 22f, MUTED, width - 130f)
        fill.color = IslandRenderer.BADGE_BLUE
        c.drawCircle(width - 42f, y + 22f, 22f, fill)
        glyph(c, IslandGlyphs.SEND, width - 42f, y + 22f, Color.WHITE)
    }

    /** The app beside the camera, clear of it wherever it is, and [time] at the other end. */
    private fun drawHead(c: Canvas, glyph: Int, color: Int, name: String, time: String?) {
        val alpha = head.value.coerceIn(0f, 1f)
        if (alpha <= 0.01f) return
        val x = hole.centerX()
        val corner = x < width * CORNER || x > width * (1f - CORNER)
        val start = if (x < width * CORNER) max(22f, hole.right + 6f) else 22f
        val end = if (x > width * (1f - CORNER)) min(width - 22f, hole.left - 6f) else width - 22f
        val y = headY + 6f * (1f - head.value)
        val taken = when {
            time != null -> write(c, aside, time, end, y, SOFT, alpha = alpha, end = true)
            upNext -> upNextWidth
            else -> 0f
        }
        tile(c, glyph, color, start + 9f, y, alpha)
        write(c, small, name, start + 25f, y, SOFT,
            min(if (corner) end else hole.left - 6f, end - taken - 14f) - start - 25f, alpha)
    }

    private fun drawUpNext(c: Canvas, color: Int) {
        val open = queue.value.coerceIn(0f, 1f)
        val y = headY
        val left = upNextEnd - upNextWidth
        key(c, UP_NEXT, upNextEnd - upNextWidth / 2f, y) {
            box(c, IslandRenderer.blend(if (glassy) 0x1AFFFFFF else 0x14FFFFFF,
                IslandRenderer.withAlpha(color, 0.2f), open), left, y - 14f, upNextEnd, y + 14f, 14f)
            val ink = IslandRenderer.blend(TEXT, IslandRenderer.blend(color, Color.WHITE, 0.45f), open)
            write(c, small, words.upNext, left + 11f, y, ink)
            c.save()
            c.rotate(180f * queue.value, upNextEnd - 13f, y)
            pen.color = ink
            IslandGlyphs.draw(c, IslandGlyphs.CHEVRON, upNextEnd - 13f, y, 15f, pen, 2.6f)
            c.restore()
        }
    }

    /** Draws [what], a little smaller while it's [pressed]. */
    private inline fun key(c: Canvas, id: Int, cx: Float, cy: Float, what: () -> Unit) {
        c.save()
        if (pressed == id) c.scale(0.92f, 0.92f, cx, cy)
        what()
        c.restore()
    }

    /** An app's icon, [glyph] on [color]. */
    private fun tile(c: Canvas, glyph: Int, color: Int, cx: Float, cy: Float, alpha: Float) {
        box(c, IslandRenderer.withAlpha(color, alpha), cx - 9f, cy - 9f, cx + 9f, cy + 9f, 5.4f)
        pen.color = IslandRenderer.withAlpha(Color.WHITE, alpha)
        IslandGlyphs.draw(c, glyph, cx, cy, 12.5f, pen)
    }

    private fun glyph(c: Canvas, id: Int, cx: Float, cy: Float, color: Int) {
        pen.color = color
        IslandGlyphs.draw(c, id, cx, cy, 20f, pen)
    }

    private fun box(c: Canvas, color: Int, left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
        fill.color = color
        c.drawRoundRect(left, top, right, bottom, radius, radius, fill)
    }

    /** Writes [text] from [x], or up to it with [end], around [cy] and cut to [room]. Returns its width. */
    private fun write(
        c: Canvas, type: TextPaint, text: CharSequence, x: Float, cy: Float, color: Int,
        room: Float = Float.MAX_VALUE, alpha: Float = 1f, end: Boolean = false,
        role: IslandTextRole = if (color == MUTED || color == SOFT) IslandTextRole.SECONDARY
            else IslandTextRole.PRIMARY,
    ): Float {
        var t = text
        var w = type.measureText(t, 0, t.length)
        if (w > room) {
            t = TextUtils.ellipsize(t, type, max(0f, room), TextUtils.TruncateAt.END)
            w = type.measureText(t, 0, t.length)
        }
        type.color = IslandRenderer.withAlpha(renderer.textColors.resolve(role, color), alpha)
        c.drawText(t, 0, t.length, if (end) x - w else x, cy - (type.ascent() + type.descent()) / 2f, type)
        return w
    }

    private fun tell(at: Long, of: Long) {
        if (at / SECOND == second && of == length) return
        second = at / SECOND
        length = of
        elapsed = clock(second)
        remaining = "-" + clock((of - at) / SECOND)
    }

    private fun clock(seconds: Long): String = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

    /** Dark on a light fill, as the real play button has it. */
    private fun ink(color: Int): Int =
        if (Color.luminance(color) > 0.18f) IslandRenderer.blend(color, Color.BLACK, 0.82f) else Color.WHITE

    companion object {
        const val NONE = -1
        const val SEEK = 0
        const val PLAY = 1
        const val PREVIOUS = 2
        const val NEXT = 3
        const val UP_NEXT = 4
        /** The first of the songs to come. */
        const val SONG = 5

        /** Where the content starts with no camera to clear, and how tall a message is from there. */
        private const val TOP = 40f
        private const val MESSAGE = 268f
        private const val ROW = 48f
        private const val SECOND = 1000L
        /** A camera this far into either side is in the corner. */
        private const val CORNER = 0.3f
        /** The card doesn't grow with the font. */
        private const val MAX_FONT_SCALE = 1.3f

        private const val TEXT = IslandRenderer.BAR_TINT
        private const val MUTED = 0xFFA8969A.toInt()
        private const val SOFT = 0xFFBFAAAE.toInt()
        private const val MUSIC_RED = 0xFFE0264F.toInt()

        private const val SENDER = "Alex"
        private val CHAT = arrayOf("I got us the corner table, 7 sharp", "On my way")
        private val REPLIES = arrayOf("Great", "See you there", "Running late")
        private val BUBBLE = floatArrayOf(18f, 18f, 18f, 18f, 18f, 18f, 6f, 6f)
    }
}
