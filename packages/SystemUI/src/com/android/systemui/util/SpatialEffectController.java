/*
 * Copyright (C) 2026 MistOS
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
package com.android.systemui.util;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.Choreographer;
import android.view.Surface;
import android.view.WindowManager;

public final class SpatialEffectController implements SensorEventListener {

    public interface Listener {
        void onOffsetChanged(float x, float y);
    }

    private static final int SENSOR_DELAY = SensorManager.SENSOR_DELAY_GAME;

    private static final float LOW_PASS_MS = 90f;
    private static final float STILL_DEGREES_PER_S = 6f;
    private static final long STILL_NS = 1_200_000_000L;
    private static final float RECENTRE_MS = 400f;
    private static final float FOLLOW_MS = 60f;
    private static final float RETURN_MS = 120f;
    private static final float MAX_FRAME_MS = 50f;
    private static final float DEAD_ZONE_DEGREES = 0.4f;
    private static final float MAX_TILT_DEGREES = 18.0f;
    private static final float Y_RATIO = 0.6f;
    private static final float SETTLE_THRESHOLD_PX = 0.25f;

    private static final int SENSOR_MODE_GAME_ROTATION_VECTOR = 0;
    private static final int SENSOR_MODE_ROTATION_VECTOR = 1;
    private static final int SENSOR_MODE_ACCELEROMETER = 2;
    private static final int SENSOR_MODE_NONE = 3;

    private final SensorManager mSensorManager;
    private final WindowManager mWindowManager;
    private final Listener mListener;

    private Sensor mActiveSensor;
    private int mSensorMode = SENSOR_MODE_NONE;

    private boolean mActive = false;
    private boolean mSensorRegistered = false;
    private boolean mFrameScheduled = false;

    private final float[] mRotationMatrix = new float[9];
    private final float[] mOrientationOut = new float[3];

    private float mReferenceTiltXDeg = 0f;
    private float mReferenceTiltYDeg = 0f;
    private boolean mFirstSampleReady = false;
    private long mLastSampleNs;
    private long mStillSinceNs;

    private float mFilteredTiltXDeg = 0f;
    private float mFilteredTiltYDeg = 0f;

    private int mCachedDisplayRotation = Surface.ROTATION_0;

    private float mMaxOffsetPx;
    private float mCurrentX = 0f;
    private float mCurrentY = 0f;
    private float mTargetX = 0f;
    private float mTargetY = 0f;
    private long mLastFrameNs;

    private final Choreographer.FrameCallback mFrameCallback = this::onFrame;

    public SpatialEffectController(Context context, Listener listener) {
        Context app = context.getApplicationContext();
        mSensorManager = (SensorManager) app.getSystemService(Context.SENSOR_SERVICE);
        mWindowManager = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        mListener = listener;
        selectBestSensor();
    }

    public void setMaxOffset(float px) {
        mMaxOffsetPx = Math.max(0f, px);
    }

    public void setActive(boolean active, boolean animate) {
        if (mActive == active) {
            if (!active && !animate) {
                snapToRest();
            }
            return;
        }
        mActive = active;
        if (active) {
            refreshCachedDisplayRotation();
            startSensing();
            return;
        }
        stopSensing();
        mTargetX = 0f;
        mTargetY = 0f;
        if (animate) {
            if (!isSettled()) {
                scheduleFrame();
            }
        } else {
            snapToRest();
        }
    }

    public void destroy() {
        mActive = false;
        stopSensing();
        mTargetX = 0f;
        mTargetY = 0f;
        snapToRest();
    }

    private void snapToRest() {
        cancelScheduledFrame();
        if (mCurrentX != 0f || mCurrentY != 0f) {
            mCurrentX = 0f;
            mCurrentY = 0f;
            mListener.onOffsetChanged(0f, 0f);
        }
    }

    private void selectBestSensor() {
        if (mSensorManager == null) {
            mActiveSensor = null;
            mSensorMode = SENSOR_MODE_NONE;
            return;
        }
        Sensor gameRv = mSensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
        if (gameRv != null) {
            mActiveSensor = gameRv;
            mSensorMode = SENSOR_MODE_GAME_ROTATION_VECTOR;
            return;
        }
        Sensor rv = mSensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (rv != null) {
            mActiveSensor = rv;
            mSensorMode = SENSOR_MODE_ROTATION_VECTOR;
            return;
        }
        Sensor accel = mSensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (accel != null) {
            mActiveSensor = accel;
            mSensorMode = SENSOR_MODE_ACCELEROMETER;
            return;
        }
        mActiveSensor = null;
        mSensorMode = SENSOR_MODE_NONE;
    }

    private void startSensing() {
        if (mSensorRegistered || mSensorMode == SENSOR_MODE_NONE || mActiveSensor == null) {
            return;
        }
        boolean registered = mSensorManager.registerListener(this, mActiveSensor, SENSOR_DELAY);
        if (registered) {
            mSensorRegistered = true;
            mFirstSampleReady = false;
        }
    }

    private void stopSensing() {
        if (!mSensorRegistered || mSensorManager == null) {
            return;
        }
        mSensorManager.unregisterListener(this);
        mSensorRegistered = false;
        mFirstSampleReady = false;
    }

    private void refreshCachedDisplayRotation() {
        if (mWindowManager == null) {
            return;
        }
        try {
            mCachedDisplayRotation = mWindowManager.getDefaultDisplay().getRotation();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!mActive) {
            return;
        }
        float rawTiltXDeg;
        float rawTiltYDeg;
        if (mSensorMode == SENSOR_MODE_GAME_ROTATION_VECTOR
                || mSensorMode == SENSOR_MODE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(mRotationMatrix, event.values);
            SensorManager.getOrientation(mRotationMatrix, mOrientationOut);
            rawTiltXDeg = extractTiltX(mOrientationOut);
            rawTiltYDeg = extractTiltY(mOrientationOut);
        } else {
            rawTiltXDeg = extractAccelTiltX(event.values);
            rawTiltYDeg = extractAccelTiltY(event.values);
        }
        long now = event.timestamp;
        if (!mFirstSampleReady) {
            mFilteredTiltXDeg = rawTiltXDeg;
            mFilteredTiltYDeg = rawTiltYDeg;
            mReferenceTiltXDeg = rawTiltXDeg;
            mReferenceTiltYDeg = rawTiltYDeg;
            mLastSampleNs = now;
            mStillSinceNs = now;
            mFirstSampleReady = true;
            return;
        }
        float dtMs = Math.max(0f, (now - mLastSampleNs) / 1_000_000f);
        mLastSampleNs = now;
        if (dtMs <= 0f) {
            return;
        }
        float lowPass = 1f - (float) Math.exp(-dtMs / LOW_PASS_MS);
        float stepX = lowPass * (rawTiltXDeg - mFilteredTiltXDeg);
        float stepY = lowPass * (rawTiltYDeg - mFilteredTiltYDeg);
        mFilteredTiltXDeg += stepX;
        mFilteredTiltYDeg += stepY;

        float speed = (float) Math.hypot(stepX, stepY) * 1000f / dtMs;
        if (speed > STILL_DEGREES_PER_S) {
            mStillSinceNs = now;
        } else if (now - mStillSinceNs >= STILL_NS) {
            float recentre = 1f - (float) Math.exp(-dtMs / RECENTRE_MS);
            mReferenceTiltXDeg += recentre * (mFilteredTiltXDeg - mReferenceTiltXDeg);
            mReferenceTiltYDeg += recentre * (mFilteredTiltYDeg - mReferenceTiltYDeg);
        }

        float normalizedX = clamp(deadZone(mFilteredTiltXDeg - mReferenceTiltXDeg)
                / MAX_TILT_DEGREES);
        float normalizedY = clamp(deadZone(mFilteredTiltYDeg - mReferenceTiltYDeg)
                / MAX_TILT_DEGREES);
        mTargetX = -normalizedX * mMaxOffsetPx;
        mTargetY = -normalizedY * mMaxOffsetPx * Y_RATIO;

        if (!isSettled()) {
            scheduleFrame();
        }
    }

    private void onFrame(long frameTimeNanos) {
        mFrameScheduled = false;
        float dtMs = mLastFrameNs == 0L ? 16f
                : Math.min(MAX_FRAME_MS, Math.max(0f, (frameTimeNanos - mLastFrameNs) / 1_000_000f));
        mLastFrameNs = frameTimeNanos;
        float follow = 1f - (float) Math.exp(-dtMs / (mActive ? FOLLOW_MS : RETURN_MS));
        mCurrentX += (mTargetX - mCurrentX) * follow;
        mCurrentY += (mTargetY - mCurrentY) * follow;
        boolean settled = isSettled();
        if (settled) {
            mCurrentX = mTargetX;
            mCurrentY = mTargetY;
        }
        mListener.onOffsetChanged(mCurrentX, mCurrentY);
        if (!settled) {
            scheduleFrame();
        }
    }

    private boolean isSettled() {
        return Math.abs(mTargetX - mCurrentX) <= SETTLE_THRESHOLD_PX
                && Math.abs(mTargetY - mCurrentY) <= SETTLE_THRESHOLD_PX;
    }

    private static float deadZone(float delta) {
        return Math.abs(delta) < DEAD_ZONE_DEGREES
                ? 0f
                : delta - Math.signum(delta) * DEAD_ZONE_DEGREES;
    }

    private float extractTiltX(float[] orientation) {
        switch (mCachedDisplayRotation) {
            case Surface.ROTATION_90:
                return (float) Math.toDegrees(-orientation[1]);
            case Surface.ROTATION_180:
                return (float) Math.toDegrees(-orientation[2]);
            case Surface.ROTATION_270:
                return (float) Math.toDegrees(orientation[1]);
            default:
                return (float) Math.toDegrees(orientation[2]);
        }
    }

    private float extractTiltY(float[] orientation) {
        switch (mCachedDisplayRotation) {
            case Surface.ROTATION_90:
                return (float) Math.toDegrees(orientation[2]);
            case Surface.ROTATION_180:
                return (float) Math.toDegrees(-orientation[1]);
            case Surface.ROTATION_270:
                return (float) Math.toDegrees(-orientation[2]);
            default:
                return (float) Math.toDegrees(orientation[1]);
        }
    }

    private float extractAccelTiltX(float[] values) {
        float ax = values[0];
        float az = values[2];
        float norm = (float) Math.sqrt(ax * ax + az * az);
        if (norm < 0.01f) return 0f;
        return (float) Math.toDegrees(Math.asin(clamp(ax / norm)));
    }

    private float extractAccelTiltY(float[] values) {
        float ay = values[1];
        float az = values[2];
        float norm = (float) Math.sqrt(ay * ay + az * az);
        if (norm < 0.01f) return 0f;
        return (float) Math.toDegrees(Math.asin(clamp(-ay / norm)));
    }

    private static float clamp(float v) {
        return Math.max(-1f, Math.min(1f, v));
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    private void scheduleFrame() {
        if (!mFrameScheduled) {
            mFrameScheduled = true;
            if (mLastFrameNs != 0L
                    && System.nanoTime() - mLastFrameNs > (long) (MAX_FRAME_MS * 1_000_000f)) {
                mLastFrameNs = 0L;
            }
            Choreographer.getInstance().postFrameCallback(mFrameCallback);
        }
    }

    private void cancelScheduledFrame() {
        if (mFrameScheduled) {
            Choreographer.getInstance().removeFrameCallback(mFrameCallback);
            mFrameScheduled = false;
        }
        mLastFrameNs = 0L;
    }
}
