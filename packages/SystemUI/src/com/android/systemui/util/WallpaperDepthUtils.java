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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.UserHandle;
import android.util.DisplayMetrics;
import android.util.MathUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;

import com.android.internal.graphics.ColorUtils;
import com.android.systemui.broadcast.BroadcastDispatcher;
import com.android.systemui.dagger.SysUISingleton;
import com.android.systemui.dagger.qualifiers.LongRunning;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.keyguard.domain.interactor.KeyguardTransitionInteractor;
import com.android.systemui.keyguard.shared.model.KeyguardState;
import com.android.systemui.power.domain.interactor.PowerInteractor;
import com.android.systemui.res.R;
import com.android.systemui.rr.depth.DepthCut;
import com.android.systemui.rr.depth.DepthSubject;
import com.android.systemui.rr.depth.LockWallpaper;
import com.android.systemui.rr.nightstand.NightstandController;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.shade.domain.interactor.ShadeInteractor;
import com.android.systemui.statusbar.phone.ScrimState;
import com.android.systemui.tuner.TunerService;
import com.android.systemui.util.kotlin.JavaAdapterKt;

import java.io.File;
import java.util.concurrent.Executor;

import javax.inject.Inject;

@SysUISingleton
public class WallpaperDepthUtils {

    private static final String WALLPAPER_DEPTH_KEY = "system:depth_wallpaper_subject_image_uri";
    private static final String WALLPAPER_DEPTH_ENABLED_KEY = "system:depth_wallpaper_enabled";
    private static final String WALLPAPER_DEPTH_OPACITY_KEY = "system:depth_wallpaper_opacity";
    private static final String WALLPAPER_DEPTH_BOTTOM_FADE_KEY = "system:depth_wallpaper_bottom_fade";
    private static final String WALLPAPER_DEPTH_FADE_CURVE_KEY = "system:depth_wallpaper_fade_curve";
    private static final String WALLPAPER_DEPTH_BOTTOM_INSET_KEY = "system:depth_wallpaper_bottom_inset";
    private static final String WALLPAPER_DEPTH_SPATIAL_KEY = "system:depth_wallpaper_spatial_effect";
    private static final String NIGHTSTAND_KEY = "system:" + NightstandController.KEY_ACTIVE;

    private static final int DEFAULT_FADE_CURVE_PERCENT = 50;
    private static final int DEFAULT_BOTTOM_FADE_DP = 100;
    private static final int DEFAULT_BOTTOM_INSET_DP = 180;
    private static final int NO_ID = Integer.MIN_VALUE;

    private FrameLayout mSubjectHost;
    private FrameLayout mLockScreenBackground;
    private FrameLayout mLockScreenSubject;
    private SpatialEffectController mSpatialEffectController;

    private final Context mContext;
    private final TunerService mTunerService;
    private final BroadcastDispatcher mBroadcastDispatcher;
    private final UserTracker mUserTracker;
    private final KeyguardTransitionInteractor mTransitionInteractor;
    private final ShadeInteractor mShadeInteractor;
    private final PowerInteractor mPowerInteractor;
    private final WallpaperController mWallpaperController;
    private final Executor mMainExecutor;
    private final Executor mBgExecutor;
    private final float mMinZoomScale;
    private final float mMaxZoomScale;
    private float mWallpaperZoomScale;
    private boolean mTunableRegistered;
    private Runnable mEnabledListener;
    private final Rect mClip = new Rect();

    private boolean mDWallpaperEnabled;
    private boolean mSpatialEffectEnabled;
    private int mDWallOpacity = 255;
    private String mWallpaperSubjectPath;
    private float mLockscreenAmount;
    private boolean mOnLockscreen;
    private boolean mShadeExpanded;
    private boolean mInteractive;
    private boolean mNightstand;
    private Drawable mDimmedSubject;
    private int mDimColor;
    private boolean mWallpaperLoaded = false;

    private int mGeneration;
    private int mLayersUserId = UserHandle.USER_NULL;
    private Point mLayersSize;
    private boolean mLayersRtl;
    private Bitmap mCopy;
    private int mCopyWallpaperId = NO_ID;
    private DepthCut mSubject;
    private String mSubjectPath;
    private String mBoundPath;
    private int mBoundWallpaperId = NO_ID;

    private int mBottomFadeDp = DEFAULT_BOTTOM_FADE_DP;
    private int mFadeCurvePercent = DEFAULT_FADE_CURVE_PERCENT;
    private int mBottomInsetDp = DEFAULT_BOTTOM_INSET_DP;

    @Inject
    public WallpaperDepthUtils(Context context, TunerService tunerService,
            BroadcastDispatcher broadcastDispatcher, UserTracker userTracker,
            KeyguardTransitionInteractor transitionInteractor, ShadeInteractor shadeInteractor,
            PowerInteractor powerInteractor, WallpaperController wallpaperController,
            @Main Executor mainExecutor, @LongRunning Executor bgExecutor) {
        mContext = context.getApplicationContext();
        mTunerService = tunerService;
        mBroadcastDispatcher = broadcastDispatcher;
        mUserTracker = userTracker;
        mTransitionInteractor = transitionInteractor;
        mShadeInteractor = shadeInteractor;
        mPowerInteractor = powerInteractor;
        mWallpaperController = wallpaperController;
        mMainExecutor = mainExecutor;
        mBgExecutor = bgExecutor;
        mMinZoomScale = mContext.getResources().getFloat(
                com.android.internal.R.dimen.config_wallpaperMinScale);
        mMaxZoomScale = LockWallpaper.restingZoom(mContext);
        mWallpaperZoomScale = mMaxZoomScale;
    }

    private void createViews(Context context) {
        mSpatialEffectController = new SpatialEffectController(mContext);

        mLockScreenBackground = new FrameLayout(context);
        mLockScreenBackground.setClickable(false);
        mLockScreenBackground.setFocusable(false);
        mLockScreenBackground.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mLockScreenBackground.setVisibility(View.GONE);

        mLockScreenSubject = new FrameLayout(context);
        mLockScreenSubject.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        mLockScreenSubject.setClickable(false);
        mLockScreenSubject.setFocusable(false);
        mLockScreenSubject.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mLockScreenSubject.setVisibility(View.GONE);

        mSubjectHost = new FrameLayout(context) {
            @Override
            protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                mSpatialEffectController.attachBackgroundView(mLockScreenBackground);
                mSpatialEffectController.attachSubjectView(mLockScreenSubject);
                registerTunable();
                applyWallpaperZoom();
            }

            @Override
            protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                super.onLayout(changed, left, top, right, bottom);
                int statusBar = Utils.getStatusBarHeaderHeightKeyguard(getContext());
                if (mClip.top != statusBar || mClip.right != right - left
                        || mClip.bottom != bottom - top) {
                    mClip.set(0, statusBar, right - left, bottom - top);
                    setClipBounds(mClip);
                }
                applyWallpaperZoom();
            }

            @Override
            protected void onConfigurationChanged(Configuration newConfig) {
                super.onConfigurationChanged(newConfig);
                if (mLayersSize != null
                        && (!mLayersSize.equals(LockWallpaper.displaySize(mContext))
                                || mLayersRtl != LockWallpaper.isRtl())) {
                    requestLoad();
                }
                updateDepthWallpaperVisibility();
            }

            @Override
            protected void onDetachedFromWindow() {
                super.onDetachedFromWindow();
                WallpaperDepthUtils.this.onDetachedFromWindow();
            }
        };
        mSubjectHost.setId(R.id.rr_depth_subject);
        mSubjectHost.setClickable(false);
        mSubjectHost.setFocusable(false);
        mSubjectHost.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mSubjectHost.setOutlineProvider(null);
        mSubjectHost.addView(mLockScreenSubject);

        JavaAdapterKt.collectFlow(mSubjectHost,
                mTransitionInteractor.transitionValue(KeyguardState.LOCKSCREEN),
                this::onLockscreenAmountChanged);
        JavaAdapterKt.collectFlow(mSubjectHost,
                mTransitionInteractor.isFinishedIn(KeyguardState.LOCKSCREEN),
                this::onLockscreenChanged);
        JavaAdapterKt.collectFlow(mSubjectHost, mShadeInteractor.getAnyExpansion(),
                this::onShadeExpansionChanged);
        JavaAdapterKt.collectFlow(mSubjectHost, mPowerInteractor.isInteractive(),
                this::onInteractiveChanged);
        JavaAdapterKt.collectFlow(mSubjectHost, mWallpaperController.getZoomOut(),
                this::onWallpaperZoomOutChanged);
    }

    public void attach(ConstraintLayout root) {
        if (mSubjectHost == null) {
            createViews(root.getContext());
        }
        if (mSubjectHost.getParent() != root) {
            removeFromParent(mSubjectHost);
            root.addView(mSubjectHost, new ConstraintLayout.LayoutParams(0, 0));
        }
        ViewParent shade = root.getParent();
        if (shade instanceof ViewGroup && mLockScreenBackground.getParent() != shade) {
            removeFromParent(mLockScreenBackground);
            ((ViewGroup) shade).addView(mLockScreenBackground, 0);
        }
    }

    public void detach() {
        if (mSubjectHost == null) {
            return;
        }
        removeFromParent(mSubjectHost);
        removeFromParent(mLockScreenBackground);
    }

    public boolean isEnabled() {
        return mDWallpaperEnabled;
    }

    public void setOnEnabledChangedListener(Runnable listener) {
        mEnabledListener = listener;
    }

    private static void removeFromParent(View view) {
        if (view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
    }

    private void registerTunable() {
        if (mTunableRegistered) return;
        mTunableRegistered = true;
        mBroadcastDispatcher.registerReceiver(mWallpaperChangedReceiver,
                new IntentFilter(Intent.ACTION_WALLPAPER_CHANGED),
                mMainExecutor, UserHandle.ALL);
        mUserTracker.addCallback(mUserChangedCallback, mMainExecutor);
        mTunerService.addTunable(mTunable, WALLPAPER_DEPTH_KEY,
            WALLPAPER_DEPTH_ENABLED_KEY, WALLPAPER_DEPTH_OPACITY_KEY,
            WALLPAPER_DEPTH_BOTTOM_FADE_KEY, WALLPAPER_DEPTH_FADE_CURVE_KEY,
            WALLPAPER_DEPTH_BOTTOM_INSET_KEY, WALLPAPER_DEPTH_SPATIAL_KEY, NIGHTSTAND_KEY);
    }

    private final BroadcastReceiver mWallpaperChangedReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (mTunableRegistered) {
                requestLoad();
            }
        }
    };

    private final UserTracker.Callback mUserChangedCallback = new UserTracker.Callback() {
        @Override
        public void onUserChanged(int newUser, @NonNull Context userContext) {
            mBoundPath = null;
            mBoundWallpaperId = NO_ID;
            requestLoad();
        }
    };

    private void onLockscreenAmountChanged(float amount) {
        mLockscreenAmount = amount;
        updateDepthWallpaperVisibility();
    }

    private void onLockscreenChanged(boolean onLockscreen) {
        mOnLockscreen = onLockscreen;
        updateSpatialEffectActive();
    }

    private void onShadeExpansionChanged(float expansion) {
        boolean expanded = expansion > 0f;
        if (mShadeExpanded == expanded) {
            return;
        }
        mShadeExpanded = expanded;
        updateDepthWallpaperVisibility();
    }

    private void onInteractiveChanged(boolean interactive) {
        mInteractive = interactive;
        updateSpatialEffectActive();
    }

    private void onWallpaperZoomOutChanged(float zoomOut) {
        mWallpaperZoomScale = MathUtils.lerp(mMinZoomScale, mMaxZoomScale, 1f - zoomOut);
        applyWallpaperZoom();
    }

    private final TunerService.Tunable mTunable = new TunerService.Tunable() {
        @Override
        public void onTuningChanged(String key, String newValue) {
            switch (key) {
                case WALLPAPER_DEPTH_ENABLED_KEY:
                    boolean enabled = TunerService.parseIntegerSwitch(newValue, false);
                    boolean changed = enabled != mDWallpaperEnabled;
                    mDWallpaperEnabled = enabled;
                    requestLoad();
                    if (changed && mEnabledListener != null) {
                        mEnabledListener.run();
                    }
                    break;

                case WALLPAPER_DEPTH_KEY:
                    mWallpaperSubjectPath = newValue;
                    requestLoad();
                    break;

                case WALLPAPER_DEPTH_OPACITY_KEY:
                    int opacity = TunerService.parseInteger(newValue, 100);
                    mDWallOpacity = Math.round(opacity * 2.55f);
                    if (mLockScreenSubject.getBackground() != null) {
                        mLockScreenSubject.getBackground().setAlpha(mDWallOpacity);
                    }
                    break;

                case WALLPAPER_DEPTH_BOTTOM_FADE_KEY:
                    mBottomFadeDp = TunerService.parseInteger(
                            newValue, DEFAULT_BOTTOM_FADE_DP);
                    applyBottomFade();
                    break;

                case WALLPAPER_DEPTH_FADE_CURVE_KEY:
                    mFadeCurvePercent = TunerService.parseInteger(
                            newValue, DEFAULT_FADE_CURVE_PERCENT);
                    applyFadeCurve();
                    break;

                case WALLPAPER_DEPTH_BOTTOM_INSET_KEY:
                    mBottomInsetDp = TunerService.parseInteger(
                            newValue, DEFAULT_BOTTOM_INSET_DP);
                    applyBottomInset();
                    break;

                case WALLPAPER_DEPTH_SPATIAL_KEY:
                    mSpatialEffectEnabled =
                            TunerService.parseIntegerSwitch(newValue, false);
                    updateSpatialEffectActive();
                    break;

                case NIGHTSTAND_KEY:
                    mNightstand = TunerService.parseIntegerSwitch(newValue, false);
                    updateDepthWallpaperVisibility();
                    break;

                default:
                    break;
            }
        }
    };

    private void applyBottomFade() {
        if (mLockScreenSubject == null) {
            return;
        }
        Drawable background = mLockScreenSubject.getBackground();
        if (background instanceof FadeBottomDrawable) {
            ((FadeBottomDrawable) background)
                    .setFadeHeightPx(dpToPx(mBottomFadeDp));
        }
    }

    private void applyBottomInset() {
        if (mLockScreenSubject == null) {
            return;
        }
        Drawable background = mLockScreenSubject.getBackground();
        if (background instanceof FadeBottomDrawable) {
            ((FadeBottomDrawable) background)
                    .setBottomInsetPx(dpToPx(mBottomInsetDp));
        }
    }

    private void applyFadeCurve() {
        if (mLockScreenSubject == null) {
            return;
        }
        Drawable background = mLockScreenSubject.getBackground();
        if (background instanceof FadeBottomDrawable) {
            ((FadeBottomDrawable) background)
                    .setFadeCurveExponent(computeFadeCurveExponent());
        }
    }

    private void applyKeyguardDim() {
        Drawable subject = mLockScreenSubject.getBackground();
        if (subject == null) {
            return;
        }
        int alpha = MathUtils.constrain(
                Math.round(ScrimState.KEYGUARD.getBehindAlpha() * 255f), 0, 255);
        int color = ColorUtils.setAlphaComponent(ScrimState.KEYGUARD.getBehindTint(), alpha);
        if (subject == mDimmedSubject && color == mDimColor) {
            return;
        }
        subject.setColorFilter(alpha == 0 ? null
                : new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_ATOP));
        mDimmedSubject = subject;
        mDimColor = color;
    }

    private float computeFadeCurveExponent() {
        float percent = MathUtils.constrain(mFadeCurvePercent, 0, 100) / 100f;
        return 0.2f + percent * 0.8f;
    }

    private int dpToPx(int dp) {
        DisplayMetrics displayMetrics =
                mContext.getResources().getDisplayMetrics();
        return Math.round(dp * displayMetrics.density);
    }

    private void applyWallpaperZoom() {
        if (mSpatialEffectController == null) return;
        Rect bounds = mContext.getSystemService(WindowManager.class)
                .getMaximumWindowMetrics().getBounds();
        mSpatialEffectController.setWallpaperZoom(mWallpaperZoomScale / mMaxZoomScale,
                bounds.exactCenterX(), bounds.exactCenterY());
    }

    private boolean isDWallpaperEnabled() {
        return mDWallpaperEnabled
                && mWallpaperSubjectPath != null
                && !mWallpaperSubjectPath.isEmpty();
    }

    private boolean canShowDepthWallpaper() {
        return mSubjectHost != null
                && mSubjectHost.isAttachedToWindow()
                && isDWallpaperEnabled()
                && mWallpaperLoaded
                && mLockscreenAmount > 0f
                && !mShadeExpanded
                && !mNightstand
                && mContext.getResources().getConfiguration().orientation
                        != Configuration.ORIENTATION_LANDSCAPE;
    }

    private void updateDepthWallpaperVisibility() {
        if (mSubjectHost == null) {
            return;
        }
        boolean show = canShowDepthWallpaper();
        if (show) {
            applyKeyguardDim();
        }
        int visibility = show ? View.VISIBLE : View.GONE;
        mLockScreenSubject.setVisibility(visibility);
        mLockScreenBackground.setVisibility(visibility);
        mLockScreenBackground.setAlpha(mLockscreenAmount);
        updateSpatialEffectActive();
    }

    private void updateSpatialEffectActive() {
        if (mSpatialEffectController == null) {
            return;
        }

        boolean active = mSpatialEffectEnabled && mOnLockscreen && mInteractive
                && canShowDepthWallpaper();
        mSpatialEffectController.setActive(active);
    }

    private void requestLoad() {
        if (!mTunableRegistered || !isDWallpaperEnabled()) {
            releaseDepthWallpaper();
            return;
        }
        final int userId = mUserTracker.getUserId();
        if (userId != mLayersUserId) {
            releaseLayers();
        }
        final Point size = LockWallpaper.displaySize(mContext);
        final boolean rtl = LockWallpaper.isRtl();
        final boolean sameFrame = size.equals(mLayersSize) && rtl == mLayersRtl;
        final String path = mWallpaperSubjectPath;
        final int copyId = sameFrame && mCopy != null ? mCopyWallpaperId : NO_ID;
        final boolean keepSubject = sameFrame && mSubject != null && path.equals(mSubjectPath);
        final int boundId = path.equals(mBoundPath) ? mBoundWallpaperId : NO_ID;
        final int generation = ++mGeneration;
        mBgExecutor.execute(() -> {
            Layers layers = loadLayers(userId, size, path, boundId, copyId, keepSubject);
            mMainExecutor.execute(
                    () -> onLayersLoaded(generation, userId, size, rtl, path, layers));
        });
    }

    private Layers loadLayers(int userId, Point size, String path, int boundId, int copyId,
            boolean keepSubject) {
        Layers layers = new Layers();
        try {
            layers.wallpaperId = LockWallpaper.id(mContext, userId);
            layers.boundId = boundId == NO_ID ? layers.wallpaperId : boundId;
            if (layers.boundId != layers.wallpaperId) {
                return layers;
            }
            if (!keepSubject) {
                DepthCut cut = DepthSubject.decode(new File(path), size);
                if (cut == null) {
                    return layers;
                }
                layers.subject = cut.toHardware();
            }
            if (copyId != layers.wallpaperId) {
                layers.copy = LockWallpaper.decode(mContext, userId, size, true);
                if (layers.copy == null) {
                    layers.recycle();
                    return layers;
                }
            }
            layers.ready = true;
        } catch (Exception | OutOfMemoryError e) {
            layers.recycle();
        }
        return layers;
    }

    private void onLayersLoaded(int generation, int userId, Point size, boolean rtl,
            String path, Layers layers) {
        if (generation != mGeneration) {
            layers.recycle();
            return;
        }
        mBoundPath = path;
        mBoundWallpaperId = layers.boundId;
        if (!layers.ready) {
            releaseLayers();
            return;
        }
        if (layers.copy != null) {
            Bitmap old = mCopy;
            mCopy = layers.copy;
            mLockScreenBackground.setBackground(
                    new BitmapDrawable(mContext.getResources(), mCopy));
            if (old != null) {
                old.recycle();
            }
        }
        if (layers.subject != null) {
            DepthCut old = mSubject;
            mSubject = layers.subject;
            FadeBottomDrawable subject = new FadeBottomDrawable(mSubject.bitmap,
                    mSubject.bounds, mSubject.frame.x, mSubject.frame.y, 0);
            subject.setAlpha(mDWallOpacity);
            mLockScreenSubject.setBackground(subject);
            mDimmedSubject = null;
            applyBottomFade();
            applyFadeCurve();
            applyBottomInset();
            if (old != null) {
                old.recycle();
            }
        }
        mLayersUserId = userId;
        mLayersSize = size;
        mLayersRtl = rtl;
        mCopyWallpaperId = layers.wallpaperId;
        mSubjectPath = path;
        mWallpaperLoaded = true;
        updateDepthWallpaperVisibility();
    }

    private void releaseDepthWallpaper() {
        mGeneration++;
        releaseLayers();
    }

    private void releaseLayers() {
        mWallpaperLoaded = false;
        if (mSubjectHost != null) {
            mLockScreenSubject.setVisibility(View.GONE);
            mLockScreenSubject.setBackground(null);
            mLockScreenBackground.setVisibility(View.GONE);
            mLockScreenBackground.setBackground(null);
        }
        mDimmedSubject = null;
        if (mCopy != null) {
            mCopy.recycle();
            mCopy = null;
        }
        if (mSubject != null) {
            mSubject.recycle();
            mSubject = null;
        }
        mCopyWallpaperId = NO_ID;
        mSubjectPath = null;
        mLayersUserId = UserHandle.USER_NULL;
        mLayersSize = null;
        updateSpatialEffectActive();
    }

    private static final class Layers {
        int wallpaperId = NO_ID;
        int boundId = NO_ID;
        Bitmap copy;
        DepthCut subject;
        boolean ready;

        void recycle() {
            if (copy != null) {
                copy.recycle();
                copy = null;
            }
            if (subject != null) {
                subject.recycle();
                subject = null;
            }
            ready = false;
        }
    }

    private void onDetachedFromWindow() {
        releaseDepthWallpaper();
        mBroadcastDispatcher.unregisterReceiver(mWallpaperChangedReceiver);
        mUserTracker.removeCallback(mUserChangedCallback);
        mTunerService.removeTunable(mTunable);
        mTunableRegistered = false;
        mSpatialEffectController.destroy();
    }
}
