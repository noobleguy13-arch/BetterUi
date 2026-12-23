/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.app.Activity
import android.app.AlarmManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.dynamicanimation.animation.DynamicAnimation

/**
 * The standby screen: a big clock with a calendar or a widget of the user's own beside it, dim, on
 * black, over the lock screen. A tap anywhere outside the widget closes it. [StandbyControl]
 * decides when it shows; the settings page opens it as a preview.
 */
class StandbyActivity : Activity() {
    private val prefs by lazy { Prefs.get(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var root: FrameLayout
    private lateinit var body: LinearLayout
    private lateinit var clock: StandbyClock
    private var month: StandbyMonth? = null
    private var host: AppWidgetHost? = null
    private var side: View? = null
    private var minutes = 0
    private var leaving = false

    /** Opened from the settings: stays whatever the charger and the tilt say. */
    var preview = false
        private set

    private val time = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val full = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    clock.battery = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / full
                    clock.charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                }
                else -> {
                    if (i.action == Intent.ACTION_TIME_TICK) minutes++
                    tick()
                }
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        current = this
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val mode = prefs.getString(Prefs.STANDBY_WHEN, Prefs.STANDBY_BOTH)
        requestedOrientation = if (mode == Prefs.STANDBY_CHARGING) ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            screenBrightness = prefs.getInt(Prefs.STANDBY_BRIGHTNESS, 20).coerceIn(1, 100) / 100f
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        AppTheme.load(prefs)
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            setOnClickListener { leave() }
        }
        body = LinearLayout(this)
        root.addView(body, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        clock = StandbyClock(this)
        side = sideView()
        arrange()
        tick()
        registerReceiver(time, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        })
        window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
        // Comes up out of the dark: the clock first, the side a moment behind it.
        for ((i, v) in listOfNotNull(clock, side).withIndex()) {
            v.scaleX = 0.94f
            v.scaleY = 0.94f
            v.alpha = 0f
            v.postDelayed({
                Motion.spring(v, DynamicAnimation.ALPHA, 1f, 0.7f)
                Motion.spring(v, DynamicAnimation.SCALE_X, 1f, 0.7f, 0.1f)
                Motion.spring(v, DynamicAnimation.SCALE_Y, 1f, 0.7f, 0.1f)
            }, 60L + 90L * i)
        }
    }

    private fun sideView(): View? = when (prefs.getString(Prefs.STANDBY_SIDE, Prefs.STANDBY_CALENDAR)) {
        Prefs.STANDBY_WIDGET -> widgetView() ?: StandbyMonth(this).also { month = it }
        Prefs.STANDBY_NOTHING -> null
        else -> StandbyMonth(this).also { month = it }
    }

    /** The user's widget, live while standby is up. Null when it was uninstalled. */
    private fun widgetView(): View? {
        val id = prefs.getInt(Prefs.STANDBY_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id) ?: return null
        val h = AppWidgetHost(this, HOST_ID)
        host = h
        return runCatching { h.createView(this, id, info) }.getOrNull()
    }

    /** Side by side when wide, stacked when tall. */
    private fun arrange() {
        val dm = resources.displayMetrics
        val wide = dm.widthPixels > dm.heightPixels
        body.removeAllViews()
        body.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        body.gravity = Gravity.CENTER
        val p = (36 * dp).toInt()
        body.setPadding(p, p, p, p)
        fun lp(weight: Float) = if (wide) LinearLayout.LayoutParams(0, -1, weight) else LinearLayout.LayoutParams(-1, 0, weight)
        body.addView(clock, lp(1.15f))
        side?.let { v ->
            body.addView(v, lp(1f).apply { if (wide) leftMargin = p else topMargin = p })
            if (v is android.appwidget.AppWidgetHostView) {
                val w = ((if (wide) dm.widthPixels * 0.42f else dm.widthPixels.toFloat()) / dp).toInt() - 36
                val hh = ((if (wide) dm.heightPixels.toFloat() else dm.heightPixels * 0.42f) / dp).toInt() - 72
                @Suppress("DEPRECATION")
                runCatching { v.updateAppWidgetSize(null, w, hh, w, hh) }
            }
        }
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        arrange()
    }

    private fun tick() {
        clock.alarm = getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime ?: 0L
        clock.update()
        month?.update()
        // Burn-in care: everything drifts a few pixels each minute, round and round.
        body.translationX = ((minutes % 7) - 3) * 3f * dp
        body.translationY = (((minutes / 7) % 5) - 2) * 3f * dp
        val limit = prefs.getInt(Prefs.STANDBY_BATTERY_MIN, 10)
        if (!preview && !clock.charging && minutes >= limit) {
            IslandAccessibilityService.instance?.standby?.onTimedOut()
            leave()
        }
    }

    override fun onStart() {
        super.onStart()
        runCatching { host?.startListening() }
    }

    override fun onStop() {
        runCatching { host?.stopListening() }
        super.onStop()
    }

    /** Fades to black, then closes. Safe to call more than once. */
    fun leave() {
        if (leaving) return
        leaving = true
        body.animate().alpha(0f).setDuration(180L).start()
        handler.postDelayed({ finish() }, 190L)
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, android.R.anim.fade_out)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(time) }
        handler.removeCallbacksAndMessages(null)
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PREVIEW = "preview"
        /** Our own id for the widget host, so the ids it hands out stay ours. */
        const val HOST_ID = 3107

        /** The standby screen on show, if any (main thread only). */
        var current: StandbyActivity? = null
            private set
    }
}
