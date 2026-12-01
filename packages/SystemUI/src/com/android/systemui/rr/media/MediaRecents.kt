/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.media

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.os.Looper
import android.util.Log
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import java.io.PrintWriter
import java.util.concurrent.Executor
import javax.inject.Inject

/**
 * Whether a media app still belongs in Quick Settings and RR Island.
 *
 * A paused player whose task was swiped out of recents is gone, even while its foreground service
 * keeps the session. A sideways dismiss on the island hides that app until it plays again, or its
 * task comes back. Playback with no task still shows, so background audio keeps its controls.
 */
fun interface MediaTaskGate {
    fun shows(packageName: String, playing: Boolean): Boolean

    /** Hides [packageName] until playback starts again, or its task appears. */
    fun dismiss(packageName: String) {}

    /** [listener] runs on the main thread when the recents list or a dismiss changes. */
    fun addListener(listener: () -> Unit) {}
}

@SysUISingleton
class MediaRecents
@Inject
constructor(
    private val taskStackChangeListeners: TaskStackChangeListeners,
    @Background private val bgExecutor: Executor,
    @Main private val mainExecutor: Executor,
) : CoreStartable, MediaTaskGate {

    private val lock = Any()
    private val listeners = ArrayList<() -> Unit>()
    private val dismissed = HashSet<String>()
    /** Last playing state seen per package, so a dismiss during playback is not a new play. */
    private val playingNow = HashMap<String, Boolean>()
    /** Null until the first successful read, so a caller before then does not hide every player. */
    private var packages: Set<String>? = null
    private var reading = false
    private var dirty = false

    private val taskListener = object : TaskStackChangeListener {
        override fun onTaskStackChanged() = refresh()

        override fun onTaskRemoved(taskId: Int) = refresh()

        override fun onRecentTaskListUpdated() = refresh()

        override fun onRecentTaskListFrozenChanged(frozen: Boolean) {
            if (!frozen) refresh()
        }
    }

    override fun start() {
        taskStackChangeListeners.registerTaskStackListener(taskListener)
        refresh()
    }

    override fun addListener(listener: () -> Unit) {
        val replay = synchronized(lock) {
            listeners += listener
            packages != null
        }
        if (replay) dispatch(listOf(listener))
    }

    override fun dismiss(packageName: String) {
        synchronized(lock) {
            dismissed += packageName
            // Pause follows; the session may still say playing for this update.
            playingNow[packageName] = true
        }
        notifyListeners()
    }

    override fun shows(packageName: String, playing: Boolean): Boolean = synchronized(lock) {
        val was = playingNow[packageName] == true
        playingNow[packageName] = playing
        // A stop then a play is a new listen. The same play that was just dismissed is not.
        if (playing && !was) dismissed -= packageName
        if (packageName in dismissed) return false
        if (playing) return true
        val known = packages ?: return true
        return packageName in known
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        val (known, gone) = synchronized(lock) { packages to dismissed.toSet() }
        pw.println("MediaRecents: known=${known != null} tasks=${known?.size ?: -1} dismissed=$gone")
    }

    private fun refresh() {
        synchronized(lock) {
            if (reading) {
                dirty = true
                return
            }
            reading = true
        }
        bgExecutor.execute {
            val next = query()
            mainExecutor.execute {
                val (again, changed) = synchronized(lock) {
                    reading = false
                    val changed = if (next != null) applyLocked(next) else false
                    val rerun = dirty
                    dirty = false
                    rerun to changed
                }
                if (changed) notifyListeners()
                if (again) refresh()
            }
        }
    }

    /** Caller holds [lock]. True when listeners should run. */
    private fun applyLocked(next: Set<String>): Boolean {
        val previous = packages
        val appeared = if (previous == null) emptySet() else next - previous
        packages = next
        for (pkg in appeared) dismissed -= pkg
        return previous != next
    }

    private fun query(): Set<String>? =
        load(ActivityManager.getCurrentUser())?.let { packagesOf(it) }

    private fun load(userId: Int): List<ActivityManager.RecentTaskInfo>? = try {
        ActivityTaskManager.getService().getRecentTasks(
            ActivityTaskManager.getMaxRecentTasksStatic(),
            ActivityManager.RECENT_IGNORE_UNAVAILABLE,
            userId,
        )?.list ?: emptyList()
    } catch (e: Exception) {
        Log.w(TAG, "No recent tasks for user $userId", e)
        null
    }

    private fun packagesOf(tasks: List<ActivityManager.RecentTaskInfo>): Set<String> =
        tasks.mapNotNull { task ->
            (task.baseActivity ?: task.realActivity ?: task.baseIntent?.component ?: task.topActivity)
                ?.packageName
        }.toSet()

    private fun notifyListeners() {
        val copy = synchronized(lock) { listeners.toList() }
        dispatch(copy)
    }

    private fun dispatch(copy: List<() -> Unit>) {
        if (copy.isEmpty()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            copy.forEach { it() }
        } else {
            mainExecutor.execute { copy.forEach { it() } }
        }
    }

    companion object {
        private const val TAG = "MediaRecents"
    }
}
