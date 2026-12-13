/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import static com.android.internal.logging.MetricsLogger.VIEW_UNKNOWN;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.widget.Switch;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.internal.rr.BypassChargeController;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.qs.QSTile.BooleanState;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;

import javax.inject.Inject;

/** Quick settings tile: Bypass charging. */
public class BypassChargeTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "bypass_charge";

    private final ContentObserver mObserver;
    private boolean mListening;

    @Nullable
    private Icon mIcon = null;

    @Inject
    public BypassChargeTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger
    ) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mObserver = new ContentObserver(mainHandler) {
            @Override
            public void onChange(boolean selfChange) {
                refreshState();
            }
        };
    }

    @Override
    public BooleanState newTileState() {
        return new BooleanState();
    }

    @Override
    public boolean isAvailable() {
        return BypassChargeController.isSupported(mContext);
    }

    @Override
    public void handleSetListening(boolean listening) {
        super.handleSetListening(listening);
        if (mListening == listening) {
            return;
        }
        mListening = listening;
        final ContentResolver resolver = mContext.getContentResolver();
        if (listening) {
            resolver.registerContentObserver(
                    Settings.System.getUriFor(BypassChargeController.KEY_ENABLED),
                    false, mObserver, UserHandle.USER_ALL);
            resolver.registerContentObserver(
                    Settings.System.getUriFor(BypassChargeController.KEY_LEVEL),
                    false, mObserver, UserHandle.USER_ALL);
            resolver.registerContentObserver(
                    Settings.System.getUriFor(BypassChargeController.KEY_SOC_LIMIT_ENABLED),
                    false, mObserver, UserHandle.USER_ALL);
            resolver.registerContentObserver(
                    Settings.System.getUriFor(BypassChargeController.KEY_SOC_LIMIT),
                    false, mObserver, UserHandle.USER_ALL);
            resolver.registerContentObserver(
                    Settings.Global.getUriFor(BypassChargeController.KEY_STATE),
                    false, mObserver);
            resolver.registerContentObserver(
                    Settings.Global.getUriFor(BypassChargeController.KEY_EXTERNAL),
                    false, mObserver);
            refreshState();
        } else {
            resolver.unregisterContentObserver(mObserver);
        }
    }

    @Override
    protected void handleDestroy() {
        if (mListening) {
            mListening = false;
            mContext.getContentResolver().unregisterContentObserver(mObserver);
        }
        super.handleDestroy();
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        if (!isAvailable()) {
            return;
        }
        final ContentResolver resolver = mContext.getContentResolver();
        final boolean enabled = Settings.System.getIntForUser(
                resolver, BypassChargeController.KEY_ENABLED, 0, UserHandle.USER_CURRENT) != 0;
        final boolean external = Settings.Global.getInt(
                resolver, BypassChargeController.KEY_EXTERNAL, 0) != 0;
        if (enabled || external) {
            Settings.System.putIntForUser(
                    resolver, BypassChargeController.KEY_ENABLED, 0, UserHandle.USER_CURRENT);
            if (external) {
                Settings.Global.putInt(resolver, BypassChargeController.KEY_EXTERNAL, 0);
            }
        } else {
            Settings.System.putIntForUser(
                    resolver, BypassChargeController.KEY_ENABLED, 1, UserHandle.USER_CURRENT);
        }
        refreshState();
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(Intent.ACTION_POWER_USAGE_SUMMARY);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_bypass_charge_label);
    }

    @Override
    public int getMetricsCategory() {
        return VIEW_UNKNOWN;
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        if (mIcon == null) {
            mIcon = maybeLoadResourceIcon(R.drawable.ic_qs_bypass_charge);
        }
        state.icon = mIcon;
        state.label = getTileLabel();
        state.contentDescription = state.label;
        state.expandedAccessibilityClassName = Switch.class.getName();

        if (!isAvailable()) {
            state.value = false;
            state.state = Tile.STATE_UNAVAILABLE;
            state.secondaryLabel = null;
            return;
        }

        final ContentResolver resolver = mContext.getContentResolver();
        final boolean enabled = Settings.System.getIntForUser(
                resolver, BypassChargeController.KEY_ENABLED, 0, UserHandle.USER_CURRENT) != 0;
        final int level = Math.max(BypassChargeController.LEVEL_MIN,
                Math.min(BypassChargeController.LEVEL_MAX,
                        Settings.System.getIntForUser(
                                resolver, BypassChargeController.KEY_LEVEL,
                                BypassChargeController.LEVEL_DEFAULT, UserHandle.USER_CURRENT)));
        final int bypassState = BypassChargeController.getState(mContext);
        final boolean socEnabled = BypassChargeController.isSocLimitEnabled(mContext);
        final int socLimit = BypassChargeController.getSocLimit(mContext);
        final boolean active = bypassState != BypassChargeController.STATE_OFF;

        state.value = enabled || active;
        state.state = state.value ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
        if (bypassState == BypassChargeController.STATE_SOC_LIMIT) {
            state.secondaryLabel = mContext.getString(R.string.qs_bypass_charge_limit, socLimit);
        } else if (active) {
            state.secondaryLabel = mContext.getString(R.string.qs_bypass_charge_active);
        } else if (enabled) {
            state.secondaryLabel = mContext.getString(R.string.qs_bypass_charge_armed, level);
        } else if (socEnabled) {
            state.secondaryLabel = mContext.getString(R.string.qs_bypass_charge_limit, socLimit);
        } else {
            state.secondaryLabel = mContext.getString(R.string.qs_bypass_charge_off);
        }
        state.stateDescription = state.secondaryLabel;
    }
}
