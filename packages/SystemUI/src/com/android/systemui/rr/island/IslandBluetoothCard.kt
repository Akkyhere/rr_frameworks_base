/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import com.android.systemui.rr.island.render.IslandTextRole

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.android.systemui.res.R
import kotlin.math.min

/** Fast Pair earbuds / Bluetooth audio card: artwork, L/R/Case battery rings, Disconnect & Settings. */
class BluetoothCard : IslandCard() {
    private lateinit var art: ImageView
    private lateinit var name: TextView
    private lateinit var subtitle: TextView
    private lateinit var rings: LinearLayout
    private lateinit var bar: CardBar
    private lateinit var disconnect: CardButton
    private lateinit var settingsBtn: CardButton
    private val ringCells = ArrayList<RingCell>(3)

    private class RingCell(val dial: BudRingView, val caption: TextView)

    override fun build(item: IslandItem): View {
        val column = column(14f)
        val top = row(14f)
        art = picture(round = false, corner = 14f)
        top.addView(art, LinearLayout.LayoutParams(dp(56f), dp(56f)))
        val texts = stack(2f)
        name = text(17f, 700)
        subtitle = text(14f, color = MUTED)
        texts.addView(name)
        texts.addView(subtitle)
        top.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        column.addView(top)

        rings = row(10f).apply { gravity = Gravity.CENTER }
        column.addView(rings, LinearLayout.LayoutParams(-1, -2))

        bar = CardBar(context)
        column.addView(bar, LinearLayout.LayoutParams(-1, dp(6f)))

        val actions = row(10f)
        disconnect = button(context.getString(R.string.rr_island_bt_disconnect)) {
            this.item.deviceAddress?.let(window.repository::disconnectBluetooth)
            window.close()
        }
        settingsBtn = button(context.getString(R.string.rr_island_bt_settings)) {
            window.repository.openBluetoothSettings()
            window.dismissNow()
        }
        actions.addView(disconnect, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        actions.addView(settingsBtn, LinearLayout.LayoutParams(0, actionHeightPx, 1f))
        column.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        name.text = item.title
        if (old == null || old.art !== item.art || old.icon !== item.icon) {
            bindPicture(art, item, person = false)
        }
        val bud = item.budBattery
        val summary = bud?.summaryLevel()
        subtitle.text = if (summary != null && bud?.hasPerBud != true) {
            "${context.getString(R.string.rr_island_bt_connected)} · $summary%"
        } else {
            context.getString(R.string.rr_island_bt_connected)
        }
        disconnect.visibility = if (item.deviceAddress != null) View.VISIBLE else View.GONE

        if (bud != null && bud.hasPerBud) {
            bar.visibility = View.GONE
            rings.visibility = View.VISIBLE
            val count = (if (bud.left != null) 1 else 0) +
                (if (bud.right != null) 1 else 0) +
                (if (bud.caseLevel != null) 1 else 0)
            if (ringCells.size != count) {
                rings.removeAllViews()
                ringCells.clear()
                repeat(count) { addRingCell() }
            }
            var idx = 0
            bud.left?.let {
                updateRingCell(idx++, context.getString(R.string.rr_island_left_earbud), it, bud.leftCharging)
            }
            bud.right?.let {
                updateRingCell(idx++, context.getString(R.string.rr_island_right_earbud), it, bud.rightCharging)
            }
            bud.caseLevel?.let {
                updateRingCell(idx++, context.getString(R.string.rr_island_earbuds_case), it, bud.caseCharging)
            }
        } else {
            rings.visibility = View.GONE
            val pct = (summary ?: -1)
            bar.visibility = if (pct in 0..100) View.VISIBLE else View.GONE
            if (pct in 0..100) bar.set(pct / 100f, levelColor(pct))
        }
    }

    override fun onTextColorsChanged() {
        super.onTextColorsChanged()
        ringCells.forEach { it.dial.updateInk(islandInk.charging) }
    }

    private fun addRingCell() {
        val cell = stack(4f).apply { gravity = Gravity.CENTER_HORIZONTAL }
        val dial = BudRingView(context).also { it.updateInk(islandInk.charging) }
        val caption = text(12f, color = MUTED).apply { gravity = Gravity.CENTER }
        cell.addView(dial, LinearLayout.LayoutParams(dp(56f), dp(56f)))
        cell.addView(caption, LinearLayout.LayoutParams(-2, -2))
        rings.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        ringCells += RingCell(dial, caption)
    }

    private fun updateRingCell(index: Int, label: String, level: Int, charging: Boolean) {
        val cell = ringCells[index]
        if (cell.caption.text != label) cell.caption.text = label
        cell.dial.set(level, levelColor(level), charging)
    }

    private fun levelColor(level: Int): Int = when {
        level <= 20 -> RED
        level >= 80 -> EMERALD
        else -> IslandKind.BUDS.color
    }

    /** Static circular battery ring with tabular percent and optional charging bolt. */
    private class BudRingView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val stroke = 5f * density
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = stroke
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = IslandCard.TEXT
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
            fontFeatureSettings = "tnum"
            textSize = 13f * density
        }
        private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = EMERALD
        }
        private val box = RectF()
        private var level = 0
        private var ringColor = Color.WHITE
        private var charging = false

        fun updateInk(color: Int) {
            textPaint.color = if (color == 0) IslandCard.TEXT else color
            invalidate()
        }

        fun set(level: Int, color: Int, charging: Boolean) {
            val clamped = level.coerceIn(0, 100)
            if (this.level == clamped && this.ringColor == color && this.charging == charging) return
            this.level = clamped
            this.ringColor = color
            this.charging = charging
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val r = (min(width, height) - stroke) / 2f
            val cx = width / 2f
            val cy = height / 2f
            box.set(cx - r, cy - r, cx + r, cy + r)
            arcPaint.color = IslandCard.TRACK
            canvas.drawOval(box, arcPaint)
            arcPaint.color = ringColor
            canvas.drawArc(box, -90f, 360f * (level / 100f), false, arcPaint)
            val label = "$level%"
            val baseY = cy - (textPaint.descent() + textPaint.ascent()) / 2f -
                if (charging) 3f * density else 0f
            canvas.drawText(label, cx, baseY, textPaint)
            if (charging) {
                val bolt = CardGlyphs.bolt ?: return
                val s = 10f * density
                boltPaint.style = Paint.Style.FILL
                canvas.save()
                canvas.translate(cx - s / 2f, cy + 5f * density)
                canvas.scale(s / 24f, s / 24f)
                canvas.drawPath(bolt, boltPaint)
                canvas.restore()
            }
        }
    }

    private companion object {
        const val EMERALD = 0xFF34D399.toInt()
    }
}
