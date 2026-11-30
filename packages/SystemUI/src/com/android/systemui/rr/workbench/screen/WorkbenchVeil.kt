/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench.screen

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.res.R
import com.android.systemui.rr.workbench.WorkbenchSpring
import kotlin.math.roundToInt

internal class WorkbenchVeil(
    context: Context,
    private val host: Host,
) : View(context) {
    interface Host {
        fun onPin(slot: Int)

        fun onRemove(slot: Int)
    }

    private var icon: Drawable? = null
    private var cx = 0f
    private var cy = 0f
    private var shown = 0f
    private var radius = 0f
    private val bounds = RectF()
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SHADE }
    private var blur: BackgroundBlurDrawable? = null
    private val menuFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MENU_BG }
    private val menuEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = MENU_EDGE
    }
    private val menuText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MENU_INK
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private val menuIcon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = MENU_INK
    }
    private val pinGlyph = Path().apply {
        moveTo(9f, 3.5f)
        rLineTo(6f, 0f)
        rLineTo(-1f, 5.2f)
        rLineTo(3f, 3.3f)
        rLineTo(0f, 1.5f)
        rLineTo(-4.2f, 0f)
        lineTo(12.8f, 19f)
        rLineTo(-.8f, 1.5f)
        rLineTo(-.8f, -1.5f)
        rLineTo(0f, -5.5f)
        lineTo(7f, 13.5f)
        lineTo(7f, 12f)
        rLineTo(3f, -3.3f)
        close()
    }
    private var menuShown = 0f
    private var menuActive = false
    private var menuPinned = false
    private var menuSlot = NONE
    private var menuDown = NONE
    private val menuRect = RectF()
    private val menuTouch = Rect()
    private val pinButton = RectF()
    private val closeButton = RectF()
    private val menuAnim = SpringAnimation(FloatValueHolder(0f))
        .setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA).apply {
            spring = SpringForce(0f)
            addUpdateListener { _, value, _ ->
                menuShown = value
                invalidate()
            }
        }
    private val insetsListener = ViewTreeObserver.OnComputeInternalInsetsListener { info ->
        info.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION)
        if (menuActive) menuRect.roundOut(menuTouch) else menuTouch.setEmpty()
        info.touchableRegion.set(menuTouch)
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        viewTreeObserver.addOnComputeInternalInsetsListener(insetsListener)
    }

    fun show(
        icon: Drawable?,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        alpha: Float,
    ) {
        this.icon = icon
        cx = (left + right) / 2f
        cy = (top + bottom) / 2f
        this.radius = radius
        bounds.set(left, top, right, bottom)
        shown = alpha.coerceIn(0f, 1f)
        blur?.update()
        invalidate()
    }

    fun showMenu(slot: Int, bounds: RectF, pinned: Boolean) {
        val density = resources.displayMetrics.density
        menuActive = true
        menuSlot = slot
        menuPinned = pinned
        menuRect.set(bounds)
        val pad = MENU_PAD * density
        val button = MENU_BTN * density
        pinButton.set(pad, pad, menuRect.width() - pad, pad + button)
        closeButton.set(pad, pinButton.bottom + MENU_GAP * density, menuRect.width() - pad,
            pinButton.bottom + MENU_GAP * density + button)
        menuFill.setShadowLayer(
            MENU_SHADOW_BLUR * density, 0f, MENU_SHADOW_Y * density, MENU_SHADOW)
        menuEdge.strokeWidth = density
        menuText.textSize = MENU_TEXT * density
        menuToward(1f)
    }

    fun hideMenu() {
        menuActive = false
        menuDown = NONE
        menuToward(0f)
    }

    fun cancel() {
        menuAnim.cancel()
        menuActive = false
        menuSlot = NONE
        menuDown = NONE
        menuShown = 0f
        shown = 0f
        blur?.update()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        blur = viewRootImpl?.createBackgroundBlurDrawable()?.apply {
            setColor(0x00000000)
            setBlurRadius((BLUR * resources.displayMetrics.density).roundToInt())
        }
        blur?.update()
    }

    override fun onDetachedFromWindow() {
        menuAnim.cancel()
        blur?.setVisible(false, false)
        blur = null
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!menuActive) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> menuDown = menuHit(event.x, event.y)
            MotionEvent.ACTION_UP -> {
                val which = menuDown
                menuDown = NONE
                if (which != NONE && which == menuHit(event.x, event.y)) actMenu(which)
            }
            MotionEvent.ACTION_CANCEL -> menuDown = NONE
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (shown > .01f) {
            blur?.draw(canvas)
            shade.alpha = (shown * SHADE_ALPHA * 255f).roundToInt()
            canvas.drawRoundRect(bounds, radius, radius, shade)
            icon?.let {
                val half = ICON * resources.displayMetrics.density / 2f
                val saved = it.alpha
                it.alpha = (shown * 255f).toInt().coerceIn(0, 255)
                it.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(),
                    (cy + half).toInt())
                it.draw(canvas)
                it.alpha = saved
            }
        }
        if (menuShown > .01f && !menuRect.isEmpty) drawMenu(canvas)
    }

    private fun BackgroundBlurDrawable.update() {
        val visible = shown > .01f && bounds.right > bounds.left && bounds.bottom > bounds.top
        setVisible(visible, false)
        if (!visible) return
        setBounds(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(),
            bounds.bottom.toInt())
        setCornerRadius(radius)
        alpha = (shown * 255f).roundToInt()
    }

    private fun menuToward(to: Float) {
        val spec = if (to > 0f) MENU_IN else MENU_OUT
        val force = menuAnim.spring ?: SpringForce(to).also { menuAnim.spring = it }
        force.dampingRatio = spec.dampingRatio
        force.stiffness = spec.stiffness
        menuAnim.animateToFinalPosition(to)
    }

    private fun menuHit(x: Float, y: Float): Int {
        if (menuShown < .5f || menuRect.isEmpty) return NONE
        val k = .86f + .14f * menuShown
        val localX = (x - menuRect.left) / k
        val localY = (y - menuRect.top) / k
        if (pinButton.contains(localX, localY)) return MENU_PIN
        if (closeButton.contains(localX, localY)) return MENU_CLOSE
        val inside = localX >= 0f && localY >= 0f && localX < menuRect.width() &&
            localY < menuRect.height()
        return if (inside) MENU_BOX else NONE
    }

    private fun actMenu(which: Int) {
        if (menuSlot == NONE) return
        if (which == MENU_PIN) host.onPin(menuSlot) else if (which == MENU_CLOSE) {
            host.onRemove(menuSlot)
        }
    }

    private fun drawMenu(canvas: Canvas) {
        val k = .86f + .14f * menuShown
        val layer = menuShown < 1f
        val count = if (layer) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(),
            (menuShown * 255f).toInt().coerceIn(0, 255)) else canvas.save()
        canvas.translate(menuRect.left, menuRect.top)
        canvas.scale(k, k)
        val density = resources.displayMetrics.density
        val radius = MENU_RADIUS * density
        canvas.drawRoundRect(0f, 0f, menuRect.width(), menuRect.height(), radius, radius, menuFill)
        canvas.drawRoundRect(0f, 0f, menuRect.width(), menuRect.height(), radius, radius, menuEdge)
        drawMenuButton(canvas, pinButton, menuPinned)
        drawMenuButton(canvas, closeButton, false)
        canvas.restoreToCount(count)
    }

    private fun drawMenuButton(canvas: Canvas, button: RectF, unpin: Boolean) {
        val density = resources.displayMetrics.density
        val icon = MENU_ICON * density
        val gap = 10f * density
        val text = context.getString(when {
            !unpin && button === pinButton -> R.string.rr_workbench_pin
            unpin -> R.string.rr_workbench_unpin
            else -> R.string.rr_workbench_close
        })
        val x = button.left + 12f * density
        val y = button.centerY()
        canvas.save()
        canvas.translate(x, y - icon / 2f)
        canvas.scale(icon / GLYPH, icon / GLYPH)
        if (button === pinButton) {
            menuIcon.style = Paint.Style.FILL
            canvas.drawPath(pinGlyph, menuIcon)
        } else {
            menuIcon.style = Paint.Style.STROKE
            menuIcon.strokeWidth = 2.2f
            canvas.drawLine(6.5f, 6.5f, 17.5f, 17.5f, menuIcon)
            canvas.drawLine(17.5f, 6.5f, 6.5f, 17.5f, menuIcon)
        }
        canvas.restore()
        val baseline = y - (menuText.ascent() + menuText.descent()) / 2f
        canvas.drawText(text, x + icon + gap, baseline, menuText)
    }

    private companion object {
        const val ICON = 76f
        const val BLUR = 18f
        const val SHADE = 0xFF191113.toInt()
        const val SHADE_ALPHA = .22f
        const val MENU_BG = 0xFF362B2F.toInt()
        const val MENU_EDGE = 0x1AFFFFFF
        const val MENU_INK = 0xFFF0DEE0.toInt()
        const val MENU_SHADOW = 0x66000000
        const val MENU_PAD = 5f
        const val MENU_GAP = 2f
        const val MENU_BTN = 40f
        const val MENU_RADIUS = 17f
        const val MENU_ICON = 17f
        const val MENU_TEXT = 14f
        const val MENU_SHADOW_BLUR = 36f
        const val MENU_SHADOW_Y = 14f
        const val GLYPH = 24f
        val MENU_IN = WorkbenchSpring(.16f, 0f)
        val MENU_OUT = WorkbenchSpring(.1f, 0f)
        const val MENU_PIN = 1
        const val MENU_CLOSE = 2
        const val MENU_BOX = 3
        const val NONE = -1
    }
}
