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
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Point;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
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
import com.android.systemui.doze.util.BurnInHelperKt;
import com.android.systemui.keyguard.domain.interactor.KeyguardClockInteractor;
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor;
import com.android.systemui.keyguard.domain.interactor.KeyguardTransitionInteractor;
import com.android.systemui.keyguard.shared.model.ClockSize;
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
import com.android.systemui.rr.depth.render.DepthClockAdjust;
import com.android.systemui.rr.depth.render.DepthClockFace;
import com.android.systemui.rr.depth.render.DepthClockView;
import com.android.systemui.rr.depth.render.DepthEdge;
import com.android.systemui.rr.depth.render.DepthMotion;
import com.android.systemui.rr.depth.render.DepthSweepDrawable;
import com.android.systemui.rr.nightstand.NightstandController;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.shade.domain.interactor.ShadeInteractor;
import com.android.systemui.statusbar.phone.ScrimState;
import com.android.systemui.statusbar.policy.BatteryController;
import com.android.systemui.tuner.TunerService;
import com.android.systemui.util.kotlin.JavaAdapterKt;

import dagger.Lazy;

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
    private static final String AOD_REVEAL_KEY = "system:" + DepthSettings.AOD_REVEAL;
    private static final String AOD_FULLSCREEN_KEY = "system:" + DepthSettings.AOD_FULLSCREEN;
    private static final String FRAMING_KEY = "system:" + DepthSettings.FRAMING;
    private static final String CLOCK_SIZE_KEY = "system:" + DepthSettings.CLOCK_SIZE;
    private static final String CLOCK_X_KEY = "system:" + DepthSettings.CLOCK_X;
    private static final String CLOCK_Y_KEY = "system:" + DepthSettings.CLOCK_Y;
    private static final String NIGHTSTAND_KEY = "system:" + NightstandController.KEY_ACTIVE;

    private static final int NO_ID = Integer.MIN_VALUE;

    public static final float SUBJECT_ELEVATION = 1.5f;
    public static final float SUBJECT_IN_FRONT_ELEVATION = 0f;
    public static final float CLOCK_ELEVATION = 1f;
    public static final float DATE_ELEVATION = 2f;

    private ConstraintLayout mRoot;
    private View mIcons;
    private FrameLayout mSubjectHost;
    private FrameLayout mLockScreenBackground;
    private FrameLayout mSubjectLift;
    private FrameLayout mLockScreenSubject;
    private View mSubjectEdge;
    private View mSubjectSweep;
    private DepthClockView mDepthClock;
    private DepthClockView mDepthDate;
    private SpatialEffectController mSpatialEffectController;
    private final DepthClockPlane mClockPlane = new DepthClockPlane();

    private final Context mContext;
    private final TunerService mTunerService;
    private final BroadcastDispatcher mBroadcastDispatcher;
    private final UserTracker mUserTracker;
    private final KeyguardTransitionInteractor mTransitionInteractor;
    private final KeyguardInteractor mKeyguardInteractor;
    private final Lazy<KeyguardClockInteractor> mClockInteractor;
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
    private boolean mWakeFromInk;
    private boolean mAodReveal = DepthSettings.DEFAULT_AOD_REVEAL != 0;
    private boolean mAodFullscreen = DepthSettings.DEFAULT_AOD_FULLSCREEN != 0;
    private boolean mWakeFromFull;
    private int mFraming = DepthSettings.DEFAULT_FRAMING;
    private boolean mSmallClock;
    private int mClockSize = DepthClockAdjust.DEFAULT_SIZE;
    private int mClockX;
    private int mClockY;
    private boolean mSubjectReady;
    private boolean mKeyguardGone;
    private boolean mAsleep;
    private boolean mResident = true;
    private int mAccent;
    private float mBurnInX;
    private float mBurnInY;
    private float mWakeProgress = 1f;
    private float mLayerScale = 1f;
    private float mCopyBlurPx;
    private Drawable mFilteredCopy;
    private float mCopyLuma = 1f;
    private float mCopySaturation = 1f;
    private Drawable mDimmedSubject;
    private int mDimColor;
    private float mDimAlpha;
    private float mSubjectLuma = 1f;
    private float mSubjectSaturation = 1f;
    private final ColorMatrix mColorMatrix = new ColorMatrix();
    private boolean mWallpaperLoaded = false;

    private volatile int mGeneration;
    private int mLayersUserId = UserHandle.USER_NULL;
    private Point mLayersSize;
    private boolean mLayersRtl;
    private Bitmap mCopy;
    private int mCopyWallpaperId = NO_ID;
    private DepthCut mSubject;
    private DepthEdge mEdge;
    private String mLoadedSubjectToken;

    @Inject
    public WallpaperDepthUtils(Context context, TunerService tunerService,
            BroadcastDispatcher broadcastDispatcher, UserTracker userTracker,
            KeyguardTransitionInteractor transitionInteractor,
            KeyguardInteractor keyguardInteractor,
            Lazy<KeyguardClockInteractor> clockInteractor, ShadeInteractor shadeInteractor,
            PowerInteractor powerInteractor, WallpaperController wallpaperController,
            BatteryController batteryController,
            @Main Executor mainExecutor, @LongRunning Executor bgExecutor) {
        mContext = context.getApplicationContext();
        mTunerService = tunerService;
        mBroadcastDispatcher = broadcastDispatcher;
        mUserTracker = userTracker;
        mTransitionInteractor = transitionInteractor;
        mKeyguardInteractor = keyguardInteractor;
        mClockInteractor = clockInteractor;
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

        mSubjectEdge = new View(context);
        mSubjectEdge.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        mSubjectEdge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mSubjectEdge.setVisibility(View.GONE);
        mLockScreenSubject.addView(mSubjectEdge);
        mSubjectSweep = new View(context);
        mSubjectSweep.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        mSubjectSweep.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mSubjectSweep.setVisibility(View.GONE);
        mLockScreenSubject.addView(mSubjectSweep);
        mAccent = context.getColor(android.R.color.system_accent1_400);

        mDepthClock = createClockView(context, R.id.rr_depth_clock,
                DepthClockFace.PART_TIME | DepthClockFace.PART_FRAME, CLOCK_ELEVATION);
        mDepthDate = createClockView(context, R.id.rr_depth_date, DepthClockFace.PART_DATE,
                DATE_ELEVATION);
        mClockPlane.setOwnViews(mDepthClock, mDepthDate);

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
                mDepthClock.setTopInset(statusBar);
                mDepthDate.setTopInset(statusBar);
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
                int accent = getContext().getColor(android.R.color.system_accent1_400);
                if (accent != mAccent) {
                    mAccent = accent;
                    applyEdgeTint();
                    mDepthClock.setAccent(accent);
                    mDepthDate.setAccent(accent);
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
        JavaAdapterKt.collectFlow(mSubjectHost, mKeyguardInteractor.getDozeTimeTick(),
                this::onDozeTimeTick);
        JavaAdapterKt.collectFlow(mSubjectHost, mClockInteractor.get().getClockSize(),
                this::onClockSizeChanged);
        JavaAdapterKt.collectFlow(mSubjectHost, mShadeInteractor.getAnyExpansion(),
                this::onShadeExpansionChanged);
        JavaAdapterKt.collectFlow(mSubjectHost, mPowerInteractor.isInteractive(),
                this::onInteractiveChanged);
        JavaAdapterKt.collectFlow(mSubjectHost,
                DepthTransitions.keyguardGone(mTransitionInteractor), this::onKeyguardGoneChanged);
        JavaAdapterKt.collectFlow(mSubjectHost, mPowerInteractor.isAsleep(),
                this::onAsleepChanged);
        JavaAdapterKt.collectFlow(mSubjectHost, mWallpaperController.getZoomOut(),
                this::onWallpaperZoomOutChanged);
    }

    private DepthClockView createClockView(Context context, int id, int parts,
            float elevation) {
        DepthClockView view = new DepthClockView(context);
        view.setId(id);
        view.setParts(parts);
        view.setAccent(mAccent);
        view.setClickable(false);
        view.setFocusable(false);
        view.setElevation(elevation);
        view.setOutlineProvider(null);
        ConstraintLayout.LayoutParams params = new ConstraintLayout.LayoutParams(0, 0);
        params.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        params.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        params.topToTop = ConstraintLayout.LayoutParams.PARENT_ID;
        params.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID;
        view.setLayoutParams(params);
        return view;
    }

    public void attach(ConstraintLayout root) {
        if (mSubjectHost == null) {
            createViews(root.getContext());
        }
        if (mSubjectHost.getParent() != root) {
            removeFromParent(mSubjectHost);
            root.addView(mSubjectHost, new ConstraintLayout.LayoutParams(0, 0));
        }
        if (mRoot != root) {
            removeFromParent(mDepthClock);
            removeFromParent(mDepthDate);
        }
        mRoot = root;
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
        removeFromParent(mDepthClock);
        removeFromParent(mDepthDate);
        mRoot = null;
        removeFromParent(mSubjectHost);
        removeFromParent(mLockScreenBackground);
    }

    public boolean isEnabled() {
        return mDWallpaperEnabled;
    }

    public float getSubjectElevation() {
        return isDepthReady() && !mSmallClock && mFraming == DepthClockFace.FRAMING_IN_FRONT
                ? SUBJECT_IN_FRONT_ELEVATION : SUBJECT_ELEVATION;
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
                PARALLAX_KEY, UNLOCK_LIFT_KEY, AOD_REVEAL_KEY, AOD_FULLSCREEN_KEY, FRAMING_KEY,
                CLOCK_SIZE_KEY, CLOCK_X_KEY, CLOCK_Y_KEY, NIGHTSTAND_KEY);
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
            mWakeFromInk = step.getFrom() == KeyguardState.AOD && mAodReveal;
            mWakeFromFull = step.getFrom() == KeyguardState.AOD && mAodFullscreen;
        }
        mWaking = state == TransitionState.STARTED || state == TransitionState.RUNNING;
        mWakeProgress = mWaking ? step.getValue() : 1f;
        updateDepthWallpaperVisibility();
    }

    private void onDozeTimeTick(Long tick) {
        if (mAodAmount <= 0f) {
            return;
        }
        int amplitude = Math.round(DepthMotion.BURN_IN_DP
                * mContext.getResources().getDisplayMetrics().density);
        mBurnInX = BurnInHelperKt.getBurnInOffset(amplitude * 2, true) - amplitude;
        mBurnInY = BurnInHelperKt.getBurnInOffset(amplitude * 2, false) - amplitude;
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

    private void onKeyguardGoneChanged(boolean gone) {
        mKeyguardGone = gone;
        updateResidency();
    }

    private void onAsleepChanged(boolean asleep) {
        mAsleep = asleep;
        updateResidency();
    }

    private void updateResidency() {
        boolean resident = mAsleep || !mKeyguardGone;
        if (resident == mResident) {
            return;
        }
        mResident = resident;
        if (mTunableRegistered) {
            requestLoad();
        }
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
                    updateDepthWallpaperVisibility();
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

                case AOD_REVEAL_KEY:
                    mAodReveal = TunerService.parseIntegerSwitch(newValue,
                            DepthSettings.DEFAULT_AOD_REVEAL != 0);
                    updateDepthWallpaperVisibility();
                    break;

                case AOD_FULLSCREEN_KEY:
                    mAodFullscreen = TunerService.parseIntegerSwitch(newValue,
                            DepthSettings.DEFAULT_AOD_FULLSCREEN != 0);
                    updateDepthWallpaperVisibility();
                    break;

                case FRAMING_KEY:
                    mFraming = MathUtils.constrain(
                            TunerService.parseInteger(newValue, DepthSettings.DEFAULT_FRAMING),
                            DepthClockFace.FRAMING_BEHIND, DepthClockFace.FRAMING_IN_FRONT);
                    updateDepthWallpaperVisibility();
                    break;

                case CLOCK_SIZE_KEY:
                    mClockSize = DepthClockAdjust.clampSize(TunerService.parseInteger(newValue,
                            DepthClockAdjust.DEFAULT_SIZE));
                    applyFraming();
                    break;

                case CLOCK_X_KEY:
                    mClockX = DepthClockAdjust.clampX(TunerService.parseInteger(newValue, 0));
                    applyFraming();
                    break;

                case CLOCK_Y_KEY:
                    mClockY = DepthClockAdjust.clampY(TunerService.parseInteger(newValue, 0));
                    applyFraming();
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
        if (mLockScreenSubject == null) {
            return;
        }
        applyFade(mLockScreenSubject.getBackground());
        applyFade(mSubjectEdge.getBackground());
        if (mSubjectSweep.getBackground() instanceof DepthSweepDrawable) {
            int height = LockWallpaper.displaySize(mContext).y;
            ((DepthSweepDrawable) mSubjectSweep.getBackground()).setFade(
                    DepthSettings.fadeHeightPx(mFade, height),
                    DepthSettings.fadeInsetPx(mFade, height));
        }
    }

    private void applyFade(Drawable drawable) {
        if (!(drawable instanceof FadeBottomDrawable)) {
            return;
        }
        FadeBottomDrawable fade = (FadeBottomDrawable) drawable;
        int height = LockWallpaper.displaySize(mContext).y;
        fade.setFadeCurveExponent(1f);
        fade.setFadeHeightPx(DepthSettings.fadeHeightPx(mFade, height));
        fade.setBottomInsetPx(DepthSettings.fadeInsetPx(mFade, height));
    }

    private void applyEdgeTint() {
        Drawable edge = mSubjectEdge != null ? mSubjectEdge.getBackground() : null;
        if (edge != null) {
            edge.setColorFilter(new PorterDuffColorFilter(mAccent, PorterDuff.Mode.SRC_IN));
        }
        if (mSubjectSweep != null
                && mSubjectSweep.getBackground() instanceof DepthSweepDrawable) {
            ((DepthSweepDrawable) mSubjectSweep.getBackground()).setColor(mAccent);
        }
    }

    private void applySubjectFilter(float luma, float saturation, float dimAmount) {
        Drawable subject = mLockScreenSubject.getBackground();
        if (subject == null) {
            return;
        }
        float dim = MathUtils.constrain(ScrimState.KEYGUARD.getBehindAlpha(), 0f, 1f)
                * dimAmount;
        int tint = ScrimState.KEYGUARD.getBehindTint();
        if (subject == mDimmedSubject && tint == mDimColor && dim == mDimAlpha
                && luma == mSubjectLuma && saturation == mSubjectSaturation) {
            return;
        }
        mDimmedSubject = subject;
        mDimColor = tint;
        mDimAlpha = dim;
        mSubjectLuma = luma;
        mSubjectSaturation = saturation;
        subject.setColorFilter(
                DepthMotion.subjectMatrix(mColorMatrix, luma, saturation, tint, dim)
                        ? new ColorMatrixColorFilter(mColorMatrix) : null);
    }

    private void applyCopyFilter(float luma, float saturation) {
        Drawable copy = mLockScreenBackground.getBackground();
        if (copy == null || (copy == mFilteredCopy && luma == mCopyLuma
                && saturation == mCopySaturation)) {
            return;
        }
        mFilteredCopy = copy;
        mCopyLuma = luma;
        mCopySaturation = saturation;
        copy.setColorFilter(DepthMotion.subjectMatrix(mColorMatrix, luma, saturation, 0, 0f)
                ? new ColorMatrixColorFilter(mColorMatrix) : null);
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

    private boolean isDepthReady() {
        return mSubjectHost != null
                && mSubjectHost.isAttachedToWindow()
                && isDWallpaperEnabled()
                && mSubjectReady
                && !mNightstand
                && mContext.getResources().getConfiguration().orientation
                        != Configuration.ORIENTATION_LANDSCAPE;
    }

    private void onClockSizeChanged(ClockSize size) {
        boolean small = size == ClockSize.SMALL;
        if (small == mSmallClock) {
            return;
        }
        mSmallClock = small;
        applyFraming();
    }

    private void applyFraming() {
        boolean active = isDepthReady();
        boolean large = active && !mSmallClock;
        boolean own = large && (mFraming == DepthClockFace.FRAMING_STACKED
                || mFraming == DepthClockFace.FRAMING_FRAMED);
        mClockPlane.setUserClockHidden(own);
        // The user's size and place hold only over a depth wallpaper, on the large clock.
        if (large) {
            mClockPlane.setAdjust(mClockSize, mClockX, mClockY);
        } else {
            mClockPlane.setAdjust(DepthClockAdjust.DEFAULT_SIZE, 0, 0);
        }
        showClockView(mDepthClock, own);
        showClockView(mDepthDate, own);
        if (own) {
            mDepthClock.setFraming(mFraming);
            mDepthDate.setFraming(mFraming);
            mDepthClock.setDozeAmount(mAodAmount);
            mDepthDate.setDozeAmount(mAodAmount);
        }
        mClockPlane.setBurnIn(mBurnInX * mAodAmount, mBurnInY * mAodAmount);
        float elevation = getSubjectElevation();
        if (mSubjectHost.getElevation() != elevation) {
            mSubjectHost.setElevation(elevation);
        }
        liftIcons(active ? SUBJECT_ELEVATION + 0.5f : 0f);
    }

    /** The notification icons share the subject's parent; keep them in front of it. */
    private void liftIcons(float elevation) {
        View icons = mIcons;
        if (icons == null || icons.getParent() != mRoot) {
            if (icons != null) {
                icons.setElevation(0f);
            }
            icons = mRoot != null ? mRoot.findViewById(R.id.aod_notification_icon_container)
                    : null;
            mIcons = icons;
        }
        if (icons != null && icons.getElevation() != elevation) {
            icons.setElevation(elevation);
        }
    }

    private void showClockView(View view, boolean show) {
        if (!show) {
            removeFromParent(view);
        } else if (mRoot != null && view.getParent() != mRoot) {
            removeFromParent(view);
            mRoot.addView(view);
        }
    }

    private boolean canShowDepthWallpaper() {
        return isDepthActive() && (mLockscreenAmount > 0f || fullAmount() > 0f)
                && mShadeExpansion <= 0f;
    }

    private boolean canShowSubject() {
        return isDepthActive()
                && (mLockscreenAmount > 0f || inkAmount() > 0f || fullAmount() > 0f)
                && mShadeExpansion < DepthMotion.SHADE_GONE;
    }

    private float inkAmount() {
        return mAodReveal ? mAodAmount : 0f;
    }

    private float fullAmount() {
        return mAodFullscreen ? mAodAmount : 0f;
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
        float ink = inkAmount();
        float full = fullAmount();
        float hairline = ink;
        boolean fromFull = waking && mWakeFromFull;
        if (fromFull) {
            full = DepthMotion.wakeFull(t, reduced);
            hairline = mWakeFromInk ? DepthMotion.wakeInk(t, reduced) : 0f;
        } else if (waking) {
            full = 0f;
            float luma = DepthMotion.wakeLuma(t, reduced);
            float lit = (luma - DepthMotion.WAKE_LUMA) / (1f - DepthMotion.WAKE_LUMA);
            hairline = mWakeFromInk ? DepthMotion.wakeInk(t, reduced) : 0f;
            if (mWakeFromInk) {
                applySubjectFilter(luma,
                        DepthMotion.lerp(DepthMotion.INK_SATURATION, 1f, lit), lit);
            } else {
                applySubjectFilter(luma, 1f, 1f);
            }
        } else if (showSubject && full <= 0f) {
            applySubjectFilter(DepthMotion.lerp(1f, DepthMotion.INK_LUMA, ink),
                    DepthMotion.lerp(1f, DepthMotion.INK_SATURATION, ink), 1f - ink);
        }
        float fullLuma = DepthMotion.lerp(1f, DepthMotion.FULL_LUMA, full);
        if (showSubject && (full > 0f || fromFull)) {
            applySubjectFilter(fullLuma, 1f - full, 1f - full);
        }
        applyCopyFilter(fullLuma, 1f - full);
        mLockScreenSubject.setVisibility(showSubject ? View.VISIBLE : View.GONE);
        mLockScreenBackground.setVisibility(show ? View.VISIBLE : View.GONE);
        float copyAlpha = Math.min(1f, mLockscreenAmount + full);
        if (fromFull) {
            copyAlpha = 1f;
        } else if (waking) {
            copyAlpha = DepthMotion.wakeCopyAlpha(t, mWakeFromInk, reduced);
        }
        mLockScreenBackground.setAlpha(copyAlpha);
        mLockScreenBackground.setTranslationX(mBurnInX * full);
        mLockScreenBackground.setTranslationY(mBurnInY * full);
        float subjectAlpha;
        float liftScale = 1f;
        if (mUnlocking) {
            if (mUnlockLift && !reduced) {
                float ms = mUnlockProgress * DepthTransitions.unlockMs();
                liftScale = DepthMotion.liftScale(ms);
                subjectAlpha = DepthMotion.liftAlpha(ms);
            } else {
                subjectAlpha = mLockscreenAmount;
            }
        } else if (waking) {
            subjectAlpha = DepthMotion.wakeSubjectAlpha(t, mWakeFromInk || fromFull, reduced);
        } else {
            subjectAlpha = Math.min(1f, mLockscreenAmount + Math.max(ink, full));
        }
        subjectAlpha *= DepthMotion.shadeSubjectAlpha(mShadeExpansion);
        mLockScreenSubject.setAlpha(subjectAlpha);
        float shift = Math.max(hairline, full);
        mLockScreenSubject.setTranslationX(mBurnInX * shift);
        mLockScreenSubject.setTranslationY(mBurnInY * shift);
        applyHairline(showSubject ? hairline * DepthMotion.HAIRLINE_ALPHA : 0f);
        applySweep(waking && !reduced && !mPowerSave ? DepthMotion.wakeSweep(t) : -1f);
        applyLift(liftScale);
        applyCopyBlur(waking && !fromFull ? DepthMotion.wakeBlurDp(t, reduced) * density : 0f);
        float layerScale = waking && !fromFull ? DepthMotion.wakeScale(t, reduced) : 1f;
        if (layerScale != mLayerScale) {
            mLayerScale = layerScale;
            applyWallpaperZoom();
        }
        float riseDp = 0f;
        if (isDepthReady() && !reduced) {
            riseDp = mWaking ? DepthMotion.wakeRiseDp(t, false)
                    : DepthMotion.WAKE_RISE_DP * mAodAmount;
        }
        mClockPlane.setRise(riseDp * density);
        applyFraming();
        updateSpatialEffectActive();
    }

    private void applyHairline(float alpha) {
        Drawable edge = mSubjectEdge.getBackground();
        boolean visible = edge != null && alpha > 0f;
        mSubjectEdge.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            edge.setAlpha(Math.round(alpha * 255f));
        }
    }

    private void applySweep(float progress) {
        if (!(mSubjectSweep.getBackground() instanceof DepthSweepDrawable)) {
            return;
        }
        mSubjectSweep.setVisibility(progress >= 0f ? View.VISIBLE : View.GONE);
        ((DepthSweepDrawable) mSubjectSweep.getBackground()).setProgress(progress);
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
        final boolean keepEdge = sameFrame && mEdge != null
                && Objects.equals(token, mLoadedSubjectToken);
        final boolean decode = mResident;
        final float edgePx = DepthMotion.HAIRLINE_DP
                * mContext.getResources().getDisplayMetrics().density;
        final int generation = ++mGeneration;
        mBgExecutor.execute(() -> {
            if (generation != mGeneration) {
                return;
            }
            Layers layers = loadLayers(generation, userId, size, copyId, keepSubject, keepEdge,
                    decode, edgePx);
            mMainExecutor.execute(
                    () -> onLayersLoaded(generation, userId, size, rtl, token, layers));
        });
    }

    private Layers loadLayers(int generation, int userId, Point size, int copyId,
            boolean keepSubject, boolean keepEdge, boolean decode, float edgePx) {
        Layers layers = new Layers();
        layers.keepEdge = keepEdge;
        try {
            layers.wallpaperId = LockWallpaper.id(mContext, userId);
            DepthSubjectStore.Meta meta = DepthSubjectStore.meta(mContext, userId);
            if (meta == null || DepthSubjectStore.isStale(meta, layers.wallpaperId, size)) {
                return layers;
            }
            if (!decode) {
                layers.ready = true;
                return layers;
            }
            if (generation != mGeneration) {
                return layers;
            }
            if (!keepSubject) {
                DepthCut cut = DepthSubjectStore.load(mContext, userId, meta, size);
                if (cut == null) {
                    return layers;
                }
                if (!keepEdge) {
                    DepthEdge edge = DepthEdge.build(cut.bitmap, cut.bounds, cut.frame, edgePx);
                    layers.edge = edge != null ? edge.toHardware() : null;
                }
                layers.subject = cut.toHardware();
            }
            if (generation != mGeneration) {
                layers.recycle();
                return layers;
            }
            if (copyId != layers.wallpaperId) {
                layers.copy = LockWallpaper.decode(mContext, userId, size, true);
                if (layers.copy == null) {
                    layers.recycle();
                    return layers;
                }
            }
            layers.decoded = true;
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
            updateDepthWallpaperVisibility();
            return;
        }
        if (!layers.keepEdge) {
            setEdge(layers.edge);
            layers.edge = null;
        }
        if (!layers.decoded) {
            trimLayers();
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
        mWallpaperLoaded = layers.decoded;
        mSubjectReady = true;
        updateDepthWallpaperVisibility();
    }

    private void setEdge(DepthEdge edge) {
        DepthEdge old = mEdge;
        mEdge = edge;
        if (mSubjectHost != null) {
            mSubjectEdge.setBackground(mEdge == null ? null : new FadeBottomDrawable(mEdge.mask,
                    mEdge.bounds, mEdge.frame.x, mEdge.frame.y, 0));
            mSubjectSweep.setBackground(mEdge == null ? null : new DepthSweepDrawable(
                    mEdge.mask, mEdge.bounds, mEdge.frame.x, mEdge.frame.y));
            applyEdgeTint();
            applyFade();
        }
        if (old != null) {
            old.recycle();
        }
    }

    private void trimLayers() {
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
    }

    private void releaseDepthWallpaper() {
        mGeneration++;
        releaseLayers();
    }

    private void releaseLayers() {
        mSubjectReady = false;
        trimLayers();
        if (mSubjectHost != null) {
            mSubjectEdge.setVisibility(View.GONE);
            mSubjectSweep.setVisibility(View.GONE);
        }
        setEdge(null);
        mLoadedSubjectToken = null;
        mLayersUserId = UserHandle.USER_NULL;
        mLayersSize = null;
        updateSpatialEffectActive();
    }

    private static final class Layers {
        int wallpaperId = NO_ID;
        Bitmap copy;
        DepthCut subject;
        DepthEdge edge;
        boolean keepEdge;
        boolean decoded;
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
            if (edge != null) {
                edge.recycle();
                edge = null;
            }
            ready = false;
        }
    }

    private void onDetachedFromWindow() {
        mWaking = false;
        mWakeProgress = 1f;
        releaseDepthWallpaper();
        if (mTunableRegistered) {
            mBroadcastDispatcher.unregisterReceiver(mWallpaperChangedReceiver);
            mUserTracker.removeCallback(mUserChangedCallback);
            mBatteryController.removeCallback(mBatteryCallback);
            ValueAnimator.unregisterDurationScaleChangeListener(mDurationScaleListener);
            mTunerService.removeTunable(mTunable);
            mTunableRegistered = false;
        }
        mSpatialEffectController.destroy();
    }
}
