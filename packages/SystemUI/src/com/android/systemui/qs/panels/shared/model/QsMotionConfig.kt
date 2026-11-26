/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.shared.model

import com.android.systemui.rr.qsmotion.QsMotionPages
import com.android.systemui.rr.qsmotion.QsMotionSettings
import com.android.systemui.rr.qsmotion.QsMotionSpec
import com.android.systemui.rr.qsmotion.QsMotionTouch

data class QsMotionConfig(
    val spec: QsMotionSpec = QsMotionSpec.STOCK,
    val pages: QsMotionPages = QsMotionPages.SLIDE,
    val touch: QsMotionTouch = QsMotionTouch.STOCK,
    val bounce: Float = QsMotionSettings.DEFAULT_BOUNCE / 100f,
    val speed: Float = QsMotionSettings.DEFAULT_SPEED / 100f,
    val pull: Boolean = true,
) {
    val active: Boolean
        get() = !spec.stock || pages != QsMotionPages.SLIDE || touch != QsMotionTouch.STOCK

    companion object {
        fun of(
            motion: String?,
            mix: String?,
            pages: String?,
            touch: String?,
            tune: String?,
            pull: String?,
        ) =
            QsMotionConfig(
                spec = QsMotionSpec.of(motion, mix),
                pages = QsMotionPages.of(pages),
                touch = QsMotionTouch.of(touch),
                bounce = QsMotionSettings.bounce(tune) / 100f,
                speed = QsMotionSettings.speed(tune) / 100f,
                pull = pull != "0",
            )
    }
}
