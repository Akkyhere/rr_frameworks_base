/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth.render

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.max
import kotlin.math.roundToInt

class DepthStageDrawer {

    private var wallpaper: Bitmap? = null
    private var subject: Bitmap? = null
    private val subjectBounds = Rect()
    private var frameWidth = 0
    private var frameHeight = 0
    private var clock: DepthClockView? = null
    private var faceBitmap: Bitmap? = null
    private var faceLeft = 0f
    private var faceTop = 0f
    private var faceFrameWidth = 0f
    private var framing = DepthClockFace.FRAMING_BEHIND
    private var fade = DEFAULT_FADE
    private var opacity = DEFAULT_OPACITY
    private var offsetX = 0f
    private var offsetY = 0f
    private var clockSize = DepthClockAdjust.DEFAULT_SIZE
    private var clockX = 0
    private var clockY = 0
    private val clockMatrix = Matrix()

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val subjectPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val wallpaperSrc = Rect()
    private val stageRect = RectF()
    private val subjectRect = RectF()
    private var shaderWidth = -1
    private var shaderHeight = -1
    private var shaderDirty = true

    fun setWallpaper(bitmap: Bitmap?) {
        wallpaper = bitmap
    }

    fun setSubject(bitmap: Bitmap?) {
        if (bitmap == null) {
            setSubject(null, Rect(), 0, 0)
        } else {
            setSubject(bitmap, Rect(0, 0, bitmap.width, bitmap.height), bitmap.width, bitmap.height)
        }
    }

    fun setSubject(bitmap: Bitmap?, bounds: Rect, frameWidth: Int, frameHeight: Int) {
        subject = bitmap
        subjectBounds.set(bounds)
        this.frameWidth = frameWidth
        this.frameHeight = frameHeight
        shaderDirty = true
    }

    fun setClock(view: DepthClockView?) {
        clock = view
    }

    /**
     * A face as System UI's preview provider draws it, cropped: [bitmap] sits at [left], [top]
     * of a frame [frameWidth] wide. It stands for the clock when no [DepthClockView] is set.
     */
    fun setClockFace(bitmap: Bitmap?, left: Float, top: Float, frameWidth: Float) {
        faceBitmap = bitmap
        faceLeft = left
        faceTop = top
        faceFrameWidth = frameWidth
    }

    /** The user's size and place for the clock; see [DepthClockAdjust]. */
    fun setClockAdjust(size: Int, x: Int, y: Int) {
        clockSize = size
        clockX = x
        clockY = y
    }

    fun setFraming(framing: Int) {
        this.framing = framing.coerceIn(DepthClockFace.FRAMING_BEHIND, DepthClockFace.FRAMING_IN_FRONT)
    }

    fun setFade(fade: Int) {
        val value = fade.coerceIn(0, 100)
        if (value == this.fade) return
        this.fade = value
        shaderDirty = true
    }

    fun setOpacity(opacity: Int) {
        this.opacity = opacity.coerceIn(0, 100)
    }

    fun setClockOffset(dx: Float, dy: Float) {
        offsetX = dx
        offsetY = dy
    }

    fun draw(canvas: Canvas, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        drawWallpaper(canvas, width, height)
        when (framing) {
            DepthClockFace.FRAMING_IN_FRONT -> {
                drawSubject(canvas, width, height)
                drawClock(canvas, width, height, DepthClockFace.PART_ALL, true)
            }
            DepthClockFace.FRAMING_STACKED,
            DepthClockFace.FRAMING_FRAMED -> {
                drawClock(
                    canvas,
                    width,
                    height,
                    DepthClockFace.PART_TIME or DepthClockFace.PART_FRAME,
                    true,
                )
                drawSubject(canvas, width, height)
                drawClock(canvas, width, height, DepthClockFace.PART_DATE, false)
            }
            else -> {
                drawClock(canvas, width, height, DepthClockFace.PART_ALL, true)
                drawSubject(canvas, width, height)
            }
        }
    }

    private fun drawWallpaper(canvas: Canvas, width: Int, height: Int) {
        val bitmap = wallpaper ?: return
        if (bitmap.isRecycled || bitmap.width == 0 || bitmap.height == 0) return
        val scale = max(width / bitmap.width.toFloat(), height / bitmap.height.toFloat())
        val srcWidth = width / scale
        val srcHeight = height / scale
        val left = (bitmap.width - srcWidth) / 2f
        val top = (bitmap.height - srcHeight) / 2f
        wallpaperSrc.set(
            left.roundToInt(),
            top.roundToInt(),
            (left + srcWidth).roundToInt(),
            (top + srcHeight).roundToInt(),
        )
        stageRect.set(0f, 0f, width.toFloat(), height.toFloat())
        bitmapPaint.alpha = 255
        canvas.drawBitmap(bitmap, wallpaperSrc, stageRect, bitmapPaint)
    }

    private fun drawSubject(canvas: Canvas, width: Int, height: Int) {
        val bitmap = subject ?: return
        if (bitmap.isRecycled || frameWidth <= 0 || frameHeight <= 0 || opacity == 0) return
        if (shaderDirty || width != shaderWidth || height != shaderHeight) {
            buildShader(bitmap, width, height)
            shaderDirty = false
            shaderWidth = width
            shaderHeight = height
        }
        if (subjectPaint.shader == null) return
        subjectPaint.alpha = (opacity * 2.55f).roundToInt()
        canvas.drawRect(subjectRect, subjectPaint)
    }

    private fun buildShader(bitmap: Bitmap, width: Int, height: Int) {
        if (bitmap.width == 0 || bitmap.height == 0 || subjectBounds.isEmpty) {
            subjectPaint.shader = null
            return
        }
        val sx = width / frameWidth.toFloat()
        val sy = height / frameHeight.toFloat()
        subjectRect.set(
            subjectBounds.left * sx,
            subjectBounds.top * sy,
            subjectBounds.right * sx,
            subjectBounds.bottom * sy,
        )
        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(
            Matrix().apply {
                setScale(subjectRect.width() / bitmap.width, subjectRect.height() / bitmap.height)
                postTranslate(subjectRect.left, subjectRect.top)
            }
        )
        val fadeHeight = fadeHeightPx(fade, height)
        val inset = fadeInsetPx(fade, height)
        if (fadeHeight <= 0 && inset <= 0) {
            subjectPaint.shader = shader
            return
        }
        val clipLine = height - inset.toFloat()
        val fadeStart = clipLine - max(1, fadeHeight)
        val mask =
            LinearGradient(
                0f,
                fadeStart,
                0f,
                clipLine,
                Color.WHITE,
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        subjectPaint.shader = ComposeShader(shader, mask, PorterDuff.Mode.DST_IN)
    }

    private fun drawClock(canvas: Canvas, width: Int, height: Int, parts: Int, withBitmap: Boolean) {
        val view = clock
        val bitmap = faceBitmap
        if (view == null &&
                (bitmap == null || !withBitmap || bitmap.isRecycled || faceFrameWidth <= 0f)) {
            return
        }
        val save = canvas.save()
        canvas.translate(offsetX, offsetY)
        if (!DepthClockAdjust.isIdentity(clockSize, clockX, clockY)) {
            canvas.concat(
                DepthClockAdjust.matrix(clockSize, clockX, clockY, width.toFloat(), clockMatrix)
            )
        }
        if (view != null) {
            val face = view.face
            val savedParts = face.parts
            val savedFraming = face.framing
            face.parts = savedParts and parts
            face.framing = framing
            face.draw(canvas, width.toFloat(), height.toFloat())
            face.parts = savedParts
            face.framing = savedFraming
        } else if (bitmap != null) {
            val scale = width / faceFrameWidth
            canvas.scale(scale, scale)
            bitmapPaint.alpha = 255
            canvas.drawBitmap(bitmap, faceLeft, faceTop, bitmapPaint)
        }
        canvas.restoreToCount(save)
    }

    companion object {
        const val DEFAULT_FADE = 30
        const val DEFAULT_OPACITY = 100

        private const val FADE_SPAN = 4.6f / 844f
        private const val FADE_INSET = 54f / 844f

        @JvmStatic
        fun fadeHeightPx(fade: Int, height: Int): Int =
            (height * fade.coerceIn(0, 100) * FADE_SPAN).roundToInt()

        @JvmStatic
        fun fadeInsetPx(fade: Int, height: Int): Int =
            if (fade > 0) (height * FADE_INSET).roundToInt() else 0
    }
}
