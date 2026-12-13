/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.display.color;

import static com.android.server.display.color.DisplayTransformManager.LEVEL_COLOR_MATRIX_CIRCADIAN_EYE_COMFORT;

import android.annotation.Nullable;
import android.content.Context;
import android.hardware.display.ColorDisplayManager;
import android.opengl.Matrix;
import android.os.FileUtils;
import android.os.ServiceManager;
import android.util.MathUtils;
import android.util.Slog;

import com.android.internal.R;
import com.android.server.twilight.TwilightState;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * Companion {@link ColorTemperatureTintController} implementing a smooth solar/scheduled
 * Circadian Kelvin ramp (2700K-6500K), a low-nit divided-time eye-comfort curve, and a safe
 * OEM PWM / anti-flicker sysfs bridge.
 */
final class CircadianEyeComfortTintController extends ColorTemperatureTintController {

    private static final String TAG = "CircadianEyeComfort";

    static final String KEY_CIRCADIAN_EYE_COMFORT = "rr_circadian_eye_comfort";
    static final String KEY_CIRCADIAN_KELVIN_MIN = "rr_circadian_kelvin_min";
    static final String KEY_EYE_HEALTH_CURVE = "rr_eye_health_curve";
    static final String KEY_DISPLAY_PWM_MODE = "rr_display_pwm_mode";
    static final String KEY_DISPLAY_PWM_SUPPORTED = "rr_display_pwm_supported";

    static final int KELVIN_DAY_MAX = 6500;
    static final int KELVIN_MIN_LOWER = 2700;
    static final int KELVIN_MIN_UPPER = 4500;
    static final int KELVIN_MIN_DEFAULT = 3000;

    static final long TICK_INTERVAL_MS = 15L * 60L * 1000L;

    private static final long TRANSITION_DURATION_MS = 2000L;
    private static final float DEFAULT_SUNRISE_MIN = 6f * 60f + 30f; // 06:30
    private static final float DEFAULT_SUNSET_MIN = 19f * 60f;       // 19:00
    private static final float LOW_NIT_BRIGHTNESS_CEILING = 0.40f;
    private static final float EYE_CURVE_MAX_KELVIN_SHIFT = 450f;
    private static final float EYE_CURVE_MAX_LUMINANCE_ATTEN = 0.10f;
    private static final float EYE_CURVE_MAX_BLUE_ATTEN = 0.08f;

    private static final String LIVEDISPLAY_ANTI_FLICKER =
            "vendor.lineage.livedisplay.IAntiFlicker/default";

    private static final String[][] PWM_NODES = {
        {"/sys/kernel/oplus_display/dimlayer_bl_en", "1", "0"},
        {"/sys/devices/platform/soc/soc:qcom,dsi-display-primary/msm_fb_ea_enable", "1", "0"},
        {"/sys/devices/platform/soc/ae00000.qcom,mdss_mdp/drm/card0/card0-DSI-1/dimlayer_bl_en",
                "1", "0"},
        {"/sys/class/backlight/panel0-backlight/dc_dimming", "1", "0"},
        {"/sys/class/drm/card0-DSI-1/dimlayer_bl_en", "1", "0"},
        {"/sys/class/drm/card0-DSI-1/dc_dimming", "1", "0"},
        {"/sys/class/panel_feature/dc_dimming", "1", "0"},
    };

    private final Object mLock = new Object();
    private final float[] mMatrix = new float[16];
    private final float[] mColorTempCoefficients = new float[9];
    private final CctEvaluator mCctEvaluator = new CctEvaluator(
            KELVIN_MIN_LOWER, KELVIN_DAY_MAX, new int[] {KELVIN_MIN_LOWER}, new int[] {10});

    private float mRefR = 1f;
    private float mRefG = 1f;
    private float mRefB = 1f;
    private boolean mHasCoefficients;
    private Boolean mIsAvailable;

    private int mAppliedCct = KELVIN_DAY_MAX;
    private int mTargetCct = KELVIN_DAY_MAX;
    private float mEyeCurveStrength = 0f;

    private boolean mPwmResolved;
    @Nullable
    private File mPwmNode;
    @Nullable
    private String mPwmOnValue;
    @Nullable
    private String mPwmOffValue;
    @Nullable
    private Boolean mLastWrittenPwmState;

    CircadianEyeComfortTintController() {
        Matrix.setIdentityM(mMatrix, 0);
    }

    @Override
    public void setUp(Context context, boolean needsLinear) {
        final String[] coefficients = context.getResources().getStringArray(needsLinear
                ? R.array.config_nightDisplayColorTemperatureCoefficients
                : R.array.config_nightDisplayColorTemperatureCoefficientsNative);
        synchronized (mLock) {
            mHasCoefficients = false;
            if (coefficients != null && coefficients.length >= 9) {
                try {
                    for (int i = 0; i < 9; i++) {
                        mColorTempCoefficients[i] = Float.parseFloat(coefficients[i]);
                    }
                    final float sq = (float) KELVIN_DAY_MAX * KELVIN_DAY_MAX;
                    mRefR = Math.max(0.01f, sq * mColorTempCoefficients[0]
                            + KELVIN_DAY_MAX * mColorTempCoefficients[1]
                            + mColorTempCoefficients[2]);
                    mRefG = Math.max(0.01f, sq * mColorTempCoefficients[3]
                            + KELVIN_DAY_MAX * mColorTempCoefficients[4]
                            + mColorTempCoefficients[5]);
                    mRefB = Math.max(0.01f, sq * mColorTempCoefficients[6]
                            + KELVIN_DAY_MAX * mColorTempCoefficients[7]
                            + mColorTempCoefficients[8]);
                    mHasCoefficients = true;
                } catch (NumberFormatException e) {
                    Slog.w(TAG, "Invalid color temperature coefficients", e);
                }
            }
            resolvePwmNodeLocked();
        }
    }

    @Override
    public void setMatrix(int cct) {
        computeMatrixForCct(cct);
    }

    @Override
    public float[] getMatrix() {
        synchronized (mLock) {
            return isActivated() ? mMatrix.clone() : ColorDisplayService.MATRIX_IDENTITY;
        }
    }

    @Override
    public int getLevel() {
        return LEVEL_COLOR_MATRIX_CIRCADIAN_EYE_COMFORT;
    }

    @Override
    public boolean isAvailable(Context context) {
        if (mIsAvailable == null) {
            mIsAvailable = ColorDisplayManager.isNightDisplayAvailable(context);
        }
        return mIsAvailable;
    }

    @Override
    public long getTransitionDurationMilliseconds() {
        return TRANSITION_DURATION_MS;
    }

    @Override
    public long getTransitionDurationMilliseconds(boolean direction) {
        return TRANSITION_DURATION_MS;
    }

    @Override
    int getAppliedCct() {
        synchronized (mLock) {
            return mAppliedCct;
        }
    }

    @Override
    void setAppliedCct(int cct) {
        synchronized (mLock) {
            mAppliedCct = clampCct(cct);
        }
    }

    @Override
    int getTargetCct() {
        synchronized (mLock) {
            return mTargetCct;
        }
    }

    @Override
    void setTargetCct(int cct) {
        synchronized (mLock) {
            mTargetCct = clampCct(cct);
        }
    }

    @Override
    int getDisabledCct() {
        return KELVIN_DAY_MAX;
    }

    @Override
    CctEvaluator getEvaluator() {
        return mCctEvaluator;
    }

    void setEyeCurveStrength(float strength) {
        synchronized (mLock) {
            mEyeCurveStrength = MathUtils.constrain(strength, 0f, 1f);
        }
    }

    float getEyeCurveStrength() {
        synchronized (mLock) {
            return mEyeCurveStrength;
        }
    }

    @Override
    float[] computeMatrixForCct(int cct) {
        final int clamped = clampCct(cct);
        synchronized (mLock) {
            Matrix.setIdentityM(mMatrix, 0);
            float r = 1f;
            float g = 1f;
            float b = 1f;

            if (clamped < KELVIN_DAY_MAX) {
                if (mHasCoefficients) {
                    final float sq = (float) clamped * clamped;
                    final float rawR = sq * mColorTempCoefficients[0]
                            + clamped * mColorTempCoefficients[1] + mColorTempCoefficients[2];
                    final float rawG = sq * mColorTempCoefficients[3]
                            + clamped * mColorTempCoefficients[4] + mColorTempCoefficients[5];
                    final float rawB = sq * mColorTempCoefficients[6]
                            + clamped * mColorTempCoefficients[7] + mColorTempCoefficients[8];
                    r = MathUtils.constrain(rawR / mRefR, 0.1f, 1f);
                    g = MathUtils.constrain(rawG / mRefG, 0.1f, 1f);
                    b = MathUtils.constrain(rawB / mRefB, 0.1f, 1f);
                } else {
                    final float warmth = (float) (KELVIN_DAY_MAX - clamped)
                            / (KELVIN_DAY_MAX - KELVIN_MIN_LOWER);
                    r = 1f;
                    g = MathUtils.lerp(1f, 0.74f, warmth);
                    b = MathUtils.lerp(1f, 0.48f, warmth);
                }
            }

            final float eyeStrength = isActivated() ? mEyeCurveStrength : 0f;
            final float gain = 1f - EYE_CURVE_MAX_LUMINANCE_ATTEN * eyeStrength;
            final float blueSoften = 1f - EYE_CURVE_MAX_BLUE_ATTEN * eyeStrength;

            mMatrix[0] = MathUtils.constrain(r * gain, 0.1f, 1f);
            mMatrix[5] = MathUtils.constrain(g * gain, 0.1f, 1f);
            mMatrix[10] = MathUtils.constrain(b * gain * blueSoften, 0.1f, 1f);
            return mMatrix.clone();
        }
    }

    /**
     * Computes the smooth solar/scheduled Circadian Kelvin target in [minKelvin, 6500K].
     */
    static int computeCircadianCct(
            LocalDateTime now, @Nullable TwilightState twilight, int minKelvin) {
        final int clampedMin = MathUtils.constrain(minKelvin, KELVIN_MIN_LOWER, KELVIN_MIN_UPPER);
        float sunriseMin = DEFAULT_SUNRISE_MIN;
        float sunsetMin = DEFAULT_SUNSET_MIN;
        if (twilight != null) {
            final LocalTime sr = twilight.sunrise().toLocalTime();
            final LocalTime ss = twilight.sunset().toLocalTime();
            final float srMin = sr.getHour() * 60f + sr.getMinute();
            final float ssMin = ss.getHour() * 60f + ss.getMinute();
            if (srMin >= 180f && srMin <= 660f && ssMin >= 840f && ssMin <= 1380f
                    && (ssMin - srMin) >= 240f) {
                sunriseMin = srMin;
                sunsetMin = ssMin;
            }
        }

        final float dawnStart = sunriseMin - 60f;
        final float dawnEnd = sunriseMin + 90f;
        final float duskStart = sunsetMin - 90f;
        final float duskEnd = sunsetMin + 150f;

        final float nowMin = now.getHour() * 60f + now.getMinute() + now.getSecond() / 60f;
        final float adj = nowMin < dawnStart ? nowMin + 1440f : nowMin;

        final float warmth;
        if (adj < dawnEnd) {
            final float t = MathUtils.constrain((adj - dawnStart) / (dawnEnd - dawnStart), 0f, 1f);
            warmth = 1f - cosineEase(t);
        } else if (adj < duskStart) {
            warmth = 0f;
        } else if (adj < duskEnd) {
            final float t = MathUtils.constrain((adj - duskStart) / (duskEnd - duskStart), 0f, 1f);
            warmth = cosineEase(t);
        } else {
            warmth = 1f;
        }

        return clampCct(Math.round(KELVIN_DAY_MAX - warmth * (KELVIN_DAY_MAX - clampedMin)));
    }

    /**
     * Computes the divided-time low-nit eye-comfort curve strength in [0, 1].
     */
    static float computeEyeCurveStrength(LocalDateTime now, float normalizedBrightness) {
        final float b = MathUtils.constrain(normalizedBrightness, 0f, 1f);
        if (b >= LOW_NIT_BRIGHTNESS_CEILING) {
            return 0f;
        }
        final float u = (LOW_NIT_BRIGHTNESS_CEILING - b) / LOW_NIT_BRIGHTNESS_CEILING;
        final float lowNitFactor = u * u * (3f - 2f * u);

        final float hour = now.getHour() + now.getMinute() / 60f;
        final float timeFactor;
        if (hour >= 23f || hour < 6f) {
            timeFactor = 1.0f;
        } else if (hour < 7f) {
            timeFactor = MathUtils.lerp(1.0f, 0.15f, hour - 6f);
        } else if (hour < 18f) {
            timeFactor = 0.15f;
        } else if (hour < 21f) {
            timeFactor = MathUtils.lerp(0.15f, 0.45f, (hour - 18f) / 3f);
        } else {
            timeFactor = MathUtils.lerp(0.45f, 1.0f, (hour - 21f) / 2f);
        }
        return MathUtils.constrain(lowNitFactor * timeFactor, 0f, 1f);
    }

    /**
     * Applies the low-nit eye-comfort Kelvin offset to a base CCT value.
     */
    static int applyEyeCurveKelvinShift(int baseCct, float eyeCurveStrength) {
        final int shifted = Math.round(baseCct - EYE_CURVE_MAX_KELVIN_SHIFT * eyeCurveStrength);
        return clampCct(shifted);
    }

    static boolean changesBetween(LocalDateTime from, LocalDateTime to,
            @Nullable TwilightState twilight, boolean circadian, boolean eyeCurve) {
        if (circadian && computeCircadianCct(from, twilight, KELVIN_MIN_LOWER)
                != computeCircadianCct(to, twilight, KELVIN_MIN_LOWER)) {
            return true;
        }
        return eyeCurve && computeEyeCurveStrength(from, 0f) != computeEyeCurveStrength(to, 0f);
    }

    /**
     * Safely bridges {@link #KEY_DISPLAY_PWM_MODE} to a writable OEM anti-flicker/PWM sysfs node.
     * No-ops cleanly on unsupported devices.
     */
    void applyPwmMode(boolean enabled, boolean onlyIfEnabled) {
        synchronized (mLock) {
            resolvePwmNodeLocked();
            if (mPwmNode == null || mPwmOnValue == null || mPwmOffValue == null) {
                return;
            }
            if (onlyIfEnabled && !enabled && mLastWrittenPwmState == null) {
                return;
            }
            if (mLastWrittenPwmState != null && mLastWrittenPwmState == enabled) {
                return;
            }
            final String value = enabled ? mPwmOnValue : mPwmOffValue;
            try {
                FileUtils.stringToFile(mPwmNode, value);
                mLastWrittenPwmState = enabled;
                Slog.i(TAG, "PWM/anti-flicker node " + mPwmNode + " <- " + value);
            } catch (IOException | SecurityException e) {
                Slog.w(TAG, "Failed to write PWM node " + mPwmNode, e);
            }
        }
    }

    boolean isPwmSupported() {
        synchronized (mLock) {
            resolvePwmNodeLocked();
            return mPwmNode != null;
        }
    }

    private void resolvePwmNodeLocked() {
        if (mPwmResolved) {
            return;
        }
        mPwmResolved = true;
        if (ServiceManager.isDeclared(LIVEDISPLAY_ANTI_FLICKER)) {
            return;
        }
        for (String[] candidate : PWM_NODES) {
            try {
                final File node = new File(candidate[0]);
                if (node.exists() && node.canWrite()) {
                    mPwmNode = node;
                    mPwmOnValue = candidate[1];
                    mPwmOffValue = candidate[2];
                    Slog.i(TAG, "Resolved PWM/anti-flicker node: " + node);
                    return;
                }
            } catch (SecurityException ignored) {
            }
        }
        Slog.d(TAG, "No writable OEM PWM/anti-flicker sysfs node present");
    }

    private static float cosineEase(float t) {
        return 0.5f * (1f - (float) Math.cos(Math.PI * t));
    }

    private static int clampCct(int cct) {
        return MathUtils.constrain(cct, KELVIN_MIN_LOWER, KELVIN_DAY_MAX);
    }

    @Override
    public void dump(PrintWriter pw) {
        synchronized (mLock) {
            pw.println("    Activated: " + isActivated());
            pw.println("    Target CCT: " + mTargetCct);
            pw.println("    Applied CCT: " + mAppliedCct);
            pw.println("    Eye curve strength: " + mEyeCurveStrength);
            pw.println("    PWM node: " + (mPwmNode != null ? mPwmNode.getPath() : "none"));
            pw.println("    PWM written: " + mLastWrittenPwmState);
        }
    }
}
