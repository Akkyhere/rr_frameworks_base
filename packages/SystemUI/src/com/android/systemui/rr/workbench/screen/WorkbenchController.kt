/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench.screen

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.app.ActivityTaskManager.INVALID_TASK_ID
import android.app.TaskInfo
import android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD
import android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN
import android.app.WindowConfiguration.WINDOWING_MODE_UNDEFINED
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.SurfaceControl
import android.view.SurfaceControlViewHost
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowlessWindowManager
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.rr.workbench.WorkbenchFocus
import com.android.systemui.rr.workbench.WorkbenchInsets
import com.android.systemui.rr.workbench.WorkbenchLayout
import com.android.systemui.rr.workbench.WorkbenchSide
import com.android.systemui.shared.system.ActivityManagerWrapper
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import com.android.systemui.statusbar.commandline.Command
import com.android.systemui.statusbar.commandline.CommandRegistry
import com.android.systemui.statusbar.policy.ConfigurationController
import com.android.systemui.statusbar.policy.KeyguardStateController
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
    private val keyguardStateController: KeyguardStateController,
    @Main private val configurationController: ConfigurationController,
    private val taskStackChangeListeners: TaskStackChangeListeners,
    @Main private val mainHandler: Handler,
    @Main private val mainExecutor: Executor,
    @Background private val bgExecutor: Executor,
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
        if (!settings.enabled) {
            return "The workbench is off: adb shell settings put system rr_workbench 1"
        }
        if (keyguardStateController.isShowing) return "Not over the lock screen"
        val shell = WorkbenchShell.get() ?: return "The shell is not ready"
        val main = activityManagerWrapper.getRunningTasks(false, Display.DEFAULT_DISPLAY)
            .firstOrNull()
        if (main == null || !WorkbenchShell.fits(main) ||
            (mainTaskId != INVALID_TASK_ID && mainTaskId != main.taskId)) {
            return "The app on screen can't be the main app"
        }
        val count = apps.coerceIn(WorkbenchLayout.MIN_APPS, WorkbenchLayout.MAX_APPS)
        val strip = recents(main.taskId, count - 1)
        if (strip.isEmpty()) return "The workbench needs a second recent app"
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return "No display"
        val infos = listOf<TaskInfo>(main) + strip
        val root = SurfaceControl.Builder().setName(TITLE).setContainerLayer()
            .setCallsite("WorkbenchController.open").build()
        val host = SurfaceControlViewHost(context, display,
            WindowlessWindowManager(context.resources.configuration, root, null), TITLE)
        val s = Session(settings, shell, infos.map { it.taskId }, root, host,
            infos.associate { it.taskId to WorkbenchView.Item(color(it)) })
        session = s
        val frame = s.frame()
        host.setView(s.view, params(frame))
        s.show(frame)
        s.listen()
        shell.open(main.taskId, frame.place, root, s, mainExecutor)
        load(s, infos)
        return null
    }

    fun close() {
        val s = session ?: return
        session = null
        s.unlisten()
        s.shell.close { mainExecutor.execute { s.release() } }
    }

    fun swap(slot: Int) {
        val s = session ?: return
        if (slot !in 1 until s.tasks.size) return
        s.tasks = WorkbenchFocus.swap(s.tasks, slot)
        val frame = s.frame()
        s.show(frame)
        s.shell.swap(s.tasks[0], frame.place)
    }

    private fun recents(main: Int, wanted: Int): List<ActivityManager.RecentTaskInfo> {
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
                it.displayId == Display.DEFAULT_DISPLAY || it.displayId == Display.INVALID_DISPLAY
            }
            .filter {
                val mode = it.configuration.windowConfiguration.windowingMode
                mode == WINDOWING_MODE_FULLSCREEN || mode == WINDOWING_MODE_UNDEFINED
            }
            .filter { it.baseIntent?.hasCategory(Intent.CATEGORY_HOME) != true }
            .take(wanted)
            .toList()
    }

    private fun load(s: Session, infos: List<TaskInfo>) {
        val main = s.tasks[0]
        bgExecutor.execute {
            val loaded = infos.map {
                Triple(it.taskId, icon(it), if (it.taskId == main) null else shot(it.taskId))
            }
            mainExecutor.execute {
                if (session !== s) return@execute
                for ((id, icon, snapshot) in loaded) {
                    val item = s.items[id] ?: continue
                    if (icon != null) item.icon = icon
                    if (snapshot != null) item.snapshot = snapshot
                }
                s.view.invalidate()
            }
        }
    }

    private fun shot(taskId: Int): Bitmap? = try {
        activityManagerWrapper.getTaskThumbnail(taskId, true).thumbnail
    } catch (e: RuntimeException) {
        Log.w(TAG, "No snapshot for task $taskId", e)
        null
    }

    private fun icon(info: TaskInfo): Drawable? {
        val component = info.baseActivity ?: info.baseIntent?.component ?: info.realActivity
            ?: info.topActivity ?: return null
        return try {
            val user = UserHandle.of(info.userId)
            val pm = context.createContextAsUser(user, 0).packageManager
            pm.getUserBadgedIcon(pm.getActivityIcon(component), user)
        } catch (e: Exception) {
            Log.w(TAG, "No icon for $component", e)
            null
        }
    }

    private fun color(info: TaskInfo): Int {
        val description = info.taskDescription ?: return WorkbenchView.PLACEHOLDER
        var color = description.backgroundColor
        if (Color.alpha(color) == 0) color = description.primaryColor
        return if (Color.alpha(color) == 0) WorkbenchView.PLACEHOLDER else color or Color.BLACK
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
        val items: Map<Int, WorkbenchView.Item>,
    ) : WorkbenchShell.Listener {
        val view = WorkbenchView(context) { swap(it) }

        private val keyguardCallback = object : KeyguardStateController.Callback {
            override fun onKeyguardShowingChanged() {
                if (keyguardStateController.isShowing) close()
            }
        }

        private val configListener = object : ConfigurationController.ConfigurationListener {
            override fun onConfigChanged(newConfig: Configuration) {
                if (session === this@Session) refresh()
            }
        }

        private val taskListener = object : TaskStackChangeListener {
            override fun onTaskRemoved(taskId: Int) {
                if (session === this@Session) drop(taskId)
            }
        }

        private val switchObserver = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                settings.read()
                if (!settings.enabled && session === this@Session) close()
            }
        }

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

        fun show(frame: Frame) {
            view.bind(frame.layout, settings.windows, frame.density,
                tasks.drop(1).mapNotNull { items[it] })
        }

        fun refresh() {
            val frame = frame()
            host.relayout(params(frame))
            show(frame)
            shell.place(frame.place)
        }

        fun drop(taskId: Int) {
            if (taskId == tasks[0] || taskId !in tasks) return
            tasks = tasks - taskId
            if (tasks.size < WorkbenchLayout.MIN_APPS) close() else refresh()
        }

        fun listen() {
            keyguardStateController.addCallback(keyguardCallback)
            configurationController.addCallback(configListener)
            taskStackChangeListeners.registerTaskStackListener(taskListener)
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(WorkbenchSettings.KEY_ENABLED), false, switchObserver,
                UserHandle.USER_ALL)
        }

        fun unlisten() {
            keyguardStateController.removeCallback(keyguardCallback)
            configurationController.removeCallback(configListener)
            taskStackChangeListeners.unregisterTaskStackListener(taskListener)
            context.contentResolver.unregisterContentObserver(switchObserver)
        }

        fun release() {
            host.release()
            root.release()
        }

        override fun onLeft() {
            if (session !== this) return
            session = null
            unlisten()
            release()
        }

        override fun onTurned() {
            if (session === this) refresh()
        }

        override fun onMain(taskId: Int) {
            if (session !== this || taskId !in tasks) return
            if (tasks[0] != taskId) {
                tasks = listOf(taskId) + (tasks - taskId)
                show(frame())
            }
            val missing = tasks.drop(1).filter { items[it]?.snapshot == null }
            if (missing.isEmpty()) return
            bgExecutor.execute {
                val shots = missing.associateWith { shot(it) }
                mainExecutor.execute {
                    if (session !== this) return@execute
                    shots.forEach { (id, shot) -> if (shot != null) items[id]?.snapshot = shot }
                    view.invalidate()
                }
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
