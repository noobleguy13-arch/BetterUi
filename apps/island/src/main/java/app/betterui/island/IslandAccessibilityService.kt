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
import android.content.Intent
import android.content.IntentFilter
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
import android.view.VelocityTracker
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlin.math.abs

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
    private var shade: ControlPanel? = null
    private var shadeTrigger: View? = null
    private val touchRect = Rect()

    private var live: LiveEvents? = null

    /**
     * Keeps the island's windows healthy over time: after the screen turns on or the phone is
     * unlocked, and every half minute, it re-reads the cutout, re-adds any window the system
     * dropped, and puts the touch window back on top.
     */
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // Never leave a panel open behind the lock screen.
            if (i.action == Intent.ACTION_SCREEN_OFF) {
                panel?.hideNow()
                shade?.hideNow()
                return
            }
            heal()
        }
    }
    private val watchdog = object : Runnable {
        override fun run() {
            heal()
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    private fun heal() {
        val v = island
        if (v != null && !v.isAttachedToWindow) {
            runCatching { wm.addView(v, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, (230 * dp).toInt(), false)) }
        }
        val t = touchView
        if (t != null && !t.isAttachedToWindow) {
            runCatching { wm.addView(t, overlayParams(1, 1, false)) }
        }
        updateGeometry()
        updateIsland()
        updateTrigger()
        updateTouchWindow()
    }
    private val punchRect = Rect()

    private val recheck = Runnable { updateIsland() }
    private val autoClose = Runnable {
        island?.close()
        island?.pill?.collapse()
    }
    private val listenerConnected: () -> Unit = {
        if (media.start()) updateIsland()
        live?.refresh()
    }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        island?.applyConfig(prefs)
        live?.refresh()
        updateGeometry()
        updateIsland()
        updateTrigger()
        updateTouchWindow()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WindowManager::class.java)
        prefs = Prefs.get(this)
        media = MediaWatcher(this) {
            updateIsland()
            panel?.onMediaChanged()
            shade?.onMediaChanged()
        }
        panel = ControlPanel(this, media)
        shade = ControlPanel(this, media, ControlPanel.Kind.NOTIFICATIONS)
        addIslandWindows()
        island?.applyConfig(prefs)
        island?.pill?.onContentChanged = { updateIsland() }
        live = LiveEvents(
            this,
            onLive = { island?.pill?.setLive(it) },
            onFlash = { e ->
                island?.pill?.flash(e)
                island?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            },
        ).also { it.start() }
        updateGeometry()
        updateTrigger()
        if (!media.start()) Hub.onListenerConnected(listenerConnected)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        updateIsland()
        val screen = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, screen, Context.RECEIVER_EXPORTED) else registerReceiver(screenReceiver, screen)
        handler.postDelayed(watchdog, WATCHDOG_MS)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        runCatching { unregisterReceiver(screenReceiver) }
        handler.removeCallbacksAndMessages(null)
        live?.stop()
        Hub.remove(listenerConnected)
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        if (::media.isInitialized) media.stop()
        panel?.hideNow()
        shade?.hideNow()
        listOfNotNull(island, touchView, triggerView, shadeTrigger).forEach { runCatching { wm.removeView(it) } }
        island = null
        touchView = null
        triggerView = null
        shadeTrigger = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Going Home or switching apps (window change from another package) closes the panels.
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.packageName != null && event.packageName != packageName &&
            event.packageName != "com.android.systemui"
        ) {
            if (panel?.isShowing == true) panel?.hide()
            if (shade?.isShowing == true) shade?.hide()
        }
    }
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
            private fun doubleTapSet() = Actions.get(this@IslandAccessibilityService, Prefs.ACTION_DOUBLE_TAP) != Actions.NONE
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                // Without a double-tap action, taps don't need to wait for a possible second tap.
                if (!doubleTapSet()) onIslandTap(e.rawX, e.rawY)
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (doubleTapSet()) onIslandTap(e.rawX, e.rawY)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (hitPunch(e.rawX, e.rawY) && doubleTapSet()) {
                    touchView?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    Actions.run(this@IslandAccessibilityService, Prefs.ACTION_DOUBLE_TAP, media)
                }
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (vy > 600 * dp && vy > abs(vx)) {
                    Actions.run(this@IslandAccessibilityService, Prefs.ACTION_SWIPE_DOWN, media)
                    return true
                }
                return false
            }
            override fun onLongPress(e: MotionEvent) = onIslandLongPress(e.rawX, e.rawY)
        })
        touch.setOnTouchListener { _, e ->
            // With the record out, a touch anywhere else on the screen puts it away (the touch
            // still reaches whatever is under it).
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                island?.takeIf { it.isDiscOpen }?.close()
                true
            } else {
                detector.onTouchEvent(e)
            }
        }
        wm.addView(touch, overlayParams(1, 1, false).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        })
        touchView = touch
    }

    private fun updateTouchWindow() {
        val view = touchView ?: return
        val isl = island ?: return
        isl.touchRect(touchRect)
        if (quickActionsOn() && isPortrait()) {
            val pad = 14 * dp
            punchRect.set(
                (isl.punchX - isl.visualR - pad).toInt(), 0,
                (isl.punchX + isl.visualR + pad).toInt(), (isl.punchY + isl.visualR + pad).toInt(),
            )
            if (touchRect.isEmpty) touchRect.set(punchRect) else touchRect.union(punchRect)
        }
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

    /**
     * Swipe down from the right part of the status bar opens the quick panel; from the left part
     * (up to the camera) opens the notification shade. Each strip is its own small window.
     */
    private fun updateTrigger() {
        val portrait = isPortrait()
        val metrics = wm.currentWindowMetrics
        val statusBar = metrics.windowInsets.getInsets(WindowInsets.Type.statusBars()).top
            .coerceAtLeast((24 * dp).toInt())
        val screenW = metrics.bounds.width()
        // Both strips keep clear of the island (the camera plus its side punches), so taps there
        // always reach the island.
        val isl = island
        val islandHalf = if (isl != null) (isl.visualR * 4f + 18 * dp) else 60 * dp
        val center = isl?.punchX ?: (screenW / 2f)
        val rightW = minOf(
            (screenW * prefs.getInt(Prefs.PANEL_TRIGGER_WIDTH, 40) / 100f).toInt(),
            (screenW - center - islandHalf).toInt(),
        ).coerceAtLeast(0)
        triggerView = placeTrigger(
            triggerView, prefs.getBoolean(Prefs.PANEL_ENABLED, true) && portrait,
            rightW, statusBar, Gravity.END, panel,
        )
        // The left strip stops short of the camera, so taps on the punch still reach the island.
        val leftW = (center - islandHalf).toInt().coerceAtLeast(0)
        shadeTrigger = placeTrigger(
            shadeTrigger, prefs.getBoolean(Prefs.SHADE_ENABLED, true) && portrait && leftW > 0,
            leftW, statusBar, Gravity.START, shade,
        )
        if (triggerAdded) {
            triggerAdded = false
            raiseTouchWindow()
        }
    }

    /** Set when a strip window was newly added (it then sits above the touch window). */
    private var triggerAdded = false

    /** Keeps the island's touch window above the status bar strips. */
    private fun raiseTouchWindow() {
        val t = touchView ?: return
        val lp = t.layoutParams as? WindowManager.LayoutParams ?: return
        runCatching {
            wm.removeViewImmediate(t)
            wm.addView(t, lp)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun placeTrigger(existing: View?, enabled: Boolean, width: Int, height: Int, side: Int, target: ControlPanel?): View? {
        if (!enabled) {
            existing?.let { runCatching { wm.removeView(it) } }
            return null
        }
        val lp = overlayParams(width, height, true).apply { gravity = Gravity.TOP or side }
        if (existing != null) {
            runCatching { wm.updateViewLayout(existing, lp) }
            return existing
        }
        val v = View(this)
        var downY = 0f
        var fired = false
        var tracker: VelocityTracker? = null
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    fired = false
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(e)
                    if (!fired && e.rawY - downY > 10 * dp) {
                        fired = true
                        v.performHapticFeedback(HapticFeedbackConstants.GESTURE_START)
                        // Only one of the two at a time.
                        (if (target === panel) shade else panel)?.hideNow()
                        // It follows the finger (ColorOS-style) when that's on.
                        if (prefs.getBoolean(Prefs.PANEL_FOLLOW, true)) target?.beginDrag() else target?.show()
                    }
                    if (fired) target?.dragTo(e.rawY - downY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tracker?.addMovement(e)
                    tracker?.computeCurrentVelocity(1000)
                    if (fired) target?.endDrag(tracker?.yVelocity ?: 0f, e.actionMasked == MotionEvent.ACTION_CANCEL)
                    tracker?.recycle()
                    tracker = null
                }
            }
            true
        }
        wm.addView(v, lp)
        triggerAdded = true
        return v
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
        view.portrait = isPortrait()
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
        val enabled = prefs.getBoolean(Prefs.ISLAND_ENABLED, true) && isPortrait()
        val show = enabled && prefs.getBoolean(Prefs.EV_MUSIC, true) && hasMusic && (media.isPlaying || recent)
        val pillStyle = prefs.getString(Prefs.ISLAND_STYLE, Prefs.STYLE_PUNCH) == Prefs.STYLE_PILL
        if (pillStyle) {
            // Apple style: music lives in the pill.
            view.setActive(false)
            view.pill.setMusicLive(show)
        } else {
            // Huawei style: the punches carry music; an event in the pill takes over for a moment.
            view.pill.setMusicLive(false)
            view.setActive(show && !view.pill.hasEvent)
        }
        if (!enabled) view.pill.setLive(null)
        if (show && !media.isPlaying) {
            handler.postDelayed(recheck, LINGER_MS - (SystemClock.uptimeMillis() - media.lastPlayingAt) + 100)
        }
        view.kick()
    }

    private fun quickActionsOn() = listOf(Prefs.ACTION_TAP, Prefs.ACTION_DOUBLE_TAP, Prefs.ACTION_LONG_PRESS, Prefs.ACTION_SWIPE_DOWN)
        .any { Actions.get(this, it) != Actions.NONE }

    private fun hitPunch(x: Float, y: Float): Boolean {
        val v = island ?: return false
        return kotlin.math.hypot(x - v.punchX, y - v.punchY) < v.visualR + 22 * dp
    }

    /** For the quick actions. */
    fun showPanel() {
        shade?.hideNow()
        panel?.show()
    }

    fun showShade() {
        panel?.hideNow()
        shade?.show()
    }

    private fun autoCloseMs() = prefs.getInt(Prefs.AUTO_CLOSE, 12) * 1000L

    private fun onIslandTap(x: Float, y: Float) {
        val view = island ?: return
        touchView?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        if (view.pill.tap(x, y)) {
            handler.removeCallbacks(autoClose)
            handler.postDelayed(autoClose, autoCloseMs())
            return
        }
        if (view.phase == IslandView.Phase.HIDDEN) {
            if (hitPunch(x, y)) Actions.run(this, Prefs.ACTION_TAP, media)
            return
        }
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
        if (view.isDiscOpen) handler.postDelayed(autoClose, autoCloseMs())
    }

    private fun onIslandLongPress(x: Float, y: Float) {
        val view = island ?: return
        if (view.pill.longPress(x, y)) return
        if (view.phase == IslandView.Phase.HIDDEN) {
            if (hitPunch(x, y) && Actions.run(this, Prefs.ACTION_LONG_PRESS, media)) {
                touchView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            return
        }
        if (view.hitDisc(x, y) || view.hitMain(x, y)) {
            touchView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            media.controller?.sessionActivity?.let { sendAllowingStart(this, it) }
            view.close()
        }
    }

    companion object {
        /** The running service, for the settings screen's "Try it". Main thread only. */
        @Volatile
        var instance: IslandAccessibilityService? = null
            private set

        private const val LINGER_MS = 8_000L
        private const val WATCHDOG_MS = 30_000L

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
