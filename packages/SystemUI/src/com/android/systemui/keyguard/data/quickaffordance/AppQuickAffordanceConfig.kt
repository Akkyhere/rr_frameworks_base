/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.keyguard.data.quickaffordance

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.android.systemui.ActivityIntentHelper
import com.android.systemui.animation.Expandable
import com.android.systemui.common.shared.model.ContentDescription
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.settings.UserTracker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

abstract class AppQuickAffordanceConfig(
    private val context: Context,
    protected val packageManager: PackageManager,
    private val activityIntentHelper: ActivityIntentHelper,
    protected val userTracker: UserTracker,
    private val backgroundDispatcher: CoroutineDispatcher,
    override val key: String,
    private val nameResourceId: Int,
    override val pickerIconResourceId: Int,
) : KeyguardQuickAffordanceConfig {

    protected abstract val intent: Intent

    override fun pickerName(): String = context.getString(nameResourceId)

    override val lockScreenState: Flow<KeyguardQuickAffordanceConfig.LockScreenState>
        get() = flow {
            emit(
                if (isLaunchable()) {
                    KeyguardQuickAffordanceConfig.LockScreenState.Visible(
                        icon =
                            Icon.Resource(
                                pickerIconResourceId,
                                ContentDescription.Resource(nameResourceId),
                            )
                    )
                } else {
                    KeyguardQuickAffordanceConfig.LockScreenState.Hidden
                }
            )
        }

    override suspend fun getPickerScreenState(): KeyguardQuickAffordanceConfig.PickerScreenState {
        return if (isLaunchable()) {
            super.getPickerScreenState()
        } else {
            KeyguardQuickAffordanceConfig.PickerScreenState.UnavailableOnDevice
        }
    }

    override fun onTriggered(
        expandable: Expandable?
    ): KeyguardQuickAffordanceConfig.OnTriggeredResult {
        val intent = intent
        return KeyguardQuickAffordanceConfig.OnTriggeredResult.StartActivity(
            intent = intent,
            canShowWhileLocked =
                activityIntentHelper.wouldShowOverLockscreen(intent, userTracker.userId),
        )
    }

    protected open suspend fun isLaunchable(): Boolean {
        return withContext(backgroundDispatcher) {
            packageManager
                .queryIntentActivitiesAsUser(
                    intent,
                    PackageManager.MATCH_DEFAULT_ONLY or
                        PackageManager.MATCH_DIRECT_BOOT_AWARE or
                        PackageManager.MATCH_DIRECT_BOOT_UNAWARE,
                    userTracker.userId,
                )
                .isNotEmpty()
        }
    }
}
