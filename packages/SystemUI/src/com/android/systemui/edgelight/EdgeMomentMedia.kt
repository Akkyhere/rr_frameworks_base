/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.edgelight

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler

internal class EdgeMomentMedia(
    private val context: Context,
    private val handler: Handler,
    private val onTrack: () -> Unit,
) {
    private inner class Session(val controller: MediaController) : MediaController.Callback() {
        var playing = false
        var track: String? = null

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            playing = state?.state == PlaybackState.STATE_PLAYING
            announce(quiet = false)
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            track = trackOf(metadata)
            announce(quiet = false)
        }

        override fun onSessionDestroyed() {
            controller.unregisterCallback(this)
            sessions.remove(controller.sessionToken)
        }

        fun announce(quiet: Boolean) {
            val track = track
            if (!playing || track == null || announced[controller.packageName] == track) return
            announced[controller.packageName] = track
            if (!quiet) onTrack()
        }
    }

    private val sessions = HashMap<MediaSession.Token, Session>()
    private val announced = HashMap<String, String>()
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener {
        sync(it ?: emptyList(), quiet = false)
    }

    var listening = false
        set(value) {
            if (field == value) return
            val service = context.getSystemService(MediaSessionManager::class.java) ?: return
            field = value
            if (value) {
                service.addOnActiveSessionsChangedListener(sessionsListener, null, handler)
                val active = try {
                    service.getActiveSessions(null)
                } catch (e: SecurityException) {
                    emptyList()
                }
                sync(active, quiet = true)
            } else {
                service.removeOnActiveSessionsChangedListener(sessionsListener)
                sync(emptyList(), quiet = true)
                announced.clear()
            }
        }

    private fun sync(controllers: List<MediaController>, quiet: Boolean) {
        val tokens = controllers.mapTo(HashSet()) { it.sessionToken }
        val known = sessions.values.iterator()
        while (known.hasNext()) {
            val session = known.next()
            if (session.controller.sessionToken in tokens) continue
            session.controller.unregisterCallback(session)
            known.remove()
        }
        for (controller in controllers) {
            if (controller.sessionToken in sessions) continue
            val session = Session(controller)
            sessions[controller.sessionToken] = session
            controller.registerCallback(session, handler)
            session.playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
            session.track = trackOf(controller.metadata)
            session.announce(quiet)
        }
    }

    private fun trackOf(metadata: MediaMetadata?): String? {
        metadata ?: return null
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        if (title.isNullOrEmpty()) return null
        return title + "\n" + metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
    }
}
