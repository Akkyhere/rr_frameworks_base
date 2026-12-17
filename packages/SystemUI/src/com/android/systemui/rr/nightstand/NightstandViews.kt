/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.nightstand

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.UserHandle
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.res.R
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.NextAlarmController
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.flow.Flow

/** Shared looks for the Nightstand complications: neon ring in the accent, a faint glass slab. */
internal object NightstandLook {
    fun accent(context: Context) = context.getColor(android.R.color.system_accent1_300)

    fun accentLight(context: Context) = context.getColor(android.R.color.system_accent1_200)

    fun motto(context: Context): String =
        Settings.System.getStringForUser(context.contentResolver,
            NightstandController.KEY_MOTTO, UserHandle.USER_CURRENT)
            ?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_MOTTO

    private const val DEFAULT_MOTTO = "RESURRECTED REMIX"

    fun slab(context: Context): GradientDrawable = GradientDrawable().apply {
        cornerRadius = 20f * context.resources.displayMetrics.density
        setColor(0x1AFFFFFF)
        setStroke((context.resources.displayMetrics.density).toInt(), 0x2AFFFFFF)
    }
}

/** A neon ring that fills with the battery level, the percentage inside, a bolt while charging. */
class BatteryRingView(context: Context, private val batteryController: BatteryController) :
    View(context), BatteryController.BatteryStateChangeCallback {
    private val density = resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }
    private val bolt = Path()
    private val bounds = RectF()
    private var level = 100
    private var charging = false
    var dozing = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        batteryController.addCallback(this)
    }

    override fun onDetachedFromWindow() {
        batteryController.removeCallback(this)
        super.onDetachedFromWindow()
    }

    override fun onBatteryLevelChanged(level: Int, pluggedIn: Boolean, charging: Boolean) {
        if (this.level == level && this.charging == charging && contentDescription != null) return
        this.level = level
        this.charging = charging
        contentDescription = context.getString(R.string.stage_battery_description, level)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val stroke = (size * 0.075f).coerceIn(3f * density, 8f * density)
        val cx = width / 2f
        val cy = height / 2f
        val r = size / 2f - stroke
        bounds.set(cx - r, cy - r, cx + r, cy + r)
        val color = if (dozing) Color.WHITE else NightstandLook.accent(context)
        ring.strokeWidth = stroke
        ring.color = ColorUtils.setAlphaComponent(color, if (dozing) 0x40 else 0x2E)
        canvas.drawArc(bounds, 0f, 360f, false, ring)
        if (!dozing) {
            // The glow under the lit part.
            ring.strokeWidth = stroke * 2.2f
            ring.color = ColorUtils.setAlphaComponent(color, 0x22)
            canvas.drawArc(bounds, -90f, 360f * level / 100f, false, ring)
        }
        ring.strokeWidth = stroke
        ring.color = color
        canvas.drawArc(bounds, -90f, 360f * level / 100f, false, ring)
        text.color = Color.WHITE
        text.textSize = size * 0.22f
        val baseline = cy - (text.descent() + text.ascent()) / 2f
        canvas.drawText("$level%", cx, baseline, text)
        if (charging) {
            val s = size * 0.11f
            bolt.rewind()
            bolt.moveTo(cx + s * 0.1f, cy + r * 0.42f)
            bolt.lineTo(cx - s * 0.5f, cy + r * 0.42f + s * 1.4f)
            bolt.lineTo(cx, cy + r * 0.42f + s * 1.4f)
            bolt.lineTo(cx - s * 0.1f, cy + r * 0.42f + s * 2.6f)
            bolt.lineTo(cx + s * 0.5f, cy + r * 0.42f + s * 1.1f)
            bolt.lineTo(cx, cy + r * 0.42f + s * 1.1f)
            bolt.close()
            text.color = color
            canvas.drawPath(bolt, text)
        }
    }
}

/** The next alarm, as "Alarm 6:30" with its icon, or nothing when none is set. */
class NextAlarmView(context: Context, private val nextAlarmController: NextAlarmController) :
    LinearLayout(context), NextAlarmController.NextAlarmChangeCallback {
    private val icon = ImageView(context)
    private val label = android.widget.TextView(context)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        background = NightstandLook.slab(context)
        val pad = (10 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad / 2, pad, pad / 2)
        icon.setImageResource(R.drawable.ic_alarm)
        icon.imageTintList = android.content.res.ColorStateList.valueOf(NightstandLook.accent(context))
        val iconSize = (18 * resources.displayMetrics.density).toInt()
        addView(icon, LayoutParams(iconSize, iconSize).apply { marginEnd = pad / 2 })
        label.setTextColor(Color.WHITE)
        label.textSize = 14f
        label.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        label.isSingleLine = true
        addView(label)
    }

    var dozing = false
        set(value) {
            if (field == value) return
            field = value
            background = if (value) null else NightstandLook.slab(context)
            icon.imageTintList = android.content.res.ColorStateList.valueOf(
                if (value) Color.WHITE else NightstandLook.accent(context))
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        nextAlarmController.addCallback(this)
    }

    override fun onDetachedFromWindow() {
        nextAlarmController.removeCallback(this)
        super.onDetachedFromWindow()
    }

    override fun onNextAlarmChanged(nextAlarm: AlarmManager.AlarmClockInfo?) {
        if (nextAlarm == null) {
            visibility = GONE
            return
        }
        visibility = VISIBLE
        val calendar = Calendar.getInstance().apply { timeInMillis = nextAlarm.triggerTime }
        val pattern = if (DateFormat.is24HourFormat(context)) "EEE HH:mm" else "EEE h:mm a"
        label.text = DateFormat.format(pattern, calendar)
        contentDescription = context.getString(R.string.stage_alarm_description, label.text)
    }
}

/** Standby Motto: the motto in the accent, one line under the clock. */
class MottoView(context: Context) : TextView(context) {
    init {
        setTextColor(NightstandLook.accentLight(context))
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.14f
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        text = NightstandLook.motto(context)
    }
}

/**
 * Modernist Split: the hour over the minute on the left, a rule in the accent, and the motto and
 * the battery level beside it. Drawn once a minute, a little off the last place each time.
 */
class SplitClockView(context: Context, private val batteryController: BatteryController) :
    View(context), BatteryController.BatteryStateChangeCallback {
    private val density = resources.displayMetrics.density
    private val digits = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val rule = Paint()
    private val motto = NightstandLook.motto(context)
    private var level = 100
    private var receiverRegistered = false
    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = invalidate()
    }

    fun followDozeTimeTick(tick: Flow<Long>) {
        repeatWhenAttached {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                tick.collect { invalidate() }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        batteryController.addCallback(this)
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            context.registerReceiver(timeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    override fun onDetachedFromWindow() {
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(timeReceiver) }
            receiverRegistered = false
        }
        batteryController.removeCallback(this)
        super.onDetachedFromWindow()
    }

    override fun onBatteryLevelChanged(level: Int, pluggedIn: Boolean, charging: Boolean) {
        if (this.level == level) return
        this.level = level
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        digits.textSize = width * DIGITS
        val height = -digits.ascent() + digits.textSize * LINE + RULE_BELOW_DP * density
        setMeasuredDimension(width, ceil(height).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val now = Calendar.getInstance()
        val minute = now.get(Calendar.MINUTE)
        canvas.translate((minute % 5 - 2) * density, (minute % 3 - 1) * density)
        val left = width * SIDE
        val split = width * SPLIT
        digits.textSize = width * DIGITS
        val hourBase = -digits.ascent()
        val minuteBase = hourBase + digits.textSize * LINE
        val hours = if (DateFormat.is24HourFormat(context)) "HH" else "hh"
        digits.color = Color.WHITE
        canvas.drawText(DateFormat.format(hours, now).toString(), left, hourBase, digits)
        digits.color = NightstandLook.accentLight(context)
        canvas.drawText(DateFormat.format("mm", now).toString(), left, minuteBase, digits)
        rule.color = NightstandLook.accent(context)
        canvas.drawRect(split, 0f, split + 2f * density, minuteBase + RULE_BELOW_DP * density, rule)

        val right = split + 10f * density
        label.color = MOTTO_COLOR
        label.letterSpacing = 0.1f
        label.textSize = 10f * density
        val fitted = TextUtils.ellipsize(motto, label, max(1f, width - left - right),
            TextUtils.TruncateAt.END)
        canvas.drawText(fitted, 0, fitted.length, right, 14f * density, label)
        label.color = Color.WHITE
        label.letterSpacing = 0f
        label.textSize = 14f * density
        canvas.drawText("$level%", right, minuteBase - 4f * density, label)
    }

    private companion object {
        const val SIDE = 0.1f
        const val SPLIT = 0.56f
        const val DIGITS = 0.26f
        const val LINE = 0.92f
        const val RULE_BELOW_DP = 8f
        const val MOTTO_COLOR = 0xCCFFFFFF.toInt()
    }
}
