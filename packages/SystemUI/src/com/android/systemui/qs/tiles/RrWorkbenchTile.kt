/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.qs.tiles

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.util.Log
import android.widget.Button
import com.android.internal.logging.MetricsLogger
import com.android.systemui.animation.Expandable
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.plugins.qs.QSTile
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.qs.QSHost
import com.android.systemui.qs.QsEventLogger
import com.android.systemui.qs.logging.QSLogger
import com.android.systemui.qs.pipeline.domain.interactor.PanelInteractor
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.res.R
import com.android.systemui.rr.workbench.screen.WorkbenchController
import com.android.systemui.rr.workbench.screen.WorkbenchSettings
import javax.inject.Inject

class RrWorkbenchTile
@Inject
constructor(
    host: QSHost,
    uiEventLogger: QsEventLogger,
    @Background backgroundLooper: Looper,
    @Main private val mainHandler: Handler,
    falsingManager: FalsingManager,
    metricsLogger: MetricsLogger,
    statusBarStateController: StatusBarStateController,
    activityStarter: ActivityStarter,
    qsLogger: QSLogger,
    private val panelInteractor: PanelInteractor,
    private val controller: WorkbenchController,
) :
    QSTileImpl<QSTile.State?>(
        host,
        uiEventLogger,
        backgroundLooper,
        mainHandler,
        falsingManager,
        metricsLogger,
        statusBarStateController,
        activityStarter,
        qsLogger,
    ) {

    override fun isAvailable(): Boolean = WorkbenchSettings(mContext).enabled

    override fun newTileState(): QSTile.State? = QSTile.State().apply {
        handlesLongClick = false
    }

    override fun handleSetListening(listening: Boolean) {
        super.handleSetListening(listening)
        if (listening) refreshState()
    }

    override fun handleClick(expandable: Expandable?) {
        mainHandler.post {
            if (controller.isOpen) {
                panelInteractor.collapsePanels()
                controller.close()
                refreshState()
                return@post
            }
            if (!controller.canOpenCurrent()) {
                refreshState()
                return@post
            }
            panelInteractor.collapsePanels()
            controller.open(WorkbenchController.DEFAULT_APPS)?.let { Log.w(LOG_TAG, it) }
        }
    }

    override fun getLongClickIntent(): Intent? = null

    override fun getTileLabel(): CharSequence =
        mContext.getString(R.string.qs_workbench_tile_label)

    override fun handleUpdateState(state: QSTile.State?, arg: Any?) {
        state?.apply {
            label = getTileLabel()
            icon = maybeLoadResourceIcon(R.drawable.ic_device_window_on)
            this.state = when {
                controller.isOpen -> Tile.STATE_ACTIVE
                controller.canOpenCurrent() -> Tile.STATE_INACTIVE
                else -> Tile.STATE_UNAVAILABLE
            }
            contentDescription = label
            expandedAccessibilityClassName = Button::class.java.name
        }
    }

    companion object {
        const val TILE_SPEC = "rrworkbench"
        private const val LOG_TAG = "RrWorkbenchTile"
    }
}
