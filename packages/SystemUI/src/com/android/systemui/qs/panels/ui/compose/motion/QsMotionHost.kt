/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.ui.compose.motion

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import com.android.systemui.qs.panels.shared.model.QsMotionConfig
import com.android.systemui.qs.panels.shared.model.TilePlacement
import com.android.systemui.rr.qsmotion.QsMotionEngine
import com.android.systemui.rr.qsmotion.QsMotionPages
import com.android.systemui.rr.qsmotion.QsMotionShape
import com.android.systemui.rr.qsmotion.QsMotionTile
import com.android.systemui.rr.qsmotion.QsMotionTouch
import kotlin.math.abs
import kotlinx.coroutines.flow.first

/** Runs the QS motion engine for the panel and hands each tile its place in it. */
@Stable
class QsMotionHost {
    val engine = QsMotionEngine()

    var frame by mutableIntStateOf(0)
        private set

    var custom by mutableStateOf(false)
        private set

    var touch by mutableStateOf(QsMotionTouch.STOCK)
        private set

    var pages by mutableStateOf(QsMotionPages.SLIDE)
        private set

    var stretch by mutableStateOf(false)
        private set

    var stacked by mutableStateOf(false)
        private set

    var origin by mutableStateOf(false)
        private set

    var overPull by mutableFloatStateOf(0f)
    var sheetHeight = 0f

    var open: () -> Float = { 1f }
    var expand: () -> Float = { 0f }
    var tracking: () -> Boolean = { false }
    var immediate: () -> Boolean = { false }
    var flight: () -> Int = { QsMotionEngine.FLIGHT_NONE }
    var split: () -> Boolean = { false }
    var pullX: () -> Float = { .5f }
    var pagePosition: (() -> Float)? = null

    private class Grid(val keys: List<Any>, val placements: List<TilePlacement>, val columns: Int)

    private val grids = HashMap<Int, Grid>()
    private var qqs: Set<Any> = emptySet()
    private var kicks by mutableIntStateOf(0)
    private var wasTracking = false
    private var resting = true
    private var metrics = FloatArray(6)

    fun apply(config: QsMotionConfig) {
        custom = !config.spec.stock
        stretch = config.spec.stretch
        stacked = custom && config.spec.shape != QsMotionShape.DEAL
        origin = config.spec.origin
        touch = config.touch
        pages = config.pages
        engine.pages = config.pages
        engine.touch = config.touch
        engine.setSpec(config.spec, config.bounce, config.speed)
        engine.setPull(config.pull)
        kicks++
    }

    fun setGrid(page: Int, keys: List<Any>, placements: List<TilePlacement>, columns: Int) {
        if (page == QQS_PAGE) {
            qqs = keys.toSet()
        } else {
            grids[page] = Grid(keys, placements, columns)
        }
        layout()
    }

    fun clearGrid(page: Int) {
        if (page == QQS_PAGE) qqs = emptySet() else grids.remove(page)
        layout()
    }

    fun setMetrics(
        width: Float,
        pitchX: Float,
        pitchY: Float,
        gapX: Float,
        gapY: Float,
        density: Float,
    ) {
        val m = metrics
        if (
            m[0] == width && m[1] == pitchX && m[2] == pitchY && m[3] == gapX && m[4] == gapY &&
                m[5] == density
        ) {
            return
        }
        metrics = floatArrayOf(width, pitchX, pitchY, gapX, gapY, density)
        engine.setMetrics(width, pitchX, pitchY, gapX, gapY, density, -60f * density, 44f * density)
    }

    fun press(key: Any, down: Boolean) {
        engine.press(key, down)
        kicks++
    }

    fun lean(key: Any, dx: Float, dy: Float) {
        engine.lean(key, dx, dy)
        kicks++
    }

    fun letGo(key: Any) {
        engine.letGo(key)
        kicks++
    }

    fun unmoved(key: Any, at: Offset, size: IntSize): Offset {
        val i = engine.indexOf(key)
        if (i < 0) return at
        val px = engine.pivotX(i) * size.width
        val py = engine.pivotY(i) * size.height
        return Offset(
            px + (at.x - px) * engine.sx[i] + engine.tx[i],
            py + (at.y - py) * engine.sy[i] + engine.ty[i],
        )
    }

    suspend fun run() {
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            val dt = if (last == 0L) 1f / 120f else (now - last) / 1e9f
            last = now
            tick(dt)
            if (!engine.awake) {
                last = 0L
                val settled = signature()
                snapshotFlow { signature() }.first { it != settled }
            }
        }
    }

    private fun tick(dt: Float) {
        val moving = tracking()
        if (resting || (moving && !wasTracking)) engine.setFinger(if (moving) pullX() else .5f)
        wasTracking = moving
        val both = split()
        engine.flight = flight()
        val over = if (stretch) QsMotionEngine.stretch(overPull, sheetHeight, metrics[5]) else 0f
        engine.step(dt, opened(both), expanded(both), moving, position(), over, both || immediate())
        resting = !engine.awake
        frame++
    }

    private fun position(): Float =
        if (pages == QsMotionPages.JELLY) pagePosition?.invoke() ?: 0f else 0f

    private fun opened(both: Boolean): Float = if (both) (open() * 2f).coerceAtMost(1f) else open()

    private fun expanded(both: Boolean): Float =
        if (both) (open() * 2f - 1f).coerceAtLeast(0f) else expand()

    private fun signature(): Signature {
        val both = split()
        return Signature(opened(both), expanded(both), position(), kicks, overPull)
    }

    private data class Signature(
        val open: Float,
        val expand: Float,
        val page: Float,
        val kicks: Int,
        val over: Float,
    )

    private fun layout() {
        val tiles = ArrayList<QsMotionTile>()
        for ((page, grid) in grids.entries.sortedBy { it.key }) {
            grid.placements.forEachIndexed { i, place ->
                val key = grid.keys.getOrNull(i) ?: return@forEachIndexed
                tiles.add(
                    QsMotionTile(key, page, place.column, place.row, place.columns, place.rows)
                )
            }
        }
        engine.setLayout(tiles, grids[0]?.columns ?: 4, qqs, slider = true)
        kicks++
    }

    companion object {
        const val QQS_PAGE = -1
    }
}

val LocalQsMotion = staticCompositionLocalOf<QsMotionHost?> { null }

val LocalQsMotionPage = compositionLocalOf { 0 }

fun Modifier.qsMotionTile(host: QsMotionHost, key: Any): Modifier = graphicsLayer {
    host.frame
    val engine = host.engine
    val i = engine.indexOf(key)
    if (i < 0) return@graphicsLayer
    translationX = engine.tx[i]
    translationY = engine.ty[i]
    scaleX = engine.sx[i]
    scaleY = engine.sy[i]
    rotationX = engine.rx[i]
    rotationZ = engine.rz[i]
    alpha = engine.alpha[i]
    transformOrigin = TransformOrigin(engine.pivotX(i), engine.pivotY(i))
    cameraDistance = TILE_CAMERA
    val layered = engine.layer[i]
    compositingStrategy =
        if (layered) CompositingStrategy.Offscreen else CompositingStrategy.ModulateAlpha
    colorFilter = if (layered) glowFilter(engine.glow[i]) else null
}

fun Modifier.qsMotionLean(host: QsMotionHost, key: Any): Modifier =
    pointerInput(host, key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            val from = host.unmoved(key, down.position, size)
            try {
                while (true) {
                    val change =
                        awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull {
                            it.id == down.id
                        } ?: break
                    if (
                        !change.pressed ||
                            change.isConsumed ||
                            change.isOutOfBounds(size, extendedTouchPadding)
                    ) {
                        break
                    }
                    val at = host.unmoved(key, change.position, size)
                    host.lean(key, at.x - from.x, at.y - from.y)
                }
            } finally {
                host.letGo(key)
            }
        }
    }

private fun glowFilter(glow: Float): ColorFilter? {
    val step = (glow * GLOW_STEPS).toInt().coerceAtMost(GLOW_STEPS)
    return if (step <= 0) null else GLOW[step - 1]
}

fun Modifier.qsMotionSheet(host: QsMotionHost): Modifier = graphicsLayer {
    host.frame
    host.sheetHeight = size.height
    val scale = host.engine.sheetScaleY
    if (scale != 1f) {
        scaleY = scale
        transformOrigin = TransformOrigin(.5f, 0f)
        compositingStrategy = CompositingStrategy.Offscreen
    }
}

fun Modifier.qsMotionPage(
    host: QsMotionHost,
    state: PagerState,
    index: Int,
    spacing: Float,
): Modifier = graphicsLayer {
    val pages = host.pages
    if (pages == QsMotionPages.SLIDE || pages == QsMotionPages.JELLY) return@graphicsLayer
    val o = (index - (state.currentPage + state.currentPageOffsetFraction)).coerceIn(-1f, 1f)
    if (o == 0f) return@graphicsLayer
    val pitch = size.width + spacing
    when (pages) {
        QsMotionPages.DEPTH ->
            if (o > 0f) {
                translationX = -o * pitch
                scaleX = 1f - .16f * o
                scaleY = 1f - .16f * o
                alpha = 1f - o
                transformOrigin = PAGE_ORIGIN
                compositingStrategy = CompositingStrategy.Offscreen
            }
        QsMotionPages.CUBE -> {
            rotationY = 78f * o
            transformOrigin = TransformOrigin(if (o < 0f) 1f else 0f, .5f)
            cameraDistance = PAGE_CAMERA
            compositingStrategy = CompositingStrategy.Offscreen
        }
        QsMotionPages.STACK ->
            if (o < 0f) {
                translationX = -o * pitch
                scaleX = 1f + .14f * o
                scaleY = 1f + .14f * o
                alpha = (1f + o * 1.1f).coerceIn(0f, 1f)
                transformOrigin = PAGE_ORIGIN
                compositingStrategy = CompositingStrategy.Offscreen
            }
        QsMotionPages.TILT -> {
            translationX = -o * pitch * .1f
            rotationY = 30f * o
            scaleX = 1f - abs(o) * .1f
            scaleY = 1f - abs(o) * .1f
            // Tilted in, a page beside the open one reaches past the pager's edge, so it fades
            // over the last of its turn: never seen, nor drawn, at rest.
            alpha = ((1f - abs(o)) / TILT_FADE).coerceAtMost(1f)
            transformOrigin = PAGE_ORIGIN
            cameraDistance = PAGE_CAMERA
            compositingStrategy = CompositingStrategy.Offscreen
        }
        else -> {}
    }
}

private val PAGE_ORIGIN = TransformOrigin(.5f, .35f)
private const val GLOW_STEPS = 32
private val GLOW =
    Array(GLOW_STEPS) {
        val white = (it + 1) * .3f / GLOW_STEPS
        ColorFilter.lighting(Color(1f - white, 1f - white, 1f - white), Color(white, white, white))
    }
private const val TILE_CAMERA = 14f
private const val PAGE_CAMERA = 20f
/** How much of a Tilt turn the page beside the open one takes to fade in or out. */
private const val TILT_FADE = .15f
