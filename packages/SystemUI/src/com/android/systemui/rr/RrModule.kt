/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr

import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.edgelight.EdgeLightMomentsController
import com.android.systemui.rr.aod.AodScheduleController
import com.android.systemui.rr.chargereport.ChargeReportController
import com.android.systemui.rr.island.IslandRepository
import com.android.systemui.rr.looks.LookRouletteController
import com.android.systemui.rr.media.MediaRecents
import com.android.systemui.rr.media.MediaSessionFeeder
import com.android.systemui.rr.media.MediaTaskGate
import com.android.systemui.rr.modes.RemixModesController
import com.android.systemui.rr.nightstand.NightstandController
import com.android.systemui.rr.nowbar.NowBarRepository
import com.android.systemui.rr.pie.PieController
import com.android.systemui.rr.quicklaunch.QuickLaunchController
import com.android.systemui.rr.wallpaper.AccentWallpaperController
import com.android.systemui.rr.workbench.screen.WorkbenchController
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap

/** Resurrected Remix startables. Listed in ReferenceSysUIComponent. */
@Module
abstract class RrModule {
    @Binds
    @IntoMap
    @ClassKey(RrTextColors::class)
    abstract fun bindTextColors(impl: RrTextColors): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(EdgeLightMomentsController::class)
    abstract fun bindEdgeLightMoments(impl: EdgeLightMomentsController): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(QuickLaunchController::class)
    abstract fun bindQuickLaunch(impl: QuickLaunchController): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(NowBarRepository::class)
    abstract fun bindNowBar(impl: NowBarRepository): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(IslandRepository::class)
    abstract fun bindIsland(impl: IslandRepository): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(ChargeReportController::class)
    abstract fun bindChargeReport(impl: ChargeReportController): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(PieController::class)
    abstract fun bindPie(impl: PieController): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(WorkbenchController::class)
    abstract fun bindWorkbench(impl: WorkbenchController): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(MediaSessionFeeder::class)
    abstract fun bindMediaSessionFeeder(impl: MediaSessionFeeder): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(MediaRecents::class)
    abstract fun bindMediaRecents(impl: MediaRecents): CoreStartable

    @Binds
    @SysUISingleton
    abstract fun bindMediaTaskGate(impl: MediaRecents): MediaTaskGate

    @Binds
    @IntoMap
    @ClassKey(RemixModesController::class)
    abstract fun bindRemixModes(impl: RemixModesController): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(LookRouletteController::class)
    abstract fun bindLookRoulette(impl: LookRouletteController): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(NightstandController::class)
    abstract fun bindNightstand(impl: NightstandController): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(AodScheduleController::class)
    abstract fun bindAodSchedule(impl: AodScheduleController): CoreStartable

    @Binds
    @IntoMap
    @ClassKey(AccentWallpaperController::class)
    abstract fun bindAccentWallpaper(impl: AccentWallpaperController): CoreStartable
}
