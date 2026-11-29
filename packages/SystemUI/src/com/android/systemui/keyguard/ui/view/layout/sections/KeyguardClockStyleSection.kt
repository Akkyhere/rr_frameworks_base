/*
 * Copyright (C) 2025 the RisingOS Revived Android Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.systemui.keyguard.ui.view.layout.sections

import android.content.Context
import android.os.UserHandle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.constraintlayout.widget.Barrier
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.clocks.ClockStyle
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.deviceentry.domain.interactor.DeviceEntryBypassInteractor
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.keyguard.shared.model.StatusBarState
import com.android.systemui.media.controls.domain.pipeline.interactor.MediaCarouselInteractor
import com.android.systemui.res.R
import com.android.systemui.rr.nowbar.NowBarSettings
import com.android.systemui.statusbar.notification.domain.interactor.ActiveNotificationsInteractor
import com.android.systemui.statusbar.notification.domain.interactor.SeenNotificationsInteractor
import com.android.systemui.statusbar.notification.stack.BUCKET_HEADS_UP
import com.android.systemui.statusbar.notification.stack.BUCKET_TOP_ONGOING
import com.android.systemui.statusbar.notification.stack.BUCKET_TOP_UNSEEN
import com.android.systemui.util.settings.SecureSettings
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

class KeyguardClockStyleSection
@Inject
constructor(
    private val context: Context,
    private val secureSettings: SecureSettings,
    private val keyguardInteractor: KeyguardInteractor,
    private val activeNotificationsInteractor: ActiveNotificationsInteractor,
    private val seenNotificationsInteractor: SeenNotificationsInteractor,
    private val deviceEntryBypassInteractor: DeviceEntryBypassInteractor,
    private val mediaCarouselInteractor: MediaCarouselInteractor,
    @Background private val backgroundDispatcher: CoroutineDispatcher,
) : KeyguardSection() {
    
    private var clockStyleView: ClockStyle? = null
    private var isCustomClockEnabled: Boolean = false

    private val TAG = "KeyguardClockStyleSection"
    
    private val lockscreenMedia: Flow<Boolean> =
        combine(
            mediaCarouselInteractor.allowMediaOnLockscreen,
            mediaCarouselInteractor.hasActiveMedia,
            NowBarSettings.lockscreenMediaChanges(context)
                .onStart { emit(Unit) }
                .map { NowBarSettings.hidesLockscreenMedia(context) }
                .flowOn(backgroundDispatcher),
        ) { allowed, active, nowBar -> allowed && active && !nowBar }

    private val crowding: Flow<Boolean> =
        combine(
            activeNotificationsInteractor.areAnyNotificationsPresent,
            activeNotificationsInteractor.topLevelRepresentativeNotifications,
            seenNotificationsInteractor.isLockScreenNotificationMinimalismEnabled(),
            deviceEntryBypassInteractor.isBypassEnabled,
            lockscreenMedia,
        ) { present, notifications, minimalism, bypass, media ->
            val rows = if (minimalism) notifications.any { it.bucket in ROW_BUCKETS } else present
            media || rows && !bypass
        }
            .combine(keyguardInteractor.statusBarState) { crowded, state ->
                crowded.takeIf { state == StatusBarState.KEYGUARD }
            }
            .filterNotNull()
            .distinctUntilChanged()

    override fun addViews(constraintLayout: ConstraintLayout) {
        isCustomClockEnabled = try {
            val clockStyle = secureSettings.getIntForUser(
                ClockStyle.CLOCK_STYLE_KEY, 0, UserHandle.USER_CURRENT
            )
            clockStyle != 0
        } catch (e: Exception) {
            false
        }
        
        if (!isCustomClockEnabled) return
        
        constraintLayout.findViewById<View?>(R.id.clock_ls)?.let { existingView ->
            (existingView.parent as? ViewGroup)?.removeView(existingView)
        }
        
        val inflater = android.view.LayoutInflater.from(context)
        clockStyleView = inflater.inflate(R.layout.keyguard_clock_style, null) as ClockStyle
        clockStyleView?.apply {
            id = R.id.clock_ls
            layoutParams = ConstraintLayout.LayoutParams(
                ConstraintLayout.LayoutParams.MATCH_PARENT,
                ConstraintLayout.LayoutParams.WRAP_CONTENT
            )
            visibility = View.VISIBLE
            followDozeTimeTick(keyguardInteractor.dozeTimeTick)
            followCrowding(crowding)
        }
        
        clockStyleView?.let { constraintLayout.addView(it) }
    }
    
    override fun bindData(constraintLayout: ConstraintLayout) {
        clockStyleView?.let { clockView ->
            clockView.onTimeChanged()
            clockView.requestLayout()
        }
    }
    
    override fun applyConstraints(constraintSet: ConstraintSet) {
        constraintSet.apply {
            if (isCustomClockEnabled) {
                // Clock positioning - TOP of hierarchy
                connect(R.id.clock_ls, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
                connect(R.id.clock_ls, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

                val topMargin = (context.resources.getDimensionPixelSize(R.dimen.status_bar_height) * 1.25f).toInt()
                connect(R.id.clock_ls, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, topMargin)

                constrainHeight(R.id.clock_ls, ConstraintSet.WRAP_CONTENT)
                constrainWidth(R.id.clock_ls, ConstraintSet.MATCH_CONSTRAINT)
                setMargin(R.id.clock_ls, ConstraintSet.START, 0)
                setMargin(R.id.clock_ls, ConstraintSet.END, 0)
                setElevation(R.id.clock_ls, 1f)
            }
        }
    }
    
    override fun removeViews(constraintLayout: ConstraintLayout) {
        clockStyleView?.let { clockView ->
            (clockView.parent as? ViewGroup)?.removeView(clockView)
        }
        clockStyleView = null
    }

    companion object {
        private val ROW_BUCKETS = setOf(BUCKET_TOP_ONGOING, BUCKET_HEADS_UP, BUCKET_TOP_UNSEEN)
    }
}
