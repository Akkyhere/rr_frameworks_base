/**
 * Copyright (C) 2018-2026 The LineageOS project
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

package com.android.systemui.statusbar;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;

import com.android.internal.graphics.ColorUtils;

import com.android.systemui.Dependency;
import com.android.systemui.plugins.DarkIconDispatcher;
import com.android.systemui.plugins.DarkIconDispatcher.DarkReceiver;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.pipeline.shared.ui.view.StatusBarIconColor;

import org.lineageos.internal.statusbar.LineageStatusBarItem;

import java.util.ArrayList;

public class LineageStatusBarItemHolder extends RelativeLayout
        implements LineageStatusBarItem.Manager {
    private static final String TAG = "LineageStatusBarItemHolder";

    private ArrayList<LineageStatusBarItem.DarkReceiver> mDarkReceivers =
            new ArrayList<LineageStatusBarItem.DarkReceiver>();
    private ArrayList<LineageStatusBarItem.VisibilityReceiver> mVisibilityReceivers =
            new ArrayList<LineageStatusBarItem.VisibilityReceiver>();

    private ArrayList<Rect> mLastAreas;
    private float mLastDarkIntensity;
    private int mLastTint;

    private boolean mItemHolderIsVisible;

    private Context mContext;

    private int mPill;
    private GradientDrawable mPillDrawable;

    public LineageStatusBarItemHolder(Context context) {
        this(context, null);
    }

    public LineageStatusBarItemHolder(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public LineageStatusBarItemHolder(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        mContext = context;
        mItemHolderIsVisible = false;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        setOnSystemUiVisibilityChangeListener(mSystemUiVisibilityChangeListener);
        updateStatusBarVisibility(getSystemUiVisibility());

        Dependency.get(DarkIconDispatcher.class).addDarkReceiver(mDarkReceiver);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        setOnSystemUiVisibilityChangeListener(null);
        Dependency.get(DarkIconDispatcher.class).removeDarkReceiver(mDarkReceiver);
    }

    // Propagate systemui tint updates to registered receivers.

    private DarkReceiver mDarkReceiver = new DarkReceiver() {
        @Override
        public void onDarkChanged(ArrayList<Rect> areas, float darkIntensity, int tint) {
            mLastAreas = areas;
            mLastDarkIntensity = darkIntensity;
            mLastTint = StatusBarIconColor.get().tint(StatusBarIconColor.TRAFFIC, tint);
            tintPill();
            for (LineageStatusBarItem.DarkReceiver r : mDarkReceivers) {
                r.onDarkChanged(areas, darkIntensity, mLastTint);
            }
        }
    };

    public void setPill(int pill) {
        final View item = getChildAt(0);
        if (mPill == pill || item == null) return;
        mPill = pill;
        final ViewGroup.LayoutParams lp = item.getLayoutParams();
        if (pill == 0) {
            mPillDrawable = null;
            item.setBackground(null);
            item.setPadding(0, 0, 0, 0);
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        } else {
            final float density = getResources().getDisplayMetrics().density;
            if (mPillDrawable == null) {
                mPillDrawable = new GradientDrawable();
                mPillDrawable.setCornerRadius(5.5f * density);
            }
            tintPill();
            item.setBackground(mPillDrawable);
            final int x = Math.round(4.5f * density);
            final int y = Math.round(density);
            item.setPadding(x, y, x, y);
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        }
        item.setLayoutParams(lp);
    }

    private void tintPill() {
        if (mPillDrawable == null) return;
        final boolean light = mLastDarkIntensity > 0.5f;
        final int stroke = Math.max(1, Math.round(0.65f * getResources().getDisplayMetrics().density));
        if (mPill == 2) {
            final int accent = mContext.getColor(light
                    ? android.R.color.system_accent1_600 : android.R.color.system_accent1_300);
            mPillDrawable.setColor(ColorUtils.setAlphaComponent(accent, 82));
            mPillDrawable.setStroke(stroke, ColorUtils.setAlphaComponent(accent, 153));
        } else {
            final int base = light ? 0xFF0F172A : Color.WHITE;
            mPillDrawable.setColor(ColorUtils.setAlphaComponent(base, light ? 30 : 48));
            mPillDrawable.setStroke(stroke, ColorUtils.setAlphaComponent(base, light ? 28 : 46));
        }
    }

    // Collect and propagate item holder visibility to
    // registered receivers.
    //
    // We watch both our own view visibility and systemui visibility.
    // Latest change in either direction wins (and has been observed
    // thus far to always be correct).

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        updateVisibilityReceivers(isVisible);
    }

    private View.OnSystemUiVisibilityChangeListener mSystemUiVisibilityChangeListener =
            new View.OnSystemUiVisibilityChangeListener() {
        @Override
        public void onSystemUiVisibilityChange(int visibility) {
            updateStatusBarVisibility(visibility);
        }
    };

    private void updateStatusBarVisibility(int visibility) {
        final boolean isVisible =
                (visibility & SYSTEM_UI_FLAG_FULLSCREEN) == 0
                || (visibility & SYSTEM_UI_FLAG_LOW_PROFILE) != 0;
        updateVisibilityReceivers(isVisible);
    }

    private void updateVisibilityReceivers(boolean isVisible) {
        if (isVisible == mItemHolderIsVisible) {
            return;
        }
        mItemHolderIsVisible = isVisible;
        for (LineageStatusBarItem.VisibilityReceiver r : mVisibilityReceivers) {
            r.onVisibilityChanged(mItemHolderIsVisible);
        }
    }

    // LineageStatusBarItem.Manager methods

    public void addDarkReceiver(LineageStatusBarItem.DarkReceiver darkReceiver) {
        darkReceiver.setFillColors(
                mContext.getColor(R.color.dark_mode_icon_color_dual_tone_fill),
                mContext.getColor(R.color.light_mode_icon_color_dual_tone_fill));
        mDarkReceivers.add(darkReceiver);
        darkReceiver.onDarkChanged(mLastAreas, mLastDarkIntensity, mLastTint);
    }

    public void addVisibilityReceiver(LineageStatusBarItem.VisibilityReceiver visibilityReceiver) {
        mVisibilityReceivers.add(visibilityReceiver);
        visibilityReceiver.onVisibilityChanged(mItemHolderIsVisible);
    }

    public void removeDarkReceiver(LineageStatusBarItem.DarkReceiver darkReceiver) {
        mDarkReceivers.remove(darkReceiver);
    }

    public void removeVisibilityReceiver(
            LineageStatusBarItem.VisibilityReceiver visibilityReceiver) {
        mVisibilityReceivers.remove(visibilityReceiver);
    }
}
