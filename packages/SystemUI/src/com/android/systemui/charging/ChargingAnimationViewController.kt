/*
 * Copyright (C) 2024-2025 Lunaris AOSP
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
package com.android.systemui.charging

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.util.Log
import android.widget.FrameLayout
import com.android.settingslib.Utils
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.policy.KeyguardStateController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject

@SysUISingleton
class ChargingAnimationViewController
@Inject
constructor(
    private val context: Context,
    private val statusBarStateController: StatusBarStateController,
    private val keyguardStateController: KeyguardStateController,
) {

    private val chargingView = ChargingAnimationView(context)
    private val settingsRepo = ChargingAnimationSettingsRepository(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var currentSettings = settingsRepo.currentSettings()
    private var settingsJob: Job? = null

    private var isCharging: Boolean = false
    private var batteryLevel: Int = 0
    private var isKeyguardShowing: Boolean = false
    private var isKeyguardGoingAway: Boolean = false
    private var isDozing: Boolean = false
    private var isPanelExpanded: Boolean = false
    private var wasCharging: Boolean = false

    private var shouldShowAnimation: Boolean = false
    private var animationShownThisChargingSession: Boolean = false
    private var imageFlowLoaded: Boolean = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    updateBatteryStatus(intent)
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    isCharging = true
                    animationShownThisChargingSession = false
                    shouldShowAnimation = true
                    updateVisibility()
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    isCharging = false
                    shouldShowAnimation = false
                    animationShownThisChargingSession = false
                    updateVisibility()
                }
            }
        }
    }

    private val stateListener = object : StatusBarStateController.StateListener {
        override fun onStateChanged(newState: Int) = onBarStateChanged(newState)

        override fun onDozingChanged(isDozing: Boolean) =
            this@ChargingAnimationViewController.onDozingChanged(isDozing)

        override fun onPulsingChanged(pulsing: Boolean) = setPulsing(pulsing)

        override fun onExpandedChanged(isExpanded: Boolean) {
            isPanelExpanded = isExpanded
            updateVisibility()
        }
    }

    private val keyguardCallback = object : KeyguardStateController.Callback {
        override fun onKeyguardShowingChanged() =
            this@ChargingAnimationViewController.onKeyguardShowingChanged(
                keyguardStateController.isShowing
            )

        override fun onKeyguardFadingAwayChanged() =
            this@ChargingAnimationViewController.onKeyguardFadingAwayChanged(
                keyguardStateController.isKeyguardFadingAway
            )

        override fun onKeyguardGoingAwayChanged() =
            this@ChargingAnimationViewController.onKeyguardGoingAwayChanged(
                keyguardStateController.isKeyguardGoingAway
            )
    }

    init {
        INSTANCE = this
        
        isKeyguardShowing = keyguardStateController.isShowing
        isDozing = statusBarStateController.isDozing
        statusBarStateController.addCallback(stateListener)
        keyguardStateController.addCallback(keyguardCallback)
        
        observeSettings()
        registerBatteryReceiver()
        queryInitialBatteryState()
    }

    fun getChargingView(): FrameLayout = chargingView

    private fun observeSettings() {
        settingsJob?.cancel()
        settingsJob = scope.launch {
            settingsRepo.settingsFlow
                .catch { e -> 
                    Log.e(TAG, "Error observing settings", e)
                }
                .collect { settings ->
                    currentSettings = settings
                    updateViewWithSettings(settings)
                }
        }
    }

    private fun updateViewWithSettings(settings: ChargingAnimationSettings) {
        if (settings.isEnabled &&
            settings.animationStyle >= ChargingAnimationView.STYLE_IMAGE_FLOW) {
            loadImageFlowDrawables()
        }
        val accentColor = Utils.getColorAccentDefaultColor(context)
        
        chargingView.apply {
            defaultChargingColor = 0xFF4CAF50.toInt()
            this.accentColor = accentColor
            colorMode = settings.colorMode
            animationStyle = settings.animationStyle
            rippleOpacity = settings.rippleOpacity
            glowIntensity = settings.glowIntensity
            arcCount = settings.arcCount
            imageFlowOpacity = settings.imageFlowOpacity
            imageFlowStrength = settings.imageFlowStrength
            imageFlowDrawableIndex = settings.imageFlowDrawableIndex
        }
        
        updateVisibility()
    }

    private fun loadImageFlowDrawables() {
        if (imageFlowLoaded) return
        imageFlowLoaded = true
        val drawables: Array<Drawable?> = IMAGE_FLOW_DRAWABLE_RES_IDS.map { resId ->
            try {
                context.getDrawable(resId)
            } catch (e: Resources.NotFoundException) {
                Log.e(TAG, "Missing image flow drawable resource: $resId", e)
                null
            }
        }.toTypedArray()

        chargingView.setImageFlowDrawables(drawables)
    }

    private fun registerBatteryReceiver() {
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            context.registerReceiver(batteryReceiver, filter)
        } catch (e: Exception) {
            Log.e(TAG, "Error registering battery receiver", e)
        }
    }

    private fun queryInitialBatteryState() {
        try {
            val batteryStatus = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            batteryStatus?.let { 
                updateBatteryStatus(it)
                if (isCharging) {
                    shouldShowAnimation = true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error querying initial battery state", e)
        }
    }

    private fun updateBatteryStatus(intent: Intent) {
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        
        val wasChargingBefore = isCharging
        isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                     status == BatteryManager.BATTERY_STATUS_FULL
        
        batteryLevel = (level * 100 / scale).coerceIn(0, 100)
        chargingView.batteryLevel = batteryLevel
        
        if (!wasChargingBefore && isCharging) {
            wasCharging = false
            shouldShowAnimation = true
            animationShownThisChargingSession = false
            updateVisibility()
        } else if (wasChargingBefore && !isCharging) {
            wasCharging = true
            shouldShowAnimation = false
            animationShownThisChargingSession = false
            updateVisibility()
        } else if (isCharging && shouldShowAnimation) {
            updateVisibility()
        }
    }

    private fun updateVisibility() {
        if (!currentSettings.isEnabled) {
            chargingView.hide()
            return
        }

        if (!isCharging || !shouldShowAnimation) {
            chargingView.hide()
            return
        }

        if (isKeyguardGoingAway) {
            chargingView.hide()
            return
        }

        val isPanelCollapsed =
            !isPanelExpanded && statusBarStateController.state != StatusBarState.SHADE_LOCKED

        val shouldShow = when {
            !isPanelCollapsed -> false
            isDozing -> currentSettings.showOnAod
            isKeyguardShowing -> currentSettings.showOnLockscreen
            else -> false
        }

        if (shouldShow && !animationShownThisChargingSession) {
            chargingView.show()
            animationShownThisChargingSession = true
        } else if (shouldShow && animationShownThisChargingSession) {
            if (!chargingView.visible) {
                chargingView.show()
            }
        } else if (!shouldShow) {
            chargingView.hide()
        }
    }

    fun onKeyguardShowingChanged(showing: Boolean) {
        isKeyguardShowing = showing
        updateVisibility()
    }

    fun onKeyguardFadingAwayChanged(fadingAway: Boolean) {
        isKeyguardGoingAway = fadingAway
        updateVisibility()
    }

    fun onKeyguardGoingAwayChanged(goingAway: Boolean) {
        isKeyguardGoingAway = goingAway
        updateVisibility()
    }

    fun onDozingChanged(dozing: Boolean) {
        isDozing = dozing
        updateVisibility()
    }

    fun setPulsing(pulsing: Boolean) {
        if (pulsing && currentSettings.showOnAod && isCharging && shouldShowAnimation) {
            updateVisibility()
        }
    }

    fun onExpandedFractionChanged(expandedFraction: Float) {
        updateVisibility()
    }

    fun onQsVisibilityChanged(visible: Boolean) {
        updateVisibility()
    }

    fun onBarStateChanged(state: Int) {
        updateVisibility()
    }

    fun onStartedWakingUp() {
        updateVisibility()
    }

    fun onScreenTurnedOff() {
        updateVisibility()
    }

    fun cleanup() {
        try {
            context.unregisterReceiver(batteryReceiver)
            statusBarStateController.removeCallback(stateListener)
            keyguardStateController.removeCallback(keyguardCallback)
        } catch (e: Exception) {
            Log.e(TAG, "Error during cleanup", e)
        }
        settingsJob?.cancel()
        scope.cancel()
    }

    companion object {
        private const val TAG = "ChargingAnimViewController"

        private val IMAGE_FLOW_DRAWABLE_RES_IDS = intArrayOf(
            R.drawable.charging_flow_1,
            R.drawable.charging_flow_2,
            R.drawable.charging_flow_3,
            R.drawable.charging_flow_4,
            R.drawable.charging_flow_5,
            R.drawable.charging_flow_6,
            R.drawable.charging_flow_7,
            R.drawable.charging_flow_8,
            R.drawable.charging_flow_9
        )
        
        @Volatile
        private var INSTANCE: ChargingAnimationViewController? = null
        
        @JvmStatic
        fun get(context: Context): ChargingAnimationViewController {
            return INSTANCE ?: throw IllegalStateException(
                "ChargingAnimationViewController not initialized"
            )
        }
    }
}
