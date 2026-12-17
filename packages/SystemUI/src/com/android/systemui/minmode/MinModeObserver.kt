/*
 * Copyright (C) 2025 The Android Open Source Project
 * Copyright (C) 2026 The Resurrected Remix Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.minmode

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.app.TaskStackListener
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.IWindowManager
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.power.shared.model.WakefulnessState
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.shared.settings.data.repository.SecureSettingsRepository
import com.android.systemui.statusbar.notification.domain.interactor.HeadsUpNotificationInteractor
import com.android.wm.shell.bubbles.Bubbles
import dagger.Lazy
import java.util.Optional
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates AOD MinMode lifecycle transitions between [MinModeProvider], [PowerInteractor],
 * [ActivityTaskManager], [DozeMachine], and [Settings.Global.MINMODE_ACTIVE].
 */
@SysUISingleton
class MinModeObserver
@Inject
constructor(
    private val context: Context,
    private val powerInteractor: PowerInteractor,
    @param:Application private val coroutineScope: CoroutineScope,
    @param:Background private val bgDispatcher: CoroutineDispatcher,
    private val minModeStateDataSource: MinModeStateDataSource,
    private val activityTaskManager: ActivityTaskManager,
    private val powerManager: PowerManager,
    private val windowManager: IWindowManager,
    private val shadeInteractor: Lazy<ShadeInteractor>,
    private val headsUpNotificationInteractor: Lazy<HeadsUpNotificationInteractor>,
    private val bubbles: Optional<Bubbles>,
    secureSettingsRepository: SecureSettingsRepository,
) : MinModeManager {

    private data class MinModeActivityData(
        val name: String,
        val shouldGoHomeWhenLeavingMinMode: Boolean,
    )

    private val clients = CopyOnWriteArrayList<MinModeManager.MinModeEventListener>()
    private val minModeTransitioning = MutableStateFlow(false)
    private val activeSettingLock = Any()

    @Volatile private var minModeState: MinModeState = MinModeState()
    @Volatile private var canSetMinModeActiveSetting: Boolean = true
    @Volatile private var wasMainOrMinModeActivityOnTop: Boolean = false
    @Volatile private var startMinModeFromKeyguard: Boolean = false

    private var wakefulnessStateJob: Job? = null
    private var shadeCollapsedJob: Job? = null
    private var startMinModeJob: Job? = null
    private var finalDeviceLockJob: Job? = null

    private val taskStackListener =
        object : TaskStackListener() {
            override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
                val topActivityName = taskInfo.topActivity?.className ?: return
                if (wasMainOrMinModeActivityOnTop) {
                    onMinModeActivityInForeground(topActivityName)
                }
            }

            override fun onTaskStackChanged() {
                val topActivityName = topActivityName() ?: return
                if (!wasMainOrMinModeActivityOnTop) {
                    onMinModeActivityInForeground(topActivityName)
                }

                val isMinModeOnTop = topActivityName == minModeState.minModeActivity
                setMinModeActiveSetting(isMinModeOnTop && canSetMinModeActiveSetting)

                if (isMinModeOnTop) {
                    if (finalDeviceLockJob?.isActive == true) {
                        finalDeviceLockJob?.cancel()
                    }
                    finalDeviceLockJob =
                        coroutineScope.launch(bgDispatcher) {
                            delay(FINAL_DEVICE_LOCK_DELAY_MS)
                            if (topActivityName() == minModeState.minModeActivity) {
                                lockIfNeeded()
                            }
                        }
                } else if (finalDeviceLockJob?.isActive == true) {
                    finalDeviceLockJob?.cancel()
                }
            }
        }

    init {
        coroutineScope.launch {
            combine(
                minModeStateDataSource.minModeStateFlow,
                secureSettingsRepository.boolSetting(
                    SETTING_AOD_MINMODE_ENABLED,
                    defaultValue = true,
                ),
            ) { state, userEnabled ->
                if (userEnabled) state else MinModeState()
            }
                .distinctUntilChanged()
                .collect { newState -> handleMinModeStateChange(newState) }
        }
    }

    override val isMinModeInForegroundFlow: Flow<Boolean>
        get() = minModeTransitioning

    override fun addListener(callback: MinModeManager.MinModeEventListener) {
        if (!clients.contains(callback)) {
            clients.add(callback)
        }
    }

    override fun removeListener(callback: MinModeManager.MinModeEventListener) {
        clients.remove(callback)
    }

    override fun isMinModeEnabled(): Boolean {
        val state = minModeState
        return state.minModeOn &&
            state.minModeActivity.isNotEmpty() &&
            state.minModePackage.isNotEmpty() &&
            state.mainActivity.isNotEmpty() &&
            state.mainPackage.isNotEmpty()
    }

    private suspend fun handleMinModeStateChange(newState: MinModeState) {
        val prevState = minModeState
        if (prevState.minModeOn && !prevState.minModeForceExit && newState.minModeForceExit) {
            Log.d(TAG, "Going to sleep due to minmode force exit")
            withContext(bgDispatcher) { powerManager.goToSleep(SystemClock.uptimeMillis()) }
        }

        Log.d(TAG, "Setting minModeState to $newState")
        withContext(bgDispatcher) {
            powerManager.suppressAmbientDisplay(SUPPRESS_AMBIENT_DISPLAY_TOKEN, newState.minModeOn)
        }

        val wasOn = prevState.minModeOn
        minModeState = newState
        val isOn = newState.minModeOn

        if (wasOn != isOn) {
            if (isOn) {
                withContext(bgDispatcher) {
                    activityTaskManager.registerTaskStackListener(taskStackListener)
                }
            } else {
                withContext(bgDispatcher) {
                    activityTaskManager.unregisterTaskStackListener(taskStackListener)
                }
                startMinModeJob?.cancel()
                finalDeviceLockJob?.cancel()
                startMinModeFromKeyguard = false
            }
            updateWakefulnessSubscription(isOn)
            updateShadeStateSubscription(isOn)
        }

        if (!isOn && wasOn) {
            minModeTransitioning.value = false
        }
        if (!isOn) {
            withContext(bgDispatcher) { setMinModeActiveSetting(false) }
        }

        notifyClients()
    }

    private fun updateWakefulnessSubscription(active: Boolean) {
        if (wakefulnessStateJob?.isActive == true) {
            wakefulnessStateJob?.cancel()
        }
        if (!active) {
            return
        }
        wakefulnessStateJob =
            coroutineScope.launch {
                powerInteractor.detailedWakefulness.collect { wakefulness ->
                    handleWakefulnessState(wakefulness.internalWakefulnessState)
                }
            }
    }

    private fun updateShadeStateSubscription(active: Boolean) {
        if (shadeCollapsedJob?.isActive == true) {
            shadeCollapsedJob?.cancel()
        }
        if (!active) {
            return
        }
        shadeCollapsedJob =
            coroutineScope.launch {
                combine(
                    shadeInteractor.get().isQsExpanded,
                    shadeInteractor.get().isShadeFullyCollapsed,
                    headsUpNotificationInteractor.get().hasPinnedRows,
                ) { isQsExpanded, isShadeFullyCollapsed, hasPinnedRows ->
                    !isQsExpanded && isShadeFullyCollapsed && !hasPinnedRows
                }
                    .distinctUntilChanged()
                    .collect { canSetActive ->
                        canSetMinModeActiveSetting = canSetActive
                        withContext(bgDispatcher) {
                            val isMinModeOnTop = topActivityName() == minModeState.minModeActivity
                            setMinModeActiveSetting(isMinModeOnTop && canSetActive)
                        }
                    }
            }
    }

    private suspend fun handleWakefulnessState(state: WakefulnessState) {
        when (state) {
            WakefulnessState.STARTING_TO_SLEEP -> {
                if (!minModeState.minModeOn) {
                    return
                }
                val fg = withContext(bgDispatcher) { getCurrentForegroundActivity() }
                if (
                    fg == null ||
                        !fg.shouldGoHomeWhenLeavingMinMode ||
                        fg.name != minModeState.minModeActivity
                ) {
                    minModeTransitioning.value = true
                }
                Log.d(TAG, "MinMode is starting")
                if (fg == null) {
                    Log.w(TAG, "No processes in ActivityManager. Skipping.")
                    minModeTransitioning.value = false
                    return
                }
                if (startMinModeJob?.isActive == true || startMinModeFromKeyguard) {
                    Log.d(TAG, "Previous job is active. Skipping.")
                    startMinModeJob?.cancel()
                    minModeTransitioning.value = false
                    startMinModeFromKeyguard = false
                    return
                }

                val isMinModeOnTop = fg.name == minModeState.minModeActivity
                val isMainOnTop = fg.name == minModeState.mainActivity
                val isKeyguardLocked = withContext(bgDispatcher) { windowManager.isKeyguardLocked }
                val shouldGoHome = fg.shouldGoHomeWhenLeavingMinMode && isMinModeOnTop
                wasMainOrMinModeActivityOnTop = isMainOnTop || isMinModeOnTop

                if (shouldGoHome) {
                    powerInteractor.wakeUpForFullScreenIntent()
                    val homeIntent =
                        Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_HOME)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(homeIntent)
                    minModeTransitioning.value = false
                } else if (!isKeyguardLocked) {
                    startMinModeFromKeyguard = true
                } else {
                    startMinModeJob =
                        coroutineScope.launch {
                            delay(START_MINMODE_DELAY_MS)
                            if (isMinModeOnTop) {
                                launchActivity(
                                    minModeState.mainPackage,
                                    minModeState.mainActivity,
                                    null,
                                )
                            } else {
                                launchActivity(
                                    minModeState.minModePackage,
                                    minModeState.minModeActivity,
                                    ACTION_START_MINMODE,
                                )
                            }
                        }
                }
            }
            WakefulnessState.ASLEEP -> {
                if (startMinModeFromKeyguard) {
                    Log.d(TAG, "Launching MinMode activity from sleep")
                    launchActivity(
                        minModeState.minModePackage,
                        minModeState.minModeActivity,
                        ACTION_START_MINMODE,
                    )
                    powerInteractor.wakeUpForFullScreenIntent()
                    startMinModeFromKeyguard = false
                }
                if (minModeState.minModeOn) {
                    withContext(bgDispatcher) { lockIfNeeded() }
                }
            }
            WakefulnessState.AWAKE -> {
                delay(MINMODE_TRANSITION_END_DELAY_MS)
                minModeTransitioning.value = false
            }
            WakefulnessState.STARTING_TO_WAKE -> {
                // No-op.
            }
        }
    }

    private fun getCurrentForegroundActivity(): MinModeActivityData? {
        val tasks = activityTaskManager.getTasks(3) ?: return null
        var shouldGoHome = false
        for (task in tasks) {
            val pos = task.positionInParent
            val isOffsetInParent = pos != null && pos.x != 0 && pos.y != 0
            if (task.topActivity?.className == minModeState.mainActivity && isOffsetInParent) {
                shouldGoHome = true
                break
            }
        }
        if (!shouldGoHome) {
            shouldGoHome =
                tasks.any { task ->
                    task.topActivity?.packageName == minModeState.mainPackage &&
                        bubbles.map { it.isAppBubbleTask(task) }.orElse(false)
                }
        }
        val topActivityName = topActivityName() ?: return null
        return MinModeActivityData(topActivityName, shouldGoHome)
    }

    private fun topActivityName(): String? =
        activityTaskManager.getTasks(1, true)?.firstOrNull()?.topActivity?.className

    private fun onMinModeActivityInForeground(topActivityName: String) {
        val isMinModeOnTop = topActivityName == minModeState.minModeActivity
        val isMainOnLockedKeyguard =
            topActivityName == minModeState.mainActivity && windowManager.isKeyguardLocked
        if (isMinModeOnTop || isMainOnLockedKeyguard) {
            Log.d(TAG, "Wake up. Top activity: $topActivityName")
            powerInteractor.wakeUpForFullScreenIntent()
        }
    }

    private fun launchActivity(packageName: String, activityName: String, action: String?) {
        try {
            val intent =
                Intent(action)
                    .setComponent(ComponentName(packageName, activityName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch activity", e)
            minModeTransitioning.value = false
        }
    }

    private fun lockIfNeeded() {
        if (!windowManager.isKeyguardLocked) {
            Log.d(TAG, "Device is unlocked. Locking now...")
            try {
                windowManager.lockNow(null)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to lock the device", e)
            }
        }
    }

    private fun setMinModeActiveSetting(active: Boolean) {
        val value = if (active) 1 else 0
        val resolver = context.contentResolver
        synchronized(activeSettingLock) {
            if (Settings.Global.getInt(resolver, Settings.Global.MINMODE_ACTIVE, 0) == value) {
                return
            }
            Log.d(TAG, "setMinModeActiveSetting: $active")
            Settings.Global.putInt(resolver, Settings.Global.MINMODE_ACTIVE, value)
        }
    }

    private suspend fun notifyClients() {
        val event =
            if (!isMinModeEnabled()) {
                MinModeManager.STATE_NONE
            } else if (withContext(bgDispatcher) { topActivityName() } == minModeState.minModeActivity) {
                MinModeManager.STATE_MINMODE_ACTIVE
            } else {
                MinModeManager.STATE_MINMODE_ENABLED
            }
        for (client in clients) {
            try {
                client.onEvent(event)
            } catch (e: Exception) {
                Log.e(TAG, "Error notifying listener $client", e)
            }
        }
    }

    companion object {
        private const val TAG = "MinModeObserver"
        private const val ACTION_START_MINMODE = "com.android.systemui.action.START_MINMODE"
        private const val SUPPRESS_AMBIENT_DISPLAY_TOKEN = "MinModeObserver:SuppressAmbientDisplay"
        private const val SETTING_AOD_MINMODE_ENABLED = "rr_aod_minmode_enabled"
        private const val START_MINMODE_DELAY_MS = 100L
        private const val MINMODE_TRANSITION_END_DELAY_MS = 200L
        private const val FINAL_DEVICE_LOCK_DELAY_MS = 400L
    }
}
