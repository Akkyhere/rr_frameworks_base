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
import android.graphics.drawable.Drawable
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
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
import kotlin.math.sqrt

class WorkbenchView(context: Context, private val host: Host) : View(context) {

    interface Host {
        fun onSwap(slot: Int)

        fun onDrag(slot: Int, active: Boolean)

        fun onRemove(slot: Int, slid: Boolean): Boolean

        fun onMenu(slot: Int, key: Int, bounds: RectF, open: Boolean)

        fun onPin(slot: Int)

        fun onAdd()

        fun onLayout()

        fun onExit()

        fun pinned(): Int

        fun removable(slot: Int): Boolean

        fun onPose(want: Int, poses: List<Pair<Int, WorkbenchPlace>>)

        fun onVeil(
            icon: Drawable?,
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            radius: Float,
            alpha: Float,
        )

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
    private var wasStageBusy = false
    private var closing = false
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
    private val pinFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pinInk = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PIN_INK }
    private val layoutInk = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GLASS_INK }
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
    // Preview glyphs, 24-unit box. The button shows the layout you switch to.
    private val columnGlyph = Path().apply {
        addRoundRect(RectF(4f, 5f, 8f, 19f), 1.6f, 1.6f, Path.Direction.CW)
        addRoundRect(RectF(10f, 4f, 20f, 20f), 2.4f, 2.4f, Path.Direction.CW)
    }
    private val rowGlyph = Path().apply {
        addRoundRect(RectF(5f, 4f, 19f, 8f), 1.6f, 1.6f, Path.Direction.CW)
        addRoundRect(RectF(4f, 10f, 20f, 20f), 2.4f, 2.4f, Path.Direction.CW)
    }
    private var plusBitmap: Bitmap? = null
    private var plusBitmapDensity = -1f
    private val plusBlit = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var cornerLeft = 0
    private var cornerRight = 0
    private var cornersRead = false
    private val path = Path()
    private val matrix = Matrix()
    private val quad = FloatArray(8)
    private val flat = FloatArray(8)
    private val mapped = FloatArray(8)
    private val source = FloatArray(8)
    private val nodeBounds = Rect()
    private val veilBounds = FloatArray(4)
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
    private var held = false
    private val menuRect = RectF()
    private val layoutButton = RectF()
    private val exitButton = RectF()
    private val holdTask = Runnable { openHeldMenu() }
    private var backdrop = 1f
    private val backdropHolder = FloatValueHolder(1f)
    private val backdropAnim = SpringAnimation(backdropHolder)
        .setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA).apply {
            spring = SpringForce(1f)
            addUpdateListener { _, value, _ ->
                backdrop = value
                publish()
            }
            addEndListener { _, canceled, _, _ -> if (!canceled) publish() }
        }
    private var controls = 1f
    private val controlsHolder = FloatValueHolder(1f)
    private val controlsAnim = SpringAnimation(controlsHolder)
        .setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA).apply {
            spring = SpringForce(1f)
            addUpdateListener { _, value, _ ->
                controls = value
                publish()
            }
            addEndListener { _, canceled, _, _ -> if (!canceled) publish() }
        }
    private var veil = 0f
    private var veilWait = false
    private val veilHolder = FloatValueHolder(0f)
    private val veilAnim = SpringAnimation(veilHolder)
        .setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA).apply {
            spring = SpringForce(0f)
            addUpdateListener { _, value, _ ->
                veil = value
                publish()
            }
            addEndListener { _, canceled, _, _ -> if (!canceled) publish() }
        }
    private val veilOut = Runnable {
        veilWait = false
        animateVeil(0f, WorkbenchMotion.BACKDROP_IN)
    }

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
        blur: Boolean = false,
        entering: Boolean = false,
    ) {
        closing = false
        this.layout = layout
        this.windows = windows
        this.density = density
        if (!cornersRead || widthPx.coerceAtLeast(1) != screenW) readCorners()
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
        if (entering) {
            clearVeil()
            controlsSnap(1f)
            backdropTo(1f, WorkbenchMotion.BACKDROP_IN, 0f)
            stage.enter(targets, screenW, heightPx)
        } else if (spec == null) {
            clearVeil()
            controlsSnap(1f)
            backdropSnap(1f)
            stage.snap(targets, screenW)
            wasBusy = false
            wasStageBusy = false
        } else {
            if (blur) showVeil()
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

    fun exit() {
        if (closing) return
        closing = true
        absorb()
        pending = null
        pressAnim.cancel()
        press = 0f
        pressTo = 0f
        pressKey = NONE
        pointer = -1
        held = false
        menuKey = NONE
        menuSlot = NONE
        removeCallbacks(holdTask)
        clearVeil()
        val main = tasks.firstOrNull()
        if (main != null) stage.exit(main, screenW, height)
        controlsTo(0f, UI_OUT)
        backdropTo(0f, WorkbenchMotion.BACKDROP_OUT)
        a11y.invalidateRoot()
        publish()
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
        removeCallbacks(holdTask)
        backdropAnim.cancel()
        backdrop = 1f
        backdropHolder.value = 1f
        controlsAnim.cancel()
        controls = 1f
        controlsHolder.value = 1f
        removeCallbacks(veilOut)
        veilWait = false
        veilAnim.cancel()
        veil = 0f
        veilHolder.value = 0f
        host.onVeil(null, 0f, 0f, 0f, 0f, 0f, 0f)
        stage.cancel()
        wasBusy = false
        wasStageBusy = false
        plusBitmap?.recycle()
        plusBitmap = null
        plusBitmapDensity = -1f
    }

    private fun targets(layout: WorkbenchLayout, tasks: List<Int>): List<WorkbenchStage.Target> {
        val out = ArrayList<WorkbenchStage.Target>(layout.windows.size)
        val mainId = tasks.firstOrNull() ?: return out
        val q = FloatArray(8)
        val content = FloatArray(8)
        corners(layout.main.flat, q)
        out += WorkbenchStage.Target(mainId, 0, layout.main.z, q, q,
            min(layout.main.radiusX, layout.main.radiusY) * density, layout.main.radius * density)
        for (window in layout.strip) {
            shape(layout, window, q)
            val contentQuad =
                if (windows == WorkbenchSettings.WINDOWS_CLIPPED) {
                    corners(window.flat, content)
                } else {
                    q
                }
            val key = if (window.kind == WorkbenchWindow.Kind.ADD) ADD
                else tasks.getOrNull(window.slot) ?: continue
            out += WorkbenchStage.Target(key, window.slot, window.z, q, contentQuad,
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
        val stageBusy = stage.busy()
        val busy = stageBusy || backdropAnim.isRunning || controlsAnim.isRunning ||
            veilWait || veilAnim.isRunning
        if (!stageBusy) stage.reap()
        val want = tasks.firstOrNull()
        if (want != null && (stageBusy || wasStageBusy)) {
            val poses = ArrayList<Pair<Int, WorkbenchPlace>>(tasks.size)
            for (id in tasks) {
                val place = stage.place(id, hideBars) ?: continue
                poses += id to place
            }
            if (poses.isNotEmpty()) host.onPose(want, poses)
        }
        publishVeil()
        if (!busy && wasBusy) host.onSettled()
        wasStageBusy = stageBusy
        wasBusy = busy
        invalidate()
    }

    private fun publishVeil() {
        val main = tasks.firstOrNull()
        if (veil <= .01f || main == null || !stage.rawBounds(main, veilBounds)) {
            if (veil > 0f) veil = 0f
            host.onVeil(null, 0f, 0f, 0f, 0f, 0f, 0f)
            return
        }
        host.onVeil(items[main]?.icon, veilBounds[0], veilBounds[1], veilBounds[2],
            veilBounds[3], stage.radius(main), veil)
    }

    private fun showVeil() {
        removeCallbacks(veilOut)
        veilAnim.cancel()
        veilWait = true
        veil = 1f
        veilHolder.value = 1f
        postDelayed(veilOut, VEIL_HOLD_MS)
        publish()
    }

    private fun clearVeil() {
        removeCallbacks(veilOut)
        veilWait = false
        veilAnim.cancel()
        veil = 0f
        veilHolder.value = 0f
        host.onVeil(null, 0f, 0f, 0f, 0f, 0f, 0f)
    }

    private fun animateVeil(to: Float, spec: WorkbenchSpring) {
        val force = veilAnim.spring ?: SpringForce(to).also { veilAnim.spring = it }
        force.dampingRatio = spec.dampingRatio
        force.stiffness = spec.stiffness
        veilAnim.animateToFinalPosition(to)
    }

    private fun backdropSnap(value: Float) {
        backdropAnim.cancel()
        backdrop = value
        backdropHolder.value = value
    }

    private fun backdropTo(to: Float, spec: WorkbenchSpring, from: Float? = null) {
        if (from != null) backdropSnap(from)
        val force = backdropAnim.spring ?: SpringForce(to).also { backdropAnim.spring = it }
        force.dampingRatio = spec.dampingRatio
        force.stiffness = spec.stiffness
        backdropAnim.animateToFinalPosition(to)
    }

    private fun controlsSnap(value: Float) {
        controlsAnim.cancel()
        controls = value
        controlsHolder.value = value
    }

    private fun controlsTo(to: Float, spec: WorkbenchSpring) {
        val force = controlsAnim.spring ?: SpringForce(to).also { controlsAnim.spring = it }
        force.dampingRatio = spec.dampingRatio
        force.stiffness = spec.stiffness
        controlsAnim.animateToFinalPosition(to)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cornersRead = false
        readCorners()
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
        publishVeil()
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
        if (base.shader != null && backdrop > .01f) {
            val layer = backdrop < 1f
            val count = if (layer) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(),
                (backdrop * 255f).toInt().coerceIn(0, 255)) else 0
            canvas.drawPaint(base)
            canvas.drawPaint(glow)
            canvas.drawPaint(accent)
            canvas.drawPaint(scrim)
            if (layer) canvas.restoreToCount(count)
        }
        val layout = layout ?: return
        val live = host.covered()
        for (key in stage.keys().sortedBy { stage.z(it) }) {
            if (key == live) continue
            val alpha = pose(key)
            if (alpha <= 0f) continue
            if (key == ADD) {
                drawAdd(canvas, alpha)
                continue
            }
            if (alpha >= 1f) {
                drawSmall(canvas, layout, key)
                continue
            }
            val count = saveTile(canvas, alpha)
            drawSmall(canvas, layout, key)
            canvas.restoreToCount(count)
        }
        val controlAlpha = backdrop * controls
        if (controlAlpha > .01f) drawLayout(canvas, layout, controlAlpha)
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
            matrix.setPolyToPoly(source, 0, mapped, 0, 4)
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

    private fun drawAdd(canvas: Canvas, alpha: Float) {
        val a = (alpha * 255f).toInt().coerceIn(0, 255)
        fade(glass, GLASS, a)
        fade(glassLine, GLASS_LINE, a)
        round(quad, stage.radius(ADD))
        canvas.drawPath(path, glass)
        canvas.drawPath(path, glassLine)
        val mark = plusBitmap()
        val x = (quad[0] + quad[2] + quad[4] + quad[6]) / 4f
        val y = (quad[1] + quad[3] + quad[5] + quad[7]) / 4f
        plusBlit.alpha = a
        canvas.drawBitmap(mark, x - mark.width / 2f, y - mark.height / 2f, plusBlit)
        glass.color = GLASS
        glassLine.color = GLASS_LINE
        plusBlit.alpha = 255
    }

    /** One upright plus. The stroke is baked so it does not crawl while the tile moves. */
    private fun plusBitmap(): Bitmap {
        val existing = plusBitmap
        if (existing != null && plusBitmapDensity == density && !existing.isRecycled) {
            return existing
        }
        existing?.recycle()
        val size = (PLUS_BOX * density).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bitmap.density = Bitmap.DENSITY_NONE
        val c = Canvas(bitmap)
        val mid = size / 2f
        val arm = PLUS_ARM * density
        plus.strokeWidth = PLUS_STROKE * density
        val saved = plus.alpha
        plus.alpha = 255
        c.drawLine(mid - arm, mid, mid + arm, mid, plus)
        c.drawLine(mid, mid - arm, mid, mid + arm, plus)
        plus.alpha = saved
        plusBitmap = bitmap
        plusBitmapDensity = density
        return bitmap
    }

    private fun drawLayout(canvas: Canvas, layout: WorkbenchLayout, alpha: Float) {
        placeLayout(layout)
        val a = (alpha * 255f).toInt().coerceIn(0, 255)
        fade(glass, GLASS, a)
        fade(glassLine, GLASS_LINE, a)
        fade(layoutInk, GLASS_INK, a)
        fade(plus, GLASS_INK, a)
        try {
            canvas.drawCircle(layoutButton.centerX(), layoutButton.centerY(),
                layoutButton.width() / 2f, glass)
            canvas.drawCircle(layoutButton.centerX(), layoutButton.centerY(),
                layoutButton.width() / 2f, glassLine)
            // Left strip offers the top layout, and the top strip offers the left one.
            drawStripGlyph(canvas, layoutButton.centerX(), layoutButton.centerY(),
                layout.side != WorkbenchSide.LEFT)
            val exitX = exitButton.centerX()
            val exitY = exitButton.centerY()
            canvas.drawCircle(exitX, exitY, exitButton.width() / 2f, glass)
            canvas.drawCircle(exitX, exitY, exitButton.width() / 2f, glassLine)
            val arm = EXIT_ARM * density
            canvas.drawLine(exitX - arm, exitY - arm, exitX + arm, exitY + arm, plus)
            canvas.drawLine(exitX - arm, exitY + arm, exitX + arm, exitY - arm, plus)
        } finally {
            glass.color = GLASS
            glassLine.color = GLASS_LINE
            layoutInk.color = GLASS_INK
            plus.color = GLASS_INK
        }
    }

    /** Scale a color's own alpha. Paint.setAlpha would replace it and turn glass solid white. */
    private fun fade(paint: Paint, base: Int, coverage: Int) {
        val mixed = (base ushr 24) * coverage / 255
        paint.color = (base and 0x00FFFFFF) or (mixed shl 24)
    }

    /** Column glyph when the strip will move to the left, row glyph when it will move to the top. */
    private fun drawStripGlyph(canvas: Canvas, x: Float, y: Float, column: Boolean) {
        val scale = LAYOUT_GLYPH * density / GLYPH
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale)
        canvas.translate(-GLYPH / 2f, -GLYPH / 2f)
        canvas.drawPath(if (column) columnGlyph else rowGlyph, layoutInk)
        canvas.restore()
    }

    private fun placeLayout(layout: WorkbenchLayout) {
        if (!cornersRead) readCorners()
        val size = LAYOUT_SIZE * density
        val top = height - (if (layout.landscape) 48f else 36f) * density
        val edge = (if (layout.landscape) 10f else 12f) * density
        val gap = height - top - size
        val left = cornerInset(cornerLeft, edge, gap, size)
        layoutButton.set(left, top, left + size, top + size)
        val right = width - cornerInset(cornerRight, edge, gap, size)
        exitButton.set(right - size, top, right, top + size)
    }

    /**
     * Side margin that keeps a round button off the display corner.
     * The workbench view is a windowless overlay, so its own insets never carry a corner.
     */
    private fun cornerInset(radiusPx: Int, edge: Float, gap: Float, size: Float): Float {
        val radius = radiusPx.toFloat()
        val half = size / 2f
        val down = radius - gap - half
        if (radius <= 0f || down <= 0f) return edge
        val reach = radius - half - CORNER_GAP * density
        val across = if (reach > down) sqrt(reach * reach - down * down) else 0f
        return max(edge, radius - across - half)
    }

    private fun readCorners() {
        val metrics = try {
            context.getSystemService(WindowManager::class.java)
                ?.currentWindowMetrics?.windowInsets
        } catch (_: RuntimeException) {
            null
        }
        val screen = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: display
        if (metrics == null && screen == null) return
        cornersRead = true
        cornerLeft = cornerRadius(RoundedCorner.POSITION_BOTTOM_LEFT, screen, metrics)
        cornerRight = cornerRadius(RoundedCorner.POSITION_BOTTOM_RIGHT, screen, metrics)
    }

    private fun cornerRadius(position: Int, screen: Display?, metrics: WindowInsets?): Int {
        val fromView = rootWindowInsets?.getRoundedCorner(position)?.radius ?: 0
        if (fromView > 0) return fromView
        val fromMetrics = metrics?.getRoundedCorner(position)?.radius ?: 0
        if (fromMetrics > 0) return fromMetrics
        return screen?.getRoundedCorner(position)?.radius ?: 0
    }

    /** Fade a small window in its own bounds. A full-screen layer here drops frames. */
    private fun saveTile(canvas: Canvas, alpha: Float): Int {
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
        val pad = (SHADOW_BLUR * 2f + SHADOW_Y) * density
        return canvas.saveLayerAlpha(
            left - pad, top - pad, right + pad, bottom + pad,
            (alpha * 255f).toInt().coerceIn(0, 255),
        )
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
        if (closing) return NONE
        layout?.let {
            placeLayout(it)
            if (layoutButton.contains(x, y)) return HIT_LAYOUT
            if (exitButton.contains(x, y)) return HIT_EXIT
        }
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
        var alpha = stage.visual(key, quad, mapped)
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
                mapped[i] = cx + (mapped[i] - cx) * k
                mapped[i + 1] = cy + (mapped[i + 1] - cy) * k
            }
        }
        if (key == dragKey && (dragX != 0f || dragY != 0f)) {
            for (i in 0 until 8 step 2) {
                quad[i] += dragX
                quad[i + 1] += dragY
                mapped[i] += dragX
                mapped[i + 1] += dragY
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

    private fun openHeldMenu() {
        if (pointer == -1 || moved || downSlot == NONE) return
        val key = tasks.getOrNull(downSlot) ?: return
        if (!placeMenu(key)) return
        held = true
        pressToward(0f)
        menuSlot = downSlot
        menuKey = key
        host.onMenu(downSlot, key, menuRect, true)
    }

    private fun placeMenu(key: Int): Boolean {
        if (stage.visual(key, quad) <= 0f) return false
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
        return true
    }

    private fun closeMenu(hold: Boolean) {
        val slot = menuSlot
        val key = menuKey
        menuKey = NONE
        menuSlot = NONE
        if (hold && slot != NONE && key != NONE) host.onMenu(slot, key, menuRect, false)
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

    private fun controlBounds(exit: Boolean, out: Rect) {
        val current = layout ?: run {
            out.set(0, 0, 1, 1)
            return
        }
        placeLayout(current)
        val from = if (exit) exitButton else layoutButton
        val l = from.left.toInt()
        val t = from.top.toInt()
        out.set(l, t, from.right.toInt().coerceAtLeast(l + 1),
            from.bottom.toInt().coerceAtLeast(t + 1))
    }

    private fun control(slot: Int) = slot == HIT_ADD || slot == HIT_LAYOUT || slot == HIT_EXIT

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (closing) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (menuKey != NONE) {
                    closeMenu(true)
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
                if (control(slot)) return true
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
                if (control(downSlot)) {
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
                        when (slot) {
                            HIT_ADD -> host.onAdd()
                            HIT_LAYOUT -> host.onLayout()
                            HIT_EXIT -> host.onExit()
                            else -> host.onSwap(slot)
                        }
                    }
                    return true
                }
                if (control(slot)) return true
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
                HIT_LAYOUT -> LAYOUT
                HIT_EXIT -> EXIT
                else -> slot
            }
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            if (closing) return
            ids += LAYOUT
            ids += EXIT
            for (slot in 1 until tasks.size) ids += slot
            if (tasks.size < WorkbenchLayout.MAX_APPS) ids += PLUS
        }

        @Suppress("DEPRECATION")
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            if (id == LAYOUT) {
                val label = if (layout?.side == WorkbenchSide.LEFT) {
                    R.string.rr_workbench_strip_top
                } else {
                    R.string.rr_workbench_strip_left
                }
                node.contentDescription = context.getString(label)
                node.className = Button::class.java.name
                controlBounds(false, nodeBounds)
                node.setBoundsInParent(nodeBounds)
                node.isClickable = true
                node.isFocusable = true
                node.addAction(AccessibilityActionCompat.ACTION_CLICK)
                return
            }
            if (id == EXIT) {
                node.contentDescription = context.getString(R.string.rr_workbench_exit)
                node.className = Button::class.java.name
                controlBounds(true, nodeBounds)
                node.setBoundsInParent(nodeBounds)
                node.isClickable = true
                node.isFocusable = true
                node.addAction(AccessibilityActionCompat.ACTION_CLICK)
                return
            }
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
            if (closing) return false
            if (id == PLUS) {
                if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
                host.onAdd()
                return true
            }
            if (id == LAYOUT) {
                if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
                host.onLayout()
                return true
            }
            if (id == EXIT) {
                if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
                host.onExit()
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
        private const val PLUS_BOX = 22f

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
        private const val PIN_SIZE = 18f
        private const val PIN_GLYPH = 12f
        private const val PIN_INSET = 5f
        private const val PIN_INK = 0xFF2B0710.toInt()
        private const val GLYPH = 24f
        private const val HIT_ADD = -3
        private const val HIT_LAYOUT = -4
        private const val HIT_EXIT = -5
        private const val PLUS = 10
        private const val LAYOUT = 11
        private const val EXIT = 12
        private const val EXIT_ARM = 4.5f
        private const val LAYOUT_SIZE = 30f
        private const val LAYOUT_GLYPH = 17f
        private const val CORNER_GAP = 4f
        private const val VEIL_HOLD_MS = 300L
        private val UI_OUT = WorkbenchSpring(.15f, 0f)

        private fun thresholdDp(column: Boolean, landscape: Boolean) = when {
            column && landscape -> 78f
            column -> 27f
            landscape -> 22f
            else -> 60f
        }
    }
}
