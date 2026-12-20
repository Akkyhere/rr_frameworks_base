/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import com.android.systemui.rr.island.render.IslandTextRole

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.android.systemui.res.R
import com.android.systemui.rr.nowbar.NowBarGoal
import com.android.systemui.rr.nowbar.NowBarRepository
import com.android.systemui.rr.nowbar.NowBarScoreViews
import java.text.NumberFormat
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Each kind's card. */
object IslandCards {
    @JvmStatic
    fun content(item: IslandItem): IslandCardWindow.Content = when (item.kind) {
        IslandKind.MUSIC -> if (item.controller != null) MusicCard() else GenericCard()
        IslandKind.CALL, IslandKind.INCOMING_CALL -> CallCard()
        IslandKind.MESSAGE -> MessageCard()
        IslandKind.TIMER -> TimerCard()
        IslandKind.STOPWATCH -> StopwatchCard()
        IslandKind.SCREEN_RECORD -> ScreenRecordCard()
        IslandKind.SLIDER -> if (item.ringerInteractive) RingerCard() else GenericCard()
        IslandKind.CHARGING -> ChargingCard()
        IslandKind.BUDS -> BluetoothCard()
        IslandKind.HOTSPOT -> HotspotCard()
        IslandKind.VPN -> VpnCard()
        IslandKind.CAST -> CastCard()
        IslandKind.LOW_BATTERY -> LowBatteryCard()
        IslandKind.DND -> DndCard()
        IslandKind.CLIPBOARD -> ClipboardCard()
        IslandKind.SCORE -> if (item.score != null) ScoreCard() else GenericCard()
        IslandKind.FLASHLIGHT -> TorchCard()
        else -> GenericCard()
    }
}

/**
 * Downloads, rides and deliveries, directions, recordings and the rest: the picture, title and
 * line, a progress bar when there is one, and up to three of the notification's buttons. A tap
 * opens the app.
 */
class GenericCard : IslandCard() {
    private lateinit var icon: ImageView
    private lateinit var title: TextView
    private lateinit var text: TextView
    private lateinit var bigPicture: ImageView
    private lateinit var bar: CardBar
    private lateinit var buttons: LinearLayout

    override fun build(item: IslandItem): View {
        val column = column()
        val top = row(14f)
        icon = picture(round = false, corner = 14f)
        top.addView(icon, LinearLayout.LayoutParams(dp(52f), dp(52f)))
        val texts = stack()
        title = text(17f, 700)
        text = text(14f, color = MUTED, lines = 2)
        texts.addView(title)
        texts.addView(text)
        top.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        column.addView(top)
        bigPicture = picture(round = false, corner = 14f).apply {
            adjustViewBounds = true
            maxHeight = dp(160f)
            visibility = View.GONE
        }
        column.addView(bigPicture, LinearLayout.LayoutParams(-1, -2))
        bar = CardBar(context)
        column.addView(bar, LinearLayout.LayoutParams(-1, dp(6f)))
        buttons = row(10f)
        column.addView(buttons, LinearLayout.LayoutParams(-1, actionHeightPx))
        column.setOnClickListener { window.openItem() }
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        bindText(item)
        if (old == null || old.photo !== item.photo || old.art !== item.art ||
            old.appIcon !== item.appIcon || old.icon !== item.icon) {
            bindPicture(icon, item, person = false)
        }
        val pic = if (item.sensitive) null else item.bigPicture
        if (pic != null) {
            bigPicture.setImageBitmap(pic)
            bigPicture.visibility = View.VISIBLE
        } else {
            bigPicture.setImageDrawable(null)
            bigPicture.visibility = View.GONE
        }
        val progress = when (item.kind) {
            IslandKind.LIVE, IslandKind.NAVIGATION -> item.live?.progress ?: item.progress
            IslandKind.TIMER, IslandKind.FLASHLIGHT -> item.ring()
            else -> item.progress
        }
        bar.visibility = if (progress >= 0f) View.VISIBLE else View.GONE
        bar.set(progress, item.color)
        bindActions(buttons, old, item)
    }

    override fun tick() = bindText(item)

    private fun bindText(item: IslandItem) {
        title.text = item.title
        val clock = item.chronometer().takeIf { it >= 0L }?.let { IslandItem.formatDuration(it) }
        val detail = item.text?.takeIf { it.isNotEmpty() } ?: item.shortText
        text.text = withClock(detail, clock, MUTED)
        text.visibility = if (detail == null && clock == null) View.GONE else View.VISIBLE
    }

    override fun onTextColorsChanged() {
        super.onTextColorsChanged()
        bindText(item)
    }
}

/** A timer: the lens's ring at full size around the time left, then the timer's own buttons. */
class TimerCard : IslandCard() {
    private lateinit var ring: CardRing
    private lateinit var time: TextView
    private lateinit var label: TextView
    private lateinit var buttons: LinearLayout

    override fun build(item: IslandItem): View {
        val column = column()
        column.gravity = Gravity.CENTER_HORIZONTAL
        val dial = FrameLayout(context)
        ring = CardRing(context)
        dial.addView(ring, FrameLayout.LayoutParams(-1, -1))
        val middle = stack()
        middle.gravity = Gravity.CENTER_HORIZONTAL
        time = text(34f, 800).apply {
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            // "1:02:03" still fits inside the ring.
            setAutoSizeTextTypeUniformWithConfiguration(18, 34, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        label = text(14f, color = MUTED).apply { gravity = Gravity.CENTER }
        middle.addView(time, LinearLayout.LayoutParams(dp(108f), dp(44f)))
        middle.addView(label, LinearLayout.LayoutParams(dp(100f), -2))
        dial.addView(middle, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        dial.setOnClickListener { window.openItem() }
        column.addView(dial, LinearLayout.LayoutParams(dp(132f), dp(132f)))
        buttons = row(10f)
        column.addView(buttons, LinearLayout.LayoutParams(-1, actionHeightPx))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        styleLabel(time, IslandTextRole.TIMER, item.color)
        tick()
        // The first is the one the timer is about now: pause, resume or stop.
        bindActions(buttons, old, item, lead = item.color)
    }

    override fun tick() {
        val item = item
        val left = item.chronometer()
        time.text = if (left >= 0L) IslandItem.formatDuration(left) else item.shortText ?: item.text ?: ""
        label.text = item.title
        label.visibility = if (item.title.isEmpty()) View.GONE else View.VISIBLE
        ring.set(item.ring(), item.color)
    }
}

/** The timer card's ring: a track and an arc from 12 o'clock, clockwise. */
class CardRing(context: Context) : View(context) {
    private val stroke = 8f * resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = stroke
    }
    private val box = RectF()
    private var value = -1f
    private var color = Color.WHITE

    fun set(value: Float, color: Int) {
        if (this.value == value && this.color == color) return
        this.value = value
        this.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val r = (min(width, height) - stroke) / 2f
        box.set(width / 2f - r, height / 2f - r, width / 2f + r, height / 2f + r)
        paint.color = IslandCard.TRACK
        canvas.drawOval(box, paint)
        if (value <= 0f) return
        paint.color = color
        canvas.drawArc(box, -90f, 360f * value.coerceAtMost(1f), false, paint)
    }
}

/** A game: the Now Bar's own score card under the lens. A fresh goal floods its team's colour. */
class ScoreCard : IslandCard() {
    private val stockColors = mutableMapOf<Int, Int>()
    private lateinit var frame: FrameLayout
    private var shown: View? = null
    private var flashed: NowBarGoal? = null
    private var flash: ValueAnimator? = null

    override fun build(item: IslandItem): View {
        // The score layout pads its own top and bottom.
        frame = FrameLayout(context).apply {
            setPadding(sidePadPx, topClearance(-10f), sidePadPx, max(dp(4f), dp((BOTTOM - 12f) * padScale)))
            setOnClickListener { window.openItem() }
        }
        return frame
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        val score = item.score ?: return
        val line = item.source?.let { NowBarRepository.instance?.lineFor(it) }
        val views = NowBarScoreViews.card(context, score, line, dark = true)
        val v = shown
        if (v == null) {
            shown = views.apply(context, frame).also { frame.addView(it) }
        } else {
            views.reapply(context, v)
        }
        // Apply only to the Island copy of the RemoteViews, never to Now Bar itself.
        fun label(id: Int, role: IslandTextRole) {
            frame.findViewById<TextView>(id)?.let { view ->
                val stock = stockColors.getOrPut(id) { view.currentTextColor }
                styleLabel(view, role, stock)
            }
        }
        label(R.id.score_card_score1, IslandTextRole.PRIMARY)
        label(R.id.score_card_score2, IslandTextRole.PRIMARY)
        label(R.id.score_card_moment, IslandTextRole.PRIMARY)
        label(R.id.score_card_team1, IslandTextRole.SECONDARY)
        label(R.id.score_card_team2, IslandTextRole.SECONDARY)
        label(R.id.score_card_source, IslandTextRole.SECONDARY)
        label(R.id.score_card_league, IslandTextRole.SECONDARY)
        label(R.id.score_card_clock, IslandTextRole.TIMER)
        frame.contentDescription = NowBarScoreViews.title(score)
        flash(item)
    }

    private fun flash(item: IslandItem) {
        val goal = item.goal ?: return
        if (goal === flashed) return
        flashed = goal
        val left = FLASH_MS - (SystemClock.elapsedRealtime() - goal.at)
        val color = (if (goal.team == 1) item.score?.color1 else item.score?.color2) ?: return
        if (left <= 0L || goal.team == 0) return
        val fill = ColorDrawable(color)
        frame.background = fill
        flash?.cancel()
        flash = ValueAnimator.ofInt(255, 0).apply {
            duration = left
            addUpdateListener { fill.alpha = it.animatedValue as Int }
            start()
        }
    }

    override fun onClose() {
        flash?.cancel()
    }

    private companion object {
        const val FLASH_MS = 1200L
    }
}

/** The flashlight: a strength slider where the torch has one, the strength, and Turn off. */
class TorchCard : IslandCard() {
    private lateinit var slider: TorchSlider
    private lateinit var value: TextView
    private lateinit var hint: TextView
    private lateinit var off: CardButton

    override fun build(item: IslandItem): View {
        val row = row(18f)
        row.setPadding(sidePadPx, topClearance(), sidePadPx, bottomPadPx)
        slider = TorchSlider(context) { level -> window.repository.setTorchLevel(level) }
        row.addView(slider, LinearLayout.LayoutParams(dp(84f), dp(168f)))
        val side = stack(10f)
        value = text(34f, 800, TORCH).apply { fontFeatureSettings = "tnum" }
        hint = text(14f, color = MUTED, lines = 2).apply { setText(R.string.rr_island_torch_hint) }
        off = button(item.actions.firstOrNull()?.title ?: context.getString(R.string.now_bar_turn_off)) {
            val action = this.item.actions.firstOrNull()
            if (action != null) window.perform(action) else window.repository.torchOff()
        }
        side.addView(value)
        side.addView(hint)
        side.addView(off, LinearLayout.LayoutParams(-2, actionHeightPx))
        row.addView(side, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        val adjustable = item.torchMax > 1
        slider.set(item.torchLevel, item.torchMax, item.title)
        if (old == null || (old.torchMax > 1) != adjustable) {
            slider.layoutParams.height = dp(if (adjustable) 168f else 84f)
            slider.requestLayout()
            value.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (adjustable) 34f else 24f)
            hint.visibility = if (adjustable) View.VISIBLE else View.GONE
        }
        value.text = item.shortText ?: item.title
    }

    private companion object {
        const val TORCH = 0xFFFDE68A.toInt()
    }
}

/** A tall slider filling with torch light from the bottom, the torch at its foot. */
class TorchSlider(context: Context, private val onLevel: (Int) -> Unit) : View(context) {
    private val density = resources.displayMetrics.density
    private val radius = 28f * density
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = IslandCard.BUTTON }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private var level = 0
    private var levels = 0
    private var name: CharSequence = ""
    private var dragging = false

    init {
        isFocusable = true
    }

    fun set(level: Int, levels: Int, name: CharSequence) {
        this.name = name
        if (dragging || (this.level == level && this.levels == levels)) return
        this.level = level
        this.levels = levels
        invalidate()
    }

    private fun fraction() = if (levels > 1) level.toFloat() / levels else 1f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        shape.reset()
        shape.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
        light.shader = LinearGradient(0f, h.toFloat(), 0f, 0f, LOW, HIGH, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        body.color = IslandCard.BUTTON
        canvas.save()
        canvas.clipPath(shape)
        canvas.drawRect(0f, 0f, w, h, body)
        val top = h * (1f - fraction())
        canvas.drawRect(0f, top, w, h, light)
        canvas.restore()
        val glyph = CardGlyphs.torch ?: return
        val size = 24f * density
        val y = h - 16f * density - size
        // Dark on the light, light on the dark.
        line.color = if (top < y + size / 2f) INK else HIGH
        CardGlyphs.draw(canvas, glyph, (w - size) / 2f, y, size, line)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (levels <= 1) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The card folds on an upward drag; this one is ours.
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                at(e.y)
            }
            MotionEvent.ACTION_MOVE -> at(e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (e.actionMasked == MotionEvent.ACTION_UP) at(e.y)
                dragging = false
            }
        }
        return true
    }

    private fun at(y: Float) {
        val k = (1f - y / height).coerceIn(0f, 1f)
        step((1 + k * (levels - 1)).roundToInt())
    }

    private fun step(to: Int) {
        val value = to.coerceIn(1, levels)
        if (value == level) return
        level = value
        invalidate()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onLevel(value)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = SeekBar::class.java.name
        info.contentDescription = name
        info.stateDescription = NumberFormat.getPercentInstance().format(fraction().toDouble())
        if (levels > 1) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val stride = max(1, levels / 10)
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> step(level + stride)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> step(level - stride)
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }

    private companion object {
        const val LOW = 0xFFF59E0B.toInt()
        const val HIGH = 0xFFFDE68A.toInt()
        const val INK = 0xFF3A2600.toInt()
    }
}

/** Screen recording: pulsing red dot or 3-2-1 countdown ring, live timer, Stop and Hide pill. */
class ScreenRecordCard : IslandCard() {
    private lateinit var dot: View
    private lateinit var title: TextView
    private lateinit var clock: TextView
    private lateinit var stop: CardButton
    private lateinit var hide: CardButton
    private var dotDim = false

    override fun build(item: IslandItem): View {
        val column = column()
        val top = row(14f)
        dot = View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(RED)
            }
            setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_LOW)
        }
        top.addView(dot, LinearLayout.LayoutParams(dp(14f), dp(14f)))
        val texts = stack(2f)
        title = text(17f, 700)
        clock = text(26f, 800, IslandKind.SCREEN_RECORD.color, role = IslandTextRole.TIMER).apply {
            fontFeatureSettings = "tnum"
        }
        texts.addView(title)
        texts.addView(clock)
        top.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        column.addView(top)

        val actions = row(10f)
        stop = button(context.getString(R.string.rr_island_stop), fill = RED, tint = Color.WHITE) {
            window.repository.stopScreenRecording()
            window.close()
        }
        hide = button(context.getString(R.string.rr_island_hide_pill)) {
            window.repository.dismiss(this.item.key)
            window.close()
        }
        actions.addView(stop, LinearLayout.LayoutParams(0, actionHeightPx, 1.2f))
        actions.addView(hide, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        column.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return column
    }

    override fun ticks(item: IslandItem) = item.screenRecordCountdown == 0 || item.chronometerBase > 0L

    override fun bind(old: IslandItem?, item: IslandItem) {
        title.text = item.title
        if (item.screenRecordCountdown > 0) {
            dot.animate().cancel()
            dotDim = false
            dot.alpha = 1f
        }
        tick()
    }

    override fun tick() {
        val item = item
        clock.text = when {
            item.screenRecordCountdown > 0 -> item.screenRecordCountdown.toString()
            item.chronometerBase > 0L -> IslandItem.formatDuration(item.chronometer())
            else -> "0:00"
        }
        if (item.screenRecordCountdown == 0) {
            dotDim = !dotDim
            dot.animate().cancel()
            dot.animate().alpha(if (dotDim) 0.35f else 1f).setDuration(250L).start()
        }
    }

    override fun onClose() {
        dot.animate().cancel()
    }
}

/** Stopwatch: large tabular elapsed readout with Lap / Pause / Resume / Reset actions. */
class StopwatchCard : IslandCard() {
    private lateinit var time: TextView
    private lateinit var state: TextView
    private lateinit var buttons: LinearLayout

    override fun build(item: IslandItem): View {
        val column = column()
        column.gravity = Gravity.CENTER_HORIZONTAL
        val top = stack(4f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setOnClickListener { window.openItem() }
        }
        time = text(36f, 800).apply {
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
        }
        state = text(14f, color = MUTED).apply { gravity = Gravity.CENTER }
        top.addView(time)
        top.addView(state)
        column.addView(top, LinearLayout.LayoutParams(-1, -2))
        buttons = row(10f)
        column.addView(buttons, LinearLayout.LayoutParams(-1, actionHeightPx))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        styleLabel(time, IslandTextRole.TIMER, if (item.stopwatchPaused) SOFT else item.color)
        tick()
        bindActions(buttons, old, item, lead = item.color)
    }

    override fun tick() {
        val item = item
        val elapsed = item.chronometer()
        time.text = if (elapsed >= 0L) IslandItem.formatDuration(elapsed) else item.shortText ?: "0:00"
        val status = context.getString(
            if (item.stopwatchPaused) R.string.rr_island_stopwatch_paused
            else R.string.rr_island_stopwatch_running)
        val extra = item.text?.takeIf { it.isNotBlank() && it.toString() != time.text.toString() }
        state.text = listOfNotNull(status, extra).joinToString(" · ")
    }
}

/** Universal ringer mode card: interactive Ring, Vibrate, and Silent pills. */
class RingerCard : IslandCard() {
    private lateinit var title: TextView
    private lateinit var ring: CardButton
    private lateinit var vibrate: CardButton
    private lateinit var silent: CardButton

    override fun build(item: IslandItem): View {
        val column = column()
        title = text(17f, 700)
        column.addView(title)
        val row = row(8f)
        ring = button(context.getString(R.string.rr_island_ringer_ring), CardGlyphs.bell,
            showLabel = true) { window.repository.setRingerMode(IslandItem.SLIDER_RING) }
        vibrate = button(context.getString(R.string.rr_island_ringer_vibrate), CardGlyphs.vibrate,
            showLabel = true) { window.repository.setRingerMode(IslandItem.SLIDER_VIBRATE) }
        silent = button(context.getString(R.string.rr_island_silent), CardGlyphs.bellOff,
            showLabel = true) { window.repository.setRingerMode(IslandItem.SLIDER_SILENT) }
        row.addView(ring, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        row.addView(vibrate, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        row.addView(silent, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        column.addView(row, LinearLayout.LayoutParams(-1, -2))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        title.text = item.title
        val accent = context.getColor(android.R.color.system_accent1_400)
        styleMode(ring, item.sliderMode == IslandItem.SLIDER_RING, accent)
        styleMode(vibrate, item.sliderMode == IslandItem.SLIDER_VIBRATE, accent)
        styleMode(silent, item.sliderMode == IslandItem.SLIDER_SILENT, accent)
    }

    private fun styleMode(btn: CardButton, active: Boolean, accent: Int) {
        btn.fill = if (active) accent else BUTTON
        btn.tint = if (active) ink(accent) else TEXT
    }
}

/** Opt-in Hotspot card: connected client count, Turn off, and Settings. */
class HotspotCard : IslandCard() {
    private lateinit var title: TextView
    private lateinit var clients: TextView

    override fun build(item: IslandItem): View {
        val column = column(14f)
        val top = stack(2f)
        title = text(17f, 700, IslandKind.HOTSPOT.color)
        clients = text(14f, color = MUTED)
        top.addView(title)
        top.addView(clients)
        column.addView(top)

        val actions = row(10f)
        val off = button(context.getString(R.string.now_bar_turn_off), fill = RED, tint = Color.WHITE) {
            window.repository.setHotspotEnabled(false)
            window.close()
        }
        val settingsBtn = button(context.getString(R.string.rr_island_bt_settings)) {
            window.repository.openHotspotSettings()
            window.dismissNow()
        }
        actions.addView(off, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        actions.addView(settingsBtn, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        column.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        title.text = item.title
        clients.text = item.text ?: ""
    }
}

/** Opt-in VPN card: active VPN name, Disconnect, and Settings. */
class VpnCard : IslandCard() {
    private lateinit var title: TextView
    private lateinit var status: TextView

    override fun build(item: IslandItem): View {
        val column = column(14f)
        val top = stack(2f)
        title = text(17f, 700, IslandKind.VPN.color)
        status = text(14f, color = MUTED)
        top.addView(title)
        top.addView(status)
        column.addView(top)

        val actions = row(10f)
        val disconnect = button(context.getString(R.string.rr_island_bt_disconnect),
            fill = RED, tint = Color.WHITE) {
            window.repository.disconnectVpn()
            window.close()
        }
        val settingsBtn = button(context.getString(R.string.rr_island_bt_settings)) {
            window.repository.openVpnSettings()
            window.dismissNow()
        }
        actions.addView(disconnect, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        actions.addView(settingsBtn, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        column.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        title.text = item.title
        status.text = item.text ?: ""
    }
}

/** Cast / screen-share card: active cast target, Stop casting, and Cast settings. */
class CastCard : IslandCard() {
    private lateinit var title: TextView
    private lateinit var status: TextView

    override fun build(item: IslandItem): View {
        val column = column(14f)
        val top = stack(2f)
        title = text(17f, 700, IslandKind.CAST.color)
        status = text(14f, color = MUTED)
        top.addView(title)
        top.addView(status)
        column.addView(top)

        val actions = row(10f)
        val stop = button(context.getString(R.string.rr_island_cast_stop),
            fill = RED, tint = Color.WHITE) {
            window.repository.stopCasting(this.item.castDeviceId)
            window.close()
        }
        val settingsBtn = button(context.getString(R.string.rr_island_bt_settings)) {
            window.repository.openCastSettings()
            window.dismissNow()
        }
        actions.addView(stop, LinearLayout.LayoutParams(0, actionHeightPx, 1.2f))
        actions.addView(settingsBtn, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        column.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        title.text = item.title
        status.text = item.text ?: ""
    }
}

/** Low battery alert card: remaining percentage, bar, one-tap Battery Saver toggle, and Settings. */
class LowBatteryCard : IslandCard() {
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var bar: CardBar
    private lateinit var saver: CardButton

    override fun build(item: IslandItem): View {
        val column = column(14f)
        val top = stack(2f)
        title = text(17f, 700, IslandKind.LOW_BATTERY.color, role = IslandTextRole.CHARGING)
        subtitle = text(14f, color = MUTED)
        top.addView(title)
        top.addView(subtitle)
        column.addView(top)

        bar = CardBar(context)
        column.addView(bar, LinearLayout.LayoutParams(-1, dp(8f)))

        val actions = row(10f)
        saver = button(context.getString(R.string.rr_island_battery_saver),
            fill = RED, tint = Color.WHITE) {
            val enable = !window.repository.isBatterySaverEnabled()
            window.repository.setBatterySaverEnabled(enable)
            updateSaverButton()
            if (enable) window.close()
        }
        val settingsBtn = button(context.getString(R.string.rr_island_bt_settings)) {
            window.repository.openBatterySettings()
            window.dismissNow()
        }
        actions.addView(saver, LinearLayout.LayoutParams(0, actionHeightPx, 1.3f))
        actions.addView(settingsBtn, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        column.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        title.text = item.title
        subtitle.text = item.text ?: ""
        bar.set(item.progress.coerceIn(0f, 1f), IslandKind.LOW_BATTERY.color)
        updateSaverButton()
    }

    private fun updateSaverButton() {
        val on = window.repository.isBatterySaverEnabled()
        saver.set(
            context.getString(if (on) R.string.rr_island_battery_saver_on else R.string.rr_island_battery_saver),
            null, true)
        saver.fill = if (on) BUTTON else RED
        saver.tint = if (on) TEXT else Color.WHITE
    }
}

/** Opt-in Do Not Disturb card: active filter summary, Turn off, and Settings. */
class DndCard : IslandCard() {
    private lateinit var title: TextView
    private lateinit var status: TextView

    override fun build(item: IslandItem): View {
        val column = column(14f)
        val top = stack(2f)
        title = text(17f, 700, IslandKind.DND.color)
        status = text(14f, color = MUTED)
        top.addView(title)
        top.addView(status)
        column.addView(top)

        val actions = row(10f)
        val off = button(context.getString(R.string.now_bar_turn_off),
            fill = IslandKind.DND.color, tint = ink(IslandKind.DND.color)) {
            window.repository.turnOffDnd()
            window.close()
        }
        val settingsBtn = button(context.getString(R.string.rr_island_bt_settings)) {
            window.repository.openDndSettings()
            window.dismissNow()
        }
        actions.addView(off, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        actions.addView(settingsBtn, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        column.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        title.text = item.title
        status.text = item.text ?: ""
    }
}

/** Opt-in Clipboard copy card: shows non-sensitive preview or redacted label, with Dismiss. */
class ClipboardCard : IslandCard() {
    private lateinit var title: TextView
    private lateinit var preview: TextView

    override fun build(item: IslandItem): View {
        val column = column(12f)
        title = text(17f, 700, IslandKind.CLIPBOARD.color)
        preview = text(14f, color = MUTED, lines = 2)
        column.addView(title)
        column.addView(preview)
        val dismiss = button(context.getString(R.string.rr_island_hide_pill)) {
            window.repository.dismiss(this.item.key)
            window.close()
        }
        column.addView(dismiss, LinearLayout.LayoutParams(-1, actionHeightPx))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        title.text = item.title
        preview.text = item.text ?: ""
        preview.visibility = if (item.text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }
}
