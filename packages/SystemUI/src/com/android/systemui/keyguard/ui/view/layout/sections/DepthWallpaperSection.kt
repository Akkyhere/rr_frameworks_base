/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.keyguard.ui.view.layout.sections

import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.keyguard.domain.interactor.KeyguardBlueprintInteractor
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.keyguard.ui.view.layout.blueprints.transitions.IntraBlueprintTransition
import com.android.systemui.res.R
import com.android.systemui.shared.R as sharedR
import com.android.systemui.util.WallpaperDepthUtils
import dagger.Lazy
import javax.inject.Inject

class DepthWallpaperSection
@Inject
constructor(
    private val depthWallpaper: WallpaperDepthUtils,
    private val keyguardBlueprintInteractor: Lazy<KeyguardBlueprintInteractor>,
) : KeyguardSection() {
    private var raised = false

    override fun addViews(constraintLayout: ConstraintLayout) {
        depthWallpaper.setOnEnabledChangedListener {
            keyguardBlueprintInteractor
                .get()
                .refreshBlueprint(IntraBlueprintTransition.Type.DefaultTransition)
        }
        depthWallpaper.attach(constraintLayout)
    }

    override fun bindData(constraintLayout: ConstraintLayout) {}

    override fun applyConstraints(constraintSet: ConstraintSet) {
        val id = R.id.rr_depth_subject
        constraintSet.apply {
            connect(id, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            connect(id, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            connect(id, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            connect(id, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            constrainWidth(id, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(id, ConstraintSet.MATCH_CONSTRAINT)
            setElevation(id, depthWallpaper.subjectElevation)
            CLOCKS.forEach { clock ->
                connect(clock, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
                connect(clock, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
                connect(clock, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
                connect(clock, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
                constrainWidth(clock, ConstraintSet.MATCH_CONSTRAINT)
                constrainHeight(clock, ConstraintSet.MATCH_CONSTRAINT)
                setVisibilityMode(clock, ConstraintSet.VISIBILITY_MODE_IGNORE)
            }
            setElevation(R.id.rr_depth_clock, WallpaperDepthUtils.CLOCK_ELEVATION)
            setElevation(R.id.rr_depth_date, WallpaperDepthUtils.DATE_ELEVATION)
        }
        val raise = depthWallpaper.isEnabled
        if (raise || raised) {
            FRONT.forEach { constraintSet.setElevation(it, if (raise) FRONT_ELEVATION else 0f) }
        }
        raised = raise
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {
        depthWallpaper.detach()
    }

    companion object {
        const val FRONT_ELEVATION = 2f

        private val CLOCKS = intArrayOf(R.id.rr_depth_clock, R.id.rr_depth_date)

        private val FRONT =
            intArrayOf(
                R.id.now_bar,
                R.id.start_button,
                R.id.end_button,
                R.id.device_entry_icon_view,
                R.id.keyguard_indication_area,
                R.id.keyguard_settings_button,
                R.id.keyguard_slice_view,
                R.id.keyguard_weather,
                sharedR.id.bc_smartspace_view,
                sharedR.id.date_smartspace_view,
                sharedR.id.date_smartspace_view_large,
                sharedR.id.weather_smartspace_view,
                sharedR.id.weather_smartspace_view_large,
            )
    }
}
