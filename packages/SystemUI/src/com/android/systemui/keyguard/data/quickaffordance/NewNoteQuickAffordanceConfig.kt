/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.keyguard.data.quickaffordance

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.android.systemui.ActivityIntentHelper
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.notetask.NoteTaskEnabledKey
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.shade.ShadeDisplayAware
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher

@SysUISingleton
class NewNoteQuickAffordanceConfig
@Inject
constructor(
    @ShadeDisplayAware context: Context,
    packageManager: PackageManager,
    activityIntentHelper: ActivityIntentHelper,
    userTracker: UserTracker,
    @Background backgroundDispatcher: CoroutineDispatcher,
    @NoteTaskEnabledKey private val isNoteTaskEnabled: Boolean,
) :
    AppQuickAffordanceConfig(
        context,
        packageManager,
        activityIntentHelper,
        userTracker,
        backgroundDispatcher,
        key = BuiltInKeyguardQuickAffordanceKeys.NEW_NOTE,
        nameResourceId = R.string.rr_shortcut_note,
        pickerIconResourceId = R.drawable.rr_shortcut_note,
    ) {

    override val intent: Intent
        get() = Intent(Intent.ACTION_CREATE_NOTE)

    override suspend fun isLaunchable(): Boolean = !isNoteTaskEnabled && super.isLaunchable()
}
