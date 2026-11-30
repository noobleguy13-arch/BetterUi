/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.lawnchair.adjust

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.view.Display
import android.view.View
import com.android.launcher3.R

/**
 * BetterUi Adjust: app-open animation speed and curve, and the Home refresh rate.
 *
 * Rootless: a third-party launcher can't drive the window animation frame by frame, so the tuned
 * animation is a custom activity animation chosen from pre-built resources
 * (res/anim/bu_open_s{speed}_c{curve}_p{pivot}): 5 speeds x 3 curves x a 3x3 grid of start
 * points, so the app grows out of the part of the screen the icon is in.
 */
object Adjust {
    const val KEY_TUNED = "app_open_tuned"
    const val KEY_SPEED = "app_open_speed"
    const val KEY_CURVE = "app_open_curve"
    const val KEY_HIGH_REFRESH = "home_high_refresh"
    const val KEY_UNLOCK_ANIM = "unlock_anim"
    const val KEY_UNLOCK_SPEED = "unlock_speed"
    const val KEY_ICON_SQUEEZE = "icon_squeeze"

    const val CURVE_SMOOTH = 0
    const val CURVE_BOUNCY = 1
    const val CURVE_SNAPPY = 2

    /**
     * iOS-style pull and warp: the window grows out of the icon with its height lagging its
     * width, then settles, while Home is pushed back. Rootless limit: a stock launcher can only
     * scale and fade the app window (no mesh warp of the window pixels), so the "warp" is a
     * non-uniform stretch, not a true rubber-band distortion.
     */
    const val CURVE_IOS = 3

    /** 0..100 speed slider to a multiplier (0.5x..2x, 1x in the middle). */
    fun speedFactor(speed: Int): Float = Math.pow(2.0, (speed.coerceIn(0, 100) - 50) / 50.0).toFloat()

    /** Durations per speed bucket, very slow to very fast (ms), matching res/anim. */
    val DURATIONS = intArrayOf(650, 500, 380, 280, 200)

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("betterui_adjust", Context.MODE_PRIVATE)

    fun speedBucket(speed: Int) = (speed / 20).coerceIn(0, 4)

    /** Custom launch animation for a tap on [v], or null to keep the default. */
    fun launchOptions(activity: Activity, v: View): ActivityOptions? {
        val p = prefs(activity)
        if (!p.getBoolean(KEY_TUNED, true)) return null
        val s = speedBucket(p.getInt(KEY_SPEED, 50))
        val c = p.getInt(KEY_CURVE, CURVE_SMOOTH).coerceIn(0, 3)

        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val metrics = activity.resources.displayMetrics
        val cx = loc[0] + v.width / 2f
        val cy = loc[1] + v.height / 2f
        val col = (cx / metrics.widthPixels * 3).toInt().coerceIn(0, 2)
        val row = (cy / metrics.heightPixels * 3).toInt().coerceIn(0, 2)
        val pivot = row * 3 + col

        val res = activity.resources
        val pkg = res.getResourcePackageName(R.anim.bu_open_s0_c0_p0)
        val enter = res.getIdentifier("bu_open_s${s}_c${c}_p$pivot", "anim", pkg)
        val exitName = if (c == CURVE_IOS) "bu_home_exit_ios_s$s" else "bu_home_exit_s$s"
        val exit = res.getIdentifier(exitName, "anim", pkg)
        if (enter == 0) return null
        if (p.getBoolean(KEY_ICON_SQUEEZE, true)) squeeze(v)
        return ActivityOptions.makeCustomAnimation(activity, enter, exit)
    }

    /** The tapped icon gives a quick squeeze, like it's being pulled into the app. */
    private fun squeeze(v: View) {
        v.animate().cancel()
        v.animate().scaleX(0.86f).scaleY(0.86f).setDuration(110).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setStartDelay(220).setDuration(200).start()
        }.start()
    }

    /** Asks for the display's highest refresh rate while Home is showing (e.g. 120 Hz). */
    fun applyRefreshRate(activity: Activity) {
        val want = prefs(activity).getBoolean(KEY_HIGH_REFRESH, true)
        val display = displayOf(activity) ?: return
        val mode = display.mode
        val id = if (want) {
            display.supportedModes
                .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
                .maxByOrNull { it.refreshRate }?.modeId ?: 0
        } else {
            0
        }
        val lp = activity.window.attributes
        if (lp.preferredDisplayModeId != id) {
            lp.preferredDisplayModeId = id
            activity.window.attributes = lp
        }
    }

    /** The highest refresh rate this display offers, for the label. */
    fun maxRefreshRate(activity: Activity): Int {
        val display = displayOf(activity)
        return display?.supportedModes?.maxOfOrNull { it.refreshRate }?.toInt() ?: 60
    }

    @Suppress("DEPRECATION")
    private fun displayOf(activity: Activity): Display? =
        if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
}
