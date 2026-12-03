/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.util.rr;

import android.graphics.Bitmap;

/** Cuts a foreground subject from a wallpaper. No vivo code. */
public final class DepthCutter {
    public static final class Result {
        public final Bitmap bitmap;
        public final float x;
        public final float y;
        public final float w;
        public final float h;

        public Result(Bitmap bitmap, float x, float y, float w, float h) {
            this.bitmap = bitmap;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    private DepthCutter() {}

    public static Result cut(Bitmap src) {
        if (src == null || src.getWidth() < 16 || src.getHeight() < 16) {
            return null;
        }
        int sw = src.getWidth();
        int sh = src.getHeight();
        int dw = 160;
        int dh = Math.max(16, sh * dw / sw);
        if (dh > 256) {
            dh = 256;
            dw = Math.max(16, sw * dh / sh);
        }
        Bitmap small = Bitmap.createScaledBitmap(src, dw, dh, true);
        int n = dw * dh;
        int[] pix = new int[n];
        small.getPixels(pix, 0, dw, 0, 0, dw, dh);
        float[] l = new float[n];
        float[] a = new float[n];
        float[] b = new float[n];
        for (int i = 0; i < n; i++) {
            int p = pix[i];
            float r = ((p >> 16) & 255) / 255f;
            float g = ((p >> 8) & 255) / 255f;
            float bl = (p & 255) / 255f;
            l[i] = 0.299f * r + 0.587f * g + 0.114f * bl;
            a[i] = r - g;
            b[i] = 0.5f * (r + g) - bl;
        }
        float[] ls = blur(l, dw, dh, 6);
        float[] as = blur(a, dw, dh, 6);
        float[] bs = blur(b, dw, dh, 6);
        float[] sal = new float[n];
        float mean = 0f;
        for (int i = 0; i < n; i++) {
            float dl = l[i] - ls[i];
            float da = a[i] - as[i];
            float db = b[i] - bs[i];
            int x = i % dw;
            int y = i / dw;
            float nx = (x + 0.5f) / dw - 0.5f;
            float ny = (y + 0.5f) / dh - 0.42f;
            float prior = (float) Math.exp(-0.5f * (nx * nx * 6f + ny * ny * 5f));
            sal[i] = (float) Math.sqrt(dl * dl + da * da + db * db) * (0.35f + 0.65f * prior);
            mean += sal[i];
        }
        mean /= n;
        float var = 0f;
        for (int i = 0; i < n; i++) {
            float d = sal[i] - mean;
            var += d * d;
        }
        float thr = mean + 0.35f * (float) Math.sqrt(var / n);
        boolean[] mask = new boolean[n];
        for (int i = 0; i < n; i++) {
            mask[i] = sal[i] >= thr;
        }
        close(mask, dw, dh);
        int[] label = new int[n];
        int best = largest(mask, dw, dh, label);
        if (best <= 0) {
            recycle(small, src);
            return null;
        }
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (label[i] == best) {
                mask[i] = true;
                count++;
            } else {
                mask[i] = false;
            }
        }
        float area = count / (float) n;
        if (area < 0.05f || area > 0.78f) {
            recycle(small, src);
            return null;
        }
        float[] alpha = feather(mask, dw, dh, 3);
        Bitmap full = src.getConfig() == Bitmap.Config.ARGB_8888
                ? src.copy(Bitmap.Config.ARGB_8888, true)
                : src.copy(Bitmap.Config.ARGB_8888, true);
        int[] fp = new int[sw * sh];
        full.getPixels(fp, 0, sw, 0, 0, sw, sh);
        int fminx = sw;
        int fminy = sh;
        int fmaxx = 0;
        int fmaxy = 0;
        for (int y = 0; y < sh; y++) {
            float fy = (y + 0.5f) * dh / sh;
            int y0 = clamp((int) fy, 0, dh - 1);
            int y1 = Math.min(dh - 1, y0 + 1);
            float ty = fy - y0;
            for (int x = 0; x < sw; x++) {
                float fx = (x + 0.5f) * dw / sw;
                int x0 = clamp((int) fx, 0, dw - 1);
                int x1 = Math.min(dw - 1, x0 + 1);
                float tx = fx - x0;
                float v = alpha[y0 * dw + x0] * (1f - tx) * (1f - ty)
                        + alpha[y0 * dw + x1] * tx * (1f - ty)
                        + alpha[y1 * dw + x0] * (1f - tx) * ty
                        + alpha[y1 * dw + x1] * tx * ty;
                int i = y * sw + x;
                int p = fp[i];
                int al = Math.round(v * ((p >>> 24) & 255));
                fp[i] = (al << 24) | (p & 0x00ffffff);
                if (al > 12) {
                    if (x < fminx) fminx = x;
                    if (y < fminy) fminy = y;
                    if (x > fmaxx) fmaxx = x;
                    if (y > fmaxy) fmaxy = y;
                }
            }
        }
        recycle(small, src);
        if (fmaxx <= fminx || fmaxy <= fminy) {
            recycle(full, src);
            return null;
        }
        int pad = Math.max(4, Math.min(sw, sh) / 80);
        fminx = Math.max(0, fminx - pad);
        fminy = Math.max(0, fminy - pad);
        fmaxx = Math.min(sw - 1, fmaxx + pad);
        fmaxy = Math.min(sh - 1, fmaxy + pad);
        full.setPixels(fp, 0, sw, 0, 0, sw, sh);
        Bitmap crop = Bitmap.createBitmap(full, fminx, fminy, fmaxx - fminx + 1, fmaxy - fminy + 1);
        recycle(full, src);
        return new Result(crop, fminx / (float) sw, fminy / (float) sh,
                (fmaxx - fminx + 1) / (float) sw, (fmaxy - fminy + 1) / (float) sh);
    }

    private static void recycle(Bitmap b, Bitmap src) {
        if (b != null && b != src && !b.isRecycled()) {
            b.recycle();
        }
    }

    private static int clamp(int v, int a, int b) {
        return v < a ? a : (v > b ? b : v);
    }

    private static float[] blur(float[] src, int w, int h, int r) {
        float[] tmp = new float[src.length];
        float[] dst = new float[src.length];
        int k = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            float s = 0f;
            for (int x = -r; x <= r; x++) {
                s += src[y * w + clamp(x, 0, w - 1)];
            }
            for (int x = 0; x < w; x++) {
                tmp[y * w + x] = s / k;
                s += src[y * w + clamp(x + r + 1, 0, w - 1)]
                        - src[y * w + clamp(x - r, 0, w - 1)];
            }
        }
        for (int x = 0; x < w; x++) {
            float s = 0f;
            for (int y = -r; y <= r; y++) {
                s += tmp[clamp(y, 0, h - 1) * w + x];
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = s / k;
                s += tmp[clamp(y + r + 1, 0, h - 1) * w + x]
                        - tmp[clamp(y - r, 0, h - 1) * w + x];
            }
        }
        return dst;
    }

    private static void close(boolean[] mask, int w, int h) {
        boolean[] out = new boolean[mask.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean on = false;
                for (int dy = -1; dy <= 1 && !on; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx >= 0 && xx < w && mask[yy * w + xx]) {
                            on = true;
                            break;
                        }
                    }
                }
                out[y * w + x] = on;
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean on = true;
                for (int dy = -1; dy <= 1 && on; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) {
                        on = false;
                        break;
                    }
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w || !out[yy * w + xx]) {
                            on = false;
                            break;
                        }
                    }
                }
                mask[y * w + x] = on;
            }
        }
    }

    private static int largest(boolean[] mask, int w, int h, int[] label) {
        int id = 0;
        int best = 0;
        int bestCount = 0;
        int[] stack = new int[w * h];
        for (int i = 0; i < mask.length; i++) {
            if (!mask[i] || label[i] != 0) continue;
            id++;
            int count = 0;
            int sp = 0;
            stack[sp++] = i;
            label[i] = id;
            while (sp > 0) {
                int p = stack[--sp];
                count++;
                int x = p % w;
                int y = p / w;
                if (x > 0 && mask[p - 1] && label[p - 1] == 0) {
                    label[p - 1] = id;
                    stack[sp++] = p - 1;
                }
                if (x + 1 < w && mask[p + 1] && label[p + 1] == 0) {
                    label[p + 1] = id;
                    stack[sp++] = p + 1;
                }
                if (y > 0 && mask[p - w] && label[p - w] == 0) {
                    label[p - w] = id;
                    stack[sp++] = p - w;
                }
                if (y + 1 < h && mask[p + w] && label[p + w] == 0) {
                    label[p + w] = id;
                    stack[sp++] = p + w;
                }
            }
            if (count > bestCount) {
                bestCount = count;
                best = id;
            }
        }
        return best;
    }

    private static float[] feather(boolean[] mask, int w, int h, int r) {
        float[] a = new float[mask.length];
        for (int i = 0; i < mask.length; i++) {
            a[i] = mask[i] ? 1f : 0f;
        }
        return blur(a, w, h, r);
    }
}
