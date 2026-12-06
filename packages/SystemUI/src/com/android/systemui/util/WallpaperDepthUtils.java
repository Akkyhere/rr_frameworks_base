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

import android.animation.ValueAnimator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.UserHandle;
import android.util.MathUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;

import com.android.systemui.broadcast.BroadcastDispatcher;
import com.android.systemui.dagger.SysUISingleton;
import com.android.systemui.dagger.qualifiers.LongRunning;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.keyguard.domain.interactor.KeyguardTransitionInteractor;
import com.android.systemui.keyguard.shared.model.Edge;
import com.android.systemui.keyguard.shared.model.KeyguardState;
import com.android.systemui.keyguard.shared.model.TransitionState;
import com.android.systemui.keyguard.shared.model.TransitionStep;
import com.android.systemui.power.domain.interactor.PowerInteractor;
import com.android.systemui.res.R;
import com.android.systemui.rr.depth.DepthClockPlane;
import com.android.systemui.rr.depth.DepthCut;
import com.android.systemui.rr.depth.DepthSettings;
import com.android.systemui.rr.depth.DepthSubjectStore;
import com.android.systemui.rr.depth.DepthTransitions;
import com.android.systemui.rr.depth.LockWallpaper;
import com.android.systemui.rr.depth.render.DepthMotion;
import com.android.systemui.rr.nightstand.NightstandController;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.shade.domain.interactor.ShadeInteractor;
import com.android.systemui.statusbar.phone.ScrimState;
import com.android.systemui.statusbar.policy.BatteryController;
import com.android.systemui.tuner.TunerService;
import com.android.systemui.util.kotlin.JavaAdapterKt;

import java.util.Objects;
import java.util.concurrent.Executor;

import javax.inject.Inject;

@SysUISingleton
public class WallpaperDepthUtils {

    private static final String ENABLED_KEY = "system:" + DepthSettings.ENABLED;
    private static final String SUBJECT_ID_KEY = "system:" + DepthSettings.SUBJECT_ID;
    private static final String OPACITY_KEY = "system:" + DepthSettings.OPACITY;
    private static final String FADE_KEY = "system:" + DepthSettings.FADE;
    private static final String PARALLAX_KEY = "system:" + DepthSettings.PARALLAX;
    private static final String UNLOCK_LIFT_KEY = "system:" + DepthSettings.UNLOCK_LIFT;
    private static final String NIGHTSTAND_KEY = "system:" + NightstandController.KEY_ACTIVE;

    private static final int NO_ID = Integer.MIN_VALUE;

    private FrameLayout mSubjectHost;
    private FrameLayout mLockScreenBackground;
    private FrameLayout mSubjectLift;
    private FrameLayout mLockScreenSubject;
    private SpatialEffectController mSpatialEffectController;
    private final DepthClockPlane mClockPlane = new DepthClockPlane();

    private final Context mContext;
    private final TunerService mTunerService;
    private final BroadcastDispatcher mBroadcastDispatcher;
    private final UserTracker mUserTracker;
    private final KeyguardTransitionInteractor mTransitionInteractor;
    private final ShadeInteractor mShadeInteractor;
    private final PowerInteractor mPowerInteractor;
    private final WallpaperController mWallpaperController;
    private final BatteryController mBatteryController;
    private final Executor mMainExecutor;
    private final Executor mBgExecutor;
    private final float mMinZoomScale;
    private final float mMaxZoomScale;
    private float mWallpaperZoomScale;
    private boolean mTunableRegistered;
    private Runnable mEnabledListener;
    private final Rect mClip = new Rect();
    private final int[] mParentLocation = new int[2];

    private boolean mDWallpaperEnabled;
    private int mParallax = DepthSettings.DEFAULT_PARALLAX;
    private int mDWallOpacity = 255;
    private int mFade = DepthSettings.DEFAULT_FADE;
    private String mSubjectToken;
    private float mLockscreenAmount;
    private float mAodAmount;
    private boolean mOnLockscreen;
    private float mShadeExpansion;
    private boolean mUnlockLift = DepthSettings.DEFAULT_UNLOCK_LIFT != 0;
    private boolean mUnlocking;
    private float mUnlockProgress;
    private float mLiftScale = 1f;
    private boolean mInteractive;
    private boolean mNightstand;
    private boolean mPowerSave;
    private boolean mAnimatorsEnabled = true;
    private boolean mWaking;
    private boolean mWakeFromAod;
    private float mWakeProgress = 1f;
    private float mLayerScale = 1f;
    private float mCopyBlurPx;
    private Drawable mDimmedSubject;
    private int mDimColor;
    private float mDimAlpha;
    private float mSubjectLuma = 1f;
    private final ColorMatrix mColorMatrix = new ColorMatrix();
    private boolean mWallpaperLoaded = false;

    private int mGeneration;
    private int mLayersUserId = UserHandle.USER_NULL;
    private Point mLayersSize;
    private boolean mLayersRtl;
    private Bitmap mCopy;
    private int mCopyWallpaperId = NO_ID;
    private DepthCut mSubject;
    private String mLoadedSubjectToken;

    @Inject
    public WallpaperDepthUtils(Context context, TunerService tunerService,
            BroadcastDispatcher broadcastDispatcher, UserTracker userTracker,
            KeyguardTransitionInteractor transitionInteractor, ShadeInteractor shadeInteractor,
            PowerInteractor powerInteractor, WallpaperController wallpaperController,
            BatteryController batteryController,
            @Main Executor mainExecutor, @LongRunning Executor bgExecutor) {
        mContext = context.getApplicationContext();
        mTunerService = tunerService;
        mBroadcastDispatcher = broadcastDispatcher;
        mUserTracker = userTracker;
        mTransitionInteractor = transitionInteractor;
        mShadeInteractor = shadeInteractor;
        mPowerInteractor = powerInteractor;
        mWallpaperController = wallpaperController;
        mBatteryController = batteryController;
        mMainExecutor = mainExecutor;
        mBgExecutor = bgExecutor;
        mMinZoomScale = mContext.getResources().getFloat(
                com.android.internal.R.dimen.config_wallpaperMinScale);
        mMaxZoomScale = LockWallpaper.restingZoom(mContext);
        mWallpaperZoomScale = mMaxZoomScale;
    }

    private void createViews(Context context) {
        mSpatialEffectController = new SpatialEffectController(mContext, mClockPlane::setTilt);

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
                mClockPlane.refresh();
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
        mSubjectLift = new FrameLayout(context);
        mSubjectLift.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        mSubjectLift.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mSubjectLift.addView(mLockScreenSubject);
        mSubjectHost.addView(mSubjectLift);

        JavaAdapterKt.collectFlow(mSubjectHost,
                mTransitionInteractor.transitionValue(KeyguardState.LOCKSCREEN),
                this::onLockscreenAmountChanged);
        JavaAdapterKt.collectFlow(mSubjectHost,
                mTransitionInteractor.transitionValue(KeyguardState.AOD),
                this::onAodAmountChanged);
        JavaAdapterKt.collectFlow(mSubjectHost,
                mTransitionInteractor.isFinishedIn(KeyguardState.LOCKSCREEN),
                this::onLockscreenChanged);
        JavaAdapterKt.collectFlow(mSubjectHost, mTransitionInteractor.transition(
                Edge.create(KeyguardState.AOD, KeyguardState.LOCKSCREEN)), this::onWakeStep);
        JavaAdapterKt.collectFlow(mSubjectHost, mTransitionInteractor.transition(
                Edge.create(KeyguardState.DOZING, KeyguardState.LOCKSCREEN)), this::onWakeStep);
        JavaAdapterKt.collectFlow(mSubjectHost, mTransitionInteractor.transition(
                Edge.create(KeyguardState.LOCKSCREEN, KeyguardState.GONE)), this::onUnlockStep);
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
        mClockPlane.attach(root);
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
        mClockPlane.detach();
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
        mBatteryController.addCallback(mBatteryCallback);
        mPowerSave = mBatteryController.isPowerSave();
        ValueAnimator.registerDurationScaleChangeListener(mDurationScaleListener);
        mAnimatorsEnabled = ValueAnimator.areAnimatorsEnabled();
        mTunerService.addTunable(mTunable, ENABLED_KEY, SUBJECT_ID_KEY, OPACITY_KEY, FADE_KEY,
                PARALLAX_KEY, UNLOCK_LIFT_KEY, NIGHTSTAND_KEY);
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
            requestLoad();
        }
    };

    private final BatteryController.BatteryStateChangeCallback mBatteryCallback =
            new BatteryController.BatteryStateChangeCallback() {
                @Override
                public void onPowerSaveChanged(boolean isPowerSave) {
                    mPowerSave = isPowerSave;
                    updateSpatialEffectActive();
                }
            };

    private final ValueAnimator.DurationScaleChangeListener mDurationScaleListener = scale -> {
        mAnimatorsEnabled = scale != 0f;
        updateSpatialEffectActive();
    };

    private void onLockscreenAmountChanged(float amount) {
        mLockscreenAmount = amount;
        updateDepthWallpaperVisibility();
    }

    private void onAodAmountChanged(float amount) {
        mAodAmount = amount;
        updateDepthWallpaperVisibility();
    }

    private void onWakeStep(TransitionStep step) {
        TransitionState state = step.getTransitionState();
        if (state == TransitionState.STARTED) {
            mWakeFromAod = step.getFrom() == KeyguardState.AOD;
        }
        mWaking = state == TransitionState.STARTED || state == TransitionState.RUNNING;
        mWakeProgress = mWaking ? step.getValue() : 1f;
        updateDepthWallpaperVisibility();
    }

    private void onUnlockStep(TransitionStep step) {
        TransitionState state = step.getTransitionState();
        mUnlocking = state == TransitionState.STARTED || state == TransitionState.RUNNING;
        mUnlockProgress = mUnlocking ? step.getValue() : 0f;
        updateDepthWallpaperVisibility();
    }

    private void onLockscreenChanged(boolean onLockscreen) {
        mOnLockscreen = onLockscreen;
        updateSpatialEffectActive();
    }

    private void onShadeExpansionChanged(float expansion) {
        if (mShadeExpansion == expansion) {
            return;
        }
        mShadeExpansion = expansion;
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
                case ENABLED_KEY:
                    boolean enabled = TunerService.parseIntegerSwitch(newValue,
                            DepthSettings.DEFAULT_ENABLED != 0);
                    boolean changed = enabled != mDWallpaperEnabled;
                    mDWallpaperEnabled = enabled;
                    requestLoad();
                    if (changed && mEnabledListener != null) {
                        mEnabledListener.run();
                    }
                    break;

                case SUBJECT_ID_KEY:
                    mSubjectToken = newValue;
                    requestLoad();
                    break;

                case OPACITY_KEY:
                    int opacity = MathUtils.constrain(
                            TunerService.parseInteger(newValue, DepthSettings.DEFAULT_OPACITY),
                            0, 100);
                    mDWallOpacity = Math.round(opacity * 2.55f);
                    if (mLockScreenSubject.getBackground() != null) {
                        mLockScreenSubject.getBackground().setAlpha(mDWallOpacity);
                    }
                    break;

                case FADE_KEY:
                    mFade = MathUtils.constrain(
                            TunerService.parseInteger(newValue, DepthSettings.DEFAULT_FADE),
                            0, 100);
                    applyFade();
                    break;

                case PARALLAX_KEY:
                    mParallax = MathUtils.constrain(
                            TunerService.parseInteger(newValue, DepthSettings.DEFAULT_PARALLAX),
                            DepthSettings.PARALLAX_OFF, DepthSettings.PARALLAX_STRONG);
                    mSpatialEffectController.setMaxOffset(DepthSettings.parallaxDp(mParallax)
                            * mContext.getResources().getDisplayMetrics().density);
                    updateSpatialEffectActive();
                    break;

                case UNLOCK_LIFT_KEY:
                    mUnlockLift = TunerService.parseIntegerSwitch(newValue,
                            DepthSettings.DEFAULT_UNLOCK_LIFT != 0);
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

    private void applyFade() {
        if (mLockScreenSubject == null
                || !(mLockScreenSubject.getBackground() instanceof FadeBottomDrawable)) {
            return;
        }
        FadeBottomDrawable subject = (FadeBottomDrawable) mLockScreenSubject.getBackground();
        int height = LockWallpaper.displaySize(mContext).y;
        subject.setFadeCurveExponent(1f);
        subject.setFadeHeightPx(DepthSettings.fadeHeightPx(mFade, height));
        subject.setBottomInsetPx(DepthSettings.fadeInsetPx(mFade, height));
    }

    private void applySubjectFilter(float luma) {
        Drawable subject = mLockScreenSubject.getBackground();
        if (subject == null) {
            return;
        }
        float dim = MathUtils.constrain(ScrimState.KEYGUARD.getBehindAlpha(), 0f, 1f);
        int tint = ScrimState.KEYGUARD.getBehindTint();
        if (subject == mDimmedSubject && tint == mDimColor && dim == mDimAlpha
                && luma == mSubjectLuma) {
            return;
        }
        mDimmedSubject = subject;
        mDimColor = tint;
        mDimAlpha = dim;
        mSubjectLuma = luma;
        float keep = luma * (1f - dim);
        if (keep == 1f) {
            subject.setColorFilter(null);
            return;
        }
        mColorMatrix.set(new float[] {
                keep, 0f, 0f, 0f, Color.red(tint) * dim,
                0f, keep, 0f, 0f, Color.green(tint) * dim,
                0f, 0f, keep, 0f, Color.blue(tint) * dim,
                0f, 0f, 0f, 1f, 0f,
        });
        subject.setColorFilter(new ColorMatrixColorFilter(mColorMatrix));
    }

    private void applyCopyBlur(float px) {
        if (px < 0.5f) {
            px = 0f;
        }
        if (px == mCopyBlurPx) {
            return;
        }
        mCopyBlurPx = px;
        mLockScreenBackground.setRenderEffect(px == 0f ? null
                : RenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP));
    }

    private void applyWallpaperZoom() {
        if (mSubjectHost == null) return;
        Rect bounds = mContext.getSystemService(WindowManager.class)
                .getMaximumWindowMetrics().getBounds();
        float scale = mWallpaperZoomScale / mMaxZoomScale * mLayerScale;
        applyLayerScale(mLockScreenBackground, (View) mLockScreenBackground.getParent(), scale,
                bounds.exactCenterX(), bounds.exactCenterY());
        applyLayerScale(mLockScreenSubject, mSubjectHost, scale, bounds.exactCenterX(),
                bounds.exactCenterY());
    }

    private void applyLift(float scale) {
        if (scale == mLiftScale) {
            return;
        }
        mLiftScale = scale;
        float pivotX = mSubjectHost.getWidth() / 2f;
        float pivotY = mSubjectHost.getHeight() / 2f;
        if (mSubject != null && scale != 1f) {
            mSubjectHost.getLocationOnScreen(mParentLocation);
            pivotX = mSubject.bounds.exactCenterX() - mParentLocation[0];
            pivotY = mSubject.bounds.exactCenterY() - mParentLocation[1];
        }
        applyLayerScale(mSubjectLift, null, scale, pivotX, pivotY);
    }

    private void applyLayerScale(View view, View reference, float scale, float pivotX,
            float pivotY) {
        if (reference != null) {
            reference.getLocationOnScreen(mParentLocation);
            pivotX -= mParentLocation[0] + view.getLeft();
            pivotY -= mParentLocation[1] + view.getTop();
        }
        view.setPivotX(pivotX);
        view.setPivotY(pivotY);
        view.setScaleX(scale);
        view.setScaleY(scale);
    }

    private boolean isDWallpaperEnabled() {
        return mDWallpaperEnabled;
    }

    private boolean isDepthActive() {
        return mSubjectHost != null
                && mSubjectHost.isAttachedToWindow()
                && isDWallpaperEnabled()
                && mWallpaperLoaded
                && !mNightstand
                && mContext.getResources().getConfiguration().orientation
                        != Configuration.ORIENTATION_LANDSCAPE;
    }

    private boolean canShowDepthWallpaper() {
        return isDepthActive() && mLockscreenAmount > 0f && mShadeExpansion <= 0f;
    }

    private boolean canShowSubject() {
        return isDepthActive() && mLockscreenAmount > 0f
                && mShadeExpansion < DepthMotion.SHADE_GONE;
    }

    private void updateDepthWallpaperVisibility() {
        if (mSubjectHost == null) {
            return;
        }
        boolean show = canShowDepthWallpaper();
        boolean showSubject = canShowSubject();
        boolean waking = showSubject && mWaking;
        boolean reduced = !mAnimatorsEnabled;
        float t = mWakeProgress;
        float density = mContext.getResources().getDisplayMetrics().density;
        if (showSubject) {
            applySubjectFilter(waking ? DepthMotion.wakeLuma(t, reduced) : 1f);
        }
        mLockScreenSubject.setVisibility(showSubject ? View.VISIBLE : View.GONE);
        mLockScreenBackground.setVisibility(show ? View.VISIBLE : View.GONE);
        mLockScreenBackground.setAlpha(waking
                ? DepthMotion.wakeCopyAlpha(t, mWakeFromAod, reduced) : mLockscreenAmount);
        float subjectAlpha = waking ? DepthMotion.wakeSubjectAlpha(t, mWakeFromAod, reduced) : 1f;
        float liftScale = 1f;
        if (mUnlocking && showSubject) {
            if (mUnlockLift && !reduced) {
                float ms = mUnlockProgress * DepthTransitions.unlockMs();
                liftScale = DepthMotion.liftScale(ms);
                subjectAlpha *= DepthMotion.liftAlpha(ms);
            } else {
                subjectAlpha *= mLockscreenAmount;
            }
        }
        subjectAlpha *= DepthMotion.shadeSubjectAlpha(mShadeExpansion);
        mLockScreenSubject.setAlpha(subjectAlpha);
        applyLift(liftScale);
        applyCopyBlur(waking ? DepthMotion.wakeBlurDp(t, reduced) * density : 0f);
        float layerScale = waking ? DepthMotion.wakeScale(t, reduced) : 1f;
        if (layerScale != mLayerScale) {
            mLayerScale = layerScale;
            applyWallpaperZoom();
        }
        float riseDp = 0f;
        if (isDepthActive() && !reduced) {
            riseDp = mWaking ? DepthMotion.wakeRiseDp(t, false)
                    : DepthMotion.WAKE_RISE_DP * mAodAmount;
        }
        mClockPlane.setRise(riseDp * density);
        updateSpatialEffectActive();
    }

    private void updateSpatialEffectActive() {
        if (mSpatialEffectController == null) {
            return;
        }

        boolean active = mParallax != DepthSettings.PARALLAX_OFF && mOnLockscreen && mInteractive
                && !mPowerSave && mAnimatorsEnabled && canShowDepthWallpaper();
        mSpatialEffectController.setActive(active,
                mInteractive && mAnimatorsEnabled && mLockscreenAmount > 0f);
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
        final String token = mSubjectToken;
        final int copyId = sameFrame && mCopy != null ? mCopyWallpaperId : NO_ID;
        final boolean keepSubject = sameFrame && mSubject != null
                && Objects.equals(token, mLoadedSubjectToken);
        final int generation = ++mGeneration;
        mBgExecutor.execute(() -> {
            Layers layers = loadLayers(userId, size, copyId, keepSubject);
            mMainExecutor.execute(
                    () -> onLayersLoaded(generation, userId, size, rtl, token, layers));
        });
    }

    private Layers loadLayers(int userId, Point size, int copyId, boolean keepSubject) {
        Layers layers = new Layers();
        try {
            layers.wallpaperId = LockWallpaper.id(mContext, userId);
            DepthSubjectStore.Meta meta = DepthSubjectStore.meta(mContext, userId);
            if (meta == null || DepthSubjectStore.isStale(meta, layers.wallpaperId, size)) {
                return layers;
            }
            if (!keepSubject) {
                DepthCut cut = DepthSubjectStore.load(mContext, userId, meta, size);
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
            String token, Layers layers) {
        if (generation != mGeneration) {
            layers.recycle();
            return;
        }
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
            applyFade();
            if (old != null) {
                old.recycle();
            }
        }
        mLayersUserId = userId;
        mLayersSize = size;
        mLayersRtl = rtl;
        mCopyWallpaperId = layers.wallpaperId;
        mLoadedSubjectToken = token;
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
        mLoadedSubjectToken = null;
        mLayersUserId = UserHandle.USER_NULL;
        mLayersSize = null;
        updateSpatialEffectActive();
    }

    private static final class Layers {
        int wallpaperId = NO_ID;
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
        mWaking = false;
        mWakeProgress = 1f;
        releaseDepthWallpaper();
        mBroadcastDispatcher.unregisterReceiver(mWallpaperChangedReceiver);
        mUserTracker.removeCallback(mUserChangedCallback);
        mBatteryController.removeCallback(mBatteryCallback);
        ValueAnimator.unregisterDurationScaleChangeListener(mDurationScaleListener);
        mTunerService.removeTunable(mTunable);
        mTunableRegistered = false;
        mSpatialEffectController.destroy();
    }
}
