/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.qsmotion

object QsMotionSettings {
    const val MOTION = "rr_qs_motion"
    const val MIX = "rr_qs_motion_mix"
    const val PAGES = "rr_qs_page_motion"
    const val TOUCH = "rr_qs_touch_motion"
    const val TUNE = "rr_qs_motion_tune"
    const val PULL = "rr_qs_motion_pull"

    const val DEFAULT_BOUNCE = 50
    const val DEFAULT_SPEED = 100
    const val MIN_SPEED = 60
    const val MAX_SPEED = 150

    fun tune(bounce: Int, speed: Int): String = "$bounce,$speed"

    fun bounce(tune: String?): Int =
        tune?.substringBefore(',')?.toIntOrNull()?.coerceIn(0, 100) ?: DEFAULT_BOUNCE

    fun speed(tune: String?): Int =
        tune?.substringAfter(',', "")?.toIntOrNull()?.coerceIn(MIN_SPEED, MAX_SPEED)
            ?: DEFAULT_SPEED
}

enum class QsMotionShape(val id: String, val pivotX: Float, val pivotY: Float) {
    FADE("fade", .5f, .5f),
    SQUISH("squish", .5f, 0f),
    SLIDE("slide", .5f, 0f),
    DROP("drop", .5f, .5f),
    ZOOM("zoom", .5f, .5f),
    UNFOLD("unfold", .5f, .5f),
    RISE("rise", .5f, 1f),
    FLIP("flip", .5f, 0f),
    DEAL("deal", .5f, .5f),
    ORIGIN("origin", .5f, .5f);

    val flatForSlider: QsMotionShape
        get() =
            when (this) {
                FLIP,
                DEAL,
                RISE,
                UNFOLD,
                DROP -> SLIDE
                else -> this
            }

    companion object {
        val MIXABLE = listOf(FADE, SLIDE, DROP, ZOOM, UNFOLD, RISE, FLIP, DEAL)

        fun of(id: String?): QsMotionShape? = entries.firstOrNull { it.id == id }
    }
}

enum class QsMotionOrder(val id: String, val spread: Float) {
    TOGETHER("together", 0f),
    ROWS("rows", .40f),
    COLS("cols", .36f),
    DIAG("diag", .46f),
    DEAL("deal", .58f),
    FINGER("finger", .36f),
    BARS("bars", .30f);

    companion object {
        fun of(id: String?): QsMotionOrder? = entries.firstOrNull { it.id == id }
    }
}

enum class QsMotionFollow {
    ALL,
    ROW,
    FINGER,
    COL,
}

/**
 * The spring behind a motion. settle is the spring the whole panel comes to a stop on once the
 * finger is gone (none: it follows the shade), and the rest is the spring each tile follows the
 * panel with: damping and response in seconds at both ends of [follow], amp the dp a tile trails
 * per panel of lag.
 */
enum class QsMotionFeel(
    val id: String,
    val settleZ: Float,
    val settleR: Float,
    val amp: Float,
    val squash: Float,
    val tug: Float,
    val follow: QsMotionFollow?,
    val z0: Float,
    val z1: Float,
    val r0: Float,
    val r1: Float,
    val couple: Float,
) {
    SMOOTH("smooth", 0f, 0f, 0f, 0f, 0f, null, 1f, 1f, .3f, .3f, 0f),
    SPRINGY("springy", .80f, .34f, 70f, 0f, 0f, QsMotionFollow.ALL, .62f, .62f, .24f, .24f, 0f),
    TRAIL("trail", 0f, 0f, 60f, 0f, 0f, QsMotionFollow.ROW, .80f, .95f, .18f, .34f, 0f),
    WOBBLY("wobbly", 0f, 0f, 96f, 1f, .22f, QsMotionFollow.FINGER, .42f, .34f, .20f, .42f, 46f),
    WHIP("whip", .56f, .34f, 100f, .7f, 0f, QsMotionFollow.ROW, .58f, .46f, .22f, .40f, 0f),
    BARS("bars", 0f, 0f, 80f, 0f, 0f, QsMotionFollow.COL, .32f, .32f, .34f, .34f, 0f);

    companion object {
        fun of(id: String?): QsMotionFeel? = entries.firstOrNull { it.id == id }
    }
}

enum class QsMotionPages(val id: String) {
    SLIDE("slide"),
    DEPTH("depth"),
    CUBE("cube"),
    STACK("stack"),
    TILT("tilt"),
    JELLY("jelly");

    companion object {
        fun of(id: String?): QsMotionPages = entries.firstOrNull { it.id == id } ?: SLIDE
    }
}

enum class QsMotionTouch(
    val id: String,
    val downZ: Float,
    val downR: Float,
    val upZ: Float,
    val upR: Float,
    val kick: Float,
    val nudge: Float,
) {
    STOCK("stock", 1f, .2f, 1f, .2f, 0f, 0f),
    SINK("sink", .99f, .15f, .99f, .30f, 0f, 0f),
    JELLY("jelly", .60f, .16f, .26f, .34f, 0f, 0f),
    POP("pop", .90f, .14f, .38f, .30f, -13f, 150f);

    companion object {
        fun of(id: String?): QsMotionTouch = entries.firstOrNull { it.id == id } ?: STOCK
    }
}

class QsMotionSpec(
    val id: String,
    val shape: QsMotionShape,
    val order: QsMotionOrder,
    val feel: QsMotionFeel,
    val shapeA: QsMotionShape = shape,
    val stretch: Boolean = false,
    val ripple: Boolean = false,
    val stock: Boolean = false,
    val origin: Boolean = false,
) {
    val mix: String
        get() = "${shape.id},${order.id},${feel.id}"

    companion object {
        const val MIX = "mix"

        val STOCK =
            QsMotionSpec(
                "stock",
                QsMotionShape.FADE,
                QsMotionOrder.TOGETHER,
                QsMotionFeel.SMOOTH,
                shapeA = QsMotionShape.SQUISH,
                stock = true,
            )

        val PRESETS =
            listOf(
                STOCK,
                QsMotionSpec(
                    "wobbly",
                    QsMotionShape.SLIDE,
                    QsMotionOrder.FINGER,
                    QsMotionFeel.WOBBLY,
                ),
                QsMotionSpec("fling", QsMotionShape.DROP, QsMotionOrder.ROWS, QsMotionFeel.WHIP),
                QsMotionSpec(
                    "elastic",
                    QsMotionShape.ZOOM,
                    QsMotionOrder.TOGETHER,
                    QsMotionFeel.TRAIL,
                    stretch = true,
                ),
                QsMotionSpec(
                    "cascade",
                    QsMotionShape.UNFOLD,
                    QsMotionOrder.ROWS,
                    QsMotionFeel.SMOOTH,
                ),
                QsMotionSpec("eq", QsMotionShape.RISE, QsMotionOrder.BARS, QsMotionFeel.BARS),
                QsMotionSpec("deal", QsMotionShape.DEAL, QsMotionOrder.DEAL, QsMotionFeel.SPRINGY),
                QsMotionSpec("flap", QsMotionShape.FLIP, QsMotionOrder.DIAG, QsMotionFeel.SPRINGY),
                QsMotionSpec(
                    "pulse",
                    QsMotionShape.ZOOM,
                    QsMotionOrder.TOGETHER,
                    QsMotionFeel.SMOOTH,
                    ripple = true,
                ),
                QsMotionSpec(
                    "origin",
                    QsMotionShape.ORIGIN,
                    QsMotionOrder.TOGETHER,
                    QsMotionFeel.SMOOTH,
                    origin = true,
                ),
            )

        fun mix(shape: QsMotionShape, order: QsMotionOrder, feel: QsMotionFeel) =
            QsMotionSpec(MIX, shape, order, feel)

        fun of(id: String?, mix: String?): QsMotionSpec {
            if (id == MIX) {
                val parts = mix?.split(',') ?: emptyList()
                val shape =
                    QsMotionShape.of(parts.getOrNull(0))?.takeIf { it in QsMotionShape.MIXABLE }
                val order = QsMotionOrder.of(parts.getOrNull(1))
                val feel = QsMotionFeel.of(parts.getOrNull(2))
                return if (shape != null && order != null && feel != null) {
                    mix(shape, order, feel)
                } else {
                    STOCK
                }
            }
            return PRESETS.firstOrNull { it.id == id } ?: STOCK
        }
    }
}

/** Plays open, expand, a pull past the end and close the way the shade does, for previews. */
class QsMotionDemo(private val period: Float = 4.9f) {
    var open = 0f
        private set

    var expand = 0f
        private set

    var clock = 0f
        private set

    var over = 0f
        private set

    var pulling = false
        private set

    private var from = 0f
    private var to = 0f
    private var since = 0f

    fun restart() {
        clock = 0f
        from = 0f
        to = 0f
        since = 0f
        open = 0f
        expand = 0f
        over = 0f
        pulling = false
    }

    fun rest() {
        restart()
        open = 1f
        expand = 1f
    }

    fun advance(dt: Float) {
        val before = clock
        clock += dt
        for (i in AT.indices) if (before < AT[i] && clock >= AT[i]) go(TARGET[i])
        if (clock >= period) {
            clock -= period
            from = 0f
            to = 0f
            since = clock
        }
        val t = ((clock - since) / EASE_SECONDS).coerceIn(0f, 1f)
        val x = from + (to - from) * ease(t)
        open = x.coerceIn(0f, 1f)
        expand = (x - 1f).coerceIn(0f, 1f)
        val pull = (clock - PULL_AT) / PULL_SECONDS
        pulling = pull > 0f && pull < 1f
        over = if (pulling) PULL * kotlin.math.sin(pull * 1.5708f) else 0f
    }

    private fun go(target: Float) {
        from = open + expand
        to = target
        since = clock
    }

    private fun ease(t: Float): Float {
        var u = t
        repeat(6) {
            val x = 3f * (1f - u) * (1f - u) * u * .4f + 3f * (1f - u) * u * u * .2f + u * u * u - t
            val slope =
                3f * (1f - u) * (1f - u) * .4f + 6f * (1f - u) * u * (.2f - .4f) +
                    3f * u * u * (1f - .2f)
            if (kotlin.math.abs(slope) > 1e-6f) u = (u - x / slope).coerceIn(0f, 1f)
        }
        return 3f * (1f - u) * u * u + u * u * u
    }

    private companion object {
        const val EASE_SECONDS = .35f
        const val PULL_AT = 2.2f
        const val PULL_SECONDS = .4f
        const val PULL = .3f
        val AT = floatArrayOf(.25f, 1.5f, 3.5f)
        val TARGET = floatArrayOf(1f, 2f, 0f)
    }
}
