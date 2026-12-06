/*
 * Copyright (C) 2006 The Android Open Source Project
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

package com.android.systemui.statusbar.policy;

import com.android.internal.graphics.ColorUtils;
import android.annotation.NonNull;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Rect;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.icu.lang.UCharacter;
import android.icu.text.DateTimePatternGenerator;
import android.os.Bundle;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.os.Handler;
import android.os.Parcelable;
import android.os.SystemClock;
import android.os.UserHandle;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.style.CharacterStyle;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;
import android.text.style.RelativeSizeSpan;
import android.provider.Settings;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.widget.TextView;

import com.android.settingslib.Utils;
import com.android.settingslib.applications.InterestingConfigChanges;
import com.android.systemui.Dependency;
import com.android.systemui.FontSizeUtils;
import com.android.systemui.broadcast.BroadcastDispatcher;
import com.android.systemui.demomode.DemoModeCommandReceiver;
import com.android.systemui.plugins.DarkIconDispatcher;
import com.android.systemui.plugins.DarkIconDispatcher.DarkReceiver;
import com.android.systemui.res.R;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.statusbar.phone.ui.StatusBarIconController;
import com.android.systemui.statusbar.pipeline.shared.ui.view.StatusBarIconColor;
import com.android.systemui.tuner.TunerService;
import com.android.systemui.tuner.TunerService.Tunable;

import lineageos.providers.LineageSettings;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Digital clock for the status bar.
 */
public class Clock extends TextView implements
        DemoModeCommandReceiver,
        Tunable,
        DarkReceiver {

    public static final String CLOCK_SECONDS = "clock_seconds";
    public static final String STATUS_BAR_CLOCK_SIZE =
            "system:" + Settings.System.STATUS_BAR_CLOCK_SIZE;
    public static final String QS_HEADER_CLOCK_SIZE =
            "system:" + Settings.System.QS_HEADER_CLOCK_SIZE;
    private static final String CLOCK_SUPER_PARCELABLE = "clock_super_parcelable";
    private static final String CURRENT_USER_ID = "current_user_id";
    private static final String SHOW_SECONDS = "show_seconds";
    private static final String VISIBILITY = "visibility";

    public static final String STATUS_BAR_CLOCK_DATE_DISPLAY =
            "system:" + Settings.System.STATUS_BAR_CLOCK_DATE_DISPLAY;
    public static final String STATUS_BAR_CLOCK_DATE_STYLE =
            "system:" + Settings.System.STATUS_BAR_CLOCK_DATE_STYLE;
    public static final String STATUS_BAR_CLOCK_DATE_POSITION =
            "system:" + Settings.System.STATUS_BAR_CLOCK_DATE_POSITION;
    public static final String STATUS_BAR_CLOCK_DATE_FORMAT =
            "system:" + Settings.System.STATUS_BAR_CLOCK_DATE_FORMAT;
    public static final String STATUS_BAR_CLOCK_PERIOD_SEPARATOR =
            "system:" + Settings.System.STATUS_BAR_CLOCK_PERIOD_SEPARATOR;
    public static final String STATUS_BAR_CLOCK_BOLD =
            "system:" + Settings.System.STATUS_BAR_CLOCK_BOLD;
    /** RR clock looks: 0 default, 1 neon, 2 split, 3 RR mark, 4 mono, 5 pulse, 6 stacked,
     *  7 ember, 8 glitch. */
    public static final String STATUS_BAR_CLOCK_RR_STYLE = "system:status_bar_clock_rr_style";
    private static final int RR_STYLE_NEON = 1;
    private static final int RR_STYLE_SPLIT = 2;
    private static final int RR_STYLE_MARK = 3;
    private static final int RR_STYLE_MONO = 4;
    private static final int RR_STYLE_PULSE = 5;
    private static final int RR_STYLE_STACKED = 6;
    private static final int RR_STYLE_EMBER = 7;
    private static final int RR_STYLE_GLITCH = 8;
    public static final int DUAL_STACK = 1;
    public static final int DUAL_BIG_DAY = 2;

    private final UserTracker mUserTracker;
    private int mCurrentUserId;

    private boolean mAttached;
    private boolean mScreenReceiverRegistered;
    private Calendar mCalendar;
    private String mContentDescriptionFormatString;
    private SimpleDateFormat mClockFormat;
    private SimpleDateFormat mContentDescriptionFormat;
    private Locale mLocale;
    private DateTimePatternGenerator mDateTimePatternGenerator;

    private static final int AM_PM_STYLE_NORMAL  = 0;
    private static final int AM_PM_STYLE_SMALL   = 1;
    private static final int AM_PM_STYLE_GONE    = 2;

    private static final int CLOCK_DATE_DISPLAY_GONE = 0;
    private static final int CLOCK_DATE_DISPLAY_SMALL = 1;
    private static final int CLOCK_DATE_DISPLAY_NORMAL = 2;

    private static final int CLOCK_DATE_STYLE_REGULAR = 0;
    private static final int CLOCK_DATE_STYLE_LOWERCASE = 1;
    private static final int CLOCK_DATE_STYLE_UPPERCASE = 2;

    private static final int STYLE_DATE_LEFT = 0;
    private static final int STYLE_DATE_RIGHT = 1;

    private int mAmPmStyle = AM_PM_STYLE_GONE;
    private boolean mShowSeconds;
    /** User clock sizes in sp; 0 keeps the stock size. */
    private int mClockSize;
    private int mClockSizeQsHeader;
    private boolean mIsQsHeader;
    /** Size the QS header text appearance last set, restored when the user size is 0. */
    private float mQsHeaderDefaultSizePx;
    private ContentObserver mContentObserver;
    private Handler mSecondsHandler;
    private int mClockDateDisplay = CLOCK_DATE_DISPLAY_GONE;
    private int mClockDateStyle = CLOCK_DATE_STYLE_REGULAR;
    private int mClockDatePosition;
    private String mClockDateFormat = null;
    private boolean mPeriodHourMinuteSeparator;
    private boolean mBoldStatusBarClock;

    private boolean mIsStatusBar;
    private boolean useStaticColor = false;
    private int lastDynamicColor = -1;

    private boolean mMaskTextMode = false;
    private final PorterDuffXfermode mDstOutXfermode = new PorterDuffXfermode(PorterDuff.Mode.DST_OUT);

    // Tracks config changes that will make the clock change dimensions
    private final InterestingConfigChanges mInterestingConfigChanges;

    private boolean mShouldApplyPadding = true;

    /**
     * Color to be set on this {@link TextView}, when wallpaperTextColor is <b>not</b> utilized.
     */
    private int mNonAdaptedColor;
    private int mRrStyle;
    private int mDual;
    private int mDualGap;
    private int mDayColor;
    private final TextPaint mDayPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint mWeekPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint mTimePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final char[] mDigit = new char[1];
    private String mDay = "";
    private String mWeekday = "";
    private float mDayWidth;
    private float mStackWidth;
    private float mDayGap;
    private int mBigGap;
    private float mDarkIntensity;
    private boolean mPulseOn = true;
    private float mGlitch = 1f;
    private final Runnable mPulseTick = new Runnable() {
        @Override
        public void run() {
            final Display display = getDisplay();
            if (isShown() && (display == null || display.getState() == Display.STATE_ON)) {
                mPulseOn = !mPulseOn;
                updateClock(true);
            }
            postDelayed(this, 1000);
        }
    };

    private final BroadcastDispatcher mBroadcastDispatcher;

    private final UserTracker.Callback mUserChangedCallback =
            new UserTracker.Callback() {
                @Override
                public void onUserChanged(int newUser, @NonNull Context userContext) {
                    mCurrentUserId = newUser;
                    updateClock();
                }
            };

    public Clock(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public Clock(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        TypedArray a = context.getTheme().obtainStyledAttributes(
                attrs,
                R.styleable.Clock,
                0, 0);
        try {
            mAmPmStyle = readClockAmPm(context);
            mContentObserver = new ContentObserver(null) {
                @Override
                public void onChange(boolean selfChange) {
                    mAmPmStyle = readClockAmPm(context);
                    // Force refresh of dependent variables.
                    mContentDescriptionFormatString = "";
                    mDateTimePatternGenerator = null;
                    context.getMainExecutor().execute(() -> {
                        updateClock(true);
                    });
                }
            };
            mIsStatusBar = a.getBoolean(R.styleable.Clock_isStatusBar, mIsStatusBar);
            mNonAdaptedColor = getCurrentTextColor();
        } finally {
            a.recycle();
        }
        mBroadcastDispatcher = Dependency.get(BroadcastDispatcher.class);
        mUserTracker = Dependency.get(UserTracker.class);
        mInterestingConfigChanges = new InterestingConfigChanges(
                ActivityInfo.CONFIG_FONT_SCALE | ActivityInfo.CONFIG_DENSITY);

        setIncludeFontPadding(false);
    }

    @Override
    public Parcelable onSaveInstanceState() {
        Bundle bundle = new Bundle();
        bundle.putParcelable(CLOCK_SUPER_PARCELABLE, super.onSaveInstanceState());
        bundle.putInt(CURRENT_USER_ID, mCurrentUserId);
        bundle.putBoolean(SHOW_SECONDS, mShowSeconds);
        bundle.putInt(VISIBILITY, getVisibility());

        return bundle;
    }

    @Override
    public void onRestoreInstanceState(Parcelable state) {
        if (!(state instanceof Bundle bundle)) {
            super.onRestoreInstanceState(state);
            return;
        }

        Parcelable superState = bundle.getParcelable(CLOCK_SUPER_PARCELABLE);
        super.onRestoreInstanceState(superState);
        if (bundle.containsKey(CURRENT_USER_ID)) {
            mCurrentUserId = bundle.getInt(CURRENT_USER_ID);
        }
        mShowSeconds = bundle.getBoolean(SHOW_SECONDS, false);
        if (bundle.containsKey(VISIBILITY)) {
            super.setVisibility(bundle.getInt(VISIBILITY));
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        if (!mAttached) {
            mAttached = true;
            IntentFilter filter = new IntentFilter();

            filter.addAction(Intent.ACTION_TIME_TICK);
            filter.addAction(Intent.ACTION_TIME_CHANGED);
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            filter.addAction(Intent.ACTION_CONFIGURATION_CHANGED);

            // NOTE: This receiver could run before this method returns, as it's not dispatching
            // on the main thread and BroadcastDispatcher may not need to register with Context.
            // The receiver will return immediately if the view does not have a Handler yet.
            mBroadcastDispatcher.registerReceiverWithHandler(mIntentReceiver, filter,
                    Dependency.get(Dependency.TIME_TICK_HANDLER), UserHandle.ALL);
            Dependency.get(TunerService.class).addTunable(this, CLOCK_SECONDS,
                    StatusBarIconController.ICON_HIDE_LIST, STATUS_BAR_CLOCK_SIZE,
                    QS_HEADER_CLOCK_SIZE, STATUS_BAR_CLOCK_DATE_DISPLAY,
                    STATUS_BAR_CLOCK_DATE_STYLE, STATUS_BAR_CLOCK_DATE_POSITION,
                    STATUS_BAR_CLOCK_DATE_FORMAT, STATUS_BAR_CLOCK_PERIOD_SEPARATOR,
                    STATUS_BAR_CLOCK_BOLD, STATUS_BAR_CLOCK_RR_STYLE);
            mContext.getContentResolver().registerContentObserver(
                    LineageSettings.System.getUriFor(LineageSettings.System.STATUS_BAR_AM_PM),
                    false, mContentObserver);
            mUserTracker.addCallback(mUserChangedCallback, mContext.getMainExecutor());
            mCurrentUserId = mUserTracker.getUserId();
        }

        // The time zone may have changed while the receiver wasn't registered, so update the Time
        mCalendar = Calendar.getInstance(TimeZone.getDefault());
        mContentDescriptionFormatString = "";
        mDateTimePatternGenerator = null;

        // Make sure we update to the current time
        updateClock();
        updateShowSeconds();
        applyBoldClockStyle();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(mPulseTick);
        if (mScreenReceiverRegistered) {
            mScreenReceiverRegistered = false;
            mBroadcastDispatcher.unregisterReceiver(mScreenReceiver);
            if (mSecondsHandler != null) {
                mSecondsHandler.removeCallbacks(mSecondTick);
                mSecondsHandler = null;
            }
        }
        if (mAttached) {
            mBroadcastDispatcher.unregisterReceiver(mIntentReceiver);
            mAttached = false;
            mContext.getContentResolver().unregisterContentObserver(mContentObserver);
            Dependency.get(TunerService.class).removeTunable(this);
            mUserTracker.removeCallback(mUserChangedCallback);
        }
    }

    private final BroadcastReceiver mIntentReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // If the handler is null, it means we received a broadcast while the view has not
            // finished being attached or in the process of being detached.
            // In that case, do not post anything.
            Handler handler = getHandler();
            if (handler == null) return;

            String action = intent.getAction();
            if (action.equals(Intent.ACTION_TIMEZONE_CHANGED)) {
                String tz = intent.getStringExtra(Intent.EXTRA_TIMEZONE);
                handler.post(() -> {
                    mCalendar = Calendar.getInstance(TimeZone.getTimeZone(tz));
                    if (mClockFormat != null) {
                        mClockFormat.setTimeZone(mCalendar.getTimeZone());
                    }
                    if (mContentDescriptionFormat != null) {
                        mContentDescriptionFormat.setTimeZone(mCalendar.getTimeZone());
                    }
                });
            } else if (action.equals(Intent.ACTION_CONFIGURATION_CHANGED)) {
                final Locale newLocale = getResources().getConfiguration().locale;
                handler.post(() -> {
                    if (!newLocale.equals(mLocale)) {
                        mLocale = newLocale;
                        // Force refresh of dependent variables.
                        mContentDescriptionFormatString = "";
                        mDateTimePatternGenerator = null;
                        applyBoldClockStyle();
                    }
                });
            }
            handler.post(() -> updateClock());
        }
    };

    final void updateClock(boolean forceTextUpdate) {
        if (mDemoMode || mCalendar == null) return;
        mCalendar.setTimeInMillis(System.currentTimeMillis());
        if (mDual == DUAL_BIG_DAY) updateBigDay();
        CharSequence smallTime = rrStyled(getSmallTime());
        if (mRrStyle == RR_STYLE_GLITCH && !TextUtils.equals(smallTime, getText())) {
            twitch();
        }
        // Setting text actually triggers a layout pass (because the text view is set to
        // wrap_content width and TextView always relayouts for this). Avoid needless
        // relayout if the text didn't actually change.
        if (forceTextUpdate || !TextUtils.equals(smallTime, getText())) {
            setText(smallTime);
        }
        setContentDescription(mContentDescriptionFormat.format(mCalendar.getTime()));
    }

    final void updateClock() {
        updateClock(false);
    }

    @Override
    public void onTuningChanged(String key, String newValue) {
        if (CLOCK_SECONDS.equals(key)) {
            mShowSeconds = TunerService.parseIntegerSwitch(newValue, false);
            updateShowSeconds();
        } else if (STATUS_BAR_CLOCK_SIZE.equals(key)) {
            mClockSize = parseSize(newValue);
            updateClockSize();
        } else if (QS_HEADER_CLOCK_SIZE.equals(key)) {
            mClockSizeQsHeader = parseSize(newValue);
            updateClockSize();
        } else {
            switch (key) {
                case STATUS_BAR_CLOCK_DATE_DISPLAY:
                    mClockDateDisplay =
                            TunerService.parseInteger(newValue, CLOCK_DATE_DISPLAY_GONE);
                    break;
                case STATUS_BAR_CLOCK_DATE_STYLE:
                    mClockDateStyle =
                            TunerService.parseInteger(newValue, CLOCK_DATE_STYLE_REGULAR);
                    break;
                case STATUS_BAR_CLOCK_DATE_POSITION:
                    mClockDatePosition =
                            TunerService.parseInteger(newValue, STYLE_DATE_LEFT);
                    break;
                case STATUS_BAR_CLOCK_DATE_FORMAT:
                    mClockDateFormat = newValue;
                    break;
                case STATUS_BAR_CLOCK_PERIOD_SEPARATOR:
                    mPeriodHourMinuteSeparator =
                            TunerService.parseIntegerSwitch(newValue, false);
                    break;
                case STATUS_BAR_CLOCK_BOLD:
                    mBoldStatusBarClock =
                            TunerService.parseIntegerSwitch(newValue, false);
                    applyBoldClockStyle();
                    break;
                case STATUS_BAR_CLOCK_RR_STYLE:
                    mRrStyle = TunerService.parseInteger(newValue, 0);
                    applyRrStyle();
                    break;
                default:
                    return;
            }
            // Force refresh of dependent variables.
            mContentDescriptionFormatString = "";
            mDateTimePatternGenerator = null;
            updateClock(true);
        }
    }

    /** Marks this as the QS header clock, which follows {@link #QS_HEADER_CLOCK_SIZE}. */
    public void setQsHeader(boolean qsHeader) {
        mIsQsHeader = qsHeader;
        updateClockSize();
        if (mRrStyle != 0) applyRrStyle();
    }

    /** The QS header re-applied its text appearance: keep that as the stock size. */
    public void onTextAppearanceApplied() {
        mQsHeaderDefaultSizePx = getTextSize();
        updateClockSize();
    }

    private static int parseSize(String value) {
        try {
            return value == null ? 0 : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void updateClockSize() {
        final int sizeSp = mIsQsHeader ? mClockSizeQsHeader : mClockSize;
        if (sizeSp > 0) {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        } else if (!mIsQsHeader) {
            FontSizeUtils.updateFontSize(this, R.dimen.status_bar_clock_size);
        } else if (mQsHeaderDefaultSizePx > 0) {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, mQsHeaderDefaultSizePx);
        }
    }

    private void applyBoldClockStyle() {
        if (!mIsStatusBar) {
            return;
        }
        Typeface tf = getTypeface();
        if (tf == null) {
            tf = Typeface.DEFAULT;
        }
        final int base = tf.getStyle() & ~Typeface.BOLD;
        final int target = mBoldStatusBarClock ? (base | Typeface.BOLD) : base;
        if (tf.getStyle() != target) {
            setTypeface(Typeface.create(tf, target));
        }
    }

    @Override
    public void onDarkChanged(ArrayList<Rect> areas, float darkIntensity, int tint) {
        mNonAdaptedColor = StatusBarIconColor.get().tint(mIsQsHeader
                ? StatusBarIconColor.CLOCK | StatusBarIconColor.SHADE_HEADER
                : StatusBarIconColor.CLOCK, DarkIconDispatcher.getTint(areas, this, tint));
        lastDynamicColor = mNonAdaptedColor;
        mDarkIntensity = darkIntensity;
        if (useStaticColor) return;
        setTextColor(lastDynamicColor);
        if (mRrStyle != 0) applyRrStyle();
    }

    private int rrAccent() {
        return mContext.getColor(mDarkIntensity > 0.5f
                ? android.R.color.system_accent1_600 : android.R.color.system_accent1_300);
    }

    /** Paint side of the RR looks; the text side is in rrStyled(). */
    private void applyRrStyle() {
        final float density = getResources().getDisplayMetrics().density;
        final int accent = rrAccent();
        final boolean light = mDarkIntensity > 0.5f;
        if (mRrStyle == RR_STYLE_NEON) {
            setShadowLayer((light ? 2 : 6) * density, 0, 0,
                    light ? ColorUtils.setAlphaComponent(accent, 0x70) : accent);
            if (!useStaticColor) {
                setTextColor(ColorUtils.blendARGB(accent, light ? Color.BLACK : Color.WHITE,
                        light ? 0.2f : 0.45f));
            }
        } else {
            setShadowLayer(0, 0, 0, Color.TRANSPARENT);
            if (!useStaticColor && lastDynamicColor != -1) setTextColor(lastDynamicColor);
        }
        if (mRrStyle == RR_STYLE_MONO) {
            setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        } else if (getTypeface() != null && getTypeface().equals(
                Typeface.create(Typeface.MONOSPACE, Typeface.BOLD))) {
            setTypeface(Typeface.DEFAULT);
            applyBoldClockStyle();
        }
        applyStack();
        removeCallbacks(mPulseTick);
        mPulseOn = true;
        if (mRrStyle == RR_STYLE_PULSE && mAttached) postDelayed(mPulseTick, 1000);
        updateEmberShader();
        updateClock(true);
        invalidate();
    }

    public void setDual(int dual, int gap, int dayColor) {
        if (mDual == dual && mDualGap == gap && mDayColor == dayColor) return;
        mDual = dual;
        mDualGap = gap;
        mDayColor = dayColor;
        applyStack();
        updateClock(true);
        requestLayout();
        invalidate();
    }

    public boolean isBigDay() {
        return mDual == DUAL_BIG_DAY;
    }

    private void updateBigDay() {
        final String day = DateFormat.format("dd", mCalendar).toString();
        final String weekday = DateFormat.format("EEE", mCalendar).toString();
        if (day.equals(mDay) && weekday.equals(mWeekday)) return;
        mDay = day;
        mWeekday = weekday;
        requestLayout();
    }

    private void measureBigDay(int avail) {
        final float density = getResources().getDisplayMetrics().density;
        final TextPaint base = getPaint();
        final float clock = base.getTextSize();
        final Typeface face = base.getTypeface() != null ? base.getTypeface() : Typeface.DEFAULT;
        final int weight = face.getWeight();
        final int slack = Math.max(0, avail - 2 * getResources().getDimensionPixelSize(
                com.android.internal.R.dimen.status_bar_system_icon_size));
        mBigGap = Math.max(-slack, Math.min(mDualGap, slack));
        final float rows = (avail + mBigGap) / 2f;
        mDayPaint.set(base);
        mDayPaint.setTextSize(Math.max(21 * density,
                Math.min(36 * density, (rows + clock * 0.96f) * 1.15f)));
        mDayPaint.setTypeface(Typeface.create(face,
                Math.max(300, Math.min(500, weight - 50)), face.isItalic()));
        mDayPaint.setLetterSpacing(-0.04f);
        mDayPaint.setTextAlign(Paint.Align.CENTER);
        mWeekPaint.set(base);
        mWeekPaint.setTextSize(Math.max(8.5f * density, Math.min(19 * density, clock * 0.9f)));
        mWeekPaint.setTypeface(Typeface.create(face,
                Math.max(400, Math.min(600, weight)), face.isItalic()));
        mWeekPaint.setLetterSpacing(-0.01f);
        mWeekPaint.setTextAlign(Paint.Align.CENTER);
        mTimePaint.set(base);
        mTimePaint.setTextAlign(Paint.Align.CENTER);
        mDayWidth = steadyWidth(mDayPaint, mDay);
        mStackWidth = Math.max(steadyWidth(mWeekPaint, mWeekday),
                steadyWidth(mTimePaint, getText()));
        mDayGap = 5.5f * density;
    }

    private float steadyWidth(Paint paint, CharSequence text) {
        char widest = '0';
        float most = -1;
        for (char d = '0'; d <= '9'; d++) {
            mDigit[0] = d;
            final float w = paint.measureText(mDigit, 0, 1);
            if (w > most) {
                most = w;
                widest = d;
            }
        }
        final char[] chars = new char[text.length()];
        TextUtils.getChars(text, 0, chars.length, chars, 0);
        for (int i = 0; i < chars.length; i++) {
            if (chars[i] >= '0' && chars[i] <= '9') chars[i] = widest;
        }
        return paint.measureText(chars, 0, chars.length);
    }

    private void drawBigDay(Canvas canvas) {
        final int color = getCurrentTextColor();
        final float top = getPaddingTop();
        final float avail = getHeight() - top - getPaddingBottom();
        final float row = (avail - mBigGap) / 2f;
        final boolean rtl = isLayoutRtl();
        final float start = rtl ? getWidth() - getPaddingRight() : getPaddingLeft();
        final float dayX = rtl ? start - mDayWidth / 2f : start + mDayWidth / 2f;
        final float stackX = rtl ? start - mDayWidth - mDayGap - mStackWidth / 2f
                : start + mDayWidth + mDayGap + mStackWidth / 2f;
        final PorterDuffXfermode mode = mMaskTextMode ? mDstOutXfermode : null;
        mDayPaint.setXfermode(mode);
        mWeekPaint.setXfermode(mode);
        mTimePaint.setXfermode(mode);
        mDayPaint.setColor(mMaskTextMode ? Color.WHITE : mDayColor == 0 ? rrAccent()
                : mDayColor == 1 ? withAlpha(color, 190) : color);
        mWeekPaint.setColor(mMaskTextMode ? Color.WHITE : withAlpha(color, 245));
        mTimePaint.setColor(mMaskTextMode ? Color.WHITE : color);
        canvas.drawText(mDay, dayX, middle(mDayPaint, top + avail / 2f), mDayPaint);
        canvas.drawText(mWeekday, stackX, middle(mWeekPaint, top + row / 2f), mWeekPaint);
        final CharSequence time = getText();
        canvas.drawText(time, 0, time.length(), stackX,
                middle(mTimePaint, top + row + mBigGap + row / 2f), mTimePaint);
    }

    private static int withAlpha(int color, int alpha) {
        return ColorUtils.setAlphaComponent(color, Color.alpha(color) * alpha / 255);
    }

    private static float middle(Paint paint, float center) {
        return center - (paint.ascent() + paint.descent()) / 2f;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (mDual != DUAL_BIG_DAY) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        final int height = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED
                ? getSuggestedMinimumHeight() : MeasureSpec.getSize(heightMeasureSpec);
        measureBigDay(height - getPaddingTop() - getPaddingBottom());
        final int width = getPaddingLeft() + getPaddingRight()
                + (int) Math.ceil(mDayWidth + mDayGap + mStackWidth);
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), height);
    }

    private boolean stacked() {
        return !mIsQsHeader && (mRrStyle == RR_STYLE_STACKED || mDual == DUAL_STACK);
    }

    private void applyStack() {
        final boolean stacked = stacked();
        setSingleLine(!stacked);
        if (stacked) {
            setMaxLines(2);
            setLineSpacing(mDual == DUAL_STACK ? mDualGap : 0, 0.82f);
        } else {
            setLineSpacing(0, 1f);
        }
    }

    private void updateEmberShader() {
        if (mRrStyle == RR_STYLE_EMBER && getWidth() > 0) {
            getPaint().setShader(new LinearGradient(0, 0, getWidth(), 0,
                    0xFFFF003F, 0xFFFF7A1A, Shader.TileMode.CLAMP));
        } else {
            getPaint().setShader(null);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateEmberShader();
    }

    /** Text side of the RR looks. */
    private CharSequence rrStyled(CharSequence time) {
        if ((mRrStyle == 0 && mDual != DUAL_STACK) || mDual == DUAL_BIG_DAY || time == null
                || time.length() == 0) {
            return time;
        }
        final int accent = rrAccent();
        final SpannableStringBuilder text = new SpannableStringBuilder(time);
        int colon = TextUtils.indexOf(time, ':');
        if (colon < 0) colon = TextUtils.indexOf(time, '.');
        switch (mRrStyle) {
            case RR_STYLE_SPLIT:
                if (colon > 0) {
                    text.setSpan(new ForegroundColorSpan(accent), 0, colon,
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                break;
            case RR_STYLE_PULSE:
                if (colon >= 0) {
                    text.setSpan(new ForegroundColorSpan(mPulseOn ? accent
                            : ColorUtils.setAlphaComponent(accent, 0x30)), colon, colon + 1,
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                break;
            case RR_STYLE_MARK:
                final Drawable mark = mContext.getDrawable(R.drawable.rr_clock_mark);
                if (mark != null) {
                    mark.setTint(accent);
                    final int h = Math.round(getTextSize() * 0.72f);
                    mark.setBounds(0, 0, Math.round(h * 715.3f / 522.7f), h);
                    text.insert(0, "\u200b ");
                    text.setSpan(new ImageSpan(mark, ImageSpan.ALIGN_CENTER), 0, 1,
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                break;
        }
        if (stacked()) {
            final CharSequence date = DateFormat.format("EEE d", mCalendar);
            final int start = text.length() + 1;
            text.append('\n').append(date);
            text.setSpan(new RelativeSizeSpan(0.62f), start, text.length(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return text;
    }

    private void twitch() {
        mGlitch = 3f;
        invalidate();
        postDelayed(() -> {
            mGlitch = 1f;
            invalidate();
        }, 300);
    }

    // Update text color based when shade scrim changes color.
    public void onColorsChanged(boolean lightTheme) {
        final Context context = new ContextThemeWrapper(mContext,
                lightTheme ? R.style.Theme_SystemUI_LightWallpaper : R.style.Theme_SystemUI);
        lastDynamicColor = Utils.getColorAttrDefaultColor(context, R.attr.wallpaperTextColor);
        if (useStaticColor) return;
        setTextColor(lastDynamicColor);
    }

    public void setStaticColor(boolean enable) {
        if (useStaticColor == enable) return;
        useStaticColor = enable;
        if (useStaticColor) return;
        if (lastDynamicColor != -1) setTextColor(lastDynamicColor);
        if (mRrStyle != 0) applyRrStyle();
    }

    public void setMaskTextMode(boolean enabled) {
        if (mMaskTextMode == enabled) return;
        mMaskTextMode = enabled;
        if (enabled) {
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        } else {
            getPaint().setXfermode(null);
            setLayerType(LAYER_TYPE_NONE, null);
        }
        invalidate();
    }

    public boolean isMaskTextMode() {
        return mMaskTextMode;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mDual == DUAL_BIG_DAY) {
            drawBigDay(canvas);
            return;
        }
        if (!mMaskTextMode && mRrStyle == RR_STYLE_GLITCH && getLayout() != null) {
            // Red and cyan copies either side, then the clock itself.
            final float offset = 1.5f * mGlitch * getResources().getDisplayMetrics().density;
            final int saved = getPaint().getColor();
            for (int i = 0; i < 2; i++) {
                canvas.save();
                canvas.translate(getTotalPaddingLeft() + (i == 0 ? -offset : offset),
                        getTotalPaddingTop());
                getPaint().setColor(i == 0 ? 0xB3FF003F : 0xB333E1FF);
                getLayout().draw(canvas);
                canvas.restore();
            }
            getPaint().setColor(saved);
        }
        if (!mMaskTextMode) {
            super.onDraw(canvas);
            return;
        }

        final int savedColor = getPaint().getColor();
        final int savedAlpha = getPaint().getAlpha();

        getPaint().setColor(Color.WHITE);
        getPaint().setXfermode(mDstOutXfermode);

        super.onDraw(canvas);

        getPaint().setXfermode(null);
        getPaint().setColor(savedColor);
        getPaint().setAlpha(savedAlpha);
    }

    public void onDensityOrFontScaleChanged() {
        // Note that this class is not being registered as configuration listener when used
        // from compose. It will instead receive a normal "View#onConfigurationChanged".
        reloadDimens();
    }

    /**
     * Sets whether the clock should automatically apply padding from resources when configuration
     * changes. True by default.
     */
    public void setShouldApplyPadding(boolean shouldApply) {
        mShouldApplyPadding = shouldApply;
    }

    private void reloadDimens() {
        updateClockSize();

        if (mShouldApplyPadding) {
            // Note: The padding for the clock in the shade is controlled by ShadeHeaderController
            // so this just affects the status bar clock.
            setPaddingRelative(
                    mContext.getResources().getDimensionPixelSize(
                            R.dimen.status_bar_clock_starting_padding),
                    0,
                    mContext.getResources().getDimensionPixelSize(
                            R.dimen.status_bar_clock_end_padding),
                    0);
        }
        applyBoldClockStyle();
    }


    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        final boolean shouldReloadDimensions =
                mInterestingConfigChanges.applyNewConfig(newConfig);
        if (shouldReloadDimensions) {
            reloadDimens();
        }
    }

    private int readClockAmPm(Context context) {
        return LineageSettings.System.getIntForUser(
                context.getContentResolver(), LineageSettings.System.STATUS_BAR_AM_PM,
                AM_PM_STYLE_GONE, UserHandle.USER_CURRENT);
    }

    private void updateShowSeconds() {
        if (mShowSeconds) {
            // Wait until we have a display to start trying to show seconds.
            if (mSecondsHandler == null && getDisplay() != null) {
                mSecondsHandler = new Handler();
                if (getDisplay().getState() == Display.STATE_ON) {
                    mSecondsHandler.postAtTime(mSecondTick,
                            SystemClock.uptimeMillis() / 1000 * 1000 + 1000);
                }
                mScreenReceiverRegistered = true;
                IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                filter.addAction(Intent.ACTION_SCREEN_ON);
                mBroadcastDispatcher.registerReceiver(mScreenReceiver, filter);
            }
            setFontFeatureSettings("tnum");
        } else {
            if (mSecondsHandler != null) {
                mScreenReceiverRegistered = false;
                mBroadcastDispatcher.unregisterReceiver(mScreenReceiver);
                mSecondsHandler.removeCallbacks(mSecondTick);
                mSecondsHandler = null;
                updateClock();
            }
            setFontFeatureSettings(null);
        }
    }

    private CharSequence getSmallTime() {
        Context context = getContext();
        boolean is24 = DateFormat.is24HourFormat(context, mCurrentUserId);
        if (mDateTimePatternGenerator == null) {
            // Despite its name, getInstance creates a cloned instance, so reuse the generator to
            // avoid unnecessary churn.
            mDateTimePatternGenerator = DateTimePatternGenerator.getInstance(
                    context.getResources().getConfiguration().locale);
        }

        final char MAGIC1 = '\uEF00';
        final char MAGIC2 = '\uEF01';

        final String formatSkeleton = mShowSeconds
                ? is24 ? "Hms" : "hms"
                : is24 ? "Hm" : "hm";
        String format = mDateTimePatternGenerator.getBestPattern(formatSkeleton);
        if (!format.equals(mContentDescriptionFormatString)) {
            mContentDescriptionFormatString = format;
            mContentDescriptionFormat = new SimpleDateFormat(format);
            /*
             * Search for an unquoted "a" in the format string, so we can
             * add marker characters around it to let us find it again after
             * formatting and change its size.
             */
            if (mAmPmStyle != AM_PM_STYLE_NORMAL) {
                int a = -1;
                boolean quoted = false;
                for (int i = 0; i < format.length(); i++) {
                    char c = format.charAt(i);

                    if (c == '\'') {
                        quoted = !quoted;
                    }
                    if (!quoted && c == 'a') {
                        a = i;
                        break;
                    }
                }

                if (a >= 0) {
                    // Move a back so any whitespace before AM/PM is also in the alternate size.
                    final int b = a;
                    while (a > 0 && UCharacter.isUWhiteSpace(format.charAt(a - 1))) {
                        a--;
                    }
                    format = format.substring(0, a) + MAGIC1 + format.substring(a, b)
                            + "a" + MAGIC2 + format.substring(b + 1);
                }
            }
            mClockFormat = new SimpleDateFormat(format);
        }

        CharSequence dateString = null;

        String result = "";
        String timeResult = applyPeriodToFormattedTimeIfNeeded(
                mClockFormat.format(mCalendar.getTime()));
        String dateResult = "";

        if (mIsStatusBar && mClockDateDisplay != CLOCK_DATE_DISPLAY_GONE && mDual == 0) {
            Date now = new Date();

            if (mClockDateFormat == null || mClockDateFormat.isEmpty()) {
                // Set dateString to short uppercase Weekday if empty
                dateString = DateFormat.format("EEE", now);
            } else {
                dateString = DateFormat.format(mClockDateFormat, now);
            }
            if (mClockDateStyle == CLOCK_DATE_STYLE_LOWERCASE) {
                // When Date style is small, convert date to uppercase
                dateResult = dateString.toString().toLowerCase();
            } else if (mClockDateStyle == CLOCK_DATE_STYLE_UPPERCASE) {
                dateResult = dateString.toString().toUpperCase();
            } else {
                dateResult = dateString.toString();
            }
            result = (mClockDatePosition == STYLE_DATE_LEFT) ? dateResult + " " + timeResult
                    : timeResult + " " + dateResult;
        } else {
            // No date, just show time
            result = timeResult;
        }

        SpannableStringBuilder formatted = new SpannableStringBuilder(result);

        if (mClockDateDisplay != CLOCK_DATE_DISPLAY_NORMAL) {
            if (dateString != null) {
                int dateStringLen = dateString.length();
                int timeStringOffset = (mClockDatePosition == STYLE_DATE_RIGHT)
                        ? timeResult.length() + 1 : 0;
                if (mClockDateDisplay == CLOCK_DATE_DISPLAY_GONE) {
                   formatted.delete(0, dateStringLen);
                } else {
                    if (mClockDateDisplay == CLOCK_DATE_DISPLAY_SMALL) {
                        CharacterStyle style = new RelativeSizeSpan(0.7f);
                        formatted.setSpan(style, timeStringOffset,
                                timeStringOffset + dateStringLen,
                                Spannable.SPAN_EXCLUSIVE_INCLUSIVE);
                    }
                }
            }
        }

        if (mAmPmStyle != AM_PM_STYLE_NORMAL) {
            int magic1 = result.indexOf(MAGIC1);
            int magic2 = result.indexOf(MAGIC2);
            if (magic1 >= 0 && magic2 > magic1) {
                if (mAmPmStyle == AM_PM_STYLE_GONE) {
                    formatted.delete(magic1, magic2 + 1);
                } else {
                    if (mAmPmStyle == AM_PM_STYLE_SMALL) {
                        CharacterStyle style = new RelativeSizeSpan(0.7f);
                        formatted.setSpan(style, magic1, magic2,
                                Spannable.SPAN_EXCLUSIVE_INCLUSIVE);
                    }
                    formatted.delete(magic2, magic2 + 1);
                    formatted.delete(magic1, magic1 + 1);
                }
            }
        }

        return formatted;
    }

    private String applyPeriodToFormattedTimeIfNeeded(String time) {
        if (!mPeriodHourMinuteSeparator) {
            return time;
        }
        return time.replace(':', '.').replace('\uFF1A', '.');
    }

    private boolean mDemoMode;

    @Override
    public void dispatchDemoCommand(String command, Bundle args) {
        // Only registered for COMMAND_CLOCK
        String millis = args.getString("millis");
        String hhmm = args.getString("hhmm");
        if (millis != null) {
            mCalendar.setTimeInMillis(Long.parseLong(millis));
        } else if (hhmm != null && hhmm.length() == 4) {
            int hh = Integer.parseInt(hhmm.substring(0, 2));
            int mm = Integer.parseInt(hhmm.substring(2));
            boolean is24 = DateFormat.is24HourFormat(getContext(), mCurrentUserId);
            if (is24) {
                mCalendar.set(Calendar.HOUR_OF_DAY, hh);
            } else {
                mCalendar.set(Calendar.HOUR, hh);
            }
            mCalendar.set(Calendar.MINUTE, mm);
        }
        setText(getSmallTime());
        setContentDescription(mContentDescriptionFormat.format(mCalendar.getTime()));
    }

    @Override
    public void onDemoModeStarted() {
        mDemoMode = true;
    }

    @Override
    public void onDemoModeFinished() {
        mDemoMode = false;
        updateClock();
    }

    private final BroadcastReceiver mScreenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                if (mSecondsHandler != null) {
                    mSecondsHandler.removeCallbacks(mSecondTick);
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                if (mSecondsHandler != null) {
                    mSecondsHandler.postAtTime(mSecondTick,
                            SystemClock.uptimeMillis() / 1000 * 1000 + 1000);
                }
            }
        }
    };

    private final Runnable mSecondTick = new Runnable() {
        @Override
        public void run() {
            if (mCalendar != null) {
                updateClock();
            }
            mSecondsHandler.postAtTime(this, SystemClock.uptimeMillis() / 1000 * 1000 + 1000);
        }
    };
}

