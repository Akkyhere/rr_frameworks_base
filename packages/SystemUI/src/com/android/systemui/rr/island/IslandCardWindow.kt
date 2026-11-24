/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.android.systemui.rr.island.render.IslandSpring
import kotlin.math.max
import kotlin.math.min

/**
 * The card a held pill grows into: a status bar panel window added when it opens and removed
 * when it closes, black with the pill's rim and the camera inside its top edge. It folds back
 * into the pill on a tap outside, a swipe up or Back. What it holds comes from [Content]:
 * [GenericContent] until the cards for each kind replace it through [contentFactory].
 */
class IslandCardWindow private constructor(
    private val context: Context,
    private val repository: IslandRepository,
    item: IslandItem,
    /** The pill or bubble it grows out of, in screen pixels. */
    private val from: RectF,
    /** The rim colour, as the pill draws it. */
    private val rim: Int,
) : IslandRepository.Listener {

    /**
     * What a card shows. [create] builds the views once, [update] rebinds them when the item
     * changes, [tick] runs once a second while the item has a chronometer.
     */
    abstract class Content {
        /** The card this content is in. */
        lateinit var window: IslandCardWindow
            internal set

        abstract fun create(parent: ViewGroup, item: IslandItem): View

        abstract fun update(item: IslandItem)

        open fun tick() {}

        open fun onClose() {}
    }

    val key = item.key
    var item = item
        private set

    private val density = context.resources.displayMetrics.density
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val root = Root()
    private val card = Card()
    private val content = contentFactory(item).also { it.window = this }
    private val reveal = IslandSpring(REVEAL_STIFFNESS, REVEAL_DAMPING, 0.002f)
    private val second = Runnable { content.tick() }
    private val frame = Runnable { step() }
    private var closing = false
    private var ticking = false
    private var removed = false
    private val back = OnBackInvokedCallback { close() }
    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_STATUS_BAR_SUB_PANEL,
        // Focusable so Back reaches it; ALT_FOCUSABLE_IM keeps the keyboard with the app until
        // a reply box asks for it with setImeFocusable.
        WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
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
        repository.openedCard(key)
        repository.addListener(this)
        setTicking(item.chronometerBase > 0L)
        card.alpha = 0f
        // Grow once the card knows its size.
        card.post {
            card.alpha = 1f
            reveal.snap(0f)
            reveal.animateTo(1f, SystemClock.uptimeMillis())
            step()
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
        item = now
        setTicking(now.chronometerBase > 0L)
        content.update(now)
    }

    /** Lets a reply box take the keyboard, or gives it back to the app. */
    fun setImeFocusable(focusable: Boolean) {
        val flags = if (focusable) lp.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()
            else lp.flags or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        if (flags == lp.flags || !root.isAttachedToWindow) return
        lp.flags = flags
        windowManager.updateViewLayout(root, lp)
    }

    /** Runs a button through the island, closing the card when it opens an activity. */
    fun perform(action: IslandAction) {
        repository.perform(action)
        if (action.intent?.isActivity == true) dismissNow()
    }

    /** Opens the item's app and folds the card away. */
    fun openItem() {
        repository.open(item)
        dismissNow()
    }

    /** Folds back into the pill, then goes. */
    fun close() {
        if (closing || removed) return
        closing = true
        hideIme()
        reveal.animateTo(0f, SystemClock.uptimeMillis())
        if (card.translationY != 0f) card.animate().translationY(0f).setDuration(FOLD_MS).start()
        step()
    }

    /** Goes at once, without folding. */
    fun dismissNow() {
        if (removed) return
        closing = true
        hideIme()
        remove()
    }

    private fun remove() {
        if (removed) return
        removed = true
        card.removeCallbacks(frame)
        setTicking(false)
        repository.removeListener(this)
        root.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(back)
        if (root.isAttachedToWindow) windowManager.removeViewImmediate(root)
        content.onClose()
        repository.closedCard(key)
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

    /** The card: black, rimmed, clipped to the shape that grows out of the pill. */
    private inner class Card : FrameLayout(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
        private val shape = RectF()
        private var radius = 0f
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downY = 0f
        private var dragging = false
        private var velocity: VelocityTracker? = null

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

        private fun layoutShape() {
            val p = reveal.coerceAtLeast(0f)
            val sx = from.left - left
            val sy = from.top - top
            shape.set(sx + (0f - sx) * p, sy + (0f - sy) * p,
                from.right - left + (width - (from.right - left)) * p,
                from.bottom - top + (height - (from.bottom - top)) * p)
            radius = from.height() / 2f + (CORNER * density - from.height() / 2f) * p.coerceAtMost(1f)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            layoutShape()
            invalidateOutline()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRoundRect(shape, radius, radius, fill)
            if (Color.alpha(rim) > 0) {
                stroke.color = rim
                val inset = stroke.strokeWidth / 2f
                canvas.drawRoundRect(shape.left + inset, shape.top + inset, shape.right - inset,
                    shape.bottom - inset, radius - inset, radius - inset, stroke)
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
                        animate().translationY(0f).setDuration(FOLD_MS).start()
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

    /**
     * Any item's card until each kind gets its own: its picture, title and line, a progress bar
     * when it has one, and up to three of its buttons. A tap on the card opens the app.
     */
    open class GenericContent : Content() {
        private lateinit var icon: ImageView
        private lateinit var title: TextView
        private lateinit var text: TextView
        private lateinit var bar: Bar
        private lateinit var buttons: LinearLayout
        private var item: IslandItem? = null
        private var density = 1f

        override fun create(parent: ViewGroup, item: IslandItem): View {
            val c = parent.context
            density = c.resources.displayMetrics.density
            val column = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22f), dp(40f), dp(22f), dp(20f))
                setOnClickListener { window.openItem() }
            }
            val row = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
            icon = ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(52f), dp(52f)))
            val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            title = label(c, 17f, Typeface.create(Typeface.DEFAULT, 700, false), TITLE)
            text = label(c, 14f, Typeface.DEFAULT, MUTED)
            texts.addView(title)
            texts.addView(text)
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14f) })
            column.addView(row)
            bar = Bar(c)
            column.addView(bar, LinearLayout.LayoutParams(-1, dp(6f)).apply { topMargin = dp(16f) })
            buttons = LinearLayout(c)
            column.addView(buttons, LinearLayout.LayoutParams(-1, dp(48f)).apply { topMargin = dp(16f) })
            bind(item)
            return column
        }

        override fun update(item: IslandItem) = bind(item)

        override fun tick() {
            item?.let { bindText(it) }
        }

        private fun bind(item: IslandItem) {
            val old = this.item
            this.item = item
            bindText(item)
            if (old == null || old.photo !== item.photo || old.art !== item.art || old.appIcon !== item.appIcon) {
                bindIcon(item)
            }
            val progress = when (item.kind) {
                IslandKind.TIMER, IslandKind.FLASHLIGHT -> item.ring()
                IslandKind.LIVE, IslandKind.NAVIGATION -> item.live?.progress ?: item.progress
                else -> item.progress
            }
            bar.visibility = if (progress >= 0f) View.VISIBLE else View.GONE
            bar.set(progress, item.color)
            bindButtons(item)
        }

        private fun bindText(item: IslandItem) {
            val score = item.score
            title.text = if (score != null) {
                "${score.team1} ${score.score1} – ${score.score2} ${score.team2}"
            } else {
                item.title
            }
            val clock = item.chronometer().takeIf { it >= 0L }?.let { IslandItem.formatDuration(it) }
            val line = listOfNotNull(item.text?.takeIf { it.isNotEmpty() } ?: item.shortText, clock)
            text.text = line.joinToString(" · ")
            text.visibility = if (line.isEmpty()) View.GONE else View.VISIBLE
        }

        private fun bindIcon(item: IslandItem) {
            val round = item.kind == IslandKind.CALL || item.kind == IslandKind.INCOMING_CALL ||
                item.kind == IslandKind.MESSAGE
            val radius = if (round) dp(26f).toFloat() else dp(14f).toFloat()
            icon.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            icon.imageTintList = null
            icon.background = null
            val cached = window.cardImage(item) { bitmap ->
                if (bitmap != null && this.item?.key == item.key) icon.setImageBitmap(bitmap)
            }
            val app = item.appIcon?.constantState?.newDrawable()
            when {
                cached != null -> icon.setImageBitmap(cached)
                item.photo != null -> icon.setImageBitmap(item.photo)
                item.art != null -> icon.setImageBitmap(item.art)
                app != null -> icon.setImageDrawable(app)
                else -> {
                    icon.setImageDrawable(item.icon?.constantState?.newDrawable()?.mutate())
                    icon.imageTintList = ColorStateList.valueOf(item.color)
                    icon.scaleType = ImageView.ScaleType.CENTER_INSIDE
                    icon.setPadding(dp(13f), dp(13f), dp(13f), dp(13f))
                    icon.background = GradientDrawable().apply { setColor(TILE) }
                    return
                }
            }
            icon.scaleType = ImageView.ScaleType.CENTER_CROP
            icon.setPadding(0, 0, 0, 0)
        }

        private fun bindButtons(item: IslandItem) {
            val list = when (item.kind) {
                IslandKind.INCOMING_CALL -> listOfNotNull(item.decline?.let { it to DECLINE },
                    item.answer?.let { it to ANSWER })
                IslandKind.CALL -> item.callButtons.take(2).map { it to BUTTON } +
                    listOfNotNull(item.hangUp?.let { it to DECLINE })
                else -> item.actions.take(3).map { it to BUTTON }
            }
            buttons.removeAllViews()
            buttons.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
            val c = buttons.context
            list.forEachIndexed { i, (action, color) ->
                val b = label(c, 14f, Typeface.create(Typeface.DEFAULT, 600, false), Color.WHITE).apply {
                    text = action.title
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        cornerRadius = dp(24f).toFloat()
                        setColor(color)
                    }
                    setOnClickListener { window.perform(action) }
                }
                buttons.addView(b, LinearLayout.LayoutParams(0, -1, 1f).apply {
                    if (i > 0) marginStart = dp(10f)
                })
            }
        }

        private fun label(c: Context, sp: Float, face: Typeface, color: Int) = TextView(c).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = face
            setTextColor(color)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        private fun dp(v: Float) = (v * density).toInt()

        /** A thin rounded progress bar in the item's colour. */
        private class Bar(c: Context) : View(c) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            private var value = 0f
            private var color = Color.WHITE

            fun set(value: Float, color: Int) {
                if (this.value == value && this.color == color) return
                this.value = value
                this.color = color
                invalidate()
            }

            override fun onDraw(canvas: Canvas) {
                val r = height / 2f
                paint.color = TRACK
                canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
                paint.color = color
                val w = max(height.toFloat(), width * value.coerceIn(0f, 1f))
                canvas.drawRoundRect(0f, 0f, w, height.toFloat(), r, r, paint)
            }
        }
    }

    /** The card's picture for [item] at card size; null now and [onLoaded] later while it decodes. */
    fun cardImage(item: IslandItem, onLoaded: (android.graphics.Bitmap?) -> Unit) =
        repository.cardImage(item) { if (!removed) onLoaded(it) }

    companion object {
        /** The open card, if any; there is one at most. */
        var current: IslandCardWindow? = null
            private set

        /** Picks each card's content by its item; the cards for each kind plug in here. */
        @JvmStatic
        var contentFactory: (IslandItem) -> Content = { GenericContent() }

        /**
         * Opens [item]'s card growing out of [from], the pill or bubble in screen pixels, with
         * the pill's [rim]; any other card goes first. Null if the window could not be added.
         */
        fun open(context: Context, repository: IslandRepository, item: IslandItem, from: RectF, rim: Int): IslandCardWindow? {
            current?.dismissNow()
            val card = IslandCardWindow(context, repository, item, RectF(from), rim)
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
        /** About a 280 ms grow, barely overshooting. */
        private const val REVEAL_STIFFNESS = 300f
        private const val REVEAL_DAMPING = 0.86f
        private const val TITLE = 0xFFF4E9EB.toInt()
        private const val MUTED = 0xFFA8969A.toInt()
        private const val TILE = 0xFF1F1A1C.toInt()
        private const val TRACK = 0xFF2A2224.toInt()
        private const val BUTTON = 0xFF2A2224.toInt()
        private const val DECLINE = 0xFFE5484D.toInt()
        private const val ANSWER = 0xFF22A06B.toInt()
    }
}
