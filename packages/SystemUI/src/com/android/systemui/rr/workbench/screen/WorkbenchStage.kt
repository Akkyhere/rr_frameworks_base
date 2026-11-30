/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench.screen

import android.view.View
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.systemui.rr.workbench.WorkbenchMotion
import com.android.systemui.rr.workbench.WorkbenchSpring
import com.android.systemui.rr.workbench.screen.WorkbenchView.Companion.ADD
import kotlin.math.abs
import kotlin.math.min

internal class WorkbenchStage(private val kick: () -> Unit) {

    class Target(
        val key: Int,
        val slot: Int,
        val z: Int,
        quad: FloatArray,
        content: FloatArray,
        val radius: Float,
        val leashRadius: Float,
    ) {
        val quad = quad.copyOf(8)
        val content = content.copyOf(8)
    }

    private val actors = LinkedHashMap<Int, Actor>()
    private val tmp = FloatArray(8)
    private var shown = emptySet<Int>()
    private var view: View? = null
    private var screenW = 1

    fun attach(v: View) {
        view = v
        actors.values.forEach { it.bind(v) }
    }

    fun cancel() {
        actors.values.forEach { it.cancel() }
        actors.clear()
        shown = emptySet()
    }

    fun snap(targets: List<Target>, widthPx: Int) {
        screenW = widthPx.coerceAtLeast(1)
        val keep = HashSet<Int>(targets.size)
        for (t in targets) keep.add(t.key)
        shown = keep
        actors.keys.filter { it !in keep }.toList().forEach { actors.remove(it)?.cancel() }
        for (t in targets) actor(t.key).snap(t)
    }

    fun move(targets: List<Target>, spec: WorkbenchSpring, stagger: Boolean, widthPx: Int) {
        screenW = widthPx.coerceAtLeast(1)
        val keep = HashSet<Int>(targets.size)
        for (t in targets) keep.add(t.key)
        val previous = shown
        shown = keep
        actors.keys.filter { it !in keep }.toList().forEach { actors[it]?.fade() }
        for (t in targets) {
            val delay = if (stagger) WorkbenchMotion.STAGGER[t.slot.coerceIn(0, 4)] else 0L
            val existing = actors[t.key]
            val a = existing ?: actor(t.key).also {
                it.snap(t)
                it.alpha.snap(0f)
                if (t.key != ADD) it.scale.snap(WorkbenchMotion.REMOVE_SCALE)
            }
            val motion = if (t.key == ADD && t.key !in previous) ADD_FADE else spec
            a.go(t, motion, delay)
        }
    }

    fun enter(targets: List<Target>, widthPx: Int, heightPx: Int) {
        screenW = widthPx.coerceAtLeast(1)
        val keep = HashSet<Int>(targets.size)
        for (t in targets) keep.add(t.key)
        shown = keep
        actors.keys.filter { it !in keep }.toList().forEach { actors.remove(it)?.cancel() }
        for (t in targets) {
            val a = actor(t.key)
            if (t.slot == 0) {
                a.snap(full(t.key, screenW, heightPx.coerceAtLeast(1)))
            } else {
                a.snap(t)
                a.alpha.snap(0f)
                if (t.key != ADD) a.scale.snap(WorkbenchMotion.REMOVE_SCALE)
            }
            val delay = WorkbenchMotion.STAGGER[t.slot.coerceIn(0, 4)]
            a.go(t, if (t.key == ADD) ADD_FADE else WorkbenchMotion.ENTER, delay)
        }
    }

    fun exit(main: Int, widthPx: Int, heightPx: Int) {
        screenW = widthPx.coerceAtLeast(1)
        shown = setOf(main)
        actors.values.filter { it.key != main }.forEach { it.fade() }
        val a = actor(main)
        val target = full(main, screenW, heightPx.coerceAtLeast(1))
        a.go(target, WorkbenchMotion.EXIT, 0)
    }

    fun reap() {
        val it = actors.iterator()
        while (it.hasNext()) {
            val actor = it.next().value
            if (actor.key !in shown && actor.alpha.value <= GONE && !actor.running()) it.remove()
        }
    }

    fun busy(): Boolean = actors.values.any { it.running() }

    fun keys(): List<Int> = actors.keys.toList()

    fun slot(key: Int): Int = actors[key]?.slot ?: 0

    fun z(key: Int): Int = actors[key]?.z ?: 0

    fun radius(key: Int): Float = actors[key]?.radius?.value ?: 0f

    fun edgeTop(key: Int): Float {
        val a = actors[key] ?: return Float.MAX_VALUE
        return min(a.x[1].value, a.x[3].value)
    }

    fun visual(key: Int, out: FloatArray, contentOut: FloatArray = out): Float {
        val a = actors[key] ?: return 0f
        val k = a.scale.value
        var cx = 0f
        var cy = 0f
        for (i in 0 until 8 step 2) {
            cx += a.x[i].value
            cy += a.x[i + 1].value
        }
        cx /= 4f
        cy /= 4f
        for (i in 0 until 8 step 2) {
            out[i] = cx + (a.x[i].value - cx) * k
            out[i + 1] = cy + (a.x[i + 1].value - cy) * k
            if (contentOut !== out) {
                contentOut[i] = cx + (a.content[i].value - cx) * k
                contentOut[i + 1] = cy + (a.content[i + 1].value - cy) * k
            }
        }
        return a.alpha.value
    }

    fun contains(key: Int, px: Float, py: Float): Boolean {
        if (visual(key, tmp) < 0.5f) return false
        var left = tmp[0]
        var right = tmp[0]
        var top = tmp[1]
        var bottom = tmp[1]
        for (i in 2 until 8 step 2) {
            if (tmp[i] < left) left = tmp[i]
            if (tmp[i] > right) right = tmp[i]
            if (tmp[i + 1] < top) top = tmp[i + 1]
            if (tmp[i + 1] > bottom) bottom = tmp[i + 1]
        }
        return px >= left && px < right && py >= top && py < bottom
    }

    fun bake(key: Int, dx: Float, dy: Float) {
        actors[key]?.bake(dx, dy)
    }

    fun dismiss(key: Int, dx: Float, dy: Float) {
        val actor = actors[key] ?: return
        shown = shown - key
        actor.dismiss(dx, dy)
    }

    fun rawBounds(key: Int, out: FloatArray): Boolean {
        val a = actors[key] ?: return false
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        for (i in 0 until 8 step 2) {
            val x = a.x[i].value
            val y = a.x[i + 1].value
            if (!x.isFinite() || !y.isFinite()) return false
            if (x < left) left = x
            if (y < top) top = y
            if (x > right) right = x
            if (y > bottom) bottom = y
        }
        if (right - left < 1f || bottom - top < 1f) return false
        out[0] = left
        out[1] = top
        out[2] = right
        out[3] = bottom
        return true
    }

    fun place(key: Int, hideBars: Boolean): WorkbenchPlace? {
        val a = actors[key] ?: return null
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        for (i in 0 until 8 step 2) {
            val x = a.x[i].value
            val y = a.x[i + 1].value
            if (!x.isFinite() || !y.isFinite()) return null
            if (x < left) left = x
            if (y < top) top = y
            if (x > right) right = x
        }
        val scale = ((right - left) / screenW).takeIf { it.isFinite() && it > 0f } ?: return null
        val radius = a.leash.value
        if (!radius.isFinite()) return null
        return WorkbenchPlace(left, top, scale, radius, hideBars)
    }

    private fun actor(key: Int) = actors.getOrPut(key) {
        Actor(key).also { created -> view?.let { created.bind(it) } }
    }

    private fun full(key: Int, width: Int, height: Int): Target {
        val quad = floatArrayOf(
            0f, 0f,
            width.toFloat(), 0f,
            width.toFloat(), height.toFloat(),
            0f, height.toFloat(),
        )
        return Target(key, 0, 0, quad, quad, 0f, 0f)
    }

    private inner class Actor(val key: Int) {
        val x = Array(8) { channel(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS) }
        val content = Array(8) { channel(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS) }
        val alpha = channel(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA)
        val scale = channel(DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE)
        val radius = channel(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
        val leash = channel(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
        var slot = 0
        var z = 0

        fun bind(v: View) {
            x.forEach { it.bind(v) }
            content.forEach { it.bind(v) }
            alpha.bind(v)
            scale.bind(v)
            radius.bind(v)
            leash.bind(v)
        }

        fun cancel() {
            x.forEach { it.cancel() }
            content.forEach { it.cancel() }
            alpha.cancel()
            scale.cancel()
            radius.cancel()
            leash.cancel()
        }

        fun running(): Boolean = x.any { it.running } || content.any { it.running } ||
            alpha.running || scale.running || radius.running || leash.running

        fun snap(t: Target) {
            slot = t.slot
            z = t.z
            for (i in 0 until 8) x[i].snap(t.quad[i])
            for (i in 0 until 8) content[i].snap(t.content[i])
            alpha.snap(1f)
            scale.snap(1f)
            radius.snap(t.radius)
            leash.snap(t.leashRadius)
        }

        fun go(t: Target, spec: WorkbenchSpring, delay: Long) {
            slot = t.slot
            z = t.z
            for (i in 0 until 8) x[i].go(spec, t.quad[i], delay)
            for (i in 0 until 8) content[i].go(spec, t.content[i], delay)
            alpha.go(spec, 1f, delay)
            scale.go(spec, 1f, delay)
            radius.go(spec, t.radius, delay)
            leash.go(spec, t.leashRadius, delay)
        }

        fun fade() {
            if (key == ADD) {
                alpha.go(ADD_FADE, 0f, 0)
                scale.go(ADD_FADE, 1f, 0)
            } else {
                alpha.go(WorkbenchMotion.REMOVE, 0f, 0)
                scale.go(WorkbenchMotion.REMOVE, WorkbenchMotion.REMOVE_SCALE, 0)
            }
        }

        fun bake(dx: Float, dy: Float) {
            for (i in 0 until 8 step 2) {
                x[i].snap(x[i].value + dx)
                x[i + 1].snap(x[i + 1].value + dy)
                content[i].snap(content[i].value + dx)
                content[i + 1].snap(content[i + 1].value + dy)
            }
        }

        fun dismiss(dx: Float, dy: Float) {
            val spec = WorkbenchMotion.REMOVE
            for (i in 0 until 8 step 2) {
                x[i].go(spec, x[i].value + dx, 0)
                x[i + 1].go(spec, x[i + 1].value + dy, 0)
                content[i].go(spec, content[i].value + dx, 0)
                content[i + 1].go(spec, content[i + 1].value + dy, 0)
            }
            alpha.go(spec, 0f, 0)
            scale.go(spec, WorkbenchMotion.REMOVE_SCALE, 0)
        }
    }

    private fun channel(min: Float) = Channel(min, kick)

    private class Channel(min: Float, private val kick: () -> Unit) {
        private val holder = FloatValueHolder(0f)
        private val anim = SpringAnimation(holder).setMinimumVisibleChange(min).apply {
            addUpdateListener { _, _, _ -> kick() }
            addEndListener { _, canceled, _, _ -> if (!canceled) kick() }
        }
        private var pending: Runnable? = null
        private var view: View? = null

        val value: Float get() = holder.value
        val running: Boolean get() = anim.isRunning || pending != null

        fun bind(v: View) {
            view = v
        }

        fun cancel() {
            pending?.let { view?.removeCallbacks(it) }
            pending = null
            anim.cancel()
        }

        fun snap(v: Float) {
            cancel()
            holder.value = v
        }

        fun go(spec: WorkbenchSpring, to: Float, delayMs: Long) {
            val host = view ?: return
            pending?.let { host.removeCallbacks(it) }
            pending = null
            if (!anim.isRunning && abs(holder.value - to) <= anim.minimumVisibleChange) return
            val force = anim.spring ?: SpringForce(to).also { anim.spring = it }
            force.dampingRatio = spec.dampingRatio
            force.stiffness = spec.stiffness
            if (delayMs <= 0L) {
                anim.animateToFinalPosition(to)
                return
            }
            if (anim.isRunning) anim.cancel()
            val run = Runnable {
                pending = null
                anim.animateToFinalPosition(to)
                kick()
            }
            pending = run
            host.postDelayed(run, delayMs)
        }
    }

    private companion object {
        const val GONE = .02f
        val ADD_FADE = WorkbenchSpring(.2f, 0f)
    }
}
