/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * A card on Remixer's stage that moves as the real one does: it grows out of the pill, follows a
 * finger and leaves on the same springs and exits. [refill] runs before it shows; [changed] when
 * it opens, closes, goes or is about to come back.
 */
internal class SampleCard(
    private val view: View,
    private val scene: IslandScene,
    private val songs: SampleSongs,
    private val beat: SampleBeat,
    val content: SampleContent,
    private val refill: () -> Unit,
    private val changed: () -> Unit,
) {
    private val renderer = scene.renderer
    private val density = view.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop

    /** One of [IslandDismiss]'s styles. */
    var style = IslandDismiss.THROW

    private var open = false
    private var leaving = false
    private var leaveAt = 0L
    private var goneAt = 0L
    /** When the pill or the card comes back, or 0, and whether the card does. */
    private var backAt = 0L
    private var again = false
    /** Sent off, with nothing in its place yet. */
    var away = false
        private set

    /** It's out, or only gone to show how it moves. */
    val wanted: Boolean get() = open || again
    /** It hides the pill it grew out of. */
    val covers: Boolean get() = leaving || away || reveal.value > COVER_AT
    /** There's something of it to see. Back at the pill it fades over it. */
    val drawn: Boolean get() = leaving || !away && reveal.value > GONE_AT

    private val reveal = IslandSpring(300f, 0.86f, 0.002f)
    private val slide = IslandSpring(540f, 0.88f, 0.5f)
    private val leave = IslandDismiss(density)
    private val tint = IslandTint()
    private var fresh = true

    private val box = RectF()
    private val shape = RectF()
    private val before = RectF()
    private val well = RectF()
    private var hasHole = true
    private val lens = RectF()
    private var corner = 0f
    private var fitX = 1f
    private var fitY = 1f
    private val outline = Path()
    private val matrix = Matrix()
    private val turned = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)

    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var axis = NONE
    private var onCard = false
    private var armed = false

    private fun dp(v: Float) = v * density

    /** Glass only blurs an upright box, so on it the inside turns instead; the camera takes any card so. */
    private val upright: Boolean
        get() = renderer.surface == IslandRenderer.SURFACE_GLASS || leave.style == IslandDismiss.CAMERA
    private val tilt: Float
        get() = if (renderer.surface == IslandRenderer.SURFACE_GLASS) 1.8f else 2.5f

    /** Puts the open card at ([left], [top]), [width] wide, around the camera if there's a [hole]. */
    fun place(left: Float, top: Float, width: Float, hole: Boolean) {
        box.set(left, top, left + width, top)
        hasHole = hole
        scene.well(well)
        if (hole) {
            content.hole.set((well.left - left) / density, (well.top - top) / density,
                (well.right - left) / density, (well.bottom - top) / density)
        } else {
            content.hole.setEmpty()
        }
        content.lay(width / density)
    }

    /** How far down the stage the card reaches once nothing moves. */
    val bottom: Float get() = box.top + dp(content.fullHeight)

    /** Opens it, or if it was just sent off, once the pill is back. */
    fun open(now: Long) {
        if (open) return
        if (!covers) refill()
        again = away
        if (!away) {
            open = true
            backAt = 0L
            reveal.animateTo(1f, now, scene.feel)
        }
        changed()
    }

    fun close(now: Long) {
        if (!wanted) return
        again = false
        if (leaving) return
        if (!away) backAt = 0L
        if (open) fold(now)
        changed()
    }

    private fun fold(now: Long) {
        open = false
        letGo()
        slide.snap(0f)
        leave.rest()
        reveal.animateTo(0f, now, scene.feel)
    }

    /** Folds an open card and opens it again, for its springs. */
    fun replay(now: Long) {
        if (!wanted || leaving || away) return
        if (open) fold(now)
        again = true
        backAt = now + REPLAY_MS
        view.postInvalidateOnAnimation()
    }

    /** Sends an open card off towards [dir], its [style]'s way; with [back] it opens again after. */
    fun send(dir: Float, velocity: Float, back: Boolean, now: Long) {
        if (!open || leaving) return
        letGo()
        leaving = true
        leaveAt = now
        again = back
        val w = box.width()
        leave.drag(style, leave.dx, w, tilt, thrown = style == IslandDismiss.THROW)
        if (style == IslandDismiss.THROW) {
            slide.snap(leave.dx)
            slide.animateTo(dir * (w + dp(36f)), now)
            slide.kick(velocity, now)
        } else {
            slide.snap(leave.dx)
            leave.send(style, dir, if (upright) 96f else 34f)
        }
        view.postInvalidateOnAnimation()
    }

    /** The stage is out of sight: it waits there open or closed, not halfway. */
    fun rest() {
        letGo()
        if (leaving) open = false
        leaving = false
        away = false
        again = false
        backAt = 0L
        slide.snap(0f)
        leave.rest()
        reveal.snap(if (open) 1f else 0f)
    }

    fun step(now: Long) {
        if (backAt != 0L && now >= backAt) comeBack(now)
        reveal.update(now)
        content.step(now)
        if (leaving) {
            if (left(now)) goAway(now)
        } else if (slide.running) {
            slide.update(now)
            leave.drag(style, slide.value, box.width(), tilt)
            if (!slide.running) leave.rest()
        }
    }

    private fun comeBack(now: Long) {
        backAt = 0L
        if (away) {
            away = false
            if (again) backAt = now + REOPEN_MS
            changed()
        } else {
            open(now)
        }
    }

    /** Moves the exit on; true once there's nothing left of the card. */
    private fun left(now: Long): Boolean {
        if (leave.style != IslandDismiss.THROW) {
            leave.step((now - leaveAt).toFloat())
            return now - leaveAt >= leave.duration
        }
        slide.update(now)
        leave.drag(IslandDismiss.THROW, slide.value, box.width(), tilt, thrown = true)
        return !slide.running || leave.alpha < 0.09f
    }

    private fun goAway(now: Long) {
        leaving = false
        open = false
        away = true
        goneAt = now
        backAt = now + if (again) AGAIN_MS else BACK_MS
        reveal.snap(0f)
        slide.snap(0f)
        changed()
    }

    /** How much of the status bar shows beside it. */
    fun barAlpha(now: Long): Float = when {
        leaving -> 0f
        away -> ((now - goneAt) / BAR_MS).coerceAtMost(1f)
        else -> 1f - (2.5f * reveal.value).coerceIn(0f, 1f)
    }

    /** How long until the next frame: 0 for at once, -1 for when something happens. */
    fun wait(now: Long): Long {
        if (leaving || reveal.running || slide.running || tint.moving || now - goneAt < BAR_MS) return 0L
        if (closing(now)) return 0L
        val own = if (covers && !away) content.wait(now) else -1L
        val back = if (backAt == 0L) -1L else max(1L, backAt - now)
        return if (own < 0L || back in 0L until own) back else own
    }

    /** The camera closes behind a card it took. */
    private fun closing(now: Long) = hasHole && leave.style == IslandDismiss.CAMERA &&
        goneAt != 0L && now - goneAt < IslandDismiss.GULP_MS

    fun draw(c: Canvas, face: IslandFace?, now: Long) {
        if (closing(now)) {
            IslandDismiss.gulp(c, well, (now - goneAt) / IslandDismiss.GULP_MS,
                face?.color ?: renderer.accent, density, line)
        }
        if (!drawn) {
            fresh = true
            return
        }
        content.tinted = renderer.tintOf(face) != 0
        tint.show(renderer.tintOf(face), now, atOnce = fresh)
        tint.update(now)
        fresh = false
        content.lay(box.width() / density)
        box.bottom = box.top + dp(content.height)
        val p = reveal.value
        grow(p)
        drawCue(c)

        val alpha = (if (upright) leave.alpha else leave.solidAlpha()) *
            if (leaving) 1f else (p / COVER_AT).coerceIn(0f, 1f)
        val burns = leave.gone > 0f && c.isHardwareAccelerated
        val count = c.save()
        c.translate(leave.dx, leave.dy)
        if (!upright) turn(c)
        outline.rewind()
        outline.addRoundRect(shape, corner, corner, Path.Direction.CW)
        c.clipPath(outline)
        if (alpha < 1f || burns && !upright) c.saveLayerAlpha(shape, (255 * alpha).roundToInt())
        renderer.drawBody(c, shape, corner, renderer.rimColor(face), 0, 1f, tint.color)
        if (hasHole && renderer.surface != IslandRenderer.SURFACE_AMOLED) drawWell(c)
        drawInside(c, p, burns && upright, now)
        if (burns && !upright) leave.burn(c, shape)
        if (upright && leave.flip != 0f) {
            fill.color = IslandRenderer.withAlpha(Color.BLACK,
                0.5f * sin(abs(leave.flip) * PI.toFloat() / 180f))
            c.drawRect(shape, fill)
        }
        c.restoreToCount(count)
    }

    /** The outline between the pill at 0 and the card at 1, squeezed by an exit. */
    private fun grow(p: Float) {
        val from = scene.pill
        shape.set(lerp(from.left, box.left, p), lerp(from.top, box.top, p),
            lerp(from.right, box.right, p), lerp(from.bottom, box.bottom, p))
        corner = lerp(from.height() / 2f, dp(CORNER), min(p, 1f))
        fitX = 1f
        fitY = 1f
        before.set(shape)
        if (leave.resting) return
        if (!upright) {
            corner = leave.corner(shape, corner)
            return
        }
        lens.set(well)
        lens.offset(-leave.dx, -leave.dy)
        corner = leave.outline(shape, corner, lens)
        fitX = shape.width() / max(1f, before.width())
        fitY = shape.height() / max(1f, before.height())
        if (leave.style == IslandDismiss.CAMERA) {
            fitX = max(0.12f, fitX)
            fitY = fitX
        }
    }

    private fun turn(c: Canvas) {
        val x = box.centerX()
        val y = box.top +
            if (leave.style == IslandDismiss.THROW) 0f else box.height() * IslandDismiss.PIVOT_Y
        if (leave.flip != 0f) {
            // What a view's rotationY does, seen from EYE_DP away.
            val a = leave.flip * PI.toFloat() / 180f
            turned[Matrix.MSCALE_X] = cos(a)
            turned[Matrix.MPERSP_0] = sin(a) / dp(IslandDismiss.EYE_DP)
            matrix.setValues(turned)
            matrix.preTranslate(-x, -y)
            matrix.postTranslate(x, y)
            c.concat(matrix)
        }
        c.rotate(leave.turn, x, y)
        c.scale(leave.scaleX, leave.scaleY, x, y)
    }

    /** The ring around the camera, which stays with it while the outline is upright. */
    private fun drawWell(c: Canvas) {
        val dx = if (upright) leave.dx else 0f
        val dy = if (upright) leave.dy else 0f
        val r = well.height() / 2f
        fill.color = Color.BLACK
        c.drawRoundRect(well.left - dx, well.top - dy, well.right - dx, well.bottom - dy, r, r, fill)
    }

    private fun drawInside(c: Canvas, p: Float, burns: Boolean, now: Long) {
        val show = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f) * leave.inner
        if (show <= 0f) return
        val layer = if (show < 1f || burns) c.saveLayerAlpha(shape, (255 * show).roundToInt()) else c.save()
        val grown = 0.92f + 0.08f * min(p, 1f)
        val turns = upright && !leave.resting
        val spins = turns && leave.style == IslandDismiss.VORTEX
        val x = box.width() / 2f
        val y = if (spins) box.height() / 2f else 0f
        c.save()
        c.translate(box.left, box.top)
        if (turns) {
            c.translate(shape.centerX() - before.centerX(), shape.top - before.top - (1f - fitY) * y)
            c.rotate(leave.turn, x, y)
        }
        c.scale(grown * fitX, grown * fitY, x, y)
        c.scale(density, density)
        content.draw(c, now)
        c.restore()
        if (burns) leave.burn(c, shape)
        c.restoreToCount(layer)
    }

    /** The cross behind a card on its way out, red once letting go sends it. */
    private fun drawCue(c: Canvas) {
        val dx = slide.value
        if (abs(dx) <= 2f) return
        val k = (abs(dx) / (box.width() * COMMIT)).coerceAtMost(1f)
        val fade = when {
            !leaving -> 1f
            leave.style == IslandDismiss.THROW ->
                1f - ((abs(dx) / box.width() - COMMIT) / 0.55f).coerceIn(0f, 1f)
            else -> (1f - 2.5f * leave.progress).coerceAtLeast(0f)
        }
        val alpha = ((k - 0.08f) / 0.72f).coerceIn(0f, 1f) * fade
        if (alpha <= 0.01f) return
        val mix = ((k - 0.88f) / 0.12f).coerceIn(0f, 1f)
        val scale = 0.68f + 0.32f * k + if (k >= 1f) 0.06f else 0f
        val x = if (dx > 0f) box.left + dp(26f) else box.right - dp(26f)
        val y = box.centerY()
        fill.color = IslandRenderer.scaleAlpha(
            IslandRenderer.blend(CUE, IslandRenderer.DECLINE_RED, mix), alpha)
        c.drawCircle(x, y, dp(18f) * scale, fill)
        line.color = IslandRenderer.withAlpha(Color.WHITE, (0.8f + 0.2f * mix) * alpha)
        IslandGlyphs.draw(c, IslandGlyphs.CLOSE, x, y, dp(15f) * scale, line)
    }

    /** Whether the card, or the stage around it while it's open, takes [e]. */
    fun touch(e: MotionEvent, now: Long): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!open || leaving) return false
                letGo()
                downX = e.x
                downY = e.y
                onCard = box.contains(e.x, e.y)
                axis = NONE
                armed = false
                content.pressed = if (onCard) hit(e) else SampleContent.NONE
                if (content.pressed == SampleContent.SEEK) content.held = along(e)
                tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                view.parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val t = tracker ?: return false
                t.addMovement(e)
                if (content.held >= 0f) content.held = along(e) else follow(e, now)
            }
            MotionEvent.ACTION_UP -> {
                val t = tracker ?: return false
                t.addMovement(e)
                t.computeCurrentVelocity(1000)
                val v = t.xVelocity
                when {
                    content.held >= 0f -> songs.seek(content.held, now)
                    axis == SIDE -> release(v, now)
                    axis == NONE -> tap(content.pressed, now)
                }
                letGo()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (tracker == null) return false
                if (axis == SIDE) settleBack(0f, now)
                letGo()
            }
            else -> return tracker != null
        }
        view.postInvalidateOnAnimation()
        return true
    }

    private fun hit(e: MotionEvent) = content.hit((e.x - box.left) / density, (e.y - box.top) / density)

    private fun along(e: MotionEvent) = content.along((e.x - box.left) / density)

    private fun letGo() {
        tracker?.recycle()
        tracker = null
        content.pressed = SampleContent.NONE
        content.held = -1f
    }

    private fun follow(e: MotionEvent, now: Long) {
        val dx = e.x - downX
        val dy = e.y - downY
        if (axis == NONE && hypot(dx, dy) > slop) {
            axis = if (abs(dx) > 1.2f * abs(dy)) SIDE else UP
            content.pressed = SampleContent.NONE
        }
        if (!onCard) return
        if (axis == UP && dy < -dp(48f)) {
            close(now)
        } else if (axis == SIDE) {
            slide.snap(dx)
            leave.drag(style, dx, box.width(), tilt)
            val far = abs(dx) >= COMMIT * box.width()
            if (far && !armed) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            armed = far
        }
    }

    private fun release(v: Float, now: Long) {
        if (!onCard) return
        val dx = leave.dx
        if (armed || abs(v) > dp(650f) && sign(v) == sign(dx)) send(sign(dx), v, back = false, now)
        else settleBack(v, now)
    }

    private fun settleBack(v: Float, now: Long) {
        slide.snap(leave.dx)
        slide.animateTo(0f, now)
        slide.kick(v, now)
    }

    private fun tap(on: Int, now: Long) {
        if (!onCard) {
            close(now)
            return
        }
        when (on) {
            SampleContent.NONE, SampleContent.SEEK -> return
            SampleContent.PLAY -> songs.play(!beat.playing, now)
            SampleContent.PREVIOUS -> songs.skip(-1, now)
            SampleContent.NEXT -> songs.skip(1, now)
            SampleContent.UP_NEXT -> {
                content.queueOpen = !content.queueOpen
                content.settle(now, atOnce = false)
            }
            else -> songs.skip(on - SampleContent.SONG + 1, now)
        }
        view.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
        changed()
    }

    private companion object {
        const val CORNER = 34f
        const val COVER_AT = 0.08f
        const val GONE_AT = 0.01f
        /** Let go this far along, the card goes. */
        const val COMMIT = 0.32f
        const val CUE = 0x731C1518

        const val BACK_MS = 1150L
        const val AGAIN_MS = 620L
        const val REOPEN_MS = 330L
        const val REPLAY_MS = 520L
        const val BAR_MS = 160f

        const val NONE = 0
        const val SIDE = 1
        const val UP = 2

        fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}
