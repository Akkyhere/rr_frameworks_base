/*
 * Copyright (C) 2025 The Android Open Source Project
 * Copyright (C) 2026 The Resurrected Remix Project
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

package com.android.systemui.minmode

/** URI paths and matcher codes exposed by [MinModeProvider]. */
enum class MinModeEnum(val value: Int) {
    MINMODE_ON(1),
    MINMODE_ACTIVITY(2),
    MINMODE_PACKAGE(3),
    MAIN_ACTIVITY(4),
    MAIN_PACKAGE(5),
    MINMODE_FORCE_EXIT(6),
    MINMODE_VERSION(7);

    val path: String
        get() =
            when (this) {
                MINMODE_ON -> "minModeOn"
                MINMODE_ACTIVITY -> "minModeActivity"
                MINMODE_PACKAGE -> "minModePackage"
                MAIN_ACTIVITY -> "mainActivity"
                MAIN_PACKAGE -> "mainPackage"
                MINMODE_FORCE_EXIT -> "minModeForceExit"
                MINMODE_VERSION -> "minModeVersion"
            }

    companion object {
        fun fromInt(value: Int): MinModeEnum? = entries.find { it.value == value }
    }
}
