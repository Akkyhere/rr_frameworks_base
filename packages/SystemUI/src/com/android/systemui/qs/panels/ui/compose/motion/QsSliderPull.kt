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
import androidx.compose.ui.input.pointer.pointerInput
import com.android.systemui.qs.panels.ui.compose.LocalQsPreviewTiles
import com.android.systemui.rr.qsmotion.QsMotionEngine
import com.android.systemui.rr.qsmotion.QsMotionSpring
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.flow.first

@Stable
class QsSliderPull(private val host: QsMotionHost) {
    var along by mutableFloatStateOf(1f)
        private set

    var across by mutableFloatStateOf(1f)
        private set

    var anchor by mutableFloatStateOf(0f)
        private set

    var vertical by mutableStateOf(false)
        private set

    private var loose by mutableStateOf(false)
    private var over = 0f
    private var alongV = 0f
    private var acrossV = 0f

    fun past(at: Float, length: Float, vertical: Boolean) {
        reach(
            when {
                at < 0f -> at
                at > length -> at - length
                else -> 0f
            },
            vertical,
        )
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
        over = 0f
        if (along != 1f || across != 1f) loose = true
    }

    private fun reach(over: Float, vertical: Boolean) {
        if (over == this.over) return
        this.over = over
        loose = false
        alongV = 0f
        acrossV = 0f
        this.vertical = vertical
        if (over != 0f) anchor = if (over > 0f) 0f else 1f
        along = 1f + STRETCH * QsMotionEngine.damped(over)
        across = 1f / along
    }

    suspend fun run() {
        while (true) {
            snapshotFlow { loose }.first { it }
            val a = host.engine.tuned(ALONG)
            val c = host.engine.tuned(ACROSS)
            var last = 0L
            while (true) {
                val now = withFrameNanos { it }
                if (!loose) break
                val frame = if (last == 0L) 1f / 120f else min((now - last) / 1e9f, MAX_FRAME)
                last = now
                var x = along
                var y = across
                var done = 0f
                while (frame - done > 1e-6f) {
                    val h = min(STEP, frame - done)
                    done += h
                    alongV += (a.stiffness * (1f - x) - a.damping * alongV) * h
                    x += alongV * h
                    acrossV += (c.stiffness * (1f - y) - c.damping * acrossV) * h
                    y += acrossV * h
                }
                if (abs(x - 1f) + abs(y - 1f) < REST && abs(alongV) + abs(acrossV) < REST_V) {
                    x = 1f
                    y = 1f
                    alongV = 0f
                    acrossV = 0f
                    loose = false
                }
                along = x
                across = y
            }
        }
    }

    private companion object {
        const val STRETCH = .2f
        const val STEP = 1f / 240f
        const val MAX_FRAME = .05f
        const val REST = .0005f
        const val REST_V = .005f
        val ALONG = QsMotionSpring.of(1f, 2f)
        val ACROSS = QsMotionSpring.of(1f, 1.8f)
    }
}

@Composable
fun rememberQsSliderPull(): QsSliderPull? {
    val motion =
        LocalQsMotion.current?.takeIf { it.origin && LocalQsPreviewTiles.current == null }
            ?: return null
    val pull = remember(motion) { QsSliderPull(motion) }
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

fun Modifier.qsSliderEnds(pull: QsSliderPull?): Modifier =
    if (pull == null) {
        this
    } else {
        pointerInput(pull) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                try {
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
