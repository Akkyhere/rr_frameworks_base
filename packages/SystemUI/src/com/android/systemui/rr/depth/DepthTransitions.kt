/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import com.android.systemui.keyguard.domain.interactor.FromLockscreenTransitionInteractor

object DepthTransitions {

    @JvmStatic
    fun unlockMs(): Float =
        FromLockscreenTransitionInteractor.TO_GONE_DURATION.inWholeMilliseconds.toFloat()
}
