/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.ui.compose.motion

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import com.android.systemui.qs.panels.ui.compose.LocalQsPreviewTiles
import com.android.systemui.rr.qsmotion.QsMotionSpring
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first

@Stable
class QsSliderPull(private val host: QsMotionHost, density: Float) {
    val along: Float
        get() = 1f + ALONG * abs(stretch)

    val across: Float
        get() = 1f - ACROSS * abs(stretch)

    val anchor: Float
        get() = if (stretch > 0f) 0f else 1f

    val shift: Float
        get() = stretch * nudge

    var vertical by mutableStateOf(false)
        private set

    private var stretch by mutableFloatStateOf(0f)
    private var moving by mutableStateOf(false)
    private val limit = LIMIT * density
    private val firm = FIRM * density
    private val nudge = NUDGE * density
    private var held = false
    private var from = 0f
    private var over = 0f
    private var acc = 0f
    private var goal = 0f
    private var stretchV = 0f

    fun past(at: Float, length: Float, vertical: Boolean) {
        val over =
            when {
                at < 0f -> at
                at > length -> at - length
                else -> 0f
            }
        if (!held) {
            held = true
            from = over
            this.over = over
        }
        reach(over, vertical)
    }

    fun pushed(delta: Float, spill: Float, vertical: Boolean) {
        reach(
            when {
                spill != 0f -> over + spill
                over > 0f -> (over + delta).coerceAtLeast(0f)
                over < 0f -> (over + delta).coerceAtMost(0f)
                else -> 0f
            },
            vertical,
        )
    }

    fun release() {
        held = false
        over = 0f
        acc = 0f
        follow(0f)
    }

    private fun reach(over: Float, vertical: Boolean) {
        if (over == this.over) return
        val fresh = over * this.over <= 0f
        if (fresh) from = 0f
        val give = 1f - min(1f, abs(over - from) / firm)
        acc =
            when {
                fresh -> give * over
                over > 0f -> (acc + give * (over - this.over)).coerceAtLeast(0f)
                else -> (acc + give * (over - this.over)).coerceAtMost(0f)
            }
        this.over = over
        this.vertical = vertical
        follow(acc.coerceIn(-limit, limit) / limit)
    }

    private fun follow(goal: Float) {
        this.goal = goal
        if (stretch != goal || stretchV != 0f) moving = true
    }

    suspend fun run() {
        while (true) {
            snapshotFlow { moving }.first { it }
            val spring = host.engine.tuned(FOLLOW)
            var last = 0L
            while (moving) {
                val now = withFrameNanos { it }
                val frame = if (last == 0L) 1f / 120f else min((now - last) / 1e9f, MAX_FRAME)
                last = now
                var x = stretch
                var done = 0f
                while (frame - done > 1e-6f) {
                    val h = min(STEP, frame - done)
                    done += h
                    stretchV += (spring.stiffness * (goal - x) - spring.damping * stretchV) * h
                    x += stretchV * h
                }
                if (abs(goal - x) < REST && abs(stretchV) < REST_V) {
                    x = goal
                    stretchV = 0f
                    moving = false
                }
                stretch = x
            }
        }
    }

    private companion object {
        const val ORIGIN_DENSITY = 3f
        const val LIMIT = 280f / ORIGIN_DENSITY
        const val FIRM = 80f / .1314f / ORIGIN_DENSITY
        const val NUDGE = 12f / ORIGIN_DENSITY
        const val ALONG = .04411765f
        const val ACROSS = .13114753f
        const val STEP = 1f / 240f
        const val MAX_FRAME = .05f
        const val REST = .0005f
        const val REST_V = .005f
        val FOLLOW = QsMotionSpring(1f, sqrt(190f))
    }
}

@Composable
fun rememberQsSliderPull(): QsSliderPull? {
    val motion =
        LocalQsMotion.current?.takeIf { it.origin && LocalQsPreviewTiles.current == null }
            ?: return null
    val density = LocalDensity.current.density
    val pull = remember(motion, density) { QsSliderPull(motion, density) }
    LaunchedEffect(pull) { pull.run() }
    return pull
}

fun Modifier.qsSliderPull(pull: QsSliderPull?): Modifier =
    if (pull == null) {
        this
    } else {
        drawWithContent {
            val along = pull.along
            val across = pull.across
            if (along == 1f && across == 1f) {
                drawContent()
            } else {
                val upright = pull.vertical
                val end = pull.anchor
                val shift = pull.shift
                translate(if (upright) 0f else shift, if (upright) shift else 0f) {
                    scale(
                        if (upright) across else along,
                        if (upright) along else across,
                        Offset(
                            if (upright) size.width / 2f else size.width * end,
                            if (upright) size.height * end else size.height / 2f,
                        ),
                    ) {
                        this@drawWithContent.drawContent()
                    }
                }
            }
        }
    }

fun Modifier.qsSliderEnds(pull: QsSliderPull?): Modifier =
    if (pull == null) {
        this
    } else {
        pointerInput(pull) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                try {
                    pull.past(down.position.x, size.width.toFloat(), vertical = false)
                    while (true) {
                        val change =
                            awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (change.isConsumed) {
                            pull.past(change.position.x, size.width.toFloat(), vertical = false)
                        }
                    }
                } finally {
                    pull.release()
                }
            }
        }
    }
