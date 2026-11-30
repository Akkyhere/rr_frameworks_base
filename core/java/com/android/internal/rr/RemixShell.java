/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.rr;

import android.annotation.Nullable;

public final class RemixShell {
    private static volatile Object[] sParts = new Object[0];

    private RemixShell() {}

    public static void publish(Object... parts) {
        sParts = parts.clone();
    }

    @Nullable
    public static <T> T part(Class<T> type) {
        for (Object part : sParts) {
            if (type.isInstance(part)) {
                return type.cast(part);
            }
        }
        return null;
    }
}
