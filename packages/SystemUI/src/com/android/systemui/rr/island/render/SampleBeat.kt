/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Something for a spectrum to follow with no music on: kick, snare, hats, a bass note and a short
 * tune at 116 BPM, as [bands]. Remixer's stage and its tiles share one.
 */
class SampleBeat {
    val bands = SpectrumBands().apply { playing = true }
    private val levels = FloatArray(SpectrumBands.COUNT)
    private var time = 0f
    private var at = 0L

    var playing: Boolean
        get() = bands.playing
        set(value) {
            bands.playing = value
        }

    /** Plays on to [now], once for everything drawn in a frame. */
    fun step(now: Long) {
        val since = now - at
        if (since < MIN_STEP_MS) return
        at = now
        if (playing) {
            time += min(since, MAX_STEP_MS) / 1000f
            play(time)
            bands.hear(levels, now)
        }
        bands.step(now)
    }

    private fun play(t: Float) {
        val beat = t * BPM / 60f
        val eighth = beat * 2f
        val kick = exp(-5.2f * (beat - floor(beat)))
        val snare = if (beat.toInt() % 2 == 1) exp(-6f * (beat - floor(beat))) else 0f
        val hat = exp(-6f * (eighth - floor(eighth)))
        val ring = exp(-1.7f * (eighth - floor(eighth)))
        val note = 24f + 2.1f * TUNE[eighth.toInt() % TUNE.size]
        val bass = 7f + BASS[(beat / 4f).toInt() % BASS.size]
        for (b in levels.indices) {
            val body = 0.42f * (1f - b / 63f).pow(1.25f) + 0.07f
            val sway = (0.5f + 0.5f * sin(2.1f * t + 0.41f * b)) * (0.5f + 0.5f * sin(3.3f * t - 0.27f * b))
            levels[b] = (body * (0.35f + 0.75f * sway) +
                0.62f * kick * near(b, 2f, 6f) + 0.5f * snare * near(b, 34f, 12f) +
                0.3f * hat * near(b, 57f, 7f) + 0.42f * near(b, bass, 2.6f) +
                0.62f * ring * near(b, note, 3.2f) + 0.26f * ring * near(b, note + 12f, 2.4f))
                .coerceIn(0f, 1f)
        }
    }

    private fun near(band: Int, at: Float, width: Float): Float {
        val d = (band - at) / width
        return exp(-0.5f * d * d)
    }

    private companion object {
        const val BPM = 116f
        const val MIN_STEP_MS = 15L
        const val MAX_STEP_MS = 100L
        val TUNE = intArrayOf(0, 3, 7, 5, 8, 7, 3, 10)
        val BASS = intArrayOf(0, 0, 3, 5)
    }
}
