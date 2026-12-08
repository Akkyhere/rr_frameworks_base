/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard

import android.app.ActivityManager
import android.app.ActivityManager.LOCK_TASK_MODE_NONE
import android.app.WindowConfiguration.ACTIVITY_TYPE_HOME
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import com.android.systemui.shared.system.ActivityManagerWrapper
import java.util.concurrent.Executor

/**
 * Brings the home screen up behind the keyguard as it goes away, when
 * [Settings.System.LOCKSCREEN_UNLOCK_TO_HOME] asks for it and the app the keyguard covered is
 * still on top. An app opened from the lock screen, or one showing over it, stays.
 */
class UnlockToHome(private val context: Context, private val bgExecutor: Executor) {

    @Volatile private var coveredTaskId = INVALID_TASK_ID
    @Volatile private var coveredUserId = UserHandle.USER_NULL

    /** Main thread, when the keyguard shows. */
    fun onKeyguardShown(userId: Int) {
        if (mode(userId) == MODE_OFF) {
            coveredTaskId = INVALID_TASK_ID
            return
        }
        bgExecutor.execute {
            coveredTaskId = ActivityManagerWrapper.getInstance().runningTask?.taskId
                ?: INVALID_TASK_ID
            coveredUserId = userId
        }
    }

    /** Main thread, before keyguardGoingAway is posted to the same executor. */
    fun onKeyguardGoingAway(userId: Int, withCredential: Boolean) {
        val mode = mode(userId)
        if (mode == MODE_OFF || (mode == MODE_CREDENTIAL && !withCredential)) {
            return
        }
        bgExecutor.execute {
            val taskId = coveredTaskId
            coveredTaskId = INVALID_TASK_ID
            val top = ActivityManagerWrapper.getInstance().runningTask ?: return@execute
            if (
                taskId == INVALID_TASK_ID ||
                    top.taskId != taskId ||
                    userId != coveredUserId ||
                    top.topActivityType == ACTIVITY_TYPE_HOME ||
                    context.getSystemService(ActivityManager::class.java)?.lockTaskModeState !=
                        LOCK_TASK_MODE_NONE
            ) {
                return@execute
            }
            try {
                context.startActivityAsUser(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    UserHandle.of(userId),
                )
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "No home activity", e)
            }
        }
    }

    private fun mode(userId: Int): Int =
        Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LOCKSCREEN_UNLOCK_TO_HOME,
            MODE_OFF,
            userId,
        )

    private companion object {
        const val TAG = "UnlockToHome"
        const val INVALID_TASK_ID = -1
        const val MODE_OFF = 0
        const val MODE_CREDENTIAL = 1
    }
}
