/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.backarrow

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

class BackArrowRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val radii = FloatArray(8)
    private val glassOnDark =
        LinearGradient(0f, -24f, 0f, 24f, 0x4DFFFFFF, 0x1AFFFFFF, Shader.TileMode.CLAMP)
    private val glassOnLight =
        LinearGradient(0f, -24f, 0f, 24f, 0x57281E22, 0x2E281E22, Shader.TileMode.CLAMP)
    private val glassRim =
        LinearGradient(
            0f,
            -24f,
            52f,
            24f,
            intArrayOf(0xE6FFFFFF.toInt(), 0x29FFFFFF, 0x6BFFFFFF),
            floatArrayOf(0f, .5f, 1f),
            Shader.TileMode.CLAMP,
        )

    fun draw(
        c: Canvas,
        style: BackArrowStyle,
        f: BackArrowFrame,
        p: BackArrowPalette,
        tip: Boolean,
    ) {
        if (f.alpha <= 0f) return
        paint.clearShadowLayer()
        val icon = f.badge
        if (f.twin && icon != null && style != BackArrowStyle.NONE) {
            badge(c, f, p, icon)
            return
        }
        when (style) {
            BackArrowStyle.STOCK -> stock(c, f, p, tip)
            BackArrowStyle.CLASSIC -> classic(c, f, p, tip)
            BackArrowStyle.RING -> ring(c, f, p, tip)
            BackArrowStyle.WAVE -> wave(c, f, p, tip)
            BackArrowStyle.GLASS -> glass(c, f, p, tip)
            BackArrowStyle.NEON -> neon(c, f, p, tip)
            BackArrowStyle.ARROW -> arrow(c, f, p, tip)
            BackArrowStyle.WEDGE -> wedge(c, f, p, tip)
            BackArrowStyle.DOTS -> dots(c, f, p, tip)
            BackArrowStyle.NONE -> {}
        }
    }

    private fun stock(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        body(c, f, f.width)
        bubble(f.width, f.height, f.edgeRadius, f.farRadius)
        fill(p.bubble, f.alpha)
        c.drawPath(path, paint)
        stroke(p.on, min(f.arrowAlpha, f.alpha), 4f, false)
        chevron(f.width / 2, f.arrowLength, f.arrowHeight, tip, if (f.twin) 8f else 0f)
        c.drawPath(path, paint)
    }

    private fun classic(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val grow = sat(f.width / 44f)
        val bend = sat(max(f.arm, grow * .45f))
        val alpha = min(1f, grow * 1.6f) * f.alpha
        c.translate(f.translation + f.width / 2 + 1f + 7f * f.out, 0f)
        c.scale(f.scale, f.scale)
        stroke(p.line, alpha, 2.6f)
        if (p.line == Color.WHITE) shadow(2.4f, Color.BLACK, .5f * alpha)
        chevron(0f, .6f + 8.4f * bend, 10f + 1.5f * f.arm, tip, if (f.twin) 6f else 0f)
        c.drawPath(path, paint)
    }

    private fun ring(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val grow = sat(f.width / 46f)
        val arm = f.arm
        val radius = 20f * f.scale + 12f * f.out
        val alpha = min(1f, grow * 1.5f) * f.alpha
        c.translate(f.translation + max(f.width, 40f) / 2, 0f)
        fill(if (p.dark) 0x99140E10.toInt() else 0xC7FFFFFF.toInt(), alpha * (1f - arm))
        c.drawCircle(0f, 0f, radius, paint)
        stroke(if (p.dark) 0x3DFFFFFF else 0x2E000000, alpha, 2.6f)
        c.drawCircle(0f, 0f, radius, paint)
        fill(p.accent, alpha * arm)
        c.drawCircle(0f, 0f, radius, paint)
        stroke(p.accent, alpha, 2.6f)
        rect.set(-radius, -radius, radius, radius)
        c.drawArc(rect, -90f, 360f * max(grow, arm), false, paint)
        stroke(p.mono, alpha * (1f - arm), 2.6f)
        chevron(0f, 6.4f, 7f, tip, if (f.twin) 5f else 0f)
        c.drawPath(path, paint)
        stroke(p.onAccent, alpha * arm, 2.6f)
        c.drawPath(path, paint)
    }

    private fun wave(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val keep = 1f - f.out * f.out
        val swell = 10f * (1f - exp(-f.pull / 90f))
        val depth = ((f.translation + f.width) * .74f + swell) * keep * f.scale
        val half = 64f + 18f * sat(f.pull / 200f)
        val alpha = if (f.out > 0f) keep else f.alpha
        path.rewind()
        path.moveTo(0f, -half)
        path.cubicTo(0f, -half * .45f, depth, -half * .42f, depth, 0f)
        path.cubicTo(depth, half * .42f, 0f, half * .45f, 0f, half)
        path.close()
        fill(p.bubble, alpha)
        c.drawPath(path, paint)
        stroke(p.on, alpha * min(f.arrowAlpha, sat((depth - 18f) / 14f)), 2.4f)
        chevron(depth * .48f, 5.2f, 6.2f, tip, if (f.twin) 5f else 0f)
        c.drawPath(path, paint)
    }

    private fun glass(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val w = f.width
        val h = f.height
        if (w < 1f) return
        body(c, f, w)
        bubble(w, h, f.edgeRadius, f.farRadius)
        fill(Color.BLACK, f.alpha)
        paint.shader = if (p.dark) glassOnDark else glassOnLight
        shadow(8f, Color.BLACK, .4f * f.alpha, 3f)
        c.drawPath(path, paint)
        paint.clearShadowLayer()
        if (p.tinted) {
            fill(p.accent, .34f * f.alpha)
            c.drawPath(path, paint)
        }
        c.save()
        c.clipPath(path)
        c.rotate(-17f, w * .4f, -h * .36f)
        fill(Color.WHITE, .2f * f.alpha)
        rect.set(w * .04f, -h * .51f, w * .76f, -h * .21f)
        c.drawOval(rect, paint)
        c.restore()
        stroke(Color.BLACK, f.alpha, 1.1f)
        paint.shader = glassRim
        c.drawPath(path, paint)
        stroke(if (p.dark) Color.WHITE else BackArrowPalette.INK, min(f.arrowAlpha, f.alpha), 2.6f)
        chevron(w / 2, f.arrowLength, f.arrowHeight, tip, if (f.twin) 6f else 0f)
        c.drawPath(path, paint)
    }

    private fun neon(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val grow = sat(f.width / 44f)
        val arm = f.arm
        val alpha = min(1f, grow * 1.6f) * f.alpha
        val halo = alpha * (.35f + .25f * arm)
        c.translate(f.translation + f.width / 2 + 1f, 0f)
        c.scale(f.scale, f.scale)
        chevron(0f, 1.5f + 7.5f * sat(max(arm, grow * .5f)), 10f, tip, if (f.twin) 7f else 0f)
        stroke(p.line, halo, 5f)
        shadow(6f + 11f * arm, p.line, halo)
        c.drawPath(path, paint)
        stroke(p.line, alpha, 3f)
        shadow(3f + 6f * arm, p.line, alpha)
        c.drawPath(path, paint)
        paint.clearShadowLayer()
        stroke(Color.WHITE, alpha * (.5f + .45f * arm), 1.2f)
        c.drawPath(path, paint)
        if (f.out > 0f && f.out < 1f) {
            val flash = (1f - f.out) * .8f
            val burst = 1f + 1.6f * f.out
            stroke(p.line, flash, 2f)
            shadow(9f, p.line, flash)
            c.scale(burst, burst)
            c.drawPath(path, paint)
        }
    }

    private fun arrow(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val reach = min(34f * (1f - exp(-f.pull / 70f)), max(0f, f.room - 20f - f.width))
        val w = f.width + reach
        val h = f.height * .84f
        body(c, f, w)
        bubble(w, h, min(f.edgeRadius, h / 2), h / 2)
        fill(p.bubble, f.alpha)
        c.drawPath(path, paint)
        if (w < 34f) return
        val head = if (tip) 15f else w - 15f
        val wing = if (tip) 6f else -6f
        path.rewind()
        path.moveTo(15f, 0f)
        path.lineTo(w - 15f, 0f)
        path.moveTo(head + wing, -6f)
        path.lineTo(head, 0f)
        path.lineTo(head + wing, 6f)
        if (f.twin) {
            path.moveTo(head + 2 * wing, -6f)
            path.lineTo(head + wing, 0f)
            path.lineTo(head + 2 * wing, 6f)
        }
        stroke(p.on, min(f.arrowAlpha, f.alpha), 2.6f)
        c.drawPath(path, paint)
    }

    private fun wedge(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val grow = sat(f.width / 44f)
        val length = (10f + 4f * f.arm) * grow
        val half = (8.5f + 2.5f * f.arm) * (.4f + .6f * grow)
        val front = if (tip) -length / 2 else length / 2
        val alpha = min(1f, grow * 1.5f) * f.alpha
        c.translate(f.translation + f.width / 2, 0f)
        c.scale(f.scale, f.scale)
        path.rewind()
        path.moveTo(front, 0f)
        path.lineTo(-front, -half)
        path.lineTo(-front, half)
        path.close()
        if (f.twin) {
            val lead = 2.4f * front
            path.moveTo(front + lead, 0f)
            path.lineTo(-front + lead, -half)
            path.lineTo(-front + lead, half)
            path.close()
        }
        stroke(p.line, alpha, 4f)
        paint.style = Paint.Style.FILL_AND_STROKE
        shadow(3.2f, Color.BLACK, .45f * alpha)
        c.drawPath(path, paint)
    }

    private fun dots(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val grow = sat(f.width / 46f)
        val length = max(0f, 14f * grow - 2f * f.arm - sat(f.pull / 360f))
        val half = 13.5f - 2f * grow + 2f * f.arm
        val centre = f.translation + f.width / 2 + 1f
        val front = if (tip) centre - length / 2 else centre + length / 2
        val step = if (tip) length / 3 else -length / 3
        val alpha = min(f.arrowAlpha, f.alpha)
        path.rewind()
        trail(front, step, half)
        if (f.twin) trail(front + if (tip) -6f else 6f, step, half)
        fill(p.line, alpha)
        if (p.line == Color.WHITE) shadow(1.6f, Color.BLACK, .5f * alpha)
        c.drawPath(path, paint)
    }

    private fun badge(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, icon: Path) {
        val radius = BADGE * f.scale
        c.translate(f.translation + max(f.width, 2 * BADGE) / 2, 0f)
        fill(p.accent, f.alpha)
        c.drawCircle(0f, 0f, radius, paint)
        val unit = radius * .95f / 24f
        c.scale(if (f.mirrored) -unit else unit, unit)
        c.translate(-12f, -12f)
        fill(p.onAccent, f.alpha)
        c.drawPath(icon, paint)
    }

    private fun trail(front: Float, step: Float, half: Float) {
        path.addCircle(front, 0f, 1.5f, Path.Direction.CW)
        for (i in 1..3) {
            path.addCircle(front + step * i, half * i / 3, 1.5f, Path.Direction.CW)
            path.addCircle(front + step * i, -half * i / 3, 1.5f, Path.Direction.CW)
        }
    }

    private fun body(c: Canvas, f: BackArrowFrame, width: Float) {
        c.translate(f.translation + width / 2, 0f)
        c.scale(f.scale, f.scale)
        c.translate(-width / 2, 0f)
    }

    private fun bubble(width: Float, height: Float, edge: Float, far: Float) {
        rect.set(0f, -height / 2, width, height / 2)
        radii[0] = edge
        radii[1] = edge
        radii[2] = far
        radii[3] = far
        radii[4] = far
        radii[5] = far
        radii[6] = edge
        radii[7] = edge
        path.rewind()
        path.addRoundRect(rect, radii, Path.Direction.CW)
    }

    private fun chevron(centre: Float, length: Float, half: Float, tip: Boolean, twin: Float) {
        val back = if (tip) centre + length / 2 else centre - length / 2
        val front = if (tip) centre - length / 2 else centre + length / 2
        path.rewind()
        path.moveTo(back, -half)
        path.lineTo(front, 0f)
        path.lineTo(back, half)
        if (twin > 0f) {
            val lead = if (tip) -twin else twin
            path.moveTo(back + lead, -half)
            path.lineTo(front + lead, 0f)
            path.lineTo(back + lead, half)
        }
    }

    private fun fill(color: Int, alpha: Float) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = tone(color, alpha)
    }

    private fun stroke(color: Int, alpha: Float, width: Float, round: Boolean = true) {
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.color = tone(color, alpha)
        paint.strokeWidth = width
        paint.strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.SQUARE
        paint.strokeJoin = if (round) Paint.Join.ROUND else Paint.Join.MITER
    }

    private fun shadow(radius: Float, color: Int, alpha: Float, dy: Float = 0f) {
        paint.setShadowLayer(radius, 0f, dy, tone(color, alpha))
    }

    private fun tone(color: Int, alpha: Float): Int {
        val a = (Color.alpha(color) * sat(alpha) + .5f).toInt()
        return (color and 0xFFFFFF) or (a shl 24)
    }

    private fun sat(value: Float): Float = value.coerceIn(0f, 1f)

    private companion object {
        const val BADGE = 20f
    }
}
