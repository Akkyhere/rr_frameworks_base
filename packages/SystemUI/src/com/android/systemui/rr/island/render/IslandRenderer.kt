/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PathMeasure
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Draws RR Island: the pill and its rim in each look, the two slots, the ring around the lens,
 * the music bars, the bubble and the sliver beyond it. Stateless apart from its style and caches;
 * [IslandScene] decides where things are and how far along they are.
 */
class IslandRenderer(context: Context) {
    private val res = context.resources
    private val density = res.displayMetrics.density

    /** One of the LOOK_ constants. */
    var look = LOOK_HALO
    var textColors = IslandTextColors()
    /**
     * What [LOOK_GLASS] stands on: [GLASS_TINT], a see-through tint with nothing blurred behind
     * it, for previews; [GLASS_FROSTED] or [GLASS_LIQUID], real glass the host draws behind each
     * body, Liquid's with a lit rim of its own; or [GLASS_OFF], black while nothing can blur.
     */
    var glass = GLASS_TINT
    /** One of the RIM_ constants. */
    var rimMode = RIM_ACTIVITY
    /** The accent rim and Neon's outline. */
    var accent = DEFAULT_ACCENT
    /** Music bars hold still. */
    var calmBars = false
    /** What the music sounds like, for bars that follow it; null for the loop. */
    var bands: SpectrumBands? = null
    /** One of [IslandSpectrum]'s styles; one too fine for the pill shows as bars. */
    var spectrumStyle = IslandSpectrum.BARS
    /** One of [SpectrumPalette]'s modes. */
    var spectrumColor = SpectrumPalette.ALBUM
    /** How far bars that follow the music are to rest, and to the loop while nothing is heard. */
    var barsRest = 0f
    var barsLoop = 0f
    /** Surface theme: [SURFACE_GLASS], [SURFACE_MONET] or [SURFACE_AMOLED]. */
    var surface = SURFACE_GLASS
    /** Glass and Monet take the cover's colour. */
    var albumTint = false
    /** Rim stroke and Neon glow strength scale (0.4f..1.6f). */
    var rimStrengthScale = 1f
    var glassRefraction = 0.5f
    var glassDispersion = 0.5f
    var glassRimWidthDp = 16f
    /** EdgeSweep color mode (0=activity, 1=accent, 2=prism, 3=white). */
    var sweepColorMode = EdgeSweep.SWEEP_COLOR_ACTIVITY
    /** EdgeSweep speed/style preset (0=crisp, 1=balanced, 2=silky, 3=double). */
    var sweepStyle = EdgeSweep.SWEEP_STYLE_BALANCED
    var batteryStyle = BATTERY_LEVEL
    var batteryWidth = dp(BATTERY_WIDTH_DEFAULT.toFloat())
    var batteryGap = dp(BATTERY_GAP_DEFAULT.toFloat())
    var batteryTint = BAR_TINT

    /** The capsule at a scale of 1, before a camera hole asks for more. */
    val designPillHeight = dp(30f)
    /**
     * Capsule height from the pill slider and the hole. The circle does not change this, so a
     * taller circle does not stretch the island longer.
     */
    var spanHeight = designPillHeight
    /** Drawn height: [spanHeight], or taller when the camera ring needs the room. */
    var pillHeight = designPillHeight
        set(value) {
            if (field == value) return
            field = value
            syncContentScale()
        }
    /** 1 matches the sliders' 100. Widens the capsule. */
    var pillScale = 1f
    /** 1 matches the thickness slider's 100. Lower thins the capsule vertically. */
    var thicknessScale = 1f
    /** 1 draws the circle on the camera cutout. Larger grows it; smaller tightens it. */
    var lensScale = 1f
    private var fitScale = 1f
    val dotSize = dp(20f)
    val minWidth: Float get() = dp(84f) * pillScale
    val maxWidth: Float get() = dp(200f) * pillScale
    val maxCornerWidth: Float get() = dp(168f) * pillScale
    /** A corner pill starts this far before the hole. */
    val cornerInset = dp(4f)
    val bubbleSize: Float get() = spanHeight.coerceIn(dp(18f), dp(42f))
    val bubbleGap = dp(6f)
    val moonWidth = dp(4f)
    val moonHeight: Float get() = dp(20f) * fitScale
    val moonGap = dp(3f)
    val stackPeek = dp(3.5f)
    /** The pill keeps this far from the clock and the system icons. */
    val clearance = dp(8f)
    val ringStroke = dp(2f)
    val leadInset = dp(7f)
    val trailInset = dp(10f)
    /** Between the lens and the content on either side. */
    val lensGap: Float get() = dp(12f) * pillScale
    /** Between a corner lens and the content after it. */
    val cornerGap: Float get() = dp(6f) * pillScale
    val ghostDot = dp(12f)

    private val slot: Float get() = dp(20f) * fitScale
    private val glyphSize: Float get() = dp(17f) * fitScale
    private val crest: Float get() = dp(16f) * fitScale
    private val gap = dp(6f)
    private val corner = dp(6f)
    private val rimWidth = dp(1.2f)
    private val neonWidth = dp(1.8f)
    private val barWidth = dp(3f)
    private val barGap = dp(2.5f)
    private val barMax: Float get() = dp(14f) * fitScale
    private val badgeHeight: Float get() = dp(18f) * fitScale
    private val callButton: Float get() = dp(20f) * fitScale

    private val semibold = Typeface.create(Typeface.DEFAULT, 600, false)
    private val bold = Typeface.create(Typeface.DEFAULT, 700, false)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val neon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = neonWidth
    }
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = ringStroke
    }
    private val battery = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val head = FloatArray(2)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(13f)
        typeface = semibold
        fontFeatureSettings = "tnum"
    }
    private val badgeText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11.5f)
        typeface = bold
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
    private val initialsText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(8.5f)
        typeface = bold
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
    /**
     * A title or text no wider than a long time always shows whole: a time, a score or a first
     * name, in any script. Anything longer may be cut short.
     */
    private var short = text.measureText("00:00:00")

    private val box = RectF()
    private val matrix = Matrix()
    private val arc = Path()
    private val track = Path()
    private val stackClip = Path()
    private val measure = PathMeasure()
    // A shader holds its bitmap, so a weak map would never let one go: keep a few.
    private val shaders = LruCache<Bitmap, BitmapShader>(SHADERS)
    private val rasters = WeakHashMap<Drawable, Bitmap>()
    private var tintColor = 0
    private var tint: BlendModeColorFilter? = null
    private val glassOptics by lazy { GlassOptics() }
    private var highlightShader: LinearGradient? = null
    private var highlightH = 0f
    private val prism by lazy { PrismRim() }
    private var lensShader: RadialGradient? = null
    private var lensKey = 0f
    private var monetFill = resolveMonetSurface(context)
    private val edgeSweep: EdgeSweep get() = EdgeSweep.shared(density)
    private val spectrum by lazy { IslandSpectrum(density) }
    private val palette by lazy { SpectrumPalette() }

    /** [bands] while the bars follow them. */
    val heard: SpectrumBands? get() = if (calmBars) null else bands
    /** Nothing of the bars is still falling on its own. */
    val barsResting: Boolean
        get() = spectrumStyle != IslandSpectrum.PEAKS || spectrum.resting

    fun refreshTheme(context: Context) {
        monetFill = resolveMonetSurface(context)
    }

    fun dp(v: Float) = v * density

    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, res.displayMetrics)

    private fun syncContentScale() {
        val next = (pillHeight / dp(26f)).coerceIn(0.68f, 1f)
        if (next == fitScale) return
        fitScale = next
        text.textSize = sp(13f) * (0.85f + 0.15f * next)
        badgeText.textSize = sp(11.5f) * next
        initialsText.textSize = sp(8.5f) * next
        short = text.measureText("00:00:00")
    }

    // Sizes

    /**
     * The camera ring's radius around a hole of [lensR], or around the pill's middle.
     * 100 keeps a 3 dp margin on the hole. Higher grows the circle. Lower tightens that
     * margin down to the hole without shrinking inside it.
     */
    fun ringRadius(lensR: Float): Float {
        if (lensR <= 0f) return dp(9.5f) * lensScale
        val margin = dp(3f) * ((lensScale - 0.7f) / 0.3f).coerceIn(0f, 1f)
        val grown = lensR * max(lensScale, 1f) + margin
        return max(grown, lensR)
    }

    /** In-pill camera ring radius, clamped to the drawn pill height when thinned. */
    fun pillRingRadius(lensR: Float): Float {
        val maxR = (pillHeight / 2f - ringStroke / 2f - dp(1f)).coerceAtLeast(dp(4f))
        return min(ringRadius(lensR), maxR)
    }

    /** Vertical stretch for an in-pill ring, trimmed first when the pill is thinned. */
    fun pillRingDy(lensR: Float, lensDy: Float): Float {
        if (lensDy <= 0f) return 0f
        val maxH = (pillHeight / 2f - ringStroke / 2f - dp(1f)).coerceAtLeast(dp(4f))
        return min(lensDy, (maxH - pillRingRadius(lensR)).coerceAtLeast(0f))
    }

    /** Raises the drawn pill so [ringRadius] fits, unless the user explicitly thinned the pill. */
    fun holdLens(lensR: Float) {
        if (lensR <= 0f) return
        if (thicknessScale < 1f) return
        val need = 2f * (ringRadius(lensR) + ringStroke / 2f + dp(1f))
        if (pillHeight < need) pillHeight = need
    }

    /** Half the width the lens and its ring keep clear in the middle of the pill. */
    fun lensHalf(lensR: Float): Float {
        val r = if (thicknessScale < 1f) {
            max(pillRingRadius(lensR), lensR * thicknessScale)
        } else {
            max(ringRadius(lensR), lensR)
        }
        return r + ringStroke / 2f + dp(1f)
    }

    fun leadSlotWidth(f: IslandFace): Float = when (f.lead) {
        IslandFace.LEAD_NONE -> 0f
        IslandFace.LEAD_CREST -> crest
        else -> slot
    }

    /**
     * The leading slot plus the title after it, unclipped. With [essential], only what the pill
     * can't do without: a title longer than a short word may be cut short, so it doesn't count.
     */
    fun leadWidth(f: IslandFace, essential: Boolean = false): Float {
        val s = leadSlotWidth(f)
        val title = f.title?.takeIf { it.isNotEmpty() } ?: return s
        val w = text.measureText(title, 0, title.length)
        if (essential && w > short) return s
        return s + (if (s > 0f) gap else 0f) + w
    }

    /** The trailing slot, unclipped; with [essential], text longer than a short word doesn't count. */
    fun trailWidth(f: IslandFace, essential: Boolean = false): Float = when (f.trail) {
        IslandFace.TRAIL_TEXT -> {
            val t = f.text ?: ""
            val w = text.measureText(t, 0, t.length)
            (if (essential && w > short) 0f else w) + if (f.trailDrawable != null) gap + crest else 0f
        }
        IslandFace.TRAIL_BARS -> barWidth * 4 + barGap * 3
        IslandFace.TRAIL_BADGE -> badgeWidth(f.count)
        IslandFace.TRAIL_CALL -> callButtonsWidth(f)
        IslandFace.TRAIL_CHECK -> slot
        else -> 0f
    }

    private fun badgeWidth(count: Int) =
        maxOf(badgeHeight, badgeText.measureText(badge(count)) + dp(10f) * fitScale)

    private fun callButtonsWidth(f: IslandFace): Float {
        val n = (if (f.decline) 1 else 0) + (if (f.answer) 1 else 0)
        return if (n == 0) 0f else n * callButton + (n - 1) * gap
    }

    /** Where decline and answer sit when the trailing slot ends at [end]; empty when absent. */
    fun callButtons(f: IslandFace, end: Float, cy: Float, decline: RectF, answer: RectF) {
        decline.setEmpty()
        answer.setEmpty()
        if (f.trail != IslandFace.TRAIL_CALL) return
        var right = end
        if (f.answer) {
            answer.set(right - callButton, cy - callButton / 2f, right, cy + callButton / 2f)
            right -= callButton + gap
        }
        if (f.decline) decline.set(right - callButton, cy - callButton / 2f, right, cy + callButton / 2f)
    }

    /** The rim for [f] in this look and rim mode; 0 for none. */
    fun rimColor(f: IslandFace?): Int = when {
        f == null -> 0
        look == LOOK_NEON -> accent
        rimMode == RIM_ACCENT -> accent
        rimMode == RIM_GREY -> GREY_RIM
        rimMode == RIM_OFF -> 0
        rimMode == RIM_PRISM -> Color.WHITE
        else -> f.rim
    }

    /** What [f]'s body takes of its cover, for [IslandTint]; 0 for nothing. */
    fun tintOf(f: IslandFace?): Int =
        if (!albumTint || f == null || surface == SURFACE_AMOLED || look == LOOK_GHOST) 0 else f.deep

    // The pill and the bubble

    /** Real glass is behind the bodies: the host draws it, and they leave their fill out. */
    val onGlass: Boolean
        get() = look != LOOK_GHOST && surface == SURFACE_GLASS &&
            (glass == GLASS_FROSTED || glass == GLASS_LIQUID)

    /**
     * The body: real glass, translucent preview glass, Dynamic Monet dark tint, or pitch AMOLED,
     * in the cover's [tint]; then a goal's [flash] and the rim ([rim], or Neon's outline; Liquid
     * glass has its own), scaled by [rimStrengthScale] and faded by [rimAlpha]. Nothing in Ghost.
     */
    @JvmOverloads
    fun drawBody(c: Canvas, r: RectF, rim: Int, flash: Int, rimAlpha: Float, tint: Int = 0) {
        if (look == LOOK_GHOST) return
        drawBody(c, r, min(r.width(), r.height()) / 2f, rim, flash, rimAlpha, tint)
    }

    /** The same body with corners of [radius], in any look: a card's. */
    fun drawBody(c: Canvas, r: RectF, radius: Float, rim: Int, flash: Int, rimAlpha: Float, tint: Int) {
        val previewGlass = surface == SURFACE_GLASS && glass == GLASS_TINT
        val s = rimStrengthScale.coerceIn(0.4f, 1.6f)
        fill.shader = null
        if (!onGlass) {
            fill.color = when {
                previewGlass ->
                    IslandTint.over(GLASS_FILL, tint, IslandTint.GLASS, IslandTint.GLASS_ALPHA)
                surface == SURFACE_MONET -> IslandTint.over(monetFill, tint, IslandTint.SOLID)
                surface == SURFACE_AMOLED -> Color.BLACK
                else -> IslandTint.over(blend(monetFill, Color.BLACK, 0.35f), tint, IslandTint.SOLID)
            }
            c.drawRoundRect(r, radius, radius, fill)
        }
        if (Color.alpha(flash) > 0) {
            fill.color = flash
            c.drawRoundRect(r, radius, radius, fill)
        }
        val showHighlight = previewGlass || (look == LOOK_GLASS && !onGlass)
        val hlAlpha = (rimAlpha * (0.6f + 0.4f * s)).coerceIn(0f, 1f)
        val lit = previewGlass && glassOptics.draw(c, r, radius, dp(glassRimWidthDp),
            glassRefraction, glassDispersion, hlAlpha)
        if (showHighlight && !lit) {
            if (highlightShader == null || highlightH != pillHeight) {
                highlightH = pillHeight
                highlightShader = LinearGradient(0f, 0f, 0f, pillHeight / 2f,
                    0x59FFFFFF, 0, Shader.TileMode.CLAMP)
            }
            val shader = highlightShader!!
            matrix.setTranslate(0f, r.top)
            shader.setLocalMatrix(matrix)
            highlight.shader = shader
            highlight.alpha = (255 * hlAlpha).roundToInt()
            box.set(r)
            box.inset(dp(0.5f), dp(0.5f))
            c.drawRoundRect(box, radius - dp(0.5f), radius - dp(0.5f), highlight)
        }
        if (look == LOOK_NEON) {
            val nw = dp(neonWidthDpFor(s))
            neon.strokeWidth = nw
            neon.color = withAlpha(accent, (rimAlpha * (0.55f + 0.45f * s)).coerceIn(0f, 1f))
            neon.setShadowLayer(dp(6f * s), 0f, 0f,
                withAlpha(accent, (0.7f * rimAlpha * s).coerceIn(0f, 1f)))
            box.set(r)
            box.inset(nw / 2f, nw / 2f)
            c.drawRoundRect(box, radius - nw / 2f, radius - nw / 2f, neon)
            return
        }
        if (Color.alpha(rim) > 0 && rimAlpha > 0f &&
            !(look == LOOK_GLASS && onGlass && glass == GLASS_LIQUID)) {
            val rw = dp(rimWidthDpFor(s, rimMode))
            stroke.strokeWidth = rw
            stroke.color = scaleAlphaBoost(rim, rimAlpha * s)
            stroke.shader = if (rimMode == RIM_PRISM) prism.over(r) else null
            box.set(r)
            box.inset(rw / 2f, rw / 2f)
            c.drawRoundRect(box, radius - rw / 2f, radius - rw / 2f, stroke)
        }
    }

    /** Sweeps a perimeter light around [r] while [progress] is between 0 and 1. */
    @JvmOverloads
    fun drawSweep(
        c: Canvas,
        r: RectF,
        progress: Float,
        radius: Float = min(r.width(), r.height()) / 2f,
        alpha: Float = 1f,
        activityColor: Int = Color.WHITE,
    ) {
        if (look == LOOK_GHOST || progress < 0f || progress >= 1f || alpha <= 0f ||
            !c.isHardwareAccelerated) {
            return
        }
        val s = edgeSweep
        when (sweepColorMode) {
            EdgeSweep.SWEEP_COLOR_ACTIVITY -> s.setColor(activityColor, prism = false)
            EdgeSweep.SWEEP_COLOR_ACCENT -> s.setColor(accent, prism = false)
            EdgeSweep.SWEEP_COLOR_PRISM -> s.setColor(Color.WHITE, prism = true)
            else -> s.setColor(Color.WHITE, prism = false)
        }
        s.setStyle(sweepStyle)
        s.setProgress(progress, alpha)
        s.draw(c, r, radius, capsule = false)
    }

    /**
     * The two slots of [f] in the pill: the leading one from [leadStart], its title clipped at
     * [leadLimit]; the trailing one ending at [trailEnd], its text clipped at [trailLimit].
     * [age] is how long [f] has shown, for the lock that opens. Without [lead] or [trail] that
     * slot is left out.
     */
    fun drawContent(
        c: Canvas,
        f: IslandFace,
        cy: Float,
        leadStart: Float,
        leadLimit: Float,
        trailEnd: Float,
        trailLimit: Float,
        alpha: Float,
        now: Long,
        age: Long,
        lead: Boolean = true,
        trail: Boolean = true,
    ) {
        if (alpha <= 0f) return
        val slotW = leadSlotWidth(f)
        if (lead) {
            drawLead(c, f, leadStart + slotW / 2f, cy, slot, alpha, age)
            val title = f.title
            if (!title.isNullOrEmpty()) {
                val x = leadStart + slotW + if (slotW > 0f) gap else 0f
                drawText(c, title, x, leadLimit - x, cy,
                    textColors.resolve(IslandTextRole.PRIMARY, TITLE), alpha, end = false)
            }
        }
        if (!trail) return
        when (f.trail) {
            IslandFace.TRAIL_TEXT -> {
                var end = trailEnd
                f.trailDrawable?.let {
                    drawRound(c, raster(it, crest.toInt(), unmask = false), end - crest / 2f, cy, crest, crest / 2f, alpha)
                    end -= crest + gap
                }
                f.text?.let { drawText(c, it, end, end - trailLimit, cy,
                    textColors.resolve(f.textRole, f.textColor), alpha, end = true) }
            }
            IslandFace.TRAIL_BARS -> drawBars(c, f, trailEnd, cy, alpha, now)
            IslandFace.TRAIL_BADGE -> if (f.count > 0) drawBadge(c, f.count, trailEnd, cy, alpha)
            IslandFace.TRAIL_CALL -> drawCallButtons(c, f, trailEnd, cy, alpha)
            IslandFace.TRAIL_CHECK -> {
                val k = ((age - CHECK_AT) / CHECK_MS.toFloat()).coerceIn(0f, 1f)
                if (k > 0f) drawPartial(c, IslandGlyphs.CHECK, trailEnd - slot / 2f, cy, glyphSize, CHECK_GREEN, alpha, k)
            }
        }
    }

    /** The bubble: a circle in the pill's look with [f]'s leading visual or its ring. */
    fun drawBubble(c: Canvas, r: RectF, f: IslandFace, contentAlpha: Float, bodyAlpha: Float, now: Long, age: Long,
        tint: Int = 0) {
        if (bodyAlpha <= 0f) return
        if (bodyAlpha < 1f) c.saveLayerAlpha(r.left - dp(8f), r.top - dp(8f), r.right + dp(8f), r.bottom + dp(8f), (255 * bodyAlpha).roundToInt())
        drawBody(c, r, rimColor(f), 0, 1f, tint)
        if (contentAlpha > 0f) {
            val cx = r.centerX()
            val cy = r.centerY()
            val bScale = (r.height() / dp(30f)).coerceIn(0.6f, 1.15f)
            if (f.bubbleRing && f.ring >= 0f) {
                drawRing(c, cx, cy, dp(8f) * bScale, f.color, f.ring, contentAlpha)
            } else {
                drawLead(c, f, cx, cy, dp(22f) * bScale, contentAlpha, age, bubble = true)
            }
        }
        if (bodyAlpha < 1f) c.restore()
    }

    /** The sliver after the bubble that says more are waiting: grey, as it sits on the bar, not on glass. */
    fun drawMoon(c: Canvas, left: Float, cy: Float, alpha: Float) {
        if (alpha <= 0f) return
        fill.shader = null
        fill.color = withAlpha(MOON, alpha)
        box.set(left, cy - moonHeight / 2f, left + moonWidth, cy + moonHeight / 2f)
        c.drawRoundRect(box, moonWidth / 2f, moonWidth / 2f, fill)
    }

    /**
     * Stacked multi-capsule indicator behind the primary pill's trailing edge: up to two subtle
     * concentric capsule ears tinted by queued activities, clipped outside [r] so translucent
     * glass stays crystal clear.
     */
    fun drawStack(
        c: Canvas,
        r: RectF,
        layers: Int,
        color1: Int,
        color2: Int,
        toLeft: Boolean,
        alpha: Float,
    ) {
        if (look == LOOK_GHOST || layers <= 0 || alpha <= 0f || r.isEmpty) return
        val count = layers.coerceIn(1, 2)
        val mainRadius = min(r.width(), r.height()) / 2f
        val dir = if (toLeft) -1f else 1f
        val s = rimStrengthScale.coerceIn(0.4f, 1.6f)
        val prismatic = rimMode == RIM_PRISM && look != LOOK_NEON
        val rw = dp(rimWidthDpFor(s, if (prismatic) rimMode else RIM_ACTIVITY) * 0.9f)
        val baseFill = when {
            surface == SURFACE_AMOLED -> Color.BLACK
            surface == SURFACE_MONET -> monetFill
            else -> GLASS_FILL
        }
        c.save()
        stackClip.rewind()
        stackClip.addRoundRect(r, mainRadius, mainRadius, Path.Direction.CW)
        c.clipOutPath(stackClip)
        fill.shader = null
        stroke.strokeWidth = rw
        for (i in count downTo 1) {
            val vInset = min(dp(2.2f) * i, r.height() * 0.24f)
            val shift = dir * stackPeek * i
            box.set(r.left + shift, r.top + vInset, r.right + shift, r.bottom - vInset)
            if (box.height() <= dp(6f) || box.width() <= dp(6f)) continue
            val rad = min(box.width(), box.height()) / 2f
            val fade = (if (i == 1) 0.88f else 0.62f) * alpha
            fill.color = scaleAlpha(baseFill, fade)
            c.drawRoundRect(box, rad, rad, fill)
            val rawColor = if (i == 1) color1 else color2
            val rimTint = when {
                look == LOOK_NEON || rimMode == RIM_ACCENT -> accent
                rimMode == RIM_GREY -> GREY_RIM
                rimMode == RIM_OFF -> 0
                prismatic -> Color.WHITE
                rawColor != 0 -> withAlpha(rawColor, 0.55f)
                else -> GREY_RIM
            }
            if (Color.alpha(rimTint) > 0) {
                stroke.color = scaleAlphaBoost(rimTint, fade * s)
                stroke.shader = if (prismatic) prism.over(box) else null
                box.inset(rw / 2f, rw / 2f)
                c.drawRoundRect(box, (rad - rw / 2f).coerceAtLeast(0f),
                    (rad - rw / 2f).coerceAtLeast(0f), stroke)
            }
        }
        c.restore()
    }

    /**
     * Glass shows the camera hole that black hides: a black ring as wide as the camera ring
     * frames it, so it reads as a lens set into the glass and the rings draw on black. No wider
     * than [maxR], so it never sticks out of a pill that is still growing. Glass only, and only
     * around a hole of [lensR].
     */
    fun drawWell(c: Canvas, cx: Float, cy: Float, lensR: Float, dx: Float, maxR: Float, dy: Float = 0f) {
        val needsWell = onGlass || (surface == SURFACE_GLASS && glass == GLASS_TINT) ||
            surface == SURFACE_MONET
        if (look == LOOK_GHOST || !needsWell || lensR <= 0f || maxR <= 0f) return
        val r = min(max(lensHalf(lensR), lensR), maxR)
        val halfW = r + dx
        val halfH = min(r + dy, maxR)
        val rad = min(halfW, halfH)
        fill.shader = null
        fill.color = Color.BLACK
        c.drawRoundRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH, rad, rad, fill)
    }

    /** The camera ring: a track at 25% and an arc from 12 o'clock, clockwise, to [value]. */
    @JvmOverloads
    fun drawRing(
        c: Canvas, cx: Float, cy: Float, radius: Float, color: Int, value: Float, alpha: Float,
        dx: Float = 0f, dy: Float = 0f,
    ) {
        if (alpha <= 0f) return
        if (dy > 0f) {
            drawRoundRing(c, cx, cy, radius, dx, dy, color, value, alpha)
            return
        }
        if (dx > 0f) {
            drawStadiumRing(c, cx, cy, radius, dx, color, value, alpha)
            return
        }
        box.set(cx - radius, cy - radius, cx + radius, cy + radius)
        ring.color = withAlpha(color, 0.25f * alpha)
        c.drawOval(box, ring)
        if (value <= 0f) return
        ring.color = withAlpha(color, alpha)
        c.drawArc(box, -90f, 360f * value.coerceAtMost(1f), false, ring)
    }

    private fun drawStadiumRing(c: Canvas, cx: Float, cy: Float, radius: Float, dx: Float, color: Int, value: Float, alpha: Float) {
        track.rewind()
        track.moveTo(cx, cy - radius)
        box.set(cx + dx - radius, cy - radius, cx + dx + radius, cy + radius)
        track.arcTo(box, -90f, 180f, false)
        box.offset(-2f * dx, 0f)
        track.arcTo(box, 90f, 180f, false)
        track.close()
        ring.color = withAlpha(color, 0.25f * alpha)
        c.drawPath(track, ring)
        if (value <= 0f) return
        measure.setPath(track, false)
        arc.rewind()
        measure.getSegment(0f, measure.length * value.coerceAtMost(1f), arc, true)
        ring.color = withAlpha(color, alpha)
        c.drawPath(arc, ring)
    }

    /** A ring around a tall hole, or one that is both tall and wide. Starts wherever the path does. */
    private fun drawRoundRing(
        c: Canvas, cx: Float, cy: Float, radius: Float, dx: Float, dy: Float,
        color: Int, value: Float, alpha: Float,
    ) {
        val halfW = radius + dx
        val halfH = radius + dy
        val rad = min(halfW, halfH)
        track.rewind()
        box.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        track.addRoundRect(box, rad, rad, Path.Direction.CW)
        ring.color = withAlpha(color, 0.25f * alpha)
        c.drawPath(track, ring)
        if (value <= 0f) return
        measure.setPath(track, false)
        arc.rewind()
        measure.getSegment(0f, measure.length * value.coerceAtMost(1f), arc, true)
        ring.color = withAlpha(color, alpha)
        c.drawPath(arc, ring)
    }

    fun batteryColor(level: Float, plugged: Boolean): Int = when {
        batteryStyle == BATTERY_MONO -> batteryTint
        level <= BATTERY_LOW && !plugged -> CRIMSON
        batteryStyle == BATTERY_ACCENT -> accent
        batteryStyle == BATTERY_EMERALD -> if (plugged) EMERALD_PLUGGED else EMERALD
        level <= 20f -> CRIMSON
        level <= 35f -> blend(CRIMSON, AMBER, (level - 20f) / 15f)
        level <= 55f -> blend(AMBER, CHECK_GREEN, (level - 35f) / 20f)
        else -> CHECK_GREEN
    }

    fun drawBatteryRing(
        c: Canvas, cx: Float, cy: Float, radius: Float, dx: Float, dy: Float, width: Float,
        color: Int, value: Float, alpha: Float, headRoom: Float,
    ) {
        if (alpha <= 0f || radius <= 0f || width <= 0f) return
        val v = value.coerceIn(0f, 1f)
        val full = v >= BATTERY_FULL
        battery.strokeWidth = width
        battery.color = withAlpha(color, if (full) alpha else BATTERY_TRACK * alpha)
        if (dx <= 0f && dy <= 0f) {
            box.set(cx - radius, cy - radius, cx + radius, cy + radius)
            c.drawOval(box, battery)
            if (full || v <= 0f) return
            battery.color = withAlpha(color, alpha)
            c.drawArc(box, -90f, 360f * v, false, battery)
            val a = (2.0 * Math.PI * v - Math.PI / 2.0)
            head[0] = cx + radius * cos(a).toFloat()
            head[1] = cy + radius * sin(a).toFloat()
        } else {
            val halfW = radius + dx
            val halfH = radius + dy
            val d = 2f * min(halfW, halfH)
            track.rewind()
            track.moveTo(cx, cy - halfH)
            box.set(cx + halfW - d, cy - halfH, cx + halfW, cy - halfH + d)
            track.arcTo(box, -90f, 90f)
            box.offsetTo(cx + halfW - d, cy + halfH - d)
            track.arcTo(box, 0f, 90f)
            box.offsetTo(cx - halfW, cy + halfH - d)
            track.arcTo(box, 90f, 90f)
            box.offsetTo(cx - halfW, cy - halfH)
            track.arcTo(box, 180f, 90f)
            track.close()
            c.drawPath(track, battery)
            if (full || v <= 0f) return
            measure.setPath(track, false)
            arc.rewind()
            measure.getSegment(0f, measure.length * v, arc, true)
            battery.color = withAlpha(color, alpha)
            c.drawPath(arc, battery)
            measure.getPosTan(measure.length * v, head, null)
        }
        val halo = min(1.9f * width, headRoom)
        val dot = min(0.95f * width, headRoom)
        fill.shader = null
        if (halo > dot) {
            fill.color = withAlpha(color, 0.28f * alpha)
            c.drawCircle(head[0], head[1], halo, fill)
        }
        if (dot > width / 2f) {
            fill.color = withAlpha(color, alpha)
            c.drawCircle(head[0], head[1], dot, fill)
        }
    }

    /** Ghost: no pill, only the ring around the lens and a dot for who or what, scaled by [p]. */
    fun drawGhost(
        c: Canvas, lensX: Float, lensY: Float, lensR: Float, lensDx: Float, f: IslandFace,
        ringValue: Float, p: Float, alpha: Float, toLeft: Boolean, lensDy: Float = 0f,
    ) {
        if (p <= 0f || alpha <= 0f) return
        val r = ringRadius(lensR) * p.coerceAtMost(1.1f)
        val dx = lensDx * p.coerceAtMost(1.1f)
        val dy = lensDy * p.coerceAtMost(1.1f)
        if (ringValue >= 0f) {
            drawRing(c, lensX, lensY, r, f.color, ringValue, alpha, dx, dy)
        } else {
            ring.color = withAlpha(f.color, 0.7f * alpha)
            if (dx > 0f || dy > 0f) {
                val halfW = r + dx
                val halfH = r + dy
                val rad = min(halfW, halfH)
                c.drawRoundRect(lensX - halfW, lensY - halfH, lensX + halfW, lensY + halfH, rad, rad, ring)
            } else {
                c.drawCircle(lensX, lensY, r, ring)
            }
        }
        val size = ghostDot * p.coerceAtMost(1.1f)
        val cx = ghostDotX(lensX, lensR, lensDx, toLeft)
        val img = f.image
        if (img != null) {
            drawImage(c, img, cx - size / 2f, lensY - size / 2f, size, size / 2f, alpha)
        } else {
            fill.shader = null
            fill.color = withAlpha(f.color, alpha)
            c.drawCircle(cx, lensY, size / 2f, fill)
        }
    }

    fun ghostDotX(lensX: Float, lensR: Float, lensDx: Float, toLeft: Boolean): Float {
        val x = maxOf(lensX + lensDx + lensR + dp(14f),
            lensX + lensDx + ringRadius(lensR) + ringStroke + dp(4f) + ghostDot / 2f)
        return if (toLeft) 2f * lensX - x else x
    }

    /** A stand-in camera for previews, where there is no hole to frame. */
    @JvmOverloads
    fun drawLens(c: Canvas, cx: Float, cy: Float, r: Float, dx: Float = 0f, dy: Float = 0f) {
        if (dx > 0f || dy > 0f) {
            val halfW = r + dx
            val halfH = r + dy
            val rad = min(halfW, halfH)
            fill.shader = null
            fill.color = Color.BLACK
            c.drawRoundRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH, rad, rad, fill)
            if (dy == 0f) {
                c.save()
                c.translate(-dx, 0f)
                drawLens(c, cx, cy, r)
                c.translate(2f * dx, 0f)
                drawLens(c, cx, cy, r)
                c.restore()
            }
            return
        }
        val key = cx * 31f + cy * 17f + r
        val shader = lensShader?.takeIf { lensKey == key } ?: RadialGradient(cx - r * 0.28f,
            cy - r * 0.32f, r * 1.4f, intArrayOf(0xFF3A4150.toInt(), 0xFF0D0E12.toInt(), Color.BLACK),
            floatArrayOf(0f, 0.42f, 0.7f), Shader.TileMode.CLAMP).also {
            lensShader = it
            lensKey = key
        }
        fill.color = Color.BLACK
        fill.shader = shader
        c.drawCircle(cx, cy, r, fill)
        fill.shader = null
    }

    // Slots

    private fun drawLead(c: Canvas, f: IslandFace, cx: Float, cy: Float, size: Float, alpha: Float, age: Long, bubble: Boolean = false) {
        val half = size / 2f
        when (f.lead) {
            IslandFace.LEAD_GLYPH -> {
                val g = if (bubble) size * (16f / 22f) else glyphSize
                val d = f.drawable
                if (d != null) {
                    drawTinted(c, d, cx, cy, g, f.color, alpha)
                } else {
                    glyph.color = withAlpha(f.color, alpha)
                    IslandGlyphs.draw(c, f.glyph, cx, cy, g, glyph)
                }
            }
            IslandFace.LEAD_ART -> f.image?.let {
                drawImage(c, it, cx - half, cy - half, size, if (bubble) half else corner, alpha)
            }
            IslandFace.LEAD_PHOTO -> f.image?.let { drawImage(c, it, cx - half, cy - half, size, half, alpha) }
            IslandFace.LEAD_INITIALS -> {
                fill.shader = null
                fill.color = withAlpha(blend(f.color, Color.BLACK, 0.55f), alpha)
                c.drawCircle(cx, cy, half, fill)
                val initials = initials(f.title)
                if (initials.isNotEmpty()) {
                    initialsText.alpha = (255 * alpha).roundToInt()
                    c.drawText(initials, cx, baseline(initialsText, cy), initialsText)
                } else {
                    glyph.color = withAlpha(Color.WHITE, alpha)
                    IslandGlyphs.draw(c, IslandGlyphs.PHONE, cx, cy, half, glyph)
                }
            }
            IslandFace.LEAD_APP -> {
                val d = f.drawable
                val s = if (bubble) size * (20f / 22f) else size
                if (d != null) {
                    drawRound(c, raster(d, s.roundToInt(), unmask = true), cx, cy, s, if (bubble) s / 2f else corner, alpha)
                } else {
                    drawTile(c, f, cx, cy, s, alpha)
                }
            }
            IslandFace.LEAD_APP_DISC -> {
                val s = if (bubble) size * (20f / 22f) else size
                fill.shader = null
                fill.color = withAlpha(Color.WHITE, alpha)
                c.drawCircle(cx, cy, s / 2f, fill)
                f.drawable?.let {
                    val inner = s * 0.72f
                    drawRound(c, raster(it, inner.roundToInt(), unmask = false), cx, cy, inner, inner / 2f, alpha)
                }
            }
            IslandFace.LEAD_TILE -> drawTile(c, f, cx, cy, if (bubble) size * (20f / 22f) else size, alpha)
            IslandFace.LEAD_DOT -> {
                fill.shader = null
                fill.color = withAlpha(f.color, alpha)
                c.drawCircle(cx, cy, dp(5f) * fitScale, fill)
            }
            IslandFace.LEAD_LOCK -> drawLock(
                c, cx, cy, if (bubble) size * (17f / 22f) else glyphSize, alpha,
                ((age - LOCK_AT) / LOCK_MS.toFloat()).coerceIn(0f, 1f),
            )
            IslandFace.LEAD_CREST -> {
                val s = if (bubble) size * (20f / 22f) else crest
                val d = f.drawable
                if (d != null) {
                    drawRound(c, raster(d, s.roundToInt(), unmask = false), cx, cy, s, s / 2f, alpha)
                } else {
                    fill.shader = null
                    fill.color = withAlpha(f.color, alpha)
                    c.drawCircle(cx, cy, s / 2f, fill)
                }
            }
        }
    }

    private fun drawTile(c: Canvas, f: IslandFace, cx: Float, cy: Float, size: Float, alpha: Float) {
        fill.shader = null
        fill.color = withAlpha(if (f.tile != 0) f.tile else f.color, alpha)
        box.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
        c.drawRoundRect(box, corner, corner, fill)
        val inner = size * 0.7f
        val img = f.image
        when {
            img != null -> drawImage(c, img, cx - inner / 2f, cy - inner / 2f, inner, 0f, alpha)
            f.drawable != null -> drawTinted(c, f.drawable, cx, cy, inner, Color.WHITE, alpha)
            else -> {
                glyph.color = withAlpha(Color.WHITE, alpha)
                IslandGlyphs.draw(c, f.glyph, cx, cy, inner, glyph)
            }
        }
    }

    private fun drawLock(c: Canvas, cx: Float, cy: Float, size: Float, alpha: Float, open: Float) {
        glyph.color = withAlpha(Color.WHITE, alpha)
        IslandGlyphs.draw(c, IslandGlyphs.LOCK_BODY, cx, cy, size, glyph)
        val s = size / 24f
        c.save()
        c.translate(cx - size / 2f, cy - size / 2f)
        c.scale(s, s)
        // The shackle lifts and swings open around its left leg.
        c.translate(0f, -2.5f * open)
        c.rotate(-28f * open, 8f, 11f)
        IslandGlyphs.draw(c, IslandGlyphs.LOCK_SHACKLE, 12f, 12f, 24f, glyph)
        c.restore()
    }

    /** Glyph [id], drawn up to [k] of its length. */
    private fun drawPartial(c: Canvas, id: Int, cx: Float, cy: Float, size: Float, color: Int, alpha: Float, k: Float) {
        val path = IslandGlyphs.path(id) ?: return
        arc.reset()
        measure.setPath(path, false)
        measure.getSegment(0f, measure.length * k, arc, true)
        glyph.color = withAlpha(color, alpha)
        glyph.style = Paint.Style.STROKE
        glyph.strokeWidth = 2.4f
        glyph.strokeCap = Paint.Cap.ROUND
        glyph.strokeJoin = Paint.Join.ROUND
        val s = size / 24f
        c.save()
        c.translate(cx - size / 2f, cy - size / 2f)
        c.scale(s, s)
        c.drawPath(arc, glyph)
        c.restore()
    }

    private fun drawBars(c: Canvas, f: IslandFace, end: Float, cy: Float, alpha: Float, now: Long) {
        val heard = heard
        val n = IslandSpectrum.pillBands(spectrumStyle)
        var a = alpha
        if (heard != null) {
            palette.set(spectrumColor, accent, f.color, f.second)
            palette.drift(heard.phase)
            if (n > 0) {
                val w = barWidth * 4 + barGap * 3
                spectrum.line(c, spectrumStyle, heard, palette, end - w, cy - barMax / 2f, w, barMax, now,
                    n, alpha * (1f - barsLoop), compact = true)
                a *= barsLoop
                if (a <= 0f) return
            }
        }
        fill.shader = null
        val moving = f.playing && !calmBars
        var x = end - barWidth
        for (i in 3 downTo 0) {
            val still = dp(BAR_STILL[i]) * fitScale
            var h = if (moving) {
                val phase = ((now % BAR_PERIOD) / BAR_PERIOD.toFloat() + BAR_PHASES[i]) % 1f
                barMax * (0.35f + 0.65f * (0.5f - 0.5f * cos(phase * 2f * Math.PI.toFloat())))
            } else {
                still
            }
            if (heard != null && n == 0) {
                val live = dp(3f + 11f * heard.loudest(i, 4)) * fitScale
                h = (live + (still - live) * barsRest).let { it + (h - it) * barsLoop }
            }
            fill.color = withAlpha(if (heard != null) palette.at(i / 3f) else f.color, a)
            box.set(x, cy - h / 2f, x + barWidth, cy + h / 2f)
            c.drawRoundRect(box, barWidth / 2f, barWidth / 2f, fill)
            x -= barWidth + barGap
        }
    }

    private fun drawBadge(c: Canvas, count: Int, end: Float, cy: Float, alpha: Float) {
        val label = badge(count)
        val w = badgeWidth(count)
        fill.shader = null
        fill.color = withAlpha(BADGE_BLUE, alpha)
        box.set(end - w, cy - badgeHeight / 2f, end, cy + badgeHeight / 2f)
        c.drawRoundRect(box, badgeHeight / 2f, badgeHeight / 2f, fill)
        badgeText.color = withAlpha(textColors.resolve(IslandTextRole.SECONDARY, Color.WHITE), alpha)
        c.drawText(label, box.centerX(), baseline(badgeText, cy), badgeText)
    }

    private val declineBox = RectF()
    private val answerBox = RectF()

    private fun drawCallButtons(c: Canvas, f: IslandFace, end: Float, cy: Float, alpha: Float) {
        callButtons(f, end, cy, declineBox, answerBox)
        glyph.color = withAlpha(Color.WHITE, alpha)
        fill.shader = null
        if (!declineBox.isEmpty) {
            fill.color = withAlpha(DECLINE_RED, alpha)
            c.drawCircle(declineBox.centerX(), cy, callButton / 2f, fill)
            IslandGlyphs.draw(c, IslandGlyphs.CLOSE, declineBox.centerX(), cy, dp(12f) * fitScale, glyph)
        }
        if (!answerBox.isEmpty) {
            fill.color = withAlpha(ANSWER_GREEN, alpha)
            c.drawCircle(answerBox.centerX(), cy, callButton / 2f, fill)
            IslandGlyphs.draw(c, IslandGlyphs.PHONE, answerBox.centerX(), cy, dp(12f) * fitScale, glyph)
        }
    }

    /** [t] from [x] (or ending at [x]), cut short with an ellipsis to fit [avail]. */
    private fun drawText(c: Canvas, t: CharSequence, x: Float, avail: Float, cy: Float, color: Int, alpha: Float, end: Boolean) {
        if (avail < dp(10f)) return
        val shown = if (text.measureText(t, 0, t.length) <= avail) t
            else TextUtils.ellipsize(t, text, avail, TextUtils.TruncateAt.END)
        if (shown.isEmpty()) return
        text.color = withAlpha(color, alpha)
        text.textAlign = if (end) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(shown, 0, shown.length, x, baseline(text, cy), text)
    }

    // Images

    private fun drawImage(c: Canvas, b: Bitmap, left: Float, top: Float, size: Float, radius: Float, alpha: Float) {
        if (b.isRecycled) return
        val shader = shaders.get(b)
            ?: BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { shaders.put(b, it) }
        matrix.setScale(size / b.width, size / b.height)
        matrix.postTranslate(left, top)
        shader.setLocalMatrix(matrix)
        image.shader = shader
        image.alpha = (255 * alpha).roundToInt()
        box.set(left, top, left + size, top + size)
        if (radius > 0f) c.drawRoundRect(box, radius, radius, image) else c.drawRect(box, image)
        image.shader = null
    }

    /** [b] [size] wide around ([cx], [cy]), its corners rounded by [radius]. */
    fun drawRound(c: Canvas, b: Bitmap, cx: Float, cy: Float, size: Float, radius: Float, alpha: Float) =
        drawImage(c, b, cx - size / 2f, cy - size / 2f, size, radius, alpha)

    private fun drawTinted(c: Canvas, d: Drawable, cx: Float, cy: Float, size: Float, color: Int, alpha: Float) {
        val b = raster(d, size.roundToInt(), unmask = false)
        val opaque = color or 0xFF000000.toInt()
        if (tint == null || tintColor != opaque) {
            tint = BlendModeColorFilter(opaque, BlendMode.SRC_IN)
            tintColor = opaque
        }
        image.colorFilter = tint
        image.alpha = (255 * alpha).roundToInt()
        box.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
        c.drawBitmap(b, null, box, image)
        image.colorFilter = null
    }

    /**
     * [d] drawn once into a square and kept while [d] lives. Drawn from a copy, so the
     * shared drawable's bounds are left alone; [unmask] shows an adaptive icon square, to be
     * rounded off by the caller.
     */
    private fun raster(d: Drawable, size: Int, unmask: Boolean): Bitmap {
        val want = size.coerceAtLeast(1)
        rasters[d]?.takeIf { it.width >= want && it.width <= want * RASTER_REUSE }?.let { return it }
        val s = ceil(want * RASTER_HEADROOM).toInt()
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val copy = d.constantState?.newDrawable(res)?.mutate() ?: d
        if (unmask && copy is AdaptiveIconDrawable) {
            // Layers are 108 units with 72 showing: grow them so the 72 fill the square.
            val inset = (s * 0.25f).roundToInt()
            copy.background?.apply { setBounds(-inset, -inset, s + inset, s + inset) }?.draw(c)
            copy.foreground?.apply { setBounds(-inset, -inset, s + inset, s + inset) }?.draw(c)
        } else {
            copy.setBounds(0, 0, s, s)
            copy.draw(c)
        }
        rasters[d] = b
        return b
    }

    companion object {
        const val LOOK_HALO = 0
        const val LOOK_GLASS = 1
        const val LOOK_NEON = 2
        const val LOOK_GHOST = 3

        const val RIM_ACTIVITY = 0
        const val RIM_ACCENT = 1
        const val RIM_GREY = 2
        const val RIM_OFF = 3
        const val RIM_PRISM = 4

        const val GLASS_TINT = 0
        const val GLASS_FROSTED = 1
        const val GLASS_LIQUID = 2
        const val GLASS_OFF = 3

        const val SURFACE_GLASS = 0
        const val SURFACE_MONET = 1
        const val SURFACE_AMOLED = 2

        const val BATTERY_OFF = 0
        const val BATTERY_ALWAYS = 1
        const val BATTERY_CHARGING = 2
        const val BATTERY_LEVEL = 0
        const val BATTERY_ACCENT = 1
        const val BATTERY_EMERALD = 2
        const val BATTERY_MONO = 3
        const val BATTERY_WIDTH_MIN = 1
        const val BATTERY_WIDTH_MAX = 4
        const val BATTERY_WIDTH_DEFAULT = 2
        const val BATTERY_GAP_MIN = 0
        const val BATTERY_GAP_MAX = 8
        const val BATTERY_GAP_DEFAULT = 2
        const val BAR_TINT = 0xFFF0DEE0.toInt()
        private const val BATTERY_LOW = 15f
        private const val BATTERY_TRACK = 0.22f
        private const val BATTERY_FULL = 0.995f
        private const val CRIMSON = 0xFFFF003F.toInt()
        private const val AMBER = 0xFFF5A524.toInt()
        private const val EMERALD = 0xFF1ED69A.toInt()
        private const val EMERALD_PLUGGED = 0xFF3DF5B5.toInt()

        /** RR's red, for previews that have no theme to read. */
        const val DEFAULT_ACCENT = 0xFFFF0A4E.toInt()
        const val TITLE = 0xFFF4E9EB.toInt()
        const val CHECK_GREEN = 0xFF34D399.toInt()
        const val BADGE_BLUE = 0xFF1A73E8.toInt()
        const val DECLINE_RED = 0xFFE5484D.toInt()
        const val ANSWER_GREEN = 0xFF22A06B.toInt()
        private const val GLASS_FILL = 0x99180E12.toInt()
        const val DEFAULT_MONET_FILL = 0xFF1C1316.toInt()
        private const val GREY_RIM = 0x40959595
        private const val MOON = 0xFF4A4A4A.toInt()
        private const val SHADERS = 16
        private const val RASTER_HEADROOM = 1.25f
        private const val RASTER_REUSE = 1.5f

        /** The lock opens from 300 ms, the check draws from 550 ms. */
        const val LOCK_AT = 300L
        const val LOCK_MS = 250L
        const val CHECK_AT = 550L
        const val CHECK_MS = 300L
        /** The lock-and-check runs this long. */
        const val UNLOCK_MS = CHECK_AT + CHECK_MS

        private const val BAR_PERIOD = 900L
        private val BAR_PHASES = floatArrayOf(0f, 0.333f, 0.667f, 0.167f)
        private val BAR_STILL = floatArrayOf(7f, 14f, 10f, 5f)

        fun withAlpha(color: Int, alpha: Float): Int =
            (color and 0xFFFFFF) or ((255 * alpha.coerceIn(0f, 1f)).roundToInt() shl 24)

        fun scaleAlpha(color: Int, alpha: Float): Int =
            (color and 0xFFFFFF) or ((Color.alpha(color) * alpha.coerceIn(0f, 1f)).roundToInt() shl 24)

        fun scaleAlphaBoost(color: Int, factor: Float): Int =
            (color and 0xFFFFFF) or ((Color.alpha(color) * factor.coerceAtLeast(0f)).roundToInt().coerceIn(0, 255) shl 24)

        /** The prism rim is half as wide again as the plain ones. */
        fun rimWidthDpFor(scale: Float, mode: Int = RIM_ACTIVITY): Float {
            val s = scale.coerceIn(0.4f, 1.6f)
            val w = if (s <= 1f) {
                0.75f + (1.2f - 0.75f) * ((s - 0.4f) / 0.6f)
            } else {
                1.2f + (1.85f - 1.2f) * ((s - 1f) / 0.6f)
            }
            return if (mode == RIM_PRISM) w * 1.5f else w
        }

        fun neonWidthDpFor(scale: Float): Float {
            val s = scale.coerceIn(0.4f, 1.6f)
            return if (s <= 1f) {
                1.1f + (1.8f - 1.1f) * ((s - 0.4f) / 0.6f)
            } else {
                1.8f + (2.6f - 1.8f) * ((s - 1f) / 0.6f)
            }
        }

        fun resolveMonetSurface(context: Context): Int = runCatching {
            val neutral950 = blend(
                context.getColor(android.R.color.system_neutral1_900),
                Color.BLACK,
                0.45f,
            )
            val accent900 = context.getColor(android.R.color.system_accent1_900)
            blend(neutral950, accent900, 0.26f)
        }.getOrDefault(DEFAULT_MONET_FILL)

        /** [a] moved [k] of the way to [b], alpha included. */
        fun blend(a: Int, b: Int, k: Float): Int {
            val t = k.coerceIn(0f, 1f)
            fun ch(x: Int, y: Int) = (x + (y - x) * t).roundToInt()
            return Color.argb(ch(Color.alpha(a), Color.alpha(b)), ch(Color.red(a), Color.red(b)),
                ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
        }

        fun badge(count: Int) = if (count > 99) "99+" else count.toString()

        private fun baseline(p: Paint, cy: Float) = cy - (p.ascent() + p.descent()) / 2f

        private fun initials(title: CharSequence?): String =
            title?.toString()?.split(' ', '-')?.filter { it.firstOrNull()?.isLetter() == true }
                ?.take(2)?.joinToString("") { it.substring(0, 1) }?.uppercase() ?: ""
    }
}
