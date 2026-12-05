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
import android.util.Log
import com.android.systemui.application.SystemUIApplication
import javax.inject.Inject

class WorkbenchShortcutService
@Inject
constructor(
    private val controller: WorkbenchController,
) : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_OPEN && !Process.myUserHandle().isSystem) {
            startServiceAsUser(Intent(intent), UserHandle.SYSTEM)
        } else if (intent?.action == ACTION_OPEN) {
            (application as SystemUIApplication).startSystemUserServicesIfNeeded()
            controller.openRecent()?.let { Log.w(TAG, it) }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_OPEN = "com.android.systemui.action.OPEN_WORKBENCH"
        private const val TAG = "RrWorkbench"
    }
}
