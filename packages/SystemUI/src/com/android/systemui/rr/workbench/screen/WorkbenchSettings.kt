/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench.screen

import android.content.Context
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.rr.workbench.WorkbenchSide

class WorkbenchSettings(private val context: Context) {
    var enabled = false
        private set
    var layout = LAYOUT_LEFT
        private set
    var windows = WINDOWS_TILTED
        private set

    init {
        read()
    }

    fun read() {
        enabled = int(KEY_ENABLED, 0) == 1
        layout = int(KEY_LAYOUT, LAYOUT_LEFT).coerceIn(LAYOUT_LEFT, LAYOUT_TOP)
        windows = int(KEY_WINDOWS, WINDOWS_TILTED).coerceIn(WINDOWS_FLAT, WINDOWS_TILTED)
    }

    fun side(landscape: Boolean): WorkbenchSide =
        if (landscape != (layout == LAYOUT_TOP)) WorkbenchSide.TOP else WorkbenchSide.LEFT

    private fun int(key: String, def: Int) =
        Settings.System.getIntForUser(context.contentResolver, key, def, UserHandle.USER_CURRENT)

    companion object {
        const val KEY_ENABLED = "rr_workbench"
        const val KEY_LAYOUT = "rr_workbench_layout"
        const val KEY_WINDOWS = "rr_workbench_windows"

        const val LAYOUT_LEFT = 0
        const val LAYOUT_TOP = 1

        const val WINDOWS_FLAT = 0
        const val WINDOWS_CLIPPED = 1
        const val WINDOWS_TILTED = 2
    }
}
