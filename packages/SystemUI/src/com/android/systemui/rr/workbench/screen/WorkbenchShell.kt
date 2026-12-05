/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench.screen

import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityOptions
import android.app.ActivityTaskManager.INVALID_TASK_ID
import android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD
import android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN
import android.graphics.Point
import android.os.Binder
import android.os.IBinder
import android.util.Log
import android.view.SurfaceControl
import android.view.WindowInsets
import android.view.WindowManager.TRANSIT_CLOSE
import android.view.WindowManager.TRANSIT_OPEN
import android.view.WindowManager.TRANSIT_TO_BACK
import android.view.WindowManager.TRANSIT_TO_FRONT
import android.window.TransitionInfo
import android.window.WindowContainerTransaction
import com.android.internal.rr.RemixShell
import com.android.wm.shell.RootDisplayAreaOrganizer
import com.android.wm.shell.RootTaskDisplayAreaOrganizer
import com.android.wm.shell.ShellTaskOrganizer
import com.android.wm.shell.common.ShellExecutor
import com.android.wm.shell.transition.Transitions
import java.util.concurrent.Executor

data class WorkbenchPlace(
    val left: Float,
    val top: Float,
    val scale: Float,
    val radius: Float,
    val hideBars: Boolean,
)

class WorkbenchShell private constructor(
    private val executor: ShellExecutor,
    private val transitions: Transitions,
    private val tasks: ShellTaskOrganizer,
    private val taskAreas: RootTaskDisplayAreaOrganizer,
    private val displayAreas: RootDisplayAreaOrganizer,
) : Transitions.TransitionObserver, Transitions.TransitionHandler {

    interface Listener {
        fun onLeft()

        fun onTurned()

        fun onMain(taskId: Int)

        fun onRefused(taskId: Int)
    }

    private var listener: Listener? = null
    private var callbacks: Executor? = null
    private var taskId = INVALID_TASK_ID
    private var displayId = 0
    private var leash: SurfaceControl? = null
    private var backdrop: SurfaceControl? = null
    private var veil: SurfaceControl? = null
    private var place: WorkbenchPlace? = null
    private var width = 0
    private var height = 0
    private val position = Point()
    private var barsHidden = false
    private val barsCaller = Binder()
    private val pending = HashMap<IBinder, SurfaceControl.Transaction>()
    private val merged = HashMap<IBinder, IBinder>()
    private val flying = HashMap<IBinder, SurfaceControl.Transaction>()
    private var swapping: IBinder? = null
    private var swapTo = INVALID_TASK_ID
    private var swapPlace: WorkbenchPlace? = null
    private val places = HashMap<Int, WorkbenchPlace>()
    private var wanted = INVALID_TASK_ID
    private val hidden = ArrayList<SurfaceControl>()
    private var idle = false

    @Volatile var showing = INVALID_TASK_ID

    fun open(
        taskId: Int,
        place: WorkbenchPlace,
        backdrop: SurfaceControl,
        veil: SurfaceControl,
        listener: Listener,
        callbacks: Executor,
    ) = executor.execute { start(taskId, place, backdrop, veil, listener, callbacks) }

    fun place(place: WorkbenchPlace) = executor.execute { move(place) }

    fun aim(want: Int, poses: List<Pair<Int, WorkbenchPlace>>) = executor.execute {
        if (taskId == INVALID_TASK_ID) return@execute
        places.clear()
        for ((id, pose) in poses) places[id] = pose
        wanted = want
        places[taskId]?.let { move(it) }
        if (want != INVALID_TASK_ID && taskId != want && swapping == null) {
            places[want]?.let { bringToFront(want, it) }
        }
    }

    fun close(done: Runnable) = executor.execute {
        stop(SurfaceControl.Transaction(), true)
        done.run()
    }

    private fun start(
        id: Int,
        place: WorkbenchPlace,
        surface: SurfaceControl,
        veilSurface: SurfaceControl,
        listener: Listener,
        callbacks: Executor,
    ) {
        if (taskId != INVALID_TASK_ID) stop(SurfaceControl.Transaction(), true)
        val found = tasks.initialTasks.firstOrNull { it.first.taskId == id }
        if (found == null || !fits(found.first)) {
            callbacks.execute { listener.onLeft() }
            return
        }
        val info = found.first
        this.listener = listener
        this.callbacks = callbacks
        taskId = id
        showing = id
        wanted = id
        displayId = info.displayId
        leash = found.second
        backdrop = surface
        veil = veilSurface
        adopt(info, info.configuration.windowConfiguration.bounds.width(),
            info.configuration.windowConfiguration.bounds.height())
        val initial = WorkbenchPlace(position.x.toFloat(), position.y.toFloat(), 1f, 0f,
            place.hideBars)
        this.place = initial
        val t = SurfaceControl.Transaction()
        try {
            taskAreas.reparentToDisplayArea(displayId, surface, t)
            taskAreas.reparentToDisplayArea(displayId, veilSurface, t)
        } catch (e: RuntimeException) {
            Log.w(TAG, "No task display area for display $displayId", e)
            stop(t, true)
            callbacks.execute { listener.onLeft() }
            return
        }
        t.setRelativeLayer(surface, found.second, -1).show(surface)
            .setRelativeLayer(veilSurface, found.second, 1).show(veilSurface)
        put(t, found.second, initial)
        t.apply()
        bars(initial.hideBars)
        // The transition that brought the app up would put it back at full screen when it ends.
        pending.putAll(flying)
        pending.values.forEach { put(it, found.second, initial) }
    }

    private fun move(next: WorkbenchPlace) {
        val sc = leash ?: return
        bars(next.hideBars)
        if (place == next) return
        place = next
        if (pending.isEmpty()) {
            val t = SurfaceControl.Transaction()
            put(t, sc, next)
            t.apply()
            return
        }
        pending.values.forEach { put(it, sc, next) }
        if (idle) return
        idle = true
        transitions.runOnIdle {
            idle = false
            val now = leash
            val posed = place
            if (now != null && posed != null) {
                val t = SurfaceControl.Transaction()
                put(t, now, posed)
                t.apply()
            }
        }
    }

    private fun bringToFront(id: Int, next: WorkbenchPlace) {
        if (leash == null || id == taskId || swapping != null) return
        val running = tasks.getRunningTaskInfo(id)
        val wct = WindowContainerTransaction()
        if (running != null) {
            wct.reorder(running.token, true)
        } else {
            wct.startTask(id, ActivityOptions.makeBasic().toBundle())
        }
        swapTo = id
        swapPlace = next
        swapping = transitions.startTransition(TRANSIT_TO_FRONT, wct, this)
    }

    private fun stop(t: SurfaceControl.Transaction, apply: Boolean) {
        val sc = leash
        if (sc != null) {
            reset(t, sc)
            pending.values.forEach { reset(it, sc) }
        }
        for (gone in hidden) {
            if (!gone.isValid) continue
            t.setAlpha(gone, 1f)
            pending.values.forEach { it.setAlpha(gone, 1f) }
        }
        hidden.clear()
        backdrop?.let { surface ->
            t.reparent(surface, null)
            pending.values.forEach { it.reparent(surface, null) }
        }
        veil?.let { surface ->
            t.reparent(surface, null)
            pending.values.forEach { it.reparent(surface, null) }
        }
        if (apply) t.apply()
        bars(false)
        leash = null
        backdrop = null
        veil = null
        place = null
        places.clear()
        taskId = INVALID_TASK_ID
        showing = INVALID_TASK_ID
        wanted = INVALID_TASK_ID
        idle = false
        listener = null
        callbacks = null
        swapping = null
        pending.clear()
    }

    private fun leave(t: SurfaceControl.Transaction) {
        val listener = listener
        val callbacks = callbacks
        stop(t, false)
        if (listener != null) callbacks?.execute { listener.onLeft() }
    }

    override fun onTransitionReady(
        transition: IBinder,
        info: TransitionInfo,
        startTransaction: SurfaceControl.Transaction,
        finishTransaction: SurfaceControl.Transaction,
    ) {
        flying[transition] = finishTransaction
        val sc = leash ?: return
        if (transition == swapping) return
        var mine: TransitionInfo.Change? = null
        var covered = false
        var turned = false
        for (change in info.changes) {
            if (change.hasFlags(TransitionInfo.FLAG_IS_DISPLAY)) {
                turned = turned || change.endDisplayId == displayId
                continue
            }
            val task = change.taskInfo ?: continue
            if (task.taskId == taskId) {
                mine = change
            } else if (task.displayId == displayId &&
                (change.mode == TRANSIT_OPEN || change.mode == TRANSIT_TO_FRONT)) {
                covered = true
            }
        }
        val own = mine
        val gone = own != null && (own.mode == TRANSIT_CLOSE || own.mode == TRANSIT_TO_BACK ||
            own.taskInfo?.windowingMode != WINDOWING_MODE_FULLSCREEN)
        if (gone || covered) {
            leave(startTransaction)
            return
        }
        if (own == null && !turned) return
        if (own != null) {
            own.taskInfo?.let { adopt(it, own.endAbsBounds.width(), own.endAbsBounds.height()) }
            if (own.startAbsBounds.width() != own.endAbsBounds.width() ||
                own.startAbsBounds.height() != own.endAbsBounds.height()) {
                turned = true
            }
        }
        pending[transition] = finishTransaction
        if (turned) {
            place = null
            reset(startTransaction, sc)
            reset(finishTransaction, sc)
            val listener = listener ?: return
            callbacks?.execute { listener.onTurned() }
        } else {
            place?.let { put(finishTransaction, sc, it) }
        }
    }

    override fun onTransitionMerged(merged: IBinder, playing: IBinder) {
        if (flying.containsKey(merged)) this.merged[merged] = playing
    }

    override fun onTransitionFinished(transition: IBinder, aborted: Boolean) {
        pending.remove(transition)
        flying.remove(transition)
        merged.entries.removeAll { (from, into) ->
            (into == transition).also {
                if (it) {
                    pending.remove(from)
                    flying.remove(from)
                }
            }
        }
    }

    override fun startAnimation(
        transition: IBinder,
        info: TransitionInfo,
        startTransaction: SurfaceControl.Transaction,
        finishTransaction: SurfaceControl.Transaction,
        finishCallback: Transitions.TransitionFinishCallback,
    ): Boolean {
        if (transition != swapping) return false
        swapping = null
        val old = leash
        val next = swapPlace
        val change = info.changes.firstOrNull { it.taskInfo?.taskId == swapTo }
        val strays = info.changes.any {
            val id = it.taskInfo?.taskId
            id != null && id != swapTo && id != taskId
        }
        val front = change?.taskInfo
        val kept = tasks.initialTasks.firstOrNull { it.first.taskId == swapTo }?.second
        if (old == null || next == null || change == null || front == null || kept == null ||
            strays || front.windowingMode != WINDOWING_MODE_FULLSCREEN) {
            if (old != null) leave(startTransaction)
            return false
        }
        val posed = places[swapTo] ?: next
        val sc = change.leash
        hidden.remove(sc)
        hidden.remove(kept)
        startTransaction.show(sc).setAlpha(sc, 1f).setAlpha(kept, 1f)
        finishTransaction.setAlpha(sc, 1f).setAlpha(kept, 1f)
        width = change.endAbsBounds.width()
        height = change.endAbsBounds.height()
        put(startTransaction, sc, posed)
        put(finishTransaction, sc, posed)
        startTransaction.setAlpha(old, 0f)
        finishTransaction.setAlpha(old, 0f)
        reset(finishTransaction, old)
        hidden.remove(old)
        if (old.isValid) hidden.add(old)
        backdrop?.let { startTransaction.setRelativeLayer(it, sc, -1) }
        veil?.let { startTransaction.setRelativeLayer(it, sc, 1) }
        startTransaction.apply()
        taskId = swapTo
        showing = swapTo
        displayId = front.displayId
        position.set(front.positionInParent.x, front.positionInParent.y)
        place = posed
        leash = kept
        finishCallback.onTransitionFinished(null)
        val listener = listener
        val id = taskId
        if (listener != null) callbacks?.execute { listener.onMain(id) }
        val again = wanted
        if (again != taskId) places[again]?.let { bringToFront(again, it) }
        return true
    }

    override fun onTransitionConsumed(
        transition: IBinder,
        aborted: Boolean,
        finishTransaction: SurfaceControl.Transaction?,
    ) {
        if (transition != swapping) return
        swapping = null
        val refused = swapTo
        if (leash == null || wanted == taskId) return
        if (wanted != refused) {
            places[wanted]?.let { bringToFront(wanted, it) }
            return
        }
        wanted = taskId
        val listener = listener ?: return
        callbacks?.execute { listener.onRefused(refused) }
    }

    private fun adopt(info: RunningTaskInfo, w: Int, h: Int) {
        width = w
        height = h
        position.set(info.positionInParent.x, info.positionInParent.y)
    }

    private fun put(t: SurfaceControl.Transaction, sc: SurfaceControl, p: WorkbenchPlace) {
        t.setMatrix(sc, p.scale, 0f, 0f, p.scale)
            .setPosition(sc, p.left, p.top)
            .setWindowCrop(sc, width, height)
            .setCornerRadius(sc, p.radius)
    }

    private fun reset(t: SurfaceControl.Transaction, sc: SurfaceControl) {
        t.setMatrix(sc, 1f, 0f, 0f, 1f)
            .setPosition(sc, position.x.toFloat(), position.y.toFloat())
            .setWindowCrop(sc, -1, -1)
            .setCornerRadius(sc, 0f)
    }

    private fun bars(hide: Boolean) {
        if (hide == barsHidden) return
        val display = try {
            displayAreas.getDisplayTokenForDisplay(displayId)
        } catch (e: RuntimeException) {
            null
        } ?: return
        barsHidden = hide
        tasks.applyTransaction(WindowContainerTransaction().setSystemBarVisibilityOverride(
            display, barsCaller, 0, if (hide) WindowInsets.Type.systemBars() else 0))
    }

    companion object {
        private const val TAG = "RrWorkbench"

        @Volatile private var instance: WorkbenchShell? = null

        fun fits(info: RunningTaskInfo) = info.isVisible &&
            info.windowingMode == WINDOWING_MODE_FULLSCREEN &&
            info.activityType == ACTIVITY_TYPE_STANDARD

        @Synchronized
        fun get(): WorkbenchShell? {
            instance?.let { return it }
            val executor = RemixShell.part(ShellExecutor::class.java) ?: return null
            val transitions = RemixShell.part(Transitions::class.java) ?: return null
            val tasks = RemixShell.part(ShellTaskOrganizer::class.java) ?: return null
            val taskAreas = RemixShell.part(RootTaskDisplayAreaOrganizer::class.java) ?: return null
            val displayAreas = RemixShell.part(RootDisplayAreaOrganizer::class.java) ?: return null
            return WorkbenchShell(executor, transitions, tasks, taskAreas, displayAreas).also {
                instance = it
                executor.execute { transitions.registerObserver(it) }
            }
        }

        @Synchronized
        fun retire() {
            val shell = instance ?: return
            instance = null
            shell.executor.execute {
                shell.transitions.unregisterObserver(shell)
                shell.flying.clear()
                shell.merged.clear()
            }
        }
    }
}
