/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.android.internal.rr.BypassChargeController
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
    val bypassState: Int = BypassChargeController.STATE_OFF,
    val socLimitEnabled: Boolean = false,
    val socLimit: Int = BypassChargeController.SOC_LIMIT_DEFAULT,
    val cycleCount: Int = -1,
    val healthPercent: Int = -1,
)

data class IslandBatteryWear(val cycleCount: Int, val healthPercent: Int)

/** Reads charging telemetry from BatteryStatus and BatteryManager on demand. */
object IslandChargingTelemetry {
    fun readWear(context: Context, intent: Intent?): IslandBatteryWear = IslandBatteryWear(
        BypassChargeController.readBatteryCycleCount(intent),
        BypassChargeController.readBatteryHealthPercent(context),
    )

    fun read(context: Context, intent: Intent?, wear: IslandBatteryWear): IslandChargingSnapshot? {
        val sticky = intent ?: context.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val status = BatteryStatus(sticky)
        val bm = context.getSystemService(BatteryManager::class.java)
        val bypassState = BypassChargeController.getState(context)
        val socLimitEnabled = BypassChargeController.isSupported(context) &&
            BypassChargeController.isSocLimitEnabled(context)
        val socLimit = BypassChargeController.getSocLimit(context)
        val cycleCount = wear.cycleCount
        val healthPercent = wear.healthPercent
        val etaMs = if (status.isPluggedIn && !status.isCharged
                && bypassState == BypassChargeController.STATE_OFF) {
            runCatching { bm?.computeChargeTimeRemaining() ?: -1L }.getOrDefault(-1L)
        } else {
            -1L
        }
        val details = if (status.isPluggedIn) {
            extractDetails(context, sticky, status, bm, bypassState, socLimitEnabled, socLimit,
                cycleCount, healthPercent)
        } else {
            emptyList()
        }
        return IslandChargingSnapshot(
            level = status.level.coerceIn(0, 100),
            plugged = status.isPluggedIn,
            charging = status.status == BatteryManager.BATTERY_STATUS_CHARGING,
            wireless = status.isPluggedInWireless,
            etaMs = etaMs,
            details = details,
            bypassState = bypassState,
            socLimitEnabled = socLimitEnabled,
            socLimit = socLimit,
            cycleCount = cycleCount,
            healthPercent = healthPercent,
        )
    }

    private fun extractDetails(
        context: Context,
        intent: Intent,
        status: BatteryStatus,
        bm: BatteryManager?,
        bypassState: Int,
        socLimitEnabled: Boolean,
        socLimit: Int,
        cycleCount: Int,
        healthPercent: Int,
    ): List<IslandChargingDetail> {
        val locale = context.resources.configuration.locales[0]
        val maxVoltageUv = intent.getIntExtra(BatteryManager.EXTRA_MAX_CHARGING_VOLTAGE, -1)
        val liveVoltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
        val voltageV = when {
            maxVoltageUv > 0 -> maxVoltageUv / 1_000_000f
            liveVoltageMv > 0 -> liveVoltageMv / 1000f
            else -> 0f
        }

        val currentMa = if (status.maxChargingCurrent > 0) {
            status.maxChargingCurrent / 1000f
        } else {
            liveCurrentMa(bm)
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
            if (socLimitEnabled || bypassState != BypassChargeController.STATE_OFF) {
                val limitValue = if (socLimitEnabled) {
                    "$socLimit%"
                } else {
                    context.getString(R.string.rr_island_charging_bypass_short)
                }
                add(IslandChargingDetail(
                    label = context.getString(R.string.rr_island_charging_limit),
                    value = limitValue,
                    unit = "",
                ))
            }
            if (healthPercent > 0 || cycleCount >= 0) {
                add(IslandChargingDetail(
                    label = context.getString(R.string.rr_island_charging_health),
                    value = if (healthPercent > 0) "$healthPercent%" else BypassChargeController.METRIC_UNAVAILABLE,
                    unit = "",
                ))
                add(IslandChargingDetail(
                    label = context.getString(R.string.rr_island_charging_cycles),
                    value = if (cycleCount >= 0) "$cycleCount" else BypassChargeController.METRIC_UNAVAILABLE,
                    unit = "",
                ))
            }
        }
    }

    private fun liveCurrentMa(bm: BatteryManager?): Float {
        val raw = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        if (raw == 0 || raw == Int.MIN_VALUE) return 0f
        val a = abs(raw)
        return if (a > 20_000) a / 1000f else a.toFloat()
    }
}
