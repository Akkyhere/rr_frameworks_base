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
import android.graphics.Shader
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        a11y.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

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
            if (key == ADD || key == main || key == live) continue
            if (!stage.contains(key, x, y)) continue
            val z = stage.z(key)
            if (z >= bestZ) {
                bestZ = z
                best = stage.slot(key)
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

    private fun slotBounds(slot: Int, out: Rect) {
        val key = tasks.getOrNull(slot)
        if (key == null || pose(key) <= 0f) {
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
                dragKey = tasks.getOrNull(slot) ?: NONE
                pressKey = dragKey
                pressToward(1f)
            }
            MotionEvent.ACTION_MOVE -> {
                if (pointer == -1 || downSlot == NONE) return true
                val index = event.findPointerIndex(pointer)
                if (index < 0) return true
                val x = event.getX(index)
                val y = event.getY(index)
                val dx = x - downX
                val dy = y - downY
                val slop = SLOP_DP * density
                if (!moved && hypot(dx, dy) > slop) {
                    moved = true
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
                val mine = cancel || event.getPointerId(event.actionIndex) == pointer
                if (pointer == -1 || !mine) return true
                val slot = downSlot
                pointer = -1
                downSlot = NONE
                pressToward(0f)
                if (slot == NONE) return true
                if (!moved) {
                    dragKey = NONE
                    if (!cancel && hit(event.x, event.y) == slot) host.onSwap(slot)
                    return true
                }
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
            val slot = hit(x, y)
            return if (slot == NONE) INVALID_ID else slot
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            for (slot in 1 until tasks.size) ids += slot
        }

        @Suppress("DEPRECATION")
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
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
        }

        override fun onPerformActionForVirtualView(
            id: Int,
            action: Int,
            arguments: Bundle?,
        ): Boolean {
            if (id !in 1 until tasks.size) return false
            when (action) {
                AccessibilityNodeInfoCompat.ACTION_CLICK, R.id.rr_workbench_swap -> host.onSwap(id)
                R.id.rr_workbench_remove -> {
                    if (!host.removable(id) || !host.onRemove(id, false)) return false
                }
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

        private fun thresholdDp(column: Boolean, landscape: Boolean) = when {
            column && landscape -> 78f
            column -> 27f
            landscape -> 22f
            else -> 60f
        }
    }
}
