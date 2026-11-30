/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.aod

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import com.android.systemui.CoreStartable
import com.android.systemui.broadcast.BroadcastDispatcher
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.rr.nightstand.NightstandController
import com.android.systemui.statusbar.phone.DozeServiceHost
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.tuner.TunerService
import com.android.systemui.util.AlarmTimeout
import java.util.Calendar
import javax.inject.Inject

@SysUISingleton
class AodScheduleController
@Inject
constructor(
    private val context: Context,
    private val tunerService: TunerService,
    private val batteryController: BatteryController,
    private val broadcastDispatcher: BroadcastDispatcher,
    private val dozeServiceHost: DozeServiceHost,
    alarmManager: AlarmManager,
) : CoreStartable, TunerService.Tunable {
    private val handler = Handler(Looper.getMainLooper())
    private val resolver = context.contentResolver
    private val nextEdge = AlarmTimeout(alarmManager, { evaluate() }, TAG, handler)
    private val alwaysOnDefault =
        if (context.resources.getBoolean(com.android.internal.R.bool.config_dozeAlwaysOnEnabled)) 1
        else 0

    private var mode = 0
    private var from = DEFAULT_FROM
    private var to = DEFAULT_TO
    private var nightstand = false
    private var active = false
    private var flipping = false
    private var started = false

    private val batteryCallback = object : BatteryController.BatteryStateChangeCallback {
        override fun onPowerSaveChanged(isPowerSave: Boolean) {
            evaluate()
        }
    }

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            evaluate()
        }
    }

    override fun start() {
        tunerService.addTunable(this, MODE_KEY, FROM_KEY, TO_KEY, NIGHTSTAND_KEY,
            Settings.Secure.DOZE_ALWAYS_ON)
        started = true
        batteryController.addCallback(batteryCallback)
        broadcastDispatcher.registerReceiverWithHandler(
            timeReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            },
            handler,
        )
        evaluate()
    }

    override fun onTuningChanged(key: String?, newValue: String?) {
        if (key != Settings.Secure.DOZE_ALWAYS_ON) {
            if (started) evaluate()
        } else if (flipping) {
            flipping = false
            dozeServiceHost.fireAlwaysOnChanged()
        }
    }

    private fun read() {
        mode = system(KEY_MODE, 0)
        from = system(KEY_FROM, DEFAULT_FROM)
        to = system(KEY_TO, DEFAULT_TO)
        nightstand = system(NightstandController.KEY_ACTIVE, 0) == 1
        active = system(KEY_ACTIVE, 0) == 1
    }

    private fun system(key: String, def: Int) =
        Settings.System.getIntForUser(resolver, key, def, UserHandle.USER_CURRENT)

    private fun evaluate() {
        nextEdge.cancel()
        read()
        if (mode != SCHEDULED) {
            if (active) {
                // Nightstand saved the schedule's forced value; let it finish before restoring.
                if (nightstand && mode == MODE_SETTINGS) return
                forget(mode == MODE_SETTINGS)
            }
            return
        }
        if (nightstand || batteryController.isAodPowerSave) return
        val wanted = inWindow()
        if (wanted != active) set(wanted)
        nextEdge.schedule(untilNextEdge(), AlarmTimeout.MODE_RESCHEDULE_IF_SCHEDULED)
    }

    private fun inWindow(): Boolean {
        val now = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
        return if (from <= to) now in from until to else now >= from || now < to
    }

    private fun untilNextEdge(): Long {
        val now = Calendar.getInstance()
        val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val edge = listOf(from, to).minOf { if (it > minute) it else it + 24 * 60 }
        val at = now.clone() as Calendar
        if (edge >= 24 * 60) at.add(Calendar.DAY_OF_YEAR, 1)
        at.set(Calendar.HOUR_OF_DAY, edge / 60 % 24)
        at.set(Calendar.MINUTE, edge % 60)
        at.set(Calendar.SECOND, 1)
        at.set(Calendar.MILLISECOND, 0)
        return at.timeInMillis - now.timeInMillis
    }

    private fun set(on: Boolean) {
        active = on
        Log.i(TAG, "Scheduled always-on display ${if (on) "on" else "off"}")
        if (on) {
            Settings.System.putIntForUser(resolver, KEY_PREV, alwaysOn(), UserHandle.USER_CURRENT)
            flip(1)
        } else {
            restore()
        }
        Settings.System.putIntForUser(resolver, KEY_ACTIVE, if (on) 1 else 0, UserHandle.USER_CURRENT)
    }

    private fun forget(restorePrevious: Boolean) {
        active = false
        if (restorePrevious) restore()
        Settings.System.putIntForUser(resolver, KEY_ACTIVE, 0, UserHandle.USER_CURRENT)
    }

    private fun restore() {
        if (Settings.System.getIntForUser(resolver, KEY_PREV, 1, UserHandle.USER_CURRENT) == 0) {
            flip(0)
        }
    }

    private fun alwaysOn() = Settings.Secure.getIntForUser(
        resolver, Settings.Secure.DOZE_ALWAYS_ON, alwaysOnDefault, UserHandle.USER_CURRENT
    )

    private fun flip(value: Int) {
        if (alwaysOn() == value) return
        flipping = true
        Settings.Secure.putIntForUser(resolver, Settings.Secure.DOZE_ALWAYS_ON, value, UserHandle.USER_CURRENT)
    }

    companion object {
        private const val TAG = "AodSchedule"
        private const val KEY_MODE = "rr_aod_mode"
        private const val KEY_FROM = "rr_aod_from"
        private const val KEY_TO = "rr_aod_to"
        private const val KEY_ACTIVE = "rr_aod_active"
        private const val KEY_PREV = "rr_aod_prev"
        private const val MODE_KEY = "system:" + KEY_MODE
        private const val FROM_KEY = "system:" + KEY_FROM
        private const val TO_KEY = "system:" + KEY_TO
        private const val NIGHTSTAND_KEY = "system:" + NightstandController.KEY_ACTIVE
        private const val MODE_SETTINGS = 0
        private const val SCHEDULED = 2
        private const val DEFAULT_FROM = 7 * 60
        private const val DEFAULT_TO = 23 * 60
    }
}
