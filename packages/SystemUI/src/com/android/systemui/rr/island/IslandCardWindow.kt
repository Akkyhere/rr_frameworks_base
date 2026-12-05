/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.rr.island.render.EdgeSweep
import com.android.systemui.rr.island.render.IslandSpring
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The card a tapped pill grows into: a status bar panel window added when it opens and removed
 * when it closes, black with the pill's rim and the camera inside its top edge, or glass when
 * the pill is. It folds back into the pill on a tap outside, a swipe up or Back. What it holds
 * comes from [Content], one per kind ([IslandCards]).
 */
class IslandCardWindow private constructor(
    private val context: Context,
    internal val repository: IslandRepository,
    item: IslandItem,
    /** The pill or bubble it grows out of, in screen pixels. */
    private val from: RectF,
    /** The rim colour, as the pill draws it. */
    private val rim: Int,
    /** Takes focus, so Back reaches it; a card that opens by itself leaves focus with the app. */
    private val focusable: Boolean,
    /** The black ring glass keeps around the camera, in screen pixels; empty without a hole. */
    private val well: RectF,
) : IslandRepository.Listener {

    /**
     * What a card shows. [create] builds the views once, [update] rebinds them when the item
     * changes, [tick] runs once a second while [ticks] says so.
     */
    abstract class Content {
        /** The card this content is in. */
        lateinit var window: IslandCardWindow
            internal set

        abstract fun create(parent: ViewGroup, item: IslandItem): View

        abstract fun update(item: IslandItem)

        /** Whether [tick] should run: by default while the item has a chronometer. */
        open fun ticks(item: IslandItem): Boolean = item.chronometerBase > 0L

        open fun tick() {}

        open fun onClose() {}
    }

    val key = item.key
    var item = item
        private set

    private val density = context.resources.displayMetrics.density
    private val windowManager = context.getSystemService(WindowManager::class.java)
    /** On glass like the pill, kept while the card is open. */
    private val glass = repository.glass.live
    /** The glass has its own lit rim, so the card draws none. */
    private val rimmed = glass && repository.glass.rimmed
    private val root = Root()
    private val card = Card()
    private val content = contentFactory(item).also { it.window = this }
    private val reveal = IslandSpring(REVEAL_STIFFNESS, REVEAL_DAMPING, 0.002f)
    private val second = Runnable { content.tick() }
    private val frame = Runnable { step() }
    private var shown = false
    private var closing = false
    private var ticking = false
    private var removed = false
    private var acted = false
    private val back = OnBackInvokedCallback { close() }
    private val drawn = Runnable {
        if (!closing && !removed && root.isAttachedToWindow) repository.shownCard(key)
    }
    // ALT_FOCUSABLE_IM keeps the keyboard with the app until a reply box asks for it with
    // setImeFocusable; without focus, taps outside and a swipe up still fold the card.
    private val focusFlags = if (focusable) {
        WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
    } else {
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    }
    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_STATUS_BAR_SUB_PANEL,
        focusFlags or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        title = "RRIslandCard"
    }

    private fun show(): Boolean {
        IslandCard.onGlass = glass
        val body = content.create(card, item)
        card.addView(body, FrameLayout.LayoutParams(-1, -2))
        root.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            leftMargin = dp(SIDE)
            rightMargin = dp(SIDE)
            topMargin = dp(TOP)
        })
        try {
            windowManager.addView(root, lp)
        } catch (e: RuntimeException) {
            return false
        }
        shown = true
        repository.openedCard(key)
        repository.addListener(this)
        setTicking(content.ticks(item))
        card.alpha = 0f
        // Grow once the card knows its size.
        card.post {
            card.alpha = 1f
            card.showGlass()
            // Glass shows the pill under it: the pill steps out while its card is up.
            if (card.onGlass) repository.coverCard(key, true)
            reveal.snap(0f)
            reveal.animateTo(1f, SystemClock.uptimeMillis())
            step()
            if (!focusable && !removed) {
                root.viewTreeObserver.registerFrameCommitCallback(drawn)
                if (repository.settings.sweepGlow) card.triggerSweep()
            }
        }
        return true
    }

    override fun onIslandChanged(state: IslandState) {
        if (closing) return
        val now = state.items.firstOrNull { it.key == key }
        if (now == null) {
            close()
            return
        }
        if (now === item) return
        val sweepChange = shouldSweepUpdate(item, now)
        item = now
        content.update(now)
        setTicking(content.ticks(now))
        if (sweepChange && repository.settings.sweepGlow) card.triggerSweep()
    }

    /** Asks [Content.ticks] again, for content whose clock moves on its own: music's position. */
    fun updateTicking() {
        if (shown && !closing && !removed) setTicking(content.ticks(item))
    }

    /** Lets a reply box take the keyboard, or gives it back to the app. */
    fun setImeFocusable(focusable: Boolean) {
        val bits = WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val flags = if (focusable) lp.flags and bits.inv() else (lp.flags and bits.inv()) or focusFlags
        if (flags == lp.flags || !root.isAttachedToWindow) return
        lp.flags = flags
        windowManager.updateViewLayout(root, lp)
    }

    /** Runs a button through the island, closing the card when it opens an activity. */
    fun perform(action: IslandAction) {
        acted = true
        repository.perform(action)
        if (action.intent?.isActivity == true) dismissNow()
    }

    /** Opens the item's app and folds the card away. */
    fun openItem() {
        acted = true
        repository.open(item)
        dismissNow()
    }

    /** Folds back into the pill, then goes. */
    private fun shouldSweepUpdate(old: IslandItem, now: IslandItem): Boolean = when (now.kind) {
        IslandKind.MUSIC, IslandKind.NOW_PLAYING ->
            old.title.toString() != now.title.toString() ||
                old.text?.toString() != now.text?.toString()
        IslandKind.MESSAGE -> old.at != now.at
        IslandKind.SCORE -> now.goal != null && now.goal !== old.goal
        else -> false
    }

    fun close() {
        if (closing || removed) return
        closing = true
        card.cancelSweep()
        hideIme()
        reveal.animateTo(0f, SystemClock.uptimeMillis())
        if (card.translationY != 0f) settle()
        step()
    }

    /** Leaves glass for the black card: blur went off (Battery Saver, heat) while it's open. */
    fun dropGlass() {
        card.dropGlass()
    }

    /** The card slides back from a drag, through setTranslationY, which keeps the camera ring still. */
    private fun settle() {
        ObjectAnimator.ofFloat(card, View.TRANSLATION_Y, 0f).setDuration(FOLD_MS).start()
    }

    /** Goes at once, without folding. */
    fun dismissNow() {
        if (removed) return
        closing = true
        card.cancelSweep()
        hideIme()
        remove()
    }

    private fun remove() {
        if (removed) return
        removed = true
        card.removeCallbacks(frame)
        repository.coverCard(key, false)
        setTicking(false)
        repository.removeListener(this)
        root.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(back)
        if (root.isAttachedToWindow) windowManager.removeViewImmediate(root)
        content.onClose()
        repository.closedCard(key, acted)
        if (current === this) current = null
    }

    private fun hideIme() {
        if (!root.isAttachedToWindow) return
        context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun setTicking(on: Boolean) {
        if (on == ticking) return
        ticking = on
        if (on) repository.tick.add(second) else repository.tick.remove(second)
    }

    /** One frame of the grow or fold: the clip runs from the pill to the card, the content scales in. */
    private fun step() {
        if (removed) return
        val now = SystemClock.uptimeMillis()
        val moving = reveal.update(now)
        val p = reveal.value
        if (closing && (p <= 0.01f || !moving && reveal.target == 0f)) {
            remove()
            return
        }
        // Back to nearly the pill: it shows again a moment before the card goes, so there is no
        // frame with neither.
        if (closing && p <= UNCOVER_AT) repository.coverCard(key, false)
        card.reveal = p
        val body = card.getChildAt(0)
        if (body != null) {
            val k = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f)
            body.alpha = k
            body.pivotX = body.width / 2f
            body.pivotY = 0f
            body.scaleX = 0.92f + 0.08f * p.coerceAtMost(1f)
            body.scaleY = body.scaleX
        }
        if (moving) card.postOnAnimation(frame)
    }

    private fun dp(v: Float) = (v * density).toInt()

    /** The full screen behind the card: a tap here closes it, and Back does too. */
    private inner class Root : FrameLayout(context) {
        init {
            setOnClickListener { close() }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) close()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    /** The card: black or glass, rimmed, clipped to the shape that grows out of the pill. */
    private inner class Card : FrameLayout(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
        /** The glass behind the card, made once it is in its window. */
        private var blur: BackgroundBlurDrawable? = null
        private val shape = RectF()
        private var radius = 0f
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downY = 0f
        private var dragging = false
        private var velocity: VelocityTracker? = null
        private var sweep: EdgeSweep? = null
        private var sweepProgress = 1f
        private var sweepAnimator: ValueAnimator? = null

        var reveal = 0f
            set(value) {
                field = value
                layoutShape()
                invalidateOutline()
                invalidate()
            }

        init {
            setWillNotDraw(false)
            isClickable = true
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(shape.left.toInt(), shape.top.toInt(), shape.right.toInt(),
                        shape.bottom.toInt(), radius)
                }
            }
        }

        /** Glass is behind the card. */
        val onGlass: Boolean
            get() = blur != null

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (!glass || blur != null) return
            blur = viewRootImpl?.createBackgroundBlurDrawable()?.also {
                repository.glass.dressCard(it, reveal)
                it.setCornerRadius(radius)
                // Not while the card waits at alpha 0 to learn its size: from the grow on.
                it.setVisible(false, false)
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            cancelSweep()
            blur?.setVisible(false, false)
            blur = null
        }

        fun triggerSweep() {
            if (!isAttachedToWindow || closing || !repository.settings.sweepGlow) return
            val oldAnim = sweepAnimator
            sweepAnimator = null
            oldAnim?.cancel()
            if (sweep == null) sweep = EdgeSweep()
            sweepProgress = 0f
            sweepAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = EdgeSweep.DURATION_MS
                interpolator = null
                addUpdateListener {
                    sweepProgress = it.animatedValue as Float
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (sweepAnimator === animation) {
                            sweepAnimator = null
                            sweepProgress = 1f
                            invalidate()
                        }
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        if (sweepAnimator === animation) {
                            sweepAnimator = null
                            sweepProgress = 1f
                        }
                    }
                })
                start()
            }
            invalidate()
        }

        fun cancelSweep() {
            val anim = sweepAnimator
            val wasSweeping = sweepProgress >= 0f && sweepProgress < 1f
            sweepAnimator = null
            sweepProgress = 1f
            anim?.cancel()
            if (wasSweeping) invalidate()
        }

        /** The glass shows from the grow's first frame. */
        fun showGlass() {
            blur?.setVisible(true, false)
        }

        fun dropGlass() {
            val b = blur ?: return
            b.setVisible(false, false)
            blur = null
            invalidate()
        }

        override fun setTranslationY(translationY: Float) {
            super.setTranslationY(translationY)
            // The ring around the camera is drawn against the drag, so it stays on the camera.
            if (blur != null && !well.isEmpty) invalidate()
        }

        // Runs from the grow's frame callback and layout, before the frame is drawn: the glass's
        // corners reach SurfaceFlinger with the same frame.
        private fun layoutShape() {
            val p = reveal.coerceAtLeast(0f)
            val sx = from.left - left
            val sy = from.top - top
            shape.set(sx + (0f - sx) * p, sy + (0f - sy) * p,
                from.right - left + (width - (from.right - left)) * p,
                from.bottom - top + (height - (from.bottom - top)) * p)
            radius = from.height() / 2f + (CORNER * density - from.height() / 2f) * p.coerceAtMost(1f)
            blur?.let {
                it.setCornerRadius(radius)
                repository.glass.dressCard(it, p)
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            layoutShape()
            invalidateOutline()
        }

        override fun onDraw(canvas: Canvas) {
            val b = blur
            if (b != null) {
                b.setBounds(shape.left.roundToInt(), shape.top.roundToInt(), shape.right.roundToInt(),
                    shape.bottom.roundToInt())
                b.draw(canvas)
                // The camera sits in a black ring, as on the pill, where the camera is however
                // far the card is dragged.
                if (!well.isEmpty) {
                    val r = well.height() / 2f
                    val dy = translationY
                    canvas.drawRoundRect(well.left - left, well.top - top - dy, well.right - left,
                        well.bottom - top - dy, r, r, fill)
                }
            } else {
                canvas.drawRoundRect(shape, radius, radius, fill)
            }
            if (Color.alpha(rim) > 0 && !(rimmed && b != null)) {
                stroke.color = rim
                val inset = stroke.strokeWidth / 2f
                canvas.drawRoundRect(shape.left + inset, shape.top + inset, shape.right - inset,
                    shape.bottom - inset, radius - inset, radius - inset, stroke)
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (sweepProgress >= 0f && sweepProgress < 1f && canvas.isHardwareAccelerated) {
                val s = sweep ?: return
                val alpha = ((reveal - 0.35f) / 0.65f).coerceIn(0f, 1f)
                if (alpha > 0f) {
                    s.setProgress(sweepProgress, alpha)
                    s.draw(canvas, shape, radius, capsule = false)
                }
            }
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> if (downY - e.rawY > slop) dragging = true
            }
            return dragging
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val tracker = velocity ?: VelocityTracker.obtain().also { velocity = it }
            tracker.addMovement(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = e.rawY
                MotionEvent.ACTION_MOVE -> {
                    if (downY - e.rawY > slop) dragging = true
                    if (dragging) translationY = min(0f, e.rawY - downY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tracker.computeCurrentVelocity(1000)
                    val fling = tracker.yVelocity < -FLING_DP * density
                    tracker.recycle()
                    velocity = null
                    if (dragging && e.actionMasked == MotionEvent.ACTION_UP &&
                        (fling || -translationY > SWIPE_DP * density)) {
                        close()
                    } else if (dragging) {
                        settle()
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        performClick()
                    }
                    dragging = false
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    /** The card's picture for [item] at card size; null now and [onLoaded] later while it decodes. */
    fun cardImage(item: IslandItem, onLoaded: (android.graphics.Bitmap?) -> Unit) =
        repository.cardImage(item) { if (!removed) onLoaded(it) }

    companion object {
        /** The open card, if any; there is one at most. */
        var current: IslandCardWindow? = null
            private set

        /** Picks each card's content by its item. */
        @JvmStatic
        var contentFactory: (IslandItem) -> Content = IslandCards::content

        /**
         * Opens [item]'s card growing out of [from], the pill or bubble in screen pixels, with
         * the pill's [rim] and, on glass, the black ring around the camera at [well]; any other
         * card goes first. Null if the window could not be added.
         */
        fun open(
            context: Context,
            repository: IslandRepository,
            item: IslandItem,
            from: RectF,
            rim: Int,
            focusable: Boolean = true,
            well: RectF = RectF(),
        ): IslandCardWindow? {
            current?.dismissNow()
            val card = IslandCardWindow(context, repository, item, RectF(from), rim, focusable, RectF(well))
            if (!card.show()) return null
            current = card
            return card
        }

        /** Folds the open card away. */
        fun close() {
            current?.close()
        }

        /** Removes the open card at once: the screen locked or the shade opened. */
        fun dismiss() {
            current?.dismissNow()
        }

        private const val SIDE = 10f
        private const val TOP = 6f
        private const val CORNER = 34f
        private const val SWIPE_DP = 48f
        private const val FLING_DP = 1000f
        private const val FOLD_MS = 200L
        /** How far into its fold the card gives the pill back. */
        private const val UNCOVER_AT = 0.08f
        /** About a 280 ms grow, barely overshooting. */
        private const val REVEAL_STIFFNESS = 300f
        private const val REVEAL_DAMPING = 0.86f
    }
}
