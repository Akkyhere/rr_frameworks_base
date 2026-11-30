/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.app.ActivityTaskManager.INVALID_TASK_ID
import android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD
import android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN
import android.app.WindowConfiguration.WINDOWING_MODE_UNDEFINED
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import android.view.SurfaceControl
import android.view.SurfaceControlViewHost
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowlessWindowManager
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.shared.system.ActivityManagerWrapper
import com.android.systemui.statusbar.commandline.Command
import com.android.systemui.statusbar.commandline.CommandRegistry
import java.io.PrintWriter
import java.util.concurrent.Executor
import javax.inject.Inject

@SysUISingleton
class WorkbenchController
@Inject
constructor(
    private val context: Context,
    private val commandRegistry: CommandRegistry,
    private val activityManagerWrapper: ActivityManagerWrapper,
    private val windowManager: WindowManager,
    private val displayManager: DisplayManager,
    @Main private val mainExecutor: Executor,
) : CoreStartable {

    private var session: Session? = null

    val isOpen: Boolean
        get() = session != null

    override fun start() {
        commandRegistry.registerCommand("workbench") { WorkbenchCommand() }
    }

    fun open(apps: Int, mainTaskId: Int = INVALID_TASK_ID): String? {
        close()
        val settings = WorkbenchSettings(context)
        if (!settings.enabled) return "The workbench is off: adb shell settings put system rr_workbench 1"
        val shell = WorkbenchShell.get() ?: return "The shell is not ready"
        val main = activityManagerWrapper.runningTask
        if (main == null || !WorkbenchShell.fits(main) ||
            (mainTaskId != INVALID_TASK_ID && mainTaskId != main.taskId)) {
            return "The app on screen can't be the main app"
        }
        val count = apps.coerceIn(WorkbenchLayout.MIN_APPS, WorkbenchLayout.MAX_APPS)
        val strip = recents(main.taskId, count - 1)
        if (strip.isEmpty()) return "The workbench needs a second recent app"
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return "No display"
        val root = SurfaceControl.Builder().setName(TITLE).setContainerLayer()
            .setCallsite("WorkbenchController.open").build()
        val host = SurfaceControlViewHost(context, display,
            WindowlessWindowManager(context.resources.configuration, root, null), TITLE)
        val s = Session(settings, shell, listOf(main.taskId) + strip, root, host)
        session = s
        val frame = s.frame()
        host.setView(View(context), params(frame))
        shell.open(main.taskId, frame.place, root, s, mainExecutor)
        return null
    }

    fun close() {
        val s = session ?: return
        session = null
        s.shell.close { mainExecutor.execute { s.release() } }
    }

    fun swap(slot: Int) {
        val s = session ?: return
        if (slot !in 1 until s.tasks.size) return
        s.tasks = WorkbenchFocus.swap(s.tasks, slot)
        s.shell.swap(s.tasks[0], s.frame().place)
    }

    private fun recents(main: Int, wanted: Int): List<Int> {
        val list = try {
            ActivityTaskManager.getService().getRecentTasks(MAX_RECENTS,
                ActivityManager.RECENT_IGNORE_UNAVAILABLE, ActivityManager.getCurrentUser())?.list
        } catch (e: Exception) {
            Log.w(TAG, "No recent tasks", e)
            null
        } ?: return emptyList()
        return list.asSequence()
            .filter { it.taskId != main && it.taskId != INVALID_TASK_ID }
            .filter { it.activityType == ACTIVITY_TYPE_STANDARD }
            .filter {
                val mode = it.configuration.windowConfiguration.windowingMode
                mode == WINDOWING_MODE_FULLSCREEN || mode == WINDOWING_MODE_UNDEFINED
            }
            .filter { it.baseIntent?.hasCategory(Intent.CATEGORY_HOME) != true }
            .map { it.taskId }
            .take(wanted)
            .toList()
    }

    private fun params(frame: Frame) = WindowManager.LayoutParams(
        frame.width, frame.height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        title = TITLE
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setTrustedOverlay()
    }

    private class Frame(
        val width: Int,
        val height: Int,
        val density: Float,
        val layout: WorkbenchLayout,
        val place: WorkbenchPlace,
    )

    private inner class Session(
        val settings: WorkbenchSettings,
        val shell: WorkbenchShell,
        var tasks: List<Int>,
        val root: SurfaceControl,
        val host: SurfaceControlViewHost,
    ) : WorkbenchShell.Listener {

        fun frame(): Frame {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val density = context.resources.displayMetrics.density
            val landscape = bounds.width() > bounds.height()
            val side = settings.side(landscape)
            val hideBars = landscape && side == WorkbenchSide.LEFT
            val types = if (hideBars) {
                WindowInsets.Type.displayCutout()
            } else {
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            }
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(types)
            val width = bounds.width() / density
            val height = bounds.height() / density
            val layout = WorkbenchLayout.of(
                width, height,
                WorkbenchInsets(insets.left / density, insets.top / density,
                    insets.right / density, insets.bottom / density),
                tasks.size.coerceIn(WorkbenchLayout.MIN_APPS, WorkbenchLayout.MAX_APPS), side,
            )
            val main = layout.main
            val place = WorkbenchPlace(main.flat.left * density, main.flat.top * density,
                main.scaleX, main.radius * density, hideBars)
            return Frame(bounds.width(), bounds.height(), density, layout, place)
        }

        fun release() {
            host.release()
            root.release()
        }

        override fun onLeft() {
            if (session !== this) return
            session = null
            release()
        }

        override fun onTurned() {
            if (session === this) shell.place(frame().place)
        }

        override fun onMain(taskId: Int) {
            if (session === this && tasks[0] != taskId && taskId in tasks) {
                tasks = listOf(taskId) + (tasks - taskId)
            }
        }
    }

    private inner class WorkbenchCommand : Command {
        override fun execute(pw: PrintWriter, args: List<String>) {
            when (args.firstOrNull()) {
                "open" -> pw.println(open(args.getOrNull(1)?.toIntOrNull() ?: DEFAULT_APPS)
                    ?: "Opened with ${session?.tasks?.size} apps")
                "close" -> {
                    close()
                    pw.println("Closed")
                }
                else -> help(pw)
            }
        }

        override fun help(pw: PrintWriter) {
            pw.println("Usage: adb shell cmd statusbar workbench <open [2-5]|close>")
            pw.println("Opens the workbench with the app on screen and the next recent apps.")
        }
    }

    companion object {
        private const val TAG = "RrWorkbench"
        private const val TITLE = "RRWorkbench"
        private const val MAX_RECENTS = 20
        private const val DEFAULT_APPS = 4
    }
}
