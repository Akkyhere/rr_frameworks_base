/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.statusbar;

import android.content.Context;
import android.os.Handler;
import android.util.AttributeSet;
import android.view.View;

import com.android.systemui.statusbar.StatusIconDisplayable;
import com.android.systemui.statusbar.phone.StatusIconContainer;
import com.android.systemui.statusbar.phone.ui.IconManager;
import com.android.systemui.statusbar.phone.ui.StatusBarIconController;

import java.util.List;
import java.util.function.Supplier;

public class NetworkIconContainer extends StatusIconContainer {
    private static final List<String> SLOTS =
            List.of("ethernet", "satellite", "stacked_mobile", "mobile", "wifi", "airplane");

    private StatusIconContainer mIcons;
    private StatusBarIconController mController;
    private Supplier<IconManager> mFactory;
    private IconManager mManager;
    private boolean mShown;
    private boolean mAttached;
    private boolean mAdded;

    public NetworkIconContainer(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void bind(StatusIconContainer icons, StatusBarIconController controller,
            Supplier<IconManager> factory) {
        mIcons = icons;
        mController = controller;
        mFactory = factory;
        if (mShown) icons.addIgnoredSlots(SLOTS);
        update();
    }

    public void setShown(boolean shown) {
        if (mShown == shown) return;
        mShown = shown;
        setVisibility(shown ? VISIBLE : GONE);
        if (mIcons != null) {
            if (shown) {
                mIcons.addIgnoredSlots(SLOTS);
            } else {
                mIcons.removeIgnoredSlots(SLOTS);
            }
        }
        update();
    }

    public IconManager getIconManager() {
        return mManager;
    }

    @Override
    public void onViewAdded(View child) {
        if (child instanceof StatusIconDisplayable icon && !SLOTS.contains(icon.getSlot())) {
            addIgnoredSlot(icon.getSlot());
        }
        super.onViewAdded(child);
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
        final Handler handler = getHandler();
        if (handler != null) {
            handler.post(this::update);
        } else {
            update();
        }
    }

    private void update() {
        final boolean add = mShown && mAttached && mController != null;
        if (add == mAdded) return;
        mAdded = add;
        if (add) {
            if (mManager == null) mManager = mFactory.get();
            mController.addIconGroup(mManager);
        } else {
            mController.removeIconGroup(mManager);
        }
    }
}
