/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.workbench

enum class WorkbenchHold {
    POP_MENU,
    PIN_CONFIRM_DIALOG,
    SORT_ITEM,
    SLIDE_REMOVE,
    DRAG_DROP,
    MULTIWINDOW_DRAG,
}

class WorkbenchFocus {
    private val holds = LinkedHashMap<WorkbenchHold, Int>()

    val focused: Int
        get() = holds.values.lastOrNull() ?: WorkbenchLayout.NO_FOCUS

    fun hold(reason: WorkbenchHold, slot: Int): Boolean {
        val before = focused
        holds.remove(reason)
        holds[reason] = slot
        return focused != before
    }

    fun release(reason: WorkbenchHold): Boolean {
        val before = focused
        holds.remove(reason)
        return focused != before
    }

    companion object {
        fun shrinksMain(side: WorkbenchSide, landscape: Boolean): Boolean =
            if (landscape) side == WorkbenchSide.TOP else side == WorkbenchSide.LEFT

        fun <T> swap(apps: List<T>, slot: Int): List<T> {
            require(slot in 1 until apps.size)
            return apps.mapIndexed { i, app ->
                when (i) {
                    0 -> apps[slot]
                    slot -> apps[0]
                    else -> app
                }
            }
        }
    }
}
