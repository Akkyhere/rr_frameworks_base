/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench.screen

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.app.ActivityTaskManager.INVALID_TASK_ID
import android.app.ActivityOptions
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
import android.graphics.RectF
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
import com.android.systemui.rr.workbench.WorkbenchHold
import com.android.systemui.rr.workbench.WorkbenchInsets
import com.android.systemui.rr.workbench.WorkbenchLayout
import com.android.systemui.rr.workbench.WorkbenchMotion
import com.android.systemui.rr.workbench.WorkbenchSide
import com.android.systemui.rr.workbench.WorkbenchSpring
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

    @Volatile private var session: Session? = null
    private var pendingOpen = 0
    private var pendingKeyguardCallback: KeyguardStateController.Callback? = null
    private var pendingSwitchObserver: ContentObserver? = null

    val isOpen: Boolean
        get() = session != null

    override fun start() {
        commandRegistry.registerCommand("workbench") { WorkbenchCommand() }
        context.contentResolver.registerContentObserver(
            Settings.System.getUriFor(WorkbenchSettings.KEY_ENABLED), false,
            object : ContentObserver(mainHandler) {
                override fun onChange(selfChange: Boolean) {
                    if (!WorkbenchSettings(context).enabled) WorkbenchShell.retire()
                }
            },
            UserHandle.USER_ALL)
    }

    fun open(apps: Int, mainTaskId: Int = INVALID_TASK_ID): String? {
        cancelPendingOpen()
        return openNow(apps, mainTaskId)
    }

    fun openTask(apps: Int, taskId: Int): String? {
        cancelPendingOpen()
        session?.let { closeNow(it) }
        entryReason()?.let { return it }
        if (taskId == INVALID_TASK_ID) return "That recent app is no longer available"
        val main = currentTask()
        if (main?.taskId == taskId) {
            if (main.windowingMode != WINDOWING_MODE_FULLSCREEN) {
                return "The app on screen can't be the main app"
            }
            if (WorkbenchShell.fits(main)) return openNow(apps, taskId)
        } else if (!activityManagerWrapper.startActivityFromRecents(
                taskId, ActivityOptions.makeBasic())) {
            return "The selected app could not be opened"
        }
        listenForPendingOpen(pendingOpen)
        waitForTask(apps, taskId, pendingOpen, MAX_OPEN_ATTEMPTS)
        return null
    }

    fun openRecent(apps: Int = DEFAULT_APPS): String? {
        cancelPendingOpen()
        entryReason()?.let { return it }
        val recent = recents(INVALID_TASK_ID).firstOrNull()
            ?: return "There is no recent app to open"
        return openTask(apps, recent.taskId)
    }

    fun canOpenCurrent(): Boolean {
        if (entryReason() != null) return false
        val main = currentTask() ?: return false
        return WorkbenchShell.fits(main) && recents(main.taskId).isNotEmpty()
    }

    private fun openNow(apps: Int, mainTaskId: Int): String? {
        session?.let { closeNow(it) }
        val settings = WorkbenchSettings(context)
        entryReason(settings)?.let { return it }
        val shell = WorkbenchShell.get() ?: return "The shell is not ready"
        val main = currentTask()
        if (main == null || !WorkbenchShell.fits(main) ||
            (mainTaskId != INVALID_TASK_ID && mainTaskId != main.taskId)) {
            return "The app on screen can't be the main app"
        }
        val count = apps.coerceIn(WorkbenchLayout.MIN_APPS, WorkbenchLayout.MAX_APPS)
        val strip = recents(main.taskId).take(count - 1)
        if (strip.isEmpty()) return "The workbench needs a second recent app"
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return "No display"
        val infos = listOf<TaskInfo>(main) + strip
        val root = SurfaceControl.Builder().setName(TITLE).setContainerLayer()
            .setCallsite("WorkbenchController.open").build()
        val veilRoot = SurfaceControl.Builder().setName(VEIL_TITLE).setContainerLayer()
            .setCallsite("WorkbenchController.open").build()
        val host = SurfaceControlViewHost(context, display,
            WindowlessWindowManager(context.resources.configuration, root, null), TITLE)
        val veilHost = SurfaceControlViewHost(context, display,
            WindowlessWindowManager(context.resources.configuration, veilRoot, null), VEIL_TITLE)
        val s = Session(settings, shell, infos.map { it.taskId }, root, host, veilRoot, veilHost,
            infos.associate { it.taskId to item(it) }.toMutableMap())
        session = s
        host.setView(s.view, params(s.frame()))
        veilHost.setView(s.veil, params(s.frame(), false))
        s.render(WorkbenchMotion.ENTER, true, entering = true)
        s.listen()
        shell.open(main.taskId, s.frame().place, root, veilRoot, s, mainExecutor)
        load(s, infos)
        return null
    }

    fun close() {
        cancelPendingOpen()
        close(true)
    }

    fun back() {
        mainExecutor.execute { close() }
    }

    private fun entryReason(settings: WorkbenchSettings = WorkbenchSettings(context)): String? {
        if (!settings.enabled) {
            return "The workbench is off: adb shell settings put system rr_workbench 1"
        }
        if (keyguardStateController.isShowing) return "Not over the lock screen"
        if (WorkbenchShell.get() == null) return "The shell is not ready"
        if (displayManager.getDisplay(Display.DEFAULT_DISPLAY) == null) return "No display"
        return null
    }

    private fun currentTask() =
        activityManagerWrapper.getRunningTasks(false, Display.DEFAULT_DISPLAY).firstOrNull()

    private fun waitForTask(apps: Int, taskId: Int, token: Int, attempts: Int) {
        mainHandler.postDelayed({
            if (token != pendingOpen) return@postDelayed
            bgExecutor.execute {
                val main = currentTask()
                val ready = main?.taskId == taskId && WorkbenchShell.fits(main)
                mainExecutor.execute { tryPendingOpen(apps, taskId, token, attempts, ready) }
            }
        }, OPEN_RETRY_DELAY_MS)
    }

    private fun tryPendingOpen(apps: Int, taskId: Int, token: Int, attempts: Int, ready: Boolean) {
        if (token != pendingOpen) return
        if (ready) {
            finishPendingOpen(token)
            val reason = openNow(apps, taskId)
            if (reason != null) Log.w(TAG, "Unable to open the requested app: $reason")
            return
        }
        if (attempts > 1) {
            waitForTask(apps, taskId, token, attempts - 1)
        } else {
            finishPendingOpen(token)
            Log.w(TAG, "The requested app did not reach the foreground")
        }
    }

    private fun listenForPendingOpen(token: Int) {
        val keyguardCallback = object : KeyguardStateController.Callback {
            override fun onKeyguardShowingChanged() {
                if (token == pendingOpen && keyguardStateController.isShowing) {
                    cancelPendingOpen()
                }
            }
        }
        val switchObserver = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                if (token != pendingOpen) return
                if (Settings.System.getIntForUser(context.contentResolver,
                        WorkbenchSettings.KEY_ENABLED, 0, UserHandle.USER_CURRENT) != 1) {
                    cancelPendingOpen()
                }
            }
        }
        pendingKeyguardCallback = keyguardCallback
        pendingSwitchObserver = switchObserver
        keyguardStateController.addCallback(keyguardCallback)
        context.contentResolver.registerContentObserver(
            Settings.System.getUriFor(WorkbenchSettings.KEY_ENABLED), false, switchObserver,
            UserHandle.USER_ALL)
    }

    private fun cancelPendingOpen() {
        pendingOpen++
        stopListeningForPendingOpen()
    }

    private fun finishPendingOpen(token: Int) {
        if (token != pendingOpen) return
        pendingOpen++
        stopListeningForPendingOpen()
    }

    private fun stopListeningForPendingOpen() {
        pendingKeyguardCallback?.let { keyguardStateController.removeCallback(it) }
        pendingKeyguardCallback = null
        pendingSwitchObserver?.let { context.contentResolver.unregisterContentObserver(it) }
        pendingSwitchObserver = null
    }

    private fun close(animated: Boolean) {
        val s = session ?: return
        if (animated) {
            s.startExit()
        } else {
            closeNow(s)
        }
    }

    private fun closeNow(s: Session) {
        if (session === s) session = null
        s.unlisten()
        s.cancel()
        s.shell.close { mainExecutor.execute { s.release() } }
    }

    fun swap(slot: Int) {
        val s = session ?: return
        if (s.closing) return
        if (slot !in 1 until s.tasks.size) return
        s.view.dismissMenu()
        s.view.absorb()
        s.releaseHolds()
        val leaving = s.tasks[0]
        s.tasks = WorkbenchFocus.swap(s.tasks, slot)
        s.refreshShot(leaving)
        s.render(WorkbenchMotion.SWITCH, true)
    }

    private fun recents(main: Int): List<ActivityManager.RecentTaskInfo> {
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
            .toList()
    }

    private fun load(s: Session, infos: List<TaskInfo>) {
        val main = s.tasks[0]
        bgExecutor.execute {
            val loaded = infos.map {
                Triple(it.taskId, art(it), if (it.taskId == main) null else shot(it.taskId))
            }
            mainExecutor.execute {
                if (session !== s) return@execute
                for ((id, face, snapshot) in loaded) {
                    val item = s.items[id] ?: continue
                    if (face.icon != null) item.icon = face.icon
                    if (!face.label.isNullOrEmpty()) item.label = face.label
                    if (snapshot != null) item.snapshot = snapshot
                }
                s.view.redraw()
            }
        }
    }

    private fun shot(taskId: Int): Bitmap? = try {
        activityManagerWrapper.getTaskThumbnail(taskId, true).thumbnail
    } catch (e: RuntimeException) {
        Log.w(TAG, "No snapshot for task $taskId", e)
        null
    }

    private fun item(info: TaskInfo) = WorkbenchView.Item(color(info)).apply {
        packageName = packageOf(info)
        label = labelOf(info)
    }

    private fun packageOf(info: TaskInfo): String {
        val component = info.baseActivity ?: info.baseIntent?.component ?: info.realActivity
            ?: info.topActivity
        return component?.packageName ?: ""
    }

    private fun labelOf(info: TaskInfo): String {
        val described = info.taskDescription?.label?.toString()
        if (!described.isNullOrEmpty()) return described
        return packageOf(info)
    }

    private class Art(val icon: Drawable?, val label: String?)

    private fun art(info: TaskInfo): Art {
        val component = info.baseActivity ?: info.baseIntent?.component ?: info.realActivity
            ?: info.topActivity ?: return Art(null, null)
        return try {
            val user = UserHandle.of(info.userId)
            val pm = context.createContextAsUser(user, 0).packageManager
            val icon = pm.getUserBadgedIcon(pm.getActivityIcon(component), user)
            val label = pm.getActivityInfo(component, 0).loadLabel(pm)?.toString()
            Art(icon, label)
        } catch (e: Exception) {
            Log.w(TAG, "No icon for $component", e)
            Art(null, null)
        }
    }

    private fun color(info: TaskInfo): Int {
        val description = info.taskDescription ?: return WorkbenchView.PLACEHOLDER
        var color = description.backgroundColor
        if (Color.alpha(color) == 0) color = description.primaryColor
        return if (Color.alpha(color) == 0) WorkbenchView.PLACEHOLDER else color or Color.BLACK
    }

    private fun params(frame: Frame, touchable: Boolean = true) = WindowManager.LayoutParams(
        frame.width, frame.height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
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
        val veilRoot: SurfaceControl,
        val veilHost: SurfaceControlViewHost,
        val items: MutableMap<Int, WorkbenchView.Item>,
    ) : WorkbenchShell.Listener {
        val focus = WorkbenchFocus()
        var pinnedId = INVALID_TASK_ID
        var closing = false
            private set
        private var menuOpen = false
        private var listening = false
        private var released = false
        val veil = WorkbenchVeil(context, object : WorkbenchVeil.Host {
            override fun onPin(slot: Int) {
                pinAt(slot)
            }

            override fun onRemove(slot: Int) {
                removeAt(slot, false)
            }
        })
        val view = WorkbenchView(context, object : WorkbenchView.Host {
            override fun onSwap(slot: Int) {
                if (session !== this@Session) return
                swap(slot)
            }

            override fun onDrag(slot: Int, active: Boolean) {
                if (session !== this@Session || closing || slot !in 1 until tasks.size) return
                val changed = if (active) focus.hold(WorkbenchHold.SLIDE_REMOVE, slot)
                    else focus.release(WorkbenchHold.SLIDE_REMOVE)
                if (changed) render(WorkbenchMotion.MAIN_SIZE, false)
            }

            override fun onRemove(slot: Int, slid: Boolean): Boolean {
                if (session !== this@Session || closing) return false
                return removeAt(slot, slid)
            }

            override fun onMenu(slot: Int, key: Int, bounds: RectF, open: Boolean) {
                if (session !== this@Session || closing) return
                if (!open) {
                    menuOpen = false
                    veil.hideMenu()
                    veilHost.relayout(params(frame(), false))
                    if (focus.release(WorkbenchHold.POP_MENU)) {
                        render(WorkbenchMotion.MAIN_SIZE, false)
                    }
                    return
                }
                if (slot !in 1 until tasks.size || tasks[slot] != key) return
                menuOpen = true
                veil.showMenu(slot, bounds, pinnedId == key)
                veilHost.relayout(params(frame(), true))
                if (focus.hold(WorkbenchHold.POP_MENU, slot)) {
                    render(WorkbenchMotion.MAIN_SIZE, false)
                }
            }

            override fun onPin(slot: Int) {
                pinAt(slot)
            }

            override fun onAdd() {
                addNext()
            }

            override fun onLayout() {
                if (!closing) switchLayout()
            }

            override fun onExit() {
                if (session === this@Session) close()
            }

            override fun pinned(): Int {
                if (session !== this@Session) return INVALID_TASK_ID
                return pinnedId
            }

            override fun removable(slot: Int): Boolean {
                if (closing) return false
                val id = tasks.getOrNull(slot) ?: return false
                return !locked(id)
            }

            override fun onPose(want: Int, poses: List<Pair<Int, WorkbenchPlace>>) {
                if (session !== this@Session) return
                shell.aim(want, poses)
            }

            override fun onVeil(
                icon: Drawable?,
                left: Float,
                top: Float,
                right: Float,
                bottom: Float,
                radius: Float,
                alpha: Float,
            ) {
                if (session !== this@Session) return
                veil.show(icon, left, top, right, bottom, radius, alpha)
            }

            override fun onSettled() {
                if (session === this@Session && closing) closeNow(this@Session)
            }

            override fun covered(): Int {
                val live = shell.showing
                return if (live != INVALID_TASK_ID) live else tasks.firstOrNull() ?: INVALID_TASK_ID
            }
        })

        private val keyguardCallback = object : KeyguardStateController.Callback {
            override fun onKeyguardShowingChanged() {
                if (keyguardStateController.isShowing) close(false)
            }
        }

        private val configListener = object : ConfigurationController.ConfigurationListener {
            override fun onConfigChanged(newConfig: Configuration) {
                if (session === this@Session && !closing) refresh()
            }
        }

        private val taskListener = object : TaskStackChangeListener {
            override fun onTaskRemoved(taskId: Int) {
                if (session === this@Session && !closing) drop(taskId)
            }
        }

        private val switchObserver = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                settings.read()
                if (!settings.enabled && session === this@Session) close(false)
            }
        }

        fun releaseHolds() {
            for (hold in WorkbenchHold.values()) focus.release(hold)
        }

        fun frame(): Frame {
            if (focus.focused !in 1 until tasks.size) releaseHolds()
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            var density = context.resources.displayMetrics.density
            if (density <= 0f) density = 1f
            val apps = tasks.size.coerceIn(WorkbenchLayout.MIN_APPS, WorkbenchLayout.MAX_APPS)
            if (bounds.width() <= 0 || bounds.height() <= 0) {
                val layout = WorkbenchLayout.of(1f, 2f, WorkbenchInsets(0f, 0f, 0f, 0f), apps,
                    WorkbenchSide.LEFT, focus.focused)
                return Frame(bounds.width().coerceAtLeast(0), bounds.height().coerceAtLeast(0),
                    density, layout, WorkbenchPlace(0f, 0f, 1f, layout.main.radius, false))
            }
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
                apps, side, focus.focused,
            )
            val main = layout.main
            val place = WorkbenchPlace(main.flat.left * density, main.flat.top * density,
                main.scaleX, main.radius * density, hideBars)
            return Frame(bounds.width(), bounds.height(), density, layout, place)
        }

        fun render(
            spec: WorkbenchSpring?,
            stagger: Boolean,
            veil: Boolean = false,
            entering: Boolean = false,
        ) {
            val frame = frame()
            host.relayout(params(frame))
            veilHost.relayout(params(frame, menuOpen))
            view.render(frame.layout, settings.windows, frame.density, frame.width, frame.height,
                tasks, items, spec, stagger, frame.place.hideBars, veil, entering)
            if (spec == null) shell.place(frame.place)
        }

        fun refresh() {
            if (closing) return
            view.dismissMenu()
            view.absorb()
            render(null, false)
        }

        fun removeAt(slot: Int, slid: Boolean): Boolean {
            if (closing || slot !in 1 until tasks.size) return false
            view.dismissMenu()
            val id = tasks[slot]
            if (locked(id)) return false
            if (pinnedId == id) pinnedId = INVALID_TASK_ID
            view.slide(id, slid)
            releaseHolds()
            tasks = tasks - id
            if (tasks.size < WorkbenchLayout.MIN_APPS) close()
            else render(WorkbenchMotion.RELAYOUT, true)
            return true
        }

        private fun locked(taskId: Int): Boolean {
            val pkg = items[taskId]?.packageName ?: return false
            if (pkg.isEmpty()) return false
            val raw = Settings.System.getStringForUser(context.contentResolver,
                RECENTS_LOCKED_TASKS, UserHandle.USER_CURRENT) ?: return false
            return raw.split(',').any { it.isNotBlank() && it == pkg }
        }

        fun pinAt(slot: Int) {
            if (session !== this || closing) return
            val id = tasks.getOrNull(slot) ?: return
            view.dismissMenu()
            pinnedId = if (pinnedId == id) INVALID_TASK_ID else id
            view.redraw()
        }

        fun addNext() {
            if (session !== this || closing || tasks.size >= WorkbenchLayout.MAX_APPS) return
            val main = tasks.firstOrNull() ?: return
            val info = recents(main).firstOrNull { it.taskId !in tasks } ?: return
            view.absorb()
            releaseHolds()
            view.dismissMenu()
            tasks = tasks + info.taskId
            items[info.taskId] = item(info)
            render(WorkbenchMotion.ENTER, true)
            load(this, listOf(info))
        }

        fun switchLayout() {
            if (session !== this || closing) return
            view.absorb()
            view.dismissMenu()
            releaseHolds()
            val layout = if (settings.layout == WorkbenchSettings.LAYOUT_LEFT) {
                WorkbenchSettings.LAYOUT_TOP
            } else {
                WorkbenchSettings.LAYOUT_LEFT
            }
            Settings.System.putIntForUser(context.contentResolver, WorkbenchSettings.KEY_LAYOUT,
                layout, UserHandle.USER_CURRENT)
            settings.read()
            render(WorkbenchMotion.RELAYOUT, true, true)
        }

        fun refreshShot(taskId: Int) {
            bgExecutor.execute {
                val bitmap = shot(taskId)
                mainExecutor.execute {
                    if (session !== this@Session || closing || bitmap == null) return@execute
                    items[taskId]?.snapshot = bitmap
                    view.redraw()
                }
            }
        }

        fun drop(taskId: Int) {
            if (closing || taskId !in tasks || taskId == shell.showing) return
            view.dismissMenu()
            if (pinnedId == taskId) pinnedId = INVALID_TASK_ID
            releaseHolds()
            tasks = tasks - taskId
            liveFirst()
            if (tasks.size < WorkbenchLayout.MIN_APPS) close() else refresh()
        }

        private fun liveFirst(): Boolean {
            val slot = tasks.indexOf(shell.showing)
            if (slot <= 0) return false
            tasks = WorkbenchFocus.swap(tasks, slot)
            return true
        }

        fun startExit() {
            if (closing) return
            view.absorb()
            view.dismissMenu()
            releaseHolds()
            closing = true
            unlisten()
            view.exit()
        }

        fun listen() {
            if (listening) return
            listening = true
            keyguardStateController.addCallback(keyguardCallback)
            configurationController.addCallback(configListener)
            taskStackChangeListeners.registerTaskStackListener(taskListener)
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(WorkbenchSettings.KEY_ENABLED), false, switchObserver,
                UserHandle.USER_ALL)
        }

        fun unlisten() {
            if (!listening) return
            listening = false
            keyguardStateController.removeCallback(keyguardCallback)
            configurationController.removeCallback(configListener)
            taskStackChangeListeners.unregisterTaskStackListener(taskListener)
            context.contentResolver.unregisterContentObserver(switchObserver)
        }

        fun release() {
            if (released) return
            released = true
            cancel()
            host.release()
            veilHost.release()
            root.release()
            veilRoot.release()
        }

        fun cancel() {
            menuOpen = false
            view.cancel()
            veil.cancel()
            veilHost.relayout(params(frame(), false))
        }

        override fun onLeft() {
            if (session !== this) return
            session = null
            unlisten()
            release()
        }

        override fun onTurned() {
            if (session === this && !closing) refresh()
        }

        override fun onRefused(taskId: Int) {
            if (session !== this || closing) return
            if (recents(INVALID_TASK_ID).none { it.taskId == taskId }) {
                drop(taskId)
                return
            }
            view.absorb()
            releaseHolds()
            if (liveFirst()) render(WorkbenchMotion.SWITCH, true)
        }

        override fun onMain(arrived: Int) {
            if (session !== this || closing || arrived !in tasks) return
            val strip = tasks.filter { it != shell.showing }
            if (strip.isEmpty()) return
            bgExecutor.execute {
                val shots = strip.associateWith { shot(it) }
                mainExecutor.execute {
                    if (session !== this@Session || closing) return@execute
                    shots.forEach { (id, bitmap) ->
                        if (bitmap != null) items[id]?.snapshot = bitmap
                    }
                    view.redraw()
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
        private const val VEIL_TITLE = "RRWorkbenchVeil"
        private const val MAX_RECENTS = 20
        const val DEFAULT_APPS = 4
        private const val OPEN_RETRY_DELAY_MS = 25L
        private const val MAX_OPEN_ATTEMPTS = 80
        private const val RECENTS_LOCKED_TASKS = "recents_locked_tasks"
    }
}
