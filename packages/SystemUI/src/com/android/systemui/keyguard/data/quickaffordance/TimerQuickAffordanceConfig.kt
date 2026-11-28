/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.keyguard.data.quickaffordance

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import com.android.systemui.ActivityIntentHelper
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.shade.ShadeDisplayAware
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher

@SysUISingleton
class TimerQuickAffordanceConfig
@Inject
constructor(
    @ShadeDisplayAware context: Context,
    packageManager: PackageManager,
    activityIntentHelper: ActivityIntentHelper,
    userTracker: UserTracker,
    @Background backgroundDispatcher: CoroutineDispatcher,
) :
    AppQuickAffordanceConfig(
        context,
        packageManager,
        activityIntentHelper,
        userTracker,
        backgroundDispatcher,
        key = BuiltInKeyguardQuickAffordanceKeys.TIMER,
        nameResourceId = R.string.rr_shortcut_timer,
        pickerIconResourceId = R.drawable.rr_shortcut_timer,
    ) {

    override val intent: Intent
        get() = Intent(AlarmClock.ACTION_SET_TIMER)
}
