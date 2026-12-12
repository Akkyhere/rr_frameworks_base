/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.server.wm;

import android.app.GameManager;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.HandlerExecutor;
import android.os.PowerManager;
import android.os.PowerManagerInternal;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;

import com.android.server.LocalServices;

class GameProfileController {
    private static final String TAG = "GameProfileController";
    private static final String KEY_PROFILE_DEFAULT = "rr_game_profile_default";
    private static final String KEY_OVERDRIVE_LIST = "rr_game_overdrive_list";
    private static final String KEY_OVERDRIVE_SUPPORTED = "rr_game_overdrive_supported";
    private static final String KEY_THROTTLED = "rr_game_profile_throttled";
    private static final String PROP_PROFILE = "sys.rr.game_profile";
    private static final String PROP_POWER_MODE_PERF = "persist.sys.power_mode_perf";

    private static final int PROFILE_NONE = -1;
    private static final int PROFILE_ECO = 0;
    private static final int PROFILE_BALANCE = 1;
    private static final int PROFILE_RISE = 2;
    private static final int PROFILE_OVERDRIVE = 3;
    private static final String[] PROFILE_NAMES = {"eco", "balance", "rise", "overdrive"};

    private final Context mContext;
    private final GameListManager mGameListManager;
    private final Handler mHandler;
    private final PowerManager.OnThermalStatusChangedListener mThermalListener =
            this::onThermalStatusChanged;

    private volatile boolean mOverdriveSupported;
    private String mGame;
    private int mApplied = PROFILE_NONE;
    private boolean mGuarding;
    private boolean mHot;
    private boolean mThrottled;

    GameProfileController(Context context, GameListManager gameListManager, Handler handler) {
        mContext = context;
        mGameListManager = gameListManager;
        mHandler = handler;
    }

    void init() {
        setProperty(PROP_PROFILE, "none");
        if (!"0".equals(SystemProperties.get(PROP_POWER_MODE_PERF))) {
            setProperty(PROP_POWER_MODE_PERF, "0");
        }
        try {
            final ContentResolver resolver = mContext.getContentResolver();
            mOverdriveSupported = mContext.getResources().getBoolean(
                    com.android.internal.R.bool.config_gameOverdriveSupported);
            Settings.Global.putInt(resolver, KEY_OVERDRIVE_SUPPORTED, mOverdriveSupported ? 1 : 0);
            if (Settings.Global.getInt(resolver, KEY_THROTTLED, 0) != 0) {
                Settings.Global.putInt(resolver, KEY_THROTTLED, 0);
                setSustainedPerformance(false);
            }
            final ContentObserver observer = new ContentObserver(mHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    refresh();
                }
            };
            resolver.registerContentObserver(Settings.System.getUriFor(KEY_PROFILE_DEFAULT),
                    false, observer, UserHandle.USER_ALL);
            resolver.registerContentObserver(Settings.System.getUriFor(KEY_OVERDRIVE_LIST),
                    false, observer, UserHandle.USER_ALL);
        } catch (Throwable t) {
            Slog.e(TAG, "Failed to initialize", t);
        }
    }

    void start(String packageName) {
        mGame = packageName;
        update();
    }

    void stop() {
        if (mGame == null) {
            return;
        }
        mGame = null;
        update();
    }

    void refresh() {
        if (mGame != null) {
            update();
        }
    }

    private void update() {
        final int profile = mGame != null ? resolve(mGame) : PROFILE_NONE;
        setGuarding(profile == PROFILE_OVERDRIVE);
        final boolean throttled = profile == PROFILE_OVERDRIVE && mHot;
        apply(profile == PROFILE_OVERDRIVE && (throttled || !mGuarding) ? PROFILE_RISE : profile);
        setThrottled(throttled);
    }

    private int resolve(String packageName) {
        int profile = PROFILE_BALANCE;
        try {
            switch (mGameListManager.getGameMode(packageName)) {
                case GameManager.GAME_MODE_BATTERY:
                    profile = PROFILE_ECO;
                    break;
                case GameManager.GAME_MODE_STANDARD:
                    break;
                case GameManager.GAME_MODE_PERFORMANCE:
                    profile = isOverdriveGame(packageName) ? PROFILE_OVERDRIVE : PROFILE_RISE;
                    break;
                default:
                    profile = getDefaultProfile();
                    break;
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to read the profile of " + packageName, e);
        }
        return profile == PROFILE_OVERDRIVE && !mOverdriveSupported ? PROFILE_RISE : profile;
    }

    private int getDefaultProfile() {
        final int profile = Settings.System.getIntForUser(mContext.getContentResolver(),
                KEY_PROFILE_DEFAULT, PROFILE_BALANCE, UserHandle.USER_CURRENT);
        return profile >= PROFILE_ECO && profile <= PROFILE_OVERDRIVE ? profile : PROFILE_BALANCE;
    }

    private boolean isOverdriveGame(String packageName) {
        final String raw = Settings.System.getStringForUser(mContext.getContentResolver(),
                KEY_OVERDRIVE_LIST, UserHandle.USER_CURRENT);
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        for (String entry : raw.split(";")) {
            if (packageName.equals(entry.trim())) {
                return true;
            }
        }
        return false;
    }

    private void setGuarding(boolean guarding) {
        if (guarding == mGuarding) {
            return;
        }
        final PowerManager powerManager = mContext.getSystemService(PowerManager.class);
        if (powerManager == null) {
            return;
        }
        try {
            if (guarding) {
                mHot = powerManager.getCurrentThermalStatus()
                        >= PowerManager.THERMAL_STATUS_MODERATE;
                powerManager.addThermalStatusListener(new HandlerExecutor(mHandler),
                        mThermalListener);
            } else {
                mHot = false;
                powerManager.removeThermalStatusListener(mThermalListener);
            }
            mGuarding = guarding;
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to " + (guarding ? "add" : "remove") + " the thermal listener", e);
        }
    }

    private void onThermalStatusChanged(int status) {
        final boolean hot = status >= PowerManager.THERMAL_STATUS_MODERATE;
        if (!mGuarding || hot == mHot) {
            return;
        }
        mHot = hot;
        update();
    }

    private void setThrottled(boolean throttled) {
        if (throttled == mThrottled) {
            return;
        }
        mThrottled = throttled;
        setSustainedPerformance(throttled);
        try {
            Settings.Global.putInt(mContext.getContentResolver(), KEY_THROTTLED,
                    throttled ? 1 : 0);
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to publish the thermal step", e);
        }
    }

    private void setSustainedPerformance(boolean enabled) {
        final PowerManagerInternal power = LocalServices.getService(PowerManagerInternal.class);
        if (power != null) {
            power.setPowerMode(PowerManagerInternal.MODE_SUSTAINED_PERFORMANCE, enabled);
        }
    }

    private void apply(int profile) {
        if (profile == mApplied) {
            return;
        }
        final boolean wasPerformance = mApplied >= PROFILE_RISE;
        final boolean performance = profile >= PROFILE_RISE;
        mApplied = profile;
        setProperty(PROP_PROFILE, profile == PROFILE_NONE ? "none" : PROFILE_NAMES[profile]);
        if (performance != wasPerformance) {
            setProperty(PROP_POWER_MODE_PERF, performance ? "1" : "0");
        }
    }

    private void setProperty(String name, String value) {
        try {
            SystemProperties.set(name, value);
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to set " + name, e);
        }
    }
}
