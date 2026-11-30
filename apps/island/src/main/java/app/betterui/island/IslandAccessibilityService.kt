/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * Hosts the island and the control panel as accessibility overlays. Rootless: an enabled
 * accessibility service may draw TYPE_ACCESSIBILITY_OVERLAY windows above the status bar.
 *
 * The island uses two windows: a large one that only draws (never takes touches) and a small,
 * invisible one sized to whatever can be tapped right now, so the rest of the screen stays usable.
 */
class IslandAccessibilityService : AccessibilityService() {

    private lateinit var wm: WindowManager
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private val dp get() = resources.displayMetrics.density

    private lateinit var media: MediaWatcher
    private var island: IslandView? = null
    private var touchView: View? = null
    private var triggerView: View? = null
    private var panel: ControlPanel? = null
    private val touchRect = Rect()

    private val recheck = Runnable { updateIsland() }
    private val autoClose = Runnable { island?.close() }
    private val listenerConnected: () -> Unit = {
        if (media.start()) updateIsland()
    }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        updateGeometry()
        updateIsland()
        updateTrigger()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WindowManager::class.java)
        prefs = Prefs.get(this)
        media = MediaWatcher(this) {
            updateIsland()
            panel?.onMediaChanged()
        }
        panel = ControlPanel(this, media)
        addIslandWindows()
        updateGeometry()
        updateTrigger()
        if (!media.start()) Hub.onListenerConnected(listenerConnected)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        updateIsland()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        Hub.remove(listenerConnected)
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        if (::media.isInitialized) media.stop()
        panel?.hideNow()
        listOfNotNull(island, touchView, triggerView).forEach { runCatching { wm.removeView(it) } }
        island = null
        touchView = null
        triggerView = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateGeometry()
        updateIsland()
        updateTrigger()
    }

    // ---- windows -----------------------------------------------------------------------------

    private fun overlayParams(width: Int, height: Int, touchable: Boolean) =
        WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun addIslandWindows() {
        val view = IslandView(this, media)
        view.onTargetsChanged = { updateTouchWindow() }
        wm.addView(view, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, (230 * dp).toInt(), false))
        island = view

        val touch = View(this)
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                onIslandTap(e.rawX, e.rawY)
                return true
            }
            override fun onLongPress(e: MotionEvent) = onIslandLongPress(e.rawX, e.rawY)
        })
        touch.setOnTouchListener { _, e -> detector.onTouchEvent(e) }
        wm.addView(touch, overlayParams(1, 1, false))
        touchView = touch
    }

    private fun updateTouchWindow() {
        val view = touchView ?: return
        val isl = island ?: return
        isl.touchRect(touchRect)
        val lp = view.layoutParams as WindowManager.LayoutParams
        if (touchRect.isEmpty) {
            lp.width = 1
            lp.height = 1
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            lp.x = touchRect.left
            lp.y = touchRect.top
            lp.width = touchRect.width()
            lp.height = touchRect.height()
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        runCatching { wm.updateViewLayout(view, lp) }
    }

    /** The control panel opens with a swipe down from the right part of the status bar. */
    @SuppressLint("ClickableViewAccessibility")
    private fun updateTrigger() {
        val enabled = prefs.getBoolean(Prefs.PANEL_ENABLED, true) && isPortrait()
        if (!enabled) {
            triggerView?.let { runCatching { wm.removeView(it) } }
            triggerView = null
            return
        }
        val metrics = wm.currentWindowMetrics
        val statusBar = metrics.windowInsets.getInsets(WindowInsets.Type.statusBars()).top
            .coerceAtLeast((24 * dp).toInt())
        val width = (metrics.bounds.width() * prefs.getInt(Prefs.PANEL_TRIGGER_WIDTH, 40) / 100f).toInt()
        val lp = overlayParams(width, statusBar, true).apply {
            gravity = Gravity.TOP or Gravity.END
        }
        val existing = triggerView
        if (existing != null) {
            runCatching { wm.updateViewLayout(existing, lp) }
            return
        }
        val v = View(this)
        var downY = 0f
        var fired = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    fired = false
                }
                MotionEvent.ACTION_MOVE -> if (!fired && e.rawY - downY > 14 * dp) {
                    fired = true
                    v.performHapticFeedback(HapticFeedbackConstants.GESTURE_START)
                    panel?.show()
                }
            }
            true
        }
        wm.addView(v, lp)
        triggerView = v
    }

    // ---- island ------------------------------------------------------------------------------

    private fun isPortrait(): Boolean {
        val b = wm.currentWindowMetrics.bounds
        return resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE && b.height() > b.width()
    }

    private fun updateGeometry() {
        val view = island ?: return
        val metrics = wm.currentWindowMetrics
        val cutout = metrics.windowInsets.displayCutout
        val rect = cutout?.boundingRectTop?.takeIf { !it.isEmpty }
        val scale = prefs.getInt(Prefs.PUNCH_SCALE, 100) / 100f
        val offset = prefs.getInt(Prefs.PUNCH_OFFSET_Y, 0).toFloat()
        if (rect != null) {
            view.punchX = rect.exactCenterX()
            view.punchY = rect.exactCenterY() + offset
            view.punchR = minOf(rect.width(), rect.height()) / 2f * scale
        } else {
            view.punchX = metrics.bounds.width() / 2f
            view.punchY = 14 * dp + offset
            view.punchR = 11 * dp * scale
        }
        view.onGeometryChanged()
    }

    private fun updateIsland() {
        val view = island ?: return
        handler.removeCallbacks(recheck)
        val hasMusic = media.controller != null
        val recent = SystemClock.uptimeMillis() - media.lastPlayingAt < LINGER_MS
        val show = prefs.getBoolean(Prefs.ISLAND_ENABLED, true) && isPortrait() && hasMusic &&
            (media.isPlaying || recent)
        view.setActive(show)
        if (show && !media.isPlaying) {
            handler.postDelayed(recheck, LINGER_MS - (SystemClock.uptimeMillis() - media.lastPlayingAt) + 100)
        }
        view.kick()
    }

    private fun onIslandTap(x: Float, y: Float) {
        val view = island ?: return
        touchView?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        when {
            view.hitDisc(x, y) -> {
                media.playPause()
                view.pulse()
            }
            view.hitMain(x, y) -> view.toggleDisc()
            view.hitLeft(x, y) -> media.previous()
            view.hitRight(x, y) -> media.next()
            view.isDiscOpen -> view.close()
        }
        handler.removeCallbacks(autoClose)
        if (view.isDiscOpen) handler.postDelayed(autoClose, AUTO_CLOSE_MS)
    }

    private fun onIslandLongPress(x: Float, y: Float) {
        val view = island ?: return
        if (view.hitDisc(x, y) || view.hitMain(x, y)) {
            touchView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            media.controller?.sessionActivity?.let { sendAllowingStart(this, it) }
            view.close()
        }
    }

    companion object {
        private const val LINGER_MS = 8_000L
        private const val AUTO_CLOSE_MS = 12_000L

        /** Sends another app's PendingIntent, letting it start its activity from here. */
        fun sendAllowingStart(context: Context, pi: PendingIntent) {
            val options = if (Build.VERSION.SDK_INT >= 34) {
                @Suppress("DEPRECATION")
                ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    .toBundle()
            } else {
                null
            }
            try {
                pi.send(context, 0, null, null, null, null, options)
            } catch (e: PendingIntent.CanceledException) {
                // The app withdrew it; nothing to open.
            }
        }
    }
}
