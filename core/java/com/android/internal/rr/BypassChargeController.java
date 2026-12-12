/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.rr;

import android.content.Context;
import android.provider.Settings;

/**
 * @hide
 */
public final class BypassChargeController {
    public static final String KEY_SUPPORTED = "rr_bypass_charge_supported";
    public static final String KEY_ENABLED = "rr_bypass_charge_enabled";
    public static final String KEY_LEVEL = "rr_bypass_charge_level";
    public static final String KEY_GAME = "bypass_charge_enabled";
    public static final String KEY_HOT = "rr_bypass_charge_hot";
    public static final String KEY_SCREEN_OFF = "rr_bypass_charge_screen_off";
    public static final String KEY_EXTERNAL = "rr_bypass_charge_external";
    public static final String KEY_STATE = "rr_bypass_charge_state";

    public static final int STATE_OFF = 0;
    public static final int STATE_LEVEL = 1;
    public static final int STATE_GAME = 2;
    public static final int STATE_HOT = 3;
    public static final int STATE_EXTERNAL = 4;

    public static final int LEVEL_MIN = 50;
    public static final int LEVEL_MAX = 95;
    public static final int LEVEL_DEFAULT = 80;

    private BypassChargeController() {}

    public static boolean isSupported(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), KEY_SUPPORTED, 0) == 1;
    }
}
