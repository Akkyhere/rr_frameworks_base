/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth

import com.android.systemui.keyguard.domain.interactor.FromLockscreenTransitionInteractor
import com.android.systemui.keyguard.domain.interactor.KeyguardTransitionInteractor
import com.android.systemui.keyguard.shared.model.KeyguardState
import com.android.systemui.keyguard.shared.model.TransitionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

object DepthTransitions {

    @JvmStatic
    fun unlockMs(): Float =
        FromLockscreenTransitionInteractor.TO_GONE_DURATION.inWholeMilliseconds.toFloat()

    @JvmStatic
    fun keyguardGone(interactor: KeyguardTransitionInteractor): Flow<Boolean> =
        interactor.transitionState
            .map { it.to == KeyguardState.GONE && it.transitionState == TransitionState.FINISHED }
            .distinctUntilChanged()
}
