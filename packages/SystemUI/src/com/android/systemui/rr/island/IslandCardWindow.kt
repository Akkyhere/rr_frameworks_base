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
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.AbsSeekBar
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.rr.island.render.EdgeSweep
import com.android.systemui.rr.island.render.IslandDismiss
import com.android.systemui.rr.island.render.IslandGlyphs
import com.android.systemui.rr.island.render.IslandRenderer
import com.android.systemui.rr.island.render.IslandSpring
import com.android.systemui.rr.island.render.IslandTint
import com.android.systemui.rr.island.render.PrismRim
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * The card a tapped pill grows into: a status bar panel window added when it opens and removed
 * when it closes, black with the pill's rim and the camera inside its top edge, or glass when
 * the pill is. Swiping horizontally cycles through all active island items on a spring; a tap
 * outside, a swipe up or Back folds it back into the island.
 */
class IslandCardWindow private constructor(
    private val context: Context,
    internal val repository: IslandRepository,
    item: IslandItem,
    /** The pill or bubble it grows out of, in screen pixels. */
    from: RectF,
    /** The rim colour, as the pill draws it. */
    rim: Int,
    /** Takes focus, so Back reaches it; a card that opens by itself leaves focus with the app. */
    private val focusable: Boolean,
    /** The black ring glass keeps around the camera, in screen pixels; empty without a hole. */
    private val well: RectF,
    private val cutoutBottom: Float,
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

        open fun onGlassChanged(view: View, onGlass: Boolean) {}

        open fun onTextColorsChanged() {}

        open fun onClose() {}
    }

    var key: String = item.key
        private set
    var item: IslandItem = item
        private set

    private val from = RectF(from)
    private var baseRim = rim
    private var rim = rim
    private val tint = IslandTint()
    private val density = context.resources.displayMetrics.density
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val initialGlass = repository.glass.live
    private var rimmed = initialGlass && repository.glass.rimmed
    private var appliedSurface = repository.settings.surface
    private var appliedLayout = layout()
    private val sessionKeys = LinkedHashSet<String>().apply { add(item.key) }
    private var items: List<IslandItem> = buildItemList(repository.state.items, item)
    private var pageIndex: Int = items.indexOfFirst { it.key == item.key }.coerceAtLeast(0)

    private val root = Root()
    private val card = Card()
    private val chrome = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val stage = PagerStage()
    private val dots = PageDots()
    private var content: Content = contentFactory(item).also { it.window = this }
    private lateinit var activeView: View

    private var incomingItem: IslandItem? = null
    private var incomingContent: Content? = null
    private var incomingView: View? = null
    private var incomingDir = 0
    private var incomingRim = 0
    private var pageOffsetPx = 0f
    private val pageHolder = FloatValueHolder(0f)
    private var pageSpring: SpringAnimation? = null
    private var springCommitting = false
    private var horizMode = HORIZ_NONE
    private var cardDismissPx = 0f
    private var dismissThresholdFraction = DISMISS_COMMIT_FRACTION
    private val dismissHolder = FloatValueHolder(0f)
    private var dismissSpring: SpringAnimation? = null
    private var dismissThrowing = false
    private var dismissArmed = false
    private var suppressDismissClose = false
    private var pendingDismissKey: String? = null
    private val leave = IslandDismiss(density)
    private var leaveStyle = IslandDismiss.THROW
    private var leaving: ValueAnimator? = null
    /** 0..1 while the camera closes behind the card it took. */
    private var gulp = -1f

    private val reveal = IslandSpring(REVEAL_STIFFNESS, REVEAL_DAMPING, 0.002f)
    private val second = Runnable { content.tick() }
    private val frame = Runnable { step() }
    private val autoCollapse = Runnable { close() }
    private var shown = false
    private var closing = false
    private var ticking = false
    /** The window is in the window manager; the root only attaches at its first frame. */
    private var added = false
    private var removed = false
    private var acted = false
    private var imeActive = false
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
        IslandCard.syncTheme(
            context,
            initialGlass,
            repository.settings.surface,
            repository.settings.cardDensity,
        )
        tint.show(tintOf(item), 0L, atOnce = true)
        dye()
        activeView = content.create(stage, item)
        stage.addView(activeView, FrameLayout.LayoutParams(-1, -2))
        chrome.addView(stage, LinearLayout.LayoutParams(-1, -2))
        chrome.addView(dots, LinearLayout.LayoutParams(-1, dp(DOTS_HEIGHT)))
        syncDots()
        card.addView(chrome, FrameLayout.LayoutParams(-1, -2))
        root.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            leftMargin = dp(SIDE)
            rightMargin = dp(SIDE)
            topMargin = dp(TOP)
        })
        try {
            windowManager.addView(root, lp)
        } catch (e: RuntimeException) {
            content.onClose()
            return false
        }
        added = true
        shown = true
        repository.openedCard(key)
        repository.addListener(this)
        // The listener runs at once and closes the card if its item is already gone.
        if (removed) return false
        setTicking(content.ticks(item))
        card.alpha = 0f
        // Grow once the card knows its size.
        card.post {
            if (removed) return@post
            card.alpha = 1f
            card.showGlass()
            if (card.onGlass != IslandCard.onGlass) propagateGlass(card.onGlass)
            // Glass shows the pill under it: the pill steps out while its card is up.
            if (card.onGlass) repository.coverCard(key, true)
            reveal.snap(0f)
            reveal.animateTo(1f, SystemClock.uptimeMillis(), repository.settings.feel)
            step()
            if (!removed) {
                if (!focusable) {
                    root.viewTreeObserver.registerFrameCommitCallback(drawn)
                    if (repository.settings.sweepsOn(IslandSettings.SWEEP_EVENT_CARD) ||
                        repository.settings.sweepsOn(IslandSettings.SWEEP_EVENT_ALERTS)) {
                        card.triggerSweep()
                    }
                } else if (repository.settings.sweepsOn(IslandSettings.SWEEP_EVENT_CARD)) {
                    card.triggerSweep()
                }
            }
            scheduleAutoCollapse()
        }
        return true
    }

    override fun onIslandChanged(state: IslandState) {
        if (closing || removed || dismissThrowing) return
        if (suppressDismissClose) {
            items = state.items
            return
        }
        val list = state.items
        if (list.isEmpty()) {
            close()
            return
        }
        val now = list.firstOrNull { it.key == key }
        if (now == null) {
            if ((!acted || repository.settings.keepExpanded) && items.size > 1) {
                items = list
                val nextIdx = pageIndex.coerceIn(0, list.lastIndex)
                switchPageImmediate(list[nextIdx], nextIdx)
            } else {
                close()
            }
            return
        }
        items = list
        pageIndex = items.indexOfFirst { it.key == key }.coerceAtLeast(0)
        val inc = incomingItem
        if (inc != null) {
            val incNow = list.firstOrNull { it.key == inc.key }
            if (incNow == null) {
                cancelPageSpring()
                discardIncomingPage()
                applyPageOffset(0f)
            } else if (incNow !== inc) {
                incomingItem = incNow
                incomingContent?.update(incNow)
            }
        }
        if (now !== item) {
            val sweepChange = shouldSweepUpdate(item, now)
            item = now
            content.update(now)
            setTicking(content.ticks(now))
            refreshAnchor(now)
            val sweepEvent = if (now.kind == IslandKind.MUSIC || now.kind == IslandKind.NOW_PLAYING) {
                IslandSettings.SWEEP_EVENT_TRACK
            } else {
                IslandSettings.SWEEP_EVENT_ALERTS
            }
            if (sweepChange && repository.settings.sweepsOn(sweepEvent)) card.triggerSweep()
        }
        syncDots()
    }

    override fun onTextColorsChanged() {
        if (removed || closing) return
        content.onTextColorsChanged()
        incomingContent?.onTextColorsChanged()
    }

    override fun onConditionsChanged() {
        if (closing || removed) return
        if (repository.glass.live) restoreGlass() else dropGlass()
        syncTheme()
        refreshAnchor(item)
        if (repository.settings.cardSwipe == IslandSettings.CARD_SWIPE_DISMISS &&
            (incomingView != null || pageOffsetPx != 0f)) {
            cancelPageSpring()
            discardIncomingPage()
            applyPageOffset(0f)
        }
        syncDots()
        scheduleAutoCollapse()
    }

    private fun shouldSweepUpdate(old: IslandItem, now: IslandItem): Boolean = when (now.kind) {
        IslandKind.MUSIC, IslandKind.NOW_PLAYING ->
            old.title.toString() != now.title.toString() ||
                old.text?.toString() != now.text?.toString()
        IslandKind.MESSAGE -> old.at != now.at
        IslandKind.SCORE -> now.goal != null && now.goal !== old.goal
        else -> false
    }

    private fun buildItemList(stateItems: List<IslandItem>, seed: IslandItem): List<IslandItem> =
        if (stateItems.any { it.key == seed.key }) stateItems else listOf(seed) + stateItems

    /** What [item]'s card takes of its cover, for [IslandTint]; 0 for nothing. */
    fun tintOf(item: IslandItem?): Int = with(repository.settings) {
        if (albumTint && surface != IslandSettings.SURFACE_AMOLED) item?.deep ?: 0 else 0
    }

    /** Gives the card its colour now: between two covers, or two pages. */
    private fun dye() {
        val page = if (incomingView == null) 0f else (abs(pageOffsetPx) / pageSpan()).coerceIn(0f, 1f)
        card.tint = if (page == 0f) tint.color else IslandTint.mix(tint.color, tintOf(incomingItem), page)
    }

    private fun refreshAnchor(target: IslandItem) {
        if (tint.show(tintOf(target), SystemClock.uptimeMillis()) && shown) step()
        val nextRim = IslandView.anchorFor(target, from)
        if (nextRim != null) {
            baseRim = nextRim
            if (incomingView == null) {
                rim = nextRim
                card.invalidate()
            }
        }
    }

    private fun syncDots() {
        val showDots = items.size > 1
        if (dots.visibility != (if (showDots) View.VISIBLE else View.GONE)) {
            dots.visibility = if (showDots) View.VISIBLE else View.GONE
        }
        if (showDots && incomingView == null) {
            dots.setActive(pageIndex, items.size, item.color)
        }
    }

    /** Asks [Content.ticks] again, for content whose clock moves on its own: music's position. */
    fun updateTicking() {
        if (shown && !closing && !removed) setTicking(content.ticks(item))
    }

    /** Lets a reply box take the keyboard, or gives it back to the app. */
    fun setImeFocusable(focusable: Boolean) {
        imeActive = focusable
        if (focusable) cancelAutoCollapse() else scheduleAutoCollapse()
        val bits = WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val flags = if (focusable) lp.flags and bits.inv() else (lp.flags and bits.inv()) or focusFlags
        if (flags == lp.flags || !root.isAttachedToWindow) return
        lp.flags = flags
        windowManager.updateViewLayout(root, lp)
    }

    private fun scheduleAutoCollapse() {
        card.removeCallbacks(autoCollapse)
        if (!shown || closing || removed || repository.settings.keepExpanded) return
        val sec = repository.settings.cardTimeoutSec
        if (sec <= 0 || imeActive || card.isInteracting() || card.findFocus() is EditText) return
        card.postDelayed(autoCollapse, sec * 1000L)
    }

    private fun cancelAutoCollapse() {
        card.removeCallbacks(autoCollapse)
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
    fun close() {
        if (closing || removed) return
        closing = true
        flushPendingDismiss()
        cancelAutoCollapse()
        cancelPageSpring()
        cancelDismissSpring()
        discardIncomingPage()
        applyPageOffset(0f)
        if (cardDismissPx != 0f || !leave.resting) applyCardDismissOffset(0f)
        card.cancelSweep()
        hideIme()
        refreshAnchor(item)
        reveal.animateTo(0f, SystemClock.uptimeMillis(), repository.settings.feel)
        if (card.translationY != 0f) settle()
        step()
    }

    /** Leaves glass for the black card: blur went off (Battery Saver, heat) while it's open. */
    fun dropGlass() {
        val dropped = card.dropGlass()
        if (dropped || IslandCard.onGlass) propagateGlass(false)
    }

    /** Restores glass on the open card when system blur becomes available again. */
    fun restoreGlass() {
        if (closing || removed || !repository.glass.live) return
        if (card.restoreGlass() && !IslandCard.onGlass) propagateGlass(true)
    }

    private fun propagateGlass(onGlass: Boolean) {
        IslandCard.syncTheme(
            context,
            onGlass,
            repository.settings.surface,
            repository.settings.cardDensity,
        )
        rimmed = onGlass && repository.glass.rimmed
        if (shown) repository.coverCard(key, onGlass && !closing)
        if (::activeView.isInitialized) content.onGlassChanged(activeView, onGlass)
        val incView = incomingView
        if (incView != null) incomingContent?.onGlassChanged(incView, onGlass)
        card.invalidate()
    }

    /** What a card is built from; it's built again when any of it changes. */
    private fun layout(): List<Any> = with(repository.settings) {
        val spectrum = if (repository.cardSpectrum) listOf(spectrumStyle, spectrumColor) else emptyList()
        listOf(cardDensity, cardApp, queue) + spectrum
    }

    /** Syncs surface tint, rim glow strength, and card layout on an open card. */
    fun syncTheme() {
        if (closing || removed) return
        val nextSurface = repository.settings.surface
        val nextLayout = layout()
        val surfaceChanged = nextSurface != appliedSurface
        val layoutChanged = nextLayout != appliedLayout
        appliedSurface = nextSurface
        appliedLayout = nextLayout
        rimmed = card.onGlass && repository.glass.rimmed
        IslandCard.syncTheme(context, card.onGlass, nextSurface, repository.settings.cardDensity)
        if (layoutChanged && ::activeView.isInitialized && !dismissThrowing) {
            switchPageImmediate(item, pageIndex)
            return
        }
        if (surfaceChanged) {
            if (::activeView.isInitialized) content.onGlassChanged(activeView, card.onGlass)
            val incView = incomingView
            if (incView != null) incomingContent?.onGlassChanged(incView, card.onGlass)
        }
        card.invalidate()
    }

    /** The card slides back from a drag, through setTranslationY, which keeps the camera ring still. */
    private fun settle() {
        ObjectAnimator.ofFloat(card, View.TRANSLATION_Y, 0f).setDuration(FOLD_MS).start()
    }

    /** Goes at once, without folding. */
    fun dismissNow() {
        if (removed) return
        closing = true
        flushPendingDismiss()
        cancelAutoCollapse()
        cancelPageSpring()
        cancelDismissSpring()
        card.cancelSweep()
        hideIme()
        remove()
    }

    private fun remove() {
        if (removed) return
        removed = true
        flushPendingDismiss()
        cancelAutoCollapse()
        cancelPageSpring()
        cancelDismissSpring()
        card.removeCallbacks(frame)
        repository.coverCard(key, false)
        setTicking(false)
        repository.removeListener(this)
        root.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(back)
        // Even before its first frame: a full-screen card left behind takes every touch.
        if (added) {
            added = false
            windowManager.removeViewImmediate(root)
        }
        discardIncomingPage()
        content.onClose()
        val closedActive = key
        for (k in sessionKeys) {
            repository.closedCard(k, acted && k == closedActive)
        }
        sessionKeys.clear()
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
        val dyeing = tint.update(now)
        val p = reveal.value
        if (closing && (p <= 0.01f || !moving && reveal.target == 0f)) {
            remove()
            return
        }
        // Back to nearly the pill: it shows again a moment before the card goes, so there is no
        // frame with neither.
        if (closing && p <= UNCOVER_AT) repository.coverCard(key, false)
        dye()
        card.reveal = p
        placeBody()
        card.removeCallbacks(frame)
        if (moving || dyeing) card.postOnAnimation(frame)
    }

    /** What's inside: it fades and scales in as the card grows, and goes along as the card leaves. */
    private fun placeBody() {
        val p = reveal.value
        val grown = 0.92f + 0.08f * p.coerceAtMost(1f)
        val inside = upright && !leave.resting
        val spun = inside && leave.style == IslandDismiss.VORTEX
        chrome.alpha = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f) * leave.inner
        chrome.pivotX = chrome.width / 2f
        chrome.pivotY = if (spun) chrome.height / 2f else 0f
        chrome.scaleX = if (inside) grown * card.fitX else grown
        chrome.scaleY = if (inside) grown * card.fitY else grown
        chrome.translationX = if (inside) card.fitLeft else 0f
        chrome.translationY = when {
            !inside -> 0f
            spun -> card.fitTop - (1f - card.fitY) * chrome.pivotY
            else -> card.fitTop
        }
        chrome.rotation = if (inside) leave.turn else 0f
    }

    // Horizontal card pager

    private fun pageSpan(): Float = max(1f, stage.width + PAGE_GAP_DP * density)

    private fun rubberBand(dx: Float, limit: Float): Float {
        if (limit <= 0f || dx == 0f) return 0f
        val maxPull = limit * 0.22f
        return sign(dx) * maxPull * (1f - 1f / (1f + abs(dx) / (limit * 0.55f)))
    }

    private fun prepareIncomingPage(dir: Int, wrap: Boolean = true) {
        if (items.size < 2 || dir == 0 || incomingDir == dir && incomingView != null) return
        val rawIdx = pageIndex + dir
        val nextIdx = if (wrap) {
            (rawIdx + items.size) % items.size
        } else if (rawIdx in items.indices) {
            rawIdx
        } else {
            return
        }
        discardIncomingPage()
        val nextItem = items[nextIdx]
        IslandCard.syncTheme(
            context,
            card.onGlass,
            repository.settings.surface,
            repository.settings.cardDensity,
        )
        val nextContent = contentFactory(nextItem).also { it.window = this }
        val nextView = nextContent.create(stage, nextItem)
        stage.addView(nextView, FrameLayout.LayoutParams(-1, -2))
        incomingDir = dir
        incomingItem = nextItem
        incomingContent = nextContent
        incomingView = nextView
        incomingRim = IslandView.anchorFor(nextItem, RectF()) ?: baseRim
    }

    private fun discardIncomingPage() {
        val v = incomingView
        val c = incomingContent
        incomingView = null
        incomingContent = null
        incomingItem = null
        incomingDir = 0
        if (v != null) stage.removeView(v)
        c?.onClose()
        rim = baseRim
        dye()
    }

    private fun commitIncomingPage() {
        val nextItem = incomingItem ?: return
        val nextContent = incomingContent ?: return
        val nextView = incomingView ?: return
        hideIme()
        setImeFocusable(false)
        setTicking(false)
        val oldView = activeView
        val oldContent = content
        content = nextContent
        activeView = nextView
        incomingItem = null
        incomingContent = null
        incomingView = null
        incomingDir = 0
        pageOffsetPx = 0f

        stage.removeView(oldView)
        oldContent.onClose()

        activeView.translationX = 0f
        activeView.alpha = 1f
        activeView.scaleX = 1f
        activeView.scaleY = 1f

        item = nextItem
        key = nextItem.key
        pageIndex = items.indexOfFirst { it.key == key }.coerceAtLeast(0)
        sessionKeys += key
        repository.openedCard(key)
        if (!focusable) repository.shownCard(key)
        tint.show(tintOf(item), SystemClock.uptimeMillis(), atOnce = true)
        dye()
        refreshAnchor(item)
        if (card.onGlass) repository.coverCard(key, true)
        setTicking(content.ticks(item))
        syncDots()
        stage.requestLayout()
        card.invalidate()
        scheduleAutoCollapse()
    }

    private fun switchPageImmediate(nextItem: IslandItem, nextIdx: Int) {
        cancelPageSpring()
        discardIncomingPage()
        hideIme()
        setImeFocusable(false)
        setTicking(false)
        IslandCard.syncTheme(
            context,
            card.onGlass,
            repository.settings.surface,
            repository.settings.cardDensity,
        )
        val nextContent = contentFactory(nextItem).also { it.window = this }
        val nextView = nextContent.create(stage, nextItem)
        val oldView = activeView
        val oldContent = content
        stage.addView(nextView, FrameLayout.LayoutParams(-1, -2))
        stage.removeView(oldView)
        oldContent.onClose()

        content = nextContent
        activeView = nextView
        item = nextItem
        key = nextItem.key
        pageIndex = nextIdx
        pageOffsetPx = 0f
        sessionKeys += key
        repository.openedCard(key)
        if (!focusable) repository.shownCard(key)
        refreshAnchor(item)
        if (card.onGlass) repository.coverCard(key, true)
        setTicking(content.ticks(item))
        syncDots()
        stage.requestLayout()
        card.invalidate()
        scheduleAutoCollapse()
    }

    private fun applyPageOffset(px: Float) {
        pageOffsetPx = px
        if (!::activeView.isInitialized) return
        val span = pageSpan()
        val progress = (abs(px) / span).coerceIn(0f, 1f)
        activeView.pivotX = stage.width / 2f
        activeView.pivotY = 0f
        activeView.translationX = px
        val inc = incomingView
        if (inc != null && incomingDir != 0) {
            activeView.alpha = 1f - 0.45f * progress
            val outScale = 1f - 0.04f * progress
            activeView.scaleX = outScale
            activeView.scaleY = outScale

            inc.pivotX = stage.width / 2f
            inc.pivotY = 0f
            inc.translationX = px + incomingDir * span
            inc.alpha = 0.55f + 0.45f * progress
            val inScale = 0.96f + 0.04f * progress
            inc.scaleX = inScale
            inc.scaleY = inScale

            rim = IslandRenderer.blend(baseRim, incomingRim, progress)
            val nextIdx = (pageIndex + incomingDir + items.size) % items.size
            dots.setTransition(pageIndex, nextIdx, items.size, progress, item.color,
                incomingItem?.color ?: item.color)
            if (activeView.measuredHeight != inc.measuredHeight) stage.requestLayout()
        } else {
            activeView.alpha = 1f
            activeView.scaleX = 1f
            activeView.scaleY = 1f
            rim = baseRim
        }
        dye()
        card.invalidate()
    }

    private fun applyCardDismissOffset(
        dx: Float,
        thresholdFraction: Float = dismissThresholdFraction,
    ) {
        cardDismissPx = dx
        dismissThresholdFraction = thresholdFraction
        val w = max(1f, card.width.toFloat())
        leave.drag(leaveStyle, dx, w, if (card.onGlass) GLASS_TILT_DEG else DISMISS_ROTATION_DEG,
            thrown = dismissThrowing)
        placeCard()
        if (!dismissThrowing) {
            val armedNow = dx != 0f && abs(dx) >= w * thresholdFraction
            if (armedNow != dismissArmed) {
                dismissArmed = armedNow
                if (armedNow) card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
        }
        root.invalidate()
    }

    /**
     * On glass the card itself stays upright, as SurfaceFlinger only blurs an upright rounded box:
     * its outline changes and what's inside turns. A solid card really turns, but the camera still
     * takes it upright.
     */
    private val upright: Boolean
        get() = card.onGlass || leave.style == IslandDismiss.CAMERA

    /** Puts the card and what's inside it where [leave] has them. */
    private fun placeCard() {
        val turns = !upright
        card.translationX = leave.dx
        if (dismissThrowing) card.translationY = leave.dy
        card.pivotX = card.width / 2f
        card.pivotY = if (leave.style == IslandDismiss.THROW) 0f else card.height * IslandDismiss.PIVOT_Y
        card.rotation = if (turns) leave.turn else 0f
        card.rotationY = if (turns) leave.flip else 0f
        card.scaleX = if (turns) leave.scaleX else 1f
        card.scaleY = if (turns) leave.scaleY else 1f
        card.reshape()
        placeBody()
        val alpha = if (turns) leave.solidAlpha() else leave.alpha
        card.alpha = alpha
        card.syncBlurAlpha(alpha)
    }

    private fun dragHorizontalTo(rawDx: Float) {
        if (cardDismissPx == 0f) leaveStyle = repository.settings.dismissStyle
        when (repository.settings.cardSwipe) {
            IslandSettings.CARD_SWIPE_DISMISS -> {
                horizMode = HORIZ_DISMISS
                if (incomingView != null || pageOffsetPx != 0f) {
                    discardIncomingPage()
                    applyPageOffset(0f)
                }
                applyCardDismissOffset(rawDx, DISMISS_COMMIT_FRACTION)
            }
            IslandSettings.CARD_SWIPE_PAGER -> {
                horizMode = HORIZ_PAGER
                if (cardDismissPx != 0f) applyCardDismissOffset(0f)
                if (items.size <= 1) {
                    discardIncomingPage()
                    applyPageOffset(rubberBand(rawDx, stage.width.toFloat()))
                    return
                }
                val span = pageSpan()
                val clamped = rawDx.coerceIn(-span, span)
                val dir = when {
                    clamped < 0f -> 1
                    clamped > 0f -> -1
                    else -> 0
                }
                if (dir != 0) prepareIncomingPage(dir, wrap = true) else discardIncomingPage()
                applyPageOffset(clamped)
            }
            else -> {
                if (items.size <= 1) {
                    horizMode = HORIZ_DISMISS
                    if (incomingView != null || pageOffsetPx != 0f) {
                        discardIncomingPage()
                        applyPageOffset(0f)
                    }
                    applyCardDismissOffset(rawDx, DISMISS_COMMIT_FRACTION)
                    return
                }
                val dir = when {
                    rawDx < 0f -> 1
                    rawDx > 0f -> -1
                    else -> 0
                }
                if (dir != 0 && (pageIndex + dir) in items.indices) {
                    horizMode = HORIZ_PAGER
                    if (cardDismissPx != 0f) applyCardDismissOffset(0f)
                    val span = pageSpan()
                    val clamped = rawDx.coerceIn(-span, span)
                    prepareIncomingPage(dir, wrap = false)
                    applyPageOffset(clamped)
                } else {
                    horizMode = HORIZ_DISMISS
                    if (incomingView != null || pageOffsetPx != 0f) {
                        discardIncomingPage()
                        applyPageOffset(0f)
                    }
                    applyCardDismissOffset(rawDx, EDGE_DISMISS_COMMIT_FRACTION)
                }
            }
        }
    }

    private fun releaseHorizontalDrag(vx: Float, canceled: Boolean) {
        val mode = horizMode
        horizMode = HORIZ_NONE
        dismissArmed = false
        if (mode == HORIZ_DISMISS || cardDismissPx != 0f) {
            val w = max(1f, card.width.toFloat())
            val dx = cardDismissPx
            val dirSign = if (dx != 0f) sign(dx) else sign(vx)
            val flingOut = dirSign != 0f && abs(vx) > DISMISS_FLING_DP * density && sign(vx) == dirSign
            val flingBack = dirSign != 0f && abs(vx) > DISMISS_FLING_DP * density && sign(vx) != dirSign
            val commit = !canceled && dirSign != 0f && !flingBack &&
                (flingOut || abs(dx) >= w * dismissThresholdFraction)
            if (commit) {
                commitCardDismiss(dirSign, vx)
            } else {
                animateDismissSpring(0f, vx)
            }
            return
        }
        releasePageDrag(vx, canceled)
    }

    private fun releasePageDrag(vx: Float, canceled: Boolean) {
        if (items.size <= 1 || incomingView == null || incomingDir == 0 || canceled) {
            animatePageSpring(0f, vx, commit = false)
            return
        }
        val span = pageSpan()
        val flingForward = (incomingDir == 1 && vx < -PAGE_FLING_DP * density) ||
            (incomingDir == -1 && vx > PAGE_FLING_DP * density)
        val flingBack = (incomingDir == 1 && vx > PAGE_FLING_DP * density) ||
            (incomingDir == -1 && vx < -PAGE_FLING_DP * density)
        val commit = !flingBack && (flingForward || abs(pageOffsetPx) > span * PAGE_COMMIT_FRACTION)
        if (commit) {
            card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            animatePageSpring(-incomingDir * span, vx, commit = true)
        } else {
            animatePageSpring(0f, vx, commit = false)
        }
    }

    private fun commitCardDismiss(dirSign: Float, startVelocity: Float) {
        card.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
        hideIme()
        setImeFocusable(false)
        cancelAutoCollapse()
        val dismissedKey = key
        val hasRemaining = items.any { it.key != dismissedKey }
        dismissThrowing = true
        if (!hasRemaining) {
            closing = true
            acted = true
            repository.coverCard(dismissedKey, false)
            repository.dismiss(dismissedKey)
            sendOff(dirSign, startVelocity) {
                if (leave.style == IslandDismiss.CAMERA && !well.isEmpty) gulp() else remove()
            }
        } else {
            pendingDismissKey = dismissedKey
            sendOff(dirSign, startVelocity) {
                if (removed) return@sendOff
                pendingDismissKey = null
                suppressDismissClose = true
                repository.coverCard(dismissedKey, false)
                repository.dismiss(dismissedKey)
                suppressDismissClose = false
                val remaining = repository.state.items.filter { it.key != dismissedKey }
                if (remaining.isEmpty()) {
                    closing = true
                    remove()
                } else {
                    items = remaining
                    val nextIdx = pageIndex.coerceIn(0, remaining.lastIndex)
                    val nextItem = remaining[nextIdx]
                    dismissThrowing = false
                    leaveStyle = IslandDismiss.THROW
                    card.translationY = 0f
                    switchPageImmediate(nextItem, nextIdx)
                    applyCardDismissOffset(-dirSign * dp(28f).toFloat(), DISMISS_COMMIT_FRACTION)
                    animateDismissSpring(0f, 0f)
                }
            }
        }
    }

    /** Runs the exit picked in Remixer; the throw is a spring with the finger's speed. */
    private fun sendOff(dirSign: Float, startVelocity: Float, onEnd: () -> Unit) {
        val style = repository.settings.dismissStyle
        if (style == IslandDismiss.THROW) {
            leaveStyle = style
            animateDismissSpring(dirSign * (card.width + dp(36f)), startVelocity, onEnd)
            return
        }
        cancelDismissSpring()
        leave.send(style, dirSign, if (card.onGlass) GLASS_SPIN_DEG else SPIN_DEG)
        runLeaving(leave.duration, onEnd) {
            leave.step(it)
            placeCard()
        }
    }

    /** The camera closes behind the card; touches already reach the app. */
    private fun gulp() {
        if (!root.isAttachedToWindow) {
            remove()
            return
        }
        card.visibility = View.INVISIBLE
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        windowManager.updateViewLayout(root, lp)
        runLeaving(IslandDismiss.GULP_MS, ::remove) { gulp = it / IslandDismiss.GULP_MS }
    }

    private fun runLeaving(ms: Float, onEnd: () -> Unit, frame: (Float) -> Unit) {
        val anim = ValueAnimator.ofFloat(0f, ms).setDuration(ms.toLong())
        anim.interpolator = null
        anim.addUpdateListener {
            frame(it.animatedValue as Float)
            root.invalidate()
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (leaving !== animation) return
                leaving = null
                onEnd()
            }
        })
        leaving = anim
        anim.start()
    }

    private fun animateDismissSpring(
        targetPx: Float,
        startVelocity: Float,
        onEnd: (() -> Unit)? = null,
    ) {
        cancelDismissSpring()
        if (abs(cardDismissPx - targetPx) < 0.5f && abs(startVelocity) < 10f) {
            applyCardDismissOffset(targetPx)
            onEnd?.invoke()
            return
        }
        dismissHolder.value = cardDismissPx
        val anim = SpringAnimation(dismissHolder)
            .setSpring(SpringForce(targetPx).apply {
                stiffness = DISMISS_STIFFNESS
                dampingRatio = DISMISS_DAMPING
            })
            .setStartVelocity(startVelocity)
            .setMinimumVisibleChange(0.5f)
        anim.addUpdateListener { _, value, _ ->
            applyCardDismissOffset(value)
        }
        anim.addEndListener { animation, isCanceled, _, _ ->
            if (dismissSpring === animation) {
                dismissSpring = null
                if (!isCanceled) {
                    if (onEnd != null) {
                        onEnd.invoke()
                    } else {
                        dismissThrowing = false
                        applyCardDismissOffset(0f)
                    }
                }
            }
        }
        dismissSpring = anim
        anim.start()
    }

    private fun cancelDismissSpring() {
        val anim = dismissSpring
        dismissSpring = null
        anim?.cancel()
        val run = leaving
        leaving = null
        run?.cancel()
    }

    private fun flushPendingDismiss() {
        val k = pendingDismissKey ?: return
        pendingDismissKey = null
        repository.coverCard(k, false)
        repository.dismiss(k)
    }

    private fun stepPageByTap(dir: Int) {
        if (items.size < 2 || closing || removed || dismissThrowing) return
        if (cardDismissPx != 0f) {
            cancelDismissSpring()
            applyCardDismissOffset(0f)
        }
        if (pageSpring?.isRunning == true) {
            val wasCommitting = springCommitting
            cancelPageSpring()
            if (wasCommitting) commitIncomingPage() else discardIncomingPage()
        }
        prepareIncomingPage(dir, wrap = true)
        card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        animatePageSpring(-dir * pageSpan(), 0f, commit = true)
    }

    private fun animatePageSpring(targetPx: Float, startVelocity: Float, commit: Boolean) {
        cancelPageSpring()
        if (abs(pageOffsetPx - targetPx) < 0.5f && abs(startVelocity) < 10f) {
            applyPageOffset(targetPx)
            if (commit) commitIncomingPage() else discardIncomingPage()
            return
        }
        springCommitting = commit
        pageHolder.value = pageOffsetPx
        val anim = SpringAnimation(pageHolder)
            .setSpring(SpringForce(targetPx).apply {
                stiffness = PAGE_STIFFNESS
                dampingRatio = PAGE_DAMPING
            })
            .setStartVelocity(startVelocity)
            .setMinimumVisibleChange(0.5f)
        anim.addUpdateListener { _, value, _ ->
            applyPageOffset(value)
        }
        anim.addEndListener { animation, isCanceled, _, _ ->
            if (pageSpring === animation) {
                pageSpring = null
                val shouldCommit = springCommitting
                springCommitting = false
                if (!isCanceled) {
                    if (shouldCommit) commitIncomingPage() else {
                        discardIncomingPage()
                        applyPageOffset(0f)
                    }
                }
            }
        }
        pageSpring = anim
        anim.start()
    }

    private fun cancelPageSpring() {
        val anim = pageSpring
        pageSpring = null
        springCommitting = false
        anim?.cancel()
    }

    /** Minimum top clearance required to stay clear of the physical camera well. */
    internal val wellClearanceFloorPx: Int
        get() {
            val bottom = max(if (well.isEmpty) 0f else well.bottom, cutoutBottom)
            return if (bottom <= 0f) 0 else (bottom - dp(TOP) + dp(10f)).roundToInt()
        }

    /** The ring around the camera, from the card's corner; empty without a hole. */
    internal fun hole(out: RectF) {
        out.set(well)
        if (!out.isEmpty) out.offset(-dp(SIDE).toFloat(), -dp(TOP).toFloat())
    }

    /** Top content clearance in px scaling with card density while never overlapping the well. */
    internal val topClearancePx: Int
        get() = max(dp(IslandCard.TOP * IslandCard.padScale), wellClearanceFloorPx)

    private fun dp(v: Float) = (v * density).toInt()

    /** Measures both active and incoming pages, morphing card height smoothly across a swipe. */
    private inner class PagerStage : FrameLayout(context) {
        init {
            clipChildren = true
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val childW = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
            val childH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var activeH = 0
            var incomingH = 0
            if (::activeView.isInitialized && activeView.parent === this) {
                activeView.measure(childW, childH)
                activeH = activeView.measuredHeight
            }
            incomingView?.takeIf { it.parent === this }?.let {
                it.measure(childW, childH)
                incomingH = it.measuredHeight
            }
            val h = if (incomingView != null && incomingH > 0) {
                val p = (abs(pageOffsetPx) / max(1f, w + PAGE_GAP_DP * density)).coerceIn(0f, 1f)
                (activeH + (incomingH - activeH) * p).roundToInt()
            } else {
                activeH
            }
            setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val w = right - left
            if (::activeView.isInitialized && activeView.parent === this) {
                activeView.layout(0, 0, w, activeView.measuredHeight)
            }
            incomingView?.takeIf { it.parent === this }?.let {
                it.layout(0, 0, w, it.measuredHeight)
            }
        }
    }

    /** Compact RR pill-dot indicator strip shown at the card foot when 2+ items are active. */
    private inner class PageDots : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dotBox = RectF()
        private var count = 0
        private var fromIdx = 0
        private var toIdx = 0
        private var progress = 0f
        private var fromColor = Color.WHITE
        private var toColor = Color.WHITE

        private var tapX = 0f

        init {
            isClickable = true
            setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) tapX = ev.x
                false
            }
            setOnClickListener {
                stepPageByTap(if (tapX < width / 2f) -1 else 1)
            }
        }

        fun setActive(index: Int, total: Int, color: Int) {
            count = total
            fromIdx = index
            toIdx = index
            progress = 0f
            fromColor = bright(color)
            toColor = fromColor
            invalidate()
        }

        fun setTransition(from: Int, to: Int, total: Int, p: Float, cFrom: Int, cTo: Int) {
            count = total
            fromIdx = from
            toIdx = to
            progress = p.coerceIn(0f, 1f)
            fromColor = bright(cFrom)
            toColor = bright(cTo)
            invalidate()
        }

        private fun bright(c: Int): Int {
            val opaque = c or 0xFF000000.toInt()
            return if (Color.luminance(opaque) < 0.08f) Color.WHITE else opaque
        }

        override fun onDraw(canvas: Canvas) {
            if (count <= 1) return
            val dotD = DOT_DP * density
            val activeW = DOT_ACTIVE_DP * density
            val gap = DOT_GAP_DP * density
            val totalW = (count - 1) * dotD + activeW + (count - 1) * gap
            var x = (width - totalW) / 2f
            val cy = (height - DOT_BOTTOM_PAD_DP * density) / 2f
            val r = dotD / 2f
            for (i in 0 until count) {
                val w: Float
                val color: Int
                when {
                    fromIdx == toIdx && i == fromIdx -> {
                        w = activeW
                        color = fromColor
                    }
                    i == fromIdx -> {
                        w = activeW + (dotD - activeW) * progress
                        color = IslandRenderer.blend(fromColor, DOT_INACTIVE, progress)
                    }
                    i == toIdx -> {
                        w = dotD + (activeW - dotD) * progress
                        color = IslandRenderer.blend(DOT_INACTIVE, toColor, progress)
                    }
                    else -> {
                        w = dotD
                        color = DOT_INACTIVE
                    }
                }
                paint.color = color
                dotBox.set(x, cy - r, x + w, cy + r)
                canvas.drawRoundRect(dotBox, r, r, paint)
                x += w + gap
            }
        }
    }

    /** The full screen behind the card: a tap here closes it, Back folds it, and '✕' cues swipe-dismiss. */
    private inner class Root : FrameLayout(context) {
        private val cueFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val cueRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density
        }
        private val cueGlyph = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            setWillNotDraw(false)
            clipChildren = false
            setOnClickListener { close() }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (gulp >= 0f) {
                IslandDismiss.gulp(canvas, well, gulp, item.color, density, cueRim)
                return
            }
            val dx = cardDismissPx
            if (abs(dx) <= 2f || card.width <= 0 || reveal.value <= 0.8f) return
            val w = card.width.toFloat()
            val thresholdPx = max(1f, w * dismissThresholdFraction)
            val armProgress = (abs(dx) / thresholdPx).coerceIn(0f, 1f)
            val throwFade = when {
                leaving != null -> (1f - 2.5f * leave.progress).coerceAtLeast(0f)
                dismissThrowing -> (1f - ((abs(dx) - thresholdPx) / (w * 0.55f)).coerceIn(0f, 1f))
                else -> 1f
            }
            val alpha = (((armProgress - 0.08f) / 0.72f).coerceIn(0f, 1f) * throwFade)
            if (alpha <= 0.01f) return
            val armedMix = ((armProgress - 0.88f) / 0.12f).coerceIn(0f, 1f)
            val scale = 0.68f + 0.32f * armProgress + if (armProgress >= 1f) 0.06f else 0f
            val r = DISMISS_CUE_RADIUS_DP * density * scale
            val cx = if (dx > 0f) card.left + 26f * density else card.right - 26f * density
            val cy = card.top + card.height / 2f
            cueFill.color = IslandRenderer.scaleAlpha(
                IslandRenderer.blend(DISMISS_CUE_IDLE_BG, IslandCard.RED, armedMix), alpha)
            canvas.drawCircle(cx, cy, r, cueFill)
            if (armedMix < 1f) {
                cueRim.color = IslandRenderer.withAlpha(Color.WHITE, 0.2f * (1f - armedMix) * alpha)
                canvas.drawCircle(cx, cy, r - density * 0.5f, cueRim)
            }
            cueGlyph.color = IslandRenderer.withAlpha(Color.WHITE, (0.8f + 0.2f * armedMix) * alpha)
            IslandGlyphs.draw(canvas, IslandGlyphs.CLOSE, cx, cy, 15f * density * scale, cueGlyph)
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
        private val wellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
        private val prism by lazy { PrismRim() }
        /** The glass behind the card, made once it is in its window. */
        private var blur: BackgroundBlurDrawable? = null
        private val shade = Paint()
        private val shape = RectF()
        private val old = RectF()
        private val lens = RectF()
        private var radius = 0f
        private var gone = 0f
        /** What a dismiss has made of the outline: how far it's squeezed, and from where. */
        var fitX = 1f
            private set
        var fitY = 1f
            private set
        var fitLeft = 0f
            private set
        var fitTop = 0f
            private set
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val hitLoc = IntArray(2)
        private var downX = 0f
        private var downY = 0f
        private var originX = 0f
        private var originY = 0f
        private var dragAxis = AXIS_NONE
        private var protectedChild = false
        private var touching = false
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

        /** The cover's colour, for [IslandTint.over]. */
        var tint = 0
            set(value) {
                if (field == value) return
                field = value
                blur?.let { repository.glass.dressCard(it, reveal, value) }
                invalidate()
            }

        init {
            setWillNotDraw(false)
            isClickable = true
            clipToOutline = true
            val dm = resources.displayMetrics
            cameraDistance = IslandDismiss.EYE_DP * density * dm.densityDpi / 72f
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
            if (!repository.glass.live || blur != null) return
            blur = createBlur(visible = false)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            cancelSweep()
            recycleVelocity()
            blur?.setVisible(false, false)
            blur = null
        }

        private fun createBlur(visible: Boolean): BackgroundBlurDrawable? =
            viewRootImpl?.createBackgroundBlurDrawable()?.also {
                repository.glass.dressCard(it, reveal, tint)
                it.setCornerRadius(radius)
                it.setVisible(visible, false)
            }

        /** The glass shows from the grow's first frame. */
        fun showGlass() {
            blur?.setVisible(true, false)
        }

        fun dropGlass(): Boolean {
            val b = blur ?: return false
            b.setVisible(false, false)
            blur = null
            invalidate()
            return true
        }

        fun restoreGlass(): Boolean {
            if (blur != null) return true
            if (!isAttachedToWindow || !repository.glass.live) return false
            blur = createBlur(visible = shown && alpha > 0f)
            if (blur != null) invalidate()
            return blur != null
        }

        fun triggerSweep() {
            if (!isAttachedToWindow || closing || !repository.settings.sweepGlow ||
                repository.fullscreen || repository.fullscreenQuiet) {
                return
            }
            val oldAnim = sweepAnimator
            sweepAnimator = null
            oldAnim?.cancel()
            if (sweep == null) sweep = EdgeSweep.shared(density)
            sweepProgress = 0f
            sweepAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = EdgeSweep.durationFor(repository.settings.sweepStyle)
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

        fun syncBlurAlpha(cardAlpha: Float) {
            val b = blur ?: return
            val a = (cardAlpha * 255f).roundToInt().coerceIn(0, 255)
            if (b.alpha != a) {
                b.alpha = a
                invalidate()
            }
        }

        override fun setTranslationX(translationX: Float) {
            super.setTranslationX(translationX)
            if (blur != null && !well.isEmpty) invalidate()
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
            if (!leave.resting) squeeze()
            blur?.let {
                it.setCornerRadius(radius)
                repository.glass.dressCard(it, p, tint)
            }
        }

        private fun squeeze() {
            if (!upright) {
                radius = leave.corner(shape, radius)
                return
            }
            lens.set(if (well.isEmpty) from else well)
            if (well.isEmpty) lens.inset((lens.width() - lens.height()) / 2f, 0f)
            lens.offset(-left - translationX, -top - translationY)
            old.set(shape)
            radius = leave.outline(shape, radius, lens)
            fitX = shape.width() / max(1f, old.width())
            fitY = shape.height() / max(1f, old.height())
            if (leave.style == IslandDismiss.CAMERA) {
                fitX = max(0.12f, fitX)
                fitY = fitX
            }
            fitLeft = shape.centerX() - old.centerX()
            fitTop = shape.top - old.top
        }

        /** Takes up what a dismiss has changed; a throw only moves the card, which redraws nothing. */
        fun reshape() {
            val l = shape.left
            val t = shape.top
            val r = shape.right
            val b = shape.bottom
            val corner = radius
            layoutShape()
            if (l == shape.left && t == shape.top && r == shape.right && b == shape.bottom &&
                corner == radius && gone == leave.gone) {
                return
            }
            gone = leave.gone
            invalidateOutline()
            invalidate()
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            layoutShape()
            invalidateOutline()
        }

        /** Glass only burns what's inside it; SurfaceFlinger's blur behind it fades. */
        override fun draw(canvas: Canvas) {
            val burns = leave.gone > 0f && !upright && canvas.isHardwareAccelerated
            val layer = if (burns) canvas.saveLayer(shape, null) else 0
            super.draw(canvas)
            if (burns) {
                leave.burn(canvas, shape)
                canvas.restoreToCount(layer)
            }
        }

        override fun onDraw(canvas: Canvas) {
            val b = blur
            val surface = repository.settings.surface
            if (b != null) {
                b.setBounds(shape.left.roundToInt(), shape.top.roundToInt(), shape.right.roundToInt(),
                    shape.bottom.roundToInt())
                b.draw(canvas)
            } else {
                fill.color = when (surface) {
                    IslandSettings.SURFACE_MONET -> IslandTint.over(
                        IslandRenderer.resolveMonetSurface(context), tint, IslandTint.SOLID)
                    IslandSettings.SURFACE_AMOLED -> Color.BLACK
                    else -> IslandTint.over(IslandRenderer.blend(
                        IslandRenderer.resolveMonetSurface(context), Color.BLACK, 0.35f),
                        tint, IslandTint.SOLID)
                }
                canvas.drawRoundRect(shape, radius, radius, fill)
            }
            if (!well.isEmpty && (b != null || fill.color != Color.BLACK)) {
                val r = well.height() / 2f
                val held = b != null || upright
                val dx = if (held) translationX else 0f
                val dy = if (held) translationY else 0f
                canvas.drawRoundRect(well.left - left - dx, well.top - top - dy,
                    well.right - left - dx, well.bottom - top - dy, r, r, wellPaint)
            }
            val rimScale = repository.settings.rimStrengthScale
            if (repository.settings.look == IslandSettings.LOOK_NEON) {
                val accent = context.getColor(android.R.color.system_accent1_400)
                val nw = IslandRenderer.neonWidthDpFor(rimScale) * density
                stroke.shader = null
                stroke.strokeWidth = nw
                stroke.color = IslandRenderer.withAlpha(
                    accent, (0.55f + 0.45f * rimScale).coerceIn(0f, 1f))
                stroke.setShadowLayer(
                    6f * density * rimScale, 0f, 0f,
                    IslandRenderer.withAlpha(accent, (0.7f * rimScale).coerceIn(0f, 1f)),
                )
                val inset = nw / 2f
                canvas.drawRoundRect(shape.left + inset, shape.top + inset, shape.right - inset,
                    shape.bottom - inset, radius - inset, radius - inset, stroke)
            } else if (Color.alpha(rim) > 0 && !(rimmed && b != null)) {
                stroke.clearShadowLayer()
                val mode = repository.settings.rim
                val rw = IslandRenderer.rimWidthDpFor(rimScale, mode) * density
                stroke.strokeWidth = rw
                stroke.color = IslandRenderer.scaleAlphaBoost(rim, rimScale)
                stroke.shader = if (mode == IslandSettings.RIM_PRISM) prism.over(shape) else null
                val inset = rw / 2f
                canvas.drawRoundRect(shape.left + inset, shape.top + inset, shape.right - inset,
                    shape.bottom - inset, radius - inset, radius - inset, stroke)
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            val burns = leave.gone > 0f && upright && canvas.isHardwareAccelerated
            val layer = if (burns) canvas.saveLayer(shape, null) else 0
            super.dispatchDraw(canvas)
            if (burns) {
                leave.burn(canvas, shape)
                canvas.restoreToCount(layer)
            }
            if (upright && leave.flip != 0f) {
                shade.color = IslandRenderer.withAlpha(Color.BLACK,
                    0.5f * sin(Math.toRadians(abs(leave.flip).toDouble())).toFloat())
                canvas.drawRoundRect(shape, radius, radius, shade)
            }
            if (sweepProgress >= 0f && sweepProgress < 1f && canvas.isHardwareAccelerated) {
                val s = sweep ?: return
                val alpha = ((reveal - 0.35f) / 0.65f).coerceIn(0f, 1f)
                if (alpha > 0f) {
                    s.setDensity(density)
                    when (repository.settings.sweepColor) {
                        IslandSettings.SWEEP_COLOR_ACTIVITY -> s.setColor(item.color, prism = false)
                        IslandSettings.SWEEP_COLOR_ACCENT -> {
                            val accent = context.getColor(android.R.color.system_accent1_400)
                            s.setColor(accent, prism = false)
                        }
                        IslandSettings.SWEEP_COLOR_PRISM -> s.setColor(Color.WHITE, prism = true)
                        else -> s.setColor(Color.WHITE, prism = false)
                    }
                    s.setStyle(repository.settings.sweepStyle)
                    s.setProgress(sweepProgress, alpha)
                    s.draw(canvas, shape, radius, capsule = false)
                }
            }
        }

        private fun trackMovement(e: MotionEvent) {
            val v = velocity ?: VelocityTracker.obtain().also { velocity = it }
            val raw = MotionEvent.obtain(e)
            raw.setLocation(e.rawX, e.rawY)
            v.addMovement(raw)
            raw.recycle()
        }

        private fun recycleVelocity() {
            velocity?.recycle()
            velocity = null
        }

        private fun hitsProtectedChild(v: View, rawX: Float, rawY: Float): Boolean {
            if (v.visibility != VISIBLE || v === incomingView) return false
            if (v is SeekLine) {
                if (!v.seekable) return false
                v.getLocationOnScreen(hitLoc)
                val vPad = 6f * density
                return rawX >= hitLoc[0] && rawX <= hitLoc[0] + v.width &&
                    rawY >= hitLoc[1] - vPad && rawY <= hitLoc[1] + v.height + vPad &&
                    v.isThumbHit(rawX - hitLoc[0])
            }
            val isSlider = v is AbsSeekBar || v is TorchSlider
            val isFocusedInput = v is EditText && v.isFocused
            val isHorizScroll = v.canScrollHorizontally(-1) || v.canScrollHorizontally(1)
            if (isSlider || isFocusedInput || isHorizScroll) {
                v.getLocationOnScreen(hitLoc)
                val vPad = if (v is AbsSeekBar) 6f * density else 0f
                if (rawX >= hitLoc[0] && rawX <= hitLoc[0] + v.width &&
                    rawY >= hitLoc[1] - vPad && rawY <= hitLoc[1] + v.height + vPad) {
                    return true
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    if (hitsProtectedChild(v.getChildAt(i), rawX, rawY)) return true
                }
            }
            return false
        }

        private fun beginTouch(e: MotionEvent) {
            downX = e.rawX
            downY = e.rawY
            originX = e.rawX
            originY = e.rawY
            dragAxis = AXIS_NONE
            protectedChild = ::activeView.isInitialized && hitsProtectedChild(activeView, e.rawX, e.rawY)
            recycleVelocity()
            trackMovement(e)
            if (!protectedChild && !dismissThrowing) {
                if (dismissSpring?.isRunning == true) cancelDismissSpring()
                if (pageSpring?.isRunning == true) {
                    val wasCommitting = springCommitting
                    cancelPageSpring()
                    if (wasCommitting && abs(pageOffsetPx) > pageSpan() * 0.45f) {
                        commitIncomingPage()
                    }
                }
            }
        }

        private fun resolveAxis(rawX: Float, rawY: Float): Int {
            val dx = rawX - downX
            val dy = rawY - downY
            val adx = abs(dx)
            val ady = abs(dy)
            val canHoriz = !protectedChild && !closing && !dismissThrowing && reveal > 0.85f
            if (canHoriz && adx > slop && adx > ady * AXIS_RATIO) {
                originX = rawX - if (cardDismissPx != 0f) cardDismissPx else pageOffsetPx
                return AXIS_X
            }
            if (!protectedChild && !dismissThrowing && dy < -slop && ady > adx * AXIS_RATIO) {
                originY = rawY - translationY
                return AXIS_Y
            }
            return AXIS_NONE
        }

        fun isInteracting(): Boolean = touching || dragAxis != AXIS_NONE

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    cancelAutoCollapse()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    scheduleAutoCollapse()
                }
            }
            return super.dispatchTouchEvent(e)
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> beginTouch(e)
                MotionEvent.ACTION_MOVE -> {
                    trackMovement(e)
                    if (dragAxis == AXIS_NONE) {
                        dragAxis = resolveAxis(e.rawX, e.rawY)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragAxis == AXIS_NONE) recycleVelocity()
                }
            }
            return dragAxis != AXIS_NONE
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked != MotionEvent.ACTION_DOWN) trackMovement(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (velocity == null) beginTouch(e)
                MotionEvent.ACTION_MOVE -> {
                    if (dragAxis == AXIS_NONE) {
                        dragAxis = resolveAxis(e.rawX, e.rawY)
                    }
                    when (dragAxis) {
                        AXIS_X -> dragHorizontalTo(e.rawX - originX)
                        AXIS_Y -> translationY = min(0f, e.rawY - originY)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val tracker = velocity
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    val vy = tracker?.yVelocity ?: 0f
                    recycleVelocity()
                    val canceled = e.actionMasked == MotionEvent.ACTION_CANCEL
                    when (dragAxis) {
                        AXIS_X -> releaseHorizontalDrag(vx, canceled)
                        AXIS_Y -> {
                            if (!canceled && (vy < -FLING_DP * density || -translationY > SWIPE_DP * density)) {
                                close()
                            } else {
                                settle()
                            }
                        }
                        else -> {
                            if (cardDismissPx != 0f || pageOffsetPx != 0f) {
                                releaseHorizontalDrag(0f, canceled = true)
                            }
                            if (!canceled) performClick()
                        }
                    }
                    dragAxis = AXIS_NONE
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
            cutoutBottom: Float = 0f,
        ): IslandCardWindow? {
            current?.dismissNow()
            val card = IslandCardWindow(context, repository, item, RectF(from), rim, focusable, RectF(well),
                cutoutBottom)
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

        private const val AXIS_NONE = 0
        private const val AXIS_X = 1
        private const val AXIS_Y = 2
        private const val AXIS_RATIO = 1.2f

        private const val HORIZ_NONE = 0
        private const val HORIZ_PAGER = 1
        private const val HORIZ_DISMISS = 2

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

        private const val PAGE_GAP_DP = 16f
        private const val PAGE_FLING_DP = 650f
        private const val PAGE_COMMIT_FRACTION = 0.28f
        private const val PAGE_STIFFNESS = 420f
        private const val PAGE_DAMPING = 0.84f

        private const val DISMISS_FLING_DP = 650f
        private const val DISMISS_COMMIT_FRACTION = 0.32f
        private const val EDGE_DISMISS_COMMIT_FRACTION = 0.38f
        private const val DISMISS_ROTATION_DEG = 2.5f
        private const val GLASS_TILT_DEG = 1.8f
        private const val SPIN_DEG = 34f
        private const val GLASS_SPIN_DEG = 96f
        private const val DISMISS_STIFFNESS = 540f
        private const val DISMISS_DAMPING = 0.88f
        private const val DISMISS_CUE_RADIUS_DP = 18f
        private const val DISMISS_CUE_IDLE_BG = 0x731C1518

        private const val DOTS_HEIGHT = 18f
        private const val DOT_DP = 6f
        private const val DOT_ACTIVE_DP = 16f
        private const val DOT_GAP_DP = 5f
        private const val DOT_BOTTOM_PAD_DP = 6f
        private const val DOT_INACTIVE = 0x42FFFFFF
    }
}
