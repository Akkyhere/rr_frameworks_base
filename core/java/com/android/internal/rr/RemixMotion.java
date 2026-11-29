/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.rr;

import static android.view.animation.Animation.ABSOLUTE;
import static android.view.animation.Animation.RELATIVE_TO_PARENT;
import static android.view.animation.Animation.RELATIVE_TO_SELF;

import android.annotation.Nullable;
import android.content.Context;
import android.content.res.Resources;
import android.provider.Settings;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.PathInterpolator;
import android.view.animation.ScaleAnimation;
import android.view.animation.TranslateAnimation;

public final class RemixMotion {
    public static final String ORIGIN_TRANSITIONS = "rr_origin_transitions";
    public static final String REDUCE_MOTION = "rr_reduce_motion";

    private static final float TASK_PUSH = 1.049988f;
    private static final float MENU_SETTLE_PX = 18f;

    private RemixMotion() {}

    public static boolean originTransitions(Context context) {
        return Settings.System.getInt(context.getContentResolver(), ORIGIN_TRANSITIONS, 0) != 0;
    }

    public static boolean reduceMotion(Context context) {
        return Settings.System.getInt(context.getContentResolver(), REDUCE_MOTION, 0) != 0;
    }

    @Nullable
    public static Animation originAnimation(Context context, int resId, boolean bottom) {
        if ((resId & 0xFF000000) != 0x01000000 || !originTransitions(context)) {
            return null;
        }
        final String name;
        try {
            name = context.getResources().getResourceEntryName(resId);
        } catch (Resources.NotFoundException e) {
            return null;
        }
        switch (name) {
            case "activity_open_enter":
                return set(false,
                        curve(slideX(RELATIVE_TO_SELF, 1f, 0f), 0, 350, .19f, .14f, .25f, 1f));
            case "activity_open_exit":
                return set(false,
                        curve(slideX(RELATIVE_TO_SELF, 0f, -.15f), 0, 350, .25f, .1f, .25f, 1f),
                        curve(new AlphaAnimation(1f, .7f), 0, 350, .3f, 0f, .3f, 1f));
            case "activity_close_enter":
                return set(false,
                        curve(slideX(RELATIVE_TO_PARENT, -.3f, 0f), 0, 250, .31f, .31f, .3f, 1f),
                        curve(new AlphaAnimation(.7f, 1f), 0, 250, 0f, .71f, 0f, 1f));
            case "activity_close_exit":
                return set(false,
                        curve(slideX(RELATIVE_TO_PARENT, 0f, 1f), 0, 250, .44f, .35f, .43f, 1f));
            case "task_open_enter":
                return taskPush(TASK_PUSH, 0f);
            case "task_open_exit":
                return taskPush(0f, -TASK_PUSH);
            case "task_close_enter":
                return taskPush(-TASK_PUSH, 0f);
            case "task_close_exit":
                return taskPush(0f, TASK_PUSH);
            case "dialog_enter":
            case "popup_enter_material":
                return bottom ? menuEnter() : dialogEnter();
            case "dialog_exit":
            case "popup_exit_material":
                return bottom ? menuExit() : dialogExit();
            default:
                return null;
        }
    }

    private static Animation taskPush(float from, float to) {
        return set(true,
                curve(slideX(RELATIVE_TO_SELF, from, to), 0, 500, .33f, 0f, .33f, 1f),
                curve(zoom(1f, .9f), 0, 200, .33f, 0f, .5f, 1f),
                curve(zoom(1f, 1.110992f), 200, 300, .3f, 0f, .48f, 1f));
    }

    private static Animation dialogEnter() {
        return set(false,
                curve(zoom(.6f, 1.01f), 0, 200, .14f, .89f, .56f, 1f),
                curve(zoom(1.01f, .9901f), 200, 200, .13f, 0f, .33f, 1f),
                curve(new AlphaAnimation(0f, 1f), 0, 200, .14f, .89f, .56f, 1f));
    }

    private static Animation dialogExit() {
        return set(false,
                curve(zoom(1f, .6f), 0, 300, .56f, .24f, .62f, 1f),
                curve(new AlphaAnimation(1f, 0f), 0, 200, .25f, .1f, .25f, 1f));
    }

    private static Animation menuEnter() {
        return set(false,
                curve(slideY(RELATIVE_TO_SELF, 1f, ABSOLUTE, -MENU_SETTLE_PX), 0, 250,
                        .2f, .7f, .6f, 1f),
                curve(slideY(ABSOLUTE, -MENU_SETTLE_PX, ABSOLUTE, MENU_SETTLE_PX), 250, 300,
                        .19f, 0f, .33f, 1f));
    }

    private static Animation menuExit() {
        return set(false,
                curve(slideY(RELATIVE_TO_SELF, 0f, RELATIVE_TO_SELF, 1.099976f), 0, 300,
                        .5f, .2f, .5f, 1f));
    }

    private static TranslateAnimation slideX(int type, float from, float to) {
        return new TranslateAnimation(type, from, type, to, ABSOLUTE, 0f, ABSOLUTE, 0f);
    }

    private static TranslateAnimation slideY(int fromType, float from, int toType, float to) {
        return new TranslateAnimation(ABSOLUTE, 0f, ABSOLUTE, 0f, fromType, from, toType, to);
    }

    private static ScaleAnimation zoom(float from, float to) {
        return new ScaleAnimation(from, to, from, to, RELATIVE_TO_SELF, .5f, RELATIVE_TO_SELF, .5f);
    }

    private static Animation curve(Animation animation, long offset, long duration, float x1,
            float y1, float x2, float y2) {
        animation.setStartOffset(offset);
        animation.setDuration(duration);
        animation.setInterpolator(new PathInterpolator(x1, y1, x2, y2));
        return animation;
    }

    private static AnimationSet set(boolean roundedCorners, Animation... parts) {
        final AnimationSet set = new AnimationSet(false);
        for (Animation part : parts) {
            set.addAnimation(part);
        }
        set.setHasRoundedCorners(roundedCorners);
        return set;
    }
}
