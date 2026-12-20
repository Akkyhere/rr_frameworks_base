/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import com.android.systemui.rr.island.render.IslandTextRole

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executor

/**
 * A call: the photo or initials, the name and how long it has run, then the call's own buttons
 * (mute, speaker) and hang up. While it rings, Decline and Answer instead; answered from here,
 * the same card becomes the ongoing call's.
 */
class CallCard : IslandCard() {
    private lateinit var photo: ImageView
    private lateinit var name: TextView
    private lateinit var line: TextView
    private lateinit var wave: View
    private lateinit var buttons: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var shown: List<Any?>? = null
    private var audioManager: AudioManager? = null
    private var speakerButton: CardButton? = null
    private var muteButton: CardButton? = null
    private val speakerState = CallAudioToggleState(handler, { window.repository.bgExecutor }) {
        applyAudioHighlight()
    }
    private val muteState = CallAudioToggleState(handler, { window.repository.bgExecutor }) {
        applyAudioHighlight()
    }
    private var registered = false

    private val audioReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                AudioManager.ACTION_SPEAKERPHONE_STATE_CHANGED,
                AudioManager.ACTION_HEADSET_PLUG ->
                    speakerState.refresh { checkSpeaker() }
                AudioManager.ACTION_MICROPHONE_MUTE_CHANGED ->
                    muteState.refresh { checkMute() }
            }
        }
    }

    private val deviceListener = AudioManager.OnCommunicationDeviceChangedListener { device ->
        speakerState.update(device?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }

    override fun build(item: IslandItem): View {
        val column = column()
        val top = row(12f)
        photo = picture(round = true)
        top.addView(photo, LinearLayout.LayoutParams(dp(56f), dp(56f)))
        val texts = stack()
        name = text(17f, 700)
        line = text(14f).apply { fontFeatureSettings = "tnum" }
        texts.addView(name)
        texts.addView(line)
        top.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        top.setOnClickListener { window.openItem() }
        column.addView(top)
        wave = Wave(context)
        column.addView(wave, LinearLayout.LayoutParams(dp(39f), dp(22f)))
        buttons = row(10f)
        column.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        registerAudio()
        return column
    }

    override fun onClose() {
        speakerState.cancelRefresh()
        muteState.cancelRefresh()
        if (registered) {
            registered = false
            runCatching { context.unregisterReceiver(audioReceiver) }
            audioManager?.removeOnCommunicationDeviceChangedListener(deviceListener)
        }
    }

    private fun registerAudio() {
        if (registered) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        audioManager = am
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_SPEAKERPHONE_STATE_CHANGED)
            addAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
        }
        context.registerReceiver(audioReceiver, filter, Context.RECEIVER_EXPORTED)
        am.addOnCommunicationDeviceChangedListener(context.mainExecutor, deviceListener)
        registered = true
        speakerState.refresh { checkSpeaker() }
        muteState.refresh { checkMute() }
    }

    @Suppress("DEPRECATION")
    private fun checkSpeaker(): Boolean =
        audioManager?.let {
            it.isSpeakerphoneOn ||
                it.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        } ?: false

    private fun checkMute(): Boolean = audioManager?.isMicrophoneMute ?: false

    private fun applyAudioHighlight() {
        speakerButton?.let {
            it.fill = if (speakerState.isActive) SPEAKER_ACTIVE else BUTTON
            it.tint = if (speakerState.isActive) Color.WHITE else TEXT
        }
        muteButton?.let {
            it.fill = if (muteState.isActive) MUTE_ACTIVE else BUTTON
            it.tint = if (muteState.isActive) Color.WHITE else TEXT
        }
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        name.text = item.title
        if (old == null || old.photo !== item.photo || old.title != item.title ||
            old.sensitive != item.sensitive) {
            bindPicture(photo, item, person = true)
        }
        val ringing = item.kind == IslandKind.INCOMING_CALL
        styleLabel(line, IslandTextRole.SECONDARY, if (ringing) MUTED else ON_CALL)
        wave.visibility = if (ringing) View.GONE else View.VISIBLE
        tick()
        // Rebuilt only when the buttons change, not each time the call's notification does.
        val sig = listOf(item.kind, item.answer?.title?.toString(), item.decline?.title?.toString(),
            item.hangUp?.title?.toString()) + item.callButtons.map { it.title.toString() }
        if (sig != shown) {
            shown = sig
            bindButtons(item)
        }
    }

    override fun tick() {
        val item = item
        val ringing = item.kind == IslandKind.INCOMING_CALL
        val what = item.text?.takeIf { it.isNotEmpty() } ?: context.getString(
            if (ringing) com.android.internal.R.string.call_notification_incoming_text
            else com.android.internal.R.string.call_notification_ongoing_text)
        val clock = item.chronometer().takeIf { it >= 0L }?.let { IslandItem.formatDuration(it) }
        line.text = withClock(what, clock, if (ringing) MUTED else ON_CALL)
    }

    override fun onTextColorsChanged() {
        super.onTextColorsChanged()
        tick()
    }

    private fun bindButtons(item: IslandItem) {
        buttons.removeAllViews()
        speakerButton = null
        muteButton = null
        if (item.kind == IslandKind.INCOMING_CALL) {
            item.decline?.let {
                add(button(it.title, CardGlyphs.hangUp, RED, Color.WHITE, showLabel = true) {
                    this.item.decline?.let(window::perform)
                }, PILL, 1f)
            }
            item.answer?.let {
                add(button(it.title, CardGlyphs.phone, GREEN, Color.WHITE, showLabel = true) {
                    this.item.answer?.let(window::perform)
                }, PILL, 1f)
            }
        } else {
            val own = item.callButtons.take(2)
            own.forEachIndexed { i, action ->
                val label = action.title.toString()
                val isSpeaker = label.contains("speaker", ignoreCase = true)
                val isMute = label.contains("mute", ignoreCase = true)
                // Blank for the moment its icon takes to load, rather than a label swapped out.
                val b = button(action.title, showLabel = action.icon == null) {
                    val state = when {
                        isSpeaker -> speakerState
                        isMute -> muteState
                        else -> null
                    }
                    state?.update(!state.isActive)
                    this.item.callButtons.getOrNull(i)?.let(window::perform)
                    // A rejected toggle may not send an audio-state change notification.
                    state?.refresh(delayMs = RESYNC_MS) {
                        if (isSpeaker) checkSpeaker() else checkMute()
                    }
                }
                if (isSpeaker) speakerButton = b
                if (isMute) muteButton = b
                action.icon?.let { loadIcon(b, it) }
                add(b, BUTTON_HEIGHT, 1f)
            }
            item.hangUp?.let {
                add(button(it.title, CardGlyphs.hangUp, RED, Color.WHITE, showLabel = own.isEmpty()) {
                    this.item.hangUp?.let(window::perform)
                }, BUTTON_HEIGHT, if (own.isEmpty()) 1f else 1.3f)
            }
            applyAudioHighlight()
        }
        buttons.visibility = if (buttons.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun add(view: View, height: Float, weight: Float) {
        val h = if (height == BUTTON_HEIGHT) actionHeightPx
            else dp((height * padScale).coerceIn(44f, 58f))
        buttons.addView(view, LinearLayout.LayoutParams(0, h, weight))
    }

    /** The app's own icon for its button, loaded off the main thread; its label if none. */
    private fun loadIcon(button: CardButton, icon: Icon) {
        icon.loadDrawableAsync(context, Icon.OnDrawableLoadedListener { button.setIcon(it) }, handler)
    }

    /** The call's voice bars, drawn once: a still sign the line is open, not a level meter. */
    private class Wave(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = IslandKind.CALL.color }

        override fun onDraw(canvas: Canvas) {
            val bar = 3f * density
            val cy = height / 2f
            BARS.forEachIndexed { i, h ->
                val x = i * 2 * bar
                val half = h * density / 2f
                canvas.drawRoundRect(x, cy - half, x + bar, cy + half, bar / 2f, bar / 2f, paint)
            }
        }

        private companion object {
            val BARS = floatArrayOf(8f, 16f, 11f, 20f, 9f, 14f, 6f)
        }
    }

    /** Keeps each control's pending refresh independent and discards superseded reads. */
    private class CallAudioToggleState(
        private val handler: Handler,
        private val executor: () -> Executor,
        private val onChange: () -> Unit,
    ) {
        var isActive = false
            private set

        private var generation = 0
        private var pending: Runnable? = null

        fun update(active: Boolean) {
            cancelRefresh()
            if (isActive == active) return
            isActive = active
            onChange()
        }

        fun refresh(delayMs: Long = 0L, readState: () -> Boolean) {
            cancelRefresh()
            val token = ++generation
            val task = Runnable {
                pending = null
                executor().execute {
                    val value = runCatching(readState).getOrDefault(false)
                    handler.post {
                        if (generation != token) return@post
                        if (isActive != value) {
                            isActive = value
                            onChange()
                        }
                    }
                }
            }
            pending = task
            if (delayMs > 0L) handler.postDelayed(task, delayMs) else task.run()
        }

        fun cancelRefresh() {
            generation++
            pending?.let(handler::removeCallbacks)
            pending = null
        }
    }

    private companion object {
        const val ON_CALL = 0xFF6EE7B7.toInt()
        const val SPEAKER_ACTIVE = IslandCard.GREEN
        const val MUTE_ACTIVE = 0xFFD97706.toInt()
        const val PILL = 52f
        const val BUTTON_HEIGHT = 44f
        const val RESYNC_MS = 1000L
    }
}
