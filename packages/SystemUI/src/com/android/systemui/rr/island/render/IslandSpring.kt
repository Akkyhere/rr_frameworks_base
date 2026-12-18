/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A damped spring of unit mass, solved in closed form so it lands the same at any frame rate.
 * Retargeting mid-flight keeps its velocity. Times are in ms on one clock of the caller's choice.
 */
class IslandSpring(
    private val stiffness: Float = STIFFNESS,
    private val dampingRatio: Float = DAMPING,
    /** Settled once both displacement and velocity (per second) are below this. */
    private val threshold: Float = 0.5f,
) {
    private var w0 = 0f
    private var zeta = 0f
    private var wd = 0f

    var value = 0f
        private set
    var target = 0f
        private set
    var running = false
        private set

    private var x0 = 0f
    private var v0 = 0f
    private var start = 0L

    init {
        tune(stiffness, dampingRatio)
    }

    private fun tune(stiffness: Float, dampingRatio: Float) {
        w0 = sqrt(stiffness)
        zeta = dampingRatio.coerceIn(0.05f, 1f)
        wd = w0 * sqrt(1f - zeta * zeta)
    }

    /** Jumps to [v] and stops. */
    fun snap(v: Float) {
        value = v
        target = v
        running = false
    }

    /** Heads for [to] from where it is, at the speed it has. */
    fun animateTo(to: Float, now: Long) {
        if (to == target && running) return
        val v = velocity(now)
        if (running) value = target + displacement((now - start) / 1000f)
        target = to
        x0 = value - to
        v0 = v
        start = now
        running = abs(x0) > threshold || abs(v0) > threshold
        if (!running) value = to
    }

    /** Heads for [to] with the [feel] picked in Remixer; 0, RR's, is the spring's own. */
    fun animateTo(to: Float, now: Long, feel: Int) {
        if (to == target && running) return
        if (running) kick(0f, now)
        val at = (feel - 1) * 4 + if (to > value) 0 else 2
        tune(FEELS.getOrElse(at) { stiffness }, FEELS.getOrElse(at + 1) { dampingRatio })
        animateTo(to, now)
    }

    /** Adds [velocity] (units per second), for a squish or a bump. */
    fun kick(velocity: Float, now: Long) {
        val v = velocity(now) + velocity
        if (running) value = target + displacement((now - start) / 1000f)
        x0 = value - target
        v0 = v
        start = now
        running = true
    }

    /** Moves [value] to [now]; false once it has settled. */
    fun update(now: Long): Boolean {
        if (!running) return false
        val t = (now - start).coerceAtLeast(0L) / 1000f
        val x = displacement(t)
        if (abs(x) < threshold && abs(velocityAt(t)) < threshold * 10f) {
            value = target
            running = false
            return false
        }
        value = target + x
        return true
    }

    private fun velocity(now: Long): Float =
        if (running) velocityAt((now - start).coerceAtLeast(0L) / 1000f) else 0f

    private fun displacement(t: Float): Float {
        val a = zeta * w0
        return if (zeta < 1f) {
            val b = (v0 + a * x0) / wd
            exp(-a * t) * (x0 * cos(wd * t) + b * sin(wd * t))
        } else {
            exp(-w0 * t) * (x0 + (v0 + w0 * x0) * t)
        }
    }

    private fun velocityAt(t: Float): Float {
        val a = zeta * w0
        return if (zeta < 1f) {
            val b = (v0 + a * x0) / wd
            exp(-a * t) * ((b * wd - a * x0) * cos(wd * t) - (x0 * wd + a * b) * sin(wd * t))
        } else {
            val c = v0 + w0 * x0
            exp(-w0 * t) * (c - w0 * (x0 + c * t))
        }
    }

    companion object {
        /** The island's spring: about 3% overshoot, settled in roughly 300 ms. */
        const val STIFFNESS = 380f
        const val DAMPING = 0.75f

        /** Bouncy, Smooth and Snappy: stiffness and damping on the way up, then down. */
        private val FEELS = floatArrayOf(
            380f, 0.66f, 420f, 0.78f,
            280f, 0.92f, 310f, 0.96f,
            750f, 0.84f, 820f, 0.90f,
        )
    }
}
