/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.statusbar;

import android.content.Context;
import android.graphics.Point;
import android.util.AttributeSet;
import android.view.RoundedCorner;
import android.view.View;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.widget.LinearLayout;

/**
 * A horizontal LinearLayout that can stack its children in two rows: those up to the break view,
 * and those after it.
 */
public class DualRowLayout extends LinearLayout {
    private final int[] mRowWidth = new int[2];
    private int mBreakId = NO_ID;
    private boolean mEndSide;
    private boolean mDualRows;
    private boolean mFirstBelow;
    private boolean mCorners;
    private int mIconSize;
    private int mInset;
    private int mGap;
    private int mSplit = -1;

    public DualRowLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    /**
     * @param breakId the last child of the first row
     * @param endSide rows hug the end edge, and the first row goes below the second
     */
    public void setRows(int breakId, boolean endSide) {
        mBreakId = breakId;
        mEndSide = endSide;
        mFirstBelow = endSide;
    }

    public void setBreak(int breakId) {
        if (mBreakId != breakId) {
            mBreakId = breakId;
            requestLayout();
        }
    }

    public void setDualRows(boolean dualRows, boolean swap, boolean corners, int gap) {
        final int iconSize = dualRows ? getResources().getDimensionPixelSize(
                com.android.internal.R.dimen.status_bar_system_icon_size) : 0;
        final boolean firstBelow = mEndSide != swap;
        if (mDualRows != dualRows || mIconSize != iconSize || mFirstBelow != firstBelow
                || mCorners != corners || mGap != gap) {
            mDualRows = dualRows;
            mGap = gap;
            mIconSize = iconSize;
            mFirstBelow = firstBelow;
            mCorners = corners;
            if (!corners) {
                mInset = 0;
            }
            requestLayout();
        }
    }

    /** The row the child at {@code index} is in, or -1 while there is one row. */
    public int getRow(int index) {
        return mSplit < 0 ? -1 : index > mSplit ? 1 : 0;
    }

    /** The room {@code row} leaves for the display's corner. */
    public int getRowInset(int row) {
        return mSplit >= 0 && (row == 0) != mFirstBelow ? mInset : 0;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        mSplit = -1;
        final int padH = getPaddingLeft() + getPaddingRight();
        final int padV = getPaddingTop() + getPaddingBottom();
        final int avail = MeasureSpec.getSize(heightMeasureSpec) - padV;
        final int gap = gap(avail);
        final int rowHeight = (avail - gap) / 2;
        final int count = getChildCount();
        if (mDualRows && avail >= 2 * mIconSize) {
            for (int i = 0; i < count; i++) {
                if (getChildAt(i).getId() == mBreakId) {
                    mSplit = i;
                    break;
                }
            }
        }
        if (mSplit < 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        final int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        final int rowWidthSpec = MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec),
                widthMode == MeasureSpec.UNSPECIFIED ? widthMode : MeasureSpec.AT_MOST);
        final int rowHeightSpec = MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY);
        mRowWidth[0] = mFirstBelow ? 0 : mInset;
        mRowWidth[1] = mFirstBelow ? mInset : 0;
        for (int i = 0; i < count; i++) {
            final View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            final int row = i > mSplit ? 1 : 0;
            final LayoutParams lp = (LayoutParams) child.getLayoutParams();
            final int margins = lp.leftMargin + lp.rightMargin;
            child.measure(
                    getChildMeasureSpec(rowWidthSpec, padH + mRowWidth[row] + margins,
                            lp.width == 0 && lp.weight > 0 ? LayoutParams.WRAP_CONTENT : lp.width),
                    getChildMeasureSpec(rowHeightSpec, lp.topMargin + lp.bottomMargin, lp.height));
            mRowWidth[row] += child.getMeasuredWidth() + margins;
        }
        setMeasuredDimension(
                resolveSize(Math.max(mRowWidth[0], mRowWidth[1]) + padH, widthMeasureSpec),
                resolveSize(rowHeight * 2 + gap + padV, heightMeasureSpec));
    }

    private int gap(int avail) {
        final int slack = Math.max(0, avail - 2 * mIconSize);
        return Math.max(-slack, Math.min(mGap, slack));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        if (mSplit < 0) {
            super.onLayout(changed, l, t, r, b);
            return;
        }
        final boolean rtl = isLayoutRtl();
        final boolean fromRight = mEndSide != rtl;
        final int avail = b - t - getPaddingTop() - getPaddingBottom();
        final int gap = gap(avail);
        final int rowHeight = (avail - gap) / 2;
        for (int row = 0; row < 2; row++) {
            final boolean top = (row == 0) != mFirstBelow;
            final int rowTop = getPaddingTop() + (top ? 0 : rowHeight + gap);
            final int first = row == 0 ? 0 : mSplit + 1;
            final int last = row == 0 ? mSplit : getChildCount() - 1;
            int x = fromRight
                    ? r - l - getPaddingRight() - mRowWidth[row]
                    : getPaddingLeft() + (top ? mInset : 0);
            for (int i = first; i <= last; i++) {
                final View child = getChildAt(rtl ? first + last - i : i);
                if (child.getVisibility() == GONE) continue;
                final LayoutParams lp = (LayoutParams) child.getLayoutParams();
                final int width = child.getMeasuredWidth();
                final int height = child.getMeasuredHeight();
                final int y = rowTop + (rowHeight - height + lp.topMargin - lp.bottomMargin) / 2;
                x += lp.leftMargin;
                child.layout(x, y, x + width, y + height);
                x += width + lp.rightMargin;
            }
        }
        final int inset = mCorners
                ? cornerInset(getPaddingTop() + (rowHeight - mIconSize) / 2, fromRight) : 0;
        if (inset != mInset) {
            mInset = inset;
            post(this::requestLayout);
        }
    }

    /** How far the top row, its content starting at {@code y}, moves in to clear the corner. */
    private int cornerInset(int y, boolean right) {
        final WindowInsets insets = getRootWindowInsets();
        final RoundedCorner corner = insets == null ? null : insets.getRoundedCorner(
                right ? RoundedCorner.POSITION_TOP_RIGHT : RoundedCorner.POSITION_TOP_LEFT);
        if (corner == null) return 0;
        int edge = right ? getWidth() - getPaddingRight() : getPaddingLeft();
        View view = this;
        while (true) {
            edge += view.getLeft();
            y += view.getTop();
            final ViewParent parent = view.getParent();
            if (!(parent instanceof View)) break;
            view = (View) parent;
        }
        final Point center = corner.getCenter();
        final int radius = corner.getRadius();
        final int dy = center.y - y;
        if (dy <= 0) return 0;
        final int dx = dy >= radius ? 0
                : (int) Math.sqrt((double) radius * radius - (double) dy * dy);
        return Math.max(0, right ? edge - (center.x + dx) : center.x - dx - edge);
    }
}
