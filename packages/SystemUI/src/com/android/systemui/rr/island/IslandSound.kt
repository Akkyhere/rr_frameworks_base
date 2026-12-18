/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.os.Handler
import android.os.SystemClock
import com.android.systemui.rr.audio.SpectrumTap
import com.android.systemui.rr.island.render.SpectrumBands

/** What the island hears: only while its bars or its card draw playing music. Main thread. */
class IslandSound(private val tap: SpectrumTap, private val handler: Handler) {
    /** Shared by the pill and the card, so a card opens where the pill's bars were. */
    val bands = SpectrumBands()

    /** The screen is on, and Battery Saver off. */
    var allowed = false
        set(value) {
            if (field == value) return
            field = value
            update()
        }

    private val shown = LinkedHashSet<Runnable>()
    private var open = false
    private val release = Runnable {
        open = false
        tap.stop(listener)
    }
    private val wake = Runnable { shown.toList().forEach { it.run() } }
    private val listener = SpectrumTap.Listener { fft ->
        if (bands.hear(fft, SystemClock.uptimeMillis())) handler.post(wake)
    }

    /** [frame] draws playing music now, or with [on] false no longer; it runs as sound comes back. */
    fun show(frame: Runnable, on: Boolean) {
        if (if (on) shown.add(frame) else shown.remove(frame)) update()
    }

    private fun update() {
        val on = allowed && shown.isNotEmpty()
        bands.playing = on
        handler.removeCallbacks(release)
        if (on && !open) {
            open = true
            tap.listen(listener, 0)
        } else if (!on && open) {
            // The pill hands over to the card, and a track to the next one.
            if (allowed) handler.postDelayed(release, LINGER_MS) else release.run()
        }
    }

    override fun toString() = "open=$open allowed=$allowed shown=${shown.size} quiet=${bands.quiet}"

    private companion object {
        const val LINGER_MS = 1000L
    }
}
