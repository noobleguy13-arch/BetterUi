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
    const val KEY_CURVE = "app_open_curve_v2"
    const val KEY_HIGH_REFRESH = "home_high_refresh"
    const val KEY_UNLOCK_ANIM = "unlock_anim"
    const val KEY_UNLOCK_SPEED = "unlock_speed"
    const val KEY_ICON_SQUEEZE = "icon_squeeze"
    const val KEY_GLASS_ICONS = "glass_icons_v2"
    const val KEY_GLASS_LEVEL = "glass_level"
    const val KEY_GLASS_DOCK = "glass_dock"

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
    /** One UI: the real app window grows out of the icon (Android's scale-up, system speed). */
    const val CURVE_ONEUI = 4

    /** 0..100 speed slider to a multiplier (0.5x..2x, 1x in the middle). */
    fun speedFactor(speed: Int): Float = Math.pow(2.0, (speed.coerceIn(0, 100) - 50) / 50.0).toFloat()

    /** Durations per speed bucket, very slow to very fast (ms), matching res/anim. */
    val DURATIONS = intArrayOf(650, 500, 380, 280, 200)

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("betterui_adjust", Context.MODE_PRIVATE)

    // ---- liquid glass on Home ----------------------------------------------------------------

    @Volatile private var glassLevel = -1f
    /** Bumped whenever a glass setting changes, so Home knows to redraw. */
    @Volatile var glassVersion = 0
        private set
    private var listening = false
    private val glassListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_GLASS_ICONS || key == KEY_GLASS_LEVEL || key == KEY_GLASS_DOCK) {
            glassLevel = -1f
            glassVersion++
        }
    }

    /** 0 = no glass on icons, up to 1 = strongest. Cheap: called while drawing every icon. */
    @JvmStatic
    fun glassIconLevel(context: Context): Float {
        val cached = glassLevel
        if (cached >= 0f) return cached
        val p = prefs(context)
        if (!listening) {
            p.registerOnSharedPreferenceChangeListener(glassListener)
            listening = true
        }
        val v = if (p.getBoolean(KEY_GLASS_ICONS, false)) p.getInt(KEY_GLASS_LEVEL, 50) / 100f else 0f
        glassLevel = v
        return v
    }

    private var appliedVersion = -1

    /** Applies the dock platter and redraws icons if a glass setting changed. Call on resume. */
    fun applyHomeGlass(launcher: com.android.launcher3.Launcher) {
        glassIconLevel(launcher)
        if (appliedVersion == glassVersion && launcher.hotseat?.getTag(R.id.bu_glass_dock) != null) return
        appliedVersion = glassVersion
        val hotseat = launcher.hotseat ?: return
        val p = prefs(launcher)
        hotseat.post {
            val dock = p.getBoolean(KEY_GLASS_DOCK, false)
            hotseat.background = if (dock) app.lawnchair.glass.GlassPlatter(launcher, hotseat) else null
            hotseat.setTag(R.id.bu_glass_dock, dock)
        }
        invalidateAll(launcher.dragLayer)
    }

    private fun invalidateAll(v: View?) {
        if (v == null) return
        v.invalidate()
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) invalidateAll(v.getChildAt(i))
    }

    fun speedBucket(speed: Int) = (speed / 20).coerceIn(0, 4)

    /** Custom launch animation for a tap on [v], or null to keep the default. */
    fun launchOptions(activity: Activity, v: View): ActivityOptions? =
        launchAnims(activity, v)?.let { (enter, exit) -> ActivityOptions.makeCustomAnimation(activity, enter, exit) }

    private const val KEY_RECENT_APPS = "recent_apps"

    /** Remembers an app launched from Home or Apps, for the search page's "Suggested apps". */
    fun noteLaunch(context: Context, component: android.content.ComponentName?) {
        val c = component?.flattenToString() ?: return
        val p = prefs(context)
        val list = (listOf(c) + recentApps(context)).distinct().take(12)
        p.edit().putString(KEY_RECENT_APPS, list.joinToString("\n")).apply()
    }

    /** Most recent first, flattened component names. */
    fun recentApps(context: Context): List<String> =
        prefs(context).getString(KEY_RECENT_APPS, null)?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()

    /** True when the app should grow out of the tapped icon (the default, like One UI). */
    fun fromIcon(activity: Activity): Boolean {
        val p = prefs(activity)
        return p.getBoolean(KEY_TUNED, true) && p.getInt(KEY_CURVE, CURVE_ONEUI) == CURVE_ONEUI
    }

    /** Android's scale-up from the icon's bounds inside [v]: the app window itself grows out of it. */
    fun fromIconOptions(v: View): ActivityOptions {
        var left = 0
        var top = 0
        var width = v.measuredWidth
        var height = v.measuredHeight
        if (v is com.android.launcher3.BubbleTextView) {
            v.icon?.bounds?.let { b ->
                left = (width - b.width()) / 2
                top = v.paddingTop
                width = b.width()
                height = b.height()
            }
        }
        return ActivityOptions.makeScaleUpAnimation(v, left, top, width, height)
    }

    /** The (enter, exit) animation resources for a tap on [v], or null to keep the default. */
    fun launchAnims(activity: Activity, v: View): Pair<Int, Int>? {
        val p = prefs(activity)
        if (!p.getBoolean(KEY_TUNED, true)) return null
        val s = speedBucket(p.getInt(KEY_SPEED, 50))
        val c = p.getInt(KEY_CURVE, CURVE_ONEUI)
        if (c !in 0..3) return null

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
        return enter to exit
    }

    /** The tapped icon gives a quick squeeze, like it's being pulled into the app. */
    private fun squeeze(v: View) {
        v.animate().cancel()
        v.animate().scaleX(0.86f).scaleY(0.86f).setStartDelay(0).setDuration(110).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setStartDelay(220).setDuration(200).withEndAction {
                // Never leave the icon half-squeezed (e.g. Home came back mid-animation).
                v.scaleX = 1f
                v.scaleY = 1f
                v.animate().setStartDelay(0)
            }.start()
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
