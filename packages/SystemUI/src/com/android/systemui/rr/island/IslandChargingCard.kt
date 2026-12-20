/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import com.android.systemui.rr.island.render.IslandTextRole

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.android.internal.rr.BypassChargeController
import com.android.settingslib.utils.StringUtil
import com.android.systemui.res.R
import java.text.NumberFormat

/** Expanded charging card: percentage, progress bar, ETA, and telemetry tiles. */
class ChargingCard : IslandCard() {
    private lateinit var percent: TextView
    private lateinit var status: TextView
    private lateinit var eta: TextView
    private lateinit var bar: CardBar
    private lateinit var grid: LinearLayout
    private val tileCells = ArrayList<TileCell>(6)
    private var registered = false
    private val main = Handler(Looper.getMainLooper())
    private var last: IslandChargingSnapshot? = null
    private var lastIntent: Intent? = null
    private var wear: IslandBatteryWear? = null

    private class TileCell(val label: TextView, val value: TextView)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh(intent)
    }

    private val bypassObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = refresh(null)
    }

    private fun refresh(intent: Intent?) {
        window.repository.bgExecutor.execute {
            if (intent != null) lastIntent = intent
            val w = wear
                ?: IslandChargingTelemetry.readWear(context, lastIntent).also { wear = it }
            val snap = IslandChargingTelemetry.read(context, lastIntent, w) ?: return@execute
            main.post {
                if (!registered) return@post
                last = snap
                bindTelemetry(snap)
            }
        }
    }

    override fun build(item: IslandItem): View {
        val column = column(14f)
        val top = row(12f)
        val left = stack(2f)
        status = text(17f, 700, role = IslandTextRole.CHARGING)
        eta = text(13.5f, color = MUTED, role = IslandTextRole.CHARGING)
        left.addView(status)
        left.addView(eta)
        top.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        percent = text(32f, 800, EMERALD, role = IslandTextRole.CHARGING).apply {
            fontFeatureSettings = "tnum"
            gravity = Gravity.END
        }
        top.addView(percent)
        column.addView(top)

        bar = CardBar(context)
        column.addView(bar, LinearLayout.LayoutParams(-1, dp(8f)))

        grid = stack(8f)
        column.addView(grid, LinearLayout.LayoutParams(-1, -2))

        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            Context.RECEIVER_EXPORTED)
        val resolver = context.contentResolver
        resolver.registerContentObserver(
            Settings.Global.getUriFor(BypassChargeController.KEY_STATE), false, bypassObserver)
        resolver.registerContentObserver(
            Settings.System.getUriFor(BypassChargeController.KEY_SOC_LIMIT_ENABLED),
            false, bypassObserver, UserHandle.USER_ALL)
        resolver.registerContentObserver(
            Settings.System.getUriFor(BypassChargeController.KEY_SOC_LIMIT),
            false, bypassObserver, UserHandle.USER_ALL)
        registered = true
        return column
    }

    override fun bind(old: IslandItem?, item: IslandItem) {
        val snap = last
        if (snap != null) {
            bindTelemetry(snap)
        } else {
            status.text = item.title
            eta.text = item.text
            eta.visibility = if (item.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            percent.text = item.shortText ?: ""
            bar.set(item.progress.coerceAtLeast(0f), EMERALD)
            grid.visibility = View.GONE
        }
    }

    override fun onClose() {
        if (registered) {
            registered = false
            runCatching { context.unregisterReceiver(receiver) }
            runCatching { context.contentResolver.unregisterContentObserver(bypassObserver) }
        }
    }

    private fun bindTelemetry(snap: IslandChargingSnapshot) {
        val bypassActive = snap.bypassState != BypassChargeController.STATE_OFF
        val socHeld = snap.bypassState == BypassChargeController.STATE_SOC_LIMIT
        val accent = when {
            bypassActive -> CYAN
            snap.level <= 20 -> RED
            else -> EMERALD
        }
        percent.text = NumberFormat.getPercentInstance().format(snap.level / 100.0)
        styleLabel(percent, IslandTextRole.CHARGING, accent)
        bar.set(snap.level / 100f, accent)

        status.text = when {
            socHeld -> context.getString(R.string.rr_island_charging_soc_limit_held, snap.socLimit)
            bypassActive -> context.getString(R.string.rr_island_charging_bypass_active)
            snap.level >= 100 || !snap.charging -> context.getString(R.string.now_bar_charged)
            snap.wireless -> context.getString(R.string.rr_island_charging_wireless)
            else -> context.getString(R.string.now_bar_charging, snap.level)
        }
        val etaText = if (bypassActive) {
            context.getString(R.string.rr_island_charging_bypass_desc)
        } else {
            val baseEta = if (snap.etaMs > 0L && snap.charging && snap.level < 100) {
                context.getString(R.string.now_bar_full_in,
                    StringUtil.formatElapsedTime(context, snap.etaMs.toDouble(), false, true))
            } else {
                item.text?.toString()
            }
            if (snap.socLimitEnabled && snap.socLimit < BypassChargeController.SOC_LIMIT_MAX) {
                val badge = context.getString(R.string.rr_island_charging_soc_limit_badge, snap.socLimit)
                if (baseEta.isNullOrEmpty()) badge else "$baseEta \u00b7 $badge"
            } else {
                baseEta
            }
        }
        eta.text = etaText
        eta.visibility = if (etaText.isNullOrEmpty()) View.GONE else View.VISIBLE

        val details = snap.details
        if (details.isEmpty()) {
            grid.visibility = View.GONE
            return
        }
        grid.visibility = View.VISIBLE
        val sameLayout = tileCells.size == details.size &&
            details.indices.all { tileCells[it].label.text == details[it].label }
        if (sameLayout) {
            for (i in details.indices) {
                val d = details[i]
                tileCells[i].value.text = formatDetailValue(d)
            }
            return
        }
        grid.removeAllViews()
        tileCells.clear()
        for (i in details.indices step 2) {
            val row = row(8f)
            row.addView(tile(details[i]), LinearLayout.LayoutParams(0, -2, 1f))
            if (i + 1 < details.size) {
                row.addView(tile(details[i + 1]), LinearLayout.LayoutParams(0, -2, 1f))
            } else {
                row.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
            }
            grid.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun formatDetailValue(detail: IslandChargingDetail): String =
        if (detail.unit.isEmpty()) detail.value else "${detail.value} ${detail.unit}"

    private fun tile(detail: IslandChargingDetail): View {
        val box = stack(2f).apply {
            setPadding(dp(12f * padScale), dp(10f * padScale), dp(12f * padScale), dp(10f * padScale))
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(BUTTON)
            }
        }
        val label = text(12f, color = MUTED).apply { text = detail.label }
        val value = text(16f, 700, TEXT, role = IslandTextRole.CHARGING).apply {
            fontFeatureSettings = "tnum"
            text = formatDetailValue(detail)
        }
        tileCells += TileCell(label, value)
        box.addView(label)
        box.addView(value)
        return box
    }

    private companion object {
        const val EMERALD = 0xFF34D399.toInt()
        const val CYAN = 0xFF38BDF8.toInt()
    }
}
