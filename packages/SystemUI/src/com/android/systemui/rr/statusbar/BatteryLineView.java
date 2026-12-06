/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.statusbar;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import com.android.internal.graphics.ColorUtils;
import com.android.systemui.plugins.DarkIconDispatcher;
import com.android.systemui.statusbar.policy.BatteryController;

import java.util.ArrayList;

public class BatteryLineView extends View implements
        BatteryController.BatteryStateChangeCallback, DarkIconDispatcher.DarkReceiver {
    private static final int LOW = 15;
    private static final int CRIMSON = 0xFFFF003F;

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mRect = new RectF();
    private final float mDensity;
    private BatteryController mController;
    private DarkIconDispatcher mDispatcher;
    private boolean mShown;
    private boolean mAttached;
    private boolean mListening;
    private int mLevel = -1;
    private boolean mCharging;
    private int mTint = Color.WHITE;
    private boolean mLight;

    public BatteryLineView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mDensity = context.getResources().getDisplayMetrics().density;
    }

    public void bind(BatteryController controller, DarkIconDispatcher dispatcher) {
        if (mListening) listen(false);
        mController = controller;
        mDispatcher = dispatcher;
        update();
    }

    public void setShown(boolean shown) {
        if (mShown == shown) return;
        mShown = shown;
        setVisibility(shown ? VISIBLE : GONE);
        update();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mAttached = true;
        update();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mAttached = false;
        update();
    }

    private void update() {
        final boolean listen = mShown && mAttached && mController != null;
        if (listen != mListening) listen(listen);
    }

    private void listen(boolean listen) {
        mListening = listen;
        if (listen) {
            mController.addCallback(this);
            mDispatcher.addDarkReceiver(this);
        } else {
            mController.removeCallback(this);
            mDispatcher.removeDarkReceiver(this);
        }
    }

    @Override
    public void onBatteryLevelChanged(int level, boolean pluggedIn, boolean charging) {
        if (level == mLevel && charging == mCharging) return;
        mLevel = level;
        mCharging = charging;
        invalidate();
    }

    @Override
    public void onDarkChanged(ArrayList<Rect> areas, float darkIntensity, int tint) {
        final int color = DarkIconDispatcher.getTint(areas, this, tint);
        final boolean light = darkIntensity > 0.5f;
        if (color == mTint && light == mLight) return;
        mTint = color;
        mLight = light;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final float left = getPaddingLeft();
        final float right = getWidth() - getPaddingRight();
        final float bottom = getHeight() - 0.4f * mDensity;
        final float radius = 0.8f * mDensity;
        if (right <= left) return;
        mRect.set(left, bottom - 2 * radius, right, bottom);
        mPaint.setColor(ColorUtils.setAlphaComponent(mTint, 72));
        canvas.drawRoundRect(mRect, radius, radius, mPaint);
        if (mLevel <= 0) return;
        final float fill = (right - left) * Math.min(mLevel, 100) / 100f;
        if (isLayoutRtl()) {
            mRect.left = right - fill;
        } else {
            mRect.right = left + fill;
        }
        mPaint.setColor(mCharging ? getContext().getColor(mLight
                ? android.R.color.system_accent1_600 : android.R.color.system_accent1_300)
                : mLevel <= LOW ? CRIMSON : mTint);
        canvas.drawRoundRect(mRect, radius, radius, mPaint);
    }
}
