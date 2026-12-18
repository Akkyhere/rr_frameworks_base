/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.audio

import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.android.systemui.dagger.SysUISingleton
import javax.inject.Inject

/**
 * The one Visualizer Pulse and RR Island share: Android sends a mix's spectrum only to whoever
 * asked for it last. Open while someone listens. Main thread.
 */
@SysUISingleton
class SpectrumTap @Inject constructor() {
    fun interface Listener {
        /** Comes on the tap's own thread. The next spectrum reuses [fft]. */
        fun onSpectrum(fft: ByteArray)
    }

    private val sessions = LinkedHashMap<Listener, Int>()
    @Volatile private var listeners = emptyArray<Listener>()
    private val handler by lazy { Handler(HandlerThread("rr-spectrum").apply { start() }.looper) }

    // The tap's thread only.
    private var visualizer: Visualizer? = null
    private var linked = 0

    private val capture = object : Visualizer.OnDataCaptureListener {
        override fun onWaveFormDataCapture(v: Visualizer, waveform: ByteArray, rate: Int) = Unit

        override fun onFftDataCapture(v: Visualizer, fft: ByteArray, rate: Int) {
            for (listener in listeners) listener.onSpectrum(fft)
        }
    }

    /** Sends [listener] what's playing. Session 0 is the whole mix; any other one goes first. */
    fun listen(listener: Listener, session: Int) {
        sessions[listener] = session
        relink()
    }

    fun stop(listener: Listener) {
        if (sessions.remove(listener) != null) relink()
    }

    private fun relink() {
        listeners = sessions.keys.toTypedArray()
        val wanted = sessions.isNotEmpty()
        val session = sessions.values.firstOrNull { it != 0 } ?: 0
        handler.post { if (wanted) open(session) else close() }
    }

    private fun open(session: Int) {
        if (visualizer != null && linked == session) return
        close()
        var created: Visualizer? = null
        try {
            created = Visualizer(session)
            created.setEnabled(false)
            created.setCaptureSize(Visualizer.getCaptureSizeRange()[1])
            val status = created.setDataCaptureListener(
                capture, Visualizer.getMaxCaptureRate(), false /* waveform */, true /* fft */)
            check(status == Visualizer.SUCCESS) { "capture listener $status" }
            created.setEnabled(true)
            visualizer = created
            linked = session
        } catch (e: RuntimeException) {
            Log.w(TAG, "Visualizer unavailable", e)
            created?.release()
        }
    }

    private fun close() {
        val open = visualizer ?: return
        visualizer = null
        try {
            open.setEnabled(false)
            open.release()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Visualizer release failed", e)
        }
    }

    private companion object {
        const val TAG = "RrSpectrumTap"
    }
}
