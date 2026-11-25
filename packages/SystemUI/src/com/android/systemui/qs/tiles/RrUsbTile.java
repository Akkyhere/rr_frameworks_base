/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import static com.android.internal.logging.MetricsLogger.VIEW_UNKNOWN;

import android.app.admin.DevicePolicyManager;
import android.content.Intent;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.qs.QSTile.State;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.pipeline.domain.interactor.PanelInteractor;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.policy.KeyguardStateController;

import lineageos.providers.LineageSettings;

import javax.inject.Inject;

/** Cycles Lineage's Restrict USB: always allowed, allowed when unlocked, blocked. */
public class RrUsbTile extends QSTileImpl<State> {

    public static final String TILE_SPEC = "rrusb";

    // LineageSettings.Global.TRUST_RESTRICT_USB values
    private static final int ALWAYS = 0;
    private static final int UNLOCKED = 1;
    private static final int BLOCKED = 2;

    private static final String TRUST_SETTINGS = "org.lineageos.lineageparts.TRUST_INTERFACE";

    private final KeyguardStateController mKeyguard;
    private final PanelInteractor mPanelInteractor;
    private final ContentObserver mObserver;
    private boolean mListening;

    @Inject
    public RrUsbTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger,
            KeyguardStateController keyguardStateController,
            PanelInteractor panelInteractor
    ) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mKeyguard = keyguardStateController;
        mPanelInteractor = panelInteractor;
        mObserver = new ContentObserver(mainHandler) {
            @Override
            public void onChange(boolean selfChange) {
                refreshState();
            }
        };
    }

    @Override
    public State newTileState() {
        return new State();
    }

    @Override
    public boolean isAvailable() {
        final DevicePolicyManager dpm = mContext.getSystemService(DevicePolicyManager.class);
        return dpm != null && dpm.canUsbDataSignalingBeDisabled();
    }

    @Override
    public void handleSetListening(boolean listening) {
        super.handleSetListening(listening);
        if (mListening == listening) return;
        mListening = listening;
        if (listening) {
            mContext.getContentResolver().registerContentObserver(
                    LineageSettings.Global.getUriFor(LineageSettings.Global.TRUST_RESTRICT_USB),
                    false, mObserver);
            refreshState();
        } else {
            mContext.getContentResolver().unregisterContentObserver(mObserver);
        }
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        // From the lock screen anyone could open it back up, so changing it needs an unlock.
        if (mKeyguard.isMethodSecure() && mKeyguard.isShowing()) {
            mActivityStarter.postQSRunnableDismissingKeyguard(() -> {
                mPanelInteractor.openPanels();
                cycle();
            });
            return;
        }
        cycle();
    }

    private void cycle() {
        LineageSettings.Global.putInt(mContext.getContentResolver(),
                LineageSettings.Global.TRUST_RESTRICT_USB, (getMode() + 1) % 3);
        refreshState();
    }

    private int getMode() {
        return LineageSettings.Global.getInt(mContext.getContentResolver(),
                LineageSettings.Global.TRUST_RESTRICT_USB, ALWAYS);
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(TRUST_SETTINGS);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_usb_tile_label);
    }

    @Override
    public int getMetricsCategory() {
        return VIEW_UNKNOWN;
    }

    @Override
    protected void handleUpdateState(State state, Object arg) {
        final int mode = getMode();
        final int icon;
        final int text;
        if (mode == BLOCKED) {
            icon = R.drawable.ic_qs_usb_blocked;
            text = R.string.qs_usb_tile_blocked;
        } else if (mode == UNLOCKED) {
            icon = R.drawable.ic_qs_usb_unlocked;
            text = R.string.qs_usb_tile_unlocked;
        } else {
            icon = R.drawable.ic_qs_usb_always;
            text = R.string.qs_usb_tile_always;
        }
        state.icon = maybeLoadResourceIcon(icon);
        state.label = getTileLabel();
        state.secondaryLabel = mContext.getString(text);
        state.contentDescription = state.label;
        state.stateDescription = state.secondaryLabel;
        state.state = mode == BLOCKED ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE;
    }
}
