/*
 * Copyright (C) 2025-2026 AxionOS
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
package com.android.server.wm;

import android.app.ActivityManager;
import android.app.IActivityManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.os.RemoteException;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;

import com.android.server.LocalServices;
import com.android.server.pm.UserManagerInternal;

class GameStateDispatcher {
    private static final String TAG = "GameStateDispatcher";
    private static final String GAME_SPACE_PACKAGE = "io.chaldeaprjkt.gamespace";
    private static final String GAME_SPACE_SESSION_SERVICE =
            "io.chaldeaprjkt.gamespace.gamebar.SessionService";
    private static final ComponentName GAME_SPACE_SESSION_COMPONENT =
            new ComponentName(GAME_SPACE_PACKAGE, GAME_SPACE_SESSION_SERVICE);
    private static final String ACTION_GAME_START = "game_start";
    private static final String EXTRA_PACKAGE_NAME = "package_name";
    private static final String KEY_GAMING_MODE_ACTIVE = "ax_gaming_mode_active";
    private static final String KEY_POWER_MODE_PERF_BY_USER = "power_mode_perf_by_user";
    private static final String KEY_POWER_MODE_PERF = "persist.sys.power_mode_perf";

    private final Context mContext;
    private final IActivityManager mActivityManager;

    GameStateDispatcher(Context context) {
        mContext = context;
        mActivityManager = ActivityManager.getService();
    }

    void dispatchGameState(boolean active, String packageName) {
        Settings.Secure.putIntForUser(mContext.getContentResolver(), KEY_GAMING_MODE_ACTIVE,
                active ? 1 : 0, UserHandle.USER_CURRENT);
        updateGameSession(active, packageName);
    }

    void clearGameState() {
        final UserManagerInternal userManager =
                LocalServices.getService(UserManagerInternal.class);
        if (userManager == null) {
            return;
        }
        final ContentResolver resolver = mContext.getContentResolver();
        try {
            for (int userId : userManager.getUserIds()) {
                if (Settings.Secure.getIntForUser(resolver, KEY_GAMING_MODE_ACTIVE, 0,
                        userId) != 0) {
                    Settings.Secure.putIntForUser(resolver, KEY_GAMING_MODE_ACTIVE, 0, userId);
                }
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to clear the game state", e);
        }
    }

    void boostGame(boolean enable) {
        final int perfByUser = Settings.System.getIntForUser(mContext.getContentResolver(),
                KEY_POWER_MODE_PERF_BY_USER, 0, UserHandle.USER_CURRENT);
        if (perfByUser == 1) {
            return;
        }

        Settings.System.putIntForUser(mContext.getContentResolver(), KEY_POWER_MODE_PERF,
                enable ? 1 : 0, UserHandle.USER_CURRENT);
        SystemProperties.set(KEY_POWER_MODE_PERF, enable ? "1" : "0");
    }

    private void updateGameSession(boolean active, String packageName) {
        if (active) {
            startGameSession(packageName);
            return;
        }
        stopGameSession();
    }

    private void startGameSession(String packageName) {
        if (packageName == null) {
            return;
        }
        final Intent intent = new Intent(ACTION_GAME_START)
                .setComponent(GAME_SPACE_SESSION_COMPONENT)
                .putExtra(EXTRA_PACKAGE_NAME, packageName);
        try {
            final ComponentName result = mActivityManager.startService(null, intent, null, false,
                    mContext.getOpPackageName(), mContext.getAttributionTag(),
                    UserHandle.USER_CURRENT);
            if (result == null) {
                Slog.w(TAG, "GameSpace session service not found");
            }
        } catch (RemoteException | RuntimeException e) {
            Slog.w(TAG, "Failed to start GameSpace session", e);
        }
    }

    private void stopGameSession() {
        final Intent intent = new Intent().setComponent(GAME_SPACE_SESSION_COMPONENT);
        try {
            mActivityManager.stopService(null, intent, null, UserHandle.USER_CURRENT);
        } catch (RemoteException | RuntimeException e) {
            Slog.w(TAG, "Failed to stop GameSpace session", e);
        }
    }
}
