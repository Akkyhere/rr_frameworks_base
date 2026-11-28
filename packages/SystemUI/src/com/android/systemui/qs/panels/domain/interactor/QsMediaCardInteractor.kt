/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.domain.interactor

import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.qs.panels.data.repository.QsStyleRepository
import com.android.systemui.qs.panels.shared.model.QsModules
import com.android.systemui.qs.panels.shared.model.QsPanelPiece
import com.android.systemui.qs.pipeline.domain.interactor.CurrentTilesInteractor
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * The media tile is the only player in QS: without it there is none. It draws the full card only
 * when it was moved out of the tile grid.
 */
@SysUISingleton
class QsMediaCardInteractor
@Inject
constructor(
    @Background private val scope: CoroutineScope,
    currentTilesInteractor: CurrentTilesInteractor,
    private val qsStyleRepository: QsStyleRepository,
) {
    private val modules =
        currentTilesInteractor.currentTiles
            .map { tiles -> tiles.mapNotNull { QsModules[it.spec.spec] } }
            .distinctUntilChanged()

    val cardShown: StateFlow<Boolean> = hasModule(QsPanelPiece.MEDIA_CARD, inGrid = false)

    val brightnessInGrid: StateFlow<Boolean> =
        hasModule(QsPanelPiece.BRIGHTNESS_SLIDER, inGrid = true)

    val volumeInGrid: StateFlow<Boolean> = hasModule(QsPanelPiece.VOLUME_SLIDER, inGrid = true)

    private fun hasModule(piece: QsPanelPiece, inGrid: Boolean): StateFlow<Boolean> =
        combine(
                modules,
                qsStyleRepository.style,
                qsStyleRepository.tweaks,
            ) { shown, style, tweaks ->
                shown.any { piece in it.hides && it.isInGrid(tweaks, style) == inGrid }
            }
            .stateIn(scope, SharingStarted.Eagerly, false)
}
