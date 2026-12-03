/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.depth;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.android.internal.util.rr.DepthCutter;
import com.android.internal.util.rr.DepthWallpaper;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public final class DepthStore {
    private static final String DIR = "rr_depth";
    private static final String PNG = "subject.png";
    private static final String JSON = "bounds.json";

    public final Bitmap bitmap;
    public final float x;
    public final float y;
    public final float w;
    public final float h;

    public DepthStore(Bitmap bitmap, float x, float y, float w, float h) {
        this.bitmap = bitmap;
        this.x = x;
        this.y = y;
        this.w = w;
        this.h = h;
    }

    public static File dir(Context context) {
        File d = new File(context.getFilesDir(), DIR);
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    public static DepthStore load(Context context) {
        File png = new File(dir(context), PNG);
        File json = new File(dir(context), JSON);
        if (!png.isFile() || !json.isFile()) {
            return null;
        }
        Bitmap b = BitmapFactory.decodeFile(png.getPath());
        if (b == null) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(json)) {
            JSONObject o = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            return new DepthStore(b,
                    (float) o.optDouble("x", 0),
                    (float) o.optDouble("y", 0),
                    (float) o.optDouble("w", 1),
                    (float) o.optDouble("h", 1));
        } catch (Exception e) {
            return new DepthStore(b, 0f, 0f, 1f, 1f);
        }
    }

    public static DepthStore cutAndSave(Context context) {
        Bitmap src = DepthWallpaper.lockBitmap(context);
        if (src == null) {
            clear(context);
            return null;
        }
        DepthCutter.Result cut = DepthCutter.cut(src);
        if (cut == null) {
            clear(context);
            DepthWallpaper.setHasSubject(context, false);
            return null;
        }
        File d = dir(context);
        File png = new File(d, PNG);
        File json = new File(d, JSON);
        try (FileOutputStream out = new FileOutputStream(png)) {
            cut.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            JSONObject o = new JSONObject();
            o.put("x", cut.x);
            o.put("y", cut.y);
            o.put("w", cut.w);
            o.put("h", cut.h);
            try (FileOutputStream js = new FileOutputStream(json)) {
                js.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
            DepthWallpaper.setHasSubject(context, true);
            return new DepthStore(cut.bitmap, cut.x, cut.y, cut.w, cut.h);
        } catch (Exception e) {
            clear(context);
            DepthWallpaper.setHasSubject(context, false);
            return null;
        }
    }

    public static void clear(Context context) {
        File d = dir(context);
        new File(d, PNG).delete();
        new File(d, JSON).delete();
        DepthWallpaper.setHasSubject(context, false);
    }
}
