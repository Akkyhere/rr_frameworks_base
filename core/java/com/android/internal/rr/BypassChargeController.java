/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.rr;

import android.content.Context;
import android.content.Intent;
import android.os.BatteryManager;
import android.os.UserHandle;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;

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
    public static final String KEY_SOC_LIMIT_ENABLED = "rr_charge_soc_limit_enabled";
    public static final String KEY_SOC_LIMIT = "rr_charge_soc_limit";

    public static final int STATE_OFF = 0;
    public static final int STATE_LEVEL = 1;
    public static final int STATE_GAME = 2;
    public static final int STATE_HOT = 3;
    public static final int STATE_EXTERNAL = 4;
    public static final int STATE_SOC_LIMIT = 5;

    public static final int LEVEL_MIN = 50;
    public static final int LEVEL_MAX = 95;
    public static final int LEVEL_DEFAULT = 80;

    public static final int SOC_LIMIT_MIN = 70;
    public static final int SOC_LIMIT_MAX = 100;
    public static final int SOC_LIMIT_DEFAULT = 100;

    public static final String METRIC_UNAVAILABLE = "--";

    private static final String[] CYCLE_COUNT_NODES = {
        "/sys/class/power_supply/battery/cycle_count",
        "/sys/class/power_supply/bms/cycle_count",
        "/sys/class/oplus_chg/battery/cycle_count",
    };

    private static final String GAUGE_FULL_CHARGE_NODE =
            "/sys/class/oplus_chg/battery/battery_fcc";

    private static final String[][] CHARGE_NODE_PAIRS = {
        {
            GAUGE_FULL_CHARGE_NODE,
            "/sys/class/oplus_chg/battery/design_capacity",
        },
        {
            "/sys/class/power_supply/battery/charge_full",
            "/sys/class/power_supply/battery/charge_full_design",
        },
        {
            "/sys/class/power_supply/bms/charge_full",
            "/sys/class/power_supply/bms/charge_full_design",
        },
    };

    private static final String[][] ENERGY_NODE_PAIRS = {
        {
            "/sys/class/power_supply/battery/energy_full",
            "/sys/class/power_supply/battery/energy_full_design",
        },
        {
            "/sys/class/power_supply/bms/energy_full",
            "/sys/class/power_supply/bms/energy_full_design",
        },
    };

    private static final String[] SOH_NODES = {
        "/sys/class/power_supply/battery/soh",
        "/sys/class/oplus_chg/battery/battery_soh",
    };

    private BypassChargeController() {}

    public static boolean isSupported(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), KEY_SUPPORTED, 0) == 1;
    }

    public static int getState(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), KEY_STATE, STATE_OFF);
    }

    public static boolean isActive(Context context) {
        return getState(context) != STATE_OFF;
    }

    public static boolean isSocLimitEnabled(Context context) {
        return Settings.System.getIntForUser(
                context.getContentResolver(), KEY_SOC_LIMIT_ENABLED, 0,
                UserHandle.USER_CURRENT) != 0;
    }

    public static int getSocLimit(Context context) {
        final int raw = Settings.System.getIntForUser(
                context.getContentResolver(), KEY_SOC_LIMIT, SOC_LIMIT_DEFAULT,
                UserHandle.USER_CURRENT);
        return Math.max(SOC_LIMIT_MIN, Math.min(SOC_LIMIT_MAX, raw));
    }

    /**
     * Reads battery charge cycle count from power_supply sysfs.
     * Returns a non-negative cycle count, or -1 if unavailable.
     */
    public static int readBatteryCycleCount() {
        for (String path : CYCLE_COUNT_NODES) {
            final long value = readSysfsLong(path);
            if (value >= 0 && value <= Integer.MAX_VALUE) {
                return (int) value;
            }
        }
        return -1;
    }

    public static int readBatteryCycleCount(Intent battery) {
        final int cycles = readBatteryCycleCount();
        if (cycles >= 0 || battery == null) {
            return cycles;
        }
        final int extra = battery.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1);
        return extra >= 0 ? extra : -1;
    }

    public static long[] readBatteryCapacityMah() {
        for (String[] pair : CHARGE_NODE_PAIRS) {
            final long full = toMilliAmpHours(readSysfsLong(pair[0]));
            final long design = toMilliAmpHours(readSysfsLong(pair[1]));
            if (full > 0 && design > 0) {
                return new long[] {full, design};
            }
        }
        return null;
    }

    /**
     * The fuel gauge's own state of health (1..100), or -1 when the kernel has none.
     */
    public static int readGaugeHealthPercent() {
        for (String path : SOH_NODES) {
            final long soh = readSysfsLong(path);
            if (soh >= 1 && soh <= 100) {
                return (int) soh;
            }
        }
        return -1;
    }

    /**
     * The fuel gauge's own full charge capacity in mAh, or -1 when the kernel has none.
     */
    public static long readGaugeFullChargeMah() {
        return toMilliAmpHours(readSysfsLong(GAUGE_FULL_CHARGE_NODE));
    }

    /**
     * Battery health percentage (1..100): the gauge's state of health, else
     * charge_full / charge_full_design. Returns -1 if unavailable.
     */
    public static int readBatteryHealthPercent() {
        final int gauge = readGaugeHealthPercent();
        if (gauge > 0) {
            return gauge;
        }
        final long[] capacity = readBatteryCapacityMah();
        if (capacity != null) {
            final int pct = Math.round((capacity[0] * 100f) / capacity[1]);
            if (pct >= 1) {
                return Math.min(100, pct);
            }
        }
        for (String[] pair : ENERGY_NODE_PAIRS) {
            long full = readSysfsLong(pair[0]);
            long design = readSysfsLong(pair[1]);
            if (full <= 0 || design <= 0) {
                continue;
            }
            if (full > design * 10L) {
                full /= 1000L;
            } else if (design > full * 10L) {
                design /= 1000L;
            }
            if (design <= 0) {
                continue;
            }
            final int pct = Math.round((full * 100f) / design);
            if (pct >= 1) {
                return Math.min(100, pct);
            }
        }
        return -1;
    }

    /**
     * Battery health percentage (1..100), asking BatteryManager where the
     * caller cannot read the gauge itself. Returns -1 if unavailable.
     */
    public static int readBatteryHealthPercent(Context context) {
        final int health = readBatteryHealthPercent();
        if (health > 0) {
            return health;
        }
        final BatteryManager manager = context.getSystemService(BatteryManager.class);
        if (manager == null) {
            return -1;
        }
        final int reported =
                manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATE_OF_HEALTH);
        return reported >= 1 && reported <= 100 ? reported : -1;
    }

    private static long toMilliAmpHours(long raw) {
        return raw > 100_000L ? Math.round(raw / 1000.0) : raw;
    }

    private static long readSysfsLong(String path) {
        final File file = new File(path);
        if (!file.exists() || !file.canRead()) {
            return -1L;
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            final String line = reader.readLine();
            if (line == null) {
                return -1L;
            }
            return Long.parseLong(line.trim());
        } catch (IOException | NumberFormatException | SecurityException ignored) {
            return -1L;
        }
    }
}
