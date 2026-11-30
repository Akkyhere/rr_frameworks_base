/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.internal.graphics.ColorUtils
import com.android.settingslib.Utils
import com.android.systemui.res.R
import com.android.systemui.rr.workbench.WorkbenchLayout
import com.android.systemui.rr.workbench.WorkbenchMotion
import com.android.systemui.rr.workbench.WorkbenchRect
import com.android.systemui.rr.workbench.WorkbenchSide
import com.android.systemui.rr.workbench.WorkbenchSpring
import com.android.systemui.rr.workbench.WorkbenchWindow
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class WorkbenchView(context: Context, private val host: Host) : View(context) {

    interface Host {
        fun onSwap(slot: Int)

        fun onDrag(slot: Int, active: Boolean)

        fun onRemove(slot: Int, slid: Boolean): Boolean

        fun onMenu(slot: Int, open: Boolean)

        fun onPin(slot: Int)

        fun onAdd()

        fun pinned(): Int

        fun removable(slot: Int): Boolean

        fun onPose(want: Int, poses: List<Pair<Int, WorkbenchPlace>>)

        fun onSettled()

        fun covered(): Int
    }

    class Item(val color: Int) {
        var label: String = ""
        var packageName: String = ""
        var icon: Drawable? = null
        var snapshot: Bitmap? = null
            set(value) {
                field = value
                shader = value?.let {
                    BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                }
            }
        var shader: BitmapShader? = null
            private set
    }

    private var layout: WorkbenchLayout? = null
    private var windows = WorkbenchSettings.WINDOWS_TILTED
    private var density = 1f
    private var screenW = 1
    private var tasks: List<Int> = emptyList()
    private var items: Map<Int, Item> = emptyMap()
    private var hideBars = false
    private val stage = WorkbenchStage { publish() }
    private var wasBusy = false
    private var publishPending = false
    private val publishTask = Runnable {
        publishPending = false
        publishNow()
    }
    private val a11y = Accessibility()

    private val base = Paint()
    private val glow = Paint()
    private val accent = Paint()
    private val scrim = Paint().apply { color = SCRIM }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val content = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = EDGE
    }
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GLASS }
    private val glassLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = GLASS_LINE
    }
    private val plus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = GLASS_INK
    }
    private val menuFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MENU_BG }
    private val menuText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MENU_INK
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private val pinFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pinInk = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PIN_INK }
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
    private val path = Path()
    private val matrix = Matrix()
    private val quad = FloatArray(8)
    private val flat = FloatArray(8)
    private val source = FloatArray(8)
    private val nodeBounds = Rect()
    private var slideColumn = true
    private var dragKey = NONE
    private var dragX = 0f
    private var dragY = 0f
    private var pressKey = NONE
    private var press = 0f
    private var pressTo = 0f
    private val slideBack = SpringAnimation(FloatValueHolder(0f))
        .setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS).apply {
            spring = SpringForce(0f).setStiffness(BACK_STIFFNESS).setDampingRatio(BACK_DAMPING)
            addUpdateListener { _, value, _ ->
                if (slideColumn) dragX = value else dragY = value
                invalidate()
            }
            addEndListener { _, canceled, _, _ ->
                if (!canceled) {
                    dragX = 0f
                    dragY = 0f
                    dragKey = NONE
                    invalidate()
                }
            }
        }
    private val pressAnim = SpringAnimation(FloatValueHolder(0f))
        .setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE).apply {
            spring = SpringForce(0f)
            addUpdateListener { _, value, _ ->
                press = value
                invalidate()
            }
            addEndListener { _, canceled, _, _ ->
                if (!canceled && pressTo == 0f) pressKey = NONE
            }
        }
    private var pending: Pair<Int, FloatArray>? = null
    private var pointer = -1
    private var moved = false
    private var lastAlong = 0f
    private var lastTime = 0L
    private var velocity = 0f
    private var downSlot = NONE
    private var downX = 0f
    private var downY = 0f
    private var tone = PIN_INK
    private var menuKey = NONE
    private var menuSlot = NONE
    private var menuShown = 0f
    private var menuTo = 0f
    private var menuDown = NONE
    private var held = false
    private val menuRect = RectF()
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
    private val holdTask = Runnable { openHeldMenu() }

    init {
        stage.attach(this)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        ViewCompat.setAccessibilityDelegate(this, a11y)
    }

    fun render(
        layout: WorkbenchLayout,
        windows: Int,
        density: Float,
        widthPx: Int,
        heightPx: Int,
        tasks: List<Int>,
        items: Map<Int, Item>,
        spec: WorkbenchSpring?,
        stagger: Boolean,
        hideBars: Boolean,
    ) {
        this.layout = layout
        this.windows = windows
        this.density = density
        this.screenW = widthPx.coerceAtLeast(1)
        this.tasks = tasks
        this.items = items
        this.hideBars = hideBars
        shadow.setShadowLayer(SHADOW_BLUR * density, 0f, SHADOW_Y * density, SHADOW)
        shadow.color = Color.BLACK
        edge.strokeWidth = EDGE_WIDTH * density
        glassLine.strokeWidth = GLASS_LINE_WIDTH * density
        plus.strokeWidth = PLUS_STROKE * density
        menuText.textSize = MENU_TEXT * density
        val targets = targets(layout, tasks)
        if (spec == null) {
            stage.snap(targets, screenW)
            wasBusy = false
        } else {
            stage.move(targets, spec, stagger, screenW)
        }
        pending?.let { (id, delta) ->
            stage.dismiss(id, delta[0], delta[1])
            pending = null
        }
        a11y.invalidateRoot()
        invalidate()
    }

    fun absorb() {
        slideBack.cancel()
        if (dragKey != NONE && (dragX != 0f || dragY != 0f)) stage.bake(dragKey, dragX, dragY)
        dragX = 0f
        dragY = 0f
        dragKey = NONE
    }

    fun dismissMenu() {
        if (menuKey != NONE) closeMenu(true)
    }

    fun slide(taskId: Int, slid: Boolean) {
        val dx = if (dragKey == taskId) dragX else 0f
        val dy = if (dragKey == taskId) dragY else 0f
        slideBack.cancel()
        dragX = 0f
        dragY = 0f
        dragKey = NONE
        stage.bake(taskId, dx, dy)
        val extra = if (slid) -SLIDE_DP * density else 0f
        val column = layout?.side == WorkbenchSide.LEFT
        pending = taskId to floatArrayOf(if (column) extra else 0f, if (column) 0f else extra)
        pressToward(0f)
    }

    fun cancel() {
        removeCallbacks(publishTask)
        publishPending = false
        pending = null
        slideBack.cancel()
        pressAnim.cancel()
        dragX = 0f
        dragY = 0f
        dragKey = NONE
        press = 0f
        pressTo = 0f
        pressKey = NONE
        pointer = -1
        held = false
        menuKey = NONE
        menuSlot = NONE
        menuDown = NONE
        menuShown = 0f
        menuTo = 0f
        menuAnim.cancel()
        removeCallbacks(holdTask)
        stage.cancel()
        wasBusy = false
    }

    private fun targets(layout: WorkbenchLayout, tasks: List<Int>): List<WorkbenchStage.Target> {
        val out = ArrayList<WorkbenchStage.Target>(layout.windows.size)
        val mainId = tasks.firstOrNull() ?: return out
        val q = FloatArray(8)
        corners(layout.main.flat, q)
        out += WorkbenchStage.Target(mainId, 0, layout.main.z, q,
            min(layout.main.radiusX, layout.main.radiusY) * density, layout.main.radius * density)
        for (window in layout.strip) {
            shape(layout, window, q)
            val key = if (window.kind == WorkbenchWindow.Kind.ADD) ADD
                else tasks.getOrNull(window.slot) ?: continue
            out += WorkbenchStage.Target(key, window.slot, window.z, q,
                min(window.radiusX, window.radiusY) * density, window.radius * density)
        }
        return out
    }

    private fun publish() {
        if (publishPending) return
        publishPending = true
        postOnAnimation(publishTask)
    }

    private fun publishNow() {
        val busy = stage.busy()
        if (!busy) stage.reap()
        val want = tasks.firstOrNull()
        if (want != null && (busy || wasBusy)) {
            val poses = ArrayList<Pair<Int, WorkbenchPlace>>(tasks.size)
            for (id in tasks) {
                val place = stage.place(id, hideBars) ?: continue
                poses += id to place
            }
            if (poses.isNotEmpty()) host.onPose(want, poses)
        }
        if (!busy && wasBusy) host.onSettled()
        wasBusy = busy
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0) return
        val tone = Utils.getColorAttrDefaultColor(context, android.R.attr.colorAccent)
        this.tone = tone
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(tone, hsl)
        val hue = hsl[0]
        val deep = ColorUtils.HSLToColor(floatArrayOf(hue, DEEP_SATURATION, DEEP_LIGHTNESS))
        val lit = ColorUtils.HSLToColor(floatArrayOf(hue, GLOW_SATURATION, GLOW_LIGHTNESS))
        base.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(deep, WELL, deep),
            floatArrayOf(0f, WELL_STOP, 1f), Shader.TileMode.CLAMP)
        glow.shader = ellipse(w * GLOW_X, h * GLOW_Y, w * GLOW_RX, h * GLOW_RY, lit, 1f, GLOW_STOP)
        accent.shader = ellipse(w * ACCENT_X, h * ACCENT_Y, w * ACCENT_RX, h * ACCENT_RY, tone,
            ACCENT_ALPHA, ACCENT_STOP)
    }

    fun redraw() {
        a11y.invalidateRoot()
        invalidate()
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = a11y.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && menuKey != NONE) {
            if (event.action == KeyEvent.ACTION_UP) closeMenu(true)
            return true
        }
        return a11y.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        a11y.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    override fun onDraw(canvas: Canvas) {
        if (base.shader != null) {
            canvas.drawPaint(base)
            canvas.drawPaint(glow)
            canvas.drawPaint(accent)
            canvas.drawPaint(scrim)
        }
        val layout = layout ?: return
        val live = host.covered()
        for (key in stage.keys().sortedBy { stage.z(it) }) {
            if (key == live) continue
            val alpha = pose(key)
            if (alpha <= 0f) continue
            val layer = alpha < 1f
            val count = if (layer) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(),
                (alpha * 255f).toInt().coerceIn(0, 255)) else 0
            if (key == ADD) drawAdd(canvas) else drawSmall(canvas, layout, key)
            if (layer) canvas.restoreToCount(count)
        }
        if (menuShown > .01f && !menuRect.isEmpty) drawMenu(canvas)
    }

    private fun drawSmall(canvas: Canvas, layout: WorkbenchLayout, key: Int) {
        val item = items[key]
        round(quad, stage.radius(key))
        canvas.drawPath(path, shadow)
        val bitmap = item?.snapshot
        val shader = item?.shader
        if (bitmap != null && shader != null && bitmap.width > 0 && bitmap.height > 0 &&
            (canvas.isHardwareAccelerated || bitmap.config != Bitmap.Config.HARDWARE)) {
            source[0] = 0f
            source[1] = 0f
            source[2] = bitmap.width.toFloat()
            source[3] = 0f
            source[4] = bitmap.width.toFloat()
            source[5] = bitmap.height.toFloat()
            source[6] = 0f
            source[7] = bitmap.height.toFloat()
            matrix.setPolyToPoly(source, 0, quad, 0, 4)
            shader.setLocalMatrix(matrix)
            content.shader = shader
            canvas.drawPath(path, content)
            content.shader = null
        } else {
            fill.color = item?.color ?: PLACEHOLDER
            canvas.drawPath(path, fill)
        }
        canvas.drawPath(path, edge)
        val icon = item?.icon ?: return
        val size = BADGE * density
        val inset = BADGE_INSET * density
        val left = max(quad[0], quad[6]) + inset
        val span = max(1f, quad[4] - quad[6])
        val slope = (quad[5] - quad[7]) / span
        val bottom = min(min(quad[7] + slope * (left - quad[6]),
            quad[7] + slope * (left + size - quad[6])), visibleBottom(layout))
        val top = bottom - inset - size
        icon.setBounds(left.toInt(), top.toInt(), (left + size).toInt(), (top + size).toInt())
        icon.draw(canvas)
        if (host.pinned() == key) drawPin(canvas)
    }

    private fun drawAdd(canvas: Canvas) {
        round(quad, stage.radius(ADD))
        canvas.drawPath(path, glass)
        canvas.drawPath(path, glassLine)
        val x = (quad[0] + quad[2] + quad[4] + quad[6]) / 4f
        val y = (quad[1] + quad[3] + quad[5] + quad[7]) / 4f
        val arm = PLUS_ARM * density
        canvas.drawLine(x - arm, y, x + arm, y, plus)
        canvas.drawLine(x, y - arm, x, y + arm, plus)
    }

    private fun visibleBottom(layout: WorkbenchLayout): Float {
        var bottom = max(quad[5], quad[7])
        if (layout.side == WorkbenchSide.TOP) {
            val main = tasks.firstOrNull()
            if (main != null && stage.visual(main, flat) > 0f) {
                val edge = min(flat[1], flat[3])
                if (edge < bottom && edge > min(quad[1], quad[3])) bottom = edge
            }
        }
        return bottom
    }

    private fun shape(layout: WorkbenchLayout, window: WorkbenchWindow, out: FloatArray) {
        if (windows == WorkbenchSettings.WINDOWS_TILTED) {
            val q = window.quad
            out[0] = q.leftTop.x * density
            out[1] = q.leftTop.y * density
            out[2] = q.rightTop.x * density
            out[3] = q.rightTop.y * density
            out[4] = q.rightBottom.x * density
            out[5] = q.rightBottom.y * density
            out[6] = q.leftBottom.x * density
            out[7] = q.leftBottom.y * density
            return
        }
        val f = window.flat
        var right = f.right
        var bottom = f.bottom
        if (windows == WorkbenchSettings.WINDOWS_CLIPPED) {
            val m = layout.main.flat
            if (layout.side == WorkbenchSide.LEFT) {
                if (m.top < f.bottom && m.bottom > f.top && m.left < f.right && m.left > f.left) {
                    right = m.left
                }
            } else if (m.left < f.right && m.right > f.left && m.top < f.bottom && m.top > f.top) {
                bottom = m.top
            }
        }
        corners(WorkbenchRect(f.left, f.top, right, bottom), out)
    }

    private fun corners(rect: WorkbenchRect, out: FloatArray): FloatArray {
        out[0] = rect.left * density
        out[1] = rect.top * density
        out[2] = rect.right * density
        out[3] = rect.top * density
        out[4] = rect.right * density
        out[5] = rect.bottom * density
        out[6] = rect.left * density
        out[7] = rect.bottom * density
        return out
    }

    private fun round(q: FloatArray, radius: Float) {
        path.rewind()
        for (i in 0 until 4) {
            val a = (i + 3) % 4 * 2
            val b = i * 2
            val c = (i + 1) % 4 * 2
            val toA = hypot(q[a] - q[b], q[a + 1] - q[b + 1])
            val toC = hypot(q[c] - q[b], q[c + 1] - q[b + 1])
            val ra = if (toA > 0f) min(radius, toA / 2f) / toA else 0f
            val rc = if (toC > 0f) min(radius, toC / 2f) / toC else 0f
            val sx = q[b] + (q[a] - q[b]) * ra
            val sy = q[b + 1] + (q[a + 1] - q[b + 1]) * ra
            if (i == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
            path.quadTo(q[b], q[b + 1],
                q[b] + (q[c] - q[b]) * rc, q[b + 1] + (q[c + 1] - q[b + 1]) * rc)
        }
        path.close()
    }

    private fun hit(x: Float, y: Float): Int {
        val main = tasks.firstOrNull()
        val live = host.covered()
        var best = NONE
        var bestZ = Int.MIN_VALUE
        for (key in stage.keys()) {
            if (key == main || key == live) continue
            if (!stage.contains(key, x, y)) continue
            val z = stage.z(key)
            if (z >= bestZ) {
                bestZ = z
                best = if (key == ADD) HIT_ADD else stage.slot(key)
            }
        }
        return best
    }

    private fun pose(key: Int): Float {
        var alpha = stage.visual(key, quad)
        if (key == pressKey && press > 0f) {
            val k = 1f - (1f - WorkbenchMotion.PRESS_SCALE) * press
            var cx = 0f
            var cy = 0f
            for (i in 0 until 8 step 2) {
                cx += quad[i]
                cy += quad[i + 1]
            }
            cx /= 4f
            cy /= 4f
            for (i in 0 until 8 step 2) {
                quad[i] = cx + (quad[i] - cx) * k
                quad[i + 1] = cy + (quad[i + 1] - cy) * k
            }
        }
        if (key == dragKey && (dragX != 0f || dragY != 0f)) {
            for (i in 0 until 8 step 2) {
                quad[i] += dragX
                quad[i + 1] += dragY
            }
            val dist = hypot(dragX, dragY) / density.coerceAtLeast(.1f)
            alpha *= max(.3f, 1f - dist / FADE_DP)
        }
        return alpha
    }

    private fun pressToward(to: Float) {
        pressTo = to
        val force = pressAnim.spring ?: SpringForce(to).also { pressAnim.spring = it }
        force.dampingRatio = WorkbenchMotion.REMOVE.dampingRatio
        force.stiffness = WorkbenchMotion.REMOVE.stiffness
        pressAnim.animateToFinalPosition(to)
    }

    private fun springBack(along: Float, speed: Float, column: Boolean) {
        slideColumn = column
        if (column) {
            dragX = along
            dragY = 0f
        } else {
            dragX = 0f
            dragY = along
        }
        slideBack.cancel()
        slideBack.setStartValue(along)
        slideBack.setStartVelocity(speed)
        slideBack.animateToFinalPosition(0f)
    }

    private fun clamp(v: Float, a: Float, b: Float): Float {
        val lo = min(a, b)
        val hi = max(a, b)
        return if (v < lo) lo else if (v > hi) hi else v
    }

    private fun menuToward(to: Float) {
        menuTo = to
        val force = menuAnim.spring ?: SpringForce(to).also { menuAnim.spring = it }
        force.dampingRatio = WorkbenchMotion.REMOVE.dampingRatio
        force.stiffness = WorkbenchMotion.REMOVE.stiffness
        menuAnim.animateToFinalPosition(to)
    }

    private fun openHeldMenu() {
        if (pointer == -1 || moved || downSlot == NONE) return
        val key = tasks.getOrNull(downSlot) ?: return
        held = true
        pressToward(0f)
        menuSlot = downSlot
        menuKey = key
        placeMenu(key)
        menuToward(1f)
        host.onMenu(downSlot, true)
    }

    private fun placeMenu(key: Int) {
        if (stage.visual(key, quad) <= 0f) return
        var left = quad[0]
        var top = quad[1]
        var right = quad[0]
        var bottom = quad[1]
        for (i in 2 until 8 step 2) {
            if (quad[i] < left) left = quad[i]
            if (quad[i] > right) right = quad[i]
            if (quad[i + 1] < top) top = quad[i + 1]
            if (quad[i + 1] > bottom) bottom = quad[i + 1]
        }
        val column = layout?.side == WorkbenchSide.LEFT
        val x: Float
        val y: Float
        if (column) {
            x = min(width - 140f * density, right + 10f * density)
            y = clamp(top + 6f * density, 46f * density, height - 104f * density)
        } else {
            x = clamp(left, 8f * density, width - 140f * density)
            y = min(height - 100f * density, bottom + 10f * density)
        }
        menuRect.set(x, y, x + MENU_W * density, y + MENU_H * density)
        val pad = MENU_PAD * density
        val button = MENU_BTN * density
        pinButton.set(pad, pad, menuRect.width() - pad, pad + button)
        closeButton.set(pad, pinButton.bottom + MENU_GAP * density, menuRect.width() - pad,
            pinButton.bottom + MENU_GAP * density + button)
    }

    private fun closeMenu(hold: Boolean) {
        val slot = menuSlot
        menuToward(0f)
        menuKey = NONE
        menuSlot = NONE
        menuDown = NONE
        if (hold && slot != NONE) host.onMenu(slot, false)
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
        if (inside) return MENU_BOX
        return NONE
    }

    private fun actMenu(which: Int) {
        val slot = menuSlot
        if (which == MENU_PIN) {
            host.onPin(slot)
            closeMenu(true)
        } else if (which == MENU_CLOSE) {
            if (host.onRemove(slot, false)) closeMenu(false) else closeMenu(true)
        }
    }

    private fun drawMenu(canvas: Canvas) {
        val k = .86f + .14f * menuShown
        val layer = menuShown < 1f
        val count = if (layer) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(),
            (menuShown * 255f).toInt().coerceIn(0, 255)) else canvas.save()
        canvas.translate(menuRect.left, menuRect.top)
        canvas.scale(k, k)
        val radius = MENU_RADIUS * density
        canvas.drawRoundRect(0f, 0f, menuRect.width(), menuRect.height(), radius, radius, menuFill)
        drawMenuButton(canvas, pinButton, host.pinned() == menuKey)
        drawMenuButton(canvas, closeButton, false)
        canvas.restoreToCount(count)
    }

    private fun drawMenuButton(canvas: Canvas, button: RectF, unpin: Boolean) {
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
            pinInk.color = MENU_INK
            canvas.drawPath(pinGlyph, pinInk)
        } else {
            plus.color = MENU_INK
            plus.strokeWidth = 2.2f
            canvas.drawLine(6.5f, 6.5f, 17.5f, 17.5f, plus)
            canvas.drawLine(17.5f, 6.5f, 6.5f, 17.5f, plus)
            plus.color = GLASS_INK
            plus.strokeWidth = PLUS_STROKE * density
        }
        canvas.restore()
        val baseline = y - (menuText.ascent() + menuText.descent()) / 2f
        canvas.drawText(text, x + icon + gap, baseline, menuText)
    }

    private fun drawPin(canvas: Canvas) {
        val span = max(1f, quad[2] - quad[0])
        val size = PIN_SIZE * density
        val inset = PIN_INSET * density
        val left = max(quad[0], quad[6]) + inset
        val slope = (quad[3] - quad[1]) / span
        val top = max(quad[1] + slope * (left - quad[0]),
            quad[1] + slope * (left + size - quad[0])) + inset
        pinFill.color = tone
        canvas.drawCircle(left + size / 2f, top + size / 2f, size / 2f, pinFill)
        val glyph = PIN_GLYPH * density
        canvas.save()
        canvas.translate(left + (size - glyph) / 2f, top + (size - glyph) / 2f)
        canvas.scale(glyph / GLYPH, glyph / GLYPH)
        pinInk.color = PIN_INK
        canvas.drawPath(pinGlyph, pinInk)
        canvas.restore()
    }

    private fun slotBounds(slot: Int, out: Rect) {
        val key = tasks.getOrNull(slot) ?: run {
            out.set(0, 0, 1, 1)
            return
        }
        keyBounds(key, out)
    }

    private fun keyBounds(key: Int, out: Rect) {
        if (pose(key) <= 0f) {
            out.set(0, 0, 1, 1)
            return
        }
        var left = quad[0]
        var top = quad[1]
        var right = quad[0]
        var bottom = quad[1]
        for (i in 2 until 8 step 2) {
            if (quad[i] < left) left = quad[i]
            if (quad[i] > right) right = quad[i]
            if (quad[i + 1] < top) top = quad[i + 1]
            if (quad[i + 1] > bottom) bottom = quad[i + 1]
        }
        val l = left.toInt()
        val t = top.toInt()
        out.set(l, t, right.toInt().coerceAtLeast(l + 1), bottom.toInt().coerceAtLeast(t + 1))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (menuKey != NONE) {
                    menuDown = menuHit(event.x, event.y)
                    if (menuDown == NONE) closeMenu(true)
                    return true
                }
                if (pointer != -1) return true
                val slot = hit(event.x, event.y)
                downSlot = slot
                downX = event.x
                downY = event.y
                if (slot == NONE) return true
                pointer = event.getPointerId(0)
                moved = false
                velocity = 0f
                lastAlong = 0f
                lastTime = event.eventTime
                absorb()
                if (slot == HIT_ADD) return true
                dragKey = tasks.getOrNull(slot) ?: NONE
                pressKey = dragKey
                pressToward(1f)
                postDelayed(holdTask, HOLD_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                if (held) return true
                if (pointer == -1 || downSlot == NONE) return true
                val index = event.findPointerIndex(pointer)
                if (index < 0) return true
                val x = event.getX(index)
                val y = event.getY(index)
                val dx = x - downX
                val dy = y - downY
                val slop = SLOP_DP * density
                if (downSlot == HIT_ADD) {
                    if (!moved && hypot(dx, dy) > slop) moved = true
                    return true
                }
                if (!moved && hypot(dx, dy) > slop) {
                    moved = true
                    removeCallbacks(holdTask)
                    host.onDrag(downSlot, true)
                }
                if (!moved) return true
                val column = layout?.side == WorkbenchSide.LEFT
                val along = if (column) dx else dy
                val off = if (along < 0f) along else along * RUBBER
                dragKey = tasks.getOrNull(downSlot) ?: dragKey
                if (column) {
                    dragX = off
                    dragY = 0f
                } else {
                    dragX = 0f
                    dragY = off
                }
                val dt = (event.eventTime - lastTime) / 1000f
                if (dt > .004f) {
                    val sample = (along - lastAlong) / dt
                    velocity += (sample - velocity) * .6f
                    lastAlong = along
                    lastTime = event.eventTime
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val cancel = event.actionMasked == MotionEvent.ACTION_CANCEL
                if (menuDown != NONE) {
                    val which = menuDown
                    menuDown = NONE
                    if (!cancel && which == menuHit(event.x, event.y)) actMenu(which)
                    return true
                }
                removeCallbacks(holdTask)
                val mine = cancel || pointer == -1 ||
                    event.getPointerId(event.actionIndex) == pointer
                if (pointer == -1 || !mine) return true
                val slot = downSlot
                val wasHeld = held
                held = false
                pointer = -1
                downSlot = NONE
                pressToward(0f)
                if (wasHeld) {
                    dragKey = NONE
                    return true
                }
                if (slot == NONE) return true
                if (!moved) {
                    dragKey = NONE
                    if (!cancel && hit(event.x, event.y) == slot) {
                        if (slot == HIT_ADD) host.onAdd() else host.onSwap(slot)
                    }
                    return true
                }
                if (slot == HIT_ADD) return true
                val column = layout?.side == WorkbenchSide.LEFT
                val along = if (column) dragX else dragY
                val out = -along
                val landscape = layout?.landscape == true
                val threshold = thresholdDp(column, landscape) * density
                val fling = out > SLOP_DP * density && velocity < FLING_DP * density
                val cap = VEL_CAP_DP * density
                if (!cancel && (out >= threshold || fling) && host.onRemove(slot, true)) return true
                springBack(along, if (cancel) 0f else velocity.coerceIn(-cap, cap), column)
                host.onDrag(slot, false)
            }
        }
        return true
    }

    private inner class Accessibility : ExploreByTouchHelper(this@WorkbenchView) {
        override fun getVirtualViewAt(x: Float, y: Float): Int {
            return when (val slot = hit(x, y)) {
                NONE -> INVALID_ID
                HIT_ADD -> PLUS
                else -> slot
            }
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            for (slot in 1 until tasks.size) ids += slot
            if (tasks.size < WorkbenchLayout.MAX_APPS) ids += PLUS
        }

        @Suppress("DEPRECATION")
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            if (id == PLUS) {
                node.contentDescription = context.getString(R.string.rr_workbench_add)
                node.className = Button::class.java.name
                keyBounds(ADD, nodeBounds)
                node.setBoundsInParent(nodeBounds)
                node.isClickable = true
                node.isFocusable = true
                node.addAction(AccessibilityActionCompat.ACTION_CLICK)
                return
            }
            val key = tasks.getOrNull(id)
            val name = key?.let { items[it]?.label }?.takeIf { it.isNotEmpty() }
                ?: context.getString(R.string.rr_workbench_app)
            node.contentDescription = context.getString(R.string.rr_workbench_window, name, id)
            node.className = Button::class.java.name
            slotBounds(id, nodeBounds)
            node.setBoundsInParent(nodeBounds)
            node.isClickable = true
            node.isFocusable = true
            val swap = context.getString(R.string.rr_workbench_swap)
            node.addAction(AccessibilityActionCompat(
                AccessibilityNodeInfoCompat.ACTION_CLICK, swap))
            node.addAction(AccessibilityActionCompat(R.id.rr_workbench_swap, swap))
            if (host.removable(id)) {
                node.addAction(AccessibilityActionCompat(R.id.rr_workbench_remove,
                    context.getString(R.string.rr_workbench_remove)))
            }
            val pinned = key != null && host.pinned() == key
            node.addAction(AccessibilityActionCompat(R.id.rr_workbench_pin, context.getString(
                if (pinned) R.string.rr_workbench_unpin else R.string.rr_workbench_pin)))
        }

        override fun onPerformActionForVirtualView(
            id: Int,
            action: Int,
            arguments: Bundle?,
        ): Boolean {
            if (id == PLUS) {
                if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
                host.onAdd()
                return true
            }
            if (id !in 1 until tasks.size) return false
            when (action) {
                AccessibilityNodeInfoCompat.ACTION_CLICK, R.id.rr_workbench_swap -> host.onSwap(id)
                R.id.rr_workbench_remove -> {
                    if (!host.removable(id) || !host.onRemove(id, false)) return false
                }
                R.id.rr_workbench_pin -> host.onPin(id)
                else -> return false
            }
            return true
        }
    }

    private fun ellipse(
        x: Float,
        y: Float,
        rx: Float,
        ry: Float,
        color: Int,
        alpha: Float,
        stop: Float,
    ): Shader {
        val from = ColorUtils.setAlphaComponent(color, (alpha * 255).toInt())
        val to = ColorUtils.setAlphaComponent(color, 0)
        return RadialGradient(0f, 0f, 1f, intArrayOf(from, to), floatArrayOf(0f, stop),
            Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(rx, ry)
                postTranslate(x, y)
            })
        }
    }

    companion object {
        const val PLACEHOLDER = 0xFF2B2B30.toInt()
        const val ADD = -2

        private const val NONE = -1

        private const val WELL = 0xFF120B0D.toInt()
        private const val SCRIM = 0x1E000000
        private const val SHADOW = 0x66000000
        private const val EDGE = 0x24FFFFFF
        private const val GLASS = 0x1AFFFFFF
        private const val GLASS_LINE = 0x57FFFFFF
        private const val GLASS_INK = 0xEBFFFFFF.toInt()

        private const val DEEP_SATURATION = .4f
        private const val DEEP_LIGHTNESS = .09f
        private const val GLOW_SATURATION = .75f
        private const val GLOW_LIGHTNESS = .38f
        private const val WELL_STOP = .46f
        private const val GLOW_X = .04f
        private const val GLOW_Y = .26f
        private const val GLOW_RX = .8f
        private const val GLOW_RY = .42f
        private const val GLOW_STOP = .72f
        private const val ACCENT_X = .86f
        private const val ACCENT_Y = 1.04f
        private const val ACCENT_RX = .95f
        private const val ACCENT_RY = .48f
        private const val ACCENT_ALPHA = .62f
        private const val ACCENT_STOP = .7f

        private const val SHADOW_BLUR = 13f
        private const val SHADOW_Y = 8f
        private const val EDGE_WIDTH = 1f
        private const val GLASS_LINE_WIDTH = 1.2f
        private const val BADGE = 22f
        private const val BADGE_INSET = 5f
        private const val PLUS_ARM = 6.42f
        private const val PLUS_STROKE = 2.02f

        private const val SLOP_DP = 8f
        private const val FLING_DP = -430f
        private const val RUBBER = .16f
        private const val FADE_DP = 150f
        private const val SLIDE_DP = 64f
        private const val BACK_STIFFNESS = 300f
        private const val BACK_DAMPING = .95f
        private const val VEL_CAP_DP = 2000f
        private const val HOLD_MS = 400L
        private const val MENU_W = 132f
        private const val MENU_H = 92f
        private const val MENU_PAD = 5f
        private const val MENU_GAP = 2f
        private const val MENU_BTN = 40f
        private const val MENU_RADIUS = 17f
        private const val MENU_ICON = 17f
        private const val MENU_TEXT = 14f
        private const val MENU_BG = 0xFF362B2F.toInt()
        private const val MENU_INK = 0xFFF0DEE0.toInt()
        private const val PIN_SIZE = 18f
        private const val PIN_GLYPH = 12f
        private const val PIN_INSET = 5f
        private const val PIN_INK = 0xFF2B0710.toInt()
        private const val GLYPH = 24f
        private const val MENU_PIN = 1
        private const val MENU_CLOSE = 2
        private const val MENU_BOX = 3
        private const val HIT_ADD = -3
        private const val PLUS = 10

        private fun thresholdDp(column: Boolean, landscape: Boolean) = when {
            column && landscape -> 78f
            column -> 27f
            landscape -> 22f
            else -> 60f
        }
    }
}
