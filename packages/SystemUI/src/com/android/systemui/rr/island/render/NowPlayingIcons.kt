/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.provider.Settings
import android.util.PathParser
import kotlin.math.max

object NowPlayingIcons {
    const val PIXEL = 0
    const val CLASSIC = 1
    const val ART = 2
    const val SETTING = "rr_now_playing_icon"
    const val ISLAND_SETTING = "rr_now_playing_island"
    const val COLOR = 0xFFA78BFA.toInt()
    const val TEXT = 0xFFC4B5FD.toInt()

    private const val PIXEL_DATA = "M620,680Q595,680 577.5,662.5Q560,645 560,620L560,260Q560," +
        "235 577.5,217.5Q595,200 620,200Q645,200 662.5,217.5Q680,235 680,260L680,620Q680,645 662.5," +
        "662.5Q645,680 620,680ZM820,560Q795,560 777.5,542.5Q760,525 760,500L760,380Q760,355 777.5," +
        "337.5Q795,320 820,320Q845,320 862.5,337.5Q880,355 880,380L880,500Q880,525 862.5,542.5Q845," +
        "560 820,560ZM260,880Q168,880 104,816Q40,752 40,660Q40,568 104,504Q168,440 260,440Q287,440 " +
        "312,446.5Q337,453 360,464L360,140Q360,115 377.5,97.5Q395,80 420,80Q445,80 462.5,97.5Q480," +
        "115 480,140L480,660Q480,752 416,816Q352,880 260,880Z"
    private const val CLASSIC_DATA = "M12,3l0.01,10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55C7.79,13 " +
        "6,14.79 6,17c0,2.21 1.79,4 4.01,4S14,19.21 14,17V7h4V3H12zM10.01,19c-1.1,0 -2,-0.9 -2,-2c0," +
        "-1.1 0.9,-2 2,-2s2,0.9 2,2C12.01,18.1 11.11,19 10.01,19z"

    private val pixelPath: Path by lazy { PathParser.createPathFromPathData(PIXEL_DATA) }
    private val classicPath: Path by lazy { PathParser.createPathFromPathData(CLASSIC_DATA) }

    @JvmStatic
    fun style(context: Context): Int {
        val style = Settings.System.getIntForUser(context.contentResolver, SETTING, PIXEL,
            UserHandle.USER_CURRENT)
        return if (style in PIXEL..ART) style else PIXEL
    }

    @JvmStatic
    fun islandFollows(context: Context): Boolean =
        Settings.System.getIntForUser(context.contentResolver, ISLAND_SETTING, 0,
            UserHandle.USER_CURRENT) != 0

    @JvmStatic
    fun glyph(style: Int, size: Int): Drawable = GlyphDrawable(style == CLASSIC, size)

    @JvmStatic
    fun cover(bitmap: Bitmap, size: Int, radius: Float): Drawable = CoverDrawable(bitmap, size, radius)

    @JvmStatic
    fun face(
        key: String,
        color: Int,
        label: CharSequence?,
        description: CharSequence?,
        cover: Bitmap?,
        icon: Drawable?,
    ) = IslandFace(key, color,
        lead = if (cover != null) IslandFace.LEAD_ART else IslandFace.LEAD_GLYPH,
        glyph = IslandGlyphs.NOW_PLAYING, drawable = if (cover == null) icon else null,
        image = cover, trail = if (label.isNullOrEmpty()) IslandFace.TRAIL_NONE else IslandFace.TRAIL_TEXT,
        text = label, textColor = TEXT, description = description)

    private class GlyphDrawable(private val classic: Boolean, private val size: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val matrix = Matrix()
        private var tint: ColorStateList? = null
        private var paintAlpha = 255

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            val viewport = if (classic) 24f else 960f
            matrix.setScale(b.width() / viewport, b.height() / viewport)
            matrix.postTranslate(b.left.toFloat(), b.top.toFloat())
            (if (classic) classicPath else pixelPath).transform(matrix, path)
            val t = tint
            val color = t?.getColorForState(state, t.defaultColor) ?: Color.WHITE
            paint.color = color
            paint.alpha = Color.alpha(color) * paintAlpha / 255
            canvas.drawPath(path, paint)
        }

        override fun setTintList(tint: ColorStateList?) {
            this.tint = tint
            invalidateSelf()
        }

        override fun isStateful() = tint?.isStateful == true

        override fun onStateChange(state: IntArray) = tint?.isStateful == true

        override fun setAlpha(alpha: Int) {
            paintAlpha = alpha
            invalidateSelf()
        }

        override fun getAlpha() = paintAlpha

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        override fun getIntrinsicWidth() = size

        override fun getIntrinsicHeight() = size

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT

        override fun getConstantState(): ConstantState = object : ConstantState() {
            override fun newDrawable(): Drawable = GlyphDrawable(classic, size)

            override fun getChangingConfigurations() = 0
        }
    }

    private class CoverDrawable(
        private val bitmap: Bitmap,
        private val size: Int,
        private val radius: Float,
    ) : Drawable() {
        private val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = this@CoverDrawable.shader
        }
        private val matrix = Matrix()
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty || bitmap.width <= 0 || bitmap.height <= 0) return
            val scale = max(b.width() / bitmap.width.toFloat(), b.height() / bitmap.height.toFloat())
            matrix.setScale(scale, scale)
            matrix.postTranslate(b.left + (b.width() - bitmap.width * scale) / 2f,
                b.top + (b.height() - bitmap.height * scale) / 2f)
            shader.setLocalMatrix(matrix)
            rect.set(b)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun getAlpha() = paint.alpha

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        override fun getIntrinsicWidth() = size

        override fun getIntrinsicHeight() = size

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT

        override fun getConstantState(): ConstantState = object : ConstantState() {
            override fun newDrawable(): Drawable = CoverDrawable(bitmap, size, radius)

            override fun getChangingConfigurations() = 0
        }
    }
}
