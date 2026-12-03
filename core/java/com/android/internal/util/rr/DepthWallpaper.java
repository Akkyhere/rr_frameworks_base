/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.util.rr;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.UserHandle;
import android.provider.Settings;

/** Settings keys and lock-wallpaper bitmap for RR depth. Default off. */
public final class DepthWallpaper {
    public static final String KEY = "rr_depth_wallpaper";
    public static final String RECUT = "rr_depth_recut";
    public static final String HAS_SUBJECT = "rr_depth_has_subject";

    private DepthWallpaper() {}

    public static boolean enabled(Context context) {
        return Settings.System.getIntForUser(context.getContentResolver(), KEY, 0,
                UserHandle.USER_CURRENT) == 1;
    }

    public static boolean hasSubject(Context context) {
        return Settings.System.getIntForUser(context.getContentResolver(), HAS_SUBJECT, 0,
                UserHandle.USER_CURRENT) == 1;
    }

    public static void setEnabled(Context context, boolean on) {
        Settings.System.putIntForUser(context.getContentResolver(), KEY, on ? 1 : 0,
                UserHandle.USER_CURRENT);
    }

    public static void setHasSubject(Context context, boolean has) {
        Settings.System.putIntForUser(context.getContentResolver(), HAS_SUBJECT, has ? 1 : 0,
                UserHandle.USER_CURRENT);
    }

    public static void requestRecut(Context context) {
        Settings.System.putStringForUser(context.getContentResolver(), RECUT,
                Long.toString(System.currentTimeMillis()), UserHandle.USER_CURRENT);
    }

    public static Bitmap lockBitmap(Context context) {
        WallpaperManager wm = WallpaperManager.getInstance(context);
        Drawable d = null;
        try {
            d = wm.getDrawable(WallpaperManager.FLAG_LOCK);
        } catch (Exception ignored) {
        }
        if (d == null) {
            try {
                d = wm.getDrawable();
            } catch (Exception ignored) {
            }
        }
        if (d instanceof BitmapDrawable) {
            Bitmap b = ((BitmapDrawable) d).getBitmap();
            if (b != null && !b.isRecycled()) {
                return b;
            }
        }
        if (d == null) {
            return null;
        }
        int w = Math.max(1, d.getIntrinsicWidth());
        int h = Math.max(1, d.getIntrinsicHeight());
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, w, h);
        d.draw(c);
        return b;
    }
}
