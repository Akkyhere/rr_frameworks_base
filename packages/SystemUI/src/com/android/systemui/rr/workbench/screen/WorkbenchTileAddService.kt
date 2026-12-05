/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench.screen

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.application.SystemUIApplication
import com.android.systemui.qs.QSHost
import com.android.systemui.qs.tiles.RrWorkbenchTile
import dagger.Lazy
import javax.inject.Inject

class WorkbenchTileAddService
@Inject
constructor(
    private val qsHost: Lazy<QSHost>,
) : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ADD && !Process.myUserHandle().isSystem) {
            startServiceAsUser(Intent(intent), UserHandle.SYSTEM)
        } else if (intent?.action == ACTION_ADD && enabled()) {
            (application as SystemUIApplication).startSystemUserServicesIfNeeded()
            qsHost.get().addTile(RrWorkbenchTile.TILE_SPEC)
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun enabled() = Settings.System.getIntForUser(
        contentResolver,
        WorkbenchSettings.KEY_ENABLED,
        0,
        UserHandle.USER_CURRENT,
    ) == 1

    companion object {
        const val ACTION_ADD = "com.android.systemui.action.ADD_WORKBENCH_TILE"
    }
}
