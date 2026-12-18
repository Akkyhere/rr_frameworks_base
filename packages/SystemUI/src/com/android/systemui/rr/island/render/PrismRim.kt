/*
 * SPDX-FileCopyrightText: eddro22
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Shader

/** The prism rim: ice, violet and rose from corner to corner, then ice again. */
class PrismRim {
    private val matrix = Matrix()
    private val shader = LinearGradient(0f, 0f, 1f, 0f, COLORS, null, Shader.TileMode.CLAMP)

    /** Its colours laid from the top left of [r] to its bottom right. */
    fun over(r: RectF): Shader {
        matrix.setSinCos(r.height(), r.width())
        matrix.postTranslate(r.left, r.top)
        shader.setLocalMatrix(matrix)
        return shader
    }

    private companion object {
        val COLORS = intArrayOf(0xF264F4FF.toInt(), 0xE6C77DFF.toInt(), 0xD9FF70A6.toInt(),
            0xF264F4FF.toInt())
    }
}
