/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.format.DateFormat
import android.view.Choreographer
import android.view.View
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The big clock, with the date above it and the battery and next alarm below. */
class StandbyClock(context: Context) : View(context), Choreographer.FrameCallback {
    private val dp = resources.displayMetrics.density
    var look = StandbyLook(Prefs.get(context))
        set(v) {
            field = v
            style()
        }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        // Equal-width digits, so nothing shifts sideways as the time changes.
        fontFeatureSettings = "tnum"
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    init { style() }

    private fun style() {
        big.typeface = look.face(look.clockWeight)
        big.color = look.clockColor
        small.typeface = look.face(500)
        invalidate()
    }

    private var now = ""
    private var was = ""
    private var date = ""
    /** 0 the old digits, 1 the new ones. */
    private val roll = Spring(1f, epsilon = 0.002f).apply { tune(0.6f, 0.18f) }
    private var last = 0L

    var alarm = 0L
    var battery = -1
        set(v) { field = v; invalidate() }
    var charging = false
        set(v) { field = v; invalidate() }

    fun update() {
        val d = Date()
        val h24 = DateFormat.is24HourFormat(context)
        val t = DateFormat.format(if (h24) "HH:mm" else "h:mm", d).toString()
        date = DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM"), d).toString()
        if (t != now) {
            was = now
            now = t
            if (was.length == now.length && isAttachedToWindow) {
                roll.snapTo(0f)
                roll.target = 1f
                last = 0L
                Choreographer.getInstance().removeFrameCallback(this)
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                roll.snapTo(1f)
            }
        }
        contentDescription = "$now, $date"
        invalidate()
    }

    /** Sizes [small] to a share of the clock, or smaller when a long language needs the room. */
    private fun fit(t: String, share: Float) {
        small.textSize = (14f * dp).coerceAtLeast(big.textSize / look.clockSize * share) * look.textSize
        val w = small.measureText(t)
        if (w > width) small.textSize *= width / w
    }

    override fun doFrame(t: Long) {
        val dt = if (last == 0L) 1f / 120f else ((t - last) / 1e9f).coerceIn(0f, 0.05f)
        last = t
        if (roll.step(dt)) Choreographer.getInstance().postFrameCallback(this)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(this)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (now.isEmpty() || width == 0) return
        big.textSize = 100f
        // The widest digit: fonts without equal-width digits would overlap on the width of a 0.
        val digit = ('0'..'9').maxOf { big.measureText(it.toString()) }
        val colon = big.measureText(":") * 1.1f
        fun total(k: Float) = now.sumOf { (if (it == ':') colon else digit).toDouble() }.toFloat() * k
        val k = minOf(width / total(1f), height * 0.62f / 100f).coerceAtMost(4f * dp) * look.clockSize
        big.textSize = 100f * k
        val fm = big.fontMetrics
        val cx = width / 2f
        val capH = -fm.ascent * 0.78f
        val base = height / 2f + capH / 2f
        if (look.date) {
            fit(date, 0.13f)
            small.color = look.textColor
            canvas.drawText(date, cx, base - capH - small.textSize * 0.9f, small)
        }

        var x = cx - total(k) / 2f
        val r = roll.value
        for (i in now.indices) {
            val c = now[i]
            val w = (if (c == ':') colon else digit) * k
            val old = was.getOrNull(i)
            if (r < 1f && was.length == now.length && old != null && old != c) {
                // Only the digits that change roll: the old one lifts away, the new one rises in.
                val a = r.coerceIn(0f, 1f)
                val d = big.textSize * 0.28f
                big.alpha = (255 * (1f - a) * (1f - a)).toInt()
                canvas.drawText(old.toString(), x + w / 2f, base - d * r, big)
                big.alpha = (255 * a).toInt()
                canvas.drawText(c.toString(), x + w / 2f, base + d * (1f - r), big)
                big.color = look.clockColor
            } else {
                canvas.drawText(c.toString(), x + w / 2f, base, big)
            }
            x += w
        }

        val foot = buildList {
            if (look.battery && battery >= 0) add(if (charging) tr(R.string.charging_2, battery) else "$battery%")
            if (look.alarm && alarm > 0L) add(tr(R.string.alarm, DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), if (DateFormat.is24HourFormat(context)) "EEEHHmm" else "EEEhmma"), alarm)))
        }.joinToString("  ·  ")
        var y = base
        for ((i, line) in listOf(look.note, foot).filter { it.isNotEmpty() }.withIndex()) {
            fit(line, 0.1f)
            small.color = look.textColor
            // The battery and alarm line stays quieter than the user's own words.
            small.alpha = if (line === foot) 165 else 255
            y += small.textSize * (if (i == 0) 2.1f else 1.5f)
            canvas.drawText(line, cx, y, small)
        }
    }
}

/** This month, with today marked. Weeks start on the day the phone's region starts them. */
class StandbyMonth(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
    }
    var look = StandbyLook(Prefs.get(context))
        set(v) {
            field = v
            regular = v.face(500)
            bold = v.face(700)
            invalidate()
        }
    private var regular = look.face(500)
    private var bold = look.face(700)
    private var month = ""
    private var names = emptyList<String>()
    private var lead = 0
    private var days = 0
    private var today = 0
    private var first = Calendar.SUNDAY

    fun update() {
        val c = Calendar.getInstance()
        today = c.get(Calendar.DAY_OF_MONTH)
        days = c.getActualMaximum(Calendar.DAY_OF_MONTH)
        month = DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMMyyyy"), c).toString()
        first = c.firstDayOfWeek
        val dows = java.text.DateFormatSymbols.getInstance().shortWeekdays
        names = (0 until 7).map { dows[(first - 1 + it) % 7 + 1].take(3) }
        c.set(Calendar.DAY_OF_MONTH, 1)
        lead = (c.get(Calendar.DAY_OF_WEEK) - first + 7) % 7
        contentDescription = month
        invalidate()
    }

    private fun faint(alpha: Int) = (look.monthColor and 0xFFFFFF) or (alpha shl 24)

    /** Black or white, whichever reads better on today's circle. */
    private fun onToday() = if (Color.luminance(look.todayColor) > 0.4f) Color.BLACK else Color.WHITE

    override fun onDraw(canvas: Canvas) {
        if (days == 0) return
        val rows = (lead + days + 6) / 7
        // Title row, weekday row, then the weeks, in square-ish cells centred in the space.
        val cell = minOf(width / 7f, height / (rows + 2.2f), 56f * dp) * look.monthSize
        val left = (width - cell * 7) / 2f
        val top = (height - cell * (rows + 2.2f)) / 2f
        p.typeface = bold
        p.textSize = cell * 0.46f
        p.color = look.monthColor
        p.textAlign = Paint.Align.LEFT
        canvas.drawText(month, left + cell * 0.2f, top + cell * 0.75f, p)
        p.textAlign = Paint.Align.CENTER
        p.typeface = regular
        p.textSize = cell * 0.28f
        p.color = faint(0x80)
        for (i in 0 until 7) canvas.drawText(names[i], left + cell * (i + 0.5f), top + cell * 1.8f, p)
        p.textSize = cell * 0.38f
        for (d in 1..days) {
            val n = lead + d - 1
            val x = left + cell * (n % 7 + 0.5f)
            val y = top + cell * (2.2f + n / 7 + 0.5f)
            if (d == today) {
                p.color = look.todayColor
                canvas.drawCircle(x, y, cell * 0.4f, p)
            }
            p.typeface = if (d == today) bold else regular
            p.color = if (d == today) onToday() else faint(if (d < today) 0x66 else 0xD9)
            canvas.drawText(d.toString(), x, y - (p.ascent() + p.descent()) / 2f, p)
        }
    }
}
