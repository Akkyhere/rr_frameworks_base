/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth.render

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

class DepthSweepDrawable(
    private val mask: Bitmap,
    maskRect: Rect,
    frameWidth: Int,
    frameHeight: Int,
) : Drawable() {

    private val maskRect = Rect(maskRect)
    private val frameWidth = max(1, frameWidth)
    private val frameHeight = max(1, frameHeight)
    private val drawRect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var base: Shader? = null
    private var fadeHeightPx = 0
    private var bottomInsetPx = 0
    private var progress = -1f
    private var dirty = true

    fun setColor(color: Int) {
        paint.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        invalidateSelf()
    }

    fun setFade(heightPx: Int, insetPx: Int) {
        if (heightPx == fadeHeightPx && insetPx == bottomInsetPx) return
        fadeHeightPx = max(0, heightPx)
        bottomInsetPx = max(0, insetPx)
        dirty = true
        invalidateSelf()
    }

    fun setProgress(value: Float) {
        if (value == progress) return
        progress = value
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        dirty = true
    }

    override fun draw(canvas: Canvas) {
        val p = progress
        if (p < 0f || mask.isRecycled) return
        if (dirty) {
            base = buildBase()
            dirty = false
        }
        val shader = base ?: return
        val band = drawRect.height() * BAND
        val centre = drawRect.top + drawRect.height() * p
        val light =
            LinearGradient(
                0f,
                centre - band,
                0f,
                centre + band,
                intArrayOf(Color.TRANSPARENT, Color.WHITE, Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        paint.shader = ComposeShader(shader, light, PorterDuff.Mode.DST_IN)
        paint.alpha = (sin(PI * p).toFloat() * PEAK * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawRect(drawRect, paint)
    }

    private fun buildBase(): Shader? {
        val bounds = bounds
        if (bounds.isEmpty || mask.width == 0 || mask.height == 0) return null
        val sx = bounds.width() / frameWidth.toFloat()
        val sy = bounds.height() / frameHeight.toFloat()
        drawRect.set(
            bounds.left + maskRect.left * sx,
            bounds.top + maskRect.top * sy,
            bounds.left + maskRect.right * sx,
            bounds.top + maskRect.bottom * sy,
        )
        val shader = BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(
            Matrix().apply {
                setScale(drawRect.width() / mask.width, drawRect.height() / mask.height)
                postTranslate(drawRect.left, drawRect.top)
            }
        )
        if (fadeHeightPx <= 0 && bottomInsetPx <= 0) return shader
        val clipLine = bounds.bottom - bottomInsetPx.toFloat()
        val fadeStart = clipLine - max(1, fadeHeightPx)
        val fade =
            LinearGradient(
                0f,
                fadeStart,
                0f,
                clipLine,
                Color.WHITE,
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        return ComposeShader(shader, fade, PorterDuff.Mode.DST_IN)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val BAND = 0.12f
        const val PEAK = 0.95f
    }
}
