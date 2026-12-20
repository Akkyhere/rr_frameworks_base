/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import com.android.systemui.rr.island.render.IslandTextRole

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.android.systemui.rr.island.render.IslandGlyphs
import com.android.systemui.rr.island.render.IslandRenderer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A card's content, with what every card shares: the board's sizes, colours and type, and a
 * few views drawn by hand, so a card is a handful of views rather than a layout per kind.
 */
abstract class IslandCard : IslandCardWindow.Content() {
    protected lateinit var context: Context
        private set

    /** The item the views show. */
    protected lateinit var item: IslandItem
        private set

    /** The strip beside the camera names the app. */
    protected var named = false
        private set

    private var head: CardHead? = null
    private var density = 1f

    final override fun create(parent: ViewGroup, item: IslandItem): View {
        context = parent.context
        density = context.resources.displayMetrics.density
        this.item = item
        named = window.repository.settings.cardApp && item.packageName != null &&
            item.packageName != context.packageName
        if (named) head()
        val body = build(item)
        bind(null, item)
        bindHead()
        val head = head ?: return body
        return FrameLayout(context).apply {
            addView(body, FrameLayout.LayoutParams(-1, -2))
            addView(head, FrameLayout.LayoutParams(-1, window.topClearancePx))
        }
    }

    final override fun update(item: IslandItem) {
        val old = this.item
        this.item = item
        bind(old, item)
        bindHead()
    }

    /** The strip beside the camera, made when something goes in it. */
    protected fun head(): CardHead = head ?: CardHead(context, window, sidePadPx + dp(2f),
        picture(round = false, corner = 5.4f), text(13f, 600, SOFT), text(13f, color = SOFT))
        .also { head = it }

    private fun bindHead() {
        if (!named) return
        head().set(item.appIcon, window.repository.appLabel(item.packageName, ::bindHead), time(item))
    }

    /** What the strip beside the camera says at its end. */
    protected open fun time(item: IslandItem): CharSequence? = null

    override fun onGlassChanged(view: View, onGlass: Boolean) {
        rethemeGlass(view)
        bind(item, item)
    }

    internal fun rethemeSurface(v: View) {
        val targetFill = BUTTON
        if (v is CardButton && isNeutralFill(v.fill)) {
            v.fill = targetFill
        }
        rethemeDrawable(v.background, targetFill)
        v.invalidate()
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) rethemeSurface(v.getChildAt(i))
        }
    }

    private fun rethemeGlass(v: View) = rethemeSurface(v)

    private fun rethemeDrawable(d: Drawable?, targetFill: Int) {
        when (d) {
            is GradientDrawable -> {
                val c = d.color?.defaultColor
                if (c != null && isNeutralFill(c)) d.setColor(targetFill)
            }
            is RippleDrawable -> {
                for (i in 0 until d.numberOfLayers) {
                    if (d.getId(i) != android.R.id.mask) rethemeDrawable(d.getDrawable(i), targetFill)
                }
            }
        }
    }

    /** Builds the views; [bind] fills them right after. */
    protected abstract fun build(item: IslandItem): View

    /** Fills the views from [item]; [old] is what they showed, null the first time. */
    protected abstract fun bind(old: IslandItem?, item: IslandItem)

    protected fun dp(v: Float): Int = (v * density).roundToInt()

    protected val sidePadPx: Int get() = dp(SIDE * padScale)
    protected val bottomPadPx: Int get() = dp(BOTTOM * padScale)
    protected val actionHeightPx: Int get() = dp(buttonHeightDp)

    /** Top padding clearing the camera well at the current lens scale and card density. */
    protected fun topClearance(adjustDp: Float = 0f): Int = if (adjustDp == 0f) {
        window.topClearancePx
    } else {
        max(window.wellClearanceFloorPx, dp((TOP + adjustDp) * padScale))
    }

    /** The card's column, with the lens above its top. */
    protected fun column(gap: Float = GAP): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(sidePadPx, topClearance(), sidePadPx, bottomPadPx)
        gaps(gap)
    }

    protected fun row(gap: Float): LinearLayout = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        gaps(gap)
    }

    protected fun stack(gap: Float = 0f): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        if (gap > 0f) gaps(gap)
    }

    /** Spaces the shown children [gap] dp apart, scaled by card density. */
    protected fun LinearLayout.gaps(gap: Float) {
        val s = max(1, dp(gap * padScale))
        dividerDrawable = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setSize(s, s)
        }
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    }

    // A message card can replace its rows. Do not retain detached rows or typed replies.
    private data class Label(val role: IslandTextRole, val stock: Int)
    private val labels = java.util.WeakHashMap<TextView, Label>()
    private val controls = java.util.WeakHashMap<CardButton, Boolean>()
    protected val islandInk get() = window.repository.settings.textColors

    protected fun styleLabel(view: TextView, role: IslandTextRole, stock: Int) {
        val previous = labels[view]
        if (previous?.role != role || previous.stock != stock) labels[view] = Label(role, stock)
        val color = islandInk.resolve(role, stock)
        if (view.currentTextColor != color) view.setTextColor(color)
    }

    override fun onTextColorsChanged() {
        for ((view, label) in labels) {
            view.setTextColor(islandInk.resolve(label.role, label.stock))
        }
        for (control in controls.keys) {
            control.labelColor = islandInk.primary
            control.invalidate()
        }
    }

    /** Keep an inline clock independent from the surrounding detail text. */
    protected fun withClock(detail: CharSequence?, clock: String?, stock: Int): CharSequence {
        val line = listOfNotNull(detail, clock).joinToString(" · ")
        if (clock == null || (islandInk.timer == 0 && islandInk.secondary == 0)) return line
        return android.text.SpannableString(line).apply {
            setSpan(android.text.style.ForegroundColorSpan(islandInk.resolve(IslandTextRole.TIMER, stock)),
                length - clock.length, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    protected fun text(sp: Float, weight: Int = 400, color: Int = TEXT, lines: Int = 1,
        role: IslandTextRole = if (color == MUTED || color == SOFT) IslandTextRole.SECONDARY
            else IslandTextRole.PRIMARY) =
        TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = Typeface.create(Typeface.DEFAULT, weight, false)
            styleLabel(this, role, color)
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
        }

    protected fun button(
        label: CharSequence?,
        glyph: Path? = null,
        fill: Int = BUTTON,
        tint: Int = TEXT,
        showLabel: Boolean = glyph == null,
        onClick: () -> Unit,
    ) = CardButton(context).apply {
        controls[this] = true
        labelColor = islandInk.primary
        this.fill = fill
        this.tint = tint
        set(label, glyph, showLabel)
        setOnClickListener { onClick() }
    }

    /** A square picture, round or with [corner] dp corners. */
    protected fun picture(round: Boolean, corner: Float = 0f) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        val radius = dp(corner).toFloat()
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height,
                    if (round) min(view.width, view.height) / 2f else radius)
            }
        }
    }

    /**
     * [item]'s picture at card size: the photo or art, then for a [person] their initials, then
     * the app's icon, then its glyph on a tile. A hidden conversation shows only the app's icon.
     */
    protected fun bindPicture(view: ImageView, item: IslandItem, person: Boolean) {
        view.imageTintList = null
        view.background = null
        view.setPadding(0, 0, 0, 0)
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        val key = item.key
        val cached = if (item.sensitive) null else window.cardImage(item) { bitmap ->
            if (bitmap != null && this.item.key == key && !this.item.sensitive) view.setImageBitmap(bitmap)
        }
        val app = item.appIcon?.constantState?.newDrawable()
        when {
            cached != null -> view.setImageBitmap(cached)
            item.photo != null -> view.setImageBitmap(item.photo)
            item.art != null -> view.setImageBitmap(item.art)
            person && !item.sensitive -> view.setImageDrawable(InitialsDrawable(item.initials, item.color,
                if (item.kind == IslandKind.MESSAGE) CardGlyphs.message else CardGlyphs.phone))
            app != null -> view.setImageDrawable(app)
            item.icon != null -> {
                view.setImageDrawable(item.icon.constantState?.newDrawable()?.mutate())
                view.imageTintList = ColorStateList.valueOf(item.color)
                view.scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = view.layoutParams?.width?.let { it / 4 } ?: dp(13f)
                view.setPadding(pad, pad, pad, pad)
                view.background = GradientDrawable().apply { setColor(BUTTON) }
            }
            else -> view.setImageDrawable(InitialsDrawable("", item.color, CardGlyphs.of(item)))
        }
    }

    /** Up to three of the item's own buttons, evenly; [lead] fills the first in its colour. */
    protected fun bindActions(row: LinearLayout, old: IslandItem?, item: IslandItem, lead: Int = 0) {
        val titles = item.actions.take(MAX_ACTIONS).map { it.title.toString() }
        if (old != null && row.tag == titles) return
        row.tag = titles
        row.removeAllViews()
        titles.forEachIndexed { i, title ->
            val first = i == 0 && lead != 0
            val b = button(title, fill = if (first) lead else BUTTON, tint = if (first) ink(lead) else TEXT) {
                // The newest one: an app may swap the intent behind the same button.
                this.item.actions.getOrNull(i)?.let(window::perform)
            }
            row.addView(b, LinearLayout.LayoutParams(0, -1, 1f))
        }
        row.visibility = if (titles.isEmpty()) View.GONE else View.VISIBLE
    }

    companion object {
        const val SIDE = 20f
        const val TOP = 40f
        const val BOTTOM = 20f
        const val GAP = 16f
        const val MAX_ACTIONS = 3
        const val TEXT = 0xFFF0DEE0.toInt()
        const val MUTED = 0xFFA8969A.toInt()
        const val SOFT = 0xFFBFAAAE.toInt()

        /** The open card stands on glass: set before its content is made. */
        @JvmStatic
        var onGlass = false

        @JvmStatic
        var surfaceMode = IslandSettings.SURFACE_GLASS

        @JvmStatic
        var cardDensity = IslandSettings.DENSITY_STANDARD

        const val BUTTON_GLASS = 0x1FFFFFFF
        const val BUTTON_SOLID = 0xFF1F1A1B.toInt()
        const val BUTTON_AMOLED = 0xFF1A1A1C.toInt()
        const val TRACK_GLASS = 0x33FFFFFF
        private const val TRACK_SOLID = 0xFF2A2224.toInt()
        private const val TRACK_AMOLED = 0xFF28282C.toInt()

        private var monetButtonFill = BUTTON_SOLID
        private var monetTrackFill = TRACK_SOLID
        private var prevMonetButtonFill = BUTTON_SOLID

        val padScale: Float
            get() = when (cardDensity) {
                IslandSettings.DENSITY_COMPACT -> 0.82f
                IslandSettings.DENSITY_ROOMY -> 1.15f
                else -> 1f
            }

        val buttonHeightDp: Float
            get() = when (cardDensity) {
                IslandSettings.DENSITY_COMPACT -> 38f
                IslandSettings.DENSITY_ROOMY -> 50f
                else -> 44f
            }

        fun syncTheme(context: Context, onGlass: Boolean, surface: Int, densityMode: Int) {
            this.onGlass = onGlass
            this.surfaceMode = surface
            this.cardDensity = densityMode
            prevMonetButtonFill = monetButtonFill
            val baseMonet = IslandRenderer.resolveMonetSurface(context)
            monetButtonFill = runCatching {
                val accent800 = context.getColor(android.R.color.system_accent1_800)
                blend(blend(baseMonet, Color.WHITE, 0.08f), accent800, 0.16f)
            }.getOrDefault(blend(baseMonet, Color.WHITE, 0.09f))
            monetTrackFill = blend(monetButtonFill, Color.WHITE, 0.09f)
        }

        fun isNeutralFill(color: Int): Boolean =
            color == BUTTON_GLASS || color == BUTTON_SOLID || color == BUTTON_AMOLED ||
                color == monetButtonFill || color == prevMonetButtonFill

        /** Buttons, bubbles and icon tiles: see-through on glass, Monet-tinted, or dark neutral. */
        val BUTTON: Int
            get() = when {
                onGlass -> BUTTON_GLASS
                surfaceMode == IslandSettings.SURFACE_MONET -> monetButtonFill
                surfaceMode == IslandSettings.SURFACE_AMOLED -> BUTTON_AMOLED
                else -> BUTTON_SOLID
            }

        /** A bar's empty track. */
        val TRACK: Int
            get() = when {
                onGlass -> TRACK_GLASS
                surfaceMode == IslandSettings.SURFACE_MONET -> monetTrackFill
                surfaceMode == IslandSettings.SURFACE_AMOLED -> TRACK_AMOLED
                else -> TRACK_SOLID
            }

        const val RED = 0xFFE5484D.toInt()
        const val GREEN = 0xFF22A06B.toInt()
        const val BLUE = 0xFF1A73E8.toInt()

        /** Dark ink on a light fill, as the board's play and pause; white where white reads better. */
        fun ink(fill: Int): Int =
            if (Color.luminance(fill) > 0.18f) blend(fill, Color.BLACK, 0.82f) else Color.WHITE

        /** [color] mixed towards [other] by [k]. */
        fun blend(color: Int, other: Int, k: Float): Int {
            fun mix(a: Int, b: Int) = (a + (b - a) * k).roundToInt()
            return Color.argb(mix(Color.alpha(color), Color.alpha(other)),
                mix(Color.red(color), Color.red(other)), mix(Color.green(color), Color.green(other)),
                mix(Color.blue(color), Color.blue(other)))
        }
    }
}

/** The cards' glyphs beside the pill's, on the same 24 unit grid. */
internal object CardGlyphs {
    val previous: Path? get() = IslandGlyphs.path(IslandGlyphs.PREVIOUS)
    val next: Path? get() = IslandGlyphs.path(IslandGlyphs.NEXT)
    val play: Path? get() = IslandGlyphs.path(IslandGlyphs.PLAY)
    val pause: Path? get() = IslandGlyphs.path(IslandGlyphs.PAUSE)
    val send: Path? get() = IslandGlyphs.path(IslandGlyphs.SEND)
    val headphones: Path? get() = IslandGlyphs.path(IslandGlyphs.HEADPHONES)
    val phone: Path? get() = IslandGlyphs.path(IslandGlyphs.PHONE)
    val hangUp: Path? get() = IslandGlyphs.path(IslandGlyphs.HANG_UP)
    val message: Path? get() = IslandGlyphs.path(IslandGlyphs.MESSAGE)
    val torch: Path? get() = IslandGlyphs.path(IslandGlyphs.TORCH)
    val bell: Path? get() = IslandGlyphs.path(IslandGlyphs.BELL)
    val vibrate: Path? get() = IslandGlyphs.path(IslandGlyphs.VIBRATE)
    val bellOff: Path? get() = IslandGlyphs.path(IslandGlyphs.BELL_OFF)
    val stopwatch: Path? get() = IslandGlyphs.path(IslandGlyphs.STOPWATCH)
    val screenRecord: Path? get() = IslandGlyphs.path(IslandGlyphs.SCREEN_RECORD)
    val bolt: Path? get() = IslandGlyphs.path(IslandGlyphs.BOLT)
    val buds: Path? get() = IslandGlyphs.path(IslandGlyphs.BUDS)
    val hotspot: Path? get() = IslandGlyphs.path(IslandGlyphs.HOTSPOT)
    val vpn: Path? get() = IslandGlyphs.path(IslandGlyphs.VPN)
    val cast: Path? get() = IslandGlyphs.path(IslandGlyphs.CAST)
    val lowBattery: Path? get() = IslandGlyphs.path(IslandGlyphs.LOW_BATTERY)
    val dnd: Path? get() = IslandGlyphs.path(IslandGlyphs.DND)
    val clipboard: Path? get() = IslandGlyphs.path(IslandGlyphs.CLIPBOARD)

    fun of(item: IslandItem): Path? = IslandGlyphs.path(when (item.kind) {
        IslandKind.INCOMING_CALL, IslandKind.CALL -> IslandGlyphs.PHONE
        IslandKind.SLIDER -> when (item.sliderMode) {
            IslandItem.SLIDER_RING -> IslandGlyphs.BELL
            IslandItem.SLIDER_VIBRATE -> IslandGlyphs.VIBRATE
            IslandItem.SLIDER_SILENT -> IslandGlyphs.BELL_OFF
            else -> IslandGlyphs.NONE
        }
        IslandKind.CHARGING -> IslandGlyphs.BOLT
        IslandKind.LOW_BATTERY -> IslandGlyphs.LOW_BATTERY
        IslandKind.DND -> IslandGlyphs.DND
        IslandKind.CLIPBOARD -> IslandGlyphs.CLIPBOARD
        IslandKind.NOW_PLAYING -> IslandGlyphs.NOW_PLAYING
        IslandKind.MESSAGE -> IslandGlyphs.MESSAGE
        IslandKind.SCREEN_RECORD -> IslandGlyphs.SCREEN_RECORD
        IslandKind.CAST -> IslandGlyphs.CAST
        IslandKind.NAVIGATION -> IslandGlyphs.TURN
        IslandKind.TIMER -> IslandGlyphs.TIMER
        IslandKind.STOPWATCH -> IslandGlyphs.STOPWATCH
        IslandKind.MUSIC -> IslandGlyphs.NOTE
        IslandKind.DOWNLOAD -> IslandGlyphs.DOWNLOAD
        IslandKind.BUDS -> IslandGlyphs.BUDS
        IslandKind.FLASHLIGHT -> IslandGlyphs.TORCH
        IslandKind.HOTSPOT -> IslandGlyphs.HOTSPOT
        IslandKind.VPN -> IslandGlyphs.VPN
        else -> IslandGlyphs.NONE
    })

    /** Strokes [path] [size] px wide from ([x], [y]), 2.2 units thick like the pill's. */
    fun draw(canvas: Canvas, path: Path, x: Float, y: Float, size: Float, paint: Paint) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size / 24f, size / 24f)
        canvas.drawPath(path, paint)
        canvas.restore()
    }
}

/** A card's button: a pill holding a glyph, a label or both, centred. */
class CardButton(context: Context) : View(context) {
    internal var labelColor = 0
    private val density = resources.displayMetrics.density
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val type = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
        typeface = Typeface.create(Typeface.DEFAULT, 700, false)
    }
    private val glyphSize = 20f * density
    private val pad = 18f * density
    private val gap = 8f * density
    private var glyph: Path? = null
    private var icon: Drawable? = null
    private var label: CharSequence? = null
    private var showLabel = true

    var fill = Color.TRANSPARENT
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** A neutral fill is see-through, for a body of any colour. */
    var clear = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var tint = Color.WHITE
        set(value) {
            if (field == value) return
            field = value
            icon?.setTint(value)
            invalidate()
        }

    init {
        isClickable = true
        isFocusable = true
        val mask = GradientDrawable().apply {
            cornerRadius = 1000f
            setColor(Color.WHITE)
        }
        foreground = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, mask)
    }

    /** What it holds; the [label] is its name for TalkBack either way. */
    fun set(label: CharSequence?, glyph: Path?, showLabel: Boolean) {
        this.label = label
        this.glyph = glyph
        this.showLabel = showLabel
        contentDescription = label
        requestLayout()
        invalidate()
    }

    /** The app's own icon in place of the glyph; null brings the label back. */
    fun setIcon(drawable: Drawable?) {
        icon = drawable?.mutate()?.apply { setTint(tint) }
        if (drawable == null && glyph == null) showLabel = true
        requestLayout()
        invalidate()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        invalidate()
    }

    private fun shownLabel() = if (showLabel) label else null

    private fun glyphWidth() = if (icon != null || glyph != null) glyphSize else 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val l = shownLabel()
        val g = glyphWidth()
        val t = l?.let { type.measureText(it, 0, it.length) } ?: 0f
        val hPad = pad * IslandCard.padScale
        val w = g + t + (if (g > 0f && l != null) gap else 0f) + 2 * hPad
        setMeasuredDimension(resolveSize(w.roundToInt(), widthMeasureSpec),
            resolveSize((IslandCard.buttonHeightDp * density).roundToInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val dim = if (isEnabled) 1f else 0.35f
        val neutral = IslandCard.isNeutralFill(fill)
        val resolvedFill = if (neutral) {
            if (clear) IslandCard.BUTTON_GLASS else IslandCard.BUTTON
        } else {
            fill
        }
        if (Color.alpha(resolvedFill) > 0) {
            body.color = resolvedFill
            canvas.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, body)
        }
        val g = glyphWidth()
        var l = shownLabel()
        val between = if (g > 0f && l != null) gap else 0f
        var t = l?.let { type.measureText(it, 0, it.length) } ?: 0f
        val room = w - 2 * min(pad, h / 2f) - g - between
        if (l != null && t > room) {
            l = TextUtils.ellipsize(l, type, max(0f, room), TextUtils.TruncateAt.END)
            t = type.measureText(l, 0, l.length)
        }
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val start = (w - g - between - t) / 2f
        val glyphX = if (rtl) w - start - g else start
        val textX = if (rtl) start else start + g + between
        val ink = scaleAlpha(tint, dim)
        if (g > 0f) {
            val top = (h - g) / 2f
            val d = icon
            if (d != null) {
                d.setBounds(glyphX.roundToInt(), top.roundToInt(), (glyphX + g).roundToInt(),
                    (top + g).roundToInt())
                d.alpha = (255 * dim).roundToInt()
                d.draw(canvas)
            } else {
                line.color = ink
                CardGlyphs.draw(canvas, glyph!!, glyphX, top, g, line)
            }
        }
        if (l != null) {
            type.color = if (labelColor != 0 && (neutral || Color.alpha(fill) == 0)) {
                scaleAlpha(labelColor, dim)
            } else {
                ink
            }
            canvas.drawText(l, 0, l.length, textX, h / 2f - (type.descent() + type.ascent()) / 2f, type)
        }
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    private fun scaleAlpha(color: Int, k: Float) =
        Color.argb((Color.alpha(color) * k).roundToInt(), Color.red(color), Color.green(color),
            Color.blue(color))
}

/**
 * The strip beside the camera: the app's icon and name at its start, a time or a button at its
 * end. A hole in a corner pushes its own side along; one in the middle parts them.
 */
class CardHead(
    context: Context,
    private val window: IslandCardWindow,
    private val side: Int,
    private val icon: ImageView,
    private val name: TextView,
    private val time: TextView,
) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private val hole = RectF()
    private val clear = (6f * density).roundToInt()
    private val gap = (7f * density).roundToInt()
    private var start = 0
    private var end = 0
    private var last: View = time
    private var past = 0
    private var shown: Drawable? = null

    init {
        addView(icon, LayoutParams((18f * density).roundToInt(), (18f * density).roundToInt()))
        addView(name, LayoutParams(-2, -2))
        addView(time, LayoutParams(-2, -2))
    }

    /** Holds [view] at the end in the time's place, [past] px further out. */
    fun hold(view: View, past: Int) {
        removeView(last)
        last = view
        this.past = past
        addView(view, LayoutParams(-2, -2))
    }

    fun set(icon: Drawable?, name: CharSequence?, time: CharSequence?) {
        if (shown !== icon) {
            shown = icon
            this.icon.setImageDrawable(icon?.constantState?.newDrawable())
        }
        if (!TextUtils.equals(this.name.text, name)) this.name.text = name
        if (!TextUtils.equals(this.time.text, time)) this.time.text = time
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, MeasureSpec.getSize(heightMeasureSpec))
        window.hole(hole)
        if (layoutDirection == LAYOUT_DIRECTION_RTL) {
            hole.set(w - hole.right, hole.top, w - hole.left, hole.bottom)
        }
        start = side
        end = w - side
        var left = end
        var right = start
        when {
            hole.isEmpty -> {}
            hole.centerX() < w * CORNER -> start = max(start, hole.right.roundToInt() + clear)
            hole.centerX() > w * (1f - CORNER) -> end = min(end, hole.left.roundToInt() - clear)
            else -> {
                left = hole.left.roundToInt() - clear
                right = hole.right.roundToInt() + clear
            }
        }
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        icon.measure(MeasureSpec.makeMeasureSpec(icon.layoutParams.width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(icon.layoutParams.height, MeasureSpec.EXACTLY))
        last.measure(if (last.visibility == GONE) atMost(0) else atMost(end + past - max(start, right)), any)
        val taken = last.measuredWidth
        val room = min(left, if (taken > 0) end + past - taken - 2 * gap else end)
        name.measure(atMost(room - start - icon.measuredWidth - gap), any)
    }

    private fun atMost(room: Int) = MeasureSpec.makeMeasureSpec(max(0, room), MeasureSpec.AT_MOST)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cy = if (hole.isEmpty) height / 2f else hole.centerY()
        place(icon, start, cy)
        place(name, start + icon.measuredWidth + gap, cy)
        place(last, end + past - last.measuredWidth, cy)
    }

    private fun place(view: View, x: Int, cy: Float) {
        val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - x - view.measuredWidth else x
        val top = (cy - view.measuredHeight / 2f).roundToInt()
        view.layout(left, top, left + view.measuredWidth, top + view.measuredHeight)
    }

    private companion object {
        /** A hole this far into either side is a corner camera. */
        const val CORNER = 0.3f
    }
}

/** Initials, else a glyph, on a dark shade of the activity colour: someone without a photo. */
class InitialsDrawable(private val initials: String, color: Int, private val glyph: Path?) : Drawable() {
    private val fill = Paint().apply { this.color = IslandCard.blend(color, Color.BLACK, 0.55f) }
    private val type = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, 700, false)
        textAlign = Paint.Align.CENTER
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.WHITE }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawRect(b, fill)
        if (initials.isNotEmpty()) {
            type.textSize = b.height() * 0.36f
            canvas.drawText(initials, b.exactCenterX(),
                b.exactCenterY() - (type.descent() + type.ascent()) / 2f, type)
        } else if (glyph != null) {
            val s = b.height() * 0.42f
            CardGlyphs.draw(canvas, glyph, b.exactCenterX() - s / 2f, b.exactCenterY() - s / 2f, s, line)
        }
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha
        type.alpha = alpha
        line.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
        type.colorFilter = colorFilter
        line.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** A thin rounded progress bar in the item's colour. */
class CardBar(context: Context) : View(context) {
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
        paint.color = IslandCard.TRACK
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        paint.color = color
        val w = max(height.toFloat(), width * value.coerceIn(0f, 1f))
        canvas.drawRoundRect(0f, 0f, w, height.toFloat(), r, r, paint)
    }
}

/** Children in rows [gap] apart, wrapping: the quick replies. */
class CardFlow(context: Context, private val gap: Int) : ViewGroup(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var line = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            measureChild(child, widthMeasureSpec, heightMeasureSpec)
            if (x > 0 && x + child.measuredWidth > room) {
                x = 0
                y += line + gap
                line = 0
            }
            x += child.measuredWidth + gap
            line = max(line, child.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
            resolveSize(y + line + paddingTop + paddingBottom, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val room = r - l - paddingLeft - paddingRight
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var x = 0
        var y = paddingTop
        var line = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val w = child.measuredWidth
            val h = child.measuredHeight
            if (x > 0 && x + w > room) {
                x = 0
                y += line + gap
                line = 0
            }
            val left = if (rtl) r - l - paddingRight - x - w else paddingLeft + x
            child.layout(left, y, left + w, y + h)
            x += w + gap
            line = max(line, h)
        }
    }
}
