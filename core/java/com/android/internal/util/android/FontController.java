/*
 * Copyright (C) 2025 AxionOS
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
package com.android.internal.util.android;

import android.app.ActivityThread;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;
import android.util.ArrayMap;
import android.util.Log;
import android.text.TextUtils;
import com.android.internal.R;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class FontController {

    private static final String TAG = "FontController";
    // Apps can't read persist.sys props, and each denied read logs a warning.
    private static final boolean DEBUG = Log.isLoggable(TAG, Log.DEBUG);

    private static FontController sInstance = null;

    private volatile Resources sResources = null;

    private volatile String sFontFamily = "sans-serif";

    private static final String DEFAULT_FONT_ROOT = "google-sans-flex";

    /**
     * The family FontRrCustomOverlay names. No system font has it: the font is the file Remixer
     * imported, which Settings may write and every app may read.
     */
    public static final String CUSTOM_FAMILY = "rr-custom";
    public static final String CUSTOM_FONT_PATH = "/data/misc/user/0/fonts/custom.ttf";

    private volatile Typeface sCustomTypeface;
    private volatile boolean sCustomLoaded;
    private long sCustomFileId = -1;
    private final List<Typeface> sRetiredCustomTypefaces = new ArrayList<>();

    private static final String[] DEFAULT_FONT_FALLBACKS = {
            "google-sans-flex",
            "google-sans",
            "sans-serif"
    };

    private static final String[] OVERRIDE_FONTS = {
            "google", "sans-serif", "gsf-", "variable"
    };

    private static final String[] SYS_OVERRIDE_FONTS = {
            "serif", "monospace"
    };

    private static final Set<String> EXCLUDED_APPS = new HashSet<>(Arrays.asList(
            "it.subito",
            "tv.arte.plus7",
            "com.google.android.gm"
    ));

    private static final Set<String> SYS_OVERRIDE_APPS = new HashSet<>(Arrays.asList(
            "com.android.settings",
            "com.android.systemui",
            "com.android.launcher3",
            "android"
    ));

    private static final Map<String, Integer> WEIGHT_MAP = new ArrayMap<>();
    static {
        WEIGHT_MAP.put("thin", 100);
        WEIGHT_MAP.put("extralight", 200);
        WEIGHT_MAP.put("light", 300);
        WEIGHT_MAP.put("normal", 400);
        WEIGHT_MAP.put("regular", 400);
        WEIGHT_MAP.put("medium", 500);
        WEIGHT_MAP.put("semibold", 600);
        WEIGHT_MAP.put("bold", 700);
        WEIGHT_MAP.put("extrabold", 800);
        WEIGHT_MAP.put("black", 900);

        WEIGHT_MAP.put("variable-display-large-emphasized", 500);
        WEIGHT_MAP.put("variable-display-medium-emphasized", 500);
        WEIGHT_MAP.put("variable-display-small-emphasized", 500);
        WEIGHT_MAP.put("variable-headline-large-emphasized", 500);
        WEIGHT_MAP.put("variable-headline-medium-emphasized", 500);
        WEIGHT_MAP.put("variable-headline-small-emphasized", 500);
        WEIGHT_MAP.put("variable-title-large-emphasized", 500);
        WEIGHT_MAP.put("variable-title-medium-emphasized", 600);
        WEIGHT_MAP.put("variable-title-small-emphasized", 600);
        WEIGHT_MAP.put("variable-label-large-emphasized", 600);
        WEIGHT_MAP.put("variable-label-medium-emphasized", 600);
        WEIGHT_MAP.put("variable-label-small-emphasized", 600);
        WEIGHT_MAP.put("variable-body-large-emphasized", 500);
        WEIGHT_MAP.put("variable-body-medium-emphasized", 500);
        WEIGHT_MAP.put("variable-body-small-emphasized", 500);

        WEIGHT_MAP.put("variable-display-large", 400);
        WEIGHT_MAP.put("variable-display-medium", 400);
        WEIGHT_MAP.put("variable-display-small", 400);
        WEIGHT_MAP.put("variable-headline-large", 400);
        WEIGHT_MAP.put("variable-headline-medium", 400);
        WEIGHT_MAP.put("variable-headline-small", 400);
        WEIGHT_MAP.put("variable-title-large", 400);
        WEIGHT_MAP.put("variable-title-medium", 500);
        WEIGHT_MAP.put("variable-title-small", 500);
        WEIGHT_MAP.put("variable-label-large", 500);
        WEIGHT_MAP.put("variable-label-medium", 500);
        WEIGHT_MAP.put("variable-label-small", 500);
        WEIGHT_MAP.put("variable-body-large", 400);
        WEIGHT_MAP.put("variable-body-medium", 400);
        WEIGHT_MAP.put("variable-body-small", 400);
    }

    public static FontController get() {
        if (sInstance == null) {
            sInstance = new FontController();
        }
        return sInstance;
    }

    private FontController() {}

    public static void OnConfigurationChanged(Resources res) {
        get().handleOnConfiguration(res);
    }

    public static Typeface getOverrideTypeface(String fontToOverride) {
        return get().getOverrideTypefaceInternal(fontToOverride);
    }

    public static String getCurrentFontFamily() {
        return get().getCurrentFont();
    }

    private String getCurrentFont() {
        if (sResources == null) return sFontFamily;
        try {
            String currFont = sResources.getString(R.string.config_bodyFontFamily);
            if (!TextUtils.equals(sFontFamily, currFont)) {
                sFontFamily = currFont;
                logger("Font changed to: " + sFontFamily);
            }
        } catch (Exception e) {
            logger("getCurrentFont failed: " + e.getMessage());
        }
        return sFontFamily;
    }

    private Typeface getOverrideTypefaceInternal(String fontToOverride) {
        if (fontToOverride == null) return null;

        String pkgName = getCurrentPackageName();

        if (pkgName == null) return null;

        final boolean isSysPkg = SYS_OVERRIDE_APPS.contains(pkgName);

        if (pkgName != null && EXCLUDED_APPS.contains(pkgName) && !isSysPkg) {
            if (DEBUG) logger("Excluded app, skipping override: " + pkgName);
            return null;
        }

        String currentFont = getCurrentFont();

        if (fontToOverride.startsWith(currentFont)
                && (fontToOverride.length() == currentFont.length()
                        || fontToOverride.charAt(currentFont.length()) == '-')) {
            if (DEBUG) logger(fontToOverride + " matches current font root '" + currentFont + "', skipping override!");
            return null;
        }

        // Don't remap variable-* families when the default Google Sans Flex
        // font stack is active; let them pass through so optical sizing and
        // ROND axis values in fonts_customization.xml render correctly.
        if (fontToOverride.contains("variable") && currentFont.contains(DEFAULT_FONT_ROOT)) {
            if (DEBUG) logger("Default font active, passing through variable family: " + fontToOverride);
            return null;
        }

        boolean override = containsAny(fontToOverride, OVERRIDE_FONTS)
            || (isSysPkg && containsAny(fontToOverride, SYS_OVERRIDE_FONTS));
        if (!override) {
            if (DEBUG) logger("Not on override list, skipping override: " + fontToOverride);
            return null;
        }

        int adjustment = getFontWeightAdjustment();
        Typeface resolvedBase = resolveDefaultTypeface(currentFont);
        return TypefaceFactory.create(fontToOverride, resolvedBase, adjustment, currentFont);
    }

    private static boolean containsAny(String name, String[] parts) {
        for (String part : parts) {
            if (name.contains(part)) return true;
        }
        return false;
    }

    public static Typeface resolveBaseTypeface() {
        FontController controller = get();
        return controller.resolveDefaultTypeface(controller.getCurrentFont());
    }

    private Typeface resolveDefaultTypeface(String currentFont) {
        // First try to resolve the currently active custom font directly
        if (CUSTOM_FAMILY.equals(currentFont)) {
            Typeface custom = customTypeface();
            if (custom != null) return custom;
        }
        if (currentFont != null && !currentFont.isEmpty()) {
            Typeface tf = Typeface.getSystemDefaultTypeface(currentFont);
            if (tf != null && tf != Typeface.DEFAULT) {
                if (DEBUG) logger("resolveDefaultTypeface: resolved current font '" + currentFont + "'");
                return tf;
            }
        }
        // Fall back through known default font aliases
        for (String family : DEFAULT_FONT_FALLBACKS) {
            Typeface tf = Typeface.getSystemDefaultTypeface(family);
            if (tf != null && tf != Typeface.DEFAULT) {
                if (DEBUG) logger("resolveDefaultTypeface: resolved via fallback '" + family + "'");
                return tf;
            }
        }
        logger("resolveDefaultTypeface: all fallbacks failed, using DEFAULT");
        return Typeface.DEFAULT;
    }

    /** The imported font, read once per process and again after each configuration change. */
    private Typeface customTypeface() {
        if (sCustomLoaded) return sCustomTypeface;
        synchronized (this) {
            if (sCustomLoaded) return sCustomTypeface;
            sCustomTypeface = null;
            sCustomFileId = customFileId();
            try {
                java.io.File file = new java.io.File(CUSTOM_FONT_PATH);
                if (file.isFile()) {
                    // Builder.build() returns null for a file that is not a font.
                    sCustomTypeface = new Typeface.Builder(file).build();
                }
            } catch (Exception e) {
                logger("customTypeface failed: " + e.getMessage());
            }
            if (sCustomTypeface == null) logger("customTypeface: no usable " + CUSTOM_FONT_PATH);
            sCustomLoaded = true;
            return sCustomTypeface;
        }
    }

    private static long customFileId() {
        try {
            StructStat st = Os.stat(CUSTOM_FONT_PATH);
            return st.st_ino * 1000003L + st.st_mtime;
        } catch (ErrnoException e) {
            return -1;
        }
    }

    private void handleOnConfiguration(Resources res) {
        sResources = res;
        String pkgName = getCurrentPackageName();
        if (pkgName == null || EXCLUDED_APPS.contains(pkgName)) return;
        // A re-import toggles the overlay, so this is where a new file gets picked up.
        synchronized (this) {
            if (sCustomLoaded && customFileId() != sCustomFileId) {
                if (sCustomTypeface != null) sRetiredCustomTypefaces.add(sCustomTypeface);
                sCustomLoaded = false;
            }
        }
        logger("handleOnConfiguration: Changing default font to: " + Typeface.getFontName());
        Typeface.changeFont();
    }

    private String getCurrentPackageName() {
        try {
            return ActivityThread.currentPackageName();
        } catch (Exception e) {
            logger("getCurrentPackageName failed: " + e.getMessage());
            return null;
        }
    }

    private int getFontWeightAdjustment() {
        try {
            Resources res = sResources;
            if (res == null) return 0;
            Configuration cfg = res.getConfiguration();
            return cfg != null ? cfg.fontWeightAdjustment : 0;
        } catch (Exception e) {
            logger("getFontWeightAdjustment failed: " + e.getMessage());
            return 0;
        }
    }

    private static void logger(String msg) {
        if (DEBUG) {
            Log.d(TAG, msg);
        }
    }

    private static class TypefaceFactory {

        public static Typeface create(String fontToOverride, Typeface base, int fontWeightAdjustment,
                String currentFont) {
            int weight = resolveWeightByName(fontToOverride);

            if (fontWeightAdjustment != 0) {
                weight = Math.min(1000, Math.max(100, weight + fontWeightAdjustment));
            }

            boolean isItalic = fontToOverride.contains("italic");
            boolean isBold = weight >= 700;

            int style = Typeface.NORMAL;
            if (isBold && isItalic) style = Typeface.BOLD_ITALIC;
            else if (isBold) style = Typeface.BOLD;
            else if (isItalic) style = Typeface.ITALIC;

            if (base == null) base = Typeface.DEFAULT;

            // Try to resolve a named weight variant of the current font first
            // (e.g. aclonica-semi-bold, nunito-medium) before falling back to
            // dynamic weight building on the base typeface. This gives correct
            // results for fonts that have proper weight files defined.
            Typeface named = resolveNamedVariant(currentFont, weight, isItalic);
            if (named != null) {
                if (DEBUG) {
                    logger("TypefaceFactory.create: resolved named variant for '" +
                           currentFont + "' weight=" + weight);
                }
                return named;
            }

            Typeface result = Typeface.create(base, style);
            result = Typeface.create(result, weight, isItalic);

            if (DEBUG) {
                logger("TypefaceFactory.create: fontToOverride=" + fontToOverride +
                       ", style=" + style +
                       ", weight=" + weight +
                       ", adj=" + fontWeightAdjustment +
                       ", isItalic=" + isItalic +
                       ", success=" + (result != null));
            }

            return result;
        }

        private static Typeface resolveNamedVariant(String fontName, int weight, boolean isItalic) {
            if (fontName == null) return null;

            // Map weight to suffix candidates in priority order
            String[] suffixes;
            if (weight >= 700) {
                suffixes = new String[]{ "-bold", "-extra-bold" };
            } else if (weight >= 600) {
                suffixes = new String[]{ "-semi-bold", "-bold" };
            } else if (weight >= 500) {
                suffixes = new String[]{ "-medium", "-semi-bold" };
            } else {
                suffixes = new String[]{ "", "-light" };
            }

            for (String suffix : suffixes) {
                String candidate = fontName + suffix;
                Typeface tf = Typeface.getSystemDefaultTypeface(candidate);
                if (tf != null && tf != Typeface.DEFAULT) {
                    if (DEBUG) logger("resolveNamedVariant: matched '" + candidate + "'");
                    return tf;
                }
            }
            return null;
        }

        private static int resolveWeightByName(String familyName) {
            Integer exactMatch = WEIGHT_MAP.get(familyName);
            if (exactMatch != null) {
                return exactMatch;
            }
            for (Map.Entry<String, Integer> entry : WEIGHT_MAP.entrySet()) {
                if (familyName.contains(entry.getKey())) {
                    return entry.getValue();
                }
            }
            return 400;
        }
    }
}
