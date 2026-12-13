/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.server.rr;

import static com.android.internal.rr.BypassChargeController.KEY_ENABLED;
import static com.android.internal.rr.BypassChargeController.KEY_EXTERNAL;
import static com.android.internal.rr.BypassChargeController.KEY_GAME;
import static com.android.internal.rr.BypassChargeController.KEY_HOT;
import static com.android.internal.rr.BypassChargeController.KEY_LEVEL;
import static com.android.internal.rr.BypassChargeController.KEY_SCREEN_OFF;
import static com.android.internal.rr.BypassChargeController.KEY_SOC_LIMIT;
import static com.android.internal.rr.BypassChargeController.KEY_SOC_LIMIT_ENABLED;
import static com.android.internal.rr.BypassChargeController.KEY_STATE;
import static com.android.internal.rr.BypassChargeController.KEY_SUPPORTED;
import static com.android.internal.rr.BypassChargeController.LEVEL_DEFAULT;
import static com.android.internal.rr.BypassChargeController.LEVEL_MAX;
import static com.android.internal.rr.BypassChargeController.LEVEL_MIN;
import static com.android.internal.rr.BypassChargeController.SOC_LIMIT_DEFAULT;
import static com.android.internal.rr.BypassChargeController.SOC_LIMIT_MAX;
import static com.android.internal.rr.BypassChargeController.SOC_LIMIT_MIN;
import static com.android.internal.rr.BypassChargeController.STATE_EXTERNAL;
import static com.android.internal.rr.BypassChargeController.STATE_GAME;
import static com.android.internal.rr.BypassChargeController.STATE_HOT;
import static com.android.internal.rr.BypassChargeController.STATE_LEVEL;
import static com.android.internal.rr.BypassChargeController.STATE_OFF;
import static com.android.internal.rr.BypassChargeController.STATE_SOC_LIMIT;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.os.BatteryManager;
import android.os.FileUtils;
import android.os.Handler;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Slog;

import com.android.internal.R;
import com.android.server.ServiceThread;
import com.android.server.SystemService;

import lineageos.health.HealthInterface;
import lineageos.providers.LineageSettings;

import java.io.File;
import java.io.IOException;

public final class BypassChargeService extends SystemService {
    private static final String TAG = "BypassChargeService";

    private static final String KEY_SAVED_CC = "rr_bypass_charge_saved_cc";
    private static final String KEY_NODE_ENGAGED = "rr_bypass_charge_node_engaged";
    private static final String KEY_GAMING_MODE_ACTIVE = "ax_gaming_mode_active";
    private static final String ACTION_SCREEN_OFF_RELEASE =
            "com.android.server.rr.action.BYPASS_CHARGE_SCREEN_OFF_RELEASE";

    private static final int RESERVE_LEVEL = 20;
    private static final int HOT_ON_TENTHS = 420;
    private static final int HOT_OFF_TENTHS = 400;
    private static final long SCREEN_OFF_RELEASE_MS = 5 * 60 * 1000L;
    private static final int CC_LEVEL_MIN = 70;
    private static final int CC_LIMIT_MAX = 99;
    private static final int ENGAGE_RETRIES = 3;
    private static final long RECHECK_DELAY_MS = 3000L;
    private static final long RELEASE_RETRY_MAX_MS = 60_000L;

    private static final String[][] NODES = {
        {"/sys/class/oplus_chg/battery/mmi_charging_enable", "0", "1"},
        {"/sys/class/power_supply/battery/mmi_charging_enable", "0", "1"},
        {"/sys/class/qcom-battery/battery_charging_enabled", "0", "1"},
        {"/sys/class/power_supply/battery/battery_charging_enabled", "0", "1"},
        {"/sys/class/power_supply/battery/charging_enabled", "0", "1"},
        {"/sys/class/power_supply/battery/op_disable_charge", "1", "0"},
        {"/sys/kernel/debug/google_charger/chg_suspend", "1", "0"},
        {"/sys/class/power_supply/battery/chg_suspend", "1", "0"},
        {"/sys/class/power_supply/battery/input_suspend", "1", "0"},
    };

    private final Context mContext;

    private ContentResolver mResolver;
    private Handler mHandler;
    private AlarmManager mAlarmManager;
    private PendingIntent mReleaseIntent;

    private File mNode;
    private String mNodeOn;
    private String mNodeOff;
    private HealthInterface mHealth;
    private boolean mHalUsable;

    private boolean mPlugged;
    private int mLevel = -1;
    private boolean mHot;
    private long mScreenOffSince = -1;
    private long mReleaseAt = -1;
    private boolean mNodeEngaged;
    private int mEngageFailures;
    private int mReleaseRetries;
    private boolean mListening;
    private boolean mWriteFailed;
    private int[] mSavedCc;
    private int mAppliedLimit = -1;
    private int mState = STATE_OFF;

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            onBroadcast(intent);
        }
    };

    private final BroadcastReceiver mBatteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            onBroadcast(intent);
        }
    };

    private final Runnable mRecheck = this::update;

    public BypassChargeService(Context context) {
        super(context);
        mContext = context;
    }

    @Override
    public void onStart() {
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase != PHASE_BOOT_COMPLETED) {
            return;
        }
        try {
            mResolver = mContext.getContentResolver();
            if (Settings.Global.getInt(mResolver, KEY_EXTERNAL, 0) != 0) {
                Settings.Global.putInt(mResolver, KEY_EXTERNAL, 0);
            }
            Settings.Global.putInt(mResolver, KEY_STATE, STATE_OFF);
            try {
                resolveNode();
            } catch (Throwable t) {
                Slog.e(TAG, "Failed to resolve the node", t);
            }
            if (mNode != null) {
                Settings.Global.putInt(mResolver, KEY_SUPPORTED, 1);
            }
            final ServiceThread thread =
                    new ServiceThread(TAG, Process.THREAD_PRIORITY_BACKGROUND, true);
            thread.start();
            mHandler = new Handler(thread.getLooper());
            mHandler.post(this::init);
        } catch (Throwable t) {
            Slog.e(TAG, "Failed to start", t);
        }
    }

    private void init() {
        resolveHealth();
        final boolean supported = mNode != null || mHalUsable;
        if (mNode == null) {
            try {
                Settings.Global.putInt(mResolver, KEY_SUPPORTED, supported ? 1 : 0);
            } catch (Throwable t) {
                Slog.e(TAG, "Failed to publish support", t);
            }
        }
        if (!supported) {
            mHandler.getLooper().quitSafely();
            return;
        }
        Slog.i(TAG, "node=" + mNode + " chargingControl=" + mHalUsable);
        try {
            recover();
        } catch (Throwable t) {
            Slog.e(TAG, "Failed to recover", t);
        }
        try {
            register();
        } catch (Throwable t) {
            Slog.e(TAG, "Failed to register", t);
        }
        update();
    }

    private void resolveNode() {
        final Resources res = mContext.getResources();
        final String path = res.getString(R.string.config_bypassChargingPath);
        if (!TextUtils.isEmpty(path)) {
            useNode(path, res.getString(R.string.config_bypassChargingOnValue),
                    res.getString(R.string.config_bypassChargingOffValue));
            return;
        }
        for (String[] node : NODES) {
            if (useNode(node[0], node[1], node[2])) {
                return;
            }
        }
    }

    private boolean useNode(String path, String on, String off) {
        final File node = new File(path);
        if (TextUtils.isEmpty(on) || TextUtils.isEmpty(off) || on.equals(off)
                || !node.exists() || !node.canWrite()) {
            return false;
        }
        mNode = node;
        mNodeOn = on;
        mNodeOff = off;
        return true;
    }

    private void resolveHealth() {
        try {
            if (!HealthInterface.isChargingControlSupported(mContext)) {
                return;
            }
            mHealth = HealthInterface.getInstance(mContext);
            mHalUsable = mHealth.allowFineGrainedSettings();
        } catch (Throwable t) {
            Slog.w(TAG, "Charging control is not usable", t);
        }
    }

    private void recover() {
        if (Settings.Global.getInt(mResolver, KEY_NODE_ENGAGED, 0) != 0) {
            if (mNode != null) {
                writeNode(mNodeOff);
            }
            Settings.Global.putInt(mResolver, KEY_NODE_ENGAGED, 0);
        }
        mSavedCc = readSavedChargingControl();
        restoreChargingControl();
    }

    private void register() {
        mAlarmManager = mContext.getSystemService(AlarmManager.class);
        mReleaseIntent = PendingIntent.getBroadcast(mContext, 0,
                new Intent(ACTION_SCREEN_OFF_RELEASE)
                        .setPackage(mContext.getPackageName())
                        .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY
                                | Intent.FLAG_RECEIVER_FOREGROUND),
                PendingIntent.FLAG_IMMUTABLE);
        final IntentFilter control = new IntentFilter(ACTION_SCREEN_OFF_RELEASE);
        control.addAction(Intent.ACTION_USER_SWITCHED);
        mContext.registerReceiver(mReceiver, control, null, mHandler,
                Context.RECEIVER_NOT_EXPORTED);

        final ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                update();
            }
        };
        for (String key : new String[] {KEY_ENABLED, KEY_LEVEL, KEY_GAME, KEY_HOT,
                KEY_SCREEN_OFF, KEY_SOC_LIMIT_ENABLED, KEY_SOC_LIMIT}) {
            mResolver.registerContentObserver(Settings.System.getUriFor(key), false, observer,
                    UserHandle.USER_ALL);
        }
        mResolver.registerContentObserver(Settings.Global.getUriFor(KEY_EXTERNAL), false,
                observer);
        mResolver.registerContentObserver(Settings.Secure.getUriFor(KEY_GAMING_MODE_ACTIVE),
                false, observer, UserHandle.USER_ALL);

        if (mHealth != null) {
            final ContentObserver ccObserver = new ContentObserver(mHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    try {
                        adoptChargingControlChange();
                    } catch (Throwable t) {
                        Slog.w(TAG, "Failed to read charging control", t);
                    }
                    update();
                    mHandler.removeCallbacks(mRecheck);
                    if (mNodeEngaged) {
                        mHandler.postDelayed(mRecheck, RECHECK_DELAY_MS);
                    }
                }
            };
            for (String key : new String[] {LineageSettings.System.CHARGING_CONTROL_ENABLED,
                    LineageSettings.System.CHARGING_CONTROL_MODE,
                    LineageSettings.System.CHARGING_CONTROL_LIMIT}) {
                mResolver.registerContentObserver(LineageSettings.System.getUriFor(key), false,
                        ccObserver, UserHandle.USER_ALL);
            }
        }
    }

    private void onBroadcast(Intent intent) {
        final String action = intent.getAction();
        if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
            if (!readBattery(intent) && !mNodeEngaged && mEngageFailures == 0) {
                return;
            }
        } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            mScreenOffSince = SystemClock.elapsedRealtime();
        } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
            mScreenOffSince = -1;
        } else if (ACTION_SCREEN_OFF_RELEASE.equals(action)) {
            mReleaseAt = -1;
        }
        update();
    }

    private boolean isUsed() {
        return mState != STATE_OFF || mNodeEngaged || mSavedCc != null
                || systemInt(KEY_ENABLED, 0) != 0 || systemInt(KEY_GAME, 0) != 0
                || systemInt(KEY_HOT, 0) != 0 || systemInt(KEY_SOC_LIMIT_ENABLED, 0) != 0
                || isExternalRequested();
    }

    private void setListening(boolean listening) {
        if (mListening == listening) {
            return;
        }
        mListening = listening;
        if (!listening) {
            mContext.unregisterReceiver(mBatteryReceiver);
            mPlugged = false;
            mLevel = -1;
            mHot = false;
            mScreenOffSince = -1;
            return;
        }
        final PowerManager powerManager = mContext.getSystemService(PowerManager.class);
        mScreenOffSince = powerManager != null && !powerManager.isInteractive()
                ? SystemClock.elapsedRealtime() : -1;
        final IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        final Intent battery = mContext.registerReceiver(mBatteryReceiver, filter, null, mHandler);
        if (battery != null) {
            readBattery(battery);
        }
    }

    private boolean readBattery(Intent intent) {
        final int rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        final int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        final int level = rawLevel < 0 || scale <= 0 ? -1 : rawLevel * 100 / scale;
        final boolean plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        final int temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
        boolean hot = mHot;
        if (temperature >= HOT_ON_TENTHS) {
            hot = true;
        } else if (temperature <= HOT_OFF_TENTHS) {
            hot = false;
        }
        if (level == mLevel && plugged == mPlugged && hot == mHot) {
            return false;
        }
        mLevel = level;
        mPlugged = plugged;
        mHot = hot;
        return true;
    }

    private void update() {
        try {
            evaluate();
        } catch (Throwable t) {
            Slog.e(TAG, "Failed to update", t);
        }
    }

    private void evaluate() {
        setListening(isUsed());
        int state = decide();
        if (state != STATE_OFF && state != STATE_EXTERNAL && state != STATE_SOC_LIMIT
                && mScreenOffSince >= 0 && systemInt(KEY_SCREEN_OFF, 1) != 0) {
            final long releaseAt = mScreenOffSince + SCREEN_OFF_RELEASE_MS;
            if (SystemClock.elapsedRealtime() >= releaseAt) {
                cancelRelease();
                if (isExternalRequested()) {
                    state = STATE_EXTERNAL;
                } else if (isSocLimitReached()) {
                    state = STATE_SOC_LIMIT;
                } else {
                    state = STATE_OFF;
                }
            } else {
                scheduleRelease(releaseAt);
            }
        } else {
            cancelRelease();
        }
        state = apply(state);
        if (state == STATE_OFF && mNodeEngaged) {
            retryRelease();
        } else {
            mReleaseRetries = 0;
        }
        if (state != mState) {
            Slog.i(TAG, "state " + mState + " -> " + state + " at " + mLevel + "%");
            mState = state;
            Settings.Global.putInt(mResolver, KEY_STATE, state);
        }
        setListening(isUsed());
    }

    private int decide() {
        if (!mPlugged || mLevel < RESERVE_LEVEL) {
            return STATE_OFF;
        }
        if (mHot && systemInt(KEY_HOT, 0) != 0) {
            return STATE_HOT;
        }
        if (systemInt(KEY_GAME, 0) != 0 && Settings.Secure.getIntForUser(mResolver,
                KEY_GAMING_MODE_ACTIVE, 0, UserHandle.USER_CURRENT) != 0) {
            return STATE_GAME;
        }
        if (isExternalRequested()) {
            return STATE_EXTERNAL;
        }
        if (systemInt(KEY_ENABLED, 0) != 0 && mLevel >= Math.max(LEVEL_MIN,
                Math.min(LEVEL_MAX, systemInt(KEY_LEVEL, LEVEL_DEFAULT)))) {
            return STATE_LEVEL;
        }
        if (isSocLimitReached()) {
            return STATE_SOC_LIMIT;
        }
        return STATE_OFF;
    }

    private boolean isSocLimitReached() {
        if (systemInt(KEY_SOC_LIMIT_ENABLED, 0) == 0) {
            return false;
        }
        final int limit = getSocLimit();
        return mLevel >= limit;
    }

    private int getSocLimit() {
        return Math.max(SOC_LIMIT_MIN,
                Math.min(SOC_LIMIT_MAX, systemInt(KEY_SOC_LIMIT, SOC_LIMIT_DEFAULT)));
    }

    private boolean isExternalRequested() {
        return Settings.Global.getInt(mResolver, KEY_EXTERNAL, 0) != 0;
    }

    private int systemInt(String key, int def) {
        return Settings.System.getIntForUser(mResolver, key, def, UserHandle.USER_CURRENT);
    }

    private int apply(int state) {
        if (state != STATE_OFF && mNode != null && !isChargingControlOn()) {
            restoreChargingControl();
            if (engageNode()) {
                mEngageFailures = 0;
                return state;
            }
            mEngageFailures = mEngageFailures < ENGAGE_RETRIES ? mEngageFailures + 1 : 0;
        } else {
            mEngageFailures = 0;
            if (state != STATE_OFF) {
                releaseNode();
                if (engageChargingControl(state)) {
                    return state;
                }
            }
        }
        releaseNode();
        restoreChargingControl();
        return STATE_OFF;
    }

    private void retryRelease() {
        final long delay = Math.min(RELEASE_RETRY_MAX_MS,
                RECHECK_DELAY_MS << Math.min(mReleaseRetries, 5));
        mReleaseRetries++;
        mHandler.removeCallbacks(mRecheck);
        mHandler.postDelayed(mRecheck, delay);
    }

    private void scheduleRelease(long at) {
        if (mReleaseAt == at || mAlarmManager == null) {
            return;
        }
        mAlarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at,
                mReleaseIntent);
        mReleaseAt = at;
    }

    private void cancelRelease() {
        if (mReleaseAt < 0) {
            return;
        }
        mAlarmManager.cancel(mReleaseIntent);
        mReleaseAt = -1;
    }

    private boolean engageNode() {
        if (!mNodeEngaged) {
            Settings.Global.putInt(mResolver, KEY_NODE_ENGAGED, 1);
            mNodeEngaged = true;
        }
        return writeNode(mNodeOn);
    }

    private void releaseNode() {
        if (!mNodeEngaged || !writeNode(mNodeOff)) {
            return;
        }
        mNodeEngaged = false;
        Settings.Global.putInt(mResolver, KEY_NODE_ENGAGED, 0);
    }

    private boolean writeNode(String value) {
        try {
            if (value.equals(FileUtils.readTextFile(mNode, 32, null).trim())) {
                return true;
            }
        } catch (IOException ignored) {
        }
        try {
            FileUtils.stringToFile(mNode, value);
            mWriteFailed = false;
            return true;
        } catch (IOException e) {
            if (!mWriteFailed) {
                Slog.w(TAG, "Failed to write " + mNode, e);
            }
            mWriteFailed = true;
            return false;
        }
    }

    private boolean isChargingControlOn() {
        if (mHealth == null) {
            return false;
        }
        if (mSavedCc != null) {
            return mSavedCc[0] != 0;
        }
        try {
            return mHealth.getEnabled();
        } catch (RuntimeException e) {
            return true;
        }
    }

    private boolean engageChargingControl(int state) {
        if (!mHalUsable || mLevel < CC_LEVEL_MIN) {
            return false;
        }
        final int target = state == STATE_SOC_LIMIT ? Math.min(mLevel, getSocLimit()) : mLevel;
        final int limit = Math.max(CC_LEVEL_MIN, Math.min(target, CC_LIMIT_MAX));
        try {
            if (mSavedCc == null) {
                mSavedCc = new int[] {
                        mHealth.getEnabled() ? 1 : 0, mHealth.getMode(), mHealth.getLimit()};
                Settings.Global.putString(mResolver, KEY_SAVED_CC,
                        mSavedCc[0] + "," + mSavedCc[1] + "," + mSavedCc[2]);
            }
            mAppliedLimit = limit;
            if (mHealth.getLimit() != limit) {
                mHealth.setLimit(limit);
            }
            if (mHealth.getMode() != HealthInterface.MODE_LIMIT) {
                mHealth.setMode(HealthInterface.MODE_LIMIT);
            }
            if (!mHealth.getEnabled()) {
                mHealth.setEnabled(true);
            }
            return mHealth.getEnabled() && mHealth.getMode() == HealthInterface.MODE_LIMIT
                    && mHealth.getLimit() == limit;
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to engage charging control", e);
            return false;
        }
    }

    private void adoptChargingControlChange() {
        final int[] saved = mSavedCc;
        if (saved == null || mAppliedLimit < 0) {
            return;
        }
        final boolean enabled = mHealth.getEnabled();
        final int mode = mHealth.getMode();
        final int limit = mHealth.getLimit();
        boolean changed = false;
        if (!enabled && saved[0] != 0) {
            saved[0] = 0;
            changed = true;
        }
        if (mode != HealthInterface.MODE_LIMIT && mode != saved[1]) {
            saved[1] = mode;
            changed = true;
        }
        if (limit != mAppliedLimit && limit != saved[2]) {
            saved[2] = limit;
            changed = true;
        }
        if (changed) {
            Settings.Global.putString(mResolver, KEY_SAVED_CC,
                    saved[0] + "," + saved[1] + "," + saved[2]);
        }
    }

    private void restoreChargingControl() {
        final int[] saved = mSavedCc;
        if (saved == null) {
            return;
        }
        if (mHealth != null) {
            final boolean enabled = saved[0] != 0;
            attempt(() -> {
                if (mHealth.getEnabled() != enabled) {
                    mHealth.setEnabled(enabled);
                }
            });
            attempt(() -> {
                if (mHealth.getMode() != saved[1]) {
                    mHealth.setMode(saved[1]);
                }
            });
            attempt(() -> {
                if (mHealth.getLimit() != saved[2]) {
                    mHealth.setLimit(saved[2]);
                }
            });
        }
        mSavedCc = null;
        mAppliedLimit = -1;
        Settings.Global.putString(mResolver, KEY_SAVED_CC, null);
    }

    private static void attempt(Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to restore charging control", e);
        }
    }

    private int[] readSavedChargingControl() {
        final String raw = Settings.Global.getString(mResolver, KEY_SAVED_CC);
        if (TextUtils.isEmpty(raw)) {
            return null;
        }
        final String[] parts = raw.split(",");
        if (parts.length != 3) {
            return null;
        }
        try {
            return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2])};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
