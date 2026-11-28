/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.keyguard.data.quickaffordance

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.android.systemui.ActivityIntentHelper
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.shade.ShadeDisplayAware
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher

@SysUISingleton
class CalculatorQuickAffordanceConfig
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
        key = BuiltInKeyguardQuickAffordanceKeys.CALCULATOR,
        nameResourceId = R.string.rr_shortcut_calculator,
        pickerIconResourceId = R.drawable.rr_shortcut_calculator,
    ) {

    override val intent: Intent
        get() {
            val calculator = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)
            val activity =
                packageManager
                    .queryIntentActivitiesAsUser(
                        calculator,
                        PackageManager.MATCH_DIRECT_BOOT_AWARE or
                            PackageManager.MATCH_DIRECT_BOOT_UNAWARE,
                        userTracker.userId,
                    )
                    .singleOrNull()
                    ?.activityInfo ?: return calculator
            return Intent.makeMainActivity(ComponentName(activity.packageName, activity.name))
        }
}
