/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.os.Handler

/**
 * The island's one 1 Hz tick, shared by the pill, the bubble and the cards: aligned to the wall
 * clock's second, and running only while someone listens and the screen is on. Main thread only.
 */
class IslandTicker(private val handler: Handler) {
    private val listeners = ArrayList<Runnable>()

    var interactive = true
        set(value) {
            if (field == value) return
            field = value
            update()
        }

    val size: Int get() = listeners.size

    private val tick = object : Runnable {
        override fun run() {
            listeners.toList().forEach { it.run() }
            schedule()
        }
    }

    /** Ticks [listener] each second from the next one; add it only while a chronometer shows. */
    fun add(listener: Runnable) {
        if (listener in listeners) return
        listeners += listener
        update()
    }

    fun remove(listener: Runnable) {
        if (listeners.remove(listener)) update()
    }

    private fun update() {
        handler.removeCallbacks(tick)
        if (interactive && listeners.isNotEmpty()) schedule()
    }

    private fun schedule() {
        handler.postDelayed(tick, 1000L - System.currentTimeMillis() % 1000L)
    }
}
