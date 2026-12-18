/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import static com.android.internal.logging.MetricsLogger.VIEW_UNKNOWN;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.ContentObserver;
import android.hardware.display.ColorDisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.widget.Switch;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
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

/** Quick settings tile: Circadian eye comfort. Each tap is one step warmer, then off. */
public class CircadianTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "circadian";

    private static final String SETTINGS_ACTION = "com.resurrection.settings.EYE_COMFORT";

    private static final String KEY_ENABLED = "rr_circadian_eye_comfort";
    private static final String KEY_KELVIN = "rr_circadian_kelvin_min";
    /** The slider's value, kept as a stop of its own and put back when the tile goes off. */
    private static final String KEY_OWN_KELVIN = "rr_circadian_kelvin_own";

    private static final int LIGHT = 4000;
    private static final int WARM = 3000;
    private static final int EXTRA_WARM = 2700;
    private static final int MAX_KELVIN = 4500;

    private final ContentObserver mObserver;
    private boolean mListening;

    @Inject
    public CircadianTile(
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
        return ColorDisplayManager.isNightDisplayAvailable(mContext);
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
            resolver.registerContentObserver(Settings.System.getUriFor(KEY_ENABLED),
                    false, mObserver, UserHandle.USER_ALL);
            resolver.registerContentObserver(Settings.System.getUriFor(KEY_KELVIN),
                    false, mObserver, UserHandle.USER_ALL);
            resolver.registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.NIGHT_DISPLAY_ACTIVATED),
                    false, mObserver, UserHandle.USER_ALL);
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
        final boolean enabled = isEnabled();
        final int kelvin = getKelvin();
        int own = get(KEY_OWN_KELVIN, 0);
        if (!enabled || own == 0 || !isLevel(kelvin)) {
            own = kelvin;
            put(KEY_OWN_KELVIN, own);
        }
        final int next = nextKelvin(enabled ? kelvin : Integer.MAX_VALUE, own);
        if (next != 0) {
            put(KEY_KELVIN, next);
            put(KEY_ENABLED, 1);
        } else {
            put(KEY_ENABLED, 0);
            put(KEY_KELVIN, own);
        }
        refreshState();
    }

    /** The next warmer stop, or 0 past the warmest. */
    private static int nextKelvin(int kelvin, int own) {
        int next = 0;
        for (int stop : new int[] {LIGHT, WARM, EXTRA_WARM, own}) {
            if (stop < kelvin) {
                next = Math.max(next, stop);
            }
        }
        return next;
    }

    private static boolean isLevel(int kelvin) {
        return kelvin == LIGHT || kelvin == WARM || kelvin == EXTRA_WARM;
    }

    private boolean isEnabled() {
        return get(KEY_ENABLED, 0) != 0;
    }

    private int getKelvin() {
        return Math.max(EXTRA_WARM, Math.min(MAX_KELVIN, get(KEY_KELVIN, WARM)));
    }

    private int get(String key, int def) {
        return Settings.System.getIntForUser(
                mContext.getContentResolver(), key, def, UserHandle.USER_CURRENT);
    }

    private void put(String key, int value) {
        Settings.System.putIntForUser(
                mContext.getContentResolver(), key, value, UserHandle.USER_CURRENT);
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(SETTINGS_ACTION);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_circadian_label);
    }

    @Override
    public int getMetricsCategory() {
        return VIEW_UNKNOWN;
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        final int kelvin = getKelvin();
        state.label = getTileLabel();
        state.contentDescription = state.label;
        state.expandedAccessibilityClassName = Switch.class.getName();
        state.value = isAvailable() && isEnabled();
        state.icon = maybeLoadResourceIcon(state.value ? iconFor(kelvin)
                : R.drawable.ic_qs_circadian);

        if (!isAvailable()) {
            state.state = Tile.STATE_UNAVAILABLE;
            state.secondaryLabel = null;
            state.stateDescription = null;
            return;
        }

        state.state = state.value ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
        if (!state.value) {
            state.secondaryLabel = mContext.getString(R.string.qs_circadian_off);
        } else if (isNightLightOn()) {
            state.secondaryLabel =
                    mContext.getString(R.string.qs_circadian_paused, nameFor(kelvin));
        } else {
            state.secondaryLabel = nameFor(kelvin);
        }
        state.stateDescription = state.secondaryLabel;
    }

    private boolean isNightLightOn() {
        return Settings.Secure.getIntForUser(mContext.getContentResolver(),
                Settings.Secure.NIGHT_DISPLAY_ACTIVATED, 0, UserHandle.USER_CURRENT) != 0;
    }

    private String nameFor(int kelvin) {
        switch (kelvin) {
            case LIGHT:
                return mContext.getString(R.string.qs_circadian_light);
            case WARM:
                return mContext.getString(R.string.qs_circadian_warm);
            case EXTRA_WARM:
                return mContext.getString(R.string.qs_circadian_extra_warm);
            default:
                return mContext.getString(R.string.qs_circadian_kelvin, kelvin);
        }
    }

    private static int iconFor(int kelvin) {
        if (kelvin > (LIGHT + WARM) / 2) {
            return R.drawable.ic_qs_circadian_light;
        }
        return kelvin > EXTRA_WARM ? R.drawable.ic_qs_circadian : R.drawable.ic_qs_circadian_deep;
    }
}
