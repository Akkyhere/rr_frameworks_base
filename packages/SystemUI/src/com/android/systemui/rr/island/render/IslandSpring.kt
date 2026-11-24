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
    stiffness: Float = STIFFNESS,
    dampingRatio: Float = DAMPING,
    /** Settled once both displacement and velocity (per second) are below this. */
    private val threshold: Float = 0.5f,
) {
    private val w0 = sqrt(stiffness)
    private val zeta = dampingRatio.coerceIn(0.05f, 1f)
    private val wd = w0 * sqrt(1f - zeta * zeta)

    var value = 0f
        private set
    var target = 0f
        private set
    var running = false
        private set

    private var x0 = 0f
    private var v0 = 0f
    private var start = 0L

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
    }
}
