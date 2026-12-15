/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.statusbar;

import android.provider.Settings;

import com.android.systemui.tuner.TunerService;

public final class DualRowOptions {
    public static final String SIDES = "dual_statusbar_sides";
    public static final String LEFT_TOP = "dual_statusbar_left_top";
    public static final String RIGHT_TOP = "dual_statusbar_right_top";
    public static final String NOTIF_ICONS = "dual_statusbar_notif_icons";
    public static final String CORNERS = "dual_statusbar_corners";
    public static final String LOCKSCREEN = "dual_statusbar_lockscreen";
    public static final String LANDSCAPE = "dual_statusbar_landscape";
    public static final String GAP = "dual_statusbar_gap";
    public static final String TRAFFIC_PILL = "dual_statusbar_traffic_pill";
    public static final String BATTERY_LINE = "dual_statusbar_battery_line";
    public static final String DAY_COLOR = "dual_statusbar_day_color";
    public static final String CLEARANCE = "dual_statusbar_clearance";
    public static final int LEFT_ONLY = 1;
    public static final int RIGHT_ONLY = 2;
    public static final int ICONS_TOP = 1;
    public static final int STACK = 2;
    public static final int SPEED_TOP = 2;
    public static final int NETWORK_TOP = 3;
    public static final int BIG_DAY = 3;

    private static final String ON_KEY = "system:" + Settings.System.USE_DUAL_STATUSBAR_MOD;
    private static final String SIDES_KEY = "system:" + SIDES;
    private static final String LEFT_TOP_KEY = "system:" + LEFT_TOP;
    private static final String RIGHT_TOP_KEY = "system:" + RIGHT_TOP;
    private static final String CORNERS_KEY = "system:" + CORNERS;
    private static final String LOCKSCREEN_KEY = "system:" + LOCKSCREEN;
    private static final String LANDSCAPE_KEY = "system:" + LANDSCAPE;
    private static final String GAP_KEY = "system:" + GAP;
    private static final String TRAFFIC_PILL_KEY = "system:" + TRAFFIC_PILL;
    private static final String BATTERY_LINE_KEY = "system:" + BATTERY_LINE;
    private static final String DAY_COLOR_KEY = "system:" + DAY_COLOR;
    private static final String CLEARANCE_KEY = "system:" + CLEARANCE;
    public static final String[] KEYS = {ON_KEY, SIDES_KEY, LEFT_TOP_KEY, RIGHT_TOP_KEY,
            CORNERS_KEY, LOCKSCREEN_KEY, LANDSCAPE_KEY, GAP_KEY, TRAFFIC_PILL_KEY,
            BATTERY_LINE_KEY, DAY_COLOR_KEY, CLEARANCE_KEY};

    private boolean mOn;
    private int mSides;
    private int mLeft;
    private int mRight;
    private boolean mCorners = true;
    private boolean mLockscreen = true;
    private boolean mLandscape;
    private int mGap;
    private int mTrafficPill;
    private boolean mBatteryLine;
    private int mDayColor;
    private int mClearance;

    public boolean set(String key, String value) {
        switch (key) {
            case ON_KEY -> mOn = TunerService.parseIntegerSwitch(value, false);
            case SIDES_KEY -> mSides = TunerService.parseInteger(value, 0);
            case LEFT_TOP_KEY -> mLeft = TunerService.parseInteger(value, 0);
            case RIGHT_TOP_KEY -> mRight = TunerService.parseInteger(value, 0);
            case CORNERS_KEY -> mCorners = TunerService.parseIntegerSwitch(value, true);
            case LOCKSCREEN_KEY -> mLockscreen = TunerService.parseIntegerSwitch(value, true);
            case LANDSCAPE_KEY -> mLandscape = TunerService.parseIntegerSwitch(value, false);
            case GAP_KEY -> mGap = TunerService.parseInteger(value, 0);
            case TRAFFIC_PILL_KEY -> mTrafficPill = TunerService.parseInteger(value, 0);
            case BATTERY_LINE_KEY -> mBatteryLine = TunerService.parseIntegerSwitch(value, false);
            case DAY_COLOR_KEY -> mDayColor = TunerService.parseInteger(value, 0);
            case CLEARANCE_KEY -> mClearance = TunerService.parseInteger(value, 0);
            default -> {
                return false;
            }
        }
        return true;
    }

    public boolean left(boolean portrait) {
        return mOn && mSides != RIGHT_ONLY && (portrait || mLandscape);
    }

    public boolean right(boolean portrait) {
        return mOn && mSides != LEFT_ONLY && (portrait || mLandscape);
    }

    public boolean lockscreen(boolean portrait) {
        return mLockscreen && right(portrait) && mRight != SPEED_TOP;
    }

    public int leftLayout() {
        return mLeft;
    }

    public boolean notifsTop() {
        return mLeft == ICONS_TOP;
    }

    public boolean iconsTop() {
        return mRight == ICONS_TOP;
    }

    public boolean speedTop() {
        return mRight == SPEED_TOP;
    }

    public boolean networkTop() {
        return mRight == NETWORK_TOP;
    }

    public boolean corners() {
        return mCorners;
    }

    public int clearance(float density) {
        return Math.round(Math.max(0, mClearance) * density);
    }

    public int dayColor() {
        return mDayColor;
    }

    public boolean batteryLine() {
        return mBatteryLine;
    }

    public int trafficPill() {
        return mTrafficPill;
    }

    public int gap(float density) {
        return Math.round(mGap * density);
    }
}
