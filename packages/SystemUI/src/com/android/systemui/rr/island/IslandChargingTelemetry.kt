/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.android.settingslib.fuelgauge.BatteryStatus
import com.android.systemui.res.R
import kotlin.math.abs

data class IslandChargingDetail(
    val label: String,
    val value: String,
    val unit: String,
)

data class IslandChargingSnapshot(
    val level: Int,
    val plugged: Boolean,
    val charging: Boolean,
    val wireless: Boolean,
    val etaMs: Long,
    val details: List<IslandChargingDetail>,
)

/** Reads charging telemetry from BatteryStatus and BatteryManager on demand. */
object IslandChargingTelemetry {
    fun read(context: Context, intent: Intent? = null): IslandChargingSnapshot? {
        val sticky = intent ?: context.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val status = BatteryStatus(sticky)
        val bm = context.getSystemService(BatteryManager::class.java)
        val etaMs = if (status.isPluggedIn && !status.isCharged) {
            runCatching { bm?.computeChargeTimeRemaining() ?: -1L }.getOrDefault(-1L)
        } else {
            -1L
        }
        val details = if (status.isPluggedIn) extractDetails(context, sticky, status, bm) else emptyList()
        return IslandChargingSnapshot(
            level = status.level.coerceIn(0, 100),
            plugged = status.isPluggedIn,
            charging = status.status == BatteryManager.BATTERY_STATUS_CHARGING,
            wireless = status.isPluggedInWireless,
            etaMs = etaMs,
            details = details,
        )
    }

    private fun extractDetails(
        context: Context,
        intent: Intent,
        status: BatteryStatus,
        bm: BatteryManager?,
    ): List<IslandChargingDetail> {
        val locale = context.resources.configuration.locales[0]
        val maxVoltageUv = intent.getIntExtra(BatteryManager.EXTRA_MAX_CHARGING_VOLTAGE, -1)
        val liveVoltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
        val voltageV = when {
            maxVoltageUv > 0 -> maxVoltageUv / 1_000_000f
            liveVoltageMv > 0 -> liveVoltageMv / 1000f
            else -> 0f
        }

        val liveRaw = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        val liveMa = if (liveRaw != 0 && liveRaw != Int.MIN_VALUE) {
            val a = abs(liveRaw)
            if (a > 20_000) a / 1000f else a.toFloat()
        } else {
            0f
        }
        val currentMa = when {
            status.maxChargingCurrent > 0 -> status.maxChargingCurrent / 1000f
            liveMa > 0f -> liveMa
            else -> 0f
        }

        val oemWatts = intent.getIntExtra(BatteryManager.EXTRA_OEM_CHARGER_WATTS, 0)
        val powerW = when {
            oemWatts > 0 -> oemWatts.toFloat()
            status.maxChargingWattage > 0 && maxVoltageUv > 0 -> status.maxChargingWattage / 1_000_000f
            currentMa > 0f && voltageV > 0f -> (currentMa * voltageV) / 1000f
            else -> 0f
        }

        return buildList {
            if (powerW > 0f) {
                add(IslandChargingDetail(
                    label = context.getString(R.string.rr_island_charging_power),
                    value = String.format(locale, "%.1f", powerW),
                    unit = "W",
                ))
            }
            if (currentMa > 0f) {
                val useAmps = currentMa >= 1000f
                add(IslandChargingDetail(
                    label = context.getString(R.string.rr_island_charging_current),
                    value = String.format(locale, if (useAmps) "%.1f" else "%.0f",
                        if (useAmps) currentMa / 1000f else currentMa),
                    unit = if (useAmps) "A" else "mA",
                ))
            }
            if (voltageV > 0f) {
                add(IslandChargingDetail(
                    label = context.getString(R.string.rr_island_charging_voltage),
                    value = String.format(locale, "%.1f", voltageV),
                    unit = "V",
                ))
            }
            if (status.temperature > 0) {
                add(IslandChargingDetail(
                    label = context.getString(R.string.rr_island_charging_temperature),
                    value = String.format(locale, "%.1f", status.temperature / 10f),
                    unit = "°C",
                ))
            }
        }
    }
}
